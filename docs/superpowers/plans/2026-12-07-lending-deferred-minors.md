# Lending Tools: Plan P's Deferred Minors Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Close every minor that plan P's merge request (!67) left in its section "Deferred, not fixed here": the
lending record's unpinned marks, its shape and its scans; who reads a record row's `actor`; the deploy's and the reset's
locks; one predicate for a borrowed name; the borrowed errors' window; the pages' versions and counts; the trace page's
depth refusal; the Python verifiers' reading of a malformed grounding; the end-to-end scripts' guard and helpers.

**Architecture:** No new feature and no change to the pods, the MCP servers or the controller. Each item is fixed where
plan P left it, with a test that fails without the fix. The backend items are small changes to the lending, deploy,
space, airlock and trace services. The AIsolate UI, the CLI's Python templates and the `scripts/` items are
self-contained. One run on a kind cluster proves the two end-to-end scripts after their change.

**Tech Stack:** Java 25, Spring Boot with `JdbcClient` and Flyway, PostgreSQL (Testcontainers); Next 16, React 19 and
vitest for the AIsolate UI; Python 3.13 with `uv` and pytest for the templates and the scripts; kind for the cluster
run.

**Spec:** `docs/superpowers/specs/2026-12-05-lending-tools-design.md` (sections 6, 7.2, 7.3, 7.4 and 11 are the ones
these items touch). The list this plan closes is the section "Deferred, not fixed here" of
https://gitlab.reportix.com/aisolate/aisolate/-/merge_requests/67. Its items come from the reviews recorded while plan P
(`docs/superpowers/plans/2026-12-06-lending-backend-ui.md`) ran. The Decisions below are this part's design: each item's
fix is small enough that the plan holds it.

## Global Constraints

- **No customer names** anywhere: code, comments, documents, test data, this plan, commit messages, the branch, the
  merge request. The progress hub's epic name is never copied into a file.
- **The repository's conventions** (`CONTRIBUTING.md`): Conventional Commits, every commit signed off (`git commit -s`),
  never "application", "app" or "turn" in prose. A change to behaviour updates its page in `docs/` in the same merge
  request, and the merge request bumps `version=` in `gradle.properties`. Java tests are named
  `given<State>_when<Action>_then<Outcome>`, with `// Arrange`, `// Act`, `// Assert`. Python tests are named
  `test_given_<state>_when_<action>_then_<outcome>`, with `# Arrange`, `# Act`, `# Assert`. The AIsolate UI's tests are
  named `givenX_whenY_thenZ`, with the same comments. The same logic over several inputs is one parameterized test.
  Comments say why. The AIsolate UI's words follow `apps/frontend/README.md`: Models, never LLMs; a version, never an
  AirlockVersion.
- **Names kept from plan P:** `lending_events`, its five events and its columns; `LendingRecord`, `LendingEvents`,
  `LendingEvent`, `Borrowers`, `LendingState`, `LendingService`; the sentences of section 4.3, byte for byte.
- **Upgrades are not a concern.** AIsolate has one install, which can be reset. The schema gains migration V12.
- **No new dependency.** Versions stay pinned.
- **Working.** The branch `fix/lending-deferred-minors` in this checkout, never a git worktree. Backend tasks (1 to 7)
  run one at a time: they compile one module. Task 8 (`apps/frontend`), Task 9 (the CLI's Python templates) and
  Task 10 (`scripts/`) may each run beside a backend task. Side-by-side implementers commit with
  `git commit -s <paths…>` in one command, stage nothing ahead of it, and never edit the same file at once.
- **Merge requests merge one at a time,** with one live pipeline in the repository. Look at the open merge requests
  and the running pipelines before pushing. Merging follows the answer at approval (Questions at approval, 2).
- **Models.** Implementers run on Opus 5.5, or on Sonnet 5.5 for a task marked *mechanical*. Every reviewer runs on
  Opus 5.5. Nothing runs on Haiku or on Fable 5.2. A refused or rate-limited model is waited for and retried, never
  substituted. The whole-branch review is the planning session's own (Task 13).
- **Not in this plan:** m6 (Java airlock pods set `service.instance.id`) and m7 (the demo install shows lending), each
  of which has its own handoff. Also left out are the review ledger's other minors, which !67 did not list (the
  removed-block branch, `createLlm`/`deleteLlm`'s defensive marks, the `null` fallback of
  `GET …/versions/{v}` and `PUT …/opened`, `docs/lending.md` quoting the chat's words). The merge request names them.

## Decisions this plan takes

One per item of !67's list, in its order. **Two are to confirm at approval.**

1. **The record's three unpinned marks.** These are `BuildService.save` (a draft's model), `PublicationService.withdraw`
   and `PublicationService.restart` (a model changed while stopped). Each gets the test that fails when its
   `record.changed()` is removed: the row must carry the step's actor at once, before the schedule could write it as
   `aisolate`.
2. **`LendingRecord` decomposed.** Its five 15-argument row constructions become named factories on `LendingEvent`.
   The advisory lock's SQL and key move into `LendingEvents`. `"aisolate"` is defined once, as `Creator.BACKEND`, in
   place of `LendingRecord.ACTOR` and `IdleDrafts.ACTOR`. `Borrowers` calls `LendingState`'s rule for what a version
   runs instead of repeating it. `Borrowers` already left `LendingRecord` in plan P's Task 6, so nothing is left of
   that item.
