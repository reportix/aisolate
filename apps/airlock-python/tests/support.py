"""Fakes around the airlock: a scripted model, a tool server, a token verifier, one airlock, Amazon Bedrock's Converse,
the egress proxy and the backend's conversation calls."""

import base64
import io
import json
import threading
import uuid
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
                  data_sources=("hr",), system_prompt="You answer HR questions.")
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


def person(sub: str, email: str, roles: list[str], azp: str = "acme-chat") -> str:
    """A person's token as the pod receives it, shaped as a JWT and unsigned: :class:`People` admits it as the pod's
    own check would, and :class:`ConversationBackend` reads its ``sub`` as the backend's check would."""

    def part(value: dict) -> str:
        return base64.urlsafe_b64encode(json.dumps(value).encode()).rstrip(b"=").decode()

    return ".".join([part({"alg": "none"}), part({"sub": sub, "email": email, "azp": azp,
                                                  "realm_access": {"roles": roles}}), "unsigned"])


def claims_of(token: str | None) -> dict | None:
    """The claims of a token :func:`person` made; None for any other."""
    try:
        payload = token.split(".")[1]
        return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
    except (AttributeError, IndexError, ValueError):
        return None


class People:
    """The pod's token check for the tokens :func:`person` made: valid, with the claims they carry."""

    async def verify(self, token):
        claims = claims_of(token)
        if claims is None:
            raise Unauthorized("bad token")
        return Principal.of(claims)


class ConversationBackend:
    """The backend's two conversation calls on 127.0.0.1, kept in memory (``ConversationBackendStub``): the open (C2)
    answers the last 20 questions of the conversation and a ticket, the append (C4) stores a question under its ticket.
    A conversation is the person's, by the ``sub`` of the person's token it is handed (read, not verified: the pod's own
    check admitted the token), and its space, airlock and id. It takes the one ingest token it was given and keeps
    every request it receives: path, header names lower-case with the first value of each, body. Stopped, nothing
    listens on its port. ``at_append``, when set, is called as each append arrives, its result kept in ``seen``;
    ``open_answer``, when set, is the open's answer, these bytes as they are."""

    def __init__(self, ingest_token: str):
        self.ingest_token = ingest_token
        self.requests: list[tuple[str, dict[str, str], str]] = []
        self.at_append = None
        self.seen: list = []
        self.open_answer: bytes | None = None
        self._conversations: dict[tuple[str, ...], list[dict]] = {}
        self._tickets: dict[str, tuple[str, ...]] = {}
        backend = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                backend._handle(self)

            def log_message(self, *args):
                pass

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        # A short poll: a stop waits for it.
        threading.Thread(target=self._server.serve_forever, args=(0.01,), daemon=True).start()
        self._stopped = False

    @property
    def url(self) -> str:
        """``AISOLATE_CONVERSATIONS_URL``: the conversation endpoints."""
        return f"http://127.0.0.1:{self._server.server_port}/v1/conversations"

    def stop(self) -> None:
        if not self._stopped:
            self._stopped = True
            self._server.shutdown()
            self._server.server_close()

    def _handle(self, request: BaseHTTPRequestHandler) -> None:
        headers = {name.lower(): request.headers[name] for name in request.headers.keys()}
        body = request.rfile.read(int(request.headers.get("Content-Length") or 0)).decode("utf-8")
        self.requests.append((request.path, headers, body))
        if headers.get("authorization") != f"Bearer {self.ingest_token}":
            return self._answer(request, 403, {"status": 403, "detail": "forbidden"})
        sent = json.loads(body)
        if request.path == "/v1/conversations/open" and self.open_answer is not None:
            return self._send(request, 200, self.open_answer)
        if request.path == "/v1/conversations/open":
            claims = claims_of(headers.get("aisolate-user-token"))
            if claims is None:
                return self._answer(request, 401, {"status": 401, "detail": "user token refused"})
            conversation = sent.get("conversation", "default")
            key = (claims["sub"], sent["space"], sent["airlock"], conversation)
            ticket = str(uuid.uuid4())
            self._tickets[ticket] = key
            kept = self._conversations.get(key, [])
            return self._answer(request, 200, {"conversation": conversation, "questions": kept[-20:], "ticket": ticket})
        if request.path == "/v1/conversations/exchanges":
            if self.at_append is not None:
                self.seen.append(self.at_append())
            key = self._tickets.get(sent.get("ticket"))
            if key is None:
                return self._answer(request, 403, {"status": 403, "detail": "ticket refused"})
            kept = self._conversations.setdefault(key, [])
            kept.append({"text": sent["question"], "at": sent["at"]})
            return self._answer(request, 201, {"position": len(kept)})
        return self._answer(request, 404, {"status": 404})

    @staticmethod
    def _answer(request: BaseHTTPRequestHandler, status: int, body: dict) -> None:
        ConversationBackend._send(request, status, json.dumps(body).encode("utf-8"))

    @staticmethod
    def _send(request: BaseHTTPRequestHandler, status: int, data: bytes) -> None:
        request.send_response(status)
        request.send_header("Content-Type", "application/json")
        # Never a connection kept open: one would outlive a stop.
        request.send_header("Connection", "close")
        request.send_header("Content-Length", str(len(data)))
        request.end_headers()
        request.wfile.write(data)


class Trickling:
    """A backend that answers at once and sends its body a byte a tenth of a second, each byte within any read's
    timeout, for five seconds: only a wait that bounds the whole attempt ends it sooner."""

    def __init__(self):
        over = self._over = threading.Event()

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                self.rfile.read(int(self.headers.get("Content-Length") or 0))
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", "50")
                self.end_headers()
                try:
                    for _ in range(50):
                        if over.wait(0.1):
                            return
                        self.wfile.write(b" ")
                        self.wfile.flush()
                except OSError:
                    pass  # the pod gave up and closed the connection

            def log_message(self, *args):
                pass

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self._server.serve_forever, args=(0.01,), daemon=True).start()

    @property
    def url(self) -> str:
        return f"http://127.0.0.1:{self._server.server_port}/v1/conversations"

    def stop(self) -> None:
        self._over.set()
        self._server.shutdown()
        self._server.server_close()


def harness(model, tools=None, verifier=None, handlers=(), sink=None, airlock=AIRLOCK, max_duration=480.0,
            conversations=None):
    out = io.StringIO()
    audit_log = audit.AuditLog(sink or audit.AuditSink(None, None, None, 0, True), out=out)
    agent = AgentLoop(model, tools or Tools(), list(handlers), audit_log, max_duration)
    app = create_app(airlock, agent, verifier or Verifier(), audit_log,
                     Settings("http://aisolate.localhost", "http://idp/realms/acme"), conversations=conversations)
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
