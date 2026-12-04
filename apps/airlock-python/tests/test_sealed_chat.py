"""``SealedChatIntegrationTest`` for the Python airlock: a pod with an ingest, as the controller renders it. Every audit
line leaves it sealed with the asker's key, on stdout, in the buffer and to the backend, while the caller still gets the
whole answer. The backend is a stub with a key pair of its own, so the test opens what the pod sealed."""

import asyncio
import dataclasses
import io
import json
import logging
import threading
import time
from typing import NamedTuple

import pytest
from aisolate import Stage
from aisolate.build import Handler
from aisolate_runtime.identity import Principal
from support import (AIRLOCK, GOOD, PATH, SALARY, AuditBackend, Model, Reply, Tools, Verifier, harness, open_sealed,
                     record_submissions, tool_call)

from aisolate_airlock import audit
from aisolate_airlock.audit_keys import ASKING_THREADS, KEPT, AuditKeys, keys_url_of

pytestmark = pytest.mark.anyio

QUESTION = "What does the walrus clause say?"
ANSWER = "The walrus clause gives three months."
ARGUMENT = "walrus-clause"
TEXTS = (QUESTION, ANSWER, ARGUMENT)
ASK = {"message": QUESTION}
AS_JSON = {**GOOD, "Accept": "application/json"}
DAY = 86400.0
IN_FORMAT = json.dumps({"text": ANSWER, "figures": [], "quotes": [], "dont_know": False})
# More people without a key than the key client has threads, and than any event loop's default executor has (32 at
# most): a key asked on either would leave it no thread for anyone else.
WITHOUT_A_KEY = max(ASKING_THREADS, 32) + 2


class Answers(Model):
    """Answers every call with the known sentence, however many exchanges ask."""

    async def chat(self, messages, tools=None, schema=None, airlock="none", version="none"):
        self.calls.append({"messages": messages, "tools": tools, "schema": schema})
        return Reply(IN_FORMAT, [], 1, 1)


class People(Verifier):
    """A token names its person: the bearer token is the token's sub."""

    async def verify(self, token):
        return Principal.of({**self.claims, "sub": token})


def _asked_by(person: str) -> dict:
    return {"Authorization": f"Bearer {person}", "Accept": "application/json"}


class Clock:
    """The pod's clock for its key cache, which a test moves past the hour."""

    def __init__(self):
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now

    def advance(self, seconds: float) -> None:
        self.now += seconds


class Pod(NamedTuple):
    client: object
    out: io.StringIO
    sink: audit.AuditSink
    model: Model
    clock: Clock

    def buffered(self) -> list[str]:
        """The lines waiting on the pod's disk; none for a file the sender took between the listing and the read."""
        lines = []
        for file in sorted(self.sink.dir.glob("*.json")):
            try:
                lines.append(file.read_text())
            except FileNotFoundError:
                pass
        return lines


@pytest.fixture
def backend():
    stub = AuditBackend()
    yield stub
    stub.close()


@pytest.fixture
def pods(backend, tmp_path):
    """Makes the pod: the ingest's URL, the version's ingest token and the buffer, as the controller mounts them; its
    sender runs. A scripted model calls one tool with a known argument, then answers a known sentence, unless another
    is given. Its sink and its key client are closed at the end, as the pod closes them."""
    started, made = [], []

    def pod(fail_closed: bool = True, model: Model | None = None, verifier: Verifier | None = None,
            handlers=(), airlock=AIRLOCK) -> Pod:
        token = tmp_path / "token"
        token.write_text("the-ingest-token\n")
        sink = audit.AuditSink(backend.ingest_url, str(token), str(tmp_path / "buffer"), 1 << 20, fail_closed,
                               0.01, 0.05, drain=1.0)
        sink.start()
        started.append(sink)
        clock = Clock()
        keys = AuditKeys(keys_url_of(backend.ingest_url), str(token), clock=clock)
        made.append(keys)
        model = model or Model(Reply("", [tool_call(arguments={"entity": ARGUMENT})]), IN_FORMAT)
        client, out = harness(model, Tools(SALARY), verifier=verifier, handlers=handlers, sink=sink, airlock=airlock,
                              keys=keys, fail_closed=fail_closed)
        return Pod(client, out, sink, model, clock)

    yield pod
    for sink in started:
        sink.close()
    for keys in made:
        keys.close()


