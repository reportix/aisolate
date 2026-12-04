"""Rule sets and their evaluation (Java: libs/config ``RuleSet``, ``Rule``, ``RowFilter``; the tool
server's ``RulesEvaluator``, ``Obligations``)."""

from __future__ import annotations

import enum
import hashlib
import json
import math
import re
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from decimal import ROUND_HALF_EVEN, Context, Decimal, localcontext
from pathlib import Path
from typing import Any

from aisolate_runtime.identity import Principal

_WS = "[ \t\n\x0b\f\r]"  # Java's \s; Python's would match Unicode spaces too
_EQUALITY = re.compile(
    rf"{_WS}*([a-z_][a-z0-9_]*){_WS}*=={_WS}*(?:principal\.([a-z_][a-z0-9_]*)|'([a-z0-9_-]+)'){_WS}*"
)
_KEYS = {"entity", "classification", "rules"}
_RULE_KEYS = {"name", "principals", "actions", "effect", "row_filter", "columns", "aggregation"}


class Action(enum.StrEnum):
    READ = "read"
    AGGREGATE = "aggregate"


class Effect(enum.StrEnum):
    ALLOW = "allow"
    DENY = "deny"


class ColumnAction(enum.StrEnum):
    HIDE = "hide"
    MASK = "mask"


def java_trim(text: str) -> str:
    """``String.trim()``: every character up to U+0020 at either end."""
    return text.strip("".join(map(chr, range(33))))


@dataclass(frozen=True, slots=True)
class RowFilter:
    column: str | None
    attribute: str | None
    literal: str | None

    @property
    def matches_all(self) -> bool:
        return self.column is None

    @staticmethod
    def parse(text: str | None) -> RowFilter:
        if text is None:
            raise ValueError("row_filter is required on an allow rule")
        if java_trim(text) == "true":
            return RowFilter(None, None, None)
        m = _EQUALITY.fullmatch(text)
        if m is None:
            raise ValueError(
                "row_filter must be 'true', '<column> == principal.<attribute>' or \"<column> =="
                f" '<literal>'\": {text}"
            )
        return RowFilter(m.group(1), m.group(2), m.group(3))


@dataclass(frozen=True, slots=True)
class Rule:
    name: str | None
    role: str
    actions: tuple[Action, ...]
    effect: Effect
    row_filter: str | None
    columns: Mapping[str, ColumnAction]
    min_group_size: int | None

    def applies_to(self, role: str, action: Action) -> bool:
        return role == self.role and action in self.actions


@dataclass(frozen=True, slots=True)
class RuleSet:
    entity: str
    classification: str | None
    rules: tuple[Rule, ...]

    @staticmethod
    def parse(text: str) -> RuleSet:
        """One rule set file; ValueError with Java's message (``Invalid rules JSON: ...`` for what
        Jackson refuses while reading)."""
        try:
            node = json.loads(text, object_pairs_hook=_no_duplicates)
        except ValueError as e:
            raise ValueError(f"Invalid rules JSON: {e}") from e
        if not isinstance(node, dict):
            raise ValueError("a rule set is a JSON object")
        for key in node:
            if key not in _KEYS:
                raise ValueError(f"unknown key '{key}' (a rule set has entity, classification and rules)")
        entity = _string(node.get("entity"), "entity")
        classification = _string(node.get("classification"), "classification")
        raw_rules = node.get("rules")
        if raw_rules is not None and not isinstance(raw_rules, list):
            raise ValueError("Invalid rules JSON: rules must be an array")
        rules = tuple(_rule(raw) for raw in raw_rules or [])
        if entity is None or not entity.strip():
            raise ValueError("a rule set needs an entity")
        return RuleSet(entity, classification, rules)


@dataclass(frozen=True, slots=True)
class RowPredicate:
    column: str
    value: Any


@dataclass(frozen=True, slots=True)
class Obligations:
    all_rows: bool
    rows: tuple[RowPredicate, ...]
    hidden: frozenset[str]
    masked: frozenset[str]
    min_group_size: int | None
    matched_rules: tuple[str, ...]


