"""``SealedLendingIntegrationTest`` for the Python airlock: the lending entry on a pod with an ingest. A lent call's
line, and a refused lent call's, leave it sealed for the person, on stdout, in the buffer and to the backend, its
borrower readable, while the borrowing pod gets the tool's answer. The backend is a stub with key pairs of its own, so the test
opens what the pod sealed. The pod allows one call a minute per person, so a person's second call is refused by the
limit."""

import asyncio
import contextlib
import json
import time

import pytest
from aisolate_runtime import lent
from support import LENT_LISTED, SALARY, AuditBackend, Tools, lending_pod, open_sealed, person

from aisolate_airlock import audit, jsonw
from aisolate_airlock.app import LENDING_ROUTE
from aisolate_airlock.audit_keys import AuditKeys, keys_url_of
from aisolate_airlock.door import DoorLimit
from conftest import read_case

pytestmark = pytest.mark.anyio

SECRET = read_case("lending", "lent-file.json")["secrets"]["workforce-cost"]
# A value of the row the tool answers: it goes to the borrowing pod and nowhere else
ROW_VALUE = SALARY["rows"][0]["full_name"]
EVIDENCE = jsonw.dumps({**SALARY, "rules": ["own-record"]})
# A value of the arguments sent: sealed, never in clear
SENT = "إريك"
# The Java entry's 503 (LendingEntryIntegrationTest) by its members and values; the key order is the Python door's own
# (door.problem_document), as for every problem document but the 404, which the conformance cases compare in any
# order
UNAVAILABLE = b'{"title":"Service Unavailable","status":503,"detail":"audit unavailable"}'
PEOPLE = {"eric": person("u-eric", "eric@example.com", ["employee"], azp="workforce-chat"),
          "jasmine": person("u-jasmine", "jasmine@example.com", [], azp="workforce-chat")}


@pytest.fixture
def backend():
    stub = AuditBackend()
    yield stub
    stub.close()


class Sealed:
    """A lending pod with an ingest, as the controller renders it, and what it wrote."""

    def __init__(self, pod, sink: audit.AuditSink):
        self.pod, self.sink = pod, sink

    async def call(self, bearer: str, tool: str, arguments: str):
        """At the entry, with workforce-cost's secret and the version it states."""
        body = f'{{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{{"name":"{tool}","arguments":{arguments}}}}}'
        return await self.pod.entry.post(LENDING_ROUTE, content=body.encode("utf-8"),
                                         headers={"Authorization": f"Bearer {bearer}",
                                                  "Content-Type": "application/json",
                                                  "Accept": "application/json, text/event-stream",
                                                  "AIsolate-Lending": SECRET, "AIsolate-Borrowing-Version": "v1"})

    def buffered(self) -> list[str]:
        """The lines waiting on the pod's disk; none for a file the sender took between the listing and the read."""
        found = []
        for file in sorted(self.sink.dir.glob("*.json")):
            with contextlib.suppress(FileNotFoundError):
                found.append(file.read_text())
        return found


@pytest.fixture
def sealed(backend, tmp_path):
    """Makes the pod: the ingest's URL, the version's ingest token and the buffer, as the controller mounts them, and
    lent.json in its lending directory; its sender runs. One call a minute per person. Its sink and its key client are
    closed at the end."""

    @contextlib.asynccontextmanager
    async def pod(tools):
        token = tmp_path / "token"
        token.write_text("the-ingest-token\n")
        lending = tmp_path / "lending"
        lending.mkdir()
        (lending / lent.FILE).write_text(read_case("lending", "lent-file.json")["file"], encoding="utf-8")
        sink = audit.AuditSink(backend.ingest_url, str(token), str(tmp_path / "buffer"), 1 << 20, True, 0.01, 0.05,
                               drain=1.0)
        sink.start()
        keys = AuditKeys(keys_url_of(backend.ingest_url), str(token))
        try:
            async with lending_pod(tools, lending, sink=sink, keys=keys, limit=DoorLimit(1, 1)) as lending_pod_:
                yield Sealed(lending_pod_, sink)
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


