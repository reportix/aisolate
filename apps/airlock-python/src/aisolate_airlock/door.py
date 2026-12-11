"""The door to an airlock version's tools (``DoorController``, ``DoorRequest``, ``DoorCalls``, ``DoorLimit``,
``DoorConfig``, ``DoorErrors``): MCP's streamable HTTP, stateless, at the handshake era's protocol versions, for the
OAuth clients the airlock names as its tool callers. It answers the handshake, ``tools/list`` and ``tools/call``;
nothing else runs, no model and no handler.

The pod's route reads, checks and admits each request (``app.py``); what is left goes to the SDK's low-level server
through its stateless session manager, on the request's own context, so a tool's call runs under the door's span with
the caller the route admitted. The SDK writes the handshake, the list and a call's envelope; every refusal is the
door's own, worded as the Java door words it.

The lending entry (``lending.py``) builds a door of its own for each request, its tools those lent to the borrowing
airlock, and names the borrower on the request's ``DoorCaller``: its call is relayed with the borrower's mark and
recorded with it."""

from __future__ import annotations

import asyncio
import collections
import json
import logging
import re
import threading
import time
from dataclasses import dataclass
from datetime import datetime
from http import HTTPStatus
from typing import Any

import mcp_types as types
from aisolate_runtime.identity import Principal
from mcp.server.lowlevel import Server
from mcp.server.streamable_http_manager import StreamableHTTPSessionManager
from starlette.requests import Request
from starlette.responses import Response

from aisolate_airlock import audit, jsonw, tracing
from aisolate_airlock.evidence import ToolEvidence
from aisolate_airlock.mcp_client import REJECTED, UNREACHABLE, ToolCallFailedException, category_of
from aisolate_airlock.seal import SealingKey

log = logging.getLogger("aisolate_airlock.door")

# The SDK's server logs at INFO and WARNING what callers send (a notification's method, a session's id) beside its own
# comings and goings: kept off stdout, where a line could read as audit, as the Java pod's logback rule keeps its SDK's.
# Its errors still show.
logging.getLogger("mcp").setLevel(logging.ERROR)

DOOR_ROUTE = "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/mcp"
MAX_BODY_BYTES = 65_536
"""A request's bound, in bytes: a call's arguments, not a document."""
PROTOCOL_VERSIONS = ("2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25")
"""The handshake era's versions, the latest last. The 2026-07-28 era is not spoken here."""
TOOLS_CALL = "tools/call"
SERVED = frozenset({"initialize", "tools/list", TOOLS_CALL})
"""The methods the door serves; every other is not found."""
LISTING = frozenset({"tools/list", TOOLS_CALL})
"""The methods that need the version's tools listed."""
UNREADABLE = "the tool server's answer could not be read"
"""An answer that is no evidence: what was in it stays with the pod."""

PARSE_ERROR = (-32700, "Parse error")
INVALID_REQUEST = (-32600, "Invalid Request")
INVALID_PARAMS = (-32602, "Invalid params")
MAX_ARGUMENTS_DEPTH = jsonw.MAX_DEPTH - 3
"""How deep a call's arguments may nest, the arguments themselves the first level (``DoorRequest.MAX_ARGUMENTS_DEPTH``):
as deep as the call's line holds them. Jackson writes 500 levels at most, as many as it reads, and the line puts three
above them (the line, its ``tools`` and the call's entry), one more than the request does, so the Java pod could not
write the line of arguments one level deeper. This pod's writer has no such limit, yet refuses them as that one does:
when the request is read, so that the two runtimes relay and record the same calls."""

# MCP's tool names, matched against the whole name: an explicit ASCII class, never \w, which takes any letter
_TOOL_NAME = re.compile(r"[A-Za-z0-9_.-]{1,128}")
# The ids the Java SDK can answer: a string, an Integer or a Long
_LONG = range(-(2 ** 63), 2 ** 63)


def is_tool_name(name: str) -> bool:
    """Whether this is a tool name in MCP's grammar: what a call may name, and so what the door may list."""
    return _TOOL_NAME.fullmatch(name) is not None


