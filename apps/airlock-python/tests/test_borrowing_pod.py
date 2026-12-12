"""A Python pod that borrows from a Python pod that lends, in process (Decision 11's pairing kept in this suite): the
borrowing pod's own ``Lenders`` reach plan N's lending pod (support's ``lending_pod``) through its lending port's ASGI
transport, at the address the borrowing pod's borrowed.json names, with the person's token, the lending's secret and
the version's label. The lending pod lends from hr-acme/hr-contracts/v2 to planning/workforce-cost, as
``lending/lent-file.json``'s lent.json has it: read_records and count_records, of which its MCP server lists
read_records.

A connector is no Python pod: a pod that borrows from one reaches, through the same ``Lenders``, a stub of its lending
entry (support's ``LendingEntryStub``) answering the connector's own texts, ``lending/borrowing.json``'s, which the Java
runner pins to what ``ConnectorResults`` writes from its tool server's result."""

import dataclasses
import json
import logging

import pytest
from aisolate import Passage, Stage, Verdict
from aisolate.build import Handler
from aisolate_runtime import borrowed, lent
from conftest import read_case
from support import (
    IN_FORMAT,
    LENT_LISTED,
    SALARY,
    WORKFORCE_COST_PATH,
    Answer,
    LendingEntryStub,
    Model,
    People,
    Reply,
    Tools,
    frames,
    harness,
    lending_pod,
    lines,
    person,
    pod_log,
    tool_call,
    workforce_cost,
)

from aisolate_airlock import audit, jsonw, mcp_client, prompts
from aisolate_airlock.conversations import Conversations
from aisolate_airlock.lenders import Lenders

pytestmark = pytest.mark.anyio

LENT = read_case("lending", "lent-file.json")
# What the controller writes into the borrowing pod's borrowed.json for that lending: the lending pod's address, the
# secret whose hash its lent.json holds, the tool its version lists
BORROWED = jsonw.dumps({"from": [{"space": "hr-acme", "airlock": "hr-contracts", "version": "v2",
                                  "kind": borrowed.AIRLOCK, "url": borrowed.address("hr-acme", "hr-contracts", "v2"),
                                  "secret": LENT["secrets"]["workforce-cost"], "tools": ["read_records"]}]})
# The borrowing version, which admits planners and employees; the lending airlock admits employees alone
BORROWING = dataclasses.replace(workforce_cost("hr-contracts/read_records"), roles=("employee", "planner"))
# pat holds a role of both airlocks; sam a role of the borrowing one alone
PAT = person("u-pat", "pat@acme.example", ["employee"])
SAM = person("u-sam", "sam@acme.example", ["planner"])
EVIDENCE = jsonw.dumps({**SALARY, "rules": ["own-record"]})

CONNECTOR = read_case("lending", "borrowing.json")
# archive of records, a connector by borrowed.json's kind, lending search_minutes, as the borrowing cases' borrowed.json
# names it: its address and its secret
ARCHIVE = next(lending for lending in json.loads(CONNECTOR["borrowed"])["from"] if lending["airlock"] == "archive")
# The borrowing version, which lists archive's search_minutes alone
SEARCHING = workforce_cost("archive/search_minutes")


def _connectors_case(case_id: str) -> dict:
    return next(case for case in CONNECTOR["cases"] if case["id"] == case_id)


def _connectors_answer(case: dict) -> dict:
    """The connector's answer to search_minutes in that borrowing case: its JSON-RPC result."""
    return case["lenders"]["archive"]["calls"]["search_minutes"]["result"]


# The connector's three minutes, not cut, as every borrowing case's archive answers unless the case says otherwise
ROWS = CONNECTOR["lenders"]["archive"]["calls"]["search_minutes"]["result"]
ROWS_CASE = _connectors_case("a-connectors-rows")
# The connector's 100 first of its tool server's 101 minutes, cut ("truncated": true)
CUT = _connectors_answer(_connectors_case("a-connectors-cut-rows"))
# The connector's two passages of search_minutes, which the case's model quotes the second of
PASSAGES_CASE = _connectors_case("a-connectors-passages")
PASSAGES = _connectors_answer(PASSAGES_CASE)
# The connector's 20 first passages, cut ("truncated": true), which the case's model quotes the last of
CUT_PASSAGES_CASE = _connectors_case("a-connectors-cut-passages")
CUT_PASSAGES = _connectors_answer(CUT_PASSAGES_CASE)
# The connector's rows with self in the first, its meeting the marker, which no connector writes
WITH_SELF_CASE = _connectors_case("a-connectors-row-with-self")
WITH_SELF = _connectors_answer(WITH_SELF_CASE)
[MARKER] = WITH_SELF_CASE["expect"]["absent"]


