"""The lending entry as a borrowing airlock's pod meets it, as ``LendingEntryIntegrationTest`` has it for the Java
airlock: the official MCP client with a person's token, a lending's secret and the stated version, over the entry's ASGI
callable in-process; the version's MCP server a fake that records each relay. The pod lends from
hr-acme/hr-contracts/v2 (support's ``LENDER``), whose access a test may change; lent.json is
``lending/lent-file.json``'s: workforce-cost is lent read_records and count_records, which the MCP server does not list,
budget-view aggregate_records. Tokens carry any claims, so a test asks with a machine client or a person through any
client."""

import dataclasses
import json
import logging
from pathlib import Path

import httpx2
import pytest
from aisolate_runtime import lent
from mcp.client import Client
from mcp.client.streamable_http import streamable_http_client
from support import (LENDER, LENDER_DOOR, LENT_LISTED, SALARY, AuditBackend, Model, People, Tools, lending_pod, lines,
                     person, token_of)

from aisolate_airlock import audit, door, jsonw, lending
from aisolate_airlock.app import LENDING_ROUTE
from aisolate_airlock.audit_keys import AuditKeys
from aisolate_airlock.door import DoorLimit
from conftest import SPANS, read_case

pytestmark = pytest.mark.anyio

LENT = read_case("lending", "lent-file.json")
SECRET = LENT["secrets"]["workforce-cost"]
OTHER_SECRET = LENT["secrets"]["budget-view"]
# In form, and no entry holds its hash: 'lending conformance secret no. 3'
UNKNOWN_SECRET = "bGVuZGluZyBjb25mb3JtYW5jZSBzZWNyZXQgbm8uIDM"
ERIC = person("u-eric", "eric@example.com", ["employee"], azp="workforce-chat")
JASMINE = person("u-jasmine", "jasmine@example.com", [], azp="workforce-chat")
EVIDENCE = jsonw.dumps({**SALARY, "rules": ["own-record"]})
# The version's MCP server's silent deny: its empty result, no rows, no rule matched
SILENT_DENY = ('{"entity":"","row_count":0,"columns":[],"rows":[],"rule_version":"7b2280eab4b5","rules":[],'
               '"sql_hash":"","labels":null,"obligations_hash":"","data_source":"acme_hr"}')
# What the MCP client's failure quotes: the person's token
TOKEN_IN_THE_FAILURE = "eyJhbGciOiJSUzI1NiJ9.a-persons-token"
TRACE = "4bf92f3577b34da6a3ce929d0e0e4736"
NOT_FOUND = b'{"status":404,"title":"Not Found"}'
# The Java entry's 503 and 500 (LendingEntryIntegrationTest) by their members and values; the key order is the Python
# door's own (door.problem_document), as for every problem document but the 404, which the conformance cases compare
# in any order
UNAVAILABLE = b'{"title":"Service Unavailable","status":503,"detail":"audit unavailable"}'
BROKEN = b'{"title":"Internal Server Error","status":500}'
# What the lending port's 404 may carry: the HTTP server's own framing, no header of the pod's
FRAMING = {"content-type", "content-length", "date", "connection", "keep-alive"}
INITIALIZE = ('{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25",'
              '"capabilities":{},"clientInfo":{"name":"a borrowing airlock","version":"1.0"}}}')
LIST = '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'


def _call(tool: str, arguments: str = "{}") -> str:
    return f'{{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{{"name":"{tool}","arguments":{arguments}}}}}'


@pytest.fixture
def lent_dir(tmp_path) -> Path:
    """The version's lending directory, lent.json in it."""
    (tmp_path / lent.FILE).write_text(LENT["file"], encoding="utf-8")
    return tmp_path


@pytest.fixture
def full(tmp_path):
    """A pod's trail that fails closed and whose buffer holds nothing more: its sink and keys, the keys closed at the
    end."""
    backend = AuditBackend()
    token = tmp_path / "token"
    token.write_text("the-ingest-token\n")
    sink = audit.AuditSink(backend.ingest_url, str(token), str(tmp_path / "buffer"), 0, True)
    sink.dir.mkdir()
    keys = AuditKeys(backend.keys_url, str(token))
    yield {"sink": sink, "keys": keys}
    keys.close()
    backend.close()


