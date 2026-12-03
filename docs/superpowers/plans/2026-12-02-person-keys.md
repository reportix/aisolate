# Person Keys Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give the backend a key directory, `person_keys`, and a key service that creates and unwraps each person's
keys, with the `secret` provider behind it, so that audit sealing, conversation memory and the AWS KMS provider can be
built on it.

**Architecture:** A `KeyService` interface in the backend (create a key pair, create a data key, unwrap) with one
abstract contract test every implementation extends. `SecretKeyService` implements it with the JDK's cryptography under
a master key of its own. A `PersonKeyDirectory` stores what the key service returns in the new table and creates a
person's key once, whoever asks first. Nothing calls the directory yet.

**Tech Stack:** Java 25, Spring Boot (JDBC, Flyway), PostgreSQL 18 through Testcontainers, JUnit 5 and AssertJ; Helm
for the chart. No new dependency: `java.security` and `javax.crypto` only.

**Spec:** `docs/superpowers/specs/2026-12-02-audit-text-sealing-design.md`, sections 6, 7 (7.1 fully; 7.2 for the
interface only) and 13; `docs/superpowers/specs/2026-12-02-conversations-design.md`, section 6. This is plan A of
their section 17 and section 20.

## Global Constraints

- **Key pair** (`audit-text`): RSA-3072. The public key is DER, SubjectPublicKeyInfo.
- **Data key** (`memory`): 32 random bytes, used for AES-256-GCM.
- **Wrapping by `secret`:** AES-256-GCM under the master key, a random 96-bit nonce, a 128-bit tag, and
  `aisolate-person-key/v1|<purpose>|<subject>` (UTF-8) as additional authenticated data.
- **Master key:** 32 random bytes, in a Secret of its own, read from `AISOLATE_AUDIT_KEY`. Its reference is a short
  hash of it, as `CredentialCipher` computes its `keyId`: the first 4 bytes of its SHA-256, in hex (8 digits).
- **Key id:** `pk_` and 16 random hex digits.
- **Purposes:** `audit-text` and `memory`, unique together with the subject. **Providers:** `secret` and `aws-kms`.
- **Setting:** `platform.audit.keys.provider`, default `secret`; in the backend `AISOLATE_AUDIT_KEYS_PROVIDER`.
- **Nothing visible changes for a user:** no endpoint, no change to the AIsolate UI, the CLI or either pod.
- **The backend only.** Only the backend talks to the key service, so neither airlock and neither MCP server changes
  and this plan adds no conformance case. Plans B and D add theirs with the pods' side.
- **Repository conventions** (`CONTRIBUTING.md`): tests named `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert`; one `@ParameterizedTest` for the same logic over several inputs; comments say
  why; Conventional Commits, each signed off (`git commit -s`); the vocabulary (never "application", "app" or
  "turn"). A security property gets a test that fails when it breaks.
- **No names.** Nothing written here, in code, tests, commits or merge requests names a customer, its people or a
  product AIsolate was compared with.
- **No key in a message.** No exception message, log line or `toString` carries a master key, a private key, a data
  key or the value of `AISOLATE_AUDIT_KEY`.

## Decisions this plan takes

The designs call their names and parameters open to review. All of them are kept: `person_keys`, `pk_`, the two
purposes, the two providers, `AISOLATE_AUDIT_KEY`, `platform.audit.keys.provider`, the additional authenticated data,
RSA-3072 and AES-256-GCM. The code gives no reason to change any.

Where the designs are silent, this plan decides:

1. **How the 32 bytes are written.** `AISOLATE_AUDIT_KEY` holds them base64-encoded: an environment variable cannot
   carry raw bytes, Helm's `randBytes 32` produces exactly this, and an installer makes one with
   `openssl rand -base64 32`. The key is not derived from a passphrase, unlike the credentials key.
2. **What is wrapped.** The private key as PKCS#8 DER, which is what AWS KMS wraps in
   `GenerateDataKeyPairWithoutPlaintext`. So `unwrap` answers the same bytes with either provider.
3. **`wrapped_key` for `secret`** is the nonce, then the ciphertext with its tag: the table has one column for it.
4. **The purpose fixes the kind of key.** `audit-text` is a key pair and `memory` a data key. The key service refuses
   the other combination and a CHECK on the table refuses a row that breaks it.
5. **Two refusals.** `KeyUnreadableException` (this wrapped key does not open: `KEY_CHANGED`, `PROVIDER_CHANGED` or
   `DAMAGED`) and `KeyServiceUnavailableException` (the key service cannot serve now: down, refusing, or without a
   master key). Plans B, C and D map the second to 503 and to "waiting for the key service".
6. **The start.** With a cluster namespace and the `secret` provider, a missing master key stops the backend at
   start, as a missing credentials key does. So the chart's merge request merges before the backend's (Task 5).
7. **The directory is in this plan:** `find`, `getOrCreate` and `unwrap`, with idempotent creation, because plans B
   and D both need it and proceed side by side. Not in this plan: the endpoint and its rate limit (plan B), and the
   five-minute caches of unwrapped keys (plans C and D).
8. **No trigger guards `person_keys`.** The designs ask for append-only triggers on their event tables and not here.
   The repository has no update and no delete.
