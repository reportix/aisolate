import base64
import io
import json
from datetime import datetime
from types import SimpleNamespace

import jsonschema
import pytest

from aisolate_airlock import audit, jsonw, seal
from aisolate_airlock.audit_keys import AuditKeys
from conftest import conformance_dir, read_case

AUDIT = conformance_dir() / "audit"
SCHEMA = json.loads((AUDIT / "audit-event.schema.json").read_text(encoding="utf-8"))
# One line of each kind and shape: a pod without an ingest writes them, as each shows.
EXAMPLES = ["exchange.json", "refusal.json", "refusal-tester.json", "refusal-door.json", "error.json",
            "tool-error.json", "tool-call.json", "tool-call-error.json", "tool-call-lent.json", "refusal-lent.json",
            "openai.json"]
OUTCOMES = read_case("audit", "outcome.json")["cases"]
ROWS = read_case("audit", "rows-hash.json")["cases"]
STRIPS = read_case("audit", "grounding-strip.json")["cases"]
VECTORS = read_case("audit", "sealing.json")["key"]
AIRLOCK = SimpleNamespace(space="acme", id="hr", version="v1", revision="7b2280eab4b5", model="ollama")
# Where the schema says what a tool entry requires.
TOOL = ("properties", "tools", "items")


def _event(example: str) -> dict:
    """The example's line without ``text``, which AuditLog adds, built as its writer builds it: a ``tool_call`` line by
    :func:`audit.tool_call_line`, its failed call by :func:`audit.failed_tool_entry`, its borrower by
    :func:`audit.borrower` when it names one; a refusal that names a borrower, the lending entry's, by
    :func:`audit.lending_refusal`, and any other refusal without a question, the door's, by :func:`audit.door_refusal`;
    any other of the line's fields, those of a request's format by their keywords, which a line has only when they are
    set."""
    fields = jsonw.loads((AUDIT / example).read_text(encoding="utf-8").strip())
    del fields["text"]
    ts = datetime.fromisoformat(fields.pop("ts"))
    if fields["event"] == "tool_call":
        return _tool_call(ts, fields)
    if fields["event"] == "refusal" and "borrower" in fields:
        return _lending_refusal(ts, fields)
    if fields["event"] == "refusal" and fields["question"] is None:
        return _door_refusal(ts, fields)
    request_format = {name: fields.pop(name) for name in ("format", "caller_system_text") if name in fields}
    return audit._line(ts, *fields.values(), **request_format)


def _tool_call(ts: datetime, line: dict) -> dict:
    [call] = line["tools"]
    tool = (audit.tool_entry(**call) if call["error"] is None
            else audit.failed_tool_entry(call["name"], call["data_source"], call["error"]))
    borrower = audit.borrower(**line["borrower"]) if "borrower" in line else None
    return audit.tool_call_line(ts, line["trace_id"], line["space"], line["airlock"], line["version"],
                                line["revision"], line["user"], line["client"], line["outcome"], tool,
                                line["duration_ms"], borrower=borrower)


def _door_refusal(ts: datetime, line: dict) -> dict:
    """The call it refused, when there was one, by its name and arguments alone."""
    name, args = (line["tools"][0]["name"], line["tools"][0]["args"]) if line["tools"] else (None, None)
    return audit.door_refusal(ts, line["trace_id"], line["space"], line["airlock"], line["version"],
                              line["revision"], line["user"], line["client"], name, args, line["reason"],
                              line["duration_ms"])


def _lending_refusal(ts: datetime, line: dict) -> dict:
    """The lent call it refused, which it always has, by its name and arguments alone."""
    [call] = line["tools"]
    return audit.lending_refusal(ts, line["trace_id"], line["space"], line["airlock"], line["version"],
                                 line["revision"], line["user"], line["client"], audit.borrower(**line["borrower"]),
                                 call["name"], call["args"], line["reason"], line["duration_ms"])


def _headless() -> tuple[audit.AuditLog, io.StringIO]:
    """A pod without an ingest, which writes clear lines."""
    out = io.StringIO()
    return audit.AuditLog(audit.AuditSink(None, None, None, 0, True), stdout=True, out=out), out


