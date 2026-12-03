package com.reportix.aisolate.backend.infrastructure.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;

class SecretKeyServiceTest extends KeyServiceContractTest {

  // the bytes 00 to 1f
  private static final String MASTER = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";
  // the bytes 01 to 20
  private static final String OTHER = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=";

  private final KeyService onMaster = new SecretKeyService(MASTER, false);
  private final KeyService onOther = new SecretKeyService(OTHER, false);
  // as a backend outside a cluster starts when the variable is not set
  private final KeyService withoutAMasterKey = new SecretKeyService("", false);

  @Override
  protected KeyService service() {
    return onMaster;
  }

  @Override
  protected KeyService serviceOnAnotherMasterKey() {
    return onOther;
  }

  @Override
  protected KeyService serviceWithoutAMasterKey() {
    return withoutAMasterKey;
  }

  @Test
  void givenAKeyWrappedByTheFirstRelease_whenUnwrapped_thenItStillOpens() {
    // Arrange: computed outside this code base, with the nonce 000102030405060708090a0b
    byte[] wrapped =
        HexFormat.of()
            .parseHex(
                "000102030405060708090a0b"
                    + "e7a374b8614064bc25e83d201d44d6c23367358744cee9cb80de5f3ea1d4be0d"
                    + "5257b23b305d5073bcf632c05e264b10");

    // Act
    byte[] key =
        new SecretKeyService(MASTER, false).unwrap(SUBJECT, KeyPurpose.MEMORY, wrapped, "630dcd29");

    // Assert
    assertThat(HexFormat.of().formatHex(key))
        .isEqualTo("a0a1a2a3a4a5a6a7a8a9aaabacadaeafb0b1b2b3b4b5b6b7b8b9babbbcbdbebf");
  }

  @Test
  void givenTheSecretProvider_whenAsked_thenItsNameAndReference() {
    // Arrange
    KeyService service = service();
    KeyService another = serviceOnAnotherMasterKey();

    // Act
    String provider = service.provider();
    String masterRef = service.createDataKey(SUBJECT, KeyPurpose.MEMORY).masterKeyRef();
    String otherRef = another.createDataKey(SUBJECT, KeyPurpose.MEMORY).masterKeyRef();

    // Assert
    assertThat(provider).isEqualTo("secret");
    assertThat(masterRef).isEqualTo("630dcd29");
    assertThat(otherRef).isEqualTo("ae216c2e");
  }

  @Test
  void givenADataKey_whenWrapped_thenNonceCiphertextAndTag() {
    // Arrange
    KeyService service = service();

    // Act
    CreatedKey created = service.createDataKey(SUBJECT, KeyPurpose.MEMORY);

    // Assert: a 12-byte nonce, the key's 32 bytes and a 16-byte tag
    assertThat(created.wrappedKey()).hasSize(12 + 32 + 16);
  }

  @Test
  void givenOneMasterKey_whenManyKeysAreWrapped_thenNoNonceRepeats() {
    // Arrange: a nonce used twice under one master key gives away the XOR of two keys and lets tags
    // be forged, and the JDK does not refuse it: its guard is per Cipher, and each wrap makes one
    KeyService service = service();

    // Act
    Set<String> nonces =
        Stream.generate(() -> service.createDataKey(SUBJECT, KeyPurpose.MEMORY))
            .limit(64)
            .map(created -> HexFormat.of().formatHex(created.wrappedKey(), 0, 12))
            .collect(Collectors.toSet());

    // Assert
    assertThat(nonces).hasSize(64);
  }

  @ParameterizedTest
  @MethodSource("malformedMasterKeys")
  void givenAMasterKeyThatIsNot32BytesInBase64_whenConstructed_thenRefused(String masterKey) {
    // Arrange: no cluster, so nothing but the key's form can refuse
    boolean required = false;

    // Act
    var constructed = assertThatThrownBy(() -> new SecretKeyService(masterKey, required));

    // Assert: no cause either, the decoder's own message names a character of the value
    constructed
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_AUDIT_KEY")
        .hasMessageNotContaining(masterKey)
        .hasNoCause();
  }

  static Stream<String> malformedMasterKeys() {
    return Stream.of(
        // a passphrase, as the credentials key is written
        "test-credentials-key-of-at-least-32-chars",
        Base64.getEncoder().encodeToString(new byte[31]),
        Base64.getEncoder().encodeToString(new byte[33]),
        "not base64 !");
  }

