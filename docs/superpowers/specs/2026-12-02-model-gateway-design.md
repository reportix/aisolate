# Model gateway: design

- **Date:** 2026-12-02
- **Status:** approved on 2026-12-02; not yet built
- **Decisions taken with:** Federico Cavalieri
- **Related:** [Audit text sealing](2026-12-02-audit-text-sealing-design.md), whose sealed line this design
  extends; [Amazon Bedrock as a model provider](2026-12-02-bedrock-provider-design.md), which it uses for Bedrock
  models

## 1. Problem

AIsolate governs what runs inside an airlock: its own loop, its own tools, its own answer. An organisation also runs
systems that are not airlocks: an assistant it built itself, a workflow tool, an agent framework. Each of them calls
a model directly, with its own key, and each keeps its own log of prompts and answers, if any.

Such an organisation cannot say who sent what to which model. Where it must log every prompt and every answer, those
logs sit in each system's own store, readable by whoever runs that system. The audit trail and its sealing do nothing
for them, because nothing of theirs passes through AIsolate.

Other frameworks cannot run through AIsolate today. The airlock pod answers its chat endpoint and nothing else, and
the only path to a model is an airlock's own loop.

## 2. Goals and non-goals

**Goals**

- A system that speaks OpenAI's API reaches the organisation's models through AIsolate by changing its base URL and
  the key it sends.
- Every request carries a person, and every request and every answer is recorded in the audit trail, sealed with
  that person's key.
- Nothing reaches a model before it is recorded.
- The models' credentials stay inside AIsolate. A calling system holds none.
- A gateway is isolated like an airlock: its own pod, its own models, its own callers.

**Non-goals**

- Governing the caller's data. A gateway applies no rules and grounds no answer (section 13).
- Running tools. The caller's tools are the caller's own.
- Quotas, budgets and cost limits per person or per caller.
- Images, audio and files in messages; embeddings; OpenAI's Responses API.
- A gateway in an install without a backend.

## 3. Decisions

| # | Decision | Chosen |
|---|---|---|
| 1 | Who the person is | The person's own token; a listed machine client may name the person, as an opt-in |
| 2 | What is recorded | Everything, on every request, sealed; a request above a size limit is refused |
| 3 | Where a gateway lives | It is a kind of airlock version, on the Java airlock's image |
| 4 | Fields the gateway does not know | Refused, never dropped |
| 5 | When the request is recorded | Before the model is called; the answer in a second line |

The names of fields, headers, events, settings and limits below are this design's own choices, open to review.

## 4. Overview

1. A calling system sends an OpenAI chat completion request to the gateway's path, with the person's token where the
   API key goes.
2. The gateway pod admits the request as an airlock admits a question, checks its size and its fields, and gets the
   person's audit key.
3. It writes the request line, sealed, to its audit buffer.
4. It sends the request to the model named, through the catalogue's client for that model's provider, and relays the
   answer to the caller as it arrives.
5. It writes the answer line, sealed, with what was delivered.

| Component | Holds |
|---|---|
| Calling system | The person's token, its own conversation and its own tools |
| Gateway pod | The models' credentials; a request and its answer while they pass |
| Model's server | The request, with the catalogue's credentials; never the person's token |
| Audit trail | Both lines, sealed with the person's key |

## 5. The document

A gateway is an `AirlockVersion` with a `gateway` block.

```yaml
apiVersion: aisolate.dev/v1
kind: AirlockVersion
metadata: {name: llm-gateway-v1}
spec:
  airlock: llm-gateway
  version: v1
  description: The models our internal systems may call.
  gateway:
    models: [claude, nova]         # ids from the catalogue the airlock sees; at least one
    onBehalfOf: [reporting]        # machine clients that may name the person; absent: none
```

- A version is a chat version or a gateway. One with a `gateway` block and any of `llm`, `prompt`, `tools`, a handler
  list or code is refused.
- Who may call stays on the `Airlock`: its roles, callers and machine clients, as today.
- A gateway is created in the AIsolate UI or through the API, or applied as a document. The CLI's deploy brings
  code, so it creates none.
