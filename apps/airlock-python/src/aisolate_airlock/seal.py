"""What an audit line says of its text: sealed under the asker's key, or clear (``AuditSeal``, ``SealingKey``). The
text is the question, the answer, the grounding, the request a gateway received and each tool call's arguments; every
other field stays readable.

A sealed line has one random AES-256-GCM key, which seals each part under a nonce of its own and is itself wrapped
with the person's RSA key. A part's additional authenticated data names its line and its place on it, so sealed text
copied to another line, or to another part of its own, does not open. Both runtimes must seal the same way:
``conformance/cases/audit/sealing.json`` holds them to it.
"""

from __future__ import annotations

import base64
import os
import re
from collections.abc import Callable
from typing import NamedTuple

from cryptography.exceptions import UnsupportedAlgorithm
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding
from cryptography.hazmat.primitives.asymmetric.rsa import RSAPublicKey
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from aisolate_airlock import jsonw

# How the line key is wrapped, as the backend names it when it answers a person's key.
ALGORITHM = "RSA-OAEP-256"

# Begins every part's additional authenticated data.
_SCHEME = "aisolate-audit-seal/v1"
_LINE_KEY_BYTES = 32
_NONCE_BYTES = 12
# The backend makes no smaller key, so a smaller one is not the backend's.
_MIN_BITS = 3072
# The exponent of every key the backend's key service makes, so another is not the backend's. Checked here rather than
# left to the library: this one refuses 1 but wraps under 3, and in the Java airlock a security provider registered in
# the JVM may wrap under 1, which encrypts nothing; a pod must not depend on what its library or providers take.
_EXPONENT = 65537
# As the backend's key directory makes them. The id is written into every part's additional authenticated data
# between "|": one of another shape could pass for other fields.
_KEY_ID = re.compile(r"pk_[0-9a-f]{16}")
# The parts that are fields of the line, in the order they are sealed and written.
_TEXT_FIELDS = ("question", "answer", "grounding", "request")
# The readable fields the additional authenticated data names, which a line must have as text: a missing one would be
# bound as the empty name.
_NAMES = ("space", "airlock", "version", "ts")
# The readable fields every part is bound to, in the order its additional authenticated data names them.
_BOUND_FIELDS = (*_NAMES, "trace_id")
# SHA-256 for the digest and for MGF1 both, and no label, as the Java airlock wraps and as a KMS opens
# (RSAES_OAEP_SHA_256): a line key wrapped any other way opens under neither.
_OAEP_SHA_256 = padding.OAEP(mgf=padding.MGF1(hashes.SHA256()), algorithm=hashes.SHA256(), label=None)


class SealingKey(NamedTuple):
    """A person's audit key as the backend answered it: the public half alone, which seals a line's text and cannot
    open it. Made by :func:`sealing_key`, which is what refuses a key that is not one. A ``NamedTuple`` can be made
    without it, which Java's record cannot, so :func:`seal` checks the key again before it uses it."""

    key_id: str
    public_key: RSAPublicKey


def sealing_key(key_id: str, spki: bytes) -> SealingKey:
    """``SealingKey.of``: ``spki`` is the key's DER ``SubjectPublicKeyInfo``, which the backend's answer carries as
    base64. ``ValueError`` for a key id that is not ``pk_`` and 16 hex digits, bytes that are not the
    ``SubjectPublicKeyInfo`` of an RSA key, fewer than 3,072 bits, an exponent other than 65537; None for either, as an
    answer without it gives."""
    if spki is None:
        raise ValueError("public key: none")
    _require_key_id(key_id)
    try:
        public_key = serialization.load_der_public_key(spki)
    except (ValueError, UnsupportedAlgorithm) as not_a_key:
        raise ValueError("public key: not an RSA key") from not_a_key
    # The library also reads a bare PKCS#1 key and a key of type RSASSA-PSS, which is for signatures, as an RSA key;
    # the JDK, so the Java airlock, takes neither. A SubjectPublicKeyInfo has one DER, so the key the backend answers
    # writes back to the bytes given, and those two do not
    if not isinstance(public_key, RSAPublicKey) or public_key.public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo) != spki:
        raise ValueError("public key: not an RSA key")
    _require_size_and_exponent(public_key)
    return SealingKey(key_id, public_key)


def clear(line: dict) -> dict:
    """``AuditSeal.clear``: the line with ``"text": "clear"`` after ``conversation`` (on a line without one, after
    ``borrower``, else after ``client``), nothing else changed. ``ValueError`` for a line without ``client``, or one
    that already has ``text``; its message names the field."""
    followed = _text_follows(line)
    marked = {}
    for name, value in line.items():
        marked[name] = value
        if name == followed:
            marked["text"] = "clear"
    return marked


