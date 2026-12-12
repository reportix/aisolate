"""``AuditSinkTest`` and ``AuditLogTest`` for the Python airlock: the buffer and its sender, and what each line is,
sealed, clear or dropped."""

import io
import json
import logging
import re
import threading
import time
from datetime import UTC, datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from types import SimpleNamespace
from typing import NamedTuple

import jsonschema
import pytest
from cryptography.hazmat.primitives.asymmetric import ec

from aisolate_airlock import audit, jsonw, seal
from aisolate_airlock.audit_keys import AuditKeys, AuditKeyUnavailable
from aisolate_runtime.config import Borrower
from conftest import conformance_dir
from support import AIRLOCK, AuditBackend, open_sealed


class Ingest:
    """The backend's ingest: answers each POST with the next scripted status, records what it took."""

    def __init__(self, *statuses):
        self.statuses = list(statuses)
        self.received: list[tuple[str, bytes]] = []
        ingest = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                body = self.rfile.read(int(self.headers["Content-Length"]))
                status = ingest.statuses.pop(0) if ingest.statuses else 201
                if status in (200, 201):
                    ingest.received.append((self.headers["Authorization"], body))
                self.send_response(status)
                self.send_header("Content-Length", "0")
                self.end_headers()

            def log_message(self, *args):
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.url = f"http://127.0.0.1:{self.server.server_port}/v1/audit/events"


def _until(condition, seconds=5.0):
    deadline = time.monotonic() + seconds
    while not condition() and time.monotonic() < deadline:
        time.sleep(0.01)
    return condition()


@pytest.fixture
def token(tmp_path):
    path = tmp_path / "token"
    path.write_text("code-token\n")
    return path


def test_given_ingest_away_then_back_when_lines_offered_then_delivered_in_order_with_the_token(tmp_path, token):
    # Arrange
    ingest = Ingest(503, 503)
    sink = audit.AuditSink(ingest.url, str(token), str(tmp_path / "buffer"), 1 << 20, True, 0.01, 0.05)
    sink.start()
    dropped = audit.DROPPED._value.get()

    # Act
    for n in range(3):
        assert sink.offer(f'{{"n":{n}}}')

    # Assert
    assert _until(lambda: len(ingest.received) == 3)
    assert ingest.received == [("Bearer code-token", f'{{"n":{n}}}'.encode()) for n in range(3)]
    assert _until(lambda: sink.bytes == 0 and not list((tmp_path / "buffer").iterdir()))
    # Retried, so kept: nothing was dropped
    assert audit.DROPPED._value.get() == dropped
    sink.close()


def test_given_line_refused_with_400_when_sent_then_dropped_counted_and_the_next_goes_on(tmp_path, token, caplog):
    # Arrange
    ingest = Ingest(400)
    sink = audit.AuditSink(ingest.url, str(token), str(tmp_path), 1 << 20, True, 0.01, 0.05)
    sink.start()
    dropped = audit.DROPPED._value.get()

    # Act
    sink.offer('{"n":0}')
    sink.offer('{"n":1}')

    # Assert: a 400 is never retried, it would hold back every line behind it; the line left the trail, so it counts
    # as one the pod dropped, and the log still says which
    assert _until(lambda: [body for _, body in ingest.received] == [b'{"n":1}'])
    assert audit.DROPPED._value.get() == dropped + 1
    assert "refused by the backend" in caplog.text
    sink.close()


@pytest.mark.parametrize(("fail_closed", "accepting", "kept"), [(True, False, True), (False, True, False)],
                         ids=["fail-closed", "fail-open"])
def test_given_full_buffer_when_offered_then_fail_closed_refuses_questions_else_drops_lines(tmp_path, fail_closed,
                                                                                           accepting, kept):
    # Arrange
    sink = audit.AuditSink("http://127.0.0.1:9/v1/audit/events", None, str(tmp_path), 4, fail_closed)
    sink.dir.mkdir(exist_ok=True)
    sink.offer('{"n":0}')

    # Act
    second = sink.offer('{"n":1}')

    # Assert
    assert sink.accepting() is accepting
    assert second is kept


def test_given_a_buffer_the_disk_refuses_when_offered_then_dropped_and_the_log_names_the_failures_type_alone(
        tmp_path, token, caplog):
    # Arrange: never started, so the buffer's directory does not exist
    sink = audit.AuditSink("http://127.0.0.1:9/v1/audit/events", str(token), str(tmp_path / "buffer"), 1 << 20, True)

    # Act
    kept = sink.offer('{"n":0}')

    # Assert: what is offered is on the path of an exchange, where a message is kept out of stdout
    assert kept is False
    assert _logged(caplog) == [("ERROR", "audit line 0 could not be buffered: FileNotFoundError")]
    assert "0.tmp" not in caplog.text


def test_given_lines_left_by_an_earlier_start_when_started_then_sent_first_and_numbering_goes_on(tmp_path, token):
    # Arrange
    (tmp_path / f"{7:019d}.json").write_text('{"n":"old"}')
    (tmp_path / "8.tmp").write_text("half")
    ingest = Ingest()
    sink = audit.AuditSink(ingest.url, str(token), str(tmp_path), 1 << 20, True, 0.01, 0.05)

    # Act
    sink.start()
    sink.offer('{"n":"new"}')

    # Assert
    assert _until(lambda: len(ingest.received) == 2)
    assert [body for _, body in ingest.received] == [b'{"n":"old"}', b'{"n":"new"}']
    assert not (tmp_path / "8.tmp").exists()
    sink.close()


QUESTION = "What does the walrus clause say?"
ANSWER = "The walrus clause gives three months."
ARGUMENT = "walrus-clause"
QUOTE = "Either party may end the walrus agreement with notice."
TEXTS = (QUESTION, ANSWER, ARGUMENT, QUOTE)
SUBJECT = "8f2c-eric"
# What the tool server says it applied: the rule that matched, and its restrictions' fingerprint.
RULES = ["own-record"]
FINGERPRINT = "faadcc93a2bd8092ca115b85c4bb74f868ea4f0bdfad2505431d364c6199d856"
ROWS_HASH = "5c1e9b0a4d7f2e8c3b6a1d0f9e8c7b6a5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a"


def _exchange(**request_format) -> dict:
    """An exchange with each of the four texts: question, answer, a tool argument, a quote; ``request_format`` the
    fields of the format it was asked in, none for the chat endpoint."""
    return audit._line(datetime(2026, 10, 16, 20, 15, 30, 123000, tzinfo=UTC), "exchange",
                       "4bf92f3577b34da6a3ce929d0e0e4736", "acme", "hr", "v1", "7b2280eab4b5", "eric@example.com",
                       "acme-chat", None, QUESTION, ANSWER, "answered", None,
                       [{"name": "read_records", "args": {"entity": ARGUMENT}, "data_source": "hr", "rows": 1,
                         "rule_version": "v1.7b2280eab4b5", "rules": RULES, "obligations_hash": FINGERPRINT,
                         "sql_hash": "3f9a1c0d2b7e", "rows_hash": ROWS_HASH, "error": None}],
                       ["ev-1", "ev-2"], [], {"sourced": 0, "computed": 0, "unsourced": 0, "mismatch": 0},
                       {"segments": [{"text": ANSWER}], "figures": [], "tables": [],
                        "quotes": [{"id": "q1", "status": "quoted", "evidence": "ev-2", "text": QUOTE}]},
                       {"provider": "ollama", "name": "qwen3", "calls": 2, "input_tokens": 200, "output_tokens": 40},
                       1840, **request_format)


class Pod(NamedTuple):
    log: audit.AuditLog
    out: io.StringIO
    buffer: Path

    def buffered(self) -> list[str]:
        return [file.read_text() for file in sorted(self.buffer.iterdir())]


def _sealing(tmp_path, fail_closed: bool, keys_url: str = "http://127.0.0.1:9/v1/audit/keys") -> Pod:
    """A pod with an ingest: its sink never sends (nothing started), so the buffer keeps the line."""
    token = tmp_path / "token"
    token.write_text("the-ingest-token\n")
    buffer = tmp_path / "buffer"
    buffer.mkdir()
    out = io.StringIO()
    sink = audit.AuditSink("http://127.0.0.1:9/v1/audit/events", str(token), str(buffer), 1 << 20, fail_closed)
    return Pod(audit.AuditLog(sink, stdout=True, out=out, keys=AuditKeys(keys_url, str(token)),
                              fail_closed=fail_closed), out, buffer)


