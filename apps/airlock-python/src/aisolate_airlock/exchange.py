"""One chat exchange (``ChatExchange``, ``AgentLoopService``, ``HandlerChain``): the prompt, the handlers
around the model, the tool-calling loop and its budget, the answer in the format and its grounding, the
events the browser sees and the audit line every outcome passes through."""

from __future__ import annotations

import json
import logging
import re
import time
from collections.abc import Callable
from contextlib import contextmanager
from dataclasses import dataclass, field
from datetime import UTC, datetime

import anyio
from aisolate import AirlockRef, Answer, Conversation, Evidence, LlmError, Passage, Principal, Status, Verdict
from aisolate.build import Handler
from aisolate_runtime import borrowed as borrowed_file
from aisolate_runtime.borrowed import Entry
from aisolate_runtime.config import BorrowedTool
from aisolate_runtime.telemetry import without_messages
from opentelemetry import trace

from aisolate_airlock import answer_format, audit, jsonw, mcp_client, prompts, tracing
from aisolate_airlock.answer_format import java_strip
from aisolate_airlock.conversations import OpenConversation
from aisolate_airlock.evidence import (Labels, OutsidePassages, ToolEvidence, holds_passages, outside_passages,
                                       outside_rows)
from aisolate_airlock.grounding import Call, GroundedAnswer, Grounding, Passages, Rows
from aisolate_airlock.grounding import number as grounding_number
from aisolate_airlock.lenders import Listed, NotLent, Unreachable
from aisolate_airlock.llm import ModelUnavailable
from aisolate_airlock.mcp_client import ToolCallFailedException, ToolSpec
from aisolate_airlock.seal import SealingKey

log = logging.getLogger("aisolate_airlock.exchange")

MAX_TOOL_CALLS_PER_EXCHANGE = 3
# The longest the lists of an exchange's lending airlocks may take, together, in seconds
LIST_BUDGET = 3.0
# The longest a borrowed call may take, in seconds: what the own tool server's client is given
CALL_TIMEOUT = 20.0
_CONTEXT_TAG = re.compile(r"<\s*/?\s*context\s*>", re.IGNORECASE | re.ASCII)

COULD_NOT_COMPLETE = {"message": prompts.ERROR_COULD_NOT_COMPLETE, "type": "error"}
NO_MODEL_ENDPOINT = {"message": prompts.ERROR_NO_MODEL_ENDPOINT, "type": "error"}
MODEL_UNAVAILABLE = {"message": prompts.ERROR_MODEL_UNAVAILABLE, "type": "error"}


@dataclass(frozen=True)
class Airlock:
    """One airlock version as the runtime needs it (``AirlockDefinition``)."""

    space: str
    id: str
    version: str
    """The version's label within its airlock, for example ``v1``: the chat path's segment and ``_meta.version``."""
    revision: str
    model: str
    roles: tuple[str, ...]
    callers: tuple[str, ...]
    tools: tuple[str, ...]
    data_sources: tuple[str, ...]
    system_prompt: str
    context_preparators: tuple[str, ...] = ()
    memories: tuple[str, ...] = ()
    verifiers: tuple[str, ...] = ()
    description: str = ""
    clients: tuple[str, ...] = ()
    """Machine clients admitted by azp alone, without an e-mail."""
    keeps_conversations: bool = False
    """Whether its airlock keeps each person's conversations: off unless its document says so."""
    tool_callers: tuple[str, ...] = ()
    """The OAuth clients, by their exact ``azp``, that may call its tools through its door: none, no door."""
    borrowed: tuple[BorrowedTool, ...] = ()
    """The tools other airlocks lend it, in its ``spec.tools`` order: never among ``tools``, never at its door."""
    testers: tuple[str, ...] | None = field(kw_only=True)
    """A draft's testers by e-mail, none for a draft nobody can ask; None for a version that is no draft.
    Named at every construction: a default would read a forgotten list as no draft, open to everyone its
    airlock admits."""

    @property
    def pin(self) -> dict:
        return {"airlock": self.id, "version": self.version, "revision": self.revision}


_WORDS = {"contextPreparator": "context preparator", "conversationMemory": "memory", "answerVerifier": "verifier"}


def resolve_handlers(candidates: list[Handler], airlock: Airlock) -> tuple[list[Handler], ...]:
    """``HandlerChain.resolve``: the listed handlers per stage, each exactly one of the code's, by order then name."""

    def select(stage: str, names) -> list[Handler]:
        chosen = []
        for name in names:
            named = [c for c in candidates if c.stage == stage and c.name == name]
            if not named:
                raise RuntimeError(f"no {_WORDS[stage]} {name} in the code of {airlock.space}/{airlock.id}")
            if len(named) > 1:
                raise RuntimeError(f"handler {name} is declared twice")
            chosen.append(named[0])
        return sorted(chosen, key=lambda h: (h.order, h.name))

    return (select("contextPreparator", airlock.context_preparators),
            select("conversationMemory", airlock.memories),
            select("answerVerifier", airlock.verifiers))


class DeadlineExceeded(Exception):
    pass


class IllegalStateException(RuntimeError):
    """Named as Java's: a verifier that adds evidence gets the WARN note ``verifier failed: IllegalStateException``."""


class ExchangeFailed(Exception):
    def __init__(self, error: dict):
        super().__init__(error["message"])
        self.error = error


@dataclass(frozen=True)
class _Llm:
    """The SDK's ``Llm``: one catalog entry, its tokens counted under the exchange's airlock and version."""

    client: object
    airlock: str
    version: str

    def embed(self, text):
        return self.client.embed(text, self.airlock, self.version)

    def chat(self, prompt: str) -> str:
        return self.client.ask(prompt, self.airlock, self.version)


class NoDataSource(ValueError):
    """``data_source(id)`` with an id the airlock lacks."""


# Wrong names in code: their messages hold no data, so they are logged whole; any other exception by type only.
_PLAIN = (LlmError, NoDataSource)


