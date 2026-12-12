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
            "openai.json", "exchange-borrowed.json", "exchange-connector.json", "exchange-connector-passages.json"]
# A connector's lines, which the Java airlock alone writes: the Python pod serves no connector, so this runner holds them
# to the schema and its key order, and writes none.
CONNECTOR_EXAMPLES = ["tool-call-connector.json", "tool-call-connector-error.json", "refusal-connector.json"]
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
    any other of the line's fields, those of a request's format and what an exchange reports unavailable by their
    keywords, which a line has only when they are set."""
    fields = jsonw.loads((AUDIT / example).read_text(encoding="utf-8").strip())
    del fields["text"]
    ts = datetime.fromisoformat(fields.pop("ts"))
    if fields["event"] == "tool_call":
        return _tool_call(ts, fields)
    if fields["event"] == "refusal" and "borrower" in fields:
        return _lending_refusal(ts, fields)
    if fields["event"] == "refusal" and fields["question"] is None:
        return _door_refusal(ts, fields)
    when_set = {name: fields.pop(name) for name in ("format", "caller_system_text", "unavailable") if name in fields}
    return audit._line(ts, *fields.values(), **when_set)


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


def _held(line: dict, at: tuple[str, ...] = (), node: dict | None = None) -> set[str]:
    """The keys the line (``at`` empty, ``node`` the line) or one of its tool entries (:data:`TOOL`, ``node`` the
    entry) holds: those the schema requires of it, and each key no part of the schema ever requires of a line of its
    event (a line's borrower, format, caller_system_text and unavailable, an entry's lender, and an exchange's entry's
    passages) where it has it, since it has those only when they are set. A rule whose ``if`` pins another event
    requires nothing of this line: a connector's call's entry requires passages on its tool_call line alone."""
    node = line if node is None else node
    ever_required = set(_at(SCHEMA, at).get("required", [])).union(
        *(_at(rule["then"], at).get("required", []) for rule in SCHEMA["allOf"] if _of_its_event(line, rule["if"])))
    return _required(line, at) | {name for name in _at(SCHEMA, at)["properties"]
                                  if name in node and name not in ever_required}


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
    return all(_takes(pinned, line[name]) for name, pinned in condition.get("properties", {}).items() if name in line)


def _of_its_event(line: dict, condition: dict) -> bool:
    """Whether an ``if`` may hold of a line of this one's event: it pins no event, or this one."""
    event = condition.get("properties", {}).get("event")
    return event is None or _takes(event, line["event"])


def _takes(pinned: dict, value) -> bool:
    """Whether the value is one a property's ``const`` or ``enum`` pins it to."""
    if "const" in pinned:
        return value == pinned["const"]
    if "enum" in pinned:
        return value in pinned["enum"]
    raise AssertionError("this runner reads an if's const and enum alone")


def _in_order(order, names: set[str]) -> list[str]:
    """Those of the names in the order of the schema's."""
    return [name for name in order if name in names]


def _is_subsequence(names: list[str], of: list[str]) -> bool:
    following = iter(of)
    return all(name in following for name in names)


def _lenders_keys_in_order(entry: dict) -> bool:
    """A borrowed call's lender holds every key the schema gives it, in the schema's order: a schema does not see order,
    and both runtimes must write the same bytes. An own tool's entry has no lender to check."""
    lender = _at(SCHEMA, TOOL)["properties"]["lender"]
    return "lender" not in entry or list(entry["lender"]) == list(lender["properties"])


