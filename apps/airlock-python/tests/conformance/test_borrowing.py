"""``conformance/cases/lending/borrowing.json``: what a version's airlock does with the tools other airlocks lend it, as
a person asking its chat meets it. Each case gets a pod of its own, through its ASGI callable with its lifespan entered,
as uvicorn runs it: the case's version, its real token check, admission and audit trail (no ingest, so its lines are
clear), the real MCP client asking a transport that plays the version's MCP server, a lending directory of its own
holding the case's borrowed.json, the pod's own ``Lenders`` over a transport that plays each lending entry by its
address and records what it receives (support's ``LendingEntryStub``), counting the reads of borrowed.json and capping
each call at the case's ``call_timeout_ms`` (``CappedLenders``), and a model that answers as the case scripts it.
Shared with the Java airlock (``BorrowingConformanceTest``)."""

import io
import json
import re
import time
from typing import NamedTuple

import anyio
import httpx2
import pytest
from aisolate import Passage, Stage
from aisolate.build import Handler
from aisolate_runtime import borrowed
from aisolate_runtime.config import BorrowedTool
from conftest import read_case
from support import (
    Answer,
    CappedLenders,
    LendingEntryStub,
    McpServerStub,
    assert_same,
    conformance_bearer,
    conformance_verifier,
    exact,
)

from aisolate_airlock import audit, jsonw
from aisolate_airlock.app import Settings, create_app
from aisolate_airlock.exchange import AgentLoop, Airlock
from aisolate_airlock.llm import Reply
from aisolate_airlock.mcp_client import ToolServer

pytestmark = pytest.mark.anyio

FILE = read_case("lending", "borrowing.json")
# The sentence that asks the model to answer from the evidence, as both airlocks send it
ANSWER_NOW = read_case("prompts", "airlock.json")["ANSWER_NOW"]
TOOL_SERVER_URL = "http://localhost:8081/mcp"
# The headers an HTTP client adds to any request it sends, its own framing, which no case names: httpx2 sends all five
FRAMING = {"host", "content-length", "user-agent", "connection", "accept-encoding"}
TRACEPARENT = re.compile("00-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}")
# A member an event or a line does not hold, which no value given in a case is
MISSING = object()


class Scripted:
    """The case's model: its replies in order, each after the time the case gives it when queued timed, and the moment
    it was first asked. Asked once more than scripted it raises, which ends the exchange in an error."""

    provider = "ollama"
    model = "granite4.1:8b"

    def __init__(self):
        self.replies: list[tuple[Reply, float]] = []
        self.calls: list[dict] = []
        self.first_asked: float | None = None

    def queue(self, replies: list[dict], timed: bool) -> int:
        """Queues the replies after any not yet given; how many there are."""
        for reply in replies:
            if "tool_call" in reply:
                call = reply["tool_call"]
                # The arguments as a model's JSON text, as the Java runner hands its model them
                given = Reply("", [{"function": {"name": call["name"], "arguments": jsonw.dumps(call["arguments"])}}],
                              100, 10)
            else:
                given = Reply(reply["answer"], [], 100, 10)
            self.replies.append((given, reply.get("after_ms", 0) / 1000 if timed else 0))
        return len(replies)

    async def chat(self, messages, tools=None, schema=None, airlock="none", version="none"):
        self.calls.append({"messages": [dict(m) for m in messages], "tools": tools})
        if self.first_asked is None:
            self.first_asked = time.monotonic()
        reply, after = self.replies.pop(0)
        await anyio.sleep(after)
        return reply


class Handbook:
    """The version's context-preparation handler of a case with a ``passage``: it adds that one passage."""

    def __init__(self, passage: dict):
        self.passage = passage

    def prepare(self, exchange, aisolate):
        p = self.passage
        exchange.add_evidence(p["source"], [Passage(p["title"], p["section"], p["body"])])


class Asked(NamedTuple):
    """One question asked, or one request at the door: its answer, the model's calls it took and when it was sent."""

    response: httpx2.Response
    calls_from: int
    calls_to: int
    sent: float