9. **The chart** gets the Secret `audit-key` and, by its own convention, `platform.audit.keys.existingSecret`. It gets
   no `platform.audit.keys.provider` value until plan F brings a second choice. Until then the backend refuses
   `aws-kms` at start.

## As built

The tasks below are the plan as it was approved. Execution settled these points, which the tasks leave open or state
differently; where the two differ, the code and this list are right.

- **The key service's refusals, in order:** a blank subject; a subject that is not well-formed Unicode; a subject
  that holds U+0000; a subject longer than 1,024 bytes of UTF-8; the purpose's kind (creations only); no master key
  (`KeyServiceUnavailableException`); the master key's reference (`KEY_CHANGED`); a wrapped key that is missing or
  shorter than a nonce and a tag (`DAMAGED`); the decryption, where a failed tag alone is `DAMAGED`.
- **A subject that is not well-formed Unicode is refused** with `IllegalArgumentException` by the key service, the
  directory and the repository, through one check, `KeySubject.require`. The JDBC driver writes a lone surrogate as
  `?`, so such a subject was answered the row of the person whose subject holds a `?` in its place.
- **A subject the table cannot hold is refused** by the same check: one that holds U+0000, which PostgreSQL refuses
  at the first statement, and one longer than 1,024 bytes (`KeySubject.MAX_BYTES`), since the unique index cannot
  hold a subject of about 2,700 bytes and refused it only at the insert, after a key was made. The table has a
  `CHECK` on the same bound.
- **The key service names its master key:** `KeyService.masterKeyRef()` answers the reference new keys are wrapped
  under, or `KeyServiceUnavailableException` without a master key, and `PersonKeyDirectory.isCurrent` tells, without
  unwrapping, a row of the present provider and master key from any other. With the key service down, `isCurrent`
  throws `KeyServiceUnavailableException` for a row of its own provider, and answers `false` for another provider's
  without asking the key service for its master key. Nothing acts on a row that is not current, and the master key
  is not rotated: a new one opens none of the stored keys.
- **The master key** is decoded with the standard base64 alphabet, and surrounding whitespace is stripped.
- **The provider** is stripped before it is compared. Its refusal names `AISOLATE_AUDIT_KEYS_PROVIDER` and does not
  show the value, and `KeyServiceProperties.toString` prints neither the master key nor a provider it does not know: a
  master key set under the provider's variable must not reach a log. `SecretKeyService.PROVIDER` is the one constant
  for `secret`.
- **`PersonKeyDirectory.getOrCreate` refuses a caller that holds a transaction** (`IllegalStateException`), a
  listener after its commit included: the transaction would hold its connection while the key is made, and a rollback
  would remove a key that was already handed out to that caller. A caller takes the key before it opens its
  transaction. `find` and `unwrap` work inside one.
- **`getOrCreate` answers `IllegalStateException` when the row it stored is gone at its second read** (deleted between
  the two statements). It does not make the key again.
- **Tests beyond the tables:** `KeyServiceConfigStartTest` starts a small context from `application.properties` and
  the variables an operator sets; the eight callers meet at a barrier inside the key service, so all eight create; the
  table test has one case per `NOT NULL`; `BackendTestConfig.AUDIT_KEY_REF` is the test master key's reference. The
  directory's `givenABlankSubject_whenAKeyIsAsked_thenRefused` is `givenASubjectNoKeyIsFor_whenAKeyIsAsked_thenRefused`,
  one test over every subject no key is for, and the contract test asks each implementation's test for its service
  without a master key (`serviceWithoutAMasterKey`).
- **Documentation beyond Task 3's text:** `docs/security.md` says "no user directory" under Identity and names
  `AISOLATE_AUDIT_KEY` in the two bullets on a Java deploy; two sentences of its section Person keys are more exact
  than the block in Task 3; `docs/architecture.md` and `docs/install.md` name the key directory where they list what
  the backend's database keeps, and `docs/install.md` says to keep the Secret's backup apart from the database's.
- **The chart** has a sixth render invariant: only the backend's Deployment names the Secret. And a seventh: the
  generated Secret carries `helm.sh/resource-policy: keep`, so Helm keeps the master key on an uninstall, on a rollback
  and once an existing Secret is named. An upgrade that is run with `--cleanup-on-fail` and fails still deletes a
  Secret that upgrade created. Its README says the master key is handed to the backend's pod alone, that the
  controller's Role reads every Secret of the namespace, and that the master key is not rotated.
  The parameter's row in `chart/README.md` and its property in `chart/values.schema.json` were written by hand: both
  generated files were already behind `values.yaml` on the chart's `main`, and a regeneration would have carried
  that older drift into this change.

## Review Focus

1. **A master key written the wrong way** (a passphrase as for the credentials key, 31 or 33 bytes, not base64, a
   trailing newline). Expected: a trailing newline is accepted; anything else stops the backend at start with a
   message that names the variable and the form, never the value. Test in Task 1.
2. **Awkward subjects** (`auth0|abc`, non-ASCII, 255 characters, blank). Expected: every non-blank subject wraps and
   unwraps, none opens another's key, and a blank one is refused before a key is made. Test in Task 1.
3. **The master key changed since a row was written** (a Secret generated again by a render without cluster
   access). Expected: `unwrap` refuses with `KEY_CHANGED`, never answers bytes, and the row stays as it is. Tests in
   Task 1 and Task 3.