@pytest.mark.parametrize("example", EXAMPLES, ids=EXAMPLES)
def test_given_example_line_when_written_by_the_airlock_then_same_bytes_and_valid(example):
    # Arrange: what the line says of its text is AuditLog's, not the line's; a pod without an ingest writes it
    text = (AUDIT / example).read_text(encoding="utf-8").strip()
    log, out = _headless()

    # Act
    log.record(_event(example))

    # Assert: a clear line's keys are those the schema requires of its kind and text, and those it may leave off that it
    # has, in the order of its properties, and so are a tool entry's and its lender's; the line is the example's bytes,
    # so the example's order is checked with it
    assert out.getvalue() == text + "\n"
    line = json.loads(out.getvalue())
    jsonschema.validate(line, SCHEMA)
    assert line["text"] == "clear"
    assert list(line) == _in_order(SCHEMA["properties"], _held(line))
    tool = _at(SCHEMA, TOOL)
    assert all(list(entry) == _in_order(tool["properties"], _held(line, TOOL, entry)) for entry in line["tools"])
    assert all(_lenders_keys_in_order(entry) for entry in line["tools"])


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
    # and the example's readable fields as they are, no more: borrower, format, caller_system_text and unavailable where
    # it has them
    clear = json.loads((AUDIT / example).read_text(encoding="utf-8"))
    assert {name: line[name] for name in _without(line, "text", "tools", "sealed")} == {
        name: clear[name] for name in _without(clear, "text", "question", "answer", "grounding", "tools")}
    # and each call's entry as the example has it but for its args, a borrowed call's lender among them: sealing takes
    # the args alone
    assert line["tools"] == [{name: value for name, value in call.items() if name != "args"} for call in clear["tools"]]
    tool = _at(SCHEMA, TOOL)
    assert all(list(entry) == _in_order(tool["properties"], _held(line, TOOL, entry)) for entry in line["tools"])
    assert not any("args" in entry for entry in line["tools"])
    # the calls were compared above as dicts, which are blind to order, so a lender's is here
    assert all(_lenders_keys_in_order(entry) for entry in line["tools"])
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

    # Assert: the dependency of caller_system_text, among the schema's dependencies (tool_server's on borrower too)
    assert (refused.value.validator, refused.value.message) == ("dependentRequired",
                                                                 "'format' is a dependency of 'caller_system_text'")


def _lent_borrower() -> dict:
    return json.loads((AUDIT / "tool-call-lent.json").read_text(encoding="utf-8"))["borrower"]


def _borrowing() -> dict:
    return json.loads((AUDIT / "exchange-borrowed.json").read_text(encoding="utf-8"))


def _lender_of(line: dict) -> dict:
    """The borrowed call's lender, its second call's."""
    return line["tools"][1]["lender"]


def _connector_call() -> dict:
    return json.loads((AUDIT / "tool-call-connector.json").read_text(encoding="utf-8"))["tools"][0]


def _lent_with_a_connectors_word(line: dict) -> None:
    """A door's failed call made a lent one, its word a connector's."""
    line.update(borrower=_lent_borrower())
    line["tools"][0].update(error="server_error")


