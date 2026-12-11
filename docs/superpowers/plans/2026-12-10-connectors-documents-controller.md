# Connectors, Plan Q: The Documents and the Controller Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An Airlock's `spec.toolServers` and an AirlockVersion's `spec.connector` load in both loaders and the
resource definitions, and the controller renders a connector: one Java airlock pod that serves the lending port alone,
reaches its one tool server and the identity provider, holds the tool server's secret, lends as any lending version,
and is named `kind: connector` in every borrower's `borrowed.json`; an unmapped host, an unknown tool server or, on an
install without a backend, an absent Secret makes it `Invalid`.

**Architecture:** A connector is a third kind of version, decided once per component by the presence of its block, as
a gateway is: `AirlockVersionDocument.isConnector()` in Java, `Version.connector` in Python. Its rules are one function,
`ConnectorRules`, which the Java loader calls now and the backend will call in plan U; the Python loader is its twin,
pinned by two shared conformance files. The controller renders a connector from the Renderer's existing parts: the
airlock Deployment without models, data sources or an MCP server, the lending Secret and port of any lending version,
a Service and a policy of its own, and the tool server's fields in its env. Each borrowing pod learns the lender's kind
from `borrowed.json`, which the controller writes from the lending version's document and which both readers require.

**Tech Stack:** Java 25, Jackson 3, the Java Operator SDK 5.7.0 with the fabric8 client 8.0.0 and its CRD generator;
Spring Boot for the airlock and the backend; Python 3.13 with PyYAML; Helm for the chart, in its own repository; kind
for the cluster check.

**Spec:** `docs/superpowers/specs/2026-12-10-connectors-design.md`: sections 3, 4.1, 4.2, 4.3 (the controller's half),
4.5 (the loaders' sentences), 5.1, 9 (what the controller does on a change), 10, 13 and row Q of section 16. It reuses
`docs/superpowers/specs/2026-12-05-lending-tools-design.md` (sections 4 and 5.1) as built by
`docs/superpowers/plans/2026-12-05-lending-documents-controller.md`, and `docs/lending.md`. Plans R, S, T and U build on
this one.

## Global Constraints

- **No customer names** anywhere in this repository or the chart's: code, comments, documents, test data, this plan,
  commit messages, branch names, merge request text. The progress hub's epic name is never copied into a file.
- **The repository's conventions** (`CONTRIBUTING.md`): Conventional Commits, every commit signed off (`git commit -s`),
  never "application", "app" or "turn"; a change to behaviour updates its page in `docs/` in the same merge request;
  the merge request bumps `version=` in `gradle.properties`. Java tests `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert`; Python `test_given_<state>_when_<action>_then_<outcome>` with `# Arrange`,
  `# Act`, `# Assert`. The same logic over several inputs is one parameterized test. Comments say why.
- **Two runtimes.** Both loaders accept and refuse the same documents in the same words, and both `borrowed.json`
  readers read the same files: every rule is a case under `conformance/cases/` that both runners pass, and
  `conformance/README.md` describes each file. The Java side is written and reviewed first, the Python twin after. A
  connector's own pod is the Java airlock's image alone, as a gateway's is.
- **Names from the design, kept:** `spec.toolServers` with `id`, `url`, `audience`, `clientId` (optional), `secretRef`;
  `spec.connector` with `toolServer`; `platform.connectors.maxAnswerBytes`, default **262144**; the lending port
  **8082**; `kind` on each entry of `borrowed.json`, `airlock` or `connector`; the loaders' sentences of section 4.5,
  each with `spec.` in front, as lending's are.
- **Names this plan adds** (Decision 15): `ConnectorRules`; `AirlockVersionDocument.isConnector()` and `isChat()`;
  `AirlockDocument.servedTo(version)`; `Borrowed.AIRLOCK` and `Borrowed.CONNECTOR`; the Secret key `clientSecret`; the
  pod variables `AISOLATE_CONNECTOR_TOOL_SERVER`, `_URL`, `_AUDIENCE`, `_CLIENT_ID`, `_CLIENT_SECRET`,
  `_MAX_ANSWER_BYTES`; `scripts/e2e-connector.py`.
- **The secret reaches the connector's pod alone,** by `secretKeyRef` to the Secret its tool server names. No document
  holds it, no other pod's env names that Secret, and the controller never puts its value in a log, a status, an event
  or an exception's message.
- **A connector's pod reaches one outside host and the identity provider,** and no model, no data source, no MCP server
  and no lending airlock. Its Service names the lending port alone, and no Ingress routes to it.
- **`kind` in `borrowed.json` is the controller's word,** written from the lending version's document. A reader refuses
  a file whose entry has no `kind`, or another word, as it refuses any file that is not the controller's.
- **Three tool calls per exchange stay three.** Nothing here touches the asking side.
- **Upgrades are not a concern.** AIsolate has one install, which can be reset. Nothing carries an old install across.
- **Not in this plan:** what a connector's pod does at its lending entry beyond answering 404 (plan R: the exchange,
  the request to the server, the conversion, the lines, `docs/connectors.md`); the asking side, rows and passages
  (plans S and T); the backend's forms, its refusals of section 4.5, the secret's record, the AIsolate UI, the
  remaining pages and the end-to-end run (plan U); the demo (its own design, in `deployments/hetzner`). After this plan
  a connector lends nothing: its pod answers 404 to every request on its lending port.
- **Working.** The branch `feat/connectors-documents-controller` in this checkout, never a git worktree. The suites run
  locally before a push. Merge requests merge one at a time with one live pipeline in the repository: look at the open
  merge requests and the running pipelines before pushing, and merge only when Federico Cavalieri asks.
- **No new dependency.** Versions stay pinned.
- **Models.** Implementers run on Opus 5.5, on Sonnet 5.5 for a task marked *mechanical*; every reviewer on Opus 5.5,
  never the task's implementer, and is given the design's sections the task names and the diff, not the implementer's
  account; nothing on Haiku and nothing above Opus 5.5. A refused or rate-limited model is retried, never substituted.
  The review of the whole branch is the planning session's own (Task 15).

## Decisions this plan takes

The design calls its names, limits and parameters open to review, and marks some choices its own. **Every one is
kept**, with the readings below where the code gives a reason. Four are **to confirm at approval**.

1. **Where a connector is decided.** The `connector` key makes the version a connector, its block empty or null
   included, as the `gateway` key makes a gateway: Java's reader reads a null block as an empty one, Python tests the
   key. A version with both is judged as a connector alone: `spec.connector: a connector has no gateway`, and the
   gateway's rule does not run. Each site that tests `isGateway` today, and what a connector is there:

   | Site | A connector |
   |---|---|
   | `ConfigurationLoader.validateReferences`, `validateVersion`, `validateCode` | its own rule (`ConnectorRules`); no `spec.llm`, `spec.prompt` or code sentence; `BorrowedTool.problems` not run, since every `/` gets the connector's sentence |
   | `config.py` `_resolve`, `_gateway` | the same, in the same words |
   | `Configuration.gatewayLlmsOf` | unchanged (none); `toolServerOf` added |
   | `DiscoveredAirlock.of` | left out (Decision 6) |
   | `AirlockVersion` resource rules | `spec.llm` and `spec.prompt` not required; rules of its own (Task 6) |
   | `Release.lostLlms`, `checkVersion` | names no model; its tool server's host and `secretRef` checked; no backend needed |
   | `Lendings.lendingVersion` | may lend, as a chat version that is no draft |
   | `Releases.lendingOf` | lends as any lending version; borrows nothing |
   | `Renderer` (`Target`, `selectLlms`, `selectDataSources`, objects, env, ports, policy, Ingress) | Task 9 |
   | `AirlockDefinition.from` | no model, no data source, no borrowed tool, no conversation |
   | `AirlockAdmissionService` `Entrance.CHAT`, `Entrance.DOOR` | opens neither |
   | `AirlockAdmissionService.lender` | none, until plan R (Decision 5) |
   | `GatewayController.chatVersion` | no chat version: its OpenAI paths are 404 |
   | `GatewayAdmission` (`gateway() != null`) | unchanged: no gateway |
   | `ChatConfig.catalogOf` | no main model required, no model given |
   | `__main__.py` `version_of` (Python airlock) | refused at start, in the gateway's words |
   | Backend `VersionFormDTO`, `AirlockService`, `Documents`, `BuildRules` | unchanged: they read forms, which carry no connector until plan U |
   | Backend `DocumentForms.scan` | refused, as a gateway is (Task 11) |
   | Backend `AuditLine.isGateway` | not a version's kind (an event's name) |

