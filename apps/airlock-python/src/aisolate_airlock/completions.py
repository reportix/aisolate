"""A request in OpenAI's chat completion format, as an airlock reads it (``CompletionRequest``, ``CompletionRefusal``):
the question, the earlier questions the caller carries, whether it sent system text the exchange ignores, and whether it
asked for a stream. Nothing else in the body is read.

:func:`parse_request` refuses the first fault, in this order. The body: UTF-8, one JSON value with each key once, an
object, no string holding a lone surrogate. Its top-level keys in the body's order: a key the airlock knows and refuses
(``tools``, ``tool_choice``) or does not take. Then the values, in a fixed order: ``model``, ``messages`` one message
after the other, ``stream``, ``stream_options``, ``n``, ``response_format``. Every one of these is a 400. Then
``model``, which must be the airlock's id (404). A key whose value is null counts as absent, everywhere.
conformance/README.md spells out each check and its message; conformance/cases/openai/request.json pins them for both
runtimes, the Java airlock's the reference.

What an airlock writes in that format (``Completions``): a completion, a stream's chunks, the error object of a
refusal and the model list, each in the bytes the Java airlock writes (conformance/cases/openai/answer.json). A
completion and a stream's last chunk carry the chat endpoint's JSON answer as ``aisolate``, in the bytes that endpoint
writes: never read, so nothing in it is lost or rewritten on the way, and a caller can compare the two."""

from __future__ import annotations

import re
import uuid
from collections.abc import Collection, Iterable
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta

from aisolate import Conversation

from aisolate_airlock import audit, conversations, jsonw, question_rule

_SYSTEM = "system"
_DEVELOPER = "developer"
_USER = "user"
_ASSISTANT = "assistant"
_TOOL = "tool"
_TEXT = "text"

_TOOLS = frozenset({"tools", "tool_choice"})
"""The keys refused as ``unsupported``: an airlock's tools are its own."""

_TAKEN = frozenset({"model", "messages", "stream", "stream_options", "n", "response_format", "temperature", "top_p",
                    "max_tokens", "max_completion_tokens", "stop", "seed", "frequency_penalty", "presence_penalty"})
"""The keys taken: those read, and the sampling settings, which the airlock decides itself and are not read whatever
their value."""

_MESSAGE_FIELDS = {
    _SYSTEM: frozenset({"role", "content", "name"}),
    _DEVELOPER: frozenset({"role", "content", "name"}),
    _USER: frozenset({"role", "content", "name"}),
    # As OpenAI's clients send an answer back: annotations among it, [] without citations
    _ASSISTANT: frozenset({"role", "content", "name", "tool_calls", "refusal", "audio", "function_call",
                           "annotations"}),
    _TOOL: frozenset({"role", "content", "tool_call_id"}),
}
"""Each role and the keys its messages may hold."""

_ROLES = "system, developer, user, assistant or tool"
_CONTENT = "a string or an array of text parts"

# A JSON integer's source text: a fraction or an exponent makes a number no integer, whatever its value (1.0, 1e0).
_INTEGER = re.compile(r"-?[0-9]+", re.ASCII)
_SURROGATE = re.compile("[\ud800-\udfff]")
_UNREAD = object()


