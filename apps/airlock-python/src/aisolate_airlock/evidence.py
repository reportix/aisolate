"""What a governed tool returns, as the airlock reads the tool server's JSON (Java: ``ToolEvidence``)."""

from __future__ import annotations

import decimal
from dataclasses import dataclass, field
from typing import Any, ClassVar

from aisolate_airlock import jsonw


@dataclass(frozen=True)
class Labels:
    row_key: str | None = None
    subject: str | None = None
    period: str | None = None
    units: dict[str, str] = field(default_factory=dict)
    unit_columns: dict[str, str] = field(default_factory=dict)
    decimals: dict[str, int] = field(default_factory=dict)
    masked: list[str] = field(default_factory=list)
    function: str | None = None
    facts: list[str] = field(default_factory=list)

    NONE: ClassVar[Labels]

    @staticmethod
    def of(node: Any) -> Labels:
        if not isinstance(node, dict):
            return Labels.NONE
        return Labels(
            row_key=node.get("row_key"),
            subject=node.get("subject"),
            period=node.get("period"),
            units=node.get("units") or {},
            unit_columns=node.get("unit_columns") or {},
            decimals={k: int(v) for k, v in (node.get("decimals") or {}).items()},
            masked=node.get("masked") or [],
            function=node.get("function"),
            facts=node.get("facts") or [],
        )


Labels.NONE = Labels()


@dataclass(frozen=True)
class ToolEvidence:
    """``obligations_hash`` is the fingerprint of the restrictions the tool server applied
    (``Result.obligations_hash``), for the audit line alone: ``""`` for a denied call or a result the tool built
    itself, None from a tool server that does not send one."""

    entity: str | None
    row_count: int
    columns: list[str]
    rows: list[dict[str, Any]]
    rule_version: str | None
    rules: list[str] | None
    sql_hash: str | None
    data_source: str | None
    labels: Labels
    obligations_hash: str | None

    @staticmethod
    def parse(text: str) -> ToolEvidence:
        """Raises ValueError for anything but a JSON object within the limits of Jackson's reader, which reads it in
        Java: no deeper than 500 levels above all, since what was read is walked again, and a lending airlock's answer
        is another team's text. Numbers stay exact decimals."""
        node = jsonw.read_text(text)
        if not isinstance(node, dict):
            raise ValueError("not a JSON object")
        return ToolEvidence.of(node)

    @staticmethod
    def of(node: dict) -> ToolEvidence:
        """The evidence of a result already read (:func:`outside_rows` reads it once, to check its form first)."""
        return ToolEvidence(
            entity=node.get("entity"),
            row_count=int(node.get("row_count") or 0),
            columns=node.get("columns") or [],
            rows=node.get("rows") or [],
            rule_version=node.get("rule_version"),
            rules=node.get("rules"),
            sql_hash=node.get("sql_hash"),
            data_source=node.get("data_source"),
            labels=Labels.of(node.get("labels")),
            obligations_hash=node.get("obligations_hash"),
        )


# A rows result of a connector holds none of these, or holds each as null
_NONE_OF = ("labels", "rule_version", "rules", "sql_hash", "obligations_hash", "passages")


@dataclass(frozen=True)
class OutsideRows:
    """A connector's result, as the asking pod reads a lender of kind connector (Java: ``OutsideRows``): only in the
    one form a connector writes rows, or not at all. ``more``: the connector cut it to its bounds (``truncated``)."""

    evidence: ToolEvidence
    more: bool


def outside_rows(text: str | None) -> OutsideRows | None:
    """The rows of the text when it is a connector's; None for any other text, one that is no JSON or nests past the
    reader's depth included. Never raises, never logs: everything it reads is a lender's text."""
    if not isinstance(text, str):
        return None
    try:
        node = jsonw.read_text(text)
    except (ValueError, decimal.InvalidOperation):
        # What read_text raises, its depth included (it turns a RecursionError into a ValueError), and a number whose
        # exponent no Decimal holds, which Java's BigDecimal refuses too: a text of no connector's form like any other
        return None
    return OutsideRows(ToolEvidence.of(node), node["truncated"]) if _of_a_connector(node) else None


def _of_a_connector(node: Any) -> bool:
    if not isinstance(node, dict) or any(node.get(mark) is not None for mark in _NONE_OF):
        return False
    columns, rows, row_count = node.get("columns"), node.get("rows"), node.get("row_count")
    # truncated a bool exactly: 1 is no true here, as Jackson's isBoolean refuses it
    if (not isinstance(node.get("entity"), str) or not isinstance(node.get("data_source"), str)
            or not isinstance(node.get("truncated"), bool) or not isinstance(columns, list)
            or not isinstance(rows, list)):
        return False
    if not all(isinstance(column, str) for column in columns):
        return False
    # Whatever its value: self is the asking person's own row, which no outside server may mark
    if not all(isinstance(row, dict) and "self" not in row for row in rows):
        return False
    # A bool is an int in Python, but no integer in JSON: false is no count of an empty result
    return isinstance(row_count, int) and not isinstance(row_count, bool) and row_count == len(rows)
