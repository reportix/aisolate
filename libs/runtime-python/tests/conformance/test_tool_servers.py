import dataclasses
from pathlib import Path
from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import config
from aisolate_runtime.config import ConfigurationError

CASES = case_file("documents/tool-servers.json")


def _key(field: str) -> str:
    first, *rest = field.split("_")
    return first + "".join(part.title() for part in rest)


def _as_json(tool_server: Any) -> dict[str, str | None]:
    """An entry as the Java runner compares it, every field under its document key: a field added to the entry without
    its case fails here."""
    return {_key(field.name): getattr(tool_server, field.name) for field in dataclasses.fields(tool_server)}


@pytest.mark.parametrize("case", CASES["cases"], ids=[c["id"] for c in CASES["cases"]])
def test_given_an_airlocks_tool_servers_when_loaded_then_as_read_or_the_loaders_refusal_as_java(
        tmp_path: Path, case: dict[str, Any]) -> None:
    # Arrange: the list as it stands in the document, appended to the airlock's text
    for name, text in CASES["base"].items():
        if name == CASES["airlock"]:
            text += case["toolServers"]
        (tmp_path / name).write_bytes(text.encode())
    expect = case["expect"]

    # Act: an Airlock is read through a version, the chat version archive-v1 of the base
    try:
        tool_servers, problems = config.load(tmp_path, None).version("archive", "v1").tool_servers, None
    except ConfigurationError as refused:
        tool_servers, problems = None, refused.problems

    # Assert: lines in any order, each as many times as told, as the Java runner's assertion
    if "toolServers" in expect:
        assert problems is None
        assert [_as_json(entry) for entry in tool_servers] == expect["toolServers"]
    elif "problems" in expect:
        assert sorted(problems or ()) == sorted(expect["problems"])
    else:
        assert expect == {"refused": True}
        assert problems
