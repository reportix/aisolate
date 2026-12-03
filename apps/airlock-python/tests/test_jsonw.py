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


def test_given_keys_outside_the_basic_plane_when_dumped_sorted_then_in_java_string_order() -> None:
    # Arrange: U+1F600 is D83D DE00 in UTF-16, below U+FFFF, and above it by code point: Java's order is the first
    value = {"\U0001F600": 1, "\uffff": 2, "a": 3}

    # Act
    text, at_depth = jsonw.dumps(value, sort_keys=True), jsonw.dumps([{"row": value}], sort_keys=True)

    # Assert
    assert text == '{"a":3,"\U0001F600":1,"\uffff":2}'
    assert at_depth == '[{"row":' + text + "}]"
