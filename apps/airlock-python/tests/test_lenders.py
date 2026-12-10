"""The borrowing pod's client of the lending entries, as Java's ``HttpLendersTest`` has it: where a request goes, what
it carries, what each answer comes to, and what never leaves in clear. Driven through support's ``LendingEntryStub``,
the transport the client is given, which receives each request as it leaves the client, its URL the lending pod's
address; a refused connection and a name that does not resolve over real sockets. Also the error words of a borrowed
call, as Java's ``ToolCallFailedExceptionTest`` has them."""

import contextlib
import itertools
import json
import logging
import socket
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import NamedTuple

import httpx2
import pytest
from aisolate_runtime import borrowed
from aisolate_runtime.borrowed import Entry
from opentelemetry import baggage, context, trace
from opentelemetry.trace import NonRecordingSpan, SpanContext, TraceFlags, TraceState
from support import Answer, LendingEntryStub, Received

from aisolate_airlock import mcp_client
from aisolate_airlock.lenders import Lenders, Listed, ListFailed, NotLent, Unreachable
from aisolate_airlock.mcp_client import ToolCallFailedException, ToolSpec

pytestmark = pytest.mark.anyio

# The person's token, as the pod's exchange holds it
TOKEN = "eyJhbGciOiJSUzI1NiJ9.a-persons-token.signature"
# The lendings' secrets: the base64url of 'borrowing conformance secret #01' and '#02', no credentials, as
# lending/borrowed-file.json has them
HR_SECRET = "Ym9ycm93aW5nIGNvbmZvcm1hbmNlIHNlY3JldCAjMDE"
BUDGET_SECRET = "Ym9ycm93aW5nIGNvbmZvcm1hbmNlIHNlY3JldCAjMDI"
HR_CONTRACTS = Entry("hr-acme", "hr-contracts", "v2", borrowed.AIRLOCK,
                     borrowed.address("hr-acme", "hr-contracts", "v2"), HR_SECRET, ("read_headcount", "read_salaries"))
BUDGET = Entry("finance", "budget", "v3", borrowed.AIRLOCK, borrowed.address("finance", "budget", "v3"), BUDGET_SECRET,
               ("read_budget",))
# hr-contracts at a name no resolver knows (RFC 6761 keeps .invalid for that): reached only by the pod's own client
HR_CONTRACTS_UNRESOLVED = Entry("hr-acme", "hr-contracts", "v2", borrowed.AIRLOCK,
                                "http://hr-acme-hr-contracts-v2-airlock.invalid:8082/lending/mcp", HR_SECRET,
                                ("read_headcount",))

HEADCOUNT_SCHEMA = '{"type":"object","properties":{"department":{"type":"string"}}}'
HEADCOUNT_LIST = ('{"tools":[{"name":"read_headcount","description":"Headcount by department","inputSchema":'
                  + HEADCOUNT_SCHEMA + "}]}")
READ_HEADCOUNT = ToolSpec("read_headcount", "Headcount by department", HEADCOUNT_SCHEMA)
EVIDENCE = ('{"entity":"hr.headcount","columns":["department","headcount"],'
            '"rows":[{"department":"Finance","headcount":12}],"row_count":1}')
NOT_FOUND = '{"status":404,"title":"Not Found"}'
TRACE_ID, SPAN_ID = 0x4BF92F3577B34DA6A3CE929D0E0E4736, 0x00F067AA0BA902B7
TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
# Each request's own headers, and those httpx2 adds to any request it sends (host, content-length, user-agent,
# accept-encoding, connection), the framing the borrowing cases allow
HEADERS_OF_A_REQUEST = ["authorization", "aisolate-lending", "aisolate-borrowing-version", "content-type", "accept",
                        "mcp-protocol-version", "traceparent", "tracestate", "host", "content-length", "user-agent",
                        "accept-encoding", "connection"]

# Where a row's request goes: the stub, as each lending pod's address; a port nothing listens on; a name that does not
# resolve, by the pod's own client
THE_ENTRY, A_REFUSED_PORT, A_NAME_THAT_DOES_NOT_RESOLVE = "the entry", "a refused port", "a name that does not resolve"


class Returned(NamedTuple):
    """A call that returned that text."""

    text: str


