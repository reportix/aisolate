# Lending Tools, Plan P: The Backend, the AIsolate UI and the Rest Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The backend stores, checks and records lendings: the deploy and the airlock's `PUT` take `spec.lending`, a
deploy refuses what section 4.3 refuses in its words, an append-only `lending_events` holds every change, two endpoints
show a lending airlock's borrowers, and the AIsolate UI, a third CLI template, the documentation and one end-to-end run
on a cluster complete the design.

**Architecture:** The backend works out what is lent from its own rows, by the rules the controller's `Lendings`
applies, and uses that one answer for the deploy's refusals, the version's page and the record. The record is a
reconciliation: once per transaction, just before it commits, the stored state is compared with the state the record
last wrote, and what changed is appended. The trace page shows each team the spans of its own spaces. The AIsolate UI
reads all of it through the two new endpoints, the airlock's answer and the version's answer.

**Tech Stack:** Java 25, Spring Boot with `JdbcClient` and Flyway, PostgreSQL; Next 16 with React 19 and vitest for the
AIsolate UI; the CLI's Java and Python templates against `libs/sdk` and `libs/sdk-python`; Python 3.13 with `uv` for
the end-to-end script; Helm in the chart's own repository.

**Spec:** `docs/superpowers/specs/2026-12-05-lending-tools-design.md`: sections 4.1 (what saving refuses), 4.3, 4.4, 7,
11, 13 and 14, with 6, 8, 9 and 10 for what the pages say. This is plan P of its section 15; plans M
(`docs/superpowers/plans/2026-12-05-lending-documents-controller.md`, !63), N (`…/2026-12-05-lending-side.md`, !64)
and O (`…/2026-12-06-borrowing-side.md`, !66) built the documents, the controller, the lending entry and the borrowing
side. The door it resembles is `docs/superpowers/specs/2026-12-02-outside-agents-design.md`, section 5.

## Global Constraints

- **No customer names** anywhere in this repository or the chart's: code, comments, documents, test data, this plan,
  commit messages, branch names, merge request text. The progress hub's epic name is never copied into a file.
- **The repository's conventions** (`CONTRIBUTING.md`): Conventional Commits, every commit signed off (`git commit -s`),
  never "application", "app" or "turn"; a change to behaviour updates its page in `docs/` in the same merge request;
  the merge request bumps `version=` in `gradle.properties`. Java tests `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert`; Python `test_given_<state>_when_<action>_then_<outcome>` with `# Arrange`,
  `# Act`, `# Assert`; the AIsolate UI's `givenX_whenY_thenZ` with the same comments. The same logic over several
  inputs is one parameterized test. Comments say why. The AIsolate UI's words (`apps/frontend/README.md`): Models,
  never LLMs; a version, never an AirlockVersion.
- **Names from the design, kept:** `lending_events` and its five events `lent`, `tools_changed`, `version_moved`,
  `withdrawn`, `borrower_version`; `GET /v1/spaces/{space}/airlocks/{airlock}/lending` and `GET …/lending/events`;
  `lending` on the airlock's `PUT` and `GET`; `platform.lending.maxAirlocks`, default **8**; the sentences of 4.1 and
  4.3 byte for byte (Decision 3 and Task 4 name each).
- **The one sentence.** A borrowed tool that is not lent is refused with
  `spec.tools <airlock>/<tool> is not lent to this airlock`, after the deploy's prefix
  `aisolate.yaml: AirlockVersion <name>: `, the same bytes, the same status and nothing else in the answer whether the
  other airlock does not exist, has no such tool, lends it to someone else, lends it to an airlock of that id in
  another space, or names a lending version that cannot lend. "Lent" is never computed by looking the named airlock
  up: a lookup can answer 404, and a 404 tells. The version's page says `lent: false` for all of them alike.
- **`borrower_version` is how a lending team learns that its rows reach a new model.** It is written whenever a
  version of a borrowing airlock starts to borrow from a lending airlock or changes its models while it does, whatever
  save caused it: the version's own, its airlock's, its space's, the global models', a build, or the lending made anew.
- **A lending is never dropped unsaid.** Every save path that writes an airlock writes its stored `lending` back or
  the one it was given; none sends an airlock without it.
- **Two runtimes.** Nothing here changes what an airlock pod or an MCP server does. Task 1 moves a loader rule into a
  function and keeps its words, which `conformance/cases/documents/lending.json` pins in both runners; both run.
- **Three tool calls per exchange stay three.** Nothing here touches the bound.
- **Upgrades are not a concern.** AIsolate has one install, which can be reset. The backend's schema gains one
  migration; code deployed before Task 6 has no input schemas, and the pages say nothing of how to carry it across.
- **Not in this plan:** the demo install (another repository; the outcome names what it needs), any change to the
  airlock pods, the MCP servers or the controller beyond what Task 1 moves.
- **Working.** The branch `feat/lending-backend-ui` in this checkout, never a git worktree. The suites run locally
  before a push. Merge requests merge one at a time, with one live pipeline in the repository: look at the open merge
  requests and the running pipelines before pushing, and merge only when Federico Cavalieri asks. The chart's change is
  a merge request of its own in `aisolate/charts/aisolate`.
- **No new dependency.** Versions stay pinned.
- **Models.** Implementers run on Opus 5.5, on Sonnet 5.5 for a task marked *mechanical*; every reviewer on Opus 5.5;
  nothing on Haiku and nothing on Fable 5.2. A refused or rate-limited model is waited for and retried, never
  substituted. The final review of the whole branch is the planning session's own (Task 17).

## Decisions this plan takes

The design calls its names, limits and parameters open to review. **Every one is kept**; where the code gives a reason
to add a name, it is said. Where the design leaves a point to this plan, the plan decides as follows. Four are **to
confirm at approval**.

1. **The backend's limit.** `platform.lending.maxAirlocks` reaches the backend as `aisolate.lending.max-airlocks`
   (`AISOLATE_LENDING_MAX_AIRLOCKS`, default 8, at least 1 or the backend does not start), set by the chart from the
   same value the controller reads. Today only the controller knows it (`ControllerProperties.Lending`), and the deploy
   must count against it.
2. **The deploy takes `lending`.** Plan M's refusal (`spec.lending: a deploy does not write an airlock's lending`) goes.
   As for `toolCallers`, a file that writes the key replaces the stored block whole, `lending: {to: []}` withdraws every
   entry, and a file without the key keeps the stored block. The airlock's `PUT` takes `lending` as it takes
   `tool_callers`: absent or null lends nothing, so the AIsolate UI sends the stored block back on every save of the
   airlock (Global Constraint, Task 9).
3. **What saving a lending refuses, and when.** The block's own rules are the loader's, in its words without the
   `spec.` prefix, from one function both use (Task 1): `lending.version is required`, `lending.to[0].tools
   hr-contracts/read is a borrowed tool: no tool is lent onward`, and the rest. What depends on the versions is checked
   at the end of the save's transaction, after a deploy has saved its version too, so that one deploy may create a
   version and lend it:
   - `lending.version <v> is no version of this airlock`
   - `lending.version <v> is a gateway: a gateway runs no tool and cannot lend`
   - `lending.version <v> is a draft: a draft answers its testers alone and cannot lend`
   - `lending.to[<i>].tools <t> is not a tool of version <v>` (the design's sentence; the deploy prefixes
     `Airlock <id>: `, giving `Airlock hr-contracts: lending.to[0].tools read_payroll is not a tool of version v2`)

   A stopped or Invalid built version is a chat version and no draft: it may be named, and lends nothing while it runs
   nothing. Only a block with at least one entry is held to the versions.
4. **A save of the lending version that drops a lent tool is refused**, by the version's form and by a deploy:
   `tools: <t> is lent by this airlock's lending (lending.to[<i>]); take it out of the lending first`. Section 8 says a
   tool is taken from a borrower only by removing it from the lending; a version saved without it would take it all the
   same. **To confirm at approval** (the alternative lets the controller drop it with a `status.problems` line).
5. **Where section 4.3 is checked.** A deploy checks the version's borrowed tools before the version is saved, with
   `Borrowing.check` (plan M) over what the backend works out as lent (Decision 6), and refuses with every sentence it
   gives, each prefixed `aisolate.yaml: AirlockVersion <name>: `. Past `maxAirlocks` the deploy refuses the whole
   version, as plan M's Decision 8 announced. A version saved in the AIsolate UI is refused the same, each sentence's
   `spec.tools ` read as `tools: `. Building is unchanged (4.4): a built version's tools are a subset of its opened
   version's, which was checked when it was saved, and the controller leaves out what is no longer lent.
6. **What is lent, in the backend.** An entry lends when its airlock's block names it, its lending version is a chat
   version of that airlock that runs and is no draft (`Effective` present, no gateway, no built draft), and its tools
   are the entry's that the version lists. A borrower `(space, airlock)` is lent what the entries naming exactly that
   space and that airlock lend, never by itself. This mirrors `Lendings.resolve`; the controller stays the enforcing
   side, and the backend's answer is what a developer is told.
7. **The record is a reconciliation.** `lending_events` is written by comparing, once per transaction just before it
   commits, what the rows say now with what the record last wrote, and appending the difference; a refused save rolls
   back with its rows. Every service that writes an airlock, a version, a space's or the global models, a build or a
   publication step marks its transaction; the resync's schedule reconciles too, as actor `aisolate`, so a path that
   forgot to mark is recorded within five minutes. The events:

   | Event | Written when |
   |---|---|
   | `lent` | an entry starts to lend: added to a block whose lending version can lend, or that version can lend again (built again, restarted, repaired) |
   | `tools_changed` | an entry that lends has other tools |
   | `version_moved` | the block names another version |
   | `withdrawn` | an entry stops lending; `why` is `removed` (out of the block), `version` (the lending version can lend no more) or `deleted` (the airlock is gone) |
   | `borrower_version` | a running chat version of the borrowing airlock lists a tool the entry lends, and its models differ from the ones the record last wrote for it since the entry last became `lent` |

   **To confirm at approval:** `lent` again when the lending version runs again (the design's table names an entry
   added; a secret is made anew then, section 5.1).
