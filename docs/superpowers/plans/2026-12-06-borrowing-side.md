# Lending Tools, Plan O: The Borrowing Side Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A chat version's airlock pod, Java or Python, offers its model the tools other airlocks lend it: one
`tools/list` per lending airlock at each exchange, in parallel, three seconds at most; each borrowed tool under
`<airlock>__<tool>`; each call relayed to the lending entry with the person's token, the lending's secret and the
version's label; the result an evidence of the exchange, grounded and verified as any; every failure of the design's
section 8 a tool error the person learns of; and the exchange's audit line naming each borrowed call's lending airlock.

**Architecture:** The pod reads `borrowed.json` (plan M's file) at each exchange and keeps nothing between two. A
small JSON-RPC client, not the MCP SDK's, lists and calls each lending entry (plan N's) over plain HTTP. The exchange
treats a borrowed tool as one of its own once it is offered: the same callback, the same budget of three calls, the
same evidence, grounding and verifiers, its name in the documents' form everywhere but towards the model. What is not
offered because it is not lent, or because its lending airlock did not answer, is told before the model is asked: a
`tool_error` without a call, and an `unavailable` list on the audit line.

**Tech Stack:** Java 25, Spring Boot, Spring AI's tool callbacks, `java.net.http.HttpClient`, Jackson 3; Python 3.13,
Starlette, `httpx2`, anyio; the conformance cases both runtimes run; React and Vitest for the chat; `uv` scripts for the
cluster run.

**Spec:** `docs/superpowers/specs/2026-12-05-lending-tools-design.md`: sections 3, 4.3 (the names a model can take),
4.4, 5.4, 5.5, 6 (the borrowing airlock's half), 8 (in the borrowing airlock), 10 and 11. This is plan O of its
section 15; it builds on plan M (`docs/superpowers/plans/2026-12-05-lending-documents-controller.md`, merged by !63) and
plan N (`docs/superpowers/plans/2026-12-05-lending-side.md`, merged by !64), and plan P builds on it. The door it
mirrors is `docs/superpowers/specs/2026-12-02-outside-agents-design.md`, section 5.

## Global Constraints

- **No customer names** anywhere in this repository or the chart's: code, comments, documents, test data, this plan,
  commit messages, branch names, merge request text. The progress hub's epic name is never copied into a file.
- **The repository's conventions** (`CONTRIBUTING.md`): Conventional Commits, every commit signed off (`git commit -s`),
  never "application", "app" or "turn"; a change to behaviour updates its page in `docs/` in the same merge request;
  the merge request bumps `version=` in `gradle.properties`. Java tests `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert`; Python `test_given_<state>_when_<action>_then_<outcome>` with `# Arrange`,
  `# Act`, `# Assert`; TypeScript `it("given …, when …, then …")`. The same logic over several inputs is one
  parameterized test. Comments say why.
- **Two runtimes.** The Java and the Python airlock borrow, refuse and record alike: every rule of this plan is a
  conformance case under `conformance/cases/` that both runners pass, and `conformance/README.md` describes each new
  file. The Java side is the reference and is reviewed before its Python twin is written.
- **Names from the design, kept:** one `tools/list` per lending airlock per exchange, in parallel, **3 s** at most; the
  model's name `<airlock>__<tool>`; the documents' name `<airlock>/<tool>` in events, evidence and the audit trail; the
  headers `Authorization`, `AIsolate-Lending` (the secret) and `AIsolate-Borrowing-Version` (the version's label);
  `POST /lending/mcp` on **8082**; at most **100** rows a call (the tools' own cap, unchanged); **three** tool calls an
  exchange, a borrowed one among them; `platform.tools.callsPerMinute` (**30**), the lending airlock's, unchanged.
- **Names this plan adds** (Decisions 3 to 7, 10): the tool entry's `lender` and the exchange line's `unavailable`; the
  error words `not_lent`, `lender_unreachable` and `limit`; the counters `aisolate.borrowing.calls` and
  `aisolate.borrowing.unavailable`; the span `borrowed tools` and the tag `aisolate.lender`; the classes `Borrowed`
  (`aisolate_runtime.borrowed`), `Lenders` (`aisolate_airlock.lenders`), `Lender`, `Unavailable`; the SDKs'
  `Evidence.lendingAirlock` (`lending_airlock`) and `Evidence.borrowed`.
- **A borrowed tool goes no further.** It is never a tool of the pod that borrows it: not at its door, not at its MCP
  server, not in `AirlockDefinition.tools()`. A lending that names a borrowed tool cannot be saved: plan M's loaders
  refuse it (`documents/lending.json`, case `borrowed-tool`), and plan P's deploy stores what the loaders take.
- **A person the lending airlock does not admit is not offered its tools, and learns nothing of why:** an empty list
  is no tool error and leaves nothing on the line. **A source that is unavailable is another matter:** the person
  learns of it, in the stream, in the answer document and on the line.
- **The borrowing pod does not retry a failed call, and keeps nothing between exchanges:** `borrowed.json` is read and
  each lending airlock listed anew at every exchange; no list, description or answer is cached.
- **The person's token goes to the lending pod's address alone:** the one `borrowed.json` derives from its own fields,
  `http://<space>-<airlock>-<version>-airlock:8082/lending/mcp`. The secret goes in `AIsolate-Lending` alone: never in
  a log line, a span, an exception's message, a metric or an audit line.
- **The tester check is the borrowing airlock's, before any borrowed call:** admission refuses a draft's non-tester
  before the exchange starts, so no lending airlock is listed or called for them.
- **Three tool calls per exchange stay three.** A borrowed call is one of them; a tool reported unavailable is none.
- **Upgrades are not a concern.** AIsolate has one install, which can be reset.
- **Not in this plan:** the deploy's refusals with their sentences, the lending record, the two endpoints, the AIsolate
  UI's Lending section, its version page, its audit page's reading of `lender` and `unavailable`, the trace page of a
  trace that holds two spaces' spans, the template, `docs/lending.md`, the end-to-end run of the design's section 11
  with a withdrawal and a moved lending version (plan P).
- **Working.** The branch `feat/borrowing-side` in this checkout, never a git worktree. The suites run locally before a
  push. Merge requests merge one at a time with one live pipeline in the repository: look at the open merge requests
  and the running pipelines before pushing, and merge only when Federico Cavalieri asks.
- **No new dependency.** Versions stay pinned.
- **Models.** An implementer runs on Opus 5.5, a task marked with a guarantee included, and on Sonnet 5.5 for a task
  marked *mechanical*. Every reviewer runs on Opus 5.5. Nothing runs on Haiku or Fable 5.2. A refused or rate-limited
  model is retried, never substituted. The final review of the whole branch is the planning session's own (Task 13).

## Decisions this plan takes

The design calls its names, limits and parameters open to review. **Every one is kept**: the code gives no reason to
change any. Where the design leaves a point to this plan, the plan decides as follows. Four readings are **to confirm
at approval**.

1. **What the pod borrows, read at each exchange.** `borrowed.json` is the controller's (plan M,
   `Renderer.buildLendingSecret`): `{"from": [{"space", "airlock", "version", "url", "secret", "tools"}]}`, one entry
   per lending to this airlock, `tools` the names this version lists, is lent and the controller admitted. The readers,
   `Borrowed` in `libs/config` and `aisolate_runtime.borrowed`, take the file whole or not at all, as `Lent` takes
   `lent.json`: `space` and `airlock` match `Names.SLUG`; `version` matches `Names.VERSION_LABEL`; `url` equals
   `Borrowed.address(space, airlock, version)` exactly; `secret` is `Lent.isSecret`; `tools` is an array of non-empty
   strings, empty allowed; no airlock in two entries; an unknown member is ignored; anything else, an absent or
   unreadable file included, is `NOTHING`. The url check is what keeps the person's token to the lending pod: a file
   that names any other address lends nothing. The controller's url becomes a call to `Borrowed.address`, so the
   address has one definition.
2. **Which borrowed tools are offered.** For each name of the version's `spec.tools` that `BorrowedTool.parse` takes,
   in that order:
   - no entry of `borrowed.json` for its airlock, or the entry's `tools` lack it: **`not_lent`**, before any list;
   - else its airlock is listed, once, with every other such airlock, all at the same moment, within the smaller of
     3 s and the exchange's time left. Then:
     - the list answers `tools: []`: **not offered, nothing said** (the person is not admitted there, or nothing is
       lent: the pod cannot tell the two apart, and says nothing of either);
     - the list holds it: **offered** as `<airlock>__<tool>`, with the description and input schema the list gives;
     - the list holds tools and not this one: **`not_lent`**;
     - 404: **`not_lent`** (the lending pod holds no hash of the secret: the lending is withdrawn or not yet made);
     - no answer within the budget, a refused connection, a name that does not resolve: **`lender_unreachable`**;
     - any other status, or a body that is no JSON-RPC result holding a `tools` array: **`failed`**.

   A tool a list holds that the version does not list, or that `borrowed.json` does not name for that airlock, is
   offered under no name: gate 3 holds twice. Own tools are offered first, as the MCP server lists them (unchanged),
   then the borrowed ones in `spec.tools` order.
3. **What is not offered is told before the model is asked.** One `tool_error` event per unavailable tool, `call_id`
   null, `tool` the documents' name, `error` the word, in `spec.tools` order, once the lists have ended and before the
   handlers run; in the answer document's `tool_errors` as they are; on the audit line in `unavailable` (Decision 5).
   They are no call: not among the three, no tool failure (a greeting stays a greeting, and "I don't know" is never
   forced by a tool the model was not offered), no part of the nudge's count.
4. **A borrowed call.** `tools/call` to the entry's url with `{"name": <the lending version's tool>, "arguments": …}`
   and no `_meta`; no `initialize` (the entry is stateless); the headers `Authorization: Bearer <the person's token>`,
   `AIsolate-Lending: <secret>`, `AIsolate-Borrowing-Version: <the version's label>`, `Content-Type:
   application/json`, `Accept: application/json, text/event-stream`, `MCP-Protocol-Version: 2025-06-18` and the W3C
   `traceparent` (with `tracestate` when there is one) of the call's `tool` span, never `baggage`. A list sends the
   same headers with `{"method": "tools/list", "params": {}}`, its `traceparent` the `borrowed tools` span's (Decision
   10). Timeout: the smaller of 20 s (the own MCP client's) and
   the exchange's time left. **No retry.** What comes back:

   | Answer | Error word | The model is told |
   |---|---|---|
   | 200, a result with `isError` false whose first text `ToolEvidence` reads | none: an evidence | the rows, as for an own tool |
   | 200, a result with `isError` true | `failed` | `Error: <its first text>`, as for an own tool |
   | 200, the JSON-RPC error `-32602`; or 404 | `not_lent` | `Error: the tool is no longer lent to this airlock` |
   | 200, the JSON-RPC error `-32000` whose message is exactly `Tool call limit reached: <1 to 6 digits> calls per minute` | `limit` | `Error: <that message>` |
   | No answer within the timeout, a refused connection, a name that does not resolve | `lender_unreachable` | `Error: the lending airlock could not be reached` |
   | Any other status, JSON-RPC error or body | `failed` | `Error: the lending airlock could not answer the call` |
   | 200, a result whose text `ToolEvidence` cannot read | `failed` | `Error: the tool server returned an unreadable result` |

   An empty result (the lending airlock's silent deny, or its entry's refusal of the person) is an evidence with
   `row_count` 0: deny stays silent, and the exchange answers "I don't know" as for an own tool.
5. **The audit line.** A borrowed call's tool entry gains `lender`, `{space, airlock, version}` from `borrowed.json`,
   right after `name`; an own tool's entry has no `lender` at all, so its bytes stay. An exchange's line gains
   `unavailable`, `[{name, error}]` in `spec.tools` order, right after `tools`, present only when not empty, so every
   other line keeps its bytes. Both are readable on a sealed line, in no part of the seal and in no part's additional
   authenticated data. A borrowed call's `args` are sealed as any call's. **To confirm at approval** (the alternative
   puts each unavailable tool in `tools` as an entry with no call; it would change what `tools` means, one entry per
   call the model made, and the count `aisolate.tool.calls` keeps).
6. **Three new error words,** for the chat's `tool_error`, the answer document's `tool_errors` and the line's tool
   entries: `not_lent`, `lender_unreachable`, `limit`; `unavailable` takes `not_lent`, `lender_unreachable` and
   `failed`. A tool server's `_meta.error` still reads as one of the three it has (`login_refused`, `unreachable`,
   `failed`): the new words come from the borrowing pod alone. `ToolCallFailedException.dataUnreadable` gains
   `lender_unreachable` and `not_lent`, so an exchange whose calls all failed for a source it could not reach says "I
   couldn't reach the data to answer this." **To confirm at approval** (the alternative keeps the three words and
   loses "names the limit" and "no longer lent").