2. **What the pods are served (the code's reason).** A version's revision hashes its Airlock, and a new revision
   restarts its pods. So `Renderer.selectServedDocuments` serves each version its Airlock through
   `AirlockDocument.servedTo(version)`: without `lending`, as today, and with the one tool server a connector names, or
   no `toolServers` key for any other version. A tool server added or changed restarts the connector that names it and
   no other version; a chat version beside a connector never learns the server's address; and the connector's own
   loader still finds the tool server its block names.
3. **What the pod is given.** The env holds `AISOLATE_CONNECTOR_TOOL_SERVER` (the id), `AISOLATE_CONNECTOR_URL`,
   `AISOLATE_CONNECTOR_AUDIENCE`, `AISOLATE_CONNECTOR_CLIENT_ID` (only when `clientId` is written),
   `AISOLATE_CONNECTOR_CLIENT_SECRET` (`secretKeyRef` to the Secret `secretRef` names, key `clientSecret`, not optional)
   and `AISOLATE_CONNECTOR_MAX_ANSWER_BYTES`, besides the lending files and the person's call limit
   (`AISOLATE_TOOLS_*`). Not `AISOLATE_TOOL_SERVER_*`: that already names the version's own MCP server. Without
   `clientId` the pod takes its own audience, `spring.security.oauth2.resourceserver.jwt.audiences` (`aisolate`): the
   default the design names is the audience every token for AIsolate carries, which the pod enforces and the
   controller does not know. Plan R binds these variables; until then the pod ignores them.
4. **The pod keeps the role label `airlock`,** as a gateway's does: a borrower's egress rule selects
   `aisolate.dev/role: airlock` and the lending version's label, and the chart's policies of the identity provider, the
   backend's ingest and the egress proxy already admit that role. Its own policy is what narrows it (Task 9).
5. **The pod lends nothing until plan R.** `AirlockAdmissionService.lender()` is the one served version when it is a
   chat version, as today, and none for a connector, so its lending port answers 404 to every request, a proven
   borrower's included. Plan R gives the connector an entry of its own; the airlock's lending entry relays to an MCP
   server, which a connector does not have. **To confirm at approval.**
6. **Discovery leaves a connector out,** and an airlock whose every version is a connector: discovery lists the
   endpoints a client may use, and a connector has none. An airlock with no version at all is listed as today. **To
   confirm at approval.**
7. **`kind` is required by both readers** and written for every entry, in the order
   `space, airlock, version, kind, url, secret, tools`. It is also written into each lending Secret's JSON
   (`lender.kind`), so that a lending version that changes kind, moved or edited in place, rewrites that Secret, whose
   event brings every borrower's pass back: the borrower's file follows within the kubelet's refresh.
8. **The address rule, to the character, in both languages.** First, a `url` holding `@`, `?` or `#` is refused as
   holding a user, a query or a fragment. Then it must match, whole,
   `^(https?)://([A-Za-z0-9.-]+)(:[0-9]{1,5})?(/[!-~]*)?$`, and with `http` its host, lower-cased in ASCII, must end
   in `.svc` or `.cluster.local`. The scheme is lower case; the path is printable ASCII without a space; an IPv6
   literal is refused (the egress map names hosts, and none so far is a literal). No sentence echoes a URL.
9. **The loader's sentences the design leaves to the plan**, each after `spec.`: `toolServers[<i>].id is required`;
   `toolServers[<i>].id <id>: ` and the data source id rule (an id ends up in names and lines, as a data source's
   does); `toolServers[<i>].id <id> is listed twice`; `toolServers[<i>].url is required`;
   `toolServers[<i>].url must hold no user, no query and no fragment`;
   `toolServers[<i>].clientId must be a client id without spaces; leave it out for AIsolate's own`. Sentences 3 and 9
   of section 4.5 are a save's and the backend's (plan U).
10. **`secretRef` is the controller's to require,** for the tool server a connector names, as a data source's is: the
    shared function stays usable by the airlock's form, where the backend sets the name. `AirlockVersion <v>:
    toolServers[<id>].secretRef is required`.
11. **An absent Secret, on an install without a backend** (design, 5.1). The version's pass reads the Secret by name
    (one GET, no cache, no watch) and, when it is absent or holds no non-empty `clientSecret`, holds the version back
    as `Invalid` with `AirlockVersion <v>: toolServers[<id>].secretRef: no Secret <name> with a clientSecret in the
    namespace` and asks to be run again in **30 seconds**, so a pipeline that applies the Secret after the version is
    seen without anything else changing. An install with a backend is not checked: the backend writes the Secret.
    **To confirm at approval.**
12. **A Secret changed in place** reaches the pod at its next restart, since `secretKeyRef` is read at start; naming
    another Secret restarts it at once (design, section 9, for a save: plan U names a new Secret for each secret typed).
13. **The deploy.** `spec.connector` in a project's version is refused for good, as `spec.gateway` is (design, 4.2):
    `spec.connector: a connector takes no code; create it in the AIsolate UI or through the API`. `spec.toolServers`
    in a project's Airlock is refused until plan U decides whether a deploy writes tool servers, which the design does
    not say: `spec.toolServers: a deploy does not write an airlock's tool servers`. **To confirm at approval.**
14. **The chart (the code's reason).** The design asks the chart for the connector's Service and NetworkPolicy; in
    this code the controller renders every version's, the connector's among them, and the chart's own policies already
    admit a pod of role `airlock` (Decision 4). The chart's merge request adds `platform.connectors.maxAnswerBytes` and
    hands it to the controller; the resource definitions reach the chart from the release's tag through
    `scripts/sync-app.sh`, as every change to them does.
15. **New names:** see Global Constraints. The resource rules' messages are Task 6's.
16. **Kept from the design though the code invites otherwise:** a connector's policy keeps the scraper's rule on the
    management port, as every pod's, for the metric plan R counts; its container still declares port 8080, where the
    process listens and which nothing reaches (no Service port, no Ingress, no policy rule, no open entrance).

## Questions at approval

1. Decisions 5, 6, 11 and 13.
2. **The chart's clone** (Task 13): `/home/federico/reportix/aisolate/charts/aisolate` was clean, on `main`, two
   commits behind `origin/main`, with no open merge request when this plan was written. Task 13 starts only on a clean,
   idle clone; otherwise it stops and asks.
3. **The execution method.**

## Review Focus

1. **A chat version beside a connector in one airlock** (the design allows it). Expected: the chat version is served
   its Airlock without `toolServers`, gets no connector variable and no egress to the server's host, keeps its
   revision when a tool server changes, and is listed by discovery while the connector is not. Tests: Task 9
   (`givenAnAirlockWithAChatVersionAndAConnector_…`, the `changes()` case), Task 3 (discovery).
2. **A tool server reached through the egress proxy,** not a mapped peer. Expected: the connector is valid, its policy
   has no peer for the host and keeps the proxy's rule. Tests: Task 8, Task 9.
3. **A lending version that becomes a connector,** by a move of `lending.version` or edited in place. Expected: each
   borrower's `borrowed.json` says `connector` after the next passes, and says `airlock` again when it changes back.
   Test: Task 10.
4. **Two connectors of one airlock on two tool servers.** Expected: each is served and given its own tool server
   alone, and a change to one restarts that one alone. Test: Task 9.
5. **A connector whose airlock is itself lent to.** Expected: the connector's `borrowed.json` is empty and its policy
   has no lending egress, while a chat version of the same airlock holds the lending. Test: Task 10.

## File structure

`L/` is `libs/config/src/main/java/com/reportix/aisolate/config/`, `LT/` its tests'
`libs/config/src/test/java/com/reportix/aisolate/config/`; `R/` is `libs/runtime-python/src/aisolate_runtime/`, `RT/`
`libs/runtime-python/tests/`; `C/` is `apps/controller/src/main/java/com/reportix/aisolate/controller/`, `CT/` its
tests'; `A/` is `apps/airlock/src/main/java/com/reportix/aisolate/airlock/`, `AT/` its tests'; `P/` is
`apps/airlock-python/src/aisolate_airlock/`, `PT/` `apps/airlock-python/tests/`; `B/` is
`apps/backend/src/main/java/com/reportix/aisolate/backend/`, `BT/` its tests'.

| Area | Files |
|---|---|
| The documents and the rules | `L/AirlockDocument.java`, `L/AirlockVersionDocument.java`, `L/ConnectorRules.java` (new), `L/ConfigurationLoader.java`, `L/Configuration.java`, `R/config.py` |
| Their cases | `conformance/cases/documents/tool-servers.json`, `connector.json` (new), their runners in `LT/conformance/` and `RT/conformance/` |
| A connector at the pods | `L/DiscoveredAirlock.java`, `A/domain/airlock/{AirlockDefinition,AirlockAdmissionService}.java`, `A/application/GatewayController.java`, `A/infrastructure/config/ChatConfig.java`, `P/__main__.py` |
| `kind` in `borrowed.json` | `L/Borrowed.java`, `R/borrowed.py`, `C/render/{LendingView,Renderer}.java`, `C/reconciler/Releases.java`, `conformance/cases/lending/{borrowed-file,borrowing}.json` |
| Settings and resource definitions | `C/render/ControllerProperties.java`, `C/api/v1/AirlockVersion.java`, `crds/*.yaml` (generated) |
| Which lendings hold | `C/release/Lendings.java`, `C/render/LendingSecrets.java` |
| The release's checks | `C/release/Release.java` |
| The render | `C/render/{Renderer,LendingView}.java`, `apps/controller/src/test/resources/{documents,expected}/` |
| A version's pass | `C/reconciler/Releases.java`, `C/reconciler/airlockversion/AirlockVersionReconciler.java` |
| The deploy | `B/domain/deploy/DocumentForms.java` |
| Pages | `docs/{documents,configuration,security,release,concepts,lending}.md`, `conformance/README.md`, `CONTRIBUTING.md` |
| Chart | `aisolate/charts/aisolate`: `chart/values.yaml`, `chart/templates/platform/controller/_settings.tpl`, `tests/chart/verify-render-invariants.sh`, `chart/README.md`, `chart/Chart.yaml`, the generated table, schema and expected results |
| Cluster check | `scripts/e2e-connector.py` (new) |

## Before Task 1

- [ ] `git fetch`; the branch is `feat/connectors-documents-controller` off `origin/main`; when `origin/main` moved,
  rebase onto it.
- [ ] `cm progress show`, then `cm progress task start <n>` before each task and `cm progress task done <n>` once it
  is reviewed and committed.
- [ ] The three open merge requests of the repository are Renovate's (!37, !50, !58). When one merges first and touches
  a lock file this branch also touched, rebase and keep both.
- [ ] Commit by path (`git commit -s <paths…>`), so that a commit holds its task's files alone.

---

### Task 1: The tool servers and the connector in the Java documents and loader *(guarantee: admission: what a connector may be, and where its server may be)*

**Implementer:** Opus 5.5.

**Files:**
- Create: `L/ConnectorRules.java`, `conformance/cases/documents/tool-servers.json`,
  `conformance/cases/documents/connector.json`, `LT/conformance/ToolServersConformanceTest.java`,
  `LT/conformance/ConnectorConformanceTest.java`
- Modify: `L/AirlockDocument.java`, `L/AirlockVersionDocument.java`, `L/ConfigurationLoader.java`,
  `L/Configuration.java`, `conformance/README.md` (two rows of the layout table and a section per file, as
  `documents/gateway.json` has)
- Test: also `LT/ConfigurationLoaderTest.java`, `LT/ConfigurationTest.java`

**Interfaces:**
- Produces, in `AirlockDocument`:
  - `record ToolServer(String id, String url, String audience, String clientId, String secretRef)`;
  - `Spec` gains a ninth component, `List<ToolServer> toolServers`, **null when absent** and then left out of the
    document (an empty list would be written and move every revision); the six-, seven- and eight-argument
    constructors stay, with `toolServers` null; `Spec.withoutLending()` keeps `toolServers`;
  - `List<ToolServer> toolServers()` on the document: the list, none when null; `ToolServer toolServer(String id)`:
    the entry of that id, or null.
- Produces, in `AirlockVersionDocument`:
  - `record Connector(String toolServer)`;
  - `Spec` gains a thirteenth component, `Connector connector`, null for any other version and then left out; the
    twelve-argument constructor stays;
  - `@JsonIgnore boolean isConnector()` (the block is there) and `@JsonIgnore boolean isChat()` (neither a gateway nor
    a connector).
- Produces `ConnectorRules`, whose sentences carry no `spec.` (the loader adds it, the form in plan U nothing):

```java
public final class ConnectorRules {
  /** An airlock's toolServers, each entry in order: id, url, audience, clientId. Empty for null. */
  public static List<String> toolServerProblems(List<AirlockDocument.ToolServer> toolServers);

  /**
   * A connector's block and the fields beside it.
   *
   * @param toolServers its airlock's; null when its airlock is unknown, which is told already, and
   *     then {@code connector.toolServer} is not looked up
   */
  public static List<String> connectorProblems(
      AirlockVersionDocument version, List<AirlockDocument.ToolServer> toolServers);
}
```

- Produces, in `Configuration`: `AirlockDocument.ToolServer toolServerOf(String versionName)`: the tool server of the
  version's airlock that its connector names; null for any other version.

**The sentences, to the line.** Each after `<file>: <Kind> <name>: spec.`. For an Airlock, per entry `i` in order:

| # | When | Sentence |
|---|---|---|
| 1 | `id` blank | `toolServers[<i>].id is required` |
| 2 | `id` not `Names.DATA_SOURCE_ID` | `toolServers[<i>].id <id>: 1 to 41 lowercase letters, digits, _ or -, starting with a letter or digit` |
| 3 | `id` taken by an earlier entry | `toolServers[<i>].id <id> is listed twice` |
| 4 | `url` blank | `toolServers[<i>].url is required` |
| 5 | `url` holds `@`, `?` or `#` | `toolServers[<i>].url must hold no user, no query and no fragment` |
| 6 | `url` fails the address rule (Decision 8) | `toolServers[<i>].url must be https, or http for a service inside the cluster` |
| 7 | `audience` blank | `toolServers[<i>].audience is required` |
| 8 | `clientId` written and blank, or holding `[ \t\n\x0B\f\r]` | `toolServers[<i>].clientId must be a client id without spaces; leave it out for AIsolate's own` |

1 to 3 are one chain (the first that holds), 4 to 6 another. For a version with a `connector` block, in order:

| # | When | Sentence |
|---|---|---|
| 9 | `toolServer` blank or absent (`connector:` with nothing under it and `{}` included) | `connector.toolServer is required` |
| 10 | its airlock's `toolServers` hold no entry of that id | `connector.toolServer <id> is no tool server of this airlock` |
| 11 | each of `llm` (written), `llms` (an entry), `prompt` (written, even blank), `preLLM` (a handler), `postLLM` (a handler), `jar`, `draft`, `gateway`, in this order | `connector: a connector has no <field>` |
| 12 | `tools` empty or absent | `tools: a connector lists at least one tool` |
| 13 | each distinct name with `/`, in list order | `tools: <name> is a borrowed tool: a connector borrows nothing` |

Still told for a connector: `spec.tools`' name rules (blank, a space, twice), each `spec.llms` entry's, `spec.draft.testers
is required` for a draft without its list, the identity sentences. Not told: `spec.llm is required`, `spec.prompt is
required`, `lists tools or handlers but has no jar`, `BorrowedTool.problems`, the gateway's rule.

- [ ] **Step 1: Write `conformance/cases/documents/tool-servers.json`.** Its `base`: a Global with the `granite`
  model, a Space `records` (`roles: [employee]`), an Airlock `archive` in it whose text ends after its `access`
  block, and a chat version `archive-v1` without code (`llm: granite`, a prompt), so the Python runner reads the
  Airlock through a version; `airlock` names the Airlock's file; a case's `toolServers` is the YAML appended to it,
  indentation included. `expect` is one of: `toolServers`, each entry `{id, url, audience, clientId, secretRef}` as
  read, `null` for a field left out, `[]` for none; `problems`, compared as a set; `refused: true`, each language's
  own parser's words. The description says that a scalar that is no string is not a case here (Java reads it as its
  text, Python refuses it), and that no sentence echoes a URL. Cases, by id:

  | Id | Expect |
  |---|---|
  | `absent`, `empty-list` | `[]` |
  | `one-server` (`archive`, `https://archive.internal.example/mcp`, `archive-api`, `aisolate`, `records-archive-ts-archive-k3x9pa`) | that entry |
  | `client-id-left-out`, `secret-ref-left-out` | that entry, the field `null` |
  | `two-servers-kept-in-order` | as written |
  | `http-to-a-svc-host` (`http://archive.records.svc:8080/mcp`), `http-to-a-cluster-local-host` (`http://archive.records.svc.cluster.local/mcp`), `http-to-an-upper-case-svc-host` (`http://Archive.Records.SVC/mcp`), `https-with-a-port-and-no-path` | loads |
  | `http-outside-the-cluster` (`http://archive.internal.example/mcp`), `http-to-a-host-named-svc` (`http://svc/mcp`), `another-scheme` (`ftp://…`), `upper-case-scheme` (`HTTPS://…`), `no-host` (`https:///mcp`), `an-ipv6-literal` (`https://[::1]/mcp`), `a-space-in-the-path`, `a-no-break-space-in-the-path`, `a-port-of-six-digits` | sentence 6 |
  | `a-user`, `a-user-and-password` (`https://u:p@archive.internal.example/mcp`), `a-query`, `a-fragment` | sentence 5, the password absent from the line |
  | `url-left-out`, `url-blank` | sentence 4 |
  | `audience-left-out`, `audience-blank` | sentence 7 |
  | `id-left-out`, `id-against-the-rule` (`Archive`), `id-twice` (the second entry) | sentences 1, 2, 3 |
  | `client-id-blank`, `client-id-with-a-space` | sentence 8 |
  | `several-problems`, `second-entry-named-by-its-index` | the lines, `[1]` in the second |
  | `tool-servers-an-object`, `entry-a-string`, `url-a-list`, `unknown-field-in-an-entry` (`token: x`), `the-secret-itself` (`clientSecret: x`), `tool-servers-twice`, `tool-servers-outside-the-spec` | `refused: true` |

- [ ] **Step 2: Write `conformance/cases/documents/connector.json`.** Its `base`: the Global, the Space, the Airlock
  `archive` with two tool servers (`archive`, `ledger`), and a version `archive-v1` whose text ends inside its `spec`
  after `version: v1`; a case's `fragment` is appended. `expect`: `connector` (`{"toolServer": …}` as read, `null`
  for a chat version) with `tools` as written; or `problems`; or `refused: true`. Cases:

  | Id | Fragment | Expect |
  |---|---|---|
  | `connector-of-archive` | `connector: {toolServer: archive}`, `tools: [search_minutes, read_minute]` | that block and those tools |
  | `in-block-style`, `as-the-backend-writes-it` (empty handler lists and `llms: []` beside) | | loads |
  | `chat-version` | `llm: granite`, `prompt: …` | `connector: null` |
  | `empty-block` (`{}`), `nothing-under-it` (`connector:`), `tool-server-blank` | | sentence 9 |
  | `unknown-tool-server` (`toolServer: minutes`) | | sentence 10 |
  | `beside-llm`, `beside-own-llms`, `beside-prompt`, `beside-an-empty-prompt`, `beside-a-context-preparator`, `beside-a-conversation-memory`, `beside-an-answer-verifier`, `beside-code`, `beside-draft`, `beside-a-gateway` | | sentence 11 for that field alone (the gateway's own sentences absent) |
  | `beside-an-empty-draft` (`draft: {}`) | | sentence 11 for `draft` and `spec.draft.testers is required` |
  | `beside-a-chat-version` (`llm`, `prompt`) | | the two lines, in order |
  | `no-tool` (`tools: []`), `tools-left-out` | | sentence 12 |
  | `a-borrowed-tool` (`[search_minutes, budget/read_budget]`), `a-malformed-slash-name` (`[a/b/c]`) | | sentence 13 alone for that name |
  | `a-tool-twice`, `a-tool-with-a-space` | | `spec.tools lists search_minutes twice`; `spec.tools "search minutes" has a space in it` |
  | `connector-a-string`, `connector-a-list`, `unknown-field-in-the-block` (`url: …`), `tool-server-a-list`, `connector-twice` | | `refused: true` |

- [ ] **Step 3: Write both Java runners,** modelled on `GatewayConformanceTest`:
  `givenAnAirlocksToolServers_whenLoaded_thenAsReadOrTheLoadersRefusal` (reads
  `configuration.airlocks().get("archive").spec().toolServers()` as JSON, null as `[]`) and
  `givenAVersionWithTheFragmentOfTheCase_whenLoaded_thenItsConnectorOrItsRefusal` (reads `spec().connector()` and
  `spec().tools()` of `archive-v1` as JSON).
- [ ] **Step 4: Add to `ConfigurationLoaderTest`:**
  `givenAnAirlockWithoutToolServers_whenWritten_thenItsCanonicalFormIsAsBeforeTheField` (no `toolServers` key; equal
  to the eight-argument constructor's), `givenAVersionWithoutAConnector_whenWritten_thenItsCanonicalFormIsAsBeforeTheField`,
  `givenAnAirlockWithToolServersAndALending_whenWithoutLending_thenItKeepsItsToolServers`. Add to `ConfigurationTest`:
  `givenAConnector_whenItsToolServerIsAsked_thenItsAirlocksEntryOfThatId`, and null for a chat version and a gateway.
- [ ] **Step 5: Run** `./gradlew :libs:config:test --tests '*ToolServersConformanceTest' --tests '*ConnectorConformanceTest' --tests '*ConfigurationLoaderTest' --tests '*ConfigurationTest'`
  → FAIL: the fields are unknown.
- [ ] **Step 6: Implement** the records, `ConnectorRules`, and in the loader: a null `connector` read as an empty
  block (as `gateway` is, `Documents.read`); `validateToolServers(airlock, where)` after `validateLending`;
  `validateVersion` skips the `llm` and `prompt` sentences for a connector and skips `BorrowedTool.problems` for it;
  `validateReferences` judges a connector by `ConnectorRules.connectorProblems` and `continue`s, before the gateway's
  branch. The address rule's pattern is a constant of `ConnectorRules`, compiled once. `Connector` has one component:
  when the reader takes `connector: archive` for `Connector("archive")` (the `connector-a-string` case shows it), its
  constructor is marked `@JsonCreator(mode = JsonCreator.Mode.PROPERTIES)`, so a bare string is refused as Python
  refuses it.
- [ ] **Step 7: Run** the command of Step 5, then `./gradlew :libs:config:test` → PASS.
- [ ] **Step 8: Commit** `feat: an airlock's tool servers and a connector's block, in the documents and the Java loader`.

### Task 2: The same in the Python loader, and the Python airlock refuses a connector *(guarantee: admission)*

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Modify: `R/config.py`, `P/__main__.py`
- Create: `RT/conformance/test_tool_servers.py`, `RT/conformance/test_connector.py`
- Test: also `PT/test_main.py`

**Interfaces:**
- Consumes: the two case files of Task 1, whose words the Python loader matches.
- Produces, in `config.py`: frozen `ToolServer(id, url, audience, client_id, secret_ref)` and `Connector(tool_server)`;
  `Version.connector: Connector | None = None`; `Version.tool_servers: tuple[ToolServer, ...] = ()`, its airlock's as
  written; the schema entries `"toolServers": [{"id": str, "url": str, "audience": str, "clientId": str,
  "secretRef": str}]` (Airlock) and `"connector": {"toolServer": str}` (AirlockVersion); `_tool_server_problems(entries)`
  and `_connector(spec, tools, handlers, tool_server_ids, where, problems) -> Connector | None`, the twins of
  `ConnectorRules`, with Java's blank (`_blank_as_java`) and Java's space class, the address rule's pattern taken whole
  (`fullmatch`) and its host lower-cased in ASCII.
- Produces, in `__main__.py`: `version_of` raises `ValueError("AISOLATE_VERSION names a connector, which runs on the
  Java airlock's image")`, after the gateway's check.

- [ ] **Step 1: Write both runners,** modelled on `test_gateway.py`:
  `test_given_an_airlocks_tool_servers_when_loaded_then_as_read_or_the_loaders_refusal_as_java` (reads
  `config.load(tmp_path, None).version("archive", "v1").tool_servers`) and
  `test_given_a_version_with_the_fragment_of_the_case_when_loaded_then_its_connector_or_its_refusal_as_java`.
- [ ] **Step 2: Write** `test_given_a_connector_version_when_the_pod_starts_then_it_exits_1` in `PT/test_main.py`,
  modelled on the gateway's test there, from `connector.json`'s `connector-of-archive`: exit code 1 and
  `ERROR aisolate_airlock: the airlock cannot start: AISOLATE_VERSION names a connector, which runs on the Java
  airlock's image` on stdout.
- [ ] **Step 3: Run** `uv run --directory libs/runtime-python pytest tests/conformance/test_tool_servers.py tests/conformance/test_connector.py`
  and `uv run --directory apps/airlock-python pytest tests/test_main.py` → FAIL.
- [ ] **Step 4: Implement.** In `_resolve`: the Airlock loop adds `_tool_server_problems`; the version loop decides
  `"connector" in spec` first, skips the `spec.prompt`, `spec.llm`, code and `_borrowed_tool_problems` sentences for a
  connector, and runs `_gateway` only for a version that is no connector.
- [ ] **Step 5: Run** the commands of Step 3, then `./gradlew pythonTest` → PASS.
- [ ] **Step 6: Commit** `feat: tool servers and connectors in the Python loader, and the Python airlock refuses a connector`.

### Task 3: A connector at the Java airlock: discovery, its start, its entrances *(guarantee: admission: a connector is never asked)*

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Modify: `L/DiscoveredAirlock.java` (`of`), `A/domain/airlock/AirlockDefinition.java`,
  `A/domain/airlock/AirlockAdmissionService.java` (`Entrance.CHAT.opens`, `Entrance.DOOR.opens`, `lender`),
  `A/application/GatewayController.java` (`chatVersion`), `A/infrastructure/config/ChatConfig.java` (`catalogOf`)
- Create: `apps/airlock/src/test/resources/documents-connector/{space,airlocks,airlock-versions}.yaml`,
  `AT/application/ConnectorPodIntegrationTest.java`
- Test: also `LT/ConfigurationLoaderTest.java`, `AT/domain/airlock/AirlockDefinitionTest.java`,
  `AT/domain/airlock/AirlockAdmissionServiceTest.java`, `AT/infrastructure/config/LlmCatalogTest.java`

**Interfaces:**
- Consumes: `AirlockVersionDocument.isConnector()`, `isChat()`, `Connector` (Task 1).
- Produces: `AirlockDefinition` gains a last component, `AirlockVersionDocument.Connector connector`, null for a chat
  version and a gateway, and `boolean chat()` (both null). `from` maps a connector with `model` null, `borrowed`,
  `dataSources` none, `keepsConversations` false, `tools` its listed tools.

**What changes, to the line.**
1. `Entrance.CHAT.opens` and `Entrance.DOOR.opens` test `airlock.chat()`, the door also its tool callers: a
   connector's chat, history and door are 404, whatever its airlock names.
2. `lender()` is the served version when the pod serves one and it is `chat()`; none otherwise (Decision 5).
3. `GatewayController.chatVersion` tests `found.chat()`: a connector's OpenAI paths go to the gateway's admission,
   which finds no gateway and answers 404.
4. `catalogOf`: a main model is required when the pod serves one version and it is a chat version, or several; a
   gateway's models must be there, as today; a connector needs none.
5. `DiscoveredAirlock.of` lists no connector, and no airlock that has versions and only connectors (Decision 6).

- [ ] **Step 1: Write the tests.**
  - `ConfigurationLoaderTest`: `givenAnAirlockWithAChatVersionAndAConnector_whenDiscovered_thenTheChatVersionAloneIsListed`;
    `givenAnAirlockWhoseOnlyVersionIsAConnector_whenDiscovered_thenTheAirlockIsNotListed`;
    `givenAnAirlockWithoutAVersion_whenDiscovered_thenItIsListedWithNone`.
  - `AirlockDefinitionTest.givenAConnector_whenMapped_thenNoModelDataSourceBorrowedToolOrConversationAndItsBlock`.
  - `AirlockAdmissionServiceTest`: a parameterized `givenAConnector_whenItsChatItsHistoryOrItsDoorIsAsked_then404`,
    its airlock naming tool callers; `givenAPodServingAConnector_whenItsLenderIsAsked_thenNone`.
  - `LlmCatalogTest.givenAPodServingAConnector_whenItsCatalogIsRead_thenNoMainModelIsRequiredAndNoneGiven`.
  - `ConnectorPodIntegrationTest` (`@SpringBootTest`, random port, as `GatewayAdmissionIntegrationTest` starts a
    pod): documents `documents-connector` (the Space `records`, the Airlock `archive` with the tool server `archive`,
    `toolCallers: [agents]`, lending `v1` to `planning/workforce-cost`; the version `archive-v1` with
    `connector: {toolServer: archive}`, `tools: [search_minutes]`); a lending directory with a `lent.json` holding the
    SHA-256 of a known secret for `workforce-cost` and `borrowed.json` `{"from":[]}`, set as
    `LendingEntryIntegrationTest` sets it; the connector's variables of Decision 3, `AISOLATE_CONNECTOR_CLIENT_SECRET`
    a recognisable text; no model variable; no ingest (stdout). Tests:
    `givenAConnectorsPod_whenStarted_thenReadyWithoutAModel` (readiness on the management port);
    `givenAConnectorsPod_whenAPersonAsksItsChatOrReadsItsHistory_then404` (a Keycloak token of a person with
    `employee`); `givenAConnectorsPod_whenItsDoorIsCalledByAToolCaller_then404`;
    `givenAConnectorsPod_whenItsOpenAiPathsAreCalled_then404`;
    a parameterized `givenAConnectorsPod_whenItsLendingPortIsCalled_then404AndNoLine` over no secret, a changed one and
    the right one (Decision 5);
    `givenAConnectorsPod_whenStartedAndCalled_thenNoOutputHoldsTheClientSecret` (the whole captured output).
- [ ] **Step 2: Run** `./gradlew :libs:config:test --tests '*ConfigurationLoaderTest' :apps:airlock:test --tests '*AirlockDefinitionTest' --tests '*AirlockAdmissionServiceTest' --tests '*LlmCatalogTest' --tests '*ConnectorPodIntegrationTest'`
  → FAIL (the pod refuses to start without a main model).
- [ ] **Step 3: Implement** the five changes.
- [ ] **Step 4: Run** `./gradlew :libs:config:test :apps:airlock:test` → PASS.
- [ ] **Step 5: Commit** `feat: the Java airlock starts for a connector, and opens it to no chat, door or discovery`.

### Task 4: `kind` on each lending of `borrowed.json`: the controller writes it, the Java reader requires it *(guarantee: the controller's word on what a lender is)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `L/Borrowed.java`, `C/render/LendingView.java`, `C/render/Renderer.java` (`buildLendingSecret`),
  `C/reconciler/Releases.java` (`lendingOf`), `conformance/cases/lending/borrowed-file.json` (its description, its
  `file`, every case's text and `expect`), `conformance/cases/lending/borrowing.json` (its `borrowed` text),
  `conformance/README.md`, `LT/conformance/BorrowedFileConformanceTest.java`, and every Java fixture that builds a
  `Borrowed.Entry` or a `LendingView.Borrowed` or writes a `borrowed.json`
  (`git grep -n -E 'Borrowed\.Entry\(|new Entry\(|LendingView\.Borrowed\(' -- apps libs` and the JSON texts:
  `AT/infrastructure/lending/HttpLendersTest.java`, `AT/support/FakeLenders.java`, `LT/BorrowedTest.java`,
  `CT/render/RendererTest.java`, `CT/reconciler/LendingReconcileTest.java`, among others)
- Test: also `CT/render/LendingViewTest.java`

**Interfaces:**
- Produces: `Borrowed.AIRLOCK = "airlock"`, `Borrowed.CONNECTOR = "connector"`; `Entry(String space, String airlock,
  String version, String kind, String url, String secret, List<String> tools)`, `kind` never null, in `toString`;
  `boolean connector()`. Plans S and T read `kind` here and nowhere else.
- Produces: `LendingView.Borrowed(String space, String airlock, String version, String kind, String secret,
  List<String> tools)`, `kind` in its `toString`. `Renderer.buildLendingSecret` writes each entry as
  `{"space","airlock","version","kind","url","secret","tools"}`. `Releases.lendingOf` passes `Borrowed.AIRLOCK`, the
  one kind that can lend until Task 7; Task 10 takes it from the lending.

**The rule, to the line.** An entry is the controller's only when its `kind` is a JSON string equal to `airlock` or
`connector`, exactly; otherwise the whole file is `NOTHING`, as for any other field. The member is required: a file
written before it lends nothing.

- [ ] **Step 1: Rewrite the case file.** The controller's `file` gains `"kind":"airlock"` after each `version`; every
  case's text likewise, and each expected entry gains `kind`. New cases: `kind-connector` (one entry `connector`) →
  read with it; `kind-left-out`, `kind-another-word` (`gateway`), `kind-upper-case` (`Connector`), `kind-a-number`,
  `kind-null`, `kind-an-array` → `[]`; `one-entry-without-kind-beside-a-whole-one` → `[]`.
  `borrowing.json`'s `borrowed` gains `"kind":"airlock"` on both entries.
- [ ] **Step 2: Extend the runner** to compare `kind`; add `BorrowedTest.givenAnEntryOfEachKind_whenParsed_thenConnectorTellsThem`,
  `BorrowedTest.givenAnEntry_whenPrinted_thenItsKindAndNoSecret` and
  `LendingViewTest.givenABorrowed_whenPrinted_thenItsKindAndNoSecret`; in `RendererTest`, the expected text of every
  `borrowed.json` gains `kind`, and the test that reads the rendered file with `Borrowed.parse` reads `kind` back.
- [ ] **Step 3: Run** `./gradlew :libs:config:test --tests '*BorrowedFileConformanceTest' --tests '*BorrowedTest' :apps:controller:test --tests '*RendererTest' --tests '*LendingViewTest'` → FAIL.
- [ ] **Step 4: Implement,** and give `kind` to every Java fixture.
- [ ] **Step 5: Run** `./gradlew :libs:config:test :apps:airlock:test :apps:controller:test` → PASS. The Python runner
  of `borrowed-file.json` fails until Task 5; nothing is pushed in between.
- [ ] **Step 6: Commit** `feat: each lending in borrowed.json names its lender's kind, which the Java reader requires`.

### Task 5: `kind` on each lending of `borrowed.json`: the Python reader *(guarantee: the controller's word on what a lender is)*

**After:** Task 4

**Implementer:** Opus 5.5.

**Files:**
- Modify: `R/borrowed.py`, `RT/conformance/test_borrowed_file.py`, `RT/test_borrowed.py`, and every Python fixture that
  builds a `borrowed.Entry` or writes a `borrowed.json` (`PT/support.py`, `PT/test_lenders.py`,
  `PT/test_borrowing_pod.py`, `PT/test_main.py`, `PT/test_audit_sink.py`, among others)

**Interfaces:**
- Produces: `borrowed.AIRLOCK`, `borrowed.CONNECTOR`; `Entry.kind: str` after `version`; the property `connector`.

- [ ] **Step 1: Extend the runner** to compare `kind`; add to `test_borrowed.py`
  `test_given_an_entry_of_each_kind_when_parsed_then_connector_tells_them` and
  `test_given_an_entry_when_printed_then_its_kind_and_no_secret`.
- [ ] **Step 2: Run** `uv run --directory libs/runtime-python pytest tests/conformance/test_borrowed_file.py tests/test_borrowed.py` → FAIL.
- [ ] **Step 3: Implement** Task 4's rule in `_entry_of` (a `str` exactly one of the two), and give `kind` to every
  fixture.
- [ ] **Step 4: Run** `./gradlew pythonTest` → PASS.
- [ ] **Step 5: Commit** `feat: the Python reader of borrowed.json requires each lending's kind`.

### Task 6: The controller's setting and the resource definitions *(guarantee: admission: the API server refuses what the loader would)*

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Modify: `C/render/ControllerProperties.java`, `C/api/v1/AirlockVersion.java`, `crds/airlocks.yaml` and
  `crds/airlockversions.yaml` (by `./gradlew :apps:controller:syncCrds`, never by hand), `CT/support/TestSettings.java`
  (every `new ControllerProperties(` gains the argument)
- Test: `CT/render/ControllerPropertiesTest.java`, `CT/crd/CrdGenerationTest.java`

**Interfaces:**
- Produces: `ControllerProperties.Connectors(@DefaultValue("262144") long maxAnswerBytes)`, the record's last component
  `@DefaultValue Connectors connectors`, bound from `aisolate.controller.connectors.maxAnswerBytes`; below 1 the
  controller does not start: `platform.connectors.maxAnswerBytes is at least 1, not <n>`.

**The resource rules, to the line** (`AirlockVersion`; `has()` and `size()` alone, never a walk):

| Rule | Message |
|---|---|
| `has(self.spec.gateway) \|\| has(self.spec.connector) \|\| (has(self.spec.llm) && size(self.spec.llm) > 0)` | `spec.llm is required` (replaces today's) |
| the same for `prompt` | `spec.prompt is required` (replaces today's) |
| `!has(self.spec.connector) \|\| (has(self.spec.connector.toolServer) && size(self.spec.connector.toolServer) > 0)` | `spec.connector.toolServer is required` |
| `!has(self.spec.connector) \|\| (!has(self.spec.llm) && !has(self.spec.prompt) && !has(self.spec.jar) && !has(self.spec.draft) && !has(self.spec.gateway))` | `a connector names no llm, prompt, code, draft or gateway` |
| `!has(self.spec.connector) \|\| (has(self.spec.tools) && size(self.spec.tools) > 0)` | `spec.tools: a connector lists at least one tool` |

The `Airlock` resource gains `spec.toolServers` in its schema and no rule: its checks walk the entries, and stay the
loader's.

- [ ] **Step 1: Write the tests.** `ControllerPropertiesTest`: the default is 262144; `connectors.maxAnswerBytes: 1024`
  binds; 0 and -1 are refused with the sentence. `CrdGenerationTest`: the expected fields gain `spec.toolServers[]`'s
  five and `spec.connector.toolServer`, the expected rules the three new ones and the two changed.
- [ ] **Step 2: Run** `./gradlew :apps:controller:test --tests '*ControllerPropertiesTest' --tests '*CrdGenerationTest'` → FAIL.
- [ ] **Step 3: Implement,** then `./gradlew :apps:controller:syncCrds`, and read the diff of `crds/`: the fields and
  the rules, nothing else.
- [ ] **Step 4: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 5: Commit** `feat: platform.connectors.maxAnswerBytes, and the connector in the resource definitions`.

### Task 7: Which lendings hold: a connector lends, under its kind *(guarantee: authorization: who lends what)*

**After:** Task 1, Task 4

**Implementer:** Opus 5.5.

**Files:**
- Modify: `C/release/Lendings.java`, `C/render/LendingSecrets.java`
- Test: `CT/release/LendingsTest.java`, `CT/render/LendingSecretsTest.java`

**Interfaces:**
- Consumes: `AirlockVersionDocument.isConnector()` (Task 1), `Borrowed.AIRLOCK`, `Borrowed.CONNECTOR` (Task 4).
- Produces: `Lendings.Live(String lenderSpace, String lender, String version, String kind, String borrowerSpace,
  String borrower, List<String> tools)`, `kind` `Borrowed.CONNECTOR` when the lending version is a connector, else
  `Borrowed.AIRLOCK`.

**What changes, to the line.**
1. `lendingVersion` takes a served version of that name and label that is no gateway and no draft: a connector lends.
2. The note for a version that cannot lend reads `Airlock <lender>: spec.lending.version <v> is no chat version or
   connector of it that is served and no draft: it lends nothing`.
3. A connector's tools are matched as any lending version's (`ownTools()`): an entry's tool the connector does not list
   is the note `… .tools <t> is not a tool of version <v>` (design, 4.3).
4. `LendingSecrets`' JSON gains `"kind"` in `lender`, after `version`: `{"lender":{"space","airlock","version","kind"},
   "borrower":{…},"tools":[…]}`.

- [ ] **Step 1: Write the tests.** `LendingsTest`: `givenAConnectorAsTheLendingVersion_whenResolved_thenLiveUnderKindConnectorWithItsTools`;
  `givenAChatLendingVersion_whenResolved_thenKindAirlock`; `givenAToolTheConnectorDoesNotList_whenResolved_thenTheOthersAreLentAndTheNote`;
  the existing gateway and draft cases with the new note. `LendingSecretsTest`:
  `givenALendingFromAConnector_whenBuilt_thenItsJsonNamesTheKind`.
- [ ] **Step 2: Run** `./gradlew :apps:controller:test --tests '*LendingsTest' --tests '*LendingSecretsTest'` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 5: Commit** `feat: a connector lends as any lending version, under its kind`.

### Task 8: The release's checks of a connector *(guarantee: the network paths: the host must be mapped or proxied)*

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Modify: `C/release/Release.java` (`lostLlms`, `checkVersion`)
- Test: `CT/release/ReleaseTest.java`

**Interfaces:**
- Consumes: `Configuration.toolServerOf` (Task 1).

**What changes, to the line.**
1. `lostLlms` returns none for a connector: it names no model.
2. `checkVersion`, for a connector, after its data sources and models (none, Task 9 selects none): with `t` its tool
   server, `AirlockVersion <v>: toolServers[<id>].secretRef is required` when `t.secretRef` is blank (Decision 10), and
   `AirlockVersion <v>: toolServers[<id>].url: the host <h> is not allowed: the admin maps it in platform.egress.hosts
   or proxies it in platform.egress.proxy.domains` when the host is neither (`checkHost`, as for a data source). The
   gateway's need of a backend does not apply. An unknown tool server is already the loader's sentence 10, so the
   version is held back with it.

- [ ] **Step 1: Write in `ReleaseTest`,** with a space whose airlock `archive` has a tool server and a connector:
  a parameterized `givenAConnectorsToolServerHost_whenReleased_thenServedOrHeldBack` over a mapped host (served), a
  proxied host (served) and an unmapped one (held back with the sentence, the airlock's other versions served);
  `givenAConnectorNamingAnUnknownToolServer_whenReleased_thenHeldBackWithTheLoadersSentence`;
  `givenAConnectorsToolServerWithoutASecretRef_whenReleased_thenHeldBack`;
  `givenAToolServerNoConnectorNames_whenItsHostIsUnmapped_thenNothingIsTold`;
  `givenAConnectorOnAnInstallWithoutABackend_whenReleased_thenServed`.
- [ ] **Step 2: Run** `./gradlew :apps:controller:test --tests '*ReleaseTest'` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 5: Commit** `feat: a connector whose tool server is unmapped or unknown is held back`.

### Task 9: The render of a connector *(guarantee: the network paths; the secrets)*

**After:** Task 1, Task 4, Task 6

**Implementer:** Opus 5.5.

**Files:**
- Modify: `L/AirlockDocument.java` (`servedTo`), `C/render/Renderer.java`,
  `apps/controller/src/test/resources/documents/{airlocks,airlock-versions}.yaml` (a tool server `minutes` on
  `hr-assistant`, at `https://` + `TestSettings.PROXIED_HOST` + `/mcp`, so the egress settings and every other pod's
  env stay as they are; a connector `hr-assistant-minutes` naming it, `tools: [search_minutes]`),
  `apps/controller/src/test/resources/expected/release.yaml` (regenerated and its diff read, as
  `apps/controller/README.md` says)
- Test: `CT/render/RendererTest.java`

**Interfaces:**
- Consumes: `isConnector()`, `toolServerOf` (Task 1); `Borrowed.CONNECTOR`, `Borrowed.parse`, `LendingView.Borrowed`
  with its `kind` (Task 4); `ControllerProperties.connectors()` (Task 6).
- Produces: `AirlockDocument servedTo(AirlockVersionDocument version)` (Decision 2);
  `Renderer.CLIENT_SECRET_KEY = "clientSecret"`; `selectLlms` and `selectDataSources` give none for a connector.

**What the render does for a connector, to the line.**
1. **Objects, in order:** the ConfigMap; the audit Secret when the audit is on; the lending Secret; the airlock pod's
   NetworkPolicy; its Deployment; its Service. No code Secret, no Ingress, no MCP server's Deployment, Service or
   policy.
2. **The ConfigMap** holds the documents `selectServedDocuments` gives, each version's Airlock through `servedTo`.
3. **The lending Secret:** `lent.json` from the view, as for any lending version; `borrowed.json` is `{"from":[]}`
   whatever the view holds.
4. **The Deployment:** the airlock pod's labels (role `airlock`); the Java airlock's image; env, in this order:
   `AISOLATE_AIRLOCK`, `AISOLATE_VERSION`, `AISOLATE_CONFIG_DIR`, `AISOLATE_CONFIG_REVISION`, `AISOLATE_LENDING_DIR`,
   `AISOLATE_TOOLS_CALLS_PER_MINUTE`, `AISOLATE_TOOLS_PODS`, `AISOLATE_PUBLIC_URL`, `AISOLATE_CORS_ALLOWED_ORIGINS`,
   the identity, proxy, tracing and audit variables as for every airlock pod, then the six of Decision 3. No
   `AISOLATE_LLM*`, `AISOLATE_DATASOURCE_*`, `AISOLATE_TOOL_SERVER_URL`, `AISOLATE_CONVERSATIONS_URL`,
   `AISOLATE_GATEWAY_*` or code variable. Mounts and volumes: config, tmp, the audit token and buffer (96Mi) when the
   audit is on, lending. Container ports `http`, `lending`, `management`.
5. **The Service:** one port, `lending`, 8082 to 8082.
6. **The NetworkPolicy:** ingress, one rule per `lent` entry (the borrowing airlock's pods, role `airlock`, on 8082)
   and the scraper's rule on 9464; no rule for the ingress controller. Egress: DNS; the tool server host's peer, none
   when proxied; the trace collector host's peer when set; the backend's ingest port when the audit is on; the
   identity provider's peer and the proxy's rule (`buildCommonEgress`). No rule for any model's or data source's host,
   no MCP server, no lending airlock, whatever the view holds.
7. **Every other version:** `servedTo` gives its Airlock no `toolServers`, no variable names a tool server or its
   Secret, and no egress rule is drawn from a tool server's URL.

- [ ] **Step 1: Write the tests in `RendererTest`,** views built by hand:
  - `givenAConnector_whenRendered_thenItsObjectsAreTheConfigMapTheAuditAndLendingSecretsItsPolicyItsDeploymentAndItsService`
    (kinds and names, in order; no Ingress, no `-mcp-server`, no `-code`);
  - `givenAConnector_whenRendered_thenItsServiceNamesTheLendingPortAlone`;
  - `givenAConnectorThatLendsToTwoAirlocks_whenRendered_thenItsPolicyAdmitsTheirPodsOn8082AndTheScraperAndNothingElse`;
  - `givenAConnectorWhoseGlobalSpaceAndAirlockDefineMappedModelsAndDataSources_whenRendered_thenItsEgressIsDnsTheToolServerTheCollectorTheIngestAndTheIdentityProviderAlone`
    (the peers compared whole, with the proxy off and the host mapped);
  - `givenAConnectorOnAProxiedHost_whenRendered_thenNoPeerForTheHostAndTheProxysRule`;
  - `givenAConnector_whenRendered_thenItsEnvHoldsItsToolServerAndItsSecretByReferenceAndNoModelDataSourceOrMcpServer`
    (the names in order; `AISOLATE_CONNECTOR_CLIENT_SECRET` a `secretKeyRef` to the tool server's `secretRef`, key
    `clientSecret`, `optional` false; `AISOLATE_CONNECTOR_MAX_ANSWER_BYTES` `262144`);
  - `givenAConnectorWithoutAClientId_whenRendered_thenNoClientIdVariable`;
  - `givenAConnectorWithAViewThatHoldsABorrowing_whenRendered_thenItsBorrowedFileIsEmptyAndItsPolicyHasNoLendingEgress`;
  - `givenAnAirlockWithAChatVersionAndAConnector_whenTheChatVersionIsRendered_thenNoToolServerReachesIt` (its served
    Airlock has no `toolServers` key, no `AISOLATE_CONNECTOR_*`, no `secretKeyRef` to the tool server's Secret, no
    egress to its host; Review Focus 1);
  - add to `changes()` the cases "its Airlock gains a tool server" and "its tool server's address changes": no chat
    version gets a new revision, and the connector naming it does;
  - `givenTwoConnectorsOfOneAirlock_whenRendered_thenEachIsServedAndGivenItsOwnToolServerAlone` (Review Focus 4);
  - `givenALendingFromAConnectorAndOneFromAnAirlock_whenTheirBorrowerIsRendered_thenItsFileNamesEachKindAndBorrowedReadsIt`
    (`Borrowed.parse` of the rendered text gives both entries, `connector()` true for the one).
- [ ] **Step 2: Run** `./gradlew :apps:controller:test --tests '*RendererTest'` → FAIL.
- [ ] **Step 3: Implement.** `Target` gains `connector()` and the tool server; the gateway's guards that mean "lends"
  admit a connector (`!t.gateway()`), and those that mean "asked by a person" exclude it (the Ingress, the public
  ingress rule, the conversations variable, `AISOLATE_LLM`). Then regenerate the golden file and read its diff: the
  connector's six objects, `kind` in each `borrowed.json`, and no other change.
- [ ] **Step 4: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 5: Commit** `feat: the controller renders a connector's pod, its Service, its policy and its env`.

### Task 10: A version's pass: a connector's lending, its Secret, its status *(guarantee: the secrets; authorization)*

**After:** Task 1, Task 4, Task 7, Task 8, Task 9

**Implementer:** Opus 5.5.

**Files:**
- Modify: `C/reconciler/Releases.java` (`lendingOf`; `toolServerSecretProblem`),
  `C/reconciler/airlockversion/AirlockVersionReconciler.java`
- Test: `CT/reconciler/LendingReconcileTest.java`, `CT/reconciler/AirlockVersionReconcilerTest.java`

**Interfaces:**
- Consumes: `Configuration.toolServerOf` (Task 1), `LendingView.Borrowed` with `kind` (Task 4), `Lendings.Live.kind`
  (Task 7), the release's checks (Task 8), the render of a connector (Task 9).
- Produces, in `Releases`: `Optional<String> toolServerSecretProblem(Release release, String version)`.

**What changes, to the line.**
1. `lendingOf` for a connector: its `lent` as for any lending version; `borrowed` none and no problem, its airlock's
   lendings never resolved for it. For every other chat version, each `Borrowed` takes the lending's `kind` in the
   place of Task 4's `Borrowed.AIRLOCK`.
2. `toolServerSecretProblem` is empty unless the install has no backend (`settings.auditEnabled()` false) and the
   version is a connector whose tool server's Secret, read by name (`client.secrets().inNamespace(ns).withName(ref)
   .get()`), is absent or holds no non-empty `clientSecret`; then `AirlockVersion <v>: toolServers[<id>].secretRef: no
   Secret <name> with a clientSecret in the namespace`. Nothing of the Secret but its name leaves the method.
3. `AirlockVersionReconciler`: after `release.serves`, a problem from 2 deletes what the version owns and returns
   `Invalid` with the problem and `Releases.HELD_BACK`, its control rescheduled after 30 seconds (Decision 11); else as
   today.

- [ ] **Step 1: Write `LendingReconcileTest` cases,** its fixture gaining the space `records` with the airlock
  `archive`, its tool server and its connector `archive-v1`, lending `search_minutes` to `planning/workforce-cost`:
  - `givenAConnectorThatLends_whenReconciled_thenItsLentFileHoldsTheHashAndTheBorrowersFileNamesItAsAConnector`
    (the address of the connector's Service, the two rules);
  - `givenAConnectorsAirlockThatIsLentTo_whenReconciled_thenTheConnectorBorrowsNothingAndItsChatSiblingHoldsTheLending`
    (Review Focus 5);
  - a parameterized `givenTheLendingVersionBecomesAConnector_whenReconciled_thenTheBorrowersKindFollowsAndComesBack`,
    over a move of `lending.version` between a chat version and a connector, and a version edited in place from one
    kind to the other: the lending Secret's `resourceVersion` changes with its JSON (Review Focus 3);
  - `givenTheConnectorDeleted_whenReconciled_thenTheBorrowersEntryAndBothRulesAreGone`;
  - `givenALimitOfOneAirlockAndAVersionBorrowingFromAConnectorAndAnAirlock_whenReconciled_thenTheSecondIsLeftOutAndTold`
    (a connector counts as one, design 4.3).
- [ ] **Step 2: Write `AirlockVersionReconcilerTest` cases:**
  - `givenAConnectorWithAnUnmappedHost_whenReconciled_thenInvalidWithTheSentenceAndNothingOfItRuns`;
  - `givenAConnectorNamingAnUnknownToolServer_whenReconciled_thenInvalidAndNothingOfItRuns`;
  - a parameterized `givenAConnectorOnAnInstallWithoutABackend_whenItsSecretIsAbsentOrHoldsNoClientSecret_thenInvalidNothingRunsAndThePassComesBackIn30Seconds`;
  - `givenThatSecretMadeThen_whenReconciledAgain_thenItsObjectsAreRendered`;
  - `givenAConnectorOnAnInstallWithABackend_whenItsSecretIsAbsent_thenItsObjectsAreRendered`;
  - `givenAConnectorAndItsSecret_whenReconciled_thenNoStatusEventOrLogLineHoldsTheSecretsValue` (the controller's
    captured output and the version's status, with a recognisable value in the Secret).
- [ ] **Step 3: Run** `./gradlew :apps:controller:test --tests '*LendingReconcileTest' --tests '*AirlockVersionReconcilerTest'` → FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 6: Commit** `feat: a version's pass renders a connector's lending, and holds it back without its Secret`.

### Task 11: The deploy refuses a connector and an airlock's tool servers *(guarantee: admission: a deploy carries no connector)*

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/deploy/DocumentForms.java` (`scan`)
- Test: `BT/domain/deploy/DocumentFormsTest.java`

**Interfaces:**
- Produces: two refusals of `scan`, each after its document's prefix as `scan` writes the others:
  `spec.connector: a connector takes no code; create it in the AIsolate UI or through the API` (the key alone, its
  block empty or null, as for a gateway) and `spec.toolServers: a deploy does not write an airlock's tool servers`
  (Decision 13).

- [ ] **Step 1: Write** a parameterized `givenAProjectVersionWithAConnectorBlock_whenScanned_thenRefused` (a block, `{}`,
  null) and `givenAProjectAirlockWithToolServers_whenScanned_thenRefusedAndNothingDropped`.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*DocumentFormsTest'` → FAIL.
- [ ] **Step 3: Implement** beside the gateway's refusal.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat: a deploy refuses a connector and an airlock's tool servers`.

### Task 12: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11

**Implementer:** Sonnet 5.5.

**Files:**
- Modify: `docs/documents.md`, `docs/configuration.md`, `docs/security.md`, `docs/release.md`, `docs/concepts.md`,
  `docs/lending.md`, and the sentences this plan makes untrue elsewhere (`git grep -n -i 'gateway' docs/` for each
  "a chat version or a gateway"); `conformance/README.md` is Tasks 1 and 4's, `CONTRIBUTING.md` Task 14's

- [ ] **Step 1: Write.**
  - `docs/documents.md`: a section "An airlock's tool servers" (the design's example of 4.1, each field, the address
    rule of Decision 8, `secretRef`'s key `clientSecret`, ids once, only an airlock defines one) and "A connector's
    document" (the example of 4.2, what it may not hold, that it lends as any lending version, that a deploy refuses
    it); in "Validation" the loaders' sentences of Task 1, the conformance files, and the controller's checks of Tasks 8
    and 10; the lending note's new words in "What a lending leaves out"; once: a connector's pod starts and lends
    nothing yet, answering 404 to every request on its lending port.
  - `docs/configuration.md`: `platform.connectors.maxAnswerBytes` in "Controller"; a section "A connector pod" beside
    "A gateway pod" (the image, one pod and no MCP server, the six variables of Decision 3 and the call limit, no model,
    data source or conversation, the lending files with an empty `borrowed.json`, the Service's one port, no Ingress,
    the policy of Task 9, that a Secret changed in place reaches the pod at its next restart); `kind` in the lending
    table's `borrowed.json` row, and that a reader takes a file without it for none.
  - `docs/security.md`, "Network policies" and "Credentials": the connector's pod and what it reaches; the client
    secret in a Secret given to the connector's pod alone, by reference; `kind` is the controller's word.
  - `docs/release.md`: in "Create the Secrets", the tool server's Secret with `clientSecret`; in "Map the hosts", a
    tool server's host; in "What the controller renders" and "What the controller checks", a connector and its three
    `Invalid` cases.
  - `docs/concepts.md`: the vocabulary rows "Tool server" (an outside server of the Model Context Protocol, defined on
    an airlock; not the version's own MCP server) and "Connector" (the third kind of version); the kinds of version
    where the page names two.
  - `docs/lending.md`: a connector is a lending version as a chat version is; `kind` in what the borrowing pod reads;
    the note's new words.
- [ ] **Step 2: Check** every link and anchor (`grep -n '](' docs/*.md` against the headings), the vocabulary, and
  that no page says a connector exchanges a token, calls its server or answers a borrower yet.
- [ ] **Step 3: Commit** `docs: tool servers, the connector's document and what the controller renders for it`.

### Task 13: The chart, in its own merge request *(mechanical: Sonnet 5.5)*

**After:** Task 6

**Implementer:** Sonnet 5.5.

Work in `aisolate/charts/aisolate`, in its existing clone, on a branch `feat/connectors-max-answer-bytes` off its
`origin/main`. Fetch, and check the clone is clean and no other session works there; when it is not, stop and ask.
Never make another clone unasked. Read its `CONTRIBUTING.md` first.

**Files (in the chart's repository):**
- Modify: `chart/values.yaml` (`platform.connectors.maxAnswerBytes: 262144` with its `## @param` line: the largest answer
  a connector takes from its tool server, in bytes), `chart/templates/platform/controller/_settings.tpl`
  (`connectors.maxAnswerBytes`, refused unless a whole number from 1 to 2147483647, as `platform.lending.maxAirlocks`
  is), `tests/chart/verify-render-invariants.sh`, `chart/Chart.yaml` (`version`), `chart/README.md` where it describes
  what the controller is told
- Generated by `tests/chart/regenerate.sh`: the parameter table, `chart/values.schema.json`,
  `tests/chart/expected-results/*.yaml`

- [ ] **Step 1: Write the invariants,** beside those of `platform.lending.maxAirlocks`: the controller's settings carry
  `connectors.maxAnswerBytes` at 262144 by default and at 1024 when set; 0, -3, 2.5, 2147483648 and `many` are refused.
- [ ] **Step 2: Implement and regenerate;** read the diff of the expected results: one line in the settings. Where the
  regeneration also rewrites the images' rows of the table and the schema, keep the connectors' additions alone and
  say so in the merge request.
- [ ] **Step 3: Run** `tests/chart/test.sh` → PASS.
- [ ] **Step 4:** The merge request says that the resource definitions come from the release's tag through
  `scripts/sync-app.sh`, and that no policy changes: the controller renders the connector's Service and policy, and
  the identity provider's, the backend's and the proxy's policies admit its pod by the role `airlock` (Decision 14).
- [ ] **Step 5: Commit** `feat: platform.connectors.maxAnswerBytes for connectors`. The planning session pushes and
  opens the merge request after the task's review, having looked at that repository's open merge requests and
  pipelines; it merges only when Federico Cavalieri asks.

### Task 14: The cluster check *(guarantee: the network paths, on a cluster)*

**After:** Task 3, Task 9, Task 10, Task 13

**Implementer:** Opus 5.5.

**Files:**
- Create: `scripts/e2e-connector.py` (a `uv run --script`, as `scripts/e2e-lending-entry.py`, reusing its way of
  running a request inside a borrower's pod)
- Modify: `CONTRIBUTING.md` (a paragraph beside the other cluster checks)

**What it does, one PASS or FAIL line a step,** the first FAIL printing what it found with every secret replaced:
1. The resource definitions hold `spec.toolServers` and `spec.connector`; else it stops and names the command
   (`kubectl apply --server-side --force-conflicts -f crds/`).
2. It writes, in a Space of its own (`--space`, default `connector-e2e`, which the backend does not know and so never
   rewrites): a Secret with `clientSecret` (32 random bytes, base64url, never printed); an Airlock `archive-e2e` with
   the tool server at `--tool-server-url`, whose host the install maps or proxies, lending `v1`'s `search_minutes` to
   `--borrower`'s airlock; the AirlockVersion `archive-e2e-v1` with `connector: {toolServer: archive}`.
3. The version is `Ready` within five minutes, its pod ready.
4. Its objects: the Service's ports are exactly `lending` 8082; there is no Ingress and no `-mcp-server` Deployment of
   it; the Deployment's env holds the variables of Decision 3, the secret by `secretKeyRef`, and no `AISOLATE_LLM*`,
   `AISOLATE_DATASOURCE_*` or `AISOLATE_TOOL_SERVER_URL`; its policy's ingress is the borrower's pods on 8082 and the
   scraper on 9464, nothing else.
5. Inside a pod of `--borrower` (a running chat version with Python code, as the lending entry's check needs), its
   `borrowed.json` names `archive-e2e` with `kind: connector` and the connector's address.
6. From that pod, `POST /lending/mcp` with the secret's last character changed, and with no `AIsolate-Lending`, are
   both 404; with the right secret, 404 as well, which the line labels as this release's (Decision 5).
7. The tool server's URL patched to `--unmapped-url` makes the version `Invalid` with the host's sentence, and its
   Deployment and Service go within a minute; the URL restored makes it `Ready` again.
8. `connector.toolServer` patched to `ledger` makes it `Invalid` with `spec.connector.toolServer ledger is no tool
   server of this airlock`; restored, `Ready`.
9. Unless `--keep`, it deletes what it wrote, and the borrower's `borrowed.json` drops the entry.

- [ ] **Step 1: Write the script and its paragraph.** Lint: `uvx ruff@0.17.6 check scripts/e2e-connector.py`.
- [ ] **Step 2: Run it on a disposable kind cluster:** images built from this branch and `kind load`ed, the chart from
  Task 13's branch installed with its backend and a mapped host for the tool server
  (`platform.egress.hosts`), the checkout's `crds/` applied server-side, a borrower deployed as
  `scripts/e2e-lending-entry.py`'s header describes. Every step PASS. Record the run (its command, the install's
  values that matter, the output) for the merge request; tear the cluster down after.
- [ ] **Step 3: Commit** `test: a cluster check of a connector's pod, its Service, its policy and its Invalid states`.

### Task 15: The version, the suites, the review of the whole branch and the merge requests

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12, Task 13, Task 14

**Implementer:** the planning session itself, on Opus 5.5.

**Files:**
- Modify: `gradle.properties` (`version=`)

- [ ] **Step 1: Version and checks.** Set `version=` to the number after `origin/main`'s at that moment (rebase and take
  the next when another merge request got there first). Run `./gradlew spotlessCheck test`, `./gradlew pythonTest`,
  `npm run lint && npm run format && npm test && npm run build` → all PASS. A failure of `OpenAiChatIntegrationTest`'s
  "caller leaves mid-stream" is compared with `main` (`--rerun`) before it is taken for this branch's.
- [ ] **Step 2: The review of the whole branch,** before any merge request: every marked task again, its diff against
  the sections it implements (Tasks 1 and 2: 4.1, 4.2, 4.5; Task 3: 4.2 "never asked", 5.1 "without a main LLM"; Tasks
  4 and 5: 5.1 and 6.1 on `kind`; Task 6: 4.2, 13; Task 7: 4.3; Task 8: 4.1, 5.1; Task 9: 5.1, 10; Task 10: 5.1, 9;
  Task 11: 4.2; Task 14: 5.1), each `isGateway` site of Decision 1 once more, and the promises of section 12 this plan
  can keep, each named as held by a test or as waiting for plan R, S, T or U:
  - "The asking pod never reaches the server": its network half, Task 9 (no egress to the host for a chat sibling or
    a borrower) and Task 14; the rest waits for plans R and S;
  - "The secret and the tokens go nowhere": the controller's share (Task 10) and the pod's start (Task 3); the pod's
    requests wait for plan R;
  - "The controller: the pod, its Service, its policy and its env; Invalid for an unmapped host and an unknown tool
    server; `kind` in `borrowed.json`": Tasks 8, 9, 10 and 14;
  - the others wait for plans R to U.
  Fix what the review finds, with a test, and run Step 1's suites again.
- [ ] **Step 3: The merge requests.** Look at the repository's open merge requests and running pipelines first; push
  only when no other pipeline runs. Push `feat/connectors-documents-controller`, open its merge request naming the
  chart's and the guarantees it touches (admission, authorization, the network paths, the secrets), with Task 14's run;
  then the chart's. Merge only when Federico Cavalieri asks, this one first (on this repository the merge API takes
  `auto_merge=true` only with `&sha=<head>`).
- [ ] **Step 4: Close.** When both are merged: `cm progress show`, then `cm handoff done H109 --outcome "…"` within 500
  characters, naming both merge requests' full URLs and, for plans R to T, the variables of Decision 3, `kind` in
  `borrowed.json`, and that `lender()` is empty for a connector until plan R gives it an entry.

---

## Self-review

- **Coverage of the design.** 4.1: Task 1 (the block, the address, ids once), Task 8 (the host mapped), Decision 13 and
  plan U for who writes it. 4.2: Task 1 (the block, what it may not hold, `/`), Task 3 (never asked), Task 11 (no
  deploy), Task 6 (the resource rules). 4.3: Task 7 (a connector lends, its tools checked), Task 10 (it counts among
  `maxAirlocks`); the deploy's sentence is plan U's. 4.5: Tasks 1 and 2, sentences 1, 2, 4 to 8 and the plan's own;
  3 and 9 are plan U's. 5.1: Task 9 (pod, Service, policy, env, files), Task 7 and 10 (lent, `kind`), Tasks 8 and 10
  (the three `Invalid` cases), Task 3 (start without a model). 9: Task 9 (a tool server saved restarts its connector),
  Task 10 (deleted), the lending's changes unchanged. 10: Task 9 (one outside host and the identity provider). 13:
  Tasks 6 and 13. 16, row Q: all of the above.
- **The handoff's points.** Every `isGateway` site: Decision 1's table. The pod reaches one outside host and the
  identity provider: Task 9. The secret to the connector's pod alone: Task 9's env and other versions' tests, Task 10's
  output test. Unmapped or unproxied is `Invalid`: Task 8. `kind` is the controller's word: Tasks 4, 5, 9, 10.
- **Types.** `AirlockDocument.ToolServer`, `AirlockVersionDocument.Connector`, `ConnectorRules`, `Borrowed.Entry.kind`,
  `Lendings.Live.kind`, `LendingView.Borrowed.kind`, `ControllerProperties.Connectors`, `AirlockDefinition.connector`
  and `Releases.toolServerSecretProblem` are each named once, in the task that produces them.
- **Review Focus.** 1: Tasks 3 and 9. 2: Tasks 8 and 9. 3: Task 10. 4: Task 9. 5: Task 10.
- **Open at approval:** Decisions 5, 6, 11 and 13, the chart's clone, the execution method.