3. **The reconciliation's scans get an index:** `lending_events_entry` on
   `(space, airlock, borrower_space, borrower, event, id DESC)`, in V12. With `event` before `id`,
   `modelsSinceLent`'s `max(id)` of an entry's `lent` is one lookup per row. The planner may keep `lastOfEachEntry`
   on `lending_events_airlock` (on a representative record it does, at a near cost), so the test pins the subquery
   alone. The existing `lending_events_airlock` index already serves `lastOfEachAirlock`. *(Amended
   during execution, ruling R6: the first text named five columns ending in `id DESC`, which made the per-row
   `max(id)` walk the entry's rows. The test now sets up and analyses its own representative record.)*
4. **Who reads a record row's `actor`, and who marks rows seen.** This is R14, now resting on roles alone:
   - The admin and the auditor read every row as stored and mark nothing. That holds for an auditor who also develops
     the space: the auditor's role answers first, as the admin's does.
   - Anyone else the route admits is a developer of the space and reads `actor: null` on `borrower_version` rows,
     whether or not their token carries an e-mail.
   - Only a developer whose token carries an e-mail gets `unseen` and marks rows seen. Any other caller gets
     `unseen: null`.

   No reader gains a field they could not read before: the auditor reads every `actor` by role already.
5. **A deploy reads its airlock locked.** `DeployService.save` takes the airlock's row lock
   (`AirlockRepository.lock`, `FOR NO KEY UPDATE`) before it reads the fields a file without their key keeps. A
   concurrent `PUT` then either commits first, and the deploy keeps what it wrote, or waits for the deploy. Holding
   the lock is chosen over the review's alternative, an `ifMatch` that answers 409, because a deploy has no form to
   reload: it only meets a save it could not see. The lock order is unchanged: the airlock before its versions, as
   `updateVersion` and `approve` take them.
6. **The reset locks in the writers' order.** `SpaceService.deleteAll`'s transaction first locks every space, then
   every airlock (`FOR UPDATE`, by id), then deletes as now. That is the order of `PublicationService`'s class comment:
   the space's row, the airlock's, the row of the version followed, the built version's. So a reset never holds a
   version and waits for an airlock or a space that `approve`, `updateVersion` or `restart` holds.
7. **The form's words for every sentence of section 4.3 are pinned:** the limit and the three model-name sentences, as
   `tools: …` in a version saved in the AIsolate UI. This is a test alone: the mapping already exists.
8. **One predicate for a borrowed name.** A name is a borrowed tool when `BorrowedTool.parse` reads it as one. Only
   "is not the code's" keeps `BorrowedTool.isBorrowed` (a name with a `/`), as `Borrowing.check` already does.
   `AirlockService.lentTo`, `LendingChecks.borrowing`'s shortcut and `BuildService.toolsListed` ask `parse`. Each
   version's form is read once per answer: `lentTo` takes the forms `buildVersion` uses.
9. **`borrowed_errors` counts from the version's creation:** lines received since
   `max(now − 24 h, the version's created_at)`. A version created again under a name shows none of the former one's
   errors.
10. **The audit page names each side's version.** On a lending airlock's line, **Lent to** reads
    `<space>/<airlock>/<version>`, with the note that the borrowing airlock states the version. On a borrowed call, it
    reads `lent by <space>/<airlock>/<version>`, as the PDF export already writes both. A line without the version
    shows the airlock alone, as today.
11. **The version's Tools page counts errors once per lending airlock.** The **Borrowed tools** table keeps Tool, From
    and Lent now. Below it, a table **Tool errors in the last day** has one row per lending airlock the version borrows
    from, in the order the tools first name them. Errors the backend could not read show "unknown" in each row, never
    "none".
12. **A depth refusal leaves a log line.** The trace page warns as the store's other two caps do:
    `trace <id>: its spans nest deeper than the 200 levels the page shows: shown as gone`. A trace that is only
    another space's reads `gone` with no warning: that is no refusal.
13. **The Python verifiers read a malformed grounding as their Java twins do.** A value that is not an object reads
    as `{}`, and one that is not an array as `[]`. A missing display reads `null`. A malformed grounding then gets a
    verdict, the Java twin's, and never an exception (which the airlock turns into a WARN). **To confirm at approval:**
    every Python verifier that reads the grounding (seven, all copied from one reading: company-planning's `cost.py`,
    company-hr's, company-sales' and the auditor's one each, and the hospital's three) or company-planning's alone.
14. **A lending failure is never retried by the end-to-end scripts.** A pure function in `scripts/lending_e2e.py`
    judges an ask before any of the model's choices are judged, whatever the order of the tools the step needs. A
    lending failed when the ask has any of these:
    - a `tool_error` of a borrowed tool;
    - a call of a borrowed tool with neither an `evidence` nor a `tool_error`;
    - an `error` event in the stream;
    - an exchange line entry of a borrowed tool that holds an error;
    - an `unavailable` of a borrowed tool.

    Only an own tool's failure on its arguments, a tool not called and rows not cited are asked again.
15. **One copy of the scripts' shared helpers.** `claims_of`, `instant`, `frames`, `cited`, `told`, `Asked` and `Stop`
    move into `scripts/lending_e2e.py`, and both `e2e-borrowing.py` and `e2e-lending.py` import them. Where the two
    copies differ (`cited`, `told`), the moved one does what each caller needs, and the commit says how they were
    reconciled. `lending_e2e.py` is stdlib-only, so its tests (`scripts/test_lending_e2e.py`) run in `pythonTest`
    under `libs/sdk-python`'s environment, with no new dependency.
16. **The two scripts are run again on a kind cluster** (Task 11). A script can only be proven on an install, and both
    scripts change. **To confirm at approval.**
17. **The chart's `fix:` commit** (aisolate/charts/aisolate !69, a docs and test move) landed unsquashed when !69
    merged on 2026-12-07. History is not rewritten, and nothing is left to do.
18. **Release notes** `docs/releases/0.1.55.md`. The version is the one after `origin/main`'s at Task 13.

## Questions at approval

1. Decision 13: every Python verifier that reads the grounding, or company-planning's alone.
2. Merging: merge the merge request once its pipeline is green and the whole-branch review is clean, or ask first.
3. Decision 16: the cluster run.
4. The execution method.

**Answered on 2026-12-07 at approval, each as recommended:** all seven Python verifiers; merge on green once the
whole-branch review is clean; both runs on a kind cluster; subagent-driven execution.

## Review Focus

1. **A deploy while the admin resets the install.** Expected: the reset waits for the deploy's airlock row, then
   deletes everything, and neither fails with a deadlock. Test: Task 5's reset test, the row for a deploy's order (the
   airlock's row, then its version's).
2. **An auditor who develops the space opens the Lending section.** Expected: every `actor`, no `unseen` marks, and the
   section renders, as for the admin. Test: Task 4 (`LendingIntegrationTest`). The section already renders
   `unseen: null`.
3. **A version deleted and created again under its name.** Expected: its Tools page counts none of the former
   version's errors. Test: Task 6.
4. **The model's own tool fails on its arguments in a run.** Expected: the script still asks again, as before. Test:
   Task 10, one row of `lending_failures`'s test.
5. **A save from the AIsolate UI waits behind a slow deploy of the same airlock.** Expected: the save commits after the
   deploy, and its `If-Match` answers 409 if the deploy changed the airlock. Test: Task 5's deploy test, the row where
   the save comes second.

## File structure

`B/` is `apps/backend/src/main/java/com/reportix/aisolate/backend/`. `BT/` is its tests'
`apps/backend/src/test/java/com/reportix/aisolate/backend/`. `M/` is `apps/backend/src/main/resources/db/migration/`.
`F/` is `apps/frontend/src/`. `TP/` is `apps/cli/src/main/templates-python/`, and `TJ/` is
`apps/cli/src/main/templates/`.

| Area | Files |
|---|---|
| The record | `B/domain/lending/{LendingRecord,LendingEvent,LendingEvents,Borrowers,LendingState}.java`, `B/domain/Creator.java`, `B/domain/builder/IdleDrafts.java`, `M/V12__lending_events_entry.sql`, `BT/domain/lending/{LendingRecordIntegrationTest,LendingEventsIntegrationTest,LendingEventTest}.java` |
| Who reads the record | `B/infrastructure/security/Access.java`, `B/domain/lending/LendingService.java`, `BT/application/LendingIntegrationTest.java`, `BT/domain/lending/LendingServiceTest.java`, `BT/infrastructure/security/AccessTest.java` |
| Locks | `B/domain/deploy/DeployService.java`, `B/domain/space/{SpaceService,SpaceRepository}.java`, `B/domain/airlock/AirlockRepository.java`, `BT/application/{DeployIntegrationTest,SpacesResetIntegrationTest}.java` |
| The borrowing view | `B/domain/airlock/AirlockService.java`, `B/domain/builder/BuildService.java`, `B/domain/lending/LendingChecks.java`, `BT/application/{AirlockIntegrationTest,BuildIntegrationTest}.java` |
| The trace page | `B/domain/trace/TraceService.java`, `BT/domain/trace/TraceServiceTest.java` |
| The AIsolate UI | `F/lib/types.ts`, `F/components/{AuditEvent,BorrowedTools}.tsx`, `F/components/__tests__/{Audit,BorrowedTools}.test.ts` |
| The templates | `TP/*/src/*/post_llm/*.py` and their `tests/post_llm/test_*.py`; the Java twins' verifier tests under `TJ/` |
| The scripts | `scripts/{lending_e2e,e2e-lending,e2e-borrowing}.py`, `scripts/test_lending_e2e.py` (new), `build.gradle.kts` (`pythonTest`) |
| Pages | `docs/{lending,api,security,audit,observability}.md`, `CONTRIBUTING.md`, `docs/releases/0.1.55.md` |

## Before Task 1

- [ ] `cm progress show`; `cm progress task start <n>` before each task, `cm progress task done <n>` once it is
  reviewed and committed.
- [ ] Look at the open merge requests. A Renovate merge request that merges first and touches a lock file this branch
  touched is rebased over, keeping both.

---

### Task 1: The record's three unpinned marks *(guarantee: what is stored: every change recorded, as its actor)*

**Implementer:** Opus 5.5.

**Files:**
- Test: `BT/domain/lending/LendingRecordIntegrationTest.java`

Three tests, beside `givenAnOpenedBorrowingVersion_whenABuilderBuildsADraft_thenBorrowerVersionForTheDraft` and
`givenAPublishedBuiltLendingVersion_whenStoppedAndRestarted_thenWithdrawnVersionThenLent`, built with `BuildLab` as
those are (`lab.save`, `lab.step`). Each test asserts the record's whole sequence with `assertRecord`, and its last row
names the step's caller as actor.

- [ ] **Step 1: Write the tests.**
  - `givenAnOpenedBorrowingVersion_whenABuilderSavesTheirDraftWithAnotherModel_thenBorrowerVersionAsTheBuilder`: guest
    builds `d1` with `qwen` from the opened borrowing `v1`, then saves `d1` with `granite`. The record ends with
    `borrowerVersion(GUEST, "v1", borrower, "d1", List.of(GRANITE))`.
  - `givenAPublishedBuiltLendingVersion_whenWithdrawn_thenWithdrawnVersionAsWhoWithdrew`: `p1` is published and lends
    `export_payslips`, then is withdrawn by whoever `PublicationService.withdraw` admits. The record ends with
    `withdrawn(<that caller>, "p1", wc(), PAYSLIPS, "version")`.
  - `givenAStoppedBorrowingBuiltVersion_whenItsModelChangedWhileStoppedAndItIsRestarted_thenBorrowerVersionAsWhoRestarted`:
    a published built borrowing version is stopped. Its airlock's model of its id changes, which writes no row because
    it runs nothing. Then it is restarted. The record ends with one `borrower_version` carrying the new model, with the
    restarter as actor.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*LendingRecordIntegrationTest'` → PASS (the marks exist).
- [ ] **Step 3: Prove each test.** Delete the `record.changed()` of `BuildService.save`, run → that test FAILS. Restore
  it. Do the same for `PublicationService.withdraw` and `PublicationService.restart`. Record the three FAIL lines in the
  task's report. `git diff -- apps/backend/src/main` is then empty.
- [ ] **Step 4: Commit** `test(backend): the record's marks of a draft's save, a withdrawal and a restart`.

### Task 2: The reconciliation's scans get an index

**Implementer:** Opus 5.5.

**Files:**
- Create: `M/V12__lending_events_entry.sql`
- Modify: `B/domain/lending/LendingEvents.java` (the two scans' SQL as package-private constants
  `LAST_OF_EACH_ENTRY`, `MODELS_SINCE_LENT`, used by `lastOfEachEntry` and `modelsSinceLent`)
- Test: `BT/domain/lending/LendingEventsIntegrationTest.java`

**Interfaces:**
- Produces: the index `lending_events_entry`.

```sql
-- The reconciliation's scans of each entry's rows, newest first (LendingEvents.lastOfEachEntry, modelsSinceLent).
CREATE INDEX lending_events_entry ON lending_events (space, airlock, borrower_space, borrower, event, id DESC);
```

- [ ] **Step 1: Write the test** `givenTheReconciliationsScans_whenPlannedWithoutSequentialScans_thenTheEntryIndexServesThem`.
  It runs in one transaction with `SET LOCAL enable_seqscan = off`, and the `EXPLAIN` of `LAST_OF_EACH_ENTRY` and of
  `MODELS_SINCE_LENT` each contains `lending_events_entry`.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*LendingEventsIntegrationTest'` → FAIL (no such index).
- [ ] **Step 3: Implement** the migration and the constants. If the planner keeps an outer scan off the index, adjust
  the index's columns until both plans name it, keeping its name, and say so in the commit.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test --tests '*LendingEvents*' --tests '*LendingRecord*'` → PASS.
- [ ] **Step 5: Commit** `perf(backend): an index serves the lending record's reconciliation`.

### Task 3: `LendingRecord` decomposed

**After:** Task 1, Task 2

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/lending/{LendingRecord,LendingEvent,LendingEvents,Borrowers,LendingState}.java`,
  `B/domain/Creator.java`, `B/domain/builder/IdleDrafts.java`, and every test that names `LendingRecord.ACTOR` or
  `IdleDrafts.ACTOR`
- Create: `BT/domain/lending/LendingEventTest.java`

**Interfaces:**
- Consumes: Task 2's `LendingEvents` constants (unchanged here).
- Produces:

```java
// Creator
/** Who a record names for a step the backend takes itself, and for a save nobody signed. */
public static final String BACKEND = "aisolate";

// LendingEvent: the rows the reconciliation appends, each with only its event's fields (V11's CHECKs)
static LendingEvent lent(String actor, String space, String airlock, String version, Borrower borrower,
    List<String> tools);
static LendingEvent toolsChanged(String actor, String space, String airlock, String version, Borrower borrower,
    List<String> tools, List<String> before);
static LendingEvent versionMoved(String actor, String space, String airlock, String version, String before);
static LendingEvent withdrawn(String actor, String space, String airlock, String version, Borrower borrower,
    List<String> tools, String why);
static LendingEvent borrowerVersion(String actor, String space, String airlock, String version, Borrower borrower,
    String borrowingVersion, List<Model> models);

// LendingEvents
/** The reconciliation's one lock for the install, held to the transaction's end. */
@Transactional(propagation = Propagation.MANDATORY) void lockForReconciliation();

// LendingState
/** What the version runs when it runs a chat version, a draft included; empty for a gateway or nothing. */
public static Optional<VersionFormDTO> runsChat(Row row, Function<String, Row> byName);
```

`LendingState.lendingForm` becomes `isDraft(row) ? Optional.empty() : runsChat(row, byName)`. `Borrowers.of` uses
`runsChat`. `LendingRecord.Rows` goes.

- [ ] **Step 1: Write `LendingEventTest`:** one parameterized test
  `givenEachFactory_whenMade_thenOnlyTheFieldsItsEventHolds`, over the five factories. For each: `borrower` is null
  exactly for `version_moved`, `why` is set exactly for `withdrawn`, and `borrowingVersion` is set exactly for
  `borrower_version`. `id` is 0, and `at` and `unseen` are null.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*LendingEventTest'` → FAIL (no factories).
- [ ] **Step 3: Implement** the factories, the move of the lock, `Creator.BACKEND`, and `runsChat`. Behaviour is
  unchanged.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS: every record, lending and build test unchanged.
- [ ] **Step 5: Commit** `refactor(backend): the lending record's rows by name, its lock with the table, one name for the backend's own steps`.

### Task 4: Who reads a record row's `actor`, and who marks it seen *(guarantee: authorization: what leaves in clear)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/infrastructure/security/Access.java` (`readsAsDeveloper`), `B/domain/lending/LendingService.java`
  (`events`)
- Create: `BT/domain/lending/LendingServiceTest.java` (Mockito, as `AccessTest`)
- Test: `BT/application/LendingIntegrationTest.java`, `BT/infrastructure/security/AccessTest.java`

**The rule, to the line** (Decision 4):
- `readsAsDeveloper(spaceId)` = `!admin() && !auditor() && callerEmail() != null && develops`.
- `events`: if `admin() || auditor()`, the rows are given as stored, with `unseen: null` and nothing written.
  Otherwise each `borrower_version` row's `actor` is `null`. `unseen` and `markSeen` apply only when
  `readsAsDeveloper`, and else `unseen` is `null`.

- [ ] **Step 1: Write the failing tests.**
  - `LendingIntegrationTest`: `givenTheAuditorWhoAlsoDevelopsTheSpace_whenReadingTheRecord_thenEveryActorAsStoredAndNothingMarked`
    (its `borrower_version` row names the saver, `unseen` is null, and `lending_seen` holds no row for them).
  - `LendingServiceTest`: `givenADeveloperWhoseTokenCarriesNoEmail_whenReadingTheRecord_thenNoActorOnBorrowerVersionAndNoMark`
    (`Access` mocked: neither admin nor auditor, `readsAsDeveloper` false, `callerEmail` null). The answer's
    `borrower_version` row has `actor` null and `unseen` null, and `markSeen` is never called.
  - `AccessTest`: `readsAsDeveloper` over a CSV: a developer with an e-mail (true), the admin who develops (false), the
    auditor who develops (false), a developer without an e-mail (false).
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*LendingIntegrationTest' --tests '*LendingServiceTest' --tests '*AccessTest'` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `fix(backend): the record's actor is hidden from a developer by role, and the auditor reads it as the auditor`.

### Task 5: A deploy reads its airlock locked, and the reset locks in the writers' order *(guarantee: a lending is never dropped unsaid)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/deploy/DeployService.java` (`save`), `B/domain/space/SpaceService.java` (`deleteRows`),
  `B/domain/space/SpaceRepository.java` and `B/domain/airlock/AirlockRepository.java` (one lock of every row each)
- Test: `BT/application/DeployIntegrationTest.java`, `BT/application/SpacesResetIntegrationTest.java`

**Interfaces:**
- Produces: `SpaceRepository.lockAll()` and `AirlockRepository.lockAll()`, each `SELECT … ORDER BY id FOR UPDATE`, in
  the caller's transaction.

**The rule, to the line.** In `DeployService.save`, once `found` is known to be this space's, the deploy reads its
airlock with `airlocks.lock(spaceId, id)`, and `DocumentForms.toAirlockForm` reads the locked row. `deleteRows` first
calls `spaces.lockAll()`, then `airlocks.lockAll()`, then does what it does now. Each Javadoc names the order.
`PublicationService`'s class comment names the reset too.

- [ ] **Step 1: Write the failing tests.** Both drive two transactions with `TransactionTemplate`, a thread and
  `lab.awaitWaitingForARow(1)`. Each bounds its own lock waits with `SET LOCAL lock_timeout = '5s'`, so a deadlock or a
  wait never hangs the suite.
  - `DeployIntegrationTest`: one parameterized test, `givenASaveOfTheAirlockAndADeployAtOnce_whenBothCommit_thenTheLendingIsTheLastWritersAndNothingIsDropped`,
    with two rows:
    - **The save holds the row first.** A transaction runs `AirlockService.updateAirlock` with lending L2 and holds
      before committing. A deploy of a project whose Airlock document changes `displayName` and has no `lending` key
      starts and waits. The save commits, and the deploy answers 200. The stored lending is L2. Before the fix it is
      L1: the deploy kept what it read unlocked.
    - **The deploy commits first.** A deploy changes the airlock, and then a `PUT` carries the `If-Match` read before
      the deploy. The `PUT` answers 409, and the deploy's airlock is stored. This is Review Focus 5.
  - `SpacesResetIntegrationTest`: one parameterized test, `givenRowsLockedInTheWritersOrder_whenTheInstallIsResetMeanwhile_thenNeitherDeadlocks`.
    It has three rows: `approve`'s order (the airlock's row, then a built version's), `restart`'s order (the space's row,
    the version followed, the built version), and a deploy's order (the airlock's row, then its version's, Review
    Focus 1). Each row runs like this:
    - A transaction takes the first lock, and the reset (as the admin, its endpoint) starts and waits.
    - The transaction then takes the remaining locks within the timeout and commits.
    - The reset then answers 200, and no space is left.

    Before the fix, the transaction meets PostgreSQL's deadlock error or the timeout.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*DeployIntegrationTest' --tests '*SpacesResetIntegrationTest'` → FAIL.
- [ ] **Step 3: Implement.** Check every path that locks an airlock, a space or a version (`updateAirlock`,
  `updateVersion`, `approve`, `restart`, `BuildService.build`, `SpaceService.update`) against the order, and name
  them in the commit.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `fix(backend): a deploy keeps what a concurrent save wrote, and the reset locks rows in the writers' order`.

