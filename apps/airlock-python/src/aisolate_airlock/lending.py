"""The lending entry (``LendingController``, ``LendingGate``, ``LendingPort``): the tools this version lends to a
borrowing airlock, for the person that airlock's pod asks for, through MCP's streamable HTTP, stateless, as the door
serves its own. It answers the handshake, ``tools/list`` and ``tools/call``; nothing else runs, no model and no handler.
Its ASGI callable is served on the lending port alone, by a uvicorn server of its own in the pod's event loop
(``__main__``); the chat port answers its path with the lending port's 404 (``app.py``).

In this order, each step ending the request where it refuses:

1. the gate: the secret, given in exactly one field, whose hash exactly one entry of the version's lent.json holds,
   read for this request; then the path, ``/lending/mcp`` as the server decoded it. Anything else is the lending port's
   404 (``app.not_found``), with no line and no token read;
2. the token (401);
3. the method (405), the body's type (415), the version the borrowing pod states, given once and a version's label
   (400), the body's bound (413), the protocol header (400) and the message (400), as at the door: no line;
4. in the request's spans, whose parent is the proven pod's trace: a notification (202, nothing asked);
5. a method other than the three (``-32601``, no line);
6. the handshake, from a door with no tool;
7. a list: the tools lent to the borrower that the version and its MCP server list, in the lending's order, or none for
   a person the lending airlock does not admit, whose list asks the MCP server nothing (``-32603`` when the listing
   fails, no line);
8. for a call: the buffer (503), the person's audit key (503), then the person by the lending form of gate 2, a refused
   person answered with the MCP server's silent deny after one ``refusal`` line;
9. the listing (``-32603``, no line);
10. the tool, which must be lent to the borrower and listed (``-32602``, one line);
11. the person's limit, the door's own, counted with their calls through the door (``-32000``, one line);
12. the version's MCP server, whose call the door relays with the borrower's mark and records.

Each list and call goes through a door built for the request, whose session manager runs around that request alone.
Anything else that fails once the message is read is a bug: a 500, the failure logged by its type alone. The 503 and
the 500 are the Java entry's documents, ``title``, ``status`` and the 503's ``detail``.

The lending airlock's caller lists are never read: the borrowing airlock stands where they would. The secret never
reaches a log line, a span, an exception or anything behind the gate: the gate keeps the entry it proves, and drops the
secret's field from the request it hands on."""

from __future__ import annotations

import dataclasses
import logging
import time
from datetime import UTC, datetime

from aisolate_runtime import config, lent
from aisolate_runtime.identity import Unauthorized, bearer
from opentelemetry import context, trace
from opentelemetry.context import Context
from opentelemetry.trace.propagation.tracecontext import TraceContextTextMapPropagator
from starlette.requests import Request
from starlette.responses import Response
from starlette.types import ASGIApp, Receive, Scope, Send

from aisolate_airlock import app, audit, door, tracing
from aisolate_airlock.exchange import Airlock

log = logging.getLogger("aisolate_airlock.lending")

LENDING_PORT = 8082
SECRET_HEADER = "aisolate-lending"
VERSION_HEADER = "aisolate-borrowing-version"
NO_VERSION = "AIsolate-Borrowing-Version is required: a version's label"
"""What a request is told without a label: the stated version goes readable on its lines."""

_SECRET_FIELD = SECRET_HEADER.encode("ascii")
_VERSION_FIELD = VERSION_HEADER.encode("ascii")
_SERVER_SPAN = "http post " + app.LENDING_ROUTE
# The trace headers taken, from a proven request alone: baggage and B3 stay hidden
_TRACE_HEADERS = ("traceparent", "tracestate")
# Why the lending form of gate 2 refuses a person: never a client, which no list of it names
_PERSON_REFUSED = ("role", "tester")


