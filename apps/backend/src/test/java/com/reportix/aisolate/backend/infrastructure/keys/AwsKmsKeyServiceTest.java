package com.reportix.aisolate.backend.infrastructure.keys;

import static com.reportix.aisolate.backend.infrastructure.keys.AwsKmsKeyService.PURPOSE_CONTEXT;
import static com.reportix.aisolate.backend.infrastructure.keys.AwsKmsKeyService.SUBJECT_CONTEXT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException.Reason;
import com.reportix.aisolate.backend.support.FakeKms;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.api.RetryStrategy;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.KmsServiceClientConfiguration;
import software.amazon.awssdk.services.kms.model.DataKeyPairSpec;
import software.amazon.awssdk.services.kms.model.DataKeySpec;
import software.amazon.awssdk.services.kms.model.DecryptRequest;
import software.amazon.awssdk.services.kms.model.DecryptResponse;
import software.amazon.awssdk.services.kms.model.DependencyTimeoutException;
import software.amazon.awssdk.services.kms.model.DisabledException;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyPairWithoutPlaintextRequest;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyPairWithoutPlaintextResponse;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyWithoutPlaintextRequest;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyWithoutPlaintextResponse;
import software.amazon.awssdk.services.kms.model.IncorrectKeyException;
import software.amazon.awssdk.services.kms.model.InvalidCiphertextException;
import software.amazon.awssdk.services.kms.model.InvalidKeyUsageException;
import software.amazon.awssdk.services.kms.model.KeyUnavailableException;
import software.amazon.awssdk.services.kms.model.KmsException;
import software.amazon.awssdk.services.kms.model.KmsInternalException;
import software.amazon.awssdk.services.kms.model.KmsInvalidStateException;
import software.amazon.awssdk.services.kms.model.NotFoundException;

/**
 * Which calls the aws-kms provider makes, with which key and context, and what it makes of KMS's
 * answers and refusals. What it keeps as every provider does runs against an emulator, in the
 * contract test.
 */
class AwsKmsKeyServiceTest {

  private static final String ARN =
      "arn:aws:kms:eu-west-2:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab";
  // what a row wrapped before the install moved to another key names
  private static final String ANOTHER_ARN =
      "arn:aws:kms:eu-west-2:111122223333:key/0987dcba-09ba-dc65-fe65-0987654321ba";
  private static final String SUBJECT = "f3b0c442-98fc-4c1c-8b79-1d6f2a5e9c10";
  private static final byte[] WRAPPED = {7, 8, 9};

  private final FakeKms kms = new FakeKms();
  private final AwsKmsKeyService service = new AwsKmsKeyService(kms, ARN);

  @Test
  void givenAKeyPairIsMade_whenKmsIsAsked_thenTheKeyTheSpecAndTheContext() {
    // Arrange
    byte[] publicKey = {1, 2, 3};
    byte[] wrapped = {4, 5, 6};
    kms.answers(
        GenerateDataKeyPairWithoutPlaintextResponse.builder()
            .keyId(ARN)
            .keyPairSpec(DataKeyPairSpec.RSA_3072)
            .publicKey(SdkBytes.fromByteArray(publicKey))
            .privateKeyCiphertextBlob(SdkBytes.fromByteArray(wrapped))
            .build());

    // Act
    CreatedKey created = service.createKeyPair(SUBJECT, KeyPurpose.AUDIT_TEXT);

    // Assert
    assertThat(kms.requests())
        .singleElement()
        .isInstanceOfSatisfying(
            GenerateDataKeyPairWithoutPlaintextRequest.class,
            request -> {
              assertThat(request.keyId()).isEqualTo(ARN);
              assertThat(request.keyPairSpec()).isEqualTo(DataKeyPairSpec.RSA_3072);
              assertThat(request.encryptionContext()).isEqualTo(context("audit-text"));
            });
    assertThat(created.publicKey()).isEqualTo(publicKey);
    assertThat(created.wrappedKey()).isEqualTo(wrapped);
    assertThat(created.masterKeyRef()).isEqualTo(ARN);
  }