def _why(failed: Exception) -> str:
    return f": {failed}" if isinstance(failed, _PLAIN) else f" with {type(failed).__name__}"


class Manager:
    """``AIsolateManager`` for one exchange: no token, no key, no credential."""

    def __init__(self, principal: Principal, airlock: AirlockRef, pools=None, llms=None):
        self._principal = principal
        self._airlock = airlock
        self._pools = pools
        self._llms = llms or {}

    @property
    def principal(self) -> Principal:
        return self._principal

    @property
    def airlock(self) -> AirlockRef:
        return self._airlock

    def llm(self, id: str) -> _Llm:
        if id not in self._llms:
            raise LlmError(f"no model named {id} in this airlock's space or globally")
        return _Llm(self._llms[id], self._airlock.airlock, self._airlock.version)

    @contextmanager
    def data_source(self, id: str):
        if self._pools is None or id is None or id not in self._pools.ids:
            raise NoDataSource(f"{self._airlock.space}/{self._airlock.airlock} has no data source {id}")
        span = trace.get_current_span()
        if (getattr(span, "attributes", None) or {}).get("aisolate.handler") is not None:
            span.set_attribute("aisolate.data_source", id)
        with self._pools.connect(id) as connection:
            yield connection

    @property
    def log(self) -> logging.Logger:
        return logging.getLogger("aisolate.handlers")


def _java_list(items) -> str:
    return "[" + ", ".join(items) + "]"


def _declared(input_schema: str) -> set[str]:
    try:
        return set((json.loads(input_schema).get("properties") or {}).keys())
    except (ValueError, AttributeError):
        return set()


def applied(sent: dict, declared: set[str], rows: int) -> dict:
    """``ChatExchange.applied``: the arguments a caption shows, those the schema declares and the query applied."""
    shown = {}
    for name, value in sent.items():
        empty = value is None or (isinstance(value, str) and not java_strip(value)) or (
            isinstance(value, (list, dict)) and not value)
        number = grounding_number(value)
        unreached = name == "limit" and number is not None and int(number) > rows
        if name in declared and not empty and not unreached:
            shown[name] = value
    return shown


