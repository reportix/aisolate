package com.reportix.aisolate.backend.infrastructure.keys;

import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException.Reason;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.KmsClientBuilder;
import software.amazon.awssdk.services.kms.model.DataKeyPairSpec;
import software.amazon.awssdk.services.kms.model.DataKeySpec;
import software.amazon.awssdk.services.kms.model.DecryptRequest;
import software.amazon.awssdk.services.kms.model.DecryptResponse;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyPairWithoutPlaintextRequest;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyPairWithoutPlaintextResponse;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyWithoutPlaintextRequest;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyWithoutPlaintextResponse;
import software.amazon.awssdk.services.kms.model.IncorrectKeyException;
import software.amazon.awssdk.services.kms.model.InvalidCiphertextException;
import software.amazon.awssdk.services.kms.model.KmsException;

/**
 * The {@code aws-kms} provider: AWS KMS makes each key under the install's KMS key and opens it
 * again, and the backend never holds the KMS key. The subject and the purpose are the encryption
 * context, so a wrapped key copied onto another person's row, or onto another purpose's, does not
 * open, and a key policy or a grant can name them.
 *
 * <p>A refusal that says nothing about the wrapped key, whether KMS cannot be reached, throttles,
 * or does not let the backend's role use the key yet, is {@link KeyServiceUnavailableException}:
 * read as damage, it would mark the person's lines unreadable for good.
 */
public final class AwsKmsKeyService implements KeyService, AutoCloseable {

  /** This provider's name, as the settings choose it and as {@link #provider()} answers it. */
  public static final String PROVIDER = "aws-kms";

  /**
   * The encryption context's names, as a key policy's conditions and a grant's constraint name
   * them.
   */
  public static final String SUBJECT_CONTEXT = "aisolate:subject";

  public static final String PURPOSE_CONTEXT = "aisolate:purpose";

  private static final String VARIABLE = "AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID";
  // the first group is the Region
  private static final Pattern KEY_ARN =
      Pattern.compile("^arn:aws[a-z-]*:kms:([a-z0-9-]+):[0-9]{12}:key/[A-Za-z0-9-]+$");
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
  private static final Duration ATTEMPT_TIMEOUT = Duration.ofSeconds(6);
  // an airlock pod waits 10 s for a key: the backend answers 503 before it gives up
  private static final Duration CALL_TIMEOUT = Duration.ofSeconds(9);
  // a backstop: the first line break is what keeps an echoed canonical request out. 400 keeps an
  // AccessDeniedException whole, with its "because no ... policy allows" clause after two ARNs
  private static final int MOST_OF_AWS_MESSAGE = 400;

  private final KmsClient kms;
  private final String keyArn;

  /**
   * @param kms the client; closed with this service
   * @param keyArn the KMS key's ARN; blank: no key, every operation is
   *     KeyServiceUnavailableException
   * @throws IllegalStateException for a value that is not a key ARN: names
   *     AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID and the form, never the value
   */
  public AwsKmsKeyService(KmsClient kms, String keyArn) {
    this.kms = kms;
    if (keyArn == null || keyArn.isBlank()) {
      this.keyArn = null;
      return;
    }
    regionOf(keyArn);
    this.keyArn = keyArn;
  }

  /** The Region in a key ARN; the constructor's IllegalStateException for anything else. */
  public static String regionOf(String keyArn) {
    Matcher matcher = KEY_ARN.matcher(keyArn == null ? "" : keyArn);
    if (!matcher.matches()) {
      // without the value: a mistaken setting may hold anything, a credential too
      throw new IllegalStateException(
          VARIABLE
              + " must be a key ARN, arn:<partition>:kms:<region>:<account>:key/<key id>, and not"
              + " an alias, an alias ARN or a bare key id: a stored key names the KMS key that"
              + " wrapped it, and an alias can be moved to another (the value it holds is not"
              + " shown)");
    }
    return matcher.group(1);
  }

