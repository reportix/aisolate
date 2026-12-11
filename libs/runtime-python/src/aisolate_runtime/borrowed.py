"""What a chat version's airlock borrows, as its pod reads it from borrowed.json at each exchange (Java: libs/config
``Borrowed``).

The controller writes the file into the version's lending Secret beside lent.json, and the kubelet swaps it under the
running pod when a lending to the airlock is made, moved or withdrawn: so it is read at each exchange and never cached.
It holds each lending's secret, which the pod sends to the lending pod's address alone, and each lending version's kind,
an airlock or a connector, which the pod takes from this file and never from what a lender answers. The file is the
controller's or it lends nothing: no entry of a text the controller did not write is believed, whatever the other
entries hold. Above all an entry whose url is not the address its own fields give is no entry the controller wrote, and
the person's token would go wherever it named."""

from __future__ import annotations

import os
import re
from dataclasses import dataclass, field
from typing import Any, Final

from aisolate_runtime import config, lent

FILE: Final = "borrowed.json"
"""The file's name in the version's lending directory (``AISOLATE_LENDING_DIR``)."""

AIRLOCK: Final = "airlock"
"""The kind of a lending version that is a chat version's airlock."""

CONNECTOR: Final = "connector"
"""The kind of a lending version that is a connector, which relays to an outside tool server."""

# Every kind the controller writes, and so the only ones read
_KINDS: Final = frozenset((AIRLOCK, CONNECTOR))

# The port of every chat version's airlock pod that serves its lending entry, and nothing else.
_LENDING_PORT = 8082


@dataclass(frozen=True, slots=True)
class Entry:
    """One lending to this airlock: the lending version, its kind, its entry's address, the secret, the tools."""

    space: str
    """The lending airlock's space."""
    airlock: str
    """The lending airlock's id."""
    version: str
    """The label of the lending version, whose airlock pod answers."""
    kind: str
    """:data:`AIRLOCK` or :data:`CONNECTOR`: what the lending version is, as the controller wrote it from that version's
    document. The pod takes it from here alone, never from what the lender answers."""
    url: str
    """:func:`address` of the space, the airlock and the version."""
    secret: str = field(repr=False)
    """The text the pod sends in ``AIsolate-Lending``; left out of the repr, so that an entry logged or in an exception's
    message does not carry it."""
    tools: tuple[str, ...]
    """Those lent, in the file's order; empty lends no tool."""

    @property
    def connector(self) -> bool:
        """Whether the lending version is a connector."""
        return self.kind == CONNECTOR


@dataclass(frozen=True, slots=True)
class Borrowed:
    """The lendings to this airlock, in the file's order."""

    lendings: tuple[Entry, ...] = ()

    def lending(self, airlock: str | None) -> Entry | None:
        """The entry of that lending airlock; None for None and an airlock that lends this one nothing."""
        return next((entry for entry in self.lendings if entry.airlock == airlock), None)


NOTHING: Final = Borrowed()
"""What an airlock borrows that borrows nothing, or whose file is not the controller's."""


def read(directory: str | os.PathLike[str] | None) -> Borrowed:
    """The file of that directory, a ``str`` or a path; :data:`NOTHING` for anything else, for a blank directory, for
    a path that names the working directory and for any file :func:`parse` refuses. Never raises."""
    # Read as lent.json is read, from the same directory: what is unreadable is dropped, not logged, so that no part
    # of the file, a secret among it, reaches a line
    text = lent.read_text(directory, FILE)
    return NOTHING if text is None else parse(text)


def parse(text: str | None) -> Borrowed:
    """The file's text; :data:`NOTHING` unless it is the controller's: one JSON object whose ``from`` is an array of
    entries, each with ``space`` and ``airlock`` ids (``config.SLUG``), ``version`` a version's label
    (``config.VERSION_LABEL``), ``kind`` exactly :data:`AIRLOCK` or :data:`CONNECTOR`, ``url`` exactly the
    :func:`address` of the space, the airlock and the version, ``secret`` a secret
    (:func:`aisolate_runtime.lent.is_secret`) and ``tools`` an array of strings that are not empty, no airlock in two
    entries. It is read as :func:`aisolate_runtime.lent.parse` reads lent.json. A member it does not know is ignored,
    so a newer controller's file still reads. Never raises, never logs."""
    if not isinstance(text, str):
        return NOTHING
    try:
        file = lent.strict_json(text)
    except (ValueError, RecursionError):
        # Not JSON, not one value, or nested past the interpreter's depth: dropped, not logged, as in read
        return NOTHING
    if not isinstance(file, dict) or not isinstance(file.get("from"), list):
        return NOTHING
    entries: list[Entry] = []
    airlocks: set[str] = set()
    for item in file["from"]:
        entry = _entry_of(item)
        # Whole or nothing: an entry kept from a file that is not the controller's would be believed. One entry an
        # airlock, so that where a borrowed tool's call goes, and with which secret, never depends on which entry is
        # read.
        if entry is None or entry.airlock in airlocks:
            return NOTHING
        airlocks.add(entry.airlock)
        entries.append(entry)
    return Borrowed(tuple(entries))


def address(space: str, airlock: str, version: str) -> str:
    """``http://<space>-<airlock>-<version>-airlock:8082/lending/mcp``: the lending version's airlock pod, by the name
    of its Service, on its lending port, at its lending entry. Java's ``Borrowed.address``, which the controller writes
    as each entry's url."""
    return f"http://{space}-{airlock}-{version}-airlock:{_LENDING_PORT}/lending/mcp"


def _entry_of(item: Any) -> Entry | None:
    """The entry the item is, or None unless it is one as the controller writes it."""
    if not isinstance(item, dict):
        return None
    space, airlock, version = item.get("space"), item.get("airlock"), item.get("version")
    # The ids and the label first: the address is made of them, and a dot or a slash in one would make it, and so a url
    # equal to it, name another host
    if (not _matches(space, config.SLUG) or not _matches(airlock, config.SLUG)
            or not _matches(version, config.VERSION_LABEL)):
        return None
    kind, url, secret, tools = item.get("kind"), item.get("url"), item.get("secret"), item.get("tools")
    # The kind exactly, in its case and never stripped: it is the controller's word on what lends, and a file without
    # it, written before it was, tells nothing of the lender. A string before the set is asked: an array or an object
    # in its place is unhashable, and the reader never raises
    if not isinstance(kind, str) or kind not in _KINDS:
        return None
    # JSON strings alone: a number of 43 digits is no secret
    if (not isinstance(url, str) or url != address(space, airlock, version) or not lent.is_secret(secret)
            or not isinstance(tools, list)):
        return None
    # The empty string exactly, never strip(): what white space is differs in the Java reader
    if not all(isinstance(tool, str) and tool != "" for tool in tools):
        return None
    return Entry(space, airlock, version, kind, url, secret, tuple(tools))


def _matches(value: Any, pattern: re.Pattern[str]) -> bool:
    """A string the pattern takes whole (fullmatch, as Java's matches() takes it)."""
    return isinstance(value, str) and pattern.fullmatch(value) is not None
