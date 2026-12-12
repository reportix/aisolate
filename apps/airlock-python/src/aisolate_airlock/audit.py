"""The audit trail: one line per exchange and per refusal (``AuditEvent``, ``ExchangeAudit``), and one per call the
door or the lending entry relays to the version's tools (``ToolCallLine``), on stdout and handed to the backend's ingest
through an ordered on-disk buffer (``AuditLog``, ``AuditSink``), its text sealed with the asker's key on a pod with an
ingest unless the install is a development one (``text_mode``); the pod's metrics are counted from the same lines."""

from __future__ import annotations

import hashlib
import logging
import re
import sys
import threading
import time
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path

import httpx2
from aisolate_runtime import borrowed as borrowed_file
from aisolate_runtime.config import BorrowedTool
from prometheus_client import Counter, Gauge, Histogram

from aisolate_airlock import jsonw, prompts, seal
from aisolate_airlock.answer_format import java_strip
from aisolate_airlock.audit_keys import AuditKeys, AuditKeyUnavailable
from aisolate_airlock.grounding import number, plain
from aisolate_airlock.seal import SealingKey

log = logging.getLogger("aisolate_airlock.audit")

_LEADING_MARKS = re.compile(r"^[ \t\n\x0b\f\r*_>\"'`“‘]+")
_DONT_KNOW = re.compile(r"i don['’]t know(?![a-zA-Z0-9])", re.IGNORECASE | re.ASCII)
_CITATION = re.compile(r"\bev-\d+\b", re.ASCII)


def is_dont_know(answer: str) -> bool:
    """``Answers.isDontKnow``: blank, or begins with "I don't know" after emphasis and quote marks."""
    text = _LEADING_MARKS.sub("", answer, count=1)
    return not java_strip(text) or _DONT_KNOW.match(text) is not None


def instant(at: datetime) -> str:
    """``Instant.toString`` of a time truncated to the millisecond: no fraction when it is 0."""
    at = at.astimezone(UTC)
    ms = at.microsecond // 1000
    return at.strftime("%Y-%m-%dT%H:%M:%S") + (f".{ms:03d}Z" if ms else "Z")


def canonical_rows(rows: list[dict]) -> str:
    """The rows as ``rows_hash`` hashes them: each row's keys sorted, every number as plain decimal text."""
    return jsonw.dumps([{k: plain(n) if (n := number(v)) is not None else v for k, v in row.items()}
                        for row in rows], sort_keys=True)


def rows_hash(rows: list[dict]) -> str:
    """``ChatExchange.rowsHash``: what an auditor re-running the query hashes (docs/verification.md)."""
    return hashlib.sha256(canonical_rows(rows).encode("utf-8")).hexdigest()


def passages_hash(passages: list[str]) -> str:
    """``RowsHash.ofPassages``: :func:`rows_hash` of the records ``{"text": <passage>}``, in order. The connector's
    ``tool_call`` line holds this hash for a call whose result was passages, which the Java connector hashes alike, so
    the asking airlock's exchange line and the connector's line of one call hold one hash and join on it."""
    return rows_hash([{"text": passage} for passage in passages])


@dataclass(frozen=True)
class RequestFormat:
    """How a request reached the airlock, as its audit line names it (``RequestFormat``): on the chat endpoint, or in
    OpenAI's chat completion format. The line writes each field only when it is set, so a line of the chat endpoint
    keeps the bytes it had before OpenAI's format.

    ``format`` is ``openai`` for a request in OpenAI's format, None for the chat endpoint's; ``caller_system_text`` is
    ``ignored`` when such a request held a system or developer message, which the exchange never reads, else None."""

    format: str | None
    caller_system_text: str | None

    @staticmethod
    def openai(sent_system_text: bool) -> RequestFormat:
        """A request in OpenAI's format; ``sent_system_text`` whether its body held a system or developer message."""
        return RequestFormat("openai", "ignored" if sent_system_text else None)


CHAT = RequestFormat(None, None)
"""The chat endpoint's: its lines carry neither field."""


def borrower(space: str, airlock: str, version: str) -> dict:
    """``Borrower``: the airlock a lent call came from, as the lending entry's ``tool_call`` and ``refusal`` lines name
    it in ``borrower``, its three keys in this order. ``space`` and ``airlock`` are the borrowing airlock's, as the
    lending's entry names them; ``version`` is the version label the borrowing pod stated: the lending secret proves the
    airlock, never its version. Readable on a sealed line as on a clear one: no part's additional authenticated data
    names it, so the trail's hash chain, not the seal, keeps it as written. It is the line's field; an entry of an
    Airlock document's lending (``aisolate_runtime.config.Borrower``) is another thing.

    ``ValueError`` for a name that is None or no ``str``, naming which: the schema has no null in a borrower, and its
    airlock labels the lending counters, which count a line once it is written, too late to refuse it."""
    return _checked_borrower({"space": space, "airlock": airlock, "version": version})


_VERSION_NAMES = ("space", "airlock", "version")


