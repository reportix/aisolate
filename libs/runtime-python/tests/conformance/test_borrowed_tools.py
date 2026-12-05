from pathlib import Path
from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import config
from aisolate_runtime.config import ConfigurationError

CASES = case_file("documents/borrowed-tools.json")


@pytest.mark.parametrize("case", CASES["cases"], ids=[c["id"] for c in CASES["cases"]])
def test_given_a_versions_tools_when_loaded_then_its_own_and_its_borrowed_ones_or_the_loaders_refusal_as_java(
        tmp_path: Path, case: dict[str, Any]) -> None:
    # Arrange: the block as it stands in the document, appended to the version's text
    for name, text in CASES["base"].items():
        if name == CASES["version"]:
            text += case["block"]
        (tmp_path / name).write_bytes(text.encode())
    expect = case["expect"]

    # Act
    try:
        version, problems = config.load(tmp_path, None).version("hr", "v1"), None
    except ConfigurationError as refused:
        version, problems = None, refused.problems

    # Assert
    if "own" in expect:
        assert problems is None
        assert list(version.own_tools) == expect["own"]
        assert [[b.airlock, b.tool] for b in version.borrowed_tools] == expect["borrowed"]
    elif "problems" in expect:
        # Sorted, not a set: a line told twice must show, as Java's runner counts it
        assert sorted(problems or ()) == sorted(expect["problems"])
    else:
        assert expect == {"refused": True}
        assert problems