def _sealing(directory) -> tuple[audit.AuditLog, io.StringIO]:
    """A pod with an ingest: its sink never sends and its keys are never asked, the key is given."""
    token = directory / "token"
    token.write_text("the-ingest-token")
    out = io.StringIO()
    sink = audit.AuditSink("http://127.0.0.1:9/v1/audit/events", str(token), str(directory), 1 << 20, True)
    keys = AuditKeys("http://127.0.0.1:9/v1/audit/keys", str(token))
    return audit.AuditLog(sink, stdout=True, out=out, keys=keys, fail_closed=True), out


def _at(node: dict, path: tuple[str, ...]) -> dict:
    for name in path:
        node = node.get(name, {})
    return node


def _without(names, *left: str) -> list[str]:
    return [name for name in names if name not in left]


def _held(line: dict) -> set[str]:
    """The keys the line holds: those the schema requires of its kind and text, and each key no part of the schema ever
    requires (borrower, format and caller_system_text) where the line has it, since a line has those only when they
    are set."""
    ever_required = set(SCHEMA["required"]).union(*(rule["then"].get("required", []) for rule in SCHEMA["allOf"]))
    return _required(line) | {name for name in SCHEMA["properties"] if name in line and name not in ever_required}


def _required(line: dict, at: tuple[str, ...] = ()) -> set[str]:
    """The keys the schema requires of the line (``at`` empty) or of each of its tool entries (:data:`TOOL`): its own,
    and those of every rule whose ``if`` the line meets (conformance/README.md, audit/)."""
    required = set(_at(SCHEMA, at).get("required", []))
    for rule in SCHEMA["allOf"]:
        if _meets(line, rule["if"]):
            required |= set(_at(rule["then"], at).get("required", []))
    return required


def _meets(line: dict, condition: dict) -> bool:
    """As JSON Schema reads an ``if`` the schema writes: every name it requires is there, and each property it pins by
    ``const`` or ``enum`` is, where the line has it."""
    if any(name not in line for name in condition.get("required", [])):
        return False
    for name, pinned in condition.get("properties", {}).items():
        if name not in line:
            continue
        if "const" in pinned:
            if line[name] != pinned["const"]:
                return False
        elif "enum" in pinned:
            if line[name] not in pinned["enum"]:
                return False
        else:
            raise AssertionError("this runner reads an if's const and enum alone")
    return True


def _in_order(order, names: set[str]) -> list[str]:
    """Those of the names in the order of the schema's."""
    return [name for name in order if name in names]


def _is_subsequence(names: list[str], of: list[str]) -> bool:
    following = iter(of)
    return all(name in following for name in names)


@pytest.mark.parametrize("example", EXAMPLES, ids=EXAMPLES)
def test_given_example_line_when_written_by_the_airlock_then_same_bytes_and_valid(example):
    # Arrange: what the line says of its text is AuditLog's, not the line's; a pod without an ingest writes it
    text = (AUDIT / example).read_text(encoding="utf-8").strip()
    log, out = _headless()

    # Act
    log.record(_event(example))

    # Assert: a clear line's keys are those the schema requires of its kind and text, and those it may leave off that it
    # has, in the order of its properties, and so are a tool entry's
    assert out.getvalue() == text + "\n"
    line = json.loads(out.getvalue())
    jsonschema.validate(line, SCHEMA)
    assert line["text"] == "clear"
    assert list(line) == _in_order(SCHEMA["properties"], _held(line))
    tool = _at(SCHEMA, TOOL)
    assert all(list(entry) == _in_order(tool["properties"], _required(line, TOOL)) for entry in line["tools"])


