"""The door to an airlock version's tools, as ``DoorEndpointSecurityTest`` and ``DoorIntegrationTest`` have it for the
Java airlock: what it refuses, in which order, with which bodies, and the one line a refusal leaves; and the official
MCP client, in its default mode, over the pod's ASGI callable in-process, connecting, listing and calling."""

import dataclasses
import io
import json
import logging
import time
from datetime import UTC, datetime

import httpx2
import mcp_types
import pytest
from aisolate import Stage
from aisolate.build import Handler
from aisolate_runtime.config import BorrowedTool
from aisolate_runtime.identity import Principal
from mcp.client import Client
from mcp.client.streamable_http import streamable_http_client
from mcp_types.version import HANDSHAKE_PROTOCOL_VERSIONS
from opentelemetry import trace
from starlette.requests import Request
from support import (AIRLOCK, DOOR_AIRLOCK, DOOR_PATH, SALARY, SCHEMA, AuditBackend, FakeLenders, Model, People, Reply,
                     Tools, door_app, door_pod, lines, person)

from aisolate_airlock import audit, door, jsonw
from aisolate_airlock.__main__ import version_of
from aisolate_airlock.audit_keys import AuditKeys
from aisolate_airlock.mcp_client import ToolCallFailedException, ToolServer, ToolSpec
from conftest import SPANS

pytestmark = pytest.mark.anyio

# eric holds a role of acme and comes through agents, the version's one tool caller; or through acme-chat, a caller of
# its chat alone, whom the door's admission refuses with a line
AGENTS = person("u-eric", "eric@example.com", ["employee"], azp="agents")
CHAT = person("u-eric", "eric@example.com", ["employee"], azp="acme-chat")
INITIALIZE = ('{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25",'
              '"capabilities":{},"clientInfo":{"name":"an agent","version":"1.0"}}}')
LIST = '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'
CALL = ('{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"read_my_records",'
        '"arguments":{"entity":"hr.compensation"}}}')
INITIALIZED = '{"jsonrpc":"2.0","method":"notifications/initialized"}'
DISCOVER = '{"jsonrpc":"2.0","id":4,"method":"server/discover"}'
# The bound on a body, in bytes: one byte more is refused
BOUND = 65_536
PARSE_ERROR = '{"jsonrpc":"2.0","id":null,"error":{"code":-32700,"message":"Parse error"}}'
INVALID_REQUEST = '{"jsonrpc":"2.0","id":null,"error":{"code":-32600,"message":"Invalid Request"}}'
INVALID_PARAMS = '{"jsonrpc":"2.0","id":null,"error":{"code":-32602,"message":"Invalid params"}}'
# The version lists two tools, in its order; its MCP server lists them in another, with one the version does not list
READ_SCHEMA = json.dumps({"type": "object", "properties": {"entity": {"type": "string",
                                                                     "description": "the entity to read"}},
                          "required": ["entity"], "additionalProperties": False})
AGGREGATE_SCHEMA = json.dumps({"type": "object", "properties": {"entity": {"type": "string"},
                                                                "group_by": {"type": "array",
                                                                             "items": {"type": "string"}}},
                               "required": ["entity"]})
TWO_TOOLS = dataclasses.replace(DOOR_AIRLOCK, tools=("read_my_records", "aggregate_records"))
LISTED = (ToolSpec("aggregate_records", "Totals", AGGREGATE_SCHEMA),
          ToolSpec("read_all_records", "Every record", '{"type":"object","properties":{}}'),
          ToolSpec("read_my_records", "Read my records", READ_SCHEMA))
EVIDENCE = jsonw.dumps({**SALARY, "rules": ["own-row"]})
SECRET = "eyJhbGciOiJSUzI1NiJ9.a-persons-token"


def _call(name: str, arguments: str | None = '{"entity":"hr.compensation"}') -> str:
    sent = "" if arguments is None else f',"arguments":{arguments}'
    return f'{{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{{"name":{json.dumps(name)}{sent}}}}}'


def _padded(body: str, size: int) -> str:
    """``body`` followed by spaces up to ``size`` bytes: still one JSON value."""
    return body + " " * (size - len(body.encode("utf-8")))


async def _post(client, body: str | bytes, bearer: str | None = AGENTS, content_type: str | None = "application/json",
                protocol: str | None = None, path: str = DOOR_PATH) -> httpx2.Response:
    headers = {"Accept": "application/json, text/event-stream"}
    if bearer is not None:
        headers["Authorization"] = f"Bearer {bearer}"
    if content_type is not None:
        headers["Content-Type"] = content_type
    if protocol is not None:
        headers["MCP-Protocol-Version"] = protocol
    return await client.post(path, content=body if isinstance(body, bytes) else body.encode("utf-8"), headers=headers)


# ── before admission ──

@pytest.mark.parametrize("method", ["POST", "GET", "DELETE"])
async def test_given_no_token_when_any_method_at_the_door_then_401_as_at_the_chat_and_no_line(method):
    # Arrange
    async with door_pod(Tools(), verifier=People()) as (client, out):

        # Act
        response = await client.request(method, DOOR_PATH, headers={"Content-Type": "application/json"},
                                        content=LIST.encode() if method == "POST" else None)

    # Assert: the token is looked at before anything else, and the challenge is the chat's
    assert response.status_code == 401
    assert response.headers["www-authenticate"] == (
        'Bearer resource_metadata="http://aisolate.localhost/.well-known/oauth-protected-resource"')
    assert response.text == '{"status":401,"title":"Unauthorized"}'
    assert out.getvalue() == ""


