"""The airlock's tool server over MCP streamable HTTP (``McpSyncToolClient``): stateless, one JSON-RPC POST
per call, each carrying the asking user's bearer, the ``_meta`` pin of the admitted airlock and the W3C trace
of the ``tool <name>`` span; a call relayed from the door carries the door's mark beside the pin, and one relayed from
the lending entry the borrower's mark in its place. Every transport failure becomes one of two fixed sentences: the
SDK's errors quote headers and bodies."""

from __future__ import annotations

import itertools
import json
import logging
from dataclasses import dataclass
from urllib.parse import urlsplit

import httpx2

from aisolate_airlock import jsonw, tracing

log = logging.getLogger("aisolate_airlock.mcp")

REJECTED = "the tool server rejected the request"
UNREACHABLE = "the tool server could not be reached"
# A stateless server needs no initialize; this is the newest revision both the Java and the Python
# servers speak through the handshake era.
PROTOCOL_VERSION = "2025-06-18"


# The tool server's word for a failed call (its ``_meta.error``); all the chat and the audit learn of it.
FAILED = "failed"
ERRORS = ("login_refused", "unreachable", FAILED)
# The borrowing pod's own words for a borrowed call, which no tool server gives: a tool its lending airlock does not
# lend this airlock, or no longer does; a lending airlock that could not be reached; a call past the person's calls
# per minute at the lending airlock.
NOT_LENT, LENDER_UNREACHABLE, LIMIT = "not_lent", "lender_unreachable", "limit"
WORDS = (*ERRORS, NOT_LENT, LENDER_UNREACHABLE, LIMIT)
# A lending airlock not reached, or a tool it no longer lends, is a source the exchange could not read either.
DATA_UNREADABLE = ("login_refused", "unreachable", LENDER_UNREACHABLE, NOT_LENT)

# What the model is told, after "Error: ", of a borrowed call that is not_lent, that is lender_unreachable, and that its
# lending airlock did not answer as decided (Decision 4).
NO_LONGER_LENT = "the tool is no longer lent to this airlock"
LENDER_UNREACHABLE_SENTENCE = "the lending airlock could not be reached"
LENDER_FAILED = "the lending airlock could not answer the call"


def category_of(error) -> str:
    """The tool server's word for a failed call, as the airlock takes it: anything unknown is ``failed``. The borrowing
    pod's words are not among them: a tool server that sent one would pass for a lender."""
    return error if isinstance(error, str) and error in ERRORS else FAILED


# Named as the Java exception: the name is the tool span's error.type.
class ToolCallFailedException(Exception):
    """A tool error the model is told of as ``Error: <message>``: a fixed sentence or the server's text;
    ``error`` is its category (anything unknown is ``failed``), ``data_source`` the one the server named."""

    def __init__(self, message: str, error=None, data_source=None):
        super().__init__(message)
        self.error = category_of(error)
        self.data_source = data_source if isinstance(data_source, str) else None

    @classmethod
    def borrowed(cls, sentence: str, error: str) -> ToolCallFailedException:
        """A borrowed call's failure, ``sentence`` what the model is told after ``Error: `` and ``error`` one of the six
        words, kept as given; with no data source, since the lending entry answers a failed call with its text alone.

        ValueError for any other word, which no reader of the line knows."""
        if not isinstance(error, str) or error not in WORDS:
            raise ValueError(f"not an error word of a tool call: {error!r}")
        failed = cls(sentence)
        failed.error = error
        return failed

    @property
    def data_unreadable(self) -> bool:
        """The data source could not be read: the user should hear so, not "I don't know"."""
        return self.error in DATA_UNREADABLE


@dataclass(frozen=True)
class Relayed:
    """What the tool server answered a call relayed from the door (``McpToolClient.Relayed``): its text, whether it is
    an error and, for one, its category and the data source its ``_meta`` named. A result's ``_meta`` goes no further
    than this: the door builds its own answer."""

    text: str
    is_error: bool
    error: str | None
    data_source: str | None


@dataclass(frozen=True)
class ToolSpec:
    name: str
    description: str
    input_schema: str


def endpoint(url: str) -> str:
    """A bare origin means ``/mcp``."""
    return url.rstrip("/") + "/mcp" if urlsplit(url).path in ("", "/") else url


