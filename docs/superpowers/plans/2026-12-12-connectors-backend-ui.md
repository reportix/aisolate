# Connectors, Plan U: The Backend, the AIsolate UI and the Rest Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An admin or a developer defines an airlock's tool servers and a connector in the AIsolate UI or through the
API, and lends the connector's tools as any lending version's. The client's secret is typed once, sealed, put in a
Secret the airlock owns, never shown, read back by an admin as any credential and recorded on the record of
credentials. A save refuses what section 4.5 refuses, in its sentences. A deploy carries no connector and writes no
tool server. The version's Tools page, the Build page, the Lending section, the lending record, the Audit page and the
chat carry the marks of section 6.3. Every page of section 14 is written, a release holds the whole, and the run of
section 12 passes on a cluster.

**Architecture:** The backend reads a connector the way it reads a gateway: by the presence of its block, on the
version's form (`VersionFormDTO.connector`). The airlock's form gains `tool_servers`, rows whose secret follows the one
path every credential of the backend follows (`SecretRow`, `DataSourceSecrets`): a Secret owned by the Airlock
resource, a sealed `credentials` row of kind `ts`, the `stored`, `deleted`, `revealed` and `reveal_refused` events. The
rules of the block and of the version are `ConnectorRules`, the function plan Q wrote for the loaders, called with the
form turned into the document it would write. What is lent is still worked out from the lending side's rows alone
(`LendingState`), which now knows each lender's kind; the marks and the lending record read that, and never the airlock
a borrowed name names. The AIsolate UI gains a Tool servers tab, a third kind on the new-version page and a connector's
page; the chat reads `outside` on each evidence and says beside the figure what was not checked.

**Tech Stack:** Java 25, Spring Boot, Jackson 3 (`tools.jackson`), PostgreSQL with Flyway, the fabric8 client 8.0.0,
JUnit 5, AssertJ and Testcontainers (backend); Python 3.13 and pytest (the Python airlock); TypeScript, React and
Next.js with Vitest (the AIsolate UI, `apps/frontend`, and the sample chat, `apps/chat`); `uv` scripts against a kind
cluster for the run on a cluster.

**Spec:** `docs/superpowers/specs/2026-12-10-connectors-design.md`: sections 3, 4.1, 4.2, 4.3 (the backend's half),
4.5 (the backend's sentences, 3 and 9 among them), 6.3, 6.4, 8, 9, 10, 12 (the backend's bullet and the run on a
cluster), 13, 14 and row U of section 16. It reuses the lending design
(`docs/superpowers/specs/2026-12-05-lending-tools-design.md`, sections 4.3, 4.4 and 7) as built by
`docs/superpowers/plans/2026-12-06-lending-backend-ui.md`, and `docs/lending.md`. It builds on plans Q
(`2026-12-10-connectors-documents-controller.md`, !74: `ConnectorRules`, `AirlockDocument.ToolServer`,
`AirlockVersionDocument.Connector`, the deploy's refusals of `spec.connector` and `spec.toolServers`), R
(`2026-12-11-connector-pod.md`, !76: the pod, its lines, `scripts/connector_tool_server.py`), S (`2026-12-11-connectors-asking-side-rows.md`,
!78: `outside` on the evidence event) and T (`2026-12-12-connectors-asking-side-passages.md`, !79: a tool's passages
and their quote), all merged.

## Global Constraints

- **No customer names** anywhere in this repository or the chart's: code, comments, documents, test data, this plan,
  commit messages, branch names, merge request text. The progress hub's epic name is never copied into a file.
- **The repository's conventions** (`CONTRIBUTING.md`): Conventional Commits, every commit signed off (`git commit -s`),
  never "application", "app" or "turn"; a change to behaviour updates its page in `docs/` in the same merge request;
  the merge request bumps `version=` in `gradle.properties`. Java tests `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert`; Python `test_given_<state>_when_<action>_then_<outcome>` with `# Arrange`,
  `# Act`, `# Assert`; TypeScript `given_<state>_when_<action>_then_<outcome>`, as the UI's and the chat's tests are.
  The same logic over several inputs is one parameterized test. Comments say why.
- **The secret is typed once and never shown.** `client_secret` is write-only on every form, answer, stored definition,
  `toString()` and log line. It becomes a Secret owned by the airlock's resource, under the key `clientSecret`, and a
  sealed `credentials` row; only an admin reads it back, through `POST /v1/credentials/{secretRef}/reveal`, and every
  store, deletion, read and refused read is a `credential_events` row. No test, log, span, audit line, script output or
  merge request prints a token, a secret or a password.
- **The design's sentences, verbatim** (section 4.5), from `ConnectorRules` where the loaders share them, and without
  `spec.` in the backend's form:

  | Sentence | Where |
  |---|---|
  | `toolServers[<i>].url must be https, or http for a service inside the cluster` | the airlock's form (`ConnectorRules`) |
  | `toolServers[<i>].audience is required` | the airlock's form (`ConnectorRules`) |
  | `toolServers <id> is used by the connector <v>; take the version out first` | the airlock's save (Task 3) |
  | `connector.toolServer is required` | the version's form (`ConnectorRules`) |
  | `connector.toolServer <id> is no tool server of this airlock` | the version's form (`ConnectorRules`) |
  | `connector: a connector has no <field>` | the version's form (`ConnectorRules`) |
  | `tools: a connector lists at least one tool` | the version's form (`ConnectorRules`) |
  | `tools: <a>/<t> is a borrowed tool: a connector borrows nothing` | the version's form (`ConnectorRules`) |
  | `tools: <t> is lent by this airlock's lending (lending.to[<i>]); take it out of the lending first` | the version's save (`LendingChecks.droppedLentTools`) |

  plan Q's own sentences of `ConnectorRules` too (`toolServers[<i>].id is required`, `… is listed twice`,
  `toolServers[<i>].url is required`, `… must hold no user, no query and no fragment`, `toolServers[<i>].clientId must
  be a client id without spaces; leave it out for AIsolate's own`).
- **A connector is made in the AIsolate UI or through the API, never by a deploy.** A project's version that names a
  stored connector is refused, as one that names a stored gateway is.
- **A connector cannot be tried from the AIsolate UI** (section 8). No page offers a chat, a Try it, an endpoint to copy
  or a token for it, and no way around it is built.
- **The backend can lend from a connector** where it refuses a gateway, and checks the lent tools against the
  connector's `tools`. A connector is never a draft, never opened for building, and borrows nothing.
- **The one sentence of lending stays.** Whether a borrowed tool is lent, and whether its lender is a connector, are
  worked out from the lending side's rows (`LendingState`); the airlock a borrowed name names is never looked up.
- **The chat's line that every figure was checked against its source stays** (6.3, the design's call). The note beside
  the figure says what was not checked.
