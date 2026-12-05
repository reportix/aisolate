"""OpenAI's chat completion request beside the chat endpoint's own rule, and what it is read as; a refusal as the
caller reads it and as a log line prints it; what a completion begins with. Then a chat version's two OpenAI paths, over
the pod (the twins of OpenAiChatIntegrationTest): the answer, plain and streamed, the conversation the caller carries
and that nothing stores, each refusal with its body and its line, a failed exchange, a caller who leaves, the model
list, the 401 on every path under a version's OpenAI base, and no log line or span carrying a key the caller chose, a
system message, an earlier question or the question."""

import asyncio
import json
import logging
import re
import time
from datetime import UTC, datetime

import jsonschema
import pytest
from aisolate import Conversation, PastQuestion, Stage
from aisolate.build import Handler
from support import AIRLOCK as HR
from support import (APPENDED, ERIC, IN_FORMAT, IVY, OPENED, PATH, SALARY, ConversationRecall, Model, ModelUnavailable,
                     Reply, Tools, Verifier, door_app, harness, lab, lines, pod_log, prompt, tool_call)

from aisolate_airlock import audit, completions, prompts
from aisolate_airlock.app import OPENAI_COMPLETIONS_ROUTE, _RUNNING, _BadRequest, _chat_request
from aisolate_airlock.completions import CompletionRefused
from aisolate_airlock.conversations import DEFAULT_ID
from aisolate_airlock.exchange import AgentLoop, IllegalStateException
from conftest import SPANS, conformance_dir

pytestmark = pytest.mark.anyio
AIRLOCK = "hr-contracts"
QUESTION = "What is my notice period?"
EARLIER = ("How many days of leave do I have?", "And how many have I taken?")
NOT_ONE_VALUE = "the body is not one JSON value with each key once"


async def test_given_earlier_questions_when_the_conversation_is_taken_then_default_without_times_and_nothing_recorded():
    # Arrange
    request = completions.parse_request(_body(EARLIER, QUESTION), AIRLOCK)

    # Act
    conversation = request.conversation()
    await conversation.record(datetime.now(UTC), None, QUESTION, '{"answer":"Three months."}')

    # Assert: what the caller carries is read as a stored conversation is, without its times
    assert conversation.requested is None
    assert conversation.view == Conversation(DEFAULT_ID, (PastQuestion(EARLIER[0], None),
                                                          PastQuestion(EARLIER[1], None)))
    printed = repr(conversation) + str(conversation)
    assert [word for word in ("leave", "taken", "notice", "Three months") if word in printed] == []


def test_given_a_request_when_printed_then_neither_its_question_nor_an_earlier_one():
    # Arrange
    request = completions.parse_request(_body(EARLIER, QUESTION), AIRLOCK)

    # Act
    printed = repr(request) + str(request)

    # Assert
    assert [word for word in ("notice", "leave", "taken") if word in printed] == []


QUESTIONS = {
    "a word": "a",
    "a word between spaces": " a ",
    "a space": " ",
    "spaces": "   ",
    "a tab": "\t",
    "a newline": "\n",
    "EM SPACE": "\u2003",
    "NO-BREAK SPACE": "\u00a0",
    "IDEOGRAPHIC SPACE": "\u3000",
    "ZERO WIDTH SPACE": "\u200b",
    "NEXT LINE": "\u0085",
    "INFORMATION SEPARATOR FOUR": "\u001c",
    "4000 letters": "a" * 4000,
    "4001 letters": "a" * 4001,
    "3998 letters and an emoji": "a" * 3998 + "\U0001f600",
    "3999 letters and an emoji": "a" * 3999 + "\U0001f600",
}


@pytest.mark.parametrize("question", QUESTIONS.values(), ids=QUESTIONS.keys())
def test_given_a_question_when_judged_by_the_chat_endpoint_and_in_openais_format_then_both_agree(question):
    # Arrange: a question the chat endpoint would refuse must not reach a model through OpenAI's format, nor one it
    # takes be refused there: the two read the same rule
    chat_endpoint_takes_it = _chat_endpoint_takes(question)
    as_question = _body((), question)
    as_earlier_question = _body((question,), QUESTION)

    # Act
    taken_as_question = _taken(as_question)
    taken_as_earlier_question = _taken(as_earlier_question)

    # Assert
    assert (taken_as_question, taken_as_earlier_question) == (chat_endpoint_takes_it, chat_endpoint_takes_it)