def evaluate(principal: Principal, rule_set: RuleSet, action: Action) -> Obligations | None:
    """None is deny: no rule matched, a matched deny, or a row filter needing an attribute the user lacks."""
    matched = [r for r in rule_set.rules if any(r.applies_to(role, action) for role in principal.roles)]
    if not matched or any(r.effect == Effect.DENY for r in matched):
        return None
    all_rows = False
    rows: list[RowPredicate] = []
    hidden: set[str] = set()
    masked: set[str] = set()
    min_group_size: int | None = None
    for rule in matched:
        row_filter = RowFilter.parse(rule.row_filter)
        if row_filter.matches_all:
            all_rows = True
        else:
            value = row_filter.literal if row_filter.literal is not None else principal.attributes.get(row_filter.attribute)
            if value is None:
                return None  # fail closed: one unusable filter denies the whole query
            rows.append(RowPredicate(row_filter.column, value))
        for column, act in rule.columns.items():
            (hidden if act == ColumnAction.HIDE else masked).add(column)
        if rule.min_group_size is not None:
            min_group_size = rule.min_group_size if min_group_size is None else max(min_group_size, rule.min_group_size)
    return Obligations(
        all_rows, tuple(rows), frozenset(hidden), frozenset(masked - hidden), min_group_size,
        tuple(r.name for r in matched),
    )


def canonical_obligations(rule_version: str, obligations: Obligations) -> str:
    """The text ``obligations_hash`` is taken of (Java: ``ObligationsHash.canonical``, held to the same
    ``conformance/cases/rules/obligations-hash.json``): ``all_rows``, ``hidden``, ``masked``, ``min_group_size``,
    ``rows``, ``rule_version``, in that order, compact. The matched rules' names are not in it: the result's ``rules``
    carries them. Written here rather than by ``json.dumps``, whose escapes and numbers are not Jackson's."""
    # A rule granting every row makes the predicates moot: they restrict nothing.
    rows = () if obligations.all_rows else _predicates(obligations.rows)
    return (
        '{"all_rows":' + _text(obligations.all_rows)
        + ',"hidden":' + _text(sorted(obligations.hidden, key=_utf8))
        + ',"masked":' + _text(sorted(obligations.masked, key=_utf8))
        + ',"min_group_size":' + _text(obligations.min_group_size)
        + ',"rows":[' + ",".join(rows) + "]"
        + ',"rule_version":' + _text(rule_version) + "}"
    )


def obligations_hash(rule_version: str, obligations: Obligations) -> str:
    """:func:`canonical_obligations`' SHA-256: 64 lower-case hex digits (Java: ``ObligationsHash.of``)."""
    return hashlib.sha256(_utf8(canonical_obligations(rule_version, obligations))).hexdigest()


def _utf8(text: str) -> bytes:
    """``String.getBytes(UTF_8)``: a lone surrogate, which a token's JSON may escape and UTF-8 cannot hold, as ``?``."""
    return text.encode("utf-8", "replace")


def _predicates(predicates: Sequence[RowPredicate]) -> list[str]:
    """Each predicate's text once, ordered by its UTF-8 bytes: two rules granting the same one, or the same value
    bound as 2 and 2.0, restrict the same rows. Kept apart by text, never by value: ``True == 1``, and a set of the
    two holds one."""
    by_bytes: dict[bytes, str] = {}
    for predicate in predicates:
        text = '{"column":' + _text(predicate.column) + ',"value":' + _text(_bound(predicate.value)) + "}"
        by_bytes.setdefault(_utf8(text), text)
    return [by_bytes[key] for key in sorted(by_bytes)]


def _bound(value: Any) -> Any:
    """A bound value as ``ObligationsHash.value`` writes it: a rule's literal or a principal attribute, a token claim
    or whatever the identity join's driver returned. A number keeps no scale, so ``2.50`` from one driver and ``2.5``
    from another are one value; bytes (a ``bytea`` column's) are their lower-case hex, where ``str`` would write
    ``b'...'`` and Java's ``toString`` the array's identity; anything else that is no JSON value is written as its text
    (``Double.toString`` of a NaN or an infinity, ``toString`` of a UUID or a date)."""
    match value:
        case None | bool() | int() | str():
            return value
        case bytes():
            return value.hex()
        case Decimal() if value.is_finite():
            return value
        case float() if math.isfinite(value):
            return _double(value)
        case float() | Decimal():
            special = Decimal(value)  # one test for both, a signalling NaN, which a comparison refuses, included
            return "NaN" if special.is_nan() else "-Infinity" if special.is_signed() else "Infinity"
    return str(value)