class Thrown(NamedTuple):
    """A call that failed with that word and that sentence for the model."""

    error: str
    sentence: str
    data_unreadable: bool


def _result(text: str, is_error: bool = False, more: str = "") -> str:
    """An MCP result with that first text; ``more`` is JSON members added after isError."""
    return ('{"content":[{"type":"text","text":' + json.dumps(text) + '}],"isError":' + json.dumps(is_error) + more
            + "}")


def _stream(message: str) -> str:
    """An event stream holding that one message."""
    return f"event: message\ndata: {message}\n\n"


NOT_LENT = Thrown(mcp_client.NOT_LENT, mcp_client.NO_LONGER_LENT, True)
LENDER_UNREACHABLE = Thrown(mcp_client.LENDER_UNREACHABLE, mcp_client.LENDER_UNREACHABLE_SENTENCE, True)
LENDER_FAILED = Thrown(mcp_client.FAILED, mcp_client.LENDER_FAILED, False)

# Decision 2: what a lending's list answers, and what it comes to. A client's first request has the id 1.
LIST_ROWS = [
    pytest.param(THE_ENTRY, Answer.result(HEADCOUNT_LIST), Listed((READ_HEADCOUNT,)), id="200 with tools"),
    pytest.param(THE_ENTRY, Answer.result('{"tools":[]}'), Listed(()), id="200 with tools: []"),
    pytest.param(THE_ENTRY, Answer.body(404, "application/problem+json", NOT_FOUND), NotLent(), id="404"),
    pytest.param(THE_ENTRY, Answer.status(401), ListFailed(), id="401"),
    pytest.param(THE_ENTRY, Answer.status(500), ListFailed(), id="500"),
    pytest.param(THE_ENTRY, Answer.body(200, "application/json", "{}"), ListFailed(), id="200 {}"),
    pytest.param(THE_ENTRY, Answer.body(200, "text/plain", "tools: read_headcount"), ListFailed(), id="200, not JSON"),
    pytest.param(THE_ENTRY, Answer.body(200, "application/json",
                                        '{"jsonrpc":"2.0","id":1,"result":{"tools":[]},"seen":NaN}'),
                 ListFailed(), id="200, NaN, which the Java reader refuses"),
    pytest.param(THE_ENTRY, Answer.error(-32603, "the tool server could not be reached"), ListFailed(),
                 id="a JSON-RPC error"),
    pytest.param(THE_ENTRY, Answer.result('{"tools":[{"description":"Headcount by department"}]}'), ListFailed(),
                 id="a tool with no name"),
    pytest.param(THE_ENTRY, Answer.result('{"tools":["read_headcount"]}'), ListFailed(), id="a tool that is no object"),
    pytest.param(THE_ENTRY, Answer.result('{"tools":[{"name":"read_headcount","description":7,"inputSchema":null}]}'),
                 Listed((ToolSpec("read_headcount", "", "{}"),)), id="a tool with no description and no schema"),
    pytest.param(THE_ENTRY, Answer.event_stream(HEADCOUNT_LIST), Listed((READ_HEADCOUNT,)),
                 id="an event stream with the result"),
    pytest.param(THE_ENTRY, Answer.body(200, "text/event-stream",
                                        _stream('{"jsonrpc":"2.0","id":2,"result":' + HEADCOUNT_LIST + "}")),
                 ListFailed(), id="an event stream answering another request"),
    pytest.param(THE_ENTRY, Answer.body(200, "text/event-stream",
                                        _stream('{"jsonrpc":"2.0","id":1.0,"result":' + HEADCOUNT_LIST + "}")),
                 ListFailed(), id="an event stream answering id 1.0, no whole number"),
    pytest.param(THE_ENTRY, Answer.body(200, "text/event-stream",
                                        _stream('{"jsonrpc":"2.0","id":true,"result":' + HEADCOUNT_LIST + "}")),
                 ListFailed(), id="an event stream answering id true, which Python takes for 1"),
    pytest.param(THE_ENTRY, Answer.cut_off(), Unreachable(), id="an answer cut off"),
    pytest.param(A_REFUSED_PORT, None, Unreachable(), id="a refused port"),
    pytest.param(A_NAME_THAT_DOES_NOT_RESOLVE, None, Unreachable(), id="a name that does not resolve"),
]