def _development(tmp_path) -> Pod:
    """A development install's pod: an ingest and clear text. Its keys are none: asking them would raise, so a key
    asked is a failure, not a quiet None. Its sink never sends (nothing started), so the buffer keeps the lines."""
    token, buffer = tmp_path / "token", tmp_path / "buffer"
    token.write_text("the-ingest-token\n")
    buffer.mkdir()
    out = io.StringIO()
    sink = audit.AuditSink("http://127.0.0.1:9/v1/audit/events", str(token), str(buffer), 1 << 20, True)
    return Pod(audit.AuditLog(sink, stdout=True, out=out, keys=None, fail_closed=True, text="clear"), out, buffer)


def _headless() -> Pod:
    out = io.StringIO()
    return Pod(audit.AuditLog(audit.AuditSink(None, None, None, 0, True), out=out), out, None)


def _logged(caplog) -> list[tuple[str, str]]:
    """What the audit trail's code told the pod's log."""
    return [(r.levelname, r.getMessage()) for r in caplog.records if r.name == "aisolate_airlock.audit"]


def _exchanges_counted() -> float:
    return audit.EXCHANGES.labels(airlock="hr", version="v1", outcome="answered")._value.get()


@pytest.fixture
def backend():
    stub = AuditBackend()
    yield stub
    stub.close()


def test_given_a_sealing_log_when_recorded_with_a_key_then_stdout_and_the_buffer_hold_the_sealed_line_alone(tmp_path):
    # Arrange
    pod = _sealing(tmp_path, fail_closed=True)

    # Act
    pod.log.record(_exchange(), AuditBackend.key())

    # Assert: one line, the same on stdout and in the buffer, and no text of it in clear
    [stdout] = pod.out.getvalue().splitlines()
    assert pod.out.getvalue() == stdout + "\n"
    assert pod.buffered() == [stdout]
    assert not any(text in stdout for text in TEXTS)
    line = json.loads(stdout)
    assert line["text"] == "sealed"
    opened = open_sealed(line, AuditBackend.private_key())
    assert json.loads(opened["question"]) == QUESTION
    assert json.loads(opened["answer"]) == ANSWER
    assert QUOTE in opened["grounding"]
    assert json.loads(opened["tools[0].args"])["entity"] == ARGUMENT


def test_given_a_sealing_log_when_recorded_without_a_key_then_nothing_is_written_and_the_drop_is_counted(
        tmp_path, caplog):
    # Arrange: admission could not have the key and the pod does not fail closed; the pod's log kept at every level
    caplog.set_level(logging.DEBUG)
    pod = _sealing(tmp_path, fail_closed=False)
    dropped, exchanges = audit.DROPPED._value.get(), _exchanges_counted()

    # Act
    pod.log.record(_exchange(), None)

    # Assert: never the clear line instead; the exchange still counts
    assert pod.out.getvalue() == ""
    assert pod.buffered() == []
    assert audit.DROPPED._value.get() == dropped + 1
    assert _exchanges_counted() == exchanges + 1
    assert _logged(caplog) == [("ERROR", "audit line for acme/hr dropped: no audit key for its asker")]


def _without(field: str):
    return lambda line: {name: value for name, value in line.items() if name != field}


def _not_json(line: dict) -> dict:
    """A tool argument no JSON can hold, which only the line's writer finds."""
    return {**line, "tools": [{**line["tools"][0], "args": {"entity": ARGUMENT, "at": object()}}]}


def _no_rsa_key() -> seal.SealingKey:
    """Made without sealing_key, as a NamedTuple can be: an EC key is no RSA key."""
    return seal.SealingKey(AuditBackend.KEY_ID, ec.generate_private_key(ec.SECP256R1()).public_key())


# A line that cannot be written: on which pod, what changes the line, the key it is recorded with, the failure's type.
SEALS_THAT_FAIL = {
    "a key that is no RSA key": (True, None, _no_rsa_key, "ValueError"),
    "a line without a space": (True, _without("space"), AuditBackend.key, "ValueError"),
    "an argument that is no JSON": (True, _not_json, AuditBackend.key, "TypeError"),
    "no ingest, a line that already says its text": (False, lambda line: {**line, "text": "clear"}, lambda: None,
                                                      "ValueError"),
    "no ingest, an argument that is no JSON": (False, _not_json, lambda: None, "TypeError"),
}


@pytest.mark.parametrize("case", SEALS_THAT_FAIL)
def test_given_a_seal_that_fails_when_recorded_then_nothing_is_written_and_the_drop_is_counted(case, tmp_path, caplog):
    # Arrange: the pod's log kept at every level
    caplog.set_level(logging.DEBUG)
    ingest, change, key, failure = SEALS_THAT_FAIL[case]
    pod = _sealing(tmp_path, fail_closed=True) if ingest else _headless()
    line = change(_exchange()) if change else _exchange()
    dropped, exchanges = audit.DROPPED._value.get(), _exchanges_counted()

    # Act: it must not raise, the exchange is over
    pod.log.record(line, key())

    # Assert: dropped and counted, never the clear line; the pod's log names the failure's type and nothing said
    assert pod.out.getvalue() == ""
    assert not ingest or pod.buffered() == []
    assert audit.DROPPED._value.get() == dropped + 1
    assert _exchanges_counted() == exchanges + 1
    space = line.get("space") or "null"  # as SLF4J writes a null
    assert _logged(caplog) == [("ERROR", f"audit line for {space}/hr dropped: it could not be written ({failure})")]
    assert all(r.exc_info is None and r.exc_text is None and r.stack_info is None for r in caplog.records)
    assert not any(text in caplog.text for text in TEXTS)


def test_given_no_ingest_when_recorded_then_the_clear_line_says_so():
    # Arrange: a headless pod has no backend, so no key
    pod = _headless()

    # Act
    pod.log.record(_exchange(), None)
    pod.log.record(_exchange(), AuditBackend.key())

    # Assert: text after the conversation that follows client, the text in place, and the key changed nothing
    first, second = pod.out.getvalue().splitlines()
    assert second == first
    line = json.loads(first)
    keys = list(line)
    assert keys[keys.index("client") + 1:keys.index("client") + 3] == ["conversation", "text"]
    assert line["text"] == "clear"
    assert line["question"] == QUESTION
    assert "sealed" not in line


def test_given_a_chat_endpoint_line_when_written_then_it_holds_neither_key():
    # Arrange: exchange.json's event, which names no format, as an exchange of the chat endpoint
    example = (conformance_dir() / "audit" / "exchange.json").read_text(encoding="utf-8").strip()
    fields = jsonw.loads(example)
    del fields["text"]
    chat = audit.CHAT
    pod = _headless()

    # Act
    pod.log.record(audit._line(datetime.fromisoformat(fields.pop("ts")), *fields.values(), format=chat.format,
                               caller_system_text=chat.caller_system_text))

    # Assert: the very bytes it had before OpenAI's format, not even a null in their place
    assert pod.out.getvalue() == example + "\n"
    line = json.loads(pod.out.getvalue())
    assert "format" not in line
    assert "caller_system_text" not in line


def test_given_an_openai_line_when_sealed_then_both_keys_are_readable_after_client(tmp_path):
    # Arrange: a request in OpenAI's format whose caller sent system text
    pod = _sealing(tmp_path, fail_closed=True)
    openai = audit.RequestFormat.openai(True)

    # Act
    pod.log.record(_exchange(format=openai.format, caller_system_text=openai.caller_system_text), AuditBackend.key())

    # Assert: readable beside who asked, and text still right after conversation
    line = json.loads(pod.out.getvalue())
    keys = list(line)
    assert keys[keys.index("user"):keys.index("user") + 6] == [
        "user", "client", "format", "caller_system_text", "conversation", "text"]
    assert (line["text"], line["format"], line["caller_system_text"]) == ("sealed", "openai", "ignored")
    # The parts open under the additional authenticated data the scheme has always named, which holds neither field
    opened = open_sealed(line, AuditBackend.private_key())
    assert json.loads(opened["question"]) == QUESTION
    assert json.loads(opened["answer"]) == ANSWER
    assert {"grounding", "tools[0].args"} <= set(opened)