@pytest.mark.parametrize("method", ["GET", "DELETE", "PUT", "PATCH"])
async def test_given_a_tool_caller_when_any_method_but_post_then_405_allowing_post_and_no_line(method):
    # Arrange: the door is stateless, so it opens no stream and has no session to end
    async with door_pod(Tools(), verifier=People()) as (client, out):

        # Act
        response = await client.request(method, DOOR_PATH, headers={"Authorization": f"Bearer {AGENTS}"})

    # Assert: the Java pod's problem document, whole
    assert response.status_code == 405
    assert response.headers["allow"] == "POST"
    assert response.json() == {"title": "Method Not Allowed", "status": 405}
    assert out.getvalue() == ""


BODIES_THE_DOOR_REFUSES = [
    pytest.param("application/json", None, '{"jsonrpc":"2.0",', 400, PARSE_ERROR, id="not JSON"),
    pytest.param("application/json", None, "", 400, PARSE_ERROR, id="no body"),
    pytest.param("application/json", None, LIST + " " + LIST, 400, PARSE_ERROR, id="two messages"),
    pytest.param("application/json", None, "[" + LIST + "]", 400, INVALID_REQUEST, id="a batch"),
    pytest.param("application/json", None, '{"id":2,"method":"tools/list"}', 400, INVALID_REQUEST, id="no jsonrpc"),
    pytest.param("application/json", None, '{"jsonrpc":"2.0","id":null,"method":"tools/list"}', 400, INVALID_REQUEST,
                 id="a null id, which MCP does not allow"),
    pytest.param("application/json", None, '{"jsonrpc":"2.0","id":true,"method":"tools/list"}', 400,
                 INVALID_REQUEST, id="a boolean id, which a Python int would take"),
    pytest.param("application/json", None, '{"jsonrpc":"2.0","id":99999999999999999999,"method":"tools/list"}', 400,
                 INVALID_REQUEST, id="an integer id beyond a long, which the Java SDK cannot answer"),
    pytest.param("application/json", None, '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"arguments":{}}}',
                 400, INVALID_PARAMS, id="a tools/call without a name"),
    pytest.param("application/json", None, _call("read_my_records", '["hr"]'), 400, INVALID_PARAMS,
                 id="a tools/call whose arguments are no object"),
    pytest.param("application/json", None, _call("read_my_records", "null"), 400, INVALID_PARAMS,
                 id="a tools/call whose arguments are null"),
    pytest.param("application/json", None, _call(""), 400, INVALID_PARAMS, id="a tool named by nothing"),
    pytest.param("application/json", None, _call("a" * 129), 400, INVALID_PARAMS, id="a tool name of 129 characters"),
    pytest.param("application/json", None, _call("read records"), 400, INVALID_PARAMS, id="a tool name with a space"),
    pytest.param("application/json", None, _call("reаd_records"), 400, INVALID_PARAMS,
                 id="a tool name with a letter outside ASCII, a Cyrillic a"),
    pytest.param("application/json", None, _call("read_records\n"), 400, INVALID_PARAMS,
                 id="a tool name with a final newline, which $ would take"),
    pytest.param("application/json", "2026-07-28", DISCOVER, 400,
                 '{"jsonrpc":"2.0","id":null,"error":{"code":-32600,'
                 '"message":"Unsupported protocol version: 2026-07-28"}}',
                 id="a protocol of the 2026-07-28 era, as a client's probe sends it"),
    # Jackson's reader, as both pods read a body: no NaN, 500 levels at most, 1,000 digits to a number at most
    pytest.param("application/json", None, '{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{"x":NaN}}', 400,
                 PARSE_ERROR, id="NaN, which Python's json would take"),
    pytest.param("application/json", None, '{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{"x":-Infinity}}',
                 400, PARSE_ERROR, id="Infinity, which Python's json would take"),
    pytest.param("application/json", None,
                 '{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{"x":' + "[" * 499 + "]" * 499 + "}}", 400,
                 PARSE_ERROR, id="501 levels"),
    pytest.param("application/json", None,
                 '{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{"x":' + "1" * 1001 + "}}", 400,
                 PARSE_ERROR, id="a number of 1001 digits"),
]


@pytest.mark.parametrize(("content_type", "protocol", "body", "status", "expected"), BODIES_THE_DOOR_REFUSES)
async def test_given_a_body_the_door_refuses_when_a_refused_person_posts_it_then_the_exact_body_and_no_line(
        content_type, protocol, body, status, expected):
    # Arrange: eric through acme-chat, whom admission would refuse with a line, so the body is shown to be judged first
    async with door_pod(Tools(), verifier=People()) as (client, out):

        # Act
        response = await _post(client, body, CHAT, content_type, protocol)

    # Assert: the door's own JSON-RPC error, byte for byte, in its key order
    assert response.status_code == status
    assert response.headers["content-type"] == "application/json"
    assert response.text == expected
    assert out.getvalue() == ""


@pytest.mark.parametrize(("content_type", "body", "status", "expected"), [
    pytest.param("application/json", _padded(LIST, BOUND + 1), 413,
                 {"title": "Content Too Large", "status": 413, "detail": "the body is over 65536 bytes"},
                 id="one byte over the bound"),
    pytest.param("text/plain", LIST, 415,
                 {"title": "Unsupported Media Type", "status": 415, "detail": "the body is not application/json"},
                 id="text/plain"),
    pytest.param(None, LIST, 415,
                 {"title": "Unsupported Media Type", "status": 415, "detail": "the body is not application/json"},
                 id="no content type"),
    pytest.param("application/json-patch+json", LIST, 415,
                 {"title": "Unsupported Media Type", "status": 415, "detail": "the body is not application/json"},
                 id="another JSON type"),
])
async def test_given_a_body_too_large_or_not_json_when_a_refused_person_posts_it_then_the_java_problem_and_no_line(
        content_type, body, status, expected):
    # Arrange: as above, admission would refuse eric with a line
    async with door_pod(Tools(), verifier=People()) as (client, out):

        # Act
        response = await _post(client, body, CHAT, content_type)

    # Assert: the Java pod's problem document, whole, and what is taken when it is the type
    assert response.status_code == status
    assert response.json() == expected
    if status == 415:
        assert response.headers["accept"] == "application/json"
    assert out.getvalue() == ""


