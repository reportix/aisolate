"""``conformance/cases/openai/request.json``: OpenAI's chat completion request as an airlock reads it, or the refusal
of its first fault. Shared with the Java airlock."""

import base64

import pytest

from aisolate_airlock import audit, completions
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
