"""``conformance/cases/rules/obligations-hash.json``: the fingerprint of the restrictions a governed query applied,
its canonical text and its hash. The file's hashes were taken of hand-written texts, not of either runtime's output,
so the code is held to the rule, not to itself."""

import datetime
import math
import uuid
from decimal import ROUND_DOWN, Decimal, localcontext
from typing import Any

import pytest
from conftest import case_file, ids

from aisolate_tool_server import rules

CASES = case_file("rules/obligations-hash.json")


def _obligations(written: dict[str, Any]) -> rules.Obligations:
    return rules.Obligations(
        written["all_rows"],
        tuple(rules.RowPredicate(row["column"], row["value"]) for row in written["rows"]),
        frozenset(written["hidden"]),
        frozenset(written["masked"]),
        written["min_group_size"],
        tuple(written["matched_rules"]),
    )


def _bound(value: Any) -> rules.Obligations:
    return rules.Obligations(False, (rules.RowPredicate("c", value),), frozenset(), frozenset(), None, ())


@pytest.mark.parametrize("case", CASES["cases"], ids=ids(CASES))
def test_given_obligations_when_fingerprinted_then_the_cases_text_and_hash(case: dict[str, Any]) -> None:
    # Arrange: read with decimals kept exact, so 2.50 reaches the code as the decimal it is
    obligations = _obligations(case["obligations"])
    expect = case["expect"]

    # Act
    canonical = rules.canonical_obligations(case["rule_version"], obligations)
    fingerprint = rules.obligations_hash(case["rule_version"], obligations)

    # Assert
    assert canonical == expect["canonical"]
    assert fingerprint == expect["obligations_hash"]


# The README's "Values no case can carry": each text is the one ObligationsHash writes for the value, measured, and
# for a Decimal NaN or infinity, which a BigDecimal cannot be, the float's.
@pytest.mark.parametrize(
    ("value", "written"),
    [
        pytest.param(2.5, "2.5", id="float"),
        pytest.param(2.0, "2", id="whole float"),
        pytest.param(1e20, "100000000000000000000", id="large float, plain"),
        pytest.param(1e-7, "0.0000001", id="small float, plain"),
        pytest.param(-0.0, "0", id="negative zero"),
        pytest.param(5e-324, "0." + "0" * 323 + "49", id="one-digit float, Java's two digits"),
        pytest.param(math.nan, '"NaN"', id="NaN"),
        pytest.param(math.inf, '"Infinity"', id="infinity"),
        pytest.param(-math.inf, '"-Infinity"', id="minus infinity"),
        pytest.param(Decimal("NaN"), '"NaN"', id="decimal NaN"),
        pytest.param(Decimal("-Infinity"), '"-Infinity"', id="decimal minus infinity"),
        pytest.param(Decimal("-0.00"), "0", id="decimal negative zero"),
        pytest.param(Decimal("1.234567890123456789012345678901234567890"), "1.23456789012345678901234567890123456789",
                     id="decimal past the context's 28 digits"),
        pytest.param(12345678901234567890123456789, "12345678901234567890123456789", id="big whole number"),
        pytest.param(uuid.UUID("123e4567-e89b-12d3-a456-426614174000"), '"123e4567-e89b-12d3-a456-426614174000"',
                     id="uuid"),
        pytest.param(datetime.date(2024, 1, 31), '"2024-01-31"', id="date"),
        pytest.param('"\\\b\t\n\f\r\x00\x0b', '"\\"\\\\\\b\\t\\n\\f\\r\\u0000\\u000B"', id="escapes"),
        pytest.param("a/b\x7f\u2028", '"a/b\x7f\u2028"', id="what Jackson leaves as it is"),
    ],
)
def test_given_a_value_no_case_carries_when_fingerprinted_then_written_as_java_writes_it(
    value: Any, written: str
) -> None:
    # Arrange
    obligations = _bound(value)

    # Act
    canonical = rules.canonical_obligations("rv", obligations)

    # Assert
    assert canonical == (
        '{"all_rows":false,"hidden":[],"masked":[],"min_group_size":null,"rows":[{"column":"c","value":' + written
        + '}],"rule_version":"rv"}'
    )


def test_given_a_lone_surrogate_when_fingerprinted_then_hashed_as_java_hashes_it() -> None:
    # Arrange: a token's JSON may escape half a surrogate pair; UTF-8 cannot hold it, and Java's getBytes writes "?"
    obligations = _bound("a\ud800b")

    # Act
    fingerprint = rules.obligations_hash("rv", obligations)

    # Assert: ObligationsHash.of for the same obligations
    assert fingerprint == "2b3b2a2518c05278ee2a889373567d1eadf6f856c84139e23f3ae15087113aab"


def test_given_bytes_when_fingerprinted_then_their_lower_case_hex_as_java_writes_them() -> None:
    # Arrange: a bytea column's value, as the identity join's driver returns it; str() would write b'...', and Java's
    # toString of a byte[] its identity, which changes from call to call
    obligations = _bound(bytes([0x00, 0xFF, 0x10, 0xAB]))

    # Act
    canonical = rules.canonical_obligations("rv", obligations)
    fingerprint = rules.obligations_hash("rv", obligations)

    # Assert: ObligationsHashConformanceTest pins the same text and hash
    assert canonical == (
        '{"all_rows":false,"hidden":[],"masked":[],"min_group_size":null,"rows":[{"column":"c","value":"00ff10ab"}],'
        '"rule_version":"rv"}'
    )
    assert fingerprint == "689aa9c2988cddcf073e498a7cdefa587eafbf6f6aaa7f374c9ebcac6655c58d"


def test_given_the_thread_rounds_down_when_a_one_digit_float_is_fingerprinted_then_written_as_java_writes_it() -> None:
    # Arrange: 1e23's shortest text is one digit, so the code takes the closest two (Java's 1.0E23), which a tool's
    # code that left ROUND_DOWN on the thread's decimal context would make 9.9e22
    obligations = _bound(1e23)

    # Act
    with localcontext(rounding=ROUND_DOWN):
        canonical = rules.canonical_obligations("rv", obligations)

    # Assert: Double.toString(1e23) is 1.0E23
    assert canonical == (
        '{"all_rows":false,"hidden":[],"masked":[],"min_group_size":null,"rows":[{"column":"c",'
        '"value":100000000000000000000000}],"rule_version":"rv"}'
    )