def seal(line: dict, key: SealingKey, random: Callable[[int], bytes] = os.urandom) -> dict:
    """``AuditSeal.seal``: the sealed line. ``"text": "sealed"`` where :func:`clear` puts its ``text``, no
    ``question``, ``answer``, ``grounding`` or ``request``, no ``args`` in a tool entry, and ``sealed`` last, so the
    readable fields stay together at the front. ``sealed.parts`` holds a part for each of the four the line has (null is
    not having it) and ``tools``, one entry per tool call, null where the call recorded no arguments: empty on a line
    without ``tools``.

    ``line`` is the line as the airlock builds it, the grounding stripped, without ``text``; it is left as it is.
    ``random`` answers that many fresh random bytes: it is asked for the line key (32) first, then for one nonce (12)
    per part the line has, in the order question, answer, grounding, request, tools[0].args, tools[1].args, …

    ``ValueError``, before any randomness is asked, for a key :func:`sealing_key` would refuse, a line :func:`clear`
    would refuse, and one whose space, airlock, version or ts is missing or no text (the additional authenticated data
    would bind an empty name); and for randomness of another size than asked. Its message names what, never a value, a
    key or a byte. Any other failure raises too, and its message holds no key and no text either: the type of a value
    that is not JSON, the cipher's own refusal."""
    _require_usable(key)
    _text_follows(line)
    for field in _NAMES:
        _require_name(line, field)
    line_key = _fresh(random, _LINE_KEY_BYTES, "the line key")
    aes = AESGCM(line_key)
    # What every part of this line is bound to; each adds its own name
    aad_of_line = "|".join([_SCHEME, *(_as_written(line, field) for field in _BOUND_FIELDS), key.key_id])

    def part(value, name: str) -> dict:
        nonce = _fresh(random, _NONCE_BYTES, "a nonce")
        # AESGCM answers the ciphertext followed by the tag, which is what c holds
        return {"n": _base64(nonce),
                "c": _base64(aes.encrypt(nonce, _canonical(value), _utf8(f"{aad_of_line}|{name}")))}

    parts = {field: part(line[field], field) for field in _TEXT_FIELDS if line.get(field) is not None}
    parts["tools"] = [None if tool.get("args") is None else part(tool["args"], f"tools[{call}].args")
                      for call, tool in enumerate(line.get("tools") or [])]
    wrapped_key = key.public_key.encrypt(line_key, _OAEP_SHA_256)
    return {**_readable(line),
            "sealed": {"v": 1, "key_id": key.key_id, "wrapped_key": _base64(wrapped_key), "parts": parts}}


def _require_key_id(key_id) -> None:
    if not isinstance(key_id, str) or _KEY_ID.fullmatch(key_id) is None:
        raise ValueError("key id: pk_ and 16 hex digits")


def _require_size_and_exponent(public_key: RSAPublicKey) -> None:
    if public_key.key_size < _MIN_BITS:
        raise ValueError("public key: RSA of at least 3,072 bits")
    if public_key.public_numbers().e != _EXPONENT:
        raise ValueError("public key: an RSA key with the exponent 65537")


def _require_usable(key: SealingKey) -> None:
    """What Java's record checks whenever one is made, and :func:`sealing_key` when it makes one."""
    _require_key_id(key.key_id)
    if not isinstance(key.public_key, RSAPublicKey):
        raise ValueError("public key: not an RSA key")
    _require_size_and_exponent(key.public_key)


def _text_follows(line: dict) -> str:
    """The field ``text`` goes after: ``conversation``, which follows ``client``, so the readable names of who asked
    stay together; on a line without one, ``borrower``, which follows ``client`` too on a call the lending entry
    relayed; else ``client``: a line written before the field, a door's call, or a gateway's, whose lines have no
    ``conversation``. Without ``client`` there is no place for it, and a line that already has one was marked
    before."""
    if "client" not in line:
        raise ValueError("the line has no client, which text follows")
    if "text" in line:
        raise ValueError("the line already has a text")
    if "conversation" in line:
        return "conversation"
    return "borrower" if "borrower" in line else "client"


def _require_name(line: dict, field: str) -> None:
    value = line.get(field)
    if not isinstance(value, str) or not value:
        raise ValueError(f"the line's {field} is no text to bind")


def _fresh(random: Callable[[int], bytes], size: int, what: str) -> bytes:
    """Exactly ``size`` bytes: AES would take 16 or 24 as a weaker key, and GCM a nonce of 8 or more."""
    fresh = random(size)
    if not isinstance(fresh, (bytes, bytearray)) or len(fresh) != size:
        raise ValueError(f"{what} needs {size} random bytes")
    return bytes(fresh)


def _readable(line: dict) -> dict:
    """The line without its text, saying so where :func:`clear` would."""
    followed = _text_follows(line)
    readable = {}
    for name, value in line.items():
        if name in _TEXT_FIELDS:
            continue
        readable[name] = _without_args(value) if name == "tools" else value
        if name == followed:
            readable["text"] = "sealed"
    return readable


def _without_args(tools: list[dict] | None) -> list[dict]:
    return [{name: value for name, value in tool.items() if name != "args"} for tool in tools or []]


def _canonical(value) -> bytes:
    """A part's plain text: the line writer's own JSON with the keys sorted at every depth, in Java's order
    (``jsonw``), as UTF-8."""
    return _utf8(jsonw.dumps(value, sort_keys=True))


def _utf8(text: str) -> bytes:
    """As Java's ``String.getBytes(UTF_8)``, which the Java airlock writes a part's text and its additional
    authenticated data with: an unpaired surrogate, the one character UTF-8 cannot encode, is written ``?``, so a
    line whose text holds one is sealed as the Java airlock seals it, where refusing it would leave the exchange
    without a line."""
    # Java's string is UTF-16: a high and a low surrogate that two strings brought together are a pair there, one
    # character, where Python keeps two. Read as UTF-16, they are one here too, and only the unpaired stay
    as_java_holds_it = text.encode("utf-16-le", "surrogatepass").decode("utf-16-le", "surrogatepass")
    return as_java_holds_it.encode("utf-8", "replace")


def _as_written(line: dict, field: str) -> str:
    """A readable field as the additional authenticated data names it: the line's own text of it, and the empty
    string for a missing trace id."""
    value = line.get(field)
    return "" if value is None else value


def _base64(data: bytes) -> str:
    """Standard, with padding."""
    return base64.b64encode(data).decode("ascii")