### Task 6: One borrowed name, errors since the version was created, the form's words pinned

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/airlock/AirlockService.java` (`lentTo`, `withBorrowedErrors`), `B/domain/builder/BuildService.java`
  (`toolsListed`), `B/domain/lending/LendingChecks.java` (`borrowing`)
- Test: `BT/application/AirlockIntegrationTest.java`, `BT/application/BuildIntegrationTest.java`

**The rules, to the line** (Decisions 7, 8, 9):
- "Borrowed" is `BorrowedTool.parse(name) != null`, everywhere a backend class asks it. `isBorrowed` stays only where
  the question is "not the code's" (`LendingState.ownTools`, `BuildService.toolsListed`'s own-tool branch).
- `lentTo(Airlock, List<VersionFormDTO>)`: callers pass the forms they already read, so `buildVersion` takes the form
  and `VersionFormDTO.from` runs once per row per answer.
- `withBorrowedErrors`: `since` = the later of `clock.instant().minus(BORROWED_ERRORS)` and the version's
  `createdAt().toInstant()`.

- [ ] **Step 1: Write the failing tests.**
  - `AirlockIntegrationTest`: `givenLinesBeforeTheVersionWasCreated_whenTheVersionIsRead_thenOnlyTheErrorsSinceItsCreation`.
    Failed borrowed calls are ingested, then the version's `created_at` is set after them by SQL, standing for a
    version created again under its name. Then one more failed call is ingested, and `borrowed_errors` counts that one
    alone.
  - `AirlockIntegrationTest`: one parameterized test,
    `givenABorrowedToolSection43Refuses_whenAVersionIsSavedInTheUi_thenItsSentenceInTheFormsWords`. Its rows are the
    limit (nine lending airlocks, as `DeployIntegrationTest`'s), a 65-character model name, a character outside
    `A-Z a-z 0-9 _ -`, and another tool's name, each with `DeployIntegrationTest`'s fixtures. Each answer is a 400 whose
    `errors` are exactly that sentence with `spec.tools ` read as `tools: `. For example:
    `tools: <a>/<t>: this version borrows from more than 8 airlocks (platform.lending.maxAirlocks)`.
  - `AirlockIntegrationTest`: `givenANameWithTwoSlashes_whenTheVersionIsRead_thenItIsNoBorrowedTool` (the version stored
    by SQL with `a/b/c`): `borrowed` is `[]`.
  - `BuildIntegrationTest`: `givenANameWithTwoSlashes_whenTheOpenedVersionIsListed_thenItIsNotOffered`.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*AirlockIntegrationTest' --tests '*BuildIntegrationTest'`
  → the window's test FAILS. The others pass already: Decision 8 changes no answer, and they pin the answers across it.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `fix(backend): a borrowed name is one parse, and a version's borrowed errors start at its creation`.

### Task 7: The trace page logs a depth refusal *(mechanical: Sonnet 5.5)*

**Files:**
- Modify: `B/domain/trace/TraceService.java` (`get`)
- Test: `BT/domain/trace/TraceServiceTest.java`

- [ ] **Step 1: Write the failing test** with `OutputCaptureExtension`, as `AuditTextWarningTest`. One parameterized
  test, `givenATraceThePageCannotShow_whenRead_thenGoneAndAWarningOnlyForTheDepthCap`, with two rows:
  - A chain of 201 spans: `gone`, and the output holds once
    `trace <id>: its spans nest deeper than the 200 levels the page shows: shown as gone`.
  - Spans of another space alone: `gone`, and no such line.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*TraceServiceTest'` → FAIL.
