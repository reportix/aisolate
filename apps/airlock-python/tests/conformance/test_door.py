"""``conformance/cases/door/door.json``: the door to a version's tools as a client meets it, through the pod's ASGI
callable with its lifespan entered, its real token check, admission and audit trail, and the real MCP client relaying
to a transport that plays the version's MCP server and records what it receives. Each case gets a pod of its own,
which serves the case's version and has no ingest, so its lines are clear. Shared with the Java airlock
(``DoorConformanceTest``)."""

import io

import httpx2
import pytest
from support import (McpServerStub, Model, assert_document, assert_line, assert_relayed, conformance_bearer,
                     conformance_verifier, exact, request_bytes)

from aisolate_airlock import audit
from aisolate_airlock.app import Settings, create_app
from aisolate_airlock.door import DoorLimit
from aisolate_airlock.exchange import AgentLoop, Airlock
from aisolate_airlock.mcp_client import ToolServer
from conftest import read_case

pytestmark = pytest.mark.anyio

FILE = read_case("door", "door.json")
TOOL_SERVER_URL = "http://localhost:8081/mcp"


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


def _assert_answer(step: str, request: dict, response: httpx2.Response, expect: dict) -> None:
    if expect["status"] == 202:
        assert response.content == b"", f"{step}: a notification's answer"
        return
    for name, value in expect.get("headers", {}).items():
        assert response.headers.get(name) == value, f"{step}: header {name}"
    assert_document(step, request, exact(response.text), expect)


@pytest.mark.parametrize("case", FILE["cases"], ids=[c["id"] for c in FILE["cases"]])
async def test_given_a_case_when_its_requests_are_posted_then_the_door_answers_and_records_as_pinned(case):
    # Arrange: a pod of the case's own, so no window of the limit and no first listing carries over
    tool_server = McpServerStub(FILE["tool_server"]["tools"], {**FILE["tool_server"]["answers"],
                                                               **case.get("answers", {})},
                                case.get("listing", {}).get("status"))
    out = io.StringIO()
    audit_log = audit.AuditLog(audit.AuditSink(None, None, None, 0, True), out=out)
    model = Model()
    agent = AgentLoop(model, ToolServer(TOOL_SERVER_URL, transport=tool_server.transport), [], audit_log)
    verifier = conformance_verifier(FILE["token"])
    limit = FILE["limit"]
    app = create_app(_airlock(case), agent, verifier, audit_log,
                     Settings(FILE["public_url"], FILE["token"]["issuer"]),
                     limit=DoorLimit(limit["callsPerMinute"], limit["pods"]))
    bearer = conformance_bearer(case["claims"], FILE["token"])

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
                                             content=None if method in ("GET", "DELETE", "OPTIONS")
                                             else request_bytes(request))

            # Assert
            expect = request["expect"]
            assert response.status_code == expect["status"], f"{step}: status, {response.text}"
            _assert_answer(step, request, response, expect)
            assert_relayed(step, tool_server.calls[relays_before:], expect, bearer)
            assert_line(step, out.getvalue().splitlines()[lines_before:], expect)
    assert model.calls == [], f"{case['id']}: the door asks no model"