- A gateway keeps no conversations: the airlock's `conversations` setting does not apply to it.
- It runs on the Java airlock's image, as every version without code does, and has no MCP server. The gateway is
  built once, in the Java airlock.
- It needs the backend. In an install without one a gateway is Invalid and runs nothing (section 11.4).

## 6. The endpoint

Under the version's path, which the release's Ingress already routes to that version's pod:

- `POST /v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/chat/completions`
- `GET /v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/models`

A caller sets its OpenAI base URL to `…/versions/{version}/openai/v1`.

### 6.1 What a request may hold

| Field | Rule |
|---|---|
| `model` | One of `gateway.models`. Another id is 404 `model_not_found`. |
| `messages` | Roles `system`, `developer`, `user`, `assistant` and `tool`. Content is text: a string, or parts of type `text`. Assistant messages may hold tool calls, and tool messages their results. |
| `tools`, `tool_choice` | The caller's own function tools. The gateway passes the model's tool calls back and runs nothing. |
| `stream`, `stream_options` | Section 6.2 |
| `temperature`, `top_p`, `max_tokens`, `max_completion_tokens`, `stop`, `seed`, `frequency_penalty`, `presence_penalty` | Passed to the model |
| `response_format` | Passed to the model |
| Any other field, and any content part that is not text | 400. Never dropped. |

- A field the model's provider cannot honour is refused for that model with a 400 that names it. The plan pins, per
  provider, which fields those are.
- `user`, OpenAI's own field for an end user, is among the refused: the person comes from the token.

### 6.2 Streaming

- With `stream: true` the answer is relayed in OpenAI's event format as it arrives, ending with `[DONE]`.
- The gateway always asks the model's server for the token counts, and relays them only when the caller asked.
- A caller that disconnects cancels the model call. The answer line holds what was delivered, with the outcome
  `aborted`.

### 6.3 The model list

`GET …/models` returns `gateway.models` in OpenAI's format, so a client that lists models before calling keeps
working.

## 7. Who the person is

**The rule.** The bearer is the person's token, issued by the application users' identity provider. The pod validates
it and admits the request exactly as it admits a question: roles, callers and clients. The person is the token's
`sub`.

**The opt-in.** A machine client listed in `gateway.onBehalfOf` may name the person in the header
`AIsolate-On-Behalf-Of`, with the subject as the identity provider issues it.

- The lines then carry that subject as their person, are sealed with that person's key, and record the client in
  `asserted_by`.
- The header from any other caller is 403. The header beside a person's own token is 400.
- A listed client that sends no header asks as itself, when the airlock's `access.clients` admits it, and is
  refused otherwise.
- A person named this way was not authenticated to AIsolate. The gateway cannot check their roles, so admission is
  the client's. The documentation says that this identity is as good as the system that asserts it.
- A subject no token has shown gets a key in the key directory, within the directory's limit on new keys.

Tokens are short-lived, so a caller sends a current one with each request. A system that stores one fixed key
cannot, and uses the opt-in.

## 8. Reaching the model

| The model's provider | What the gateway does |
|---|---|
| `openai` | Forwards the request body as it came, with `model` replaced by the catalogue's model name and the catalogue's key as the bearer. Relays the answer as it comes. |
| `ollama` | The same, to Ollama's own OpenAI-compatible endpoint, `<url>/v1/chat/completions`. |
| `bedrock` | Translates the request to Converse, or to its streamed form, and the answer back, through the Bedrock provider. |

- Forwarding keeps fidelity: for `openai` and `ollama` the model sees what the caller sent.
- For `bedrock`, a `response_format` with a schema follows the Bedrock design's rule for the schema. When the model
  refuses structured output the caller gets that error: the gateway does not fall back to words, because the caller
  asked for a schema.
- The catalogue's credentials never reach the caller. The caller's token never reaches the model's server.
- No retry. The model read timeout and the exchange's maximum duration apply.

## 9. Limits

