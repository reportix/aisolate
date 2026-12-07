import json

import pytest
from aisolate import Answer, Evidence, Status, Verdict
from support import FakeAIsolateManager

from acme_planning.post_llm.cost import CostVerifier

NORA, LEO = "Nora Varga", "Leo Brandt"

# The HR airlock's tool, as the airlock pod names the evidence of a borrowed call.
LENT_TERMS = "hr-contracts/read_contract_terms"
PASS = "every figure is from the contracts' terms the HR airlock lends or this airlock's own budget"


def verify(grounded, *evidence):
    """The verdict on an answer about the Executive's cost, with this grounding and evidence."""
    answer = Answer(
        "The answer.", (), "What does the Executive cost against its personnel budget?", grounded
    )
    return CostVerifier().verify(answer, list(evidence), FakeAIsolateManager())


def terms():
    """The HR airlock's read_contract_terms as its tool server returns it: the Executive's contracts."""
    return json.dumps(
        {
            "entity": "hr.contract_terms",
            "row_count": 2,
            "columns": ["employee", "department", "salary_eur", "bonus_eur"],
            "rows": [
                {"employee": NORA, "department": "Executive", "salary_eur": 235000, "bonus_eur": 55000},
                {"employee": LEO, "department": "Executive", "salary_eur": 190000, "bonus_eur": 40000},
            ],
            "labels": {
                "row_key": "employee",
                "subject": "employee",
                "units": {"salary_eur": "EUR", "bonus_eur": "EUR"},
                "function": None,
            },
        }
    )


def budgets():
    """This airlock's read_budget as the tool server returns it: the Executive's personnel budget."""
    return json.dumps(
        {
            "entity": "finance.budgets",
            "row_count": 1,
            "columns": ["budget_id", "department", "year", "category", "amount_eur"],
            "rows": [
                {"budget_id": 1, "department": "Executive", "year": "2026", "category": "personnel", "amount_eur": 540000}
            ],
            "labels": {
                "row_key": "budget_id",
                "subject": "department",
                "period": "year",
                "units": {"amount_eur": "EUR"},
                "function": None,
            },
        }
    )


def term(display, evidence, employee, column):
    """A cited cell of one employee's contract terms, as the airlock writes its source."""
    return {
        "evidence": evidence,
        "entity": "hr.contract_terms",
        "column": column,
        "row_key": employee,
        "subject": employee,
        "unit": "EUR",
        "display": display,
    }


def budget(display, evidence):
    """The cited cell of the Executive's personnel budget."""
    return {
        "evidence": evidence,
        "entity": "finance.budgets",
        "column": "amount_eur",
        "row_key": "1",
        "subject": "Executive",
        "period": "2026",
        "unit": "EUR",
        "display": display,
    }


def figure(id, source):
    return {"id": id, "display": source["display"], "status": "sourced", "source": source}


def computed(id, display, *operands):
    return {"id": id, "display": display, "status": "computed", "computed": {"op": "sum", "of": list(operands)}}


def table(*sources):
    rows = [[{"display": s["display"], "status": "sourced", "source": s}] for s in sources]
    return {"id": "t1", "status": "sourced", "rows": rows}


def grounding(figures=(), tables=()):
    return json.dumps({"figures": list(figures), "tables": list(tables)})


def test_given_a_borrowed_salary_and_an_own_budget_when_verified_then_pass():
    # Arrange: the Executive's pay summed from the terms the HR airlock lent, its budget read here
    grounded = grounding(
        [
            computed(
                "f1",
                "520,000 EUR",
                term("235,000 EUR", "ev-1", NORA, "salary_eur"),
                term("55,000 EUR", "ev-1", NORA, "bonus_eur"),
                term("190,000 EUR", "ev-1", LEO, "salary_eur"),
                term("40,000 EUR", "ev-1", LEO, "bonus_eur"),
            ),
            figure("f2", budget("540,000 EUR", "ev-2")),
        ]
    )

    # Act
    verdict = verify(
        grounded,
        Evidence.borrowed("ev-1", LENT_TERMS, terms()),
        Evidence("ev-2", "read_budget", budgets()),
    )

    # Assert
    assert verdict == Verdict.pass_(PASS)


# Borrowed is told by lending_airlock, never by a tool's name: an own tool named like the lent one,
# either way the airlock pod writes a borrowed name, is no borrowed evidence; nor is another tool of the
# HR airlock.
NOT_THE_LENT_TERMS = [
    pytest.param(
        Evidence("ev-1", LENT_TERMS, terms()),
        "this airlock's own hr-contracts/read_contract_terms",
        id="an own tool named as the borrowed one",
    ),
    pytest.param(
        Evidence("ev-1", "hr-contracts__read_contract_terms", terms()),
        "this airlock's own hr-contracts__read_contract_terms",
        id="an own tool named as the model is offered the borrowed one",
    ),
    pytest.param(
        Evidence("ev-1", "read_contract_terms", terms()),
        "this airlock's own read_contract_terms",
        id="an own tool of the lent tool's bare name",
    ),
    pytest.param(
        Evidence.borrowed("ev-1", "hr-contracts/read_payroll", terms()),
        "hr-contracts/read_payroll",
        id="a borrowed tool of another name",
    ),
]