@pytest.mark.parametrize("example", EXAMPLES, ids=EXAMPLES)
def test_given_example_line_when_written_sealed_then_the_schemas_sealed_keys_in_order_and_valid(example, tmp_path):
    # Arrange: the same line on a pod with an ingest, sealed with the key of the vectors
    log, out = _sealing(tmp_path)
    key = seal.sealing_key(VECTORS["key_id"], base64.b64decode(VECTORS["public_key"]))

    # Act
    log.record(_event(example), key)

    # Assert: a sealed line's keys are those the schema requires of its kind and text, and those it may leave off that it
    # has, in the order of its properties, and so are a tool entry's, never with its args
    line = json.loads(out.getvalue())
    jsonschema.validate(line, SCHEMA)
    assert line["text"] == "sealed"
    assert list(line) == _in_order(SCHEMA["properties"], _held(line))
    # and the example's readable fields as they are, no more: borrower, format and caller_system_text where it has them
    clear = json.loads((AUDIT / example).read_text(encoding="utf-8"))
    assert {name: line[name] for name in _without(line, "text", "tools", "sealed")} == {
        name: clear[name] for name in _without(clear, "text", "question", "answer", "grounding", "tools")}
    tool = _at(SCHEMA, TOOL)
    assert all(list(entry) == _in_order(tool["properties"], _required(line, TOOL)) for entry in line["tools"])
    assert not any("args" in entry for entry in line["tools"])
    sealed = SCHEMA["properties"]["sealed"]
    assert list(line["sealed"]) == list(sealed["properties"])
    assert _is_subsequence(list(line["sealed"]["parts"]), list(sealed["properties"]["parts"]["properties"]))


def test_given_the_openai_example_without_its_format_when_validated_then_its_caller_system_text_is_refused():
    # Arrange: caller_system_text says what a request in OpenAI's format held, so no line has it without the format
    line = json.loads((AUDIT / "openai.json").read_text(encoding="utf-8"))
    del line["format"]

    # Act
    with pytest.raises(jsonschema.ValidationError) as refused:
        jsonschema.validate(line, SCHEMA)

    # Assert
    assert (refused.value.validator, refused.value.validator_value) == ("dependentRequired",
                                                                         {"caller_system_text": ["format"]})


def _lent_borrower() -> dict:
    return json.loads((AUDIT / "tool-call-lent.json").read_text(encoding="utf-8"))["borrower"]


# Each an example the schema takes as it is, and what changes it.
BORROWERS_THE_SCHEMA_FORBIDS = {
    "an exchange naming a borrower": ("exchange.json", lambda line: line.update(borrower=_lent_borrower())),
    "a lent call refused for its client": ("refusal-lent.json", lambda line: line.update(reason="client")),
    "a lent call's refusal without the call": ("refusal-lent.json", lambda line: line.update(tools=[])),
    "a lent call's refusal in OpenAI's format": ("refusal-lent.json", lambda line: line.update(format="openai")),
    "a borrower written as null": ("tool-call-lent.json", lambda line: line.update(borrower=None)),
    "a borrower with the lending's tools": ("tool-call-lent.json",
                                            lambda line: line["borrower"].update(tools=["read_headcount"])),
    "a borrower without its version": ("tool-call-lent.json", lambda line: line["borrower"].pop("version")),
    "a borrower whose version is no label": ("tool-call-lent.json",
                                             lambda line: line["borrower"].update(version="V1")),
}


@pytest.mark.parametrize("case", BORROWERS_THE_SCHEMA_FORBIDS)
def test_given_a_line_whose_borrower_the_schema_forbids_when_validated_then_refused(case):
    # Arrange: the example is valid as it is, so only the change can be what is refused
    example, change = BORROWERS_THE_SCHEMA_FORBIDS[case]
    line = json.loads((AUDIT / example).read_text(encoding="utf-8"))
    jsonschema.validate(line, SCHEMA)
    change(line)

    # Act / Assert
    with pytest.raises(jsonschema.ValidationError):
        jsonschema.validate(line, SCHEMA)