# Each an example the schema takes as it is, and what changes it.
LENDING_FIELDS_THE_SCHEMA_FORBIDS = {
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
    # An exchange alone offers the model borrowed tools, so no other line names a lender or what was unavailable
    "a refusal with what was unavailable": ("refusal.json",
                                            lambda line: line.update(unavailable=_borrowing()["unavailable"])),
    "a tool_call line with what was unavailable": ("tool-call.json",
                                                   lambda line: line.update(unavailable=_borrowing()["unavailable"])),
    "a tool_call line whose call has a lender": ("tool-call.json",
                                                 lambda line: line["tools"][0].update(lender=_lender_of(_borrowing()))),
    "a refusal at the door whose call has a lender": (
        "refusal-door.json", lambda line: line["tools"][0].update(lender=_lender_of(_borrowing()))),
    "a lender written as null": ("exchange-borrowed.json", lambda line: line["tools"][1].update(lender=None)),
    "a lender with the lending's secret": ("exchange-borrowed.json",
                                           lambda line: _lender_of(line).update(secret="the-lending-secret")),
    "a lender without its version": ("exchange-borrowed.json", lambda line: _lender_of(line).pop("version")),
    "a lender whose version is no label": ("exchange-borrowed.json",
                                           lambda line: _lender_of(line).update(version="V2")),
    # The kind is the controller's word on what lent the call, airlock or connector, and the line always says it
    "a lender without its kind": ("exchange-borrowed.json", lambda line: _lender_of(line).pop("kind")),
    "a lender of a kind that lends nothing": ("exchange-borrowed.json",
                                              lambda line: _lender_of(line).update(kind="gateway")),
    # No rule of AIsolate's applied to an outside server's answer, so a connector's call holds none
    "a call lent by a connector with a rule version": (
        "exchange-connector.json", lambda line: line["tools"][0].update(rule_version="v1.58ea46666797")),
    "a call lent by a connector with the rules that matched": ("exchange-connector.json",
                                                               lambda line: line["tools"][0].update(rules=[])),
    "a call lent by a connector with a statement's hash": ("exchange-connector.json",
                                                           lambda line: line["tools"][0].update(sql_hash="")),
    "a call lent by a connector with an obligations hash": (
        "exchange-connector.json", lambda line: line["tools"][0].update(obligations_hash="")),
    # A tool reported unavailable is none of the exchange's calls: its words are the lists'
    "a tool unavailable for the limit": ("exchange-borrowed.json",
                                         lambda line: line["unavailable"][0].update(error="limit")),
    "a tool unavailable with a call id": ("exchange-borrowed.json",
                                          lambda line: line["unavailable"][0].update(call_id="call-3")),
    "an own tool unavailable": ("exchange-borrowed.json",
                                lambda line: line["unavailable"][0].update(name="read_budget")),
    "a tool unavailable whose name has a second slash": (
        "exchange-borrowed.json", lambda line: line["unavailable"][0].update(name="budget/read/budget")),
    "nothing unavailable written as []": ("exchange-borrowed.json", lambda line: line.update(unavailable=[])),
    "nothing unavailable written as null": ("exchange-borrowed.json", lambda line: line.update(unavailable=None)),
    # A connector's lines name the tool server, which lets its entry refuse a machine client and keeps refusing one at an
    # airlock's
    "a client refusal at the lending entry without a tool server": ("refusal-connector.json",
                                                                    lambda line: line.pop("tool_server")),
    "a connector's refusal for a tester": ("refusal-connector.json", lambda line: line.update(reason="tester")),
    "a tool server on an exchange's line": ("exchange.json", lambda line: line.update(tool_server="archive")),
    "a tool server without a borrower": ("tool-call-connector.json", lambda line: line.pop("borrower")),
    "a tool server that is no id": ("tool-call-connector.json", lambda line: line.update(tool_server="Archive")),
    "a connector's entry keys on a lent call's line": (
        "tool-call-lent.json", lambda line: line["tools"][0].update(
            passages=None, truncated=False, description_hash=_connector_call()["description_hash"])),
    "a connector's word on a lent call's line": ("tool-call-error.json", _lent_with_a_connectors_word),
    "failed on a connector's line": ("tool-call-connector-error.json",
                                     lambda line: line["tools"][0].update(error="failed")),
    "a connector's call with a rule version": ("tool-call-connector.json",
                                               lambda line: line["tools"][0].update(rule_version="v1.d40aae5b6ef2")),
    "a connector's answered call with both rows and passages": ("tool-call-connector.json",
                                                                lambda line: line["tools"][0].update(passages=3)),
    "a connector's call never sent, with its arguments": (
        "tool-call-connector-error.json", lambda line: line["tools"][0].update(error="exchange_refused")),
    # The asking airlock's line is its exchange line as always: a call it made, its own or borrowed, fails with an
    # airlock's or a borrowing's words, never a connector's
    "an exchange's own call with a connector's word": ("exchange.json",
                                                       lambda line: line["tools"][0].update(error="server_error")),
    "an exchange's borrowed call with a connector's word": (
        "exchange-borrowed.json", lambda line: line["tools"][1].update(error="server_error")),
    # A call a connector lent that answered passages counts them in passages, which no other entry of an exchange's line
    # holds, not even as null: so its rows are null, its hash is the connector's of them, and it failed in nothing
    "passages on a call an airlock lent": ("exchange-connector-passages.json",
                                           lambda line: line["tools"][0]["lender"].update(kind="airlock")),
    "a call lent by a connector with both rows and passages": ("exchange-connector-passages.json",
                                                               lambda line: line["tools"][0].update(rows=2)),
    "a call lent by a connector with passages and no hash of them": (
        "exchange-connector-passages.json", lambda line: line["tools"][0].update(rows_hash=None)),
    "a call lent by a connector with passages written as null": (
        "exchange-connector-passages.json", lambda line: line["tools"][0].update(passages=None)),
    "a call lent by a connector with passages and an error": (
        "exchange-connector-passages.json", lambda line: line["tools"][0].update(error="failed")),
    "a call lent by a connector that answered rows, with passages written as null": (
        "exchange-connector.json", lambda line: line["tools"][0].update(passages=None)),
    "an exchange's own call with passages": ("exchange.json",
                                             lambda line: line["tools"][0].update(rows=None, passages=1)),
}


