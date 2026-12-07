import json
import re
from collections.abc import Iterable, Iterator, Sequence
from typing import Any

from aisolate import AIsolateManager, Answer, Evidence, Verdict, verifier

# A name's first word and the question's words: letters only, three or more.
WORD = re.compile(r"[^\W\d_]{3,}")


@verifier(order=3, description="Check the patient asked")
class PatientVerifier:
    """Every figure the answer cites is about a patient the question names: Amira's blood pressure does not
    answer what Julian's was. A patient is a value of a tool result's subject column, and the question names
    one when the first word of the name is a word of the question. Nothing to check when the question names
    no patient, or when no cited source of the exchange has a subject."""

    def verify(self, answer: Answer, evidence: Sequence[Evidence], aisolate: AIsolateManager) -> Verdict:
        if not answer.grounding_json:
            return Verdict.pass_("no figure to check")
        # A tool result is a JSON object, the evidence of passages a list.
        results = {e.id: json.loads(e.content_json) for e in evidence if e.content_json.startswith("{")}
        words = set(WORD.findall(answer.question.lower()))
        asked = sorted({name for name in _patients(results.values()) if _first_word(name) in words})
        if not asked:
            return Verdict.pass_("the question names no patient")
        pairs = _sources(_object(json.loads(answer.grounding_json)))
        # Only a tool result of this exchange is a record of it, and an aggregate's source has no subject.
        cited = [
            (display, source.get("subject"))
            for display, source in pairs
            if isinstance(source.get("evidence"), str)
            and source.get("evidence") in results
            and isinstance(source.get("subject"), str)
        ]
        if not cited:
            return Verdict.pass_("no figure to check")
        names = ", ".join(asked)
        for display, subject in cited:
            if subject not in asked:
                return Verdict.fail(f"the figure {_text(display)} is about {subject}; the question asks about {names}")
        return Verdict.pass_(f"every figure is about {names}")


def _patients(results: Iterable[dict[str, Any]]) -> Iterator[str]:
    """The subject-column values of every tool result."""
    for result in results:
        column = (result.get("labels") or {}).get("subject")  # null for a result a tool built itself
        for row in result.get("rows") or ():
            name = row.get(column)
            if isinstance(name, str):
                yield name


def _first_word(name: str) -> str | None:
    """The first word of three letters or more, lower-cased: "Jo Marsh" is "marsh"."""
    word = WORD.search(name.lower())
    return word.group() if word else None


def _sources(grounding: dict[str, Any]) -> Iterator[tuple[Any, dict[str, Any]]]:
    """Each source the answer cites, with the display it is shown under: a figure's, its computation's
    operands, ranked rows and row, a table cell's. Any status counts: grounding keeps the source of a
    flagged figure, and its flag says nothing of the patient. A null is left out of the grounding, so a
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