  @Test
  void givenADataKeyIsMade_whenKmsIsAsked_thenTheKeyTheSpecAndTheContext() {
    // Arrange
    byte[] wrapped = {4, 5, 6};
    kms.answers(
        GenerateDataKeyWithoutPlaintextResponse.builder()
            .keyId(ARN)
            .ciphertextBlob(SdkBytes.fromByteArray(wrapped))
            .build());

    // Act
    CreatedKey created = service.createDataKey(SUBJECT, KeyPurpose.MEMORY);

    // Assert
    assertThat(kms.requests())
        .singleElement()
        .isInstanceOfSatisfying(
            GenerateDataKeyWithoutPlaintextRequest.class,
            request -> {
              assertThat(request.keyId()).isEqualTo(ARN);
              assertThat(request.keySpec()).isEqualTo(DataKeySpec.AES_256);
              assertThat(request.encryptionContext()).isEqualTo(context("memory"));
            });
    assertThat(created.publicKey()).isEmpty();
    assertThat(created.wrappedKey()).isEqualTo(wrapped);
    assertThat(created.masterKeyRef()).isEqualTo(ARN);
  }

  @ParameterizedTest
  @CsvSource({"AUDIT_TEXT, audit-text", "MEMORY, memory"})
  void givenAWrappedKey_whenUnwrapped_thenDecryptWithTheKeyAndTheContext(
      KeyPurpose purpose, String wire) {
    // Arrange
    byte[] plain = {10, 11, 12};
    kms.answers(
        DecryptResponse.builder().keyId(ARN).plaintext(SdkBytes.fromByteArray(plain)).build());

    // Act
    byte[] key = service.unwrap(SUBJECT, purpose, WRAPPED, ARN);

    // Assert
    assertThat(kms.requests())
        .singleElement()
        .isInstanceOfSatisfying(
            DecryptRequest.class,
            request -> {
              assertThat(request.keyId()).isEqualTo(ARN);
              assertThat(request.ciphertextBlob().asByteArray()).isEqualTo(WRAPPED);
              assertThat(request.encryptionContext()).isEqualTo(context(wire));
            });
    assertThat(key).isEqualTo(plain);
  }

  @Test
  void givenARowOfAnotherKey_whenUnwrapped_thenKeyChangedWithoutACall() {
    // Arrange: KMS would refuse it too, but as IncorrectKeyException, which reads as damage
    String rowsKey = ANOTHER_ARN;

    // Act
    var unwrapped =
        assertThatThrownBy(() -> service.unwrap(SUBJECT, KeyPurpose.MEMORY, WRAPPED, rowsKey));

    // Assert
    unwrapped.isInstanceOfSatisfying(
        KeyUnreadableException.class,
        refusal -> assertThat(refusal.reason()).isEqualTo(Reason.KEY_CHANGED));
    assertThat(kms.requests()).isEmpty();
  }

  @ParameterizedTest
  @NullAndEmptySource
  void givenNoWrappedBytes_whenUnwrapped_thenDamagedWithoutACall(byte[] noBytes) {
    // Arrange
    KeyPurpose purpose = KeyPurpose.MEMORY;

    // Act
    var unwrapped = assertThatThrownBy(() -> service.unwrap(SUBJECT, purpose, noBytes, ARN));

    // Assert
    unwrapped.isInstanceOfSatisfying(
        KeyUnreadableException.class,
        refusal -> assertThat(refusal.reason()).isEqualTo(Reason.DAMAGED));
    assertThat(kms.requests()).isEmpty();
  }

  @ParameterizedTest
  @MethodSource("decryptRefusals")
  void givenKmsRefusesADecrypt_whenUnwrapped_thenTheRefusalIsMapped(
      RuntimeException refusal, Mapped mapped) {
    // Arrange
    kms.refusesDecrypts(refusal);

    // Act
    Throwable thrown =
        catchThrowable(() -> service.unwrap(SUBJECT, KeyPurpose.AUDIT_TEXT, WRAPPED, ARN));

    // Assert
    mapped.check(thrown, refusal);
  }