- **Two runtimes.** The one runtime change here (the answer document's evidence says `outside`, Tasks 9 and 10) is in
  both airlocks, pinned by `conformance/cases/lending/borrowing.json` that both runners read, Java written and reviewed
  first. A connector's own pod is the Java airlock's image alone and is not touched.
- **Three tool calls per exchange stay three.** Nothing here touches the asking side's loop; the run on a cluster asks a
  question that needs exactly three calls.
- **Upgrades are not a concern.** AIsolate has one install, which can be reset (Federico Cavalieri, 2026-12-05). The
  migrations keep the rows a running install holds valid and do nothing more for them.
- **Working.** The branch `feat/connectors-backend-ui` off `origin/main`, in this checkout, never a git worktree. Commit
  by path (`git commit -s <paths…>`); a shared file has one owner while tasks run side by side, and two Gradle test runs
  of one module never run at once. The suites run locally before a push. Merge requests merge one at a time with one live
  pipeline in the repository: look at the open merge requests and the running pipelines before pushing, and merge only
  when Federico Cavalieri asks (on this repository the merge API takes `auto_merge=true` only with `&sha=<head>`).
- **No new dependency.** Versions stay pinned.
- **Models.** Implementers run on Opus 5.5, on Sonnet 5.5 for a task marked *mechanical*; every reviewer on Opus 5.5,
  never the task's implementer, and is given the design's sections the task names and the diff, not the implementer's
  account; nothing on Haiku and nothing above Opus 5.5. A refused or rate-limited model is retried, never substituted.
  The review of the whole branch is the planning session's own (Task 18).

## Decisions this plan takes

The design calls its names, limits and parameters open to review, and marks some choices its own. **Every one is
kept.** Where the code gives a reason to read one in a particular way, the reading is below. Three are **to confirm at
approval**, with the release of Decision 14.

1. **Where a connector is decided in the backend.** The `connector` key of the version's form makes it a connector, as
   `gateway` makes a gateway, and a form with both is a connector alone (plan Q's Decision 1, kept for the form):
   `isConnector()` is the block's presence, `isGateway()` the gateway block's without a connector, `isChat()` neither.
   Each site that tests `isGateway` today, and what a connector is there:

   | Site | A connector |
   |---|---|
   | `VersionFormDTO.validate`, `withDefaultPrompt`, `toDefinitionJson` | the name and `tools`' name rules alone; no default prompt; `connector` left out of a definition that has none |
   | `AirlockService.validateVersion`, `unresolved`, `borrowingProblems` | `ConnectorRules.connectorProblems` with its airlock's tool servers; no code check; no model to resolve; borrows nothing |
   | `AirlockService.buildVersion` | `endpoint`, `main_llm` and `gateway_models` null |
   | `Documents.toAirlockVersion` | the `connector` block and `tools`; no stage, model, prompt, code, draft or gateway |
   | `LendingState`, `LendingChecks`, `LendingService` | may lend, as a chat version that is no draft; a candidate for a move |
   | `BuildRules.openProblems` | `opened: a connector cannot be opened for building` |
   | `Effective` | unchanged: a built version is never a connector |
   | `DeployService.save` | a stored connector named by a project: `version: <airlock>/<v> is a connector, which takes no code` |
   | `DocumentForms.scan` | unchanged: `spec.connector` and `spec.toolServers` are refused (plan Q) |
   | `DocumentForms.toAirlockForm`, `DeployService.changes` | the stored tool servers are kept |

2. **The form's words (the code's reason).** The design's sentences are the loader's, from `ConnectorRules`, so the
   form says `toolServers[0].audience is required` and `connector.toolServer is required` as the design's table writes
   them, while the API's body names the list `tool_servers` and the block's field `tool_server`. What only the backend
   checks of a row's credential reads in the API's words, as for a data source:
   `tool_servers[<i>].client_secret: required`, `…: required again with a new client_id`, `…: no cluster is configured
   to keep it in a Secret`, `tool_servers[<i>].secret_ref: not a Secret of this airlock`. The UI maps both to their
   fields (`FormProblems`' blocks for the loader's words).
3. **The secret.** The body's field is `client_secret`, write-only; the Secret's key is `clientSecret` (plan Q's
   Decision 3); its name `<space>-<airlock>-ts-<id>-<6 random>`, as the design's example `records-archive-ts-archive-k3x9pa`
   has it; its `credentials` row's `kind` is `ts`, which `V13` adds to the table's CHECK. A new tool server needs its
   secret; a saved one keeps its Secret until a typed secret replaces it. **The code's reason for one reading:** a data
   source's kept credential is asked again when its URL changes, since the URL is where the credential goes. A tool
   server's secret goes to the identity provider alone, never to the tool server's address, and it is the secret of
   the client `client_id` names. So it is asked again when `client_id` changes, and kept when `url` or `audience`
   changes (`SecretRow.boundTo()`).
4. **A blank `client_id` in the form is none,** as every blank text of a form is: the tool server's client is then
   AIsolate's own. Plan Q's sentence for a `clientId` written blank stays the loader's, for a document.
5. **A deploy writes no tool server** (plan Q's Decision 13, decided here). Section 4.1 has the secret typed once in the
   airlock's form, and a project file would have to carry it, or name a Secret, which the backend gives. So
   `spec.toolServers` in a project's Airlock stays refused, and every deploy keeps the stored tool servers and their
   Secrets. **To confirm at approval.**
6. **What the API carries.** On an airlock, `tool_servers`: each `{id, url, audience, client_id, secret_ref}`, with
   `client_secret` accepted and never answered; absent or null on a `PUT`, it is none, as `data_sources`, and dropping a
   tool server a connector names is refused (sentence 3). On a version's form, `connector: {tool_server}`. A connector's
   answer has `endpoint`, `main_llm` and `gateway_models` null.
7. **"Its state" (the code's reason).** A connector's page shows its tool server, its tools and its state (section 8).
   No page shows a version's state today, and a connector can be held back for what no save checks: a host the admin
   has not mapped (plan Q). So the single version's answer of a connector carries `cluster_status`: `{phase, problems}`
   as the controller wrote them on the AirlockVersion (`Pending`, `Ready` or `Invalid`, with its sentences), read with
   one `GET` the backend's Role already allows. It is null for any other version, in a list, without a cluster and
   when the read fails. The page adds whether its airlock lends from it, from the airlock it already reads. **To confirm
   at approval.**
8. **The marks are the lending side's.** `borrowed[].outside` on a version's answer and `tools[].outside` on the Build
   page's opened version are `true` when the airlock the name names lends that tool to this airlock now from a connector
   (`LendingState.connectorsLendingTo`), and `false` otherwise, a tool that is not lent included. For the Build page this
   tells a builder, in the positive alone, that a tool is lent now; it never says that one is not.
9. **The lending record's connectors.** A borrowing version's entry in the Lending section and its `borrower_version`
   row gain `connectors`: the lending airlocks, `{space, airlock}`, that lend that version a tool it lists now from a
   connector, the entry's own lender included when it is one, so that the row is the same at every lender. A change of
   them writes a new `borrower_version`, as a change of model does. `V14` adds the column; a row written before it reads
   `[]`.
10. **The answer document's evidence says `outside` (the code's reason).** Plan S left it to this plan "if the chat's
    note needs it on a reloaded conversation" (its Decision 8). It does: the chat rebuilds a kept answer from the answer
    document (`apps/chat/src/lib/history.ts`), whose evidence has no `outside`, so a reloaded answer over outside rows
    would show its figures without the note. `ChatAnswer.EvidenceSummary` gains `outside`, right after `data_source`, in
    both runtimes, so the JSON answer, OpenAI's `aisolate` member and a kept conversation carry it. **To confirm at
    approval.**
11. **The chat's note, its copy.** For a figure sourced from an outside evidence, its card ends with `The value is the
    outside tool server <id>'s: whom, when and unit were not checked.`; a computed figure with an outside operand, and a
    table of outside rows, end with `Its values are the outside tool server <id>'s: whom, when and unit were not
    checked.`; a quote of an outside passage reads `Quoted from the outside tool server <id>'s answer`, and its mismatch
    `These words aren't in the outside tool server <id>'s answer`. The figure's marker is named `Source <n>, from an
    outside tool server` to a screen reader. The source row says `<n> rows · outside tool server <id>` or `<n> passages
    · outside tool server <id>`. The care line is unchanged.
12. **The UI's words.** The tab is **Tool servers**; the third kind is **Connector**, "Offers the tools of one of this
    airlock's tool servers, for other airlocks to borrow. It runs no model and no code, and is never asked."; the mark is
    **outside tool server**, after the lending airlock's id; a connector's page says "A connector cannot be tried here:
    every request to its server carries a person, and this page holds an operator's sign-in. Lend a tool to an airlock
    of your own and ask there." Each component's task gives its other words.
13. **The run on a cluster** is a new script, `scripts/e2e-connector-answer.py`, on a kind cluster with the backend, as
    plan P's run was (the project memory's note on kind clusters): images built from the branch, this checkout's
    `crds/`, this machine's Ollama serving `granite4.1:8b`, which calls tools. The identity provider's steps and the fake
    tool server's deployment move from `scripts/e2e-connector.py` into a shared `scripts/connector_e2e.py`, as the
    lending runs share `scripts/lending_e2e.py`; the fake gains `UNMARKED`, the tools it lists without the read-only mark,
    for "a lost mark".
14. **The release.** This plan's merge request bumps `version=` to `0.1.67` and carries `docs/releases/0.1.67.md`, which
    covers everything since 0.1.59: the connectors (plans Q to U) and the fix for arguments nested deeper than the line.
    The tag `0.1.67` publishes public images and a GitHub release, so it is made only when Federico Cavalieri asks, and
    the chart's sync to it (`scripts/sync-app.sh` in `aisolate/charts/aisolate`) is then that repository's own merge
    request. The code needs no other chart change: the backend's Role already reads `airlockversions`, and the
    connector's values, Service and policy are plan Q's.
15. **New names:** `ToolServerFormDTO`, `tool_servers`, `client_secret`, `client_id`, the credential kind `ts`,
    `SecretRow.boundTo()` and `boundField()`, `VersionFormDTO.Connector` (`connector.tool_server`), `Documents.asWritten`,
    `AirlockVersion.ClusterStatus` (`cluster_status`), `AirlockVersion.Borrowed.outside`, `OpenedVersionDTO.Tool.outside`,
    `LendingState.Lent.kind`, `LendingState.connectorsLendingTo`, `LendingEvent.Connector` (`connectors`),
    `ClusterSyncService.statusOf`, `ChatAnswer.EvidenceSummary.outside`, migrations `V13__tool_server_credentials.sql`
    and `V14__lending_events_connectors.sql`, `scripts/e2e-connector-answer.py`, `scripts/connector_e2e.py`, the fake's
    `UNMARKED`.

## Questions at approval

1. Decisions 5, 7 and 10, and the release of Decision 14: the tag `0.1.67` and the chart's sync, made when you ask.
2. **The install for Task 17:** a kind cluster built on this machine with the backend (`headless: false`), as plan P's,
   not the demo, which has no Helm release and is shared.
3. **The execution method.**

**Answered at approval (Federico Cavalieri, 2026-12-12): "Approved, as recommended."** Decisions 5, 7 and 10 stand as
written; the release as Decision 14 has it, the tag and the chart's sync made when he asks; Task 17 on a kind cluster
built on this machine; executed subagent-driven.

## Review Focus

1. **A save from any of the airlock's tabs** (Overview's Edit, Models, Data sources, the Lending fields) sends the tool
   servers back, so it never drops one, never makes a new Secret and writes no credential event. Tests: Task 11
   (`scope.test.ts`, `given_an_airlock_with_tool_servers_when_any_part_is_saved_then_they_go_back_as_read`), Task 2
   (`givenTheRowsAsRead_whenTheAirlockIsSavedAgain_thenTheSecretStaysAndNoEventIsWritten`).
2. **A deploy of a project's Airlock into an airlock with tool servers** keeps them and their Secrets, and reports the
   airlock unchanged when nothing else differs. Test: Task 1
   (`givenAStoredToolServer_whenAProjectsAirlockIsDeployed_thenItIsKeptAndNothingChanges`).
3. **A save refused after the form passed,** with a typed secret (the lending check, sentence 3, a name taken): no
   Secret, no `credentials` row, no `stored` event. Test: Task 2
   (`givenATypedSecretAndASaveRefusedLate_whenSaved_thenNoSecretNoRowNoEvent`).
4. **A tool server renamed in the form** (the same address under another id) is a removal and an addition: the
   connector that named the old id refuses the save in sentence 3, and the new id asks for its secret. Tests: Task 3
   (`givenAConnectorsToolServerRenamed_whenTheAirlockIsSaved_thenSentenceThree`), Task 2
   (`givenANewIdForAKeptSecret_whenSaved_thenItsSecretIsRequired`).
5. **A lending version moved between a chat version and a connector.** Each borrower's tools flip their mark, the
   lending record writes `borrower_version` with the new `connectors` at every lender of that borrower, and a borrowed
   name never looks the lender up. Tests: Task 5 (`givenALendingMovedToAConnector_whenTheBorrowerIsRead_thenItsToolsAreOutside`),
   Task 6 (`givenALendingMovedToAConnector_whenReconciled_thenABorrowerVersionNamesItAtEveryLender`).

## File structure

`B/` is `apps/backend/src/main/java/com/reportix/aisolate/backend/`, `BT/` its tests'; `M/` is
`apps/backend/src/main/resources/db/migration/`; `A/` is `apps/airlock/src/main/java/com/reportix/aisolate/airlock/`,
`AT/` its tests'; `P/` is `apps/airlock-python/src/aisolate_airlock/`, `PT/` `apps/airlock-python/tests/`; `F/` is
`apps/frontend/src/`, `FA/` `apps/frontend/src/app/(app)/spaces/[space]/airlocks/[id]/`; `C/` is `apps/chat/src/`.

| Area | Files |
|---|---|
| Tool servers on the airlock | `B/domain/airlock/{ToolServerFormDTO (new),AirlockFormDTO,Airlock,Documents,SecretRow,DataSourceSecrets,AirlockRepository,AirlockService}.java`, `B/domain/deploy/{DocumentForms,DeployService}.java`, `M/V13__tool_server_credentials.sql` |
| A connector version | `B/domain/airlock/{VersionFormDTO,AirlockService,AirlockVersion,Documents}.java`, `B/domain/builder/BuildRules.java`, `B/domain/deploy/DeployService.java`, `B/infrastructure/cluster/ClusterSyncService.java` |
| Lending | `B/domain/lending/{LendingState,LendingChecks,LendingService,Borrowers,LendingRecord,LendingEvent,LendingEvents,LendingDTO}.java`, `B/domain/builder/{BuildService,OpenedVersionDTO}.java`, `M/V14__lending_events_connectors.sql` |
| The audit | `B/domain/audit/AuditExport.java` |
| The answer document | `A/domain/chat/ChatAnswer.java`, `P/exchange.py`, `conformance/cases/lending/borrowing.json` |
| The AIsolate UI | `F/lib/{types,scope,api,validate,version,audit}.ts`, `F/components/{ToolServerForm,ToolServerTable,ConnectorForm (new),GatewayForm,VersionTable,LendingFields,BorrowedTools,BuildEditor,LendingSection,AuditEvent}.tsx`, `F/components/parts/{ToolServersPage,ToolServerFormPage} (new)`, `FA/(airlock)/layout.tsx`, `FA/(airlock)/tool-servers/**` (new), `FA/versions/new/page.tsx`, `FA/versions/[version]/layout.tsx` |
| The chat | `C/lib/{types,events,history,provenance}.ts`, `C/components/FigureMark.tsx` |
| Pages | `docs/{connectors,documents,concepts,lending,security,verification,audit,install,configuration,api,build,observability,compliance}.md`, `docs/releases/0.1.67.md`, `CONTRIBUTING.md`, `conformance/README.md` |
| The run on a cluster | `scripts/e2e-connector-answer.py`, `scripts/connector_e2e.py`, `scripts/test_connector_e2e.py` (new), `scripts/e2e-connector.py`, `scripts/connector_tool_server.py` |

## Before Task 1

- [ ] `git fetch`; the branch `feat/connectors-backend-ui` is off `origin/main`; when `origin/main` moved, rebase onto
  it.
- [ ] `cm progress show`, then `cm progress task start <n>` before each task and `cm progress task done <n>` once it
  is reviewed and committed.
- [ ] The open merge requests of the repository are Renovate's (!37, !50, !58). When one merges first and touches a
  lock file this branch also touched, rebase and keep both.
- [ ] `docker compose -f docker/compose.yaml up -d` for the backend's and the UI's local runs; Testcontainers needs
  Docker.

---

### Task 1: An airlock's tool servers, in its form, its document and its answer *(guarantee: secrets: write-only)*

**Implementer:** Opus 5.5.

**Files:**
- Create: `B/domain/airlock/ToolServerFormDTO.java`, `BT/domain/airlock/ToolServerFormDTOTest.java`
- Modify: `B/domain/airlock/AirlockFormDTO.java`, `B/domain/airlock/Airlock.java`, `B/domain/airlock/Documents.java`,
  `B/domain/deploy/DocumentForms.java` (`toAirlockForm`), `B/domain/deploy/DeployService.java` (`changes`), every
  `new AirlockFormDTO(` of main and test code
- Test: `BT/domain/airlock/{AirlockFormDTOTest,AirlockJsonTest,DocumentsTest}.java`,
  `BT/domain/deploy/{DocumentFormsTest,DeployServiceTest}.java`

**Interfaces:**
- Produces:
  ```java
  @JsonIgnoreProperties(ignoreUnknown = true)
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record ToolServerFormDTO(
      String id, String url, String audience, String clientId, String secretRef,
      @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String clientSecret) {
    // compact: id, url, audience, secretRef stripped ("" for null); clientId stripped, blank -> null
    public AirlockDocument.ToolServer toToolServer();   // secretRef "" -> null
    @Override public String toString();                 // "ToolServerFormDTO" + its JSON: no secret
  }
  ```
  `AirlockFormDTO` gains a twelfth component `List<ToolServerFormDTO> toolServers` (JSON `tool_servers`), never null
  (`List.of()` for absent); `validate()` adds `ConnectorRules.toolServerProblems(rows as ToolServer)` verbatim.
  `Airlock.toolServers()` (`@JsonProperty`) answers the form's. `Documents.toAirlock` passes the ninth component of
  `AirlockDocument.Spec`: null when the airlock has none (no key, no new revision), else each row's `toToolServer()`.

- [ ] **Step 1: Write the failing tests.**
  - `ToolServerFormDTOTest.givenATypedSecret_whenSerialised_thenNoSecretAndNoClientSecretKey`: a row with
    `client_secret` `"s3cret-Value-7"`; `JsonMapper.writeValueAsString` and `toString()` hold neither
    `s3cret-Value-7` nor `client_secret`; a JSON body with `client_secret` reads it back into `clientSecret()`.
  - `…givenABlankClientId_whenRead_thenNone` (`""`, `"  "` → `clientId()` null); `…givenARow_whenAsDocument_thenTheFields`
    (`secretRef` `""` → null).
  - `AirlockFormDTOTest.givenToolServersWrittenWrong_whenValidated_thenTheLoadersSentences`, parameterized:
    `http://archive.internal.example/mcp` → `toolServers[0].url must be https, or http for a service inside the
    cluster`; audience blank → `toolServers[0].audience is required`; a second entry `archive` →
    `toolServers[1].id archive is listed twice`; `https://u:p4ss@archive.internal.example/mcp` →
    `toolServers[0].url must hold no user, no query and no fragment`, and no error holds `p4ss`;
    `http://archive.records.svc:8080/mcp` → none.
  - `AirlockJsonTest.givenAnAirlockWithATypedSecret_whenAnswered_thenTheRowWithoutTheSecret`: the airlock's answer JSON
    has `tool_servers[0]` = `{id, url, audience, client_id, secret_ref}` and no `client_secret`, nor the value.
  - `DocumentsTest.givenNoToolServer_whenRendered_thenNoToolServersKey` and
    `…givenOne_whenRendered_thenTheEntryWithoutAClientIdWhenNone`.
  - `DocumentFormsTest.givenAStoredToolServer_whenAProjectsAirlockIsDeployed_thenItIsKeptAndNothingChanges`: the form
    from `toAirlockForm(project, space, stored)` holds the stored row, `secret_ref` included, and
    `DeployService.changes(stored, form)` is false.
- [ ] **Step 2: Run them:** `./gradlew :apps:backend:test --tests '*ToolServerFormDTOTest' --tests '*AirlockFormDTOTest'
  --tests '*AirlockJsonTest' --tests '*DocumentsTest' --tests '*DocumentFormsTest'` → FAIL (no such record).
- [ ] **Step 3: Implement** the record, the component (`Airlock`'s `@JsonPropertyOrder` gains `tool_servers` after
  `data_sources`), the document's field, and the deploy's keeping: `toAirlockForm` returns the stored `toolServers()`,
  and `changes` compares them as they are (Task 2 makes it run `keepRefs` over them, as over the data sources).
- [ ] **Step 4: Run them** → PASS; then `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): an airlock's tool servers in its form, its document and its answer`.

### Task 2: The client's secret: sealed, in a Secret the airlock owns, read back and recorded *(guarantee: secrets)*

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Create: `M/V13__tool_server_credentials.sql`
- Modify: `B/domain/airlock/{SecretRow,DataSourceSecrets,ToolServerFormDTO,AirlockService,AirlockRepository}.java`
- Test: `BT/domain/airlock/DataSourceSecretsTest.java`, `BT/application/{ClusterSyncIntegrationTest,CredentialRevealIntegrationTest,AirlockIntegrationTest}.java`,
  `BT/domain/credential/CredentialRepositoryIntegrationTest.java`

**Interfaces:**
- Consumes: `ToolServerFormDTO`, `AirlockFormDTO.toolServers()` (Task 1).
- Produces: `ToolServerFormDTO implements SecretRow<ToolServerFormDTO>`: `bringsCredentials()` = a non-blank
  `clientSecret`; `secretData()` = `{"clientSecret": clientSecret}`; `listField()` `tool_servers`;
  `credentialField()` `client_secret`; `secretKind()` `ts`; `boundTo()` = `clientId` or `""`; `boundField()`
  `client_id`. `SecretRow` gains `default String boundTo() { return url(); }` and `default String boundField() {
  return "url"; }`, and `DataSourceSecrets.problems` says `required again with a new <boundField()>` when `boundTo()`
  changed, in place of its URL check, so data sources and models say what they say today. `static List<String>
  ToolServerFormDTO.credentialProblems(List<ToolServerFormDTO> rows)`: `tool_servers[<i>].client_secret: required` for a
  row with neither a typed secret nor a Secret name, run by `AirlockFormDTO.validate()`.
  `AirlockRepository.updateToolServers(String id, List<ToolServerFormDTO> rows)`, as `updateDataSources`.

**The migration, to the line:**

```sql
-- A tool server's client secret is a credential as a data source's login and a model's key are (docs/connectors.md).
ALTER TABLE credentials DROP CONSTRAINT credentials_kind_check;
ALTER TABLE credentials ADD CONSTRAINT credentials_kind_check CHECK (kind IN ('llm', 'ds', 'ts'));
```

(Check the constraint's name with `\d credentials` on the compose database before writing it.)

- [ ] **Step 1: Write the failing tests,** with a cluster (`ClusterSyncIntegrationTest`'s mock server) unless said:
  - `givenATypedClientSecret_whenTheAirlockIsSaved_thenASecretTheAirlockOwnsHoldsItAndTheRowIsSealed`: a developer of the
    space saves `archive` with one tool server and `client_secret` `S`; the Secret's name matches
    `<space>-<airlock>-ts-archive-[a-z0-9]{6}`, its one owner reference is the `Airlock` resource, its data is
    `{clientSecret: base64(S)}`; the answer's row names it as `secret_ref`; one `credentials` row of kind `ts`,
    `owner_kind` `airlock`, `item_id` `archive`, whose ciphertext does not contain `S`'s bytes; one `stored` event whose
    actor is the developer.
  - `givenTheRowsAsRead_whenTheAirlockIsSavedAgain_thenTheSecretStaysAndNoEventIsWritten` (Review Focus 1).
  - `givenANewUrlOrAudience_whenSavedWithoutTheSecret_thenItIsKept` and
    `givenANewClientId_whenSavedWithoutTheSecret_thenRequiredAgain` → 400 `tool_servers[0].client_secret: required again
    with a new client_id`.
  - `givenANewIdForAKeptSecret_whenSaved_thenItsSecretIsRequired` → `tool_servers[0].client_secret: required` (Review
    Focus 4).
  - `givenAReplacedSecret_whenSaved_thenTheOldSecretAndRowGoWithADeletedEvent`.
  - `givenATypedSecretAndASaveRefusedLate_whenSaved_thenNoSecretNoRowNoEvent`: the save refused by its lending check
    (Review Focus 3); no Secret was created, or the one created is deleted; no row; no `stored` event.
  - `givenAnotherOwnersSecretName_whenSent_thenRefused` → `tool_servers[0].secret_ref: not a Secret of this airlock`.
  - Without a cluster (`AirlockIntegrationTest`): `givenNoCluster_whenASecretIsTyped_thenRefused` →
    `tool_servers[0].client_secret: no cluster is configured to keep it in a Secret`.
  - `CredentialRevealIntegrationTest.givenAToolServersSecret_whenTheAdminReveals_thenClientSecretAndARevealedEvent`
    (`{"clientSecret": S}`, `Cache-Control: no-store`), `…whenADeveloperReveals_then403AndNothingRevealed`,
    `…givenAStaleLogin_whenRevealed_then403AndAReasonedRefusal` (`reveal_refused`, `stale_login`).
  - `…givenEveryPathOfTheSecret_whenRun_thenTheLogHoldsItNowhere` (`OutputCaptureExtension`): a save, a save the
    cluster refuses (the mock server answers 422 to the Secret's create), a reveal and a refused reveal; the captured
    output holds neither `S` nor its Base64.
  - `CredentialRepositoryIntegrationTest.givenKindTs_whenInserted_thenTaken` and `…givenAnotherKind_whenInserted_thenRefused`.
- [ ] **Step 2: Run them** (`./gradlew :apps:backend:test --tests '*ClusterSyncIntegrationTest' --tests
  '*CredentialRevealIntegrationTest' --tests '*AirlockIntegrationTest' --tests '*DataSourceSecretsTest' --tests
  '*CredentialRepositoryIntegrationTest'`) → FAIL.
- [ ] **Step 3: Implement.** `AirlockService.createAirlock` and `updateAirlock` run `keepRefs`, `secrets.problems` and
  `requireValid` over `toolServers` as over the models, `storeCredentials` stores them third
  (`airlocks.updateToolServers`), last of the save, after every refusal; `updateAirlock` publishes the replaced ones.
  `DeployService.changes` runs `keepRefs` over the tool servers too. `AirlockRepository.isSecretReferenced` adds
  `OR definition->'tool_servers' @> ?::jsonb` for airlocks, so the reveal finds the Secret. `V13` as above.
- [ ] **Step 4: Run them** → PASS; `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): a tool server's client secret is sealed, kept in a Secret the airlock owns and
  recorded`.

### Task 3: A connector in the version's form and through the API *(guarantee: admission: what a connector may be)*

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/airlock/{VersionFormDTO,AirlockService,Documents}.java`, `B/domain/builder/BuildRules.java`,
  `B/domain/deploy/DeployService.java`, every `new VersionFormDTO(` of main and test code (`DocumentForms.toForm`,
  `Effective` and the others pass `null`)
- Test: `BT/domain/airlock/{VersionFormDTOTest,DocumentsTest}.java`, `BT/domain/builder/BuildRulesTest.java`,
  `BT/application/{AirlockIntegrationTest,DeployIntegrationTest,BuildIntegrationTest}.java`

**Interfaces:**
- Consumes: `AirlockFormDTO.toolServers()` (Task 1).
- Produces:
  ```java
  // VersionFormDTO: an eleventh component, JSON "connector", null on any other version
  @JsonProperty("connector") Connector connector
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Connector(String toolServer) {}           // JSON {"tool_server": …}; stripped, "" for null
  @JsonIgnore public boolean isConnector();               // connector != null
  @JsonIgnore public boolean isGateway();                 // gateway != null && !isConnector()
  @JsonIgnore public boolean isChat();                    // neither

  // Documents: the form as the document it would write, every field it carries, for ConnectorRules
  public static AirlockVersionDocument asWritten(
      String airlockId, VersionFormDTO form, JarInspector.Contents jar);
  ```
  `asWritten` gives the document every field the form holds, as `ConnectorRules` reads a document: `llm` and `prompt`
  null when blank (a form cannot tell a prompt written blank), the handler and model lists as they are, `jar` from the
  code (`digest`, tool names, `documentLanguage`) when there is code, `gateway` and `connector` as given, no `draft`.
  `AirlockService.validateVersion` gives a connector `ConnectorRules.connectorProblems(Documents.asWritten(…),
  airlock's tool servers as documents)` and no code check, no `unresolved`; `VersionFormDTO.validate()` gives it the name
  rule and `Names.problems("name", tools)` alone. `Documents.toAirlockVersion` renders a connector's
  `AirlockVersionDocument.Spec` with `connector`, `tools` and `llms`, everything else null.

- [ ] **Step 1: Write the failing tests.**
  - `AirlockIntegrationTest.givenAConnectorForm_whenSaved_thenEachSentenceOfTheDesign`, parameterized over
    `POST …/versions` as a developer of the space, the airlock defining the tool server `archive`:

    | Form | Errors |
    |---|---|
    | `connector: {}` | `connector.toolServer is required` |
    | `connector: {tool_server: minutes}` | `connector.toolServer minutes is no tool server of this airlock` |
    | `llm: granite` | `connector: a connector has no llm` |
    | a `llms` row | `connector: a connector has no llms` |
    | `prompt: "Answer."` | `connector: a connector has no prompt` |
    | `context_preparators: [Prep]` | `connector: a connector has no preLLM` |
    | `verifiers: [Check]` | `connector: a connector has no postLLM` |
    | a `gateway` block | `connector: a connector has no gateway` |
    | `tools: []` | `tools: a connector lists at least one tool` |
    | `tools: [budget/read_budget]` | `tools: budget/read_budget is a borrowed tool: a connector borrows nothing` |
    | `tools: [search_minutes, search_minutes]` | the `tools:` sentence of a name listed twice, as for any version |

  - `…givenAConnector_whenSavedAndRead_thenTheBlockAndNoEndpointNoModel`: 201; the answer's `form.connector` is
    `{tool_server: archive}`, `form.prompt` `""`, `endpoint`, `main_llm` and `gateway_models` null, `borrowed` `[]`.
  - `…givenAConnectorsToolServerRenamed_whenTheAirlockIsSaved_thenSentenceThree`: the airlock's `PUT` without `archive`
    → 400 `toolServers archive is used by the connector v1; take the version out first`; with two connectors on it, one
    sentence each, in the order of the versions' names (Review Focus 4).
  - `…givenAVersionWithCode_whenMadeAConnector_thenItHasNoJar` → `connector: a connector has no jar`.
  - `DocumentsTest.givenAConnector_whenRendered_thenTheBlockAndTheToolsAlone`.
  - `BuildRulesTest.givenAConnector_whenOpened_thenRefused` → `opened: a connector cannot be opened for building`.
  - `DeployIntegrationTest.givenAStoredConnector_whenAProjectNamesIt_thenRefusedAndNothingSaved` → 400 `aisolate.yaml:
    AirlockVersion archive-v1: version: archive/v1 is a connector, which takes no code`.
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement.** Sentence 3 is `AirlockService.updateAirlock`'s, after the form's own errors and before any
  write: for each version of the airlock (read under its lock, as the versions' saves lock the airlock first) whose form
  is a connector naming an id the form no longer lists, `toolServers <id> is used by the connector <version>; take the
  version out first`. `withDefaultPrompt` leaves a connector's prompt blank; `toDefinitionJson` drops `connector` when
  null; `borrowingProblems` answers none for a connector. `buildVersion` gives a connector no endpoint and no model.
- [ ] **Step 4: Run them** → PASS; `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): a connector in the version's form and through the API`.

### Task 4: A connector lends *(guarantee: authorization: who lends what)*

**After:** Task 3

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/lending/{LendingState,LendingChecks,LendingService}.java`
- Test: `BT/domain/lending/{LendingStateIntegrationTest,LendingServiceTest}.java`,
  `BT/application/{LendingIntegrationTest,DeployIntegrationTest}.java`

**Interfaces:**
- Consumes: `VersionFormDTO.isConnector()`, `isChat()` (Task 3).
- Produces: `LendingState.Lent` gains a seventh component `String kind`, `"airlock"` for a chat version and
  `"connector"`, as `borrowed.json` names them (`Borrowed.AIRLOCK`, `Borrowed.CONNECTOR`); `canLend` is a version that
  runs a chat version or a connector and is no draft; `runsChat` stays chat versions alone (a connector borrows
  nothing); `LendingService`'s moves count a connector among the versions the block could move to, its schemas never
  compared (no code).

- [ ] **Step 1: Write the failing tests.**
  - `LendingIntegrationTest.givenAConnectorAsTheLendingVersion_whenTheAirlockIsSaved_thenItLends`: `archive`'s `PUT`
    with `lending: {version: v1, to: [{space: planning, airlock: workforce-cost, tools: [search_minutes]}]}` → 200; the
    lending endpoint lends; the record has one `lent`.
  - `…givenAToolTheConnectorDoesNotList_whenLent_thenRefused` → `lending.to[0].tools delete_minute is not a tool of
    version v1`.
  - `…givenALentToolDropped_whenTheConnectorIsSaved_thenSentenceNine` → `tools: search_minutes is lent by this airlock's
    lending (lending.to[0]); take it out of the lending first`.
  - `DeployIntegrationTest.givenAConnectorLendingIt_whenTheBorrowerDeploys_thenSavedAndBeforeTheLendingTheOneSentence`:
    before the lending, `spec.tools archive/search_minutes is not lent to this airlock`; after, saved; with a connector
    the ninth lending airlock of a version and `maxAirlocks` 8, the sentence of the limit.
  - `LendingStateIntegrationTest.givenEachKindOfLendingVersion_whenLent_thenItsKind` (a chat version `airlock`, a
    connector `connector`, a gateway and a draft lend nothing).
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them** → PASS; `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): a connector lends, its tools checked against its own`.

### Task 5: The marks of an outside tool on a version's borrowed tools and the Build page *(guarantee: a borrowed name is never looked up)*

**After:** Task 4

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/lending/LendingState.java`, `B/domain/airlock/{AirlockVersion,AirlockService}.java`,
  `B/domain/builder/{OpenedVersionDTO,BuildService}.java`
- Test: `BT/application/{LendingIntegrationTest,BuildIntegrationTest}.java`

**Interfaces:**
- Consumes: `LendingState.Lent.kind` (Task 4).
- Produces: `Set<String> LendingState.connectorsLendingTo(String borrowerSpace, String borrower)`: the ids of the
  lending airlocks whose entries for this borrower lend now from a connector, built from `lent()` alone.
  `AirlockVersion.Borrowed(String name, String airlock, boolean lent, boolean outside)`;
  `OpenedVersionDTO.Tool(String name, String description, String dataSource, String lender, boolean outside)`.

- [ ] **Step 1: Write the failing tests.**
  - `LendingIntegrationTest.givenToolsLentByAConnectorAChatVersionAndNoOne_whenTheBorrowerIsRead_thenOnlyTheConnectorsAreOutside`:
    `archive/search_minutes` (a connector lends it) `{lent: true, outside: true}`, `hr-contracts/read_headcount`
    `{lent: true, outside: false}`, `ghost/read` `{lent: false, outside: false}`; the answer is the same bytes whether an
    airlock `ghost` exists (a connector that lends nothing to this airlock) or not.
  - `…givenALendingMovedToAConnector_whenTheBorrowerIsRead_thenItsToolsAreOutside`, and back to a chat version, `false`
    (Review Focus 5).
  - `BuildIntegrationTest.givenAnOpenedVersionBorrowingFromAConnector_whenABuilderReadsIt_thenTheToolIsOutside`.
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement.** `AirlockService.lentTo`'s one read gains the connectors beside it; `BuildService` reads
  them once per opened version.
- [ ] **Step 4: Run them** → PASS; `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): a version's borrowed tools and the Build page mark an outside tool server's`.

### Task 6: The connectors a borrowing version reaches, in the lending record *(guarantee: the lending record)*

**After:** Task 4

**Implementer:** Opus 5.5.

**Files:**
- Create: `M/V14__lending_events_connectors.sql`
- Modify: `B/domain/lending/{LendingEvent,LendingEvents,LendingDTO,Borrowers,LendingRecord,LendingService}.java`
- Test: `BT/domain/lending/{LendingRecordIntegrationTest,LendingEventsIntegrationTest,LendingEventTest}.java`,
  `BT/application/LendingIntegrationTest.java`

**Interfaces:**
- Consumes: `LendingState.Lent.kind` (Task 4).
- Produces: `LendingEvent.Connector(String space, String airlock)`; `LendingEvent` gains `List<Connector> connectors`
  after `models` (null on every event but `borrower_version`); `LendingEvent.borrowerVersion(…, List<Model> models,
  List<Connector> connectors)`; `LendingDTO.BorrowingVersion(String version, List<Model> models, List<Connector>
  connectors)`; `Borrowers.of(Lent lent, List<Lent> all)`: each version as today, with the connectors among `all` that
  lend this borrower a tool the version lists, sorted by space then airlock.

**The migration, to the line:**

```sql
-- The connectors a borrowing version reaches, on its borrower_version rows (docs/lending.md, The lending record).
ALTER TABLE lending_events ADD COLUMN connectors jsonb;                         -- [{space, airlock}]
ALTER TABLE lending_events ADD CONSTRAINT lending_events_connectors_only_on_borrower_version
    CHECK (connectors IS NULL OR event = 'borrower_version');
```

- [ ] **Step 1: Write the failing tests.**
  - `LendingRecordIntegrationTest.givenABorrowerThatStartsBorrowingFromAConnector_whenReconciled_thenABorrowerVersionWithIt`:
    at `hr-contracts` (a chat lender of `workforce-cost`) one more `borrower_version` with `connectors:
    [{space: records, airlock: archive}]` and the same models.
  - `…givenALendingMovedToAConnector_whenReconciled_thenABorrowerVersionNamesItAtEveryLender` (Review Focus 5).
  - `…givenNothingChanged_whenReconciledAgain_thenNoRow`; `…givenARowWrittenBeforeTheColumn_whenRead_thenNoConnectors`
    (a row inserted with `connectors` null reads `[]` and writes no new row).
  - `LendingEventsIntegrationTest.givenConnectorsOnALentRow_whenInserted_thenRefusedByTheCheck`.
  - `LendingIntegrationTest.givenABorrowingVersion_whenTheLendingIsRead_thenItsConnectors` (`borrowers[0].versions[0]`
    has `connectors`); a developer of the lending space still reads `actor: null` on these rows.
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement.** `LendingRecord.difference` compares a version's `(models, connectors)` with what was written
  for it since its entry was last lent, as it compares models today; `LendingEvents` writes and reads the column, `null`
  read as `[]`.
- [ ] **Step 4: Run them** → PASS; `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): the lending record names the connectors a borrowing version reaches`.

### Task 7: A connector's state on its answer

**After:** Task 3

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/infrastructure/cluster/ClusterSyncService.java`, `B/domain/airlock/{AirlockVersion,AirlockService}.java`
- Test: `BT/infrastructure/cluster/ClusterSyncServiceTest.java`, `BT/application/AirlockIntegrationTest.java`

**Interfaces:**
- Consumes: `VersionFormDTO.isConnector()` (Task 3).
- Produces: `record AirlockVersion.ClusterStatus(String phase, List<String> problems)`; `AirlockVersion` gains a last
  component `ClusterStatus clusterStatus` (JSON `cluster_status`) and `withClusterStatus(ClusterStatus)`;
  `Optional<AirlockVersion.ClusterStatus> ClusterSyncService.statusOf(String name)`: one `GET` of the AirlockVersion of
  that `metadata.name`, its `status.phase` and `status.problems`; empty without a cluster, for an absent resource or no
  status, and when the read fails (logged as a warning naming the resource, never the answer's body).

- [ ] **Step 1: Write the failing tests.**
  - `ClusterSyncServiceTest.givenAVersionHeldBack_whenItsStatusIsRead_thenInvalidWithItsProblems` (the mock server
    holds `archive-v1` with `phase: Invalid`, one problem); `…givenNoSuchResource_whenRead_thenEmpty`;
    `…givenTheServerFails_whenRead_thenEmpty`.
  - `AirlockIntegrationTest.givenNoCluster_whenAConnectorIsRead_thenNoClusterStatus` and
    `…givenAChatVersion_whenRead_thenNoClusterStatus`.
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement.** `findVersion`, and the create and update answers of the AIsolate UI, add it for a
  connector alone, after their transaction, as `withBorrowedErrors` is added; a list's versions never read it.
- [ ] **Step 4: Run them** → PASS; `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): a connector's answer carries the state the controller reports`.

### Task 8: A connector's lines through the backend: the ingest, the openings, the export *(guarantee: the audit trail)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/audit/AuditExport.java`
- Test: `BT/application/{AuditIntegrationTest,OpeningReadIntegrationTest}.java`, `BT/domain/audit/AuditExportTest.java`
  (or the export's existing test class)

**Interfaces:**
- Consumes: the lines plans R, S and T write (`conformance/cases/audit/audit-event.schema.json`): a connector's
  `tool_call` and `refusal` lines with `borrower` and `tool_server`; an exchange line's entry with `lender.kind`
  `connector` and `passages`.

- [ ] **Step 1: Write the failing tests.**
  - `AuditIntegrationTest.givenAConnectorsCallAndRefusal_whenIngested_thenTakenChainedAndListed`: a sealed `tool_call`
    line (built with `SealedLines`, `tool_server` `archive`, the call's `passages` 2, `truncated` false,
    `description_hash`) and a `refusal` line, reason `client`, are each 201, verify as one chain, and are listed under the
    connector's airlock; the detail holds `tool_server` as written.
  - `OpeningReadIntegrationTest.givenAnOpeningOfTheConnectorsAirlock_whenItsCallIsRead_thenItsArgumentsAndNoneOfTheAskers`:
    the connector's team opens its call's arguments; an opening of the asking airlock does not open them, nor the
    connector's opening the asker's question.
  - `AuditExportTest.givenAConnectorsLines_whenExported_thenTheToolServerThePassagesAndTheLendersKind`: the export
    prints `Tool server: archive` beside `Borrower`, a call as `read_minute (2 passages)`, and an exchange's borrowed call
    as `archive/search_minutes (3 rows, lent by records/archive/v1, a connector)`.
- [ ] **Step 2: Run them** → the export's test FAILS; the ingest's and the opening's pass or fail. Each that fails is a
  defect of the backend fixed in this task, with the test that shows it.
- [ ] **Step 3: Implement** `AuditExport`: a `Tool server` field from the line's `tool_server` when it is text; a
  call's `passages` when it is an integer, in place of its rows; `, a connector` after a lender whose `kind` is
  `connector`.
- [ ] **Step 4: Run them** → PASS; `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat(backend): a connector's lines are exported with its tool server and passages`.

### Task 9: The answer document says which evidence is outside, Java *(guarantee: what the person is told)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `A/domain/chat/ChatAnswer.java`, `conformance/cases/lending/borrowing.json`, `docs/api.md` (the sentence "The
  answer document's `evidence` does not hold it" and the document's `evidence` fields)
- Test: `AT/domain/chat/ChatAnswerTest.java`, the Java conformance runner of `lending/borrowing.json`

**Interfaces:**
- Produces: `ChatAnswer.EvidenceSummary(String id, String source, String name, int rows, @JsonProperty("data_source")
  String dataSource, boolean outside)`, from the evidence event's `outside`.

- [ ] **Step 1: Write the failing cases and test.** In `borrowing.json`, `expect.document` on
  `a-connectors-rows` and `a-connectors-passages` with each connector evidence `"outside": true` right after
  `data_source`, and on `outside-is-false-for-the-rest` with every evidence `"outside": false`; every case whose
  `document` pins evidence gains the key. `ChatAnswerTest.givenAnOutsideEvidence_whenCollected_thenItsSummarySaysSo`.
- [ ] **Step 2: Run them:** `./gradlew :apps:airlock:test --tests '*ChatAnswerTest' --tests '*BorrowingConformance*'`
  → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them** → PASS; `./gradlew :apps:airlock:test` → PASS.
- [ ] **Step 5: Commit** `feat: the answer document says which evidence came from an outside tool server`.

### Task 10: The answer document says which evidence is outside, Python *(guarantee: as Task 9)*

**After:** Task 9

**Implementer:** Opus 5.5.

**Files:**
- Modify: `P/exchange.py` (`chat_answer`)
- Test: the Python conformance runner of `lending/borrowing.json`, `PT/test_chat.py`

- [ ] **Step 1: Run the Python runner** on Task 9's cases → FAIL on `document`.
- [ ] **Step 2: Implement** `"outside": event["outside"]` after `"data_source"`.
- [ ] **Step 3: Run** `./gradlew pythonTest` → PASS.
- [ ] **Step 4: Commit** `feat(python): the answer document says which evidence came from an outside tool server`.

### Task 11: The Tool servers tab *(guarantee: secrets: typed once, never shown)*

**After:** Task 1, Task 2

**Implementer:** Opus 5.5.

**Files:**
- Create: `F/components/ToolServerForm.tsx`, `F/components/ToolServerTable.tsx`,
  `F/components/parts/ToolServersPage.tsx`, `F/components/parts/ToolServerFormPage.tsx`,
  `FA/(airlock)/tool-servers/page.tsx`, `FA/(airlock)/tool-servers/new/page.tsx`,
  `FA/(airlock)/tool-servers/[tsId]/edit/page.tsx`, `F/components/__tests__/{ToolServerForm,ToolServerTable}.test.ts`
- Modify: `F/lib/{types,scope,api,validate}.ts`, `FA/(airlock)/layout.tsx` (a tab **Tool servers** after **Data
  sources**)
- Test: `F/lib/__tests__/{scope,api,validate}.test.ts`

**Interfaces:**
- Consumes: the airlock's `tool_servers` and `client_secret` (Tasks 1, 2).
- Produces:
  ```ts
  export type ToolServer = { id: string; url: string; audience: string; client_id: string | null; secret_ref: string };
  export type ToolServerInput = ToolServer & { client_secret?: string };
  // Airlock gains tool_servers: ToolServer[]; AirlockForm gains tool_servers: ToolServerInput[]
  // scope.ts: emptyAirlockForm() has tool_servers: []; RowOf gains tool_servers; Section gains "tool-servers"
  export function validateToolServers(rows: ToolServerInput[]): string[];   // validate.ts
  export const toolServerView: (row: ToolServer) => SecretViewProps;      // ToolServerTable.tsx
  ```
  `validateToolServers` says, before the backend, what the backend says: `toolServers[<i>].id is required`, `… is
  listed twice`, `toolServers[<i>].url is required`, `toolServers[<i>].url must be https, or http for a service inside
  the cluster`, `toolServers[<i>].audience is required`, `tool_servers[<i>].client_secret: required`.

**What the pages say.** The list's header: "Tool servers", "The outside tool servers this airlock's connectors offer
the tools of: the organisation's own servers of the Model Context Protocol. A secret is kept encrypted; an admin sees
it from View." Its table: Id, Address, Audience, Client (`AIsolate's own` for none), Secret (`Kept as a Secret` or
`none`), Actions; empty: "There are no tool servers yet." The form's fields: Id ("The name a connector gives it."),
Address ("https, or http for a service inside the cluster: a host that ends in .svc or .cluster.local."), Audience
("The audience the server's tokens name."), Client id, optional ("The identity provider's client that exchanges the
person's token. Leave it blank for AIsolate's own."), Client secret (`type="password"`, `autoComplete="new-password"`;
"That client's secret at the identity provider. Stored encrypted; an admin can see it from View.", or "Leave blank to
keep it." once kept). View: "View tool server", the four fields, and the key `clientSecret` as "Client secret".

- [ ] **Step 1: Write the failing tests.**
  - `scope.test.ts`: `given_an_airlock_with_tool_servers_when_any_part_is_saved_then_they_go_back_as_read` (writeOwner
    of the roles, the conversations and the lending each sends `tool_servers` as read, `secret_ref` and no
    `client_secret`).
  - `api.test.ts`: `given_a_typed_secret_when_sent_then_it_alone_and_no_secret_ref`,
    `given_no_typed_secret_when_sent_then_the_secret_ref`, `given_a_blank_client_id_when_sent_then_null`.
  - `validate.test.ts`: each sentence above, and none for `http://archive.records.svc:8080/mcp`.
  - `ToolServerForm.test.ts`: `given_a_refused_save_when_it_comes_back_then_the_typed_secret_is_gone`;
    `given_a_backend_sentence_when_shown_then_under_its_field` (`toolServers[0].audience is required` under Audience,
    `tool_servers[0].client_secret: required` under Client secret).
  - `ToolServerTable.test.ts`: `given_rows_when_shown_then_no_secret_and_the_kept_word`; View's keys are
    `[{name: "clientSecret", label: "Client secret"}]`.
- [ ] **Step 2: Run them:** `npm test -w apps/frontend` → FAIL.
- [ ] **Step 3: Implement,** the pages after the data sources' (`useScopeForm`, `RowFormPage`, `EditPanel`,
  `SecretView`), without the levels of `useCatalog`: a tool server is the airlock's alone.
- [ ] **Step 4: Run** `npm run lint && npm run format && npm test && npm run build` → PASS.
- [ ] **Step 5: Commit** `feat(ui): an airlock's Tool servers tab, the secret typed once and read back by an admin`.

### Task 12: A connector in the AIsolate UI: the third kind, its page and its Edit

**After:** Task 3, Task 7, Task 11

**Implementer:** Opus 5.5.

**Files:**
- Create: `F/components/ConnectorForm.tsx` (`ConnectorForm`, `ConnectorEdit`, `ConnectorView`),
  `F/components/__tests__/ConnectorForm.test.ts`
- Modify: `F/lib/{types,version}.ts`, `F/components/{GatewayForm,VersionTable,LendingFields}.tsx`,
  `FA/versions/new/page.tsx`, `FA/versions/[version]/layout.tsx`
- Test: `F/lib/__tests__/version.test.ts`, `F/components/__tests__/{GatewayForm,VersionTable,LendingFields}.test.ts`

**Interfaces:**
- Consumes: `connector` on the version's form and `cluster_status` on its answer (Tasks 3, 7); `Airlock.tool_servers`
  (Task 11).
- Produces: `VersionForm.connector: { tool_server: string } | null`; `AirlockVersion.endpoint: string | null`,
  `cluster_status: { phase: string; problems: string[] } | null`; in `version.ts`, `isConnector(v)`, `type
  ConnectorDraft = { name: string; description: string; tool_server: string; tools: string[] }`,
  `withConnector(form, draft)`, `validateConnector(draft)` (the backend's `connector.toolServer is required` and `tools:
  a connector lists at least one tool`); `emptyVersionForm()` has `connector: null`; `Kind` is `"chat" | "gateway" |
  "connector"`.

**What the pages say.** The kind's line: Decision 12. The new-version page's header for it: "A name, a description, one
of this airlock's tool servers and the tools it offers, by the server's names." The form: Name, Description, Tool server
(a choice among the airlock's; with none, "This airlock has no tool server: add one on its Tool servers tab."), Tools
(one per line; "The server's tools this version offers, by the names the server gives them. Only a tool the server marks
read-only is ever offered."). The connector's page, in place of the tabs: **Tool server** ("The outside server whose
tools it offers. Each request carries a token the identity provider exchanges for the person's.": Id, Address, Audience,
Client), **Tools** ("What it offers, by the server's names. A tool the server does not list, or lists without its
read-only mark, is not offered."), **State** ("What the controller reports, and whether its airlock lends from it.":
the phase and each problem, `unknown` when `cluster_status` is null; "Its airlock lends from this version", "Its airlock
lends from version <v>" or "Its airlock lends nothing"), and Decision 12's sentence on trying it. Its header has Edit
(description, tool server, tools) and neither Copy endpoint nor Open for building. In the versions table a connector's
Endpoint is `—` and its Model `tool server <id>`. These two are the uses of `endpoint` a connector meets: its page has no
Details tab, and the built versions' table never lists one. The Lending field offers a connector among the versions it
may name.

- [ ] **Step 1: Write the failing tests.**
  - `version.test.ts`: `given_a_connector_when_asked_then_it_is_one_and_no_gateway`; `withConnector` sets the block,
    name and description and keeps the rest; `validateConnector`'s two sentences.
  - `GatewayForm.test.ts`: the kind choice offers three, the third Connector with its line.
  - `ConnectorForm.test.ts`: `given_an_airlock_without_tool_servers_when_shown_then_where_to_add_one`;
    `given_a_connector_when_viewed_then_its_tool_server_tools_and_state_and_no_endpoint`;
    `given_no_cluster_status_when_viewed_then_unknown`; `given_the_airlocks_lending_when_viewed_then_whether_it_lends`.
  - `VersionTable.test.ts`: a connector's row reads `—` and `tool server archive`.
  - `LendingFields.test.ts`: `lendingVersionsOf` keeps a connector, with its tools, and still leaves a gateway and a
    draft out.
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the web workspace's checks → PASS.
- [ ] **Step 5: Commit** `feat(ui): a connector, the third kind of version, with its page`.

### Task 13: The marks on the Tools page, the Build page and the Lending section

**After:** Task 5, Task 6, Task 12

**Implementer:** Sonnet 5.5 *(mechanical: the same mark in three places)*.

**Files:**
- Modify: `F/lib/types.ts`, `F/components/{BorrowedTools,BuildEditor,LendingSection}.tsx`
- Test: `F/components/__tests__/{BorrowedTools,BuildEditor,LendingSection}.test.ts`

**Interfaces:**
- Consumes: `borrowed[].outside`, `tools[].outside` (Task 5); `connectors` on a borrowing version and on a
  `borrower_version` row (Task 6).

**What the pages say.** The Tools page's From cell: `archive` then, muted, ` (outside tool server)`. The Build page's
tool line: `lent by the airlock archive, an outside tool server`. The Lending section's versions table gains a column
**Connectors**: `records/archive, …` or, muted, `none`. A `borrower_version` row of the record ends, when it names any,
`, and borrows from the connector records/archive` (`the connectors records/archive and records/minutes` for two).

- [ ] **Step 1: Write the failing tests** (`given_a_tool_lent_by_a_connector_when_shown_then_marked`,
  `given_a_chat_lender_when_shown_then_not_marked`, `given_a_borrowing_version_with_connectors_when_shown_then_named`,
  `given_a_borrower_version_row_with_connectors_when_shown_then_its_sentence`).
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the web workspace's checks → PASS.
- [ ] **Step 5: Commit** `feat(ui): an outside tool server's mark on the Tools, Build and Lending pages`.

### Task 14: A connector's lines on the Audit page

**Implementer:** Sonnet 5.5 *(mechanical: fields the lines already carry)*.

**Files:**
- Modify: `F/lib/audit.ts`, `F/lib/types.ts` (`Lender`), `F/components/AuditEvent.tsx`
- Test: `F/lib/__tests__/audit.test.ts`, `F/components/__tests__/Audit.test.ts`

**Interfaces:**
- Consumes: the lines of plans R, S and T (`audit-event.schema.json`).
- Produces: `AuditTool` gains `passages?: number | null`, `truncated?: boolean | null`, `description_hash?: string |
  null`; `Lender` gains `kind?: "airlock" | "connector"`; `AuditLine` gains `tool_server?: string`;
  `TOOL_ERROR_LABELS` gains `exchange_refused` "token exchange refused", `exchange_unreachable` "identity provider
  unreachable", `server_unreachable` "tool server unreachable", `server_failed` "tool server failed", `server_error`
  "tool server answered an error", `unreadable` "answer unreadable", `too_large` "answer too large".

**What the page says.** A connector's line: **Tool server** `archive` after **Borrower**; a call's count as `3 rows` or
`2 passages`, `cut` when `truncated`; **Tool description hash** with the call's `description_hash`. An exchange line's
borrowed call lent by a connector: `lent by records/archive/v1, an outside tool server`.

- [ ] **Step 1: Write the failing tests** (a connector's `tool_call` and `refusal` lines from `audit.fixture.ts`, each
  word's label, an exchange line's passages entry and connector lender).
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the web workspace's checks → PASS.
- [ ] **Step 5: Commit** `feat(ui): a connector's lines on the Audit page`.

### Task 15: The chat's note beside an outside figure

**After:** Task 9

**Implementer:** Opus 5.5.

**Files:**
- Modify: `C/lib/{types,events,history,provenance}.ts`, `C/components/FigureMark.tsx`
- Test: `C/lib/__tests__/{provenance,events,history}.test.ts`, `C/components/__tests__/AssistantMessage.test.ts`

**Interfaces:**
- Consumes: `outside` and `data_source` on the evidence event (plans S, T); `outside` on the answer document's evidence
  (Task 9).
- Produces: `Evidence` gains `data_source?: string | null`, `outside?: boolean`; `Context` gains `outside: (evidence:
  string) => string | null` (the tool server's id of an outside evidence, else null); `figureCard`, `tableCard`,
  `quoteCard` and `sourceRows` say Decision 11's words.

- [ ] **Step 1: Write the failing tests.**
  - `provenance.test.ts`: `given_a_figure_of_outside_rows_when_carded_then_the_note`; `given_a_computed_figure_with_an_outside_operand_when_carded_then_the_note`;
    `given_a_table_of_outside_rows_when_carded_then_the_note`; `given_a_quote_of_outside_passages_when_carded_then_the_tool_servers_answer`;
    `given_a_governed_figure_when_carded_then_no_note`; `given_outside_rows_when_listed_then_the_tool_server` (the source
    row's detail).
  - `AssistantMessage.test.ts`: `given_an_answer_with_an_outside_figure_when_shown_then_every_figure_checked_stays`.
  - `events.test.ts`: an evidence event's `outside` and `data_source` are kept; `history.test.ts`: a kept answer's
    evidence `outside: true` gives the same note.
- [ ] **Step 2: Run them:** `npm test -w apps/chat` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the web workspace's checks → PASS.
- [ ] **Step 5: Commit** `feat(chat): an outside figure says what was not checked`.

### Task 16: The documentation

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12,
Task 13, Task 14, Task 15

**Implementer:** Sonnet 5.5 *(mechanical: pages)*. Read each page whole first; keep its voice; link with anchors that
exist; never "application", "app" or "turn".

**Files and what each gains** (section 14, and what earlier plans left "for a later release"):
- `docs/connectors.md`: the owning team in the AIsolate UI (the Tool servers tab, the secret typed once, View for an
  admin; a connector made on the new-version page or through the API; its page, its state; it cannot be tried there,
  Decision 12's sentence and how to try it instead); the borrowing team's marks (the Tools page, the Build page, the
  chat's note) and the lending record's `connectors`; the deploy writes no tool server (Decision 5).
- `docs/documents.md`: the backend's sentences 3 and 9; with a backend the save sets `secretRef` and writes the Secret;
  the "later release" sentences replaced.
- `docs/concepts.md`: the third kind of version in the AIsolate UI; **tool server**, **connector**, **outside tool**.
- `docs/lending.md`: the backend lends from a connector, its tools checked against the connector's; the Lending
  section's Connectors column and `borrower_version`'s `connectors`; the Tools page's mark.
- `docs/security.md`: the client's secret among the credentials (kind `ts`, its Secret, its record, its reveal); the
  backend reads a connector's status.
- `docs/verification.md`: the chat's note beside an outside figure and quote, the care line unchanged.
- `docs/audit.md`: the Audit page and the export show a connector's lines (tool server, passages, cut, the tool's
  hash, the words) and a lender's kind.
- `docs/install.md`: check the identity provider's steps and the outbound host are there (plan R); add the UI's part:
  where an admin types the secret.
- `docs/configuration.md`: check; add what changed for the backend (nothing new is configured: say where a tool server
  is set instead).
- `docs/api.md`: `tool_servers` on an airlock (write-only `client_secret`), `connector` on a version, a connector's
  answer (`endpoint` null, `cluster_status`), `borrowed[].outside`, the Build route's `tools[].outside`, the lending
  endpoints' `connectors`, the reveal of a tool server's secret (`clientSecret`), the deploy's refusal of a stored
  connector.
- `docs/build.md`: a borrowed tool's mark of an outside tool server.
- `docs/observability.md`: the trace page and the Audit page with a connector's lines.
- `docs/compliance.md`: a connector's rows in the controls it touches (the record, the credentials, what an outside
  tool is not checked for).
- `CONTRIBUTING.md`: **tool server** and **connector** in the vocabulary.

- [ ] **Step 1: Write the pages.**
- [ ] **Step 2: Check** every link: `grep -o '([a-z-]*\.md#[a-z0-9-]*)' docs/*.md` resolved against the headings; no
  sentence still says the AIsolate UI or the API "will" create a connector.
- [ ] **Step 3: Commit** `docs: tool servers and connectors in the AIsolate UI, the API and the lending record`.

### Task 17: The run on a cluster *(guarantee: the network paths and the record, on a cluster)*

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12,
Task 13, Task 14, Task 15

**Implementer:** Opus 5.5.

**Files:**
- Create: `scripts/e2e-connector-answer.py`, `scripts/connector_e2e.py`, `scripts/test_connector_e2e.py`
- Modify: `scripts/e2e-connector.py` (imports what moved; its `--help` and its steps unchanged),
  `scripts/connector_tool_server.py` (`UNMARKED`: comma-separated tool names it lists without `annotations`),
  `CONTRIBUTING.md` (a paragraph beside `e2e-connector.py`'s), `build.gradle.kts` or the `pythonTest` wiring, as
  `scripts/test_lending_e2e.py` is run

**Interfaces:**
- Consumes: the backend's API (Tasks 1 to 7), the answer document (Tasks 9, 10), `scripts/lending_e2e.py` (`Kube`,
  `Lendings`, `frames`, `cited`, `lending_failures`).
- Produces: `scripts/connector_e2e.py`: `Keycloak` (the identity provider's four steps) and the fake tool server's
  deployment and stdout reading, moved from `e2e-connector.py`, stdlib-only, its pure helpers tested.

**The install** (Decision 13): a kind cluster, its kindnet checked first to enforce NetworkPolicy; the images built from
the branch as `scripts/publish-images.sh` builds them and `kind load`ed; the chart's `main` installed as a Helm release
with the backend (`headless: false`), the fake's host mapped (`platform.egress.hosts`); this checkout's `crds/` applied
server-side; this machine's Ollama relayed onto the Docker bridge and named as the space's model `granite4.1:8b`; the
`company-hr` template deployed as `hr-contracts` (a chat lender) and the `company-planning` template's Python airlock as
the asker `workforce-cost` in `planning`, listing `read_budget`, `hr-contracts/read_contract_terms`,
`archive/search_minutes` and `archive/read_minute`. The recipe stays in the scratchpad; its outline goes into the merge
request.

**The run, one PASS or FAIL line a step,** every write through the backend's API as a developer makes it, the lines read
as the auditor:

1. **The fake and the identity provider:** the fake deployed with no `UNMARKED`; the four steps applied in the users
   realm (`connector_e2e.Keycloak`).
2. **The tool server and the connector, through the backend.** `records/archive`'s `PUT` with the tool server
   `archive` (its in-cluster `http://…svc:8080/mcp`, audience `archive-api`, `client_secret` the client's): the answer
   names a `secret_ref` and no secret; as the admin the reveal answers it, and the credential's events are `stored` then
   `revealed`. Three refusals, each its sentence: `toolServers[0].audience is required`, `connector.toolServer minutes
   is no tool server of this airlock`, and, once `v1` exists, the airlock's `PUT` without `archive` (sentence 3). The
   connector `v1` (`tool_server: archive`, tools `search_minutes`, `read_minute`) saved; its answer's `cluster_status`
   reaches `Ready` within five minutes.
3. **Lending.** `archive`'s `PUT` lends both tools to `planning/workforce-cost`; the asker's version answer says both
   `lent: true, outside: true`; `hr-contracts`' lending endpoint lists the asker's version with `connectors:
   [records/archive]`, and its record holds the `borrower_version` that names it.
4. **One answer.** The person asks a question that needs the budget, the meetings' decisions and the adopted minute's
   words, at most three times for the model's own choices (`lending_failures` ends the step at once on a lending
   failure). The `done` frame holds a sourced figure of `read_budget`'s evidence (`outside: false`), a sourced figure of
   `search_minutes`' (`outside: true`) and a `quoted` quote of `read_minute`'s passages; the JSON document of the same
   question names each evidence's `outside`. The asker's exchange line names each archive call's `lender` with `kind:
   connector`, `data_source: archive`, `rows` or `passages`, and a `rows_hash` that the connector's `tool_call` line of
   the trace holds too, with `borrower` and `tool_server: archive` and a `description_hash`; the fake saw only tokens
   whose `aud` is `archive-api` alone.
5. **A withdrawal.** `archive`'s `PUT` without the entry: a `withdrawn` row (`removed`); once the Secrets part and the
   kubelet had its time, an ask's exchange line has both archive tools in `unavailable`, `not_lent`, and no connector
   line holds its trace; the version answer says `lent: false, outside: false`. Lent again.
6. **A lost mark.** The fake restarted with `UNMARKED=read_minute`: an ask's exchange line has `archive/read_minute` in
   `unavailable`, `not_lent`, while `search_minutes` is offered. Restored.
7. **A stopped server.** The fake scaled to zero: an ask's exchange line has both archive tools in `unavailable`,
   `failed`, and no connector line holds its trace. Restored.
8. **Nothing printed.** The run's own output, the connector's log and the backend's log hold no token, no client
   secret, no Basic credentials and no lending secret (`connector_e2e`'s check, plan Q's step 12).

- [ ] **Step 1: Move** the shared parts into `connector_e2e.py`; `uv run scripts/e2e-connector.py --help` unchanged;
  `scripts/test_connector_e2e.py` passes under `./gradlew pythonTest`.
- [ ] **Step 2: Write** `UNMARKED` and the run; `uvx ruff@0.17.6 check scripts/` → clean.
- [ ] **Step 3: Commit** `test: a connector's answer end to end on an install with the backend`.
- [ ] **Step 4: Build the install** and **run it** with its setup and its clean-up → every line PASS; the lines go
  into the merge request. A failure is fixed on the branch, with a test where the fix is the code's, and the run made
  again whole.

### Task 18: The version, the release notes, the suites, the review of the whole branch and the merge request

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12,
Task 13, Task 14, Task 15, Task 16, Task 17

**Implementer:** this session.

**Files:**
- Create: `docs/releases/0.1.67.md` (highlights: tool servers and connectors, lent as an airlock lends, and what an
  outside tool is not checked for; the fix for arguments nested deeper than the line; the downloads table; the nine
  images; upgrading: the CRDs and the backend's migrations `V13`, `V14`, the install reset as Decision 14 has it; the
  documentation links pinned to `0.1.67`)
- Modify: `gradle.properties` (`version=0.1.67`)

- [ ] **Step 1: The suites:** `./gradlew spotlessCheck test pythonTest` and `npm run lint && npm run format && npm test
  && npm run build` → PASS.
- [ ] **Step 2: The review of the whole branch, this session's own:** every task marked *(guarantee: …)* again, against
  the sections of the design it implements; then section 12's promises this plan can keep, one by one (the backend's
  bullet: each sentence of 4.5, the secret's record, the marks on the version's page and in the lending record; the run
  on a cluster). Findings fixed in commits of their own.
- [ ] **Step 3: Commit** `chore: version 0.1.67, and its release notes`.
- [ ] **Step 4: The merge request,** once the open merge requests and the running pipelines allow one more pipeline:
  its text names the guarantees touched, the decisions confirmed at approval, Task 17's lines, and section 12's promises
  this plan keeps. Merge only when Federico Cavalieri asks.
- [ ] **Step 5: After the merge, on Federico Cavalieri's ask:** the tag `0.1.67`; the chart's merge request in
  `aisolate/charts/aisolate` that syncs it (`scripts/sync-app.sh 0.1.67`), merged when he asks.
- [ ] **Step 6: The epic's last part:** the demo's handoff for `deployments/hetzner`, as the claude-handoff skill's
  `reference/epics.md` says: what the product offers now, the release that holds it, and that the demo needs a small
  tool server beside the install, the identity provider's steps of section 4.4 in its realm, and a brainstorm of its
  own first. Then `cm progress show`, `cm progress audit`, and `cm handoff done H113 --outcome "…"` naming what was
  delivered and every merge request's full URL.

---

## Self-review

- **Coverage of the design.** 4.1: Tasks 1, 2 (the form, the secret, the Secret the airlock owns), Decision 5 (who
  writes it). 4.2: Task 3 (the form, the API, never a draft or opened, no deploy), Task 12 (the UI). 4.3: Task 4 (a
  connector lends, its tools checked, `maxAirlocks`). 4.5: Tasks 1 and 3 (every sentence, verbatim), Task 4 (sentence
  9). 6.3: Task 5 (Tools page, Build page), Task 6 (the lending record), Tasks 13 to 15 (the pages and the chat), the
  audit line's `kind` (plan S) on the Audit page (Task 14). 6.4: Task 5 (a builder sees the mark), drafts and verifiers
  unchanged. 8: Tasks 11, 12 (Edit page, new-version page, a connector's page, no Try it), Tasks 1, 3 (the API). 9: Task
  2 (a saved secret names a new Secret, which restarts the pod), Task 17 (the server stopped, the mark lost, the
  withdrawal). 12: Tasks 1 to 8 (the backend), Task 17 (the run). 13: unchanged settings, Decision 14. 14: Task 16 and
  the release notes (Task 18).
- **The handoff's points.** The secret typed once and never shown, on the record of credentials: Tasks 1, 2, 11. A
  connector made in the UI or the API, never a deploy: Tasks 3, 12. The backend lends from a connector and checks its
  tools: Task 4. A connector cannot be tried from the UI: Task 12 builds none. The chat's line stays: Task 15. The chart:
  Decision 14. The release: Task 18. The demo's handoff: Task 18.
- **Types.** `ToolServerFormDTO`, `VersionFormDTO.Connector`, `LendingState.Lent.kind`, `connectorsLendingTo`,
  `AirlockVersion.Borrowed.outside`, `OpenedVersionDTO.Tool.outside`, `LendingEvent.Connector`,
  `AirlockVersion.ClusterStatus`, `ChatAnswer.EvidenceSummary.outside` and the UI's `ToolServer`, `ConnectorDraft` are
  each named once, in the task that produces them, and consumed by name after it.
- **Review Focus.** 1: Tasks 2, 11. 2: Task 1. 3: Task 2. 4: Tasks 2, 3. 5: Tasks 5, 6.
- **Open at approval:** Decisions 5, 7 and 10, the release, the install, the execution method.
