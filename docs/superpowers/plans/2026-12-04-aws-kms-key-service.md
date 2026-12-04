# AWS KMS Key Service Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the second key service, `aws-kms`, which makes and opens each person's `audit-text` and `memory` keys
under a KMS key of the customer's, with its settings, egress and credentials. It passes plan A's contract test against
a local emulator, and the install guide gains the key policy by purpose and the grant pattern that lets KMS enforce
the second approval of an opening.

**Architecture:** `AwsKmsKeyService` implements plan A's `KeyService` on the AWS SDK's `KmsClient`:
`GenerateDataKeyPairWithoutPlaintext` (RSA_3072) for `audit-text`, `GenerateDataKeyWithoutPlaintext` (AES_256) for
`memory`, and `Decrypt` for both, each call with the encryption context of the person and the purpose.
`KeyServiceConfig` builds it when `AISOLATE_AUDIT_KEYS_PROVIDER` is `aws-kms`, with credentials from the SDK's default
provider chain, and calls KMS for nothing at start. The contract test runs against local-kms in a container. The
chart renders the settings, the egress and the credentials, in its own merge request.

**Tech Stack:** Java 25, Spring Boot 4.2, AWS SDK for Java 2 at 2.55.14 (the version the airlock already resolves):
`kms`, `apache-client`, `sts`; Testcontainers with `nsmithuk/local-kms:3.11.7`; PostgreSQL 18; JUnit 5 and AssertJ;
Helm for the chart.

**Spec:** `docs/superpowers/specs/2026-12-02-audit-text-sealing-design.md`, section 7.2 fully, and sections 11, 12,
13 and 14 where they name the key service; `docs/superpowers/specs/2026-12-02-conversations-design.md`, sections 6.3
and 6.4. This is plan F of their sections 17 and 20. It builds on plan A,
`docs/superpowers/plans/2026-12-02-person-keys.md` (merged in !45): the interface, the contract test and the key
directory. The other four designs of 2026-12-02 do not mention the key service.

## Global Constraints

- **Provider:** `aws-kms`, as `KeyService.provider()` answers it and `person_keys.provider` records it. The table's
  `CHECK` already admits it: no migration.
- **Key pair** (`audit-text`): `GenerateDataKeyPairWithoutPlaintext`, `KeyPairSpec` `RSA_3072`. `publicKey` is the
  answer's `PublicKey` (DER SubjectPublicKeyInfo), `wrappedKey` its `PrivateKeyCiphertextBlob`, both as KMS sends
  them.
- **Data key** (`memory`): `GenerateDataKeyWithoutPlaintext`, `KeySpec` `AES_256`; `wrappedKey` is the answer's
  `CiphertextBlob`, `publicKey` empty.
- **Unwrap:** `Decrypt` with `KeyId` and the same encryption context. It answers what `secret` answers: the private key
  as PKCS#8 DER, or the data key's 32 bytes.
- **Encryption context**, exactly two pairs: `aisolate:subject` → the token's `sub`; `aisolate:purpose` →
  `KeyPurpose.wire()` (`audit-text` or `memory`).
- **Settings:** `platform.audit.keys.provider` (`secret`, the default, or `aws-kms`),
  `platform.audit.keys.awsKms.keyId`, `.region` and `.endpoint`; in the backend `AISOLATE_AUDIT_KEYS_PROVIDER`,
  `AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID`, `AISOLATE_AUDIT_KEYS_AWS_KMS_REGION`, `AISOLATE_AUDIT_KEYS_AWS_KMS_ENDPOINT`.
- **Credentials:** the AWS SDK's default provider chain. **Egress:** a peer of the backend's NetworkPolicy, as the
  trace store and Prometheus are.
- **AIsolate creates no grants.** A refused call is `KeyServiceUnavailableException`, which plan C shows as "waiting
  for the key service", and never `KeyUnreadableException`.
- **Nothing calls KMS at start.** A KMS outage touches a person's first exchange and openings alone (design
  section 11).
- **The backend only.** Neither airlock, neither MCP server and no endpoint changes, so this plan adds no conformance
  case: the two runtimes' pods are untouched, and the key endpoint answers as it does with `secret`.
- **Repository conventions** (`CONTRIBUTING.md`): tests named `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert`; one `@ParameterizedTest` for one logic over several inputs; comments say why;
  Conventional Commits, each signed off (`git commit -s`); the vocabulary (never "application", "app" or "turn");
  versions pinned in `gradle.lockfile`; a change to behaviour updates its page in `docs/` in the same merge request;
  the merge request bumps `version=` in `gradle.properties`.
- **No names.** Nothing written here, in code, tests, commits or merge requests, names a customer, its people, a
  product AIsolate was compared with, or a Region tied to them. Examples use `eu-west-2` and the account
  `111122223333`, AWS's own documentation account.
- **No key in a message.** No exception message, log line or `toString` carries a key's bytes, a wrapped key, a
  plaintext or AWS credentials. A refusal from KMS names the operation and AWS's error code, never the subject.

## Decisions this plan takes

The design calls its names and parameters open to review. All are kept: `aws-kms`, the three settings and their
names, the two names of the encryption context, `RSA_3072` and `AES_256`. The code narrows two of them:

1. **`keyId` is a key ARN**, `arn:<partition>:kms:<region>:<account>:key/<key id>`. The backend refuses an alias, an
   alias ARN or a bare key id at start. Why: `KeyService.masterKeyRef()` must name the master key without making a
   key (`PersonKeyDirectory.isCurrent`, which `AuditKeyService` calls whenever it serves a stored key, and
   `countNotCurrent` at start), and `person_keys.master_key_ref` must tell a key wrapped under another master key from one wrapped under
   this one. The key ARN is what KMS names in every answer and in CloudTrail. An alias can be moved to another key,
   after which every stored key would be wrapped under a key that is no longer the configured one, and a bare key id
   becomes the ARN only through a `DescribeKey` call, which would be a call at start and a permission more.
   `master_key_ref` is that ARN.
2. **`region` is optional**: empty, it is the ARN's. Set, it must equal the ARN's, since a KMS key is used in its own
   Region, and another Region stops the backend at start.

Where the designs are silent, this plan decides:

3. **`endpoint`** is an `http://` or `https://` URL with a host, for an emulator. A VPC endpoint with private DNS
   needs none: the Region's name resolves to it.
4. **`KEY_CHANGED` before any call**, as with `secret`: a row whose `master_key_ref` is not the configured ARN is
   refused without asking KMS. `Decrypt` also names `KeyId`, so KMS itself refuses a blob of another key
   (`IncorrectKeyException`).
5. **The refusals:**

   | KMS answers | Creating | Unwrapping |
   |---|---|---|
   | `InvalidCiphertextException`, `IncorrectKeyException` | (not answered to a creation) | `KeyUnreadableException(DAMAGED)`, with KMS's exception as the cause |
   | Any other `KmsException`: `AccessDeniedException`, `ThrottlingException`, `NotFoundException`, `DisabledException`, `KmsInvalidStateException`, `KeyUnavailableException`, `DependencyTimeoutException`, `KmsInternalException`, `InvalidKeyUsageException`, … | `KeyServiceUnavailableException` | `KeyServiceUnavailableException` |
   | `SdkClientException` (no network, a timeout, no credentials) and any other `SdkException` | `KeyServiceUnavailableException` | `KeyServiceUnavailableException` |
   | A wrapped key that is null or empty | | `DAMAGED`, without a call |

   The message of `KeyServiceUnavailableException` is `AWS KMS refused <operation>: <error code> (<AWS's message>)`
   for a `KmsException`, and `AWS KMS cannot be reached for <operation>: <the SDK's message>` otherwise.