4. **A cluster without the master key** (a chart older than the backend). Expected: the backend stops at start
   naming `AISOLATE_AUDIT_KEY`, rather than starting and failing later. Tests in Task 1 and Task 2; the merge order
   in Task 5.
5. **The key service is down.** Expected: a person who has a key is served from the directory; a new person gets
   `KeyServiceUnavailableException` and no row is stored. Test in Task 3.

## File structure

Backend, under `apps/backend/src/main/java/com/reportix/aisolate/backend/`:

| File | Responsibility |
|---|---|
| `infrastructure/keys/KeyPurpose.java` | The two purposes, their wire names and their kind |
| `infrastructure/keys/CreatedKey.java` | What a creation returns |
| `infrastructure/keys/KeyService.java` | The interface every provider implements |
| `infrastructure/keys/KeyUnreadableException.java`, `KeyServiceUnavailableException.java` | The two refusals |
| `infrastructure/keys/SecretKeyService.java` | The `secret` provider |
| `infrastructure/keys/KeyServiceProperties.java`, `KeyServiceConfig.java` | The settings and the choice of provider |
| `domain/personkey/PersonKey.java`, `PersonKeyRepository.java`, `PersonKeyDirectory.java` | The row, the table, the directory |
| `src/main/resources/db/migration/V4__person_keys.sql` | The table |

Tests, under `apps/backend/src/test/java/com/reportix/aisolate/backend/`: `infrastructure/keys/KeyServiceContractTest.java`
(abstract), `SecretKeyServiceTest.java`, `KeyServiceConfigTest.java`, `domain/personkey/PersonKeyDirectoryIntegrationTest.java`,
`support/RsaPairs.java`.

---

### Task 1: The key service and the `secret` provider

**Touches a guarantee:** cryptography. How a person's keys are made and wrapped, and what refuses to open.

**Files:**
- Create, in `infrastructure/keys/`: `KeyPurpose.java`, `CreatedKey.java`, `KeyService.java`,
  `KeyUnreadableException.java`, `KeyServiceUnavailableException.java`, `SecretKeyService.java`
- Create: `apps/backend/src/test/java/com/reportix/aisolate/backend/support/RsaPairs.java`
- Test: `infrastructure/keys/KeyServiceContractTest.java`, `infrastructure/keys/SecretKeyServiceTest.java`

**Interfaces:**
- Produces, all in `com.reportix.aisolate.backend.infrastructure.keys`:

```java
public enum KeyPurpose {
  AUDIT_TEXT("audit-text", Kind.KEY_PAIR),
  MEMORY("memory", Kind.DATA_KEY);

  public enum Kind { KEY_PAIR, DATA_KEY }

  public String wire();                          // the table's purpose and the additional authenticated data's
  public Kind kind();
  public static KeyPurpose ofWire(String wire);  // IllegalArgumentException for any other value
}

/** publicKey: DER SubjectPublicKeyInfo for a key pair, empty for a data key. */
public record CreatedKey(byte[] publicKey, byte[] wrappedKey, String masterKeyRef) {}

public interface KeyService {
  /** What person_keys.provider records: "secret" or "aws-kms". */
  String provider();

  CreatedKey createKeyPair(String subject, KeyPurpose purpose);

  CreatedKey createDataKey(String subject, KeyPurpose purpose);

  /** The private key as PKCS#8 DER, or the data key's 32 bytes. The caller zeroes the array when done. */
  byte[] unwrap(String subject, KeyPurpose purpose, byte[] wrappedKey, String masterKeyRef);
}

public class KeyUnreadableException extends RuntimeException {
  public enum Reason { KEY_CHANGED, PROVIDER_CHANGED, DAMAGED }
  public KeyUnreadableException(Reason reason, Throwable cause);
  public Reason reason();
}

public class KeyServiceUnavailableException extends RuntimeException {
  public KeyServiceUnavailableException(String message, Throwable cause);
}

public final class SecretKeyService implements KeyService {
  /** masterKey: the value of AISOLATE_AUDIT_KEY, blank for none; required: the install runs in a cluster. */
  public SecretKeyService(String masterKey, boolean required);
}
```

- Produces, in `com.reportix.aisolate.backend.support` (tests):
  `public static boolean RsaPairs.match(byte[] publicKeySpki, byte[] privateKeyPkcs8)`. It seals 32 random bytes
  with RSA-OAEP (SHA-256, MGF1 with SHA-256) under the public key and says whether the private key opens them.

- [ ] **Step 1: Write the contract test**

`KeyServiceContractTest` is abstract, `@TestInstance(PER_CLASS)`, with two abstract methods, and it creates one key
pair and one data key in `@BeforeAll` (an RSA-3072 pair takes about a second):

```java
static final String SUBJECT = "f3b0c442-98fc-4c1c-8b79-1d6f2a5e9c10";

/** The implementation under test, on its first master key. */
protected abstract KeyService service();

/** The same implementation on another master key. */
protected abstract KeyService serviceOnAnotherMasterKey();

CreatedKey pair;     // service().createKeyPair(SUBJECT, KeyPurpose.AUDIT_TEXT)
CreatedKey dataKey;  // service().createDataKey(SUBJECT, KeyPurpose.MEMORY)
```

Its tests, each for both purposes where it says "a wrapped key" (`@ParameterizedTest` over `KeyPurpose`):

