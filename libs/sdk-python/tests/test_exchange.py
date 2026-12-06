import pytest

from aisolate import Evidence


def test_given_a_borrowed_tool_when_its_evidence_is_made_then_source_is_the_tool_and_the_airlock_is_named() -> None:
    # Arrange / Act
    evidence = Evidence.borrowed("ev-2", "hr-contracts/read_headcount", "{}")

    # Assert
    assert evidence == Evidence("ev-2", "hr-contracts/read_headcount", "{}", "hr-contracts")


def test_given_three_arguments_when_made_then_the_lending_airlock_is_empty() -> None:
    # Arrange / Act
    evidence = Evidence("ev-1", "read_headcount", "{}")

    # Assert
    assert evidence.lending_airlock == ""


@pytest.mark.parametrize(
    "name", ["read_headcount", "a/b/c", "/read", "hr-contracts/", "Hr/read", "hr-contracts/read/headcount"]
)
def test_given_a_name_that_is_no_borrowed_tool_when_made_then_it_is_refused(name: str) -> None:
    # Arrange / Act / Assert
    with pytest.raises(ValueError, match="<airlock>/<tool>"):
        Evidence.borrowed("ev-2", name, "{}")