7. **A failed lent call's data source.** The lending entry answers a failed call with its text alone (plan N,
   `DoorCalls.failed`: no `_meta`), so a failed borrowed call is `failed` with `data_source` null, and the entry is not
   changed. **To confirm at approval** (the alternative has the entry pass its MCP server's `_meta.error` and
   `data_source` on a lent call's error result, so a lending data source that refused its login reads as
   `login_refused` on both lines and the person is told the data could not be reached).
8. **The browser and the SDKs.** The `tool_call` and `evidence` events and the answer document name a borrowed tool in
   the documents' form; the browser gets no other new field. The lender rides with the events for the audit line alone
   (`@JsonIgnore` in Java, a key that starts with `_` in Python, as `obligations_hash` does). The SDKs' `Evidence`
   carries `source` `hr-contracts/read_headcount` and `lendingAirlock` `hr-contracts`, `""` for an own tool or passages.
9. **The SDKs' test support is one factory:** `Evidence.borrowed(id, tool, contentJson)` in Java and
   `Evidence.borrowed(id, tool, content_json)` in Python, `tool` written `<airlock>/<tool>`, giving the evidence the
   airlock pod would hand a verifier for that borrowed tool's result. The three-argument constructor stays, so no
   project's code or tests change. **To confirm at approval** (the design says the test support "gains a way to give
   a borrowed tool's result"; the SDKs have no test support module, and their templates' tests build `Evidence` from
   JSON text, which this factory keeps).
10. **The metrics and the spans.** `aisolate.borrowing.calls` counts each borrowed call on an exchange's line by
    `airlock`, `version`, `lender` (the lending airlock's id), `tool` (the documents' name) and `outcome` (`answered`
    or its error word); `aisolate.borrowing.unavailable` counts each `unavailable` entry by `airlock`, `version`,
    `lender`, `tool` and `reason`. `aisolate.tool.calls` counts a borrowed call by its documents' name, as any call.
    Every label is of a closed set: the version's own `spec.tools` and the words. The lists run under one span,
    `borrowed tools`, whose `traceparent` each list sends; a borrowed call's span is `tool <airlock>/<tool>`, tagged
    `aisolate.lender`.
