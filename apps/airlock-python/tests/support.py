"""Fakes around the airlock: a scripted model, a tool server, a token verifier, one airlock, Amazon Bedrock's Converse,
the egress proxy, the backend's ingest port, its conversation calls and a person's history; the pod with its door open;
the memory lab, whose airlock keeps conversations; and the opener of a sealed audit line, with the changes after which a
line must not open."""

import base64
import contextlib
import copy
import dataclasses
import functools
import hashlib
import io
import json
import threading
import uuid
from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import NamedTuple
from urllib.parse import parse_qsl

import httpx2
from aisolate import Stage
from aisolate.build import Handler
from aisolate_runtime.identity import Principal, Unauthorized
from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from aisolate_airlock import audit, jsonw, seal
from aisolate_airlock.app import Settings, create_app
from aisolate_airlock.conversations import Conversations
from aisolate_airlock.exchange import AgentLoop, Airlock
from aisolate_airlock.llm import ModelUnavailable, Reply
from aisolate_airlock.door import DoorLimit
from aisolate_airlock.mcp_client import Relayed, ToolCallFailedException, ToolSpec

AIRLOCK = Airlock(space="acme", id="hr", version="v1", revision="7b2280eab4b5", model="ollama",
                  roles=("employee",), callers=("acme-chat",), tools=("read_my_records",),
                  data_sources=("hr",), system_prompt="You answer HR questions.", testers=None)
PATH = "/v1/spaces/acme/airlocks/hr/versions/v1/chat"
# The same version with its door open to one tool caller, agents
DOOR_AIRLOCK = dataclasses.replace(AIRLOCK, tool_callers=("agents",))
DOOR_PATH = "/v1/spaces/acme/airlocks/hr/versions/v1/mcp"
GOOD = {"Authorization": "Bearer good"}
SCHEMA = json.dumps({"type": "object", "properties": {"entity": {"type": "string"}, "limit": {"type": "integer"}}})
# The fingerprint of the restrictions SALARY says the tool server applied (Java: FakeToolClient.OBLIGATIONS_HASH).
OBLIGATIONS_HASH = "732253eaaa19f7abaacbb6dded8cfd9ac7f515f04c99acf74e31948672302ee5"
SALARY = {"entity": "hr.compensation", "row_count": 1, "columns": ["self", "employee_id", "full_name", "gross_salary"],
          "rows": [{"self": True, "employee_id": 3, "full_name": "Elena Varga", "gross_salary": Decimal("78000.00")}],
          "rule_version": "v1.7b2280eab4b5", "rules": ["own-row"], "sql_hash": "3f9a1c0d2b7e",
          "labels": {"row_key": "employee_id", "subject": "full_name", "period": None, "units": {"gross_salary": "EUR"},
                     "unit_columns": {}, "decimals": {}, "masked": [], "function": None},
          "obligations_hash": OBLIGATIONS_HASH, "data_source": "hr"}
EMPTY = {**SALARY, "row_count": 0, "rows": []}
IN_FORMAT = json.dumps({"text": "Your gross salary is {f1}.", "figures": [
    {"id": "f1", "cell": {"evidence": "ev-1", "row": "r1", "column": "gross_salary"}, "about": {"subject": "self"}}],
    "quotes": [], "dont_know": False})


def tool_call(name="read_my_records", arguments=None):
    return {"function": {"name": name, "arguments": {"entity": "hr.compensation"} if arguments is None else arguments}}


class Model:
    provider = "ollama"
    model = "qwen3.6:27b-q4_K_M"

    def __init__(self, *replies, on_call=None):
        self.replies = list(replies)
        self.calls = []
        # Run as each call is made: what happens while the model is asked
        self.on_call = on_call

    async def chat(self, messages, tools=None, schema=None, airlock="none", version="none"):
        self.calls.append({"messages": [dict(m) for m in messages], "tools": tools, "schema": schema})
        if self.on_call is not None:
            self.on_call()
        reply = self.replies.pop(0)
        if isinstance(reply, Exception):
            raise reply
        return reply if isinstance(reply, Reply) else Reply(reply, [], 100, 10)