- [ ] **Step 3: Implement:** `TraceTree.of`'s empty answer is the depth cap. Log it at WARN with `TraceTree.MAX_DEPTH`,
  then answer `gone` as now.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test --tests '*Trace*'` → PASS.
- [ ] **Step 5: Commit** `fix(backend): a trace too deep for the page is logged, as the store's other caps are`.

### Task 8: The audit page names each side's version; the Tools page counts errors once per lending airlock *(mechanical: Sonnet 5.5)*

**Files:**
- Modify: `F/lib/types.ts` (`Lender` and `Borrower` gain `version?: string`), `F/components/AuditEvent.tsx`,
  `F/components/BorrowedTools.tsx`
- Test: `F/components/__tests__/Audit.test.ts`, `F/components/__tests__/BorrowedTools.test.ts`

**Words** (Decisions 10, 11):
- **Lent to:** `planning/workforce-cost/v1`, with the muted note "version as the borrowing airlock states it".
- **On a borrowed call:** `lent by hr-acme/hr-contracts/v2`.
- **A line without a version:** the airlock alone, as today.
- **The errors table:** the heading **Tool errors in the last day**, with the columns **Lending airlock** and
  **Errors**. Each row reads `toolErrorLabel(word): n, …`, "none", or "unknown".

- [ ] **Step 1: Write the failing tests.**
  - `Audit.test.ts`: `givenALentCallWithItsBorrowersVersion_whenShown_thenLentToNamesItAsStated`.
    `givenABorrowedCallWithTheLendingVersion_whenShown_thenLentByNamesIt`. And
    `givenALineWithoutVersions_whenShown_thenTheAirlocksAlone`, which keeps today's text.
  - `BorrowedTools.test.ts`: `givenTwoToolsOfOneLendingAirlock_whenRendered_thenItsErrorsOnceInTheErrorsTable`.
    `givenAnAirlockWithoutErrors_whenRendered_thenNoneInItsRow`.
    `givenErrorsTheBackendCouldNotRead_whenRendered_thenUnknownInEachAirlocksRow`.
