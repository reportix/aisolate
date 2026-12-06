from pathlib import Path
from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import lent

CASES = case_file("lending/lent-file.json")


@pytest.mark.parametrize("case", CASES["cases"], ids=[c["id"] for c in CASES["cases"]])
def test_given_a_lent_file_and_a_secret_when_asked_then_the_entry_that_holds_it_or_none_as_java(
        tmp_path: Path, case: dict[str, Any]) -> None:
    # Arrange: the case's text in the file's place, else the controller's; None is no file
    text = case["file"] if "file" in case else CASES["file"]
    if text is not None:
        (tmp_path / lent.FILE).write_bytes(text.encode())

    # Act
    holder = lent.read(str(tmp_path)).holder_of(case["secret"])

    # Assert
    found = None if holder is None else {"space": holder.space, "airlock": holder.airlock, "tools": list(holder.tools)}
    assert found == case["expect"]["holder"]
