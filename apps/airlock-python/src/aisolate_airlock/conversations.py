"""Where the conversation of an admitted exchange is kept (C6; ``ConversationsFactory``, ``OpenConversation``,
``InProcessConversations``, ``BackendConversations``): nowhere for an airlock that keeps none; at the backend when the
pod was given its conversation endpoints, opened (C2) with the version's ingest token and the person's token, each
answered exchange appended (C4, H3) with the ingest token alone, its answer document with it; else in the pod's own
memory, which a restart empties. A person's history (H5) is the backend's alone, asked with both tokens and relayed as
H6 says.

Memory never fails an exchange: whatever the backend does, the open gives a conversation, empty when it could not be
opened, and nothing is appended to one that was not; neither call raises, and each waits a bounded time. What is
counted and logged is C7's. Nothing here logs, counts or raises a token, the ticket, a question, an answer or the
conversation's id; no class here prints one in its repr, nor a ``Conversation``, whose repr prints them all."""

from __future__ import annotations

import logging
import re
import threading
from collections import deque
from collections.abc import Sequence
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import TYPE_CHECKING, Protocol

import anyio
import httpx2
from aisolate import Conversation, PastQuestion
from prometheus_client import Counter

from aisolate_airlock import audit, jsonw

if TYPE_CHECKING:
    from aisolate_airlock.exchange import Airlock

log = logging.getLogger("aisolate_airlock.conversations")

ID = re.compile(r"[A-Za-z0-9_-]{8,64}", re.ASCII)
"""A conversation's id, the whole value (``fullmatch``): the client's own, and long enough that ``default``, the id of
a request that names none, is never one."""

DEFAULT_ID = Conversation().id

USER_TOKEN = "AIsolate-User-Token"
"""The header the person's token travels in, on the open and on a history request alone."""

_LARGEST_LIMIT = 2_147_483_647
"""The largest ``max_answer_bytes`` an open's answer may hold (H2): Java's largest ``int``."""

# Labels in Micrometer's order, alphabetical, from the served version alone.
OPENS = Counter("aisolate_conversation_opens", "Opens of a conversation kept at the backend, by result",
                ["airlock", "result", "version"])
APPENDS = Counter("aisolate_conversation_appends", "Exchanges appended to a conversation kept at the backend",
                  ["airlock", "result", "version"])

# A question's time as the backend writes it, the whole string (conformance/README.md): a date of the years 0001 to
# 9999, an upper-case T, the time with its seconds, a fraction of one to nine digits or none, and Z or an offset of 18
# hours at most. With the date existing and the instant within the years a datetime holds, this decides what is an
# instant, not any parser's leniency.
_AT = re.compile(r"(?!0000)(?P<date>[0-9]{4}-[0-9]{2}-[0-9]{2})T(?P<time>([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9])"
                 r"(\.(?P<fraction>[0-9]{1,9}))?(?P<zone>Z|[+-]((0[0-9]|1[0-7]):[0-5][0-9]|18:00))", re.ASCII)

# What a token file may hold around the token and a blank ticket holds alone, exactly: the other runtime strips the
# same four, and str.strip() would strip more.
_AROUND = " \t\r\n"

# An append's attempt that reached no answer (no connection, a wait run out, the token file unread): tried again, as
# after a 5xx. Anything else is the request's own fault and would fail the same way again.
_UNREACHED = (httpx2.TransportError, TimeoutError, OSError)

# H2's limit as Jackson reads a JSON integer, the source text whole: a fraction or an exponent makes a JSON number no
# integer, whatever its value (64.0, 1e2).
_INTEGER = re.compile(r"-?[0-9]+", re.ASCII)


class OpenConversation(Protocol):
    """One exchange's conversation as the pod holds it: what the handlers see, and how the exchange is recorded.

    ``requested`` is the id the request named, None when it named none: the audit line's. ``view`` is what a handler
    sees, the requested id or ``default`` and the earlier questions as they stood at the open: never None, empty when
    none could be opened. ``record``, after the audit line of an exchange that was answered, never raises."""

    requested: str | None
    view: Conversation

    async def record(self, at: datetime, trace_id: str | None, question: str, answer: str | None) -> None:
        """``at`` the audit line's ``ts``; ``trace_id`` its ``trace_id``, None where nothing traces; ``question`` as
        the person typed it; ``answer`` the exchange's JSON answer document, the one a caller asking for JSON is sent,
        byte for byte once encoded in UTF-8, None when there is none to keep."""
        ...


