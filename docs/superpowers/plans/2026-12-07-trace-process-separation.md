# Lending Tools: The Trace Page Rests on Separate Processes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every pod that exports spans names a random instance of its own. The trace page's rule then counts a process
as one pod's only when that process names its instance, and fails closed for any other.

**Architecture:** The Java pods get one `SdkTracerProviderBuilderCustomizer` bean in the shared `TracingConfig`. The
Python pods set the id in `telemetry.setup`. The backend's `JaegerClient` reads each process's `service.instance.id`
into `TraceTree.Span`, and `SpanSpaces` reads a span's pod, its process only when that process names an instance, where
it reads the process today. The walk down, its stops and its fail-closed cases are unchanged. Fixtures of a joined Java
trace, as it is recorded with separate processes and as it was recorded before, pin the result end to end.

**Tech Stack:** Java 25, Spring Boot 4.2 with Micrometer Tracing and the OpenTelemetry SDK 1.68 (OTLP exporter,
`opentelemetry-sdk-testing`), JUnit 5 and AssertJ; Python 3.13 with the OpenTelemetry SDK 1.45.2, `uv` and pytest.

**Spec:** `docs/superpowers/specs/2026-12-07-trace-process-separation-design.md`. Its Decisions are this plan's.
Background: `docs/superpowers/specs/2026-12-05-lending-tools-design.md` (section 6), `docs/observability.md` (A
borrowing exchange), `docs/security.md` (The trace page of a joined trace; Residual risks).

## Global Constraints

- **No customer names** anywhere: code, comments, documents, test data, this plan, commit messages, the branch, the
  merge request. The progress hub's epic name is never copied into a file.
- **The repository's conventions** (`CONTRIBUTING.md`):
  - Conventional Commits, and every commit signed off (`git commit -s`).
  - Never "application", "app" or "turn" in prose.
  - A change to behaviour updates its page in `docs/` in the same merge request, and the merge request bumps
    `version=` in `gradle.properties`.
  - Java tests are named `given<State>_when<Action>_then<Outcome>`, with `// Arrange`, `// Act`, `// Assert`. Python
    tests are named `test_given_<state>_when_<action>_then_<outcome>`, with `# Arrange`, `# Act`, `# Assert`. The same
    logic over several inputs is one parameterized test.
  - Comments say why, not what.
- **The attribute** is `service.instance.id`, a UUID v4 made once per process: `UUID.randomUUID().toString()` in Java,
  `str(uuid.uuid4())` in Python. Never the pod's name.
- **No new dependency.** In Java the key is `AttributeKey.stringKey("service.instance.id")`, not the incubating
  semantic-conventions module. Versions stay pinned.
- **No span gains or loses an attribute.** Neither a process id nor an instance id reaches `TraceTree.Step` or any
  answer of the backend.
- **Working.** The branch `fix/trace-process-separation` in this checkout, never a git worktree. Tasks 1, 2 and 3 touch
  separate modules and may run side by side. Task 4 follows Task 3 in the backend. Side-by-side implementers commit with
  `git commit -s <paths…>` in one command, stage nothing ahead of it, and never edit the same file at once.
- **Merge requests merge one at a time,** with one live pipeline in the repository. Look at the open merge requests
  and the running pipelines before pushing. Merging follows the answer at approval (Questions at approval, 3).
- **Models.** Implementers run on Opus 5.5, or on Sonnet 5.5 for a task marked *mechanical*. Every reviewer runs on
  Opus 5.5. Nothing runs on Haiku or on Fable 5.2. A refused or rate-limited model is waited for and retried, never
  substituted. The whole-branch review is the planning session's own (Task 6).
- **Not in this plan:** m7 (the demo install shows lending), which has its own handoff; placing a lending pod's HTTP
  span of a refused request in the lending space (spec, section 5.2).

## Questions at approval

1. Decision 5 and 6 of the spec: the walk down with the instance gate (recommended), or the whole process.
2. A check on a real trace, on a kind cluster with Jaeger: none (recommended: real Jaeger answers already show its
   grouping, and the tests pin the rest), or one run, added as a task before Task 6.
