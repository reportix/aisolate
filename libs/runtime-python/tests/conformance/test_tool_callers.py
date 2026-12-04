from pathlib import Path
from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import config
from aisolate_runtime.config import ConfigurationError

CASES = case_file("documents/tool-callers.json")


@pytest.mark.parametrize("case", CASES["cases"], ids=[c["id"] for c in CASES["cases"]])
def test_given_an_airlocks_tool_callers_when_loaded_then_the_list_or_the_loaders_refusal_as_java(
        tmp_path: Path, case: dict[str, Any]) -> None:
    # Arrange: the access block as it stands in the document, appended to the airlock's text
    for name, text in CASES["base"].items():
        if name == CASES["airlock"]:
            text += case["access"]
        (tmp_path / name).write_bytes(text.encode())
    expect = case["expect"]

    # Act
    try:
        access, problems = config.load(tmp_path, None).version("hr", "v1").access, None
    except ConfigurationError as refused:
        access, problems = None, refused.problems

    # Assert: what a pod of the airlock's version reads
    if "tool_callers" in expect:
        assert problems is None
        assert access.tool_callers == tuple(expect["tool_callers"])
        if "clients" in expect:
            assert access.clients == tuple(expect["clients"])
    else:
        assert problems == [expect["error"]]