@pytest.mark.parametrize("case", FILE["cases"], ids=[c["id"] for c in FILE["cases"]])
async def test_given_a_case_when_the_person_asks_then_the_pod_borrows_offers_and_records_as_pinned(case, tmp_path):
    # Arrange: a pod of the case's own, its borrowed.json the case's
    step, expect = case["id"], case["expect"]
    _lend(tmp_path, case["borrowed"] if "borrowed" in case else FILE["borrowed"])
    entries = _entries(case)
    lenders = CappedLenders(str(tmp_path), entries.transport,
                            case["call_timeout_ms"] / 1000 if "call_timeout_ms" in case else None)
    model = Scripted()
    replies = model.queue(case["model"], timed=True)
    out = io.StringIO()
    audit_log = audit.AuditLog(audit.AuditSink(None, None, None, 0, True), out=out)
    handlers = ([Handler("Handbook", Stage.CONTEXT_PREPARATOR, 1, None, Handbook(case["passage"]))]
                if "passage" in case else [])
    agent = AgentLoop(model, _tool_server(case), handlers, audit_log, case.get("max_duration_ms", 480_000) / 1000,
                      lenders=lenders)
    app = create_app(_airlock(case), agent, conformance_verifier(FILE["token"]), audit_log,
                     Settings("http://aisolate.localhost", FILE["token"]["issuer"]))
    bearer = conformance_bearer(case.get("claims", FILE["person"]), FILE["token"])

    async with app.router.lifespan_context(app), httpx2.AsyncClient(
            transport=httpx2.ASGITransport(app=app), base_url="http://airlock") as client:

        # Act
        asked = []
        for exchange in range(case.get("exchanges", 1)):
            if exchange > 0 and "borrowed_between" in case:
                _lend(tmp_path, case["borrowed_between"])
            calls_before, sent = len(model.calls), time.monotonic()
            response = await (_door(client, case["door"], bearer) if "door" in case
                              else _chat(client, case, "text/event-stream", bearer))
            asked.append(Asked(response, calls_before, len(model.calls), sent))

        # Assert: the model was asked once per scripted reply, and never more
        assert len(model.calls) == replies, f"{step}: the model's replies, each asked"
        written = out.getvalue().splitlines()
        if "line" in expect and expect["line"] is None:
            assert written == [], f"{step}: no line"
        elif "line" in expect:
            assert len(written) == len(asked), f"{step}: one line per exchange"
        last_line = exact(written[-1]) if written else None
        if "first" in expect:
            _assert_exchange(f"{step} first exchange", expect["first"], asked[0], exact(written[0]), model)
        _assert_exchange(step, expect, asked[-1], last_line, model)
        _assert_absent(step, expect.get("absent", MISSING), asked, written)
        if "requests" in expect:
            _assert_requests(step, entries, expect["requests"], bearer, "" if last_line is None else last_line["trace_id"])
        if "borrowed_reads" in expect:
            assert lenders.reads == expect["borrowed_reads"], f"{step}: borrowed.json read"
        if "document" in expect:
            # The same question once more, its answer as one document: nothing of the first exchange is kept, so the
            # second is answered alike
            model.queue(case["model"], timed=False)
            calls_before = len(model.calls)
            answered = await _chat(client, case, "application/json", bearer)
            assert len(model.calls) - calls_before == replies, f"{step}: the model's replies, each asked again"
            _assert_document(step, answered, expect["document"])