# Decision 4: what a call is answered, and what it comes to
CALL_ROWS = [
    pytest.param(THE_ENTRY, Answer.result(_result(EVIDENCE)), Returned(EVIDENCE), id="200, a result"),
    pytest.param(THE_ENTRY, Answer.result(_result("full_name,gross_salary")), Returned("full_name,gross_salary"),
                 id="200, a result whose text is no evidence: the exchange's to read"),
    pytest.param(THE_ENTRY, Answer.result('{"content":[]}'), Returned(""), id="200, a result with no content"),
    pytest.param(THE_ENTRY, Answer.event_stream(_result(EVIDENCE)), Returned(EVIDENCE),
                 id="an event stream with the result"),
    pytest.param(THE_ENTRY, Answer.result(_result("the data source refused the login", True,
                                                  ',"_meta":{"error":"login_refused","data_source":"hr"}')),
                 Thrown(mcp_client.FAILED, "the data source refused the login", False),
                 id="200, a result with isError, its _meta not read"),
    pytest.param(THE_ENTRY, Answer.error(-32602, "Unknown tool: read_headcount"), NOT_LENT, id="200, -32602"),
    pytest.param(THE_ENTRY, Answer.body(404, "application/problem+json", NOT_FOUND), NOT_LENT, id="404"),
    pytest.param(THE_ENTRY, Answer.error(-32000, "Tool call limit reached: 30 calls per minute"),
                 Thrown(mcp_client.LIMIT, "Tool call limit reached: 30 calls per minute", False),
                 id="200, -32000, the limit of 30"),
    pytest.param(THE_ENTRY, Answer.error(-32000, "Tool call limit reached: 1234567 calls per minute"), LENDER_FAILED,
                 id="200, -32000, a limit of 7 digits"),
    pytest.param(THE_ENTRY, Answer.error(-32000, "Tool call limit reached: 30 calls per minute, try later"),
                 LENDER_FAILED, id="200, -32000, another message"),
    pytest.param(THE_ENTRY, Answer.error(-32000, "Tool call limit reached: 30 calls per minute\n"), LENDER_FAILED,
                 id="200, -32000, the limit's message and a line break"),
    pytest.param(THE_ENTRY, Answer.error(-32000, "Tool call limit reached: ٣٠ calls per minute"),
                 LENDER_FAILED, id="200, -32000, a limit in digits that are not 0 to 9"),
    pytest.param(THE_ENTRY, Answer.silence(), LENDER_UNREACHABLE, id="no answer within the timeout"),
    pytest.param(THE_ENTRY, Answer.cut_off(), LENDER_UNREACHABLE, id="an answer cut off"),
    pytest.param(A_REFUSED_PORT, None, LENDER_UNREACHABLE, id="a refused connection"),
    pytest.param(A_NAME_THAT_DOES_NOT_RESOLVE, None, LENDER_UNREACHABLE, id="a name that does not resolve"),
    pytest.param(THE_ENTRY, Answer.status(500), LENDER_FAILED, id="500"),
    pytest.param(THE_ENTRY, Answer.status(401), LENDER_FAILED, id="401"),
    pytest.param(THE_ENTRY, Answer.error(-32603, "the tool server could not be reached"), LENDER_FAILED,
                 id="200, -32603"),
    pytest.param(THE_ENTRY, Answer.body(200, "application/json",
                                        '{"jsonrpc":"2.0","id":1,"error":{"code":-32602.0,"message":"Unknown tool"}}'),
                 LENDER_FAILED, id="200, a code of -32602.0, no whole number"),
    pytest.param(THE_ENTRY, Answer.body(200, "application/json", "{}"), LENDER_FAILED, id="200 {}"),
    pytest.param(THE_ENTRY, Answer.body(200, "text/plain", "full_name,gross_salary\nEric Lindholm,78000"),
                 LENDER_FAILED, id="200, not JSON"),
    pytest.param(THE_ENTRY, Answer.body(200, "text/event-stream",
                                        _stream('{"jsonrpc":"2.0","id":2,"result":' + _result(EVIDENCE) + "}")),
                 LENDER_FAILED, id="an event stream answering another request"),
]


@pytest.fixture
def stub():
    return LendingEntryStub().lender("hr-acme", "hr-contracts", "v2").lender("finance", "budget", "v3")


