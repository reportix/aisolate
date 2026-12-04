"""The airlock's API on 8080 (``ChatController``, ``DoorController``, ``AirlockAdmissionService``,
``GlobalExceptionHandler``, ``SecurityConfig``): the chat endpoint as SSE or one JSON document, the door to the
version's tools (``door.py``), the RFC 9728 document, the errors in Java's order: token 401, body 400, buffer 503,
airlock 404, key 503, admission 403."""

from __future__ import annotations

import asyncio
import logging
import re
import time
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from http import HTTPStatus

from aisolate import AirlockRef
from aisolate import Principal as SdkPrincipal
from aisolate_runtime.identity import Unauthorized, bearer
from opentelemetry import context, trace
from starlette.applications import Starlette
from starlette.middleware import Middleware
from starlette.middleware.cors import CORSMiddleware
from starlette.requests import Request
from starlette.responses import Response, StreamingResponse
from starlette.routing import Route

from aisolate_airlock import audit, door, jsonw, prompts, tracing
from aisolate_airlock.answer_format import java_strip
from aisolate_airlock.audit_keys import AuditKeyUnavailable
from aisolate_airlock.conversations import ID, Conversations
from aisolate_airlock.exchange import MODEL_UNAVAILABLE, NO_MODEL_ENDPOINT, AgentLoop, Airlock, ExchangeFailed, Manager
from aisolate_airlock.seal import SealingKey

log = logging.getLogger("aisolate_airlock.app")

MAX_QUESTION_LENGTH = 4000
CHAT_ROUTE = "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/chat"
_SERVER_SPAN = "http post " + CHAT_ROUTE
_DOOR_SERVER_SPAN = "http post " + door.DOOR_ROUTE
MESSAGE_INVALID = "message is blank or too long"
CONVERSATION_INVALID = "conversation is not 8 to 64 letters, digits, - or _"


@dataclass
class Settings:
    public_url: str
    issuer: str
    cors_origins: str = "*"


def problem(status: int, detail: str | None, instance: str) -> Response:
    body = {"type": "about:blank", "title": HTTPStatus(status).phrase, "status": status}
    if detail is not None:
        body["detail"] = detail
    body["instance"] = instance
    return Response(jsonw.dumps(body), status, media_type="application/problem+json")


def unauthorized(public_url: str) -> Response:
    return Response('{"status":401,"title":"Unauthorized"}', 401, media_type="application/problem+json",
                    headers={"WWW-Authenticate": f'Bearer resource_metadata="{public_url}'
                                                 '/.well-known/oauth-protected-resource"'})


def _java(value) -> str:
    return "null" if value is None else str(value)


class _BadRequest(Exception):
    """A body that is no chat request; its text is the 400's detail."""


