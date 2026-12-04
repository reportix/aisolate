# Conversation Memory Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An airlock that says so remembers each person's questions per conversation, sealed with that person's
memory key in the backend's database, and hands the last 20 of the conversation in use to its memory handlers,
across restarts and replicas.

**Architecture:** The chat request names a conversation. After admission the airlock pod opens it at the backend's
ingest port with its ingest token and the person's token; the backend checks both, opens the person's memory key
through the key service, and answers the earlier questions and a signed ticket. After the answer went out the pod
appends the question with the ticket, and the backend seals and stores it. Without a backend the pod keeps the
questions in its own memory behind the same interface. Handlers read `exchange.conversation()`.

**Tech Stack:** Java 25, Spring Boot (JDBC, Flyway, Spring Security's resource server), PostgreSQL 18 through
Testcontainers, JUnit 5, AssertJ, ArchUnit; Python 3 with Starlette, httpx2, pytest and uv; Next.js for the AIsolate
UI; Helm for the chart. No new dependency in any module.

**Spec:** `docs/superpowers/specs/2026-12-02-conversations-design.md`, sections 4 to 9 and 11 to 17, and
`docs/superpowers/specs/2026-12-02-audit-text-sealing-design.md`, section 5.6. This is plan D of their sections 20 and
17. Plan A (`docs/superpowers/plans/2026-12-02-person-keys.md`) is merged and this plan builds on it.

## Global Constraints

- **The conversation id:** 8 to 64 characters, each a letter, a digit, `-` or `_` (`[A-Za-z0-9_-]{8,64}`, the whole
  value). Any other value is 400. A request without one uses the id `default`, which no client can send.
- **What is recalled:** the conversation's last 20 questions, oldest first, each with its time. Never an answer.
- **The memory key:** 32 random bytes for AES-256-GCM, purpose `memory`, made on the person's first conversation.
  Unwrapped, it stays in the backend's memory for at most five minutes after unwrapping, for at most 10,000 people,
  and is never written anywhere.
- **Sealing:** AES-256-GCM under the memory key, a random 96-bit nonce for each question, a 128-bit tag, and the
  additional authenticated data
  `aisolate-conversation/v1|<space>|<airlock>|<conversation id>|<position>|<part>|<subject>` (UTF-8), where `<part>`
  is `question` or `answer`.
- **The ticket:** expires 30 minutes ahead; HMAC-SHA256 under a key derived from the ingest key.
- **The header:** the person's token travels as `AIsolate-User-Token`, on the open alone.
- **Bounds:** `maxExchanges` 200 a conversation; `maxPerPerson` 500 conversations a person an airlock;
  `retentionDays` 30; `maxRetentionDays` 90. The retention job runs at the start and every six hours.
- **Without a backend:** at most 1,000 conversations of 20 questions in the pod's memory, the idlest evicted first.
- **The append:** three attempts, then the exchange is missing from the conversation.
- **Off unless said:** `spec.conversations.keep` defaults to false: nothing is stored and nothing is recalled.
- **Memory is not fail-closed.** A failing open or append never fails an exchange; each is counted.
- **Counts only:** no span, metric or log line carries a question, a conversation id, a token or a key.
- **Two runtimes:** the Java and the Python airlock behave identically. Every behaviour of the request, the pod's
  calls, what a handler sees and the audit line is a case under `conformance/cases/`, and both runners pass.
- **Repository conventions** (`CONTRIBUTING.md`): tests named `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert` (Python: `test_given_…_when_…_then_…`); one parameterized test for the same
  logic over several inputs; comments say why; Conventional Commits, each signed off (`git commit -s`); a security
  property gets a test that fails when it breaks; a change to behaviour updates its page in `docs/` in this merge
  request; the merge request bumps `version=` in `gradle.properties`.
- **Vocabulary:** airlock, version, space, exchange, conversation. In prose a person's token is "a person's token"
  and their identity provider "the users' identity provider".
- **No names.** Nothing written here, in code, tests, commits or merge requests names a customer, its people or a
  product AIsolate was compared with.
- **Other lines change the same files** (the airlocks' exchange code, the ingest port, the audit line, the
  documentation): rebase on `origin/main` before the merge request, and take the next free migration number and
  version when another merge request got there first.

## Review Focus

What the spec implies and a person will meet, most likely first. Each has its test in the task named.

1. **A cluster whose `airlocks` definition is older than the backend** (Helm installs `crds/` on the first install
   only): the API server drops `spec.conversations` in silence, so the pod's document says "keep nothing" while the
   backend's copy says "keep". Also the reverse, for the minutes after `keep` is switched off. Expected: no exchange
   fails either way; a pod whose document keeps none calls nothing, and a pod the backend answers 409 goes on with an
   empty conversation. Cases `keep-off-backend-set` and `open-409` in Task 12, run again in Task 14; the install
   guide says to apply the definitions with the upgrade (Task 16).
2. **The backend slow, hanging or gone at the open.** Expected: the exchange waits at most the open's three seconds,
   then goes on with an empty conversation, and nothing is appended for it. Case `open-hangs` in Tasks 12 and 14.
3. **A subject with `|`, a dot or non-ASCII letters** (`auth0|abc`): the additional authenticated data is joined with
   `|`. Expected: it seals and opens for that subject alone; no other subject, conversation or part opens it. Tests
   in Task 5 (sealing) and Task 8 (the ticket).
4. **Several replicas appending to one conversation at once.** Expected: every exchange is stored, positions rise
   by one without a gap or a repeat. Test in Task 9.
5. **The master key was replaced** (a Secret generated again). Expected: a person whose memory key no longer opens
   gets a new one at their next open and starts fresh; their old conversations stay unreadable and age out; a key
   service that is merely down replaces nothing. Tests in Task 6.

## Decisions this plan takes

The design calls its parameters, limits and names open to review. All of them are kept: the id's pattern, `default`,
20 questions, the header `AIsolate-User-Token`, the two paths, the statuses, the 30 minutes, the three tables and
their columns, the additional authenticated data, the bounds and the settings of its section 17. The code gives no
reason to change any.

Where the designs are silent, or the code decides, this plan decides:

1. **The audit line's `conversation` is always present, `null` when the request named none.** The design says
   "absent when it named none"; the line's own rule (`conformance/cases/audit/audit-event.schema.json`, and the
   runners that compare its key order) is that every field is always present, `null` when it has nothing. It sits
   after `client`. It is the id the request named, whatever `keep` says, on a refusal's line too. The backend gets
   no column and no filter for it: the design asks for the field in the line.
2. **A memory key that no longer opens is replaced.** The design's failure table says people start fresh after the
   master key is lost, and `person_keys` holds one memory key a person. So the stale row is deleted and a new key
   made, for the purpose `memory` only, and only when the key service says the key does not open
   (`KeyUnreadableException`), never when it cannot serve. Old exchanges stay, fail to open, are skipped and age
   out. **A backend started on a wrong master key therefore replaces the memory key of each person who asks
   meanwhile, for good.** This is the one decision a person could want otherwise; the documentation says it.
3. **The stored answer and `maxAnswerBytes` are plan E's.** The column `answer` exists from this plan on and stays
   `NULL`. The setting nothing would read is not added.
4. **Discovery's `conversations`, the history endpoints, the counts and the sample chat are plan E's.** Until
   then the sample chat names no conversation, so a person's chats there share `default`, as the templates' own
   memory did.
5. **The ticket** is `<base64url of its JSON>.<base64url of the HMAC>`, without padding. Its key is
   `HMAC-SHA256(ingest key, "aisolate-conversation-ticket/v1")`: a label with one slash is never the message of an
   ingest token (two slashes) or a code token (three).
6. **A sealed question is one `bytea`:** the nonce, then the ciphertext with its tag, as `person_keys.wrapped_key`.
7. **Positions start at 1.** A conversation deleted and made again starts at 1 again.
8. **No foreign key from `conversations`** to `airlocks` or to `person_keys`: a deleted airlock's conversations go
   at the next retention run, as the design says, and a replaced key leaves its conversations to age out.
9. **`last_exchange_at` is the backend's clock;** an exchange's `at` is the pod's: the instant the exchange began,
   the audit line's `ts`.
10. **Recorded:** an exchange whose outcome is `answered` or `dont_know`. An outcome `error` is not, and a refusal
    is no exchange.
11. **The pod waits for the append** before the response ends, so the next question of a client that waited for
    its answer always finds the last one. The open is one attempt of three seconds (two to connect); the append is
    three attempts of three seconds with pauses of 200 ms and one second, repeated after a network failure or a
    5xx, never after a 4xx.
12. **Statuses the design's tables do not list:** 400 for a body that is not the request (C2, C4); 503
    `identity provider unavailable` when the users' keys cannot be fetched; for the append 401, 403, 409 and 503 as
    C4 lists them. An airlock that does not exist answers 409 like one that keeps none.
13. **A question is at most 16,384 bytes at the backend.** The pods admit 4,000 characters, 12,000 bytes at most;
    the developer's code shares the pod and its ingest token.
14. **`Exchange.conversation()` is abstract,** as the design writes it; `Conversation.of(id, questions)` is added
    for the runtime and for test fakes.
15. **The form's JSON** is `"conversations": {"keep": true, "retention_days": 30}`, `retention_days` `null` for the
    install's.
16. **Names:** the pod's `AISOLATE_CONVERSATIONS_URL`; the backend's `AISOLATE_USERS_ISSUER_URI` and
    `AISOLATE_USERS_JWK_SET_URI`, and `AISOLATE_CONVERSATIONS_RETENTION_DAYS`, `_MAX_RETENTION_DAYS`,
    `_MAX_EXCHANGES`, `_MAX_PER_PERSON`; the controller's setting `conversations.url`.
17. **No new span.** One log line a successful open (`conversation_opened … questions=<n>`) and the counters of C7.
18. **The admin's erasure** needs `subject`; `space` and `airlock` each narrow it; it writes its row also when it
    removed nothing; the person's memory key stays.
19. **The chart's merge request carries no resource definition.** `chart/crds/` is copied from a release's tag by
    the chart's `scripts/sync-app.sh` and is never edited by hand. `crds/airlocks.yaml` changes here (Task 2) and
    reaches the chart with the release. Until then an install applies this repository's `crds/` by hand.
20. **No release notes file.** `docs/releases/` holds one file a release; the next release's notes name this.

## Contracts

Named once here; the tasks refer to them as C1 to C7.

**C1. The chat request.** `{"message": "And last year?", "conversation": "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10"}`.
`conversation` absent or `null`: none named.

**C2. Open.** `POST <base>/open`, where `<base>` is `http://backend.<namespace>.svc:8085/v1/conversations`.

```
Authorization: Bearer <the version's ingest token>
AIsolate-User-Token: <the person's token>
Content-Type: application/json

{"space": "hr-space", "airlock": "hr-contracts", "version": "v1", "conversation": "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10"}
```

The key `conversation` is left out when the request named none. The answer, with `Cache-Control: no-store`:

```json
{"conversation": "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10",
 "questions": [{"text": "What is my notice period?", "at": "2026-12-03T10:15:30.123Z"}],
 "ticket": "<C3>"}
```

`conversation` is `default` when none was named. The backend checks in this order; the first that fails answers:

| # | Check | Status, `detail` |
|---|---|---|
| 1 | A bearer token is there | 401 `an ingest token is required` |
| 2 | The body names a space, an airlock and a version, and a conversation that is null or matches the pattern | 400, the field's name |
| 3 | The ingest token is that version's (`AuditIngestToken.matches`) | 403 `forbidden` |
| 4 | The airlock is in that space and keeps conversations, by the backend's own row | 409 `the airlock keeps no conversations` |
| 5 | The person's token (Task 7) | 401 `user token refused`; 503 `identity provider unavailable` |
| 6 | The person's memory key, made if needed | 503 `key service unavailable` |

**C3. The ticket.** `base64url(payload) + "." + base64url(HMAC-SHA256(signing key, the payload's base64url text))`,
no padding. The payload is compact JSON with these keys in this order:
`{"id","space","airlock","version","sub","conversation","exp"}`: `id` 16 random bytes in hex, `conversation` the id
or `default`, `exp` in epoch seconds, 30 minutes ahead. The pod never reads it.

**C4. Append.** `POST <base>/exchanges`, with the ingest token and no person's token.

```json
{"ticket": "<C3>", "at": "2026-12-03T10:15:30.123Z", "trace_id": "0af7651916cd43dd8448eb211c80319c",
 "question": "And last year?"}
```

201 `{"position": 2}` the first time, 200 with the same position for a ticket that already stored. Unknown keys are
ignored: plan E adds `answer`. In this order:

| # | Check | Status, `detail` |
|---|---|---|
| 1 | A bearer token is there | 401 `an ingest token is required` |
| 2 | The ticket: well formed, its signature, not expired | 403 `ticket refused` |
| 3 | The ingest token is the ticket's version's | 403 `forbidden` |
| 4 | `at` is an instant; `question` is not blank and at most 16,384 bytes of UTF-8; `trace_id` null or 32 lowercase hexadecimal characters (`[0-9a-f]{32}`, the audit line's) | 400, the field's name |
| 5 | The airlock still keeps conversations | 409 `the airlock keeps no conversations` |
| 6 | The ticket already stored | 200, its position; nothing more is done |
| 7 | The person's memory key | 503 `key service unavailable` |

**C5. The tables.** The migration of Task 5.

**C6. What a pod does.** `keep` off: no call, an empty conversation under the id the request named or `default`,
nothing recorded. `keep` on and no `AISOLATE_CONVERSATIONS_URL`: the pod's own memory. `keep` on with the URL: C2
after admission; any answer but a 200 that holds a ticket gives an empty conversation and no append; then C4 after
the audit line, when the outcome is `answered` or `dont_know`.

**C7. What is counted and logged.** Labels come from the served version alone.

| Where | Name | Labels | Counts |
|---|---|---|---|
| Pod | `aisolate.conversation.opens` | `airlock`, `version`, `result`: `opened`, `refused` (the backend answered 401), `unavailable` (anything else) | opens of an airlock that keeps conversations at a backend |
| Pod | `aisolate.conversation.appends` | `airlock`, `version`, `result`: `stored`, `failed` | appends, once each whatever the attempts |
| Backend | `aisolate.conversations.unreadable` | none | stored questions that did not open |
| Backend | `aisolate.conversations.keys.replaced` | none | memory keys replaced because they did not open |

The Python pod exports the same series under the names Prometheus gives Micrometer's (`aisolate_conversation_opens`,
`aisolate_conversation_appends`). A successful open logs, at INFO,
`conversation_opened airlock=<space>/<airlock> questions=<n>`; a failed one, at WARN,
`conversation not opened for <space>/<airlock>: <the status, or the exception's class>`; an append given up, at
WARN, `conversation exchange not stored for <space>/<airlock>: <the status, or the exception's class>`.

