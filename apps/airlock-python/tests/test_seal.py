"""``AuditSealTest`` for the Python airlock: what a sealed line holds, that it opens to its text with the person's
private key alone, and what does not open."""

import base64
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
# The id a chat request named, C1's.
CONVERSATION = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10"
ANSWER = "Your gross salary is 78,000 EUR."
ARGUMENT = "hr.compensation"
GROUNDING = {"segments": [{"text": ANSWER}], "figures": [], "tables": [], "quotes": []}
PROMPT = "Which meeting room is free on Friday afternoon?"
CALLERS_TOOL = "find_free_rooms"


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
                       "v1", "7b2280eab4b5", "eric@example.com", "acme-chat", None, QUESTION, answer,
                       "error" if answer is None else "answered", "llm_unavailable" if answer is None else None,
                       tools, [], [], None, grounding, None, 6114)


def _exchange() -> dict:
    return _line(TRACE_ID, ANSWER, GROUNDING, [_ran({"entity": ARGUMENT})])


def _ran(args: dict) -> dict:
    return {"name": "read_my_records", "args": args, "data_source": "hr", "rows": 1,
            "rule_version": "v1.7b2280eab4b5", "rules": ["own-record"],
            "obligations_hash": "faadcc93a2bd8092ca115b85c4bb74f868ea4f0bdfad2505431d364c6199d856",
            "sql_hash": "3f9a1c0d2b7e", "rows_hash": "5c1e9b0a4d7f", "error": None}


def _failed() -> dict:
    return {"name": "read_my_records", "args": None, "data_source": "hr", "rows": None, "rule_version": None,
            "rules": None, "obligations_hash": None, "sql_hash": None, "rows_hash": None, "error": "login_refused"}


def _lent_call() -> dict:
    """A call lent to another airlock, as the airlock builds its line before it says what its text is."""
    tool = audit.tool_entry("read_headcount", {"entity": ARGUMENT}, "hr", 1, "v2.25d47e24e424", ["department-totals"],
                            "094a23cf1ad953edb9e4e66b758a5871a7fa2c11eedba5fbd18a66f4fbc10e38", "410046b31209",
                            "faa6dcfaaba5f325a7fadfefbd3f7e2b31a324080b633e14195b4b56d06a4924", None)
    return audit.tool_call_line(datetime.fromisoformat("2026-12-05T09:21:07.642+00:00"),
                                "7d4deef3dc15c5233aabbc34c02b1d31", "acme", "hr-contracts", "v2", "25d47e24e424",
                                "eric@example.com", "workforce-chat", "answered", tool, 388,
                                borrower=audit.borrower("planning", "workforce-cost", "v1"))


def _gateway_request() -> dict:
    """A gateway's request line as the pod builds it, before it says what its text is: the readable fields in the
    order they are written, the request body as received last."""
    return {"ts": "2026-12-04T09:30:12.345Z", "event": "gateway_request",
            "trace_id": "9f2c4e6a8b0d4f1e3a5c7e9b1d3f5a7c", "space": "acme", "airlock": "models", "version": "v1",
            "revision": "4c8e2a6f0b3d", "user": "elena@example.com", "client": "acme-notebook", "asserted_by": None,
            "model": {"id": "qwen", "name": "qwen3.6:27b-q4_K_M", "provider": "ollama"}, "stream": False,
            "message_count": 1, "tool_count": 1, "request_bytes": 214,
            "request": {"model": "qwen", "messages": [{"role": "user", "content": PROMPT}],
                        "tools": [{"type": "function",
                                   "function": {"name": CALLERS_TOOL, "parameters": {"type": "object"}}}]}}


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
                             "conversation", "text", "outcome", "reason", "tools", "evidence", "verifiers", "figures",
                             "model", "duration_ms", "sealed"]
    assert list(written["tools"][0]) == ["name", "data_source", "rows", "rule_version", "rules", "obligations_hash",
                                         "sql_hash", "rows_hash", "error"]
    # The shared vectors leave wrapped_key out of their lines, so its place is held here alone
    assert list(written["sealed"]) == ["v", "key_id", "wrapped_key", "parts"]
    assert list(written["sealed"]["parts"]) == ["question", "answer", "grounding", "tools"]
    assert list(written["sealed"]["parts"]["question"]) == ["n", "c"]


def test_given_a_line_naming_a_conversation_when_sealed_then_the_id_stays_readable_before_text_and_is_no_part(
        person, key):
    # Arrange
    line = {**_exchange(), "conversation": CONVERSATION}

    # Act
    sealed = seal.seal(line, key)

    # Assert: read as the client is, in clear on the line; the seal holds the four texts alone
    names = list(sealed)
    assert names[names.index("client"):names.index("client") + 3] == ["client", "conversation", "text"]
    assert sealed["conversation"] == CONVERSATION
    assert list(open_sealed(sealed, person.pkcs8)) == ["question", "answer", "grounding", "tools[0].args"]


