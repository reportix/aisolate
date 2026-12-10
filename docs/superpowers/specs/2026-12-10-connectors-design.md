# Connectors: an outside tool server's tools, lent as an airlock lends: design

- **Date:** 2026-12-10
- **Status:** designed section by section on 2026-12-10; this document awaits review; not yet built; the
  exchange of section 4.4 was proven by hand the same day
- **Decisions taken with:** Federico Cavalieri
- **Related:** [Lending tools between airlocks](2026-12-05-lending-tools-design.md), whose lending entry, record
  and borrowing side this design reuses; [Model gateway](2026-12-02-model-gateway-design.md), the first version
  that is not a chat version, whose way of declaring a kind this design follows;
  [Outside agents](2026-12-02-outside-agents-design.md), the opposite direction: an agent outside that uses an
  airlock's tools; [Audit text sealing](2026-12-02-audit-text-sealing-design.md), which seals the lines

## 1. Problem

An airlock's tools are written for AIsolate. A tool is a plugin in the version's code, it reads a PostgreSQL data
source through a governed query, and the rules are compiled into its SQL. That is what makes the promises of an
airlock possible, and it is also a wall: an organisation that already has tools cannot bring them.

Such tools exist before AIsolate arrives. A team has a search over its documents, a query service whose columns
change with each question, a system of record with an interface of its own. Many are published as servers of the
Model Context Protocol. They hold their own authorization, and their owners consider them done.

AIsolate gives such an organisation two ways today, and neither is enough.

- **Rebuild the tool as a plugin.** It asks a team to redo what works. Some tools cannot be rebuilt at all: a tool
  that runs SQL a model wrote is the opposite of a governed query, and a tool over a database that is not
  PostgreSQL has no data source.
- **Keep the application outside, behind a gateway.** Its model calls pass through AIsolate and are recorded for
  the person. Its tools, its conversations and its answers stay outside: nothing checks a figure, nothing keeps the
  conversation sealed for the person, and no builder can use those tools.

What is missing is a way for an airlock to use a tool that stays where it is, under its owner's authorization,
with AIsolate's isolation, identity and record around each call.

## 2. Goals and non-goals

**Goals**

- An airlock can use the tools of a tool server outside AIsolate. The server stays as it is, apart from one mark
  on each tool (section 5.5).
- The team that owns the server decides which airlock uses which tool, and can withdraw it.
- The server learns who is asking from a token of its own, issued by the organisation's identity provider for the
  person. It never receives the person's AIsolate token.
- The pod that runs the model and a team's code never reaches the server and never holds a credential for it.
- Every call leaves a record sealed for the person, written by a pod of the team that owns the server.
- An answer that uses an outside result is grounded as any answer: a figure cites a cell, and words are quoted from
  a passage.
- What AIsolate does not enforce for such a tool is said wherever the tool shows: on the pages, in the audit trail
  and beside the figure.

**Non-goals**

- Enforcing rules on an outside tool. Which rows come back is the server's decision.
- Tools that change something. Only tools their server marks as reading are offered.
- A vendor's server outside the organisation's network, which needs a credential per person.
- Checking whom a row is about, its period or its unit for an outside result.
- Any feature of the tool protocol other than tools, and any content other than text.

## 3. Decisions

| # | Decision | Chosen |
|---|---|---|
| 1 | Whose tool servers | The organisation's own, inside its network, which share AIsolate's identity provider |
| 2 | How the server learns who asks | A token exchange at the identity provider. Never the person's token as it is, and never AIsolate's own word for who asks |
| 3 | What a result becomes | Rows when it is a list of flat records, passages otherwise: the two kinds of evidence AIsolate has. No new status of an answer |
| 4 | Outside tools beside governed ones in one version | Allowed, and made visible wherever the version shows |
| 5 | Reading only | Only a tool the server itself marks as read-only is offered |
| 6 | The mechanism | A connector: a third kind of version, whose airlock lends the server's tools as any airlock lends |

Four rules follow from them and hold throughout:

- **An outside server enters AIsolate as one more lender.** Everything lending promises holds for a connector: both
  sides admit the person, the owner decides per airlock and per tool, nothing is lent onward.
- **Every request to the server carries the person,** the listing of its tools included.
- **A connector's pod runs no model and no team's code.** It holds the credential and the only route to the server.
- **Nothing from the server can set one of AIsolate's own marks.**