- [ ] **Step 2: Run** `npm test -w apps/frontend` → FAIL.
- [ ] **Step 3: Implement.** The section's description drops "not for each tool".
- [ ] **Step 4: Run** `npm run lint && npm run format && npm test && npm run build` → PASS.
- [ ] **Step 5: Commit** `fix(frontend): the audit page names each side's version, and borrowed errors are counted once per lending airlock`.

### Task 9: The Python verifiers read a malformed grounding as Java does *(mechanical: Sonnet 5.5)*

**Files** (the set confirmed at approval; the full set is listed):
- Modify: `TP/company-planning/src/acme_planning/post_llm/cost.py`,
  `TP/company-hr/src/acme_hr/post_llm/contract_terms.py`, `TP/company-sales/src/acme_sales/post_llm/customer.py`,
  `TP/auditor/src/halvardfinch_audit/post_llm/period.py`,
  `TP/hospital/src/aldermoor_ehr/post_llm/{patient,formulary,latest_reading}.py`
- Test: each one's `tests/post_llm/test_*.py`, and its Java twin's verifier test under `TJ/<template>/src/test/…/post_llm/`

**The rule** (Decision 13): each module reads the parsed grounding through `_object(v)` (`v` if a dict, else `{}`),
`_array(v)` (`v` if a list, else `[]`) and `_text(v)` (`"null"` for `None`, the string itself, else `json.dumps(v)`),
where the Java twin uses `object`, `array` and string concatenation. No `grounding["…"]` or `figure["…"]` index is left.

