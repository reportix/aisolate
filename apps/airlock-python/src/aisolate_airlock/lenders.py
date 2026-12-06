"""The lending entries a version's airlock borrows from, as one exchange sees them (Java ``Lenders`` and
``HttpLenders``): plain JSON-RPC over httpx2, since an exchange lists and calls addresses and secrets read a moment
before, under a hard budget, one request per method, with no handshake and no session (Decision 12). The answers come
to what Decisions 2 and 4 say, nothing more, and nothing is retried.

The person's bearer and the lending's secret go in the headers of a request to the entry's url alone, which
:mod:`aisolate_runtime.borrowed` took only as the address its own fields give: the client reads no proxy from the
environment and follows no redirect, so neither can send them anywhere else. They never reach a log line or an
exception's message: a failure is logged by its lending airlock, its method and its word, and becomes one of the fixed
sentences, raised with no cause and no context, since what httpx2 and the JSON reader raise may quote what they were
given."""

from __future__ import annotations

import contextlib
import itertools
import json
import logging
import re
from collections.abc import Sequence
from dataclasses import dataclass, field
from typing import NamedTuple

import anyio
import httpx2
from aisolate_runtime import borrowed as borrowed_file
from aisolate_runtime.borrowed import Borrowed, Entry

from aisolate_airlock import jsonw, mcp_client, tracing
from aisolate_airlock.mcp_client import ToolCallFailedException, ToolSpec

log = logging.getLogger("aisolate_airlock.lenders")

# The longest a connection may take to open, in seconds: 3, the most a list is ever given. A list or a call given less
# still ends at its own budget, which the wait for its answer holds to.
CONNECT_TIMEOUT = 3.0

_LIST, _CALL = "tools/list", "tools/call"

# The lending entry's limit, word for word: any other -32000 is a failure, never the limit. [0-9], not \d, which takes
# every script's digits.
_LIMIT_REACHED = re.compile("Tool call limit reached: [0-9]{1,6} calls per minute")

# A header value httpx2 sends as it is given: visible ASCII, with spaces and tabs between. httpx2 refuses any other
# character by quoting the whole value, and through a transport that writes no bytes refuses none.
_HEADER_VALUE = re.compile(r"(?:[\x21-\x7e](?:[ \t]*[\x21-\x7e])*)?")


def _same_kind(self, other) -> bool:
    # Three of the four kinds hold nothing: as plain tuples they would all equal () and each other, and an outcome
    # compared with == would pass for another
    return type(other) is type(self) and tuple.__eq__(self, other)


def _other_kind(self, other) -> bool:
    return not _same_kind(self, other)


class Listed(NamedTuple):
    """The tools a lending's list holds, as it gives them; empty for a person the lending airlock does not admit, or a
    lending that lends nothing, which the borrowing pod cannot tell apart."""

    tools: tuple[ToolSpec, ...]

    __eq__, __ne__, __hash__ = _same_kind, _other_kind, tuple.__hash__


class NotLent(NamedTuple):
    """404: the lending pod holds no hash of the secret, so the lending is withdrawn or not made."""

    __eq__, __ne__, __hash__ = _same_kind, _other_kind, tuple.__hash__


class Unreachable(NamedTuple):
    """No answer within the budget, a refused connection, a name that does not resolve, an answer cut off."""

    __eq__, __ne__, __hash__ = _same_kind, _other_kind, tuple.__hash__


class ListFailed(NamedTuple):
    """Any other status, or a body that is no JSON-RPC result holding a tools array of named tools."""

    __eq__, __ne__, __hash__ = _same_kind, _other_kind, tuple.__hash__


Listing = Listed | NotLent | Unreachable | ListFailed
"""What a lending's ``tools/list`` came to; told apart by kind (``isinstance``, ``match``)."""

_NOT_LENT, _UNREACHABLE, _LIST_FAILED = NotLent(), Unreachable(), ListFailed()


@dataclass(frozen=True, slots=True)
class _Asking:
    """What every request of one list or one call carries besides the lending's own."""

    bearer: str = field(repr=False)
    """Left out of the repr, so that an object logged or in an exception's message does not carry it."""
    trace: dict[str, str]
    borrowing_version: str


class _Request(NamedTuple):
    """One request built and not yet sent: its JSON-RPC id, where it goes, its headers and its body."""

    id: int
    url: str
    headers: dict[str, str]
    content: bytes

    def __repr__(self) -> str:
        # Without the headers, which hold the bearer and the secret
        return f"_Request(id={self.id}, url={self.url!r})"


