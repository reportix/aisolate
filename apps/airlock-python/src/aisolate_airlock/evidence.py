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
    reader's depth included, or whose rows hold a decimal Java's evidence refuses (:func:`_decimal`). Never raises,
    never logs: everything it reads is a lender's text."""
    if not isinstance(text, str):
        return None
    try:
        # Decimals as written: Java converts only the rows' (ToolEvidence.read), and never a member it skips
        node = jsonw.read_text_keeping_decimals(text, _object)
    except ValueError:
        # Its depth included: the reader turns a RecursionError into a ValueError
        return None
    if not _of_a_connector(node) or not _rows_read(node):
        return None
    return OutsideRows(ToolEvidence.of(node), node["truncated"])


class _Twice(dict):
    """An object with a name given twice: each name's last value, as both readers take it, and in ``replaced`` the
    names and values the last ones replaced, which Jackson converts all the same where it binds them."""

    replaced: list[tuple[str, Any]]


def _object(pairs: list[tuple[str, Any]]) -> dict:
    read = dict(pairs)
    if len(read) == len(pairs):
        return read
    twice = _Twice(read)
    last = {name: at for at, (name, _) in enumerate(pairs)}
    twice.replaced = [(name, value) for at, (name, value) in enumerate(pairs) if last[name] != at]
    return twice


def _rows_read(node: dict) -> bool:
    """The rows' decimals, nested ones included, made ``Decimal``s in place, and every object a plain dict; False when
    one is a decimal Java refuses. Checked too: each value a member given twice replaced, in a row or as a copy of
    ``rows``, since Jackson converts every value it binds, a replaced one as much as the last."""
    pending: list = [node["rows"], *(value for name, value in getattr(node, "replaced", ()) if name == "rows")]
    while pending:
        held = pending.pop()
        if isinstance(held, jsonw.Number):
            if _decimal(held.text) is None:
                return False
            continue
        if isinstance(held, dict):
            pending.extend(value for _, value in getattr(held, "replaced", ()))
            places = held.keys()
        elif isinstance(held, list):
            places = range(len(held))
        else:
            continue
        for place in places:
            value = held[place]
            if isinstance(value, jsonw.Number):
                value = _decimal(value.text)
                if value is None:
                    return False
            elif isinstance(value, _Twice):
                pending.extend(replaced for _, replaced in value.replaced)
                value = dict(value)
            if isinstance(value, (dict, list)):
                pending.append(value)
            held[place] = value
    return True


# A JSON decimal as the parser has checked it: sign, digits before the dot, after it, the exponent's sign and digits
_DECIMAL = re.compile(r"(-?)(\d+)(?:\.(\d+))?(?:[eE]([-+]?)(\d+))?")
# BigDecimal's scale is a Java int
_SCALE = 2**31


def _decimal(written: str) -> decimal.Decimal | None:
    """A decimal of a row as the Java airlock's evidence holds it: Jackson 3.3 reads a BigDecimal with FastDoubleParser
    (``USE_FAST_BIG_NUMBER_PARSER``, on by default), which adds the exponent's digits up until the sum reaches
    2^31 - 1, drops any after, then takes the fraction's digits off; None unless that is above -2^31 and at most
    2^31 - 1, which it refuses. The value is ``Decimal(written)``'s wherever no digit was dropped (measured on
    Jackson 3.3.0: conformance/cases/lending/outside-rows.json)."""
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
    # Whatever its value: self is the asking person's own row, which no outside server may mark
    if not all(isinstance(row, dict) and "self" not in row for row in rows):
        return False
    # A bool is an int in Python, but no integer in JSON: false is no count of an empty result
    return isinstance(row_count, int) and not isinstance(row_count, bool) and row_count == len(rows)