class ChatExchange:
    """The SDK's ``Exchange`` for the handlers, and everything AIsolate does around the model."""

    def __init__(self, airlock: Airlock, tool_server, model, emit: Callable[[dict], None], deadline: float,
                 bearer: str, audit_: audit.ExchangeAudit, conversation: Conversation, lenders=None):
        """``lenders`` are the lending entries of the tools other airlocks lend the version
        (:class:`~aisolate_airlock.lenders.Lenders`); None lends nothing and reads no file."""
        self.airlock = airlock
        self._conversation = conversation
        self.tool_server = tool_server
        self.lenders = lenders
        self.model = model
        self.emit = emit
        self.deadline = deadline
        self.bearer = bearer
        self.audit = audit_
        self.offered: list = []
        # Each borrowed tool offered, by the name the model is offered it under: the entry of borrowed.json the
        # exchange read as it opened, whose url and secret its call uses
        self.borrowed: dict[str, tuple[BorrowedTool, Entry]] = {}
        # An own tool offered under a borrowed one's name, which the controller refuses to deploy
        self.two_under_one_name = False
        self.declared: dict[str, set[str]] = {}
        self.messages: list[dict] = []
        self.browser_evidence: list[dict] = []
        self._question = ""
        self.contexts: list[str] = []
        self.passage_blocks: list[str] = []
        self.retained: dict[str, Evidence] = {}
        self.citable_rows: dict[str, Rows] = {}
        self.citable_passages: dict[str, Passages] = {}
        self.row_handles = 0
        self.tool_results_for_model: dict[str, str] = {}
        self.tool_failures = 0
        # Failed calls whose data source refused the login or could not be reached.
        self.data_failures = 0
        self.tool_calls_attempted = 0
        # What each call that returned evidence returned, by tool and arguments: a repeat is answered from it.
        self.answered_calls: dict[str, str] = {}
        self.passages_added = 0
        self.sealed = False

    # ── the SDK's Exchange ──

    @property
    def question(self) -> str:
        return self._question

    @property
    def conversation(self) -> Conversation:
        return self._conversation

    def add_evidence(self, source: str, passages) -> str | None:
        self._require_context_stage()
        if not passages:
            return None
        evidence_id = f"ev-{len(self.browser_evidence) + 1}"
        block = "".join(f"\n\n[{evidence_id}, passage {i}] {p.title}, {p.section}\n{p.body}"
                        for i, p in enumerate(passages, 1))
        content_json = jsonw.dumps([{"title": p.title, "section": p.section, "body": p.body} for p in passages])
        for_browser = {"id": evidence_id, "call_id": None, "tool": source, "entity": source,
                       "row_count": len(passages), "columns": ["title", "section"], "rule_version": "",
                       # A handler's, never an outside tool server's
                       "rules": [], "sql_hash": "", "data_source": None, "outside": False, "type": "evidence"}
        self.browser_evidence.append(for_browser)
        self.retained[evidence_id] = Evidence(evidence_id, source, content_json)
        self.citable_passages[evidence_id] = Passages(evidence_id, [Passage(p.title, p.section, p.body)
                                                                    for p in passages])
        self.passage_blocks.append(block)
        self.passages_added += len(passages)
        self.emit(for_browser)
        return evidence_id

    def add_context(self, text: str) -> None:
        self._require_context_stage()
        if text is not None and java_strip(text):
            self.contexts.append(java_strip(text))

    @property
    def evidence(self) -> list[Evidence]:
        return list(self.retained.values())

    def _require_context_stage(self) -> None:
        if self.sealed:
            raise IllegalStateException("the exchange accepts evidence and context only during context preparation"
                               " (prepare and recall)")

    # ── the messages the model is sent ──

    async def open(self, message: str, handlers, manager) -> list[dict]:
        """Asks the tool server which tools it serves and keeps the airlock's, offers the tools other airlocks lend it
        (:meth:`_offer_borrowed_tools`), runs the handlers and writes the first messages the model will see.

        Gate 3 is structural from here on: only the airlock's own tools and the borrowed tools its lending airlocks
        list for the person are offered, and a name the model invents is answered, never run (:meth:`ask`)."""
        self._question = message
        if self.airlock.tools:
            for spec in await self.tool_server.list_tools(self.bearer, self.airlock.pin):
                if spec.name in self.airlock.tools:
                    self.offered.append(spec)
                    self.declared[spec.name] = _declared(spec.input_schema)
        await self._offer_borrowed_tools()
        preparators, memories, _ = handlers
        for handler in preparators:
            await self._run_handler(handler, "context_prep", tracing.PRE_LLM,
                                    lambda h=handler: h.instance.prepare(self, manager))
        for handler in memories:
            await self._run_handler(handler, "memory_recall", tracing.PRE_LLM,
                                    lambda h=handler: h.instance.recall(self, manager))
        self.sealed = True
        self.messages.append({"role": "system", "content": prompts.PLATFORM_PREAMBLE + "\n\n"
                              + self.airlock.system_prompt + "\n\n" + prompts.ANSWER_FORMAT_INSTRUCTION})
        context = ""
        if self.contexts:
            context += "\n\nContext for this question:" + "".join("\n\n" + t for t in self.contexts)
        if self.passage_blocks:
            context += "\n\nDocuments for this question, each under its evidence id:" + "".join(self.passage_blocks)
        if context:
            # A document holding the delimiter would close the block, its rest read as the user's words.
            self.messages.append({"role": "user",
                                  "content": "<context>" + _CONTEXT_TAG.sub("[context]", context) + "\n</context>"})
        self.messages.append({"role": "user", "content": message})
        return self._within_budget()

    # ── borrowed tools: offered after the own ones, each unavailable one told before the model ──

    async def _offer_borrowed_tools(self) -> None:
        """Offers the model each tool the version borrows that its lending airlock lends it and lists for the person,
        after the own tools and in ``spec.tools`` order, and tells the person of each other one with a ``tool_error``
        that has no call id, in the same order, once the lists have ended and before the handlers run (Decisions 2 and
        3).

        borrowed.json is read once, so every tool of the exchange is offered and called from the same file, and read
        anew at the next: nothing of it, of a list or of an answer is kept between exchanges. A tool whose airlock has
        no entry in it, or whose entry does not name it, is ``not_lent`` before any list. Each other airlock is listed
        once, all at the same moment. A tool its list holds is offered; one it lacks is ``not_lent``, as is every tool
        of a list that answered 404; one of an airlock that did not answer in time is ``lender_unreachable``; one of
        any other answer ``failed``. A list that holds no tool at all comes of a person its airlock does not admit, or
        of a lending that lends nothing: the pod cannot tell the two apart, so it offers nothing and says nothing of
        either. A tool a list holds that the version does not list, or that borrowed.json does not name, is offered
        under no name.

        A tool told unavailable is no call: it is not among the exchange's tool calls, no tool failure, and no attempt
        the nudge counts.

        :class:`DeadlineExceeded` when no time is left as the borrowing starts, before borrowed.json is read, so
        nothing is told or sent; or when it went before the lists, which are then not sent."""
        # Each once: the own tools are each offered once however often spec.tools names them
        borrowed_tools = list(dict.fromkeys(self.airlock.borrowed))
        if not borrowed_tools:
            # A version that borrows nothing reads no file and asks no lending airlock
            return
        if self._out_of_time():
            # Before the file is read: what the person is told must not hang on whether a tool needed a list, which a
            # check at the lists alone would make it do
            raise DeadlineExceeded()
        lendings = self.lenders.borrowed() if self.lenders is not None else borrowed_file.NOTHING
        lent: dict[BorrowedTool, Entry] = {}
        for tool in borrowed_tools:
            lending = lendings.lending(tool.airlock)
            if lending is not None and tool.tool in lending.tools:
                lent[tool] = lending
        # Only the airlocks of tools it lends, in spec.tools order: the person's token goes to no other lending entry
        listings = await self._list(list(dict.fromkeys(lent.values())))
        for tool in borrowed_tools:
            lending = lent.get(tool)
            reason = (mcp_client.NOT_LENT if lending is None
                      else self._offer(tool, lending, listings.get(tool.airlock)))
            if reason is not None:
                self.emit({"call_id": None, "tool": tool.name, "error": reason, "type": "tool_error"})

    async def _list(self, lendings: list[Entry]) -> dict:
        """The lists of these lendings, under the ``borrowed tools`` span, whose trace context each list sends, within
        the smaller of :data:`LIST_BUDGET` and the time left; none for none.

        :class:`DeadlineExceeded` when the time went since the borrowing started: nothing is sent, and no tool told
        unavailable for want of a list never asked."""
        if not lendings:
            return {}
        if self._out_of_time():
            raise DeadlineExceeded()
        budget = self._time_left_up_to(LIST_BUDGET)
        with tracing.span("borrowed tools", tracing.describe(self.airlock)):
            return await self.lenders.list(lendings, self.bearer, self.airlock.version, budget)

    def _offer(self, tool: BorrowedTool, lending: Entry, listing) -> str | None:
        """Offers the tool if its airlock's list holds it: None when it is offered, or when the list holds nothing;
        else why it is not offered."""
        if isinstance(listing, Listed):
            return self._offer_if_listed(tool, lending, listing.tools)
        if isinstance(listing, NotLent):
            return mcp_client.NOT_LENT
        if isinstance(listing, Unreachable):
            return mcp_client.LENDER_UNREACHABLE
        # A failed list, or a lending the client gave no listing for, which was not listed as asked
        return mcp_client.FAILED

    def _offer_if_listed(self, tool: BorrowedTool, lending: Entry, listed: tuple[ToolSpec, ...]) -> str | None:
        if not listed:
            return None
        for spec in listed:
            if spec.name == tool.tool:
                # No tool is offered without a description: one the list left out, or left blank, is its documents'
                # name
                described = spec.description if spec.description and java_strip(spec.description) else tool.name
                self.two_under_one_name |= any(offered.name == tool.model_name for offered in self.offered)
                self.offered.append(ToolSpec(tool.model_name, described, spec.input_schema))
                self.borrowed[tool.model_name] = (tool, lending)
                self.declared[tool.name] = _declared(spec.input_schema)
                return None
        return mcp_client.NOT_LENT

    async def _run_handler(self, handler: Handler, stage: str, phase: str, call) -> None:
        with tracing.span(_span_name(handler), {**tracing.describe(self.airlock), "aisolate.handler": handler.name,
                                                "aisolate.stage": phase}) as span:
            before = self.passages_added
            started = time.monotonic()
            try:
                await anyio.to_thread.run_sync(call)
                log.info("handler_ran stage=%s name=%s ms=%d", stage, handler.name, _ms(started))
            except Exception as failed:  # noqa: BLE001 - a developer's handler never fails the exchange
                log.warning("handler %s failed at %s%s", handler.name, stage, _why(failed))
            if phase == tracing.PRE_LLM:
                tracing.tag(span, "aisolate.passages", self.passages_added - before)

    def answered_without_tools(self) -> bool:
        return bool(self.offered) and self.tool_calls_attempted == 0 and not self.browser_evidence

    def nudge_towards_tools(self, reply: str) -> list[dict]:
        self.messages.append({"role": "assistant", "content": reply or ""})
        self.messages.append({"role": "user", "content": prompts.USE_TOOLS_NUDGE})
        return self._within_budget()

    def answer_from_evidence(self) -> list[dict]:
        text = prompts.ANSWER_NOW + "".join(f"\n\n[{i}] {r}" for i, r in self.tool_results_for_model.items())
        self.messages.append({"role": "user", "content": text})
        return self._within_budget()

    # ── the model and its tools ──

    async def _model(self, messages: list[dict], tools=None, schema=None):
        self._within_budget()
        self.audit.model_called(self.model.model)
        reply = await self.model.chat(messages, tools=tools, schema=schema,
                                      airlock=self.airlock.id, version=self.airlock.version)
        self.audit.model_answered(reply.input_tokens, reply.output_tokens)
        return reply

    async def ask(self, messages: list[dict], with_tools: bool = True, schema: str | None = None
                  ) -> tuple[str, bool]:
        """The model and its tool rounds; the rounds stay out of the exchange's messages, as Spring AI's advisor
        keeps them. A request without tools still has each call it asks for answered and counted. Returns the
        reply and whether the budget of tool calls ran out."""
        offered = [{"name": s.name, "description": s.description, "input_schema": s.input_schema}
                   for s in self.offered] if with_tools else []
        names = {s.name for s in self.offered} if with_tools else set()
        borrowed = self.borrowed if with_tools else {}
        if self.two_under_one_name:
            # Which of the two a call ran would hang on the order of a lookup: the exchange fails closed instead
            raise RuntimeError("an own tool and a borrowed one are offered under one name")
        rounds = list(messages)
        calls = 0
        while True:
            reply = await self._model(rounds, tools=offered or None, schema=schema)
            if not reply.tool_calls:
                return reply.text, False
            rounds.append({"role": "assistant", "content": reply.text, "tool_calls": reply.tool_calls})
            for call in reply.tool_calls:
                calls += 1
                if calls > MAX_TOOL_CALLS_PER_EXCHANGE:
                    return reply.text, True
                function = call.get("function") or {}
                name = function.get("name") or ""
                if name in borrowed:
                    tool, lending = borrowed[name]
                    result = await self.run_borrowed(tool, lending, function.get("arguments"))
                elif name in names:
                    result = await self.run_tool(name, function.get("arguments"))
                else:
                    # Gate 3: a name the airlock does not own is answered, never run.
                    self.tool_calls_attempted += 1
                    result = f"Tool not available: {name}"
                rounds.append({"role": "tool", "content": result, "tool_name": name})

    async def run_tool(self, name: str, arguments) -> str:
        """Runs one of the airlock's own tools: MCP ``tools/call``, authorised as the current user, ``_meta`` naming the
        airlock."""
        return await self._run(name, name, None, arguments,
                               lambda args: self.tool_server.call_tool(name, args, self.bearer, self.airlock.pin))

    async def run_borrowed(self, tool: BorrowedTool, lending: Entry, arguments) -> str:
        """Runs one borrowed tool as :meth:`run_tool` runs an own one, a call among the exchange's calls: named as the
        documents name it, ``<airlock>/<tool>``, in its events, its evidence, its caption, the audit line and the pod's
        log, its events carrying its lender for the line. The lending entry is asked for the tool by the lending
        version's name for it, as the current user, within the smaller of :data:`CALL_TIMEOUT` and the time left, and
        never asked again: its failure is the call's, as an own tool's is.

        ``lending`` is the entry of borrowed.json the exchange read as it opened. :class:`DeadlineExceeded` when the
        exchange's budget was spent before the call, which is then neither told nor made, or went while it ran. A
        connector's result is read by :func:`~aisolate_airlock.evidence.outside_rows` or
        :func:`~aisolate_airlock.evidence.outside_passages`, by the lender's kind as borrowed.json names it, never by
        what the result holds."""
        # Taken before the call is told: with no time left the client would send nothing and answer lender_unreachable,
        # and the line would blame a lending airlock that was never asked
        timeout = self._time_left_up_to(CALL_TIMEOUT)
        if timeout <= 0:
            raise DeadlineExceeded()
        # The kind is borrowed.json's, the controller's word, never read from what the lender answers
        lender = audit.lender(lending.space, lending.airlock, lending.version, lending.kind)
        return await self._run(
            tool.name, tool.model_name, lender, arguments,
            lambda args: self.lenders.call(lending, tool.tool, args, self.bearer, self.airlock.version, timeout))

    async def _run(self, name: str, called_as: str, lender: dict | None, arguments, call) -> str:
        """One call: its arguments read, a repeat answered from the first, else numbered, told the browser and made
        under its span, its rows or passages taken; the text the model gets to see. ``name`` is the tool as the events,
        the evidence and the line name it, ``called_as`` as the model named it, which a repeat is told of; ``lender``
        the lending version of a borrowed tool, None for an own one; ``call`` the call itself, awaited with the
        arguments, which returns the evidence text or raises :class:`ToolCallFailedException`."""
        try:
            args = _arguments(arguments)
        except ValueError:
            self.tool_calls_attempted += 1
            self.tool_failures += 1
            return "Error: arguments must be a JSON object"
        key = name + json.dumps(args, sort_keys=True)
        if key in self.answered_calls:
            # A small model asks again for what it already has: answered from the first call, never run twice.
            return prompts.REPEATED_CALL % called_as + "\n\n" + self.answered_calls[key]
        self.tool_calls_attempted += 1
        call_id = f"call-{self.tool_calls_attempted}"
        # The lender rides with the events for the line alone: the browser is sent no key that starts with _
        lent = {} if lender is None else {"_lender": lender}
        self.emit({"id": call_id, "tool": name, "args": args, "type": "tool_call", **lent})
        with tracing.span(f"tool {name}", {**tracing.describe(self.airlock), "aisolate.tool": name,
                                           "aisolate.lender": None if lender is None else lender["airlock"]}) as span:
            started = time.monotonic()
            try:
                text = await call(args)
            except ToolCallFailedException as failed:
                self.tool_failures += 1
                self.data_failures += failed.data_unreadable
                tracing.failed(span, failed)
                # A borrowed call's error names no data source: the lending entry answers a failure with its text alone
                self.emit({"call_id": call_id, "tool": name, "error": failed.error, "type": "tool_error",
                           "_data_source": failed.data_source, **lent})
                return f"Error: {failed}"
            # The lender's kind is borrowed.json's, read as the exchange opened: never the result's
            outside = lender is not None and lender["kind"] == borrowed_file.CONNECTOR
            more = False
            if outside:
                # A connector's result in one of its two forms, rows or passages, or none: nothing in it may set one of
                # AIsolate's marks
                read = outside_rows(text)
                if read is None:
                    passages = outside_passages(text)
                    if passages is None:
                        return self._unreadable(call_id, name, lent)
                    return self._passages_result(call_id, name, lender, key, text, passages, span, started)
                returned, more = read.evidence, read.more
            else:
                try:
                    returned = ToolEvidence.parse(text)
                except ValueError:
                    return self._unreadable(call_id, name, lent)
                # Passages come from a connector alone (design 6.1)
                if holds_passages(text):
                    return self._unreadable(call_id, name, lent)
            evidence_id = f"ev-{len(self.browser_evidence) + 1}"
            for_browser = {"id": evidence_id, "call_id": call_id, "tool": name, "entity": returned.entity,
                           "row_count": returned.row_count, "columns": returned.columns,
                           "rule_version": returned.rule_version, "rules": returned.rules,
                           "sql_hash": returned.sql_hash, "data_source": returned.data_source, "outside": outside,
                           "type": "evidence",
                           # The audit line's alone: the browser learns the rules that matched, not what they bound
                           "_obligations_hash": returned.obligations_hash, "_rows_hash": audit.rows_hash(returned.rows)}
            self.browser_evidence.append(for_browser)
            self.emit(for_browser)
            # A verifier learns whose rows a borrowed tool's are; "" for an own tool's
            self.retained[evidence_id] = Evidence(evidence_id, name, text, "" if lender is None else lender["airlock"])
            by_handle, shown_rows = {}, []
            for row in returned.rows:
                self.row_handles += 1
                handle = f"r{self.row_handles}"
                by_handle[handle] = row
                shown_rows.append({"row": handle, **row})
            self.citable_rows[evidence_id] = Rows(
                evidence_id, Call(name, applied(args, self.declared.get(name, set()), returned.row_count)),
                returned.entity, returned.columns, Labels.NONE if outside else returned.labels, by_handle,
                outside=outside)
            tracing.tag(span, "aisolate.rows", returned.row_count)
            log.info("tool_called tool=%s rows=%d evidence=%s ms=%d", name, returned.row_count, evidence_id,
                     _ms(started))
            if self._out_of_time():
                raise DeadlineExceeded()
            shown = jsonw.dumps({"evidence_id": evidence_id, "row_count": returned.row_count,
                                 # Before the rows, so the model reads it before the list (design 6.1)
                                 **({"more": True} if more else {}), "rows": shown_rows})
            self.tool_results_for_model[evidence_id] = shown
            self.answered_calls[key] = shown
            return shown

    def _passages_result(self, call_id: str, name: str, lender: dict, key: str, text: str, read: OutsidePassages, span,
                         started: float) -> str:
        """A connector's passages as the call's evidence: the second way passages enter an exchange, a tool's result's
        alone. Never through :meth:`add_evidence`, which is the handlers' and closes with the context stage: nothing
        reaches this but the call's own path, so no handler can add evidence once the model was told the context. Their
        text reaches the model, the verifiers (the result as the connector wrote it) and the answer's quotes, and no
        event, line, log line or span: those hold their number, and the line their hash.

        ``read`` is the result as :func:`~aisolate_airlock.evidence.outside_passages` read it, by the lender's kind in
        borrowed.json. Returns what the model is shown: the evidence id, ``more`` when the connector cut the result,
        then each passage with its index. :class:`DeadlineExceeded` when the exchange's budget went while the call was
        running."""
        evidence_id = f"ev-{len(self.browser_evidence) + 1}"
        count = len(read.passages)
        # The browser learns how many passages and from which tool server, never their text
        for_browser = {"id": evidence_id, "call_id": call_id, "tool": name, "entity": read.entity, "row_count": count,
                       "columns": [], "rule_version": None, "rules": None, "sql_hash": None,
                       "data_source": read.data_source, "outside": True, "type": "evidence",
                       # The audit line's alone: the connector's hash of the passages, which the line counts as passages
                       "_obligations_hash": None, "_rows_hash": audit.passages_hash(read.passages),
                       "_tool_passages": True}
        self.browser_evidence.append(for_browser)
        self.emit(for_browser)
        self.retained[evidence_id] = Evidence(evidence_id, name, text, lender["airlock"])
        # A tool's passage has no title and no section: a quote of it is checked as a document's
        self.citable_passages[evidence_id] = Passages(evidence_id, [Passage(None, None, t) for t in read.passages],
                                                      outside=True)
        tracing.tag(span, "aisolate.passages", count)
        log.info("tool_called tool=%s passages=%d evidence=%s ms=%d", name, count, evidence_id, _ms(started))
        # As for rows: the evidence is recorded first, then the exchange ends on a spent budget
        if self._out_of_time():
            raise DeadlineExceeded()
        shown = jsonw.dumps({"evidence_id": evidence_id,
                             # Before the passages, so the model reads it before the list: a cut list is not the whole
                             # (design 6.1)
                             **({"more": True} if read.more else {}),
                             "passages": [{"index": i, "text": t} for i, t in enumerate(read.passages, 1)]})
        self.tool_results_for_model[evidence_id] = shown
        self.answered_calls[key] = shown
        return shown

    def _unreadable(self, call_id: str, name: str, lent: dict) -> str:
        """A result that is no evidence: an airlock's that is no JSON object or holds passages, or a connector's in
        neither of its forms. The call failed.

        Never quoted: the parser's message holds the text it choked on, and that holds rows. The text null reads as no
        evidence at all, no more readable than text that is no JSON or nested past the reader's depth, which a lending
        airlock's answer may be as much as the own tool server's: refused here, before anything of it is emitted or
        walked again."""
        self.tool_failures += 1
        self.emit({"call_id": call_id, "tool": name, "error": mcp_client.FAILED, "type": "tool_error",
                   "_data_source": None, **lent})
        return "Error: the tool server returned an unreadable result"

    # ── the answer ──

    async def ground(self, draft: str) -> GroundedAnswer:
        if self._must_deny():
            unreadable = not self.browser_evidence and self.data_failures == self.tool_failures
            return GroundedAnswer.plain(prompts.COULD_NOT_REACH_DATA if unreadable else prompts.I_DONT_KNOW)
        said = draft or ""
        grounding = Grounding(list(self.citable_rows.values()), list(self.citable_passages.values()),
                              self._question)
        grounded = _ground_in_format(grounding, said)
        if grounded is not None:
            return grounded
        as_written = grounding.raw(said)
        from_rows = any(rows.by_handle for rows in self.citable_rows.values())
        if not as_written.figures and not from_rows:
            return as_written
        self.messages.append({"role": "assistant", "content": said})
        self.messages.append({"role": "user", "content": prompts.ANSWER_IN_FORMAT + "".join(
            f"\n\n[{i}] {r}" for i, r in self.tool_results_for_model.items())})
        formatted = await self._in_format()
        grounded = _ground_in_format(grounding, formatted)
        if grounded is not None:
            return grounded
        self.messages.append({"role": "assistant", "content": formatted or ""})
        self.messages.append({"role": "user", "content": prompts.RETRY % _format_problem(formatted)})
        grounded = _ground_in_format(grounding, await self._in_format())
        if grounded is not None:
            return grounded
        log.info("answer_format airlock=%s/%s not followed twice", self.airlock.space, self.airlock.id)
        return as_written

    async def _in_format(self) -> str:
        text, _ = await self.ask(self._within_budget(), with_tools=False, schema=prompts.ANSWER_FORMAT_SCHEMA)
        return text

    async def answer(self, grounded: GroundedAnswer, handlers, manager) -> None:
        _, memories, verifiers = handlers
        text = grounded.answer
        evidence_ids = [e["id"] for e in self.browser_evidence]
        self.emit({"content": text, "type": "answer_chunk"})
        grounding_json = jsonw.dumps(grounded.to_json())
        verdicts = await self._verify(text, grounding_json, verifiers, manager)
        if verifiers:
            self.emit({"verdicts": [{"handler": v.handler, "status": str(v.status), "note": v.note}
                                    for v in verdicts], "type": "verification"})
        self.emit({"evidence_ids": evidence_ids, "grounded": bool(self.browser_evidence), **grounded.to_json(),
                   "type": "done"})
        answer = Answer(text, tuple(verdicts), self._question, grounding_json)
        for handler in memories:
            await self._run_handler(handler, "memory_remember", tracing.POST_LLM,
                                    lambda h=handler: _remember(h.instance, self, answer, manager))

    async def _verify(self, text: str, grounding_json: str, verifiers: list[Handler], manager) -> list[Verdict]:
        verdicts: list[Verdict] = []
        for handler in verifiers:
            with tracing.span(_span_name(handler), {**tracing.describe(self.airlock), "aisolate.handler": handler.name,
                                     "aisolate.stage": tracing.POST_LLM}) as span:
                started = time.monotonic()
                answer = Answer(text, tuple(verdicts), self._question, grounding_json)
                try:
                    returned = await anyio.to_thread.run_sync(
                        lambda h=handler, a=answer: h.instance.verify(a, self.evidence, manager))
                    if returned is None:
                        verdict = Verdict(Status.WARN, "returned no verdict", handler.name)
                    elif getattr(returned, "status", None) is None:
                        verdict = Verdict(Status.WARN, "returned no status", handler.name)
                    else:
                        verdict = Verdict(returned.status, returned.note or "", handler.name)
                except Exception as failed:  # noqa: BLE001 - a WARN verdict under the verifier's own name
                    log.warning("verifier %s failed%s", handler.name, _why(failed))
                    note = str(failed) if isinstance(failed, _PLAIN) else type(failed).__name__
                    verdict = Verdict(Status.WARN, f"verifier failed: {note}", handler.name)
                log.info("verifier_ran name=%s status=%s ms=%d", handler.name, verdict.status, _ms(started))
                tracing.tag(span, "aisolate.verdict", verdict.status)
                verdicts.append(verdict)
        return verdicts

    def give_up(self) -> None:
        self.emit(COULD_NOT_COMPLETE)

    def _must_deny(self) -> bool:
        grounded = bool(self.browser_evidence)
        every_result_empty = grounded and all(e["row_count"] == 0 for e in self.browser_evidence)
        return every_result_empty or (self.tool_failures > 0 and not grounded)

    def _within_budget(self) -> list[dict]:
        if self._out_of_time():
            raise DeadlineExceeded()
        return list(self.messages)

    def _out_of_time(self) -> bool:
        return time.monotonic() >= self.deadline

    def _time_left_up_to(self, most: float) -> float:
        """The smaller of ``most`` and the exchange's time left, in seconds; zero once it is spent."""
        return max(0.0, min(most, self.deadline - time.monotonic()))