def _assert_exchange(step: str, expect: dict, asked: Asked, line: dict | None, model: Scripted) -> None:
    """What one exchange pins: the answer, the stream, the model's calls and the line."""
    response = asked.response
    assert response.status_code == expect.get("status", 200), f"{step}: status, {response.text}"
    calls = model.calls[asked.calls_from:asked.calls_to]
    events = _events(response)
    for event in events:
        assert sorted(event) == sorted(FILE["event_keys"][event["type"]]), f"{step}: the keys of an event, {event}"
    if "events" in expect:
        _assert_events(step, events, expect["events"])
    if "answer" in expect:
        [done] = [event for event in events if event["type"] == "done"]
        assert done["answer"] == expect["answer"], f"{step}: answer"
    if "offered" in expect:
        assert [tool["name"] for tool in calls[0]["tools"] or []] == expect["offered"], f"{step}: offered"
    if "described" in expect:
        _assert_described(step, calls[0]["tools"] or [], expect["described"])
    if "told" in expect:
        _assert_told(step, _told(calls), expect["told"])
    if expect.get("asked_to_answer"):
        last = calls[-1]
        assert not last["tools"], f"{step}: no tool to call"
        user = [message for message in last["messages"] if message["role"] == "user"][-1]
        assert user["content"].startswith(ANSWER_NOW), f"{step}: asked to answer from the evidence"
    if "opened_within_ms" in expect:
        assert model.first_asked is not None, f"{step}: the model asked"
        assert model.first_asked - asked.sent < expect["opened_within_ms"] / 1000, f"{step}: from the question on"
    if "door_tools" in expect:
        names = [tool["name"] for tool in exact(response.text)["result"]["tools"]]
        assert names == expect["door_tools"], f"{step}: the door's tools"
    if expect.get("line") is not None:
        _assert_line(step, line, expect["line"])


def _assert_absent(step: str, absent, asked: list[Asked], written: list[str]) -> None:
    """Each text the case names absent is in no event of any exchange and no line: a lender's text the pod refused goes
    nowhere. Each is looked for as sent, so a text that JSON escapes would be found nowhere whatever the pod did."""
    if absent is MISSING:
        return
    # A case that names its texts otherwise checks nothing: refused, not skipped
    assert isinstance(absent, list) and absent, f"{step}: absent is an array of texts, {absent}"
    # The lines are what the pod wrote, so an absence there is one
    assert written, f"{step}: a line, which the pod writes"
    for marker in absent:
        assert isinstance(marker, str), f"{step}: absent holds texts, {marker}"
        # The events and the lines are JSON: a text JSON escapes would be in neither as written
        assert jsonw.dumps(marker) == f'"{marker}"', f"{step}: {marker} is written as it is in JSON"
        assert not any(marker in exchange.response.text for exchange in asked), f"{step}: {marker} in an event"
        assert not any(marker in line for line in written), f"{step}: {marker} on a line"


def _assert_events(step: str, events: list[dict], expected: list[dict]) -> None:
    """The stream's events in order, each by its type and the fields the case gives, as values in any key order."""
    assert [e["type"] for e in events] == [e["type"] for e in expected], f"{step}: the events, {events}"
    for at, (event, wanted) in enumerate(zip(events, expected)):
        for name, value in wanted.items():
            assert_same(f"{step}: event {at} {name}", event.get(name, MISSING), value, False)


def _assert_described(step: str, offered: list[dict], described: dict) -> None:
    """What the model was offered under a name: its description and, when given, its schema."""
    for name, wanted in described.items():
        tool = next((tool for tool in offered if tool["name"] == name), None)
        assert tool is not None, f"{step}: not offered: {name}"
        assert tool["description"] == wanted["description"], f"{step}: description of {name}"
        if "inputSchema" in wanted:
            assert_same(f"{step}: schema of {name}", exact(tool["input_schema"]), wanted["inputSchema"], False)


def _told(calls: list[dict]) -> list[str]:
    """Each tool result the model was given, in order, once each: every call of one round of tools carries the results
    of the calls before it, and a round starts with none."""
    told: list[str] = []
    before: list[str] = []
    for call in calls:
        results = [message["content"] for message in call["messages"] if message["role"] == "tool"]
        told += results[len(before):] if results[:len(before)] == before else results
        before = results
    return told


def _assert_told(step: str, told: list[str], expected: list) -> None:
    """Each call's result as the model read it: exact, by its start, or not compared (null)."""
    assert len(told) == len(expected), f"{step}: the results the model read, {told}"
    for at, (result, wanted) in enumerate(zip(told, expected)):
        if isinstance(wanted, str):
            assert result == wanted, f"{step}: result {at}"
        elif wanted is not None:
            assert result.startswith(wanted["starts_with"]), f"{step}: result {at}"