@pytest.mark.parametrize("not_utf8", [b"\x80", b"\xc0\xaf", b"\xed\xa0\x80", b"\xff", b"\xe2\x82"],
                         ids=["a continuation byte alone", "an overlong form", "an encoded surrogate",
                              "a byte that never starts a character", "a sequence cut short"])
async def test_given_bytes_that_are_no_utf8_in_a_calls_arguments_when_a_refused_person_posts_them_then_parse_error(
        not_utf8):
    # Arrange: read with a replacement character, a refused call's sealed arguments would not be what was sent
    body = (b'{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"read_my_records",'
            b'"arguments":{"entity":"hr.' + not_utf8 + b'"}}}')
    async with door_pod(Tools(), verifier=People()) as (client, out):

        # Act
        response = await _post(client, body, CHAT)

    # Assert
    assert (response.status_code, response.text) == (400, PARSE_ERROR)
    assert out.getvalue() == ""


@pytest.mark.parametrize("name", ["Read.records-v2_9", "x", "a" * 128])
async def test_given_a_tool_name_within_the_grammar_when_a_refused_person_calls_it_then_it_reaches_admission(name):
    # Arrange: admission refuses eric through acme-chat, so the line naming the tool shows it passed the body's check
    async with door_pod(Tools(), verifier=People()) as (client, out):

        # Act
        response = await _post(client, _call(name), CHAT)

    # Assert
    assert response.status_code == 403
    [line] = lines(out)
    assert line["tools"][0]["name"] == name


@pytest.mark.parametrize("body", [
    pytest.param('{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{"x":' + "[" * 498 + "]" * 498 + "}}",
                 id="500 levels"),
    pytest.param('{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{"x":' + "9" * 1000 + "}}",
                 id="a number of 1000 digits"),
    pytest.param('{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{"x":"\\ud800"}}',
                 id="a lone surrogate's escape in a value"),
])
async def test_given_a_body_within_the_readers_limits_when_a_refused_person_posts_it_then_it_reaches_admission(body):
    # Arrange: the edge of each of Jackson's limits, which the door reads as Jackson does
    async with door_pod(Tools(), verifier=People()) as (client, out):

        # Act
        response = await _post(client, body, CHAT)

    # Assert
    assert response.status_code == 403
    assert len(lines(out)) == 1


def _nested(objects: int, innermost: str = "1") -> str:
    """That many objects, ``{"a":{"a":…}}``, around ``innermost``."""
    return '{"a":' * objects + innermost + "}" * objects


def _beside_a_scalar(levels: int) -> str:
    """``levels`` in all, the deep branch the object's second value, after a scalar: ``{"b":1,"a":{"a":…}}``."""
    return '{"b":1,"a":' + _nested(levels - 1) + "}"


def _behind_a_lists_first_item(levels: int) -> str:
    """``levels`` in all, the deep branch a list's second item, after a scalar: ``{"a":[1,{"a":…}]}``."""
    return '{"a":[1,' + _nested(levels - 2) + "]}"


def _levels(value) -> int:
    """Levels of objects and lists along the deepest branch, the outermost counted, as Jackson counts them."""
    deepest, pending = 0, [(value, 1)]
    while pending:
        node, level = pending.pop()
        if isinstance(node, (dict, list)):
            deepest = max(deepest, level)
            pending.extend((child, level + 1) for child in (node.values() if isinstance(node, dict) else node))
    return deepest


@pytest.mark.parametrize(("arguments", "levels"), [
    pytest.param(_nested(497), 497, id="497 objects"),
    pytest.param(_nested(496, "[1]"), 497, id="496 objects around a list"),
    pytest.param(_nested(248, "[" + _nested(248) + "]"), 497, id="248 objects around a list around 248 objects"),
    pytest.param(_nested(1), 1, id="1 object"),
    pytest.param('{"a":[{"a":1}]}', 3, id="an object holding a list of objects"),
    pytest.param(_beside_a_scalar(497), 497, id="497 levels behind an object's first value"),
    pytest.param(_behind_a_lists_first_item(497), 497, id="497 levels behind a list's first item"),
])
def test_given_arguments_at_most_as_deep_as_the_line_holds_when_read_then_the_call_is_read(arguments, levels):
    # Act
    request = door.DoorRequest.parse(_call("read_records", arguments).encode("utf-8"))

    # Assert: read whole, the deepest value where it was sent
    assert request.tool == "read_records"
    assert _levels(request.arguments) == levels


@pytest.mark.parametrize("arguments", [
    pytest.param(_nested(498), id="498 objects"),
    pytest.param(_nested(497, "[1]"), id="497 objects around a list"),
    pytest.param(_nested(248, "[" + _nested(249) + "]"), id="248 objects around a list around 249 objects"),
    pytest.param(_beside_a_scalar(498), id="498 levels behind an object's first value"),
    pytest.param(_behind_a_lists_first_item(498), id="498 levels behind a list's first item"),
])
def test_given_arguments_one_level_deeper_than_the_line_holds_when_read_then_malformed_400_invalid_params(arguments):
    # Act
    with pytest.raises(door.Malformed) as refused:
        door.DoorRequest.parse(_call("read_records", arguments).encode("utf-8"))

    # Assert: refused as a body that is no call is, so nothing after the reading runs; the refusal's message is the
    # error's, never the arguments
    assert (refused.value.status, refused.value.error) == (400, door.INVALID_PARAMS)
    assert str(refused.value) == "Invalid params"