class _Forgotten:
    """An airlock that keeps none: empty, and nothing is recorded."""

    __slots__ = ("requested", "view")

    def __init__(self, requested: str | None):
        self.requested = requested
        self.view = Conversation(_id(requested), ())

    async def record(self, at: datetime, trace_id: str | None, question: str, answer: str | None) -> None:
        pass


def none(requested: str | None) -> OpenConversation:
    """The conversation of an airlock that keeps none."""
    return _Forgotten(requested)


class _Carried:
    """A conversation the caller carries: what it sent, and nothing is recorded."""

    __slots__ = ("requested", "view")

    def __init__(self, earlier: Sequence[str]):
        self.requested = None
        self.view = Conversation(DEFAULT_ID, tuple(PastQuestion(text, None) for text in earlier))

    async def record(self, at: datetime, trace_id: str | None, question: str, answer: str | None) -> None:
        pass


def carried(earlier: Sequence[str]) -> OpenConversation:
    """The conversation a caller carries in its request, as OpenAI's chat completion format does: it names none, so
    the view's id reads ``default``, as for a chat request that names none; ``earlier`` its earlier questions, oldest
    first, each without a time, ``at`` None, which that format does not say. Nothing is recorded in it, whether the
    airlock keeps conversations or not: nothing is stored for such a request."""
    return _Carried(earlier)


class InProcessConversations:
    """The pod's own memory of conversations, for an airlock that keeps them in a pod given no backend: each
    conversation by the person's subject and its id, its last 20 questions, at most ``MAX_CONVERSATIONS``
    conversations. Full, the idlest goes first: the one whose last record is oldest, an open alone being no use of it.
    A restart empties it. Thread-safe: one instance serves every exchange."""

    MAX_CONVERSATIONS = 1_000
    """The pod's memory stays bounded whoever asks."""

    def __init__(self) -> None:
        # In the order of their last record, the idlest first. Guarded by the lock.
        self._conversations: dict[tuple[str, str], deque[PastQuestion]] = {}
        self._lock = threading.Lock()

    def open(self, subject: str, requested: str | None) -> OpenConversation:
        """The conversation as it stands now: a later record of another exchange is not in this one's view."""
        key = (subject, _id(requested))
        with self._lock:
            kept = self._conversations.get(key)
            questions = tuple(kept) if kept is not None else ()
        return _Remembered(self, key, requested, Conversation(key[1], questions))

    def _record(self, key: tuple[str, str], question: PastQuestion) -> None:
        with self._lock:
            # Taken out and put back: the conversation recorded last is the least idle.
            kept = self._conversations.pop(key, None)
            if kept is None:
                kept = deque(maxlen=Conversation.MAX_QUESTIONS)
            kept.append(question)
            self._conversations[key] = kept
            if len(self._conversations) > self.MAX_CONVERSATIONS:
                del self._conversations[next(iter(self._conversations))]


class _Remembered:
    __slots__ = ("_memory", "_key", "requested", "view")

    def __init__(self, memory: InProcessConversations, key: tuple[str, str], requested: str | None,
                 view: Conversation):
        self._memory = memory
        self._key = key
        self.requested = requested
        self.view = view

    async def record(self, at: datetime, trace_id: str | None, question: str, answer: str | None) -> None:
        # The answer is not kept: a handler is handed questions alone, and nothing here reads one.
        self._memory._record(self._key, PastQuestion(question, at))


