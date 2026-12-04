import dataclasses
import json
import logging
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import httpx2
import pytest
from aisolate import LlmError
from mcp.server.mcpserver import MCPServer
from mcp.server.transport_security import TransportSecuritySettings
from support import (AIRLOCK, GOOD, IN_FORMAT, PATH, SALARY, Converse, converse_refusal, converse_text,
                     converse_tool_use, egress, frames, harness, lines)

from aisolate_airlock import converse, jsonw, llm, prompts, sigv4
from aisolate_airlock.mcp_client import ToolServer
from conftest import SPANS

pytestmark = pytest.mark.anyio

MODEL = "eu.anthropic.claude-haiku-5-5"
URL = "https://bedrock-runtime.eu-central-1.amazonaws.com"
KEY_ID = "AKIDEXAMPLE"
SECRET = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY"

# What a refusal's body holds in every error test: it can quote the conversation.
SENTINEL = "ROW-SECRET-7731"
BODY = json.dumps({"message": SENTINEL})

CREDENTIALS = f"{MODEL} (model claude): the credentials were refused; set them again on the model in AIsolate"
ACCESS = (f"{MODEL} (model claude): access was denied; the credentials may not invoke it, or the account lacks the "
          "model")

# Objects inside objects and arrays, spaced; one already allows more properties.
SCHEMA = """{"type": "object",
 "properties": {"text": {"type": "string"},
                "cell": {"type": "object", "properties": {"row": {"type": "string"}}},
                "figures": {"type": "array",
                            "items": {"type": "object", "additionalProperties": true,
                                      "properties": {"id": {"type": "string"}}}}},
 "required": ["text"]}"""

# Amazon Nova's refusal of the output schema.
NOT_SUPPORTED = '{"message":"This model doesn\'t support the outputConfig field"}'

READ_RECORDS = {"name": "read_records", "description": "Reads an employee's HR records",
                "input_schema": '{"type":"object","properties":{"who":{"type":"string"}},"required":["who"]}'}


def _bedrock(stub: Converse | None = None, url: str = URL, read_timeout: float = 10.0) -> llm.Bedrock:
    """The LLM claude, as the pod's catalogue gives it: on ``stub`` when there is one, otherwise on the network."""
    transport = None if stub is None else stub.transport
    return llm.Bedrock("claude", url, MODEL, read_timeout, transport, transport, region="eu-central-1",
                       credentials=sigv4.StaticCredentials(KEY_ID, SECRET))


def _in_body(status: int, code: str) -> httpx2.Response:
    """A refusal whose code is in the body's ``__type``, with no ``x-amzn-ErrorType`` header."""
    return httpx2.Response(status, content=json.dumps(
        {"__type": f"com.amazon.coral.service#{code}", "message": SENTINEL}).encode())


def test_given_a_question_when_asked_then_one_converse_request_signed_for_the_urls_region():
    # Arrange
    stub = Converse(converse_text("Hello."))
    model = _bedrock(stub)

    # Act
    answer = model.ask("Say hello.")

    # Assert: signed over exactly the bytes posted, to exactly the URL; no temperature, as for openai
    [request] = stub.requests
    assert (request.method, request.url.raw_path) == ("POST", f"/model/{MODEL}/converse".encode())
    assert re.fullmatch(r"AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/\d{8}/eu-central-1/bedrock/aws4_request, "
                        r"SignedHeaders=content-type;host;x-amz-date, Signature=[0-9a-f]{64}",
                        request.headers["authorization"])
    signed = sigv4.sign("POST", f"{URL}/model/{MODEL}/converse", {"Content-Type": "application/json"},
                        request.content, sigv4.Credentials(KEY_ID, SECRET), "eu-central-1", "bedrock",
                        request.headers["x-amz-date"])
    assert request.headers["authorization"] == signed["Authorization"]
    assert "temperature" not in stub.sent(0)["inferenceConfig"]
    assert SECRET not in repr(request.headers) + repr(model) + repr(vars(model))
    assert answer == "Hello."


