# Conversations: design

- **Date:** 2026-12-02
- **Status:** approved on 2026-12-02; not yet built
- **Decisions taken with:** Federico Cavalieri
- **Related:** [Audit text sealing](2026-12-02-audit-text-sealing-design.md), whose key directory and key service
  this design shares and changes (section 15)

## 1. Problem

AIsolate stores nothing about a conversation. An exchange is one message and its answer, and what an airlock remembers
is the developer's own `ConversationMemory` handler. The templates keep each person's last three questions in the
pod's process memory: a restart loses them, and a person's several chats share them.

A developer who wants memory to last writes it to a data source, under that source's one role. Every person's
conversations then sit in one table that anyone holding the role can read. Some organisations must not let one person
read what another person asked or was told, and for them that shared table is the problem itself. Separating it by
department does not solve it, because two people in one department can hold different authorisations. The separation
has to be per person.

A chat client that shows a person their earlier conversations has the same problem one step further: it needs the
answers, and when the airlock does not serve them it keeps its own copy, again in one shared place.

## 2. Goals and non-goals

**Goals**

- An airlock remembers per person and per conversation, across restarts and replicas.
- A person can list, read and delete their own conversations, from any client.
- A person's conversations are sealed with that person's key. Someone with access to the database cannot read them.
- Nobody else gets a way to read them: no developer, auditor or admin. An investigator uses the audit trail and its
  openings, which hold the same text.
- An airlock keeps nothing unless it says so.

**Non-goals**

- Keeping the backend itself out. It opens a person's conversations when that person asks (section 14).
- Recalling answers to the model. Data reaches an answer only through a governed tool call with evidence.
- Sharing, publishing or exporting a conversation, and searching in conversations.
- Memory that crosses airlocks, or that holds across a person's conversations.
- Compatibility with existing installs. There are none.

## 3. Decisions

| # | Decision | Chosen |
|---|---|---|
| 1 | What a conversation is for | Memory for the model, and the person's own history |
| 2 | Scope of memory | Per person, per airlock and per conversation; never across airlocks |
| 3 | Who is kept out | Other people through the product, and anyone with database access |
| 4 | What the model recalls | The person's earlier questions only; answers are stored for the person, never recalled |
| 5 | Where conversations live | AIsolate's own store in the backend's database, sealed per person |
| 6 | Whose key | A memory key per person, separate from the person's audit key |
| 7 | Who else may read | Nobody; there is no opening for conversations |
| 8 | Default | Off; an airlock turns it on |

The cryptographic parameters, the limits, and the names of settings, tables, headers and endpoints below are this
design's own choices, open to review.

## 4. Overview

**An exchange.**

1. The chat request names a conversation, or none.
2. At admission, the airlock pod opens the conversation at the backend's ingest port, with its own ingest token and
   the person's token. The backend checks both, opens the person's memory key through the key service, and answers
   with the conversation's earlier questions and a ticket.
3. The memory handlers read the earlier questions and add what they choose to the model's context.
4. After the answer went out, the pod hands the exchange to the backend with the ticket. The backend seals and
   stores the question and the answer.

**A person's history.** The person's client asks the airlock for their conversations. AIsolate's own code in the pod
admits the request as it admits a question and forwards it to the backend with both tokens. The backend opens the
text and the pod returns it.

| Component | Holds | Can open a person's conversations |
|---|---|---|
| Chat client | The conversation id | Only by asking as that person |
| Airlock pod | The person's token while they ask; the earlier questions of the conversation in use | Only for people whose valid token it holds, and only in its own airlock |
| Backend | Sealed conversations and wrapped memory keys | Through the key service, when a valid token of that person is presented |
| Key service | The master key | Unwraps one person's memory key per call |
| Database | Sealed text, wrapped keys and the readable facts | No |

The readable facts are who has conversations in which airlock, their ids, times and counts.

## 5. The conversation on the wire

### 5.1 The chat request

```json
{"message": "And last year?", "conversation": "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10"}
```

- `conversation` is optional. It is the client's own id for the conversation: 8 to 64 characters, each a letter, a
  digit, `-` or `_`. Any other value is 400.
- An id belongs to one person in one airlock. Two people who send the same id have two conversations.
- A request without an id uses the person's default conversation in that airlock, stored under the id `default`,
  which no client can send.
