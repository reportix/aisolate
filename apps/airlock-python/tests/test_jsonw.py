import time

import pytest

from aisolate_airlock import jsonw


# Each expected text is Java's Double.toString of the value (JDK 25), what the Java airlock's tool_call and audit
# line carry for a model's argument.
@pytest.mark.parametrize(
    ("value", "java"),
    [(1e7, "1.0E7"), (-1e7, "-1.0E7"), (12345678.9, "1.23456789E7"), (9999999.999, "9999999.999"), (0.001, "0.001"),
     (9.99e-4, "9.99E-4"), (0.0001, "1.0E-4"), (-1.5e-4, "-1.5E-4"), (1e16, "1.0E16"), (1e22, "1.0E22"),
     (5e-324, "4.9E-324"), (0.1, "0.1"), (100.0, "100.0"), (-0.0, "-0.0"), (0.0, "0.0")],
)
def test_given_a_double_when_dumped_then_as_java_double_to_string(value: float, java: str) -> None:
    # Arrange
    arguments = {"limit": value}

    # Act
    text = jsonw.dumps(arguments)

    # Assert
    assert text == '{"limit":' + java + "}"


# What Java's BodyHandlers.ofString made of each byte string (JDK 25, measured over a local HTTP exchange).
@pytest.mark.parametrize(("data", "java"), [
    ("ff", "�"), ("feff", "��"), ("e282", "�"), ("e28241", "�A"), ("eda080", "�"),
    ("f09f", "�"), ("c080", "��"), ("f4908080", "�" * 4), ("efbbbf41", "﻿A"),
    ("e08080", "�" * 3), ("f888808080", "�" * 5), ("eda041", "�A"), ("eda0", "�")])
def test_given_bytes_that_are_no_utf8_when_decoded_as_java_then_its_replacements(data: str, java: str) -> None:
    # Act
    text = jsonw.java_text(bytes.fromhex(data))

    # Assert
    assert text == java


# A megabyte each, built to make a reader slow: the first held round 1's token scanner past a minute.
SLOW = {
    "escaped-quotes-never-closed": b'{"message":"x","k":"' + b'\\"' * 500_000,
    "lists": b"[" * 1_000_000,
    "objects": b'{"a":' * 200_000,
    "a-number": b'{"message":"x","k":' + b"1" * 1_000_000 + b"}",
    "a-name": b'{"message":"x","' + b"a" * 1_000_000 + b'":1}',
    "backslashes-never-closed": b'{"message":"x","k":"' + b"\\" * 1_000_000,
}


@pytest.mark.parametrize("read", [jsonw.read_request, jsonw.read_answer], ids=["request", "answer"])
@pytest.mark.parametrize("body", SLOW.values(), ids=SLOW.keys())
def test_given_a_megabyte_built_to_be_slow_when_read_then_refused_well_within_a_second(read, body) -> None:
    # Act
    started = time.monotonic()
    with pytest.raises(ValueError):
        read(body)

    # Assert: measured at 3 ms at most; the bound is generous so that a loaded machine passes
    assert time.monotonic() - started < 1.0


# A megabyte each that a reader takes: the C parser's work and one walk over what it gave.
ORDINARY = {
    "one-long-message": b'{"message":"' + b"a" * 1_000_000 + b'"}',
    "many-short-ignored-keys": b'{"message":"hi",' + b",".join(b'"k%d":%d' % (n, n) for n in range(80_000)) + b"}",
}


@pytest.mark.parametrize("read", [jsonw.read_request, jsonw.read_answer], ids=["request", "answer"])
@pytest.mark.parametrize("body", ORDINARY.values(), ids=ORDINARY.keys())
def test_given_an_ordinary_megabyte_when_read_then_within_a_small_multiple_of_the_parser_alone(read, body) -> None:
    # Act
    started = time.monotonic()
    read(body)

    # Assert: measured at 1 to 6 times a bare json.loads (0.1 s at most); the bound is generous
    assert time.monotonic() - started < 2.0


def test_given_501_levels_within_the_parsers_own_depth_when_read_then_refused_by_the_walk() -> None:
    # Arrange: the parser reads 501 levels; the reader's limit is 500
    request, answer = b'{"x":' + b"[" * 500 + b"]" * 500 + b"}", b'{"x":' + b"[" * 499 + b"]" * 499 + b"}"

    # Act / Assert
    with pytest.raises(ValueError, match="nested deeper"):
        jsonw.read_request(request)
    assert jsonw.read_answer(answer)["x"] is not None