LISTED = (ToolSpec("read_my_records", "Read my records", SCHEMA), ToolSpec("other", "Not listed", "{}"))


class Tools:
    """The version's MCP server as the pod's client meets it: it lists ``listed`` and answers each call and each relay
    from the door with the next result, a text, a value written as its JSON, a ``Relayed`` as it is, or an exception
    raised. ``on_relay``, when set, is awaited as each relay arrives, before it is answered."""

    def __init__(self, *results, listed=LISTED):
        self.results = list(results)
        self.listed = list(listed)
        self.calls = []
        self.relays = []
        self.listings = 0
        self.on_relay = None

    async def list_tools(self, bearer, pin):
        self.listings += 1
        return self.listed

    async def call_tool(self, name, arguments, bearer, pin):
        self.calls.append((name, arguments, bearer, pin))
        result = self.results.pop(0)
        if isinstance(result, Exception):
            raise result
        return result if isinstance(result, str) else jsonw.dumps(result)

    async def relay(self, name, arguments, bearer, pin):
        self.relays.append((name, arguments, bearer, pin))
        if self.on_relay is not None:
            await self.on_relay()
        result = self.results.pop(0)
        if isinstance(result, Exception):
            raise result
        if isinstance(result, Relayed):
            return result
        return Relayed(result if isinstance(result, str) else jsonw.dumps(result), False, None, None)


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
    """The backend's conversation calls on 127.0.0.1, kept in memory (``ConversationBackendStub``): the open (C2)
    answers the last 20 questions of the conversation, a ticket and the largest answer kept (H2), the append (C4)
    stores a question and its answer document (H3) under its ticket, refusing an answer the backend refuses, and the
    history (H5) lists, reads and deletes a person's conversations in an airlock. A conversation is the person's, by
    the ``sub`` of the person's token it is handed (read, not verified: the pod's own check admitted the token), and
    its space, airlock and id. It takes the one ingest token it was given and keeps every request it receives: raw
    path (its query too), header names lower-case with the first value of each, body; a history request also in
    ``history_requests``, with its method; and every exchange it stored in ``stored``. Stopped, nothing listens on its
    port. ``at_append``, when set, is called as each append arrives, its result kept in ``seen``; ``open_answer``,
    when set, is the open's answer, these bytes as they are."""

    MAX_ANSWER_BYTES = 262_144
    """The backend's own default, which its open answers."""

    def __init__(self, ingest_token: str):
        self.ingest_token = ingest_token
        self.requests: list[tuple[str, dict[str, str], str]] = []
        self.history_requests: list[tuple[str, str, dict[str, str]]] = []
        self.stored: list[dict] = []
        self.at_append = None
        self.seen: list = []
        self.open_answer: bytes | None = None
        self._conversations: dict[tuple[str, ...], list[dict]] = {}
        self._tickets: dict[str, tuple[str, ...]] = {}
        backend = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                backend._handle(self)

            do_GET = do_DELETE = do_POST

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
        if request.command in ("GET", "DELETE"):
            self.history_requests.append((request.command, request.path, headers))
            return self._history(request, headers.get("aisolate-user-token"))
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
            # The questions alone: an open recalls no answer.
            questions = [{"text": exchange["question"], "at": exchange["at"]} for exchange in kept[-20:]]
            return self._answer(request, 200, {"conversation": conversation, "questions": questions, "ticket": ticket,
                                               "max_answer_bytes": self.MAX_ANSWER_BYTES})
        if request.path == "/v1/conversations/exchanges":
            if self.at_append is not None:
                self.seen.append(self.at_append())
            key = self._tickets.get(sent.get("ticket"))
            if key is None:
                return self._answer(request, 403, {"status": 403, "detail": "ticket refused"})
            if sent.get("answer") is not None and not _json_object(sent["answer"]):
                return self._answer(request, 400, {"status": 400, "detail": "answer"})
            exchange = {"at": sent["at"], "trace_id": sent.get("trace_id"), "question": sent["question"],
                        "answer": sent.get("answer")}
            kept = self._conversations.setdefault(key, [])
            kept.append(exchange)
            self.stored.append(exchange)
            return self._answer(request, 201, {"position": len(kept)})
        return self._answer(request, 404, {"status": 404})

    def _history(self, request: BaseHTTPRequestHandler, user_token: str | None) -> None:
        """H5: ``GET`` and ``DELETE`` of ``/v1/conversations/{space}/{airlock}[/{id}]``, the version named in the
        query. The list holds the person's conversations of that airlock, the one whose last exchange is the latest
        first; a read, every exchange of one, each answer document embedded. One page, always."""
        path, _, query = request.path.partition("?")
        named = path.removeprefix("/v1/conversations/").split("/")
        if not path.startswith("/v1/conversations/") or len(named) not in (2, 3):
            return self._answer(request, 404, {"status": 404})
        version = dict(parse_qsl(query)).get("version")
        if not version:
            return self._answer(request, 400, {"status": 400, "detail": "version"})
        claims = claims_of(user_token)
        if claims is None:
            return self._answer(request, 401, {"status": 401, "detail": "user token refused"})
        airlock = (claims["sub"], named[0], named[1])
        one = (*airlock, named[2]) if len(named) == 3 else None
        if request.command == "GET" and one is None:
            return self._answer(request, 200, {"conversations": self._list(airlock), "next_cursor": None})
        if request.command == "GET":
            kept = self._conversations.get(one)
            if kept is None:
                return self._answer(request, 404, {"status": 404, "detail": "no such conversation"})
            exchanges = [{"position": position, "at": exchange["at"], "version": version,
                          "trace_id": exchange["trace_id"], "unreadable": False, "question": exchange["question"],
                          "answer": None if exchange["answer"] is None else json.loads(exchange["answer"])}
                         for position, exchange in enumerate(kept, start=1)]
            return self._answer(request, 200, {"id": named[2], "exchanges": exchanges, "next_cursor": None})
        if one is not None:
            if self._conversations.pop(one, None) is None:
                return self._answer(request, 404, {"status": 404, "detail": "no such conversation"})
            return self._send(request, 204, b"")
        for key in [key for key in self._conversations if key[:3] == airlock]:
            del self._conversations[key]
        return self._send(request, 204, b"")

    def _list(self, airlock: tuple[str, ...]) -> list[dict]:
        kept = [(key, exchanges) for key, exchanges in self._conversations.items() if key[:3] == airlock and exchanges]
        kept.sort(key=lambda conversation: conversation[1][-1]["at"], reverse=True)
        return [{"id": key[3], "title": exchanges[0]["question"], "created_at": exchanges[0]["at"],
                 "last_exchange_at": exchanges[-1]["at"], "exchanges": len(exchanges)} for key, exchanges in kept]

    @staticmethod
    def _answer(request: BaseHTTPRequestHandler, status: int, body: dict) -> None:
        ConversationBackend._send(request, status, json.dumps(body).encode("utf-8"))

    @staticmethod
    def _send(request: BaseHTTPRequestHandler, status: int, data: bytes) -> None:
        try:
            request.send_response(status)
            request.send_header("Content-Type", "application/json")
            # Never a connection kept open: one would outlive a stop.
            request.send_header("Connection", "close")
            if status != 204:
                request.send_header("Content-Length", str(len(data)))
            request.end_headers()
            request.wfile.write(data)
        except OSError:
            pass  # the pod gave up and closed the connection, as an append cancelled while held