def create_lending_app(airlock: Airlock, tool_server, verifier, audit_log: audit.AuditLog, settings: app.Settings,
                       limit: door.DoorLimit, directory: str | None) -> ASGIApp:
    """The entry's ASGI callable, which answers every method and path and has no lifespan: the gate, which answers the
    lending port's 404 itself, and behind it the entry, under ``x-aisolate-revision`` alone (no browser reaches the
    port, so no CORS). ``tool_server`` is the version's MCP client, the pod's own; ``verifier`` and ``settings`` the
    chat's; ``limit`` the door's, the same instance, so a person's calls through the door and through every borrower
    fill one window; ``directory`` the version's lending directory, whose lent.json is read at each request."""
    # The tools a door of the entry left out, said once per pod, though a door is built for each request
    left_out: set[str] = set()

    async def gate(scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            return
        holder = _proven(scope, directory)
        if holder is None or scope["path"] != app.LENDING_ROUTE:
            await app.not_found()(scope, receive, send)
            return
        # Proven: the value has done its work. Nothing behind the gate, Starlette's request, the SDK's transport or a
        # line that prints headers, holds it
        scope = {**scope, "headers": [(name, value) for name, value in scope["headers"] if name != _SECRET_FIELD]}

        async def entry(scope: Scope, receive: Receive, send: Send) -> None:
            response = await serve(Request(scope, receive), holder)
            await response(scope, receive, send)

        await app._RevisionHeader(entry, revision=airlock.revision)(scope, receive, send)

    async def serve(request: Request, holder: lent.Entry) -> Response:
        """Steps 2 to 12, for the borrowing airlock the gate proved."""
        began, started = datetime.now(UTC), time.monotonic()
        path = request.url.path
        token = bearer(request.headers.get("authorization"))
        try:
            user = await verifier.verify(token)
        except Unauthorized:
            return app.unauthorized(settings.public_url, path)
        if request.method != "POST":
            return door.method_not_allowed()
        if not door.takes(request.headers.get("content-type")):
            return door.unsupported_media_type()
        headers = request.scope["headers"]
        stated = _stated_version(headers)
        if stated is None:
            return door.problem_document(400, NO_VERSION)
        # Only now: a borrower's version is a label, so it can go readable on a line
        borrower = audit.borrower(holder.space, holder.airlock, stated)
        message = await door.read(request)
        if isinstance(message, Response):
            return message
        p = {"spaceId": airlock.space, "airlockId": airlock.id, "version": airlock.version}
        exchange_span, end = app.spans(app.LENDING_ROUTE, _SERVER_SPAN, "lending", p, parent=_trace_of(headers))
        tracing.tag(exchange_span, "aisolate.borrower", holder.airlock)
        caller = door.DoorCaller(user, token, None, began, started, message.tool, message.arguments, exchange_span,
                                 borrower)
        attached = context.attach(trace.set_span_in_context(exchange_span))
        try:
            try:
                response = await answer(request, message, holder, caller)
            except app.AuditUnavailableException as unavailable:
                # Step 8's 503: no lent call without its record
                end(503, unavailable)
                return unavailable.response
            except Exception as broken:  # noqa: BLE001 - an entry that broke its contract: a bug
                # By its class alone, as at the door: its message could quote what the call held. A failure within a
                # door's session manager comes wrapped in a group of one: named by what failed
                cause = _cause_of(broken)
                log.error("the lending entry of %s/%s/%s failed: %s", airlock.space, airlock.id, airlock.version,
                          type(cause).__name__)
                end(500, cause)
                return door.problem_document(500)
            end(response.status_code)
            return response
        finally:
            context.detach(attached)

    async def answer(request: Request, message: door.DoorRequest, holder: lent.Entry,
                     caller: door.DoorCaller) -> Response:
        """Steps 4 to 12."""
        if message.notification:
            return Response(status_code=202)
        if message.method not in door.SERVED:
            return door.method_not_found(message)
        if message.method == "initialize":
            return await through(lent_door(()), caller, message, request)
        if message.method == "tools/list":
            # A list leaves no line, so it asks neither the buffer nor the key
            admitted = failure(caller.user) is None
            return await through(lent_door(holder.tools if admitted else ()), caller, message, request)
        caller, refused = await admit_call(caller)
        built = lent_door(holder.tools)
        if refused is not None:
            # Judged before the tool: a person refused learns nothing of what is lent. The door's MCP server answers
            # the silent deny, so it is written as every call's answer is
            silent_deny = built.refuse_silently(caller, refused)
            async with built.run():
                return await built.handed_over(caller, message, request, answer=silent_deny)
        return await through(built, caller, message, request)

    async def through(built: door.Door, caller: door.DoorCaller, message: door.DoorRequest,
                      request: Request) -> Response:
        """A request through a door built for it: its tools listed, then the door's own checks, as at the door (steps
        9 to 11), then the SDK's answer (step 12), the door's session manager run around it alone."""
        refused = built.refusal(caller, message, await built.add_tools(caller.bearer))
        if refused is not None:
            return refused
        async with built.run():
            return await built.handed_over(caller, message, request)

    async def admit_call(caller: door.DoorCaller) -> tuple[door.DoorCaller, str | None]:
        """Step 8 (``AirlockAdmissionService.admitLentCall``): the buffer, then the person's audit key, as the chat's
        admission asks them (``app.buffer_then_key``), each refusing with the Java entry's 503; then the person by the
        lending form of gate 2. Answers the caller with the key its lines are sealed with, and why the person is
        refused, None when admitted; reports to the ``admission`` span as the door's admission does, and writes no
        line."""
        user = caller.user
        with tracing.span("admission") as span:
            sealing_key = await app.buffer_then_key(audit_log, airlock, user, caller.span, span,
                                                    lambda: door.problem_document(503, "audit unavailable"))
            reason = failure(user)
            if reason is not None:
                if reason not in _PERSON_REFUSED:
                    # A refusal's line takes its reason from a closed set: anything else is a bug, answered 500
                    raise ValueError(f"the lending form of gate 2 refuses for role or tester, not {reason}")
                tracing.tag(span, "aisolate.admitted", False)
                tracing.tag(span, "aisolate.reason", reason)
            return dataclasses.replace(caller, sealing_key=sealing_key), reason

    def failure(user) -> str | None:
        """Gate 2's lending form (``Principal.lendingAdmissionFailure``): the roles and the machine clients, then a
        draft's testers; None when admitted, else why not."""
        return user.lending_admission_failure(airlock.roles, airlock.clients, testers=airlock.testers)

    def lent_door(tools: tuple[str, ...]) -> door.Door:
        """A door for one request, its tools those lent that the version lists, in the lending's order."""
        return door.Door(airlock, tool_server, audit_log, limit, tools=tuple(tools), left_out=left_out)

    return gate


def _proven(scope: Scope, directory: str | None) -> lent.Entry | None:
    """The entry the request's secret proves, from the file read for this request; None unless the request holds the
    secret's field exactly once, counted in its raw header list, so two fields are two whatever each holds."""
    fields = [value for name, value in scope["headers"] if name == _SECRET_FIELD]
    if len(fields) != 1:
        return None
    # As the server handed the value on: latin-1 takes every byte, and a byte outside the secret's alphabet is no secret
    return lent.read(directory).holder_of(fields[0].decode("latin-1"))


def _stated_version(headers: list[tuple[bytes, bytes]]) -> str | None:
    """The version the borrowing pod states: given in exactly one field and a version's label, else None."""
    fields = [value for name, value in headers if name == _VERSION_FIELD]
    if len(fields) != 1:
        return None
    stated = fields[0].decode("latin-1")
    return stated if config.VERSION_LABEL.fullmatch(stated) else None


def _cause_of(failure: BaseException) -> BaseException:
    """What failed: the one exception of a group of one, unwrapped as deep as it goes; any other failure itself."""
    while isinstance(failure, BaseExceptionGroup) and len(failure.exceptions) == 1:
        failure = failure.exceptions[0]
    return failure


def _trace_of(headers: list[tuple[bytes, bytes]]) -> Context:
    """The proven pod's trace, from ``traceparent`` and ``tracestate`` alone, so the lending pod's spans join the
    borrowing exchange's trace; an empty context, a trace of the pod's own, without a valid one."""
    carrier: dict[str, list[str]] = {}
    for name, value in headers:
        text = name.decode("latin-1")
        if text in _TRACE_HEADERS:
            carrier.setdefault(text, []).append(value.decode("latin-1"))
    return TraceContextTextMapPropagator().extract(carrier, context=Context())