11. **The four pairings.** The request each borrowing runtime sends is pinned in `lending/borrowing.json`, and a new
    case of plan N's `lending/entry.json` sends exactly that request to both lending entries, so every pairing is held
    by the shared files. A Python pod borrows from a real Python lending entry in process (plan N's `lending_pod`). The
    four pairings run end to end through `scripts/e2e-borrowing.py` (Task 12) on a disposable kind cluster built on
    this machine from the branch, before the merge request, as plan N's cluster checks ran: the chart installed as a
    Helm release, the checkout's `crds/` applied server-side, the images built from the checkout and loaded, the model
    `granite4.1:8b`, which calls tools, served by this machine's Ollama. Not the demo: it has no Helm release, and it
    is a shared install.
12. **The Java client is plain HTTP,** `java.net.http.HttpClient`, as the Python pod's `mcp_client` is: an exchange
    lists and calls addresses and secrets read a moment before, under a hard budget, one request per method. The MCP
    SDK's client fixes its address when it is built and runs a handshake first.
13. **The trace page, until plan P.** Once the borrowing pod sends its `traceparent`, a borrowing exchange's trace
    holds the lending pod's spans; the backend's trace page answers `gone` for a trace holding two spaces' spans (plan
    N's hand-over). Plan O leaves it: what each team sees of a joined trace is section 7's, plan P's.
14. **No chart change.** The controller renders the borrowing pod's egress rule and mounts `borrowed.json` (plan M);
    nothing of the chart reads what this plan adds.
15. **The documentation.** This plan updates the pages for what it changes: `docs/security.md`, `docs/audit.md`,
    `docs/observability.md`, `docs/configuration.md`, `docs/documents.md`, `docs/api.md`, `docs/develop.md`,
    `docs/verification.md`, `docs/concepts.md`, and every sentence that says no airlock pod calls a lent tool yet.
    `docs/lending.md` and the rest of the design's section 13 are plan P's. No release notes file.

## Questions at approval

1. Decisions 5, 6, 7 and 9.
2. **The execution method.**

Task 12's install is a kind cluster on this machine (Decision 11), as for plan N's checks; say so if the demo is
wanted instead.

## Review Focus

1. **A lending withdrawn between the list and the call.** The entry answers the call 404 or `-32602`. Expected: that
   call is `not_lent`, the model is told, nothing is retried, the exchange goes on with its other calls. Test:
   `borrowing.json` cases `call-withdrawn` and `call-unknown-tool`.
2. **Two lending airlocks, one silent.** Expected: the exchange waits 3 s at most for its lists, offers the other
   airlock's tools, and reports the silent one's as `lender_unreachable`. Test: `lender-silent` (its runner times the
   exchange's opening under 4 s).
3. **`borrowed.json` swapped under a running pod between two exchanges.** Expected: the second exchange reads the new
   file and lists again. Test: `nothing-kept-between-exchanges`.
4. **An exchange with less time left than the budgets.** Expected: the exchange's own limit holds, not the 3 s or
   the 20 s. Test: the `givenLittleTimeLeft…` tests of Tasks 4 and 5 and their Python twins in Tasks 7 and 8.
5. **A greeting while every borrowed tool is unavailable.** Expected: the greeting is answered as written, and the
   tool errors are reported. Test: `greeting-with-tools-unavailable`.

## File structure

`L/` is `libs/config/src/main/java/com/reportix/aisolate/config/`, `LT/` its tests'; `R/` is
`libs/runtime-python/src/aisolate_runtime/`, `RT/` `libs/runtime-python/tests/`; `A/` is
`apps/airlock/src/main/java/com/reportix/aisolate/airlock/`, `AT/` its tests'; `P/` is
`apps/airlock-python/src/aisolate_airlock/`, `PT/` `apps/airlock-python/tests/`; `SDK/` is
`libs/sdk/src/main/java/com/reportix/aisolate/sdk/`, `SDKP/` `libs/sdk-python/src/aisolate/`; `B/` is
`apps/backend/src/main/java/com/reportix/aisolate/backend/`, `BT/` its tests'; `CH/` is `apps/chat/src/`; `CC/` is
`conformance/cases/`.

| Area | Files |
|---|---|
| The borrowed file | `L/Borrowed.java` (new), `R/borrowed.py` (new), `R/lent.py` (its strict reading shared), `CC/lending/borrowed-file.json` (new), `apps/controller/…/render/Renderer.java` |
| The SDKs' evidence | `SDK/Evidence.java`, `SDKP/exchange.py`, their tests |
| The exchange line | `A/domain/chat/audit/{Lender,Unavailable}.java` (new), `A/domain/chat/audit/{AuditEvent,AuditLog}.java`, `A/domain/chat/{ChatEvent,ExchangeAudit,ChatAnswer}.java`, `P/audit.py`, `CC/audit/audit-event.schema.json`, `CC/audit/exchange-borrowed.json` (new), `CC/audit/sealing.json` |
| The Java client | `A/domain/chat/Lenders.java` (new), `A/infrastructure/lending/HttpLenders.java` (new), `A/domain/chat/ToolCallFailedException.java`, `A/infrastructure/config/ChatConfig.java` |
| The Java exchange | `A/domain/airlock/AirlockDefinition.java`, `A/domain/chat/{ChatExchange,AgentLoopService,ExchangeTracing}.java`, `A/domain/chat/BorrowedToolCallback.java` (new) |
| The Python client | `P/lenders.py` (new), `P/mcp_client.py` |
| The Python exchange | `P/exchange.py`, `P/__main__.py`, `P/app.py` |
| The shared cases | `CC/lending/borrowing.json` (new), `CC/lending/entry.json`, `AT/conformance/BorrowingConformanceTest.java` (new), `PT/conformance/test_borrowing.py` (new), `AT/support/LendingEntryStub.java` (new), `PT/support.py` |
| The backend | `B/domain/audit/{AuditService,AuditExport}.java`, tests of `AuditLine`, `AuditTextOpener` and `libs/audit-report` |
| The chat | `CH/lib/{types,events,history,provenance}.ts`, `CH/components/Sources.tsx`, their tests |
| Pages | `docs/*.md` of Decision 15, `conformance/README.md` |
| The cluster run | `scripts/e2e-borrowing.py` (new), `scripts/lending_e2e.py` (new, shared with `e2e-lending-entry.py`), `scripts/e2e-lending-entry.py`, `CONTRIBUTING.md` |

## Before Task 1

- [ ] `git fetch`; the branch is `feat/borrowing-side` off `origin/main`; when `origin/main` moved, rebase onto it.
- [ ] `cm progress show`, then `cm progress task start <n>` before each task and `cm progress task done <n>` once it
  is reviewed and committed.
- [ ] The three open merge requests of the repository are Renovate's (!37, !50, !58). When one of them merges first
  and touches a lock file this branch also touched, rebase and keep both.

---

### Task 1: The borrowed file, in both languages *(guarantee: the secrets; the network paths)*

**Implementer:** Opus 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Create: `L/Borrowed.java`, `LT/BorrowedTest.java`, `LT/conformance/BorrowedFileConformanceTest.java`,
  `CC/lending/borrowed-file.json`, `R/borrowed.py`, `RT/test_borrowed.py`, `RT/conformance/test_borrowed_file.py`
- Modify: `R/lent.py` (its strict JSON reading becomes one function both readers call),
  `apps/controller/src/main/java/com/reportix/aisolate/controller/render/Renderer.java` (the url is
  `Borrowed.address`), `conformance/README.md` (a row in the layout table and a section `## lending/borrowed-file.json`)

**Interfaces:**
- Consumes: `Lent.isSecret(String)`, `Names.SLUG`, `Names.VERSION_LABEL`; Python `lent.is_secret`, `config.SLUG` and
  the version-label pattern of `config.py`.
- Produces:

```java
/** What a chat version's airlock borrows, as its pod reads it from borrowed.json at each exchange. */
public record Borrowed(List<Entry> lendings) {
  public static final String FILE = "borrowed.json";
  public static final Borrowed NOTHING = new Borrowed(List.of());

  /** One lending to this airlock: the lending version, its entry's address, the secret, the tools. */
  public record Entry(
      String space, String airlock, String version, String url, String secret, List<String> tools) {
    /** Without the secret. */
    @Override public String toString();
  }

  /** The file of that directory; NOTHING for a null or blank directory and any file parse refuses. Never throws. */
  public static Borrowed read(String dir);
  /** The file's text; NOTHING unless it is the controller's (Decision 1). Never throws, never logs. */
  public static Borrowed parse(String json);
  /** The entry of that lending airlock; empty for null and an airlock that lends this one nothing. */
  public Optional<Entry> lending(String lendingAirlock);
  /** http://<space>-<airlock>-<version>-airlock:8082/lending/mcp */
  public static String address(String space, String airlock, String version);
}
```

  Python, `aisolate_runtime.borrowed`: `FILE`, `NOTHING`, `Entry(space, airlock, version, url, secret, tools)` (a frozen
  dataclass whose `secret` has `repr=False`), `Borrowed(lendings: tuple[Entry, ...])` with `lending(airlock) -> Entry |
  None`, `read(directory) -> Borrowed`, `parse(text) -> Borrowed`, `address(space, airlock, version) -> str`.

- [ ] **Step 1: Write `CC/lending/borrowed-file.json`.** `secrets`: `hr-contracts` is the base64url, no padding, of
  `borrowing conformance secret no. 1`, `budget` of `… no. 2`, which the description says, so nobody takes them for a
  credential. `file` is the text the controller writes for two lendings, compact and sorted by airlock:
  `budget` from `finance`, `v3`, tools `["read_budget"]`; `hr-contracts` from `hr-acme`, `v2`, tools
  `["read_headcount","read_salaries"]`, each `url` its address. A case has `file` (a text, or null for no file) and
  `expect.lendings`: `[{space, airlock, version, url, tools}]` in the file's order, the secret compared apart as
  `expect.secrets` (`{airlock: the secret}`), or `[]`. Cases, by id:

  | Id | Expect |
  |---|---|
  | `the-controllers-file` | both entries |
  | `no-file`, `empty-file`, `cut-short` (the file's first 60 characters), `not-json`, `a-list`, `from-an-object`, `from-absent` | `[]` |
  | `url-of-another-host`, `url-with-https`, `url-of-another-port`, `url-of-another-path`, `url-with-a-trailing-slash`, `url-of-another-version` | `[]`: the whole file lends nothing |
  | `version-not-a-label`, `space-not-a-slug`, `airlock-not-a-slug`, `airlock-empty` | `[]` |
  | `secret-of-42-characters`, `secret-with-padding`, `secret-standard-base64`, `secret-absent`, `secret-a-number` | `[]` |
  | `tools-a-string`, `a-tool-empty`, `a-tool-a-number`, `tools-absent` | `[]` |
  | `one-airlock-in-two-entries` | `[]` |
  | `a-member-written-twice`, `nan`, `a-number-of-1001-digits` | `[]`, as `lent.json` reads them |
  | `an-unknown-member` (`"models": []` in an entry, `"v": 2` beside `from`) | both entries, as without it |
  | `tools-empty` (`hr-contracts` lent no tool) | both entries, `hr-contracts` with `tools` `[]` |

- [ ] **Step 2: Write the runners and `BorrowedTest`, and run them** → FAIL (no `Borrowed`). `BorrowedTest`:
  `givenAnEntry_whenPrinted_thenTheSecretIsNowhere` (`toString()` of the entry and of the record holds neither the
  secret nor any 43-character run of the base64url alphabet); `givenADirectory_whenTheFileIsUnreadable_thenNothingIsLent`
  (a directory named `borrowed.json`, a file not UTF-8); `givenTheControllersAddress_whenAddressed_thenItIsThePodsName`
  (`address("hr-acme","hr-contracts","v2")` is `http://hr-acme-hr-contracts-v2-airlock:8082/lending/mcp`). Python's
  `test_borrowed.py` the same, `repr` for `toString`.

- [ ] **Step 3: Implement `Borrowed`** with `Lent`'s reader settings (strict duplicates, no `NaN`, Jackson's number
  limit), the entries checked in order, whole or `NOTHING`. Then `R/borrowed.py`, its strict JSON reading taken from
  `lent.py` as one function both call. Then `Renderer.buildLendingSecret` writes `Borrowed.address(…)` as `url`.

- [ ] **Step 4: Run** `./gradlew :libs:config:test :apps:controller:test --tests '*Renderer*'` and `uv run pytest`
  in `libs/runtime-python` → PASS; the controller's expected release YAML unchanged.

- [ ] **Step 5: Commit** `feat(config): read what a version's airlock borrows from borrowed.json`.

### Task 2: The SDKs' evidence names its lending airlock *(mechanical: Sonnet 5.5)*

**Implementer:** Sonnet 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Modify: `SDK/Evidence.java`, `SDKP/exchange.py`
- Test: `libs/sdk/src/test/java/com/reportix/aisolate/sdk/EvidenceTest.java` (new), `libs/sdk-python/tests/test_exchange.py`

**Interfaces:**
- Produces:

```java
/** @param lendingAirlock the airlock that lent the tool; "" for an own tool's result and for passages */
public record Evidence(String id, String source, String contentJson, String lendingAirlock) {
  public Evidence { lendingAirlock = lendingAirlock == null ? "" : lendingAirlock; }
  /** An own tool's result or passages: no lending airlock. */
  public Evidence(String id, String source, String contentJson);
  /** A borrowed tool's result, as the airlock pod hands it a verifier. @param tool {@code <airlock>/<tool>} */
  public static Evidence borrowed(String id, String tool, String contentJson);
}
```

  Python: `Evidence(id, source, content_json, lending_airlock: str = "")` and the classmethod `Evidence.borrowed(id,
  tool, content_json)`.

- [ ] **Step 1: Write the tests.** `givenABorrowedTool_whenItsEvidenceIsMade_thenSourceIsTheToolAndTheAirlockIsNamed`
  (`borrowed("ev-2", "hr-contracts/read_headcount", "{}")`: `source` `hr-contracts/read_headcount`, `lendingAirlock`
  `hr-contracts`); `givenThreeArguments_whenMade_thenTheLendingAirlockIsEmpty`;
  `givenANameThatIsNoBorrowedTool_whenMade_thenItIsRefused` (parameterized: `read_headcount`, `a/b/c`, `/read`,
  `hr-contracts/`, `Hr/read`: `IllegalArgumentException` naming the form `<airlock>/<tool>`). The Python twins, with
  `ValueError`.
- [ ] **Step 2: Run** `./gradlew :libs:sdk:test` and the SDK's pytest → FAIL.
- [ ] **Step 3: Implement.** The airlock id is held to `^[a-z]([a-z0-9-]{0,39}[a-z0-9])$` written in the SDK itself:
  the SDK depends on nothing. The javadoc and docstring say what `lendingAirlock` is.
- [ ] **Step 4: Run** the same → PASS; `./gradlew :apps:cli:test` (the templates compile and pass against the SDK).
- [ ] **Step 5: Commit** `feat(sdk): a tool's evidence names the airlock that lent it`.

### Task 3: The exchange line names each borrowed call's lender, in both airlocks *(guarantee: what is stored and what leaves in clear)*

**Implementer:** Opus 5.5. **Reviewer:** Opus 5.5. The Java half is reviewed before the Python half is written; both
land in this task because the shared cases change under both runners.

**Files:**
- Create: `A/domain/chat/audit/Lender.java`, `A/domain/chat/audit/Unavailable.java`, `CC/audit/exchange-borrowed.json`
- Modify: `A/domain/chat/audit/AuditEvent.java`, `A/domain/chat/audit/AuditLog.java`, every `new AuditEvent.Tool(`
  site, `A/domain/chat/{ChatEvent,ExchangeAudit,ChatAnswer}.java`, `P/audit.py`, `CC/audit/audit-event.schema.json`,
  `CC/audit/sealing.json` (a case `exchange-borrowed`), `conformance/README.md`
- Test: `AT/domain/chat/AuditConformanceTest.java`, `AT/…/SealingConformanceTest.java`,
  `AT/domain/chat/audit/AuditLogTest.java`, `AT/domain/chat/ChatAnswerTest.java`, `PT/conformance/test_audit.py`,
  `PT/conformance/test_sealing.py`, `PT/test_audit_sink.py` (or wherever the Python counters are tested)

**Interfaces:**
- Produces:

```java
/** The lending version of a borrowed call, as borrowed.json names it: its space, its airlock, its label. */
public record Lender(String space, String airlock, String version) {}

/** A borrowed tool the exchange did not offer: its documents' name and why (not_lent, lender_unreachable, failed). */
public record Unavailable(String name, String error) {}
```

  `AuditEvent.Tool` gains `@JsonInclude(NON_NULL) Lender lender` as its second component, after `name`;
  `AuditEvent` gains `@JsonInclude(NON_NULL) List<Unavailable> unavailable` right after `tools`, null unless it holds
  one. `AuditLog.BORROWING_CALLS = "aisolate.borrowing.calls"` and `AuditLog.BORROWING_UNAVAILABLE =
  "aisolate.borrowing.unavailable"`. `ChatEvent.ToolCall` and `ChatEvent.ToolError` gain `@JsonIgnore Lender lender`
  (null for an own tool and for an unavailable tool); `ChatEvent.ToolError.callId` and
  `ChatAnswer.ToolErrorSummary.callId` may be null (an unavailable tool). `ExchangeAudit` writes a `ToolCall`'s lender
  on its entry and a `ToolError` without a call id into `unavailable`, never into `tools`. Python: the events'
  audit-only key `_lender` (`{space, airlock, version}`), `audit.ExchangeAudit` mapping them alike, the line's keys in
  Java's order, the counters `aisolate_borrowing_calls` and `aisolate_borrowing_unavailable`.

- [ ] **Step 1: Write the schema's rules and the example.** `tools.items` gains `lender`, an object of exactly
  `space`, `airlock` and `version` (a label), in that order, after `name`; its `error` enum gains `not_lent`,
  `lender_unreachable` and `limit`. The line gains `unavailable`, an array, `minItems` 1, of objects of exactly `name`
  (a borrowed name, `^[a-z]([a-z0-9-]{0,39}[a-z0-9])/.+$`) and `error` (`not_lent`, `lender_unreachable`, `failed`),
  after `tools`. Each rule of `allOf` for `refusal` and `tool_call` forbids `unavailable` and a tool entry's `lender`;
  the descriptions say where each goes, that both are readable on a sealed line and named by no part's additional
  authenticated data. `exchange-borrowed.json`: a clear exchange of `planning/workforce-cost/v1` with one own call,
  one borrowed call `hr-contracts/read_headcount` from `hr-acme/hr-contracts/v2` that read 4 rows, and `unavailable`
  `[{"name": "budget/read_budget", "error": "not_lent"}]`. `sealing.json`'s `exchange-borrowed`: that line sealed,
  `parts.tools` one part per call, `lender` and `unavailable` readable and bound by nothing.
- [ ] **Step 2: Extend the runners and run them** → FAIL. `AuditConformanceTest` builds `exchange-borrowed.json`
  through `AuditEvent` and compares the bytes; holds the schema to its new rules: the example is refused once changed
  to a refusal or a `tool_call` with `unavailable`, a `tool_call` whose entry has a `lender`, an `unavailable` entry
  with `limit`, with a key of its own or an empty `unavailable`; and every existing example keeps its bytes.
  `SealingConformanceTest` seals `exchange-borrowed` byte for byte. `AuditLogTest`:
  `givenAnExchangeWithABorrowedCall_whenRecorded_thenItCountsByItsLender` (`aisolate.borrowing.calls` once with
  `airlock`, `version`, `lender` `hr-contracts`, `tool` `hr-contracts/read_headcount`, `outcome` `answered`;
  `aisolate.tool.calls` once by that name too); `givenAnUnavailableTool_whenRecorded_thenItCountsByItsReason`
  (`aisolate.borrowing.unavailable` with `reason` `not_lent`, `lender` `budget`; no `aisolate.tool.calls` for it);
  `givenAnOwnCall_whenRecorded_thenNoBorrowingCounterMoves`. `ChatAnswerTest`:
  `givenAnUnavailableTool_whenCollected_thenItsToolErrorHasNoCallId`. The Python runners and counter tests, the same
  by their Python names.
- [ ] **Step 3: Implement** the Java half: the two records, the components, the events' fields, `ExchangeAudit`'s
  mapping and the counting in `AuditLog.count(AuditEvent)`. A `failed` call's entry keeps its `lender` (the call was
  made). `AuditSeal` needs no change: check it by the sealing case, not by reading. Run
  `./gradlew :apps:airlock:test` → PASS; the Java half reviewed. Then the Python half in `P/audit.py`.
- [ ] **Step 4: Run** `./gradlew :apps:airlock:test pythonTest` → PASS.
- [ ] **Step 5: Commit** `feat(airlock): the exchange line names a borrowed call's lender and what was unavailable`.

### Task 4: The Java client of a lending entry *(guarantee: the secrets; the network paths; what leaves in clear)*

**After:** Task 1

**Implementer:** Opus 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Create: `A/domain/chat/Lenders.java`, `A/infrastructure/lending/HttpLenders.java`,
  `AT/infrastructure/lending/HttpLendersTest.java`, `AT/support/LendingEntryStub.java`
- Modify: `A/domain/chat/ToolCallFailedException.java`, `A/infrastructure/config/ChatConfig.java` (the bean),
  `AT/ArchitectureTest.java` if a rule names the new package

**Interfaces:**
- Consumes: `Borrowed`, `Borrowed.Entry` (Task 1); `McpToolClient.ToolSpec`.
- Produces:

```java
/** The lending entries a version's airlock borrows from, as one exchange sees them. Authorises every request as the
 *  user of the current request, on the calling thread; none of its callers sees, carries or names a credential. */
public interface Lenders {
  /** borrowed.json as it is now: read at each call, never kept. */
  Borrowed borrowed();

  /** One tools/list per lending, all sent at once; whatever has not answered when the budget ends is Unreachable. */
  Map<String, Listing> list(List<Borrowed.Entry> lendings, String borrowingVersion, Duration budget);

  /** One tools/call, never retried: the result's first text.
   *  @throws ToolCallFailedException with the error word and the model's sentence of Decision 4 */
  String call(Borrowed.Entry lending, String tool, Map<String, Object> arguments, String borrowingVersion,
      Duration timeout);

  sealed interface Listing {
    record Listed(List<McpToolClient.ToolSpec> tools) implements Listing {}
    record NotLent() implements Listing {}
    record Unreachable() implements Listing {}
    record Failed() implements Listing {}
  }
}
```

  `ToolCallFailedException`: the constants `NOT_LENT = "not_lent"`, `LENDER_UNREACHABLE = "lender_unreachable"`,
  `LIMIT = "limit"` and the sentences `NO_LONGER_LENT`, `LENDER_UNREACHABLE_SENTENCE`, `LENDER_FAILED` of Decision 4;
  `static ToolCallFailedException borrowed(String sentence, String error)`, which takes the six words, while
  `categoryOf(Object)` still reads a tool server's word as one of its three; `dataUnreadable()` true for
  `login_refused`, `unreachable`, `lender_unreachable` and `not_lent`.

  `HttpLenders(HttpClient http, JsonMapper json, String lendingDir)`: one `HttpClient` for the pod, HTTP/1.1, no
  proxy; `borrowed()` is `Borrowed.read(lendingDir)`.

**To the line.** At the start of `list` and of `call`, on the calling thread: the person's token from the security
context (none: `IllegalStateException`, nothing sent, as `McpSyncToolClient`), and the W3C headers of the current span.
Each request: `POST` to the entry's `url` as read, the headers of Decision 4 and nothing else, the body written with
`json` from a map, `id` a counter of the client. A list's futures are awaited together until the budget ends; any
still running is cancelled and is `Unreachable`. A body is read as JSON, or, when the answer is `text/event-stream`,
the first `data:` line whose `id` is the request's (as `mcp_client._message`). The mapping is Decision 2's and
Decision 4's tables, nothing more. Logged: the lending airlock, the method and the outcome word at WARN for a failure,
never the url's query (it has none), a header, the body or an exception's message. No retry anywhere.

- [ ] **Step 1: Write `LendingEntryStub`,** a JDK `HttpServer` that the tests and Task 6's runner give the client as
  its proxy (`HttpClient.newBuilder().proxy(ProxySelector.of(<the stub>))`), so a request goes out exactly as in
  production, absolute URI and `Host` the lending pod's, and the stub reads `getRequestURI()`. Per lending airlock
  (by `Host`) it answers a list and each tool as set: a JSON-RPC result, a JSON-RPC error, a status, an event-stream
  answer, or silence (hold the exchange open until the test ends). It keeps every request: URI, headers, body.
- [ ] **Step 2: Write `HttpLendersTest`** and run it → FAIL:
  - `givenTwoLendings_whenListed_thenEachIsAskedOnceAtItsAddressWithTheThreeHeaders` (URI
    `http://hr-acme-hr-contracts-v2-airlock:8082/lending/mcp`; `Authorization` the test token, `AIsolate-Lending` the
    secret, `AIsolate-Borrowing-Version` `v1`, the content headers, `traceparent` of the current span, no `baggage`,
    no other header of the client's own; the body `{"jsonrpc":"2.0","id":<n>,"method":"tools/list","params":{}}`);
  - `givenOneLendingSilent_whenListed_thenItIsUnreachableWhenTheBudgetEnds` (budget 300 ms; the other answered;
    returns within 1 s);
  - `givenListAnswers_whenListed_thenEachMapsAsDecidedTwo` (parameterized: 200 with tools, 200 with `tools: []`,
    404, 401, 500, 200 `{}`, a JSON-RPC error, an event stream with the result, a refused port → `Listed`,
    `Listed([])`, `NotLent`, `Failed`, `Failed`, `Failed`, `Failed`, `Listed`, `Unreachable`);
  - `givenACall_whenSent_thenItsBodyIsTheToolAndArgumentsWithoutMeta`;
  - `givenCallAnswers_whenCalled_thenEachMapsToTheWordAndSentenceOfDecisionFour` (parameterized over the table's
    rows, the limit message with 30 and with a message of 7 digits, which is `failed`);
  - `givenAFailedCall_whenCalled_thenTheEntryReceivedItOnce`;
  - `givenLittleTimeLeft_whenCalled_thenTheTimeoutIsWhatWasGiven` (timeout 200 ms against a silent stub:
    `lender_unreachable` within 1 s);
  - `givenNoUserOnTheThread_whenListedOrCalled_thenNothingIsSent`;
  - `givenAnyFailure_whenLogged_thenNeitherTheSecretNorTheTokenIsInTheLog` (captured output, every row of the table);
  - `givenABorrowedFileUnderTheDirectory_whenAskedTwice_thenEachReadsTheFileAsItIsThen`.
- [ ] **Step 3: Implement** `Lenders`, `HttpLenders`, the exception's additions and the bean (`aisolate.lending.dir`,
  blank on a pod started by hand: `borrowed()` is then `NOTHING`).
- [ ] **Step 4: Run** `./gradlew :apps:airlock:test --tests '*HttpLenders*' --tests '*Architecture*'` → PASS.
- [ ] **Step 5: Commit** `feat(airlock): a client of the lending entries this airlock borrows from`.

### Task 5: Borrowed tools in the Java exchange *(guarantee: authorization: gate 3, the person a lender does not admit, nothing at the door; what is stored)*

**After:** Task 1, Task 2, Task 3, Task 4

**Implementer:** Opus 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Create: `A/domain/chat/BorrowedToolCallback.java`
- Modify: `A/domain/airlock/AirlockDefinition.java` (and its `new AirlockDefinition(` sites),
  `A/domain/chat/{ChatExchange,AgentLoopService,ExchangeTracing}.java`, `A/infrastructure/config/ChatConfig.java`
- Test: `AT/domain/chat/AgentLoopServiceTest.java`, `AT/application/DoorIntegrationTest.java`,
  `AT/support/FakeToolClient.java` (a `FakeLenders` beside it)

**Interfaces:**
- Consumes: `Lenders`, `Lenders.Listing`, `ToolCallFailedException.borrowed` and its words (Task 4); `Lender`,
  `ChatEvent.ToolCall.lender`, `ChatEvent.ToolError.lender` and a null `callId` (Task 3); `Evidence(id, source,
  contentJson, lendingAirlock)` (Task 2); `Borrowed` (Task 1); `BorrowedTool` (plan M).
- Produces: `AirlockDefinition.borrowed()`, `List<BorrowedTool>`, the version's borrowed tools in `spec.tools`
  order, from `AirlockVersionDocument.borrowedTools()`, empty for a gateway; `AgentLoopService` takes `Lenders` after
  `McpToolClient`; `ExchangeTracing.borrowedTools(AirlockDefinition, Supplier<T>)` (the `borrowed tools` span) and the
  `tool` span tagged `aisolate.lender` when a lender is given.

**To the line.** In `ChatExchange.open`, after the own listing and before the handlers: Decision 2, from
`lenders.borrowed()` read once for the exchange, `lenders.list(…)` under `tracing.borrowedTools`, the budget
`min(3 s, deadline − now)`. Each offered tool becomes a `BorrowedToolCallback(ToolSpec spec, BorrowedTool tool,
Borrowed.Entry lending, ChatExchange exchange)` whose `ToolDefinition` name is `tool.modelName()` and whose call runs
`exchange.runBorrowed(tool, lending, toolInput)`. Then Decision 3's events. `runBorrowed` is `runTool` with the
documents' name for the `tool_call` event, the repeat key, the `declaredArguments`, the evidence, the caption and the
log line; `lenders.call(lending, tool.tool(), arguments, airlock.version(), min(20 s, deadline − now))` in the
place of `toolServer.callTool`; `new Evidence(id, tool.name(), text, tool.airlock())`; the `ToolCall` and
`ToolError` events carrying `new Lender(lending.space(), lending.airlock(), lending.version())`. The tool failures,
the data failures and the nudge count calls, never unavailable tools.

- [ ] **Step 1: Write the tests** in `AgentLoopServiceTest`, with a `FakeLenders` that answers lists and calls as a
  test sets and records them, and the `ScriptedChatModel`; run them → FAIL:
  - `givenABorrowedToolOffered_whenTheModelCallsIt_thenItIsCalledByItsLendingNameAndGrounded` (the model is offered
    `estimate_cost`, `hr-contracts__read_headcount` with the list's description and schema; the lender receives
    `read_headcount` with the model's arguments and `v1`; the events name `hr-contracts/read_headcount`; the figure is
    sourced from that evidence; the verifier's `evidence()` holds it with `lendingAirlock` `hr-contracts`; the line's
    entry has the lender and the rows' hash);
  - `givenTheLenderListsNothing_whenAsked_thenTheModelIsNotOfferedItsToolsAndNothingIsSaid` (no `tool_error`, no
    `unavailable`, no call);
  - `givenUnavailableTools_whenAsked_thenEachIsAToolErrorBeforeTheModelAndOnTheLine` (one not in the file, one the
    list lacks, one of a silent lender: three `tool_error` events with null `call_id` before the first model call,
    in `spec.tools` order; `unavailable` holds the three; `tools` holds none of them);
  - `givenAGreetingWhileEveryBorrowedToolIsUnavailable_whenAnswered_thenTheGreetingStands`;
  - `givenThreeCallsOneBorrowed_whenTheModelAsksAFourth_thenItIsNotRun`;
  - `givenTheSameBorrowedCallTwice_whenRun_thenTheLenderIsCalledOnce`;
  - `givenEveryCallUnreachable_whenAnswered_thenTheDataCouldNotBeReached`;
  - `givenLittleTimeLeft_whenListing_thenTheBudgetIsTheTimeLeft` (deadline 500 ms away: the budget given is ≤ 500 ms);
  - `givenTwoExchanges_whenTheFileChangesBetween_thenTheSecondReadsItAndListsAgain`.
  In `DoorIntegrationTest`: `givenAVersionThatBorrows_whenItsDoorIsListed_thenNoBorrowedToolIsThere` (its
  `borrowed.json` lends `read_headcount`; the door lists the own tools alone and the fake lenders receive nothing).
- [ ] **Step 2: Implement** to the line above.
- [ ] **Step 3: Run** `./gradlew :apps:airlock:test` → PASS (every existing test with `FakeLenders` lending nothing).
- [ ] **Step 4: Commit** `feat(airlock): borrow tools from other airlocks in an exchange`.

### Task 6: The borrowing cases, and the Java runner *(guarantee: authorization; the network paths; what is stored)*

**After:** Task 4, Task 5

**Implementer:** Opus 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Create: `CC/lending/borrowing.json`, `AT/conformance/BorrowingConformanceTest.java`
- Modify: `CC/lending/entry.json` (the case `a-borrowing-pods-request`), `conformance/README.md` (a row and a section
  `## lending/borrowing.json`; the new case in `## lending/entry.json`)

**Interfaces:**
- Consumes: Task 5's exchange through the pod's chat endpoint; `LendingEntryStub` (Task 4); `McpServerStub`,
  `ScriptedChatModel`, `ConformanceIssuer` (existing support).

**The file.** `version`: `planning/workforce-cost/v1`, revision `3f1c0a9e2b7d`, roles `["planner"]`, callers
`["acme-chat"]`, tool callers `["agents"]`, `tools` `["estimate_cost", "hr-contracts/read_headcount",
"hr-contracts/read_salaries", "budget/read_budget"]`, testers absent. `tool_server`: its own `estimate_cost`. `borrowed`:
`borrowed-file.json`'s file. `lenders`: by airlock, the list each answers by default (`hr-contracts`: `read_headcount`,
`read_salaries`; `budget`: `read_budget`, each with a description and an input schema) and each tool's result (rows of
`hr.headcount` with labels; `finance.budget`). `person`: claims of `pat@acme.example`, role `planner`, through
`acme-chat`. A case has `model` (the scripted replies: `{"tool_call": {name, arguments}}` or `{"answer": text}`),
optional `lenders` and `borrowed` (a text, or null for no file) laid over the file's, optional `testers`, optional
`exchanges` (2 for the case that asks twice), and `expect`: `offered` (the names the model was offered, in order),
`events` (the stream's events by type and the fields given), `requests` (by lending airlock, each `{method,
headers, body}` received; `<secret>`, `<token>` and `<traceparent>` placeholders), `line` (the clear line's `tools`,
`unavailable` and `outcome`), `answer`. Cases, by id:

| Id | Expect |
|---|---|
| `a-borrowed-call` | offered `estimate_cost`, `hr-contracts__read_headcount`, `hr-contracts__read_salaries`, `budget__read_budget`; one list each, then one `tools/call` to `hr-contracts`, pinned to the header and the byte of the body; events in the documents' name; the figure sourced from the borrowed evidence; the entry with `lender` and `rows_hash`; no `unavailable` |
| `not-admitted-at-one-lender` (`hr-contracts` lists `[]`) | offered `estimate_cost`, `budget__read_budget`; no `tool_error`; no `unavailable` |
| `not-admitted-anywhere` | offered `estimate_cost`; nothing reported |
| `not-in-the-borrowed-file` (no `budget` entry) | `budget` receives nothing; a `tool_error` `{call_id: null, tool: "budget/read_budget", error: "not_lent"}` before the first `tool_call`; `unavailable` names it |
| `no-borrowed-file` | no request at all; three `not_lent`; `estimate_cost` offered |
| `withdrawn-from-the-list` (`hr-contracts` lists `read_headcount` alone) | `hr-contracts/read_salaries` `not_lent` |
| `a-tool-listed-that-is-not-borrowed` (`hr-contracts` also lists `read_payroll`) | `read_payroll` offered under no name |
| `lender-404-at-the-list` | both `hr-contracts` tools `not_lent` |
| `lender-silent` | both `lender_unreachable`; `budget__read_budget` offered; the opening took under 4 s |
| `lender-500-at-the-list`, `list-not-json-rpc` | both `failed` |
| `call-withdrawn` (404), `call-unknown-tool` (`-32602`) | `not_lent`; the model told `Error: the tool is no longer lent to this airlock`; one call received |
| `call-over-the-limit` (`-32000` `Tool call limit reached: 30 calls per minute`) | `limit`; the model told that sentence |
| `call-other-error` (`-32603`) | `failed`; `Error: the lending airlock could not answer the call` |
| `call-silent` (the runner's call timeout 1 s) | `lender_unreachable`; `Error: the lending airlock could not be reached`; one call |
| `call-error-result` (`isError`, text `the data source refused the login`) | `failed`, `data_source` null; the model told `Error: the data source refused the login` |
| `call-unreadable` | `failed`; `Error: the tool server returned an unreadable result` |
| `call-silent-deny` (`row_count` 0) | the evidence with 0 rows; the answer `I don't know` |
| `every-call-unreachable` | the answer `I couldn't reach the data to answer this.` |
| `greeting-with-tools-unavailable` (no file; the model answers `Hello!`) | the answer `Hello!`; three `tool_error`s |
| `three-calls-with-a-borrowed-one` | the fourth call not run; the model asked to answer from the evidence |
| `repeated-borrowed-call` | one call received |
| `draft-tester` (`testers` the person) | as `a-borrowed-call` |
| `draft-anyone-else` (`testers` another e-mail) | the chat's 403, a `refusal` line `tester`; no lender receives anything |
| `nothing-kept-between-exchanges` (`exchanges` 2, `budget` removed from the file between them) | two lists of `hr-contracts`; the second exchange reports `budget/read_budget` `not_lent` |
| `the-door-lists-no-borrowed-tool` (a `tools/list` at the version's door through `agents`) | the own tool alone; no lender receives anything |

`entry.json`'s `a-borrowing-pods-request`: the exact `tools/list` and `tools/call` of `a-borrowed-call` (headers and
bytes, `traceparent` a fixed value), posted to the lending entry of `entry.json`'s version: answered as any proven
request, the call relayed and its line written.

