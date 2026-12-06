"""``conformance/cases/lending/entry.json``: the lending entry as a borrowing airlock's pod meets it. Each case gets a
pod of its own, which serves the case's version and has no ingest, so its lines are clear: its two ASGI callables over
one door limit and one audit trail, the lending port's (``entry``) and the pod's own (``door``, ``chat-port``), its
real token check, and the real MCP client relaying to a transport that plays the version's MCP server and records what
it receives; its lending directory in ``tmp_path``. Each request's header fields reach the pod as h11, the parser of
the pod's uvicorn, hands them on: white space around a value is no part of it, a folded line is joined. Shared with
the Java airlock (``LendingEntryConformanceTest``)."""

import io
import re

import h11
import httpx2
import pytest
from aisolate_runtime.lent import FILE as LENT_FILE
from support import (McpServerStub, Model, assert_document, assert_line, assert_relayed, conformance_bearer,
                     conformance_verifier, exact, request_bytes)

from aisolate_airlock import audit
from aisolate_airlock.app import LENDING_ROUTE, Settings, create_app
from aisolate_airlock.door import DoorLimit
from aisolate_airlock.exchange import AgentLoop, Airlock
from aisolate_airlock.lending import create_lending_app
from aisolate_airlock.mcp_client import ToolServer
from conftest import read_case

pytestmark = pytest.mark.anyio

FILE = read_case("lending", "entry.json")
TOOL_SERVER_URL = "http://localhost:8081/mcp"
# What an answer may carry beside the headers a case names: the HTTP server's own framing, no header of the pod's
FRAMING = {"content-length", "date", "connection", "keep-alive", "transfer-encoding"}
_TRACE_ID = re.compile("[0-9a-f]{32}")


def _airlock(case: dict) -> Airlock:
    """The file's version; the case's testers make it a draft."""
    v = FILE["version"]
    return Airlock(space=v["space"], id=v["airlock"], version=v["version"], revision=v["revision"], model="granite",
                   roles=tuple(v["roles"]), callers=tuple(v["callers"]), tools=tuple(v["tools"]), data_sources=(),
                   system_prompt="", clients=tuple(v["clients"]), tool_callers=tuple(v["toolCallers"]),
                   testers=tuple(case["testers"]) if "testers" in case else None)


def _door() -> str:
    v = FILE["version"]
    return f"/v1/spaces/{v['space']}/airlocks/{v['airlock']}/versions/{v['version']}/mcp"


def _lend(directory, text: str | None) -> None:
    """The text as the directory's lent.json, or none for None, as the kubelet swaps the Secret's file."""
    file = directory / LENT_FILE
    if text is None:
        file.unlink(missing_ok=True)
    else:
        file.write_text(text, encoding="utf-8")


def _fields(case: dict, request: dict, one: str, many: str, otherwise: str) -> list[str]:
    """The fields of one header: the request's list, else the request's value, else the case's, else the default; a
    null sends none."""
    if many in request:
        return list(request[many])
    value = request[one] if one in request else case.get(one, otherwise)
    return [] if value is None else [value]


def _headers(case: dict, request: dict, bearer: str) -> list[tuple[str, str]]:
    """The fields every request carries, by name in any case: the token, the secret and the stated version, each item
    of a list a field of its own; the request's own headers replace the default of their name, a null leaving it
    out."""
    fields = {"content-type": ("Content-Type", ["application/json"]),
              "accept": ("Accept", ["application/json, text/event-stream"]),
              "authorization": ("Authorization", [f"Bearer {bearer}"]),
              "aisolate-lending": ("AIsolate-Lending", _fields(case, request, "secret", "secrets",
                                                               FILE["secrets"]["workforce-cost"])),
              "aisolate-borrowing-version": ("AIsolate-Borrowing-Version",
                                             _fields(case, request, "borrowing_version", "borrowing_versions", "v1"))}
    for name, value in request.get("headers", {}).items():
        fields.pop(name.lower(), None)
        if value is not None:
            fields[name.lower()] = (name, [value])
    return [(name, value) for name, values in fields.values() for value in values]


def _as_h11_hands_them_on(method: str, path: str, fields: list[tuple[str, str]]) -> list[tuple[str, str]]:
    """The fields as the pod's HTTP server delivers them: the request's head parsed by h11 itself, which strips the
    white space around a value and joins a folded line with a space (RFC 9110, section 5.5). A head h11 refuses never
    reaches the pod: it answers 400 itself, which no case expects."""
    head = f"{method} {path} HTTP/1.1\r\nHost: airlock\r\n" + "".join(f"{n}: {v}\r\n" for n, v in fields) + "\r\n"
    connection = h11.Connection(h11.SERVER)
    connection.receive_data(head.encode("latin-1"))
    event = connection.next_event()
    assert isinstance(event, h11.Request), f"h11 refused the head: {event}"
    return [(name.decode("latin-1"), value.decode("latin-1")) for name, value in event.headers if name != b"host"]


