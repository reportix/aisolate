# Declared Group Columns Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A computed figure, or an aggregate's row, may be named after a group only when the group is the value of a column the entity declares as one.

**Architecture:** A mark on the SDK's `Column` (beside `fact`) becomes a list in the labels both tool servers send (`labels.groups`), and both airlocks' grounding reads group names from those columns alone. The path is the one `fact` / `facts` already takes, file by file.

**Tech Stack:** Java 25 (Gradle, JUnit, AssertJ, Jackson 3), Python 3.13 (uv, pytest), JSON golden cases shared by both languages.

**Spec:** `docs/superpowers/specs/2027-01-01-declared-group-columns-design.md`

## Global Constraints

- Java and Python behave alike, status and reason, word for word. Golden cases come first.
- Names: Java `Column.group`, `Column.asGroup()`; Python `Column(group=True)`, `Column.with_group()`; `groups` in `Result.Labels`, in Python's `Labels` and on the wire; `"group": true` in the manifest.
- Refusal text: `column <name> is a number: only a text column can be a group`.
- `groups` and `"group"` are written only when there is something to write; absent or null is read as none.
- New record components and dataclass fields go **last**; every constructor that exists today stays.
- No reason text changes. `auditor` and `company-planning` declare nothing; `account_owner` and `position` are not declared.
- Commits: `git commit -s`, ending `Co-Authored-By: Claude Opus 5.6 <noreply@anthropic.com>`. Formatting: `./gradlew spotlessApply` before each.
- Never two Gradle runs at once in this checkout.

## Review Focus

Each is pinned by the task in brackets.

1. A person for whom the group column is masked or hidden: no group label, so the total is a mismatch and `****` names nothing [Task 2, step 1].
2. A figure over an aggregate's row and ordinary rows of the same department: computed [Task 4, case 7].
3. An aggregate's row whose group is null (rows with no department), named after a department: mismatch [Task 4, case 10].
4. An aggregate without `group_by`, or by an undeclared column: no `groups` label, and no name passes [Task 2, step 1; Task 4, case 11].
5. A project built with the mark must start in its pod: the manifest and the code agree, and one with the mark removed from the manifest does not pass [Task 3, step 1].

---

### Task 1: The mark and the label in both SDKs

**Files:**
- Modify: `libs/sdk/src/main/java/com/reportix/aisolate/sdk/Column.java`, `Result.java`
- Modify: `libs/sdk-python/src/aisolate/tools.py` (`Column`, `Labels`)
- Test: `libs/sdk/src/test/java/com/reportix/aisolate/sdk/ColumnTest.java`, `ResultTest.java`, `libs/sdk-python/tests/test_tools.py`

**Interfaces:**
- Produces (Java): canonical `Column(String name, String expression, Type type, String unit, String unitColumn, Integer decimals, boolean fact, boolean group)`; `boolean group()`; `Column asGroup()`; canonical `Result.Labels(…, String function, List<String> facts, List<String> groups)`. Kept: `Column` of 3, 6 and 7 arguments; `Labels` of 8 and 9.
- Produces (Python): `Column.group: bool = False` (last field), `Column.with_group() -> Column`, `Labels.groups: tuple[str, ...] = ()` (last field).

- [ ] **Step 1: Write the failing tests.** Java, beside the `fact` tests they mirror:

```java
void givenNumberColumn_whenMarkedAGroup_thenIllegalArgument()
  // new Column("year", "b.year", NUMBER, null, null, null, false, true) and year.asGroup() both throw
  // IllegalArgumentException "column year is a number: only a text column can be a group"
void givenTextColumn_whenAsGroup_thenAGroupThroughEveryWitherAndNothingElseChanged()
  // department.group() is false; asGroup() equals new Column("department", "e.department", TEXT, null, null, null, false, true);
  // withUnit, withUnitFrom, withDecimals and asFact on it all keep group(); asFact().asGroup() is both
void givenTheConstructorsBeforeGroups_whenAColumnIsBuilt_thenItIsNoGroup()
  // the 3-, 6- and 7-argument constructors: group() false, fact() as passed
void givenTheLabelsConstructorsBeforeGroups_whenLabelsAreBuilt_thenTheyListNoGroups()   // ResultTest: 8 and 9 arguments
```

