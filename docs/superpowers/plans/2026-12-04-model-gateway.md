# Model Gateway Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A gateway version of an airlock answers OpenAI's chat completions in the Java airlock, sends each admitted
request to an `openai`, `ollama` or `bedrock` model of its catalogue, plain or streamed, and leaves two sealed audit
lines per request, the first in the pod's buffer before the model is called.

**Architecture:** A gateway is an `AirlockVersion` whose `spec.gateway` names models of the catalogue its airlock sees
and the machine clients that may name a person. The controller runs it on the Java airlock image with only those
models' catalogue entries and a larger audit buffer, and holds it back in an install without a backend. In the pod a
new controller answers `…/openai/v1/chat/completions` and `…/openai/v1/models`: admission as for a question, plus the
opt-in header; a bounded read; a parse that refuses duplicate keys, unknown fields, non-text content and fields the
model's provider cannot honour; the request line, sealed with the person's key and kept in the buffer; then the call,
through a route per provider (forwarding for `openai` and `ollama`, a translation to Converse for `bedrock`), relayed as
it arrives and assembled for the answer line. The backend takes the two new events, the AIsolate UI creates and shows
gateways, the chart carries the three limits.

**Tech Stack:** Java 25, Spring Boot MVC on virtual threads, `java.net.http` for forwarding, the AWS SDK's Bedrock
runtime (its sync client, and its async client on the SDK's Netty client for ConverseStream), Jackson 3; Python 3.13
for the configuration loader and the seal; PostgreSQL through Flyway; Next.js and TypeScript; Helm. OpenAI's Java client
(`com.openai:openai-java-core`, on the airlock's classpath through Spring AI) drives the tests; OpenAI's Python client
drives the end-to-end path.

**Spec:** `docs/superpowers/specs/2026-12-02-model-gateway-design.md`, all of it. For the sealed line, the audit text
sealing design, sections 5 and 12; for Bedrock models, the Bedrock provider design, sections 5, 6.2, 6.3 and 7. This is
plan I. It builds on plans A, B and H, merged (!45, !47, !46). Plan J (outside-agents design, section 4) will add a chat
version's branch to the same OpenAI paths.

## Global Constraints

- **Paths**, under the version's path, which the release's Ingress already routes to the version's pod:
  `POST /v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/chat/completions` and
  `GET /v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/models`. A caller's base URL is
  `…/versions/{version}/openai/v1`.
- **The document:** `spec.gateway.models`, ids from the catalogue the airlock sees, at least one;
  `spec.gateway.onBehalfOf`, machine clients that may name the person, none when absent. A version is a chat version or
  a gateway: one with a `gateway` block and any of `llm`, `prompt`, `tools`, a handler list or code is refused. Who may
  call stays on the `Airlock`. A gateway keeps no conversations, runs on the Java airlock's image, has no MCP server and
  needs the backend: in an install without one it is Invalid and runs nothing.
- **What a request may hold:** `model` (one of `gateway.models`, else 404 `model_not_found`); `messages` with roles
  `system`, `developer`, `user`, `assistant`, `tool`, text content only (a string, or parts of type `text`), assistant
  tool calls and tool results; `tools`, `tool_choice` (the caller's function tools; the gateway runs nothing);
  `stream`, `stream_options`; `temperature`, `top_p`, `max_tokens`, `max_completion_tokens`, `stop`, `seed`,
  `frequency_penalty`, `presence_penalty`; `response_format`. Any other field, and any content part that is not text,
  is 400, never dropped. `user` is refused: the person comes from the token. A field the model's provider cannot honour
  is refused for that model with a 400 that names it.
- **Streaming:** `stream: true` relays OpenAI's event format as the answer arrives, ending with `[DONE]`. The gateway
  always asks the model's server for the token counts and relays them only when the caller asked. A caller that
  disconnects cancels the model call; the answer line holds what was delivered, outcome `aborted`.
- **The model list:** `GET …/models` returns `gateway.models` in OpenAI's format.
- **Who the person is:** the bearer is the person's token from the users' identity provider; admission is
  an airlock's, the person is the token's `sub`. A machine client listed in `gateway.onBehalfOf` may name the person in
  `AIsolate-On-Behalf-Of`, with the subject as the identity provider issues it: the lines carry that subject as their
  person, are sealed with that person's key, and record the client in `asserted_by`. The header from any other caller
  is 403; beside a person's own token it is 400. A listed client without the header asks as itself when the airlock's
  `access.clients` admits it, and is refused otherwise. A subject no token has shown gets a key within the key
  directory's limit on new keys.
- **Reaching the model:** `openai`: the body forwarded with `model` replaced by the catalogue's model name and the
  catalogue's key as the bearer, the answer relayed as it comes. `ollama`: the same to `<url>/v1/chat/completions`.
  `bedrock`: translated to Converse or ConverseStream and back. A `response_format` with a schema follows the Bedrock
  design's schema rule; a model that refuses structured output gives the caller that error, with no fall back to
  words. The catalogue's credentials never reach the caller; the caller's token never reaches the model's server. No
  retry. The model read timeout and the exchange's maximum duration apply.
- **Limits:** `platform.gateway.maxRequestBytes` 1048576 (passed: 413, no model reached);
  `platform.gateway.maxAnswerBytes` 1048576 (passed: the answer is cut, the line holds what was delivered, outcome
  `cut`); the model read timeout and the exchange's maximum duration as today (passed: 504, outcome `timeout`).
- **Errors**, all in OpenAI's error format: no or invalid token 401; not admitted 403; unknown model 404
  `model_not_found`; unknown field, non-text content, a field the provider cannot honour 400; too large 413; buffer full
  or the person's audit key unavailable 503 `audit unavailable`; the model's server rejects the request: its status and
  its message, relayed; unreachable or failing 502; too slow 504; the catalogue's credentials refused 502 with a plain
  message, never the credentials. A rejection from the model's server goes back to the caller; the log and the line's
  readable part keep the status only.
- **The request line**, event `gateway_request`, is in the pod's buffer before the model is called. Readable: `ts`,
  `trace_id`, space, airlock, version, revision, `user`, `client`, `asserted_by` when asserted, the model's id, name and
  provider, `stream`, how many messages and tools, `request_bytes`. Sealed: `request`, the body as received.
- **The answer line**, event `gateway_answer`, when the call ends. Readable: the same identifiers, `outcome`
  (`answered`, `upstream_error`, `cut`, `aborted`, `timeout`), the status returned, the token counts, how many tool
  calls the model asked for, `answer_bytes`, `duration_ms`. Sealed: `answer`, the assistant's message as delivered, text
  and tool calls. A request line without an answer line means the pod stopped mid-call: readers show "no answer
  recorded". An airlock keeps its single line per exchange.
- **Refusals:** a request the gateway turns away (401 apart) writes one line of the existing `refusal` event, the
  readable facts and the reason, no text. It reached no model.
- **Sealing:** as the sealing design seals any line; its list of sealed parts gains `request`.
- **Size:** a line can pass a megabyte; the pod's buffer, the backend's ingest and the audit table take it. A gateway
  pod's buffer is `platform.gateway.auditBufferBytes` 268435456 (an airlock's 64 MB); full, the gateway refuses with
  503. The stdout copy of a gateway line carries the readable part and the SHA-256 of each sealed part, not the sealed
  text.
- **Around it:** discovery gives each version a `kind`, `chat` or `gateway`; a gateway's `endpoint` is its OpenAI base
  path and it lists `models` where a chat version lists tools; the sample chat leaves gateways out. The new-version form
  offers the kind; a gateway's form holds its models, chosen from the catalogue, and its `onBehalfOf` clients. The Audit
  page lists gateway lines and shows a request with its answer. A counter of requests by gateway, model and outcome, the
  existing token meters, one span per request with counts only. The JSON export holds gateway lines as stored; the PDF
  and the XBRL report leave them out.
- **Two runtimes.** Where security or the audit trail is concerned the Java and the Python runtimes behave
  identically: the document's rules and the `request` part run in both runners. The endpoint is built once, in the
  Java airlock (design section 5).
- **Repository conventions** (`CONTRIBUTING.md`): tests `given<State>_when<Action>_then<Outcome>` with `// Arrange`,
  `// Act`, `// Assert` (Python `test_given_…_when_…_then_…`), one parameterised test for one logic over many inputs,
  comments say why; Conventional Commits, each signed off (`git commit -s`); the vocabulary (airlock, version, space,
  exchange, AIsolate UI, and from this plan **gateway**; never application, app or turn). A change to behaviour updates
  its page in `docs/` in the same merge request. A security property gets a test that fails when it breaks.
- **No names.** Nothing written here, in code, tests, commits, branch names or merge requests, names a customer, its
  people, a product AIsolate was compared with, or a Region code of the profiles-only kind.
- **No text in a message.** No log line, span, metric label, exception message or readable field carries a prompt, an
  answer, a tool argument, a JSON key the caller chose, a key or a token.
- **Not in this plan:** embeddings, the Responses API, images, audio and files; quotas; an airlock answering in OpenAI's
  format (plan J, which adds its branch to this plan's controller and repairs the integrations); openings (plan C reads
  gateway lines through its list of parts); a development install's clear lines (plan G's `platform.audit.text`);
  gateway lines in the PDF and XBRL reports; creating a gateway from the CLI.

## Decisions this plan takes

The design calls its names, limits and parameters open to review. **Every one is kept**: both paths, the header
`AIsolate-On-Behalf-Of`, the events `gateway_request` and `gateway_answer`, the five outcomes, `asserted_by`,
`request_bytes`, `answer_bytes`, the three settings and their defaults. The code gives reasons for the choices below,
where the design is silent or a detail is the plan's to pin.

1. **The lines' other field names.** `model` is an object, `{"id", "name", "provider"}` on the request line and
   `{"id", "name", "provider", "input_tokens", "output_tokens"}` on the answer line, so the backend's existing token
   columns read the answer line unchanged. The counts are `message_count`, `tool_count` and `tool_call_count`, never
   `tools`: `AuditSeal` reads a line's `tools` as its tool calls, and the backend checks `sealed.parts.tools` against
   it. `status` is the HTTP status the caller got. Every field a line's kind has is always present, null when it has
   nothing, as on the existing lines; `asserted_by` is null when no identity was asserted.
2. **Key order**, as `AuditSeal` writes it: request line `ts, event, trace_id, space, airlock, version, revision, user,
   client, text, asserted_by, model, stream, message_count, tool_count, request_bytes, sealed`; answer line `ts, event,
   trace_id, space, airlock, version, revision, user, client, text, asserted_by, model, stream, outcome, status,
   tool_call_count, answer_bytes, duration_ms, sealed`. The request line has no `outcome`.
3. **The answer line's `ts` is when the call ended, and at least one millisecond after its request line's.** The two
   lines share the trace id and the key; with one `ts` too, a part's additional authenticated data would be the same on
   both, and a part copied from one line to the other would open. **To confirm at approval.**
4. **A refusal is the token's.** Its `user`, `client` and seal are the token's own identity, never an asserted one,
   and it carries no `asserted_by`: the existing refusal event keeps its shape in both runtimes, and no key is made for
   a subject whose request was turned away. The reason says what was refused. **To confirm at approval.**
5. **Refusal reasons**, a closed set: `role` and `client` (as today, 403), `on_behalf_of_unlisted` (403),
   `on_behalf_of_person` (400), `on_behalf_of_invalid` (400), `invalid` (400: not a JSON object, a duplicate key, not
   UTF-8), `field` (400), `unsupported` (400, for the model's provider), `model` (404), `size` (413).
6. **Admission order:** the buffer (503, no line); the path's version, a gateway of this pod (404, no line); the pod
   seals (503 without an ingest: a gateway needs the backend in the pod as in the cluster); the token's key (503); the
   header or the airlock's admission (403 or 400, refusal line); the size (413); the body (400, 404, refusal line); the
   person's key (503); the request line (503 when not kept). `GET …/models` stops after the admission.
7. **A person's own token** is one with an e-mail claim, as admission already tells a machine client by the lack of one.
8. **The asserted subject** is 1 to 255 visible ASCII characters (`[\x21-\x7E]{1,255}`, OpenID Connect's bound on
   `sub`), else 400 `on_behalf_of_invalid`. It passes the key directory's `KeySubject` rule by construction.
9. **A gateway is never a draft:** the loader refuses `draft` beside `gateway`. A tester is an e-mail, which an asserted
   identity does not have, and builders cannot open a gateway.
10. **A request line the buffer did not keep refuses the request with 503 when the pod fails closed**, before the model
    is called. An airlock writes its line after its exchange; the design's "nothing reaches a model before it is
    recorded" makes this the gateway's rule. With `platform.audit.failClosed` off the call goes ahead and the drop is
    counted, as for an airlock. **To confirm at approval.**
11. **What is checked, sealed and sent is one JSON value.** The body is parsed with duplicate keys refused, since a
    duplicate could be read one way here and another way by the model's server. The model's server is sent the parsed
    request re-serialised, with `model` replaced and, when streamed, `stream_options.include_usage` set; `request` is
    the received value. "Forwards the request body as it came" holds for the JSON value. A forwarded answer is relayed
    byte for byte, but for the usage-only chunk the caller did not ask for; its `model` is what the model's server
    wrote. A Bedrock answer names the gateway's model id.
12. **Message fields:** `role` and `content` everywhere, `name` on `system`, `developer`, `user` and `assistant`;
    `tool_calls` (`[{"id", "type": "function", "function": {"name", "arguments"}}]`) and `refusal` (null only, which
    OpenAI's client writes back from an answer) on `assistant`, whose `content` may be null beside tool calls;
    `tool_call_id` on `tool`. Tools: `{"type": "function", "function": {"name", "description", "parameters",
    "strict"}}`. `tool_choice`: `none`, `auto`, `required` or `{"type": "function", "function": {"name"}}`.
    `response_format`: `{"type": "text"}`, `{"type": "json_object"}` or `{"type": "json_schema", "json_schema":
    {"name", "description", "schema", "strict"}}`. `stream_options`: `{"include_usage"}`, only with `stream: true`.
    `stop`: a string or 1 to 4 strings. `parameters` and `schema` are the caller's JSON Schema, not checked. A field set
    to null counts as absent for the provider rules.
13. **What a provider cannot honour** (400 `unsupported`, `param` naming the field). `openai`: nothing; its server
    judges its own model. `ollama`, measured against Ollama 0.17.5 on 2026-12-04: `max_completion_tokens` (ignored:
    11 tokens came back for a limit of 2, while `max_tokens: 2` stopped at 2) and `tool_choice` other than `auto` (with
    `none` and `required` the model still called the tool); Task 8 checks the rest against Ollama's
    `openai/openai.go` at that tag. `bedrock`: `seed`, `frequency_penalty`, `presence_penalty`, `tool_choice: none`,
    `response_format` `json_object`, a tool with `strict: true`, `name` on a message, `max_tokens` beside
    `max_completion_tokens`, a `system` or `developer` message after the first other message, and an assistant
    message with neither text nor tool calls.
14. **Bedrock's mapping.** `system` and `developer` messages become the system blocks; `user` text a user message;
    an assistant message its text and `toolUse` blocks (`arguments` parsed as a JSON object, else 400 `field`);
    consecutive `tool` messages one user message of `toolResult` blocks. `max_tokens` or `max_completion_tokens`,
    `temperature`, `top_p`, `stop` go to `inferenceConfig`; tools to `toolSpec`s; `auto`, `required` and a named
    function to `auto`, `any` and `tool`; a `json_schema` to `outputConfig` with `BedrockChat.closedSchema`. Back:
    text blocks joined into `content`, `toolUse` into `tool_calls` (`arguments` the input's compact JSON), reasoning
    dropped as the Bedrock provider drops it; `end_turn` and `stop_sequence` to `stop`, `max_tokens` to `length`,
    `tool_use` to `tool_calls`, `content_filtered` and `guardrail_intervened` to `content_filter`. Answer ids are
    `chatcmpl-` and the trace id.
15. **`answer_bytes` and `maxAnswerBytes` measure the `answer` part**: the UTF-8 length of the canonical JSON of the
    assistant message as delivered, which bounds the line. A stream is cut before the chunk that would pass it: an error
    chunk, no `[DONE]`. A plain body is read up to `maxAnswerBytes` + 65536 bytes; past that, or with a message past
    the limit, the caller gets 502 `answer_too_large` and the line holds no `answer`.
16. **OpenAI's error format**: `{"error": {"message", "type", "param", "code"}}`. 400 `invalid_request_error` with
    the reason as `code` and the field's path as `param`; 401 `invalid_request_error`/`invalid_api_key`; 403
    `permission_error`/`forbidden` with the message `forbidden`, the reason staying in the line; 404
    `invalid_request_error`/`model_not_found`, or `not_found` for a path that is no gateway; 413
    `invalid_request_error`/`request_too_large`; 502, 503 and 504 `server_error` with `upstream_error`,
    `credentials_refused`, `answer_too_large`, `audit_unavailable` (message `audit unavailable`) or `timeout`. A
    rejection from the model's server is relayed with its status and body when the body is an OpenAI error object, and
    otherwise as `upstream_error` naming the status alone. The 401 on these paths is OpenAI's format too, with the
    `WWW-Authenticate` header kept (shared `SecurityConfig`, by path).
17. **The chat path on a gateway answers 404, and the OpenAI paths on a chat version answer 404 `not_found`** until
    plan J adds its branch to the same controller.
18. **The backend's largest line follows the gateway's limits.** `AuditService.MAX_LINE` (1 MiB today) would refuse a
    request line of a full request. It becomes `max(1048576, 4 × ceil((max(maxRequestBytes, maxAnswerBytes) + 16) / 3)
    + 65536)`: base64 of the part with its tag, plus room for the readable part. The chart gives the backend the two
    values too. **To confirm at approval.**
19. **ConverseStream needs the SDK's async client**, so the `netty-nio-client` exclusion is lifted. Netty is already on
    the classpath through Reactor Netty; Task 12 measures the jar before and after and records it.
20. **Discovery.** The projection the discovery pods mount (`DiscoveredAirlock.Version`) gains `models`, null for a
    chat version, so a chat version is listed as it was. The API's version gains `kind`; it lists `tools` for a chat
    version and `models` for a gateway, the other absent. Who sees an airlock is unchanged.
21. **The stdout copy** is the sealed line with each part's `n` and `c` replaced by `{"sha256": <hex>}`, the SHA-256 of
    the part's `c` as stored: it ties a SIEM entry to the stored line and, unlike a hash of the plain text, confirms
    no guess.
22. **The model list:** `{"object": "list", "data": [{"id", "object": "model", "created": 0, "owned_by":
    "aisolate"}]}`, in `gateway.models` order.
23. **A gateway's pod holds only its models.** The controller renders the catalogue entries `gateway.models` names, no
    other model's credentials, and egress to those models' hosts alone; the release checks those models alone.
24. **Two runtimes.** The Python loader takes the `gateway` block under the same rules (one conformance case, both
    runners) and a Python pod refuses to start for a gateway; the Python seal knows the `request` part (the shared
    vectors, both runners).
25. **Meters and spans.** Each model call is a Spring AI chat observation built from the request's counts alone, so
    `gen_ai.client.token.usage` keeps its tag keys and the airlock filter tags it. The counter is
    `aisolate.gateway.requests` by `airlock`, `version`, `model` (the gateway's id: a closed set) and `outcome`. The root
    span is `aisolate.trace.gateway`. A refusal counts in `aisolate.refusals` and `aisolate.exchanges` as today.
26. **A client listed in `onBehalfOf` that sends the header needs no place in `access.clients`**: the design makes
    admission the client's. It needs a token without an e-mail.

## Questions at approval

1. **The install for the end-to-end path** (Task 18). The repository has no cluster of its own; the end-to-end path
   needs a backend, the controller built from this branch, and one model of each provider.
2. **The live tests** (Tasks 15 and 18) run on x570e with its `default` AWS profile, which reached Bedrock on
   2026-12-03, and cost cents. For `openai`, Ollama's own OpenAI-compatible endpoint (`http://localhost:11434/v1`) is
   free and local; a real OpenAI-compatible server with a key is better proof if one is to be used.
3. **Decisions 3, 4, 10 and 18.**
4. **The execution method.**

## Review Focus

1. **OpenAI's own client in a tool round trip** writes back the assistant message it received, which may carry fields
   the allow-list does not foresee (`refusal: null` among them). Expected: the round trip works with every provider.
   Test: Task 8 (`refusal: null` admitted, a string refused) and Tasks 10 and 12 (the client's own round trip).
2. **A caller that leaves mid-stream from a Bedrock model.** Expected: the async call is cancelled, the answer line
   says `aborted` with what was delivered. Test: Task 12.
3. **Parallel tool calls streamed**, interleaved by index. Expected: each call assembled whole in the `answer` part and
   counted in `tool_call_count`. Test: Task 11 (forwarded) and Task 12 (Converse's content blocks).
4. **Text beyond ASCII**: accents, a right-to-left script, an emoji outside the basic plane. Expected: forwarded and
   sealed as the same JSON value, `request_bytes` the received bytes. Test: Task 8 and Task 10.
5. **Many new subjects named at once** pass the key directory's limit (429). Expected: 503 `audit unavailable`, no
   model reached. Test: Task 9.

## File structure

`A/` is `apps/airlock/src/main/java/com/reportix/aisolate/airlock/`, `AT/` its test root
`apps/airlock/src/test/java/com/reportix/aisolate/airlock/`; `B/` is
`apps/backend/src/main/java/com/reportix/aisolate/backend/`; `C/` is
`apps/controller/src/main/java/com/reportix/aisolate/controller/`; `L/` is
`libs/config/src/main/java/com/reportix/aisolate/config/`.

| Area | Files |
|---|---|
| Documents | `L/AirlockVersionDocument.java` (`Gateway`), `L/ConfigurationLoader.java`, `L/Configuration.java`, `L/DiscoveredAirlock.java`, `C/api/v1/AirlockVersion.java`, `crds/airlockversions.yaml`, `libs/runtime-python/src/aisolate_runtime/config.py`, `apps/airlock-python/src/aisolate_airlock/__main__.py`, `conformance/cases/documents/gateway.json` |
| Seal | `A/domain/chat/audit/AuditSeal.java`, `apps/airlock-python/src/aisolate_airlock/seal.py`, `conformance/cases/audit/sealing.json` |
| Backend audit | `B/domain/audit/AuditLine.java`, `B/domain/audit/AuditService.java`, `B/domain/audit/AuditExport.java`, `B/infrastructure/audit/AuditProperties.java`, `apps/backend/src/main/resources/db/migration/V<next>__gateway_lines.sql` |
| Controller | `C/render/ControllerProperties.java`, `C/render/Renderer.java`, `C/release/Release.java`, `C/reconciler/Releases.java` |
| Pod, known | `A/domain/airlock/AirlockDefinition.java`, `A/domain/airlock/AirlockAdmissionService.java`, `A/domain/airlock/AirlockSummaryDTO.java`, `A/infrastructure/config/{AirlockProperties,ChatConfig,LlmCatalog}.java`, `A/domain/chat/ExchangeTracing.java`, `libs/identity/.../{IdentityProperties,SecurityConfig}.java` |
| Pod, gateway | `A/application/GatewayController.java`, `A/application/ServletCallerChannel.java`, `A/domain/gateway/{GatewayRequest,GatewayRefusal,GatewayAdmission,Asker,GatewayService,ModelRoute,GatewayCall,AnswerRelay,RelayedAnswer,CallerChannel,AnswerAssembly,Ending}.java`, `A/domain/chat/audit/GatewayLine.java`, `A/domain/chat/audit/AuditLog.java`, `A/infrastructure/gateway/{GatewayConfig,OpenAiForward,Watchdog,ModelObservation,BedrockRoute,ConverseTranslation,JsonDocuments}.java`, `A/infrastructure/config/BedrockClient.java`, `apps/airlock/build.gradle.kts` |
| Test support | `AT/support/OpenAiStub.java` (new), `AT/support/ConverseStub.java` (streams), `docker/keycloak/realm-acme.json` (client `reporting`), `libs/identity/src/testFixtures/.../Tokens.java` (`forClient`) |
| Backend form | `B/domain/airlock/{VersionFormDTO,Documents,AirlockService,AirlockVersion}.java`, `B/domain/deploy/{DocumentForms,DeployService}.java`, `B/domain/builder/{BuildRules,Effective}.java` |
| UI | `apps/frontend/src/lib/{types,version,audit}.ts`, `apps/frontend/src/components/{GatewayForm,AuditTable,AuditEvent}.tsx`, the version pages, `apps/chat/src/lib/api.ts`, `apps/chat/src/components/{AirlockPicker,VersionPicker}.tsx` |
| Proof | `AT/infrastructure/gateway/GatewayLiveTest.java`, `scripts/e2e-gateway.py` |
| Chart | `aisolate/charts/aisolate`: `chart/values.yaml`, the controller's settings, the backend's Deployment, `tests/chart/expected-results/*` |

## Before Task 1

- [ ] Fetch, then bring `origin/main` into `feat/model-gateway` if it moved. Plan D (conversation memory) is at its
  last task and changes `AuditSeal`, `AuditEvent.refusal` (a `conversation` argument after `client`: pass null), the
  `Renderer`, `ConfigurationLoader`, `config.py` and adds a migration; plan C (openings) changes the Audit page and
  reads sealed parts by name. Where this plan names a migration number, use the next free one at the time. If plan D
  has merged: the renderer gives a gateway's pod none of the conversation settings (Task 5), and the documentation says
  the airlock's `conversations` setting does not apply to a gateway (Task 16). If plan C has merged: its list of parts
  an opening reads gains `request` (Task 3).

---

### Task 1: The `gateway` block and its rules, in the Java loader *(guarantee: admission)*

**Files:**
- Modify: `L/AirlockVersionDocument.java`, `L/ConfigurationLoader.java`, `L/Configuration.java`, `L/DiscoveredAirlock.java`
- Modify: `C/api/v1/AirlockVersion.java`; regenerate `crds/airlockversions.yaml`
- Modify: every `new AirlockVersionDocument.Spec(` (`B/domain/airlock/Documents.java` and the tests that build one): pass `null` for the new component
- Create: `conformance/cases/documents/gateway.json`, `libs/config/src/test/java/com/reportix/aisolate/config/conformance/GatewayConformanceTest.java`
- Modify: `conformance/README.md` (a row for the case)
- Test: `ConfigurationLoaderTest`, `ConfigurationTest`, `AirlockVersionDocumentTest`, `CrdGenerationTest`

**Interfaces:**
- Produces: `record AirlockVersionDocument.Gateway(List<String> models, List<String> onBehalfOf)` (both copied, null
  read as empty); `Spec.gateway()` as the last component, null for a chat version and then left out of the document, so
  a chat version's canonical YAML and revision do not change; `boolean AirlockVersionDocument.isGateway()`;
  `List<Llm> Configuration.gatewayLlmsOf(String versionName)`, the entries of `llmsOf` that `gateway.models` names, in
  id order, empty for a chat version; `DiscoveredAirlock.Version(String version, String description, List<String>
  tools, List<String> testers, List<String> models)`, `models` `@JsonInclude(NON_NULL)`, null for a chat version.

- [ ] **Step 1: Write the case file.** As `documents/draft.json`: `base` holds a Global with three models (`claude`,
  `bedrock`, a `bedrock-runtime.eu-central-1` URL and a `secretRef`; `gpt`, `openai`; `granite`, `ollama`), a Space
  `acme`, an Airlock `llm-gateway` with a caller, and `AirlockVersion-llm-gateway-v1.yaml` ending inside its spec after
  `airlock` and `version`. Each case appends its `fragment`. `expect` is `gateway` (what the loader reads, `null` for a
  chat version), `problems` (exact lines, as a set) or `refused: true`. Cases: a gateway with two models and
  `onBehalfOf: [reporting]`; without `onBehalfOf` (`[]`); a chat version (with `llm` and `prompt`: `gateway` null); a
  version's own keyless model named by `models`; `models: []` and `gateway: {}` (`spec.gateway.models needs at least
  one model`); an unknown model (`spec.gateway.models nova is no model of it, of Airlock llm-gateway, of Space acme or
  of AIsolate`); one listed twice (`spec.gateway.models claude is listed twice`); a bad id (`spec.gateway.models
  Claude: ` + `Names.LLM_ID_RULE`); beside each of `llm`, `prompt`, `tools: [x]`, a non-empty handler list, `jar`
  (`spec.gateway with spec.<field>: a version is a chat version or a gateway`, `<field>` one of `llm`, `prompt`,
  `tools`, `preLLM`, `postLLM`, `jar`); beside `draft` (`spec.gateway with spec.draft: a gateway is never a draft`); an
  `onBehalfOf` entry `Names.clientProblems` refuses (`spec.gateway.onBehalfOf ` + its line); `models: claude`, a
  string (`refused`); an unknown key under `gateway` (`refused`). Each problem line starts with
  `AirlockVersion-llm-gateway-v1.yaml: AirlockVersion llm-gateway-v1: `. Where a line is the Java runtime's own words
  (`Names`), take them from a run of the Java loader: Java is the reference.
- [ ] **Step 2: Write `GatewayConformanceTest`** as `DraftConformanceTest` does, and run it:
  `./gradlew :libs:config:test --tests '*GatewayConformanceTest'` → FAIL (no `gateway` field: unknown property).
- [ ] **Step 3: Implement the record, the component and the rules.** In `validateReferences`, a gateway is checked by
  its own rule and skips `validateCode`, the `spec.llm`/`spec.prompt` requirement and `validateMainLlm`; the fields a
  gateway refuses each give their line, an empty list or handler list being no field. Model resolution uses the merged
  catalogue as `validateMainLlm` does.
- [ ] **Step 4: Run** `./gradlew :libs:config:test` → PASS, the existing revision assertions unchanged.
- [ ] **Step 5: The resource's rules.** In `C/api/v1/AirlockVersion.java` replace the two `size(…) > 0` rules with
  `has(self.spec.gateway) || (has(self.spec.llm) && size(self.spec.llm) > 0)` (message `spec.llm is required`) and the
  same for `prompt`; add `!has(self.spec.gateway) || (has(self.spec.gateway.models) &&
  size(self.spec.gateway.models) > 0)` (`spec.gateway.models needs at least one model`) and `!has(self.spec.gateway) ||
  (!has(self.spec.llm) && !has(self.spec.prompt) && !has(self.spec.jar) && !has(self.spec.draft))` (`a gateway names
  no llm, prompt, code or draft`). Run `./gradlew :apps:controller:syncCrds` and `./gradlew :apps:controller:test
  --tests '*CrdGenerationTest'` → PASS.
- [ ] **Step 6: Commit** `feat: the gateway block of an airlock version and its rules`.

### Task 2: The same rules in the Python loader, and a Python pod refuses a gateway *(guarantee: admission)*

**After:** Task 1

**Files:**
- Modify: `libs/runtime-python/src/aisolate_runtime/config.py`, `apps/airlock-python/src/aisolate_airlock/__main__.py`
- Create: `libs/runtime-python/tests/conformance/test_gateway.py`
- Modify: `conformance/README.md` (the case's Python runner), `apps/airlock-python/tests/test_main.py`

**Interfaces:**
- Consumes: `conformance/cases/documents/gateway.json` (Task 1).
- Produces: `config.Gateway(models: tuple[str, ...], on_behalf_of: tuple[str, ...])`, frozen; `Version.gateway:
  Gateway | None`, a last field defaulting to None; a gateway's `Version.llm` and `prompt` are `""`.

- [ ] **Step 1: Write the runner** `test_given_the_cases_gateway_block_when_loaded_then_its_gateway_or_its_refusal`
  over every case, as `test_draft.py` does. Run `cd libs/runtime-python && uv run pytest
  tests/conformance/test_gateway.py -q` → FAIL (`spec.gateway: unknown field`).
- [ ] **Step 2: Implement** the schema entry `"gateway": {"models": [str], "onBehalfOf": [str]}` and the rules in
  `_resolve`, line for line as Java's. → PASS.
- [ ] **Step 3: The pod.** Test `test_given_a_gateway_version_when_the_pod_starts_then_it_exits_1`: the start logs
  `AISOLATE_VERSION names a gateway, which runs on the Java airlock's image` and exits 1. Implement it in `main` after
  the version is found. Run `cd apps/airlock-python && uv run pytest -q` → PASS.
- [ ] **Step 4: Commit** `feat: the Python loader reads a gateway block, and its pod refuses one`.

### Task 3: `request`, a sealed part, in both runtimes *(guarantee: cryptography)*

**Files:**
- Modify: `A/domain/chat/audit/AuditSeal.java` (`TEXT_FIELDS` gains `request`, last), `apps/airlock-python/src/aisolate_airlock/seal.py` (`_TEXT_FIELDS`, last)
- Modify: `conformance/cases/audit/sealing.json` (two cases), `conformance/README.md`
- Test: `AT/domain/chat/audit/AuditSealTest.java`, the two runners (`SealingConformanceTest`, `tests/conformance/test_sealing.py`)

**Interfaces:**
- Produces: a line holding `request` is sealed with a part `parts.request`, its nonce drawn after `grounding`'s, its
  additional authenticated data ending `|request`. Lines without `request` seal byte for byte as before.

- [ ] **Step 1: Write the vectors.** Case `gateway-request`: a request line of Decision 2's shape (`request` a small
  chat completion request with a tool and an emoji outside the basic plane), and case `gateway-answer`: an answer line
  whose `answer` is an assistant message with text and one tool call. Their `expect` lines come from running the Java
  seal with the file's line key and the cases' nonces, as the existing cases were made.
- [ ] **Step 2: Write `AuditSealTest`**: `givenARequestLine_whenSealed_thenNoRequestIsReadableAndThePartOpens` (with
  `SealOpener`); `givenARequestPart_whenCopiedToAnswer_thenItDoesNotOpen`. Run the airlock's `AuditSealTest`,
  `SealingConformanceTest` and Python's `test_sealing.py` → FAIL on the new cases.
- [ ] **Step 3: Add `request` to both lists.** → PASS, every older case unchanged.
- [ ] **Step 4: Plan C.** If its opening code has merged, its list of parts gains `request`, with a test that an
  opening serves a gateway request line's text. Otherwise the outcome tells plan C's session (Task 18).
- [ ] **Step 5: Commit** `feat: request is a sealed part of an audit line`.

### Task 4: The backend keeps gateway lines *(guarantee: what is stored)*

**Files:**
- Modify: `B/domain/audit/AuditLine.java`, `B/domain/audit/AuditService.java`, `B/domain/audit/AuditExport.java`, `B/infrastructure/audit/AuditProperties.java`, `apps/backend/src/main/resources/application.properties`
- Create: `apps/backend/src/main/resources/db/migration/V<next>__gateway_lines.sql`
- Test: `AuditLineTest`, `AuditServiceTest` (or the ingest's integration test), `AuditExportTest`, the repository's test

**Interfaces:**
- Produces: `AuditLine.EVENTS` = `exchange`, `refusal`, `gateway_request`, `gateway_answer`; `Columns.outcome` null
  for `gateway_request`; the backend's properties `aisolate.gateway.max-request-bytes`
  (`${AISOLATE_GATEWAY_MAX_REQUEST_BYTES:1048576}`) and `aisolate.gateway.max-answer-bytes`
  (`${AISOLATE_GATEWAY_MAX_ANSWER_BYTES:1048576}`), read by the chart's values (Task 17).

- [ ] **Step 1: Write the tests.** `AuditLineTest`, one parameterised test over lines and their verdicts: a sealed
  `gateway_request` without `outcome` is taken, its `outcome` column null; one with an `outcome` is refused (`outcome:
  none on a gateway_request`); a `gateway_answer` with each of the five outcomes is taken and with `dont_know` refused
  (`outcome: answered, upstream_error, cut, aborted or timeout`); an exchange with `upstream_error` refused as today; a
  line with `request` in clear refused (`request: not on a sealed line`); `parts.request` not an object refused. The
  ingest: a request line built from a request of exactly `maxRequestBytes`, sealed, is stored; a line one byte past the
  computed limit is refused (`larger than <n> bytes`). The repository stores both events. `AuditExportTest`: the PDF
  and the XBRL report of a period holding both events leave the gateway lines out (the PDF's `Events` counts the lines
  shown); the JSON export keeps them as stored. Run → FAIL.
- [ ] **Step 2: The migration.** Drop and re-create the two checks of `audit_events` that V1 left unnamed (PostgreSQL
  named them `audit_events_event_check` and `audit_events_outcome_check`; confirm with `\d audit_events` on a test
  database before writing the file): `event IN ('exchange', 'refusal', 'gateway_request', 'gateway_answer')`;
  `outcome` loses `NOT NULL`, with `CHECK ((event = 'gateway_request') = (outcome IS NULL))` and `CHECK (outcome IS
  NULL OR outcome IN ('answered', 'dont_know', 'refused', 'error', 'upstream_error', 'cut', 'aborted', 'timeout'))`.
- [ ] **Step 3: Implement** the events, the outcome rule per event, `request` in the parts a sealed line may not hold in
  clear, the line limit of Decision 18 computed once from the two properties, the outcome filter of `GET
  /v1/audit/events` taking the new outcomes, and the exports' filter.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `feat: the backend keeps a gateway's two lines`.

### Task 5: The controller renders a gateway *(guarantee: credentials and egress)*

**After:** Task 1

**Files:**
- Modify: `C/render/ControllerProperties.java`, `C/render/Renderer.java`, `C/release/Release.java`, `C/reconciler/Releases.java`
- Test: `C/../render/RendererTest.java`, `C/../release/ReleaseTest.java`, `ControllerPropertiesTest`

**Interfaces:**
- Consumes: `AirlockVersionDocument.isGateway()`, `Configuration.gatewayLlmsOf` (Task 1).
- Produces: `record ControllerProperties.Gateway(long maxRequestBytes, long maxAnswerBytes, long auditBufferBytes)`,
  bound from `aisolate.controller.gateway.*` in the settings, 1048576, 1048576 and 268435456 when absent;
  `Release.of(…, boolean backend)`; a gateway's pod env `AISOLATE_GATEWAY_MAX_REQUEST_BYTES`,
  `AISOLATE_GATEWAY_MAX_ANSWER_BYTES`, `AISOLATE_AUDIT_BUFFER_MAX` (bytes, plain numbers), read by Task 6.

- [ ] **Step 1: Write the tests.** `RendererTest`: a gateway's airlock pod gets `AISOLATE_LLM_<i>_*` for its models
  alone, in id order, a Bedrock one's keys from its Secret, and no `AISOLATE_LLM`; its NetworkPolicy's egress names
  those models' hosts and no other model's; it gets the three variables above; its `audit-buffer` emptyDir's size
  limit is `auditBufferBytes × 3 / 2` bytes (`402653184` by default); it has no MCP server and no tool server URL; a
  chat version's objects are byte for byte as before. `ReleaseTest`: a gateway in an install without a backend is held
  back with `AirlockVersion <name>: a gateway needs AIsolate's backend, which keeps its audit lines whole; this install
  has none`, its siblings still served; a gateway whose model is a global one left out (an unmapped host) is told why,
  as a chat version's main model is; a model of the airlock the gateway does not name, with an unmapped host, does not
  hold the gateway back. Run → FAIL.
- [ ] **Step 2: Implement.** `Target.llms()` is `gatewayLlmsOf` for a gateway; `lostMainLlm` walks the ids a version
  needs (its `llm`, or its gateway's models); `checkVersion` checks a gateway's models alone; `Releases` passes
  `settings.auditEnabled()`. If plan D has merged, a gateway's pod gets none of the conversation settings, with a test.
- [ ] **Step 3: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 4: Commit** `feat: the controller runs a gateway with its models alone, and only with a backend`.

### Task 6: The airlock pod knows a gateway *(guarantee: admission)*

**After:** Task 1

**Files:**
- Modify: `A/domain/airlock/AirlockDefinition.java`, `A/domain/airlock/AirlockAdmissionService.java`, `A/domain/airlock/AirlockSummaryDTO.java`
- Modify: `A/infrastructure/config/AirlockProperties.java`, `A/infrastructure/config/ChatConfig.java`, `A/infrastructure/config/LlmCatalog.java`, `apps/airlock/src/main/resources/application.properties`
- Modify: `A/domain/chat/ExchangeTracing.java`
- Modify: `libs/identity/src/main/java/com/reportix/aisolate/identity/IdentityProperties.java`, `libs/identity/src/main/java/com/reportix/aisolate/identity/SecurityConfig.java`
- Test: `AirlockDefinitionTest`, `AirlockAdmissionServiceTest`, `DiscoveryPodIntegrationTest`, `ChatEndpointSecurityTest`, `LlmErrorsConformanceTest` or a new `LlmCatalogTest`, `TracingConfigTest`

**Interfaces:**
- Consumes: Task 1's records.
- Produces: `AirlockDefinition.gateway()` (an `AirlockVersionDocument.Gateway`, null for a chat version; `model()` null
  for a gateway); `AirlockSummaryDTO.Version(String version, String description, String kind, String endpoint,
  List<String> tools, List<String> models)`, `kind` `chat` or `gateway`, `tools` and `models` `NON_NULL`;
  `IdentityProperties.gatewayEndpoint(String space, String airlock, String version)`, the public URL and
  `/v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1`; `AirlockProperties.Gateway(long
  maxRequestBytes, long maxAnswerBytes)` (`aisolate.gateway.max-request-bytes=${AISOLATE_GATEWAY_MAX_REQUEST_BYTES:1048576}`,
  `aisolate.gateway.max-answer-bytes=${AISOLATE_GATEWAY_MAX_ANSWER_BYTES:1048576}`), and
  `aisolate.audit.buffer-max=${AISOLATE_AUDIT_BUFFER_MAX:64MB}`; `LlmCatalog.read(UnaryOperator<String> env, boolean
  mainRequired)`, the pod reading without a main model when it serves a gateway; `ExchangeTracing.gateway(String
  space, String airlock, String version, Observation.CheckedCallable<T, E> body)`, the root observation
  `aisolate.trace.gateway`, which the model-call filter finds as it finds an exchange.

- [ ] **Step 1: Write the tests.** A gateway's definition from its documents; the chat path of a gateway answers 404
  and writes no line; discovery lists a gateway with `kind: gateway`, its OpenAI base URL as `endpoint`, its `models`
  and no `tools`, and a chat version with `kind: chat`, its `tools` and no `models`; a gateway pod reads its catalogue
  without `AISOLATE_LLM` and a chat pod still refuses to start without it; a request without a token to
  `…/openai/v1/models` answers 401 with `{"error":{"message":"…","type":"invalid_request_error","param":null,"code":"invalid_api_key"}}`
  and the `WWW-Authenticate` header, and the chat path's 401 is unchanged; a model call inside
  `aisolate.trace.gateway` is tagged with its airlock and version. Run → FAIL.
- [ ] **Step 2: Implement.** `ChatConfig` reads the catalogue with `mainRequired` false when the pod's one served
  version is a gateway. The 401 entry point chooses OpenAI's body when the request's path contains `/openai/v1/`.
- [ ] **Step 3: Run** `./gradlew :apps:airlock:test :libs:identity:test` → PASS.
- [ ] **Step 4: Commit** `feat: the airlock pod knows a gateway: its definition, its discovery, its 401`.

### Task 7: The two gateway lines, and how the pod writes them *(guarantee: cryptography; what is stored and what leaves in clear)*

**After:** Task 3

**Files:**
- Create: `A/domain/chat/audit/GatewayLine.java`
- Modify: `A/domain/chat/audit/AuditLog.java`, `A/domain/chat/audit/AuditSeal.java` (`digested`)
- Test: `AT/domain/chat/audit/GatewayLineTest.java`, `AuditLogTest`

**Interfaces:**
- Consumes: the `request` part (Task 3).
- Produces, all `@JsonNaming(SnakeCaseStrategy)` with the components in Decision 2's order:
  - `GatewayLine.Model(String id, String name, String provider)`;
    `GatewayLine.AnsweredModel(String id, String name, String provider, Integer inputTokens, Integer outputTokens)`;
  - `enum GatewayLine.Outcome { ANSWERED, UPSTREAM_ERROR, CUT, ABORTED, TIMEOUT }`, written lower case;
  - `GatewayLine.Request(Instant ts, String event, String traceId, String space, String airlock, String version, String
    revision, String user, String client, String assertedBy, Model model, boolean stream, int messageCount, int
    toolCount, long requestBytes, JsonNode request)` with `static Request of(…)` setting `event` to
    `gateway_request`;
  - `GatewayLine.Answer(Instant ts, String event, …the same identifiers…, AnsweredModel model, boolean stream, Outcome
    outcome, int status, int toolCallCount, long answerBytes, long durationMs, JsonNode answer)` with `of(…)`;
  - `static Instant GatewayLine.answerTs(Instant requestTs, Instant end)`: the later of `end` and `requestTs` plus one
    millisecond, truncated to the millisecond (Decision 3);
  - `boolean AuditLog.seals()`; `boolean AuditLog.record(GatewayLine.Request line, SealingKey key)`, true when the
    line is in the buffer; `void AuditLog.record(GatewayLine.Answer line, SealingKey key)`; neither throws;
  - `static ObjectNode AuditSeal.digested(ObjectNode sealedLine)`: Decision 21.

- [ ] **Step 1: Write the tests.** A request line and an answer line, sealed: keys in Decision 2's order, no `request`
  or `answer` readable, each part opens with `SealOpener` to the value given; the stdout copy holds no `n` and no `c`,
  and each part's `sha256` is the SHA-256 of the stored `c`; a line without a key returns false and counts in
  `aisolate.audit.dropped`; a full buffer that does not fail closed returns false; `answerTs` for an end in the same
  millisecond and for a later one; the answer line counts in `aisolate.gateway.requests` with `airlock`, `version`,
  `model` and `outcome`. Run `./gradlew :apps:airlock:test --tests '*GatewayLineTest' --tests '*AuditLogTest'` → FAIL.
- [ ] **Step 2: Implement.** The two `record` methods share `AuditLog`'s sealing and writing; a gateway line is never
  written in clear (`seals()` false: dropped and counted, though admission never lets a request that far).
- [ ] **Step 3: Run** → PASS.
- [ ] **Step 4: Commit** `feat: a gateway's request and answer lines, sealed, digested on stdout`.

### Task 8: What a request may hold *(guarantee: admission)*

**After:** Task 6

**Files:**
- Create: `A/domain/gateway/GatewayRequest.java`, `A/domain/gateway/GatewayRefusal.java`
- Test: `AT/domain/gateway/GatewayRequestTest.java`

**Interfaces:**
- Consumes: `AirlockDefinition.gateway()` (Task 6); the catalogue's providers by model id.
- Produces:
  - `final class GatewayRefusal extends RuntimeException` with `int status()`, `String reason()` (Decision 5),
    `String code()`, `String param()` (null or a path like `messages[2].content[0].type`) and a message for the caller;
  - `record GatewayRequest(ObjectNode body, String modelId, boolean stream, boolean usageAsked, int messageCount, int
    toolCount, long bytes)`;
  - `static GatewayRequest parse(byte[] received, List<String> gatewayModels, UnaryOperator<String> providerOf)`
    throws `GatewayRefusal`, checking in this order: JSON object, UTF-8, no duplicate key (`invalid`); fields and
    shapes (`field`); the model (`model`, 404 `model_not_found`); the provider (`unsupported`);
  - `ObjectNode upstreamBody(String modelName)`: a copy with `model` replaced and, when streamed,
    `stream_options.include_usage` true.

- [ ] **Step 1: Write the tests**, parameterised. Every admitted field, in each shape Decision 12 admits, parses; each
  other top-level field (`n`, `user`, `logprobs`, `audio`, `functions`, an invented one) is 400 `field` naming it; a
  content part of type `image_url`, `input_audio` or `file` is 400 `field` naming its path; a role `function` is 400;
  `refusal: null` on an assistant message parses and a string is 400; `stream_options` without `stream: true` is 400;
  a duplicate key at any depth, an array, a number and bytes that are no UTF-8 are 400 `invalid`; a model not in the
  list is 404 `model_not_found`; each cell of Decision 13 is 400 `unsupported` for its provider and parses for the
  others, a null-valued field counting as absent; `upstreamBody` keeps every other value equal to the received one;
  a body with accents, a right-to-left script and an emoji outside the basic plane parses, `bytes` is the received
  length, and `upstreamBody` writes the same strings back. Run → FAIL.
- [ ] **Step 2: Check Ollama's rows.** Read `openai/openai.go` of Ollama at `v0.17.5` (its request struct is what it
  honours): `name` on a message and a tool's `strict` are refused for `ollama` when the struct has no place for them.
  Write what was found into the test's comment and the plan's "As built".
- [ ] **Step 3: Implement** with a `JsonMapper` that enables `STRICT_DUPLICATE_DETECTION` and
  `USE_BIG_DECIMAL_FOR_FLOATS`, so numbers keep their written form.
- [ ] **Step 4: Run** `./gradlew :apps:airlock:test --tests '*GatewayRequestTest'` → PASS.
- [ ] **Step 5: Commit** `feat: what a gateway request may hold, per provider`.

### Task 9: Admission, identity and the endpoint's refusals *(guarantee: admission, authorization)*

**After:** Task 6, Task 7, Task 8

**Files:**
- Create: `A/application/GatewayController.java`, `A/domain/gateway/GatewayAdmission.java`, `A/domain/gateway/Asker.java`
- Modify: `docker/keycloak/realm-acme.json` (a confidential client `reporting` with a service account, the `aisolate` scope, secret `reporting-secret`, no e-mail), `libs/identity/src/testFixtures/java/com/reportix/aisolate/identity/testing/Tokens.java` (`forClient`)
- Test: `AT/application/GatewayAdmissionIntegrationTest.java`

**Interfaces:**
- Consumes: Tasks 6, 7, 8.
- Produces:
  - `record Asker(String user, String subject, String client, String assertedBy)`: who a line names; `user` the
    e-mail, else the `sub`, else the asserted subject; `subject` the one whose key seals; `assertedBy` the client that
    named the person, null otherwise;
  - `record GatewayAdmission.Admission(AirlockDefinition gateway, Asker caller, Asker person, SealingKey callerKey,
    Instant began)`: `caller` is the token's own identity, which refusals name (Decision 4), `person` who the two
    lines name (the caller unless asserted);
  - `Admission GatewayAdmission.admit(String space, String airlock, String version, Jwt token, String onBehalfOf)`,
    Decision 6's steps up to the header and the airlock's admission, throwing `AuditUnavailableException` (503),
    `AirlockNotFoundException` (404) or, after writing its refusal line, `GatewayRefusal`;
  - `void GatewayAdmission.refuse(Admission admission, GatewayRefusal refusal)`: the refusal line
    (`AuditEvent.refusal` with the caller's identity and no question, sealed with `callerKey`), then rethrows;
  - `SealingKey GatewayAdmission.personKey(Admission admission)`: the person's key, taken once the body passed;
    `AuditUnavailableException` when the pod fails closed and cannot have it;
  - `static String Tokens.forClient(String issuer, String clientId, String secret)` (client credentials);
  - the controller's two mappings; Decision 16's error bodies; `CallerChannel` comes in Task 10.

- [ ] **Step 1: Write the tests** (Keycloak, `AuditBackendStub`, OpenAI's Java client built with
  `OpenAiSetup.setupSyncClient(baseUrl, token, …, maxRetries 0, …, Map.of("AIsolate-On-Behalf-Of", sub) when
  asserting, …)`). `client.models().list()` as a person returns the gateway's models in order (Decision 22) and writes
  no line; a person whose roles the airlock does not list gets 403 (`PermissionDeniedException`), a refusal line
  `role` sealed for them; the header beside a person's token is 400 `on_behalf_of_person`; from a client not in
  `onBehalfOf` 403 `on_behalf_of_unlisted`; a header of 256 characters or with a space 400 `on_behalf_of_invalid`;
  `reporting` without the header is refused 403 `client` when `access.clients` lacks it and answered when it lists
  it; `reporting` with the header is answered; for completions: a body past `maxRequestBytes` is 413 `size`, by its
  `Content-Length` and, chunked, by the bounded read, the body not read past the limit plus one byte; an unknown model
  404 `model_not_found` with a line `model`; an unknown field 400 `field`; every refusal line holds no question and no
  field name; a full buffer is 503 with no line; the key endpoint refusing (503) or limiting (429) is 503 `audit
  unavailable`, the model never reached; a pod without an ingest is 503; a chat version's OpenAI path is 404
  `not_found`. Run → FAIL.
- [ ] **Step 2: Implement** in Decision 6's order. The body is read from the request's stream, never through
  `@RequestBody`. The controller catches its own refusals and writes Decision 16's bodies; the airlock's
  `GlobalExceptionHandler` keeps its problem documents for the chat path.
- [ ] **Step 3: Run** `./gradlew :apps:airlock:test` → PASS.
- [ ] **Step 4: Commit** `feat: who may ask a gateway, the opt-in header, and the refusals`.

### Task 10: The call and its two lines; forwarding, plain *(guarantee: what leaves in clear; the order of the audit)*

**After:** Task 7, Task 9

**Files:**
- Create: `A/domain/gateway/{GatewayService,ModelRoute,GatewayCall,AnswerRelay,RelayedAnswer,CallerChannel,AnswerAssembly,Ending}.java`
- Create: `A/application/ServletCallerChannel.java`, `A/infrastructure/gateway/{GatewayConfig,OpenAiForward,ModelObservation}.java`
- Create: `AT/support/OpenAiStub.java`, `AT/application/GatewayForwardIntegrationTest.java`, `AT/domain/gateway/AnswerAssemblyTest.java`
- Modify: `AT/ArchitectureTest.java`

**Interfaces:**
- Consumes: `GatewayRequest`, `Asker`, `GatewayLine`, `AuditLog.record` (Tasks 7 to 9); `LlmCatalog.Entry`.
- Produces:
  - `interface ModelRoute { Ending call(GatewayCall call, AnswerRelay relay); }`, which never throws for the model
    server's failure;
  - `record GatewayCall(GatewayRequest request, String modelName, Instant deadline, Duration readTimeout)`;
  - `interface AnswerRelay { void answer(ObjectNode completion); boolean open(); boolean chunk(ObjectNode chunk, String
    data); void done(); void reject(int status, ObjectNode error); }` (`open`, `chunk` and `done` are Task 11's to
    use; `chunk` returns false to stop: the caller left, or the answer passed its limit);
  - `record Ending(GatewayLine.Outcome outcome, int status)`;
  - `interface CallerChannel { boolean json(int status, byte[] body); boolean openStream(); boolean event(String
    data); }`, false once the caller is gone;
  - `final class AnswerAssembly`: `add(ObjectNode chunk)`, `set(ObjectNode completionMessage)`, `long sizeWith(ObjectNode
    chunk)`, `ObjectNode message()` (null when nothing was delivered), `long size()`, `int toolCalls()`, `Integer
    inputTokens()`, `Integer outputTokens()`;
  - `GatewayService.complete(GatewayAdmission.Admission admission, SealingKey personKey, GatewayRequest request,
    CallerChannel caller)`: the request line, kept or 503 (Decision 10); the route through a `RelayedAnswer`; the
    answer line;
  - `GatewayConfig`: one `ModelRoute` per model of the gateway, by provider; the model read timeout as `ChatConfig`
    reads it; the deadline from `aisolate.exchange.max-duration`;
  - `OpenAiForward(LlmCatalog.Entry entry, String chatCompletionsUrl, HttpClient http, ModelObservation spans)`: a JDK
    client with a 5-second connect timeout and `ProxySelector.getDefault()`, the request timeout the read timeout;
    URL `<url>/chat/completions` for `openai` and `<url>/v1/chat/completions` for `ollama`; headers `Content-Type`,
    `Accept` and, for an `openai` model with a key, `Authorization: Bearer <key>`, nothing else;
  - `ModelObservation.call(LlmCatalog.Entry entry, GatewayCall call, Supplier<Ending> body, AnswerAssembly answer)`:
    Decision 25's chat observation, its prompt holding no message.

- [ ] **Step 1: Write the tests.** `AnswerAssemblyTest`: `size()` equals the UTF-8 length of the canonical JSON of
  `message()` for messages with escapes, non-ASCII text and tool calls, and `sizeWith` predicts the next `size()`.
  `GatewayForwardIntegrationTest`, with `OpenAiStub` standing for an `openai` and an `ollama` server: OpenAI's client's
  `chat().completions().create(…)` answers through each, `model` sent upstream as the catalogue's name; every admitted
  field reaches the stub with its value; the stub saw neither the caller's `Authorization` nor
  `AIsolate-On-Behalf-Of`, saw the catalogue's key for `openai` and no `Authorization` for `ollama`, each on its
  `OpenAiForward` URL; at the moment the stub received the request, the request line was in the buffer or already at
  `AuditBackendStub`; the two lines share the trace id, the request line opens to the request as received and the
  answer line to the assistant's message, `outcome` `answered`, `status` 200, the token counts the stub's; a tool round
  trip by the client (`toParam()` of the first answer, then a tool message) is two pairs of lines; a body with an emoji
  outside the basic plane reaches the stub and the line as sent; the stub's 400 with an OpenAI error body reaches the
  client as 400 with that message, the line `upstream_error`, `status` 400, the log naming the status alone; its 401
  is 502 `credentials_refused` and its body is not relayed; its 500 is 502; no server listening is 502
  `upstream_error`; no answer within the read timeout is 504 and `timeout`; a plain answer whose message passes
  `maxAnswerBytes` is 502 `answer_too_large` and `cut`; a request line the buffer did not keep, failing closed, is 503
  and the stub received nothing; `gen_ai.client.token.usage` counted with the airlock and version tags; the span holds
  counts and no text. `ArchitectureTest`: `..airlock.domain.gateway..` and `..airlock.infrastructure.gateway..` depend
  on nothing in `org.springframework.security..`: the caller's token cannot reach a route. Run → FAIL.
- [ ] **Step 2: Implement the plain path.** Until Task 11, `OpenAiForward` answers a streamed request with
  `relay.reject(501, …)`; Task 11 replaces it, and no test pins the placeholder.
- [ ] **Step 3: Run** `./gradlew :apps:airlock:test` → PASS.
- [ ] **Step 4: Commit** `feat: a gateway forwards to openai and ollama models, between its two lines`.

### Task 11: Streaming, for `openai` and `ollama` *(guarantee: what is stored)*

**After:** Task 10

**Files:**
- Modify: `A/infrastructure/gateway/OpenAiForward.java`, `A/domain/gateway/RelayedAnswer.java`, `A/application/ServletCallerChannel.java`, `AT/support/OpenAiStub.java`
- Create: `A/infrastructure/gateway/Watchdog.java`, `AT/application/GatewayStreamIntegrationTest.java`

**Interfaces:**
- Consumes: Task 10's interfaces.
- Produces: `Watchdog(Duration idle, Instant deadline, Runnable stop)` with `touch()` and `boolean fired()`: it closes
  the upstream body after `idle` without a line, or at the deadline. The SSE writer: `Content-Type:
  text/event-stream;charset=UTF-8`, `Cache-Control: no-cache`, `X-Accel-Buffering: no`, one `data: <payload>\n\n`
  per chunk, flushed.

- [ ] **Step 1: Write the tests**, with OpenAI's client's `createStreaming`: the chunks arrive in order and end with
  `[DONE]`; the upstream request always asked `include_usage`, and the usage chunk reached the client only when it
  asked; the answer line's `answer` is the assembled message; two tool calls interleaved by index are assembled whole,
  `tool_call_count` 2; the client closing after the first chunk closes the upstream connection (the stub sees it), the
  line `aborted` with the first chunk's text; a stub silent past the read timeout gives an error chunk and `timeout`;
  a stub slower than the exchange's maximum duration, the same; the chunk that would pass `maxAnswerBytes` is not
  sent, an error chunk `answer_too_large` follows, no `[DONE]`, the line `cut` with what was sent, its `answer_bytes`
  at most the limit; an upstream error status before the stream is a JSON error, not a stream; a connection broken
  mid-stream gives an error chunk and `upstream_error`; a `data: {"error": …}` chunk is relayed and the line says
  `upstream_error`. Run → FAIL.
- [ ] **Step 2: Implement.** The stream opens to the caller only once the upstream answered 200 with its headers.
- [ ] **Step 3: Run** `./gradlew :apps:airlock:test` → PASS.
- [ ] **Step 4: Commit** `feat: a gateway relays streamed answers, cut, aborted or timed out as recorded`.

### Task 12: Bedrock models through a gateway *(guarantee: credentials; what leaves in clear)*

**After:** Task 10, Task 11

**Files:**
- Create: `A/infrastructure/gateway/{ConverseTranslation,BedrockRoute,JsonDocuments}.java`
- Modify: `A/infrastructure/config/BedrockClient.java`, `apps/airlock/build.gradle.kts`, `apps/airlock/gradle.lockfile`, `AT/support/ConverseStub.java`
- Create: `AT/infrastructure/gateway/ConverseTranslationTest.java`, `AT/application/GatewayBedrockIntegrationTest.java`

**Interfaces:**
- Consumes: Tasks 10 and 11; `BedrockChat.closedSchema` and its error-code sets (package-private: move them where both
  can reach them, or widen to the package `infrastructure`'s needs, keeping one copy).
- Produces:
  - `static BedrockRuntimeAsyncClient BedrockClient.runtimeAsync(URI endpoint, Region region, AwsCredentialsProvider
    credentials, Duration readTimeout, ProxySelector proxies)`: the SDK's Netty client, 5-second connect, the read
    timeout, the proxy as `runtime` reads it, no retry, the same interceptor that keeps the service's words out of the
    exception's message;
  - `ConverseTranslation.request(GatewayRequest request, String modelId)` to `ConverseRequest` and
    `streamRequest(…)` to `ConverseStreamRequest`; `completion(ConverseResponse response, String gatewayModelId,
    String id)` to a `chat.completion`; a stream mapper from Converse's events to `chat.completion.chunk`s (Decision
    14), with the usage chunk from the `metadata` event;
  - `BedrockRoute(LlmCatalog.Entry entry, BedrockRuntimeClient sync, BedrockRuntimeAsyncClient async, ModelObservation
    spans)`: plain through `converse`, streamed through `converseStream` feeding a queue the request's thread drains
    with the read timeout, the future cancelled when the caller leaves or a limit fires;
  - `JsonDocuments.toDocument(JsonNode)` and `toJson(Document)`.

- [ ] **Step 1: Lift the exclusion.** Measure `apps/airlock/build/libs/airlock.jar` before, drop the
  `netty-nio-client` exclusion with a comment saying ConverseStream needs it, `./gradlew :apps:airlock:dependencies
  --write-locks`, measure after. The two sizes go into the commit message and "As built".
- [ ] **Step 2: Write `ConverseTranslationTest`**, parameterised over Decision 14's rows and Decision 13's Bedrock
  refusals not caught by `GatewayRequest`: system and developer messages as system blocks; a tool round trip as
  `toolUse` and one user message holding both `toolResult`s of two consecutive tool messages; `stop: "x"` as `["x"]`;
  `max_completion_tokens` as `maxTokens`; a `json_schema` as `outputConfig` with `closedSchema`'s bytes; each
  `tool_choice`; an answer of text, of a tool use beside Nova's reasoning text block (reasoning dropped), each stop
  reason, the usage; a stream of text deltas, of two tool uses with partial input deltas, of a reasoning delta
  (dropped). Run → FAIL.
- [ ] **Step 3: Write `GatewayBedrockIntegrationTest`** with `ConverseStub`, which learns to answer ConverseStream with
  `software.amazon.eventstream.Message` frames: OpenAI's client gets a plain answer, a streamed one and a tool round
  trip; the stub saw a SigV4 `Authorization` with the catalogue's access key id and never the caller's token; the
  stub's `UnrecognizedClientException` is 502 `credentials_refused` and `AccessDeniedException` 502; its
  `ValidationException` is 400 with the service's message for the caller and the status alone in the log; a schema the
  model refuses (`outputConfig`) is that 400, the stub receiving one request, no fall back; its `ThrottlingException`
  is 429 relayed; the client leaving mid-stream cancels the call and the line says `aborted` with what was delivered;
  a stalled stream is 504 or an error chunk and `timeout`. Run → FAIL.
- [ ] **Step 4: Implement**, then run `./gradlew :apps:airlock:test` → PASS.
- [ ] **Step 5: Commit** `feat: a gateway translates to Bedrock's Converse, plain and streamed`.

### Task 13: Gateways in the backend: the form, the API, the deploy and the builders *(guarantee: admission)*

**After:** Task 1, Task 6

**Files:**
- Modify: `B/domain/airlock/VersionFormDTO.java`, `B/domain/airlock/Documents.java`, `B/domain/airlock/AirlockService.java`, `B/domain/airlock/AirlockVersion.java`, `B/domain/builder/Effective.java`, `B/domain/builder/BuildRules.java`, `B/domain/deploy/DocumentForms.java`, `B/domain/deploy/DeployService.java`
- Test: `VersionFormDTOTest`, `AirlockServiceTest` or `AirlockControllerIntegrationTest`, `DeployServiceTest`, `BuildRulesTest`

**Interfaces:**
- Consumes: `AirlockVersionDocument.Gateway` (Task 1), `IdentityProperties.gatewayEndpoint` (Task 6).
- Produces: `VersionFormDTO.Gateway(List<String> models, List<String> onBehalfOf)` as the form's last component,
  `gateway: {models, on_behalf_of}` on the wire, null for a chat version (every positional constructor call passes
  null for a chat version); `AirlockVersion.gatewayModels` (`List<MainLlm>`, each with where it is defined; null for a
  chat version), `mainLlm` null for a gateway, `endpoint` the OpenAI base URL.

- [ ] **Step 1: Write the tests.** The form: a gateway with `llm`, `prompt`, `tools` or a handler is refused, one
  line each (`llm: a gateway names no model that answers; it offers gateway.models`, and likewise `prompt`, `tools`,
  `context_preparators`, `memory_handlers`, `verifiers`); no model is refused (`gateway.models: name at least one model
  of the catalogue`); a model of no level is refused (`gateway.models: no model named <id> in this airlock's space or
  globally`); an `on_behalf_of` entry is checked by `Names.clientProblems`; `withDefaultPrompt()` leaves a gateway
  without a prompt. Created through the API, a gateway's document has the `gateway` block, no `llm`, no `prompt`, no
  `preLLM`, no `postLLM` and no tools; it reads back as the form it was saved as; a save of the airlock or the space
  that would take away a model a gateway names is refused with the existing words (`llms: … would have no model
  <id>; …`). A deploy whose AirlockVersion holds `spec.gateway` is refused (`spec.gateway: a gateway takes no code;
  create it in the AIsolate UI or through the API`); a deploy onto a stored gateway is refused (`version: <label> is
  a gateway, which takes no code`). Opening a gateway for building is refused (`opened: a gateway cannot be opened for
  building`). Run → FAIL.
- [ ] **Step 2: Implement.** `unresolved` checks each gateway model as it checks the main model, so `lostBy` covers
  gateways with no change of its own.
- [ ] **Step 3: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 4: Commit** `feat: gateways in the backend: the version form, the deploy and the builders`.

### Task 14: The AIsolate UI and the sample chat *(mechanical: Sonnet 5.5)*

**After:** Task 4, Task 6, Task 13

**Files:**
- Modify: `apps/frontend/src/lib/{types,version,audit}.ts`, `apps/frontend/src/app/(app)/spaces/[space]/airlocks/[id]/versions/new/page.tsx`, `apps/frontend/src/app/(app)/spaces/[space]/airlocks/[id]/versions/[version]/layout.tsx` and `details/page.tsx`, `apps/frontend/src/components/{AuditTable,AuditEvent}.tsx`, `apps/frontend/src/app/(app)/audit/[id]/page.tsx`
- Create: `apps/frontend/src/components/GatewayForm.tsx`
- Modify: `apps/chat/src/lib/api.ts`, `apps/chat/src/components/{AirlockPicker,VersionPicker}.tsx`
- Test: the matching `__tests__` files (vitest)

**Interfaces:**
- Consumes: the form's `gateway` and `gateway_models`, discovery's `kind` (Tasks 6, 13); the audit lines (Task 4).

- [ ] **Step 1: Write the tests**, then implement each:
  - The new-version page offers **Chat version** and **Gateway**; a gateway's form holds the models, as checkboxes from
    the airlock's catalogue (`catalogOf`), each with its provider, and the clients that may name the person, one per
    line; the backend's refusals show under their fields.
  - A gateway's version page shows its OpenAI base URL with a copy button, its models with provider and level, and its
    clients; no Graph and no Tools tab; its details form edits the models and the clients.
  - The Audit list shows a gateway line as **Request** or **Answer** with the model's id; outcomes read **Answered**,
    **Model server error**, **Cut at the answer limit**, **Caller left**, **Timed out**; the new reasons read
    **On-behalf-of client not listed**, **On-behalf-of header beside a person's token**, **Invalid on-behalf-of
    subject**, **Malformed request**, **Field not allowed**, **Field the model cannot honour**, **Unknown model**,
    **Request too large**.
  - A gateway line's page shows its readable part (`asserted_by` as **Asserted by**), the sealed sentence, and its
    pair, found by its trace id; a request line without an answer line says **No answer recorded**.
  - The sample chat leaves out every version whose `kind` is `gateway`, and an airlock left with none; a version
    without `kind` is a chat version.
- [ ] **Step 2: Run** `npm run lint && npm run format && npm test && npm run build` → PASS.
- [ ] **Step 3: Commit** `feat: the AIsolate UI creates and shows gateways; the sample chat leaves them out`.

### Task 15: The live tests and the end-to-end script

**After:** Task 10, Task 11, Task 12

**Files:**
- Create: `AT/infrastructure/gateway/GatewayLiveTest.java`, `scripts/e2e-gateway.py`
- Modify: `apps/airlock/build.gradle.kts` (the variable as an input, as `AISOLATE_BEDROCK_LIVE` is)

**Interfaces:**
- Consumes: the whole gateway.

- [ ] **Step 1: `GatewayLiveTest`**, `@EnabledIfEnvironmentVariable(named = "AISOLATE_GATEWAY_LIVE", matches = ".+")`.
  The variable holds comma-separated `<provider>=<url>|<model>` (for `bedrock` the runtime endpoint);
  `AISOLATE_GATEWAY_LIVE_OPENAI_KEY` is an `openai` model's key, none without it; `AWS_PROFILE` names the profile whose
  keys a `bedrock` model uses (`default`). An in-process gateway of those models, Keycloak for the person's token,
  `AuditBackendStub` and `SealOpener`; for each model, OpenAI's Java client asks a plain question, a streamed one and a
  tool round trip; each prints `gateway-live <provider> <model> <case> passed` or `failed:` and why; each request's two
  lines open to what passed. Without the variable it is skipped; it never runs in CI.
- [ ] **Step 2: `scripts/e2e-gateway.py`**, one `PASS`/`FAIL` line a step as `scripts/e2e-builders.sh` prints them,
  the first `FAIL` printing its output and exiting 1. Run with `uv run --no-project --with openai==<v> --with
  httpx==<v> scripts/e2e-gateway.py …`, each `<v>` the newest release at least two weeks old, written in the header.
  Its options mirror `e2e-builders.sh` (`--api`, `--airlocks`, the two token URLs, and per provider a model's URL and
  name, its key from a file, AWS keys from the environment) and it takes its people from the environment (an admin, a
  developer, an auditor, a user the airlock admits, the machine client `reporting` and its secret). It creates its own
  space, an airlock with the three models, and a gateway naming them with `onBehalfOf: [reporting]`; waits until
  discovery lists it with `kind: gateway`; then for each provider, with OpenAI's Python client and the user's token:
  the model list, a plain answer, a streamed one, a tool round trip; one request as `reporting` naming the user's
  subject; one request past `maxRequestBytes` (413). Last, as the auditor: every request has a `gateway_request` and a
  `gateway_answer` with one trace id, the request line's id below the answer line's, both `sealed` under the person's
  key id, neither body holding the run's marker text; the asserted request's lines name the subject as `user` and
  `reporting` as `asserted_by`; the 413 left one refusal and no request line. It leaves its space behind and says so.
- [ ] **Step 3: Check** `uv run --no-project ruff check scripts/e2e-gateway.py` (or `python -m py_compile` where ruff
  is absent) → clean; `./gradlew :apps:airlock:test` without the variable → the live test skipped.
- [ ] **Step 4: Commit** `test: the gateway's live tests and its end-to-end path, both opt-in`.

### Task 16: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 4, Task 5, Task 9, Task 10, Task 11, Task 12, Task 13, Task 14

**Files:**
- Modify: `docs/concepts.md`, `docs/documents.md`, `docs/api.md`, `docs/integrate.md`, `docs/security.md`, `docs/audit.md`, `docs/configuration.md`, `docs/observability.md`, `docs/compliance.md`, `docs/bedrock.md`, `docs/architecture.md`, `CONTRIBUTING.md`

- [ ] **Step 1: Write**, each page in its own voice, from this plan's Global Constraints and Decisions:
  - `concepts.md`: the gateway beside the airlock; what it does and what it does not (design section 13).
  - `documents.md`: the `gateway` block, its rules, an example.
  - `api.md`: the two paths, the fields (Decision 12), the per-provider refusals (Decision 13), streaming, the model
    list, the header, the errors (Decision 16); discovery's `kind`, `endpoint` and `models`; the form's `gateway`.
  - `integrate.md`: pointing a system that speaks OpenAI's API at a gateway (base URL, the person's token as the key,
    the header for a system that keeps a fixed key), with a short client example; that an OpenAI client retries a 503
    by default.
  - `security.md`: what a gateway promises and what it does not; the asserted identity is as good as the system that
    asserts it; the two lines and the refusals; the residual risks of design section 13; the stdout digest.
  - `audit.md`: the two events, their fields and order (Decisions 1 to 3), "no answer recorded", the refusal reasons,
    the backend's line limit (Decision 18), reports.
  - `configuration.md`: the three settings, the pod's variables, the backend's two.
  - `observability.md`: `aisolate.trace.gateway`, `aisolate_gateway_requests_total`, the token meter.
  - `compliance.md`: gateway lines in the record; not in the PDF and XBRL reports yet.
  - `bedrock.md`: a Bedrock model through a gateway: the mapping and its refusals (Decisions 13 and 14), no fall back
    to words.
  - `architecture.md`: the gateway's pod among the components.
  - `CONTRIBUTING.md`: **gateway** in the vocabulary (a version that answers OpenAI's chat completions for systems that
    are not airlocks).
- [ ] **Step 2: Check** every link resolves and no page names a customer; `npm run format` if the docs are covered.
- [ ] **Step 3: Commit** `docs: the model gateway`.

### Task 17: The chart, in its own merge request *(mechanical: Sonnet 5.5)*

**After:** Task 4, Task 5

**Files** (in `aisolate/charts/aisolate`):
- Modify: `chart/values.yaml` (`platform.gateway.maxRequestBytes: 1048576`, `maxAnswerBytes: 1048576`, `auditBufferBytes: 268435456`, each with its `## @param` line), the controller's settings annotation (`aisolate.controller.gateway.{maxRequestBytes,maxAnswerBytes,auditBufferBytes}`), `chart/templates/platform/backend/deployment.yaml` (`AISOLATE_GATEWAY_MAX_REQUEST_BYTES`, `AISOLATE_GATEWAY_MAX_ANSWER_BYTES`), `values.schema.json` as the chart generates it, `tests/chart/expected-results/*`, its README's parameters

- [ ] **Step 1: Find the clone free.** The chart's one checkout is `/home/federico/reportix/aisolate/charts/aisolate`;
  if another line holds it on a branch of its own, ask Federico Cavalieri before anything else (a clone only on his
  word). Branch `feat/model-gateway` from its `origin/main`.
- [ ] **Step 2: Write the values and the templates**, each bound refused at render as `newPerMinute` is: whole numbers
  from 1 to 2147483647 for the two limits, from 1048576 to 2147483647 for the buffer. `chart/crds/` is not edited: the
  `gateway` field arrives with `scripts/pin-release.sh` at the next release.
- [ ] **Step 3: Run the chart's tests** (its `CONTRIBUTING.md` names them) and regenerate the expected renders → PASS.
- [ ] **Step 4: Commit** `feat(chart): the gateway's limits for the controller and the backend`, signed off.

### Task 18: The version, the suites, the merge requests and the end-to-end path

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12, Task 13, Task 14, Task 15, Task 16, Task 17

- [ ] **Step 1: Bring `origin/main` in** and bump `version=` in `gradle.properties` to the next patch above
  `origin/main`'s. Check it again just before pushing: other plans merge too.
- [ ] **Step 2: Run every suite.** `./gradlew spotlessCheck check` (Docker up, uv on the PATH) and `npm run lint &&
  npm run format && npm test && npm run build` → all pass. Paste the summary lines into the merge request.
- [ ] **Step 3: The live tests**, as agreed at approval, on x570e:
  `AISOLATE_GATEWAY_LIVE='ollama=http://localhost:11434|granite4.1:8b,openai=http://localhost:11434/v1|granite4.1:8b,bedrock=https://bedrock-runtime.eu-central-1.amazonaws.com|openai.gpt-oss-20b-1:0'
  ./gradlew :apps:airlock:test --tests '*GatewayLiveTest'`, or the models agreed. Paste the `gateway-live` lines into
  the merge request. A case that fails is reported as it failed, never retried into a pass. If no profile reaches
  Bedrock, the Bedrock cases are recorded as not run, for Federico Cavalieri to run on a machine that has one.
- [ ] **Step 4: Check the text.** `git log origin/main..HEAD` and `git diff origin/main --stat` hold no customer
  name, no profiles-only Region code and no forbidden word; every commit is signed off.
- [ ] **Step 5: Open the merge requests.** First `glab mr list -R aisolate/aisolate`: one live pipeline in the
  repository. Push `feat/model-gateway` and open its merge request from this clone; open the chart's from its clone.
  The description names the guarantees it touches (admission, cryptography, what is stored, what leaves in clear),
  Decisions 3, 4, 10 and 18 as approved, the chart's merge request, that the CRD reaches the chart with the next
  release's pin, and the paragraph for the release notes.
- [ ] **Step 6: The end-to-end path** against the install agreed at approval, built from this branch and the chart's
  branch: `uv run --no-project --with openai==<v> --with httpx==<v> scripts/e2e-gateway.py …` → every line `PASS`.
  Paste them into the merge request.
- [ ] **Step 7: Wait** for the pipelines, fix what fails, and for Federico Cavalieri to ask for the merge. Merge
  requests merge one at a time in ascending order.
- [ ] **Step 8: Close.** Add a section "As built" to this plan. `cm progress` ticks each task. End with `cm handoff
  done --outcome "…"`, naming both merge requests' full URLs and what the next plans find: the OpenAI paths and where
  plan J adds a chat version's branch (`GatewayController`, Decision 17); that the integrations' discovery now lists
  gateway versions, which plan J's repair must leave out or handle; that plan C's openings must read the `request`
  part, if Task 3 Step 4 could not; whether the Bedrock live cases ran.

---

## Coverage of the design

Section 1 and 2: the whole plan. Section 3: Decisions 1 to 5 of the design run through Tasks 1, 4, 7, 8, 9, 10.
Section 4: Tasks 9 and 10. Section 5: Tasks 1, 2, 5, 6, 13. Section 6: Tasks 8, 9, 10, 11 (6.1 Task 8; 6.2 Task 11;
6.3 Task 9). Section 7: Task 9. Section 8: Tasks 10, 11, 12. Section 9: Tasks 5, 6, 9, 10, 11, 17. Section 10: Tasks 6,
9, 10, 11, 12. Section 11: Tasks 3, 4, 7, 10, 11 (11.2 Task 9; 11.4 Tasks 4, 5, 7, 17). Section 12: discovery Task 6,
the UI Task 14, metrics and spans Tasks 6, 7, 10, reports Task 4. Section 13: Task 16. Section 14: each task's tests;
live and end to end Tasks 15 and 18. Section 15: Tasks 1, 5, 6, 17. Section 16: Task 16.

## Models

The plan was written on Opus 5.5. Implementers run on Opus 5.5, Tasks 14, 16 and 17 (marked mechanical) on Sonnet 5.5;
every reviewer on Opus 5.5; nothing on Haiku. A refused or rate-limited model is waited for and retried, never
replaced.

## As built

**Task 8, Ollama's rows** (read 2026-12-04 at tag `v0.17.5`: `openai/openai.go`, `middleware/openai.go`, `api/types.go`,
`template/template.go`, `server/prompt.go`). `ChatMiddleware` binds the body into `openai.ChatCompletionRequest` with
Go's decoder, which drops what the struct has no field for, and `FromChatRequest` converts it to the `api.ChatRequest`
the model is asked with. `ChatCompletionRequest` has no `max_completion_tokens` and no `tool_choice`, as measured. Its
`Tools` are `[]api.Tool`, whose `api.ToolFunction` holds `name`, `description` and `parameters` alone: a tool's `strict:
true` is refused for `ollama` (`false`, OpenAI's default, asks for nothing). `openai.Message` holds `role`, `content`,
`reasoning`, `tool_calls`, `name` and `tool_call_id`, but `FromChatRequest` reads `name` only on a `tool` message, as
its tool's name, and `api.Message` (`role`, `content`, `thinking`, `images`, `tool_calls`, `tool_name`, `tool_call_id`)
has no place for it: `name` on a system, developer, user or assistant message is refused for `ollama`. `JsonSchema`
holds `schema` alone, so `response_format.json_schema`'s `name`, `description` and `strict` do not reach the model. By
the controller's ruling, `description`, guidance to the model that Ollama never passes on, is refused for `ollama` (400
`unsupported`, param `response_format.json_schema.description`; a null one passes); `name` (OpenAI's format requires it,
and it changes no output) and `strict` (Ollama constrains decoding to the schema, so a strict schema holds) are
admitted. `FromChatRequest` makes each text part an `api.Message{Role, Content}` of its own (`openai.go:477`), and
`collate` (`template.go:366`) merges consecutive messages of one role back into one, joined with a blank line, tool
messages excepted; the tool call's id and name are set on a tool message's string form alone (`openai.go:464`,
`:502-510`). So (ruling T8-d) a `tool` message whose content is parts is refused for `ollama` (400 `unsupported`, param
`messages[i].content`): its parts would reach the model as several tool results with no id. A tool message with string
content, and the parts form for `openai` and `bedrock`, stay admitted. Ollama passes a `developer` role on unmapped, and
only `system` is collated (`template.go:361`), kept on truncation (`server/prompt.go:39`) or read by older templates
(`template.go:306-323`): (ruling T8-e) a `developer` message is refused for `ollama` (400 `unsupported`, param
`messages[i].role`), admitted for `openai` and `bedrock`. For `bedrock` (ruling T8-f), a request whose messages hold
tool calls or tool results while `tools` is absent, null or empty is refused (400 `unsupported`, param `tools`):
Converse refuses `toolUse` and `toolResult` blocks without a `toolConfig`, and the gateway invents none. `tools: []`
without tool calls or results stays admitted (Task 12's translation sends no `toolConfig` for it, pinned by
`ConverseTranslationTest`). Ollama's `openai.ToolCall` writes
`index` on each tool call of an answer (no `omitempty`), and OpenAI's Java client's `toParam()` writes it back (measured
with openai-java 4.101.0), as it writes back an answer's `refusal`, `audio` and `function_call` when they are null.
Decision 12 as built therefore also admits, on an assistant message, `index` (an integer) on each tool call and `audio`
and `function_call` as null only, like `refusal`: a tool round trip through OpenAI's own client works with every
provider (Review Focus 1). `index` goes on as received to `openai` and `ollama`. For `bedrock`, Task 12's translation
gives `index`, and the null `refusal`, `audio` and `function_call`, no place in Converse, and keeps the `toolUse` blocks
in the order of `tool_calls`, so dropping `index` there loses nothing (`ConverseTranslationTest`). `GatewayRequestTest` pins the client's own output: answers as Ollama, OpenAI and a
server writing those nulls send them, read by the client, written back with `toParam()` and serialised as the client
sends a request, are admitted for each provider.

**Task 12, Bedrock through a gateway** (2026-12-04).
- *The jar.* Lifting the `netty-nio-client` exclusion took `apps/airlock/build/libs/airlock.jar` from 161,421,802 bytes
  (208 libraries) to 161,770,043 bytes (212): 348,241 bytes more, 0.22 %. The four new libraries are
  `netty-nio-client` 2.55.14 and Netty 4.2.20's `netty-codec`, `netty-codec-marshalling` and `netty-codec-protobuf`,
  the last two pulled in by the first through `netty-codec`. `eventstream` 1.0.1 was already there.
- *ConverseStream over HTTP/1.1 needs `ProtocolNegotiation.ASSUME_PROTOCOL`.* The service's client defaults are HTTP/2
  negotiated by ALPN, for its bidirectional stream. `BedrockClient.runtimeAsync` pins HTTP/1.1, and the SDK cannot
  negotiate HTTP/1.1 by ALPN. Left to the default negotiation, every TLS connection closed before its request: measured
  live against `bedrock-runtime.eu-central-1.amazonaws.com` on 2026-12-04 (`StacklessClosedChannelException`), and
  reproduced against a local TLS server. A plain-HTTP stub cannot show it. With `ASSUME_PROTOCOL`, a second live run
  streamed `eu.amazon.nova-micro-v1:0` through `runtimeAsync`: `messageStart`, four `contentBlockDelta`,
  `contentBlockStop`, `messageStop`, `metadata`, with no `contentBlockStart` for text. `BedrockClientTest` pins the
  setting with an HTTPS endpoint on 127.0.0.1, whose certificate keytool makes at test time.
- *What Converse refuses* (the same live run): `toolUse` and `toolResult` blocks without a `toolConfig` give 400
  `ValidationException`, "The toolConfig field must be defined when using toolUse and toolResult content blocks". This
  confirms ruling T8-f.
- *A dropped connection reads as the stream's end.* The SDK's Netty client completes the event stream normally when
  the connection drops mid-stream. So `BedrockRoute` relays `[DONE]` only after a `messageStop` event. A stream that
  ends without one is an error chunk `upstream_error` and the line's `upstream_error`. The test that drops the
  connection fails without this check.
- *Checked before any line* (`GatewayRequest.checkBedrock`, rows in `GatewayRequestTest`):
  - ruling T8-g: `tool_choice` `required` or a named function while `tools` is absent or empty gives 400 `unsupported`,
    param `tool_choice`; `auto` without tools stays admitted, with no `toolConfig`;
  - a tool call's `arguments` that are no JSON object (with each key once) give 400 `field`, param
    `messages[i].tool_calls[j].function.arguments`. This is Decision 14's refusal, made here so that the request is
    turned away with a refusal line rather than after its request line;
  - a `max_tokens` or `max_completion_tokens` past 32 bits gives 400 `unsupported`, since Converse's `maxTokens` is an
    integer of 32 bits.

  Nothing else of Decision 13 reaches the translation.
- *The translation's own choices* (`ConverseTranslation`, `ConverseTranslationTest`):
  - each of a message's text parts is a text block of its own (the final review's A-M2: joined, `Hello` and `world`
    reached the model as `Helloworld`); a blank text is no block, in every role, since Converse refuses blank text
    blocks, and a tool result whose text is all blank keeps it as its one block;
  - a tool without `parameters` takes `{"type":"object","properties":{}}`;
  - a `json_schema` keeps its `name` and `description` beside `closedSchema`'s bytes;
  - a `reasoningContent` block is dropped, and a text block beside a `toolUse` is kept as the content (Nova's
    `<thinking>` text included), as the Bedrock provider keeps it;
  - the stop reasons Decision 14 does not name: `model_context_window_exceeded` is `length`; `malformed_model_output`,
    `malformed_tool_use` and any other are `stop`;
  - `prompt_tokens` adds the cache's read and written tokens, as the Bedrock provider counts input;
  - `created` is the second the answer was made.
- *The errors* (`BedrockRoute`, `GatewayBedrockIntegrationTest`):
  - a credentials code, `AccessDeniedException`, 401 or 403 gives 502 `credentials_refused`;
  - `ValidationException` gives 400 with the service's message, type `invalid_request_error` and a null code;
  - `ThrottlingException` gives 429 with the service's message, type `requests` and code `rate_limit_exceeded`, as
    OpenAI writes a 429.

  The message is read from `AwsErrorDetails.errorMessage()`, where the client's interceptor leaves it, and the log
  holds the status and the error code alone. In a stream, the service names its exceptions with a lower-case first
  letter (`modelStreamErrorException`, logged with HTTP 424), and a failure after the stream opened is its last chunk.
- *The answer's id.* `GatewayCall` carries the trace id, so a Bedrock answer's id is `chatcmpl-<trace id>`. Without a
  trace, the id is random.
- *The events reach the request's thread through a queue.* The events are requested without limit, so a slow caller
  never makes Bedrock's connection wait. The answer is as large as the model writes it, and the relay cuts it at
  `maxAnswerBytes`. When the caller leaves, the answer is cut or a limit passes, both the subscription and the future
  are cancelled. Either alone closes the connection, as the stub sees. A plain answer is read whole by the SDK: there
  is no `maxAnswerBytes` + 65536 cap on what is read, as there is for a forwarded answer.
- *The test JVM resolves `.test` hosts to 127.0.0.1* (`AT/support/TestHosts`, an `InetAddressResolverProvider`
  registered in the test resources). A Bedrock catalogue URL must name its Region in its host, so the stub is reached
  at `bedrock-runtime.us-east-1.amazonaws.test`. Every other name resolves as it would.


**Task 18, the version, the suites, the merge requests and the end-to-end path** (2026-12-04).
- *Main was merged in six times while the plan ran*: plan D's conversation memory, the aws-kms key service, plan C's
  audit openings, the conversation history, plan G's clear audit text and plan K's door to tools. The gateway's
  migration followed main's: V7 became V8 after the conversations' V7, V9 after the openings' V8, and
  `V10__gateway_lines.sql` after the door's `V9__tool_call_lines.sql`, its event check listing main's `tool_call`. The version is 0.1.45, the chart's 0.2.20.
- *Plan G's clear mode* (ruling T18-d): a gateway follows the install's audit text mode as an airlock pod does. A
  development install's gateway asks for no key and writes its request, answer and refusal lines in clear, and the
  backend takes a clear gateway line exactly when it takes clear lines.
- *Plan K's door*: a gateway version opens no door to tools (a door call is 404, discovery shows a gateway to no
  door-only token, and the controller gives its pod none of the door's settings). An admission refusal at a gateway
  and one at the door write the same `refusal` line (ruling T18-g); the UI says "at the tools' door or at a gateway".
- *A number too long to read back* (ruling T18-e): a number whose plain written form would pass 1,000 characters,
  `1e1000` or `1e-1200`, is 400 `invalid` with its refusal line. Main's backend writer stores such a number in plain
  form, and its reader refuses it back.
- *The longer of two forms* (review findings I-1 and N-1): the pod's canonical form, which the sealed part holds and a
  line in clear is sent in, writes a decimal as `BigDecimal.toString` does, and the backend stores a line in clear with
  each decimal written in full. `1e999`, six characters canonically, is a thousand in full, so a request within
  `maxRequestBytes` canonically could be stored some 140 times past it (I-1); `12e1`, `1.2E+2` canonically, is `120`
  in full, so measuring the form in full alone let a request past the limit canonically through, its request line
  refused by the backend after the model was called (N-1). A gateway measures its 413 (`size`, with its refusal line
  as before) and a plain answer's `answer_bytes` by the longer of the two whole forms (`WrittenInFull.length`). Every
  writer writes all the decimals of a value one way, so that bounds each of them, where each decimal at its longer
  would refuse values no writer writes past the limit. A plain answer holding a number no reader would read back
  written in full is the server's failure (finding M-2): 502 `upstream_error`, nothing of it relayed and no answer on
  the line.
- *Live, on x570e* (`GatewayLiveTest`, on the merge of plan G): Ollama could not load `granite4.1:8b` on the GPU, which
  another workload held, so `ollama` and `openai` (through Ollama's `/v1`) ran `granite4.1-cpu:8b`, the same model with
  `num_gpu 0`. Both passed plain, tools and stream. Bedrock ran `openai.gpt-oss-20b-1:0` in eu-central-1: plain and
  tools passed; stream failed, since Bedrock sent the whole answer as one delta, and is recorded as failed (ruling
  T18-c). Task 15's run with the inference profile `eu.amazon.nova-micro-v1:0` passed all three. The token limits are
  512, since a reasoning model spends 64 on its reasoning (ruling T18-a).
- *End to end* (`scripts/e2e-gateway.py`, OpenAI's client 3.57.0, httpx 0.28.1) on a kind cluster, with the branch's
  CRDs applied server-side (the chart's predate the gateway) and the chart MR's demo client `reporting`, whose secret
  is the keycloak Secret's `reporting-secret`: 12 of 12 steps passed on d3b5956 and chart 4067e4f, as on 6b20699 twice
  before. The `openai` provider ran against Ollama's `/v1` with no key: the catalogue key's path is covered by
  `GatewayForwardIntegrationTest`.
- *The merge requests*: https://gitlab.reportix.com/aisolate/aisolate/-/merge_requests/57 and
  https://gitlab.reportix.com/aisolate/charts/aisolate/-/merge_requests/56; the chart's merges after aisolate's.
