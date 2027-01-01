# Acme Workforce Cost

An AIsolate project: the code, the rules and the settings of the `${AIRLOCK}` airlock, the one the
company's planning team asks what a department's people cost against its budget. The salaries and
bonuses are not this airlock's own: it borrows them from the HR airlock, whose team lends it the
tool `read_contract_terms`. The budgets are its own, in the data source `finance`. `aisolate deploy`
builds the project and deploys it, together with `aisolate.yaml`, into the space `AISOLATE_SPACE`
names in `.env`. The space comes first, from the AIsolate UI, with the roles that may ask; the LLMs
and the data sources are the admin's, and the project names them by id. The full walk-through is
`docs/develop.md` in the AIsolate repository, and lending and borrowing are `docs/lending.md`.

## The tree

```
aisolate.yaml                     the airlock: its name, description and settings; its version's tools
.env, .env.example                AISOLATE_ENDPOINT, AISOLATE_SPACE; .env is never committed
src/acme_planning/                the code, by stage
  tools/budget_tools.py             BudgetTools, a ToolPlugin: the tool read_budget
  post_llm/cost.py                  CostVerifier, a @verifier
rules/finance.budgets.json        who reads which rows of finance.budgets, by role
tests/                            the tests, with tests/support's FakeAIsolateManager standing in for AIsolate
pyproject.toml                    the project's name, Python 3.13 and its one dependency, the SDK
libs/aisolate-sdk/                the AIsolate SDK, the one thing the project depends on
```

## The code

The template's classes: `BudgetTools` publishes one tool on AIsolate's tool server, `read_budget`,
which reads the rows of `finance.budgets` the asking user may see, at most 50, with the filters the
question calls for: one row per department, year and category (`personnel`, `travel`,
`equipment`). Each figure is shown with the labels the entity declares: which department
(`subject_name="department"`), which year (`period="year"`) and the unit
(`unit="EUR"`). The amount is published as `budget_eur`, read from the
table's `amount_eur`: a figure the model calls the "travel budget" holds the column's word, which
AIsolate's grounding checks, and a department's personnel cost names the department every summed
contract names, and "salary and bonus", the columns it adds up, as what it is: "personnel cost" is
in no column, and the grounding marks a figure called by a word its columns do not hold. A tool reaches the data only through the governed query AIsolate hands it and
holds no connection and no rules. The contracts' terms are no code of this project: the version
lists `hr-contracts/read_contract_terms` beside `read_budget` (Borrowing), and the model calls it
as it calls an own tool. `CostVerifier` checks where each figure the answer cites comes from (The
verifier). Grounding is AIsolate's: it checks that each figure is the cell it cites, a borrowed
tool's as well as an own one's, and flags every number typed outside them
(`docs/verification.md`). The version has no conversation memory: each question is answered alone.

## Data sources

The template's one data source, `finance`, which the admin defines, is the `finance` schema of the
company's database, opened as the role `aisolate_finance`: it reads `finance.budgets` and nothing
else, writes nothing, and a statement stops after five seconds. This role cannot read the `hr`
schema, and the HR airlock's role cannot read `finance`: the contracts reach this airlock only
through the HR airlock's tool, under the HR airlock's rules.

## Rules

A rule set is `rules/<entity>.json`, one per entity, and governs the entity of that name: which
roles may read or aggregate it, the row filter, the columns to mask or hide and the smallest group
an aggregate may return. `finance.budgets.json` holds two rules: the role `employee` reads the rows
whose `visibility` is `all-staff` (`visibility == 'all-staff'`), the role `ceo` reads every row,
the ones marked `leadership` included. Any other role gets zero rows from the tool, whatever it
asks. The rules govern this airlock's budgets alone: the contracts' terms are read under the HR
airlock's rules. The build puts `rules/` into the artifact as it is.
A rule set has `entity`, `classification` and `rules`, nothing else.

## Borrowing

The salaries and bonuses come from the HR airlock, the one the `company-hr` template deploys as
`hr-contracts`. This version names its tool as `<airlock>/<tool>`, `hr-contracts/read_contract_terms`
in `aisolate.yaml`: write your HR airlock's id there if it has another. The model is offered it as
`hr-contracts__read_contract_terms`. This project declares nothing else: the lending side holds the
agreement. The HR team lends the tool in its own project, under `spec:` of its airlock's `Airlock`
document, naming this airlock and its space:

```yaml
lending:
  version: v1
  to:
    - space: ${SPACE}
      airlock: ${AIRLOCK}
      tools: [read_contract_terms]
```

`version` is the HR airlock's version whose tools are lent; each entry of `to` names a borrowing
airlock with its space, and the tools lent to it. The HR team can also write it in the AIsolate UI,
on its airlock's Edit. Until the HR team lends it, a deploy of this project is refused with
`spec.tools hr-contracts/read_contract_terms is not lent to this airlock`: the same sentence
whatever the reason, so it tells nothing about the other team's airlock.

A personnel cost is about its department because the HR airlock marks the contracts' `department`
a group (`group=True`), as `company-hr` does; the mark travels with the rows it lends. Over an HR
airlock built before that mark, every personnel cost named after a department is shown as a
mismatch until the HR team takes the newer SDK, marks the column and deploys again.

A person needs a role at both airlocks: one that this airlock or its space lists, to ask here, and
one that the HR airlock or its space lists, for its tool to answer. A person the HR airlock does not
admit is not offered its tool in that exchange, and the answer says it does not know. The HR
airlock's rules decide which rows the tool returns, as for a question asked there: the CEO reads
every contract, an employee only their own. The rows reach this airlock's model and verifier; the
HR airlock's audit records each call with this airlock's name. The limits, what each team sees and
what happens when a lending changes are `docs/lending.md` in the AIsolate repository.

## The verifier

`CostVerifier` runs after the model answered. Every figure the answer cites must come from where
this airlock's answers may take it: a term of the contracts (a salary, a bonus) from the
`read_contract_terms` the HR airlock lends, a budget from this airlock's own `read_budget`. It tells
a figure by the entity of the result it cites, `hr.contract_terms` or `finance.budgets`, and a
borrowed result from an own one by the airlock that lent it, which the airlock pod records with the
evidence (`Evidence.lending_airlock`, empty for an own tool). A figure from anywhere else FAILs,
naming the figure: "235,000 EUR is a term of the contracts: it must come from the
read_contract_terms the HR airlock lends, not from this airlock's own read_contract_terms" is a
tool of this project posing as the HR system; "540,000 EUR is a budget: it must come from this
airlock's own read_budget, not from finance-plans/read_budget" is a budget another team lent; and a
figure whose evidence holds neither the contracts' terms nor a budget fails as well. An answer that
cites no figure has nothing to check and passes. The check is deterministic: no model, no data
source.

## Ask it

On the compose stack, Nora Varga (`nora`) is the CEO and Eric Lindholm (`eric`) an employee,
with the same role at the HR airlock as here. A figure is a cell of a tool's row, or a
sum of such cells; the verdict beside the answer says whether each comes from the right airlock.

Nora reads every contract at the HR airlock and every budget here:

1. What is the personnel cost of Executive against its budget? (520,000 EUR, the salaries and
   bonuses of her contract and Leo Brandt's, against a personnel budget of 540,000 EUR)
2. What is the equipment budget of Engineering? (45,000 EUR)

Eric reads his own contract at the HR airlock and the budgets marked `all-staff` here:

1. What is the travel budget of Engineering? (25,000 EUR)
2. What is the personnel cost of Engineering against its budget? (I don't know: the personnel
   budgets are marked `leadership`)

## Commands

[uv](https://docs.astral.sh/uv/) runs the project; it installs Python 3.13 when the machine has none.

- `uv run pytest` runs the tests.
- `uv run python -m aisolate build` writes `build/aisolate/acme_planning.zip`, the artifact: the
  package and `aisolate-manifest.json`, which lists its handlers.
- `aisolate build` builds the artifact the same way, with uv, or with Python 3.13 when the
  machine has no uv.
- `aisolate login` signs you in through your browser, once; the session lasts while you use it.
- `aisolate deploy` builds and deploys the code and `aisolate.yaml` into the space `AISOLATE_SPACE`
  names, then prints the airlock, `${SPACE}/${AIRLOCK}`, and its endpoint. It is refused until the
  HR team lends the tool (Borrowing).