| Test | Asserts |
|---|---|
| `givenAPerson_whenAKeyPairIsCreated_thenThePublicKeyIsRsa3072AsSpki` | `KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(pair.publicKey()))` is an `RSAPublicKey` whose modulus has `bitLength() == 3072`; `wrappedKey` is not empty; `masterKeyRef` is not blank |
| `givenAKeyPair_whenUnwrapped_thenThePrivateKeyOpensWhatThePublicKeySeals` | `RsaPairs.match(pair.publicKey(), unwrap(SUBJECT, AUDIT_TEXT, …))` is true |
| `givenAPerson_whenADataKeyIsCreated_thenItUnwrapsTo32BytesAndHasNoPublicKey` | `dataKey.publicKey()` has length 0; the unwrapped key has length 32 |
| `givenOnePerson_whenTwoDataKeysAreCreated_thenTheyDiffer` | the two unwrapped keys are not equal |
| `givenAWrappedKey_whenUnwrappedForAnotherSubject_thenItDoesNotOpen` | `unwrap(SUBJECT + "x", …)` throws `KeyUnreadableException` with `reason() == DAMAGED` |
| `givenAWrappedKey_whenUnwrappedForTheOtherPurpose_thenItDoesNotOpen` | the same, with the other `KeyPurpose` |
| `givenAWrappedKey_whenAByteIsFlipped_thenItDoesNotOpen` | the first, the middle and the last byte, each flipped alone: `DAMAGED` |
| `givenDamagedBytes_whenUnwrapped_thenItDoesNotOpen` | `new byte[0]`, `new byte[1]`, `new byte[27]`: `DAMAGED` |
| `givenAKeyWrappedUnderOneMasterKey_whenUnwrappedUnderAnother_thenKeyChanged` | `serviceOnAnotherMasterKey().unwrap(SUBJECT, purpose, wrapped, ref)` throws with `reason() == KEY_CHANGED`; the two services' `masterKeyRef` differ |
| `givenAnAwkwardSubject_whenADataKeyIsCreated_thenItUnwrapsForThatSubjectAlone` | for each awkward subject below: it unwraps to 32 bytes for that subject and is `DAMAGED` for `SUBJECT` |
| `givenABlankSubject_whenAKeyIsAsked_thenRefused` | `null`, `""` and `"  "`: each of the three operations throws `IllegalArgumentException` |
| `givenAPurposeOfTheOtherKind_whenCreated_thenRefused` | `createKeyPair(SUBJECT, MEMORY)` and `createDataKey(SUBJECT, AUDIT_TEXT)` throw `IllegalArgumentException` |
| `givenADataKeyThatDoesNotOpen_whenRefused_thenTheRefusalCarriesNoKey` | for the data key with its last byte flipped: the exception's message, and its cause's, contain neither the wrapped bytes nor the key's bytes, in hex or in base64 |

The awkward subjects, the first two because the additional authenticated data is joined with `|`:

```java
static Stream<String> awkwardSubjects() {
  return Stream.of("auth0|abc", "memory|x", "jürgen@例え.example", "s".repeat(255));
}
```

- [ ] **Step 2: Write `SecretKeyServiceTest extends KeyServiceContractTest`**

Its two services use `MASTER = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="` (bytes `00` to `1f`) and
`OTHER = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA="` (bytes `01` to `20`), both with `required` false. Its own
tests:

```java
@Test
void givenAKeyWrappedByTheFirstRelease_whenUnwrapped_thenItStillOpens() {
  // Arrange: computed outside this code base, with the nonce 000102030405060708090a0b
  byte[] wrapped = HexFormat.of().parseHex(
      "000102030405060708090a0be7a374b8614064bc25e83d201d44d6c23367358744cee9cb80de5f3ea1d4be0d"
          + "5257b23b305d5073bcf632c05e264b10");

  // Act
  byte[] key = new SecretKeyService(MASTER, false).unwrap(SUBJECT, KeyPurpose.MEMORY, wrapped, "630dcd29");

  // Assert
  assertThat(HexFormat.of().formatHex(key))
      .isEqualTo("a0a1a2a3a4a5a6a7a8a9aaabacadaeafb0b1b2b3b4b5b6b7b8b9babbbcbdbebf");
}
```

| Test | Asserts |
|---|---|
| `givenTheSecretProvider_whenAsked_thenItsNameAndReference` | `provider()` is `"secret"`; a created key's `masterKeyRef` is `"630dcd29"` for `MASTER` and `"ae216c2e"` for `OTHER` |
| `givenADataKey_whenWrapped_thenNonceCiphertextAndTag` | `wrappedKey` has length 60 (12 + 32 + 16) |
| `givenAMasterKeyThatIsNot32BytesInBase64_whenConstructed_thenRefused` | for `"test-credentials-key-of-at-least-32-chars"`, base64 of 31 bytes, base64 of 33 bytes and `"not base64 !"`: `IllegalStateException` whose message contains `AISOLATE_AUDIT_KEY` and does not contain the value |
| `givenAMasterKeyWithATrailingNewline_whenConstructed_thenAccepted` | `new SecretKeyService(MASTER + "\n", false)` creates a key whose reference is `"630dcd29"` |
| `givenAClusterAndNoMasterKey_whenConstructed_thenRefused` | `new SecretKeyService("", true)` and `(null, true)`: `IllegalStateException` containing `AISOLATE_AUDIT_KEY` |
| `givenNoClusterAndNoMasterKey_whenAKeyIsAsked_thenUnavailable` | `new SecretKeyService("", false)` constructs; each of the three operations throws `KeyServiceUnavailableException` |

