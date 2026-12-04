# Audit Sealing Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Seal the text of every audit line inside the airlock pod with the asker's own key, in both runtimes, and
make the backend, the API and the AIsolate UI keep and show the readable part alone.

**Architecture:** At admission the pod takes the person's public key from a new endpoint on the backend's ingest port,
keeps it in a cache and carries it with the exchange. Before the line reaches stdout, the buffer or the network, the
pod seals the question, the answer, the grounding and each tool call's arguments. The Java and the Python airlock
implement the scheme separately; shared vectors under `conformance/cases/audit/` keep their lines interchangeable. The
backend takes sealed lines only, stores `key_id` and `text_mode` in place of the two text columns, and hands its
readers the line as stored. Nobody opens a line until plan C.

**Tech Stack:** Java 25 (`javax.crypto`, `java.net.http`), Spring Boot, Flyway, PostgreSQL 18 through Testcontainers;
Python 3.13 with `cryptography` (already locked, through `pyjwt[crypto]`) and httpx2; Next.js and TypeScript; Helm.

**Spec:** `docs/superpowers/specs/2026-12-02-audit-text-sealing-design.md`, sections 4, 5.1 to 5.4, 6, 9, 11, 12 and
13. This is plan B of its section 17. It builds on plan A (`docs/superpowers/plans/2026-12-02-person-keys.md`).

## Global Constraints

- **Sealed parts:** `question`, `answer`, `grounding`, `tools[].args`. Everything else stays readable, `tools[].error`,
  `reason` and `outcome` included.
- **The scheme:** one random AES-256-GCM key per line; each sealed part has its own random 96-bit nonce; the line key
  is wrapped with the person's RSA-3072 public key, RSA-OAEP with SHA-256.
- **Plain value of a part:** its JSON value, serialised canonically (sorted keys, no insignificant whitespace), UTF-8.
- **Additional authenticated data of a part:**
  `aisolate-audit-seal/v1|<space>|<airlock>|<version>|<ts>|<trace_id>|<key_id>|<part>`, where `<part>` is `question`,
  `answer`, `grounding` or `tools[<i>].args`, and a missing trace id is the empty string.
- **The sealed line** has `"text": "sealed"`, no `question`, `answer` or `grounding`, no `args` in its tool entries,
  and `"sealed": {"v": 1, "key_id": "pk_…", "wrapped_key": "<base64>", "parts": {…}}`. A part is
  `{"n": "<base64 nonce>", "c": "<base64 ciphertext and tag>"}`. `parts.tools` has one entry per tool call, `null`
  where the call recorded no arguments. A part the line does not have is absent.
- **A line that is not sealed** has `"text": "clear"` and its parts in place.
- **A person** is the token's `sub`. The pod's key cache is in memory, at most 10,000 entries, each kept one hour.
- **A request refused with 403** is sealed the same way.
- **The endpoint:** `POST /v1/audit/keys` on the ingest port, guarded by the airlock's ingest token. 200, 403, 429
  (default 60 new keys a minute per airlock, `platform.audit.keys.newPerMinute`), 503.
- **The table:** the `question` and `answer` columns go; `key_id` and `text_mode` (`sealed` or `clear`) come. The hash
  chain is unchanged, computed over the line as stored.
- **The pod cannot get a person's key:** the `platform.audit.failClosed` rule. Refuse with 503 `audit unavailable`
  (default); with the rule off, answer and drop the line, counted. A sealing install never writes a clear line.
- **Headless:** no backend, so no key: its stdout lines are always `clear`.
- **Both runtimes behave identically.** Every case under `conformance/cases/audit/` passes in both runners.
- **Not in this plan:** openings and "Request opening" (plan C); the `conversation` field (plan D); AWS KMS (plan F);
  `platform.audit.text` with its notice, `rules` and `obligations_hash`, the end-to-end test (plan G).
- **Repository conventions** (`CONTRIBUTING.md`): tests named `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert` (Python: `test_given_…_when_…_then_…`); one parameterised test for the same
  logic over several inputs; comments say why; Conventional Commits, each signed off (`git commit -s`); the
  vocabulary (airlock, version, space, exchange, AIsolate UI). A security property gets a test that fails when it
  breaks.
- **No names.** Nothing written here, in code, tests, commits or merge requests names a customer, its people or a
  product AIsolate was compared with.
- **No text in a message.** No log line, exception message or refusal carries a question, an answer, a tool argument
  or a line key.

## Decisions this plan takes

The design calls its names and parameters open to review. All are kept: the sealed line's field names, the additional
authenticated data, `POST /v1/audit/keys`, `platform.audit.keys.newPerMinute` and its 60, the cache's 10,000 entries
and one hour, `key_id` and `text_mode`. The code gives a reason to depart in two places, decisions 1 and 2.

1. **`q` stays on `GET /v1/audit/events`, without the question.** The design removes `q` because it "searches the
   question text". In the code `q` is the Audit page's one search over seven columns, of which the question is one
   (`AuditRepository.SEARCHED`), and a trace viewer's `?trace_id=` link lands on it. This plan takes the question out
   of it and keeps the six readable columns. `GET /v1/traces` has a `q` that searches the question alone: that one
   goes whole, with the Question field of the Tracing tab. **To confirm at approval.**
2. **The key request names the version too.** The design's body names the space, the airlock and the subject. The
   ingest token is derived per version (`AuditIngestToken.of(key, space, airlock, version)`), so the backend cannot
   check it without the version. The rate limit stays per airlock, over all its versions.
3. **Two more statuses**, as the ingest answers them: 401 without a token, 400 for a body that is no request or a
   subject no key can be for (`KeySubject.require`). A pod treats every answer but a usable 200 alike.
4. **The answer** is `{"key_id", "public_key", "algorithm"}`: the public key as base64 of its DER, the algorithm
   `RSA-OAEP-256`. A pod refuses any other algorithm, a key that is not RSA and one shorter than 3,072 bits.
5. **What the scheme leaves open.** RSA-OAEP uses MGF1 with SHA-256 and an empty label, as AWS KMS's
   `RSAES_OAEP_SHA_256` and plan A's `RsaPairs` do. The GCM tag is 128 bits and `c` is the ciphertext followed by the
   tag. `n`, `c` and `wrapped_key` are standard base64 with padding. In the additional authenticated data `<ts>` is the
   line's own `ts` text and `<i>` counts from 0. The grounding is sealed as the line holds it today, after the cell
   values are stripped. Canonical JSON is the line writer's own JSON with the keys sorted at every depth.
