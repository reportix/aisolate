"""What an audit line says of its text: sealed under the asker's key, or clear (``AuditSeal``, ``SealingKey``). The
text is the question, the answer, the grounding and each tool call's arguments; every other field stays readable.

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
# As the backend's key directory makes them. The id is written into every part's additional authenticated data
# between "|": one of another shape could pass for other fields.
_KEY_ID = re.compile(r"pk_[0-9a-f]{16}")
# The parts that are fields of the line, in the order they are sealed and written.
_TEXT_FIELDS = ("question", "answer", "grounding")
# The readable fields every part is bound to, in the order its additional authenticated data names them.
_BOUND_FIELDS = ("space", "airlock", "version", "ts", "trace_id")
# SHA-256 for the digest and for MGF1 both, and no label, as the Java airlock wraps and as a KMS opens
# (RSAES_OAEP_SHA_256): a line key wrapped any other way opens under neither.
_OAEP_SHA_256 = padding.OAEP(mgf=padding.MGF1(hashes.SHA256()), algorithm=hashes.SHA256(), label=None)


class SealingKey(NamedTuple):
    """A person's audit key as the backend answered it: the public half alone, which seals a line's text and cannot
    open it. Made by :func:`sealing_key`, which is what refuses a key that is not one."""

    key_id: str
    public_key: RSAPublicKey


def sealing_key(key_id: str, spki: bytes) -> SealingKey:
    """``SealingKey.of``: ``spki`` is the key's DER ``SubjectPublicKeyInfo``, which the backend's answer carries as
    base64. ``ValueError`` for a key id that is not ``pk_`` and 16 hex digits, bytes that are not the
    ``SubjectPublicKeyInfo`` of an RSA key, fewer than 3,072 bits."""
    if not isinstance(key_id, str) or _KEY_ID.fullmatch(key_id) is None:
        raise ValueError("key id: pk_ and 16 hex digits")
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
    if public_key.key_size < _MIN_BITS:
        raise ValueError("public key: RSA of at least 3,072 bits")
    return SealingKey(key_id, public_key)


def clear(line: dict) -> dict:
    """``AuditSeal.clear``: the line with ``"text": "clear"`` after ``client``, nothing else changed."""
    marked = {}
    for name, value in line.items():
        marked[name] = value
        if name == "client":
            marked["text"] = "clear"
    return marked


def seal(line: dict, key: SealingKey, random: Callable[[int], bytes] = os.urandom) -> dict:
    """``AuditSeal.seal``: the sealed line. ``"text": "sealed"`` after ``client``, no ``question``, ``answer`` or
    ``grounding``, no ``args`` in a tool entry, and ``sealed`` last, so the readable fields stay together at the
    front. ``sealed.parts`` holds a part for each of the three the line has (null is not having it) and ``tools``,
    one entry per tool call, null where the call recorded no arguments.

    ``line`` is the line as the airlock builds it, the grounding stripped, without ``text``; it is left as it is.
    ``random`` answers that many fresh random bytes: it is asked for the line key (32) first, then for one nonce (12)
    per part the line has, in the order question, answer, grounding, tools[0].args, tools[1].args, …

    A line that cannot be sealed raises, and the message holds no key and no text: the type of a value that is not
    JSON, the cipher's own refusal."""
    line_key = random(_LINE_KEY_BYTES)
    aes = AESGCM(line_key)
    # What every part of this line is bound to; each adds its own name
    aad_of_line = "|".join([_SCHEME, *(_as_written(line, field) for field in _BOUND_FIELDS), key.key_id])

    def part(value, name: str) -> dict:
        nonce = random(_NONCE_BYTES)
        # AESGCM answers the ciphertext followed by the tag, which is what c holds
        return {"n": _base64(nonce),
                "c": _base64(aes.encrypt(nonce, _canonical(value), _utf8(f"{aad_of_line}|{name}")))}

    parts = {field: part(line[field], field) for field in _TEXT_FIELDS if line.get(field) is not None}
    parts["tools"] = [None if tool.get("args") is None else part(tool["args"], f"tools[{call}].args")
                      for call, tool in enumerate(line.get("tools") or [])]
    wrapped_key = key.public_key.encrypt(line_key, _OAEP_SHA_256)
    return {**_readable(line),
            "sealed": {"v": 1, "key_id": key.key_id, "wrapped_key": _base64(wrapped_key), "parts": parts}}


def _readable(line: dict) -> dict:
    """The line without its text, saying so after ``client``."""
    readable = {}
    for name, value in line.items():
        if name in _TEXT_FIELDS:
            continue
        readable[name] = _without_args(value) if name == "tools" else value
        if name == "client":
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
