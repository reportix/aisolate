# Security

Where each guarantee is enforced: identity end to end, the model is never an enforcement point, rules compiled
into SQL at the data boundary, deny is silent, context is developer code.

## The seven layers

Seven layers stand between an AI agent and the data. They are the seven principles of ERNW's
["Seven Sisters of Infrastructure Security"](https://insinuator.net/2012/03/applying-the-ernw-seven-sisters-approach-to-voip-networks-applying-the-ernw-seven-sisters-approach-to-telco-networks/),
applied to an AI agent. Each answers one question, and the sections named in the table say where it is enforced.
One is partly built and one has a known limit; the table says which.

| | Layer | Question | How AIsolate answers it | State |
|---|---|---|---|---|
| 1 | Access control | Who may ask, and what may they see? | The token is validated in the airlock pod and again in the MCP server; the space's and the airlock's roles admit the user; the rules are compiled into the SQL of every tool call ([The gates](#the-gates), [Rules become SQL](#rules-become-sql), [Deny is silent](#deny-is-silent)) | Built. Known limit: an aggregate's minimum group size holds per query, not across queries ([Residual risks](#residual-risks)) |
| 2 | Isolation | What can the agent reach? | Each airlock is a pod pair of its own, the airlock pod and its MCP server, in a default-deny namespace with one NetworkPolicy per pod; neither pod holds a ServiceAccount token ([Pod isolation](#pod-isolation), [Network policies](#network-policies)). A lending the lending team writes adds one ingress rule to the policy of the lending version's airlock pod and one egress rule to that of each chat version of the borrowing airlock, on 8082 alone, and nothing else: no pod reaches an MCP server but its own airlock pod ([Lending between airlocks](#lending-between-airlocks)) | Built |
| 3 | Restriction | What crosses between the model and the data? | Only the tools the airlock lists run, with arguments validated against the catalog and at most three calls per exchange; an answer without evidence becomes "I don't know"; only text leaves the airlock to the person. Besides its model, rows leave an airlock only through the door to its tools, to the clients its team names, and through a lending, to the airlocks its team names and the tools it lists there ([The gates](#the-gates), gates 3, 5 and 6; [Rows reach another team's airlock](#rows-reach-another-teams-airlock)) | Built |
| 4 | Encryption | Who can read the data on the way and at rest? | With the AIsolate UI, credentials are sealed with AES-256-GCM in the backend's database; the pods get them as Secrets, never from a document ([Credentials](#credentials)); the text of every audit line is sealed with the public key of the person who asked, except in a development install, which seals nothing ([Sealed text](#sealed-text)) | Partly: the hops inside the cluster (chat to airlock pod, airlock pod to MCP server, the pods to the backend's ingest port, and with a lending the borrowing pod to the lending pod on 8082) are plain HTTP, and TLS there is the organisation's service mesh or certificates ([Residual risks](#residual-risks)) |
| 5 | Entity protection | How exposed is each component? | Images are pinned by tag in the chart (a digest, when set, wins); the backend, controller, airlock and tool server images and the Python airlock and tool server images are distroless and hold no shell and no package manager; `aisolate/keycloak` is Keycloak's stock image (on Red Hat's UBI 9 micro) with the login themes added, which has a shell (`bash`) and no package manager; the AIsolate UI's and the chat's run on Node's Alpine image, which has both (busybox `sh`, `apk`, `npm`), as its `node` user, with a read-only root filesystem in the chart; an airlock's pods run non-root, without capabilities and with a read-only root filesystem, under the restricted Pod Security Standard; an airlock's code is checked against its digest at every start; a sandbox runtime (gVisor, Kata) can be set for every pod ([Pod isolation](#pod-isolation), [Where an airlock's code comes from](#where-an-airlocks-code-comes-from)) | Built |
| 6 | Secure management | Who can change what runs? | The documents come from a repository through the organisation's review, or from the AIsolate UI; no credential is in a document, and every store, reveal and delete of one is recorded ([Release](release.md), [Credentials](#credentials)) | Built |
| 7 | Visibility | What happened? | One audit line per exchange, per refusal and per call the door to an airlock's tools or its lending entry relays (`tool_call`), append-only and chained per airlock, so a changed or removed line shows; every figure of an answer labelled with its source, and the verifiers' verdicts ([Verification](verification.md)); traces and metrics in open formats ([Audit trail](#audit-trail), [Audit](audit.md), [Observability](observability.md)) | Built |

## One request, step by step

```mermaid
sequenceDiagram
    autonumber
    actor Eric as Eric (employee)
    participant Chat as Customer's chat
    participant IdP as Identity provider
    participant AP as airlock pod (hr)
    participant LLM as Model
    participant MCP as MCP server (hr)
    participant DB as Customer database
    Eric->>Chat: open the chat, Connect
    Chat->>AP: GET /v1/airlocks without a token
    AP-->>Chat: 401, WWW-Authenticate names the resource metadata
    Chat->>IdP: provider metadata, client registration
    Chat->>IdP: Authorization Code + PKCE
    IdP-->>Chat: token
    Eric->>Chat: "What is my gross salary?"
    Chat->>AP: POST .../airlocks/hr/versions/v1/chat, Bearer token
    Note over AP: gate 1 token, gate 2 the space's and the airlock's roles, the airlock's callers or machine clients
    AP->>DB: ContextPreparator: passages Eric may read
    AP->>MCP: tools/list, Bearer token (the pod's first exchange)
    AP->>LLM: preamble, prompt, question, passages, tool schemas, no identity
    LLM-->>AP: tool call read_my_records
    Note over AP: gate 3 only the airlock's tools run
    AP-->>Chat: event tool_call
    AP->>MCP: tools/call read_my_records, Bearer token, _meta airlock, revision
    Note over MCP: gate 4 token, gate 5 policy, rules into SQL
    MCP->>DB: one parameterised SELECT, the data source's role
    DB-->>MCP: 1 row
    MCP-->>AP: evidence
    AP-->>Chat: event evidence, without rows
    AP->>LLM: the rows
    LLM-->>AP: answer citing ev-1
    Note over AP: gate 6 grounded, gate 7 verifiers
    AP-->>Chat: answer_chunk, verification, done
```

| Situation | Result |
|---|---|
| No token, forged signature, expired token, token for another audience | 401 before any model or data access |
| Valid token, no role the space or the airlock lists, an `azp` the airlock does not admit, or no e-mail and an `azp` that is none of the airlock's `access.clients` | 403 "forbidden"; the reason goes to the pod's log and one `refusal` line to the [audit trail](#audit-trail) |
| Valid token the airlock admits, a draft, and an e-mail that is none of its testers, or no e-mail at all (a machine client included) | 403 "forbidden"; one `refusal` line with the reason `tester` |
| Rules yield no row (another person's record, an aggregate no rule grants, a group below `min_group_size`) | 0 rows, answer "I don't know" when no other evidence holds anything; never a 403 |
| A user the airlock admits whose roles match no rule | 0 rows from every tool, never a 403. The airlock's context preparators still run and pass on what their code chooses: who may ask the airlock is the gate for everything it serves ([Context preparators](#context-preparators)) |
| A user whose role only another airlock of the space lists | 403 on this airlock, and 0 rows from its MCP server: an airlock's own roles may ask that airlock alone |
| Model calls a tool the airlock does not list | Call dropped, model told the tool is unavailable |
| At the door or a lending entry: a call whose arguments nest deeper than 497 levels, the deepest its `tool_call` line holds (a line nests at most 500, three of them above the arguments) | 400, JSON-RPC error `-32602`, `Invalid params`, when the body is read: nothing relayed or counted, no line |
| At the door: an agent calls a tool the version does not list | JSON-RPC error `-32602`, `Unknown tool`, nothing relayed; one `refusal` line with `reason` `tool` |
| At the door: a person makes more than `platform.tools.callsPerMinute` calls in a minute, their calls through the version's lending entry counted with them | JSON-RPC error `-32000`, `Tool call limit reached`, nothing relayed; one `refusal` line with `reason` `limit` |
| At the door: a version whose airlock names no tool callers, a gateway, which runs no tool, or a connector, which no person asks | 404, no line: the door does not exist |
| Model names an unknown, hidden or masked column, or an unknown operator | Tool error "Invalid arguments", no SQL built |
| Database or driver failure in the MCP server | Fixed tool error by kind (login refused, unreachable, failed) with its data source id, no SQL text or credential leaks |
| The MCP server cannot be listed | `error` event; the exchange fails closed |

### The door's path

An agent that the airlock names in `access.toolCallers` does not ask a question: it reaches the tools through the
door, `POST .../airlocks/hr/versions/v1/mcp` ([Call an airlock from your workflow](integrate.md#an-agents-own-tools)).
No model, handler, context preparator or verifier runs: the airlock pod admits the request, relays the call to its own
MCP server and writes the call's line.

```mermaid
sequenceDiagram
    autonumber
    actor Agent as Agent (client agents, for Eric)
    participant AP as airlock pod (hr)
    participant MCP as MCP server (hr)
    participant DB as Customer database
    Agent->>AP: POST .../airlocks/hr/versions/v1/mcp, tools/call read_my_records, Bearer token
    Note over AP: gate 1 token, gate 2 the roles and the tool callers, the tool the version lists, the person's limit
    AP->>MCP: tools/call read_my_records, Bearer token, _meta airlock, revision, door true
    Note over MCP: gate 4 token, gate 5 policy (tool callers in place of callers), rules into SQL
    MCP->>DB: one parameterised SELECT, the data source's role
    DB-->>MCP: 1 row
    MCP-->>AP: evidence, with the rows
    Note over AP: one tool_call line
    AP-->>Agent: the evidence as text and as structured content
```

In this order, each step ending the request where it refuses: the token (401); the body (415, 413 and 400, no line, a
call whose arguments nest deeper than its `tool_call` line holds them among the 400s); the audit buffer (503); the
version, which must be this pod's and name tool callers (404); the person's audit key (503); admission (403, one
`refusal` line); the method (`-32601`, no line); for a tool call or a list, the tools' listing (`-32603`, no line, when
the MCP server cannot be reached or rejects the listing); for a call, its tool, which the version must list (`-32602`,
one `refusal` line), and the person's limit (`-32000`, one `refusal` line); then the relay and the `tool_call` line.

### The lending entry's path

An airlock that lends tools of one of its versions ([Documents, An airlock's lending](documents.md#an-airlocks-lending))
serves them at that version's airlock pod, `POST :8082/lending/mcp`, to the airlock pod of a borrowing airlock. The
request holds the lending's secret in `AIsolate-Lending`, the version the borrowing pod runs in
`AIsolate-Borrowing-Version` and the person's own token. The pod that serves it is the lending airlock's; the borrowing airlock's pod makes the
request ([A borrowed call](#a-borrowed-call)). No model, handler, context preparator or verifier runs at the entry: the pod admits the request,
relays the call to its own MCP server and writes the call's line, as at the door.

```mermaid
sequenceDiagram
    autonumber
    actor Borrower as Borrowing airlock's pod (workforce-cost, for Eric)
    participant AP as airlock pod (hr-contracts v2)
    participant MCP as MCP server (hr-contracts v2)
    participant DB as Customer database
    Borrower->>AP: POST :8082/lending/mcp, tools/call read_headcount, AIsolate-Lending, AIsolate-Borrowing-Version, Bearer token
    Note over AP: the secret proves the borrower (404 otherwise, before the token), gate 1 token, the stated version, gate 2 the roles and the clients, the tool lent and listed, the person's limit
    AP->>MCP: tools/call read_headcount, Bearer token, _meta airlock, version, revision, borrower workforce-cost
    Note over MCP: gate 4 token, gate 5 for a lent call, rules into SQL
    MCP->>DB: one parameterised SELECT, the data source's role
    DB-->>MCP: 1 row
    MCP-->>AP: evidence, with the rows
    Note over AP: one tool_call line, with borrower
    AP-->>Borrower: the evidence as text and as structured content
```

In this order, each step ending the request where it refuses:

| Step | Checks | A refusal answers | Line |
|---|---|---|---|
| 1 | The secret: given in exactly one header field, 43 characters of the base64url alphabet, whose SHA-256 the version's `lent.json` holds in exactly one entry, read for this request; the path `/lending/mcp`; and a pod that lends from one version | 404 `{"status":404,"title":"Not Found"}`, whatever the token, before the token is read (below) | none |
| 2 | The token (gate 1), then the method and the body's type | 401 with the chat's challenge; 405; 415 | none |
| 3 | `AIsolate-Borrowing-Version`, given once and a version's label | 400 `AIsolate-Borrowing-Version is required: a version's label` | none |
| 4 | The body: its bound, the protocol header and the message, as the door reads them, a call's arguments no deeper than its line holds them (497 levels) | 413, 400, 400 | none |
| 5 | A notification; a method other than `initialize`, `tools/list` and `tools/call` | 202, nothing asked; `-32601` | none |
| 6 | The handshake, answered as usual; and a list: the tools lent to this borrower that the version lists and its MCP server lists, in the lending's order; none for a person the lending airlock does not admit, and then the MCP server is not asked. A lent tool the version lists and its MCP server does not, or whose name or schema is not MCP's, is left out and warned about once per pod | answered; `-32603` when the MCP server cannot be listed | none |
| 7 | For a call, the audit buffer, then the person's audit key, before anyone is judged | 503 `{"title":"Service Unavailable","status":503,"detail":"audit unavailable"}`, nothing relayed | none |
| 8 | The person, by gate 2's lending form, before the tool | 200 with an empty result (`isError` false, no row), not an error and not a 403; nothing relayed | one `refusal`, `role` or `tester` |
| 9 | For a call, the listing of the lent tools, then the tool: lent to this borrower and listed by the version and its MCP server | `-32603` when the MCP server cannot be listed, no line; `-32602` `Unknown tool: <name>`, one sentence for all three causes | none; one `refusal`, `tool` |
| 10 | The person's limit, the door's own, shared with their calls at the door and through every borrower | `-32000` `Tool call limit reached: <n> calls per minute` | one `refusal`, `limit` |
| 11 | The relay, with `_meta.borrower`, and the answer | the MCP server's own, a silent deny relayed as any result; the pod's fixed sentence when the MCP server fails the call or answers what cannot be read, as at the door | one `tool_call` |

**What the 404 covers.** The secret is checked before the token, and a request that does not prove a borrower learns
nothing: the same 404 answers every method and every path of the lending port that is not a proven request to
`/lending/mcp`, including what the Java connector refuses before any filter (`TRACE`, a reserved path). The chat port
answers it at the lending path, so a lending's secret opens nothing on the port the Ingress reaches. A chat version
that is not its airlock's lending version holds no hash, so it answers the 404 to everything on its lending port, as
does a connector's pod that is not its airlock's lending version; a gateway's pod opens no such port. The 404 carries
`Content-Type: application/problem+json` and the
HTTP framing headers, and no header of the pod's, no challenge and no `x-aisolate-revision`: the Python pod sends no
`server` header on any of its ports, and the Java pod never did. The management port, 9464, is no part of this: it
answers the path as it answers every unknown path. What the HTTP server itself refuses as malformed, a request line or a
header it cannot parse, gets the server's own 400 on every port, before any secret or token is read. White space around
the secret's header value, a folded line included, is no part of the value (RFC 9110), so a secret sent with a space or
a tab around it is the secret; a value that holds any character outside the secret's alphabet, padding, 42 or 44
characters, the header twice, and the secret's hash sent in its place are no secret. `lent.json` is read at each
request, so a lending withdrawn is the 404 at the first request after the kubelet syncs the version's lending Secret,
`s-a-v-lending`, which holds `lent.json` ([Configuration, Lending](configuration.md#lending)), into the airlock pod
(about 90 seconds), with no restart. One made anew passes the gate from then on, but its calls read nothing until the
kubelet has synced that Secret into the MCP server's pod as well, whose own copy of `lent.json` admits the borrower:
until then each call answers empty, with no error ([Lending](lending.md#a-new-lending-is-served-empty-at-first)).

**The secret goes nowhere.** It reaches no log line, span, exception message, request attribute or audit line, and the
gate keeps the entry it proves, never the value. The Java airlock holds the connector's request-parsing logger
(`org.apache.coyote.http11.Http11Processor`) at WARN, since that logger quotes a rejected header line whole, which
could hold a lending's secret or a bearer token. The Python pod's whole log was measured with malformed and hostile
requests: no line of uvicorn's or h11's holds the value, the hash or the header's name. Once a secret is proven, the
Python entry also drops its header field from the request, so nothing behind the gate can read it.

**A person the lending airlock does not admit** is judged before the tool is looked at. A list answers no tools, leaves
no line and asks the MCP server nothing. A call answers an empty result, the MCP server's own silent deny but for
`data_source`, which the airlock pod cannot know: it never loads a plugin. It leaves one `refusal` line and relays
nothing. A call that cannot be recorded, with a full audit buffer or no key for the person on a pod that fails closed,
is refused with the 503 above before the person is judged and before anything is relayed; a list leaves no line, so it
is answered all the same.

### A borrowed call

An airlock whose version lists a tool of another airlock (`hr-contracts/read_headcount` in its `spec.tools`,
[Documents, A borrowed tool](documents.md#a-borrowed-tool)) reaches it through the lending entry above. The path from the
borrowing pod, for each exchange of a chat version:

```mermaid
sequenceDiagram
    autonumber
    actor Eric as Eric (employee)
    participant AP as airlock pod (workforce-cost v1)
    participant LP as airlock pod (hr-contracts v2)
    participant LLM as Model
    participant MCP as MCP server (hr-contracts v2)
    participant DB as Customer database
    Eric->>AP: question, Bearer token
    Note over AP: gate 1 token, gate 2 roles, clients and, of a draft, testers: before anything below
    Note over AP: borrowed.json read now; a tool it does not lend is not_lent, nothing sent
    AP->>LP: POST :8082/lending/mcp, tools/list, AIsolate-Lending, AIsolate-Borrowing-Version, Bearer token, traceparent
    LP-->>AP: the tools lent to Eric, or none
    Note over AP: the list holds the tool: offered as hr-contracts__read_headcount; else the person is told, before the model is asked
    AP->>LLM: own tools and borrowed ones, as schemas
    LLM-->>AP: tool call hr-contracts__read_headcount
    Note over AP: gate 3 only the tools the version lists and borrowed.json names, three calls at most
    AP->>LP: POST :8082/lending/mcp, tools/call read_headcount, the same headers
    Note over LP: the lending entry's path: the secret, gate 1, gate 2 in its lending form, the tool, the limit
    LP->>MCP: tools/call read_headcount, Bearer token, _meta borrower workforce-cost
    MCP->>DB: one parameterised SELECT, the data source's role
    DB-->>MCP: 1 row
    MCP-->>LP: evidence, with the rows
    Note over LP: one tool_call line, with borrower
    LP-->>AP: the evidence as text
    Note over AP: an evidence of the exchange, named hr-contracts/read_headcount; gate 6 and 7 as for any
    AP->>LLM: the rows
    LLM-->>AP: answer citing ev-1
    Note over AP: one exchange line, with lender on the call
```

- **The file is read at each exchange, and nothing is kept.** The pod reads `borrowed.json` once, as the exchange starts,
  and offers and calls every tool of the exchange from that reading. It keeps no file, list, description or answer for
  the next exchange, so a lending withdrawn or moved holds at the next one
  ([Configuration, The borrowing side](configuration.md#the-borrowing-side)). A version that lists no borrowed tool
  reads no file and asks no lending airlock. With no time left as it starts borrowing, an exchange ends `deadline`,
  having read no file, told nothing and sent nothing.
- **The lists.** A borrowed tool whose airlock has no entry in the file, or whose entry does not name it, is `not_lent`,
  and its airlock is not asked: neither the person's token nor the lending's secret goes to an airlock that lends none of
  the version's tools. Each other lending airlock is asked once, with every other, all at once, `tools/list` and no
  other method, for 3 seconds at most or the exchange's time left. Own tools are offered first, as the MCP server lists
  them, then the borrowed ones in the order of `spec.tools`, each as `<airlock>__<tool>`, with the description and input
  schema the list gives it.
- **The names.** The model sees `hr-contracts__read_headcount`; the stream, the evidence, the answer document and the
  audit line say `hr-contracts/read_headcount`.
- **The request.** `POST` to the address `borrowed.json` gives, which the reader accepts only when it is exactly the one the
  entry's own space, airlock and version give (`http://<space>-<airlock>-<version>-airlock:8082/lending/mcp`): a file
  that names any other address lends nothing, so the person's token goes to the lending pod alone. The headers are
  `Authorization: Bearer <the person's token>`, `AIsolate-Lending: <the lending's secret>`,
  `AIsolate-Borrowing-Version: <the version's label>`, `Content-Type`, `Accept`, `MCP-Protocol-Version` and the W3C
  `traceparent` (with `tracestate` when there is one), never `baggage`. A call's body is `tools/call` with the lending
  version's name for the tool and the model's arguments, no `_meta` and no `initialize` before it: the entry holds no
  session. The secret is in no log line, span, exception message, metric or audit line of the borrowing pod.
- **What comes back.** An evidence, read as an own tool's result is: the rows (at most 100, the tools' own cap) are an
  evidence of the exchange under the documents' name, so a figure cites them and the verifiers judge them as any. An empty
  result, the lending airlock's silent deny or its refusal of the person, is an evidence of 0 rows, and the answer "I
  don't know". A failure is a tool error whose word the borrowing pod chooses, never the lending airlock's text:

| The lending entry answers | The tool error | The model is told |
|---|---|---|
| a result with `isError` | `failed` | `Error: ` and its text |
| 404, or the JSON-RPC error `-32602` | `not_lent` | `Error: the tool is no longer lent to this airlock` |
| `-32000` whose message is exactly `Tool call limit reached: <n> calls per minute` | `limit` | that message |
| no answer in time, a refused connection, a name that does not resolve | `lender_unreachable` | `Error: the lending airlock could not be reached` |
| any other status, error or body | `failed` | `Error: the lending airlock could not answer the call` |
| a result whose text is JSON `null`, is not JSON or is nested past 500 levels | `failed` | `Error: the tool server returned an unreadable result` |

- **No retry.** The pod never retries a call itself. Only a call that returned evidence is answered from the first when the model
  repeats it, so its lending airlock receives it once; a repeated failed call is sent again, as a new call among the three. A call made with no time left is not sent.
- **At the borrowing pod's door.** Nothing: a borrowed tool is never a tool of the pod that borrows it, not at its door,
  not at its MCP server and not in what it lends onward, so no agent and no other airlock reaches another team's tools
  through it.
- **The tester check is first.** A draft's non-tester is refused with the chat's 403 before the exchange starts, so no
  lending airlock is listed or called for them and the pod does not read `borrowed.json`.
- **What the person is told.** A borrowed tool the pod could not offer, whose list was `not_lent`, did not answer in time
  or failed, is reported as a `tool_error` with no call before the model is asked, and on the line in `unavailable`
  ([API, SSE events](api.md#sse-events), [Audit trail](#audit-trail)). It is no call: it is none of the three. A person
  the lending airlock does not admit gets an empty list, which the pod cannot tell from a lending that lends nothing: it
  offers nothing, says nothing and leaves nothing on the line, so a person learns nothing of another team's rules.
- **The trace.** The lists carry the `borrowed tools` span's `traceparent` and each call its `tool` span's, so the
  lending pod's spans and its line join the exchange's trace ([Observability, A borrowing
  exchange](observability.md#a-borrowing-exchange)).

## The gates

| Gate | Where | Checks | On failure |
|---|---|---|---|
| 1 | airlock pod, `SecurityConfig` of `libs/identity` | Issuer, JWKS signature, expiry, `aud = aisolate` | 401 with `WWW-Authenticate: Bearer resource_metadata=…` |
| 2 | airlock pod, `AirlockAdmissionService` | a token role in the space's `access.roles` or the airlock's own, exact; `azp` in the airlock's `access.callers` (`*` admits any client registered at the identity provider). A token without an `email` whose `azp` is exactly one of the airlock's `access.clients` is admitted instead, the callers not consulted (`*` is no wildcard there). No `email` is needed for a person. Of a draft, the testers are checked after these ([Drafts](#drafts)) | 403 "forbidden"; the audit trail one `refusal` line with `reason` `role` or `client`, and `tester` for a draft |
| 2, at the door | airlock pod, `AirlockAdmissionService` | The same, with the airlock's `access.toolCallers` in the place of its `callers`. A person needs a role the space or the airlock lists, looked at first, and an `azp` exactly in `toolCallers`: a client in `callers` alone gains no right to the airlock's rows. A token without an `email` whose `azp` is one of the airlock's `access.clients` is admitted only when that `azp` is also in `toolCallers`. Neither list has a wildcard. Of a draft, the testers are checked after these, so a draft's door answers its testers alone | 403 "forbidden"; one `refusal` line with `reason` `role` or `client`, and `tester` for a draft |
| 2, at the lending entry | airlock pod, `AirlockAdmissionService` | The lending in the place of `callers` and `toolCallers`: the borrowing airlock stands where they would. A machine client (a token without an `email` whose `azp` is exactly one of the airlock's own `access.clients`) is admitted without a role; any other token is admitted by a role the space or the airlock lists, exact, with or without an `email`. `callers` and `toolCallers` are never consulted. Of a draft, the testers are checked after these, so a pod that held a hash for a draft would answer its testers alone (the controller gives a draft none, so its entry answers 404). A person's client may be in neither list | A list: `tools: []`, the MCP server not asked, no line. A call: an empty result and one `refusal` line with `reason` `role` or `tester`, nothing relayed |
| 3 | airlock pod, `ChatExchange` and `AgentLoopService` | Only the tools the airlock lists become callbacks: its own, and the borrowed tools it lists that `borrowed.json` names for their airlock and that airlock's list holds for the person (offered as `<airlock>__<tool>`, [A borrowed call](#a-borrowed-call)); a tool a list holds that the version does not list, or that `borrowed.json` does not name, is offered under no name, so gate 3 holds twice; any other name resolves to a stub that answers instead of running; arguments must be a JSON object; at most three tool calls per exchange | Call dropped and the model told, or `error` event |
| 4 | MCP server, `SecurityConfig` | The same token checks as gate 1, independently | 401 |
| 5 | MCP server, `GovernedQueryService` with `RulesEvaluator` and `SqlCompiler` | The airlock named in `_meta` at the revision the server loaded; the same admission as gate 2 (the space's and the airlock's roles, the airlock's callers and machine clients; the roles also select the rules) and a draft's testers after that admission; the tool list re-checked; the tool's plugin and its data source; rules evaluated for the action; arguments validated against the catalog; obligations compiled into the SQL | Silent: evidence with `row_count 0`, never an error the model could read |
| 5, at the door | MCP server, `GovernedQueryService` | The same checks as gate 5, with one difference: a call whose `_meta` holds `door` as the JSON value `true` is admitted by the airlock's `toolCallers` in the place of its `callers`. The mark selects which list the client must be in, never whether a role is needed, and the rules apply as for a question | Silent, as gate 5 |
| 5, for a lent call | MCP server, `GovernedQueryService` | A call whose `_meta` holds `borrower` as a JSON string that is not empty, and no `door`, is admitted by the lending form of gate 2 in the place of the airlock's callers (the roles, the machine clients, a draft's testers), and only for a tool that is one of the version's own and one its `lent.json`, read at this call, lends the airlock the mark names. The mark selects the list, never whether a role is needed, and the rules apply as for a question. Any other value of `borrower` is no mark, and a call with both marks is admitted by neither | Silent, as gate 5 |
| 6 | airlock pod, `ChatExchange.ground` | Every evidence empty, or tools failed without evidence | Answer replaced by "I don't know" |
| 7 | airlock pod, the `AnswerVerifier` handlers the airlock lists | Each verifier judges the finished answer against the evidence | A `verification` event with the verdicts; the answer is never blocked |

**The marks cannot be set from outside.** `_meta.door` is written by the airlock pod, on the calls it relays from its
own door, and `_meta.borrower`, the borrowing airlock's id, on the calls it relays from its lending entry, and by
nothing else: the pod passes on nothing of a request's own `_meta`, only the arguments (a call that sends `_meta` with
`door` or a `borrower` of its own has it neither read nor relayed), so neither an agent nor a borrowing pod can send a
mark, and their tokens and their `arguments` never reach the MCP server in any other form. The pod writes one mark or
the other, never both. The MCP server is reachable from nowhere but its own airlock pod: its NetworkPolicy keeps one
ingress rule, from that pod on 8081 (and the scraper's on 9464), so a caller in the cluster cannot post a marked call
to it either. A mark is the pod pair's own word, and code that runs inside the airlock pod already reaches the MCP
server with the tokens it sees ([Residual risks](#residual-risks)). The MCP servers change in this and nothing else:
a call without a mark is admitted by `callers`, as before.

ArchUnit rules keep the chain honest. The chat package cannot depend on Spring Security or on the identity
code, so the agent loop has no way to reach the token; only the MCP client and the conversation client may read a
token's value (the second hands it to the backend when it opens a person's conversation and when it forwards a history request, [Conversations](#conversations)). Nowhere
may `org.keycloak` be imported: AIsolate speaks only OIDC discovery and JWKS. The airlock pod has no database
of its own, no Spring JDBC and no write endpoint; it hands the airlock's handlers a `javax.sql.DataSource` per
data source the airlock resolves. The backend has no model client and no MCP client. Every backend endpoint
names who may call it,
with the exceptions the rules pin by name: the endpoints of the ingest port, which no user calls: the audit ingest,
the audit key endpoint, the code fetch and a conversation's open, append and history requests ([Audit trail](#audit-trail),
[Conversations](#conversations)).

## Drafts

A version a builder makes ([Build a version](build.md)) is a **draft** until a developer or the admin approves it,
and a version awaiting approval behaves as a draft. A draft answers its testers alone. That adds one check after
gate 2's and gate 5's admission and relaxes none of them: the tools, the rules and the grounding are the airlock's
whatever a prompt says.

1. **The airlock's admission decides first**, as for any version, machine client short cut included, and refuses
   with `role` or `client`.
2. **Then the testers.** The token's `email` must be a non-empty string that equals one of the draft's testers once
   the letters A to Z of both are lower-cased. Otherwise the refusal is `tester`: at the airlock pod 403 and one
   `refusal` line, at the MCP server the same silent empty result as any refusal, counted `denied`.

Nothing else is folded and nothing is trimmed, and neither language uses its own lower-casing or its case-blind
comparison: their tables differ, and they fold letters that only look like a plain one into it (a dotless `ı` is
never an `i`, the Kelvin sign never a `k`), so Java and Python admit the same people ([the conformance
cases](../conformance/README.md)). An empty e-mail is no tester. A machine client, and a token without an e-mail,
that the airlock admits are refused `tester` by a draft. A tester the airlock does not admit is refused `role` or
`client`, as anyone else is. A draft with no testers admits nobody. `GET /v1/airlocks` lists a draft to its testers
alone ([API](api.md#endpoints)).

**A draft is tried on the cluster before it is applied.** An API server whose `AirlockVersion` definition is older than
the backend drops `spec.draft` in silence, and a draft applied without it would answer everyone its airlock admits. So
the backend first sends the draft as a server-side dry run, and applies it to the cluster only when the answer names the
testers it was sent with. When it does not, nothing is applied and what the cluster held under that name is removed; the
draft stays in the backend's database, and the building routes say so with
`AIsolate-Cluster-Reason: definition-drops-draft` ([Install](install.md#upgrade)).

**What does not run leaves first.** A version that is stopped, withdrawn or Invalid has no document, and the backend
removes it from the cluster first in every sync, whatever else fails and even when the install's `Global` cannot be
applied, so it keeps no pod while the API server refuses another document.

**A built version's code is its opened version's.** Its document holds the handlers and the code of the version it
follows, as that version is now, so a rule a developer tightens holds for it at once, and the models that version
defines for itself, for those handlers. A builder is offered none of those models and cannot choose one: the model
that answers is always one the admin or a developer keeps in the catalogue of the airlock, its space or the install.

**A draft's conversations are its airlock's.** Whether a version keeps conversations is its airlock's
`spec.conversations`, which no builder sets, and a conversation is kept by airlock, person and id, whichever version
answered ([Conversations](#conversations)). So a draft of an airlock that keeps them keeps what its testers ask, and the
airlock's other versions recall it; the draft's memory handlers, the opened version's, are handed what the person asked
those versions in the same conversation. A request a draft refuses, `tester` included, opens no conversation and adds
nothing to one.

## Identity

One token, issued at login and validated by every AIsolate process it reaches. Two trust domains: the **operators**
(admins, auditors, developers: the UI and the CLI) are trusted by the backend, and the
**application users** (who ask airlocks) by the airlock and MCP pods, and by the backend's ingest port when a pod opens a person's conversation or asks for their history; by default one provider
serves both. With two providers, a token of one domain presented in the other is refused (401, issuer mismatch). AIsolate ships no identity provider. A space and an airlock list the roles they admit
([Roles](concepts.md#vocabulary)); the identity provider authenticates the people and holds who has them. A
space lists its developers by e-mail: they edit in the UI and are no askers. It lists its builders by e-mail too: they
build versions from the ones a developer opened, in the UI, and are no askers either. People live in the identity
provider alone. AIsolate holds no service account there and no user directory: it never searches, creates, invites or
deletes a person.

| Claim | Example | Used for |
|---|---|---|
| `iss` | `http://localhost:8180/realms/acme` (application users: the pods, and the backend's conversation open and history requests); `…/realms/aisolate` (operators, the backend) | The trusted issuer of that process; the JWKS come from here |
| `sub` | the identity provider's user id | Stable subject |
| `email` | `eric@example.com` | The user, fed to row filters and the audit line, not to admission, but for a draft, which admits its testers by it ([Drafts](#drafts)); the business key the identity join matches to the organisation's records. A machine client's token has none |
| `realm_access.roles` | `["employee"]` | Admission (a role the space or the airlock lists, exact) and rule selection; the claim path is `AISOLATE_ROLES_CLAIM` |
| `aud` | `aisolate` | Every AIsolate process refuses tokens meant for other services |
| `azp` | the calling client's id | The calling client, checked against the airlock's `access.callers`; on a token without an `email`, the machine client, checked against the airlock's `access.clients` |
| `exp` | five minutes after login | Refresh with rotation in the browser |

The token is never exchanged. The airlock pod forwards it unchanged to its MCP server on every call, and the
MCP server validates it against the same issuer and audience. An airlock that keeps conversations also sends it,
unchanged, to the backend's ingest port when a person's conversation is opened and when a history request is forwarded, and then alone
([Conversations](#conversations)). A compromised airlock pod cannot invent a user:
it can only replay tokens it holds, for their remaining lifetime. The model gets none of this: `Principal` is
built only from validated claims plus the identity join, never from tool arguments, the prompt or the request
body, and the agent loop receives no identity at all. Operators and application users carry the same audience but come from their own issuers;
each process accepts the issuer it is set to for each endpoint: the backend the operators' on its API and the users' on the ingest port's open and history requests, and none on its append. Roles decide what each may do.

**The AIsolate UI's settings.** The AIsolate UI sends `frame-ancestors 'none'`, `nosniff` and `no-referrer` with every
page. Its addresses come from the pod's environment alone and are checked when the server starts: a malformed one
stops the pod, and the log names the variable, never the value. The server serves them to the page at
`GET /api/config`, same-origin as JSON with `Cache-Control: no-store`, and the route takes no input, so no query,
header or cookie changes what it answers. The values are public: the backend's address, the operators' provider, a
public client id and links ([Configuration](configuration.md#clients)). The sample chat's route is the same.

## Rules become SQL

**Evaluation.** Default deny: no matching rule means no rows. An explicit deny wins over any allow. Several
matching allows combine: the union of their row filters, the union of their hidden and masked columns (hidden
beats masked), the largest `min_group_size`. A row filter that needs an attribute the user does not have (an
employee with no row in `hr.employees`) denies. The rule-set format is in [Rule set](documents.md#rule-set).

**Tool arguments.** `read_records` takes optional `filters` and a `limit`, capped at 100 by the platform; a
plugin caps lower (the templates at 20 rows, the auditor at 50). `aggregate_records`
takes a `function` (`sum`, `avg`, `count`, `min`, `max`), a `column`, an optional `group_by` and optional
`filters`. A filter is `{column, op, value}` with `op` one of `eq`, `neq`, `gt`, `gte`, `lt`, `lte`, `ilike`
(`ilike` on text columns only), at most ten filters a call. Every column is resolved against the entity
catalog and must be visible for this user: hidden and masked columns are not queryable, because a predicate on
a masked column would reveal its value. Values are bound as parameters with the column's type. Under a
`min_group_size`, `min` and `max` are refused: they return one person's value whatever the group's size.

**Catalog and SQL.** The catalog the plugin declares is the allow-list of what a tool may query. SQL is
assembled from the catalog's own expressions; model text never enters it, and the model's filters can only
narrow the result. The shape, columns shortened:

```sql
-- read_records for Eric (own-record): self flag, masked iban, no internal_notes, row filter AND model filters
SELECT (c.employee_id = ?) AS self, c.employee_id AS employee_id, e.full_name AS full_name, ..., '****' AS iban
FROM hr.compensation c JOIN hr.employees e ON e.id = c.employee_id
WHERE (c.employee_id = ?) AND (e.full_name ILIKE ?)
ORDER BY c.employee_id LIMIT ?
```

The query runs on the data source the tool's plugin names, as its own role (SELECT on the entities' tables, a
statement timeout).
The MCP server's pool is read-only whatever the role allows. The tool returns an evidence document: entity, row
count, columns, rows, rule version, matched rule names and a hash of the SQL shape. Rows travel to the model,
never to the browser, and, through a lending, to the airlock pod of a borrowing airlock
([below](#rows-reach-another-teams-airlock)).

**Through the door, rows leave AIsolate.** The rows a person may see go to the calling agent, and from there to
whatever model that agent uses. An admin or a developer of the space decides it per airlock, in the airlock's form or by a deploy, as for its callers and clients, by naming the client in `access.toolCallers`: an
airlock that names none has no door and keeps its rows inside. The rules still bound what is visible, at most 100 rows
come back per call, and each call is on record with the hash of its rows ([Audit trail](#audit-trail)).

### Rows reach another team's airlock

**Through a lending, rows reach another team's airlock.** Until a lending, an airlock's rows went to its own model, or
through its door to the clients its team named. A lending also sends them to each airlock it lends to: into that
airlock's pod, its handlers and its model. The lending team decides it per airlock and per tool, and nothing is lent by
default ([Lending](lending.md)).

- **Who writes it.** The block is the lending airlock's `lending`, written by a developer of its space or the admin, in
  the airlock's form or in a deploy, as they write `access.toolCallers` ([Documents, An airlock's
  lending](documents.md#an-airlocks-lending)). A borrowing airlock declares nothing: whoever writes a version cannot
  lend another team's rows to themselves, and a deploy that names a tool not lent to its airlock is refused in one
  sentence that tells nothing of the other airlock ([Documents, A deploy's refusals](documents.md#a-deploys-refusals)).
- **The person is admitted on both sides.** The borrowing airlock admits them to ask; the lending airlock admits them
  for each call, by its own roles, at its entry ([The gates](#the-gates)). The rows are the ones the person reads by
  asking the lending airlock, under its rules; deny stays silent.
- **The borrowing team's code sees the rows.** Its handlers, its verifiers and its model receive them, and can write
  them to their pod's log. The lending team trusts the borrowing team with what it lends, and no setting limits which
  models the rows reach: naming the airlock is the consent. The record says which models answer
  ([The record of lending](#the-record-of-lending)).
- **Rows leave a lending airlock only to the airlocks it names,** in the tools it lists for each: no wildcard, no
  lending onward, at most 100 rows a call, three calls an exchange.

## Deny is silent

The evidence says `row_count 0`, every
evidence is empty, and the answer becomes exactly "I don't know", whatever the model wrote.
The model is never told what lies behind a rule, and no
answer ever reads "access denied".

## Credentials

Every data source has a URL, a user and a password; a model served by an OpenAI-compatible server may have an API key, a
model on Amazon Bedrock has two keys, an AWS access key id and its secret, and a tool server has a client secret. The
URL is stored and shown; the user, the password, the keys and the client secret are typed once. The backend seals them
with AES-256-GCM under `AISOLATE_CREDENTIALS_KEY` into one row of `credentials` per Secret, keyed by the Secret's name
(`secret_ref`), with a fresh nonce per row and the name as associated data, so a ciphertext moved to another row does
not open. It writes the same values into one Secret per credential, owned by the `Global`, `Space` or `Airlock` resource
that defines it, and the rows keep only its name. The backend's Role may create and delete Secrets, never read, list or
patch them: the Secret is for the pods, the row is the backend's own copy. No password sits in a document, and no pod
reads Secrets from the Kubernetes API. The Secrets themselves are stored as the cluster stores them; AIsolate uses no
external secret store.

An admin reads a credential back. `POST /v1/credentials/{secretRef}/reveal` answers it to a caller with the
realm role `aisolate-admin` whose login is fresher than five minutes, by the token's `auth_time`
(`AISOLATE_CREDENTIALS_REVEAL_MAX_AGE`); an older login is 403 `sign in again to reveal`, and the UI sends the
browser to the identity provider and back. The reveal takes tokens of the AIsolate UI's client alone, by the
token's `azp` (`AISOLATE_CREDENTIALS_REVEAL_CLIENTS`, default `aisolate-ui`): the CLI's and a chat client's
tokens are refused (403 `not from the AIsolate UI`), as is a token without `azp`. A token without `auth_time`
cannot reveal either.
Through the API a developer can replace a credential,
never read it. A Java deploy is the exception (see the residual risks): its code runs in the backend, which
holds the key.

A tool server's client secret ([Documents](documents.md#an-airlocks-tool-servers)) is kept in a Secret by name, under
the key `clientSecret`, and the airlock's `secretRef` names it. With a backend it is the same credential as the others,
of kind `ts`: typed once in the AIsolate UI's Tool servers tab or sent as `client_secret` through the API, sealed into
one `credentials` row, and written into a Secret owned by the Airlock resource, named `<space>-<airlock>-ts-<id>-<6
random>`. A replaced secret's old Secret and row go, and the reset of every space deletes the tool servers' Secrets too.
Whoever may save the airlock may replace the secret; only an admin reads it back, with the same reveal, which answers
`clientSecret`, from the AIsolate UI's sign-in within the window above, and every store, deletion, read and refused read
is a `credential_events` row. A save that is refused leaves no Secret, no row and no event. Without a backend, whoever
applies the documents creates the Secret ([Release](release.md#create-the-secrets)). No document holds the value. The
Secret is given to each connector pod that names the tool server, by `secretKeyRef` in that pod's environment alone: no
other pod's environment names it, and the controller never writes its value into a log, a status, an event or an
exception's message. A Secret changed in place reaches the pod at its next restart, since `secretKeyRef` is read when
the pod starts.

Every store, delete, reveal and refused reveal is one row of `credential_events`: who, when, which Secret and
level, and for a refusal why.
It is append-only as `audit_events` is, written as the role `aisolate_audit_writer` with triggers
that refuse UPDATE, DELETE and TRUNCATE, and no value is ever in a row, a log line or a list response.

## Person keys

The backend keeps a key directory, the table `person_keys`: for each person, the token's `sub` (at most 1,024 bytes
of UTF-8), one key per purpose.
The key of purpose `audit-text` is an RSA-3072 pair, whose public half is stored and whose private half is wrapped.
The key of purpose `memory` is 32 random bytes, wrapped. The audit key is made the first time it is asked for, a
memory key at the person's first question to an airlock that keeps conversations, and reading their history never
makes one. Replicas that ask together each make one: the first one stored is the person's key, every caller is
answered that one, and the others are dropped.

A key service wraps and unwraps them. With the `secret` provider the backend does it itself, with AES-256-GCM under
the master key `AISOLATE_AUDIT_KEY`. That key is a Secret of its own, apart from the credentials key, so the two can
be held and backed up separately. The person and the purpose are the associated data, so a wrapped key moved to
another person's row, or to the other purpose, does not open. Each row records which master key wrapped it, as a
short hash, so a changed key is told from a damaged row. The master key is not rotated: a new one opens none of the
stored keys, and this version cannot wrap them again. A person keeps the `audit-text` key stored for them all the
same, so after the master key changed, every line sealed for that person is sealed under a key the present master key
does not open. The backend says so: at start one ERROR with the number of persons whose `audit-text` key the present
key service and master key did not wrap, and a WARN naming the key id, the space, the airlock and the version, never
the person, each time the key endpoint serves such a key. A `memory` key that does not open is not kept: it is
replaced, for good, the next time a conversation of theirs is opened or appended to, never when their history is
read, and counted ([Conversations](#conversations)); neither the ERROR nor the WARN counts it.

With the `aws-kms` provider the master key is a symmetric KMS key of the customer's, and never leaves KMS. The backend
has KMS make each key already wrapped (`GenerateDataKeyPairWithoutPlaintext`, RSA_3072, for `audit-text`;
`GenerateDataKeyWithoutPlaintext`, AES_256, for `memory`), so it never sees a key when one is made, and has KMS open
one with `Decrypt`. Every call carries the encryption context `aisolate:subject` (the person) and `aisolate:purpose`:
KMS opens a wrapped key for its own person and purpose alone, and writes the context into the customer's CloudTrail
log, an independent record of whose key was opened and when. Each row records the key's ARN, and the backend opens
only rows of the key it is configured with. The key policy can treat the two purposes differently, and can leave
every opening of an audit key to a grant an approver issues ([The master key in AWS KMS](install.md#the-master-key-in-aws-kms));
memory keys it lets the backend's role open at any time, since a conversation is recalled without anyone's approval
([Conversations](#conversations)).

This keeps out whoever reads the database alone. An airlock pod asks for the public half of a person's
`audit-text` key to seal the text of the audit lines it writes ([Sealed text](#sealed-text)); the private half is
never handed out: the backend unwraps it itself, for one person's lines within an approved, recorded opening and
for nothing else ([Openings](#openings)). The memory key seals an airlock's conversations
([Conversations](#conversations)); the backend alone unwraps it, and no pod is ever handed it.

## Conversations

An airlock whose `Airlock` says `spec.conversations.keep: true` remembers each person's earlier questions, one
conversation at a time, and keeps each answer for the person to read back ([Concepts](concepts.md#vocabulary)). Off
unless said: an airlock that keeps none calls nothing and records nothing, and with `keep` switched off, recording,
recall and history stop at once. Recall is of questions alone: a handler is never handed an answer. The answer is kept
for the person's history, beside its question.

**Sealed per person.** The pod sends the question of every exchange that was answered, "I don't know" included, and its
answer document, to the backend, which stores both in
`conversation_exchanges` sealed with AES-256-GCM under the person's memory key ([Person keys](#person-keys)), a
random 96-bit nonce for each text and the additional authenticated data
`aisolate-conversation/v1|<space>|<airlock>|<conversation id>|<position>|<part>|<subject>`, `<part>` being `question`
or `answer`, so a sealed text copied to another conversation, another position, from a question to an answer or to
another person does not open. The answer is the exchange's JSON document, the one a caller asking for JSON receives,
byte for byte as the pod wrote it; one larger than `AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES` (262,144 bytes by default)
is not kept, and its question is. The unwrapped key stays in the
backend's memory at most five minutes after it was unwrapped, for at most 10,000 people, and is written nowhere.
With the `aws-kms` provider that is one `Decrypt` per person per five minutes of activity, which KMS logs with the
person's subject. The backend alone seals and opens: the pod holds no key.

**The ingest port takes a person's token on the open and on a history request.** The open (`POST /v1/conversations/open`) carries the
version's ingest token and the person's token, in the header `AIsolate-User-Token`, and the backend checks that token
against the users' identity provider, never the operators' (`AISOLATE_USERS_ISSUER_URI`): an RS256 signature from its
keys, `iss` exactly its issuer, `aud` holding `aisolate`, `exp` and `nbf` with 60 seconds of skew and a non-blank
`sub`; the person is the token's `sub`. Its keys are fetched at the first token, within 2 seconds to connect and 3 to
read, so the backend starts while the provider is away. The append (`POST /v1/conversations/exchanges`) carries the
ingest token and the ticket the open gave, and no person's token: a ticket names the version, the person and the
conversation the open checked, expires 30 minutes after it was issued and is signed, HMAC-SHA256 under a key derived
from the install's ingest key; the pod never reads it. The port's filter judges the path as the container decoded it,
which is what the handlers match, so a path written with percent-encoding (`/v1/audit/%65vents`) cannot reach an
ingest handler through the API port. The person's token crosses the cluster from the pod to the backend over plain HTTP, as the audit
lines do ([Residual risks](#residual-risks)). The pod sends it to the configured URL alone: its client follows no
redirect, uses no proxy whatever the environment says, does not keep the token once the open is sent and never logs
it. Calls, statuses and their order: [The conversation endpoints](api.md#the-conversation-endpoints).

**History is the person's own.** A person reads and deletes their conversations in an airlock at the airlock's own
endpoints, beside its chat endpoint ([API](api.md#the-persons-conversations)). The person is the token's `sub`: no
parameter names another person, and the backend serves the rows of that `sub` in that airlock alone. The airlock admits a
history request as it admits a question, by its roles, callers and clients and, on a draft, its testers, so a person it no
longer admits reads and deletes nothing. No handler runs for it and no history is ever passed to a handler. It writes no
audit line and asks for no audit key: the audit line records exchanges, and a person's reading of their own history is
not one, and a line for it would be a record of who read their history. The pod forwards both
tokens to the ingest port, the version's ingest token and the person's, as the open does, and the backend checks the
person's token against the users' identity provider as for the open. Every answer carries `Cache-Control: no-store`.
No span, metric or log line carries the path of a history request, which holds a conversation id: the server span
names the route, and the 403 line of both runtimes names the matched route, never the request path.

**Memory never fails an exchange.** Unlike the audit trail, which fails closed. A failing open, one attempt of 3
seconds, gives an empty conversation and the exchange goes on; a failing append is tried up to three times, with pauses of
200 milliseconds and a second, again only after a network failure or a 5xx, never after a 4xx, then dropped and counted, and the person has their answer either way. The audit line
is written before the append and depends on neither; a pod that does not fail closed and cannot seal the line drops
the line and appends the exchange all the same, so the conversation store can hold an exchange whose `trace_id`
matches no audit line ([Audit](audit.md#how-a-line-reaches-the-backend)).

**What stays readable.** The conversation tables hold no readable question or answer and no usable key, and nor does the audit
trail beside them for the lines a pod sealed: on a sealing install a pod with the backend seals every line's text for the person who asked,
and the backend takes no other line ([Sealed text](#sealed-text)); a development install keeps its text in clear. Lines stored before audit sealing keep their
question and answer in clear. Of a question the database holds readable who asked it (the line's `user`, the
conversation's `sub`), in which airlock and version, under which conversation id, when, its trace id and its length:
a sealed text is as long as the question, in the conversation tables and in the line's sealed part alike. The
conversation tables hold in clear: who has
conversations in which airlock (the space, the airlock and the person's `sub`), the conversations' ids, their times
(when each was made, when its last exchange was, when each exchange began) and counts (how many exchanges, which
position is next), which version answered and which memory key sealed it, each exchange's trace id, the id of the
ticket that wrote it and each question's and answer's length (a sealed text is as long as its plain text). Operators see
counts alone: the API port's `GET /v1/spaces/{space}/airlocks/{airlock}/conversations/stats` returns numbers, and no
endpoint of it returns a conversation's text ([API](api.md#get-v1spacesspaceidairlocksairlockidconversationsstats)). An admin's erasure leaves a row of `conversation_events`: who, when, whose, where and how many,
never a text. Spans, metrics and the pods' and the backend's log lines carry counts only: no question, no
conversation id, no token ([Observability](observability.md#what-never-goes-into-a-span)).

**What this does not protect.**

- **The backend can open anyone's conversations, answers included.** It must, to recall questions without anyone's approval. With the
  `secret` provider the master key is in the backend pod's environment, so whoever reads it and the database opens
  every person's conversations. With `aws-kms`, whoever acts as the backend's AWS role and reads the database opens
  them too, each person's memory key with a `Decrypt` that KMS logs ([Residual risks](#residual-risks)). No endpoint
  of the API reads a conversation, the Build page's included: an admin can erase one without reading it, not read it.
- **Lines stored before audit sealing hold their questions in clear.** In the same database as the sealed
  conversations, with the user of each line: whoever reads the database reads those questions and answers. A sealed
  line still names in clear who asked which airlock, when and under which conversation id, as the conversation tables
  do.
- **A stolen token reads the person's recent questions, and their history.** For its lifetime, its holder can ask the
  airlock in the person's name, and a memory handler then tells the model the person's recent questions of the
  conversation the request names (the template's `SessionMemory`, the last three); the person's default conversation
  needs no id to be guessed. In every airlock that keeps conversations it can also list, read and delete that person's
  conversations there, answers included: history is the person's own, and the token is the person.
- **Old answers stay visible to their owner.** A person still admitted to an airlock that keeps conversations reads
  the answers given before their rights to some data changed, as they already saw them. Retention bounds it: a
  conversation goes after its idle days, counted from its last exchange, so one still in use outlives them, and a
  conversation holds at most its last exchanges (`AISOLATE_CONVERSATIONS_MAX_EXCHANGES`). An admin can erase them.
- **The developer's code shares the pod.** The pod holds the version's ingest token and the tokens of the people
  asking, so hostile code there could open the conversations of the people who ask that airlock, add questions to
  them, and fetch the history of the people whose tokens the pod holds, answers included. It already sees every
  question and answer the pod serves. A token of a person the airlock no longer admits reaches the pod too, before
  admission refuses it, so hostile code there could use that token at the backend, which does not judge admission,
  and read or delete that person's conversations of the airlock. A version built in the AIsolate UI runs the code of
  the version it follows, in a pod of its own with its own ingest token, so that code is there too.
- **A question and an answer are unsealed between the pod and the backend.** The append carries them in clear and
  the backend seals them as they arrive; a history request's answer carries them back in clear, the backend having
  opened them to send. The network policies protect them there, not the sealing. The audit line crosses already
  sealed, on a sealing install; a development install's crosses in clear.
- **A memory key that no longer opens is replaced, for good.** When the key service says a person's memory key does
  not open, because the master key changed, the key provider did or the stored key is damaged, the backend deletes
  the row and makes a new key at the person's next question (the open, or the append after it), and the
  conversations kept under the old one are gone: they stay, fail to open, are skipped and age out. Reading one's
  history never replaces a key: until that question, the list shows those conversations without a title and a read
  shows each exchange unreadable. A backend started on a wrong master key replaces the key of each person who asks
  a question in the meantime (`aisolate.conversations.keys.replaced` counts them). A key service that cannot answer replaces nothing; with
  `aws-kms` neither does any refusal of KMS's but `InvalidCiphertextException` and `IncorrectKeyException`, so a key
  policy that does not let the backend's role open memory keys, or a disabled key, replaces none.
- **PostgreSQL's own server log is outside "counts only".** The backend's and the pods' spans, metrics and log lines
  hold counts, but the database's error log can hold a ticket's id, when the same ticket is stored twice at once, and a
  person's id with a conversation id, for a ticket forged by someone who holds the install's ingest key.
- **While the users' identity provider is down,** a token signed by a key the backend fetched in the last five
  minutes is still checked, against the keys it holds. Any other check fetches the keys again, after discovering the
  issuer while it has not once been discovered (`AISOLATE_USERS_JWK_SET_URI` empty), each request within 2 seconds to
  connect and 3 to read. A check waits 3 seconds at most for all of it, however many checks wait with it, and is then
  answered 503 `identity provider unavailable`, as when the provider refuses the connection; its own attempt stops
  with it. The pods give up after 3 seconds too and go on with an empty conversation. The opens wait on virtual
  threads of the ingest port, as the API's requests do, so opens waiting on the provider take no thread from the audit
  endpoints beside them: a pod that fails closed, the default, admits no asker whose audit key it does not hold.
- **A narrow race at a person's bound.** A person at the bound (500 by default) of conversations in an airlock, who appends to
  their longest idle conversation in the instant they start a new one, loses that exchange; two new conversations
  started at once leave them one over the bound until the next. Each reaches that person's own rows alone.
- **An airlock deleted or switched off keeps its conversations until the next retention run:** they stay up to six
  hours, and an airlock made again under the same id in the same space, or switched on again, within that time
  recalls them.
- **The seal binds a text to its person, airlock, conversation id, position and part, not to the conversation's
  making,** so a row of a removed conversation put back by someone who can write the database opens in a conversation
  made again under the same id.

## Gateways

A gateway ([Concepts](concepts.md#gateways)) is the one place where AIsolate gives a model to a system that is no
airlock,
so this section says what it promises and, as the design does, what it does not.

**What a gateway promises.**

- **Admission is the airlock's.** The bearer is the person's token, validated at gate 1 as for a chat, and the airlock's
  `access` decides the same way: roles, callers, machine clients ([Identity](#identity)). The 401 on a gateway's paths,
  the bare base URL included, is in OpenAI's error format with the `WWW-Authenticate` header kept, so OpenAI's own
  client shows it.
- **Every request that reaches a model is recorded first** (with `platform.audit.failClosed` on; off, the call goes
  ahead and the drop is counted in `aisolate.audit.dropped`). The `gateway_request` line is in the pod's buffer before
  the model is called, and with `platform.audit.failClosed` on a request whose line the buffer did not keep is refused
  with 503 `audit unavailable`; a full buffer, or a person's key that cannot be had, is refused the same way, with no
  line and no model reached. An answer line follows when the call ends. A request line without one means the pod stopped
  mid-call, and readers say **No answer recorded**.
- **Every refusal is recorded** (with `platform.audit.failClosed` on; off, a refusal whose line cannot be had or kept
  is still refused, and the drop is counted in `aisolate.audit.dropped`). A request the gateway refuses (401 apart)
  writes one `refusal` line, the readable
  facts and the reason and no text, and reaches no model. Its `user`, `client` and key are the token's own, never an
  asserted identity: no key is made for a subject whose request was refused.
- **The text is sealed.** The request, as the caller sent it, and the answer, as delivered, are sealed with the person's
  key, one part to a line, as any line's text ([Sealed text](#sealed-text)); the readable part says who asked which
  model,
  how large the request and the answer were, what it cost and how it ended. A gateway runs only with the backend, so
  it writes no clear line, but in a development install, which writes every line in clear, a gateway's request and
  answer whole, its stdout copy included ([Audit, A development install](audit.md#a-development-install)). A sealing
  pod's stdout copy is the readable line with the SHA-256 of each sealed part's ciphertext in its place, so a SIEM ties
  its entry to the stored line and confirms no guess, and the megabyte of ciphertext stays in the backend.
- **The catalogue's credentials never reach the caller, and the caller's token never reaches the model's server.** A
  gateway's pod holds only the models its block names, with their credentials, and its NetworkPolicy reaches those
  models' hosts alone; the release checks those models alone. The model's key is sent as the bearer of the forwarded
  request, the answer is relayed as it comes, and nothing is retried.
- **Nothing is dropped.** A field the gateway does not admit, a content part that is not text and `user` are 400, never
  silently left out, so what was checked, sealed and sent is one JSON value (the body is parsed with a duplicate key
  refused). A field the model's provider cannot honour is refused for that model ([API](api.md#the-gateway-endpoints)).
- **The limits hold.** A request past `platform.gateway.maxRequestBytes` is 413 with no model reached, an answer past
  `maxAnswerBytes` is cut, and the model read timeout and the exchange's maximum duration end a call with 504. Up to
  twice
  the request limit the pod refuses with its line; beyond it the gateway's Ingress refuses first, with no line and no
  model reached.
- **No developer's code runs in a gateway pod.** A gateway has no handler, tool or code, and no MCP server.

**An asserted identity.** A machine client the gateway lists in `gateway.onBehalfOf` may name the person in the header
`AIsolate-On-Behalf-Of`. The lines then carry that subject as their `user`, are sealed with that person's key, and
record
the client in `asserted_by`. The header from any other caller is 403 (`on_behalf_of_unlisted`), and beside a person's
own token it is 400 (`on_behalf_of_person`); a listed client without the header asks as itself when the airlock's
`access.clients` admits it. The subject is 1 to 255 visible ASCII characters, as OpenID Connect bounds `sub`.

**What a gateway does not promise.**

- **No rules and no grounding.** The caller's tools, their results and its prompts are the caller's own. The gateway
  applies no rule, compiles no SQL, checks no figure and runs no verifier. It knows who asked which model and records
  all of it.
- **It records, it does not judge.** Whatever a caller sends within the limits reaches the model.
- **An asserted identity is as good as the system asserting it.** The person is named by a client the gateway trusts to
  say so: the gateway has not seen that person's token. A compromised listed client can ask as anyone, and the lines
  say `asserted_by` it. List only clients whose identity provider credentials you hold, and read `asserted_by` on the
  trail.

The gateway's residual risks are in [Residual risks](#residual-risks).

## OpenAI's format

A chat version answers OpenAI's chat completions API as well as its chat endpoint ([Call an airlock from your
workflow](integrate.md#openais-format)). This is no gateway: nothing is relayed to a model on the caller's terms. The
request is turned into one question, and the exchange runs as a question from the chat endpoint runs.

**What stays the same.**

- **Rows stay inside.** The answer in this format holds the answer's text, its usage and the chat endpoint's JSON answer
  document: figures with their sources, quotes, provenance and the evidence's names, never the rows. The model sees the
  rows and the caller does not, as at the chat endpoint.
- **The answer is grounded.** Every gate runs: the token, the audit buffer and the person's key (fail closed),
  admission, the tools' rules, the grounding and the verifiers. The answer is grounded before it goes out, the
  verifiers annotate it, and the same document says how each figure is sourced and what each verifier found. A
  stream's one content chunk is sent once the exchange has handed the answer over, not as the model writes it.
- **Everything is on the trail.** An exchange leaves its usual line and a refusal its usual refusal line, sealed as
  usual, with `format` `openai` ([Audit](audit.md#a-request-in-openais-format)). A request refused for its body (400) or
  its model (404) leaves no line, as at the chat endpoint, and the audit buffer or the person's key that fails is 503
  `audit unavailable` before anything runs.
- **The airlock's tools only.** `tools` and `tool_choice` are 400: the caller's own tools are never offered to the
  model, and the model never calls a tool the airlock does not list.
- **Nothing is stored.** The pod opens no conversation at the backend and appends nothing, even when the airlock keeps
  conversations. No log line, span or metric carries a question, an answer, an earlier question, a system message or a
  key the caller chose.

**What a caller sends, and what the airlock does with it.** The question and every earlier user message are held to
the chat endpoint's rule (not blank, at most 4,000 characters); the last 20 earlier questions reach the airlock's memory
handlers, as stored questions do, which decide what the model is told of them. `system` and `developer` messages,
earlier `assistant` and `tool` messages and the sampling settings are never read. A field the airlock does not take is
400, never dropped.

**What it does not promise.** The earlier questions are the caller's word (see [Residual risks](#residual-risks)), and
the system text the caller sends does not count. An answer built outside AIsolate from this one is the outside system's
own: AIsolate grounds the answer it gave.

## Pod isolation

AIsolate's guarantees are application code, and they hold while the code behaves. The pod pair is the layer
that holds when it does not: a model steered into a tool call by a prompt injection, hostile or buggy code in an
airlock, a remote code execution in a dependency. A beaten process reaches only what its own pod may reach. A
deploy runs a Java airlock's code in the backend as well, outside this boundary ([Residual risks](#residual-risks));
a Python airlock's code never runs there.

| Level | Bounds | Mechanism |
|---|---|---|
| Application | what may be said: rows, passages, tools, the text that leaves | token validated twice, admission, rules into SQL, silent deny, evidence |
| Network | what each pod reaches | the namespace's default-deny and one policy per pod, below |
| Code | what runs | images pinned by the release's tag, or by digest where the installer sets one (a digest wins), the chart and the controller both refusing a reference without a digest once `allowTags` is off; the Java images are distroless (a JRE and its libraries, no shell, no package manager), the Python ones the same with the interpreter; each airlock's code fetched from the backend at start and its sha256 checked against the digest its `Airlock` names, a mismatch or a failed fetch failing the start ([Where an airlock's code comes from](#where-an-airlocks-code-comes-from)); read-only root filesystem, the fetched code only in the pod's `/tmp` |
| Credentials | what each pod holds | both pods of an airlock hold the roles of the data sources the airlock resolves, and nothing of any other airlock but, in a borrowing airlock's pod, the secret of each lending to it; neither holds a ServiceAccount token |
| Discovery | which pod a user's token reaches outside its airlock's path | the release's `aisolate` Service selects only the discovery pods: the airlock image with the `aisolate-discovery` list alone, no documents, no code, no data source, no model, so discovery and a stray chat path (404) carry no token to an airlock's code. |
| Process | memory, CPU, rollout | its own pod with limits, under the restricted Pod Security Standard (non-root, no capabilities) |
| Kernel | what a kernel exploit reaches | `platform.airlock.runtimeClassName` (gVisor, Kata) on every pod the controller renders: airlock, MCP server and discovery |

The isolation is only as real as the cluster's CNI: a CNI without NetworkPolicy support enforces nothing and says
nothing. `helm test` proves from inside the cluster that an airlock pod and an MCP server are unreachable except
through the ingress (a lending version's airlock pod is also reachable from its borrowers' airlock pods on 8082; for the
Services `test.lendingServices` names, the test also proves that port unreachable from a pod that borrows nothing,
[Install, Verify](install.md#verify)).

## Network policies

| From | To | Allowed |
|---|---|---|
| ingress controller | airlock pod `:8080` | the airlock's chat path |
| ingress controller | discovery pod `:8080` | discovery, `/.well-known/` and any chat path no airlock's rule matches (404), through the release Service |
| gateway pod | the admin's peer for the host of each LLM URL of the models its `gateway.models` names, and no other model's host | the model API; a gateway has no MCP server and no data source, and its other rules (the identity provider, kube-dns, the trace collector, the backend's ingest port) are an airlock pod's |
| connector pod | the admin's peer for the host of its tool server's URL (and the egress proxy only when that host, the identity provider's or the trace collector's is proxied) | the one outside server it takes tools from; a connector has no model, no data source, no MCP server and no lending pod to reach, and no rule for the ingress controller, since no person asks it ([Connectors](#connectors)) |
| airlock pods of a borrowing airlock, every chat version of it | the airlock pod of the lending version, `:8082` alone, one rule per lending ([Lending between airlocks](#lending-between-airlocks)) | the lending port, on no Ingress; not the lending airlock's MCP server, not another of its versions |
| airlock pod | its own MCP server `:8081` | `POST /mcp` with the token, the only ingress the MCP server's policy admits |
| airlock pod | the admin's peer for the host of every LLM URL of the airlock's catalog, a Bedrock model's endpoint included | the model API; a Bedrock request is signed and passes through the egress proxy unchanged when its host is proxied ([Amazon Bedrock](bedrock.md#the-egress)) |
| airlock pod, MCP server | the admin's peer for the host of every data source the airlock resolves | the data sources' roles |
| airlock pod, MCP server, discovery pod | the identity provider | JWKS and discovery, directly or through the egress proxy |
| airlock pod, MCP server, discovery pod | kube-dns | port 53 |
| airlock pod, MCP server, discovery pod | the admin's peer for the host of `platform.observability.otlpEndpoint`, when set | traces over OTLP/HTTP, names and counts only ([Observability](observability.md#what-never-goes-into-a-span)) |
| a pod labelled `aisolate.dev/scraper: "true"`, any namespace | airlock pod, MCP server, discovery pod `:9464`, the management port no Service exposes | `/actuator/prometheus` without a token, and health; nothing else listens there ([Observability](observability.md#metrics)) |
| airlock pod, MCP server | the backend's ingest port `:8085` (with the AIsolate UI) | the airlock pod `POST /v1/audit/events`, `POST /v1/audit/keys` and, for an airlock that keeps conversations, `POST /v1/conversations/open`, `POST /v1/conversations/exchanges` and a person's history, `GET` and `DELETE /v1/conversations/{space}/{airlock}[/{id}]`; both `GET /v1/code/…` of their own version; the port answers nothing else |
| backend (with the AIsolate UI) | the peer of `platform.identity.operators.egress` and, when it differs, the peer of `platform.identity.egress`, each on its port alone; HTTPS to a public address, once for both, whenever either provider has no egress peer | the operators' identity provider's keys, for the API's tokens, and the users' identity provider's discovery document and keys, to check a person's token when a pod opens their conversation or asks for their history ([Conversations](#conversations)) |
| backend (with the AIsolate UI) | the peer and port of `platform.metrics.egress`, when `platform.metrics.queryUrl` is set | Prometheus's HTTP API, the backend's fixed queries for Monitoring's charts, scoped by the series' `space` label |
| backend (with the AIsolate UI) | the peer and port of `platform.tracing.egress`, when `platform.tracing.queryUrl` is set | the trace store's query API, `GET /api/traces/{id}` for Monitoring's trace page; the browser never calls it ([Observability](observability.md#in-the-aisolate-ui)) |
| backend (with the AIsolate UI), with the `aws-kms` provider | the peer and port of `platform.audit.keys.awsKms.egress` or, when it names none, HTTPS on 443 to any public address; and the peer and port of `platform.audit.keys.awsKms.credentialsEgress`, when set | KMS, which makes and opens every person's keys ([Person keys](#person-keys)); the AWS credentials, from STS for IAM roles for service accounts or from EKS Pod Identity's agent at `169.254.170.23` port 80. The public rule excepts private and link-local addresses, and opens 443 to every public address from a process that also runs a Java deploy's code ([Residual risks](#residual-risks)): in production name KMS's VPC endpoint as the peer and, for IAM roles for service accounts, STS's in `credentialsEgress`; with EKS Pod Identity, `credentialsEgress`, which names one peer, stays the agent at `169.254.170.23/32` port 80 ([The master key in AWS KMS](install.md#the-master-key-in-aws-kms)) |
| anything else | airlock pods, MCP servers, discovery pods | denied |

The door changes no policy. Its path, `…/versions/{version}/mcp`, is under the same prefix as the chat's, which the
version's Ingress already routes to its airlock pod, and the airlock pod already reaches its MCP server and the
backend's ingest as the table says. The MCP server stays unreachable from outside its pod pair, so no agent reaches it
except through the door's gates.

With the AIsolate UI installed, its pods share the namespace with their own policies inside the default-deny.
A host on `platform.egress.proxy.domains` gets no direct rule: the pods reach it through the egress proxy
(CONNECT only, port 443, exact names, every connection logged). An airlock whose resolved URLs name a host
neither mapped nor proxied is Invalid and runs nothing.

### Lending between airlocks

A lending adds an ingress rule to the policy of the lending version's airlock pod and an egress rule to that of each
chat version of the borrowing airlock, on 8082 alone. A gateway of the borrowing airlock gets none, and a connector,
which borrows nothing, gets none either. A connector that is a lending version takes the ingress rule as any lending
version does. The MCP server's policy is unchanged: its own airlock pod alone. The lending's secret is a Secret of the
namespace, `lending.<lender>.<borrower>`, so whoever reads the namespace's Secrets reads the lending secrets.

What answers on 8082 is the lending entry ([The lending entry's path](#the-lending-entrys-path)): the lending airlock's
pod serves the tools lent to the borrowing airlock there, and the borrowing airlock's pod calls them ([A borrowed
call](#a-borrowed-call)). A request that proves no
borrower is 404 before its token is read ([What the 404 covers](#the-lending-entrys-path)), and the chat port serves no
lending path, so a secret opens nothing on the port the Ingress reaches. The secret proves which airlock asks, not which
person: the person's own token is checked after it, and a call still needs a person's token and a pod the
NetworkPolicy lets through.

### Connectors

A connector ([Concepts](concepts.md#connectors)) is a pod that holds the client secret of an outside tool server and
reaches that server, and it is asked by no person. What the controller renders keeps it small: it has no model, data
source or MCP server, no Ingress and no rule for the ingress controller, a Service on the lending port alone, and a
NetworkPolicy that reaches kube-dns, its one tool server's host, the trace collector, the backend's ingest port and the
identity provider.

A connector's pod serves the lending entry, in lending's order with three additions: the exchange of the person's
token, the tool server's list and the call. It runs no model, no handler and no rule: the pod admits the request, asks
the outside server as the person and writes the call's line.

```mermaid
sequenceDiagram
    autonumber
    participant Borrower as Borrowing airlock's pod (workforce-cost, for Eric)
    participant CP as connector's pod (archive v1)
    participant IDP as Identity provider
    participant TS as Tool server (archive)
    Borrower->>CP: POST :8082/lending/mcp, tools/call search_minutes, AIsolate-Lending, Bearer token
    Note over CP: the secret, the token, the buffer and Eric's audit key, Eric admitted, never a machine client
    CP->>IDP: RFC 8693 exchange, Eric's token for audience archive-api, the client's secret
    IDP-->>CP: a token for Eric, audience archive-api alone
    CP->>TS: tools/list as Eric (handshake first), Bearer exchanged token
    TS-->>CP: the tools Eric may use, each with readOnlyHint
    Note over CP: the tool lent, listed by the version and marked read-only; Eric's limit
    CP->>TS: tools/call search_minutes, Bearer exchanged token
    TS-->>CP: a result
    Note over CP: rows or passages, one tool_call line with tool_server
    CP-->>Borrower: the result as any lent call's
```

In this order, each step ending the request where it refuses. A list takes the person, the exchange and the list alone,
with no buffer and no key, since it leaves no line:

| Step | Checks | A refusal answers | Line |
|---|---|---|---|
| 1 to 4 | The secret, the token, the method and the stated version, the body, as at any lending entry | 404, 401, 405, 415, 413, 400 | none |
| 5 | For a call, the audit buffer and the person's audit key | 503, nothing sent to anyone | none |
| 6 | The person: a role the connector's space or airlock lists. A token without an e-mail from a client the airlock's `access.clients` lists, a machine client's, is refused whatever its roles | A list: no tools, nothing asked. A call: 200 with the connector's empty result (the bytes a server's answer with nothing left has), nothing asked | one `refusal`, `role` or `client` |
| 7 | The exchange of the person's token (below) | A list: `-32603`. A call: a failed call, `exchange_refused` or `exchange_unreachable` | one `tool_call`, error |
| 8 | The tool server's list, asked as the person at each request and never kept | A list: `-32603`. A call: a failed call, `server_unreachable` or `server_failed` | one `tool_call`, error |
| 9 | For a call, the tool: lent to this borrower, listed by the version, and listed by the server with `readOnlyHint: true` | `-32602` `Unknown tool: <name>`, one sentence for every cause (not lent, not listed by the version or the server, not marked, outside the protocol's shape) | one `refusal`, `tool` |
| 10 | The person's limit, shared with their calls at the door and through every borrower | `-32000` `Tool call limit reached: <n> calls per minute` | one `refusal`, `limit` |
| 11 | The call, then the conversion of the answer | A failed call in the entry's fixed sentence, its word on the line | one `tool_call` |

A person the connector does not admit is judged before the exchange, so neither the identity provider nor the server
learns that they tried. A call that cannot be recorded is refused before anything is sent: at step 4, when its
arguments nest deeper than its line holds, as at every lending entry; at step 5 when the buffer or the key is missing;
and between the two, with the body's own refusal (400, `-32602` `Invalid params`, no line), when anything else keeps
its line from being written ([Connectors](connectors.md#what-each-request-carries)).

**The exchange.**

- **The request.** `POST` to the identity provider's token endpoint, form-encoded, the client authenticated with its
  secret by HTTP basic (RFC 6749, 2.3.1), and five parameters and no other: `grant_type` (RFC 8693's), `subject_token`
  (the person's token as the entry received it), `subject_token_type`, `requested_token_type` and `audience`. It
  carries no `traceparent` and no header of AIsolate's. Neither the person's token nor the exchanged one is put in an
  address.
- **The audience is always sent.** Without it the identity provider answers a token that names every audience the
  client may ask for, AIsolate's own among them, and a tool server holding such a token could ask an airlock as the
  person ([Install](install.md#a-connectors-identity-provider)). So the connector fails the request, `exchange_refused`,
  when the token that comes back does not name the tool server's audience or names one of the audiences the pod
  accepts.
- **Refused or unreachable.** An answer of 400, 401 or 403, or a token that fails the audience rule, is
  `exchange_refused`. No answer within one second (the connection included), no connection, any other status (a
  redirect is never followed), an answer that is no JSON holding a JWT access token with an `aud` and a numeric `exp`,
  and a token endpoint that could not be found are `exchange_unreachable`. Neither is retried. The connector reads the
  exchanged token's `aud` and `exp` and nothing else, without checking its signature: it came from the identity
  provider's endpoint, over the pod's own connection, in answer to its own request. An answer of the identity
  provider, the token's or the discovery document's, is read to 64 KiB and no further; past it, it is no answer
  (`exchange_unreachable`).
- **Kept in memory.** An exchanged token is kept by the SHA-256 of the person's token and the tool server's id, until 5
  seconds before the earlier of its own end and the person's token's, for at most 1,024 people (the entry that ends
  soonest goes first); a failed exchange is not kept. A token the tool server answers 401 or 403 (to the handshake, the
  list or the call) is dropped: that request fails as `server_failed` and is not retried, and the person's next request
  exchanges anew. A question with three calls costs one exchange. A pod that restarts starts with none.
- **Written nowhere.** No token, and not the client's secret, is in a file, a log line, an exception message, a span, a
  metric or an audit line.
- **The token endpoint** is the install's `platform.identity.tokenUri` when it gives one
  (`AISOLATE_CONNECTOR_TOKEN_URI`), else the one the issuer's discovery document names, read at the first exchange and
  kept; a discovered address is taken only when it is an absolute `https` address or has the issuer's own scheme, so a
  document cannot turn an `https` issuer's exchange into a clear one.

**What goes to the tool server, and what never does.** The exchanged token, in `Authorization: Bearer`; the protocol's
own headers; the call's `traceparent`, which holds ids alone; and the tool's name and the arguments as the model wrote
them. Never the person's AIsolate token, the lending's secret, the client's secret, an `AIsolate-` header, `tracestate`,
`baggage` or a `_meta` member. The address is the one the airlock names, and no redirect is followed, so the exchanged
token goes there and nowhere else. The pod does not retry. The person's token goes to the identity provider alone.

**What comes back** is the entry's own: a tool server's error text, its status line and the identity provider's answer
never reach the model, a line or a span; a failed call is one of three fixed sentences ([Connectors, Change and
failure](connectors.md#change-and-failure)). A request of the server's in an event stream (sampling, roots, elicitation)
is answered with the protocol's error for an unknown method, and a stream that ends before the response is `unreadable`.
No answer is read past `platform.connectors.maxAnswerBytes`.

### What a connector changes

A connector changes some of what AIsolate promises, for the outside tool alone. An airlock's own tools, and the rows
they return, keep every promise they had.

| Today | With a connector |
|---|---|
| The token is never exchanged | It is exchanged, in a connector's pod alone, for a token meant for one tool server |
| AIsolate holds no credential at the identity provider | It holds a client's secret, and still no access to people's accounts: it never searches, creates or changes a person |
| Rules are compiled into the query, and a denial is silent | For an outside tool the server decides. AIsolate promises who asked, through which airlock, and what was asked |
| Arguments are validated against the catalogue | For an outside tool, only their size is bounded |
| Combining never widens what a person sees | For an outside tool, as far as its server enforces it for the person |
| Every figure's subject, period and unit are checked | For an outside row, the reference and the value alone |
| A pod reaches its model, its data sources, its MCP server and the identity provider | A connector's pod reaches one outside host and the identity provider. A borrowing pod's reach is unchanged |

One change is not the outside tool's: the backend reads a connector's status, with one `GET` of its AirlockVersion that
its Role already allows, so that the AIsolate UI can show the version's state. It reads no Secret, and no credential
travels with it.

What does not change: a person needs a role on both sides, nothing is lent onward, an airlock's own tools read and
never write, the model never sees an identity or a credential, and no call is served without its record.

## Where an airlock's code comes from

A deploy brings the airlock's artifact (a jar, or a Python zip with its dependencies) to the backend, which keeps
it in its database with its digest, `sha256:<hex>` of the bytes; the `Airlock`'s `spec.jar.digest` names
it. At start each of the airlock's two pods fetches it from the backend's ingest port, `GET
/v1/code/<space>/<airlock>/<digest>`, with the airlock's code token
mounted into those two pods alone.
The pod writes the bytes to its `/tmp` (the root filesystem stays read-only), hashes them as they arrive
and refuses to start unless they hash to the digest;
the pod is not Ready until the code is loaded. The code
never travels through the API server or a ConfigMap, and no artifact size limit applies but the operator's
(`platform.backend.maxArtifactSize`).

## Context preparators

The developer's `ContextPreparator` handler runs in the airlock pod before the model sees the question. It
embeds the question through an LLM of the airlock's catalog (`aisolate.llm("gpt-embedding").embed(...)`), reads its data source by id
(`aisolate.dataSource("hr")`) as that source's role, keeps what the user's roles and e-mail allow
and adds the closest passages to the context under an evidence id. The predicates are the handler's own code.

The rules filter only what the tools return. A context preparator's passages reach every user the airlock admits,
as far as its own predicates let them, and they are evidence: gate 6 keeps the answer when they hold anything.
Who may ask an airlock is the gate for everything it serves, so list on the space only the roles whose holders may see all
of what every airlock's context preparators read, and on an airlock only those who may see all of its.

| Threat | Enters through | Held by | Left to the developer |
|---|---|---|---|
| Indirect prompt injection: a document or a tool's passages carry instructions | the passages in the model's context, and the passages a connector's tool returns | no credential in the prompt; passages and handler context travel in a user-role `<context>` message the preamble calls data, never in the system message, and a tool's passages arrive as the tool's result, which the preamble calls data too; only the version's own tools and those it borrows are callable, at most three calls an exchange; only text leaves | a wrong figure or misleading advice: `AnswerVerifier` handlers annotate, they do not block |
| Ranking leak: filtering after top-k reveals a restricted passage by its absence | the search query | the audience and owner predicates in the `WHERE` clause, before `ORDER BY` and `LIMIT`, as the template has them | the handler author's invariant |
| Embedding egress: questions and sections go to the embedding model | the embedding call | an LLM of the airlock's catalog, a local Ollama in the demo | a confidential corpus needs an embedding model inside the network |
| Model egress: an OpenAI-compatible or Bedrock model outside the network receives the questions, passages and tool results | the main LLM and code's `llm(id)` calls | its host must be one the admin mapped (`platform.egress.hosts`); its API key or Bedrock access keys stay in a Secret, never in a document, a response or a log line; no error or log line carries a Bedrock response body, which can quote the conversation | choose a provider whose terms fit the data; a key with the least scope (for Bedrock, the IAM policy of [Amazon Bedrock](bedrock.md#the-keys-and-the-iam-policy)) |

## Audit trail

Every chat request leaves one line, written by the airlock pod: one for each exchange that ran, answered or not, and one
for each request the airlock refused with a 403. A request at the door to an airlock's tools leaves one as well: a
`tool_call` line for each call it relayed, and a `refusal` line for each it refused after its token was valid (a 403, an
unlisted tool, a call past the limit). A request at the lending entry of a lending airlock's pod leaves the same lines and says which airlock it came from
([A lent call](#a-lent-call)); the borrowing airlock's own exchange line says which airlock lent each call it made
([A borrowed call on the exchange line](#a-borrowed-call-on-the-exchange-line)). A line is one JSON
object, so it can be searched and counted without parsing prose. It records who asked which airlock, what came of it and
what it cost. It never holds a row, a passage, a token or a prompt: the tools called, the number of rows each returned
and a hash of them, the evidence ids, the verifiers' verdicts, how many of the answer's figures are sourced. What it
does hold is the text of the exchange: the question, the answer, the answer's grounding and each tool call's arguments,
which would make the trail as sensitive as the conversations themselves. A pod with the backend therefore seals that
text with the public key of the person who asked, and writes a line that holds none of it in clear ([Sealed
text](#sealed-text)). A pod without the backend (`headless`) has no key to seal with and writes the text in clear: there
the trail is as sensitive as the conversations. So is a **development install** (`platform.audit.text: clear`, [Audit, A
development install](audit.md#a-development-install)), whose pods write the text in clear to the backend too: the admin,
the auditors and each space's developers read it, and the AIsolate UI says so on every page.

Where it goes: AIsolate keeps it. The airlock pod hands every line to the backend, which stores it in an
append-only table chained per airlock ([Audit](audit.md)); the AIsolate UI's **Audit** page and the API
read it back, for admins and the `aisolate-auditor` role, and for a space's developers its
own events alone. The pod also
prints each line to its stdout (`platform.audit.stdout`, on by default)
with nothing in front of the object, for a SIEM to collect:
a line that starts with `{"ts"` is an audit line, and no other line does. On a sealing install with the backend that is the
sealed line, the one the backend gets: a SIEM reads who asked which airlock and when, under which conversation id,
the outcome and the tools' names and row counts, and none of the text. On a development install it is the clear line, text included.

A sealed line, as a pod with the backend writes it (the `wrapped_key` and the grounding's ciphertext are shortened with `…`):

```json
{"ts":"2026-10-16T20:58:38.434Z","event":"exchange","trace_id":"4bf92f3577b34da6a3ce929d0e0e4736","space":"acme","airlock":"hr","version":"v1","revision":"7b2280eab4b5","user":"eric@example.com","client":"acme-chat","conversation":null,"text":"sealed","outcome":"answered","reason":null,"tools":[{"name":"read_my_records","data_source":"hr","rows":1,"rule_version":"v1.7b2280eab4b5","rules":["own-record"],"obligations_hash":"e5a7c1d94b2f08a63d1c7e9b4f20a8d5c3b61e7f9a04d2c8b5e1f36a7d90c4b2","sql_hash":"3f9a1c0d2b7e","rows_hash":"5c1e9b0a4d7f2e8c3b6a1d0f9e8c7b6a5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a","error":null}],"evidence":["ev-1"],"verifiers":[{"name":"FigureVerifier","verdict":"PASS"}],"figures":{"sourced":1,"computed":0,"unsourced":0,"mismatch":0},"model":{"provider":"ollama","name":"qwen3.6:27b-q4_K_M","calls":2,"input_tokens":1840,"output_tokens":212},"duration_ms":6114,"sealed":{"v":1,"key_id":"pk_00000000000000a1","wrapped_key":"OG4Zp9yBIE7+e3cSoQ9nCbPs…","parts":{"question":{"n":"35q+d3wU6T1viZyd","c":"trWS83i98+e5YvMmavU2begBdCbMWoDprPg6YHRz9Q6byOLO9Y+o0hxJ"},"answer":{"n":"Xvq7DTDjxGBAM7Cv","c":"qoS5Ni5TS0JiZC3HP9fG8uaeBf5rgnOsyfgiWNQT6H78akgE2whegaOU/eWgW0w7WvI="},"grounding":{"n":"bF+S9w4NfoDpCtj/","c":"rL2B5u78VXY3oWvR4vJCQwCm…"},"tools":[{"n":"wQjSk/LpP0FBuL6M","c":"XqFLbvy2iCaOCOGAeI4PHzlEj0KzKMgqw/RVUccd+jB9sITXJxae9NJNXdQ="}]}}}
```

| Field | Holds |
|---|---|
| `ts` | When the exchange began, ISO-8601 in UTC to the millisecond |
| `event` | `exchange` for a request that ran; `refusal` for one the airlock refused, with a 403 at the chat, on a chat version's OpenAI completions path or at the door, or at the door a call refused for its tool or the limit, or at the lending entry a call refused for its person, its tool or the limit (a gateway's refusals are the same event, with a 400, 403, 404 or 413: [Gateways](#gateways)); `tool_call` for a call the door or the lending entry relayed to the version's tools. A gateway's other two events, `gateway_request` and `gateway_answer`, have lines of their own, with the fields of [Audit, Gateway lines](audit.md#gateway-lines) |
| `trace_id` | The exchange's trace, its root span's trace id ([Observability](observability.md#traces)); `null` only where nothing traces, as in a test without a tracer |
| `space`, `airlock`, `version` | The version the request addressed |
| `revision` | The revision of the documents that version serves; see [Names, ids and revision](documents.md#names-ids-and-revision) |
| `user` | The token's `email`, else its `sub` (a machine client's token has no e-mail); never null |
| `client` | The token's `azp`, the OAuth client that asked; for a machine client, who asked. The PDF export and the XBRL `User` fact show it where `user` is `null` |
| `borrower` | A lending entry's `tool_call` and `refusal` lines alone: the borrowing airlock the call came from, `{"space", "airlock", "version"}`, written right after `client`. The version is the one the borrowing pod stated, which nothing proves ([A lent call](#a-lent-call)). Absent, not `null`, on every other line, so every other line keeps its bytes. Readable on a sealed line, and no part of the seal |
| `format` | `openai` on every line of a request in OpenAI's format to a chat version, its exchange's and its refusal's ([OpenAI's format](#openais-format)); absent, not `null`, on every other line. Readable on a sealed line, and no part of the seal |
| `caller_system_text` | `ignored` when such a request held a `system` or `developer` message, which the exchange never reads; absent otherwise. Readable on a sealed line, and no part of the seal |
| `conversation` | The id of the conversation the chat request named ([API](api.md#the-chat-endpoint)), `null` when it named none; the client's own id, up to 64 letters, digits, `-` and `_`, which may spell words: readable on a sealed line as on a clear one, and no part of the seal; no span, series or log line carries it. Always present, on a refusal's line too, and whatever the airlock's `spec.conversations` says: the line records what was asked, not what is kept |
| `text` | `sealed` on a line a pod with the backend wrote; `clear` on one a headless pod or a development install's pod wrote, whose text is in place. A line stored before sealing existed has no `text`, and the backend reports it as `clear` |
| `question` | Clear lines only: the message as it was sent. On a sealed line it is not there: it is in `sealed.parts` |
| `answer` | Clear lines only: what the user was told, "I don't know" included when the airlock replaced the model's answer; `null` unless the model answered. On a sealed line it is in `sealed.parts`, and only when the model answered |
| `outcome` | `answered`, `dont_know` (the answer is empty or begins with "I don't know"), `refused` (a 403, or at the door or the lending entry a refused call) or `error`. A `tool_call` line's is `answered` when the MCP server returned a result, one with no rows included, and `error` when the call failed, its kind in the tool's `error` |
| `reason` | A refusal: `role` (the token holds no role the space or the airlock lists, or has no e-mail and its `azp` is none of the airlock's machine clients), `client` (the `azp` is not admitted) or `tester` (the airlock admits the token, and the version is a draft whose testers do not list the token's e-mail, or the token has none); at the door the same three, with the airlock's `toolCallers` in the place of its callers, and two more: `tool` (the call names a tool the version does not list) and `limit` (the person has made their pod's share of `platform.tools.callsPerMinute` in the last minute: the whole figure on one replica, else `max(1, ⌊figure ÷ replicas⌋)` per pod). At the lending entry the reasons are `role`, `tester`, `tool` and `limit`, with the lending airlock's own `access.roles`, `access.clients` and testers, and never `client`. An error: `llm_unavailable` (the model server could not be reached or refused), `no_model_endpoint` (the airlock names a model this install has no provider for), `deadline` (the exchange's time was spent) or `internal`. Otherwise `null` |
| `tools` | A `tool_call` line's holds its one call, an exchange's entry as below ([A call at the door](#a-call-at-the-door)); a refusal at the door's holds none or the one call it refused, a refusal at the lending entry's the one call it refused, with its `name` and `args` alone, the rest `null`. An exchange's: one entry per tool call the model made: `name`, `args`, `data_source`, `rows`, `rule_version`, `rules`, `obligations_hash`, `sql_hash`, `rows_hash` and `error`. `args` are the arguments the call ran with, so the governed query can be re-run ([Verification, Re-running a tool call](verification.md#re-running-a-tool-call)); no masked value is among them. On a sealed line the entry has no `args`: they are in `sealed.parts.tools`. `rows` is `null` when the call failed. `rule_version` and `sql_hash` are the rules applied and the shape of the statement; `rows_hash` is the sha256 of the rows returned: an auditor re-running the governed query at the same revision gets the same hash, or sees that the data changed. `rules` is the names of the rules that matched the call (`[]` when none did), and `obligations_hash` the fingerprint of the restrictions the call applied: the lowercase hex SHA-256 of the canonical JSON of the rule version, the row filter with its bound values, the hidden columns, the masked columns and the minimum group size (`""` when nothing was applied). Two calls with the same fingerprint read under the same restrictions, whatever the rules' names; it differs between two people whose row filter binds their own identity, which is intended. Both are readable on a sealed line, no part of the seal. All five (`rule_version`, `rules`, `obligations_hash`, `sql_hash`, `rows_hash`) are `null` when the call failed, and `obligations_hash` is `null` too when the tool server sent none. `error` is `null` when the call returned evidence, else why it did not: `login_refused` (its data source refused the login), `unreachable` (it could not be reached) or `failed` (anything else); never the tool server's words, a credential or a statement. The entry of a call to a borrowed tool names the tool as `<airlock>/<tool>` and has one more key, `lender`, right after `name` ([A borrowed call on the exchange line](#a-borrowed-call-on-the-exchange-line)), and its `error` is `failed`, `not_lent`, `lender_unreachable` or `limit`, never `login_refused` or `unreachable` |
| `unavailable` | An exchange's line alone, and only when it holds one, right after `tools`: `[{"name", "error"}]`, each borrowed tool the exchange could not offer the model, `name` in the documents' form, in the order of the version's `spec.tools`, `error` `not_lent`, `lender_unreachable` or `failed`. None is among `tools`: it is no call. Absent, not `null` or `[]`, on every other line, so every other line keeps its bytes. Readable on a sealed line, and no part of the seal ([A borrowed call on the exchange line](#a-borrowed-call-on-the-exchange-line)) |
| `evidence` | The evidence ids the answer cites: those its sourced and computed figures, its tables and its quotes rest on, and any `[ev-1]` its text still names; passages and tool results alike; empty when nothing was answered |
| `verifiers` | One entry per verifier of the airlock: `name` and `verdict` (`PASS`, `WARN` or `FAIL`) |
| `figures` | The answer's figures by provenance, `sourced`, `computed`, `unsourced` and `mismatch`, a table counting once ([Verification](verification.md)): counts, never a value. `null` when nothing was answered |
| `grounding` | Clear lines only; on a sealed line it is in `sealed.parts`. The answer as the chat returned it, in pieces: `segments`, `figures`, `tables` and `quotes` in the shapes of [the chat endpoint](api.md#the-chat-endpoint), without what a cell held (no `value`, `subject`, `period` or `unit`): what the user was shown and where each figure came from, so the audit can show the answer with its provenance. `null` when nothing was answered |
| `model` | `provider` (the id the airlock names its model by), `name`, `calls` (model calls the exchange made, a failed one included), `input_tokens` and `output_tokens` summed over those calls. Both counts are `null` when the provider reported none. `null` as a whole for a refusal |
| `duration_ms` | From admission to the last event of the exchange |
| `sealed` | Sealed lines only, always last: `v` (1), `key_id` (the asker's key, `pk_` and 16 hex digits), `wrapped_key` (the line's key wrapped with it) and `parts`: `question`, `answer` and `grounding` where the line has them, and `tools`, one entry per tool call in the order of `tools`, `null` where the call recorded no arguments, `[]` without a tool call. A part is `{"n": …, "c": …}`, a nonce and a ciphertext, both base64 |

On a sealed line the readable fields stay together at the front, so a SIEM's line shows them first: `conversation`
follows `client` and `text` follows it, and `sealed` comes last; on a lent call's line `borrower` follows `client`, and
`text` follows `borrower`, or `conversation` on a refusal. Which parts are sealed, and how, is in [Sealed
text](#sealed-text).

A request with no valid token is answered 401 before the airlock reads it, so it has no line here; the identity
provider's log is where a failed or expired login is. The audit trail never enters the model's context: the
airlock writes it after the fact and reads it back nowhere.

### A call at the door

A `tool_call` line is the call's own record. It has no conversation, question, answer, reason, evidence, verifiers,
figures, grounding or model; the airlock pod writes `ts`, `event`, `trace_id`, `space`, `airlock`, `version`,
`revision`, `user`, `client`, `text`, `outcome`, `tools` and `duration_ms`, in that order, and `sealed` last on a sealed
line. Its one entry in `tools` is an exchange's entry, `rules` and `obligations_hash` included: the rules the MCP
server matched and the fingerprint of the restrictions it applied, as for a call the model made (both `null` when the
call failed; on a refusal at the door, whose call no MCP server saw, too). `client` is the agent's `azp`, `user` the person's
e-mail (their `sub` for a machine client). The arguments are the ones the MCP server ran, sealed as an exchange's tool
arguments are; a call that failed has none (`args: null`, `sealed.parts.tools: [null]`), as an exchange's failed tool
call has none. A lone surrogate in the arguments is relayed, recorded and sealed as `?` in both runtimes.

```json
{"ts":"2026-12-04T10:14:02.090Z","event":"tool_call","trace_id":"c2589454fa38716562deb301437e9ac7","space":"acme","airlock":"hr","version":"v1","revision":"7b2280eab4b5","user":"eric@example.com","client":"agents","text":"clear","outcome":"answered","tools":[{"name":"read_my_records","args":{"entity":"hr.compensation"},"data_source":"hr","rows":1,"rule_version":"v1.7b2280eab4b5","rules":["own-record"],"obligations_hash":"e5a7c1d94b2f08a63d1c7e9b4f20a8d5c3b61e7f9a04d2c8b5e1f36a7d90c4b2","sql_hash":"3f9a1c0d2b7e","rows_hash":"5c1e9b0a4d7f2e8c3b6a1d0f9e8c7b6a5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a","error":null}],"duration_ms":212}
```

The line above is a clear one, as a headless pod or a development install's writes it; on a sealing install with the
backend the same line is sealed, with `sealed` last and no `args`.

A refusal at the door is the existing `refusal` line with `conversation`, `question` and `answer` `null` and `tools`
either `[]` (a request that is no call, such as the handshake of a client the airlock does not admit) or the one call
it refused, with its `name` and `args` alone and the rest `null`. A refused `tools/call`, whatever refused it (`role`,
`client`, `tester`, `tool` or `limit`), names its tool and seals its arguments, as a chat refusal seals its question.
A request the door refuses before admission (401, 405, 400, 413, 415, 503, 404) leaves no line, nor does a method the door
does not serve (`-32601`), nor a `tools/call` whose tool name is outside MCP's grammar or whose arguments nest deeper
than 497 levels (400 `-32602`). The second is refused because its line could not be written: Jackson writes 500
levels at most and the line holds the arguments three below its top, so the call is never relayed without its line.

### A lent call

A call the lending entry relays is recorded as a call at the door is, and the line says which airlock it came from.
The airlock pod writes the `tool_call` line's fields in the order of [A call at the door](#a-call-at-the-door) with
`borrower` right after `client`; `text` then follows `borrower`. A refusal at the entry is a `refusal` line, in a
refusal's order, with `borrower` right after `client` and before `conversation`, so `text` follows `conversation` as it
does on every refusal. Its `reason` is `role` or `tester` (the person is not admitted), `tool` (a tool not lent to this
airlock, or one the version or its MCP server does not list) or `limit`, and it names the tool and seals its arguments,
as a refusal at the door does. `client` is the token's `azp` and `user` the e-mail, or the `sub` of a token without
one, as at the door.

```json
{"ts":"2026-12-05T09:21:07.642Z","event":"tool_call","trace_id":"7d4deef3dc15c5233aabbc34c02b1d31","space":"acme","airlock":"hr-contracts","version":"v2","revision":"25d47e24e424","user":"eric@example.com","client":"workforce-chat","borrower":{"space":"planning","airlock":"workforce-cost","version":"v1"},"text":"clear","outcome":"answered","tools":[{"name":"read_headcount","args":{"entity":"hr.headcount","department":"Engineering"},"data_source":"hr","rows":1,"rule_version":"v2.25d47e24e424","rules":["department-totals"],"obligations_hash":"094a23cf1ad953edb9e4e66b758a5871a7fa2c11eedba5fbd18a66f4fbc10e38","sql_hash":"410046b31209","rows_hash":"faa6dcfaaba5f325a7fadfefbd3f7e2b31a324080b633e14195b4b56d06a4924","error":null}],"duration_ms":388}
```

```json
{"ts":"2026-12-05T09:24:51.118Z","event":"refusal","trace_id":"7893fc148c67a1c51ee4abc71fbafe56","space":"acme","airlock":"hr-contracts","version":"v2","revision":"25d47e24e424","user":"jasmine@example.com","client":"workforce-chat","borrower":{"space":"planning","airlock":"workforce-cost","version":"v1"},"conversation":null,"text":"clear","question":null,"answer":null,"outcome":"refused","reason":"role","tools":[{"name":"read_headcount","args":{"entity":"hr.headcount","department":"Engineering"},"data_source":null,"rows":null,"rule_version":null,"rules":null,"obligations_hash":null,"sql_hash":null,"rows_hash":null,"error":null}],"evidence":[],"verifiers":[],"figures":null,"grounding":null,"model":null,"duration_ms":3}
```

`borrower.version` is stated by the borrowing pod in `AIsolate-Borrowing-Version`, and the entry checks only that it is
a version's label, so it can go readable on a line. Nothing proves it: a pod that holds a lending's secret can state any
label, and `borrower.space` and `borrower.airlock` are the borrowing airlock's, as the lending names it, which the
secret proves. A list and the handshake leave no line, and neither does a request the entry refuses before the person is
known (the 404, the 401, a stated version that is no label, a body the door would refuse, the 503 of a call that cannot
be recorded, a method the entry does not serve). A lent call counts once in `aisolate_lending_calls_total`, not in
`aisolate_door_calls_total`, and its refusal once more in `aisolate_lending_refusals_total` ([Observability,
Metrics](observability.md#metrics)).

A connector's pod writes these two lines for its outside tool server's calls, with one more field, `tool_server`, and a
tool entry of its own ([Audit, A connector's lines](audit.md#a-connectors-lines)); its refusal's `reason` is `role`,
`client`, `tool` or `limit`.

### A borrowed call on the exchange line

An exchange of an airlock that borrows tools is one `exchange` line, and each borrowed call the model made is an entry
of its `tools`, named `<airlock>/<tool>`. The entry has `lender`, `{"space", "airlock", "version", "kind"}`, right after
`name`: the lending version as `borrowed.json` names it, and its `kind`, `airlock` or `connector`, as `borrowed.json`
gives it (never read from a result). An own tool's entry has no `lender`, not even `null`. The entry's `rows` and
`rows_hash` are those of the lending airlock's answer, and `data_source` the lending airlock's own data source id; a
call that failed keeps its name, its `lender` and its `error`, every other field `null` (the lending entry answers a
failed call with its text alone, so it names no data source). A connector's answered call has its tool server's id as
`data_source` and `null` `rule_version`, `rules`, `obligations_hash` and `sql_hash`: the audit schema pins them to
`null` for a lender of kind `connector`, since no rule of AIsolate's applied. A connector's call that answered passages
has `rows` `null` and `passages` their number right after it, on that entry alone, and its `rows_hash` is the hash of
the passages ([Audit, A borrowed call](audit.md#a-borrowed-call)). The line's `unavailable` lists each
borrowed tool the exchange did not offer ([the fields](#audit-trail)); an excerpt of a clear line:

```json
…,"outcome":"answered","reason":null,"tools":[{"name":"hr-contracts/read_headcount","lender":{"space":"hr-acme","airlock":"hr-contracts","version":"v2","kind":"airlock"},"args":{"department":"Finance"},"data_source":"hr","rows":1,"rule_version":"v2.25d47e24e424","rules":["department-totals"],"obligations_hash":"094a23cf1ad953edb9e4e66b758a5871a7fa2c11eedba5fbd18a66f4fbc10e38","sql_hash":"410046b31209","rows_hash":"faa6dcfaaba5f325a7fadfefbd3f7e2b31a324080b633e14195b4b56d06a4924","error":null}],"unavailable":[{"name":"budget/read_budget","error":"not_lent"}],"evidence":["ev-1"],…
```

Both `lender` and `unavailable` are readable on a sealed line, in no part of the seal and in no part's additional
authenticated data, as `borrower` is; a borrowed call's `args` are sealed as any call's. The lending airlock's own line
for the same call has `borrower` ([A lent call](#a-lent-call)) and the same `trace_id`. The borrowing pod counts the call
in `aisolate_borrowing_calls_total` and each `unavailable` entry in `aisolate_borrowing_unavailable_total` ([Observability,
Metrics](observability.md#metrics)). A borrowed call is never the data error the UI shows for the airlock: its data
source is the lending airlock's, and an exchange that only borrowed neither names nor clears the airlock's own
([API, `GET /v1/audit/data-error`](api.md#get-v1auditdata-errorspaceairlockversion)).

### Sealed text

A pod with the backend seals four parts of an exchange's line: `question`, `answer`, `grounding` and each tool call's
`args`; a gateway's lines seal one: `request` on the request line, `answer` on the answer line.
Everything else stays readable, a tool's `error`, the `reason` and the `outcome` included: the backend filters,
chains and counts on the readable fields, and an auditor sees who asked which airlock and when, how it ended and
which tools ran, without what was said.

- **The scheme.** Each line gets one random AES-256 key. Each sealed part is encrypted under it with AES-GCM and a
  random 96-bit nonce of its own, and `c` is the ciphertext followed by the 128-bit tag; the plain value of a part is its JSON value in canonical form (keys sorted, no
  insignificant whitespace), as UTF-8. The line's key is wrapped with the public key of the person who asked,
  RSA-3072 (public exponent 65537) with OAEP, SHA-256 for the digest and for MGF1 and an empty label
  (`RSA-OAEP-256`), and the wrapped key goes on the line.
- **The additional authenticated data** of a part is
  `aisolate-audit-seal/v1|<space>|<airlock>|<version>|<ts>|<trace_id>|<key_id>|<part>`, where `<part>` is `question`,
  `answer`, `grounding`, `request` (a gateway's request line alone) or `tools[<i>].args` (`i` counts from 0) and a
  missing trace id is empty. A part copied to
  another line, to another key or to another place on its own line does not open.
- **The person is the token's `sub`.** On a sealing install the pod asks the backend for that person's public key at admission
  (`POST /v1/audit/keys`, [API](api.md#post-v1auditkeys)) and seals the line of the exchange with it, whatever the
  outcome: a request the airlock refuses with a 403 is sealed the same way. It keeps at most 10,000 keys, each for
  one hour, in memory. It holds public keys only: the private half stays wrapped in the backend's key directory
  ([Person keys](#person-keys)), so neither the pod, its buffer, its log nor a SIEM's copy can open a line.
- **Without a key there is no clear line.** A pod of a sealing install with the backend never writes the text in clear. When it cannot
  have the asker's key it refuses the request with 503 `audit unavailable`; with `platform.audit.failClosed` off it
  answers and drops the line, counted in `aisolate.audit.dropped`, and an airlock that keeps conversations still
  remembers the exchange ([Audit](audit.md#how-a-line-reaches-the-backend)).
- **A sealing install's backend takes sealed lines only.** It refuses with 400 a line whose question, answer, grounding or tool
  arguments are not sealed: one whose `text` is not `sealed`, that still carries one of those parts in clear, or
  whose `sealed` is no seal. It checks no more than that: the readable fields are stored as the pod wrote them. Lines stored before sealing existed stay as they are, `clear`, and are shown as before.
- **A development install seals nothing.** With `platform.audit.text: clear` ([Audit, A development
  install](audit.md#a-development-install)) none of the layers above holds: its pods ask for no key and write
  every line in clear, to stdout, to their buffer and to the backend, which takes a clear line (one that says
  `"text": "clear"` and holds no `sealed`, and on a gateway's line its own text alone) and still takes a sealed one. A
  gateway's pod is one of them: it asks for no key, the token's or a named person's, and writes its request, answer
  and refusal lines in clear. The key directory and the openings stay
  unused, and the admin, the auditors and each space's developers read every question, answer, grounding and
  tool argument as the line holds them. The setting is the install's alone: no space, airlock or version changes
  it, and a value that is neither `sealed` nor `clear` stops what starts with it, so an absent or mistyped setting
  never makes an install clear. The AIsolate UI says so on every page. A sealing install never writes a clear
  line, in the table, the buffer or stdout, once every airlock pod runs with `sealed`. After a switch from `clear`, a
  pod started while the install was clear writes clear lines to its stdout and its buffer until the controller renders
  it again; the backend refuses those lines, but a SIEM that collects stdout keeps their text. Clear lines written
  before the switch stay readable, in the table and in the SIEM ([Install, A development
  install](install.md#a-development-install)).
- **The chain covers the line as stored,** the ciphertext and the wrapped key included, so a changed sealed part
  breaks the chain as any changed line does.
- **A sealed line opens within an opening, and nowhere else.** Only the person's private key opens it, and neither
  the pod nor any endpoint of the backend hands it out: the backend uses it inside an opening ([Openings](#openings))
  and returns the text of the lines the opening covers, never the key. The private
  half is wrapped under the master key, so whoever can unwrap a person's keys can open every line sealed for that
  person ([Residual risks](#residual-risks)).

### Openings

An **opening** is a request by an auditor, or by a developer of a space for that space, to read one person's lines for a period and a scope, decided by an approver
([Audit, Openings](audit.md#openings)). Its layers:

- **Two people.** The request is the auditor's (`aisolate-auditor`), for any space, or a space's developer's, for
  that space alone; an approver (`aisolate-audit-approver`), never
  the requester by the token's `sub`, approves or denies it. The approver reads no audit line, and the admin reads
  what the auditor reads but requests nothing, even for a space whose list names them. A developer's request names a
  space they develop and a line in it, so it tells them nothing of the person's lines elsewhere; they read their own
  requests and their events, never another's, and the text of the lines their opening covers only in the spaces they
  develop as of the read. An install that sets `platform.audit.openings.approvals` to `1`
  approves a request as it is made, and its record says so.
- **Bounded.** An opening has a period of at most `platform.audit.openings.maxDays` days and optionally a space or an
  airlock; it stays open for `platform.audit.openings.hours` after its approval, and a request undecided after
  `platform.audit.openings.lapseDays` lapses. A read names its opening and is refused unless the opening is the
  caller's, approved and not ended.
- **Held briefly.** The backend unwraps the person's key on the first read and keeps it in memory for at most five
  minutes at a time, only after the `key_unwrapped` event has committed; it never writes it anywhere. The ending of an
  opening, and a restart, drop it.
- **Recorded before it is served.** Every step, every unwrap, every read that serves text and every line or key a read answers `unreadable` is an event of the record of openings,
  `audit_opening_events`: append-only (a role that may only INSERT and SELECT, and a trigger that refuses UPDATE,
  DELETE and TRUNCATE) and chained in one hash chain for the install, `GET /v1/audit/openings/verify`. An unwrap whose
  read the opening's end refused is recorded alone. Only a record that cannot be written leaves one out: the read is
  refused, no text is served without its record, the key is not kept, and nothing of that read is recorded, its
  unwrap included. Each event is printed to stdout as one JSON line for a SIEM. No event holds a question, an
  answer, a tool argument, a grounding or a key, and neither does a log line or a refusal.
- **Whole or not at all.** A line opens whole or is `unreadable`; never part of its text.
- **Each team opens its own line alone.** A lent call leaves two lines, and a request names a space or an airlock: the
  lending team may ask to read the arguments of the calls into its tools, the borrowing team its questions and
  answers, and neither reads the other's ([Lending, The audit trail](lending.md#the-audit-trail)).

### What the trail proves, and what it does not

- **Nothing changes a stored line unnoticed.** The backend writes and reads the table as a role that may only
  INSERT and SELECT, and a trigger refuses UPDATE, DELETE and TRUNCATE to every role. Only whole months leave,
  past the retention. Someone who switches the trigger off (a database superuser) and changes or deletes a line
  breaks its airlock's chain: `GET /v1/audit/verify` names the first line that no longer gives its hash
  (`altered`, a column changed behind the line's back included) or no longer follows the one before it
  (`removed`).
- **What the chain cannot show.** Someone who rewrites a line and every hash after it, or removes the newest
  lines, leaves a chain that verifies. Keep the verify's `head` and `events` outside AIsolate (in the period's
  report, a ticket, the SIEM) and compare: a shorter chain or another head is the evidence. The stdout copy in
  a SIEM is the second, independent record.
- **One airlock writes only its own lines.** The ingest takes a line, and the key endpoint answers, only with the
  ingest token of the version they name, HMAC-SHA256 of `<space>/<airlock>/<version>` under the install's key, which
  only the controller and the backend hold. A name that holds a slash is no version's. The Secret is mounted into
  that version's pod alone. Its NetworkPolicy reaches the backend's ingest port, which answers the ingest, the key
  endpoint, the code fetch and the conversation calls (the open, the append and the four history requests) and nothing else, so a pod that holds its users' tokens
  gains no route to the backend's API.
- **The ingest port's endpoints are those no user calls.** Every other backend endpoint names the roles that may call
  it; these check an airlock's token instead: the ingest and the code fetch each its own, the key endpoint and a
  conversation's open, append and history requests the version's ingest token, and the open and the history requests the
  person's token too ([Conversations](#conversations)).
- **What the airlock's own code could still do.** Its handlers run in the airlock pod's JVM and can read what
  the pod reads, its ingest token among them. Such code could post lines of its own, ask for keys, or print lines that look
  like audit lines to stdout. It cannot write another airlock's lines, change or remove a stored one (the pod has
  no route to the backend's database), or reach the backend's API through the ingest port.
  The trail is as trustworthy as
  every jar the airlock loads, and the airlock's developer answers for that code
  ([Residual risks](#residual-risks)).
- **Fail closed.** With `platform.audit.failClosed` on, the default, a pod whose buffer is full refuses every new
  question, and a pod that cannot have the asker's key refuses that asker's request alone, each with 503
  `audit unavailable`, rather than answer one the trail would miss; askers whose key it holds or can have are
  answered ([Audit](audit.md#how-a-line-reaches-the-backend)).

## The record of building

Every step of a version opened for building or built in the AIsolate UI is one row of `version_events`: who, when,
the space, the airlock and the version, its builder, and what the step carries (the version it was built from, a
note, why a version is Invalid, how long a draft was idle). The steps are `opened`, `closed`, `built`,
`publication_asked`, `approved`, `refused`, `withdrawn`, `stopped`, `restarted`, `invalid` and `repaired`. The table is
append-only, as `credential_events`, `audit_events` and `conversation_events` are: written as the role `aisolate_audit_writer`, which may
INSERT and SELECT, with triggers that refuse UPDATE, DELETE and TRUNCATE. A row joins the transaction of its step, so
the record never names a step that did not happen and no step happens unrecorded. The admin, the auditor and the
space's developers read the space's record, and a builder reads the rows of their own versions
(`GET /v1/spaces/{space}/build/events`). The record is kept by the names of the space, the airlock and the version,
and outlives a space: a space created later under the same id shows those rows. The audit trail keeps its shape: every
line already names the version that answered, and a draft's refusal is one more `refusal` line, with the reason
`tester`, naming the conversation the request named as every line does. The record of lending is its sibling
([below](#the-record-of-lending)).

## The record of lending

An append-only table, `lending_events`, holds the changes of what an airlock lends and of the models its rows reach:
`lent`, `tools_changed`, `version_moved`, `withdrawn` and `borrower_version`, each with who, when and the airlocks and
versions as they were then ([Lending, The lending record](lending.md#the-lending-record)). It is protected as the record
of building is: the role `aisolate_audit_writer` may INSERT and SELECT, triggers refuse UPDATE, DELETE and TRUNCATE, and
a row joins the transaction of its step. A reconciliation writes it just before each save that could change a lending
commits, and the backend's schedule writes it again every five minutes, as `aisolate`, so a path that forgot to mark its
transaction is recorded within five minutes. It outlives the airlocks it names. The admin, the auditor and the space's
developers read it ([API, The lending endpoints](api.md#the-lending-endpoints)), and it holds no question, answer or
argument: on a `borrower_version` row a developer of the lending space reads `actor: null` whatever their token carries,
since the lending team is told which version of the borrowing airlock answers with which model, and never who saved it;
the admin and the auditor, an auditor who also develops the space included, read it as stored.

`borrower_version` is how the lending team learns that its rows reach a new model, whatever save caused it. The record
does not know the models a handler names at run time (`aisolate.llm("…")`), only the model that answers the version.

### The trace page of a joined trace

An exchange that borrows joins the lending pod's spans to its trace. The trace page shows each team the spans of the
spaces it reads and nothing of the others' (`GET /v1/traces/{trace_id}`, [Observability, A borrowing
exchange](observability.md#a-borrowing-exchange)). A span's space is its own `aisolate.space`, else the space of the
tagged spans that first meet it from below within its own pod, else, within its own pod, its parent's. A process
counts as a pod's only when it names its instance, `service.instance.id`. What that does not settle is shown only to a
reader of every space in the trace, and a trace that holds more than 2,000 spans, whose answer from the store passes
8 MiB, or whose tree of the spans the caller is shown is deeper than 200 levels shows its audit line and none of its
spans. The rule is Security's, not Observability's: it is what keeps one team's steps, its tool and data-source
names, its row counts and its timings from the other. Spans hold no argument, no SQL and no row.

## Residual risks

- **The lending team's trust has no model limit.** The rows of a lent tool reach whatever model the borrowing airlock's
  version answers with, and the borrowing team can change it, in a save the lending team never makes. The record's
  `borrower_version` row tells the lending team afterwards, with the model's id, provider and name, and not the models a
  handler names at run time (`aisolate.llm("…")`). The lending team can withdraw the tool by editing its block.
- **The backend's "lent now" leads the pods by up to about 90 seconds.** The Lending section's `lends`, a version's
  `borrowed[].lent` and the deploy's check are worked out from the backend's rows at once, while the pods read their
  Secrets after the kubelet's sync. A new lending is served empty (`row_count` 0, no error) until the lending pod's copy
  is read, and a withdrawn entry reads `lender_unreachable` before `not_lent`; neither of those two lends anything that
  was not lent, and neither shows a person rows they may not read. One window fails open: a tool taken out of an
  entry that stays (the Secret and the network rules stay with it) is served until the lending pod and its MCP server
  read the refreshed `lent.json`, so for up to about 90 seconds a borrower can still be offered it and served its rows,
  for a person the lending airlock admits, while the backend already shows it as not lent. Taking out a whole entry
  closes the path when the controller writes the change ([Lending, Change and failure](lending.md#change-and-failure)).
- **The trace page's rule rests on separate processes, and on span ids.** Taking an untagged span of a pod into another
  space needs spans in that pod's process, so its instance id, a random UUID that leaves the pod only for the
  collector and the trace store, and a tagged span under the span, so its id. Code in a pod knows its own pod's
  instance and span ids, so it can misplace only its own pod's spans. The trace store itself shows every span, with
  those ids, to whoever the organisation lets read it: AIsolate scopes only its own trace page. And a holder of a
  lending's secret already chooses the trace id of the lending airlock's line, which is its own residual risk
  (below).
- **A gateway's pod sees every request and answer in clear** while one passes, as an airlock pod does. The sealed part
  protects the line the pod writes, not the exchange. No developer's code runs in a gateway pod, so only AIsolate's own
  code sees it.
- **A stolen token** lets its holder ask a gateway's models as that person until it expires, as it lets them ask an
  airlock, and a listed client's stolen secret, or a token it got with it, lets its holder ask as any person, with
  `asserted_by` naming the client.
- **Tool results in a gateway's requests** can hold data from the caller's systems. They are sealed in the request line
  (in clear on a development install) and an opening shows them to the requester; the gateway cannot tell what a caller's tool returned.
- **Growth.** A conversation of ten requests stores its history ten times, since a gateway keeps no conversation and
  the caller sends it whole: the audit trail's retention bounds it, and the two size limits bound each line as the
  backend stores it, since the gateway measures a request and a plain answer in the longer of their two forms: the
  canonical one the line carries, and the one with each decimal written in full, as a line in clear is stored (`1e999`
  counts a thousand characters, not six).
- **A relayed rejection may name the model provider's account or organisation.** A rejection of the model's server
  goes back to the caller as it came, a 429 included, since the caller needs it to back off. A rate-limit message can
  carry the provider account's organisation id: that is no credential, but the caller learns it. A 401 or 403 from the
  model's server is never relayed: it is 502 `credentials_refused`.
- **The install-wide egress proxy lets a pod reach any proxied host.** A gateway pod holds only its models' credentials
  and its NetworkPolicy names only their hosts, but the egress proxy, which the pod reaches, lets it connect to any
  host on
  `platform.egress.proxy.domains`, whatever model it is offering.
- **The documents are served whole.** A gateway pod's ConfigMap holds the `Global`, the `Space`, the `Airlock` and the
  version, as for any version: URLs and Secret names, no credential. It holds the whole catalogue's entries, though the
  pod is given the credentials of the models it offers alone.
- **A gateway pod's buffer is large.** Its audit buffer is `platform.gateway.auditBufferBytes`, 256 MiB, on an
  `emptyDir` sized at the buffer and, beyond it, half as much again or eight of the largest lines, whichever is more
  ([A gateway pod](configuration.md#a-gateway-pod)), which counts toward the pod's ephemeral-storage limit.
- **The connector's client secret and the exchanged tokens.** The secret is in a Secret of the namespace and in the
  connector's pod. Whoever holds it and a person's valid token can obtain that person's token for the tool servers the
  client may ask for; a client per connector narrows this. Those audiences include AIsolate's own: with the default
  client, `aisolate` itself, an exchange that asks for `aisolate` is answered with a token for the person that names
  `aisolate` (`aud` and `azp`, measured against Keycloak 26.8.2), which every airlock takes. So the secret and a
  person's token also reach that person's airlocks; the connector itself never asks for it and refuses such a token. The
  pod holds people's exchanged tokens in memory, for their lifetime, and a compromised connector pod can use them at its
  one server and nowhere else its network reaches.
- **An exchanged token may name more than its tool server.** The connector refuses a token that does not name the tool
  server's audience or that names one of AIsolate's own, and sends any other on as it came: a token naming the tool
  server and another audience as well reaches the tool server, which can present it wherever that audience is taken.
  The realm's mappers decide what else an exchanged token names; keep the exchange client's scopes to the tool
  servers' audiences ([Install](install.md#a-connectors-identity-provider)).
- **With the chart's Keycloak, the exchange crosses the cluster in clear.** The token endpoint the chart sets by
  default is Keycloak's Service, plain HTTP inside the cluster, so the client's secret and the person's token cross the
  cluster network unencrypted at each exchange, as the other hops inside the cluster do. An install that wants them
  encrypted sets `platform.identity.tokenUri` (or `platform.identity.issuerUri`) to an `https` endpoint, or encrypts
  the hop with its service mesh.
- **An outside tool's arguments are a way out.** The model writes them. In a version that also has governed or borrowed
  tools, an instruction hidden in a document or a row can make it put rows it read into them, and they reach the tool
  server and its logs. The rows are ones the person may see, the call carries that person, the server is the
  organisation's own, and the arguments are in the sealed record. Listing both kinds in one version is its developer's
  decision.
- **An outside server's word steers the model.** Its descriptions and its results are text the model reads, and nothing
  pins them: a compromised server can steer an exchange towards the airlock's other tools, for that person, within
  three calls. The line's `description_hash` shows a change from one call to the next.
- **The read-only mark is the server's own statement.** A server that marks a writing tool as reading has it offered.
- **Rows without labels.** A wrong unit, a wrong period or a wrong person in an answer over an outside server's rows is
  neither confirmed nor refused, `self` included, since a connector's rows carry no labels and none is the person's own;
  a computation over mixed units is not refused, and a value sent as text is text. The reference and the value are
  still proven ([Verification, Rows from an outside tool server](verification.md#rows-from-an-outside-tool-server)).
- **The record says what was asked, not that the answer was right.** A connector's line proves the call, its person and
  the hash of what came back. The tool server sees who uses the borrowing airlock, for the calls that reach it, and a
  trace id per call.
- **A connector's pod reaches the egress proxy only for what it needs, and then reaches every proxied domain.** Its
  NetworkPolicy has the proxy's rule when its tool server's host, the identity provider's (issuer, JWK set or token
  endpoint) or the
  trace collector's is proxied. The proxy has one domain list for every pod it admits, so a connector whose tool
  server's host is itself proxied reaches, through that list, every proxied domain, the model hosts included, though its
  own NetworkPolicy names no model. Map a tool server's host in `platform.egress.hosts` instead: a tool server is one of
  the organisation's own servers, inside its network ([Documents](documents.md#an-airlocks-tool-servers)).
- **A version may change kind.** A version without code may become a gateway through its form, and back; the old
  endpoint's callers then get 404. Every line carries the revision, so the trail stays unambiguous. A version with
  code cannot become a gateway.
- **An invented conversation.** On a chat version's OpenAI paths the earlier user messages come from the caller, who
  can write what it likes there: at the chat endpoint the airlock itself stores them, here the caller's say-so is all
  there is. They reach the airlock's memory handlers, as stored questions do, which decide what the model is told of
  them, and nothing records them as the person's conversation. The tools, the rules, the grounding and the verifiers
  hold regardless, so what an invented question can change is the model's framing of the question, never which rows
  its person may read.
- **Ignored system text can surprise.** On a chat version's OpenAI paths an agent framework's author may expect their
  `system` or `developer` message to count. It does not: the airlock's own prompt is the only system text the model
  sees. The documentation says so, and the audit line records `caller_system_text` `ignored` when a request held one,
  so a surprise can be traced.
- **What an outside system says is its own.** On a chat version's OpenAI paths, AIsolate grounds the answer it gave,
  in the `aisolate` member of the answer. A system that rewrites or summarises it outside AIsolate gives an answer
  AIsolate did not ground.

- Bulk reading through the door. A person's token can take up to 100 rows per call and, by default, 30 calls a minute
  from an airlock that names the client as a tool caller. The rules bound what is visible, the limit bounds the pace,
  and every call is on record with the hash of its rows. The limit is per person (the token's `sub`) and per version,
  its pods each admitting their share, so a person with several tokens of one `sub` shares one limit, and two versions
  of an airlock have two. A person's calls through the version's lending entry count in the same window.
- What an outside agent says is its own. Through the door an agent gets rows, not an answer: AIsolate grounds nothing
  an agent builds from them, and the rows go on to whatever model that agent uses.
- A stolen token. Through a tool caller it reads rows as that person until it expires, within the rules of that
  person's roles and the limit. Tool callers are named one by one, with no wildcard, for this reason.
- The marks `_meta.door` and `_meta.borrower` are the airlock pod's word to its MCP server. Code that runs inside the
  airlock pod, which an airlock's developer writes, already reaches the MCP server with the tokens it sees, and can
  send either mark too: it changes which list admits the token, not whether a role is needed or which rules apply.
  The MCP server takes `borrower` on the word of whoever reaches it, as it takes `door`, and it is reachable from its
  own airlock pod alone (the NetworkPolicy, which `helm test` checks). Were it reached directly, a call carrying the
  mark would be admitted for the lent tools on a role holder's token through any client, since the lending form
  consults no caller list (`callers`, `toolCallers`): that list stops being a second lock for the lent tools. And the
  pod's one lent file is applied to whichever version the call's pin names. A holder of a lending's secret, on a pod the
  NetworkPolicy lets through, also chooses the `trace_id` on the lending airlock's line, since a proven pod's trace is
  taken ([Observability, Traces](observability.md#traces)).
- A `borrowed.json` entry's `kind`, `airlock` or `connector`, is the controller's word, written from the lending
  version's document and required of every entry: a file whose entry lacks it, or holds another word, is not the
  controller's, and its reader takes it for none.
- The borrowing pod holds the person's token, as every airlock pod does, and presents it wherever a tool is lent to
  that airlock, for the tools lent to it and no others: the address is the one `borrowed.json` derives from its own
  fields, and a file that names another lends nothing. The lending airlock admits the person by its own roles and
  rules, so the token buys the rows the person may read there and no more.
- Another team's figures are in the borrowing airlock's answers. They are in its audit lines' sealed text (the answer
  and its grounding), which whoever is granted an opening on the borrowing side reads ([Openings](#openings)), and in
  the person's conversations, which the person reads back; the borrowing airlock's handlers
  and model see the rows of the person asking, and that code can write them to its pod's log, as any airlock's
  handler can ([Documents, An airlock's lending](documents.md#an-airlocks-lending)). Two departments' rows that are
  harmless apart reach one answer together, and nothing here judges that.
- Text in one team's rows can steer the model towards another team's tools. The model reaches only the tools the
  version lists and the lending airlocks lend, only what the asking person may read there, and at most three calls an
  exchange, a borrowed one among them. An exchange that needs four sources cannot have them.
- Lending shows the lending team who uses the borrowing airlock. A lent call's line names the borrowing airlock, the
  version it states, the person's e-mail and the client, for every call that reaches the lending airlock's tools.
  Whoever reads the namespace's Secrets reads the lending secrets (`lending.<lender>.<borrower>`); a call still needs a
  person's token and a pod the NetworkPolicy lets through, and the secret proves the airlock asking, not the person.
- Sealing protects the line the pod writes, not the exchange. An airlock's handlers see the question and the answer
  while the exchange runs, and a handler that logs, posts or stores what it sees defeats the seal: the airlock's
  developer answers for that code.
- An airlock's own code could ask the backend for keys for subjects that do not exist, since it holds the ingest
  token the request is made with. The backend makes at most `platform.audit.keys.newPerMinute` new keys a minute
  (default 60) for one airlock, over all its versions, and answers 429 beyond. The count is in memory, so each
  backend replica counts its own. A key already made is never refused. Code that spends the airlock's minute makes
  every new asker of all that airlock's versions get 503 for up to a minute, or, with `platform.audit.failClosed`
  off, be answered with their lines dropped; and the keys it made stay in `person_keys`.
- Who asked which airlock, and when, stays readable on a sealed line: the space, airlock, version and revision, the
  user and the client, the conversation's id, the time and the trace id, the outcome and its reason, the tools'
  names, data sources, row counts, rules, fingerprints and hashes, a tool's error, the evidence ids, the verifiers' verdicts, the figures'
  counts, the model, the tokens, the duration and the key id. A reader of the trail learns which tools on which data sources an exchange
  used, how it was judged and what it cost, not its words, which only an opening reads.
- A development install keeps every question, answer, grounding and tool argument, and every request a gateway
  relays with its answer, in clear in the audit table, its buffer and the pods' stdout, for every one of its readers: the admin, the auditors and each space's developers, and
  whoever reads the database or a SIEM's copy. Never use it on an install that answers real people.
- The fingerprint (`obligations_hash`) hashes values a reader may guess among few candidates: a row filter that binds
  an identity value (a person's e-mail, an employee number) hashes that value, so a reader who can name the few
  candidates can test which one it was. It tells no more than they could test, as the readable fields of a line
  already say whose line it is.
- The version's code writes the result it returns, its rules and fingerprint included: a tool that builds its own
  result states its own `rules` and carries no fingerprint unless it copies one from a governed query's result. The
  fingerprint vouches for the governed query's obligations, not for a tool the developer wrote.
- While an opening is read, the backend holds one person's private key in memory, for at most five minutes at a time:
  whoever can read the backend's memory in that time reads it.
- A person's key opens all their lines. The period and the scope of an opening are the backend's to enforce, not
  the key's: a request for one day does not make the key open that day alone.
- With the `secret` provider the backend itself unwraps keys under the master key, so a compromised backend can unwrap
  any person's key, with or without an opening.
  Whoever can unwrap a person's keys (with `secret`, the `audit-key` Secret with the database; with `aws-kms`, the
  backend's AWS role, as far as the key policy lets it; or Java code a deploy runs in the backend, below) can open
  every line sealed for that person. Lines stored before sealing are in clear in the table
  and in every export, and a headless pod's stdout lines are clear, as are a development install's.
- The airlock pod's log is the stdout a SIEM collects. What AIsolate's own code writes in its log lines is names
  and counts, never the text: an exchange that fails unexpectedly is logged by the type and the frames of each
  exception in its chain, without the messages, which could quote it, in both runtimes. During an exchange, two
  lines can carry a message the airlock's code wrote: `handler <name> failed at <stage>` and
  `verifier <name> failed`. Each names the exception by its type, or gives the thrown exception's own message as
  written, not its causes', when it is of a type AIsolate raises for a wrong model id or a model that refuses the
  call (`LlmException`, Python: `LlmError`), or for a wrong data source id. AIsolate's own messages name a model or
  an id; the airlock's own code can raise those types too, holding any sentence, the question or the answer among
  it, as it can log the text itself, in clear, to that same stdout. The sealed line is unaffected.
- The tool server pod logs to its stdout too, in both runtimes, and sealing does not reach that log. During a tool
  call, AIsolate's own code writes names and codes there: a call that fails other than on its arguments is logged
  as `tool <name> on <data source> failed: <error>`, with `(SQLSTATE <code>, …)` for the database errors the
  failure is or wraps, then the type and the frames of each exception in its chain, without the messages, in both
  runtimes. A JVM error in Java (out of memory, an internal error) is not the call's failure: AIsolate writes no
  line for it, Reactor logs it at WARN and the servlet container at ERROR, both with its message and its trace, and
  the airlock gets HTTP 500 without the message. In Python, an exit or a cancellation is not caught either. A
  message could quote a value the database refused (in Python, which sends values untyped, a tool argument; in both
  runtimes, the asker's e-mail or a value stored in a row, when the SQL a plugin declares makes the database read
  it as another type), the SQL statement (Java's JDBC layer), or whatever a tool plugin's code wrote; the
  database's own log has the database's text. A tool plugin's own code sees the arguments and the rows while the
  call runs and can log them itself, in clear, to that same stdout, as a handler can.
- Whoever reads the backend pod's environment, or the `credentials-key` Secret, and the database reads every
  credential. The key opens the rows; the Secrets hold the same values in clear for the pods. Keep the Secret
  and the pod's `exec` to the operators who already hold the install.
- With the `secret` provider, whoever reads the `audit-key` Secret, or the backend pod's environment, and the database
  unwraps every person's keys, and opens every person's conversations. Lose that Secret and no person's key opens
  again, and no conversation: back it up, and keep it and the pod's `exec` to the operators who already hold the
  install.
- With the `aws-kms` provider, whoever acts as the backend's AWS role (the pod's credentials, or Java code a deploy
  runs in the backend) can have KMS open what the key policy lets that role decrypt: every memory key, and with them
  every person's conversations, and every audit key unless the policy leaves audit keys to per-opening grants, in
  which case only those with a live grant. Any other principal the key policy or a grant lets decrypt, or re-encrypt
  from, the key can do the same with the wrapped keys from the database (none on a key made for AIsolate alone, with
  only the statements [The master key in AWS KMS](install.md#the-master-key-in-aws-kms) gives), and so can the key's
  administrators, who can rewrite the policy. KMS logs each call with the person's subject, and each change to the
  policy. Lose the KMS key, or let its deletion complete, and no person's key opens again, and no conversation.
- An airlock that keeps conversations has the limits [Conversations](#conversations) lists: the backend can open
  anyone's conversations, the developer's code shares the pod that holds the ingest token and the people's tokens (and
  could fetch their history), a stolen token reads that person's history, old answers stay visible to their owner,
  a question and an answer are unsealed between the pod and the backend, a memory key that no longer opens is replaced (for each
  person who asks a question, on a backend started on a wrong master key), and PostgreSQL's own log is outside "counts only".
- The five-minute window is only as good as the identity provider's `auth_time`: a provider that reports a
  stale or forged time defeats it, and one that sends none turns reveal off, which fails closed
  ([Identity provider requirements](install.md#identity-provider-requirements)).
- A developer of a space can replace a credential of the space or its airlocks without seeing it through the
  API. A Java deploy runs the developer's code inside
  the backend process (next bullet), which holds `AISOLATE_CREDENTIALS_KEY`, `AISOLATE_AUDIT_KEY` (or, with
  `aws-kms`, the backend's AWS credentials) and the database password: a developer who deploys Java code can
  decrypt every credential of the install and unwrap every person's keys (with `aws-kms`, as far as the key policy
  lets the backend's AWS role), until deploys stop running code in the backend.
- A deploy runs a Java airlock's code in the backend. To list a jar's tools and handlers, the backend loads its
  plugin and handler classes
  inside the backend's process and before any check. That
  code holds what the backend holds: its ServiceAccount token (the namespace's Spaces, Airlocks
  and the Secrets it creates), its database password, `AISOLATE_CREDENTIALS_KEY` and `AISOLATE_AUDIT_KEY` (or, with
  `aws-kms`, the backend's AWS credentials), and the requests and tokens of everyone using the AIsolate UI.
  Being made Developer of a space is therefore code execution in the backend, whichever space. A Python project
  no longer does this: `aisolate build` imports its package on the developer's machine and writes
  `aisolate-manifest.json` into the zip, and the backend reads that manifest and the rule files without
  extracting the zip or importing anything ([The Python artifact](python-artifact.md)); the pods import the
  code and refuse to start when it differs from the manifest. Planned: the same manifest for jars.
- In the airlock pod, an airlock's handlers run in the pod's JVM. The class loader that loads them is no
  sandbox: they read the pod's environment, the passwords of the data sources the airlock resolves included,
  and `aisolate.dataSource(id)` hands them a plain `javax.sql.DataSource` on each, outside the rules. The pod
  pair is the boundary, not the class loader. Planned: the project's code runs in a container of its own.
- The MCP server accepts any valid `aisolate` token that reaches its port and does not check `azp` against a
  list of its own. It re-runs the airlock's admission, machine clients included, and the same rules, so the
  yield equals what that user or machine client may see anyway, and its NetworkPolicy admits only its own airlock pod to that port.
  For a call marked `borrower` it consults no caller list, as the lending entry does not (the marks' bullet above
  says what follows).
- Both pods of an airlock receive the user and password of every data source the airlock resolves, and may reach
  each of their hosts. A beaten airlock pod can query the tools' tables as their read-only role, outside the
  rules.
- Both hops, chat to airlock pod and airlock pod to MCP server, are plain HTTP inside the cluster, and so is the
  borrowing pod's call to the lending pod on 8082, which carries the person's token and the lending's secret and whose
  answer carries the lent rows in clear, and so is the pod's call to the backend's ingest port, which carries a person's
  token and their questions, and where it asks a person's public key: nothing authenticates the backend to the pod, so
  something that can answer in its place could hand the pod a key of its own and read the lines sealed with it. TLS
  there is the organisation's service mesh or certificates.
- DNS tunnelling through kube-dns stays open; only Cilium's DNS rules or a CoreDNS without upstream forwarding
  close it.
- Admission trusts the token's `email` as the identity provider issues it
  ([Identity provider requirements](install.md#identity-provider-requirements)). A machine client is admitted
  on its `azp` alone when the token has no e-mail: list only a confidential client whose single grant is client
  credentials, so no person signs in through it ([In production](integrate.md#in-production)).
- The airlocks on one data source share its role: any of them, beaten, yields the same rows. The pod pair buys
  process, resource and rollout isolation, not a second data boundary.
- The host map is the install's, not a space's: any airlock may name any host the admin mapped.
- A global data source is every space's: any airlock of any space may read it from code, as its role, and any
  developer sees its URL. By design: a database one space alone may read belongs on that space.
- An airlock the controller holds back fails closed: everything it owns is deleted until it is valid again, so
  its pods never answer on access lists the documents have since narrowed. The price is availability: a broken
  deploy, an unmapped host or an invalid install setting takes the airlock down rather than leaving it on its
  last good revision ([What the controller checks](release.md#what-the-controller-checks)).
- On the chat path an airlock that exists but refuses the user answers 403, one that does not exist
  404: any valid token can tell which names exist.
- `min_group_size` holds per query, not across queries. Two aggregates that each cover enough people can differ
  by one: the sum over a department minus the sum over that department without one name is that person's value.
  A role allowed `aggregate` with a minimum group size can therefore learn an individual's value with a few
  calls, and a prompt injection can make the model place them. Give `aggregate` only to roles that may know the
  values it sums.
- A Bedrock model's access keys are long-lived: they do not expire. They sit in a Secret and in the pod's
  environment, as an API key does, and an airlock's code in the pod can read the environment. Rotation is the
  operator's ([Amazon Bedrock](bedrock.md#the-keys-and-the-iam-policy)).
- Where Bedrock processes a request is not AIsolate's to prove. AIsolate reads the model id and
  `platform.llms.bedrock.crossRegion` refuses the kinds it does not admit, but AWS does the routing; the record is
  AWS's own, `additionalEventData.inferenceRegion` in CloudTrail for a request through a profile; a model id's
  request was processed in the event's `awsRegion` ([Amazon Bedrock](bedrock.md#where-bedrock-processes-a-request)).
- Models differ. A family the live tests did not prove may behave differently in tool calls or in the format request;
  the fallback to words covers a refused schema, and [Amazon Bedrock](bedrock.md#what-was-proven) lists what was proven.
- A model outside the network, Bedrock included, receives the prompts, passages and tool results under its
  provider's terms. Choosing a provider whose terms fit the data stays the operator's decision.
- A builder can write a prompt that makes a version look official, or answer badly. The approval is the control; the
  tools, the rules and the grounding hold whatever a prompt says.
- A deploy can break built versions. They become Invalid, visible to their builders, and run nothing, never silently
  wrong.
- A draft's document names people. Every other document names roles and never people; a draft's
  tester list is e-mails in a cluster document, and whoever reads the `AirlockVersion` resources reads them.
- A builder may pick any model the airlock sees, one outside the network included when the admin or a developer defined
  one. The catalogue is the boundary ([Amazon Bedrock](bedrock.md) and the other providers alike). On an airlock that
  keeps conversations, the opened version's memory handlers tell that model what a tester asked the airlock's other
  versions in the conversation the draft is asked in, the sample chat's `default` one included
  ([Drafts](#drafts)).
- A space with many builders runs many pod pairs. The limits bound them ([Build a version](build.md#limits)).
- A controller older than the backend, a rolled-back image for one, renders a draft without its testers: the draft
  then answers everyone its airlock admits, never more.
- A backend older than the release that brought builders, started on a database that holds built versions, does not
  know them and applies every one, stopped and withdrawn ones included, as an ordinary version that answers everyone
  its airlock admits. Going back is done as [Install](install.md#upgrade) says.
- Applying an older definition of `AirlockVersion` while drafts run makes the API server drop their tester lists from
  what it holds. The backend's next sync of each space, after a write in it or its periodic one
  (`AISOLATE_CLUSTER_RESYNC`, five minutes by default), finds that and removes such a draft from the cluster, unless
  the API server refuses the install's `Global` then, when the sync removes only what runs nothing; until it is
  removed, a draft the controller renders again (on its own resync, its restart, or any change to the resource)
  answers everyone its airlock admits. [Install](install.md#upgrade) says what to do instead.
- A discovery pod older than this release lists a draft to everyone its airlock admits. Only the listing: the draft's
  own pods still refuse.
- `email_verified` is not consulted, so the identity provider is trusted to release only e-mails it stands behind: a
  tester is the person the token's e-mail names.
- An admission webhook that does not support dry runs keeps every new draft out of the cluster, since the dry run
  itself fails. Nothing is deleted then: a draft the cluster already held stays as it was, its earlier testers
  included, while the save answers `not applied`.
- Whoever applies `AirlockVersion` documents by hand, outside the backend, owns what they write: a document without
  `spec.draft` is no draft.
- Data leaves through the allowed destinations: in the answer, or to a model outside the network, which sees the
  prompt by design.
