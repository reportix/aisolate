from aisolate_airlock.evidence import Labels
from aisolate_airlock.grounding import Call, Rows


def test_given_outside_rows_with_labels_when_made_then_their_labels_are_none():
    # Arrange
    labels = Labels(row_key="meeting", subject="person", period="period", units={"amount": "EUR"},
                    masked=["amount"], facts=["person"])

    # Act
    outside = Rows("ev-1", Call("archive/search_minutes", {}), "search_minutes", ["amount"], labels, {}, outside=True)
    airlock = Rows("ev-1", Call("archive/search_minutes", {}), "search_minutes", ["amount"], labels, {})

    # Assert
    assert outside.labels is Labels.NONE
    assert airlock.labels is labels
    assert airlock.outside is False
