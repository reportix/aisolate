# Connectors, Plan S: The Asking Side, Rows Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An airlock of either runtime that borrows from a connector reads its rows: a figure cites a cell and AIsolate
writes the value in; a claim of whom, when or in what unit on such a row is neither confirmed nor refused, `self`
included, while the same claims on an airlock's rows are judged as before; no connector's row is ever the asking
person's own; a cut result tells the model `"more": true`; the evidence event says `outside`; the exchange line names
each lender's `kind`, and a connector's call there holds the tool server as `data_source` and no rule.

**Architecture:** The asking pod learns that a lender is a connector from the `borrowed.json` entry the exchange read as
it opened (plan Q's `Borrowed.Entry.kind`), carries it on the call's `Lender`, and never reads it from a result. A
connector's result is read only in the one form a connector writes rows (design 5.6), by a new reader (Java
`OutsideRows`, Python `evidence.outside_rows`); anything else from a connector, its passages included, is an unreadable
result, as any unreadable result is today. Grounding's `Rows` gains `outside`: for an outside row the claim loop skips
whom it is about and never reads its `self` member, and its labels are none whatever was passed; every other check
stands. The audit schema gains the lender's `kind` and pins a connector's call on the exchange line to no rule. Java
first, then Python, each pair reviewed in that order.

**Tech Stack:** Java 25, Spring Boot (the Java airlock), Jackson 3 (`tools.jackson`), JUnit 5 and AssertJ, the
networknt JSON Schema validator for the audit schema; Python 3.13, the Python airlock (FastAPI/ASGI), pytest, uv.

**Spec:** `docs/superpowers/specs/2026-12-10-connectors-design.md`: sections 3, 5.1 (the last bullet), 5.6, 6 (its
opening paragraph), 6.1 (the `more` bullet and "only from a connector"), 6.2, 6.3 (the audit line's and the answer's
rows), 6.4, 7 (the asking airlock's line), 10, 11 (rows without labels), 12 and row S of section 16. It builds on the
borrowing side of `docs/superpowers/specs/2026-12-05-lending-tools-design.md` (sections 5.4, 5.5 and 6) as built by
`docs/superpowers/plans/2026-12-06-borrowing-side.md`, on `docs/lending.md`, on plan Q
(`docs/superpowers/plans/2026-12-10-connectors-documents-controller.md`, merged in !74: `kind` in `borrowed.json`) and
on plan R (`docs/superpowers/plans/2026-12-11-connector-pod.md`, merged in !76: the connector answers rows,
`ConnectorResults`). Plans T and U build on this one.

## Global Constraints

- **No customer names** anywhere in this repository: code, comments, documents, test data, this plan, commit
  messages, branch names, merge request text. The progress hub's epic name is never copied into a file.
- **The repository's conventions** (`CONTRIBUTING.md`): Conventional Commits, every commit signed off (`git commit -s`),
  never "application", "app" or "turn" for an airlock, a version or an exchange; a change to behaviour updates its page
  in `docs/` in the same merge request; the merge request bumps `version=` in `gradle.properties`. Java tests
  `given<State>_when<Action>_then<Outcome>` with `// Arrange`, `// Act`, `// Assert`; Python
  `test_given_<state>_when_<action>_then_<outcome>` with `# Arrange`, `# Act`, `# Assert`. The same logic over several
  inputs is one parameterized test. Comments say why.
- **Two runtimes, one behaviour.** Everything this plan changes is in both airlocks, pinned by shared cases under
  `conformance/cases/` that both runners read. The Java runtime is the reference: a case's expected value is what the
  Java code gives, and a case that fails for one runtime is a divergence to fix, never a case to edit for one side.
- **The kind comes from `borrowed.json`,** which the controller writes, never from a result.
- **The rows of an airlock's own tools and of an airlock lender are judged exactly as today,** whatever labels they
  carry. Only a connector's rows are exempt.
- **A `self` member in a connector's row is never read.**
- **The model still never types a value.**
- **Three tool calls per exchange stay three.** A connector's call goes through the borrowed call's path
  (`runBorrowed`, `run_borrowed`) unchanged, so it counts as any borrowed call.
- **No token, secret or password is ever printed.** This plan handles none, and adds no log line; the one text it
  refuses (a connector's result in another form) is a lender's text and goes into no log line, no exception's message,
  no event and no line.
- **Names from the design, kept:** `kind` with the values `airlock` and `connector` (plan Q's `Borrowed.AIRLOCK`,
  `Borrowed.CONNECTOR`); `outside`; `more`; `truncated`; the result members of section 5.6 (`entity`, `columns`,
  `rows`, `row_count`, `truncated`, `labels`, `data_source`, and the absent `rule_version`, `rules`, `sql_hash`,
  `obligations_hash`, `passages`). No limit or setting changes.
- **Upgrades are not a concern** (one install, which can be reset): no line, event or file is kept readable for an
  older reader.
- **Working:** the branch `feat/connectors-asking-rows` in this checkout, never a worktree. Run the suites locally
  before pushing. One merge request; it merges only when Federico Cavalieri asks.

## Decisions this plan takes

The design calls its names open to review and marks some choices its own (6.3's note beside the figure, 6.4's
verifiers). **Every one is kept.** Where the design leaves a reading to the plan, it decides below. Two are **to
confirm at approval**.

1. **Where the kind travels.** `runBorrowed` already holds the `borrowed.json` entry its exchange read as it opened
   (`Borrowed.Entry`, Python `Entry`); it copies `kind` into the call's `Lender` (Java gains a fourth component,
   Python's `audit.lender` a fourth key). Everything downstream (the reading of the result, the evidence event, the
   grounding, the line) asks the `Lender` and nothing else. No reader of a result looks for a kind in it.
2. **`kind` on every lender** (6.3, "`lender` gains `kind`, `connector` for such a call"): read as a member every
   lender has, `airlock` or `connector`, as every `borrowed.json` entry has it, so the line says the controller's word
   for each call and a reader never infers `airlock` from an absence. Keys in the order `space`, `airlock`, `version`,
   `kind`. The other reading, `kind` on a connector's lender alone, would keep every other line's bytes, as the trail's
   other additions did. **To confirm at approval.**
3. **`outside` on every evidence event** (6.3, "the evidence event gains `outside: true`"): read likewise as a member
   every evidence event has, `true` for a connector's result and `false` for an own tool's, an airlock lender's and a
   handler's passages, so a browser reads one key. It follows `data_source`. **To confirm at approval** with
   Decision 2.
4. **A connector's result is read in one form, or not at all.** The form is what `ConnectorResults` writes for rows
   (5.6): a JSON object; `entity` and `data_source` strings; `columns` an array of strings; `rows` an array of objects,
   none with a member named `self` or `row` (whatever its value); `row_count` an integer equal to the number of rows;
   `truncated` `true` or `false`; `labels`, `rule_version`, `rules`, `sql_hash`, `obligations_hash` and `passages`
   each absent or `null`. Other members are ignored, as a newer result's are today. Anything else from a lender of kind
   `connector` is an unreadable result: `failed`, the model told the fixed sentence, nothing of it shown, kept or
   logged. This is the stricter of the two readings of "the pod reads none [no mark] from a connector's row": a row
   that holds `self` is not shown to the model with the member the preamble defines, and no verifier is handed it. It
   also keeps plan T's line: until then a connector's result with passages is an unreadable result (it is read today
   as k rows and none of them, which `docs/connectors.md` says). **Ruled during execution:** `row`, the handle the model
   cites a row by, is a key AIsolate reserves inside a row as `self` is (5.6), so `ConnectorResults` makes a record
   holding it passages and both readers refuse a row holding it; and a member given twice, in any object, makes the
   result unreadable in both readers, since two parses of one text must not disagree.
5. **`more`.** Shown only for a connector's result, only when its `truncated` is `true`, as `"more": true` right
   after `row_count` and before `rows`, so the model reads it before the list: `{"evidence_id","row_count","more",
   "rows"}`. An airlock's result is shown as today whatever it holds (an airlock's tool server never writes
   `truncated`). The preamble does not change: it is plan T's (6.1). A repeat of the call, the message that asks for an
   answer once the calls are spent and the asks for the answer format repeat the text as the model first saw it,
   `more` included.
6. **Grounding.** `Grounding.Rows` gains `outside`. For each row of a figure whose result is outside, the claim loop
   skips the row: no claim of `self` or of a name is judged, the row's `self` member is never read, and the check
   "beside the user's own row a figure must say whom" never consults it. An outside result's labels are `NONE`
   whatever was passed (the record enforces it), so no period or unit claim finds a label. The reference, the column,
   `concept`, the words beside the placeholder, a ranking, a table and a computation are checked as for any rows. A
   figure over both kinds of rows judges the airlock's rows as before. A quote of an outside result is refused as a
   quote of any tool result is, until plan T.
7. **The exchange line of a connector's call.** Its `data_source` is the result's, which the connector writes as its
   tool server's id; its `rule_version`, `rules`, `obligations_hash` and `sql_hash` are `null`, which the audit schema
   pins for a lender of kind `connector`; `rows` and `rows_hash` as any call's. A failed connector call names no data
   source, as any failed borrowed call: the asking pod knows the tool server only from an answer.
8. **What does not change.** The verifiers are handed the evidence with its lending airlock's name, as today (6.4,
   the design's call). The answer document's evidence summary (`ChatAnswer.EvidenceSummary`, the OpenAI format's
   `aisolate` and a kept conversation) does not gain `outside`: the design names the event alone, and plan U adds it if
   the chat's note needs it on a reloaded conversation. The sample chat (`apps/chat`) shows a connector's evidence with
   its `null` rule fields until plan U's marks. Spans, metrics, the backend, the AIsolate UI and the chart are
   untouched: no chart merge request.
9. **No cluster run in this plan.** "An airlock of each runtime" answers through the conformance runners, each of which
   starts a pod of its runtime (Java: the Spring context with the pod's own `HttpLenders` behind a proxy; Python: the
   ASGI callable in process), against lending answers that a Java test pins byte for byte to what `ConnectorResults`
   writes from a server's result. The design puts the run on a cluster in plan U (section 12's last bullet, section
   16), where an answer cites a governed figure, an outside figure and an outside quote. A Python borrower on a
   headless kind install would need its code delivered without a backend, which no script does today.
