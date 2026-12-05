from pathlib import Path
from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import config
from aisolate_runtime.config import ConfigurationError

CASES = case_file("documents/lending.json")


@pytest.mark.parametrize("case", CASES["cases"], ids=[c["id"] for c in CASES["cases"]])
def test_given_an_airlocks_lending_when_loaded_then_its_entries_or_the_loaders_refusal_as_java(
        tmp_path: Path, case: dict[str, Any]) -> None:
    # Arrange: the lending block as it stands in the document, appended to the airlock's text
    for name, text in CASES["base"].items():
        if name == CASES["airlock"]:
            text += case["lending"]
        (tmp_path / name).write_bytes(text.encode())
    expect = case["expect"]

    # Act
    try:
        lending, problems = config.load(tmp_path, None).version("hr", "v1").lending, None
    except ConfigurationError as refused:
        lending, problems = None, refused.problems

    # Assert: no block lends nothing, as an empty one does
    if "to" in expect:
        assert problems is None
        entries = lending.to if lending is not None else ()
        assert [{"space": b.space, "airlock": b.airlock, "tools": list(b.tools)} for b in entries] == expect["to"]
        if "version" in expect:
            assert lending.version == expect["version"]
    elif "problems" in expect:
        assert set(problems or ()) == set(expect["problems"])
    else:
        assert expect == {"refused": True}
        assert problems