@pytest.fixture
def directories(tmp_path):
    """The lending pod's lending directory, lent.json in it, and the borrowing pod's, borrowed.json in it."""
    lending, borrowing = tmp_path / "lending", tmp_path / "borrowing"
    lending.mkdir()
    borrowing.mkdir()
    (lending / lent.FILE).write_text(LENT["file"], encoding="utf-8")
    (borrowing / borrowed.FILE).write_text(BORROWED, encoding="utf-8")
    return lending, borrowing


def _connector_pod(directory, model, answer: dict, handlers=(), airlock=SEARCHING, conversations=None):
    """A pod of ``airlock``, :data:`SEARCHING` or one that lists ``handlers``, whose borrowed.json, in ``directory``,
    lends it archive's search_minutes, and the stub of archive's lending entry its own ``Lenders`` reach, which lists
    the tool as the borrowing cases' archive does and answers its every call with ``answer``, a JSON-RPC result.
    ``conversations``, when given, is where it keeps them."""
    (directory / borrowed.FILE).write_text(jsonw.dumps({"from": [ARCHIVE]}), encoding="utf-8")
    entries = (LendingEntryStub().lender(ARCHIVE["space"], ARCHIVE["airlock"], ARCHIVE["version"])
               .answer_list("archive", Answer.result(jsonw.dumps(CONNECTOR["lenders"]["archive"]["list"]["result"])))
               .answer_call("archive", "search_minutes", Answer.result(jsonw.dumps(answer))))
    client, out = harness(model, Tools(listed=()), verifier=People(), handlers=handlers, airlock=airlock,
                          lenders=Lenders(str(directory), transport=entries.transport), conversations=conversations)
    return client, out, entries


class _Stasher:
    """A context preparator that keeps the exchange it is handed, which a handler's own code may do."""

    def __init__(self):
        self.exchange = None

    def prepare(self, exchange, aisolate):
        self.exchange = exchange


class _AddsLate:
    """A verifier that adds evidence through the exchange the preparator kept, after the context stage."""

    def __init__(self, stasher: _Stasher):
        self.stasher = stasher

    def verify(self, answer, evidence, aisolate):
        self.stasher.exchange.add_evidence("late", [Passage("t", "s", "b")])
        return Verdict.pass_("added late")


def _citing(text: str, column: str) -> str:
    """An answer in the format whose one figure, f1, is that column of the first row of the first evidence."""
    return jsonw.dumps({"text": text, "figures": [{"id": "f1", "cell": {"evidence": "ev-1", "row": "r1",
                                                                         "column": column}}],
                        "quotes": [], "dont_know": False})


def _told(model: Model, n: int) -> list[str]:
    """The tool results the model was sent on its nth call, in the order it was given them."""
    return [message["content"] for message in model.calls[n]["messages"] if message["role"] == "tool"]


async def test_given_a_python_lending_pod_when_a_python_pod_borrows_then_the_rows_hash_is_the_lenders(directories):
    # Arrange: the lending pod's MCP server answers read_records with one row; the borrowing pod's model calls it
    lending_dir, borrowing_dir = directories
    lent_tools = Tools(EVIDENCE, listed=LENT_LISTED)
    model = Model(Reply("", [tool_call("hr-contracts__read_records")]), IN_FORMAT)
    async with lending_pod(lent_tools, lending_dir) as lender:
        client, out = harness(model, Tools(listed=()), verifier=People(), airlock=BORROWING,
                              lenders=Lenders(str(borrowing_dir), transport=lender.entry_transport))

        # Act
        response = await client.post(WORKFORCE_COST_PATH, json={"message": "What is my gross salary?"},
                                     headers={"Authorization": f"Bearer {PAT}"})

        # Assert: offered under the model's name, called by the lending version's, relayed as pat with the
        # borrower's mark, and answered from the lent rows
        assert [t["name"] for t in model.calls[0]["tools"]] == ["hr-contracts__read_records"]
        assert lent_tools.relays == [("read_records", {"entity": "hr.compensation"}, PAT,
                                      {"airlock": "hr-contracts", "version": "v2", "revision": "7b2280eab4b5"})]
        assert lent_tools.borrowers == ["workforce-cost"]
        assert frames(response.text)[-1][1]["answer"] == "Your gross salary is 78,000 EUR."
        # one call, two lines: the borrowing exchange's entry and the lending pod's tool_call, joined by one trace
        # and one hash of the very rows; each names the other end
        [borrowing_line] = lines(out)
        [lending_line] = lines(lender.out)
        [entry] = borrowing_line["tools"]
        assert (entry["name"], entry["lender"]) == (
            "hr-contracts/read_records", {"space": "hr-acme", "airlock": "hr-contracts", "version": "v2",
                                          "kind": "airlock"})
        assert lending_line["event"] == "tool_call"
        assert entry["rows_hash"] == lending_line["tools"][0]["rows_hash"] == audit.rows_hash(SALARY["rows"])
        assert borrowing_line["trace_id"] == lending_line["trace_id"]
        assert lending_line["borrower"] == {"space": "planning", "airlock": "workforce-cost", "version": "v1"}


