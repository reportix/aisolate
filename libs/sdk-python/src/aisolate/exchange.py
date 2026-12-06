"""What a handler sees of one chat exchange, and what it may use (mirrors the Java SDK's records)."""

from __future__ import annotations

import enum
import logging
import re
from collections.abc import Sequence
from contextlib import AbstractContextManager
from dataclasses import dataclass, field
from datetime import datetime
from typing import Any, ClassVar, Protocol, overload

_AIRLOCK_ID = re.compile(r"[a-z]([a-z0-9-]{0,39}[a-z0-9])")


@dataclass(frozen=True, slots=True)
class Principal:
    """The asking user: subject (the user id), e-mail when the token carries one, roles.

    Java: ``com.reportix.aisolate.sdk.Principal``.
    """

    sub: str
    email: str | None
    roles: frozenset[str] = frozenset()


@dataclass(frozen=True, slots=True)
class AirlockRef:
    """Which airlock version an exchange runs on, and at which revision of its configuration.

    ``version`` is the version's label within its airlock, for example ``v1``.
    Java: ``AirlockRef``.
    """

    space: str
    airlock: str
    version: str
    revision: str


@dataclass(frozen=True, slots=True)
class PastQuestion:
    """One of the person's earlier questions in a conversation: the text as typed, and when it was asked
    (timezone-aware, UTC), None in a conversation the caller carries in its request, as OpenAI's chat completion
    format does, which says no time. Java: ``PastQuestion``."""

    text: str
    at: datetime | None


@dataclass(frozen=True, slots=True)
class Conversation:
    """The conversation an exchange belongs to, as a handler may read it: its id, ``default`` when the request
    named none, and the person's earlier questions, oldest first, the last 20 at most. AIsolate keeps it, on an
    airlock that keeps conversations, and records each exchange in it. A handler sees this conversation alone:
    nothing here lists the person's other conversations or another person's, and nothing answers an earlier
    answer. Java: ``Conversation``."""

    MAX_QUESTIONS: ClassVar[int] = 20
    """The most earlier questions a handler is handed: the last ones."""

    id: str = "default"
    questions: tuple[PastQuestion, ...] = ()

    def __post_init__(self) -> None:
        # As Java's Conversation.of: the cap lives here, whoever builds one, and a list given cannot change it after.
        object.__setattr__(self, "questions", tuple(self.questions)[-self.MAX_QUESTIONS:])


@dataclass(frozen=True, slots=True)
class Passage:
    """One piece of text for the model's context: where it is from and what it says. Java: ``Passage``."""

    title: str
    section: str
    body: str


@dataclass(frozen=True, slots=True)
class Evidence:
    """One evidence of the exchange: passages a handler added or the JSON a tool returned, verbatim.

    ``id`` is ``ev-n``; ``source`` is the handler that added the passages, or the tool's name;
    ``content_json`` is the evidence's JSON text (docs/develop.md, "Write handlers").
    ``lending_airlock`` is the airlock that lent the tool, ``""`` for an own tool's result and for
    passages; a borrowed tool's ``source`` is ``<airlock>/<tool>``. Java: ``Evidence``.
    """

    id: str
    source: str
    content_json: str
    lending_airlock: str = ""

    @classmethod
    def borrowed(cls, id: str, tool: str, content_json: str) -> "Evidence":
        """A borrowed tool's result, as the airlock pod hands it a verifier; ``tool`` is ``<airlock>/<tool>``."""
        airlock, slash, name = tool.partition("/")
        # The SDK depends on nothing, so the airlock id's form is written here, not shared.
        if not slash or not name or "/" in name or not _AIRLOCK_ID.fullmatch(airlock):
            raise ValueError(
                f"a borrowed tool is written <airlock>/<tool>, with the airlock's id in lower case: {tool}"
            )
        return cls(id, tool, content_json, airlock)


class Status(enum.StrEnum):
    PASS = "PASS"
    WARN = "WARN"
    FAIL = "FAIL"


@dataclass(frozen=True, slots=True)
class Verdict:
    """One verifier's word on the answer, shown next to it. ``handler`` is set by AIsolate.

    Java: ``Verdict``; build one with :meth:`pass_`, :meth:`warn` or :meth:`fail`.
    """

    status: Status
    note: str = ""
    handler: str | None = None

    def __post_init__(self) -> None:
        # None stays None: the airlock turns a verdict without status into WARN, as Java does.
        if self.status is not None:
            object.__setattr__(self, "status", Status(self.status))
        object.__setattr__(self, "note", "" if self.note is None else self.note)

    @classmethod
    def pass_(cls, note: str = "") -> Verdict:
        """A PASS verdict (``pass`` is a keyword)."""
        return cls(Status.PASS, note)

    @classmethod
    def warn(cls, note: str = "") -> Verdict:
        return cls(Status.WARN, note)

    @classmethod
    def fail(cls, note: str = "") -> Verdict:
        return cls(Status.FAIL, note)