def _checked_borrower(given) -> dict:
    """``given`` as :func:`borrower` makes it, a copy of its own for the line: a ``dict`` of exactly ``space``,
    ``airlock`` and ``version``, in that order, each a ``str``. Java's ``Borrower`` is a type whose constructor checks
    this; a dict can be made without :func:`borrower`, so each builder checks again what it writes, as :func:`seal.seal`
    checks a key made without its factory. ``ValueError`` otherwise, naming the name whose value is no text when that is
    what is wrong."""
    return _checked_version("borrower", given)


def _checked_version(what: str, given) -> dict:
    """A copy of ``given`` when it is a ``dict`` of exactly ``space``, ``airlock`` and ``version``, in that order, each
    a ``str``: a borrower's. ``ValueError`` otherwise, ``what`` naming which it was to be."""
    if not isinstance(given, dict) or tuple(given) != _VERSION_NAMES:
        raise ValueError(f"a {what} is its space, airlock and version, in that order")
    for name in _VERSION_NAMES:
        if not isinstance(given[name], str):
            raise ValueError(f"a {what}'s {name} is no text")
    return dict(given)


_LENDER_NAMES = ("space", "airlock", "version", "kind")


def lender(space: str, airlock: str, version: str, kind: str) -> dict:
    """``Lender``: the lending version of a borrowed call, as ``borrowed.json`` names it, its four keys in this order:
    the lending airlock's space, its id, the label of the version the call went to, and ``kind``, ``airlock`` or
    ``connector`` (``borrowed.AIRLOCK``, ``borrowed.CONNECTOR``): what ``borrowed.json`` says the lending version is,
    which the controller writes from that version's document, never what a lender answers, so the line says the
    controller's word on what lent each call. An exchange's tool entry names it in ``lender``, right after ``name``, on
    a borrowed call's entry alone, whether the call answered or failed. Readable on a sealed line as on a clear one: no
    part's additional authenticated data names it, so the trail's hash chain, not the seal, keeps it as written. The
    lending entry's own line names the other end of the same call in ``borrower`` (:func:`borrower`).

    ``ValueError`` for a name that is None or no ``str``, naming which: the schema has no null in a lender, and its
    airlock labels ``aisolate_borrowing_calls``; and for a kind other than the controller's two words."""
    return _checked_lender({"space": space, "airlock": airlock, "version": version, "kind": kind})


def _checked_lender(given) -> dict:
    """``given`` as :func:`lender` makes it, a copy of its own for the line: a ``dict`` of exactly the four, in that
    order, each a ``str``, ``kind`` one of the controller's two words. Java's ``Lender`` is a type whose constructor
    checks this; the exchange's events carry it under ``_lender``, a dict made without :func:`lender`, and
    ``borrowed.json``'s entry, which holds the lending secret and the address beside these four, must never be one.
    ``ValueError`` otherwise, with Java's message for a kind outside the two."""
    if not isinstance(given, dict) or tuple(given) != _LENDER_NAMES:
        raise ValueError("a lender is its space, airlock, version and kind, in that order")
    for name in _LENDER_NAMES:
        if not isinstance(given[name], str):
            raise ValueError(f"a lender's {name} is no text")
    # The controller's two words, exactly: the schema has no other, and the asking pod reads a connector's result by it
    if given["kind"] not in (borrowed_file.AIRLOCK, borrowed_file.CONNECTOR):
        raise ValueError("a lender's kind is airlock or connector")
    return dict(given)


# Why a borrowed tool is not offered: a list's outcomes, never a call's.
_UNAVAILABLE_ERRORS = ("not_lent", "lender_unreachable", "failed")


def unavailable(name: str, error: str) -> dict:
    """``Unavailable``: a borrowed tool the exchange did not offer, its documents' name ``<airlock>/<tool>`` and why:
    ``not_lent``, its lending airlock does not lend it; ``lender_unreachable``, its lending airlock's list did not answer
    in time, refused the connection or did not resolve; ``failed``, the list answered anything else. An exchange's line
    lists them in ``unavailable``, in the order of the version's ``spec.tools``. None is a call: none is in ``tools``,
    none counts among an exchange's calls. Readable on a sealed line as on a clear one, in no part's additional
    authenticated data.

    ``ValueError`` for a name that is no borrowed one and for a reason outside that set, None included, ending with what
    it was: the schema has no such entry, and both label ``aisolate_borrowing_unavailable``, whose labels are of a
    closed set."""
    if BorrowedTool.parse(name) is None:
        raise ValueError(f"a tool unavailable to borrow is named <airlock>/<tool>, not {name!r}")
    if not isinstance(error, str) or error not in _UNAVAILABLE_ERRORS:
        raise ValueError(f"a borrowed tool is unavailable for not_lent, lender_unreachable or failed, not {error!r}")
    return {"name": name, "error": error}


def _checked_unavailable(given) -> dict:
    """``given`` as :func:`unavailable` makes it, a copy of its own for the line: a ``dict`` of exactly ``name`` and
    ``error``, in that order, which :func:`unavailable` takes. ``ValueError`` otherwise."""
    if not isinstance(given, dict) or tuple(given) != ("name", "error"):
        raise ValueError("a tool unavailable is its name and why, in that order")
    return unavailable(given["name"], given["error"])


