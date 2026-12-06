"""What a chat version lends, as both of its pods read it from lent.json at each request (Java: libs/config ``Lent``).

The controller writes the file into the version's lending Secret, and the kubelet swaps it under the running pods when a
lending is made, changed or withdrawn: so it is read at each request and never cached, and no pod restarts for a
lending. It holds each lending's hash, never its secret. The file is the controller's or it lends nothing: no entry of a
text the controller did not write is believed, whatever the other entries hold."""

from __future__ import annotations

import hashlib
import hmac
import json
import os
import re
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Final

FILE: Final = "lent.json"
"""The file's name in the version's lending directory (``AISOLATE_LENDING_DIR``)."""

# 32 bytes as base64url without padding, as the controller makes one: a header carries it. The class is spelled out and
# taken whole (fullmatch), never \w, \d or isalnum(), which take letters and digits beyond ASCII, and never $, which
# takes a line break after the 43.
_SECRET = re.compile("[A-Za-z0-9_-]{43}")
# A hash as the controller writes it: lowercase hex alone.
_SHA256_HEX = re.compile("[0-9a-f]{64}")
# Jackson's limit on a number's digits, of its integer, its fraction and its exponent together: its sign, dot and e
# are not counted. Measured with Lent's own reader.
_MAX_NUMBER_DIGITS = 1_000
_NOT_DIGITS = str.maketrans("", "", "+-.eE")


@dataclass(frozen=True, slots=True)
class Entry:
    """One borrowing airlock: its space, its id, the tools lent to it, the hash of the lending's secret."""

    space: str
    airlock: str
    tools: tuple[str, ...]
    """In the lending's order; empty lends no tool."""
    secret_sha256: str
    """The lowercase hex SHA-256 of the lending's secret."""


@dataclass(frozen=True, slots=True)
class Lent:
    """The borrowing airlocks, in the file's order."""

    to: tuple[Entry, ...] = ()

    def holder_of(self, secret: str | None) -> Entry | None:
        """The entry whose hash is this secret's; None unless the text is a secret and exactly one entry holds its
        hash."""
        # The shape first, so that nothing but 43 characters of the alphabet is ever hashed: a letter beyond ASCII
        # would be hashed as ?, and two texts would share one hash.
        if not is_secret(secret):
            return None
        hashed = sha256_hex(secret).encode("ascii")
        holder, holders = None, 0
        # Every entry compared in constant time, a match or not: how long the answer takes tells a guess nothing of
        # which entry, or how much of a hash, it came near.
        for entry in self.to:
            if hmac.compare_digest(hashed, entry.secret_sha256.encode("ascii", "replace")):
                holder, holders = entry, holders + 1
        # parse refuses a hash in two entries; a Lent built otherwise answers neither of two holders.
        return holder if holders == 1 else None

    def lent_to(self, airlock: str | None) -> Entry | None:
        """The entry of that borrowing airlock; None for None and for an airlock nothing is lent to."""
        return next((entry for entry in self.to if entry.airlock == airlock), None)


NOTHING: Final = Lent()
"""What a version lends that lends nothing, or whose file is not the controller's."""


def read(directory: str | os.PathLike[str] | None) -> Lent:
    """The file of that directory, a ``str`` or a path; :data:`NOTHING` for anything else, for a blank directory, for
    a path that names the working directory and for any file :func:`parse` refuses. Never raises."""
    text = read_text(directory, FILE)
    return NOTHING if text is None else parse(text)


def read_text(directory: str | os.PathLike[str] | None, name: str) -> str | None:
    """The text of the file of that name in that directory, a ``str`` or a path, as both readers of the version's
    lending directory read it (this module's and :mod:`aisolate_runtime.borrowed`); None for any other directory, for
    a blank one, for a path that names the working directory and for a file that cannot be read. Never raises."""
    if isinstance(directory, os.PathLike):
        try:
            directory = os.fspath(directory)
        except Exception:  # noqa: BLE001 - a path-like's own __fspath__ may raise anything, and read never raises
            return None
        # pathlib reads Path("") as Path("."), so an empty path would lead to the working directory as a blank str does
        if directory == os.curdir:
            return None
    # A blank directory would resolve the file against the pod's working directory. strip() takes a few characters for
    # white space that Java's isBlank does not (a no-break space), so it errs toward lending nothing.
    if not isinstance(directory, str) or not directory.strip():
        return None
    try:
        # Bytes decoded strictly, as Java's Files.readString: no newline translated, no byte replaced, and a
        # byte-order mark kept, which parse then refuses as Jackson does
        return Path(directory, name).read_bytes().decode("utf-8")
    except (OSError, ValueError):
        # Absent, unreadable, a directory, not UTF-8, or a path with a NUL: a file the pod cannot read lends nothing.
        # The exception is dropped, not logged, so that no part of the file reaches a line.
        return None