async def _until(condition, seconds: float = 10.0) -> bool:
    deadline = time.monotonic() + seconds
    while not condition() and time.monotonic() < deadline:
        await asyncio.sleep(0.01)
    return bool(condition())


def _trace_of(line: str) -> str | None:
    return json.loads(line)["trace_id"]


async def _received(backend: AuditBackend, trace_id: str) -> str:
    """The line the ingest took for this exchange, once the pod's sender has handed it over."""
    assert await _until(lambda: any(_trace_of(line) == trace_id for line in backend.received))
    return next(line for line in backend.received if _trace_of(line) == trace_id)


def _without_text(text: str) -> bool:
    return not any(said in text for said in TEXTS)


@pytest.mark.parametrize("accept", ["text/event-stream", "application/json"])
async def test_given_an_ingest_when_a_person_asks_then_no_text_leaves_in_clear(accept, pods, backend, caplog):
    # Arrange: everything the pod logs is kept, down to its HTTP clients' own lines
    caplog.set_level(logging.DEBUG)
    pod = pods()

    # Act
    response = await pod.client.post(PATH, json=ASK, headers={**GOOD, "Accept": accept})

    # Assert: the caller gets everything; the trail, the backend and the pod's log get nothing
    assert response.status_code == 200
    if accept == "application/json":
        assert response.json()["answer"] == ANSWER
    else:
        assert ANSWER in response.text and ARGUMENT in response.text and '"type":"done"' in response.text
    [stdout] = pod.out.getvalue().splitlines()
    received = await _received(backend, _trace_of(stdout))
    assert received == stdout
    assert _without_text(received) and _without_text(stdout) and _without_text(caplog.text)
    opened = open_sealed(json.loads(received), AuditBackend.private_key())
    assert json.loads(opened["question"]) == QUESTION
    assert json.loads(opened["answer"]) == ANSWER
    assert json.loads(opened["tools[0].args"])["entity"] == ARGUMENT


def _quote_the_answer() -> None:
    raise ValueError(f"on the way to {ANSWER}")


def _quote_the_exchange() -> None:
    """A failure whose message quotes the exchange, as a parser's or a client's can, with a cause that quotes it
    too."""
    try:
        _quote_the_answer()
    except ValueError as cause:
        raise RuntimeError(f"could not handle {QUESTION}") from cause


class Quoting:
    def prepare(self, exchange, aisolate):
        _quote_the_exchange()


FAILURES_QUOTING_THE_EXCHANGE = {
    # A developer's handler never fails the exchange: its runner logs the type alone
    "a handler raises it": (
        lambda pods: pods(handlers=[Handler("Quoting", Stage.CONTEXT_PREPARATOR, 1, None, Quoting())],
                          airlock=dataclasses.replace(AIRLOCK, context_preparators=("Quoting",))),
        ["handler Quoting failed at context_prep with RuntimeError"]),
    # Every type of the chain, each with where it was raised
    "the model client raises it": (
        lambda pods: pods(model=Model(on_call=_quote_the_exchange)),
        ["exchange failed for acme/hr: RuntimeError\n\tat ",
         "._quote_the_exchange(test_sealed_chat.py:",
         "\nCaused by: ValueError\n\tat ",
         "._quote_the_answer(test_sealed_chat.py:"]),
}