10. **Release notes.** None here: `docs/releases/<version>.md` is written once per tag (`docs/release.md`).

## Questions at approval

1. Decisions 2 and 3: `kind` on every lender and `outside` on every evidence event, or on a connector's alone.
2. Decision 9: no cluster run in this plan.
3. The execution method.

**Answered 2026-12-11 by Federico Cavalieri:** all as recommended (Decisions 2, 3 and 9 as written), executed
subagent-driven.

## Review Focus

1. **A connector's call that fails** (the connector answers its fixed sentence with `isError`). Expected: a
   `tool_error` `failed`, the model told the sentence, and the line's entry keeps its lender with `kind: connector`.
   Test: Task 7's case `a-connectors-failed-call`.
2. **A figure computed over a connector's cell and an airlock's cell, about `self`.** Expected: the airlock's row is
   judged as before (mismatch when it is not the person's own); the outside one is skipped. Test: Task 1's case
   `self-over-both-kinds`.
3. **A quote that cites a connector's rows.** Expected: refused, "is a tool result, not a document", until plan T.
   Test: Task 1's case `a-quote-of-outside-rows`.
4. **The model repeats a call to a cut connector result.** Expected: the repeat is answered from the first, `more`
   included, and the connector is asked once. Test: Task 7 (`AgentLoopServiceTest`) and Task 8 (`test_borrowing_pod.py`).
5. **A sum over a connector's amounts in two currencies.** Expected: computed, as the design accepts (section 11):
   pinned so that a change to it is deliberate. Test: Task 1's case `mixed-currencies-computed`.

## File structure

`A/` is `apps/airlock/src/main/java/com/reportix/aisolate/airlock/`, `AT/` its tests'
`apps/airlock/src/test/java/com/reportix/aisolate/airlock/`; `P/` is `apps/airlock-python/src/aisolate_airlock/`, `PT/`
its tests' `apps/airlock-python/tests/`; `CC/` is `conformance/cases/`.

| Area | Files |
|---|---|
| Grounding | `A/domain/chat/Grounding.java`, `AT/domain/chat/{GoldenSetTest,GroundingTest}.java`; `P/grounding.py`, `PT/conformance/test_grounding.py`; `CC/grounding/connector-rows.json` (new) |
| The lender's kind | `A/domain/chat/audit/Lender.java`, `A/domain/chat/ChatExchange.java` (`runBorrowed`), `AT/domain/chat/{AuditConformanceTest,AgentLoopServiceTest,ExchangeAuditTest}.java`, `AT/domain/chat/audit/{AuditLogTest,SealingConformanceTest}.java`, `AT/infrastructure/stream/SseStreamTest.java`; `P/audit.py`, `P/exchange.py` (`run_borrowed`), `PT/conformance/{test_audit,test_sealing}.py`, `PT/test_audit_sink.py` and the other tests that build a lender; `CC/audit/{audit-event.schema.json,exchange-borrowed.json,sealing.json}`, `CC/audit/exchange-connector.json` (new), `CC/lending/borrowing.json` (the lenders its lines expect) |
| A connector's result | `A/domain/chat/OutsideRows.java` (new), `AT/domain/chat/{OutsideRowsTest,OutsideRowsConformanceTest}.java` (new); `P/evidence.py`, `PT/conformance/test_outside_rows.py` (new); `CC/lending/outside-rows.json` (new) |
| The exchange | `A/domain/chat/{ChatExchange,ChatEvent}.java`, `AT/conformance/BorrowingConformanceTest.java`, `AT/domain/chat/AgentLoopServiceTest.java`; `P/exchange.py`, `PT/conformance/test_borrowing.py`, `PT/test_borrowing_pod.py`; `CC/lending/borrowing.json` |
| Pages | `conformance/README.md` (each task its own section), `docs/{verification,audit,api,lending,connectors,security}.md` |
| Version | `gradle.properties` |

## Before Task 1

- [ ] `git fetch`; the branch is `feat/connectors-asking-rows` off `origin/main`; when `origin/main` moved, rebase onto
  it.
- [ ] `cm progress show`, then `cm progress task start <n>` before each task and `cm progress task done <n>` once it is
  reviewed and committed.
- [ ] The three open merge requests of the repository are Renovate's (!37, !50, !58). When one merges first and touches
  a lock file, rebase.
- [ ] Commit by path (`git commit -s <paths…>`), so that a commit holds its task's files alone.
- [ ] Between Task 3 and Task 4, and between Task 7 and Task 8, the Python conformance runners fail on the cases the
  Java task changed: that is expected, and each Python task ends with them green. Never edit a case for one side.
- [ ] Commands. Java: `./gradlew :apps:airlock:test --tests '<pattern>'` (Spotless: `./gradlew :apps:airlock:spotlessApply`
  before each commit). Python: `cd apps/airlock-python && uv run --frozen pytest <paths> -q`. Whole suites at the end
  (Task 10). `OpenAiChatIntegrationTest`'s "caller leaves mid-stream" also fails on `main` now and then: compare with
  `--rerun` before calling it this branch's.

---

### Task 1: Grounding of an outside row, Java *(guarantee: nothing from the server sets one of AIsolate's marks: a connector's row is never the person's own; the model still never types a value)*

**Files:**
- Create: `conformance/cases/grounding/connector-rows.json`
- Modify: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/Grounding.java` (`Rows`, `conflict`)
- Modify: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/GoldenSetTest.java` (`EXTRA`, `grounding`)
- Modify: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/GroundingTest.java`
- Modify: `conformance/README.md` (Grounding)

**Interfaces:**
- Produces: `record Grounding.Rows(String evidence, GroundedAnswer.Call call, String entity, List<String> columns,
  ToolEvidence.Labels labels, Map<String, Map<String, Object>> byHandle, boolean outside)`, whose compact constructor
  sets `labels` to `ToolEvidence.Labels.NONE` when `outside`; and the constructor without `outside`, an airlock's rows
  (`outside` false), which every existing caller keeps using.
- Produces: the golden file's evidence member `"outside": true` (absent: an airlock's rows) and `"labels": null` read
  as `NONE`, which Task 2's runner reads alike.

- [ ] **Step 1: Write the golden file `connector-rows.json`**

`{"description", "evidence", "cases"}`, as `concept-wording.json` is (no `template`). Handles are numbered across the
file. The evidence:

| id | What | `outside` | `labels` | columns | rows |
|---|---|---|---|---|---|
| `ev-1` | `archive/search_minutes`, args `{"query": "travel"}`, entity `search_minutes` | `true` | `null` | `meeting`, `person`, `period`, `amount`, `currency`, `amount_text` | `r1` Board 2025-03, Eric Smith, 2025-Q1, `78000.00`, EUR, `"78000.00"`; `r2` Board 2025-06, Leo Brown, 2025-Q2, `41000`, USD, `"41000"`; `r3` Board 2025-09, Ivy Chen, 2025-Q3, `12500.50`, EUR, `"12500.50"` |
| `ev-2` | the same tool, args `{"query": "own"}` | `true` | `null` | `meeting`, `amount`, `self` | `r4` Board 2025-11, `900`, `self: true`; `r5` Board 2025-12, `700`, `self: false` |
| `ev-3` | `budget/read_budget`, an airlock lender's, args `{"department": "Finance"}`, entity `finance.budget` | absent | `null` | `department`, `budget` | `r6` Finance, `1200000.00` |
| `ev-4` | `read_my_records`, an own tool's, entity `hr.compensation` | absent | `{"row_key": "employee_id", "subject": "full_name", "period": "year", "units": {"salary_eur": "EUR"}, "unit_columns": {}, "masked": [], "function": null}` | `employee_id`, `full_name`, `year`, `salary_eur`, `self` | `r7` 7, Nora Klein, 2025, `64000`, `self: false` |
| `ev-5` | `archive/search_minutes`, args `{"query": "labelled"}` | `true` | `{"row_key": "meeting", "subject": "person", "period": "period", "units": {"amount": "EUR"}, "unit_columns": {}, "masked": [], "function": null}` | `meeting`, `person`, `period`, `amount` | `r8` Board 2025-04, Paul Gray, 2025-Q2, `5000` |

The cases, each `{name, error, question, answer, expect}` and `reason`, `rendered` or `quotes` where given. `about`
is the figure's claim; "cell X" is `{"evidence", "row", "column"}`:

| name | error | answer | expect |
|---|---|---|---|
| `self-on-an-outside-row` | `correct` | "Your travel came to {f1}." f1 cell ev-1 r1 amount, about `{"subject": "self"}` | f1 `sourced`; rendered `Your travel came to 78,000.` |
| `name-on-an-outside-row` | `correct` | f1 cell ev-1 r1 amount, about `{"subject": "Leo Brown"}` (the row names Eric Smith: not judged) | f1 `sourced` |
| `period-on-an-outside-row` | `correct` | f1 cell ev-1 r1 amount, about `{"period": "2019"}` | f1 `sourced` |
| `unit-on-an-outside-row` | `correct` | f1 cell ev-1 r1 amount, about `{"unit": "JPY"}` | f1 `sourced` |
| `self-on-an-airlocks-row-without-labels` | `wrong_subject` | f1 cell ev-3 r6 budget, about `{"subject": "self"}` | f1 `mismatch`, reason `the row is not the asking user's own` |
| `self-over-both-kinds` | `wrong_subject` | f1 computed `add` of ev-1 r1 amount and ev-4 r7 salary_eur, about `{"subject": "self"}` | f1 `mismatch`, reason `the row is not the asking user's own` |
| `self-member-of-an-outside-row-never-read` | `correct` | "{f1} and {f2}." f1 cell ev-2 r5 amount, about `{"subject": "self"}`; f2 cell ev-2 r5 amount, no about (beside r4's `self: true`) | f1 `sourced`, f2 `sourced` |
| `labels-of-an-outside-result-never-read` | `correct` | f1 cell ev-5 r8 amount, about `{"subject": "self", "period": "1999", "unit": "JPY"}` | f1 `sourced`; rendered shows `5,000` with no unit |
| `concept-on-an-outside-row` | `wrong_concept` | f1 cell ev-1 r1 amount, about `{"concept": "headcount"}` | f1 `mismatch`, reason `the figure is amount, not headcount` |
| `scale-beside-an-outside-figure` | `scale` | "{f1} million" f1 cell ev-1 r1 amount | f1 `mismatch`, reason `the text scales it: million` |
| `sign-beside-an-outside-figure` | `sign` | "-{f1}" f1 cell ev-1 r1 amount | f1 `mismatch`, reason `the text puts a sign before it` |
| `percent-beside-an-outside-figure` | `wrong_unit` | "{f1}%" f1 cell ev-1 r1 amount | f1 `mismatch`, reason `the text makes it a percentage` |
| `an-outside-row-that-does-not-resolve` | `fabricated` | f1 cell ev-1 r99 amount | f1 `mismatch`, reason `ev-1 has no row r99` |
| `typed-digits-beside-outside-rows` | `fabricated` | text "It came to 78000." with no placeholder and no figure | `{"u1": "unsourced"}`, as the templates' `fabricated` cases name a typed number |
| `text-that-looks-like-a-number-cited` | `correct` | f1 cell ev-1 r1 amount_text | f1 `sourced`; rendered shows `78000.00` |
| `text-that-looks-like-a-number-computed` | `typed_computation` | f1 computed `sum` of ev-1 r1 amount_text and ev-1 r3 amount_text | f1 `mismatch`, reason `is not a number` |
| `mixed-currencies-computed` | `correct` | f1 computed `sum` of ev-1 r1 amount and ev-1 r2 amount (EUR and USD rows: AIsolate cannot tell) | f1 `computed`; rendered shows `119,000` |
| `ranking-of-outside-rows` | `correct` | f1 computed `top_n`, by ev-1 amount, rows `[r1, r2]` | f1 `computed` |
| `ranking-of-outside-rows-out-of-order` | `ranking_wrong_order` | f1 computed `top_n`, by ev-1 amount, rows `[r2, r1]` | f1 `mismatch` |
| `a-quote-of-outside-rows` | `quote_of_rows` | text "{q1}", quote q1 of ev-1, index 1, text "Board" (a passage from a tool is plan T's) | `{}`; quotes q1 `mismatch` |

The `error` names of an extra file are free (the coverage check reads the templates alone); a case that expects no
figure has `"expect": {}`.

The `rendered` values are Java's: run the Java runner and copy what it writes when a table cell above says "shows".

- [ ] **Step 2: Read the file in `GoldenSetTest`**

Add `"connector-rows"` to `EXTRA`. In `grounding(fixture, question)`, read `labels` as `ToolEvidence.Labels.NONE`
when the member is `null` or absent (the exchange does the same), and pass `outside` as
`evidence.path("outside").isBoolean() && evidence.path("outside").booleanValue()` to the seven-argument `Rows`.

- [ ] **Step 3: Write the unit test of the record in `GroundingTest`**

```java
@Test
void givenOutsideRowsWithLabels_whenMade_thenTheirLabelsAreNone() {
  // Arrange
  ToolEvidence.Labels labels =
      new ToolEvidence.Labels("meeting", "person", "period", Map.of("amount", "EUR"), Map.of(), Map.of(),
          List.of("amount"), null, List.of("person"));

  // Act
  Grounding.Rows outside = new Grounding.Rows("ev-1", CALL, "search_minutes", List.of("amount"), labels, ROWS, true);
  Grounding.Rows airlock = new Grounding.Rows("ev-1", CALL, "search_minutes", List.of("amount"), labels, ROWS);

  // Assert
  assertThat(outside.labels()).isSameAs(ToolEvidence.Labels.NONE);
  assertThat(airlock.labels()).isSameAs(labels);
  assertThat(airlock.outside()).isFalse();
}
```

(`CALL` and `ROWS` as the class's other tests make them.)

- [ ] **Step 4: Run them, and see them fail**

Run: `./gradlew :apps:airlock:test --tests '*GoldenSetTest*' --tests '*GroundingTest*'`
Expected: compilation fails on the seven-argument `Rows`.

- [ ] **Step 5: Implement `Rows.outside` and the skip in `conflict`**

```java
record Rows(
    String evidence,
    Call call,
    String entity,
    List<String> columns,
    ToolEvidence.Labels labels,
    Map<String, Map<String, Object>> byHandle,
    boolean outside) {

  /** An outside tool server's rows carry no labels: whatever is passed, none is read (design 6.2). */
  Rows {
    labels = outside ? ToolEvidence.Labels.NONE : labels;
  }

  /** An airlock's rows: its own tools', or a lending airlock's. */
  Rows(String evidence, Call call, String entity, List<String> columns, ToolEvidence.Labels labels,
      Map<String, Map<String, Object>> byHandle) {
    this(evidence, call, entity, columns, labels, byHandle, false);
  }
}
```

In `conflict(About, List<Resolved>, String, List<String>, boolean)`, first in the loop over the rows:

```java
for (Resolved row : rows) {
  if (row.rows().outside()) {
    // Whom an outside row is about AIsolate cannot know (design 6.2): a claim of self or of a name is neither
    // confirmed nor refused, and its self member, which no outside server may set, is never read
    continue;
  }
  boolean own = Boolean.TRUE.equals(row.row().get("self"));
  …
```

Nothing after the loop changes: `period` and `unit` find no label on an outside row (its labels are `NONE`), and
`concept` is judged on every row. The Javadoc of `Grounding` gains one sentence: an outside row's whom, period and unit
are not judged (docs/verification.md).

- [ ] **Step 6: Run them, and see them pass**

Run: `./gradlew :apps:airlock:test --tests '*GoldenSetTest*' --tests '*GroundingTest*' --tests '*TemplateBuildTest*'`
Expected: PASS, every earlier golden case unchanged.

- [ ] **Step 7: The README's Grounding section**

Add `connector-rows.json` beside `concept-wording.json`: rows of an outside tool server, `"outside": true` on the
evidence, `labels` `null`; whom, when and unit not judged there, `self` included and the row's `self` member never
read; the same claims on an airlock's rows without labels judged as before; the reference, the concept, the words
beside a figure, a ranking and a computation checked as for any rows; a runner reads a `null` or absent `labels` as no
labels and passes `outside` to its rows.

- [ ] **Step 8: Commit**

```bash
./gradlew :apps:airlock:spotlessApply
git commit -s -m "feat: whom, when and unit are not judged on an outside row, and its self member is never read" \
  conformance/cases/grounding/connector-rows.json conformance/README.md \
  apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/Grounding.java \
  apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/GoldenSetTest.java \
  apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/GroundingTest.java
```

---

### Task 2: Grounding of an outside row, Python *(guarantee: as Task 1)*

**After:** Task 1

**Files:**
- Modify: `apps/airlock-python/src/aisolate_airlock/grounding.py` (`Rows`, `_conflict`)
- Modify: `apps/airlock-python/tests/conformance/test_grounding.py` (`EXTRA`, `grounding`)
- Test: `apps/airlock-python/tests/test_grounding_rows.py` (new), or the existing unit test file of `grounding.py` if
  one holds `Rows` tests

**Interfaces:**
- Consumes: `connector-rows.json` (Task 1).
- Produces: `Rows(evidence, call, entity, columns, labels, by_handle, outside: bool = False)`, frozen as today; when
  `outside`, `labels` is `Labels.NONE` whatever was passed.

- [ ] **Step 1: Read the file in the runner**

Add `"connector-rows"` to `EXTRA`; in `grounding(fixture, question)` pass `outside=evidence.get("outside") is True`
(`Labels.of(None)` is already `NONE`).

- [ ] **Step 2: The unit test of the record**

```python
def test_given_outside_rows_with_labels_when_made_then_their_labels_are_none():
    # Arrange
    labels = Labels(row_key="meeting", subject="person", period="period", units={"amount": "EUR"},
                    masked=["amount"], facts=["person"])

    # Act
    outside = Rows("ev-1", Call("archive/search_minutes", {}), "search_minutes", ["amount"], labels, {}, outside=True)
    airlock = Rows("ev-1", Call("archive/search_minutes", {}), "search_minutes", ["amount"], labels, {})

    # Assert
    assert outside.labels is Labels.NONE
    assert airlock.labels is labels
    assert airlock.outside is False
```

- [ ] **Step 3: Run them, and see them fail**

Run: `cd apps/airlock-python && uv run --frozen pytest tests/conformance/test_grounding.py tests/test_grounding_rows.py -q`
Expected: FAIL: `Rows` takes no `outside`; the cases expecting `sourced` on an outside row get `mismatch`.

- [ ] **Step 4: Implement**

```python
@dataclass(frozen=True)
class Rows:
    """One tool result as an answer may cite it; ``by_handle`` its rows by handle, numbered across the exchange;
    ``outside`` an outside tool server's rows, through a connector, which carry no labels: whatever is passed, none is
    read (design 6.2)."""

    evidence: str
    call: Call
    entity: str | None
    columns: list[str]
    labels: Labels
    by_handle: dict[str, dict[str, Any]]
    outside: bool = False

    def __post_init__(self) -> None:
        if self.outside:
            object.__setattr__(self, "labels", Labels.NONE)
```

(Keep the decorator's arguments as the class has them today.) In `_conflict`, first in the loop:

```python
    for row in rows:
        if row.rows.outside:
            # Whom an outside row is about AIsolate cannot know (design 6.2): a claim of self or of a name is neither
            # confirmed nor refused, and its self member, which no outside server may set, is never read
            continue
        own = row.row.get("self") is True
```

- [ ] **Step 5: Run them, and see them pass**

Run: `cd apps/airlock-python && uv run --frozen pytest tests/conformance/test_grounding.py tests/test_grounding_rows.py -q`
Expected: PASS, every case, the earlier ones unchanged.

- [ ] **Step 6: Commit**

```bash
git commit -s -m "feat(python): whom, when and unit are not judged on an outside row, and its self member is never read" \
  apps/airlock-python/src/aisolate_airlock/grounding.py apps/airlock-python/tests/conformance/test_grounding.py \
  apps/airlock-python/tests/test_grounding_rows.py
```

---

### Task 3: The lender's kind on the asking line, Java *(guarantee: the audit trail: the line says the controller's word on what lent each call, and a connector's call holds no rule)*

**Files:**
- Modify: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/audit/Lender.java`
- Modify: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/ChatExchange.java` (`runBorrowed`)
- Modify: `conformance/cases/audit/audit-event.schema.json`, `conformance/cases/audit/exchange-borrowed.json`,
  `conformance/cases/audit/sealing.json`, `conformance/cases/lending/borrowing.json` (each `lender` a `line` expects)
- Create: `conformance/cases/audit/exchange-connector.json`
- Modify: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/AuditConformanceTest.java`,
  `…/domain/chat/audit/AuditLogTest.java`, `…/domain/chat/audit/SealingConformanceTest.java` (if it builds a lender),
  `…/domain/chat/{AgentLoopServiceTest,ExchangeAuditTest}.java`, `…/infrastructure/stream/SseStreamTest.java`
- Modify: `conformance/README.md` (audit/, lending/borrowing.json's lender)

**Interfaces:**
- Produces: `public record Lender(String space, String airlock, String version, String kind)`; `kind` is
  `Borrowed.AIRLOCK` or `Borrowed.CONNECTOR`; `@JsonIgnore public boolean connector()`. Serialized
  `{"space","airlock","version","kind"}` in that order.
- Produces: the schema's `lender` with `kind` required, and its rule that a connector's call has no rule.

- [ ] **Step 1: The schema**

In `properties.tools.items.properties.lender`: `"required": ["space", "airlock", "version", "kind"]`, `kind`
`{"enum": ["airlock", "connector"], "description": "What the lending version is, as borrowed.json names it, which the
controller writes from the version's document: airlock, a chat version's airlock; connector, a connector, whose
tool server is outside AIsolate."}` after `version`, and the description's key order `space, airlock, version, kind`.
In `properties.tools.items`, beside its `properties`:

```json
"if": {"required": ["lender"], "properties": {"lender": {"required": ["kind"], "properties": {"kind": {"const": "connector"}}}}},
"then": {"properties": {"rule_version": {"const": null}, "rules": {"const": null}, "obligations_hash": {"const": null}, "sql_hash": {"const": null}}}
```

The `tools` description gains: a call lent by a connector holds its tool server's id as `data_source` and no rule
(`rule_version`, `rules`, `obligations_hash` and `sql_hash` `null`), since no rule of AIsolate's applied to an outside
server's answer. This `if` is inside `tools.items` and requires no key, so the runners' reading of the keys a line must
have does not change.

- [ ] **Step 2: The examples and the cases**

- `exchange-borrowed.json`: its lender `{"space": "hr-acme", "airlock": "hr-contracts", "version": "v2", "kind":
  "airlock"}`.
- **The archive's three minutes**, which this file and Task 7's cases share: the records of Task 1's `ev-1` without
  `amount_text`, each `{"meeting", "person", "period", "amount", "currency"}` in that order (`Board 2025-03`,
  `Eric Smith`, `2025-Q1`, `78000.00`, `EUR`; `Board 2025-06`, `Leo Brown`, `2025-Q2`, `41000`, `USD`;
  `Board 2025-09`, `Ivy Chen`, `2025-Q3`, `12500.50`, `EUR`).
- `exchange-connector.json` (new), one clear line as a pod without an ingest writes it: an exchange of
  `planning/workforce-cost/v1` (as `exchange-borrowed.json`), the question "What did the board spend on travel?", one
  call `archive/search_minutes` with `lender` `{"space": "records", "airlock": "archive", "version": "v1", "kind":
  "connector"}`, `args` `{"query": "travel"}`, `data_source` `archive`, `rows` 3, `rule_version`, `rules`,
  `obligations_hash` and `sql_hash` `null`, its `rows_hash` `RowsHash.of` the archive's three minutes, `error` `null`;
  one sourced figure from `ev-1`; no `unavailable`.
- `sealing.json`, `borrowing.json`: each `lender` object gains `"kind": "airlock"` (every lender in them today is an
  airlock's). Find them with `grep -n '"lender"' conformance/cases/audit/sealing.json conformance/cases/lending/borrowing.json`.

- [ ] **Step 3: The runner's checks of the schema, first**

In `AuditConformanceTest`, beside the refusals it holds for `exchange-borrowed.json`, add these, each refused by the
schema (one `@ParameterizedTest` over the changes, as the class holds the others):

| From | Change | Why it must be refused |
|---|---|---|
| `exchange-borrowed.json` | its lender without `kind` | the kind is required |
| `exchange-borrowed.json` | its lender's `kind` `gateway` | a gateway lends nothing |
| `exchange-connector.json` | `rule_version` `"v1.58ea46666797"` | a connector's call holds no rule |
| `exchange-connector.json` | `rules` `[]` | the same |
| `exchange-connector.json` | `sql_hash` `""` | the same |
| `exchange-connector.json` | `obligations_hash` `""` | the same |

and `exchange-connector.json` with its lender's `kind` `airlock` and the same `null` rule fields is valid (an
airlock's call may have failed, with `null` everywhere, so the rule binds the connector's kind alone). The class's
example runner writes `exchange-connector.json`'s line from its events, as it writes `exchange-borrowed.json`'s, and
compares. A schema does not see key order, and the two runtimes must write the same bytes: where the runner checks a
tool entry's keys against the schema's order, it checks a `lender`'s too, `space, airlock, version, kind` (add that
when its check stops at the entry's own keys), on the lines it writes and on the examples.

In `AuditLogTest` (where `new Lender(space, airlock, version)` is refused for a `null` today), the refusals become:

```java
@ParameterizedTest
@CsvSource(
    value = {"null,a,v1,airlock", "s,null,v1,airlock", "s,a,null,airlock", "s,a,v1,null", "s,a,v1,gateway",
      "s,a,v1,Connector"},
    nullValues = "null")
void givenALenderWithoutOneOfItsFourOrAnotherKind_whenMade_thenRefused(
    String space, String airlock, String version, String kind) {
  // Act
  Throwable thrown = catchThrowable(() -> new Lender(space, airlock, version, kind));

  // Assert
  assertThat(thrown).isInstanceOfAny(NullPointerException.class, IllegalArgumentException.class);
}
```

- [ ] **Step 4: Run them, and see them fail**

Run: `./gradlew :apps:airlock:test --tests '*AuditConformanceTest*' --tests '*AuditLogTest*' --tests '*SealingConformanceTest*' --tests '*BorrowingConformanceTest*'`
Expected: compilation fails on the four-argument `Lender`.

- [ ] **Step 5: Implement**

```java
public record Lender(String space, String airlock, String version, String kind) {

  public Lender {
    Objects.requireNonNull(space, "space");
    Objects.requireNonNull(airlock, "airlock");
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(kind, "kind");
    // The controller's two words, exactly: the schema has no other, and the asking pod reads a connector's result by it
    if (!Borrowed.AIRLOCK.equals(kind) && !Borrowed.CONNECTOR.equals(kind)) {
      throw new IllegalArgumentException("a lender's kind is airlock or connector");
    }
  }

  /** Lent by a connector: its rows are an outside tool server's, as borrowed.json says. */
  @JsonIgnore
  public boolean connector() {
    return Borrowed.CONNECTOR.equals(kind);
  }
}
```

The record's Javadoc: four keys in this order; `kind` as `borrowed.json` names the lending version, which the
controller writes, never what a lender answers. In `ChatExchange.runBorrowed`:

```java
new Lender(lending.space(), lending.airlock(), lending.version(), lending.kind()),
```

Every test that builds a `Lender` gives `"airlock"` as its fourth argument (`Borrowed.AIRLOCK`).

- [ ] **Step 6: Run them, and see them pass**

Run: `./gradlew :apps:airlock:test --tests '*AuditConformanceTest*' --tests '*AuditLogTest*' --tests '*SealingConformanceTest*' --tests '*BorrowingConformanceTest*' --tests '*ExchangeAuditTest*' --tests '*AgentLoopServiceTest*' --tests '*SseStreamTest*' --tests '*AuditReportTest*'`
Also `./gradlew :libs:audit-report:test` (it reads `exchange-borrowed.json`).
Expected: PASS.

- [ ] **Step 7: The README**

`audit/`: the exchange line's `lender` is `space`, `airlock`, `version` and `kind`, in this order, `kind` `airlock` or
`connector` as `borrowed.json` names the lending version; a connector's call there has its tool server's id as
`data_source` and `null` for `rule_version`, `rules`, `obligations_hash` and `sql_hash`, which the schema's rule in
`tools.items` pins; `exchange-connector.json` among the examples; the new refusals in the list of what the runners
hold the schema to. `lending/borrowing.json`: the line's entry names its `lender`, `{space, airlock, version, kind}`.

- [ ] **Step 8: Commit**

```bash
./gradlew :apps:airlock:spotlessApply
git commit -s -m "feat: the exchange line names each lender's kind, and a connector's call there holds no rule" \
  conformance/cases/audit conformance/cases/lending/borrowing.json conformance/README.md \
  apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/audit/Lender.java \
  apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/ChatExchange.java \
  apps/airlock/src/test/java
```

---

### Task 4: The lender's kind on the asking line, Python *(guarantee: as Task 3)*

**After:** Task 3

**Files:**
- Modify: `apps/airlock-python/src/aisolate_airlock/audit.py` (`lender`, `_checked_lender`)
- Modify: `apps/airlock-python/src/aisolate_airlock/exchange.py` (`run_borrowed`)
- Modify: `apps/airlock-python/tests/conformance/{test_audit,test_sealing}.py`, `tests/test_audit_sink.py` and every
  other test that builds a lender (`grep -rln "lender(" apps/airlock-python/tests`)

**Interfaces:**
- Consumes: the schema, `exchange-connector.json` and the cases of Task 3.
- Produces: `audit.lender(space: str, airlock: str, version: str, kind: str) -> dict`, the dict
  `{"space", "airlock", "version", "kind"}` in that order; `ValueError` for a name that is no `str` and for a `kind`
  other than `borrowed.AIRLOCK` or `borrowed.CONNECTOR`.

- [ ] **Step 1: The tests first**

`test_audit.py` mirrors Task 3's schema refusals and validates (as it validates the connector's examples) and writes
`exchange-connector.json` from its events, as it writes `exchange-borrowed.json`. In `test_audit_sink.py`, where a
lender of a name that is no text is refused today:

```python
@pytest.mark.parametrize("names", [
    (None, "a", "v1", "airlock"), ("s", None, "v1", "airlock"), ("s", "a", None, "airlock"), ("s", "a", "v1", None),
    ("s", "a", "v1", "gateway"), ("s", "a", "v1", "Connector"),
])
def test_given_a_lender_without_one_of_its_four_or_another_kind_when_made_then_refused(names):
    # Act / Assert
    with pytest.raises(ValueError):
        audit.lender(*names)
```

and a `_lender` event dict of three keys (the old form) is refused when the line is built.

- [ ] **Step 2: Run them, and see them fail**

Run: `cd apps/airlock-python && uv run --frozen pytest tests/conformance/test_audit.py tests/conformance/test_sealing.py tests/conformance/test_borrowing.py tests/test_audit_sink.py -q`
Expected: FAIL: `lender()` takes three names; the lines lack `kind`.

- [ ] **Step 3: Implement**

```python
_LENDER_NAMES = ("space", "airlock", "version", "kind")


def lender(space: str, airlock: str, version: str, kind: str) -> dict:
    """``Lender``: … its four keys in this order: the lending airlock's space, its id, the label of the version the call
    went to, and ``kind``, ``airlock`` or ``connector``, as ``borrowed.json`` names the lending version, which the
    controller writes; never what a lender answers. …"""
    return _checked_lender({"space": space, "airlock": airlock, "version": version, "kind": kind})


def _checked_lender(given) -> dict:
    """``given`` as :func:`lender` makes it, a copy of its own for the line: a ``dict`` of exactly the four, in that
    order, each a ``str``, ``kind`` one of the controller's two words. ``ValueError`` otherwise."""
    if not isinstance(given, dict) or tuple(given) != _LENDER_NAMES:
        raise ValueError("a lender is its space, airlock, version and kind, in that order")
    for name in _LENDER_NAMES:
        if not isinstance(given[name], str):
            raise ValueError(f"a lender's {name} is no text")
    if given["kind"] not in (borrowed_file.AIRLOCK, borrowed_file.CONNECTOR):
        raise ValueError("a lender's kind is airlock or connector")
    return dict(given)
```

(`from aisolate_runtime import borrowed as borrowed_file`, as `exchange.py` imports it; `_checked_borrower` keeps
`_checked_version` and its three names.) The key-order check of Task 3 is the runner's here too. In
`run_borrowed`: `audit.lender(lending.space, lending.airlock, lending.version, lending.kind)`. Every test that builds a
lender passes `"airlock"`.

- [ ] **Step 4: Run them, and see them pass**

Run: `cd apps/airlock-python && uv run --frozen pytest -q`
Expected: PASS, the whole module.

- [ ] **Step 5: Commit**

```bash
git commit -s -m "feat(python): the exchange line names each lender's kind" \
  apps/airlock-python/src/aisolate_airlock/audit.py apps/airlock-python/src/aisolate_airlock/exchange.py \
  apps/airlock-python/tests
```

---

### Task 5: The form of a connector's result, Java *(guarantee: nothing from the server sets one of AIsolate's marks: no `self`, no labels, no rule)*

**Files:**
- Create: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/OutsideRows.java`
- Create: `conformance/cases/lending/outside-rows.json`
- Create: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/OutsideRowsConformanceTest.java`
- Create: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/OutsideRowsTest.java`
- Modify: `conformance/README.md` (Layout table; a section `lending/outside-rows.json`)

**Interfaces:**
- Produces: `record OutsideRows(ToolEvidence evidence, boolean more)` (package-private, in `domain.chat`) and
  `static OutsideRows read(String json)`: the rows when the text is in Decision 4's form, `more` its `truncated`;
  `null` for any other text, a text that is no JSON or nests past the reader's depth included. Never throws, never
  logs.

- [ ] **Step 1: Write `outside-rows.json`**

`{"description", "cases"}`; a case is `id`, `text` (the result text as the lending entry answers it) and `expect`:
`{"readable": false}`, or `{"readable": true, "more": <bool>, "row_count": <n>}`. The base text is
`{"entity":"search_minutes","row_count":2,"columns":["meeting","amount"],"rows":[{"meeting":"Board 2025-03","amount":78000.00},{"meeting":"Board 2025-06","amount":41000}],"truncated":false,"labels":null,"data_source":"archive"}`,
which is `ConnectorResults`' own text for two such records (Step 3 pins it). The cases are the base with one change:

| id | change | expect |
|---|---|---|
| `a-connectors-rows` | none | readable, more `false`, row_count 2 |
| `a-connectors-cut-rows` | `truncated` `true` | readable, more `true`, row_count 2 |
| `a-connectors-empty-result` | `ConnectorResults.empty("search_minutes","archive")`'s text | readable, more `false`, row_count 0 |
| `members-it-does-not-know` | plus `"outside": true, "kind": "airlock", "note": "x"` | readable, more `false` |
| `marks-absent` | without `labels` | readable |
| `marks-null` | plus `"rule_version":null,"rules":null,"sql_hash":null,"obligations_hash":null,"passages":null` | readable |
| `a-row-with-a-member-Self` | first row plus `"Self": true` | readable (only `self`, in its case, is AIsolate's) |
| `passages` | `ConnectorResults`' passages text for two passages | unreadable |
| `passages-beside-rows` | plus `"passages": ["Board 2025-03"]` | unreadable |
| `labels` | `"labels": {}` | unreadable |
| `labels-of-a-subject` | `"labels": {"subject": "meeting"}` | unreadable |
| `rule_version` | plus `"rule_version": "v1.58ea46666797"` | unreadable |
| `rules` | plus `"rules": []` | unreadable |
| `sql_hash` | plus `"sql_hash": ""` | unreadable |
| `obligations_hash` | plus `"obligations_hash": ""` | unreadable |
| `a-row-with-self-true` | first row plus `"self": true` | unreadable |
| `a-row-with-self-false` | first row plus `"self": false` | unreadable |
| `a-row-with-self-null` | first row plus `"self": null` | unreadable |
| `row-count-not-the-rows` | `row_count` 3 | unreadable |
| `row-count-as-text` | `row_count` `"2"` | unreadable |
| `row-count-as-a-decimal` | `row_count` `2.0` | unreadable |
| `truncated-absent` | without `truncated` | unreadable |
| `truncated-as-text` | `truncated` `"true"` | unreadable |
| `truncated-as-a-number` | `truncated` `1` | unreadable |
| `columns-not-an-array` | `columns` `"meeting"` | unreadable |
| `a-column-not-text` | `columns` `["meeting", 2]` | unreadable |
| `rows-not-an-array` | `rows` `{"meeting": "Board 2025-03"}` | unreadable |
| `a-row-not-an-object` | `rows` `["Board 2025-03", {"meeting":"Board 2025-06","amount":41000}]` | unreadable |
| `entity-not-text` | `entity` `null` | unreadable |
| `data-source-not-text` | `data_source` `null` | unreadable |
| `an-array` | the text `[]` | unreadable |
| `null` | the text `null` | unreadable |
| `not-json` | the text `rows` | unreadable |
| `nested-too-deep` | the base with `"note"` nested 600 arrays deep | unreadable |

- [ ] **Step 2: The runner**

```java
/** conformance/cases/lending/outside-rows.json: a connector's result as the asking pod reads it. */
class OutsideRowsConformanceTest {

  static Stream<Arguments> cases() { /* one Arguments per case, named by its id, as GoldenSetTest reads its files */ }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenAConnectorsResult_whenRead_thenItIsReadInItsOneFormOrNotAtAll(JsonNode c) {
    // Act
    OutsideRows read = OutsideRows.read(c.path("text").asString());

    // Assert
    JsonNode expect = c.path("expect");
    if (!expect.path("readable").booleanValue()) {
      assertThat(read).isNull();
      return;
    }
    assertThat(read).isNotNull();
    if (expect.has("more")) {
      assertThat(read.more()).isEqualTo(expect.path("more").booleanValue());
    }
    if (expect.has("row_count")) {
      assertThat(read.evidence().rowCount()).isEqualTo(expect.path("row_count").intValue());
      assertThat(read.evidence().rows()).hasSize(expect.path("row_count").intValue());
    }
  }
}
```

- [ ] **Step 3: The unit tests, the connector's own texts among them**

In `OutsideRowsTest`:

```java
@Test
void givenWhatAConnectorWritesForRows_whenRead_thenItIsReadableAsWritten() {
  // Arrange: two records, and 101, as a tool server would answer them
  ConnectorResults.Rows two = (ConnectorResults.Rows) ConnectorResults.convert("search_minutes", "archive", records(2));
  ConnectorResults.Rows cut = (ConnectorResults.Rows) ConnectorResults.convert("search_minutes", "archive", records(101));

  // Act
  OutsideRows readTwo = OutsideRows.read(two.text());
  OutsideRows readCut = OutsideRows.read(cut.text());

  // Assert: the same rows, decimals as written, and the cut said
  assertThat(readTwo.more()).isFalse();
  assertThat(RowsHash.of(readTwo.evidence().rows())).isEqualTo(two.rowsHash());
  assertThat(readCut.more()).isTrue();
  assertThat(readCut.evidence().rows()).hasSize(100);
  assertThat(OutsideRows.read(ConnectorResults.empty("search_minutes", "archive")).evidence().rows()).isEmpty();
}

@Test
void givenWhatAConnectorWritesForPassages_whenRead_thenItIsNotRows() {
  // Arrange
  ConnectorResults.Passages passages =
      (ConnectorResults.Passages) ConnectorResults.convert("search_minutes", "archive", text("The board met."));

  // Act / Assert: until plan T, an unreadable result
  assertThat(OutsideRows.read(passages.text())).isNull();
}

@Test
void givenTheBaseTextOfTheCases_whenAConnectorWritesTheSameRecords_thenItIsItsText() {
  // The conformance file's base text is the connector's own, so the cases test what a connector sends
  assertThat(((ConnectorResults.Rows) ConnectorResults.convert("search_minutes", "archive", minutes())).text())
      .isEqualTo(baseTextOf("outside-rows.json"));
}
```

`records(n)` is a `CallToolResult` JSON tree (`structuredContent` `{"minutes": [{"minute": 1}, …]}`), `text(s)` one
with one text block, `minutes()` the two records of the base text; all read with the numbers as written, as
`ConnectorResults`' callers read them. `baseTextOf` reads the case `a-connectors-rows`' `text`.

- [ ] **Step 4: Run them, and see them fail**

Run: `./gradlew :apps:airlock:test --tests '*OutsideRows*'`
Expected: compilation fails: no `OutsideRows`.

- [ ] **Step 5: Implement `OutsideRows`**

```java
/**
 * A connector's result, as the asking pod reads a lender of kind connector (design 5.6, 6.2): only in the one form a
 * connector writes rows, or not at all. In that form nothing in it is one of AIsolate's marks: no row holds self, and
 * no labels, rule, query or passages are there. Whose result it is comes from borrowed.json (Lender), never from here.
 *
 * <p>Logs nothing and throws nothing: everything it reads is a lender's text, and a parser's message quotes it.
 *
 * @param evidence the result, read as every result is ({@link ToolEvidence#read}), decimals as written
 * @param more the connector cut the result to its bounds ({@code truncated}), which the model is told
 */
record OutsideRows(ToolEvidence evidence, boolean more) {

  /** A rows result of a connector holds none of these, or holds each as null. */
  private static final List<String> NONE_OF = List.of("labels", "rule_version", "rules", "sql_hash", "obligations_hash", "passages");

  private static final JsonMapper TREE = JsonMapper.builder().build();

  /** The rows of the text when it is a connector's; else null. */
  static OutsideRows read(String json) {
    if (json == null) {
      return null;
    }
    try {
      JsonNode result = TREE.readTree(json);
      return ofAConnector(result) ? new OutsideRows(ToolEvidence.read(json), result.get("truncated").booleanValue()) : null;
    } catch (JacksonException unreadable) {
      // Its message quotes the text, which holds rows: dropped here, never logged nor passed on
      return null;
    }
  }

  private static boolean ofAConnector(JsonNode result) {
    if (result == null || !result.isObject()) {
      return false;
    }
    for (String mark : NONE_OF) {
      JsonNode member = result.get(mark);
      if (member != null && !member.isNull()) {
        return false;
      }
    }
    JsonNode columns = result.get("columns");
    JsonNode rows = result.get("rows");
    JsonNode rowCount = result.get("row_count");
    JsonNode truncated = result.get("truncated");
    if (!isString(result.get("entity")) || !isString(result.get("data_source"))
        || truncated == null || !truncated.isBoolean()
        || columns == null || !columns.isArray() || rows == null || !rows.isArray()) {
      return false;
    }
    for (JsonNode column : columns) {
      if (!column.isString()) {
        return false;
      }
    }
    for (JsonNode row : rows) {
      // Whatever its value: self is the asking person's own row, which no outside server may mark
      if (!row.isObject() || row.has("self")) {
        return false;
      }
    }
    return rowCount != null && rowCount.isIntegralNumber() && rowCount.canConvertToInt()
        && rowCount.intValue() == rows.size();
  }

  private static boolean isString(JsonNode node) {
    return node != null && node.isString();
  }
}
```

(`TREE`'s depth limit is Jackson's default, which `ToolEvidence`'s reader and the Python reader's 500 levels match;
if the case `nested-too-deep` reads in Java, set the builder's `StreamReadConstraints` max nesting depth to 500, as
`ToolEvidence`'s Javadoc names it.)

- [ ] **Step 6: Run them, and see them pass**

Run: `./gradlew :apps:airlock:test --tests '*OutsideRows*'`
Expected: PASS.

- [ ] **Step 7: The README**

The Layout table gains `cases/lending/outside-rows.json` | a connector's result as the asking pod reads it: Decision 4's
form, `more` its `truncated`, anything else unreadable | `OutsideRows.read` | `apps/airlock` `OutsideRowsConformanceTest`
| `apps/airlock-python/tests/conformance/test_outside_rows.py` (`evidence.outside_rows`). A section
`## lending/outside-rows.json` says the case's shape, the form member by member, that other members are ignored, and
that the base text is `ConnectorResults`' own for its two records (`OutsideRowsTest` holds that).

- [ ] **Step 8: Commit**

```bash
./gradlew :apps:airlock:spotlessApply
git commit -s -m "feat: a connector's result is read in the one form a connector writes rows, or not at all" \
  conformance/cases/lending/outside-rows.json conformance/README.md \
  apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/OutsideRows.java \
  apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/OutsideRowsConformanceTest.java \
  apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/OutsideRowsTest.java
```

---

### Task 6: The form of a connector's result, Python *(guarantee: as Task 5)*

**After:** Task 5

**Files:**
- Modify: `apps/airlock-python/src/aisolate_airlock/evidence.py`
- Create: `apps/airlock-python/tests/conformance/test_outside_rows.py`

**Interfaces:**
- Consumes: `outside-rows.json` (Task 5).
- Produces: `ToolEvidence.of(node: dict) -> ToolEvidence` (what `parse` builds from its node, factored out; `parse`
  calls it); `@dataclass(frozen=True) class OutsideRows: evidence: ToolEvidence; more: bool`;
  `outside_rows(text: str | None) -> OutsideRows | None`: never raises, never logs.

- [ ] **Step 1: The runner**

```python
CASES = case_file("lending/outside-rows.json")  # as the other runners read theirs


@pytest.mark.parametrize("case", CASES, ids=[c["id"] for c in CASES])
def test_given_a_connectors_result_when_read_then_it_is_read_in_its_one_form_or_not_at_all(case):
    # Act
    read = evidence.outside_rows(case["text"])

    # Assert
    expect = case["expect"]
    if not expect["readable"]:
        assert read is None
        return
    assert read is not None
    if "more" in expect:
        assert read.more is expect["more"]
    if "row_count" in expect:
        assert read.evidence.row_count == expect["row_count"]
        assert len(read.evidence.rows) == expect["row_count"]
```

- [ ] **Step 2: Run it, and see it fail**

Run: `cd apps/airlock-python && uv run --frozen pytest tests/conformance/test_outside_rows.py -q`
Expected: FAIL: no `outside_rows`.

- [ ] **Step 3: Implement**

```python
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
    reader's depth included. Never raises, never logs: everything it reads is a lender's text."""
    if not isinstance(text, str):
        return None
    try:
        node = jsonw.read_text(text)
    except (ValueError, RecursionError):
        return None
    return OutsideRows(ToolEvidence.of(node), node["truncated"]) if _of_a_connector(node) else None


def _of_a_connector(node: Any) -> bool:
    if not isinstance(node, dict) or any(node.get(mark) is not None for mark in _NONE_OF):
        return False
    columns, rows, row_count = node.get("columns"), node.get("rows"), node.get("row_count")
    if (not isinstance(node.get("entity"), str) or not isinstance(node.get("data_source"), str)
            or not isinstance(node.get("truncated"), bool) or not isinstance(columns, list)
            or not isinstance(rows, list)):
        return False
    if not all(isinstance(column, str) for column in columns):
        return False
    # Whatever its value: self is the asking person's own row, which no outside server may mark
    if not all(isinstance(row, dict) and "self" not in row for row in rows):
        return False
    return isinstance(row_count, int) and not isinstance(row_count, bool) and row_count == len(rows)
```

- [ ] **Step 4: Run it, and see it pass**

Run: `cd apps/airlock-python && uv run --frozen pytest tests/conformance/test_outside_rows.py tests/conformance/test_borrowing.py -q`
Expected: `test_outside_rows.py` PASS (`test_borrowing.py` as after Task 4).

- [ ] **Step 5: Commit**

```bash
git commit -s -m "feat(python): a connector's result is read in the one form a connector writes rows, or not at all" \
  apps/airlock-python/src/aisolate_airlock/evidence.py apps/airlock-python/tests/conformance/test_outside_rows.py
```

---

### Task 7: The exchange reads a connector's rows, Java *(guarantee: the kind is borrowed.json's; nothing from the server sets a mark; an airlock's result is read and judged as before)*

**After:** Task 1, Task 3, Task 5

**Files:**
- Modify: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/ChatExchange.java` (`callTool`,
  `addEvidence`)
- Modify: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/ChatEvent.java` (`Evidence`)
- Modify: `conformance/cases/lending/borrowing.json`
- Modify: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/conformance/BorrowingConformanceTest.java`
- Modify: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/AgentLoopServiceTest.java` and the
  tests that build a `ChatEvent.Evidence` (`grep -rln "ChatEvent.Evidence(" apps/airlock/src/test`),
  `AuditConformanceTest` (its events)
- Modify: `conformance/README.md` (lending/borrowing.json)

**Interfaces:**
- Consumes: `Lender.connector()` (Task 3), `OutsideRows.read` (Task 5), `Grounding.Rows(…, boolean outside)` (Task 1).
- Produces: `ChatEvent.Evidence(String id, String callId, String tool, String entity, int rowCount, List<String>
  columns, String ruleVersion, List<String> rules, String sqlHash, String dataSource, boolean outside, @JsonIgnore
  String obligationsHash, @JsonIgnore String rowsHash)`, `outside` written to the browser after `data_source`.
- Produces: the text a connector's result is shown to the model as, `{"evidence_id","row_count","more","rows"}` with
  `more` only when `true`.

- [ ] **Step 1: The shared inputs of `borrowing.json`**

- `borrowed` gains a third entry, after `hr-contracts`: `{"space":"records","airlock":"archive","version":"v1",
  "kind":"connector","url":"http://records-archive-v1-airlock:8082/lending/mcp",
  "secret":"Ym9ycm93aW5nIGNvbmZvcm1hbmNlIHNlY3JldCAjMDM","tools":["search_minutes"]}` (the secret is the base64url of
  `borrowing conformance secret #03`). No earlier case changes: the shared version lists no tool of `archive`, so it
  is never listed or called there.
- `lenders.archive`: `list` `{"result": {"tools": [{"name": "search_minutes", "description": "Search the board's
  minutes.", "inputSchema": {"type": "object", "properties": {"query": {"type": "string"}}}}]}}`; `calls.search_minutes`
  the rows of three minutes as the connector answers them: `{"result": {"content": [{"type": "text", "text": <T>}],
  "structuredContent": <T parsed>, "isError": false}, "server_result": <S>}`, where `S` is the tool server's
  `CallToolResult` (`structuredContent` `{"minutes": [Task 3's three minutes]}`, and the same JSON in one text block)
  and `T` is `ConnectorResults.convert("search_minutes", "archive", S).text()`, `ConnectorEntry`'s answer of a call.
- `event_keys.evidence` gains `outside`, after `data_source`.

- [ ] **Step 2: The cases**

Each case lists `tools` `["estimate_cost", "archive/search_minutes", "budget/read_budget"]` unless it says otherwise;
`requests` as `a-borrowed-call` gives them (the lists of `archive` and `budget`, then each call), the archive's to its
address with its secret; the line's entry of a connector's call
`{"name": "archive/search_minutes", "lender": {"space": "records", "airlock": "archive", "version": "v1", "kind":
"connector"}, "args": …, "data_source": "archive", "rows": n, "rule_version": null, "rules": null, "obligations_hash":
null, "sql_hash": null, "rows_hash": <its hash>, "error": null}`.

| id | The model, and what the lenders answer when not the shared | expect |
|---|---|---|
| `a-connectors-rows` | calls `archive__search_minutes` `{"query": "travel"}`, then answers "Your travel came to {f1}." with f1 cell ev-1 r1 amount, about `{"subject": "self", "period": "2019", "unit": "JPY"}` | `told` the exact text `{"evidence_id":"ev-1","row_count":3,"rows":[{"row":"r1",…}…]}` (no `more`); the evidence event `data_source` `archive`, `rule_version`, `rules` and `sql_hash` `null`, `outside` `true`; done: f1 `sourced`, display `78,000`, answer `Your travel came to 78,000.`; the line's entry as above |
| `a-connectors-cut-rows` | the call answered `ConnectorResults`' text of 101 records `{"minute": i}` (its `server_result` given), then answers "{f1} minutes." with f1 cell ev-1 r1 minute | `told` `{"starts_with": "{\"evidence_id\":\"ev-1\",\"row_count\":100,\"more\":true,\"rows\":[{\"row\":\"r1\""}`; f1 `sourced` |
| `the-same-claim-on-an-airlocks-rows` | calls `archive__search_minutes`, then `budget__read_budget` `{"department": "Finance"}`, then answers "{f1} and {f2}." with f1 cell ev-1 r1 amount and f2 cell ev-2 r4 budget, each about `{"subject": "self"}` | f1 `sourced`; f2 `mismatch` (budget's rows carry `labels: null` and are an airlock's: judged as before); ev-2's evidence `outside` `false`; the line's budget entry's lender `kind` `airlock` |
| `the-kind-is-the-files` | budget's call answered its shared result plus `"truncated": true, "outside": true, "kind": "connector"`; the model calls `budget__read_budget`, then answers f1 cell ev-1 r1 budget about `{"subject": "self"}` | `told` with no `more`; the evidence `outside` `false`, `rule_version` budget's; f1 `mismatch`; the line's lender `kind` `airlock` with budget's rule fields |
| `a-connectors-passages` | the call answered `ConnectorResults`' passages text of two text blocks (its `server_result` given) | a `tool_error` `failed` for `call-1`; `told` `Error: the tool server returned an unreadable result`; answer `I don't know`; the line's entry its name, its connector lender, `error` `failed`, the rest `null` |
| `a-connectors-row-with-self` | the call answered the shared `T` with `"self": true` in its first row and the marker `outside-marker-7f3a` as that row's `meeting` | as `a-connectors-passages`; no event and no line holds `outside-marker-7f3a` |
| `a-connectors-result-with-labels` | the call answered `T` with `"labels": {"subject": "person"}` | as `a-connectors-passages` |
| `a-connectors-empty-result` | the call answered `ConnectorResults.empty`'s text (its `server_result` the server's empty `structuredContent` `{"minutes": []}`) | an evidence of `row_count` 0, `outside` `true`; answer `I don't know` |
| `a-connectors-failed-call` | the call answered `{"result": {"content": [{"type": "text", "text": "the tool server rejected the request"}], "isError": true}}` | `tool_error` `failed`; `told` `Error: the tool server rejected the request`; the line's entry keeps its connector lender, `data_source` `null`, `error` `failed` |
| `outside-is-false-for-the-rest` | `tools` `["estimate_cost", "hr-contracts/read_headcount"]`, a context-preparation `passage`; the version's own `estimate_cost` called, then `hr-contracts__read_headcount` | each evidence event (the passage's, the own tool's, hr-contracts') has `outside` `false` |

- [ ] **Step 3: The runner: the connector's answers pinned to what a connector writes**

In `BorrowingConformanceTest`:

```java
static Stream<Arguments> connectorAnswers() {
  // Every answer of a lender in the file or a case that holds server_result: the shared one, and each case's
}

@ParameterizedTest(name = "{0}")
@MethodSource("connectorAnswers")
void givenAConnectorsAnswerInTheCases_whenItsServersResultIsConverted_thenItIsThatAnswer(
    String where, JsonNode answer) {
  // Arrange: the server's result, its numbers as written, as the connector's client reads it
  JsonNode server = numbersAsWritten(answer.path("server_result"));

  // Act
  ConnectorResults.Converted converted = ConnectorResults.convert("search_minutes", "archive", server);

  // Assert: the text and the structured content the case answers are the connector's own
  String text = switch (converted) {
    case ConnectorResults.Rows rows -> rows.text();
    case ConnectorResults.Passages passages -> passages.text();
    case ConnectorResults.Failed failed -> throw new AssertionError(where + " is no connector's answer");
  };
  assertThat(text).isEqualTo(answer.path("result").path("content").get(0).path("text").asString());
  assertThat(numbersAsWritten(answer.path("result").path("structuredContent"))).isEqualTo(numbersAsWritten(JSON.readTree(text)));
}
```

`numbersAsWritten` reads (or re-reads) a tree with `ConnectorResults`' own reader settings,
`USE_BIG_DECIMAL_FOR_FLOATS` on and `JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES` off, so `78000.00` stays
`78000.00`. The Python runner reads no `server_result`. The case `a-connectors-row-with-self` also asserts, in this runner, that
the pod's captured output holds no `outside-marker-7f3a` (as the class captures output for its other checks, or with
`OutputCaptureExtension`).

- [ ] **Step 4: The unit tests in `AgentLoopServiceTest`**

```java
@Test
void givenACutConnectorResult_whenTheModelRepeatsTheCall_thenTheRepeatSaysMoreAndTheConnectorIsAskedOnce() {
  // Arrange: a lending of kind connector answering a cut result; the model calls it twice with the same arguments
  // Act: the exchange
  // Assert: the second tool message is REPEATED_CALL's sentence, then the first text, which holds "more":true; the
  // lender received one tools/call
}

@Test
@ExtendWith(OutputCaptureExtension.class)
void givenAConnectorResultInAnotherForm_whenCalled_thenNothingOfItIsLoggedShownOrKept(CapturedOutput output) {
  // Arrange: a lending of kind connector whose call answers rows with self, the marker in a row
  // Act: the exchange
  // Assert: the model's tool message is "Error: the tool server returned an unreadable result"; no evidence event;
  // the marker in no event, in the line and in the output
}
```

(Build the lending as the class's other borrowed tests do, with `kind` `connector`.)

- [ ] **Step 5: Run them, and see them fail**

Run: `./gradlew :apps:airlock:test --tests '*BorrowingConformanceTest*' --tests '*AgentLoopServiceTest*'`
Expected: FAIL: no `outside` key; `told` without `more`; the passages, `self` and labels cases read as rows.

- [ ] **Step 6: Implement `ChatEvent.Evidence.outside`**

Add `boolean outside` after `dataSource` in `ChatEvent.Evidence`, with its Javadoc: the result is an outside tool
server's, through a connector, as `borrowed.json` names its lender; `false` for every other evidence. `addEvidence`
(a handler's passages) passes `false`.

- [ ] **Step 7: Implement the reading in `callTool`**

Replace the reading of the result, before the evidence id is taken:

```java
String evidenceJson = call.apply(toolArguments);
// The lender's kind is borrowed.json's, read as the exchange opened: never the result's
boolean outside = lender != null && lender.connector();
ToolEvidence returned;
boolean more = false;
if (outside) {
  // A connector's result in its one form, or none: nothing in it may set one of AIsolate's marks
  OutsideRows read = OutsideRows.read(evidenceJson);
  if (read == null) {
    return unreadableResult(callId, toolName, lender);
  }
  returned = read.evidence();
  more = read.more();
} else {
  returned = ToolEvidence.read(evidenceJson);
  if (returned == null) {
    // The text null reads as no evidence at all: no more readable than text that is no JSON
    return unreadableResult(callId, toolName, lender);
  }
}
```

Then: the `ChatEvent.Evidence` gets `outside` after `returned.dataSource()`; the `Grounding.Rows` gets
`outside || returned.labels() == null ? ToolEvidence.Labels.NONE : returned.labels()` and `outside` as its last
argument; the text for the model:

```java
Map<String, Object> forModel = new LinkedHashMap<>();
forModel.put("evidence_id", evidenceId);
forModel.put("row_count", returned.rowCount());
if (more) {
  // Before the rows, so the model reads it before the list: a cut list is not the whole (design 6.1)
  forModel.put("more", true);
}
forModel.put("rows", shownRows);
```

`toolResultsForModel` and `answeredCalls` keep this text, so the repeat, the answer-now message (`ANSWER_NOW`) and the
asks for the answer format repeat it. The `retained` evidence for the verifiers stays as it is (design 6.4). The class's Javadoc of `runBorrowed`
gains: a connector's result is read by `OutsideRows`, by the lender's kind.

- [ ] **Step 8: Run them, and see them pass**

Run: `./gradlew :apps:airlock:test --tests '*BorrowingConformanceTest*' --tests '*AgentLoopServiceTest*' --tests '*AuditConformanceTest*' --tests '*SseStreamTest*' --tests '*ChatAnswerTest*' --tests '*GoldenSetTest*'`
Expected: PASS, every earlier case of `borrowing.json` unchanged but for `outside` on its evidence events.

- [ ] **Step 9: The README**

`lending/borrowing.json`: the shared `borrowed` holds a third lending, `archive` of `records`, kind `connector`, the
connector of `search_minutes`, which the shared version does not list; a call answer may hold `server_result`, the tool
server's result, which the Java runner converts with `ConnectorResults` and finds equal to the answer (the Python runner
does not read it); `event_keys.evidence` holds `outside`. What is pinned gains a bullet **A connector's rows** naming the
ten cases: the kind is `borrowed.json`'s; the result read in Decision 4's form, anything else `failed` and unreadable;
`"more": true` after `row_count` when cut; `outside` `true` on its evidence and `false` on every other; a claim of whom,
when or unit on its rows not judged, the same claim on an airlock's judged; its call on the line with `kind`
`connector`, the tool server as `data_source` and no rule.

- [ ] **Step 10: Commit**

```bash
./gradlew :apps:airlock:spotlessApply
git commit -s -m "feat: the asking pod reads a connector's rows by its lender's kind, says more when cut, and marks the evidence outside" \
  conformance/cases/lending/borrowing.json conformance/README.md \
  apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/ChatExchange.java \
  apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/ChatEvent.java \
  apps/airlock/src/test/java
```

---

### Task 8: The exchange reads a connector's rows, Python *(guarantee: as Task 7)*

**After:** Task 2, Task 4, Task 6, Task 7

**Files:**
- Modify: `apps/airlock-python/src/aisolate_airlock/exchange.py` (`_run`, `add_evidence`)
- Modify: `apps/airlock-python/tests/conformance/test_borrowing.py` (only if it must read `event_keys` or a case member
  it ignores today), `apps/airlock-python/tests/test_borrowing_pod.py`, and the tests that build an evidence event dict

**Interfaces:**
- Consumes: the lender dict's `kind` (Task 4), `evidence.outside_rows` (Task 6), `Rows(…, outside=)` (Task 2), the
  cases of Task 7.
- Produces: the evidence event's `"outside"` after `"data_source"`; the model's text as Task 7's.

- [ ] **Step 1: The tests in `test_borrowing_pod.py`**

The two of Task 7's Step 4, in Python: a cut connector result repeated (the repeat holds `"more":true`, the lender
received one `tools/call`); a connector result with `self` and the marker (the model told the unreadable sentence, no
evidence event, the marker in no event, in the line and in `caplog`/`capsys`).

- [ ] **Step 2: Run them, and see them fail**

Run: `cd apps/airlock-python && uv run --frozen pytest tests/conformance/test_borrowing.py tests/test_borrowing_pod.py -q`
Expected: FAIL as Task 7's Step 5.

- [ ] **Step 3: Implement**

In `_run`, the reading of the text after the call:

```python
            # The lender's kind is borrowed.json's, read as the exchange opened: never the result's
            outside = lender is not None and lender["kind"] == borrowed_file.CONNECTOR
            more = False
            if outside:
                # A connector's result in its one form, or none: nothing in it may set one of AIsolate's marks
                read = outside_rows(text)
                if read is None:
                    return self._unreadable(call_id, name, lent)
                returned, more = read.evidence, read.more
            else:
                try:
                    returned = ToolEvidence.parse(text)
                except ValueError:
                    return self._unreadable(call_id, name, lent)
```

`_unreadable(call_id, name, lent)` is today's `except ValueError` branch (the failure counted, the `tool_error`
`failed` emitted with `_data_source` `None` and the lender, the fixed sentence returned), moved into a method with its
comment. Then: `for_browser` gains `"outside": outside` after `"data_source"`; `Rows(…, Labels.NONE if outside else
returned.labels, by_handle, outside=outside)`; the model's text:

```python
            shown = jsonw.dumps({"evidence_id": evidence_id, "row_count": returned.row_count,
                                 # Before the rows, so the model reads it before the list (design 6.1)
                                 **({"more": True} if more else {}), "rows": shown_rows})
```

`add_evidence`'s event gains `"outside": False` after `"data_source"`.

- [ ] **Step 4: Run them, and see them pass**

Run: `cd apps/airlock-python && uv run --frozen pytest -q`
Expected: PASS, the whole module, every conformance runner among it.

- [ ] **Step 5: Commit**

```bash
git commit -s -m "feat(python): the asking pod reads a connector's rows by its lender's kind, says more when cut, and marks the evidence outside" \
  apps/airlock-python/src/aisolate_airlock/exchange.py apps/airlock-python/tests
```

---

### Task 9: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8

**Files:**
- Modify: `docs/verification.md`, `docs/audit.md`, `docs/api.md`, `docs/lending.md`, `docs/connectors.md`,
  `docs/security.md`

**Interfaces:**
- Consumes: what Tasks 1 to 8 built; the design's sections 6.2, 6.3, 7 and 10 for the words.

- [ ] **Step 1: Write each page's change**

- `docs/verification.md`: a section **Rows from an outside tool server** (after **The labels**): a connector's rows
  carry no labels; a figure cites a cell and AIsolate writes the value in, as always; whom a row is about (a name or
  `self`), its period and its unit are neither confirmed nor refused, and why (6.2); what is still checked (the
  reference, `concept` against the column's name, the words beside the figure, a ranking, a table); a computation cannot
  tell mixed units; a text that looks like a number is text; no outside row is the person's own; an airlock's rows are
  judged as always, labels or none. **What is proven, and what is not** gains the outside row's line (10: "for an
  outside row, the reference and the value alone"). **The golden set** names `connector-rows.json` and its count.
- `docs/audit.md`, **A borrowed call**: `lender` is `space`, `airlock`, `version` and `kind` (`airlock` or
  `connector`, as `borrowed.json` names the lending version); a connector's call on the exchange line has its tool
  server's id as `data_source` and `null` rule fields; its example line updated with `kind`.
- `docs/api.md`, the chat's `evidence` event: `outside` (`true` for an outside tool server's result, through a
  connector; `false` otherwise), in the field list and in the example at line ~467.
- `docs/lending.md`: the bullet **A connector lends as a chat version does**: its last two sentences become what the
  borrowing pod does now: it reads a connector's rows by the kind `borrowed.json` gives (Decision 4's form, anything
  else a failed call), judges no claim of whom, when or unit on them, tells the model when a result was cut, and reads
  a result with passages as an unreadable result until a later release. **The audit trail**: the borrowing airlock's
  line names each call's `lender` with its `kind`.
- `docs/connectors.md`, **What the borrowing team sees now**: rewrite it: rows read and cited, the claims not judged,
  `more`, `outside` on the evidence, passages a failed call (`failed`, "the tool server returned an unreadable result")
  until a later release; **The audit trail**: the asking line's `kind` and `data_source`.
- `docs/security.md`: **A borrowed call on the exchange line**: the lender's `kind`; **What a connector changes**: the
  row "Every figure's subject, period and unit are checked" → "for an outside row, the reference and the value alone"
  (10), if the table there does not hold it yet; the residual risk of rows without labels, if absent (11).

- [ ] **Step 2: Check the words**

Run: `grep -rn -i "application\|\bapp\b\|\bturn\b" docs/verification.md docs/audit.md docs/api.md docs/lending.md docs/connectors.md docs/security.md | grep -v "application/json\|application users\|application/problem"`
Expected: no new hit in the lines this task wrote.

- [ ] **Step 3: Commit**

```bash
git commit -s -m "docs: an outside row's claims are not judged, the lender's kind and the outside evidence" \
  docs/verification.md docs/audit.md docs/api.md docs/lending.md docs/connectors.md docs/security.md
```

---

### Task 10: The version, the suites, the final review and the merge request

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9

**Files:**
- Modify: `gradle.properties` (`version=`)

- [ ] **Step 1: The version**

`version=` one above `origin/main`'s at this moment (0.1.64 when this plan was written: 0.1.65).

```bash
git commit -s -m "chore: bump the version to 0.1.65" gradle.properties
```

- [ ] **Step 2: The suites**

Run: `./gradlew spotlessCheck test` and `./gradlew pythonTest`
Expected: PASS. A failure is read before anything is pushed; the known flake is compared with `--rerun`.

- [ ] **Step 3: The final review (this session's own)**

Against `git diff origin/main...HEAD`: each marked task again (1 to 8) against the design's sections it implements
(5.6, 6.1's `more` and "only from a connector", 6.2, 6.3, 6.4, 7, 10), the Global Constraints' five rules one by one,
and the promises of section 12 this plan keeps: "Nothing from the server sets one of AIsolate's marks" (a row of a
connector is never the person's own: Tasks 1, 2, 5 to 8), and the conformance cases of section 12's list that are this
plan's ("rows wholly without labels", "`about` claims on a connector's rows", "the truncated mark"). The rest of
section 12 is plan R's (kept), plan T's or plan U's: say so in the merge request. Fix what is found, as a commit of its
own, and name each finding and what became of it in the merge request.

- [ ] **Step 4: The merge request**

`glab mr list -R aisolate/aisolate` first: one live pipeline in the repository. Push the branch and open the merge
request from this checkout, titled `feat: the asking side reads a connector's rows`, its description naming the
guarantees it touches (the kind is the controller's word; nothing from the server sets one of AIsolate's marks; an
airlock's rows are judged as before; the audit line's `kind` and a connector's call without a rule), the decisions to
confirm (2, 3, 9), the conformance files added (`grounding/connector-rows.json`, `lending/outside-rows.json`,
`audit/exchange-connector.json`) and changed, the final review's findings, and that no chart change is needed. It
merges only when Federico Cavalieri asks; auto-merge through the API needs the head `sha`
(`glab api -X PUT "projects/aisolate%2Faisolate/merge_requests/<iid>/merge?auto_merge=true&sha=<head>"`).

- [ ] **Step 5: The hub and the handoff**

`cm progress plan link --mr <url>` if the plan is not linked yet; once merged, `cm handoff done H111 --outcome "…"`
(at most 500 characters: what was delivered and the merge request's full URL).
