# The Airlock in OpenAI's Format Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A chat version also answers OpenAI's chat completion API, in the Java and the Python airlock, so any
framework that can use an OpenAI-compatible model gets an airlock's grounded answer; the exchange runs through every
gate as a question from the chat endpoint does, its audit line names the format, and nothing is stored in the
conversation store. The n8n node and the KNIME extension let their user choose a version, the newest by default.

**Architecture:** Plan I put a gateway's two OpenAI paths in `GatewayController`, which answers a chat version there
with 404 until this plan "adds its branch to the same controller" (plan I, decision 17). This plan adds that branch:
the body is read into a `CompletionRequest` (the question, the earlier user messages, whether system text came), the
airlock admits it as a question, and the exchange runs through `AgentLoopService` with a conversation the caller
carries and a `RequestFormat` the audit line records. What the exchange hands out is written in OpenAI's format: one
`chat.completion`, or a stream of one content chunk and one last chunk with `usage` and the chat endpoint's JSON
answer document under `aisolate`. The Python airlock gets the same two routes; it has no gateway. Shared cases under
`conformance/cases/openai/` pin the request's mapping and refusals and every body the airlocks write.

**Tech Stack:** Java 25, Spring Boot (MVC, Spring Security's resource server), Jackson 3, JUnit 5, AssertJ, ArchUnit,
OpenAI's Java client (`com.openai:openai-java-core`, on the airlock's classpath through Spring AI) in the tests;
Python 3.13 with Starlette, httpx2, pytest and uv; OpenAI's Python client in the end-to-end script through
`uv run --with`, as plan I's script runs it. The integrations: TypeScript with `node:test` (n8n), Python with pixi and
pytest (KNIME). No new dependency in any module.

**Spec:** `docs/superpowers/specs/2026-12-02-outside-agents-design.md`, sections 1, 2, 3 (decisions 1 to 3), 4, 6
("In OpenAI's format nothing changes"), 7 (the invented conversation, the ignored system text), 8 (OpenAI's format,
the integrations), 10 and 12 (plan J). For the shared paths, `docs/superpowers/specs/2026-12-02-model-gateway-design.md`,
section 6, and plan I (`docs/superpowers/plans/2026-12-04-model-gateway.md` on `feat/model-gateway`), whose controller,
error object, event channel and 401 body this plan builds on. For the conversation types,
`docs/superpowers/specs/2026-12-02-conversations-design.md`, section 9, built by plan D (merged, !51).

## Global Constraints

- **Paths**, beside the chat endpoint, under the version's path, which the release's Ingress already routes to the
  version's pod (prefix `…/versions/<label>/`, `Renderer`): `POST /v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/chat/completions`
  and `GET …/versions/{version}/openai/v1/models`. A caller's base URL is `…/versions/{version}/openai/v1`.
- **The model list holds one entry, the airlock's id, and `model` in a request must be that id** (404
  `model_not_found` otherwise).
- **The request (spec §4.2):** the last message must be a user message with text content: the question, at most
  4,000 characters. Earlier user messages are the conversation's earlier questions: the last 20, oldest first,
  without times. Earlier assistant and tool messages are not used. `system` and `developer` messages are ignored.
  `tools` and `tool_choice` are 400. `response_format` other than text is 400. Sampling settings are ignored. `n`
  above 1, content that is not text, and any other field are 400.
- **Nothing is stored** for such a request, even when the airlock keeps conversations: the pod opens no conversation
  at the backend and appends nothing. The exchange otherwise runs as a question from the chat endpoint does, through
  every gate: admission, the audit buffer and the person's key (fail closed), the tools' rules, grounding, verifiers.
- **The answer (spec §4.3):** `content` is the answer text; `aisolate` is the chat endpoint's JSON answer document,
  whole, in the bytes that endpoint writes; `usage` is what the airlock's model used over the whole exchange. A
  stream opens at once, then one content chunk, then a last chunk with `usage` and `aisolate`, then `[DONE]`. Errors
  in OpenAI's error format: 401, 403, 400, 404, 503 `audit unavailable`, 502 with the airlock's own error sentence.
- **The audit (spec §4.4):** the exchange's usual line or its usual refusal, sealed as usual, with two new readable
  fields: `format: openai`, and `caller_system_text: ignored` when the caller sent any system or developer message.
- **Two runtimes:** the Java and the Python airlock behave identically. The mapping, the refusals and every body the
  airlocks write are cases under `conformance/cases/openai/`; the audit fields are in the schema and an example under
  `conformance/cases/audit/`; both runners pass. Java is the reference (`conformance/README.md`).
- **No text in a message.** No log line, span, metric label or exception message carries a question, an answer, an
  earlier question, a system message, a JSON key the caller chose, or a token.
- **Repository conventions** (`CONTRIBUTING.md`): tests named `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert` (Python: `test_given_…_when_…_then_…`); one parameterized test for the same
  logic over several inputs; comments say why; Conventional Commits, each signed off (`git commit -s`); a security
  property gets a test that fails when it breaks; a change to behaviour updates its page in `docs/` in this merge
  request; the merge request bumps `version=` in `gradle.properties`.
- **Vocabulary:** airlock, version, space, exchange, conversation, gateway, AIsolate UI. Never "application", "app"
  or "turn". OpenAI's own words (`assistant`, `chat completion`) appear only where they name OpenAI's format.
- **No names.** Nothing written here, in either repository, in code, tests, test data, commits, branch names or
  merge requests, names a customer, its people, a product AIsolate was compared with, or a cloud Region of theirs.
- **Working:** this checkout, branch `feat/openai-format`, never a worktree; the integrations in their own clone,
  `/home/federico/reportix/aisolate/integrations`. Suites pass locally before a push. Merge requests merge one at a
  time in ascending order with one live pipeline per repository: look at the open merge requests and pipelines before
  pushing. Nothing merges until Federico Cavalieri asks.
- **Other lines change the same files** (`AuditEvent`, `ExchangeAudit`, `AgentLoopService`, the Python `audit.py` and
  `app.py`, the documentation): plans G, I and K are open beside this one. Merge `origin/main` into the branch each
  time one of them merges, and take the next free version at the end.

## Review Focus

What the spec implies and a person will meet, most likely first. Each has its test in the task named.

1. **A gateway in discovery, offered by an integration.** Plan I lists a gateway as a version of its airlock with
   `kind: gateway` and its OpenAI base as `endpoint`. An integration that offers it, or takes it as the newest, posts
   a chat request to an OpenAI base and fails. Expected: gateways are left out of the chooser, and the newest is the
   last chat version; a version without `kind` (an AIsolate older than plan I) is a chat version. Tests in Task 9.
2. **An SDK's defaults.** OpenAI's Node client, LangChain and others send `stream_options`, `n: 1`, or fields set to
   `null` (`tools: null`, `tool_choice: null`, `temperature: null`). Expected: accepted, since null is absent and
   those values ask nothing the airlock refuses. Cases `nulls-absent`, `stream`, `n-one` in Task 3.
3. **A question at the 4,000 boundary with characters outside the Basic Multilingual Plane.** Java counts UTF-16
   units; a naive Python count of code points would admit what Java refuses. Expected: both refuse and admit alike,
   as the chat endpoint does today. Cases `question-4000-emoji` and `question-4001-emoji` in Task 3.
4. **The caller leaves mid-stream.** Expected: the exchange runs to its audit line, with `format: openai`; nothing
   is written after the first failed write and nothing is thrown. Tests in Tasks 6 and 7.
