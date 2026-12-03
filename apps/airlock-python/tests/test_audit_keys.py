"""``AuditKeysTest`` for the Python airlock: the pod's client of the backend's key endpoint, and its cache."""

import json
import traceback

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa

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


def test_given_a_person_when_their_key_is_asked_then_the_backend_is_asked_with_the_token_and_the_four_names(
        backend, keys):
    # Act
    key = keys.key_of("acme", "hr", "v1", "8f2c-eric")

    # Assert: the version's ingest token, stripped as the sink sends it, and the four names in this order
    [request] = backend.key_requests
    assert request.authorization == "Bearer the-ingest-token"
    assert request.content_type == "application/json"
    assert request.body == '{"space":"acme","airlock":"hr","version":"v1","subject":"8f2c-eric"}'
    assert key.key_id == AuditBackend.KEY_ID
    assert key.public_key.public_bytes(serialization.Encoding.DER,
                                       serialization.PublicFormat.SubjectPublicKeyInfo) == AuditBackend.public_key()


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
_RSA_2048 = _spki(rsa.generate_private_key(public_exponent=65537, key_size=2048).public_key())
_NO_USABLE_KEY = "the backend answered 200 with no usable key"

# What the backend does instead of answering a usable key, and the refusal's message.
ANSWERS_THAT_ARE_NO_USABLE_KEY = {
    "403": (_answers(403, ""), "the backend answered 403"),
    "429": (_answers(429, ""), "the backend answered 429"),
    "503": (_answers(503, ""), "the backend answered 503"),
    "500": (_answers(500, ""), "the backend answered 500"),
    "a 200 that is no JSON": (_answers(200, "<html>ok</html>"), _NO_USABLE_KEY),
    "a 200 that is no JSON object": (_answers(200, "[]"), _NO_USABLE_KEY),
    "a 200 naming RSA-OAEP": (_answers(200, key_answer(AuditBackend.KEY_ID, AuditBackend.public_key(), "RSA-OAEP")),
                              _NO_USABLE_KEY),
    "a 200 holding an RSA-2048 key": (_answers(200, key_answer(AuditBackend.KEY_ID, _RSA_2048, seal.ALGORITHM)),
                                      _NO_USABLE_KEY),
    "a 200 with the key id pk_1": (_answers(200, key_answer("pk_1", AuditBackend.public_key(), seal.ALGORITHM)),
                                   _NO_USABLE_KEY),
    "a 200 without public_key": (_answers(200, json.dumps({"key_id": AuditBackend.KEY_ID,
                                                           "algorithm": seal.ALGORITHM})), _NO_USABLE_KEY),
    "a 200 without key_id": (_answers(200, json.dumps({k: v for k, v in json.loads(_USABLE).items()
                                                       if k != "key_id"})), _NO_USABLE_KEY),
    "a 200 whose public_key is no base64": (_answers(200, json.dumps({**json.loads(_USABLE),
                                                                      "public_key": "not base64!"})), _NO_USABLE_KEY),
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