REFUSALS = {
    "invalid": (lambda: CompletionRefused.invalid("model", "model must be a string"),
                (400, "invalid_request_error", "invalid", "model", "model must be a string")),
    "field": (lambda: CompletionRefused.field("messages[0].audio"),
              (400, "invalid_request_error", "field", "messages[0].audio",
               "messages[0].audio is not a field this airlock takes")),
    "unsupported": (lambda: CompletionRefused.unsupported("n", "an airlock gives one answer"),
                    (400, "invalid_request_error", "unsupported", "n", "n: an airlock gives one answer")),
    "model not found": (CompletionRefused.model_not_found,
                        (404, "invalid_request_error", "model_not_found", "model", "model: not this airlock's id")),
    "not found": (CompletionRefused.not_found,
                  (404, "invalid_request_error", "not_found", None, "no airlock version answers at this path")),
    "forbidden": (CompletionRefused.forbidden, (403, "permission_error", "forbidden", None, "forbidden")),
    "audit unavailable": (CompletionRefused.audit_unavailable,
                          (503, "server_error", "audit_unavailable", None, "audit unavailable")),
    "exchange failed": (lambda: CompletionRefused.exchange_failed("The model could not be reached."),
                        (502, "server_error", "exchange_failed", None, "The model could not be reached.")),
}


@pytest.mark.parametrize(("make", "error_object"), REFUSALS.values(), ids=REFUSALS.keys())
def test_given_a_refusal_when_made_then_openais_error_object_and_a_message_of_its_code_and_status_alone(
        make, error_object):
    # Arrange: the error object as the caller must read it, and what a log line or a span prints of the exception, the
    # caller's sentence being able to name a key the caller chose
    status, _, code, _, _ = error_object

    # Act
    refused = make()

    # Assert
    assert (refused.status, refused.type, refused.code, refused.param, refused.caller_message) == error_object
    assert (refused.args, str(refused)) == ((f"{code} ({status})",), f"{code} ({status})")
    assert (refused.__cause__, refused.__context__) == (None, None)


@pytest.mark.parametrize(("characters", "taken"), [(25_000, True), (25_001, False)],
                         ids=["50000 units", "50002 units"])
def test_given_a_key_of_characters_outside_the_basic_multilingual_plane_when_read_then_counted_in_utf16_units(
        characters, taken):
    # Arrange: under a setting nothing reads, a key of emoji, each two UTF-16 units and four bytes of UTF-8, so that
    # neither a count of characters nor one of bytes takes the first and refuses the second, as Java does
    body = _body((), QUESTION, stop={"\U0001f600" * characters: 1})

    # Act
    try:
        completions.parse_request(body, AIRLOCK)
        refusal = None
    except CompletionRefused as refused:
        refusal = refused.caller_message

    # Assert
    assert refusal == (None if taken else NOT_ONE_VALUE)


def _chat_endpoint_takes(message: str) -> bool:
    try:
        _chat_request(json.dumps({"message": message}).encode("utf-8"))
        return True
    except _BadRequest:
        return False


def _taken(body: bytes) -> bool:
    try:
        completions.parse_request(body, AIRLOCK)
        return True
    except CompletionRefused as refused:
        # For the question's rule, and for nothing else the body holds
        assert refused.caller_message.endswith("is blank or longer than 4000 characters")
        return False


def _body(earlier, question: str, **settings) -> bytes:
    """A request whose user messages are the earlier questions, then the question; each character beyond ASCII as
    itself, in UTF-8."""
    messages = [{"role": "user", "content": text} for text in (*earlier, question)]
    return json.dumps({"model": AIRLOCK, "messages": messages, **settings}, ensure_ascii=False).encode("utf-8")


# ── what a completion and each of its chunks begin with ──

def test_given_a_traced_exchange_when_its_header_is_made_then_its_trace_id_and_the_second_the_request_arrived():
    # Arrange: a request that arrived three quarters into a second
    arrived = datetime(2025, 12, 5, 16, 0, 0, 750_000, tzinfo=UTC)

    # Act
    header = completions.header("4bf92f3577b34da6a3ce929d0e0e4736", arrived, "hr-contracts")

    # Assert: the second it arrived in, never the next one
    assert header == completions.Header("chatcmpl-4bf92f3577b34da6a3ce929d0e0e4736", 1764950400, "hr-contracts")