@pytest.mark.parametrize("evidence, origin", NOT_THE_LENT_TERMS)
def test_given_salary_evidence_not_from_the_lent_tool_when_verified_then_fail_naming_it(evidence, origin):
    # Arrange
    grounded = grounding([figure("f1", term("235,000 EUR", "ev-1", NORA, "salary_eur"))])

    # Act
    verdict = verify(grounded, evidence)

    # Assert
    assert verdict == Verdict.fail(
        "235,000 EUR is a term of the contracts: it must come from the read_contract_terms"
        f" the HR airlock lends, not from {origin}"
    )


# The budget's cell wherever the answer cites it: as a figure, as an operand of one, in a table.
BORROWED = budget("540,000 EUR", "ev-2")
BORROWED_BUDGETS = [
    pytest.param(grounding([figure("f1", BORROWED)]), id="a figure"),
    pytest.param(
        grounding([computed("f1", "315,000 EUR", BORROWED, term("235,000 EUR", "ev-1", NORA, "salary_eur"))]),
        id="an operand",
    ),
    pytest.param(grounding(tables=[table(BORROWED)]), id="a table's cell"),
]


@pytest.mark.parametrize("grounded", BORROWED_BUDGETS)
def test_given_a_budget_from_a_borrowed_evidence_when_verified_then_fail(grounded):
    # Arrange: another airlock lent a read_budget; the budget is this airlock's own to read
    evidence = [
        Evidence.borrowed("ev-1", LENT_TERMS, terms()),
        Evidence.borrowed("ev-2", "finance-plans/read_budget", budgets()),
    ]

    # Act
    verdict = verify(grounded, *evidence)

    # Assert
    assert verdict == Verdict.fail(
        "540,000 EUR is a budget: it must come from this airlock's own read_budget, not from finance-plans/read_budget"
    )


def test_given_no_grounding_when_verified_then_nothing_to_check():
    # Arrange
    answer = Answer("I don't know.", (), "What does Engineering cost against its budget?", "")

    # Act
    verdict = CostVerifier().verify(answer, [], FakeAIsolateManager())

    # Assert
    assert verdict == Verdict.pass_("no figure to check")


def test_given_only_an_unsourced_figure_when_verified_then_nothing_to_check():
    # Arrange: a number the model typed cites no cell; grounding flags it, not this verifier
    grounded = grounding([{"id": "u1", "display": "500,000", "status": "unsourced"}])

    # Act
    verdict = verify(grounded, Evidence.borrowed("ev-1", LENT_TERMS, terms()))

    # Assert
    assert verdict == Verdict.pass_("no figure to check")


UNCLASSIFIED = [
    pytest.param(None, id="evidence the exchange does not hold"),
    pytest.param(
        Evidence("ev-3", "PlanningNotes", json.dumps([{"title": "Hiring plan", "section": "2026", "body": "...."}])),
        id="passages",
    ),
    pytest.param(
        Evidence(
            "ev-3",
            "read_invoices",
            json.dumps(
                {
                    "entity": "clients.invoices",
                    "row_count": 1,
                    "columns": ["number", "amount_eur"],
                    "rows": [{"number": "INV-031", "amount_eur": 45000}],
                }
            ),
        ),
        id="another entity's rows",
    ),
]


@pytest.mark.parametrize("other", UNCLASSIFIED)
def test_given_a_figure_from_evidence_of_neither_kind_when_verified_then_fail_naming_it(other):
    # Arrange: the figure cites ev-3, which holds neither the contracts' terms nor a budget
    source = {
        "evidence": "ev-3",
        "entity": "clients.invoices",
        "column": "amount_eur",
        "row_key": "5",
        "unit": "EUR",
        "display": "45,000 EUR",
    }
    held = [Evidence.borrowed("ev-1", LENT_TERMS, terms()), Evidence("ev-2", "read_budget", budgets())]
    if other is not None:
        held.append(other)

    # Act
    verdict = verify(grounding([figure("f1", source)]), *held)

    # Assert
    assert verdict == Verdict.fail("45,000 EUR comes from ev-3, which holds neither the contracts' terms nor a budget")


# What the Java twin answers for a grounding AIsolate would never write, so the airlock gives a verdict, not a WARN.
NO_FIGURE = (Status.PASS, "no figure to check")


@pytest.mark.parametrize(
    ("grounded", "expected"),
    [
        pytest.param("[]", NO_FIGURE, id="not-an-object"),
        pytest.param('{"figures": 3}', NO_FIGURE, id="figures-not-a-list"),
        pytest.param(
            '{"figures": [{"source": {"evidence": "ev-9"}}]}',
            (Status.FAIL, "null comes from ev-9, which holds neither the contracts' terms nor a budget"),
            id="figure-without-display-citing-evidence-the-exchange-lacks",
        ),
        pytest.param('{"tables": [{"rows": [["cell"]]}]}', NO_FIGURE, id="cell-is-a-string"),
    ],
)
def test_given_a_malformed_grounding_when_verified_then_the_java_verdict(grounded, expected):
    # Arrange
    evidence = [Evidence.borrowed("ev-1", LENT_TERMS, terms())]

    # Act
    verdict = verify(grounded, *evidence)

    # Assert
    assert (verdict.status, verdict.note) == expected
