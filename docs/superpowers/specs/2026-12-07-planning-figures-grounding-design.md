# The company-planning template's figures pass the grounding: design

Date: 2026-12-07. Owner: Federico Cavalieri. Written with Claude, in m7 of the epic "AIsolate lending tools"
(deployments/hetzner `docs/superpowers/specs/2026-12-07-demo-aisolate-lending-design.md`).

## 1. What was seen

On the demo install (0.1.56, the model `gpt-5.6-terra`), every answer of the `company-planning` airlock
`workforce-cost` is right: the right cells, the borrowed `hr-contracts/read_contract_terms` and the own
`read_budget` both called, `CostVerifier` PASS. And every figure is a grounding `mismatch`, so the chat says "The
marked figures don't match their source. This answer is unverified." The same model at `company-hr` passes. The
`done` event's reasons:

- a budget: `the figure is amount_eur, not equipment budget` (and `not personnel budget`);
- a department's personnel cost, the sum of its contracts' `salary_eur` and `bonus_eur`:
  `the row is about Jane Doe, not Management`.

Grounded offline against 0.1.56's Python grounding, with the template's labels:

| Figure | Today |
|---|---|
| budget cell, `concept` "equipment budget" or "personnel budget" | mismatch |
| budget cell, `subject` and `period` only, or no `about` | sourced |
| contract sum, `subject` the department | mismatch |
| contract sum, `concept` "personnel cost" | mismatch |
| contract sum, no `about`, one person in the department (the demo) | computed |
| acme's Executive: Nora's own contract and Leo's, summed, with or without `about` | mismatch, whatever the claim |

The last row is the template README's own first example, asked by Nora: no answer the model can write passes. No
grounding case covers the template: `conformance/cases/grounding/` has `company-hr`, `company-sales`, `auditor` and
`hospital`.

## 2. Two causes

1. **The concept.** `_same_concept` accepts a claim that holds the column's content words (`salary_eur` in "gross
   annual salary"), or one a text of the row holds whole. A budget's column is `amount_eur`: "amount" is in no claim a
   model writes about a budget, and no text of the row holds "budget".
2. **Whom a total is about.** A figure's subject claim is checked against each row it uses, by the row's subject
   label. A department's personnel cost sums the department's contracts, each about one person, so naming the
   department is refused; and beside the asking user's own row, a figure from another row must name whom it is about,
   so naming nobody is refused too when the asker's contract is among them.

## 3. Decisions (Federico, 2026-12-07)

### The template: `budget_eur`, and what `about` holds

Both languages' `company-planning`:

- The tool publishes the budget column as **`budget_eur`**, still read from `b.amount_eur`: no table, seed or install
  changes, and "equipment budget", "personnel budget" and "travel budget" hold its content word.
- The version's prompt says what each figure's `about` holds, and its two examples carry it: a budget names its
  department as `subject` (and its year as `period` when the question names one); a personnel cost names its
  department as `subject` and no `concept`.

The concept rule stays what it is: it checks that the claim holds the column's words, not that the claim's other
words are right. "travel budget" on the equipment row passes, as "net salary" on `salary_eur` passes at
`company-hr` today. The text around the figure says which row it is; the subject and the period are checked.

### The grounding: a computed figure may name what its rows share

In both airlocks (`grounding.py`, `Grounding.java`): **a figure computed over cells** (`add`, `subtract`, `multiply`,
`divide`, `percent_change`, `sum`, `average`, `count`) **may name as its subject a value that every row it is computed
from holds in a visible text column** — the department each summed contract names. Each row is still checked: a row
that holds neither the claim as its subject nor as one of its texts is the same mismatch as today (`the row is about
Leo Brandt, not Engineering`). A cell, a `max` or `min` (about the row it picked), a ranking and a table keep today's
rule. A masked column arrives as `****` and names nothing.

