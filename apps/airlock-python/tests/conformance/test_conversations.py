"""``conformance/cases/conversations/request.json``: the chat request's ``conversation``, as the served airlock reads it
and as its audit line names it. ``conformance/cases/conversations/pod.json``: where a pod keeps a person's conversation
(C6), the calls it makes to the backend (C2, C4) against a stub scripted by the case, what a handler is handed, what is
counted and what is logged (C7). ``conformance/cases/conversations/history.json``: a person's history requests (H4) as
the served pod answers them, against a stub of the backend's history (H5) scripted by the case, and what it relays of
the answer (H6). Shared with the Java airlock."""

import logging
import re
import threading
import time
from dataclasses import replace
from datetime import datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest
from aisolate import Stage
from aisolate.build import Handler
from support import AIRLOCK, GOOD, PATH, Model, People, harness, lines, person, pod_log

from aisolate_airlock import conversations, jsonw
from aisolate_airlock.exchange import Airlock
from conftest import read_case

pytestmark = pytest.mark.anyio
REQUESTS = read_case("conversations", "request.json")
POD = read_case("conversations", "pod.json")
OPEN = "/v1/conversations/open"
EXCHANGES = "/v1/conversations/exchanges"
WAITS = POD["waits"]
PAUSES = tuple(pause / 1000 for pause in WAITS["pauses_ms"])
_CLASS = re.compile(r"[A-Za-z_][A-Za-z0-9_.]*")


@pytest.mark.parametrize("case", REQUESTS["cases"], ids=[c["id"] for c in REQUESTS["cases"]])
async def test_given_a_request_body_when_chat_then_refused_before_any_line_or_the_line_names_its_conversation(case):
    # Arrange: one answer for each way of asking; no tools, so the model answers alone
    model = Model("Hello.", "Hello.")
    client, out = harness(model, airlock=replace(AIRLOCK, tools=()))

    # Act: the stream and the JSON answer, as the Java runner posts each body
    responses = [await client.post(PATH, content=case["body"].encode("utf-8"),
                                   headers={**GOOD, "Content-Type": "application/json", "Accept": accept})
                 for accept in ("text/event-stream", "application/json")]

    # Assert
    expect = case["expect"]
    if "status" in expect:
        assert [r.status_code for r in responses] == [expect["status"]] * 2
        if "detail" in expect:
            assert [r.json()["detail"] for r in responses] == [expect["detail"]] * 2
        assert (out.getvalue(), model.calls) == ("", [])
    else:
        assert [r.status_code for r in responses] == [200, 200]
        written = lines(out)
        assert len(written) == 2
        for line in written:
            assert line["outcome"] == "answered"
            # the key itself: a line without it fails, as one with another value does
            assert "conversation" in line
            assert line["conversation"] == expect["conversation"]


