"""``conformance/cases/audit/text-mode.json``: what an airlock pod writes where, by whether it has the backend's ingest
and what ``AISOLATE_AUDIT_TEXT`` says. Each case makes its pod's audit trail from the environment the controller
renders, as the pod's start makes it, against a stub of the backend's ingest port, and a person asks the pod. Shared
with the Java airlock (``AuditTextConformanceTest``)."""

import asyncio
import io
import json
import logging
import time
from pathlib import Path

import pytest
from conftest import read_case
from support import GOOD, IN_FORMAT, PATH, SALARY, AuditBackend, Model, Reply, Tools, harness, tool_call

from aisolate_airlock.__main__ import audit_trail

pytestmark = pytest.mark.anyio

TEXT_MODE = read_case("audit", "text-mode.json")
QUESTION = TEXT_MODE["question"]
# A token of the question that no other text of the run holds: looked for in place of the whole question, so any part
# of it in clear that holds the marker is found too.
MARKER = TEXT_MODE["marker"]
CASES = TEXT_MODE["cases"]
AS_JSON = {**GOOD, "Accept": "application/json"}


@pytest.fixture
def backend():
    stub = AuditBackend()
    yield stub
    stub.close()


def _environment(case: dict, backend: AuditBackend, pod: Path) -> dict[str, str]:
    """The airlock's audit settings as the controller renders them: the ingest's URL and the version's token, or none,
    and the buffer on the pod's own disk; the case's variable where an operator's would be. Made afresh, so no variable
    the machine exports is among them."""
    environment = {"AISOLATE_AUDIT_BUFFER_DIR": str(pod / "buffer")}
    if case["ingest"]:
        token = pod / "token"
        token.write_text("the-ingest-token\n")
        environment |= {"AISOLATE_AUDIT_URL": backend.ingest_url, "AISOLATE_AUDIT_TOKEN_FILE": str(token)}
    if "text" in case:
        environment["AISOLATE_AUDIT_TEXT"] = case["text"]
    return environment


def _buffered(pod: Path) -> list[str]:
    """The lines waiting on the pod's disk; none where it keeps no buffer, or for a file the sender took between the
    listing and the read."""
    lines = []
    for file in sorted((pod / "buffer").glob("*.json")):
        try:
            lines.append(file.read_text(encoding="utf-8"))
        except FileNotFoundError:
            pass
    return lines


def _line_of(lines: list[str], trace_id: str) -> str | None:
    return next((line for line in lines if json.loads(line)["trace_id"] == trace_id), None)


async def _until(condition, seconds: float) -> bool:
    deadline = time.monotonic() + seconds
    while not condition() and time.monotonic() < deadline:
        await asyncio.sleep(0.01)
    return bool(condition())


async def _asked(client) -> str:
    """The exchange's trace id."""
    response = await client.post(PATH, json={"message": QUESTION}, headers=AS_JSON)
    assert response.status_code == 200, response.text
    return response.json()["trace_id"]


@pytest.mark.parametrize("case", CASES, ids=[case["id"] for case in CASES])
async def test_given_an_installs_mode_when_a_person_asks_then_the_line_and_where_the_question_is(
        case, backend, tmp_path, caplog, capfd):
    # Arrange: everything the pod logs is kept, down to its HTTP clients' own lines, and whatever reaches the process's
    # stdout and stderr by any other way, a print included, as Java's CapturedOutput keeps both
    caplog.set_level(logging.DEBUG)
    expect = case["expect"]
    ingest = case["ingest"]
    environment = _environment(case, backend, tmp_path)
    if "start" in expect:
        # Act
        with pytest.raises(ValueError) as refused:
            audit_trail(environment)

        # Assert: the start is refused, before any question, naming the setting as written
        assert str(refused.value) == expect["start"]
        return
    out = io.StringIO()
    trail = audit_trail(environment, out=out)
    trail.sink.start()
    # Each exchange reads a record, then answers, as the airlock's prompt asks; at most two
    model = Model(Reply("", [tool_call()]), IN_FORMAT, Reply("", [tool_call()]), IN_FORMAT)
    client, _ = harness(model, Tools(SALARY, SALARY), audit_log=trail)
    try:
        # Act: the ingest takes the first line; with one, the second waits in the buffer
        first = await _asked(client)
        if ingest:
            # Taken and gone from the disk, so the buffer holds the second line alone
            assert await _until(lambda: _line_of(backend.received, first) and not _buffered(tmp_path), 60)
            backend.answer_ingest(503)
            second = await _asked(client)
            assert await _until(lambda: _line_of(_buffered(tmp_path), second), 10)

        # Assert: every copy of every line says the case's text; stdout is the trail's lines and the pod's own log
        printed = out.getvalue().splitlines()
        assert len(printed) == (2 if ingest else 1)
        buffered, received = _buffered(tmp_path), list(backend.received)
        copies = printed + received + buffered
        assert len(copies) == (4 if ingest else 1)
        assert [json.loads(line)["text"] for line in copies] == [expect["text"]] * len(copies)
        assert bool(backend.key_requests) is expect["key_asked"]
        captured = capfd.readouterr()
        stdout = out.getvalue() + caplog.text + captured.out + captured.err
        found = {where for where, texts in (("stdout", [stdout]), ("buffer", buffered), ("ingest", received))
                 if any(MARKER in text for text in texts)}
        assert found == set(expect["question_in"])
    finally:
        trail.sink.close()
        if trail.keys is not None:
            trail.keys.close()