def _ran(call: str, evidence: str, args: dict, rules: list[str], fingerprint: str | None) -> list[dict]:
    """A call that ran and returned evidence, as the exchange emits it: the fingerprint is the audit line's alone."""
    return [{"id": call, "tool": "read_records", "args": args, "type": "tool_call"},
            {"id": evidence, "call_id": call, "tool": "read_records", "entity": "hr.contracts", "row_count": 1,
             "columns": ["clause"], "rule_version": "v1.7b2280eab4b5", "rules": rules, "sql_hash": "3f9a1c0d2b7e",
             "data_source": "hr", "outside": False, "type": "evidence", "_obligations_hash": fingerprint,
             "_rows_hash": ROWS_HASH}]


def _refused_login(call: str) -> list[dict]:
    """A call whose data source refused the login: it returned no evidence."""
    return [{"id": call, "tool": "read_records", "args": {"entity": ARGUMENT}, "type": "tool_call"},
            {"call_id": call, "tool": "read_records", "error": "login_refused", "type": "tool_error",
             "_data_source": "hr"}]


def _exchange_calling(*calls: list[dict]) -> dict:
    """The line of an exchange that made these calls, built by its audit from their events as the pod builds it: a
    call's entry is the exchange audit's, never a dict of the test's own."""
    exchange = audit.ExchangeAudit(AIRLOCK, "eric@example.com", "acme-chat", None, QUESTION)
    for event in [event for call in calls for event in call]:
        exchange.accept(event)
    exchange.accept({"content": ANSWER, "type": "answer_chunk"})
    return exchange.to_line(datetime(2026, 10, 16, 20, 15, 30, 123000, tzinfo=UTC), 1840,
                            "4bf92f3577b34da6a3ce929d0e0e4736")


# What the tool server applied to a call: its rules, and their fingerprint.
APPLIED = {
    "a rule matched": (RULES, FINGERPRINT),
    # [] and "" say nothing was applied: written as they are, never dropped or made null
    "nothing matched": ([], ""),
    # A tool server of an older image sends no fingerprint: the line does not invent one
    "no fingerprint sent": (RULES, None),
}


@pytest.mark.parametrize("case", APPLIED)
def test_given_a_tool_call_with_rules_and_a_fingerprint_when_recorded_then_both_are_on_the_entry_in_wire_order(case):
    # Arrange
    rules, fingerprint = APPLIED[case]
    pod = _headless()

    # Act
    pod.log.record(_exchange_calling(_ran("call-1", "ev-1", {"entity": ARGUMENT}, rules, fingerprint)))

    # Assert: every key always there, null included, so a reader finds both on every entry
    [tool] = json.loads(pod.out.getvalue())["tools"]
    assert list(tool) == ["name", "args", "data_source", "rows", "rule_version", "rules", "obligations_hash",
                          "sql_hash", "rows_hash", "error"]
    assert tool["rules"] == rules
    assert tool["obligations_hash"] == fingerprint


def test_given_a_sealing_log_when_a_tool_call_is_recorded_then_rules_and_the_fingerprint_stay_readable(tmp_path):
    # Arrange
    pod = _sealing(tmp_path, fail_closed=True)

    # Act
    pod.log.record(_exchange_calling(_ran("call-1", "ev-1", {"entity": ARGUMENT}, RULES, FINGERPRINT)),
                   AuditBackend.key())

    # Assert: what was applied is read without an opening; the call's part is its arguments alone
    line = json.loads(pod.out.getvalue())
    assert line["text"] == "sealed"
    [tool] = line["tools"]
    assert "args" not in tool
    assert (tool["rules"], tool["obligations_hash"]) == (RULES, FINGERPRINT)
    assert ARGUMENT not in pod.out.getvalue()
    opened = open_sealed(line, AuditBackend.private_key())
    assert json.loads(opened["tools[0].args"]) == {"entity": ARGUMENT}


def test_given_a_failed_call_between_two_that_ran_when_recorded_then_its_rules_and_fingerprint_are_null_and_the_others_keep_theirs(
        tmp_path):
    # Arrange: the second call's data source refused the login, so nothing was applied to it
    pod = _sealing(tmp_path, fail_closed=True)
    line = _exchange_calling(_ran("call-1", "ev-1", {"entity": ARGUMENT}, RULES, FINGERPRINT),
                             _refused_login("call-2"),
                             _ran("call-3", "ev-2", {}, [], ""))

    # Act
    pod.log.record(line, AuditBackend.key())

    # Assert: each entry keeps its own, the failed one's present and null
    written = json.loads(pod.out.getvalue())
    assert [(tool["rules"], tool["obligations_hash"]) for tool in written["tools"]] == [
        (RULES, FINGERPRINT), (None, None), ([], "")]
    assert [part is None for part in written["sealed"]["parts"]["tools"]] == [False, True, False]


@pytest.mark.parametrize("fail_closed", [True, False], ids=["fail-closed", "fail-open"])
def test_given_a_sealing_log_when_the_key_cannot_be_had_then_unavailable_or_no_key_by_the_rule(
        fail_closed, tmp_path, backend, caplog):
    # Arrange: the pod's log kept at every level
    caplog.set_level(logging.DEBUG)
    backend.answer_keys(503, "")
    pod = _sealing(tmp_path, fail_closed, backend.keys_url)

    # Act
    try:
        key, refused = pod.log.sealing_key("acme", "hr", "v1", SUBJECT), None
    except AuditKeyUnavailable as unavailable:
        key, refused = None, unavailable

    # Assert: failing closed, the request is refused; otherwise it runs and its line is dropped
    assert key is None
    assert (refused is not None) is fail_closed
    then = "the request is refused" if fail_closed else "its line will be dropped"
    assert _logged(caplog) == [
        ("WARNING", f"no audit key for an asker of acme/hr/v1 (the backend answered 503): {then}")]
    assert SUBJECT not in caplog.text


def test_given_no_ingest_when_the_key_is_asked_then_none_and_the_backend_is_not_asked():
    # Arrange: asking the keys of a pod without an ingest is a mistake of the code, not a refusal
    pod = _headless()
    with pytest.raises(RuntimeError):
        AuditKeys(None, None).key_of("acme", "hr", "v1", SUBJECT)

    # Act
    key = pod.log.sealing_key("acme", "hr", "v1", SUBJECT)

    # Assert
    assert key is None


def test_given_an_ingest_and_clear_text_when_recorded_then_the_clear_line_goes_everywhere_and_no_key_is_asked(
        tmp_path):
    # Arrange: a development install's pod
    pod = _development(tmp_path)
    dropped = audit.DROPPED._value.get()

    # Act
    key = pod.log.sealing_key("acme", "hr", "v1", SUBJECT)
    pod.log.record(_exchange(), key)

    # Assert: the one clear line, the same on stdout and in the buffer the backend is sent from
    assert pod.log.seals is False
    assert key is None
    [stdout] = pod.out.getvalue().splitlines()
    assert pod.buffered() == [stdout]
    line = json.loads(stdout)
    assert line["text"] == "clear"
    assert "sealed" not in line
    assert line["question"] == QUESTION
    assert line["tools"][0]["args"]["entity"] == ARGUMENT
    assert audit.DROPPED._value.get() == dropped


# A pod's ingest, its text and whether it is given keys, where the keys do not go with the mode.
KEYS_THAT_DO_NOT_MATCH_THE_MODE = {
    "an ingest, sealed, no keys": (True, "sealed", False),
    "an ingest, clear, keys": (True, "clear", True),
    "no ingest, sealed, keys": (False, "sealed", True),
    "no ingest, clear, keys": (False, "clear", True),
}


