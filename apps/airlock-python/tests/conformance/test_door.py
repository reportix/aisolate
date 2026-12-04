"""``conformance/cases/door/door.json``: the door to a version's tools as a client meets it, through the pod's ASGI
callable with its lifespan entered, its real token check, admission and audit trail, and the real MCP client relaying
to a transport that plays the version's MCP server and records what it receives. Each case gets a pod of its own,
which serves the case's version and has no ingest, so its lines are clear. Shared with the Java airlock
(``DoorConformanceTest``)."""

import base64
import io
import json
import time
from decimal import Decimal

import httpx2
import jwt
import pytest
from aisolate_runtime.identity import TokenVerifier
from cryptography.hazmat.primitives.asymmetric import rsa
from support import Model

from aisolate_airlock import audit
from aisolate_airlock.app import Settings, create_app
from aisolate_airlock.door import DoorLimit
from aisolate_airlock.exchange import AgentLoop, Airlock
from aisolate_airlock.mcp_client import ToolServer
from conftest import read_case

pytestmark = pytest.mark.anyio

FILE = read_case("door", "door.json")
ISSUER_KEY = rsa.generate_private_key(public_exponent=65537, key_size=2048)
JWKS_URI = "http://idp.example/certs"
TOOL_SERVER_URL = "http://localhost:8081/mcp"
# A line's fields that differ on every run: the runner does not compare them.
VARYING = ("ts", "trace_id", "duration_ms")


def _jwks(request: httpx2.Request) -> httpx2.Response:
    jwk = json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(ISSUER_KEY.public_key()))
    return httpx2.Response(200, json={"keys": [{**jwk, "kid": "conformance", "alg": "RS256", "use": "sig"}]})


def _bearer(claims: dict) -> str:
    """The case's claims, with the issuer, the audience and a lifetime, signed by the issuer."""
    now = int(time.time())
    token = FILE["token"]
    return jwt.encode({**claims, "iss": token["issuer"], "aud": token["audience"], "iat": now, "exp": now + 300},
                      ISSUER_KEY, algorithm="RS256", headers={"kid": "conformance"})


class McpServer:
    """The version's MCP server, no more than a list and a call need: it lists the file's tools, answers each call as
    the case says, and keeps every call it receives: its name, arguments and ``_meta`` as sent, and its bearer."""

    def __init__(self, answers: dict, listing_status: int | None):
        self.answers = answers
        self.listing_status = listing_status
        self.calls: list[dict] = []
        self.transport = httpx2.MockTransport(self._answer)

    def _answer(self, request: httpx2.Request) -> httpx2.Response:
        authorization = request.headers.get("authorization")
        # Like the real server: no bearer, no answer
        if authorization is None:
            return httpx2.Response(401)
        sent = json.loads(request.content, parse_float=Decimal)
        method, params = sent["method"], sent.get("params") or {}
        if method.startswith("notifications/"):
            return httpx2.Response(202)
        if method == "tools/list":
            if self.listing_status is not None:
                return httpx2.Response(self.listing_status)
            return self._result(sent["id"], {"tools": FILE["tool_server"]["tools"]})
        if method == "tools/call":
            self.calls.append({"name": params.get("name"), "arguments": params.get("arguments"),
                               "_meta": params.get("_meta"), "authorization": authorization})
            answer = self.answers.get(params.get("name"))
            if answer is not None and "status" in answer:
                return httpx2.Response(answer["status"])
            return self._result(sent["id"], _result_of(params.get("name"), answer))
        return httpx2.Response(404)

    @staticmethod
    def _result(request_id, result: dict) -> httpx2.Response:
        return httpx2.Response(200, headers={"Content-Type": "application/json"},
                               content=json.dumps({"jsonrpc": "2.0", "id": request_id, "result": result}).encode())


