"""Amazon Bedrock itself rather than a stub: what an airlock asks of its model, for each Region and model the tester
names. Opt-in and never in CI, since it spends the tester's AWS account (cents): ``AISOLATE_BEDROCK_LIVE`` holds
comma-separated ``<region>=<model id>`` pairs, such as ``eu-central-1=eu.amazon.nova-micro-v1:0``, and ``AWS_PROFILE``
names the profile of ``~/.aws/credentials`` whose keys sign the requests (``default`` without it).

Each case prints ``bedrock-live python <region> <model> <case> passed``, or ``failed:`` and why: a refusal as Bedrock
answered it, its code and its message, which the client itself never keeps. The conversation is this test's own, and
the line stays on the tester's machine. The documentation records these lines; nothing here retries a case."""

import configparser
import dataclasses
import json
import os
from pathlib import Path

import httpx2
import pytest

LIVE = os.environ.get("AISOLATE_BEDROCK_LIVE") or ""
if not LIVE.strip():
    pytest.skip("opt-in: AISOLATE_BEDROCK_LIVE names the <region>=<model id> pairs to call", allow_module_level=True)

from mcp.server.mcpserver import MCPServer  # noqa: E402
from mcp.server.transport_security import TransportSecuritySettings  # noqa: E402
from support import AIRLOCK, GOOD, PATH, SALARY, frames, harness, lines  # noqa: E402

from aisolate_airlock import converse, jsonw, llm, prompts, sigv4  # noqa: E402
from aisolate_airlock.mcp_client import ToolServer  # noqa: E402

pytestmark = pytest.mark.anyio


def _pairs() -> list[tuple[str, str]]:
    pairs = []
    for pair in (p.strip() for p in LIVE.split(",")):
        if pair:
            region, _, model = (s.strip() for s in pair.partition("="))
            if not region or not model:
                raise ValueError(f"AISOLATE_BEDROCK_LIVE: {pair} is not <region>=<model id>")
            pairs.append((region, model))
    return pairs


PAIRS = _pairs()
LIVE_PAIRS = pytest.mark.parametrize(("region", "model"), PAIRS, ids=[f"{r} {m}" for r, m in PAIRS])

TOOL = "read_my_records"
# The arguments the tool server declares for it: the entity whose records to read.
READ_MY_RECORDS = {"name": TOOL, "description": "Read my records",
                   "input_schema": '{"type":"object","properties":{"entity":{"type":"string"}},"required":["entity"]}'}
SALARY_QUESTION = "What is my gross salary? Read my records with the read_my_records tool."
# The agent loop's budget of tool calls.
MAX_TOOL_CALLS = 3


class Wire:
    """Bedrock's refusals as it answered them, read off the wire beside the client, which keeps none: the status, the
    code, the message and whether the request carried an output schema. One transport for the async client, one for
    the sync; each request on a connection of its own."""

    def __init__(self):
        self.refusals: list[tuple[int, str | None, str | None, bool]] = []
        wire = self

        class Async(httpx2.AsyncBaseTransport):
            async def handle_async_request(self, request: httpx2.Request) -> httpx2.Response:
                async with httpx2.AsyncHTTPTransport() as network:
                    response = await network.handle_async_request(request)
                    content = await response.aread()
                return wire._read(request, response, content)

        class Sync(httpx2.BaseTransport):
            def handle_request(self, request: httpx2.Request) -> httpx2.Response:
                with httpx2.HTTPTransport() as network:
                    response = network.handle_request(request)
                    content = response.read()
                return wire._read(request, response, content)

        self.transport, self.sync_transport = Async(), Sync()

    def _read(self, request: httpx2.Request, response: httpx2.Response, content: bytes) -> httpx2.Response:
        if not response.is_success:
            self.refusals.append((response.status_code, converse.error_type(response.headers, content),
                                  converse.error_message(response.headers, content),
                                  "outputConfig" in json.loads(request.content)))
        # The content is decoded already: its encoding and length no longer describe it
        headers = [(k, v) for k, v in response.headers.items()
                   if k.lower() not in ("content-encoding", "content-length", "transfer-encoding")]
        return httpx2.Response(response.status_code, headers=headers, content=content, request=request)

    def last_refusal(self) -> str | None:
        """Bedrock's last refusal: its status, its code and its message."""
        if not self.refusals:
            return None
        status, code, message, _ = self.refusals[-1]
        return f"{status} {code}: {message}"

    def why(self, failed: Exception) -> str:
        """Why a call failed: Bedrock's last refusal as it answered it, otherwise what was raised."""
        return self.last_refusal() or f"{type(failed).__name__}: {failed}"

    def schema_refused(self) -> bool:
        """Whether the model refused the output schema, as the client recognises it."""
        return any(converse.refusal(*refused) == "schema" for refused in self.refusals)