3. Merging: merge the merge request once its pipeline is green and the whole-branch review is clean, or ask first.
4. The execution method: subagent-driven (recommended) or native.

**Answered on 2026-12-07 at approval, each as recommended:** the walk down with the instance gate; no cluster run;
merge on green once the whole-branch review is clean; subagent-driven execution.

## Review Focus

1. **Mid-upgrade: a Java tool server that names its instance, under a lending pod that names none.** Expected: the
   tool server's spans stay of the lending space, since its first span's parent is the lending pod's tagged `tool` span.
   Test: Task 3, `givenAToolServerThatNamesItsInstanceUnderAPodThatNamesNone_…`.
2. **An untagged span of a named process under an untagged span of a process that names none.** Expected: it fails
   closed too, as its parent does; it never takes a space from below that parent. Test: Task 3, the row `under-old` of
   the table of what nothing places.
3. **A forged process whose `service.instance.id` is a number, a boolean or blank.** Expected: it names nothing.
   Test: Task 3, `JaegerClientTest`.
4. **`service.instance.id` among a span's own tags, while its process names none.** Expected: the process still names
   nothing; only the process's tags count. Test: Task 3, `JaegerClientTest`, the same test.
5. **The admin reads a trace whose processes name nothing.** Expected: every span, as today, since the admin reads
   every space. Test: Task 3 and Task 4, the admin's row of each before-the-upgrade test.

## File structure

`B/` is `apps/backend/src/main/java/com/reportix/aisolate/backend/`. `BT/` is its tests'
`apps/backend/src/test/java/com/reportix/aisolate/backend/`. `BR/` is `apps/backend/src/test/resources/traces/`.
`AT/` is `apps/airlock/src/test/java/com/reportix/aisolate/airlock/`. `TT/` is
`apps/tool-server/src/test/java/com/reportix/aisolate/toolserver/`.

| Area | Files |
|---|---|
| The Java pods | `libs/identity/src/main/java/com/reportix/aisolate/identity/TracingConfig.java`, `AT/infrastructure/config/TracingConfigTest.java`, `AT/application/LendingEntryIntegrationTest.java`, `TT/application/GovernedToolsIntegrationTest.java` |
| The Python pods | `libs/runtime-python/src/aisolate_runtime/telemetry.py`, `libs/runtime-python/tests/test_runtime.py` |
| The rule | `B/domain/trace/{TraceTree,SpanSpaces}.java`, `B/infrastructure/tracing/JaegerClient.java`, `BT/domain/trace/{SpanSpacesTest,TraceServiceTest,TraceTreeTest}.java`, `BT/infrastructure/tracing/JaegerClientTest.java` |
| The joined Java trace | `BR/jaeger-trace-joined-java.json`, `BR/jaeger-trace-joined-java-before.json` (both new), `BT/application/TraceIntegrationTest.java` |
| Pages | `docs/{observability,security,api}.md`, `docs/releases/0.1.56.md` (new) |

## Before Task 1

- [ ] `cm progress show`; `cm progress task start <n>` before each task, `cm progress task done <n>` once it is
  reviewed and committed.
- [ ] Look at the open merge requests. A Renovate merge request that merges first and touches a lock file this branch
  touched is rebased over, keeping both.

---

### Task 1: Every Java pod names an instance of its own *(guarantee: authorization: each team sees the spans of its own spaces)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `libs/identity/src/main/java/com/reportix/aisolate/identity/TracingConfig.java`
- Test: `AT/infrastructure/config/TracingConfigTest.java`, `AT/application/LendingEntryIntegrationTest.java`,
  `TT/application/GovernedToolsIntegrationTest.java`

**Interfaces:**
- Produces: `public static final AttributeKey<String> INSTANCE` on `TracingConfig`, which the tests read; the bean
  `SdkTracerProviderBuilderCustomizer instanceOfThisProcess()`.