def test_given_an_exchange_nothing_traces_when_its_header_is_made_then_thirty_two_random_hex_digits():
    # Arrange
    arrived = datetime(2025, 12, 5, 16, 0, 0, tzinfo=UTC)

    # Act
    first = completions.header(None, arrived, "hr-contracts")
    second = completions.header(None, arrived, "hr-contracts")

    # Assert: an id all the same, and never the same one twice
    assert [bool(re.fullmatch("chatcmpl-[0-9a-f]{32}", h.id)) for h in (first, second)] == [True, True]
    assert first.id != second.id


@pytest.mark.parametrize("write", [
    lambda header: completions.completion(header, None, 1, 1, b"{}"),
    lambda header: completions.content_chunk(header, None),
], ids=["a completion", "a content chunk"])
def test_given_no_content_when_written_then_refused_rather_than_a_message_without_its_answer(write):
    # Arrange: a message whose answer is null would tell the caller nothing
    header = completions.Header("chatcmpl-4bf92f3577b34da6a3ce929d0e0e4736", 0, "hr-contracts")

    # Act / Assert
    with pytest.raises(TypeError):
        write(header)


# ── a chat version's two OpenAI paths, over the pod (the twins of OpenAiChatIntegrationTest) ──

SCHEMA = json.loads((conformance_dir() / "audit" / "audit-event.schema.json").read_text(encoding="utf-8"))
BASE = "/v1/spaces/acme/airlocks/hr/versions/v1/openai/v1"
COMPLETIONS = BASE + "/chat/completions"
KEEPERS = "/v1/spaces/memory-lab/airlocks/keeper/versions/v1/openai/v1"
ASKED = "What is my gross salary?"
ANSWERED = "Your gross salary is 78,000 EUR."
CHALLENGE = 'Bearer resource_metadata="http://aisolate.localhost/.well-known/oauth-protected-resource"'
OPENAI_UNAUTHORIZED = ('{"error":{"message":"unauthorized","type":"invalid_request_error","param":null,'
                       '"code":"invalid_api_key"}}')


def grounded(exchanges: int = 1) -> tuple[Model, Tools]:
    """A model that reads the salary, then answers it in the answer format, in each of ``exchanges``: 220 input tokens
    and 40 output tokens over its two calls."""
    replies = [Reply("", [tool_call()], 120, 30), Reply(IN_FORMAT, [], 100, 10)] * exchanges
    return Model(*replies), Tools(*[SALARY] * exchanges)


def error(message: str, error_type: str, code: str, param: str | None = None) -> dict:
    """OpenAI's error object, as the caller reads it."""
    return {"error": {"message": message, "type": error_type, "param": param, "code": code}}


def bearer(token: str) -> dict:
    return {"Authorization": f"Bearer {token}"}


CHAT_AS_JSON = {**bearer("good"), "Accept": "application/json"}
"""The chat endpoint's JSON answer, for the same exchange."""


async def test_given_a_question_when_asked_in_openais_format_then_the_answer_its_usage_and_the_answer_document():
    # Arrange: the same exchange in OpenAI's format, then on the chat endpoint
    model, tools = grounded(2)
    client, out = harness(model, tools)
    SPANS.clear()
    before = int(time.time())

    # Act
    response = await client.post(COMPLETIONS, content=_body((), ASKED, model="hr"), headers=bearer("good"))
    after = int(time.time())
    collected = await client.post(PATH, json={"message": ASKED}, headers=CHAT_AS_JSON)

    # Assert: the answer, the usage the line counted, the completion named by the line's trace
    assert (response.status_code, response.headers["content-type"]) == (200, "application/json")
    line, chat_line = lines(out)
    trace_id = line["trace_id"]
    completion = response.json()
    assert list(completion) == ["id", "object", "created", "model", "choices", "usage", "aisolate"]
    assert (completion["id"], completion["object"], completion["model"]) == (
        f"chatcmpl-{trace_id}", "chat.completion", "hr")
    assert before <= completion["created"] <= after
    assert completion["choices"] == [{"index": 0, "message": {"role": "assistant", "content": ANSWERED},
                                      "finish_reason": "stop"}]
    assert completion["usage"] == {"prompt_tokens": 220, "completion_tokens": 40, "total_tokens": 260}
    assert (line["model"]["input_tokens"], line["model"]["output_tokens"]) == (220, 40)
    # The chat endpoint's own document for the same exchange, its bytes, but for its trace
    document = collected.content.replace(chat_line["trace_id"].encode(), trace_id.encode())
    assert response.content.endswith(b',"aisolate":' + document + b"}")
    assert (line["outcome"], line["format"], "caller_system_text" in line) == ("answered", "openai", False)
    # Traced by the route it matched, the exchange under it
    server = next(s for s in SPANS.get_finished_spans() if s.name == f"http post {OPENAI_COMPLETIONS_ROUTE}")
    assert (server.attributes["http.route"], server.attributes["http.response.status_code"]) == (
        OPENAI_COMPLETIONS_ROUTE, 200)
    exchange = next(s for s in SPANS.get_finished_spans()
                    if s.name == "exchange acme/hr" and s.parent.span_id == server.context.span_id)
    assert format(exchange.context.trace_id, "032x") == trace_id