  @Test
  void givenAMasterKeyWithATrailingNewline_whenConstructed_thenAccepted() {
    // Arrange: a key read from a file comes with one
    String masterKey = MASTER + "\n";

    // Act
    CreatedKey created =
        new SecretKeyService(masterKey, false).createDataKey(SUBJECT, KeyPurpose.MEMORY);

    // Assert
    assertThat(created.masterKeyRef()).isEqualTo("630dcd29");
  }

  @Test
  void givenAMasterKeyWhoseBase64HoldsASlash_whenConstructed_thenAccepted() {
    // Arrange: bytes ff are written with /, which the standard alphabet has and the URL-safe lacks
    byte[] allOnes = new byte[32];
    Arrays.fill(allOnes, (byte) 0xff);
    String masterKey = Base64.getEncoder().encodeToString(allOnes);

    // Act
    KeyService service = new SecretKeyService(masterKey, false);
    CreatedKey created = service.createDataKey(SUBJECT, KeyPurpose.MEMORY);
    byte[] key =
        service.unwrap(SUBJECT, KeyPurpose.MEMORY, created.wrappedKey(), created.masterKeyRef());

    // Assert
    assertThat(masterKey).contains("/");
    assertThat(key).hasSize(32);
  }

  @ParameterizedTest
  @NullAndEmptySource
  void givenAClusterAndNoMasterKey_whenConstructed_thenRefused(String noMasterKey) {
    // Arrange
    boolean required = true;

    // Act
    var constructed = assertThatThrownBy(() -> new SecretKeyService(noMasterKey, required));

    // Assert
    constructed
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_AUDIT_KEY");
  }

  @Test
  void givenNoClusterAndNoMasterKey_whenAKeyIsAsked_thenUnavailable() {
    // Arrange
    KeyService service = new SecretKeyService("", false);

    // Act: the unwrap with the reference of a key that exists, which must not even be compared
    var pairCreated =
        assertThatThrownBy(() -> service.createKeyPair(SUBJECT, KeyPurpose.AUDIT_TEXT));
    var dataKeyCreated =
        assertThatThrownBy(() -> service.createDataKey(SUBJECT, KeyPurpose.MEMORY));
    var unwrapped =
        assertThatThrownBy(() ->
            service.unwrap(
                SUBJECT, KeyPurpose.MEMORY, dataKey.wrappedKey(), dataKey.masterKeyRef()));

    // Assert
    pairCreated.isInstanceOf(KeyServiceUnavailableException.class);
    dataKeyCreated.isInstanceOf(KeyServiceUnavailableException.class);
    unwrapped.isInstanceOf(KeyServiceUnavailableException.class);
  }

  @ParameterizedTest
  @MethodSource("subjectsNoKeyIsFor")
  void givenNoMasterKey_whenAKeyIsAskedForASubjectNoKeyIsFor_thenTheSubjectIsRefused(
      String subject) {
    // Arrange: the subject is judged before the master key, so a caller's fault never reads as the
    // key service's
    KeyService service = new SecretKeyService("", false);

    // Act
    var pairCreated =
        assertThatThrownBy(() -> service.createKeyPair(subject, KeyPurpose.AUDIT_TEXT));
    var dataKeyCreated =
        assertThatThrownBy(() -> service.createDataKey(subject, KeyPurpose.MEMORY));
    var unwrapped =
        assertThatThrownBy(() ->
            service.unwrap(
                subject, KeyPurpose.MEMORY, dataKey.wrappedKey(), dataKey.masterKeyRef()));

    // Assert
    pairCreated.isInstanceOf(IllegalArgumentException.class);
    dataKeyCreated.isInstanceOf(IllegalArgumentException.class);
    unwrapped.isInstanceOf(IllegalArgumentException.class);
  }

  /** Named: a test report writes a lone surrogate as {@code ?}, which reads as another subject. */
  static Stream<Arguments> subjectsNoKeyIsFor() {
    return Stream.of(
        arguments(named("a blank subject", "  ")),
        arguments(named("a subject that is not well-formed", "a\uD800")),
        arguments(named("a subject that holds U+0000", "a\u0000b")),
        arguments(named("a subject of 1,025 bytes", "s".repeat(1025))));
  }
}