5. **The exchange fails after the stream opened** (the model is unavailable). Expected: the stream's last event is
   OpenAI's error object with the airlock's sentence and no `[DONE]` follows, so OpenAI's client raises an error
   instead of returning an empty answer. Tests in Tasks 6 (OpenAI's Java client) and 7.

## Decisions this plan takes

The design calls its names, limits and parameters open to review. Kept, since the code gives no reason to change any:
the two paths, the model list with the airlock's id alone, 4,000 characters, the last 20 earlier questions, the
`aisolate` member, `format: openai` and `caller_system_text: ignored`, the statuses of spec §4.3. Where the design is
silent, or the code decides, this plan decides:

1. **The Java side builds on plan I.** A chat version's branch goes into plan I's `GatewayController`, before its
   gateway tracing; plan I's `CallerChannel`, `ServletCallerChannel`, `AnswerRelay.error` and the OpenAI 401 body of
   `SecurityConfig` are used as they are. Plan I's 404 for a path no version of the pod serves changes its message
   from "no gateway answers at this path" to "no airlock version answers at this path", since chat versions now
   answer there too. **Tasks 5 and on need plan I merged on `main`** (below, "The gate").
2. **The two audit fields are absent unless set.** `format` is `"openai"` on every line of a request in OpenAI's
   format, its exchange line and its refusal line; `caller_system_text` is `"ignored"` on those lines when the body
   held a `system` or `developer` message. Neither key is written otherwise: lines of the chat endpoint, and every
   existing vector, keep their bytes. Both sit after `client`, before `conversation`, so a sealed line's `text` still
   follows `conversation` in both runtimes' sealing code. The schema lists both, outside `required`.
3. **What a request may hold** is plan I's admitted set less what an airlock refuses:
   - Admitted: `model`, `messages`, `stream`, `stream_options` (an object whose only key is `include_usage`, a
     boolean; not read: the last chunk always carries `usage`, as spec §4.3 says), `n` (1 only), `response_format`
     (`{"type": "text"}` only), and plan I's eight sampling settings, ignored and not read whatever their value:
     `temperature`, `top_p`, `max_tokens`, `max_completion_tokens`, `stop`, `seed`, `frequency_penalty`,
     `presence_penalty`.
   - Refused as `unsupported`: `tools`, `tool_choice`, `response_format` of another type, `n` above 1, a content part
     that is not `text`.
   - Refused as `field`: any other key, `user` among them, as plan I refuses it (the person comes from the token).
   - A key whose value is `null` counts as absent, everywhere, as in plan I.
   - Messages: the roles `system`, `developer`, `user`, `assistant`, `tool`, each with plan I's keys (`role`,
     `content`, `name`; an assistant's also `tool_calls`, `refusal`, `audio`, `function_call`; a tool's `role`,
     `content`, `tool_call_id`). Content is a string, or an array of parts `{"type": "text", "text": …}` with no
     other key; an assistant's or a tool's may also be absent. Only user messages are read, and only the presence
     of system and developer messages. The text parts of one message are joined with `\n`.
   - Every user message, the question and each earlier one, is held to the chat endpoint's rule: not blank (as its
     `@NotBlank` judges, and Python's `java_strip`), at most 4,000 UTF-16 units. A stored question could never be
     otherwise, and a handler reads carried questions as it reads stored ones.
   - The body is UTF-8, one JSON object, each key once at every depth, and no string holds a lone surrogate.
4. **The order of the checks**, the same in both runtimes: the token (401); a path no version of the pod serves
   (404 `not_found`); the body, top-level keys in the body's order first, then values (400); `model` (404
   `model_not_found`); then admission as for a question: the audit buffer (503), the person's key (503), roles,
   callers, clients and a draft's testers (403, its refusal line written with `format`). A 400 or a 404 writes no
   line, as the chat endpoint's 400 writes none.
5. **The error object.** `{"error": {"message", "type", "param", "code"}}`, as plan I writes it. 400
   `invalid_request_error` with plan I's codes: `invalid` (the body, a value's shape, the question's rule), `field` (a
   key the airlock does not take) and `unsupported` (a key it knows and refuses); `param` the path, for example
   `messages[2].content[0].type`. 404 `invalid_request_error`: `model_not_found`, or `not_found` for the path. 403
   `permission_error` `forbidden`, message `forbidden`. 503 `server_error` `audit_unavailable`, message
   `audit unavailable`. 502 `server_error` `exchange_failed`, message the airlock's sentence (`ChatEvent.Error`). 401
   is plan I's body (`invalid_api_key`), with the challenge.
6. **The completion's identity.** `id` is `chatcmpl-` and the exchange's trace id, or 32 random hex digits when
   nothing traces it. `created` is the second the request arrived. `model` is the airlock's id. OpenAI's object has
   `created`; the design's example is shortened.
7. **`usage`.** `prompt_tokens` the input tokens summed over the exchange's model calls, `completion_tokens` the
   output tokens, `total_tokens` their sum; a count the provider did not report is 0; `usage` is `null` when it
   reported neither.
8. **The stream.** It opens, status 200 and its headers flushed, once admission has passed and before the exchange
   runs, as the chat endpoint's stream does; every refusal of decision 4 is therefore a real status. Events are
   `data: <payload>\n\n`, as plan I's channel writes them. The content chunk's delta is
   `{"role": "assistant", "content": <answer>}`, finish reason `stop`; the last chunk has no choice (`choices: []`),
   with `usage` and `aisolate`, the shape of OpenAI's own usage chunk: OpenAI's Java client's stream accumulator takes
   a chunk carrying `usage` for that chunk and throws when it also holds a choice; then `data: [DONE]`. An exchange
   that fails ends the stream with OpenAI's error object as its last event and no `[DONE]`, as plan I's gateway ends
   one.
9. **The model list** is admitted as a history request is (`admitToHistory`): no line, no key, no buffer; it answers
   plan I's list format with the airlock's id alone, owned by `aisolate`, created 0.
10. **A carried conversation.** Its id reads `default`, as a request that names none; each earlier question has
    `at` null. `PastQuestion` documents it, in both SDKs.
11. **Discovery does not change.** A chat version's OpenAI base is its `endpoint` with `/chat` replaced by
    `/openai/v1`; `docs/integrate.md` says so. Spec §4.1's "every version then has an OpenAI base path" holds by the
    paths themselves; plan I's `kind` says what is behind it.
12. **No bound on the body beyond the chat endpoint's.** The chat endpoint reads its body unbounded in the pod and
    the release's Ingress limits it; this path does the same. A gateway's `maxRequestBytes` is a gateway's setting.
13. **No `openai` package in a Python project.** OpenAI's Java client drives the Java pod in its tests; OpenAI's
    Python client drives both runtimes in the end-to-end script, run with `uv run --no-project --with`, as plan I's.
14. **No chart change.** No new setting, no resource field, no network path: the Ingress already routes the
    version's prefix to its pod. The outcome says so.
15. **The integrations.** n8n gets two parameters: the airlock (`<space>/<airlock>`) and, depending on it, the
    version, whose default `newest` is resolved each time the node runs. KNIME's dialog cannot make one list depend
    on another, so its one chooser lists, per airlock, an entry for its newest version first and then one per
    version; an empty choice is the first airlock's newest. Gateways are left out of both. Both bump to 0.2.0, and a
    new `CHANGELOG.md` names the AIsolate release each goes with: 0.1.21 and later, the first whose chat endpoints
    name the version (`docs/releases/0.1.21.md` promises it).