@pytest.mark.parametrize("case", LENDING_FIELDS_THE_SCHEMA_FORBIDS)
def test_given_a_line_whose_lending_fields_the_schema_forbids_when_validated_then_refused(case):
    # Arrange: the example is valid as it is, so only the change can be what is refused
    example, change = LENDING_FIELDS_THE_SCHEMA_FORBIDS[case]
    line = json.loads((AUDIT / example).read_text(encoding="utf-8"))
    jsonschema.validate(line, SCHEMA)
    change(line)

    # Act / Assert
    with pytest.raises(jsonschema.ValidationError):
        jsonschema.validate(line, SCHEMA)


# Each from an example the schema takes as it is, and what changes it.
LENDING_FIELDS_THE_SCHEMA_TAKES = {
    # An airlock's call that failed holds no rule either, so the schema's rule is on the connector's kind, never on the
    # rule fields being null
    "an airlock's borrowed call with every rule field null": (
        "exchange-connector.json", lambda line: line["tools"][0]["lender"].update(kind="airlock")),
    # As the asking pod writes it: the passages' number beside null rows, and their hash
    "a call lent by a connector that answered passages": ("exchange-connector-passages.json", lambda line: None),
}


@pytest.mark.parametrize("case", LENDING_FIELDS_THE_SCHEMA_TAKES)
def test_given_a_line_whose_lending_fields_the_schema_takes_when_validated_then_valid(case):
    # Arrange
    example, change = LENDING_FIELDS_THE_SCHEMA_TAKES[case]
    line = json.loads((AUDIT / example).read_text(encoding="utf-8"))
    change(line)

    # Act
    refusals = list(jsonschema.Draft202012Validator(SCHEMA).iter_errors(line))

    # Assert
    assert refusals == []


@pytest.mark.parametrize("example", CONNECTOR_EXAMPLES, ids=CONNECTOR_EXAMPLES)
def test_given_a_connector_example_line_when_validated_then_the_schema_takes_it_and_its_keys_are_in_order(example):
    # Arrange: the line as the Java airlock writes it, clear
    line = json.loads((AUDIT / example).read_text(encoding="utf-8"))

    # Act
    refusals = list(jsonschema.Draft202012Validator(SCHEMA).iter_errors(line))

    # Assert: its keys are those the schema requires of its kind and text, and those it may leave off that it has,
    # tool_server among them, in the order of its properties, and so are a tool entry's, a connector's call's passages,
    # truncated and description_hash among them
    assert refusals == []
    assert line["text"] == "clear" and "tool_server" in line
    assert list(line) == _in_order(SCHEMA["properties"], _held(line))
    tool = _at(SCHEMA, TOOL)
    assert all(list(entry) == _in_order(tool["properties"], _held(line, TOOL, entry)) for entry in line["tools"])
    assert all(_lenders_keys_in_order(entry) for entry in line["tools"])