8. **A version's models.** `borrower_version` holds the model that answers, as `{id, provider, model}` resolved over
   the version, its airlock, its space and the global models (`AirlockVersion.MainLlm`): an id can be redefined to name
   another model, and the record must see that. Models a handler names at run time (`aisolate.llm("…")`) are not
   known; `docs/lending.md` says so.
9. **Rows a developer has not seen.** A per-developer marker, `lending_seen (space, airlock, email, seen)`: the events
   endpoint answers `unseen` on each row for a developer of the space and records the newest id it returned as seen;
   the admin and the auditor get `unseen: null` and record nothing. No third endpoint. **To confirm at approval.**
10. **The counts.** Calls are the lending airlock's `tool_call` lines naming a `borrower`, people the distinct
    `user_email` among them (a machine client's calls count as calls), by UTC day, for the last 30 days. Refusals stay
    in the audit.
11. **Before the version is moved.** The code's tools gain their input schema (`JarInspector.Tool.inputSchema`, from
    the SDK's `Tool.inputSchema` and the Python manifest's `input_schema`), stored with the code. The lending endpoint
    lists, for each other chat version of the airlock that is no draft, the lent tools it lacks and those it lists with
    another input schema, with who borrows them.
12. **The borrowing team's view is in the version's answer,** not a third endpoint: `borrowed` (each borrowed name,
    its airlock, `lent` now) on every version answer, `borrowed_errors` (the last 24 hours' tool errors by lending
    airlock, from its exchange lines' borrowed calls and `unavailable`) on the single version's.
13. **Builders are offered borrowed tools** (4.4): the opened version's borrowed names, each with its lending airlock;
    a built version takes them as any tool.
14. **The trace page reads a joined trace.** Up to eight lines of the trace are read among the spaces the caller
    reads; the line shown is the exchange line when there is one, else the newest. A span's space is its own
    `aisolate.space` tag, else its nearest tagged ancestor's; the caller is shown the spans of the spaces it reads and
    nothing of the others. The `gone` answer for a second space goes: no span of a space the caller does not read is
    ever shown, which is what that answer protected.
15. **The template is `company-planning`,** airlock `workforce-cost` (the design's example), in Java and in Python. It
    borrows `hr-contracts/read_contract_terms`: the `company-hr` template has no `read_headcount`, so the design's
    example name is not a tool it lends. It reads its own `finance.budgets` through `read_budget`, in a new `finance`
    schema of the compose stack's `acme`, with the role `aisolate_finance`. **To confirm at approval** (the name).
16. **The end-to-end run** is `scripts/e2e-lending.py`, on plan O's kind cluster `aisolate-borrowing-e2e`, rebuilt
    from this branch: lending airlocks `hr-space/hr-contracts` (Java) and one in a second space (Python), the
    template's airlock as the borrower in a third, all written through the backend's API. It waits each write out as
    `scripts/lending_e2e.py` does: until the Secrets agree, then the kubelet's 90 s.
17. **No conformance case.** No pod and no MCP server changes; Task 1's move is pinned by the existing cases.
18. **Two merge requests:** this repository's, and the chart's (the backend's limit). The chart's may merge first: an
    older backend ignores the variable.
19. **The documentation:** `docs/lending.md` (new) and every page of the design's section 13, the two windows of about
    90 s plan O saw among them, and the release notes `docs/releases/<the version>.md`.

## Questions at approval

1. Decisions 4, 7 (`lent` again on restart), 9 and 15.
2. **Plan O's merge request** https://gitlab.reportix.com/aisolate/aisolate/-/merge_requests/66 is open, green and
   mergeable. This branch starts from its head; Task 1 waits until it is merged, by Federico Cavalieri's ask.
3. **The chart's clone** `/home/federico/reportix/aisolate/charts/aisolate` was clean, on `main`, level with
   `origin/main`, with no open merge request. Task 15 starts only on a clean, idle clone; otherwise it stops and asks.
4. **The execution method.**

**Answered on 2026-12-06** by Federico Cavalieri, "all as recommended": Decisions 4, 7, 9 and 15 as written;
subagent-driven execution; !66 merged (`ce435834`), and this branch rebased onto it.

## Review Focus

1. **A save from another tab of the airlock** (its models, its data sources, its name). Expected: the stored lending
   goes back unchanged, and nothing is withdrawn. Test: Task 9 (`scope.test.ts`), Task 3 (the `PUT` without the key
   withdraws, which is why the UI must send it).
2. **A first deploy of a lending project** whose Airlock lends the version the same file creates. Expected: saved, and
   `lent` recorded once. Test: Task 3, Task 5.
3. **An airlock id freed and taken by another team.** The lending names `(planning, workforce-cost)`; an airlock
   `workforce-cost` now lives in `sales`. Expected: its deploy gets the one sentence, its version page `lent: false`,
   and the lending's record still names `planning/workforce-cost`. Test: Task 4, Task 7.
4. **A published built version that lends, stopped by its builder and restarted.** Expected: `withdrawn` (`why`
   `version`) then `lent`, and the lending endpoint's borrower `lends: false` in between. Test: Task 5, Task 6.
5. **A borrowing version whose model changes through its space's model of that id.** Expected: one `borrower_version`
   with the new model at each lending airlock it borrows from. Test: Task 5.

## File structure

`B/` is `apps/backend/src/main/java/com/reportix/aisolate/backend/`, `BT/` its tests'
`apps/backend/src/test/java/com/reportix/aisolate/backend/`; `M/` is `apps/backend/src/main/resources/db/migration/`;
`L/` is `libs/config/src/main/java/com/reportix/aisolate/config/`, `LT/` its tests'; `F/` is `apps/frontend/src/`;
`T/` is `apps/cli/src/main/templates/company-planning/`, `TP/` `apps/cli/src/main/templates-python/company-planning/`.

| Area | Files |
|---|---|
| The block's rules | `L/LendingRules.java` (new), `L/ConfigurationLoader.java`, `LT/LendingRulesTest.java` |
| The limit and what is lent | `B/infrastructure/lending/LendingProperties.java`, `B/domain/lending/LendingState.java` (new) |
| Saving a lending | `B/domain/airlock/{LendingFormDTO,AirlockFormDTO,Airlock,Documents,AirlockService}.java`, `B/domain/lending/LendingChecks.java` (new), `B/domain/deploy/{DocumentForms,DeployService}.java` |
| The record | `M/V11__lending_events.sql`, `B/domain/lending/{LendingEvents,LendingEvent,LendingRecord}.java` (new), the services that mark |
| The endpoints | `B/application/LendingController.java`, `B/domain/lending/{LendingService,LendingDTO}.java` (new), `B/infrastructure/security/Access.java`, `B/domain/deploy/{JarInspector,ManifestReader}.java`, `B/domain/audit/AuditRepository.java` |
| The borrowing view, builders | `B/domain/airlock/AirlockVersion.java`, `AirlockService.java`, `B/domain/builder/{BuildService,OpenedVersionDTO}.java` |
| The trace page | `B/domain/trace/{TraceService,TraceTree}.java`, `BT/…/traces` fixture |
| The AIsolate UI | `F/lib/{types,api,scope,audit,trace}.ts`, `F/components/{IdentityForm,LendingFields,LendingSection,AuditEvent,BuildEditor}.tsx`, the airlock's Overview and the version's Tools pages |
| The template | `T/…`, `TP/…`, `apps/cli/src/main/java/com/reportix/aisolate/cli/CreateCommand.java`, `apps/cli/build.gradle.kts`, `templates-python/test_same_as_java.py`, `docker/postgres/acme/0{1,2,3}_*.sql` |
| The run | `scripts/e2e-lending.py` (new), `scripts/lending_e2e.py`, `CONTRIBUTING.md` |
| Pages | `docs/lending.md` (new), the pages of section 13, `README.md`, `docs/releases/<version>.md` |
| Chart | `aisolate/charts/aisolate`: `chart/templates/platform/backend/deployment.yaml`, `chart/values.yaml`, `tests/chart/verify-render-invariants.sh`, the generated table |

## Before Task 1

- [ ] **!66 is merged** (by Federico Cavalieri's ask). `git fetch`; rebase `feat/lending-backend-ui` onto
  `origin/main` (a merge commit keeps plan O's commits, so the rebase replays this plan's alone).
- [ ] `cm progress show`, then `cm progress task start <n>` before each task and `cm progress task done <n>` once it
  is reviewed and committed.
- [ ] Look at the open merge requests; a Renovate one that merges first and touches a lock file this branch touched is
  rebased over, keeping both.

---

### Task 1: The lending block's rules, one function for the loader and the form *(guarantee: authorization: who is lent what; no lending onward)*

**Implementer:** Opus 5.5.

**Files:**
- Create: `L/LendingRules.java`, `LT/LendingRulesTest.java`
- Modify: `L/ConfigurationLoader.java` (`validateLending`, `validateLentTools`)

**Interfaces:**
- Produces:

```java
public final class LendingRules {
  /**
   * The block's problems in the loader's words after its "spec." prefix, in the loader's order:
   * "lending.version is required", "lending.to[0].tools hr-a/read is a borrowed tool: no tool is
   * lent onward", "lending.to lists workforce-cost twice". Empty for a null block.
   *
   * @param airlockId the lending airlock's id, which no entry may name
   */
  public static List<String> problems(String airlockId, AirlockDocument.Lending lending);
}
```

- [ ] **Step 1: Write `LendingRulesTest`,** one parameterized test
  `givenALendingBlock_whenChecked_thenTheLoadersWordsWithoutItsPrefix` over every case of
  `conformance/cases/documents/lending.json` that the loader refuses for the block, each expecting that case's
  sentence with `<where>: spec.` taken off; and `givenNoBlock_whenChecked_thenNothing`.
- [ ] **Step 2: Run** `./gradlew :libs:config:test --tests '*LendingRulesTest'` → FAIL (no such class).
- [ ] **Step 3: Implement.** Move the body of `validateLending` and `validateLentTools` into `LendingRules.problems`,
  the names check included; `validateLending` becomes
  `LendingRules.problems(airlock.name(), lending).forEach(p -> problems.add(where + ": spec." + p))`.
- [ ] **Step 4: Run** `./gradlew :libs:config:test` and `./gradlew pythonTest` → PASS: the Java and the Python runners
  of `documents/lending.json` still give every sentence.
- [ ] **Step 5: Commit** `refactor(config): the lending block's rules as one function`.

### Task 2: The backend's limit and what is lent *(guarantee: authorization: who is lent what, and by which version)*

**Implementer:** Opus 5.5.

**Files:**
- Create: `B/infrastructure/lending/LendingProperties.java` (found by `@ConfigurationPropertiesScan`),
  `B/domain/airlock/LendingFormDTO.java`, `B/domain/lending/LendingState.java`,
  `BT/domain/lending/LendingStateIntegrationTest.java`, `BT/infrastructure/lending/LendingPropertiesTest.java`
- Modify: `B/domain/airlock/AirlockFormDTO.java` (the field alone: Task 3 validates, saves and renders it),
  `B/domain/airlock/AirlockRepository.java` (one read of every airlock whose definition holds a lending)

**Interfaces:**
- Consumes: `Effective.of(Row, Function<String, Row>)`, `AirlockVersionRepository.Row`.
- Produces:

```java
/** The block as the form holds it; null on an airlock that lends nothing. */
@JsonNaming(SnakeCaseStrategy.class)
public record LendingFormDTO(String version, List<Borrower> to) {
  public record Borrower(String space, String airlock, List<String> tools) {}
  public AirlockDocument.Lending toDocument();
  public static LendingFormDTO of(AirlockDocument.Lending lending); // null for null
}
// AirlockFormDTO gains a last component, LendingFormDTO lending, kept null when absent; the
// definition JSON stores it as every other field.

@ConfigurationProperties("aisolate.lending")
public record LendingProperties(@DefaultValue("8") int maxAirlocks) {
  // at least 1, else "aisolate.lending.max-airlocks: at least 1, not <n>" and no start
}

@Service
public class LendingState {
  /** One entry that lends now: its block names it and its lending version can lend. */
  public record Lent(String lenderSpace, String lender, String version,
      String borrowerSpace, String borrower, List<String> tools) {}

  /** Every entry that lends now, across the install, by lender then by the block's order. */
  public List<Lent> lent();

  /**
   * What each airlock lends to the airlock {@code borrower} of {@code borrowerSpace} now, by lending
   * airlock: Borrowing.check's {@code lent}. Built from {@link #lent()} alone.
   */
  public Map<String, List<String>> lentTo(String borrowerSpace, String borrower);

  /** A stored version can lend: a chat version that runs and is no draft. */
  public static boolean canLend(Row row, Function<String, Row> byName);
}
```

**The rule, to the line** (Decision 6). An entry `to[i]` of airlock A's block lends tools `T` when: A exists; the
block's `version` names a row of A for which `canLend` holds (`Effective.of(row, …)` is present, its form is no
gateway, and `row.built()` is null or neither `DRAFT` nor `AWAITING_APPROVAL`); and `T` = the entry's tools that the
effective form's tools list, kept only when not empty. `lentTo(s, b)` = the `T` of every lending entry with
`borrowerSpace == s`, `borrower == b` and `lender != b`. Nothing here reads an airlock by the id a version names.

- [ ] **Step 1: Write `LendingStateIntegrationTest`** (Testcontainers' PostgreSQL, as `AirlockIntegrationTest`), one
  parameterized test `givenALendingAndAVersion_whenWhatIsLentIsAsked_thenOnlyAVersionThatCanLendLends` over: a
  developer's chat version with code (lends); the block naming no such version; a gateway; a built draft; a built
  version awaiting approval; a published built version (lends); a stopped one; an Invalid one; an entry tool the
  version does not list (left out; an entry left with none lends nothing). Then
  `givenAnEntryNamingAnotherSpace_whenLentToIsAsked_thenNothingForTheSameIdHere` (`workforce-cost` lent in `planning`,
  asked for `sales`), `givenAnAirlockNamingItself_whenLentToIsAsked_thenNothing`, and
  `givenTwoLenders_whenLentToIsAsked_thenEachWithItsTools`. And `LendingPropertiesTest`:
  `givenZero_whenBound_thenTheBackendDoesNotStart`.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*LendingState*' --tests '*LendingProperties*'` → FAIL.
- [ ] **Step 3: Implement** `LendingProperties` (as `BuilderProperties`) and `LendingState`.
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(backend): what is lent, from the backend's own rows`.

### Task 3: The airlock's form, its `PUT`, its `GET` and the deploy take `lending` *(guarantee: authorization: a lending is saved whole or refused, never dropped unsaid)*

**After:** Task 1, Task 2

**Implementer:** Opus 5.5.

**Files:**
- Create: `B/domain/lending/LendingChecks.java`
- Modify: `B/domain/airlock/{AirlockFormDTO,Airlock,Documents,AirlockService}.java`,
  `B/domain/deploy/{DocumentForms,DeployService}.java`
- Test: `BT/domain/airlock/{AirlockFormDTOTest,AirlockJsonTest,DocumentsTest}.java`,
  `BT/domain/deploy/{DocumentFormsTest,DeployServiceTest}.java`, `BT/application/{AirlockIntegrationTest,DeployIntegrationTest}.java`

**Interfaces:**
- Consumes: `LendingRules.problems` (Task 1); `LendingFormDTO`, `AirlockFormDTO.lending`, `LendingState.canLend`
  (Task 2).
- Produces:

```java
// Airlock's JSON gains "lending" after "conversations"; Documents.toAirlock writes it, null leaving no key.

@Service
public class LendingChecks {
  /** Decision 3's version sentences for the airlock's block; empty when it holds or has no entry. */
  public List<String> lendingProblems(Airlock airlock);
  /** Decision 4: the lent tools a save of {@code version} with {@code tools} would drop. */
  public List<String> droppedLentTools(Airlock airlock, String version, List<String> tools);
}
```

- [ ] **Step 1: Write the tests.**
  - `AirlockFormDTOTest`: `givenALendingBlock_whenValidated_thenTheLoadersRulesInTheFormsWords` over a missing
    version with entries, a lending to itself, an airlock twice, a borrowed tool, `*`, an entry without tools:
    `validate()` holds exactly `LendingRules.problems`'s sentences; `givenNoLending_whenRead_thenNull`.
  - `AirlockJsonTest`: `givenAnAirlockThatLends_whenWritten_thenLendingAfterConversations`.
  - `DocumentsTest`: `givenAnAirlockThatLends_whenItsDocumentIsMade_thenSpecLendingAsStored`;
    `givenAnAirlockThatLendsNothing_whenItsDocumentIsMade_thenNoLendingKey` (its revision stays).
  - `AirlockIntegrationTest`, one parameterized test
    `givenALendingThatDoesNotHold_whenTheAirlockIsSaved_thenRefusedInOneSentenceAndNothingSaved` over Decision 3's four
    sentences, each the `errors` of a 400 and the stored airlock unchanged; `givenALendingThatHolds_whenSaved_thenItIs
    AnsweredByGetAndWrittenToTheCluster`; `givenAnAirlockThatLends_whenSavedWithoutTheKey_thenItLendsNothing`;
    `givenTheLendingVersion_whenSavedWithoutALentTool_thenRefused` (Decision 4's sentence) and the same through a
    deploy, prefixed `AirlockVersion <name>: `.
  - `DocumentFormsTest`: replace `givenAProjectAirlockWithALendingBlock_whenToAirlockForm_thenRefusedAndNothingDropped`
    with `givenAProjectAirlockWithALendingBlock_whenToAirlockForm_thenTheFormHoldsIt`,
    `givenAProjectAirlockWithoutLending_whenToAirlockForm_thenTheStoredOneIsKept`; keep the loader's own refusal case.
  - `DeployServiceTest`: `givenOnlyTheLendingChanges_whenCompared_thenTheAirlockChanges`.
  - `DeployIntegrationTest`: `givenAProjectThatCreatesAVersionAndLendsIt_whenDeployed_thenSaved`;
    `givenALendingNamingAToolTheVersionLacks_whenDeployed_thenTheDesignsSentence`, whose `errors` are exactly
    `["Airlock hr-contracts: lending.to[0].tools read_payroll is not a tool of version v2"]` and nothing is saved.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*AirlockFormDTOTest' --tests '*AirlockJsonTest'
  --tests '*DocumentsTest' --tests '*DocumentFormsTest' --tests '*DeployServiceTest' --tests '*AirlockIntegrationTest'
  --tests '*DeployIntegrationTest'` → FAIL.
- [ ] **Step 3: Implement.**
  - `AirlockFormDTO.validate()` adds `LendingRules.problems(id, lending.toDocument())` as they come (they start with
    `lending`); `toString` stays the API's JSON.
  - `AirlockService.createAirlock` and `updateAirlock` call `checks.lendingProblems(saved)` as their transaction's last
    step and throw `InvalidFormException` with them; `updateVersion` and `createVersion` throw
    `checks.droppedLentTools(...)` beside `validateVersion`'s errors.
  - `DocumentForms.toAirlockForm` drops the refusal and fills `lending` with
    `written.has("lending") ? LendingFormDTO.of(parsed.spec().lending()) : base.lending()`.
  - `DeployService.save`: `createAirlock` and `updateAirlock` gain an overload with a last `boolean checkLending`,
    which the AIsolate UI's path passes `true` and the deploy `false`; the deploy then calls `lendingProblems` after the
    version is saved, inside the same transaction, prefixing `Airlock <id>: ` through `prefixed`.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): the airlock's form and the deploy take a lending, and refuse one that does not hold`.

### Task 4: The deploy's refusals of section 4.3 *(guarantee: authorization: one sentence for a tool that is not lent; what a version may borrow)*

**After:** Task 2, Task 3

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/lending/LendingChecks.java`, `B/domain/deploy/DeployService.java`,
  `B/domain/airlock/AirlockService.java` (`createVersion`, `updateVersion`)
- Test: `BT/application/DeployIntegrationTest.java`, `BT/application/AirlockIntegrationTest.java`

**Interfaces:**
- Consumes: `LendingState.lentTo`, `LendingProperties.maxAirlocks` (Task 2); `Borrowing.check` (plan M).
- Produces: `LendingChecks.borrowing(Airlock airlock, List<String> tools) -> List<String>`, Borrowing.check's
  `problems()` as written (`spec.tools …`), with `lentTo(airlock.spaceId(), airlock.id())`.

**The rule, to the line.** `DeployService.save`, after `DocumentForms.parse` and before the version is created or
updated, throws `InvalidFormException` with `"aisolate.yaml: AirlockVersion " + project.name() + ": " + problem` for
each problem of `checks.borrowing(airlock, document.spec().tools())`. `AirlockService.createVersion` and
`updateVersion` add, for a chat version, each problem with its leading `spec.tools ` replaced by `tools: `. The
sentences are plan M's `Borrowing` table, unchanged:

| Holds when | Sentence after the prefix |
|---|---|
| the airlock is past `maxAirlocks` | `spec.tools <a>/<t>: this version borrows from more than <max> airlocks (platform.lending.maxAirlocks)` |
| not lent | `spec.tools <a>/<t> is not lent to this airlock` |
| the model's name is longer than 64 | `spec.tools <a>/<t>: the model would see it as <a>__<t>, longer than 64 characters` |
| a character outside `A-Z a-z 0-9 _ -` | `spec.tools <a>/<t>: the model would see it as <a>__<t>, which holds a character outside A-Z a-z 0-9 _ -` |
| the name of another tool | `spec.tools <a>/<t>: the model would see it as <a>__<t>, the name of another tool of this version` |

- [ ] **Step 1: Write the failing tests.**
  - `DeployIntegrationTest`, one parameterized test
    `givenABorrowedToolThatIsNotLent_whenDeployed_thenTheSameAnswerWhateverTheReason` over six faces, each deploying
    `workforce-cost-v1` in `planning` with `tools: [estimate_cost, <name>]`:
    1. `ghost/read_contract_terms`: no airlock `ghost` anywhere;
    2. `hr-contracts/no_such_tool`: `hr-contracts` lends `read_contract_terms` to `planning/workforce-cost`;
    3. `hr-contracts/fetch_salary`: a tool of `hr-contracts`, lent only to `planning/other`;
    4. `hr-other/read_contract_terms`: lent to `sales/workforce-cost`, an airlock of that id in another space;
    5. `hr-draft/read_contract_terms`: lent, but its lending version is a built draft;
    6. `hr-stopped/read_contract_terms`: lent, but its lending version is a stopped built version.

    Each answer is a 400 whose `errors` are exactly
    `["aisolate.yaml: AirlockVersion workforce-cost-v1: spec.tools <name> is not lent to this airlock"]`; the six
    response bodies, with `<name>` replaced by `X`, are equal byte for byte; no version `v1` exists afterwards. This is
    the test that fails when the guarantee breaks.
  - `givenALentTool_whenDeployed_thenSavedAsWritten`.
  - `givenNineLendingAirlocks_whenDeployed_thenTheWholeVersionIsRefused`: eight lent and a ninth; the ninth's tools are
    the limit's sentence, and nothing is saved.
  - `givenBorrowedNamesTheModelsCannotTake_whenDeployed_thenEachSentence`: a 65-character model name (64 passes), a
    dot in the tool, and an own tool `hr-contracts__read_contract_terms` beside `hr-contracts/read_contract_terms`.
  - `AirlockIntegrationTest`: `givenABorrowedToolThatIsNotLent_whenAVersionIsSavedInTheUi_thenOneSentenceForEveryFace`
    over faces 1, 3 and 4: `tools: <name> is not lent to this airlock`, equal bodies but for the name.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*DeployIntegrationTest' --tests '*AirlockIntegrationTest'`
  → FAIL.
- [ ] **Step 3: Implement** `LendingChecks.borrowing` and the two call sites.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): a deploy refuses a borrowed tool in section 4.3's words`.

### Task 5: The lending record *(guarantee: what is stored: append-only; every change recorded; `borrower_version` on every new model)*

**After:** Task 2, Task 3

**Implementer:** Opus 5.5.

**Files:**
- Create: `M/V11__lending_events.sql`, `B/domain/lending/{LendingEvents,LendingEvent,LendingRecord}.java`,
  `BT/domain/lending/{LendingEventsIntegrationTest,LendingRecordIntegrationTest}.java`
- Modify (each marks its transaction with `record.changed()`): `B/domain/airlock/AirlockService.java`
  (`createAirlock`, `updateAirlock`, `createVersion`, `updateVersion`), `B/domain/space/SpaceService.java` (`update`,
  `deleteAll`'s `deleteRows`), `B/domain/global/GlobalService.java` (`createLlm`, `updateLlm`, `deleteLlm`),
  `B/domain/builder/BuildService.java` (`build`, `save`), `B/domain/builder/PublicationService.java` (`ask`,
  `approve`, `refuse`, `stop`, `restart`, `withdraw`), `B/domain/builder/IdleDrafts.java` (`stopIdle`)

**Interfaces:**
- Consumes: `LendingState.lent()` (Task 2); `AirlockService.llmLevels`, `AirlockVersion.MainLlm.of`; `Access.actor()`.
- Produces:

```sql
CREATE TABLE lending_events (               -- append-only, as version_events
    id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at                timestamptz NOT NULL DEFAULT now(),
    actor             text NOT NULL,
    event             text NOT NULL CHECK (event IN ('lent','tools_changed','version_moved','withdrawn',
                                                     'borrower_version')),
    space             text NOT NULL,        -- the lending airlock's space
    airlock           text NOT NULL,        -- the lending airlock
    version           text NOT NULL,        -- the lending version when written; version_moved: the new one
    borrower_space    text,                 -- null on version_moved alone
    borrower          text,
    tools             jsonb,                -- lent, tools_changed (after), withdrawn (what was lent)
    tools_before      jsonb,                -- tools_changed
    version_before    text,                 -- version_moved
    borrowing_version text,                 -- borrower_version
    models            jsonb,                -- borrower_version: [{id, provider, model}]
    why               text CHECK (why IN ('removed','version','deleted')),  -- withdrawn alone
    CHECK ((event = 'version_moved') = (borrower IS NULL)),
    CHECK ((event = 'withdrawn') = (why IS NOT NULL)),
    CHECK ((event = 'borrower_version') = (borrowing_version IS NOT NULL))
);
CREATE INDEX lending_events_airlock ON lending_events (space, airlock, id);
-- the triggers and the grant of V6's version_events, renamed; and Decision 9's marker, mutable:
CREATE TABLE lending_seen (space text, airlock text, email text, seen bigint NOT NULL,
                           PRIMARY KEY (space, airlock, email));
```

```java
@Repository public class LendingEvents {
  public enum Event { LENT, TOOLS_CHANGED, VERSION_MOVED, WITHDRAWN, BORROWER_VERSION; @JsonValue String stored(); }
  static final int PAGE = 500;
  /** One row, in the caller's transaction, as VersionEvents.record writes one. */
  @Transactional(propagation = Propagation.MANDATORY) public void record(LendingEvent row);
  /** Newest first, PAGE at most, older than {@code before} when given. */
  public List<LendingEvent> list(String space, String airlock, Long before);
}

@JsonNaming(SnakeCaseStrategy.class)
public record LendingEvent(long id, Instant at, String actor, LendingEvents.Event event, String space,
    String airlock, String version, Borrower borrower, List<String> tools, List<String> toolsBefore,
    String versionBefore, String borrowingVersion, List<Model> models, String why, Boolean unseen) {
  public record Borrower(String space, String airlock) {}
  public record Model(String id, String provider, String model) {}
}

@Service public class LendingRecord {
  /** Once per transaction: a reconcile just before it commits, as the caller's actor. */
  @Transactional(propagation = Propagation.MANDATORY) public void changed();
  /** What the rows say now, compared with what the record last wrote; the difference appended. */
  @Transactional(propagation = Propagation.MANDATORY) public void reconcile(String actor);
  /** The resync's schedule, as actor aisolate, in a transaction of its own. */
  @Scheduled(initialDelayString = "${aisolate.cluster.resync:PT5M}",
      fixedDelayString = "${aisolate.cluster.resync:PT5M}") public void reconcileAll();
}
```

**The reconciliation, to the line** (Decision 7). `reconcile` first takes `pg_advisory_xact_lock` on one fixed key,
so two transactions never append the same change. Then:
- **Now:** for each airlock A with a block: `blockVersion`; `entries` = `LendingState.lent()` rows of A, by
  `(borrowerSpace, borrower)`; for each lending entry whose borrower airlock exists in that space, the borrowing
  versions = the rows of that airlock for which `Effective.of` is present, that are no gateway, and whose effective
  tools list `A/<t>` for some lent `t`, each with `[MainLlm]` resolved over its levels.
- **Recorded:** per `(A, borrowerSpace, borrower)`, the last of `lent`/`tools_changed`/`withdrawn` (lending with its
  tools, or not); per A, the last row's `version`; per `(A, borrowerSpace, borrower, borrowingVersion)`, the last
  `borrower_version`'s models whose id is above that entry's last `lent`.
- **Appended, in this order:** `version_moved` when A has rows and `blockVersion` differs from its recorded version;
  `withdrawn` for each recorded lending entry not lending now (`why`: `deleted` when A is gone, `removed` when the
  block no longer names it, else `version`), with the tools it lent; `lent` for each entry lending now and not
  recorded; `tools_changed` for each whose tools differ; `borrower_version` for each borrowing version whose models
  differ from the recorded ones or have none. Actor and time are the transaction's.

`changed()` binds one `TransactionSynchronization` per transaction (a resource key on
`TransactionSynchronizationManager`) whose `beforeCommit` calls `reconcile(access.actor())`, or `aisolate` outside a
request; a failure there rolls the transaction back.

- [ ] **Step 1: Write the failing tests.**
  - `LendingEventsIntegrationTest`: `givenALendingEvent_whenUpdatedDeletedOrTruncated_thenRefused`;
    `givenRows_whenListed_thenNewestFirstAndPagedBefore`; `givenNoTransaction_whenRecorded_thenRefused`.
  - `LendingRecordIntegrationTest`, through the services (as `BuildRecordIntegrationTest` does):
    - `givenANewEntry_whenTheAirlockIsSaved_thenLentWithItsToolsAndActor`;
    - `givenAnEntry_whenItsToolsChange_thenToolsChangedBeforeAndAfter`;
    - `givenALending_whenItsVersionMoves_thenVersionMovedAndTheNextRowsCarryTheNewVersion`;
    - `givenAnEntry_whenRemoved_thenWithdrawnRemoved`;
    - `givenAPublishedBuiltLendingVersion_whenStoppedAndRestarted_thenWithdrawnVersionThenLent`;
    - `givenLendings_whenEverySpaceIsDeleted_thenEachWithdrawnDeleted`;
    - `givenARefusedSave_whenItRollsBack_thenNoRow`;
    - `givenAProjectThatCreatesAVersionAndLendsIt_whenDeployed_thenOneLentAndNoWithdrawn`;
    - `givenTheSameSave_whenRepeated_thenNoNewRow`.
  - The strict point, one test each, every one of which fails when a path stops writing `borrower_version`:
    - `givenALentTool_whenABorrowingVersionIsDeployed_thenBorrowerVersionWithItsModel`;
    - `givenABorrowingVersion_whenItsLlmChanges_thenBorrowerVersionWithTheNewModel`;
    - `givenABorrowingVersion_whenItsAirlocksModelOfThatIdChanges_thenBorrowerVersion`;
    - `givenABorrowingVersion_whenItsSpacesModelOfThatIdChanges_thenBorrowerVersion`;
    - `givenABorrowingVersion_whenTheGlobalModelOfThatIdChanges_thenBorrowerVersion`;
    - `givenAVersionListingATool_whenTheToolIsLentLater_thenBorrowerVersion`;
    - `givenALendingWithdrawnAndLentAgain_whenReconciled_thenBorrowerVersionAgain`;
    - `givenAnOpenedBorrowingVersion_whenABuilderBuildsADraft_thenBorrowerVersionForTheDraft`;
    - `givenABorrowingVersion_whenSavedWithTheSameModel_thenNoRow`;
    - `givenAGatewayOrAVersionNotListingTheTool_whenSaved_thenNoRow`;
    - `givenAChangeNoServiceMarked_whenTheScheduleRuns_thenRecordedAsAisolate`.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*LendingEvents*' --tests '*LendingRecord*'` → FAIL.
- [ ] **Step 3: Implement** the migration (`V11__lending_events.sql`, its triggers and grant as V6's), `LendingEvents`,
  `LendingRecord`, and one `record.changed()` in each method listed above.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): the lending record`.

### Task 6: The two endpoints *(guarantee: authorization: who reads a lending; what leaves in clear)*

**After:** Task 2, Task 5

**Implementer:** Opus 5.5.

**Files:**
- Create: `B/application/LendingController.java`, `B/domain/lending/{LendingService,LendingDTO}.java`,
  `BT/application/LendingIntegrationTest.java`
- Modify: `B/infrastructure/security/Access.java`, `B/domain/audit/AuditRepository.java` (the counts),
  `B/domain/deploy/{JarInspector,ManifestReader}.java` (each tool's input schema), `B/domain/lending/LendingEvents.java`
  (the marker)
- Test: `BT/domain/deploy/{JarInspectorTest,ManifestReaderTest}.java`

**Interfaces:**
- Consumes: `LendingState` (Task 2), `LendingEvents` and `lending_seen` (Task 5).
- Produces:

```java
// Access
public static final String LENDING_READER = "@access.lendingReader(#spaceId)";
/** The admin, the auditor and a developer of the space; refused as developer refuses. */
public boolean lendingReader(String spaceId);

// LendingController
@GetMapping("/v1/spaces/{spaceId}/airlocks/{id}/lending")        LendingDTO lending(...)
@GetMapping("/v1/spaces/{spaceId}/airlocks/{id}/lending/events") List<LendingEvent> events(..., Long before)

@JsonNaming(SnakeCaseStrategy.class)
public record LendingDTO(LendingFormDTO lending, List<Borrowing> borrowers, List<DayCount> calls, List<Move> moves) {
  /** One per entry, in the block's order; lends: the entry lends now and its airlock is in that space. */
  public record Borrowing(String space, String airlock, List<String> tools, boolean lends,
      List<BorrowingVersion> versions) {}
  public record BorrowingVersion(String version, List<LendingEvent.Model> models) {}
  public record DayCount(String space, String airlock, LocalDate day, long calls, long people) {}
  /** One per other chat version of the airlock that is no draft. */
  public record Move(String version, List<Affected> lacks, List<Affected> changed) {}
  public record Affected(String tool, List<LendingEvent.Borrower> borrowers) {}
}

// JarInspector.Tool gains Map<String, Object> inputSchema (JSON input_schema); null when unknown.
// AuditRepository
public List<LendingDTO.DayCount> lentCallsByDay(String space, String airlock, Instant since);
```

**The rules, to the line.**
- Both endpoints are `@PreAuthorize(Access.LENDING_READER)`. The lending answer needs the airlock in the space
  (`AirlockNotFoundException` otherwise). The events answer does not, for the admin and the auditor, who read the
  record of an airlock that is gone; a developer reads it while the space exists.
- `lentCallsByDay`: `event = 'tool_call'`, `space` and `airlock` the lending airlock's, `received_at >= since` (now
  minus 30 days), `body::jsonb ? 'borrower'`, grouped by the borrower's space and airlock and
  `(ts AT TIME ZONE 'UTC')::date`, `count(*)` and `count(DISTINCT user_email)`, inside `becomeWriter()`'s transaction
  as `BuildRecordService.counts`. Numbers alone: no text, no person's e-mail.
- `moves`: for a candidate version V, a lent tool is `lacks` when V's effective tools do not list it, `changed` when
  both codes know its input schema and the two JSON trees differ.
- `events`: for a developer of the space (by `callerEmail()`), each row's `unseen` is `id > seen`, and the first page
  (no `before`) upserts `seen` to its newest id; for anyone else `unseen` is null and nothing is written.

- [ ] **Step 1: Write the failing tests** in `LendingIntegrationTest`:
  - `givenEachCaller_whenTheLendingIsRead_thenAdmittedOrRefused`, a CSV over the admin (200), the auditor (200), a
    developer of the space (200), a developer of another space (refused as `AirlockController` refuses), a builder of
    the space alone (refused), a signed-in person with no role (refused); the same rows for the events. This is the
    test that fails when the guarantee breaks.
  - `givenALendingWithTwoBorrowers_whenRead_thenEachWithItsToolsVersionsAndModels`, one borrower absent from its space
    (`lends: false`, no versions); `givenALendingVersionStopped_whenRead_thenEveryBorrowerLendsFalse`.
  - `givenLentCallsOnTwoDays_whenRead_thenCallsAndPeoplePerBorrowerPerDay`, with a refusal line and a door call
    (no `borrower`) that are not counted, and a line older than 30 days.
  - `givenAVersionLackingALentToolAndOneWithAnotherSchema_whenRead_thenMovesNameThemAndWhoBorrows`.
  - `givenNewRows_whenADeveloperReadsTheRecord_thenUnseenOnceThenSeen`; `givenTheAuditor_whenReadingTheRecord_thenUnseen
    NullAndNothingMarked`; `givenAGoneAirlock_whenTheAdminReadsItsRecord_thenItsRows`.
  - `JarInspectorTest`: `givenATool_whenRead_thenItsInputSchema`; `ManifestReaderTest`: the same for `input_schema`.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*LendingIntegrationTest' --tests '*JarInspectorTest'
  --tests '*ManifestReaderTest'` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): a lending airlock's borrowers, calls, moves and record`.

### Task 7: The borrowing team's view, and builders offered borrowed tools *(guarantee: authorization: whether a tool is lent tells nothing more)*

**After:** Task 2

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/airlock/{AirlockVersion,AirlockService}.java`, `B/domain/audit/AuditRepository.java`,
  `B/domain/builder/{BuildService,OpenedVersionDTO}.java`
- Test: `BT/application/{AirlockIntegrationTest,BuildIntegrationTest}.java`

**Interfaces:**
- Consumes: `LendingState.lentTo` (Task 2).
- Produces:

```java
// AirlockVersion gains, last:
List<Borrowed> borrowed              // each borrowed name of its tools, in order; [] for none
List<BorrowedErrors> borrowedErrors  // the single version's answer; null in lists
public record Borrowed(String name, String airlock, boolean lent) {}
public record BorrowedErrors(String airlock, Map<String, Long> errors) {}  // error word → count, last 24 h
// OpenedVersionDTO.Tool gains String lender: the lending airlock of a borrowed name, null for an own tool.
// AuditRepository
public List<AirlockVersion.BorrowedErrors> borrowedErrors(String space, String airlock, String version, Instant since);
```

**The rules, to the line.** `lent` is `lentTo(space, airlock).getOrDefault(<a>, List.of()).contains(<t>)`, one call
per answer. `borrowedErrors` counts, among the version's `exchange` lines received since now minus 24 hours, each
`tools` entry with a `lender` and a non-null `error` (by `lender.airlock`) and each `unavailable` entry (by the part of
`name` before `/`), grouped by airlock and error word. `toolsListed` keeps the opened version's order and offers a
borrowed name as `Tool(name, "", null, <a>)`.

- [ ] **Step 1: Write the failing tests.**
  - `AirlockIntegrationTest`: `givenABorrowedToolThatIsNotLent_whenTheVersionIsRead_thenLentFalseWhateverTheReason`
    over Task 4's faces 1 to 6 (made in the database directly, as a version saved before the lending changed): each
    `borrowed` entry is `{name, airlock, lent: false}` and nothing else, and the six answers' `borrowed` are equal but
    for the name. This is the test that fails when the guarantee breaks.
  - `givenALentTool_whenTheVersionIsRead_thenLentTrue`; `givenBorrowedCallsThatFailedAndUnavailableTools_whenTheVersion
    IsRead_thenErrorsOfTheLastDayByLendingAirlock`, with a line older than a day not counted;
    `givenTheVersionList_whenRead_thenBorrowedWithoutErrors`.
  - `BuildIntegrationTest`: `givenAnOpenedVersionThatBorrows_whenListedForBuilders_thenItsBorrowedToolsWithTheirLender`;
    `givenABuildChoosingABorrowedTool_whenBuilt_thenTheDraftListsIt`.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*AirlockIntegrationTest' --tests '*BuildIntegrationTest'`
  → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): a version says which borrowed tools are lent, and builders are offered them`.

### Task 8: The trace page reads a joined trace *(guarantee: authorization: each team sees the spans of its own spaces)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/trace/{TraceService,TraceTree}.java`
- Create: `apps/backend/src/test/resources/traces/jaeger-trace-joined.json`
- Test: `BT/domain/trace/{TraceServiceTest,TraceTreeTest}.java`, `BT/application/TraceIntegrationTest.java`

**Interfaces:**
- Produces: `TraceService.get(String traceId, List<String> spaces)` unchanged in signature; `TraceTree.kind` answers
  `lending` for a span named `lending …` and `borrowed` for `borrowed tools`.

**The rule, to the line** (Decision 14). Read at most 8 lines of the trace among `spaces` (null: every space). The
event is the `exchange` line among them, else the gateway rule as today, else the newest. With spans: a span's space is
its `aisolate.space` tag, else its parent's space, resolved downwards from the roots; drop every span whose space is
set and not in `spaces` (null keeps all); build the tree from what is left, a kept span whose parent was dropped
becoming a root. `spans_status` is `held` when any span is left, `gone` when none is.

- [ ] **Step 1: Write the failing tests.** The fixture: the borrowing exchange's root `exchange planning/workforce-cost`
  (`aisolate.space=planning`), its `borrowed tools` span and its tool span tagged `aisolate.lender=hr-contracts`; under
  it the lending pod's `lending hr-acme/hr-contracts` root (`aisolate.space=hr-acme`, `aisolate.borrower`) with
  untagged children `http POST /mcp`, `governed query …`, `sql …`; the lines: the exchange in `planning`, the
  `tool_call` in `hr-acme`.
  - `TraceIntegrationTest`, one parameterized test `givenAJoinedTrace_whenReadByEachCaller_thenTheSpansOfTheSpacesItReads
    Alone` over a developer of `planning` (the exchange line; no span of the lending pod, its `governed query` and
    `sql` included), a developer of `hr-acme` (the `tool_call` line; the lending root and its children alone, as a
    root), a developer of both and the admin (the exchange line and every span). This is the test that fails when the
    guarantee breaks.
  - `givenSpansOfAThirdSpaceUnderATraceId_whenRead_thenNeverShown` (a forged join: spans tagged `other`).
  - `TraceTreeTest`: two rows in its CSV, `lending hr-acme/hr-contracts,lending` and `borrowed tools,borrowed`.
  - Update `givenATraceTheStoreCannotShow_whenRead_thenTheAuditLineAndWhy`'s row that expected `gone` for another
    space's spans: those spans are now left out, and the row expects `gone` only when nothing is left.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*Trace*'` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(backend): the trace page shows each team the spans of its own spaces`.

### Task 9: The lending block in the airlock's form *(guarantee: a lending is never dropped unsaid)*

**After:** Task 3, Task 6

**Implementer:** Opus 5.5.

**Files:**
- Create: `F/components/LendingFields.tsx`, `F/components/__tests__/LendingFields.test.ts`
- Modify: `F/lib/types.ts` (`Airlock.lending`, `AirlockForm.lending`, `Lending`, `LendingOverview`, `LendingEvent`,
  `Code` tools' `input_schema`), `F/lib/api.ts` (`api.lending.get`, `api.lending.events`), `F/lib/scope.ts`
  (`emptyAirlockForm`), `F/components/IdentityForm.tsx`,
  `F/app/(app)/spaces/[space]/airlocks/[id]/(airlock)/layout.tsx`
- Test: `F/lib/__tests__/{scope,api}.test.ts`, `F/components/__tests__/IdentityForm.test.ts`

**Interfaces:**
- Consumes: the airlock's `lending` (Task 3), `GET …/lending` and its `moves` (Task 6).
- Produces: `type Lending = { version: string; to: { space: string; airlock: string; tools: string[] }[] }`;
  `IdentityForm`'s optional `lending?: { versions: { version: string; tools: string[] }[]; moves: Move[] }` prop,
  which shows the fields and sends `lending`; `api.lending.get(t, spaceId, airlockId): Promise<LendingOverview>`,
  `api.lending.events(t, spaceId, airlockId, before?: number): Promise<LendingEvent[]>`.

- [ ] **Step 1: Write the failing tests.**
  - `scope.test.ts`: `givenAnAirlockThatLends_whenItsModelsDataSourcesOrNameAreSaved_thenTheLendingGoesBackUnchanged`,
    over each save `airlockFormOf` serves; this is the test that fails when the guarantee breaks.
  - `api.test.ts`: `givenALending_whenTheAirlockIsSaved_thenItIsInTheBody`; the two new calls' URLs.
  - `LendingFields.test.ts`: `givenTheAirlocksVersions_whenRendered_thenTheChatVersionsThatAreNoDraftToChooseFrom`;
    `givenAnEntry_whenItsToolsAreChosen_thenOnlyTheChosenVersionsTools`;
    `givenAnotherVersionChosen_whenRendered_thenWhatItLacksOrChangesAndWhoBorrows` (from `moves`);
    `givenNoEntry_whenSubmitted_thenLendingNull`.
  - `IdentityForm.test.ts`: `givenTheLendingOption_whenSubmitted_thenTheSaveSendsLendingOnlyThen`;
    `givenAServerErrorStartingWithLending_whenShown_thenUnderTheLendingFields`.
- [ ] **Step 2: Run** `npm test -w apps/frontend` → FAIL.
- [ ] **Step 3: Implement.** `emptyAirlockForm` gains `lending: null`, so `airlockFormOf` carries it. `LendingFields`:
  a version select (the airlock's chat versions that are no draft), entries of space, airlock and tools (ticks among the
  chosen version's own tools), add and remove; help text says a lending lends rows to another team's airlock, its
  handlers and its model, and links `docs/lending.md`. The airlock's edit passes the option.
- [ ] **Step 4: Run** `npm run lint && npm run format && npm test && npm run build` → PASS.
- [ ] **Step 5: Commit** `feat(frontend): the lending block in the airlock's form`.

### Task 10: The Lending section on the airlock's page *(mechanical: Sonnet 5.5)*

**After:** Task 6, Task 9

**Files:**
- Create: `F/components/LendingSection.tsx`, `F/components/__tests__/LendingSection.test.ts`
- Modify: `F/app/(app)/spaces/[space]/airlocks/[id]/(airlock)/page.tsx`

**Interfaces:**
- Consumes: `api.lending.get`, `api.lending.events` and their types (Task 9).

- [ ] **Step 1: Write the failing tests** (`renderToStaticMarkup`, as `ConversationCounts.test.ts`):
  - `givenALending_whenRendered_thenEachBorrowerItsToolsItsVersionsAndTheirModels`, a borrower that lends nothing now
    marked so;
  - `givenCalls_whenRendered_thenCallsAndPeoplePerBorrowerPerDayAsNumbers`;
  - `givenMoves_whenRendered_thenForEachVersionWhatItLacksOrChangesAndWhoBorrows`;
  - `givenTheRecord_whenRendered_thenEachEventInWordsAndUnseenRowsMarked` (the five events and the three `why`s, a
    `borrower_version` reading "<space>/<airlock>/<version> answers with <model> (<provider>)");
  - `givenAnAirlockThatNeverLent_whenRendered_thenNoSection`.
- [ ] **Step 2: Run** `npm test -w apps/frontend` → FAIL.
- [ ] **Step 3: Implement.** A `Section` titled "Lending" in the Overview after "Built versions", with its own
  `useLoad` and banner as the others; the record loads more by `before` (the oldest row's id).
- [ ] **Step 4: Run** `npm run lint && npm run format && npm test && npm run build` → PASS.
- [ ] **Step 5: Commit** `feat(frontend): the Lending section on the airlock's page`.

### Task 11: Borrowed tools on the version's page and the Build page, and the audit and trace pages *(mechanical: Sonnet 5.5)*

**After:** Task 7, Task 8

**Files:**
- Modify: `F/app/(app)/spaces/[space]/airlocks/[id]/versions/[version]/tools/page.tsx`, `F/components/BuildEditor.tsx`,
  `F/components/AuditEvent.tsx`, `F/lib/audit.ts`, `F/lib/trace.ts`, `F/lib/types.ts`
- Test: `F/components/__tests__/{BuildEditor,Audit,Trace}.test.ts`, `F/lib/__tests__/{audit,trace,version}.test.ts`

**Interfaces:**
- Consumes: `AirlockVersion.borrowed`, `borrowed_errors` and `OpenedVersionDTO.Tool.lender` (Task 7); the trace kinds
  (Task 8).

- [ ] **Step 1: Write the failing tests.**
  - The version's Tools page: `givenAVersionThatBorrows_whenRendered_thenABorrowedToolsSectionWithItsAirlockLentNowAnd
    ItsErrors` (columns Tool, From, Lent now, Tool errors in the last day); a version that borrows nothing has no such
    section.
  - `BuildEditor.test.ts`: `givenABorrowedToolOffered_whenRendered_thenItSaysWhichAirlockLendsIt`.
  - `audit.test.ts`: `givenEachToolErrorWord_whenNamed_thenItsWords` over `failed`, `not_lent`, `lender_unreachable`,
    `limit`, `login_refused`, `unreachable` (a `TOOL_ERRORS` map; the chat's `apps/chat/src/lib/provenance.ts` words).
  - `Audit.test.ts`: `givenALentCallOrItsRefusal_whenShown_thenItsBorrower` (a refusal naming a `borrower` reads
    "refused at the lending entry", not at the door); `givenAnExchangeWithABorrowedCall_whenShown_thenLentByAndItsError`;
    `givenAnExchangeWithUnavailableTools_whenShown_thenEachWithItsWords`.
  - `trace.test.ts`: `givenALendingRootAndABorrowedToolsSpan_whenLabelled_thenTheirWords`.
- [ ] **Step 2: Run** `npm test -w apps/frontend` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `npm run lint && npm run format && npm test && npm run build` → PASS.
- [ ] **Step 5: Commit** `feat(frontend): borrowed tools on the version's and the Build page; borrowers and lenders on the audit page`.

### Task 12: The `company-planning` template, in Java, and its data set

**Implementer:** Opus 5.5.

**Files:**
- Create: `T/{aisolate.yaml,README.md,.env.example,_gitignore,build.gradle.kts,settings.gradle.kts}`,
  `T/rules/finance.budgets.json`, `T/src/main/java/com/acme/planning/{tools/BudgetTools,post_llm/CostVerifier}.java`,
  `T/src/test/java/com/acme/planning/{tools/BudgetToolsTest,post_llm/CostVerifierTest,support/…}.java`
- Modify: `apps/cli/src/main/java/com/reportix/aisolate/cli/CreateCommand.java` (`Template.company_planning(
  "workforce-cost", null)`, the `--airlock` help), `apps/cli/build.gradle.kts` (`javaTemplates`),
  `docker/postgres/acme/{01_schema,02_seed,03_role}.sql`
- Test: `apps/cli/src/test/java/com/reportix/aisolate/cli/{CreateCommandTest,TemplateBuildTest}.java`

**Interfaces:**
- Consumes: `Evidence.borrowed` and `Evidence.lendingAirlock()` (plan O, `libs/sdk`).
- Produces: the project file below, which Task 13 copies and Task 16 deploys:

```yaml
apiVersion: aisolate.dev/v1
kind: Airlock
metadata:
  name: ${AIRLOCK}
spec:
  displayName: Workforce cost
  access:
    roles: [ceo, employee]
---
apiVersion: aisolate.dev/v1
kind: AirlockVersion
metadata:
  name: ${AIRLOCK}-v1
spec:
  airlock: ${AIRLOCK}
  version: v1
  llm: gpt
  prompt: <what it answers: a department's personnel cost against its budget, from the contracts' terms the HR
    airlock lends and the budget this airlock reads>
  # hr-contracts is the company-hr template's airlock: name yours, and have its team lend you the tool
  tools: [read_budget, hr-contracts/read_contract_terms]
  postLLM:
    answerVerifier:
      handlers: [CostVerifier]
```

- The data set: schema `finance`, table `finance.budgets(id, department, year, category, amount_eur, visibility)`
  with a few 2026 rows for the seed's departments (`personnel`, `travel`, `equipment`; `visibility` `all-staff` or
  `leadership`); role `aisolate_finance` with `USAGE` on `finance`, `SELECT` on `finance.budgets` alone and
  `statement_timeout '5s'`, as `aisolate_hr`. Rules: `ceo` reads every row, `employee` the `all-staff` rows, anyone
  else nothing.
- `BudgetTools`: plugin `budget-tools`, data source `finance`, one tool `read_budget` on `finance.budgets`.
- `CostVerifier`: tells a borrowed evidence by its `lendingAirlock`; passes when every sourced salary or bonus figure
  comes from a borrowed `…/read_contract_terms` evidence and every budget figure from an own `read_budget` evidence,
  and fails naming the figure otherwise.
- The README, as company-hr's: the tree, the code, the data source `finance` and its role, the rules, **borrowing**
  (the HR team's lending block to write in its own project or in the AIsolate UI, naming this airlock and its space; a
  person needs a role here and one at the HR airlock), the verifier, asking it, the commands.

- [ ] **Step 1: Write the failing tests.** `CostVerifierTest`:
  `givenABorrowedSalaryAndAnOwnBudget_whenVerified_thenPass` (evidence built with
  `Evidence.borrowed("ev-1", "hr-contracts/read_contract_terms", …)` and `new Evidence("ev-2", "read_budget", …)`);
  `givenASalaryFromNoBorrowedEvidence_whenVerified_thenFailNamingIt`; `givenABudgetFromABorrowedEvidence_whenVerified
  _thenFail`; `givenNoGrounding_whenVerified_thenNothingToCheck`. `BudgetToolsTest`:
  `givenNoArguments_whenReadBudget_thenEveryRowTheUserMaySee`. `TemplateBuildTest.templates()` gains its
  `TemplateSpec` (tools `[read_budget, hr-contracts/read_contract_terms]`, plugin tools `[read_budget]`). The
  `CreateCommandTest` sources gain `company-planning` (airlock `workforce-cost`, package `com.acme.planning`).
- [ ] **Step 2: Run** `./gradlew :apps:cli:test` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./gradlew :apps:cli:test spotlessCheck` → PASS; on the compose stack,
  `docker compose -f docker/compose.yaml down -v && docker compose -f docker/compose.yaml up -d` and
  `psql … -c 'SET ROLE aisolate_finance; SELECT count(*) FROM finance.budgets'` → the seed's count, and
  `SELECT count(*) FROM hr.employees` as that role → permission denied.
- [ ] **Step 5: Commit** `feat(cli): the company-planning template borrows the HR airlock's contracts and reads a budget`.

### Task 13: The `company-planning` template, in Python *(mechanical: Sonnet 5.5)*

**After:** Task 12

**Files:**
- Create: `TP/{aisolate.yaml,README.md,.env.example,_gitignore,pyproject.toml}`, `TP/rules/finance.budgets.json`,
  `TP/src/acme_planning/{__init__,tools/__init__,tools/budget_tools,post_llm/__init__,post_llm/cost}.py`,
  `TP/tests/{support/__init__,tools/test_budget_tools,post_llm/test_cost}.py`
- Modify: `apps/cli/src/main/templates-python/test_same_as_java.py` (`TEMPLATES`, `PYTHON_NAMES` if needed)

**Interfaces:**
- Consumes: Task 12's project file, rules and behaviour; `Evidence.borrowed` (`libs/sdk-python`).

- [ ] **Step 1: Write the failing tests:** Task 12's, in snake case, with `Evidence.borrowed(…)`.
- [ ] **Step 2: Run** `./gradlew pythonTest` → FAIL.
- [ ] **Step 3: Implement**, the Python twin of Task 12: `aisolate.yaml` identical after `test_same_as_java.py`'s
  replacements, `rules/` and `.env.example` byte-identical.
- [ ] **Step 4: Run** `./gradlew pythonTest` → PASS.
- [ ] **Step 5: Commit** `feat(cli): the company-planning template in Python`.

### Task 14: The documentation and the release notes *(mechanical: Sonnet 5.5)*

**After:** Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12, Task 13

**Files:**
- Create: `docs/lending.md`, `docs/releases/<the version>.md`
- Modify: `docs/security.md`, `docs/documents.md`, `docs/api.md`, `docs/audit.md`, `docs/develop.md`, `docs/build.md`,
  `docs/concepts.md`, `docs/configuration.md`, `docs/compliance.md`, `docs/observability.md`, `docs/architecture.md`,
  `README.md`, `CONTRIBUTING.md` (the `finance` schema)

- [ ] **Step 1: `docs/lending.md`,** for both teams: what lending is (rows cross, not answers; no lending onward; both
  sides admit the person); **lending a tool** (the block, who writes it: a developer of the space or the admin, in the
  airlock's form or a deploy; Decision 3's sentences; that the borrowing team's handlers and model see the rows, and
  can log them; **a new lending is served empty for up to about 90 s**: the lending pod relays at once while its MCP
  server has not read its copy of `lent.json`, so the borrower gets `row_count` 0 and no error until then);
  **borrowing a tool** (`<airlock>/<tool>`, the model's `<airlock>__<tool>`, the deploy's sentences of Task 4, the one
  sentence and why, `platform.lending.maxAirlocks`, a draft for its testers, builders offered borrowed tools);
  **what each side sees** (the Lending section, the version's borrowed tools, the counts, the record and its five
  events, `borrower_version` and its models, Decision 8's limit); **change and failure** (moving the version and what
  the section shows first, Decision 4; **a withdrawal reads `lender_unreachable` ("could not be reached") for up to
  about 90 s before `not_lent` ("is not available")**: the path closes at once, the borrowing pod's `borrowed.json`
  follows); the audit trail (two records joined by the trace id, the version the borrowing pod states, openings per
  team, the trace page); the settings; an install without a backend.
- [ ] **Step 2: The pages of section 13,** each to the line:
  - `security.md`: a paragraph "Through a lending, rows reach another team's airlock" beside "Through the door, rows
    leave AIsolate" (:418), and rows 2 and 3 of the seven-layers table and :415–416 qualified accordingly; the openings
    section says each team opens its own line alone; who writes the block; the record of lending beside the record of
    building; the trace page's rule; the residual risks gain Decision 8's limit and that the backend's "lent now" leads
    the pods by up to about 90 s.
  - `documents.md`: :178 and :314–320 rewritten (the deploy and the form write the block, Decision 2); Decision 3's
    sentences beside the block; the deploy's sentences beside the borrowed name, the controller's kept for an install
    without a backend.
  - `api.md`: `lending` on the airlock's `GET` and `PUT` rows (:62–63); the two endpoints with their answers and who
    reads them; the version's `borrowed` and `borrowed_errors`; `build/opened`'s `lender`; the code's `input_schema`;
    the deploy's refusals (:1490–1492, :1510 rewritten); the trace page (:1391–1392 rewritten).
  - `audit.md`: "Reading it" names the borrower, the lender, `unavailable` and the words; openings per team; the
    record of lending.
  - `develop.md`: :7–8; borrowing in a project file; the deploy's sentences; a borrowed tool's result in a project's
    tests (`Evidence.borrowed`); five templates (:39 and its table); the Lending section on the airlock's page (:312);
    builders and borrowed tools (:334).
  - `build.md`: :25 and :42 (borrowed tools offered, with their airlock); a draft calls them for its testers alone;
    :58–60 qualified.
  - `concepts.md`: :5–6, "Who decides what", the vocabulary (lending, borrowed tool), the developer's role, the
    components (the lending port, the controller's lending Secrets and rules, the backend's record), a link to
    `lending.md`.
  - `configuration.md`: the backend's `AISOLATE_LENDING_MAX_AIRLOCKS`.
  - `compliance.md`: C2, C7, LLM01, LLM02, LLM06 and Art. 9 rows say what a lending lets through and what it leaves
    open; the record of lending among the records.
  - `observability.md`: :112–114 rewritten (Task 8's rule); the Tracing tab's lending and borrowed steps.
  - `architecture.md`: :21 five templates; :103 `lending_events` and `lending_seen`.
  - `README.md`: `- [Lending](docs/lending.md): lending an airlock's tools to another team's airlock, and borrowing
    them.` after Integrate.
- [ ] **Step 3: The release notes** `docs/releases/<the version>.md` in `0.1.48.md`'s shape: one paragraph; Highlights
  (lending tools between airlocks: lending, borrowing, the refusals, the record and the Lending section, the borrowing
  team's view, builders, the trace page, the `company-planning` template); Downloads; Images; Upgrading (the chart
  release that carries Task 15 and the `spec.lending` CRD, the backend's migration V11, a reset install); Documentation.
- [ ] **Step 4: Check** every link: `grep -n 'lending.md' docs/*.md README.md`; every anchor the pages name exists; no
  "application", "app" or "turn"; no "not yet" about lending left (`grep -n -i 'yet\|later release' docs/*.md`).
- [ ] **Step 5: Commit** `docs: lending tools between airlocks, the backend's and the AIsolate UI's part`.

### Task 15: The chart passes the limit to the backend, in its own merge request *(mechanical: Sonnet 5.5)*

**After:** Task 2

**Files** (in `/home/federico/reportix/aisolate/charts/aisolate`, branch `feat/backend-lending-limit` off its
`origin/main`):
- Modify: `chart/templates/platform/backend/deployment.yaml`, `chart/values.yaml` (the parameter's description names
  the backend too), `tests/chart/verify-render-invariants.sh`, the generated parameter table

- [ ] **Step 1: Write the failing invariant:** the rendered backend Deployment has `AISOLATE_LENDING_MAX_AIRLOCKS`
  equal to `platform.lending.maxAirlocks`, for the default and for `--set platform.lending.maxAirlocks=3`.
- [ ] **Step 2: Run** the chart's tests as its README says → FAIL.
- [ ] **Step 3: Implement** the variable beside the backend's other `AISOLATE_*` settings, quoted, from the value the
  controller's settings already validate.
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit and open the merge request** `feat: the backend reads platform.lending.maxAirlocks`, after
  looking at the chart's open merge requests and pipelines; merged only when Federico Cavalieri asks.

### Task 16: The end-to-end run on a cluster

**After:** Task 3, Task 4, Task 5, Task 6, Task 7, Task 12, Task 13

**Implementer:** Opus 5.5.

**Files:**
- Create: `scripts/e2e-lending.py`
- Modify: `scripts/lending_e2e.py` (only what the new run shares), `CONTRIBUTING.md` (a paragraph beside
  `e2e-borrowing.py`'s)

**Interfaces:**
- Consumes: the backend's `PUT`, deploy, lending endpoints and version answer (Tasks 3 to 7); the template (Tasks 12,
  13); `scripts/lending_e2e.py`'s `Kube` and `Lendings` waiting.

**The install.** Plan O's kind cluster `aisolate-borrowing-e2e`
(`/tmp/claude-1000/s/965278921058/scratchpad/kind-borrowing/`, `recipe.txt`, `KUBECONFIG=./kubeconfig`): check the
folder is there first; else build one as the project memory's note on kind clusters, `CONTRIBUTING.md` and the
scripts' headers describe, after removing any leftover cluster of that name. Rebuild the images from this branch
(`build-images.sh`, `load-images.sh`), apply this branch's `crds/`, restart the backend so V11 runs, `ollama.sh start`.
Add to the folder's scripts (not committed): the `finance` data set in its database, a space `people-space` with a
Python company-hr airlock `hr-staff`, a space `planning-space` (roles `employee`, `ceo`; data source `finance`) with the
template's Python airlock `workforce-cost` listing `hr-contracts/read_contract_terms` and
`hr-staff/read_contract_terms`, and an airlock model `gpt-other` that names another model (it is never asked).

**The run, one PASS or FAIL line a step,** as the auditor and a developer of each space where it says, waiting each
lending write out as `lending_e2e.py` does (the Secrets agree, then 90 s):

1. **The refusals.** Deploying the borrower with `ghost/read_contract_terms`, `hr-contracts/fetch_salary` (not lent)
   and `hr-staff/read_contract_terms` before any lending: three 400s whose `errors` are the one sentence with each name,
   equal bytes but for the name.
2. **Lending, both ways.** `hr-contracts` lends through the airlock's `PUT`, `hr-staff` through a deploy of its project
   with a `lending` block; each lending endpoint answers the entry, and each record a `lent` naming
   `planning-space/workforce-cost` with the developer as actor.
3. **The borrower deploys:** saved; one `borrower_version` at each lending airlock with `gpt`'s model.
4. **It answers from both.** The person asks a question that needs the budget and the contracts: the answer cites the
   borrowed rows and the budget's; the borrowing line names each lender with `rows_hash` H; each lender's `tool_call`
   line of the trace names the borrower with H.
5. **What each side sees.** Each lending endpoint counts one call or more and one person today, and lists the version
   with its model; the borrower's version answer says both tools `lent: true`.
6. **A new model.** The borrower deployed again with `llm: gpt-other`: one `borrower_version` at each lender with the
   other model; deployed back, one more.
7. **A moved lending version.** `hr-contracts-v2` deployed with the same tools, and one `v3` without
   `read_contract_terms`: the lending endpoint's `moves` name `v3` lacking it, with the borrower; moving to `v3` is
   refused with `lending.to[0].tools read_contract_terms is not a tool of version v3`; moving to `v2` records
   `version_moved` v1 → v2; asked again, the lender's `tool_call` line names version `v2`.
8. **A withdrawal.** `hr-staff`'s entry removed: `withdrawn`, `why` `removed`; once the windows are waited out, the
   borrower's answer holds `not_lent` for `hr-staff/read_contract_terms` and its line `unavailable`; its version answer
   says `lent: false` and counts the `not_lent` among the last day's errors.
9. **The record.** Each lending airlock's events are exactly its expected sequence since the run's start, newest first.

With `--setup` it deploys what steps 1 to 3 need through the backend's API; with `--withdraw` it ends by removing the
lendings it made. Its header names its options, the people it signs in as, what it leaves behind, and that no token or
secret is printed. Lint with `uvx ruff@0.17.6 check scripts/`.

- [ ] **Step 1:** write the script; `uvx ruff@0.17.6 check scripts/` → clean.
- [ ] **Step 2:** prepare the install as above; record the commit its images carry.
- [ ] **Step 3: Run** `uv run scripts/e2e-lending.py …` → every line PASS, exit 0; keep the log. A product failure
  comes back to the session that runs the plan; the run's implementer fixes the script alone.
- [ ] **Step 4:** the `CONTRIBUTING.md` paragraph.
- [ ] **Step 5: Commit** `test: lending through the backend end to end on an install`.

### Task 17: The version, the suites, the review of the whole branch and the merge request

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12, Task 13,
Task 14, Task 15, Task 16

**Implementer:** the planning session itself, on Opus 5.5.

**Files:**
- Modify: `gradle.properties` (`version=`), `docs/releases/<the version>.md`'s name if the number moved

- [ ] **Step 1: Version and checks.** `version=` the number after `origin/main`'s then. `./gradlew spotlessCheck test`,
  `./gradlew pythonTest`, `npm run lint && npm run format && npm test && npm run build` → all PASS.
- [ ] **Step 2: The review of the whole branch,** before any merge request: every task marked with a guarantee again,
  against the sections it implements (Tasks 1, 3: 4.1; Task 4: 4.3 and the one sentence; Tasks 2, 7: 6's who is lent
  what and 7.2; Task 5: 7.3 and the strict point on `borrower_version`; Task 6: 7.1 and 7.4; Task 8: 6's openings
  unchanged, read as each team's spans; Task 9: a lending never dropped unsaid); then section 11 one promise at a time,
  each named as held by a test of this plan or of plans M, N and O.
- [ ] **Step 3: The merge request,** after looking at the open merge requests and running pipelines: title
  `feat: the lending record, its pages and its refusals`, its body the decisions, the questions answered at approval,
  the review's findings, Task 16's lines, the chart's merge request, and what the demo install needs (the `finance`
  data set and the template's airlocks); then `cm progress plan link --mr <url>`. Merged only when Federico Cavalieri
  asks.

## Self-review

- **Coverage of the design.** §4.1 what saving refuses: Tasks 1, 3 (Decisions 3, 4). §4.3: Task 4 (deploy and form),
  plan M's controller for an install without a backend. §4.4: Task 7 (builders), plan O (a draft's testers). §6: Task
  8 (the joined trace), Task 14 (openings per team). §7.1: Tasks 6, 10. §7.2: Tasks 7, 11. §7.3: Tasks 5, 6, 10. §7.4:
  Tasks 3, 6; the metrics are plans N and O's. §8: Decision 4, Task 16 step 7, Task 14. §9, §10: Task 14. §11: the
  backend's three (Tasks 4, 5, 6), end to end (Task 16); the rest is plans M, N and O's. §12: Tasks 2, 15. §13: Tasks
  12 to 14. §14: nothing here changes the three calls.
- **The handoff's two strict points.** The one sentence: Global Constraint, Decision 6, Task 4's six faces, Task 7's
  `lent: false`, Task 16 step 1. `borrower_version`: Global Constraint, Decision 7, Task 5's eleven tests, Task 16
  steps 3 and 6.
- **Types.** `LendingRules`, `LendingProperties`, `LendingState.Lent`, `LendingFormDTO`, `LendingChecks`,
  `LendingEvents.Event`, `LendingEvent`, `LendingRecord`, `LendingDTO` and its records, `AirlockVersion.Borrowed` and
  `BorrowedErrors`, `OpenedVersionDTO.Tool.lender`, `JarInspector.Tool.inputSchema` are produced once, by the task
  that names them, and named as written there.
- **Review Focus.** 1: Tasks 3, 9. 2: Tasks 3, 5. 3: Tasks 4, 7. 4: Tasks 5, 6. 5: Task 5.
- **Open at approval:** Decisions 4, 7, 9 and 15, plan O's merge, the chart's clone, the execution method.
