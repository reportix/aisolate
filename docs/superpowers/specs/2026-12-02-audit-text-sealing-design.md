# Audit text sealing: design

- **Date:** 2026-12-02
- **Status:** approved on 2026-12-02; not yet built
- **Decisions taken with:** Federico Cavalieri
- **Related:** [Conversations](2026-12-02-conversations-design.md), which shares this design's key directory and key
  service

## 1. Problem

Every exchange leaves one audit line. The line holds who asked, the question, the answer and the tool calls with their
arguments. All lines go to one table, and the admin, the auditor and a space's developers read them in full. A copy is
printed to stdout for a SIEM.

Some organisations must log every prompt and every answer, and at the same time must not let one person read what
another person was authorised to see. For them a single readable log is the problem itself: someone who may not query
a colleague's data can still read that colleague's questions and answers in the log. Separating the log by department
does not solve it, because two people in one department can hold different authorisations. The separation has to be
per person.

## 2. Goals and non-goals

**Goals**

- The text of an audit line is unreadable to everyone by default: a space's developers, auditors, admins, and anyone
  with direct access to the database, the pod's buffer or the SIEM copy.
- Reading the text of one person's lines is a deliberate, approved, recorded act.
- The requirement that every exchange is logged stays, with the existing guarantees: append-only, hash-chained, fail
  closed.
- Where a customer's key service holds the master key, a cluster administrator cannot read the text either, and the
  key service logs every opening independently.

**Non-goals**

- Sealing who asked, when, which airlock, the outcome or the counts. These stay readable.
- Deciding automatically that a reader is authorised for the same data as the person who asked (section 12).
- Conversations: an airlock's memory and a person's history. The
  [conversations design](2026-12-02-conversations-design.md) covers them, with a second key per person. The audit
  key must open only through an approved opening, so memory cannot use it.
- Compatibility with existing installs or existing audit lines. There are none.

## 3. Decisions

| # | Decision | Chosen |
|---|---|---|
| 1 | Who is kept out | Developers, auditors and admins, and anyone with database access; database access is the bar |
| 2 | Who may still read | A requester, case by case, through an approved and recorded opening |
| 3 | Automatic reading by "same data" authorisation | Not now; its inputs are recorded from the first version |
| 4 | Where the master key lives | A Kubernetes Secret or AWS KMS, behind one interface |
| 5 | Approval | Two people by default; an install setting allows one |
| 6 | Whose key seals a line | The person's own key pair |
| 7 | Unsealed mode | None inside a sealing install; a whole install can be declared for development |
| 8 | Who may request an opening | Auditors, and a space's developers for their own space |

The cryptographic parameters, names of settings, tables and endpoints below are this design's own choices, open to
review.

## 4. Overview

**A person's first exchange.** The airlock pod asks the backend for the person's public key over the ingest port. If
the person has none, the backend has the key service create a key pair with the private half already wrapped, and
stores the public key and the wrapped private key in the key directory.

**Every exchange.** The pod seals the text of the line with a fresh key and wraps that key with the person's public
key. The buffer, the stdout copy and the backend's table receive the sealed line.

**An opening.** A requester asks to read one person's lines for a period, with a reason. An approver agrees. The
backend has the key service unwrap that person's private key and serves the text to the requester until the opening
expires. Every step is written to a permanent record.

| Component | Holds | Can seal | Can open |
|---|---|---|---|
| Airlock pod | The person's public key, cached | Yes | No |
| Backend | The key directory: public keys and wrapped private keys | No | Only through the key service, during an approved opening |
| Key service | The master key | No | Unwraps one person's key per call |
| Database | Sealed lines and wrapped keys | No | No |

## 5. Sealing a line

### 5.1 What is sealed

| Part of the line | Sealed | Why |
|---|---|---|
| `question`, `answer` | Yes | Text |
| `tools[].args` | Yes | Arguments can name people and values |
| `grounding` | Yes | The answer in pieces, with its quotes |
| `tools[].error`, `reason`, `outcome` | No | Fixed codes |
| Everything else | No | Identifiers, counts, hashes and times |

### 5.2 The scheme

- One AES-256-GCM key per line, random. Each sealed part gets its own random 96-bit nonce.
- The line key is wrapped with the person's RSA-3072 public key, RSA-OAEP with SHA-256.
- The plain value of a part is its JSON value, serialised canonically (sorted keys, no insignificant whitespace).
- The additional authenticated data of a part is
  `aisolate-audit-seal/v1|<space>|<airlock>|<version>|<ts>|<trace_id>|<key_id>|<part>`, where `<part>` is `question`,
  `answer`, `grounding` or `tools[<i>].args`, and a missing trace id is the empty string. Sealed text copied onto
  another line, or onto another part of the same line, does not open.
