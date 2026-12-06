"""The airlock's API on 8080 (``ChatController``, ``DoorController``, ``ConversationHistoryController``,
``AirlockOpenAi``, ``AirlockAdmissionService``, ``GlobalExceptionHandler``, ``SecurityConfig``): the chat endpoint as
SSE or one JSON document, the errors in Java's order: token 401, body 400, buffer 503, airlock 404, key 503, admission
403; the door to the version's tools (``door.py``), in the same order; a person's own conversations beside it (H4), in
its order: token 401, limit and cursor 400, airlock 404, admission 403, kept 404, id 404, then the backend's answer as
H6 relays it; the version's two OpenAI paths, a question in OpenAI's chat completion format and the model list, every
answer in that format, in their order: token 401, version 404, body 400, model 404, then a question's admission (503,
403); the RFC 9728 document. The lending entry's path is the lending port's alone (``lending.py``): here it is that
port's 404, before any token is read."""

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
from opentelemetry.context import Context
from starlette.applications import Starlette
from starlette.middleware import Middleware
from starlette.middleware.cors import CORSMiddleware
from starlette.requests import Request
from starlette.responses import Response, StreamingResponse
from starlette.routing import Route

from aisolate_airlock import audit, completions, door, jsonw, prompts, question_rule, tracing
from aisolate_airlock.audit_keys import AuditKeyUnavailable
from aisolate_airlock.completions import CompletionRefused
from aisolate_airlock.conversations import DEFAULT_ID, ID, Conversations
from aisolate_airlock.exchange import (MODEL_UNAVAILABLE, NO_MODEL_ENDPOINT, AgentLoop, Airlock, ExchangeFailed,
                                       Manager, chat_answer)
from aisolate_airlock.seal import SealingKey

log = logging.getLogger("aisolate_airlock.app")

CHAT_ROUTE = "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/chat"
_SERVER_SPAN = "http post " + CHAT_ROUTE
_DOOR_SERVER_SPAN = "http post " + door.DOOR_ROUTE
HISTORY_ROUTE = "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/conversations"
"""The person's conversations in an airlock version (H4)."""
CONVERSATION_ROUTE = HISTORY_ROUTE + "/{id}"
"""One of them."""
_OPENAI_BASE = "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/openai/v1"
OPENAI_COMPLETIONS_ROUTE = _OPENAI_BASE + "/chat/completions"
"""A question in OpenAI's chat completion format, answered in that format."""
OPENAI_MODELS_ROUTE = _OPENAI_BASE + "/models"
"""OpenAI's model list: the airlock's id alone."""
# Every path under a version's OpenAI base, the base included, each segment of the version's path whole, as
# SecurityConfig matches them: another path that merely holds /openai/v1 is none of them.
_OPENAI_PATHS = re.compile(r"/v1/spaces/[^/]+/airlocks/[^/]+/versions/[^/]+/openai/v1(?:/.*)?", re.DOTALL)
_OPENAI_SERVER_SPAN = "http post " + OPENAI_COMPLETIONS_ROUTE
MESSAGE_INVALID = "message is blank or too long"
CONVERSATION_INVALID = "conversation is not 8 to 64 letters, digits, - or _"
LENDING_ROUTE = "/lending/mcp"
"""The lending entry, on the lending port alone."""
_NOT_FOUND = b'{"status":404,"title":"Not Found"}'

# A page's size as the backend reads it: 1 to 100, never with a leading zero; where a page starts, the backend's own
# opaque text, base64url without its padding. Each the whole value (fullmatch), ASCII alone.
_LIMIT = re.compile(r"[1-9][0-9]{0,2}", re.ASCII)
_MAX_LIMIT = 100
_CURSOR = re.compile(r"[A-Za-z0-9_-]{1,200}", re.ASCII)

_NO_STORE = "no-store"
# What Spring Security's default headers write on the Java airlock's 401, whichever the route: a refusal is cached
# nowhere either.
_NO_CACHE = "no-cache, no-store, max-age=0, must-revalidate"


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


def not_found() -> Response:
    """The lending port's 404 (``LendingGate.notFound``): the same bytes whatever the cause, so nothing tells a secret
    no entry holds from a path beside the entry, a pod that lends nothing or the entry's path on another port; its type
    exactly ``application/problem+json``, and no header of the pod's."""
    return Response(_NOT_FOUND, 404, media_type="application/problem+json")


