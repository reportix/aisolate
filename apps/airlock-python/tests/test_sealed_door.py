"""``SealedDoorIntegrationTest`` for the Python airlock: the door on a pod with an ingest. A call's line, and a refused
call's, leave it sealed for the caller, on stdout, in the buffer and to the backend, while the caller gets the tool's
answer. The backend is a stub with key pairs of its own, so the test opens what the pod sealed. The pod allows one call
a minute per person, so a person's second call is refused by the limit."""

import asyncio
import contextlib
import json
import logging
import time

import httpx2
import pytest
from support import SCHEMA, SALARY, AuditBackend, DoesNotOpen, People, Tools, door_pod, open_sealed, person

from aisolate_airlock import audit, jsonw
from aisolate_airlock.audit_keys import AuditKeys, keys_url_of
from aisolate_airlock.door import DoorLimit
from aisolate_airlock.mcp_client import ToolServer

pytestmark = pytest.mark.anyio

# A value of the row the tool answers: it goes to the caller and nowhere else
ROW_VALUE = SALARY["rows"][0]["full_name"]
EVIDENCE = jsonw.dumps(SALARY)
RTL = "إريك"
EMOJI = "\U0001f600"
ERIC = person("u-eric", "eric@example.com", ["employee"], azp="agents")
LEO = person("u-leo", "leo@example.com", ["employee"], azp="agents")
# What the MCP client's failure quotes: the person's token and the statement it ran
TOKEN_IN_THE_FAILURE = "eyJhbGciOiJSUzI1NiJ9.a-persons-token"
STATEMENT_IN_THE_FAILURE = "SELECT full_name, gross_salary FROM conf.compensation"


@pytest.fixture
def backend():
    stub = AuditBackend()
    yield stub
    stub.close()


class Sealed:
    """A pod with an ingest, as the controller renders it, and what it wrote."""

    def __init__(self, client, out, sink: audit.AuditSink):
        self.client, self.out, self.sink = client, out, sink

    async def call(self, bearer: str, tool: str, arguments: str | None):
        sent = "" if arguments is None else f',"arguments":{arguments}'
        body = f'{{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{{"name":"{tool}"{sent}}}}}'
        return await self.client.post("/v1/spaces/acme/airlocks/hr/versions/v1/mcp", content=body.encode("utf-8"),
                                      headers={"Authorization": f"Bearer {bearer}",
                                               "Content-Type": "application/json",
                                               "Accept": "application/json, text/event-stream"})

    def buffered(self) -> list[str]:
        """The lines waiting on the pod's disk; none for a file the sender took between the listing and the read."""
        found = []
        for file in sorted(self.sink.dir.glob("*.json")):
            with contextlib.suppress(FileNotFoundError):
                found.append(file.read_text())
        return found


@pytest.fixture
def sealed(backend, tmp_path):
    """Makes the pod: the ingest's URL, the version's ingest token and the buffer, as the controller mounts them; its
    sender runs. One call a minute per person. Its sink and its key client are closed at the end."""

    @contextlib.asynccontextmanager
    async def pod(tools):
        token = tmp_path / "token"
        token.write_text("the-ingest-token\n")
        sink = audit.AuditSink(backend.ingest_url, str(token), str(tmp_path / "buffer"), 1 << 20, True, 0.01, 0.05,
                               drain=1.0)
        sink.start()
        keys = AuditKeys(keys_url_of(backend.ingest_url), str(token))
        try:
            async with door_pod(tools, verifier=People(), sink=sink, keys=keys, limit=DoorLimit(1, 1)) as (client, out):
                yield Sealed(client, out, sink)
        finally:
            sink.close()
            keys.close()

    return pod


async def _until(condition, seconds: float = 10.0) -> bool:
    deadline = time.monotonic() + seconds
    while not condition() and time.monotonic() < deadline:
        await asyncio.sleep(0.01)
    return bool(condition())


async def _received(backend: AuditBackend, count: int) -> list[str]:
    """The lines the ingest took, once it has taken this many."""
    assert await _until(lambda: len(backend.received) >= count)
    return list(backend.received)