- The Java airlock and the Python airlock implement the scheme with their standard cryptography libraries. Shared
  test vectors keep them interchangeable.

### 5.3 The line

A sealed line has `"text": "sealed"`, no `question`, `answer` or `grounding`, no `args` in its tool entries, and:

```json
"sealed": {
  "v": 1,
  "key_id": "pk_3f9c1e7a52b04d18",
  "wrapped_key": "<base64>",
  "parts": {
    "question": {"n": "<base64 nonce>", "c": "<base64 ciphertext and tag>"},
    "answer": {"n": "…", "c": "…"},
    "grounding": {"n": "…", "c": "…"},
    "tools": [{"n": "…", "c": "…"}, null]
  }
}
```

`parts.tools` has one entry per tool call, `null` where the call recorded no arguments. A part the line does not have
(`answer` when the model did not answer) is absent. A line that is not sealed has `"text": "clear"` and the parts in
place, as today (section 10).

### 5.4 Getting the person's key

- A person is the token's `sub`, as issued by the application users' identity provider. A machine client's token has
  a `sub` too, so the rule is the same.
- At admission, before the exchange runs, the pod takes the person's key id and public key from its cache or from the
  backend (section 6). The cache is in memory, at most 10,000 entries, each kept for one hour.
- A request refused with 403 comes from a valid token, so the person is known and the refusal's line is sealed the
  same way.

### 5.5 Inputs for a later "same data" rule

The MCP server already computes, per call, the rules that matched and the resulting obligations, and returns the
rules' names with the evidence. Each tool entry of the line gains two readable fields:

- `rules`: the names of the rules that matched.
- `obligations_hash`: SHA-256 over the canonical JSON of the rule version, the row filter with its bound values, the
  hidden columns, the masked columns and the minimum group size.

Both MCP servers, Java and Python, add the fingerprint to the evidence, and both airlocks copy the two fields into
the line. Two people with the same fingerprint for a call saw the data under the same restrictions. The fingerprint
differs between two people whose row filter binds their own identity, which is the intended behaviour.

### 5.6 The conversation

The line gains `conversation`, readable: the id the chat request named, always present, `null` when it named none (the
[conversations design](2026-12-02-conversations-design.md), section 5.1). An investigator can group a person's lines
by conversation. The id is the client's own and holds no text.

## 6. The key directory

**Table `person_keys`**, shared with the conversations design, which keeps each person's memory key in it

| Column | Holds |
|---|---|
| `key_id` | Primary key, `pk_` and 16 random hex digits |
| `subject` | The token's `sub` |
| `purpose` | `audit-text` for this design's keys, `memory` for the other's; unique together with `subject` |
| `public_key` | The public key, DER (SubjectPublicKeyInfo); empty for `memory` |
| `wrapped_key` | The private key, wrapped by the key service; for `memory`, the wrapped memory key |
| `provider` | `secret` or `aws-kms` |
| `master_key_ref` | Which master key wrapped it |
| `created_at` | When |

A row with the purpose `audit-text` is created on the person's first exchange and is never updated or deleted in this
version. Creation is idempotent: two pods asking for the same new person at once get the same row.

**Endpoint.** `POST /v1/audit/keys` on the ingest port, guarded by the airlock's ingest token like the ingest itself.
The body names the space, the airlock and the subject. The answer is the key id, the public key and the algorithm.

| Status | Meaning |
|---|---|
| 200 | The person's key, created if needed |
| 403 | The ingest token is not that airlock's |
| 429 | The airlock created too many new keys (default 60 a minute, `platform.audit.keys.newPerMinute`) |
| 503 | The key service could not create a key |

## 7. The key service

Only the backend talks to it. Every operation takes a purpose, `audit-text` here:

- **Create a key pair** for a subject and a purpose: returns the public key, the wrapped private key and the master
  key reference.
- **Create a data key** for a subject and a purpose: used by the conversations design alone.
- **Unwrap** a subject's wrapped key for a purpose: returns the key, or refuses.

The install chooses the implementation with `platform.audit.keys.provider`.

### 7.1 `secret`

