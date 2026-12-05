import codecs
import logging
from collections.abc import Callable
from pathlib import Path

import pytest

from aisolate_runtime import lent

SECRET = "bGVuZGluZyBjb25mb3JtYW5jZSBzZWNyZXQgbm8uIDE"
"""lent-file.json's secret for workforce-cost: the base64url of the text ``lending conformance secret no. 1``, no
credential."""

SECRET_SHA256 = "da966880baf30464701ba6875687dd774c46a35183c5179db034eca508f22830"
"""Its SHA-256 as lent-file.json's file holds it, computed apart from both readers."""


def _lent_file(space: str, airlock: str) -> str:
    """The controller's file lending one tool to that airlock under SECRET's hash."""
    return ('{"to":[{"space":"' + space + '","airlock":"' + airlock + '","tools":["read_records"],"secretSha256":"'
            + SECRET_SHA256 + '"}]}')


def _beside_to(value: str) -> str:
    """:func:`_lent_file` for workforce-cost with ``"v"`` beside ``to``, a member the reader does not know."""
    return '{"v":' + value + "," + _lent_file("planning", "workforce-cost")[1:]


@pytest.mark.parametrize("directory", [None, "", " ", "\t"], ids=["none", "empty", "a space", "a tab"])
def test_given_a_directory_that_is_none_or_blank_when_read_then_nothing(
        tmp_path: Path, monkeypatch: pytest.MonkeyPatch, directory: str | None) -> None:
    # Arrange: a lending file wherever a blank directory leads from the working directory, which is no file the
    # controller wrote, so that only a reader that refuses the directory itself answers nothing
    for where in (tmp_path, tmp_path / (directory or "")):
        where.mkdir(exist_ok=True)
        (where / lent.FILE).write_text(_lent_file("planning", "workforce-cost"))
    monkeypatch.chdir(tmp_path)

    # Act
    read = lent.read(directory)

    # Assert
    assert read == lent.NOTHING


def _not_utf8(file: Path) -> None:
    # The controller's file but for a byte that is no UTF-8 in a member the reader does not know: a decoder that
    # replaced it would read a file that lends
    text = _beside_to('"?"')
    data = bytearray(text.encode("ascii"))
    data[text.index("?")] = 0xFF
    file.write_bytes(bytes(data))


def _byte_order_mark(file: Path) -> None:
    # The controller's file after a byte-order mark, which no controller writes: a decoder that dropped it
    # (utf-8-sig) would read a file that lends
    file.write_bytes(codecs.BOM_UTF8 + _lent_file("planning", "workforce-cost").encode())


@pytest.mark.parametrize("place", [Path.mkdir, _not_utf8, _byte_order_mark],
                         ids=["a directory in the file's place", "bytes that are not UTF-8", "a byte-order mark"])
def test_given_a_file_that_cannot_be_read_when_read_then_nothing(
        tmp_path: Path, caplog: pytest.LogCaptureFixture, place: Callable[[Path], None]) -> None:
    # Arrange
    place(tmp_path / lent.FILE)
    caplog.set_level(logging.DEBUG)

    # Act
    read = lent.read(str(tmp_path))

    # Assert: what the reader dropped reaches no line either
    assert read == lent.NOTHING
    assert caplog.records == []


def test_given_a_file_replaced_when_read_again_then_the_new_file(tmp_path: Path) -> None:
    # Arrange: the kubelet swaps a Secret's files under the running pods, so a lending moved to another airlock must
    # be read at the next request, with no restart
    file = tmp_path / lent.FILE
    file.write_text(_lent_file("planning", "workforce-cost"))
    before = lent.read(str(tmp_path))
    file.write_text(_lent_file("finance", "budget-view"))

    # Act
    after = lent.read(str(tmp_path))

    # Assert
    assert before.holder_of(SECRET) == lent.Entry("planning", "workforce-cost", ("read_records",), SECRET_SHA256)
    assert after.holder_of(SECRET) == lent.Entry("finance", "budget-view", ("read_records",), SECRET_SHA256)


@pytest.mark.parametrize(
    "text",
    [
        None,
        "{" * (1 << 20),
        "[" * (1 << 20),
        '{"to":[{"space":"planning","airlock":"workforce-cost","tools":[],"secretSha256":"\ud800"}]}',
        '{"to":null}',
    ],
    ids=["none", "1 MiB of {", "1 MiB of [, past the interpreter's depth", "a lone surrogate", "to null"],
)
def test_given_any_text_when_parsed_then_it_never_raises(text: str | None, caplog: pytest.LogCaptureFixture) -> None:
    # Arrange: both pods read the file at each request, and a raise there would answer something other than the
    # entry's one 404
    caplog.set_level(logging.DEBUG)

    # Act
    parsed = lent.parse(text)

    # Assert
    assert parsed == lent.NOTHING
    assert caplog.records == []