async def test_given_arguments_deeper_than_the_line_holds_when_a_tool_caller_calls_then_400_and_nothing_relayed():
    # Arrange: eric through agents, whom admission takes, so only the reading stands between the call and its relay;
    # one call a minute, so the call after it shows the refused one took nothing of the limit
    tools = Tools(EVIDENCE)
    async with door_pod(tools, verifier=People(), limit=door.DoorLimit(1, 1)) as (client, out):

        # Act
        refused = await _post(client, _call("read_my_records", _nested(498)), AGENTS)
        after_it = (out.getvalue(), tools.listings, list(tools.relays))
        taken = await _post(client, CALL, AGENTS)

    # Assert: the door's own error, no line, nothing listed or relayed; the next call taken
    assert (refused.status_code, refused.text) == (400, INVALID_PARAMS)
    assert after_it == ("", 0, [])
    assert taken.status_code == 200
    assert [line["event"] for line in lines(out)] == ["tool_call"]
    assert [relay[0] for relay in tools.relays] == ["read_my_records"]


async def test_given_a_body_of_exactly_the_bound_when_a_tool_caller_posts_it_then_answered():
    # Arrange: the bound itself is allowed; only a byte more is refused
    body = _padded(LIST, BOUND)
    async with door_pod(Tools(), verifier=People()) as (client, _):

        # Act
        response = await _post(client, body)

    # Assert
    assert len(body.encode("utf-8")) == BOUND
    assert response.status_code == 200
    assert isinstance(response.json()["result"]["tools"], list)


async def test_given_a_json_type_with_a_charset_when_a_tool_caller_posts_then_taken():
    # Arrange: Spring's consumes takes application/json with any parameter
    async with door_pod(Tools(), verifier=People()) as (client, _):

        # Act
        response = await _post(client, LIST, content_type="Application/JSON; charset=UTF-8")

    # Assert
    assert response.status_code == 200


@pytest.mark.parametrize(("airlock", "path"), [
    pytest.param(AIRLOCK, DOOR_PATH, id="a version that names no tool caller"),
    pytest.param(DOOR_AIRLOCK, "/v1/spaces/acme/airlocks/no-such/versions/v1/mcp", id="another airlock"),
    pytest.param(DOOR_AIRLOCK, "/v1/spaces/acme/airlocks/hr/versions/v2/mcp", id="another version"),
    pytest.param(DOOR_AIRLOCK, "/v1/spaces/strict-space/airlocks/hr/versions/v1/mcp", id="another space"),
])
async def test_given_no_door_there_when_a_tool_caller_posts_then_404_and_no_line(airlock, path):
    # Arrange
    tools = Tools()
    async with door_pod(tools, verifier=People(), airlock=airlock) as (client, out):

        # Act
        response = await _post(client, LIST, path=path)

    # Assert: a version without a door is an unknown one, and its MCP server is not asked
    assert response.status_code == 404
    assert response.json()["detail"] == "unknown airlock"
    assert out.getvalue() == ""
    assert tools.listings == 0


async def test_given_a_full_buffer_when_a_tool_caller_posts_then_503_and_no_line(tmp_path):
    # Arrange: failing closed, and the buffer holds nothing more
    backend = AuditBackend()
    token = tmp_path / "token"
    token.write_text("the-ingest-token\n")
    sink = audit.AuditSink(backend.ingest_url, str(token), str(tmp_path / "buffer"), 0, True)
    sink.dir.mkdir()
    keys = AuditKeys(backend.keys_url, str(token))
    try:
        async with door_pod(Tools(), verifier=People(), sink=sink, keys=keys) as (client, out):

            # Act
            response = await _post(client, LIST)
    finally:
        keys.close()
        backend.close()

    # Assert: before any key is asked
    assert (response.status_code, response.json()["detail"]) == (503, "audit unavailable")
    assert backend.key_requests == []
    assert out.getvalue() == ""


@pytest.mark.parametrize(("body", "tools"), [
    pytest.param(INITIALIZE, [], id="initialize"),
    pytest.param(INITIALIZED, [], id="notifications/initialized"),
    pytest.param(LIST, [], id="tools/list"),
    pytest.param(CALL, [{"name": "read_my_records", "args": {"entity": "hr.compensation"}, "data_source": None,
                         "rows": None, "rule_version": None, "rules": None, "obligations_hash": None,
                         "sql_hash": None, "rows_hash": None, "error": None}],
                 id="tools/call"),
])
async def test_given_a_person_through_a_caller_of_the_chat_only_when_at_the_door_then_403_and_one_refusal_line(
        body, tools, caplog):
    # Arrange: acme-chat is among the version's callers, not its tool callers
    SPANS.clear()
    async with door_pod(Tools(), verifier=People()) as (client, out):

        # Act
        with caplog.at_level(logging.WARNING, logger="aisolate_airlock.app"):
            response = await _post(client, body, CHAT)

    # Assert: the chat's 403, whatever the method; the line names no question, and the call when it was one
    assert response.status_code == 403
    assert response.json()["detail"] == "forbidden"
    [line] = lines(out)
    assert {k: line[k] for k in ("event", "outcome", "reason", "user", "client", "space", "airlock", "version",
                                 "conversation", "question", "answer", "tools")} == {
        "event": "refusal", "outcome": "refused", "reason": "client", "user": "eric@example.com",
        "client": "acme-chat", "space": "acme", "airlock": "hr", "version": "v1", "conversation": None,
        "question": None, "answer": None, "tools": tools}
    # The route the request matched, as the Java pod's handler names it, never the request's path
    assert f"403 POST {door.DOOR_ROUTE}: acme/hr does not admit client acme-chat" in caplog.text
    # The refusal's trace is the door's: its root, and admission under it
    spans = [s for s in SPANS.get_finished_spans() if format(s.context.trace_id, "032x") == line["trace_id"]]
    root = next(s for s in spans if s.name == "door acme/hr")
    admission = next(s for s in spans if s.name == "admission")
    server = next(s for s in spans if s.name == "http post " + door.DOOR_ROUTE)
    assert root.parent.span_id == server.context.span_id
    assert admission.parent.span_id == root.context.span_id
    assert admission.attributes["aisolate.reason"] == "client"
    assert root.attributes["aisolate.outcome"] == "refused"


