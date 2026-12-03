"""``AuditSealTest`` for the Python airlock: what a sealed line holds, that it opens to its text with the person's
private key alone, and what does not open."""

import json
import os
from datetime import datetime
from typing import NamedTuple

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec, rsa

from aisolate_airlock import audit, jsonw, seal
from support import TAMPERS, DoesNotOpen, open_sealed, tampered

KEY_ID = "pk_3f9c1e7a52b04d18"
ANOTHER_KEY_ID = "pk_00000000000000b2"
TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736"
QUESTION = "What is my gross salary?"
ANSWER = "Your gross salary is 78,000 EUR."
ARGUMENT = "hr.compensation"
GROUNDING = {"segments": [{"text": ANSWER}], "figures": [], "tables": [], "quotes": []}


class Person(NamedTuple):
    """A pair as the backend makes it: the public half a pod is answered, and the private half no pod ever holds."""

    spki: bytes
    pkcs8: bytes


def _spki(public_key) -> bytes:
    return public_key.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)


def _pair() -> Person:
    private_key = rsa.generate_private_key(public_exponent=65537, key_size=3072)
    return Person(_spki(private_key.public_key()),
                  private_key.private_bytes(serialization.Encoding.DER, serialization.PrivateFormat.PKCS8,
                                            serialization.NoEncryption()))


@pytest.fixture(scope="module")
def person() -> Person:
    return _pair()


@pytest.fixture(scope="module")
def another_person() -> Person:
    """The tamper ``another-persons-key`` needs a second pair of the scheme's size."""
    return _pair()


@pytest.fixture(scope="module")
def key(person) -> seal.SealingKey:
    return seal.sealing_key(KEY_ID, person.spki)


def _line(trace_id, answer, grounding, tools) -> dict:
    """The line as the airlock builds it from an exchange, before it says what its text is."""
    return audit._line(datetime.fromisoformat("2026-10-16T20:58:38.434+00:00"), "exchange", trace_id, "acme", "hr",
                       "v1", "7b2280eab4b5", "eric@example.com", "acme-chat", QUESTION, answer,
                       "error" if answer is None else "answered", "llm_unavailable" if answer is None else None,
                       tools, [], [], None, grounding, None, 6114)


def _exchange() -> dict:
    return _line(TRACE_ID, ANSWER, GROUNDING, [_ran({"entity": ARGUMENT})])


def _ran(args: dict) -> dict:
    return {"name": "read_my_records", "args": args, "data_source": "hr", "rows": 1,
            "rule_version": "v1.7b2280eab4b5", "sql_hash": "3f9a1c0d2b7e", "rows_hash": "5c1e9b0a4d7f", "error": None}


def _failed() -> dict:
    return {"name": "read_my_records", "args": None, "data_source": "hr", "rows": None, "rule_version": None,
            "sql_hash": None, "rows_hash": None, "error": "login_refused"}


def _parts(sealed: dict) -> list[dict]:
    """Every part of a seal, in the order the randomness is asked for them."""
    parts = sealed["parts"]
    return [parts["question"], parts["answer"], parts["grounding"], *parts["tools"]]


def test_given_a_line_when_sealed_then_it_holds_no_text_and_opens_to_it(person, key):
    # Arrange
    line = _exchange()

    # Act
    sealed = seal.seal(line, key)

    # Assert
    assert sealed["text"] == "sealed"
    assert not {"question", "answer", "grounding"} & sealed.keys()
    assert len(sealed["tools"]) == 1
    assert all("args" not in tool for tool in sealed["tools"])
    assert (sealed["sealed"]["v"], sealed["sealed"]["key_id"]) == (1, KEY_ID)
    written = jsonw.dumps(sealed)
    assert all(text not in written for text in (QUESTION, ANSWER, ARGUMENT))
    opened = open_sealed(sealed, person.pkcs8)
    assert list(opened) == ["question", "answer", "grounding", "tools[0].args"]
    assert json.loads(opened["question"]) == line["question"]
    assert json.loads(opened["answer"]) == line["answer"]
    assert json.loads(opened["grounding"]) == line["grounding"]
    assert json.loads(opened["tools[0].args"]) == line["tools"][0]["args"]