What it changes in what is proven: "Whom ... the model said it is about agree with the row's labels" now reads, for
a computed figure, "agree with the row's labels, or name what every row it is computed from holds". It never lets a
figure be about a row's subject that it is not, nor about the asking user when it is not their row: `self` keeps its
rule, and a group name is not `self`. A name a row of the same result is about is no group (the review's finding,
2026-12-07: a contract that names its employee's manager would otherwise let the manager's name pass on it); a
manager whose own row the tool did not return is the residual, written down in `docs/verification.md`, "Not proven".
A group column the entity declares would close it, and is beyond this design. It does not prove that the rows are
the whole group (no figure proves completeness today either: "Jane's personnel cost" is any sum of Jane's cells).

## 4. Where it is tested

- `conformance/cases/grounding/company-planning.json`, run by the Java `GoldenSetTest` and the Python
  `test_grounding.py` as an extra set (one template's cases over its own evidence, as `concept-wording`): acme's data,
  Nora asking, budgets and the borrowed contracts. Correct: the budget cells with their natural concepts, Executive's
  total over Nora's and Leo's contracts about `Executive`, Engineering's over Eric's about `Engineering`. Wrong: a
  total over two departments' contracts named after one, Leo's single salary cell named `Executive`, a budget named
  "personnel cost", a typed figure.
- The template's own tests (Java and Python): the column `budget_eur`.
- The prompt's examples: each is a golden case every figure of which passes (the first in `company-planning.json`,
  the second, the budget tool alone, in `company-planning-budget.json`), and the CLI's `TemplatesTest` reads both
  languages' prompts and finds each example among them. The review found the first example's budget citing
  `ev-2` `r1`, a handle `ev-1` holds; it cites `r4` now.
- `docs/verification.md`, "Whom": the rule as above.

## 5. Release

Its own merge request, `version=0.1.57`, `docs/releases/0.1.57.md`. The release, the chart that pins it and the demo's
upgrade are m7's (deployments/hetzner), each confirmed by Federico. The CRDs do not change.

## 6. After 0.1.57 on the demo (2026-12-08)

The subject rule held: a department's personnel cost named after the department passed it. The concept did not: asked
for no concept, `gpt-5.6-terra` named one, "personnel cost", in four answers out of four, and the grounding refused it
("the figure is salary_eur, bonus_eur, not personnel cost"); the budgets were checked. Offline, the grounding takes
"salary and bonus", "salary plus bonus" and "personnel cost (salary and bonus)" on that total, and refuses "personnel
cost" and the plural "salaries and bonuses". Given the exact concept "salary and bonus" (and told "personnel cost" is in
no column), the model used it in five answers out of five, every figure checked. Federico chose to release it as
0.1.58: the prompt's sentence and its first example in both templates, the golden case of that example, and a
`wrong_concept` case pinning "personnel cost" on the total. The model's sentence then reads "The salary and bonus of
Management is ..." rather than "The personnel cost of ...": the text is the model's, unchecked.

## 7. The review's deferred findings (2027-01-01)

The review of aisolate!70 left six minor findings. What became of each, in both airlocks:

1. **One column per tool result: the rule changed.** The rows a figure takes from one tool result must hold the group's
   name in the same column. Before, each row could hold it in any: Eric of Engineering, his position "Executive", passed
   in Executive's total: now "the rows name Executive in different columns". Per result and not per figure, since two
   tools may call the column differently (`department`, `ward`). One contract alone may still be named after its
   position: nothing says which of its texts is a group, item 6's residual, written beside it in "Not proven".
2. **A row without a subject: the rule changed where the result labels one, the docs where it labels none.** In a
   computed figure, a row whose subject is blank (a vacant post) must hold the name claimed as the others do, whatever
   the other rows are: "the row is not about Executive". An empty text or a dash is blank as a null is; before, it
   agreed with any name and refused every group its result's other rows share. A cell, a
   `max` or a `min` of such a row stays unjudged, an aggregate's aside: a group whose name is blank is about no one. A result that labels no
   subject stays unjudged, in a total as in a cell, and `docs/verification.md` says so: refusing in a sum the name its
   cell may carry would judge a label the rows lack.
3. **A total of one cell named after a group stays allowed.** In a department of one, its total, average and count are one
   cell each; the operation says the figure is the department's, where a cell is one person's and stays refused. Nothing
   proves that the rows are the whole group, for one row as for many. Pinned for `sum`, `average` and `count`.
4. **`TemplateBuildTest` compares `company-planning`'s labels** with its entity, the borrowed evidence aside.
5. **The golden gaps are closed** in `company-planning.json`: `count`, `min`, "Executive and Engineering", `self` on a
   department's total, a budget less a contract (right, and with either one another department's).
6. **The manager whose own row is not in the result stays the residual**, in `docs/verification.md`, "Not proven". A group
   column the entity declares would close it, in the SDK, both runtimes, the tool servers and the templates: a design of
   its own, not started. Closed by `2027-01-01-declared-group-columns-design.md`: only a declared column names a group.
