import json
from collections.abc import Callable
from typing import Any

import pytest
from conftest import REACHED, RecordingDatabase, case_file, ids

from aisolate import Column, ColumnType, Entity, ToolPlugin, arguments, tool
from aisolate.build import Catalog
from aisolate_runtime import lent
from aisolate_runtime.config import Access
from aisolate_runtime.lent import Lent
from aisolate_tool_server.governed import QUERIES, GovernedQueries, Policy, PolicySource, result_json

CASES = case_file("admission/tool-server.json")


def _plugin(tool_name: str, data_source: str) -> ToolPlugin:
    entity = Entity(f"e.{tool_name}", "t", "id", Column("id", "t.id", ColumnType.NUMBER))

    class Published(ToolPlugin):
        name = f"plugin-{tool_name}"
        entities = (entity,)
        identity_join = "SELECT 1"

        @tool(tool_name, tool_name, arguments.schema({}, []))
        def handler(self, query, args):
            return REACHED

    Published.data_source = data_source
    return Published()


def _service(database: RecordingDatabase, lent_file: Callable[[], Lent] = lambda: lent.NOTHING) -> GovernedQueries:
    space = tuple(CASES["space"]["roles"])
    policies = [
        Policy(p["airlock"], p["version"], CASES["served_revision"],
               Access(tuple(dict.fromkeys(space + tuple(p["roles"]))), tuple(p["callers"]), tuple(p.get("clients", ())),
                      tuple(p.get("tool_callers", ()))),
               tuple(p["tools"]),
               # A policy without testers is a version that is no draft, never a draft with none.
               None if p.get("testers") is None else tuple(p["testers"]))
        for p in CASES["policies"]
    ]
    plugins = tuple(_plugin(name, ds) for name, ds in CASES["published_tools"].items())
    return GovernedQueries(PolicySource(CASES["served_revision"], policies), Catalog("c", plugins, ()), {}, database,
                           lent=lent_file)


def _count(labels: dict[str, str]) -> float:
    return QUERIES.labels(labels["airlock"], labels["version"], labels["tool"], labels["outcome"])._value.get()


@pytest.mark.parametrize("case", CASES["cases"], ids=ids(CASES))
def test_given_pin_and_token_when_tool_called_then_gated_before_any_query_as_java(case: dict[str, Any]) -> None:
    # Arrange: the object's text, so that a lent that is not the controller's is read as such a file would be
    database = RecordingDatabase(identity="x")
    text = json.dumps(case["lent"] if "lent" in case else CASES["lent"])
    reads: list[str] = []

    def lent_file() -> Lent:
        reads.append(text)
        return lent.parse(text)

    service = _service(database, lent_file)
    expect = case["expect"]
    metric = None if expect["admitted"] else expect["metric"] | {"tool": case["tool"]}
    before = None if metric is None else _count(metric)
    # The server's own reading of the marks, so a mistyped one is judged here as the server does
    marked = PolicySource.borrower(case["meta"]) is not None and not PolicySource.door(case["meta"])
    pinned = expect["admitted"] or expect["metric"]["airlock"] != "none"

    # Act
    result = service.call(case["claims"], case["meta"], case["tool"], {})

    # Assert: the file is read at most once, and only for a call that carries the lending's mark alone once its pin
    # found a policy: any other call costs no read
    assert len(reads) <= (1 if marked and pinned else 0)
    if expect["admitted"]:
        assert result is REACHED
        return
    assert json.loads(result_json(result, service.data_source_of(case["tool"]))) == expect["result"]
    assert _count(metric) == before + 1
    assert database.joins == [] and database.statements == []


def test_given_served_airlocks_when_tools_listed_then_listed_and_published_tools_by_name() -> None:
    # Arrange
    service = _service(RecordingDatabase())

    # Act
    listed = [t.name for t in service.published()]

    # Assert
    assert listed == ["aggregate_records", "export_payslips", "read_records"]