# Each way a line says what its text is, and what it then says.
MARKINGS = {"cleared": (lambda line, key: seal.clear(line), "clear"),
            "sealed": (lambda line, key: seal.seal(line, key), "sealed")}


@pytest.mark.parametrize("marking", MARKINGS)
def test_given_a_line_with_a_borrower_when_cleared_or_sealed_then_text_follows_it(marking, key):
    # Arrange: a lent call's line, which has no conversation
    mark, text = MARKINGS[marking]
    line = _lent_call()

    # Act
    marked = json.loads(jsonw.dumps(mark(line, key)))

    # Assert: the borrowing airlock read beside who asked through it, as it was given
    names = list(marked)
    assert names[names.index("user"):names.index("user") + 4] == ["user", "client", "borrower", "text"]
    assert marked["text"] == text
    assert list(marked["borrower"]) == ["space", "airlock", "version"]
    assert marked["borrower"] == {"space": "planning", "airlock": "workforce-cost", "version": "v1"}


def test_given_a_sealed_lent_call_when_its_borrower_is_changed_then_its_parts_still_open(person, key):
    # Arrange: the borrower is readable and in no part's additional authenticated data, as the schema says, so what
    # keeps it as written is the trail's hash chain, not the seal
    sealed = seal.seal(_lent_call(), key)
    sealed["borrower"] = audit.borrower("finance", "budget-view", "v3")

    # Act
    opened = open_sealed(sealed, person.pkcs8)

    # Assert
    assert list(opened) == ["tools[0].args"]
    assert json.loads(opened["tools[0].args"]) == {"entity": ARGUMENT}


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


def test_given_a_request_line_when_sealed_then_no_request_is_readable_and_the_part_opens(person, key):
    # Arrange
    line = _gateway_request()

    # Act
    sealed = seal.seal(line, key)

    # Assert: the readable fields stay in their order, text after client, the body in sealed alone
    assert list(json.loads(jsonw.dumps(sealed))) == [
        "ts", "event", "trace_id", "space", "airlock", "version", "revision", "user", "client", "text", "asserted_by",
        "model", "stream", "message_count", "tool_count", "request_bytes", "sealed"]
    assert sealed["text"] == "sealed"
    assert list(sealed["sealed"]["parts"]) == ["request", "tools"]
    assert sealed["sealed"]["parts"]["tools"] == []
    # The caller's words and the names it chose, a tool's among them
    written = jsonw.dumps(sealed)
    assert PROMPT not in written and CALLERS_TOOL not in written
    opened = open_sealed(sealed, person.pkcs8)
    assert list(opened) == ["request"]
    assert json.loads(opened["request"]) == line["request"]


def test_given_a_request_part_when_copied_to_answer_then_it_does_not_open(person, key):
    # Arrange: the line opens as sealed; the copy keeps its line key and every readable field, so only the name its
    # place gives it can stop it
    sealed = seal.seal(_gateway_request(), key)
    assert list(open_sealed(sealed, person.pkcs8)) == ["request"]
    parts = sealed["sealed"]["parts"]
    parts["answer"] = dict(parts["request"])

    # Act / Assert: refused by the cipher
    with pytest.raises(DoesNotOpen):
        open_sealed(sealed, person.pkcs8)


def test_given_a_line_with_every_part_when_sealed_then_the_requests_nonce_follows_the_groundings_and_precedes_args(
        key):
    # Arrange: no line has a request beside a chat line's text, but the order is the scheme's and both runtimes keep it
    line = {**_exchange(), "request": _gateway_request()["request"]}
    given = []

    def recorded(size: int) -> bytes:
        fresh = os.urandom(size)
        given.append(base64.b64encode(fresh).decode("ascii"))
        return fresh

    # Act
    parts = seal.seal(line, key, recorded)["sealed"]["parts"]

    # Assert: the line key first, then one nonce per part, in this order
    assert list(parts) == ["question", "answer", "grounding", "request", "tools"]
    assert given[1:] == [parts[name]["n"] for name in ("question", "answer", "grounding", "request")] + [
        parts["tools"][0]["n"]]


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


def _without_conversation() -> dict:
    """A line as one written before the field existed."""
    return {name: value for name, value in _exchange().items() if name != "conversation"}


@pytest.mark.parametrize(("built", "followed"), [(_exchange, "conversation"), (_without_conversation, "client")],
                         ids=["a line as the airlock builds it", "a line without a conversation"])
def test_given_a_line_when_marked_clear_then_text_follows_its_conversation_or_client_and_the_rest_is_untouched(
        built, followed):
    # Arrange
    line = built()
    as_built = built()

    # Act
    clear = seal.clear(line)

    # Assert: the text stays in its place, tool arguments included
    expected = list(as_built)
    expected.insert(expected.index(followed) + 1, "text")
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