async def test_given_a_tool_round_when_asked_then_the_result_answers_its_call_by_id():
    # Arrange: as the agent loop asks, the model asking for read_records once, then answering
    stub = Converse(converse_tool_use("tooluse_kXt2", "read_records", {"who": "elena"}), converse_text("Twelve days."))
    model = _bedrock(stub)
    messages = [{"role": "user", "content": "How many holidays has Elena left?"}]

    # Act
    called = await model.chat(messages, tools=[READ_RECORDS])
    messages += [{"role": "assistant", "content": called.text, "tool_calls": called.tool_calls},
                 {"role": "tool", "content": '{"holidays_left": "12 days"}', "tool_name": "read_records"}]
    reply = await model.chat(messages, tools=[READ_RECORDS])

    # Assert: the tool offered, then the call and its result tied by the answer's id
    assert called.tool_calls == [{"id": "tooluse_kXt2", "function": {"name": "read_records",
                                                                     "arguments": {"who": "elena"}}}]
    assert stub.sent(0)["toolConfig"]["tools"][0]["toolSpec"]["name"] == "read_records"
    sent = stub.sent(1)["messages"]
    assert sent[1] == {"role": "assistant", "content": [
        {"toolUse": {"toolUseId": "tooluse_kXt2", "name": "read_records", "input": {"who": "elena"}}}]}
    assert sent[2] == {"role": "user", "content": [
        {"toolResult": {"toolUseId": "tooluse_kXt2", "content": [{"text": '{"holidays_left": "12 days"}'}]}}]}
    assert reply.text == "Twelve days."


async def test_given_the_answer_format_when_asked_in_format_then_the_schema_closed_on_every_object():
    # Arrange: what the agent loop's format request asks
    stub = Converse(converse_text("{}"))

    # Act
    await _bedrock(stub).chat([{"role": "user", "content": "Answer in the format."}], schema=SCHEMA)

    # Assert: Claude accepts a schema only when no object of it admits other properties
    output = stub.sent(0)["outputConfig"]["textFormat"]
    assert (output["type"], output["structure"]["jsonSchema"]["name"]) == ("json_schema", "response_schema")
    assert output["structure"]["jsonSchema"]["schema"] == converse.closed_schema(SCHEMA) == (
        '{"type":"object","properties":{"text":{"type":"string"},'
        '"cell":{"type":"object","properties":{"row":{"type":"string"}},"additionalProperties":false},'
        '"figures":{"type":"array","items":{"type":"object",'
        '"properties":{"id":{"type":"string"}},"additionalProperties":false}}},'
        '"required":["text"],"additionalProperties":false}')


async def test_given_a_model_refusing_output_config_when_asked_in_format_then_asked_again_without_and_never_again():
    # Arrange: Amazon Nova's refusal, then two answers in words
    stub = Converse(converse_refusal(400, "ValidationException", NOT_SUPPORTED),
                    converse_text("Twelve days, in words."), converse_text("Three months, in words."))
    model = _bedrock(stub)
    asked = [{"role": "user", "content": "Answer in the format."}]

    # Act
    reply = await model.chat(asked, schema=SCHEMA)
    await model.chat(asked, schema=SCHEMA)

    # Assert: the loop then asks for the format in words alone
    assert len(stub.requests) == 3
    assert ["outputConfig" in stub.sent(i) for i in range(3)] == [True, False, False]
    assert reply.text == "Twelve days, in words."


def _refused(status: int, code: str, body: str = BODY):
    """Bedrock's refusal with its code in ``x-amzn-ErrorType``, made afresh for each test."""
    return lambda: converse_refusal(status, code, body)