  /**
   * Only a blob KMS cannot open, for this context or this key, is the wrapped key's fault; every
   * other refusal says nothing about it, and read as damage it would mark a person's lines
   * unreadable for good.
   */
  static Stream<Arguments> decryptRefusals() {
    return Stream.of(
        arguments(
            refused(InvalidCiphertextException.builder(), "InvalidCiphertextException"),
            Mapped.DAMAGED),
        arguments(
            refused(IncorrectKeyException.builder(), "IncorrectKeyException"), Mapped.DAMAGED),
        // what a key policy or a grant not yet in effect answers
        arguments(refused(KmsException.builder(), "AccessDeniedException"), Mapped.REFUSED),
        arguments(refused(KmsException.builder(), "ThrottlingException"), Mapped.REFUSED),
        arguments(refused(NotFoundException.builder(), "NotFoundException"), Mapped.REFUSED),
        arguments(refused(DisabledException.builder(), "DisabledException"), Mapped.REFUSED),
        arguments(
            refused(KmsInvalidStateException.builder(), "KMSInvalidStateException"),
            Mapped.REFUSED),
        arguments(
            refused(KeyUnavailableException.builder(), "KeyUnavailableException"), Mapped.REFUSED),
        arguments(
            refused(DependencyTimeoutException.builder(), "DependencyTimeoutException"),
            Mapped.REFUSED),
        arguments(refused(KmsInternalException.builder(), "KMSInternalException"), Mapped.REFUSED),
        arguments(
            refused(InvalidKeyUsageException.builder(), "InvalidKeyUsageException"),
            Mapped.REFUSED),
        arguments(noCredentials(), Mapped.UNREACHABLE));
  }

  /** What a refusal of KMS becomes. */
  enum Mapped {
    /** The wrapped key's fault, with KMS's refusal as the cause, as plan A's damage has its own. */
    DAMAGED {
      @Override
      void check(Throwable thrown, Throwable refusal) {
        assertThat(thrown)
            .isInstanceOfSatisfying(
                KeyUnreadableException.class,
                unreadable -> assertThat(unreadable.reason()).isEqualTo(Reason.DAMAGED));
        assertThat(thrown.getCause()).isSameAs(refusal);
      }
    },
    /** Refused by an AWS service: no cause, whose message would be AWS's whole text. */
    REFUSED {
      @Override
      void check(Throwable thrown, Throwable refusal) {
        assertThat(thrown).isInstanceOf(KeyServiceUnavailableException.class).hasNoCause();
      }
    },
    /** Not reached: the SDK's own failure is the cause, and says which step failed. */
    UNREACHABLE {
      @Override
      void check(Throwable thrown, Throwable refusal) {
        assertThat(thrown).isInstanceOf(KeyServiceUnavailableException.class);
        assertThat(thrown.getCause()).isSameAs(refusal);
      }
    };

    abstract void check(Throwable thrown, Throwable refusal);
  }

  @ParameterizedTest
  @MethodSource("creationRefusals")
  void givenKmsRefusesACreation_whenAKeyIsMade_thenUnavailable(
      KeyPurpose purpose, RuntimeException refusal, Mapped mapped) {
    // Arrange
    switch (purpose.kind()) {
      case KEY_PAIR -> kms.refusesKeyPairs(refusal);
      case DATA_KEY -> kms.refusesDataKeys(refusal);
    }

    // Act
    Throwable thrown = catchThrowable(() -> create(purpose));

    // Assert: either way unavailable
    mapped.check(thrown, refusal);
    assertThat(kms.requests()).hasSize(1);
  }

  static Stream<Arguments> creationRefusals() {
    return Stream.of(KeyPurpose.values())
        .flatMap(purpose ->
            Stream.of(
                arguments(
                    purpose,
                    refused(KmsException.builder(), "AccessDeniedException"),
                    Mapped.REFUSED),
                // RSA_3072 pairs are a few a second per account and Region
                arguments(
                    purpose,
                    refused(KmsException.builder(), "ThrottlingException"),
                    Mapped.REFUSED),
                arguments(
                    purpose,
                    refused(DisabledException.builder(), "DisabledException"),
                    Mapped.REFUSED),
                arguments(
                    purpose,
                    refused(KmsInvalidStateException.builder(), "KMSInvalidStateException"),
                    Mapped.REFUSED),
                arguments(purpose, noNetwork(), Mapped.UNREACHABLE)));
  }

