import dataclasses
from pathlib import Path
from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import config
from aisolate_runtime.config import ConfigurationError

CASES = case_file("documents/gateway.json")


def _key(field: str) -> str:
    first, *rest = field.split("_")
    return first + "".join(part.title() for part in rest)


def _as_json(gateway: Any) -> dict[str, list[str]] | None:
    """The block as the Java runner compares it, every field under its document key: a field added to the block
    without its case fails here."""
    if gateway is None:
        return None
    return {_key(field.name): list(getattr(gateway, field.name)) for field in dataclasses.fields(gateway)}


@pytest.mark.parametrize("case", CASES["cases"], ids=[c["id"] for c in CASES["cases"]])
def test_given_the_cases_gateway_block_when_loaded_then_its_gateway_or_its_refusal(
        tmp_path: Path, case: dict[str, Any]) -> None:
    # Arrange: the fragment as it stands in the document, appended to the version's text
    for name, text in CASES["base"].items():
        if name == CASES["version"]:
            text += case["fragment"]
        (tmp_path / name).write_bytes(text.encode())
    expect = case["expect"]

    # Act
    try:
        gateway, problems = config.load(tmp_path, None).version("llm-gateway", "v1").gateway, None
    except ConfigurationError as refused:
        gateway, problems = None, refused.problems

    # Assert: none is a chat version; lines in any order, each as many times as told, as the Java runner's assertion
    if "gateway" in expect:
        assert problems is None
        assert _as_json(gateway) == expect["gateway"]
    elif "problems" in expect:
        assert sorted(problems or ()) == sorted(expect["problems"])
    else:
        assert expect == {"refused": True}
        assert problems
