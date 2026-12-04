"""OpenAI's chat completion request beside the chat endpoint's own rule, and what it is read as; a refusal as the
caller reads it and as a log line prints it."""

import json
from datetime import UTC, datetime

import pytest
from aisolate import Conversation, PastQuestion

from aisolate_airlock import completions
from aisolate_airlock.app import _BadRequest, _chat_request
from aisolate_airlock.completions import CompletionRefused
from aisolate_airlock.conversations import DEFAULT_ID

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