- [ ] **Step 1: Write the two files and the README's sections.**
- [ ] **Step 2: Write `BorrowingConformanceTest`:** per case, a pod of its own (the file's version, a `borrowed.json`
  in a temporary lending directory, an `HttpLenders` whose client has the stub as its proxy, the scripted model, the
  MCP server stub); it asks through the chat endpoint and compares what the case pins. For `call-silent` the runner
  wraps its `Lenders` so that every call's timeout is at most 1 s, a support class, never a setting of the pod; for
  `nothing-kept-between-exchanges` it rewrites `borrowed.json` between the two asks. Run it → PASS, or fix Task 5
  where a case fails and say so in the commit.
- [ ] **Step 3: Run both entry runners,** `./gradlew :apps:airlock:test --tests '*LendingEntryConformance*'` and
  `uv run pytest tests/conformance/test_lending_entry.py` in `apps/airlock-python` → PASS with the new case.
- [ ] **Step 4: Commit** `test(airlock): the borrowing cases both airlocks run`.

### Task 7: The Python client of a lending entry *(guarantee: the secrets; the network paths; what leaves in clear)*

**After:** Task 1, Task 4

**Implementer:** Opus 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Create: `P/lenders.py`, `PT/test_lenders.py`
- Modify: `P/mcp_client.py` (the error words and `data_unreadable`), `PT/support.py` (a `LendingEntryStub` as an
  httpx transport)