class Malformed(Exception):
    """A body the door refuses before admission: the HTTP status and the JSON-RPC error it answers. Its message is the
    error's, never the body's text."""

    def __init__(self, status: int, error: tuple[int, str]):
        super().__init__(error[1])
        self.status = status
        self.error = error


@dataclass(frozen=True)
class DoorRequest:
    """One JSON-RPC message to the door, read before anything else is asked of it (``DoorRequest``): what admission
    and the door's own checks need. ``id`` is a string or an integer that fits a long, None for a notification;
    ``tool`` and ``arguments`` are a ``tools/call``'s, the arguments as sent (decimals exact, ``{}`` when it sends
    none), None for any other method; ``protocol_version`` is the version an ``initialize`` offers, when it offers one
    as text."""

    id: int | str | None
    method: str
    tool: str | None
    arguments: dict | None
    notification: bool
    protocol_version: str | None = None

    @staticmethod
    def parse(body: bytes) -> DoorRequest:
        """``Malformed`` 400 with ``-32700`` for bytes that are no UTF-8 (read strictly: a refused call's sealed
        arguments are those sent) or no JSON, as Jackson reads it; ``-32600`` for no one request object (a batch, no
        ``"jsonrpc": "2.0"``, no string ``method``, an id that is no string nor integer within a long); ``-32602`` for a
        ``tools/call`` without a string ``name`` in MCP's grammar, with ``arguments`` that are no object, or with
        ``arguments`` nested deeper than :data:`MAX_ARGUMENTS_DEPTH`."""
        try:
            message = jsonw.read_text(body.decode("utf-8"))
        except ValueError:  # UnicodeDecodeError among them
            raise Malformed(400, PARSE_ERROR) from None
        if (not isinstance(message, dict) or message.get("jsonrpc") != "2.0"
                or not isinstance(message.get("method"), str)):
            raise Malformed(400, INVALID_REQUEST)
        notification = "id" not in message
        id_ = None if notification else _id(message["id"])
        method, params = message["method"], message.get("params")
        if method != TOOLS_CALL:
            offered = params.get("protocolVersion") if method == "initialize" and isinstance(params, dict) else None
            return DoorRequest(id_, method, None, None, notification, offered if isinstance(offered, str) else None)
        if (not isinstance(params, dict) or not isinstance(params.get("name"), str) or not is_tool_name(params["name"])
                or ("arguments" in params and not isinstance(params["arguments"], dict))):
            raise Malformed(400, INVALID_PARAMS)
        # Arguments the line could not hold would be relayed with no record of them: refused here, as arguments that
        # are no object are, so nothing after the reading sees the call
        if jsonw.depth(params.get("arguments", {})) > MAX_ARGUMENTS_DEPTH:
            raise Malformed(400, INVALID_PARAMS)
        return DoorRequest(id_, method, params["name"], params.get("arguments", {}), notification)


def _id(value) -> int | str:
    """MCP's ids: a string or an integer, never null; a Python ``bool`` is an ``int`` and no id."""
    if isinstance(value, str) or (isinstance(value, int) and not isinstance(value, bool) and value in _LONG):
        return value
    raise Malformed(400, INVALID_REQUEST)