@pytest.mark.parametrize("case", KEYS_THAT_DO_NOT_MATCH_THE_MODE)
def test_given_keys_that_do_not_match_the_mode_when_the_log_is_made_then_refused(case, tmp_path):
    # Arrange: keys go exactly with a pod that seals, an ingest and sealed text, so that a pod never asks for a key it
    # will not seal with, nor goes without one it must seal with
    ingest, text, with_keys = KEYS_THAT_DO_NOT_MATCH_THE_MODE[case]
    sink = audit.AuditSink("http://127.0.0.1:9/v1/audit/events" if ingest else None, None, str(tmp_path), 1 << 20,
                           True)
    keys = AuditKeys("http://127.0.0.1:9/v1/audit/keys", None) if with_keys else None

    # Act
    with pytest.raises(ValueError) as refused:
        audit.AuditLog(sink, keys=keys, text=text)

    # Assert
    assert str(refused.value) == "keys go exactly with a pod that seals: an ingest and sealed text"


@pytest.mark.parametrize("text", ["Clear", "CLEAR", " clear", "", None])
def test_given_a_text_that_is_no_mode_when_the_log_is_made_then_refused(text, tmp_path):
    # Arrange: the log takes a mode, not a setting, which audit.text_mode has already read. Java's enum cannot be
    # anything else; a string can, and an ingest without keys must never take a near miss for clear
    sink = audit.AuditSink("http://127.0.0.1:9/v1/audit/events", None, str(tmp_path), 1 << 20, True)

    # Act
    with pytest.raises(ValueError) as refused:
        audit.AuditLog(sink, keys=None, text=text)

    # Assert
    assert str(refused.value) == f"a pod's audit text is sealed or clear, not {text!r}"


def _strict_stdout() -> tuple[io.BytesIO, io.TextIOWrapper]:
    """Stdout as the pod has it, UTF-8 and strict, which cannot hold a lone surrogate."""
    stdout = io.BytesIO()
    return stdout, io.TextIOWrapper(stdout, encoding="utf-8", errors="strict", write_through=True)


def _refusal_asking(question: str) -> dict:
    return audit.refusal(datetime(2026, 10, 16, 20, 15, 30, 123000).astimezone(), None,
                         "s", "a", "v", "r", "u@x", "c", None, question, "role", 3)


def test_given_a_question_with_a_lone_surrogate_when_recorded_sealed_then_a_question_mark_on_stdout_and_in_the_buffer(
        tmp_path):
    # Arrange: a pod with an ingest, whose stdout and buffer both hold the sealed line
    stdout, out = _strict_stdout()
    token, buffer = tmp_path / "token", tmp_path / "buffer"
    token.write_text("the-ingest-token\n")
    buffer.mkdir()
    sink = audit.AuditSink("http://127.0.0.1:9/v1/audit/events", str(token), str(buffer), 1 << 20, True)
    log = audit.AuditLog(sink, stdout=True, out=out, keys=AuditKeys("http://127.0.0.1:9/v1/audit/keys", str(token)))

    # Act
    log.record(_refusal_asking("Is my \ud800 notice?"), AuditBackend.key())

    # Assert: as the Java pod encodes its text, String.getBytes(UTF_8): a ? in its place, sealed
    printed = stdout.getvalue()
    assert [f.read_bytes() for f in buffer.iterdir()] == [printed.strip()]
    opened = open_sealed(json.loads(printed), AuditBackend.private_key())
    assert json.loads(opened["question"]) == "Is my ? notice?"


def test_given_a_question_with_a_lone_surrogate_when_recorded_clear_then_a_question_mark_on_stdout():
    # Arrange: a pod without an ingest, whose stdout holds the clear line
    stdout, out = _strict_stdout()
    log = audit.AuditLog(audit.AuditSink(None, None, None, 0, True), stdout=True, out=out)

    # Act
    log.record(_refusal_asking("Is my \ud800 notice?"))

    # Assert: as the Java pod encodes its text, String.getBytes(UTF_8): a ? in its place
    assert b'"question":"Is my ? notice?"' in stdout.getvalue()


def _tool_call(outcome: str = "answered") -> dict:
    """A call relayed from the door that read one row, with one tool argument."""
    tool = audit.tool_entry("read_my_records", {"entity": ARGUMENT}, "hr", 1, "v1.7b2280eab4b5", ["own-record"],
                            FINGERPRINT, "3f9a1c0d2b7e", ROWS_HASH, None)
    return audit.tool_call_line(datetime(2026, 12, 4, 10, 12, 44, 318000, tzinfo=UTC),
                                "4736b1a101e8a3463825f937d0aa8cd1", "acme", "hr", "v1", "7b2280eab4b5",
                                "eric@example.com", "acme-agent", outcome, tool, 412)


def _door_refusal(tool: str | None, args: dict | None, reason: str) -> dict:
    return audit.door_refusal(datetime(2026, 12, 4, 10, 15, 31, 507000, tzinfo=UTC),
                              "2a39a441390f5387542bcdc7971dc1e0", "acme", "hr", "v1", "7b2280eab4b5",
                              "eric@example.com", "acme-agent", tool, args, reason, 2)


def _samples(*metrics) -> dict:
    """Every count of the metrics by its name and labels, not when each was created: the registry is the process's, so
    a test compares before and after."""
    return {(sample.name, tuple(sorted(sample.labels.items()))): sample.value
            for metric in metrics for family in metric.collect() for sample in family.samples
            if not sample.name.endswith("_created")}


def _door_calls_counted(tool: str = "read_my_records", outcome: str = "answered") -> float:
    return audit.DOOR_CALLS.labels(airlock="hr", version="v1", tool=tool, outcome=outcome)._value.get()


def test_given_a_tool_call_line_when_recorded_then_one_line_with_its_keys_in_wire_order():
    # Arrange: a call the door relayed; no conversation, no question, no answer
    pod = _headless()

    # Act
    pod.log.record(_tool_call())

    # Assert: the event after ts, text after client, and the entry an exchange's, rules and fingerprint included
    [written] = pod.out.getvalue().splitlines()
    line = json.loads(written)
    assert list(line) == ["ts", "event", "trace_id", "space", "airlock", "version", "revision", "user", "client",
                          "text", "outcome", "tools", "duration_ms"]
    assert (line["event"], line["text"], line["outcome"]) == ("tool_call", "clear", "answered")
    [tool] = line["tools"]
    assert list(tool) == ["name", "args", "data_source", "rows", "rule_version", "rules", "obligations_hash",
                          "sql_hash", "rows_hash", "error"]
    assert tool["args"] == {"entity": ARGUMENT}
    assert tool["rules"] == ["own-record"]
    assert tool["obligations_hash"] == FINGERPRINT


def test_given_a_tool_call_line_when_recorded_then_counted_once_as_a_door_call_and_as_nothing_else():
    # Arrange
    pod = _headless()
    others = (audit.EXCHANGES, audit.REFUSALS, audit.TOOL_CALLS, audit.DURATION)
    door_calls, before = _samples(audit.DOOR_CALLS), _samples(*others)

    # Act
    pod.log.record(_tool_call())

    # Assert: by the version's tool and the outcome; it is no exchange, so no exchange meter moves
    counted = ("aisolate_door_calls_total",
               (("airlock", "hr"), ("outcome", "answered"), ("tool", "read_my_records"), ("version", "v1")))
    assert _samples(audit.DOOR_CALLS) == door_calls | {counted: door_calls.get(counted, 0) + 1}
    assert _samples(*others) == before


def test_given_a_sealing_log_when_a_tool_call_line_lacks_its_key_then_nothing_is_written_and_the_drop_is_counted(
        tmp_path):
    # Arrange: admission could not have the key and the pod does not fail closed
    pod = _sealing(tmp_path, fail_closed=False)
    dropped, door_calls = audit.DROPPED._value.get(), _door_calls_counted()

    # Act
    pod.log.record(_tool_call(), None)

    # Assert: never the clear line instead; the call still counts
    assert pod.out.getvalue() == ""
    assert pod.buffered() == []
    assert audit.DROPPED._value.get() == dropped + 1
    assert _door_calls_counted() == door_calls + 1


def test_given_a_sealing_log_when_a_tool_call_line_is_recorded_with_a_key_then_its_arguments_are_sealed_alone(
        tmp_path):
    # Arrange
    pod = _sealing(tmp_path, fail_closed=True)

    # Act
    pod.log.record(_tool_call(), AuditBackend.key())

    # Assert: the same line on stdout and in the buffer; the arguments its one part, which opens
    [stdout] = pod.out.getvalue().splitlines()
    assert pod.buffered() == [stdout]
    assert ARGUMENT not in stdout
    line = json.loads(stdout)
    assert line["text"] == "sealed"
    assert "args" not in line["tools"][0]
    opened = open_sealed(line, AuditBackend.private_key())
    assert list(opened) == ["tools[0].args"]
    assert json.loads(opened["tools[0].args"]) == {"entity": ARGUMENT}