def _line(ts, event, trace_id, space, airlock, version, revision, user, client, conversation, question, answer,
          outcome, reason, tools, evidence, verifiers, figures, grounding, model, duration_ms, *, borrower=None,
          format=None, caller_system_text=None, unavailable=None) -> dict:
    """In the schema's order, every field always present but ``borrower``, ``format``, ``caller_system_text`` and
    ``unavailable``: the first three each after ``client``, ``unavailable`` after ``tools``, each only when it is set:
    absent, not null, where it is not, so ``borrower`` on every line but the lending entry's, the next two on a line of
    the chat endpoint, ``unavailable`` on every line but an exchange's that did not offer a borrowed tool, an empty list
    included. The four come last, as keywords, so a caller passing the other fields in their order passes them as
    before. ``conversation`` the id the request named, None for none; ``borrower`` as :func:`borrower` makes it, each
    entry of ``unavailable`` as :func:`unavailable` does and each call's ``lender`` as :func:`lender` does,
    ``ValueError`` for any other."""
    line = {"ts": instant(ts), "event": event, "trace_id": trace_id, "space": space, "airlock": airlock,
            "version": version, "revision": revision, "user": user, "client": client}
    if borrower is not None:
        line["borrower"] = _checked_borrower(borrower)
    if format is not None:
        line["format"] = format
    if caller_system_text is not None:
        line["caller_system_text"] = caller_system_text
    for tool in tools:
        # Checked, not copied: the entry is the caller's, and the lender in it already in its place
        if "lender" in tool:
            _checked_lender(tool["lender"])
    line.update({"conversation": conversation, "question": question, "answer": answer, "outcome": outcome,
                 "reason": reason, "tools": tools})
    if unavailable:
        line["unavailable"] = [_checked_unavailable(tool) for tool in unavailable]
    line.update({"evidence": evidence, "verifiers": verifiers, "figures": figures, "grounding": grounding,
                 "model": model, "duration_ms": duration_ms})
    return line


def refusal(ts, trace_id, space, airlock, version, revision, user, client, conversation, question, reason,
            duration_ms, *, request_format: RequestFormat = CHAT) -> dict:
    """A chat request turned away before any exchange (``AuditEvent.refusal``); ``conversation`` the one it named and
    ``request_format`` how it came, as on an exchange's line."""
    return _line(ts, "refusal", trace_id, space, airlock, version, revision, user, client, conversation, question,
                 None, "refused", reason, [], [], [], None, None, None, duration_ms, format=request_format.format,
                 caller_system_text=request_format.caller_system_text)


def door_refusal(ts, trace_id, space, airlock, version, revision, user, client, tool, args, reason,
                 duration_ms) -> dict:
    """A request the door to the tools turned away (``AuditEvent.doorRefusal``). Its request has no conversation and
    no message, so ``conversation``, ``question`` and ``answer`` are None; a refused call (``tools/call``) is its one
    tool entry, the tool's name and the arguments sent, the rest None, so the arguments are sealed as a chat refusal's
    question is. ``reason`` is ``role``, ``client`` or ``tester`` as at the chat, ``tool`` for a tool the version does
    not serve, or ``limit`` for a call past the calls a person may make in a minute.

    ``tool`` is None for a request that is no call, whose line then has no tool entry; ``args`` None when it sent
    none."""
    attempted = [] if tool is None else [_attempted(tool, args)]
    return _line(ts, "refusal", trace_id, space, airlock, version, revision, user, client, None, None, None,
                 "refused", reason, attempted, [], [], None, None, None, duration_ms)


# Why the lending entry refuses a call: the person, a draft's testers, the tool, the limit.
_LENDING_REASONS = ("role", "tester", "tool", "limit")


def lending_refusal(ts, trace_id, space, airlock, version, revision, user, client, borrower, tool, args, reason,
                    duration_ms) -> dict:
    """A call the lending entry refused (``AuditEvent.lendingRefusal``): a :func:`door_refusal` that names the
    airlock it came from, ``borrower`` as :func:`borrower` makes it, readable on the line, and always with its one tool
    entry, since the entry writes a line for a call alone. ``args`` are the arguments the refused call sent, None when
    it sent none. ``reason`` is ``role``, ``tester``, ``tool`` or ``limit``: the entry admits no client, so never
    ``client``.

    ``ValueError`` without a borrower or a tool, for a borrower :func:`borrower` would not make, and for a reason of no
    other set, None included, naming it: the schema has no such line, and the borrower's airlock and the reason label
    ``aisolate_lending_refusals``, whose labels are of a closed set."""
    if borrower is None:
        raise ValueError("a lent call's refusal names its borrower")
    if tool is None:
        raise ValueError("a lent call's refusal names its tool")
    if reason not in _LENDING_REASONS:
        raise ValueError(f"a lent call is refused for role, tester, tool or limit, not {reason!r}")
    return _line(ts, "refusal", trace_id, space, airlock, version, revision, user, client, None, None, None,
                 "refused", reason, [_attempted(tool, args)], [], [], None, None, None, duration_ms, borrower=borrower)