def _arguments(arguments) -> dict:
    if isinstance(arguments, dict):
        return arguments
    if arguments is None or (isinstance(arguments, str) and not java_strip(arguments)):
        return {}
    if isinstance(arguments, str):
        parsed = json.loads(arguments)
        if isinstance(parsed, dict):
            return parsed
    raise ValueError("arguments are not a JSON object")


def _ground_in_format(grounding: Grounding, said: str | None) -> GroundedAnswer | None:
    try:
        return grounding.ground(answer_format.parse(said))
    except ValueError:
        return None


def _format_problem(said: str | None) -> str:
    try:
        answer_format.parse(said)
        return "unknown"
    except ValueError as problem:
        return str(problem)


def _remember(memory, exchange: ChatExchange, answer: Answer, manager) -> None:
    """A memory need keep nothing of its own: without ``remember`` it runs as a no-op on the same path as one with
    it, its span and its line as Java's default ``remember`` leaves them."""
    remember = getattr(memory, "remember", None)
    if callable(remember):
        remember(exchange, answer, manager)


def _span_name(handler: Handler) -> str:
    return handler.description if handler.description and java_strip(handler.description) else handler.name


def _ms(started: float) -> int:
    return int((time.monotonic() - started) * 1000)


class AgentLoop:
    """``AgentLoopService``: which model answers, the push towards the tools, the budget, the audit line. ``lenders``
    are the lending entries of the tools other airlocks lend the version (:class:`~aisolate_airlock.lenders.Lenders`);
    None lends nothing and reads no file."""

    def __init__(self, model, tool_server, handlers: list[Handler], audit_log: audit.AuditLog,
                 max_duration: float = 480.0, lenders=None):
        self.model = model
        self.tool_server = tool_server
        self.handlers = handlers
        self.audit_log = audit_log
        self.max_duration = max_duration
        self.lenders = lenders

    async def answer_user_message(self, airlock: Airlock, message: str, manager, client: str | None,
                                  emit: Callable[[dict], None], bearer: str, exchange_span=None,
                                  sealing_key: SealingKey | None = None, *, conversation: OpenConversation,
                                  request_format: audit.RequestFormat = audit.CHAT) -> dict:
        """Runs one exchange to its audit line. Nothing is raised to the caller but for a ``conversation`` that breaks
        its contract, a bug raised where it shows: a view that is None or raises is raised after the ``error`` event
        and the audit line; a ``requested`` that raises before any event or line, since the line would name the
        conversation it cannot read.

        ``sealing_key`` is the asker's key admission took, which the exchange's audit line is sealed with; never asked
        again here, so the line is sealed and kept whatever happens to the cache or the backend while the exchange
        runs. None on a pod that does not seal, and on one whose key could not be had without failing closed: the line
        is then dropped and counted.

        ``conversation`` is the person's as the pod opened it: the handlers read its view, the audit line names the id
        the request named, and an exchange the person got an answer to is recorded in it after the line, with its
        answer document.

        ``request_format`` is how the request came, which the audit line names: :data:`audit.CHAT` for the chat
        endpoint, whose line carries neither of its fields.

        Answers what the audit line says of the model the exchange used, its tokens among it, for a caller that hands
        them on: the very ``model`` the line was written from, so the two never disagree."""
        began = datetime.now(UTC)
        started = time.monotonic()
        # the e-mail claim as sent, an empty one too: the sub only of a token without one, as Java writes it
        asked_by = manager.principal.email if manager.principal.email is not None else manager.principal.sub
        exchange_audit = audit.ExchangeAudit(airlock, asked_by, client, conversation.requested, message,
                                             request_format=request_format)
        # What the caller was handed, which the conversation records as a JSON caller is sent it
        handed: list[dict] = []

        def watched(event: dict) -> None:
            exchange_audit.accept(event)
            handed.append(event)
            emit(event)

        try:
            # Outside _run's catch, so a conversation that breaks its contract is raised at its cause and not turned
            # into the exchange's own failure; inside this try, so the line is still written.
            try:
                view = conversation.view
                if view is None:
                    raise TypeError("OpenConversation.view is None")
            except Exception:
                # The stream is open: its client gets an end before the bug is raised.
                watched(COULD_NOT_COMPLETE)
                raise
            await self._run(airlock, message, manager, view, exchange_audit, started, watched, bearer)
        finally:
            # The one place every outcome passes: streamed or collected, answered or failed.
            line = exchange_audit.to_line(began, _ms(started), tracing.trace_id(exchange_span))
            if exchange_span is not None:
                tracing.tag(exchange_span, "aisolate.outcome", line["outcome"])
                for key, value in (line["figures"] or {}).items():
                    tracing.tag(exchange_span, f"aisolate.figures.{key}", value)
            self.audit_log.record(line, sealing_key)
            # I don't know is an answer the person got; after an error they ask again, and the question that failed
            # is no earlier question.
            if line["outcome"] in ("answered", "dont_know"):
                await _record(airlock, conversation, line, handed)
        return line["model"]

    async def _run(self, airlock, message, manager, conversation, exchange_audit, started, emit, bearer) -> None:
        if self.model is None or self.model.provider != airlock.model:
            emit(NO_MODEL_ENDPOINT)
            return
        deadline = time.monotonic() + self.max_duration
        try:
            handlers = resolve_handlers(self.handlers, airlock)
        except Exception as failed:  # noqa: BLE001 - fail closed: a broken airlock answers nothing
            log.warning("handlers of %s/%s could not be loaded: %s", airlock.space, airlock.id, failed)
            emit(COULD_NOT_COMPLETE)
            return
        log.info("exchange_start airlock=%s/%s revision=%s tools=%s data_sources=%s", airlock.space, airlock.id,
                 airlock.revision, _java_list(airlock.tools), _java_list(airlock.data_sources))
        log.info("handlers_resolved airlock=%s/%s context_prep=%s memory=%s verifier=%s", airlock.space,
                 airlock.id, *(_java_list(h.name for h in stage) for stage in handlers))
        exchange = ChatExchange(airlock, self.tool_server, self.model, emit, deadline, bearer, exchange_audit,
                                conversation, self.lenders)
        try:
            reply, ran_out = await exchange.ask(await exchange.open(message, handlers, manager))
            if exchange.answered_without_tools():
                reply, ran_out = await exchange.ask(exchange.nudge_towards_tools(reply))
            if ran_out:
                reply, ran_out = await exchange.ask(exchange.answer_from_evidence(), with_tools=False)
            if ran_out:
                exchange.give_up()
            else:
                await exchange.answer(await exchange.ground(reply), handlers, manager)
            log.info("exchange_done airlock=%s/%s ms=%d", airlock.space, airlock.id, _ms(started))
        except DeadlineExceeded:
            exchange_audit.failed_with("deadline")
            exchange.give_up()
        except ModelUnavailable as failed:
            log.warning("model endpoint %s failed with %s", airlock.model, failed)
            emit(MODEL_UNAVAILABLE)
        except Exception as failed:  # noqa: BLE001 - the stream is open: a generic error event, the cause in the log
            log.error("exchange failed for %s/%s: %s", airlock.space, airlock.id, without_messages(failed))
            exchange.give_up()
        except BaseException:
            # A cancellation (shutdown): the stream still ends with an error, as Java's before it rethrows.
            exchange.give_up()
            raise

    async def collect_answer(self, airlock, message, manager, client, bearer, exchange_span=None,
                             sealing_key: SealingKey | None = None, *, conversation: OpenConversation) -> dict:
        events: list[dict] = []
        await self.answer_user_message(airlock, message, manager, client, events.append, bearer, exchange_span,
                                       sealing_key, conversation=conversation)
        return chat_answer(events, airlock.revision, tracing.trace_id(exchange_span))