**Interfaces:**
- Consumes: `aisolate_runtime.borrowed` (Task 1).
- Produces:

```python
class Listed(NamedTuple): tools: tuple[ToolSpec, ...]
class NotLent(NamedTuple): ...
class Unreachable(NamedTuple): ...
class ListFailed(NamedTuple): ...
Listing = Listed | NotLent | Unreachable | ListFailed

class Lenders:
    def __init__(self, directory: str | None, transport=None): ...
    def borrowed(self) -> Borrowed: ...                      # read at each call
    async def list(self, lendings: Sequence[Entry], bearer: str, borrowing_version: str,
                   budget: float) -> dict[str, Listing]: ...
    async def call(self, lending: Entry, tool: str, arguments: dict, bearer: str, borrowing_version: str,
                   timeout: float) -> str: ...               # ToolCallFailedException(sentence, word)
```

  `mcp_client`: `NOT_LENT`, `LENDER_UNREACHABLE`, `LIMIT` and the three sentences, the same text as Java's;
  `ToolCallFailedException.borrowed(sentence, error)`; `category_of` unchanged; `data_unreadable` as Java's.

The same to the line as Task 4, in anyio: the lists in one task group under `anyio.move_on_after(budget)`, a list not
done then `Unreachable`; the body read as `mcp_client._message` reads one; the headers from `tracing.trace_headers()`
of the current span.