def _json_object(answer) -> bool:
    """As the backend judges an answer: a string whose whole text is one JSON object, no key given twice in it."""

    def once(pairs: list[tuple]) -> dict:
        if len({name for name, _ in pairs}) != len(pairs):
            raise ValueError("a key given twice")
        return dict(pairs)

    try:
        return isinstance(answer, str) and isinstance(json.loads(answer, object_pairs_hook=once), dict)
    except ValueError:
        return False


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


def harness(model, tools=None, verifier=None, handlers=(), sink=None, airlock=AIRLOCK, max_duration=480.0, keys=None,
            fail_closed=True, conversations=None, audit_log=None):
    """The airlock over ASGI and its stdout. Without ``sink`` a pod without an ingest; with one, ``keys`` go with it.
    ``audit_log``, a trail made as the pod's start makes it, takes the place of all three; its ``out`` is the stdout
    returned."""
    if audit_log is None:
        audit_log = audit.AuditLog(sink or audit.AuditSink(None, None, None, 0, True), out=io.StringIO(), keys=keys,
                                   fail_closed=fail_closed)
    agent = AgentLoop(model, tools or Tools(), list(handlers), audit_log, max_duration)
    app = create_app(airlock, agent, verifier or Verifier(), audit_log,
                     Settings("http://aisolate.localhost", "http://idp/realms/acme"), conversations=conversations)
    client = httpx2.AsyncClient(transport=httpx2.ASGITransport(app=app), base_url="http://airlock")
    return client, audit_log.out