class CompletionRefused(Exception):
    """A request in OpenAI's format that an airlock turns away, or an exchange it could not complete: the HTTP
    ``status`` and the ``type``, ``code``, ``param`` and message of OpenAI's error object.

    The error object's message is ``caller_message``, not this exception's: it names a path of the body, and the path
    of a ``field`` refusal ends in the key the caller sent, since that is what the caller must remove.
    ``caller_message`` and ``param`` go into the answer's body and nowhere else. This exception's own text, which a log
    line, a span or an error handler may print with it (its ``str`` and ``repr``), is the code and the status alone,
    ``field (400)``: no key or value the caller chose. No exception is chained to it either, as a cause or a context: a
    decoder's or a parser's holds the body whole. Made by its factories alone, as ``CompletionRefusal``'s."""

    def __init__(self, status: int, type: str, code: str, param: str | None, caller_message: str):
        super().__init__(f"{code} ({status})")
        self.status = status
        self.type = type
        self.code = code
        self.param = param
        self.caller_message = caller_message

    @classmethod
    def invalid(cls, param: str | None, caller_message: str) -> CompletionRefused:
        """400 ``invalid``: a body that is not one JSON object in Unicode, a value of the wrong shape, or a question
        the airlock does not take. ``param`` the path of the value at fault, ``messages[2].content``, None for the body
        as a whole; ``caller_message`` the caller's sentence, naming that path and no value."""
        return cls(400, "invalid_request_error", "invalid", param, caller_message)

    @classmethod
    def field(cls, path: str) -> CompletionRefused:
        """400 ``field``: a key the airlock does not take, at ``path``."""
        return cls(400, "invalid_request_error", "field", path, f"{path} is not a field this airlock takes")

    @classmethod
    def unsupported(cls, path: str, why: str) -> CompletionRefused:
        """400 ``unsupported``: a key the airlock knows and refuses, or a value it does not honour. ``path`` the key or
        the value, ``messages[0].content[1].type``; ``why`` what the airlock does instead, ``an airlock runs its own
        tools``."""
        return cls(400, "invalid_request_error", "unsupported", path, f"{path}: {why}")

    @classmethod
    def model_not_found(cls) -> CompletionRefused:
        """404 ``model_not_found``: the one model an airlock answers as is its own id."""
        return cls(404, "invalid_request_error", "model_not_found", "model", "model: not this airlock's id")

    @classmethod
    def not_found(cls) -> CompletionRefused:
        """404 ``not_found``: a path no version of the pod serves."""
        return cls(404, "invalid_request_error", "not_found", None, "no airlock version answers at this path")

    @classmethod
    def forbidden(cls) -> CompletionRefused:
        """403 ``forbidden``: admission refused the request, for a role, a caller, a client or a tester."""
        return cls(403, "permission_error", "forbidden", None, "forbidden")

    @classmethod
    def audit_unavailable(cls) -> CompletionRefused:
        """503 ``audit_unavailable``: the audit trail could not take the exchange's line, its buffer or the person's
        key failing, so the exchange does not run."""
        return cls(503, "server_error", "audit_unavailable", None, "audit unavailable")

    @classmethod
    def exchange_failed(cls, sentence: str) -> CompletionRefused:
        """502 ``exchange_failed``: the exchange began and could not complete; ``sentence`` the airlock's own for it,
        the one its chat endpoint tells."""
        return cls(502, "server_error", "exchange_failed", None, sentence)


@dataclass(frozen=True, slots=True, repr=False)
class CompletionRequest:
    """What an airlock reads of a request in OpenAI's format. ``question`` the last message's text;
    ``earlier_questions`` the text of each earlier user message, oldest first, the last 20, each held to the question's
    rule as the question was; ``caller_system_text`` whether the body held a system or developer message, which the
    exchange never reads; ``stream`` whether the caller asked for the answer streamed.

    Its repr prints no question: like a stored question, a carried one is what the person typed."""

    question: str
    earlier_questions: tuple[str, ...]
    caller_system_text: bool
    stream: bool

    def conversation(self) -> conversations.OpenConversation:
        """The conversation the caller carries: no id, and the earlier questions without their times."""
        return conversations.carried(self.earlier_questions)

    def request_format(self) -> audit.RequestFormat:
        """How the audit line names this request."""
        return audit.RequestFormat.openai(self.caller_system_text)

    def __repr__(self) -> str:
        return (f"CompletionRequest(earlier_questions={len(self.earlier_questions)}, "
                f"caller_system_text={self.caller_system_text}, stream={self.stream})")