@pytest.mark.parametrize(
    ("value", "lends"),
    [
        ("-Infinity", False),
        ('{"a":1,"a":2}', False),
        ("1" + "0" * 999, True),
        ("-1" + "0" * 999, True),
        ("1" + "0" * 1000, False),
        ("1." + "0" * 999, True),
        ("1." + "0" * 1000, False),
        ("1e" + "0" * 998 + "1", True),
        ("1e" + "0" * 999 + "1", False),
    ],
    ids=[
        "-Infinity",
        "an object with a member written twice",
        "a whole number of 1,000 digits",
        "a negative one of 1,000 digits, the sign no digit",
        "a whole number of 1,001 digits",
        "1,000 digits with a fraction",
        "1,001 digits with a fraction",
        "1,000 digits with an exponent",
        "1,001 digits with an exponent",
    ],
)
def test_given_a_value_beside_to_when_parsed_then_the_file_lends_only_where_javas_reader_takes_it(
        value: str, lends: bool) -> None:
    # Arrange: as Lent's Jackson reader answers each, measured: no NaN or Infinity of either sign, no member written
    # twice at any depth, and a number's digits, of its integer, its fraction and its exponent together, 1,000 at
    # most, its sign, dot and e not counted. json.loads reads every one of them unless told not to
    text = _beside_to(value)

    # Act
    holder = lent.parse(text).holder_of(SECRET)

    # Assert
    assert (holder is not None) is lends


_FORTY_TWO = SECRET[:42]


@pytest.mark.parametrize(
    ("text", "secret"),
    [
        (SECRET, True),
        ("bGVuZGluZyBjb25mb3JtYW5jZSBzZWNyZXQgbm8uIDI", True),
        (_FORTY_TWO, False),
        (SECRET + "A", False),
        (SECRET + "=", False),
        (_FORTY_TWO + "+", False),
        (_FORTY_TWO + "/", False),
        (_FORTY_TWO + " ", False),
        (_FORTY_TWO + "\n", False),
        (SECRET + "\n", False),
        (_FORTY_TWO + "é", False),
        (_FORTY_TWO + "٣", False),
        ("", False),
        (None, False),
    ],
    ids=[
        "workforce-cost's secret",
        "budget-view's secret",
        "42 characters",
        "44 characters",
        "padding",
        "a + of the standard alphabet",
        "a / of the standard alphabet",
        "a space",
        "a line break",
        "a line break after the 43 characters",
        "a letter beyond ASCII",
        "a digit beyond ASCII",
        "empty",
        "none",
    ],
)
def test_given_a_text_when_checked_as_a_secret_then_only_forty_three_base64url_characters_pass(
        text: str | None, secret: bool) -> None:
    # Arrange: a +, a /, a space, a line break and a letter or a digit beyond ASCII each stand in place of the last
    # character, so that the length alone decides none of them. A line break after the 43 is what a pattern ending in
    # $ takes, and a digit beyond ASCII what \d, \w and isalnum() take: the class is explicit and taken whole

    # Act
    is_secret = lent.is_secret(text)

    # Assert
    assert is_secret is secret


def test_given_two_entries_holding_one_hash_when_its_secret_is_asked_then_neither() -> None:
    # Arrange: parse never gives two such entries, but holder_of answers one holder or none on its own, whatever Lent
    # it is asked of
    two = lent.Lent((
        lent.Entry("planning", "workforce-cost", ("read_records",), SECRET_SHA256),
        lent.Entry("finance", "budget-view", ("read_records",), SECRET_SHA256),
    ))

    # Act
    holder = two.holder_of(SECRET)

    # Assert
    assert holder is None


def test_given_a_secrets_hash_when_computed_then_the_controllers_own() -> None:
    # Arrange: the controller writes LendingSecrets.sha256Hex, which is Java's Lent.sha256Hex, into the file

    # Act
    digest = lent.sha256_hex(SECRET)

    # Assert
    assert digest == SECRET_SHA256


@pytest.mark.parametrize(
    ("airlock", "space"),
    [("workforce-cost", "planning"), ("budget-view", "finance"), ("hr", None), ("Workforce-Cost", None), (None, None)],
    ids=["one lent to", "another lent to", "one nothing is lent to", "one in another case", "none"],
)
def test_given_a_borrowing_airlock_when_its_entry_is_asked_then_its_own_or_none(
        airlock: str | None, space: str | None) -> None:
    # Arrange: what the MCP server reads for a call marked as lent to that airlock
    lending = lent.Lent((
        lent.Entry("planning", "workforce-cost", ("read_records",), SECRET_SHA256),
        lent.Entry("finance", "budget-view", (), "0" * 64),
    ))

    # Act
    entry = lending.lent_to(airlock)

    # Assert
    assert (None if entry is None else entry.space) == space