def _double(number: float) -> Decimal:
    """``BigDecimal.valueOf(double)``, the digits of ``Double.toString``: ``repr``'s shortest round-trip digits,
    except that where those are one digit Java takes the closest two (``5e-324`` is ``4.9E-324``)."""
    shortest = Decimal(repr(number))
    if len(_digits(shortest).rstrip("0")) > 1:
        return shortest
    # The format rounds by the thread's decimal context, which a tool's code may have set (ROUND_DOWN would write 1e23
    # as 9.9e22): Java's closest two digits are the half-even rounding, whatever the thread says.
    with localcontext(Context(rounding=ROUND_HALF_EVEN)):
        return Decimal(f"{Decimal(number):.1e}")


def _digits(number: Decimal) -> str:
    return "".join(map(str, number.as_tuple().digits))


def _text(value: Any) -> str:
    """One JSON value as Jackson writes it."""
    match value:
        case None:
            return "null"
        case bool():  # before int: a bool is one
            return "true" if value else "false"
        case int():
            return int.__repr__(value)  # the digits, where a subclass's str may be a name
        case Decimal():
            return _plain(value)
        case str():
            return '"' + _ESCAPED.sub(lambda m: _SHORT_ESCAPES.get(m[0]) or f"\\u{ord(m[0]):04X}", value) + '"'
        case list():
            return "[" + ",".join(map(_text, value)) + "]"
    raise TypeError(f"not a canonical JSON value: {type(value).__name__}")


_ESCAPED = re.compile('["\\\\\x00-\x1f]')
_SHORT_ESCAPES = {'"': '\\"', "\\": "\\\\", "\b": "\\b", "\t": "\\t", "\n": "\\n", "\f": "\\f", "\r": "\\r"}
"""Jackson's; any other control character is ``\\u00XX`` in upper-case hex, where ``json.dumps`` writes lower case."""


def _plain(number: Decimal) -> str:
    """``stripTrailingZeros().toPlainString()``, exactly: ``normalize`` would round to the context's 28 digits."""
    if number.is_zero():
        return "0"  # a BigDecimal has no negative zero
    sign, _, exponent = number.as_tuple()
    digits = _digits(number)
    stripped = digits.rstrip("0")
    return format(Decimal((sign, tuple(map(int, stripped)), exponent + len(digits) - len(stripped))), "f")