def _attempted(tool: str, args: dict | None) -> dict:
    """A refused call's entry: its name and the arguments sent, sealed as a question is; the rest None, as no tool
    server saw it."""
    return {"name": tool, "args": args, "data_source": None, "rows": None, "rule_version": None, "rules": None,
            "obligations_hash": None, "sql_hash": None, "rows_hash": None, "error": None}


def tool_entry(name, args, data_source, rows, rule_version, rules, obligations_hash, sql_hash, rows_hash,
               error) -> dict:
    """A ``tool_call`` line's one entry (``ToolCallLine.Tool``): an exchange's, field for field and in its order, so a
    reader takes a call at the door as it takes a call the model made. ``args`` are what the server ran the call with;
    a failed call has none (:func:`failed_tool_entry`). ``obligations_hash`` is the fingerprint as the server's result
    wrote it, ``""`` for its silent deny, None when it sent none."""
    return {"name": name, "args": args, "data_source": data_source, "rows": rows, "rule_version": rule_version,
            "rules": rules, "obligations_hash": obligations_hash, "sql_hash": sql_hash, "rows_hash": rows_hash,
            "error": error}


def failed_tool_entry(name, data_source, error) -> dict:
    """``ToolCallLine.Tool.failed``: a call that produced no result, its name, its data source and why
    (``login_refused``, ``unreachable`` or ``failed``), nothing else, so ``args`` always means what the server ran."""
    return tool_entry(name, None, data_source, None, None, None, None, None, None, error)


_TOOL_CALL_OUTCOMES = ("answered", "error")


def tool_call_line(ts, trace_id, space, airlock, version, revision, user, client, outcome, tool: dict, duration_ms,
                   *, borrower: dict | None = None) -> dict:
    """``ToolCallLine``: a call relayed from the door, or from the lending entry, to the version's tools, ``tool`` its
    one entry (:func:`tool_entry`). It has no conversation, question, answer, reason, evidence, verifiers, figures,
    grounding or model, so its text is its call's arguments alone, sealed as an exchange's are, as ``tools[0].args``;
    ``text`` follows ``borrower`` on a lent call's line, else ``client``. ``outcome`` is ``answered`` when the tool
    server returned a result, an empty one included, ``error`` when the call failed: ``ValueError`` for any other,
    which the schema has no line for.

    ``borrower`` is the airlock a call the lending entry relayed came from, as :func:`borrower` makes it, written right
    after ``client``, ``ValueError`` for any other; None on a line of the door, which then has no such key at all, so
    its bytes stay those every reader of the trail already takes."""
    if outcome not in _TOOL_CALL_OUTCOMES:
        raise ValueError("a tool call is answered or an error")
    line = {"ts": instant(ts), "event": "tool_call", "trace_id": trace_id, "space": space, "airlock": airlock,
            "version": version, "revision": revision, "user": user, "client": client}
    if borrower is not None:
        line["borrower"] = _checked_borrower(borrower)
    line.update({"outcome": outcome, "tools": [tool], "duration_ms": duration_ms})
    return line


_ERROR_CODES = {prompts.ERROR_MODEL_UNAVAILABLE: "llm_unavailable", prompts.ERROR_NO_MODEL_ENDPOINT: "no_model_endpoint"}