PASS = Status.PASS
WARN = Status.WARN
FAIL = Status.FAIL


@dataclass(frozen=True, slots=True)
class Answer:
    """The text the user gets, the verdicts collected so far, the question as typed, and the grounded answer
    as JSON text (``{answer, segments, figures, tables, quotes, provenance}``, docs/api.md),
    empty only for an Answer built without it (the airlock always fills it, a plain answer included).
    Java: ``Answer``."""

    text: str = ""
    verdicts: tuple[Verdict, ...] = field(default_factory=tuple)
    question: str = ""
    grounding_json: str = ""


class Exchange(Protocol):
    """One chat exchange as a handler may read and enrich it. Not thread-safe: use it only in the call
    the runtime made. Java: ``Exchange``."""

    @property
    def question(self) -> str:
        """The user's message as typed."""
        ...

    @property
    def conversation(self) -> Conversation:
        """The conversation this exchange belongs to; empty when the airlock keeps none. Never None."""
        ...

    def add_evidence(self, source: str, passages: Sequence[Passage]) -> str | None:
        """Put passages into the model's context under one evidence id (``ev-n``) and tell the browser
        that ``source`` contributed ``len(passages)`` of them, text withheld.

        Returns the evidence id, or None when ``passages`` is empty: nothing is added then.
        """
        ...

    def add_context(self, text: str) -> None:
        """Add free text to what the model reads before the question (a memory summary, a glossary):
        a user-role message, data to the model rather than the system's instruction."""
        ...

    @property
    def evidence(self) -> list[Evidence]:
        """Every evidence of this exchange so far, passages and tool results, content included."""
        ...


try:
    # What a data source's statements raise, server errors and a lost connection alike (Java:
    # SQLException): the DB-API ``Error`` of the runtime's driver. The SDK pins no driver; a project's
    # own tests without pg8000 get a stand-in their fakes can raise.
    from pg8000.dbapi import Error as DatabaseError
except ImportError:

    class DatabaseError(Exception):  # type: ignore[no-redef]
        """Stand-in for the driver's DB-API ``Error`` where pg8000 is not installed."""


class Connection(Protocol):
    """A DB-API 2.0 (PEP 249) connection; the runtime's is pg8000's (``paramstyle`` ``format``: ``%s``)."""

    def cursor(self) -> Any: ...
    def commit(self) -> None: ...
    def rollback(self) -> None: ...


class LlmError(ValueError):
    """An LLM named wrongly in code: an id the catalog lacks, a model that cannot embed or cannot chat. Its
    message is plain and holds no data, so the airlock logs it whole. Java: ``LlmException``."""


class Llm(Protocol):
    """One LLM of the airlock's catalog, as ``aisolate.llm(id)`` returns it. Java: ``Llm``.

    A failure other than a wrong model (unreachable, timeout, a server error) raises the HTTP client's error.
    """

    @overload
    def embed(self, text: str) -> list[float]: ...
    @overload
    def embed(self, texts: list[str]) -> list[list[float]]: ...
    def embed(self, text):
        """The text's vector, or one vector per text in order. LlmError when the model cannot embed."""
        ...

    def chat(self, prompt: str) -> str:
        """The model's answer to ``prompt`` as one user message. LlmError when the model cannot chat."""
        ...


class AIsolateManager(Protocol):
    """What the airlock pod knows and a handler may use; no key, no token, no credential.

    Java: ``AIsolateManager``.
    """

    @property
    def principal(self) -> Principal:
        """The asking user as the validated token describes them."""
        ...

    @property
    def airlock(self) -> AirlockRef:
        """Which airlock version this exchange runs on."""
        ...

    def llm(self, id: str) -> Llm:
        """The LLM ``id`` of this airlock's catalog: its own, its space's or a global one:
        ``aisolate.llm("nomic").embed(exchange.question)``.

        Raises LlmError for an id the catalog lacks: ``no model named <id> in this airlock's space or globally``.
        """
        ...

    def data_source(self, id: str) -> AbstractContextManager[Connection]:
        """The data source ``id`` of this airlock (its own or its space's), opened with
        the credentials AIsolate keeps: ``with aisolate.data_source("hr") as db: ...``. The
        connection goes back to the pool on exit, rolled back unless committed.

        Raises ValueError when the airlock defines no data source ``id``; the message reads
        ``<space>/<airlock> has no data source <id>``.
        """
        ...

    @property
    def log(self) -> logging.Logger:
        """Where a handler logs; lines land in the airlock's own log."""
        ...
