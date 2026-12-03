"""``AuditKeysTest`` for the Python airlock: the pod's client of the backend's key endpoint, and its cache."""

import base64
import contextlib
import threading
import traceback
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import NamedTuple

import pytest
from conftest import read_case
from cryptography.hazmat.primitives import serialization

from aisolate_airlock import audit_keys, seal
from aisolate_airlock.audit_keys import KEPT, MAX_ENTRIES, AuditKeys, AuditKeyUnavailable, keys_url_of
from support import AuditBackend, key_answer


@pytest.fixture
def backend():
    stub = AuditBackend()
    yield stub
    stub.close()


@pytest.fixture
def token(tmp_path):
    path = tmp_path / "token"
    path.write_text("the-ingest-token\n")
    return path


@pytest.fixture
def now():
    """The clock the hour a key is kept is counted on, which a test moves."""
    return [1000.0]


@pytest.fixture
def keys(backend, token, now):
    return AuditKeys(backend.keys_url, str(token), clock=lambda: now[0])


def test_given_an_ingest_url_when_the_keys_url_is_derived_then_its_last_segment_is_keys():
    # Arrange
    ingest = "http://backend.ns.svc:8085/v1/audit/events"

    # Act
    keys = keys_url_of(ingest)

    # Assert
    assert keys == "http://backend.ns.svc:8085/v1/audit/keys"


SHARED = read_case("audit", "keys.json")


class _Received(NamedTuple):
    """One request as the runner's server received it."""

    method: str
    path: str
    headers: dict
    body: str


@contextlib.contextmanager
def _answering(case: dict):
    """The runner's own server in place of the backend's ingest port: it records each request and answers the case's
    status and body, or, without a status, closes the connection without an answer."""
    received: list[_Received] = []

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            self._answer()

        def do_GET(self):
            self._answer()

        def do_PUT(self):
            self._answer()

        def _answer(self):
            body = self.rfile.read(int(self.headers.get("Content-Length") or 0)).decode("utf-8")
            received.append(_Received(self.command, self.path, {k.lower(): v for k, v in self.headers.items()}, body))
            if case["status"] is None:
                return  # HTTP/1.0: the connection closes, no status line was written
            answer = case["body"].encode("utf-8")
            self.send_response(case["status"])
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(answer)))
            self.end_headers()
            self.wfile.write(answer)

        def log_message(self, *args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True).start()
    try:
        yield f"http://127.0.0.1:{server.server_port}", received
    finally:
        server.shutdown()
        server.server_close()


@pytest.mark.parametrize("case", SHARED["cases"], ids=[c["id"] for c in SHARED["cases"]])
def test_given_the_backends_answer_when_a_key_is_asked_then_the_request_and_the_outcome_are_the_shared_cases(
        case, token, now):
    # Arrange
    token.write_text(SHARED["token_file"])
    asker = {**SHARED["asker"], **case.get("asker", {})}
    expect = case["expect"]

    with _answering(case) as (base, received):
        keys = AuditKeys(keys_url_of(base + SHARED["ingest_path"]), str(token), clock=lambda: now[0])
        # Act
        try:
            key, refused = keys.key_of(asker["space"], asker["airlock"], asker["version"], asker["subject"]), None
        except AuditKeyUnavailable as unavailable:
            key, refused = None, unavailable
        finally:
            keys.close()

    # Assert
    if expect.get("asked", True):
        request = SHARED["request"]
        [sent] = received
        assert (sent.method, sent.path, sent.body) == (request["method"], request["path"], request["body"])
        assert {name: sent.headers.get(name.lower()) for name in request["headers"]} == request["headers"]
    else:
        assert received == []
    if "key" in expect:
        assert refused is None
        assert key.key_id == expect["key"]["key_id"]
        assert _spki(key.public_key) == base64.b64decode(expect["key"]["public_key"])
    else:
        assert key is None
        assert (refused.__cause__, refused.__context__) == (None, None)
        if "unavailable" in expect:
            assert str(refused) == expect["unavailable"]
        else:
            assert str(refused).startswith(expect["unavailable_prefix"])