def parse_request(body: bytes, airlock_id: str) -> CompletionRequest:
    """Reads what a caller sent: ``body`` as received; ``airlock_id`` the id of the airlock whose version is asked, the
    one model a request may name. Raises :class:`CompletionRefused` for the first fault, in the order above."""
    request = _At(_json_object(body), "")
    for key in request.keys():
        if key in _TOOLS:
            raise CompletionRefused.unsupported(key, "an airlock runs its own tools")
        if key not in _TAKEN:
            raise CompletionRefused.field(key)
    model = request.get("model")
    if not model.is_string():
        raise model.must_be("a string")
    messages = request.get("messages")
    if not isinstance(messages.value, list) or not messages.value:
        raise messages.must_be("an array of at least one message")
    questions: list[str] = []
    system_text = False
    last = len(messages.value) - 1
    for i in range(last + 1):
        role = _check_message(messages.item(i), i == last, questions)
        system_text |= role in (_SYSTEM, _DEVELOPER)
    stream = request.get("stream").boolean()
    _check_stream_options(request.get("stream_options"))
    _check_n(request.get("n"))
    _check_response_format(request.get("response_format"))
    if model.value != airlock_id:
        raise CompletionRefused.model_not_found()
    return CompletionRequest(questions[-1], tuple(questions[:-1][-Conversation.MAX_QUESTIONS:]), system_text, stream)


def _json_object(body: bytes) -> dict:
    # Each refusal is raised outside the except that saw the failure, so that nothing is chained to it: the decoder's
    # error and the parser's hold the body whole.
    try:
        # Strict, so that no byte is replaced: what is read must be what was sent
        text = body.decode("utf-8")
    except UnicodeDecodeError:
        text = None
    if text is None:
        raise CompletionRefused.invalid(None, "the body is not UTF-8")
    try:
        # The decoded text, as Java reads it, so a byte-order mark is a character before the value
        parsed = jsonw.read_completion_request(text)
    except ValueError:
        parsed = _UNREAD
    if parsed is _UNREAD:
        raise CompletionRefused.invalid(None, "the body is not one JSON value with each key once")
    if not isinstance(parsed, dict):
        raise CompletionRefused.invalid(None, "the body is not a JSON object")
    if not _unicode(parsed):
        # An escaped lone surrogate is JSON, but no text: a question holding one could not be written to the audit
        # line as it was asked
        raise CompletionRefused.invalid(None, "the body holds a string that is not Unicode")
    return parsed


def _unicode(value) -> bool:
    """No string, a name or a value, holding a lone surrogate. A pair, escaped, is one character to the parser, and
    strict UTF-8 holds none: any surrogate left is a lone one. Iterative, so that no depth exhausts the stack."""
    pending = [value]
    while pending:
        node = pending.pop()
        if isinstance(node, str):
            if _SURROGATE.search(node) is not None:
                return False
        elif isinstance(node, dict):
            # The names' check is defence alone: the reader refuses a lone surrogate in a name, so such a body is not
            # one JSON value (lone-surrogate-in-key), never this refusal
            pending.extend(node)
            pending.extend(node.values())
        elif isinstance(node, list):
            pending.extend(node)
    return True


def _check_message(message: _At, last: bool, questions: list[str]) -> str:
    """Checks one message whole: an object, its role, the last one a user message, its keys, its content, and a user
    message's text against the question's rule, which it then adds to ``questions``. Answers its role."""
    if not isinstance(message.value, dict):
        raise message.must_be("an object")
    role_at = message.get("role")
    role = role_at.value if role_at.is_string() else None
    if role not in _MESSAGE_FIELDS:
        raise role_at.must_be(_ROLES)
    if last and role != _USER:
        raise role_at.must_be("user: the last message is the question")
    message.only(_MESSAGE_FIELDS[role])
    content = message.get("content")
    # An assistant message may hold tool calls alone, and neither it nor a tool's is read
    if not content.given() and role in (_ASSISTANT, _TOOL):
        return role
    text = _text(content)
    if role == _USER:
        if not question_rule.admits(text):
            raise CompletionRefused.invalid(
                content.path, f"{content.path} is blank or longer than {question_rule.MAX_LENGTH} characters")
        questions.append(text)
    return role