def _result_of(name: str, answer: dict | None) -> dict:
    """The MCP result of an answer: its text, isError and, when it has one, its _meta."""
    if answer is None:
        return {"content": [{"type": "text", "text": f"unknown tool {name}"}], "isError": True}
    result = {"content": [{"type": "text", "text": answer["text"]}], "isError": answer["isError"]}
    if answer.get("_meta") is not None:
        result["_meta"] = answer["_meta"]
    return result


def _airlock(case: dict) -> Airlock:
    """The file's version, with the case's tool callers, testers or tools in the place of its own."""
    v = FILE["version"]
    return Airlock(space=v["space"], id=v["airlock"], version=v["version"], revision=v["revision"], model="granite",
                   roles=tuple(v["roles"]), callers=tuple(v["callers"]), tools=tuple(case.get("tools", v["tools"])),
                   data_sources=(), system_prompt="", clients=tuple(v["clients"]),
                   tool_callers=tuple(case.get("toolCallers", v["toolCallers"])),
                   testers=tuple(case["testers"]) if "testers" in case else None)


def _path() -> str:
    v = FILE["version"]
    return f"/v1/spaces/{v['space']}/airlocks/{v['airlock']}/versions/{v['version']}/mcp"


def _bytes(request: dict) -> bytes:
    """The request's bytes: its body as UTF-8, or the bytes its body_base64 holds, padded with spaces to pad_to bytes
    when given."""
    if "body_base64" in request:
        body = base64.b64decode(request["body_base64"])
    else:
        body = request.get("body", "").encode("utf-8")
    return body.ljust(request["pad_to"], b" ") if "pad_to" in request else body


def _read(text: str):
    return json.loads(text, parse_float=Decimal)


def _same(actual, expected, ordered: bool) -> bool:
    """Objects with the same keys (in the same order when ``ordered``), numbers as decimals, a boolean never one."""
    if isinstance(expected, bool) or expected is None or isinstance(expected, str):
        return type(actual) is type(expected) and actual == expected
    if isinstance(expected, (int, Decimal)):
        return isinstance(actual, (int, Decimal)) and not isinstance(actual, bool) and Decimal(actual) == expected
    if isinstance(expected, dict):
        if not isinstance(actual, dict):
            return False
        if (list(actual) != list(expected)) if ordered else (set(actual) != set(expected)):
            return False
        return all(_same(actual[name], expected[name], ordered) for name in expected)
    if isinstance(expected, list):
        return (isinstance(actual, list) and len(actual) == len(expected)
                and all(_same(a, e, ordered) for a, e in zip(actual, expected)))
    raise TypeError(type(expected).__name__)


def _assert_same(step: str, actual, expected, ordered: bool) -> None:
    assert _same(actual, expected, ordered), f"{step}\n  was:      {actual}\n  expected: {expected}"


def _assert_answer(step: str, request: dict, response: httpx2.Response, expect: dict) -> None:
    if expect["status"] == 202:
        assert response.content == b"", f"{step}: a notification's answer"
        return
    answer = _read(response.text)
    if "body" in expect:
        _assert_same(f"{step}: body", answer, expect["body"], True)
    if "detail" in expect:
        assert answer.get("detail") == expect["detail"], f"{step}: detail"
    if "problem" in expect:
        _assert_same(f"{step}: problem", answer, expect["problem"], False)
    for name, value in expect.get("headers", {}).items():
        assert response.headers.get(name) == value, f"{step}: header {name}"
    if {"result", "tools", "call"} & expect.keys():
        # An answer of the MCP server's goes back with the request's id
        _assert_same(f"{step}: id", answer["id"], _read(_bytes(request).decode("utf-8"))["id"], True)
    if "result" in expect:
        _assert_same(f"{step}: result", answer["result"], expect["result"], False)
    if "tools" in expect:
        assert [tool["name"] for tool in answer["result"]["tools"]] == expect["tools"], f"{step}: tools"
    if "call" in expect:
        result, call = answer["result"], expect["call"]
        assert len(result["content"]) == 1, f"{step}: one content"
        text = result["content"][0]["text"]
        assert text == call["text"], f"{step}: the text, byte for byte"
        assert result["isError"] is call["isError"], f"{step}: isError"
        structured = "structuredContent" in result and _same(result["structuredContent"], _read(text), False)
        assert structured is call["structured"], f"{step}: structured"
        assert "_meta" not in result, f"{step}: no _meta passed on"


