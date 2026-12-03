import decimal
import json

import httpx2
import pytest
from support import Converse, converse_text

from aisolate_airlock import converse, llm, prompts, sigv4
from conftest import read_case

SHARED = read_case("llm", "converse.json")
ENTRY = SHARED["entry"]
REQUESTS = SHARED["requests"]
ANSWERS = SHARED["answers"]

pytestmark = pytest.mark.anyio


def _model(stub: Converse, model: str) -> llm.Bedrock:
    """The file's entry on the stub, with ``model``; its keys sign, and the signature is not compared."""
    return llm.Bedrock(ENTRY["id"], f"https://bedrock-runtime.{ENTRY['region']}.amazonaws.com", model,
                       transport=stub.transport, region=ENTRY["region"],
                       credentials=sigv4.StaticCredentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY"))


def _loops(messages: list[dict]) -> list[dict]:
    """The case's neutral messages as the agent loop builds them: an assistant's calls as this provider returned them,
    a tool message naming its tool, each answering the previous assistant's calls in order."""
    out = []
    for m in messages:
        if m["role"] == "tool":
            out.append({"role": "tool", "content": m["content"], "tool_name": m["name"]})
        elif m.get("tool_calls"):
            out.append({"role": "assistant", "content": m["content"], "tool_calls": [
                {"id": c["id"], "function": {"name": c["name"], "arguments": c["arguments"]}}
                for c in m["tool_calls"]]})
        else:
            out.append({"role": m["role"], "content": m["content"]})
    return out


@pytest.mark.parametrize("case", REQUESTS, ids=[c["id"] for c in REQUESTS])
async def test_given_the_loops_messages_when_sent_to_bedrock_then_the_path_and_the_body_of_the_case(case):
    # Arrange: the stub's answer only ends the call; the request is what the case pins
    stub = Converse(converse_text("Twelve days."))
    model = _model(stub, case.get("model", ENTRY["model"]))
    schema = prompts.ANSWER_FORMAT_SCHEMA if case.get("schema") == "answer_format" else None

    # Act
    await model.chat(_loops(case["messages"]), tools=case.get("tools"), schema=schema)

    # Assert
    [request] = stub.requests
    assert request.method == "POST"
    assert request.url.raw_path.decode("ascii") == case["expect"]["path"]
    assert json.loads(request.content, parse_float=decimal.Decimal) == case["expect"]["body"]


@pytest.mark.parametrize("case", ANSWERS, ids=[c["id"] for c in ANSWERS])
async def test_given_converses_answer_when_read_then_the_text_tool_calls_and_tokens_of_the_case(case):
    # Arrange
    stub = Converse(httpx2.Response(200, text=json.dumps(case["body"], default=float)))
    model = _model(stub, ENTRY["model"])

    # Act
    reply = await model.chat([{"role": "user", "content": "How many holidays has Elena left?"}])

    # Assert
    read = {"text": reply.text,
            "tool_calls": [{"id": c["id"], "name": c["function"]["name"], "arguments": c["function"]["arguments"]}
                           for c in reply.tool_calls],
            "input_tokens": reply.input_tokens, "output_tokens": reply.output_tokens}
    assert read == case["expect"]


def test_given_the_answer_format_when_closed_then_the_cases_adapted_schema():
    # Arrange: the answer format's schema, ANSWER_FORMAT_SCHEMA, read from the prompts' file
    schema = prompts.ANSWER_FORMAT_SCHEMA

    # Act
    closed = converse.closed_schema(schema)

    # Assert
    assert closed == SHARED["adapted_schema"]