class ScriptedBackend:
    """The backend's two calls as a case scripts them. The open is answered ``{status, body}`` (a string body as its
    text, any other as its JSON), with the case's ``headers`` if any, or never (``"hangs"``); the append's attempts by
    the list's statuses in order, or never. What a case does not script is answered 500. Each answer closes its
    connection, so a stopped stub is never reached through one kept open. Every request is kept, in order: method,
    path, every header with every value it was sent (names lower-case), body."""

    def __init__(self, open_=None, append=None):
        self.open = open_
        self.append = append
        self.received: list[dict] = []
        self._appends = 0
        self._lock = threading.Lock()
        self._over = threading.Event()
        backend = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                backend._answer(self)

            def log_message(self, *args):
                pass

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        # A short poll: a stop waits for it, once a case or more.
        threading.Thread(target=self._server.serve_forever, args=(0.01,), daemon=True).start()
        self._stopped = False

    @property
    def url(self) -> str:
        return f"http://127.0.0.1:{self._server.server_port}/v1/conversations"

    def stop(self) -> None:
        """Nothing listens on its port any more."""
        if not self._stopped:
            self._stopped = True
            self._server.shutdown()
            self._server.server_close()

    def close(self) -> None:
        self._over.set()
        self.stop()

    def _answer(self, request: BaseHTTPRequestHandler) -> None:
        headers: dict[str, list[str]] = {}
        for name, value in request.headers.items():
            headers.setdefault(name.lower(), []).append(value)
        body = request.rfile.read(int(request.headers.get("Content-Length") or 0)).decode("utf-8")
        with self._lock:
            self.received.append({"method": request.command, "path": request.path, "headers": headers, "body": body})
            answer = None
            if request.path == OPEN:
                answer = self.open
            elif request.path == EXCHANGES:
                if isinstance(self.append, list) and self._appends < len(self.append):
                    answer = self.append[self._appends]
                self._appends += 1
        if answer == "hangs":
            # Kept, never answered: the pod gave up on it long before the case is over.
            self._over.wait(30)
            return
        status, sent, extra = 500, "", {}
        if isinstance(answer, int):
            status = answer
            sent = '{"position":1}' if 200 <= status < 300 else '{"status":%d}' % status
        elif isinstance(answer, dict):
            status = answer["status"]
            sent = answer["body"] if isinstance(answer["body"], str) else jsonw.dumps(answer["body"])
            extra = answer.get("headers") or {}
        data = sent.encode("utf-8")
        request.send_response(status)
        request.send_header("Content-Type", "application/json")
        for name, value in extra.items():
            request.send_header(name, value)
        request.send_header("Connection", "close")
        request.send_header("Content-Length", str(len(data)))
        request.end_headers()
        request.wfile.write(data)


class RecordingProxy:
    """A proxy the process is configured with, as one set for the model's egress would be: the pod must not use it,
    so it records what reaches it and forwards nothing."""

    def __init__(self):
        self.seen: list[str] = []
        proxy = self

        class Handler(BaseHTTPRequestHandler):
            def _refuse(self):
                proxy.seen.append(f"{self.command} {self.path}")
                self.send_response(502)
                self.send_header("Content-Length", "0")
                self.end_headers()

            do_GET = do_POST = do_PUT = do_CONNECT = _refuse

            def log_message(self, *args):
                pass

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self._server.serve_forever, args=(0.01,), daemon=True).start()

    @property
    def url(self) -> str:
        return f"http://127.0.0.1:{self._server.server_port}"

    def close(self) -> None:
        self._server.shutdown()
        self._server.server_close()


@pytest.fixture
def proxy(monkeypatch):
    """Every case runs with the environment's proxy variables pointing at a recording proxy, NO_PROXY unset."""
    recording = RecordingProxy()
    for name in ("HTTP_PROXY", "ALL_PROXY", "http_proxy", "all_proxy"):
        monkeypatch.setenv(name, recording.url)
    for name in ("NO_PROXY", "no_proxy"):
        monkeypatch.delenv(name, raising=False)
    yield recording
    recording.close()


@pytest.fixture
def token_file(tmp_path):
    """The version's ingest token as the file holds it, whitespace around it and all."""
    written = tmp_path / "ingest-token"
    written.write_bytes(POD["ingest_token_file"].encode("utf-8"))
    return str(written)