def _credentials() -> sigv4.StaticCredentials:
    profiles = configparser.ConfigParser()
    profiles.read(Path.home() / ".aws" / "credentials")
    profile = profiles[os.environ.get("AWS_PROFILE") or "default"]
    return sigv4.StaticCredentials(profile["aws_access_key_id"], profile["aws_secret_access_key"])


def _bedrock(region: str, model: str, wire: Wire) -> llm.Bedrock:
    """The model on Bedrock's endpoint in ``region``, signed with the profile's keys, with the pod's read timeout."""
    return llm.Bedrock("live", f"https://bedrock-runtime.{region}.amazonaws.com", model, 90.0, wire.transport,
                       wire.sync_transport, region=region, credentials=_credentials())


def _verdict(region: str, model: str, case: str, problem: str | None, path: str | None = None) -> str | None:
    """Prints the case's line, and returns its problem: None when it passed."""
    print(f"bedrock-live python {region} {model} {case} {'passed' if problem is None else 'failed'}"
          + ("" if path is None else f" {path}") + ("" if problem is None else f": {problem}"))
    return problem


def _not_json_with_text(said: str) -> str | None:
    """What keeps the answer from being a JSON object whose text is a string, without quoting it; None when nothing
    does. A fenced block's content counts."""
    body = said.strip()
    if body.startswith("```") and body.endswith("```") and len(body) >= 6:
        body = body[3:-3].strip()
        body = body[4:].strip() if body.startswith("json") else body
    if not body:
        return "the answer was blank"
    try:
        parsed = json.loads(body)
    except ValueError:
        return "the answer was not JSON"
    if isinstance(parsed, dict) and isinstance(parsed.get("text"), str):
        return None
    return "the answer was JSON without text"


@LIVE_PAIRS
def test_given_a_bedrock_model_when_a_handler_chats_then_the_answer_is_not_blank(region, model):
    # Arrange
    wire = Wire()
    bedrock = _bedrock(region, model, wire)

    # Act
    try:
        said, problem = bedrock.ask("Say hello in one word."), None
    except Exception as failed:  # noqa: BLE001 - recorded with Bedrock's own reason
        said, problem = "", wire.why(failed)

    # Assert
    if problem is None and not said.strip():
        problem = "the answer was blank"
    assert _verdict(region, model, "plain", problem) is None


