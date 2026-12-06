# Lending Tools, Plan N: The Lending Side Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A lending version's airlock pod answers `POST /lending/mcp` on port 8082 to the airlocks it lends to: the
handshake, `tools/list` and `tools/call`, behind the five checks of the design in its order, each call relayed to the
version's own MCP server with a mark that names the borrowing airlock, admitted there by the lending in the place of
the callers, and recorded in a sealed `tool_call` or `refusal` line that names the `borrower`.

**Architecture:** The entry is the door again, entered another way. A request is proven by its secret before its token
is read (404 otherwise, with no line); the person is admitted by a third form of gate 2 that consults no client list;
a door built for that one request, holding the tools lent to that one airlock, lists and relays, and the door's limit,
relay and line writer are reused with the borrower added. Both pods of a version read what is lent from `lent.json` at
each request, so a withdrawal needs no restart. The MCP servers change in one place: a call that carries the mark is
admitted by the lending instead of the callers.

**Tech Stack:** Java 25, Spring Boot with Tomcat (a second connector), the MCP Java SDK's stateless server, Jackson 3;
Python 3.13, Starlette, uvicorn, the `mcp` library's low-level server; the conformance cases both runtimes run; Helm
for the chart, in its own repository.

**Spec:** `docs/superpowers/specs/2026-12-05-lending-tools-design.md`: sections 3, 5.2, 5.3, 5.5, 6 (the lending
airlock's half), 8 (on the lending side), 9, 10 and 11. This is plan N of its section 15; it builds on plan M
(`docs/superpowers/plans/2026-12-05-lending-documents-controller.md`), and plans O and P build on it. The door it
reuses is `docs/superpowers/specs/2026-12-02-outside-agents-design.md`, section 5, built by
`docs/superpowers/plans/2026-12-04-tool-door.md`.

## Global Constraints

- **No customer names** anywhere in this repository or the chart's: code, comments, documents, test data, this plan,
  commit messages, branch names, merge request text. The progress hub's epic name is never copied into a file.
- **The repository's conventions** (`CONTRIBUTING.md`): Conventional Commits, every commit signed off (`git commit -s`),
  never "application", "app" or "turn"; a change to behaviour updates its page in `docs/` in the same merge request;
  the merge request bumps `version=` in `gradle.properties`. Java tests `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert`; Python `test_given_<state>_when_<action>_then_<outcome>` with `# Arrange`,
  `# Act`, `# Assert`. The same logic over several inputs is one parameterized test. Comments say why.
- **Two runtimes.** The Java and the Python airlock, and the Java and the Python MCP server, answer, refuse and record
  alike: every rule of this plan is a conformance case under `conformance/cases/` that both runners pass, and
  `conformance/README.md` describes each new file. The Java side is the reference and is reviewed before its Python
  twin is written.
- **Names from the design, kept:** the port **8082**, `POST /lending/mcp`, the headers `AIsolate-Lending` (the secret)
  and `AIsolate-Borrowing-Version`, **404 with no line** for an unknown secret, **401** for the token, the reasons
  `role`, `tool` and `limit`, `platform.tools.callsPerMinute` (**30**) counted with the door's calls, the field
  `borrower` (the space, the airlock and the stated version), at most **100** rows a call (the tools' own cap).
- **Names this plan adds** (Decisions 8, 10, 11, 12): the mark `_meta.borrower`; the counters `aisolate.lending.calls`
  and `aisolate.lending.refusals`; the root span `lending <space>/<airlock>` with the tag `aisolate.borrower`; the
  setting `aisolate.lending.dir` (from `AISOLATE_LENDING_DIR`, which plan M renders) and `aisolate.lending.port`.
- **An unknown secret is 404 with no line, before the token is looked at.** The same bytes whatever was wrong: no
  header, two headers, a wrong value, no file, a wrong path, another method.
- **The lending airlock's `callers` and `toolCallers` are not consulted** at the entry, nor at its MCP server for a
  marked call. A machine client is admitted only when the lending airlock's own `access.clients` lists it.
- **The MCP servers change in one place only:** which list admits a call that carries the mark. A role is still
  needed, the tool is still one the version lists, and the rules apply as for a question.
- **No lent call without its record.** With a full audit buffer, or without the person's key on a pod that fails
  closed, a call is refused before anything is relayed.
- **No restart.** Nothing this plan adds is read at a pod's start alone: `lent.json` is read at each request.
- **Three tool calls per exchange stay three.** Nothing here touches the bound.
- **Upgrades are not a concern.** AIsolate has one install, which can be reset.
- **Not in this plan:** anything the borrowing pod does (plan O: its `tools/list` per exchange, the model's names, the
  evidence, its half of the audit trail, the four pairings); the deploy's refusals, the lending record, the two
  endpoints, the AIsolate UI's Lending section and its audit page's `borrower`, `docs/lending.md` (plan P). After this
  plan a lent tool can be called by whoever holds a lending's secret, a person's token and a pod the NetworkPolicy
  lets through; no airlock pod calls one yet.
- **Working.** The branch `feat/lending-side` in this checkout, never a git worktree. The suites run locally before a
  push. Merge requests merge one at a time with one live pipeline in the repository: look at the open merge requests
  and the running pipelines before pushing, and merge only when Federico Cavalieri asks.
- **No new dependency.** Versions stay pinned.
- **Models.** An implementer runs on Opus 5.5, on Sonnet 5.5 for a task marked *mechanical*. The reviewer of a task
  marked with a guarantee runs on Fable 5.2; the reviewer of any other task on Opus 5.5. Nothing on Haiku. A refused
  or rate-limited model is retried, never substituted. The final review of the whole branch is the planning session's
  own, on Fable 5.2 (Task 14).

## Decisions this plan takes

The design calls its names, limits and parameters open to review. **Every one is kept.** Where the design leaves a
point to this plan, or the code gives a reason, the plan decides as follows. Four readings are **to confirm at
approval**.

1. **Where the entry is served.** Java: a second Tomcat connector on `aisolate.lending.port` (8082), as the backend's
   ingest port is built (`AuditIngestPort`), present exactly when `aisolate.lending.dir` is not blank: the controller
   sets `AISOLATE_LENDING_DIR` for every chat version and for no gateway. One servlet filter, ordered before Spring
   Security, answers the 404 for everything on that port that is not a proven request to `/lending/mcp`, and for
   `/lending/mcp` on any other port. Python: a third uvicorn server in the pod's one event loop, with an ASGI callable
   of its own that serves nothing else; the chat port answers the same 404 at `/lending/mcp`.
2. **Check 1, to the line.** The request is on the lending port; `AIsolate-Lending` is given exactly once; its value is
   43 characters of the base64url alphabet; the lowercase hex SHA-256 of those 43 ASCII characters equals the
   `secretSha256` of exactly one entry of `lent.json`, compared in constant time with every entry; the path is
   `/lending/mcp`. Anything else is `404`, `Content-Type: application/problem+json`, the body
   `{"status":404,"title":"Not Found"}`, with no header of the pod's (no challenge, no `x-aisolate-revision`), no line,
   no log line that holds the value, and no token read. `lent.json`
   is read at each request, with no cache and no watcher: the kubelet swaps a Secret's files atomically, and a file of
   a few hundred bytes costs nothing beside a token check. A file that is missing, unreadable or not the controller's
   lends nothing.
3. **The buffer and the key come before check 3, for a call alone.** The design lists the person's audit key after the
   five checks, and its refusals of checks 3, 4 and 5 are sealed lines. A sealed line needs the key, so a call asks the
   buffer (503) and the key (503) once its token is valid, as the door does before its admission. A list and the
   handshake leave no line, so neither asks: a full buffer refuses calls, not lists, as it refuses questions and not a
   person's history. **To confirm at approval.**
4. **Check 3's two answers.** A list by a person the lending airlock does not admit answers `tools: []`, asks the MCP
   server nothing and leaves no line. A call is answered by the pod itself with an empty result, `isError: false`, its
   text
   `{"entity":"","row_count":0,"columns":[],"rows":[],"rule_version":"<revision>","rules":[],"sql_hash":"","labels":null,"obligations_hash":"","data_source":null}`
   and that text's parse as structured content, after one `refusal` line. It is the MCP server's own silent deny but
   for `data_source`, which the airlock pod cannot know: it never loads a plugin. Nothing is relayed. **To confirm at
   approval** (the alternative relays the call and lets the MCP server deny, which would record a `tool_call` and not
   the `refusal` the design asks for).
5. **Checks 4 and 5 speak as the door does.** A tool that is not lent to this airlock, that the version does not list,
   or that its MCP server does not list is `-32602` `Unknown tool: <name>`, one sentence for all three, so a borrower
   learns nothing of what is lent to others. The limit is the door's own `DoorLimit`, the same instance by the same
   key (the token's `sub`), `-32000` `Tool call limit reached: <n> calls per minute`. The tool is checked before the
   limit: a call the entry would never relay takes nothing of it.
6. **The stated version is a version label or the request is refused.** `AIsolate-Borrowing-Version` goes readable on
   an audit line, so it is given exactly once and matches `[a-z0-9]([a-z0-9-]{0,29}[a-z0-9])?`, or the answer is 400
   with the detail `AIsolate-Borrowing-Version is required: a version's label`, after the token and before the body is
   read, with no line. **To confirm at approval** (the design names the header and not what a request without it
   gets).
7. **A door of its own per request.** A request at the entry builds one stateless MCP server for the tools lent to
   that airlock, in the lending's order, and drops it with the request. Nothing is cached between requests, so there
   is nothing to invalidate when a lending changes, and a server that holds the lent tools alone cannot list or call
   another: check 4 is held twice. The door's own server stays as it is.
8. **The mark.** A lent call is relayed with `_meta` `{airlock, version, revision, borrower: "<borrowing airlock>"}`:
   a JSON string that is not empty. It never carries `door`. The MCP server reads any other value of `borrower` as no
   mark, and a call with both marks as admitted by neither.
9. **Gate 5's lending form.** For a marked call the MCP server admits by `Principal.lendingAdmissionFailure` (roles,
   machine clients, a draft's testers; no caller list), and requires the tool in the version's own tools and in the
   tools its own `lent.json` lends to the airlock the mark names, read at that call. Everything after admission is
   unchanged.
10. **The line.** `borrower` is an object `{space, airlock, version}` written right after `client`, on a lending
    entry's `tool_call` and `refusal` lines and on no other line: absent, never null, so every existing line keeps its
    bytes. `text` follows `conversation`, else `borrower`, else `client`. It is readable on a sealed line and in no
    part's additional authenticated data, as `format` and `conversation` are. A refused lent call names its tool and
    seals its arguments, as a refusal at the door does.
11. **The metrics.** A lent call's `tool_call` line counts once in `aisolate.lending.calls` by `airlock`, `version`,
    `borrower`, `tool` and `outcome` (`answered`, `error`), and not in `aisolate.door.calls`. A refusal at the entry
    counts as every refusal does (`aisolate.exchanges`, `aisolate.refusals`) and once more in
    `aisolate.lending.refusals` by `airlock`, `version`, `borrower` and `reason`. Every label is from a closed set: a
    refused call's tool is the caller's text, so it is no label.
12. **The trace.** A proven request's `traceparent` and `tracestate` are taken, so the lending pod's spans join the
    borrowing exchange's trace and the line's `trace_id` is that trace's (design, section 6). `baggage` and the B3
    headers stay hidden, and so does every trace header of a request that is not proven. The root span is the pod's
    exchange observation named `lending <space>/<airlock>`, tagged `aisolate.borrower`.
13. **A draft.** The controller gives a draft no hash, so its entry answers 404. The lending form of gate 2 takes a
    draft's testers all the same, as the other two forms do, so a pod that held a hash while its version was a draft
    would answer its testers alone, with the reason `tester`.
14. **One reader of the file in each language.** `Lent` in `libs/config` and `aisolate_runtime.lent`, each used by
    its airlock and its MCP server; the controller's `LendingSecrets.sha256Hex` and `isSecret` become calls to
    `Lent`'s, so a secret's hash has one definition.
15. **The chart.** The controller renders the port and the two rules, so the chart renders nothing new. Its `helm test`
    gains one probe: the lending port of the Services `test.lendingServices` names must be unreachable from the test
    pod, which is no borrowing airlock's pod. Plan M left that probe to plan P because nothing listened; with this
    plan something does, and the probe is the network half of "only the airlock lent to can call". **To confirm at
    approval** (the alternative leaves the chart alone until plan P).
16. **The documentation.** This plan updates the pages for what it changes: `docs/security.md`, `docs/audit.md`,
    `docs/observability.md`, `docs/configuration.md`, and the sentences of other pages that say nothing answers on
    8082. `docs/lending.md` and the rest of the design's section 13 are plan P's. No release notes file.

## Questions at approval

1. Decisions 3, 4, 6 and 15.
2. **The install for the check from inside a cluster** (Task 13): one with a backend, running this branch's images,
   with two lending airlocks in two spaces, one whose lending version has Java code and one with Python code, and a
   borrowing airlock with a version whose airlock pod runs the Python image. The demo once this branch's images are
   deployed there, or a cluster built for the run: which, and whether before the merge, after it, or both.
3. **The chart's clone** (Task 12): `/home/federico/reportix/aisolate/charts/aisolate` was clean, on `main`, level with
   `origin/main`, with no open merge request when this plan was written. Task 12 starts only on a clean, idle clone;
   otherwise it stops and asks.
4. **The execution method.**

## Review Focus

1. **A lending withdrawn while a borrower still holds its secret.** The file changes under a running pod. Expected:
   404 at the first request after the change, no restart, no line; a lending made anew is served at once. Test: Task 8
   (`givenTheLentFileRewritten_…`), Task 10, and `entry.json`'s `withdrawn-between-requests`.
2. **Two borrowers of one lending version, and one person through both and the door.** Expected: each borrower lists
   its own tools alone; the person's calls through the door and through both borrowers fill one window. Test: Task 9
   (`givenTwoBorrowers_…`, `givenCallsThroughTheDoorAndTheEntry_…`), Task 10.
3. **The secret in a near form.** Its hash sent as the secret; a trailing space or line break; base64 with padding;
   42 or 44 characters; the header twice, once right and once wrong. Expected: 404, each alike. Test: Tasks 1 and 2
   (`lent-file.json`), Tasks 8 and 10.
4. **A lent file that is not the controller's.** Empty, cut short, an entry without a hash or with one in capitals,
   two entries of one airlock or of one hash, `to` an object. Expected: the pod lends nothing (404 at the entry, the
   silent deny at the MCP server), raises nothing and reads no part of the file. Test: Tasks 1 to 4.
5. **A person the entry admits and the MCP server does not.** The two pods read the file a moment apart, or the
   airlock pod is wrong. Expected: the MCP server's silent empty result is relayed as any result and recorded as a
   `tool_call` with `rows` 0, never rows and never an error that says why. Test: Task 3 (`tool-server.json`), Task 9
   (`givenTheMcpServerDeniesALentCall_…`).

## File structure

`L/` is `libs/config/src/main/java/com/reportix/aisolate/config/`, `LT/` its tests'; `I/` is
`libs/identity/src/main/java/com/reportix/aisolate/identity/`, `IT/` its tests'; `R/` is
`libs/runtime-python/src/aisolate_runtime/`, `RT/` `libs/runtime-python/tests/`; `A/` is
`apps/airlock/src/main/java/com/reportix/aisolate/airlock/`, `AT/` its tests'; `T/` is
`apps/tool-server/src/main/java/com/reportix/aisolate/toolserver/`, `TT/` its tests'; `P/` is
`apps/airlock-python/src/aisolate_airlock/`, `PT/` `apps/airlock-python/tests/`; `S/` is
`apps/tool-server-python/src/aisolate_tool_server/`, `ST/` `apps/tool-server-python/tests/`; `B/` is
`apps/backend/src/main/java/com/reportix/aisolate/backend/`, `BT/` its tests'; `CC/` is `conformance/cases/`.

| Area | Files |
|---|---|
| The lent file | `L/Lent.java` (new), `R/lent.py` (new), `CC/lending/lent-file.json` (new), `apps/controller/…/render/LendingSecrets.java` |
| Gate 2's lending form | `I/Principal.java`, `R/admission.py`, `R/identity.py`, `CC/admission/airlock.json` |
| Gate 5's lending form | `T/application/GovernedToolsConfig.java`, `T/domain/GovernedQueryService.java`, `T/domain/LentSource.java` (new), `T/infrastructure/policy/PolicyConfig.java`, `S/governed.py`, `S/__main__.py`, `CC/admission/tool-server.json` |
| The line | `A/domain/chat/audit/{Borrower (new),ToolCallLine,AuditEvent,AuditSeal,AuditLog}.java`, `P/audit.py`, `P/seal.py`, `CC/audit/audit-event.schema.json`, `CC/audit/{tool-call-lent,refusal-lent}.json` (new), `CC/audit/sealing.json` |
| The backend | `B/domain/audit/AuditExport.java`, tests of `AuditLine`, `AuditService`, `AuditTextOpener` and `libs/audit-report` |
| The Java entry | `A/infrastructure/lending/{LendingPort,LendingGate}.java` (new), `A/infrastructure/config/{AirlockProperties,OwnTraceFilter}.java`, `A/application/LendingController.java` (new), `A/domain/airlock/AirlockAdmissionService.java`, `A/domain/door/{DoorCaller,DoorCalls}.java`, `A/infrastructure/door/DoorConfig.java`, `A/domain/chat/{McpToolClient,ExchangeTracing}.java`, `A/infrastructure/mcp/McpSyncToolClient.java`, `application.properties` |
| The Python entry | `P/lending.py` (new), `P/door.py`, `P/mcp_client.py`, `P/app.py`, `P/__main__.py`, `R/server.py` |
| The entry's cases | `CC/lending/entry.json` (new), `AT/conformance/LendingEntryConformanceTest.java` (new), `PT/conformance/test_lending_entry.py` (new) |
| Pages | `docs/security.md`, `docs/audit.md`, `docs/observability.md`, `docs/configuration.md`, `conformance/README.md`, and the pages that say nothing answers on 8082 |
| Chart | `aisolate/charts/aisolate`: `chart/templates/tests/reachability.yaml`, `chart/values.yaml`, its tests and generated files |
| The cluster check | `scripts/e2e-lending-entry.py` (new), `CONTRIBUTING.md` |

## Before Task 1

- [ ] `git fetch`; the branch is `feat/lending-side` off `origin/main`; when `origin/main` moved, rebase onto it.
- [ ] `cm progress show`, then `cm progress task start <n>` before each task and `cm progress task done <n>` once it
  is reviewed and committed.
- [ ] The three open merge requests of the repository are Renovate's (!37, !50, !58). When one of them merges first
  and touches a lock file this branch also touched, rebase and keep both.

---

### Task 1: The lent file and the lending form of gate 2, in Java *(guarantee: admission; the secrets)*

**Implementer:** Opus 5.5. **Reviewer:** Fable 5.2.

**Files:**
- Create: `L/Lent.java`, `LT/LentTest.java`, `LT/conformance/LentFileConformanceTest.java`,
  `CC/lending/lent-file.json`
- Modify: `I/Principal.java`, `IT/conformance/AdmissionConformanceTest.java`, `IT/PrincipalTest.java`,
  `CC/admission/airlock.json`, `apps/controller/src/main/java/com/reportix/aisolate/controller/render/LendingSecrets.java`,
  `apps/controller/src/test/java/com/reportix/aisolate/controller/render/RendererTest.java`,
  `conformance/README.md` (a row in the layout table, a section `## lending/lent-file.json`, and the lending cases in
  `## admission/airlock.json`)

**Interfaces:**
- Produces:

```java
/** What a chat version lends, as both of its pods read it from lent.json at each request. */
public record Lent(List<Entry> to) {
  public static final String FILE = "lent.json";
  public static final Lent NOTHING = new Lent(List.of());

  /** One borrowing airlock: its space, its id, the tools lent to it, the hash of the lending's secret. */
  public record Entry(String space, String airlock, List<String> tools, String secretSha256) {}

  /** The file of that directory; NOTHING for a null or blank directory and for any file parse refuses. Never throws. */
  public static Lent read(String dir);
  /** The file's text; NOTHING unless it is the controller's (below). Never throws. */
  public static Lent parse(String json);
  /** The entry whose hash is this secret's; empty unless the text is a secret and exactly one entry holds its hash. */
  public Optional<Entry> holderOf(String secret);
  /** The entry of that borrowing airlock; empty for null and for an airlock nothing is lent to. */
  public Optional<Entry> lentTo(String borrowingAirlock);
  /** Whether the text is 43 characters of A-Z a-z 0-9 - _ . */
  public static boolean isSecret(String text);
  /** Lowercase hex SHA-256 of the text's ASCII bytes. */
  public static String sha256Hex(String secret);
}
```

  and, in `Principal`:

```java
/** Admission at the lending entry and of a marked call: gate 2 with the lending in the place of every caller list. */
public Optional<AdmissionFailure> lendingAdmissionFailure(
    Collection<String> allowedRoles, Collection<String> allowedClients, Collection<String> testers);
```

**The file, to the line.** `parse` gives the entries only when the text is one JSON object whose `to` is an array of
objects, each with `space` and `airlock` strings that are not empty, `tools` an array of strings (an empty one lends
no tool), and `secretSha256` 64 characters of `0-9a-f`; no airlock in two entries and no hash in two entries. A member
it does not know is ignored, so a newer controller's file still reads. Any other text, an empty one included, is
`NOTHING` whole: no entry of a file that is not the controller's is believed. `read` gives `NOTHING` when the
directory is null or blank, the file is absent or cannot be read. Neither logs the text nor throws.

**`holderOf`, to the line.** `isSecret(secret)` first, so nothing but 43 known characters is ever hashed; then the
hash's ASCII bytes are compared with every entry's by `MessageDigest.isEqual`, every entry visited whether or not one
matched; the one match is the answer.

**The admission, to the line.** A token without an e-mail whose `azp` is exactly one of `allowedClients` is admitted,
roles not consulted. Any other token is admitted when one of its roles is in `allowedRoles`, exact, else `ROLE`; its
`azp` is not looked at, and a token without one is judged alike. Then a draft's testers, as the other two forms:
`TESTER`. It never answers `CLIENT`. `testers` has no overload that leaves it out.

- [ ] **Step 1: Write `CC/lending/lent-file.json`.** `secrets`: `workforce-cost` is
  `bGVuZGluZyBjb25mb3JtYW5jZSBzZWNyZXQgbm8uIDE` and `budget-view` is `bGVuZGluZyBjb25mb3JtYW5jZSBzZWNyZXQgbm8uIDI`
  (the base64url of the texts `lending conformance secret no. 1` and `… 2`, which the description says, so nobody
  takes them for a credential); their hashes are
  `da966880baf30464701ba6875687dd774c46a35183c5179db034eca508f22830` and
  `8c5eea4fac5973c35158bc015f536aa9fafd5fc80cba92799145b678464b73ba`. `file` is the text the controller writes for
  the two, compact and sorted by airlock:
  `{"to":[{"space":"finance","airlock":"budget-view","tools":["aggregate_records"],"secretSha256":"8c5e…"},{"space":"planning","airlock":"workforce-cost","tools":["read_records","count_records"],"secretSha256":"da96…"}]}`.
  A case has `secret` (a text, or null for none), optionally `file` (a text in the file's place, or null for no
  file), and `expect.holder`: `{space, airlock, tools}` or null. Cases, by id:

  | Id | Expect |
  |---|---|
  | `the-secret-of-one`, `the-secret-of-the-other` | each its entry, tools in the file's order |
  | `a-secret-nobody-holds` (43 characters, another value) | null |
  | `the-hash-as-the-secret` | null |
  | `a-trailing-space`, `a-trailing-line-break`, `a-leading-space` | null |
  | `42-characters`, `44-characters`, `with-padding` (`=` added), `standard-base64` (a `+`), `empty`, `none` | null |
  | `a-letter-beyond-ascii` (43 characters, one of them `é`) | null |
  | `no-file`, `empty-file`, `cut-short` (the file's first 60 characters), `not-json`, `a-list`, `to-an-object`, `to-absent` | null, with the right secret |
  | `entry-without-a-hash`, `hash-in-capitals`, `hash-of-63-characters`, `entry-without-tools`, `tools-a-string`, `a-tool-that-is-a-number`, `airlock-empty`, `space-absent` | null for **both** secrets: the whole file lends nothing |
  | `one-airlock-in-two-entries`, `one-hash-in-two-entries` | null for both secrets |
  | `an-unknown-member` (`"models": []` in an entry, `"v": 2` beside `to`) | the entry, as without it |
  | `tools-empty` | the entry, with no tool |

- [ ] **Step 2: Add the lending cases to `CC/admission/airlock.json`,** each marked `"lending": true` and judged by the
  lending form over the space's roles then the airlock's, the airlock's `clients` and the case's `testers`; its
  `callers` and `toolCallers` are not read. The description says so. Cases, on the file's airlocks:

  | Id | Airlock, token | Expect |
  |---|---|---|
  | `lending-role-through-a-client-on-no-list` | `tools`, `employee` through `workforce-chat` | admitted |
  | `lending-space-role` | `tools`, `ceo` through `workforce-chat` | admitted |
  | `lending-airlock-without-callers` | `no-callers`, `employee` | admitted |
  | `lending-token-without-azp` | `tools`, `employee`, no `azp` | admitted |
  | `lending-no-listed-role-through-a-caller` | `tools`, `intern` through `acme-chat` | `role` |
  | `lending-no-listed-role-through-a-tool-caller` | `tools`, `intern` through `agents` | `role` |
  | `lending-machine-client-listed` | `tools`, no e-mail, `azp` `knime` | admitted |
  | `lending-machine-client-not-listed` | `tools`, no e-mail, `azp` `reporting`, no role | `role` |
  | `lending-tool-caller-is-no-machine-client` | `tools`, no e-mail, `azp` `agents` (a tool caller, no client), no role | `role` |
  | `lending-person-through-a-machine-clients-azp` | `tools`, an e-mail, `azp` `knime`, `intern` | `role` |
  | `lending-star-client-is-no-wildcard` | `star-client`, no e-mail, `azp` `knime` | `role` |
  | `lending-star-role-is-no-wildcard` | `star-role`, `employee` | `role` |
  | `lending-draft-tester` | `tools`, `testers` with the token's e-mail | admitted |
  | `lending-draft-anyone-else`, `lending-draft-machine-client` | `tools`, `testers` without it | `tester` |
  | `lending-draft-no-role` | `tools`, `intern`, `testers` with the token's e-mail | `role` |

- [ ] **Step 3: Write the runners.** `LentFileConformanceTest`
  (`givenALentFileAndASecret_whenAsked_thenTheEntryThatHoldsItOrNone`: the case's file written into a temporary
  directory, or not written for null, then `Lent.read(dir).holderOf(secret)`). In `AdmissionConformanceTest` a third
  method source and test, `givenClaimsAndAirlockLists_whenAdmittedAtTheLendingEntry_thenAdmittedOrRefusedForTheExpectedReason`,
  and the two existing sources leave the lending cases out: a case is the chat's, the door's or the entry's, by the
  JSON value `true` of `door` or `lending` alone.
- [ ] **Step 4: Write `LentTest` and add to `PrincipalTest`:**
  - `givenADirectoryThatIsNullOrBlank_whenRead_thenNothing`;
    `givenAFileReplaced_whenReadAgain_thenTheNewFile` (no cache);
    `givenAnyText_whenParsed_thenItNeverThrows` (parameterized over `null`, 1 MiB of `{`, a lone surrogate, `"to": null`);
  - `givenASecretsHash_whenComputed_thenTheControllersOwn`: `Lent.sha256Hex` of the first secret above is the first
    hash above;
  - `givenALendingAdmission_whenItRefuses_thenNeverForTheClient` (every case of Step 2 through the method: the answer
    is never `CLIENT`).
  - in the controller's `RendererTest`, `givenALending_whenItsLentFileIsRendered_thenTheReaderHoldsTheSameEntries`:
    the `lent.json` the controller renders for a lending, read by `Lent.parse`, gives the borrower, its tools in
    order, and `holderOf(<the lending's secret>)` that entry. The writer's record stays `LendingView.Lent`; this test
    is what keeps the two in step.
- [ ] **Step 5: Run** `./gradlew :libs:config:test --tests '*Lent*' :libs:identity:test --tests '*Admission*' --tests '*PrincipalTest'`
  → FAIL (no such class, no such method).
- [ ] **Step 6: Implement.** `LendingSecrets.sha256Hex` and `isSecret` return `Lent`'s; their tests stay as they are.
- [ ] **Step 7: Run** `./gradlew :libs:config:test :libs:identity:test :apps:controller:test` → PASS.
- [ ] **Step 8: Commit** `feat: the lent file's reader and the lending form of gate 2`.

### Task 2: The lent file and the lending form of gate 2, in Python *(guarantee: admission; the secrets)*

**After:** Task 1

**Implementer:** Opus 5.5. **Reviewer:** Fable 5.2.

**Files:**
- Create: `R/lent.py`, `RT/test_lent.py`, `RT/conformance/test_lent_file.py`
- Modify: `R/admission.py`, `R/identity.py`, `RT/test_admission.py`

**Interfaces:**
- Consumes: `CC/lending/lent-file.json` and the lending cases of `CC/admission/airlock.json` (Task 1).
- Produces, in `aisolate_runtime.lent`: `FILE = "lent.json"`; `Entry(space: str, airlock: str, tools: tuple[str, ...],
  secret_sha256: str)` and `Lent(to: tuple[Entry, ...] = ())`, both frozen, with `Lent.holder_of(secret: str | None)
  -> Entry | None` and `Lent.lent_to(airlock: str | None) -> Entry | None`; `read(directory: str | None) -> Lent`;
  `parse(text: str | None) -> Lent`; `is_secret(text) -> bool`; `sha256_hex(secret: str) -> str`. In `admission`:
  `lending_failure(email, azp, roles, allowed_roles, clients=(), *, testers) -> Failure | None`. In `identity`:
  `Principal.lending_admission_failure(allowed_roles, clients=(), *, testers)`.

The rules are Task 1's, to the line: the file whole or nothing; `is_secret` before any hashing, by an explicit ASCII
class and `fullmatch`, never `\w` nor `isalnum`; `hmac.compare_digest` over every entry; nothing raised, nothing
logged. A JSON value Python reads and Java does not, or the other way (`NaN`, a number of 1,001 digits), needs no rule
of its own: such a file is not the controller's in either.

- [ ] **Step 1: Write the runners** (`test_given_a_lent_file_and_a_secret_when_asked_then_the_entry_that_holds_it_or_none_as_java`;
  in `test_admission.py`, `test_given_conformance_claims_when_admitted_at_the_lending_entry_then_as_java`, the two
  existing tests leaving the lending cases out) and `test_lent.py`, the Python twins of Task 1's Step 4, with
  `test_given_testers_left_out_when_lending_admission_asked_then_the_call_fails_at_once` beside the existing one.
- [ ] **Step 2: Run** `uv run --directory libs/runtime-python pytest tests/conformance/test_lent_file.py tests/test_admission.py tests/test_lent.py`
  → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `uv run --directory libs/runtime-python pytest` → PASS.
- [ ] **Step 5: Commit** `feat: the lent file's reader and the lending form of gate 2, in Python`.

### Task 3: Gate 5's lending form in the Java MCP server *(guarantee: admission; authorization)*

**After:** Task 1

**Implementer:** Opus 5.5. **Reviewer:** Fable 5.2.

**Files:**
- Create: `T/domain/LentSource.java`
- Modify: `T/application/GovernedToolsConfig.java`, `T/domain/GovernedQueryService.java`,
  `T/infrastructure/policy/PolicyConfig.java`, `apps/tool-server/src/main/resources/application.properties`
  (`aisolate.lending.dir=${AISOLATE_LENDING_DIR:}`), `CC/admission/tool-server.json`, `conformance/README.md`
  (`## admission/tool-server.json`)
- Test: `TT/conformance/ToolServerAdmissionConformanceTest.java`, `TT/application/GovernedToolsIntegrationTest.java`,
  `TT/application/GovernedToolsConfigTest.java`

**Interfaces:**
- Consumes: `Lent.read`, `Lent.lentTo`, `Principal.lendingAdmissionFailure` (Task 1).
- Produces: `@FunctionalInterface interface LentSource { Lent read(); }`, its bean reading
  `Lent.read(<aisolate.lending.dir>)` at each call; `public static String GovernedToolsConfig.readBorrower(Map<?, ?> meta)`
  (the value of `borrower` when it is a `String` that is not empty, else null);
  `GovernedQueryService.call(UserToken user, String airlockId, String version, String revision, boolean door, String borrower, String toolName, Map<String, Object> arguments)`.
  The relayed `_meta` the airlocks send (Tasks 9 and 10) is `{airlock, version, revision, borrower}`.

**`admits`, to the line.** The one method changes, and nothing else of the server:

1. `borrower != null && door`: false. No airlock pod sends both.
2. `borrower != null`: true only when `caller.lendingAdmissionFailure(access.roles(), access.clients(), policy.testers())`
   is empty, **and** `policy.tools().contains(toolName)`, **and** the entry `lent.read().lentTo(borrower)` exists and
   its tools contain `toolName`. `access.callers()` and `access.toolCallers()` are not read on this branch.
3. Otherwise as today: the door's form for `door`, the question's without.

The file is read only on branch 2, after the pin found a policy, so a call without the mark costs no read. A refused
call is the silent empty result and one `denied` count, as any refused call; the metric's labels name no mark.

- [ ] **Step 1: Extend `CC/admission/tool-server.json`.** A top-level `lent`, the pod's file as an object:
  `{"to":[{"space":"finance","airlock":"budget-view","tools":["aggregate_records"],"secretSha256":"8c5e…"},{"space":"planning","airlock":"workforce-cost","tools":["read_records","export_payslips"],"secretSha256":"da96…"}]}`;
  a case may carry a `lent` of its own in its place. The description gains the lending form and says that the file is
  the pod's, as in a cluster a pod serves one version. Cases, the expected result of a refused one in the file's form:

  | Id | Pin, token, mark, tool | Expect |
  |---|---|---|
  | `lending-admitted` | `founders-finance/v1`, `ceo` through `workforce-chat`, `borrower: workforce-cost`, `export_payslips` | admitted |
  | `lending-without-the-mark-is-judged-by-callers` | the same without the mark | denied |
  | `lending-tool-lent-to-another-airlock` | the same with `borrower: budget-view` | denied |
  | `lending-airlock-nothing-is-lent-to` | the same with `borrower: nobody` | denied |
  | `lending-tool-lent-and-not-listed-by-the-version` | `hr-assistant/v1`, `employee`, `workforce-cost`, `export_payslips` | denied |
  | `lending-tool-listed-and-not-lent` | `hr-assistant/v1`, `employee`, `workforce-cost`, `aggregate_records` | denied |
  | `lending-no-role` | `hr-assistant/v1`, `intern` through `acme-chat`, `workforce-cost`, `read_records` | denied |
  | `lending-machine-client-of-the-lending-airlock` | `hr-assistant/v1`, no e-mail, `azp` `knime`, `workforce-cost`, `read_records` | admitted |
  | `lending-machine-client-it-does-not-list` | the same with `azp` `reporting` | denied |
  | `lending-and-door-marks-together` | `lending-admitted` with `door: true` too, through `agents` | denied |
  | `lending-mark-true`, `-number`, `-object` (`{"airlock":"workforce-cost"}`), `-empty-string`, `-null` | `lending-admitted`'s token and pin | denied: no mark, and `workforce-chat` is no caller |
  | `lending-mark-that-is-no-mark-is-a-question` | `founders-finance/v1`, `ceo` through `acme-chat`, `borrower: true`, `export_payslips` | admitted, by `callers` |
  | `lending-another-revision` | `lending-admitted` at `fedcba987654` | denied, the metric's airlock and version `none` |
  | `lending-draft-tester`, `lending-draft-person-who-is-no-tester` | `hr-assistant/trial`, `workforce-cost`, `read_records` | admitted; denied |
  | `lending-nothing-lent` | `lending-admitted` with the case's `lent` `{"to":[]}` | denied |
  | `lending-file-not-the-controllers` | `lending-admitted` with the case's `lent` holding an entry without a hash | denied |

- [ ] **Step 2: Extend the runner:** the mark read by `GovernedToolsConfig.readBorrower`, as the door's is by
  `readDoor`; the service built with `() -> Lent.parse(<the case's or the file's lent as text>)`. Add to
  `GovernedToolsConfigTest` a parameterized `givenABorrowerInMeta_whenRead_thenANonEmptyStringAlone`.
- [ ] **Step 3: Add to `GovernedToolsIntegrationTest`** (the real server over HTTP, a real `lent.json` in a temporary
  directory named by `aisolate.lending.dir`):
  - `givenALentTool_whenAMarkedCallComes_thenTheRulesApplyAsForAQuestion`: the same person, the same tool and
    arguments, once without the mark through a caller and once with it through a client on no list: the two results
    are equal text for text, `rules` and `obligations_hash` included;
  - `givenTheLendingWithdrawn_whenTheFileIsRewritten_thenTheNextMarkedCallIsDeniedWithoutARestart`;
  - `givenNoLendingDirectory_whenAMarkedCallComes_thenDenied`.
- [ ] **Step 4: Run** `./gradlew :apps:tool-server:test --tests '*AdmissionConformanceTest' --tests '*GovernedTools*'`
  → FAIL.
- [ ] **Step 5: Implement.** The class comments of `GovernedQueryService`, `GovernedToolsConfig` and `Policy` name the
  third form.
- [ ] **Step 6: Run** `./gradlew :apps:tool-server:test` → PASS.
- [ ] **Step 7: Commit** `feat: the Java MCP server admits a lent call by the lending, in the place of the callers`.

### Task 4: Gate 5's lending form in the Python MCP server *(guarantee: admission; authorization)*

**After:** Task 2, Task 3

**Implementer:** Opus 5.5. **Reviewer:** Fable 5.2.

**Files:**
- Modify: `S/governed.py`, `S/__main__.py`
- Test: `ST/conformance/test_tool_admission.py`, `ST/test_app.py`, `ST/test_startup.py`

**Interfaces:**
- Consumes: `aisolate_runtime.lent.read`, `Lent.lent_to`, `Principal.lending_admission_failure` (Task 2); the cases
  of Task 3.
- Produces: `PolicySource.borrower(meta) -> str | None` (a `str` that is not empty, else None);
  `GovernedQueries(policies, catalog, rule_sets, database, roles_claim=…, lent: Callable[[], Lent] = <nothing lent>)`;
  `__main__.start` passes `lambda: lent.read(env.get("AISOLATE_LENDING_DIR"))`.

`_answer` follows Task 3's three branches to the line, in the same order, the file read on the second alone.

- [ ] **Step 1: Extend the runner** for the mark and the `lent` of the file or the case, and add to `test_app.py` the
  twins of Task 3's Step 3 over the real ASGI callable (`…_then_the_rules_apply_as_for_a_question`,
  `…_then_the_next_marked_call_is_denied_without_a_restart`, `…_no_lending_directory_…`), and to `test_startup.py`
  `test_given_a_lending_directory_when_the_server_starts_then_it_reads_the_file_at_each_marked_call`.
- [ ] **Step 2: Run** `uv run --directory apps/tool-server-python pytest tests/conformance/test_tool_admission.py tests/test_app.py tests/test_startup.py`
  → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `uv run --directory apps/tool-server-python pytest` → PASS.
- [ ] **Step 5: Commit** `feat: the Python MCP server admits a lent call by the lending, in the place of the callers`.

### Task 5: The line's `borrower`, in the schema and the Java airlock *(guarantee: what is stored and what leaves in clear)*

**Implementer:** Opus 5.5. **Reviewer:** Fable 5.2.

**Files:**
- Create: `A/domain/chat/audit/Borrower.java`, `CC/audit/tool-call-lent.json`, `CC/audit/refusal-lent.json`
- Modify: `A/domain/chat/audit/ToolCallLine.java`, `AuditEvent.java`, `AuditSeal.java`, `AuditLog.java`, every
  `new AuditEvent(` and `new ToolCallLine(` (the new component is null there), `CC/audit/audit-event.schema.json`,
  `CC/audit/sealing.json`, `conformance/README.md` (`## audit/`, `## audit/sealing.json`)
- Test: `AT/domain/chat/AuditConformanceTest.java`, `AT/domain/chat/audit/{AuditLogTest,AuditSealTest,SealingConformanceTest}.java`

**Interfaces:**
- Produces: `record Borrower(String space, String airlock, String version)` in `domain.chat.audit`, written with
  those three keys in that order (the line's field; `AirlockDocument.Borrower` is the document's entry and stays
  what it is); `ToolCallLine` and `AuditEvent` each gain the component `Borrower borrower` right after `client`, left out of
  the line when null; `AuditEvent.lendingRefusal(Instant ts, String traceId, String space, String airlock, String version, String revision, String user, String client, Borrower borrower, String tool, Map<String, Object> args, String reason, long durationMs)`,
  a door refusal's line with `borrower` and always its one tool entry; the constants `AuditLog.LENDING_CALLS`
  (`aisolate.lending.calls`) and `AuditLog.LENDING_REFUSALS` (`aisolate.lending.refusals`).

**The line, to the line.**

- A lent call: `ts, event, trace_id, space, airlock, version, revision, user, client, borrower, text, outcome, tools,
  duration_ms`, and `sealed` last when sealed. A refused one: `ts, event, trace_id, space, airlock, version, revision,
  user, client, borrower, conversation, text, question, answer, outcome, reason, tools, evidence, verifiers, figures,
  grounding, model, duration_ms`, sealed as a door refusal is.
- `AuditSeal.textFollows`: `conversation` when the line has the key, else `borrower` when it has it, else `client`.
  `seal`'s additional authenticated data is unchanged: `borrower` is in none.
- `AuditLog.count`: a `ToolCallLine` with a borrower counts in `LENDING_CALLS` by `airlock`, `version`, `borrower`
  (its airlock), `tool`, `outcome`, and not in `DOOR_CALLS`; a refusal with a borrower counts as today and once in
  `LENDING_REFUSALS` by `airlock`, `version`, `borrower`, `reason`.
- The schema: a property `borrower` after `client`, an object with exactly `space`, `airlock` and `version` (the
  version label's pattern), required by no kind; `false` on an `exchange`; and two rules: a line that has it has no
  `format` and no `caller_system_text`; a `refusal` that has it has its reason among `role`, `tester`, `tool`, `limit`
  and exactly one tool entry. The description states the key order above.

- [ ] **Step 1: Write the two example lines,** each one line as `tool-call.json` is: `tool-call-lent.json`, the call of
  `eric@example.com` through the client `workforce-chat` to `read_headcount` of `acme/hr-contracts/v2`, `borrower`
  `{"space":"planning","airlock":"workforce-cost","version":"v1"}`, answered with one row; `refusal-lent.json`, the
  same call by `jasmine@example.com`, refused `role`, its tool entry the name and the arguments alone.
- [ ] **Step 2: Change the schema,** and add to `sealing.json` one case in the file's own form: a `tool_call` line with
  `borrower` seals to a line whose `text` follows `borrower`, whose `borrower` is readable, and whose parts open
  under the additional authenticated data of the same line without it.
- [ ] **Step 3: Extend the tests.** `AuditConformanceTest`: the two examples join its list, and `borrower` joins the
  keys a line may leave off (`format`, `caller_system_text`). `AuditSealTest`:
  `givenALineWithABorrower_whenClearedOrSealed_thenTextFollowsIt`, and
  `givenASealedLentCall_whenItsBorrowerIsChanged_thenItsPartsStillOpen` (it is readable and unbound, as the schema
  says; the chain, not the seal, protects it). `AuditLogTest`:
  `givenALentCall_whenRecorded_thenCountedByBorrowerAndNotAtTheDoor`,
  `givenARefusedLentCall_whenRecorded_thenCountedAsARefusalAndByBorrower`,
  `givenADoorsLineWithoutABorrower_whenWritten_thenItsBytesAreAsBeforeTheField` (the existing door examples, byte for
  byte), `givenASealingPodWithoutTheKey_whenALentCallIsRecorded_thenNothingIsWrittenAndTheDropIsCounted`.
- [ ] **Step 4: Run** `./gradlew :apps:airlock:test --tests '*Audit*' --tests '*Sealing*'` → FAIL.
- [ ] **Step 5: Implement.**
- [ ] **Step 6: Run** `./gradlew :apps:airlock:test` → PASS.
- [ ] **Step 7: Commit** `feat: borrower on a lent call's audit line and on its refusal`.

### Task 6: The line's `borrower` in the Python airlock *(guarantee: what is stored and what leaves in clear)*

**After:** Task 5

**Implementer:** Opus 5.5. **Reviewer:** Fable 5.2.

**Files:**
- Modify: `P/audit.py`, `P/seal.py`
- Test: `PT/conformance/test_audit.py`, `PT/conformance/test_sealing.py`, `PT/test_seal.py`, `PT/test_audit_sink.py`

**Interfaces:**
- Consumes: the schema, the two examples and the sealing case of Task 5.
- Produces: `audit.borrower(space, airlock, version) -> dict` (those keys, that order);
  `audit.tool_call_line(…, duration_ms, *, borrower: dict | None = None)` and
  `audit.lending_refusal(ts, trace_id, space, airlock, version, revision, user, client, borrower, tool, args, reason, duration_ms) -> dict`,
  each with `borrower` right after `client`; the counters `audit.LENDING_CALLS` (`aisolate_lending_calls`, labels
  `airlock, version, borrower, tool, outcome`) and `audit.LENDING_REFUSALS` (`aisolate_lending_refusals`, labels
  `airlock, version, borrower, reason`).

Task 5's four rules hold to the line: the key order, `seal._text_follows`, the additional authenticated data
unchanged, and `AuditLog._count`.

- [ ] **Step 1: Extend the tests:** the two examples in `EXAMPLES`; the optional key in the runner's `held`; the
  sealing case; the Python twins of Task 5's Step 3.
- [ ] **Step 2: Run** `uv run --directory apps/airlock-python pytest tests/conformance/test_audit.py tests/conformance/test_sealing.py tests/test_seal.py tests/test_audit_sink.py`
  → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `uv run --directory apps/airlock-python pytest` → PASS.
- [ ] **Step 5: Commit** `feat: borrower on a lent call's audit line, in the Python airlock`.

### Task 7: The backend keeps and prints `borrower` *(guarantee: what is stored)*

**After:** Task 5

**Implementer:** Opus 5.5. **Reviewer:** Fable 5.2.

**Files:**
- Modify: `B/domain/audit/AuditExport.java`
- Test: the tests of `AuditLine`, of the ingest (`AuditService`), of `AuditTextOpener` and of `AuditExport` under `BT/`,
  and `libs/audit-report/src/test/java/com/reportix/aisolate/auditreport/AuditReportTest.java`

**Interfaces:**
- Consumes: `CC/audit/tool-call-lent.json`, `CC/audit/refusal-lent.json` (Task 5).
- Produces: nothing a later task reads. The ingest already stores a line's readable fields as the pod wrote them, so
  this task pins that and prints the field.

- [ ] **Step 1: Write the tests.**
  - `givenASealedLentCallOrItsRefusal_whenIngested_thenStoredChainedAndAnsweredWithItsBorrower`: each example, sealed
    by the test as a pod seals it, is taken with the version's ingest token; the stored body holds `borrower` as
    written; `GET /v1/audit/events/{id}` answers it in the line's readable part; `GET /v1/audit/verify` of that
    airlock holds.
  - `givenALentCallInClear_whenASealingInstallIsAsked_thenRefusedAsAnyClearLine` (`text: sealed is required`).
  - `givenASealedLentCall_whenOpened_thenItsArgumentsAreReadAndItsBorrowerIsAsStored` (`AuditTextOpener.clear`).
  - `givenALentCall_whenExportedAsPdf_thenItsBlockNamesTheBorrower`: a line `Borrower` reading
    `planning/workforce-cost/v1` after `User`; and none for a line without the field, nor for one whose `borrower` is
    not an object of three strings, which prints nothing of it.
  - In `AuditReportTest`: `givenALentCallAndItsRefusal_whenReported_thenTheCallIsLeftOutAndTheRefusalIsARefusal`:
    the report reads exchanges and refusals alone, so a lent call adds no row, as a call at the door adds none.
- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*Audit*' :libs:audit-report:test` → FAIL (the PDF's
  field; the others pass at once and stay as pins).
- [ ] **Step 3: Implement** the PDF's field.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test :libs:audit-report:test` → PASS.
- [ ] **Step 5: Commit** `feat: the backend keeps a lent call's borrower and the PDF report names it`.

### Task 8: The Java entry: the port, the secret and the 404 *(guarantee: the network paths; the secrets)*

**After:** Task 1

**Implementer:** Opus 5.5. **Reviewer:** Fable 5.2.

**Files:**
- Create: `A/infrastructure/lending/LendingPort.java`, `A/infrastructure/lending/LendingGate.java`
- Modify: `A/infrastructure/config/AirlockProperties.java`, `A/infrastructure/config/OwnTraceFilter.java`,
  `apps/airlock/src/main/resources/application.properties` (`aisolate.lending.dir=${AISOLATE_LENDING_DIR:}`,
  `aisolate.lending.port=8082`)
- Test: `AT/application/LendingPortTest.java` (new), `AT/infrastructure/lending/LendingGateTest.java` (new),
  `AT/infrastructure/config/OwnTraceFilterTest.java` (new), `AT/infrastructure/config/AirlockPropertiesTest.java`

**Interfaces:**
- Consumes: `Lent.read`, `Lent.holderOf` (Task 1).
- Produces: `AirlockProperties.Lending(String dir, @DefaultValue("8082") int port)` as the record's last component;
  and

```java
/** Check 1 of the lending entry: which borrowing airlock a request on the lending port is proven to come from. */
public final class LendingGate {
  public static final String PATH = "/lending/mcp";
  public static final String SECRET_HEADER = "AIsolate-Lending";
  public static final String VERSION_HEADER = "AIsolate-Borrowing-Version";

  /** The entry the request's secret proves, decided once per request and kept on it; empty off the lending port. */
  public Optional<Lent.Entry> proven(HttpServletRequest request);
  /** Whether the request came in on the lending port. */
  public boolean onPort(HttpServletRequest request);
  /** The 404 of Decision 2, written whole. */
  public static void notFound(HttpServletResponse response) throws IOException;
}
```

  `LendingPort` is the configuration that makes the connector (`lendingConnector`, on virtual threads as the pod's
  own when they are on), the gate and the filter. None of the three exists when `aisolate.lending.dir` is blank.

**The filter, to the line.** Ordered `Ordered.HIGHEST_PRECEDENCE + 10`: after `OwnTraceFilter` and the server's
observation, before Spring Security, so no token is read first. The path is the one the container decoded
(`getServletPath()` and `getPathInfo()`), never the raw URI.

1. Off the lending port: the path `/lending/mcp` is `notFound`; every other request goes on untouched.
2. On the lending port: `gate.proven(request)` empty is `notFound`; a path other than `/lending/mcp` is `notFound`;
   else the request goes on, to Spring Security's 401 and then the controller (Task 9).

**`proven`, to the line.** Off the lending port: empty. `Collections.list(request.getHeaders(SECRET_HEADER))` of a size
other than one: empty. Else `Lent.read(dir).holderOf(value)`. The answer, an entry or none, is stored in a request
attribute and answered from it when asked again, so the trace filter and the port filter judge one reading of the
file. The value is never logged, never put in an attribute, an exception or a span.

What the connector refuses before any filter runs (a request line it cannot read, headers beyond its bound) is the
connector's own answer, as on the pod's own port: it reads no secret and no file. The Python server's is uvicorn's.

**`OwnTraceFilter`, to the line.** It asks the gate, when there is one, whether the request is proven. For a proven
request `traceparent` and `tracestate` are passed through and every other header it hides stays hidden; for any other
request it is as today.

- [ ] **Step 1: Write `LendingPortTest`,** a pod over `ChatEndpointSecurityTest.Documents`, as `DoorEndpointSecurityTest` is, with `aisolate.lending.dir` a temporary
  directory holding `lent-file.json`'s `file` and `aisolate.lending.port=0`; the lending port is the connector's
  `getLocalPort()`; real tokens as `DoorEndpointSecurityTest` takes them:
  - `givenNoSecret_whenAnythingIsAskedOnTheLendingPort_thenTheSame404AndNoLine`, parameterized over GET, POST, DELETE
    and OPTIONS and over `/lending/mcp`, `/`, `/v1/airlocks`, `/actuator/health`,
    `/.well-known/oauth-protected-resource`, the version's chat path and its door's: the status, the content type and
    the body of Decision 2, no `WWW-Authenticate` and no `x-aisolate-revision`;
  - **`givenASecretThePodHoldsNoHashOf_whenAsked_then404WhateverTheToken`**, over no token, a token the pod would
    refuse and a person's valid one: 404 each, never 401. This is the test that fails when the token is looked at
    first;
  - `givenTheSecretInANearForm_whenAsked_then404`: its hash, a trailing space, 44 characters, the header twice (right
    then wrong, and wrong then right);
  - `givenTheRightSecret_whenAnotherPathIsAskedOnTheLendingPort_then404`;
  - `givenTheRightSecretAndNoToken_whenTheEntryIsAsked_then401WithTheChatsChallenge`;
  - `givenTheRightSecretUnderAnotherCaseOfTheHeadersName_whenAsked_thenProven` (it reaches the 401);
  - `givenTheChatPort_whenTheLendingPathIsAsked_then404WithOrWithoutTheSecretAndTheToken`: a lending's secret opens
    nothing on the port the Ingress reaches;
  - `givenTheLentFileRewritten_whenAskedAgain_thenTheNewFileDecides`: an entry removed is 404 at the next request, one
    added is proven at the next (Review Focus 1);
  - `givenNoLentFileOrOneThatIsNotTheControllers_whenAsked_then404` (Review Focus 4);
  - `givenTheChatAndTheDoor_whenAskedOnTheirPort_thenAsBefore`: one question's and one door call's status, unchanged.
- [ ] **Step 2: Write** `LendingGateTest` (mock requests: the port, the header's count, the attribute's reuse: the file
  is read once for two calls on one request), `OwnTraceFilterTest`
  (`givenAProvenRequest_whenFiltered_thenItsTraceparentAndTracestateAloneAreKept`;
  `givenAnUnprovenRequestOnTheLendingPort_whenFiltered_thenEveryTraceHeaderIsHidden`;
  `givenARequestOnTheChatPortWithALendingsSecret_whenFiltered_thenEveryTraceHeaderIsHidden`), and in
  `AirlockPropertiesTest` `givenNoLendingDirectory_whenThePodStarts_thenNoLendingPortGateOrFilter` (the context holds
  no `lendingConnector`) and the port's default, 8082.
- [ ] **Step 3: Run** `./gradlew :apps:airlock:test --tests '*LendingPortTest' --tests '*LendingGateTest' --tests '*OwnTraceFilterTest' --tests '*AirlockPropertiesTest'`
  → FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run** `./gradlew :apps:airlock:test` → PASS (with no controller yet, a proven request with a token is
  the pod's answer to a path nothing serves; Task 9 gives it one).
- [ ] **Step 6: Commit** `feat: the lending port of the Java airlock, closed to all but a lending's secret`.

### Task 9: The Java entry: the checks, the relay and the line *(guarantee: admission; authorization; no lent call without its record)*

**After:** Task 1, Task 3, Task 5, Task 8

**Implementer:** Opus 5.5. **Reviewer:** Fable 5.2.

**Files:**
- Create: `A/application/LendingController.java`, `CC/lending/entry.json`,
  `AT/conformance/LendingEntryConformanceTest.java`, `AT/application/LendingEntryIntegrationTest.java`,
  `AT/application/SealedLendingIntegrationTest.java`
- Modify: `A/domain/airlock/AirlockAdmissionService.java`, `A/domain/door/DoorCaller.java`,
  `A/domain/door/DoorCalls.java`, `A/infrastructure/door/DoorConfig.java`, `A/domain/chat/McpToolClient.java`,
  `A/infrastructure/mcp/McpSyncToolClient.java`, `A/domain/chat/ExchangeTracing.java`,
  `AT/support/FakeToolClient.java` (it records a relay's borrower), `conformance/README.md` (`## lending/entry.json`)
- Test: also `AT/infrastructure/mcp/McpSyncToolClientTest.java`, `AT/infrastructure/door/DoorConfigTest.java`,
  `AT/domain/airlock/AirlockAdmissionServiceTest.java`

**Interfaces:**
- Consumes: `LendingGate.proven`, `notFound`, `VERSION_HEADER` (Task 8); `Borrower`, `AuditEvent.lendingRefusal`,
  `ToolCallLine`'s `borrower` (Task 5); `Principal.lendingAdmissionFailure` (Task 1); the relayed `_meta` of Task 3.
- Produces:
  - `DoorCaller(Admitted admitted, Principal user, Instant began, Map<String, Object> arguments, Borrower borrower)`,
    `borrower` null at the door;
  - `McpToolClient.relayLent(String toolName, Map<String, Object> arguments, AirlockDefinition airlock, String borrower)`:
    `relay` with `_meta.borrower` in the place of `door`;
  - `DoorConfig.Doors.lent(AirlockDefinition airlock, List<String> lent)`: a door for one request, its tools those of
    `lent` that `airlock.tools()` holds, in `lent`'s order, never kept; `Door.addTools()` asks the MCP server nothing
    when it has no tool to add;
  - `DoorConfig.Door.answered(DoorRequest request, CallToolResult result)`: the JSON-RPC answer, as `answer` gives
    one, of a call the entry answers itself, written by the SDK's mapper;
  - `DoorCalls.refuseSilently(DoorCaller caller, String tool, Map<String, Object> arguments, String reason)`: the
    refusal's line, then the empty result of Decision 4; `DoorCalls.emptyEvidence(String revision)`;
  - in `AirlockAdmissionService`: `Optional<AirlockDefinition> lender()` (the one chat version this pod serves; empty
    when it serves none, several or a gateway); `boolean admitsLent(AirlockDefinition lender, Jwt userToken)` (check 3
    alone: no buffer, no key, no line); `LentAdmission admitLentCall(AirlockDefinition lender, Jwt userToken)` with
    `record LentAdmission(Admitted admitted, String refused)`, `refused` null or `role` or `tester`;
  - `ExchangeTracing.lending(String spaceId, String airlockId, String version, String borrower, CheckedCallable body)`.

**The controller, to the line.** `@PostMapping(value = LendingGate.PATH, consumes = "application/json")`, present with
the lending port alone. In this order, each step ending the request where it refuses:

| # | Step | Refusal | Line |
|---|---|---|---|
| 1 | `gate.proven(request)` (the filter decided it; asked again here so the controller holds without the filter) and `admission.lender()` | `notFound` | none |
| 2 | `AIsolate-Borrowing-Version`, given once, a version label (`Names.VERSION_LABEL`) | 400, Decision 6's detail | none |
| 3 | the body's bound, `MCP-Protocol-Version`, `DoorRequest.parse`: the door's own three | 413, 400, 400, as the door | none |
| 4 | a notification | 202, nothing asked | none |
| 5 | a method other than `initialize`, `tools/list`, `tools/call` | `-32601` | none |
| 6 | `initialize` | the handshake, from `doors.lent(lender, List.of())` | none |
| 7 | `tools/list`: `admitsLent`; a person not admitted gets `doors.lent(lender, List.of())`, the admitted `doors.lent(lender, entry.tools())`; then `addTools()` | `-32603` when the listing fails | none |
| 8 | `tools/call`: `admitLentCall`: the buffer, then the key, then check 3 | 503 `audit unavailable` twice; then `refuseSilently` | none, none, `refusal` `role` or `tester` |
| 9 | the listing of `doors.lent(lender, entry.tools())` | `-32603` | none |
| 10 | `door.serves(tool)` | `calls.refuse(…, "tool")`, `-32602` `Unknown tool: <name>` | `refusal` `tool` |
| 11 | `limit.tryAcquire(sub)`, the door's bean | `calls.refuse(…, "limit")`, `-32000` | `refusal` `limit` |
| 12 | `door.answer(caller, request)`: the SDK calls the tool's handler, `DoorCalls.call` | the door's fixed sentences | `tool_call` |

Steps 4 to 12 run inside `tracing.lending(…)`. A failure after step 3 that is none of these is the door's 500, logged
by its type alone. The Spring chain answers before the controller as it does for the door: 401 without a valid token,
405 for another method, 415 for another body type.

**What the rest does, to the line.**

- `admitLentCall`: `auditLog.accepting()` false throws `AuditUnavailableException`; then the key by the token's `sub`,
  `AuditKeyUnavailableException` as `AuditUnavailableException`; then
  `user.lendingAdmissionFailure(lender.access().roles(), lender.access().clients(), lender.testers())`. It reads
  neither `callers()` nor `toolCallers()`, writes no line, and reports to the `admission` span as `admit` does.
- `DoorCalls.call`: a caller with a borrower is relayed by `relayLent(tool, sent, airlock, borrower.airlock())` and
  recorded with the borrower; one without is as today. `refuse` writes `AuditEvent.lendingRefusal` for a caller with a
  borrower. `refuseSilently` never relays.
- `McpSyncToolClient.relayLent`: the pin and `borrower`; never `door`. The caller's own `_meta` is not read: the SDK
  is handed `Door.wire(request)`, as at the door.
- The line's `client` is the token's `azp` and its `user` the e-mail, or the `sub` of a token without one, as at the
  door; `borrower` is `new Borrower(entry.space(), entry.airlock(), <the stated version>)`.

- [ ] **Step 1: Write `CC/lending/entry.json`,** in `door.json`'s form and with its `token`, `public_url`,
  `tool_server` and `limit` (2 a minute on one pod). `version`: `hr-acme/hr-contracts/v2`, roles `employee` and `ceo`,
  `callers` `["acme-chat"]`, `clients` `["reporter"]`, `toolCallers` `["agents"]`, tools `read_records`,
  `aggregate_records`, `count_records`. `secrets` as `lent-file.json`'s. `lent`, the file's text: `budget-view` of
  `finance` is lent `aggregate_records`; `workforce-cost` of `planning` is lent `read_records`, `count_records` (which
  the MCP server does not list) and `read_all_records` (which the version does not list). A case has `claims`,
  `secret` (default `workforce-cost`'s; null: no header), `borrowing_version` (default `v1`; null: no header), and may
  replace `lent` (null: no file), `testers`, `answers` or `listing`; a request has `at` (`entry` by default, `door`,
  or `chat-port` for the lending path on the chat port), may rewrite `lent` before it is sent, and may give the
  secret's header twice (`secrets: [a, b]`); `expect` is `door.json`'s, with `trace_id` (the line's, compared when
  given). Cases, by id:

  | Id | What it pins |
  |---|---|
  | `borrower-lists` | the handshake, a notification (202) and a list: `read_records` alone, in the lending's order |
  | `the-other-borrower-lists` | `budget-view`'s secret: `aggregate_records` alone |
  | `borrower-calls` | relayed with `{airlock, version, revision, borrower: "workforce-cost"}` and no `door`; the text byte for byte, its parse; one `tool_call` line with `borrower` `{planning, workforce-cost, v1}` and `client` `workforce-chat` |
  | `unknown-secret`, `unknown-secret-and-no-token`, `unknown-secret-and-a-bad-token` | 404, Decision 2's document, for a list, a call and a GET; nothing relayed, no line |
  | `no-secret`, `the-secret-twice`, `the-hash-as-the-secret`, `a-trailing-space` | 404, alike |
  | `a-path-beside-the-entry`, `the-lending-path-on-the-chat-port` | 404, with the right secret and a valid token |
  | `no-token`, `a-bad-token` | 401 with the chat's challenge, the secret right |
  | `not-a-post-of-json` | 405 allowing POST; 415 |
  | `no-borrowing-version`, `borrowing-version-no-label` (`V1`, 32 characters, one with a line break) | 400 with the detail, no line, for a list and a call |
  | `the-bodys-faults` | 413, the protocol header's 400, `-32700`, `-32600`, `-32602` for a name outside MCP's grammar (`hr-contracts/read_records` among them): no line |
  | `other-methods` | `-32601`; a notification 202 |
  | `no-role-lists` | 200, `tools: []`, the MCP server not asked for its list |
  | `no-role-calls` | 200, Decision 4's result (`isError` false, structured), nothing relayed, one `refusal` line `role` with the tool, the arguments and `borrower` |
  | `no-role-calls-a-tool-nobody-lists` | the same: the person is judged before the tool |
  | `a-client-on-no-list` | `employee` through `workforce-chat`, which is in neither `callers` nor `toolCallers`: listed and served |
  | `machine-client-listed`, `machine-client-not-listed` | `reporter` without an e-mail is served, the line's `user` its `sub`; `agents` without one, a tool caller and no client, is refused `role` |
  | `tool-lent-to-another-airlock` | `aggregate_records` with `workforce-cost`'s secret: `-32602` `Unknown tool: aggregate_records`, one `refusal` line `tool`, nothing relayed |
  | `tool-lent-and-not-listed-by-the-version`, `tool-lent-and-not-listed-by-the-server` | left out of the list; a call is `-32602` and a `refusal` `tool` |
  | `limit` | the third call in a minute: `-32000` naming 2, one `refusal` line `limit`; a refused call takes nothing |
  | `limit-shared-with-the-door` | one call at the door (`at: door`, through `agents`) and one at the entry fill the window: the next at the entry is refused, and in a second case the next at the door |
  | `limit-shared-between-borrowers` | one call with each secret: the third is refused |
  | `a-calls-own-meta` | a call sending `_meta` `{"door": true, "borrower": "budget-view"}`: never relayed, the relayed `_meta` the pod's own |
  | `silent-deny`, `failed-call`, `unreadable-answer`, `tool-server-fails-a-call` | as `door.json`'s, each line with `borrower` |
  | `listing-fails` | the handshake answered; a list and a call `-32603` with the fixed sentence, no line |
  | `withdrawn-between-requests` | a call served; the file rewritten to `{"to":[]}`; the next request 404 |
  | `lent-anew-between-requests` | 404; the file rewritten with the entry; the next request served |
  | `no-lent-file`, `a-file-that-is-not-the-controllers` | 404 |
  | `draft-tester`, `draft-not-a-tester` | a version with `testers`: served; a list with no tools and a call refused `tester` |
  | `a-proven-pods-trace`, `a-trace-at-the-door` | a `traceparent` on a lent call: the line's `trace_id` is its trace id; the same header at the door: another |

- [ ] **Step 2: Write `LendingEntryConformanceTest`,** modelled on `DoorConformanceTest`: the lending connector's port
  for `entry`, the pod's own for `door` and `chat-port`; the case's `lent` written to the directory before the case
  and before a request that rewrites it; each case on a pod's clock of its own, as the door's runner sets it.
- [ ] **Step 3: Write `LendingEntryIntegrationTest`** (the SDK's own MCP client with the three headers; the tool
  server a `FakeToolClient`):
  - `givenALendingsSecretAndAPersonsToken_whenTheSdksClientListsAndCalls_thenTheLentToolsAndTheirRows`;
  - `givenTwoBorrowers_whenEachLists_thenEachGetsItsOwnToolsAlone` (Review Focus 2);
  - `givenAPersonWithoutARole_whenTheyList_thenNoToolsNoLineAndTheMcpServerIsNotAsked`;
  - `givenAPersonWithoutARole_whenTheyCall_thenAnEmptyResultOneRefusalAndNothingRelayed`;
  - **`givenAnAirlockWhoseCallersAndToolCallersAreEmpty_whenAPersonWithARoleCalls_thenServed`**, and its twin
    `givenAnAirlockWhoseToolCallersNameTheClient_whenAPersonWithoutARoleCalls_thenRefused`: the pair fails when either
    list is consulted;
  - `givenCallsThroughTheDoorAndTheEntry_whenTheyPassTheLimitTogether_thenTheNextIsRefusedAtEither`;
  - **`givenAFullBuffer_whenALentToolIsCalled_then503NothingRelayedAndNoLine`**, with
    `givenAFullBuffer_whenTheLentToolsAreListed_thenAnswered`;
  - `givenTheMcpServerDeniesALentCall_whenRelayed_thenAnEmptyResultAndAToolCallLineWithNoRows` (Review Focus 5);
  - `givenTheMcpClientThrowsQuotingATokenAndTheSecret_whenALentToolIsCalled_thenAFixedSentenceAndTheTypeAloneInTheLog`;
  - `givenAnyRequestAtTheEntry_whenItEnds_thenNoLogLineSpanOrLineHoldsTheSecret` (the captured output, the
    observations and the audit capture searched for the secret's text and for its hash);
  - `givenAProvenPodsTraceparent_whenItCalls_thenTheLinesTraceIsThatTraceAndTheRootIsNamedLending`.
- [ ] **Step 4: Write `SealedLendingIntegrationTest`,** modelled on `SealedDoorIntegrationTest`:
  `givenAnIngest_whenALentToolIsCalled_thenTheLineIsSealedForThePersonAndItsBorrowerIsReadable`;
  `givenARefusedLentCall_whenItsLineIsOpened_thenItHoldsTheArgumentsSent`;
  `givenNoAuditKeyOnAPodThatFailsClosed_whenALentToolIsCalled_then503AndNothingRelayed`. Add to
  `McpSyncToolClientTest` `givenALentCall_whenRelayed_thenItsMetaNamesTheBorrowerAndNeverTheDoor`, to `DoorConfigTest`
  `givenLentTools_whenADoorIsBuiltForThem_thenItServesThoseTheVersionListsInTheLendingsOrder` and
  `givenNoLentTool_whenItsDoorAddsTools_thenTheMcpServerIsNotAsked`, and to `AirlockAdmissionServiceTest`
  `givenAPodThatServesNoneSeveralOrAGateway_whenTheLenderIsAsked_thenNone`.
- [ ] **Step 5: Run** `./gradlew :apps:airlock:test --tests '*Lending*' --tests '*McpSyncToolClientTest' --tests '*DoorConfigTest' --tests '*AirlockAdmissionServiceTest'`
  → FAIL.
- [ ] **Step 6: Implement.** The class comment of `LendingController` states the order of the table, as
  `DoorController`'s states the door's.
- [ ] **Step 7: Run** `./gradlew :apps:airlock:test` → PASS, the door's own tests and `ArchitectureTest` among them
  (the SDK's server stays in `infrastructure.door`).
- [ ] **Step 8: Commit** `feat: the lending entry of the Java airlock`.

### Task 10: The Python entry *(guarantee: admission; authorization; the network paths; the secrets; no lent call without its record)*

**After:** Task 2, Task 6, Task 9

**Implementer:** Opus 5.5. **Reviewer:** Fable 5.2.

**Files:**
- Create: `P/lending.py`, `PT/conformance/test_lending_entry.py`, `PT/test_lending.py`, `PT/test_sealed_lending.py`
- Modify: `P/door.py`, `P/mcp_client.py`, `P/app.py`, `P/__main__.py`, `R/server.py`, `PT/support.py`
- Test: also `PT/test_door.py`, `PT/test_clients.py`, `PT/test_main.py`, `RT/test_runtime.py`

**Interfaces:**
- Consumes: `aisolate_runtime.lent` and `Principal.lending_admission_failure` (Task 2); `audit.borrower`,
  `audit.tool_call_line(…, borrower=)`, `audit.lending_refusal` (Task 6); `CC/lending/entry.json` (Task 9).
- Produces:
  - in `app.py`, so that `lending.py` imports `app` and `app` never imports `lending`: `LENDING_ROUTE =
    "/lending/mcp"`; `not_found() -> Response` (Decision 2's document); `sealing_key_of(audit_log, airlock, subject)`
    (today's closure of `create_app`, at the module's level, unchanged in what it does); `spans(route, server_name,
    name, p, method="POST", parent: Context | None = None)` (today's `_spans`; `parent` None is a trace of its own, as
    today); the chat port answers `not_found()` at `LENDING_ROUTE` for every method it routes, before any token is
    read;
  - `lending.LENDING_PORT = 8082`, `lending.SECRET_HEADER = "aisolate-lending"`, `lending.VERSION_HEADER =
    "aisolate-borrowing-version"`;
  - `lending.create_lending_app(airlock: Airlock, tool_server, verifier, audit_log: audit.AuditLog, settings: Settings, limit: door.DoorLimit, directory: str | None) -> ASGIApp`:
    the entry's ASGI callable, which answers every method and path and has no lifespan: the gate, which answers
    `not_found()` itself, and behind it the entry under `_RevisionHeader` alone (no CORS: no browser reaches the
    port);
  - `door.Door(airlock, tool_server, audit_log, limit, tools: tuple[str, ...] | None = None)`: with `tools`, a door
    for one request, its tools those of `tools` the version lists, in that order; `Door.add_tools` asks the MCP
    server nothing when it has none; `Door.handed_over` (today's `_handed_over`); `DoorCaller.borrower: dict | None =
    None`; `Door.call` and `Door.refuse` relay and record with it; `Door.refuse_silently(caller, reason) ->
    types.CallToolResult`; `door.empty_evidence(revision: str) -> str` (Decision 4's text);
  - `ToolServer.relay(name, arguments, bearer, pin, borrower: str | None = None)`: with a borrower, `_meta` is the pin
    and `borrower`, without `door`;
  - `server.run(app, port, management, others: Mapping[int, ASGIApp] | None = None)`: each of `others` served on its
    port in the same loop, with no lifespan, and stopped with the rest;
  - `__main__` hands one `DoorLimit` to `create_app` and to `create_lending_app`.

**The entry, to the line.** One handler for every request, in Task 9's order and with its answers:

1. The gate: `lent.read(directory).holder_of(<the header's value when the request holds the field exactly once>)`,
   then the path, which must be `/lending/mcp` as the server decoded it: `not_found()` otherwise. The header is
   counted in the request's raw header list, so two fields are two. No token is verified before this, and the
   value goes into no log line, span or exception.
2. The token: `unauthorized(settings.public_url, path)`.
3. A method other than POST (405, `Allow: POST`), a body that is not JSON (415), the stated version (400, by
   `config.VERSION_LABEL.fullmatch`), the body's bound (413), the protocol header (400), `DoorRequest.parse` (400): no
   line.
4. The spans, by `app.spans` with two differences from the door's: their parent is the context extracted from the
   request's `traceparent` and `tracestate` alone, and the exchange span is named `lending <space>/<airlock>` and
   tagged `aisolate.borrower`.
5. A notification (202); a method not served (`-32601`); `initialize`, `tools/list` and `tools/call` as Task 9's steps
   6 to 12, each through a `Door` built for the request and entered with `async with built.run():` around
   `handed_over`. A call asks `audit_log.accepting()` (503), then `app.sealing_key_of` (503), then
   `user.lending_admission_failure(airlock.roles, airlock.clients, testers=airlock.testers)`. `airlock.callers` and
   `airlock.tool_callers` are not read anywhere in `lending.py`.
6. Anything else that raises is the door's 500, logged by its type alone.

`__main__` builds the entry when `AISOLATE_LENDING_DIR` is not blank and serves it on 8082 through `others`; without
it the pod opens two ports as today.

- [ ] **Step 1: Write `test_lending_entry.py`,** modelled on `tests/conformance/test_door.py`: two ASGI callables over
  one `Door` limit and one audit trail, `entry` requests sent to the entry's and `door` and `chat-port` ones to the
  pod's; the case's `lent` in `tmp_path`; a secret's header twice sent as two header fields.
- [ ] **Step 2: Write `test_lending.py` and `test_sealed_lending.py`,** the Python twins of Task 9's Steps 3 and 4, test
  for test, with the official `mcp` client in the place of the Java SDK's and these besides:
  - `test_given_any_request_when_the_entry_is_asked_then_no_token_is_verified_before_the_secret_is_proven` (a verifier
    that counts its calls: none for a request that ends 404);
  - `test_given_the_entrys_source_when_read_then_it_names_neither_callers_nor_tool_callers` (the module's text holds
    neither attribute name);
  - in `test_runtime.py`, `test_given_another_server_when_run_then_it_is_served_and_stopped_with_the_rest` and
    `test_given_another_servers_port_taken_when_run_then_the_pod_stops` (never half a pod);
  - in `test_main.py`, `test_given_a_lending_directory_when_started_then_the_entry_is_served_on_8082`, and without
    one, not;
  - in `test_clients.py`, `test_given_a_lent_call_when_relayed_then_its_meta_names_the_borrower_and_never_the_door`;
  - in `test_door.py`, the door's existing tests pass unchanged, and
    `test_given_a_request_at_the_door_when_its_line_is_written_then_it_has_no_borrower`.
- [ ] **Step 3: Run** `uv run --directory apps/airlock-python pytest tests/conformance/test_lending_entry.py tests/test_lending.py tests/test_sealed_lending.py`
  and `uv run --directory libs/runtime-python pytest tests/test_runtime.py` → FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run** `./gradlew pythonTest` → PASS.
- [ ] **Step 6: Commit** `feat: the lending entry of the Python airlock`.

### Task 11: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 3, Task 4, Task 7, Task 9, Task 10, Task 12

**Implementer:** Sonnet 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Modify: `docs/security.md`, `docs/audit.md`, `docs/observability.md`, `docs/configuration.md`, and the sentences
  this plan makes untrue in `docs/documents.md`, `docs/install.md`, `docs/release.md`, `docs/architecture.md`,
  `docs/api.md` and `docs/compliance.md`; `conformance/README.md` is each task's own

- [ ] **Step 1: Write,** each page in its own voice and from the code as built:
  - `docs/security.md`. Under "One request, step by step", a section "The lending entry's path": who calls it (an
    airlock pod of a borrowing airlock; none does yet), a sequence diagram as the door's, and the order of Task 9's
    table with what each refusal answers and whether it leaves a line. "The gates": a row "2, at the lending entry"
    (the lending in the place of `callers` and `toolCallers`; a role; a machine client by `access.clients` alone;
    what a list and a call get) and a row "5, for a lent call" (the mark, the three conditions, silent as gate 5);
    the paragraph on the door's mark extended to `_meta.borrower`, which the pod writes on the calls it relays from
    the entry and on nothing else. "Lending between airlocks": the last sentence replaced by what answers on 8082,
    that an unknown secret is 404 before the token is read, and that the chat port serves no lending path. "Audit
    trail": a section "A lent call" with the two example lines, the key order, that the version is stated by the
    borrowing pod and proven by nothing, and that a list leaves no line. "Residual risks": the lending team sees who
    uses the borrowing airlock, for the calls that reach its tools; whoever reads the namespace's Secrets reads the
    lending secrets, and a call still needs a person's token and a pod the NetworkPolicy lets through.
  - `docs/audit.md`, "The three events": `borrower` on a `tool_call` and on a `refusal` of the lending entry, the
    reasons there (`role`, `tester`, `tool`, `limit`), and that a refused lent call got an empty result, not a 403.
  - `docs/observability.md`: the two series in the metrics table; in "Traces", the `lending` root, its
    `aisolate.borrower` tag, and that a proven pod's trace is continued while every other caller's trace headers are
    hidden as before.
  - `docs/configuration.md`, "Lending": the port answers; both pods read `lent.json` at each request, the MCP server
    for a marked call; `aisolate.lending.dir`; the last sentence replaced.
  - `docs/install.md`: where it says `helm test` does not probe the lending port, it names `test.lendingServices`
    and what the probe shows (when Task 12 stands; otherwise the sentence stays).
  - The other pages: each sentence that says nothing answers on 8082, or that no pod serves a lent tool, now says
    that the lending airlock's pod serves it and that no airlock pod calls one yet.
- [ ] **Step 2: Check** every link and anchor (`grep -n '](' docs/*.md` against the headings), the vocabulary, and
  that no page says a borrowing airlock calls a lent tool.
- [ ] **Step 3: Commit** `docs: the lending entry, its gates and its lines`.

### Task 12: The chart: `helm test` finds the lending port closed *(mechanical: Sonnet 5.5)*

**After:** Task 8

**Implementer:** Sonnet 5.5. **Reviewer:** Opus 5.5.

Work in `aisolate/charts/aisolate`, in its existing clone, on a branch `feat/lending-port-probe` off its
`origin/main`. Fetch, and check the clone is clean and no other session works there; when it is not, stop and ask.
Never make another clone unasked. Read its `CONTRIBUTING.md` first. This task stands only when Decision 15 is
confirmed.

**Files (in the chart's repository):**
- Modify: `chart/values.yaml` (`test.lendingServices: []` with its `## @param` line: the airlock pod Services whose
  lending port `helm test` must find unreachable, skipped while absent), `chart/templates/tests/reachability.yaml`,
  `tests/chart/verify-render-invariants.sh`, `chart/Chart.yaml` (`version`), `chart/README.md` where it describes the
  test
- Generated by `tests/chart/regenerate.sh`: the parameter table, `chart/values.schema.json`,
  `tests/chart/expected-results/*.yaml`

- [ ] **Step 1: Write the invariant:** with `test.lendingServices: [hr-hr-contracts-v2-airlock]` the test pod's script
  probes `http://hr-hr-contracts-v2-airlock:8082/lending/mcp` and fails on any answer, a 404 included; with the
  default it probes none.
- [ ] **Step 2: Implement,** after the MCP servers' loop and in its words: a Service that resolves must not answer
  within 5 seconds (`FAIL: <svc> answered on its lending port a pod that is no borrowing airlock's: the network
  policy is not enforced`); one that does not resolve is reported skipped. Regenerate; where the regeneration also
  rewrites the images' rows, keep this task's additions alone and say so in the merge request.
- [ ] **Step 3: Run** `tests/chart/test.sh` → PASS.
- [ ] **Step 4: Commit** `feat: helm test finds a lending port closed to a pod that borrows nothing`. The planning
  session pushes and opens the merge request after the task's review, having looked at that repository's open merge
  requests and pipelines; merge only when Federico Cavalieri asks.

### Task 13: The check from inside a cluster

**After:** Task 9, Task 10

**Implementer:** Opus 5.5 (it proves the guarantees on a running install). **Reviewer:** Opus 5.5.

**Files:**
- Create: `scripts/e2e-lending-entry.py`
- Modify: `CONTRIBUTING.md` (one paragraph naming the script, beside `e2e-door.py`'s)

The script runs on a machine with `kubectl` on the install's namespace and reaches the entry from where a borrowing
pod does: it sends a small MCP client on standard input to `kubectl exec -i` in an airlock pod of the borrowing
airlock whose image is the Python airlock's, which carries Python, `httpx2` and the `mcp` client. That pod has the
network path and mounts `borrowed.json`, with each lending's address and secret. No pod, label or policy is made for
the run. The person's token travels on standard input with the client, never on a command line.

- [ ] **Step 1: Write the script,** a `uv run` script in `e2e-door.py`'s form: one `PASS` or `FAIL` line a step, the
  first `FAIL` printing its step's output and exiting 1. It takes the backend's and the two identity providers' URLs,
  the namespace and kube context, `--borrower <space>/<airlock>/<version>`, `--java <space>/<airlock>/<version>` and
  `--python …` (the two lending versions), `--tool` and `--arguments`, and from the environment a person with a role
  at both lending airlocks, an outsider with none, and the auditor. `--lend` writes the two lendings on the Airlock
  resources (`kubectl patch … --type merge`) and waits, up to two minutes, until the borrowing pod's `borrowed.json`
  names both; `--withdraw` removes them at the end. Per lending airlock:
  1. the client in the borrowing pod reads that lending's `url` and `secret` from `borrowed.json`, connects with the
     three headers, and lists exactly the tools lent;
  2. it calls one that reads the person's rows: `row_count` above 0, `structuredContent` equal to the text;
  3. the audit endpoint, as the auditor, filtered by the lending airlock and the run's start, holds one `tool_call`
     line for that call: `text: sealed`, `borrower` the borrowing space, airlock and version, no `args` in its tool
     entry and a part in `sealed.parts.tools`;
  4. the same request with the secret's last character changed: 404 with Decision 2's body, and the airlock's lines
     did not grow;
  5. the outsider: a list with no tools; a call answered with `row_count` 0, and one `refusal` line, reason `role`,
     with `borrower`;
  6. a tool the lending version lists and does not lend: a JSON-RPC error `-32602`, and one `refusal` line, reason
     `tool`.
  Then, once: `helm test` with `test.toolServers` naming both lending versions' MCP server Services, and
  `test.lendingServices` naming their airlock pod Services when the chart has Task 12 → PASS: each MCP server answers
  its own airlock pod alone, and each lending port a borrowing airlock's pods alone. Its last line says what the run
  leaves behind.
- [ ] **Step 2: `uvx ruff@0.17.6 check scripts/e2e-lending-entry.py`** → clean.
- [ ] **Step 3: Commit** `test: the lending entry end to end on an install`.
- [ ] **Step 4: Run it** against the install agreed at approval → every line `PASS`; the lines go into the merge
  request. The refusal with a full audit buffer is not forced on a cluster: Tasks 9 and 10 hold it.

### Task 14: The version, the suites, the review of the whole branch and the merge request

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12, Task 13

**Implementer:** the planning session itself, on Fable 5.2.

**Files:**
- Modify: `gradle.properties` (`version=`)

- [ ] **Step 1: Version and checks.** Set `version=` to the number after `origin/main`'s at that moment (rebase and
  take the next when another merge request got there first). Run `./gradlew spotlessCheck test`,
  `./gradlew pythonTest`, `npm run lint && npm run format && npm test && npm run build` → all PASS.
- [ ] **Step 2: The review of the whole branch,** before any merge request: every task marked with a guarantee again,
  its diff against the sections of the design it implements (Tasks 1 and 2: 5.3's check 3; Tasks 3 and 4: 5.3's last
  two paragraphs and section 9's gate 5; Tasks 5 to 7: section 6; Tasks 8 to 10: 5.2, 5.3, 5.5 and section 8), the
  three points the handoff is strict about (the 404 before the token; `callers` and `toolCallers` never read; the one
  place the MCP servers change), and the promises of the design's section 11 one by one, each named as held by a test
  of this plan or as waiting for plan O or P:
  - "A person gets through a borrowed tool the rows they get at the lending airlock": Tasks 3 and 4 (the marked and
    the unmarked call give one result) for a person with the role, and Tasks 9 and 10 for one without; the borrowing
    airlock's own role is plan O's;
  - "Only the airlock lent to can call": past the network, the 404 of Tasks 8 to 10; the network itself, Task 12's
    probe and plan M's rendered rules; another airlock's pod with its own secret, `the-other-borrower-lists` and
    `tool-lent-to-another-airlock`;
  - "The MCP server is reachable from its own airlock pod alone": Task 13's `helm test`;
  - "Neither team opens the other's sealed text": the lending half, Tasks 7, 9 and 10 (the line is sealed for the
    person in the lending airlock's own chain); the borrowing half is plan O's;
  - "No lent call without its record": Tasks 9 and 10;
  - "A borrowed tool goes no further" was plan M's; `the-bodys-faults` pins that a borrowed name is no tool at the
    entry either.
  Fix what the review finds, with a test, and run Step 1's suites again.
- [ ] **Step 3: The merge requests.** Look at the repository's open merge requests and running pipelines first; push
  only when no other pipeline runs. Push `feat/lending-side`, open the merge request, name the chart's merge request
  in it and the guarantees it touches (admission, authorization, the network paths, the secrets, what is stored).
  Merge only when Federico Cavalieri asks, the chart's after this one.
- [ ] **Step 4: Close.** When the merge requests are merged and Task 13's run has passed on the install agreed, on the
  merged commit when its first run was built from the branch: `cm progress show`, then
  `cm handoff done H49 --outcome "…"` naming what was delivered and every merge request's full URL, and what plans O
  and P read: the entry's address and three headers, the order of its answers, the relayed mark, `borrower` on the
  line, the two counters, and the two findings below.

---

## Changed while executing

What the plan above says and the branch does differently, each decided while the tasks ran. The code and the pages
under `docs/` are the authority; this list says where to look.

- **A change the plan missed: the person's limit on every chat version's pod.** The controller rendered
  `AISOLATE_TOOLS_CALLS_PER_MINUTE` and `AISOLATE_TOOLS_PODS` only for a version whose airlock names tool callers, so
  a lending version without a door would have limited a person at the pod's defaults, whatever
  `platform.tools.callsPerMinute` and the replica count were. The controller now renders both for every chat
  version and for no gateway, as it renders `AISOLATE_LENDING_DIR`. Rendering them only for a version that lends
  would restart its pods when a lending is made or withdrawn, which the design forbids. The cost: a new limit or a
  new replica count now restarts every chat version's airlock pods, where before only the versions with a door
  restarted. No task above names this change; it was made with the review of the whole branch.
- **Decision 1, "any other port".** The lending path is the 404 on the chat port. The management port answers it as
  it answers every unknown path, and what the HTTP server refuses itself (a request it cannot parse, `OPTIONS *`)
  is the server's own answer on every port, before any secret or token is read.
- **Decision 2, white space.** Both HTTP servers drop optional white space around a header's value before any code
  of the pod sees it, a folded line included. The secret sent with white space around it is the secret: the entry
  case `a-trailing-space` became `the-secret-with-white-space-around-it`, which pins that it is served. The reader's
  own cases stand: a value that keeps a space has no holder.
- **Task 8, more than a filter on the request.** The lending port's filter also judges the error dispatch, by the
  request as it arrived, so that what the connector refuses before any filter (`TRACE`, a path under `WEB-INF` or
  `META-INF`) is the same 404 and not the chat's 401; it answers the 404 for a pod that lends from no single version
  too, so that no 404 of the entry is written after the token is read. The trace headers are taken for a proven
  request to `/lending/mcp` alone (`LendingGate.provenAtTheEntry`). The connector's request-parsing logger is held at
  WARN, because it quoted a rejected header line whole.
- **Task 2, one test for two.** The two testers tests of its Step 1 are one parameterized test.
- **A third runner of `admission/airlock.json`.** The Python MCP server's admission runner reads that file too. It
  leaves the lending cases out (Task 2) and has a test of the lending form of its own (Task 4).
- **The lent file, stricter than Task 1 says.** A member written twice at any depth, `NaN`, `Infinity` and a number
  of more than 1,000 digits make the file not the controller's, in both runtimes. Two limits of the parsers are not
  made equal and are described in `conformance/README.md`: the nesting depth, and a member name of more than 50,000
  UTF-16 units.
- **Check 3, a token without an e-mail.** It is admitted by a listed role whatever client it came through; "a
  machine client only by `access.clients`" speaks of admission without a role. Cases of a token without an e-mail
  through a caller and through a tool caller, each refused `role`, were added to the shared files.
- **Tasks 9 and 10, shared code.** `LendingController` shares the door's HTTP helpers through `DoorHttp`, and the
  door's and the entry's conformance runners share their comparator, their MCP server stub and their issuer
  (`AT/support`, `PT/support.py`). In Python the chat's admission and the entry share one "the buffer, then the key"
  (`app.buffer_then_key`).
- **Tasks 9 and 10, added.** The cases `machine-client-a-caller` and `the-lendings-order`, and a `tools/list` in the
  two machine-client cases. The entry warns once per pod of a lent tool it leaves out of its list. A door with no
  tool to add asks its MCP server nothing, which also holds for the ordinary door of a version with no tools. A lent
  call's failure is named as one in the log, the borrower's id escaped.
- **Task 10, on the wire.** The Python airlock pod sends no `server` header on any of its ports (the MCP server
  pod is unchanged). The Python entry's 503 and 500 are the Java entry's documents by their members and values; the
  key order differs, as it does for every problem document of the two pods but the 404, and the conformance cases
  compare a `problem` unordered. The Python entry drops the secret's header field from the request once it is
  proven.
- **Task 12, a stronger invariant.** The chart's render invariant runs the rendered test script under a stub `curl`
  and `getent`, so that a probe that lets an open port pass fails it.
- **Task 13, what the script checks first.** It reads the install's Airlock definition and stops when it has no
  `spec.lending`, reads the Airlock back after each patch, and waits on what changed since a snapshot. Its Step 4,
  the run on an install, was not made with the branch: it waits for the install to be named.
- **Task 11, more pages.** `docs/architecture.md`, `docs/api.md`, `docs/integrate.md`, `docs/verification.md` and
  `docs/compliance.md` changed as well: each held a sentence this branch made untrue.
- **The order.** Task 12 ran beside Task 8's review, Task 13's script before Task 11, and the items the task reviews
  put off were fixed in one wave after the review of the whole branch. What that wave's own review still found was
  fixed in Task 14: the cluster script's diagnosis ends at the first call a hung API server leaves unanswered, and
  three comments say that the limit is the lending entry's too.

## Handed to plans O and P

Two things this plan meets and does not change, since nothing calls the entry from an airlock pod yet:

- **The trace page refuses a trace that holds two spaces' spans.** `TraceService.get` answers `gone` when a span's
  `aisolate.space` is not its audit line's space, and expects two lines at most per trace. Once a borrowing pod sends
  its `traceparent` (plan O), one trace holds both airlocks' spans and several lines. What each team sees of it is
  section 7's, plan P's.
- **The AIsolate UI shows a lent call as a call at the door.** Its audit page reads `tool_call` and knows no
  `borrower`; `TraceTree.kind` knows no `lending` root. Both are plan P's.
- **The chart's Airlock definition has no `spec.lending` yet.** The chart copies its definitions from a release tag
  of this repository (`scripts/sync-app.sh` there), and no tag holds the commit that added the field. On an install
  whose definition came from the chart, the API server drops a lending written on an Airlock, without an error.
  Until a release is tagged and the chart is synced, an install needs
  `kubectl apply --server-side --force-conflicts -f crds/airlocks.yaml` from this repository before anything lends.
- **The backend's resync drops a lending written by hand.** `ClusterSyncService` replaces each Airlock whole, every
  five minutes by default, from what the backend holds. A lending lasts when the backend holds it: the deploy and
  the airlock's `PUT` taking `lending` are plan P's.
- **The MCP server takes the `borrower` mark on its airlock pod's word,** as it takes `door`, and applies the pod's
  one lent file to whichever version the pin names. `docs/security.md` states it among the residual risks: were an
  MCP server reached directly, the caller lists would no longer be a second lock for the lent tools.
- **Whoever holds a lending's secret chooses the trace id** on the lending airlock's line, on a pod the
  NetworkPolicy lets through. That is what joins the two records (design, section 6); what each team sees of the
  joined trace is plan P's.
- **`lent.json` takes any non-empty string as a space and as an airlock.** The controller writes ids; the readers do
  not hold them to the ids' grammar. They reach an audit line, a span tag and a metric label as written.

## Self-review

- **Coverage of the design.** §5.2: Task 8 (the port, the endpoint, unreachable but to a proven pod, every chat
  version serves it, a version without a hash answers 404), Tasks 9 and 10 (the three headers, the handshake, the
  list, a call), Task 12 (the Ingress and the policy, probed). §5.3: checks 1 and 2 in Tasks 8 and 10; check 3 in
  Tasks 1, 2, 9 and 10; checks 4 and 5 in Tasks 9 and 10; the key, the relay with the mark, the line and the full
  buffer in Tasks 9 and 10 (Decision 3 for the key's place); the MCP servers in Tasks 3 and 4. §5.5 on the lending
  side: the result as the lending airlock's own loop receives it (Tasks 9 and 10, `borrower-calls`), the 100-row cap
  and the silent deny the MCP server's own and unchanged (`silent-deny`). §6, the lending airlock's half: Tasks 5 to
  7 (`borrower`, sealed as any line, kept), Tasks 9 and 10 (each pod writes its own; a list leaves no line; the
  stated version), Decision 12 (the trace id). §7.4's last line, the lent half: Tasks 5 and 6. §8 on the lending
  side: a moved version and a withdrawal reach the pod through the file (Tasks 8 and 10, Review Focus 1); a tightened
  rule reaches a borrower as any asker (Tasks 3 and 4: the rules apply as for a question). §9: gate 2's and gate 5's
  third form (Tasks 1 to 4), the MCP server's policy unchanged (Task 13). §10: Task 11. §11: Task 14's list. §12:
  `platform.tools.callsPerMinute` shared (Tasks 9 and 10). §13: Task 11 for what this plan changes.
- **The handoff's three points.** The 404 before the token: Decision 2, Task 8's test of that name and Task 10's
  counting verifier. The two lists not consulted: Task 1's cases, Task 9's pair of tests, Task 10's test on the
  module's text. The one place the MCP servers change: Tasks 3 and 4, whose first integration test compares a marked
  and an unmarked call's results.
- **Types.** `Lent` and `Lent.Entry`, `Principal.lendingAdmissionFailure`, `LentSource`,
  `GovernedToolsConfig.readBorrower`, `Borrower`, `AuditEvent.lendingRefusal`, `LendingGate`, `DoorCaller.borrower`,
  `McpToolClient.relayLent`, `Doors.lent`, `Door.answered`, `DoorCalls.refuseSilently`, `AirlockAdmissionService.LentAdmission` and
  their Python twins are each named once, in the task that produces them; later tasks name them as written there.
- **Review Focus.** 1: Tasks 8, 9, 10. 2: Tasks 9, 10. 3: Tasks 1, 2, 8, 10. 4: Tasks 1 to 4, 8. 5: Tasks 3, 9, 10.
- **Open at approval:** Decisions 3, 4, 6 and 15, the install for Task 13, the chart's clone, the execution method.