@pytest.mark.parametrize("case", POD["cases"], ids=[c["id"] for c in POD["cases"]])
async def test_given_what_the_backend_answers_when_a_conversation_is_opened_and_recorded_then_the_calls_view_counts_and_log(
        case, token_file, proxy, caplog, capsys):
    # Arrange
    caplog.set_level(logging.DEBUG)
    expect = case["expect"]
    backend = ScriptedBackend(case.get("open"), case.get("append"))
    try:
        if case.get("open") == "unreachable":
            backend.stop()
        pod = conversations.Conversations(backend.url if case["backend"] else None, token_file,
                                          connect=WAITS["connect_ms"] / 1000, open_wait=WAITS["open_ms"] / 1000,
                                          append_wait=WAITS["append_ms"] / 1000, pauses=PAUSES)
        before = _series()

        # Act
        opening = time.monotonic()
        conversation = await pod.open_for(_airlock(case["keep"]), POD["subject"], POD["user_token"], case["requested"])
        opened = time.monotonic() - opening
        view = conversation.view
        if case.get("append") == "unreachable":
            backend.stop()
        recording = time.monotonic()
        if case["record"] is not None:
            await _record(conversation, case["record"])
        recorded = time.monotonic() - recording
        view_after = conversation.view

        # Assert: what reached the backend, in order: the open, then each attempt of the append
        requests = ([expect["open_request"]] if expect["open_request"] is not None else []) + expect["append_requests"]
        assert len(backend.received) == len(requests)
        for received, expected in zip(backend.received, requests, strict=True):
            _assert_request(received, expected)
        _assert_view(view, expect["view"])
        # The view is what the open answered: the exchange's own record is not in it.
        _assert_view(view_after, expect["view"])
        assert _risen(before) == _expected(expect["metrics"])
        _assert_log(caplog, expect["log"])
        if "within_ms" in expect:
            assert opened * 1000 < expect["within_ms"]
        if "append_attempts" in expect:
            # Nothing listens, so the attempts show in the pauses between them alone.
            assert recorded >= sum(PAUSES[:expect["append_attempts"] - 1])
        _assert_holds_none(caplog, capsys, _secrets_of(case))
        assert proxy.seen == [], "a proxy was used"
    finally:
        backend.close()


async def test_given_a_pod_without_the_url_when_the_steps_run_then_its_own_memory_keeps_each_conversation_apart(
        token_file, proxy, caplog, capsys):
    # Arrange
    caplog.set_level(logging.DEBUG)
    script = POD["in_process"]
    backend = ScriptedBackend()
    try:
        pod = conversations.Conversations(None, token_file)
        before = _series()
        last, named = None, {}

        # Act / Assert: each open sees what the steps before it recorded in its conversation alone, and a view stays
        # what it was when its conversation was opened
        for step in script["steps"]:
            if "open" in step:
                last = await pod.open_for(_airlock(True), step["open"]["subject"], POD["user_token"],
                                          step["open"]["requested"])
                if "as" in step:
                    named[step["as"]] = last
                _assert_view(last.view, step["expect_view"])
            elif "view" in step:
                _assert_view(named[step["view"]].view, step["expect_view"])
            else:
                await _record(last, step["record"])
        assert len(backend.received) == script["expect_requests"]
        assert _risen(before) == _expected(script["expect_metrics"])
        assert [r for r in caplog.records if r.name == conversations.log.name] == []
        _assert_holds_none(caplog, capsys, [POD["user_token"]])
        assert proxy.seen == [], "a proxy was used"
    finally:
        backend.close()


@pytest.mark.parametrize("missing", [None, "", "  "], ids=["none", "empty", "blank"])
def test_given_a_url_without_the_ingest_token_file_when_the_pod_starts_then_it_refuses_naming_both(missing):
    # Act / Assert: the ingest token is what the backend's two calls are authorised by
    with pytest.raises(ValueError) as refused:
        conversations.Conversations("http://backend.aisolate.svc:8085/v1/conversations", missing)
    assert "AISOLATE_CONVERSATIONS_URL" in str(refused.value)
    assert "AISOLATE_AUDIT_TOKEN_FILE" in str(refused.value)


def _airlock(keep: bool) -> Airlock:
    served = POD["airlock"]
    return Airlock(space=served["space"], id=served["id"], version=served["version"], revision="conformance",
                   model="ollama", roles=(), callers=(), tools=(), data_sources=(),
                   system_prompt="You answer questions about contracts.", keeps_conversations=keep, testers=None)


async def _record(conversation, record: dict) -> None:
    await conversation.record(datetime.fromisoformat(record["at"]), record["trace_id"], record["question"],
                              record["answer"])