**Agreed at approval (2026-12-04):** subagent-driven execution, implementers on Opus 5.5 (Sonnet 5.5 for Task 8),
every reviewer on Opus 5.5; the end-to-end install of Task 11 (below).

## The gate

Plan I's merge request is not open yet: its last task is running on `feat/model-gateway` in another checkout. Tasks
1 to 4 and Task 9 touch nothing of plan I's and start from `origin/main` now. **Before Task 5**, `origin/main` must
hold plan I: merge it into this branch (`git fetch && git merge origin/main`), resolve the conflicts in
`AuditEvent`, `AirlockAdmissionService` and the Python audit, and run `./gradlew :apps:airlock:test` and the Python
suite before going on. If plan I has not merged when Task 4 is done, run Task 9, then stop and ask Federico Cavalieri.

## File Structure

| File | Responsibility |
|---|---|
| `apps/airlock/.../domain/chat/audit/RequestFormat.java` (new) | How a request reached the airlock, as its audit line names it |
| `apps/airlock/.../domain/openai/CompletionRequest.java` (new) | An OpenAI body read into the question, the earlier questions, whether system text came, and the stream flag |
| `apps/airlock/.../domain/openai/CompletionRefusal.java` (new) | A refusal in OpenAI's terms: status, type, code, param, message |
| `apps/airlock/.../domain/openai/Completions.java` (new) | The bodies: completion, the two chunks, the error object, the model list |
| `apps/airlock/.../domain/openai/AirlockCompletions.java` (new) | Runs the exchange for a parsed request and answers the caller in OpenAI's format |
| `apps/airlock/.../application/AirlockOpenAi.java` (new) | A chat version's two paths: tracing, the body, admission, the refusals |
| `apps/airlock/.../application/GatewayController.java` | Hands a chat version's paths to `AirlockOpenAi` |
| `apps/airlock-python/src/aisolate_airlock/completions.py` (new) | The Python request reader and bodies |
| `apps/airlock-python/src/aisolate_airlock/app.py` | The two routes, their 401, the stream |
| `conformance/cases/openai/request.json`, `answer.json`, `conformance/cases/audit/openai.json` (new) | The shared cases |
| `scripts/e2e-openai.py` (new) | OpenAI's Python client against an install, either runtime |

---

### Task 1: The audit line's two fields, in the schema and the Java airlock *(guarantee: what is stored and what leaves in clear)*

**Implementer:** Opus 5.5.

**Files:**
- Create: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/audit/RequestFormat.java`,
  `conformance/cases/audit/openai.json`
- Modify: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/audit/AuditEvent.java`,
  `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/ExchangeAudit.java`,
  `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/AgentLoopService.java`,
  `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/airlock/AirlockAdmissionService.java`,
  `conformance/cases/audit/audit-event.schema.json`, `conformance/README.md` (the Layout row and a section for
  `audit/openai.json`; the schema section says the two keys are optional)
- Test: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/AuditConformanceTest.java`,
  `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/audit/AuditLogTest.java`,
  `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/chat/AgentLoopServiceTest.java`,
  `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/airlock/AirlockAdmissionServiceTest.java`,
  `apps/backend/src/test/java/com/reportix/aisolate/backend/application/AuditIntegrationTest.java`

**Interfaces:**
- Produces: `public record RequestFormat(String format, String callerSystemText)` with
  `public static final RequestFormat CHAT` (both null) and `public static RequestFormat openAi(boolean sentSystemText)`
  (`"openai"`, and `"ignored"` or null).
- Produces: `AuditEvent` gains `@JsonInclude(NON_NULL) String format, @JsonInclude(NON_NULL) String callerSystemText`
  right after `client`; `AuditEvent.refusal(…, String conversation, RequestFormat format, String question, String reason, long durationMs)`
  beside the existing overload, which passes `CHAT`.
- Produces: `AuditEvent.Model AgentLoopService.answerUserMessage(AirlockDefinition airlock, String userMessage,
  AIsolateManager manager, String client, SealingKey sealingKey, OpenConversation conversation, RequestFormat format,
  Consumer<ChatEvent> eventSink)`, returning the line's `model`; the existing seven-argument method delegates with
  `CHAT` and keeps its `void` callers compiling.
- Produces: `Admitted AirlockAdmissionService.admit(String spaceId, String airlockId, String version, Jwt userToken,
  String question, String conversation, RequestFormat format)`; the existing overload passes `CHAT`.

- [ ] **Step 1: The schema and the example.** In `audit-event.schema.json`, add after `client`:
  `"format": {"enum": ["openai"], "description": …}` and `"caller_system_text": {"enum": ["ignored"], "description": …}`,
  neither in `required`. Create `conformance/cases/audit/openai.json`: a clear exchange line as `exchange.json` is,
  with `"format": "openai"` and `"caller_system_text": "ignored"` after `client` and `"conversation": null`.
- [ ] **Step 2: Write the failing tests.**
  - `AuditConformanceTest`: the example lines' keys are the schema's properties in order, restricted to the keys
    present, and every `required` key is present (replacing the equality with the whole list); `openai.json` is
    built from `AuditEvent` byte for byte as the other examples are.
  - `AuditLogTest.givenAChatEndpointLine_whenWritten_thenItHoldsNeitherFormatNorCallerSystemText`: the clear line of
    `exchange.json`'s event is unchanged byte for byte.
  - `AuditLogTest.givenAnOpenAiLine_whenSealed_thenFormatAndCallerSystemTextAreReadableAfterClient`: the sealed
    line's keys run `…, "user", "client", "format", "caller_system_text", "conversation", "text", …`; both values
    readable; neither part of the additional authenticated data (the sealed parts open with the line's AAD as today).
  - `AgentLoopServiceTest.givenTheOpenAiFormat_whenAnswered_thenTheLineNamesItAndTheModelIsReturned`: with
    `RequestFormat.openAi(true)`, the captured line holds both fields, and the returned `Model` equals the line's.
  - `AirlockAdmissionServiceTest.givenAnOpenAiRequestTheAirlockRefuses_whenAdmitted_thenItsRefusalLineNamesTheFormat`:
    a token without the role, `RequestFormat.openAi(false)`: 403, and the refusal line holds `format: openai` and no
    `caller_system_text`.
  - `AuditIntegrationTest.givenASealedLineWithFormatAndCallerSystemText_whenIngested_thenTheBackendKeepsBoth`: the
    stored line, as `GET /v1/audit/events/{id}` returns it, holds both.
- [ ] **Step 3: Run them to see them fail.** `./gradlew :apps:airlock:test --tests '*AuditConformanceTest' --tests '*AuditLogTest' --tests '*AgentLoopServiceTest' --tests '*AirlockAdmissionServiceTest'`
  and `./gradlew :apps:backend:test --tests '*AuditIntegrationTest'` → FAIL (compilation, then assertions). The
  backend test may pass at once, since the backend keeps a line's readable keys as written: then it stays as the
  guard.
- [ ] **Step 4: Implement** `RequestFormat`, the two components, `ExchangeAudit`'s `RequestFormat` (constructor
  argument, written into `toEvent`), the overloads of `answerUserMessage` and `admit`, and the refusal's overload.
  `SealingConformanceTest` and every existing example pass untouched.
- [ ] **Step 5: Run the module's suites.** `./gradlew :apps:airlock:test :apps:backend:test` → PASS.
- [ ] **Step 6: Commit.** `git commit -s -m "feat: an audit line names a request in OpenAI's format and the system text it ignored"`

---

### Task 2: The same fields in the Python airlock *(guarantee: what is stored and what leaves in clear)*

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Modify: `apps/airlock-python/src/aisolate_airlock/audit.py`, `apps/airlock-python/src/aisolate_airlock/exchange.py`,
  `apps/airlock-python/src/aisolate_airlock/app.py`, `conformance/README.md` (the Python runner's column)
- Test: `apps/airlock-python/tests/conformance/test_audit.py`, `apps/airlock-python/tests/test_audit.py` (or the
  module's existing audit tests), `apps/airlock-python/tests/test_chat.py`

**Interfaces:**
- Consumes: the schema and `audit/openai.json` (Task 1).
- Produces: `audit.RequestFormat` (a frozen dataclass `format: str | None`, `caller_system_text: str | None`) with
  `audit.CHAT` and `audit.RequestFormat.openai(sent_system_text: bool)`; `audit._line(…, duration_ms, *,
  format=None, caller_system_text=None)`, which writes each key after `client` only when it is not None;
  `audit.refusal(…, request_format=CHAT)`; `ExchangeAudit(…, request_format=CHAT)`.
- Produces: `AgentLoop.answer_user_message(…, *, conversation, request_format=CHAT) -> dict`, the line's `model`
  (`{"provider", "name", "calls", "input_tokens", "output_tokens"}`).
- Produces: `admit(space_id, airlock_id, version, user, question, conversation, path, exchange_span, *,
  route=CHAT_ROUTE, request_format=CHAT)` in `app.py`; the 403 log line names `route`, not the chat route alone.

- [ ] **Step 1: Write the failing tests.** `test_audit.py` (conformance): the key-order check of Task 1 (schema order
  restricted to the keys present, `required` all present), and `openai.json` rebuilt by `_line(…, format="openai",
  caller_system_text="ignored")` byte for byte. Unit tests mirroring Task 1's:
  `test_given_a_chat_endpoint_line_when_written_then_it_holds_neither_key`,
  `test_given_an_openai_line_when_sealed_then_both_keys_are_readable_after_client`,
  `test_given_the_openai_format_when_answered_then_the_line_names_it_and_the_model_is_returned`,
  `test_given_an_openai_request_the_airlock_refuses_when_admitted_then_its_refusal_line_names_the_format`.
- [ ] **Step 2: Run them to see them fail.** `cd apps/airlock-python && uv run --frozen pytest tests/conformance/test_audit.py tests/test_chat.py` → FAIL.
- [ ] **Step 3: Implement** the dataclass, the keyword arguments, the return value and `admit`'s two keywords.
  `test_sealing.py` passes untouched.
- [ ] **Step 4: Run the suite.** `cd apps/airlock-python && uv run --frozen pytest` → PASS.
- [ ] **Step 5: Commit.** `git commit -s -m "feat(airlock-python): an audit line names a request in OpenAI's format"`

---

### Task 3: OpenAI's request, read in Java, and its conformance cases *(guarantee: admission: what an exchange takes from the caller)*

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Create: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/openai/CompletionRequest.java`,
  `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/openai/CompletionRefusal.java`,
  `conformance/cases/openai/request.json`