@pytest.mark.parametrize("case", FAILURES_QUOTING_THE_EXCHANGE)
async def test_given_a_failure_quoting_the_exchange_when_run_then_the_log_names_what_failed_but_holds_no_text(
        case, pods, backend, caplog):
    # Arrange: a pod with an ingest, whose stdout line is sealed, so any text left is the log's; every record kept
    caplog.set_level(logging.DEBUG)
    failing, named = FAILURES_QUOTING_THE_EXCHANGE[case]
    pod = failing(pods)

    # Act
    response = await pod.client.post(PATH, json=ASK, headers={**GOOD, "Accept": "text/event-stream"})

    # Assert: stdout is the SIEM's too; it says what failed and where, never what was said
    assert response.status_code == 200
    [line] = pod.out.getvalue().splitlines()
    assert json.loads(line)["text"] == "sealed"
    printed = pod.out.getvalue() + caplog.text
    assert _without_text(printed) and "walrus" not in printed
    assert all(fragment in caplog.text for fragment in named), caplog.text


async def test_given_the_ingest_away_when_a_person_asks_then_the_buffered_file_is_sealed(pods, backend):
    # Arrange
    backend.answer_ingest(503)
    pod = pods()

    try:
        # Act
        response = await pod.client.post(PATH, json=ASK, headers=AS_JSON)

        # Assert: the line waits on the pod's disk, sealed like every other copy
        assert response.status_code == 200
        [buffered] = [line for line in pod.buffered() if _trace_of(line) == response.json()["trace_id"]]
        assert _without_text(buffered)
        assert json.loads(buffered)["text"] == "sealed"
    finally:
        # Nothing is left behind for the sender to complain of at its close
        backend.answer_ingest(201)
        assert await _until(lambda: not pod.buffered())


async def test_given_the_key_endpoint_down_after_admission_when_the_exchange_ends_then_its_line_is_sealed_and_kept(
        pods, backend):
    # Arrange: the key endpoint answers admission alone, and while the model is asked the cached key expires, so a
    # line that asked for its key again would find none
    backend.fail_keys_from(2)
    pod = pods()
    pod.model.on_call = lambda: pod.clock.advance(DAY)

    # Act
    response = await pod.client.post(PATH, json=ASK, headers=AS_JSON)

    # Assert
    assert response.status_code == 200
    received = json.loads(await _received(backend, response.json()["trace_id"]))
    assert received["text"] == "sealed"
    assert "question" in open_sealed(received, AuditBackend.private_key())
    assert len(backend.key_requests) == 1


@pytest.mark.parametrize("accept", ["text/event-stream", "application/json"])
async def test_given_the_key_endpoint_down_when_a_person_asks_then_503_and_the_model_is_not_called(accept, pods,
                                                                                                   backend):
    # Arrange: failing closed, the install's default
    backend.fail_keys_from(1)
    pod = pods()

    # Act
    response = await pod.client.post(PATH, json=ASK, headers={**GOOD, "Accept": accept})

    # Assert: refused before the exchange, so nothing to keep
    assert (response.status_code, response.json()["detail"]) == (503, "audit unavailable")
    assert response.headers["content-type"] == "application/problem+json"
    assert pod.model.calls == []
    assert (pod.out.getvalue(), pod.buffered()) == ("", [])


async def test_given_the_key_endpoint_down_and_not_failing_closed_when_a_person_asks_then_answered_and_dropped(
        pods, backend):
    # Arrange: the rule off
    backend.fail_keys_from(1)
    pod = pods(fail_closed=False)
    dropped = audit.DROPPED._value.get()

    # Act
    response = await pod.client.post(PATH, json=ASK, headers=AS_JSON)

    # Assert: the person is answered; the line is dropped and counted, never written in clear
    assert (response.status_code, response.json()["answer"]) == (200, ANSWER)
    assert (pod.out.getvalue(), pod.buffered()) == ("", [])
    assert audit.DROPPED._value.get() == dropped + 1
    assert backend.received == []


async def test_given_a_slow_key_endpoint_when_a_person_asks_then_the_event_loop_keeps_serving(pods, backend):
    # Arrange: the backend takes its time to make the first key, as it does
    backend.hold_keys()
    pod = pods()
    asking = asyncio.ensure_future(pod.client.post(PATH, json=ASK, headers=AS_JSON))
    assert await _until(lambda: backend.key_requests)

    # Act: another request while the first waits for its key
    other = await pod.client.get("/v1/no-such-path", headers=GOOD)
    still_waiting = backend.keys_answered == 0
    backend.release_keys()
    answered = await asking

    # Assert: answered while the key was still being made, and the first goes on once it is
    assert other.status_code == 404
    assert still_waiting
    assert answered.status_code == 200