class ExchangeAudit:
    """What one exchange's line is made of, gathered from its events and its model calls. A borrowed call's
    ``tool_call`` carries its lender under ``_lender``, as :func:`lender` makes it, which the browser never gets; the
    ``evidence`` of a tool's result of passages carries ``_tool_passages`` True, its ``row_count`` their number, which
    the browser never gets either, and its entry then holds ``passages`` and a null ``rows``; a ``tool_error`` whose
    ``call_id`` is None is a borrowed tool the exchange did not offer, which goes into ``unavailable`` and never into
    ``tools``."""

    def __init__(self, airlock, user: str | None, client: str | None, conversation: str | None, question: str, *,
                 request_format: RequestFormat = CHAT):
        self.airlock = airlock
        self.user = user
        self.client = client
        # Read here, before the exchange runs: a request_format of None raises now, not when the line is built after
        # the exchange, which would lose its line
        self.format = request_format.format
        self.caller_system_text = request_format.caller_system_text
        self.conversation = conversation
        self.question = question
        self.tools: dict[str, dict] = {}
        self.arguments: dict[str, dict] = {}
        # The borrowed tools the exchange did not offer, in the order it told of them
        self.unavailable: list[dict] = []
        self.evidence: list[str] = []
        self.referenced: set[str] = set()
        self.verifiers: list[dict] = []
        self.answer: str | None = None
        self.figures: dict | None = None
        self.grounding: dict | None = None
        self.failure: str | None = None
        self.model_name: str | None = None
        self.model_calls = 0
        self.input_tokens: int | None = None
        self.output_tokens: int | None = None

    def accept(self, event: dict) -> None:
        kind = event["type"]
        if kind == "tool_call":
            # A failed call has no evidence: its rules and fingerprint stay None, not [] and "", which would say the
            # tool server applied nothing. A borrowed call's lender is its own, known before it is made, right after
            # its name, and kept whatever comes of the call
            entry = {"name": event["tool"]}
            if event.get("_lender") is not None:
                entry["lender"] = _checked_lender(event["_lender"])
            entry.update({"args": None, "data_source": None, "rows": None, "rule_version": None, "rules": None,
                          "obligations_hash": None, "sql_hash": None, "rows_hash": None, "error": None})
            self.tools[event["id"]] = entry
            self.arguments[event["id"]] = event["args"]
        elif kind == "evidence":
            self.evidence.append(event["id"])
            tool = self.tools.get(event["call_id"])
            if tool is not None:
                # A tool's passages are counted as passages, never as rows: the line says which it got
                passages = event.get("_tool_passages") is True
                tool.update(args=self.arguments.get(event["call_id"]), data_source=event["data_source"],
                            rows=None if passages else event["row_count"], rule_version=event["rule_version"],
                            rules=event["rules"], obligations_hash=event.get("_obligations_hash"),
                            sql_hash=event["sql_hash"], rows_hash=event.get("_rows_hash"))
                if passages:
                    # On this entry alone, right after rows as Java writes it, so no other entry's bytes change
                    self.tools[event["call_id"]] = _after(tool, "rows", "passages", event["row_count"])
        elif kind == "tool_error" and event["call_id"] is None:
            # A borrowed tool the exchange did not offer was never called: it has no call id, and no entry of the
            # calls, which count what the model ran
            self.unavailable.append(unavailable(event["tool"], event["error"]))
        elif kind == "tool_error":
            tool = self.tools.get(event["call_id"])
            if tool is not None:
                tool.update(data_source=event.get("_data_source"), error=event["error"])
        elif kind == "answer_chunk":
            self.answer = (self.answer or "") + event["content"]
        elif kind == "verification":
            self.verifiers += [{"name": v["handler"], "verdict": v["status"]} for v in event["verdicts"]]
        elif kind == "error":
            self.failure = self.failure or _ERROR_CODES.get(event["message"], "internal")
        elif kind == "done":
            p = event["provenance"]
            self.figures = {k: p[k] for k in ("sourced", "computed", "unsourced", "mismatch")}
            self.referenced |= _referenced_by(event)
            self.grounding = {k: event[k] for k in ("segments", "figures", "tables", "quotes")}

    def failed_with(self, reason: str) -> None:
        self.failure = reason

    def model_called(self, name: str | None) -> None:
        """Before the call: a failed one counts too."""
        self.model_calls += 1
        self.model_name = name or self.model_name

    def model_answered(self, input_tokens: int | None, output_tokens: int | None) -> None:
        if input_tokens is not None:
            self.input_tokens = (self.input_tokens or 0) + input_tokens
        if output_tokens is not None:
            self.output_tokens = (self.output_tokens or 0) + output_tokens

    def to_line(self, began: datetime, duration_ms: int, trace_id: str | None) -> dict:
        said = self.answer
        if self.failure is not None or said is None:
            outcome = "error"
        else:
            outcome = "dont_know" if is_dont_know(said) else "answered"
        error = outcome == "error"
        a = self.airlock
        return _line(began, "exchange", trace_id, a.space, a.id, a.version, a.revision, self.user, self.client,
                     self.conversation, self.question, said, outcome, (self.failure or "internal") if error else None,
                     list(self.tools.values()), self._cited(said), self.verifiers,
                     None if error else self.figures, None if error else self.grounding,
                     {"provider": a.model, "name": self.model_name, "calls": self.model_calls,
                      "input_tokens": self.input_tokens, "output_tokens": self.output_tokens},
                     duration_ms, format=self.format, caller_system_text=self.caller_system_text,
                     unavailable=self.unavailable)

    def _cited(self, said: str | None) -> list[str]:
        named = set(_CITATION.findall(said)) if said is not None else set()
        named |= self.referenced
        return [e for e in self.evidence if e in named]


def _after(entry: dict, key: str, new: str, value) -> dict:
    """The entry with ``new`` set to ``value`` right after ``key``, every other key in its place."""
    placed = {}
    for name, held in entry.items():
        placed[name] = held
        if name == key:
            placed[new] = value
    return placed


def _referenced_by(done: dict) -> set[str]:
    ids = set()
    for figure in done["figures"]:
        if figure.get("status") in ("sourced", "computed"):
            if figure.get("source"):
                ids.add(figure["source"]["evidence"])
            computed = figure.get("computed") or {}
            ids |= {operand["evidence"] for operand in computed.get("of") or []}
            if computed.get("by"):
                ids.add(computed["by"]["evidence"])
    ids |= {t["evidence"] for t in done["tables"] if t.get("status") == "sourced"}
    ids |= {q["evidence"] for q in done["quotes"] if q.get("status") == "quoted"}
    return ids


_ROW_VALUES = ("value", "subject", "period", "unit")


def strip_row_values(node):
    """``AuditLog.stripRowValues``: what a cell held stays with the rows, at any depth."""
    if isinstance(node, dict):
        return {k: strip_row_values(v) for k, v in node.items() if k not in _ROW_VALUES}
    if isinstance(node, list):
        return [strip_row_values(v) for v in node]
    return node


