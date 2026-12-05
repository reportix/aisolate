"""``conformance/cases/openai/``: OpenAI's chat completion request as an airlock reads it, or the refusal of its first
fault (``request.json``); what the airlock writes in OpenAI's format, byte for byte, the 401 of a request without a
usable token among it (``answer.json``). Shared with the Java airlock."""

import base64

import pytest

from aisolate_airlock import app, audit, completions, prompts
from conftest import read_case

REQUESTS = read_case("openai", "request.json")


@pytest.mark.parametrize("case", REQUESTS["cases"], ids=[c["id"] for c in REQUESTS["cases"]])
def test_given_a_request_case_when_parsed_then_as_the_case_says(case):
    # Arrange
    body = base64.b64decode(case["body_base64"]) if "body_base64" in case else case["body"].encode("utf-8")
    expect = case["expect"]

    # Act
    try:
        outcome = completions.parse_request(body, REQUESTS["airlock"])
    except completions.CompletionRefused as refused:
        outcome = refused

    # Assert
    if "status" in expect:
        assert set(expect) == {"status", "type", "code", "param", "message"}
        assert isinstance(outcome, completions.CompletionRefused)
        assert (outcome.status, outcome.type, outcome.code, outcome.param, outcome.caller_message) == (
            expect["status"], expect["type"], expect["code"], expect["param"], expect["message"])
        # What a log line, a span or an error handler prints of the exception, its str and its repr: the code, one of
        # a closed set, and the status, so neither the caller's sentence nor a key the caller chose
        assert outcome.args == (f"{outcome.code} ({outcome.status})",)
        assert outcome.caller_message not in repr(outcome)
        if outcome.code == "field":
            # The param ends in the caller's key here; elsewhere it is a word of the airlock's own (model, n)
            assert outcome.param not in str(outcome)
        # A decoder's or a parser's exception holds the body whole: none is chained, as a cause or as a context
        assert (outcome.__cause__, outcome.__context__) == (None, None)
        return
    assert set(expect) == {"question", "earlier", "caller_system_text", "stream"}
    assert isinstance(outcome, completions.CompletionRequest)
    assert (outcome.question, list(outcome.earlier_questions), outcome.caller_system_text, outcome.stream) == (
        expect["question"], expect["earlier"], expect["caller_system_text"], expect["stream"])
    # What a handler is handed, and what the audit line names
    assert [past.text for past in outcome.conversation().view.questions] == expect["earlier"]
    assert outcome.request_format() == audit.RequestFormat(
        "openai", "ignored" if expect["caller_system_text"] else None)


ANSWERS = read_case("openai", "answer.json")
REFUSALS = {
    "forbidden": lambda case: completions.CompletionRefused.forbidden(),
    "audit_unavailable": lambda case: completions.CompletionRefused.audit_unavailable(),
    "not_found": lambda case: completions.CompletionRefused.not_found(),
    "model_not_found": lambda case: completions.CompletionRefused.model_not_found(),
    "exchange_failed": lambda case: completions.CompletionRefused.exchange_failed(case["sentence"]),
}


@pytest.mark.parametrize("case", ANSWERS["cases"], ids=[c["id"] for c in ANSWERS["cases"]])
def test_given_an_answer_case_when_written_then_the_case_bytes(case):
    # Arrange: the document as the chat endpoint's bytes, which no writer may read and write again
    shared = ANSWERS["header"]
    header = completions.Header(shared["id"], shared["created"], shared["model"])
    document = ANSWERS["document"].encode("utf-8")
    expect = case["expect"]
    if "sentence" in case:
        # The case's sentence is the airlock's own, which its chat endpoint tells too
        assert case["sentence"] == prompts.ERROR_MODEL_UNAVAILABLE

    # Act
    status = challenge = None
    kind = case["kind"]
    if kind == "completion":
        written = completions.completion(header, case["content"], case["prompt_tokens"], case["completion_tokens"],
                                         document)
    elif kind == "content_chunk":
        written = completions.content_chunk(header, case["content"]).encode("utf-8")
    elif kind == "last_chunk":
        written = completions.last_chunk(header, case["prompt_tokens"], case["completion_tokens"],
                                         document).encode("utf-8")
    elif kind == "model_list":
        written = completions.model_list(case["ids"])
    elif kind == "error":
        refused = REFUSALS[case["refusal"]](case)
        status, written = refused.status, completions.error_body(refused)
    elif kind == "unauthorized":
        # The pod's own 401, which picks its body by the path, as SecurityConfig's does
        response = app.unauthorized(case["public_url"], case["path"])
        status, challenge, written = response.status_code, response.headers["www-authenticate"], response.body
    else:
        raise AssertionError(f"no such kind of answer: {kind}")

    # Assert: bytes compared as their UTF-8 text, which no other bytes decode to
    if isinstance(expect, str):
        assert written.decode("utf-8") == expect
        return
    assert set(expect) == ({"status", "body", "www_authenticate"} if kind == "unauthorized" else {"status", "body"})
    assert (status, challenge, written.decode("utf-8")) == (expect["status"], expect.get("www_authenticate"),
                                                            expect["body"])