  @Test
  void givenARefusal_whenItsMessageIsRead_thenTheOperationAndTheCodeAndNotTheSubject() {
    // Arrange: as KMS words a refusal of the backend's role
    String said =
        "User: arn:aws:sts::111122223333:assumed-role/aisolate-backend/session is not authorized"
            + " to perform: kms:Decrypt on resource: "
            + ARN
            + " because no resource-based policy allows the kms:Decrypt action";
    kms.refusesDecrypts(
        KmsException.builder()
            .awsErrorDetails(
                AwsErrorDetails.builder()
                    .errorCode("AccessDeniedException")
                    .errorMessage(said)
                    .build())
            .statusCode(400)
            .requestId("0a1b2c3d-4e5f-6a7b-8c9d-0e1f2a3b4c5d")
            .build());

    // Act
    Throwable thrown =
        catchThrowable(() -> service.unwrap(SUBJECT, KeyPurpose.AUDIT_TEXT, WRAPPED, ARN));

    // Assert: AWS's message whole, whose last clause says which policy is missing, and the request
    // id, which finds the call in CloudTrail
    assertThat(thrown)
        .isInstanceOf(KeyServiceUnavailableException.class)
        .hasMessage(
            "AWS KMS refused Decrypt: AccessDeniedException ("
                + said
                + ") [request 0a1b2c3d-4e5f-6a7b-8c9d-0e1f2a3b4c5d]")
        .hasMessageNotContaining(SUBJECT);
  }

  @Test
  void givenARefusalOfTwoLines_whenItsMessageIsRead_thenItsFirstLineAloneAndNoCause() {
    // Arrange: an AWS service refusing a signature may answer with the canonical request, whose
    // signed headers hold the session token
    String first = "The request signature we calculated does not match the signature you provided.";
    kms.refusesDecrypts(
        refusal(
            "InvalidSignatureException",
            first
                + "\n"
                + "The canonical request should have been 'POST / host:kms.eu-west-2.amazonaws.com"
                + " x-amz-security-token:FwoGZXIvYXdzEXAMPLETOKEN'"));

    // Act
    Throwable thrown =
        catchThrowable(() -> service.unwrap(SUBJECT, KeyPurpose.AUDIT_TEXT, WRAPPED, ARN));

    // Assert: no cause either, whose message is AWS's whole text
    assertThat(thrown)
        .isInstanceOf(KeyServiceUnavailableException.class)
        .hasMessageContaining("InvalidSignatureException")
        .hasMessageContaining(first)
        .hasMessageNotContaining("FwoGZXIvYXdzEXAMPLETOKEN")
        .hasNoCause();
  }