- [ ] **Step 3: Run both to see them fail**

Run: `./gradlew :apps:backend:test --tests 'com.reportix.aisolate.backend.infrastructure.keys.*'`
Expected: the compilation fails, `KeyService` does not exist.

- [ ] **Step 4: Implement the types, `RsaPairs` and `SecretKeyService`**

- The master key: strip surrounding whitespace, decode with `Base64.getDecoder()`, require exactly 32 bytes.
- `createKeyPair`: `KeyPairGenerator.getInstance("RSA")` at 3072 bits; wrap `getPrivate().getEncoded()`.
- `createDataKey`: 32 bytes from `SecureRandom`; wrap them.
- Wrap: `AES/GCM/NoPadding`, a fresh 12-byte nonce, `GCMParameterSpec(128, nonce)`, the additional authenticated
  data of Global Constraints; the result is the nonce followed by `doFinal`'s output.
- Discard the plain copy: zero the encoded private key and the data key with `Arrays.fill` in a `finally`, once
  wrapped. The JDK's `PrivateKey` cannot be destroyed, so only its reference is dropped.
- `unwrap`: a `masterKeyRef` other than this service's is `KEY_CHANGED`, checked before any decryption; fewer than
  28 bytes, or a failed tag, is `DAMAGED`.
- Check the subject and the purpose's kind before a key is made.

- [ ] **Step 5: Run both to see them pass**

Run: `./gradlew :apps:backend:spotlessApply :apps:backend:test --tests 'com.reportix.aisolate.backend.infrastructure.keys.*'`
Expected: PASS, the contract's tests listed under `SecretKeyServiceTest`.

- [ ] **Step 6: Commit**

```bash
git add apps/backend/src/main/java/com/reportix/aisolate/backend/infrastructure/keys \
        apps/backend/src/test/java/com/reportix/aisolate/backend/infrastructure/keys \
        apps/backend/src/test/java/com/reportix/aisolate/backend/support/RsaPairs.java
git commit -s -m "feat: the key service and its secret provider"
```

### Task 2: The settings and the choice of provider

**After:** Task 1

**Touches a guarantee:** cryptography. Where the master key comes from, and that an install without one does not start.

**Files:**
- Create: `infrastructure/keys/KeyServiceProperties.java`, `infrastructure/keys/KeyServiceConfig.java`
- Modify: `apps/backend/src/main/resources/application.properties` (after the `aisolate.audit.*` lines, line 40)
- Modify: `apps/backend/src/test/java/com/reportix/aisolate/backend/support/BackendTestConfig.java`
- Modify: `docs/configuration.md` (the Backend table, after the `AISOLATE_CREDENTIALS_KEY` row)
- Test: `infrastructure/keys/KeyServiceConfigTest.java`

**Interfaces:**
- Consumes: `new SecretKeyService(String masterKey, boolean required)` and `KeyService` from Task 1;
  `ClusterProperties.enabled()`, which exists.
- Produces:

```java
/** The key service's settings ({@code aisolate.audit.keys.*}). */
@ConfigurationProperties("aisolate.audit.keys")
public record KeyServiceProperties(@DefaultValue("secret") String provider, String masterKey) {}

@Configuration
class KeyServiceConfig {
  @Bean
  KeyService keyService(KeyServiceProperties properties, ClusterProperties cluster);
}
```

  and `BackendTestConfig.AUDIT_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="`, set as
  `aisolate.audit.keys.master-key` for every Spring test.

- [ ] **Step 1: Write `KeyServiceConfigTest`**, a plain unit test that calls `new KeyServiceConfig().keyService(…)`

| Test | Asserts |
|---|---|
| `givenTheSecretProvider_whenBuilt_thenTheSecretKeyService` | with `("secret", BackendTestConfig.AUDIT_KEY)` and no cluster: `provider()` is `"secret"` |
| `givenAnotherProvider_whenBuilt_thenRefused` | for `"aws-kms"`, `"hsm"`, `""` and `"SECRET"`: `IllegalStateException` containing `AISOLATE_AUDIT_KEYS_PROVIDER` |
| `givenAClusterAndNoMasterKey_whenBuilt_thenRefused` | with `("secret", "")` and `new ClusterProperties("aisolate")`: `IllegalStateException` containing `AISOLATE_AUDIT_KEY` |

- [ ] **Step 2: Run it to see it fail**

Run: `./gradlew :apps:backend:test --tests '*KeyServiceConfigTest'`
Expected: the compilation fails, `KeyServiceConfig` does not exist.

- [ ] **Step 3: Implement the two classes and the settings**

`application.properties` gains, with a comment in the file's style:

```properties
aisolate.audit.keys.provider=${AISOLATE_AUDIT_KEYS_PROVIDER:secret}
aisolate.audit.keys.master-key=${AISOLATE_AUDIT_KEY:}
```

`BackendTestConfig` gains the constant and the property. Two test classes set a cluster namespace
(`ClusterSyncIntegrationTest`, `SpacesResetIntegrationTest`): without the property their context no longer starts.