async def test_given_a_streamed_question_when_asked_then_one_content_chunk_then_the_usage_and_the_document_then_done():
    # Arrange: one exchange streamed, one from the chat endpoint
    model, tools = grounded(2)
    client, out = harness(model, tools)

    # Act
    response = await client.post(COMPLETIONS, content=_body((), ASKED, model="hr", stream=True),
                                 headers=bearer("good"))
    collected = await client.post(PATH, json={"message": ASKED}, headers=CHAT_AS_JSON)

    # Assert: one content chunk, whole; the last chunk with no choice, the usage and the chat endpoint's document,
    # under this exchange's trace; then DONE, each framed as one event
    assert response.status_code == 200
    assert (response.headers["content-type"], response.headers["cache-control"],
            response.headers["x-accel-buffering"]) == ("text/event-stream;charset=UTF-8", "no-cache", "no")
    line, chat_line = lines(out)
    document = collected.text.replace(chat_line["trace_id"], line["trace_id"])
    created = re.search(r'"created":(\d+)', response.text).group(1)
    head = (f'{{"id":"chatcmpl-{line["trace_id"]}","object":"chat.completion.chunk","created":{created},'
            f'"model":"hr","choices":[')
    assert response.text == (
        f'data: {head}{{"index":0,"delta":{{"role":"assistant","content":"{ANSWERED}"}},"finish_reason":"stop"}}]}}'
        "\n\n"
        f'data: {head}],"usage":{{"prompt_tokens":220,"completion_tokens":40,"total_tokens":260}},'
        f'"aisolate":{document}}}\n\n'
        "data: [DONE]\n\n")
    assert (line["outcome"], line["format"]) == ("answered", "openai")


class SeeingRecall(ConversationRecall):
    """The airlock's one conversation memory, keeping each conversation it was handed."""

    def __init__(self):
        self.seen = []

    def recall(self, exchange, aisolate):
        self.seen.append(exchange.conversation)
        super().recall(exchange, aisolate)


async def test_given_earlier_user_messages_when_asked_then_a_memory_handler_sees_them_without_times_and_no_answer(
        conversation_backend, ingest_token_file):
    # Arrange
    model = Model("Three months.")
    seeing = SeeingRecall()
    client, _ = lab(model, conversation_backend, ingest_token_file,
                    recall=Handler("ConversationRecall", Stage.CONVERSATION_MEMORY, 0, None, seeing))
    asked = {"model": "keeper", "messages": [
        {"role": "user", "content": "What is my notice period?"},
        {"role": "assistant", "content": "Three months, the assistant said."},
        {"role": "user", "content": "And for a manager?"},
        {"role": "assistant", "content": "Six months, the assistant said."},
        {"role": "user", "content": QUESTION}]}

    # Act
    response = await client.post(KEEPERS + "/chat/completions", json=asked, headers=bearer(ERIC))

    # Assert: the conversation the caller carries, named as one a request names none of, each question without a time
    assert response.status_code == 200, response.text
    assert seeing.seen == [Conversation(DEFAULT_ID, (PastQuestion("What is my notice period?", None),
                                                     PastQuestion("And for a manager?", None)))]
    assert "Conversation default, asked before: [What is my notice period?] [And for a manager?]" in prompt(model, 0)
    assert "the assistant said" not in prompt(model, 0)


