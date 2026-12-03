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


@pytest.mark.parametrize("read", [jsonw.read_request, jsonw.read_answer], ids=["request", "answer"])
def test_given_a_document_nested_far_past_the_limit_when_read_then_refused_at_its_501st_level(read) -> None:
    # Arrange: a million levels, closed, so that only the depth is wrong
    document = b'{"x":' + b"[" * 1_000_000 + b"]" * 1_000_000 + b"}"

    # Act
    started = time.monotonic()
    with pytest.raises(ValueError, match="nested deeper"):
        read(document)

    # Assert: refused where the 501st level opens, not after reading the rest
    assert time.monotonic() - started < 0.5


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


def _taken(read, document: bytes) -> bool:
    try:
        read(document)
        return True
    except ValueError:
        return False