def _no_duplicates(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    result: dict[str, Any] = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate field '{key}'")
        result[key] = value
    return result


def _string(raw: Any, field: str) -> str | None:
    """Jackson reads any scalar into a String field (``5`` → ``"5"``); objects and arrays it refuses."""
    if raw is None or isinstance(raw, str):
        return raw
    if isinstance(raw, bool):
        return "true" if raw else "false"
    if isinstance(raw, int | float):
        return str(raw)
    raise ValueError(f"Invalid rules JSON: {field} must be a string")


def _member[E: enum.StrEnum](kind: type[E], raw: Any, field: str) -> E:
    if not isinstance(raw, str) or raw not in {m.value for m in kind}:
        raise ValueError(f"Invalid rules JSON: {field}: {json.dumps(raw)} is not one of {[m.value for m in kind]}")
    return kind(raw)


def _rule(raw: Any) -> Rule:
    if not isinstance(raw, dict):
        raise ValueError("Invalid rules JSON: a rule is an object")
    for key in raw:
        if key not in _RULE_KEYS:
            raise ValueError(f"Invalid rules JSON: unrecognized field \"{key}\" in a rule")
    name = _string(raw.get("name"), "name")
    named = "null" if name is None else name  # how Java prints a missing name
    principals = raw.get("principals") or {}
    if not isinstance(principals, dict):
        raise ValueError("Invalid rules JSON: principals must be an object")
    principals = {k: _string(v, f"principals.{k}") for k, v in principals.items()}
    actions_raw = raw.get("actions") or []
    if not isinstance(actions_raw, list):
        raise ValueError("Invalid rules JSON: actions must be an array")
    actions = tuple(_member(Action, a, "actions") for a in actions_raw)
    effect = None if raw.get("effect") is None else _member(Effect, raw["effect"], "effect")
    row_filter = _string(raw.get("row_filter"), "row_filter")
    columns_raw = raw.get("columns") or {}
    if not isinstance(columns_raw, dict):
        raise ValueError("Invalid rules JSON: columns must be an object")
    columns = {k: _member(ColumnAction, v, f"columns.{k}") for k, v in columns_raw.items()}
    aggregation = raw.get("aggregation")
    min_group_size = None
    if aggregation is not None:
        if not isinstance(aggregation, dict) or set(aggregation) - {"min_group_size"}:
            raise ValueError("Invalid rules JSON: aggregation has only min_group_size")
        min_group_size = aggregation.get("min_group_size")
        if min_group_size is not None and (isinstance(min_group_size, bool) or not isinstance(min_group_size, int)):
            raise ValueError("Invalid rules JSON: aggregation.min_group_size must be an integer")
    # The record's checks, in Java's order.
    for key in principals:
        if key != "role":
            raise ValueError(f"rule {named}: unknown principals selector '{key}' (only 'role' is supported)")
    if effect is None:
        raise ValueError(f"rule {named}: effect is required (allow or deny)")
    role = principals.get("role")
    if role is None or not role.strip():
        raise ValueError(f"rule {named}: principals.role is required")
    if not actions:
        raise ValueError(f"rule {named}: actions must name read or aggregate")
    if effect == Effect.DENY and (row_filter is not None or columns or aggregation is not None):
        raise ValueError(
            f"rule {named}: a deny takes no row_filter, columns or aggregation; it drops every row for its"
            " role and actions"
        )
    if effect == Effect.ALLOW:
        RowFilter.parse(row_filter)  # fail at load time, not at query time
    if min_group_size is not None and min_group_size < 1:
        raise ValueError(f"rule {named}: aggregation.min_group_size must be at least 1")
    return Rule(name, role, actions, effect, row_filter, columns, min_group_size)


MAX_RULES_BYTES = 1024 * 1024  # a rules file is a few KiB; anything bigger is no rule set


def load_rule_sets(directory: Path, plugins: Sequence[Any]) -> dict[str, RuleSet]:
    """``rules/*.json`` of the extracted artifact with the checks Java applies to a jar's
    ``aisolate/rules/`` (``RuleSetFiles``) and ``CatalogCheck``'s rule-set part; ValueError naming the file."""
    found: dict[str, RuleSet] = {}
    if not directory.is_dir():
        return found
    for path in sorted(directory.rglob("*.json")):
        name = "rules/" + path.relative_to(directory).as_posix()
        if path.parent != directory:
            raise ValueError(f"{name}: a rule set is rules/<entity>.json")
        if path.stat().st_size > MAX_RULES_BYTES:
            raise ValueError(f"{name}: longer than 1 MiB")
        try:
            rule_set = RuleSet.parse(path.read_text(encoding="utf-8"))
        except ValueError as invalid:
            raise ValueError(f"{name}: {invalid}") from invalid
        if rule_set.entity in found:
            raise ValueError(f"two rule sets for entity {rule_set.entity}")
        found[rule_set.entity] = rule_set
        declared = next((e for p in plugins if (e := p.entity(rule_set.entity)) is not None), None)
        # A misspelt column would leave the column it meant in the clear; an undeclared entity is never reached.
        for rule in rule_set.rules if declared is not None else ():
            row_filter = RowFilter.parse(rule.row_filter) if rule.row_filter is not None else None
            named = list(rule.columns) + ([row_filter.column] if row_filter and not row_filter.matches_all else [])
            for column in named:
                if column not in declared.columns:
                    raise ValueError(
                        f"rule set {rule_set.entity}: rule {'null' if rule.name is None else rule.name} names column"
                        f" {column} no plugin declares"
                    )
    return found