| Limit | Default | When it is passed |
|---|---|---|
| `platform.gateway.maxRequestBytes` | 1048576 | 413. The request reaches no model. |
| `platform.gateway.maxAnswerBytes` | 1048576 | The answer is cut. The line holds what was delivered, with the outcome `cut`. |
| The model read timeout, the exchange's maximum duration | as today | The caller gets 504. The line's outcome is `timeout`. |

## 10. Errors

Every error is in OpenAI's error format, so existing clients show it.

| Case | Answer |
|---|---|
| No token, or an invalid one | 401 |
| The person, or the client, is not admitted | 403 |
| Unknown model | 404 `model_not_found` |
| An unknown field, content that is not text, a field the model's provider cannot honour | 400 |
| Request too large | 413 |
| The audit buffer is full | 503 `audit unavailable`, as for a question |
| The person's audit key cannot be had | 503 `audit unavailable` |
| The model's server rejects the request | Its status and its message, relayed |
| The model's server is unreachable or failing | 502 |
| The model's server is too slow | 504 |
| The catalogue's credentials are refused | 502 with a plain message, never the credentials |

A rejection from the model's server can quote the conversation. It goes back to the caller, who sent that
conversation. The log and the line's readable part keep the status only.

## 11. The audit lines

### 11.1 Two lines

A request that reaches a model leaves two lines, joined by their trace id.

**The request line**, event `gateway_request`, is in the pod's buffer before the model is called.

| Part | Holds |
|---|---|
| Readable | `ts`, `trace_id`, space, airlock, version, revision, `user`, `client`, `asserted_by` when the identity was asserted, the model's id, name and provider, `stream`, how many messages and tools, `request_bytes` |
| Sealed | `request`: the request body as received |

**The answer line**, event `gateway_answer`, follows when the call ends.

| Part | Holds |
|---|---|
| Readable | The same identifiers, `outcome` (`answered`, `upstream_error`, `cut`, `aborted`, `timeout`), the status returned, the token counts, how many tool calls the model asked for, `answer_bytes`, `duration_ms` |
| Sealed | `answer`: the assistant's message as delivered, text and tool calls |

- A request line without an answer line means the pod stopped in mid-call. Readers show it as "no answer recorded".
- An airlock keeps its single line per exchange. Only a gateway writes a pair.

### 11.2 Refusals

A request the gateway turns away (401 apart, which has no person) writes one line of the existing `refusal` event:
the readable facts, the reason, and no text. It reached no model.

### 11.3 Sealing

The lines are sealed as the audit text sealing design seals any line: a fresh key per line, wrapped with the
person's public key, each part bound to its line. That design's list of sealed parts gains `request`. Openings read
gateway lines as any other, under the same approval and record. A development install keeps them in clear in the
backend.

### 11.4 Size

- A line can pass a megabyte. The pod's buffer, the backend's ingest and the audit table take lines of that size;
  the plan checks each limit on the way.
- A gateway pod's buffer is `platform.gateway.auditBufferBytes` (default 268435456), where an airlock's is 64 MB.
  When it is full the gateway refuses with 503, as an airlock does.
- The stdout copy of a gateway line carries the readable part and the SHA-256 of each sealed part, not the sealed
  text: a line of a megabyte does not survive a log pipeline. The backend holds the whole line. This is why a
  gateway needs the backend.

## 12. Around the gateway

- **Discovery.** `GET /v1/airlocks` gives each version a `kind`, `chat` or `gateway`. A gateway's `endpoint` is its
  OpenAI base path, and it lists `models` where a chat version lists tools. The sample chat leaves gateways out.
- **The AIsolate UI.** The new-version form offers the kind. A gateway's form holds its models, chosen from the
  catalogue, and its `onBehalfOf` clients. The Audit page lists gateway lines and shows a request with its answer.
- **Metrics and spans.** A counter of requests by gateway, model and outcome, the existing token meters, and one span
  per request with counts only.
- **Reports.** The JSON export holds gateway lines as stored. The PDF and the XBRL report leave them out in this
  version.

## 13. What a gateway does not promise