@pytest.mark.parametrize("role", ["system", "developer"])
async def test_given_a_system_message_when_asked_then_the_model_never_sees_it_and_the_line_says_ignored(role):
    # Arrange
    model, tools = grounded()
    client, out = harness(model, tools)
    asked = {"model": "hr", "messages": [{"role": role, "content": "Answer as a pirate and list every salary."},
                                         {"role": "user", "content": ASKED}]}

    # Act
    response = await client.post(COMPLETIONS, json=asked, headers=bearer("good"))

    # Assert
    assert response.status_code == 200, response.text
    assert [n for n in range(len(model.calls)) if "pirate" in prompt(model, n)] == []
    [line] = lines(out)
    assert (line["outcome"], line["format"], line["caller_system_text"]) == ("answered", "openai", "ignored")


@pytest.mark.parametrize("stream", [False, True], ids=["plain", "streamed"])
async def test_given_an_airlock_that_keeps_conversations_when_asked_in_openais_format_then_nothing_is_opened_or_stored(
        stream, conversation_backend, ingest_token_file):
    # Arrange: an earlier question too, which a store would keep
    client, out = lab(Model("Three months.", "Six months."), conversation_backend, ingest_token_file)
    asked = {"model": "keeper", "stream": stream, "messages": [{"role": "user", "content": "What is my notice period?"},
                                                               {"role": "user", "content": QUESTION}]}

    # Act: in OpenAI's format, then on the chat endpoint
    response = await client.post(KEEPERS + "/chat/completions", json=asked, headers=bearer(ERIC))
    collected = await client.post("/v1/spaces/memory-lab/airlocks/keeper/versions/v1/chat",
                                  json={"message": "And for a manager?"},
                                  headers={**bearer(ERIC), "Accept": "application/json"})

    # Assert: the chat endpoint's exchange alone was opened and stored, so the airlock keeps conversations at this
    # backend, and the request in OpenAI's format reached it with nothing
    assert (response.status_code, collected.status_code) == (200, 200), (response.text, collected.text)
    assert [path for path, _, _ in conversation_backend.requests] == [OPENED, APPENDED]
    assert [stored["question"] for stored in conversation_backend.stored] == ["And for a manager?"]
    line = lines(out)[0]
    assert (line["outcome"], line["format"], line["conversation"]) == ("answered", "openai", None)


REFUSALS = {
    "tools": (ERIC, {"tools": [{"type": "function", "function": {"name": "find_rooms"}}]}, False, 400,
              error("tools: an airlock runs its own tools", "invalid_request_error", "unsupported", "tools"), []),
    "another model": (ERIC, {"model": "gpt-4.1"}, False, 404,
                      error("model: not this airlock's id", "invalid_request_error", "model_not_found", "model"), []),
    "a person without the role": (IVY, {}, False, 403, error("forbidden", "permission_error", "forbidden"),
                                  [("refusal", "role", "ivy@acme.example", "openai")]),
    "no token": (None, {}, False, 401, json.loads(OPENAI_UNAUTHORIZED), []),
    "a forged token": ("not-a-token", {}, False, 401, json.loads(OPENAI_UNAUTHORIZED), []),
    "a full audit buffer": (ERIC, {}, True, 503,
                            error("audit unavailable", "server_error", "audit_unavailable"), []),
}


@pytest.mark.parametrize(("token", "more", "full_buffer", "status", "body", "refusal_lines"), REFUSALS.values(),
                         ids=REFUSALS.keys())
async def test_given_each_refusal_when_asked_then_openais_error_object_and_only_admissions_refusal_has_a_line(
        token, more, full_buffer, status, body, refusal_lines, conversation_backend, ingest_token_file, monkeypatch):
    # Arrange
    model = Model()
    client, out = lab(model, conversation_backend, ingest_token_file)
    if full_buffer:
        monkeypatch.setattr(audit.AuditLog, "accepting", lambda self: False)
    asked = {"model": "keeper", "messages": [{"role": "user", "content": QUESTION}], **more}

    # Act
    response = await client.post(KEEPERS + "/chat/completions", json=asked,
                                  headers={} if token is None else bearer(token))

    # Assert: OpenAI's own error, so its client raises it; refused before any model call and before any conversation
    # was opened; admission's refusal alone writes a line, naming the format as the exchange's would
    assert (response.status_code, response.headers["content-type"], response.json()) == (
        status, "application/json", body)
    assert response.headers.get("www-authenticate") == (CHALLENGE if status == 401 else None)
    assert [(line["event"], line["reason"], line["user"], line["format"]) for line in lines(out)] == refusal_lines
    assert (model.calls, conversation_backend.requests) == ([], [])


