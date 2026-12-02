# Outside agents: design

- **Date:** 2026-12-02
- **Status:** approved on 2026-12-02; not yet built
- **Decisions taken with:** Federico Cavalieri
- **Related:** [Model gateway](2026-12-02-model-gateway-design.md), which shares the OpenAI paths;
  [Conversations](2026-12-02-conversations-design.md), whose conversation a handler sees;
  [Audit text sealing](2026-12-02-audit-text-sealing-design.md), which seals the lines

## 1. Problem

People build agents in tools of their own choosing: a workflow tool, an analytics platform, an office assistant, an
agent framework. Those agents need an organisation's data and its governed answers, and AIsolate offers them one
narrow way in: the chat endpoint, called with one message, through an integration written for each tool.

- A framework that expects a model cannot use an airlock. It speaks OpenAI's API, and an airlock does not.
- An agent that needs data, not an answer, cannot have it. An airlock's tools are reachable from its own airlock pod
  alone, so such an agent goes to the database with a credential of its own, around every rule.
- The two integrations AIsolate ships read one chat endpoint per airlock. Discovery has given one per version since
  chat endpoints began to name the version, so both need repair.

## 2. Goals and non-goals

**Goals**

- Any framework that can use an OpenAI-compatible model can use an airlock as one, and gets its grounded answer.
- An agent built elsewhere can call an airlock's governed tools, with the person's token on every call and the rules
  applied as they are for the airlock itself.
- Both ways in are recorded in the audit trail, sealed like any line.
- The tool server stays unreachable from outside its pod pair.
- Opening an airlock's tools is an explicit decision, per airlock, off by default.

**Non-goals**

- Building agents inside AIsolate without code. That is a later design.
- Letting a caller's prompt or tools change how an airlock answers.
- Tools that write or act. An airlock's tools read.
- Grounding what an outside agent says about the rows it received.

## 3. Decisions

| # | Decision | Chosen |
|---|---|---|
| 1 | What an outside agent gets | Both: the airlock as a whole in OpenAI's format, and its governed tools |
| 2 | The caller's system text, in OpenAI's format | Ignored, and the audit line says so |
| 3 | The caller's tools, in OpenAI's format | Refused |
| 4 | The door to the tools | The airlock pod relays; the tool server is not opened |
| 5 | Who may use the tools | Clients the airlock names, in a list of their own; none by default |

The names of fields, events, settings and limits below are this design's own choices, open to review.

## 4. The airlock in OpenAI's format

### 4.1 The endpoint

A chat version answers, beside its chat endpoint:

- `POST /v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/chat/completions`
- `GET /v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/models`

These are the paths a gateway version answers in the model gateway design. Every version then has an OpenAI base
path, and discovery's `kind` says whether a governed airlock or a gateway is behind it. The model list holds one
entry, the airlock's id, and `model` in a request must be that id.

A caller sends the person's token where the API key goes. Admission is the airlock's, as for a question.

### 4.2 From the request to an exchange

| In the request | What the airlock does |
|---|---|
| The last message | It must be a user message with text content. It is the question, under today's limit of 4,000 characters. |
| Earlier user messages | The conversation's earlier questions: the last 20, oldest first, without times. Handlers read them through `exchange.conversation()`, as they read a stored conversation. |
| Earlier assistant and tool messages | Not used. Answers are never recalled to the model. |
| `system` and `developer` messages | Ignored. The airlock's own prompt is the only instruction. The audit line records `caller_system_text: ignored`. |
| `tools`, `tool_choice` | 400: an airlock runs its own tools. |
| `response_format` other than text | 400: an airlock answers in text. |
| `stream` | Section 4.3 |
| Sampling settings: `temperature`, `top_p`, `max_tokens` and the like | Ignored. The airlock decides its own. The documentation lists them. |
| `n` above 1, content that is not text, any other field | 400 |

Nothing is stored for such a request, even when the airlock keeps conversations: the caller carries the
conversation. The exchange itself runs exactly as a question from the chat endpoint does, through every gate.

### 4.3 The answer

```json
{
  "id": "chatcmpl-4bf92f3577b34da6a3ce929d0e0e4736",
  "object": "chat.completion",
  "model": "hr-contracts",
  "choices": [{"index": 0, "finish_reason": "stop",
               "message": {"role": "assistant", "content": "Your gross salary is 78,000 EUR."}}],
  "usage": {"prompt_tokens": 812, "completion_tokens": 41, "total_tokens": 853},
  "aisolate": {"answer": "Your gross salary is 78,000 EUR.", "dont_know": false, "figures": ["…"],
               "provenance": {"status": "all_sourced"}, "trace_id": "4bf92f3577b34da6a3ce929d0e0e4736"}
}
```

The `aisolate` member is shortened here.