def test_given_a_line_when_sealed_then_its_keys_are_in_wire_order(key):
    # Arrange
    line = _exchange()

    # Act
    written = json.loads(jsonw.dumps(seal.seal(line, key)))

    # Assert: the readable fields together at the front, as a SIEM reads the line
    assert list(written) == ["ts", "event", "trace_id", "space", "airlock", "version", "revision", "user", "client",
                             "text", "outcome", "reason", "tools", "evidence", "verifiers", "figures", "model",
                             "duration_ms", "sealed"]
    assert list(written["tools"][0]) == ["name", "data_source", "rows", "rule_version", "sql_hash", "rows_hash",
                                         "error"]
    # The shared vectors leave wrapped_key out of their lines, so its place is held here alone
    assert list(written["sealed"]) == ["v", "key_id", "wrapped_key", "parts"]
    assert list(written["sealed"]["parts"]) == ["question", "answer", "grounding", "tools"]
    assert list(written["sealed"]["parts"]["question"]) == ["n", "c"]


def test_given_a_line_when_sealed_twice_then_nothing_repeats(key):
    # Arrange
    line = _exchange()

    # Act
    first = seal.seal(line, key)["sealed"]
    second = seal.seal(line, key)["sealed"]

    # Assert: a fresh line key, wrapped afresh, and a fresh nonce for every part
    assert first["wrapped_key"] != second["wrapped_key"]
    assert len(_parts(first)) == len(_parts(second)) == 4
    for one, other in zip(_parts(first), _parts(second)):
        assert one["n"] != other["n"]
        assert one["c"] != other["c"]


def test_given_a_line_without_an_answer_when_sealed_then_that_part_is_absent(key):
    # Arrange: the model never answered and no tool was called
    line = _line(TRACE_ID, None, None, [])

    # Act
    parts = seal.seal(line, key)["sealed"]["parts"]

    # Assert
    assert list(parts) == ["question", "tools"]
    assert parts["tools"] == []


def test_given_a_failed_call_between_two_when_sealed_then_its_entry_is_null(person, key):
    # Arrange: a failed call records no arguments, and the third ran with none
    line = _line(TRACE_ID, ANSWER, GROUNDING, [_ran({"entity": ARGUMENT}), _failed(), _ran({})])

    # Act
    sealed = seal.seal(line, key)

    # Assert: every call keeps its place
    tools = sealed["sealed"]["parts"]["tools"]
    assert len(tools) == 3
    assert list(tools[0]) == ["n", "c"]
    assert tools[1] is None
    assert list(tools[2]) == ["n", "c"]
    assert sealed["tools"][1]["error"] == "login_refused"
    opened = open_sealed(sealed, person.pkcs8)
    assert list(opened) == ["question", "answer", "grounding", "tools[0].args", "tools[2].args"]
    assert opened["tools[2].args"] == "{}"


def test_given_keys_outside_the_basic_plane_when_sealed_then_its_text_sorts_them_by_utf16_code_unit(person, key):
    # Arrange: U+1F600 is D83D DE00 in UTF-16, below U+FFFF, and above it by code point: Java's order is the first
    line = _line(TRACE_ID, ANSWER, GROUNDING, [_ran({"\U0001F600": 1, "\uffff": 2, "a": 3})])

    # Act
    sealed = seal.seal(line, key)

    # Assert
    assert open_sealed(sealed, person.pkcs8)["tools[0].args"] == '{"a":3,"\U0001F600":1,"\uffff":2}'


# What Java's getBytes(UTF_8) writes for each, measured on the Java airlock's own seal. Its string is UTF-16, so a high
# half and the low half after it are a pair, one character, however the string came to hold them; Python keeps two.
SURROGATES = {
    "an unpaired half": ("hi \ud83d", '"hi ?"'),
    "a high half then a low half": ("\ud83d" + "\ude00", '"\U0001F600"'),
    "a low half then a high half": ("\ude00" + "\ud83d", '"??"'),
}


@pytest.mark.parametrize("case", SURROGATES)
def test_given_a_question_with_surrogates_when_sealed_then_its_text_is_as_java_writes_it(case, person, key):
    # Arrange: a request's JSON can escape one half, and two chunks of an answer can end and begin with one each
    question, as_java_writes_it = SURROGATES[case]
    line = {**_exchange(), "question": question}

    # Act
    sealed = seal.seal(line, key)

    # Assert: the pair's one character, and ? for a half that stays unpaired, which UTF-8 cannot encode
    assert open_sealed(sealed, person.pkcs8)["question"] == as_java_writes_it