def _assert_relayed(step: str, relays: list[dict], expect: dict, bearer: str) -> None:
    if expect.get("relayed") is None:
        assert relays == [], f"{step}: nothing relayed"
        return
    relayed = expect["relayed"]
    assert len(relays) == 1, f"{step}: one call relayed"
    [received] = relays
    assert received["name"] == relayed["name"], f"{step}: relayed name"
    _assert_same(f"{step}: relayed arguments", received["arguments"], relayed["arguments"], False)
    _assert_same(f"{step}: relayed _meta", received["_meta"], relayed["_meta"], False)
    # Not in the file, which knows no token: the call goes as the person who made it
    assert received["authorization"] == f"Bearer {bearer}", f"{step}: bearer"


def _assert_line(step: str, lines: list[str], expect: dict) -> None:
    if expect.get("line") is None:
        assert lines == [], f"{step}: no line"
        return
    assert len(lines) == 1, f"{step}: one line"
    line = _read(lines[0])
    for field in VARYING:
        assert field in line, f"{step}: {field}"
        del line[field]
    _assert_same(f"{step}: line", line, expect["line"], True)


@pytest.mark.parametrize("case", FILE["cases"], ids=[c["id"] for c in FILE["cases"]])
async def test_given_a_case_when_its_requests_are_posted_then_the_door_answers_and_records_as_pinned(case):
    # Arrange: a pod of the case's own, so no window of the limit and no first listing carries over
    tool_server = McpServer({**FILE["tool_server"]["answers"], **case.get("answers", {})},
                            case.get("listing", {}).get("status"))
    out = io.StringIO()
    audit_log = audit.AuditLog(audit.AuditSink(None, None, None, 0, True), out=out)
    model = Model()
    agent = AgentLoop(model, ToolServer(TOOL_SERVER_URL, transport=tool_server.transport), [], audit_log)
    verifier = TokenVerifier(FILE["token"]["issuer"], JWKS_URI, FILE["token"]["audience"],
                             http=httpx2.AsyncClient(transport=httpx2.MockTransport(_jwks)))
    limit = FILE["limit"]
    app = create_app(_airlock(case), agent, verifier, audit_log,
                     Settings(FILE["public_url"], FILE["token"]["issuer"]),
                     limit=DoorLimit(limit["callsPerMinute"], limit["pods"]))
    bearer = _bearer(case["claims"])

    async with app.router.lifespan_context(app), httpx2.AsyncClient(
            transport=httpx2.ASGITransport(app=app), base_url="http://airlock") as client:
        for at, request in enumerate(case["requests"]):
            step = f"{case['id']} request {at}"
            lines_before, relays_before = len(out.getvalue().splitlines()), len(tool_server.calls)
            method = request.get("method", "POST")
            headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream",
                       "Authorization": f"Bearer {bearer}"}
            # A case's header replaces the default of that name; a null leaves it out
            for name, value in request.get("headers", {}).items():
                headers = {k: v for k, v in headers.items() if k.lower() != name.lower()}
                if value is not None:
                    headers[name] = value

            # Act
            response = await client.request(method, _path(), headers=headers,
                                             content=None if method in ("GET", "DELETE", "OPTIONS") else _bytes(request))

            # Assert
            expect = request["expect"]
            assert response.status_code == expect["status"], f"{step}: status, {response.text}"
            _assert_answer(step, request, response, expect)
            _assert_relayed(step, tool_server.calls[relays_before:], expect, bearer)
            _assert_line(step, out.getvalue().splitlines()[lines_before:], expect)
    assert model.calls == [], f"{case['id']}: the door asks no model"
