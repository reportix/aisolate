# Audit

What the airlocks did, kept twice: the audit trail, one line per exchange, refused request and tool call, which
AIsolate keeps itself, and the audit report, an XBRL report built from those lines, of one exchange or of every line a search finds.

## The audit trail is part of the platform

**The audit record** is one JSON line per exchange, per refused request and per call made at the door to an
airlock's tools, written by the airlock pod. It says who asked which airlock, what came of it and what it cost; it
holds provenance, never rows. The text of the
exchange (the question, the answer, the answer's grounding and each tool call's arguments) is sealed with the public
key of the person who asked, and AIsolate cannot show it yet ([Security, Sealed text](security.md#sealed-text)). An
example line and every field: [Security, Audit trail](security.md#audit-trail).

AIsolate keeps these lines in its own database, the backend's, and reads them back in the AIsolate UI (**Audit**)
and through the API. The conversations an airlock keeps are another table, and removing one removes no line
([Conversations](#conversations)). Nothing depends on a log pipeline: tracing and monitoring are optional views
([Observability](observability.md)); the audit trail is not. An install without the AIsolate UI (`headless`) has
no backend, so there the stdout line is the only copy, and its text is in clear: such a pod has no key to seal
with, and its lines say `"text": "clear"`.

### The three events

A line's `event` says what it records, and each is written by the airlock pod and stored, chained and sealed alike.

- **`exchange`**: a question put to an airlock, answered or not.
- **`refusal`**: a request the airlock turned away, at the chat or at the door to its tools. A refusal at the door,
  whose request has no question, holds no `question` and no `answer` (both `null`), and either no tool or the one
  call it refused, with its name and its arguments, which are sealed: `reason` is `role`, `client` or `tester` as at
  the chat, or at the door alone `tool` (a call to a tool the version does not list) and `limit` (a call past the
  calls a person may make in a minute).
- **`tool_call`**: one call an agent made through the door and the airlock relayed to the version's MCP server
  ([Call an airlock from your workflow](integrate.md#an-agents-own-tools)). Its `outcome` is `answered` when the
  server returned a result, an empty one included, and `error` when the call failed, its kind in the tool's `error`
  (`login_refused`, `unreachable` or `failed`). It has no conversation, question, answer, reason, evidence,
  verifiers, figures, grounding or model: its `tools` holds the one call, with the data source, the rows, the rule
  version, the rules that matched, the statement's and the rows' hash, and its arguments sealed as an exchange's tool
  arguments are. The fields: [Security, Audit trail](security.md#audit-trail).

A draft that is called through its door is used: the backend counts `exchange` and `tool_call` lines alike when it
looks for a draft nobody has used in the days its admin allows ([Build](build.md)).

### How a line reaches the backend

1. **The key.** At admission, once the airlock is known and before its roles are checked, a pod with an ingest asks
   the backend for the asker's key: `POST /v1/audit/keys` on the same port 8085, with the airlock's **ingest
   token**, for the token's `sub` ([API](api.md#post-v1auditkeys)). The pod keeps at most 10,000 keys, each for one
   hour, in memory, so a person who asked within the hour costs no request. It holds public keys only. A request
   the airlock refuses with a 403 is sealed with the key too. While the key endpoint does not answer, a person whose
   key the pod holds is not held up, in either runtime. In the Python runtime at most 16 askers without a key wait on
   the backend at once, on threads of the key client's own; the others queue behind them.
2. The airlock pod seals the line and writes it to its buffer: one file per line on an `emptyDir` of the pod
   (`/var/lib/aisolate/audit`, at most 64 MB of lines), so a restarted container keeps what was not sent. The sealed
   line is also what goes to stdout. An exchange that was admitted is sealed with the key admission took; nothing
   asks for it again.
3. One sender hands the oldest line to the backend's ingest, `POST /v1/audit/events` on its ingest port 8085,
   with the airlock's **ingest token**, and deletes it once the backend took it.
   While the backend is away it retries, in order: no line overtakes another. The backend takes sealed lines only:
   a line that is not sealed is refused with 400. A line refused with 400 is never sent again, since it would hold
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
is `sealed`, or `clear` for a line stored before sealing existed, which keeps its text in its body and its chain
unchanged.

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
question, sealed or, on a line stored before sealing, in clear. Only the install's clean slate, `DELETE /v1/spaces`, removes every conversation and every line; the records of erasures (`conversation_events`, which hold persons' `sub`) survive it, the table being append-only.

### Reading it

| Who | What |
|---|---|
| `aisolate-auditor` (realm role) | The **Audit** page of the AIsolate UI and the audit endpoints, every space's, nothing else |
| `aisolate-admin` (realm role) | The same, beside everything else the admin may do |
| A developer of a space | The same for the spaces they develop: the list holds only their events, another space's event or chain is 403 |

The **Audit** page lists the lines newest first (time, space, airlock, version, user, client, outcome, figures by
provenance, tokens), with filters; its search looks in the space, airlock, version, user, client and trace id, not in
the text. One opens the exchange: for a sealed line a note that its question, answer and tool arguments are sealed
with the asker's key and not readable here, the tools by name with their data sources and row counts, the verdicts, the tokens, the key's id,
its trace (Monitoring's trace page when the install has a trace store, else a configured trace viewer), and whether
its airlock's chain is intact. A line stored before sealing is shown as it was: the question, the answer with each
figure's provenance and the tools with their arguments. A `tool_call` line opens as a **Tool call** (the tool, the data
source, the rows, the rule version, the rules, the two hashes, the error, and a note that its arguments are sealed)
in place of the question, the answer and the model; a refusal at the door says it was refused at the tools' door.
**Export as**, next to **View trace**, downloads that exchange alone: a PDF to read, its line as JSON, or its XBRL report ([Export](#export)). The API: [The audit endpoints](api.md#the-audit-endpoints).

## The taxonomy

The AIsolate Audit taxonomy lives in [`taxonomy/audit`](../taxonomy/audit/README.md): namespace
`https://aisolate.ai/xbrl/audit/2026-10-26`, prefix `aisolate`, one entry point, published by AIsolate as a
Taxonomy Package (`aisolate-audit-2026-10-26.zip`).

A report is one XBRL 2.1 instance in XML (xBRL-XML), a single `.xbrl` file, of one organisation (the entity) and
one period. Its facts form three tables, the taxonomy's three hypercubes:

- **Exchanges**, one row per question put to an airlock: the space, the airlock, the version, the time, the
  user, the question and the answer (absent unless answered; a sealed line has neither, so its row has no
  Question and no Answer fact), the outcome (`answered`, `dont_know`, `refused`,
  `error`), the model, its input and output tokens and the duration.
- **Tool calls**, one row per tool call of an exchange: the tool, the data source and the rows returned.
- **Verifiers**, one row per verifier run on an exchange's answer: its name and verdict (`pass`, `warn`,
  `fail`).

Each exchange is a context of its own: the typed dimension `aisolate:ExchangeAxis`, its member
`aisolate:ExchangeId` the trace id. A tool call and a verifier run add their number within the exchange
(`aisolate:ToolCallAxis`, `aisolate:VerifierAxis`, from 1). The facts in those contexts are the concepts:
`aisolate:User`, `aisolate:Question`, `aisolate:Answer`, `aisolate:Outcome` and the rest. Everything
else the audit trail holds (the client, the conversation's id, the refusal reason, the evidence, the figure counts, a
tool call's hashes, and the sealed text) stays in the trail, read in the **Audit** page and through the API; the
report has no fact
for it.

A call made at the door is no exchange: a `tool_call` line has no row in the report, which holds exchanges and
refusals alone, and a refusal at the door is a refused row with no Question fact and no tool call.

**The one check.** A refused question calls no tool: an exchange whose outcome is `refused` has no tool call. A
report that breaks it is not a valid AIsolate Audit report; an XBRL processor checks it.

## Export

**Export as** on an audit event's page downloads that exchange alone, through
`GET /v1/audit/events/{id}/export?format=pdf|json|xbrl`: `aisolate-audit-event-<id>.pdf`, `.json` or `.xbrl`.
The report of every line a search finds over a period comes from the API alone, `GET /v1/audit/export` with the
list's `q`, `from`, `to` and `space`: `aisolate-audit-<UTC date>.xbrl`. Both have the access of the audit
endpoints ([The audit endpoints](api.md#the-audit-endpoints)).

The `.xbrl` file is plain XML text, not an archive: open it in a text editor or a browser, or load it in an XBRL
processor with the taxonomy package ([The taxonomy](#the-taxonomy)).

The report's entity is `AISOLATE_AUDIT_ENTITY`, an LEI or `<scheme>:<id>`, the install itself when it is empty
([Configuration](configuration.md)). Its period is whole UTC days: from `from`'s day (the oldest line's without
one) to `to`'s (today without one).

What each format holds of a line depends on whether it is sealed:

| Format | A sealed line | A line stored before sealing |
|---|---|---|
| JSON | The line as stored: the readable fields and `sealed`, no text | The line as stored, the text in place |
| PDF | The time, space, airlock and version, an `Event` line when the line is a refusal or a tool call, then the user, outcome, tools, tokens and duration, and a `Text` field that reads `sealed`; no question and no answer | The question and the answer too |
| XBRL | The exchange's facts without a Question and an Answer fact | The Question and the Answer facts too |

No format holds sealed text in clear: it cannot be read in AIsolate until openings exist. The report
of lines stored before sealing holds the question and the answer as they were asked and given: a hospital's report
holds what its doctors asked about patients and what they were told, so it stays inside the organisation, as the
audit trail does.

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