- `content` is the answer text, every figure written in.
- `aisolate` is the JSON answer document of the chat endpoint, whole: the figures and their sources, the evidence
  list, the verification, the revision and the trace id. A client that does not know the member ignores it.
- `usage` is what the airlock's model used over the whole exchange.
- With `stream: true` the stream opens at once and stays open while the exchange runs. The answer then arrives as
  one content chunk, as the airlock's own stream delivers it, followed by a last chunk with `usage` and `aisolate`,
  and `[DONE]`.
- Errors are in OpenAI's error format: 401, 403, 400, 404 for another model id, 503 `audit unavailable`, and 502
  with the airlock's own error sentence when the exchange could not be completed.

### 4.4 The audit

The exchange leaves its usual line, or its usual refusal, sealed as usual. Two readable fields are new:
`format: openai`, and `caller_system_text: ignored` when the caller sent any.

### 4.5 Both runtimes

The Java airlock and the Python airlock both answer these paths. Conformance cases pin the mapping of section 4.2,
the refusals, and the response and its stream, byte for byte where the airlock writes them.

### 4.6 The integrations

The n8n node and the KNIME extension live in their own repository. Both read `endpoint` from each airlock of the
discovery answer, where discovery gives one per version. They are repaired there:

- Each lets its user choose a version, with the newest as the default, and posts to that version's endpoint.
- Their workflows and examples are updated, and their release names the AIsolate release it goes with.

## 5. The door to the tools

### 5.1 Opening an airlock's tools

```yaml
apiVersion: aisolate.dev/v1
kind: Airlock
spec:
  access:
    roles: [ceo, employee]
    callers: ["*"]
    toolCallers: [n8n-agents]   # clients that may call the tools directly; absent or empty: none
```

- `toolCallers` lists OAuth clients by their exact `azp`. There is no wildcard.
- It is a list of its own. A client in `callers`, which may ask the airlock questions, gains no right to its rows.
- The person's admission is unchanged: a role the space or the airlock lists. A machine client is admitted as
  today, by `access.clients`, and must be in `toolCallers` as well.
- The deploy writes the list from `aisolate.yaml`, and the airlock's form in the AIsolate UI edits it.

### 5.2 The endpoint

`POST /v1/spaces/{space}/airlocks/{airlock}/versions/{version}/mcp`, in the airlock pod, speaking the Model Context
Protocol over HTTP in its stateless form. It answers the handshake, `tools/list` and `tools/call`, and no other
method.

- A request without a valid token is 401 with the `WWW-Authenticate` header the chat endpoint gives, which names
  the resource metadata, so an MCP client finds the identity provider.
- A version of an airlock without tool callers answers 404 there.
- `tools/list` returns the tools the version lists, with the names, descriptions and argument schemas the model
  sees.

### 5.3 A tool call

1. The pod validates the token and admits the person and the client: the airlock's roles, and `toolCallers` in
   the place of `callers`.
2. It checks that the tool is one the version lists. Another name is an MCP error, and nothing is relayed.
3. It applies the limit of section 5.6.
4. It gets the person's audit key.
5. It relays the call to its own MCP server with the person's token and the airlock's revision, as it does for a
   tool call of its own loop. The MCP server validates the token again, admits again, and compiles the rules into
   the query. Nothing changes in the MCP server.
6. It writes the audit line and returns the result.

The MCP server's own admission still consults the airlock's `callers`. The plan makes it accept a tool caller for a
call the pod relays from the door, in both MCP servers, and nothing else of theirs changes.

### 5.4 What comes back

- The tool's result as the airlock itself receives it: `entity`, `row_count`, `columns`, `rows`, `labels`,
  `rule_version`, `rules`, `sql_hash` and `data_source`, as the call's structured content and as text.
- At most 100 rows per call, the tools' existing cap.
- Deny stays silent. A person the rules give nothing gets `row_count` 0, never an error that says why.
- A tool that fails answers its fixed error by kind, as today, with no SQL text and no credential.
- Nothing else runs: no context preparator, no memory, no grounding and no verifier. The caller gets data, not an
  answer.

### 5.5 The audit line

One line per call, of a new event `tool_call`.

| Part | Holds |
|---|---|
| Readable | `ts`, `trace_id`, space, airlock, version, revision, `user`, `client`, the tool, its data source, the row count, the rule version, the matched rules, the hash of the SQL and of the rows, the error if any, `duration_ms` |
| Sealed | The arguments |

- The rows are not recorded, as in every line. The hash of the rows says which rows left.
- A call the pod refuses (the person, the client, the tool, the limit) writes a `refusal` line with its reason.
- The line is sealed as any line, and an opening reads its arguments.
- Fail closed: with a full audit buffer the door refuses calls as the airlock refuses questions.

### 5.6 The limit