class Lenders:
    """The lending entries a version's airlock borrows from. Each list and each call is authorised as the person whose
    bearer it is given, with the W3C trace of the span current when it is asked; none of its callers sees, carries or
    names the secrets."""

    def __init__(self, directory: str | None, transport=None):
        """``directory`` is where the controller mounts borrowed.json (``AISOLATE_LENDING_DIR``), None or blank on a pod
        started by hand, which borrows nothing; ``transport`` a test's, else httpx2's own."""
        self._directory = directory
        self._transport = transport
        self._ids = itertools.count(1)

    def borrowed(self) -> Borrowed:
        """borrowed.json as it is now: read at each call, never kept."""
        return borrowed_file.read(self._directory)

    async def list(self, lendings: Sequence[Entry], bearer: str, borrowing_version: str,
                   budget: float) -> dict[str, Listing]:
        """One ``tools/list`` per lending, all sent at once; whatever has not answered when ``budget`` (in seconds)
        ends is :class:`Unreachable`. Each lending's listing, by its lending airlock, in the order given.

        RuntimeError, nothing sent, for no bearer; with time to send them, for a bearer or a secret that no header can
        hold."""
        asking = _asking(bearer, borrowing_version)
        # No time left: no answer can come, so the bearer is not sent for none. Every request is built before any is
        # sent, so that a value no header can hold stops the list with nothing sent.
        requests = ({lending.airlock: self._request(asking, lending, _LIST, {}) for lending in lendings}
                    if budget > 0 else {})
        answers: dict[str, httpx2.Response] = {}
        if requests:
            async with self._client(budget) as http:
                with anyio.move_on_after(budget):
                    async with anyio.create_task_group() as lists:
                        for airlock, request in requests.items():
                            lists.start_soon(_answer_into, answers, airlock, http, request)
        listings: dict[str, Listing] = {}
        for lending in lendings:
            request = requests.get(lending.airlock)
            listing = _UNREACHABLE if request is None else _listing_of(answers.get(lending.airlock), request.id)
            if not isinstance(listing, Listed):
                log.warning("%s of the lending airlock %s ended %s", _LIST, lending.airlock, _word_of(listing))
            listings[lending.airlock] = listing
        return listings

    async def call(self, lending: Entry, tool: str, arguments: dict, bearer: str, borrowing_version: str,
                   timeout: float) -> str:
        """One ``tools/call`` of ``tool``, the lending version's name, never retried, its answer read within
        ``timeout`` seconds: the result's first text.

        :class:`ToolCallFailedException` with the error word and the model's sentence of Decision 4; RuntimeError,
        nothing sent, for no bearer, or a bearer or a secret that no header can hold."""
        asking = _asking(bearer, borrowing_version)
        if timeout <= 0:
            raise _failure(lending, mcp_client.LENDER_UNREACHABLE_SENTENCE, mcp_client.LENDER_UNREACHABLE)
        # No _meta: the lending pod pins its own version, and nothing of this one's goes there
        request = self._request(asking, lending, _CALL, {"name": tool, "arguments": arguments})
        answers: dict[str, httpx2.Response] = {}
        async with self._client(timeout) as http:
            with anyio.move_on_after(timeout):
                await _answer_into(answers, lending.airlock, http, request)
        response = answers.get(lending.airlock)
        if response is None:
            raise _failure(lending, mcp_client.LENDER_UNREACHABLE_SENTENCE, mcp_client.LENDER_UNREACHABLE)
        return _text_of(lending, response, request.id)

    def _client(self, seconds: float) -> httpx2.AsyncClient:
        """A client for one list or one call: HTTP/1.1, as the entry serves it; no proxy from the environment, no
        .netrc, no redirect followed, so that the bearer and the secret go to the entry's url alone."""
        return httpx2.AsyncClient(transport=self._transport, trust_env=False, follow_redirects=False,
                                  timeout=httpx2.Timeout(seconds, connect=min(seconds, CONNECT_TIMEOUT)))

    def _request(self, asking: _Asking, lending: Entry, method: str, params: dict) -> _Request:
        """One request with the headers of Decision 4 and nothing else, its body compact JSON, its id the next of this
        client's."""
        request_id = next(self._ids)
        headers = {"Authorization": f"Bearer {asking.bearer}", "AIsolate-Lending": lending.secret,
                   "AIsolate-Borrowing-Version": asking.borrowing_version, "Content-Type": "application/json",
                   "Accept": "application/json, text/event-stream",
                   "MCP-Protocol-Version": mcp_client.PROTOCOL_VERSION, **asking.trace}
        if not all(isinstance(value, str) and _HEADER_VALUE.fullmatch(value) for value in headers.values()):
            raise RuntimeError("a request to a lending entry holds a value no header can")
        body = jsonw.dumps({"jsonrpc": "2.0", "id": request_id, "method": method, "params": params})
        # As the Java pod sends a String: a lone surrogate, which UTF-8 cannot hold, is ?
        return _Request(request_id, lending.url, headers, jsonw.utf8_text(body).encode("utf-8"))


def _asking(bearer: str, borrowing_version: str) -> _Asking:
    """The bearer, the version that borrows and the W3C headers of the current span, for one list or one call, taken
    before any request is sent: no bearer, and none is."""
    if not isinstance(bearer, str) or not bearer:
        raise RuntimeError("a request to a lending entry without an authenticated user")
    # traceparent, and tracestate when there is one, never the baggage, which another propagator writes
    return _Asking(bearer, tracing.trace_headers(), borrowing_version)


