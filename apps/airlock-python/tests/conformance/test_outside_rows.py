"""``conformance/cases/lending/outside-rows.json``: a connector's result as the asking pod reads it. Shared with the
Java airlock (``OutsideRowsConformanceTest``)."""

import pytest

from aisolate_airlock import evidence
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
    # The rows the evidence holds, not only those the form was checked on: a member given twice must be read as one
    # value by both, or a row checked clean could arrive holding self
    assert all("self" not in row for row in read.evidence.rows)
    if "more" in expect:
        assert read.more is expect["more"]
    if "row_count" in expect:
        assert read.evidence.row_count == expect["row_count"]
        assert len(read.evidence.rows) == expect["row_count"]