# ── the official client, and what the door serves ──

class Recorded:
    """What the client sent and what it got, request by request: the HTTP method, the method of its body, its
    protocol header and the status."""

    def __init__(self):
        self.seen: list[tuple[str, str | None, str | None, int]] = []

    async def response(self, response: httpx2.Response) -> None:
        request = response.request
        method = json.loads(request.content).get("method") if request.content else None
        self.seen.append((request.method, method, request.headers.get("mcp-protocol-version"), response.status_code))


@pytest.mark.parametrize("mode", ["auto", "legacy"])
async def test_given_the_official_client_when_it_connects_lists_and_calls_then_the_versions_tools_alone(mode):
    # Arrange: its default mode probes the 2026-07-28 era first, which the door does not speak
    tools = Tools(EVIDENCE, listed=LISTED)
    recorded = Recorded()
    app, out = door_app(tools, verifier=People(), airlock=TWO_TOOLS)
    async with app.router.lifespan_context(app), httpx2.AsyncClient(
            transport=httpx2.ASGITransport(app=app), base_url="http://airlock",
            headers={"Authorization": f"Bearer {AGENTS}"}, event_hooks={"response": [recorded.response]}) as http:

        # Act
        async with Client(streamable_http_client("http://airlock" + DOOR_PATH, http_client=http), mode=mode) as client:
            shook = (client.protocol_version, client.server_info, client.server_capabilities)
            listed = await client.list_tools()
            result = await client.call_tool("read_my_records", {"entity": "hr.compensation"})

    # Assert: refused the probe, it shook hands; the version's tools in its order, each as its server lists it
    if mode == "auto":
        assert recorded.seen[0] == ("POST", "server/discover", "2026-07-28", 400)
    assert ("POST", "initialize", None, 200) in recorded.seen
    protocol_version, server_info, capabilities = shook
    assert protocol_version == "2025-11-25"
    assert (server_info.name, server_info.version) == ("acme/hr", "v1")
    assert capabilities.tools.list_changed is False
    assert [(t.name, t.description, t.input_schema) for t in listed.tools] == [
        ("read_my_records", "Read my records", json.loads(READ_SCHEMA)),
        ("aggregate_records", "Totals", json.loads(AGGREGATE_SCHEMA))]
    # The server's text as it wrote it, its parse beside it, no _meta passed on; relayed as eric, with the door's mark
    assert result.is_error is False
    assert [c.text for c in result.content] == [EVIDENCE]
    assert result.structured_content == json.loads(EVIDENCE)
    assert result.meta is None
    assert tools.relays == [("read_my_records", {"entity": "hr.compensation"}, AGENTS,
                             {"airlock": "hr", "version": "v1", "revision": "7b2280eab4b5"})]
    [line] = lines(out)
    assert (line["event"], line["outcome"], line["tools"][0]["rules"]) == ("tool_call", "answered", ["own-row"])


async def test_given_a_tool_caller_of_the_handshakes_first_era_when_it_connects_then_its_version_is_kept():
    # Arrange: an initialize of 2024-11-05, as the oldest client of the handshake era sends it
    initialize = INITIALIZE.replace("2025-11-25", "2024-11-05")
    async with door_pod(Tools(), verifier=People()) as (client, out):

        # Act
        response = await _post(client, initialize)

    # Assert: answered in that version, the door's name and capabilities as the design gives them; no line
    assert response.status_code == 200
    assert response.json() == {"jsonrpc": "2.0", "id": 1, "result": {
        "protocolVersion": "2024-11-05", "capabilities": {"tools": {"listChanged": False}},
        "serverInfo": {"name": "acme/hr", "version": "v1"}}}
    assert out.getvalue() == ""


@pytest.mark.parametrize("initialize", [
    pytest.param('{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}',
                 id="no capabilities nor client info"),
    pytest.param('{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":7,'
                 '"clientInfo":{"name":"\\ud800"}}}', id="a version that is no text, a lone surrogate's escape"),
])
async def test_given_a_handshake_the_java_sdk_takes_as_it_is_when_sent_then_answered_in_the_version_it_offers(
        initialize):
    # Arrange: the Java SDK reads a handshake's protocol version alone, the latest it speaks when it names none it does
    async with door_pod(Tools(), verifier=People()) as (client, _):

        # Act
        response = await _post(client, initialize)

    # Assert
    assert response.status_code == 200
    expected = "2025-06-18" if "2025-06-18" in initialize else "2025-11-25"
    assert response.json()["result"]["protocolVersion"] == expected


@pytest.mark.parametrize("id_", ["7", "5000000000", "9223372036854775807", "-9223372036854775808", '"q-7"'])
async def test_given_a_tool_caller_when_it_lists_with_any_id_the_door_takes_then_the_answer_carries_that_id(id_):
    # Arrange: an int, a long, the largest and the smallest long and a string
    async with door_pod(Tools(), verifier=People()) as (client, _):

        # Act
        response = await _post(client, f'{{"jsonrpc":"2.0","id":{id_},"method":"tools/list"}}')

    # Assert
    assert response.status_code == 200
    assert response.json()["id"] == json.loads(id_)
    assert isinstance(response.json()["result"]["tools"], list)


@pytest.mark.parametrize("method", ["ping", "server/discover", "resources/list", "notifications/initialized"])
async def test_given_a_tool_caller_when_a_method_the_door_does_not_serve_then_method_not_found_and_no_line(method):
    # Arrange: the SDK's server would answer ping and server/discover itself; the door serves its three methods alone,
    # and a notification's name sent as a request is no notification
    async with door_pod(Tools(), verifier=People()) as (client, out):

        # Act
        response = await _post(client, f'{{"jsonrpc":"2.0","id":"q-7","method":"{method}"}}')

    # Assert
    assert response.status_code == 200
    assert response.text == ('{"jsonrpc":"2.0","id":"q-7","error":{"code":-32601,"message":"Method not found: '
                             + method + '"}}')
    assert out.getvalue() == ""


