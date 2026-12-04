# Audit Openings Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let an auditor request to read one person's sealed audit lines for a period, an approver approve it, and the
requester read those lines (in the AIsolate UI, through the API and in the exports) until the opening expires, with
every step written to an append-only, hash-chained record.

**Architecture:** Two new tables in the backend: `audit_openings` holds each request's current state, and
`audit_opening_events` is the record (append-only like `audit_events`, one hash chain, partitioned by month and
dropped with the audit trail's retention). A new realm role, `aisolate-audit-approver`, decides requests. A read
names its opening. The backend checks the opening, has the key service unwrap the person's private key, keeps that
key in memory for at most five minutes, opens the lines the opening covers, and writes the record before it answers.
A new Openings page in the AIsolate UI lists requests, takes decisions, shows the record and reads the lines.

**Tech Stack:** Java 25 (`javax.crypto`), Spring Boot, Spring Security, Flyway, PostgreSQL 18 through
Testcontainers, Keycloak through Testcontainers; Next.js and TypeScript with Vitest; Helm.

**Spec:** `docs/superpowers/specs/2026-12-02-audit-text-sealing-design.md`, sections 8, 9, 11, 12 and 13. This is
plan C of its section 17. It builds on plan A (`docs/superpowers/plans/2026-12-02-person-keys.md`) and plan B
(`docs/superpowers/plans/2026-12-03-audit-sealing.md`, with its "As built" section), both merged.

## Global Constraints

- **Roles** (operators' realm): `aisolate-auditor` reads the readable part of every space's lines and requests
  openings for any space; `aisolate-audit-approver` (new) approves, never their own request, and reads no line;
  `aisolate-admin` reads the readable part of every line and requests nothing. The admin has no reading power beyond
  the auditor's. A person may hold more than one role.
- **A request** names a key id taken from a line, a period, optionally a space or an airlock, and a written reason.
  The period is at most `platform.audit.openings.maxDays` long (default 31). The request stores the `user` value of
  the newest line under that key.
- **States:** `requested` (created); `approved` (an approver other than the requester agrees, or at once with
  `platform.audit.openings.approvals: 1`); `denied` (an approver refuses, with a note); `withdrawn` (the requester takes
  it back before a decision); `lapsed` (undecided after `platform.audit.openings.lapseDays`, default 7); `closed` (the
  requester ends an approved opening early); `expired` (`platform.audit.openings.hours`, default 8, after approval).
- **Reading:** a read names its opening (`opening=<id>`). The backend checks the opening is the caller's, approved and
  not ended, and serves the text of the lines that carry its key id and fall within its period and scope. Every other
  line comes back sealed. The backend unwraps the person's private key on first use, keeps it in memory for at most
  five minutes at a time, and never writes it anywhere.
- **The record:** `audit_opening_events`, one row per event, protected like `audit_events` (a role that may only
  INSERT and SELECT, a trigger that refuses UPDATE, DELETE and TRUNCATE), hash-chained in one chain, kept as long as
  the audit trail. Events: `requested`, `approved`, `denied`, `withdrawn`, `lapsed`, `closed`, `expired`,
  `key_unwrapped`, `read`, `unreadable`. Each is also printed to stdout as one JSON line. Auditors, approvers and the
  admin read the record.
- **Endpoints:** `POST /v1/audit/openings`, `GET /v1/audit/openings`, `GET /v1/audit/openings/{id}`,
  `POST /v1/audit/openings/{id}/approve`, `/deny`, `/withdraw`, `/close`, `GET /v1/audit/openings/events`,
  `GET /v1/audit/openings/verify`.
- **Failures:** the key service refuses or is down during an opening: "waiting for the key service", nothing
  displayed. A line that does not open: "cannot be opened" with its readable part, never partial text, and an
  `unreadable` event. The record cannot be written: the read is refused, no text is served without its record. A
  restart: the next read unwraps again, which is recorded again.
- **Exports:** JSON gives the line as stored. The PDF and the XBRL report leave out the question, the answer and the
  tool arguments unless the export names an opening that covers the line.
- **Not in this plan:** developers' requests and their reading of their own requests' events, `platform.audit.text`
  with its notice, the inputs of section 5.5, the end-to-end script against an install (plan G); AWS KMS and the grant
  pattern (plan F).
- **Repository conventions** (`CONTRIBUTING.md`): tests named `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert`, one `@ParameterizedTest` for the same logic over several inputs; frontend tests
  named by a sentence, as the existing ones; comments say why; Conventional Commits, each signed off (`git commit -s`);
  the vocabulary (airlock, version, space, exchange, AIsolate UI; never application, app or turn). A security property
  gets a test that fails when it breaks. A change to behaviour updates its page in `docs/` in the same merge request.
- **No names.** Nothing written here, in code, tests, commits or merge requests names a customer, its people or a
  product AIsolate was compared with.
- **No text in a message.** No log line, exception message, refusal or record event carries a question, an answer, a
  tool argument, a grounding or a key.

## Decisions this plan takes

The design calls its names and parameters open to review. All are kept: the two tables, the role, the nine endpoints,
the four settings with their defaults, the seven states, the ten events, the five minutes and `opening=<id>`. Where
the design leaves a choice or the code gives a reason, this plan decides as follows.

1. **Settings, as the backend reads them.** `aisolate.audit.openings.approvals`, `.max-days`, `.hours`,
   `.lapse-days`, from `AISOLATE_AUDIT_OPENINGS_APPROVALS`, `_MAX_DAYS`, `_HOURS`, `_LAPSE_DAYS`, which the chart's
   `platform.audit.openings.*` renders, as plan B did for `newPerMinute`. `approvals` must be 1 or 2 and the others
   at least 1, or the backend does not start.
2. **A period is whole UTC days.** `from` and `to` are dates, both inclusive; the period holds at most `maxDays`
   days counted that way (2026-10-01 to 2026-10-31 is 31). A line falls within it by its `ts`. The audit list already
   reads dates this way, so the AIsolate UI lists exactly an opening's lines with the list's own filters; an instant
   to the microsecond, as the table keeps `ts`, cannot travel through the browser's `Date`.
3. **An opening's id** is a number, as an audit line's is.
4. **Who a request concerns.** The `user` of the newest line (highest id) under the key, as the design says, and that
   line's `client`, which the PDF already shows for a machine client that has no `user`. The opening's page also
   shows the person's `subject` from the key directory: section 7.2's grant must name it.
5. **Who is who.** An opening belongs to its requester by the operators' token `sub`; "never their own request"
   compares subjects. The record and the API name a person as `credential_events` and `version_events` do
   (`Creator.actor`: the e-mail as sent, else the username).
6. **One approval** (`approvals: 1`): the `requested` and `approved` events are written in one transaction;
   `approved` names no actor and its note is `this install opens a request without a second person`.
7. **Notes.** `deny` requires a note, `approve` takes one optionally, and a request requires its reason. Each is at
   most 2,000 characters and holds no U+0000, as a builder's note. An approver may neither approve nor deny their own
   request: 403.
8. **Time.** Every answer gives an opening's state as of now. An approved opening serves nothing from its
   `expires_at` on, whatever the record says yet. A job every minute (`aisolate.audit.openings.interval`, `PT1M`)
   writes the `lapsed` and `expired` events. An action on an opening whose time ran out is 409.
9. **The reading's shape.** `opening` is taken by `GET /v1/audit/events`, `GET /v1/audit/events/{id}`,
   `GET /v1/audit/export` and `GET /v1/audit/events/{id}/export`. A line the opening covers gains `opened`:
   `{"status": "opened", "question", "answer", "grounding", "tools"}` (the list's summary carries `question` alone),
   or `{"status": "unreadable"}`. Any other line has no `opened`. `event` stays the line as stored, so its hash still
   verifies from what the reader received. The list and both exports gain a `key_id` filter, and `/export` an
   `airlock` filter, so a reader asks for exactly an opening's lines.
10. **Refusals of a read**, checked in this order: 404 `unknown opening`; 403 `not your opening`; 409
    `the opening is <state>`; 503 `waiting for the key service` (nothing served, nothing recorded); 503
    `the record cannot be written` (nothing served, the key not kept).
11. **What `read` and `unreadable` carry.** `read`: `lines`, `first_id` (the lowest id served) and `last_id` (the
    highest); written only when at least one line was served with its text. `unreadable`: for a line that did not
    open, `reason: "line"` and its `line_id`; for a person's key that does not open (another master key, another
    provider, damaged, or no row), one event with that `reason` (`key_changed`, `provider_changed`, `damaged`,
    `no_key`) and `lines`, the number of covered lines, each answered `unreadable`.
12. **The key in memory** is kept per opening, from its unwrap until five minutes later, the opening's end or a
    restart, whichever comes first. It is kept only once its `key_unwrapped` event has committed. Two openings of one
    person unwrap separately, each on its own record.
13. **The record's rows.** Each event's body is canonical JSON (keys sorted, compact) holding every field of its event,
    null where empty; `hash = sha256(prev_hash || body)` in one chain for the install, from 64 zeros, as
    `audit_events` per airlock. The columns are read from the body, and verify checks they still agree. Partitioned by
    month of `at` and dropped with the audit trail's months, so it is kept as long as the trail; the oldest month kept
    anchors verify. The stdout line is the body, printed after the commit on the logger `aisolate.audit.openings`.
14. **The reset** (`DELETE /v1/spaces`) leaves openings and their record as they are: person keys outlive it, and a
    record outlives the rows, as `version_events` does.
15. **No conformance case.** No runtime changes behaviour. The backend's opener is held to the shared vectors with
    both runtimes' wraps, and both runners run in Task 13.
16. **Requesters in this plan.** Only `aisolate-auditor` requests; `requester_role` already admits `developer`, which
    plan G opens.
17. **A request's checks**, after the role: the key id is `pk_` and 16 hex digits and some audit line carries it
    (else 404 `no audit line carries this key`); an airlock only with its space; the period's two dates, `to` not
    before `from`, at most `maxDays` days; the reason.
18. **The demo cast.** The compose realm gains `approver` (approver alone) and `auditor-approver` (both roles); the
    chart's demo cast gains `approver`, with `approver-password` in its Secret.
19. **Documentation.** This plan updates the pages whose behaviour it changes (Task 12). The developer's page and the
    development install are plan G's.
20. **The migration is `V7__audit_openings.sql`.** Plan D's branch carries a `V6__conversations.sql` that main's
    `V6__builders.sql` already takes the number of; whichever merges second renumbers to the next free version
    (Task 13).

## Review Focus

1. **Text served past the opening's end:** a read that races `close`, or arrives after `expires_at` before the job
   wrote `expired`. Expected: refused with 409, no text in the answer, no `read` event. Tests in Tasks 5 and 6.
2. **The record cannot be written after the lines opened.** Expected: 503 `the record cannot be written`, no text in
   the answer, the key not kept; the next read unwraps again and records `key_unwrapped`. Test in Task 6.
3. **A page or an export that mixes** the opening's lines with the same person's lines outside the period or the
   scope, and with another person's lines. Expected: only the covered lines carry text; `read.lines` counts them alone.
   Tests in Tasks 6 and 7.
4. **Deciding one's own request, or two decisions at once:** an approver who also holds `aisolate-auditor` approves or
   denies their own request; two approvers approve the same request together. Expected: 403 for the first; exactly one
   decision and one event for the second, the other 409. Tests in Task 5.
5. **The period's edges:** a line at `00:00:00.000Z` of `from` (covered), one at `00:00:00.000Z` of the day after
   `to` (not), 31 days (accepted) and 32 (refused), `to` before `from`, a date that is no date. Tests in Tasks 4 and 6.

## File structure

| File | Responsibility |
|---|---|
| `apps/backend/…/infrastructure/crypto/AuditTextOpener.java` | Opens a sealed line with a private key; the line before sealing |
| `libs/identity/…/SecurityConfig.java`, `docker/keycloak/realm-aisolate.json` | The new role and the cast that holds it |
| `apps/backend/…/infrastructure/security/Access.java` | Who requests, who decides, who reads openings; the caller's subject |
| `apps/backend/src/main/resources/db/migration/V7__audit_openings.sql` | The two tables, the record's protections and months, the `key_id` index |
| `apps/backend/…/domain/opening/OpeningEvent.java`, `OpeningRecord.java` | The record's body, its append and its chain |
| `apps/backend/src/main/resources/logback-spring.xml` | The record's stdout line apart from the log |
| `apps/backend/…/infrastructure/audit/OpeningProperties.java`, `OpeningConfig.java` | The four settings and their bounds |
| `apps/backend/…/domain/opening/Opening.java`, `OpeningRepository.java`, `OpeningService.java`, `OpeningExpiry.java` | Requests, decisions and time |
| `apps/backend/…/application/OpeningController.java` | The nine endpoints |
| `apps/backend/…/domain/opening/OpenedKeys.java`, `OpeningReader.java`, `Opened.java` | A person's key in memory; reading under an opening |
| `apps/backend/…/application/AuditController.java`, `domain/audit/AuditExport.java`, `AuditService.java`, `AuditRepository.java` | The audit endpoints and exports take `opening` and `key_id` |
| `apps/frontend/src/lib/openings.ts`, `lib/roles.ts`, `lib/rail.ts`, `lib/api.ts`, `lib/audit.ts` | The AIsolate UI's model of openings |
| `apps/frontend/src/app/(app)/openings/…`, `components/Opening*.tsx` | The Openings pages |

`apps/backend/…` stands for `apps/backend/src/main/java/com/reportix/aisolate/backend`; tests sit under the same
packages in `src/test/java`. `libs/identity/…` stands for `libs/identity/src/main/java/com/reportix/aisolate/identity`.

**Models when executed with subagents:** Tasks 1 to 7 touch a guarantee and run on Opus 5.5. Tasks 8 to 10 run on
Opus 5.5. Tasks 11 and 12 are mechanical and run on Sonnet 5.5. Task 13 runs in this session. Every reviewer runs on
Opus 5.5. A model refused or rate-limited is waited for and asked again, never replaced.

---

### Task 1: The opener, held to the shared vectors

**Touches a guarantee:** cryptography. What opens, and what must not.

**Files:**
- Create: `apps/backend/…/infrastructure/crypto/AuditTextOpener.java`
- Test: `apps/backend/src/test/java/…/infrastructure/crypto/AuditTextOpenerTest.java`

**Interfaces:**
- Consumes: `conformance/cases/audit/sealing.json` (plan B), read as `SealedLines` reads it, through
  `aisolate.conformance.dir`; `AuditLine.parse` (the body as the table stores it).
- Produces:

```java
public final class AuditTextOpener {
  /**
   * Each part's plain value by its name: question, answer, grounding, tools[0].args, tools[1].args, …; a part the
   * line does not have is absent, a call without arguments has no entry. GeneralSecurityException when the wrapped
   * key or any part does not open: no part is answered then.
   */
  public static Map<String, JsonNode> open(JsonNode sealedLine, RSAPrivateKey key) throws GeneralSecurityException;

  /** The line before sealing: the readable fields as stored, "text": "clear", the parts in place, no "sealed". */
  public static ObjectNode clear(JsonNode sealedLine, Map<String, JsonNode> parts);

  /** IllegalArgumentException for bytes that are no PKCS#8 RSA private key of at least 3,072 bits. */
  public static RSAPrivateKey privateKey(byte[] pkcs8);
}
```

- [ ] **Step 1: Write `AuditTextOpenerTest`.** The tamper table is plan B's (its Task 1), on the case `exchange`.

| Test | Asserts |
|---|---|
| `givenACaseOfTheVectors_whenOpenedWithEitherRuntimesWrap_thenTheTextOfTheCase` | for each case and each of `wrapped_keys.java` and `.python`: every part equals, as JSON, the case's `line` value; a part the case lacks is absent |
| `givenAStoredLine_whenOpened_thenItOpensAsThePodSentIt` | each case's sealed line, after `AuditLine.parse(...).body()` (sorted keys, canonical numbers), opens to the same parts |
| `givenTheExchange_whenTampered_thenItDoesNotOpen` | one case per row of plan B's tamper table: `GeneralSecurityException` |
| `givenAFailedCallBetweenTwo_whenOpened_thenItsArgumentsAreAbsentAndTheOthersInPlace` | `tools[0].args` and `tools[2].args` present, `tools[1].args` absent |
| `givenALineAndItsParts_whenMadeClear_thenTheLineBeforeSealing` | per case: `clear` equals the case's `line` with `"text": "clear"`, compared as JSON trees |
| `givenBytesThatAreNoAuditKey_whenRead_thenRefused` | an EC key, an RSA-2048 key, eight random bytes: `IllegalArgumentException` |

- [ ] **Step 2: Run it.** `./gradlew :apps:backend:test --tests '*AuditTextOpenerTest*'`. Expected: FAIL, the class
  does not exist.
- [ ] **Step 3: Implement `AuditTextOpener`.** RSA-OAEP with `new OAEPParameterSpec("SHA-256", "MGF1",
  MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)` on `RSA/ECB/OAEPPadding`, never the transformation's name
  alone (plan B, Review Focus 1); `AES/GCM/NoPadding`, 128-bit tag, `c` the ciphertext followed by the tag. The
  additional authenticated data is
  `aisolate-audit-seal/v1|<space>|<airlock>|<version>|<ts>|<trace_id>|<key_id>|<part>`, built from the line's own
  readable text (`ts` as written, a missing trace id the empty string, `<i>` from 0). Zero the line key after use.
  Refuse a key whose public exponent is not 65537 with `IllegalArgumentException` (plan B, "As built").
- [ ] **Step 4: Run it.** Expected: PASS.
- [ ] **Step 5: Commit.** `feat(backend): open a sealed audit line with its person's private key`

### Task 2: The approver's role, and who may do what

**Touches a guarantee:** authorization.

**Files:**
- Modify: `libs/identity/…/SecurityConfig.java`, `docker/keycloak/realm-aisolate.json`, `CONTRIBUTING.md` (the cast),
  `apps/backend/…/infrastructure/security/Access.java`
- Test: `libs/identity/src/test/java/…/SecurityConfigTest.java`,
  `apps/backend/src/test/java/…/infrastructure/security/AccessTest.java`,
  `apps/backend/src/test/java/…/ArchitectureTest.java`

**Interfaces:**
- Produces, in `Access`:

```java
/** Requests an opening: the auditor (plan G adds a space's developers). */
public static final String OPENING_REQUESTER = "@access.openingRequester()";
/** Decides a request: realm role aisolate-audit-approver. */
public static final String APPROVER = "hasRole('AISOLATE_AUDIT_APPROVER')";
/** Reads openings and their record: the admin, the auditor, the approver. */
public static final String OPENINGS_READER = "@access.openingsReader()";

public boolean approver();
public boolean openingRequester();     // the auditor's role itself; the admin's does not answer for it
public boolean openingsReader();
/** The token's sub; null when nobody is signed in. */
public String callerSubject();
```

- `SecurityConfig.AUTHORITIES` maps `aisolate-audit-approver` to `ROLE_AISOLATE_AUDIT_APPROVER`.
- The compose realm gains the role (description `AIsolate UI: decides requests to read a person's audit text; reads
  no audit line`) and two users with the password `password`: `approver` (`approver@example.com`, that role alone)
  and `auditor-approver` (`auditor-approver@example.com`, `aisolate-auditor` and that role).

- [ ] **Step 1: Write the tests.**

| Test | Asserts |
|---|---|
| `SecurityConfigTest.givenTheApproverRole_whenConverted_thenItsAuthority` | `ROLE_AISOLATE_AUDIT_APPROVER`, beside the two that exist |
| `AccessTest.givenRoles_whenOpeningsAreAsked_thenWhoMay` (parameterised) | no role, admin, auditor, approver, auditor and approver: `openingRequester` true for the auditor alone and with the approver; `approver` for the approver alone and with the auditor; `openingsReader` for all but no role |
| `AccessTest.givenAToken_whenTheSubjectIsAsked_thenItsSub` | the `sub` claim; null without authentication |
| `ArchitectureTest` | the allowed expressions include the three new ones |

- [ ] **Step 2: Run them.** `./gradlew :libs:identity:test :apps:backend:test --tests '*AccessTest*' --tests '*ArchitectureTest*'`.
  Expected: FAIL.
- [ ] **Step 3: Implement**, and add the realm's role and users. Add the two users to `CONTRIBUTING.md`'s cast.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit.** `feat(identity): the realm role aisolate-audit-approver and who may do what with openings`

### Task 3: The record and its chain

**Touches a guarantee:** what is stored. The record of openings is append-only, chained and complete.

**Files:**
- Create: `apps/backend/src/main/resources/db/migration/V7__audit_openings.sql`,
  `apps/backend/src/main/resources/logback-spring.xml`,
  `apps/backend/…/domain/opening/OpeningEvent.java`, `OpeningRecord.java`
- Modify: `apps/backend/…/domain/audit/AuditRetention.java`
- Test: `apps/backend/src/test/java/…/domain/opening/OpeningRecordTest.java` (integration, `OwnDatabase`),
  `OpeningEventTest.java`, `AuditOpeningsMigrationTest.java`

**Interfaces:**
- The migration, whose `audit_openings` Task 4 uses:

```sql
CREATE TABLE audit_openings (
    id               bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    key_id           text        NOT NULL CHECK (key_id ~ '^pk_[0-9a-f]{16}$'),
    person_user      text,                                  -- the user of the newest line under the key
    person_client    text,                                  -- and its client
    period_from      date        NOT NULL,
    period_to        date        NOT NULL,                  -- inclusive
    space            text,
    airlock          text,
    reason           text        NOT NULL CHECK (reason <> ''),
    requester_sub    text        NOT NULL,
    requester        text        NOT NULL,                  -- Creator.actor
    requester_role   text        NOT NULL CHECK (requester_role IN ('auditor', 'developer')),
    state            text        NOT NULL CHECK (state IN ('requested','approved','denied','withdrawn','lapsed','closed','expired')),
    requested_at     timestamptz NOT NULL,
    decided_by_sub   text,
    decided_by       text,
    decided_at       timestamptz,
    note             text,
    expires_at       timestamptz,
    ended_at         timestamptz,
    CHECK (period_to >= period_from),
    CHECK (airlock IS NULL OR space IS NOT NULL),
    CHECK ((expires_at IS NOT NULL) = (state IN ('approved', 'closed', 'expired')))
);
CREATE INDEX audit_openings_state ON audit_openings (state, id);
CREATE INDEX audit_openings_requester ON audit_openings (requester_sub, id);

-- the record: append-only as audit_events, one chain for the install, months dropped with the trail's
CREATE TABLE audit_opening_events (
    id         bigint      GENERATED ALWAYS AS IDENTITY,
    at         timestamptz NOT NULL,
    opening_id bigint      NOT NULL,
    event      text        NOT NULL CHECK (event IN ('requested','approved','denied','withdrawn','lapsed','closed',
                                                     'expired','key_unwrapped','read','unreadable')),
    actor      text,
    body       text        NOT NULL,
    prev_hash  text        NOT NULL,
    hash       text        NOT NULL,
    PRIMARY KEY (id, at)
) PARTITION BY RANGE (at);
CREATE INDEX audit_opening_events_opening ON audit_opening_events (opening_id, id);
-- audit_opening_events_refuse(), its two triggers, audit_opening_events_partition(day date) and
-- audit_opening_events_drop_before(keep_from date), as V1 writes them for audit_events; this month and the next
GRANT SELECT, INSERT ON audit_opening_events TO aisolate_audit_writer;

-- a reader lists one person's lines
CREATE INDEX audit_events_key ON audit_events (key_id, id);
```

- Produces, in `com.reportix.aisolate.backend.domain.opening`:

```java
public record OpeningEvent(String body, Instant at, long openingId, Kind kind, String actor) {
  public enum Kind { REQUESTED, APPROVED, DENIED, WITHDRAWN, LAPSED, CLOSED, EXPIRED, KEY_UNWRAPPED, READ, UNREADABLE;
    public String stored(); }   // lower case, the column's word
  /** The canonical body of the event: at (microseconds), event, opening, actor, then the event's own fields. */
  public static OpeningEvent of(Instant at, long openingId, Kind kind, String actor, Map<String, Object> fields);
  /** The columns a stored body gives, for verify. */
  public static OpeningEvent fromBody(String body);
}

@Repository
public class OpeningRecord {
  public static final int PAGE = 500;
  /** In the caller's transaction (MANDATORY), as aisolate_audit_writer, chained under one advisory lock. Printed to stdout after the commit. */
  public void append(OpeningEvent event);
  public record Entry(long id, String prevHash, String hash, String body) {}
  /** Newest first, PAGE at most; of one opening when openingId is given; older than before when given. */
  public List<Entry> list(Long openingId, Long before);
  /** As the audit trail's verify, without space and airlock: status ok or broken; Broken's reason altered or removed. */
  public record Verification(String status, long events, Long firstId, Long lastId, String head,
      AuditService.Broken broken) {}
  public Verification verify();
}
```

- The fields of each event, beside `at`, `event`, `opening` and `actor` (null on `lapsed` and `expired`, and on
  `approved` at once):

| Event | Fields |
|---|---|
| `requested` | `role`, `key_id`, `user`, `client`, `from`, `to`, `space`, `airlock`, `reason` |
| `approved`, `denied` | `note` |
| `withdrawn`, `closed`, `lapsed`, `expired` | none |
| `key_unwrapped` | `provider`, `master_key_ref` |
| `read` | `lines`, `first_id`, `last_id` |
| `unreadable` | `reason`, and `line_id` when the reason is `line`, else `lines` |

- `append` takes the writer's role for its INSERT and gives back the role it found, as `VersionEvents.record` does,
  and locks with `pg_advisory_xact_lock(0x4F50454E, 0)` ("OPEN") before it reads the head. The stdout line is the
  body, on the logger `aisolate.audit.openings`, from a `TransactionSynchronization.afterCommit`.
- `logback-spring.xml` is the airlock's structure: Spring Boot's console as it is, plus a `%msg%n` appender for the
  logger `aisolate.audit.openings`, additivity off.
- `AuditRetention.run` ensures this month's and the next month's partitions of both tables and drops the months of
  both before the same cutoff. `dropAll` stays the audit trail's alone (decision 14).

- [ ] **Step 1: Write `OpeningEventTest`.**

| Test | Asserts |
|---|---|
| `givenAnEvent_whenMade_thenItsBodyIsCanonical` | keys sorted at every depth, no whitespace, `at` with microseconds, nulls written |
| `givenAStoredBody_whenRead_thenTheColumnsItGives` | `fromBody(of(...).body())` equals the event |
| `givenTextWithEveryKindOfCharacter_whenMade_thenItReadsBack` | a reason holding `|`, a newline, U+001F, `é 日本 😀 "\` |

- [ ] **Step 2: Write `AuditOpeningsMigrationTest`** (`OwnDatabase`): after Flyway, an `UPDATE`, a `DELETE` and a
  `TRUNCATE` of `audit_opening_events`, and a `TRUNCATE` of its month's partition, are each refused; as
  `aisolate_audit_writer`, an `UPDATE` of `audit_openings` is refused (no privilege); `audit_events` has the index
  `audit_events_key`.
- [ ] **Step 3: Write `OpeningRecordTest`** (`OwnDatabase`).

| Test | Asserts |
|---|---|
| `givenEvents_whenAppended_thenOneChainThatVerifies` | three events of two openings: each `prev_hash` the hash before, the first `0` × 64; `verify` `ok`, 3 events |
| `givenAppendsAtOnce_whenSixteenThreads_thenTheChainHolds` | 16 parallel transactions: 16 rows, `verify` `ok` |
| `givenABodyChanged_whenVerified_thenAlteredAtThatRow` | the trigger disabled by the owner in the test, a body edited: `broken`, `altered`, that id |
| `givenAColumnChanged_whenVerified_thenAltered` | `actor` edited while the body is not |
| `givenARowTakenOut_whenVerified_thenRemovedAtTheNext` | |
| `givenNoTransaction_whenAppended_thenRefused` | `IllegalTransactionStateException`; no row |
| `givenARolledBackTransaction_whenAppended_thenNoRowAndNoStdoutLine` | the logger's captured output is empty |
| `givenACommit_whenAppended_thenTheBodyIsOneStdoutLine` | the captured line is the body, exactly |
| `givenOldMonths_whenRetentionRuns_thenTheyGoAndVerifyStartsAtTheOldestKept` | rows of a month beyond `retention-months`: dropped; `verify` `ok` |
| `givenARoleTakenForTheStep_whenAppended_thenTheStepKeepsItsRole` | `current_user` after `append` is the one before |

- [ ] **Step 4: Run them.** `./gradlew :apps:backend:test --tests '*OpeningEventTest*' --tests '*AuditOpeningsMigrationTest*' --tests '*OpeningRecordTest*'`.
  Expected: FAIL.
- [ ] **Step 5: Implement.** The body's mapper is `AuditLine.CANONICAL`'s configuration; `verify` walks oldest to
  newest in pages, as `AuditService.verify` does.
- [ ] **Step 6: Run them, and `AuditRetention`'s and the reset's tests.** `./gradlew :apps:backend:test --tests '*Opening*' --tests '*Retention*' --tests '*SpacesResetIntegrationTest*'`.
  Expected: PASS.
- [ ] **Step 7: Commit.** `feat(backend): the record of audit openings, append-only and chained`

### Task 4: Requesting, and reading the openings

**After:** Task 2, Task 3

**Touches a guarantee:** authorization. Who may ask to read a person's text, and who reads the requests.

**Files:**
- Create: `apps/backend/…/infrastructure/audit/OpeningProperties.java`, `OpeningConfig.java`,
  `apps/backend/…/domain/opening/Opening.java`, `OpeningRepository.java`, `OpeningService.java`,
  `apps/backend/…/application/OpeningController.java`
- Modify: `apps/backend/src/main/resources/application.properties`, `apps/backend/…/domain/audit/AuditRepository.java`
  (the newest line under a key)
- Test: `apps/backend/src/test/java/…/application/OpeningIntegrationTest.java`,
  `apps/backend/src/test/java/…/domain/opening/OpeningTest.java`,
  `apps/backend/src/test/java/…/infrastructure/audit/OpeningConfigTest.java`,
  `application/AccessIntegrationTest.java` (the endpoints in its matrix)

**Interfaces:**
- Consumes: `Access.OPENING_REQUESTER`, `OPENINGS_READER`, `callerSubject`, `actor` (Task 2); `OpeningRecord`,
  `OpeningEvent` (Task 3); `SealedLines` and the ingest, to have lines in the table.
- Produces:

```java
@ConfigurationProperties("aisolate.audit.openings")
public record OpeningProperties(@DefaultValue("2") int approvals, @DefaultValue("31") int maxDays,
    @DefaultValue("8") int hours, @DefaultValue("7") int lapseDays) {}

public record Opening(long id, String keyId, String user, String client, LocalDate from, LocalDate to,
    String space, String airlock, String reason, String requesterSub, String requester, String requesterRole,
    State state, Instant requestedAt, String decidedBySub, String decidedBy, Instant decidedAt, String note,
    Instant expiresAt, Instant endedAt) {
  public enum State { REQUESTED, APPROVED, DENIED, WITHDRAWN, LAPSED, CLOSED, EXPIRED }
  /** LAPSED for a request older than lapse, EXPIRED for an approved opening from expiresAt on; else state. */
  public State stateAt(Instant now, Duration lapse);
  /** Its key id, its period by ts (from 00:00Z of from to 00:00Z of the day after to), its space and airlock. */
  public boolean covers(AuditLine.Columns line);
}

/** SnakeCase. from and to as dates, yyyy-MM-dd; space and airlock null for none. */
public record OpeningRequestDTO(String keyId, String from, String to, String space, String airlock, String reason) {}
public record OpeningsPage(List<OpeningDTO> openings, String nextCursor) {}

@Service
public class OpeningService {
  public OpeningDTO request(OpeningRequestDTO form);
  public OpeningsPage list(String view, String state, String cursor, int limit);   // view: mine | waiting | all
  public OpeningDTO get(long id);
}
```

- `OpeningConfig` refuses at start, naming the variable: `AISOLATE_AUDIT_OPENINGS_APPROVALS` other than 1 or 2, and
  each of the three others below 1. `application.properties` gains the four lines with a comment, after the key
  service's.
- The API (snake_case, as the audit endpoints):

```
POST /v1/audit/openings   {"key_id": "pk_…", "from": "2026-10-16", "to": "2026-10-16", "space": "acme", "airlock": null, "reason": "…"}
201  OpeningDTO
OpeningDTO: {"id", "key_id", "subject", "user", "client", "from", "to", "space", "airlock", "reason", "requester",
             "requester_role", "state", "requested_at", "decided_by", "decided_at", "note", "expires_at", "ended_at", "mine"}
GET  /v1/audit/openings?view=mine|waiting|all&state=<state>&cursor=<id>&limit=50    {"openings": [...], "next_cursor"}
GET  /v1/audit/openings/{id}                                                          OpeningDTO
GET  /v1/audit/openings/events?opening=<id>&before=<id>                               {"events": [{"id","at","prev_hash","hash","event": <body>}], "next_cursor"}
GET  /v1/audit/openings/verify                                                        {"status","events","first_id","last_id","head","broken"}
```

- `subject` is the key directory's subject for the key id (null without a row); `state` is `stateAt(now)`; `mine` is
  whether the caller's subject is the requester's. `view=waiting` is the requests in the state `requested` as of now
  that are not the caller's. `limit` 1 to 200.
- A request is refused as decision 17 orders it: a field error is 400 `invalid form` with the field named, as
  `InvalidFormException` answers (`key_id`, `from`, `to`, `space`, `airlock`, `reason`); an unknown key is 404.
  A space or an airlock is not checked against the spaces: a scope that holds no line opens nothing.
- With `approvals` 1 the request is answered `approved`, `expires_at` `hours` after it, both events in the request's
  transaction (decision 6).

- [ ] **Step 1: Write `OpeningConfigTest` and `OpeningTest`.**

| Test | Asserts |
|---|---|
| `OpeningConfigTest.givenAnApprovalsOtherThanOneOrTwo_whenStarted_thenRefused` | 0, 3, -1; the message names `AISOLATE_AUDIT_OPENINGS_APPROVALS` |
| `OpeningConfigTest.givenAMaxDaysHoursOrLapseDaysBelowOne_whenStarted_thenRefused` | each message names its variable |
| `OpeningTest.givenThePeriodsEdges_whenALineIsJudged_thenFromItsFirstInstantToTheNextDaysFirst` | for `2026-10-16` to `2026-10-16`: `ts` `2026-10-16T00:00:00Z` and `2026-10-16T23:59:59.999999Z` covered; `2026-10-15T23:59:59.999999Z` and `2026-10-17T00:00:00Z` not |
| `OpeningTest.givenAScope_whenALineIsJudged_thenItsSpaceAndAirlock` | no scope: any space; a space: that space's lines alone; an airlock: that space's airlock alone, not an airlock of the same id in another space; another key id: never |
| `OpeningTest.givenTime_whenTheStateIsAsked_thenAsOfNow` | requested at 6 days 23 hours: `REQUESTED`, at 7 days: `LAPSED`; approved one instant before `expires_at`: `APPROVED`, at it: `EXPIRED`; a denied one stays `DENIED` |
- [ ] **Step 2: Write `OpeningIntegrationTest`'s first half.** Lines: the vectors' six cases, ingested with their
  versions' ingest tokens. Tokens: `Tokens.forOperator` for `auditor`, `approver`, `auditor-approver`, `andrew`
  (admin), `jasmine` (a developer of a space the test creates), `guest`.

| Test | Asserts |
|---|---|
| `givenAnAuditor_whenRequesting_thenRequestedAndRecorded` | 201; `state` `requested`; `user` `elena@example.com`, the newest line's (`no-trace-id`), and `client` `acme-chat`; `mine` true; `subject` null (the vectors' key has no row yet); one `requested` event whose body carries the eleven fields; `verify` `ok` |
| `givenACallerWhoMayNotRequest_whenRequesting_then403AndNothingRecorded` | approver, admin, developer, guest: 403; no row, no event |
| `givenAMalformedRequest_whenSent_then400NamingTheField` (parameterised) | key id `pk_1`; `from` `16/10/2026`; `to` before `from`; 32 days (`2026-10-01` to `2026-11-01`); an airlock without a space; reason blank, 2,001 characters, holding U+0000; a body that is no JSON object: 400 naming the field; no row |
| `givenTheLongestPeriod_whenRequested_thenAccepted` | `2026-10-01` to `2026-10-31`: 201 |
| `givenAKeyNoLineCarries_whenRequested_then404` | `pk_00000000000000ff` |
| `givenRequests_whenListedByEachReader_thenWhatTheyMaySee` | auditor, approver and admin each list all; developer and guest 403; `view=mine` the auditor's own; `view=waiting` for `approver` every request, for `auditor-approver` all but their own |
| `givenAnOpening_whenReadByIdOrItsEvents_thenTheReadersSeeItAndOthersDoNot` | `GET /{id}`, `/events?opening=`, `/verify`: 200 for the auditor, the approver, the admin; 403 for the developer and the guest; 404 for an unknown id |
| `givenAnApprover_whenTheAuditIsRead_then403` | `GET /v1/audit/events`, `/events/{id}`, `/export`, `/verify` as `approver`: 403 each; the approver reads no line |
| `givenOneApprovalSufficing_whenRequested_thenApprovedAtOnce` | in a context of its own with `approvals=1`: 201 `approved`, `expires_at` 8 hours on; `requested` then `approved` events, the second without actor and with decision 6's note |
| `givenMoreThanAPage_whenListed_thenTheCursorWalksIt` | `limit=2` over five requests |

  Add the seven endpoints to `AccessIntegrationTest`'s matrix with the expected status per role.
- [ ] **Step 3: Run them.** `./gradlew :apps:backend:test --tests '*OpeningConfigTest*' --tests '*OpeningTest*' --tests '*OpeningIntegrationTest*' --tests '*AccessIntegrationTest*'`.
  Expected: FAIL.
- [ ] **Step 4: Implement.** The request's row and its `requested` event in one transaction, through
  `TransactionOperations`; `requested_at` from the backend's `Clock`.
- [ ] **Step 5: Run them.** Expected: PASS.
- [ ] **Step 6: Commit.** `feat(backend): request an audit opening, and read the requests and their record`

### Task 5: Deciding, ending, and time

**After:** Task 4

**Touches a guarantee:** authorization. Two people, never one deciding their own request, and an end that holds.

**Files:**
- Create: `apps/backend/…/domain/opening/OpeningExpiry.java`
- Modify: `OpeningService.java`, `OpeningRepository.java`, `OpeningController.java`, `application.properties`
  (`aisolate.audit.openings.interval`)
- Create: `apps/backend/src/test/java/com/reportix/aisolate/backend/support/MovableClock.java`
- Test: `OpeningIntegrationTest.java` (its second half), `domain/opening/OpeningExpiryTest.java`

**Interfaces:**
- Consumes: Task 4's service, repository and controller; `Access.APPROVER`, `OPENING_REQUESTER`.
- Produces:

```java
// OpeningService
public OpeningDTO approve(long id, String note);
public OpeningDTO deny(long id, String note);
public OpeningDTO withdraw(long id);
public OpeningDTO close(long id);
/** The lapses and expiries due now, each with its event; how many. */
public int settleDue();
/** Read under the row's lock, for a read that must not outlive the opening (Task 6). */
public Opening lockReadable(long id);   // 404, 403 not your opening, 409 the opening is <state>

// OpeningExpiry: @Scheduled(initialDelay = 0, fixedDelayString = "${aisolate.audit.openings.interval:PT1M}"), logs and retries as IdleDrafts

// test support: UTC, starts at the system's now, so the record's months exist
public final class MovableClock extends Clock { public void advance(Duration by); }
```

```
POST /v1/audit/openings/{id}/approve   {"note": "…"}    the approver; 200 OpeningDTO
POST /v1/audit/openings/{id}/deny      {"note": "…"}    the approver; note required
POST /v1/audit/openings/{id}/withdraw                    the requester, while requested
POST /v1/audit/openings/{id}/close                       the requester, while approved
```

- Each step updates the row and appends its event in one transaction, under `SELECT … FOR UPDATE` of the row, so two
  decisions at once make one. Before acting, a row whose time ran out is settled (its `lapsed` or `expired` event
  written), and the action is then 409 `the opening is lapsed` or `expired`.
- Refusals: an approver deciding their own request 403 `an approver never decides their own request`; withdraw or
  close by another than the requester 403 `not your opening`; a step from a state that does not allow it 409
  `the opening is <state>`.
- `approve` sets `decided_*`, `expires_at = now + hours`; `deny` sets `decided_*` and `ended_at`; `withdraw`,
  `close`, `lapsed` and `expired` set `ended_at`. `settleDue` evicts the ended openings' keys once Task 6 adds them;
  until then it has none to evict.

- [ ] **Step 1: Write the tests.** `OpeningIntegrationTest` overrides the `Clock` bean with a `MovableClock`.

| Test | Asserts |
|---|---|
| `givenARequest_whenAnApproverApproves_thenApprovedForTheHoursAndRecorded` | `state` `approved`; `decided_by` `approver@example.com`; `expires_at` 8 hours on; an `approved` event with the note |
| `givenARequest_whenDeniedWithoutANote_then400AndStillRequested` | |
| `givenARequest_whenDenied_thenDeniedWithTheNote` | the event carries it |
| `givenTheirOwnRequest_whenTheApproverApprovesOrDenies_then403` | `auditor-approver` requests, then approves, then denies: 403 twice; still `requested`; only the `requested` event |
| `givenTwoApproversAtOnce_whenBothApprove_thenOneDecisionAndOneEvent` | `approver` and `auditor-approver` in parallel on the auditor's request: one 200, one 409; one `approved` event |
| `givenARequest_whenTheRequesterWithdraws_thenWithdrawn` | and another auditor's withdraw is 403 |
| `givenAnApprovedOpening_whenTheRequesterCloses_thenClosed` | `ended_at` set; a second close 409 |
| `givenAStateThatDoesNotAllowIt_whenStepped_then409` (parameterised) | approve a denied, a withdrawn, an approved request; withdraw an approved one; close a requested one |
| `givenNoDecisionForSevenDays_whenTheJobRuns_thenLapsedAndRecorded` | at 6 days 23 hours still `requested`; at 7 days `lapsed`, a `lapsed` event without actor |
| `givenAnApprovedOpening_whenEightHoursPass_thenExpiredBeforeAndAfterTheJob` | `GET` answers `expired` before the job; `close` is 409 and writes `expired`; the job then writes nothing more |
| `givenEveryStep_whenTheRecordIsVerified_thenOk` | after the tests above, `verify` `ok` |

  `OpeningExpiryTest`: `givenTheSettlementFails_whenTheJobRuns_thenLoggedAndTheNextRunTries`.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** `./gradlew :apps:backend:test --tests '*Opening*' --tests '*AccessIntegrationTest*'`.
  Expected: PASS.
- [ ] **Step 5: Commit.** `feat(backend): approve, deny, withdraw and close an opening; lapse and expiry`

### Task 6: Reading a person's lines

**After:** Task 1, Task 3, Task 5

**Touches a guarantee:** cryptography, authorization, and what leaves in clear. Text is served to its opening's
requester alone, only for the lines it covers, only while it is open, and never without its record.

**Files:**
- Create: `apps/backend/…/domain/opening/OpenedKeys.java`, `OpeningReader.java`, `Opened.java`
- Modify: `apps/backend/…/domain/personkey/PersonKeyRepository.java`, `PersonKeyDirectory.java` (`findByKeyId`),
  `apps/backend/…/application/AuditController.java`, `domain/audit/AuditService.java`, `AuditRepository.java`
  (`key_id` filter), `domain/opening/OpeningService.java` (evicts on every end),
  `apps/backend/…/infrastructure/keys/SecretKeyService.java` (`wrap` and `aad` package-private, for the tests' key)
- Create: `apps/backend/src/test/java/com/reportix/aisolate/backend/infrastructure/keys/VectorKey.java`
- Test: `apps/backend/src/test/java/…/application/OpeningReadIntegrationTest.java`,
  `domain/opening/OpenedKeysTest.java`

**Interfaces:**
- Consumes: `AuditTextOpener` (Task 1); `OpeningService.lockReadable` (Task 5); `PersonKeyDirectory.unwrap` (plan A);
  `OpeningRecord.append` (Task 3).
- Produces:

```java
/** A person's private key per opening, in memory, until KEPT after its unwrap or the opening's end. */
@Component
public class OpenedKeys {
  public static final Duration KEPT = Duration.ofMinutes(5);
  public Optional<RSAPrivateKey> get(long openingId);
  public void keep(long openingId, RSAPrivateKey key);   // removed KEPT later by the TaskScheduler, exactly
  public void forget(long openingId);
}

/** What a read serves of one covered line; SnakeCase. status: opened | unreadable. */
public record Opened(String status, String question, String answer, JsonNode grounding, List<JsonNode> tools,
    @JsonIgnore ObjectNode clearLine) {}

@Service
public class OpeningReader {
  /**
   * The covered lines among rows (bodies given or fetched), by id; the others are absent. Records key_unwrapped,
   * unreadable and read before it answers. AuditException: decision 10's statuses.
   */
  public Map<Long, Opened> read(long openingId, List<AuditRepository.Row> rows);
}

// PersonKeyRepository, PersonKeyDirectory
public Optional<PersonKey> findByKeyId(String keyId);

// test support, package infrastructure.keys: the vectors' key under the tests' master key, for a subject
public static void store(JdbcClient db, SecretKeyService keys, String subject);   // key_id pk_00000000000000a1
```

- The read, in order: (1) the opening as of now (404, 403, 409); (2) the covered rows, and when none, an empty
  answer with no unwrap and no event; (3) the key from `OpenedKeys`, else `findByKeyId` and `unwrap` outside any
  transaction, the PKCS#8 bytes zeroed once read: `KeyServiceUnavailableException` is 503 `waiting for the key
  service`, `KeyUnreadableException` or no row makes every covered line `unreadable` (decision 11); (4) each covered
  line opened whole or `unreadable`; (5) one transaction: `lockReadable`, then `key_unwrapped` for a fresh key,
  `unreadable`, `read`; any failure there but `lockReadable`'s own refusal is 503 `the record cannot be written`;
  (6) after the commit, a fresh key is kept.
- The audit endpoints: `GET /v1/audit/events` takes `opening` and `key_id`; `GET /v1/audit/events/{id}` takes
  `opening`. `SummaryDTO` gains `opened` (`status` and, when opened, `question`), `EventDTO` gains `opened` (the whole
  record, `clearLine` left out); both are left out of the JSON when null. Without `opening` every answer is as
  today.
- The keys are evicted on `withdraw`, `close`, `lapsed` and `expired` too.

- [ ] **Step 1: Write `OpenedKeysTest`**: `givenAKeyKept_whenFiveMinutesPass_thenItIsGone` (a scheduler run by hand),
  `givenAKeyKept_whenForgotten_thenItIsGone`, `givenAKeyKeptAgain_whenTheFirstRemovalFires_thenTheSecondStays`.
- [ ] **Step 2: Write `OpeningReadIntegrationTest`.** `VectorKey.store(db, keys, "vector-person")` in `@BeforeEach`;
  the six vector lines ingested; a `MovableClock`; an opening of the auditor's, approved by `approver`, on
  `2026-10-16` to `2026-10-16` in the space `acme` unless a test says otherwise. Asserts compare with the vectors'
  values.

| Test | Asserts |
|---|---|
| `givenAnApprovedOpening_whenTheRequesterLists_thenItsLinesCarryTheirQuestionAndTheOthersNone` | with `key_id` and the period: the four `acme` lines of the 16th carry `opened.status` `opened` and the case's question; the `hr-acme` refusal (out of scope) and the `no-trace-id` line of the 19th (out of the period) carry no `opened`; one `read` event, `lines` 4, `first_id` and `last_id` the lowest and highest of the four |
| `givenAnApprovedOpening_whenTheRequesterReadsALine_thenEveryPart` | `GET /events/{id}?opening=` of `exchange`: question, answer, grounding and `tools[0]` its arguments; `event` is the line as stored and `hash` still `sha256(prev_hash + event)` |
| `givenAnotherPersonsLine_whenReadUnderTheOpening_thenItComesBackSealed` | `SealedLines.sealed("exchange")` with its `sealed.key_id` edited to the vectors' other key, ingested: no `opened`; not counted |
| `givenTheFirstRead_whenRead_thenTheKeyIsUnwrappedOnceAndRecorded` | two reads: one `key_unwrapped` event with `provider` `secret` and `master_key_ref` `630dcd29`, two `read` events |
| `givenFiveMinutesSinceTheUnwrap_whenReadAgain_thenUnwrappedAgainAndRecorded` | a second `key_unwrapped` event |
| `givenARestart_whenReadAgain_thenUnwrappedAgain` | `OpenedKeys` emptied as a new context finds it: a second `key_unwrapped` |
| `givenAReaderWhoIsNotTheRequester_whenTheyNameTheOpening_then403AndNoText` | the admin, `auditor-approver`: 403 `not your opening`; the approver, who reads no line: 403 at the endpoint; no event |
| `givenAnOpeningThatIsNotOpen_whenRead_then409AndNoText` (parameterised) | requested, denied, withdrawn, closed, expired by the clock before the job ran: 409 naming the state; no `read` event |
| `givenACloseDuringTheRead_whenTheRecordIsWritten_then409AndNoText` | `PersonKeyDirectory` spied so that its `unwrap` has the requester's close committed, from another thread, before it answers: 409; no text; no `read` event; the key not kept |
| `givenTheRecordCannotBeWritten_whenRead_then503AndNoTextAndNoKeyKept` | `OpeningRecord` spied to throw on `append`: 503 `the record cannot be written`; the answer holds no question; the next read records `key_unwrapped` |
| `givenTheKeyServiceUnavailable_whenRead_then503WaitingAndNothingRecorded` | a key service that answers `KeyServiceUnavailableException` on `unwrap` |
| `givenALineThatDoesNotOpen_whenRead_thenUnreadableAndRecorded` | a vector line with its `trace_id` changed (`SealedLines.sealed(case, readable)`), its period covered: `opened.status` `unreadable`, no partial text; an `unreadable` event with `reason` `line` and its `line_id`; the other lines open |
| `givenAKeyThatDoesNotOpen_whenRead_thenEveryCoveredLineUnreadableAndOneEvent` | the row's `master_key_ref` set to another value: every covered line `unreadable`; one `unreadable` event, `reason` `key_changed`, `lines` 4; no `read` event |
| `givenThePeriodsEdges_whenRead_thenFromItsFirstInstantToTheNextDaysFirst` | an opening on `2026-10-19` alone covers `no-trace-id`; one on `2026-10-17` to `2026-10-18` covers none and unwraps nothing |
| `givenTheWholePath_whenAnAuditorRequestsAndAnApproverApproves_thenTheRequesterReadsUntilItExpires` | request, approve, read (text), eight hours, read (409, no text); the record holds `requested`, `approved`, `key_unwrapped`, `read`, `expired` in that order, and `verify` is `ok` |

- [ ] **Step 3: Run them.** `./gradlew :apps:backend:test --tests '*OpenedKeysTest*' --tests '*OpeningReadIntegrationTest*'`.
  Expected: FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run the backend's suite.** `./gradlew :apps:backend:test`. Expected: PASS.
- [ ] **Step 6: Commit.** `feat(backend): read a person's audit lines within an approved opening`

### Task 7: Exports within an opening

**After:** Task 6

**Touches a guarantee:** what leaves in clear. An export holds text only for the lines its opening covers.

**Files:**
- Modify: `apps/backend/…/application/AuditController.java`, `domain/audit/AuditExport.java`, `AuditService.java`
- Test: `application/OpeningReadIntegrationTest.java`, `domain/audit/AuditExportTest.java`

**Interfaces:**
- Consumes: `OpeningReader.read`, `Opened.clearLine` (Task 6).
- Produces: `GET /v1/audit/export` takes `opening`, `key_id` and `airlock`; `GET /v1/audit/events/{id}/export` takes
  `opening`.

```java
// AuditExport
public record Heading(String space, String search, String from, String to, Instant generated, String by, Long opening) {}
public byte[] pdf(List<AuditRepository.Row> rows, Map<Long, Opened> opened, Heading heading);
public byte[] xbrl(List<AuditRepository.Row> rows, Map<Long, Opened> opened, String from, String to);
```

| Format | A covered line, opened | A covered line, unreadable | Any other line |
|---|---|---|---|
| JSON | `{"id", …, "event": <as stored>, "opened": {…}}` | `"opened": {"status": "unreadable"}` | as today |
| PDF | Question, Answer, and Tools with each call's arguments (`read_records {"id": 3} (2 rows)`) | `Text: cannot be opened` | as today (`Text: sealed`) |
| XBRL | reported from `clearLine`: Question and Answer facts | no Question, no Answer | as today |

- The PDF's heading gains a field `Opening` with the id when one is named. Each export that served text writes one
  `read` event for all its lines.

- [ ] **Step 1: Write the tests.** `AuditExportTest`: `givenAnOpenedLine_whenPrinted_thenItsQuestionAnswerAndArguments`,
  `givenAnUnreadableLine_whenPrinted_thenCannotBeOpened`, `givenAnOpenedLine_whenReported_thenItsQuestionAndAnswerFacts`.
  `OpeningReadIntegrationTest`:

| Test | Asserts |
|---|---|
| `givenAnOpening_whenExportedInEachFormat_thenTextForItsLinesAlone` | `/export?opening=&space=acme&from=2026-10-16&to=2026-10-19`: the PDF holds the four questions of the 16th and `Text: sealed` for the 19th's; the XBRL has four `aisolate:Question` facts; the JSON's `opened` on the four alone; one `read` event per export, `lines` 4 |
| `givenAnOpening_whenOneEventIsExported_thenItsText` | `/events/{id}/export?opening=`: one line, `read` `lines` 1 |
| `givenAnExportWithoutAnOpening_whenMade_thenAsBefore` | no question in the PDF, no `aisolate:Question`, no `opened`, no event |
| `givenAnExpiredOpening_whenExported_then409AndNoFile` | |

- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** `./gradlew :apps:backend:test :libs:audit-report:test`. Expected: PASS.
- [ ] **Step 5: Commit.** `feat(backend): an export within an opening holds the text of its lines`

### Task 8: The AIsolate UI knows openings

**After:** Task 4, Task 5, Task 6, Task 7

**Files:**
- Create: `apps/frontend/src/lib/openings.ts`
- Modify: `apps/frontend/src/lib/roles.ts`, `lib/rail.ts`, `lib/api.ts`, `lib/audit.ts`,
  `components/Session.tsx`, `components/Sidebar.tsx`, `app/(app)/layout.tsx`
- Test: `lib/__tests__/openings.test.ts`, `lib/__tests__/rail.test.ts`, `lib/__tests__/roles.test.ts`,
  `lib/__tests__/audit.test.ts`, `lib/__tests__/api.test.ts`

**Interfaces:**
- Consumes: the API of Tasks 4 to 7.
- Produces:

```ts
// roles.ts
export const APPROVER = "aisolate-audit-approver";
export const mayApprove = (roles: readonly string[]) => roles.includes(APPROVER);
export const mayRequestOpenings = (roles: readonly string[]) => roles.includes(AUDITOR);
export const mayReadOpenings = (roles: readonly string[]) => isAdmin(roles) || roles.includes(AUDITOR) || mayApprove(roles);

// openings.ts
export type OpeningState = "requested" | "approved" | "denied" | "withdrawn" | "lapsed" | "closed" | "expired";
export type Opening = { id: number; key_id: string; subject: string | null; user: string | null; client: string | null;
  from: string; to: string; space: string | null; airlock: string | null; reason: string; requester: string;
  requester_role: "auditor" | "developer"; state: OpeningState; requested_at: string; decided_by: string | null;
  decided_at: string | null; note: string | null; expires_at: string | null; ended_at: string | null; mine: boolean };
export type OpeningsPage = { openings: Opening[]; next_cursor: string | null };
export type OpeningRecordEntry = { id: number; at: string; prev_hash: string; hash: string; event: OpeningEventBody };
export type OpeningsChain = Omit<ChainStatus, "space" | "airlock">;
export type OpeningAction = "approve" | "deny" | "withdraw" | "close" | "read";
export type OpeningForm = { key_id: string; from: string; to: string; space: string; airlock: string; reason: string };
export const STATES: Record<OpeningState, string>;            // "Requested", "Approved", "Denied", …
export function openingActions(o: Opening, approver: boolean): OpeningAction[];
export function eventLine(e: OpeningEventBody): string;       // one sentence per event, never a value it does not carry
export function requestProblems(f: OpeningForm): string[];    // as the backend names them
export function linesQuery(o: Opening): URLSearchParams;      // opening, key_id, from, to, space, airlock
export function concerns(o: Opening): string;                 // the user, else "client <client>", else "an unnamed person"

// audit.ts
export type Opened = { status: "opened"; question?: string | null; answer?: string | null;
  grounding?: Grounding | null; tools?: (Record<string, unknown> | null)[] } | { status: "unreadable" };
// AuditSummary gains opened?: { status: "opened"; question: string | null } | { status: "unreadable" };
// AuditDetail gains opened?: Opened

// api.ts
api.openings: { list, get, request, approve, deny, withdraw, close, events, verify }
api.audit.event(t, id, opening?); api.audit.lines(t, opening: Opening, cursor?); exportEvent(t, id, format, opening?);
api.audit.exportLines(t, opening: Opening, format)
```

- `openingActions`: `approve` and `deny` for an approver on a request as of now that is not `mine`; `withdraw` for
  `mine` and `requested`; `close` and `read` for `mine` and `approved`.
- `Session` gains `approver` and `requester` (holds `aisolate-auditor` itself). `Viewer` gains `approver`. The rail's
  top rows gain **Openings** (`/openings`, the icon `openings`, `EyeIcon`) for whoever `mayReadOpenings`, after Audit.
  An approver who is no admin, developer or auditor (`approvesOnly`) has Openings as their rail (and Build when a space
  lists them) and is sent from `/` to `/openings`. `trailOf`: `Openings`, `Openings › New request`,
  `Openings › Opening <id>`.

- [ ] **Step 1: Write the tests.**

| Test | Asserts |
|---|---|
| `who may approve, request and read openings` | each of `mayApprove`, `mayRequestOpenings`, `mayReadOpenings` over no role, admin, auditor, approver, both |
| `an approver alone has Openings for a rail and lands there` | `railOf("/")` rows; `redirectOf("/")` is `/openings` |
| `an auditor's rail has the Audit and Openings` | and the admin's has Openings after the Audit |
| `the trail names openings` | the three trails |
| `an opening offers each viewer their steps` | one case per row of the rule above, `lapsed` and `expired` offering nothing |
| `each event reads as one sentence` | each of the ten kinds; a `read` says how many lines; nothing prints `undefined` or `null` |
| `a request names its problems` | key id, dates, `to` before `from`, airlock without space, reason missing |
| `an opening's lines are asked for exactly` | `linesQuery` holds the six parameters, none for an absent scope |
| `a line read under an opening keeps its text in opened` | the types parse a fixture with `opened` |

- [ ] **Step 2: Run them.** `npm test -w apps/frontend`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the workspace's checks.** `npm run lint && npm run format && npm test && npm run build`.
  Expected: PASS.
- [ ] **Step 5: Commit.** `feat(frontend): the AIsolate UI's model of audit openings and its rail`

### Task 9: The Openings pages

**After:** Task 8

**Files:**
- Create: `apps/frontend/src/app/(app)/openings/page.tsx`, `openings/new/page.tsx`, `openings/[id]/page.tsx`,
  `components/OpeningTable.tsx`, `components/OpeningView.tsx`, `components/OpeningRecord.tsx`,
  `components/OpeningForm.tsx`
- Test: `components/__tests__/Openings.test.ts`

**Interfaces:**
- Consumes: Task 8's `lib/openings.ts`, `api.openings`, `useSession`.
- What each page shows:

| Page | Shows |
|---|---|
| `/openings` | `My requests` (whoever `mayRequestOpenings`), `Waiting for my approval` (whoever `mayApprove`), `History` and `Record`, each a section shown to who has it. A table row: the id, who it concerns (`concerns`), the period, the scope (`Every space`, the space, or `space/airlock`), the requester, the state as a chip, when requested; the row links to the opening. `Record` lists the events newest first with `eventLine` and shows the chain's line under its title (`chainLine`'s words) |
| `/openings/new` | The form: key id (from `?key_id=`), From and To (from `?from=`/`?to=`), the scope as three choices (`Every space`, `Space <s>`, `Airlock <s>/<a>`, the last two only when the address names them), Reason (a text area, 2,000 characters, counted as `NoteField` counts). Submit `Request opening`; the backend's field errors under their fields (`FormProblems`). On 201 it goes to the new opening |
| `/openings/[id]` | `Request`: who it concerns, the key id, the subject (`The identity provider's id of this person. A key service that asks for a grant per opening names it.`), the period, the scope, the reason, the requester and their role, when requested. `Decision`: the state, who decided, when, the note, until when it is open. The actions `openingActions` gives: Approve (an optional note), Deny (a required note), Withdraw and Close (each after `Confirm`). The opening's own record, newest first |
| Description, `/openings` | `Requests to read one person's audit text for a period. A request opens once an approver other than its requester approves it, and stays open for a limited time. Every step is on the record.` |

- [ ] **Step 1: Write the tests**, rendering the components with fixtures.

| Test | Asserts |
|---|---|
| `the openings list names who it concerns, the period and the state` | a client-only opening reads `client acme-chat` |
| `an approver sees Approve and Deny on another person's request and not on their own` | |
| `deny is refused without a note` | the button stays disabled until one is written |
| `the requester sees Withdraw on a request and Close on an approved opening` | each behind a confirmation |
| `the record lists its events as sentences, newest first, with the chain's state` | a broken chain says where |
| `the request form starts from the line it came from` | key id, dates and the two scope choices from the address |
| `the request form shows the backend's problems under their fields` | |

- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement**, with `@aisolate/ui`'s components as the Publication requests pages use them. Widen
  `chainLine`'s parameter in `lib/audit.ts` to the four fields it reads, so the record's chain uses it too.
- [ ] **Step 4: Run the workspace's checks.** Expected: PASS.
- [ ] **Step 5: Commit.** `feat(frontend): the Openings pages: requests, decisions and the record`

### Task 10: Reading in the AIsolate UI

**After:** Task 8, Task 9

**Files:**
- Modify: `apps/frontend/src/components/AuditEvent.tsx`, `app/(app)/audit/[id]/page.tsx`,
  `app/(app)/openings/[id]/page.tsx`, `components/AuditTable.tsx` (an optional question column)
- Test: `components/__tests__/Audit.test.ts`, `components/__tests__/Openings.test.ts`

**Interfaces:**
- Consumes: `api.audit.event(…, opening)`, `api.audit.lines`, `api.audit.exportLines`, `exportEvent(…, opening)`,
  `Opened` (Task 8).
- What changes:

| Where | Change |
|---|---|
| Audit event, a sealed line, a viewer who `mayRequestOpenings` | the action `Request opening`, to `/openings/new?key_id=…&space=…&airlock=…&from=<the line's UTC day>&to=<the same>` |
| Audit event, `?opening=<n>`, `opened.status` `opened` | the Question, Answer (grounded) and Tools sections of a clear line, filled from `opened`, the call labelled with its arguments; a note under the title `Read within opening <n>` linking to it; Export within the opening |
| Audit event, `?opening=<n>`, `unreadable` | the section `Question and answer` holding `This line cannot be opened. Its readable part is shown; the record notes it.` |
| Audit event, `?opening=<n>`, 503 `waiting for the key service` | a banner `Waiting for the key service: nothing is shown until it opens this person's key.` and the sealed view |
| Audit event, `?opening=<n>`, 403 or 409 | the backend's sentence as a banner, and the sealed view |
| Opening, the requester, `approved` | a section `Lines`: the covered lines (`api.audit.lines`), the audit list's columns plus the question, each linking to `/audit/<id>?opening=<n>`, paged; `Export as` for all of them |

- [ ] **Step 1: Write the tests.**

| Test | Asserts |
|---|---|
| `a sealed event offers an auditor to request its opening` | the link's address; none for the admin alone, none on a clear line |
| `an opened event shows its question, answer and arguments` | from `opened` |
| `an unreadable event says it cannot be opened and shows no text` | |
| `an event waiting for the key service shows nothing of its text` | |
| `an approved opening lists its lines with their questions for its requester` | and lists none for another reader |

- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** The clear sections plan B kept are reused, given the opened parts in place of the line's.
- [ ] **Step 4: Run the workspace's checks.** Expected: PASS.
- [ ] **Step 5: Commit.** `feat(frontend): request an opening from an event, and read its lines`

### Task 11: The chart *(mechanical: Sonnet 5.5)*

**After:** Task 2, Task 4

**Files**, in the existing clone at `/home/federico/reportix/aisolate/charts/aisolate`: it is on another session's
branch now. Before switching, check with `git status` and `git branch --show-current` that nothing is uncommitted and
ask Federico Cavalieri whether that session is done with it. If it is busy, ask him, offering "create a clone" and
"create a clone and remove it when done". Then branch `feat/audit-openings` from its `origin/main` after a fetch.
- Modify: `chart/values.yaml`, `chart/values.schema.json`, `chart/README.md`,
  `chart/templates/platform/backend/deployment.yaml`, `chart/files/keycloak/realm-operators.json`,
  `chart/templates/platform/keycloak/secret.yaml`, `chart/templates/platform/keycloak/deployment.yaml`,
  `chart/Chart.yaml`, the expected results under `tests/chart/`

- [ ] **Step 1: Add the values** beside `platform.audit.keys`, each with its `@param` line:
  `platform.audit.openings.approvals: 2` (`Approvals a request to read a person's audit text needs: 2, an approver
  other than its requester; 1, none`), `maxDays: 31` (`Longest period, in days, one request may name`), `hours: 8`
  (`How long an approved opening stays open`), `lapseDays: 7` (`Days after which an undecided request lapses`).
  Bounds as template refusals, as plan B's "As built" did: approvals 1 or 2, the others whole numbers from 1 to
  2147483647.
- [ ] **Step 2: Render them** on the backend's Deployment, quoted: `AISOLATE_AUDIT_OPENINGS_APPROVALS`, `_MAX_DAYS`,
  `_HOURS`, `_LAPSE_DAYS`, beside `AISOLATE_AUDIT_KEYS_NEW_PER_MINUTE`.
- [ ] **Step 3: Add the realm role** `aisolate-audit-approver` (`AIsolate UI: decides requests to read a person's
  audit text; reads no audit line`) to `realm-operators.json`, and the demo user `approver`
  (`approver@example.com`, that role, `${APPROVER_PASSWORD}`); add `approver` to the two password lists. Update the
  `@param` lines of `realms.operators.name`, `demoUsers` and `existingSecret` (`approver-password`).
- [ ] **Step 4: Bring the README's rows, the expected results and the chart's version** (the next patch above its
  `main`) up to date, as the chart's `CONTRIBUTING` says.
- [ ] **Step 5: Run the chart's tests.** `bash tests/chart/test.sh`. Expected: PASS.
- [ ] **Step 6: Commit**, signed off. `feat: audit openings: their four settings, the approver's realm role and the demo approver`

### Task 12: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10

**Files:**
- Modify: `docs/audit.md`, `docs/api.md`, `docs/security.md`, `docs/concepts.md`, `docs/configuration.md`,
  `docs/install.md`, `docs/verification.md`, `docs/compliance.md`, `taxonomy/audit/README.md`

- [ ] **Step 1: Write each page from the code as built**, not from this plan.

| Page | What it says |
|---|---|
| `docs/audit.md` | A section **Openings**: who requests, who approves, the states with their settings, how a read names its opening, what it serves and what comes back sealed, the five minutes, the record with its events and its chain, its stdout line, and the Openings page. "Reading it" gains the approver. "Export": what each format holds within an opening. The sentence "until openings exist" goes |
| `docs/api.md` | The nine endpoints with their bodies, answers and statuses; `opening` and `key_id` on the audit endpoints, `airlock` on `/export`; `opened`; decision 10's statuses |
| `docs/security.md` | The audit trail's layers gain openings and their record. Residual risks: while an opening is read the backend holds one person's private key in memory; a person's key opens all their lines, the period and scope are the backend's; with the `secret` provider a compromised backend can unwrap any key. "AIsolate opens a sealed line for nobody yet" goes |
| `docs/concepts.md` | The roles' table gains the approver; the auditor requests openings; the admin has no reading power beyond the auditor's |
| `docs/configuration.md` | The four variables, and `aisolate.audit.openings.interval` |
| `docs/install.md` | The realm role to create in the organisation's identity provider, two people by default and the setting that allows one, the demo `approver` |
| `docs/verification.md` | Re-running a sealed line's tool call needs its arguments, read within an opening |
| `docs/compliance.md` | Where it says nobody reads the text: an approved, recorded opening does |
| `taxonomy/audit/README.md` | A report exported within an opening has the Question and Answer facts of its lines |

- [ ] **Step 2: Check every sentence against the code**, and that no page still says sealed text cannot be read in
  AIsolate. `grep -rn -i "until openings\|nobody yet\|openings exist" docs/ taxonomy/` finds nothing.
- [ ] **Step 3: Commit.** `docs: audit openings: the requests, the approver, reading and the record`

### Task 13: The version, the suites and the merge requests

**After:** Task 11, Task 12

- [ ] **Step 1: Bring `origin/main` in.** `git fetch && git merge origin/main`. When it brings a migration numbered
  7 or above, rename `V7__audit_openings.sql` to the next free number and fix the tests that name it. Bump `version=`
  in `gradle.properties` to the next patch above `origin/main`'s.
- [ ] **Step 2: Run every suite.**
  - `./gradlew spotlessCheck check` (Docker up, uv on the PATH): the backend's, the identity library's, both
    airlocks' conformance runners among them
  - `npm run lint && npm run format && npm test && npm run build`

  Expected: all pass. Paste the summary lines into the merge request.
- [ ] **Step 3: Check the text.** `git log origin/main..HEAD` and `git diff origin/main --stat` hold no customer name
  and no forbidden word. Every commit is signed off.
- [ ] **Step 4: See it in the AIsolate UI.** Run the compose stack, the backend with `AISOLATE_AUDIT_INGEST_KEY` and
  `AISOLATE_AUDIT_KEY` set, and the frontend. Hand the ingest port the vectors' `exchange` line with its version's
  ingest token (`AuditIngestToken.of`: HMAC-SHA256 of `acme/hr/v1` under the ingest key). Sign in as `auditor`,
  `approver` and `auditor-approver` in turn: the rail, the event's `Request opening`, the form, the Openings page, the
  approval, the record and its chain, a withdrawal. Screenshot each for the merge request. The line's text does not
  open there (its key is the vectors', unknown to that backend): reading is proven by Task 6's integration test, and
  against an install by plan G's end-to-end run.
- [ ] **Step 5: Open the two merge requests.** First look at the open ones (`glab mr list -R aisolate/aisolate`): one
  live pipeline in the repository. Push `feat/audit-openings` and open its merge request from this clone; open the
  chart's from the chart's clone. Either order merges: the backend runs with its defaults without the chart's values.
  The description names:
  - the guarantee it touches (cryptography, authorization, what leaves in clear, the audit trail's record);
  - decisions 2, 4, 9, 10 and 14 of this plan;
  - that Keycloak imports a realm only when it is absent, so an install that exists creates the role
    `aisolate-audit-approver` by hand;
  - that an install rendered with `platform.keycloak.existingSecret` and `demoUsers` must add `approver-password`;
  - the chart's merge request, and the paragraph for the next release's notes.
- [ ] **Step 6: Wait.** For the pipeline, fix what fails, and for Federico Cavalieri to ask for the merge. Merge
  requests merge one at a time in ascending order.
- [ ] **Step 7: Close.** Add a section "As built" to this plan with what execution settled or changed. `cm progress`
  ticks each task. End with `cm handoff done --outcome "…"`, naming both merge requests' full URLs and what plan G
  finds: `requester_role` admits `developer`, `Access.openingRequester` is the auditor's alone, the record's events and
  the reading code are in `domain/opening`.

## As built

What execution settled or changed against the tasks above. The merge request's description holds every ruling with
its cost, and every item left for later.

**Beyond the tasks, found by a review of this work or by the merge with main**

- **The migration is `V8__audit_openings.sql`** (decision 20): main's conversation memory took `V7`. V8 needs nothing
  of V7: it uses V1's writer role and V5's `key_id`.
- **An unwrap whose read an end refused is recorded.** A read refused 409 after a fresh unwrap (the opening closed or
  expired while it was read) writes `key_unwrapped` alone, in a transaction of its own, before the refusal: every
  unwrap is on the record, as a KMS log of the same `Decrypt` expects. A read refused 503 because the record cannot be
  written records nothing, and serves nothing.
- **An operators' token without `sub` is refused** 403 `forbidden` on every openings call that needs the caller,
  before anything is read or written; `docs/install.md` lists `sub` among the operators' claims.
- **`lapseDays` is at most 36,500** (100 years), in the backend and the chart: a request's lapse is reckoned as
  `now - lapseDays`, and 2^31 days back is outside PostgreSQL's range, which stopped the expiry job and the waiting list.
  `hours` and `maxDays` keep 1 to 2147483647.
- **A key's removal stays on Spring's scheduler.** The final review feared a fixed-delay job could hold the one-shot
  removal past five minutes; measured on spring-context 7.1.0, it cannot (each job ran beside a removal due in 200 ms,
  which ran on time). `get` refuses a key past its bound whatever the removal does.
- **The UI's words hold on a one-approval install**: an opening opens "once it is approved (by default by an approver
  other than its requester)".
- **Main's install guide said openings did not exist** (its KMS section, written before this plan): it now says how a
  read unwraps within an opening, and that with `approvals: 1` a KMS grant is the only second person.

**Decisions as they ended**

- Decision 9: `key_id` filters the two listings, `GET /v1/audit/events` and `GET /v1/audit/export`; the single
  line's export takes `opening` alone. An opened line carries only the parts the line has (none is `null`), an
  unreadable one `{"status": "unreadable"}` alone.
- Decision 10: a caller whose token has no `sub` is refused 403 `forbidden` before the 404; the rest keeps its
  order.
- Decision 12: the key is kept until the earlier of five minutes after its unwrap and the opening's expiry, and only
  after the read's record commits; the scheduled removal holds a token, never the key.
- Decision 13: the record stamps each event's `at` itself, after the chain's lock, from the backend's clock; callers
  hand it the kind, the actor and the fields.
- Decision 16: only auditors request; `requester_role` admits `developer` for plan G, and
  `Access.openingRequester` is the auditor's alone.
- The auditor's role description is "AIsolate UI: reads the audit trail and requests to read a person's audit text",
  in the compose realm and the chart's.

**Per task**

- Task 4: `limit` and `id` reach the service as text, so a caller the role refuses is 403 whatever they sent; an id
  that is no number is 400 `id: an opening's id`, not 404.
- Task 5: every step reads the time after it holds the opening's row; the job takes the due rows with
  `FOR UPDATE SKIP LOCKED`.
- Task 7: the PDF heading names the opening, not the `key_id` and `airlock` filters.
- Task 9 and 10: the lists and the record page with **Load more**; a refused read shows the sealed line, never text
  kept from before (`shownFor`, `sealedAfter`, `LinesView`); the request form reads its address with
  `useSearchParams`, as a link's navigation needs.
- Task 11: the chart's upgrade note: an install with `platform.keycloak.existingSecret` and `demoUsers` adds
  `approver-password` to that Secret first, and an operators' realm already imported gains the role (and the demo
  user) by hand. A generated `keycloak` Secret gains the key on upgrade.

**Left for later**

- Plan G: developers' own requests (`requester_role` `developer`), `platform.audit.text: clear`, the end-to-end run
  that reads a line's text on an install.
- The conversation memory's `MemoryKeys` comment describes the scheduler as the final review feared; it is plan D's.
