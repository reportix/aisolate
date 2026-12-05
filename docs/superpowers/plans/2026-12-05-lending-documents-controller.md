# Lending Tools, Plan M: The Documents and the Controller Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An Airlock's `spec.lending` and a version's borrowed tool name `<airlock>/<tool>` load in every loader, and
the controller prepares each lending: one secret, the two NetworkPolicy rules, and what the lending and the borrowing
pods read, made and removed with the lending and without restarting a pod.

**Architecture:** The block and the borrowed name are fields of the two documents, validated alike by the Java and the
Python loader. A pod never reads the block from its documents: the controller serves an Airlock to its pods without it,
so a lending moves no revision, and writes what the pods need into one Secret per chat version that every such pod
mounts from its first start. The lending airlock's reconciler is the only writer of a lending's secret; each version's
reconciler works out the lendings again from the resources, takes the secret's value alone from the cluster, and renders
its own Secret and the rule in its own airlock pod's NetworkPolicy.

**Tech Stack:** Java 25, Jackson 3, the Java Operator SDK 5.7.0 with the fabric8 client 8.0.0 and its CRD generator;
Python 3.13 with PyYAML; Spring Boot for the backend's deploy; Helm for the chart, in its own repository.

**Spec:** `docs/superpowers/specs/2026-12-05-lending-tools-design.md`: sections 3, 4.1, 4.2, 4.3 (the controller's
checks on an install without a backend), 5.1, 5.2 (the port alone), 8, 9 and 12. This is plan M of its section 15;
plans N, O and P build on it. The door it resembles is `docs/superpowers/specs/2026-12-02-outside-agents-design.md`,
section 5, built by `docs/superpowers/plans/2026-12-04-tool-door.md`.

## Global Constraints

- **No customer names** anywhere in this repository or the chart's: code, comments, documents, test data, this plan,
  commit messages, branch names, merge request text. The progress hub's epic name is never copied into a file.
- **The repository's conventions** (`CONTRIBUTING.md`): Conventional Commits, every commit signed off (`git commit -s`),
  never "application", "app" or "turn"; a change to behaviour updates its page in `docs/` in the same merge
  request; the merge request bumps `version=` in `gradle.properties`. Java tests `given<State>_when<Action>_then<Outcome>` with `// Arrange`, `// Act`, `// Assert`;
  Python `test_given_<state>_when_<action>_then_<outcome>` with `# Arrange`, `# Act`, `# Assert`. The same logic over
  several inputs is one parameterized test. Comments say why.
- **Two runtimes.** The Java and the Python loader accept and refuse the same documents in the same words: every rule
  of the block and of the borrowed name is a conformance case under `conformance/cases/documents/` that both runners
  pass, and `conformance/README.md` describes each new file. The Java loader is the reference.
- **Names from the design, kept:** `spec.lending` with `version` and `to`, each entry `space`, `airlock`, `tools`; the
  borrowed name `<airlock>/<tool>` and the model's `<airlock>__<tool>`; `platform.lending.maxAirlocks`, default **8**;
  the lending port **8082** and its path `/lending/mcp`; a secret of **32 random bytes** per lending, whose **SHA-256**
  the lending pod reads; 64 characters and `A-Z a-z 0-9 _ -` for a name the models take.
- **Names this plan adds** (Decision 12): `AISOLATE_LENDING_DIR`, `/var/run/aisolate/lending`, `lent.json`,
  `borrowed.json`, the Secrets `lending.<lender>.<borrower>` and `<space>-<airlock>-<version>-lending`, the label
  `aisolate.dev/borrower`, the role label value `lending`.
- **No lending onward.** A lending that names a tool with `/` is refused by both loaders, and a borrowed name never
  becomes a tool of the pod that lists it: not at its door, not at its MCP server.