def _assert_line(step: str, line: dict | None, expected: dict) -> None:
    """The line's fields the case gives, as values in wire order; ``unavailable``, which a line holds only when something
    was, absent when the case gives none."""
    assert line is not None, f"{step}: the line"
    for name, value in expected.items():
        assert_same(f"{step}: line {name}", line.get(name, MISSING), value, True)
    if "unavailable" not in expected:
        assert "unavailable" not in line, f"{step}: the line names nothing unavailable"


def _assert_document(step: str, answered: httpx2.Response, expected: dict) -> None:
    """The answer document, every member compared as a value in wire order but ``trace_id``, which it must hold."""
    assert answered.status_code == 200, f"{step}: the document's status, {answered.text}"
    document = exact(answered.text)
    assert "trace_id" in document, f"{step}: the document's trace_id"
    del document["trace_id"]
    assert_same(f"{step}: the document", document, expected, True)


def _assert_requests(step: str, entries: LendingEntryStub, expected: dict, bearer: str, trace_id: str) -> None:
    """Every request each lending entry received, in order, as the case gives it; none at an airlock it does not name,
    and none anywhere else. A ``<traceparent>`` is of the exchange's trace, the line's: the lists all sent under one
    span, each call under one of its own."""
    assert all(r.lending_airlock is not None for r in entries.received()), f"{step}: a request to no lending's host"
    listed, called = [], []
    for airlock in FILE["lenders"]:
        received = entries.received(airlock)
        wanted = expected.get(airlock, [])
        assert [r.method for r in received] == [w["method"] for w in wanted], f"{step}: {airlock} received"
        for at, (request, actual) in enumerate(zip(wanted, received)):
            which = f"{step}: {airlock} request {at}"
            if "url" in request:
                assert actual.url == request["url"], f"{which}: url"
            if "body" in request:
                assert actual.body.decode("utf-8") == request["body"], f"{which}: body"
            if "headers" in request:
                traceparent = _assert_headers(which, actual, request["headers"], bearer, _secret_of(airlock))
                if traceparent is not None:
                    match = TRACEPARENT.fullmatch(traceparent)
                    assert match is not None, f"{which}: a W3C traceparent, {traceparent}"
                    assert match[1] == trace_id, f"{which}: its trace"
                    (listed if actual.method == "tools/list" else called).append(traceparent)
    assert len(set(listed)) < 2, f"{step}: the lists' one span"
    assert not set(called) & set(listed), f"{step}: each call's own span"


def _assert_headers(step: str, actual, headers: dict, bearer: str, secret: str) -> str | None:
    """The headers the case gives, each with its one value, and no other but the HTTP client's framing; the
    ``<traceparent>`` sent, None when the case pins none."""
    traceparent = None
    for name, wanted in headers.items():
        values = actual.headers.get_list(name)
        if wanted == "<traceparent>":
            assert len(values) == 1, f"{step}: {name}"
            traceparent = values[0]
            continue
        assert values == [wanted.replace("<token>", bearer).replace("<secret>", secret)], f"{step}: {name}"
    named = FRAMING | {name.lower() for name in headers}
    assert {name.lower() for name in actual.headers} <= named, f"{step}: no other header, {actual.headers}"
    return traceparent


def _secret_of(airlock: str) -> str:
    """The lending's secret, as the file's borrowed.json holds it."""
    return next(lending["secret"] for lending in json.loads(FILE["borrowed"])["from"] if lending["airlock"] == airlock)


def _events(response: httpx2.Response) -> list[dict]:
    """The events of a stream, in order, read with exact decimals; none for an answer that is no stream."""
    if not response.headers.get("content-type", "").startswith("text/event-stream"):
        return []
    return [exact(line[len("data:"):]) for line in response.text.splitlines() if line.startswith("data:")]


