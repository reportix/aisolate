"""``conformance/cases/lending/outside-passages.json``: a connector's passages as the asking pod reads them. Shared with
the Java airlock (``OutsidePassagesConformanceTest``)."""

import pytest

from aisolate_airlock import audit, evidence
from conftest import read_case

CASES = read_case("lending", "outside-passages.json")["cases"]


def _case_text(case_id: str) -> str:
    return next(c["text"] for c in CASES if c["id"] == case_id)


@pytest.mark.parametrize("case", CASES, ids=[c["id"] for c in CASES])
def test_given_a_connectors_result_when_read_as_passages_then_in_its_one_form_or_not_at_all(case):
    # Arrange
    text = case["text"]

    # Act
    read = evidence.outside_passages(text)

    # Assert
    expect = case["expect"]
    if not expect["readable"]:
        assert read is None
        return
    assert read is not None
    # Each passage checked as it is held, not as it is typed: a list[str] may hold what is no text, which the model
    # would then be shown as a passage
    assert all(type(passage) is str for passage in read.passages)
    if "more" in expect:
        assert read.more is expect["more"]
    if "passages" in expect:
        assert len(read.passages) == expect["passages"]


def test_given_the_connectors_own_passages_when_read_then_its_texts_in_order_and_the_connectors_hash():
    # Arrange: ConnectorResults' own text for two text blocks of archive's search_minutes
    text = _case_text("a-connectors-passages")

    # Act
    read = evidence.outside_passages(text)

    # Assert: the hash is the one Java's RowsHash.ofPassages gives for them, which the connector's tool_call line
    # holds for the call (measured on the Java airlock)
    assert read == evidence.OutsidePassages(
        entity="search_minutes", data_source="archive",
        passages=["The board met on 3 March 2025.", "Travel was discussed and approved."], more=False)
    assert audit.passages_hash(read.passages) == "127a8915ddef48328c6cd9b24e334e435eff232f199eef725a1300f2d29bdf8f"


def test_given_each_form_of_the_connector_when_read_as_the_other_then_refused():
    # Arrange: each file's base, the connector's own text for its rows and for its passages
    rows_text = next(c["text"] for c in read_case("lending", "outside-rows.json")["cases"]
                     if c["id"] == "a-connectors-rows")
    passages_text = _case_text("a-connectors-passages")

    # Act
    rows_as_passages = evidence.outside_passages(rows_text)
    passages_as_rows = evidence.outside_rows(passages_text)

    # Assert: no text is both, so a result is never shown the model in two forms; the rows text is rows indeed, so its
    # refusal here is of its form
    assert evidence.outside_rows(rows_text) is not None
    assert rows_as_passages is None
    assert passages_as_rows is None


def test_given_no_text_when_read_then_it_is_not_passages():
    # Act
    read = evidence.outside_passages(None)

    # Assert
    assert read is None


@pytest.mark.parametrize("written", ["1e9999999999999999999", "-1e-9999999999999999999"])
def test_given_a_decimal_no_decimal_holds_in_a_member_it_does_not_know_when_read_then_read_as_java_reads_it(written):
    # Arrange: the base with a member note that Jackson reads and a Decimal refuses (measured on the Java airlock:
    # OutsidePassages.read takes both)
    text = _case_text("a-connectors-passages")[:-1] + ',"note":' + written + "}"

    # Act
    read = evidence.outside_passages(text)

    # Assert: read, never raised, though a Decimal of it would raise
    assert read is not None
    assert len(read.passages) == 2


def test_given_passages_read_when_printed_then_their_counts_alone_and_no_text():
    # Arrange
    read = evidence.outside_passages(_case_text("a-connectors-passages"))

    # Act
    printed = repr(read)

    # Assert: a log line or a message that prints it never carries the lender's text, and str() is repr() here
    assert printed == "OutsidePassages(passages=2, more=False)"
    assert str(read) == printed
    assert "The board met" not in printed and "Travel was discussed" not in printed
