# A group is a column the entity declares: design

Date: 2027-01-01. Decided with the owner in the session that closed handoff H72 (aisolate!85). Follows
`2026-12-07-planning-figures-grounding-design.md`, whose section 7, item 6, left this open.

## 1. What is wrong today

A figure computed over cells may name as its subject the group its rows share, so that a department's total is about the
department (0.1.57, tightened in 0.1.74). The airlock does not know which column is a group: it takes any text every row
it uses holds in one column. Two wrong answers come of it, and one right answer is refused:

| Figure | Today | Should be |
|---|---|---|
| Ada's and Sam's salaries summed, named "Tom Reyes", the manager both contracts name, his own row not in the result | computed | mismatch |
| One contract's salary in a `sum`, named after its position | computed | mismatch |
| Engineering's average salary from an aggregate by department, named "Engineering" | mismatch: "the row is the avg of a group (Engineering), not about Engineering" | sourced |

The first is written down in `docs/verification.md`, "Not proven". The third was measured on 0.1.74 over
`company-hr`'s golden evidence `ev-4`.

## 2. Decisions

The owner's, 2027-01-01:

1. **Only a declared column names a group.** An entity that declares none has none: a total over its rows named after a
   group is a mismatch. Keeping today's rule for such entities would leave the gap open wherever nobody opts in. The cost:
   a project already deployed shows those totals as a mismatch until it marks the column and is redeployed.
2. **The mark is on the column**, as `asFact()` is, not on the entity as `withSubjectName` is: a client has an industry, a
   country and a product.
3. **An aggregate's row is about the group its grouping column names**, when that column is declared.

Rejected: telling a person's name from a group's in the airlock (no reliable way), and declaring groups in
`aisolate.yaml` (away from the other row labels, which the entity holds).

## 3. The SDK

- Java: `Column` gains the component `group` and `asGroup()`. Python: `Column(group=True)` and `with_group()`.
- Only a text column can be a group; a number column refuses it with the sentence `asFact` uses, "only a text column can
  be a group". A column may be a fact and a group.
- Every `with…` and `as…` method keeps the mark.
- `Result.Labels` (Java) and `Labels` (Python) gain `groups`, a list of column names, empty by default.
- The constructors that exist today stay, in Java and in Python's argument order, so a plugin compiled or written against
  an earlier SDK builds and runs. It declares no group.

## 4. The label on the wire

Both tool servers write `labels.groups`:

- **A read:** the declared group columns the asking person may read, in column order. A hidden or a masked column is not
  among them, as it labels nothing else.
- **An aggregate:** the grouping column, when it is declared.
- **Absent when there is none**, as `facts` is, so that such a result is written as before.

An airlock reads an absent or null `groups` as none. A lending airlock relays its tool server's labels untouched, so the
borrowing airlock gets them. A connector's rows carry no labels and keep their own rule.

## 5. The Python artifact

`aisolate-manifest.json` carries `"group": true` on a column, only when it is set: a manifest built before still matches
its code, which the pod checks at start. `docs/python-artifact.schema.json` and the backend's `ManifestReader` take it. The
schema admits no unknown member, so an install older than this release refuses an artifact whose entities declare a group,
as it did when facts came.

## 6. The grounding

In both airlocks, identical in status and reason:

- **A total** (`add`, `subtract`, `multiply`, `divide`, `percent_change`, `sum`, `average`, `count`). Section 3 of the
  2026-12-07 design and its section 7 stand, with one change: only a column in `labels.groups` can hold the group's name.
  Still word for word, still in one column per tool result, still no name a row of the same result is about, still the
  blank-subject rule. The reasons stay: "the row is about Ada Byrne, not Tom Reyes", "the row is not about Executive", "the
  rows name Executive in different columns" (now of two declared columns).
- **An aggregate's row** (the result has a `function` and labels no subject). Where the grouping column is declared and the
  row's value in it is the claimed name, word for word, the row is about it: in a cell, in a `max` or a `min`, and in a
  total, where each row is checked. Otherwise the reason is today's: "the row is the avg of a group (Sales), not about
  Engineering". `self` on an aggregate's row stays "not the asking user's own".
- **Unchanged:** a cell, a `max` and a `min` over ordinary rows are about their row's subject; an aggregate by the
  subject's own column is labelled by it; rows of a result that labels no subject are not judged by name, declared groups
  or not; rankings, tables, periods, concepts and units.