def test_given_a_bound_field_with_an_unpaired_surrogate_when_sealed_then_its_parts_are_bound_to_a_question_mark(
        person, key):
    # Arrange: no install has such a name; this holds the binding to Java's bytes should a field ever hold one
    line = {**_exchange(), "space": "ac\ud83dme"}

    # Act
    sealed = seal.seal(line, key)

    # Assert: Java's getBytes(UTF_8) writes the additional authenticated data too, so the parts open under ac?me
    assert open_sealed({**sealed, "space": "ac?me"}, person.pkcs8)["question"] == jsonw.dumps(QUESTION)


@pytest.mark.parametrize("tamper", TAMPERS)
def test_given_a_sealed_line_when_tampered_then_it_does_not_open(tamper, person, another_person, key):
    # Arrange: the line opens as sealed, so only the tamper can be what stops it
    sealed = seal.seal(_exchange(), key)
    elsewhere = seal.seal(_line(None, ANSWER, GROUNDING, []), key)
    assert open_sealed(sealed, person.pkcs8)
    changed = tampered(tamper, sealed, elsewhere, ANOTHER_KEY_ID)
    opener = another_person if tamper == "another-persons-key" else person

    # Act / Assert: refused by the cipher, not for a key or a line that could not be read
    with pytest.raises(DoesNotOpen):
        open_sealed(changed, opener.pkcs8)


def test_given_a_line_when_marked_clear_then_text_follows_client_and_the_rest_is_untouched():
    # Arrange
    line = _exchange()
    as_built = _exchange()

    # Act
    clear = seal.clear(line)

    # Assert: the text stays in its place, tool arguments included
    expected = list(as_built)
    expected.insert(expected.index("client") + 1, "text")
    assert list(clear) == expected
    assert clear["text"] == "clear"
    assert all(clear[name] == as_built[name] for name in as_built)
    assert list(clear["tools"][0]) == list(as_built["tools"][0])
    assert line == as_built


def _pkcs1(spki: bytes) -> bytes:
    """The person's own key without its SubjectPublicKeyInfo: the modulus and the exponent alone."""
    return serialization.load_der_public_key(spki).public_bytes(serialization.Encoding.DER,
                                                                 serialization.PublicFormat.PKCS1)


def _rsassa_pss(spki: bytes) -> bytes:
    """The person's own key under the type RSASSA-PSS, which is for signatures: its algorithm identifier,
    rsaEncryption with a NULL, replaced by id-RSASSA-PSS without parameters, as openssl writes such a key."""
    rsa_encryption = bytes.fromhex("300d06092a864886f70d0101010500")
    rsassa_pss = bytes.fromhex("300b06092a864886f70d01010a")
    assert spki[4:19] == rsa_encryption
    rest = rsassa_pss + spki[19:]
    return bytes.fromhex("3082") + len(rest).to_bytes(2, "big") + rest


def _as_rsa(public_key: bytes) -> bytes:
    """The bytes, once the library is seen to read them as an RSA key of the scheme's size: so it is their form that
    is refused, which the JDK refuses too, and not bytes that are no key."""
    loaded = serialization.load_der_public_key(public_key)
    assert isinstance(loaded, rsa.RSAPublicKey) and loaded.key_size == 3072
    return public_key


NOT_AUDIT_KEYS = {
    "an EC public key": lambda person: (KEY_ID, _spki(ec.generate_private_key(ec.SECP256R1()).public_key()),
                                        "public key: not an RSA key"),
    "an RSA-2048 key": lambda person: (KEY_ID, _spki(rsa.generate_private_key(public_exponent=65537,
                                                                              key_size=2048).public_key()),
                                       "public key: RSA of at least 3,072 bits"),
    "eight random bytes": lambda person: (KEY_ID, os.urandom(8), "public key: not an RSA key"),
    "a bare PKCS#1 key": lambda person: (KEY_ID, _as_rsa(_pkcs1(person.spki)), "public key: not an RSA key"),
    "a key of type RSASSA-PSS": lambda person: (KEY_ID, _as_rsa(_rsassa_pss(person.spki)),
                                                "public key: not an RSA key"),
    "the key id pk_1": lambda person: ("pk_1", person.spki, "key id: pk_ and 16 hex digits"),
}


@pytest.mark.parametrize("case", NOT_AUDIT_KEYS)
def test_given_bytes_that_are_no_audit_key_when_taken_then_refused(case, person, key):
    # Arrange: the person's own id and key are taken, so each refusal is of what the case changed
    assert seal.sealing_key(KEY_ID, person.spki) == key
    key_id, public_key, refusal = NOT_AUDIT_KEYS[case](person)

    # Act
    with pytest.raises(ValueError) as refused:
        seal.sealing_key(key_id, public_key)

    # Assert
    assert str(refused.value) == refusal