- **No restart.** Making, changing or withdrawing a lending changes no Deployment, no ConfigMap and no version's
  revision of either airlock (the `status.revision` of the lending Airlock's `Space` and of the Airlocks in it, their
  release's, does move with the block). The lending volume is never mounted with `subPath`, which the kubelet does
  not refresh.
- **The MCP server stays unreachable from outside its pod pair:** its NetworkPolicy does not change, and it mounts
  `lent.json` alone.
- **Three tool calls per exchange stay three.** Nothing here touches the bound.
- **Upgrades are not a concern.** AIsolate has one install, which can be reset. Every chat version's pod template
  changes once with this plan (the mount, the variable, the port); nothing carries an old install across.
- **Not in this plan:** the lending entry and its checks (plan N), anything the borrowing pod does with a borrowed
  tool (plan O), the lending record, the endpoints, the deploy's and the form's taking of `lending`, the AIsolate UI,
  `docs/lending.md` (plan P). After this plan nothing can be called: nothing listens on 8082.
- **Working.** The branch `feat/lending-documents-controller` in this checkout, never a git worktree. The suites run
  locally before a push. Merge requests merge one at a time with one live pipeline in the repository: look at the
  open merge requests and the running pipelines before pushing, and merge only when Federico Cavalieri asks.
- **No new dependency.** Versions stay pinned.
- **Models.** Implementers run on Opus 5.5, on Sonnet 5.5 for a task marked *mechanical*; every reviewer on Opus 5.5;
  nothing on Haiku. A refused or rate-limited model is retried, never substituted. The final review of the whole
  branch is the planning session's own, on Fable 5.2 (Task 13).

## Decisions this plan takes

The design calls its names, limits and parameters open to review. **Every one is kept.** Where the design leaves a
point to this plan, or the code gives a reason, the plan decides as follows. Four readings are **to confirm at
approval**.

1. **How the pods read a lending (the design leaves it to this plan).** Every chat version gets one Secret,
   `<space>-<airlock>-<version>-lending`, rendered with the version and owned by it, holding two files that always
   exist: `lent.json` (what this version lends) and `borrowed.json` (what its airlock borrows). Its airlock pod mounts
   both at `/var/run/aisolate/lending`, its MCP server mounts `lent.json` alone, and both are told the directory in
   `AISOLATE_LENDING_DIR`. The volume, the variable and the port are in the pod template from the version's first
   render, lending or not, so a lending changes the Secret's contents and nothing of the template; the kubelet
   refreshes a mounted Secret within about a minute. A gateway gets none of it.
2. **A pod's documents carry no `spec.lending`.** A version's revision hashes its Airlock's document, and a new
   revision restarts its pods (`Renderer`: the pod template's `aisolate.dev/revision`). So
   `Renderer.selectServedDocuments` serves the Airlock without the block. The Python loader hashes the mounted files'
   bytes, so leaving the block in the file and out of the hash is not possible. The loaders still accept and validate
   the block: the controller, the backend, `aisolate validate` and a pod started by hand on a directory of documents
   all read it.
3. **One writer for a lending's secret.** The Secret `lending.<lender>.<borrower>`, owned by the lending Airlock, is
   made, kept and removed by that Airlock's reconciler alone, which the operator SDK never runs twice at once for one
   Airlock. Airlock ids hold no dot, so the name cannot be read two ways. Its value is the text the borrowing pod
   will send: 43 characters, the base64url form without padding of 32 bytes from `SecureRandom`. The lending pod
   reads `secretSha256`, the lowercase hex SHA-256 of those 43 ASCII characters, so a pod compares a header's bytes
   with no decoding step.
4. **The network path and the hash derive from the resources, never from a Secret's contents.** Each version's
   reconciler resolves the lendings again from the Airlocks and versions it lists, and takes from a lending Secret
   its value alone, only when that Secret is owned by the lending Airlock. A Secret somebody wrote by hand lends
   nothing. The lending Secret also holds the resolved lending as JSON, which no reconciler reads back: it is there
   so that a change of what is lent is an event for both airlocks' versions, and for an operator to read.
5. **The rules live in the two pods' own NetworkPolicies,** as the design says: an ingress rule in the lending
   version's airlock policy and an egress rule in each chat version's airlock policy of the borrowing airlock. A
   gateway of the borrowing airlock gets no egress rule, so the path is closed to it though the ingress rule's
   selector names its airlock.
6. **Every chat version of the borrowing airlock holds every lending's secret** (design, 5.1), also one that lists
   none of its tools. Each entry's `tools` in `borrowed.json` are the tools this version lists that are lent and
   that the controller admitted: this is how "leaves the tool out" (4.3) reaches the pod.
7. **A lending's secret lives as long as its entry is live.** It is made anew when the entry is made anew: removed
   and added again, the lending version stopped and started, the Secret deleted by hand. Moving `lending.version`
   between two versions that both lend keeps it: the address and the rules move, and the old lending version's pod
   stops holding the hash. **To confirm at approval** (the design's "redoes both" could also mean a new secret).
8. **More lending airlocks than the limit.** The controller counts the airlocks in the order the version's
   `spec.tools` first names them; the tools of the airlocks past `platform.lending.maxAirlocks` are left out and
   told, the others stay. The deploy (plan P) refuses the whole version instead. **To confirm at approval** (the
   alternative leaves every borrowed tool out).
9. **A version without code may list borrowed tools.** "Lists tools or handlers but has no jar" speaks of the code's
   names, and a borrowed tool is not the code's. Such a version runs no MCP server. **To confirm at approval.**
10. **What is wrong with a block, and what is only stale.** A block the loader refuses (a tool with `/`, a lending to
    itself, an airlock twice, no version) is a document error: the Airlock is held back with its versions, as for
    any field. A block that loads and names what does not hold now (a version that cannot lend, a tool that version
    lacks, a borrowing airlock that is not in the named space) lends nothing or less, and the lending Airlock stays
    `Ready` with a line in `status.problems`. A borrowing version stays as it is, `Ready` or `Pending`, with its
    refused tools in `status.problems`: one team's decision never stops another team's version.
11. **The deploy refuses `spec.lending` in a project's file until plan P stores it.** Today the loader refuses the
    field as unknown; once the loader knows it, the deploy would read it and drop it, and a developer would believe
    a lending made or withdrawn. **To confirm at approval.**
12. **New names.** See Global Constraints. The role value `lending` on a Secret lets both reconcilers list and watch
    lending Secrets by equality selectors alone, and keeps the namespace's other Secrets out of the controller's
    cache.
13. **One admission rule in the resource definition.** `spec.lending.version` is required when `to` has an entry,
    told by `size()` alone. Rules that walk the entries and their tools are left to the loader: the API server
    refuses a definition whose rule may cost too much, and an unbounded list of unbounded strings is such a rule.
14. **The checks of 4.3 are one function in `libs/config`,** `Borrowing.check`, which the controller uses now and
    the deploy (plan P) will use. A tool gets one problem, the first of: the limit, not lent, the model's name.
15. **The documentation.** This plan updates `docs/documents.md` (the block, the borrowed name, their validation),
    `docs/configuration.md` (the setting, the port, the mount, the variable, the policies) and `docs/security.md`
    (the network policies), each saying that nothing answers on the port yet. `docs/lending.md` and the other pages
    of the design's section 13 are plan P's. No release notes file: `docs/releases/` holds one per release.
16. **The chart.** Its merge request adds the value and hands it to the controller. The resource definition reaches
    the chart from the release's tag through `scripts/sync-app.sh`, as every change to it does. Nothing else of the
    chart changes: the airlock pods' Services and NetworkPolicies are the controller's, and its Role already lets
    the controller read, write and watch Secrets. A probe of the lending port in `helm test` waits for plan P's
    end-to-end run: with nothing listening, a closed port and a refused one look the same.

## Questions at approval

1. Decisions 7, 8, 9 and 11.
2. **The chart's clone** (Task 12): `/home/federico/reportix/aisolate/charts/aisolate` was clean, on `main`, two
   commits behind, with no open merge request when this plan was written. Task 12 starts only on a clean, idle clone;
   otherwise it stops and asks.
3. **The execution method.**

## Review Focus

1. **A version that borrows and has no tool of its own.** Expected: it loads, runs no MCP server, its pod is told no
   `AISOLATE_TOOL_SERVER_URL`, and its exchanges ask no tool server. Test: Task 2 (`borrowed-alone` cases; the
   mapping tests), Task 8 (`givenAVersionThatOnlyBorrows_…`).
2. **An airlock id freed and taken by another team.** The borrowing airlock moves to another space, or is deleted and
   made again there, while its lending Secret exists. Expected: at the lending Airlock's next pass the Secret is
   gone, and the airlock now under that id reads nothing. Test: Task 9
   (`givenTheBorrowingAirlockMovesToAnotherSpace_…`).
3. **A lending Secret that is not the controller's own.** A Secret labelled as a lending that no Airlock's block
   names; one whose value was cut short by hand. Expected: no pod is given it, no rule is rendered for it, and the
   lending Airlock replaces a value that is not 43 base64url characters. Test: Task 7, Task 9.
4. **Two pairs of ids that join to the same text.** `a-b` lends to `c`, `a` lends to `b-c`. Expected: two Secrets,
   `lending.a-b.c` and `lending.a.b-c`, each with its own value. Test: Task 7.
5. **A lending airlock that is itself held back.** Its block loads, its space or its lending version does not.
   Expected: it lends nothing, its lending Secrets go, and each borrower's version says `is not lent to this
   airlock`. Test: Task 6, Task 7.

## File structure

`L/` is `libs/config/src/main/java/com/reportix/aisolate/config/`, `LT/` its tests'
`libs/config/src/test/java/com/reportix/aisolate/config/`; `R/` is `libs/runtime-python/src/aisolate_runtime/`, `RT/`
`libs/runtime-python/tests/`; `C/` is `apps/controller/src/main/java/com/reportix/aisolate/controller/`, `CT/` its
tests' `apps/controller/src/test/java/com/reportix/aisolate/controller/`; `A/` is
`apps/airlock/src/main/java/com/reportix/aisolate/airlock/`; `T/` is
`apps/tool-server/src/main/java/com/reportix/aisolate/toolserver/`; `P/` is `apps/airlock-python/src/aisolate_airlock/`;
`S/` is `apps/tool-server-python/src/aisolate_tool_server/`; `B/` is
`apps/backend/src/main/java/com/reportix/aisolate/backend/`.

| Area | Files |
|---|---|
| The block | `L/AirlockDocument.java`, `L/ConfigurationLoader.java`, `R/config.py`, `conformance/cases/documents/lending.json`, `LT/conformance/LendingConformanceTest.java`, `RT/conformance/test_lending.py` |
| The borrowed name | `L/BorrowedTool.java` (new), `L/AirlockVersionDocument.java`, `L/ConfigurationLoader.java`, `R/config.py`, `conformance/cases/documents/borrowed-tools.json`, `LT/conformance/BorrowedToolsConformanceTest.java`, `RT/conformance/test_borrowed_tools.py` |
| The pods' own tools | `A/domain/airlock/AirlockDefinition.java`, `T/domain/PolicySource.java`, `P/__main__.py`, `S/governed.py` |
| The backend | `B/domain/airlock/{AirlockService,VersionFormDTO}.java`, `B/domain/deploy/DocumentForms.java` |
| The checks of 4.3 | `L/Borrowing.java` (new), `LT/BorrowingTest.java` |
| The controller's setting and resource | `C/render/ControllerProperties.java`, `C/api/v1/Airlock.java`, `crds/airlocks.yaml` (generated) |
| Which lendings are live | `C/release/Lendings.java` (new) |
| The lending's secret | `C/render/LendingSecrets.java` (new), `C/reconciler/Releases.java`, `C/reconciler/airlock/AirlockReconciler.java` |
| The render | `C/render/LendingView.java` (new), `C/render/Renderer.java`, `apps/controller/src/test/resources/expected/release.yaml` |
| The version's pass and the events | `C/reconciler/Releases.java`, `C/reconciler/airlockversion/AirlockVersionReconciler.java`, `C/api/v1/ResourceStatus.java`, `C/reconciler/ReleaseEvents.java` |
| Pages | `docs/documents.md`, `docs/configuration.md`, `docs/security.md`, `conformance/README.md` |
| Chart | `aisolate/charts/aisolate`: `chart/values.yaml`, `chart/templates/platform/controller/_settings.tpl`, `tests/chart/verify-render-invariants.sh`, the generated table, schema and expected results |

## Before Task 1

- [ ] `git fetch`; the branch is `feat/lending-documents-controller` off `origin/main`; when `origin/main` moved,
  rebase onto it.
- [ ] `cm progress show`, then `cm progress task start <n>` before each task and `cm progress task done <n>` once it
  is reviewed and committed.
- [ ] The three open merge requests of the repository are Renovate's. When one of them merges first and touches a
  lock file this branch also touched, rebase and keep both.

---

### Task 1: `spec.lending` in the Airlock document and both loaders *(guarantee: authorization: who is lent what; no lending onward)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `L/AirlockDocument.java`, `L/ConfigurationLoader.java`, `R/config.py`, `conformance/README.md` (a row in
  the layout table and a section `## documents/lending.json`, as `documents/tool-callers.json` has)
- Create: `conformance/cases/documents/lending.json`, `LT/conformance/LendingConformanceTest.java`,
  `RT/conformance/test_lending.py`
- Test: also `LT/ConfigurationLoaderTest.java`

**Interfaces:**
- Produces (Java), in `AirlockDocument`:
  - `record Lending(String version, List<Borrower> to)`, `to` never null;
  - `record Borrower(String space, String airlock, List<String> tools)`, `tools` never null;
  - `Spec` gains an eighth component, `Lending lending`, null when absent and then left out of the document, as
    `conversations` is; the six- and seven-argument constructors stay;
  - `Spec withoutLending()` and `AirlockDocument withoutLending()`: the same document with `lending` null;
  - `boolean lends()`: the block is there and its `to` holds an entry.
- Produces (Python), in `config.py`: `Lending(version: str | None, to: tuple[Borrower, ...])`,
  `Borrower(space: str, airlock: str, tools: tuple[str, ...])`, frozen; `Version.lending: Lending | None`, its
  airlock's block as written, None when absent or null.

**The loader's sentences**, each after `<file>: Airlock <name>: `, the same in both languages:

| When | Sentence |
|---|---|
| `to` has an entry and `version` is blank | `spec.lending.version is required` |
| `version` is not a version label | `spec.lending.version <v>: 1 to 31 lowercase letters, digits or dashes, not starting or ending with a dash` |
| an entry's `space` is blank | `spec.lending.to[<i>].space is required` |
| an entry's `space` is no slug | `spec.lending.to[<i>].space <s>: use 2 to 41 lowercase letters, digits or hyphens, starting with a letter and not ending with a hyphen` |
| an entry's `airlock` is blank | `spec.lending.to[<i>].airlock is required` |
| an entry's `airlock` is no slug | `spec.lending.to[<i>].airlock <a>: ` and the slug sentence above |
| an entry's `airlock` is this Airlock's name | `spec.lending.to[<i>].airlock <a> is this airlock: an airlock cannot lend to itself` |
| an airlock is in two entries, whatever their spaces | `spec.lending.to lists <a> twice`, once per airlock, in list order |
| an entry's `tools` is empty or absent | `spec.lending.to[<i>].tools needs at least one tool` |
| a blank tool, one with a space, one twice | `spec.lending.to[<i>].tools ` and the line of `Names.problems("name", tools)` |
| a tool that holds `/` | `spec.lending.to[<i>].tools <t> is a borrowed tool: no tool is lent onward` |
| the tool `*` | `spec.lending.to[<i>].tools * is no wildcard: list each tool` |

Absent, null (`lending:` with nothing under it), `{}`, a `version` alone, or an empty `to`: the airlock lends
nothing, and nothing is refused. Blank is Java's `String.isBlank` in both languages (Python: `_JAVA_WHITESPACE`), and
a pattern takes the whole value (`fullmatch`), so an id with a no-break space is refused by the slug sentence in both.

- [ ] **Step 1: Write `conformance/cases/documents/lending.json`.** Its `base` is `tool-callers.json`'s four files,
  the Airlock's text now ending after its `access` block; `airlock` names that file; a case's `lending` is the text
  of the block as it stands in the document, indentation included; the runner appends it and loads the directory.
  `expect` is one of three: `to` (the entries the loader reads for `Airlock hr`, each `{space, airlock, tools}`, `[]`
  when it lends nothing), with `version` beside it when the case pins it; `problems`, the loader's exact lines,
  compared as a set; `refused: true`, the loader refuses in its own parser's words. The description says that a
  scalar that is no string (a number, a boolean) is not a case here: Java's reader reads it as its text and the
  Python loader refuses it. Cases, by id:

  | Id | Expect |
  |---|---|
  | `absent`, `nothing-under-it`, `empty-object`, `version-alone`, `to-empty` | `to: []` |
  | `one-airlock` (`version: v2`, `planning` / `workforce-cost` / `[read_headcount]`) | that entry, `version: v2` |
  | `two-airlocks-kept-in-order`, `tools-never-sorted` | as written |
  | `entries-without-version` | `spec.lending.version is required` |
  | `version-not-a-label` (`V2`) | the version sentence |
  | `space-missing`, `space-not-a-slug` (`Planning`), `airlock-missing`, `airlock-not-a-slug`, `airlock-with-a-no-break-space` | each its sentence |
  | `lends-to-itself` (`airlock: hr`) | `spec.lending.to[0].airlock hr is this airlock: an airlock cannot lend to itself` |
  | `airlock-twice`, `airlock-twice-in-two-spaces` | `spec.lending.to lists workforce-cost twice` |
  | `no-tools`, `tools-absent` | `spec.lending.to[0].tools needs at least one tool` |
  | `tool-blank`, `tool-with-a-space`, `tool-twice` | the lines of `Names.problems` |
  | `borrowed-tool` (`budget/read_budget`), `slash-first` (`/x`), `slash-last` (`x/`) | `… is a borrowed tool: no tool is lent onward` |
  | `star-is-no-wildcard` | `spec.lending.to[0].tools * is no wildcard: list each tool` |
  | `several-problems` (no version, itself, a borrowed tool) | the three lines |
  | `second-entry-named-by-its-index` | a line with `to[1]` |
  | `lending-a-list`, `to-an-object`, `entry-a-string`, `tools-a-string`, `tool-null`, `unknown-field-in-an-entry` (`models: [granite]`), `unknown-field-in-the-block`, `lending-misspelt` (`Lending:`), `lending-outside-the-spec`, `lending-twice` | `refused: true` |

- [ ] **Step 2: Write both runners,** modelled on `ToolCallersConformanceTest` and `test_tool_callers.py`:
  `givenAnAirlocksLending_whenLoaded_thenItsEntriesOrTheLoadersRefusal` (Java reads
  `configuration.airlocks().get("hr").spec().lending()`, a null block as no entry) and
  `test_given_an_airlocks_lending_when_loaded_then_its_entries_or_the_loaders_refusal_as_java` (Python reads
  `config.load(tmp_path, None).version("hr", "v1").lending`).
- [ ] **Step 3: Add to `ConfigurationLoaderTest`:**
  `givenAnAirlockWithoutLending_whenWritten_thenItsCanonicalFormIsAsBeforeTheField` (`ConfigurationLoader.canonical`
  of the fixture Airlock holds no `lending` key, and equals that of the same Airlock built with the seven-argument
  constructor);
  `givenAnAirlockWithLending_whenWithoutLending_thenTheDocumentAndTheRevisionOfTheSetAreThoseWithoutTheBlock`.
- [ ] **Step 4: Run** `./gradlew :libs:config:test --tests '*LendingConformanceTest' --tests '*ConfigurationLoaderTest'`
  and `uv run --directory libs/runtime-python pytest tests/conformance/test_lending.py` → FAIL (the field is unknown).
- [ ] **Step 5: Implement.** Java: the records, and `validateLending(AirlockDocument, String where)` called in
  `validateReferences` after `validateConversations`, in the table's order (the version, then each entry's space,
  airlock and tools, then the repeats). Python: the schema entry
  `"lending": {"version": str, "to": [{"space": str, "airlock": str, "tools": [str]}]}`, the same checks in
  `_resolve`'s Airlock loop with `_name_problems("name", …)` for the tools, and `Version.lending`.
- [ ] **Step 6: Run** the two commands of Step 4, then `./gradlew :libs:config:test` and
  `uv run --directory libs/runtime-python pytest` → PASS.
- [ ] **Step 7: Commit** `feat: an Airlock's lending block, in the documents and both loaders`.

### Task 2: The borrowed name in a version's tools, in both loaders and every reader of the list *(guarantee: authorization: gate 3; no lending onward)*

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Create: `L/BorrowedTool.java`, `conformance/cases/documents/borrowed-tools.json`,
  `LT/conformance/BorrowedToolsConformanceTest.java`, `RT/conformance/test_borrowed_tools.py`
- Modify: `L/AirlockVersionDocument.java`, `L/ConfigurationLoader.java` (`validateVersion`, `validateCode`),
  `R/config.py`, `A/domain/airlock/AirlockDefinition.java` (`from`), `T/domain/PolicySource.java`, `P/__main__.py`
  (`version_of`), `S/governed.py` (`PolicySource.of`), `conformance/cases/documents/gateway.json` (one case),
  `conformance/README.md`
- Test: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/airlock/AirlockDefinitionTest.java`,
  `apps/tool-server/src/test/java/com/reportix/aisolate/toolserver/domain/PolicySourceTest.java`,
  `apps/airlock-python/tests/test_main.py`, `apps/airlock-python/tests/test_door.py`,
  `apps/tool-server-python/tests/test_startup.py`, `LT/ConfigurationLoaderTest.java` (discovery),
  `apps/airlock/src/test/java/com/reportix/aisolate/airlock/infrastructure/door/DoorConfigTest.java`

**Interfaces:**
- Produces (Java):
  - `record BorrowedTool(String airlock, String tool)` with `static boolean isBorrowed(String name)` (the name holds
    `/`); `static BorrowedTool parse(String name)`, null unless the name is one `/` with a slug (`Names.SLUG`) before
    it and a non-blank tool without `/` after it; `String name()` (`<airlock>/<tool>`); `String modelName()`
    (`<airlock>__<tool>`); `static List<String> problems(List<String> tools)`: for each name that holds `/` and that
    `parse` refuses, once, `<name> is no borrowed tool: write it as <airlock>/<tool>`;
  - `AirlockVersionDocument.ownTools()`: `spec.tools` without the names that hold `/`, in order;
    `borrowedTools()`: the names `parse` takes, as `BorrowedTool`, in order. `tools()` stays the list as written.
- Produces (Python): `config.BorrowedTool(airlock, tool)`, frozen, with `name` and `model_name`;
  `Version.own_tools: tuple[str, ...]`, `Version.borrowed_tools: tuple[BorrowedTool, ...]`.
- **Every pod's `tools` are its own from here on:** `AirlockDefinition.tools`, the Java and the Python `Policy.tools`
  and the Python `Airlock.tools` are built from `ownTools()` / `own_tools`. Plan O adds the borrowed ones beside them.
  Discovery (`DiscoveredAirlock`) keeps `tools()`: a borrowed tool is listed there as named (design, 7.4).

**What the loaders do**, the same in both: `spec.tools` keeps its checks of today (no blank name, none with a space,
none twice); then each name with `/` that is no `<airlock>/<tool>` is refused, after
`<file>: AirlockVersion <name>: `, as `spec.tools <name> is no borrowed tool: write it as <airlock>/<tool>`. The
code's rules read the own tools alone: "lists tools or handlers but has no jar" for a version without code that
lists an own tool or a handler (Decision 9), and "not a tool of this version's code" for an own tool the jar lacks.
A gateway that lists any tool is refused by its sentence of today.

- [ ] **Step 1: Write `conformance/cases/documents/borrowed-tools.json`.** `base` as `draft.json`'s, the version's
  text ending inside its `spec` with no `tools` and no `jar`; `version` names that file; a case's `block` is the text
  appended (its `tools`, and its `jar` when it has code). `expect`: `own` and `borrowed` (pairs `[airlock, tool]`),
  in order; or `problems` as a set; or `refused: true`. Cases:

  | Id | Block | Expect |
  |---|---|---|
  | `own-alone` | `tools: [estimate_cost]`, a jar that has it | `own: [estimate_cost]`, `borrowed: []` |
  | `borrowed-beside-its-own` | `[estimate_cost, hr-contracts/read_headcount, budget/read_budget]` | own one, borrowed two, in order |
  | `borrowed-alone-with-code` | `[hr-contracts/read_headcount]`, a jar with `tools: [estimate_cost]` | `own: []`, one borrowed |
  | `borrowed-alone-without-code` | `[hr-contracts/read_headcount]`, no jar | `own: []`, one borrowed |
  | `own-tool-without-code` | `[estimate_cost]`, no jar | `…: lists tools or handlers but has no jar` |
  | `own-tool-the-code-lacks` | `[estimate_cost, read_all]` | `refused: true` (each language's own sentence) |
  | `same-tool-name-from-two-airlocks` | `[hr-contracts/read, budget/read]` | two borrowed |
  | `own-and-borrowed-of-one-name` | `[read, hr-contracts/read]` | own `read`, borrowed one |
  | `nothing-before-the-slash`, `nothing-after-it`, `two-slashes`, `airlock-not-a-slug` (`Hr/read`), `a-slash-alone` | | `spec.tools <name> is no borrowed tool: write it as <airlock>/<tool>` |
  | `borrowed-twice` | | `spec.tools lists hr-contracts/read_headcount twice` |
  | `borrowed-with-a-space` | `["hr-contracts/read headcount"]` | `spec.tools "hr-contracts/read headcount" has a space in it`, and no other line |

  Add to `gateway.json` one case, in that file's form: a gateway that lists `hr-contracts/read_headcount` is refused
  as `spec.gateway with spec.tools: a version is a chat version or a gateway`.
- [ ] **Step 2: Write both runners**
  (`givenAVersionsTools_whenLoaded_thenItsOwnAndItsBorrowedOnesOrTheLoadersRefusal`; the Python twin `…_as_java`).
- [ ] **Step 3: Write the mapping tests,** each from documents that list
  `tools: [read_records, hr-contracts/read_headcount]`:
  - `AirlockDefinitionTest.givenAVersionThatBorrows_whenMapped_thenItsToolsAreItsOwnAlone`: `tools()` is
    `[read_records]`;
  - `PolicySourceTest.givenAVersionThatBorrows_whenItsPolicyIsRead_thenABorrowedNameIsNoToolOfIt`: `policy.tools()`
    is `[read_records]`, so gate 3 at the data boundary turns a call that names the borrowed tool away;
  - `test_main.py`: `test_given_a_version_that_borrows_when_mapped_then_its_tools_are_its_own_alone`;
  - `test_door.py`: `test_given_a_version_that_borrows_when_its_door_is_called_then_the_borrowed_tool_is_absent_and_no_call_naming_it_is_served`
    (the airlock built by `version_of` from the documents; a call that names the model's form,
    `hr-contracts__read_headcount`, meets the `unlisted-tool` refusal of `door.json`, and one that names the written
    form its `invalid-params` refusal, since a `/` is outside MCP's tool names: that case of `door.json` gains the
    body, so both doors are pinned);
  - `test_startup.py`: `test_given_a_version_that_borrows_when_the_server_starts_then_it_publishes_its_own_tools_alone`;
  - `DoorConfigTest.givenAVersionThatBorrows_whenItsDoorListsItsTools_thenTheBorrowedOneIsAbsentAndNotServed`: the
    definition built by `AirlockDefinition.from`; the door adds `read_records` alone and `serves` the borrowed name
    is false;
  - `ConfigurationLoaderTest.givenAVersionThatBorrows_whenDiscovered_thenItsToolsAreListedAsNamed`
    (`DiscoveredAirlock.of`).
- [ ] **Step 4: Run** the new tests → FAIL: the loaders refuse the name as no tool of the code.
- [ ] **Step 5: Implement** the record, the two accessors, the loaders' changes and the four mappings.
- [ ] **Step 6: Run** `./gradlew :libs:config:test :apps:airlock:test :apps:tool-server:test` and
  `./gradlew pythonTest` → PASS.
- [ ] **Step 7: Commit** `feat: a borrowed tool's name in a version's tools, which no pod takes for its own`.

### Task 3: The backend's deploy takes a borrowed name and refuses a lending it cannot store *(guarantee: authorization: a lending is never dropped unsaid)*

**After:** Task 1, Task 2

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/airlock/AirlockService.java` (`validateVersion`), `B/domain/airlock/VersionFormDTO.java`
  (`validate`), `B/domain/deploy/DocumentForms.java` (the method that makes the `AirlockFormDTO` from the project's
  Airlock, where `written` is the document's `spec`)
- Test: `apps/backend/src/test/java/com/reportix/aisolate/backend/domain/airlock/VersionFormDTOTest.java` (which
  already calls `AirlockService.validateVersion`), `…/domain/deploy/DocumentFormsTest.java`

**Interfaces:**
- Consumes: `BorrowedTool.isBorrowed`, `BorrowedTool.problems`, `AirlockDocument.Spec.lending` (Tasks 1 and 2).
- Produces: a deploy and a version's save take `tools` that hold borrowed names and keep them as written, in the
  stored version and in the document the cluster gets. The deploy's lending-specific refusals are plan P's; until
  then a borrowed tool that is not lent is told by the controller (Task 9).

- [ ] **Step 1: Write the tests.**
  - `givenToolsWithABorrowedName_whenAVersionIsValidated_thenOnlyItsOwnToolsAreCheckedAgainstTheCode`: a jar with
    `estimate_cost`; `[estimate_cost, hr-contracts/read_headcount]` gives no error; `[read_all,
    hr-contracts/read_headcount]` gives `tools: read_all is not a tool of this version's code` alone.
  - `VersionFormDTOTest`: `givenAMalformedBorrowedName_whenValidated_thenToldInTheLoadersWords`, over `hr-contracts/`,
    `/read`, `a/b/c`: `tools: <name> is no borrowed tool: write it as <airlock>/<tool>`.
  - `DocumentFormsTest`: `givenAProjectVersionThatBorrows_whenToForm_thenItsToolsAreKeptAsWritten`;
    `givenAProjectAirlockWithALendingBlock_whenToAirlockForm_thenRefusedAndNothingDropped`: the refusal's one line
    ends `Airlock <id>: spec.lending: a deploy does not write an airlock's lending`, prefixed as that method prefixes
    its other refusals; and a block the loader refuses is refused in the loader's words, as a wildcard tool caller is
    today.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*VersionFormDTOTest' --tests '*DocumentFormsTest'` →
  FAIL.
- [ ] **Step 3: Implement.** `validateVersion` hands `checkCode("tools", …)` the names for which
  `BorrowedTool.isBorrowed` is false; `VersionFormDTO.validate` adds `BorrowedTool.problems(tools)` after
  `checkNames("tools", …)`, each as `tools: <problem>`; `DocumentForms` refuses `written.has("lending")` after the
  loader has parsed the document, so the loader's own refusal comes first. Leave `BuildService.toolsListed` alone: a
  builder is not offered a borrowed tool until plan P (design, 4.4), and `BuildRules.fitProblems` already compares
  names.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat: the deploy takes a borrowed tool's name and refuses a lending it cannot store`.

### Task 4: The checks of section 4.3, as one function *(guarantee: authorization: what a version may borrow)*

**After:** Task 2

**Implementer:** Opus 5.5.

**Files:**
- Create: `L/Borrowing.java`, `LT/BorrowingTest.java`

**Interfaces:**
- Consumes: `BorrowedTool` (Task 2).
- Produces:

```java
public final class Borrowing {
  /** The longest name the models take. */
  public static final int MAX_MODEL_NAME = 64;

  /**
   * @param admitted the tools the version may borrow, by lending airlock, airlocks and tools in the
   *     version's order
   * @param problems one sentence per borrowed tool left out, in the version's order
   */
  public record Checked(Map<String, List<String>> admitted, List<String> problems) {}

  /**
   * @param tools the version's spec.tools, as written
   * @param lent the tools each airlock lends to this version's airlock, by lending airlock; an
   *     airlock that lends it nothing is absent
   * @param maxAirlocks platform.lending.maxAirlocks
   */
  public static Checked check(
      List<String> tools, Map<String, ? extends Collection<String>> lent, int maxAirlocks);
}
```

**The rule, to the line.** Only the names `BorrowedTool.parse` takes are judged; a malformed one is the loader's.
The lending airlocks are numbered in the order `tools` first names them, lent or not. For each borrowed tool, in
order, the first of these that holds is its one problem, and it is left out; a tool with none is admitted:

| # | Holds when | Sentence |
|---|---|---|
| 1 | its airlock's number is past `maxAirlocks` | `spec.tools <a>/<t>: this version borrows from more than <max> airlocks (platform.lending.maxAirlocks)` |
| 2 | `lent` has no such airlock, or its tools lack `<t>` | `spec.tools <a>/<t> is not lent to this airlock` |
| 3 | `<a>__<t>` is longer than 64 characters | `spec.tools <a>/<t>: the model would see it as <a>__<t>, longer than 64 characters` |
| 4 | `<a>__<t>` holds a character outside `A-Z a-z 0-9 _ -` | `spec.tools <a>/<t>: the model would see it as <a>__<t>, which holds a character outside A-Z a-z 0-9 _ -` |
| 5 | `<a>__<t>` is the name of an own tool, or the model's name of another borrowed tool | `spec.tools <a>/<t>: the model would see it as <a>__<t>, the name of another tool of this version` |

Sentence 2 is the same whether the other airlock does not exist, has no such tool or lends it to someone else: it is
the design's, and tells a developer nothing about another team's airlock. An own tool is never refused here.

- [ ] **Step 1: Write `BorrowingTest`,** one parameterized test
  `givenAVersionsToolsAndWhatIsLent_whenChecked_thenTheAdmittedOnesAndOneSentenceForEachOther`, its cases:
  - lent and listed: admitted, no problem; two airlocks: `admitted`'s keys in the version's order;
  - **the three faces of "not lent"**: the airlock absent from `lent`; the airlock there without the tool; the tool
    lent under another airlock's key. All three give sentence 2 **byte for byte the same**;
  - a 64-character model name is admitted, a 65-character one is sentence 3 (airlock `hr-contracts`, the tool padded
    to length);
  - `hr-contracts/read.headcount` is sentence 4 (a dot is in MCP's grammar and outside the models');
  - an own tool `hr-contracts__read_headcount` beside `hr-contracts/read_headcount`: the borrowed one is sentence 5,
    the own one stays;
  - nine airlocks with `maxAirlocks` 8: the ninth's tools are sentence 1 whether lent or not, the first eight are
    judged as usual; a second tool of the third airlock, listed after the ninth, is admitted;
  - `maxAirlocks` 1 and two airlocks; no borrowed tool at all: empty and empty;
  - a malformed name (`hr-contracts/`) is neither admitted nor a problem.
- [ ] **Step 2: Run** `./gradlew :libs:config:test --tests '*BorrowingTest'` → FAIL (no such class).
- [ ] **Step 3: Implement `Borrowing.check`.** `admitted` is a `LinkedHashMap`; both parts are unmodifiable.
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat: what a version may borrow, as one check`.

### Task 5: The controller's setting and the resource definition

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Modify: `C/render/ControllerProperties.java`, `C/api/v1/Airlock.java`, `crds/airlocks.yaml` (by
  `./gradlew :apps:controller:syncCrds`, never by hand), `CT/support/TestSettings.java` (every
  `new ControllerProperties(` gains the argument)
- Test: `CT/render/ControllerPropertiesTest.java`, `CT/crd/CrdGenerationTest.java`

**Interfaces:**
- Produces: `ControllerProperties.Lending(@DefaultValue("8") int maxAirlocks)`, the record's last component
  `@DefaultValue Lending lending`, bound from `aisolate.controller.lending.maxAirlocks`; below 1 the controller does
  not start: `platform.lending.maxAirlocks is at least 1, not <n>`. The Airlock resource's schema holds
  `spec.lending.version` and `spec.lending.to[].{space, airlock, tools}`, and one new rule:

```java
@ValidationRule(
    value =
        "!has(self.spec.lending) || !has(self.spec.lending.to) || size(self.spec.lending.to) == 0"
            + " || (has(self.spec.lending.version) && size(self.spec.lending.version) > 0)",
    message = "spec.lending.version is required")
```

- [ ] **Step 1: Write the tests.** `ControllerPropertiesTest`: the default is 8; `lending.maxAirlocks: 3` binds; 0
  and -1 are refused with the sentence. `CrdGenerationTest`: the Airlock's expected fields gain the four, its
  expected rules the one.
- [ ] **Step 2: Run** `./gradlew :apps:controller:test --tests '*ControllerPropertiesTest' --tests '*CrdGenerationTest'`
  → FAIL.
- [ ] **Step 3: Implement,** then `./gradlew :apps:controller:syncCrds` and read the diff of `crds/airlocks.yaml`:
  the `lending` block and the rule, nothing else.
- [ ] **Step 4: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 5: Commit** `feat: platform.lending.maxAirlocks, and spec.lending in the Airlock resource`.

### Task 6: Which lendings are live *(guarantee: authorization: who is lent what, and by which version)*

**After:** Task 1, Task 2

**Implementer:** Opus 5.5.

**Files:**
- Create: `C/release/Lendings.java`, `CT/release/LendingsTest.java`

**Interfaces:**
- Consumes: `AirlockDocument.Lending`, `AirlockVersionDocument.ownTools()`, `Release`.
- Produces:

```java
public final class Lendings {
  /** One lending that holds now, as the resources say it. */
  public record Live(
      String lenderSpace, String lender, String version,
      String borrowerSpace, String borrower, List<String> tools) {
    /** lending.<lender>.<borrower>: an id holds no dot, so the name reads one way. */
    public String secretName();
  }

  /** @param notes what the block names and does not hold now, for the lending Airlock's status */
  public record Resolved(List<Live> live, List<String> notes) {}

  /**
   * @param lender the lending Airlock's name
   * @param airlocks every Airlock of the namespace
   * @param release the release of the lender's space
   */
  public static Resolved resolve(String lender, List<Airlock> airlocks, Release release);
}
```

**The rule, to the line.** Everything is read from `release.configuration()`, what serves, and from `airlocks`.

1. No lending at all, and no note, when the release serves no such Airlock (its space or the Airlock itself is
   invalid, or the configuration is null) or when the Airlock's `lends()` is false.
2. The lending version is the `AirlockVersion` named `<lender>-<lending.version>` in what serves, taken only when
   its `spec.airlock` is the lender and its `spec.version` the block's. It lends only when it is there, is no
   gateway (`isGateway()`) and is no draft (`spec.draft()` is null). Otherwise: no lending, and
   one note, `Airlock <lender>: spec.lending.version <v> is no chat version of it that is served and no draft: it
   lends nothing`.
3. An entry lends only when `airlocks` holds an Airlock named `entry.airlock` whose `spec.space` equals
   `entry.space`, exactly. Otherwise: `Airlock <lender>: spec.lending.to[<i>]: no airlock <a> in space <s>: it lends
   to nobody`.
4. An entry's tools are those of its list that the lending version's `ownTools()` holds, in the entry's order. Each
   other: `Airlock <lender>: spec.lending.to[<i>].tools <t> is not a tool of version <v>`. An entry left with no
   tool lends nothing.
5. `live` is sorted by borrower; `notes` are in the block's order.

- [ ] **Step 1: Write `LendingsTest`,** building resources with `TestResources` (two spaces, `hr` with
  `hr-contracts` and its `v1` and `v2`, `planning` with `workforce-cost`) and the release with `Release.of`:
  - `givenALendingThatHolds_whenResolved_thenOneLiveWithBothSpacesTheVersionAndTheTools`;
  - a parameterized `givenTheBorrowingAirlockNotInTheSpaceNamed_whenResolved_thenNothingAndTheNote`, two named
    cases: the borrowing airlock in another space than the one named (**the design's case**: the Airlock exists, in
    `finance`), and no such airlock at all, which gives the same note;
  - a parameterized
    `givenALendingVersionThatCannotLend_whenResolved_thenNothingAndTheNote`: no such version; a draft; a gateway; a
    version the release holds back (a jar digest that is no digest); a version of another airlock whose name reads
    the same (`hr-contracts-eu` with `v2` against `hr-contracts` with `eu-v2` is not confused: the name is looked up
    whole and its `spec.airlock` must be the lender);
  - `givenAToolTheLendingVersionLacks_whenResolved_thenTheOthersAreLentAndTheNote`; with every tool lacking, nothing;
  - `givenALentToolTheVersionListsAsBorrowed_whenResolved_thenItIsNotLent` (the version's `spec.tools` holds
    `budget/read_budget`; a block naming it never loads, and a tool is matched against `ownTools()` alone);
  - `givenTheLendersSpaceInvalid_whenResolved_thenNothingAndNoNote`;
  - `givenTwoEntries_whenOneDoesNotHold_thenTheOtherIsLive`; `secretName` of `a-b`/`c` and `a`/`b-c` differ.
- [ ] **Step 2: Run** `./gradlew :apps:controller:test --tests '*LendingsTest'` → FAIL.
- [ ] **Step 3: Implement `Lendings.resolve`** as the five rules say; add to `TestResources` the helpers the test
  needed (`withLending(AirlockDocument.Spec, AirlockDocument.Lending)`, a second space), for the later tasks.
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat: the controller resolves which lendings hold`.

### Task 7: A lending's secret, made and removed by the lending airlock *(guarantee: the secrets)*

**After:** Task 6

**Implementer:** Opus 5.5.

**Files:**
- Create: `C/render/LendingSecrets.java`, `CT/render/LendingSecretsTest.java`
- Modify: `C/reconciler/Releases.java`, `C/reconciler/airlock/AirlockReconciler.java`
- Test: `CT/reconciler/AirlockReconcilerTest.java`

**Interfaces:**
- Consumes: `Lendings.resolve`, `Lendings.Live` (Task 6).
- Produces:

```java
public final class LendingSecrets {
  public static final String BORROWER = "aisolate.dev/borrower";
  public static final String ROLE_LENDING = "lending";
  /** The lending's secret as the borrowing pod sends it. */
  public static final String SECRET = "secret";
  /** The lending as resolved, as JSON: written for the event it makes, read back by nobody. */
  public static final String LENDING = "lending";

  /** 43 characters: base64url without padding of 32 bytes of the given randomness. */
  public static String newSecret(SecureRandom random);
  /** Whether the text is 43 characters of the base64url alphabet. */
  public static boolean isSecret(String text);
  /** Lowercase hex SHA-256 of the text's ASCII bytes. */
  public static String sha256Hex(String secret);
  /** The Secret of one lending: Opaque, in the namespace, owned by the lending Airlock. */
  public static Secret build(Lendings.Live lending, String secret, OwnerReference lender, String namespace);
  /** The secret a lending Secret holds, or null unless the lending Airlock of that uid owns it and it is one. */
  public static String read(Secret found, Lendings.Live lending, String lenderUid);
}
```

  and in `Releases`: `void ensureLendingSecrets(Airlock lender, List<Lendings.Live> live)`, which writes what is
  missing or wrong; `LendingSecrets.named(List<Lendings.Live>)` gives the Secrets that stand, for the prune; and
  `Lendings.Resolved resolveLendings(Snapshot snapshot, String lender)`.

**The Secret, to the line.** Name `lending.<lender>.<borrower>`; type `Opaque`; labels `aisolate.dev/managed-by:
controller`, `aisolate.dev/role: lending`, `aisolate.dev/airlock: <lender>`, `aisolate.dev/borrower: <borrower>`; one
owner reference, the lending Airlock, `controller: true`; data `secret` and `lending`, the JSON
`{"lender":{"space":…,"airlock":…,"version":…},"borrower":{"space":…,"airlock":…},"tools":[…]}`, keys in that order.

**The reconciler's pass, to the line** (`AirlockReconciler.reconcile`, in the place of the sweep at its top):

1. Read the snapshot; `resolved = releases.resolveLendings(snapshot, name)` (nothing when the Airlock has no space).
2. `releases.deleteOwnedExcept("Airlock", name, name, LendingSecrets.named(resolved.live()))`, **before any
   write**: the lending Secrets of entries that no longer hold go, and so does whatever the sweep removed before. A
   withdrawal must not wait on a write that the API server may refuse.
3. For each live lending, get the Secret of its name. Keep its value when `LendingSecrets.read` gives one: the
   Secret is owned by **this** Airlock by uid and its `secret` is one. Otherwise draw a new value. Write the Secret
   (through `applier`) only when it was missing, was not kept, or its labels or its `lending` JSON differ from the
   wanted ones: an unchanged lending writes nothing, so it makes no event.
4. The status as today; a `Ready` Airlock's `problems` are the held-back lines, then `resolved.notes()`.

The value is never logged, never put in a status, an event or an exception's message.

- [ ] **Step 1: Write `LendingSecretsTest`:** `newSecret` from a seeded `SecureRandom` is 43 characters of
  `[A-Za-z0-9_-]` and decodes to 32 bytes; two draws differ; `sha256Hex` of a fixed text equals the hex computed by
  `MessageDigest` over its ASCII bytes; `isSecret` refuses 42 and 44 characters, `=`, `+`, `/`; `build`'s labels,
  owner, type and JSON; `read` gives null for a Secret owned by another Airlock, by this Airlock's name under
  another uid, by nobody, or with a short value.
- [ ] **Step 2: Write in `AirlockReconcilerTest`** (the mock API server, `Releases.BY_UPDATE`):
  - `givenALendingThatHolds_whenItsAirlockReconciled_thenOneSecretOfItsOwnWithA43CharacterValue`;
  - `givenTheSameLending_whenReconciledAgain_thenTheSecretIsTheSameObjectAndValue` (its `resourceVersion` too);
  - `givenAnEntryRemoved_whenReconciled_thenItsSecretIsGoneAndTheOthersStay`;
  - `givenAnEntryRemovedAndAddedAgain_whenReconciledEachTime_thenTheSecondValueDiffers`;
  - `givenAnEntrysToolsChange_whenReconciled_thenTheValueStaysAndTheJsonFollows`;
  - `givenTheLendingVersionMoves_whenReconciled_thenTheValueStaysAndTheJsonNamesTheNewVersion` (Decision 7);
  - `givenTheLendingVersionBecomesADraft_whenReconciled_thenEverySecretOfItsLendingsIsGone` (and comes back with a
    new value once it is no draft);
  - `givenTheBorrowingAirlockIsDeleted_whenReconciled_thenItsSecretIsGone`;
  - `givenTheLendersReleaseInvalid_whenReconciled_thenEverySecretOfItsLendingsIsGone` (Review Focus 5);
  - `givenASecretOfThatNameOwnedByAnEarlierAirlockOfTheSameName_whenReconciled_thenANewValueReplacesIt` (the
    Airlock deleted and made again; when the mock API server gives a resource no uid, the test sets the two uids);
  - `givenAValueCutShortByHand_whenReconciled_thenANewValueReplacesIt` (Review Focus 3);
  - `givenTwoPairsOfIdsThatJoinAlike_whenReconciled_thenTwoSecretsWithTheirOwnValues` (Review Focus 4);
  - `givenALendingThatDoesNotHold_whenReconciled_thenReadyWithTheNoteInItsProblems`;
  - the existing sweep test still passes: what an earlier pod pair left is still removed.
- [ ] **Step 3: Run** `./gradlew :apps:controller:test --tests '*LendingSecretsTest' --tests '*AirlockReconcilerTest'`
  → FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 6: Commit** `feat: the lending airlock's reconciler makes and removes each lending's secret`.

### Task 8: The render: what the pods read, the port and the two rules, with no pod restarted *(guarantee: the network paths; the secrets; no restart)*

**After:** Task 1, Task 2

**Implementer:** Opus 5.5.

**Files:**
- Create: `C/render/LendingView.java`
- Modify: `C/render/Renderer.java`, `apps/controller/src/test/resources/expected/release.yaml` (regenerated and its
  diff read, as `apps/controller/README.md` says)
- Test: `CT/render/RendererTest.java`

**Interfaces:**
- Consumes: `AirlockDocument.withoutLending()`, `AirlockVersionDocument.ownTools()`.
- Produces:

```java
/** What one version's pods read of lending, as its reconciler resolved it. */
public record LendingView(List<Lent> lent, List<Borrowed> borrowed) {
  public static final LendingView NONE = new LendingView(List.of(), List.of());
  /** A borrowing airlock this version lends to. */
  public record Lent(String space, String airlock, List<String> tools, String secretSha256) {}
  /** A lending to this version's airlock; tools: those this version lists and may borrow. */
  public record Borrowed(String space, String airlock, String version, String secret, List<String> tools) {}
}
```

  `Renderer.render(Configuration release, String version, Owners owners, LendingView lending)`; the three-argument
  `render` stays and passes `LendingView.NONE`. Constants `Renderer.LENDING_PORT = 8082`,
  `LENDING_DIR = "/var/run/aisolate/lending"`, `LENT_FILE = "lent.json"`, `BORROWED_FILE = "borrowed.json"`,
  `static String lendingSecretName(String space, String airlock, String version)` (`…-lending`).

**The files, byte for byte.** Compact JSON, keys in this order, `lent` sorted by `airlock`, `borrowed` sorted by
`airlock`, tools in the order given:

```json
{"to":[{"space":"planning","airlock":"workforce-cost","tools":["read_headcount"],"secretSha256":"<64 hex>"}]}
{"from":[{"space":"hr","airlock":"hr-contracts","version":"v2","url":"http://hr-hr-contracts-v2-airlock:8082/lending/mcp","secret":"<43 characters>","tools":["read_headcount"]}]}
```

The `url` is `http://` + `airlockPodName(space, airlock, version)` + `:8082/lending/mcp`. With nothing: `{"to":[]}`
and `{"from":[]}`.

**What changes in the render, to the line.**

1. `selectServedDocuments` serves `airlock.withoutLending()`.
2. `Target.runsMcpServer()` is `version.hasCode() && !version.ownTools().isEmpty()`.
3. **For a chat version** (never for a gateway):
   - a Secret `lendingSecretName(…)`, `Opaque`, labelled as the audit Secret is (`buildAirlockSelector`), owned by
     the version, no revision label, its two files always present; added to the objects before the policies;
   - the airlock Deployment: a volume `lending` from that Secret, whole; a mount of it at `LENDING_DIR`, read-only,
     **no `subPath`**; the variable `AISOLATE_LENDING_DIR`; a container port `lending`, 8082;
   - the MCP server's Deployment: a volume `lending` from that Secret with `items` of the one key `lent.json`; the
     same mount and variable; no port;
   - the airlock pod's Service: a second port, `lending`, 8082 to 8082;
   - the airlock pod's NetworkPolicy: after its ingress rules of today, one rule per `lent` entry, from
     `podSelector {aisolate.dev/airlock: <borrower>, aisolate.dev/role: airlock}` on 8082/TCP alone; after its
     egress rule to its MCP server, one rule per `borrowed` entry, to
     `podSelector {aisolate.dev/airlock: <lender>, aisolate.dev/role: airlock, aisolate.dev/version: <its version>}`
     on 8082/TCP alone. A peer of a pod selector alone reaches no other namespace.
4. **Nothing else:** the Ingress still routes to 8080 alone, the MCP server's NetworkPolicy and Service are as they
   were, and no Deployment, ConfigMap or revision depends on the view.

- [ ] **Step 1: Write the tests in `RendererTest`,** the views built by hand:
  - `givenAChatVersion_whenRendered_thenBothPodsMountItsLendingSecretAndItsAirlockPodNamesThePort`: the volume, the
    mount (read-only, `subPath` null), the variable on both; the MCP server's volume projects exactly `lent.json`;
    the airlock container's ports are `http`, `lending`, `management`, the MCP server's `http`, `management`; the
    Service's ports 8080 and 8082; the Ingress's one backend port 8080;
  - `givenNoLending_whenRendered_thenTheSecretHoldsTwoEmptyListsAndNoPolicyNames8082`;
  - `givenAGateway_whenRendered_thenNoLendingSecretVolumeVariablePortOrRule`, also with a view that holds a lending
    to its airlock;
  - `givenAVersionThatLends_whenRendered_thenItsFileHoldsTheHashAndItsPolicyAdmitsTheBorrowersAirlockPodsOn8082Alone`:
    `ingressPeers` is today's two and `aisolate.dev/airlock=workforce-cost,aisolate.dev/role=airlock` on 8082;
    `lent.json` is the text above; **no file of the Secret holds the secret's text**; the egress is as without;
  - `givenAVersionWhoseAirlockBorrows_whenRendered_thenItsFileHoldsTheSecretAndTheAddressAndItsPolicyReachesThatVersionsAirlockPodOn8082Alone`:
    `egressPeers` gains exactly the one peer with the three labels; `borrowed.json` is the text above; the ingress
    is as without; **the MCP server's Deployment, NetworkPolicy and Service equal those rendered with `NONE`**;
  - **the proof of no restart**, a parameterized
    `givenALendingMadeChangedOrWithdrawn_whenRendered_thenNoDeploymentConfigMapOrRevisionOfEitherAirlockChanges`,
    over the lending version and a borrowing version, each rendered with `NONE`, with a lending, with its tools
    changed, with its version moved, and with `NONE` again: every Deployment and the ConfigMap are equal across the
    five, the only objects that differ are the Secret `…-lending` and the NetworkPolicy `…-airlock`, and the first
    render equals the last whole;
  - `givenAnAirlockWithALendingBlock_whenItsVersionsAreRendered_thenTheirAirlockDocumentAndRevisionAreThoseWithoutIt`:
    the ConfigMap's `Airlock-<name>.yaml` holds no `lending`; add the case "its Airlock gains a lending" to
    `changes()`: no version gets a new revision;
  - `givenAVersionThatOnlyBorrows_whenRendered_thenNoMcpServerAndNoToolServerUrl` (Review Focus 1);
  - `givenTwoLendings_whenRendered_thenTheFilesAndTheRulesAreSortedByAirlock`.
- [ ] **Step 2: Run** `./gradlew :apps:controller:test --tests '*RendererTest'` → FAIL.
- [ ] **Step 3: Implement,** then regenerate the golden file and read its diff: per chat version one Secret, one
  volume and mount and variable in each pod, one container port, one Service port; no policy changes, since the
  golden render has no lending.
- [ ] **Step 4: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 5: Commit** `feat: the controller renders what a lending's two pods read, its port and its two rules`.

### Task 9: A version's pass: its view, its problems, its status *(guarantee: authorization: a borrowing airlock in another space is lent nothing)*

**After:** Task 4, Task 5, Task 6, Task 7, Task 8

**Implementer:** Opus 5.5.

**Files:**
- Modify: `C/reconciler/Releases.java`, `C/reconciler/airlockversion/AirlockVersionReconciler.java`,
  `C/api/v1/ResourceStatus.java`
- Test: `CT/reconciler/AirlockVersionReconcilerTest.java`, `CT/reconciler/LendingReconcileTest.java` (new: both
  reconcilers on one mock API server)

**Interfaces:**
- Consumes: `Borrowing.check`, `ControllerProperties.lending().maxAirlocks()`, `Lendings.resolve`,
  `LendingSecrets.read`, `LendingSecrets.sha256Hex`, `Renderer.render(…, LendingView)`.
- Produces, in `Releases`: `record VersionLending(LendingView view, List<String> problems)`;
  `VersionLending lendingOf(Snapshot snapshot, Release release, String version)`;
  `render(Release, String version, Owners, LendingView)`. In `ResourceStatus`:
  `pending(String revision, Long generation, Integer readyReplicas, List<String> problems)`, the three-argument one
  kept.

**`lendingOf`, to the line.** `A` is the version's airlock, `release` the release of its space.

1. A gateway: `NONE` and no problem.
2. The lending Secrets are listed once, by equality selectors: `aisolate.dev/managed-by=controller`,
   `aisolate.dev/role=lending`, and `aisolate.dev/airlock=A` or `aisolate.dev/borrower=A`.
3. **As a lender:** `Lendings.resolve(A, snapshot.airlocks(), release).live()`, kept where `version` is this
   version's label. Each becomes a `Lent` with `sha256Hex` of its Secret's value, when `LendingSecrets.read` gives
   one for the lender's uid; without one it is left out of the view until the Secret's event brings the pass back.
4. **As a borrower:** for every Airlock `L` of the snapshot other than `A` whose `spec.lending.to` names `A`,
   `Lendings.resolve(L, snapshot.airlocks(), <the release of L's space>)`, kept where `borrower` is `A`. The release
   of another space is loaded once per pass and space. What these give is **what is lent to `A`**, from the
   resources alone.
5. `checked = Borrowing.check(<the version's spec.tools>, <lender → its tools, from 4>, maxAirlocks)`. The problems
   are `checked.problems()`, each after `AirlockVersion <name>: `.
6. Each lending of 4 whose Secret gives a value becomes a `Borrowed`, with `checked.admitted()`'s tools for that
   lender, none when the version lists none of them.

**The reconciler.** `serve` asks `lendingOf` once the release serves the version, renders with its view, and puts
its problems in the status it returns, `Ready` or `Pending`. A version the release leaves out is as today.

- [ ] **Step 1: Write `LendingReconcileTest`,** its fixture two spaces: `hr` with `hr-contracts` (`v1` and `v2`,
  both listing `read_headcount`), `planning` with `workforce-cost` (`v1` listing
  `[estimate_cost, hr-contracts/read_headcount]`). A helper reconciles the lending Airlock, then every version, as
  the events would:
  - `givenALendingMade_whenReconciled_thenTheSecretTheHashTheAddressAndBothRulesExist`: the lending version's
    `lent.json` holds the SHA-256 of the lending Secret's value; the borrowing version's `borrowed.json` holds that
    value, `http://hr-hr-contracts-v2-airlock:8082/lending/mcp` and `["read_headcount"]`; the two policies hold the
    two rules; `hr-contracts-v1`, which does not lend, holds `{"to":[]}` and no rule;
  - `givenTheLendingWithdrawn_whenReconciled_thenAllOfItIsGoneAndNoDeploymentChanged`: the Secret, both files'
    entries and both rules are gone; **the `spec` of every Deployment of both airlocks equals what it was before
    the lending was made**, and so does each version's `status.revision`;
  - `givenTheLendingVersionMoved_whenReconciled_thenTheAddressAndTheRulesFollow`: `v1` now holds the hash and the
    ingress rule, `v2` neither; the borrowing version's file and egress rule name `v1`; no Deployment's `spec`
    changed;
  - `givenTheBorrowingAirlockInAnotherSpaceThanTheOneNamed_whenReconciled_thenItIsLentNothing` (**the design's
    case**): no lending Secret, `{"from":[]}`, no rule on either side, and the borrowing version's `status.problems`
    holds `AirlockVersion workforce-cost-v1: spec.tools hr-contracts/read_headcount is not lent to this airlock`;
  - `givenTheBorrowingAirlockMovesToAnotherSpace_whenReconciled_thenItsSecretGoesAndItReadsNothing` (Review Focus 2);
  - `givenABorrowedToolThatIsNotLent_whenReconciled_thenItIsInTheVersionsProblemsAndTheVersionKeepsRunning`: the
    phase is `Pending` or `Ready`, never `Invalid`; its Deployments exist; `borrowed.json`'s entry lists the lent
    tools without it;
  - `givenALendingVersionStopped_whenReconciled_thenNothingIsLentAndTheBorrowerIsTold`: its `AirlockVersion`
    deleted; the borrowing version's `status.problems` holds the `is not lent to this airlock` sentence;
  - `givenALendingSecretNoBlockNames_whenReconciled_thenNoPodIsGivenItAndNoRuleIsRendered` (Review Focus 3): a
    Secret with the lending labels, owned by the lending Airlock, for an airlock its block does not name, the
    versions reconciled before that Airlock's own pass removes it;
  - `givenALendingSecretOwnedByAnotherAirlock_whenReconciled_thenItsValueReachesNoPod`;
  - `givenNineLendingAirlocksAndTheDefaultLimit_whenReconciled_thenTheNinthsToolsAreLeftOutAndTold`;
  - `givenAGatewayOfTheBorrowingAirlock_whenReconciled_thenItHasNoLendingSecretAndNoEgressRule`.
- [ ] **Step 2: Run** `./gradlew :apps:controller:test --tests '*LendingReconcileTest'` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 5: Commit** `feat: a version's pass renders its lending and tells what it may not borrow`.

### Task 10: The events: a change on one side reaches the other *(guarantee: a withdrawal closes the path at the next reconciliation)*

**After:** Task 7, Task 9

**Implementer:** Opus 5.5.

**Files:**
- Modify: `C/reconciler/ReleaseEvents.java`, `C/reconciler/airlock/AirlockReconciler.java` and
  `C/reconciler/airlockversion/AirlockVersionReconciler.java` (`prepareEventSources`)
- Test: `CT/reconciler/ReleaseEventsTest.java`

**Interfaces:**
- Consumes: `LendingSecrets.BORROWER`, `LendingSecrets.ROLE_LENDING`.
- Produces, in `ReleaseEvents`, each with a `configure…` twin a test can call, as `configureKeyed` is:
  - `lenders(context)`: an Airlock's change wakes the Airlocks whose `spec.lending.to` names it;
  - `lendingSecretsOwned(context)`: a lending Secret's change wakes the Airlock that owns it;
  - `airlockAndItsBorrowers(context)`: an Airlock's change wakes its own versions and the versions of every airlock
    its `spec.lending.to` names (in the place of today's keyed source for Airlocks);
  - `lendingSecretsOfVersions(context)`: a lending Secret's change wakes the versions of its lender (the label
    `aisolate.dev/airlock`) and of its borrower (the label `aisolate.dev/borrower`).

  Both Secret sources select `aisolate.dev/role=lending` (`withLabelSelector`), so no other Secret of the namespace
  enters the controller's cache, and carry no update filter: a Secret has no generation.

**Why these four are enough.** A lending Airlock's change reaches its own versions and its present borrowers'; an
entry it dropped, a lending version that stopped, and a borrowing airlock that left its space each end in that
Airlock's pass (woken by itself, by its version, or by `lenders`), which removes or rewrites the lending Secret, and
that Secret's event reaches both airlocks' versions. A Secret deleted by hand wakes its Airlock, which makes it
anew.

- [ ] **Step 1: Write the tests in `ReleaseEventsTest`:**
  - `givenAnAirlockChanged_whenMappedForAirlocks_thenTheAirlocksThatLendToIt`, and none for an Airlock nobody lends
    to or one without a spec;
  - `givenAnAirlockThatLends_whenMappedForVersions_thenItsOwnVersionsAndItsBorrowers`;
  - `givenALendingSecret_whenMappedForVersions_thenTheVersionsOfBothAirlocks`, and none for a Secret without the
    labels;
  - `givenALendingSecret_whenMappedForAirlocks_thenItsOwner`;
  - `givenTheSecretSources_whenConfigured_thenTheySelectTheLendingRoleAndFilterNoUpdate` (the label selector's
    text and a null update filter).
- [ ] **Step 2: Run** `./gradlew :apps:controller:test --tests '*ReleaseEventsTest'` → FAIL.
- [ ] **Step 3: Implement,** and register the sources in the two reconcilers.
- [ ] **Step 4: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 5: Commit** `feat: a lending's change wakes both airlocks' reconcilers`.

### Task 11: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 1, Task 2, Task 3, Task 5, Task 8, Task 9, Task 10

**Implementer:** Sonnet 5.5.

**Files:**
- Modify: `docs/documents.md`, `docs/configuration.md`, `docs/security.md`, and the sentences this plan makes untrue
  or incomplete in `docs/api.md`, `docs/develop.md`, `docs/release.md`, `docs/architecture.md` and `docs/install.md`;
  `conformance/README.md` is Tasks 1 and 2's

- [ ] **Step 1: Write.**
  - `docs/documents.md`: the `lending` block on the Airlock (the design's example, each field, absent or empty lends
    nothing, no wildcard, not to itself, one entry per airlock, no borrowed tool: no tool is lent onward) and the
    borrowed name in a version's `tools` (`<airlock>/<tool>`, the lending version never named, a version without
    code may list one, a gateway none); in "Validation", the loaders' sentences; that a deploy refuses `spec.lending`
    in a project's file, that on an install without a backend the block is applied on the Airlock resource, and that
    with the AIsolate UI nothing keeps a lending yet (the backend writes each Airlock from what it stores); that
    what a version may not borrow is in its `status.problems`, with the five sentences of Task 4, and what a block
    names that does not hold in the lending Airlock's, with the three notes of Task 6. One sentence, said once: the
    controller prepares a lending, and no pod serves or calls a lent tool yet.
  - `docs/configuration.md`: `platform.lending.maxAirlocks` in "Controller"; in "The pods of an airlock", the airlock
    pod's port `lending` 8082 (Service 8082, on no Ingress, nothing listening yet), the mount row (`lending`, the
    Secret `s-a-v-lending`, `/var/run/aisolate/lending`, `AISOLATE_LENDING_DIR`; both pods of a chat version, the MCP
    server `lent.json` alone), the two files with their fields, the Secret `lending.<lender>.<borrower>` and who
    writes it; that the MCP server exists when the version lists a tool of its own; that a lending restarts no pod
    and reaches the files within about a minute; in "Network and egress", the two rules.
  - `docs/security.md`, "Network policies": the airlock pod's policy gains one rule per lending, between two airlock
    pods, on 8082 alone; the MCP server's is unchanged; who reads the namespace's Secrets reads the lending secrets.
- [ ] **Step 2: Check** every link and anchor (`grep -n '](' docs/*.md` against the headings), the vocabulary, and
  that no page says a lent tool can be called.
- [ ] **Step 3: Commit** `docs: the lending block, the borrowed name and what the controller prepares`.

### Task 12: The chart, in its own merge request *(mechanical: Sonnet 5.5)*

**After:** Task 5

**Implementer:** Sonnet 5.5.

Work in `aisolate/charts/aisolate`, in its existing clone, on a branch `feat/lending-max-airlocks` off its
`origin/main`. Fetch, and check the clone is clean and no other session works there; when it is not, stop and ask.
Never make another clone unasked. Read its `CONTRIBUTING.md` first.

**Files (in the chart's repository):**
- Modify: `chart/values.yaml` (`platform.lending.maxAirlocks: 8` with its `## @param` line),
  `chart/templates/platform/controller/_settings.tpl` (`lending.maxAirlocks`, refused unless a whole number from 1
  to 2147483647, in the controller's words below 1: `platform.lending.maxAirlocks is at least 1, not <n>`),
  `tests/chart/verify-render-invariants.sh`, `chart/Chart.yaml` (`version`), `chart/README.md` where it describes
  what the controller is told
- Generated by `tests/chart/regenerate.sh`: the parameter table, `chart/values.schema.json`,
  `tests/chart/expected-results/*.yaml`

- [ ] **Step 1: Write the invariants,** beside those of `platform.tools.callsPerMinute`: the controller's settings
  carry `lending.maxAirlocks` at 8 by default and at 3 when set; 0, -3, 2.5, 2147483648 and `many` are refused.
- [ ] **Step 2: Implement and regenerate;** read the diff of the expected results: one line in the settings. Where
  the regeneration also rewrites the images' registry and tag rows of the table and the schema (the deploy flow's
  pins on `main`, which its commits do not regenerate), keep the lending additions alone and say so in the merge
  request: those rows are the release's to regenerate.
- [ ] **Step 3: Run** `tests/chart/test.sh` → PASS.
- [ ] **Step 4:** The copy of the resource definition (`chart/crds/airlocks.yaml`) is replaced from the release's tag
  by `scripts/sync-app.sh`; this merge request does not edit it and says so, and says that the Role is unchanged.
- [ ] **Step 5: Commit** `feat: platform.lending.maxAirlocks for lending tools between airlocks`. The planning
  session pushes and opens the merge request after the task's review, having looked at that repository's open merge
  requests and pipelines; merge only when Federico Cavalieri asks.

### Task 13: The version, the suites, the review of the whole branch and the merge request

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12

**Implementer:** the planning session itself, on Fable 5.2.

**Files:**
- Modify: `gradle.properties` (`version=`)

- [ ] **Step 1: Version and checks.** Set `version=` to the number after `origin/main`'s at that moment (rebase and
  take the next when another merge request got there first). Run `./gradlew spotlessCheck test`,
  `./gradlew pythonTest`, `npm run lint && npm run format && npm test && npm run build` → all PASS.
- [ ] **Step 2: The review of the whole branch,** before any merge request: every task marked with a guarantee
  again, its diff against the sections of the design it implements (Task 1: 4.1; Task 2: 4.2 and section 3's "no
  lending onward"; Task 3: 4.2; Task 4: 4.3; Tasks 6 to 10: 5.1, 8 and 9), and the promises of the design's section
  11 one by one, each named as held by a test of this plan or as waiting for plan N, O or P:
  - "A borrowed tool goes no further": Task 1 (`borrowed-tool`, `slash-first`, `slash-last`) and Task 2 (the two
    doors, the two MCP servers);
  - "The controller: the secret, the two policy rules and the address, made and removed with the lending; a moved
    lending version; a borrowing airlock in another space than the one named": Tasks 7, 8 and 9;
  - "The MCP server is reachable from its own airlock pod alone": Task 8 (its policy equal to the one without);
  - the others (equal row hashes, the 404, the openings, the full buffer, the four pairings) wait for plans N to P.
  Fix what the review finds, with a test, and run Step 1's suites again.
- [ ] **Step 3: The merge request.** Look at the repository's open merge requests and running pipelines first; push
  only when no other pipeline runs. Push `feat/lending-documents-controller`, open the merge request, name the
  chart's merge request in it and the guarantees it touches (authorization, the network paths, the secrets). Merge
  only when Federico Cavalieri asks, the chart's after this one.
- [ ] **Step 4: Close.** When both are merged, `cm progress show`, then
  `cm handoff done H48 --outcome "…"` naming what was delivered and both merge requests' full URLs, and what plans
  N and O read: the two files' fields, `AISOLATE_LENDING_DIR`, the port, and that every pod's `tools` are its own.

---

## Self-review

- **Coverage of the design.** §3 "no lending onward": Tasks 1 and 2. §4.1: Task 1 (the block and its refusals), Task
  6 (a version that cannot lend, the space, a tool the version lacks), Decision 11 and plan P for who writes it and
  the save's refusal. §4.2: Task 2 (the name, a gateway), Tasks 4 and 5 (the limit). §4.3: Task 4, told by Task 9;
  the deploy's sentences are plan P's. §5.1: Task 7 (the secret), Task 8 (the files, the address, the two rules, no
  restart), Tasks 9 and 10 (made and removed in the pass a change wakes). §5.2: Task 8 (the port on the pod and its
  Service, on no Ingress); the endpoint is plan N's. §8: Task 9 (a moved version, a withdrawal, the borrowing
  version keeps running, `status.problems`). §9: Task 8 (the airlock pod's policy gains rules, the MCP server's does
  not). §12: Tasks 1, 5 and 12. §13: Task 11 for what this plan changes; the rest is plan P's.
- **The handoff's two points.** How the pods read what the controller wrote: Decisions 1 and 2, proved by Task 8's
  parameterized test and Task 9's `…NoDeploymentChanged`. The deploy takes a borrowed name: Task 3.
- **Types.** `AirlockDocument.Lending` and `Borrower`, `BorrowedTool`, `Borrowing.Checked`, `Lendings.Live` and
  `Resolved`, `LendingSecrets`, `LendingView` with `Lent` and `Borrowed`, `Releases.VersionLending` and
  `ControllerProperties.Lending` are each named once, in the task that produces them; later tasks name them as
  written there.
- **Review Focus.** 1: Tasks 2 and 8. 2: Task 9. 3: Tasks 7 and 9. 4: Tasks 6 and 7. 5: Tasks 6 and 7.
- **Open at approval:** Decisions 7, 8, 9 and 11, the chart's clone, the execution method.

## Changed while executing

The plan above reads as it was carried out. Where the execution left the approved text, the executing session ruled,
and each ruling is listed with its cost in the merge request:

- Task 2: both doors refuse a borrowed name as written before admission (400, invalid params), so the door test also
  calls the model's form, and `conformance/cases/door/door.json` pins the written form in both runtimes.
- Task 6: the two tests on a borrowing airlock that is not in the space named are one parameterized test.
- Task 7: the lending Airlock's pass prunes before it writes, and `ensureLendingSecrets` returns nothing.
- Task 11: the pages also correct what this plan made untrue elsewhere, and say that an install with the AIsolate UI
  keeps no lending yet.
- Task 12: the chart's merge request leaves the images' rows of the parameter table and the schema to the release.
- The Global Constraint on revisions: it is a version's revision that a lending never changes.
- After the review of the whole branch: one wave of tests that pin guarantees (a forged Secret, an invalid lender's
  space, a deleted lender, the reconcilers' registrations), and one definition of the airlocks a lending block names.