_OPENAI_UNAUTHORIZED = ('{"error":{"message":"unauthorized","type":"invalid_request_error","param":null,'
                        '"code":"invalid_api_key"}}')


def unauthorized(public_url: str, path: str) -> Response:
    """The 401 of a request without a usable token (``SecurityConfig.unauthorized``): the challenge on every path, and
    the body in the format its caller reads, OpenAI's error object under a version's OpenAI base, where OpenAI's client
    reads its error from, the problem document everywhere else. The path alone picks the body; neither says why the
    token was refused."""
    if _OPENAI_PATHS.fullmatch(path):
        body, media_type = _OPENAI_UNAUTHORIZED, "application/json"
    else:
        body, media_type = '{"status":401,"title":"Unauthorized"}', "application/problem+json"
    return Response(body, 401, media_type=media_type,
                    headers={"WWW-Authenticate": f'Bearer resource_metadata="{public_url}'
                                                 '/.well-known/oauth-protected-resource"',
                             "Cache-Control": _NO_CACHE})


def _openai_error(refused: CompletionRefused) -> Response:
    """OpenAI's error object, with the refusal's status."""
    return Response(completions.error_body(refused), refused.status, media_type="application/json")


def _exchange_broke(airlock: Airlock, broken: BaseException) -> None:
    """Only an exchange that broke its contract raises out of the agent loop: a bug, logged by its class alone, since
    its message could quote the question or what the conversation held."""
    log.error("exchange failed for %s/%s: %s", airlock.space, airlock.id, type(broken).__name__)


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
    if not isinstance(message, str) or not question_rule.admits(message):
        raise _BadRequest(MESSAGE_INVALID)
    # The whole value, ASCII alone: $ would take a newline at its end.
    if conversation is not None and (not isinstance(conversation, str) or ID.fullmatch(conversation) is None):
        raise _BadRequest(CONVERSATION_INVALID)
    return message, conversation


def _query_value(request: Request, key: str) -> str | None:
    """The query's value of ``key``, None when not given. A key given twice is one value to Spring, the two joined by a
    comma, which no limit and no cursor holds, so neither is taken; Starlette would keep the last, so the values are
    joined here as Spring joins them."""
    values = request.query_params.getlist(key)
    return None if not values else values[0] if len(values) == 1 else ",".join(values)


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
    """The chat and the door, the one admission (``AirlockAdmissionService.Entrance``): the route a refusal's log line
    names, whether the version has this entrance at all (one without is unknown here), whom it lets in, and the line of
    a refusal from what admission knows when it refuses: when it began, the line's user, the token's person, the reason
    and the time it took."""

    route: str
    opens: bool
    failure: Callable
    refusal: Callable


def spans(route: str, server_name: str, name: str, p: dict, method: str = "POST", parent: Context | None = None):
    """A request's spans: the server's and, under it, the exchange's (``aisolate.trace.exchange``), named for the chat,
    the door or the lending entry. Their trace is one of their own, as a caller's traceparent is never read, unless
    ``parent`` is given: the context the lending entry takes from a proven pod's request. Answers the exchange's span
    and the end of both, which a status of 500 or more marks failed."""
    server_span = tracing.tracer.start_span(server_name, context=context.Context() if parent is None else parent,
                                            attributes={"http.route": route, "http.request.method": method})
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


async def sealing_key_of(audit_log: audit.AuditLog, airlock: Airlock, subject: str) -> SealingKey | None:
    """``audit_log.sealing_key`` of the asker, run where it cannot hold up others. A pod that does not seal, and a key
    it keeps, are answered on the event loop. Only a key it does not keep leaves it, for the key client's own threads: a
    first key takes the backend about a second to make, and a backend that does not answer holds those alone, never the
    loop's default executor, which resolves host names for every exchange."""
    if not audit_log.seals:
        return None
    kept = audit_log.kept_sealing_key(subject)
    if kept is not None:
        return kept
    return await asyncio.get_running_loop().run_in_executor(
        audit_log.keys.threads, audit_log.sealing_key, airlock.space, airlock.id, airlock.version, subject)


