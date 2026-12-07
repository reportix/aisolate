import json
import re
from collections.abc import Iterator, Sequence
from typing import Any

from aisolate import AIsolateManager, Answer, Evidence, Verdict, verifier

# A name's first word and the question's words: letters only, three or more.
WORD = re.compile(r"[^\W\d_]{3,}")


@verifier(order=1, description="Check the customer asked")
class CustomerVerifier:
    """Every figure the answer cites is about a customer the question names: Northwind's invoice does not
    answer what Fabrikam owes. A customer is a value of a tool result's subject column, and the question
    names it when the first word of its name is a word of the question. Nothing to check when the question
    names none, or when no cited source has a subject."""

    def verify(self, answer: Answer, evidence: Sequence[Evidence], aisolate: AIsolateManager) -> Verdict:
        if not answer.grounding_json:
            return Verdict.pass_("no figure to check")
        words = set(WORD.findall(answer.question.lower()))
        asked = sorted({name for name in customers(evidence) if first_word(name) in words})
        if not asked:
            return Verdict.pass_("the question names no customer")
        pairs = sources(_object(json.loads(answer.grounding_json)))
        cited = [
            (display, source.get("subject")) for display, source in pairs if isinstance(source.get("subject"), str)
        ]
        if not cited:
            return Verdict.pass_("no figure to check")
        names = ", ".join(asked)
        for display, subject in cited:
            if subject not in asked:
                return Verdict.fail(f"the figure {_text(display)} is about {subject}; the question asks about {names}")
        return Verdict.pass_(f"every figure is about {names}")


def customers(evidence: Sequence[Evidence]) -> Iterator[str]:
    """The subject-column values of every tool result; passages are a JSON list, no result."""
    for item in evidence:
        if item.content_json.startswith("{"):
            result = json.loads(item.content_json)
            column = (result.get("labels") or {}).get("subject")  # null for a result a tool built itself
            for row in result.get("rows") or ():
                name = row.get(column)
                if isinstance(name, str):
                    yield name


def first_word(name: str) -> str | None:
    """The first word of three letters or more, lower-cased: "AG Holdings" is "holdings"."""
    word = WORD.search(name.lower())
    return word.group() if word else None


def sources(grounding: dict[str, Any]) -> Iterator[tuple[Any, dict[str, Any]]]:
    """Each source the answer cites, with the display it is shown under: a figure's, its computation's
    operands, ranked rows and row, a table cell's. Any status counts: grounding keeps the source of a
    flagged figure, and its flag says nothing of the customer. A null is left out of the grounding, so a
    source may be missing."""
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