async def _entry(lending_pod_, bearer: str | None, secret: str | None, body: str, version: str | None = "v1",
                 **headers: str) -> httpx2.Response:
    """A request at the entry with the token, the secret and the stated version, each left out when None."""
    sent = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream", **headers}
    for name, value in (("Authorization", None if bearer is None else f"Bearer {bearer}"),
                        ("AIsolate-Lending", secret), ("AIsolate-Borrowing-Version", version)):
        if value is not None:
            sent[name] = value
    return await lending_pod_.entry.post(LENDING_ROUTE, content=body.encode("utf-8"), headers=sent)


async def _door(lending_pod_, bearer: str, body: str) -> httpx2.Response:
    """A request through the version's own door, on the pod's own port."""
    return await lending_pod_.pod.post(LENDER_DOOR, content=body.encode("utf-8"),
                                       headers={"Content-Type": "application/json",
                                                "Accept": "application/json, text/event-stream",
                                                "Authorization": f"Bearer {bearer}"})


def _assert_the_silent_deny(response: httpx2.Response) -> None:
    assert response.status_code == 200
    result = response.json()["result"]
    text = door.empty_evidence("7b2280eab4b5")
    assert result["isError"] is False
    assert [c["text"] for c in result["content"]] == [text]
    assert result["structuredContent"] == json.loads(text)


def _counted(counter) -> float:
    """Every series of one counter, summed."""
    return sum(sample.value for metric in counter.collect() for sample in metric.samples
               if sample.name.endswith("_total"))


def _value(counter, **labels) -> float:
    """One series of one counter: 0 before it is first counted."""
    return next((sample.value for metric in counter.collect() for sample in metric.samples
                 if sample.name.endswith("_total") and sample.labels == labels), 0.0)


def _served_calls() -> float:
    """The lent calls workforce-cost made to read_records and were answered."""
    return _value(audit.LENDING_CALLS, airlock="hr-contracts", version="v2", borrower="workforce-cost",
                  tool="read_records", outcome="answered")


def _refusals(reason: str) -> float:
    """workforce-cost's calls the entry refused for this reason."""
    return _value(audit.LENDING_REFUSALS, airlock="hr-contracts", version="v2", borrower="workforce-cost",
                  reason=reason)


class Counting(People):
    """The pod's token check, counting each token it is asked to verify."""

    def __init__(self):
        self.verified = 0

    async def verify(self, token):
        self.verified += 1
        return await super().verify(token)


async def test_given_a_lendings_secret_and_a_persons_token_when_the_sdks_client_lists_and_calls_then_the_lent_tools_and_their_rows(
        lent_dir):
    # Arrange: eric holds a role hr-contracts lists, through a client no list of it names
    tools = Tools(EVIDENCE, listed=LENT_LISTED)
    model = Model()
    async with lending_pod(tools, lent_dir, model=model) as pod:
        pod.entry.headers.update({"Authorization": f"Bearer {ERIC}", "AIsolate-Lending": SECRET,
                                  "AIsolate-Borrowing-Version": "v1"})

        # Act
        async with Client(streamable_http_client("http://airlock" + LENDING_ROUTE, http_client=pod.entry)) as client:
            server_info = client.server_info
            listed = await client.list_tools()
            result = await client.call_tool("read_records", {"entity": "hr.compensation"})

        # Assert: the version's door, named as at its own; the tools lent to workforce-cost that the version and its
        # server list; the rows, relayed with the borrower's mark, as eric
        assert (server_info.name, server_info.version) == ("hr-acme/hr-contracts", "v2")
        assert [t.name for t in listed.tools] == ["read_records"]
        assert result.is_error is False
        assert [c.text for c in result.content] == [EVIDENCE]
        assert result.structured_content == json.loads(EVIDENCE)
        assert tools.relays == [("read_records", {"entity": "hr.compensation"}, ERIC,
                                 {"airlock": "hr-contracts", "version": "v2", "revision": "7b2280eab4b5"})]
        assert tools.borrowers == ["workforce-cost"]
        [line] = lines(pod.out)
        assert (line["event"], line["client"], line["borrower"]) == (
            "tool_call", "workforce-chat", {"space": "planning", "airlock": "workforce-cost", "version": "v1"})
        assert model.calls == []