- [ ] **Step 1: Write the failing tests,** one parameterized test per verifier in each language,
  `…given_a_malformed_grounding_when_verified_then_the_java_verdict` /
  `givenAMalformedGrounding_whenVerified_thenAVerdict`. The rows are the grounding `[]`, `{"figures": 3}`, a figure
  without `display` citing an evidence the exchange lacks, and a table whose cell is a string. Each row expects the
  verdict (status and note) that the Java twin gives, and the Java rows pin it there too.
- [ ] **Step 2: Run** `./gradlew pythonTest` → FAIL (`KeyError`, `TypeError`). `./gradlew :apps:cli:templateTest` →
  PASS: Java already gives a verdict.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./gradlew pythonTest :apps:cli:test spotlessCheck` → PASS.
- [ ] **Step 5: Commit** `fix(cli): the Python templates' verifiers give a verdict on a malformed grounding, as the Java ones do`.

### Task 10: The scripts: a lending failure is never retried; one copy of the shared helpers

**Implementer:** Opus 5.5.

**Files:**
- Modify: `scripts/lending_e2e.py`, `scripts/e2e-lending.py` (`ask_lent`), `scripts/e2e-borrowing.py`, `build.gradle.kts`
  (`pythonTest` runs `pytest("libs/sdk-python", "scripts/test_lending_e2e.py")`)