REFUSALS = [
    # A Region the account has not enabled answers as a wrong key does
    ("403 UnrecognizedClientException", _refused(403, "UnrecognizedClientException"), CREDENTIALS),
    ("403 InvalidSignatureException", _refused(403, "InvalidSignatureException"), CREDENTIALS),
    ("403 SignatureDoesNotMatch", _refused(403, "SignatureDoesNotMatch"), CREDENTIALS),
    ("400 IncompleteSignatureException", _refused(400, "IncompleteSignatureException"), CREDENTIALS),
    ("403 MissingAuthenticationTokenException", _refused(403, "MissingAuthenticationTokenException"), CREDENTIALS),
    # The code in the body's __type, where no x-amzn-ErrorType header names it
    ("403 InvalidClientTokenId in __type", lambda: _in_body(403, "InvalidClientTokenId"), CREDENTIALS),
    ("403 ExpiredTokenException in __type", lambda: _in_body(403, "ExpiredTokenException"), CREDENTIALS),
    # Valid credentials, a model the account lacks
    ("403 AccessDeniedException", _refused(403, "AccessDeniedException"), ACCESS),
    ("429 ThrottlingException", _refused(429, "ThrottlingException"), "HTTP 429 ThrottlingException"),
    ("400 ServiceQuotaExceededException", _refused(400, "ServiceQuotaExceededException"),
     "HTTP 400 ServiceQuotaExceededException"),
    ("429 ModelNotReadyException", _refused(429, "ModelNotReadyException"), "HTTP 429 ModelNotReadyException"),
    ("408 ModelTimeoutException in __type", lambda: _in_body(408, "ModelTimeoutException"),
     "HTTP 408 ModelTimeoutException"),
    ("424 ModelErrorException", _refused(424, "ModelErrorException"), "HTTP 424 ModelErrorException"),
    ("503 ServiceUnavailableException", _refused(503, "ServiceUnavailableException"),
     "HTTP 503 ServiceUnavailableException"),
    ("500 InternalServerException", _refused(500, "InternalServerException"), "HTTP 500 InternalServerException"),
    # A gateway's answer, with no AWS code at all
    ("502 without a code", lambda: httpx2.Response(502, content=BODY.encode()), "HTTP 502"),
    ("400 ValidationException", _refused(400, "ValidationException"), "HTTP 400 ValidationException"),
    # Names outputConfig, on a request that carried none: not the format's fallback
    ("400 ValidationException naming outputConfig, none sent",
     _refused(400, "ValidationException", json.dumps({"message": f"outputConfig {SENTINEL}"})),
     "HTTP 400 ValidationException"),
    ("404 ResourceNotFoundException", _refused(404, "ResourceNotFoundException"), "HTTP 404 ResourceNotFoundException"),
]


@pytest.mark.parametrize("called", ["chat", "ask"])
@pytest.mark.parametrize(("refusal", "message"), [r[1:] for r in REFUSALS], ids=[r[0] for r in REFUSALS])
async def test_given_bedrocks_refusal_when_asked_then_its_sentence_or_model_unavailable(caplog, called, refusal,
                                                                                        message):
    # Arrange
    caplog.set_level(logging.DEBUG)
    stub = Converse(refusal())
    model = _bedrock(stub)
    SPANS.clear()

    # Act
    with pytest.raises(Exception) as failed:
        if called == "chat":
            await model.chat([{"role": "user", "content": "How many holidays has Elena left?"}])
        else:
            model.ask("How many holidays has Elena left?")

    # Assert: one request, no retry; the chat's ModelUnavailable, or the handler's LlmError for the two sentences and
    # httpx2's own error otherwise; the exception, the model's span and the log never quote the body
    if called == "chat":
        assert (type(failed.value), str(failed.value)) == (llm.ModelUnavailable, message)
    elif message in (CREDENTIALS, ACCESS):
        assert (type(failed.value), str(failed.value)) == (LlmError, message)
    else:
        assert type(failed.value) is httpx2.HTTPStatusError
    assert all(secret not in str(failed.value) + repr(failed.value) + caplog.text for secret in (SENTINEL, SECRET))
    assert all(SENTINEL not in str(value) for span in SPANS.get_finished_spans()
               for value in span.attributes.values())
    assert len(stub.requests) == 1


CLASSES = [
    ("credentials", converse_refusal(403, "UnrecognizedClientException", BODY), False, "credentials"),
    ("credentials-in-__type", _in_body(403, "ExpiredTokenException"), False, "credentials"),
    ("access", converse_refusal(403, "AccessDeniedException", BODY), False, "access"),
    ("schema", converse_refusal(400, "ValidationException", NOT_SUPPORTED), True, "schema"),
    ("schema-said-in-the-header", httpx2.Response(400, headers={
        "x-amzn-ErrorType": "ValidationException", "x-amzn-error-message": "outputConfig is not supported"},
        content=BODY.encode()), True, "schema"),
    ("transient-by-code", converse_refusal(400, "ServiceQuotaExceededException", BODY), False, "transient"),
    ("transient-by-status", converse_refusal(429, "SomethingNewException", BODY), False, "transient"),
    ("transient-without-a-code", httpx2.Response(502, content=BODY.encode()), False, "transient"),
    ("permanent", converse_refusal(400, "ValidationException", BODY), True, "permanent"),
    ("permanent-outputConfig-none-sent", converse_refusal(400, "ValidationException", NOT_SUPPORTED), False,
     "permanent"),
]