async def test_given_two_borrowers_when_each_lists_then_each_gets_its_own_tools_alone(lent_dir):
    # Arrange: one person, through both borrowing airlocks
    async with lending_pod(Tools(listed=LENT_LISTED), lent_dir) as pod:

        # Act
        lent_to_workforce_cost = await _entry(pod, ERIC, SECRET, LIST)
        lent_to_budget_view = await _entry(pod, ERIC, OTHER_SECRET, LIST)

        # Assert: neither learns what is lent to the other
        assert [t["name"] for t in lent_to_workforce_cost.json()["result"]["tools"]] == ["read_records"]
        assert [t["name"] for t in lent_to_budget_view.json()["result"]["tools"]] == ["aggregate_records"]
        assert pod.out.getvalue() == ""


async def test_given_a_person_without_a_role_when_they_list_then_no_tools_no_line_and_the_mcp_server_is_not_asked(
        lent_dir):
    # Arrange
    tools = Tools(listed=LENT_LISTED)
    async with lending_pod(tools, lent_dir) as pod:

        # Act
        response = await _entry(pod, JASMINE, SECRET, LIST)

        # Assert: nothing tells them why, as a rule that gives nothing tells nothing
        assert response.status_code == 200
        assert response.json()["result"]["tools"] == []
        assert tools.listings == 0
        assert pod.out.getvalue() == ""


async def test_given_a_person_without_a_role_when_they_call_then_an_empty_result_one_refusal_and_nothing_relayed(
        lent_dir):
    # Arrange
    tools = Tools(listed=LENT_LISTED)
    async with lending_pod(tools, lent_dir) as pod:

        # Act
        response = await _entry(pod, JASMINE, SECRET, _call("read_records", '{"entity":"hr"}'))

        # Assert: the pod's own empty result, as the MCP server's silent deny; one refusal, the borrower and the
        # arguments on it
        _assert_the_silent_deny(response)
        assert tools.relays == []
        [line] = lines(pod.out)
        assert (line["event"], line["reason"], line["borrower"]["airlock"]) == ("refusal", "role", "workforce-cost")
        assert (line["tools"][0]["name"], line["tools"][0]["args"]) == ("read_records", {"entity": "hr"})


async def test_given_a_refused_call_and_a_relayed_one_of_the_same_text_when_answered_then_the_same_bytes(lent_dir):
    # Arrange: the MCP server answers eric's call with the very text the pod answers jasmine's, the silent deny
    tools = Tools(door.empty_evidence("7b2280eab4b5"), listed=LENT_LISTED)
    async with lending_pod(tools, lent_dir) as pod:

        # Act
        refused = await _entry(pod, JASMINE, SECRET, _call("read_records"))
        relayed = await _entry(pod, ERIC, SECRET, _call("read_records"))

    # Assert: the pod's own answer is written as the SDK writes any call's, for the protocol version spoken, so the
    # borrowing pod cannot tell the two apart
    assert len(tools.relays) == 1
    assert refused.content == relayed.content


async def test_given_an_airlock_whose_callers_and_tool_callers_are_empty_when_a_person_with_a_role_calls_then_served(
        lent_dir):
    # Arrange: the lending stands where both lists would; a list consulted would refuse eric's client
    tools = Tools(EVIDENCE, listed=LENT_LISTED)
    airlock = dataclasses.replace(LENDER, callers=(), tool_callers=())
    async with lending_pod(tools, lent_dir, airlock=airlock) as pod:

        # Act
        response = await _entry(pod, ERIC, SECRET, _call("read_records"))

        # Assert
        assert response.status_code == 200
        assert response.json()["result"]["isError"] is False
        assert tools.borrowers == ["workforce-cost"]
        [line] = lines(pod.out)
        assert line["event"] == "tool_call"


async def test_given_an_airlock_whose_tool_callers_name_the_client_when_a_person_without_a_role_calls_then_refused(
        lent_dir):
    # Arrange: a token with no e-mail and no role, through a client both lists name and the airlock's clients do not:
    # a list consulted as the machine clients' would admit it
    tools = Tools(EVIDENCE, listed=LENT_LISTED)
    airlock = dataclasses.replace(LENDER, callers=("workforce-chat",), tool_callers=("workforce-chat",))
    machine = token_of({"sub": "sa-workforce-chat", "azp": "workforce-chat"})
    async with lending_pod(tools, lent_dir, airlock=airlock) as pod:

        # Act
        response = await _entry(pod, machine, SECRET, _call("read_records"))

        # Assert
        _assert_the_silent_deny(response)
        assert tools.relays == []
        [line] = lines(pod.out)
        assert line["reason"] == "role"