# Labels in Micrometer's order, alphabetical, so the exposition reads as the Java pod's.
EXCHANGES = Counter("aisolate_exchanges", "Requests to a version by outcome", ["airlock", "version", "outcome"])
REFUSALS = Counter("aisolate_refusals", "Refusals with a 403 by reason", ["airlock", "version", "reason"])
TOOL_CALLS = Counter("aisolate_tool_calls", "Tool calls the model made", ["airlock", "version", "tool"])
DURATION = Histogram("aisolate_exchange_duration_seconds", "Exchanges from admission to the last event",
                     ["airlock", "version"], buckets=(0.5, 1, 2, 5, 10, 20, 30, 60, 120, 240, 480))
DOOR_CALLS = Counter("aisolate_door_calls", "Calls the door relayed to the version's tools",
                     ["airlock", "version", "tool", "outcome"])
LENDING_CALLS = Counter("aisolate_lending_calls", "Calls the lending entry relayed to the version's tools",
                        ["airlock", "version", "borrower", "tool", "outcome"])
LENDING_REFUSALS = Counter("aisolate_lending_refusals", "Calls the lending entry refused",
                           ["airlock", "version", "borrower", "reason"])
BORROWING_CALLS = Counter("aisolate_borrowing_calls", "Borrowed calls an exchange made",
                          ["airlock", "version", "lender", "tool", "outcome"])
BORROWING_UNAVAILABLE = Counter("aisolate_borrowing_unavailable", "Borrowed tools an exchange did not offer",
                                ["airlock", "version", "lender", "tool", "reason"])
BUFFERED = Gauge("aisolate_audit_buffered_bytes", "Audit lines not yet handed to the backend")
DROPPED = Counter("aisolate_audit_dropped", "Audit lines dropped")