def door_app(tools, verifier=None, model=None, sink=None, airlock=DOOR_AIRLOCK, keys=None, fail_closed=True,
             limit=None, handlers=()):
    """The airlock's ASGI callable, its lifespan not yet entered, and its stdout. Without ``sink`` a pod without an
    ingest; with one, ``keys`` go with it. ``model`` is asked by nothing the door does: by default one with no reply,
    which a question would find empty."""
    out = io.StringIO()
    audit_log = audit.AuditLog(sink or audit.AuditSink(None, None, None, 0, True), out=out, keys=keys,
                               fail_closed=fail_closed)
    agent = AgentLoop(model or Model(), tools, list(handlers), audit_log)
    app = create_app(airlock, agent, verifier or Verifier(azp="agents"), audit_log,
                     Settings("http://aisolate.localhost", "http://idp/realms/acme"), limit=limit or DoorLimit(30, 1))
    return app, out


@contextlib.asynccontextmanager
async def door_pod(tools, **pod):
    """:func:`door_app` over ASGI with its lifespan entered, as uvicorn runs it, so its door's MCP server runs; and its
    stdout."""
    app, out = door_app(tools, **pod)
    async with app.router.lifespan_context(app), httpx2.AsyncClient(
            transport=httpx2.ASGITransport(app=app), base_url="http://airlock") as client:
        yield client, out


# The memory lab, whose airlock keeps a person's conversations at the backend (ConversationChatIntegrationTest's)

INGEST_TOKEN = "ingest-token-of-memory-lab"
KEEPER = dataclasses.replace(AIRLOCK, space="memory-lab", id="keeper", tools=(), data_sources=(),
                             system_prompt="You are the memory lab's assistant.", memories=("ConversationRecall",),
                             keeps_conversations=True)
ERIC = person("u-eric", "eric@acme.example", ["employee"])
LEO = person("u-leo", "leo@acme.example", ["employee"])
IVY = person("u-ivy", "ivy@acme.example", ["intern"])
OPENED = "/v1/conversations/open"
APPENDED = "/v1/conversations/exchanges"


class ConversationRecall:
    """Tells the model the conversation's id and every earlier question, as a context message."""

    def recall(self, exchange, aisolate):
        conversation = exchange.conversation
        exchange.add_context(f"Conversation {conversation.id}, asked before:"
                             + "".join(f" [{q.text}]" for q in conversation.questions))


RECALL = Handler("ConversationRecall", Stage.CONVERSATION_MEMORY, 0, None, ConversationRecall())


def lab(model, conversation_backend, ingest_token_file, airlock=KEEPER, recall=RECALL):
    """A pod of the memory lab's v1, which recalls the conversation before the model, on ``conversation_backend``."""
    return harness(model, airlock=airlock, verifier=People(), handlers=[recall],
                   conversations=Conversations(conversation_backend.url, ingest_token_file))


def prompt(model, n: int) -> str:
    """Everything the model was sent on its nth call."""
    return "\n".join(m["content"] for m in model.calls[n]["messages"])


def lines(out) -> list[dict]:
    return [json.loads(line) for line in out.getvalue().splitlines()]