@pytest.mark.parametrize("next_at", ["the entry", "the door"])
async def test_given_calls_through_the_door_and_the_entry_when_they_pass_the_limit_together_then_the_next_is_refused_at_either(
        lent_dir, next_at):
    # Arrange: two calls a minute; eric holds the role and comes through agents, the door's tool caller, which the
    # entry consults nothing of
    through_agents = person("u-eric", "eric@example.com", ["employee"], azp="agents")
    tools = Tools(EVIDENCE, EVIDENCE, EVIDENCE, listed=LENT_LISTED)
    async with lending_pod(tools, lent_dir) as pod:
        at_the_door = await _door(pod, through_agents, _call("read_records"))
        at_the_entry = await _entry(pod, through_agents, SECRET, _call("read_records"))

        # Act
        third = (await _door(pod, through_agents, _call("read_records")) if next_at == "the door"
                 else await _entry(pod, through_agents, SECRET, _call("read_records")))

        # Assert: one window, by the token's sub, wherever the calls come from
        assert [answer.json()["result"]["isError"] for answer in (at_the_door, at_the_entry)] == [False, False]
        assert third.json()["error"] == {"code": -32000, "message": "Tool call limit reached: 2 calls per minute"}
        assert len(tools.relays) == 2
        assert lines(pod.out)[-1]["reason"] == "limit"


@pytest.mark.parametrize("who", ["eric", "jasmine"])
async def test_given_a_full_buffer_when_a_lent_tool_is_called_then_503_nothing_relayed_and_no_line(lent_dir, full, who):
    # Arrange: failing closed, the pod cannot keep another line; eric holds a role, jasmine none, so her call would be
    # refused with a line: the buffer is asked before the person is judged
    tools = Tools(EVIDENCE, listed=LENT_LISTED)
    async with lending_pod(tools, lent_dir, **full) as pod:

        # Act
        response = await _entry(pod, ERIC if who == "eric" else JASMINE, SECRET, _call("read_records"))

        # Assert: no lent call without its record
        assert (response.status_code, response.content) == (503, UNAVAILABLE)
        assert response.headers["content-type"] == "application/problem+json"
        assert tools.relays == []
        assert pod.out.getvalue() == ""


async def test_given_a_full_buffer_when_the_lent_tools_are_listed_then_answered(lent_dir, full):
    # Arrange: a list leaves no line, so it asks nothing of the buffer
    async with lending_pod(Tools(listed=LENT_LISTED), lent_dir, **full) as pod:

        # Act
        response = await _entry(pod, ERIC, SECRET, LIST)

        # Assert
        assert response.status_code == 200
        assert [t["name"] for t in response.json()["result"]["tools"]] == ["read_records"]


@pytest.mark.parametrize("where", ["the person's limit", "the call handed to the door's MCP server"])
async def test_given_the_entry_breaks_unexpectedly_when_a_lent_tool_is_called_then_500_and_the_failures_type_alone(
        lent_dir, caplog, monkeypatch, where):
    # Arrange: a bug past admission and the tool, whose message quotes what it held: in the limit, or within the
    # request's door, whose session manager hands a failure on in a group of one
    failure = LookupError(f"no window for {TOKEN_IN_THE_FAILURE} {SECRET}")

    class Broken(DoorLimit):
        def try_acquire(self, subject):
            raise failure

    async def handed_over(self, caller, message, request, answer=None):
        raise failure

    limit = Broken(2, 1) if where == "the person's limit" else DoorLimit(2, 1)
    if where != "the person's limit":
        monkeypatch.setattr(door.Door, "handed_over", handed_over)
    tools = Tools(EVIDENCE, listed=LENT_LISTED)
    async with lending_pod(tools, lent_dir, limit=limit) as pod:

        # Act
        with caplog.at_level(logging.DEBUG):
            response = await _entry(pod, ERIC, SECRET, _call("read_records"))

        # Assert: the Java entry's 500; the pod's log names what failed by its type alone, with no traceback, so
        # neither the token nor the secret reaches it or the answer; nothing was relayed, so no line
        assert (response.status_code, response.content) == (500, BROKEN)
        assert "the lending entry of hr-acme/hr-contracts/v2 failed: LookupError" in caplog.text
        assert all(record.exc_info is None for record in caplog.records)
        for text in (response.text, caplog.text):
            assert TOKEN_IN_THE_FAILURE not in text and SECRET not in text and lent.sha256_hex(SECRET) not in text
        assert tools.relays == []
        assert pod.out.getvalue() == ""