- Create: `scripts/test_lending_e2e.py`

**Interfaces:**
- Produces, in `scripts/lending_e2e.py`: `claims_of`, `instant`, `frames`, `cited`, `told`, `Asked` and `Stop`, moved
  (Decision 15), and

```python
def lending_failures(events: list[dict], line: dict | None, borrowed: set[str]) -> list[str]:
    """Why the ask's lending failed, one sentence each; [] when nothing of a lending failed (Decision 14).
    Judged before any of the model's choices, whatever the order of the tools a step needs."""
```

- [ ] **Step 1: Write `scripts/test_lending_e2e.py`** (stdlib and pytest only).
  - One parameterized test, `test_given_an_ask_when_judged_then_a_lending_failure_or_none`, with these rows:
    - a borrowed `tool_error` → failure;
    - a borrowed call, last of the needed tools, with neither evidence nor error → failure;
    - a stream `error` event after a borrowed call → failure;
    - a line entry of a borrowed tool with an error → failure;
    - a borrowed `unavailable` → failure;
    - an own tool's `tool_error` on its arguments → `[]`;
    - a clean ask → `[]`.
  - `test_given_frames_when_read_then_each_event` and `test_given_a_done_frame_when_cited_then_its_evidence_ids` over
    one recorded stream.
- [ ] **Step 2: Run** `uv run --project libs/sdk-python --frozen pytest scripts/test_lending_e2e.py` → FAIL.
- [ ] **Step 3: Implement.** `ask_lent` calls `lending_failures` before its loop over the needed tools. If
  `e2e-borrowing.py`'s asks have the same gap, they call it too. The two scripts' docstrings and headers say the
  rule.
- [ ] **Step 4: Run** the test → PASS. Then `./gradlew pythonTest` → PASS, `uvx ruff@0.17.6 check scripts/` → clean,
  and `uv run scripts/e2e-lending.py --help` and `uv run scripts/e2e-borrowing.py --help` → each prints its options.
- [ ] **Step 5: Commit** `test: the lending runs never ask again after a lending failed, and share one copy of their helpers`.

### Task 11: The two runs on a kind cluster

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 9, Task 10

**Implementer:** Opus 5.5.

The run's borrower is the `company-planning` template's Python airlock, which Task 9 changes.

**The install.** Copy plan O's recipe folder `/tmp/claude-1000/s/965278921058/scratchpad/kind-borrowing/` (its
`recipe.txt`, `up-base.sh`, `up-release.sh`, `build-images.sh`, `load-images.sh`, `airlocks.sh`,
`lending-airlocks.sh`, `finance.sh`, `run-e2e.sh`, `run-lending.sh`, `down.sh`) into this session's scratchpad, and
read `recipe.txt` first. Then:
- Build a new kind cluster (none runs now), as the project memory's note on kind clusters says.
- Build and load the images from this branch's head, and record the commit.
- Install the chart from `aisolate/charts/aisolate`'s `main`, and apply this branch's `crds/` server-side.
- Start `ollama.sh`.

If the folder is gone, build the install as `CONTRIBUTING.md` and the scripts' headers describe, and say so.