def _assert_answer(step: str, request: dict, response: httpx2.Response, expect: dict) -> None:
    for name, value in expect.get("headers", {}).items():
        assert response.headers.get_list(name) == [value], f"{step}: header {name}"
    if expect.get("only_headers"):
        named = FRAMING | {name.lower() for name in expect.get("headers", {})}
        assert {name.lower() for name in response.headers} <= named, f"{step}: only these headers, {response.headers}"
    if expect["status"] == 202:
        assert response.content == b"", f"{step}: a notification's answer"
        return
    assert_document(step, request, exact(response.text), expect)


def _assert_trace(step: str, line: dict | None, expect: dict) -> None:
    """The line's trace, which the generic line assert leaves out: taken, or the pod's own."""
    if line is None:
        return
    if "trace_id" in expect:
        assert line["trace_id"] == expect["trace_id"], f"{step}: trace_id"
    if "trace_id_not" in expect:
        assert _TRACE_ID.fullmatch(line["trace_id"]), f"{step}: trace_id, one of the pod's own"
        assert line["trace_id"] != expect["trace_id_not"], f"{step}: trace_id, one of the pod's own"


@pytest.mark.parametrize("case", FILE["cases"], ids=[c["id"] for c in FILE["cases"]])
async def test_given_a_case_when_its_requests_are_posted_then_the_entry_answers_and_records_as_pinned(case, tmp_path):
    # Arrange: a pod of the case's own, so no window of the limit and no first listing carries over; its lent.json the
    # case's
    tool_server = McpServerStub(FILE["tool_server"]["tools"], {**FILE["tool_server"]["answers"],
                                                               **case.get("answers", {})},
                                case.get("listing", {}).get("status"))
    out = io.StringIO()
    audit_log = audit.AuditLog(audit.AuditSink(None, None, None, 0, True), out=out)
    model = Model()
    tools = ToolServer(TOOL_SERVER_URL, transport=tool_server.transport)
    verifier = conformance_verifier(FILE["token"])
    settings = Settings(FILE["public_url"], FILE["token"]["issuer"])
    limit = DoorLimit(FILE["limit"]["callsPerMinute"], FILE["limit"]["pods"])
    airlock = _airlock(case)
    pod = create_app(airlock, AgentLoop(model, tools, [], audit_log), verifier, audit_log, settings, limit=limit)
    entry = create_lending_app(airlock, tools, verifier, audit_log, settings, limit, str(tmp_path))
    _lend(tmp_path, case["lent"] if "lent" in case else FILE["lent"])
    bearer = conformance_bearer(case["claims"], FILE["token"])

    async with pod.router.lifespan_context(pod), httpx2.AsyncClient(
            transport=httpx2.ASGITransport(app=entry), base_url="http://airlock") as at_the_entry, \
            httpx2.AsyncClient(transport=httpx2.ASGITransport(app=pod), base_url="http://airlock") as at_the_pod:
        for at, request in enumerate(case["requests"]):
            step = f"{case['id']} request {at}"
            if "lent" in request:
                _lend(tmp_path, request["lent"])
            lines_before, relays_before = len(out.getvalue().splitlines()), len(tool_server.calls)
            listings_before = tool_server.listings
            method = request.get("method", "POST")
            where = request.get("at", "entry")
            client = at_the_entry if where == "entry" else at_the_pod
            path = {"entry": request.get("path", LENDING_ROUTE), "door": _door(), "chat-port": LENDING_ROUTE}[where]
            headers = _as_h11_hands_them_on(method, path, _headers(case, request, bearer))

            # Act
            response = await client.request(method, path, headers=headers,
                                             content=None if method in ("GET", "DELETE", "OPTIONS")
                                             else request_bytes(request))

            # Assert
            expect = request["expect"]
            assert response.status_code == expect["status"], f"{step}: status, {response.text}"
            _assert_answer(step, request, response, expect)
            assert_relayed(step, tool_server.calls[relays_before:], expect, bearer)
            _assert_trace(step, assert_line(step, out.getvalue().splitlines()[lines_before:], expect), expect)
            if "listed" in expect:
                asked = tool_server.listings > listings_before
                assert asked is expect["listed"], f"{step}: the MCP server asked for its list"
    assert model.calls == [], f"{case['id']}: the entry asks no model"