async def test_given_a_kept_key_when_its_person_asks_then_no_thread_is_asked_for_it(pods, backend, monkeypatch):
    # Arrange: the first request asked the backend for the key, which the pod keeps
    pod = pods(model=Answers())
    assert (await pod.client.post(PATH, json=ASK, headers=AS_JSON)).status_code == 200
    submitted = record_submissions(monkeypatch)

    # Act
    again = await pod.client.post(PATH, json=ASK, headers=AS_JSON)

    # Assert: answered from the kept key on the event loop; nothing else in this exchange takes a thread either
    assert again.status_code == 200
    assert submitted == []
    assert len(backend.key_requests) == 1


async def test_given_a_key_kept_an_hour_when_its_person_asks_again_then_the_backend_is_asked_again(pods, backend):
    # Arrange
    pod = pods(model=Answers())
    assert (await pod.client.post(PATH, json=ASK, headers=AS_JSON)).status_code == 200

    # Act: an hour later the kept key is no more, so the event loop's look finds none
    pod.clock.advance(KEPT)
    again = await pod.client.post(PATH, json=ASK, headers=AS_JSON)

    # Assert
    assert again.status_code == 200
    assert len(backend.key_requests) == 2


async def _every_key_thread_held(pod: Pod, backend: AuditBackend) -> list[asyncio.Future]:
    """u-1's key kept; then the backend answers no key request while more people without a key ask than there are
    threads to ask on. Their requests, still waiting."""
    assert (await pod.client.post(PATH, json=ASK, headers=_asked_by("u-1"))).status_code == 200
    backend.hold_keys()
    waiting = [asyncio.ensure_future(pod.client.post(PATH, json=ASK, headers=_asked_by(f"person-{n}")))
               for n in range(WITHOUT_A_KEY)]
    assert await _until(lambda: len(backend.key_requests) >= 1 + ASKING_THREADS)
    return waiting


def _key_threads() -> list[threading.Thread]:
    """The threads alive whose name says they ask for keys."""
    return [thread for thread in threading.enumerate() if thread.name.startswith("audit-keys")]


async def _released(backend: AuditBackend, waiting: list[asyncio.Future]) -> None:
    backend.release_keys()
    await asyncio.wait_for(asyncio.gather(*waiting), 60)


async def test_given_every_key_thread_held_when_a_person_with_a_kept_key_asks_then_answered_at_once(pods, backend):
    # Arrange: the key threads other pods of this run left are not this one's
    others = set(_key_threads())
    pod = pods(model=Answers(), verifier=People())
    waiting = await _every_key_thread_held(pod, backend)

    try:
        # Act: bounded, so a pod that makes them wait fails here instead of hanging
        answered = await asyncio.wait_for(pod.client.post(PATH, json=ASK, headers=_asked_by("u-1")), 2)
        asking = [thread for thread in _key_threads() if thread not in others]
        asked, still_held = len(backend.key_requests), backend.keys_answered == 1
    finally:
        await _released(backend, waiting)

    # Assert: answered from the kept key while the key client's own threads, no more than their bound and named for
    # what they do, all waited on the backend
    assert (answered.status_code, answered.json()["answer"]) == (200, ANSWER)
    assert still_held
    assert len(asking) == ASKING_THREADS
    assert asked == 1 + ASKING_THREADS


async def test_given_every_key_thread_held_when_the_event_loop_asks_for_a_thread_then_one_serves_at_once(pods, backend):
    # Arrange
    pod = pods(model=Answers(), verifier=People())
    waiting = await _every_key_thread_held(pod, backend)

    try:
        # Act: the loop's default executor, which asyncio resolves host names on when an admitted exchange connects to
        # its model or its tool server
        served = await asyncio.wait_for(asyncio.to_thread(lambda: "served"), 2)
    finally:
        await _released(backend, waiting)

    # Assert
    assert served == "served"