def test_given_an_ingest_and_clear_text_when_the_doors_lines_are_recorded_then_both_clear_everywhere_and_no_key_is_asked(
        tmp_path):
    # Arrange: a development install's pod, whose door relayed one call and refused another
    pod = _development(tmp_path)
    dropped = audit.DROPPED._value.get()

    # Act
    key = pod.log.sealing_key("acme", "hr", "v1", SUBJECT)
    pod.log.record(_tool_call(), key)
    pod.log.record(_door_refusal("read_records", {"entity": ARGUMENT}, "limit"), key)

    # Assert: the door's lines take the one writer's decision, so each is clear where an exchange's is, the same on
    # stdout and in the buffer the backend is sent from, none dropped
    assert key is None
    written = pod.out.getvalue().splitlines()
    assert pod.buffered() == written
    lines = [json.loads(line) for line in written]
    assert [line["event"] for line in lines] == ["tool_call", "refusal"]
    for line in lines:
        assert line["text"] == "clear"
        assert "sealed" not in line
        assert line["tools"][0]["args"] == {"entity": ARGUMENT}
    assert audit.DROPPED._value.get() == dropped


def test_given_a_failed_call_when_its_entry_is_built_then_its_name_data_source_and_error_alone():
    # Act
    tool = audit.failed_tool_entry("read_my_records", "hr", "login_refused")

    # Assert: a failed call records no arguments, as an exchange's entry does
    assert tool == {"name": "read_my_records", "args": None, "data_source": "hr", "rows": None, "rule_version": None,
                    "rules": None, "obligations_hash": None, "sql_hash": None, "rows_hash": None,
                    "error": "login_refused"}


@pytest.mark.parametrize("outcome", ["dont_know", "refused"])
def test_given_an_outcome_a_call_cannot_have_when_its_line_is_built_then_refused(outcome):
    # Act / Assert: the schema has no such line
    with pytest.raises(ValueError) as refused:
        _tool_call(outcome)
    assert str(refused.value) == "a tool call is answered or an error"


def test_given_a_door_refusal_when_recorded_then_counted_as_a_refusal_by_its_reason():
    # Arrange: a call past the person's limit, refused at the door
    pod = _headless()
    refusals = audit.REFUSALS.labels(airlock="hr", version="v1", reason="limit")._value.get()
    refused = audit.EXCHANGES.labels(airlock="hr", version="v1", outcome="refused")._value.get()
    door_calls = _samples(audit.DOOR_CALLS)

    # Act
    pod.log.record(_door_refusal("read_records", {"entity": ARGUMENT}, "limit"))

    # Assert: as any refusal, and as no door call: nothing was relayed
    assert audit.REFUSALS.labels(airlock="hr", version="v1", reason="limit")._value.get() == refusals + 1
    assert audit.EXCHANGES.labels(airlock="hr", version="v1", outcome="refused")._value.get() == refused + 1
    assert _samples(audit.DOOR_CALLS) == door_calls
    line = json.loads(pod.out.getvalue())
    assert (line["conversation"], line["question"], line["answer"]) == (None, None, None)
    assert line["tools"] == [{"name": "read_records", "args": {"entity": ARGUMENT}, "data_source": None, "rows": None,
                              "rule_version": None, "rules": None, "obligations_hash": None, "sql_hash": None,
                              "rows_hash": None, "error": None}]


def test_given_a_door_refusal_of_a_request_that_is_no_call_when_recorded_then_no_tool_entry_and_an_audit_line():
    # Arrange: an agent refused at its handshake, which names no tool
    pod = _headless()
    schema = json.loads((conformance_dir() / "audit" / "audit-event.schema.json").read_text(encoding="utf-8"))

    # Act
    pod.log.record(_door_refusal(None, None, "client"))

    # Assert
    line = json.loads(pod.out.getvalue())
    assert (line["event"], line["outcome"], line["reason"], line["question"]) == ("refusal", "refused", "client", None)
    assert line["tools"] == []
    jsonschema.validate(line, schema)


# The airlock workforce-cost of the space planning, as its pod stated v1.
BORROWER = audit.borrower("planning", "workforce-cost", "v1")


def _lent_call() -> dict:
    """A call lent to another airlock and relayed by the lending entry, which read one row."""
    tool = audit.tool_entry("read_headcount", {"entity": ARGUMENT}, "hr", 1, "v2.25d47e24e424", ["department-totals"],
                            FINGERPRINT, "410046b31209", ROWS_HASH, None)
    return audit.tool_call_line(datetime(2026, 12, 5, 9, 21, 7, 642000, tzinfo=UTC),
                                "7d4deef3dc15c5233aabbc34c02b1d31", "acme", "hr-contracts", "v2", "25d47e24e424",
                                "eric@example.com", "workforce-chat", "answered", tool, 388, borrower=BORROWER)


def _lending_refusal(borrower: dict | None = BORROWER, tool: str | None = "read_headcount",
                     reason: str | None = "role") -> dict:
    """The same lent call by a person the lending airlock does not admit, its arguments sent: from that borrower, of
    that tool, for that reason."""
    return audit.lending_refusal(datetime(2026, 12, 5, 9, 24, 51, 118000, tzinfo=UTC),
                                 "7893fc148c67a1c51ee4abc71fbafe56", "acme", "hr-contracts", "v2", "25d47e24e424",
                                 "jasmine@example.com", "workforce-chat", borrower, tool, {"entity": ARGUMENT}, reason,
                                 3)


def test_given_a_lent_call_when_recorded_then_counted_by_borrower_and_not_at_the_door():
    # Arrange
    pod = _headless()
    others = (audit.DOOR_CALLS, audit.LENDING_REFUSALS, audit.EXCHANGES, audit.REFUSALS, audit.TOOL_CALLS,
              audit.DURATION)
    lent, before = _samples(audit.LENDING_CALLS), _samples(*others)

    # Act
    pod.log.record(_lent_call())

    # Assert: once, by the borrowing airlock and the lent tool, each label from a closed set; no door call and no
    # exchange of the lending airlock
    counted = ("aisolate_lending_calls_total", (("airlock", "hr-contracts"), ("borrower", "workforce-cost"),
                                                ("outcome", "answered"), ("tool", "read_headcount"), ("version", "v2")))
    assert _samples(audit.LENDING_CALLS) == lent | {counted: lent.get(counted, 0) + 1}
    assert _samples(*others) == before


def test_given_a_refused_lent_call_when_recorded_then_counted_as_a_refusal_and_by_borrower():
    # Arrange: a person the lending airlock does not admit, through a borrowing airlock
    pod = _headless()
    meters, others = ((audit.EXCHANGES, audit.REFUSALS, audit.LENDING_REFUSALS),
                      (audit.LENDING_CALLS, audit.DOOR_CALLS, audit.TOOL_CALLS, audit.DURATION))
    counted, before = _samples(*meters), _samples(*others)

    # Act
    pod.log.record(_lending_refusal())

    # Assert: as every refusal, and once more by the borrowing airlock; the tool a refused call named is the caller's
    # text, so it labels nothing
    moved = [("aisolate_exchanges_total", (("airlock", "hr-contracts"), ("outcome", "refused"), ("version", "v2"))),
             ("aisolate_refusals_total", (("airlock", "hr-contracts"), ("reason", "role"), ("version", "v2"))),
             ("aisolate_lending_refusals_total", (("airlock", "hr-contracts"), ("borrower", "workforce-cost"),
                                                  ("reason", "role"), ("version", "v2")))]
    assert _samples(*meters) == counted | {meter: counted.get(meter, 0) + 1 for meter in moved}
    assert _samples(*others) == before