def _text(content: _At) -> str:
    """A message's text: its string, or its text parts joined with a newline."""
    if content.is_string():
        return content.value
    if not isinstance(content.value, list):
        raise content.must_be(_CONTENT)
    texts = []
    for j in range(len(content.value)):
        part = content.item(j)
        if not isinstance(part.value, dict):
            raise part.must_be("an object")
        # The type first: a part of another type holds other keys, and is refused for its type
        part_type = part.get("type")
        if not part_type.is_string() or part_type.value != _TEXT:
            raise CompletionRefused.unsupported(part_type.path, "an airlock reads text only")
        part.only({"type", _TEXT})
        part_text = part.get(_TEXT)
        if not part_text.is_string():
            raise part_text.must_be("a string")
        texts.append(part_text.value)
    return "\n".join(texts)


def _check_stream_options(options: _At) -> None:
    """Taken and not read: the last chunk of a stream always carries the usage."""
    if not options.given():
        return
    if not isinstance(options.value, dict):
        raise options.must_be("an object")
    options.only({"include_usage"})
    options.get("include_usage").boolean()


def _check_n(n: _At) -> None:
    if not n.given():
        return
    # Not a bool, which Python's int would pass: true is no integer to Jackson
    if not isinstance(n.value, jsonw.Number) or _INTEGER.fullmatch(n.value.text) is None:
        raise n.must_be("an integer")
    if int(n.value.text) != 1:
        raise CompletionRefused.unsupported(n.path, "an airlock gives one answer")


def _check_response_format(response_format: _At) -> None:
    if not response_format.given():
        return
    if not isinstance(response_format.value, dict):
        raise response_format.must_be("an object")
    # The type first: another format holds other keys, and is refused for its type
    format_type = response_format.get("type")
    if not format_type.is_string() or format_type.value != _TEXT:
        raise CompletionRefused.unsupported(response_format.path, "an airlock answers in text")
    response_format.only({"type"})


class _At:
    """A value of the body, None when absent or null, and the path a refusal names it by:
    ``messages[2].content[0].type``, empty for the body itself."""

    __slots__ = ("value", "path")

    def __init__(self, value, path: str):
        self.value = value
        self.path = path

    def get(self, key: str) -> _At:
        value = self.value.get(key) if isinstance(self.value, dict) else None
        return _At(value, f"{self.path}.{key}" if self.path else key)

    def item(self, index: int) -> _At:
        return _At(self.value[index], f"{self.path}[{index}]")

    def given(self) -> bool:
        """Present and not null: a key set to null counts as absent."""
        return self.value is not None

    def is_string(self) -> bool:
        return isinstance(self.value, str)

    def keys(self) -> list[str]:
        """The keys given, null ones left out, in the body's order."""
        return [key for key, value in self.value.items() if value is not None]

    def only(self, taken: Collection[str]) -> None:
        """Refuses the first key given that is not among ``taken``, in the body's order."""
        for key in self.keys():
            if key not in taken:
                raise CompletionRefused.field(self.get(key).path)

    def boolean(self) -> bool:
        """False when absent; refused when given and not a boolean."""
        if not self.given():
            return False
        if not isinstance(self.value, bool):
            raise self.must_be("true or false")
        return self.value

    def must_be(self, shape: str) -> CompletionRefused:
        return CompletionRefused.invalid(self.path, f"{self.path} must be {shape}")


# ── what an airlock writes in OpenAI's format ──
#
# Every body as Jackson's UTF-8 generator writes it (jsonw.dumps_utf8): compact, a character beyond ASCII as itself, one
# outside the Basic Multilingual Plane too, a control character as an upper-case escape, and a lone surrogate, which no
# UTF-8 encodes, as its escape (\uD83D); so a chunk's text encodes to UTF-8 as a completion's bytes do.

DONE = "[DONE]"
"""The payload of a stream's last event, once the exchange ended whole."""

_EPOCH = datetime(1970, 1, 1, tzinfo=UTC)
_SECOND = timedelta(seconds=1)


@dataclass(frozen=True, slots=True)
class Header:
    """What a completion and each of its chunks begin with: ``id``, ``chatcmpl-`` and the exchange's trace id;
    ``created``, the second the request arrived; ``model``, the airlock's id, the one model it answers as."""

    id: str
    created: int
    model: str


