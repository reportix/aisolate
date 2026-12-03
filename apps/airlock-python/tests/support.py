"""Fakes around the airlock: a scripted model, a tool server, a token verifier, one airlock, Amazon Bedrock's Converse
and the egress proxy."""

import io
import json
import threading
from decimal import Decimal
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import httpx2
from aisolate_runtime.identity import Principal, Unauthorized

from aisolate_airlock import audit, jsonw
from aisolate_airlock.app import Settings, create_app
from aisolate_airlock.exchange import AgentLoop, Airlock
from aisolate_airlock.llm import ModelUnavailable, Reply
from aisolate_airlock.mcp_client import ToolCallFailedException, ToolSpec

AIRLOCK = Airlock(space="acme", id="hr", version="v1", revision="7b2280eab4b5", model="ollama",
                  roles=("employee",), callers=("acme-chat",), tools=("read_my_records",),
                  data_sources=("hr",), system_prompt="You answer HR questions.", testers=None)
PATH = "/v1/spaces/acme/airlocks/hr/versions/v1/chat"
GOOD = {"Authorization": "Bearer good"}
SCHEMA = json.dumps({"type": "object", "properties": {"entity": {"type": "string"}, "limit": {"type": "integer"}}})
SALARY = {"entity": "hr.compensation", "row_count": 1, "columns": ["self", "employee_id", "full_name", "gross_salary"],
          "rows": [{"self": True, "employee_id": 3, "full_name": "Elena Varga", "gross_salary": Decimal("78000.00")}],
          "rule_version": "v1.7b2280eab4b5", "rules": ["own-row"], "sql_hash": "3f9a1c0d2b7e",
          "labels": {"row_key": "employee_id", "subject": "full_name", "period": None, "units": {"gross_salary": "EUR"},
                     "unit_columns": {}, "decimals": {}, "masked": [], "function": None},
          "data_source": "hr"}
EMPTY = {**SALARY, "row_count": 0, "rows": []}
IN_FORMAT = json.dumps({"text": "Your gross salary is {f1}.", "figures": [
    {"id": "f1", "cell": {"evidence": "ev-1", "row": "r1", "column": "gross_salary"}, "about": {"subject": "self"}}],
    "quotes": [], "dont_know": False})


def tool_call(name="read_my_records", arguments=None):
    return {"function": {"name": name, "arguments": {"entity": "hr.compensation"} if arguments is None else arguments}}


class Model:
    provider = "ollama"
    model = "qwen3.6:27b-q4_K_M"

    def __init__(self, *replies):
        self.replies = list(replies)
        self.calls = []

    async def chat(self, messages, tools=None, schema=None, airlock="none", version="none"):
        self.calls.append({"messages": [dict(m) for m in messages], "tools": tools, "schema": schema})
        reply = self.replies.pop(0)
        if isinstance(reply, Exception):
            raise reply
        return reply if isinstance(reply, Reply) else Reply(reply, [], 100, 10)


class Tools:
    def __init__(self, *results):
        self.results = list(results)
        self.calls = []

    async def list_tools(self, bearer, pin):
        return [ToolSpec("read_my_records", "Read my records", SCHEMA), ToolSpec("other", "Not listed", "{}")]

    async def call_tool(self, name, arguments, bearer, pin):
        self.calls.append((name, arguments, bearer, pin))
        result = self.results.pop(0)
        if isinstance(result, Exception):
            raise result
        return result if isinstance(result, str) else jsonw.dumps(result)


class Verifier:
    claims = {"sub": "u-1", "email": "elena@acme.example", "azp": "acme-chat",
              "realm_access": {"roles": ["employee"]}}

    def __init__(self, **claims):
        self.claims = {**self.claims, **claims}

    async def verify(self, token):
        if token != "good":
            raise Unauthorized("bad token")
        return Principal.of(self.claims)


def harness(model, tools=None, verifier=None, handlers=(), sink=None, airlock=AIRLOCK, max_duration=480.0):
    out = io.StringIO()
    audit_log = audit.AuditLog(sink or audit.AuditSink(None, None, None, 0, True), out=out)
    agent = AgentLoop(model, tools or Tools(), list(handlers), audit_log, max_duration)
    app = create_app(airlock, agent, verifier or Verifier(), audit_log,
                     Settings("http://aisolate.localhost", "http://idp/realms/acme"))
    client = httpx2.AsyncClient(transport=httpx2.ASGITransport(app=app), base_url="http://airlock")
    return client, out


def lines(out) -> list[dict]:
    return [json.loads(line) for line in out.getvalue().splitlines()]


def frames(text: str) -> list[tuple[str, dict]]:
    events = []
    for block in text.split("\n\n"):
        if block.strip():
            kind, data = block.split("\n", 1)
            events.append((kind.removeprefix("event: "), json.loads(data.removeprefix("data: "))))
    return events


class Converse:
    """Amazon Bedrock's Converse over ``httpx2.MockTransport``, for the async and the sync client alike: it answers each
    request with the next scripted answer and records what it received; unscripted, 500 with no body."""

    def __init__(self, *answers: httpx2.Response):
        self.answers = list(answers)
        self.requests: list[httpx2.Request] = []
        self.transport = httpx2.MockTransport(self._answer)

    def _answer(self, request: httpx2.Request) -> httpx2.Response:
        self.requests.append(request)
        return self.answers.pop(0) if self.answers else httpx2.Response(500)

    def sent(self, i: int) -> dict:
        """The body of the ``i``th request."""
        return json.loads(self.requests[i].content)


def converse_text(text: str, input_tokens: int = 12, output_tokens: int = 3) -> httpx2.Response:
    """Converse's answer of the plain ``text``."""
    return httpx2.Response(200, json={
        "output": {"message": {"role": "assistant", "content": [{"text": text}]}}, "stopReason": "end_turn",
        "usage": {"inputTokens": input_tokens, "outputTokens": output_tokens,
                  "totalTokens": input_tokens + output_tokens},
        "metrics": {"latencyMs": 120}})


def converse_tool_use(id: str, name: str, input: dict, input_tokens: int = 20, output_tokens: int = 5
                      ) -> httpx2.Response:
    """Converse's answer asking for the tool ``name`` once."""
    return httpx2.Response(200, json={
        "output": {"message": {"role": "assistant", "content": [
            {"toolUse": {"toolUseId": id, "name": name, "input": input}}]}},
        "stopReason": "tool_use", "usage": {"inputTokens": input_tokens, "outputTokens": output_tokens,
                                            "totalTokens": input_tokens + output_tokens}})


def converse_refusal(status: int, code: str, body: str) -> httpx2.Response:
    """Bedrock's refusal: its error code in ``x-amzn-ErrorType``, as the service sends it."""
    return httpx2.Response(status, headers={
        "x-amzn-ErrorType": f"{code}:http://internal.amazon.com/coral/com.amazon.bedrock/"}, content=body.encode())


def egress() -> tuple[ThreadingHTTPServer, list[str]]:
    """Envoy's place: records each CONNECT and refuses it."""
    tunnels: list[str] = []

    class Handler(BaseHTTPRequestHandler):
        def do_CONNECT(self):
            tunnels.append(self.path)
            self.send_response(403)
            self.end_headers()

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server, tunnels


__all__ = ["ModelUnavailable", "ToolCallFailedException", "Reply"]