- Modify: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/OpenConversation.java`,
  `libs/sdk/src/main/java/com/reportix/aisolate/sdk/PastQuestion.java` (its documentation: `at` is null for a
  conversation the caller carries), `conformance/README.md` (row and section for `openai/request.json`)
- Test: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/openai/CompletionRequestConformanceTest.java`,
  `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/openai/CompletionRequestTest.java`

**Interfaces:**
- Consumes: `RequestFormat` (Task 1).
- Produces: `public record CompletionRequest(String question, List<String> earlierQuestions, boolean callerSystemText, boolean stream)`
  with `public static CompletionRequest parse(byte[] body, String airlockId)` (throws `CompletionRefusal`),
  `public OpenConversation conversation()` and `public RequestFormat format()`.
- Produces: `public final class CompletionRefusal extends RuntimeException` with `int status()`, `String type()`,
  `String code()`, `String param()` (null when none) and `String callerMessage()`, the caller's sentence; factories
  `invalid(String param, String message)`, `field(String path)`, `unsupported(String path, String why)`,
  `modelNotFound()`, `notFound()`, `forbidden()`, `auditUnavailable()`, `exchangeFailed(String sentence)`. The
  exception's own message is `<code> (<status>)` and nothing else, so a log line that prints it carries no key the
  caller chose; `callerMessage()` and `param()` reach the answer's body alone. No cause is chained.
- Produces: `static OpenConversation OpenConversation.carried(List<String> earlierQuestions)`: `requested()` null,
  `view()` `Conversation.of(null, …)` with each question's `at` null (the last 20 kept by `Conversation.of`),
  `record(…)` does nothing; its `toString` prints no question.

- [ ] **Step 1: Write `conformance/cases/openai/request.json`.** Shared input `"airlock": "hr-contracts"`. Each case
  has `id`, `body` (the raw text; `body_base64` for the one that is not UTF-8) and `expect`: either
  `{"question", "earlier", "caller_system_text", "stream"}` or `{"status", "type", "code", "param", "message"}`.
  Messages follow the templates of decision 5: `<path> is not a field this airlock takes`; `<path> must be <shape>`;
  `messages[<i>].role must be user: the last message is the question`;
  `messages[<i>].content is blank or longer than 4000 characters`; `tools: an airlock runs its own tools` (and
  `tool_choice: …`); `response_format: an airlock answers in text`; `n: an airlock gives one answer`;
  `<path>: an airlock reads text only`; `model: not this airlock's id`; plan I's four sentences for a body that is
  not UTF-8, not one JSON value with each key once, not a JSON object, or holds a string that is not Unicode. The
  cases, each pinned from the Java run:
  - Taken: `plain`; `parts` (two text parts → joined with `\n`); `earlier-questions` (user, assistant, user,
    assistant, user → two earlier, oldest first); `twenty-six-users` (26 user messages → the 20 before the last);
    `system-ignored`; `developer-ignored`; `assistant-tool-calls-unused` (an assistant message with `tool_calls` and
    `content` null, a tool message, then the question); `sampling-ignored` (the eight settings, `temperature: "hot"`
    among them); `nulls-absent` (`tools`, `tool_choice`, `response_format`, `n`, `stream`, `user` all null);
    `stream` (`stream: true`, `stream_options: {"include_usage": true}`); `n-one`; `response-format-text`;
    `name-on-user`; `question-4000-emoji` (3,998 letters and one character outside the Basic Multilingual Plane).
  - 400: `not-utf8`, `not-json`, `duplicate-key` (inside a message), `array-body`, `lone-surrogate`,
    `model-missing`, `model-number`, `messages-missing`, `messages-empty`, `message-not-object`, `role-unknown`,
    `last-not-user`, `question-blank`, `question-em-space` (whatever `@NotBlank` says, pinned), `question-4001`,
    `question-4001-emoji`, `earlier-blank`, `earlier-4001`, `user-content-null`, `image-part`, `part-extra-key`,
    `user-audio-key`, `tools`, `tools-empty`, `tool-choice`, `response-format-json`, `n-two`, `n-zero`,
    `stream-string`, `stream-options-unknown`, `user-field`, `logprobs` (an unknown key), `first-bad-key-wins`
    (`logprobs` then `tools`: `field`, `logprobs`).
  - 404: `other-model`; `bad-field-and-other-model` (400 first).