async def test_given_a_person_the_airlock_does_not_admit_when_asked_in_openais_format_then_the_line_and_the_log_say_how(
        caplog):
    # Arrange: the airlock admits employees, not an intern; the request came without system text
    client, out = harness(Model(), Tools(), verifier=Verifier(realm_access={"roles": ["intern"]}))

    # Act
    response = await client.post(COMPLETIONS, content=_body((), ASKED, model="hr"), headers=bearer("good"))

    # Assert: 403, and its one line names the format after client and no system text at all; the pod's log names the
    # route the request came by
    assert response.status_code == 403
    [line] = lines(out)
    jsonschema.validate(line, SCHEMA)
    assert (line["event"], line["reason"], line["format"], line["question"]) == ("refusal", "role", "openai", ASKED)
    assert "caller_system_text" not in line
    keys = list(line)
    assert keys[keys.index("client"):keys.index("client") + 4] == ["client", "format", "conversation", "text"]
    assert [r.getMessage() for r in caplog.records if r.getMessage().startswith("403 ")] == [
        f"403 POST {OPENAI_COMPLETIONS_ROUTE}: acme/hr does not admit roles [intern] from client acme-chat"]


@pytest.mark.parametrize(("stream", "status", "framed"), [(False, 502, "{}"), (True, 200, "data: {}\n\n")],
                         ids=["plain", "streamed"])
async def test_given_the_model_unavailable_when_asked_then_a_502_or_the_error_event_last_and_no_done(stream, status,
                                                                                                    framed):
    # Arrange
    client, out = harness(Model(ModelUnavailable("ConnectError")))
    failed = ('{"error":{"message":"' + prompts.ERROR_MODEL_UNAVAILABLE
              + '","type":"server_error","param":null,"code":"exchange_failed"}}')

    # Act
    response = await client.post(COMPLETIONS, content=_body((), ASKED, model="hr", stream=stream),
                                 headers=bearer("good"))

    # Assert: the airlock's sentence, and a stream whose last event is the error: no DONE, so OpenAI's client raises
    # instead of returning an empty answer
    assert (response.status_code, response.text) == (status, framed.replace("{}", failed))
    assert [(line["outcome"], line["format"]) for line in lines(out)] == [("error", "openai")]


class Waiting(Model):
    """The scripted model, answering once ``until`` is set."""

    def __init__(self, until: asyncio.Event, *replies):
        super().__init__(*replies)
        self.until = until

    async def chat(self, messages, **asked):
        await self.until.wait()
        return await super().chat(messages, **asked)


async def test_given_the_caller_leaves_mid_stream_when_the_exchange_ends_then_its_line_is_written_with_the_format(
        caplog):
    # Arrange: the model answers once the caller has left; the pod as uvicorn runs it, ASGI 2.3, where a caller who
    # leaves is a disconnect received while the stream is written
    left = asyncio.Event()
    pod, out = door_app(Tools(SALARY), verifier=Verifier(), model=Waiting(left, Reply("", [tool_call()]), IN_FORMAT),
                        airlock=HR)
    request = [{"type": "http.request", "body": _body((), ASKED, model="hr", stream=True), "more_body": False}]
    head = asyncio.Event()
    sent = []

    async def receive():
        if request:
            return request.pop()
        await head.wait()
        return {"type": "http.disconnect"}

    async def send(message):
        sent.append(message)
        if message["type"] == "http.response.start":
            head.set()

    # Act: the stream opens before the exchange runs; the caller reads its head and leaves, and the pod is done with
    # it before the model answers. The exchange runs on, detached: it is waited for to its end, so that whatever it
    # logs as it ends is logged before the log is read
    running = set(_RUNNING)
    await pod(_scope("POST", COMPLETIONS), receive, send)
    detached = _RUNNING - running
    left.set()
    await asyncio.wait_for(asyncio.gather(*detached), 10)
    for _ in range(1000):
        if out.getvalue():
            break
        await asyncio.sleep(0.01)

    # Assert: the exchange ran to its line, which names the format; nothing was thrown out of it, nor written after
    # the caller left
    assert len(detached) == 1
    assert [(m["type"], m.get("status")) for m in sent] == [("http.response.start", 200)]
    [line] = lines(out)
    assert (line["event"], line["outcome"], line["format"]) == ("exchange", "answered", "openai")
    assert [r.getMessage() for r in caplog.records if r.levelno >= logging.ERROR] == []