# What a lent call's refusal is built from that the schema has no line for: its borrower, its tool, its reason, and
# what the refusal's message ends with.
LENT_REFUSALS_THE_SCHEMA_HAS_NO_LINE_FOR = {
    # It would pass for the door's refusal
    "no borrower": (None, "read_headcount", "role", "borrower"),
    "no tool": (BORROWER, None, "role", "tool"),
    # The entry admits no clients: the reason is the person's, the tool's or the limit's
    "the reason client": (BORROWER, "read_headcount", "client", "'client'"),
    "no reason": (BORROWER, "read_headcount", None, "None"),
    # An exchange's failure, and a reason of no set at all: neither may become a label
    "an exchange's reason": (BORROWER, "read_headcount", "internal", "'internal'"),
    "a reason in another case": (BORROWER, "read_headcount", "Role", "'Role'"),
}


@pytest.mark.parametrize("case", LENT_REFUSALS_THE_SCHEMA_HAS_NO_LINE_FOR)
def test_given_a_lent_calls_refusal_the_schema_has_no_line_for_when_built_then_refused_naming_why(case):
    # Arrange
    borrower, tool, reason, named = LENT_REFUSALS_THE_SCHEMA_HAS_NO_LINE_FOR[case]

    # Act
    with pytest.raises(ValueError) as refused:
        _lending_refusal(borrower, tool, reason)

    # Assert: nothing to write, so no line the schema refuses and no label of an open set
    assert str(refused.value).endswith(named)


@pytest.mark.parametrize("reason", ["role", "tester", "tool", "limit"])
def test_given_a_reason_a_lent_call_is_refused_for_when_built_then_the_refusal_has_it(reason):
    # Act
    line = _lending_refusal(reason=reason)

    # Assert
    assert line["reason"] == reason
    assert line["borrower"] == {"space": "planning", "airlock": "workforce-cost", "version": "v1"}
    assert [tool["name"] for tool in line["tools"]] == ["read_headcount"]


# Each a borrower's three names, one of them none, and which.
BORROWERS_WITHOUT_A_NAME = {
    "no space": ((None, "workforce-cost", "v1"), "space"),
    "no airlock": (("planning", None, "v1"), "airlock"),
    "no version": (("planning", "workforce-cost", None), "version"),
    # Java's record holds a String: a name of another type is none either
    "a version that is a number": (("planning", "workforce-cost", 1), "version"),
}


@pytest.mark.parametrize("case", BORROWERS_WITHOUT_A_NAME)
def test_given_a_borrower_without_one_of_its_names_when_made_then_refused_naming_which(case):
    # Arrange
    names, missing = BORROWERS_WITHOUT_A_NAME[case]

    # Act
    with pytest.raises(ValueError) as refused:
        audit.borrower(*names)

    # Assert: never a null on a stored line, nor a label of the lending counters that is no name
    assert str(refused.value) == f"a borrower's {missing} is no text"


# What a builder may be handed as a borrower that audit.borrower never makes: two other values of the name reach the
# lending entry, the mark's string and the lending's entry.
NOT_BORROWERS = {
    "the mark's string": lambda: "workforce-cost",
    "the lending's entry": lambda: Borrower("planning", "workforce-cost", ("read_headcount",)),
    "an empty object": dict,
    "a null airlock": lambda: {"space": "planning", "airlock": None, "version": "v1"},
    "its keys in another order": lambda: {"airlock": "workforce-cost", "space": "planning", "version": "v1"},
    "a key of its own": lambda: {**BORROWER, "tools": ["read_headcount"]},
    "an airlock that is an object": lambda: {"space": "planning", "airlock": {"id": "workforce-cost"}, "version": "v1"},
}

# Each builder of a line that names a borrower, given one.
LENDING_LINES = {
    "a lent call": lambda given: audit.tool_call_line(
        datetime(2026, 12, 5, 9, 21, 7, 642000, tzinfo=UTC), "7d4deef3dc15c5233aabbc34c02b1d31", "acme",
        "hr-contracts", "v2", "25d47e24e424", "eric@example.com", "workforce-chat", "answered",
        audit.tool_entry("read_headcount", {"entity": ARGUMENT}, "hr", 1, "v2.25d47e24e424", ["department-totals"],
                         FINGERPRINT, "410046b31209", ROWS_HASH, None), 388, borrower=given),
    "a lent call's refusal": lambda given: _lending_refusal(given),
}


@pytest.mark.parametrize("line", LENDING_LINES)
@pytest.mark.parametrize("given", NOT_BORROWERS)
def test_given_a_borrower_audit_borrower_never_makes_when_a_line_is_built_then_refused_and_nothing_recorded(given,
                                                                                                         line):
    # Arrange: Java's record cannot be made of these; a dict can, so the builder checks again what it writes
    pod = _headless()
    meters = (audit.LENDING_CALLS, audit.LENDING_REFUSALS, audit.DOOR_CALLS, audit.EXCHANGES, audit.REFUSALS)
    before, dropped = _samples(*meters), audit.DROPPED._value.get()

    # Act
    with pytest.raises(ValueError):
        pod.log.record(LENDING_LINES[line](NOT_BORROWERS[given]()))

    # Assert: refused while built, so no line the schema refuses, no record that raises after it is written, and no
    # count by a borrower that is none
    assert pod.out.getvalue() == ""
    assert _samples(*meters) == before
    assert audit.DROPPED._value.get() == dropped


def _as_the_door_builds_it(example: str) -> dict:
    """The example's event as the door builds it, to be recorded: its call by the door's line, its refusal by the door's
    refusal builder."""
    fields = jsonw.loads(example)
    ts = datetime.fromisoformat(fields["ts"])
    [call] = fields["tools"]
    if fields["event"] == "tool_call":
        tool = (audit.tool_entry(**call) if call["error"] is None
                else audit.failed_tool_entry(call["name"], call["data_source"], call["error"]))
        return audit.tool_call_line(ts, fields["trace_id"], fields["space"], fields["airlock"], fields["version"],
                                    fields["revision"], fields["user"], fields["client"], fields["outcome"], tool,
                                    fields["duration_ms"])
    return audit.door_refusal(ts, fields["trace_id"], fields["space"], fields["airlock"], fields["version"],
                              fields["revision"], fields["user"], fields["client"], call["name"], call["args"],
                              fields["reason"], fields["duration_ms"])


@pytest.mark.parametrize("example", ["tool-call.json", "tool-call-error.json", "refusal-door.json"])
def test_given_a_doors_line_without_a_borrower_when_written_then_its_bytes_are_as_before_the_field(example):
    # Arrange: the example's event as the door builds it, which names no borrower
    expected = (conformance_dir() / "audit" / example).read_text(encoding="utf-8").strip()
    line = _as_the_door_builds_it(expected)
    pod = _headless()

    # Act
    pod.log.record(line)

    # Assert: the very bytes it had before the field, not even a null in its place
    assert pod.out.getvalue() == expected + "\n"
    assert "borrower" not in json.loads(pod.out.getvalue())


def _lent_calls_counted() -> float:
    return audit.LENDING_CALLS.labels(airlock="hr-contracts", version="v2", borrower="workforce-cost",
                                      tool="read_headcount", outcome="answered")._value.get()


def test_given_a_sealing_pod_without_the_key_when_a_lent_call_is_recorded_then_nothing_is_written_and_the_drop_is_counted(
        tmp_path):
    # Arrange: the person's key could not be had and the pod does not fail closed
    pod = _sealing(tmp_path, fail_closed=False)
    dropped, lent = audit.DROPPED._value.get(), _lent_calls_counted()

    # Act
    pod.log.record(_lent_call(), None)

    # Assert: never the clear line instead, its readable borrower included; the call still counts
    assert pod.out.getvalue() == ""
    assert pod.buffered() == []
    assert audit.DROPPED._value.get() == dropped + 1
    assert _lent_calls_counted() == lent + 1


# ── the borrowing side: an exchange's borrowed calls and what it reports unavailable (the twins of AuditLogTest's and
# ExchangeAuditTest's) ──

BORROWED = "hr-contracts/read_headcount"
# The version v2 of the airlock hr-contracts of the space hr-acme, which lends.
LENDER = audit.lender("hr-acme", "hr-contracts", "v2", "airlock")
# The airlock workforce-cost of the space planning, which borrows.
BORROWING = SimpleNamespace(space="planning", id="workforce-cost", version="v1", revision="58ea46666797",
                            model="ollama")