async def test_given_a_person_the_lender_does_not_admit_when_asked_then_the_tool_is_not_offered(directories):
    # Arrange: sam is admitted by the borrowing airlock, holds no role of the lending one
    lending_dir, borrowing_dir = directories
    lent_tools = Tools(listed=LENT_LISTED)
    model = Model("Hello!")
    async with lending_pod(lent_tools, lending_dir) as lender:
        client, out = harness(model, Tools(listed=()), verifier=People(), airlock=BORROWING,
                              lenders=Lenders(str(borrowing_dir), transport=lender.entry_transport))

        # Act
        response = await client.post(WORKFORCE_COST_PATH, json={"message": "Hello"},
                                     headers={"Authorization": f"Bearer {SAM}"})

        # Assert: the lending pod listed nothing for sam, so nothing is offered, and nothing says why: no tool error,
        # nothing unavailable on the line, no line at the lending pod and its MCP server never asked
        assert model.calls[0]["tools"] is None
        assert [kind for kind, _ in frames(response.text)] == ["answer_chunk", "done"]
        [line] = lines(out)
        assert (line["outcome"], line["tools"]) == ("answered", [])
        assert "unavailable" not in line
        assert lender.out.getvalue() == ""
        assert lent_tools.listings == 0


async def test_given_a_cut_connector_result_when_the_model_repeats_the_call_then_the_repeat_says_more_and_one_call(
        tmp_path):
    # Arrange: archive answers its cut result; the model calls it twice with the same arguments
    model = Model(Reply("", [tool_call("archive__search_minutes", '{"query":"travel"}')]),
                  Reply("", [tool_call("archive__search_minutes", '{"query":"travel"}')]),
                  _citing("{f1} minutes.", "minute"))
    client, out, entries = _connector_pod(tmp_path, model, CUT)

    # Act
    response = await client.post(WORKFORCE_COST_PATH, json={"message": "Which minutes mention travel?"},
                                 headers={"Authorization": f"Bearer {PAT}"})

    # Assert: the first text says more before its rows; the repeat is REPEATED_CALL's sentence, then that text whole,
    # more included; the connector received one tools/call
    first, repeat = _told(model, 2)
    assert first.startswith('{"evidence_id":"ev-1","row_count":100,"more":true,"rows":[{"row":"r1","minute":1}')
    assert repeat == prompts.REPEATED_CALL % "archive__search_minutes" + "\n\n" + first
    assert [request.method for request in entries.received("archive")] == ["tools/list", "tools/call"]
    # The evidence says outside, after its data source, the tool server's
    [evidence] = [event for kind, event in frames(response.text) if kind == "evidence"]
    assert list(evidence)[-3:] == ["data_source", "outside", "type"]
    assert (evidence["data_source"], evidence["outside"]) == ("archive", True)
    [entry] = lines(out)[0]["tools"]
    assert entry["lender"] == {"space": "records", "airlock": "archive", "version": "v1", "kind": "connector"}


async def test_given_a_cut_connector_result_when_the_answer_is_asked_for_in_the_format_then_the_ask_says_more(
        tmp_path):
    # Arrange: archive answers its cut result; the model's first answer is not in the answer format, so it is asked
    # for it with the tool results as it was shown them
    model = Model(Reply("", [tool_call("archive__search_minutes", '{"query":"travel"}')]),
                  "The first minute is minute 1.", _citing("The first minute is minute {f1}.", "minute"))
    client, _, _ = _connector_pod(tmp_path, model, CUT)

    # Act
    response = await client.post(WORKFORCE_COST_PATH, json={"message": "Which minutes mention travel?"},
                                 headers={"Authorization": f"Bearer {PAT}"})

    # Assert: the ask repeats the result as the model first saw it, more before the rows
    ask = model.calls[2]["messages"][-1]["content"]
    assert ask.startswith(prompts.ANSWER_IN_FORMAT)
    assert '[ev-1] {"evidence_id":"ev-1","row_count":100,"more":true,"rows":[{"row":"r1","minute":1}' in ask
    assert frames(response.text)[-1][1]["answer"] == "The first minute is minute 1."