def pod_log(caplog) -> str:
    """What the pod logged, as caplog formats it: every captured line but the test client's own, which logs each
    request it sends the pod (``http://airlock/…``), its path whole, where no pod writes a line."""
    return "\n".join(caplog.handler.format(record) for record in caplog.records
                     if not (record.name == "httpx2" and "http://airlock/" in record.getMessage()))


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


def record_submissions(monkeypatch) -> list:
    """Every callable handed to a thread pool from now on: the event loop's default executor (``asyncio.to_thread``,
    ``run_in_executor(None, …)``) and any other, the key client's own included."""
    submitted = []
    submit = ThreadPoolExecutor.submit

    def recording(self, fn, /, *args, **kwargs):
        submitted.append(fn)
        return submit(self, fn, *args, **kwargs)

    monkeypatch.setattr(ThreadPoolExecutor, "submit", recording)
    return submitted


class KeyRequest(NamedTuple):
    """One request to the key endpoint, as the stub received it; ``body`` as sent, so its key order is seen too."""

    authorization: str | None
    content_type: str | None
    body: str

    @property
    def subject(self):
        return json.loads(self.body).get("subject")


@functools.cache
def _backend_pair() -> rsa.RSAPrivateKey:
    """Made once per run: an RSA-3072 pair takes a while."""
    return rsa.generate_private_key(public_exponent=65537, key_size=3072)


@functools.cache
def _persons_pair(subject: str) -> rsa.RSAPrivateKey:
    """A person's own pair, made once per run."""
    return rsa.generate_private_key(public_exponent=65537, key_size=3072)


def key_answer(key_id: str, spki: bytes, algorithm: str) -> str:
    """The body of a 200 from the key endpoint."""
    return json.dumps({"key_id": key_id, "public_key": base64.b64encode(spki).decode("ascii"), "algorithm": algorithm})