6. **Timeouts:** 2 s to connect, 6 s per attempt, 9 s per call with its retries. The airlock pods wait 10 s for a key
   (`AuditKeys` in Java, `audit_keys.py` in Python), so the backend answers 503 before they give up. The SDK's
   standard retry mode (3 attempts) absorbs brief throttling within those 9 s.
7. **The HTTP client** is the SDK's Apache 4 client, built explicitly as the airlock's Bedrock client is, with
   `netty-nio-client` and `apache5-client` excluded. `sts` is on the runtime classpath: the default chain needs it for
   web identity (IRSA) and, without it, passes over web identity to the next source, so the cause shows only in
   the last source's refusal. EKS Pod Identity and static keys need
   nothing more.
8. **No plaintext in a log:** `application.properties` sets `logging.level.org.apache.http.wire` and
   `logging.level.org.apache.http.headers` to `off`, and `logging.level.software.amazon.awssdk` to `info`, so that a
   root logger turned to DEBUG does not write `Decrypt`'s answer (a person's private key) or the request headers
   (the session token).
9. **The plain copy:** `unwrap` answers the SDK's own array (`SdkBytes.asByteArrayUnsafe()`), which the caller zeroes.
   The SDK's response buffers cannot be zeroed, as the JDK's `PrivateKey` cannot with `secret`.
10. **The creation's answer is checked:** an answer whose `KeyId` is not the configured ARN is
    `KeyServiceUnavailableException`, and nothing is stored. The public key is not checked again: KMS makes an
    RSA_3072 pair, and the contract test checks the emulator's.
11. **A blank key id with `aws-kms` stops the backend at start**, in a cluster or not. Unlike `secret`, `aws-kms` is
    never the default, so choosing it without its key is a mistake. `new AwsKmsKeyService(kms, "")` makes and opens
    nothing (`KeyServiceUnavailableException`): the contract test needs such a service.
12. **The emulator is `nsmithuk/local-kms:3.11.7`**, measured on 2026-12-04. LocalStack's images need an account token
    since 2026-03-23. moto answers 500 to `GenerateDataKeyPairWithoutPlaintext` with `RSA_3072`. local-kms
    `4.0.0-rc.2` answers `InternalFailure` to a wrong context. 3.11.7, like its `latest`, makes both kinds of key,
    answers `InvalidCiphertextException` for another subject, another purpose, another key and a damaged or short
    blob, and takes subjects of up to 1,024 bytes in any script.
