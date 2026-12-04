import json
from pathlib import Path
from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import config
from aisolate_runtime.config import ConfigurationError

CASES = case_file("conversations/setting.json")


@pytest.mark.parametrize("case", CASES["cases"], ids=[c["id"] for c in CASES["cases"]])
def test_given_an_airlocks_conversations_when_loaded_then_whether_it_keeps_them_or_the_problems(tmp_path: Path, case: dict[str, Any]) -> None:
    # Arrange
    for name, document in {**CASES["base"], **case["files"]}.items():
        (tmp_path / name).write_text(json.dumps(document))
    expect = case["expect"]

    # Act
    try:
        keeps = config.load(tmp_path, None).version("hr", "v1").keeps_conversations
        problems = None
    except ConfigurationError as refused:
        keeps, problems = None, refused.problems

    # Assert
    if "keep" in expect:
        assert problems is None
        assert keeps is expect["keep"]
    elif "problems" in expect:
        assert set(problems or ()) == set(expect["problems"])
    else:
        # The field's name only: this loader's words for an unknown field are not Jackson's.
        assert len([p for p in problems or () if expect["problem_naming"] in p]) == 1