class AuditSink:
    """Hands every line to the ingest in order, one file per line on the pod's emptyDir; one sender
    thread sends the oldest, retries with backoff, deletes it once taken (``AuditSink.java``)."""

    def __init__(self, url: str | None, token_file: str | None, directory: str | None, max_bytes: int,
                 fail_closed: bool, first_backoff: float = 0.5, max_backoff: float = 30.0, drain: float = 10.0):
        self.url = url or None
        self.token_file = Path(token_file) if token_file else None
        self.dir = Path(directory) if directory else None
        self.max_bytes = max_bytes
        self.fail_closed = fail_closed
        self.first_backoff = first_backoff
        self.max_backoff = max_backoff
        self.drain = drain
        self.bytes = 0
        self._next = 0
        self._lock = threading.Lock()
        self._wake = threading.Event()
        self._closing = False
        self._sender: threading.Thread | None = None

    @property
    def enabled(self) -> bool:
        return self.url is not None

    def start(self) -> None:
        if not self.enabled:
            return
        self.dir.mkdir(parents=True, exist_ok=True)
        for file in self.dir.iterdir():
            if file.name.endswith(".tmp"):
                file.unlink()  # a write that never finished: its exchange never answered either
            elif file.name.endswith(".json"):
                self._next = max(self._next, int(file.name[: -len(".json")]) + 1)
                self.bytes += file.stat().st_size
        BUFFERED.set(self.bytes)
        self._sender = threading.Thread(target=self._run, name="audit-sink", daemon=True)
        self._sender.start()

    def accepting(self) -> bool:
        return not self.enabled or not self.fail_closed or self.bytes < self.max_bytes

    def offer(self, line: str) -> bool:
        if not self.enabled:
            return True
        with self._lock:
            if not self.fail_closed and self.bytes >= self.max_bytes:
                return False
            data = line.encode("utf-8")
            sequence = self._next
            self._next += 1
            tmp = self.dir / f"{sequence}.tmp"
            try:
                tmp.write_bytes(data)
                tmp.replace(self.dir / f"{sequence:019d}.json")
            except OSError as e:
                log.error("audit line %d could not be buffered: %s", sequence, type(e).__name__)
                return False
            self.bytes += len(data)
            BUFFERED.set(self.bytes)
        self._wake.set()
        return True

    def close(self) -> None:
        if self._sender is None:
            return
        self._closing = True
        self._wake.set()
        self._sender.join(self.drain)
        if self.bytes > 0:
            log.error("audit trail: %d bytes of lines not handed over at shutdown", self.bytes)

    def _oldest(self) -> Path | None:
        # ponytail: lists the directory per send; an index in memory if buffers grow to many thousands.
        files = sorted(f for f in self.dir.iterdir() if f.name.endswith(".json"))
        return files[0] if files else None

    def _run(self) -> None:
        backoff = self.first_backoff
        with httpx2.Client(timeout=httpx2.Timeout(10.0, connect=5.0)) as http:
            while True:
                try:
                    file = self._oldest()
                    if file is None:
                        if self._closing:
                            return
                        self._wake.wait(1.0)
                        self._wake.clear()
                        continue
                    delivery = self._deliver(http, file)
                    if delivery == "retry":
                        if self._closing:
                            return
                        time.sleep(backoff)
                        backoff = min(backoff * 2, self.max_backoff)
                        continue
                    size = file.stat().st_size
                    file.unlink()
                    with self._lock:
                        self.bytes -= size
                        BUFFERED.set(self.bytes)
                    backoff = self.first_backoff
                except OSError:
                    log.exception("audit sink stopped: its buffer cannot be read")
                    return

    def _deliver(self, http: httpx2.Client, file: Path) -> str:
        try:
            token = self.token_file.read_text(encoding="utf-8").strip()
            response = http.post(self.url, content=file.read_bytes(),
                                 headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"})
        except (httpx2.HTTPError, OSError) as e:
            log.warning("audit ingest unreachable (%s); retrying", type(e).__name__)
            return "retry"
        if response.status_code in (200, 201):
            return "taken"
        if response.status_code == 400:
            # Never acceptable, so never retried: it would hold back every line after it. It leaves the trail as a
            # dropped line does, so it is counted as one: the log alone alerts nobody.
            DROPPED.inc()
            log.error("audit line %s refused by the backend: %s", file.name, response.text)
            return "refused"
        log.warning("audit ingest answered %d; retrying", response.status_code)
        return "retry"


def _java(value) -> str:
    """A value as SLF4J writes it into the Java airlock's log: null for None."""
    return "null" if value is None else str(value)


def text_mode(value: str | None) -> str:
    """``AuditText.of``: the install's ``platform.audit.text`` as the controller renders it, ``AISOLATE_AUDIT_TEXT``.
    None or blank is ``"sealed"``, so an absent setting never makes an install clear; blank as Java's ``isBlank`` reads
    it, whitespace by ``Character.isWhitespace``, which a no-break space is not. Otherwise exactly ``"sealed"`` or
    ``"clear"``: a near miss (``Clear``, ``" clear"``) is neither.

    ``ValueError`` for any other value, naming it: a setting, never a person's text. It stops the pod's start."""
    if value is None or not java_strip(value):
        return "sealed"
    if value in ("sealed", "clear"):
        return value
    raise ValueError(f'AISOLATE_AUDIT_TEXT must be sealed or clear, not "{value}"')


class AuditLog:
    """Each line to stdout (unless off; always without an ingest) and to the sink; metrics from it.

    A pod with an ingest seals, unless its install is a development one (``platform.audit.text: clear``): every line it
    writes, wherever it goes, has its text sealed with the asker's key (:func:`seal.seal`), which admission took through
    :meth:`sealing_key`. Without that key it writes nothing and counts the drop: a sealing pod never writes a clear
    line. A pod that does not seal writes its lines with ``"text":"clear"``, and asks for no key: a pod without an
    ingest, which has no backend to have a key from, whatever the setting says, and a development install's pod with
    one, to stdout, its buffer and the backend alike. Which of these it is comes from its own configuration alone,
    never from a caller.

    The metrics are counted from the line whether it was written or dropped: ``aisolate_exchanges`` by outcome
    (refusals included, the door's and the lending entry's too), ``aisolate_refusals`` by reason,
    ``aisolate_tool_calls`` by tool and ``aisolate_exchange_duration_seconds``; an exchange's borrowed call counts in
    ``aisolate_tool_calls`` as any call, and once more in ``aisolate_borrowing_calls``, by lender (the lending airlock's
    id), tool (its documents' name) and outcome (``answered`` or its error word), and each tool its line reports
    unavailable in ``aisolate_borrowing_unavailable`` alone, by lender, tool and reason; a call the door relayed counts
    in ``aisolate_door_calls`` alone, by tool and outcome; a call the lending entry relayed counts in
    ``aisolate_lending_calls`` alone, by borrower (the borrowing airlock's id), tool and outcome, and one it refused
    once more in ``aisolate_lending_refusals``, by borrower and reason. Every label comes from a closed set: the served
    version's names, its tools (a borrowed one's name among them, and so the airlock it names), the airlocks it lends
    to, the enums; a refused call's tool is the caller's text, so it labels nothing. ``aisolate_audit_dropped`` counts
    the lines not kept."""

    def __init__(self, sink: AuditSink, stdout: bool = True, out=None, keys: AuditKeys | None = None,
                 fail_closed: bool = True, text: str = "sealed"):
        """``keys`` are the asker's keys, enabled exactly when the pod :attr:`seals`. ``fail_closed`` is
        ``platform.audit.failClosed``: when the key cannot be had, refuse the request (True) or answer it and drop its
        line (False). ``text`` is the install's mode as :func:`text_mode` read it: with an ingest, ``"sealed"`` seals
        every line and ``"clear"`` writes it in clear; without one, every line is clear whatever it says.

        ``ValueError`` for a ``text`` that is no mode, and for keys where the pod does not seal, or none where it
        does."""
        if text not in ("sealed", "clear"):
            # A mode, never a setting: a string can be a near miss, which with an ingest and no keys would write clear
            raise ValueError(f"a pod's audit text is sealed or clear, not {text!r}")
        self._seals = sink.enabled and text == "sealed"
        if (keys is not None and keys.enabled) != self._seals:
            # A pod with keys it will not seal with would ask the backend for them all the same, and one that seals
            # without them would drop every line
            raise ValueError("keys go exactly with a pod that seals: an ingest and sealed text")
        self.sink = sink
        self.stdout = stdout or not sink.enabled
        self.out = out or sys.stdout
        self.keys = keys
        self.fail_closed = fail_closed
        self._lock = threading.Lock()

    def accepting(self) -> bool:
        return self.sink.accepting()

    @property
    def seals(self) -> bool:
        """Whether every line is sealed: an ingest, and the install's text sealed."""
        return self._seals

    def kept_sealing_key(self, subject: str) -> SealingKey | None:
        """The asker's key when this pod seals and keeps it, else None, which only :meth:`sealing_key` can then turn
        into a key. Never asks the backend, so never blocks on it."""
        return self.keys.kept_key_of(subject) if self.seals else None

    def sealing_key(self, space: str, airlock: str, version: str, subject: str) -> SealingKey | None:
        """None when this pod does not seal, without asking the backend, and when the key cannot be had and the pod
        does not fail closed; ``AuditKeyUnavailable`` when it does. ``subject`` is the token's ``sub``: the person the
        line is sealed for. Blocking, as :meth:`AuditKeys.key_of` is."""
        if not self.seals:
            return None
        try:
            return self.keys.key_of(space, airlock, version, subject)
        except AuditKeyUnavailable as unavailable:
            # Names the version, never the person
            log.warning("no audit key for an asker of %s/%s/%s (%s): %s", space, airlock, version, unavailable,
                        "the request is refused" if self.fail_closed else "its line will be dropped")
            if self.fail_closed:
                raise
            return None

    def record(self, line: dict, key: SealingKey | None = None) -> None:
        """A sealing pod: sealed with ``key``; without one, nothing is written and ``aisolate_audit_dropped`` counts it.
        Any other pod: the clear line, whatever ``key`` is.

        Never raises: the exchange is over, and a line that cannot be written must not undo it. A line that cannot be
        built or sealed is dropped and counted like one without a key, never written in clear instead."""
        try:
            if self.seals and key is None:
                self._drop(line, "no audit key for its asker")
            else:
                if line.get("grounding") is not None:
                    line = {**line, "grounding": strip_row_values(line["grounding"])}
                # As the Java pod prints and buffers it: a lone surrogate, in a clear line's question or in any
                # readable field, is a ?.
                text = jsonw.utf8_text(jsonw.dumps(seal.seal(line, key) if self.seals else seal.clear(line)))
                if self.stdout:
                    with self._lock:
                        self.out.write(text + "\n")
                        self.out.flush()
                if not self.sink.offer(text):
                    self._drop(line, "the buffer is full")
        except Exception as unwritable:  # noqa: BLE001 - whatever failed, the line is dropped and counted
            # The type alone, never a traceback: a message could quote what was said
            self._drop(line, f"it could not be written ({type(unwritable).__name__})")
        self._count(line)

    @staticmethod
    def _drop(line: dict, why: str) -> None:
        """The pod's own log, not the trail: names the request, never what was said."""
        DROPPED.inc()
        log.error("audit line for %s/%s dropped: %s", _java(line.get("space")), _java(line.get("airlock")), why)

    @staticmethod
    def _count(line: dict) -> None:
        airlock, version = line["airlock"], line["version"]
        # The key alone says the call was lent: the builders write no borrower as absent and refuse any audit.borrower
        # would not make. Labelled by the borrowing airlock alone: the airlocks a version lends to are a closed set, the
        # version a borrowing pod states is not
        lent = "borrower" in line
        lent_to = line["borrower"]["airlock"] if lent else None
        if line["event"] == "tool_call":
            # By the version's tool: neither the door nor the lending entry relays a call to a tool the version does
            # not serve
            tool = line["tools"][0]["name"]
            if lent:
                LENDING_CALLS.labels(airlock=airlock, version=version, borrower=lent_to, tool=tool,
                                     outcome=line["outcome"]).inc()
            else:
                DOOR_CALLS.labels(airlock=airlock, version=version, tool=tool, outcome=line["outcome"]).inc()
            return
        EXCHANGES.labels(airlock=airlock, version=version, outcome=line["outcome"]).inc()
        if line["event"] == "refusal":
            REFUSALS.labels(airlock=airlock, version=version, reason=line["reason"]).inc()
            # Never by the tool the refused call named: that is the caller's text, no closed set
            if lent:
                LENDING_REFUSALS.labels(airlock=airlock, version=version, borrower=lent_to,
                                        reason=line["reason"]).inc()
            return
        for tool in line["tools"]:
            TOOL_CALLS.labels(airlock=airlock, version=version, tool=tool["name"]).inc()
            # By the lending airlock and the tool's documents' name, of the version's own spec.tools; a call that
            # failed by its error word, of the words a borrowed call fails with
            if "lender" in tool:
                BORROWING_CALLS.labels(airlock=airlock, version=version, lender=tool["lender"]["airlock"],
                                       tool=tool["name"],
                                       outcome="answered" if tool["error"] is None else tool["error"]).inc()
        # By the airlock the tool's name says lends it, which borrowed.json need not name, since a tool not lent is one
        # of these: the name is of the version's spec.tools all the same
        for tool in line.get("unavailable", []):
            BORROWING_UNAVAILABLE.labels(airlock=airlock, version=version,
                                         lender=BorrowedTool.parse(tool["name"]).airlock, tool=tool["name"],
                                         reason=tool["error"]).inc()
        DURATION.labels(airlock, version).observe(line["duration_ms"] / 1000)
