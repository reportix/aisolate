import dataclasses
from pathlib import Path
from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import config
from aisolate_runtime.config import ConfigurationError

CASES = case_file("documents/connector.json")


def _key(field: str) -> str:
    first, *rest = field.split("_")
    return first + "".join(part.title() for part in rest)


def _as_json(connector: Any) -> dict[str, str | None] | None:
    """The block as the Java runner compares it, every field under its document key: a field added to the block
    without its case fails here. None is a chat version."""
    if connector is None:
        return None
    return {_key(field.name): getattr(connector, field.name) for field in dataclasses.fields(connector)}


@pytest.mark.parametrize("case", CASES["cases"], ids=[c["id"] for c in CASES["cases"]])
def test_given_a_version_with_the_fragment_of_the_case_when_loaded_then_its_connector_or_its_refusal_as_java(
        tmp_path: Path, case: dict[str, Any]) -> None:
    # Arrange: the fragment as it stands in the document, appended to the version's text
    for name, text in CASES["base"].items():
        if name == CASES["version"]:
            text += case["fragment"]
        (tmp_path / name).write_bytes(text.encode())
    expect = case["expect"]

    # Act
    try:
        version, problems = config.load(tmp_path, None).version("archive", "v1"), None
    except ConfigurationError as refused:
        version, problems = None, refused.problems

    # Assert: lines in any order, each as many times as told, as the Java runner's assertion
    if "connector" in expect:
        assert problems is None
        assert _as_json(version.connector) == expect["connector"]
        assert list(version.tools) == expect["tools"]
    elif "problems" in expect:
        assert sorted(problems or ()) == sorted(expect["problems"])
    else:
        assert expect == {"refused": True}
        assert problems