def _with_exponent(spki: bytes, exponent: int) -> bytes:
    """The person's own modulus under an exponent of one byte, as the DER SubjectPublicKeyInfo: the library's own DER
    of the exponent 3 with its last byte, the exponent's, changed, as the library makes no key of the exponent 1."""
    modulus = serialization.load_der_public_key(spki).public_numbers().n
    of_three = _spki(rsa.RSAPublicNumbers(3, modulus).public_key())
    # The exponent is the DER's last INTEGER: its tag, its length, 3
    assert of_three[-3:] == bytes([2, 1, 3])
    return of_three[:-1] + bytes([exponent])


def _as_rsa(public_key: bytes) -> bytes:
    """The bytes, once the library is seen to read them as an RSA key of the scheme's size: so it is their form that
    is refused, which the JDK refuses too, and not bytes that are no key."""
    loaded = serialization.load_der_public_key(public_key)
    assert isinstance(loaded, rsa.RSAPublicKey) and loaded.key_size == 3072
    return public_key


_NOT_RSA = "public key: not an RSA key"
_NOT_65537 = "public key: an RSA key with the exponent 65537"

# Each case with the sentences its refusal may say: the pod's own.
NOT_AUDIT_KEYS = {
    "an EC public key": lambda person: (KEY_ID, _spki(ec.generate_private_key(ec.SECP256R1()).public_key()),
                                        {_NOT_RSA}),
    "an RSA-2048 key": lambda person: (KEY_ID, _spki(rsa.generate_private_key(public_exponent=65537,
                                                                              key_size=2048).public_key()),
                                       {"public key: RSA of at least 3,072 bits"}),
    "eight random bytes": lambda person: (KEY_ID, os.urandom(8), {_NOT_RSA}),
    "a bare PKCS#1 key": lambda person: (KEY_ID, _as_rsa(_pkcs1(person.spki)), {_NOT_RSA}),
    "a key of type RSASSA-PSS": lambda person: (KEY_ID, _as_rsa(_rsassa_pss(person.spki)), {_NOT_RSA}),
    # A backend's answer without public_key
    "no bytes": lambda person: (KEY_ID, None, {"public key: none"}),
    "an RSA-3072 key of the exponent 3": lambda person: (KEY_ID, _with_exponent(person.spki, 3), {_NOT_65537}),
    # RSA under 1 encrypts nothing. This library cannot read such a key ("e must be >= 3"), so it is refused as bytes
    # that are no RSA key are; a later one that can would have its exponent refused: either sentence, never taken
    "an RSA-3072 key of the exponent 1": lambda person: (KEY_ID, _with_exponent(person.spki, 1),
                                                          {_NOT_RSA, _NOT_65537}),
}


@pytest.mark.parametrize("case", NOT_AUDIT_KEYS)
def test_given_bytes_that_are_no_audit_key_when_taken_then_refused(case, person, key):
    # Arrange: the person's own id and key are taken, so each refusal is of what the case changed
    assert seal.sealing_key(KEY_ID, person.spki) == key
    key_id, public_key, refusals = NOT_AUDIT_KEYS[case](person)

    # Act
    with pytest.raises(ValueError) as refused:
        seal.sealing_key(key_id, public_key)

    # Assert: the pod's own sentence, so a refusal for another reason does not pass for this one
    assert str(refused.value) in refusals


# The id is bound into every part's additional authenticated data between "|": an id of another shape could pass for
# other fields, and None is a backend's answer without key_id.
@pytest.mark.parametrize("key_id", [None, "pk_1", "pk_3f9c1e7a|2b04d18", "pk_3F9C1E7A52B04D18", "pk_3f9c1e7a52b04d181"])
def test_given_an_id_that_is_no_key_id_when_taken_then_refused(key_id, person, key):
    # Arrange: the person's own id and key are taken, so the refusal is of the id
    assert seal.sealing_key(KEY_ID, person.spki) == key

    # Act
    with pytest.raises(ValueError) as refused:
        seal.sealing_key(key_id, person.spki)

    # Assert
    assert str(refused.value) == "key id: pk_ and 16 hex digits"


class Recorder:
    """Randomness that remembers every byte it gave seal, as base64 and as hex, and every size it was asked."""

    def __init__(self, random):
        self.random = random
        self.asked: list[int] = []
        self.given: list[str] = []

    def __call__(self, size: int):
        self.asked.append(size)
        fresh = self.random(size)
        if fresh is not None:
            self.given += [base64.b64encode(fresh).decode("ascii"), fresh.hex()]
        return fresh


def _sizes(*sizes: int):
    """Randomness that answers these sizes in turn, whatever is asked: fresh bytes each."""
    following = iter(sizes)
    return lambda asked: os.urandom(next(following))