@pytest.fixture
def lenders(stub, tmp_path):
    return Lenders(str(tmp_path), transport=stub.transport)


@contextlib.contextmanager
def _current(trace_state: TraceState | None = None, person: str | None = None):
    """A span current while the block runs, with that trace state, and that person in the baggage when given."""
    span = NonRecordingSpan(SpanContext(TRACE_ID, SPAN_ID, is_remote=False, trace_flags=TraceFlags(TraceFlags.SAMPLED),
                                        trace_state=trace_state))
    current = trace.set_span_in_context(span)
    if person is not None:
        current = baggage.set_baggage("person", person, context=current)
    token = context.attach(current)
    try:
        yield
    finally:
        context.detach(token)


def _refused_port() -> int:
    """A port of this host nothing listens on."""
    with socket.socket() as listening:
        listening.bind(("127.0.0.1", 0))
        return listening.getsockname()[1]


def _lenders_reaching(reach: str, stub: LendingEntryStub, directory) -> Lenders:
    if reach == THE_ENTRY:
        return Lenders(str(directory), transport=stub.transport)
    if reach == A_REFUSED_PORT:
        # Every request through a proxy at a port nothing listens on: refused before anything is sent
        return Lenders(str(directory), transport=httpx2.AsyncHTTPTransport(proxy=f"http://127.0.0.1:{_refused_port()}"))
    return Lenders(str(directory))


def _entry_reached(reach: str) -> Entry:
    return HR_CONTRACTS_UNRESOLVED if reach == A_NAME_THAT_DOES_NOT_RESOLVE else HR_CONTRACTS


async def _called(lenders: Lenders, reach: str, answer: Answer | None) -> str:
    """The call a row makes; a silent entry is given less time than one that answers."""
    timeout = 0.3 if answer is not None and answer.kind == "silence" else 5.0
    return await lenders.call(_entry_reached(reach), "read_headcount", {}, TOKEN, "v1", timeout)


def _assert_the_headers_of_a_request(request: Received, secret: str, names: list[str]) -> None:
    assert sorted(request.headers.keys()) == sorted(names)
    assert all(len(request.headers.get_list(name)) == 1 for name in names)
    assert request.headers["authorization"] == f"Bearer {TOKEN}"
    assert request.headers["aisolate-lending"] == secret
    assert request.headers["aisolate-borrowing-version"] == "v1"
    assert request.headers["content-type"] == "application/json"
    assert request.headers["accept"] == "application/json, text/event-stream"
    assert request.headers["mcp-protocol-version"] == "2025-06-18"
    assert request.headers["traceparent"] == TRACEPARENT


async def test_given_two_lendings_when_listed_then_each_is_asked_once_at_its_address_with_the_three_headers(
        stub, lenders):
    # Arrange: the borrowed tools span current, with a trace state and the person's baggage, which stays in the pod
    stub.answer_list("hr-contracts", Answer.result(HEADCOUNT_LIST)).answer_list("budget", Answer.result('{"tools":[]}'))

    # Act
    with _current(TraceState([("vendor", "value")]), person="pat@acme.example"):
        listings = await lenders.list([HR_CONTRACTS, BUDGET], TOKEN, "v1", 3.0)

    # Assert: each lending pod at its own address, with its own secret, and nothing else sent; the ids the client's
    # counter from 1, in the order the lendings were given
    assert listings == {"hr-contracts": Listed((READ_HEADCOUNT,)), "budget": Listed(())}
    assert list(listings) == ["hr-contracts", "budget"]
    assert len(stub.received()) == 2
    [hr], [budget] = stub.received("hr-contracts"), stub.received("budget")
    assert hr.url == "http://hr-acme-hr-contracts-v2-airlock:8082/lending/mcp"
    assert budget.url == "http://finance-budget-v3-airlock:8082/lending/mcp"
    _assert_the_headers_of_a_request(hr, HR_SECRET, HEADERS_OF_A_REQUEST)
    _assert_the_headers_of_a_request(budget, BUDGET_SECRET, HEADERS_OF_A_REQUEST)
    assert hr.headers["tracestate"] == budget.headers["tracestate"] == "vendor=value"
    assert hr.body == b'{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}'
    assert budget.body == b'{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}'


