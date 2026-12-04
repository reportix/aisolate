package com.reportix.aisolate.backend.infrastructure.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException.Reason;
import com.reportix.aisolate.backend.support.RsaPairs;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a key service keeps whatever wraps its keys: each provider's test extends this, so the same
 * tests run against every implementation.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class KeyServiceContractTest {

  static final String SUBJECT = "f3b0c442-98fc-4c1c-8b79-1d6f2a5e9c10";

  /** The implementation under test, on its first master key. */
  protected abstract KeyService service();

  /** The same implementation on another master key. */
  protected abstract KeyService serviceOnAnotherMasterKey();

  /** The same implementation with no master key: it makes and opens nothing. */
  protected abstract KeyService serviceWithoutAMasterKey();

  /**
   * The first byte of a wrapped key this implementation authenticates: 0, all of them, unless
   * overridden. The flipped-byte tests flip from there: a header in front of the sealed bytes,
   * which only names the key they were sealed under, may be read without being authenticated.
   */
  protected int authenticatedFrom(byte[] wrappedKey) {
    return 0;
  }

  CreatedKey pair;
  CreatedKey dataKey;

  @BeforeAll
  void createOneKeyOfEachKind() {
    // once for the class: an RSA-3072 pair takes about a second
    pair = service().createKeyPair(SUBJECT, KeyPurpose.AUDIT_TEXT);
    dataKey = service().createDataKey(SUBJECT, KeyPurpose.MEMORY);
  }

  @Test
  void givenAPerson_whenAKeyPairIsCreated_thenThePublicKeyIsRsa3072AsSpki() throws Exception {
    // Arrange
    KeyFactory rsa = KeyFactory.getInstance("RSA");

    // Act: the pair is the one created for the class
    PublicKey publicKey = rsa.generatePublic(new X509EncodedKeySpec(pair.publicKey()));

    // Assert
    assertThat(publicKey)
        .isInstanceOfSatisfying(
            RSAPublicKey.class, key -> assertThat(key.getModulus().bitLength()).isEqualTo(3072));
    assertThat(pair.wrappedKey()).isNotEmpty();
    assertThat(pair.masterKeyRef()).isNotBlank();
  }

  /**
   * Every airlock pod refuses an audit key whose exponent is not 65537 (its SealingKey), so a key
   * made with another could seal no line: this fails first, before every pod does.
   */
  @Test
  void givenAPerson_whenAKeyPairIsCreated_thenItsPublicExponentIs65537() throws Exception {
    // Arrange
    KeyFactory rsa = KeyFactory.getInstance("RSA");

    // Act: the pair is the one created for the class
    PublicKey publicKey = rsa.generatePublic(new X509EncodedKeySpec(pair.publicKey()));

    // Assert
    assertThat(publicKey)
        .isInstanceOfSatisfying(
            RSAPublicKey.class,
            key -> assertThat(key.getPublicExponent()).isEqualTo(BigInteger.valueOf(65537)));
  }

  @Test
  void givenAKeyPair_whenUnwrapped_thenThePrivateKeyOpensWhatThePublicKeySeals() {
    // Arrange
    KeyService service = service();

    // Act
    byte[] privateKey =
        service.unwrap(SUBJECT, KeyPurpose.AUDIT_TEXT, pair.wrappedKey(), pair.masterKeyRef());

    // Assert
    assertThat(RsaPairs.match(pair.publicKey(), privateKey)).isTrue();
  }

  @Test
  void givenAPerson_whenADataKeyIsCreated_thenItUnwrapsTo32BytesAndHasNoPublicKey() {
    // Arrange
    KeyService service = service();

    // Act: the data key is the one created for the class
    byte[] key =
        service.unwrap(SUBJECT, KeyPurpose.MEMORY, dataKey.wrappedKey(), dataKey.masterKeyRef());

    // Assert
    assertThat(dataKey.publicKey()).isEmpty();
    assertThat(key).hasSize(32);
  }

  @Test
  void givenOnePerson_whenTwoDataKeysAreCreated_thenTheyDiffer() {
    // Arrange
    KeyService service = service();

    // Act
    byte[] first = unwrappedDataKey(service.createDataKey(SUBJECT, KeyPurpose.MEMORY));
    byte[] second = unwrappedDataKey(service.createDataKey(SUBJECT, KeyPurpose.MEMORY));

    // Assert
    assertThat(first).isNotEqualTo(second);
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenAWrappedKey_whenUnwrappedForAnotherSubject_thenItDoesNotOpen(KeyPurpose purpose) {
    // Arrange
    CreatedKey created = created(purpose);
    String another = SUBJECT + "x";

    // Act
    var unwrapped =
        assertThatThrownBy(
            () -> service().unwrap(another, purpose, created.wrappedKey(), created.masterKeyRef()));

    // Assert
    unwrapped.isInstanceOfSatisfying(KeyUnreadableException.class, reason(Reason.DAMAGED));
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenAWrappedKey_whenUnwrappedForTheOtherPurpose_thenItDoesNotOpen(KeyPurpose purpose) {
    // Arrange
    CreatedKey created = created(purpose);
    KeyPurpose other = purpose == KeyPurpose.AUDIT_TEXT ? KeyPurpose.MEMORY : KeyPurpose.AUDIT_TEXT;

    // Act
    var unwrapped =
        assertThatThrownBy(
            () -> service().unwrap(SUBJECT, other, created.wrappedKey(), created.masterKeyRef()));

    // Assert
    unwrapped.isInstanceOfSatisfying(KeyUnreadableException.class, reason(Reason.DAMAGED));
  }

  @ParameterizedTest
  @MethodSource("flippedBytes")
  void givenAWrappedKey_whenAByteIsFlipped_thenItDoesNotOpen(KeyPurpose purpose, Flipped flipped) {
    // Arrange
    CreatedKey created = created(purpose);
    byte[] damaged = flipped.in(created.wrappedKey(), authenticatedFrom(created.wrappedKey()));

    // Act
    var unwrapped =
        assertThatThrownBy(
            () -> service().unwrap(SUBJECT, purpose, damaged, created.masterKeyRef()));

    // Assert
    unwrapped.isInstanceOfSatisfying(KeyUnreadableException.class, reason(Reason.DAMAGED));
  }

  static Stream<Arguments> flippedBytes() {
    return Stream.of(KeyPurpose.values())
        .flatMap(
            purpose -> Stream.of(Flipped.values()).map(flipped -> arguments(purpose, flipped)));
  }

  /** Which byte of a wrapped key is flipped, alone, of those from the first authenticated one. */
  enum Flipped {
    FIRST,
    MIDDLE,
    LAST;

    byte[] in(byte[] wrappedKey, int from) {
      int at =
          switch (this) {
            case FIRST -> from;
            case MIDDLE -> from + (wrappedKey.length - from) / 2;
            case LAST -> wrappedKey.length - 1;
          };
      byte[] damaged = wrappedKey.clone();
      damaged[at] ^= 1;
      return damaged;
    }
  }

  @ParameterizedTest
  @NullSource
  @MethodSource("damagedBytes")
  void givenDamagedBytes_whenUnwrapped_thenItDoesNotOpen(byte[] damaged) {
    // Arrange
    KeyService service = service();

    // Act
    var unwrapped =
        assertThatThrownBy(
            () -> service.unwrap(SUBJECT, KeyPurpose.MEMORY, damaged, dataKey.masterKeyRef()));

    // Assert
    unwrapped.isInstanceOfSatisfying(KeyUnreadableException.class, reason(Reason.DAMAGED));
  }

  static Stream<byte[]> damagedBytes() {
    // 27: one byte short of a nonce and a tag, the least the secret provider could have written
    return Stream.of(new byte[0], new byte[1], new byte[27]);
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenAKeyWrappedUnderOneMasterKey_whenUnwrappedUnderAnother_thenKeyChanged(
      KeyPurpose purpose) {
    // Arrange
    CreatedKey created = created(purpose);
    KeyService another = serviceOnAnotherMasterKey();
    // a data key whatever the purpose: the reference is the master key's, and a pair costs a second
    String anotherRef = another.createDataKey(SUBJECT, KeyPurpose.MEMORY).masterKeyRef();

    // Act
    var unwrapped =
        assertThatThrownBy(
            () -> another.unwrap(SUBJECT, purpose, created.wrappedKey(), created.masterKeyRef()));

    // Assert
    unwrapped.isInstanceOfSatisfying(KeyUnreadableException.class, reason(Reason.KEY_CHANGED));
    assertThat(anotherRef).isNotEqualTo(created.masterKeyRef());
  }

  @ParameterizedTest
  @EnumSource(KeyPurpose.class)
  void givenACreatedKey_whenTheMasterKeyRefIsAsked_thenItIsTheReferenceTheKeyCarries(
      KeyPurpose purpose) {
    // Arrange
    CreatedKey created = created(purpose);

    // Act
    String masterKeyRef = service().masterKeyRef();

    // Assert
    assertThat(masterKeyRef).isNotBlank().isEqualTo(created.masterKeyRef());
  }

  @Test
  void givenAServiceOnAnotherMasterKey_whenTheMasterKeyRefIsAsked_thenAnotherReference() {
    // Arrange
    KeyService another = serviceOnAnotherMasterKey();

    // Act
    String masterKeyRef = another.masterKeyRef();
    String createdUnder = another.createDataKey(SUBJECT, KeyPurpose.MEMORY).masterKeyRef();

    // Assert: its own, so a key of the first service is told from one of this service by it
    assertThat(masterKeyRef).isEqualTo(createdUnder).isNotEqualTo(service().masterKeyRef());
  }

  @Test
  void givenNoMasterKey_whenTheMasterKeyRefIsAsked_thenUnavailable() {
    // Arrange
    KeyService service = serviceWithoutAMasterKey();

    // Act
    var asked = assertThatThrownBy(service::masterKeyRef);

    // Assert: refused as a creation is, and no reference that a stored key could be compared with
    asked.isInstanceOf(KeyServiceUnavailableException.class);
  }

  @ParameterizedTest
  @MethodSource("awkwardSubjects")
  void givenAnAwkwardSubject_whenADataKeyIsCreated_thenItUnwrapsForThatSubjectAlone(
      String subject) {
    // Arrange
    KeyService service = service();

    // Act
    CreatedKey created = service.createDataKey(subject, KeyPurpose.MEMORY);
    byte[] key =
        service.unwrap(subject, KeyPurpose.MEMORY, created.wrappedKey(), created.masterKeyRef());
    var unwrappedForAnother =
        assertThatThrownBy(() ->
            service.unwrap(
                SUBJECT, KeyPurpose.MEMORY, created.wrappedKey(), created.masterKeyRef()));

    // Assert
    assertThat(key).hasSize(32);
    unwrappedForAnother.isInstanceOfSatisfying(
        KeyUnreadableException.class, reason(Reason.DAMAGED));
  }

  /**
   * The first two because the additional authenticated data is joined with {@code |}; the fourth is
   * a surrogate pair, which is well-formed and must not be refused with the lone ones. The last
   * three are the longest a key is made for, 1,024 bytes of UTF-8, in characters of one, two and
   * four bytes: named, since a test report would print each in full.
   */
  static Stream<Arguments> awkwardSubjects() {
    return Stream.of(
        arguments("auth0|abc"),
        arguments("memory|x"),
        arguments("jürgen@例え.example"),
        arguments("x𝒳y"),
        arguments("s".repeat(255)),
        arguments(named("1,024 bytes in 1,024 characters", "s".repeat(1024))),
        arguments(named("1,024 bytes in 512 characters", "é".repeat(512))),
        arguments(named("1,024 bytes in 256 characters", "𝒳".repeat(256))));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void givenABlankSubject_whenAKeyIsAsked_thenRefused(String blank) {
    // Arrange
    KeyService service = service();

    // Act
    var pairCreated = assertThatThrownBy(() -> service.createKeyPair(blank, KeyPurpose.AUDIT_TEXT));
    var dataKeyCreated = assertThatThrownBy(() -> service.createDataKey(blank, KeyPurpose.MEMORY));
    var unwrapped =
        assertThatThrownBy(() ->
            service.unwrap(blank, KeyPurpose.MEMORY, dataKey.wrappedKey(), dataKey.masterKeyRef()));

    // Assert
    pairCreated.isInstanceOf(IllegalArgumentException.class);
    dataKeyCreated.isInstanceOf(IllegalArgumentException.class);
    unwrapped.isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @MethodSource("subjectsNoKeyCanBeBoundTo")
  void givenASubjectNoKeyCanBeBoundTo_whenAKeyIsAsked_thenRefused(String subject) {
    // Arrange
    KeyService service = service();

    // Act
    var pairCreated =
        assertThatThrownBy(() -> service.createKeyPair(subject, KeyPurpose.AUDIT_TEXT));
    var dataKeyCreated =
        assertThatThrownBy(() -> service.createDataKey(subject, KeyPurpose.MEMORY));
    var unwrapped =
        assertThatThrownBy(() ->
            service.unwrap(
                subject, KeyPurpose.MEMORY, dataKey.wrappedKey(), dataKey.masterKeyRef()));

    // Assert: and the refusal does not repeat the subject it refuses
    pairCreated.isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining(subject);
    dataKeyCreated.isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining(subject);
    unwrapped.isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining(subject);
  }

  /**
   * Named: a test report writes a lone surrogate as {@code ?}, which reads as another subject, and
   * would print a long subject in full. The long ones are one byte over the longest a key is made
   * for; the last two have fewer characters than that bound has bytes, so the bytes are what is
   * counted.
   */
  static Stream<Arguments> subjectsNoKeyCanBeBoundTo() {
    return Stream.of(
        arguments(named("a high surrogate with no low one after it", "a\uD800")),
        arguments(named("a low surrogate with no high one before it", "\uDC00b")),
        arguments(named("U+0000 at the start", "\u0000ab")),
        arguments(named("U+0000 in the middle", "a\u0000b")),
        arguments(named("U+0000 at the end", "ab\u0000")),
        arguments(named("1,025 bytes in 1,025 characters", "s".repeat(1025))),
        arguments(named("1,025 bytes in 513 characters", "é".repeat(512) + "s")),
        arguments(named("1,025 bytes in 257 characters", "𝒳".repeat(256) + "s")));
  }

  @Test
  void givenAPurposeOfTheOtherKind_whenCreated_thenRefused() {
    // Arrange
    KeyService service = service();

    // Act
    var pairCreated = assertThatThrownBy(() -> service.createKeyPair(SUBJECT, KeyPurpose.MEMORY));
    var dataKeyCreated =
        assertThatThrownBy(() -> service.createDataKey(SUBJECT, KeyPurpose.AUDIT_TEXT));

    // Assert
    pairCreated.isInstanceOf(IllegalArgumentException.class);
    dataKeyCreated.isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void givenADataKeyThatDoesNotOpen_whenRefused_thenTheRefusalCarriesNoKey() {
    // Arrange
    byte[] key = unwrappedDataKey(dataKey);
    byte[] damaged = Flipped.LAST.in(dataKey.wrappedKey(), authenticatedFrom(dataKey.wrappedKey()));

    // Act
    Throwable refusal =
        catchThrowable(
            () -> service().unwrap(SUBJECT, KeyPurpose.MEMORY, damaged, dataKey.masterKeyRef()));

    // Assert
    assertThat(refusal).isInstanceOf(KeyUnreadableException.class);
    Throwable cause = refusal.getCause();
    assertThat(refusal.getMessage() + "\n" + (cause == null ? "" : cause.getMessage()))
        .doesNotContainIgnoringCase(writings(key))
        .doesNotContainIgnoringCase(writings(damaged))
        .doesNotContainIgnoringCase(writings(dataKey.wrappedKey()));
  }

  CreatedKey created(KeyPurpose purpose) {
    return switch (purpose) {
      case AUDIT_TEXT -> pair;
      case MEMORY -> dataKey;
    };
  }

  private byte[] unwrappedDataKey(CreatedKey created) {
    return service()
        .unwrap(SUBJECT, KeyPurpose.MEMORY, created.wrappedKey(), created.masterKeyRef());
  }

  private static Consumer<KeyUnreadableException> reason(Reason expected) {
    return refusal -> assertThat(refusal.reason()).isEqualTo(expected);
  }

  /** The forms bytes take in a message by accident; the last is what Java makes of an array. */
  private static String[] writings(byte[] bytes) {
    return new String[] {
      HexFormat.of().formatHex(bytes),
      Base64.getEncoder().encodeToString(bytes),
      Arrays.toString(bytes)
    };
  }
}