- The id is stored readable, which is why it cannot carry a title: the pattern admits no spaces.
- The answer document and the event stream do not change.
- A conversation belongs to the airlock, not to a version. A new version continues it, and each stored exchange
  records which version answered.

### 5.2 The airlock's setting

```yaml
apiVersion: aisolate.dev/v1
kind: Airlock
spec:
  conversations:
    keep: true          # default false: nothing is stored, nothing is recalled
    retentionDays: 30   # idle days before a conversation is removed
```

- The deploy writes it from `aisolate.yaml`, and the AIsolate UI's airlock form edits it, like the airlock's other
  fields.
- `retentionDays` defaults to `platform.conversations.retentionDays`. The value in force is the smaller of the
  airlock's and `platform.conversations.maxRetentionDays`.
- With `keep` off, a `conversation` in the request is validated and otherwise ignored, and a handler sees an empty
  conversation. A version that lists a memory handler on such an airlock is valid; the deploy says that it will
  remember nothing.

### 5.3 Discovery

`GET /v1/airlocks` gains `conversations` (true or false) on each airlock, so a client knows whether to name
conversations and whether to ask for history.

## 6. Keys

### 6.1 The memory key

- Each person gets a memory key: 32 random bytes, used for AES-256-GCM. It is created on the person's first
  conversation in any airlock and wrapped by the key service.
- It is a second key, separate from the person's audit key. The audit key must open only through an approved
  opening; the memory key must open by itself whenever the person asks. One key cannot do both.
- Only a valid token creates a memory key, so no key exists for a subject the identity provider did not issue.

### 6.2 The key directory

The audit design's directory becomes one table for both keys, `person_keys`:

| Column | Holds |
|---|---|
| `key_id` | Primary key, `pk_` and 16 random hex digits |
| `subject` | The token's `sub` |
| `purpose` | `audit-text` or `memory`; unique together with `subject` |
| `public_key` | The public key, for `audit-text`; empty for `memory` |
| `wrapped_key` | The private key (`audit-text`) or the memory key (`memory`), wrapped by the key service |
| `provider` | `secret` or `aws-kms` |
| `master_key_ref` | Which master key wrapped it |
| `created_at` | When |

### 6.3 The key service

Its operations take the purpose:

- **Create a key pair** for a subject and a purpose (`audit-text`).
- **Create a data key** for a subject and a purpose (`memory`): returns the wrapped key and the master key
  reference.
- **Unwrap** a subject's wrapped key for a purpose.

**`secret`.** The backend generates the memory key and wraps it with AES-256-GCM under the master key, with
`aisolate-person-key/v1|<purpose>|<subject>` as additional authenticated data. A wrapped key moved to another person
or another purpose does not open.

**`aws-kms`.** Create is `GenerateDataKeyWithoutPlaintext` with `KeySpec` `AES_256` and the encryption context
`{"aisolate:subject": "<sub>", "aisolate:purpose": "memory"}`. Unwrap is `Decrypt` with the same context. The backend
never sees a memory key at creation, and KMS logs every unwrap with its context.

The purpose in the encryption context lets the customer's key policy treat the two keys differently. The backend's
role may decrypt at any time when `kms:EncryptionContext:aisolate:purpose` is `memory`, and decrypts audit keys only
through the per-opening grants of the audit design.

Checked against the AWS documentation on 2026-12-02:

- `GenerateDataKeyWithoutPlaintext` accepts `AES_256` and an encryption context, returns only the encrypted key, and
  requires a symmetric encryption KMS key that is not in a custom key store.
- `Decrypt` fails unless it is given the same encryption context.
- The condition key `kms:EncryptionContext:context-key` applies to `Decrypt`, `GenerateDataKeyWithoutPlaintext`,
  `GenerateDataKeyPairWithoutPlaintext` and `CreateGrant`, in key policies and IAM policies. AWS's own key policies
  use context keys that contain colons (`kms:EncryptionContext:aws:cloudtrail:arn`).

### 6.4 In use

The backend keeps an unwrapped memory key in memory for at most five minutes after unwrapping it, for at most 10,000
people at once, and never writes it anywhere. With KMS that is one logged unwrap per person per five minutes of
activity.

## 7. The store

### 7.1 Tables

**`conversations`**, one row per person, airlock and id:

| Column | Holds |
|---|---|
| `id` | Primary key |
| `space`, `airlock`, `subject`, `conversation_id` | Whose and where; unique together |
| `key_id` | The memory key that seals its exchanges |
| `created_at`, `last_exchange_at` | When |
| `next_position` | The position the next exchange takes |

**`conversation_exchanges`**, one row per exchange:

| Column | Holds |
|---|---|
| `conversation`, `position` | Primary key; positions rise by one and are never reused |
| `at`, `version`, `trace_id` | When, which version answered, and the exchange's trace |
| `ticket` | The id of the ticket that wrote it; unique |
| `question` | The sealed question, with its nonce |
| `answer` | The sealed answer document, with its nonce; empty until history is built, and when not kept |

Unlike the audit tables these are not append-only: retention, the person and an admin remove rows. Removing a
conversation removes its exchanges.

**`conversation_events`** records an admin's erasures (section 11). It is append-only as `credential_events` is: a
role that may only INSERT and SELECT, and a trigger that refuses UPDATE, DELETE and TRUNCATE.

### 7.2 Sealing

- AES-256-GCM under the person's memory key, with a random 96-bit nonce for each question and each answer.
- The additional authenticated data is
  `aisolate-conversation/v1|<space>|<airlock>|<conversation id>|<position>|<part>|<subject>`, where `<part>` is
  `question` or `answer`. The subject comes last because it is the one field that may contain `|`. Text copied to
  another conversation, another position, another part or another person does not open.
- The plain value of a question is its text. The plain value of an answer is the exchange's JSON answer document,
  the one a caller asking for JSON receives, byte for byte as the pod sent it.
- The backend seals and opens. The pod cannot: it would need the person's key, and the developer's code runs in that
  process. Between the pod and the backend the text therefore travels unsealed, on the ingest port.

### 7.3 Bounds

- A conversation keeps its newest `platform.conversations.maxExchanges` exchanges (default 200). An append beyond
  that removes the oldest.
- A person keeps at most `platform.conversations.maxPerPerson` conversations per airlock (default 500). A new one
  beyond that removes the one idle the longest.
- An answer document larger than `platform.conversations.maxAnswerBytes` (default 262,144) is not kept. The question
  is.

## 8. The ingest endpoints

They are served on the backend's ingest port, which only the airlock and MCP server pods reach. The port's filter
admits them beside the audit and code paths.

### 8.1 Open

`POST /v1/conversations/open`, with `Authorization: Bearer <ingest token>`, the person's token in the header
`AIsolate-User-Token`, and a body naming the space, the airlock, the version and the conversation id (none for the
default).

The backend checks, in this order:

1. The ingest token is that version's.
2. The airlock keeps conversations, by the backend's own copy of its document.
3. The person's token: its signature against the application users' issuer's keys, the issuer, the audience
   `aisolate`, its times, and a `sub`. The `sub` is the person.

It answers with the conversation's last 20 questions, oldest first, each with its time, and a ticket. A conversation
that does not exist yet answers no questions: it is created by its first append, so an exchange that fails leaves
nothing behind.

| Status | Meaning |
|---|---|
| 200 | The questions and the ticket |
| 401 | No ingest token; or the person's token was refused (`user token refused`) |
| 403 | The ingest token is not that version's |
| 409 | The airlock keeps no conversations |
| 503 | The key service could not create or unwrap the person's key |

### 8.2 The ticket

A person's token can expire while an exchange runs, so the append does not ask for it again. The ticket is the
backend's own signed note: an id, the space, the airlock, the version, the subject, the conversation id and an expiry
30 minutes ahead, signed with HMAC-SHA256 under a key derived from the ingest key. The expiry must stay above the
exchange's maximum duration (eight minutes by default).

### 8.3 Append

`POST /v1/conversations/exchanges`, with the ingest token, and a body holding the ticket, the time, the trace id, the
question and the answer document. Until history is built (plan E of section 20) the body holds no answer.

The backend checks the ticket's signature and expiry and that the ingest token is the ticket's version's. It then
takes the conversation's next position, seals, and stores. A second append with the same ticket stores nothing and
answers 200 with the position the first one took; the first answers 201.

### 8.4 History