async def test_given_one_lending_silent_when_listed_then_it_is_unreachable_when_the_budget_ends(stub, lenders):
    # Arrange
    stub.answer_list("hr-contracts", Answer.silence()).answer_list("budget", Answer.result(HEADCOUNT_LIST))
    started = time.monotonic()

    # Act
    listings = await lenders.list([HR_CONTRACTS, BUDGET], TOKEN, "v1", 0.3)

    # Assert: the silent one costs the budget and no more; the other is listed
    took = time.monotonic() - started
    assert listings == {"hr-contracts": Unreachable(), "budget": Listed((READ_HEADCOUNT,))}
    assert 0.3 <= took < 1.0


@pytest.mark.parametrize(("reach", "answer", "listing"), LIST_ROWS)
async def test_given_list_answers_when_listed_then_each_maps_as_decided_two(stub, tmp_path, reach, answer, listing):
    # Arrange
    if answer is not None:
        stub.answer_list("hr-contracts", answer)

    # Act
    listings = await _lenders_reaching(reach, stub, tmp_path).list([_entry_reached(reach)], TOKEN, "v1", 3.0)

    # Assert: by kind as well as by value, since three of the four kinds hold nothing
    assert listings == {"hr-contracts": listing}
    assert type(listings["hr-contracts"]) is type(listing)


async def test_given_a_call_when_sent_then_its_body_is_the_tool_and_arguments_without_meta(stub, lenders):
    # Arrange: the lending pod pins its own version; nothing of the borrowing pod's travels
    stub.answer_call("hr-contracts", "read_headcount", Answer.result(_result(EVIDENCE)))

    # Act
    with _current():
        text = await lenders.call(HR_CONTRACTS, "read_headcount", {"department": "Finance", "year": 2026}, TOKEN, "v1",
                                  20.0)

    # Assert: the arguments in the model's key order; no trace state, since the span has none
    assert text == EVIDENCE
    [call] = stub.received("hr-contracts")
    assert call.url == HR_CONTRACTS.url
    assert call.body == (b'{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"read_headcount",'
                         b'"arguments":{"department":"Finance","year":2026}}}')
    _assert_the_headers_of_a_request(call, HR_SECRET, [name for name in HEADERS_OF_A_REQUEST if name != "tracestate"])
    assert len(stub.received()) == 1


@pytest.mark.parametrize(("reach", "answer", "called"), CALL_ROWS)
async def test_given_call_answers_when_called_then_each_maps_to_the_word_and_sentence_of_decision_four(
        stub, tmp_path, reach, answer, called):
    # Arrange
    if answer is not None:
        stub.answer_call("hr-contracts", "read_headcount", answer)
    lenders = _lenders_reaching(reach, stub, tmp_path)

    # Act
    text, failed = None, None
    try:
        text = await _called(lenders, reach, answer)
    except ToolCallFailedException as thrown:
        failed = thrown

    # Assert: a failure carries no cause and no context, which could quote what was sent or answered
    if isinstance(called, Returned):
        assert failed is None
        assert text == called.text
    else:
        assert failed is not None
        assert (failed.error, str(failed), failed.data_source, failed.data_unreadable) == (
            called.error, called.sentence, None, called.data_unreadable)
        assert failed.__cause__ is None and failed.__context__ is None


@pytest.mark.parametrize("answer", [
    pytest.param(Answer.status(500), id="500"),
    pytest.param(Answer.status(503), id="503"),
    pytest.param(Answer.error(-32603, "the tool server could not be reached"), id="-32603"),
    pytest.param(Answer.cut_off(), id="an answer cut off"),
    pytest.param(Answer.silence(), id="no answer"),
])
async def test_given_a_failed_call_when_called_then_the_entry_received_it_once(stub, lenders, answer):
    # Arrange
    stub.answer_call("hr-contracts", "read_headcount", answer)

    # Act
    with pytest.raises(ToolCallFailedException):
        await lenders.call(HR_CONTRACTS, "read_headcount", {}, TOKEN, "v1", 0.5)

    # Assert: no retry, whatever the failure
    assert len(stub.received("hr-contracts")) == 1