What is proven changes accordingly: a value computed over cells may be about a group its rows share in a column the entity
declares as one. What stays unproven: that those rows are the whole group, and that the declared column is a group, for
which AIsolate takes the entity's word. An entity that declares a manager's column as a group lets a manager's name pass.

## 7. The templates

In Java and in Python:

| Template | Columns declared | Why |
|---|---|---|
| `company-hr` | `hr.contract_terms`: `department` | `company-planning` borrows the tool and sums by department |
| `company-sales` | `clients.accounts`: `industry`, `country`, `product` | a sum of contract values over an industry |
| `hospital` | `age_group`, on every entity that has it | its aggregates are grouped by it |
| `auditor` | none | its prompt leaves `about` out |
| `company-planning` | none | a budget's subject is already the department |

`account_owner` is a person and `position` a job title: neither is declared. The templates' READMEs say what the mark is
for where they list the labels.

## 8. Upgrading

- The chart pins every image to one release, so a tool server and its airlock change together. No migration, no CRD
  change, no new value.
- **A project built before keeps running and declares no group:** a total named after a department is flagged as a mismatch,
  the answer still shown, until the project takes this release's SDK, marks the column and is deployed again. On the demo
  that is the HR airlock, whose contracts the planning airlock borrows. Redeploying the demo is not part of this work.
- `docs/verification.md` and `docs/develop.md` say so where they describe the mark; the release notes of the release that
  carries it must too.

## 9. Tests

Golden cases first, in both languages, each watched failing where the behaviour changes:

- `group-subject.json`: the manager whose own row the tool did not return; one contract named after its role; an entity
  that declares no group, its department's total refused; the same name in two declared columns. The existing cases hold,
  with `labels.groups` on their evidence.
- `company-hr.json` and `hospital.json`, the aggregates: a group's average named after the group, in a cell and in a `max`;
  after another group; the difference of two groups' averages named after one; a person's name, as today.
- `company-planning.json`: every case holds, with `department` declared on the borrowed contracts.

Beside them: the mark's rules in both SDKs; the label in both tool servers, for a read, with the column hidden, masked and
readable, and for an aggregate; an absent, a null and a filled `groups` read by both airlocks; the manifest written, its
schema, and the backend's reader; an artifact without the mark unchanged, byte for byte in its column entries;
`TemplateBuildTest` comparing the golden evidence's `groups` with the Java templates' entities, as it does `facts`; and the
Python templates' own tests naming their declared columns, since `test_same_as_java.py` compares no entity.

Java and Python are compared once on random figures, statuses and reasons, as for aisolate!85; that is a check of this
work, not a test kept in the repository.

**Test-first exemptions:** the documentation, the templates' READMEs and the version.

## 10. Release

One merge request, `version=0.1.75`, or the next free one if `main` takes it first. No release notes: this is no release.

## Delegations

Asked on 2027-01-01, before this spec was written. These are the owner's instructions for this piece of work: where a
skill's default says otherwise, they win. A delegation approves exactly what it names.

- **Plan:** pre-approved once this spec is approved. A reviewer subagent checks the plan against this spec; execution
  stops only for a finding this spec cannot settle.
- **Executor:** as recommended once the plan exists, with the reason stated in one line.
- **Integration:** a merge request to `main`, merged once green.
- **Merge veto:** nothing is merged, and the owner is asked, if the final reviewer graded a finding Critical or Important
  and it was not fixed (a ruling to decline it, parking it or re-grading it lower all count), or if no fresh reviewer could
  be dispatched. A merge request is still opened.
- **Models:** Balanced, capped at opus (the session's model when this spec was written). Implementers sonnet, or opus for
  judgment-heavy tasks; task reviewers, re-reviews, the fix subagent, the plan review, the final review and escalations
  opus.
- **Triage of deferred items:** before integrating, as recommended. The items are prepared before the request is opened and
  settled as recommended without asking: address items are fixed on the branch, with one fresh review, track items become
  issues, ignore items are left alone. The run waits only for an address item whose fix would change the approved design or
  reach beyond this work's scope, a failure this work did not cause among them, and for a line a reviewer set aside for the
  owner; only those items are presented. A later, short triage presents every address item and every line a reviewer set
  aside for the owner. The whole table is reported at the end of the run, with what was decided.
- **Test-first exemptions:** as section 9 names them.
- **Feature branch:** `feat/declared-groups`.
- **Base branch:** `main`.