6. **Wire order.** `text` follows `client`. On a sealed line `sealed` comes last, so the readable fields stay
   together at the front of a SIEM's line: `ts, event, trace_id, space, airlock, version, revision, user, client,
   text, outcome, reason, tools, evidence, verifiers, figures, model, duration_ms, sealed`. A tool entry is `name,
   data_source, rows, rule_version, sql_hash, rows_hash, error`. `sealed` is `v, key_id, wrapped_key, parts`; `parts`
   is `question, answer, grounding, tools`. `parts.tools` is always there, `[]` without a tool call.
7. **When a pod seals.** A pod with an ingest seals; a pod without one (headless) writes `clear`. `AuditLog` decides
   from its own configuration, so no caller can ask a sealing pod for a clear line. Plan G adds the install setting.
8. **The key travels with the exchange.** Admission takes it and hands it to the exchange, which records with it. An
   exchange that was admitted is sealed and kept whatever happens to the cache or the backend afterwards.
9. **The pod derives the endpoint's address** from `AISOLATE_AUDIT_URL` by replacing its last path segment with
   `keys`. No new pod setting, and no change to the controller, the CRDs or the NetworkPolicies: it is the same port.
10. **One attempt per request.** 5 seconds to connect, 10 for the whole call, as the sink sends. A failure is not
    retried inside the request and is not cached: the next request asks again.
11. **Where the key is asked in admission:** after the buffer check (503) and the airlock lookup (404), before the
    role check (403), in both runtimes. A 404 writes no line, so it asks for no key.
12. **The backend takes sealed lines only**, and answers 400 to a line that is not sealed or that still carries a
    clear part. So the table cannot receive clear text, whatever a pod sends. Plan G lets `clear` lines in for a
    development install. An airlock pod of an older image would have its lines refused and dropped: acceptable only
    because no install exists.
13. **Lines stored before this plan** stay. The migration marks them `clear`, their chain still verifies, and the API
    and the AIsolate UI show their text as today.
14. **The rate limit is in memory**, so per backend replica, over the last 60 seconds, and counts creations alone: a
    person who has a key is never refused. A setting below 1 stops the backend at start.
15. **A test key pair is committed** in `conformance/cases/audit/sealing.json`, as base64 DER. Proving that one
    runtime opens what the other sealed needs a private key both read. It seals nothing outside that file.
16. **What the vectors pin.** With the line key and the nonces given, each part's `n` and `c` are compared byte for
    byte, which pins the canonical text and the additional authenticated data of both runtimes. RSA-OAEP is
    randomised, so the file holds one wrap of the line key made by each runtime and both runners open both.
17. **Exports.** JSON gives the line as stored. The PDF leaves out the question and the answer of a sealed line and
    prints `Text: sealed`. The XBRL report has no Question and no Answer fact for it: `libs/audit-report` already
    reports a missing field as no fact, so it gets a test and no change.
18. **Documentation.** This plan updates the pages whose behaviour it changes (Task 9). The install guide, the
    developer's page and the roles belong to plans C and G.

## Review Focus

1. **The mask function of RSA-OAEP.** The JDK's named transformation `OAEPWithSHA-256AndMGF1Padding` uses MGF1 with
   SHA-1 unless told otherwise. A pod sealing that way writes lines neither the other runtime nor a KMS-held key
   opens, and nothing shows it until an opening. Expected: MGF1 with SHA-256 in both. Tests in Tasks 1 and 2: each
   runner opens the other runtime's committed wrap.
2. **The key is gone after admission** (the backend stops, the cache entry expires or is evicted during a long
   exchange). Expected: the line is sealed with the key admission took, and kept. Tests in Tasks 5 and 6.
3. **A person no key can be made for now** (the 61st new person of a minute; a `sub` longer than 1,024 bytes; the key
   service down). Expected: 503 `audit unavailable` and no model call; with `failClosed` off the exchange runs and its
   line is dropped and counted; in neither case a clear line. A minute later the 61st person is served without a
   restart. Tests in Tasks 3, 5 and 6.
4. **Awkward text.** A question holding `|`, a newline, U+001F, non-ASCII and astral characters; arguments with nested
   objects in unsorted key order, a decimal, `{}`; a failed call between two that ran. Expected: every part opens to
   the exact value, and `parts.tools` keeps each call's position. Vector `awkward-text` and `failed-call-between-two`,
   Tasks 1 and 2.
5. **A database that already holds lines.** Expected: the migration succeeds on a non-empty append-only table, the old
   lines read as `clear`, and `GET /v1/audit/verify` still says `ok`. Test in Task 4.

## File structure

| File | Responsibility |
|---|---|
| `conformance/cases/audit/sealing.json` | The shared vectors: a test key pair, lines, the randomness, the sealed lines |
| `conformance/cases/audit/audit-event.schema.json`, the four example lines | The line with `text`, clear and sealed |
| `apps/airlock/…/domain/chat/audit/SealingKey.java`, `AuditSeal.java` | A person's public key; sealing a line and marking it clear |
| `apps/airlock/…/domain/chat/audit/AuditKeys.java`, `AuditKeyUnavailableException.java` | The pod's key client and its cache |
| `apps/airlock/…/domain/chat/audit/AuditLog.java` | Decides sealed or clear; never writes a clear line when sealing |
| `apps/airlock/…/domain/airlock/Admitted.java`, `AirlockAdmissionService.java` | Admission takes the key |
| `apps/airlock-python/src/aisolate_airlock/seal.py`, `audit_keys.py`, `audit.py`, `app.py`, `exchange.py` | The same, in Python |
| `apps/backend/…/application/AuditKeyController.java`, `domain/audit/AuditKeyService.java`, `NewKeyLimiter.java` | The key endpoint and its rate limit |
| `apps/backend/…/infrastructure/audit/AuditIngestPort.java` | The ingest port answers the third endpoint |
| `apps/backend/src/main/resources/db/migration/V5__audit_sealing.sql` | The table's change |
| `apps/backend/…/domain/audit/AuditLine.java`, `AuditRepository.java`, `AuditService.java`, `AuditExport.java` | What a line must be, its columns, its readers |
| `apps/frontend/src/lib/audit.ts`, `lib/trace.ts`, `components/AuditEvent.tsx`, `AuditTable.tsx`, `TraceTable.tsx`, `TraceSteps.tsx`, `MonitoringFilters.tsx` | The readable part in the AIsolate UI |

`apps/airlock/…` stands for `apps/airlock/src/main/java/com/reportix/aisolate/airlock`, `apps/backend/…` for
`apps/backend/src/main/java/com/reportix/aisolate/backend`; tests sit under the same packages in `src/test/java`.

**Models when executed with subagents:** Tasks 1 to 6 touch a guarantee and run on Fable 5.2. Task 7 runs on
Opus 5.5. Tasks 8 and 9 are mechanical and run on Sonnet 5.5. Every reviewer runs on Fable 5.2.

---

### Task 1: The seal in Java, and the shared vectors

**Touches a guarantee:** cryptography. How a line's text is sealed, and what does not open.

**Files:**
- Create: `apps/airlock/…/domain/chat/audit/SealingKey.java`, `AuditSeal.java`
- Create: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/support/SealOpener.java`
- Create: `conformance/cases/audit/sealing.json`
- Modify: `conformance/README.md`
- Test: `apps/airlock/src/test/java/…/domain/chat/audit/AuditSealTest.java`, `SealingConformanceTest.java`

**Interfaces:**
- Produces, in `com.reportix.aisolate.airlock.domain.chat.audit`:

```java
/** A person's audit key as the backend answered it. */
public record SealingKey(String keyId, RSAPublicKey publicKey) {
  /** IllegalArgumentException: a key id that is not pk_ and 16 hex digits, bytes that are no RSA key, fewer than 3,072 bits. */
  public static SealingKey of(String keyId, byte[] subjectPublicKeyInfo);
}

public final class AuditSeal {
  public static final String ALGORITHM = "RSA-OAEP-256";

  /** The line with "text":"clear" after client, nothing else changed. */
  public static ObjectNode clear(ObjectNode line);

  /**
   * The sealed line, in the wire order of decision 6. `line` is the line as AuditLog builds it, grounding stripped,
   * without text. `random` answers that many fresh random bytes; it is asked for the line key (32) first, then for
   * one nonce (12) per part the line has, in the order question, answer, grounding, tools[0].args, tools[1].args, …
   */
  public static ObjectNode seal(ObjectNode line, SealingKey key, IntFunction<byte[]> random);
}
```

- Produces, in `com.reportix.aisolate.airlock.support` (tests only; plan C writes the backend's own opener against
  the same file):

```java
public final class SealOpener {
  /** Each part's plain JSON text by its name: question, answer, grounding, tools[0].args, … GeneralSecurityException when the wrapped key or any part does not open. */
  public static Map<String, String> open(JsonNode sealedLine, byte[] privateKeyPkcs8) throws GeneralSecurityException;
  public static byte[] lineKey(JsonNode sealedLine, byte[] privateKeyPkcs8) throws GeneralSecurityException;
}
```

- Produces `conformance/cases/audit/sealing.json`, which Tasks 2, 4, 5 and 6 read:

```json
{"description": "…; the key pairs are test keys and seal nothing outside this file",
 "key": {"key_id": "pk_00000000000000a1", "public_key": "<base64 DER SubjectPublicKeyInfo>", "private_key": "<base64 PKCS#8 DER>"},
 "other_key": {"key_id": "pk_00000000000000b2", "public_key": "…", "private_key": "…"},
 "line_key": "<base64, 32 bytes>",
 "wrapped_keys": {"java": "<line_key wrapped under key by the Java airlock>", "python": "<added by Task 2>"},
 "cases": [{"id": "…",
            "line": {"…": "the line before sealing, in wire order, without text"},
            "nonces": ["<base64, 12 bytes>", "… one per part, in the order random is asked"],
            "expect": {"line": {"…": "the sealed line in wire order, sealed.wrapped_key left out"}}}]}
```