async def test_given_little_time_left_when_called_then_the_timeout_is_what_was_given(stub, lenders):
    # Arrange
    stub.answer_call("hr-contracts", "read_headcount", Answer.silence())
    started = time.monotonic()

    # Act
    with pytest.raises(ToolCallFailedException) as failed:
        await lenders.call(HR_CONTRACTS, "read_headcount", {}, TOKEN, "v1", 0.2)

    # Assert
    took = time.monotonic() - started
    assert failed.value.error == mcp_client.LENDER_UNREACHABLE
    assert 0.2 <= took < 1.0


@pytest.mark.parametrize("asked", ["a list", "a call"])
@pytest.mark.parametrize("bearer", [pytest.param(None, id="no bearer"), pytest.param("", id="an empty bearer")])
async def test_given_no_bearer_when_listed_or_called_then_nothing_is_sent(stub, lenders, asked, bearer):
    # Arrange: an exchange with no authenticated person, which no list or call may be made for

    # Act
    with pytest.raises(RuntimeError) as refused:
        if asked == "a list":
            await lenders.list([HR_CONTRACTS], bearer, "v1", 3.0)
        else:
            await lenders.call(HR_CONTRACTS, "read_headcount", {}, bearer, "v1", 3.0)

    # Assert: a programming error, refused before anything leaves the pod
    assert type(refused.value) is RuntimeError
    assert stub.received() == []


async def test_given_any_failure_when_logged_then_neither_the_secret_nor_the_token_is_in_the_log(
        stub, tmp_path, caplog):
    # Arrange: every row of both tables, and answers that quote what the request carried
    caplog.set_level(logging.DEBUG)
    quoted = f"Bearer {TOKEN} {HR_SECRET}"
    quoting = [Answer.body(500, "text/plain", quoted), Answer.body(200, "text/plain", quoted),
               Answer.error(-32603, quoted), Answer.error(-32000, f"Tool call limit reached: {quoted}")]
    lenders = Lenders(str(tmp_path), transport=stub.transport)
    lines = []

    # Act
    for row in LIST_ROWS:
        reach, answer, _ = row.values
        if answer is not None:
            stub.answer_list("hr-contracts", answer)
        listing = (await _lenders_reaching(reach, stub, tmp_path).list([_entry_reached(reach)], TOKEN, "v1", 3.0))[
            "hr-contracts"]
        lines.append(_line("tools/list", _word_of(listing)))
    for answer in quoting:
        stub.answer_list("hr-contracts", answer)
        listing = (await lenders.list([HR_CONTRACTS], TOKEN, "v1", 3.0))["hr-contracts"]
        lines.append(_line("tools/list", _word_of(listing)))
    for row in CALL_ROWS:
        reach, answer, _ = row.values
        if answer is not None:
            stub.answer_call("hr-contracts", "read_headcount", answer)
        try:
            await _called(_lenders_reaching(reach, stub, tmp_path), reach, answer)
        except ToolCallFailedException as failed:
            lines.append(_line("tools/call", failed.error))
    for answer in quoting:
        stub.answer_call("hr-contracts", "read_headcount", answer)
        with pytest.raises(ToolCallFailedException) as failed:
            await lenders.call(HR_CONTRACTS, "read_headcount", {}, TOKEN, "v1", 3.0)
        lines.append(_line("tools/call", failed.value.error))

    # Assert: each failure is logged by its lending airlock, its method and its word, at WARNING, with no traceback, and
    # nothing the request carried is anywhere in the log
    assert TOKEN not in caplog.text and HR_SECRET not in caplog.text
    failures = [line for line in lines if line is not None]
    assert failures
    warnings = [record.getMessage() for record in caplog.records if record.levelno == logging.WARNING
                and record.name == "aisolate_airlock.lenders"]
    assert all(line in warnings for line in failures)
    assert all(record.exc_info is None for record in caplog.records)


def _line(method: str, word: str | None) -> str | None:
    """The log line a failure leaves; None for none."""
    return None if word is None else f"{method} of the lending airlock hr-contracts ended {word}"


def _word_of(listing) -> str | None:
    return {NotLent: mcp_client.NOT_LENT, Unreachable: mcp_client.LENDER_UNREACHABLE,
            ListFailed: mcp_client.FAILED}.get(type(listing))