async def test_given_an_ingest_when_a_lent_tool_is_called_then_the_line_is_sealed_for_the_person_and_its_borrower_is_readable(
        backend, sealed):
    # Arrange: eric, who holds a role of hr-acme
    arguments = f'{{"entity":"hr.compensation","name":"{SENT}"}}'
    tools = Tools(EVIDENCE, listed=LENT_LISTED)
    async with sealed(tools) as pod:

        # Act
        response = await pod.call(PEOPLE["eric"], "read_records", arguments)

        # Assert: the borrowing pod gets the row; the line is sealed for eric's sub, opens to the arguments sent, which
        # were relayed with the borrower's mark, and names the borrower readably
        assert response.status_code == 200
        assert ROW_VALUE in response.text
        [received] = await _received(backend, 1)
        buffered = pod.buffered()
    line = json.loads(received)
    assert (line["event"], line["text"]) == ("tool_call", "sealed")
    assert line["borrower"] == {"space": "planning", "airlock": "workforce-cost", "version": "v1"}
    assert [request.subject for request in backend.key_requests] == ["u-eric"]
    opened = open_sealed(line, AuditBackend.private_key())
    assert json.loads(opened["tools[0].args"]) == json.loads(arguments)
    assert tools.borrowers == ["workforce-cost"]
    # Neither on stdout, where the sealed line is, nor at the backend, nor in the buffer
    assert received in pod.pod.out.getvalue()
    for text in (received, pod.pod.out.getvalue(), *buffered):
        assert ROW_VALUE not in text and SENT not in text


@pytest.mark.parametrize(("who", "tool", "calls", "reason"), [
    pytest.param("jasmine", "read_records", 1, "role", id="a person without a role"),
    pytest.param("eric", "aggregate_records", 1, "tool", id="a tool lent to another airlock"),
    pytest.param("eric", "read_records", 2, "limit", id="a call past the limit"),
])
async def test_given_a_refused_lent_call_when_its_line_is_opened_then_it_holds_the_arguments_sent(
        backend, sealed, who, tool, calls, reason):
    # Arrange: the limit allows one call a minute, so the second of two is refused
    arguments = f'{{"entity":"hr.compensation","name":"{SENT}"}}'
    async with sealed(Tools(EVIDENCE, listed=LENT_LISTED)) as pod:
        for _ in range(calls - 1):
            await pod.call(PEOPLE[who], tool, arguments)

        # Act
        response = await pod.call(PEOPLE[who], tool, arguments)

        # Assert: the refusal sealed for the person, its arguments in its sealed part, never in clear; its borrower
        # readable
        assert response.status_code == 200
        received = await _received(backend, calls)
    refusal = next(json.loads(line) for line in received if json.loads(line)["event"] == "refusal")
    assert (refusal["reason"], refusal["text"], refusal["borrower"]["airlock"]) == (reason, "sealed", "workforce-cost")
    assert SENT not in json.dumps(refusal, ensure_ascii=False)
    opened = open_sealed(refusal, AuditBackend.private_key())
    assert json.loads(opened["tools[0].args"]) == json.loads(arguments)


@pytest.mark.parametrize("who", ["eric", "jasmine"])
async def test_given_no_audit_key_on_a_pod_that_fails_closed_when_a_lent_tool_is_called_then_503_and_nothing_relayed(
        backend, sealed, who):
    # Arrange: the backend makes no key now, and the pod fails closed, as it does by default. eric holds a role, jasmine
    # none, so her call would be refused with a line sealed for her: the key is asked before the person is judged
    backend.answer_keys(503, "")
    tools = Tools(EVIDENCE, listed=LENT_LISTED)
    async with sealed(tools) as pod:

        # Act
        response = await pod.call(PEOPLE[who], "read_records", "{}")

        # Assert: no lent call without its record, and no line, sealed or clear
        assert (response.status_code, response.content) == (503, UNAVAILABLE)
        assert tools.relays == []
        assert pod.pod.out.getvalue() == ""
        assert backend.received == []