def _borrowing(*events: dict) -> dict:
    """The line of an exchange of workforce-cost with these events, built by its audit as the pod builds it."""
    exchange = audit.ExchangeAudit(BORROWING, "eric@example.com", "workforce-chat", None,
                                   "How many people does Engineering have?")
    for event in events:
        exchange.accept(event)
    exchange.accept({"content": "Engineering has 42 people.", "type": "answer_chunk"})
    return exchange.to_line(datetime(2026, 12, 6, 10, 42, 17, 381000, tzinfo=UTC), 7412,
                            "d8d28384dc929754bbc0261b191068f0")


def _borrowed_call(call: str = "call-2", lender: dict | None = LENDER) -> dict:
    """The call of a borrowed tool, as the exchange emits it: its lender the audit line's alone."""
    return {"id": call, "tool": BORROWED, "args": {"department": "Engineering"}, "type": "tool_call",
            "_lender": lender}


def _evidence(call: str, tool: str, rows: int) -> dict:
    return {"id": "ev-" + call.removeprefix("call-"), "call_id": call, "tool": tool, "entity": "hr.headcount",
            "row_count": rows, "columns": [], "rule_version": "v2.25d47e24e424", "rules": ["department-totals"],
            "sql_hash": "b6b78ec101a3", "data_source": "hr", "outside": False, "type": "evidence",
            "_obligations_hash": FINGERPRINT, "_rows_hash": ROWS_HASH}


def _failed(call: str, error: str) -> dict:
    """A call that failed: its error names no lender, so the entry can only keep its call's."""
    return {"call_id": call, "tool": BORROWED, "error": error, "type": "tool_error", "_data_source": None}


def _not_offered(tool: str, error: str) -> dict:
    """A borrowed tool the exchange did not offer, told before the model is asked: no call, so no call id."""
    return {"call_id": None, "tool": tool, "error": error, "type": "tool_error"}


def _own_call() -> list[dict]:
    return [{"id": "call-1", "tool": "read_cost_rates", "args": {}, "type": "tool_call"},
            _evidence("call-1", "read_cost_rates", 1)]


# What came of a borrowed call: the event that followed it, and the entry's error and rows.
WHAT_CAME_OF_A_BORROWED_CALL = {
    "its evidence": (lambda: _evidence("call-2", BORROWED, 4), None, 4),
    # A call that failed was made all the same, to the lender its call named
    "a failure": (lambda: _failed("call-2", "failed"), "failed", None),
    "the lender's limit": (lambda: _failed("call-2", "limit"), "limit", None),
}


@pytest.mark.parametrize("case", WHAT_CAME_OF_A_BORROWED_CALL)
def test_given_a_borrowed_call_when_its_line_is_built_then_its_entry_names_its_lender_whatever_came_of_it(case):
    # Arrange
    came_of_it, error, rows = WHAT_CAME_OF_A_BORROWED_CALL[case]

    # Act
    line = _borrowing(_borrowed_call(), came_of_it())

    # Assert: right after its name, so the entry's keys are the schema's
    [tool] = line["tools"]
    assert list(tool)[:3] == ["name", "lender", "args"]
    assert (tool["name"], tool["lender"], tool["error"], tool["rows"]) == (BORROWED, LENDER, error, rows)
    assert "unavailable" not in line


def test_given_unavailable_tools_when_the_line_is_built_then_each_is_unavailable_in_its_order_and_none_is_a_call():
    # Arrange: told before the model was asked, which then called an own tool alone
    events = [_not_offered("budget/read_budget", "not_lent"), _not_offered(BORROWED, "lender_unreachable"),
              *_own_call()]

    # Act
    line = _borrowing(*events)

    # Assert: right after the calls
    assert line["unavailable"] == [{"name": "budget/read_budget", "error": "not_lent"},
                                   {"name": BORROWED, "error": "lender_unreachable"}]
    assert [tool["name"] for tool in line["tools"]] == ["read_cost_rates"]
    keys = list(line)
    assert keys[keys.index("tools"):keys.index("tools") + 3] == ["tools", "unavailable", "evidence"]


def test_given_an_own_call_when_the_line_is_built_then_it_names_no_lender_and_nothing_unavailable():
    # Act
    line = _borrowing(*_own_call())

    # Assert: so its line keeps the bytes it had before either field
    [tool] = line["tools"]
    assert "lender" not in tool
    assert "unavailable" not in line


# The outcome a borrowed call counts by: answered, or its error word.
BORROWED_CALL_OUTCOMES = {
    "answered": (None, "answered"),
    # A call that failed was made all the same: it counts by its lender, its error word its outcome
    "no longer lent": ("not_lent", "not_lent"),
    "its lender unreachable": ("lender_unreachable", "lender_unreachable"),
    "past the lender's limit": ("limit", "limit"),
    "failed": ("failed", "failed"),
}


@pytest.mark.parametrize("case", BORROWED_CALL_OUTCOMES)
def test_given_an_exchange_with_a_borrowed_call_when_recorded_then_it_counts_by_its_lender(case):
    # Arrange
    error, outcome = BORROWED_CALL_OUTCOMES[case]
    line = _borrowing(_borrowed_call(), _evidence("call-2", BORROWED, 4) if error is None else _failed("call-2", error))
    pod = _headless()
    borrowed, calls, unavailable = (_samples(audit.BORROWING_CALLS), _samples(audit.TOOL_CALLS),
                                    _samples(audit.BORROWING_UNAVAILABLE))

    # Act
    pod.log.record(line)

    # Assert: once by the lending airlock and the tool's documents' name, each label of a closed set, and once more as
    # any call is
    counted = ("aisolate_borrowing_calls_total", (("airlock", "workforce-cost"), ("lender", "hr-contracts"),
                                                  ("outcome", outcome), ("tool", BORROWED), ("version", "v1")))
    assert _samples(audit.BORROWING_CALLS) == borrowed | {counted: borrowed.get(counted, 0) + 1}
    as_a_call = ("aisolate_tool_calls_total", (("airlock", "workforce-cost"), ("tool", BORROWED), ("version", "v1")))
    assert _samples(audit.TOOL_CALLS) == calls | {as_a_call: calls.get(as_a_call, 0) + 1}
    assert _samples(audit.BORROWING_UNAVAILABLE) == unavailable


@pytest.mark.parametrize("reason", ["not_lent", "lender_unreachable", "failed"])
def test_given_an_unavailable_tool_when_recorded_then_it_counts_by_its_reason(reason):
    # Arrange: a borrowed tool the exchange did not offer, and no call
    line = _borrowing(_not_offered("budget/read_budget", reason))
    pod = _headless()
    unavailable, others = _samples(audit.BORROWING_UNAVAILABLE), _samples(audit.TOOL_CALLS, audit.BORROWING_CALLS)

    # Act
    pod.log.record(line)

    # Assert: by the airlock its name says lends it, never as a call: it was none
    counted = ("aisolate_borrowing_unavailable_total", (("airlock", "workforce-cost"), ("lender", "budget"),
                                                        ("reason", reason), ("tool", "budget/read_budget"),
                                                        ("version", "v1")))
    assert _samples(audit.BORROWING_UNAVAILABLE) == unavailable | {counted: unavailable.get(counted, 0) + 1}
    assert _samples(audit.TOOL_CALLS, audit.BORROWING_CALLS) == others


def test_given_an_own_call_when_recorded_then_no_borrowing_counter_moves():
    # Arrange
    pod = _headless()
    calls, borrowing = _samples(audit.TOOL_CALLS), _samples(audit.BORROWING_CALLS, audit.BORROWING_UNAVAILABLE)

    # Act
    pod.log.record(_borrowing(*_own_call()))

    # Assert
    as_a_call = ("aisolate_tool_calls_total", (("airlock", "workforce-cost"), ("tool", "read_cost_rates"),
                                               ("version", "v1")))
    assert _samples(audit.TOOL_CALLS) == calls | {as_a_call: calls.get(as_a_call, 0) + 1}
    assert _samples(audit.BORROWING_CALLS, audit.BORROWING_UNAVAILABLE) == borrowing