class BackendConversations:
    """A person's conversation kept at the backend: opened (C2) with the version's ingest token and the person's
    token, then each answered exchange appended (C4) with the ingest token and the ticket the open gave, never with
    the person's token: its question, and its answer document when that is no longer than the open said the backend
    keeps (H2, H3). And the person's history (H5), asked with both tokens, whose answer is relayed as H6 says. Beside
    the MCP client, the one place that sends the person's raw token anywhere: into the ``AIsolate-User-Token`` header
    of the open and of a history request, to the configured URL alone, and it is not kept once the request is sent.

    The waits, in seconds, are the person's too: the open is one attempt of ``open_wait`` (``connect`` of it to
    connect); the append is tried again after each of ``pauses``, on a network failure, a wait run out or a 5xx, each
    attempt bounded by ``append_wait``; a history request is one attempt of ``history_wait`` (decision 15). A wait
    bounds its attempt whole, connected, sent and answered, body and all."""

    def __init__(self, url: str, token_file: str, connect: float = 2.0, open_wait: float = 3.0,
                 append_wait: float = 3.0, pauses: tuple[float, ...] = (0.2, 1.0), history_wait: float = 10.0) -> None:
        """``url`` the backend's conversation endpoints, ``…/v1/conversations``; ``token_file`` the version's ingest
        token, read for every call, so that a new one is picked up."""
        endpoints = url.rstrip("/")
        self._endpoints = endpoints
        self._open = httpx2.URL(endpoints + "/open")
        self._exchanges = httpx2.URL(endpoints + "/exchanges")
        self._token_file = Path(token_file)
        self._connect = connect
        self._open_wait = open_wait
        self._append_wait = append_wait
        self._pauses = tuple(pauses)
        self._history_wait = history_wait

    async def open(self, airlock: Airlock, user_token: str, requested: str | None) -> OpenConversation:
        """C2, after admission. Any answer but a 200 whose body holds a ticket, a list of well-formed questions and
        the largest answer kept gives an empty conversation under the requested id, to which nothing is appended."""
        result = "unavailable"
        try:
            asked = {"space": airlock.space, "airlock": airlock.id, "version": airlock.version}
            if requested is not None:
                asked["conversation"] = requested
            answer = await self._send(self._open, asked, self._open_wait, {USER_TOKEN: user_token})
            opened = _opened(answer.content) if answer.status_code == 200 else None
            if opened is not None:
                ticket, questions, max_answer_bytes = opened
                # The view's id is the one asked for: the answer's own is not read.
                view = Conversation(_id(requested), tuple(questions))
                _count(OPENS, airlock, "opened")
                log.info("conversation_opened airlock=%s/%s questions=%d", airlock.space, airlock.id,
                         len(view.questions))
                return _Kept(self, airlock, requested, view, ticket, max_answer_bytes)
            failure = str(answer.status_code)
            if answer.status_code == 401:
                result = "refused"
        except Exception as failed:  # noqa: BLE001 - memory never fails an exchange
            # The class alone: a message could quote the request it was building.
            failure = type(failed).__name__
        _count(OPENS, airlock, result)
        log.warning("conversation not opened for %s/%s: %s", airlock.space, airlock.id, failure)
        return _Kept(self, airlock, requested, Conversation(_id(requested), ()), None, 0)

    async def _append(self, airlock: Airlock, ticket: str, max_answer_bytes: int, at: datetime, trace_id: str | None,
                      question: str, answer: str | None) -> None:
        """C4, after the audit line; never raises. The body holds every character beyond ASCII as itself, as
        :func:`jsonw.dumps` writes it: the backend reads at most 1 MiB and twice its limit of an append, since a JSON
        string at most doubles a document so written, where an escape would make a two-byte character six."""
        try:
            body = {"ticket": ticket, "at": audit.instant(at), "trace_id": trace_id, "question": question,
                    "answer": _kept(answer, max_answer_bytes)}
            for pause in (*self._pauses, None):
                try:
                    status = (await self._send(self._exchanges, body, self._append_wait, {})).status_code
                    if status in (200, 201):
                        _count(APPENDS, airlock, "stored")
                        return
                    failure, again = str(status), 500 <= status <= 599
                except _UNREACHED as unreached:
                    failure, again = type(unreached).__name__, True
                if not again or pause is None:
                    break
                await anyio.sleep(pause)
        except anyio.get_cancelled_exc_class() as cancelled:
            # The pod stopping: counted and logged as the Java pod counts and logs an interrupted append, and the
            # cancellation goes on, as its interrupt does.
            _count(APPENDS, airlock, "failed")
            log.warning("conversation exchange not stored for %s/%s: %s", airlock.space, airlock.id,
                        type(cancelled).__name__)
            raise
        except Exception as failed:  # noqa: BLE001 - the person has the answer whatever happens here
            failure = type(failed).__name__
        _count(APPENDS, airlock, "failed")
        log.warning("conversation exchange not stored for %s/%s: %s", airlock.space, airlock.id, failure)

    async def history(self, method: str, airlock: Airlock, user_token: str, conversation_id: str | None,
                      limit: str | None, cursor: str | None) -> tuple[int, bytes]:
        """H5 then H6, once the pod has admitted the person and checked what it was asked (H4): the pod's status, and
        the backend's body for a 200, else nothing, the pod's own problem document then said instead. The backend's
        refusals are never relayed: their ``instance`` holds the path asked, the conversation's id in it.

        One attempt, bounded whole by ``history_wait``, its body read to the end before it is relayed. The URL is built
        of the configured endpoints, the space, the airlock and the id, each already a name or a checked id, and of
        the version, the limit and the cursor, in that order, each but the version only when given: nothing in it is
        encoded from free text. Never raises: what H6 does not relay answers 503, logged by the backend's status or
        the exception's class.

        ``method`` ``GET`` or ``DELETE``; ``user_token`` the admitted person's, whose value the backend checks itself;
        ``conversation_id`` ``default`` or an id, None for the list and the delete of all; ``limit`` and ``cursor`` as
        the person sent them, already checked, None when not given."""
        try:
            url = f"{self._endpoints}/{airlock.space}/{airlock.id}"
            if conversation_id is not None:
                url += f"/{conversation_id}"
            url += f"?version={airlock.version}"
            if limit is not None:
                url += f"&limit={limit}"
            if cursor is not None:
                url += f"&cursor={cursor}"
            status, body = await self._ask(method, url, {"Authorization": f"Bearer {self._ingest_token()}",
                                                         USER_TOKEN: user_token})
            if status == 200:
                return 200, body
            if status in (204, 400, 401):
                return status, b""
            if status in (404, 409):
                # Gone, or not kept here: either way the person has no such conversation
                return 404, b""
            failure = str(status)
        except Exception as failed:  # noqa: BLE001 - every failure is H6's 503
            # The class alone: a message could quote the request, the conversation's id in its path.
            failure = type(failed).__name__
        log.warning("conversation history not served for %s/%s: %s", airlock.space, airlock.id, failure)
        return 503, b""

    async def _ask(self, method: str, url: str, headers: dict[str, str]) -> tuple[int, bytes]:
        """A history request's one attempt, bounded whole, its body read to the end. Sent through a transport alone,
        no client: a client logs every request's URL, and this one's path holds the conversation's id, which no line
        may carry. A transport reads no proxy from the environment and follows no redirect: either would carry the
        person's token somewhere other than the configured URL. Nor does it read SSL_CERT_FILE or SSL_CERT_DIR, as the
        open's client and the Java pod read neither: the system's CAs alone vouch for the backend."""
        with anyio.fail_after(self._history_wait):
            async with httpx2.AsyncHTTPTransport(trust_env=False) as transport:
                timeout = httpx2.Timeout(self._history_wait, connect=self._connect)
                request = httpx2.Request(method, url, headers=headers, extensions={"timeout": timeout.as_dict()})
                answer = await transport.handle_async_request(request)
                try:
                    return answer.status_code, await answer.aread()
                finally:
                    await answer.aclose()

    async def _send(self, url: httpx2.URL, body: dict, wait: float, headers: dict[str, str]) -> httpx2.Response:
        """One attempt, bounded whole: httpx's own timeouts bound each read, and a body that never ends must not
        hold the person's exchange."""
        with anyio.fail_after(wait):
            # No proxy, whatever the environment says, and no redirect: either would carry the person's token
            # somewhere other than the configured URL.
            async with httpx2.AsyncClient(timeout=httpx2.Timeout(wait, connect=self._connect), trust_env=False,
                                          follow_redirects=False) as http:
                # As BodyPublishers.ofString encodes Java's text: a lone surrogate in a question is a ?.
                return await http.post(url, content=jsonw.utf8_text(jsonw.dumps(body)).encode("utf-8"),
                                       headers={"Authorization": f"Bearer {self._ingest_token()}", **headers,
                                                "Content-Type": "application/json"})

    def _ingest_token(self) -> str:
        return self._token_file.read_text(encoding="utf-8").strip(_AROUND)


