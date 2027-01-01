"""What a governed tool returns, as the airlock reads the tool server's JSON (Java: ``ToolEvidence``)."""

from __future__ import annotations

import decimal
import re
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
    groups: list[str] = field(default_factory=list)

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
            groups=node.get("groups") or [],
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


def holds_passages(text: str) -> bool:
    """The text holds passages, which come from a connector alone (design 6.1): an airlock's result that holds them is
    no evidence. A member given twice is read as its last, as Java's tree keeps it, so the two runtimes agree. Called
    once :meth:`ToolEvidence.parse` took the text, so it never meets one that is no JSON."""
    node = jsonw.read_text(text)
    return isinstance(node, dict) and node.get("passages") is not None


# A rows result of a connector holds none of these, or holds each as null
_NONE_OF = ("labels", "rule_version", "rules", "sql_hash", "obligations_hash", "passages")


@dataclass(frozen=True)
class OutsideRows:
    """A connector's result, as the asking pod reads a lender of kind connector (Java: ``OutsideRows``): only in the
    one form a connector writes rows, or not at all. In that form nothing in it is one of AIsolate's marks: no row holds
    ``self`` or ``row``, and no labels, rule, query or passages are there. ``more``: the connector cut it to its bounds
    (``truncated``)."""

    evidence: ToolEvidence
    more: bool


def outside_rows(text: str | None) -> OutsideRows | None:
    """The rows of the text when it is a connector's; None for any other text, one that is no JSON, nests past the
    reader's depth or gives a member twice in any object included, one whose row holds a member ``self`` or ``row``,
    whatever its value, or whose rows hold a decimal Java's evidence refuses (:func:`_decimal`). Never raises, never
    logs: everything it reads is a lender's text."""
    if not isinstance(text, str):
        return None
    try:
        # Decimals as written: Java converts only the rows' (ToolEvidence.read), and never a member it skips. A name
        # given twice refused, as Java's tree reader refuses it: a connector never writes one, and Java's binding would
        # take each copy in turn where a last-wins reader takes the last
        node = jsonw.read_text_keeping_decimals(text, names_once=True)
    except ValueError:
        # Its depth and a name given twice included: the reader turns a RecursionError into a ValueError
        return None
    if not _of_a_connector(node) or not _rows_read(node["rows"]):
        return None
    return OutsideRows(ToolEvidence.of(node), node["truncated"])


def _rows_read(rows: list) -> bool:
    """The rows' decimals, nested ones included, made ``Decimal``s in place; False when one is a decimal Java
    refuses."""
    pending: list = [rows]
    while pending:
        held = pending.pop()
        for place in held.keys() if isinstance(held, dict) else range(len(held)):
            value = held[place]
            if isinstance(value, jsonw.Number):
                value = _decimal(value.text)
                if value is None:
                    return False
                held[place] = value
            elif isinstance(value, (dict, list)):
                pending.append(value)
    return True


# A JSON decimal as the parser has checked it: sign, digits before the dot, after it, the exponent's sign and digits
_DECIMAL = re.compile(r"(-?)(\d+)(?:\.(\d+))?(?:[eE]([-+]?)(\d+))?")
# BigDecimal's scale is a Java int
_SCALE = 2**31


def _decimal(written: str) -> decimal.Decimal | None:
    """A decimal of a row as the Java airlock's evidence holds it: Jackson 3.3 reads a BigDecimal with FastDoubleParser
    (``USE_FAST_BIG_NUMBER_PARSER``, on by default), which adds the exponent's digits up while the sum is below
    2^31 - 1, keeping the digit that crosses it and dropping any after, then takes the fraction's digits off; None
    unless that is above -2^31 and at most 2^31 - 1, which it refuses. The value is ``Decimal(written)``'s wherever
    no digit was dropped (measured on Jackson 3.3.0: conformance/cases/lending/outside-rows.json)."""
    sign, whole, fraction, negative, digits = _DECIMAL.fullmatch(written).groups()
    exponent = 0
    for digit in digits or "":
        if exponent < _SCALE - 1:
            exponent = 10 * exponent + int(digit)
    exponent = (-exponent if negative == "-" else exponent) - len(fraction or "")
    if not -_SCALE < exponent < _SCALE:
        return None
    return decimal.Decimal(f"{sign}{whole}{fraction or ''}E{exponent}")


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
    # Whatever its value: self is the asking person's own row, which no outside server may mark; row is the handle the
    # model is shown each row under, which the row's own member would replace, so a figure could be written from
    # another row than the one the model read
    if not all(isinstance(row, dict) and "self" not in row and "row" not in row for row in rows):
        return False
    # A bool is an int in Python, but no integer in JSON: false is no count of an empty result
    return isinstance(row_count, int) and not isinstance(row_count, bool) and row_count == len(rows)


# A passages result of a connector holds none of these, or holds each as null
_PASSAGES_NONE_OF = ("columns", "rows", "labels", "rule_version", "rules", "sql_hash", "obligations_hash")


@dataclass(frozen=True)
class OutsidePassages:
    """A connector's passages, as the asking pod reads a lender of kind connector (design 5.6, 6.1; Java:
    ``OutsidePassages``): only in the one form a connector writes passages, or not at all. In that form nothing in it
    is one of AIsolate's marks: no row, no column, no labels, no rule, no query; each passage is text, whatever it looks
    like. Whose result it is comes from ``borrowed.json`` (``Lender``), never from here. A member given twice, in any
    object at any depth, makes it unreadable.

    ``entity``: the tool's name, as the connector writes it; ``data_source``: the tool server's id; ``passages``: the
    texts, in order, index 1 the first; ``more``: the connector cut the result to its bounds (``truncated``), which the
    model is told."""

    entity: str
    data_source: str
    passages: list[str]
    more: bool

    def __repr__(self) -> str:
        # Printed by its counts alone: the rest is the lender's text
        return f"OutsidePassages(passages={len(self.passages)}, more={self.more})"


def outside_passages(text: str | None) -> OutsidePassages | None:
    """The passages of the text when it is a connector's; None for any other text, one that is no JSON, nests past the
    reader's depth or gives a member twice in any object included. Logs nothing and raises nothing: everything it reads
    is a lender's text, and a parser's message quotes it."""
    if not isinstance(text, str):
        return None
    try:
        # Decimals as written: none is read here, and Java never converts a member it skips. A name given twice
        # refused at any depth, as Java's tree reader refuses it: a last-wins reader would take the last copy
        node = jsonw.read_text_keeping_decimals(text, names_once=True)
    except ValueError:
        # Its depth and a name given twice included; its message quotes the text, which holds passages: dropped here
        return None
    if not _passages_of_a_connector(node):
        return None
    return OutsidePassages(node["entity"], node["data_source"], node["passages"], node["truncated"])


def _passages_of_a_connector(node: Any) -> bool:
    if not isinstance(node, dict) or any(node.get(mark) is not None for mark in _PASSAGES_NONE_OF):
        return False
    passages, row_count = node.get("passages"), node.get("row_count")
    # truncated a bool exactly: 0 is no false here, as Jackson's isBoolean refuses it
    if (not isinstance(node.get("entity"), str) or not isinstance(node.get("data_source"), str)
            or not isinstance(node.get("truncated"), bool) or not isinstance(passages, list)):
        return False
    # Text alone: a passage is what the model quotes, never a record whose members it could cite
    if not all(isinstance(passage, str) for passage in passages):
        return False
    # A bool is an int in Python, but no integer in JSON, and a decimal is a jsonw.Number: true and 2.0 are no count
    return isinstance(row_count, int) and not isinstance(row_count, bool) and row_count == len(passages)