class AuditBackend:
    """The backend's ingest port as an airlock pod sees it, by the contract alone (``AuditBackendStub``): ``POST
    /v1/audit/keys`` answers a person's key, ``POST /v1/audit/events`` takes a line. It holds a key pair of its own,
    so a test opens what the pod sealed with :meth:`private_key`."""

    KEY_ID = "pk_5d2c8a91e04f7b36"

    def __init__(self):
        self.key_requests: list[KeyRequest] = []
        self.received: list[str] = []
        self.keys_answered = 0
        self._hold: threading.Event | None = None
        self.reset()
        self._listen(0)

    @staticmethod
    def public_key() -> bytes:
        """The stub's public key, as DER SubjectPublicKeyInfo."""
        return _backend_pair().public_key().public_bytes(serialization.Encoding.DER,
                                                          serialization.PublicFormat.SubjectPublicKeyInfo)

    @staticmethod
    def private_key() -> bytes:
        """The stub's private key, as DER PKCS#8, which opens what the pod sealed."""
        return _backend_pair().private_bytes(serialization.Encoding.DER, serialization.PrivateFormat.PKCS8,
                                             serialization.NoEncryption())

    @classmethod
    def key(cls) -> seal.SealingKey:
        """The stub's key as the pod takes it, which the backend would answer for the asker."""
        return seal.sealing_key(cls.KEY_ID, cls.public_key())

    @staticmethod
    def key_id_of(subject: str) -> str:
        """The id of a person's own key, when :meth:`answer_keys_per_person` hands them out."""
        return "pk_" + hashlib.sha256(subject.encode("utf-8")).hexdigest()[:16]

    @staticmethod
    def private_key_of(subject: str) -> bytes:
        """A person's own private key, as DER PKCS#8, which opens only what the pod sealed for them."""
        return _persons_pair(subject).private_bytes(serialization.Encoding.DER, serialization.PrivateFormat.PKCS8,
                                                     serialization.NoEncryption())

    @property
    def keys_url(self) -> str:
        return f"http://127.0.0.1:{self.port}/v1/audit/keys"

    @property
    def ingest_url(self) -> str:
        return f"http://127.0.0.1:{self.port}/v1/audit/events"

    def answer_keys(self, status: int, body: str) -> "AuditBackend":
        """From now on the key endpoint answers this."""
        self.keys_status, self.keys_body = status, body
        return self

    def answer_keys_per_person(self) -> "AuditBackend":
        """From now on the key endpoint answers each person a key of their own (``answerKeysPerPerson``), so a line
        sealed for one person does not open with another's private key."""
        self.per_person = True
        return self

    def fail_keys_from(self, request: int) -> "AuditBackend":
        """From the n-th request to the key endpoint on, counted from 1, it answers 503."""
        self.keys_fail_from = request
        return self

    def answer_ingest(self, status: int) -> "AuditBackend":
        """From now on the ingest answers this; 201 takes the line."""
        self.ingest_status = status
        return self

    def hold_keys(self) -> None:
        """The key endpoint answers nothing until :meth:`release_keys`, or for 5 seconds at most: a backend making a
        key, which takes it about a second."""
        self._hold = threading.Event()

    def release_keys(self) -> None:
        if self._hold is not None:
            self._hold.set()

    def reset(self) -> None:
        """Answers the key and takes every line again, and forgets what it saw."""
        self.key_requests.clear()
        self.received.clear()
        self.keys_answered = 0
        self.keys_status = 200
        self.keys_body = key_answer(self.KEY_ID, self.public_key(), seal.ALGORITHM)
        self.keys_fail_from = None
        self.ingest_status = 201
        self.per_person = False

    def pause(self) -> None:
        """Nothing listens on its port until :meth:`resume`: a closed port."""
        self._server.shutdown()
        self._server.server_close()
        self._paused = True

    def resume(self) -> None:
        """Listens again on the same port, if :meth:`pause` stopped it."""
        if self._paused:
            self._listen(self.port)

    def close(self) -> None:
        self.release_keys()
        if not self._paused:
            self._server.shutdown()
            self._server.server_close()

    def _listen(self, port: int) -> None:
        backend = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                body = self.rfile.read(int(self.headers["Content-Length"]))
                if self.path == "/v1/audit/keys":
                    status, answer = backend._keys(self.headers, body)
                elif self.path == "/v1/audit/events":
                    status, answer = backend._events(body)
                else:
                    status, answer = 404, ""
                data = answer.encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def log_message(self, *args):
                pass

        self._server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
        self.port = self._server.server_port
        self._paused = False
        # Polled often, so stopping it at each test's end takes no half second
        threading.Thread(target=self._server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True).start()

    def _keys(self, headers, body: bytes) -> tuple[int, str]:
        self.key_requests.append(KeyRequest(headers["Authorization"], headers["Content-Type"], body.decode("utf-8")))
        if self._hold is not None:
            self._hold.wait(5)
        failing = self.keys_fail_from is not None and len(self.key_requests) >= self.keys_fail_from
        self.keys_answered += 1
        if failing:
            return 503, ""
        if self.per_person:
            subject = json.loads(body)["subject"]
            spki = _persons_pair(subject).public_key().public_bytes(serialization.Encoding.DER,
                                                                    serialization.PublicFormat.SubjectPublicKeyInfo)
            return 200, key_answer(self.key_id_of(subject), spki, seal.ALGORITHM)
        return self.keys_status, self.keys_body

    def _events(self, body: bytes) -> tuple[int, str]:
        status = self.ingest_status
        if status == 201:
            self.received.append(body.decode("utf-8"))
        return status, ""


class DoesNotOpen(Exception):
    """The cipher's own refusal, of the wrapped key or of a part (Java's ``BadPaddingException``): never a key or a
    line that could not be read."""


def line_key(line: dict, private_key_pkcs8: bytes) -> bytes:
    """``SealOpener.lineKey``: the line's key, unwrapped. ``DoesNotOpen`` when the private key is not the one the
    line key was wrapped for, or the wrapped key was changed."""
    private_key = serialization.load_der_private_key(private_key_pkcs8, password=None)
    wrapped_key = base64.b64decode(line["sealed"]["wrapped_key"], validate=True)
    try:
        return private_key.decrypt(
            wrapped_key, padding.OAEP(mgf=padding.MGF1(hashes.SHA256()), algorithm=hashes.SHA256(), label=None))
    except ValueError:
        raise DoesNotOpen("the wrapped key") from None