## File structure

| Where | Files | Responsibility |
|---|---|---|
| `libs/sdk` | `Conversation.java`, `PastQuestion.java`; `Exchange.java`, `ConversationMemory.java` | What a handler sees |
| `libs/sdk-python/src/aisolate` | `exchange.py`, `handlers.py`, `__init__.py` | The same in Python |
| `libs/config` | `AirlockDocument.java`, `ConfigurationLoader.java` | `spec.conversations` and its check |
| `libs/runtime-python/src/aisolate_runtime` | `config.py` | The same in Python |
| `apps/controller` | `api/v1/Airlock.java`, `render/ControllerProperties.java`, `render/Renderer.java`; `crds/airlocks.yaml` | The definition's rule; the pod's `AISOLATE_CONVERSATIONS_URL` |
| `apps/backend`, `domain/airlock`, `domain/deploy` | `ConversationsFormDTO.java`; `AirlockFormDTO.java`, `Airlock.java`, `Documents.java`, `DocumentForms.java`, `DeployService.java` | The setting in the form, the cluster's document and the deploy |
| `apps/backend`, `infrastructure/crypto` | `ConversationSeal.java` | Sealing and opening one text |
| `apps/backend`, `infrastructure/conversation` | `ConversationProperties.java` | The install's bounds |
| `apps/backend`, `infrastructure/security` | `UsersIdentityProperties.java`, `UserTokens.java` and its two exceptions | The check of a person's token |
| `apps/backend`, `domain/conversation` | `ConversationRepository.java`, `MemoryKeys.java`, `ConversationTicket.java`, `ConversationException.java`, `ConversationService.java`, `ConversationRetention.java` | The store, the key in use, the ticket, open and append, retention |
| `apps/backend`, `application` | `ConversationIngestController.java` (ingest port), `ConversationController.java` (API port) | The two endpoints of the pods; the admin's erasure |
| `apps/backend`, `resources/db/migration` | `V5__conversations.sql` | C5 |
| `apps/airlock`, `domain/chat` | `OpenConversation.java`; `ChatExchange.java`, `AgentLoopService.java`, `ExchangeAudit.java`, `audit/AuditEvent.java` | The seam between an exchange and where its conversation is kept; the line's field |
| `apps/airlock`, `infrastructure/conversation` | `ConversationsFactory.java`, `InProcessConversations.java`, `BackendConversations.java` | The three places a conversation is kept |
| `apps/airlock-python/src/aisolate_airlock` | `conversations.py`; `app.py`, `exchange.py`, `audit.py`, `__main__.py` | The same in Python |
| `apps/frontend/src` | `lib/types.ts`, `lib/scope.ts`, `components/IdentityForm.tsx`, the airlock's `layout.tsx` | The form's two fields |
| `apps/cli/src/main/templates*` | eight `SessionMemory`/`memory.py`, their tests, fakes, `aisolate.yaml`, `README.md` | The templates |
| `conformance/cases` | `conversations/setting.json`, `request.json`, `pod.json`; `audit/*` | What both runtimes must do |
| `docs/` | the pages of Task 16 | The documentation |
| `scripts/` | `e2e-conversations.sh` | The end-to-end path |

---

### Task 1: The SDK's `Conversation`, in Java and in Python

**Touches a guarantee:** no. **Implementer:** Opus 5.5.

**Files:**
- Create: `libs/sdk/src/main/java/com/reportix/aisolate/sdk/Conversation.java`, `PastQuestion.java`
- Modify: `libs/sdk/src/main/java/com/reportix/aisolate/sdk/Exchange.java`, `ConversationMemory.java`
- Modify: `libs/sdk-python/src/aisolate/exchange.py`, `handlers.py`, `__init__.py`
- Modify, so that every module still builds: `apps/airlock/…/domain/chat/ChatExchange.java` and
  `apps/airlock-python/src/aisolate_airlock/exchange.py` (their `conversation` answers the empty conversation
  `default` until Tasks 11 and 14), and the four `FakeExchange.java` under
  `apps/cli/src/main/templates/*/src/test/java/**/support/`
- Test: `libs/sdk/src/test/java/com/reportix/aisolate/sdk/ConversationTest.java`,
  `libs/sdk-python/tests/test_conversation.py`, `libs/sdk-python/tests/test_handlers.py`

**Interfaces:**
- Produces:

```java
/** The conversation an exchange belongs to, as a handler may read it: its id and the person's earlier questions. */
public interface Conversation {
  String DEFAULT_ID = "default";
  int MAX_QUESTIONS = 20;

  /** The id the request named, or "default". */
  String id();

  /** The person's earlier questions in this conversation, oldest first; the last 20 at most. */
  List<PastQuestion> questions();

  /** An immutable conversation: a null id reads "default", a null list none, more than 20 questions the last 20. */
  static Conversation of(String id, List<PastQuestion> questions);
}

public record PastQuestion(String text, Instant at) {}

// Exchange
/** The conversation this exchange belongs to; empty when the airlock keeps none. Never null. */
Conversation conversation();

// ConversationMemory: remember becomes `default void remember(Exchange, Answer, AIsolateManager) {}`
```

```python
@dataclass(frozen=True, slots=True)
class PastQuestion:
    text: str
    at: datetime                      # timezone-aware, UTC

@dataclass(frozen=True, slots=True)
class Conversation:
    id: str = "default"
    questions: tuple[PastQuestion, ...] = ()

# Exchange (Protocol): @property def conversation(self) -> Conversation
# handlers._METHODS[Stage.CONVERSATION_MEMORY] == ("recall",)
```

  `Conversation` and `PastQuestion` are exported from `aisolate`. The Java templates' fake:
  `FakeExchange(String question)` (the empty conversation `default`) and
  `FakeExchange(String question, Conversation conversation)`.

- [ ] **Step 1: Write the failing tests**

| Test | Asserts |
|---|---|
| `ConversationTest.givenNoId_whenBuilt_thenTheDefaultConversationWithoutQuestions` | `Conversation.of(null, null)`: `id()` is `"default"`, `questions()` is empty |
| `…givenQuestions_whenBuilt_thenAnImmutableCopyOldestFirst` | the order is kept; a later change of the source list does not show; `questions().add(…)` throws `UnsupportedOperationException` |
| `…givenTwentyFiveQuestions_whenBuilt_thenTheLastTwenty` | questions 6 to 25, in order |
| `…givenAMemoryThatOnlyRecalls_whenItRemembers_thenNothingHappens` | a `ConversationMemory` that implements `recall` alone compiles; `remember(null, null, null)` does not throw |
| `test_given_no_arguments_when_a_conversation_is_built_then_default_and_empty` | `Conversation()` is `Conversation("default", ())`; assigning a field raises `FrozenInstanceError` |
| `test_given_a_memory_with_recall_only_when_marked_then_accepted` | `@memory()` on a class with `recall` alone answers the class |
| `test_given_a_memory_without_recall_when_marked_then_refused` | `TypeError` whose message holds `without recall()` |

- [ ] **Step 2: Run them to see them fail**

Run: `./gradlew :libs:sdk:test --tests '*ConversationTest'` and `cd libs/sdk-python && uv run pytest tests/test_conversation.py tests/test_handlers.py`
Expected: FAIL, `Conversation` is not defined; the recall-only memory is refused.

- [ ] **Step 3: Implement** the types above. Rewrite the documentation comments of `ConversationMemory` (Java and
  Python): AIsolate keeps the conversation and records each exchange itself; `recall` decides what the model is told;
  `remember` is there for a handler that keeps something of its own. No call lists other conversations or other
  people, and none answers an answer: say so on `Conversation`.

- [ ] **Step 4: Run the modules that implement `Exchange`**

Run: `./gradlew :libs:sdk:test :apps:airlock:compileTestJava :apps:cli:test` and `./gradlew pythonTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add libs/sdk libs/sdk-python apps/airlock apps/airlock-python apps/cli
git commit -s -m "feat(sdk): an exchange has a conversation, and a memory needs recall only"
```

### Task 2: The airlock's setting in the documents

**Touches a guarantee:** yes, what is stored. Whether an airlock keeps anything is read here, by every pod, and the
default is to keep nothing. **Implementer:** Fable 5.2.