def parse(text: str | None) -> Lent:
    """The file's text; :data:`NOTHING` unless it is the controller's: one JSON object whose ``to`` is an array of
    entries, each with ``space`` and ``airlock`` strings that are not empty, ``tools`` an array of strings and
    ``secretSha256`` 64 characters of ``0-9a-f``, no airlock and no hash in two entries. A member it does not know is
    ignored, so a newer controller's file still reads. Never raises."""
    if not isinstance(text, str):
        return NOTHING
    try:
        file = strict_json(text)
    except (ValueError, RecursionError):
        # Not JSON, not one value, or nested past the interpreter's depth: dropped, not logged, as in read
        return NOTHING
    if not isinstance(file, dict) or not isinstance(file.get("to"), list):
        return NOTHING
    entries: list[Entry] = []
    airlocks: set[str] = set()
    hashes: set[str] = set()
    for item in file["to"]:
        entry = _entry_of(item)
        # Whole or nothing: an entry kept from a file that is not the controller's would be believed. One entry an
        # airlock and one a hash, so that what an airlock is lent, and who holds a secret, never depends on which
        # entry is read.
        if entry is None or entry.airlock in airlocks or entry.secret_sha256 in hashes:
            return NOTHING
        airlocks.add(entry.airlock)
        hashes.add(entry.secret_sha256)
        entries.append(entry)
    return Lent(tuple(entries))


def strict_json(text: str) -> Any:
    """The text's one JSON value, read as the Java readers read the files of the version's lending directory (with
    ``Lent``'s one JSON reader, which ``Borrowed`` shares): :func:`parse` and :func:`aisolate_runtime.borrowed.parse`
    both call it. Raises ValueError for a text it refuses, RecursionError for one nested past the interpreter's
    depth."""
    # Refused as the Java reader refuses them, at any depth, though json.loads would read them: a member written twice,
    # NaN and Infinity, and a number of more than 1,000 digits. A second value after the object json.loads refuses by
    # itself, and read_text refuses text that is not UTF-8. Two of Jackson's limits are not held: nesting deeper than
    # its 500 levels (json.loads reads to the interpreter's own depth, past which nothing is lent) and a member name of
    # more than 50,000 UTF-16 units. Only the writer of the version's Secret can write either, and that writer can lend
    # anything with a valid file.
    return json.loads(text, object_pairs_hook=_once, parse_constant=_no_constant, parse_int=_int, parse_float=_float)


def is_secret(text: Any) -> bool:
    """Whether the text is 43 characters of ``A-Z a-z 0-9 - _``."""
    return isinstance(text, str) and _SECRET.fullmatch(text) is not None


def sha256_hex(secret: str) -> str:
    """Lowercase hex SHA-256 of the text's ASCII bytes, each character ASCII lacks as ``?``, as Java's
    ``getBytes(US_ASCII)`` gives them: what :meth:`Lent.holder_of` hashes is a secret, which has none."""
    return hashlib.sha256(secret.encode("ascii", "replace")).hexdigest()


def _entry_of(item: Any) -> Entry | None:
    """The entry the item is, or None unless it is one as the controller writes it."""
    if not isinstance(item, dict):
        return None
    space, airlock, tools, hashed = item.get("space"), item.get("airlock"), item.get("tools"), item.get("secretSha256")
    if (not _is_non_empty_string(space) or not _is_non_empty_string(airlock) or not isinstance(tools, list)
            or not isinstance(hashed, str) or _SHA256_HEX.fullmatch(hashed) is None):
        return None
    # A JSON string alone: the number 7 is not the tool "7"
    if not all(isinstance(tool, str) for tool in tools):
        return None
    return Entry(space, airlock, tuple(tools), hashed)


def _is_non_empty_string(value: Any) -> bool:
    """The empty string exactly, never strip(): what white space is differs in the Java reader."""
    return isinstance(value, str) and value != ""


def _once(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    """An object whose every member is written once, as Jackson's ``STRICT_DUPLICATE_DETECTION`` reads it: json.loads
    would believe the last value."""
    members = dict(pairs)
    if len(members) != len(pairs):
        raise ValueError("a member written twice")
    return members


def _no_constant(constant: str) -> Any:
    raise ValueError(f"{constant} is no JSON value")


def _digits(number: str) -> str:
    if len(number.translate(_NOT_DIGITS)) > _MAX_NUMBER_DIGITS:
        raise ValueError("a number longer than Jackson reads")
    return number


# Each number converted, never kept as its text: a str would pass for a tool's name.
def _int(number: str) -> int:
    return int(_digits(number))


def _float(number: str) -> float:
    return float(_digits(number))