  /**
   * The client every aws-kms service uses: the Apache client, 2 s to connect, 6 s an attempt, 9 s a
   * call.
   *
   * @param endpoint null for the Region's
   */
  // Apache 4, which the SDK deprecates for Apache 5: the client this module declares itself, the
  // one the airlock uses for its Bedrock client; the SDK's own default, Apache 5, is excluded here
  @SuppressWarnings("deprecation")
  public static KmsClient client(Region region, URI endpoint, AwsCredentialsProvider credentials) {
    KmsClientBuilder builder =
        KmsClient.builder()
            // a builder, not a client: the KmsClient owns it and closes it with itself
            .httpClientBuilder(ApacheHttpClient.builder().connectionTimeout(CONNECT_TIMEOUT))
            .overrideConfiguration(config ->
                config
                    .apiCallTimeout(CALL_TIMEOUT)
                    .apiCallAttemptTimeout(ATTEMPT_TIMEOUT)
                    // three attempts within the call's 9 s; unset, the SDK takes its legacy mode,
                    // four attempts, unless the environment names another
                    .retryStrategy(RetryMode.STANDARD))
            .region(region)
            .credentialsProvider(credentials);
    if (endpoint != null) {
      builder.endpointOverride(endpoint);
    }
    return builder.build();
  }

  /** For the configuration's tests. */
  KmsClient kms() {
    return kms;
  }

  @Override
  public String provider() {
    return PROVIDER;
  }

  @Override
  public String masterKeyRef() {
    requireKey();
    return keyArn;
  }

  @Override
  public CreatedKey createKeyPair(String subject, KeyPurpose purpose) {
    Map<String, String> context = context(subject, purpose);
    requireKind(purpose, KeyPurpose.Kind.KEY_PAIR);
    requireKey();
    String operation = "GenerateDataKeyPairWithoutPlaintext";
    GenerateDataKeyPairWithoutPlaintextResponse answer;
    try {
      answer =
          kms.generateDataKeyPairWithoutPlaintext(
              GenerateDataKeyPairWithoutPlaintextRequest.builder()
                  .keyId(keyArn)
                  .keyPairSpec(DataKeyPairSpec.RSA_3072)
                  .encryptionContext(context)
                  .build());
    } catch (SdkException refused) {
      throw unavailable(operation, refused);
    }
    requireAnsweredForTheKey(operation, answer.keyId());
    return new CreatedKey(
        answer.publicKey().asByteArray(), answer.privateKeyCiphertextBlob().asByteArray(), keyArn);
  }

  @Override
  public CreatedKey createDataKey(String subject, KeyPurpose purpose) {
    Map<String, String> context = context(subject, purpose);
    requireKind(purpose, KeyPurpose.Kind.DATA_KEY);
    requireKey();
    String operation = "GenerateDataKeyWithoutPlaintext";
    GenerateDataKeyWithoutPlaintextResponse answer;
    try {
      answer =
          kms.generateDataKeyWithoutPlaintext(
              GenerateDataKeyWithoutPlaintextRequest.builder()
                  .keyId(keyArn)
                  .keySpec(DataKeySpec.AES_256)
                  .encryptionContext(context)
                  .build());
    } catch (SdkException refused) {
      throw unavailable(operation, refused);
    }
    requireAnsweredForTheKey(operation, answer.keyId());
    return new CreatedKey(new byte[0], answer.ciphertextBlob().asByteArray(), keyArn);
  }