- [ ] **Step 4: Add the two rows to `docs/configuration.md`**

```markdown
| `AISOLATE_AUDIT_KEY` | empty | The master key the backend wraps every person's keys under in its `person_keys` table ([Security](security.md#person-keys)): 32 random bytes, base64-encoded (`openssl rand -base64 32`). The chart's Secret `audit-key`, read by the backend pod alone and apart from the credentials key, so the two can be held and backed up separately. Required with `AISOLATE_CLUSTER_NAMESPACE`; an empty key then, or any value that is not 32 bytes in base64, stops the backend at start. Lose it and no person's key opens again |
| `AISOLATE_AUDIT_KEYS_PROVIDER` | `secret` | The key service that wraps a person's keys. `secret`: the backend itself, under `AISOLATE_AUDIT_KEY`. Any other value stops the backend at start |
```

- [ ] **Step 5: Run the backend's tests**

Run: `./gradlew :apps:backend:spotlessApply :apps:backend:test`
Expected: PASS, the two cluster test classes included.

- [ ] **Step 6: Commit**

```bash
git add apps/backend/src docs/configuration.md
git commit -s -m "feat: the key service's settings and the choice of provider"
```

### Task 3: The key directory

**After:** Task 1, Task 2

**Touches a guarantee:** what is stored. The database holds wrapped keys only, one key per person and purpose, and a
row moved to another person does not open.

**Files:**
- Create: `apps/backend/src/main/resources/db/migration/V4__person_keys.sql` (the next free number, if `main` gained
  a `V4` meanwhile)
- Create: `domain/personkey/PersonKey.java`, `PersonKeyRepository.java`, `PersonKeyDirectory.java`
- Modify: `docs/security.md` (a section after `## Credentials`, and one bullet under `## Residual risks`)
- Test: `domain/personkey/PersonKeyDirectoryIntegrationTest.java`

**Interfaces:**
- Consumes: `KeyService`, `KeyPurpose`, `CreatedKey`, `KeyUnreadableException`, `KeyServiceUnavailableException` and
  `RsaPairs.match` from Task 1; the `KeyService` bean and `BackendTestConfig.AUDIT_KEY` from Task 2.
- Produces, in `com.reportix.aisolate.backend.domain.personkey`:

```java
public record PersonKey(
    String keyId, String subject, KeyPurpose purpose, byte[] publicKey, byte[] wrappedKey,
    String provider, String masterKeyRef, Instant createdAt) {}

@Repository
public class PersonKeyRepository {
  public Optional<PersonKey> find(String subject, KeyPurpose purpose);

  /** Stores nothing when the person already has a key for the purpose. */
  public void insertIfAbsent(String keyId, String subject, KeyPurpose purpose, CreatedKey created, String provider);
}

@Service
public class PersonKeyDirectory {
  public PersonKeyDirectory(PersonKeyRepository rows, KeyService keys);

  /** Never creates: for a caller that must decide first, as plan B's rate limit does. */
  public Optional<PersonKey> find(String subject, KeyPurpose purpose);

  /** The person's key, created if needed; every caller gets the same row. */
  public PersonKey getOrCreate(String subject, KeyPurpose purpose);

  /** As KeyService.unwrap; PROVIDER_CHANGED when the row is another provider's. */
  public byte[] unwrap(PersonKey key);
}
```

- [ ] **Step 1: Write the migration**

```sql
-- The key directory: a person's keys, one per purpose. The audit key (audit-text) is a key pair whose public half
-- seals the text of the person's audit lines; the memory key (memory) seals their conversations. Only the key
-- service opens wrapped_key; master_key_ref tells a changed master key from a damaged row.
CREATE TABLE person_keys (
    key_id         text PRIMARY KEY CHECK (key_id ~ '^pk_[0-9a-f]{16}$'),
    subject        text NOT NULL CHECK (subject <> ''),          -- the token's sub
    purpose        text NOT NULL CHECK (purpose IN ('audit-text', 'memory')),
    public_key     bytea NOT NULL,                               -- DER SubjectPublicKeyInfo; empty for memory
    wrapped_key    bytea NOT NULL CHECK (octet_length(wrapped_key) > 0),
    provider       text NOT NULL CHECK (provider IN ('secret', 'aws-kms')),
    master_key_ref text NOT NULL CHECK (master_key_ref <> ''),
    created_at     timestamptz NOT NULL DEFAULT now(),
    UNIQUE (subject, purpose),
    CHECK ((purpose = 'audit-text') = (octet_length(public_key) > 0))
);
```

- [ ] **Step 2: Write `PersonKeyDirectoryIntegrationTest`**

`@SpringBootTest(classes = BackendApplication.class)` with `BackendTestConfig` and `OwnDatabase`,
`aisolate.test.database=aisolate_person_keys`, as `CredentialRepositoryIntegrationTest` is set up. It autowires
`PersonKeyDirectory`, `PersonKeyRepository`, `KeyService` and `JdbcClient`. Every test uses a subject of its own
(`"s-" + UUID.randomUUID()`). `DOWN` is a `KeyService` whose `provider()` is `"secret"` and whose three operations
throw `KeyServiceUnavailableException`.