The pod forwards a person's history requests (section 10) to the ingest port with both tokens, as for an open:
`GET /v1/conversations/{space}/{airlock}`, `GET` and `DELETE /v1/conversations/{space}/{airlock}/{id}`, and
`DELETE /v1/conversations/{space}/{airlock}`. The backend makes the three checks of section 8.1 and serves only the
rows of that `sub` in that airlock.

### 8.5 The backend checks application users' tokens

This is new. The backend validates operators' tokens today, and its ingest port takes no person's token at all.

- The backend gains a second token decoder, for the application users' issuer (`platform.identity.issuerUri`), used
  by the conversation endpoints of the ingest port alone. The API port keeps accepting operators' tokens only.
- The backend's NetworkPolicy gains egress to the application users' identity provider, with the peer the pods
  already use (`platform.identity.egress`).
- The decoder passes the token cases of the conformance suite (`conformance/cases/admission/token.json`), as the
  airlock and the MCP server do.
- The backend does not repeat the airlock's admission. The pod admits the person before it calls.

## 9. What a handler sees

### 9.1 Java

```java
public interface Exchange {
  /** The conversation this exchange belongs to; empty when the airlock keeps none. Never null. */
  Conversation conversation();
}

public interface Conversation {
  /** The id the request named, or "default". */
  String id();

  /** The person's earlier questions in this conversation, oldest first; the last 20 at most. */
  List<PastQuestion> questions();
}

public record PastQuestion(String text, Instant at) {}
```

- `ConversationMemory.recall` stays the place where the developer decides what the model is told.
- `ConversationMemory.remember` becomes a default method that does nothing. AIsolate records the exchange itself,
  after the answer went out, whatever the verdicts were. An exchange that ends in an error is not recorded.
- A handler sees the conversation in use and nothing else. No call lists other conversations or other people, and no
  call returns an answer.

### 9.2 Python

The same, as `exchange.conversation.id` and `exchange.conversation.questions`, each question with `text` and `at`. A
`@memory` class needs `recall` only.

### 9.3 The templates

The eight `SessionMemory` handlers (four templates, in Java and in Python) lose their own maps and locks. Each
recalls the last three questions of the conversation, shortened to 200 characters, as today. Their `aisolate.yaml`
sets `conversations.keep`, their READMEs say where the questions are kept, and the templates' test fakes gain a way
to preload a conversation.

## 10. History

### 10.1 Endpoints

They sit beside the chat endpoint, under the version's path, which the release's Ingress already routes to that
version's pod. Any version of the airlock serves the same conversations.

| Request | Does |
|---|---|
| `GET …/versions/{version}/conversations` | Lists the person's conversations in this airlock, newest first: `id`, `created_at`, `last_exchange_at`, `exchanges`, and `title`, the first 80 characters of its oldest kept question. `limit` (default 50, at most 100) and `cursor`. |
| `GET …/versions/{version}/conversations/{id}` | Its exchanges, oldest first: `position`, `at`, `version`, `trace_id`, `question` and `answer`. `limit` and `cursor`. |
| `DELETE …/versions/{version}/conversations/{id}` | Removes it. 204, or 404 when the person has none by that id. |
| `DELETE …/versions/{version}/conversations` | Removes all of the person's conversations in this airlock. 204. |

- `answer` is the answer document, or null when it was not kept. An exchange whose text does not open is returned
  with `"unreadable": true` and no text.
- The default conversation is listed under the id `default`.
- Every response carries `Cache-Control: no-store`.

| Status | Meaning |
|---|---|
| 401 | No valid token |
| 403 | The person is not admitted to the airlock |
| 404 | The airlock keeps no conversations, or the person has none by that id |
| 503 | The backend is unreachable |

### 10.2 Rules

- **The person's own.** The person is the token's `sub`. No parameter names another person, and there is no sharing.
- **Admission applies.** The pod admits a history request exactly as it admits a question: roles, callers and
  clients. A person who lost access to an airlock can no longer read their history there.
- **AIsolate's own code serves it.** No handler runs for these requests, and history is never passed to a handler.
- **Operators see none of it.** No endpoint of the backend's API returns conversation text.

### 10.3 The sample chat

For an airlock that keeps conversations, the sample chat sends its chat's id as `conversation`, reads the list and
the conversations from the airlock, and gains a delete action. For other airlocks it keeps its chats in the browser,
as today.

## 11. Retention and erasure