The names of fields, events, settings and limits below (`connector`, `toolServers`, `audience` and the rest) are
this design's own choices, open to review. So are the choices marked "this design's call".

## 4. What each side writes

### 4.1 The tool server, on the airlock

The team that owns the outside system makes an airlock in its own space and defines the server on it:

```yaml
apiVersion: aisolate.dev/v1
kind: Airlock
metadata:
  name: archive
spec:
  space: records
  access:
    roles: [employee]                # who may reach its tools at all
  toolServers:
    - id: archive
      url: https://archive.internal.example/mcp
      audience: archive-api          # the audience the server's tokens name
      clientId: aisolate             # optional; the default is AIsolate's own audience
      secretRef: records-archive-ts-archive-k3x9pa
  lending:                           # as today
    version: v1
    to:
      - space: planning
        airlock: workforce-cost
        tools: [search_minutes]
```

- **Only an airlock defines a tool server.** The space and the install do not: a tool server has one owning team,
  and lending is how another team reaches it.
- **The secret is typed once,** in the airlock's form, by the admin or a developer of the space. It is sealed and
  stored as a model's key is, in a Secret the airlock owns; the document holds its name alone.
- **The address is `https`.** Plain `http` is taken only for a service inside the cluster, a host that ends in
  `.svc` or `.cluster.local`. It holds no user, no query and no fragment. This design's call.
- **The host must be one the admin mapped,** in `platform.egress.hosts` or among the proxied domains, as for a
  model's or a data source's host.
- Each `id` is defined once on the airlock.

### 4.2 The connector version

```yaml
apiVersion: aisolate.dev/v1
kind: AirlockVersion
metadata:
  name: archive-v1
spec:
  airlock: archive
  version: v1
  connector:
    toolServer: archive              # one of its airlock's tool servers
  tools: [search_minutes, read_minute]   # the server's tools it offers, by the server's names
```

A version with a `connector` block is a connector, as a version with a `gateway` block is a gateway.

- **It has no model, no prompt, no stages and no code.** `llm`, `llms`, `prompt`, `preLLM`, `postLLM`, `jar`,
  `draft` or `gateway` beside `connector` is refused, each by name.
- **It lists at least one tool,** by the name the server gives it. A name with `/` is refused: a connector borrows
  nothing.
- **It is never asked a question.** It has no chat endpoint, no door and no route from outside the cluster. It
  serves the lending entry and nothing else.
- **It is made in the AIsolate UI or through the API,** or as a document in an install without a backend. A deploy
  carries no connector, since there is no code to deploy: an `aisolate.yaml` with `spec.connector` is refused, as
  one with `spec.gateway` is.
- **It cannot be a draft and cannot be opened for building.** A builder reaches its tools through a version that
  borrows them (section 6.4).
- Its versions differ in the tools they offer. `lending.version` picks one, as for any lending airlock.

Nothing forbids a chat version beside a connector in one airlock. The guide recommends one airlock per tool
server, so that its roles and its lending say one thing.

### 4.3 Lending and borrowing

Both are lending's, unchanged for the teams.

- The connector's airlock lends with its `lending` block: the version, and for each borrowing airlock the tools.
  The tools are checked against the connector's `tools`.
- A borrowing version lists `archive/search_minutes` beside its own tools. A deploy that names a tool not lent to
  its airlock is refused in lending's one sentence.
- A team lends its connector's tools to an airlock of its own in the same way.
- A connector counts among the airlocks a version borrows from (`platform.lending.maxAirlocks`).

### 4.4 At the identity provider

The exchange needs a client at the organisation's identity provider, in the realm of the application users. Until
now AIsolate held no credential there.

| What the identity provider's admin sets | Why |
|---|---|
| A confidential client, with a secret, whose id is the tool server's `clientId` | AIsolate authenticates the exchange with it |
| That client may exchange tokens | The standard exchange, RFC 8693 |
| People's tokens name that client in their audience | An identity provider exchanges a token only for a client the token is meant for. With `clientId` left at `aisolate`, the audience every token for AIsolate already names, nothing changes in people's tokens |
| The client may ask for the tool server's audience | The exchanged token is meant for that server alone |

The install guide gets these steps for Keycloak, and the demo's realm gets them.

**Proven on 2026-12-10,** by hand, against the identity provider image the product builds from (Keycloak 26.8.2)
with this repository's test realm, before this design was merged. What was set: a confidential client `aisolate`
with the switch "Standard token exchange"; the tool server as a client of its own; and a client scope with an
audience mapper for it, among the default scopes of `aisolate`. What was measured:

| Case | Result |
|---|---|
| A person's token from the chat's client, a public one, exchanged for the tool server's audience | A token for the same person, with their roles and e-mail, issued to `aisolate`, whose audience is the tool server alone. It ends when the person's token ends. 12 to 27 ms |
| The same request without the `audience` parameter | A token whose audience holds `aisolate` as well: an airlock would take it |
| A wrong secret | Refused, 401 |
| An audience the client may not ask for; an audience that does not exist | Refused, 400 |
| A token that does not name `aisolate` in its audience | Refused, 403 |
| An expired token; a text that is no token | Refused, 400 |
| The client without the switch; a public client asking | Refused, 400 |
| The person's sessions ended at the identity provider, their token still within its lifetime | Refused, 400 |

Keycloak describes its exchange at <https://www.keycloak.org/securing-apps/token-exchange>. Plan R repeats these
cases as an automated test before it builds on them.

One client may serve every connector, or each tool server may name a client of its own. That is the admin's
choice. A client per connector keeps the secrets apart; it needs each such client in the audience of people's
tokens.

### 4.5 What a save refuses

The block's and the version's own rules are the loader's, from the one function the loaders and the backend share.

| Sentence | When |
|---|---|
| `toolServers[<i>].url must be https, or http for a service inside the cluster` | the address is neither |
| `toolServers[<i>].audience is required` | no audience |
| `toolServers <id> is used by the connector <v>; take the version out first` | a save drops a tool server a connector names |
| `connector.toolServer is required` | a `connector` block that names none, an empty block included |
| `connector.toolServer <id> is no tool server of this airlock` | the airlock defines none of that id |
| `connector: a connector has no <field>` | a chat field, `draft` or `gateway` beside the block |
| `tools: a connector lists at least one tool` | none listed |
| `tools: <a>/<t> is a borrowed tool: a connector borrows nothing` | a name with `/` |
| `tools: <t> is lent by this airlock's lending (lending.to[<i>]); take it out of the lending first` | lending's own sentence, for a connector's tool |

A tool the server does not list, or lists without the mark, is not a refusal of the save: nothing in AIsolate
reaches the server when a version is saved. It shows when the tool is asked for (section 9).

## 5. The path of a call

```
person → asking airlock's pod → connector's pod → identity provider (the exchange)
                                                → the outside tool server
```

### 5.1 What the controller prepares

For a connector version the controller renders one pod, the Java airlock's image, as for a gateway.

- **No MCP server pod, no model, no data source.** The pod starts without a main LLM, as a gateway's does.
- **It serves the lending port, 8082, alone.** Its Service names that port and no other, no Ingress rule routes to
  it, and its NetworkPolicy admits the borrowing airlocks' pods there and nothing else.
- **It may reach** the tool server's host, by the admin's peer for it or through the egress proxy; the identity
  provider; the backend's ingest port, for audit lines and people's keys; DNS; and the trace collector when one is
  set. No model's host and no data source's.
- **It is given** the tool server's address, audience and client id, and the secret from the airlock's Secret, the
  lending files and the person's call limit. No other pod is given the secret.
- **The lending files are lending's.** `lent.json` holds what the connector lends when it is its airlock's lending
  version. Its `borrowed.json` is empty.
- **A borrowing airlock's `borrowed.json` gains `kind`** on each entry, `airlock` or `connector`, written by the
  controller from the lending version's document. The asking pod takes the kind from this file and never from a
  result (section 6).

A connector is Invalid and runs nothing when its tool server's host is neither mapped nor proxied, when it names a
tool server its airlock does not define, or, in an install without a backend, when the Secret it names is absent.

### 5.2 The checks

The lending entry's checks, in lending's order, with three additions. A refusal ends the request where it occurs.