@pytest.mark.parametrize(("refused", "had_schema", "expected"), [c[1:] for c in CLASSES], ids=[c[0] for c in CLASSES])
def test_given_bedrocks_refusal_when_classified_then_the_class_of_its_code_or_status(refused, had_schema, expected):
    # Arrange
    code = converse.error_type(refused.headers, refused.content)

    # Act
    kind = converse.refusal(refused.status_code, code, converse.error_message(refused.headers, refused.content),
                            had_schema)

    # Assert
    assert kind == expected


async def test_given_a_model_slower_than_the_read_timeout_when_asked_then_model_unavailable(monkeypatch):
    # Arrange: Converse on 127.0.0.1, answering after two seconds
    for name in ("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"):
        monkeypatch.delenv(name, raising=False)
    received, released = [], threading.Event()

    class Slow(BaseHTTPRequestHandler):
        def do_POST(self):
            received.append(self.rfile.read(int(self.headers["Content-Length"])))
            released.wait(2)
            try:
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(b"{}")
            except OSError:
                pass  # the client gave up on it long ago

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Slow)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    model = _bedrock(url=f"http://127.0.0.1:{server.server_port}", read_timeout=0.3)
    started = time.monotonic()

    # Act
    try:
        with pytest.raises(llm.ModelUnavailable) as failed:
            await model.chat([{"role": "user", "content": "How many holidays has Elena left?"}])
    finally:
        took = time.monotonic() - started
        released.set()
        server.shutdown()
        server.server_close()

    # Assert: the exchange's budget, not the client, decides how long a model may take
    assert str(failed.value) == "ReadTimeout"
    assert took < 1.5
    assert len(received) == 1


async def test_given_reasoning_beside_the_text_when_answered_then_only_the_text_remains():
    # Arrange
    stub = Converse(httpx2.Response(200, json={
        "output": {"message": {"role": "assistant", "content": [
            {"reasoningContent": {"reasoningText": {"text": "thinking", "signature": "EqoBCkgIAhABGAIiQL"}}},
            {"text": "Hello."}]}},
        "stopReason": "end_turn", "usage": {"inputTokens": 12, "outputTokens": 30, "totalTokens": 42}}))

    # Act
    reply = await _bedrock(stub).chat([{"role": "user", "content": "Say hello."}])

    # Assert: the text and the tokens stay
    assert (reply.text, reply.tool_calls, reply.input_tokens, reply.output_tokens) == ("Hello.", [], 12, 30)


async def test_given_the_controllers_proxy_env_when_bedrock_is_asked_then_the_connect_goes_through_egress(monkeypatch):
    # Arrange
    server, seen = egress()
    monkeypatch.setenv("HTTPS_PROXY", f"http://127.0.0.1:{server.server_port}")
    monkeypatch.setenv("NO_PROXY", "localhost,.svc,.cluster.local")
    model = _bedrock(read_timeout=2.0)

    # Act
    try:
        with pytest.raises(llm.ModelUnavailable):
            await model.chat([{"role": "user", "content": "How many holidays has Elena left?"}])
    finally:
        server.shutdown()
        server.server_close()

    # Assert: the signed request goes inside the tunnel, which the proxy only opens
    assert seen == ["bedrock-runtime.eu-central-1.amazonaws.com:443"]


async def test_given_a_chat_when_traced_then_the_span_names_the_llm_and_the_system_bedrock_converse():
    # Arrange
    stub = Converse(converse_text("Hello."))
    SPANS.clear()
    before = llm.TOKENS.labels(airlock="hr", version="v1", gen_ai_token_type="total", gen_ai_operation_name="chat",
                               gen_ai_system="bedrock_converse", gen_ai_request_model=MODEL)._value.get()

    # Act
    await _bedrock(stub).chat([{"role": "user", "content": "Say hello."}], airlock="hr", version="v1")

    # Assert: the system is Spring AI's name for Bedrock, which the Java runtime uses too
    [span] = [s for s in SPANS.get_finished_spans() if s.name == f"chat {MODEL}"]
    assert {k: span.attributes[k] for k in ("aisolate.llm", "gen_ai.request.model", "gen_ai.system",
                                            "gen_ai.usage.input_tokens", "gen_ai.usage.output_tokens")} == {
        "aisolate.llm": "claude", "gen_ai.request.model": MODEL, "gen_ai.system": "bedrock_converse",
        "gen_ai.usage.input_tokens": "12", "gen_ai.usage.output_tokens": "3"}
    assert llm.TOKENS.labels(airlock="hr", version="v1", gen_ai_token_type="total", gen_ai_operation_name="chat",
                             gen_ai_system="bedrock_converse", gen_ai_request_model=MODEL)._value.get() == before + 15


