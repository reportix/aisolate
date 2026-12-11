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


# The connector's 100 first of its tool server's 101 minutes, cut ("truncated": true)
CUT = _connectors_answer(_connectors_case("a-connectors-cut-rows"))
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


def connector_pod(directory, model, answer: dict):
    """A pod of :data:`SEARCHING` whose borrowed.json, in ``directory``, lends it archive's search_minutes, and the
    stub of archive's lending entry its own ``Lenders`` reach, which lists the tool as the borrowing cases' archive does
    and answers its every call with ``answer``, a JSON-RPC result."""
    (directory / borrowed.FILE).write_text(jsonw.dumps({"from": [ARCHIVE]}), encoding="utf-8")
    entries = (LendingEntryStub().lender(ARCHIVE["space"], ARCHIVE["airlock"], ARCHIVE["version"])
               .answer_list("archive", Answer.result(jsonw.dumps(CONNECTOR["lenders"]["archive"]["list"]["result"])))
               .answer_call("archive", "search_minutes", Answer.result(jsonw.dumps(answer))))
    client, out = harness(model, Tools(listed=()), verifier=People(), airlock=SEARCHING,
                          lenders=Lenders(str(directory), transport=entries.transport))
    return client, out, entries


def citing(text: str, column: str) -> str:
    """An answer in the format whose one figure, f1, is that column of the first row of the first evidence."""
    return jsonw.dumps({"text": text, "figures": [{"id": "f1", "cell": {"evidence": "ev-1", "row": "r1",
                                                                         "column": column}}],
                        "quotes": [], "dont_know": False})


def told(model: Model, n: int) -> list[str]:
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
                  citing("{f1} minutes.", "minute"))
    client, out, entries = connector_pod(tmp_path, model, CUT)

    # Act
    response = await client.post(WORKFORCE_COST_PATH, json={"message": "Which minutes mention travel?"},
                                 headers={"Authorization": f"Bearer {PAT}"})

    # Assert: the first text says more before its rows; the repeat is REPEATED_CALL's sentence, then that text whole,
    # more included; the connector received one tools/call
    first, repeat = told(model, 2)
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
                  "The first minute is minute 1.", citing("The first minute is minute {f1}.", "minute"))
    client, _, _ = connector_pod(tmp_path, model, CUT)

    # Act
    response = await client.post(WORKFORCE_COST_PATH, json={"message": "Which minutes mention travel?"},
                                 headers={"Authorization": f"Bearer {PAT}"})

    # Assert: the ask repeats the result as the model first saw it, more before the rows
    ask = model.calls[2]["messages"][-1]["content"]
    assert ask.startswith(prompts.ANSWER_IN_FORMAT)
    assert '[ev-1] {"evidence_id":"ev-1","row_count":100,"more":true,"rows":[{"row":"r1","minute":1}' in ask
    assert frames(response.text)[-1][1]["answer"] == "The first minute is minute 1."


async def test_given_a_connector_result_in_another_form_when_called_then_nothing_of_it_is_logged_shown_or_kept(
        tmp_path, caplog, capsys):
    # Arrange: archive answers its rows with self in the first, the marker its meeting; every record the pod logs is
    # kept
    caplog.set_level(logging.DEBUG)
    model = Model(Reply("", [tool_call("archive__search_minutes", '{"query":"travel"}')]),
                  "Your travel came to 78,000.")
    client, out, _ = connector_pod(tmp_path, model, WITH_SELF)

    # Act
    response = await client.post(WORKFORCE_COST_PATH, json={"message": "What did my travel come to?"},
                                 headers={"Authorization": f"Bearer {PAT}"})

    # Assert: a failed call, the model told the fixed sentence and nothing of the result; no evidence, so the answer
    # is I don't know
    assert told(model, 1) == ["Error: the tool server returned an unreadable result"]
    events = frames(response.text)
    assert [kind for kind, _ in events if kind == "evidence"] == []
    assert [event for kind, event in events if kind == "tool_error"] == [
        {"call_id": "call-1", "tool": "archive/search_minutes", "error": mcp_client.FAILED, "type": "tool_error"}]
    assert events[-1][1]["answer"] == prompts.I_DONT_KNOW
    # The marker is in no event, not on the line, and in nothing the pod logged or printed: each captured, so its
    # absence there is one
    [line] = out.getvalue().splitlines()
    logged = pod_log(caplog)
    assert "exchange_start" in logged
    printed = capsys.readouterr()
    assert [where for where, text in (("events", response.text), ("line", line), ("log", logged),
                                      ("stdout", printed.out), ("stderr", printed.err)) if MARKER in text] == []