- [ ] **Step 1:** `run-e2e.sh` (`scripts/e2e-borrowing.py`, the four pairings) → every line PASS, exit 0. Keep the log.
- [ ] **Step 2:** `run-lending.sh` (`scripts/e2e-lending.py --setup --withdraw`) → every line PASS, exit 0. Keep the
  log.
- [ ] **Step 3:** A failure is reported with its log. A failure in the product comes back to the session running the
  plan, while one in a script is fixed in Task 10's files and run again.
- [ ] **Step 4:** `down.sh`; the cluster is gone (`kind get clusters` lists none of it).

Nothing is committed by this task: its outcome is the two logs' PASS lines, for the merge request.

### Task 12: The pages and the release notes *(mechanical: Sonnet 5.5)*

**After:** Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10

**Files:**
- Modify: `docs/lending.md`, `docs/api.md`, `docs/security.md`, `docs/audit.md`, `docs/observability.md`,
  `CONTRIBUTING.md`
- Create: `docs/releases/0.1.55.md`

- [ ] **Step 1: The pages,** each to the line:
  - `lending.md`, the record's paragraph on `actor` (:202-204): the auditor reads every `actor`, an auditor who
    develops the space included, while a developer reads `null` on `borrower_version` whatever their token holds.
    Its **Borrowed tools** paragraph (:177-181) gains the errors table, counted from the version's creation, 24 hours
    at most.
  - `api.md`: `actor` and `unseen` (:348-357) as Decision 4. `borrowed_errors` (:65): "the last 24 hours, and none
    from before the version was created".
  - `security.md:1153`: the same rule as `lending.md`, in one sentence.
  - `audit.md`, "Lending on the page" (:316-325): **Lent to** and `lent by` with the version, and the note that the
    borrowing airlock states it.
  - `observability.md`: where a trace over the caps reads `gone`, each of the three caps logs a warning naming the
    trace.
  - `CONTRIBUTING.md`: the scripts' helpers live in `scripts/lending_e2e.py`, tested by `pythonTest`. A lending
    failure ends a run's step at once, and an ask is made again only for the model's own choices.
- [ ] **Step 2: The release notes** `docs/releases/0.1.55.md`, in `0.1.54.md`'s shape: one paragraph; Highlights (the
  deploy and the reset under concurrency, who reads the record's `actor`, the version's errors, the audit page's
  versions, the Python verifiers); Downloads; Images; Upgrading (migration V12, the chart unchanged since 0.2.24);
  Documentation.
- [ ] **Step 3: Check** every link and anchor the pages name. No "application", "app" or "turn". The lines are
  wrapped at 120 columns.
- [ ] **Step 4: Commit** `docs: lending's deferred minors, and the release notes of 0.1.55`.

### Task 13: The version, the suites, the review of the whole branch and the merge request

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12

**Implementer:** the planning session itself, on Opus 5.5.

**Files:**
- Modify: `gradle.properties` (`version=`), and the release notes' name if the number moved

- [ ] **Step 1: Version and checks.** Set `version=` to the number after `origin/main`'s. Then run
  `./gradlew spotlessCheck test pythonTest` and
  `npm run lint && npm run format && npm test && npm run build` → all PASS. A failure of the known airlock flake alone
  (`OpenAiChatIntegrationTest`'s mid-stream test) is checked against `origin/main` with `--rerun` before anything
  else.
- [ ] **Step 2: The review of the whole branch:** each of !67's deferred items against its Decision and its test. Then
  the guarantees the tasks name: Task 4 against section 7.4's readers, Task 5 against the lock order of every path it
  lists, and Task 1 against the strict point on `borrower_version`.
- [ ] **Step 3: The merge request,** after looking at the open merge requests and running pipelines. Its title is
  `fix: lending's deferred minors`. Its body is each item with its fix and test, the decisions, Task 11's lines and
  what is left out (Global Constraints). Then `cm progress plan link --mr <url>`, and the merge as answered at approval.

## Self-review

- **Coverage of !67's list.** Every item maps to a Decision and a task:

  | Item | Decision | Task |
  |---|---|---|
  | The record's marks | 1 | 1 |
  | `LendingRecord` decomposed | 2 | 3 |
  | The index | 3 | 2 |
  | R14 and the auditor | 4 | 4 |
  | A stale lending under a `PUT` | 5 | 5 |
  | The reset's order | 6 | 5 |
  | The UI form's words | 7 | 6 |
  | Two predicates | 8 | 6 |
  | The errors' day | 9 | 6 |
  | Versions on the lines | 10 | 8 |
  | The repeated count | 11 | 8 |
  | The depth log | 12 | 7 |
  | The Python verifier | 13 | 9 |
  | A crash as a retry | 14 | 10 |
  | The helpers | 15 | 10 |
  | The chart's commit | 17 | none: nothing to do |

  `service.instance.id` is m6's. The pages are Task 12.
- **Types.** `Creator.BACKEND`, `LendingEvent`'s five factories, `LendingEvents.lockForReconciliation`,
  `LendingState.runsChat`, `SpaceRepository.lockAll`, `AirlockRepository.lockAll`, `lending_failures` and the index
  `lending_events_entry` are each produced once, by the task that names them.
- **Review Focus.** Item 1 is held by Task 5's reset rows, 2 by Task 4, 3 by Task 6, 4 by Task 10 and 5 by Task 5's
  deploy rows.
- **After lines.** Task 3 consumes Task 2's constants and is guarded by Task 1's tests. Tasks 11, 12 and 13 come
  after what they run, describe or ship. The others build on `main` alone.