def header(trace_id: str | None, arrived: datetime, model: str) -> Header:
    """``trace_id`` the exchange's, None when nothing traces it: the id is then 32 random hex digits, as a gateway
    makes its own. ``arrived`` when the request arrived, timezone-aware: the second it arrived in, never the next."""
    trace = trace_id if trace_id is not None else uuid.uuid4().hex
    return Header("chatcmpl-" + trace, (arrived - _EPOCH) // _SECOND, model)


def completion(header: Header, content: str, prompt_tokens: int | None, completion_tokens: int | None,
               document: bytes) -> bytes:
    """A ``chat.completion``: the answer, the usage and the answer document. ``prompt_tokens`` the input tokens summed
    over the exchange's model calls, None when the provider reported none; ``completion_tokens`` the output tokens,
    likewise; ``document`` the chat endpoint's JSON answer, as it writes it."""
    return _with_document({**_head(header, "chat.completion"), "choices": _choices("message", content),
                           "usage": _usage(prompt_tokens, completion_tokens)}, document)


def content_chunk(header: Header, content: str) -> str:
    """A stream's one content chunk: the role and the whole answer, and ``stop``, since the answer is whole; no
    ``usage``, which the last chunk carries."""
    return jsonw.dumps_utf8({**_head(header, "chat.completion.chunk"), "choices": _choices("delta", content)})


def last_chunk(header: Header, prompt_tokens: int | None, completion_tokens: int | None, document: bytes) -> str:
    """A stream's last chunk: no choice (``"choices": []``), the usage and the answer document, the shape of OpenAI's
    own usage chunk, which OpenAI's Java client reads as the stream's usage; the usage is always there, whatever
    ``stream_options`` asked. See :func:`completion`."""
    return _with_document({**_head(header, "chat.completion.chunk"), "choices": [],
                           "usage": _usage(prompt_tokens, completion_tokens)}, document).decode("utf-8")


def error_body(refused: CompletionRefused) -> bytes:
    """OpenAI's error object for a refusal, whose status the caller is answered with. Its message is the caller's
    sentence, never the exception's own."""
    return jsonw.dumps_utf8({"error": {"message": refused.caller_message, "type": refused.type,
                                       "param": refused.param, "code": refused.code}}).encode("utf-8")


def model_list(ids: Iterable[str]) -> bytes:
    """OpenAI's model list: each model by its id, owned by AIsolate, created at 0."""
    return jsonw.dumps_utf8({"object": "list", "data": [
        {"id": model_id, "object": "model", "created": 0, "owned_by": "aisolate"} for model_id in ids]}).encode("utf-8")


def _head(header: Header, kind: str) -> dict:
    """The fields a completion and each chunk begin with, in OpenAI's order; ``kind`` their ``object``."""
    return {"id": header.id, "object": kind, "created": header.created, "model": header.model}


def _choices(member: str, content: str) -> list[dict]:
    """The one choice: the whole answer, the assistant's, and ``stop``. ``member`` is ``message`` in a completion,
    ``delta`` in a chunk."""
    if content is None:
        # A message without its answer would tell the caller nothing
        raise TypeError("content")
    return [{"index": 0, member: {"role": "assistant", "content": content}, "finish_reason": "stop"}]


def _usage(prompt_tokens: int | None, completion_tokens: int | None) -> dict | None:
    """None when the provider reported neither count; a count it did not report is 0."""
    if prompt_tokens is None and completion_tokens is None:
        return None
    prompt, answer = prompt_tokens or 0, completion_tokens or 0
    return {"prompt_tokens": prompt, "completion_tokens": answer, "total_tokens": prompt + answer}


def _with_document(fields: dict, document: bytes) -> bytes:
    """``fields`` written, then ``aisolate``: the document's bytes as they came, never read and written again."""
    return jsonw.dumps_utf8(fields)[:-1].encode("utf-8") + b',"aisolate":' + document + b"}"