| # | Check | On failure |
|---|---|---|
| 1 | The secret: it says which airlock borrows | 404, no line, before the token is read |
| 2 | The person's token; the method, the body and the stated borrowing version | 401; 405, 415, 413, 400 |
| 3 | For a call: the audit buffer and the person's audit key | 503, nothing sent to the server |
| 4 | The person: a role the connector's space or airlock lists. A token without a person, a machine client's, is never admitted | A list answers no tools and asks nothing of the server; a call is refused in silence with an empty result and a `refusal` line, reason `role` or `client` |
| 5 | **The exchange** (section 5.3) | A list fails; a call is a failed call with `exchange_refused` or `exchange_unreachable` on its line |
| 6 | **The server's list,** asked for this request as the person (section 5.5) | A list fails; a call is a failed call with `server_unreachable` or `server_failed` |
| 7 | For a call: the tool is lent to this airlock, the version lists it, and **the server lists it with the read-only mark** | `-32602` `Unknown tool: <name>`, one sentence for every cause, and a `refusal` line, reason `tool` |
| 8 | For a call: the person's limit, `platform.tools.callsPerMinute`, shared with their calls through every borrower | `-32000`, and a `refusal` line, reason `limit` |
| 9 | **The call** (section 5.4), then the conversion (section 5.6) | A failed call, in the entry's fixed sentence, with its reason on the line |

- A person the connector does not admit is judged before the exchange. The identity provider and the server are
  not asked, so neither learns that the person tried.
- A call that cannot be recorded is refused before anything is sent, as at any lending entry.
- The list is asked at each request and never kept between two, as lending reads its files at each request. A tool
  that loses its mark or leaves the server stops at the next request. The cost is one more request to the server
  per call. This design's call.

### 5.3 The exchange

The connector's pod asks the identity provider's token endpoint, which it reads from the issuer's discovery
document, for a token meant for the tool server:

```
grant_type=urn:ietf:params:oauth:grant-type:token-exchange
subject_token=<the person's token, as the lending entry received it>
subject_token_type=urn:ietf:params:oauth:token-type:access_token
requested_token_type=urn:ietf:params:oauth:token-type:access_token
audience=<the tool server's audience>
```

It authenticates as the tool server's `clientId` with the secret.

- **What comes back** names the person, the server as its audience, and whatever roles the identity provider gives
  the person there. The connector reads its lifetime and its audience and nothing else.
- **The `audience` parameter is always sent.** Without it the identity provider answers a token that names every
  audience the client may ask for, AIsolate's own among them (section 4.4). A tool server holding such a token
  could ask an airlock as the person. So a tool server without an audience cannot be saved, and the connector
  never sends on a token whose audience names AIsolate: it fails the request instead (`exchange_refused`).
- **It is kept in the pod's memory,** by the hash of the person's token and the tool server, until it expires and
  never past the expiry of the person's own token. A question with three calls costs one exchange. The store is
  bounded, and a pod that restarts starts with none.