  @Override
  public byte[] unwrap(String subject, KeyPurpose purpose, byte[] wrappedKey, String masterKeyRef) {
    Map<String, String> context = context(subject, purpose);
    requireKey();
    // before any call: KMS refuses a blob of another key too, but as IncorrectKeyException, which
    // reads as damage
    if (!keyArn.equals(masterKeyRef)) {
      throw new KeyUnreadableException(Reason.KEY_CHANGED, null);
    }
    if (wrappedKey == null || wrappedKey.length == 0) {
      throw new KeyUnreadableException(Reason.DAMAGED, null);
    }
    DecryptResponse answer;
    try {
      answer =
          kms.decrypt(
              DecryptRequest.builder()
                  .keyId(keyArn)
                  .ciphertextBlob(SdkBytes.fromByteArray(wrappedKey))
                  .encryptionContext(context)
                  .build());
    } catch (InvalidCiphertextException | IncorrectKeyException damaged) {
      // the blob, or its context, is not what KMS sealed: asking again will not change that
      throw new KeyUnreadableException(Reason.DAMAGED, damaged);
    } catch (SdkException refused) {
      throw unavailable("Decrypt", refused);
    }
    // the SDK's own array, not a copy: the caller zeroes the one array this method can reach
    return answer.plaintext().asByteArrayUnsafe();
  }

  @Override
  public void close() {
    kms.close();
  }

  /**
   * What a refusal of KMS, or a failure to reach it, says: the operation, AWS's error code, the
   * first line of AWS's message and the request id, or the SDK's reason, which names the source of
   * credentials that failed. Not the request: its encryption context holds the subject.
   */
  private static KeyServiceUnavailableException unavailable(String operation, SdkException e) {
    if (e instanceof KmsException refused) {
      AwsErrorDetails details = refused.awsErrorDetails();
      // the SDK sets the details on every refusal it reads; one built without them names its class
      String code =
          details == null || details.errorCode() == null
              ? refused.getClass().getSimpleName()
              : details.errorCode();
      StringBuilder message =
          new StringBuilder("AWS KMS refused ").append(operation).append(": ").append(code);
      String said = firstLine(details == null ? refused.getMessage() : details.errorMessage());
      if (!said.isBlank()) {
        message.append(" (").append(said).append(')');
      }
      if (refused.requestId() != null && !refused.requestId().isBlank()) {
        message.append(" [request ").append(refused.requestId()).append(']');
      }
      // no cause: its message is AWS's whole text, and an AWS service refusing a signature may
      // answer with the canonical request, whose signed headers hold the session token
      return new KeyServiceUnavailableException(message.toString(), null);
    }
    return new KeyServiceUnavailableException(
        "AWS KMS cannot be reached for " + operation + ": " + e.getMessage(), e);
  }

  /**
   * AWS's message up to its first line break, and at most {@value #MOST_OF_AWS_MESSAGE} characters
   * of that: what a refusal names lies there, and a canonical request, when AWS echoes one, after
   * it.
   */
  private static String firstLine(String said) {
    String first = said == null ? "" : said.lines().findFirst().orElse("");
    return first.length() > MOST_OF_AWS_MESSAGE ? first.substring(0, MOST_OF_AWS_MESSAGE) : first;
  }

  /**
   * What binds a wrapped key to its subject and its purpose. The subject is judged here, where it
   * is bound, before any call.
   */
  private static Map<String, String> context(String subject, KeyPurpose purpose) {
    KeySubject.require(subject);
    return Map.of(SUBJECT_CONTEXT, subject, PURPOSE_CONTEXT, purpose.wire());
  }

  /** Stored, a key made under another KMS key would carry a reference that does not name it. */
  private void requireAnsweredForTheKey(String operation, String answeredKeyId) {
    if (!keyArn.equals(answeredKeyId)) {
      throw new KeyServiceUnavailableException(
          "AWS KMS answered " + operation + " for another key than " + VARIABLE + " names", null);
    }
  }

  private static void requireKind(KeyPurpose purpose, KeyPurpose.Kind kind) {
    if (purpose.kind() != kind) {
      throw new IllegalArgumentException(
          "the purpose " + purpose.wire() + " takes a " + purpose.kind() + ", not a " + kind);
    }
  }

  private void requireKey() {
    if (keyArn == null) {
      throw new KeyServiceUnavailableException(
          VARIABLE + " is not set: no person's key can be made or opened", null);
    }
  }
}