class _Kept:
    __slots__ = ("_backend", "_airlock", "requested", "view", "_ticket", "_max_answer_bytes")

    def __init__(self, backend: BackendConversations, airlock: Airlock, requested: str | None, view: Conversation,
                 ticket: str | None, max_answer_bytes: int):
        self._backend = backend
        self._airlock = airlock
        self.requested = requested
        self.view = view
        # None when the open failed: nothing to append with.
        self._ticket = ticket
        # The largest answer document the backend keeps, in bytes of UTF-8; H2's.
        self._max_answer_bytes = max_answer_bytes

    async def record(self, at: datetime, trace_id: str | None, question: str, answer: str | None) -> None:
        if self._ticket is not None:
            await self._backend._append(self._airlock, self._ticket, self._max_answer_bytes, at, trace_id, question,
                                        answer)


class Conversations:
    """C6: none, the pod's own memory, or the backend."""

    def __init__(self, url: str | None, token_file: str | None, **waits) -> None:
        """``url`` the backend's conversation endpoints, blank or None for the pod's own memory; ``token_file`` the
        version's ingest token, which authorises both of the backend's calls, so a URL without it refuses the start.
        ``waits``, for a test, are :class:`BackendConversations`' own."""
        url = (url or "").strip()
        self.backend: BackendConversations | None = None
        if url:
            if not (token_file or "").strip():
                raise ValueError("AISOLATE_CONVERSATIONS_URL is set but AISOLATE_AUDIT_TOKEN_FILE is not: the"
                                 " version's ingest token authorises the conversation's calls")
            self.backend = BackendConversations(url, token_file, **waits)
        # One memory per airlock, as the Java pod keeps it: a person's default conversation of one is not another's.
        self._in_process: dict[str, InProcessConversations] = {}

    async def open_for(self, airlock: Airlock, subject: str, user_token: str,
                       requested: str | None) -> OpenConversation:
        """``subject`` and ``user_token`` are the admitted person's, ``requested`` the id the request named."""
        if not airlock.keeps_conversations:
            return none(requested)
        if self.backend is not None:
            return await self.backend.open(airlock, user_token, requested)
        served = f"{airlock.space}/{airlock.id}"
        memory = self._in_process.get(served) or self._in_process.setdefault(served, InProcessConversations())
        return memory.open(subject, requested)