The documentation says these plainly, beside what an airlock promises.

- **No rules and no grounding.** The caller's tools, their results and its prompts are the caller's own. The gateway
  knows who asked which model and records all of it.
- **It records, it does not judge.** Whatever a caller sends within the limits reaches the model.
- **An asserted identity is as good as the system asserting it.**

**Residual risks**

- **The pod sees everything in clear** while a request passes, as an airlock pod does. No developer's code runs in a
  gateway pod.
- **A stolen token** lets its holder ask the gateway's models as that person until it expires, as it lets them ask
  an airlock.
- **Tool results in requests** can hold data from the caller's systems. They are sealed in the line, and an opening
  shows them to the requester.
- **Growth.** A conversation of ten requests stores its history ten times. The audit trail's retention bounds it.

## 14. Testing

- **Stub model servers** for the three providers, with streamed answers, tool calls and each error.
- **Official clients.** OpenAI's Java client, already on the airlock's classpath, drives the gateway in its tests: a
  plain answer, a streamed one, a tool round trip, the model list and each error. OpenAI's Python client does the
  same in the end-to-end tests.
- **Fields.** Every admitted field reaches the stub unchanged; every other field, and every non-text part, is 400;
  the per-provider refusals.
- **Identity.** A person's token; the header from a listed client, from an unlisted one, and beside a person's
  token; a person who is not admitted.
- **Limits.** A request that is too large reaches no stub; an answer that is cut; both time limits.
- **The audit.** The request line is in the buffer before the stub is called; the sealed parts open to exactly what
  passed; a refusal holds no text; a full buffer refuses; a stopped pod leaves a request line alone.
- **Documents.** A version with a gateway block and a prompt is refused; a gateway without a backend is Invalid.
- **Live, opt-in.** One model per provider, Bedrock included, with the tester's own credentials, never in CI.

## 15. Settings

| Setting | Default | Meaning |
|---|---|---|
| `spec.gateway.models` (AirlockVersion) | | The models the gateway offers |
| `spec.gateway.onBehalfOf` (AirlockVersion) | none | Machine clients that may name the person |
| `platform.gateway.maxRequestBytes` | 1048576 | The largest request |
| `platform.gateway.maxAnswerBytes` | 1048576 | The largest answer relayed |
| `platform.gateway.auditBufferBytes` | 268435456 | A gateway pod's audit buffer |

The Helm chart lives in its own repository and needs the matching values and the `gateway` field in the
`airlockversions` resource definition.

## 16. Documentation to update

`docs/concepts.md` (the gateway, beside the airlock), `docs/documents.md`, `docs/api.md` (the endpoint, discovery),
`docs/integrate.md` (pointing a system at a gateway), `docs/security.md` (what a gateway promises and what it does
not, the audit lines, the residual risks), `docs/audit.md`, `docs/configuration.md`, `docs/observability.md`,
`docs/compliance.md`, the vocabulary in `CONTRIBUTING.md` (**gateway**), and the release notes.

## 17. Not in this design

- Embeddings, OpenAI's Responses API, images, audio and files.
- Quotas and cost limits.
- An airlock answering in OpenAI's format with its own governed tools.
- Opening an airlock's governed tools to outside agents. A separate design covers it.
- Gateway lines in the PDF and XBRL reports.
- Creating a gateway from the CLI.

## 18. Implementation plan

One plan, **I. Model gateway**. It needs plan B of the audit text sealing design (the sealed line) and, for Bedrock
models, plan H of the Bedrock design.

| Part | Contains |
|---|---|
| Documents | The `gateway` block, its validation, the controller's rendering, discovery, the form in the AIsolate UI |
| The endpoint | Admission, the opt-in header, the fields, the limits, the errors, the model list |
| Forwarding | `openai` and `ollama`, plain and streamed |
| Bedrock | The translation to Converse and back, plain and streamed |
| The audit | The two lines, the refusals, the buffer, the stdout copy, the Audit page |
| Around them | The stubs, the client tests, the live tests, the documentation, the chart's values |