`platform.tools.callsPerMinute` is the most tool calls one person may make through one airlock's door in a minute
(default 30). A call beyond it is refused with an MCP error that names the limit. Inside an airlock the loop allows
three tool calls per exchange; the door has no loop, so it has this limit.

### 5.7 Discovery and the AIsolate UI

- `GET /v1/airlocks` gives each version a `tools_endpoint` when the asking token's client is one of the airlock's
  tool callers.
- The airlock's form gains the list of tool callers. The airlock's page says that its tools are open, and to whom.

### 5.8 Both runtimes

The Java airlock and the Python airlock both serve the door, each with the MCP library its image already carries.
Conformance cases pin the admission, the list, a call's result and its audit line.

## 6. What changes in what AIsolate promises

- **Through the door, rows leave AIsolate.** The rows a person may see go to the calling agent, and from there to
  whatever model that agent uses. An admin decides it per airlock by naming the tool callers. The documentation says
  it where it says that rows never reach a browser.
- **A gateway closes the loop.** An outside agent whose model is behind a model gateway has both halves on record:
  its tool calls through the door, and its model traffic through the gateway, with the rows it passed to the model
  sealed in the gateway's request line.
- **In OpenAI's format nothing changes.** Rows stay inside and the answer is grounded.

## 7. Residual risks

- **Bulk reading.** A person's token can take 100 rows per call, 30 times a minute. The rules bound what is
  visible, the limit bounds the pace, and every call is on record with the hash of its rows.
- **What an outside agent says is its own.** AIsolate grounds no answer built outside it.
- **An invented conversation.** In OpenAI's format the earlier user messages come from the caller, who can write
  what it likes there. They reach the model as context, as stored questions do. The tools and the rules hold
  regardless.
- **Ignored system text can surprise.** A framework's author may expect their instructions to count. The
  documentation and the audit line say that they did not.
- **A stolen token.** Through a tool caller it reads rows as that person until it expires. Tool callers are named
  one by one for this reason.

## 8. Testing

- **OpenAI's format.** The conformance cases of section 4.5 in both runtimes. OpenAI's own clients against both
  airlocks: a plain answer, a streamed one, a conversation with earlier questions, each refusal. The audit line's
  two fields. With an airlock that keeps conversations, nothing is stored.
- **The door.** The handshake, the list and a call through the official MCP client libraries. A listed and an
  unlisted tool caller; a client in `callers` only; a person who is not admitted; a tool the version does not list;
  the limit; the silent deny; the audit line and its sealed arguments; a full buffer. The conformance cases of
  section 5.8.
- **Isolation.** The MCP server is still unreachable except from its own airlock pod, checked from inside the
  cluster as today.
- **The integrations.** The n8n node and the KNIME extension against a discovery answer with several versions, in
  their repository.
- **End to end.** One small outside agent that takes its model from a gateway and its data from the door, checked
  against the lines it must leave: the gateway's two and the door's one per call.

## 9. Settings

| Setting | Default | Meaning |
|---|---|---|
| `spec.access.toolCallers` (Airlock) | none | The clients that may call the airlock's tools directly |
| `platform.tools.callsPerMinute` | 30 | Tool calls per person per airlock per minute, through the door |

The Helm chart lives in its own repository and needs the new value and the `toolCallers` field in the `airlocks`
resource definition.

## 10. Documentation to update

`docs/integrate.md` (three ways in: the chat endpoint, OpenAI's format, the tools), `docs/api.md` (the two
endpoints, discovery), `docs/security.md` (the request's path through the door, the gates, the network policies,
what leaves, the residual risks), `docs/concepts.md` (tool callers), `docs/documents.md`, `docs/audit.md` (the
`tool_call` event and the two new fields), `docs/configuration.md`, `docs/compliance.md`, `docs/observability.md`,
the integrations' own READMEs, and the release notes.

## 11. Not in this design

- Building an assistant in the AIsolate UI from approved parts, with a builder role, a library of tools and a
  publication step.
- Passing a caller's system text to the model as context, for callers an admin trusts.
- Naming a stored conversation from a request in OpenAI's format.
- Tools that write, and airlocks that call other airlocks.
- Resources, prompts and the other parts of the Model Context Protocol besides tools.

## 12. Implementation plans

| Plan | Contains | Needs |
|---|---|---|
| J. The airlock in OpenAI's format | Section 4 in both airlocks, its conformance cases, the documentation, and the repair of the two integrations in their repository | Plan D of the conversations design, for the conversation types in the SDK |
| K. The door to the tools | Section 5: the setting, the endpoint in both airlocks, the limit, the audit line, the MCP servers' admission of a tool caller, discovery, the form in the AIsolate UI, the documentation | Plan B of the audit text sealing design, for the sealed line |

Plan I of the model gateway design and plan J both add the OpenAI paths to the Java airlock. Whichever comes second
builds on the first.
