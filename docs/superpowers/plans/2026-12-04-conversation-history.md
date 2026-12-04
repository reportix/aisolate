# Conversation History Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A person lists, reads and deletes their own conversations with an airlock that keeps them, from any client,
through endpoints beside the chat endpoint; each exchange's answer document is kept sealed beside its question; a
person the airlock no longer admits is refused; discovery says which airlocks keep conversations; operators see
counts and never text; the sample chat reads its chats from the airlock.

**Architecture:** The pod sends the exchange's JSON answer document with the append, and the backend seals it with
the question under the person's memory key. A history request reaches the version's pod at
`…/versions/{version}/conversations[/{id}]`; AIsolate's own code admits it as it admits a question, then forwards it
to the backend's ingest port with the version's ingest token and the person's token. The backend checks both, as for
an open, serves the rows of that `sub` in that airlock alone, opens their text, and the pod relays the answer as it
came. No handler runs and no audit line is written for these requests.

**Tech Stack:** Java 25, Spring Boot (JDBC, Spring Security's resource server, Micrometer observation), PostgreSQL 18
through Testcontainers, JUnit 5, AssertJ, ArchUnit; Python 3 with Starlette, httpx2, pytest and uv; Next.js and
vitest for the AIsolate UI and the sample chat; Helm for the chart. No new dependency in any module.

**Spec:** `docs/superpowers/specs/2026-12-02-conversations-design.md`, sections 5.3, 7.1 (`answer`), 7.2, 7.3
(`maxAnswerBytes`), 8.3 (the answer), 8.4, 10, 11 (counts), 12 (history's 404), 13, 14, 16 and 17. This is plan E of
its section 20. Plans A (`docs/superpowers/plans/2026-12-02-person-keys.md`) and D
(`docs/superpowers/plans/2026-12-03-conversation-memory.md`, whose contracts C1 to C7 this plan extends) are merged
and this plan builds on them, as does plan L's draft admission (`docs/build.md`).

## Global Constraints

- **The person's own.** The person is the token's `sub`. No parameter names another person. The backend serves only
  the rows of that `sub` in that airlock.
- **Admission applies.** A history request is admitted by the airlock's roles, callers and clients, and on a draft by
  its testers, exactly as a question is. A person the airlock no longer admits reads and deletes nothing.
- **No handler runs** for a history request, and history is never passed to a handler. Questions are recalled, never
  answers.
- **Operators see none of it.** No endpoint of the backend's API port returns conversation text; the counts are
  numbers alone.
- **The stored answer:** the exchange's JSON answer document, the one a caller asking for JSON receives, byte for
  byte as the pod wrote it, sealed with AES-256-GCM under the memory key at the exchange's position with `<part>`
  `answer` in the additional authenticated data of C5 (plan D's Global Constraints).
- **Bounds:** `maxAnswerBytes` 262,144 (an answer document larger than that is not kept; the question is);
  `limit` default 50, at most 100; `title` the first 80 characters of the oldest kept question.
- **`Cache-Control: no-store`** on every answer of the history endpoints, in both runtimes, refusals included.
- **Counts only:** no span, metric or log line carries a question, an answer, a conversation id, a token or a key.
  A history request's path holds the conversation id: no span or log line may carry that path.
- **Two runtimes:** the Java and the Python airlock behave identically. The append's answer and every behaviour of
  the history endpoints are cases under `conformance/cases/conversations/`, and both runners pass. Discovery is served
  by the Java image alone (the controller's discovery pods), so its field has no Python counterpart.
- **Repository conventions** (`CONTRIBUTING.md`): tests named `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert` (Python: `test_given_…_when_…_then_…`); one parameterized test for the same
  logic over several inputs; comments say why; Conventional Commits, each signed off (`git commit -s`); a security
  property gets a test that fails when it breaks; a change to behaviour updates its page in `docs/` in this merge
  request; the merge request bumps `version=` in `gradle.properties`.
- **Vocabulary:** airlock, version, space, exchange, conversation, AIsolate UI. Never "application", "app" or "turn".
  In prose a person's token is "a person's token".
- **No names.** Nothing written here, in code, tests, commits or merge requests names a customer, its people or a
  product AIsolate was compared with.
- **Other lines change the same files** (the ingest port, the airlocks' exchange code, the documentation): rebase on
  `origin/main` before the merge request, and take the next free version when another merge request got there first.

## Review Focus

What the spec implies and a person will meet, most likely first. Each has its test in the task named.

1. **The conversation id in the history path reaching a span or a log line.** Spring's server observation writes the
   request URI into `http.url`, and the 403 log line of `GlobalExceptionHandler` prints `getRequestURI()`; both
   would carry the id. Expected: the server span names the route, never the path, and the refusal's log line names the
   airlock. Tests in Task 6 (`givenAHistoryRequest_whenTraced_thenNoSpanCarriesTheId`,
   `…givenARefusedHistoryRequest_whenLogged_thenTheLineNamesNoId`) and Task 7.
2. **An answer document larger than the backend keeps** (a long answer with many tables). Expected: the question is
   stored and the answer is `null` in history; the append is never refused for its size. The pod sends `null` above
   the open's `max_answer_bytes`, and the backend checks again. Tests in Tasks 1, 5 and 7.
3. **A memory key replaced since the conversations were written** (the master key was replaced). Expected: the list
   answers 200 with `title` `null`; a read answers 200 with each exchange `unreadable`; nothing answers 500. Test in
   Task 2.
4. **The sample chat deleting from another origin.** The Python airlock's CORS allows no `DELETE` today. Expected:
   the browser's preflight for `DELETE` succeeds on both runtimes. Tests in Tasks 6 and 7.
5. **Paging while the person keeps asking.** A conversation that gets an exchange between two pages moves to the
   top. Expected: pages never repeat a conversation that did not move, and never skip one that did not move. Test in
   Task 2.

## Decisions this plan takes

The design calls its names, limits and parameters open to review. These are kept: the four person's endpoints and
their statuses, `limit` (50, at most 100) and `cursor`, `title` and its 80 characters, `exchanges`, `unreadable`,
`Cache-Control: no-store`, discovery's `conversations`, the counts' path, `maxAnswerBytes` and its 262,144, the
backend's four ingest paths. The code gives no reason to change any. Where the design is silent, or the code
decides, this plan decides:

1. **The backend's history paths carry `?version=<v>`.** The ingest token is a version's
   (`AuditIngestToken.matches(key, token, space, airlock, version)`), and section 8.4 asks for the check of section
   8.1, which needs the version. The design's paths are kept; the parameter is added.
2. **A history request writes no audit line**, asks for no audit key and does not wait on the audit buffer. Its
   admission is the question's check (`Principal.admissionFailure` with the roles, callers, clients and a draft's
   testers) and its 404 and 403. The audit line records exchanges, and section 19 leaves a record of who read their
   history out. **This is the decision a person could read otherwise** ("exactly as it admits a question"); the
   documentation says it.
3. **The pod relays the backend's 200 body byte for byte** and its 204; every other answer is the pod's own problem
   document by H6. So both runtimes return the same bytes, and the backend's own paths never reach a client.
4. **The answer travels as a JSON string** holding the document, in the append's `answer`. The plain value sealed is
   that string's UTF-8: a JSON object inside the body would be read and written again by the backend, and no longer
   byte for byte. History embeds it unchanged (`@JsonRawValue`), after checking it is a JSON object.
5. **The open's answer carries `max_answer_bytes`** (H2). A pod sends `"answer": null` for a document above it, so the
   question is always kept and the append's body stays bounded; the backend checks the size again, since the
   developer's code shares the pod. The append reads at most 1 MiB plus twice `maxAnswerBytes` (a JSON string at most
   doubles a compact JSON document).
6. **`maxAnswerBytes` is between 1 and 16,777,216;** another value stops the backend at start, naming its variable.
   Above that, the append's bound would let one request hold tens of megabytes.
7. **An `answer` that is not null and not a string holding a JSON object is refused**, 400 `answer`, as every other
   field of C4 is.
8. **History's documents keep every key, `null` when it has nothing:** an exchange always has `unreadable`, and
   `question` and `answer` are `null` when it is unreadable; `answer` is `null` too when it was not kept. An
   exchange is unreadable when its question or its answer does not open. `title` is `null` when the oldest kept
   question does not open. Each page has `next_cursor`, `null` on the last.
9. **Cursors:** the list's is the base64url, without padding, of `<last_exchange_at in epoch microseconds>.<id>`,
   the list ordered by `last_exchange_at` descending, then the id descending under `COLLATE "C"`; a read's is the
   last position returned, in decimal. Each is opaque to clients.
10. **A malformed request:** `limit` outside 1–100 or a malformed `cursor` is 400 naming it, at the pod and at the
    backend; an id in the path that is neither `default` nor a conversation id is 404 at the pod (the person has no
    conversation by that id) and 400 `id` at the backend, which no pod sends.
11. **The counts' `oldest`** is when the conversation idle the longest last had an exchange: the one retention removes
    first. The answer adds `retention_days`, the days in force (`retentionInForce`), which the airlock's form leaves
    empty when the install's apply.
12. **`aisolate.conversations.unreadable`** counts each text that does not open, in recall and in history (a title,
    an exchange); its description says so.
13. **Discovery's `conversations` is the airlock's `keep`**, whether or not the install has a backend. A headless
    install answers history 404 (section 12), and the sample chat then keeps that airlock's chats in the browser,
    still naming each, so the pod's own memory recalls.
14. **No new counter.** One WARN line for each history request answered 503:
    `conversation history not served for <space>/<airlock>: <the backend's status, or the exception's class>`.
15. **The history wait:** one attempt, two seconds to connect, ten seconds for the whole answer, body included; the
    body is read whole before it is relayed.
16. **History in the pods is the conversation client's** (`BackendConversations`, Java and Python): it stays the one
    class beside the MCP client that hands the person's token anywhere, and the architecture rule is unchanged.
17. **A history request's own refusals** are the chat's: `ForbiddenException`, `AirlockNotFoundException`; the 403
    log line names the airlock and the route, never the path.
18. **No migration.** `conversation_exchanges.answer` exists since plan D.
19. **The chart gains one value,** `platform.conversations.maxAnswerBytes`; no resource definition and no network
    policy changes: the pods already reach the backend's ingest port.
20. **No release notes file**, as in plan D: the next release's notes name this.

## Contracts

Named once here; the tasks refer to them as H1 to H7. C1 to C7 are plan D's.

**H1. Discovery.** Each airlock of `GET /v1/airlocks` gains `"conversations"` after `description`: `true` when its
`spec.conversations.keep` is true, else `false`. `DiscoveredAirlock` (the discovery ConfigMap's JSON) gains it at the
same place; a document without it reads `false`.

**H2. The open's answer** (C2) gains `"max_answer_bytes": 262144` after `ticket`: the backend's `maxAnswerBytes`. A
pod treats an answer without it, or with anything but a whole number from 0 to 2147483647, as not C2's: an empty
conversation and no append, as `open-no-ticket`.

**H3. The append** (C4) gains `"answer"` after `question`: the exchange's answer document as text, or `null` when its
UTF-8 is longer than the open's `max_answer_bytes`.

```json
{"ticket": "<C3>", "at": "2026-12-03T10:15:30.123Z", "trace_id": "0af7651916cd43dd8448eb211c80319c",
 "question": "And last year?", "answer": "{\"answer\":\"Two months.\",\"dont_know\":false,…}"}
```

C4's check 4 gains, after `trace_id`: `answer` is absent, `null`, or a string of well-formed UTF-16 whose text is a
JSON object, else 400 `answer`. An answer longer than `maxAnswerBytes` bytes of UTF-8 is stored as `NULL`, with its
question. The append reads at most `1 MiB + 2 × maxAnswerBytes` bytes of body.

**H4. The person's endpoints**, on the version's pod, beside the chat endpoint. `<v>` is
`/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}`.

| Request | Does | Success |
|---|---|---|
| `GET <v>/conversations?limit=&cursor=` | The person's conversations in this airlock, newest first | 200, the list of H5 |
| `GET <v>/conversations/{id}?limit=&cursor=` | Its exchanges, oldest first | 200, the read of H5 |
| `DELETE <v>/conversations/{id}` | Removes it | 204 |
| `DELETE <v>/conversations` | Removes all of the person's conversations in this airlock | 204 |

In this order; the first that fails answers:

| # | Check | Status, `detail` |
|---|---|---|
| 1 | A valid token | 401 |
| 2 | `limit` absent or `[1-9][0-9]{0,2}` and at most 100; `cursor` absent or `[A-Za-z0-9_-]{1,200}` | 400 `limit`, `cursor` |
| 3 | The version is this pod's, in that space | 404 |
| 4 | Admission: the roles, callers and clients, and a draft's testers | 403 |
| 5 | The pod's document keeps conversations, and the pod has `AISOLATE_CONVERSATIONS_URL` | 404 |
| 6 | For the two requests that name one: the id is `default` or matches `[A-Za-z0-9_-]{8,64}` | 404 |
| 7 | The backend's answer (H6) | H6 |

Every answer, refusals included, carries `Cache-Control` with the directive `no-store`.

**H5. The backend's history**, on the ingest port, with the version's ingest token as `Authorization: Bearer` and the
person's token as `AIsolate-User-Token`; no body.

`GET /v1/conversations/{space}/{airlock}?version=v1[&limit=][&cursor=]`,
`GET /v1/conversations/{space}/{airlock}/{id}?version=v1[&limit=][&cursor=]`,
`DELETE /v1/conversations/{space}/{airlock}/{id}?version=v1` and `DELETE /v1/conversations/{space}/{airlock}?version=v1`.
The pod sends the query's keys in this order, each only when given but `version`.

| # | Check | Status, `detail` |
|---|---|---|
| 1 | A bearer token is there | 401 `an ingest token is required` |
| 2 | `version` a name; `limit` and `cursor` as in H4, and the cursor decodes to its form (decision 9); the path's id `default` or a conversation id | 400 `version`, `limit`, `cursor`, `id` |
| 3 | The ingest token is that version's | 403 `forbidden` |
| 4 | The airlock is in that space and keeps conversations | 409 `the airlock keeps no conversations` |
| 5 | The person's token (plan D's `UserTokens`) | 401 `user token refused`; 503 `identity provider unavailable` |
| 6 | Read or delete one: the person has a conversation by that id in that airlock | 404 `no such conversation` |
| 7 | List or read, when the page holds text to open: the person's memory key | 503 `key service unavailable` |

The list, newest first:

```json
{"conversations": [
   {"id": "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10", "title": "What is my notice period?",
    "created_at": "2026-12-03T10:15:31.002Z", "last_exchange_at": "2026-12-03T10:16:05.441Z", "exchanges": 2}],
 "next_cursor": null}
```

The read, oldest first; `answer` is the stored document itself, embedded:

```json
{"id": "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10",
 "exchanges": [
   {"position": 1, "at": "2026-12-03T10:15:30.123Z", "version": "v1", "trace_id": "0af7651916cd43dd8448eb211c80319c",
    "unreadable": false, "question": "What is my notice period?", "answer": {"answer": "Three months.", "dont_know": false}},
   {"position": 2, "at": "2026-12-03T10:16:02Z", "version": "v2", "trace_id": null,
    "unreadable": true, "question": null, "answer": null}],
 "next_cursor": null}
```

Delete one: 204, or 404 when there is none. Delete all: 204, whether there were any or not; it writes no
`conversation_events` row, which records an admin's erasures alone. Every answer carries `Cache-Control: no-store`.

**H6. What the pod relays.**

| The backend answers | The pod answers |
|---|---|
| 200 | 200, the body as it came, `Content-Type: application/json` |
| 204 | 204 |
| 400 | 400 `cursor` |
| 401 | 401 |
| 404, 409 | 404 |
| anything else; nothing within the wait; nothing at all | 503, and the WARN line of decision 14 |

**H7. The counts**, on the API port: `GET /v1/spaces/{spaceId}/airlocks/{airlockId}/conversations/stats`, for the
admin and the space's developers (`Access.DEVELOPER`); 404 for an airlock not in that space.

```json
{"retention_days": 30, "conversations": 12, "people": 4, "exchanges": 230, "oldest": "2026-11-20T08:12:44.120Z"}
```

`oldest` is `null` when there is no conversation. Readable facts alone: nothing is opened.

## File structure

| Where | Files | Responsibility |
|---|---|---|
| `libs/config` | `DiscoveredAirlock.java` | H1 in the discovery document |
| `apps/controller` | `src/test/resources/expected/discovery.yaml` | The golden of H1 |
| `apps/backend`, `infrastructure/conversation` | `ConversationProperties.java` | `maxAnswerBytes` |
| `apps/backend`, `domain/conversation` | `ConversationAccess.java` (new: the checks open, append and history share), `ConversationService.java`, `ConversationHistoryService.java` (new), `ConversationRepository.java` | The answer kept; history; the counts' query |
| `apps/backend`, `application` | `ConversationIngestController.java`, `ConversationController.java` | H5 on the ingest port; H7 on the API port |
| `apps/backend`, `infrastructure/audit` | `AuditIngestPort.java` | The port's filter admits H5 |
| `apps/airlock`, `domain` | `airlock/AirlockAdmissionService.java`, `airlock/AirlockSummaryDTO.java`, `chat/OpenConversation.java`, `chat/AgentLoopService.java` | History's admission; H1; the answer recorded |
| `apps/airlock`, `infrastructure` | `conversation/BackendConversations.java`, `conversation/InProcessConversations.java`, `conversation/ConversationsFactory.java`, `config/RouteOnlyObservationConvention.java` (new), `handler/GlobalExceptionHandler.java` | H3, H5, H6; spans name the route |
| `apps/airlock`, `application` | `ConversationHistoryController.java` (new) | H4 |
| `apps/airlock-python/src/aisolate_airlock` | `conversations.py`, `app.py`, `exchange.py` | The same in Python |
| `conformance/cases/conversations` | `pod.json`, `history.json` (new); `conformance/README.md` | What both runtimes must do |
| `apps/frontend/src` | `lib/types.ts`, `lib/api.ts`, `components/ConversationCounts.tsx` (new), the airlock's Overview `page.tsx` | H7 on the airlock's page |
| `apps/chat/src` | `lib/api.ts`, `lib/history.ts` (new), `lib/chats.ts`, `components/Sidebar.tsx`, `app/page.tsx` | The sample chat reads from the airlock |
| `docs/`, `apps/chat/README.md`, `CONTRIBUTING.md` | the pages of Task 10 | The documentation |
| `scripts/` | `e2e-conversations.sh` | The end-to-end path, with history |

---

### Task 1: The backend keeps the answer

**Touches a guarantee:** yes, cryptography and what is stored in clear. **Implementer:** Opus 5.5.

**Files:**
- Modify: `apps/backend/…/infrastructure/conversation/ConversationProperties.java`,
  `apps/backend/src/main/resources/application.properties`
- Modify: `apps/backend/…/domain/conversation/ConversationService.java`, `ConversationRepository.java`
- Modify: `apps/backend/…/application/ConversationIngestController.java`
- Test: `infrastructure/conversation/ConversationPropertiesTest.java`,
  `domain/conversation/ConversationRepositoryIntegrationTest.java`, `application/ConversationIngestIntegrationTest.java`,
  `application/ConversationBoundsIntegrationTest.java`

**Interfaces:**
- Consumes: `ConversationSeal.seal(key, address, Part.ANSWER, plain)` and `ConversationSeal.Address`; H2, H3
- Produces:

```java
// ConversationProperties gains, after maxPerPerson:
@DefaultValue("262144") int maxAnswerBytes   // 1 to 16,777,216, else the start fails naming AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES

// ConversationService
public record Opened(String conversation, List<Question> questions, String ticket,
    @JsonProperty("max_answer_bytes") int maxAnswerBytes) {}
public record AppendRequest(String ticket, Instant at, String traceId, String question, String answer) {}  // answer null: none, or not kept
/** The most of an append's body read: MAX_BODY_BYTES plus twice maxAnswerBytes. */
public int appendBodyLimit();

// ConversationRepository.insert gains its last parameter, null when no answer is kept
public void insert(Slot slot, Instant at, String version, String traceId, String ticketId,
    byte[] sealedQuestion, byte[] sealedAnswer);
```

  `aisolate.conversations.max-answer-bytes=${AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES:262144}` beside the other four,
  with its comment.

- [ ] **Step 1: Write the failing tests.** `ANSWER` is the document
  `{"answer":"Three months. QWRT-5519","dont_know":false}` as text.

| Test | Asserts |
|---|---|
| `ConversationPropertiesTest.givenAValueBelowOne_whenBound_thenRefusedByItsVariable` (as it stands, one row more) | `maxAnswerBytes` 0 names `AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES` |
| `…givenAnAnswerLimitAboveSixteenMebibytes_whenBound_thenRefused` | 16,777,217 refused naming the variable; 16,777,216 taken |
| `ConversationRepositoryIntegrationTest.givenAnExchangeWithAnAnswer_whenInserted_thenBothColumnsHoldWhatWasGiven` | and `answer` is `NULL` when given null |
| `ConversationIngestIntegrationTest.givenAnOpen_whenAnswered_thenItCarriesTheAnswerLimit` | `max_answer_bytes` is 262144 and comes after `ticket` |
| `…givenAnAppendWithAnAnswer_whenStored_thenTheAnswerOpensAtItsPositionAsSent` | the row's `answer` opens with the memory key at `Part.ANSWER` and the slot's position to `ANSWER`'s UTF-8, byte for byte; it does not open as `Part.QUESTION`, nor at another position |
| `…givenAnAppendWithoutAnAnswer_whenStored_thenTheAnswerIsNull` | absent, and `null`: 201, `answer` `NULL` |
| `ConversationBoundsIntegrationTest.givenAnAnswerOfTheLimit_whenStored_thenKept` and `…givenAnAnswerOneByteOverTheLimit_whenStored_thenTheQuestionAloneIsKept` | with `max-answer-bytes=64`: 64 bytes of UTF-8 kept; 65 bytes (a two-byte character making the difference) 201 with `answer` `NULL` and the question stored |
| `…givenAnAppendThatFails_whenAnswered_thenItsStatusAndNothingStored` (as it stands, rows more) | `answer` a number, an object, a list, `"not json"`, `"[1,2]"`, a string holding a lone surrogate: each 400 `answer` |
| `…givenABodyOfTheAppendLimit_whenSent_thenRead` | with `max-answer-bytes=64`, a body of `1 MiB + 128` bytes (padding in an ignored key) is read; one byte more is 400 `larger than 1048704 bytes`; the open's refusal stays `larger than 1 MiB` |
| `…givenAKnownQuestion_whenStored_thenNoTableHoldsItInClear` (as it stands) | `QWRT-5519` and `Three months` join the markers no row and no `bytea` column holds |

- [ ] **Step 2: Run them to see them fail**

Run: `./gradlew :apps:backend:test --tests '*ConversationPropertiesTest' --tests '*ConversationRepositoryIntegrationTest' --tests '*ConversationIngestIntegrationTest' --tests '*ConversationBoundsIntegrationTest'`
Expected: FAIL to compile.

- [ ] **Step 3: Implement.** The open answers `bounds.maxAnswerBytes()`. The append's check 4 reads `answer` after
  `trace_id` (decision 7): parse its text with the strict `JSON` mapper the service already has, refuse anything but
  an object. In `store`, the answer is sealed in the same transaction at the slot's position when its UTF-8 is at
  most `maxAnswerBytes`, else `null` is inserted. The controller reads the append's body with
  `readNBytes(conversations.appendBodyLimit() + 1)`, the open's as before, and the size refusal's detail names the
  limit it read. Nothing logs or throws the answer.

- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.

- [ ] **Step 5: Commit**

```bash
git add apps/backend
git commit -s -m "feat(backend): an exchange's answer document is kept, sealed beside its question"
```

### Task 2: The backend's history on the ingest port

**After:** Task 1

**Touches a guarantee:** yes: authorization (only that person's rows, only in that airlock), and what leaves the
backend in clear. **Implementer:** Opus 5.5.

**Files:**
- Create: `apps/backend/…/domain/conversation/ConversationAccess.java`, `ConversationHistoryService.java`
- Modify: `apps/backend/…/domain/conversation/ConversationService.java` (its checks move to `ConversationAccess`),
  `ConversationRepository.java`
- Modify: `apps/backend/…/application/ConversationIngestController.java`,
  `apps/backend/…/infrastructure/audit/AuditIngestPort.java` (the filter, the class comment)
- Test: `application/ConversationHistoryIntegrationTest.java` (new), `application/ConversationIngestIntegrationTest.java`
  (as it stands: the move changes nothing), `application/AuditIntegrationTest.java` (the port's 404 rows)

**Interfaces:**
- Consumes: `ConversationRepository`, `ConversationSeal`, `MemoryKeys.of`, `UserTokens.subject`,
  `AuditIngestToken.matches` (plan D); the stored answer (Task 1); H5
- Produces:

```java
/** The checks C2, C4 and H5 share, in their contracts' order. Package-private. */
@Component
class ConversationAccess {
  void requireIngestToken(String ingestToken);                                         // 401
  void requireVersionsToken(String ingestToken, String space, String airlock, String version);   // 403
  Airlock keeping(String space, String airlock);                                       // 409
  String subject(String userToken, Airlock airlock);                                   // 401, 503
  MemoryKeys.InUse memoryKey(String subject, Airlock airlock);                         // 503; never in a transaction
}

// ConversationRepository
public record Listed(String conversationId, Instant createdAt, Instant lastExchangeAt, int exchanges,
    long oldestPosition, byte[] oldestQuestion) {}
public record SealedExchange(long position, Instant at, String version, String traceId,
    byte[] question, byte[] answer) {}
/** Newest first; after (lastExchangeAt, conversationId) when both are given; at most limit. */
public List<Listed> list(String space, String airlock, String subject, Instant afterAt, String afterId, int limit);
/** Oldest first, positions above `after`; empty when there is no such conversation. */
public Optional<List<SealedExchange>> exchanges(String space, String airlock, String subject,
    String conversationId, long after, int limit);
public Counts deleteOne(String space, String airlock, String subject, String conversationId);
// delete all: the existing erase(subject, space, airlock)

@Service
public class ConversationHistoryService {
  public static final int DEFAULT_LIMIT = 50;
  public static final int MAX_LIMIT = 100;
  public static final int TITLE_LENGTH = 80;            // code points

  public record Asked(String ingestToken, String userToken, String space, String airlock, String version) {}
  public record Summary(String id, String title, @JsonProperty("created_at") Instant createdAt,
      @JsonProperty("last_exchange_at") Instant lastExchangeAt, int exchanges) {}
  public record Listing(List<Summary> conversations, @JsonProperty("next_cursor") String nextCursor) {}
  public record Exchange(long position, Instant at, String version, @JsonProperty("trace_id") String traceId,
      boolean unreadable, String question, @JsonRawValue String answer) {}
  public record Read(String id, List<Exchange> exchanges, @JsonProperty("next_cursor") String nextCursor) {}

  public Listing list(Asked asked, String limit, String cursor);
  public Read read(Asked asked, String id, String limit, String cursor);
  public void delete(Asked asked, String id);
  public void deleteAll(Asked asked);
}
```

  Each record that holds a title, a question, an answer or an id prints none of them in `toString`, as plan D's
  records do. The controller maps the four requests of H5 with `version`, `limit` and `cursor` as optional `String`
  request parameters (so the service judges them, in H5's order) and answers with `Cache-Control: no-store`.

- [ ] **Step 1: Write `ConversationHistoryIntegrationTest`**, set up as `ConversationIngestIntegrationTest` is: a
  space, two airlocks that keep conversations and one that keeps none, each with `v1` and `v2`; eric and ivy;
  exchanges stored through the open and the append of the ingest port, each with an answer document holding a marker.
  `get(person, airlock, path, query)` and `delete(…)` send the version's ingest token and the person's token.

| Test | Asserts |
|---|---|
| `givenTwoConversations_whenListed_thenNewestFirstWithTitleTimesAndCounts` | the second's `last_exchange_at` is later: it comes first; `title` is its oldest kept question, cut to 80 code points (a 90-character question with a character outside the BMP at 79); `exchanges` counts its rows; `next_cursor` `null` |
| `givenAConversation_whenRead_thenItsExchangesOldestFirstWithTheirAnswers` | `position`, `at`, `version`, `trace_id`, `unreadable` `false`, `question`, and `answer` equal to the stored document, byte for byte in the body |
| `givenAnExchangeWhoseAnswerWasNotKept_whenRead_thenItsAnswerIsNull` | `unreadable` `false`, `question` there, `answer` `null` |
| `givenNoConversationNamed_whenListed_thenUnderDefault` | listed as `default`; `GET …/default` reads it; `DELETE …/default` removes it |
| `givenAnotherPersonsConversation_whenListedReadOrDeleted_thenNoneOfIt` | ivy's list lacks eric's ids; ivy reading eric's id is 404 and the body lacks eric's markers; ivy deleting it is 404 and eric's rows stay; ivy's delete-all leaves eric's |
| `givenAnotherAirlocksConversation_whenListedOrRead_thenNoneOfIt` | the same id in the second airlock is another conversation; each airlock lists its own |
| `givenAnyVersionsToken_whenListed_thenTheSameConversations` | `v1`'s and `v2`'s tokens, each with its `version`, list the same; exchanges record the version that answered |
| `givenThreePagesOfConversations_whenPaged_thenEachOnceInOrder` | 5 conversations, `limit=2`: three pages, every id once, `next_cursor` `null` on the last |
| `givenAConversationThatMovesBetweenPages_whenPaged_thenNoOtherIsRepeatedOrSkipped` | after page one, an append to the last of page three; pages two and three hold every id that did not move, once |
| `givenManyExchanges_whenReadInPages_thenOldestFirstAndEachOnce` | 7 exchanges, `limit=3`: positions 1–3, 4–6, 7 |
| `givenAMemoryKeyReplaced_whenListedAndRead_thenNullTitlesAndUnreadableExchanges` | the person's `memory` row wrapped under another master key, as plan D's replacement test makes it: 200 both; `title` `null`; each exchange `unreadable` `true` with `question` and `answer` `null`; `aisolate.conversations.unreadable` rose by one per text |
| `givenAnAnswerThatDoesNotOpen_whenRead_thenThatExchangeAloneIsUnreadable` | one row's `answer` with a byte flipped: that exchange `unreadable`, the others readable |
| `givenAConversation_whenDeleted_then204AndGone` | its exchanges go; a second delete is 404 |
| `givenConversations_whenAllAreDeleted_then204AndNoneLeftAndNoRecord` | the person's of that airlock go; another airlock's stay; `conversation_events` gains no row; with none left, 204 again |
| `givenAPersonWithoutConversations_whenListed_thenEmptyAndNoKeyMade` | `{"conversations":[],"next_cursor":null}`; no `person_keys` row for a person who never asked |
| `givenAHistoryRequestThatFails_whenAnswered_thenItsStatusAndNoText` | one parameterized test over H5's table: no `Authorization` 401; `version` absent 400 `version`; `limit` `0`, `101`, `abc`, `010` 400 `limit`; `cursor` `@@` and one that is base64url of no cursor's form 400 `cursor`; the id `short` 400 `id`; `v2`'s token for `version=v1` 403; another airlock's token 403; the airlock that keeps none 409; no `AIsolate-User-Token` 401; an operator's token 401; `not.a.token` 401; ivy reading an id only eric has 404. Each body lacks every stored marker |
| `givenTheKeyServiceIsDown_whenAPersonWithConversationsLists_then503` | and deleting still answers 204 |
| `givenKeepSwitchedOff_whenListed_then409` | |
| `givenAnyHistoryAnswer_whenRead_thenNoStore` | `Cache-Control: no-store` on 200, 204 and 404 |
| `givenTheApiPort_whenTheHistoryPathsAreAsked_then404` | the four requests with an admin's token |
| `AuditIntegrationTest`: the port's rows | `DELETE /v1/conversations?subject=…` on the ingest port stays 404; `GET /v1/conversations/open` on the ingest port 404 |

- [ ] **Step 2: Run them to see them fail**

Run: `./gradlew :apps:backend:test --tests '*ConversationHistoryIntegrationTest'`
Expected: FAIL to compile.

- [ ] **Step 3: Move the checks** into `ConversationAccess`; `ConversationService` uses it and its tests pass as
  they stand.

- [ ] **Step 4: Implement history.** The checks of H5 in their order. The list asks `limit + 1` rows to know whether
  a next page exists, orders as decision 9 says (`last_exchange_at DESC, conversation_id COLLATE "C" DESC`, the
  cursor's comparison under the same collation), and asks for the memory key only when the page holds a conversation;
  each title is the oldest kept question opened at its own position. The read opens each part at its position;
  an answer that opens is checked to be a JSON object before it is embedded, else the exchange is unreadable. The
  delete of one removes the conversation with its exchanges and answers 404 when it removed none.

- [ ] **Step 5: Wire the port.** The filter of `AuditIngestPort` admits, on the ingest port alone, `GET` and `DELETE`
  of a path matching `/v1/conversations/[^/]+/[^/]+(/[^/]+)?`, judged on the decoded path as the other five are; the
  API port answers 404 for them. The class comment names the history requests and says they take a person's token
  as the open does. The counter's description becomes "stored texts that did not open, in recall and in history".

- [ ] **Step 6: Run** `./gradlew :apps:backend:test` → PASS.

- [ ] **Step 7: Commit**

```bash
git add apps/backend
git commit -s -m "feat(backend): a pod reads and deletes a person's own conversations, on the ingest port"
```

### Task 3: The counts

**Touches a guarantee:** yes: who reads them, and that they hold no text. **Implementer:** Opus 5.5.

**Files:**
- Modify: `apps/backend/…/domain/conversation/ConversationRepository.java`,
  `apps/backend/…/application/ConversationController.java`
- Test: `application/ConversationStatsIntegrationTest.java` (new), `application/AccessIntegrationTest.java`

**Interfaces:**
- Consumes: `AirlockService.findAirlock(spaceId, airlockId)` (404 for an airlock not in the space),
  `ConversationProperties.retentionInForce`, `Airlock.conversations()`
- Produces:

```java
// ConversationRepository
public record Stats(int conversations, int people, long exchanges, Instant oldest) {}   // oldest null: none
public Stats stats(String space, String airlock);

// ConversationController, API port
public record ConversationStats(@JsonProperty("retention_days") int retentionDays, int conversations,
    int people, long exchanges, Instant oldest) {}
@GetMapping("/v1/spaces/{spaceId}/airlocks/{airlockId}/conversations/stats")
@PreAuthorize(Access.DEVELOPER)
public ConversationStats stats(@PathVariable String spaceId, @PathVariable String airlockId);
```

- [ ] **Step 1: Write the failing tests**

| Test | Asserts |
|---|---|
| `givenConversationsOfTwoPeople_whenCounted_thenTheirNumbersAndTheOldest` | 3 conversations, 2 people, the exchanges' total; `oldest` the smallest `last_exchange_at`; another airlock's rows not counted |
| `givenNoConversation_whenCounted_thenZerosAndNoOldest` | `oldest` `null` |
| `givenAnAirlockWithItsOwnDays_whenCounted_thenTheDaysInForce` | `null` → 30; 7 → 7; 365 → 90 |
| `givenAnAirlockOfAnotherSpace_whenCounted_then404` | |
| `givenCounts_whenAnswered_thenNoTextAndNoId` | the body lacks every stored marker, every conversation id and every subject |
| `AccessIntegrationTest`: the admin and the space's developer 200; another space's developer, a builder of the space, the auditor and the guest 403; without a token 401 | |
| `givenTheIngestPort_whenTheCountsAreAsked_then404` | |

- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*ConversationStatsIntegrationTest' --tests '*AccessIntegrationTest'` → FAIL.
- [ ] **Step 3: Implement** with one statement over `conversations` and `conversation_exchanges`.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat(backend): an airlock's conversation counts, for its developers and the admin"`.

### Task 4: Discovery's `conversations` *(mechanical: Sonnet 5.5)*

**Touches a guarantee:** no. **Implementer:** Sonnet 5.5.

**Files:**
- Modify: `libs/config/src/main/java/com/reportix/aisolate/config/DiscoveredAirlock.java`
- Modify: `apps/airlock/…/domain/airlock/AirlockSummaryDTO.java`, `AirlockAdmissionService.java`
- Modify: `apps/controller/src/test/resources/expected/discovery.yaml`
- Test: `libs/config/…/ConfigurationLoaderTest.java`, `apps/airlock/…/application/DiscoveryPodIntegrationTest.java`,
  `apps/airlock/…/infrastructure/config/DiscoveringAirlockCatalogTest.java`, the controller's `RendererTest`

**Interfaces:**
- Consumes: `AirlockDocument.keepsConversations()`
- Produces: `DiscoveredAirlock(id, space, name, description, boolean conversations, roles, callers, clients,
  versions)`; `AirlockSummaryDTO(id, space, name, description, boolean conversations, versions)`: H1.

- [ ] **Step 1: Write the failing tests:** `DiscoveredAirlock.of` gives `true` for an airlock whose document keeps
  conversations and `false` for one that says nothing; `fromJson` of a document without the key reads `false`; the
  discovery pod lists `"conversations": true` after `description` for an airlock that keeps them and `false` for one
  that does not; the controller's golden carries the key.
- [ ] **Step 2: Run** `./gradlew :libs:config:test :apps:airlock:test :apps:controller:test` → FAIL.
- [ ] **Step 3: Implement**; regenerate the controller's golden the way `RendererTest` says and read its diff (one
  key per airlock, nothing else).
- [ ] **Step 4: Run** the same → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat: discovery says which airlocks keep conversations"`.

### Task 5: The Java airlock records the answer

**Touches a guarantee:** yes: what leaves the pod for the backend, and the reference the Python runtime must match.
**Implementer:** Opus 5.5.

**Files:**
- Modify: `apps/airlock/…/domain/chat/OpenConversation.java`, `AgentLoopService.java`
- Modify: `apps/airlock/…/infrastructure/conversation/BackendConversations.java`, `InProcessConversations.java`
- Modify: `conformance/cases/conversations/pod.json`, `conformance/README.md`
- Test: `conformance/ConversationsPodConformanceTest.java`, `domain/chat/AgentLoopServiceTest.java`,
  `domain/chat/OpenConversationTest.java`, `application/ConversationChatIntegrationTest.java`,
  `support/ConversationBackendStub.java`

**Interfaces:**
- Consumes: H2, H3; `ChatAnswer.from(events, revision, traceId)`
- Produces:

```java
// OpenConversation: record gains the answer document, null when there is none to keep
void record(Instant at, String traceId, String question, String answer);
```

  `BackendConversations` reads `max_answer_bytes` (H2) and sends `answer` (H3). The pod's own memory ignores the
  answer: nothing reads it there.

- [ ] **Step 1: Change the cases.** In `pod.json`, every open answer whose status is 200 gains
  `"max_answer_bytes": 262144`; a `record` gains `"answer"`, a document as text; each expected append body gains it
  after `question`. New cases:

| Case | Given | Expect |
|---|---|---|
| `answer-at-the-limit` | the open answers `max_answer_bytes` 64; a record whose answer is 64 bytes of UTF-8 | the append carries it |
| `answer-over-the-limit` | the same, 65 bytes, a two-byte character making the difference | the append carries `"answer": null` and the question |
| `answer-limit-zero` | `max_answer_bytes` 0 | `"answer": null` |
| `record-without-answer` | a record whose `answer` is `null` | `"answer": null` |
| `open-no-answer-limit` | 200 without `max_answer_bytes` | empty view; a record sends nothing; `opens{result=unavailable}` |
| `open-answer-limit-not-whole` | `-1`, `1.5`, `"64"`, `2147483648` | the same, one case each |

  The `in_process` steps' records gain `answer` and expect what they expected.

- [ ] **Step 2: Write the failing tests**

| Test | Asserts |
|---|---|
| `ConversationsPodConformanceTest` | every case of `pod.json` |
| `AgentLoopServiceTest.givenAnAnsweredExchange_whenFinished_thenRecordedWithItsAnswerDocument` (it replaces `…thenRecordedOnceWithItsStartItsTraceAndItsQuestion`) | one call; `answer` is `ChatAnswer.from` of the exchange's events, written with the airlock's `JsonMapper` bean; for a stream as for JSON |
| `…givenAnIDontKnow_whenFinished_thenRecordedWithItsDocument` | `dont_know` `true` in it |
| `ConversationChatIntegrationTest.givenACallerAskingForJson_whenAnswered_thenTheStoredAnswerIsItsBodyByteForByte` | the stub's append `answer`, as UTF-8, equals the response body's bytes; with a non-ASCII answer from the scripted model |
| `…givenAStreamingCaller_whenAnswered_thenTheStoredAnswerIsTheDocumentAJsonCallerGets` | the same question asked once streaming, once as JSON, with the same scripted model: the two stored answers equal but for `trace_id` |

- [ ] **Step 3: Run** `./gradlew :apps:airlock:test --tests '*ConversationsPodConformanceTest' --tests '*AgentLoopServiceTest' --tests '*ConversationChatIntegrationTest'` → FAIL.
- [ ] **Step 4: Implement.** `answerUserMessage` keeps the events it hands the sink; in its `finally`, for
  `ANSWERED` and `DONT_KNOW`, the document is written inside `record`'s `try` with the `JsonMapper` bean Spring MVC
  writes the JSON answer with, and a document that cannot be written is recorded as `null`. `collectAnswer` is
  unchanged. `BackendConversations` compares the document's UTF-8 length with the open's limit; the stub of
  `ConversationBackendStub` answers `max_answer_bytes` and keeps each append's answer for the tests.
- [ ] **Step 5: Run** `./gradlew :apps:airlock:test` → PASS. `./gradlew pythonTest` fails on `pod.json` until
  Task 7: expected; both land in one merge request.
- [ ] **Step 6: Commit** `git commit -s -m "feat(airlock): an answered exchange is appended with its answer document"`.

### Task 6: The Java airlock's history endpoints

**After:** Task 5

**Touches a guarantee:** yes: admission for a second kind of request, the person's token to a second destination,
and what spans and logs carry. **Implementer:** Opus 5.5.

**Files:**
- Create: `apps/airlock/…/application/ConversationHistoryController.java`,
  `apps/airlock/…/infrastructure/config/RouteOnlyObservationConvention.java`
- Modify: `apps/airlock/…/domain/airlock/AirlockAdmissionService.java`,
  `apps/airlock/…/infrastructure/conversation/BackendConversations.java`, `ConversationsFactory.java`,
  `apps/airlock/…/infrastructure/handler/GlobalExceptionHandler.java`
- Create: `conformance/cases/conversations/history.json`; Modify: `conformance/README.md`
- Test: `conformance/ConversationHistoryConformanceTest.java` (new), `application/ConversationHistoryIntegrationTest.java`
  (new), `application/ChatEndpointSecurityTest.java`, `support/ConversationBackendStub.java`,
  `domain/airlock/AirlockAdmissionServiceTest.java`

**Interfaces:**
- Consumes: `BackendConversations` and `ConversationBackendStub` as Task 5 leaves them; H4, H5, H6;
  `Principal.admissionFailure`
- Produces:

```java
// AirlockAdmissionService
/** H4's checks 3 and 4: the version (404), then the roles, callers, clients and a draft's testers (403).
 *  No audit key, no audit line, no wait on the audit buffer (decision 2). */
public AirlockDefinition admitToHistory(String spaceId, String airlockId, String version, Jwt userToken);

// BackendConversations
public record Relayed(int status, byte[] body) {}              // H6's answer; body empty but for a 200
/** H5 then H6. method GET or DELETE; id null for the list and the delete of all; limit, cursor null when not given. */
public Relayed history(String method, AirlockDefinition airlock, Jwt jwt, String id, String limit, String cursor);
// Waits gains `Duration history`, 10 s in DEFAULT

// ConversationsFactory
/** The backend's conversation client; empty without AISOLATE_CONVERSATIONS_URL. */
public Optional<BackendConversations> backend();

// RouteOnlyObservationConvention extends DefaultServerRequestObservationConvention: http.url is the matched
// pattern, never the request's path
```

- [ ] **Step 1: Write the cases.** `history.json` holds `airlock` (`{"space":"hr-space","id":"hr-contracts",
  "version":"v1","roles":["hr-reader"]}`), `ingest_token`, `waits` (200 ms), and `cases`. A case: `person`
  (`admitted`, `not-admitted` (no role of the airlock's), `none` (no token), `not-a-tester` (a draft listing
  `nora@acme.example` alone)), `keep`, `backend`, `request` (`method`, the path after the version, `query`),
  `backend_answer` (`{"status","body"}`, `"unreachable"` or `"hangs"`), and `expect`: `status`, `body` (the bytes
  relayed, for a 200), `backend_request` (`null`, or its method, path, query in order and the two headers),
  `no_store` (always `true`), `log` (the WARN line, for a 503). The runners also assert that no handler ran, no audit
  line was written and the model was not called.

| Case | Given | Expect |
|---|---|---|
| `list` | the backend answers 200 with H5's list | 200, its bytes; `GET /v1/conversations/hr-space/hr-contracts?version=v1`, `authorization: Bearer ingest-token-v1`, `aisolate-user-token` the person's token |
| `list-paged` | `?cursor=abc_-&limit=10` | the backend's query `version=v1&limit=10&cursor=abc_-` |
| `read`, `read-default` | the id `9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10`; `default` | 200 relayed; the path ends with the id |
| `read-unicode` | a 200 body holding `昨年` and an escaped ` ` | relayed byte for byte |
| `delete`, `delete-all` | 204 | 204; `DELETE` to the id's path; to the airlock's |
| `backend-404`, `backend-409` | | 404 |
| `backend-401` | | 401 |
| `backend-400` | | 400 |
| `backend-403`, `backend-500`, `backend-503`, `unreachable`, `hangs` | | 503 within a second; the log line |
| `keep-off`, `no-backend` | | 404; no backend request |
| `not-admitted`, `not-a-tester` | | 403; no backend request; no audit line |
| `no-token` | | 401; no backend request |
| `unknown-version`, `other-space` | `…/versions/v9/…`; `/v1/spaces/other/…` | 404; no backend request |
| `id-too-short`, `id-with-a-dot` | `abcdefg`; `abcd.efgh` | 404; no backend request |
| `limit-zero`, `limit-over`, `limit-leading-zero`, `limit-word` | `0`, `101`, `010`, `ten` | 400; no backend request |
| `cursor-padded`, `cursor-too-long` | `abc=`, 201 letters | 400; no backend request |

- [ ] **Step 2: Write the failing tests**

| Test | Asserts |
|---|---|
| `ConversationHistoryConformanceTest` | every case of `history.json`, the served airlock against a stub on `com.sun.net.httpserver.HttpServer` |
| `ConversationHistoryIntegrationTest.givenTwoPeople_whenEachLists_thenEachSeesTheirOwn` | `ConversationBackendStub` keeps H5 by the `sub` of the token it is handed: after each asked in one conversation, each list holds their own id alone |
| `…givenAPersonTheAirlockNoLongerAdmits_whenTheyListReadOrDelete_then403AndTheBackendIsNotCalled` | a person who asked while their token held the airlock's role; a new token of theirs without it: 403 on the four requests; the stub saw none of them; their conversation is still in the stub |
| `…givenAHistoryRequest_whenServed_thenNoHandlerRanAndNoLineWasWritten` | a counting memory handler stays at zero; `AuditCapture` holds no line |
| `…givenAHistoryRequest_whenTraced_thenNoSpanCarriesTheId` | the in-memory exporter: no span's name, attribute or event holds the id; the server span's `http.url` is the route |
| `…givenARefusedHistoryRequest_whenLogged_thenTheLineNamesNoId` | the captured log of a 403 and of a 503 holds neither the id nor the token |
| `ChatEndpointSecurityTest.givenAnotherOrigin_whenItPreflightsADelete_thenAllowed` | `OPTIONS` with `Access-Control-Request-Method: DELETE` on a history path answers it among the allowed methods |
| `AirlockAdmissionServiceTest.givenAHistoryRequestRefused_whenAdmitted_thenNoLineAndNoKey` | `admitToHistory` throws `ForbiddenException`; the audit log was asked for no key and given no line |

- [ ] **Step 3: Run** `./gradlew :apps:airlock:test --tests '*ConversationHistory*' --tests '*ChatEndpointSecurityTest' --tests '*AirlockAdmissionServiceTest'` → FAIL.
- [ ] **Step 4: Implement.** The controller checks H4 in its order, `limit` and `cursor` as `String` parameters,
  then `admitToHistory`, then the pod's document and `backend()`, then the id, then `history(…)`, and answers by H6
  with `CacheControl.noStore()`; its own refusals are problem documents as `GlobalExceptionHandler` writes them.
  `history` builds the backend's URL from the configured base (the open's `…/v1/conversations`), the space, the
  airlock and the id, each already a slug or an id, never encoded from free text; one attempt bounded by
  `Waits.history` whole; the WARN line of decision 14. The 403 line of `GlobalExceptionHandler` prints the matched
  pattern (`HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE`) instead of the request URI, for every request.
  `RouteOnlyObservationConvention` is a `@Component`; Spring Boot's observation of Spring MVC takes it.
- [ ] **Step 5: Run** `./gradlew :apps:airlock:test` → PASS, the architecture rule on `getTokenValue` unchanged.
- [ ] **Step 6: Commit** `git commit -s -m "feat(airlock): a person lists, reads and deletes their own conversations beside the chat endpoint"`.

### Task 7: The Python airlock

**After:** Task 5, Task 6

**Touches a guarantee:** yes: the same answer, admission, forwarding and spans in the second runtime.
**Implementer:** Opus 5.5.

**Files:**
- Modify: `apps/airlock-python/src/aisolate_airlock/conversations.py`, `app.py`, `exchange.py`
- Test: `apps/airlock-python/tests/conformance/test_conversations.py`, `tests/test_chat.py`, `tests/support.py`,
  `tests/test_in_process_conversations.py`

**Interfaces:**
- Consumes: `pod.json` (Task 5), `history.json` (Task 6); `chat_answer(events, revision, trace_id)`
- Produces, in `aisolate_airlock`:

```python
# conversations.py
class OpenConversation(Protocol):
    async def record(self, at: datetime, trace_id: str | None, question: str, answer: str | None) -> None: ...

class BackendConversations:
    def __init__(self, url: str, token_file: str, connect: float = 2.0, open_wait: float = 3.0,
                 append_wait: float = 3.0, pauses: tuple[float, ...] = (0.2, 1.0), history_wait: float = 10.0) -> None
    async def history(self, method: str, airlock: Airlock, user_token: str, conversation_id: str | None,
                      limit: str | None, cursor: str | None) -> tuple[int, bytes]   # H5 then H6

# app.py
HISTORY_ROUTE = "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/conversations"
# and HISTORY_ROUTE + "/{id}"; GET and DELETE each
```

- [ ] **Step 1: Write the failing tests:** `test_conversations.py` runs `history.json` through the pod's Starlette
  routes against a stub server, and `pod.json` as it now stands; `test_chat.py` gains the five integration tests of Task 6
  under their Python names (the span test reads the in-memory exporter that
  `test_given_exchange_when_traced_then_no_span_carries_what_was_said_or_who_asked` uses), and
  `test_given_a_json_caller_when_answered_then_the_stored_answer_is_its_body_byte_for_byte`, with a twin of the
  stub's history in `tests/support.py`; `test_given_another_origin_when_it_preflights_a_delete_then_allowed`.
- [ ] **Step 2: Run** `cd apps/airlock-python && uv run pytest` → FAIL on the new tests and on `pod.json`.
- [ ] **Step 3: Implement.** `answer_user_message` keeps the events `watched` sees and records
  `jsonw.dumps(chat_answer(…))`, `None` when it cannot be written. `_opened` reads `max_answer_bytes` as H2 says
  (a `bool` is no whole number). The history handlers check H4 in Java's order, admit with the chat's check minus the
  audit (decision 2), call `history` and answer by H6 with `Cache-Control: no-store` on every answer, the 401 of
  `unauthorized()` included. The 403 log line and any span name the route template, never `request.url.path`. CORS
  allows `DELETE`.
- [ ] **Step 4: Run** `./gradlew pythonTest` → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat(airlock-python): the answer kept and the person's history, as the Java airlock serves them"`.

### Task 8: The AIsolate UI shows the counts *(mechanical: Sonnet 5.5)*

**After:** Task 3

**Touches a guarantee:** no. **Implementer:** Sonnet 5.5.

**Files:**
- Create: `apps/frontend/src/components/ConversationCounts.tsx`
- Modify: `apps/frontend/src/lib/types.ts`, `lib/api.ts`,
  `apps/frontend/src/app/(app)/spaces/[space]/airlocks/[id]/(airlock)/page.tsx`
- Test: `apps/frontend/src/lib/__tests__/api.test.ts`, `components/__tests__/ConversationCounts.test.ts` (new)

**Interfaces:**
- Consumes: H7
- Produces: `type ConversationStats = { retention_days: number; conversations: number; people: number;
  exchanges: number; oldest: string | null }`; `api.airlocks.conversationStats(t, spaceId, airlockId)`.

- [ ] **Step 1: Write the failing tests:** the API call's method and path; the component, from a fixture: with
  `keep` on, "Kept for 30 idle days" and the four figures with `oldest` as the page's other dates show them; with
  `keep` off, "This airlock keeps no conversations" and the figures still shown when any is above zero (they go at
  the next retention run); "No conversation yet" when `oldest` is `null`; numbers alone, never a question.
- [ ] **Step 2: Run** `npm test -w apps/frontend` → FAIL.
- [ ] **Step 3: Implement** a `Section` titled "Conversations" on the Overview page, below the versions, loaded by
  its own `useLoad` so the versions stand when the counts cannot be read, with the muted line "Numbers alone: no
  question or answer is shown to anyone here."
- [ ] **Step 4: Run** `npm run lint && npm run format && npm test && npm run build` from the root → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat(frontend): an airlock's page shows its conversation counts"`.

### Task 9: The sample chat reads from the airlock

**After:** Task 4

**Touches a guarantee:** yes: the person's token goes to AIsolate's origin alone, and no answer of an airlock that
keeps conversations is written to the browser's storage. **Implementer:** Opus 5.5.

**Files:**
- Create: `apps/chat/src/lib/history.ts`
- Modify: `apps/chat/src/lib/api.ts`, `lib/chats.ts`, `components/Sidebar.tsx`, `app/page.tsx`
- Test: `apps/chat/src/lib/__tests__/api.test.ts`, `lib/__tests__/history.test.ts` (new),
  `lib/__tests__/chats.test.ts`

**Interfaces:**
- Consumes: H1, H4, H5's documents
- Produces:

```ts
// api.ts
export type AirlockListing = { id: string; name: string; description: string; conversations: boolean;
  versions: AirlockVersion[] };
export async function streamChat(message: string, token: string, signal: AbortSignal,
  onEvent: (e: StreamEvent) => void, target: Target, conversation?: string): Promise<void>;
/** The version's endpoint with `/chat` replaced by `/conversations`; refused when not on AIsolate's origin. */
export function historyBase(version: AirlockVersion, aisolateUrl: string): string;
export async function listConversations(token: string, base: string, cursor?: string): Promise<ConversationPage>;
export async function readConversation(token: string, base: string, id: string): Promise<KeptExchange[]>;  // every page
export async function deleteConversation(token: string, base: string, id: string): Promise<void>;          // 204 or 404

// history.ts
/** The airlock's JSON answer document (`ChatAnswer`), as H5 embeds it. */
export type AnswerDocument = { answer: string; dont_know: boolean } & Grounding & {
  evidence: { id: string; source: string; name: string; rows: number; data_source: string | null }[];
  tool_errors: { call_id: string; tool: string; error: ToolError }[];
  verification: { verified: boolean; verdicts: { name: string; verdict: Verdict["status"] }[] };
  revision: string; trace_id: string | null };
export type KeptConversation = { id: string; title: string | null; created_at: string;
  last_exchange_at: string; exchanges: number };
export type ConversationPage = { conversations: KeptConversation[]; next_cursor: string | null };
export type KeptExchange = { position: number; at: string; version: string; trace_id: string | null;
  unreadable: boolean; question: string | null; answer: AnswerDocument | null };
/** Each exchange as the user's message and the assistant's, as the stream would have left them. */
export function messagesFrom(exchanges: KeptExchange[]): Message[];

// chats.ts: ChatRow gains `kept: "browser" | "airlock"`
```

- [ ] **Step 1: Write the failing tests**

| Test | Asserts |
|---|---|
| `api.test.ts`: the chat request of an airlock that keeps conversations | the body is `{"message":…,"conversation":<the chat's id>}`; without one, `{"message":…}` alone |
| `…`: the history requests | URL, method, `Authorization` and no body for each; `readConversation` follows `next_cursor` until `null`; `deleteConversation` takes 404 as done |
| `…`: another origin | `historyBase` refuses an endpoint on another host than `aisolateUrl`, as `streamChat` does |
| `history.test.ts` | a fixture of H5's read: content, segments, figures, tables, quotes, provenance and `grounded` as the done event gives them; verdicts from `verification.verdicts` (`name` → `handler`, `verdict` → `status`); evidence from the summaries, without rows; an exchange whose answer was not kept shows "This answer was not kept."; an unreadable one shows "This exchange can no longer be read." in both messages |
| `chats.test.ts` | a chat of an airlock that keeps conversations never reaches `localStorage`; one of an airlock that keeps none is saved as today |

- [ ] **Step 2: Run** `npm test -w apps/chat` → FAIL.
- [ ] **Step 3: Implement.** For each listed airlock that keeps conversations the sidebar lists the airlock's
  conversations, first page and a "More" row while `next_cursor` holds one, read through the base of its newest
  version the person may ask; they merge with the browser's chats, newest first. Opening one reads its exchanges; the
  delete action deletes it at the airlock. A new chat of such an airlock takes `crypto.randomUUID()` as its id,
  names it in each request, and is held in memory only; after its first answer the list is read again. A list that
  answers 404 (a headless install) makes that airlock's chats the browser's, as for an airlock that keeps none, still
  named. Signing out leaves the airlock's conversations where they are.
- [ ] **Step 4: Run** `npm run lint && npm run format && npm test && npm run build` from the root → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat(chat): an airlock that keeps conversations holds the sample chat's chats"`.

### Task 10: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9

**Touches a guarantee:** no. **Implementer:** Sonnet 5.5. The reviewer checks every sentence against the code.

**Files:** Modify: `docs/api.md`, `docs/security.md`, `docs/concepts.md`, `docs/configuration.md`,
`docs/install.md`, `docs/observability.md`, `docs/integrate.md`, `docs/architecture.md`, `docs/compliance.md`,
`docs/build.md`, `docs/develop.md`, `apps/chat/README.md`.

- [ ] **Step 1: Write**, each page in its own voice, from the code and from H1 to H7:

| Page | Gains |
|---|---|
| `api.md` | Discovery's `conversations` (H1); the four person's endpoints with their statuses, documents and `no-store` (H4, H5's documents); the ingest port's history requests (H5), the open's `max_answer_bytes` (H2) and the append's `answer` (H3), as the pods' and no client's; the counts (H7) |
| `security.md` | The answer is kept, sealed beside the question; history: the person's own, admitted as a question is, no handler, no audit line (decision 2), the pod forwards both tokens to the ingest port; operators see counts alone; the residual risks of the design's section 14 that hold from this plan on: a stolen token reads that person's history in the airlocks that keep conversations; old answers stay visible to their owner; the developer's code could fetch the history of the people whose tokens the pod holds |
| `concepts.md` | A person reads and deletes their own conversations, from any client; answers are kept for them and never recalled |
| `configuration.md` | `AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES` and its bounds |
| `install.md` | `platform.conversations.maxAnswerBytes`; backups hold sealed answers as they hold questions |
| `observability.md` | The unreadable counter's new meaning; the WARN line of decision 14; a history request's span names the route |
| `integrate.md` | A client asks discovery whether an airlock keeps conversations, names each, and reads history; a headless install answers 404 |
| `architecture.md` | The pod's history requests to the ingest port |
| `compliance.md` | The rows on disclosure and retention: answers kept sealed per person for the airlock's retention; history the person's own |
| `build.md` | Line 81's "the question, never the answer" becomes true of recall alone; a draft's history is the airlock's, read through the draft's path by its testers |
| `develop.md` | A handler never sees an answer or another conversation; history is not a handler's |
| `apps/chat/README.md` | Where the sample chat keeps a chat: at the airlock when it keeps conversations, else in the browser |

- [ ] **Step 2: Check** that no page still says only the question is kept (`grep -rn "never an answer\|only the
  question" docs`), and that the words "application", "app" and "turn" were not added.
- [ ] **Step 3: Commit** `git commit -s -m "docs: conversation history: the person's endpoints, the kept answer and the counts"`.

### Task 11: The chart, in its own merge request *(mechanical: Sonnet 5.5)*

**After:** Task 1

**Touches a guarantee:** no. **Implementer:** Sonnet 5.5.

Work in the chart's repository, `aisolate/charts/aisolate`, in its existing clone
(`/home/federico/reportix/aisolate/charts/aisolate`), on a branch `feat/conversation-history` off its `origin/main`.
That clone is shared: fetch, and check it is clean and idle first; when it is not, stop and ask Federico Cavalieri,
offering "create a clone" and "create a clone and remove it when done". Read its `CONTRIBUTING.md` first.

**Files (in the chart's repository):** Modify: `chart/values.yaml`, `chart/templates/platform/backend/deployment.yaml`,
`tests/chart/verify-render-invariants.sh`, `chart/README.md`, `chart/Chart.yaml` (`version`); generated by
`tests/chart/regenerate.sh`: the parameter table, `chart/values.schema.json`, `tests/chart/expected-results/*.yaml`.

**Interfaces:**
- Consumes: `AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES` (Task 1)
- Produces: `platform.conversations.maxAnswerBytes` (262144), "The largest answer document kept: a larger one is not
  kept, its question is; a whole number from 1 to 16777216, or the chart refuses it".

- [ ] **Step 1: Write the invariant:** the backend's Deployment carries `AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES`
  with the value's default, and a value set in a test's values; the schema refuses 0 and 16,777,217.
- [ ] **Step 2: Run** `tests/chart/test.sh` → FAIL at the new invariant.
- [ ] **Step 3: Implement** beside `maxPerPerson`.
- [ ] **Step 4: Regenerate and run:** `tests/chart/regenerate.sh`, read the goldens' diff (one variable on the
  backend, nothing else), then `tests/chart/test.sh` → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat: conversation history: the largest answer document the backend keeps"`
  with `chart/Chart.yaml`'s next `version`.

### Task 12: The version, the suites, the merge requests and the end-to-end path

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11

**Touches a guarantee:** yes: it proves on a running install that a person reads, lists and deletes their own
conversations alone, that a person the airlock does not admit is refused, and that no answer is stored in clear.
**Implementer:** Opus 5.5.

**Files:**
- Modify: `scripts/e2e-conversations.sh`, `gradle.properties` (`version=`)

- [ ] **Step 1: Extend `scripts/e2e-conversations.sh`.** It gains `--outsider <user>`, a person at the users'
  identity provider the airlock does not admit, with `E2E_OUTSIDER_PASSWORD`; its header says what the history steps
  read and leave behind. Steps 1 to 7 stay; step 6 also asserts that the dump holds no run of 40 characters of step
  1's answer. New steps, each an assertion, then the erasure:
  8. discovery (`GET /v1/airlocks` as the first person) lists the airlock with `"conversations": true`;
  9. the first person lists at the version's endpoint: C1 with 3 exchanges and C2 with 1, C1 first after step 5;
     C1's `title` is step 1's question cut to 80 characters; `Cache-Control` holds `no-store`;
  10. they read C1: positions 1 to 3 in order; exchange 1's `answer` equals step 1's JSON answer (`jq -S` on both);
  11. the second person lists C1 alone; reading C2 is 404; deleting C2 is 404, and the first person still has C2;
  12. the outsider's list, read and delete are 403;
  13. the admin's counts (`…/conversations/stats`): at least 3 conversations and 2 people, `oldest` not `null`, and
      the body holds no marker;
  14. the first person deletes C2: 204; their list lacks it; reading it is 404;
  15. the admin's erasure (step 8 before), as it was;
  16. the first person deletes all: 204; their list is empty.
- [ ] **Step 2: `shellcheck scripts/e2e-conversations.sh`** → clean.
- [ ] **Step 3: Version and suites.** Rebase on `origin/main`. Set `version=` to the number after `origin/main`'s at
  that moment. Run `./gradlew spotlessCheck test`, `./gradlew pythonTest` and
  `npm run lint && npm run format && npm test && npm run build` → PASS. Commit `chore: bump the version to <n>`.
- [ ] **Step 4: The merge requests.** Look at the open merge requests and running pipelines of `aisolate/aisolate`
  first: they merge one at a time in ascending order with one live pipeline, so push only when no other pipeline
  runs. Push `feat/conversation-history` and open the merge request; its description names the guarantees it touches
  (the kept answer and its sealing, history's admission and the person's own rows, the person's token to the ingest
  port for history, what spans and logs carry), decision 2, and the chart's merge request by its full URL. Push the
  chart's branch and open its merge request. Neither needs the other first: the new variable has a default.
- [ ] **Step 5: Run the end-to-end path** against the install agreed at approval, built from this branch and the
  chart's branch, once for a version built from a Java template and once for one built from a Python template →
  sixteen `PASS` lines each. Paste both outputs into the merge request.
- [ ] **Step 6: After the merge**, which Federico Cavalieri asks for, link the plan to its merge request
  (`cm progress plan link --mr <url>`) and close the handoff with `cm handoff done H38 --outcome "…"`, naming what
  was delivered and both merge requests' full URLs.

---

## Self-review

- **Coverage of the spec.** §5.3: Task 4. §7.1 (`answer`), §7.2 (the answer's sealing), §7.3 (`maxAnswerBytes`):
  Task 1. §8.3 (the answer): Tasks 1, 5, 7. §8.4: Task 2. §10.1, §10.2: Tasks 2, 6, 7. §10.3: Task 9. §11 (counts):
  Tasks 3, 8. §12 (history's 404): Tasks 6, 7. §13 (unreadable in history; the backend down for history): Tasks 2,
  6, 7. §14: Tasks 6, 7, 10. §16 (history; the bounds and the answer size; conformance of the answer; end to end):
  Tasks 1, 2, 5, 6, 7, 12. §17: Tasks 1, 11. §18: Task 10.
- **Types.** `Opened.maxAnswerBytes`, `AppendRequest.answer`, `insert(…, sealedAnswer)` (Task 1);
  `ConversationAccess`, `Listed`, `SealedExchange`, `ConversationHistoryService` and its records (Task 2); `Stats`,
  `ConversationStats` (Task 3); `DiscoveredAirlock.conversations`, `AirlockSummaryDTO.conversations` (Task 4);
  `OpenConversation.record(…, answer)` (Task 5); `admitToHistory`, `BackendConversations.history`, `Relayed`,
  `Waits.history`, `ConversationsFactory.backend()` (Task 6): each is named once and used under that name.
- **Open at approval:** the install of Task 12; decision 2 (a history request writes no audit line); and how this
  plan is executed.
