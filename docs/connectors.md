# Connectors

A connector lets an outside tool server, one the organisation already runs, lend its read-only tools to AIsolate's
airlocks. The team that owns the server makes an airlock, defines the server on it and makes a connector version that
lists the tools it offers. Other teams borrow those tools as they borrow any lent tool: their model calls them, their
answers cite the rows, and the person asking is the same person all the way to the server. This page is for both
teams: the one that owns the server and the one that borrows from it. The documents, the pod and the controller's part
are in [Documents](documents.md#a-connectors-document), [Configuration](configuration.md#a-connector-pod) and
[Security](security.md#connectors); this page says what the server must do, what happens to a call and what each team
sees.

## What a connector is

- **A third kind of version,** beside a chat version and a gateway ([Concepts](concepts.md#connectors)). It has no
  model, no prompt, no stage and no code, and nobody asks it: it has no chat endpoint, no door and no route from outside
  the cluster. It serves the lending entry and nothing else.
- **It lends as an airlock does.** Both sides admit the person, the owner decides per airlock and per tool, and
  nothing is lent onward ([Lending](lending.md)).
- **Its pod holds the credential and the only route to the server.** No model and no team's code runs in it, and no
  other pod is given its client secret.
- **Every request to the server carries the person.** The pod exchanges the token of the person asking, at the identity
  provider, for one meant for the tool server alone, and sends the server that token, the list of its tools included.
  The server never sees AIsolate's own token or secret, and AIsolate never sends a token as it is.
- **Reading only.** A tool is offered only when the server itself marks it read-only.

## The tool server

A tool server is a server of the Model Context Protocol, version 2025-06-18, over HTTP. It is one of the organisation's
own, inside its network, and it shares the identity provider that AIsolate's people sign in at. The team that owns it
defines it on its airlock with an address, an audience and the Secret that holds the client's secret
([Documents](documents.md#an-airlocks-tool-servers)). What the connector asks of it:

| The connector | The server |
|---|---|
| Sends `initialize` (`protocolVersion` `2025-06-18`, `capabilities: {}`, `clientInfo` `aisolate-connector`, version `1`), then the notification `notifications/initialized` | Answers the same protocol version, and answers the notification with a 2xx. Another version, or a notification refused, fails the request |
| Asks `tools/list` as the person, following `nextCursor` up to ten pages | Lists the tools it lets that person use |
| Calls `tools/call` with the tool's name and the arguments as the model wrote them | Checks its own arguments and answers a result in JSON, or as an event stream that holds the response |

### The mark on each tool

A tool is offered when the server lists it for this person, with `annotations.readOnlyHint: true` exactly (not the
text `"true"`, not `1`), and the version lists it and the lending lends it to this borrower. **A tool without the mark,
or with `false`, is left out**, whatever else the server says of it. The mark is the one change asked of a server. It is
the server's own statement, and AIsolate cannot verify it ([What AIsolate does not
enforce](#what-aisolate-does-not-enforce)).

A listed tool is also left out when it is outside the protocol's shape: a name that is no tool name, a name the server
lists more than once (whatever the marks of each listing, since which one it means cannot be told), an input schema
that is not an object of `type` `object` (its `properties` an object of objects, its `required` a list of text), a
description past 4,000 characters, or a number in the schema that cannot be written back as it came. The model is given
the tool's name, description and input schema as the server listed them, under `<airlock>__<tool>`
([Lending](lending.md#borrow-a-tool)). A tool left out is counted in a metric and warned about once per pod
([Observability](observability.md#metrics)), and the borrowing side treats it as a tool no longer lent.

### What each request carries

| Carries | Never carries |
|---|---|
| `Authorization: Bearer <the exchanged token>` | The person's AIsolate token, the lending's secret, the client's secret |
| `Content-Type: application/json` and `Accept: application/json, text/event-stream` | An `AIsolate-` header |
| `MCP-Protocol-Version: 2025-06-18` after the handshake, and `Mcp-Session-Id` when the server gave one | `tracestate` and `baggage` |
| `traceparent`, which holds ids alone | A `_meta` member in the body: the marks AIsolate's own servers read stay inside AIsolate |

The body is the tool's name and the arguments as the model wrote them.

- **A session is kept with the person's token.** One handshake is made per exchanged token, and the session the server
  gave, if any, goes with it and is dropped with it. A request that carried a session and is answered 404 drops it and
  fails; the next request makes a new handshake. No `DELETE` is sent.
- **Tools only.** The connector announces no capability. A request from the server (sampling, roots, elicitation) is
  answered with the protocol's error for an unknown method, and its notifications are ignored.
- **No redirect is followed,** so the exchanged token goes to the address the airlock names and nowhere else.
- **No retry,** of the exchange, the list or the call.
- **Time limits, fixed.** The identity provider's answer, the connection included: one second. The list, the handshake
  and every page included: a second and a half. A call: fifteen seconds.
- **The answer's size.** At most `platform.connectors.maxAnswerBytes` (262144 by default, at least 1); past it a call
  fails as `too_large` (a list or handshake answer that is too large is `server_failed`). The request's body is
  bounded as at any lending entry.
- **The arguments are the model's, checked by the server alone.** AIsolate bounds their size and does not check them
  against the tool's input schema. A tool server that needs its arguments right must say so in its answer.
- **No call without its record.** Arguments nested deeper than the call's audit line can hold, 497 levels (the line
  holds them three levels below its own, one deeper than the request, and its JSON nests at most 500 levels), are
  refused when the lending entry reads the body, as every entry refuses them
  ([API](api.md#the-door-to-an-airlocks-tools)): 400 and `-32602` `Invalid params`, with no line, nothing asked of the
  identity provider or the server and nothing taken of the person's limit. The bound is the line's in clear, whether the
  pod seals or not, since a sealed line opens to its clear form. A call whose line could not be written for any other
  cause is refused alike, before anything is asked, and the pod logs a warning for each such refusal, naming the type of
  what kept the line from being written and nothing of the call.

## The identity provider

The exchange needs a client at the organisation's identity provider, in the realm of the people who ask airlocks: a
confidential client that may exchange tokens, people's tokens that name it, and the tool server as an audience it may
ask for. The admin makes these once, and the steps for Keycloak, with the commands, are in [Install, A connector's
identity provider](install.md#a-connectors-identity-provider). Until they are made, every call fails as
`exchange_refused`. A token that names AIsolate's own audience is refused too, and the pod logs a line of its own for
it, its word followed by `the identity provider answered a token naming AIsolate's own audience`: the realm puts that
audience in the tokens it gives the exchange's client, and it must not.

## The airlock, its tool server and the connector version

The owning team writes three things, all described in [Documents](documents.md#a-connectors-document):

- the airlock, in its own space, with `access.roles` (who may reach its tools at all);
- `spec.toolServers` on it: the server's `id`, `url`, `audience`, optionally `clientId`, and the `secretRef` of the
  Secret the client's secret is typed into;
- a connector version, `spec.connector.toolServer` and `spec.tools`, the server's tools that version offers by the
  names the server gives them.

The host of the `url` must be mapped in `platform.egress.hosts` (or proxied; mapping it is better, see [Security,
Residual risks](security.md#residual-risks)), and the address is `https`, or `http` for a service inside the cluster. A
connector's versions differ in the tools they offer, and `lending.version` picks one.

## The owning team in the AIsolate UI

With a backend the owning team needs no documents. The airlock's page has a **Tool servers** tab after Data sources,
and the connector is a version made on the new-version page.

- **The Tool servers tab** lists each tool server with its Id, Address, Audience, Client (`AIsolate's own` for none) and
  Secret (`Kept as a Secret`, or `none`). Add and Edit open the form. The client's secret is typed there once, in a
  password field, and a typed secret is dropped from the page when its save comes back, refused or not. **View**, for an
  admin, reveals the **Client secret**, after a sign-in within the window ([Security,
  Credentials](security.md#credentials)). A tool server a connector names cannot be taken out of the list, or renamed:
  the save says `toolServers archive is used by the connector v1; take the version out first`
  ([Documents](documents.md#an-airlocks-tool-servers-in-the-aisolate-ui-and-the-api)).
- **A connector is made on the new-version page,** which offers **Connector** as a third kind, beside a chat version and
  a gateway: "Offers the tools of one of this airlock's tool servers, for other airlocks to borrow. It runs no model and
  no code, and is never asked." It takes a name, a description, one of the airlock's tool servers and the tools, one per
  line. The API makes the same with `POST …/versions` and `connector: {tool_server}`
  ([API](api.md#tool-servers-and-connectors)). A deploy never makes one: a project's version that names a stored
  connector is refused, and a project's `Airlock` that carries `spec.toolServers` is refused too. A deploy keeps the
  tool servers and their Secrets the airlock holds.
- **A connector's page** has no tabs. It shows the **Tool server** (Id, Address, Audience, Client), the **Tools**, and
  the **State**: the phase the controller reported (`Pending`, `Ready` or `Invalid`) and each problem, `unknown` while
  there is none, and whether its airlock lends from it ("Its airlock lends from this version", "Its airlock lends from
  version <v>" or "Its airlock lends nothing"). Its header has **Edit** (the description, the tool server and the
  tools), no Copy endpoint and no Open for building. In the airlock's table of versions its Endpoint is `—` and its
  Model `tool server <id>`. The airlock's Lending field offers a connector among the versions it may name.
- **A connector cannot be tried there.** The page says why: "A connector cannot be tried here: every request to its
  server carries a person, and this page holds an operator's sign-in. Lend a tool to an airlock of your own and ask
  there." To try it, lend one of its tools to an airlock the team owns, list the tool in a version of that airlock as
  `<airlock>/<tool>`, and ask that airlock a question.

## Lending its tools

The connector's airlock lends with its `lending` block as any airlock does ([Lending](lending.md#lend-a-tool)): the
version, and for each borrowing airlock the tools, checked against the connector's `tools`. A borrowing version lists
`archive/search_minutes` beside its own tools, and a connector counts as one of the airlocks a version borrows from
(`platform.lending.maxAirlocks`). Moving or withdrawing the lending takes effect within about 90 seconds, with no
restart.

**Who is admitted.** A person needs a role the connector's space or airlock lists, and a role at the borrowing airlock.
A machine client is never admitted: a token without an e-mail from a client the airlock's `access.clients` lists is
refused with the reason `client`, whatever its roles. This rests on `access.clients` listing every machine client the
install has. A token without an e-mail from a client the list does not name is judged as a person, by its role, as at
every gate. A person who is not admitted is listed no tools, nothing is asked of the identity provider or of the
server, and neither learns that they tried.

## What comes back

The connector turns the server's answer into the result a borrowing pod already reads, so a connector's result and an
airlock's arrive in one form.

**The value.** The result's `structuredContent` when it has one; else, when its content is exactly one text block that
parses as a JSON object or array, that value. A `structuredContent` with no keys, `{}`, counts as absent, so the text
blocks are read as they would be without it.

**Rows,** when the value is an array of flat records, one flat record, or an object with exactly one member whose value
is an array of flat records. A record is flat when every value is text, a number, `true`, `false` or `null`, its keys
are text of 1 to 64 characters (counted in code points), and no key is `self` (the asking person's own row) or `row`
(the handle a row is cited by), the two keys AIsolate reserves inside a row.
Flatness, key length and the reserved keys are judged over every record received, so one nested value anywhere makes
the whole result passages. A record with no keys is no value: it is skipped, so records that all have none, or one
record with none, are the empty result.

| Member | Holds |
|---|---|
| `entity` | The tool's name |
| `columns` | The records' keys, in the order first seen, over the 100 rows kept; at most 50, or the result is passages |
| `rows` | The first 100 records, a missing key as `null` |
| `row_count` | The rows kept |
| `truncated` | `true` when more than 100 arrived |
| `labels` | `null` |
| `data_source` | The tool server's id |

**Passages,** for everything else that is text: each text block, in order, is one passage, and a `structuredContent`
that is not rows is one passage, its compact JSON text, followed by the text blocks except one that parses to the same
JSON value (the protocol's serialised copy of it). Empty text blocks are dropped. At most 20 passages and 32,000
characters between them, counted in code points and never splitting one; text beyond is cut and `truncated` is set. The
result holds `entity`, `row_count` (the passages' number), `passages`, `truncated` and `data_source`, and no row.

**Dropped.** Pictures, sound, files and links, and the server's `_meta`. A result with nothing left is the empty
result, `row_count` 0. A person the connector does not admit is answered the same bytes (`row_count` 0, `columns` and
`rows` empty, `labels` `null`), so a borrower cannot tell a refusal from a server that had nothing to say.

No rule of AIsolate's applies to an outside server's answer: a result has no `rule_version`, `rules`, `sql_hash` or
`obligations_hash`.

## What the borrowing team sees now

- **Rows are read and cited.** The borrowing pod reads a connector's result by the `kind` its `borrowed.json` gives the
  lending version, never by what the result says. It reads it in the one form a connector writes rows: a JSON object
  with `entity` and `data_source` as text, `columns` an array of text, `rows` an array of objects none holding `self` or
  `row`, `row_count` the number of rows, `truncated` `true` or `false`, `labels`, `rule_version`, `rules`, `sql_hash`,
  `obligations_hash` and `passages` absent or `null`, and no member given twice in any object. A connector's rows are an
  evidence of the exchange under the documents' name, so a figure cites a cell and AIsolate writes the value in, as for
  any rows.
- **Whom, when and in what unit are not judged.** The rows carry no labels, so a claim of whom a figure is about (a name
  or `self`), its period or its unit is neither confirmed nor refused. The row's own `self` member is never read, and a
  row holding one never reaches grounding, since the pod refuses it first. The reference, the concept against the
  column's name, the words beside the figure, a ranking, a table and a computation are checked as for any rows. A
  computation cannot tell mixed units. A value sent as text that looks like a number is text. A unit word beside an
  outside figure is shown as written and the figure stays sourced. A quote of a connector's rows is refused
  ([Verification, Rows from an outside tool server](verification.md#rows-from-an-outside-tool-server)).
- **A cut result says so.** When `truncated` is `true`, the model is shown `"more": true` after `row_count`, so it knows
  the rows are not all the server had.
- **The evidence says it is outside.** The chat's `evidence` event has `outside` `true` for a connector's result
  ([API](api.md#sse-events)); its rule fields are `null`. The answer document's `evidence` has `outside` too, so a kept
  answer keeps it ([API](api.md#the-chat-endpoint)).
- **A result with passages is read as passages.** The pod reads them in the one form a connector writes them: a JSON
  object with `entity` and `data_source` as text, `passages` an array of text, `row_count` their number, `truncated`
  `true` or `false`, `columns`, `rows`, `labels`, `rule_version`, `rules`, `sql_hash` and `obligations_hash` absent or
  `null`, and no member given twice in any object. It shows the model `{"evidence_id", "passages": [{"index",
  "text"}]}`, with `"more": true` after `evidence_id` when the connector cut them. A quote of them is checked as a
  document's is, and a figure, a table or a computation that cites one is refused ([Verification, Passages from an
  outside tool server](verification.md#passages-from-an-outside-tool-server)). Any result not in the form of rows or of
  passages is a failed call: the tool error is `failed` and the model is told "the tool server returned an unreadable
  result"; nothing of the result is shown, kept or logged.
- **The marks.** The version's **Tools** page marks a tool lent from a connector in its From cell, `archive (outside
  tool server)`. The Build page says `lent by the airlock archive, an outside tool server`, in the positive alone
  ([Build](build.md#borrowed-tools)). The **Lending** section of the lending team has a **Connectors** column for each
  borrowing version, `records/archive, …` or `none`, and the record's `borrower_version` row ends `, and borrows from
  the connector records/archive` ([Lending](lending.md#the-lending-record)); the API's `connectors` carries the same
  ([API](api.md#the-lending-endpoints)). In the chat, a note beside each figure and quote from an outside tool says what
  was not checked ([Verification](verification.md#what-the-chat-says-beside-them)).
- **A tool that stops being offered** (the server drops it, or its mark) is not offered from the next exchange, and the
  person is told it was not available.

## Change and failure

| What happens | What follows |
|---|---|
| The server is down or slow | A failed call of that exchange: the borrowing airlock keeps running and is not asked again by that call. The call's line says `server_unreachable` |
| The server stops listing a tool, or takes its mark away | The tool is not offered from the next request, and a call already on its way is refused as an unknown tool. The list is asked at each request and never kept |
| The secret is changed at the identity provider alone | Every call fails with `exchange_refused` until the secret is typed again |
| A person's session ends at the identity provider | A new exchange is refused for that person from then on, also while their token is still within its lifetime. A token already exchanged in the pod is used until shortly before it ends (5 seconds before the earlier of its end and the person's), so that person keeps reaching the tool server until about then, unless the server refuses that token: a 401 or a 403 from the server, to the handshake, the list or the call, fails that request as `server_failed`, not retried, and drops the token, so the person's next request exchanges anew and is refused. The borrowing airlock checks the token and not the session, so its own tools answer until the token expires |
| The server's address, audience, client or secret is saved | The connector's pod restarts with them. For that moment a call fails as a lender that does not answer |
| The lending is changed or withdrawn | As lending: within about 90 seconds, with no restart |
| The connector's airlock or version is deleted | The lending's secret and network path go with it, as for any lending airlock |

**The words and the sentences.** A failed call's line holds one word, and the borrower is told one of three fixed
sentences. The server's own text, and the identity provider's, are never passed on, so a model cannot correct an
argument from the server's message.

| Word on the line | What happened | The borrower is told |
|---|---|---|
| `exchange_refused` | The identity provider answered 400, 401 or 403; or answered a token that does not name the tool server's audience, or that names an audience the pod accepts (AIsolate's own) | the tool server could not be reached |
| `exchange_unreachable` | No answer within a second, no connection, any other status, an answer that is no token or holds more than 64 KiB, or a token endpoint that could not be found | the tool server could not be reached |
| `server_unreachable` | No connection to the server, or no answer within the limit | the tool server could not be reached |
| `server_failed` | A status other than 200 (2xx for the notification), a failed handshake, a list that is no list of the protocol, or a call that broke in the pod as it was sent (its line keeps the arguments, since it may have gone out) | the tool server rejected the request |
| `server_error` | The server answered a call with a JSON-RPC error, or a result with `isError: true` | the tool server rejected the request |
| `unreadable` | A call's answer that is no JSON, no response to the request, or no result of the protocol (a list's or a handshake's is `server_failed`) | the tool server's answer could not be read |
| `too_large` | A call's answer past `platform.connectors.maxAnswerBytes` (a list's or a handshake's is `server_failed`) | the tool server's answer could not be read |

A list that fails answers `-32603` with the same sentence. A call for a tool that is not offered (not lent, not listed
by the version, not listed by the server for this person, not marked read-only, or outside the protocol's shape) is
`-32602` `Unknown tool: <name>`, one sentence for every cause. A person past the calls they may make in a minute,
`platform.tools.callsPerMinute`, shared with their calls through every borrower and the door, is told `-32000`.

The bounds hold whatever the server does: one lending airlock per call and never two, three calls an exchange, the
exchange's own time limit, the person's limit per minute.

## The audit trail

One question leaves two records, joined by the trace id. The connector's pod writes one `tool_call` line per call, with
the borrowing airlock and the tool server's id; a request it refuses at its entry is a `refusal` line. The line holds
the tool, the arguments sealed with the person's key, the number of rows or passages, the hash of what was returned and
a hash of the tool as the server listed it for that call, so a change in what a server says of a tool shows from one
call to the next. No row, passage or token is in any line. The fields, the words and the hashes are in [Audit, A
connector's lines](audit.md#a-connectors-lines). The connector's team may ask to read the arguments of the calls into
its server; the borrowing team its questions and answers; neither reads the other's.

The borrowing airlock's exchange line names each call's `lender` with its `kind`, `connector` for a connector, and the
call's `data_source` is the tool server's id. Its `rule_version`, `rules`, `obligations_hash` and `sql_hash` are `null`:
no rule of AIsolate's applied. The entry of a call that answered passages has `rows` `null`, `passages` their number,
and `rows_hash` the one the connector's own line holds for the call ([Audit, A borrowed
call](audit.md#a-borrowed-call)).

## What AIsolate does not enforce

For an outside tool the server decides what a person may read. What AIsolate promises is who asked, through which
airlock, and what was asked ([Security, What a connector changes](security.md#what-a-connector-changes)).

| For a governed tool | For an outside tool |
|---|---|
| Rules are compiled into the query, and a denial is silent | The server decides |
| Arguments are validated against the catalogue | Only their size is checked |
| Combining never widens what a person sees | As far as the server enforces it for the person |
| Every figure's subject, period and unit are checked | The reference and the value alone |

The residual risks, in short ([Security, Residual risks](security.md#residual-risks) has them whole):

- **Arguments are a way out.** The model writes an outside tool's arguments. In a version that also has governed or
  borrowed tools, an instruction hidden in a document or a row can make it put rows it read into them, and they reach
  the server and its logs. The rows are ones the person may see, the call carries that person and the server is the
  organisation's own; listing both kinds in one version is its developer's decision.
- **The server's word steers the model.** Its descriptions and results are text the model reads. A compromised server
  can steer an exchange towards the airlock's other tools, for that person, within three calls. Descriptions are not
  pinned: nothing reaches the server when a version is saved.
- **The read-only mark is the server's own statement.** A server that marks a writing tool as reading has it offered.
- **The exchange secret.** Whoever holds it and a person's valid token can obtain that person's token for the tool
  servers the client may ask for, and with the default client, `aisolate`, for AIsolate's own audience too, which every
  airlock takes. A client per connector narrows this.
- **The pod holds people's exchanged tokens,** in memory, until 5 seconds before the earlier of their end and the
  person's token's, or until the server answers one 401 or 403, for at most 1,024 people.
- **Rows without labels.** A wrong unit, period or person in an answer over outside rows is not caught, and a
  computation over mixed units is not refused.
- **The server sees who uses the borrowing airlock,** for the calls that reach it, and a trace id per call.

## Settings

| Setting | Default | Meaning |
|---|---|---|
| `spec.toolServers` on the `Airlock` | none | The outside tool servers the airlock's connectors may name |
| `spec.connector` on the `AirlockVersion` | none | Makes the version a connector of one of them |
| `platform.connectors.maxAnswerBytes` | 262144 | The largest answer taken from a tool server; past it, a failed call (`too_large`) |
| `platform.identity.tokenUri` | none; with the chart's Keycloak and no `issuerUri`, Keycloak's Service endpoint | The identity provider's token endpoint, when the install must name it ([Install](install.md#a-connectors-identity-provider)) |
| `platform.tools.callsPerMinute` | 30 | A person's calls through a connector count as their calls through any lending entry |
| `platform.lending.maxAirlocks` | 8 | A connector counts as one |

The time limits, the 100 rows, the 50 columns, the 20 passages and their 32,000 characters are fixed. The connector
pod's own variables are in [Configuration](configuration.md#a-connector-pod).