@pytest.mark.parametrize(("who", "secret", "body", "full_buffer", "calls", "refused_for"), [
    pytest.param("eric", SECRET, _call("read_records"), False, 1, None, id="a call served"),
    pytest.param("jasmine", SECRET, _call("read_records"), False, 0, "role", id="a call refused for the role"),
    pytest.param("eric", SECRET, _call("aggregate_records"), False, 0, "tool", id="a call refused for the tool"),
    pytest.param("eric", SECRET, LIST, False, 0, None, id="a list"),
    pytest.param("eric", UNKNOWN_SECRET, _call("read_records"), False, 0, None, id="a 404"),
    pytest.param("eric", SECRET, _call("read_records"), True, 0, None, id="a 503"),
])
async def test_given_a_request_at_the_entry_when_it_ends_then_the_lending_counters_move_by_its_line(
        lent_dir, request, who, secret, body, full_buffer, calls, refused_for):
    # Arrange: the counters as the pod exports them, before
    trail = request.getfixturevalue("full") if full_buffer else {}
    calls_before, refusals_before = _counted(audit.LENDING_CALLS), _counted(audit.LENDING_REFUSALS)
    served_before = _served_calls()
    refused_before = 0 if refused_for is None else _refusals(refused_for)
    async with lending_pod(Tools(EVIDENCE, listed=LENT_LISTED), lent_dir, **trail) as pod:

        # Act
        await _entry(pod, ERIC if who == "eric" else JASMINE, secret, body)

    # Assert: a served call once in the lending's calls, by its borrower and tool; a refusal once in its refusals,
    # under its reason; anything without a line in neither
    assert _counted(audit.LENDING_CALLS) - calls_before == calls
    assert _served_calls() - served_before == calls
    assert _counted(audit.LENDING_REFUSALS) - refusals_before == (0 if refused_for is None else 1)
    if refused_for is not None:
        assert _refusals(refused_for) - refused_before == 1


async def test_given_the_mcp_server_denies_a_lent_call_when_relayed_then_an_empty_result_and_a_tool_call_line_with_no_rows(
        lent_dir):
    # Arrange: the two pods read lent.json a moment apart, and the MCP server admits eric no more
    tools = Tools(SILENT_DENY, listed=LENT_LISTED)
    async with lending_pod(tools, lent_dir) as pod:

        # Act
        response = await _entry(pod, ERIC, SECRET, _call("read_records", '{"entity":"hr"}'))

        # Assert: relayed as any result, and recorded as a call that returned no rows, never an error that says why
        result = response.json()["result"]
        assert result["isError"] is False
        assert [c["text"] for c in result["content"]] == [SILENT_DENY]
        assert len(tools.relays) == 1
        [line] = lines(pod.out)
        assert (line["event"], line["outcome"], line["tools"][0]["rows"], line["tools"][0]["error"]) == (
            "tool_call", "answered", 0, None)


async def test_given_the_mcp_client_throws_quoting_a_token_and_the_secret_when_a_lent_tool_is_called_then_a_fixed_sentence_and_the_type_alone_in_the_log(
        lent_dir, caplog):
    # Arrange
    failure = RuntimeError(f"POST /mcp Authorization: Bearer {TOKEN_IN_THE_FAILURE} AIsolate-Lending: {SECRET} failed")
    async with lending_pod(Tools(failure, listed=LENT_LISTED), lent_dir) as pod:

        # Act
        with caplog.at_level(logging.DEBUG):
            response = await _entry(pod, ERIC, SECRET, _call("read_records", '{"entity":"hr"}'))

        # Assert: the borrower is told the pod's sentence, the log names the failure's type alone, the line holds the
        # call as failed
        assert response.json() == {"jsonrpc": "2.0", "id": 3, "result": {
            "content": [{"type": "text", "text": "the tool server could not be reached"}], "isError": True}}
        # Named as a lent call, by its borrower, so the lending pod's log tells it from a door call
        assert ('the lent call from "workforce-cost" to tool read_records of hr-acme/hr-contracts/v2 failed: '
                "RuntimeError") in caplog.text
        for text in (response.text, caplog.text):
            assert TOKEN_IN_THE_FAILURE not in text and SECRET not in text and lent.sha256_hex(SECRET) not in text
        [line] = lines(pod.out)
        assert (line["outcome"], line["tools"][0]["error"]) == ("error", "failed")