- The master key is 32 random bytes in a new Kubernetes Secret, `AISOLATE_AUDIT_KEY`, separate from the credentials
  key so the two can be held and backed up separately.
- Create: the backend generates the RSA-3072 pair, wraps the private half with AES-256-GCM under the master key with
  `aisolate-person-key/v1|<purpose>|<subject>` as additional authenticated data, and discards the plain copy.
- The master key reference is a short hash of the master key, as `CredentialCipher` does, so a changed key is told
  from a damaged row.
- It keeps out someone with database access. A cluster administrator who reads both the Secret and the database can
  open everything. The documentation says so.

### 7.2 `aws-kms`

- The master key is a symmetric KMS key the customer creates. It never leaves KMS.
- Create: `GenerateDataKeyPairWithoutPlaintext`, RSA_3072, with the encryption context
  `{"aisolate:subject": "<sub>", "aisolate:purpose": "audit-text"}`. The backend receives the public key and the
  wrapped private key, and never sees the private key at creation.
- Unwrap: `Decrypt` with the same encryption context. KMS refuses another subject's context and logs the call with
  the context, so the customer's own log shows whose key was opened and when.
- The backend needs network egress to the KMS endpoint, rendered as a NetworkPolicy peer like the metrics and tracing
  egress, and AWS credentials from the default provider chain.
- Settings: `platform.audit.keys.awsKms.keyId`, `.region`, and `.endpoint` for a local emulator.

**Two-person approval enforced by KMS (optional).** The customer's key policy gives the backend's role the right to
create key pairs and no standing right to decrypt. For each opening, the approver issues a KMS grant with their own
AWS identity: operation `Decrypt`, grantee the backend's role, constrained to that subject's encryption context, and
retires it when the opening ends. AIsolate creates no grants. Its only part is to treat a refused unwrap as "waiting
for the key service" (section 11). The opening's page shows the subject value the grant must name. By default the
backend's role may decrypt, AIsolate enforces the two-person rule, and KMS logs every unwrap.

Checked against the AWS KMS documentation on 2026-12-02:

- `GenerateDataKeyPairWithoutPlaintext` accepts `RSA_3072` and an encryption context, returns the public key as DER
  SubjectPublicKeyInfo, and requires a symmetric encryption KMS key that is not in a custom key store.
- `Decrypt` fails unless it is given the same encryption context.
- A grant can be limited to the `Decrypt` operation and to an exact encryption context (`EncryptionContextEquals`),
  and can name a retiring principal. A new or retired grant can take up to five minutes to take effect, which the
  "waiting for the key service" state absorbs.
- KMS shows the encryption context in plain text in its logs. That is intended here: the subject is the identity
  provider's opaque user id, and the log entry is the independent record of whose key was opened.
- A key policy can tell the two purposes apart with the condition key `kms:EncryptionContext:aisolate:purpose`. The
  install guide shows one that lets the backend's role decrypt memory keys at any time and audit keys only through
  a grant.

## 8. Openings

### 8.1 Roles

All are roles of the operators' realm.

| Role | Reads the readable part of lines | Requests an opening | Approves |
|---|---|---|---|
| `aisolate-auditor` | Every space | Yes, any space | No |
| `aisolate-audit-approver` (new) | No | No | Yes, never their own request |
| `aisolate-admin` | Every space | No | No |
| A space's developer | Their spaces | Yes, their own space only | No |

A person may hold more than one role. The admin has no reading power beyond the auditor's.

### 8.2 A request

A request names a key id (taken from a line), a period, optionally a space or an airlock, and a written reason. A
developer's request must name one of their spaces. The period is at most `platform.audit.openings.maxDays` long
(default 31). The request stores the `user` value of the newest line under that key, so the approver sees who it
concerns.

### 8.3 Its life

| State | Reached when |
|---|---|
| `requested` | Created |
| `approved` | An approver other than the requester agrees; or at once, with `platform.audit.openings.approvals: 1` |
| `denied` | An approver refuses, with a note |
| `withdrawn` | The requester takes it back before a decision |
| `lapsed` | Undecided after `platform.audit.openings.lapseDays` (default 7) |
| `closed` | The requester ends an approved opening early |
| `expired` | `platform.audit.openings.hours` (default 8) after approval |

### 8.4 Reading

- A read names its opening: the audit endpoints and the exports take `opening=<id>`. The backend checks that the
  opening is the caller's and is approved and not ended, and serves the text of the lines that carry its key id and
  fall within its period and scope. Every other line comes back sealed.