async def buffer_then_key(audit_log: audit.AuditLog, airlock: Airlock, user, exchange_span, admission_span,
                          unavailable: Callable[[], Response],
                          between: Callable[[], None] | None = None) -> SealingKey | None:
    """No exchange and no call without its record, the one place it is held: the buffer, then ``between`` (the chat's
    check of the version, whose 404 writes no line), then, the request described on both spans, the asker's audit key
    by the token's sub, before any check that writes a line, since a refusal's line is sealed for its asker too.

    ``AuditUnavailableException`` holding ``unavailable()``, the caller's own 503, when the buffer is full or the key
    cannot be had on a pod that fails closed. Answers the key: None when the pod does not seal, or could not have it and
    does not fail closed."""
    if not audit_log.accepting():
        raise AuditUnavailableException(unavailable())
    if between is not None:
        between()
    for target in (exchange_span, admission_span):
        for key, value in tracing.describe(airlock).items():
            tracing.tag(target, key, value)
    tracing.tag(exchange_span, "aisolate.client", user.azp)
    tracing.tag(admission_span, "aisolate.admitted", True)
    try:
        # The person is the token's sub: an e-mail can change hands, a sub cannot
        return await sealing_key_of(audit_log, airlock, user.sub)
    except AuditKeyUnavailable:
        raise AuditUnavailableException(unavailable()) from None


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

    def served(space_id: str, airlock_id: str, version: str, path: str, opens: bool = True) -> None:
        """The version this pod serves under that label, in that space, with the entrance asked for (``opens``), else
        404: a version without the entrance is unknown here."""
        if (airlock_id, version, space_id) != (airlock.id, airlock.version, airlock.space) or not opens:
            raise AirlockNotFoundException(problem(404, "unknown airlock", path))

    def failure(user) -> str | None:
        """The chat's admission (``Principal.admissionFailure``): the roles, callers and clients, then a draft's
        testers; None when admitted, else why not."""
        return user.admission_failure(airlock.roles, airlock.callers, airlock.clients, testers=airlock.testers)

    def forbidden(user, reason: str, method: str, route: str, path: str) -> ForbiddenException:
        """The 403, its reason in the pod's log, which names the airlock and the route the request matched and never
        the person or the request's path: a history request's path holds the conversation's id, which no line may
        carry."""
        # the reason, not the token's shape, picks the text: a machine client can be refused on its roles too
        who = {"role": f"roles [{', '.join(sorted(user.roles))}] from client {_java(user.azp)}",
               "client": f"client {_java(user.azp)}",
               "tester": f"client {_java(user.azp)}: not a tester of draft {airlock.version}"}[reason]
        log.warning("403 %s %s: %s/%s does not admit %s", method, route, airlock.space, airlock.id, who)
        return ForbiddenException(problem(403, "forbidden", path))

    async def admit(space_id: str, airlock_id: str, version: str, user, path: str, exchange_span,
                    entrance: _Entrance) -> SealingKey | None:
        """In this order: the buffer (503), the airlock version, which must have this entrance (404), the asker's audit
        key (503), the token's roles and client, then a draft's testers (403). The key is asked once the version is
        known, since a 404 writes no line, and before the roles, since a refusal's line is sealed for its asker too.
        Answers the key the exchange's line is sealed with: None when the pod does not seal, or could not have the key
        and does not fail closed."""
        with tracing.span("admission") as span:
            began = datetime.now(UTC)
            started = time.monotonic()
            sealing_key = await buffer_then_key(
                audit_log, airlock, user, exchange_span, span, lambda: problem(503, "audit unavailable", path),
                lambda: served(space_id, airlock_id, version, path, entrance.opens))
            reason = entrance.failure(user)
            if reason is not None:
                tracing.tag(span, "aisolate.admitted", False)
                tracing.tag(span, "aisolate.reason", reason)
                tracing.tag(exchange_span, "aisolate.outcome", "refused")
                # the e-mail claim as sent, an empty one too: the sub only of a token without one, as Java writes it
                asked_by = user.email if user.email is not None else user.sub
                audit_log.record(entrance.refusal(began, asked_by, user, reason,
                                                  int((time.monotonic() - started) * 1000)), sealing_key)
                raise forbidden(user, reason, "POST", entrance.route, path)
            return sealing_key

    async def admit_question(space_id: str, airlock_id: str, version: str, user, question: str,
                             conversation: str | None, path: str, exchange_span, *, route: str = CHAT_ROUTE,
                             request_format: audit.RequestFormat = audit.CHAT) -> SealingKey | None:
        """A question, whatever its route and format (``AirlockAdmissionService.admit``): :func:`admit` at the chat's
        entrance, its refusal's line naming ``question`` and ``conversation`` as an exchange's does.

        ``route`` is the one the request matched, which a 403 names in the pod's log; ``request_format`` how the
        request came, which a refusal's line names as an exchange's does."""
        return await admit(space_id, airlock_id, version, user, path, exchange_span, _Entrance(
            route,
            True,
            failure,
            lambda began, asked_by, user, reason, ms: audit.refusal(
                began, tracing.trace_id(), airlock.space, airlock.id, airlock.version, airlock.revision, asked_by,
                user.azp, conversation, question, reason, ms, request_format=request_format)))

    def admit_to_history(space_id: str, airlock_id: str, version: str, user, method: str, route: str,
                         path: str) -> None:
        """H4's checks 3 and 4: the version (404), then the roles, callers and clients, and a draft's testers (403),
        exactly as a question is admitted: at the chat's entrance, never the door's, since a call at the door belongs to
        no conversation. No audit key is asked, no line written and the audit buffer not looked at (decision 2): the
        audit trail records exchanges, and reading one's own history is none, so a trail that cannot keep a line does
        not keep a person from their history."""
        served(space_id, airlock_id, version, path)
        reason = failure(user)
        if reason is not None:
            raise forbidden(user, reason, method, route, path)

    def manager_for(user) -> Manager:
        return Manager(SdkPrincipal(user.sub, user.email, frozenset(user.roles)),
                       AirlockRef(airlock.space, airlock.id, airlock.version, airlock.revision), pools, llms)

    async def chat(request: Request) -> Response:
        path = request.url.path
        user = await principal_of(request)
        if user is None:
            return unauthorized(settings.public_url, path)
        try:
            message, requested = _chat_request(await request.body())
        except _BadRequest as invalid:
            return problem(400, str(invalid), path)
        p = request.path_params
        token = bearer(request.headers.get("authorization"))
        as_json = request.headers.get("accept", "").strip() == "application/json"
        exchange_span, end = spans(CHAT_ROUTE, _SERVER_SPAN, "exchange", p)
        attached = context.attach(trace.set_span_in_context(exchange_span))
        try:
            try:
                sealing_key = await admit_question(p["spaceId"], p["airlockId"], p["version"], user, message,
                                                   requested, path, exchange_span)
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
                    # Its line is written; the bug shows here, and the person is told what any failure tells.
                    _exchange_broke(airlock, broken)
                    end(500, broken)
                    return problem(500, prompts.ERROR_COULD_NOT_COMPLETE, path)
                end(200)
                # As Jackson writes it to bytes: the conversation records this very text
                return Response(jsonw.dumps_utf8(answer), media_type="application/json")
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
            return unauthorized(settings.public_url, path)
        if request.method != "POST":
            return door.method_not_allowed()
        if not door.takes(request.headers.get("content-type")):
            return door.unsupported_media_type()
        message = await door.read(request)
        if isinstance(message, Response):
            return message
        p = request.path_params
        door_span, end = spans(door.DOOR_ROUTE, _DOOR_SERVER_SPAN, "door", p)
        door_entrance = _Entrance(
            door.DOOR_ROUTE,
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

    async def history(request: Request) -> Response:
        """H4: a person's own conversations in the version this pod serves. The person is the token's ``sub``, which
        the backend reads from the token itself: no parameter names anyone. Every answer, refusals included, carries
        ``no-store``."""
        user = await principal_of(request)
        if user is None:
            return unauthorized(settings.public_url, request.url.path)
        conversation_id = request.path_params.get("id")
        route = HISTORY_ROUTE if conversation_id is None else CONVERSATION_ROUTE
        # Every request starts a trace of its own: a caller's traceparent is never read. Named by the route, never
        # the path, which holds the conversation's id.
        server_span = tracing.tracer.start_span(f"http {request.method.lower()} {route}", context=context.Context(),
                                                attributes={"http.route": route, "http.request.method": request.method})
        status = 500
        try:
            try:
                response = await serve_history(request, user, route, conversation_id)
            except _Refused as refused:
                response = refused.response
            response.headers["Cache-Control"] = _NO_STORE
            status = response.status_code
            return response
        finally:
            server_span.set_attribute("http.response.status_code", status)
            if status >= 500:
                server_span.set_status(trace.Status(trace.StatusCode.ERROR))
            server_span.end()

    async def serve_history(request: Request, user, route: str, conversation_id: str | None) -> Response:
        """H4 from its second check on, the token being valid; raises the version's 404 and admission's 403."""
        path = request.url.path
        # HEAD is a GET whose body is not sent, as Spring serves it
        method = "DELETE" if request.method == "DELETE" else "GET"
        if method == "GET":
            # A delete takes neither: keys of its query are ignored, as any key nobody reads
            limit, cursor = _query_value(request, "limit"), _query_value(request, "cursor")
            if limit is not None and not (_LIMIT.fullmatch(limit) and int(limit) <= _MAX_LIMIT):
                return problem(400, "limit", path)
            if cursor is not None and not _CURSOR.fullmatch(cursor):
                return problem(400, "cursor", path)
        else:
            limit = cursor = None
        p = request.path_params
        admit_to_history(p["spaceId"], p["airlockId"], p["version"], user, request.method, route, path)
        if not airlock.keeps_conversations or conversations.backend is None:
            return problem(404, "no conversation history", path)
        # Checked before it goes into the backend's URL: an id that is none names no conversation
        if conversation_id is not None and conversation_id != DEFAULT_ID and not ID.fullmatch(conversation_id):
            return problem(404, "no such conversation", path)
        token = bearer(request.headers.get("authorization"))
        status, body = await conversations.backend.history(method, airlock, token, conversation_id, limit, cursor)
        if status == 200:
            return Response(body, 200, media_type="application/json")
        if status == 204:
            return Response(status_code=204)
        # The backend refused the cursor: the pod checked the limit and the id, not what a cursor decodes to
        detail = {400: "cursor", 401: "token refused", 404: "no such conversation"}.get(
            status, "conversation history unavailable")
        return problem(status, detail, path)

    async def openai_completions(request: Request) -> Response:
        """A question in OpenAI's chat completion format (``AirlockOpenAi.completions``), in this order, the first that
        fails answering in OpenAI's format: the token (401); the path, which must name this pod's version (404), before
        the body is read; the body, its keys then its values (400), and the model (404), which write no line; then
        admission as for a question, the buffer and the person's audit key (503), roles, callers, clients and a
        draft's testers (403, its refusal line naming the format). The body is read whole, as the chat endpoint reads
        its own: the release's Ingress bounds it. Then the exchange, with the conversation the caller carries: none is
        opened at the backend, and nothing recorded."""
        path = request.url.path
        user = await principal_of(request)
        if user is None:
            return unauthorized(settings.public_url, path)
        p = request.path_params
        try:
            served(p["spaceId"], p["airlockId"], p["version"], path)
        except AirlockNotFoundException:
            return _openai_error(CompletionRefused.not_found())
        exchange_span, end = spans(OPENAI_COMPLETIONS_ROUTE, _OPENAI_SERVER_SPAN, "exchange", p)
        attached = context.attach(trace.set_span_in_context(exchange_span))
        try:
            # When it arrived and the trace it runs in: the completion's created and its id
            header = completions.header(tracing.trace_id(exchange_span), datetime.now(UTC), airlock.id)
            try:
                asked = completions.parse_request(await request.body(), airlock.id)
                # The request names no conversation: the one it carries has no id
                sealing_key = await admit_question(p["spaceId"], p["airlockId"], p["version"], user, asked.question,
                                                   None, path, exchange_span, route=OPENAI_COMPLETIONS_ROUTE,
                                                   request_format=asked.request_format())
            except CompletionRefused as refused:
                # Its code and status alone: its caller's sentence and its param may name a key the caller chose
                log.warning("openai request refused: %s", refused)
                end(refused.status, refused)
                return _openai_error(refused)
            except _Refused as refused:
                # Admission logged a 403's reason, naming the route
                openai_refusal = _as_openai(refused)
                end(openai_refusal.status, refused)
                return _openai_error(openai_refusal)
            token = bearer(request.headers.get("authorization"))
            if asked.stream:
                return _openai_stream(agent, airlock, asked, manager_for(user), user.azp, token, header,
                                      exchange_span, end, sealing_key)
            return await _openai_plain(agent, airlock, asked, manager_for(user), user.azp, token, header,
                                       exchange_span, end, sealing_key)
        finally:
            context.detach(attached)

    async def openai_models(request: Request) -> Response:
        """OpenAI's model list (``AirlockOpenAi.models``): the version's one model, the airlock's id. After the token
        (401) and the path (404), admitted as a request of the person's history is: no line, no audit key and no look
        at the buffer, since listing a model is no exchange; a person the airlock does not admit is 403 all the
        same."""
        path = request.url.path
        user = await principal_of(request)
        if user is None:
            return unauthorized(settings.public_url, path)
        p = request.path_params
        try:
            served(p["spaceId"], p["airlockId"], p["version"], path)
        except AirlockNotFoundException:
            return _openai_error(CompletionRefused.not_found())
        # GET, or HEAD, which Starlette serves here too: named as the request came, as a history request is
        exchange_span, end = spans(OPENAI_MODELS_ROUTE, f"http {request.method.lower()} {OPENAI_MODELS_ROUTE}",
                                   "exchange", p, request.method)
        try:
            admit_to_history(p["spaceId"], p["airlockId"], p["version"], user, request.method, OPENAI_MODELS_ROUTE,
                             path)
        except _Refused as refused:
            openai_refusal = _as_openai(refused)
            end(openai_refusal.status, refused)
            return _openai_error(openai_refusal)
        end(200)
        return Response(completions.model_list([airlock.id]), media_type="application/json")

    async def protected_resource(request: Request) -> Response:
        return Response(jsonw.dumps({"resource": settings.public_url, "authorization_servers": [settings.issuer],
                                     "scopes_supported": ["aisolate"], "resource_name": "AIsolate",
                                     "tls_client_certificate_bound_access_tokens": False}),
                        media_type="application/json")

    async def anything_else(request: Request) -> Response:
        if await principal_of(request) is None:
            return unauthorized(settings.public_url, request.url.path)
        return problem(404, None, request.url.path)

    methods = ["GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS"]
    app = Starlette(
        routes=[Route(CHAT_ROUTE, chat, methods=["POST"]),
                # Every method but OPTIONS, which CORS answers: the door says 405 to the others itself, as the Java pod,
                # where the catch-all would say 404
                Route(door.DOOR_ROUTE, mcp, methods=["GET", "POST", "PUT", "DELETE", "PATCH", "HEAD"]),
                Route(HISTORY_ROUTE, history, methods=["GET", "DELETE"]),
                Route(CONVERSATION_ROUTE, history, methods=["GET", "DELETE"]),
                Route("/.well-known/oauth-protected-resource", protected_resource, methods=["GET"]),
                # Before the catch-all, which answers every other path under the OpenAI base, a method these do not
                # take among them
                Route(OPENAI_COMPLETIONS_ROUTE, openai_completions, methods=["POST"]),
                Route(OPENAI_MODELS_ROUTE, openai_models, methods=["GET"]),
                Route("/{path:path}", anything_else, methods=methods)],
        lifespan=lambda app: tools_door.run(),
        middleware=[Middleware(_LendingPathClosed),
                    Middleware(_RevisionHeader, revision=airlock.revision),
                    # DELETE: the sample chat deletes a person's conversation from its own origin
                    Middleware(CORSMiddleware, allow_origin_regex=_origins(settings.cors_origins),
                               allow_methods=["GET", "POST", "PUT", "DELETE", "OPTIONS"],
                               allow_headers=["Authorization", "Content-Type", "Accept", "If-Match"],
                               expose_headers=["AIsolate-Cluster"], max_age=3600)])
    return app


def _as_openai(refused: _Refused) -> CompletionRefused:
    """Admission's refusal, in OpenAI's format: the buffer or the person's key (503), the version (404), or the person
    (403)."""
    if isinstance(refused, AuditUnavailableException):
        return CompletionRefused.audit_unavailable()
    if isinstance(refused, AirlockNotFoundException):
        return CompletionRefused.not_found()
    return CompletionRefused.forbidden()


async def _openai_plain(agent, airlock, asked, manager, client, token, header, exchange_span, end,
                        sealing_key) -> Response:
    """One ``chat.completion``, once the exchange has run to its line; or 502 ``exchange_failed`` with the airlock's
    own sentence."""
    events: list[dict] = []
    try:
        model = await agent.answer_user_message(airlock, asked.question, manager, client, events.append, token,
                                                exchange_span, sealing_key, conversation=asked.conversation(),
                                                request_format=asked.request_format())
        answer = chat_answer(events, airlock.revision, tracing.trace_id(exchange_span))
    except ExchangeFailed as failed:
        end(502, failed)
        return _openai_error(CompletionRefused.exchange_failed(failed.error["message"]))
    except Exception as broken:  # noqa: BLE001 - an exchange that broke its contract: a bug
        _exchange_broke(airlock, broken)
        end(502, broken)
        return _openai_error(CompletionRefused.exchange_failed(prompts.ERROR_COULD_NOT_COMPLETE))
    end(200)
    # The chat endpoint's JSON answer in the very bytes that endpoint writes
    return Response(completions.completion(header, answer["answer"], model["input_tokens"], model["output_tokens"],
                                           jsonw.dumps_utf8(answer).encode("utf-8")),
                    media_type="application/json")


def _openai_stream(agent, airlock, asked, manager, client, token, header, exchange_span, end,
                   sealing_key) -> StreamingResponse:
    """OpenAI's stream (``AirlockCompletions``), opened before the model is asked, as the chat endpoint's: the answer
    as one content chunk when the exchange hands it over; once the exchange has ended, its line written, the last
    chunk with the usage and the answer document, then ``[DONE]``. An exchange that fails ends the stream with OpenAI's
    error object instead, its first failure alone, and no ``[DONE]``, so OpenAI's client raises an error rather than
    return an empty answer. A caller who leaves stops the writes, never the exchange, which runs on to its line, as
    :func:`_stream` runs it."""
    loop = asyncio.get_running_loop()
    queue: asyncio.Queue = asyncio.Queue()
    finished = object()
    events: list[dict] = []
    failed = False

    def send(data: str) -> None:
        loop.call_soon_threadsafe(queue.put_nowait, data)

    def fail(sentence: str) -> None:
        """The error object as the stream's last event; nothing is sent after it."""
        nonlocal failed
        if not failed:
            failed = True
            send(completions.error_body(CompletionRefused.exchange_failed(sentence)).decode("utf-8"))

    def emit(event: dict) -> None:
        # On the event loop, or on the thread of a handler that adds evidence: kept at once, so the document made after
        # the exchange holds every event, and sent in the order emitted
        events.append(event)
        if event["type"] == "answer_chunk" and not failed:
            send(completions.content_chunk(header, event["content"]))
        elif event["type"] == "error":
            fail(event["message"])

    async def run() -> None:
        broken = None
        try:
            model = await agent.answer_user_message(airlock, asked.question, manager, client, emit, token,
                                                    exchange_span, sealing_key, conversation=asked.conversation(),
                                                    request_format=asked.request_format())
            if not failed:
                document = jsonw.dumps_utf8(chat_answer(events, airlock.revision, tracing.trace_id(exchange_span)))
                send(completions.last_chunk(header, model["input_tokens"], model["output_tokens"],
                                            document.encode("utf-8")))
                send(completions.DONE)
        except Exception as bug:  # noqa: BLE001 - an exchange that broke its contract: a bug
            _exchange_broke(airlock, bug)
            broken = bug
            # The stream's last event, unless the exchange already ended it with its own
            fail(prompts.ERROR_COULD_NOT_COMPLETE)
        finally:
            end(200, broken)
            loop.call_soon_threadsafe(queue.put_nowait, finished)

    task = asyncio.ensure_future(run())
    _RUNNING.add(task)
    task.add_done_callback(_RUNNING.discard)

    async def frames():
        while (data := await queue.get()) is not finished:
            yield f"data: {data}\n\n".encode("utf-8")

    return StreamingResponse(frames(), media_type="text/event-stream;charset=UTF-8",
                             headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"})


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
            # here.
            _exchange_broke(airlock, bug)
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


class _LendingPathClosed:
    """The lending entry's path on the pod's own port, as the lending port's filter answers it there: its 404, for
    every method, before any token is read; outside every other middleware, so it carries no header of the pod's."""

    def __init__(self, inner):
        self.inner = inner

    async def __call__(self, scope, receive, send):
        if scope["type"] == "http" and scope["path"] == LENDING_ROUTE:
            return await not_found()(scope, receive, send)
        await self.inner(scope, receive, send)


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