@pytest.mark.parametrize("nothing", [None, []], ids=["None", "an empty list"])
def test_given_nothing_unavailable_when_recorded_then_the_line_has_no_unavailable(nothing):
    # Arrange
    line = audit._line(datetime(2026, 12, 6, 10, 42, 17, 381000, tzinfo=UTC), "exchange", None, "planning",
                       "workforce-cost", "v1", "58ea46666797", "eric@example.com", "workforce-chat", None, QUESTION,
                       ANSWER, "answered", None, [], [], [], None, None, None, 7412, unavailable=nothing)
    pod = _headless()

    # Act
    pod.log.record(line)

    # Assert: not even [] or null, so an exchange that borrowed everything keeps an exchange's bytes
    assert "unavailable" not in line
    assert "unavailable" not in json.loads(pod.out.getvalue())


# A tool reported unavailable that the schema has no place for: its name and why, and what the refusal's message ends
# with.
UNAVAILABLE_TOOLS_THE_SCHEMA_HAS_NO_PLACE_FOR = {
    "an own tool": ("read_budget", "not_lent", "'read_budget'"),
    "a name with a second slash": ("budget/read/budget", "not_lent", "'budget/read/budget'"),
    "no name": (None, "not_lent", "None"),
    # A call's words: a tool reported unavailable was never called
    "the limit": ("budget/read_budget", "limit", "'limit'"),
    "a data source's word": ("budget/read_budget", "unreachable", "'unreachable'"),
    "no reason": ("budget/read_budget", None, "None"),
}


@pytest.mark.parametrize("case", UNAVAILABLE_TOOLS_THE_SCHEMA_HAS_NO_PLACE_FOR)
def test_given_an_unavailable_tool_the_schema_has_no_place_for_when_made_then_refused_naming_why(case):
    # Arrange
    name, error, named = UNAVAILABLE_TOOLS_THE_SCHEMA_HAS_NO_PLACE_FOR[case]

    # Act
    with pytest.raises(ValueError) as refused:
        audit.unavailable(name, error)

    # Assert: no line the schema refuses, and no label of an open set
    assert str(refused.value).endswith(named)


@pytest.mark.parametrize("case", UNAVAILABLE_TOOLS_THE_SCHEMA_HAS_NO_PLACE_FOR)
def test_given_a_tool_error_without_a_call_the_schema_has_no_place_for_when_audited_then_refused(case):
    # Arrange: what Java's Unavailable refuses when the exchange's audit makes it, its audit refuses here
    name, error, named = UNAVAILABLE_TOOLS_THE_SCHEMA_HAS_NO_PLACE_FOR[case]
    exchange = audit.ExchangeAudit(BORROWING, "eric@example.com", "workforce-chat", None, QUESTION)

    # Act
    with pytest.raises(ValueError) as refused:
        exchange.accept(_not_offered(name, error))

    # Assert
    assert str(refused.value).endswith(named)


@pytest.mark.parametrize(("names", "why"), [
    ((None, "a", "v1", "airlock"), "a lender's space is no text"),
    (("s", None, "v1", "airlock"), "a lender's airlock is no text"),
    (("s", "a", None, "airlock"), "a lender's version is no text"),
    (("s", "a", "v1", None), "a lender's kind is no text"),
    # Java's record holds a String: a name of another type is none either
    (("s", "a", 2, "airlock"), "a lender's version is no text"),
    # The controller's two words, exactly, in their case
    (("s", "a", "v1", "gateway"), "a lender's kind is airlock or connector"),
    (("s", "a", "v1", "Connector"), "a lender's kind is airlock or connector"),
])
def test_given_a_lender_without_one_of_its_four_or_another_kind_when_made_then_refused_saying_why(names, why):
    # Act / Assert: never a null on a stored line, nor a label of the borrowing counters that is no name, and never a
    # kind the schema does not hold; each refused by its own check, which the message names
    with pytest.raises(ValueError, match=f"^{re.escape(why)}$"):
        audit.lender(*names)


# The one message every lender of another form is refused with
NOT_A_LENDERS_FORM = "a lender is its space, airlock, version and kind, in that order"

# What a call's event may carry as its lender that audit.lender never makes, and the check that refuses it.
NOT_LENDERS = {
    "the airlock's id alone": (lambda: "hr-contracts", NOT_A_LENDERS_FORM),
    "an empty object": (dict, NOT_A_LENDERS_FORM),
    "a null airlock": (lambda: {**LENDER, "airlock": None}, "a lender's airlock is no text"),
    "its keys in another order": (lambda: {"airlock": "hr-contracts", "space": "hr-acme", "version": "v2",
                                           "kind": "airlock"}, NOT_A_LENDERS_FORM),
    # The form before the kind: a line must say the controller's word on what lent each call
    "its three names without its kind": (lambda: {"space": "hr-acme", "airlock": "hr-contracts", "version": "v2"},
                                         NOT_A_LENDERS_FORM),
    "a kind the controller never writes": (lambda: {**LENDER, "kind": "gateway"},
                                           "a lender's kind is airlock or connector"),
    # borrowed.json's entry holds the secret and the address: neither goes on a line
    "the lending's secret beside it": (lambda: {**LENDER, "secret": "the-lending-secret"}, NOT_A_LENDERS_FORM),
}


@pytest.mark.parametrize("given", NOT_LENDERS)
def test_given_a_lender_audit_lender_never_makes_when_a_call_is_audited_then_refused(given):
    # Arrange: Java's record cannot be made of these; a dict can, so the audit checks again what it writes
    exchange = audit.ExchangeAudit(BORROWING, "eric@example.com", "workforce-chat", None, QUESTION)
    lender, why = NOT_LENDERS[given]

    # Act / Assert: refused by its own check, which the message names
    with pytest.raises(ValueError, match=f"^{re.escape(why)}$"):
        exchange.accept(_borrowed_call(lender=lender()))


def _entry(lender) -> dict:
    """A borrowed call's entry that failed, with this lender."""
    return {"name": BORROWED, "lender": lender, "args": None, "data_source": None, "rows": None, "rule_version": None,
            "rules": None, "obligations_hash": None, "sql_hash": None, "rows_hash": None, "error": "failed"}


# The one message every tool unavailable of another form is refused with
NOT_AN_UNAVAILABLES_FORM = "a tool unavailable is its name and why, in that order"

# What a line may be handed that neither audit.unavailable nor audit.lender makes: its calls and what it reports
# unavailable, and the check that refuses it.
NOT_BUILT_BY_THE_AUDIT = {
    "a tool unavailable with a call id": (lambda: (
        [], [{"name": "budget/read_budget", "error": "not_lent", "call_id": "call-3"}]), NOT_AN_UNAVAILABLES_FORM),
    "a tool unavailable, its keys in another order": (
        lambda: ([], [{"error": "not_lent", "name": "budget/read_budget"}]), NOT_AN_UNAVAILABLES_FORM),
    "a tool unavailable for the limit": (
        lambda: ([], [{"name": "budget/read_budget", "error": "limit"}]),
        "a borrowed tool is unavailable for not_lent, lender_unreachable or failed, not 'limit'"),
    "a call whose lender has the lending's secret": (
        lambda: ([_entry({**LENDER, "secret": "the-lending-secret"})], None), NOT_A_LENDERS_FORM),
    "a call whose lender is null": (lambda: ([_entry(None)], None), NOT_A_LENDERS_FORM),
    "a call whose lender has no kind": (lambda: (
        [_entry({"space": "hr-acme", "airlock": "hr-contracts", "version": "v2"})], None), NOT_A_LENDERS_FORM),
}


@pytest.mark.parametrize("given", NOT_BUILT_BY_THE_AUDIT)
def test_given_what_the_audit_never_makes_when_a_line_is_built_then_refused(given):
    # Arrange: Java's records cannot be made of these; a dict can, so the line's builder checks again what it writes
    made, why = NOT_BUILT_BY_THE_AUDIT[given]
    tools, unavailable = made()

    # Act / Assert: refused by its own check, which the message names
    with pytest.raises(ValueError, match=f"^{re.escape(why)}$"):
        audit._line(datetime(2026, 12, 6, 10, 42, 17, 381000, tzinfo=UTC), "exchange", None, "planning",
                    "workforce-cost", "v1", "58ea46666797", "eric@example.com", "workforce-chat", None, QUESTION,
                    ANSWER, "answered", None, tools, [], [], None, None, None, 7412, unavailable=unavailable)