def _events_of(line: dict) -> list[dict]:
    """The events an exchange emits for an example's line: a tool error without a call for each tool it reports
    unavailable, told before the model is asked; then each call, then its evidence or, for a failed one, its error.
    What the line alone keeps of a call, a borrowed one's lender among it and whether its result was a tool's passages,
    travels under a key the browser never gets; the evidence of passages counts them in its row_count."""
    events = [{"call_id": None, "tool": tool["name"], "error": tool["error"], "type": "tool_error"}
              for tool in line.get("unavailable", [])]
    for n, tool in enumerate(line["tools"], 1):
        call = f"call-{n}"
        events.append({"id": call, "tool": tool["name"], "args": tool["args"] or {"entity": "hr.compensation"},
                       "type": "tool_call", **({"_lender": tool["lender"]} if "lender" in tool else {})})
        if tool["error"] is None:
            passages = "passages" in tool
            events.append({"id": f"ev-{n}", "call_id": call, "tool": tool["name"], "entity": "hr.compensation",
                           "row_count": tool["passages"] if passages else tool["rows"], "columns": [],
                           "rule_version": tool["rule_version"], "rules": tool["rules"], "sql_hash": tool["sql_hash"],
                           "data_source": tool["data_source"],
                           # A connector's rows and passages are outside, by its lender's kind
                           "outside": tool.get("lender", {}).get("kind") == "connector",
                           "type": "evidence", "_obligations_hash": tool["obligations_hash"],
                           "_rows_hash": tool["rows_hash"], **({"_tool_passages": True} if passages else {})})
        else:
            events.append({"call_id": call, "tool": tool["name"], "error": tool["error"], "type": "tool_error",
                           "_data_source": tool["data_source"]})
    return events


@pytest.mark.parametrize("example", ["exchange.json", "tool-error.json", "exchange-borrowed.json",
                                     "exchange-connector.json", "exchange-connector-passages.json"])
def test_given_example_calls_when_their_events_are_audited_then_the_examples_tool_entries_and_unavailable_byte_for_byte(
        example):
    # Arrange: the entries are the exchange audit's own, built from the events as the pod builds them, where the
    # examples' lines above are written with the example's own entries
    expected = jsonw.loads((AUDIT / example).read_text(encoding="utf-8"))
    exchange = audit.ExchangeAudit(AIRLOCK, "eric@example.com", "acme-chat", None, "What is my gross salary?")

    # Act
    for event in _events_of(expected):
        exchange.accept(event)
    line = exchange.to_line(datetime.now().astimezone(), 5, None)

    # Assert: byte for byte, so the keys in the schema's order, rules and obligations_hash among them, a borrowed call's
    # lender right after its name and a connector's passages right after its rows; a failed call's arguments are not
    # recorded; unavailable only where the example has it
    assert jsonw.dumps(line["tools"]) == jsonw.dumps(expected["tools"])
    assert ("unavailable" in line) == ("unavailable" in expected)
    assert jsonw.dumps(line.get("unavailable")) == jsonw.dumps(expected.get("unavailable"))


@pytest.mark.parametrize("example", ["exchange.json", "exchange-borrowed.json", "exchange-connector.json"])
def test_given_evidence_whose_tool_passages_is_false_when_audited_then_its_entry_counts_rows_as_without_the_key(
        example):
    # Arrange: the example's calls, which answered rows, each evidence carrying _tool_passages False. Java's
    # toolPassages is always present, false for rows, so an explicit False is what a change that always sends the key
    # would send, where today the key is left off
    expected = jsonw.loads((AUDIT / example).read_text(encoding="utf-8"))
    exchange = audit.ExchangeAudit(AIRLOCK, "eric@example.com", "acme-chat", None, "What is my gross salary?")
    events = [{**event, "_tool_passages": False} if event["type"] == "evidence" else event
              for event in _events_of(expected)]

    # Act
    for event in events:
        exchange.accept(event)
    line = exchange.to_line(datetime.now().astimezone(), 5, None)

    # Assert: byte for byte the example's entries, as with the key absent: rows its row_count, and no passages key
    assert jsonw.dumps(line["tools"]) == jsonw.dumps(expected["tools"])
    assert all(entry["rows"] is not None and "passages" not in entry for entry in line["tools"])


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