async def _answer_into(answers: dict[str, httpx2.Response], airlock: str, http: httpx2.AsyncClient,
                       request: _Request) -> None:
    """Sends the request and keeps its answer under ``airlock``; keeps nothing when it has none."""
    # No answer, whatever the cause: a refused connection, a name that does not resolve, an answer cut off, a status
    # line no HTTP; the failure is dropped unread, since its message may quote the request
    with contextlib.suppress(Exception):
        answers[airlock] = await http.post(request.url, content=request.content, headers=request.headers)


def _listing_of(response: httpx2.Response | None, request_id: int) -> Listing:
    """Decision 2: what a list's answer comes to."""
    if response is None:
        return _UNREACHABLE
    if response.status_code == 404:
        return _NOT_LENT
    if response.status_code != 200:
        return _LIST_FAILED
    result = _message_of(response, request_id).get("result")
    tools = result.get("tools") if isinstance(result, dict) else None
    if not isinstance(tools, list):
        return _LIST_FAILED
    specs = []
    for tool in tools:
        name = tool.get("name") if isinstance(tool, dict) else None
        # A tool with no name could be offered under none: the list is no list of tools
        if not isinstance(name, str):
            return _LIST_FAILED
        description, schema = tool.get("description"), tool.get("inputSchema")
        try:
            input_schema = "{}" if schema is None else jsonw.dumps(schema)
        except RecursionError:
            return _LIST_FAILED
        specs.append(ToolSpec(name, description if isinstance(description, str) else "", input_schema))
    return Listed(tuple(specs))


def _text_of(lending: Entry, response: httpx2.Response, request_id: int) -> str:
    """Decision 4: the text a call's answer returns, or the failure it is."""
    if response.status_code == 404:
        raise _failure(lending, mcp_client.NO_LONGER_LENT, mcp_client.NOT_LENT)
    if response.status_code != 200:
        raise _failure(lending, mcp_client.LENDER_FAILED, mcp_client.FAILED)
    message = _message_of(response, request_id)
    result = message.get("result")
    if isinstance(result, dict):
        text = _first_text(result)
        if result.get("isError") is True:
            # Its text alone: the entry passes no _meta on a lent call, so no data source either
            raise _failure(lending, text, mcp_client.FAILED)
        return text
    error = message.get("error") if isinstance(message.get("error"), dict) else {}
    if _has_code(error, -32602):
        raise _failure(lending, mcp_client.NO_LONGER_LENT, mcp_client.NOT_LENT)
    limit = error.get("message")
    if _has_code(error, -32000) and isinstance(limit, str) and _LIMIT_REACHED.fullmatch(limit):
        raise _failure(lending, limit, mcp_client.LIMIT)
    raise _failure(lending, mcp_client.LENDER_FAILED, mcp_client.FAILED)


def _message_of(response: httpx2.Response, request_id: int) -> dict:
    """The JSON-RPC message answering request ``request_id``, as ``mcp_client._message`` reads one: the body, or in an
    event stream the first ``data:`` line holding that id. Empty when the body is no JSON object, a data line is no
    JSON, or the stream holds no such line: no answer, which neither a list nor a call reads as one. Read as the Java
    pod reads it: NaN and Infinity are no JSON, an id is a whole number, and the lines end as Java's ``lines()`` ends
    them."""
    # What the reader raises is never logged: its message quotes what it read
    with contextlib.suppress(ValueError, RecursionError):
        if not response.headers.get("content-type", "").startswith("text/event-stream"):
            message = _json(response.text)
            return message if isinstance(message, dict) else {}
        for line in re.split(r"\r\n|\r|\n", response.text):
            if line.startswith("data:"):
                message = _json(line[len("data:"):])
                if isinstance(message, dict) and _is_whole(message.get("id")) and message["id"] == request_id:
                    return message
    return {}


def _json(text: str):
    return json.loads(text, parse_constant=_no_number)


def _no_number(constant: str):
    raise ValueError("no JSON number")


def _is_whole(value) -> bool:
    """A JSON integer: never a bool, which Python takes for 1, nor 1.0."""
    return type(value) is int


def _has_code(error: dict, code: int) -> bool:
    given = error.get("code")
    return _is_whole(given) and given == code


def _first_text(result: dict) -> str:
    """The result's first text content; empty when it has none."""
    content = result.get("content")
    if not isinstance(content, list):
        return ""
    for item in content:
        if isinstance(item, dict) and item.get("type") == "text":
            text = item.get("text")
            return text if isinstance(text, str) else ""
    return ""


def _failure(lending: Entry, sentence: str, word: str) -> ToolCallFailedException:
    """A failed call: logged by its lending airlock, its method and its word alone."""
    log.warning("%s of the lending airlock %s ended %s", _CALL, lending.airlock, word)
    return ToolCallFailedException.borrowed(sentence, word)


def _word_of(listing: Listing) -> str:
    if isinstance(listing, NotLent):
        return mcp_client.NOT_LENT
    if isinstance(listing, Unreachable):
        return mcp_client.LENDER_UNREACHABLE
    return mcp_client.FAILED
