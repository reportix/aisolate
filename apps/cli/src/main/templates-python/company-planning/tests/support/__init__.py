"""Hand-written stand-ins for what AIsolate hands the project's code, with no platform behind them."""

import logging
from collections.abc import Sequence
from dataclasses import dataclass, field
from typing import Any

from aisolate import AirlockRef, Filter, Fn, Principal


@dataclass
class FakeAIsolateManager:
    """A fixed user, Nora, the CEO, on the workforce-cost airlock. The verifier reads only the exchange's
    evidence, so the fake has no LLM and no data source."""

    principal: Principal = Principal("nora", "nora@example.com", frozenset({"ceo"}))
    airlock: AirlockRef = AirlockRef("test-space", "workforce-cost", "v1", "test")
    log: logging.Logger = field(default_factory=lambda: logging.getLogger("tests"))

    def llm(self, id: str) -> Any:
        raise ValueError(f"{self.airlock.space}/{self.airlock.airlock} has no LLM {id}")

    def data_source(self, id: str) -> Any:
        raise ValueError(f"{self.airlock.space}/{self.airlock.airlock} has no data source {id}")


class RecordingQuery:
    """A governed query that records what a tool asks of it and returns no rows."""

    def __init__(self) -> None:
        self.calls: list[tuple[Any, ...]] = []

    def read(self, entity: str, filters: Sequence[Filter] = (), limit: int = 100) -> None:
        self.calls.append(("read", entity, list(filters), limit))

    def aggregate(
        self,
        entity: str,
        function: Fn,
        column: str,
        group_by: str | None = None,
        filters: Sequence[Filter] = (),
    ) -> None:
        raise NotImplementedError("the plugin has no aggregate tool")