@pytest.mark.parametrize(("arguments", "distinct"), [
    pytest.param(f'{{"entity":"hr.compensation","name":"{RTL}"}}', RTL, id="a right-to-left name"),
    pytest.param(f'{{"entity":"hr.compensation","note":"{EMOJI}"}}', EMOJI, id="an emoji outside the basic plane"),
    pytest.param(None, None, id="no arguments at all"),
    pytest.param("{}", None, id="empty arguments"),
])
async def test_given_an_ingest_when_a_tool_caller_calls_then_the_line_is_sealed_for_them_and_opens_to_what_was_sent(
        backend, sealed, arguments, distinct):
    # Arrange: eric, through the tool caller agents
    sent = json.loads(arguments or "{}")
    tools = Tools(EVIDENCE)
    async with sealed(tools) as pod:

        # Act
        response = await pod.call(ERIC, "read_my_records", arguments)

        # Assert: the caller gets the row; the line is sealed for eric's sub and opens to exactly the arguments sent,
        # which were relayed as they are
        assert response.status_code == 200
        assert ROW_VALUE in response.text
        [received] = await _received(backend, 1)
        buffered = pod.buffered()
    line = json.loads(received)
    assert (line["event"], line["text"]) == ("tool_call", "sealed")
    assert [request.subject for request in backend.key_requests] == ["u-eric"]
    opened = open_sealed(line, AuditBackend.private_key())
    assert json.loads(opened["tools[0].args"]) == sent
    assert [relay[1] for relay in tools.relays] == [sent]
    # Neither on stdout, where the sealed line is, nor at the backend, nor in the buffer
    assert received in pod.out.getvalue()
    copies = [received, pod.out.getvalue(), *buffered]
    assert all(ROW_VALUE not in text for text in copies)
    if distinct is not None:
        assert all(distinct not in text for text in copies)


async def test_given_the_ingest_away_when_a_tool_caller_calls_then_the_buffered_line_is_sealed(backend, sealed):
    # Arrange
    backend.answer_ingest(503)
    async with sealed(Tools(EVIDENCE)) as pod:

        # Act
        response = await pod.call(ERIC, "read_my_records", f'{{"name":"{RTL}"}}')

        # Assert: the line waits on the pod's disk, sealed like every other copy
        assert response.status_code == 200
        assert await _until(lambda: pod.buffered() != [])
        buffered = pod.buffered()[0]
        assert RTL not in buffered and ROW_VALUE not in buffered
        assert json.loads(buffered)["text"] == "sealed"
        # The next test's lines are not held behind this one
        backend.answer_ingest(201)
        assert await _until(lambda: pod.buffered() == [])


@pytest.mark.parametrize(("tool", "calls", "reason", "code"), [
    pytest.param("other", 1, "tool", -32602, id="a tool the version does not list"),
    pytest.param("read_my_records", 2, "limit", -32000, id="a call past the limit"),
])
async def test_given_a_refused_call_when_its_line_is_opened_then_it_holds_the_arguments_sent(
        backend, sealed, tool, calls, reason, code):
    # Arrange: the limit allows one call a minute, so the second of two is refused
    arguments = f'{{"entity":"hr.compensation","name":"{RTL}"}}'
    async with sealed(Tools(EVIDENCE)) as pod:
        for _ in range(calls - 1):
            await pod.call(ERIC, tool, arguments)

        # Act
        response = await pod.call(ERIC, tool, arguments)

        # Assert
        assert response.status_code == 200
        assert response.json()["error"]["code"] == code
        received = await _received(backend, calls)
    refusal = next(json.loads(line) for line in received if json.loads(line)["event"] == "refusal")
    assert refusal["reason"] == reason
    assert RTL not in json.dumps(refusal, ensure_ascii=False)
    opened = open_sealed(refusal, AuditBackend.private_key())
    assert json.loads(opened["tools[0].args"]) == json.loads(arguments)