def test_given_a_borrowed_file_under_the_directory_when_asked_twice_then_each_reads_the_file_as_it_is_then(tmp_path):
    # Arrange: the kubelet swaps the file under the running pod when a lending is made or withdrawn
    lenders = Lenders(str(tmp_path))
    file = tmp_path / borrowed.FILE
    file.write_text(_borrowed_file(HR_CONTRACTS, BUDGET), encoding="utf-8")
    first = lenders.borrowed()
    file.write_text(_borrowed_file(BUDGET), encoding="utf-8")

    # Act
    second = lenders.borrowed()

    # Assert
    assert first.lendings == (HR_CONTRACTS, BUDGET)
    assert second.lendings == (BUDGET,)


@pytest.mark.parametrize("directory", [None, "", "  "])
def test_given_no_lending_directory_when_asked_then_it_borrows_nothing(directory):
    # Arrange: a pod started by hand, given none
    lenders = Lenders(directory)

    # Act
    found = lenders.borrowed()

    # Assert
    assert found == borrowed.NOTHING


async def test_given_proxies_in_the_environment_when_listed_then_the_request_goes_to_the_address_itself(
        tmp_path, monkeypatch):
    # Arrange: the person's token goes to the lending pod's address alone, so no proxy the environment names may take
    # it elsewhere (Java sets NO_PROXY, since the JDK honours http.proxyHost; httpx2 reads HTTP_PROXY unless told
    # not to)
    with _recording_proxy() as (proxy, asked):
        for name in ("HTTP_PROXY", "http_proxy", "ALL_PROXY", "all_proxy"):
            monkeypatch.setenv(name, proxy)
        for name in ("NO_PROXY", "no_proxy"):
            monkeypatch.delenv(name, raising=False)

        # Act: the pod's own client, at a name that does not resolve, which a proxy would have resolved for it
        listings = await Lenders(str(tmp_path)).list([HR_CONTRACTS_UNRESOLVED], TOKEN, "v1", 3.0)

    # Assert
    assert listings == {"hr-contracts": Unreachable()}
    assert asked == []


async def test_given_a_redirect_when_listed_or_called_then_it_is_not_followed(stub, lenders):
    # Arrange: hr-contracts sends each request on to budget's address, which would receive hr-contracts' secret
    stub.answer_list("hr-contracts", Answer.redirect(BUDGET.url))
    stub.answer_call("hr-contracts", "read_headcount", Answer.redirect(BUDGET.url))

    # Act
    listings = await lenders.list([HR_CONTRACTS], TOKEN, "v1", 3.0)
    with pytest.raises(ToolCallFailedException) as failed:
        await lenders.call(HR_CONTRACTS, "read_headcount", {}, TOKEN, "v1", 3.0)

    # Assert: any other status, so failed; each request at hr-contracts' address alone
    assert type(listings["hr-contracts"]) is ListFailed
    assert (failed.value.error, str(failed.value)) == (mcp_client.FAILED, mcp_client.LENDER_FAILED)
    assert [request.lending_airlock for request in stub.received()] == ["hr-contracts", "hr-contracts"]


@pytest.mark.parametrize("asked", ["a list", "a call"])
@pytest.mark.parametrize(("bearer", "secret"), [
    pytest.param(f"{TOKEN}\r\nX-Injected: 1", HR_SECRET, id="a line break in the token"),
    pytest.param(f"{TOKEN}é", HR_SECRET, id="a character no header holds in the token"),
    pytest.param(TOKEN, f"{HR_SECRET}\r\nX-Injected: 1", id="a line break in the secret"),
])
async def test_given_a_header_value_no_request_can_hold_when_listed_or_called_then_the_failure_quotes_neither(
        stub, lenders, asked, bearer, secret):
    # Arrange: httpx2 refuses such a value by quoting it in its message, or, through a transport that sends no bytes,
    # does not refuse it at all
    lending = Entry(HR_CONTRACTS.space, HR_CONTRACTS.airlock, HR_CONTRACTS.version, HR_CONTRACTS.kind, HR_CONTRACTS.url,
                    secret, HR_CONTRACTS.tools)

    # Act
    with pytest.raises(RuntimeError) as refused:
        if asked == "a list":
            await lenders.list([lending], bearer, "v1", 3.0)
        else:
            await lenders.call(lending, "read_headcount", {}, bearer, "v1", 3.0)

    # Assert: a programming error, as the Java client's IllegalStateException
    assert type(refused.value) is RuntimeError
    for text in (str(refused.value), repr(refused.value)):
        assert TOKEN not in text and HR_SECRET not in text
    assert refused.value.__cause__ is None and refused.value.__context__ is None
    assert stub.received() == []