| Test | Asserts |
|---|---|
| `givenANewPerson_whenTheirKeyIsAsked_thenItIsCreatedAndStored` (both purposes) | `keyId` matches `pk_[0-9a-f]{16}`; `provider` is `"secret"`; `masterKeyRef` is `"630dcd29"`; `publicKey` is empty exactly for `MEMORY`; `find` answers the same `keyId` |
| `givenAPersonWithAKey_whenAskedAgain_thenTheSameRow` (both purposes) | the second `getOrCreate` has the same `keyId` and the same `wrappedKey` |
| `givenOnePerson_whenBothPurposesAreAsked_thenTwoKeys` | two different `keyId` |
| `givenANewPerson_whenEightCallersAskAtOnce_thenOneRowAndTheSameKeyForAll` (both purposes) | eight threads released by one `CountDownLatch`: one distinct `keyId` among the eight answers, and `SELECT count(*) FROM person_keys WHERE subject = ?` is 1 |
| `givenAStoredKey_whenUnwrapped_thenItIsTheKeyThatWasCreated` | `MEMORY`: 32 bytes, equal on two calls; `AUDIT_TEXT`: `RsaPairs.match(key.publicKey(), directory.unwrap(key))` |
| `givenARowMovedToAnotherPerson_whenUnwrapped_thenItDoesNotOpen` (both purposes) | a row inserted by SQL for another subject with the first person's `public_key` and `wrapped_key`: `DAMAGED` |
| `givenARowWrappedUnderAnotherMasterKey_whenUnwrapped_thenKeyChangedAndTheRowStays` | a row inserted by SQL with `master_key_ref` `'00000000'`: `unwrap` is `KEY_CHANGED`; `getOrCreate` answers that same `keyId` afterwards |
| `givenARowOfAnotherProvider_whenUnwrapped_thenProviderChanged` | a row inserted by SQL with `provider` `'aws-kms'`: `PROVIDER_CHANGED` |
| `givenTheKeyServiceIsDown_whenAPersonWithAKeyAsks_thenTheyAreServed` | after `directory.getOrCreate`, `new PersonKeyDirectory(repository, DOWN).getOrCreate` answers the same `keyId` |
| `givenTheKeyServiceIsDown_whenANewPersonAsks_thenUnavailableAndNothingIsStored` | `new PersonKeyDirectory(repository, DOWN).getOrCreate` throws `KeyServiceUnavailableException`; `find` is empty |
| `givenABlankSubject_whenAKeyIsAsked_thenRefused` | `null`, `""`, `"  "`: `IllegalArgumentException` from `find` and `getOrCreate` |
| `givenARowThatBreaksTheTable_whenInserted_thenRefused` (`@ParameterizedTest`) | from one valid `memory` row, each change alone makes the `INSERT` throw `DataAccessException`: `purpose` `'other'`; a `public_key` of one byte; `purpose` `'audit-text'` with the empty `public_key`; `key_id` `'pk_XYZ'`; `provider` `'hsm'`; an empty `wrapped_key`; an empty `subject`; an empty `master_key_ref`; and a second row with the same subject and purpose under another `key_id` |

- [ ] **Step 3: Run it to see it fail**

Run: `./gradlew :apps:backend:test --tests '*PersonKeyDirectoryIntegrationTest'`
Expected: the compilation fails, `PersonKeyDirectory` does not exist.

- [ ] **Step 4: Implement the row, the repository and the directory**

`insertIfAbsent` is one `INSERT … ON CONFLICT (subject, purpose) DO NOTHING`. `getOrCreate` runs in no transaction
of its own, because a key pair takes about a second and with AWS KMS it is a network call:

1. `find`; if the person has a key, answer it. The key service is not called.
2. Create with the key service: `createKeyPair` for a purpose of kind `KEY_PAIR`, `createDataKey` for `DATA_KEY`.
3. `insertIfAbsent` under a new key id, `pk_` and 8 bytes from `SecureRandom` in hex.
4. `find` again and answer that row. It is the first caller's, which may not be this one's; the key just made is
   then dropped.

- [ ] **Step 5: Write the section of `docs/security.md`**

After `## Credentials`:

```markdown
## Person keys

The backend keeps a key directory, the table `person_keys`: for each person, the token's `sub`, one key per purpose.
The key of purpose `audit-text` is an RSA-3072 pair, whose public half is stored and whose private half is wrapped.
The key of purpose `memory` is 32 random bytes, wrapped. A key is created the first time it is asked for, once,
whichever replica asks first.

A key service wraps and unwraps them. With the `secret` provider the backend does it itself, with AES-256-GCM under
the master key `AISOLATE_AUDIT_KEY`. That key is a Secret of its own, apart from the credentials key, so the two can
be held and backed up separately. The person and the purpose are the associated data, so a wrapped key moved to
another person's row, or to the other purpose, does not open. Each row records which master key wrapped it, as a
short hash, so a changed key is told from a damaged row.

This keeps out whoever reads the database alone. Nothing asks for a person's key yet: sealing the text of the audit
trail and an airlock's memory of a conversation are built on this directory.
```

Under `## Residual risks`, after the bullet on the `credentials-key` Secret:

```markdown
- Whoever reads the `audit-key` Secret, or the backend pod's environment, and the database unwraps every person's
  keys. Lose that Secret and no person's key opens again: back it up, and keep it and the pod's `exec` to the
  operators who already hold the install.
```

- [ ] **Step 6: Run the backend's tests**