class ToolServer:
    def __init__(self, url: str, timeout: float = 20.0, transport=None):
        self.url = endpoint(url)
        self.timeout = timeout
        self._transport = transport
        self._ids = itertools.count(1)
        self._tools: list[ToolSpec] | None = None

    async def list_tools(self, bearer: str, pin: dict) -> list[ToolSpec]:
        """Asked once per pod; a failed listing is asked again by the next exchange."""
        if self._tools is None:
            result = await self._rpc("tools/list", {"_meta": pin}, bearer)
            self._tools = [ToolSpec(t["name"], t.get("description") or "", jsonw.dumps(t.get("inputSchema") or {}))
                           for t in result.get("tools") or []]
        return self._tools

    async def call_tool(self, name: str, arguments: dict, bearer: str, pin: dict) -> str:
        result = await self._rpc("tools/call", {"name": name, "arguments": arguments, "_meta": pin}, bearer)
        text = _text(result)
        if result.get("isError") is True:
            # The tool server's category and data source travel in _meta; its text is for the model.
            meta = _meta(result)
            raise ToolCallFailedException(text, meta.get("error"), meta.get("data_source"))
        return text

    async def relay(self, name: str, arguments: dict, bearer: str, pin: dict,
                    borrower: str | None = None) -> Relayed:
        """A call from the door to the version's tools, with ``"door": true`` beside the pin, as the caller whose
        ``bearer`` it is; with a ``borrower``, a lent call from the lending entry, ``"borrower": <the borrowing
        airlock>`` beside the pin and never ``door``: the MCP server reads a call with both marks as admitted by neither.
        A tool error is answered, not raised; a transport failure raises :class:`ToolCallFailedException` with one of
        the two fixed sentences.

        ``ValueError``, nothing sent, for a borrower that is no text or is empty, which the MCP server would read as no
        mark: the call would then be judged by the caller lists."""
        if borrower is not None and (not isinstance(borrower, str) or not borrower):
            raise ValueError("a lent call names its borrowing airlock")
        mark = {"door": True} if borrower is None else {"borrower": borrower}
        result = await self._rpc("tools/call", {"name": name, "arguments": arguments, "_meta": {**pin, **mark}},
                                 bearer)
        meta = _meta(result)
        is_error = result.get("isError") is True
        data_source = meta.get("data_source")
        return Relayed(_text(result), is_error, category_of(meta.get("error")) if is_error else None,
                       data_source if isinstance(data_source, str) else None)

    async def _rpc(self, method: str, params: dict, bearer: str) -> dict:
        if not bearer:
            raise RuntimeError("MCP call without an authenticated user")
        request_id = next(self._ids)
        headers = {"Authorization": f"Bearer {bearer}", "Content-Type": "application/json",
                   "Accept": "application/json, text/event-stream", "MCP-Protocol-Version": PROTOCOL_VERSION,
                   **tracing.trace_headers()}
        body = jsonw.dumps({"jsonrpc": "2.0", "id": request_id, "method": method, "params": params})
        try:
            # ponytail: a client per call; one shared AsyncClient if connection setup ever shows up in traces.
            async with httpx2.AsyncClient(timeout=self.timeout, transport=self._transport) as http:
                with tracing.span("http post"):
                    # As the Java pod sends a String: a lone surrogate, which UTF-8 cannot hold, is ?, the byte the
                    # line's text is written and sealed with too, so the line says what the server ran
                    response = await http.post(self.url, content=jsonw.utf8_text(body).encode("utf-8"),
                                               headers=headers)
            if response.status_code in (401, 403):
                raise ToolCallFailedException(REJECTED)
            response.raise_for_status()
            message = _message(response, request_id)
            if "result" not in message:
                raise ValueError("no result")
            return message["result"]
        except ToolCallFailedException:
            log.warning("call to the tool server failed with %s", "HttpStatus")
            raise
        except Exception as e:  # noqa: BLE001 - only the type: the exception may quote the request
            log.warning("call to the tool server failed with %s", type(e).__name__)
            raise ToolCallFailedException(UNREACHABLE) from None


def _text(result: dict) -> str:
    """The result's first text content; empty when it has none."""
    return next((c.get("text", "") for c in result.get("content") or [] if c.get("type") == "text"), "")


def _meta(result: dict) -> dict:
    return result.get("_meta") if isinstance(result.get("_meta"), dict) else {}


def _message(response: httpx2.Response, request_id: int) -> dict:
    if response.headers.get("content-type", "").startswith("text/event-stream"):
        for line in response.text.splitlines():
            if line.startswith("data:"):
                message = json.loads(line[5:])
                if message.get("id") == request_id:
                    return message
        raise ValueError("no response in the stream")
    return json.loads(response.text)