- **It is written nowhere:** no file, log line, exception message, span or audit line holds a token or the secret.
- **A refusal** (the person's session ended, the client may not exchange, the audience is not allowed) and **an
  identity provider that does not answer** within one second each fail the request, with their word on the line.
  Neither is retried.
- **One form of exchange,** RFC 8693. The exchange sits behind one interface in the connector, so that another form
  is an addition (section 15).

### 5.4 The request to the server

The Model Context Protocol, version 2025-06-18, over HTTP.

- **Headers:** `Authorization: Bearer <the exchanged token>`, the protocol's own, and `traceparent`, which holds
  ids alone. Never the person's AIsolate token, the lending's secret, an `AIsolate-` header or `baggage`.
- **The body** is the tool's name and the arguments as the model wrote them. No `_meta`: the marks AIsolate's own
  MCP servers read stay inside AIsolate.
- **The handshake** is the protocol's. When the server gives a session, the connector keeps it with the person's
  exchanged token and drops it with it.
- **An answer** is taken as JSON or as an event stream that holds one response.
- **Tools only.** The connector announces no capability of its own. A request from the server (sampling, roots,
  elicitation) is answered with the protocol's error for an unknown method, and its notifications are ignored.
- **No redirect is followed,** so the token goes to the address the airlock names and nowhere else. No retry.
- **Limits:** a second and a half for a list and fifteen seconds for a call. With the exchange's one second and the
  list a call makes first, a list stays inside the three seconds the asking side gives the lists of an exchange,
  and a call inside its twenty. An answer holds at most `platform.connectors.maxAnswerBytes`, and the request's
  body is bounded as at any lending entry.
- **AIsolate does not check the arguments against the tool's shape.** The server checks its own arguments, and
  AIsolate bounds their size. This design's call.

### 5.5 The tools the model sees

The asking pod asks each lending airlock for its tools at each exchange. A connector answers that list from the
server's, asked as the person, following the server's pages up to ten.

A tool is offered when all of these hold:

- it is lent to this borrower, and the connector's version lists it;
- the server lists it for this person;
- **the server marks it read-only:** `annotations.readOnlyHint` is `true`. A tool without the mark, or with
  `false`, is left out;
- its name and its input schema are the protocol's, and its description is at most 4,000 characters.

The model is given the tool's name, description and input schema as the server gives them, under
`<airlock>__<tool>` as for any borrowed tool. A tool left out is counted in a metric and warned about once per
pod. The asking side treats it as a tool no longer lent: it is not offered, and the person is told it was not
available.

The mark is the one change asked of a server. It is the server's own statement, and AIsolate cannot verify it
(section 11).

**Descriptions are not pinned.** Nothing in AIsolate reaches the server when a version is saved, so there is no
first copy to hold a later one against, and a server that would lie in a description could lie in its results.
The audit line of each call holds a hash of the tool as it was listed for that call, so a change shows afterwards.
This design's call.

### 5.6 What comes back

The connector turns the server's answer into the result an asking pod already reads, so that a connector's result
and an airlock's arrive in one form.

**A failed call.** `isError`, a JSON-RPC error, a status other than 200, no answer in time, an answer past the
size limit or one that is no result of the protocol: the entry's fixed sentence, as when an airlock's own MCP
server fails. The server's error text never reaches the model. Its kind goes on the line (section 7). The cost:
the model cannot correct a wrong argument from the server's message.

**The value.** The result's `structuredContent` when it has one; else, when its content is exactly one text block
that parses as a JSON object or array, that value; else none.

**Rows,** when the value is one of:

- an array of flat records;
- one flat record;
- an object with exactly one member, whose value is an array of flat records.

A record is flat when every value is text, a number, `true`, `false` or `null`, its keys are text of 1 to 64
characters, and no key is one AIsolate reserves inside a row (`self`, the mark of the asking person's own row).

| Member of the result | Holds |
|---|---|
| `entity` | The tool's name |
| `columns` | The records' keys, in the order first seen; at most 50, or the result is passages |
| `rows` | The first 100 records, a missing key as `null` |
| `row_count` | The rows kept |
| `truncated` | `true` when more than 100 arrived |
| `labels` | `null` |
| `data_source` | The tool server's id |

`rule_version`, `rules`, `sql_hash` and `obligations_hash` are absent: no rule of AIsolate's was applied.

**Passages,** for everything else that is text: each text block of the content, in order, is one passage; a
`structuredContent` that is not rows is one passage, its JSON text. At most 20 passages and 32,000 characters in
all; text beyond is cut and `truncated` set. The result holds `entity`, `passages` (the texts), `row_count` (their
number), `data_source` and no row.

**Dropped:** pictures, sound, files and links. A result with nothing left is an empty result, `row_count` 0.

One nested value makes the whole result passages, so nothing is lost without a trace: the model can still quote
it.

## 6. The asking airlock

Its team writes nothing new, and its pod's borrowing is lending's: the list, the call, the three calls an exchange
may make, the error words, the draft that calls for its testers alone. Three things change in the pod, in the Java
and in the Python airlock alike.

### 6.1 Passages from a tool

Today a passage comes from a context preparator, before the model is asked, and a tool's result is rows. A
connector's result may hold `passages`.

- It becomes passage evidence under the call's evidence id. A quote cites `passage` (`evidence`, `index`) and its
  words must be in the passage, as for a document.
- The model is shown `{"evidence_id", "passages": [{"index", "text"}]}`, and the preamble says that a tool's result
  may hold passages to quote.
- A figure cannot cite a passage. Digits the model types from one are `unsourced`, as from a document.
- **Only from a connector.** The pod takes `passages` from a lender whose `borrowed.json` entry says
  `kind: connector`. From an airlock it is an unreadable result, as any unexpected result is today.
- A result's `truncated` is shown to the model as `"more": true`, for rows and for passages, so that it does not
  take a cut list for the whole.

### 6.2 Rows without labels

A connector's rows carry no labels. For the rows of a lender of `kind: connector`:

- **A figure cites a cell and AIsolate writes the value in,** as always. The model still never types a value.
- **Claims of `about` are not judged:** whom the row is about (a name, or `self`), its period and its unit. Today
  a claim of `self` fails on a row without the mark. For an outside row AIsolate cannot know, and judging it would
  raise a false alarm on every answer about a person's own data from an outside system. The claim is neither
  confirmed nor refused.
- **What needs no label is still checked:** the reference resolves; `concept` against the column's name; the words
  beside a placeholder may not scale it, sign it or make it a percentage; a ranking is the evidence's own.
- **A computation cannot tell mixed units.** A sum over a column whose rows are in different currencies is
  computed. Section 11.
- **Text that looks like a number is text.** A value the server sends as `"78000.00"` is not computed with.
- **No row is ever marked as the asking person's own.** The connector emits no such mark (section 5.6), and the
  pod reads none from a connector's row.

The rows of an airlock's tools are judged as today, whatever labels they carry.

### 6.3 Where the mix shows

| Place | What it says |
|---|---|
| The version's Tools page | A tool borrowed from a connector is marked as an outside tool server's |
| The asking airlock's audit line | `lender` gains `kind`, `connector` for such a call |
| The answer | The evidence event gains `outside: true`; the chat says beside each such figure that the value is the server's and that whom, when and unit were not checked |
| The lending record | A team that lends to this airlock sees which connectors a version of it borrows from, as it sees its models |
| The Build page | A builder sees the same mark on the tool |

The chat's line that every figure was checked against its source stays: it remains true, and the note beside the
figure says what was not checked. This design's call.

### 6.4 Builders, verifiers, drafts

- A builder is offered a borrowed tool as today, a connector's among them, with the mark.
- A verifier is handed the evidence with its lending airlock, as today. The SDKs do not change: a team's verifier
  tells outside rows by the lending airlock's name. This design's call.
- A draft of the asking airlock calls a connector's tools for its testers alone.

## 7. The audit trail

One question leaves two records, joined by the trace id, as with lending.

**The connector's line,** written by its own pod, one `tool_call` per call:

- `borrower`, as on any lent call's line, and `tool_server`, the tool server's id;
- the arguments, sealed with the person's key;
- `rows` or `passages`, their number; `rows_hash`, over what was returned to the asking pod; `truncated`;
- `description_hash`: the SHA-256 of the tool's name, description and input schema as the server listed them for
  this call;
- on a failed call, `error`: `exchange_refused`, `exchange_unreachable`, `server_unreachable`, `server_failed`,
  `server_error` (the server answered an error), `unreadable` or `too_large`.

A refusal at the entry is a `refusal` line with `borrower` and its reason: `role`, `client`, `tool` or `limit`. A
list leaves no line.

**The asking airlock's line** is its exchange line as always. A connector's call on it names the lender with
`kind: connector` and the tool server as `data_source`, and holds no rule and no SQL hash.

- **Openings are unchanged.** The connector's team may ask to read the arguments of the calls into its server. The
  asking team may ask to read its questions and answers. Neither reads the other's.
- **Rows and passages are in no line.** Their hash is on both.
- **Spans** name the exchange, the list and the call, with counts and durations: no token, no argument, no row.

## 8. What each side sees

- **The airlock's Edit page** gains Tool servers: id, address, audience, client id, and the secret, typed once and
  never shown. An admin reads it back as any credential, and every store, read and refusal is on the record of
  credentials.
- **The new-version page** gains a third kind beside chat and gateway: the tool server, among the airlock's, and
  the tools by name.
- **A connector's page** shows its tool server, its tools and its state. It has no chat, no graph and no Try it.
- **The Lending section and the lending record** are lending's, for a connector as for any lending airlock: who
  borrows which tool, since when, with which models.
- **The API** carries `toolServers` on an airlock, without the secret, and `connector` on a version.

**A connector cannot be tried from the AIsolate UI.** Every request to the server carries a person from the
application users' identity provider, and the UI holds an operator's token. Its team lends a tool to an airlock of
its own and asks there. This is a limit of this design.

## 9. Change and failure

| What happens | What follows |
|---|---|
| The server is down or slow | A failed call of that exchange; the asking airlock keeps running and is not asked again in that exchange |
| The server stops listing a tool, or takes its mark away | The tool is not offered from the next exchange, and the person is told it was not available. A call already on its way is refused as an unknown tool |
| The secret is changed at the identity provider alone | Every call fails with `exchange_refused` until the secret is typed again |
| A person's session ends at the identity provider | The exchange is refused for that person from then on (`exchange_refused`), also while their token is still within its lifetime. The asking airlock checks the token itself and not the session, so its own tools answer until the token expires |
| The tool server's address, audience, client or secret is saved | The connector's pod restarts with them. For that moment a borrowed call fails as a lender that does not answer |
| The lending is changed or withdrawn | As lending: within about 90 seconds, with no restart |
| The connector's airlock or version is deleted | The lending's secret and network path go with it, as for any lending airlock |

The bounds hold whatever the server does: one lending airlock per call and never two, three calls an exchange, the
exchange's own time limit, the person's limit per minute.

## 10. What changes in what AIsolate promises

| Today | With a connector |
|---|---|
| The token is never exchanged | It is exchanged, in a connector's pod alone, for a token meant for one tool server |
| AIsolate holds no credential at the identity provider | It holds a client's secret, and still no access to people's accounts: it never searches, creates or changes a person |
| Rules are compiled into the query, and a denial is silent | For an outside tool the server decides. AIsolate promises who asked, through which airlock, and what was asked |
| Arguments are validated against the catalogue | For an outside tool, only their size |
| Combining never widens what a person sees | For an outside tool, as far as its server enforces it for the person |
| Every figure's subject, period and unit are checked | For an outside row, the reference and the value alone |
| A pod reaches its model, its data sources, its MCP server and the identity provider | A connector's pod reaches one outside host and the identity provider. An asking pod's reach is unchanged |

What does not change: a person needs a role on both sides; nothing is lent onward; an airlock's own tools read
and never write; the model never sees an identity or a credential; no call is served without its record.

## 11. Residual risks

- **Arguments are a way out.** The model writes an outside tool's arguments. In a version that also has governed
  or borrowed tools, an instruction hidden in a document or a row can make it put rows it read into them, and they
  reach the server and its logs. The rows are ones the person may see, the call carries that person, the server is
  the organisation's own, and the arguments are in the sealed record. Listing both kinds in one version is its
  developer's decision, and section 6.3 shows it.
- **The server's word steers the model.** Its descriptions and its results are text the model reads. A compromised
  server can steer an exchange towards the airlock's other tools, for that person, within three calls.
- **The read-only mark is the server's own statement.** A server that marks a writing tool as reading has it
  offered.
- **The exchange secret.** It is in a Secret of the namespace and in the connector's pod. Whoever holds it and a
  person's valid token can obtain that person's token for the tool servers the client may ask for. A client per
  connector narrows this.
- **The connector's pod holds people's exchanged tokens,** in memory, for their lifetime. A compromised connector
  pod can use them at its one server, and nowhere else its network reaches.
- **Rows without labels.** A wrong unit, a wrong period or a wrong person in an answer over outside rows is not
  caught, and a computation over mixed units is not refused.
- **The record says what was asked, not that the answer was right.** The connector's line proves the call, its
  person and the hash of what came back.
- **The server sees who uses the asking airlock,** for the calls that reach it, and a trace id per call.

## 12. Testing

Each promise has a test that fails when it breaks.

| Promise | Test |
|---|---|
| The server receives a token of its own, for the person | A fake tool server checks the audience, the subject and the client of every token it is given, and refuses the person's AIsolate token |
| Only a read-only tool is offered | A tool without the mark, and one that loses it between two exchanges |
| The asking pod never reaches the server | From inside the cluster: the network refuses it; the connector's pod reaches no model |
| A person the connector does not admit reaches nothing | No request at the identity provider or the server, an empty result, a `refusal` line |
| No call without its record | A full audit buffer at the connector refuses the call before the exchange |
| Nothing from the server sets one of AIsolate's marks | A record with a `self` key becomes a passage; a row of a connector is never the person's own |
| The secret and the tokens go nowhere | The pod's whole log, its spans and its lines, measured with hostile and malformed answers |
| A redirect does not move the token | A server that answers 302: a failed call, and no request at the second address |

- **The exchange against the identity provider's real image,** first of all, as an automated test with the test
  realm: every case of section 4.4, and a token that names AIsolate, which the connector must not send on.
- **A fake tool server in the test tree,** with a tool for each case of section 5.6 and of the failures: records,
  one record, a nested record, text, several blocks, a picture, an error, a slow answer, an oversized answer, a
  redirect, pages of tools, a request of its own to the client.
- **Conformance cases, for both airlocks:** rows wholly without labels, which no case covers today; a tool's
  passages and a quote from them; `about` claims on a connector's rows; `passages` from an airlock, refused; the
  truncated mark; the preamble.
- **The controller:** the pod, its Service, its policy and its env; Invalid for an unmapped host and an unknown
  tool server; `kind` in `borrowed.json`.
- **The backend:** each sentence of section 4.5, the secret's record, the marks on the version's page and in the
  lending record.
- **End to end, on a cluster:** a connector and its fake server in one space, an asking airlock in another with a
  governed tool of its own. One answer cites a governed figure, an outside figure and an outside quote; then a
  withdrawal, a lost mark and a stopped server, each checked against the lines it must leave.

## 13. Settings

| Setting | Default | Meaning |
|---|---|---|
| `spec.toolServers` (Airlock) | none | The outside tool servers the airlock's connectors may name |
| `spec.connector` (AirlockVersion) | none | Makes the version a connector of one of them |
| `platform.connectors.maxAnswerBytes` | 262144 | The largest answer taken from a tool server; past it, a failed call (`too_large`) |
| `platform.tools.callsPerMinute` | 30 | Unchanged; a person's calls through a connector count as their calls through any lending entry |
| `platform.lending.maxAirlocks` | 8 | Unchanged; a connector counts as one |

The time limits, the 100 records, the 50 columns, the 20 passages and their 32,000 characters are fixed.

The Helm chart lives in its own repository and needs the new value, both resource definitions and the
connector's Service and NetworkPolicy.

An install without a backend runs connectors, as it runs lending: the documents carry them, the organisation's
pipeline supplies the Secret a tool server names, and the lines go to stdout in clear.

## 14. Documentation to update

A new `docs/connectors.md`, for the team that owns a tool server and for the team that borrows from it;
`docs/security.md` (the path of a call through a connector, the exchange, the network policies, what changes in the
promises, the residual risks); `docs/documents.md` (the tool servers, the connector's block, what a save refuses);
`docs/concepts.md` (the third kind of version, the vocabulary); `docs/lending.md` (a connector as a lender);
`docs/verification.md` (a tool's passages, rows without labels); `docs/audit.md` (the connector's line, `kind` on a
lender); `docs/install.md` (the identity provider's steps, the outbound host); `docs/configuration.md`;
`docs/api.md`; `docs/build.md` (the mark on a tool); `docs/observability.md`; `docs/compliance.md`; and the release
notes.

## 15. Not in this design

- Tools that change something. They need a decision about confirmation by the person, about drafts and about a
  call that is made twice.
- A vendor's server outside the organisation's network, which needs a credential per person and a different
  question of trust.
- Another form of exchange: Microsoft's "on behalf of", which is another request; and AIsolate's own identity
  naming the person, which gives up the promise that a pod cannot invent one.
- Labels declared for an outside tool, for a team whose tool has a fixed shape and wants the full checks.
- Pinning a tool's description, with a developer's approval of a change.
- Checking arguments against the tool's shape, and passing the server's error text to the model.
- A machine client through a connector.
- A way to try a connector from the AIsolate UI.
- A tool server defined on a space or for the whole install.
- The protocol's other features (resources, prompts, sampling) and content that is not text.
- Another kind of database for an airlock's own tools, and a place for a gateway's caller to keep a person's
  conversation. Each is a design of its own.
- The demo. It gets its own design in the demo's repository: a small tool server beside the install, with one
  tool that returns text and one that returns records, lent to an airlock that also has governed tools.

## 16. Implementation plans

| Plan | Contains | Needs |
|---|---|---|
| Q. The documents and the controller | Sections 4.1, 4.2 and 5.1, the loaders' rules of 4.5 and the controller's half of 4.3: the tool servers and the connector's block in the documents and both loaders, the resource definitions, the pod, its Service, policy and env, a connector as a lending version, `kind` in `borrowed.json`, the controller's checks, the chart's part | Nothing |
| R. The connector's pod | Sections 4.4, 5.2 to 5.6 and the connector's half of 7. First the exchange against the identity provider's real image, as an automated test of every case of section 4.4, with the realm's steps for the install guide; then the request to the server, the list, the conversion and the lines; the fake tool server; `docs/connectors.md` | Plan Q |
| S. The asking side, rows | Section 6.2, the asking airlock's half of 7 and the truncated mark, in both airlocks, with their conformance cases. From here an outside tool that returns records works end to end | Plans Q and R |
| T. The asking side, passages | Section 6.1, in both airlocks, with its conformance cases and the preamble | Plan S |
| U. The backend, the AIsolate UI and the rest | Sections 6.3, 6.4 and 8, the backend's refusals of 4.5 and its half of 4.3: the forms, the secret, the refusals, a connector as a lending version, the marks, the lending record, the chat's note, the remaining documentation, the end-to-end run | Plans Q to T |

Each plan updates the documentation of what it builds.