async def test_given_two_tool_callers_when_they_call_at_once_then_each_is_relayed_sealed_and_limited_as_itself(
        backend, sealed):
    # Arrange: each person's key is their own, made now, since a pair takes a while; both relays are held until both
    # are in flight
    backend.answer_keys_per_person()
    eric_key, leo_key = AuditBackend.private_key_of("u-eric"), AuditBackend.private_key_of("u-leo")
    tools = Tools(EVIDENCE, EVIDENCE)
    arrived, both = [], asyncio.Event()

    async def together():
        arrived.append(None)
        if len(arrived) == 2:
            both.set()
        await asyncio.wait_for(both.wait(), 30)

    tools.on_relay = together
    async with sealed(tools) as pod:

        # Act
        erics_call, leos_call = await asyncio.gather(pod.call(ERIC, "read_my_records", '{"asker":"eric"}'),
                                                     pod.call(LEO, "read_my_records", '{"asker":"leo"}'))
        tools.on_relay = None
        erics_second = await pod.call(ERIC, "read_my_records", '{"asker":"eric"}')

        # Assert: both answered, a limit of one a minute notwithstanding, each relayed with its own bearer
        received = await _received(backend, 3)
    for answer in (erics_call, leos_call):
        assert answer.status_code == 200
        assert answer.json()["result"]["isError"] is False
    assert sorted((args["asker"], bearer) for _, args, bearer, _ in tools.relays) == [("eric", ERIC), ("leo", LEO)]
    # Each line sealed with its own person's key, which the other's does not open
    lines = [json.loads(line) for line in received if json.loads(line)["event"] == "tool_call"]
    assert len(lines) == 2
    for line in lines:
        erics = line["user"] == "eric@example.com"
        own, others = (eric_key, leo_key) if erics else (leo_key, eric_key)
        assert json.loads(open_sealed(line, own)["tools[0].args"])["asker"] == ("eric" if erics else "leo")
        with pytest.raises(DoesNotOpen):
            open_sealed(line, others)
    # Eric's window holds his own call alone: his second is refused, leo's call took nothing of it
    assert erics_second.json()["error"]["code"] == -32000


async def test_given_the_mcp_client_throws_quoting_a_token_and_a_statement_when_called_then_a_fixed_sentence(
        backend, sealed, caplog):
    # Arrange: the client's failure quotes what it was sending; none of it may leave the pod or reach its log
    failure = RuntimeError(f"POST /mcp Authorization: Bearer {TOKEN_IN_THE_FAILURE} failed while running "
                           f"{STATEMENT_IN_THE_FAILURE}")
    async with sealed(Tools(failure)) as pod:

        # Act
        with caplog.at_level(logging.DEBUG):
            response = await pod.call(ERIC, "read_my_records", '{"entity":"hr"}')

        # Assert: the caller is told the pod's sentence, the log names the failure's type alone, the line holds the
        # call as failed, with no arguments to seal
        assert response.status_code == 200
        assert response.json() == {"jsonrpc": "2.0", "id": 3, "result": {
            "content": [{"type": "text", "text": "the tool server could not be reached"}], "isError": True}}
        [received] = await _received(backend, 1)
    assert "RuntimeError" in caplog.text
    for text in (response.text, caplog.text, pod.out.getvalue(), received):
        assert TOKEN_IN_THE_FAILURE not in text and STATEMENT_IN_THE_FAILURE not in text
    line = json.loads(received)
    assert (line["outcome"], line["tools"][0]["error"], line["tools"][0]["data_source"]) == ("error", "failed", None)
    assert "args" not in line["tools"][0]
    assert line["sealed"]["parts"]["tools"] == [None]


async def test_given_a_lone_surrogate_in_a_calls_arguments_when_relayed_then_server_and_sealed_line_get_the_same_value(
        backend, sealed):
    # Arrange: the real MCP client, over a transport that answers as the version's MCP server and keeps what it got. A
    # lone surrogate's escape is read as Jackson reads it, one UTF-16 unit UTF-8 cannot hold: the Java pod sends ? for
    # it, the byte String.getBytes writes, and seals the same ?
    sent = []

    def server(request: httpx2.Request) -> httpx2.Response:
        body = json.loads(request.content)
        if body["method"] == "tools/list":
            result = {"tools": [{"name": "read_my_records", "description": "", "inputSchema": json.loads(SCHEMA)}]}
        else:
            sent.append(body["params"]["arguments"])
            result = {"content": [{"type": "text", "text": EVIDENCE}], "isError": False}
        return httpx2.Response(200, json={"jsonrpc": "2.0", "id": body["id"], "result": result})

    tools = ToolServer("http://localhost:8081/mcp", transport=httpx2.MockTransport(server))
    async with sealed(tools) as pod:

        # Act
        response = await pod.call(ERIC, "read_my_records", '{"note":"hr.\\ud800x"}')

        # Assert: answered; what the server ran is what the line seals
        assert response.json()["result"]["isError"] is False
        [received] = await _received(backend, 1)
    line = json.loads(received)
    assert sent == [{"note": "hr.?x"}]
    assert line["outcome"] == "answered"
    assert json.loads(open_sealed(line, AuditBackend.private_key())["tools[0].args"]) == {"note": "hr.?x"}