- The backend unwraps the person's private key on first use, keeps it in memory for at most five minutes at a time,
  and never writes it anywhere.
- **Limit:** a person's key opens all of that person's lines. The key service enforces "this person"; the period and
  the scope are enforced by the backend.

### 8.5 The record

**Table `audit_openings`** holds each request's current state. **Table `audit_opening_events`** is the record: one
row per event, protected like `audit_events` (a role that may only INSERT and SELECT, a trigger that refuses UPDATE,
DELETE and TRUNCATE), hash-chained in one chain, and kept as long as the audit trail.

| Event | Carries |
|---|---|
| `requested` | Requester and their role, key id, the person's `user` value, period, scope, reason |
| `approved`, `denied` | Who decided, and the note |
| `withdrawn`, `lapsed`, `closed`, `expired` | Who, where a person acted |
| `key_unwrapped` | The provider and the master key reference |
| `read` | How many lines were served with their text, and the first and last line ids |
| `unreadable` | The line that did not open |

The backend also prints each event to stdout as one JSON line, for a SIEM. Auditors, approvers and the admin read the
record; a developer reads the events of their own requests.

**Endpoints** (backend API, operators' realm): `POST /v1/audit/openings`, `GET /v1/audit/openings`,
`GET /v1/audit/openings/{id}`, `POST /v1/audit/openings/{id}/approve`, `/deny`, `/withdraw` and `/close`,
`GET /v1/audit/openings/events` and `GET /v1/audit/openings/verify`.

## 9. What changes for readers

- **The audit table.** The plain `question` and `answer` columns go. New columns: `key_id` and `text_mode`
  (`sealed` or `clear`). The hash chain is unchanged, computed over the line as stored.
- **The API.** The audit endpoints return the readable part and `text`. The `q` filter, which searches the question
  text, is removed: sealed text cannot be searched in the database.
- **The UI.**
  - The Audit page lists lines without the question and shows an exchange's readable part, with "Request opening".
  - A new Openings page: my requests, those waiting for my approval, the history, and the record.
  - The Monitoring trace pages take their title from the airlock and the time, not from the question.
- **Exports.** JSON gives the line as stored, sealed parts included, so a chain can be verified from an export. The
  PDF and the XBRL report leave out the question, the answer and the tool arguments unless the export names an opening
  that covers the line. The taxonomy does not change.
- **Verification.** Re-running a tool call needs its arguments, so it needs an opening.
- **The SIEM.** It receives the sealed lines: a second, independent copy whose readable fields can be counted and
  searched. Reading the text always goes through AIsolate.
- **Developers.** They no longer read the text of exchanges in their space. For their own tests the chat endpoint
  still streams the tool calls, the evidence and the answer to the caller. For another person's exchange they request
  an opening for their space.

## 10. Development installs and headless

- **`platform.audit.text`** is `sealed` (the default) or `clear`. It is an install-wide setting; no space, airlock or
  version can change it.
- With `clear`, lines carry their text with `"text": "clear"`, the audit readers see it as they do today, the key
  directory and openings are unused, and the UI shows a permanent notice that this install does not seal audit text.
- A headless install has no backend, so no key directory. Its stdout lines are always `clear`, and the documentation
  says so.

## 11. Failures

| Failure | Behaviour |
|---|---|
| The pod cannot get a person's key | The existing `platform.audit.failClosed` rule: refuse with 503 `audit unavailable` (default); with the rule off, answer and drop the line, counted. A sealing install never writes a clear line. |
| The key service is down | It is needed only for a person's first exchange and for openings. People who already have a key are unaffected. |
| The key service refuses or is down during an opening | The opening shows "waiting for the key service". Nothing is displayed. |
| A line does not open | It is shown as "cannot be opened" with its readable part, never as partial text, and an `unreadable` event is recorded. |
| The record cannot be written | The read is refused. No text is served without its record. |
| The backend restarts during an opening | The key was in memory only. The next read unwraps it again, which is recorded and, with KMS, logged again. |
| The master key is lost | The text is unrecoverable. The readable part and the chain remain. The install guide covers backing up the Secret and the KMS deletion waiting period. |

## 12. Security properties and residual risks

- **Sealed everywhere.** The text is sealed inside the airlock process, before the line reaches the buffer, stdout or
  the network.
- **The pod cannot open.** It holds public keys only.
- **The airlock's own code.** Its handlers run in the airlock pod and see the question and the answer while the
  exchange runs, as today. Sealing protects the stored record, not the running exchange.
- **Made-up persons.** An airlock's own code could request keys for subjects that do not exist. The rate limit bounds
  it. Public keys are not secret.
- **The backend during an opening.** While an opening is in use, the backend holds one person's private key in
  memory. With the `secret` provider, or with KMS in its default policy, a compromised backend can unwrap any
  person's key. With the grant pattern of section 7.2 it can unwrap only keys with a live grant.
- **Scope within a person.** Section 8.4's limit.
- **Readable fields.** Who asked which airlock and when stays readable to audit readers, by decision 1's scope.
- **A later "same data" rule.** It would let the backend open lines without a human decision, which gives some
  component a standing power to open any line. That trade-off is the reason it is not in this design; section 5.5
  records what it would need.

## 13. Testing

- **Sealing.** Round trip; tampered text, text moved to another line or another part, and the wrong person's key all
  fail to open. Shared vectors prove the Java and Python airlocks produce interchangeable lines.
- **Key service.** One contract test both implementations pass. The KMS implementation runs against a local emulator.
- **Key directory.** Idempotent creation under concurrent requests; the rate limit; the ingest token check.
- **Openings.** Every state change; an approver cannot approve their own request; expiry; the one-person setting;
  each role's access, with a developer limited to their own space.
- **The record.** Append-only, and the chain verifies.
- **Conformance.** A sealing install never holds a known question in clear in the table, the buffer or stdout. A
  development install marks its lines.
- **End to end.** Ask; check the stored line holds no clear text; request; approve; read; let it expire; check the
  text is no longer served.

## 14. Settings

| Setting | Default | Meaning |
|---|---|---|
| `platform.audit.text` | `sealed` | `clear` declares a development install |
| `platform.audit.keys.provider` | `secret` | `secret` or `aws-kms` |
| `platform.audit.keys.newPerMinute` | 60 | New person keys per airlock per minute |
| `platform.audit.keys.awsKms.keyId`, `.region`, `.endpoint` | none | The KMS key; the endpoint only for an emulator |
| `platform.audit.openings.approvals` | 2 | 1 lets a request open without a second person |
| `platform.audit.openings.maxDays` | 31 | Longest period of one request |
| `platform.audit.openings.hours` | 8 | How long an approved opening stays open |
| `platform.audit.openings.lapseDays` | 7 | When an undecided request lapses |

The Helm chart lives in its own repository and needs the matching values, the new Secret, the KMS egress policy and
the new realm role.

## 15. Documentation to update

`docs/audit.md`, `docs/security.md` (the audit trail, the layers, the residual risks), `docs/api.md`,
`docs/concepts.md` (roles, the audit record), `docs/configuration.md`, `docs/install.md`, `docs/develop.md`,
`docs/observability.md` (trace titles), `docs/verification.md`, the taxonomy's README, and the release notes.

## 16. Not in this design

- Rotating a person's key, re-wrapping after a master key change with the `secret` provider, and moving an install
  from one provider to the other.
- Telling a person that their lines were opened.
- Saving one's own test exchanges from the CLI or the sample chat.
- Searching within opened text.
- Other key services.

## 17. Implementation plans

This design and the [conversations design](2026-12-02-conversations-design.md) are built as seven plans. Plans A, B,
C, F and G are this design's.

| Plan | Contains | Needs |
|---|---|---|
| A. Person keys | `person_keys`, the key service interface with its contract test, and the `secret` provider, for both purposes | Nothing |
| B. Audit sealing | The line format with `text`, the sealing code in both airlocks with shared vectors, the key endpoint, the table changes, and the API and UI showing the readable part | A |
| C. Audit openings | The tables, the endpoints, the new role, the record and its chain, the Openings page, and exports within an opening | B |
| D. Conversation memory | The conversations design, sections 5 to 9 and 11 to 13 | A |
| E. Conversation history | The conversations design, section 10 | D |
| F. AWS KMS | The second key service for both purposes, its egress and credentials, and the key policy and the grant pattern in the install guide | A |
| G. Audit, the rest | The development install setting and its notice, developers' requests, the inputs of section 5.5 in both MCP servers, conformance and end-to-end tests, and the documentation | C |

After plan A, three lines can proceed side by side: B, C and G; D and E; and F.

After plan B and before plan C, sealed text cannot be read by anyone. That is acceptable only because no install
exists yet.