@pytest.mark.parametrize("left", [0.0, -1.0])
async def test_given_no_time_left_when_listed_or_called_then_nothing_is_sent_and_nothing_answers(stub, lenders, left):
    # Arrange: no answer can come within no time, so the token is not sent for none

    # Act
    listings = await lenders.list([HR_CONTRACTS, BUDGET], TOKEN, "v1", left)
    with pytest.raises(ToolCallFailedException) as failed:
        await lenders.call(HR_CONTRACTS, "read_headcount", {}, TOKEN, "v1", left)

    # Assert
    assert listings == {"hr-contracts": Unreachable(), "budget": Unreachable()}
    assert all(type(listing) is Unreachable for listing in listings.values())
    assert failed.value.error == mcp_client.LENDER_UNREACHABLE
    assert stub.received() == []


@pytest.mark.parametrize(("one", "other"), list(itertools.combinations(
    [Listed(()), NotLent(), Unreachable(), ListFailed(), ()], 2)))
def test_given_two_listings_of_different_kinds_when_compared_then_they_differ(one, other):
    # Arrange: three of the four kinds hold nothing, so as plain tuples they would all equal () and each other, and a
    # test or an exchange that compared one with == would take one outcome for another

    # Act
    equal, unequal = one == other, one != other

    # Assert
    assert (equal, unequal) == (False, True)


@pytest.mark.parametrize(("word", "data_unreadable"), [
    ("login_refused", True), ("unreachable", True), ("failed", False), ("not_lent", True),
    ("lender_unreachable", True), ("limit", False)])
def test_given_an_error_word_when_a_borrowed_failure_is_made_then_it_keeps_the_word_and_tells_if_the_data_was_read(
        word, data_unreadable):
    # Arrange: a source not reached, or withdrawn, is data the person should hear could not be read, not "I don't know"

    # Act
    failed = ToolCallFailedException.borrowed("a sentence", word)

    # Assert
    assert (failed.error, str(failed), failed.data_source, failed.data_unreadable) == (
        word, "a sentence", None, data_unreadable)
    assert failed.__cause__ is None


@pytest.mark.parametrize("word", [None, "", "disk_on_fire", "Not_Lent"])
def test_given_any_other_word_when_a_borrowed_failure_is_made_then_it_is_refused(word):
    # Arrange: a word no reader of the line knows would be recorded as written

    # Act, Assert
    with pytest.raises(ValueError):
        ToolCallFailedException.borrowed("a sentence", word)


@pytest.mark.parametrize("word", ["not_lent", "lender_unreachable", "limit"])
def test_given_a_borrowing_pods_word_when_a_tool_server_sends_it_then_it_reads_as_failed(word):
    # Arrange: the new words come from the borrowing pod alone, never from a tool server's _meta

    # Act
    failed = ToolCallFailedException("its text", word, None)

    # Assert
    assert mcp_client.category_of(word) == "failed"
    assert failed.error == "failed"


def _borrowed_file(*lendings: Entry) -> str:
    """borrowed.json as the controller writes it for these lendings."""
    return json.dumps({"from": [{"space": lending.space, "airlock": lending.airlock, "version": lending.version,
                                 "kind": lending.kind, "url": lending.url, "secret": lending.secret,
                                 "tools": list(lending.tools)} for lending in lendings]})


@contextlib.contextmanager
def _recording_proxy():
    """An HTTP server on this host that records the request line of every request it receives, of any method, and
    answers 502; its URL and what it recorded."""
    asked: list[str] = []

    class Handler(BaseHTTPRequestHandler):
        def _record(self):
            asked.append(self.requestline)
            self.send_response(502)
            self.send_header("Content-Length", "0")
            self.end_headers()

        do_GET = do_POST = do_CONNECT = _record

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        yield f"http://127.0.0.1:{server.server_port}", asked
    finally:
        server.shutdown()
        server.server_close()