class DoorLimit:
    """How many calls a person may make through this pod's door (``DoorLimit``): its share of the install's figure in
    any 60 seconds, by the token's ``sub``. A version runs several pods, which keep no state with one another, so each
    admits ``max(1, calls_per_minute // pods)``: together they never pass the install's figure.

    The window slides: a call is admitted when fewer than the share were admitted in the 60 seconds before it, a call
    made exactly 60 seconds earlier no longer among them. A refused call is not counted. A person whose window is empty
    is forgotten, so the pod holds only those who called in the last minute."""

    WINDOW = 60.0

    def __init__(self, calls_per_minute: int, pods: int, clock=time.monotonic):
        """``ValueError`` for a figure below one or no pod: no install renders either, so the pod does not start."""
        if calls_per_minute < 1:
            raise ValueError(f"AISOLATE_TOOLS_CALLS_PER_MINUTE must be at least 1, not {calls_per_minute}")
        if pods < 1:
            raise ValueError(f"AISOLATE_TOOLS_PODS must be at least 1, not {pods}")
        self.calls_per_minute = calls_per_minute
        """The install's figure, never this pod's share: what a person is told they may make."""
        self.share = max(1, calls_per_minute // pods)
        self._clock = clock
        self._windows: dict[str, collections.deque[float]] = {}
        self._lock = threading.Lock()

    def try_acquire(self, subject: str) -> bool:
        """Admits one call of this person's, counting it, when their window has room; else counts nothing.
        ``subject`` is the token's ``sub``: an e-mail can change hands, a sub cannot."""
        with self._lock:
            now = self._clock()
            horizon = now - self.WINDOW
            for person in list(self._windows):
                calls = self._windows[person]
                # A call made at the horizon or before it is out of the window
                while calls and calls[0] <= horizon:
                    calls.popleft()
                if not calls:
                    del self._windows[person]
            calls = self._windows.setdefault(subject, collections.deque())
            if len(calls) < self.share:
                calls.append(now)
                return True
            return False

    def remembered(self) -> int:
        """How many people the pod holds a window for: those who called in the last minute."""
        with self._lock:
            return len(self._windows)


@dataclass(frozen=True)
class DoorCaller:
    """Who a request through the door comes from, as admission let it in (``DoorCaller``): the token's person and its
    bearer, the key its lines are sealed with, when the request began, what it calls, and the door's span. The route
    hands it to the SDK's handlers on the Starlette request's state.

    ``borrower`` is the airlock a request at the lending entry came from, as ``audit.borrower`` makes it; None at the
    door."""

    user: Principal
    bearer: str
    sealing_key: SealingKey | None
    began: datetime
    started: float
    tool: str | None
    arguments: dict | None
    span: Any
    borrower: dict | None = None

    @property
    def asker(self) -> str:
        """The line's user: the e-mail as the token sends it, its sub when it sends none."""
        return self.user.email if self.user.email is not None else self.user.sub


class Door:
    """One version's door: its MCP server, the SDK's low-level ``Server`` named ``<space>/<airlock>`` at the version,
    behind a stateless ``StreamableHTTPSessionManager`` writing JSON, whose ``run()`` the pod's lifespan enters; and
    the tools it serves, those its MCP server lists of the version's, listed at its first admitted request.

    With ``tools``, a door for one request at the lending entry, never kept: its tools those of ``tools`` the version
    lists, in that order, and its ``run()`` entered around that request alone. ``left_out`` holds the tools a door of
    the pod has said it leaves out, by version and tool, so that the entry's doors, one per request, say it once per
    pod; a door given none has a set of its own."""

    def __init__(self, airlock, tool_server, audit_log: audit.AuditLog, limit: DoorLimit,
                 tools: tuple[str, ...] | None = None, left_out: set[str] | None = None):
        self.airlock = airlock
        self.tool_server = tool_server
        self.audit_log = audit_log
        self.limit = limit
        self.tools = airlock.tools if tools is None else tuple(dict.fromkeys(t for t in tools if t in airlock.tools))
        self.server = Server(f"{airlock.space}/{airlock.id}", version=airlock.version, on_list_tools=self._list_tools,
                             on_call_tool=self._call_tool)
        # The SDK's own span would read a caller's traceparent from _meta and record a failing handler's message
        self.server.middleware = []
        self.manager = StreamableHTTPSessionManager(app=self.server, stateless=True, json_response=True)
        self._tools: list[types.Tool] | None = None
        self._served: frozenset[str] = frozenset()
        self._listing = asyncio.Lock()
        self._key = f"{airlock.space}/{airlock.id}/{airlock.version}"
        self._left_out = set() if left_out is None else left_out

    def run(self):
        """The session manager's lifetime: entered by the pod's lifespan, as uvicorn runs it; for a door of one
        request, around that request."""
        return self.manager.run()

    async def add_tools(self, bearer: str) -> str | None:
        """Lists the door's tools once: those its MCP server lists, in the door's order, each with the name,
        description and input schema the server gives it. A tool the server does not list is left out and logged, and
        so is one whose name is outside MCP's grammar, which no call could name. Asked at every admitted request until a
        listing succeeds, as the person who made it; a door with no tool asks nothing.

        None once the tools are listed; else the pod's fixed sentence of why the MCP server could not list them, the
        failure logged by its type alone."""
        if self._tools is not None:
            return None
        if not self.tools:
            self._tools = []
            return None
        async with self._listing:
            if self._tools is not None:
                return None
            try:
                listed = {}
                for spec in await self.tool_server.list_tools(bearer, self.airlock.pin):
                    listed.setdefault(spec.name, spec)
            except Exception as unlisted:  # noqa: BLE001 - only the type: the client's failures quote the request
                log.warning("the door of %s could not list its tools: %s", self._key, type(unlisted).__name__)
                # The client's own sentence, one of two; anything else it could carry is not passed on
                rejected = isinstance(unlisted, ToolCallFailedException) and str(unlisted) == REJECTED
                return REJECTED if rejected else UNREACHABLE
            tools, served = [], set()
            for name in self.tools:
                spec = listed.get(name)
                if not is_tool_name(name):
                    if self._first_left_out(name):
                        # Escaped as a JSON string, as the Java pod logs it: a newline in it would start a line of its
                        # own
                        log.warning("%s: tool %s is no MCP tool name, so its door leaves it out", self._key,
                                    jsonw.dumps(name))
                elif spec is None:
                    if self._first_left_out(name):
                        log.warning("%s: its MCP server does not list tool %s, so its door leaves it out", self._key,
                                    name)
                else:
                    try:
                        tools.append(types.Tool(name=name, description=spec.description,
                                                input_schema=json.loads(spec.input_schema)))
                        served.add(name)
                    except Exception as refused:  # noqa: BLE001 - a schema the SDK cannot take; the rest stay
                        if self._first_left_out(name):
                            log.warning("%s: tool %s is left out of its door: %s", self._key, name,
                                        type(refused).__name__)
            self._served = frozenset(served)
            self._tools = tools
            return None

    def _first_left_out(self, name: str) -> bool:
        """Whether this is the first time a door of the pod leaves the tool out, for this version: the lending entry's
        doors are built per request, and a misconfigured lending would otherwise be said at each one."""
        key = f"{self._key}/{name}"
        if key in self._left_out:
            return False
        self._left_out.add(key)
        return True

    def serves(self, tool: str) -> bool:
        """Whether the door serves this tool: one its version lists and its MCP server listed. Any other is unknown
        here, whether the version lists it or not."""
        return tool in self._served

    async def answer(self, caller: DoorCaller, message: DoorRequest, request: Request) -> Response:
        """The answer to an admitted request: in this order, the version's tools listed, a notification taken (202),
        the method (``-32601``), a failed listing (``-32603``), for a call its tool (``-32602``, one line) and the
        person's limit (``-32000``, one line); then the SDK's answer, the call relayed and recorded."""
        unlisted = await self.add_tools(caller.bearer)
        if message.notification:
            # A stateless server has nothing to learn from one: notifications/initialized is taken like any other
            return Response(status_code=202)
        if message.method not in SERVED:
            return method_not_found(message)
        refused = self.refusal(caller, message, unlisted)
        return refused if refused is not None else await self.handed_over(caller, message, request)

    def refusal(self, caller: DoorCaller, message: DoorRequest, unlisted: str | None) -> Response | None:
        """The door's own answer to a request of a method it serves, once :meth:`add_tools` answered ``unlisted``: a
        list or a call while its tools could not be listed (``-32603``), then for a call its tool (``-32602``, one line)
        and the person's limit (``-32000``, one line); None for a request it hands over."""
        if unlisted is not None and message.method in LISTING:
            return tools_unlisted(message, unlisted)
        if message.method == TOOLS_CALL:
            if not self.serves(message.tool):
                self.refuse(caller, "tool")
                return unknown_tool(message)
            # After the tool: a call the door would never relay takes nothing of the limit
            if not self.limit.try_acquire(caller.user.sub):
                self.refuse(caller, "limit")
                return limit_reached(message, self.limit)
        return None

    async def handed_over(self, caller: DoorCaller, message: DoorRequest, request: Request,
                          answer: types.CallToolResult | None = None) -> Response:
        """The SDK's answer, on this request's context. It reads the request the door read, no more: the id, the
        method, an ``initialize``'s offered version, a call's tool. A call's arguments stay the door's own reading,
        which the handler relays: the SDK's parser takes numbers as doubles, refuses a lone surrogate's escape and
        takes NaN, where the door reads as Jackson does. The caller travels on the request's state, which the SDK's
        request shares.

        ``answer``, when given, is a call's result the pod gives itself, in its MCP server's place: the handler
        answers it and relays nothing, so the SDK writes it as it writes the answer of any call."""
        request.state.door = caller
        request.state.answer = answer
        wire = _wire(message)
        headers = [(name, value) for name, value in request.scope["headers"]
                   if name not in (b"content-type", b"accept", b"content-length")]
        headers += [(b"content-type", b"application/json"), (b"accept", b"application/json"),
                    (b"content-length", str(len(wire)).encode("ascii"))]
        given = False

        async def receive():
            nonlocal given
            if not given:
                given = True
                return {"type": "http.request", "body": wire, "more_body": False}
            return await request.receive()

        status, body = 500, []

        async def send(event):
            nonlocal status
            if event["type"] == "http.response.start":
                status = event["status"]
            elif event["type"] == "http.response.body":
                body.append(event.get("body", b""))

        await self.manager.handle_request({**request.scope, "headers": headers}, receive, send)
        return Response(b"".join(body), status, media_type="application/json")

    async def _list_tools(self, ctx, params) -> types.ListToolsResult:
        return types.ListToolsResult(tools=list(self._tools or ()))

    async def _call_tool(self, ctx, params) -> types.CallToolResult:
        state = ctx.request.state
        return state.answer if state.answer is not None else await self.call(state.door)

    async def call(self, caller: DoorCaller) -> types.CallToolResult:
        """A call to a listed tool, once the door admitted it, checked its tool and counted it (``DoorCalls.call``):
        relayed to the version's MCP server as the caller, recorded in one ``tool_call`` line, and answered with the
        server's result, a result built afresh, never the server's own. A caller with a borrower is relayed with the
        borrower's mark and recorded with its borrower. Never raises: the SDK would answer an exception with its
        message."""
        a = self.airlock
        with tracing.span(f"tool {caller.tool}", {**tracing.describe(a), "aisolate.tool": caller.tool}) as span:
            result, entry = await self._answer(caller, span)
        outcome = "answered" if entry["error"] is None else "error"
        tracing.tag(caller.span, "aisolate.outcome", outcome)
        self.audit_log.record(audit.tool_call_line(caller.began, tracing.trace_id(caller.span), a.space, a.id,
                                                   a.version, a.revision, caller.asker, caller.user.azp, outcome,
                                                   entry, _ms(caller.started), borrower=caller.borrower),
                              caller.sealing_key)
        return result

    def refuse(self, caller: DoorCaller, reason: str) -> None:
        """A call the door refused after admission, for a tool it does not serve (``tool``) or past the person's limit
        (``limit``): one ``refusal`` line naming the tool and sealing the arguments as sent; at the lending entry also
        for the person (``role``) or a draft's testers (``tester``), the line naming the borrower. Never raises at the
        door; at the entry ``ValueError`` for a reason outside those four, which no caller passes: a bug, answered
        500."""
        a = self.airlock
        tracing.tag(caller.span, "aisolate.outcome", "refused")
        trace_id, ms = tracing.trace_id(caller.span), _ms(caller.started)
        if caller.borrower is None:
            line = audit.door_refusal(caller.began, trace_id, a.space, a.id, a.version, a.revision, caller.asker,
                                      caller.user.azp, caller.tool, caller.arguments, reason, ms)
        else:
            line = audit.lending_refusal(caller.began, trace_id, a.space, a.id, a.version, a.revision, caller.asker,
                                         caller.user.azp, caller.borrower, caller.tool, caller.arguments, reason, ms)
        self.audit_log.record(line, caller.sealing_key)

    def refuse_silently(self, caller: DoorCaller, reason: str) -> types.CallToolResult:
        """A lent call by a person the lending airlock does not admit (``role``, ``tester``): :meth:`refuse`'s line,
        as :meth:`refuse` writes it, then the MCP server's own silent deny, which the pod answers itself: an empty
        result, ``isError`` false, its text :func:`empty_evidence` and that text's parse as structured content. Nothing
        is relayed."""
        self.refuse(caller, reason)
        text = empty_evidence(self.airlock.revision)
        return types.CallToolResult(content=[types.TextContent(type="text", text=text)],
                                    structured_content=json.loads(text), is_error=False)

    def _who(self, caller: DoorCaller) -> str:
        """A call as the pod's log names it: the door's, or a lent one by its borrowing airlock, never its secret. The
        airlock escaped as a JSON string, as the Java pod logs it: the lent file's reader takes any non-empty string as
        that id, and a newline in it would start a line of its own."""
        if caller.borrower is None:
            return "the door's call"
        return f"the lent call from {jsonw.dumps(caller.borrower['airlock'])}"

    async def _answer(self, caller: DoorCaller, span) -> tuple[types.CallToolResult, dict]:
        """What the caller gets, and the call's entry on its line. What the caller gets is closed: the server's text
        and its parse, the server's own error sentence, or one of the pod's fixed sentences. What the relay or the
        reading raised is never passed on, nor logged beyond its type: the client's failures quote the request, the
        token included, and a parser's quote the rows."""
        tool = caller.tool
        borrower = None if caller.borrower is None else caller.borrower["airlock"]
        try:
            relayed = await self.tool_server.relay(tool, caller.arguments, caller.bearer, self.airlock.pin,
                                                   borrower=borrower)
        except ToolCallFailedException as unanswered:
            tracing.failed(span, unanswered)
            # The client's own sentence, one of two; anything else it could carry is not passed on
            return _failed(tool, None, REJECTED if str(unanswered) == REJECTED else UNREACHABLE, "failed")
        except Exception as broken:  # noqa: BLE001 - only the type: it may quote the request
            log.warning("%s to tool %s of %s failed: %s", self._who(caller), tool, self._key, type(broken).__name__)
            tracing.failed(span, broken)
            return _failed(tool, None, UNREACHABLE, "failed")
        if relayed.is_error:
            return _failed(tool, relayed.data_source, relayed.text, category_of(relayed.error))
        try:
            evidence = ToolEvidence.parse(relayed.text)
            # As the SDK writes JSON numbers, doubles: a number beyond one is exact in the text, which is the authority
            structured = json.loads(relayed.text)
            entry = audit.tool_entry(tool, caller.arguments, evidence.data_source, evidence.row_count,
                                     evidence.rule_version, evidence.rules if evidence.rules is not None else [],
                                     evidence.obligations_hash, evidence.sql_hash, audit.rows_hash(evidence.rows), None)
        except Exception as unreadable:  # noqa: BLE001 - its type alone: a parser's message quotes the rows
            log.warning("%s to tool %s of %s returned no evidence: %s", self._who(caller), tool, self._key,
                        type(unreadable).__name__)
            # As the chat records an answer it cannot read: failed, on no data source
            return _failed(tool, None, UNREADABLE, "failed")
        tracing.tag(span, "aisolate.rows", evidence.row_count)
        return types.CallToolResult(content=[types.TextContent(type="text", text=relayed.text)],
                                    structured_content=structured, is_error=False), entry


def _failed(tool: str, data_source: str | None, sentence: str, error: str) -> tuple[types.CallToolResult, dict]:
    """A call that produced no evidence: the caller gets the sentence, the line no arguments."""
    return (types.CallToolResult(content=[types.TextContent(type="text", text=sentence)], is_error=True),
            audit.failed_tool_entry(tool, data_source, error))


def _wire(message: DoorRequest) -> bytes:
    """The request as the SDK reads it. An ``initialize`` offers its version alone, as the Java SDK reads no more of
    it, and the latest when it offers none as text; a call names its tool alone."""
    request: dict[str, Any] = {"jsonrpc": "2.0", "id": message.id, "method": message.method}
    if message.method == "initialize":
        request["params"] = {"protocolVersion": message.protocol_version or "", "capabilities": {},
                             "clientInfo": {"name": "", "version": ""}}
    elif message.method == TOOLS_CALL:
        request["params"] = {"name": message.tool}
    return json.dumps(request).encode("utf-8")


def _ms(started: float) -> int:
    return int((time.monotonic() - started) * 1000)


def empty_evidence(revision: str) -> str:
    """The text of the MCP server's silent deny, as the pod answers a lent call by a person the lending airlock does not
    admit: no entity, no rows, no rule, the version's revision, and no data source, which the airlock pod cannot know,
    since it never loads a plugin."""
    return jsonw.dumps({"entity": "", "row_count": 0, "columns": [], "rows": [], "rule_version": revision, "rules": [],
                        "sql_hash": "", "labels": None, "obligations_hash": "", "data_source": None})


async def read(request: Request) -> DoorRequest | Response:
    """The message of a request, or the answer that refuses it: the body's bound (413), the protocol header (400) and
    the message itself (400), in that order, each with no line, since nothing of the request is looked at before."""
    body = await read_at_most(request, MAX_BODY_BYTES)
    if body is None:
        return too_large()
    protocol = request.headers.get("mcp-protocol-version")
    # A 2026-07-28 client's probe names its era here: refused, it falls back to the handshake
    if protocol is not None and protocol not in PROTOCOL_VERSIONS:
        return json_rpc(400, None, (-32600, f"Unsupported protocol version: {protocol}"))
    try:
        return DoorRequest.parse(body)
    except Malformed as malformed:
        # A request that is no request has no id to answer
        return json_rpc(malformed.status, None, malformed.error)


def json_rpc(status: int, id_, error: tuple[int, str]) -> Response:
    """A JSON-RPC error the door writes itself (``DoorErrors.response``): ``jsonrpc``, ``id`` (null included),
    ``error`` with ``code`` and ``message``, in that order, as the Java pod sends a String: a lone surrogate, which
    UTF-8 cannot hold, is ``?``."""
    body = {"jsonrpc": "2.0", "id": id_, "error": {"code": error[0], "message": error[1]}}
    return Response(jsonw.utf8_text(jsonw.dumps(body)), status, media_type="application/json")


def method_not_found(message: DoorRequest) -> Response:
    return json_rpc(200, message.id, (-32601, f"Method not found: {message.method}"))


def tools_unlisted(message: DoorRequest, sentence: str) -> Response:
    """A list or a call while the MCP server could not list the tools: the pod's fixed sentence of why."""
    return json_rpc(200, message.id, (-32603, sentence))


def unknown_tool(message: DoorRequest) -> Response:
    """One sentence for every tool the door does not serve, whatever the reason."""
    return json_rpc(200, message.id, (-32602, f"Unknown tool: {message.tool}"))


def limit_reached(message: DoorRequest, limit: DoorLimit) -> Response:
    return json_rpc(200, message.id, (-32000, f"Tool call limit reached: {limit.calls_per_minute} calls per minute"))


def takes(content_type: str | None) -> bool:
    """Whether the body is JSON, as Spring's ``consumes = application/json`` judges it: that type, its case aside, with
    any parameter; none, or any other, is not."""
    return content_type is not None and content_type.split(";", 1)[0].strip().lower() == "application/json"


async def read_at_most(request: Request, limit: int) -> bytes | None:
    """The body, or None when it is longer than ``limit``: read no further than past it, so a body too long costs the
    pod that much and no more."""
    length = request.headers.get("content-length")
    if length is not None and length.strip().isdigit() and int(length) > limit:
        return None
    body = bytearray()
    async for chunk in request.stream():
        body += chunk
        if len(body) > limit:
            return None
    return bytes(body)


def problem_document(status: int, detail: str | None = None, headers: dict[str, str] | None = None) -> Response:
    """The Java pod's problem document for what the door, or the lending entry, refuses before the body is read, and
    for the lending entry's 503 and 500, which come after it: ``title``, ``status`` and, when there is one,
    ``detail``."""
    body: dict[str, Any] = {"title": HTTPStatus(status).phrase, "status": status}
    if detail is not None:
        body["detail"] = detail
    return Response(jsonw.dumps(body), status, media_type="application/problem+json", headers=headers)


def method_not_allowed() -> Response:
    """The door is stateless: it opens no stream to a GET and has no session a DELETE could end."""
    return problem_document(405, headers={"Allow": "POST"})


def unsupported_media_type() -> Response:
    return problem_document(415, "the body is not application/json", {"Accept": "application/json"})


def too_large() -> Response:
    return problem_document(413, f"the body is over {MAX_BODY_BYTES} bytes")