- [ ] **Step 2: Write the failing tests.** `CompletionRequestConformanceTest`, one `@ParameterizedTest` over the
  cases (`given<Case>_whenParsed_thenAsTheCaseSays`), comparing every field of `expect`.
  `CompletionRequestTest.givenEarlierQuestions_whenTheConversationIsTaken_thenDefaultWithoutTimesAndNothingRecorded`:
  id `default`, the questions in order with `at` null, `record` changes nothing, `toString` holds no question.
- [ ] **Step 3: Run them to see them fail.** `./gradlew :apps:airlock:test --tests '*CompletionRequest*'` → FAIL.
- [ ] **Step 4: Implement** `parse` over a `JsonMapper` with `STRICT_DUPLICATE_DETECTION`, the order of decision 4
  (top-level keys in the body's order, then values), and the length counted as `String.length()`; blank judged as
  the chat endpoint's `@NotBlank` judges it (one shared check, not a copy).
- [ ] **Step 5: Run them.** `./gradlew :apps:airlock:test --tests '*CompletionRequest*'` and `:libs:sdk:test` → PASS.
- [ ] **Step 6: Commit.** `git commit -s -m "feat: an airlock reads OpenAI's chat completion request"`

---

### Task 4: The same request read in Python *(guarantee: admission: what an exchange takes from the caller)*

**After:** Task 2, Task 3

**Implementer:** Opus 5.5.

**Files:**
- Create: `apps/airlock-python/src/aisolate_airlock/completions.py`
- Modify: `apps/airlock-python/src/aisolate_airlock/conversations.py`, `libs/sdk-python/src/aisolate/exchange.py`
  (`PastQuestion.at: datetime | None`, and its docstring), `conformance/README.md` (the Python runner's column)
- Test: `apps/airlock-python/tests/conformance/test_openai.py`, `apps/airlock-python/tests/test_completions.py`

**Interfaces:**
- Consumes: `request.json` (Task 3); `audit.RequestFormat` (Task 2).
- Produces: `completions.CompletionRequest` (frozen dataclass `question: str`, `earlier_questions: tuple[str, ...]`,
  `caller_system_text: bool`, `stream: bool`; methods `conversation() -> OpenConversation`,
  `request_format() -> audit.RequestFormat`); `completions.parse_request(body: bytes, airlock_id: str) -> CompletionRequest`;
  `completions.CompletionRefused(Exception)` with `status`, `type`, `code`, `param` and `caller_message` (the
  caller's sentence; `str(refused)` is `<code> (<status>)` alone), and the same factories as Task 3 (`invalid`, `field`, `unsupported`, `model_not_found`, `not_found`, `forbidden`,
  `audit_unavailable`, `exchange_failed`).
- Produces: `conversations.carried(earlier: Sequence[str]) -> OpenConversation`: `requested` None, `view`
  `Conversation(DEFAULT_ID, …)` with `at` None, `record` a no-op; its `repr` holds no question.

- [ ] **Step 1: Write the failing tests.** `test_openai.py`:
  `test_given_a_request_case_when_parsed_then_as_the_case_says`, parametrized over `request.json` with `ids=`; and
  in `test_completions.py`,
  `test_given_earlier_questions_when_the_conversation_is_taken_then_default_without_times_and_nothing_recorded`.
- [ ] **Step 2: Run them to see them fail.** `cd apps/airlock-python && uv run --frozen pytest tests/conformance/test_openai.py tests/test_completions.py` → FAIL.
- [ ] **Step 3: Implement** with `json.loads` over the strictly decoded text, an `object_pairs_hook` that refuses a
  key twice, a walk that refuses a lone surrogate, `java_strip` for blank and the UTF-16 count `_chat_request` uses.
- [ ] **Step 4: Run the suites.** `cd apps/airlock-python && uv run --frozen pytest` and
  `cd libs/sdk-python && uv run --frozen pytest` → PASS.
- [ ] **Step 5: Commit.** `git commit -s -m "feat(airlock-python): an airlock reads OpenAI's chat completion request"`

---

### Task 5: The answer in OpenAI's format, in Java, and its conformance cases

**Before it starts:** plan I is on `origin/main` and merged into this branch (The gate).

**After:** Task 3

**Implementer:** Opus 5.5.

**Files:**
- Create: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/openai/Completions.java`,
  `conformance/cases/openai/answer.json`
- Modify: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/application/GatewayController.java` (its
  private `modelList` moves to `Completions.modelList`; `notFound()` says "no airlock version answers at this path"),
  the plan I tests that pin the old sentence, `conformance/README.md` (row and section for `openai/answer.json`)
- Test: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/openai/CompletionsConformanceTest.java`

**Interfaces:**
- Consumes: `CompletionRefusal` (Task 3); plan I's `AnswerRelay.error(String message, String type, String param, String code)`.
- Produces: `public final class Completions`, built with the pod's `JsonMapper`:
  - `public record Header(String id, long created, String model)` and
    `public static Header header(String traceId, Instant arrived, String model)` (decision 6);
  - `byte[] completion(Header header, String content, Integer promptTokens, Integer completionTokens, byte[] document)`;
  - `String contentChunk(Header header, String content)`;
  - `String lastChunk(Header header, Integer promptTokens, Integer completionTokens, byte[] document)`;
  - `public static final String DONE = "[DONE]"`;
  - `ObjectNode error(CompletionRefusal refusal)`, through `AnswerRelay.error` with `refusal.callerMessage()`, never
    `getMessage()`;
  - `ObjectNode modelList(List<String> ids)`, plan I's format.
  `document` is the chat endpoint's answer document as `jsonMapper.writeValueAsBytes(ChatAnswer)` writes it, and
  goes into `aisolate` as raw bytes, never read and written again. Key order: `id`, `object`, `created`, `model`,
  `choices`, then `usage` and `aisolate`; a choice `index`, `message` or `delta`, `finish_reason`.

- [ ] **Step 1: Write `conformance/cases/openai/answer.json`.** Shared inputs: `header`
  (`{"id": "chatcmpl-4bf92f3577b34da6a3ce929d0e0e4736", "created": 1764950400, "model": "hr-contracts"}`) and
  `document` (a short answer document, as text). Cases, each with `kind` and `expect` (the bytes as text):
  `completion`; `completion-no-usage` (`usage: null`); `completion-one-count` (output not reported →
  `completion_tokens` 0); `completion-escaping` (content with `€`, `ü`, `"`, `\n`, U+0007 and `/`);
  `content-chunk`; `last-chunk`; `last-chunk-no-usage`; and one per error of decision 5, each with its status and
  body: `forbidden`, `audit-unavailable`, `not-found`, `model-not-found`, `exchange-failed` (the sentence of
  `ChatEvent.Error.MODEL_UNAVAILABLE`), `unauthorized` (plan I's body, and the `WWW-Authenticate` value for
  `https://aisolate.example`); `model-list` (`["hr-contracts"]`). README: the event framing is `data: <payload>\n\n`,
  pinned by each runtime's endpoint tests.
- [ ] **Step 2: Write the failing test.** `CompletionsConformanceTest.given<Case>_whenWritten_thenTheCaseBytes`, one
  `@ParameterizedTest`; the `unauthorized` case reads `SecurityConfig.unauthorized(publicUrl)`'s output, so plan I's
  401 is pinned for both runtimes too.
- [ ] **Step 3: Run it to see it fail.** `./gradlew :apps:airlock:test --tests '*CompletionsConformanceTest'` → FAIL.
- [ ] **Step 4: Implement** `Completions` with a `JsonGenerator` from the mapper (`writeRawValue` for the document),
  and move `modelList` from `GatewayController`.
- [ ] **Step 5: Run the module.** `./gradlew :apps:airlock:test` → PASS (plan I's gateway tests included).
- [ ] **Step 6: Commit.** `git commit -s -m "feat: an airlock's answer written in OpenAI's format"`

---

### Task 6: A chat version answers on the OpenAI paths, in Java *(guarantee: admission; what is stored; the audit's order)*

**After:** Task 1, Task 3, Task 5

**Implementer:** Opus 5.5.

**Files:**
- Create: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/openai/AirlockCompletions.java`,
  `apps/airlock/src/main/java/com/reportix/aisolate/airlock/application/AirlockOpenAi.java`
- Modify: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/application/GatewayController.java` (each path
  hands a chat version to `AirlockOpenAi` before `tracing.gateway`; its class comment says so),
  `apps/airlock/src/main/java/com/reportix/aisolate/airlock/domain/chat/ChatAnswer.java` (`from` public)
- Test: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/application/OpenAiChatIntegrationTest.java`,
  `apps/airlock/src/test/java/com/reportix/aisolate/airlock/domain/openai/AirlockCompletionsTest.java`,
  `apps/airlock/src/test/java/com/reportix/aisolate/airlock/ArchitectureTest.java` (the new package keeps the
  domain's rules)

**Interfaces:**
- Consumes: `answerUserMessage(…, RequestFormat, …)` and `admit(…, RequestFormat)` (Task 1); `CompletionRequest`,
  `CompletionRefusal` (Task 3); `Completions` (Task 5); plan I's `CallerChannel`, `ServletCallerChannel`,
  `GatewayController.chatVersion`; `AirlockAdmissionService.admitToHistory`.
- Produces: `void AirlockCompletions.complete(Admitted admitted, CompletionRequest request, Completions.Header header,
  AIsolateManager manager, String client, CallerChannel caller)`: plain, `caller.json(200, completion)` or
  `caller.json(502, …)`; streamed, `openStream()`, the content chunk on the answer, the error object on an `error`
  event, and after the exchange the last chunk and `[DONE]` unless it failed; a write that fails stops the writing,
  never the exchange.
- Produces: `AirlockOpenAi.models(String space, String airlock, String version, Jwt jwt, HttpServletResponse response)`
  and `AirlockOpenAi.completions(String space, String airlock, String version, Jwt jwt, HttpServletRequest request, HttpServletResponse response)`,
  each inside `tracing.exchange(space, airlock, version, …)`; `completions` takes `created` and the trace id first,
  then the order of decision 4, then `managers.createFor(admitted.airlock(), jwt)` and `complete(…)` with
  `jwt.getClaimAsString("azp")`.

- [ ] **Step 1: Write the failing tests.** `OpenAiChatIntegrationTest`, a `@SpringBootTest` on a random port with
  the Keycloak container, the scripted model and the audit capture `ConversationRequestConformanceTest` uses, and an
  airlock that keeps conversations with the conversation backend stub of the conversation tests. OpenAI's Java
  client (`OpenAIOkHttpClient`, base URL `…/versions/v1/openai/v1`, API key the person's token) drives:
  - `givenAQuestion_whenAskedThroughOpenAisClient_thenTheGroundedAnswerItsUsageAndTheAnswerDocument`: `content` is
    the answer; `aisolate` (from `_additionalProperties()`) equals the chat endpoint's JSON answer for the same
    scripted exchange less `trace_id`; `usage` the scripted counts; `id` `chatcmpl-` and the line's trace id;
  - `givenAStreamedQuestion_whenAsked_thenOneContentChunkThenUsageAndTheDocumentThenDone`: `createStreaming`, the
    accumulated message and usage; and, over plain HTTP, the body's bytes are exactly the content chunk, the last
    chunk and `[DONE]`, each framed `data: …\n\n`;
  - `givenEarlierUserMessages_whenAsked_thenAMemoryHandlerSeesThemWithoutTimesAndTheModelNoAnswer`: the handler sees
    the earlier questions, `at` null, id `default`; no assistant text reaches the model's prompt;
  - `givenASystemMessage_whenAsked_thenTheModelNeverSeesItAndTheLineSaysIgnored`;
  - `givenAnAirlockThatKeepsConversations_whenAskedInOpenAisFormat_thenNothingIsOpenedOrStored`: the backend stub
    received no open and no append;
  - `givenEachRefusal_whenAsked_thenTheClientRaisesItsError`, parameterized: `tools` (`BadRequestException`, code
    `unsupported`), another `model` (`NotFoundException`), a person without the role (`PermissionDeniedException`,
    and a refusal line with `format`), no token and a forged token (`UnauthorizedException`, the challenge header
    kept), a full audit buffer (503 `audit_unavailable`, the model never called);
  - `givenTheModelUnavailable_whenAskedPlainAndStreamed_thenA502AndAnErrorEventWithoutDone`: plain, an
    `InternalServerException` with the sentence; streamed, the client's stream raises, and the body ends with the
    error event;
  - `givenTheCallerLeavesMidStream_whenTheExchangeEnds_thenItsLineIsWrittenWithTheFormat`;
  - `givenTheModelList_whenListed_thenTheAirlocksIdAlone_andARefusedPersonIs403WithoutALine`;
  - `givenAGatewayPath_whenAChatVersionIsAsked_thenTheChatVersionsBranchAnswers` and the reverse: plan I's gateway
    tests still pass, and a path naming no version of the pod is 404 `not_found` with the new sentence.
  `AirlockCompletionsTest`: the same plain, streamed, failed and left-mid-stream cases against a fake `CallerChannel`.
- [ ] **Step 2: Run them to see them fail.** `./gradlew :apps:airlock:test --tests '*OpenAiChatIntegrationTest' --tests '*AirlockCompletionsTest'` → FAIL.
- [ ] **Step 3: Implement** `AirlockCompletions`, `AirlockOpenAi` and the two hand-overs in `GatewayController`. A
  `RuntimeException` thrown out of the exchange is logged by its class alone, as `ChatController.logByItsClass`
  does, and answered as `exchange_failed` with `COULD_NOT_COMPLETE`'s sentence.
- [ ] **Step 4: Run the module.** `./gradlew :apps:airlock:test :libs:identity:test` → PASS.
- [ ] **Step 5: Commit.** `git commit -s -m "feat: a chat version answers OpenAI's chat completion API"`

---

### Task 7: The Python airlock answers on the OpenAI paths *(guarantee: admission; what is stored; the audit's order)*

**After:** Task 2, Task 4, Task 5

**Implementer:** Opus 5.5.

**Files:**
- Modify: `apps/airlock-python/src/aisolate_airlock/completions.py` (the bodies),
  `apps/airlock-python/src/aisolate_airlock/app.py`, `conformance/README.md` (the Python runner's column for
  `answer.json`)
- Test: `apps/airlock-python/tests/conformance/test_openai.py`, `apps/airlock-python/tests/test_completions.py`

**Interfaces:**
- Consumes: Tasks 2 and 4; `answer.json` (Task 5).
- Produces: in `completions.py`, `Header(id, created, model)` and `header(trace_id, arrived, model)`,
  `completion(header, content, prompt_tokens, completion_tokens, document: bytes) -> bytes`,
  `content_chunk(header, content) -> str`, `last_chunk(header, prompt_tokens, completion_tokens, document) -> str`,
  `DONE`, `error_body(refused) -> bytes` (from `refused.caller_message`), `model_list(ids) -> bytes`, written with
  `jsonw` so they match Java's
  bytes.
- Produces: in `app.py`, `OPENAI_COMPLETIONS_ROUTE` and `OPENAI_MODELS_ROUTE`, declared before the catch-all; the
  401 on any path under `…/versions/*/openai/v1`, the base itself and the catch-all's included, carries OpenAI's body
  with the challenge, as `SecurityConfig` does in Java; a path naming another version is 404 `not_found` before the
  body is read.

- [ ] **Step 1: Write the failing tests.** `test_openai.py`:
  `test_given_an_answer_case_when_written_then_the_case_bytes`, over `answer.json`. `test_completions.py`, over the
  harness with the scripted `Model`, mirroring Task 6: the plain answer (`aisolate` equal to the chat endpoint's
  JSON answer less `trace_id`, usage, id); the stream's bytes, framed; a handler (as `ConversationRecall` in
  `test_chat.py`) sees the earlier questions with `at` None; a system message never reaches the model and the line
  says ignored; with `ConversationBackend` and an airlock that keeps conversations, no open and no append; each
  refusal of Task 6 with its body and line; the model unavailable, plain (502) and streamed (the error event, no
  `[DONE]`); the caller leaving mid-stream (the line still written); the model list, and its 403 without a line; the
  OpenAI 401 body on the two routes, the base path and a path under it.
- [ ] **Step 2: Run them to see them fail.** `cd apps/airlock-python && uv run --frozen pytest tests/conformance/test_openai.py tests/test_completions.py` → FAIL.
- [ ] **Step 3: Implement** the bodies and the two handlers. The stream runs the exchange as `_stream` runs it, as a
  task feeding a queue, so a caller who leaves does not stop it; the last chunk is written after the exchange's line.
  The server span's route is the matched OpenAI route.
- [ ] **Step 4: Run the suites.** `./gradlew pythonTest` → PASS.
- [ ] **Step 5: Commit.** `git commit -s -m "feat(airlock-python): a chat version answers OpenAI's chat completion API"`

---

### Task 8: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7

**Implementer:** Sonnet 5.5. Reviewer: Opus 5.5.

**Files:**
- Modify: `docs/integrate.md` (a section "OpenAI's format": the base URL from discovery's `endpoint`, the person's
  token as the API key, what is read, ignored and refused with the eight ignored settings listed, the answer and its
  `aisolate` member, the stream, the errors, nothing stored, the system text ignored and recorded), `docs/api.md`
  (the two endpoints with their bodies, statuses and error codes; discovery's note on the OpenAI base),
  `docs/audit.md` (`format` and `caller_system_text`), `docs/security.md` (in OpenAI's format rows stay inside and
  the answer is grounded; the residual risks of spec §7: the invented conversation, the ignored system text),
  `docs/develop.md` and `docs/python-artifact.md` (a carried conversation: id `default`, `at` null),
  `docs/observability.md` (an exchange in OpenAI's format is an exchange: the same spans, metrics and log lines, its
  route named), `docs/concepts.md` (one sentence: an airlock also answers in OpenAI's format), `docs/compliance.md`
  (where it lists what a line records)

- [ ] **Step 1: Write the pages** from the code of Tasks 1 to 7 and the Decisions above; every status, code, field
  and sentence as the code has it. No page names a customer or a product.
- [ ] **Step 2: Check them.** Every link resolves (`grep -o '([a-z-]*\.md#[a-z0-9-]*)'` against the headings), and
  the added lines use none of the words `CONTRIBUTING.md` forbids:
  `git diff origin/main -- docs | grep '^+' | grep -i -w -e application -e app -e turn` prints nothing.
- [ ] **Step 3: Commit.** `git commit -s -m "docs: an airlock in OpenAI's format"`

---

### Task 9: The integrations choose a version, the newest by default *(repository `aisolate/integrations`)*

**Implementer:** Opus 5.5.

**Builds on !11** (https://gitlab.reportix.com/aisolate/integrations/-/merge_requests/11, merged 2026-12-04): both
clients already post to a version's endpoint, with one choice per version (`"<airlock name> / <version>"`, its
endpoint as the value) and no newest default; the workflows, the KNIME workflow file and the README name
`hr-space/hr-contracts/v1`. This task replaces that one list with the choice below and leaves gateways out.

**Files** (paths in `/home/federico/reportix/aisolate/integrations`):
- Modify: `n8n/n8n-nodes-aisolate/nodes/AIsolate/client.ts`, `n8n/n8n-nodes-aisolate/nodes/AIsolate/AIsolate.node.ts`,
  `n8n/n8n-nodes-aisolate/package.json` (`0.2.0`), `n8n/aisolate-helpdesk.json`, `n8n/aisolate-agent.json`,
  `knime/aisolate-extension/src/aisolate_client.py`, `knime/aisolate-extension/src/aisolate_extension.py`,
  `knime/aisolate-extension/knime.yml` (`0.2.0`), `README.md`
- Create: `CHANGELOG.md`
- Test: `n8n/n8n-nodes-aisolate/test/client.test.ts`, `knime/aisolate-extension/tests/test_aisolate_client.py`

**Interfaces:**
- Produces (n8n `client.ts`): `airlockChoices(found) -> {name, value: "<space>/<airlock>", description}[]` for the
  airlocks with a chat version; `versionChoices(found, airlock) -> [{name: "Newest (<label>)", value: "newest"}, …
  one per chat version, newest last]`; `versionEndpoint(found, airlock, version) -> string`, throwing a plain
  error that names the airlock and the version when either is not listed. A chat version is one whose `kind` is
  `chat` or absent.
- Produces (n8n node): parameters `airlock` (options, `loadOptionsMethod: 'getAirlocks'`) and `version` (options,
  `loadOptionsDependsOn: ['airlock']`, `loadOptionsMethod: 'getVersions'`, default `newest`); `ask` asks discovery
  once per run of the node and posts to `versionEndpoint(…)`; `list` outputs one item per chat version
  `{airlock, space, version, newest, endpoint}`.
- Produces (KNIME `aisolate_client.py`): `choices(found) -> [(key, label, description)]`, per airlock with a chat
  version first `("<space>/<airlock>", "<name> / newest (<label>)", …)` then one `("<space>/<airlock>/<label>",
  "<name> / <label>", …)` per chat version; `endpoint_of(found, key) -> str` resolving `newest` to the last chat
  version, raising a plain error for a key not listed. `AirlockSelector` stores the key; an empty choice is the first
  airlock's newest.

- [ ] **Step 1: The branch.** `feat/version-choice` from `origin/main`, after
  `git -C /home/federico/reportix/aisolate/integrations status` shows a clean `main`.
- [ ] **Step 2: Write the failing tests.** In both clients, a discovery fixture with two airlocks: one with versions
  `v1`, `v2`, `v10` (in discovery's order) and a gateway `gw` (`kind: gateway`, an OpenAI base as `endpoint`)
  between them, the other with no version. n8n (`node:test`): the airlock choices hold the first airlock alone; the
  version choices are `Newest (v10)`, `v1`, `v2`, `v10`, never `gw`; `versionEndpoint(…, 'newest')` is `v10`'s
  endpoint and `ask` posts there; a version without `kind` counts as chat; an unlisted version is the plain error.
  KNIME (pytest): the same over `choices` and `endpoint_of`, and the empty choice.
- [ ] **Step 3: Run them to see them fail.** `cd n8n/n8n-nodes-aisolate && npm test`;
  `cd knime/aisolate-extension && pixi run -e test test` → FAIL.
- [ ] **Step 4: Implement** the clients and the node and dialog parameters.
- [ ] **Step 5: The workflows and the documents.** The two n8n workflows' AIsolate nodes take `airlock:
  "hr-space/hr-contracts"` and `version: "newest"`; the KNIME workflows keep !11's versioned URL. `README.md` says
  how the version is chosen, that `newest` is resolved when the node runs, and that workflows saved with 0.1.0 choose
  their airlock again. `CHANGELOG.md`: `0.2.0`, goes with AIsolate 0.1.21 and later, what changed.
- [ ] **Step 6: Run the suites.** `npm run build && npm test` and `pixi run -e test test` → PASS. This machine
  has no pixi: the KNIME tests import the standard library and pytest alone, so
  `uv run --no-project --python 3.12 --with pytest python -m pytest -q tests` runs the same tests (CI runs only
  n8n's).
- [ ] **Step 7: Commit.** `git commit -s -m "feat: each integration lets its user choose a version, the newest by default"`.
  Push and open the merge request in Task 11, after looking at the repository's open merge requests and pipelines.

---

### Task 10: The end-to-end script

**After:** Task 6, Task 7

**Implementer:** Opus 5.5.

**Files:**
- Create: `scripts/e2e-openai.py`

**Interfaces:**
- Consumes: the two paths (Tasks 6, 7), the history endpoints of plan E, the audit API.

- [ ] **Step 1: Write the script**, in the shape of plan I's `scripts/e2e-gateway.py`: its header says what it
  asks, as whom, what it leaves behind, and how to run it
  (`uv run --no-project --with openai==3.57.0 --with httpx==0.28.1 scripts/e2e-openai.py …`, the versions plan I
  measured); options for the release host, the backend, both identity providers' token URLs, the space, airlock and
  version (an airlock that keeps conversations), a person it admits, a person it does not, and an auditor; passwords
  from the environment. One `PASS` or `FAIL` line per step, the first `FAIL` with its output and exit 1. Steps:
  1. discovery lists the version, `kind` `chat` (or absent); the base is its `endpoint` with `/chat` replaced by
     `/openai/v1`;
  2. `models.list()` holds the airlock's id alone;
  3. a plain question with a system message: `content` not empty, `aisolate.evidence` not empty, `usage` present;
     asked again, at most three times in all, while `aisolate.evidence` is empty (a small model does not always
     call a tool at once), each attempt printed, the check itself never weakened;
  4. a streamed question: content arrives, the last chunk holds `usage` and `aisolate`, the stream ends;
  5. a conversation: an earlier user and assistant message, then the question: answered;
  6. the refusals through the client: `tools` (400), another model (404), the outsider (403), a forged token (401);
  7. nothing stored: the person's conversations in the airlock, read at the version's history endpoint, are the same
     before step 3 and after step 6;
  8. as the auditor: the lines of steps 3 to 5 carry `format: openai`; step 3's carries `caller_system_text:
     ignored` and step 4's none; the outsider's refusal line carries `format: openai`; no line's readable part holds
     the run's marker text, which every question carries.
- [ ] **Step 2: Check it.** `uv run --no-project --with openai==3.57.0 --with httpx==0.28.1 python -m py_compile scripts/e2e-openai.py`
  and `--help` → clean.
- [ ] **Step 3: Commit.** `git commit -s -m "test: the airlock in OpenAI's format, end to end"`

---

### Task 11: The version, the suites, the merge requests and the end-to-end path

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10

**Touches a guarantee:** yes: it proves on a running install that OpenAI's own client gets a grounded answer from an
airlock of each runtime, that nothing is stored, and that the line names the format.
**Implementer:** Opus 5.5.

**Files:**
- Modify: `gradle.properties` (`version=`)

- [ ] **Step 1: Version and suites.** Merge `origin/main`. Set `version=` to the number after `origin/main`'s at
  that moment. Run `./gradlew spotlessCheck test`, `./gradlew pythonTest` and
  `npm run lint && npm run format && npm test && npm run build` → PASS. Commit `chore: bump the version to <n>`.
- [ ] **Step 2: The merge requests.** Look at the open merge requests and running pipelines of `aisolate/aisolate`
  first, and push only when no other pipeline runs: `git push -u origin feat/openai-format`, then the merge request.
  Its description names the guarantees it touches (admission of a request in OpenAI's format, nothing stored, the
  audit line's two fields, the refusals), decisions 1, 2, 3 and 14 (no chart change), and what the release notes
  must say (handoff H46 writes them): the two paths, the two audit fields, the integrations' release. Then the
  integrations' merge request (Task 9), after looking at that repository's pipelines.
- [ ] **Step 3: The end-to-end path** against the install agreed at approval: a throwaway kind cluster, as plans D
  and E used, from an empty database, with images built from this branch, deleted afterwards. Its model is this
  machine's Ollama `granite4.1:8b`, which calls tools, so the answer is grounded (plan E's stub model called none).
  Two airlocks from the company-hr templates, `hr-java/v1` and `hr-python/v1`, each with `conversations.keep: true`
  and admitting the acme realm's `n8n` machine client; `eric` asks, a person without the airlock's role is the
  outsider, `auditor` reads the lines. The script retries the grounded step a bounded number of times, since an 8B
  model does not always call a tool at once, and never weakens its check. Run it once for each airlock → eight `PASS` lines each. Then
  the integrations against the same install, with a machine client the airlock admits: the n8n client's
  `versionChoices` and `ask` (newest, and a pinned version) and the KNIME client's `choices` and `ask`, each posting
  to a version's endpoint and printing the status and the answer's first line. Paste all outputs into the merge
  requests.
- [ ] **Step 4: After the merges**, which Federico Cavalieri asks for, link the plan to its merge request
  (`cm progress plan link --mr <url>`) and close the handoff with `cm handoff done H39 --outcome "…"`, naming what was
  delivered and both merge requests' full URLs, and that no chart merge request was needed.

---

## Self-review

- **Coverage of the spec.** §4.1 (paths, model list, the token as the key, admission): Tasks 3, 5, 6, 7. §4.2 (the
  mapping, nothing stored): Tasks 3, 4, 6, 7. §4.3 (the answer, `aisolate`, `usage`, the stream, the errors): Tasks
  5, 6, 7. §4.4: Tasks 1, 2. §4.5: Tasks 3, 5 (cases), 4, 7 (Python runners). §4.6: Task 9. §6 ("nothing changes"),
  §7 (two residual risks): Task 8. §8 (OpenAI's clients against both airlocks: Tasks 6, 10, 11; the audit's two
  fields: Tasks 1, 2, 10; nothing stored: Tasks 6, 7, 10; the integrations: Tasks 9, 11). §10: Task 8, and the
  release notes through H46 (Task 11). §12 (plan I first): The gate, decision 1.
- **Types.** `RequestFormat`, `AuditEvent.format`/`callerSystemText`, `answerUserMessage(…, RequestFormat, …)`
  returning `AuditEvent.Model`, `admit(…, RequestFormat)` (Task 1); `CompletionRequest`, `CompletionRefusal`,
  `OpenConversation.carried` (Task 3); `Completions`, `Completions.Header` (Task 5); `AirlockCompletions.complete`,
  `AirlockOpenAi.models`/`completions` (Task 6); the Python `RequestFormat`, `parse_request`, `CompletionRefused`,
  `carried`, `Header` and writers (Tasks 2, 4, 7); `versionChoices`, `versionEndpoint`, `choices`, `endpoint_of`
  (Task 9): each named once and used under that name.
- **Agreed at approval:** subagent-driven execution; a throwaway kind cluster with the local Ollama for Task 11.