def _id(requested: str | None) -> str:
    return DEFAULT_ID if requested is None else requested


def _count(counter: Counter, airlock: Airlock, result: str) -> None:
    counter.labels(airlock=airlock.id, result=result, version=airlock.version).inc()


def _kept(answer: str | None, max_answer_bytes: int) -> str | None:
    """The answer when its UTF-8 is at most the open's limit, else None: the question is kept whatever the answer's
    size, and the backend checks that size again. Counted as the body carries it, a lone surrogate as the one byte of
    its ``?``."""
    # No character takes less than a byte: one this long is too long, and is not encoded
    if answer is None or len(answer) > max_answer_bytes:
        return None
    return answer if len(jsonw.utf8_text(answer).encode("utf-8")) <= max_answer_bytes else None


def _whole(limit) -> int | None:
    """H2's limit: a JSON integer from 0 to 2147483647, else None; nothing a lenient reading takes for one, not a
    string of digits, not a ``bool``, which Python's ``int`` would pass, not a number written with a fraction or an
    exponent."""
    if not isinstance(limit, jsonw.Number) or _INTEGER.fullmatch(limit.text) is None:
        return None
    value = int(limit.text)
    return value if 0 <= value <= _LARGEST_LIMIT else None


def _opened(content: bytes) -> tuple[str, list[PastQuestion], int] | None:
    """The ticket, the questions and the largest answer kept, or None when the answer is not C2's: nothing in it is
    trusted, keys it does not know are ignored, and one malformed question makes the whole answer unusable."""
    try:
        # As BackendConversations reads it: decoded as Java decodes, within the limits of Jackson's reader.
        answer = jsonw.read_answer(content)
    except ValueError:
        return None
    if not isinstance(answer, dict):
        return None
    ticket, questions = answer.get("ticket"), answer.get("questions")
    max_answer_bytes = _whole(answer.get("max_answer_bytes"))
    if (not isinstance(ticket, str) or not ticket.strip(_AROUND) or not isinstance(questions, list)
            or max_answer_bytes is None):
        return None
    past = []
    for question in questions:
        if not isinstance(question, dict):
            return None
        text, at = question.get("text"), question.get("at")
        when = _instant(at) if isinstance(at, str) else None
        if not isinstance(text, str) or when is None:
            return None
        past.append(PastQuestion(text, when))
    return ticket, past, max_answer_bytes


def _instant(at: str) -> datetime | None:
    """The instant ``at`` names, timezone-aware UTC and kept to the microsecond; None unless it matches the pattern,
    its date exists and the instant lies within the years 0001 to 9999."""
    match = _AT.fullmatch(at)
    if match is None:
        return None
    year, month, day = (int(part) for part in match["date"].split("-"))
    hour, minute, second = (int(part) for part in match["time"].split(":"))
    microsecond = int((match["fraction"] or "").ljust(6, "0")[:6])
    zone = match["zone"]
    offset = timedelta(0) if zone == "Z" else (-1 if zone[0] == "-" else 1) * timedelta(
        hours=int(zone[1:3]), minutes=int(zone[4:6]))
    try:
        return (datetime(year, month, day, hour, minute, second, microsecond) - offset).replace(tzinfo=UTC)
    except (ValueError, OverflowError):  # no such date; an offset carried the instant out of the years 0001 to 9999
        return None