- [ ] **Step 1: Write the failing test** in `TracingConfigTest`. Use an `ApplicationContextRunner` with
  `AutoConfigurations.of(OpenTelemetrySdkAutoConfiguration.class, OpenTelemetryTracingAutoConfiguration.class)`,
  `TracingConfig` and a user configuration that defines an `InMemorySpanExporter` bean.

  ```java
  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "fixed")
  void givenTwoStarts_whenEachExportsASpan_thenEachNamesARandomInstanceOfItsOwn(String configured)
  ```

  - Arrange: with `configured` set, add the property
    `management.opentelemetry.resource-attributes.service.instance.id=<configured>`.
  - Act, in each of two runs: end one span from the `SdkTracerProvider` bean, `forceFlush().join(10, SECONDS)`, and read
    the exported span's `getResource().getAttribute(TracingConfig.INSTANCE)`.
  - Assert: each id parses as a `UUID` of `version() == 4`; neither equals `configured`; the two runs' ids differ.

  If Boot needs one more auto-configuration to build the tracer provider and its processor from the exporter bean,
  add exactly the one it needs. Check once, before the bean exists, that the property alone makes the span name
  `fixed` (bracket the key, `resource-attributes[service.instance.id]`, if Boot splits it at its dots): only then does
  the row prove that the bean wins.
- [ ] **Step 2: Run** `./gradlew :apps:airlock:test --tests '*TracingConfigTest'` → FAIL (no instance attribute).
- [ ] **Step 3: Implement** the bean in `TracingConfig`, as spec section 4.1 shows: one random UUID made in the bean
  method, a `Resource` of it, `builder -> builder.addResource(instance)`. Its javadoc says why:
  - the trace store merges pods whose resources are alike into one process;
  - the backend counts a process as one pod's only when it names an instance;
  - the id is random, not the pod's name, which other pods' code can learn;
  - it is added after Boot's resource, so no setting replaces it.
- [ ] **Step 4: Write the two tests on the real application contexts:**
  - In `LendingEntryIntegrationTest`: `givenALentCall_whenItsSpansAreExported_thenEachNamesThisPodsOneInstance`. Make a
    lent call with a `traceparent`, as `givenAProvenPodsTraceparent_…` does, then `tracerProvider.forceFlush()`. Every
    finished span names `service.instance.id`; the set of values is one; it parses as a UUID v4.
  - In `GovernedToolsIntegrationTest`: `givenAQuery_whenItsSpansAreExported_thenEachNamesThisPodsOneInstance`. Make the
    same call as `givenTraceparent_whenQuery_thenTheServerSpanIsItsChild`, with the same assertions.