- [ ] **Step 1: Write `test_lenders.py`**, each of Task 4's tests by its Python name, through the stub transport,
  which sees the URL as sent; run → FAIL.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Run** `uv run pytest tests/test_lenders.py` and `uvx ruff@0.17.6 check` in `apps/airlock-python` →
  PASS.
- [ ] **Step 4: Commit** `feat(airlock-python): a client of the lending entries this airlock borrows from`.

### Task 8: Borrowed tools in the Python exchange, and its runner *(guarantee: authorization; what is stored)*

**After:** Task 2, Task 3, Task 6, Task 7

**Implementer:** Opus 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Create: `PT/conformance/test_borrowing.py`, `PT/test_borrowing_pod.py`
- Modify: `P/exchange.py`, `P/__main__.py`, `P/app.py` (only where the agent is built), `PT/support.py`,
  `PT/test_chat.py`, `PT/test_door.py`

**Interfaces:**
- Consumes: `Lenders` and its listings (Task 7); the events' `_lender` and a null `call_id` (Task 3);
  `Evidence(…, lending_airlock)` (Task 2); `borrowing.json` (Task 6); plan N's `lending_pod`.
- Produces: `Airlock.borrowed: tuple[BorrowedTool, ...] = ()` (from `Version.borrowed_tools`); `AgentLoop(model,
  tool_server, handlers, audit_log, max_duration, lenders=None)`, `None` lending nothing.