@pytest.mark.parametrize("method", ["notifications/initialized", "notifications/cancelled"])
async def test_given_a_tool_caller_when_it_notifies_then_202_with_no_body_and_no_line(method):
    # Arrange: a notification has no id, and nothing answers it
    async with door_pod(Tools(), verifier=People()) as (client, out):

        # Act
        response = await _post(client, f'{{"jsonrpc":"2.0","method":"{method}"}}')

    # Assert
    assert (response.status_code, response.content) == (202, b"")
    assert out.getvalue() == ""


async def test_given_numbers_beyond_a_double_in_a_calls_arguments_when_relayed_then_sent_and_recorded_as_written():
    # Arrange: the real MCP client, over a transport that answers as the version's MCP server and keeps what it got;
    # the SDK's own parser would take the decimal as a double and lose its digits
    sent = []

    def server(request: httpx2.Request) -> httpx2.Response:
        body = json.loads(request.content)
        if body["method"] == "tools/list":
            result = {"tools": [{"name": "read_my_records", "description": "", "inputSchema": json.loads(SCHEMA)}]}
        else:
            sent.append(request.content.decode("utf-8"))
            result = {"content": [{"type": "text", "text": EVIDENCE}], "isError": False}
        return httpx2.Response(200, json={"jsonrpc": "2.0", "id": body["id"], "result": result})

    tools = ToolServer("http://localhost:8081/mcp", transport=httpx2.MockTransport(server))
    arguments = '{"min":12345678901234567890.123456789,"count":99999999999999999999,"at":1E+3}'
    async with door_pod(tools, verifier=People()) as (client, out):

        # Act
        response = await _post(client, _call("read_my_records", arguments))

    # Assert: the arguments as written reach the MCP server and the line
    assert response.json()["result"]["isError"] is False
    [relayed] = sent
    assert f'"arguments":{arguments},' in relayed
    assert f'"args":{arguments},' in out.getvalue()


async def test_given_a_tool_caller_when_it_calls_a_listed_tool_then_the_call_s_spans_nest_under_the_door():
    # Arrange
    SPANS.clear()
    async with door_pod(Tools(EVIDENCE), verifier=People()) as (client, out):

        # Act
        response = await _post(client, CALL)

    # Assert: the line's trace is the door's, the tool's span under its root, which holds the outcome
    assert response.status_code == 200
    [line] = lines(out)
    spans = [s for s in SPANS.get_finished_spans() if format(s.context.trace_id, "032x") == line["trace_id"]]
    root = next(s for s in spans if s.name == "door acme/hr")
    tool = next(s for s in spans if s.name == "tool read_my_records")
    assert tool.parent.span_id == root.context.span_id
    assert (tool.attributes["aisolate.tool"], tool.attributes["aisolate.rows"]) == ("read_my_records", "1")
    assert root.attributes["aisolate.outcome"] == "answered"
    # The SDK's own span, which would read a caller's traceparent from _meta, is not made
    assert not [s for s in spans if s.name.startswith("tools/call")]


async def test_given_the_tool_servers_first_listing_fails_when_the_next_request_comes_then_it_lists_again():
    # Arrange: down at the first request, up at the second
    class FirstListingFails(Tools):
        async def list_tools(self, bearer, pin):
            self.listings += 1
            if self.listings == 1:
                raise ToolCallFailedException("the tool server could not be reached")
            return self.listed

    tools = FirstListingFails()
    async with door_pod(tools, verifier=People()) as (client, out):

        # Act
        first = await _post(client, LIST)
        second = await _post(client, LIST)

    # Assert
    assert first.text == ('{"jsonrpc":"2.0","id":2,"error":{"code":-32603,'
                          '"message":"the tool server could not be reached"}}')
    assert [t["name"] for t in second.json()["result"]["tools"]] == ["read_my_records"]
    assert tools.listings == 2
    assert out.getvalue() == ""


async def test_given_a_listing_that_fails_not_as_the_client_fails_when_a_list_comes_then_unreachable_and_its_type(
        caplog):
    # Arrange: a failure that is not the MCP client's own, whose message quotes the request it was building
    class ListingBreaks(Tools):
        async def list_tools(self, bearer, pin):
            raise RuntimeError(f"POST /mcp Authorization: Bearer {SECRET} failed")

    async with door_pod(ListingBreaks(), verifier=People()) as (client, out):

        # Act
        with caplog.at_level(logging.WARNING, logger="aisolate_airlock.door"):
            response = await _post(client, LIST)

    # Assert: the pod's fixed sentence, as the Java door tells it; the log names the type alone; no line
    assert response.text == ('{"jsonrpc":"2.0","id":2,"error":{"code":-32603,'
                             '"message":"the tool server could not be reached"}}')
    assert "the door of acme/hr/v1 could not list its tools: RuntimeError" in caplog.text
    assert SECRET not in caplog.text and SECRET not in response.text
    assert out.getvalue() == ""


async def test_given_version_tools_the_door_cannot_serve_when_it_lists_then_each_is_left_out_and_logged(caplog):
    # Arrange: one its MCP server does not list; one whose name is outside MCP's grammar, which its server lists, a
    # newline in it and what would read as an audit line after it
    outside = 'read records\n{"event":"refusal"}'
    airlock = dataclasses.replace(DOOR_AIRLOCK, tools=("count_records", outside, "read_my_records"))
    listed = (*Tools().listed, ToolSpec(outside, "A name outside the grammar", "{}"))
    async with door_pod(Tools(listed=listed), verifier=People(), airlock=airlock) as (client, _):

        # Act
        with caplog.at_level(logging.WARNING, logger="aisolate_airlock.door"):
            response = await _post(client, LIST)

    # Assert: the name escaped as a JSON string, as the Java pod logs it, so no line of the log starts with what it
    # carried
    assert [t["name"] for t in response.json()["result"]["tools"]] == ["read_my_records"]
    assert "acme/hr/v1: its MCP server does not list tool count_records, so its door leaves it out" in caplog.text
    assert ('acme/hr/v1: tool "read records\\n{\\"event\\":\\"refusal\\"}" is no MCP tool name, so its door '
            "leaves it out") in caplog.text
    assert not [line for line in caplog.text.splitlines() if line.startswith('{"event"')]