Python, in `test_tools.py`: `test_given_number_column_when_marked_a_group_then_value_error` (constructor and `with_group()`, same message), `test_given_text_column_when_with_group_then_a_group_and_nothing_else_changed` (equals `Column("department", "e.department", TEXT, group=True)`; `.with_fact()` on it keeps `group`), and in `test_given_lists_when_result_and_labels_made_then_held_as_tuples` add `groups=["department"]` held as `("department",)` and `Labels().groups == ()`.

- [ ] **Step 2: Watch them fail.** `./gradlew :libs:sdk:test` → compile error, no `asGroup`. `cd libs/sdk-python && uv run --frozen pytest -q tests/test_tools.py` → 3 failed.
- [ ] **Step 3: Implement** the interfaces above. Javadoc and docstring of the mark: a text column whose value names a group the row belongs to (a department, an industry); a figure over rows that share it may be about it; not a person's name. `Labels.groups`: the readable group columns in column order; for an aggregate the grouping column when it is one.
- [ ] **Step 4: Watch them pass.** Same two commands → BUILD SUCCESSFUL; all passed.
- [ ] **Step 5: Commit** `feat(sdk): a column can be marked a group`.

### Task 2: Both tool servers send `labels.groups`

**After:** Task 1

**Files:**
- Modify: `apps/tool-server/src/main/java/com/reportix/aisolate/toolserver/domain/sql/SqlCompiler.java` (`readLabels`, `aggregateLabels`), `…/application/GovernedToolsConfig.java` (`LabelsJson`)
- Modify: `apps/tool-server-python/src/aisolate_tool_server/sql.py` (`_read_labels`, `_aggregate_labels`), `governed.py` (`result_json`)
- Modify: `docs/develop.md` (the labels' list in "Write handlers")
- Test: `apps/tool-server/src/test/java/com/reportix/aisolate/toolserver/domain/sql/SqlCompilerTest.java`, `apps/tool-server-python/tests/conformance/test_sql_safety.py`

**Interfaces:**
- Consumes: Task 1's `Column.group` / `Labels.groups`.
- Produces: the wire member `labels.groups`, an array of column names after `facts`, absent when empty.

- [ ] **Step 1: Write the failing tests**, in both files, over one entity `STAFF` = `hr.staff`, row key `id`: `id` number, `department` text group, `site` text group, `position` text, `salary` number.

```
read, hidden/masked → groups:  none/none → [department, site];  department/none → [site];
                               none/site → [department];        department/site → member absent
aggregate avg(salary) by department → groups [department];  by position → absent;  without group_by → absent
```

Names: `givenGroupColumns_whenCompileRead_thenLabelsListTheReadableOnesOnlyWhenAny`, `givenAnAggregate_whenCompiled_thenItsGroupingColumnIsAGroupOnlyWhenDeclared`; Python `test_given_group_columns_when_read_then_labels_list_the_readable_ones_only_when_any`, `test_given_an_aggregate_when_compiled_then_its_grouping_column_is_a_group_only_when_declared`. Assert `labels.groups()` and the written JSON (`GovernedToolsConfig.RESULT_JSON`, `result_json`), as the `facts` tests beside them do.

- [ ] **Step 2: Watch them fail.** `./gradlew :apps:tool-server:test --tests '*SqlCompilerTest*'` and `cd apps/tool-server-python && uv run --frozen pytest -q tests/conformance/test_sql_safety.py` → the new tests fail, `groups` empty or absent.
- [ ] **Step 3: Implement.** Java's `LabelsJson` gains `@JsonInclude(NON_EMPTY) List<String> groups()`; Python's `result_json` writes `groups` after `facts` only when there are any. The comment above each says so for both members.
- [ ] **Step 4: Watch the module's whole suite pass.** `./gradlew :apps:tool-server:test` → BUILD SUCCESSFUL; `cd apps/tool-server-python && uv run --frozen pytest -q` → all passed (the existing `sql-safety` and `rules` cases prove that a result without groups is written as before).
- [ ] **Step 5: Docs.** In `docs/develop.md` the labels read `{row_key, subject, period, units, unit_columns, decimals, masked, function, facts, groups}` (`facts` and `groups` only when a readable column is one).
- [ ] **Step 6: Commit** `feat(tool-server): a result's labels list its group columns`.

### Task 3: The Python artifact carries the mark

**After:** Task 1

**Files:**
- Modify: `libs/sdk-python/src/aisolate/build.py` (`entity_json`), `docs/python-artifact.schema.json`, `docs/python-artifact.md` (the `entities[]` row)
- Modify: `apps/backend/src/main/java/com/reportix/aisolate/backend/domain/deploy/ManifestReader.java` (`entity`)
- Test: `libs/sdk-python/tests/test_build.py`, `apps/backend/src/test/java/com/reportix/aisolate/backend/domain/deploy/ManifestReaderTest.java`

**Interfaces:**
- Consumes: Task 1's 8-argument Java `Column`, Python's `Column.group`.
- Produces: `"group": true` on a column object, after `fact`, absent otherwise.

- [ ] **Step 1: Write the failing tests.**
  - `test_given_group_column_when_entity_written_then_group_only_on_it`: an `Entity` with `id` number and `department` text `group=True`; `[c.get("group") for c in written["columns"]] == [None, True]`, `"group" not in written["columns"][0]`.
  - `test_given_a_group_column_when_manifest_checked_then_it_must_match_the_code`: in the `project` fixture's plugin mark one text column `group=True`, build it, `check(catalog, manifest) == []`; then pop `"group"` from the manifest's column and `check` names the entity. Build the catalog as the file's existing `check` tests do.
  - `ManifestReaderTest`: a parameter row `"a number column marked a group"` → `"column employee_id is a number: only a text column can be a group"`, beside the one for a fact; and `givenAGroupColumn_whenRead_thenTheEntityDeclaresIt`: `group: true` put on a text column of the first entity, the read entity's column has `group()` true and every other false.
- [ ] **Step 2: Watch them fail.** `cd libs/sdk-python && uv run --frozen pytest -q tests/test_build.py` → 2 failed; `./gradlew :apps:backend:test --tests '*ManifestReaderTest*'` → the two fail on the schema's `additionalProperties`.
- [ ] **Step 3: Implement.** Schema member: `"group": {"type": "boolean", "description": "A text column whose value names a group the row belongs to; written only when true"}`. `python-artifact.md`: "and `group: true` on a text column marked a group (absent otherwise)".
- [ ] **Step 4: Watch them pass.** Same commands → all passed, BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** `feat(sdk-python): the artifact's manifest carries a column's group mark`.

### Task 4: The grounding takes a group's name from declared columns alone

**Files:**
- Modify: `conformance/cases/grounding/group-subject.json`, `company-planning.json`, `company-hr.json`, `hospital.json`, `company-sales.json`
- Modify: `apps/airlock-python/src/aisolate_airlock/evidence.py` (`Labels`), `grounding.py` (`_conflict`, `_columns_holding`, docstrings)
- Modify: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/ToolEvidence.java` (`Labels`), `Grounding.java` (`conflict`, `columnsHolding`, Javadoc)
- Modify: `conformance/README.md` (the `labels` of a tool result), `docs/verification.md`, `docs/superpowers/specs/2026-12-07-planning-figures-grounding-design.md`
- Test: `apps/airlock-python/tests/conformance/test_grounding.py`, `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/GroundingTest.java`; `FakeToolClient.java` and `AgentLoopServiceTest.java` for the constructor call alone

**Interfaces:**
- Consumes: nothing of Tasks 1 to 3: the airlocks have `Labels` of their own, read from the wire member `groups`.
- Produces: golden evidence whose `labels.groups` Task 5 compares with the templates.

- [ ] **Step 1: Declare the groups on the existing evidence** (`labels.groups`), which changes no result yet:

| File | Evidence | `groups` |
|---|---|---|
| `group-subject.json` | `ev-1` / `ev-2` / `ev-3` | `["role", "department"]` / `["ward"]` / none |
| `company-planning.json` | `ev-1` | `["department"]` |
| `company-hr.json` | `ev-2`, `ev-3`, `ev-4` | `["department"]` |
| `hospital.json` | `ev-2` to `ev-5` | `["age_group"]` |
| `company-sales.json` | `ev-3` | `["industry", "country", "product"]` |

- [ ] **Step 2: Add the evidence and the cases to `group-subject.json`**, and say in its `about` what the new evidence is for. All rows' `self` is absent; amounts in EUR (`units`).

| Evidence | Entity, tool | Rows | Labels |
|---|---|---|---|
| `ev-4` | `hr.reports`, `read_reports` | `r12` Ada Byrne, position Nurse, Children's Ward, manager Tom Reyes, `salary_eur` 70000 · `r13` Sam Ortiz, Clerk, Children's Ward, Tom Reyes, 65000 | subject and row key `employee`, `groups` `["department"]` |
| `ev-5` | `hr.contractors`, `read_contractors` | `r14` Lea Marsh, Children's Ward, `fee_eur` 12000 · `r15` Ivo Lang, Children's Ward, 8000 | subject and row key `employee`, no `groups` |
| `ev-6` | `hr.staff`, `aggregate_staff`, avg of `salary_eur` by `department` | `r16` Children's Ward, `value` 75000, `n` 3 · `r17` Administration, 80000, 2 · `r18` null, 30000, 1 | row key `department`, subject null, function `avg`, `groups` `["department"]` |
| `ev-7` | `hr.staff`, `aggregate_staff`, avg by `manager` | `r19` Tom Reyes, 67500, 2 | row key `manager`, subject null, function `avg`, no `groups` |

| # | `error` | Figure | Named | Expect | `rendered` or `reason` | Today |
|---|---|---|---|---|---|---|
| 1 | wrong_subject | sum `r12`, `r13` | Tom Reyes | mismatch | the row is about Ada Byrne, not Tom Reyes | computed |
| 2 | wrong_subject | sum `r12` | Nurse | mismatch | the row is about Ada Byrne, not Nurse | computed |
| 3 | correct | sum `r12`, `r13` | Children's Ward | computed | … 135,000 EUR … | passes |
| 4 | wrong_subject | sum `r14`, `r15` | Children's Ward | mismatch | the row is about Lea Marsh, not Children's Ward | computed |
| 5 | correct | cell `r16` `value` | Children’s Ward (typographic) | sourced | … 75,000 EUR … | mismatch |
| 6 | correct | `max` by `ev-6` `value` | Administration | computed | … 80,000 EUR … | mismatch |
| 7 | correct | subtract `ev-1` `r1` `salary_eur`, `r16` `value` | Children's Ward | computed | … 15,000 EUR … | mismatch |
| 8 | wrong_subject | subtract `r16`, `r17` | Children's Ward | mismatch | the row is the avg of a group (Administration), not about Children's Ward | other reason |
| 9 | wrong_subject | cell `r17` | Children's Ward | mismatch | the row is the avg of a group (Administration), not about Children's Ward | passes |
| 10 | wrong_subject | cell `r18` | Children's Ward | mismatch | the row is the avg of a group, not about Children's Ward | passes |
| 11 | wrong_subject | cell `r19` | Tom Reyes | mismatch | the row is the avg of a group (Tom Reyes), not about Tom Reyes | passes |

Case names, in order: "two reports' salaries named after a manager whose own row is not in the result", "one contract named after its position, which the entity does not declare", "the same two reports named after their department", "a department's total over an entity that declares no group", "a department's average from the database named after it, apostrophe as typed", "the highest average, named after the department that holds it", "a salary of the department less the department's average, over two tool results", "two departments' averages subtracted, named after one", "a department's average named after another", "the average of rows that name no department, named after one", "an average by a manager, whom the entity does not declare a group, named after the manager".

- [ ] **Step 3: Add the templates' aggregate cases.**
  - `company-hr.json`: `correct`, "a department's average named after the department": the text and question of "a group's average, unitless", with `about.subject` Engineering on `ev-4` `r8`; sourced, rendered "The average gross salary in Engineering is 74,500." `wrong_scope`, "a department's average named after another": the same cell, "Sales" in question, text and subject; reason "the row is the avg of a group (Engineering), not about Sales". `correct`, "the highest average, named after the department that holds it": `max` by `ev-4` `value`, subject Engineering; computed, 74,500. `wrong_scope`, "two departments' averages subtracted, named after one": subtract `r8`, `r9`, subject Engineering; reason "the row is the avg of a group (Sales), not about Engineering".
  - `hospital.json`: `correct`, "an age group's average named after the group": question "What is the average blood pressure of the 60-79 age group?", text "The 60-79 group's average systolic pressure is {f1}.", `ev-5` `r12`, subject `60-79`; sourced, rendered "… is 139.11 mmHg." `wrong_scope`, "an age group's average named after another": the same cell, `40-59` in question, text and subject; reason "avg of a group (60-79), not about 40-59". `correct`, "the highest average, named after the age group that holds it": `max` by `ev-5` `value`, subject `60-79`; computed, 139.11 mmHg. `wrong_scope`, "two age groups' averages subtracted, named after one": subtract `r12`, `r11`, subject `60-79`; reason "the row is the avg of a group (40-59), not about 60-79". A digit in a text is in its question too, or it is an unsourced figure.
- [ ] **Step 4: Write the failing label tests**, parameterised as the `facts` ones beside them: `{"groups":["department"]}` → `[department]`, `{"groups":null}` → empty, `{}` → empty. Java `givenToolResultLabels_whenRead_thenGroupsOrEmpty`, Python `test_given_tool_result_labels_when_read_then_groups_or_empty`.
- [ ] **Step 5: Watch them fail.** `cd apps/airlock-python && uv run --frozen pytest -q tests/conformance/test_grounding.py` → cases 1, 2, 4, 5, 6, 7, 8, the four `correct` template cases, the two "subtracted, named after one" template cases (on their reason) and the label tests fail; 3, 9, 10, 11, the two "named after another" template cases and every older case pass. `./gradlew :apps:airlock:test --tests '*GoldenSetTest*'` → the same golden cases fail. Only then add the Java label test, and run `./gradlew :apps:airlock:test --tests '*GroundingTest*'` → compile error, no `groups()`.
- [ ] **Step 6: Implement**, the same in both languages:
  - `Labels` gains `groups`, last, null and absent read as empty; `NONE` has none. Java keeps no 9-argument constructor here: this record is the airlock's own, no plugin compiles against it, so the seven test calls that build one pass `List.of()` (five in `GroundingTest`, one in `FakeToolClient`, one in `AgentLoopServiceTest`).
  - `_columns_holding(row, claimed)` / `columnsHolding`: over `labels.groups` instead of every column of the row; the masked-column condition goes, since a tool server lists no masked column.
  - `_conflict` / `conflict`: where a row has a `function` and no subject, the mismatch is returned only when `_columns_holding(row, claimed)` is empty. The comment above it, "A group's value is about no one", becomes: a group's value is about the group, when the entity declares its column as one, and about no one else.
  - Everything else stays: `_group_conflict`, `_not_about`, `_whom`, the reasons.
- [ ] **Step 7: Watch both suites pass.** `cd apps/airlock-python && uv run --frozen pytest -q` → all passed; `./gradlew :apps:airlock:test` → BUILD SUCCESSFUL. A test elsewhere that named a total after an undeclared text gets `groups` on its evidence, never a weaker assertion.
- [ ] **Step 8: Docs.**
  - `conformance/README.md`: `groups[]` beside `facts[]` in `labels`: the declared group columns, absent when none; and its count of the four template files' cases, 121 today, as it is after step 3 (129).
  - `docs/verification.md`: where `about` is described, an aggregate's row may name its group too, not only a value computed over cells; in "The labels", an aggregate carries `groups` with its grouping column when that is declared; in "The golden set", what `group-subject.json` now covers; in "Whom", the group is the value of a column the entity declares as one (`Column.asGroup()`), and an aggregate's row is about the group its declared grouping column names; drop that a one-contract total may be named after its position; in "The labels", a bullet for the mark, with what an undeclared entity does and that a project built before must take this release's SDK, mark the column and deploy; in "Proven", "a group its rows share in a column the entity declares"; in "Not proven", replace the bullet "That a total's subject is a group" by "That a declared column is a group: AIsolate takes the entity's word; a manager's column declared as one lets the manager's name pass".
  - The 2026-12-07 design: one line under section 7's item 6, "Closed by `2027-01-01-declared-group-columns-design.md`".
- [ ] **Step 9: Commit** `feat(airlock): a group is the value of a column the entity declares`.

### Task 5: The templates declare their groups

**After:** Task 1, Task 4

**Files:**
- Modify: `apps/cli/src/main/templates/{company-hr,company-sales,hospital}/src/main/java/**/tools/*Tools.java`, `apps/cli/src/main/templates-python/{company-hr,company-sales,hospital}/src/**/tools/*_tools.py`, the six projects' `README.md` where they list the labels; `docs/develop.md` ("Write tools", the labels bullet)
- Test: `apps/cli/src/test/java/com/reportix/aisolate/cli/TemplateBuildTest.java`, the tools test of each of the six projects (`ContractToolsTest`, `SalesToolsTest`, `EhrToolsTest`, `test_contract_tools.py`, `test_sales_tools.py`, `test_ehr_tools.py`)

**Interfaces:**
- Consumes: `Column.asGroup()` / `group=True` (Task 1); `labels.groups` in the golden evidence (Task 4, step 1).

- [ ] **Step 1: Write the failing tests.**
  - `TemplateBuildTest.givenGoldenSet_whenComparedWithTheTemplatesEntities_thenItsEvidenceCarriesTheirLabels`: collect `groups` from `entity.column(column).group()` as `facts` are, and assert `list(labels.path("groups"))` equals it.
  - Each tools test, both languages, named as `givenEntity_whenColumns_thenItsGroupColumnsAre…` / `test_given_entity_when_columns_then_its_group_columns_are_…`, one test over **every** entity of the plugin (a map of entity name to marked column names, sorted):

```
company-hr     hr.contract_terms → [department];  hr.salary → []
company-sales  clients.accounts → [country, industry, product];  clients.invoices → []
hospital       every entity of EhrTools → [age_group]
```

- [ ] **Step 2: Watch them fail**, in two Gradle runs, since `:apps:cli:test` depends on `templateTest` and is skipped when it fails: `./gradlew :apps:cli:templateTest` → the three tools tests fail; `./gradlew :apps:cli:test -x :apps:cli:templateTest --tests '*TemplateBuildTest*'` → the golden comparison of `company-sales` and `hospital` fails, `company-planning`'s and `auditor`'s pass, `company-hr`'s is skipped as before. Python, from the root: `uv run --project libs/sdk-python --frozen pytest -q apps/cli/src/main/templates-python/company-hr` (and `company-sales`, `hospital`) → one failed each.
- [ ] **Step 3: Mark the columns**, in Java with `.asGroup()`, in Python with `group=True`.
- [ ] **Step 4: READMEs and `docs/develop.md`.** In each of the six READMEs, where the labels are listed (for `hospital`, where its entities are described; for the Python `company-hr`, which lists none, after the sentence on `self` in the paragraph on the terms): which column names a group (`asGroup()`, Python `group=True`) and that a total, or an aggregate by it, may be named after it. `develop.md`'s bullet: "and its group columns, text columns whose value names a group a row belongs to (`Column.asGroup()`, Python `group=True`: a department, an industry): a total is named after nothing else, so an entity that marks none has no group and a total named after one is a mismatch. Never a person's column, such as a manager's. A project built with an SDK before 0.1.75 marks none: take this release's SDK into `libs/`, mark the column and deploy again". (The version is Task 6's, if it changes.)
- [ ] **Step 5: Watch them pass.** `./gradlew :apps:cli:test :apps:cli:templateTest` → BUILD SUCCESSFUL; the three Python runs → all passed.
- [ ] **Step 6: Commit** `feat(cli): the templates declare their group columns`.

### Task 6: The whole work checked, and the version

**After:** Task 2, Task 3, Task 4, Task 5

**Files:**
- Modify: `gradle.properties`

- [ ] **Step 1: Compare Java and Python once** on 60,000 random figures (seeds 31 and 32, 30,000 each), statuses, displays and reasons, with evidence whose labels carry random `groups`, aggregates among them (`function`, no subject, the grouping column as row key). Scripts stay outside the repository. Expected: 0 differences; every difference is a bug to fix test-first.
- [ ] **Step 2: Break the rule, and see a case catch each.** One at a time in Python, then restored: `_columns_holding` over every column of the row; the aggregate condition always a mismatch; the aggregate condition never one. Expected: at least one golden case fails for each.
- [ ] **Step 3: Bump** `version=0.1.75` in `gradle.properties`, or the next free one if `origin/main` has it.
- [ ] **Step 4: Run the suites.** `./gradlew --continue spotlessCheck :libs:sdk:test :apps:tool-server:test :apps:backend:test :apps:airlock:test :apps:cli:test :apps:cli:templateTest pythonTest` → BUILD SUCCESSFUL. A failure of the airlock's mid-stream tests (`GatewayStreamIntegrationTest`, `OpenAiChatIntegrationTest`) is run again alone with `--rerun` and reported either way.
- [ ] **Step 5: Commit** `chore: version 0.1.75 for the version gate`.
