import json
from collections.abc import Callable
from typing import Any

import pytest
from conftest import REACHED, RecordingDatabase, case_file

from aisolate import Column, ColumnType, Entity, ToolPlugin, arguments, tool
from aisolate.build import Catalog
from aisolate_runtime import lent
from aisolate_runtime.config import Access
from aisolate_runtime.lent import Lent
from aisolate_tool_server.governed import GovernedQueries, Policy, PolicySource

CASES = case_file("admission/airlock.json")
REVISION = "0123456789ab"
BORROWER = "workforce-cost"
LENT = lent.parse(json.dumps({"to": [{
    "space": "planning", "airlock": BORROWER, "tools": ["read_records"],
    "secretSha256": "da966880baf30464701ba6875687dd774c46a35183c5179db034eca508f22830"}]}))
"""The lending version's file as the controller writes it: ``read_records`` lent to the airlock the mark names."""


def _form(case: dict[str, Any]) -> str:
    """Which admission judges the case, by the JSON value true of ``door`` or ``lending`` alone. One marked both is the
    file's mistake, told rather than judged by whichever mark is read first."""
    door, lending = case.get("door") is True, case.get("lending") is True
    if door and lending:
        raise ValueError(f"{case['id']} is marked door and lending")
    return "door" if door else "lending" if lending else "chat"


CHAT_CASES = [c for c in CASES["cases"] if _form(c) == "chat"]
DOOR_CASES = [c for c in CASES["cases"] if _form(c) == "door"]
LENDING_CASES = [c for c in CASES["cases"] if _form(c) == "lending"]


class _Plugin(ToolPlugin):
    name = "p"
    data_source = "ds"
    entities = (Entity("e", "t", "id", Column("id", "t.id", ColumnType.NUMBER)),)

    @tool("read_records", "read", arguments.schema({}, []))
    def read_records(self, query, args):
        return REACHED


def _policy(case: dict[str, Any]) -> Policy:
    own = CASES["airlocks"][case["airlock"]]
    access = Access(tuple(dict.fromkeys(CASES["space"]["roles"] + own["roles"])), tuple(own["callers"]),
                    tuple(own.get("clients", ())), tuple(own.get("toolCallers", ())))
    # A case without testers is a version that is no draft, never a draft with none.
    testers = None if case.get("testers") is None else tuple(case["testers"])
    return Policy(case["airlock"], "v1", REVISION, access, ("read_records",), testers)


def _pin(case: dict[str, Any]) -> dict[str, str]:
    """The ``_meta`` an airlock pod sends for the case's version."""
    return {"airlock": case["airlock"], "version": "v1", "revision": REVISION}


def _service(policy: Policy, lent_file: Callable[[], Lent] = lambda: lent.NOTHING) -> GovernedQueries:
    return GovernedQueries(PolicySource(REVISION, [policy]), Catalog("c", (_Plugin(),), ()), {}, RecordingDatabase(),
                           lent=lent_file)


@pytest.mark.parametrize("case", CHAT_CASES, ids=[c["id"] for c in CHAT_CASES])
def test_given_airlock_case_when_tool_server_admits_then_same_gate_as_the_airlock(case: dict[str, Any]) -> None:
    # Arrange
    policy = _policy(case)
    service = _service(policy)
    meta = _pin(case)

    # Act
    result = service.call(case["claims"], meta, "read_records", {})

    # Assert
    assert (result is REACHED) == case["expect"]["admitted"]
    if not case["expect"]["admitted"]:
        assert (result.entity, result.rule_version, result.row_count) == ("", REVISION, 0)


@pytest.mark.parametrize("case", DOOR_CASES, ids=[c["id"] for c in DOOR_CASES])
def test_given_door_case_when_tool_server_admits_a_call_from_the_door_then_same_gate_as_the_door(
        case: dict[str, Any]) -> None:
    # Arrange: the pin its airlock pod sends, with the mark it adds to a call it relays from the door.
    policy = _policy(case)
    service = _service(policy)
    meta = _pin(case) | {"door": True}

    # Act
    result = service.call(case["claims"], meta, "read_records", {})

    # Assert
    assert (result is REACHED) == case["expect"]["admitted"]
    if not case["expect"]["admitted"]:
        assert (result.entity, result.rule_version, result.row_count) == ("", REVISION, 0)


@pytest.mark.parametrize("case", LENDING_CASES, ids=[c["id"] for c in LENDING_CASES])
def test_given_lending_case_when_tool_server_admits_a_lent_call_then_same_gate_as_the_lending_entry(
        case: dict[str, Any]) -> None:
    # Arrange: the pin the lending version's airlock pod sends, with the mark it adds to a call it relays from its
    # lending entry, and that version's file lending the tool to the airlock the mark names: the token alone decides.
    policy = _policy(case)
    service = _service(policy, lambda: LENT)
    meta = _pin(case) | {"borrower": BORROWER}

    # Act
    result = service.call(case["claims"], meta, "read_records", {})

    # Assert
    assert (result is REACHED) == case["expect"]["admitted"]
    if not case["expect"]["admitted"]:
        assert (result.entity, result.rule_version, result.row_count) == ("", REVISION, 0)
