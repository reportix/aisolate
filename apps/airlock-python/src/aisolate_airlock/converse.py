"""Amazon Bedrock's Converse API as the Java airlock speaks it through Spring AI's Converse module: the request the
agent loop's messages become, what is read of the answer, and the class of a refusal. The request and the reading
are pinned by ``conformance/cases/llm/converse.json``, which the Java runtime produced.

A refusal's body is read for its error code and, only to recognise a refused output schema, its message: neither
body nor message is ever kept, since either can quote the conversation."""

from __future__ import annotations

import json
from collections.abc import Mapping
from urllib.parse import quote

from aisolate_airlock.answer_format import java_strip

# The key or the signature not recognised. A Region the account has not enabled says the same.
CREDENTIALS = frozenset({"UnrecognizedClientException", "InvalidSignatureException", "SignatureDoesNotMatch",
                         "IncompleteSignatureException", "MissingAuthenticationTokenException", "InvalidClientTokenId",
                         "ExpiredTokenException"})
ACCESS = "AccessDeniedException"
TRANSIENT = frozenset({"ThrottlingException", "ServiceQuotaExceededException", "ModelNotReadyException",
                       "ModelTimeoutException", "ModelErrorException", "ServiceUnavailableException",
                       "InternalServerException"})


def closed_schema(schema: str) -> str:
    """The schema with ``"additionalProperties": false`` at the end of every object: Claude on Bedrock accepts a schema
    only so, and the answer format's sets it nowhere. Compact and unescaped, the bytes Java's Jackson writes."""
    root = json.loads(schema)
    _close(root)
    return json.dumps(root, separators=(",", ":"), ensure_ascii=False)


def _close(node) -> None:
    if isinstance(node, dict):
        for value in node.values():
            _close(value)
        if node.get("type") == "object":
            node.pop("additionalProperties", None)  # replaced, and moved to the end
            node["additionalProperties"] = False
    elif isinstance(node, list):
        for value in node:
            _close(value)


def path(model: str) -> str:
    """The path of a Converse request: the model percent-encoded, an ARN's ``:`` and ``/`` as ``%3A`` and ``%2F``."""
    return f"/model/{quote(model, safe='')}/converse"


def _has_text(text: str | None) -> bool:
    """Spring's ``StringUtils.hasText``: blank counts as none."""
    return bool(java_strip(text or ""))


def _input(arguments) -> dict:
    """A call's arguments as Converse's ``input``: this provider returns them as an object."""
    if isinstance(arguments, str):
        return json.loads(arguments) if java_strip(arguments) else {}
    return {} if arguments is None else arguments


def request(messages: list[dict], tools: list[dict] | None, schema: str | None) -> dict:
    """The Converse request of the loop's ``messages``, its ``tools`` offered and, for the format request, ``schema``
    closed. The system text is the ``system`` list; an assistant message with no text and no tool call is left out,
    since Converse refuses one without content; the results of one assistant's calls are one user message, a
    ``toolResult`` each, answering its calls in order; nothing else is merged."""
    system: list[dict] = []
    conversation: list[dict] = []
    pending: list[str] = []
    results: dict | None = None
    for m in messages:
        role, text = m.get("role"), m.get("content") or ""
        if role == "tool":
            block = {"toolResult": {"toolUseId": pending.pop(0) if pending else "", "content": [{"text": text}]}}
            if results is None:
                results = {"role": "user", "content": []}
                conversation.append(results)
            results["content"].append(block)
            continue
        results = None
        if role == "system":
            system.append({"text": text})
        elif role == "assistant":
            content = [{"text": text}] if _has_text(text) else []
            calls = m.get("tool_calls") or []
            for call in calls:
                function = call.get("function") or {}
                content.append({"toolUse": {"toolUseId": call.get("id") or "", "name": function.get("name") or "",
                                            "input": _input(function.get("arguments"))}})
            pending = [call.get("id") or "" for call in calls]
            if content:
                conversation.append({"role": "assistant", "content": content})
        else:
            conversation.append({"role": "user", "content": [{"text": text}] if _has_text(text) else []})
    body: dict = {"messages": conversation, "system": system, "inferenceConfig": {},
                  "requestMetadata": {"messageType": "USER"}}
    if tools:
        body["toolConfig"] = {"tools": [{"toolSpec": {"name": t["name"], "description": t["description"],
                                                      "inputSchema": {"json": json.loads(t["input_schema"])}}}
                                        for t in tools]}
    if schema:
        body["outputConfig"] = {"textFormat": {"type": "json_schema", "structure": {"jsonSchema": {
            "schema": closed_schema(schema), "name": "response_schema"}}}}
    return body


def answer(body: dict) -> tuple[str, list[dict], int | None, int | None]:
    """What the loop reads of Converse's answer: the text blocks joined, the tool calls whatever the stop reason, the
    input tokens (cached ones added) and the output tokens. Reasoning is not the answer: dropped."""
    content = body["output"]["message"].get("content") or []
    text = "".join(block["text"] for block in content if isinstance(block.get("text"), str))
    calls = [{"id": use["toolUseId"], "function": {"name": use["name"], "arguments": use.get("input") or {}}}
             for block in content if (use := block.get("toolUse")) is not None]
    usage = body.get("usage") or {}
    counted = [usage.get(k) for k in ("inputTokens", "cacheReadInputTokens", "cacheWriteInputTokens")]
    input_tokens = None if all(n is None for n in counted) else sum(n or 0 for n in counted)
    return text, calls, input_tokens, usage.get("outputTokens")


def _header(headers: Mapping[str, str], name: str) -> str | None:
    return next((value for key, value in headers.items() if key.lower() == name), None)


def _json(body: bytes) -> dict:
    try:
        parsed = json.loads(body)
    except ValueError:
        return {}
    return parsed if isinstance(parsed, dict) else {}


def error_type(headers: Mapping[str, str], body: bytes) -> str | None:
    """The AWS error code of a refusal, as the AWS SDK reads it: ``x-amzn-ErrorType`` up to its first ``:``,
    otherwise the body's ``__type`` after its last ``#``; None without one."""
    code = _header(headers, "x-amzn-errortype")
    if code is None:
        named = _json(body).get("__type")
        code = named.rpartition("#")[2] if isinstance(named, str) else None
    else:
        code = code.partition(":")[0]
    return code or None


def error_message(headers: Mapping[str, str], body: bytes) -> str | None:
    """The service's message, as the AWS SDK reads it: ``x-amzn-error-message``, otherwise the body's ``message``,
    ``Message`` or ``errorMessage``. Read to recognise a refused schema, never kept."""
    said = _header(headers, "x-amzn-error-message")
    if said is not None:
        return said
    parsed = _json(body)
    return next((parsed[k] for k in ("message", "Message", "errorMessage") if isinstance(parsed.get(k), str)), None)


def refusal(status: int, error_type: str | None, message: str | None, had_schema: bool) -> str:
    """The class of a refusal: ``credentials``, ``access``, ``schema`` (the output schema refused, on a request that
    carried one), ``transient`` or ``permanent``."""
    if error_type in CREDENTIALS:
        return "credentials"
    if error_type == ACCESS:
        return "access"
    if had_schema and error_type == "ValidationException" and message is not None and "outputConfig" in message:
        return "schema"
    if status in (408, 429) or status >= 500 or error_type in TRANSIENT:
        return "transient"
    return "permanent"