def _assert_request(received: dict, expected: dict) -> None:
    assert received["method"] == "POST"
    assert received["path"] == expected["path"]
    assert jsonw.loads(received["body"]) == expected["body"]
    headers = received["headers"]
    if received["path"] == OPEN:
        # Each listed header once, with that value: a second bearer or person's token is no C2.
        assert {"authorization", "aisolate-user-token"} <= set(headers)
        for name, value in expected["headers"].items():
            assert headers.get(name) == [value], name
        assert len(headers["authorization"]) == 1
        assert len(headers["aisolate-user-token"]) == 1
    else:
        # The person's token goes to the open alone.
        assert headers.get("authorization") == ["Bearer " + POD["ingest_token"]]
        assert headers.get("content-type") == ["application/json"]
        assert "aisolate-user-token" not in headers
        # Compared as JSON, an escape and the character it stands for are one: the text tells them apart. The
        # backend's bound on the body holds only if each is written as itself.
        lower_case = received["body"].lower()
        for character in _beyond_ascii(expected["body"]):
            assert character in received["body"], character
            for escape in _escapes(character):
                assert escape not in lower_case, character


def _beyond_ascii(value) -> set[str]:
    """Every character beyond ASCII in the strings of a JSON value."""
    if isinstance(value, str):
        return {character for character in value if ord(character) > 0x7F}
    if isinstance(value, dict):
        value = list(value.values())
    if isinstance(value, list):
        return set().union(*(_beyond_ascii(item) for item in value))
    return set()


def _escapes(character: str) -> list[str]:
    """The JSON escapes a character could be written as, in lower case: one for each of its UTF-16 units, so both
    halves of a pair for a character beyond U+FFFF."""
    units = character.encode("utf-16-be")
    return ["\\u" + units[i:i + 2].hex() for i in range(0, len(units), 2)]


def _assert_view(view, expected: dict) -> None:
    assert view.id == expected["id"]
    assert [(q.text, q.at) for q in view.questions] == [
        (q["text"], datetime.fromisoformat(q["at"])) for q in expected["questions"]]
    # What a handler is handed is timezone-aware UTC, as the SDK says.
    assert all(q.at.utcoffset() == timedelta(0) for q in view.questions)


def _series() -> dict[tuple[str, frozenset], float]:
    """Every series of the two counters and its count."""
    taken = {}
    for counter in (conversations.OPENS, conversations.APPENDS):
        for metric in counter.collect():
            for sample in metric.samples:
                if sample.name == metric.name + "_total":
                    taken[(metric.name, frozenset(sample.labels.items()))] = sample.value
    return taken


def _risen(before: dict) -> dict:
    after = _series()
    return {series: count - before.get(series, 0) for series, count in after.items()
            if count != before.get(series, 0)}


def _expected(metrics: list[dict]) -> dict:
    """Each series the case lists, risen by one, under the name Prometheus gives Micrometer's."""
    return {(m["name"].replace(".", "_"), frozenset(m["labels"].items())): 1 for m in metrics}


def _assert_log(caplog, expected: list[dict]) -> None:
    """C7's lines in order; ``<class>`` stands for an exception's class, each runtime's own. WARN is Java's name of
    Python's WARNING."""
    logged = [r for r in caplog.records if r.name == conversations.log.name]
    assert len(logged) == len(expected), [r.getMessage() for r in logged]
    for record, line in zip(logged, expected, strict=True):
        assert record.levelname.replace("WARNING", "WARN") == line["level"]
        message = line["message"]
        if message.endswith("<class>"):
            prefix = message.removesuffix("<class>")
            assert record.getMessage().startswith(prefix), record.getMessage()
            assert _CLASS.fullmatch(record.getMessage().removeprefix(prefix)), record.getMessage()
        else:
            assert record.getMessage() == message


def _secrets_of(case: dict) -> list[str]:
    """What no line may carry: both tokens, the ticket, the id, every question and the answer."""
    secrets = [POD["user_token"], POD["ingest_token"]]
    if isinstance(case["requested"], str):
        secrets.append(case["requested"])
    if isinstance(case["record"], dict):
        secrets.append(case["record"]["question"])
        if isinstance(case["record"]["answer"], str):
            secrets.append(case["record"]["answer"])
    body = case["open"].get("body") if isinstance(case.get("open"), dict) else None
    if isinstance(body, dict):
        ticket = body.get("ticket")
        if isinstance(ticket, str) and ticket.strip(" \t\r\n"):
            secrets.append(ticket)
        for question in body.get("questions") if isinstance(body.get("questions"), list) else []:
            if isinstance(question, dict) and isinstance(question.get("text"), str):
                secrets.append(question["text"])
    return secrets