# The units the limits count, at a lowered limit of 10, as measured on Jackson 3.3.0 with the same lowered limit.
@pytest.mark.parametrize(("text", "taken"), [
    ("a" * 10, True), ("a" * 11, False), ("\U0001F600" * 5, True), ("\U0001F600" * 6, False),
    ("é" * 10, True), ("é" * 11, False), ("\\u0061" * 10, True), ("\\u0061" * 11, False)])
def test_given_an_answers_string_or_name_when_read_then_counted_in_utf16_units(monkeypatch, text, taken) -> None:
    # Arrange
    monkeypatch.setattr(jsonw, "MAX_STRING", 10)
    monkeypatch.setattr(jsonw, "MAX_NAME", 10)
    as_value, as_name = f'{{"x":"{text}"}}'.encode(), f'{{"{text}":1}}'.encode()

    # Act
    read = [_taken(jsonw.read_answer, as_value), _taken(jsonw.read_answer, as_name)]

    # Assert
    assert read == [taken, taken]


@pytest.mark.parametrize(("name", "taken"), [
    ("a" * 10, True), ("a" * 11, False), ("é" * 5, True), ("é" * 6, False),
    ("\\u00e9" * 5, True), ("\\u00e9" * 6, False), ("\U0001F600" * 2 + "aa", True), ("\U0001F600" * 3, False)])
def test_given_a_requests_name_when_read_then_counted_in_utf8_bytes_decoded(monkeypatch, name, taken) -> None:
    # Arrange
    monkeypatch.setattr(jsonw, "MAX_NAME", 10)

    # Act
    read = _taken(jsonw.read_request, f'{{"message":"hi","{name}":1}}'.encode())

    # Assert
    assert read == taken


def test_given_a_long_string_under_a_key_the_request_ignores_when_read_then_taken_as_java_skips_it(monkeypatch) -> None:
    # Arrange: Jackson checks a string's length when it reads it, and it skips an ignored key's unread
    monkeypatch.setattr(jsonw, "MAX_STRING", 10)

    # Act
    request = jsonw.read_request(b'{"message":"hi","x":"' + b"a" * 11 + b'"}')

    # Assert
    assert request["x"] == "a" * 11


# What Jackson 3.3.0 did with each, on the Java airlock's request and in BackendConversations' answer (2026-12-04).
@pytest.mark.parametrize("read", [jsonw.read_request, jsonw.read_answer], ids=["request", "answer"])
@pytest.mark.parametrize(("name", "taken"), [("\\ud800", False), ("\\udc00", False), ("\\ud800a", False),
                                             ("\\ud83d\\ude00", True)], ids=["high", "low", "high-then-a", "a-pair"])
def test_given_a_name_with_a_surrogate_escape_when_read_then_refused_unless_it_is_a_pair(read, name, taken) -> None:
    # Act
    read_as_name = _taken(read, f'{{"message":"hi","{name}":1}}'.encode())
    read_as_value = _taken(read, f'{{"message":"hi","x":"{name}"}}'.encode())

    # Assert: a value keeps a lone surrogate, as Jackson's does
    assert (read_as_name, read_as_value) == (taken, True)


def _taken(read, document: bytes) -> bool:
    try:
        read(document)
        return True
    except ValueError:
        return False


def test_given_keys_outside_the_basic_plane_when_dumped_sorted_then_in_java_string_order() -> None:
    # Arrange: U+1F600 is D83D DE00 in UTF-16, below U+FFFF, and above it by code point: Java's order is the first
    value = {"\U0001F600": 1, "\uffff": 2, "a": 3}

    # Act
    text, at_depth = jsonw.dumps(value, sort_keys=True), jsonw.dumps([{"row": value}], sort_keys=True)

    # Assert
    assert text == '{"a":3,"\U0001F600":1,"\uffff":2}'
    assert at_depth == '[{"row":' + text + "}]"