Run: `./gradlew :apps:backend:spotlessApply :apps:backend:test`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add apps/backend/src docs/security.md
git commit -s -m "feat: the key directory, person_keys"
```

### Task 4: The chart's master-key Secret

**Touches a guarantee:** what is stored and who reads it. The master key reaches the backend pod alone.

This task is in the chart's repository, `aisolate/charts/aisolate`, on a branch `feat/audit-key` cut from its
`origin/main`, in a merge request of its own. Read its `CONTRIBUTING.md` first.

**Files (in the chart's repository):**
- Create: `chart/templates/platform/backend/audit-key-secret.yaml`
- Modify: `chart/templates/_helpers.tpl` (`aisolate.generated`, `aisolate.rollOn`)
- Modify: `chart/templates/platform/backend/deployment.yaml` (the pod annotations, and the `env` after
  `AISOLATE_CREDENTIALS_KEY`)
- Modify: `chart/values.yaml` (`platform.audit.keys.existingSecret`, with its `## @param` line)
- Modify: `tests/chart/common.sh` (`render`), `tests/chart/verify-render-invariants.sh`
- Modify: `chart/README.md` (the paragraph on the generated Secrets), `SECURITY.md`, `CONTRIBUTING.md` (both list the
  generated Secrets), `chart/Chart.yaml` (`version`)
- Generated by `tests/chart/regenerate.sh`: the parameter table, `chart/values.schema.json`,
  `tests/chart/expected-results/*.yaml`

**Interfaces:**
- Produces: the Secret `audit-key` with the key `key`, holding 32 random bytes base64-encoded, generated on the
  first install and kept on upgrades; the backend's `AISOLATE_AUDIT_KEY` read from it, or from the Secret
  `platform.audit.keys.existingSecret` names; the pod annotation `checksum/audit-key`.

- [ ] **Step 1: Write the invariants**, in `verify-render-invariants.sh` beside those of the credentials key

- The `audit-key` Secret's `key`, decoded from base64 twice, is 32 bytes.
- The backend's Deployment, and no other, carries `checksum/audit-key`.
- The backend reads `AISOLATE_AUDIT_KEY` from `audit-key/key`, and the name `AISOLATE_AUDIT_KEY` appears once in the
  whole render.
- The headless install renders no `audit-key` Secret: add it to the loop over the generated Secrets.
- `own_secret platform.audit.keys.existingSecret audit-key audit-key '^AISOLATE_AUDIT_KEY$' "1:mine/key "`.

- [ ] **Step 2: Run them to see them fail**

Run: `tests/chart/test.sh`
Expected: FAIL at the first new invariant.

- [ ] **Step 3: Implement**

- `aisolate.generated` gains the entry `"keys" (dict "secret" "audit-key" "key" "key" "bytes" 32)`. An entry with
  `bytes` is generated with `randBytes`, which answers that many random bytes base64-encoded, where the others use
  `randAlphaNum`. `aisolate.rollOn` maps `keys` to `audit-key`.
- `audit-key-secret.yaml` follows `credentials-secret.yaml`: gated on `headless` and on the `existingSecret`.
- `common.sh` keeps the Secret's value and the `checksum/audit-key` annotation out of the goldens, as it does for the
  credentials key.
- `values.yaml`: `platform.audit.keys.existingSecret`, default `""`, described as the other `existingSecret`
  parameters are: an existing Secret with the master key the backend wraps every person's keys under, 32 random
  bytes base64-encoded, under the key `key`.
- The README's paragraph says four Secrets, and for `audit-key`: only the backend reads it, losing it loses every
  person's key, back it up, and a render without cluster access must name `platform.audit.keys.existingSecret`.
- `Chart.yaml`: the next `version`.

- [ ] **Step 4: Regenerate and run the checks**

Run: `README_GENERATOR_BIN=<your build of readme-generator-for-helm> tests/chart/regenerate.sh`, read the goldens'
diff (one new Secret, one annotation and one variable on the backend, nothing in `headless.yaml`), then
`README_GENERATOR_BIN=… tests/chart/test.sh`.
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -s -m "feat: the audit-key Secret, the master key of the person keys"
```

### Task 5: The version, the suites and the merge requests

**After:** Task 3, Task 4

**Files:**
- Modify: `gradle.properties` (`version=`, the next after `main`'s)

- [ ] **Step 1: Bump the version** and commit it: `git commit -s -m "chore: bump the version to <version>"`.

- [ ] **Step 2: Run the suites**

Run: `./gradlew spotlessCheck check`
Expected: PASS. The web workspace is untouched, so its checks are not run.

- [ ] **Step 3: Rebase on `origin/main`** if it moved; renumber the migration and bump the version again if `main`
  took them.

- [ ] **Step 4: Open the two merge requests**, the chart's first. Each names the guarantee it touches. Look at the
  open merge requests of each repository before pushing: one pipeline runs at a time.

- [ ] **Step 5: Merge only when asked, the chart's first.** A backend that requires `AISOLATE_AUDIT_KEY` must not
  reach a chart that does not render it: the chart's `main` follows the backend's images after every merge.

- [ ] **Step 6: Tell the owner about installs rendered without cluster access.** Each must create a Secret
  `audit-key` and name it in `platform.audit.keys.existingSecret` when it takes this chart; otherwise every render
  generates another master key.