- **Idle conversations are removed.** A job in the backend, at the start and every six hours like the audit
  retention, removes each conversation whose last exchange is older than its airlock's retention in force.
- **`keep` turned off.** Recording, recall and history stop at once. The airlock's conversations go at the next
  run. So do those of an airlock that no longer exists.
- **The person erases their own** (section 10).
- **An admin erases without reading.** `DELETE /v1/conversations?subject=<sub>` on the backend's API, optionally
  with `space` and `airlock`, for the realm role `aisolate-admin`. It answers the counts and writes one row of `conversation_events`:
  who, when, whose, where and how many, never text.
- **The reset.** `DELETE /v1/spaces`, the install's clean slate, removes every conversation.
- **Counts.** `GET /v1/spaces/{space}/airlocks/{airlock}/conversations/stats`, for the admin and the space's
  developers: how many conversations, people and exchanges, and the oldest. The AIsolate UI shows them on the
  airlock's page, beside the setting.
- **The audit trail is untouched.** Removing a conversation never removes an audit line.
- **Backups.** A removed row can survive in a database backup, sealed, beside its wrapped key. How long backups
  live is the operator's decision, and the documentation says so.

## 12. Without a backend

A headless install and a local run have no backend. When the airlock keeps conversations, the pod then holds them in
its own process memory behind the same interface: at most 1,000 conversations of 20 questions, the idlest evicted
first, unsealed, and gone at restart. The history endpoints answer 404. The documentation says so. This replaces
what the templates did themselves.

## 13. Failures

| Failure | Behaviour |
|---|---|
| The backend or the key service is unavailable at the open | The exchange goes on with an empty conversation, as with a failing handler today. Counted. |
| The backend refuses the person's token | The same. Logged, without the token. |
| The append fails | Three attempts, then the exchange is missing from the conversation. The answer already went out. Counted. |
| A stored text does not open | Skipped in recall; `unreadable` in history. Counted. |
| The conversation was deleted while an exchange ran | The append creates it again, with that exchange alone. |
| Two exchanges at once in one conversation | Both are stored, in the order the backend receives them. |
| The backend is down for a history request | 503. |
| The master key is lost | Conversations are unrecoverable and age out. People start fresh. |

Memory is not fail-closed, unlike the audit trail. The audit line is the record; memory is a convenience.

## 14. Security properties and residual risks

- **Sealed at rest, per person.** The database holds no readable text and no usable key.
- **The backend can open anyone's conversations.** That is the decision: memory must open without approval. With the
  `secret` provider, a cluster administrator who reads both the Secret and the database opens everything. With KMS,
  every unwrap is in the customer's own log, with the subject.
- **A stolen token reads that person's history.** Today a stolen token only asks new questions. With history it also
  reads the past, in the airlocks that keep conversations, for the token's lifetime.
- **The developer's code shares the pod.** The pod holds the tokens of the people asking, so hostile code there
  could fetch their conversations in that airlock. It already sees every question and answer the pod serves. A
  token of a person the airlock no longer admits also reaches the pod before admission refuses it.
- **Old answers stay visible to their owner.** A person still admitted to an airlock reads answers given before
  their rights to some data changed. Retention bounds it, and an admin can erase.
- **Recalled questions are the person's own words.** They can name people and values the person typed. They never
  hold data from a source.
- **Unsealed between pod and backend.** The text is protected there by the network policies, not by sealing.
- **Readable facts.** Who uses which airlock, how often and when stays readable in the database.
- **Spans and metrics** carry counts only: no text and no conversation id.

## 15. Changes to the audit text sealing design

That design's text carries these changes already.

1. Its key directory, first named `audit_person_keys`, is `person_keys` with a `purpose` (section 6.2), and its key
   service takes the purpose (section 6.3). The `secret` provider's additional authenticated data names the purpose.
2. Its statement that conversation memory would reuse the per-person key is gone: memory has a key of its own.
3. The audit line gains `conversation`, readable: the id the request named, absent when it named none. An
   investigator can group a person's lines by conversation.
4. Its install guide shows a KMS key policy that separates the two purposes.
5. Its first implementation plan gave its key directory and `secret` key service to a plan both designs share
   (section 20).

## 16. Testing

- **Sealing.** Round trip; text moved to another conversation, position, part or person fails to open.
- **Keys.** A memory key is created once under concurrent first opens. The key service's contract test covers both
  purposes for both providers; a key wrapped for one purpose does not unwrap for the other.