Task 5's line to the line, in `ChatExchange.open`, `ask` (a borrowed model name runs `run_borrowed`) and `run_tool`;
the lists under `tracing.span("borrowed tools", …)`.

- [ ] **Step 1: Write the tests** and run them → FAIL: `test_borrowing.py` runs every case of `borrowing.json` as
  the Java runner does, through the pod's ASGI callable with its lifespan entered and a `Lenders` over the stub
  transport; `test_chat.py` gains each of Task 5's `AgentLoopServiceTest` tests by its Python name; `test_door.py`
  gains the door with no borrowed tool; `test_borrowing_pod.py` is the Python pairing in process:
  `test_given_a_python_lending_pod_when_a_python_pod_borrows_then_the_rows_hash_is_the_lenders` (the borrowing pod's
  `Lenders` reaches plan N's `lending_pod` through its ASGI transport; one exchange calls `hr-contracts__read_records`;
  the borrowing line's entry and the lending pod's `tool_call` line have one `rows_hash` and one `trace_id`, and the
  lending line's `borrower` is the borrowing pod's space, airlock and `v1`), and
  `test_given_a_person_the_lender_does_not_admit_when_asked_then_the_tool_is_not_offered`.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Run** `./gradlew pythonTest` and `uvx ruff@0.17.6 check` in `apps/airlock-python` → PASS.
- [ ] **Step 4: Commit** `feat(airlock-python): borrow tools from other airlocks in an exchange`.

### Task 9: The backend takes and reads a line with borrowed calls *(guarantee: what is stored)*

**After:** Task 3