@pytest.mark.parametrize("input", ["salary", ["salary", "bonus"]], ids=["one text", "a list"])
def test_given_bedrock_when_asked_to_embed_then_cannot_embed_and_nothing_sent(input):
    # Arrange
    stub = Converse()
    model = _bedrock(stub)

    # Act
    with pytest.raises(LlmError) as failed:
        model.embed(input, "hr", "v1")

    # Assert
    assert str(failed.value) == (f"{MODEL} (model claude) cannot embed: name an embedding model such as nomic in "
                                 "aisolate.llm(...)")
    assert stub.requests == []


async def test_given_bedrock_and_a_stateless_mcp_server_when_asked_then_the_whole_exchange_over_the_wire():
    # Arrange
    tools = MCPServer("aisolate-tool-server")

    @tools.tool()
    def read_my_records(entity: str) -> str:
        """Read my records"""
        return jsonw.dumps(SALARY)

    mcp_app = tools.streamable_http_app(stateless_http=True, json_response=True, transport_security=(
        TransportSecuritySettings(enable_dns_rebinding_protection=False)))
    stub = Converse(converse_tool_use("tooluse_w1", "read_my_records", {"entity": "hr.compensation"}, 900, 20),
                    converse_text(IN_FORMAT, 1000, 60))
    client, out = harness(_bedrock(stub), ToolServer("http://tools:8081/mcp", transport=httpx2.ASGITransport(
        app=mcp_app)), airlock=dataclasses.replace(AIRLOCK, model="bedrock"))

    # Act
    async with mcp_app.router.lifespan_context(mcp_app):
        response = await client.post(PATH, json={"message": "What is my gross salary?"}, headers=GOOD)

    # Assert
    assert [kind for kind, _ in frames(response.text)] == ["tool_call", "evidence", "answer_chunk", "done"]
    assert frames(response.text)[2][1]["content"] == "Your gross salary is 78,000 EUR."
    assert [t["toolSpec"]["name"] for t in stub.sent(0)["toolConfig"]["tools"]] == ["read_my_records"]
    call, result = stub.sent(1)["messages"][-2:]
    assert call == {"role": "assistant", "content": [{"toolUse": {
        "toolUseId": "tooluse_w1", "name": "read_my_records", "input": {"entity": "hr.compensation"}}}]}
    [block] = result["content"]
    [returned] = block["toolResult"]["content"]
    assert (result["role"], block["toolResult"]["toolUseId"]) == ("user", "tooluse_w1")
    assert returned["text"].startswith('{"evidence_id":"ev-1","row_count":1,"rows":[{"row":"r1"')
    [line] = lines(out)
    assert line["model"] == {"provider": "bedrock", "name": MODEL, "calls": 2, "input_tokens": 1900,
                             "output_tokens": 80}
    assert line["tools"][0]["sql_hash"] == "3f9a1c0d2b7e"


async def test_given_bedrock_refusing_the_main_models_credentials_when_asked_then_the_loops_log_names_the_sentence(
        caplog):
    # Arrange
    stub = Converse(converse_refusal(403, "UnrecognizedClientException", BODY))
    client, out = harness(_bedrock(stub), airlock=dataclasses.replace(AIRLOCK, model="bedrock"))

    # Act
    response = await client.post(PATH, json={"message": "What is my gross salary?"}, headers=GOOD)

    # Assert: the operator learns what to fix from the pod's log; the user, that the model is out
    assert frames(response.text) == [("error", {"message": prompts.ERROR_MODEL_UNAVAILABLE, "type": "error"})]
    assert f"model endpoint bedrock failed with {CREDENTIALS}" in caplog.text
    assert SENTINEL not in caplog.text + response.text + out.getvalue()


async def test_given_a_question_with_a_lone_surrogate_when_asked_then_sent_as_its_escape_as_jackson_writes_it():
    # Arrange
    stub = Converse(converse_text("Three months."))

    # Act
    reply = await _bedrock(stub).chat([{"role": "user", "content": "Is my \ud800 notice period three months?"}])

    # Assert: signed over the bytes sent, the escape among them
    assert reply.text == "Three months."
    assert b"Is my \\uD800 notice" in stub.requests[0].content
    assert stub.sent(0)["messages"][0]["content"][0]["text"] == "Is my \ud800 notice period three months?"