- **The backend's checks.** A wrong ingest token; an invalid, expired or foreign person's token; a token without
  `sub`; another person's conversation id. None returns text. The token conformance cases pass.
- **The ticket.** Works once; fails after its expiry, for another version's ingest token, and when altered.
- **Both airlocks.** With and without an id; an invalid id is 400; `keep` off; the in-process store without a
  backend. Conformance cases pin the request, the pod's calls and what a handler sees, for Java and Python alike.
- **History.** A person lists, reads and deletes only their own; a person no longer admitted is refused; no handler
  runs; the bounds and the answer size limit.
- **Retention and erasure.** Idle removal; `keep` turned off; the admin's erasure and its record; the reset.
- **Conformance.** With `keep` on, a known question and a known answer are never in clear in the conversation
  tables. With `keep` off, the tables stay empty.
- **End to end.** The second question of a conversation recalls the first; another conversation does not; another
  person does not; memory survives a pod restart.

## 17. Settings

| Setting | Default | Meaning |
|---|---|---|
| `spec.conversations.keep` (Airlock) | false | The airlock keeps conversations |
| `spec.conversations.retentionDays` (Airlock) | the install's | Idle days before removal |
| `platform.conversations.retentionDays` | 30 | The default for an airlock that names none |
| `platform.conversations.maxRetentionDays` | 90 | The cap on any airlock's retention |
| `platform.conversations.maxExchanges` | 200 | Exchanges kept per conversation |
| `platform.conversations.maxPerPerson` | 500 | Conversations kept per person per airlock |
| `platform.conversations.maxAnswerBytes` | 262144 | The largest answer document kept |

The pod gets the backend's conversation endpoint from the controller, as it gets the audit ingest, and uses the
version's existing ingest token. The backend gets the application users' issuer.

The Helm chart lives in its own repository and needs the matching values, the `conversations` field in the
`airlocks` resource definition, the backend's new egress and its new setting.

## 18. Documentation to update

`docs/api.md` (the chat request, the history endpoints, discovery, the ingest port), `docs/security.md` (the ingest
port, the network policies, identity, the residual risks), `docs/concepts.md` (the conversation, the airlock's
setting), `docs/documents.md`, `docs/develop.md` (handlers), `docs/configuration.md`, `docs/install.md`,
`docs/observability.md`, `docs/audit.md` (the `conversation` field), `docs/integrate.md` (callers that name no
conversation), `docs/python-artifact.md`, the templates' READMEs, the SDK's own documentation comments, the
vocabulary in `CONTRIBUTING.md` (**conversation**), and the release notes.

## 19. Not in this design

- Sharing, publishing, exporting, renaming or searching conversations.
- Summaries, or any note a handler writes into a conversation.
- Memory across a person's conversations, or across airlocks.
- A record of who read their history and when.
- Rotating a memory key.
- An erasure action in the AIsolate UI; the admin uses the API.
- History in a headless install.

## 20. Implementation plans

This design and the audit text sealing design are built as seven plans. Plans D and E are this design's.

| Plan | Contains | Needs |
|---|---|---|
| A. Person keys | `person_keys`, the key service interface with its contract test, and the `secret` provider, for both purposes | Nothing |
| B. Audit sealing | The sealed line in both airlocks with shared vectors, the key endpoint, the table changes, the API and UI showing the readable part | A |
| C. Audit openings | Requests, approval, the record and its chain, the Openings page, exports within an opening | B |
| D. Conversation memory | The conversation id, the airlock's setting, the SDK, both airlocks, the open and append endpoints, the backend's check of a person's token, the store, the bounds, retention, erasure, the in-process store, the templates, the `conversation` field of the audit line, the documentation | A |
| E. Conversation history | The stored answer, the person's endpoints, discovery, the counts, the sample chat, the documentation | D |
| F. AWS KMS | The second key service for both purposes, its egress and credentials, the key policy and the grant pattern in the install guide | A |
| G. Audit, the rest | The development install and its notice, developers' requests, the "same data" inputs in both MCP servers, conformance and end-to-end tests, the documentation | C |

After plan A, three lines can proceed side by side: B, C and G; D and E; and F. They meet in the airlocks' exchange
code, the ingest port and the documentation, so each line rebases when another merges.
