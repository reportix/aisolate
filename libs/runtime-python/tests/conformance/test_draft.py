from pathlib import Path
from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import config
from aisolate_runtime.config import ConfigurationError

CASES = case_file("documents/draft.json")


@pytest.mark.parametrize("case", CASES["cases"], ids=[c["id"] for c in CASES["cases"]])
def test_given_version_with_the_draft_block_of_the_case_when_loaded_then_its_testers_or_its_refusal_as_java(
        tmp_path: Path, case: dict[str, Any]) -> None:
    # Arrange: the block as it stands in the document, appended to the version's text; no block, no draft
    for name, text in CASES["base"].items():
        if name == CASES["version"] and case["draft"] is not None:
            text += case["draft"]
        (tmp_path / name).write_bytes(text.encode())
    expect = case["expect"]

    # Act
    try:
        testers, problems = config.load(tmp_path, None).version("hr", "v1").testers, None
    except ConfigurationError as refused:
        testers, problems = None, refused.problems

    # Assert: none is a version that is no draft and never equals a draft's list, the empty one included
    if "testers" in expect:
        assert problems is None
        assert testers == (None if expect["testers"] is None else tuple(expect["testers"]))
    elif "problems" in expect:
        assert set(problems or ()) == set(expect["problems"])
    else:
        assert expect == {"refused": True}
        assert problems
