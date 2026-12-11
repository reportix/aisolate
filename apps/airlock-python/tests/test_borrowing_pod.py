"""A Python pod that borrows from a Python pod that lends, in process (Decision 11's pairing kept in this suite): the
borrowing pod's own ``Lenders`` reach plan N's lending pod (support's ``lending_pod``) through its lending port's ASGI
transport, at the address the borrowing pod's borrowed.json names, with the person's token, the lending's secret and
the version's label. The lending pod lends from hr-acme/hr-contracts/v2 to planning/workforce-cost, as
``lending/lent-file.json``'s lent.json has it: read_records and count_records, of which its MCP server lists
read_records."""

import dataclasses

import pytest
from aisolate_runtime import borrowed, lent
from conftest import read_case
from support import (
    IN_FORMAT,
    LENT_LISTED,
    SALARY,
    WORKFORCE_COST_PATH,
    Model,
    People,
    Reply,
    Tools,
    frames,
    harness,
    lending_pod,
    lines,
    person,
    tool_call,
    workforce_cost,
)

from aisolate_airlock import audit, jsonw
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


@pytest.fixture
def directories(tmp_path):
    """The lending pod's lending directory, lent.json in it, and the borrowing pod's, borrowed.json in it."""
    lending, borrowing = tmp_path / "lending", tmp_path / "borrowing"
    lending.mkdir()
    borrowing.mkdir()
    (lending / lent.FILE).write_text(LENT["file"], encoding="utf-8")
    (borrowing / borrowed.FILE).write_text(BORROWED, encoding="utf-8")
    return lending, borrowing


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