def _chat_request(body: bytes) -> tuple[str, str | None]:
    """The validated message and the conversation it names, None for none (``ChatController.ChatRequest``, Spring's
    @Valid). A 400's detail names the field at fault, never its value: the message is judged first, so a request
    wrong in both answers the same whatever order the checks run in."""
    try:
        # As the Java airlock's Jackson reads it, within its reader's limits; a number as its source text.
        request = jsonw.read_request(body)
    except ValueError:
        raise _BadRequest(MESSAGE_INVALID) from None
    if not isinstance(request, dict):
        raise _BadRequest(MESSAGE_INVALID)
    message, conversation = _as_text(request.get("message")), _as_text(request.get("conversation"))
    # Java's String.length counts UTF-16 units, a lone surrogate as one.
    if (not isinstance(message, str) or not java_strip(message)
            or len(message.encode("utf-16-le", "surrogatepass")) // 2 > MAX_QUESTION_LENGTH):
        raise _BadRequest(MESSAGE_INVALID)
    # The whole value, ASCII alone: $ would take a newline at its end.
    if conversation is not None and (not isinstance(conversation, str) or ID.fullmatch(conversation) is None):
        raise _BadRequest(CONVERSATION_INVALID)
    return message, conversation


def _as_text(value):
    """A boolean as Jackson coerces it into a String field; numbers already arrive as their text."""
    if isinstance(value, bool):
        return "true" if value else "false"
    return value


class _Refused(Exception):
    def __init__(self, response: Response):
        self.response = response


# Named as the Java exceptions: their names are the spans' error.type.
class AuditUnavailableException(_Refused):
    pass


class AirlockNotFoundException(_Refused):
    pass


class ForbiddenException(_Refused):
    pass


@dataclass(frozen=True)
class _Entrance:
    """The chat and the door, the one admission (``AirlockAdmissionService.Entrance``): whether the version has this
    entrance at all (one without is unknown here), whom it lets in, and the line of a refusal from what admission knows
    when it refuses: when it began, the line's user, the token's person, the reason and the time it took."""

    opens: bool
    failure: Callable
    refusal: Callable


def _spans(route: str, server_name: str, name: str, p: dict):
    """A request's spans: a trace of its own, as a caller's traceparent is never read, its root the server's and, under
    it, the exchange's (``aisolate.trace.exchange``), named for the chat or the door. Answers that span and the end of
    both, which a status of 500 or more marks failed."""
    server_span = tracing.tracer.start_span(server_name, context=context.Context(),
                                            attributes={"http.route": route, "http.request.method": "POST"})
    exchange_span = tracing.tracer.start_span(
        f"{name} {p['spaceId']}/{p['airlockId']}", context=trace.set_span_in_context(server_span),
        attributes={tracing.SPACE: p["spaceId"], tracing.AIRLOCK: p["airlockId"], tracing.VERSION: p["version"]})

    def end(status: int, error: BaseException | None = None) -> None:
        if error is not None:
            tracing.failed(exchange_span, error)
        exchange_span.end()
        server_span.set_attribute("http.response.status_code", status)
        if status >= 500:
            server_span.set_status(trace.Status(trace.StatusCode.ERROR))
        server_span.end()

    return exchange_span, end


def create_app(airlock: Airlock, agent: AgentLoop, verifier, audit_log: audit.AuditLog, settings: Settings,
               pools=None, llms=None, conversations: Conversations | None = None,
               limit: door.DoorLimit | None = None) -> Starlette:
    """``verifier`` is ``aisolate_runtime.identity.TokenVerifier`` (or a fake with ``async verify``); ``conversations``
    where a person's conversation is kept, the pod's own memory unless given; ``limit`` the calls a person may make
    through the door, the default figure (30 a minute, on one pod) unless given. The door's MCP server runs while the
    lifespan of what it returns does."""
    if conversations is None:
        conversations = Conversations(None, None)
    tools_door = door.Door(airlock, agent.tool_server, audit_log, limit or door.DoorLimit(30, 1))

    async def principal_of(request: Request):
        try:
            return await verifier.verify(bearer(request.headers.get("authorization")))
        except Unauthorized:
            return None

    async def sealing_key_of(subject: str) -> SealingKey | None:
        """``audit_log.sealing_key`` of the asker, run where it cannot hold up others. A pod that does not seal, and a
        key it keeps, are answered on the event loop. Only a key it does not keep leaves it, for the key client's own
        threads: a first key takes the backend about a second to make, and a backend that does not answer holds those
        alone, never the loop's default executor, which resolves host names for every exchange."""
        if not audit_log.seals:
            return None
        kept = audit_log.kept_sealing_key(subject)
        if kept is not None:
            return kept
        return await asyncio.get_running_loop().run_in_executor(
            audit_log.keys.threads, audit_log.sealing_key, airlock.space, airlock.id, airlock.version, subject)

    async def admit(space_id: str, airlock_id: str, version: str, user, path: str, exchange_span,
                    entrance: _Entrance) -> SealingKey | None:
        """In this order: the buffer (503), the airlock version, which must have this entrance (404), the asker's audit
        key (503), the token's roles and client, then a draft's testers (403). The key is asked once the version is
        known, since a 404 writes no line, and before the roles, since a refusal's line is sealed for its asker too.
        Answers the key the exchange's line is sealed with: None when the pod does not seal, or could not have the key
        and does not fail closed."""
        with tracing.span("admission") as span:
            if not audit_log.accepting():
                raise AuditUnavailableException(problem(503, "audit unavailable", path))
            began = datetime.now(UTC)
            started = time.monotonic()
            if (airlock_id, version, space_id) != (airlock.id, airlock.version, airlock.space) or not entrance.opens:
                raise AirlockNotFoundException(problem(404, "unknown airlock", path))
            for target in (exchange_span, span):
                for key, value in tracing.describe(airlock).items():
                    tracing.tag(target, key, value)
            tracing.tag(exchange_span, "aisolate.client", user.azp)
            tracing.tag(span, "aisolate.admitted", True)
            try:
                # The person is the token's sub: an e-mail can change hands, a sub cannot
                sealing_key = await sealing_key_of(user.sub)
            except AuditKeyUnavailable:
                raise AuditUnavailableException(problem(503, "audit unavailable", path)) from None
            reason = entrance.failure(user)
            if reason is not None:
                tracing.tag(span, "aisolate.admitted", False)
                tracing.tag(span, "aisolate.reason", reason)
                tracing.tag(exchange_span, "aisolate.outcome", "refused")
                # the e-mail claim as sent, an empty one too: the sub only of a token without one, as Java writes it
                asked_by = user.email if user.email is not None else user.sub
                audit_log.record(entrance.refusal(began, asked_by, user, reason,
                                                  int((time.monotonic() - started) * 1000)), sealing_key)
                # the reason, not the token's shape, picks the text: a machine client can be refused on its roles too
                who = {"role": f"roles [{', '.join(sorted(user.roles))}] from client {_java(user.azp)}",
                       "client": f"client {_java(user.azp)}",
                       "tester": f"client {_java(user.azp)}: not a tester of draft {airlock.version}"}[reason]
                log.warning("403 POST %s: %s/%s does not admit %s", path, airlock.space, airlock.id, who)
                raise ForbiddenException(problem(403, "forbidden", path))
            return sealing_key

    def manager_for(user) -> Manager:
        return Manager(SdkPrincipal(user.sub, user.email, frozenset(user.roles)),
                       AirlockRef(airlock.space, airlock.id, airlock.version, airlock.revision), pools, llms)

    async def chat(request: Request) -> Response:
        path = request.url.path
        user = await principal_of(request)
        if user is None:
            return unauthorized(settings.public_url)
        try:
            message, requested = _chat_request(await request.body())
        except _BadRequest as invalid:
            return problem(400, str(invalid), path)
        p = request.path_params
        token = bearer(request.headers.get("authorization"))
        as_json = request.headers.get("accept", "").strip() == "application/json"
        exchange_span, end = _spans(CHAT_ROUTE, _SERVER_SPAN, "exchange", p)
        chat_entrance = _Entrance(
            True,
            lambda user: user.admission_failure(airlock.roles, airlock.callers, airlock.clients,
                                                testers=airlock.testers),
            lambda began, asked_by, user, reason, ms: audit.refusal(
                began, tracing.trace_id(), airlock.space, airlock.id, airlock.version, airlock.revision, asked_by,
                user.azp, requested, message, reason, ms))
        attached = context.attach(trace.set_span_in_context(exchange_span))
        try:
            try:
                sealing_key = await admit(p["spaceId"], p["airlockId"], p["version"], user, path, exchange_span,
                                          chat_entrance)
            except _Refused as refused:
                end(refused.response.status_code, refused)
                return refused.response
            # After the admission: a refused request opens nothing and sends the person's token nowhere.
            conversation = await conversations.open_for(airlock, user.sub, token, requested)
            manager = manager_for(user)
            if as_json:
                try:
                    answer = await agent.collect_answer(airlock, message, manager, user.azp, token, exchange_span,
                                                        sealing_key, conversation=conversation)
                except ExchangeFailed as failed:
                    unavailable = failed.error in (MODEL_UNAVAILABLE, NO_MODEL_ENDPOINT)
                    end(503 if unavailable else 500, failed)
                    return problem(503 if unavailable else 500, str(failed), path)
                except Exception as broken:  # noqa: BLE001 - a conversation that broke its contract: a bug
                    # Its line is written; the bug shows here, by its class alone, since its message could quote what
                    # the conversation held, and the person is told what any failure tells.
                    log.error("exchange failed for %s/%s: %s", airlock.space, airlock.id, type(broken).__name__)
                    end(500, broken)
                    return problem(500, prompts.ERROR_COULD_NOT_COMPLETE, path)
                end(200)
                return Response(jsonw.dumps(answer), media_type="application/json")
            return _stream(agent, airlock, message, manager, user.azp, token, conversation, exchange_span, end,
                           sealing_key)
        finally:
            context.detach(attached)

    async def mcp(request: Request) -> Response:
        """The door (``DoorController``), in this order: the token (401); the method (405), the body's type (415), its
        size (413), the protocol header (400) and the body itself (400): no line; then admission, as the chat's with the
        tool callers (503, 404, 503, 403 and one line); then the door itself."""
        began, started = datetime.now(UTC), time.monotonic()
        path = request.url.path
        user = await principal_of(request)
        if user is None:
            return unauthorized(settings.public_url)
        if request.method != "POST":
            return door.method_not_allowed()
        if not door.takes(request.headers.get("content-type")):
            return door.unsupported_media_type()
        body = await door.read_at_most(request, door.MAX_BODY_BYTES)
        if body is None:
            return door.too_large()
        protocol = request.headers.get("mcp-protocol-version")
        # A 2026-07-28 client's probe names its era here: refused, it falls back to the handshake
        if protocol is not None and protocol not in door.PROTOCOL_VERSIONS:
            return door.json_rpc(400, None, (-32600, f"Unsupported protocol version: {protocol}"))
        try:
            message = door.DoorRequest.parse(body)
        except door.Malformed as malformed:
            # A request that is no request has no id to answer
            return door.json_rpc(malformed.status, None, malformed.error)
        p = request.path_params
        door_span, end = _spans(door.DOOR_ROUTE, _DOOR_SERVER_SPAN, "door", p)
        door_entrance = _Entrance(
            bool(airlock.tool_callers),
            lambda user: user.tool_caller_admission_failure(airlock.roles, airlock.tool_callers, airlock.clients,
                                                            testers=airlock.testers),
            lambda began, asked_by, user, reason, ms: audit.door_refusal(
                began, tracing.trace_id(), airlock.space, airlock.id, airlock.version, airlock.revision, asked_by,
                user.azp, message.tool, message.arguments, reason, ms))
        attached = context.attach(trace.set_span_in_context(door_span))
        try:
            try:
                sealing_key = await admit(p["spaceId"], p["airlockId"], p["version"], user, path, door_span,
                                          door_entrance)
            except _Refused as refused:
                end(refused.response.status_code, refused)
                return refused.response
            caller = door.DoorCaller(user, bearer(request.headers.get("authorization")), sealing_key, began, started,
                                     message.tool, message.arguments, door_span)
            try:
                response = await tools_door.answer(caller, message, request)
            except Exception as broken:  # noqa: BLE001 - a door that broke its contract: a bug
                # The bug shows here, by its class alone, as at the chat: its message could quote what the call held
                log.error("the door of %s/%s/%s failed: %s", airlock.space, airlock.id, airlock.version,
                          type(broken).__name__)
                end(500, broken)
                return problem(500, None, path)
            end(response.status_code)
            return response
        finally:
            context.detach(attached)

    async def protected_resource(request: Request) -> Response:
        return Response(jsonw.dumps({"resource": settings.public_url, "authorization_servers": [settings.issuer],
                                     "scopes_supported": ["aisolate"], "resource_name": "AIsolate",
                                     "tls_client_certificate_bound_access_tokens": False}),
                        media_type="application/json")

    async def anything_else(request: Request) -> Response:
        if await principal_of(request) is None:
            return unauthorized(settings.public_url)
        return problem(404, None, request.url.path)

    methods = ["GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS"]
    return Starlette(
        routes=[Route(CHAT_ROUTE, chat, methods=["POST"]),
                # Every method but OPTIONS, which CORS answers: the door says 405 to the others itself, as the Java pod,
                # where the catch-all would say 404
                Route(door.DOOR_ROUTE, mcp, methods=["GET", "POST", "PUT", "DELETE", "PATCH", "HEAD"]),
                Route("/.well-known/oauth-protected-resource", protected_resource, methods=["GET"]),
                Route("/{path:path}", anything_else, methods=methods)],
        lifespan=lambda app: tools_door.run(),
        middleware=[Middleware(_RevisionHeader, revision=airlock.revision),
                    Middleware(CORSMiddleware, allow_origin_regex=_origins(settings.cors_origins),
                               allow_methods=["GET", "POST", "PUT", "OPTIONS"],
                               allow_headers=["Authorization", "Content-Type", "Accept", "If-Match"],
                               expose_headers=["AIsolate-Cluster"], max_age=3600)])


def _stream(agent, airlock, message, manager, client, token, conversation, exchange_span, end,
            sealing_key) -> StreamingResponse:
    """The stream opens before the model is asked; a client that leaves stops the writes, never the
    exchange, which runs on to its audit line and the record of the exchange: the stream ends after both, so a
    client that waits for its end finds its question in the conversation when it asks the next."""
    loop = asyncio.get_running_loop()
    queue: asyncio.Queue = asyncio.Queue()
    finished = object()

    def emit(event: dict) -> None:
        loop.call_soon_threadsafe(queue.put_nowait, event)

    async def run() -> None:
        broken = None
        try:
            await agent.answer_user_message(airlock, message, manager, client, emit, token, exchange_span, sealing_key,
                                            conversation=conversation)
        except Exception as bug:  # noqa: BLE001 - a conversation that broke its contract
            # The stream has its error frame and the audit trail its line, where the exchange had begun; the bug shows
            # here, by its class alone, since its message could quote what the conversation held.
            log.error("exchange failed for %s/%s: %s", airlock.space, airlock.id, type(bug).__name__)
            broken = bug
        finally:
            end(200, broken)
            loop.call_soon_threadsafe(queue.put_nowait, finished)

    task = asyncio.ensure_future(run())
    _RUNNING.add(task)
    task.add_done_callback(_RUNNING.discard)

    async def frames():
        while (event := await queue.get()) is not finished:
            data = {k: v for k, v in event.items() if not k.startswith("_")}
            yield f"event: {event['type']}\ndata: {jsonw.dumps(data)}\n\n".encode("utf-8")

    return StreamingResponse(frames(), media_type="text/event-stream;charset=UTF-8",
                             headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"})


_RUNNING: set[asyncio.Future] = set()


def _origins(patterns: str) -> str:
    """Spring's origin patterns as one regex: ``*`` matches anything, comma-separated."""
    parts = [p.strip() for p in patterns.split(",") if p.strip()] or ["*"]
    return "^(?:" + "|".join(re.escape(p).replace(r"\*", ".*") for p in parts) + ")$"


class _RevisionHeader:
    """``x-aisolate-revision`` on every response: which release answered."""

    def __init__(self, app, revision: str):
        self.app = app
        self.revision = revision.encode("latin-1")

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            return await self.app(scope, receive, send)

        async def with_revision(message):
            if message["type"] == "http.response.start":
                message["headers"] = [*message.get("headers", []), (b"x-aisolate-revision", self.revision)]
            await send(message)

        await self.app(scope, receive, with_revision)