def _without(field: str):
    return lambda line: {name: value for name, value in line.items() if name != field}


def _with(field: str, value):
    return lambda line: {**line, field: value}


def _key_of(key_id: str, public_key):
    """The person's key made again without sealing_key, as a NamedTuple can be, with this id and, unless None, this
    public key: so only seal's own checks stand in its way."""
    return lambda key: seal.SealingKey(key_id, key.public_key if public_key is None else public_key)


def _of_exponent(exponent: int):
    """The person's key made again without sealing_key, its modulus under this exponent: the library makes no key of
    the exponent 1, so 3 is the one it can be given."""
    return lambda key: seal.SealingKey(KEY_ID, rsa.RSAPublicNumbers(exponent, key.public_key.public_numbers().n)
                                       .public_key())


_RSA_2048 = rsa.generate_private_key(public_exponent=65537, key_size=2048).public_key()
_EC = ec.generate_private_key(ec.SECP256R1()).public_key()

# What seal is given that it cannot use: the line changed, the key made around sealing_key, or the randomness; what
# the refusal names; and whether randomness may have been asked before it, which only the randomness's own refusal may.
WHAT_SEAL_CANNOT_USE = {
    "a line key of 31 bytes": (None, None, _sizes(31), "the line key needs 32 random bytes", True),
    "a nonce of 11 bytes": (None, None, _sizes(32, 11), "a nonce needs 12 random bytes", True),
    "no randomness at all": (None, None, lambda size: None, "the line key needs 32 random bytes", True),
    "a line without client": (_without("client"), None, None, "the line has no client, which text follows", False),
    "a line that says its text": (_with("text", "clear"), None, None, "the line already has a text", False),
    "no space": (_without("space"), None, None, "the line's space is no text to bind", False),
    "a null airlock": (_with("airlock", None), None, None, "the line's airlock is no text to bind", False),
    "a version that is no text": (_with("version", 1), None, None, "the line's version is no text to bind", False),
    "an empty ts": (_with("ts", ""), None, None, "the line's ts is no text to bind", False),
    "a key whose id is pk_1": (None, _key_of("pk_1", None), None, "key id: pk_ and 16 hex digits", False),
    "a key that is no RSA key": (None, _key_of(KEY_ID, _EC), None, "public key: not an RSA key", False),
    "an RSA-2048 key": (None, _key_of(KEY_ID, _RSA_2048), None, "public key: RSA of at least 3,072 bits", False),
    "an RSA-3072 key of the exponent 3": (None, _of_exponent(3), None, "public key: an RSA key with the exponent 65537",
                                          False),
}


@pytest.mark.parametrize("case", WHAT_SEAL_CANNOT_USE)
def test_given_what_seal_cannot_use_when_sealed_then_refused_naming_it_without_text_or_key(case, person, key):
    # Arrange: every byte seal is given is recorded, so none of them can hide in a message
    change_line, change_key, random, refusal, may_ask = WHAT_SEAL_CANNOT_USE[case]
    line = (change_line or (lambda line: line))(_exchange())
    given_key = (change_key or (lambda key: key))(key)
    recorder = Recorder(random or os.urandom)

    # Act
    with pytest.raises(ValueError) as refused:
        seal.seal(line, given_key, recorder)

    # Assert: the message names what, never a value; a line or a key that cannot be used is refused before any
    # randomness is asked
    assert str(refused.value) == refusal
    secrets = [QUESTION, ANSWER, ARGUMENT, *recorder.given, base64.b64encode(person.spki).decode("ascii"),
               str(key.public_key.public_numbers().n), format(key.public_key.public_numbers().n, "x")]
    for failure in (refused.value, refused.value.__cause__, refused.value.__context__):
        assert not any(secret in str(failure) for secret in secrets)
    assert may_ask or recorder.asked == []


@pytest.mark.parametrize(("change", "field"), [(_without("client"), "client"), (_with("text", "sealed"), "text")],
                         ids=["a line without client", "a line that already says its text"])
def test_given_a_line_clear_cannot_place_when_marked_clear_then_refused_naming_the_field(change, field):
    # Arrange
    line = change(_exchange())

    # Act
    with pytest.raises(ValueError) as refused:
        seal.clear(line)

    # Assert
    assert field in str(refused.value)
    assert QUESTION not in str(refused.value)


def test_given_a_line_without_a_trace_id_when_sealed_then_its_parts_are_bound_to_the_empty_string(person, key):
    # Arrange: where nothing traces the line has none, which is no reason to refuse it
    line = _without("trace_id")(_exchange())

    # Act
    sealed = seal.seal(line, key)

    # Assert
    assert open_sealed({**sealed, "trace_id": None}, person.pkcs8)["question"] == jsonw.dumps(QUESTION)
