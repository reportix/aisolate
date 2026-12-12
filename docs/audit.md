# Audit

What the airlocks did, kept twice: the audit trail, one line per exchange, refused request and tool call, which
AIsolate keeps itself, and the audit report, an XBRL report built from those lines, of one exchange or of every line a search finds.

## The audit trail is part of the platform

**The audit record** is one JSON line per exchange, per refused request and per call made at the door to an airlock's
tools, written by the airlock pod. A call a lending airlock's pod relays for a borrowing airlock's pod leaves the same lines and names the borrowing
airlock; the borrowing airlock's own exchange line names the lending airlock of each call it made there. It says who asked which airlock, what came of
it and what it cost; it holds provenance, never rows. The text of the exchange (the question, the answer, the answer's
grounding and each tool call's arguments) is sealed with the public key of the person who asked, and AIsolate shows it
only within an approved, recorded opening ([Openings](#openings)); a development install keeps it in clear ([A
development install](#a-development-install)). An example line and every field: [Security, Audit
trail](security.md#audit-trail).

AIsolate keeps these lines in its own database, the backend's, and reads them back in the AIsolate UI (**Audit**)
and through the API. The conversations an airlock keeps are another table, and removing one removes no line
([Conversations](#conversations)). Nothing depends on a log pipeline: tracing and monitoring are optional views
([Observability](observability.md)); the audit trail is not. An install without the AIsolate UI (`headless`) has
no backend, so there the stdout line is the only copy, and its text is in clear: such a pod has no key to seal
with, and its lines say `"text": "clear"`. A development install keeps its text in clear too
([A development install](#a-development-install)).

### The three events

A line's `event` says what it records, and each is written by the airlock pod and stored, chained and sealed alike,
or kept in clear alike on a development install ([A development install](#a-development-install)).

- **`exchange`**: a question put to an airlock, answered or not. When the airlock borrows tools, the line names the
  lending airlock of each borrowed call and the borrowed tools the exchange could not offer ([A borrowed
  call](#a-borrowed-call)).
- **`refusal`**: a request the airlock refused, at the chat or at the door to its tools. A refusal at the door, whose
  request has no question, holds no `question` and no `answer` (both `null`), and either no tool or the one call it
  refused, with its name and its arguments, which are sealed: `reason` is `role`, `client` or `tester` as at the chat,
  or at the door and the lending entry alone `tool` (a call to a tool the version does not list) and `limit` (a call
  past the calls a person may make in a minute). A gateway's refusal holds no question either ([Gateway
  lines](#gateway-lines)): for `role`, `client` or `tester` with no call, the two lines are alike. A refusal of the
  lending entry is the same line with `borrower` (below), whose `reason` is `role`, `tester`, `tool` or `limit`: the
  person is not admitted, the tool is not lent to the borrowing airlock or not listed, or the person is past the limit.
- **`tool_call`**: one call the airlock relayed to the version's MCP server, for an agent that made it at the door
  ([Call an airlock from your workflow](integrate.md#an-agents-own-tools)) or for a borrowing airlock's pod at the
  lending entry. Its `outcome` is `answered` when the server returned a result, an empty one included, and `error` when
  the call failed, its kind in the tool's `error` (`login_refused`, `unreachable` or `failed`). It has no conversation,
  question, answer, reason, evidence, verifiers, figures, grounding or model: its `tools` holds the one call, an
  exchange's tool entry, with the data source, the rows, the rule version, the rules that matched, the fingerprint of
  the restrictions the MCP server applied, the statement's and the rows' hash, and its arguments sealed as an exchange's
  tool arguments are. The fields: [Security, Audit trail](security.md#audit-trail). A connector's pod writes a
  `tool_call` and a `refusal` for its outside tool server's calls ([A connector's lines](#a-connectors-lines)). No call
  is relayed with a line that could not be written: arguments nested deeper than the line holds them (497 levels,
  since a line nests at most 500 and three of them are above the arguments) are refused when the door or the lending
  entry reads the request ([API](api.md#the-door-to-an-airlocks-tools)).

A line of the lending entry, a `tool_call` or a `refusal`, has one more field, `borrower`: `{"space", "airlock",
"version"}`, the borrowing airlock the call came from, written right after `client`, before the sealed line's `text`.
The space and the airlock are the borrowing airlock's, as the lending names it; the version is the one the borrowing pod
states, and nothing proves it. A call refused at the entry for its person got an empty result, not a 403, and one
refused for its tool or the limit a JSON-RPC error; the refusal's line is the only trace. The other lines have no
`borrower`, not even `null`. The fields: [Security, A lent call](security.md#a-lent-call).

A draft that is called through its door is used: the backend counts `exchange` and `tool_call` lines alike when it
looks for a draft nobody has used in the days its admin allows ([Build](build.md)).

### The record of lending

What an airlock lends, to whom and with which models its rows are answered is not in the audit trail: it is the
append-only record `lending_events`, written by the backend beside the record of building
([Lending, The lending record](lending.md#the-lending-record)), with its own readers: the admin, the auditor and a
developer of the space, through the airlock's **Lending** section and `GET …/lending/events`
([API](api.md#the-lending-endpoints)). The audit lines say who called through a lending; the record says that a
lending exists.

### A borrowed call

An exchange of an airlock that borrows tools ([Security, A borrowed call](security.md#a-borrowed-call)) is one `exchange`
line, as any, and a borrowed call is an entry of its `tools`, one per call the model made, named as the documents name
the tool, `<airlock>/<tool>` (`hr-contracts/read_headcount`). Two things on the line are the borrowing pod's:

- **`lender`**, in the entry of a borrowed call, right after `name`: `{"space", "airlock", "version", "kind"}`,
  the lending version, as the pod's `borrowed.json` names it for that call, and its `kind`, `airlock` or `connector`, as
  `borrowed.json` names the lending version (never read from a result). An own tool's entry has no `lender`, not even
  `null`, so its bytes are what they were. A call that failed keeps it: the entry holds the name, the `lender` and the
  `error`, every other field `null`. The entry's `rows` and `rows_hash` are those of the rows the lending airlock
  returned, as for any call, and its `data_source` is the lending airlock's; a failed call's is `null`, since the
  lending airlock answers a failed call with its text alone. A connector's answered call has its tool server's id as
  `data_source` and `null` `rule_version`, `rules`, `obligations_hash` and `sql_hash`, since no rule of AIsolate's
  applied (the audit schema pins them for a lender of kind `connector`). A connector's call that answered passages has
  `rows` `null` and `passages` right after it, their number, present on that entry alone; its `rows_hash` is that of
  `[{"text": <passage>}, …]` in order, which the connector's own line holds too, so the two records join on it. A
  connector's result the pod can read as neither rows nor passages is a failed call ([Connectors, What the borrowing
  team sees now](connectors.md#what-the-borrowing-team-sees-now)).
- **`unavailable`**, right after `tools`, present only when it is not empty: `[{"name", "error"}]`, each borrowed tool
  the exchange could not offer the model, in the order of the version's `spec.tools`, `name` the documents' name and
  `error` `not_lent` (`borrowed.json` does not lend the tool, its lending airlock's list does not hold it or answered
  404), `lender_unreachable` (no answer within the 3 seconds the lists may take, a refused connection, a name that does
  not resolve) or `failed` (any other answer). A tool the pod told the person of is no call: it is not in `tools`, and
  it is none of the three calls an exchange may make. A lending airlock that did not admit the person lists no tool,
  and the pod cannot tell that from a lending that lends nothing, so it leaves nothing on the line and tells the
  person nothing.

Both are readable on a sealed line, as `borrower` is: in no part of the seal and in no part's additional authenticated
data. A borrowed call's `args` are sealed as any call's. The `error` of a borrowed call's entry is one of `failed`,
`not_lent` (the lending airlock answered that the tool is no longer lent, with a 404 or its `-32602`),
`lender_unreachable` or `limit` (the person's calls per minute at the lending airlock, for a call past it); never
`login_refused` or `unreachable`, which come from a tool server alone. An exchange with no time left as it starts
borrowing ends with `reason` `deadline`, having read no `borrowed.json`, told nothing and sent nothing. A borrowed call the model asks
for once the time is spent is not sent, and no entry blames a lending airlock that was never asked. The lending
airlock's own `tool_call` line for the same call, which has the `borrower` field, carries the same `trace_id`
([Observability, Traces](observability.md#traces)).

### A connector's lines

A connector's pod ([Connectors](connectors.md)) writes a lending entry's lines for the calls it serves, with one more
field, `tool_server`: the id of the outside tool server, as its airlock defines it, right after `text`. The order of a
call's line is `ts, event, trace_id, space, airlock, version, revision, user, client, borrower, text, tool_server,
outcome, tools, duration_ms`, and `sealed` last when sealed; a refusal's has `tool_server` after `text` too. Only the
connector's lines have it, so no other line changes. It is readable on a sealed line, in no part of the seal and in no
part's additional authenticated data.

- **`tool_call`**, one per call that passed the entry's checks, answered or failed. `outcome` is `answered` when the
  server returned a result, an empty one included, and `error` when the call failed.
- **`refusal`**, one per call the entry turned away, with the tool and the arguments sealed. `reason` is `role` or
  `client` (the person is not admitted; a machine client's token is refused `client`, which an airlock's lending entry
  never writes), `tool` (the tool is not lent to this airlock, not listed by the version, not listed by the server
  for the person, not marked read-only, or outside the protocol's shape) or `limit`. `tester` is never a reason, since
  a connector is never a draft.
  A call refused for `role` or `client` was answered an empty result and one for `tool` or `limit` a JSON-RPC error; the
  line is the only trace. A list leaves no line.

A connector's call is one tool entry, with these keys, every one always present:

| Key | Holds |
|---|---|
| `name` | The tool's name, as the server gives it |
| `args` | The arguments as sent to the server, sealed on a sealed line. Held whenever the call was sent to the server, a failed one included. `null` when the call failed before: at the exchange or at the server's list |
| `data_source` | The tool server's id, a failed call's too |
| `rows`, `passages` | The number returned to the borrower, the other `null`; both `null` for a failed call |
| `rule_version`, `rules`, `obligations_hash`, `sql_hash` | `null`: no rule of AIsolate's applied to an outside server's answer |
| `rows_hash` | The hash of what was returned to the borrower: the rows, or the passages as `[{"text": <passage>}, …]` in order |
| `truncated` | Whether the answer was cut to the bounds; `null` for a failed call |
| `description_hash` | The tool as the server listed it for this call; `null` when the call failed before the list |
| `error` | `null`, or the word of a failed call |

`args` means something less than at an airlock's line. An airlock's `args` are what its server ran. AIsolate cannot know
what an outside server ran, only what it was asked, which is what the line promises: who asked, through which airlock,
and what was asked ([Security, What a connector changes](security.md#what-a-connector-changes)).

**The words of `error`:** `exchange_refused` and `exchange_unreachable` (at the identity provider),
`server_unreachable`, `server_failed` and `server_error` (at the tool server), `unreadable` and `too_large` (its
answer); none of the airlock's own words. What each means is in [Connectors, Change and
failure](connectors.md#change-and-failure).

**The two hashes.** `description_hash` is the SHA-256, lower-case hex, of the compact JSON of `{"description",
"inputSchema", "name"}` as the server listed them for this call: keys sorted at every depth, numbers as written with an
exponent written out (`1e2` and `1E+2` both hash as `100`), `description` `null` when absent. Nothing pins what an
outside server says of a tool, so a change shows from one call's line to the next. `rows_hash` is the hash of the rows
([Security, Audit trail](security.md#audit-trail)); of passages, that of the list `[{"text": <passage>}, …]` in order,
so the borrowing side can compute the same one.

```json
{"ts":"2026-12-11T09:21:07.642Z","event":"tool_call","trace_id":"7d4deef3dc15c5233aabbc34c02b1d31","space":"records","airlock":"archive","version":"v1","revision":"25d47e24e424","user":"eric@example.com","client":"workforce-chat","borrower":{"space":"planning","airlock":"workforce-cost","version":"v1"},"text":"clear","tool_server":"archive","outcome":"answered","tools":[{"name":"search_minutes","args":{"query":"headcount"},"data_source":"archive","rows":3,"passages":null,"rule_version":null,"rules":null,"obligations_hash":null,"sql_hash":null,"rows_hash":"f228979d4f314e653af0855fa17b27b1981d72410ea9804b92c06f2278a74ec6","truncated":false,"description_hash":"774e0c425d97dde7b89cb5a1ad0b8f1cc5558fd9c27ce263af5d50762e195112","error":null}],"duration_ms":212}
```

The connector's lines join the borrowing airlock's by the trace id, as any lending's do, and each call counts once in
`aisolate_lending_calls_total` ([Observability](observability.md#metrics)).

### How a line reaches the backend

1. **The key.** At admission, once the airlock is known and before its roles are checked, a pod with an ingest asks
   the backend for the asker's key: `POST /v1/audit/keys` on the same port 8085, with the airlock's **ingest
   token**, for the token's `sub` ([API](api.md#post-v1auditkeys)). The pod keeps at most 10,000 keys, each for one
   hour, in memory, so a person who asked within the hour costs no request. It holds public keys only. A request
   the airlock refuses with a 403 is sealed with the key too. A pod of a development install asks for no key
   ([A development install](#a-development-install)). While the key endpoint does not answer, a person whose
   key the pod holds is not held up, in either runtime. In the Python runtime at most 16 askers without a key wait on
   the backend at once, on threads of the key client's own; the others queue behind them.
2. The airlock pod seals the line (a development install's writes it in clear) and writes it to its buffer: one file
   per line on an `emptyDir` of the pod (`/var/lib/aisolate/audit`, at most 64 MB of lines; a gateway's pod keeps
   `platform.gateway.auditBufferBytes`, 268435456 by default, since a line of its holds a whole request or answer), so a
   restarted container keeps what was not sent. The sealed line (the clear one, on a development install) is also what
   goes to stdout. An exchange that was admitted is sealed with the key admission took; nothing
   asks for it again.
3. One sender hands the oldest line to the backend's ingest, `POST /v1/audit/events` on its ingest port 8085,
   with the airlock's **ingest token**, and deletes it once the backend took it.
   While the backend is away it retries, in order: no line overtakes another. A sealing install's backend takes
   sealed lines only: a line that is not sealed is refused with 400. A line refused with 400 is never sent again, since it would hold
   back every line after it: the pod logs it, deletes it and counts it in `aisolate.audit.dropped`. The backend and
   the airlock images of one version go together: the chart pins them together. A pod of an earlier version writes
   clear lines, which this backend refuses, so they are dropped; such a pod logs each one but does not count it,
   since counting a refused line starts with this version. The migration removes the `question` and `answer`
   columns of the table, so going back to an earlier backend needs the database restored from before it.
4. **Fail closed.** When the buffer is full, or the asker's key cannot be had (the backend does not answer, refuses
   or answers no usable key), the pod refuses the request with 503 `audit unavailable` (for the key, only the request whose asker's key cannot be had; a failure is not kept, so the next request asks again): no exchange
   runs that the trail could not keep. An exchange already admitted is always kept. A pod with an ingest never
   writes a clear line instead. Chart value `platform.audit.failClosed` (default `true`); `false` keeps answering
   and drops the lines that do not fit or have no key, counted in `aisolate.audit.dropped`, which also counts a line
   that could not be built or sealed and one the backend refused (step 3). An exchange answered without its line is
   still remembered by an airlock that keeps conversations, so the conversation store can hold an exchange whose
   `trace_id` matches no audit line ([Security, Conversations](security.md#conversations)). `aisolate.audit.buffered.bytes` is the
   buffer's fill.

### Storage

The table `audit_events` in the backend's PostgreSQL: the line itself (`body`, its JSON with sorted keys) and,
read from it, the columns the filters use (time, space, airlock, version, revision, event, trace id, user,
client, outcome, reason, key id, text mode, figure counts, tokens, duration), and its link in the chain. No column
holds a question or an answer: `body` holds the sealed line, and `key_id` is the key it is sealed with. `text_mode`
is `sealed`, or `clear` for a line stored before sealing existed or in a development install, which keeps its text in
its body and its chain unchanged.

- **Append-only.** The backend writes and reads it as the database role `aisolate_audit_writer`, which may INSERT
  and SELECT and nothing else; a trigger refuses UPDATE, DELETE and TRUNCATE whoever asks, the table's owner
  included.
- **Tamper-evident.** Per airlock, every line is chained to the one before it:
  `hash = sha256(prev_hash || body)`, the first line's `prev_hash` 64 zeros. Lines of all airlocks, and of every
  version and replica of an airlock, are chained one at a time. `GET /v1/audit/verify?space=&airlock=` walks the chain again and names
  the first line that fails: `altered` (its line or a column no longer gives its hash) or `removed` (it no
  longer follows the line before it). What that proves and what it does not: [Security, Audit
  trail](security.md#audit-trail).

### Retention

The table is partitioned by month (UTC) of receipt. The backend keeps the current month and
`platform.audit.retentionMonths` months before it (default 84, seven years) and drops older months whole, at
start and every six hours. Dropping a
month is the only way a line leaves, and it runs as the table's owner, not as the writer; `DELETE /v1/spaces`, the
install's clean slate, drops every month. After a drop, the
oldest month kept anchors the chain: verify starts at its first line.

### Conversations

A line's `conversation` is the id the chat request named, `null` when it named none, whatever the airlock keeps
([Security, Audit trail](security.md#audit-trail)). It is readable on a sealed line as on a clear one, right after
`client`, and no part of the seal. It is in the stored line, so in the `event` of `GET /v1/audit/events/{id}`, and
the backend keeps no column for it and no filter on it. Removing a conversation removes
no line: the retention of conversations, which removes a conversation idle past its days, and an admin's erasure
(`DELETE /v1/conversations`, [API](api.md#delete-v1conversations)) leave the trail whole, every line with its
question, sealed or, on a line stored before sealing or a development install's, in clear. A person's reading and deleting of their own history
([API](api.md#the-persons-conversations)) writes no line either: a history request is admitted as a question is, by the
airlock's roles, callers, clients and a draft's testers, but it is no exchange, so it asks for no audit key and does not wait
on the audit buffer, and nothing in the trail records that a person read or deleted a conversation. Only the install's clean slate, `DELETE /v1/spaces`, removes every conversation and every line; the records of erasures (`conversation_events`, which hold persons' `sub`) survive it, the table being append-only.

### A request in OpenAI's format

A chat version also answers OpenAI's chat completions API ([Call an airlock from your
workflow](integrate.md#openais-format)).
Such a request is an exchange like any other: it leaves the `exchange` line any question leaves, or the `refusal` line
any refusal leaves (`reason` `role`, `client` or `tester`), sealed as they are. It differs by two readable fields,
written right after `client` and before `conversation`, so a sealed line's `text` still follows `conversation`:

- **`format`** is `openai` on every line of a request in OpenAI's format to a chat version, its exchange's and its
  refusal's. It is absent, not `null`, on every other line: the chat endpoint's, the door's and a gateway's, so those
  lines keep the bytes they had.
- **`caller_system_text`** is `ignored` when the request held a `system` or a `developer` message, which the exchange
  never reads: the airlock's own prompt is the only system text the model sees. It is absent otherwise. It records
  that the caller sent such text, never the text.

Neither is part of the seal, as `client` is not: both stay readable on a sealed line. The line's `conversation` is
`null`, since the request names none: its earlier questions are carried in the request and nothing is stored. A
request refused for its body (400) or its model (404) is no admission and writes no line, as a chat request refused
for its body writes none; nor does `GET …/openai/v1/models`. Both fields are in
[the audit event's schema](../conformance/cases/audit/audit-event.schema.json), outside `required`.

### Gateway lines

A request that reaches a model of a gateway ([Concepts](concepts.md#gateways)) leaves **two lines**, joined by their
trace id; a request the gateway refuses leaves one `refusal` line, below. A gateway needs the backend, so its lines
are sealed (`"text": "sealed"`), but in a development install, which writes them in clear as it writes every line
([A development install](#a-development-install)).

**The request line**, event `gateway_request`, is in the pod's buffer before the model is called: with
`platform.audit.failClosed` on, a request whose line the buffer did not keep is refused with 503 `audit unavailable` and
reaches no model; with it off the call goes ahead and the drop is counted in `aisolate.audit.dropped`, as for an
airlock.
**The answer line**, event `gateway_answer`, follows when the call ends. Each holds its fields in this order, every
field the line's kind has always present, `null` when it has nothing:

| | `gateway_request` | `gateway_answer` |
|---|---|---|
| Identifiers | `ts`, `event`, `trace_id`, `space`, `airlock`, `version`, `revision`, `user`, `client`, `text`, `asserted_by` | the same |
| The model | `model`: `{"id", "name", "provider"}`: the gateway's id of the model, the catalogue's name of it (what its server is asked for) and its provider; `stream` | `model`: `{"id", "name", "provider", "input_tokens", "output_tokens"}` (the counts `null` when the server reported none), so the backend's token columns read it as they read an exchange's; `stream` |
| What came of it | `message_count`, `tool_count` (the tools the caller offered), `request_bytes` (the body's size in bytes) | `outcome`, `status`, `tool_call_count` (the tool calls the model asked for), `answer_bytes`, `duration_ms` |
| Its text | `sealed`, last: `request`, the body as the caller sent it; in clear, `request` itself in that place | `sealed`, last: `answer`, the assistant message as delivered, text and tool calls; in clear, `answer` itself in that place, `null` when nothing was delivered |

- **`user` and `client`** are the person and the client that asked. `asserted_by` is `null`, except when a client the
  gateway lists in `onBehalfOf` named the person in `AIsolate-On-Behalf-Of`: `user` is then that subject, the line is
  sealed with that person's key, and `asserted_by` is the client ([API](api.md#the-gateway-endpoints)). `client` is
  the token's `azp` either way.
- **The counts are `message_count`, `tool_count` and `tool_call_count`**, never `tools`: on a gateway's line the name
  `tools` is the seal's list of an exchange's tool calls, which a gateway line has as the empty list `[]`.
- **`outcome`**, on the answer line alone (the request line has none; it is written before there is one): `answered`;
  `upstream_error`, the model's server rejected the request or failed; `cut`, the answer passed
  `platform.gateway.maxAnswerBytes` and the line holds what was delivered; `aborted`, the caller disconnected and the
  line
  holds what was delivered; `timeout`, the model read timeout or the exchange's maximum duration passed. `status` is the
  HTTP status the caller got, `null` when the caller left before any was sent. The `answer` part holds what was
  delivered and is absent when nothing was (an `upstream_error`, or a plain answer past the limit, which is 502
  `answer_too_large` with the outcome `cut`).
  `answer_bytes` and `maxAnswerBytes` measure the part in the longer of its two forms: the UTF-8 length of the
  canonical JSON of the assistant message as delivered, which the part holds, or of the same with each decimal written
  in full, as the backend stores a line in clear (`1e999` counts a thousand characters, `12e1` the six of `1.2E+2`).
  A plain answer holding a number longer than 1,000 characters written in full, which no reader
  could read back from a line in clear, is the server's failure: 502 `upstream_error`, nothing of it relayed and no
  `answer` on the line.
- **The order.** The answer line's `ts` is when the call ended, and at least one millisecond after the request line's.
  The two lines share the trace id and the person's key, so with one `ts` a part's additional authenticated data
  ([Security, Sealed text](security.md#sealed-text)) would be the same on both, and a part copied from one line to the
  other would open there; with two it does not. The sealed part is named `request` on the one and `answer` on the other,
  and they differ in `ts`.
- **"No answer recorded".** A request line without an answer line means the pod stopped mid-call (or the call has not
  ended). The AIsolate UI shows **No answer recorded** on such a request, and Monitoring lists the call as one row with
  the outcome `no_answer`: it is a reader's word, never a stored outcome.
- **"No request recorded".** With `platform.audit.failClosed` off, a request line the buffer did not keep is dropped
  and the call goes ahead, so its answer line can be stored alone. A reader takes that line for the answer it is: the
  trace page shows it as the answer, with **No request recorded** on the request's side.
- **The size.** A line can pass a megabyte: it holds the whole request or answer, sealed (base64, so a third larger).
  A request is refused (`size`) before its request line when its canonical form, the sealed part and the form a line
  in clear is sent in, passes `maxRequestBytes`, or the same with each decimal written in full, as the backend stores a
  line in clear: a number can be longer in either than it came (`1e1` is `1E+1` canonically, `1e-6` is `0.000001` in
  full, `1e999` a thousand characters). So no request line is longer than the backend takes, and no line in clear is
  stored longer than its limit allows.
  The backend's ingest takes a line up to `max(1048576, 4 × ⌈(max(maxRequestBytes, maxAnswerBytes) + 16) / 3⌉ + 65536)`
  bytes (1,463,660 at the defaults): base64 of the largest part with its tag, plus room for the readable part. It
  follows the gateway's two limits, which the chart gives the backend as well (`AISOLATE_GATEWAY_MAX_REQUEST_BYTES`,
  `AISOLATE_GATEWAY_MAX_ANSWER_BYTES`, [Configuration](configuration.md#backend)). A larger line is refused with 400 and
  the pod drops it, as any refused line (step 3 above). So is a gateway's line whose seal is not of its kind: a request
  line without its `request` part, or either line with a part that is not its own.
- **The stdout copy** of a gateway line is the sealed line with each part's `n` and `c` replaced by `{"sha256": <hex>}`,
  the SHA-256 of the part's `c` as stored: a megabyte of ciphertext does not survive a log pipeline, and the digest
  ties a SIEM entry to the stored line and, unlike a hash of the plain text, confirms no guess. The backend holds the
  whole line. A development install's pod prints its clear line whole, as it prints an exchange's: the request or the
  answer in clear, on a line that can pass a megabyte.
- **In clear**, on a development install, a line holds its own text in place: a request line its `request`, an answer
  line its `answer`, and neither an exchange's question or grounding nor the other line's text. The backend refuses
  any other clear gateway line with 400, as it refuses a seal not of its kind, and takes none at all in a sealing
  install.

**A refusal** is the existing `refusal` event: the readable facts, the `reason` and no text (no `request`: the body was
never trusted). It reaches no model, and holds the token's own `user`, `client` and key, never an asserted identity, and
no `asserted_by`, so no key is made for a subject whose request was refused. The reasons of a gateway are a closed
set: `role` and `client` (403, as for an airlock), `on_behalf_of_unlisted` (403), `on_behalf_of_person` (400),
`on_behalf_of_invalid` (400), `invalid` (400: not a JSON object, a duplicate key, not UTF-8, nested deeper than 128
levels, a number longer than 1,000 characters written in full), `field` (400), `unsupported` (400: a field the model's provider cannot honour), `model` (404) and `size` (413:
the body, its canonical form, or that form with each decimal written in full, past `maxRequestBytes`). A 401 writes no line, and nor does a
503 `audit unavailable` or a request to a path that names no version of the pod (404). `GET …/models` writes no line
when it is admitted, and its `refusal` line when it is refused at admission.

In the **Audit** page a gateway's lines are listed with the model's id (`model_id` in the list,
[API](api.md#get-v1auditevents)):
a request line reads **Request · <model>**, an answer line **Answer · <model> · <outcome>**, and the event page shows a
request with its answer. The outcomes read **Answered**, **Model server error**, **Cut at the answer limit**, **Caller
left** and **Timed out**. Within an opening ([Openings](#openings)) the request line's page shows the request and the
answer line's the assistant message, each as a JSON object (an airlock's answer is a string), and a list read within an
opening records the gateway lines it covers while showing their `status` only. A development install's lines show
them without an opening, as they show an exchange's text. Reports: [Export](#export).

### Reading it

| Who | What |
|---|---|
| `aisolate-auditor` (realm role) | The **Audit** page of the AIsolate UI and the audit endpoints, every space's, and the **Openings** page: the auditor requests to read a person's text ([Openings](#openings)) |
| `aisolate-audit-approver` (realm role) | The **Openings** page and the openings' endpoints, to approve or deny the requests; no audit line, so no **Audit** page and no audit endpoint |
| `aisolate-admin` (realm role) | The audit as the auditor reads it, and the openings and their record, beside everything else the admin may do; the admin requests no opening, so reads no sealed text |
| A developer of a space | The same audit for the spaces they develop: the list holds only their events, another space's event or chain is 403; the **Openings** page, to request an opening for their space and follow their own requests, never another's ([Openings](#openings)) |

The **Audit** page lists the lines newest first (time, space, airlock, version, user, client, outcome, figures by
provenance, tokens), with filters; its search looks in the space, airlock, version, user, client and trace id, not in
the text. One opens the exchange: for a sealed line a note that its question, answer and tool arguments are sealed
with the asker's key, and for an auditor or for a developer of the line's space `Request opening` (the form is filled from the line: its key id, its day,
its space and its airlock; [Openings](#openings)), the tools by name with their data sources and row counts, the rules each call matched (**Rules**) and the fingerprint of the restrictions each applied (**Obligations hashes**; [Security, Audit trail](security.md#audit-trail)), the verdicts, the tokens, the key's id,
its trace (Monitoring's trace page when the install has a trace store, else a configured trace viewer), and whether
its airlock's chain is intact. A line in clear (stored before sealing, or a development install's) is shown as it was: the question, the answer with each
figure's provenance and the tools with their arguments. A `tool_call` line opens as a **Tool call** (the tool, the data
source, the rows, the rule version, the two hashes, the error, and a note that its arguments are sealed, or the
arguments themselves within an opening that opened them or on a line in clear) in place of the question, the answer
and the model, its rules and fingerprint in **Rules** and **Obligations hashes** as any call's. A refusal that names
its call, or refuses for `tool` or `limit`, says it was refused at the tools' door, and its Tools section names the call
the request asked for, which never ran. An admission refusal that names no call (`role`, `client` or `tester`, no
question) says it was refused **at the tools' door or at a gateway**: the door and a gateway write that line alike, and
nothing on it tells which. A refusal for a reason a gateway alone gives (`invalid`, `field`, `unsupported`, `model`,
`size`, `on_behalf_of_*`) is shown as that refusal.
`Request opening` is on a sealed `tool_call` line and a sealed refusal at the door as on any sealed line, for an
auditor or a developer of its space.

**Lending on the page.** A `tool_call` or `refusal` line of a lending airlock names the borrowing airlock (the
`borrower` field) as `<space>/<airlock>/<version>`: a `tool_call` line under **Lent to**, a refusal, in the sentence
saying it was refused at the lending entry, not at the door, for a call from that airlock. On an exchange line of a
borrowing airlock, a borrowed call's row in **Tools** names its lending airlock, `lent by <space>/<airlock>/<version>`
(`lender`). Each shows the version only when the line gives a non-empty space, the airlock and the version, all as text;
without the version it reads `<space>/<airlock>`, and without a space the airlock alone. With the version shown,
**Lent to** has the note "version as the borrowing airlock states it" below it, and the refusal's sentence ends with the
same note in parentheses; `lent by` has no note. A borrowed call's row also tells its error when it failed, and the
borrowed tools the exchange could not offer (`unavailable`) are listed under the tools, each as `<airlock>/<tool>:
<error>`. The page tells each error by a short label, as the version's **Tools** page counts them, not in the words the
chat said to the asker at the time: `not_lent`, "not lent"; `lender_unreachable`, "lending airlock unreachable";
`limit`, "call limit reached"; `failed`, "failed". A word the page does not know reads as `failed`. The PDF export names
the `Borrower` of a lent call's line, and the `Tool server` of a connector's. The lending team's own view of who borrows
its tools, which models they answer with and what changed is the airlock's **Lending** section, not the audit trail
([Lending](lending.md#what-each-side-sees)).

**A connector's line on the page.** A connector's `tool_call` shows a **Tool server** row, its id, after **Lent to**;
its refusal shows the tool server as a Details row. Under **Returned** it reads `3 rows` or `2 passages`, with `, cut`
when the server's answer was cut to the bounds, and it shows the **Tool description hash**. A failed call tells its
error by the word with its label: `exchange_refused`, "token exchange refused"; `exchange_unreachable`, "identity
provider unreachable"; `server_unreachable`, "tool server unreachable"; `server_failed`, "tool server failed";
`server_error`, "tool server answered an error"; `unreadable`, "answer unreadable"; `too_large`, "answer too large". On
an exchange line of a borrowing airlock, a borrowed call that a connector lent reads `lent by records/archive/v1, an
outside tool server`, and its count is under **Returned** (`3 rows` or `2 passages`). A connector's lines are opened as
any lending entry's: the connector's team opens its own, the asking team its own. The same call on the trace page shows
its tool server, its passages and whether it was cut ([Observability](observability.md#traces)).

**Export as**, next to **View trace**, downloads that exchange alone: a PDF to read, its line as JSON, or its XBRL report ([Export](#export)); a `tool_call` line, which the report does not hold, offers the PDF and the JSON alone. Opened with `?opening=<n>`, the address the opening's page links to, the page shows the text of the line when opening `<n>` covers it. The API: [The audit endpoints](api.md#the-audit-endpoints).

## Openings

The text of a line is sealed with the key of the person who asked, and the readable fields of the line say whose
key it is (`key_id`). An **opening** is how AIsolate reads that text for somebody else: a request, a decision,
and a window in which the person's lines of one period can be read, with every step on a record that cannot be
changed.

**Each team opens its own line alone.** A lent call leaves two lines, the borrowing airlock's exchange and the lending
airlock's `tool_call`, and an opening is requested for a space or an airlock: the lending team may ask to read the
arguments of the calls into its tools, the borrowing team may ask to read its questions and answers, and neither
reads the other's. The two lines share the exchange's trace id ([Lending, The audit
trail](lending.md#the-audit-trail)).

**Who requests.** An auditor (realm role `aisolate-auditor`), for any space's lines, and a space's developer, for
that space's alone, by the space's developer list. The admin reads what the auditor reads but requests nothing, even
for a space whose list names them: the AIsolate UI shows the admin as `admin` in every space. A person who holds the
auditor's role requests as an auditor, with an auditor's scope, whichever spaces they develop (`requester_role`
`auditor`; a developer's is `developer`). A developer's request must name a space they develop, and the line it
names the `key_id` of must be one in that space (and in the airlock when it names one): a developer learns nothing of
the person's lines elsewhere. A request names the `key_id` of a
line, a period of whole UTC days (`from` and `to`, both included, at most
`platform.audit.openings.maxDays` days, default 31), a space, or an airlock of that space (optional to an auditor,
required of a developer), and a written
reason of at most 2,000 characters. The requester makes it with `Request opening` on a sealed audit event, which fills
the form from the line (a developer's form offers their own spaces, never every space), or through the API. The request keeps the `user` and the `client` of the newest line under
the key (for a developer, the newest within the request's space, and airlock when it names one), who the opening concerns; the opening's page also shows the person's `subject` from the key directory,
which a grant of their key names, to a developer for their own opening as to an auditor.

**Who approves.** A person who holds the realm role `aisolate-audit-approver`, never for their own request (403): the
requester and the approver are told apart by the token's `sub`, so a person who holds both roles approves other
people's requests only. An approver may leave a note, and a refusal requires one. By default one approver is
enough. An install that sets `platform.audit.openings.approvals` to `1` approves a request as it is made: the record
then holds the `requested` event and an `approved` event with no person and the note `this install opens a request
without a second person`. The approver reads no audit line: they see the request, not the text.

**The states.** An opening is in one of seven, and every answer gives its state as of now:

| State | When |
|---|---|
| `requested` | The request was made |
| `approved` | An approver other than the requester agreed, or at once with `approvals: 1`; the opening serves its lines until `expires_at` |
| `denied` | An approver refused, with a note |
| `withdrawn` | The requester took the request back before a decision |
| `lapsed` | Nobody decided within `platform.audit.openings.lapseDays` (default 7) of the request |
| `closed` | The requester ended an approved opening early |
| `expired` | `platform.audit.openings.hours` (default 8) after approval |

Only `requested` and `approved` are not ends. An action on an opening whose time ran out is 409, and an opening
serves nothing from its `expires_at` on, whether the `expired` event is written yet or not. A job every minute
(`aisolate.audit.openings.interval`) writes the `lapsed` and `expired` events.

**How a read names its opening.** The endpoints that return lines take `opening=<id>`: the list, one event and the
exports ([The audit endpoints](api.md#the-audit-endpoints)). The AIsolate UI names it for the requester on the
opening's page (**Lines**) and on an event's page (`?opening=<n>`). The backend checks that the opening is the
caller's, approved and not ended, then serves the text of the lines that carry its key id and fall within its
period and scope. Every other line comes back sealed, as without an opening. Nobody else reads under an opening: not
another auditor, not the admin, not the approver.

**What a developer reads of openings.** Their own requests, each by its id, and the events of their own openings
alone: never another's (403 `not your opening`), nor the waiting requests, every request, the record as a whole or
its verification. They withdraw and close their own, as an auditor does, and read the text of the lines their
opening covers, which the audit endpoints already limit to the spaces they develop **as of the read**. The openings'
endpoints are guarded by the space lists as of each call too: a developer taken off every space's list can no
longer read their own requests' record or close an approved opening, and reads no line either, within an opening
or without one. The records of their requests stay, unchanged.

**What it serves, and what comes back sealed.** A line the opening covers has `opened` beside the line: its
question, its answer, its grounding and each tool call's arguments, as the person's key opens them. A call at the
door asked no question: a `tool_call` line opens to its call's arguments alone, and a refusal at the door to those of
the call it refused, if it refused one. The stored
`event` stays the line as stored, so its hash still verifies from what the reader received. A line opens whole or
not at all: one that does not open is `{"status": "unreadable"}` and carries no part of its text. A line the opening
does not cover has no `opened` and stays sealed. The list carries the question alone; the rest is read line by line.

**The five minutes.** The person's private key is wrapped in the key directory. The first read of an opening asks
the key service to unwrap it, and the backend keeps it in memory until five minutes after the unwrap, the opening's end or a
restart, whichever comes first. It never writes it anywhere. A read after that unwraps it again, which is recorded
again, and two openings of one person unwrap separately.

**When it fails.** While the key service refuses or does not answer, a read is 503 `waiting for the key service`,
and nothing is shown or recorded. A line that does not open comes back `unreadable`, never a part of its text, with an
`unreadable` event; a key that does not open (another master key, another provider, a damaged row or none) leaves
every covered line `unreadable`. An opening closed, or expired, while a read opens its lines refuses the read as its
record is written, 409 `the opening is <state>`: nothing is served and the key is not kept, but an unwrap the read made
is recorded alone, `key_unwrapped`, as the key service's own log shows it. When the record cannot be written, the read
is 503 `the record cannot be written`: no text is served without its record, the key is not kept, and nothing of the
read can be recorded, its unwrap included.

**The record.** `audit_opening_events` holds one row per event, protected as `audit_events` is: the backend writes it
as `aisolate_audit_writer`, which may INSERT and SELECT and nothing else, and a trigger refuses UPDATE, DELETE and
TRUNCATE. The events are chained in one chain for the install, `hash = sha256(prev_hash || body)`, the first
event's `prev_hash` 64 zeros, and the table is partitioned by month and dropped with the audit trail's months, so it is
kept as long as the trail; the oldest month kept anchors the chain. `GET /v1/audit/openings/verify` walks it again.
The ten events:

| Event | When | What it carries besides `at`, `event`, `opening` and `actor` |
|---|---|---|
| `requested` | A request was made | `role`, `key_id`, `user`, `client`, `from`, `to`, `space`, `airlock`, `reason` |
| `approved` | A decision, or at once with `approvals: 1` | `note` |
| `denied` | A refusal | `note` |
| `withdrawn`, `lapsed`, `closed`, `expired` | The opening ended | nothing |
| `key_unwrapped` | The person's key was unwrapped for a read | `provider`, `master_key_ref` |
| `read` | At least one line was served with its text | `lines`, and `first_id` and `last_id`, the lowest and the highest id served |
| `unreadable` | A line, or a key, did not open | `reason` and, for `line`, `line_id`; for `key_changed`, `provider_changed`, `damaged` and `no_key`, `lines` |

`actor` is who acted, named as the record of building names a person (the e-mail as sent, else the username); the job
that ends an opening names none. An event never holds a question, an answer, a tool argument, a grounding or a key.
Each event is also printed to stdout as one JSON line, its body, after its commit, on the logger
`aisolate.audit.openings`, for a SIEM. The auditors, the approvers and the admin read the record, and a developer the
events of their own openings. `DELETE /v1/spaces`
leaves the openings and their record as they are.

**The Openings page.** **My requests** for an auditor and for a developer of a space, **Waiting for my approval** for
an approver, and **History** and the record, with its chain's state, for every reader (a developer is none of
them: their page holds their own requests). An opening's page shows the request and the decision; the
requester withdraws a request or closes an approved opening there, an approver approves or denies there, and the
requester reads the opening's **Lines** there, which they can export.

## A development install

`platform.audit.text` is `sealed`, the default, or `clear`. It is the install's, whole: no space, airlock or version
changes it, and a value that is neither exactly `sealed` nor `clear` (`Clear`, `CLEAR`, ` clear`, `plain`) stops the
chart's render, with `platform.audit.text must be sealed or clear` (a blank value too, and an unset one is `sealed`),
and the backend, the controller or a pod at its start, with `AISOLATE_AUDIT_TEXT must be sealed or clear, not
"<value>"`, to which an unset or blank variable is `sealed`; so an absent setting never makes an install clear. With
`clear`:

- **The lines carry their text in clear**, with `"text": "clear"`: the question, the answer, the grounding and each
  tool call's `args`, a call's at the door and a refused one's there included, as a line stored before sealing does
  ([Security, Audit trail](security.md#audit-trail)), and a gateway's request and answer ([Gateway
  lines](#gateway-lines)). Every reader of the audit sees them as they saw those lines: the admin, the auditors and
  each space's developers, for the spaces they develop, in the **Audit** page, the API and every export. The stdout
  copy holds the text too, a gateway's whole line rather than its digest.
- **The AIsolate UI shows a warning above every page that cannot be dismissed**: *This install does not seal audit
  text. Every question, answer and tool argument is kept in clear, and the admin, the auditors and each space's
  developers read it. Use it for development only.* It asks `GET /v1/audit/text` once per sign-in
  ([API](api.md#get-v1audittext)); a failed ask shows nothing. The backend logs one WARN at its start, and Helm's
  notes say the same.
- **The key directory and the openings are unused.** A pod asks for no key, and no clear line names one: a gateway's
  pod neither, not the token's key and not the key of a person a client names. Nothing is
  switched off: the key endpoint and the openings answer as in a sealing install, and sealed lines stored earlier stay
  readable through an opening.
- **Switching does not rewrite what was written.** A line is as it was written, and the table is append-only. The
  backend takes a sealed line in either install, so a line sealed before a switch to `clear` is kept, and stays
  sealed. A sealing install takes no clear line: one a pod still holds after a switch back to `sealed` is refused with
  400 `text: sealed is required`, which drops it ([How a line reaches the backend](#how-a-line-reaches-the-backend),
  step 3). A clear line must say `"text": "clear"` and hold no `sealed`: one without `text` is 400 `text: sealed or
  clear is required`.
- **A pod without an ingest** (`headless`) writes clear lines whatever the setting: it has no backend, so no key
  directory. A gateway needs the backend: a headless install runs none.

A sealing install never writes a clear line, in the table, the buffer or stdout, once every airlock pod runs with
`sealed`. After a switch from `clear`, a pod started while the install was clear writes clear lines to its stdout and its
buffer until the controller renders it again: the backend refuses those lines, but a SIEM that collects stdout keeps
their text, and clear lines written before the switch stay readable ([Install, A development
install](install.md#a-development-install)). Use `clear` for development only: never on an install that answers real
people.

## The taxonomy

The AIsolate Audit taxonomy lives in [`taxonomy/audit`](../taxonomy/audit/README.md): namespace
`https://aisolate.ai/xbrl/audit/2026-10-26`, prefix `aisolate`, one entry point, published by AIsolate as a
Taxonomy Package (`aisolate-audit-2026-10-26.zip`).

A report is one XBRL 2.1 instance in XML (xBRL-XML), a single `.xbrl` file, of one organisation (the entity) and
one period. Its facts form three tables, the taxonomy's three hypercubes:

- **Exchanges**, one row per question put to an airlock: the space, the airlock, the version, the time, the
  user, the question and the answer (absent unless answered; a sealed line has neither, so its row has no
  Question and no Answer fact, unless the export names an opening that opened it), the outcome (`answered`, `dont_know`, `refused`,
  `error`), the model, its input and output tokens and the duration.
- **Tool calls**, one row per tool call of an exchange: the tool, the data source and the rows returned.
- **Verifiers**, one row per verifier run on an exchange's answer: its name and verdict (`pass`, `warn`,
  `fail`).

Each exchange is a context of its own: the typed dimension `aisolate:ExchangeAxis`, its member
`aisolate:ExchangeId` the trace id. A tool call and a verifier run add their number within the exchange
(`aisolate:ToolCallAxis`, `aisolate:VerifierAxis`, from 1). The facts in those contexts are the concepts:
`aisolate:User`, `aisolate:Question`, `aisolate:Answer`, `aisolate:Outcome` and the rest. Everything
else the audit trail holds (the client, the conversation's id, the refusal reason, the evidence, the figure counts, a
tool call's rules, fingerprint and hashes, and the sealed text) stays in the trail, read in the **Audit** page and through the API; the
report has no fact
for it.

A call made at the door is no exchange: a `tool_call` line has no row in the report, which holds exchanges and
refusals alone, and a refusal at the door is a refused row with no Question fact and no tool call.

**The one check.** A refused question calls no tool: an exchange whose outcome is `refused` has no tool call. A
report that breaks it is not a valid AIsolate Audit report; an XBRL processor checks it.

## Export

**Export as** on an audit event's page downloads that exchange alone, through
`GET /v1/audit/events/{id}/export?format=pdf|json|xbrl`: `aisolate-audit-event-<id>.pdf`, `.json` or `.xbrl`. The
XBRL report holds exchanges and refusals alone, so a `tool_call` event's menu leaves its XBRL item out: through the
API, its report has no fact.
The report of every line a search finds over a period comes from the API, and, for an opening's lines, from the opening's page (**Lines**), through `GET /v1/audit/export` with the
list's `q`, `from`, `to` and `space`, and `airlock` and `key_id`: `aisolate-audit-<UTC date>.xbrl`. Both have the access
of the audit endpoints ([The audit endpoints](api.md#the-audit-endpoints)), and both take `opening=<id>`: the export
is then one read on the opening's record.

The `.xbrl` file is plain XML text, not an archive: open it in a text editor or a browser, or load it in an XBRL
processor with the taxonomy package ([The taxonomy](#the-taxonomy)).

The report's entity is `AISOLATE_AUDIT_ENTITY`, an LEI or `<scheme>:<id>`, the install itself when it is empty
([Configuration](configuration.md)). Its period is whole UTC days: from `from`'s day (the oldest line's without
one) to `to`'s (today without one).

What each format holds of a line depends on whether it is sealed. A development install's lines are all in clear ([A development install](#a-development-install)):

| Format | A sealed line | A line in clear (stored before sealing, or a development install's) |
|---|---|---|
| JSON | The line as stored: the readable fields and `sealed`, no text | The line as stored, the text in place |
| PDF | The time, space, airlock and version, an `Event` line when the line is a refusal or a tool call, then the user, a `Borrower` line (`<space>/<airlock>/<version>`, on a lent call's line alone), a `Tool server` line (its id, on a connector's lines alone), outcome, tools, an `Unavailable` line (the borrowed tools the exchange could not offer and why, `budget/read_budget (not_lent)`, on a line that has some alone), tokens and duration, and a `Text` field that reads `sealed`; no question and no answer. The call a refusal at the door names reads `(refused)`: it never ran. A call that answered passages counts them in place of rows, `read_minute (2 passages)`. A borrowed call reads `hr-contracts/read_headcount (4 rows, lent by hr-acme/hr-contracts/v2)`, the lending airlock after the outcome, and one a connector lent says so: `archive/search_minutes (3 rows, lent by records/archive/v1, a connector)` | The question and the answer too, which a request at the door, a call it relayed or one it refused, has neither of |
| XBRL | The exchange's facts without a Question and an Answer fact | The Question and the Answer facts too |

Within an opening (`opening=<id>`, an approved one of the caller's), the PDF's heading gains an `Opening <id>` line, whether the opening covers any line or not, and a line the opening covers holds its text:

| Format | A covered line | A covered line that cannot be opened |
|---|---|---|
| JSON | `opened` beside the stored `event`, which stays as stored | `opened` is `{"status": "unreadable"}` |
| PDF | The Question and the Answer, and the Tools with their arguments; a `tool_call` line or a refusal at the door, its call with its arguments alone, a refused one `(refused)` | `Text cannot be opened`, and the Tools without arguments |
| XBRL | The exchange's facts with a Question and, when answered, an Answer fact | The facts of a sealed line, without those two |

A gateway's lines are in the JSON export as stored (sealed, with `request` or `answer` among the parts, or in clear
on a development install) and **not in
the PDF or the XBRL report**: the report's tables and the taxonomy are made for exchanges and refusals, and a request
in OpenAI's format has no Question, no tool calls of its own and no verifiers. A gateway's refusal is the existing
event, so it is in all three. The opening's page says so beside its PDF and XBRL. An export of one gateway line
(`GET /v1/audit/events/{id}/export`) is JSON alone (a PDF or XBRL of it is 400), and a PDF or XBRL export within an
opening records reads only of the lines its file holds, so the opening's
record names no gateway line that the file leaves out. A line the opening does not cover is as in the first table, and
without an opening no format holds sealed text in clear. The report
of lines in clear holds the question and the answer as they were asked and given: a hospital's report
holds what its doctors asked about patients and what they were told, so it stays inside the organisation, as the
audit trail does.

The JSON export is built in memory, so it is refused (400) when the lines it would hold are stored in more than 128
MiB: narrow its period, space or airlock ([API](api.md#get-v1auditexportformatqfromtospaceairlockkey_idopening)). The
PDF and the XBRL report read no gateway line at all.

## Validating the report

Any XBRL processor that runs formula assertions validates a report. Register the taxonomy package,
`taxonomy/audit/aisolate-audit-2026-10-26.zip`, so the taxonomy's URLs resolve from it and nothing is fetched
from aisolate.ai; open the `.xbrl` file; validate it with the formulas run. A valid report logs no error. A broken
check logs one error per offending exchange:

```
[message:RefusalCallsNoTool] A refused question calls no tool: exchange cb1f62d93dbaf72b7477878bbcc4df87 was refused but reports 1 tool call(s).
```

The three stage demos' reports and a broken one, with every run and its result:
[`taxonomy/audit/examples`](../taxonomy/audit/examples/VALIDATION.md).