13. **The contract test meets the emulator's own header.** local-kms frames a blob as one byte (the ARN's length),
    the key ARN, 4 bytes (the backing key's version), then the sealed key: a data key's blob is 140 bytes, 1 + 75 + 4 +
    12 + 32 + 16. Given `KeyId`, local-kms reads the ARN in the header and does not authenticate it: a flipped byte
    there still opens, which is local-kms's leniency and not KMS's (KMS answers `IncorrectKeyException`, decision 5).
    So the contract test gains a hook, `authenticatedFrom(byte[])`, the first byte the implementation authenticates:
    0 by default, which leaves `secret` exactly as tested today. The emulator's test sets it past the header, and pins
    the leniency in a test of its own, so the override goes once local-kms authenticates its header.
14. **The chart**, with `aws-kms`: no `audit-key` Secret, no `AISOLATE_AUDIT_KEY` and no `checksum/audit-key`. It
    renders the key ARN, the Region and the endpoint when set; the egress to KMS (a peer, or public HTTPS on 443 when
    none); a second peer for the credentials (`credentialsEgress`: EKS Pod Identity's agent, or STS's VPC endpoint);
    annotations for the backend's ServiceAccount (IRSA); and, as a last resort, static keys from a Secret.
15. **Not in this plan:** creating or retiring grants (AIsolate creates none); the "waiting for the key service" state
    (plan C); the memory key's five-minute cache (plan D); a probe of KMS at start; moving an install from one provider
    to the other, and rotating keys (design section 16).

## As built

The tasks below are the plan as it was approved. Execution settled these points, which the tasks leave open or state
differently; where the two differ, the code and this list are right.

- **Task 1:** the client sets the SDK's standard retry mode itself: unset, 2.55.14 takes the legacy mode, 4 attempts.
  A refusal from KMS keeps only the first line of AWS's message, at most 400 characters, and the request id, and
  carries no cause: AWS's text for a signature mismatch can quote the canonical request, with the session token. A
  failure to reach KMS keeps the SDK's exception as its cause.
- **Task 2:** the Region's refusal shows the value only when it has a Region's form; `KeyServiceProperties.AwsKms.toString`
  shows only which values are set; the log test also checks the SDK's request signer. Spring binds the
  `AISOLATE_AUDIT_KEYS_AWS_KMS_*` variables by itself, so the start test does not depend on their lines in
  `application.properties`, which are kept.
- **Task 3:** `testcontainers` was already locked; the directory test uses one KMS key for its class.
- **Task 4:** the section closes `## Install the chart`. The key is made for AIsolate alone, its policy exactly the
  given statements with the customer's administrators' role, nothing else allowing `kms:Decrypt`, `kms:ReEncrypt*` or
  `kms:CreateGrant` and no grant but the approvers'; the page warns that changing the provider after the first
  install is not supported and loses every conversation; with static keys the IAM user's ARN takes the
  role's place; the page warns that KMS checks a new policy against whoever applies it; a retired grant can keep
  working five minutes too; the passages that fit `secret` alone name it; openings and the realm role
  `aisolate-audit-approver` are planned; a cancelled deletion leaves the key disabled until it is enabled. On top of
  plan D's conversations the pages say that with `aws-kms` a memory key opens with one logged `Decrypt` per person per
  five minutes of activity, which the key policy lets the backend's role do at any time; that a person's first
  conversation costs one `GenerateDataKeyWithoutPlaintext`; that after a switch to another KMS key each memory key
  is replaced at its person's next conversation, as is one KMS refuses with `InvalidCiphertextException` or
  `IncorrectKeyException`, and any other refusal replaces none; that a scheduled deletion stops a person's
  conversations once their memory key has left the backend's memory, and a deleted key takes every conversation; and
  that whoever acts as the backend's AWS role, with the database, opens every conversation, as the `audit-key` Secret
  does with `secret`.
- **Task 5:** no `enum` in `values.schema.json`, which the generator writes: the template refuses another provider.
  The chart's version is 0.2.15, after plan D's 0.2.14.
- **Task 6:** run on Opus, since the rebase onto plan D was not mechanical. A KMS outage also touches a conversation
  whose memory key has left the backend's memory, which is answered without its earlier questions and not kept. The
  pod waits 3 s for a conversation's open, less than a KMS call's 9 s (decision 6 is about the audit key's 10 s): a
  slow KMS leaves that exchange without its conversation, and the key the backend then unwraps serves the next. With
  plan D's test contexts and the directory test of Task 3, the backend's suite holds 30 pools of 10 connections, and
  the test database's 300 refused the next: it admits 400 (`Containers`). The merge requests are opened after the
  final review.

## Review Focus

1. **A key id written the wrong way**: an alias, an alias ARN, a bare key id, or a key ARN of another Region than
   `.region`. Expected: the backend stops at start, naming the variable and the form, never the value. Test in Task 2.
2. **The backend's role may not decrypt audit keys**: under the grant pattern, before the approver's grant exists,
   while it takes effect (up to five minutes), and after it is retired. Expected: `KeyServiceUnavailableException`,
   never `KeyUnreadableException`, which would mark the person's lines unreadable for good. Test in Task 1.
3. **KMS throttles new persons.** RSA_3072 data key pairs are limited to 4 a second per account and Region by
   default (0.5 in the China Regions), shared with every other caller in the account. Expected: the SDK retries
   within 9 s, then the key endpoint answers 503, nothing is stored, and the next ask tries again. Tests in Task 1
   (throttling is unavailable; the call's timeouts); the quota in the install guide, Task 4.
4. **No credentials, or no way to them**: no IRSA annotation, no egress to STS or to the Pod Identity agent, or `sts`
   missing from the jar. Expected: the backend starts, and the first call is `KeyServiceUnavailableException` with the
   SDK's reason. Tests in Task 1 (`SdkClientException`; `sts` on the runtime classpath) and Task 2 (a start makes no
   call).
5. **A key in a log**: an operator turns the root logger to DEBUG to diagnose KMS. Expected: the Apache client's wire
   and header logs stay off, and the SDK stays at INFO. Test in Task 2.

## File structure

Backend, under `apps/backend/src/main/java/com/reportix/aisolate/backend/`:

| File | Responsibility |
|---|---|
| `infrastructure/keys/AwsKmsKeyService.java` | The `aws-kms` provider: the calls, the context, the refusals, its client |
| `infrastructure/keys/KeyServiceProperties.java` | Gains the `aws-kms` settings |
| `infrastructure/keys/KeyServiceConfig.java` | Builds `aws-kms` when it is chosen |
| `apps/backend/src/main/resources/application.properties` | The three settings; the log levels of decision 8 |
| `gradle/libs.versions.toml`, `apps/backend/build.gradle.kts`, `apps/backend/gradle.lockfile` | The AWS SDK |

Tests, under `apps/backend/src/test/java/com/reportix/aisolate/backend/`: `infrastructure/keys/AwsKmsKeyServiceTest.java`
(a fake client), `infrastructure/keys/AwsKmsKeyServiceEmulatorTest.java` (the contract, on local-kms),
`infrastructure/keys/HttpLogLevelsTest.java`, `domain/personkey/PersonKeyDirectoryAwsKmsIntegrationTest.java`,
`support/FakeKms.java`, `support/LocalKms.java`; changed: `KeyServiceContractTest.java`, `KeyServiceConfigTest.java`,
`KeyServiceConfigStartTest.java`, `ArchitectureTest.java`.

Documentation: `docs/configuration.md`, `docs/security.md`, `docs/install.md`. The chart's repository: Task 5.

---

### Task 1: The `aws-kms` provider

**Touches a guarantee:** cryptography. Which KMS calls make and open a person's keys, with which context, and what a
refusal means.

**Files:**
- Modify: `gradle/libs.versions.toml`, `apps/backend/build.gradle.kts`, `apps/backend/gradle.lockfile`
- Create: `infrastructure/keys/AwsKmsKeyService.java`
- Create: `apps/backend/src/test/java/com/reportix/aisolate/backend/support/FakeKms.java`
- Test: `infrastructure/keys/AwsKmsKeyServiceTest.java`

**Interfaces:**
- Consumes, from plan A: `KeyService`, `KeyPurpose` (`wire()`, `kind()`), `CreatedKey`, `KeySubject.require`,
  `KeyUnreadableException(Reason, Throwable)`, `KeyServiceUnavailableException(String, Throwable)`.
- Produces, in `com.reportix.aisolate.backend.infrastructure.keys`:

```java
public final class AwsKmsKeyService implements KeyService, AutoCloseable {
  public static final String PROVIDER = "aws-kms";
  /** The encryption context's names, as a key policy's conditions and a grant's constraint name them. */
  public static final String SUBJECT_CONTEXT = "aisolate:subject";
  public static final String PURPOSE_CONTEXT = "aisolate:purpose";

  /**
   * @param kms the client; closed with this service
   * @param keyArn the KMS key's ARN; blank: no key, every operation is KeyServiceUnavailableException
   * @throws IllegalStateException for a value that is not a key ARN: names AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID and the
   *     form, never the value
   */
  public AwsKmsKeyService(KmsClient kms, String keyArn);

  /** The Region in a key ARN; the constructor's IllegalStateException for anything else. */
  public static String regionOf(String keyArn);

  /**
   * The client every aws-kms service uses: the Apache client, 2 s to connect, 6 s an attempt, 9 s a call.
   *
   * @param endpoint null for the Region's
   */
  public static KmsClient client(Region region, URI endpoint, AwsCredentialsProvider credentials);

  /** For the configuration's tests. */
  KmsClient kms();
}
```

- Produces, in `com.reportix.aisolate.backend.support` (tests): `FakeKms implements KmsClient`. It answers
  `generateDataKeyPairWithoutPlaintext`, `generateDataKeyWithoutPlaintext` and `decrypt` with the answer, or throws
  the exception, the test set for each; records every request, in order, in `requests()`; and records `close()`.

A key ARN matches `^arn:aws[a-z-]*:kms:([a-z0-9-]+):[0-9]{12}:key/[A-Za-z0-9-]+$`, the first group being its Region.

- [ ] **Step 1: Add the AWS SDK**

`gradle/libs.versions.toml`: `awssdk = "2.55.14"` under `[versions]` and
`awssdk-bom = { module = "software.amazon.awssdk:bom", version.ref = "awssdk" }` under `[libraries]`.
`apps/backend/build.gradle.kts`, with a comment naming why for each:

```kotlin
implementation(platform(libs.awssdk.bom))
implementation("software.amazon.awssdk:kms") {
    exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    exclude(group = "software.amazon.awssdk", module = "apache5-client")
}
implementation("software.amazon.awssdk:apache-client")
runtimeOnly("software.amazon.awssdk:sts") {
    exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    exclude(group = "software.amazon.awssdk", module = "apache5-client")
}
```

Refresh the lock with `./gradlew :apps:backend:dependencies --write-locks`. List the added jars with
`./gradlew :apps:backend:dependencies --configuration productionRuntimeClasspath` and check that each one's licence is
permissive (the SDK and the Apache client are Apache-2.0); neither `netty-nio-client` nor `apache5-client` may be among
them.

- [ ] **Step 2: Write `FakeKms` and `AwsKmsKeyServiceTest`**

`ARN = "arn:aws:kms:eu-west-2:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab"`,
`SUBJECT = "f3b0c442-98fc-4c1c-8b79-1d6f2a5e9c10"`. A KMS error the SDK does not model is built as
`KmsException.builder().awsErrorDetails(AwsErrorDetails.builder().errorCode(code).errorMessage(message).build()).statusCode(400).build()`.

| Test | Asserts |
|---|---|
| `givenAKeyPairIsMade_whenKmsIsAsked_thenTheKeyTheSpecAndTheContext` | one `GenerateDataKeyPairWithoutPlaintextRequest`: `keyId` `ARN`, `keyPairSpec` `RSA_3072`, `encryptionContext` equal to `Map.of(SUBJECT_CONTEXT, SUBJECT, PURPOSE_CONTEXT, "audit-text")`; the `CreatedKey` holds the answer's `publicKey` and `privateKeyCiphertextBlob`, and `ARN` as `masterKeyRef` |
| `givenADataKeyIsMade_whenKmsIsAsked_thenTheKeyTheSpecAndTheContext` | one `GenerateDataKeyWithoutPlaintextRequest`: `keyId` `ARN`, `keySpec` `AES_256`, the context with `"memory"`; `publicKey` empty, `wrappedKey` the answer's `ciphertextBlob` |
| `givenAWrappedKey_whenUnwrapped_thenDecryptWithTheKeyAndTheContext` (both purposes) | one `DecryptRequest`: `keyId` `ARN`, the wrapped bytes, the context with that purpose's wire name; the answer's plaintext bytes are returned |
| `givenARowOfAnotherKey_whenUnwrapped_thenKeyChangedWithoutACall` | `masterKeyRef` another key's ARN: `KEY_CHANGED`, and `requests()` is empty |
| `givenNoWrappedBytes_whenUnwrapped_thenDamagedWithoutACall` | `null` and `new byte[0]`: `DAMAGED`, no request |
| `givenKmsRefusesADecrypt_whenUnwrapped_thenTheRefusalIsMapped` (`@ParameterizedTest`) | decision 5's table, row by row: `InvalidCiphertextException` and `IncorrectKeyException` → `KeyUnreadableException` with `DAMAGED` and KMS's exception as the cause; `AccessDeniedException` and `ThrottlingException` (by error code), `NotFoundException`, `DisabledException`, `KmsInvalidStateException`, `KeyUnavailableException`, `DependencyTimeoutException`, `KmsInternalException`, `InvalidKeyUsageException`, and `SdkClientException.create("Unable to load credentials from any of the providers in the chain")` → `KeyServiceUnavailableException` |
| `givenKmsRefusesACreation_whenAKeyIsMade_thenUnavailable` (`@ParameterizedTest`, both kinds) | `AccessDeniedException`, `ThrottlingException`, `DisabledException`, `KmsInvalidStateException` and an `SdkClientException`: `KeyServiceUnavailableException` |
| `givenARefusal_whenItsMessageIsRead_thenTheOperationAndTheCodeAndNotTheSubject` | an `AccessDeniedException` to `Decrypt`: the message contains `Decrypt` and `AccessDeniedException` and does not contain `SUBJECT` |
| `givenKmsAnswersForAnotherKey_whenAKeyIsMade_thenUnavailable` (both kinds) | the answer's `keyId` is another ARN: `KeyServiceUnavailableException` |
| `givenAKeyArn_whenTheMasterKeyRefIsAsked_thenTheArnWithoutACall` | `masterKeyRef()` is `ARN`; `requests()` is empty |
| `givenAValueThatIsNotAKeyArn_whenConstructed_thenRefused` (`@ParameterizedTest`) | `"alias/aisolate"`, `"arn:aws:kms:eu-west-2:111122223333:alias/aisolate"`, `"1234abcd-12ab-34cd-56ef-1234567890ab"`, `"arn:aws:kms:eu-west-2:111122223333:key/"`, `"arn:aws:s3:::aisolate"`: `IllegalStateException` containing `AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID` and not the value |
| `givenAKeyArn_whenItsRegionIsRead_thenTheRegion` (`@CsvSource`) | `ARN` → `eu-west-2`; `arn:aws-us-gov:kms:us-gov-west-1:111122223333:key/mrk-1234abcd12ab34cd56ef1234567890ab` → `us-gov-west-1`; `arn:aws-cn:kms:cn-north-1:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab` → `cn-north-1` |
| `givenTheClient_whenBuilt_thenACallEndsBeforeAPodGivesUp` | `client(Region.EU_WEST_2, URI.create("http://127.0.0.1:9"), …)`: its `serviceClientConfiguration()` has the Region `eu-west-2`, that endpoint, `apiCallTimeout` 9 s and `apiCallAttemptTimeout` 6 s |
| `givenTheService_whenClosed_thenItsClientIsClosed` | `FakeKms` recorded `close()` |
| `givenTheBackendsRuntime_whenWebIdentityIsUsed_thenStsIsThere` | `Class.forName("software.amazon.awssdk.services.sts.internal.StsWebIdentityCredentialsProviderFactory")` does not throw (check the name in the `sts` jar: it is the class the default chain loads for web identity) |

Plan A's subject and kind checks are the contract test's and run in Task 3, against the emulator.

- [ ] **Step 3: Run it to see it fail**

Run: `./gradlew :apps:backend:test --tests '*AwsKmsKeyServiceTest'`
Expected: the compilation fails, `AwsKmsKeyService` does not exist.

- [ ] **Step 4: Implement `AwsKmsKeyService`**

Each operation calls `KeySubject.require(subject)` first, then checks the purpose's kind (creations), then that a key is
set, then `KEY_CHANGED` (unwrap), before any call: plan A's order. The encryption context is one
`Map.of(SUBJECT_CONTEXT, subject, PURPOSE_CONTEXT, purpose.wire())`. `client(…)` builds `KmsClient.builder()` with
`ApacheHttpClient.builder().connectionTimeout(2 s)`, `overrideConfiguration(c -> c.apiCallTimeout(9 s)
.apiCallAttemptTimeout(6 s))`, the Region, the credentials and `endpointOverride` when the endpoint is not null.
`close()` closes the client.

- [ ] **Step 5: Run it to see it pass**

Run: `./gradlew :apps:backend:spotlessApply :apps:backend:test --tests '*AwsKmsKeyServiceTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add gradle/libs.versions.toml apps/backend/build.gradle.kts apps/backend/gradle.lockfile \
        apps/backend/src/main/java/com/reportix/aisolate/backend/infrastructure/keys/AwsKmsKeyService.java \
        apps/backend/src/test/java/com/reportix/aisolate/backend/infrastructure/keys/AwsKmsKeyServiceTest.java \
        apps/backend/src/test/java/com/reportix/aisolate/backend/support/FakeKms.java
git commit -s -m "feat: the aws-kms key service"
```

### Task 2: The settings and the choice of provider

**After:** Task 1

**Touches a guarantee:** cryptography and the log. Which KMS key wraps a person's keys, that a wrong one stops the
backend at start, and that no key reaches a log line.

**Files:**
- Modify: `infrastructure/keys/KeyServiceProperties.java`, `infrastructure/keys/KeyServiceConfig.java`
- Modify: `apps/backend/src/main/resources/application.properties` (after `aisolate.audit.keys.master-key`)
- Modify: `KeyServiceConfigTest.java`, `KeyServiceConfigStartTest.java`, `ArchitectureTest.java`
- Test: `infrastructure/keys/HttpLogLevelsTest.java`

**Interfaces:**
- Consumes, from Task 1: `new AwsKmsKeyService(KmsClient, String)`, `AwsKmsKeyService.regionOf`,
  `AwsKmsKeyService.client(Region, URI, AwsCredentialsProvider)`, `AwsKmsKeyService.PROVIDER`, `kms()`.
- Produces:

```java
@ConfigurationProperties("aisolate.audit.keys")
public record KeyServiceProperties(
    @DefaultValue(SecretKeyService.PROVIDER) String provider,
    String masterKey,
    @DefaultValue("60") int newPerMinute,
    @DefaultValue AwsKms awsKms) {

  /** The aws-kms provider's settings, each stripped; blank: not set. */
  public record AwsKms(String keyId, String region, String endpoint) {}
}
```

  `KeyServiceConfig.keyService(KeyServiceProperties, ClusterProperties)` keeps its signature. Existing tests construct
  the properties with a fourth argument, `new KeyServiceProperties.AwsKms(null, null, null)`.

- [ ] **Step 1: Write the tests**

`KeyServiceConfigTest` (`ARN` as in Task 1, endpoint `http://127.0.0.1:9`, where nothing listens, so a test that
called KMS would fail):

| Test | Asserts |
|---|---|
| `givenTheAwsKmsProvider_whenBuilt_thenTheKmsKeyServiceOnTheKeyArn` | `provider()` is `"aws-kms"`; `masterKeyRef()` is `ARN`; the client's Region is `eu-west-2` and its endpoint the one set |
| `givenAwsKmsWithoutAKeyId_whenBuilt_thenRefused` | in a cluster and without one: `IllegalStateException` containing `AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID` |
| `givenAwsKmsAndAnAlias_whenBuilt_thenRefused` | `"alias/aisolate"`: `IllegalStateException` containing `AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID` and not `alias/aisolate` |
| `givenARegionOtherThanTheKeys_whenBuilt_thenRefused` | `.region` `eu-central-1` with `ARN`: `IllegalStateException` containing `AISOLATE_AUDIT_KEYS_AWS_KMS_REGION` |
| `givenTheKeysRegion_whenBuilt_thenAccepted` | `.region` `eu-west-2`: built |
| `givenAnEndpointThatIsNoHttpUrl_whenBuilt_thenRefused` (`@ParameterizedTest`) | `"localhost:4566"`, `"ftp://kms.example"`, `"http://"`: `IllegalStateException` containing `AISOLATE_AUDIT_KEYS_AWS_KMS_ENDPOINT` and not the value |
| `givenAwsKmsInAClusterWithoutAMasterKey_whenBuilt_thenNotRefused` | `masterKey` `""` and `new ClusterProperties("aisolate")`: built, provider `"aws-kms"` |
| `givenAnotherProvider_whenBuilt_thenRefused` | its `@ValueSource` becomes `{"hsm", "", "SECRET", "AWS-KMS", "aws_kms"}`; it still asserts `AISOLATE_AUDIT_KEYS_PROVIDER` and `not shown` |
| `givenTheAwsKmsProvider_whenPrinted_thenItIsShown` | `toString()` contains `aws-kms` and not the master key |

`KeyServiceConfigStartTest`, through `application.properties` and the variables an operator sets:

| Test | Asserts |
|---|---|
| `givenTheAwsKmsVariablesInACluster_whenStarted_thenTheKmsKeyServiceOnThatKey` | `AISOLATE_CLUSTER_NAMESPACE=aisolate`, `AISOLATE_AUDIT_KEYS_PROVIDER=aws-kms`, `AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID=<ARN>`, `AISOLATE_AUDIT_KEYS_AWS_KMS_REGION=eu-west-2`, `AISOLATE_AUDIT_KEYS_AWS_KMS_ENDPOINT=http://127.0.0.1:9`, no `AISOLATE_AUDIT_KEY`: it starts; `provider()` `"aws-kms"`, `masterKeyRef()` `ARN`, the client's endpoint that one |
| `givenAwsKmsWithoutItsKeyId_whenStarted_thenRefused` | the root cause contains `AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID` |
| `givenAnotherProvider_whenStarted_thenRefused` | the value becomes `hsm`: `aws-kms` is a provider now |

`HttpLogLevelsTest.givenTheRootLoggerAtDebug_whenTheBackendStarts_thenNoWireHeaderOrSdkDebug`: start a
`SpringApplication` of an empty `@Configuration` with `WebApplicationType.NONE` and the default property
`logging.level.root=debug`, so that the backend's `application.properties` is read and the logging system set up.
Assert that `LoggerFactory.getLogger("com.reportix.aisolate.example").isDebugEnabled()` is true (the root took) and
that `org.apache.http.wire`, `org.apache.http.headers` and `software.amazon.awssdk.request` are not at DEBUG. Close
the context and set the root back to INFO in a `finally`, since the test JVM is shared.

`ArchitectureTest`: no class outside `..infrastructure.keys..` depends on `software.amazon.awssdk..`.

- [ ] **Step 2: Run them to see them fail**

Run: `./gradlew :apps:backend:test --tests '*KeyServiceConfig*' --tests '*HttpLogLevelsTest' --tests '*ArchitectureTest'`
Expected: the compilation fails, `KeyServiceProperties.AwsKms` does not exist.

- [ ] **Step 3: Implement the settings and the choice**

`application.properties`, after the master key, extending the comment above it in the file's style:

```properties
aisolate.audit.keys.aws-kms.key-id=${AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID:}
aisolate.audit.keys.aws-kms.region=${AISOLATE_AUDIT_KEYS_AWS_KMS_REGION:}
aisolate.audit.keys.aws-kms.endpoint=${AISOLATE_AUDIT_KEYS_AWS_KMS_ENDPOINT:}
```

and, with a comment saying why (decision 8):

```properties
logging.level.org.apache.http.wire=off
logging.level.org.apache.http.headers=off
logging.level.software.amazon.awssdk=info
```

`KeyServiceConfig.keyService`: `secret` as today; `aws-kms` checks the key id (blank: refused), its Region against
`.region` (the refusal names both Regions, which are not secret), and the endpoint, then builds
`new AwsKmsKeyService(AwsKmsKeyService.client(Region.of(region), endpoint, DefaultCredentialsProvider.builder().build()), keyId)`.
Any other provider: the refusal names `AISOLATE_AUDIT_KEYS_PROVIDER` and both providers, and says the value is not
shown. `KeyServiceProperties.toString` shows the provider when it is `secret` or `aws-kms`.

- [ ] **Step 4: Run the backend's tests**

Run: `./gradlew :apps:backend:spotlessApply :apps:backend:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add apps/backend/src
git commit -s -m "feat: the aws-kms provider's settings, and no key in a debug log"
```

### Task 3: The contract test against an emulator

**After:** Task 1

**Touches a guarantee:** cryptography. The same contract `secret` keeps, now against a KMS API.

**Files:**
- Modify: `apps/backend/build.gradle.kts` (`testImplementation("org.testcontainers:testcontainers")`, as the airlock
  has it), `apps/backend/gradle.lockfile`
- Create: `support/LocalKms.java`
- Modify: `infrastructure/keys/KeyServiceContractTest.java`
- Test: `infrastructure/keys/AwsKmsKeyServiceEmulatorTest.java`,
  `domain/personkey/PersonKeyDirectoryAwsKmsIntegrationTest.java`

**Interfaces:**
- Consumes, from Task 1: `AwsKmsKeyService(KmsClient, String)`, `AwsKmsKeyService.client(…)`, `SUBJECT_CONTEXT`, `PURPOSE_CONTEXT`.
- Produces, in `com.reportix.aisolate.backend.support`:

```java
public final class LocalKms {
  public static final String IMAGE = "nsmithuk/local-kms:3.11.7";
  public static final String REGION = "eu-west-2";
  public static final String ACCOUNT = "111122223333";

  /** A client of the one emulator of the test JVM, started on first use; never closed by a test. */
  public static synchronized KmsClient client();

  /** A new symmetric encryption key on the emulator: its ARN. */
  public static String newKey();
}
```

- Produces, in `KeyServiceContractTest`:

```java
/** The first byte of a wrapped key this implementation authenticates: 0, all of them, unless overridden. */
protected int authenticatedFrom(byte[] wrappedKey);
```

  and `Flipped.in(byte[] wrappedKey, int from)`: `FIRST` is `from`, `MIDDLE` is `from + (length - from) / 2`, `LAST`
  is `length - 1`. Both callers pass `authenticatedFrom(wrappedKey)`.

- [ ] **Step 1: Write `LocalKms` and the hook**

The container: `IMAGE`, the environment `KMS_REGION=eu-west-2` and `KMS_ACCOUNT_ID=111122223333`, the port 8080, and
`Wait.forLogMessage(".*Local KMS started.*\\n", 1)` (the line ends with its newline). The client: `AwsKmsKeyService.client(Region.of(REGION),
<the container's URL>, StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))`. `newKey()`
answers `createKey()`'s `keyMetadata().arn()`.

- [ ] **Step 2: Run `SecretKeyServiceTest` to see the hook change nothing**

Run: `./gradlew :apps:backend:test --tests '*SecretKeyServiceTest'`
Expected: PASS, the same tests as before.

- [ ] **Step 3: Write `AwsKmsKeyServiceEmulatorTest extends KeyServiceContractTest`**

Its services: on `LocalKms.newKey()`, on a second new key, and `new AwsKmsKeyService(LocalKms.client(), "")` without
one. `authenticatedFrom(wrapped)` is `1 + Byte.toUnsignedInt(wrapped[0]) + 4`, with decision 13's reason in its
comment. Its own tests:

| Test | Asserts |
|---|---|
| `givenAWrappedKey_whenKmsDecryptsItWithTheContextByName_thenItOpens` (both purposes) | `LocalKms.client().decrypt(…)` with the key's ARN, the wrapped key and `Map.of("aisolate:subject", SUBJECT, "aisolate:purpose", purpose.wire())`, written out and not through the constants: 32 bytes for `MEMORY`; `RsaPairs.match` for `AUDIT_TEXT`. These are the names a key policy and a grant name |
| `givenAKeyMadeOnTheEmulator_whenItsReferenceIsRead_thenTheKeyArn` | `masterKeyRef` equals the key's ARN and matches `^arn:aws:kms:eu-west-2:111122223333:key/[0-9a-f-]{36}$` |
| `givenTheEmulatorsHeader_whenAByteOfItsKeyArnIsFlipped_thenTheEmulatorStillOpensIt` | a data key's byte at index 40 (the key id's first character in the header) flipped: `unwrap` answers 32 bytes. Its comment: when this fails, local-kms authenticates its header, and `authenticatedFrom`'s override goes |

- [ ] **Step 4: Write `PersonKeyDirectoryAwsKmsIntegrationTest`**

Set up as `PersonKeyDirectoryIntegrationTest` is, with `aisolate.test.database=aisolate_person_keys_kms`; it autowires
`PersonKeyRepository` and `PersonKeyDirectory` (the `secret` one), and builds
`kms = new PersonKeyDirectory(repository, new AwsKmsKeyService(LocalKms.client(), LocalKms.newKey()))`.

| Test | Asserts |
|---|---|
| `givenANewPerson_whenTheirKeyIsMadeThroughKms_thenTheRowNamesTheProviderAndTheKey` (both purposes) | `keyId` matches `pk_[0-9a-f]{16}`; `provider` `"aws-kms"`; `masterKeyRef` the key's ARN; `publicKey` empty exactly for `MEMORY`; `unwrap` opens it (32 bytes, or `RsaPairs.match`); `isCurrent` is true |
| `givenAKeyOfTheSecretProvider_whenTheKmsDirectoryReadsIt_thenProviderChangedAndNotCurrent` | a `MEMORY` key made by the `secret` directory: `kms.unwrap` is `PROVIDER_CHANGED`, `kms.isCurrent` false, `kms.countNotCurrent(MEMORY)` 1 |

- [ ] **Step 5: Run them**

Run: `./gradlew :apps:backend:spotlessApply :apps:backend:test --tests '*AwsKmsKeyServiceEmulatorTest' --tests '*PersonKeyDirectoryAwsKmsIntegrationTest' --tests '*SecretKeyServiceTest'`
Expected: PASS, every contract test listed under `AwsKmsKeyServiceEmulatorTest` for both purposes.

- [ ] **Step 6: Commit**

```bash
git add apps/backend/build.gradle.kts apps/backend/gradle.lockfile apps/backend/src/test
git commit -s -m "test: the key service contract against a KMS emulator"
```

### Task 4: The documentation

**After:** Task 2

**Files:**
- Modify: `docs/configuration.md` (the Backend table), `docs/security.md` (`## Person keys`, `## Residual risks`),
  `docs/install.md` (a section under `## Install the chart`)

- [ ] **Step 1: `docs/configuration.md`**, in the table's alphabetical order

`AISOLATE_AUDIT_KEY`: "Required with `AISOLATE_CLUSTER_NAMESPACE`" becomes "Required with
`AISOLATE_CLUSTER_NAMESPACE` and the `secret` provider; unused with `aws-kms`". `AISOLATE_AUDIT_KEYS_PROVIDER` becomes:

```markdown
| `AISOLATE_AUDIT_KEYS_PROVIDER` | `secret` | The key service that wraps a person's keys. `secret`: the backend itself, under `AISOLATE_AUDIT_KEY`. `aws-kms`: the KMS key `AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID` names, with AWS credentials from the AWS SDK's default chain (the `AWS_*` variables, web identity, EKS Pod Identity) ([The master key in AWS KMS](install.md#the-master-key-in-aws-kms)). Any other value stops the backend at start |
```

New rows:

```markdown
| `AISOLATE_AUDIT_KEYS_AWS_KMS_ENDPOINT` | empty | With `aws-kms`, a KMS endpoint in place of the Region's, for a local emulator: an `http://` or `https://` URL. Empty: the Region's. Any other value stops the backend at start |
| `AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID` | empty | With `aws-kms`, the KMS key's ARN, `arn:aws:kms:<region>:<account>:key/<key id>`: a symmetric encryption key, not in a custom key store. Each person's key records it, and opens only under it. Required with `aws-kms`: empty, an alias or a bare key id stops the backend at start |
| `AISOLATE_AUDIT_KEYS_AWS_KMS_REGION` | empty | With `aws-kms`, the key's Region. Empty: the Region in its ARN; another one stops the backend at start |
```

- [ ] **Step 2: `docs/security.md`**

Under `## Person keys`, after the paragraph on the `secret` provider:

```markdown
With the `aws-kms` provider the master key is a symmetric KMS key of the customer's, and never leaves KMS. The backend
has KMS make each key already wrapped (`GenerateDataKeyPairWithoutPlaintext`, RSA_3072, for `audit-text`;
`GenerateDataKeyWithoutPlaintext`, AES_256, for `memory`), so it never sees a key when one is made, and has KMS open
one with `Decrypt`. Every call carries the encryption context `aisolate:subject` (the person) and `aisolate:purpose`:
KMS opens a wrapped key for its own person and purpose alone, and writes the context into the customer's CloudTrail
log, an independent record of whose key was opened and when. Each row records the key's ARN, and the backend opens
only rows of the key it is configured with. The key policy can treat the two purposes differently, and can leave
every opening of an audit key to a grant an approver issues ([The master key in AWS KMS](install.md#the-master-key-in-aws-kms)).
```

Under `## Residual risks`: the bullet on the `audit-key` Secret begins "With the `secret` provider, whoever reads…";
after it:

```markdown
- With the `aws-kms` provider, whoever acts as the backend's AWS role (the pod's credentials, or Java code a deploy
  runs in the backend) can have KMS open what the key policy lets that role decrypt: every memory key, and every audit
  key unless the policy leaves audit keys to per-opening grants, in which case only those with a live grant. KMS logs
  each call with the person's subject. Lose the KMS key, or let its deletion complete, and no person's key opens again.
```

The two bullets on Java deploys name "`AISOLATE_AUDIT_KEY` (or, with `aws-kms`, the backend's AWS credentials)".

- [ ] **Step 3: `docs/install.md`, a section `### The master key in AWS KMS`**

After the paragraph on backing up the `audit-key` Secret. It says, in the page's voice:

- `platform.audit.keys.provider: aws-kms` keeps the master key in a KMS key of the customer's. The key is a symmetric
  encryption key (`SYMMETRIC_DEFAULT`, usage `ENCRYPT_DECRYPT`) in KMS's own key store, not a CloudHSM or external
  one, named by its key ARN in `platform.audit.keys.awsKms.keyId`; `.region` only to state the ARN's Region;
  `.endpoint` only for an emulator. No `audit-key` Secret is rendered then.
- Automatic key rotation can stay on: the ARN does not change. A different key never replaces it on an install: the
  keys wrapped under the former one do not open under the new one, and the backend logs an ERROR at start, as with a
  new master key.
- **Credentials**, the backend's AWS role, through the SDK's default chain: IAM roles for service accounts
  (`platform.audit.keys.awsKms.serviceAccountAnnotations: {eks.amazonaws.com/role-arn: <role ARN>}`); or EKS Pod
  Identity (an association for the ServiceAccount `backend`, and
  `platform.audit.keys.awsKms.credentialsEgress: {cidr: 169.254.170.23/32, port: 80}`); or, as a last resort, static
  keys in a Secret (`platform.audit.keys.awsKms.credentialsSecret`), which are long-lived. The role needs no IAM
  policy for this key: the key policy below grants it what it needs, and an IAM policy that allowed `kms:Decrypt` on
  the key would get around the split by purpose.
- **Egress**: empty `platform.audit.keys.awsKms.egress` is public HTTPS, which also reaches STS for IAM roles for
  service accounts. With KMS's VPC endpoint, name its subnets as the peer (`cidr`, `port: 443`), and give STS its own
  endpoint through `credentialsEgress`.
- **Quotas**: a new person costs one `GenerateDataKeyPairWithoutPlaintext` (RSA_3072), limited by default to 4 a
  second per account and Region (0.5 in the China Regions) and shared with the account's other callers. Beyond that,
  a new person's first exchange is refused with 503 `audit unavailable` until KMS admits the call. Raise the quota in
  Service Quotas before many people start at once. `Decrypt` and `GenerateDataKeyWithoutPlaintext` share the
  symmetric quota of 10,000 a second or more.
- **Deletion**: scheduling the key's deletion (a waiting period of 7 to 30 days) at once stops new persons and every
  opening (503); cancel it within the period. A deleted key takes every sealed text and conversation with it.
- **The key policy**, by purpose, as below, merged into the customer's own. It leaves out the account's default
  statement (`arn:aws:iam::<account>:root` with `kms:*`), which would let any IAM policy of the account allow
  `kms:Decrypt` on the key. The administrators' statement holds no cryptographic operation and no `kms:CreateGrant`;
  an administrator can still change the policy, and KMS logs that too.

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "KeyAdministrators",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/kms-key-administrators" },
      "Action": [
        "kms:DescribeKey", "kms:GetKeyPolicy", "kms:PutKeyPolicy", "kms:GetKeyRotationStatus",
        "kms:EnableKeyRotation", "kms:ListGrants", "kms:ListResourceTags", "kms:TagResource",
        "kms:UntagResource", "kms:EnableKey", "kms:DisableKey", "kms:ScheduleKeyDeletion", "kms:CancelKeyDeletion"
      ],
      "Resource": "*"
    },
    {
      "Sid": "AIsolateMakesAuditKeys",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-backend" },
      "Action": "kms:GenerateDataKeyPairWithoutPlaintext",
      "Resource": "*",
      "Condition": {
        "StringEquals": { "kms:EncryptionContext:aisolate:purpose": "audit-text", "kms:DataKeyPairSpec": "RSA_3072" },
        "ForAllValues:StringEquals": { "kms:EncryptionContextKeys": ["aisolate:subject", "aisolate:purpose"] },
        "Null": { "kms:EncryptionContext:aisolate:subject": "false" }
      }
    },
    {
      "Sid": "AIsolateMakesMemoryKeys",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-backend" },
      "Action": "kms:GenerateDataKeyWithoutPlaintext",
      "Resource": "*",
      "Condition": {
        "StringEquals": { "kms:EncryptionContext:aisolate:purpose": "memory" },
        "ForAllValues:StringEquals": { "kms:EncryptionContextKeys": ["aisolate:subject", "aisolate:purpose"] },
        "Null": { "kms:EncryptionContext:aisolate:subject": "false" }
      }
    },
    {
      "Sid": "AIsolateOpensMemoryKeys",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-backend" },
      "Action": "kms:Decrypt",
      "Resource": "*",
      "Condition": {
        "StringEquals": { "kms:EncryptionContext:aisolate:purpose": "memory" },
        "ForAllValues:StringEquals": { "kms:EncryptionContextKeys": ["aisolate:subject", "aisolate:purpose"] },
        "Null": { "kms:EncryptionContext:aisolate:subject": "false" }
      }
    },
    {
      "Sid": "AIsolateOpensAuditKeys",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-backend" },
      "Action": "kms:Decrypt",
      "Resource": "*",
      "Condition": {
        "StringEquals": { "kms:EncryptionContext:aisolate:purpose": "audit-text" },
        "ForAllValues:StringEquals": { "kms:EncryptionContextKeys": ["aisolate:subject", "aisolate:purpose"] },
        "Null": { "kms:EncryptionContext:aisolate:subject": "false" }
      }
    }
  ]
}
```

- **By default** (the policy above), the backend's role may open audit keys at any time, AIsolate's two-person rule
  decides when it does, and KMS logs every opening.
- **Two-person approval enforced by KMS** (optional): leave out `AIsolateOpensAuditKeys` and add the approvers'
  statements. Then, for each opening, an approver issues a grant with their own AWS identity, and retires it when the
  opening ends. AIsolate creates no grants; until a grant takes effect (up to five minutes), the opening waits for
  the key service. A grant opens every audit line of that person for as long as it lives: the period and the scope
  are AIsolate's to enforce, so retire it promptly. The approvers' AWS role belongs to the same people as the realm
  role `aisolate-audit-approver`.

```json
    {
      "Sid": "AuditApproversGrantOneOpening",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-audit-approvers" },
      "Action": "kms:CreateGrant",
      "Resource": "*",
      "Condition": {
        "StringEquals": {
          "kms:GranteePrincipal": "arn:aws:iam::111122223333:role/aisolate-backend",
          "kms:GrantConstraintType": "EncryptionContextEquals",
          "kms:EncryptionContext:aisolate:purpose": "audit-text"
        },
        "ForAllValues:StringEquals": {
          "kms:GrantOperations": ["Decrypt"],
          "kms:EncryptionContextKeys": ["aisolate:subject", "aisolate:purpose"]
        },
        "Null": { "kms:EncryptionContext:aisolate:subject": "false" }
      }
    },
    {
      "Sid": "AuditApproversEndOpenings",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-audit-approvers" },
      "Action": ["kms:ListGrants", "kms:RevokeGrant"],
      "Resource": "*"
    }