**Files:**
- Modify: `libs/config/src/main/java/com/reportix/aisolate/config/AirlockDocument.java`, `ConfigurationLoader.java`
  (the Airlock's checks, beside `spec.access.callers`)
- Modify: `apps/airlock/…/domain/airlock/AirlockDefinition.java` and the test fixtures that build one
- Modify: `libs/runtime-python/src/aisolate_runtime/config.py`, `apps/airlock-python/src/aisolate_airlock/exchange.py`
  (`Airlock`), `__main__.py` (`version_of`)
- Modify: `apps/controller/…/api/v1/Airlock.java`; generated: `crds/airlocks.yaml`
- Create: `conformance/cases/conversations/setting.json`; Modify: `conformance/README.md` (one row)
- Test: `libs/config/src/test/java/com/reportix/aisolate/config/conformance/ConversationsSettingConformanceTest.java`,
  `libs/runtime-python/tests/conformance/test_conversations_setting.py`,
  `apps/airlock/…/domain/airlock/AirlockDefinitionTest.java`

**Interfaces:**
- Produces:

```java
// AirlockDocument.Spec gains a last component; the six-argument constructor stays and passes null
public record Spec(String space, String displayName, String description, Access access, List<Llm> llms,
    List<DataSource> dataSources, Conversations conversations) {}

/** keep: null reads false. retentionDays: null for the install's. */
public record Conversations(Boolean keep, Integer retentionDays) {}

/** False unless the document says spec.conversations.keep: true. */
public boolean keepsConversations();                 // on AirlockDocument

// AirlockDefinition gains a last component: boolean keepsConversations
```

  Python: `Version.keeps_conversations: bool` in `aisolate_runtime.config`, and `Airlock.keeps_conversations: bool =
  False` in the airlock's `exchange.py`.

  Both loaders refuse `retentionDays` below 1 with the same words:
  `<file>: Airlock <name>: spec.conversations.retentionDays must be at least 1`.

- [ ] **Step 1: Write the cases.** `setting.json` is shaped as `cases/llm/catalog.json`: `description`, `base` (a
  Global, the Space `acme`, the Airlock `hr`, the AirlockVersion `hr-v1`), and `cases`, each with `files` (the
  Airlock's file, replacing the base's) and `expect`: `{"keep": true|false}` for the version `hr-v1`, or
  `{"problems": […]}`.

| Case | `spec.conversations` | `expect` |
|---|---|---|
| `absent` | not in the document | `keep` false |
| `keep-true` | `{keep: true}` | `keep` true |
| `keep-false` | `{keep: false}` | `keep` false |
| `keep-with-days` | `{keep: true, retentionDays: 30}` | `keep` true |
| `days-without-keep` | `{retentionDays: 30}` | `keep` false |
| `empty` | `{}` | `keep` false |
| `days-zero` | `{keep: true, retentionDays: 0}` | `problems`: `Airlock-hr.yaml: Airlock hr: spec.conversations.retentionDays must be at least 1` |
| `days-negative` | `{keep: true, retentionDays: -7}` | the same problem |
| `unknown-field` | `{keep: true, title: x}` | one problem that names `title`; the runner asserts it is refused and that the problem holds `title`, not its words, which are each parser's own |

- [ ] **Step 2: Write both runners**, as `LlmCatalogConformanceTest` and `test_llm_catalog.py` read their file, and
  `AirlockDefinitionTest.givenAnAirlockThatKeepsConversations_whenMapped_thenTheDefinitionSaysSo` (and its twin for
  one that names none).

- [ ] **Step 3: Run them to see them fail**

Run: `./gradlew :libs:config:test --tests '*ConversationsSettingConformanceTest'` and
`cd libs/runtime-python && uv run pytest tests/conformance/test_conversations_setting.py`
Expected: FAIL: `conversations` is an unknown field.

- [ ] **Step 4: Implement.** In Python's `_check`, a boolean is no `int`: `retentionDays: true` is refused. The
  controller's `Airlock` gains, written as its neighbours are:

```java
@ValidationRule(
    value = "!has(self.spec.conversations) || !has(self.spec.conversations.retentionDays)"
        + " || self.spec.conversations.retentionDays >= 1",
    message = "spec.conversations.retentionDays must be at least 1")
```

  Run `./gradlew :apps:controller:syncCrds` and commit what it writes to `crds/airlocks.yaml`.

- [ ] **Step 5: Run the checks**

Run: `./gradlew :libs:config:test :apps:controller:test :apps:airlock:test :apps:tool-server:test` and `./gradlew pythonTest`
Expected: PASS, the controller's `CrdGenerationTest` included.

- [ ] **Step 6: Commit**

```bash
git add libs/config libs/runtime-python apps/airlock apps/airlock-python apps/controller crds conformance
git commit -s -m "feat(config): an airlock says whether it keeps conversations, and for how long"
```

### Task 3: The setting in the backend: the form, the cluster's document, the deploy

**After:** Task 2

**Touches a guarantee:** yes, what is stored. The backend's own row is what the open and the append ask before
anything is kept. **Implementer:** Fable 5.2.

**Files:**
- Create: `apps/backend/…/domain/airlock/ConversationsFormDTO.java`
- Modify: `apps/backend/…/domain/airlock/AirlockFormDTO.java`, `Airlock.java`, `Documents.java`
- Modify: `apps/backend/…/domain/deploy/DocumentForms.java` (`toAirlockForm`), `DeployService.java` (`notices`)
- Test: `AirlockFormDTOTest`, `AirlockJsonTest`, `DocumentsTest`, `DocumentFormsTest`, `DeployServiceTest`,
  `application/AirlockIntegrationTest`

**Interfaces:**
- Consumes: `AirlockDocument.Conversations`, `AirlockDocument.keepsConversations()` (Task 2)
- Produces:

```java
/** JSON: {"keep": true, "retention_days": 30}. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ConversationsFormDTO(boolean keep, Integer retentionDays) {
  public static final ConversationsFormDTO OFF = new ConversationsFormDTO(false, null);
}

// AirlockFormDTO gains a last component `ConversationsFormDTO conversations`; null reads OFF
// Airlock answers `conversations()` and its JSON carries "conversations" after "data_sources"
```

  The deploy's notice, one line when the version lists a memory handler and its airlock keeps none:
  `conversationMemory: Airlock <id> keeps no conversations (spec.conversations.keep), so <names, comma-separated> will remember nothing`.

- [ ] **Step 1: Write the failing tests**

| Test | Asserts |
|---|---|
| `AirlockFormDTOTest.givenAFormWithoutConversations_whenRead_thenItKeepsNone` | a stored definition's JSON without the key reads `ConversationsFormDTO.OFF` |
| `…givenRetentionDaysBelowOne_whenValidated_thenRefused` | for 0 and -5: `validate()` holds `conversations.retention_days: at least 1`; for 1 and for null it holds no such line |
| `AirlockJsonTest.givenAnAirlock_whenWritten_thenConversationsAtTheTopAndInTheForm` | `{"keep":false,"retention_days":null}` after `data_sources` and inside `form` |
| `DocumentsTest.givenAnAirlockThatKeepsNone_whenRendered_thenTheDocumentHasNoConversations` | the YAML has no `conversations` key: an upgrade changes no stored airlock's document, so no pod restarts for it |
| `…givenKeepAndThirtyDays_whenRendered_thenSpecConversations` | `spec.conversations` is `{keep: true, retentionDays: 30}` |
| `DocumentFormsTest.givenAFileWithoutConversations_whenDeployed_thenTheStoredSettingStays` | a stored `{true, 30}` survives a file whose Airlock names none |
| `…givenAFileThatSetsKeep_whenDeployed_thenTheFormKeeps` | `conversations: {keep: true}` gives `{true, null}`; `{keep: false}` over a stored `{true, 30}` gives `{false, null}` |
| `DeployServiceTest.givenAMemoryHandlerAndAnAirlockThatKeepsNone_whenDeployed_thenTheNoticeSaysSo` | the line above, with `SessionMemory`; none when the airlock keeps; none when the version lists no memory handler |
| `AirlockIntegrationTest.givenAnAirlock_whenSavedWithConversations_thenReadBack` | `PUT` with `{"keep":true,"retention_days":30}`, then `GET` answers it; `retention_days` 0 is 400 with the field's name |

- [ ] **Step 2: Run them to see them fail**

Run: `./gradlew :apps:backend:test --tests '*AirlockFormDTOTest' --tests '*AirlockJsonTest' --tests '*DocumentsTest' --tests '*DocumentFormsTest' --tests '*DeployServiceTest'`
Expected: FAIL to compile: `ConversationsFormDTO` is not defined.

- [ ] **Step 3: Implement.** `Documents.toAirlock` passes `null` for a form equal to `OFF`, else the two values.
  `DocumentForms.toAirlockForm` follows its neighbours: the file's `conversations`, when written, replaces the
  airlock's; left out, the stored one stays. `DeployService.changes` already compares whole forms.

- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.

- [ ] **Step 5: Commit**

```bash
git add apps/backend
git commit -s -m "feat(backend): an airlock's form says whether it keeps conversations"
```

### Task 4: The AIsolate UI's airlock form *(mechanical: Sonnet 5.5)*

**After:** Task 3

**Touches a guarantee:** no. **Implementer:** Sonnet 5.5.

**Files:**
- Modify: `apps/frontend/src/lib/types.ts`, `apps/frontend/src/lib/scope.ts`,
  `apps/frontend/src/components/IdentityForm.tsx`,
  `apps/frontend/src/app/(app)/spaces/[space]/airlocks/[id]/(airlock)/layout.tsx`
- Test: `apps/frontend/src/components/__tests__/IdentityForm.test.ts`, `apps/frontend/src/lib/__tests__/scope.test.ts`,
  `apps/frontend/src/lib/__tests__/airlock.fixture.ts`

**Interfaces:**
- Consumes: the JSON of Task 3
- Produces: `Airlock.conversations: { keep: boolean; retention_days: number | null }`, in `AirlockForm` too;
  `emptyAirlockForm().conversations` is `{ keep: false, retention_days: null }`; `Identity.conversations?` of the
  same shape, shown by `IdentityForm` only when `initial.conversations` is given.

- [ ] **Step 1: Write the failing tests:** `emptyAirlockForm()` carries the key, so a save sends it and a setting
  made by a deploy survives a save in the UI (`scope.test.ts`); the form without `initial.conversations` shows no
  such field; with it, a checkbox **Keep conversations** and a number field **Remove after idle days**; unchecked,
  the submit carries `{ keep: false, retention_days: null }`; checked with the field empty,
  `{ keep: true, retention_days: null }`; with 30, `{ keep: true, retention_days: 30 }`; 0, a fraction or a letter
  shows a problem under the field and does not submit.
- [ ] **Step 2: Run** `npm test -w apps/frontend` → FAIL on the new tests.
- [ ] **Step 3: Implement.** The checkbox's help: "Each person's questions are kept sealed, per conversation, and
  handed to this airlock's memory handlers." The number field is enabled when the box is checked; its placeholder is
  "the install's default". The backend's `conversations.retention_days` problem shows under that field (`FIELDS`).
  The airlock's layout passes `conversations: airlock.conversations` in `initial`.
- [ ] **Step 4: Run** `npm run lint && npm run format && npm test && npm run build` from the root → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat(frontend): the airlock's form keeps conversations"`.

### Task 5: The store: the tables, the sealing, the rows

**Touches a guarantee:** yes, cryptography and what is stored in clear. **Implementer:** Fable 5.2.

**Files:**
- Create: `apps/backend/src/main/resources/db/migration/V5__conversations.sql` (the next free number)
- Create: `apps/backend/…/infrastructure/crypto/ConversationSeal.java`, `ConversationUnreadableException.java`
- Create: `apps/backend/…/infrastructure/conversation/ConversationProperties.java`
- Create: `apps/backend/…/domain/conversation/ConversationRepository.java`
- Modify: `apps/backend/src/main/resources/application.properties`
- Test: `infrastructure/crypto/ConversationSealTest.java`, `infrastructure/conversation/ConversationPropertiesTest.java`,
  `domain/conversation/ConversationRepositoryIntegrationTest.java`

**Interfaces:**
- Produces:

```java
public final class ConversationSeal {
  public enum Part { QUESTION, ANSWER }                        // wire(): "question", "answer"
  public record Address(String space, String airlock, String conversationId, long position, String subject) {}

  /** 12 random bytes of nonce, then the ciphertext with its 128-bit tag. */
  public static byte[] seal(SecretKey key, Address address, Part part, byte[] plain);

  /** @throws ConversationUnreadableException when it does not open; it carries neither text nor key */
  public static byte[] open(SecretKey key, Address address, Part part, byte[] sealed);
}

@ConfigurationProperties("aisolate.conversations")
public record ConversationProperties(
    @DefaultValue("30") int retentionDays, @DefaultValue("90") int maxRetentionDays,
    @DefaultValue("200") int maxExchanges, @DefaultValue("500") int maxPerPerson) {
  /** The smaller of the airlock's days (the install's when null) and the cap. */
  public int retentionInForce(Integer airlockDays);
}

@Repository
public class ConversationRepository {
  public record Slot(long conversation, long position) {}
  public record SealedQuestion(long position, Instant at, byte[] question) {}

  /** The position the ticket stored at; empty when it stored nothing. */
  public Optional<Long> positionOf(String ticketId);
  /** In the caller's transaction: the conversation, made if needed, and the position its next exchange takes. */
  public Slot take(String space, String airlock, String subject, String conversationId, String keyId);
  public void insert(Slot slot, Instant at, String version, String traceId, String ticketId, byte[] sealedQuestion);
  /** Removes the exchanges below the newest maxExchanges. */
  public int trim(long conversation, int maxExchanges);
  /** Removes the person's conversations of that airlock beyond maxPerPerson, the longest idle first, never `newest`. */
  public int evictIdlest(String space, String airlock, String subject, int maxPerPerson, long newest);
  /** The newest `limit` exchanges, oldest first; empty for a conversation that does not exist. */
  public List<SealedQuestion> last(String space, String airlock, String subject, String conversationId, int limit);
}
```

  The settings, in `application.properties` beside the audit's, each with its comment:
  `aisolate.conversations.retention-days=${AISOLATE_CONVERSATIONS_RETENTION_DAYS:30}`,
  `.max-retention-days=${AISOLATE_CONVERSATIONS_MAX_RETENTION_DAYS:90}`,
  `.max-exchanges=${AISOLATE_CONVERSATIONS_MAX_EXCHANGES:200}`,
  `.max-per-person=${AISOLATE_CONVERSATIONS_MAX_PER_PERSON:500}`. A value below 1 stops the backend at start with a
  message that names its variable.

- [ ] **Step 1: Write the migration**

```sql
-- A person's conversations with an airlock: the earlier questions an airlock's memory handlers are handed. Text is
-- sealed with the person's memory key (person_keys, purpose memory); who has conversations where, their ids, times
-- and counts stay readable. Not append-only: retention, the person and an admin remove rows.
CREATE TABLE conversations (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    space            text NOT NULL,
    airlock          text NOT NULL,
    subject          text NOT NULL CHECK (subject <> '' AND octet_length(subject) <= 1024),
    conversation_id  text NOT NULL CHECK (conversation_id ~ '^([A-Za-z0-9_-]{8,64}|default)$'),
    -- no reference: a memory key that no longer opens is replaced, and its conversations age out
    key_id           text NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now(),
    last_exchange_at timestamptz NOT NULL DEFAULT now(),
    next_position    bigint NOT NULL DEFAULT 1 CHECK (next_position >= 1),
    UNIQUE (space, airlock, subject, conversation_id)
);
CREATE INDEX conversations_idle ON conversations (space, airlock, last_exchange_at);

CREATE TABLE conversation_exchanges (
    conversation bigint NOT NULL REFERENCES conversations (id) ON DELETE CASCADE,
    position     bigint NOT NULL CHECK (position >= 1),
    at           timestamptz NOT NULL,
    version      text NOT NULL,
    trace_id     text,
    ticket       text NOT NULL UNIQUE,                 -- the id of the ticket that wrote it
    question     bytea NOT NULL CHECK (octet_length(question) > 28),   -- nonce, ciphertext, tag
    answer       bytea,                                -- sealed alike; NULL until history is built, and when not kept
    PRIMARY KEY (conversation, position)
);

-- An admin's erasures: who, when, whose, where and how many, never text. Append-only, as credential_events.
CREATE TABLE conversation_events (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at            timestamptz NOT NULL DEFAULT now(),
    actor         text NOT NULL,
    action        text NOT NULL CHECK (action IN ('erased')),
    subject       text NOT NULL,
    space         text,                                -- NULL: every space
    airlock       text,                                -- NULL: every airlock
    conversations int NOT NULL,
    exchanges     int NOT NULL
);
```

  followed by `conversation_events_refuse()`, its two triggers and
  `GRANT SELECT, INSERT ON conversation_events TO aisolate_audit_writer`, written as `V1__baseline.sql` writes them
  for `credential_events`.

- [ ] **Step 2: Write `ConversationSealTest`**

```java
static final SecretKey KEY = new SecretKeySpec(HexFormat.of().parseHex(
    "a0a1a2a3a4a5a6a7a8a9aaabacadaeafb0b1b2b3b4b5b6b7b8b9babbbcbdbebf"), "AES");
static final Address ADDRESS = new Address("hr-space", "hr-contracts",
    "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10", 1, "f3b0c442-98fc-4c1c-8b79-1d6f2a5e9c10");

@Test
void givenAQuestionSealedByTheFirstRelease_whenOpened_thenItStillOpens() {
  // Arrange: computed outside this code base, with the nonce 000102030405060708090a0b
  byte[] sealed = HexFormat.of().parseHex(
      "000102030405060708090a0b7f82ad579173c981ee172a28c9dbc06340b81acca8597d6967d3c4f4287f");

  // Act
  byte[] plain = ConversationSeal.open(KEY, ADDRESS, Part.QUESTION, sealed);

  // Assert
  assertThat(new String(plain, StandardCharsets.UTF_8)).isEqualTo("And last year?");
}
```

| Test | Asserts |
|---|---|
| `givenAText_whenSealedAndOpened_thenTheSameBytes` | for `"And last year?"`, `"¿Y el año pasado? 昨年は"` and 16,384 bytes: the round trip; the sealed length is the plain length plus 28 |
| `givenOneText_whenSealedTwice_thenTheNoncesAndTheBytesDiffer` | the first 12 bytes differ, and so does the rest |
| `givenASealedText_whenOpenedAtAnotherAddress_thenItDoesNotOpen` | one parameterized test: another space, airlock, conversation id, position (2), part (`ANSWER`) and subject each throw `ConversationUnreadableException` |
| `givenAnAwkwardSubject_whenSealed_thenItOpensForThatSubjectAlone` | for `auth0\|abc`, `question\|x`, `x\|question`, `jürgen@例え.example`: the round trip; and it does not open for `abc`, `x` or `ADDRESS.subject()` |
| `givenASealedText_whenAByteIsFlipped_thenItDoesNotOpen` | the first, a middle and the last byte, each alone |
| `givenTooFewBytes_whenOpened_thenItDoesNotOpen` | `new byte[0]`, 12 bytes, 27 bytes, and `null` |
| `givenATextThatDoesNotOpen_whenRefused_thenTheRefusalCarriesNoTextAndNoKey` | the message and its cause's hold neither the plain text nor the key, in hex or in base64 |

- [ ] **Step 3: Write `ConversationPropertiesTest` and `ConversationRepositoryIntegrationTest`** (the second on the
  shared PostgreSQL, as `CredentialRepositoryIntegrationTest` is set up)

| Test | Asserts |
|---|---|
| `givenTheInstallsValues_whenAnAirlockNamesNone_thenThirtyDays` | `retentionInForce(null)` is 30; `(7)` is 7; `(365)` is 90; with `retentionDays` 120 and the cap 90, `(null)` is 90 |
| `givenAValueBelowOne_whenBound_thenRefusedByItsVariable` | each of the four at 0: the message names its `AISOLATE_CONVERSATIONS_…` variable |
| `givenThreeExchanges_whenTaken_thenPositionsOneTwoThree` | and `conversations.next_position` is 4 |
| `givenOneIdForTwoPeople_whenTaken_thenTwoConversations` | the same id for another subject, and for another airlock, starts at 1 in a row of its own |
| `givenFiveExchangesAndABoundOfThree_whenTrimmed_thenTheNewestThreeStay` | positions 3, 4, 5 stay; the next is 6: no position is used twice |
| `givenTwoConversationsAndABoundOfTwo_whenAThirdIsMade_thenTheIdlestGoes` | the one with the oldest `last_exchange_at` is gone, with its exchanges; another person's and another airlock's stay; `newest` stays even when it is the idlest |
| `givenTwentyFiveExchanges_whenTheLastTwentyAreAsked_thenSixToTwentyFiveOldestFirst` | positions 6 to 25, in order |
| `givenNoSuchConversation_whenAsked_thenNone` | `last(…)` is empty and no row was made |
| `givenATicketThatStored_whenItStoresAgain_thenRefusedAndItsPositionIsKnown` | the second `insert` throws `DuplicateKeyException`; `positionOf` answers the first's position |
| `givenAConversation_whenDeleted_thenItsExchangesGo` | `DELETE FROM conversations` leaves no row of it in `conversation_exchanges` |
| `givenAnIdThatIsNoConversationId_whenStored_thenRefused` | `short`, `has space`, 65 letters: the insert fails; `default` and `abcdEF_-` are stored |
| `givenAnErasureRecorded_whenChangedOrRemoved_thenRefused` | `UPDATE`, `DELETE` and `TRUNCATE` on `conversation_events` each fail, also for the owner |

- [ ] **Step 4: Run them to see them fail**

Run: `./gradlew :apps:backend:test --tests '*ConversationSealTest' --tests '*ConversationPropertiesTest' --tests '*ConversationRepositoryIntegrationTest'`
Expected: FAIL to compile.

- [ ] **Step 5: Implement.** The additional authenticated data is the string of Global Constraints, in UTF-8: the
  subject comes last because it alone may hold `|`. `take` is one statement, so the row's lock orders appends that
  arrive at once:

```sql
INSERT INTO conversations (space, airlock, subject, conversation_id, key_id, next_position)
VALUES (?, ?, ?, ?, ?, 2)
ON CONFLICT (space, airlock, subject, conversation_id) DO UPDATE
   SET next_position = conversations.next_position + 1, last_exchange_at = now(), key_id = EXCLUDED.key_id
RETURNING id, next_position - 1
```

- [ ] **Step 6: Run the tests** → PASS.

- [ ] **Step 7: Commit**

```bash
git add apps/backend
git commit -s -m "feat(backend): the conversation tables, and a question sealed for its place and its person"
```

### Task 6: The memory key in use

**Touches a guarantee:** yes, cryptography: where an unwrapped key lives, for how long, and when one is replaced.
**Implementer:** Fable 5.2.

**Files:**
- Create: `apps/backend/…/domain/conversation/MemoryKeys.java`
- Modify: `apps/backend/…/domain/personkey/PersonKeyRepository.java`, `PersonKeyDirectory.java`
- Test: `domain/conversation/MemoryKeysIntegrationTest.java`, `domain/personkey/PersonKeyDirectoryIntegrationTest.java`

**Interfaces:**
- Consumes: `PersonKeyDirectory.getOrCreate`, `unwrap` (plan A)
- Produces:

```java
@Component
public class MemoryKeys {
  static final Duration KEPT = Duration.ofMinutes(5);
  static final int MAX_PEOPLE = 10_000;

  public record InUse(String keyId, SecretKey key) {}

  public MemoryKeys(PersonKeyDirectory directory, MeterRegistry meters);
  MemoryKeys(PersonKeyDirectory directory, MeterRegistry meters, Clock clock, Duration kept, int maxPeople);  // tests

  /**
   * The person's memory key, made on their first conversation; from memory when it was unwrapped in the last five
   * minutes. Never inside a transaction.
   *
   * @throws KeyServiceUnavailableException the key service cannot serve now; nothing was replaced
   */
  public InUse of(String subject);
}

// PersonKeyDirectory
/** A memory key that no longer opens gives way to a new one; any other purpose is an IllegalArgumentException. */
public PersonKey replace(PersonKey stale);

// PersonKeyRepository
/** Deletes that row when its purpose is memory; an audit key is never deleted. */
public boolean deleteMemoryKey(String keyId);
```

- [ ] **Step 1: Write the failing tests** (`MemoryKeysIntegrationTest` on the shared PostgreSQL, with
  `SecretKeyService` on `BackendTestConfig.AUDIT_KEY` behind a wrapper that counts unwraps and can be told to
  throw, and a clock the test moves)

| Test | Asserts |
|---|---|
| `givenANewPerson_whenTheirKeyIsAsked_thenOneMemoryKeyOf32Bytes` | `key().getEncoded()` has 32 bytes, algorithm `AES`; `person_keys` holds one row of purpose `memory` for the subject and none of purpose `audit-text` |
| `givenEightFirstOpensAtOnce_whenAsked_thenOneRowAndOneKey` | eight threads released together: one row, eight equal keys, one `keyId` |
| `givenAKeyUnwrappedFourMinutesAgo_whenAsked_thenTheKeyServiceIsNotAsked` | unwraps stay at 1 |
| `givenFiveMinutesPassed_whenAsked_thenUnwrappedAgain` | at 5:00 exactly, unwraps is 2 and the key is the same |
| `givenMorePeopleThanTheBound_whenAsked_thenTheOneUnwrappedLongestAgoGoes` | with `maxPeople` 3: after four people, the first is unwrapped again when asked, the fourth is not |
| `givenTheKeyServiceIsDown_whenAsked_thenUnavailableAndNothingIsReplaced` | `KeyServiceUnavailableException`; the row and its `key_id` are as before; the counter of replaced keys is 0 |
| `givenAKeyWrappedUnderAnotherMasterKey_whenAsked_thenANewKeyTakesItsPlace` | a row made under the other master key: `of` answers a key; the subject has exactly one `memory` row, with another `key_id` and `master_key_ref` `630dcd29`; `aisolate.conversations.keys.replaced` is 1 |
| `givenADamagedMemoryKey_whenAsked_thenANewKeyTakesItsPlace` | the same for a row whose `wrapped_key` has one byte flipped |
| `PersonKeyDirectoryIntegrationTest.givenAnAuditKey_whenReplaceIsAsked_thenRefusedAndKept` | `IllegalArgumentException`; the row is unchanged |
| `givenAKeyInUse_whenPrinted_thenNoKeyBytes` | `InUse.toString()` holds the key in neither hex nor base64 |

- [ ] **Step 2: Run them to see them fail**

Run: `./gradlew :apps:backend:test --tests '*MemoryKeysIntegrationTest' --tests '*PersonKeyDirectoryIntegrationTest'`
Expected: FAIL to compile.

- [ ] **Step 3: Implement.** The unwrapped bytes go into a `SecretKeySpec` and the array is zeroed at once, as
  `KeyService.unwrap` asks. The cache is an insertion-ordered `LinkedHashMap` under one lock: an entry leaves five
  minutes after it was unwrapped, whether or not it was used, and the eldest leaves when the bound is reached.
  `of` catches `KeyUnreadableException` alone to replace; it logs `memory key <key id> did not open (<reason>):
  replaced` at WARN, without the subject. `PersonKeyDirectory.replace` is `deleteMemoryKey`, then `getOrCreate`.

- [ ] **Step 4: Run the tests** → PASS.

- [ ] **Step 5: Commit**

```bash
git add apps/backend
git commit -s -m "feat(backend): a person's memory key, in memory five minutes, replaced when it no longer opens"
```

### Task 7: The backend checks a person's token

**Touches a guarantee:** yes, authorization. The backend validated operators' tokens only; a mistake here lets a
person's token into the API, or an operator's token read a person's memory. **Implementer:** Fable 5.2.

**Files:**
- Create: `apps/backend/…/infrastructure/security/UsersIdentityProperties.java`, `UserTokens.java`,
  `UserTokenRefusedException.java`, `IdentityProviderUnavailableException.java`
- Modify: `apps/backend/src/main/resources/application.properties`,
  `apps/backend/src/test/java/…/support/BackendTestConfig.java`, `apps/backend/src/test/java/…/ArchitectureTest.java`
- Modify: `conformance/README.md` (the row of `cases/admission/token.json` names the backend's runner)
- Test: `infrastructure/security/UserTokenConformanceTest.java`, `infrastructure/security/UserTokensTest.java`,
  `application/TokenIntegrationTest.java`

**Interfaces:**
- Produces:

```java
/** The users' identity provider, whose tokens the conversation endpoints of the ingest port check; never the API's. */
@ConfigurationProperties("aisolate.users")
public record UsersIdentityProperties(String issuerUri, String jwkSetUri) {}

@Component
public class UserTokens {
  public static final String HEADER = "AIsolate-User-Token";
  public static final String AUDIENCE = "aisolate";

  public UserTokens(UsersIdentityProperties properties);

  /**
   * The person: the token's sub.
   *
   * @throws UserTokenRefusedException no token, or one that fails any check; its message is "user token refused"
   * @throws IdentityProviderUnavailableException the issuer's keys cannot be fetched now
   */
  public String subject(String token);
}
```

  `application.properties`: `aisolate.users.issuer-uri=${AISOLATE_USERS_ISSUER_URI:http://localhost:8180/realms/acme}`
  (the compose stack's realm, the airlock's own default) and `aisolate.users.jwk-set-uri=${AISOLATE_USERS_JWK_SET_URI:}`.
  `BackendTestConfig` sets the first to `Keycloak.usersIssuerUri()`.

- [ ] **Step 1: Write the failing tests**

`UserTokenConformanceTest` runs every case of `conformance/cases/admission/token.json` against a `UserTokens` whose
`jwkSetUri` is a JWKS the test serves, built and signed as `apps/airlock`'s `TokenConformanceTest` builds its bearer
values. `expect` `"valid"`: `subject(bearer)` answers the claims' `sub`. `expect` `401`, a `raw` value included, and
`signed_by` `null` (no header: `subject(null)`): `UserTokenRefusedException`.

| Test | Asserts |
|---|---|
| `UserTokensTest.givenTheKeysCannotBeFetched_whenATokenIsChecked_thenUnavailableNotRefused` | a `jwkSetUri` on a closed port: `IdentityProviderUnavailableException` |
| `…givenARefusedToken_whenRefused_thenTheMessageIsFixed` | the message is exactly `user token refused`, and neither it nor a cause's holds the token |
| `…givenABlankToken_whenChecked_thenRefused` | `null`, `""`, `"  "` |
| `TokenIntegrationTest.givenAPersonsToken_whenTheApiIsAsked_then401` | `Tokens.forUser("eric", "eric")` on `GET /v1/spaces`: 401. The API port keeps accepting operators' tokens only |
| `…givenAnOperatorsToken_whenCheckedAsAPersons_thenRefused` | `userTokens.subject(Tokens.forOperator("andrew", "andrew"))` throws |
| `…givenAPersonsToken_whenChecked_thenItsSub` | `subject(Tokens.forUser("eric", "eric"))` is the `sub` the token's payload holds |
| `ArchitectureTest.givenCodebase_whenAnalyzed_thenNoJwtDecoderBeanIsDeclared` | no method of the backend annotated `@Bean` answers a `JwtDecoder` |

- [ ] **Step 2: Run them to see them fail**

Run: `./gradlew :apps:backend:test --tests '*UserToken*' --tests '*TokenIntegrationTest' --tests '*ArchitectureTest'`
Expected: FAIL to compile.

- [ ] **Step 3: Implement.** The checks, as the pods make them (`libs/identity` `SecurityConfig`): an RS256
  signature from the issuer's keys (`jwkSetUri` when it is set, else discovered from the issuer, at the first token
  and not at start, so the backend starts while the provider is away); `iss` exactly the issuer; `aud` containing
  `aisolate`; `exp` and `nbf` with 60 seconds of skew; a non-blank string `sub`
  (`SecurityConfig.subjectRequired()`). **The decoder is a private field, never a bean:** Spring Boot's decoder for
  the API port is `@ConditionalOnMissingBean(JwtDecoder.class)`, and a second bean would take its place.

- [ ] **Step 4: Run the tests** → PASS, all sixteen token cases included.

- [ ] **Step 5: Commit**

```bash
git add apps/backend conformance/README.md
git commit -s -m "feat(backend): a person's token is checked against the users' identity provider"
```

### Task 8: The ticket

**Touches a guarantee:** yes, authorization: the ticket is what lets an append name a person. **Implementer:**
Fable 5.2.

**Files:**
- Create: `apps/backend/…/domain/conversation/ConversationTicket.java`, `ConversationException.java`
- Test: `domain/conversation/ConversationTicketTest.java`

**Interfaces:**
- Produces:

```java
/** A refusal of a conversation endpoint: its status and its detail, as AuditException. */
public class ConversationException extends RuntimeException {
  public ConversationException(HttpStatus status, String detail);
  public HttpStatus getStatus();
}

@Component
public class ConversationTicket {
  public static final Duration LIFE = Duration.ofMinutes(30);

  public record Claims(String id, String space, String airlock, String version, String subject,
      String conversation, Instant expires) {}

  public ConversationTicket(AuditProperties audit);
  ConversationTicket(String ingestKey, Clock clock);                                  // tests

  public String issue(String space, String airlock, String version, String subject, String conversation);

  /** @throws ConversationException 403 "ticket refused": malformed, altered, under another key, or expired */
  public Claims verify(String ticket);
}
```

- [ ] **Step 1: Write the failing tests**

```java
@Test
void givenATicketOfTheFirstRelease_whenVerified_thenItsClaims() {
  // Arrange: computed outside this code base, under the ingest key "test-ingest-key"
  String ticket =
      "eyJpZCI6IjAwMDEwMjAzMDQwNTA2MDcwODA5MGEwYjBjMGQwZTBmIiwic3BhY2UiOiJoci1zcGFjZSIsImFpcmxvY2siOiJoci1jb250"
          + "cmFjdHMiLCJ2ZXJzaW9uIjoidjEiLCJzdWIiOiJmM2IwYzQ0Mi05OGZjLTRjMWMtOGI3OS0xZDZmMmE1ZTljMTAiLCJjb252ZXJz"
          + "YXRpb24iOiI5ZjFjMmE3ZS02YjBkLTRjOGUtYTFmMy01ZDJlOGI3YzRhMTAiLCJleHAiOjE3OTYyOTIwMDB9"
          + ".bzi5wH2nu-bbb6nWqr7GkKUq2uuOSHn3dQRiIFHwrqw";
  Clock before = Clock.fixed(Instant.parse("2026-12-03T09:59:59Z"), ZoneOffset.UTC);

  // Act
  Claims claims = new ConversationTicket("test-ingest-key", before).verify(ticket);

  // Assert
  assertThat(claims).isEqualTo(new Claims("000102030405060708090a0b0c0d0e0f", "hr-space", "hr-contracts", "v1",
      "f3b0c442-98fc-4c1c-8b79-1d6f2a5e9c10", "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10",
      Instant.parse("2026-12-03T10:00:00Z")));
}
```

| Test | Asserts |
|---|---|
| `givenATicket_whenVerified_thenWhatWasIssued` | every claim; `expires` is the clock's now plus 30 minutes; `id` matches `[0-9a-f]{32}`; two tickets have two ids |
| `givenATicketAtItsExpiry_whenVerified_thenRefused` | valid one second before `expires`; 403 `ticket refused` at `expires` and after (the vector above, at 10:00:00) |
| `givenAnAlteredTicket_whenVerified_thenRefused` | one character changed in the payload; one in the signature; another ticket's payload under this signature; the payload re-encoded with `"sub"` changed |
| `givenATicketUnderAnotherIngestKey_whenVerified_thenRefused` | |
| `givenNoTicket_whenVerified_thenRefused` | `null`, `""`, `"a"`, `"a.b.c"`, `"é.é"`, 5,000 letters |
| `givenAnIngestToken_whenVerifiedAsATicket_thenRefused` | `AuditIngestToken.of(key, "hr-space", "hr-contracts", "v1")`, and a payload signed with the ingest key itself |
| `givenAnAwkwardSubject_whenIssued_thenItComesBackWhole` | `auth0\|abc`, `a.b`, `jürgen@例え.example`, 1,024 bytes |
| `givenARefusedTicket_whenRefused_thenTheMessageHoldsNoTicket` | |

- [ ] **Step 2: Run** `./gradlew :apps:backend:test --tests '*ConversationTicketTest'` → FAIL to compile.
- [ ] **Step 3: Implement** C3. The signatures are compared with `MessageDigest.isEqual`. With a blank ingest key
  `issue` throws `IllegalStateException` and `verify` refuses: no ingest token matches then either.
- [ ] **Step 4: Run the test** → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat(backend): the ticket an append stores a question with"`.

### Task 9: Open and append on the ingest port

**After:** Task 3, Task 5, Task 6, Task 7, Task 8

**Touches a guarantee:** yes: authorization, and what is stored in clear. **Implementer:** Fable 5.2.

**Files:**
- Create: `apps/backend/…/domain/conversation/ConversationService.java`,
  `apps/backend/…/application/ConversationIngestController.java`
- Modify: `apps/backend/…/infrastructure/audit/AuditIngestPort.java` (the filter, the paths, the class comment),
  `apps/backend/…/infrastructure/handler/GlobalExceptionHandler.java`,
  `apps/backend/src/test/java/…/ArchitectureTest.java` (the two rules that name `AuditIngestController` name
  `ConversationIngestController` too)
- Test: `application/ConversationIngestIntegrationTest.java`, `application/AuditIntegrationTest.java` (its 404 rows)

**Interfaces:**
- Consumes: `AirlockRepository.find(id)`, whose `spaceId()` is compared with the body's space (a pod's airlock
  name is the backend's airlock id), and `Airlock.conversations()` (Task 3); `ConversationRepository`,
  `ConversationSeal`, `ConversationProperties` (Task 5); `MemoryKeys.of` (Task 6); `UserTokens.subject` (Task 7);
  `ConversationTicket`, `ConversationException` (Task 8); `AuditIngestToken.matches`
- Produces:

```java
// AuditIngestPort
public static final String CONVERSATIONS_PATH = "/v1/conversations";   // POST …/open and POST …/exchanges, here alone

@Service
public class ConversationService {
  static final int RECALLED = 20;
  static final int MAX_QUESTION_BYTES = 16_384;

  public record OpenRequest(String space, String airlock, String version, String conversation) {}
  public record Question(String text, Instant at) {}
  public record Opened(String conversation, List<Question> questions, String ticket) {}
  public record AppendRequest(String ticket, Instant at, String traceId, String question) {}
  public record Appended(long position, boolean repeat) {}

  /** C2; ingestToken and userToken null without one. */
  public Opened open(String ingestToken, String userToken, OpenRequest request);
  /** C4. */
  public Appended append(String ingestToken, AppendRequest request);
}
```

  The JSON is snake case (`trace_id`), unknown keys ignored. Both answers carry `Cache-Control: no-store`.

- [ ] **Step 1: Write `ConversationIngestIntegrationTest`**: `@SpringBootTest` on a random port with
  `BackendTestConfig`, reaching the ingest connector as `AuditIntegrationTest` does. It makes, through the API, a
  space and two airlocks that keep conversations and one that keeps none, each with the versions `v1` and `v2`. The
  people are `Tokens.forUser("eric", "eric")` and `Tokens.forUser("ivy", "ivy")`; an ingest token is
  `AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1")`. A `@TestConfiguration` puts a
  `@Primary` `KeyService` before `SecretKeyService` that throws `KeyServiceUnavailableException` while a flag is set.
  `QUESTION` is `"What is my notice period? ZXQJ-7731"`.

| Test | Asserts |
|---|---|
| `givenAnExchangeStored_whenTheConversationIsOpenedAgain_thenItsQuestionAndItsTime` | open: 200, no questions, a ticket; append: 201 `{"position":1}`; open again: `questions` is `[{"text": QUESTION, "at": the append's}]` |
| `givenAnotherConversation_whenOpened_thenNoQuestions` | another id, and none named when one was |
| `givenAnotherPerson_whenTheSameIdIsOpened_thenNoQuestions` | ivy, eric's id |
| `givenAnotherAirlock_whenTheSameIdIsOpened_thenNoQuestions` | the second airlock, with its own ingest token |
| `givenNoConversationNamed_whenStored_thenUnderDefault` | the open's `conversation` is `default`, and so is the row's `conversation_id` |
| `givenTwentyFiveExchanges_whenOpened_thenTheLastTwentyOldestFirst` | |
| `givenAnOpenThatFails_whenAnswered_thenItsStatusAndNoText` | one parameterized test over C2's table: no `Authorization` 401; a conversation `short` 400; `v2`'s token for a body naming `v1` 403; the other airlock's token 403; the airlock that keeps none 409; an airlock that does not exist, under a token derived for it, 409; no `AIsolate-User-Token` 401; an operator's token 401; `not.a.token` 401. Each body lacks `ZXQJ-7731`, stored before in the same conversation |
| `givenTwoFailingChecks_whenOpened_thenTheEarlierAnswers` | a wrong ingest token on the airlock that keeps none: 403; a refused person's token on it: 409 |
| `givenTheKeyServiceIsDown_whenANewPersonOpens_then503AndNoKey` | `key service unavailable`; no `person_keys` row for the person |
| `givenAFirstOpen_whenAnswered_thenThePersonHasAMemoryKeyAndNoConversation` | one `memory` row, no `audit-text` row; `conversations` has no row: the first append makes it |
| `givenATicketThatStored_whenAppendedAgain_then200WithTheSamePosition` | 201 then 200, both `{"position":1}`; one row |
| `givenAnAppendThatFails_whenAnswered_thenItsStatusAndNothingStored` | over C4's table: no token 401; a ticket with one character changed 403; a ticket issued 31 minutes ago 403; `v2`'s token with `v1`'s ticket 403; a blank question 400; 16,385 bytes 400; no `at` 400 |
| `givenAQuestionOf16384Bytes_whenAppended_thenStored` | 201, and it opens again whole |
| `givenThePersonsTokenIsGone_whenAppended_thenStored` | an append with no `AIsolate-User-Token`, and one with `not.a.token` in it: 201 |
| `givenKeepSwitchedOffSinceTheOpen_whenAppended_then409AndNothingStored` | |
| `givenTheConversationWasDeletedSinceTheOpen_whenAppended_thenMadeAgainWithThatExchangeAlone` | 201 `{"position":1}`, one exchange |
| `givenTwelveAppendsAtOnce_whenStored_thenPositionsOneToTwelve` | twelve tickets, twelve threads released together: twelve rows, positions 1 to 12, each once |
| `givenTheSameTicketTwiceAtOnce_whenStored_thenOnce` | two threads, one ticket: one 201 and one 200, or two 200 after a 201; one row |
| `givenAKnownQuestion_whenStored_thenNoTableHoldsItInClear` | for `conversations`, `conversation_exchanges`, `conversation_events` and `person_keys`: no row's `row_to_json(t)::text` and no `bytea` column, read as bytes, holds `ZXQJ-7731` or `notice period` |
| `givenAnAirlockThatKeepsNone_whenExchangesAreTried_thenTheTablesStayEmpty` | after refused opens and appends: no row for it in either table |
| `givenAStoredQuestionThatDoesNotOpen_whenOpened_thenSkippedAndCounted` | one row's `question` with a byte flipped: the open answers the others; `aisolate.conversations.unreadable` rose by 1 |
| `givenTheApiPort_whenTheConversationEndpointsAreAsked_then404` | `POST /v1/conversations/open` and `…/exchanges` on the API port, with an admin's token |
| `givenAnAnswer_whenRead_thenNoStore` | `Cache-Control: no-store` on the open and on the append |

  A second class in the same file's package, `ConversationBoundsIntegrationTest`, with
  `aisolate.conversations.max-exchanges=3` and `aisolate.conversations.max-per-person=2`:
  `givenFiveExchanges_whenOpened_thenTheNewestThree`, and
  `givenTwoConversations_whenAThirdIsStored_thenTheIdlestIsGone`.

- [ ] **Step 2: Run them to see them fail**

Run: `./gradlew :apps:backend:test --tests '*ConversationIngestIntegrationTest' --tests '*ConversationBoundsIntegrationTest'`
Expected: FAIL to compile.

- [ ] **Step 3: Implement the open:** the checks of C2 in their order; then `last(…, 20)`, each question opened
  with the person's key at its own position; one that does not open is skipped and counted; then a ticket. It
  writes nothing to the conversation tables.

- [ ] **Step 4: Implement the append:** the checks of C4 in their order. The memory key is asked before any
  transaction (`PersonKeyDirectory.getOrCreate` refuses one). Then, in one transaction: `take`; seal the question at
  the slot's position; `insert`; `trim(maxExchanges)`; and, when the position is 1, `evictIdlest(maxPerPerson)`
  sparing this conversation. A `DuplicateKeyException` on the ticket rolls back, so no position is spent, and
  answers the first one's position as a repeat.

- [ ] **Step 5: Wire the port.** The filter of `AuditIngestPort` admits `POST /v1/conversations/open` and
  `POST /v1/conversations/exchanges` on the ingest port, and answers 404 for them on the API port; its class comment
  says the port now takes a person's token, on the open alone. `GlobalExceptionHandler` maps
  `ConversationException` as it maps `AuditException`; the service maps `UserTokenRefusedException`,
  `IdentityProviderUnavailableException` and `KeyServiceUnavailableException` to the statuses of C2.

- [ ] **Step 6: Run** `./gradlew :apps:backend:test` → PASS.

- [ ] **Step 7: Commit**

```bash
git add apps/backend
git commit -s -m "feat(backend): a pod opens a person's conversation and appends to it, on the ingest port"
```

### Task 10: Retention, the admin's erasure and the reset

**After:** Task 3, Task 5

**Touches a guarantee:** yes: who may erase, what the record keeps, and that what must go does go.
**Implementer:** Fable 5.2.

**Files:**
- Create: `apps/backend/…/domain/conversation/ConversationRetention.java`,
  `apps/backend/…/application/ConversationController.java`
- Modify: `apps/backend/…/domain/conversation/ConversationRepository.java`,
  `apps/backend/…/domain/space/SpaceService.java`, `SpacesDeletedDTO.java`, `application.properties`
- Test: `domain/conversation/ConversationRetentionIntegrationTest.java`,
  `application/ConversationErasureIntegrationTest.java`, `application/SpacesResetIntegrationTest.java`,
  `application/AccessIntegrationTest.java`

**Interfaces:**
- Consumes: `ConversationRepository`, `ConversationProperties.retentionInForce` (Task 5); `Airlock.conversations()`
  (Task 3); `Access.ADMIN`; `Creator.of`
- Produces:

```java
// ConversationRepository
public record Counts(int conversations, int exchanges) {}
public record Place(String space, String airlock) {}

public Counts deleteIdle(String space, String airlock, Instant before);     // last_exchange_at before it
public Counts deleteOutside(Collection<Place> keeping);                     // every conversation of any other place
public Counts erase(String subject, String space, String airlock);          // space, airlock: null for any
public Counts deleteAll();
/** One row of conversation_events, written as aisolate_audit_writer. */
public void recordErasure(String actor, String subject, String space, String airlock, Counts counts);

@Component
public class ConversationRetention {
  @Scheduled(initialDelay = 0, fixedDelayString = "${aisolate.conversations.retention-interval:PT6H}")
  public void run();
  /** The install's clean slate. */
  public Counts dropAll();
}

// ConversationController, on the API port
@DeleteMapping("/v1/conversations")
@PreAuthorize(Access.ADMIN)
public Counts erase(@RequestParam String subject, @RequestParam(required = false) String space,
    @RequestParam(required = false) String airlock, @AuthenticationPrincipal Jwt jwt);
// 200 {"conversations": 2, "exchanges": 41}

// SpacesDeletedDTO gains `int conversations`, after `versions`
```

- [ ] **Step 1: Write the failing tests.** The retention test ages rows with
  `UPDATE conversations SET last_exchange_at = now() - interval '31 days'`.

| Test | Asserts |
|---|---|
| `givenAConversationIdleLongerThanTheInstallsDays_whenRetentionRuns_thenRemovedWithItsExchanges` | idle 31 days goes; idle 29 days stays |
| `givenAnAirlockWithItsOwnDays_whenRetentionRuns_thenThoseApply` | `retention_days` 7: idle 8 days goes, idle 6 stays |
| `givenAnAirlockAskingForMoreThanTheCap_whenRetentionRuns_thenTheCapApplies` | `retention_days` 365: idle 91 days goes, idle 89 stays |
| `givenKeepSwitchedOff_whenRetentionRuns_thenAllOfItsConversationsGo` | also the ones stored a minute ago |
| `givenAnAirlockThatNoLongerExists_whenRetentionRuns_thenItsConversationsGo` | |
| `givenConversationsRemoved_whenRetentionRan_thenTheAuditTrailIsUntouched` | the count of `audit_events` is as before |
| `givenAnAdmin_whenAPersonsConversationsAreErased_thenTheCountsAndTheRecord` | 200 with the counts; the person's rows are gone and another person's stay; one `conversation_events` row: `actor` the admin's username, `action` `erased`, `subject`, `space` and `airlock` `NULL`, the counts |
| `givenASpaceAndAnAirlock_whenErased_thenOnlyThere` | the person's conversations elsewhere stay; the row names both |
| `givenNothingToErase_whenErased_thenZerosAndStillARecord` | `{"conversations":0,"exchanges":0}` and one row |
| `givenNoSubject_whenErased_then400AndNoRecord` | absent and blank |
| `givenAnErasure_whenRecorded_thenTheRowHoldsNoText` | after erasing conversations that held `ZXQJ-7731`: the row's `row_to_json` lacks it |
| `givenAnErasure_whenDone_thenThePersonsMemoryKeyStays` | the `memory` row is as before |
| `AccessIntegrationTest`: the developer of the space, the auditor and the guest | 403 each, nothing removed, no record; without a token 401 |
| `givenTheIngestPort_whenTheErasureIsAsked_then404` | |
| `SpacesResetIntegrationTest.givenConversations_whenTheInstallIsReset_thenNoneIsLeft` | both tables are empty; the answer's `conversations` is their number; `conversation_events` keeps its rows |

- [ ] **Step 2: Run them to see them fail** → FAIL to compile.
- [ ] **Step 3: Implement.** `run()` reads every airlock, and for each that keeps conversations removes those idle
  longer than `retentionInForce` of its days; then `deleteOutside` of the places that keep. It logs the two counts
  at INFO when either is above 0. The erasure's actor is `Creator.of(jwt.getClaims()).username()`. The reset calls
  `dropAll()` where it clears the audit trail.
- [ ] **Step 4: Run** `./gradlew :apps:backend:test` → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat(backend): idle conversations go, an admin erases a person's, and the reset removes all"`.

### Task 11: The Java airlock: the conversation on the request, in the exchange and in the audit line

**After:** Task 1

**Touches a guarantee:** yes, the audit trail, and the reference the Python runtime must match.
**Implementer:** Fable 5.2.

**Files:**
- Create: `apps/airlock/…/domain/chat/OpenConversation.java`
- Modify: `apps/airlock/…/application/ChatController.java`, `domain/airlock/AirlockAdmissionService.java`,
  `domain/chat/AgentLoopService.java`, `ChatExchange.java`, `ExchangeAudit.java`, `audit/AuditEvent.java`
- Create: `conformance/cases/conversations/request.json`; Modify: `conformance/cases/audit/audit-event.schema.json`,
  `exchange.json`, `refusal.json`, `error.json`, `tool-error.json`, `conformance/README.md`
- Test: `apps/airlock/src/test/java/…/conformance/ConversationRequestConformanceTest.java`,
  `domain/chat/AuditConformanceTest.java`, `AgentLoopServiceTest.java`, `HandlerChainTest.java`,
  `domain/airlock/AirlockAdmissionServiceTest.java`

**Interfaces:**
- Consumes: `Conversation`, `PastQuestion`, `Exchange.conversation()` (Task 1)
- Produces:

```java
/** One exchange's conversation as the pod holds it: what the handlers see, and how the exchange is recorded. */
public interface OpenConversation {
  /** The id the request named; null when it named none. The audit line's. */
  String requested();

  /** What a handler sees: the requested id or "default", and the earlier questions. */
  Conversation view();

  /** After the audit line, for an exchange that was answered. Never throws. */
  void record(Instant at, String traceId, String question);

  /** An airlock that keeps none: empty, and nothing is recorded. */
  static OpenConversation none(String requested);
}

// ChatController
public static final String CONVERSATION_ID = "[A-Za-z0-9_-]{8,64}";
public record ChatRequest(@NotBlank @Size(max = MAX_QUESTION_LENGTH) String message,
    @Pattern(regexp = CONVERSATION_ID) String conversation) {}

// AirlockAdmissionService.admit(spaceId, airlockId, version, jwt, question, conversation)
// AuditEvent: `String conversation` after `client`; AuditEvent.refusal(…, user, client, conversation, question, …)
// AgentLoopService.answerUserMessage(airlock, userMessage, manager, client, OpenConversation conversation, eventSink)
// AgentLoopService.collectAnswer(airlock, userMessage, manager, client, OpenConversation conversation)
```

  Until Task 12 the controller passes `OpenConversation.none(request.conversation())`.

- [ ] **Step 1: Write the cases.** `request.json`: `description` and `cases`, each with `body` (the request's body
  as text) and `expect`: `{"status": 400}`, or `{"conversation": <the audit line's value>}`.

| Case | `body`'s `conversation` | `expect` |
|---|---|---|
| `absent` | no such key | `null` |
| `null` | `null` | `null` |
| `a-uuid` | `"9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10"` | itself |
| `eight` | `"abcdEF_-"` | itself |
| `sixty-four` | 64 times `a` | itself |
| `seven`, `the-default` | `"abcdefg"`, `"default"` | 400 |
| `sixty-five` | 65 times `a` | 400 |
| `empty`, `a-space`, `a-slash`, `an-accent` | `""`, `"abcd efgh"`, `"abcd/efgh"`, `"abcdéfgh"` | 400 |
| `a-newline-at-the-end` | `"abcdefgh\n"` | 400: the whole value must match |
| `a-list`, `an-object` | `["abcdefgh"]`, `{"id":"abcdefgh"}` | 400 |
| `a-number` | `12345678` | `"12345678"`: Jackson reads a scalar into a string, as it does for `message` |
| `a-fraction`, `a-boolean` | `12345678.5`, `true` | 400: `12345678.5` holds a dot, `true` has four letters |
| `a-blank-message` | a valid id beside `"message": " "` | 400 |

  The three scalar cases are the Java runtime's to decide, as the conformance README says: when its runner shows
  another reading, write that reading into the case and name it in the commit.

  The schema gains, after `client`, in `properties` and in `required`:
  `"conversation": {"type": ["string", "null"], "pattern": "^[A-Za-z0-9_-]{8,64}$", "description": "The conversation the chat request named; null when it named none. The client's own id: it holds no text."}`,
  and its description's list of keys names it. `exchange.json` and `refusal.json` carry
  `"conversation":"9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10"`; `error.json` and `tool-error.json` carry `null`.

- [ ] **Step 2: Write the failing tests**

| Test | Asserts |
|---|---|
| `ConversationRequestConformanceTest` (one parameterized test over the cases, the served airlock with a scripted model and `AuditCapture`) | 400 and no audit line and no model call; or 200 and the one line's `conversation` |
| `AuditConformanceTest` (as it stands) | the four examples are written back byte for byte, in the schema's order |
| `AirlockAdmissionServiceTest.givenARefusedRequestThatNamedAConversation_whenRefused_thenTheLineNamesIt` | and `null` when it named none |
| `AgentLoopServiceTest.givenAnAnsweredExchange_whenFinished_thenRecordedOnceWithItsStartItsTraceAndItsQuestion` | a recording `OpenConversation`: one call; `at` is the line's `ts`; the question as typed; the line was handed to the audit log before |
| `…givenAnIDontKnow_whenFinished_thenRecorded` | |
| `…givenAnExchangeThatEndsInAnError_whenFinished_thenNotRecorded` | one parameterized test: no model endpoint, the model unavailable, the deadline, a failure in the loop |
| `…givenARecordThatThrows_whenFinished_thenTheAnswerStands` | a `record` that throws: the events are as without it, and the log names the exception's class alone |
| `HandlerChainTest.givenAConversation_whenAHandlerRecalls_thenItSeesItsIdAndItsQuestions` | a memory handler reads `exchange.conversation()`: the view's id and questions, in `recall` and in `remember` |

- [ ] **Step 3: Run them to see them fail**

Run: `./gradlew :apps:airlock:test --tests '*ConversationRequestConformanceTest' --tests '*AuditConformanceTest' --tests '*AgentLoopServiceTest' --tests '*HandlerChainTest' --tests '*AirlockAdmissionServiceTest'`
Expected: FAIL to compile.

- [ ] **Step 4: Implement.** `ChatExchange` takes the view in its constructor and answers it from
  `conversation()`. `AgentLoopService` records in its `finally`, after `auditLog.record(line)`, when the line's
  outcome is `ANSWERED` or `DONT_KNOW`, with the exchange's start, the trace id and the message; it catches what
  `record` throws. `remember` is still called on every memory handler.

- [ ] **Step 5: Run** `./gradlew :apps:airlock:test` → PASS. `./gradlew pythonTest` fails on the audit examples
  until Task 14: that is expected, and the two tasks land in one merge request.

- [ ] **Step 6: Commit**

```bash
git add apps/airlock conformance
git commit -s -m "feat(airlock): a chat request names a conversation, and the audit line carries it"
```

### Task 12: The Java airlock: where a conversation is kept

**After:** Task 1, Task 2, Task 11

**Touches a guarantee:** yes: the person's token leaves the pod for a second destination, and a second class reads
its value. **Implementer:** Fable 5.2.

**Files:**
- Create: `apps/airlock/…/infrastructure/conversation/ConversationsFactory.java`, `InProcessConversations.java`,
  `BackendConversations.java`
- Modify: `apps/airlock/…/infrastructure/config/AirlockProperties.java`,
  `apps/airlock/src/main/resources/application.properties`, `apps/airlock/…/application/ChatController.java`,
  `apps/airlock/src/test/java/…/ArchitectureTest.java`
- Create: `conformance/cases/conversations/pod.json`; Modify: `conformance/README.md`
- Test: `infrastructure/conversation/InProcessConversationsTest.java`,
  `conformance/ConversationsPodConformanceTest.java`, `application/ConversationChatIntegrationTest.java`,
  `support/ConversationBackendStub.java`

**Interfaces:**
- Consumes: `OpenConversation` (Task 11); `AirlockDefinition.keepsConversations()` (Task 2); `Conversation.of`
  (Task 1); C2, C4, C6, C7
- Produces:

```java
// AirlockProperties gains `@DefaultValue Conversations conversations`
/** url: the backend's conversation endpoints, …/v1/conversations; blank: none, the pod's own memory */
public record Conversations(String url) {}

@Component
public class ConversationsFactory {
  /** C6: none, the pod's own memory, or the backend. */
  public OpenConversation openFor(AirlockDefinition airlock, Jwt jwt, String requested);
}

public final class InProcessConversations {
  static final int MAX_CONVERSATIONS = 1_000;
  public OpenConversation open(String subject, String requested);
}

public final class BackendConversations {
  public record Waits(Duration connect, Duration open, Duration append, List<Duration> pauses) {
    public static final Waits DEFAULT = new Waits(Duration.ofSeconds(2), Duration.ofSeconds(3),
        Duration.ofSeconds(3), List.of(Duration.ofMillis(200), Duration.ofSeconds(1)));
  }
  /** tokenFile: the version's ingest token, read for every call, as AuditSink reads it. */
  public BackendConversations(URI base, Path tokenFile, MeterRegistry meters, Waits waits);
  public OpenConversation open(AirlockDefinition airlock, Jwt jwt, String requested);
}
```

  `aisolate.conversations.url=${AISOLATE_CONVERSATIONS_URL:}`. A URL without `aisolate.audit.token-file` stops the
  pod at start, naming both variables.

- [ ] **Step 1: Write the cases.** `pod.json` holds `airlock` (`{"space":"hr-space","id":"hr-contracts",
  "version":"v1"}`), `ingest_token` (`"ingest-token-v1"`), `user_token` (`"person.token.value"`), `subject`
  (`"u-1"`), and `cases`. A case: `keep`, `backend` (whether the URL is set), `requested`, `open` (what the stub
  answers: `{"status","body"}`, `"unreachable"` or `"hangs"`), `record` (`null`, or `{"at","trace_id","question"}`),
  `append` (the stub's status for each attempt), and `expect`: `open_request` (`null`, or its path, the three
  headers of C2 and its body), `view` (`{"id","questions"}`), `append_requests` (each with its path and body; the
  runner also asserts each carries the ingest token and no `AIsolate-User-Token`), and `metrics` (the labels of C7
  that rose by one). The runner gives the pod waits of 200 ms.

| Case | Given | Expect |
|---|---|---|
| `keep-off-backend-set` | `keep` false, a URL, an id | no request; `view` `{id, []}`; a record sends nothing |
| `keep-off-none-named` | `keep` false, none named | `view.id` is `default` |
| `opened` | the stub answers 200 with two questions and a ticket | the request of C2, exactly; `view` holds both, oldest first, with their times; `opens{result=opened}` |
| `none-named` | none named; the stub answers `"conversation":"default"` | the open's body has no `conversation` key; `view.id` is `default` |
| `more-than-twenty` | the stub answers 25 questions | `view` holds the last 20 |
| `recorded` | `opened`, then a record; the stub answers 201 | one append: the ticket, `at`, `trace_id`, `question`; `appends{result=stored}` |
| `no-trace` | a record whose `trace_id` is `null` | the body carries `"trace_id":null` |
| `open-401` | the stub answers 401 | empty `view` under the requested id; a record sends nothing; `opens{result=refused}` |
| `open-409`, `open-503`, `open-500` | those statuses | the same, with `result=unavailable` |
| `open-unreachable` | nothing listens | the same |
| `open-hangs` | the stub never answers | the same, within one second |
| `open-no-ticket`, `open-not-json` | 200 with `{"questions":[]}`; 200 with `<html>` | the same |
| `append-twice-503` | 503, 503, 201 | three appends with one body; `appends{result=stored}` once |
| `append-three-times-503` | 503, 503, 503 | three appends; `appends{result=failed}` once |
| `append-403`, `append-409`, `append-400` | that status | one append; `failed` |
| `append-200` | 200 | one append; `stored` |
| `append-unreachable` | the stub stops after the open | three attempts; `failed` |

  And `in_process`, for `keep` true without a URL: `steps`, each `{"open": {"subject","requested"}, "expect_view"}`
  or `{"record": {…}}` on the conversation last opened, with `expect_requests` `0` for the whole script: a first
  open is empty; after a record the same subject and id sees the question with its time; another id sees none;
  another subject under the same id sees none; none named is `default`, apart from every named one; after 25 records
  an open sees the last 20.

- [ ] **Step 2: Write the failing tests**

| Test | Asserts |
|---|---|
| `ConversationsPodConformanceTest` | every case of `pod.json`, against a stub on `com.sun.net.httpserver.HttpServer` |
| `InProcessConversationsTest.givenAThousandAndOneConversations_whenTheLastIsRecorded_thenTheIdlestIsGone` | the one whose last record is oldest; an open alone does not make a conversation less idle |
| `…givenEightRecordsAtOnce_whenOpened_thenAllEight` | eight threads, one conversation |
| `ConversationChatIntegrationTest.givenAConversation_whenTheSecondQuestionIsAsked_thenTheModelIsToldTheFirst` | the served airlock with a scripted model, a memory handler that adds the conversation's questions as context, and `ConversationBackendStub`, which keeps C2 and C4 in memory by the `sub` of the token it is handed: the second request's prompt holds the first question |
| `…givenAnotherConversation_whenAsked_thenNothingOfTheFirst` | another id; and none named |
| `…givenAnotherPerson_whenTheyAskUnderTheSameId_thenNothingOfTheFirst` | a second user's token |
| `…givenThePodStartedAgain_whenTheConversationGoesOn_thenTheFirstQuestionIsStillThere` | a second context on the same stub |
| `…givenAnAirlockThatKeepsNone_whenAsked_thenTheBackendIsNotCalled` | the stub saw no request; the handler saw the request's id and no question |
| `…givenTheBackendIsDown_whenAsked_thenTheAnswerAllTheSame` | 200 as JSON and as a stream, with the stub stopped |
| `…givenAnExchange_whenItRan_thenThePersonsTokenWentToTheOpenAlone` | the stub's open carried it; the append did not; the captured log holds neither the token nor the conversation's id nor the question |
| `ArchitectureTest.givenCodebase_whenAnalyzed_thenOnlyTheMcpClientAndTheConversationClientReadTheTokenValue` | `getTokenValue` is called by `McpSyncToolClient` and `BackendConversations` and by no other class |

- [ ] **Step 3: Run them to see them fail** → FAIL to compile.

- [ ] **Step 4: Implement** C6 and C7 with `java.net.http.HttpClient`, as `AuditSink` uses it. The open's answer is
  read leniently: unknown keys are ignored. The pod's own memory is keyed by subject and id, holds 20 questions a
  conversation and 1,000 conversations, and evicts the one whose last record is oldest. `ChatController` calls
  `conversations.openFor(airlock, jwt, request.conversation())` after the admission and hands the result on.

- [ ] **Step 5: Run** `./gradlew :apps:airlock:test` → PASS.

- [ ] **Step 6: Commit**

```bash
git add apps/airlock conformance
git commit -s -m "feat(airlock): a kept conversation is opened at the backend and each answered exchange appended"
```

### Task 13: The controller hands the pod its endpoint

**Touches a guarantee:** no. **Implementer:** Opus 5.5.

**Files:**
- Modify: `apps/controller/…/render/ControllerProperties.java`, `Renderer.java`
- Test: the renderer's tests, beside those of `AISOLATE_AUDIT_URL`

**Interfaces:**
- Produces: `ControllerProperties.Conversations(String url)` under `aisolate.controller.conversations`, null or
  blank for none; the airlock container's `AISOLATE_CONVERSATIONS_URL`.

- [ ] **Step 1: Write the failing tests:** with `conversations.url` and the audit enabled, a version's airlock
  container carries `AISOLATE_CONVERSATIONS_URL` with that value, and its MCP server container and the discovery
  pods do not; without the URL (headless) no container carries it; with the URL and the audit disabled none does,
  since no ingest token is mounted then; the airlock pod's NetworkPolicy is as before: the backend's port 8085 is
  already its egress when the audit is enabled.
- [ ] **Step 2: Run** `./gradlew :apps:controller:test` → FAIL on the new tests.
- [ ] **Step 3: Implement**, beside `buildAuditEnv`.
- [ ] **Step 4: Run** `./gradlew :apps:controller:test` → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat(controller): an airlock pod is told where conversations are kept"`.

### Task 14: The Python airlock

**After:** Task 1, Task 2, Task 11, Task 12

**Touches a guarantee:** yes: the same token forwarding and the same audit line, in the second runtime.
**Implementer:** Fable 5.2.

**Files:**
- Create: `apps/airlock-python/src/aisolate_airlock/conversations.py`
- Modify: `apps/airlock-python/src/aisolate_airlock/app.py`, `exchange.py`, `audit.py`, `__main__.py`
- Test: `apps/airlock-python/tests/conformance/test_conversations.py`, `tests/conformance/test_audit.py`,
  `tests/test_in_process_conversations.py`, `tests/test_chat.py`, `tests/test_handlers.py`, `tests/support.py`

**Interfaces:**
- Consumes: `request.json`, the audit examples (Task 11); `pod.json` (Task 12); `Conversation`, `PastQuestion`
  (Task 1); `Airlock.keeps_conversations` (Task 2)
- Produces, in `aisolate_airlock.conversations`:

```python
ID = re.compile(r"[A-Za-z0-9_-]{8,64}", re.ASCII)            # used with fullmatch

class OpenConversation(Protocol):
    requested: str | None
    view: Conversation
    async def record(self, at: datetime, trace_id: str | None, question: str) -> None: ...   # never raises

def none(requested: str | None) -> OpenConversation

class InProcessConversations:
    MAX_CONVERSATIONS = 1_000
    def open(self, subject: str, requested: str | None) -> OpenConversation

class BackendConversations:
    def __init__(self, url: str, token_file: str, connect: float = 2.0, open_wait: float = 3.0,
                 append_wait: float = 3.0, pauses: tuple[float, ...] = (0.2, 1.0)) -> None
    async def open(self, airlock: Airlock, user_token: str, requested: str | None) -> OpenConversation

class Conversations:
    """C6: none, the pod's own memory, or the backend."""
    def __init__(self, url: str | None, token_file: str | None) -> None
    async def open_for(self, airlock: Airlock, subject: str, user_token: str, requested: str | None) -> OpenConversation
```

  `create_app(…, conversations: Conversations | None = None)`; `AgentLoop.answer_user_message(…, conversation)`
  and `collect_answer(…, conversation)`; `audit.refusal(…, user, client, conversation, question, …)`.

- [ ] **Step 1: Write the failing tests:** `test_conversations.py` runs `request.json` through the Starlette app
  (400, or the one audit line's `conversation`) and `pod.json` against a stub server; `test_audit.py` passes on the
  four examples as it stands; `test_in_process_conversations.py` (unit) has the two in-process tests of Task 12;
  `test_chat.py` has the seven integration tests of Task 12 under their Python names, with a twin of
  `ConversationBackendStub` in `tests/support.py`; `test_handlers.py` gains
  `test_given_a_memory_with_recall_only_when_an_exchange_ends_then_nothing_fails` and
  `test_given_a_memory_that_remembers_when_an_exchange_ends_then_it_is_still_called`.
- [ ] **Step 2: Run** `cd apps/airlock-python && uv run pytest` → FAIL on the new tests and on the audit examples.
- [ ] **Step 3: Implement.** `_message` gives way to a function that reads both fields and coerces a scalar
  `conversation` as it coerces `message`. The line's `conversation` sits after `client`. `remember` is called on a
  handler that has one. The record runs in `answer_user_message`'s `finally`, after the audit line, for the
  outcomes `answered` and `dont_know`. The counters and the three log lines are C7's. `__main__` reads
  `AISOLATE_CONVERSATIONS_URL` and refuses a URL without `AISOLATE_AUDIT_TOKEN_FILE`, as the Java pod does.
- [ ] **Step 4: Run** `./gradlew pythonTest` → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat(airlock-python): conversations, as the Java airlock keeps them"`.

### Task 15: The eight template handlers *(mechanical: Sonnet 5.5)*

**After:** Task 1, Task 2

**Touches a guarantee:** no. **Implementer:** Sonnet 5.5.

**Files**, for each of `auditor`, `company-hr`, `company-sales`, `hospital`:
- Modify: `apps/cli/src/main/templates/<t>/src/main/java/**/pre_llm/SessionMemory.java`, its `SessionMemoryTest.java`,
  `aisolate.yaml`, `README.md`
- Modify: `apps/cli/src/main/templates-python/<t>/src/*/pre_llm/memory.py`, `tests/pre_llm/test_memory.py`,
  `tests/support/__init__.py`, `aisolate.yaml`, `README.md`

**Interfaces:**
- Consumes: `Conversation`, `PastQuestion`, the Java `FakeExchange(question, conversation)` (Task 1);
  `spec.conversations` (Task 2)
- Produces: the Python fake `FakeExchange(question, conversation=Conversation())`.

- [ ] **Step 1: Rewrite the tests**, the same three in each of the eight:
  `givenFourEarlierQuestions_whenRecalled_thenTheLastThreeOldestFirstEachCutTo200` (a conversation of `first`,
  `second`, `third` and 250 times `x`: the context is exactly
  `The user's recent questions, oldest first: second | third | ` followed by 200 times `x`);
  `givenAnEmptyConversation_whenRecalled_thenNothingIsAdded`;
  `givenARecallWithQuestions_whenAnEmptyConversationFollows_thenNothingOfTheFirst` (the handler holds no state).
  The test of another user's questions goes: the handler no longer holds anyone's.
- [ ] **Step 2: Run** `./gradlew :apps:cli:test pythonTest` → FAIL.
- [ ] **Step 3: Rewrite the handler**, the same in each package:

```java
/**
 * Tells the model the last three questions of this conversation, so that "and what about last year?" makes sense.
 * AIsolate keeps them: sealed, per person and per conversation, when the airlock keeps conversations
 * (spec.conversations.keep in aisolate.yaml); when it does not, nothing is recalled. Each question is cut to its
 * first 200 characters.
 */
@Description("Remember the conversation")
public final class SessionMemory implements ConversationMemory {
  static final int KEEP = 3;
  static final int MAX_QUESTION_LENGTH = 200;

  @Override
  public int order() {
    return 1;
  }

  @Override
  public void recall(Exchange exchange, AIsolateManager aisolate) {
    List<PastQuestion> asked = exchange.conversation().questions();
    List<String> previous =
        asked.subList(Math.max(0, asked.size() - KEEP), asked.size()).stream()
            .map(question -> shorten(question.text()))
            .toList();
    if (!previous.isEmpty()) {
      exchange.addContext("The user's recent questions, oldest first: " + String.join(" | ", previous));
    }
  }

  static String shorten(String question) {
    return question.codePointCount(0, question.length()) <= MAX_QUESTION_LENGTH
        ? question
        : question.substring(0, question.offsetByCodePoints(0, MAX_QUESTION_LENGTH));
  }
}
```

  The Python handler is the same class with `recall` alone, no lock and no dictionary. Each `aisolate.yaml` gains,
  in its Airlock's `spec`:

```yaml
  conversations:               # to stop keeping, write false: left out, the airlock keeps its setting
    keep: true                 # each person's questions, sealed, per conversation
```

  Each README's sentence on `SessionMemory` says: the last three questions of the conversation the request names
  (`"conversation"` in the chat request; without one, the person's default conversation), kept by AIsolate, sealed
  per person, for the airlock's retention; switch `conversations.keep` off and nothing is kept or recalled; run
  without a backend they live in the pod's memory and are gone at a restart.
- [ ] **Step 4: Run** `./gradlew :apps:cli:test pythonTest` → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat(templates): SessionMemory recalls the conversation AIsolate keeps"`.

### Task 16: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 3, Task 4, Task 9, Task 10, Task 11, Task 12, Task 13, Task 14, Task 15

**Touches a guarantee:** no. **Implementer:** Sonnet 5.5. The reviewer checks every sentence against the code.

**Files:** Modify: `docs/api.md`, `docs/security.md`, `docs/concepts.md`, `docs/documents.md`, `docs/develop.md`,
`docs/configuration.md`, `docs/install.md`, `docs/observability.md`, `docs/audit.md`, `docs/integrate.md`,
`docs/python-artifact.md`, `docs/architecture.md`, `docs/compliance.md`, `CONTRIBUTING.md`.

- [ ] **Step 1: Write**, each page in its own voice, from the code and from C1 to C7:

| Page | Gains |
|---|---|
| `api.md` | The chat request's `conversation` and its rule (C1); the ingest port's two endpoints with their tables (C2, C4), marked as the pods' and no client's; `DELETE /v1/conversations` for the admin, its parameters, its answer and its record |
| `security.md` | The ingest port now takes a person's token, on the open alone, and the backend checks it against the users' identity provider; the backend's egress to that provider; sealing per person and what stays readable (who has conversations in which airlock, their ids, times and counts); the residual risks of the design's section 14 that hold from this plan on: the backend can open anyone's conversations, the developer's code shares the pod, the text is unsealed between pod and backend, a memory key that no longer opens is replaced, and a backend started on a wrong master key does so for each person who asks |
| `concepts.md` | The conversation: per person, per airlock, per id; questions recalled, never answers; off unless the airlock says so |
| `documents.md` | `spec.conversations` in the Airlock, with `keep` and `retentionDays`, in the example documents too |
| `develop.md` | `exchange.conversation()` in Java and Python; `recall` decides what the model is told; `remember` is optional; a handler sees the conversation in use and nothing else; the fakes' preload |
| `configuration.md` | The pod's `AISOLATE_CONVERSATIONS_URL`; the backend's six new variables with their defaults |
| `install.md` | `platform.conversations.*`; the definitions in `crds/` are applied with an upgrade, since Helm installs them on the first install only, and until then no airlock keeps anything; a removed row can survive, sealed, in a database backup beside its wrapped key, and how long backups live is the operator's decision; the master key's loss makes every conversation unrecoverable |
| `observability.md` | The four series of C7 and the three log lines; that none carries text or an id |
| `audit.md` | The line's `conversation`; that removing a conversation removes no line |
| `integrate.md` | A caller that names no conversation shares the person's default one; one that wants several names each |
| `python-artifact.md` | A `@memory` class needs `recall` only |
| `architecture.md` | The conversation tables among what the backend's database keeps; the pod's second call to the ingest port |
| `compliance.md` | Row C11: passages come from the project's handlers, the earlier questions from AIsolate's store, sealed per person; the rows on disclosure and on retention name the conversations, their retention and the admin's erasure |
| `CONTRIBUTING.md` | The vocabulary gains **conversation** (a person's exchanges with one airlock under one id, the client's own) |

- [ ] **Step 2: Check** that no page still says AIsolate stores nothing about a conversation
  (`grep -rn "stores nothing" docs libs/sdk libs/sdk-python`), and that the words "application", "app" and "turn"
  were not added.
- [ ] **Step 3: Commit** `git commit -s -m "docs: conversations: the request, the setting, the store and its limits"`.

### Task 17: The chart, in its own merge request

**After:** Task 5, Task 7, Task 13

**Touches a guarantee:** yes: the backend's NetworkPolicy gains an egress. **Implementer:** Fable 5.2.

Work in the chart's repository, `aisolate/charts/aisolate`, on its existing clone, on a branch
`feat/conversation-memory` off its `origin/main`. That clone is shared: fetch, and check it is clean and idle first;
when it is not, stop and ask. Read its `CONTRIBUTING.md` first.

**Files (in the chart's repository):**
- Modify: `chart/values.yaml`, `chart/templates/platform/backend/deployment.yaml`,
  `chart/templates/platform/backend/networkpolicy.yaml`, `chart/templates/platform/controller/_settings.tpl`,
  `tests/chart/verify-render-invariants.sh`, `chart/README.md`, `chart/Chart.yaml` (`version`)
- Generated by `tests/chart/regenerate.sh`: the parameter table, `chart/values.schema.json`,
  `tests/chart/expected-results/*.yaml`

**Interfaces:**
- Consumes: the backend's variables (Tasks 5 and 7), the controller's setting (Task 13)
- Produces: `platform.conversations.retentionDays` (30), `.maxRetentionDays` (90), `.maxExchanges` (200),
  `.maxPerPerson` (500); the backend's `AISOLATE_USERS_ISSUER_URI` and `AISOLATE_USERS_JWK_SET_URI` from
  `aisolate.identity.issuerUri` and `aisolate.identity.jwkSetUri`; the controller's
  `conversations.url: http://backend.<namespace>.svc:8085/v1/conversations`, empty when headless.

- [ ] **Step 1: Write the invariants**, in `verify-render-invariants.sh`:
  - the backend's Deployment carries the six variables, the four bounds with the values' defaults;
  - `AISOLATE_USERS_ISSUER_URI` is the issuer the controller's settings give the pods, also when the operators have
    an issuer of their own;
  - with `platform.identity.egress` set and `platform.identity.operators.egress` set to another peer, the backend's
    NetworkPolicy has an egress rule to each, on its port; with one provider for both, the rule is there once;
  - the controller's settings name `conversations.url` on port 8085 in the default install, and name none in the
    headless one;
  - no other pod's NetworkPolicy changed.
- [ ] **Step 2: Run** `tests/chart/test.sh` → FAIL at the first new invariant.
- [ ] **Step 3: Implement.** The four values sit beside `platform.audit.retentionMonths`, each with its `## @param`
  line worded as the design's section 17. The backend's egress to the users' identity provider uses the peer the
  pods already use (`aisolate.identity.egress`), rendered as the operators' is; a provider outside the cluster is
  already covered by the public HTTPS rule. The Deployment's comment on the ingest port names the conversations.
- [ ] **Step 4: Regenerate and run:** `README_GENERATOR_BIN=… tests/chart/regenerate.sh`, read the goldens' diff
  (six variables and at most one egress rule on the backend, one setting of the controller, nothing else), then
  `tests/chart/test.sh` → PASS.
- [ ] **Step 5: Commit** `git commit -s -m "feat: conversation memory: the backend's bounds, its way to the users' identity provider, the pods' endpoint"`,
  with `chart/Chart.yaml`'s next `version`. The chart's `crds/` and images move with the release, through
  `scripts/sync-app.sh`, not in this merge request.

### Task 18: The version, the suites, the merge requests and the end-to-end path

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12, Task 13, Task 14, Task 15, Task 16, Task 17

**Touches a guarantee:** yes: it proves on a running install that nothing is stored in clear and that nobody is
handed another person's questions. **Implementer:** Fable 5.2.

**Files:**
- Create: `scripts/e2e-conversations.sh`
- Modify: `gradle.properties` (`version=`)

- [ ] **Step 1: Write `scripts/e2e-conversations.sh`:** bash, `curl`, `jq` and `kubectl`, one `PASS` or `FAIL` line
  a step as the chart's `tests/e2e/run.sh` prints them, the first `FAIL` printing the step's output and exiting 1.
  It takes the install's API and airlock hosts, the kube context and namespace, a space, an airlock and a version
  that keeps conversations and lists `SessionMemory` (a template of Task 15, deployed), two people the airlock
  admits with their passwords, and an admin. `C1` and `C2` are two fresh ids; `Q1` holds a marker made for the run.
  It reads counts from the version's airlock pods' log lines `conversation_opened … questions=<n>` since the step
  began, never text. Steps, each an assertion:
  1. the first person asks `Q1` naming `C1`: 200, and the open logged `questions=0`;
  2. they ask again naming `C1`: `questions=1`;
  3. they ask naming `C2`: `questions=0`;
  4. the second person asks naming `C1`: `questions=0`;
  5. the airlock's pods are restarted (`kubectl rollout restart`, then `rollout status`); the first person asks
     naming `C1`: `questions=2`;
  6. in the backend's database, `conversations` holds three rows for the two people in that airlock, and a
     `pg_dump --data-only` of `conversations`, `conversation_exchanges`, `conversation_events` and `person_keys` does
     not hold the marker;
  7. the audit line of step 2 (`GET /v1/audit/events`, as the admin) has `conversation` equal to `C1`;
  8. the admin erases the first person (`DELETE /v1/conversations?subject=…`): the counts are 2 and 4; the first
     person asks naming `C1`: `questions=0`; the second person's conversation is still there.
- [ ] **Step 2: `shellcheck scripts/e2e-conversations.sh`** → clean.
- [ ] **Step 3: Version and suites.** Rebase on `origin/main`; take the next migration number when `V5` is taken.
  Set `version=` to the number after `origin/main`'s at that moment. Run `./gradlew spotlessCheck test`,
  `./gradlew pythonTest` and `npm run lint && npm run format && npm test && npm run build` → PASS. Commit
  `chore: bump the version to <n>`.
- [ ] **Step 4: The merge requests.** Look at the open merge requests and the running pipelines of
  `aisolate/aisolate` first: merge requests merge one at a time in ascending order with one live pipeline, so push
  only when no other pipeline runs. Push `feat/conversation-memory` and open the merge request; its description
  names the guarantees it touches (what is stored and sealed, the backend's check of a person's token, the ticket,
  the person's token on the ingest port, the audit line's field), decision 2 of this plan, and the chart's merge
  request by its full URL. Push the chart's branch and open its merge request the same way. Neither needs the other
  to merge first: every new variable and setting has a default.
- [ ] **Step 5: Run the end-to-end path** against the install agreed at approval, built from this branch and the
  chart's branch with this repository's `crds/` applied, once for a version built from a Java template and once for
  one built from a Python template → eight `PASS` lines each. Paste both outputs into the merge request.
- [ ] **Step 6: After the merge**, which Federico Cavalieri asks for, link the plan to its merge request
  (`cm progress plan link --mr <url>`) and close the handoff with `cm handoff done H37 --outcome "…"`, naming what
  was delivered and both merge requests' full URLs.

---

## Self-review

- **Coverage of the spec.** §5.1: Tasks 11, 14. §5.2: Tasks 2, 3, 4. §5.3: plan E. §6.1, §6.4: Task 6. §6.2,
  §6.3: plan A. §7.1: Tasks 5, 10. §7.2: Task 5. §7.3: Tasks 5, 9 (the answer's size: plan E). §8.1, §8.3:
  Task 9. §8.2: Task 8. §8.4: plan E. §8.5: Tasks 7, 17. §9.1, §9.2: Tasks 1, 11, 14. §9.3: Tasks 1, 15. §11:
  Task 10 (the counts: plan E). §12: Tasks 12, 14 (history's 404: plan E). §13: Tasks 6, 9, 12, 14. §14: Task 16.
  §15.3 and the audit design's §5.6: Tasks 11, 14. §16: each task's tests; its end-to-end line: Tasks 12, 14, 18.
  §17: Tasks 5, 7, 13, 17. §18: Task 16.
- **Types.** `Conversation`, `PastQuestion` (Task 1); `AirlockDocument.Conversations`, `keepsConversations`
  (Task 2); `ConversationsFormDTO` (Task 3); `ConversationSeal`, `ConversationRepository`, `ConversationProperties`
  (Task 5); `MemoryKeys.InUse` (Task 6); `UserTokens` (Task 7); `ConversationTicket.Claims`,
  `ConversationException` (Task 8); `OpenConversation` (Task 11): each is named once and used under that name.
- **Open at approval:** the install of Task 18; and the three readings a person could want otherwise: decision 1
  (`null`, not an absent key), decision 2 (a memory key that no longer opens is replaced) and decision 19 (the
  resource definition reaches the chart with the release).