async def test_given_a_borrowers_id_holding_a_line_break_when_its_lent_call_fails_then_the_log_names_it_on_one_line(
        lent_dir, caplog):
    # Arrange: the lent file's reader takes any non-empty string as the borrowing airlock's id
    (lent_dir / lent.FILE).write_text(LENT["file"].replace('"workforce-cost"', '"workforce-cost\\nforged line"'),
                                      encoding="utf-8")
    async with lending_pod(Tools(RuntimeError("relay failed"), listed=LENT_LISTED), lent_dir) as pod:

        # Act
        with caplog.at_level(logging.DEBUG):
            await _entry(pod, ERIC, SECRET, _call("read_records", '{"entity":"hr"}'))

        # Assert: escaped as a JSON string, as the Java pod logs it, so the id starts no line of its own
        assert ('the lent call from "workforce-cost\\nforged line" to tool read_records of hr-acme/hr-contracts/v2 '
                "failed: RuntimeError") in caplog.text
        assert "\nforged line" not in caplog.text


JSON = "application/json"


@pytest.mark.parametrize(("bearer", "method", "content_type", "version", "body", "results", "full_buffer", "status"), [
    pytest.param(ERIC, "POST", JSON, "v1", INITIALIZE, (), False, 200, id="a handshake"),
    pytest.param(ERIC, "POST", JSON, "v1", LIST, (), False, 200, id="a list"),
    pytest.param(ERIC, "POST", JSON, "v1", _call("read_records"), (EVIDENCE,), False, 200, id="a call served"),
    pytest.param(JASMINE, "POST", JSON, "v1", _call("read_records"), (), False, 200, id="a call refused for the role"),
    pytest.param(ERIC, "POST", JSON, "v1", _call("aggregate_records"), (), False, 200,
                 id="a call refused for the tool"),
    pytest.param(ERIC, "POST", JSON, "v1", _call("read_records", '{"boom":true}'),
                 (RuntimeError(f"POST /mcp Authorization: Bearer {TOKEN_IN_THE_FAILURE} AIsolate-Lending: {SECRET}"),),
                 False, 200, id="a call that failed"),
    pytest.param(ERIC, "POST", JSON, None, LIST, (), False, 400, id="a request with no stated version"),
    pytest.param(None, "POST", JSON, "v1", LIST, (), False, 401, id="a proven request with no token"),
    pytest.param("not-a-token", "POST", JSON, "v1", LIST, (), False, 401, id="a proven request with a refused token"),
    pytest.param(ERIC, "GET", None, "v1", None, (), False, 405, id="a GET"),
    pytest.param(ERIC, "POST", "text/plain", "v1", LIST, (), False, 415, id="a body that is not JSON"),
    pytest.param(ERIC, "POST", JSON, "v1", LIST.ljust(65_537), (), False, 413, id="a body over the bound"),
    pytest.param(ERIC, "POST", JSON, "v1", _call("read_records"), (), True, 503, id="a call on a full buffer"),
])
async def test_given_any_request_at_the_entry_when_it_ends_then_no_log_line_span_or_line_holds_the_secret(
        lent_dir, request, caplog, bearer, method, content_type, version, body, results, full_buffer, status):
    # Arrange: the right secret on every request, and a traceparent too, so the spans a request opens are searched
    SPANS.clear()
    trail = request.getfixturevalue("full") if full_buffer else {}
    headers = {"Accept": "application/json, text/event-stream", "AIsolate-Lending": SECRET,
               "traceparent": f"00-{TRACE}-00f067aa0ba902b7-01"}
    for name, value in (("Authorization", None if bearer is None else f"Bearer {bearer}"),
                        ("Content-Type", content_type), ("AIsolate-Borrowing-Version", version)):
        if value is not None:
            headers[name] = value
    async with lending_pod(Tools(*results, listed=LENT_LISTED), lent_dir, **trail) as pod:

        # Act
        with caplog.at_level(logging.DEBUG):
            response = await pod.entry.request(method, LENDING_ROUTE, headers=headers,
                                               content=None if body is None else body.encode("utf-8"))

        # Assert: neither the secret nor its hash, in the log, the spans, the line or the answer, whichever step ended
        # the request; a request past the body's checks opens its spans, and they are among those searched
        assert response.status_code == status
        spans = SPANS.get_finished_spans()
        exposed = [caplog.text, response.text, pod.out.getvalue(),
                   *(f"{s.name} {dict(s.attributes)} {[(e.name, dict(e.attributes)) for e in s.events]} "
                     f"{s.status.description}" for s in spans)]
        if status in (200, 503):
            assert spans
        for text in exposed:
            assert SECRET not in text and lent.sha256_hex(SECRET) not in text