```

```bash
aws kms create-grant \
  --key-id arn:aws:kms:eu-west-2:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab \
  --grantee-principal arn:aws:iam::111122223333:role/aisolate-backend \
  --retiring-principal arn:aws:iam::111122223333:role/aisolate-audit-approvers \
  --operations Decrypt \
  --constraints '{"EncryptionContextEquals":{"aisolate:subject":"<subject>","aisolate:purpose":"audit-text"}}' \
  --name aisolate-opening-<opening id>
# when the opening ends
aws kms retire-grant --key-id arn:aws:kms:eu-west-2:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab \
  --grant-id <the grant id create-grant answered>
```

  `<subject>` is the person's `sub`, exactly. If `docs/audit.md` on the branch's base describes openings, link it and
  say that the opening's page shows the subject. Otherwise say that AIsolate opens no audit key yet, and that this is
  what each opening will need.

- [ ] **Step 4: Check the pages**

Run: `grep -n "AWS_KMS\|aws-kms\|the-master-key-in-aws-kms" docs/*.md`
Expected: every link resolves to the new section; the JSON blocks parse (`python3 -m json.tool` on the first block;
the second is a fragment of the same `Statement` array).

- [ ] **Step 5: Commit**

```bash
git add docs/configuration.md docs/security.md docs/install.md
git commit -s -m "docs: the master key in AWS KMS, its key policy and its grants"
```

### Task 5: The chart, in its own merge request

**After:** Task 2

**Touches a guarantee:** what is stored and who reads it, and the network. The backend reaches KMS and its
credentials and nothing more; with `aws-kms`, no master key is generated.

This task is in the chart's repository, `aisolate/charts/aisolate`, on a branch `feat/aws-kms` cut from its
`origin/main`, in a merge request of its own. Read its `CONTRIBUTING.md` first. Its checkout may be another session's
working copy: if it is not clean and on `main`, ask before anything else.

**Files (in the chart's repository):**
- Modify: `chart/values.yaml` (under `platform.audit.keys`), `chart/values.schema.json`, `chart/README.md`
- Modify: `chart/templates/platform/backend/deployment.yaml` (the env, the pod annotations),
  `chart/templates/platform/backend/audit-key-secret.yaml`, `chart/templates/platform/backend/networkpolicy.yaml`,
  `chart/templates/platform/backend/rbac.yaml` (the ServiceAccount)
- Modify: `tests/chart/verify-render-invariants.sh`; regenerated: `tests/chart/expected-results/*.yaml`
- Modify: `chart/Chart.yaml` (`version`); `SECURITY.md` and `CONTRIBUTING.md` where they list the generated Secrets

**Interfaces:**
- Consumes, from Task 2: the variables `AISOLATE_AUDIT_KEYS_PROVIDER`, `AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID`,
  `AISOLATE_AUDIT_KEYS_AWS_KMS_REGION`, `AISOLATE_AUDIT_KEYS_AWS_KMS_ENDPOINT`.
- Produces, under `platform.audit.keys`:

```yaml
    ## @param platform.audit.keys.provider The key service that wraps every person's keys: secret (the backend, under the master key in the audit-key Secret) or aws-kms (a KMS key of yours, awsKms.keyId; no audit-key Secret then)
    provider: secret
    awsKms:
      ## @param platform.audit.keys.awsKms.keyId The KMS key's ARN (arn:aws:kms:<region>:<account>:key/<key id>), a symmetric encryption key; required with provider aws-kms, where an alias or a bare key id is refused
      keyId: ""
      ## @param platform.audit.keys.awsKms.region The key's Region; empty: the one in its ARN
      region: ""
      ## @param platform.audit.keys.awsKms.endpoint A KMS endpoint in place of the Region's, for an emulator; empty: the Region's
      endpoint: ""
      ## @param platform.audit.keys.awsKms.egress [object] KMS as the backend's NetworkPolicy peer, e.g. a VPC endpoint's subnets: namespaceSelector and podSelector, or cidr (/8 or longer), plus port; empty: public HTTPS
      egress: {}
      ## @param platform.audit.keys.awsKms.credentialsEgress [object] Where the backend's AWS credentials come from, as a second peer: 169.254.170.23/32 port 80 for EKS Pod Identity, or STS's VPC endpoint; empty: none beyond the KMS peer
      credentialsEgress: {}
      ## @param platform.audit.keys.awsKms.serviceAccountAnnotations [object] Annotations of the backend's ServiceAccount with aws-kms, e.g. eks.amazonaws.com/role-arn for IAM roles for service accounts
      serviceAccountAnnotations: {}
      ## @param platform.audit.keys.awsKms.credentialsSecret An existing Secret with AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY, for a cluster outside EKS; long-lived keys, the last resort; empty: none
      credentialsSecret: ""
```

- [ ] **Step 1: Write the invariants**, beside those of the `audit-key` Secret, on a render
  `kms=$(render_with --values "$values/full.yaml" --set platform.audit.keys.provider=aws-kms --set platform.audit.keys.awsKms.keyId=<ARN>)`

- The default render's backend has `AISOLATE_AUDIT_KEYS_PROVIDER` `secret` and no `AISOLATE_AUDIT_KEYS_AWS_KMS_*`; its
  ServiceAccount carries no annotation.
- `kms` renders no `audit-key` Secret, no `checksum/audit-key`, and the name `AISOLATE_AUDIT_KEY` nowhere; its backend
  has the provider `aws-kms` and the key id `<ARN>`, and no `_REGION` or `_ENDPOINT` while those are empty. Set, each
  appears with its value.
- `kms`'s backend NetworkPolicy has the public HTTPS rule (as `aisolate.publicEgress` renders it) when `egress` is
  empty. With `egress={cidr: 10.20.0.0/16, port: 443}` it has that peer on 443 alone, and no rule to `0.0.0.0/0` that
  the default render lacks. With `credentialsEgress={cidr: 169.254.170.23/32, port: 80}`, a rule to that peer on 80.
- `serviceAccountAnnotations` reach the ServiceAccount `backend` with `aws-kms`, and with `secret` they do not.
- `credentialsSecret=mine` gives the backend, and no other pod, `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY` from
  `mine`.
- These renders fail, each naming its parameter: `provider=hsm`; `aws-kms` without `keyId`; `keyId=alias/aisolate`;
  an `egress` without a `port`.
- The headless render does not change with `aws-kms`.

- [ ] **Step 2: Run them to see them fail**

Run: `tests/chart/test.sh`
Expected: FAIL at the first new invariant.

- [ ] **Step 3: Implement**

The backend's env always names the provider. With `aws-kms` it names the key ARN, and the Region and the endpoint when
set, and the two static keys when `credentialsSecret` is set; with `secret` it names `AISOLATE_AUDIT_KEY` as today. The
`audit-key` Secret and its checksum are rendered with `secret` alone. The NetworkPolicy's rules for KMS and for the
credentials follow the trace store's: `aisolate.peer` checks each peer, `aisolate.policyPeer` renders it. The key ARN
is checked with the backend's pattern (Task 1). `values.schema.json`: an `enum` for the provider. The README: the
paragraph on the generated Secrets says `audit-key` is generated with `secret` alone, and a paragraph on `aws-kms`
links the AIsolate install guide's section and says that the controller's Role reads every Secret of the namespace,
`credentialsSecret` included. `Chart.yaml`: the next `version`.

- [ ] **Step 4: Regenerate and run the checks**

Run: `README_GENERATOR_BIN=<your build of readme-generator-for-helm> tests/chart/regenerate.sh` and read the goldens'
diff: one variable more on the backend in `full.yaml`, nothing in `headless.yaml`. If the parameter table or the schema
gains rows beyond this task's, write this task's by hand, as plan A did. Then
`README_GENERATOR_BIN=… tests/chart/test.sh`.
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -s -m "feat: the aws-kms key service: its settings, its egress, its credentials"
```

### Task 6: The version, the suites and the merge requests *(mechanical: Sonnet 5.5)*

**After:** Task 1, Task 2, Task 3, Task 4, Task 5

**Files:**
- Modify: `gradle.properties` (`version=`, the next after `main`'s)

- [ ] **Step 1: Rebase on `origin/main`** if it moved (plans C and D touch `application.properties`,
  `docs/security.md` and `docs/configuration.md`), and bump the version to the next after `main`'s:
  `git commit -s -m "chore: bump the version to <version>"`.

- [ ] **Step 2: Run the suites**

Run: `./gradlew spotlessCheck check`
Expected: PASS. The web workspace and the Python modules are untouched, and no conformance case changed, so neither
`npm test` nor `./gradlew pythonTest` is needed.

- [ ] **Step 3: Open the two merge requests**, this repository's first, then the chart's, which names it. Each names
  the guarantee it touches. Look at the open merge requests of each repository before pushing: one pipeline runs at a
  time.

- [ ] **Step 4: Merge only when asked**: this repository's first, then the chart's, so that a chart rendering
  `aws-kms` never reaches a backend that refuses it.