def _assert_holds_none(caplog, capsys, secrets: list[str]) -> None:
    captured = capsys.readouterr()
    output = pod_log(caplog) + captured.out + captured.err
    for secret in secrets:
        assert secret not in output, f"the output holds {secret!r}"


HISTORY = read_case("conversations", "history.json")
PERSONS_TOKEN = "<the person's token>"
"""Stands for the person's token in an expected header: the very value the runner sent."""
_NAMED = re.compile(r"/conversations/(.+)")


class ScriptedHistory:
    """The backend's history as a case scripts it: ``{status, body}`` (a string body as its text, any other as its
    JSON, none when absent), or never (``"hangs"``). What a case does not script is answered 500. Each answer closes
    its connection. Every request is kept, in order: method, raw path, raw query (None for none), every header with
    every value it was sent (names lower-case), body."""

    def __init__(self, answer):
        self.answer = answer
        self.received: list[dict] = []
        self._over = threading.Event()
        self._stopped = False
        history = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                history._answer(self)

            do_DELETE = do_POST = do_PUT = do_GET

            def log_message(self, *args):
                pass

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=self._server.serve_forever, args=(0.01,), daemon=True).start()

    @property
    def url(self) -> str:
        return f"http://127.0.0.1:{self._server.server_port}/v1/conversations"

    def stop(self) -> None:
        if not self._stopped:
            self._stopped = True
            self._server.shutdown()
            self._server.server_close()

    def close(self) -> None:
        self._over.set()
        self.stop()

    def _answer(self, request: BaseHTTPRequestHandler) -> None:
        headers: dict[str, list[str]] = {}
        for name, value in request.headers.items():
            headers.setdefault(name.lower(), []).append(value)
        path, asked, query = request.path.partition("?")
        body = request.rfile.read(int(request.headers.get("Content-Length") or 0)).decode("utf-8")
        self.received.append({"method": request.command, "path": path, "query": query if asked else None,
                              "headers": headers, "body": body})
        if self.answer == "hangs":
            # Kept, never answered: the pod gave up on it long before the case is over.
            self._over.wait(30)
            return
        status, sent = 500, ""
        if isinstance(self.answer, dict):
            status = self.answer["status"]
            scripted = self.answer.get("body")
            sent = "" if scripted is None else scripted if isinstance(scripted, str) else jsonw.dumps(scripted)
        data = sent.encode("utf-8")
        request.send_response(status)
        request.send_header("Content-Type", "application/json")
        request.send_header("Connection", "close")
        if status != 204:
            request.send_header("Content-Length", str(len(data)))
        request.end_headers()
        request.wfile.write(data)


class CountingMemory:
    """The airlock's one conversation memory, counting each recall: none runs for a history request."""

    def __init__(self):
        self.ran = 0

    def recall(self, exchange, aisolate):
        self.ran += 1