- [ ] **Step 5: Run** `./gradlew :apps:airlock:test --tests '*TracingConfigTest' --tests '*LendingEntryIntegrationTest'`
  and `./gradlew :apps:tool-server:test --tests '*GovernedToolsIntegrationTest'` → PASS. Then
  `./gradlew :apps:airlock:test :apps:tool-server:test` → PASS. A failure of the known flake alone
  (`OpenAiChatIntegrationTest`'s mid-stream test) is checked against `origin/main` with `--rerun`.
- [ ] **Step 6: Commit**
  `fix(identity): every Java pod names a random instance of its own in its spans' resource`.

### Task 2: The Python pods name their instance themselves *(mechanical: Sonnet 5.5)*

**Files:**
- Modify: `libs/runtime-python/src/aisolate_runtime/telemetry.py`
- Test: `libs/runtime-python/tests/test_runtime.py`

**Interfaces:**
- Produces: `def resource(service_name: str) -> Resource` in `telemetry.py`. `setup` builds its provider with it.

- [ ] **Step 1: Write the failing test**
  `test_given_an_environment_when_the_resource_is_made_then_it_names_a_random_instance`, parameterized on
  `OTEL_RESOURCE_ATTRIBUTES` unset and set to `service.instance.id=fixed` (`monkeypatch`).
  - Assert: `resource("aisolate-airlock").attributes["service.instance.id"]` parses as `uuid.UUID` with `.version == 4`
    and is not `fixed`; `service.name` is `aisolate-airlock`.
- [ ] **Step 2: Run** `cd libs/runtime-python && uv run pytest tests/test_runtime.py -k random_instance` → FAIL (no
  `resource`; with `fixed`, the environment's value wins).
- [ ] **Step 3: Implement** `resource` as spec section 4.2:
  `Resource.create({"service.name": service_name, "service.instance.id": str(uuid.uuid4())})`. `setup` passes it to
  `TracerProvider`. Its docstring says why: the backend counts a process only when it names an instance; attributes
  given to `create()` are merged after the environment's.
- [ ] **Step 4: Run** `./gradlew pythonTest` → PASS.
- [ ] **Step 5: Commit**
  `fix(runtime-python): the pods name their instance themselves, whatever the environment says`.

### Task 3: The trace page counts a process only when it names its instance *(guarantee: authorization: each team sees the spans of its own spaces)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `B/domain/trace/TraceTree.java` (`Span` and its javadoc), `B/domain/trace/SpanSpaces.java`,
  `B/infrastructure/tracing/JaegerClient.java` (`span`)
- Test: `BT/domain/trace/SpanSpacesTest.java`, `BT/infrastructure/tracing/JaegerClientTest.java`; the helpers of
  `BT/domain/trace/TraceServiceTest.java` and `BT/domain/trace/TraceTreeTest.java`

**Interfaces:**
- Produces: `TraceTree.Span(String id, String parentId, String name, String service, String process, String instance,
  long startUs, long durationUs, Map<String, Object> tags)`. `instance` is the process's `service.instance.id` when that
  is a non-blank string, else null.

- [ ] **Step 1: Give `Span` its `instance`.** Every existing test helper that passes a non-null process passes
  `"instance-" + process` as its instance, so every existing test keeps its meaning. `SpanSpacesTest` gains a second
  helper, `unnamed(id, parent, process, space)`, whose instance is null. `JaegerClient` passes null for now. Run
  `./gradlew :apps:backend:test --tests '*Trace*' --tests '*SpanSpaces*' --tests '*JaegerClient*'` → PASS.
- [ ] **Step 2: Write the failing tests in `SpanSpacesTest`.** "The Java shape" below is the spans of the existing
  `givenJavaPodsThatShareOneProcess_…`: the list's `list-http` and `list-lending` under `borrowed`, and the call's
  `lending-http` and `lending` under `tool`.
  - Replace `givenJavaPodsThatShareOneProcess_…` with
    `givenJavaPodsInProcessesOfTheirOwn_whenShown_thenEachReaderItsOwnPodsSpans`. It is the Java shape with the
    borrowing pod p1, the lending pod p2 and the tool server p3, all named. The rows are that test's.
  - Add `givenJavaPodsThatNameNoInstance_whenShown_thenAReaderOfOneSpaceIsShownItsTaggedSpansAlone`. It is the same
    shape as pods record it before this release: both airlock pods `unnamed` in p1, the tool server `unnamed` in p3.
    Rows:
    - `planning | exchange;borrowed;tool`
    - `hr-acme | list-lending;lending`
    - `planning;hr-acme |` every span
    - the admin `|` every span (Review Focus 5)
  - The table of `givenASpanNothingPlacesInOneSpace_…` gains two shapes:
    - `no-instance`: `unnamed("old", "exchange", "p7", null)`.
    - `under-old`: that span, and `span("new", "old", "p8", null)` under it (Review Focus 2).

    Each shape has the table's four rows: planning reads `PLANNING`, hr-acme reads `HR_ACME`, both and the admin read
    `BOTH` with the shape's spans.
  - Add `givenAToolServerThatNamesItsInstanceUnderAPodThatNamesNone_whenShown_thenItsSpansAreOfTheLendingSpace`. It is
    `JOINED` with `lending-http` and `lending` `unnamed` in p2, and `mcp`, `query` and `sql` named in p3 (Review
    Focus 1). Rows:
    - `hr-acme | lending;mcp;query;sql`
    - `planning | ` + `PLANNING`
  - Make `givenATraceOfOneSpace_…` parameterized on the extra span: `span("nameless", "exchange", null, null)` and
    `unnamed("nameless", "exchange", "p7", null)`. Both are shown to the reader of `planning`.
- [ ] **Step 3: Run** `./gradlew :apps:backend:test --tests '*SpanSpacesTest'` → FAIL on the new rows (an unnamed
  process still walks and takes its parent's space).
- [ ] **Step 4: Implement in `SpanSpaces`.** Add `private static String pod(TraceTree.Span span)`: the span's process
  when its instance is set, else null. It replaces `span.process()` in three places:
  - `own`'s check;
  - `below`'s start;
  - the same-process test of each step down, where a null pod is never the same.

  Rewrite the class javadoc's second step and its paragraphs on "Below, never the process as a whole" and on what
  fails closed, to spec sections 5.1 and 5.2:
  - a process counts as one pod's only when it names an instance;
  - why the walk down stays, rather than the whole process;
  - a process that names none is as no process.

  Rewrite `Span`'s javadoc for `process` and `instance` in the same terms. The sentence "Java pods set no
  `service.instance.id` … never on processes being apart" goes.
- [ ] **Step 5: Write the failing test in `JaegerClientTest`.** Name it
  `givenAProcessTag_whenATraceIsRead_thenTheSpanNamesAnInstanceOnlyForANonBlankString`. Use a stand-in store as the
  existing test does: one span whose process `p1` carries the tag row's tags. Rows (type | value | instance read):
  - `string | 5e8f2c1a-9b47-4d3e-8a61-c2f04b7d9e13 | 5e8f2c1a-9b47-4d3e-8a61-c2f04b7d9e13`
  - `string | "  " | null`
  - `int64 | 42 | null`
  - `bool | true | null`
  - no tag `| null`
  - the tag on the span instead of its process `| null` (Review Focus 3 and 4)

  Factor the stand-in server out of the existing test into a helper both tests use.
- [ ] **Step 6: Run** `./gradlew :apps:backend:test --tests '*JaegerClientTest'` → FAIL.
- [ ] **Step 7: Implement in `JaegerClient.span`.** Read `processes.path(process).path("tags")` and take the value of
  the tag keyed `service.instance.id` when it is a textual, non-blank node; null otherwise. Neither it nor the process
  tags go into the span's `tags`.
- [ ] **Step 8: Run** `./gradlew :apps:backend:test --tests '*Trace*' --tests '*SpanSpaces*' --tests '*JaegerClient*'`
  → PASS. The recorded Python fixtures name their instances, so `TraceIntegrationTest`'s existing rows pass unchanged.
- [ ] **Step 9: Commit** `fix(backend): the trace page counts a process only when it names its instance`.

### Task 4: A joined trace of Java pods, as recorded apart and as recorded before *(guarantee: authorization: each team sees the spans of its own spaces)*

**After:** Task 3

**Implementer:** Opus 5.5.

**Files:**
- Create: `BR/jaeger-trace-joined-java.json`, `BR/jaeger-trace-joined-java-before.json`
- Modify: `BT/application/TraceIntegrationTest.java`

**Interfaces:**
- Consumes: Task 3's rule, through the backend's `GET /v1/traces/{trace_id}`.

- [ ] **Step 1: Write the two fixtures** in Jaeger's answer format, as `jaeger-trace-joined.json` is.
  - Resource tags: `telemetry.sdk.language` `java`, `telemetry.sdk.name` `opentelemetry`, `telemetry.sdk.version`
    `1.68.0`.
  - The spans, each with its parent, its process and its `aisolate.space` (`-` for none), in rising start time:

  | # | Operation | Parent | Process | Space |
  |---|---|---|---|---|
  | 1 | `http post /v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/chat` | none | borrowing | - |
  | 2 | `exchange planning/workforce-cost` | 1 | borrowing | planning |
  | 3 | `admission` | 2 | borrowing | planning |
  | 4 | `borrowed tools` | 2 | borrowing | planning |
  | 5 | `http post /lending/mcp` | 4 | lending | - |
  | 6 | `lending hr-acme/hr-contracts` | 5 | lending | hr-acme |
  | 7 | `execute_tool read_contract_terms` | 2 | borrowing | - |
  | 8 | `tool hr-contracts/read_contract_terms` (also `aisolate.lender` `hr-contracts`) | 7 | borrowing | planning |
  | 9 | `http post /lending/mcp` | 8 | lending | - |
  | 10 | `lending hr-acme/hr-contracts` | 9 | lending | hr-acme |
  | 11 | `admission` | 10 | lending | hr-acme |
  | 12 | `tool read_contract_terms` | 10 | lending | hr-acme |
  | 13 | `http post /mcp` | 12 | tool server | - |
  | 14 | `governed query read_contract_terms` | 13 | tool server | - |
  | 15 | `sql hr` | 14 | tool server | - |

  - Processes of `jaeger-trace-joined-java.json`:
    - p1: the borrowing pod, `aisolate-airlock`, instance `5e8f2c1a-9b47-4d3e-8a61-c2f04b7d9e13`;
    - p2: the lending pod, `aisolate-airlock`, instance `a3d71f6b-2e94-4c58-b07a-61e9c4f2d815`;
    - p3: the tool server, `tool-server`, instance `7c29e5b0-d1f3-4a86-9e42-0b5d8a3f6c71`.
  - Processes of `jaeger-trace-joined-java-before.json`, the same spans with no `service.instance.id`, as Jaeger merges
    them:
    - p1: both airlock pods, `aisolate-airlock`;
    - p2: the tool server, `tool-server`.
- [ ] **Step 2: Write the failing test** `givenAJoinedTraceOfJavaPods_whenReadByEachCaller_thenTheSpansOfTheSpacesItReadsAlone`.
  - Parameters: fixture, caller, the roots' names, and every step's name depth first. A step's children are ordered by
    start.
  - Arrange as the existing joined test does (`joinedSpaces()`, an ingest whose trace id the stand-in answers with the
    row's fixture).
  - Assert `spans_status` `held`, the roots and the names. For the admin's row, also assert that the body contains
    neither `service.instance.id` nor any of the three instance values.
  - Rows for `jaeger-trace-joined-java.json`:
    - `guest`: roots `#1`; names 1, 2, 3, 4, 7, 8.
    - `jasmine`: roots `#5;#9`; names 5, 6, 9, 10, 11, 12, 13, 14, 15.
    - `approver` and `andrew`: roots `#1`; every span.
  - Rows for `jaeger-trace-joined-java-before.json`:
    - `guest`: roots `#2;#8`; names 2, 3, 4, 8.
    - `jasmine`: roots `#6;#10`; names 6, 10, 11, 12.
    - `approver` and `andrew`: roots `#1`; every span (Review Focus 5).

  In the test, `#n` is the operation of span n in the table above, written out.
- [ ] **Step 3: Run** `./gradlew :apps:backend:test --tests '*TraceIntegrationTest'` → PASS, since Task 3's rule is in.
  Then check that the test bites: for one run, make `SpanSpaces.pod` return `span.process()`, and the `before` rows
  FAIL. Restore it.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `test(backend): a joined trace of Java pods, recorded apart and as before`.

### Task 5: The pages and the release notes *(mechanical: Sonnet 5.5)*

**After:** Task 1, Task 2, Task 3, Task 4

**Files:**
- Modify: `docs/observability.md`, `docs/security.md`, `docs/api.md`
- Create: `docs/releases/0.1.56.md`

- [ ] **Step 1: The pages,** each to the line, in the spec's terms (sections 5 and 6):
  - `observability.md`:
    - **Traces** (after the paragraph on `MANAGEMENT_OTLP_TRACING_ENDPOINT`): each pod names a random instance of its
      own (`service.instance.id`, made once per process), so the trace store keeps each pod's spans in a process of
      their own.
    - The trace page's **A span's space** (about :118-123): "within its own process" becomes "within its own process,
      when that process names its instance". A span of a process that names none fails closed, as one of no process.
    - Replace the paragraph "The rule rests on the pod: …" (about :132-134). The rule rests on separate processes: each
      pod's id is random and leaves the pod only for the collector and the trace store. It also rests on span ids, which
      are not known outside their pod. A joined trace recorded before 0.1.56 shows a reader of one space its tagged
      spans and what they place.
  - `security.md`:
    - **The trace page of a joined trace** (about :1158-1167): "within its own pod" stays; add that a process counts
      as a pod's only when it names its instance.
    - Replace the residual risk "The trace page's rule rests on a span's space being met below it" (about :1186-1189)
      with spec section 6's three points: what taking another pod's span needs, the trace store's own readers, and the
      trace id, which links to the lending secret's risk below.
  - `api.md` (about :1460-1464): the same rule as `observability.md`, in its sentence.
- [ ] **Step 2: The release notes** `docs/releases/0.1.56.md`, in `0.1.55.md`'s shape:
  - one paragraph;
  - Highlights: every pod names its instance; the trace page counts a process only when it names one;
  - Downloads and Images, as 0.1.55's, with the number changed;
  - Upgrading: the CRDs and the chart's values unchanged; every Java pod restarts once with the new images, as every
    release's pods do; joined traces recorded before the upgrade, and pods still on older images, fail closed (spec
    section 5.3);
  - Documentation, at this release's tag: observability, security, the API.
- [ ] **Step 3: Check** every link and anchor the pages name. No "application", "app" or "turn". The lines are wrapped
  at 120 columns.
- [ ] **Step 4: Commit** `docs: the trace page rests on separate processes, and the release notes of 0.1.56`.

### Task 6: The version, the suites, the review of the whole branch and the merge request

**After:** Task 1, Task 2, Task 3, Task 4, Task 5

**Implementer:** the planning session itself, on Opus 5.5.

**Files:**
- Modify: `gradle.properties` (`version=`), and the release notes' name if the number moved

- [ ] **Step 1: Version and checks.** Set `version=` to the number after `origin/main`'s (0.1.56 when nothing merged
  meanwhile). Then run `./gradlew spotlessCheck test pythonTest` → all PASS. A failure of the known airlock flake alone
  is checked against `origin/main` with `--rerun` before anything else.
- [ ] **Step 2: The review of the whole branch.**
  - Each of the spec's promises (section 7) against its test.
  - `SpanSpaces` against section 5.1: a null pod at every place a process was read, and nothing else changed.
  - The four places the handoff named (`TraceTree.Span`'s javadoc, `SpanSpacesTest`, `observability.md`, `security.md`)
    no longer say the Java pods share a process.
  - No process or instance id in any answer of the backend.
- [ ] **Step 3: The merge request,** after looking at the open merge requests and running pipelines.
  - Title: `fix: the trace page rests on separate processes`.
  - Body: the problem, the decisions (the walk down kept, the instance gate, Python set explicitly), the guarantee it
    touches, the tests, the upgrade's effect, and what is left out (Global Constraints).
  - Then `cm progress plan link --mr <url>`, and the merge as answered at approval.

## Self-review

- **Coverage of the spec.**

  | Spec section | Task |
  |---|---|
  | 4.1 Java, 4.3 its tests | 1 |
  | 4.2 Python, 4.3 its test | 2 |
  | 5.1 The rule, 5.2 the walk kept (javadoc) | 3 |
  | 5.3 Fail closed | 3 (rows), 4 (the `before` fixture), 5 (Upgrading) |
  | 6 The residual risk | 5 |
  | 7 Testing | 1, 2, 3, 4 |
  | 8 Documentation | 3 (javadoc), 5 (pages) |

- **Types.** `TracingConfig.INSTANCE`, `instanceOfThisProcess`, `telemetry.resource`, `TraceTree.Span.instance`,
  `SpanSpaces.pod`, `SpanSpacesTest.unnamed` and the two fixtures are each produced once, by the task that names them.
- **Review Focus.** Items 1, 2 and 3 to 4 are Task 3's tests; item 5 is a row in Task 3 and in Task 4.
- **After lines.** Task 4 reads the rule Task 3 makes. Task 5 describes what Tasks 1 to 4 build. Task 6 ships them.
  Tasks 1, 2 and 3 build on `main` alone.