async def test_given_a_connector_result_in_another_form_when_called_then_nothing_of_it_is_logged_shown_or_kept(
        tmp_path, caplog):
    # Arrange: archive answers its rows with self in the first, the marker its meeting; every record the pod logs is
    # kept
    caplog.set_level(logging.DEBUG)
    model = Model(Reply("", [tool_call("archive__search_minutes", '{"query":"travel"}')]),
                  "Your travel came to 78,000.")
    client, out, _ = _connector_pod(tmp_path, model, WITH_SELF)

    # Act
    response = await client.post(WORKFORCE_COST_PATH, json={"message": "What did my travel come to?"},
                                 headers={"Authorization": f"Bearer {PAT}"})

    # Assert: a failed call, the model told the fixed sentence and nothing of the result; no evidence, so the answer
    # is I don't know
    assert _told(model, 1) == ["Error: the tool server returned an unreadable result"]
    events = frames(response.text)
    assert [kind for kind, _ in events if kind == "evidence"] == []
    assert [event for kind, event in events if kind == "tool_error"] == [
        {"call_id": "call-1", "tool": "archive/search_minutes", "error": mcp_client.FAILED, "type": "tool_error"}]
    assert events[-1][1]["answer"] == prompts.I_DONT_KNOW
    # The marker is in no event, not on the line, and in nothing the pod logged: the log holds the exchange's records,
    # so its absence there is one
    [line] = out.getvalue().splitlines()
    logged = pod_log(caplog)
    assert "exchange_start" in logged
    assert [where for where, text in (("events", response.text), ("line", line), ("log", logged))
            if MARKER in text] == []


async def test_given_a_connectors_passages_when_a_verifier_adds_evidence_then_the_addition_is_refused_and_the_tools_passages_stand(
        tmp_path):
    # Arrange: a context preparator keeps the exchange, and a verifier uses it to add evidence once the tool's passages
    # came in by the call's own path
    stasher = _Stasher()
    airlock = dataclasses.replace(SEARCHING, context_preparators=("Stasher",), verifiers=("AddsLate",))
    handlers = [Handler("Stasher", Stage.CONTEXT_PREPARATOR, 1, None, stasher),
                Handler("AddsLate", Stage.ANSWER_VERIFIER, 1, None, _AddsLate(stasher))]
    model = Model(Reply("", [tool_call("archive__search_minutes", '{"query":"travel"}')]),
                  PASSAGES_CASE["model"][1]["answer"])
    client, _, _ = _connector_pod(tmp_path, model, PASSAGES, handlers=handlers, airlock=airlock)

    # Act
    response = await client.post(WORKFORCE_COST_PATH, json={"message": PASSAGES_CASE["question"]},
                                 headers={"Authorization": f"Bearer {PAT}"})

    # Assert: the handlers' door stays shut after the context stage, whatever a tool brought in
    events = frames(response.text)
    [verification] = [event for kind, event in events if kind == "verification"]
    assert verification["verdicts"] == [{"handler": "AddsLate", "status": "WARN",
                                         "note": "verifier failed: IllegalStateException"}]
    assert [(event["id"], event["call_id"]) for kind, event in events if kind == "evidence"] == [("ev-1", "call-1")]
    kind, done = events[-1]
    assert kind == "done"
    assert done["evidence_ids"] == ["ev-1"]
    assert [quote["status"] for quote in done["quotes"]] == ["quoted"]


async def test_given_a_connectors_passages_when_the_model_repeats_the_call_then_the_repeat_is_answered_from_the_first_and_one_call(
        tmp_path):
    # Arrange: archive answers its cut passages; the model calls it twice with the same arguments
    model = Model(Reply("", [tool_call("archive__search_minutes", '{"query":"minutes"}')]),
                  Reply("", [tool_call("archive__search_minutes", '{"query":"minutes"}')]),
                  CUT_PASSAGES_CASE["model"][1]["answer"])
    client, _, entries = _connector_pod(tmp_path, model, CUT_PASSAGES)

    # Act
    await client.post(WORKFORCE_COST_PATH, json={"message": CUT_PASSAGES_CASE["question"]},
                      headers={"Authorization": f"Bearer {PAT}"})

    # Assert: the first text, more before its passages, as the case pins it; the repeat is REPEATED_CALL's sentence,
    # then that text whole; the connector received one tools/call
    first, repeat = _told(model, 2)
    assert [first] == CUT_PASSAGES_CASE["expect"]["told"]
    assert repeat == prompts.REPEATED_CALL % "archive__search_minutes" + "\n\n" + first
    assert [request.method for request in entries.received("archive")] == ["tools/list", "tools/call"]