async def _record(airlock: Airlock, conversation: OpenConversation, line: dict, events: list[dict]) -> None:
    """The exchange goes into the conversation with the line's own instant and trace, so the two can be matched, and
    with its answer document. Also when the line was dropped (a pod that does not fail closed and could not have the
    asker's key): the person was answered, so their next question recalls this one. Whatever goes wrong here, the
    person already has the answer: a conversation that misses one exchange is the lesser harm."""
    try:
        await conversation.record(datetime.fromisoformat(line["ts"]), line["trace_id"], line["question"],
                                  _document(airlock, events, line["trace_id"]))
    except Exception as failed:  # noqa: BLE001 - record never raises by its contract; a bug costs one exchange
        # The type alone: a message could quote the question or name the conversation.
        log.warning("conversation exchange not recorded for %s/%s: %s", airlock.space, airlock.id,
                    type(failed).__name__)


def _document(airlock: Airlock, events: list[dict], trace_id: str | None) -> str | None:
    """The JSON answer document :meth:`AgentLoop.collect_answer` answers, from the same events and with the same
    trace, in the very text a caller asking for JSON is sent (:func:`jsonw.dumps_utf8`). None when it cannot be
    written: the question is kept all the same. Each of its objects is a dict, which holds a key once: the backend's
    strict reader refuses a document that gives one twice."""
    try:
        return jsonw.dumps_utf8(chat_answer(events, airlock.revision, trace_id))
    except Exception as unwritable:  # noqa: BLE001 - the person has the answer; the conversation keeps the question
        # The type alone: a message could quote the answer.
        log.warning("conversation answer not kept for %s/%s: %s", airlock.space, airlock.id,
                    type(unwritable).__name__)
        return None


