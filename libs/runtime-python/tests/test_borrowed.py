import dataclasses
import logging
import re
from collections.abc import Callable
from pathlib import Path

import pytest

from aisolate_runtime import borrowed

SECRET = "Ym9ycm93aW5nIGNvbmZvcm1hbmNlIHNlY3JldCAjMDE"
"""borrowed-file.json's secret for hr-contracts: the base64url of the text ``borrowing conformance secret #01``, no
credential."""

_LIKE_A_SECRET = re.compile("[A-Za-z0-9_-]{43}")
"""What a secret looks like wherever it is: 43 characters of the base64url alphabet in a row."""

_HR_CONTRACTS = borrowed.Entry("hr-acme", "hr-contracts", "v2", borrowed.AIRLOCK,
                               "http://hr-acme-hr-contracts-v2-airlock:8082/lending/mcp", SECRET,
                               ("read_headcount", "read_salaries"))


def _borrowed_file(version: str, kind: str = borrowed.AIRLOCK) -> str:
    """The controller's file lending hr-contracts' two tools from that version, of that kind, under SECRET."""
    return ('{"from":[{"space":"hr-acme","airlock":"hr-contracts","version":"' + version + '","kind":"' + kind
            + '","url":"http://hr-acme-hr-contracts-' + version + '-airlock:8082/lending/mcp","secret":"' + SECRET
            + '","tools":["read_headcount","read_salaries"]}]}')


def test_given_an_entry_when_printed_then_its_kind_and_no_secret() -> None:
    # Arrange: an entry may land in a log line or an exception's message, and the secret goes in the AIsolate-Lending
    # header alone; hr-contracts lent by a connector, so that its kind is a word no other field of the entry holds
    connector = dataclasses.replace(_HR_CONTRACTS, kind=borrowed.CONNECTOR)
    lending = borrowed.Borrowed((connector,))

    # Act
    entry = repr(connector)
    whole = repr(lending)

    # Assert: nor any part long enough to be one; the rest stays, so a line still tells which lending it is and what
    # lends it
    for printed in (entry, whole, str(connector), str(lending)):
        assert SECRET not in printed
        assert _LIKE_A_SECRET.search(printed) is None
    assert all(part in entry
               for part in ("hr-acme", "hr-contracts", "v2", "kind='connector'", connector.url, "read_salaries"))
    assert entry in whole


@pytest.mark.parametrize(("kind", "connector"), [(borrowed.AIRLOCK, False), (borrowed.CONNECTOR, True)],
                         ids=["an airlock", "a connector"])
def test_given_an_entry_of_each_kind_when_parsed_then_connector_tells_them(kind: str, connector: bool) -> None:
    # Arrange: the controller's word on what lends, which the asking pod takes from this file alone and never from what
    # a lender answers
    text = _borrowed_file("v2", kind)

    # Act
    entry = borrowed.parse(text).lending("hr-contracts")

    # Assert
    assert entry is not None
    assert entry.kind == kind
    assert entry.connector is connector


def _not_utf8(file: Path) -> None:
    # The controller's file but for a byte that is no UTF-8 in a member the reader does not know: a decoder that
    # replaced it would read a file that lends
    text = '{"v":"?",' + _borrowed_file("v2")[1:]
    data = bytearray(text.encode("ascii"))
    data[text.index("?")] = 0xFF
    file.write_bytes(bytes(data))


@pytest.mark.parametrize("place", [Path.mkdir, _not_utf8],
                         ids=["a directory in the file's place", "bytes that are not UTF-8"])
def test_given_a_directory_when_the_file_is_unreadable_then_nothing_is_lent(
        tmp_path: Path, caplog: pytest.LogCaptureFixture, place: Callable[[Path], None]) -> None:
    # Arrange
    place(tmp_path / borrowed.FILE)
    caplog.set_level(logging.DEBUG)

    # Act
    read = borrowed.read(str(tmp_path))

    # Assert: what the reader dropped reaches no line either
    assert read == borrowed.NOTHING
    assert caplog.records == []


@pytest.mark.parametrize("directory", [None, "", " ", "\t", Path("")],
                         ids=["none", "empty", "a space", "a tab", "an empty path"])
def test_given_a_directory_that_is_none_or_blank_when_read_then_nothing(
        tmp_path: Path, monkeypatch: pytest.MonkeyPatch, directory: str | Path | None) -> None:
    # Arrange: the controller's file in the working directory, where a blank directory leads, which is no file the
    # controller wrote
    (tmp_path / borrowed.FILE).write_text(_borrowed_file("v2"))
    monkeypatch.chdir(tmp_path)

    # Act
    read = borrowed.read(directory)

    # Assert
    assert read == borrowed.NOTHING


def test_given_a_file_replaced_when_read_again_then_the_new_file(tmp_path: Path) -> None:
    # Arrange: the kubelet swaps a Secret's files under the running pod, so a lending moved to another version must be
    # read at the next exchange, with no restart
    file = tmp_path / borrowed.FILE
    file.write_text(_borrowed_file("v2"))
    before = borrowed.read(tmp_path)
    file.write_text(_borrowed_file("v3"))

    # Act
    after = borrowed.read(tmp_path)

    # Assert
    assert before.lending("hr-contracts") == _HR_CONTRACTS
    entry = after.lending("hr-contracts")
    assert entry is not None
    assert entry.url == "http://hr-acme-hr-contracts-v3-airlock:8082/lending/mcp"


@pytest.mark.parametrize(
    "text",
    [
        None,
        "{" * (1 << 20),
        "[" * (1 << 20),
        _borrowed_file("v2").replace('"space":"hr-acme"', '"space":"\\ud800"'),
        '{"from":null}',
        _borrowed_file("v2").encode(),
    ],
    ids=["none", "1 MiB of {", "1 MiB of [, past the interpreter's depth", "a lone surrogate in a space", "from null",
         "the controller's file as bytes, which json.loads would decode"],
)
def test_given_any_text_when_parsed_then_it_never_raises(
        text: str | bytes | None, caplog: pytest.LogCaptureFixture) -> None:
    # Arrange: the pod reads the file at each exchange, and a raise there would fail the exchange for a file that
    # should lend nothing
    caplog.set_level(logging.DEBUG)

    # Act
    parsed = borrowed.parse(text)

    # Assert
    assert parsed == borrowed.NOTHING
    assert caplog.records == []


@pytest.mark.parametrize(
    ("airlock", "space"),
    [("hr-contracts", "hr-acme"), ("budget", "finance"), ("planning", None), ("HR-Contracts", None), (None, None)],
    ids=["one that lends", "another that lends", "one that lends nothing", "one in another case", "none"],
)
def test_given_a_lending_airlock_when_its_entry_is_asked_then_its_own_or_none(
        airlock: str | None, space: str | None) -> None:
    # Arrange: what the pod reads for a borrowed tool of that airlock
    lendings = borrowed.Borrowed((
        borrowed.Entry("finance", "budget", "v3", borrowed.AIRLOCK, "http://finance-budget-v3-airlock:8082/lending/mcp",
                       SECRET, ()),
        _HR_CONTRACTS,
    ))

    # Act
    entry = lendings.lending(airlock)

    # Assert
    assert (None if entry is None else entry.space) == space


def test_given_the_controllers_address_when_addressed_then_it_is_the_pods_name() -> None:
    # Arrange: the lending version's airlock pod, on its lending port, at its lending entry

    # Act
    address = borrowed.address("hr-acme", "hr-contracts", "v2")

    # Assert
    assert address == "http://hr-acme-hr-contracts-v2-airlock:8082/lending/mcp"