async def test_given_a_proven_pods_traceparent_when_it_calls_then_the_lines_trace_is_that_trace_and_the_root_is_named_lending(
        lent_dir):
    # Arrange: the borrowing exchange's trace, as the borrowing pod sends it
    SPANS.clear()
    async with lending_pod(Tools(EVIDENCE, listed=LENT_LISTED), lent_dir) as pod:

        # Act
        response = await _entry(pod, ERIC, SECRET, _call("read_records"),
                                traceparent=f"00-{TRACE}-00f067aa0ba902b7-01")

        # Assert: both pods' records joined by one trace; the lending's root names the borrower
        assert response.status_code == 200
        [line] = lines(pod.out)
        assert line["trace_id"] == TRACE
    trace = [s for s in SPANS.get_finished_spans() if format(s.context.trace_id, "032x") == TRACE]
    root = next((s for s in trace if s.name == "lending hr-acme/hr-contracts"), None)
    assert root is not None, f"no lending root among {[s.name for s in trace]}"
    assert root.attributes["aisolate.borrower"] == "workforce-cost"
    assert {"admission", "tool read_records"} <= {s.name for s in trace}


# Every request whose secret proves nothing, or that asks no entry: the lending port's every method and a path beside
# the entry, and the entry's path on the pod's own port
NOT_PROVEN = [
    *(pytest.param("entry", method, LENDING_ROUTE, UNKNOWN_SECRET, id=f"an unknown secret, {method}")
      for method in ("POST", "GET", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS", "TRACE")),
    pytest.param("entry", "POST", LENDING_ROUTE, None, id="no secret"),
    pytest.param("entry", "POST", LENDING_ROUTE, [SECRET, SECRET], id="the secret twice"),
    pytest.param("entry", "POST", LENDING_ROUTE, [SECRET, UNKNOWN_SECRET], id="the secret and another"),
    pytest.param("entry", "POST", LENDING_ROUTE, lent.sha256_hex(SECRET), id="its hash as the secret"),
    pytest.param("entry", "POST", LENDING_ROUTE, SECRET[:42], id="42 characters"),
    pytest.param("entry", "POST", LENDING_ROUTE, SECRET + "A", id="44 characters"),
    pytest.param("entry", "POST", LENDING_ROUTE, SECRET + "=", id="base64 with padding"),
    pytest.param("entry", "POST", LENDING_ROUTE, [UNKNOWN_SECRET, SECRET], id="the secret twice, wrong then right"),
    pytest.param("entry", "POST", LENDING_ROUTE, f"{SECRET}, {UNKNOWN_SECRET}", id="right and wrong in one field"),
    *(pytest.param("entry", method, path, SECRET, id=f"the secret at {path}, {method}")
      for path in ("/lending/mcp/", "/lending", "/", "/lending/mcp/tools", "/v1/spaces/hr-acme/airlocks/hr-contracts"
                   "/versions/v2/mcp") for method in ("POST", "GET")),
    *(pytest.param("chat-port", method, LENDING_ROUTE, SECRET, id=f"the secret on the pod's own port, {method}")
      for method in ("POST", "GET", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS")),
]


@pytest.mark.parametrize(("at", "method", "path", "secret"), NOT_PROVEN)
async def test_given_any_request_when_the_entry_is_asked_then_no_token_is_verified_before_the_secret_is_proven(
        lent_dir, caplog, at, method, path, secret):
    # Arrange: a valid token and a stated version, so nothing but the secret and the path can refuse it
    verifier = Counting()
    tools = Tools(EVIDENCE, listed=LENT_LISTED)
    sent = [] if secret is None else secret if isinstance(secret, list) else [secret]
    fields = [("Authorization", f"Bearer {ERIC}"), ("AIsolate-Borrowing-Version", "v1"),
              ("Content-Type", "application/json"), *(("AIsolate-Lending", value) for value in sent)]
    async with lending_pod(tools, lent_dir, verifier=verifier) as pod:
        client = pod.entry if at == "entry" else pod.pod

        # Act
        with caplog.at_level(logging.DEBUG):
            response = await client.request(method, path, headers=fields,
                                            content=None if method in ("GET", "HEAD", "OPTIONS", "TRACE")
                                            else _call("read_records").encode())

        # Assert: the lending port's own 404, decided before any token is looked at; no value sent, nor the secret, nor
        # its hash, in the pod's log
        for held in (*sent, SECRET, lent.sha256_hex(SECRET)):
            assert held not in caplog.text
        assert response.status_code == 404
        assert response.headers.get_list("content-type") == ["application/problem+json"]
        if method != "HEAD":
            assert response.content == NOT_FOUND
        assert {name.lower() for name in response.headers} <= FRAMING
        assert verifier.verified == 0
        assert tools.relays == []
        assert pod.out.getvalue() == ""


async def test_given_a_proven_request_when_the_entry_serves_it_then_nothing_behind_the_gate_holds_the_secrets_field(
        lent_dir, monkeypatch):
    # Arrange: the request the entry reads its body from, and the one its door hands the SDK, each seen as it is
    seen = []
    read, handed_over = door.read, door.Door.handed_over

    async def reading(request):
        seen.append(request.scope["headers"])
        return await read(request)

    async def handing_over(self, caller, message, request, answer=None):
        seen.append(request.scope["headers"])
        return await handed_over(self, caller, message, request, answer=answer)

    monkeypatch.setattr(door, "read", reading)
    monkeypatch.setattr(door.Door, "handed_over", handing_over)
    async with lending_pod(Tools(EVIDENCE, listed=LENT_LISTED), lent_dir) as pod:

        # Act
        listed = await _entry(pod, ERIC, SECRET, LIST)
        called = await _entry(pod, ERIC, SECRET, _call("read_records"))

    # Assert: both served, so the gate proved the secret; behind it, neither its field nor its value
    assert (listed.status_code, called.status_code) == (200, 200)
    assert len(seen) == 4
    assert [name for headers in seen for name, _ in headers if name == b"aisolate-lending"] == []
    assert [value for headers in seen for _, value in headers if SECRET.encode() in value] == []


def test_given_the_entrys_source_when_read_then_it_names_neither_callers_nor_tool_callers():
    # Arrange: the behavioural pair above fails when either list is consulted; this holds what no request can show,
    # that the entry's own code never reads them
    source = Path(lending.__file__).read_text(encoding="utf-8")

    # Act
    named = [name for name in ("callers", "tool_callers") if name in source]

    # Assert
    assert named == []


async def test_given_a_lent_tool_its_mcp_server_does_not_list_when_two_requests_list_then_one_warning(lent_dir, caplog):
    # Arrange: count_records, lent to workforce-cost and listed by the version, is not listed by its MCP server; the
    # entry's door is built for each request
    tools = Tools(listed=LENT_LISTED)
    async with lending_pod(tools, lent_dir) as pod:

        # Act
        with caplog.at_level(logging.WARNING, logger="aisolate_airlock.door"):
            first = await _entry(pod, ERIC, SECRET, LIST)
            second = await _entry(pod, ERIC, SECRET, LIST)

        # Assert: once per pod, for the version and the tool, not once per request
        assert [r.json()["result"]["tools"][0]["name"] for r in (first, second)] == ["read_records", "read_records"]
        assert tools.listings == 2
        warned = [r.getMessage() for r in caplog.records if "count_records" in r.getMessage()]
        assert warned == ["hr-acme/hr-contracts/v2: its MCP server does not list tool count_records, so its door "
                          "leaves it out"]
