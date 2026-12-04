import json
import logging
from typing import Any

import httpx2
import pytest
from conftest import SPANS, case_file, entity_of, ids, seed
from pg8000.exceptions import DatabaseError
from support_server import CLAIMS, Running, token, verifier

from aisolate import ToolPlugin, arguments, tool
from aisolate.build import Catalog
from aisolate_runtime.config import Access
from aisolate_runtime.datasources import Login, Pools
from aisolate_tool_server.app import create_app
from aisolate_tool_server.governed import GovernedQueries, Policy, PolicySource, PoolsDatabase
from aisolate_tool_server.rules import RuleSet
from mcp.client.session import ClientSession
from mcp.client.streamable_http import streamable_http_client
from opentelemetry.trace import StatusCode

CASES = case_file("errors/failure-log.json")
FIXTURE = CASES["fixture"]
REVISION = "0123456789ab"
META = {"airlock": "hr", "version": "v1", "revision": REVISION}
KINDS = {"runtime": RuntimeError, "checked": Exception, "assertion": AssertionError, "stack-overflow": RecursionError}


def _plugin(case: dict[str, Any]) -> ToolPlugin:
    """A plugin of the case: its entity on the fixture's data source, its identity join (DB-API's ``%s`` for the
    case's ``?``), and a tool that reads the entity, returns something else, or fails in the plugin's own code."""
    entity = entity_of(case.get("entity", FIXTURE["entity"]))
    raises, returns = case.get("raises"), case.get("returns")

    class CaseTools(ToolPlugin):
        name = "case-tools"
        entities = (entity,)

        @tool(FIXTURE["tool"], "The case's tool", arguments.schema({}, []))
        def run(self, query, args):
            if returns is not None:
                return returns
            if raises is None:
                return query.read(entity.name, (), 100)
            kind = KINDS[raises.get("kind", "runtime")]
            if "cause" not in raises:
                raise kind(raises["message"])
            # A database error as the plugin's code may catch and wrap one, its SQLSTATE whatever it was given
            try:
                raise DatabaseError({"S": "ERROR", "C": raises["cause"]["sqlstate"], "M": raises["cause"]["message"]})
            except DatabaseError as cause:
                raise kind(raises["message"]) from cause

    join = case.get("identity_join")
    CaseTools.data_source = FIXTURE["data_source"]
    CaseTools.identity_attribute = FIXTURE["identity_attribute"]
    CaseTools.identity_join = None if join is None else join.replace("?", "%s")
    return CaseTools()


def _failure_record(log: str, tool_name: str) -> list[str]:
    """The record from its first line on, up to the next record's first line."""
    head = f"tool {tool_name} "
    assert log.count(head) == 1, log
    rest = log[log.index(head):].splitlines()
    lines = [rest[0]]
    for i, line in enumerate(rest[1:], start=1):
        if not (i == 1 or line.startswith("\t") or line.startswith("Caused by: ")):
            break
        lines.append(line)
    return lines


@pytest.mark.anyio
@pytest.mark.parametrize("case", CASES["cases"], ids=ids(CASES))
async def test_given_tool_call_failing_on_messages_that_quote_data_when_called_then_the_log_gives_types_and_sqlstate(
        postgres: Any, caplog: pytest.LogCaptureFixture, capfd: pytest.CaptureFixture[str],
        case: dict[str, Any]) -> None:
    # Arrange: the pod logs at INFO
    if postgres is None:
        pytest.skip("no docker for Postgres")
    caplog.set_level(logging.INFO)
    seed(postgres, FIXTURE["table"])
    host, port, user, password = postgres
    pools = Pools({FIXTURE["data_source"]: Login(FIXTURE["data_source"], f"jdbc:postgresql://{host}:{port}/postgres",
                                                 user, password)})
    claims = CLAIMS | FIXTURE["claims"]
    policy = Policy("hr", "v1", REVISION, Access(tuple(claims["realm_access"]["roles"]), ("*",)), (FIXTURE["tool"],),
                    None)
    queries = GovernedQueries(PolicySource(REVISION, [policy]), Catalog("case", (_plugin(case),), ()),
                              {FIXTURE["entity"]["name"]: RuleSet.parse(json.dumps(FIXTURE["rule_set"]))}, PoolsDatabase(pools))
    expect = case["expect"]
    SPANS.clear()

    # Act
    try:
        with Running(create_app(queries, verifier())) as url:
            async with httpx2.AsyncClient(headers={"Authorization": f"Bearer {token(claims)}"}) as http:
                async with streamable_http_client(f"{url}/mcp", http_client=http) as (read, write):
                    async with ClientSession(read, write) as session:
                        await session.initialize()
                        result = await session.call_tool(FIXTURE["tool"], {}, meta=META)
    finally:
        pools.close()

    # Assert: the model and the airlock get what they got before
    assert result.is_error and result.content[0].text == expect["text"]
    assert result.meta == {"error": expect["error"], "data_source": FIXTURE["data_source"]}
    # The record's lines without its frames, each type followed by where it was raised
    lines = _failure_record(caplog.text, FIXTURE["tool"])
    assert [line for line in lines if not line.startswith("\t")] == expect["log"]["python"]
    for i, line in enumerate(lines[1:], start=1):
        if not line.startswith("\t"):
            assert lines[i + 1].startswith("\tat "), lines
    # Nor anywhere else in what the pod logged or printed
    printed = capfd.readouterr()
    for absent in expect["absent"]:
        assert absent not in caplog.text + printed.out + printed.err
    # The spans: the failure by its type, never its message, no exception event
    spans = SPANS.get_finished_spans()
    [query] = [s for s in spans if s.name == f"governed query {FIXTURE['tool']}"]
    assert query.status.status_code == StatusCode.ERROR
    assert query.attributes.get("error.type") == expect["span"]["python"]
    for span in spans:
        assert all(event.name != "exception" for event in span.events), span.name
        for absent in expect["absent"]:
            assert absent not in _exposed(span), span.name


def _exposed(span: Any) -> str:
    """Everything a span carries to the collector besides its name and timings."""
    events = " ".join(f"{event.name} {dict(event.attributes or {})}" for event in span.events)
    return f"{dict(span.attributes or {})} {events} {span.status.description}"
