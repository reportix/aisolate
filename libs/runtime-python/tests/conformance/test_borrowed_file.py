from pathlib import Path
from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import borrowed

CASES = case_file("lending/borrowed-file.json")


@pytest.mark.parametrize("case", CASES["cases"], ids=[c["id"] for c in CASES["cases"]])
def test_given_a_borrowed_file_when_read_then_its_lendings_when_it_is_the_controllers_else_none_as_java(
        tmp_path: Path, case: dict[str, Any]) -> None:
    # Arrange: the case's text in the file's place, else the controller's; None is no file
    text = case["file"] if "file" in case else CASES["file"]
    if text is not None:
        (tmp_path / borrowed.FILE).write_bytes(text.encode())

    # Act
    read = borrowed.read(str(tmp_path))

    # Assert: the secrets apart, as the case holds them
    lendings = [{"space": entry.space, "airlock": entry.airlock, "version": entry.version, "kind": entry.kind,
                 "url": entry.url, "tools": list(entry.tools)} for entry in read.lendings]
    assert lendings == case["expect"]["lendings"]
    assert {entry.airlock: entry.secret for entry in read.lendings} == case["expect"].get("secrets", {})
