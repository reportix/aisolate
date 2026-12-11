"""``conformance/cases/lending/outside-rows.json``: a connector's result as the asking pod reads it. Shared with the
Java airlock (``OutsideRowsConformanceTest``)."""

import pytest

from aisolate_airlock import evidence, jsonw
from conftest import read_case

CASES = read_case("lending", "outside-rows.json")["cases"]


@pytest.mark.parametrize("case", CASES, ids=[c["id"] for c in CASES])
def test_given_a_connectors_result_when_read_then_it_is_read_in_its_one_form_or_not_at_all(case):
    # Arrange
    text = case["text"]

    # Act
    read = evidence.outside_rows(text)

    # Assert
    expect = case["expect"]
    if not expect["readable"]:
        assert read is None
        return
    assert read is not None
    # The rows the evidence holds, not only those the form was checked on: a reader that took a member given twice
    # could check one copy of the rows and keep another, holding self or row
    assert all("self" not in row and "row" not in row for row in read.evidence.rows)
    if "more" in expect:
        assert read.more is expect["more"]
    if "row_count" in expect:
        assert read.evidence.row_count == expect["row_count"]
        assert len(read.evidence.rows) == expect["row_count"]


# What the Java airlock's evidence holds for the first row's amount, BigDecimal.toString, measured on Jackson 3.3.0
# (OutsideRows.read): the exponent's digits past the sum 2^31 - 1 dropped, and no negative zero
JAVA_AMOUNTS = {
    "78000.00": "78000.00",
    "1e21474836470": "1E+2147483647",
    "1.5e21474836470": "1.5E+2147483647",
    "1.5e2147483648": "1.5E+2147483648",
    "1e-21474836470": "1E-2147483647",
    "-0.0e-0": "0.0",
    "0.000": "0.000",
    "1E+5": "1E+5",
    "0.5e00000000000000000003": "5E+2",
    "1." + "0" * 40 + "e21474836470": "1." + "0" * 40 + "E+2147483647",
    "9" * 25: "9" * 25,
}


@pytest.mark.parametrize(("written", "java"), JAVA_AMOUNTS.items(), ids=[w[:24] for w in JAVA_AMOUNTS])
def test_given_a_decimal_in_a_row_when_read_then_the_value_javas_evidence_holds(written, java):
    # Arrange
    text = ('{"entity":"e","row_count":1,"columns":["amount"],"rows":[{"amount":' + written
            + '}],"truncated":false,"data_source":"d"}')

    # Act
    read = evidence.outside_rows(text)

    # Assert: as both runtimes write it, to the model and into rows_hash
    assert read is not None
    assert jsonw.dumps(read.evidence.rows[0]["amount"]) == java