@pytest.mark.parametrize(("body", "event"), [
    pytest.param(CALL, "tool_call", id="a call served"),
    pytest.param(_call("other"), "refusal", id="a call refused for its tool"),
])
async def test_given_a_request_at_the_door_when_its_line_is_written_then_it_has_no_borrower(body, event):
    # Arrange
    tools = Tools(EVIDENCE)
    async with door_pod(tools, verifier=People()) as (client, out):

        # Act
        await _post(client, body)

    # Assert: no key at all, never a null, so a door's line keeps the bytes it had before the lending entry; and the
    # door's mark on what it relayed
    [line] = lines(out)
    assert line["event"] == event
    assert "borrower" not in line
    assert tools.borrowers == ([None] if event == "tool_call" else [])


async def test_given_a_version_with_no_tools_when_its_door_lists_then_nothing_and_the_mcp_server_is_not_asked():
    # Arrange: its MCP server cannot be reached, which a listing would answer -32603
    class Unreachable(Tools):
        async def list_tools(self, bearer, pin):
            self.listings += 1
            raise ToolCallFailedException("the tool server could not be reached")

    tools = Unreachable()
    async with door_pod(tools, verifier=People(), airlock=dataclasses.replace(DOOR_AIRLOCK, tools=())) as (client, out):

        # Act
        response = await _post(client, LIST)

    # Assert: a door with no tool has nothing to ask for
    assert response.json()["result"]["tools"] == []
    assert tools.listings == 0
    assert out.getvalue() == ""


@pytest.mark.parametrize(("lent", "served", "listings"), [
    pytest.param(("aggregate_records", "read_my_records"), ["aggregate_records", "read_my_records"], 1,
                 id="the lending's order, not the version's"),
    pytest.param(("read_all_records", "read_my_records"), ["read_my_records"], 1,
                 id="a tool the version does not list left out"),
    pytest.param(("read_my_records", "aggregate_records", "read_my_records"), ["read_my_records", "aggregate_records"],
                 1, id="a tool lent twice served once"),
    pytest.param((), [], 0, id="none lent"),
    pytest.param(("read_all_records",), [], 0, id="only tools the version does not list"),
])
async def test_given_lent_tools_when_a_door_is_built_for_them_then_it_serves_those_the_version_lists_in_the_lendings_order(
        lent, served, listings):
    # Arrange: the version lists read_my_records then aggregate_records; its MCP server lists both, in an order of its
    # own, and read_all_records besides. A door for one request, as the lending entry builds it
    tools = Tools(listed=LISTED)
    audit_log = audit.AuditLog(audit.AuditSink(None, None, None, 0, True), out=io.StringIO())
    built = door.Door(TWO_TOOLS, tools, audit_log, door.DoorLimit(30, 1), tools=lent)
    caller = door.DoorCaller(Principal.of({"sub": "u-eric", "azp": "workforce-chat"}), AGENTS, None,
                             datetime.now(UTC), time.monotonic(), None, None, trace.INVALID_SPAN)
    request = Request({"type": "http", "method": "POST", "path": "/lending/mcp", "raw_path": b"/lending/mcp",
                       "query_string": b"", "headers": [(b"host", b"airlock")], "scheme": "http",
                       "server": ("airlock", 8082), "client": ("127.0.0.1", 50000), "root_path": "", "state": {}})

    # Act
    unlisted = await built.add_tools(AGENTS)
    async with built.run():
        listed = await built.answer(caller, door.DoorRequest.parse(LIST.encode()), request)

    # Assert: those the version lists and its server lists, as lent, each once; a door with nothing of the version's
    # to serve costs the server nothing
    assert unlisted is None
    assert [t["name"] for t in json.loads(listed.body)["result"]["tools"]] == served
    assert {name for name in ("read_my_records", "aggregate_records", "read_all_records") if built.serves(name)} == (
        set(served))
    assert tools.listings == listings


async def test_given_a_version_that_borrows_when_its_door_is_called_then_the_borrowed_tool_is_absent_and_no_call_naming_it_is_served(
        borrowing, caplog):
    # Arrange: the airlock version_of maps from the documents (conftest). Its MCP server lists the borrowed tool too,
    # as written and under the name a model is offered it, as code that published both would, so the version's own
    # tools alone decide what the door serves. A call names it as written, outside MCP's grammar, and as a model is
    # offered it, within it
    airlock = version_of(borrowing, "hr", "v1")
    [borrowed] = borrowing.version("hr", "v1").borrowed_tools
    listed = (ToolSpec("read_records", "Read records", READ_SCHEMA), ToolSpec(borrowed.name, "Headcount", "{}"),
              ToolSpec(borrowed.model_name, "Headcount", "{}"))
    tools = Tools(EVIDENCE, listed=listed)
    async with door_pod(tools, verifier=People(), airlock=airlock) as (client, out):

        # Act
        with caplog.at_level(logging.WARNING):
            listing = await _post(client, LIST)
            written = await _post(client, _call(borrowed.name))
            written_lines = lines(out)
            called = await _post(client, _call(borrowed.model_name))

    # Assert: no lending onward. The version's own tool alone. The call naming it as written is refused before
    # admission as any name outside the grammar (door.json's invalid-params): 400, nothing relayed, no line. The call
    # naming it as a model is offered it is turned away as any tool the version does not list (door.json's
    # unlisted-tool): -32602, nothing relayed, one refusal line, reason tool. The borrowed name was never taken for one
    # of the version's tools, so the door has nothing to leave out of its listing, and says nothing of it
    assert [t["name"] for t in listing.json()["result"]["tools"]] == ["read_records"]
    assert (written.status_code, written.text) == (400, INVALID_PARAMS)
    assert written_lines == []
    assert called.status_code == 200
    assert called.json() == {"jsonrpc": "2.0", "id": 3,
                             "error": {"code": -32602, "message": f"Unknown tool: {borrowed.model_name}"}}
    assert tools.relays == []
    [line] = lines(out)
    assert (line["event"], line["outcome"], line["reason"], [t["name"] for t in line["tools"]]) == (
        "refusal", "refused", "tool", [borrowed.model_name])
    assert borrowed.name not in caplog.text