**Implementer:** Opus 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Modify: `B/domain/audit/AuditService.java` (`dataErrorOf` skips an entry with a `lender`),
  `B/domain/audit/AuditExport.java` (prints a borrowed call's lender and the unavailable tools)
- Test: `BT/domain/audit/AuditLineTest.java`, `BT/domain/audit/AuditServiceTest.java`,
  `BT/domain/audit/AuditExportTest.java`, `BT/infrastructure/crypto/AuditTextOpenerTest.java`,
  `libs/audit-report/src/test/java/com/reportix/aisolate/auditreport/AuditReportTest.java`

- [ ] **Step 1: Write the tests** and run them → FAIL where code must change:
  `givenASealedExchangeWithABorrowedCall_whenIngested_thenItIsStoredWithItsLenderAndUnavailable` (sealing and
  development installs; the stored body keeps both, the chain verifies);
  `givenABorrowedCallThatFailed_whenTheDataErrorIsAsked_thenItIsNoDataSourceOfThisAirlock`;
  `givenABorrowedCall_whenExported_thenItsLendingAirlockAndTheUnavailableToolsArePrinted`;
  `givenAnOpeningOfTheBorrowingAirlock_whenItReads_thenItOpensItsExchangeAndNotTheLendersLine` and its mirror for the
  lending airlock (one trace, two lines, each sealed for the person in its own airlock's chain: each opening reads its
  own line's text and not the other's); `givenABorrowedCall_whenReported_thenItIsACallOfItsName` (audit report).
- [ ] **Step 2: Implement** the two changes.
- [ ] **Step 3: Run** `./gradlew :apps:backend:test :libs:audit-report:test` → PASS.
- [ ] **Step 4: Commit** `feat(backend): keep and print an exchange's borrowed calls`.

### Task 10: The chat tells the person of an unavailable source

**After:** Task 5

**Implementer:** Opus 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Modify: `CH/lib/types.ts`, `CH/lib/events.ts`, `CH/lib/history.ts`, `CH/lib/provenance.ts`,
  `CH/components/Sources.tsx`
- Test: `CH/lib/__tests__/events.test.ts`, `CH/lib/__tests__/provenance.test.ts`,
  `CH/components/__tests__/Sources.test.tsx`

`ToolError` gains `"not_lent" | "lender_unreachable" | "limit"`; a `tool_error`'s `call_id` is `string | null`. A
`tool_error` that names no call of the message goes into the message's `unavailable`, `{tool, error}[]`, in the order
received; the history's `tool_errors` with a null `call_id` likewise. `Sources` lists them after the sources, each
`<tool> <words>`. The words, exact: `not_lent` "is not available to this assistant right now", `lender_unreachable`
"could not be reached through its airlock", `limit` "reached the limit of calls you may make in a minute". A word
this build does not know still reads as `failed`.

- [ ] **Step 1: Write the tests** and run `npm test -w apps/chat` → FAIL:
  `it("given a tool error without a call, when it arrives, then it is kept as unavailable")`,
  `it("given an unavailable tool, when the sources render, then it is named with its words")`,
  `it("given the history's tool errors, when one has no call, then it is unavailable")`,
  `it("given each new word, when rendered, then it reads as decided")`.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Run** `npm run lint && npm run format && npm test && npm run build` → PASS.
- [ ] **Step 4: Commit** `feat(chat): tell the person of a borrowed source that was unavailable`.

### Task 11: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 8, Task 9, Task 10

**Implementer:** Sonnet 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Modify: the pages of Decision 15, `conformance/README.md` where Tasks 1, 3 and 6 left a sentence untrue

- [ ] **Step 1: Write.** `docs/security.md`: a section `### A borrowed call` under "One request, step by step" (the
  path from the borrowing pod: the file read at each exchange, the lists, the names, the call and its headers, what
  comes back, no retry, nothing kept, the tester check first, nothing at the door, a sequence diagram in the form of
  the lending entry's); the gates' table (gate 3 lists the borrowed tools it offers); the audit trail's `lender` and
  `unavailable`; the residual risks of the design's section 10 the borrowing pod carries (the person's token presented
  where a tool is lent to it; another team's figures in its answers and conversations; text in rows steering towards
  another team's tools, three calls at most). `docs/audit.md`: a borrowed call on the exchange line, `unavailable`, the
  error words. `docs/observability.md`: the two counters, the span and its tag, the trace the lending pod joins.
  `docs/configuration.md`: `borrowed.json` read at each exchange, the 3 s and 20 s, the address check. `docs/api.md`:
  the chat's `tool_error` with a null `call_id` and the six words, the answer document's `tool_errors`.
  `docs/develop.md`: a tool's evidence names its lending airlock; `Evidence.borrowed` in a verifier's test.
  `docs/verification.md`: a borrowed tool's evidence is grounded as any. `docs/documents.md`: a borrowed tool, how the
  model sees it. `docs/concepts.md`: one paragraph on borrowing, pointing to `docs/security.md`. Remove every sentence
  that says no airlock pod calls a lent tool yet (`grep -n -i "yet" docs/*.md`).
- [ ] **Step 2: Check** that each sentence written matches the code and the cases (the reviewer reads both).
- [ ] **Step 3: Commit** `docs: the borrowing side`.

### Task 12: The four pairings on an install

**After:** Task 6, Task 8

**Implementer:** Opus 5.5. **Reviewer:** Opus 5.5.

**Files:**
- Create: `scripts/e2e-borrowing.py`, `scripts/lending_e2e.py` (the lending's writing, read-back and waiting, moved out
  of `e2e-lending-entry.py`, which imports it)
- Modify: `scripts/e2e-lending-entry.py`, `CONTRIBUTING.md` (one paragraph beside `e2e-lending-entry.py`'s)

The script runs where `kubectl` reaches the install's namespace and its ingress answers, in `e2e-door.py`'s form: one
`PASS` or `FAIL` line a step, the first `FAIL` printing its step's output with every token and anything of a secret's
form replaced, then exit 1. It takes the backend's and the identity providers' URLs, the namespace and context,
`--lender java=<space>/<airlock>/<version>` and `--lender python=…`, `--borrower java=…` and `--borrower python=…`,
`--tool <lender airlock>=<tool>` and `--question <lender airlock>=<text>` per lender, `--lend` and `--withdraw` as
`e2e-lending-entry.py` takes them; from the environment the person (a role at all four airlocks), the outsider (a role
at the borrowing airlocks alone), the auditor and the `agents` client. No token and no secret on a command line or in
its output. Per pairing, borrower *b* and lender *l*:

1. The person asks *b* *l*'s question on the streaming chat endpoint, at most three times until a `tool_call` names
   `<l>/<tool>`: PASS when its evidence names that tool and the `done` frame sources a figure or a table from it.
2. As the auditor, filtered by the run's start: *b*'s exchange line of that trace has the call with `lender` *l*'s
   space, airlock and version and a `rows_hash` *H*; *l*'s `tool_call` line with the same `trace_id` names *b* as its
   `borrower` and has *H*.
3. The person calls `<tool>` at *l*'s door through `agents` with the `tool_call` event's arguments: that line's
   `rows_hash` is *H*.
4. The outsider asks *b* the same question three times: no `tool_call` or `tool_error` names `<l>/<tool>`, *b*'s lines
   have neither the call nor `unavailable`, and *l* has no line of the outsider.

Per borrower: its door's `tools/list` through `agents` names no borrowed tool. Per lender, for both borrowers: the
lending withdrawn (the borrowing airlocks' entries removed from *l*'s `spec.lending`, read back, then waited for until
each borrower's lending Secret names *l* no more, read through `kubectl` and never printed, and a minute more): each
borrower's answer holds `{call_id: null, tool: "<l>/<tool>", error: "not_lent"}` and its line `unavailable` names it;
the lending written again; then *l*'s airlock pod deleted and each borrower asked at once: its answer holds
`lender_unreachable` for `<l>/<tool>`, the step tried again, at most three times, while the pod is not Ready. The
last line says what the run leaves behind.

- [ ] **Step 1: Write the two scripts;** `uvx ruff@0.17.6 check scripts/` → clean; `e2e-lending-entry.py --help`
  unchanged.
- [ ] **Step 2: Commit** `test: the borrowing side end to end on an install, in its four pairings`.
- [ ] **Step 3: Build the install** (Decision 11), its recipe kept in the scratchpad and its outline in the merge
  request: a kind cluster, whose kindnet is first checked to enforce NetworkPolicy (a deny-all and one allow rule);
  the images built from the branch as `scripts/publish-images.sh` builds them and `kind load`ed; the chart's `main`
  installed as a Helm release on them, then this checkout's `crds/` applied server-side; this machine's Ollama, which
  listens on 127.0.0.1 alone, relayed onto the Docker bridge and named as the space's model `granite4.1:8b`. Four
  projects deployed with the CLI from the templates: `company-hr` in Java as `hr-contracts` and in Python as
  `hr-people`, the two lenders, in one space; `company-sales` in Java as `workforce-java` and in Python as
  `workforce-python`, the two borrowers, in another space, each listing `hr-contracts/read_contract_terms` and
  `hr-people/read_contract_terms` beside its own tools and naming `agents` among its tool callers. The person is a
  user whose e-mail is a row of the templates' data with a role all four airlocks admit, the outsider one with a role
  the borrowers alone admit; both are added to the chart's users realm, and `agents` as `CONTRIBUTING.md` describes.
- [ ] **Step 4: Run it** with `--lend --withdraw`, right after a resync of the backend → every line `PASS`; the
  lines go into the merge request. A failure is fixed on the branch, and the run made again whole.

### Task 13: The version, the suites, the review of the whole branch and the merge request

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12

**Implementer:** the planning session itself, on Opus 5.5.

**Files:**
- Modify: `gradle.properties` (`version=`)

- [ ] **Step 1: Version and checks.** Set `version=` to the number after `origin/main`'s at that moment (rebase and
  take the next when another merge request got there first). Run `./gradlew spotlessCheck test`,
  `./gradlew pythonTest`, `npm run lint && npm run format && npm test && npm run build` → all PASS.
- [ ] **Step 2: The review of the whole branch,** before any merge request: every task marked with a guarantee again,
  its diff against the sections of the design it implements (Task 1: 5.1's address and secret as the borrowing pod
  reads them; Tasks 4 and 7: 5.2's headers, 5.4's three seconds, 8's no retry; Tasks 5, 6 and 8: 5.4, 5.5, 8 in the
  borrowing airlock and 9's gate 3; Tasks 3 and 9: section 6's borrowing line); the three points the handoff is strict
  about (nothing at the door and no lending onward; the person a lender does not admit told nothing, an unavailable
  source told; no retry and nothing kept); and the design's section 11 one by one, each named as held by a test or by
  a later plan.
- [ ] **Step 3: The merge request,** after looking at the open merge requests and running pipelines: title
  `feat: borrow tools from other airlocks`, its body the decisions, the questions answered at approval, the review's
  findings, Task 12's lines and what is handed to plan P; then `cm progress plan link --mr <url>`. Merged only when
  Federico Cavalieri asks.

## Handed to plan P

- **The trace page** (Decision 13) and the AIsolate UI's audit page, which shows neither `lender` nor `unavailable` and
  prints the three new words as they are.
- **The backend's resync drops a lending written by hand** (plan N's hand-over, unchanged): Task 12 writes it again as
  `e2e-lending-entry.py` does, until the deploy and the airlock's `PUT` take `lending`.
- **The borrowing team's view** of section 7.2: which borrowed tools are lent now and the tool errors of the last day,
  from the lines this plan writes and `aisolate.borrowing.unavailable`.

## Self-review

- **Coverage of the design.** §3's three rules: both sides admit (Task 5's not-admitted tests, `borrowing.json`), no
  lending onward (Task 5's door test, plan M's loaders), both runtimes (Tasks 6 and 8). §4.3, the names a model can
  take: `<airlock>__<tool>` offered, the controller's checks trusted through `borrowed.json` (Tasks 1, 5). §4.4: a
  built version lists what it was built from, read by `AirlockDefinition.borrowed()` as any version's; a draft's tester
  check before any borrowed call (`draft-anyone-else`). §5.4: Decision 2, Tasks 4 to 8. §5.5: Decision 4, the
  evidence and its lender (Tasks 2, 5, 8), the 100 rows the lending tools' own, a borrowed call among three
  (`three-calls-with-a-borrowed-one`). §6, the borrowing half: Tasks 3, 8, 9; the trace id joined (Task 8's pairing,
  Task 12 step 2). §8 in the borrowing airlock: every row of Decision 2 and 4 is a case. §10: Task 11. §11: equal
  rows hashes (Task 8 in process, Task 12 on the install), the door (Tasks 5, 6, 8, 12), neither team opens the
  other's text (Task 9), the conformance cases (Task 6), the four pairings (Decision 11). The rest of §11 is plans M,
  N and P's.
- **Types.** `Borrowed`, `Borrowed.Entry`, `Lenders`, `Lenders.Listing`, `Lender`, `Unavailable`,
  `BorrowedToolCallback`, `AirlockDefinition.borrowed`, `ToolCallFailedException.borrowed`, `Evidence.borrowed` and
  their Python twins are each produced once, by the task that names them, and named as written there.
- **Review Focus.** 1: Task 6. 2: Tasks 4, 6. 3: Tasks 5, 6. 4: Tasks 4, 5, 7. 5: Tasks 5, 6.
- **Open at approval:** Decisions 5, 6, 7 and 9, the execution method.

## What changed while it was executed

- **The conformance secrets** are the base64url of `borrowing conformance secret #01`, `#02` and `#03`. The sentence
  this plan gave, `… no. 1`, is 34 bytes, which encode to 46 characters, not a secret's 43.
- **Task 2** also pins `hr-contracts/read/headcount` in both SDKs: the list of refused names was a floor.
- **Task 3's schema** takes one slash in an `unavailable` name (`/[^/]+$`, as `BorrowedTool.parse`), not `/.+$`.
- **A `null` tool result** reads as Decision 4's unreadable result (`failed`), not as an exchange error.
- **One deadline check before `borrowed.json` is read**, beside the one at the lists: out of time there, the exchange
  ends `deadline` having read no file, told nothing and sent nothing. A borrowed call with no time left is not sent.
- **A list item without a string `name`** makes the lender's whole list `failed`; an answer cut off is
  `lender_unreachable`.
- **The backend's data error** is neither named nor cleared by an exchange that only borrowed.
- **Python reads a tool result to depth 500** at most, as Jackson does, and writes JSON without recursion.
- **Task 12** sharpened the run's projects' prompt and its questions for `granite4.1:8b`, and asks again when the
  answer did not cite the borrowed rows. `e2e-lending-entry.py` now waits for the lending version's MCP server's copy
  of `lent.json`, a latent race. On the install, a withdrawn lending reads `lender_unreachable` for up to about 90 s
  before `not_lent`, and a lending made anew offers nothing for up to about 90 s: the Secret mounts catch up in about
  the minute section 5.1 describes.
- **Escalations ran on Opus 5.5**, not Fable, as the handoff requires; none was needed.