def chat_answer(events: list[dict], revision: str, trace_id: str | None) -> dict:
    """``ChatAnswer.from``: the exchange as one document, twelve fields in this order."""
    answer, evidence, tool_errors, verdicts, done = "", [], [], [], None
    for event in events:
        kind = event["type"]
        if kind == "evidence":
            # outside as the stream said it: the chat rebuilds a kept answer from this document, so without it a
            # reloaded outside figure would lose the note that whom, when and unit were not checked (design 6.3)
            evidence.append({"id": event["id"], "source": event["tool"], "name": event["entity"],
                             "rows": event["row_count"], "data_source": event["data_source"],
                             "outside": event["outside"]})
        elif kind == "tool_error":
            tool_errors.append({"call_id": event["call_id"], "tool": event["tool"], "error": event["error"]})
        elif kind == "answer_chunk":
            answer += event["content"]
        elif kind == "verification":
            verdicts += [{"name": v["handler"], "verdict": v["status"]} for v in event["verdicts"]]
        elif kind == "error":
            raise ExchangeFailed(event)
        elif kind == "done":
            done = event
    grounded = (GroundedAnswer.plain(answer).to_json() if done is None or done.get("provenance") is None
                else done)
    return {"answer": answer, "dont_know": audit.is_dont_know(answer), "segments": grounded["segments"],
            "figures": grounded["figures"], "tables": grounded["tables"], "quotes": grounded["quotes"],
            "provenance": grounded["provenance"], "evidence": evidence, "tool_errors": tool_errors,
            "verification": {"verified": bool(verdicts) and all(v["verdict"] == "PASS" for v in verdicts),
                             "verdicts": verdicts},
            "revision": revision, "trace_id": trace_id}