def open_sealed(line: dict, private_key_pkcs8: bytes) -> dict[str, str]:
    """``SealOpener.open``: opens a sealed audit line with the person's private key, which no pod ever holds. Each
    part's plain JSON text by its name: ``question``, ``answer``, ``grounding``, ``request``, ``tools[0].args``, … A
    part the line does not have has no entry. ``DoesNotOpen`` when the wrapped key or any part does not open.

    Written from the scheme and sharing nothing with the code that seals, so a line it opens was sealed as the scheme
    says."""
    aes = AESGCM(line_key(line, private_key_pkcs8))
    sealed = line["sealed"]
    # A missing trace id is the empty string
    aad_of_line = "|".join(["aisolate-audit-seal/v1", line["space"], line["airlock"], line["version"], line["ts"],
                            line["trace_id"] or "", sealed["key_id"]])

    def opened(part: dict, name: str) -> str:
        nonce, text = (base64.b64decode(part[field], validate=True) for field in ("n", "c"))
        try:
            return aes.decrypt(nonce, text, f"{aad_of_line}|{name}".encode("utf-8")).decode("utf-8")
        except InvalidTag:
            raise DoesNotOpen(name) from None

    parts = sealed["parts"]
    text = {name: opened(parts[name], name) for name in ("question", "answer", "grounding", "request") if name in parts}
    for call, part in enumerate(parts["tools"]):
        if part is not None:
            text[f"tools[{call}].args"] = opened(part, f"tools[{call}].args")
    return text


# The rows of the tamper table of conformance/README.md, audit/sealing.json, by id.
TAMPERS = ["ciphertext-flipped", "tag-flipped", "nonce-flipped", "part-moved-within-the-line",
           "sealed-moved-to-another-line", "space-changed", "airlock-changed", "version-changed", "ts-changed",
           "trace-id-changed", "key-id-changed", "wrapped-key-flipped", "another-persons-key"]
_CHANGED = {"space-changed": "space", "airlock-changed": "airlock", "version-changed": "version", "ts-changed": "ts",
            "trace-id-changed": "trace_id"}


def tampered(tamper: str, sealed_line: dict, elsewhere: dict, another_key_id: str) -> dict:
    """A copy of a sealed line after one row of the tamper table. ``elsewhere`` is another sealed line, onto whose
    readable fields the seal is moved; ``another_key_id`` names another person's key. ``another-persons-key`` changes
    nothing here: there it is the private key that is another's."""
    line = copy.deepcopy(sealed_line)
    sealed = line["sealed"]
    parts = sealed["parts"]
    question = parts["question"]
    if tamper == "ciphertext-flipped":
        question["c"] = _flipped(question["c"], 0)
    elif tamper == "tag-flipped":
        question["c"] = _flipped(question["c"], -1)
    elif tamper == "nonce-flipped":
        question["n"] = _flipped(question["n"], 0)
    elif tamper == "part-moved-within-the-line":
        parts["question"] = parts["answer"]
    elif tamper == "sealed-moved-to-another-line":
        return {**copy.deepcopy(elsewhere), "sealed": sealed}
    elif tamper in _CHANGED:
        # The field's first character replaced by the next one: acme is bcme
        field = _CHANGED[tamper]
        line[field] = chr(ord(line[field][0]) + 1) + line[field][1:]
    elif tamper == "key-id-changed":
        sealed["key_id"] = another_key_id
    elif tamper == "wrapped-key-flipped":
        sealed["wrapped_key"] = _flipped(sealed["wrapped_key"], 0)
    elif tamper != "another-persons-key":
        raise ValueError(tamper)
    return line


def _flipped(text: str, at: int) -> str:
    """The base64 value with the lowest bit of its first (0) or last (-1) byte inverted."""
    data = bytearray(base64.b64decode(text, validate=True))
    data[at] ^= 1
    return base64.b64encode(data).decode("ascii")


__all__ = ["ModelUnavailable", "ToolCallFailedException", "Reply"]