  @Test
  void givenARefusalOverFourHundredCharacters_whenItsMessageIsRead_thenItIsCut() {
    // Arrange
    String said = "x".repeat(400) + "beyond";
    kms.refusesDataKeys(refusal("AccessDeniedException", said));

    // Act
    Throwable thrown = catchThrowable(() -> service.createDataKey(SUBJECT, KeyPurpose.MEMORY));

    // Assert
    assertThat(thrown)
        .hasMessage(
            "AWS KMS refused GenerateDataKeyWithoutPlaintext: AccessDeniedException ("
                + "x".repeat(400)
                + ")");
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void givenARefusalWithoutAMessage_whenItsMessageIsRead_thenTheCodeAlone(String nothingSaid) {
    // Arrange
    kms.refusesDecrypts(refusal("AccessDeniedException", nothingSaid));

    // Act
    Throwable thrown =
        catchThrowable(() -> service.unwrap(SUBJECT, KeyPurpose.AUDIT_TEXT, WRAPPED, ARN));

    // Assert: no "(null)" and no empty parenthesis
    assertThat(thrown).hasMessage("AWS KMS refused Decrypt: AccessDeniedException");
  }

  @Test
  void givenKmsCannotBeReached_whenTheMessageIsRead_thenTheOperationAndTheSdksReason() {
    // Arrange: the SDK's reason is the one clue to which source of credentials failed
    kms.refusesDataKeys(
        SdkClientException.create(
            "Unable to load credentials from any of the providers in the chain"));

    // Act
    Throwable thrown = catchThrowable(() -> service.createDataKey(SUBJECT, KeyPurpose.MEMORY));

    // Assert
    assertThat(thrown)
        .isInstanceOf(KeyServiceUnavailableException.class)
        .hasMessage(
            "AWS KMS cannot be reached for GenerateDataKeyWithoutPlaintext:"
                + " Unable to load credentials from any of the providers in the chain");
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenKmsAnswersForAnotherKey_whenAKeyIsMade_thenUnavailable(KeyPurpose purpose) {
    // Arrange
    switch (purpose.kind()) {
      case KEY_PAIR ->
          kms.answers(
              GenerateDataKeyPairWithoutPlaintextResponse.builder()
                  .keyId(ANOTHER_ARN)
                  .keyPairSpec(DataKeyPairSpec.RSA_3072)
                  .publicKey(SdkBytes.fromByteArray(new byte[] {1, 2, 3}))
                  .privateKeyCiphertextBlob(SdkBytes.fromByteArray(WRAPPED))
                  .build());
      case DATA_KEY ->
          kms.answers(
              GenerateDataKeyWithoutPlaintextResponse.builder()
                  .keyId(ANOTHER_ARN)
                  .ciphertextBlob(SdkBytes.fromByteArray(WRAPPED))
                  .build());
    }

    // Act
    var created = assertThatThrownBy(() -> create(purpose));

    // Assert: stored, it would carry a reference that does not name the key that wrapped it
    created.isInstanceOf(KeyServiceUnavailableException.class);
  }

  @Test
  void givenAKeyArn_whenTheMasterKeyRefIsAsked_thenTheArnWithoutACall() {
    // Arrange: the reference is asked whenever a stored key is served, and at start
    KeyService asked = service;

    // Act
    String masterKeyRef = asked.masterKeyRef();

    // Assert
    assertThat(masterKeyRef).isEqualTo(ARN);
    assertThat(kms.requests()).isEmpty();
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = "  ")
  void givenNoKeyArn_whenAKeyIsAsked_thenUnavailableWithoutACall(String noKey) {
    // Arrange
    AwsKmsKeyService withoutAKey = new AwsKmsKeyService(kms, noKey);

    // Act
    var referenceAsked = assertThatThrownBy(withoutAKey::masterKeyRef);
    var pairCreated =
        assertThatThrownBy(() -> withoutAKey.createKeyPair(SUBJECT, KeyPurpose.AUDIT_TEXT));
    var dataKeyCreated =
        assertThatThrownBy(() -> withoutAKey.createDataKey(SUBJECT, KeyPurpose.MEMORY));
    var unwrapped =
        assertThatThrownBy(() -> withoutAKey.unwrap(SUBJECT, KeyPurpose.MEMORY, WRAPPED, ARN));

    // Assert
    referenceAsked.isInstanceOf(KeyServiceUnavailableException.class);
    pairCreated.isInstanceOf(KeyServiceUnavailableException.class);
    dataKeyCreated.isInstanceOf(KeyServiceUnavailableException.class);
    unwrapped.isInstanceOf(KeyServiceUnavailableException.class);
    assertThat(kms.requests()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "alias/aisolate",
        "arn:aws:kms:eu-west-2:111122223333:alias/aisolate",
        "1234abcd-12ab-34cd-56ef-1234567890ab",
        "arn:aws:kms:eu-west-2:111122223333:key/",
        "arn:aws:s3:::aisolate"
      })
  void givenAValueThatIsNotAKeyArn_whenConstructed_thenRefused(String value) {
    // Arrange: the value; an alias can be moved to another key, and a bare key id is an ARN only
    // once KMS is asked

    // Act
    var constructed = assertThatThrownBy(() -> new AwsKmsKeyService(kms, value));

    // Assert
    constructed
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID")
        .hasMessageNotContaining(value);
  }

  @ParameterizedTest
  @CsvSource({
    "arn:aws:kms:eu-west-2:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab, eu-west-2",
    "arn:aws-us-gov:kms:us-gov-west-1:111122223333:key/mrk-1234abcd12ab34cd56ef1234567890ab,"
        + " us-gov-west-1",
    "arn:aws-cn:kms:cn-north-1:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab, cn-north-1"
  })
  void givenAKeyArn_whenItsRegionIsRead_thenTheRegion(String keyArn, String region) {
    // Arrange: the key ARN; two in other partitions than aws, one of a multi-Region key

    // Act
    String read = AwsKmsKeyService.regionOf(keyArn);

    // Assert
    assertThat(read).isEqualTo(region);
  }

  @Test
  void givenTheClient_whenBuilt_thenACallEndsBeforeAPodGivesUp() {
    // Arrange: an airlock pod waits 10 s for a key, so the backend answers before
    URI endpoint = URI.create("http://127.0.0.1:9");

    // Act
    try (KmsClient client =
        AwsKmsKeyService.client(
            Region.EU_WEST_2, endpoint, AnonymousCredentialsProvider.create())) {
      KmsServiceClientConfiguration configuration = client.serviceClientConfiguration();

      // Assert: three attempts, the standard retry mode's, within the call's 9 s
      assertThat(configuration.region()).isEqualTo(Region.EU_WEST_2);
      assertThat(configuration.endpointOverride()).contains(endpoint);
      assertThat(configuration.overrideConfiguration().apiCallTimeout())
          .contains(Duration.ofSeconds(9));
      assertThat(configuration.overrideConfiguration().apiCallAttemptTimeout())
          .contains(Duration.ofSeconds(6));
      assertThat(
              configuration.overrideConfiguration().retryStrategy().map(RetryStrategy::maxAttempts))
          .contains(3);
    }
  }

  @Test
  void givenTheService_whenClosed_thenItsClientIsClosed() {
    // Arrange: the service, built on the fake

    // Act
    service.close();

    // Assert
    assertThat(kms.closed()).isTrue();
  }

  @Test
  void givenTheBackendsRuntime_whenWebIdentityIsUsed_thenStsIsThere() {
    // Arrange: the class the default credentials chain loads by name for web identity (IRSA)
    String factory =
        "software.amazon.awssdk.services.sts.internal.StsWebIdentityCredentialsProviderFactory";

    // Act
    var loaded = assertThatCode(() -> Class.forName(factory));

    // Assert
    loaded.doesNotThrowAnyException();
  }

  private CreatedKey create(KeyPurpose purpose) {
    return switch (purpose.kind()) {
      case KEY_PAIR -> service.createKeyPair(SUBJECT, purpose);
      case DATA_KEY -> service.createDataKey(SUBJECT, purpose);
    };
  }

  private static Map<String, String> context(String wire) {
    return Map.of(SUBJECT_CONTEXT, SUBJECT, PURPOSE_CONTEXT, wire);
  }

  /** As the SDK reads a refusal off the wire, named by AWS's error code in a test report. */
  private static Named<KmsException> refused(KmsException.Builder builder, String code) {
    KmsException refusal =
        (KmsException)
            builder
                .awsErrorDetails(
                    AwsErrorDetails.builder()
                        .errorCode(code)
                        .errorMessage("refused for the test")
                        .build())
                .statusCode(400)
                .build();
    return named(code, refusal);
  }

  /** A refusal AWS words as {@code said}, with no request id. */
  private static KmsException refusal(String code, String said) {
    return (KmsException)
        KmsException.builder()
            .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).errorMessage(said).build())
            .statusCode(400)
            .build();
  }

  private static Named<SdkClientException> noCredentials() {
    return named(
        "no credentials",
        SdkClientException.create(
            "Unable to load credentials from any of the providers in the chain"));
  }

  private static Named<SdkClientException> noNetwork() {
    return named(
        "no network",
        SdkClientException.create(
            "Unable to execute HTTP request: Connect to kms.eu-west-2.amazonaws.com:443 failed"));
  }
}