async def test_given_a_connectors_passages_when_answered_then_the_log_counts_them_and_holds_no_passage(tmp_path,
                                                                                                      caplog):
    # Arrange: archive answers two passages, of which the model quotes the second; every record the pod logs is kept
    caplog.set_level(logging.DEBUG)
    model = Model(Reply("", [tool_call("archive__search_minutes", '{"query":"travel"}')]),
                  PASSAGES_CASE["model"][1]["answer"])
    client, _, _ = _connector_pod(tmp_path, model, PASSAGES)

    # Act
    await client.post(WORKFORCE_COST_PATH, json={"message": PASSAGES_CASE["question"]},
                      headers={"Authorization": f"Bearer {PAT}"})

    # Assert: the call's log line holds the passages' number; the passage nobody quoted, which the case finds in no
    # event and no line, is in nothing the pod logged either
    logged = pod_log(caplog)
    assert "tool_called tool=archive/search_minutes passages=2 evidence=ev-1 ms=" in logged
    [unquoted] = PASSAGES_CASE["expect"]["absent"]
    assert unquoted not in logged


# ── the answer document's outside, beyond the JSON answer (Java pins it in borrowing.json and openai/answer.json) ──

SEARCHING_OPENAI = "/v1/spaces/planning/airlocks/workforce-cost/versions/v1/openai/v1/chat/completions"
# The evidence of the connector's rows, as the answer document writes it: outside right after data_source
OUTSIDE_EVIDENCE = [{"id": "ev-1", "source": "archive/search_minutes", "name": "search_minutes", "rows": 3,
                     "data_source": "archive", "outside": True}]


def _reads_the_minutes() -> Model:
    """A model that calls archive's search_minutes, then cites the first row's amount, as a-connectors-rows does."""
    return Model(Reply("", [tool_call("archive__search_minutes", '{"query":"travel"}')]),
                 ROWS_CASE["model"][1]["answer"])


@pytest.mark.parametrize("stream", [False, True], ids=["plain", "streamed"])
async def test_given_a_connectors_rows_when_asked_in_openais_format_then_the_aisolate_member_says_outside(tmp_path,
                                                                                                         stream):
    # Arrange
    client, _, _ = _connector_pod(tmp_path, _reads_the_minutes(), ROWS)
    body = {"model": "workforce-cost", "messages": [{"role": "user", "content": ROWS_CASE["question"]}],
            **({"stream": True} if stream else {})}

    # Act
    response = await client.post(SEARCHING_OPENAI, json=body, headers={"Authorization": f"Bearer {PAT}"})

    # Assert: the chat's client rebuilds the outside figure's note from this member as from the JSON answer
    assert response.status_code == 200, response.text
    if stream:
        *_, last, done = [chunk.removeprefix("data: ") for chunk in response.text.split("\n\n") if chunk]
        assert done == "[DONE]"
        member = json.loads(last)["aisolate"]
    else:
        member = response.json()["aisolate"]
    assert member["evidence"] == OUTSIDE_EVIDENCE
    assert list(member["evidence"][0]) == list(OUTSIDE_EVIDENCE[0])


async def test_given_a_connectors_rows_when_the_conversation_is_kept_then_its_answer_document_says_outside(
        tmp_path, conversation_backend, ingest_token_file):
    # Arrange: a version that keeps conversations, its answer read back from what the backend stored
    keeping = dataclasses.replace(SEARCHING, keeps_conversations=True)
    client, _, _ = _connector_pod(tmp_path, _reads_the_minutes(), ROWS, airlock=keeping,
                                  conversations=Conversations(conversation_backend.url, ingest_token_file))

    # Act
    response = await client.post(WORKFORCE_COST_PATH,
                                 json={"message": ROWS_CASE["question"], "conversation": "conversation-0001"},
                                 headers={"Authorization": f"Bearer {PAT}"})

    # Assert: a reloaded conversation tells the outside figure as the stream did
    assert response.status_code == 200, response.text
    [stored] = conversation_backend.stored
    document = json.loads(stored["answer"])
    assert document["evidence"] == OUTSIDE_EVIDENCE
    assert list(document["evidence"][0]) == list(OUTSIDE_EVIDENCE[0])