def _airlock(case: dict) -> Airlock:
    """The file's version, with the case's testers (a draft) or tools in the place of its own: the names that hold a
    slash borrowed, the others its own, as ``version_of`` maps them."""
    v = FILE["version"]
    tools = case.get("tools", v["tools"])
    return Airlock(space=v["space"], id=v["airlock"], version=v["version"], revision=v["revision"],
                   model=Scripted.provider, roles=tuple(v["roles"]), callers=tuple(v["callers"]),
                   tools=tuple(t for t in tools if not BorrowedTool.is_borrowed(t)),
                   borrowed=tuple(b for b in map(BorrowedTool.parse, tools) if b is not None), data_sources=(),
                   system_prompt="", tool_callers=tuple(v["toolCallers"]),
                   context_preparators=("Handbook",) if "passage" in case else (),
                   testers=tuple(case["testers"]) if "testers" in case else None)


def _tool_server(case: dict) -> ToolServer:
    """The version's MCP server, as door/door.json's runner plays it, its lists answered after the case's
    ``tool_server_lists_after_ms``."""
    stub = McpServerStub(FILE["tool_server"]["tools"], FILE["tool_server"]["answers"], None)
    lists_after = case.get("tool_server_lists_after_ms", 0) / 1000

    async def answer(request: httpx2.Request) -> httpx2.Response:
        await request.aread()
        if lists_after and json.loads(request.content).get("method") == "tools/list":
            await anyio.sleep(lists_after)
        return await stub.transport.handle_async_request(request)

    return ToolServer(TOOL_SERVER_URL, transport=httpx2.MockTransport(answer))


def _entries(case: dict) -> LendingEntryStub:
    """A player of each lending entry the file's borrowed.json names, at its address: its list and each of its tools
    answered as the file's ``lenders`` say, the case's laid over them."""
    entries = LendingEntryStub()
    for lending in json.loads(FILE["borrowed"])["from"]:
        airlock = lending["airlock"]
        entries.lender(lending["space"], airlock, lending["version"])
        shared, laid = FILE["lenders"].get(airlock, {}), case.get("lenders", {}).get(airlock, {})
        entries.answer_list(airlock, _answer(laid.get("list", shared.get("list"))))
        for tool, answer in {**shared.get("calls", {}), **laid.get("calls", {})}.items():
            entries.answer_call(airlock, tool, _answer(answer))
    return entries


def _answer(answer: dict) -> Answer:
    """A lending entry's answer as the file writes it. A connector's ``server_result``, its tool server's result, is
    never read: the Java runner checks the answer against it, and no lending entry sends it."""
    if "result" in answer:
        return Answer.result(jsonw.dumps(answer["result"]))
    if "error" in answer:
        return Answer.error(answer["error"]["code"], answer["error"]["message"])
    if answer.get("silent"):
        return Answer.silence()
    if "body" in answer:
        return Answer.body(answer["status"], answer.get("content_type"), answer["body"])
    return Answer.status(answer["status"])


def _lend(directory, text: str | None) -> None:
    """The text as the directory's borrowed.json, or none for None, as the kubelet swaps the Secret's file."""
    file = directory / borrowed.FILE
    if text is None:
        file.unlink(missing_ok=True)
    else:
        file.write_text(text, encoding="utf-8")


def _version_path() -> str:
    v = FILE["version"]
    return f"/v1/spaces/{v['space']}/airlocks/{v['airlock']}/versions/{v['version']}"


async def _chat(client: httpx2.AsyncClient, case: dict, accept: str, bearer: str) -> httpx2.Response:
    question = case.get("question", FILE["question"])
    return await client.post(f"{_version_path()}/chat", content=jsonw.dumps({"message": question}).encode("utf-8"),
                             headers={"Content-Type": "application/json", "Accept": accept,
                                      "Authorization": f"Bearer {bearer}"})


async def _door(client: httpx2.AsyncClient, body: str, bearer: str) -> httpx2.Response:
    return await client.post(f"{_version_path()}/mcp", content=body.encode("utf-8"),
                             headers={"Content-Type": "application/json",
                                      "Accept": "application/json, text/event-stream",
                                      "Authorization": f"Bearer {bearer}"})
