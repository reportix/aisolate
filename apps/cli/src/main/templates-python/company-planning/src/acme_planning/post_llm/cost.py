import json
from collections.abc import Iterator, Sequence
from typing import Any

from aisolate import AIsolateManager, Answer, Evidence, Verdict, verifier

from acme_planning.tools.budget_tools import BUDGETS

# The entity of the HR airlock's read_contract_terms, as the company-hr template declares it.
TERMS = "hr.contract_terms"
LENT_TOOL = "read_contract_terms"
OWN_TOOL = "read_budget"


@verifier(order=1, description="Check each figure's source")
class CostVerifier:
    """Every figure the answer cites comes from where this airlock's answers may take it: a term of the
    contracts (a salary, a bonus) from the read_contract_terms the HR airlock lends, a budget from this
    airlock's own read_budget. The airlock pod marks a borrowed tool's evidence with the airlock that lent
    it (``Evidence.lending_airlock``); an own tool's evidence carries none. A figure is told by the entity
    of the result it cites, as company-hr's verifier tells the terms it checks: a figure from any other
    evidence fails, for nothing says where it comes from. Reads the grounding AIsolate wrote and the
    exchange's evidence; no model, no data source, no state kept between exchanges."""

    def verify(self, answer: Answer, evidence: Sequence[Evidence], aisolate: AIsolateManager) -> Verdict:
        if not answer.grounding_json:
            return Verdict.pass_("no figure to check")
        by_id: dict[str, Evidence] = {}
        for each in evidence:
            by_id.setdefault(each.id, each)
        # A dict: a cell cited twice, as a figure and in a table, is one problem, in the order met.
        problems: dict[str, None] = {}
        checked = 0
        for display, source in _sources(_object(json.loads(answer.grounding_json))):
            # A figure the model typed cites no evidence: grounding flags it as unsourced itself.
            evidence_id = source.get("evidence")
            if not isinstance(evidence_id, str):
                continue
            checked += 1
            held = by_id.get(evidence_id)
            entity = _entity(held) if held is not None else None
            if held is not None and entity == TERMS:
                # Borrowed: the airlock pod names the evidence <the lending airlock>/<its tool>.
                if not held.lending_airlock or held.source != f"{held.lending_airlock}/{LENT_TOOL}":
                    problems[
                        f"{_text(display)} is a term of the contracts: it must come from the {LENT_TOOL}"
                        f" the HR airlock lends, not from {_origin(held)}"
                    ] = None
            elif held is not None and entity == BUDGETS.name:
                if held.lending_airlock or held.source != OWN_TOOL:
                    problems[
                        f"{_text(display)} is a budget: it must come from this airlock's own {OWN_TOOL},"
                        f" not from {_origin(held)}"
                    ] = None
            else:
                problems[f"{_text(display)} comes from {evidence_id}, which holds neither the contracts' terms nor a budget"] = None
        if problems:
            return Verdict.fail("; ".join(problems))
        if not checked:
            return Verdict.pass_("no figure to check")
        return Verdict.pass_(
            "every figure is from the contracts' terms the HR airlock lends or this airlock's own budget"
        )


def _entity(evidence: Evidence) -> str | None:
    """The entity of a tool's result; None for passages, which are a JSON list, and a result that names none."""
    if not evidence.content_json.startswith("{"):
        return None
    entity = json.loads(evidence.content_json).get("entity")
    return entity if isinstance(entity, str) else None


def _origin(evidence: Evidence) -> str:
    """Where an evidence comes from, as the verdict names it: a borrowed tool reads <airlock>/<tool>."""
    return evidence.source if evidence.lending_airlock else f"this airlock's own {evidence.source}"


def _sources(grounding: dict[str, Any]) -> Iterator[tuple[Any, dict[str, Any]]]:
    """Each source the answer cites, with the display it is shown under: a figure's, its computation's
    operands, ranked rows and row, a table cell's. Any status counts: a mismatch keeps its source, and where
    it comes from is checked all the same. A null is left out of the grounding, so a source may be missing."""
    for item in _array(grounding.get("figures")):
        figure = _object(item)
        computed = _object(figure.get("computed"))
        yield figure.get("display"), _object(figure.get("source"))
        for operand in _array(computed.get("of")):
            yield _object(operand).get("display"), _object(operand)
        for ranked in _array(computed.get("rows")):
            yield _object(ranked).get("display"), _object(ranked)
        yield figure.get("display"), _object(computed.get("row"))
    for table in _array(grounding.get("tables")):
        for row in _array(_object(table).get("rows")):
            for item in _array(row):
                cell = _object(item)
                yield cell.get("display"), _object(cell.get("source"))


def _object(value: Any) -> dict[str, Any]:
    """A parsed JSON object, else empty: the grounding is read as tolerantly as the Java twin reads it."""
    return value if isinstance(value, dict) else {}


def _array(value: Any) -> list[Any]:
    """A parsed JSON array, else empty."""
    return value if isinstance(value, list) else []


def _text(value: Any) -> str:
    """A value as it joins a sentence: null reads "null", as Java concatenates it."""
    if value is None:
        return "null"
    return value if isinstance(value, str) else json.dumps(value)