def test_given_a_key_in_the_cache_when_asked_again_within_the_hour_then_the_backend_is_not_asked(backend, keys, now):
    # Arrange
    first = keys.key_of("acme", "hr", "v1", "8f2c-eric")

    # Act
    again = keys.key_of("acme", "hr", "v1", "8f2c-eric")
    asked_for_two = len(backend.key_requests)
    now[0] += KEPT - 0.001
    within_the_hour = keys.key_of("acme", "hr", "v1", "8f2c-eric")
    asked_within_the_hour = len(backend.key_requests)
    now[0] += 0.001
    an_hour_later = keys.key_of("acme", "hr", "v1", "8f2c-eric")

    # Assert: kept until the hour is up, and asked again at the hour
    assert asked_for_two == 1
    assert asked_within_the_hour == 1
    assert again == within_the_hour == an_hour_later == first
    assert len(backend.key_requests) == 2


def test_given_more_than_ten_thousand_persons_when_asked_then_the_least_recently_used_is_forgotten(backend, keys):
    # Arrange: one key for all, so only the count of requests tells what was kept
    for person in range(MAX_ENTRIES + 1):
        keys.key_of("acme", "hr", "v1", f"person-{person}")
    asked = len(backend.key_requests)

    # Act: the second is used again, then the first, forgotten, is asked for, which forgets the least recently used:
    # no longer the second, which a first-in-first-out cache would forget
    keys.key_of("acme", "hr", "v1", "person-1")
    keys.key_of("acme", "hr", "v1", "person-0")
    asked_for_the_first = len(backend.key_requests)
    keys.key_of("acme", "hr", "v1", "person-1")

    # Assert
    assert asked == MAX_ENTRIES + 1
    assert asked_for_the_first == asked + 1
    assert backend.key_requests[-1].subject == "person-0"
    assert len(backend.key_requests) == asked + 1


def test_given_a_key_kept_an_hour_when_peeked_then_a_miss_and_the_backend_is_asked_again(backend, keys, now):
    # Arrange
    first = keys.key_of("acme", "hr", "v1", "8f2c-eric")

    # Act: the peek answers what is kept, and never asks
    now[0] += KEPT - 0.001
    within_the_hour = keys.kept_key_of("8f2c-eric")
    now[0] += 0.001
    at_the_hour = keys.kept_key_of("8f2c-eric")
    asked_by_the_peeks = len(backend.key_requests)
    again = keys.key_of("acme", "hr", "v1", "8f2c-eric")

    # Assert: expired at the hour as through key_of, so the next request asks the backend
    assert within_the_hour == first
    assert at_the_hour is None
    assert asked_by_the_peeks == 1
    assert again == first
    assert len(backend.key_requests) == 2


def test_given_a_full_cache_when_a_peek_hits_then_its_person_is_the_most_recently_used(backend, keys, monkeypatch):
    # Arrange: a cache of two, so a third person forgets the least recently used
    monkeypatch.setattr(audit_keys, "MAX_ENTRIES", 2)
    keys.key_of("acme", "hr", "v1", "person-0")
    keys.key_of("acme", "hr", "v1", "person-1")

    # Act: the first is used again through the peek, then a third person is asked for
    peeked = keys.kept_key_of("person-0")
    keys.key_of("acme", "hr", "v1", "person-2")

    # Assert: the second was forgotten, as a hit through key_of would have it, and the first kept
    assert peeked is not None
    assert keys.kept_key_of("person-0") is not None
    assert keys.kept_key_of("person-1") is None
    assert len(backend.key_requests) == 3


def test_given_the_keys_closed_when_a_miss_is_handed_to_their_threads_then_refused(keys):
    # Arrange: the pod's end, where its other resources close
    keys.close()

    # Act / Assert: the key client's own threads take no more misses
    with pytest.raises(RuntimeError):
        keys.threads.submit(lambda: None)