- The cases, by id:
  - `exchange`: the values of `cases/audit/exchange.json`: a question, an answer, a grounding, one call with arguments.
  - `refusal`: the values of `refusal.json`: a question alone, `tools` empty.
  - `error-without-answer`: the values of `error.json`: `answer` and `grounding` null, a `ts` without a fraction.
  - `failed-call-between-two`: three calls; the second failed (`args` null, `error` `login_refused`), the third ran
    with `{}`.
  - `no-trace-id`: `trace_id` null.
  - `awkward-text`: the question `a|b` + newline + tab + U+001F + `é 日本 😀 "\`; arguments
    `{"z": {"b": 1, "a": [true, null, 0.5]}, "a": "x|y"}`.
- The tampers, each applied to `exchange` sealed under `key` with `wrapped_keys.java`. After each, `SealOpener.open`
  throws:

| Id | Change |
|---|---|
| `ciphertext-flipped`, `tag-flipped`, `nonce-flipped` | the first byte of `parts.question.c`, its last byte, the first byte of `parts.question.n` |
| `part-moved-within-the-line` | `parts.answer` put in place of `parts.question` |
| `sealed-moved-to-another-line` | the whole `sealed` put on the readable fields of `no-trace-id` |
| `space-changed`, `airlock-changed`, `version-changed`, `ts-changed`, `trace-id-changed` | that readable field changed by one character |
| `key-id-changed` | `sealed.key_id` set to `other_key`'s |
| `wrapped-key-flipped` | the first byte of `sealed.wrapped_key` |
| `another-persons-key` | opened with `other_key`'s private key |

- [ ] **Step 1: Write `AuditSealTest`.** It makes one RSA-3072 pair in `@BeforeAll`.

| Test | Asserts |
|---|---|
| `givenALine_whenSealed_thenItHoldsNoTextAndOpensToIt` | `text` is `sealed`; no `question`, `answer` or `grounding` key; no tool entry has `args`; `sealed.v` is 1 and `sealed.key_id` the key's; the sealed line's text contains neither the question, the answer nor an argument's value; `SealOpener.open` gives each part, equal as JSON to the line's value |
| `givenALine_whenSealed_thenItsKeysAreInWireOrder` | the key order of decision 6, at each of the three levels |
| `givenALine_whenSealedTwice_thenNothingRepeats` | `wrapped_key`, and every part's `n` and `c`, differ between the two |
| `givenALineWithoutAnAnswer_whenSealed_thenThatPartIsAbsent` | no `parts.answer`, no `parts.grounding`, `parts.tools` is `[]` |
| `givenAFailedCallBetweenTwo_whenSealed_thenItsEntryIsNull` | `parts.tools` is a part, `null`, a part; the third opens to `{}` |
| `givenASealedLine_whenTampered_thenItDoesNotOpen` | one case per row of the tamper table |
| `givenALine_whenMarkedClear_thenTextFollowsClientAndTheRestIsUntouched` | the keys in order with `text` after `client`; every other value as it was |
| `givenBytesThatAreNoAuditKey_whenTaken_thenRefused` | an EC public key, an RSA-2048 key, eight random bytes and the key id `pk_1`: each is an `IllegalArgumentException` |

- [ ] **Step 2: Run it.** `./gradlew :apps:airlock:test --tests '*AuditSealTest*'`. Expected: FAIL, the classes do
  not exist.
- [ ] **Step 3: Implement `SealingKey`, `AuditSeal` and `SealOpener`.** `Cipher.getInstance("RSA/ECB/OAEPPadding")`
  with `new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)`: never the
  transformation's name alone (Review Focus 1). `AES/GCM/NoPadding` with a 128-bit tag. A part's plain text is its
  node read into plain values and written with the keys sorted, as the backend's `AuditLine.CANONICAL` does.
- [ ] **Step 4: Run it.** Expected: PASS.
- [ ] **Step 5: Write `SealingConformanceTest` and the file without `expect` and without `wrapped_keys`.** Make the
  two key pairs once (`openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -outform DER`, the public half
  with `openssl pkey -pubout -outform DER`), and the line key and the nonces with `openssl rand -base64`.

| Test | Asserts |
|---|---|
| `givenACase_whenSealedWithItsRandomness_thenTheLineOfTheCase` | `seal(line, key, the case's line key and nonces)` with `sealed.wrapped_key` removed is `expect.line`, compared as text in key order; without an `expect` it fails and prints the line |
| `givenACase_whenSealed_thenItsWrappedKeyOpensToTheLineKey` | `SealOpener.lineKey` of the sealed line is `line_key` |
| `givenACase_whenItsLineIsOpenedWithEitherRuntimesWrap_thenTheTextOfTheCase` | for each entry of `wrapped_keys`: `expect.line` with that wrap opens, and each part equals the case's `line` value |
| `givenTheExchange_whenTampered_thenItDoesNotOpen` | the tamper table, on the file's line |

- [ ] **Step 6: Run it and read what Java seals.** `./gradlew :apps:airlock:test --tests '*SealingConformanceTest*'`.
  Expected: FAIL, printing each line. Before pinning, check each against the Global Constraints and decision 6: the
  absent parts, the `null` entry, the key order, no readable field changed. A line that breaks a rule is a bug in
  `AuditSeal`: fix it there, never in the file.
- [ ] **Step 7: Pin `expect.line` of each case and `wrapped_keys.java`.** Run again. Expected: PASS.
- [ ] **Step 8: Add the README's row and section** `audit/sealing.json`: the format, the cases, the tamper table, the
  order in which the randomness is asked, that the expected lines were produced by the Java airlock, and that the key
  pairs are test keys.
- [ ] **Step 9: Commit.** `feat(airlock): seal an audit line's text, with the vectors both runtimes share`

### Task 2: The seal in Python, against the same vectors

**After:** Task 1

**Touches a guarantee:** cryptography. The second implementation of the scheme, held to the first.

**Files:**
- Create: `apps/airlock-python/src/aisolate_airlock/seal.py`
- Modify: `apps/airlock-python/pyproject.toml` and `uv.lock` (`cryptography==50.0.2`, the version the lock already
  holds, now named because the airlock imports it), `apps/airlock-python/tests/support.py`
- Modify: `conformance/cases/audit/sealing.json` (`wrapped_keys.python`), `conformance/README.md` (the Python runner)
- Test: `apps/airlock-python/tests/test_seal.py`, `apps/airlock-python/tests/conformance/test_sealing.py`

**Interfaces:**
- Consumes: `conformance/cases/audit/sealing.json` and the tamper table (Task 1).
- Produces, in `aisolate_airlock.seal`:

```python
ALGORITHM = "RSA-OAEP-256"

class SealingKey(NamedTuple):
    key_id: str
    public_key: RSAPublicKey

def sealing_key(key_id: str, spki: bytes) -> SealingKey: ...   # ValueError, as SealingKey.of refuses
def clear(line: dict) -> dict: ...                             # "text": "clear" after client
def seal(line: dict, key: SealingKey, random: Callable[[int], bytes] = os.urandom) -> dict: ...   # asked as Java's
```

- Produces, in `tests/support.py`: `open_sealed(line: dict, private_key_pkcs8: bytes) -> dict[str, str]` and
  `line_key(line: dict, private_key_pkcs8: bytes) -> bytes`, which raise when anything does not open.

- [ ] **Step 1: Write `tests/test_seal.py` and `tests/conformance/test_sealing.py`**: the tests of Task 1's two
  tables under their Python names, parameterised by case id and by tamper id. The line is compared with
  `jsonw.dumps(sealed) == jsonw.dumps(expect_line)`. The sealed lines and the four example lines also validate against
  `audit-event.schema.json` once Task 5 has changed it: leave that assertion to Task 6.
- [ ] **Step 2: Run them.** `cd apps/airlock-python && uv run pytest tests/test_seal.py tests/conformance/test_sealing.py`.
  Expected: FAIL, no module `seal`.
- [ ] **Step 3: Implement `seal.py` and the two helpers.** `padding.OAEP(mgf=padding.MGF1(hashes.SHA256()),
  algorithm=hashes.SHA256(), label=None)`, `AESGCM`, the plain text with `jsonw.dumps(value, sort_keys=True)`.
- [ ] **Step 4: Run them.** Expected: PASS, except the wrap `python`, which the file does not hold yet.
- [ ] **Step 5: Add `wrapped_keys.python`**: the line key wrapped under `key` by `seal.py`. Run both runners:
  `uv run pytest tests/conformance/test_sealing.py` and `./gradlew :apps:airlock:test --tests '*SealingConformanceTest*'`.
  Expected: PASS in both. Java now opens a wrap Python made, and Python one Java made.
- [ ] **Step 6: Commit.** `feat(airlock-python): seal an audit line's text as the Java airlock does`

### Task 3: The key endpoint on the ingest port

**Touches a guarantee:** admission and authorization. Who may have a key made, on which port, and how many.

**Files:**
- Create: `apps/backend/…/application/AuditKeyController.java`, `domain/audit/AuditKeyService.java`,
  `domain/audit/NewKeyLimiter.java`
- Modify: `apps/backend/…/infrastructure/audit/AuditIngestPort.java`, `infrastructure/keys/KeyServiceProperties.java`,
  `infrastructure/keys/KeyServiceConfig.java`, `apps/backend/src/main/resources/application.properties`
- Test: `domain/audit/NewKeyLimiterTest.java`, `application/AuditKeyIntegrationTest.java`,
  `infrastructure/keys/KeyServiceConfigTest.java`

**Interfaces:**
- Consumes (plan A): `PersonKeyDirectory.find` and `getOrCreate`, which must be asked outside a transaction;
  `KeyPurpose.AUDIT_TEXT`; `KeySubject.require`; `KeyServiceUnavailableException`; `AuditIngestToken.matches`.
- Produces the endpoint Tasks 5 and 6 call:

```
POST /v1/audit/keys        the ingest port alone; Authorization: Bearer <the version's ingest token>
{"space": "hr-acme", "airlock": "acme-hr", "version": "v1", "subject": "<the token's sub>"}

200 {"key_id": "pk_3f9c1e7a52b04d18", "public_key": "<base64 DER SubjectPublicKeyInfo>", "algorithm": "RSA-OAEP-256"}
```

| Status | When, checked in this order |
|---|---|
| 401 | no bearer token |
| 400 | the body is larger than 4 KiB, is no JSON object, or lacks a non-blank string `space`, `airlock`, `version` or `subject`; the detail names the field |
| 403 | the token is not the ingest token of that space, airlock and version |
| 400 | a subject no key can be for; the detail is `KeySubject.require`'s sentence |
| 200 | the person has a key: answered without the limiter and without the key service |
| 429 | the airlock made `newPerMinute` keys in the last 60 seconds |
| 503 | `KeyServiceUnavailableException` |
| 200 | the key just made, or the one another caller stored first |

- Produces:

```java
/** At most perMinute acquisitions per airlock in any 60 seconds. In memory: each backend replica counts its own. */
public class NewKeyLimiter {
  public NewKeyLimiter(int perMinute, InstantSource clock);
  public synchronized boolean tryAcquire(String airlock);   // "<space>/<airlock>"
}

@Service
public class AuditKeyService {
  public record Issued(String keyId, byte[] publicKey) {}
  /** AuditException with the statuses above. */
  public Issued keyFor(String token, String json);
}
```

- `KeyServiceProperties` gains `@DefaultValue("60") int newPerMinute`, bound from
  `aisolate.audit.keys.new-per-minute=${AISOLATE_AUDIT_KEYS_NEW_PER_MINUTE:60}`. A value below 1 stops the backend at
  start with a message naming `AISOLATE_AUDIT_KEYS_NEW_PER_MINUTE`. `KeyServiceConfig` makes the check and provides
  the `NewKeyLimiter` bean on `InstantSource.system()`.
- `AuditIngestPort.KEYS_PATH = "/v1/audit/keys"`; its filter admits `POST` to it on the ingest port, and the API port
  answers it 404.

- [ ] **Step 1: Write `NewKeyLimiterTest`.**

| Test | Asserts |
|---|---|
| `givenALimitOfThree_whenAFourthComesWithinTheMinute_thenRefused` | three `true`, then `false` |
| `givenARefusedAirlock_whenSixtySecondsPassedSinceItsFirst_thenAdmittedAgain` | with a clock moved by hand: `false` at 59 s, `true` at 60 s, and only one more |
| `givenOneAirlockAtItsLimit_whenAnotherAsks_thenAdmitted` | the limit is per airlock |
| `givenAHundredCallersAtOnce_whenTheLimitIsSixty_thenSixtyAreAdmitted` | exactly 60 `true` |

- [ ] **Step 2: Write `AuditKeyIntegrationTest`**, on the ingest port with real tokens, as `AuditIntegrationTest`
  calls the ingest.

| Test | Asserts |
|---|---|
| `givenAPersonWithoutAKey_whenAsked_thenAKeyIsMadeAndAnswered` | 200; `key_id` matches `^pk_[0-9a-f]{16}$`; `public_key` decodes to an RSA key of 3,072 bits; `algorithm` is `RSA-OAEP-256`; `person_keys` holds one row for the subject, purpose `audit-text` |
| `givenAPersonWithAKey_whenAskedAgain_thenTheSameKey` | from the same version, another version of the airlock and another airlock: one `key_id`, one row |
| `givenEightPodsAskingForOneNewPerson_whenAtOnce_thenAllGetTheSameKey` | one `key_id` in eight answers, one row |
| `givenNoToken_whenAsked_then401` | and no row |
| `givenATokenThatIsNotThatVersions_whenAsked_then403` | another version's ingest token, another airlock's, the version's code token: 403, no row |
| `givenABodyThatIsNoRequest_whenAsked_then400` | not JSON; an array; each of the four fields missing, blank and a number; 5 KiB: 400, no row |
| `givenASubjectNoKeyIsFor_whenAsked_then400` | 1,025 bytes; one holding U+0000: 400, no row |
| `givenTheLimitReached_whenANewPersonAsks_then429AndAKnownPersonIsStillServed` | with `new-per-minute=2`: the third new subject is 429 and has no row; the first subject again is 200; a new subject of another airlock is 200 |
| `givenTheKeyServiceUnavailable_whenANewPersonAsks_then503AndAKnownPersonIsStillServed` | with a key service that answers `KeyServiceUnavailableException` |
| `givenTheApiPort_whenTheKeyEndpointIsCalled_then404` | and `GET` on the ingest port is 404 |

- [ ] **Step 3: Add the case to `KeyServiceConfigTest`**: `givenNewPerMinuteBelowOne_whenStarted_thenRefused`, for 0
  and -1; the message names the variable.
- [ ] **Step 4: Run them.** `./gradlew :apps:backend:test --tests '*NewKeyLimiterTest*' --tests '*AuditKeyIntegrationTest*' --tests '*KeyServiceConfigTest*'`.
  Expected: FAIL.
- [ ] **Step 5: Implement.** The controller holds no `@Transactional`. The limiter is asked only after `find` answered
  no key.
- [ ] **Step 6: Run them.** Expected: PASS.
- [ ] **Step 7: Commit.** `feat(backend): a person's audit key for an airlock pod, on the ingest port`

### Task 4: The table, the ingest and the readers

**After:** Task 1

**Touches a guarantee:** what is stored and what the readers are given. The table cannot receive clear text.

**Files:**
- Create: `apps/backend/src/main/resources/db/migration/V5__audit_sealing.sql`
- Modify: `apps/backend/…/domain/audit/AuditLine.java`, `AuditRepository.java`, `AuditService.java`,
  `AuditExport.java`, `application/AuditController.java`, `application/TraceController.java`,
  `domain/trace/TraceService.java`
- Create: `apps/backend/src/test/java/com/reportix/aisolate/backend/support/SealedLines.java`
- Test: create `domain/audit/AuditLineTest.java`, `domain/audit/AuditSealingMigrationTest.java`; modify
  `application/AuditIntegrationTest.java`, `TraceIntegrationTest.java`, `AirlockIntegrationTest.java`,
  `SpacesResetIntegrationTest.java`, `domain/audit/AuditExportTest.java`,
  `libs/audit-report/src/test/java/com/reportix/aisolate/auditreport/AuditReportTest.java`

**Interfaces:**
- Consumes: `conformance/cases/audit/sealing.json` (Task 1), read through `aisolate.conformance.dir`.
- Produces, for tests: `SealedLines.sealed(String caseId)`, the case's `expect.line` with `wrapped_keys.java` as JSON
  text; `SealedLines.sealed(String caseId, Map<String, Object> readable)`, the same with those readable fields
  replaced, for a test that needs its own space, airlock, version, user, time or trace id (such a line no longer
  opens, which the backend never tries); and `SealedLines.clear(String caseId)`, the case's `line`.
- The migration:

```sql
ALTER TABLE audit_events
    DROP COLUMN question,
    DROP COLUMN answer,
    ADD COLUMN key_id text CHECK (key_id ~ '^pk_[0-9a-f]{16}$'),
    ADD COLUMN text_mode text NOT NULL DEFAULT 'clear' CHECK (text_mode IN ('sealed', 'clear')),
    ADD CHECK ((text_mode = 'sealed') = (key_id IS NOT NULL));
-- every line stored from now on names its mode
ALTER TABLE audit_events ALTER COLUMN text_mode DROP DEFAULT;
```

- `AuditLine.Columns` loses `question` and `answer` and gains `keyId` and `textMode` after `reason`. Read from a
  body: `textMode` is `sealed` when `text` is `"sealed"`, otherwise `clear` (a line stored before this plan has no
  `text`); `keyId` is `sealed.key_id` when it is a string.
- `AuditLine.parse` refuses, after its present checks and with 400:

| Line | Detail |
|---|---|
| `text` is not `"sealed"` | `text: sealed is required` |
| a key `question`, `answer` or `grounding`, null included | `<name>: not on a sealed line` |
| a tool entry with a key `args` | `tools[<i>].args: not on a sealed line` |
| `sealed` is no object, `v` is not 1, `key_id` is not `pk_` and 16 hex digits, `wrapped_key` is no non-blank string, `parts` is no object, `parts.tools` is no array as long as `tools` | `sealed: ` and which |

- `AuditRepository.Filter` and `AuditService.list` lose `question`; `SEARCHED` loses `question`. `TraceService.list`
  and `GET /v1/traces` lose `q`; the trace summary loses `question`.
- `AuditController.SummaryDTO` loses `question` and gains `text` (the row's `text_mode`) and `keyId` after `reason`.
  `GET /v1/audit/events/{id}` and the JSON export keep giving the line as stored.
- `AuditExport.pdf`: a sealed line prints no Question and no Answer, and a field `Text` with `sealed`; a clear line
  prints both, read from its body.

- [ ] **Step 1: Write `AuditLineTest`.**

| Test | Asserts |
|---|---|
| `givenASealedLineOfTheVectors_whenParsed_thenItsColumnsNameTheKeyAndTheMode` | per case: `textMode` `sealed`, `keyId` the vector key's |
| `givenALineThatIsNotSealed_whenParsed_thenRefused` | each case's clear line; `text` `clear`; `text` missing; `text` `SEALED`: 400 `text: sealed is required` |
| `givenASealedLineThatStillCarriesText_whenParsed_thenRefused` | `question`, `answer` and `grounding`, each with a value and as null; `tools[0].args`: 400 naming it |
| `givenASealedLineWhoseSealIsMalformed_whenParsed_thenRefused` | one case per condition of the table's last row |
| `givenALineStoredBeforeSealing_whenItsColumnsAreRead_thenClearAndWithoutAKey` | `columnsOf` of `cases/audit/exchange.json` without `text` |

- [ ] **Step 2: Write `AuditSealingMigrationTest`**, in a database of its own (`OwnDatabase`):
  `givenLinesStoredBeforeSealing_whenMigrated_thenTheyAreClearAndTheirChainVerifies`. Flyway to version 4; two chained
  lines of one airlock inserted as the earlier code stored them, text columns filled; Flyway to version 5. Asserts: the
  table has no column `question` or `answer`; both rows have `text_mode` `clear` and no `key_id`; `verify` says `ok`
  with 2 events; an `UPDATE` of a row is still refused.
- [ ] **Step 3: Rework the integration tests onto `SealedLines`**, and add to `AuditIntegrationTest`:

| Test | Asserts |
|---|---|
| `givenAClearLine_whenIngested_then400AndNothingIsStored` | with the right token; the count of rows is unchanged |
| `givenSealedLines_whenListed_thenTextAndKeyIdAndNoQuestion` | each summary has `text` `sealed` and `key_id`; the JSON has no `question` key |
| `givenAWordOfAStoredQuestion_whenSearched_thenNothingIsFound` | `q` with it finds nothing; `q` with the line's user, and with its trace id, finds the line |
| `givenASealedLine_whenRead_thenTheLineAsStored` | `event` holds `sealed` whole; `hash` is `sha256(prev_hash + event as stored)` |
| `givenSealedLines_whenStored_thenTheTableHoldsNoKnownText` | after every case: no `body` contains the case's question, its answer or an argument's value |
| `givenSealedLines_whenExported_thenJsonAsStoredAndNoTextInPdfOrXbrl` | JSON: the lines as stored; the PDF's text holds `Text` `sealed` and neither question nor answer; the XBRL has no `aisolate:Question` and no `aisolate:Answer` |

  `TraceIntegrationTest`: the summaries carry no `question`. `AuditReportTest` gains
  `givenASealedLine_whenReported_thenNoQuestionAndNoAnswerFact`, which also checks that a logged `dont_know` stays.
- [ ] **Step 4: Run them.** `./gradlew :apps:backend:test :libs:audit-report:test`. Expected: FAIL in the backend.
- [ ] **Step 5: Implement** the migration and the changes above.
- [ ] **Step 6: Run them.** Expected: PASS.
- [ ] **Step 7: Commit.** `feat(backend): the audit table takes sealed lines only and keeps no text column`

### Task 5: The Java airlock seals its lines

**After:** Task 1

**Touches a guarantee:** what leaves the pod in clear, and admission. A sealing pod never writes a clear line.

**Files:**
- Create: `apps/airlock/…/domain/chat/audit/AuditKeys.java`, `AuditKeyUnavailableException.java`,
  `domain/airlock/Admitted.java`
- Modify: `apps/airlock/…/domain/chat/audit/AuditLog.java`, `domain/airlock/AirlockAdmissionService.java`,
  `domain/chat/AgentLoopService.java`, `application/ChatController.java`, `infrastructure/config/ChatConfig.java`
- Modify: `conformance/cases/audit/audit-event.schema.json`, `exchange.json`, `refusal.json`, `error.json`,
  `tool-error.json`, `conformance/README.md`
- Test: create `domain/chat/audit/AuditKeysTest.java`, `application/SealedChatIntegrationTest.java`; modify
  `domain/chat/audit/AuditLogTest.java`, `domain/airlock/AirlockAdmissionServiceTest.java`,
  `domain/chat/AuditConformanceTest.java`, and every test that calls a changed signature

**Interfaces:**
- Consumes: `SealingKey`, `AuditSeal`, `SealOpener` (Task 1). The endpoint of Task 3, by its contract alone: the
  tests answer it from a stub (`com.sun.net.httpserver.HttpServer`, as `AuditSinkTest` does).
- Produces:

```java
public class AuditKeys {
  /** No ingest: enabled() is false. */
  public static final AuditKeys OFF;
  static final int MAX_ENTRIES = 10_000;
  static final Duration KEPT = Duration.ofHours(1);

  public AuditKeys(URI keysUrl, Path tokenFile, InstantSource clock);
  /** http://backend.ns.svc:8085/v1/audit/events gives http://backend.ns.svc:8085/v1/audit/keys */
  public static URI keysUrlOf(URI ingestUrl);
  public boolean enabled();
  /** From the cache, else from the backend. AuditKeyUnavailableException for anything but a usable 200. */
  public SealingKey keyOf(String space, String airlock, String version, String subject);
}

// AuditLog
public AuditLog(JsonMapper jsonMapper, MeterRegistry meters, AuditSink sink, boolean stdout, AuditKeys keys, boolean failClosed);
/** Null when this pod does not seal, and when the key cannot be had and the pod does not fail closed. AuditKeyUnavailableException when it does. */
public SealingKey sealingKey(String space, String airlock, String version, String subject);
/** A sealing pod: sealed with the key; without one, nothing is written and aisolate.audit.dropped counts it. Any other pod: the clear line. */
public void record(AuditEvent event, SealingKey key);

// domain/airlock
public record Admitted(AirlockDefinition airlock, SealingKey sealingKey) {}
public Admitted admit(String spaceId, String airlockId, String version, Jwt userToken, String question);

// AgentLoopService
public void answerUserMessage(AirlockDefinition airlock, String userMessage, AIsolateManager manager, String client,
    SealingKey sealingKey, Consumer<ChatEvent> eventSink);
public ChatAnswer collectAnswer(AirlockDefinition airlock, String userMessage, AIsolateManager manager, String client,
    SealingKey sealingKey);
```

- `AuditLog.record(AuditEvent)` goes: every caller names the key it holds. The metrics are counted from the event
  whether the line was written or dropped. The two-argument constructor stays, for a pod without an ingest; the
  four-argument one is replaced by the one above. `AuditKeys.OFF.keyOf` is an `IllegalStateException`: `AuditLog`
  never asks it.
- The cache is keyed by the subject and forgets the least recently used entry beyond `MAX_ENTRIES`.
- `AuditKeyUnavailableException`'s message is the status or the failure's type, never the subject.
- The schema: `text` is required, `sealed` or `clear`. A clear line requires today's fields. A sealed line requires
  `sealed`, allows no `question`, `answer` or `grounding`, and its tool entries have no `args`. Its `properties` stay
  in wire order, `text` after `client` and `sealed` last: a clear line's keys are the properties without `sealed`, a
  sealed line's the properties without `question`, `answer` and `grounding`, and the runners check exactly that. The
  four example lines gain `"text": "clear"` after `client`.

- [ ] **Step 1: Write `AuditKeysTest`.**

| Test | Asserts |
|---|---|
| `givenAnIngestUrl_whenTheKeysUrlIsDerived_thenItsLastSegmentIsKeys` | the example of the signature |
| `givenAPerson_whenTheirKeyIsAsked_thenTheBackendIsAskedWithTheTokenAndTheFourNames` | one `POST`; `Authorization: Bearer` and the token file's content, stripped; the body's four fields; the answer's key id and key |
| `givenAKeyInTheCache_whenAskedAgainWithinTheHour_thenTheBackendIsNotAsked` | one request for two calls; a third call after the clock moved one hour asks again |
| `givenMoreThanTenThousandPersons_whenAsked_thenTheLeastRecentlyUsedIsForgotten` | the stub answers one key for all; after 10,001 subjects the first is asked for again and the second is not |
| `givenAnAnswerThatIsNoUsableKey_whenAsked_thenUnavailableAndNotCached` | 403, 429, 503, 500; a 200 that is no JSON, names `RSA-OAEP`, holds an RSA-2048 key, or the key id `pk_1`; a closed port. Then the stub recovers and the next call gets the key |
| `givenTheTokenFileReplaced_whenAsked_thenTheNewTokenIsSent` | |
| `givenAnUnavailableKey_whenRefused_thenTheMessageHoldsNoSubject` | |

- [ ] **Step 2: Extend `AuditLogTest` and `AirlockAdmissionServiceTest`.**

| Test | Asserts |
|---|---|
| `givenASealingLog_whenRecordedWithAKey_thenStdoutAndTheBufferHoldTheSealedLineAlone` | the stdout line and the buffer's file are the same text; neither contains the question, the answer, an argument's value or a quote of the grounding; `SealOpener.open` gives them back |
| `givenASealingLog_whenRecordedWithoutAKey_thenNothingIsWrittenAndTheDropIsCounted` | no stdout line, no file; `aisolate.audit.dropped` is 1; `aisolate.exchanges` is still counted |
| `givenNoIngest_whenRecorded_thenTheClearLineSaysSo` | `text` `clear` after `client`; the key, null or not, changes nothing |
| `givenASealingLog_whenTheKeyCannotBeHad_thenUnavailableOrNoKeyByTheRule` | `failClosed` true: `AuditKeyUnavailableException`; false: null |
| `givenNoIngest_whenTheKeyIsAsked_thenNoneAndTheBackendIsNotAsked` | |
| `givenAFullBuffer_whenAsked_thenUnavailableBeforeAnyKeyIsAsked` | 503; the stub saw no request |
| `givenAnUnknownAirlock_whenAsked_thenNotFoundBeforeAnyKeyIsAsked` | 404; no request |
| `givenAPerson_whenAdmitted_thenTheKeyOfTheirSubIsAsked` | the body's `subject` is the token's `sub`, also when it has an e-mail |
| `givenNoKeyAndFailClosed_whenAsked_thenAuditUnavailableAndNoLine` | `AuditUnavailableException`, for an admitted and for a refused role alike; nothing on stdout |
| `givenARefusedRole_whenAsked_thenItsRefusalIsSealed` | 403; the one line is `text` `sealed`, `outcome` `refused`, and opens to the question |
| `givenNoKeyAndNotFailingClosed_whenARoleIsRefused_thenForbiddenAndTheLineIsDropped` | 403; no line; the drop counted |

- [ ] **Step 3: Write `SealedChatIntegrationTest`**: the airlock's Spring context with `aisolate.audit.url` at a stub
  that serves both endpoints with a key pair of its own, a scripted model that calls one tool with a known argument
  and answers a known sentence.

| Test | Asserts |
|---|---|
| `givenAnIngest_whenAPersonAsks_thenNoTextLeavesInClear` | for the stream and for `Accept: application/json`: the chat still answers the caller in full; the body the ingest received and the `AuditCapture` lines contain neither the question, the answer nor the argument's value; the received line opens with the stub's private key to all three |
| `givenTheIngestAway_whenAPersonAsks_thenTheBufferedFileIsSealed` | the ingest answers 503: the file in the buffer directory contains none of the three |
| `givenTheKeyEndpointDownAfterAdmission_whenTheExchangeEnds_thenItsLineIsSealedAndKept` | the stub's key endpoint fails from its second request on, and the model answers after that: the line arrives sealed |
| `givenTheKeyEndpointDown_whenAPersonAsks_then503AndTheModelIsNotCalled` | the problem's detail is `audit unavailable` |

- [ ] **Step 4: Run them.** `./gradlew :apps:airlock:test`. Expected: FAIL.
- [ ] **Step 5: Implement.** `ChatConfig` builds `AuditKeys.OFF` exactly when it builds `AuditSink.OFF`. Change the
  schema and the four examples, then `AuditConformanceTest` so each example is recorded without an ingest and
  compared as before.
- [ ] **Step 6: Run the module and the architecture test.** `./gradlew :apps:airlock:test`. Expected: PASS.
- [ ] **Step 7: Update `conformance/README.md`**: the `audit/` section says what `text` is, the two key orders, and
  that the examples are clear lines of a pod without an ingest.
- [ ] **Step 8: Commit.** `feat(airlock): a pod with an ingest seals every audit line with the asker's key`

### Task 6: The Python airlock seals its lines

**After:** Task 2, Task 5

**Touches a guarantee:** what leaves the pod in clear, and admission, in the second runtime.

**Files:**
- Create: `apps/airlock-python/src/aisolate_airlock/audit_keys.py`
- Modify: `apps/airlock-python/src/aisolate_airlock/audit.py`, `app.py`, `exchange.py`, `__main__.py`
- Test: create `apps/airlock-python/tests/test_audit_keys.py`, `tests/test_sealed_chat.py`; modify
  `tests/test_audit_sink.py`, `tests/test_chat.py`, `tests/conformance/test_audit.py`,
  `tests/conformance/test_sealing.py`, `tests/support.py`

**Interfaces:**
- Consumes: `seal.sealing_key`, `seal.seal`, `seal.clear`, `support.open_sealed` (Task 2); the schema and the four
  examples as Task 5 left them; the endpoint of Task 3 by its contract, answered by a stub as `test_audit_sink.py`'s
  `Ingest` does.
- Produces:

```python
# aisolate_airlock/audit_keys.py
MAX_ENTRIES = 10_000
KEPT = 3600.0

class AuditKeyUnavailable(Exception): ...          # its text: the status or the failure's type, never the subject

def keys_url_of(ingest_url: str) -> str: ...

class AuditKeys:
    def __init__(self, url: str | None, token_file: str | None, clock: Callable[[], float] = time.monotonic): ...
    enabled: bool                                                              # a property
    def key_of(self, space: str, airlock: str, version: str, subject: str) -> SealingKey: ...   # blocking

# aisolate_airlock/audit.py
class AuditLog:
    def __init__(self, sink, stdout=True, out=None, keys: AuditKeys | None = None, fail_closed: bool = True): ...
    def sealing_key(self, space, airlock, version, subject) -> SealingKey | None: ...   # as Java's sealingKey
    def record(self, line: dict, key: SealingKey | None = None) -> None: ...            # as Java's record

# aisolate_airlock/exchange.py
async def answer_user_message(self, airlock, message, manager, client, emit, bearer, exchange_span=None, sealing_key=None)
async def collect_answer(self, airlock, message, manager, client, bearer, exchange_span=None, sealing_key=None)
```

- `app.py`'s `admit` becomes a coroutine that answers the key. It asks for it at the place decision 11 names, off the
  event loop (`asyncio.to_thread`): a first key takes about a second to make. The module's first line names the new
  order: token 401, body 400, buffer 503, airlock 404, key 503, admission 403.
- `__main__.py` builds `AuditKeys(keys_url_of(url), token_file)` when `AISOLATE_AUDIT_URL` is set, and none otherwise.

- [ ] **Step 1: Write the tests**: those of Task 5's three tables under their Python names, in `test_audit_keys.py`,
  `test_audit_sink.py` (the log's), `test_chat.py` (admission's) and `test_sealed_chat.py`. Add one that Java needs
  none of: `test_given_a_slow_key_endpoint_when_a_person_asks_then_the_event_loop_keeps_serving`, in which a second
  request (an unknown path, 404) is answered while the first waits for its key.
- [ ] **Step 2: Turn on the schema's assertion in the conformance tests**: the four examples, written by the airlock
  without an ingest, and every sealed line of `sealing.json`, validate against `audit-event.schema.json`.
- [ ] **Step 3: Run them.** `cd apps/airlock-python && uv run pytest`. Expected: FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run both runtimes' suites.** `./gradlew pythonTest :apps:airlock:test`. Expected: PASS.
- [ ] **Step 6: Commit.** `feat(airlock-python): a pod with an ingest seals every audit line with the asker's key`

### Task 7: The AIsolate UI shows the readable part

**After:** Task 4

**Files:**
- Modify: `apps/frontend/src/lib/audit.ts`, `lib/trace.ts`, `components/AuditEvent.tsx`, `components/AuditTable.tsx`,
  `components/TraceTable.tsx`, `components/TraceSteps.tsx`, `components/MonitoringFilters.tsx`,
  `app/(app)/audit/page.tsx`, `app/(app)/monitoring/page.tsx`, `app/(app)/monitoring/traces/[traceId]/page.tsx`
- Test: `lib/__tests__/audit.fixture.ts`, `lib/__tests__/audit.test.ts`, `lib/__tests__/trace.test.ts`,
  `components/__tests__/Audit.test.ts`

**Interfaces:**
- Consumes the API as Task 4 left it.
- Produces, in `lib/audit.ts`:

```ts
export type TextMode = "sealed" | "clear";
export type SealedPart = { n: string; c: string };
export type Sealed = {
  v: 1;
  key_id: string;
  wrapped_key: string;
  parts: { question?: SealedPart; answer?: SealedPart; grounding?: SealedPart; tools: (SealedPart | null)[] };
};
/** A line stored before sealing has no text: it is clear. */
export const isSealed = (e: { text?: TextMode }) => e.text === "sealed";
```

  `AuditSummary` loses `question` and gains `text: TextMode` and `key_id: string | null`. On `AuditLine`, `text`,
  `question`, `answer`, `grounding` and a tool's `args` are optional, and `sealed?: Sealed` comes. `TraceSummary`
  loses `question`; `TraceFilters` loses `q`.

- What each page shows:

| Where | A sealed line | A clear line |
|---|---|---|
| Audit list | no hover title; the search's placeholder is `User, trace, client, space, airlock or version` | the same |
| Audit event | one section `Question and answer` holding `Sealed with the asker's key. The question, the answer and each tool's arguments are not readable here.` The Tools table names each call without arguments, `<name> (refused)` where it has an `error`, under the description `Each call the model made. Its arguments are sealed.` Technical details gains a row `Sealing key` with `sealed.key_id` | the Question, Answer and Tools sections as today |
| Tracing list | the heads are `Time, Airlock, Version, User, Outcome, Duration, Tokens, Steps`; the time is the link to the trace; no Question search field | the same |
| Trace, exchange step | Inputs is `{"text": "sealed"}`; Outputs has no `answer`; the note is `From the audit record. Its question and answer are sealed.` A tool step shows no arguments | as today |

- [ ] **Step 1: Write the tests.** The fixture gains a sealed event beside its clear one.

| Test | Asserts |
|---|---|
| `a sealed event shows no text` | the rendered event contains the sealed sentence and the key id, and neither a Question nor an Answer section |
| `a sealed event names its tools without arguments` | the name alone; `(refused)` on the entry with an `error` |
| `a clear event shows its text as before` | the question, the answer and the call with its arguments |
| `the audit list has no question` | no `title` on a row's link |
| `the exchange step of a sealed line says sealed` | `ioOf`: the Inputs and Outputs above |
| `the tracing filters keep no question` | `filtersSearch` and `tracesQuery` write no `q`; `traceFiltersOf` reads an address that carries `q` without it |

- [ ] **Step 2: Run them.** `npm test -w apps/frontend`. Expected: FAIL.
- [ ] **Step 3: Implement.** Keep the present sections as they are and choose between them and the sealed section
  with `isSealed`: plan C fills the same sections with opened text.
- [ ] **Step 4: Run the workspace's checks.** `npm run lint && npm run format && npm test && npm run build`. Expected:
  PASS.
- [ ] **Step 5: Commit.** `feat(frontend): the Audit and Tracing pages show a sealed line's readable part`

### Task 8: The chart's value for the rate limit *(mechanical: Sonnet 5.5)*

**After:** Task 3

**Files**, in the existing clone of https://gitlab.reportix.com/aisolate/charts/aisolate, on a branch
`feat/audit-keys-new-per-minute` from its `main` after a fetch:
- Modify: `chart/values.yaml`, `chart/values.schema.json`, `chart/README.md`,
  `chart/templates/platform/backend/deployment.yaml`, `chart/Chart.yaml`, the expected results under `tests/chart/`

- [ ] **Step 1: Add the value** `platform.audit.keys.newPerMinute: 60`, beside `existingSecret`, with its `@param`
  line: `New person keys one airlock may have made per minute; an airlock beyond it has its new askers refused with
  503 "audit unavailable" until the minute passed`. In the schema: an integer, minimum 1.
- [ ] **Step 2: Render it** on the backend's Deployment as `AISOLATE_AUDIT_KEYS_NEW_PER_MINUTE`, quoted, beside
  `AISOLATE_AUDIT_KEY`.
- [ ] **Step 3: Bring the README's row, the expected results and the chart's version** (the next patch above its
  `main`) up to date, as the chart's own `CONTRIBUTING` says. Plan A wrote its README row and schema property by
  hand because the generated files were behind `values.yaml`: do the same unless a regeneration changes nothing else.
- [ ] **Step 4: Run the chart's tests.** `bash tests/chart/test.sh`. Expected: PASS.
- [ ] **Step 5: Commit**, signed off. `feat: platform.audit.keys.newPerMinute, the rate of new person keys per airlock`

### Task 9: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 3, Task 4, Task 5, Task 6, Task 7

**Files:**
- Modify: `docs/security.md`, `docs/audit.md`, `docs/api.md`, `docs/configuration.md`, `docs/observability.md`,
  `docs/verification.md`, `docs/compliance.md`, `docs/concepts.md`, `taxonomy/audit/README.md`

- [ ] **Step 1: Write each page from the code as built**, not from this plan. What each must say:

| Page | What changes |
|---|---|
| `docs/security.md`, Audit trail | The example line is a sealed one. The fields' table gains `text` and `sealed`, and says which parts are sealed and why. One paragraph gives the scheme and the additional authenticated data. The pod holds public keys only. The chain covers the line as stored |
| `docs/security.md`, Residual risks | An airlock's handlers see the question and the answer while the exchange runs. An airlock's code could ask keys for subjects that do not exist: the rate limit bounds it. Who asked which airlock and when stays readable. Until openings exist nobody reads sealed text. Lines stored before sealing are clear |
| `docs/audit.md` | How a line reaches the backend: the key at admission, the cache, and the fail-closed rule covering a key that cannot be had. Storage: the columns. Reading it: what each reader sees. Export: what each format holds of a sealed line. A headless install's lines are clear |
| `docs/api.md` | The row and a section for `POST /v1/audit/keys` with its statuses. `GET /v1/audit/events`: `q` without the question, `text` and `key_id` in a summary, the event as stored. `GET /v1/traces`: no `q`, no `question`. The ingest's 400 for a line that is not sealed |
| `docs/configuration.md` | `AISOLATE_AUDIT_KEYS_NEW_PER_MINUTE`. The ingest port answers three endpoints. `AISOLATE_AUDIT_URL`: a pod with one seals, and asks the key endpoint beside it |
| `docs/observability.md` | The Tracing list is named by airlock and time. The exchange step of a sealed line |
| `docs/verification.md` | Re-running a tool call needs its arguments, which are sealed |
| `docs/compliance.md`, `docs/concepts.md` | Where a row says the line holds the question, the answer or the arguments: sealed with the asker's key |
| `taxonomy/audit/README.md` | A sealed line reports no Question and no Answer |

- [ ] **Step 2: Check every sentence against the code**, and that no page still says a reader sees the question of an
  exchange. `grep -rn -i "question" docs/audit.md docs/api.md docs/observability.md` and read each hit.
- [ ] **Step 3: Commit.** `docs: the sealed audit line, the key endpoint and what each reader sees`

### Task 10: The version, the suites and the merge requests

**After:** Task 6, Task 7, Task 8, Task 9

- [ ] **Step 1: Bump the version.** `version=` in `gradle.properties` to the next patch above `origin/main`'s, after
  `git fetch`. Other plans merge too: check it again just before pushing.
- [ ] **Step 2: Run every suite.**
  - `./gradlew spotlessCheck check` (Docker up, uv on the PATH)
  - `npm run lint && npm run format && npm test && npm run build`

  Expected: all pass. Paste the summary lines into the merge request.
- [ ] **Step 3: Check the text.** `git log origin/main..HEAD` and `git diff origin/main --stat` hold no customer name
  and no forbidden word. Every commit is signed off.
- [ ] **Step 4: Open the two merge requests.** First look at the open ones (`glab mr list -R aisolate/aisolate`): one
  live pipeline in the repository. Push `feat/audit-sealing` and open its merge request from this clone; open the
  chart's from the chart's clone. Either order merges: the backend defaults to 60 without the chart's value. The
  description names:
  - the guarantee it touches (cryptography, admission, what is stored and what leaves a pod in clear);
  - decisions 1, 2 and 12 of this plan;
  - that an install rendered without cluster access must name a fixed master-key Secret
    (`platform.audit.keys.existingSecret`) before a backend of this version runs there, since a master key generated
    again opens none of the keys this version starts to use;
  - that after this merge and before plan C nobody can read sealed text;
  - the chart's merge request, and the paragraph for the next release's notes.
- [ ] **Step 5: Wait.** For the pipeline, fix what fails, and for Federico Cavalieri to ask for the merge. Merge
  requests merge one at a time in ascending order.
- [ ] **Step 6: Close.** Add a section "As built" to this plan with what execution settled or changed. `cm progress`
  ticks each task. End with `cm handoff done --outcome "…"`, naming both merge requests' full URLs, the vectors'
  path, and what plans C and G find: `SealOpener` is test code, the backend refuses clear lines, the UI has no
  "Request opening" yet.

---

## As built

What execution settled or changed against the tasks above. The merge request's description holds every ruling with
its cost, and every item left for later.

**Beyond the tasks, found by a review of this work or by its first pipeline**

- **A name with a slash is no version's** (Task 3). `AuditIngestToken.matches` and `matchesCode` refuse a space,
  airlock or version that holds a slash. Before, a version's code token passed as the ingest token of the names
  `("code", "<space>/<airlock>", "<version>")`, and the ingest stored a line handed in that way.
- **The pod's log holds no text.** An exchange's unexpected failure is logged with the types and frames of its cause
  chain and no message, in both runtimes.
- **A replaced master key is visible.** The backend logs an ERROR at start with the number of persons whose audit key
  the present master key did not wrap, and a WARN naming the key id when such a key is served. The key stays served.
- **A line the backend refuses for good counts as dropped**, in both sinks.
- **The key client has shared cases**, `conformance/cases/audit/keys.json`, run by both runners.
- **A pod seals only with a key whose public exponent is 65537**, in both runtimes: another is refused when the key
  is taken, and again by `seal` before it asks for any randomness. A JVM offers a key to every security provider
  registered in it, and with one registered after the JDK's own, as the pipeline's test JVM has, `seal` wrapped the
  line key under a key of the exponent 1, which encrypts nothing. `keys.json` holds a key of the exponent 3 and one of
  the exponent 1.

**Decisions as they ended**

- Decision 12 holds this much: the backend refuses a line whose question, answer, grounding or tool arguments are not
  sealed. A pod's readable fields are stored as it wrote them, and unknown fields are accepted.
- Decision 14: the limit counts attempts to make a key, not keys made. A creation the key service refuses counts, and
  pods asking at once for one new person take one each.
- Decision 4: `public_key` must be standard base64 with padding, in both runtimes. A pod does not ask for a name
  UTF-8 cannot encode.
- Decision 10: the timeouts are the sink's, 5 seconds to connect and 10 a phase, not one deadline over the call.
- "Nobody reads sealed text" became: AIsolate opens a sealed line for nobody yet. Whoever can unwrap a person's keys
  still can, and `docs/security.md` says so.

**Per task**

- Task 1 and 2: the canonical text sorts keys by UTF-16 code unit. An unpaired surrogate in a sealed part is `?` in
  both runtimes. Python's `sealing_key` takes a key only as the SubjectPublicKeyInfo it was given.
- Task 5 and 6: `seal` and `clear` refuse a line they cannot place and randomness of the wrong size. `record` catches
  every failure, counts the drop and logs its type. `AuditLog` refuses to be built with an ingest and no keys.
- Task 6: the Python pod answers a kept key on the event loop and asks for a missing one on 16 threads of the key
  client's own.
- Task 8: the chart's schema is generated, so the bound is a template refusal: a whole number from 1 to 2147483647.
- Task 9: beyond its list, `docs/architecture.md`, `docs/integrate.md` and `docs/install.md` changed too.

**What the next plans find**

- `SealOpener` (Java) and `support.open_sealed` (Python) are test code: nothing in the product opens a line.
- The backend refuses a line that is not sealed, so a development install with clear lines needs the install setting
  first.
- The AIsolate UI shows the sealed sentence and the key id, and keeps the Question, Answer and Tools sections for
  opened text. It has no "Request opening".
- `PersonKeyDirectory.unwrap` has no caller yet.
- A key service of another kind must make its pairs with the public exponent 65537: a pod takes no other, and
  `KeyServiceContractTest` holds it for every implementation.

**Models.** The plan and Tasks 1 to 3 ran on Fable 5.2. From Task 4 on, implementers and reviewers ran on Opus 5.5,
with Sonnet 5.5 for Task 8 and the first pass of Task 9, by the owner's instruction during the run.