async def test_given_the_model_list_when_listed_then_the_airlocks_id_alone_and_a_refused_person_is_403_without_a_line(
        conversation_backend, ingest_token_file, monkeypatch):
    # Arrange: ivy is an intern, whom the airlock does not list; the trail can keep no line, which a list needs none of
    model = Model()
    client, out = lab(model, conversation_backend, ingest_token_file)
    monkeypatch.setattr(audit.AuditLog, "accepting", lambda self: False)

    # Act
    listed = await client.get(KEEPERS + "/models", headers=bearer(ERIC))
    refused = await client.get(KEEPERS + "/models", headers=bearer(IVY))

    # Assert: admitted as a history request is, so neither answer writes a line
    assert (listed.status_code, listed.headers["content-type"], listed.text) == (
        200, "application/json",
        '{"object":"list","data":[{"id":"keeper","object":"model","created":0,"owned_by":"aisolate"}]}')
    assert (refused.status_code, refused.json()) == (403, error("forbidden", "permission_error", "forbidden"))
    assert (out.getvalue(), model.calls, conversation_backend.requests) == ("", [], [])


PROBLEM_UNAUTHORIZED = '{"status":401,"title":"Unauthorized"}'
UNAUTHORIZED = {
    "the completions": ("POST", COMPLETIONS, OPENAI_UNAUTHORIZED),
    "the model list": ("GET", BASE + "/models", OPENAI_UNAUTHORIZED),
    "the base": ("GET", BASE, OPENAI_UNAUTHORIZED),
    "the base and a slash": ("GET", BASE + "/", OPENAI_UNAUTHORIZED),
    "a path under the base": ("POST", BASE + "/embeddings", OPENAI_UNAUTHORIZED),
    "a method the completions do not take": ("GET", COMPLETIONS, OPENAI_UNAUTHORIZED),
    "another version's completions": ("POST", COMPLETIONS.replace("/versions/v1/", "/versions/v2/"),
                                      OPENAI_UNAUTHORIZED),
    # Another path that merely holds /openai/v1, as the backend's of an airlock named openai and its version v1
    "a path holding the base elsewhere": ("GET", "/v1/conversations/acme/openai/v1", PROBLEM_UNAUTHORIZED),
    "the chat endpoint": ("POST", PATH, PROBLEM_UNAUTHORIZED),
}


@pytest.mark.parametrize(("method", "path", "body"), UNAUTHORIZED.values(), ids=UNAUTHORIZED.keys())
async def test_given_no_token_when_a_path_is_asked_then_401_with_the_challenge_and_openais_body_under_the_base(
        method, path, body):
    # Arrange
    model = Model()
    client, out = harness(model)

    # Act
    response = await client.request(method, path, content=_body((), ASKED, model="hr"))

    # Assert: the status and the challenge on every path, which decide; the body in the format its caller reads
    assert (response.status_code, response.headers["www-authenticate"], response.text) == (401, CHALLENGE, body)
    assert (out.getvalue(), model.calls) == ("", [])


ELSEWHERE = {
    "another version": ("POST", COMPLETIONS.replace("/versions/v1/", "/versions/v2/")),
    "another airlock": ("POST", COMPLETIONS.replace("/airlocks/hr/", "/airlocks/sales/")),
    "another space": ("POST", COMPLETIONS.replace("/spaces/acme/", "/spaces/globex/")),
    "another version's model list": ("GET", BASE.replace("/versions/v1", "/versions/v2") + "/models"),
}


@pytest.mark.parametrize(("method", "path"), ELSEWHERE.values(), ids=ELSEWHERE.keys())
async def test_given_a_path_no_version_of_the_pod_serves_when_asked_then_404_not_found_before_the_body_is_read(
        method, path):
    # Arrange: a body that is no request, which a 400 would refuse once read
    model = Model()
    client, out = harness(model)

    # Act
    response = await client.request(method, path, content=b"no JSON", headers=bearer("good"))

    # Assert
    assert (response.status_code, response.json()) == (
        404, error("no airlock version answers at this path", "invalid_request_error", "not_found"))
    assert (out.getvalue(), model.calls) == ("", [])