def _spki(public_key) -> bytes:
    return public_key.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)


def _answers(status: int, body: str):
    return lambda backend, token: backend.answer_keys(status, body)


_USABLE = key_answer(AuditBackend.KEY_ID, AuditBackend.public_key(), seal.ALGORITHM)

# Whether a failure is kept, which the shared cases do not tell: a status, a 200 that is no key, and no answer at all,
# from a port nothing listens on or without a token to ask with, which keys.json cannot serve. The refusal's message.
ANSWERS_THAT_ARE_NO_USABLE_KEY = {
    "503": (_answers(503, ""), "the backend answered 503"),
    "a 200 that is no JSON": (_answers(200, "<html>ok</html>"), "the backend answered 200 with no usable key"),
    "a closed port": (lambda backend, token: backend.pause(), "the backend could not be asked: ConnectError"),
    "no token file": (lambda backend, token: token.unlink(), "the backend could not be asked: FileNotFoundError"),
}


@pytest.mark.parametrize("case", ANSWERS_THAT_ARE_NO_USABLE_KEY)
def test_given_an_answer_that_is_no_usable_key_when_asked_then_unavailable_and_not_cached(case, backend, token, keys):
    # Arrange
    failing, refusal = ANSWERS_THAT_ARE_NO_USABLE_KEY[case]
    failing(backend, token)

    # Act
    with pytest.raises(AuditKeyUnavailable) as refused:
        keys.key_of("acme", "hr", "v1", "8f2c-eric")
    asked = len(backend.key_requests)
    backend.resume()
    backend.answer_keys(200, _USABLE)
    token.write_text("the-ingest-token\n")
    key = keys.key_of("acme", "hr", "v1", "8f2c-eric")

    # Assert: the status or the failure's type alone, nothing chained to it; the failure was not kept, the next
    # request asked the backend again
    assert str(refused.value) == refusal
    assert (refused.value.__cause__, refused.value.__context__) == (None, None)
    assert key.key_id == AuditBackend.KEY_ID
    assert len(backend.key_requests) == asked + 1
    assert backend.key_requests[-1].subject == "8f2c-eric"


def test_given_the_token_file_replaced_when_asked_then_the_new_token_is_sent(backend, token, keys):
    # Arrange: two persons, so the second is asked of the backend too
    keys.key_of("acme", "hr", "v1", "8f2c-eric")

    # Act
    token.write_text("the-renewed-token\n")
    keys.key_of("acme", "hr", "v1", "0b1d-nora")

    # Assert
    assert [r.authorization for r in backend.key_requests] == ["Bearer the-ingest-token", "Bearer the-renewed-token"]


_SUBJECT = "8f2c-eric@example.com"
ANSWERS_THAT_REPEAT_THE_SUBJECT = {
    "a 400 quoting it": _answers(400, f"no key for {_SUBJECT}"),
    "a 200 that is it, no JSON": _answers(200, _SUBJECT),
    "a 200 naming it as the key id": _answers(200, key_answer(_SUBJECT, AuditBackend.public_key(), seal.ALGORITHM)),
}


@pytest.mark.parametrize("case", ANSWERS_THAT_REPEAT_THE_SUBJECT)
def test_given_an_unavailable_key_when_refused_then_the_message_holds_no_subject(case, backend, token, keys):
    # Arrange: the backend's answer says who was asked for, as an error page might
    ANSWERS_THAT_REPEAT_THE_SUBJECT[case](backend, token)

    # Act
    with pytest.raises(AuditKeyUnavailable) as refused:
        keys.key_of("acme", "hr", "v1", _SUBJECT)

    # Assert: neither the message nor anything it carries, as a log line would print it; nothing is chained to it
    assert "8f2c-eric" not in "".join(traceback.format_exception(refused.value))
    assert (refused.value.__cause__, refused.value.__context__) == (None, None)