@LIVE_PAIRS
async def test_given_the_tool_read_my_records_when_the_loops_model_is_asked_then_it_calls_it_once_and_answers_in_text(
        region, model):
    # Arrange
    wire = Wire()
    bedrock = _bedrock(region, model, wire)
    messages = [{"role": "user", "content": SALARY_QUESTION}]
    called: list[str] = []

    # Act: the loop's tool rounds, as the exchange runs them, three calls at most
    try:
        reply = await bedrock.chat(messages, tools=[READ_MY_RECORDS])
        while reply.tool_calls and len(called) < MAX_TOOL_CALLS:
            messages.append({"role": "assistant", "content": reply.text, "tool_calls": reply.tool_calls})
            for call in reply.tool_calls:
                name = (call.get("function") or {}).get("name") or ""
                called.append(name)
                messages.append({"role": "tool", "tool_name": name, "content": (
                    jsonw.dumps(SALARY) if name == TOOL else f"Tool not available: {name}")})
            reply = await bedrock.chat(messages, tools=[READ_MY_RECORDS])
        problem = None
    except llm.ModelUnavailable as failed:
        reply, problem = None, wire.why(failed)

    # Assert
    if problem is None:
        if called != [TOOL]:
            problem = f"the tools called were {called}"
        elif reply.tool_calls:
            problem = "it asked for more tools after the tool's result"
        elif not reply.text.strip():
            problem = "no text after the tool's result"
    assert _verdict(region, model, "tools", problem) is None


@LIVE_PAIRS
async def test_given_the_answer_format_when_the_format_request_is_sent_then_json_with_text_or_asked_again_in_words(
        region, model):
    # Arrange: the platform's sentences, a question and its draft, as the loop asks for the format
    wire = Wire()
    bedrock = _bedrock(region, model, wire)
    request = [
        {"role": "system", "content": prompts.PLATFORM_PREAMBLE + "\n\nYou answer HR questions.\n\n"
         + prompts.ANSWER_FORMAT_INSTRUCTION},
        {"role": "user", "content": "How many days of paid leave does a new employee get?"},
        {"role": "assistant", "content": "Twenty-five days a year."},
        {"role": "user", "content": prompts.ANSWER_IN_FORMAT}]

    # Act
    try:
        said, problem = (await bedrock.chat(request, schema=prompts.ANSWER_FORMAT_SCHEMA)).text, None
    except llm.ModelUnavailable as failed:
        said, problem = "", wire.why(failed)

    # Assert: the schema, or its refusal and the same request in words
    path = "words" if wire.schema_refused() else "schema"
    if problem is None and path == "schema":
        problem = _not_json_with_text(said)
    elif problem is None and path == "words" and not said.strip():
        problem = "the answer in words was blank"
    assert _verdict(region, model, "format", problem, path) is None


@LIVE_PAIRS
async def test_given_the_hr_airlock_on_bedrock_when_an_exchange_runs_then_it_ends_in_done_and_its_audit_names_bedrock(
        region, model):
    # Arrange: test_wire's harness and its in-process MCP server, the airlock on Bedrock
    tools = MCPServer("aisolate-tool-server")

    @tools.tool()
    def read_my_records(entity: str) -> str:
        """Read my records"""
        return jsonw.dumps(SALARY)

    mcp_app = tools.streamable_http_app(stateless_http=True, json_response=True, transport_security=(
        TransportSecuritySettings(enable_dns_rebinding_protection=False)))
    wire = Wire()
    client, out = harness(_bedrock(region, model, wire),
                          ToolServer("http://tools:8081/mcp", transport=httpx2.ASGITransport(app=mcp_app)),
                          airlock=dataclasses.replace(AIRLOCK, model="bedrock"))

    # Act
    async with mcp_app.router.lifespan_context(mcp_app):
        response = await client.post(PATH, json={"message": "What is my gross salary?"}, headers=GOOD)

    # Assert
    events = frames(response.text)
    errors = [event["message"] for kind, event in events if kind == "error"]
    audited = lines(out)
    provider = audited[0]["model"]["provider"] if len(audited) == 1 else None
    if errors:
        refused = wire.last_refusal() if errors[0] == prompts.ERROR_MODEL_UNAVAILABLE else None
        problem = f"error event: {errors[0]}" + ("" if refused is None else f" ({refused})")
    elif not events or events[-1][0] != "done":
        problem = "it did not end in done"
    elif provider != "bedrock":
        problem = f"{len(audited)} audit lines, the provider {provider}"
    else:
        problem = None
    assert _verdict(region, model, "exchange", problem) is None