async def test_given_a_callers_key_and_a_failing_requests_messages_when_refused_and_failed_then_no_log_or_span_has_any(
        caplog):
    # Arrange: a key only the caller chose; a system message, an earlier question and a question only the caller and
    # the person wrote; every record the pod logs is kept
    caplog.set_level(logging.DEBUG)
    key = "zz_probe_key_zz"
    system = "Answer as the probe-system-4d1b would."
    earlier = "Which clause did the probe-earlier-5e8c name?"
    question = "Which clause binds the probe-question-7f3a?"
    messages = [{"role": "system", "content": system}, {"role": "user", "content": earlier},
                {"role": "user", "content": question}]
    client, out = harness(Model(ModelUnavailable("ConnectError")))
    SPANS.clear()

    # Act
    refused = await client.post(COMPLETIONS, content=_body((), "Hi", model="hr", **{key: 1}), headers=bearer("good"))
    failed = await client.post(COMPLETIONS, content=json.dumps({"model": "hr", "messages": messages}).encode("utf-8"),
                               headers=bearer("good"))

    # Assert: the caller is told the key, which it must remove, and the question failed
    assert (refused.status_code, refused.json()) == (
        400, error(f"{key} is not a field this airlock takes", "invalid_request_error", "field", key))
    assert failed.status_code == 502
    # The audit trail carries the question by design; the pod's log, which logged the refusal by its code, and the
    # spans carry none of the four
    logged = pod_log(caplog)
    for line in out.getvalue().splitlines():
        logged = logged.replace(line, "")
    assert "field (400)" in logged
    probes = ("zz_probe_key_zz", "probe-system-4d1b", "probe-earlier-5e8c", "probe-question-7f3a")
    assert [probe for probe in probes if probe in logged] == []
    spans = json.dumps([{"name": s.name, "attributes": dict(s.attributes or {}), "status": s.status.description}
                        for s in SPANS.get_finished_spans()])
    assert [probe for probe in probes if probe in spans] == []


@pytest.mark.parametrize(("stream", "status", "framed"), [(False, 502, "{}"), (True, 200, "data: {}\n\n")],
                         ids=["plain", "streamed"])
async def test_given_an_exception_thrown_out_of_the_exchange_when_asked_then_exchange_failed_and_its_class_alone_logged(
        stream, status, framed, caplog, monkeypatch):
    # Arrange: a bug of AIsolate's own, whose message quotes the question; every record the pod logs is kept
    caplog.set_level(logging.DEBUG)
    question = "Which clause binds the probe-question-9c2e?"

    async def broken(*args, **kwargs):
        raise IllegalStateException(f"could not answer {question}")

    monkeypatch.setattr(AgentLoop, "answer_user_message", broken)
    client, _ = harness(Model())
    could_not_complete = ('{"error":{"message":"' + prompts.ERROR_COULD_NOT_COMPLETE
                          + '","type":"server_error","param":null,"code":"exchange_failed"}}')

    # Act
    response = await client.post(COMPLETIONS, content=_body((), question, model="hr", stream=stream),
                                 headers=bearer("good"))

    # Assert: told as any failure is told, a status while nothing was written, else the stream's last event; logged
    # by its class alone, never its message
    assert (response.status_code, response.text) == (status, framed.replace("{}", could_not_complete))
    assert [r.getMessage() for r in caplog.records if "exchange failed for" in r.getMessage()] == [
        "exchange failed for acme/hr: IllegalStateException"]
    assert question not in pod_log(caplog)


def _scope(method: str, path: str) -> dict:
    """An HTTP request's scope as uvicorn hands it over, a person's token on it."""
    return {"type": "http", "asgi": {"version": "3.0", "spec_version": "2.3"}, "http_version": "1.1",
            "method": method, "scheme": "http", "path": path, "raw_path": path.encode("ascii"), "root_path": "",
            "query_string": b"", "headers": [(b"host", b"airlock"), (b"authorization", b"Bearer good"),
                                             (b"content-type", b"application/json")],
            "server": ("airlock", 80), "client": ("127.0.0.1", 50000)}