# Jackson's UTF-8 generator, the JSON answer's writer on the Java airlock: a lone surrogate is its escape, upper-case
# as the request body's (utf8_body); the two halves of a pair, whichever strings brought them together, one character.
@pytest.mark.parametrize(("text", "written"), [
    ("Drei Monate – für Führungskräfte 📅", '"Drei Monate – für Führungskräfte 📅"'),
    ("a\ud800b", '"a\\uD800b"'), ("\udfff", '"\\uDFFF"'), ("\ud83d" + "\ude00", '"😀"'),
    ("\ude00\ud83d", '"\\uDE00\\uD83D"'), ("tab\there", '"tab\\there"')],
    ids=["beyond-ascii", "lone-high", "lone-low", "split-pair", "reversed-pair", "escape"])
def test_given_a_text_when_dumped_as_utf8_then_as_jackson_writes_it_to_bytes(text: str, written: str) -> None:
    # Act
    dumped = jsonw.dumps_utf8({"answer": text})

    # Assert: UTF-8 holds it whole
    assert dumped == '{"answer":' + written + "}"
    assert dumped.encode("utf-8").decode("utf-8") == dumped


@pytest.mark.parametrize(("value", "levels"), [
    pytest.param(1, 0, id="a scalar"), pytest.param({}, 1, id="an empty object"),
    pytest.param([], 1, id="an empty list"), pytest.param({"a": 1}, 1, id="an object"),
    pytest.param({"a": [{"a": 1}]}, 3, id="a list counted as an object is"),
    pytest.param({"a": 1, "b": {"c": [1, [2]]}, "d": {}}, 4, id="the deepest of several branches"),
])
def test_given_a_value_when_its_depth_is_measured_then_its_levels_as_jackson_counts_them(value, levels) -> None:
    # Act
    measured = jsonw.depth(value)

    # Assert
    assert measured == levels


def test_given_a_value_deeper_than_the_interpreter_recurses_when_its_depth_is_measured_then_measured() -> None:
    # Arrange: deeper than the interpreter's recursion limit, which a recursive walk would exhaust
    value: object = 1
    for _ in range(5_000):
        value = [value]

    # Act
    measured = jsonw.depth(value)

    # Assert
    assert measured == 5_000


def test_given_decimals_and_integers_when_read_keeping_decimals_then_each_decimal_its_source_text() -> None:
    # Arrange: a decimal no Decimal holds, which read_text refuses, and a name given twice
    text = '{"a":1e1000000000000000000,"b":[78000.00,41000],"c":1.5,"c":2}'

    # Act
    read = jsonw.read_text_keeping_decimals(text)

    # Assert: an integer still an int, and the name given twice its last value, as read_text keeps it
    assert isinstance(read["a"], jsonw.Number) and read["a"].text == "1e1000000000000000000"
    assert read["b"][0].text == "78000.00" and type(read["b"][1]) is int and read["b"][1] == 41000
    assert type(read["c"]) is int and read["c"] == 2


@pytest.mark.parametrize(("text", "taken"), [
    pytest.param('{"a":1,"a":1}', False, id="in the outermost object"),
    pytest.param('{"a":[{"b":{"c":1,"c":2}}]}', False, id="in a nested object"),
    pytest.param('[{"a":1},{"a":2}]', True, id="once in each of two objects"),
    pytest.param('{"a":{"a":1}}', True, id="once in an object and once in the one it holds"),
])
def test_given_a_name_when_read_keeping_decimals_with_names_once_then_refused_given_twice_in_one_object(text, taken):
    # Act, Assert: as Jackson's STRICT_DUPLICATE_DETECTION reads it
    if taken:
        assert jsonw.read_text_keeping_decimals(text, names_once=True) is not None
    else:
        with pytest.raises(ValueError):
            jsonw.read_text_keeping_decimals(text, names_once=True)


@pytest.mark.parametrize("text", [
    pytest.param('{"a":NaN}', id="NaN"), pytest.param('{"a":' + "1" * 1001 + "}", id="a number of 1001 digits"),
    pytest.param("[" * 501 + "]" * 501, id="501 levels"), pytest.param("{} {}", id="a second value"),
])
def test_given_a_text_read_text_refuses_when_read_keeping_decimals_then_refused_alike(text) -> None:
    # Act, Assert
    with pytest.raises(ValueError):
        jsonw.read_text_keeping_decimals(text)