async def test_given_a_version_that_borrows_when_its_door_is_listed_then_no_borrowed_tool_is_there(borrowing):
    # Arrange: hr's v1 lists hr-contracts/read_headcount (conftest), which borrowed.json lends it
    airlock = version_of(borrowing, "hr", "v1")
    lenders = FakeLenders().lending(FakeLenders.HR_CONTRACTS).tool("hr-contracts", "read_headcount", "{}",
                                                                    lambda args: EVIDENCE)
    tools = Tools(listed=(ToolSpec("read_records", "Read records", READ_SCHEMA),))
    async with door_pod(tools, verifier=People(), airlock=airlock, lenders=lenders) as (client, _):

        # Act
        listing = await _post(client, LIST)

    # Assert: its own tools alone, under no name of the borrowed one; no lending airlock was asked, nor borrowed.json
    # read
    assert airlock.borrowed == (BorrowedTool("hr-contracts", "read_headcount"),)
    assert [t["name"] for t in listing.json()["result"]["tools"]] == ["read_records"]
    assert (lenders.reads, lenders.lists, lenders.calls) == (0, [], [])


async def test_given_the_door_breaks_unexpectedly_when_a_tool_caller_calls_then_500_and_the_failure_s_type_alone(
        caplog):
    # Arrange: a bug past admission, whose message quotes what it held
    class Broken(door.DoorLimit):
        def try_acquire(self, subject):
            raise RuntimeError(f"no window for {SECRET}")

    SPANS.clear()
    async with door_pod(Tools(EVIDENCE), verifier=People(), limit=Broken(30, 1)) as (client, out):

        # Act
        with caplog.at_level(logging.DEBUG):
            response = await _post(client, CALL)

    # Assert: the problem 500, as at the chat; the pod's log names the type alone, with no traceback
    assert response.status_code == 500
    assert response.json() == {"type": "about:blank", "title": "Internal Server Error", "status": 500,
                               "instance": DOOR_PATH}
    assert "the door of acme/hr/v1 failed: RuntimeError" in caplog.text
    assert SECRET not in caplog.text and SECRET not in response.text
    assert all(record.exc_info is None for record in caplog.records)
    server = next(s for s in SPANS.get_finished_spans() if s.name == "http post " + door.DOOR_ROUTE)
    assert (server.attributes["http.response.status_code"], server.status.status_code.name) == (500, "ERROR")


async def test_given_a_version_with_a_preparator_a_memory_and_a_verifier_when_a_tool_caller_calls_then_none_runs():
    # Arrange: one handler of each stage, as the version's code would give them; a question would run them all
    ran = []

    class Counting:
        def prepare(self, exchange, aisolate):
            ran.append("prepare")

        def recall(self, exchange, aisolate):
            ran.append("recall")

        def verify(self, answer, evidence, aisolate):
            ran.append("verify")

    handlers = [Handler("Preparation", Stage.CONTEXT_PREPARATOR, 0, None, Counting()),
                Handler("Memory", Stage.CONVERSATION_MEMORY, 0, None, Counting()),
                Handler("Verifier", Stage.ANSWER_VERIFIER, 0, None, Counting())]
    airlock = dataclasses.replace(DOOR_AIRLOCK, context_preparators=("Preparation",), memories=("Memory",),
                                  verifiers=("Verifier",))
    model = Model(Reply("an answer", [], 1, 1))
    tools = Tools(EVIDENCE)
    async with door_pod(tools, verifier=People(), airlock=airlock, model=model, handlers=handlers) as (client, _):

        # Act
        response = await _post(client, CALL)

    # Assert: the call is the tool's alone; nothing else of an exchange runs
    assert response.json()["result"]["isError"] is False
    assert len(tools.relays) == 1
    assert ran == []
    assert model.calls == []


def test_given_the_door_when_its_versions_are_compared_with_the_sdks_handshake_era_then_they_are_the_same():
    # Arrange, Act: the SDK negotiates within its handshake era, the door refuses any header outside its own four

    # Assert: should the SDK's era change, the door would answer what the Java door does not
    assert HANDSHAKE_PROTOCOL_VERSIONS == door.PROTOCOL_VERSIONS == (
        "2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25")


def test_given_the_door_when_the_sdks_server_would_log_at_info_or_warn_then_nothing_is_logged():
    # Arrange: it logs malformed params and a failing handler's message as given; a newline in either could start a
    # line that reads as audit on stdout
    logger = logging.getLogger("mcp.server.runner")

    # Act
    warns = logger.isEnabledFor(logging.WARNING)

    # Assert
    assert warns is False


def test_given_the_sdks_call_result_when_built_by_the_door_then_its_types_hold_what_the_wire_needs():
    # Arrange, Act: a result as the door makes it, its numbers as the SDK writes them
    result = mcp_types.CallToolResult(content=[mcp_types.TextContent(type="text", text=EVIDENCE)],
                                      structured_content=json.loads(EVIDENCE), is_error=False)

    # Assert: no _meta unless the door gives one, which it never does
    dumped = result.model_dump(by_alias=True, mode="json", exclude_none=True)
    assert "_meta" not in dumped
    assert dumped["structuredContent"]["rows"][0]["gross_salary"] == 78000.0