def _events_of(tools: list[dict]) -> list[dict]:
    """The events an exchange emits for an example's calls: each call, then its evidence or, for a failed one, its
    error; what the line alone keeps of a call travels under a key the browser never gets."""
    events = []
    for n, tool in enumerate(tools, 1):
        call = f"call-{n}"
        events.append({"id": call, "tool": tool["name"], "args": tool["args"] or {"entity": "hr.compensation"},
                       "type": "tool_call"})
        if tool["error"] is None:
            events.append({"id": f"ev-{n}", "call_id": call, "tool": tool["name"], "entity": "hr.compensation",
                           "row_count": tool["rows"], "columns": [], "rule_version": tool["rule_version"],
                           "rules": tool["rules"], "sql_hash": tool["sql_hash"], "data_source": tool["data_source"],
                           "type": "evidence", "_obligations_hash": tool["obligations_hash"],
                           "_rows_hash": tool["rows_hash"]})
        else:
            events.append({"call_id": call, "tool": tool["name"], "error": tool["error"], "type": "tool_error",
                           "_data_source": tool["data_source"]})
    return events


@pytest.mark.parametrize("example", ["exchange.json", "tool-error.json"])
def test_given_example_calls_when_their_events_are_audited_then_the_examples_tool_entries_byte_for_byte(example):
    # Arrange: the entries are the exchange audit's own, built from the events as the pod builds them, where the
    # examples' lines above are written with the example's own entries
    expected = jsonw.loads((AUDIT / example).read_text(encoding="utf-8"))["tools"]
    exchange = audit.ExchangeAudit(AIRLOCK, "eric@example.com", "acme-chat", None, "What is my gross salary?")

    # Act
    for event in _events_of(expected):
        exchange.accept(event)
    tools = exchange.to_line(datetime.now().astimezone(), 5, None)["tools"]

    # Assert: byte for byte, so the keys in the schema's order, rules and obligations_hash among them; a failed call's
    # arguments are not recorded
    assert jsonw.dumps(tools) == jsonw.dumps(expected)


@pytest.mark.parametrize("case", OUTCOMES, ids=[c["id"] for c in OUTCOMES])
def test_given_exchange_ending_so_when_its_line_is_built_then_outcome_reason_and_answer_as_java(case):
    # Arrange
    exchange = audit.ExchangeAudit(AIRLOCK, "eric@example.com", "acme-chat", None, "What is my gross salary?")
    if case["answer"] is not None:
        exchange.accept({"content": case["answer"], "type": "answer_chunk"})
    if case["failure"] is not None:
        exchange.failed_with(case["failure"])
    log, out = _headless()

    # Act
    line = exchange.to_line(datetime.now().astimezone(), 5, "4bf92f3577b34da6a3ce929d0e0e4736")

    # Assert: and the line a pod without an ingest writes of it is an audit line
    expect = case["expect"]
    assert (line["outcome"], line["reason"], line["answer"]) == (
        expect["outcome"], expect["reason"], expect["answer_on_the_line"])
    log.record(line)
    jsonschema.validate(json.loads(out.getvalue()), SCHEMA)


@pytest.mark.parametrize("case", ROWS, ids=[c["id"] for c in ROWS])
def test_given_tool_rows_when_hashed_then_canonical_text_and_hash_as_java(case):
    # Arrange
    rows = case["rows"]

    # Act
    canonical, hashed = audit.canonical_rows(rows), audit.rows_hash(rows)

    # Assert
    assert (canonical, hashed) == (case["canonical"], case["rows_hash"])


@pytest.mark.parametrize("case", STRIPS, ids=[c["id"] for c in STRIPS])
def test_given_chat_grounding_when_recorded_then_line_keeps_it_without_cell_values(case):
    # Arrange
    line = audit._line(datetime.now().astimezone(), "exchange", None, "acme", "hr", "v1", "r", None, None, None,
                       "q", "a", "answered", None, [], [], [], None, case["grounding"], None, 1)
    log, out = _headless()

    # Act
    log.record(line)

    # Assert
    assert json.loads(out.getvalue())["grounding"] == case["expect"]


@pytest.mark.parametrize(("ms", "printed"), [(434, "2026-10-16T20:58:38.434Z"), (100, "2026-10-16T20:58:38.100Z"),
                                             (0, "2026-10-16T20:58:38Z")])
def test_given_instant_when_printed_then_as_java_instant(ms, printed):
    # Arrange
    at = datetime.fromisoformat("2026-10-16T20:58:38+00:00").replace(microsecond=ms * 1000 + 999)

    # Act
    text = audit.instant(at)

    # Assert
    assert text == printed