@pytest.mark.parametrize("case", HISTORY["cases"], ids=[c["id"] for c in HISTORY["cases"]])
async def test_given_a_history_request_when_the_pod_serves_it_then_its_answer_the_backends_request_and_the_log(
        case, tmp_path, proxy, caplog, capsys):
    # Arrange
    caplog.set_level(logging.DEBUG)
    expect, request = case["expect"], case["request"]
    bearer = _bearer(case["person"])
    token_file = tmp_path / "ingest-token"
    token_file.write_text(HISTORY["ingest_token"], encoding="utf-8")
    backend = ScriptedHistory(case.get("backend_answer"))
    try:
        waits = HISTORY["waits"]
        pod = conversations.Conversations(backend.url if case["backend"] else None, str(token_file),
                                          connect=waits["connect_ms"] / 1000, history_wait=waits["history_ms"] / 1000)
        if case.get("backend_answer") == "unreachable":
            backend.stop()
        model, memory = Model(), CountingMemory()
        client, out = harness(model, verifier=People(), airlock=_served(case), conversations=pod,
                              handlers=[Handler("CountingMemory", Stage.CONVERSATION_MEMORY, 0, None, memory)])

        # Act
        asking = time.monotonic()
        response = await client.request(request["method"], _history_path(request),
                                        headers={} if bearer is None else {"Authorization": f"Bearer {bearer}"})
        answered = time.monotonic() - asking

        # Assert: the pod's answer
        assert response.status_code == expect["status"], response.text
        # On every answer, whatever the case says: H4 asks it of each, refusals included
        assert "no-store" in _directives(response), response.headers.get_list("cache-control")
        if isinstance(expect.get("body"), str):
            # Byte for byte: the backend's body as it came, never read and written again
            assert response.content == expect["body"].encode("utf-8")
            assert response.headers["content-type"].startswith("application/json")
        # What reached the backend: the one request, or none
        if expect["backend_request"] is None:
            assert backend.received == []
        else:
            [received] = backend.received
            _assert_history_request(received, expect["backend_request"], bearer)
        _assert_log(caplog, expect["log"])
        if "within_ms" in expect:
            assert answered * 1000 < expect["within_ms"]
        # Nothing of an exchange: no handler, no audit line, no model
        assert (memory.ran, out.getvalue(), model.calls) == (0, "", [])
        # Nothing of the backend's refusal reaches the person, and nothing secret the log
        assert HISTORY["backend_marker"] not in response.text
        _assert_holds_none(caplog, capsys, _history_secrets(request, bearer))
        assert proxy.seen == [], "a proxy was used"
    finally:
        backend.close()


def _bearer(person_: str) -> str | None:
    """The bearer the case's person sends; None for none."""
    if person_ == "none":
        return None
    if person_ == "invalid":
        return "not-a-token"
    claims = HISTORY["persons"]["admitted" if person_ == "not-a-tester" else person_]
    return person(claims["sub"], claims["email"], claims["roles"], claims["azp"])


def _served(case: dict) -> Airlock:
    """The served version as the case has it: whether its airlock keeps conversations, and for ``not-a-tester`` a
    draft whose testers are the file's."""
    served = HISTORY["airlock"]
    testers = tuple(HISTORY["draft_testers"]) if case["person"] == "not-a-tester" else None
    return Airlock(space=served["space"], id=served["id"], version=served["version"], revision="conformance",
                   model="ollama", roles=tuple(served["roles"]), callers=tuple(served["callers"]), tools=(),
                   data_sources=(), system_prompt="You answer questions about contracts.",
                   memories=("CountingMemory",), keeps_conversations=case["keep"], testers=testers)


def _history_path(request: dict) -> str:
    served = HISTORY["airlock"]
    query = "" if request["query"] is None else "?" + request["query"]
    return (f"/v1/spaces/{request.get('space', served['space'])}/airlocks/{served['id']}"
            f"/versions/{request.get('version', served['version'])}{request['path']}{query}")


def _directives(response) -> list[str]:
    """Each directive of every ``Cache-Control`` the answer carries, in lower case."""
    return [directive.strip().lower() for value in response.headers.get_list("cache-control")
            for directive in value.split(",")]


def _assert_history_request(received: dict, expected: dict, bearer: str) -> None:
    assert received["method"] == expected["method"]
    assert received["path"] == expected["path"]
    assert received["query"] == expected["query"]
    # Each listed header once, with that value: a second bearer or person's token is no H5
    for name, value in expected["headers"].items():
        assert received["headers"].get(name) == [bearer if value == PERSONS_TOKEN else value], name
    assert received["body"] == ""


def _history_secrets(request: dict, bearer: str | None) -> list[str]:
    """What no line may carry: the person's token, the ingest token, the backend's refusal, and the id the request's
    path named, but ``default``, a word any line may hold."""
    secrets = [HISTORY["ingest_token"], HISTORY["backend_marker"]]
    if bearer is not None:
        secrets.append(bearer)
    named = _NAMED.fullmatch(request["path"])
    if named is not None and named[1] != "default":
        secrets.append(named[1])
    return secrets
