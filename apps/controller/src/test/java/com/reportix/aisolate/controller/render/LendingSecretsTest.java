package com.reportix.aisolate.controller.render;

import static com.reportix.aisolate.controller.support.TestResources.NS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.controller.release.Lendings.Live;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A lending's secret: its shape, its hash, the Secret that holds it, and the one rule by which a
 * value is read back, since a value from a Secret the lending Airlock does not own would let its
 * writer borrow.
 */
class LendingSecretsTest {

  private static final Live LENDING =
      new Live(
          "hr",
          "hr-contracts",
          "v2",
          Borrowed.AIRLOCK,
          "planning",
          "workforce-cost",
          List.of("read_vacancies", "read_headcount"));
  private static final String LENDER_UID = "uid-hr-contracts";
  private static final OwnerReference LENDER = owner("hr-contracts", LENDER_UID);

  /** 43 characters of the base64url alphabet, {@code _} and {@code -} among them. */
  private static final String VALUE = "Zm9vYmFyYmF6cXV4_-0123456789abcdefghijklmno";

  @Test
  void givenASeededRandom_whenASecretIsDrawn_thenFortyThreeBase64UrlCharactersOf32Bytes() {
    // Arrange
    SecureRandom random = seeded();

    // Act
    String secret = LendingSecrets.newSecret(random);

    // Assert: the text a pod sends as it is, so no padding and no character a header escapes
    assertThat(secret).hasSize(43).matches("[A-Za-z0-9_-]{43}");
    assertThat(Base64.getUrlDecoder().decode(secret)).hasSize(32);
  }

  @Test
  void givenOneRandom_whenTwoSecretsAreDrawn_thenTheyDiffer() {
    // Arrange
    SecureRandom random = seeded();

    // Act
    String first = LendingSecrets.newSecret(random);
    String second = LendingSecrets.newSecret(random);

    // Assert
    assertThat(first).isNotEqualTo(second);
  }

  @Test
  void givenAFixedText_whenHashed_thenTheLowercaseHexSha256OfItsAsciiBytes()
      throws NoSuchAlgorithmException {
    // Arrange
    String expected =
        HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(VALUE.getBytes(StandardCharsets.US_ASCII)));

    // Act
    String hash = LendingSecrets.sha256Hex(VALUE);

    // Assert: what the lending pod compares a header's bytes with, no decoding step
    assertThat(hash).isEqualTo(expected).matches("[0-9a-f]{64}");
  }

  @Test
  void givenTheTextAbc_whenHashed_thenTheSha256KnownAnswer() {
    // Arrange: FIPS 180-2's own example, so the expectation owes nothing to the code's expression
    String text = "abc";

    // Act
    String hash = LendingSecrets.sha256Hex(text);

    // Assert
    assertThat(hash).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "43 characters of the alphabet, Zm9vYmFyYmF6cXV4_-0123456789abcdefghijklmno, true",
    "42 characters, Zm9vYmFyYmF6cXV4_-0123456789abcdefghijklmn, false",
    "44 characters, Zm9vYmFyYmF6cXV4_-0123456789abcdefghijklmnop, false",
    "padding, Zm9vYmFyYmF6cXV4_-0123456789abcdefghijklmn=, false",
    "a plus, Zm9vYmFyYmF6cXV4_-0123456789abcdefghijklmn+, false",
    "a slash, Zm9vYmFyYmF6cXV4_-0123456789abcdefghijklmn/, false"
  })
  void givenAText_whenCheckedAsASecret_thenOnlyFortyThreeBase64UrlCharactersPass(
      String shape, String text, boolean secret) {
    // Arrange / Act
    boolean isSecret = LendingSecrets.isSecret(text);

    // Assert
    assertThat(isSecret).isEqualTo(secret);
  }

  @Test
  void givenALending_whenItsSecretIsBuilt_thenOpaqueLabelledOwnedByTheLenderWithTheValueAndJson() {
    // Arrange / Act
    Secret secret = LendingSecrets.build(LENDING, VALUE, LENDER, NS);

    // Assert: the labels both reconcilers list it by; the JSON in the order an operator reads it
    assertThat(secret.getMetadata().getName()).isEqualTo("lending.hr-contracts.workforce-cost");
    assertThat(secret.getMetadata().getNamespace()).isEqualTo(NS);
    assertThat(secret.getType()).isEqualTo("Opaque");
    assertThat(secret.getMetadata().getLabels())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(
                "aisolate.dev/managed-by", "controller",
                "aisolate.dev/role", "lending",
                "aisolate.dev/airlock", "hr-contracts",
                "aisolate.dev/borrower", "workforce-cost"));
    assertThat(secret.getMetadata().getOwnerReferences()).containsExactly(LENDER);
    assertThat(secret.getData()).containsOnlyKeys("secret", "lending");
    assertThat(decode(secret.getData().get("secret"))).isEqualTo(VALUE);
    assertThat(decode(secret.getData().get("lending")))
        .isEqualTo(
            "{\"lender\":{\"space\":\"hr\",\"airlock\":\"hr-contracts\",\"version\":\"v2\","
                + "\"kind\":\"airlock\"},"
                + "\"borrower\":{\"space\":\"planning\",\"airlock\":\"workforce-cost\"},"
                + "\"tools\":[\"read_vacancies\",\"read_headcount\"]}");
  }

  @Test
  void givenALendingFromAConnector_whenBuilt_thenItsJsonNamesTheKind() {
    // Arrange: the same lending, its version now a connector
    Live fromAConnector =
        new Live(
            LENDING.lenderSpace(),
            LENDING.lender(),
            LENDING.version(),
            Borrowed.CONNECTOR,
            LENDING.borrowerSpace(),
            LENDING.borrower(),
            LENDING.tools());

    // Act
    Secret secret = LendingSecrets.build(fromAConnector, VALUE, LENDER, NS);

    // Assert: a version that changes kind changes the Secret's data, so the lending Airlock's pass
    // rewrites it, and that write's event brings every borrower's pass back
    assertThat(decode(secret.getData().get("lending")))
        .isEqualTo(
            "{\"lender\":{\"space\":\"hr\",\"airlock\":\"hr-contracts\",\"version\":\"v2\","
                + "\"kind\":\"connector\"},"
                + "\"borrower\":{\"space\":\"planning\",\"airlock\":\"workforce-cost\"},"
                + "\"tools\":[\"read_vacancies\",\"read_headcount\"]}");
    assertThat(secret.getData())
        .isNotEqualTo(LendingSecrets.build(LENDING, VALUE, LENDER, NS).getData());
  }

  @Test
  void givenTheSecretItsLenderOwns_whenRead_thenItsValue() {
    // Arrange
    Secret secret = LendingSecrets.build(LENDING, VALUE, LENDER, NS);

    // Act
    String value = LendingSecrets.read(secret, LENDING, LENDER_UID);

    // Assert
    assertThat(value).isEqualTo(VALUE);
  }

  static Stream<Arguments> secretsNotToTrust() {
    return Stream.of(
        arguments(
            named("owned by another Airlock", ownedBy(held(VALUE), owner("budget", "uid-budget")))),
        // Deleted and made again: a new Airlock of the same name must not inherit its lendings
        arguments(
            named(
                "owned by this Airlock's name under another uid",
                ownedBy(held(VALUE), owner("hr-contracts", "uid-earlier")))),
        arguments(named("owned by nobody", ownedBy(held(VALUE)))),
        arguments(named("with a value cut short", ownedBy(held(VALUE.substring(0, 42)), LENDER))),
        arguments(named("with a value that is no base64", ownedBy("not base64!", LENDER))),
        arguments(named("with no value", ownedBy(null, LENDER))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("secretsNotToTrust")
  void givenASecretTheLenderDoesNotOwnOrOfTheWrongShape_whenRead_thenNull(Secret secret) {
    // Arrange / Act
    String value = LendingSecrets.read(secret, LENDING, LENDER_UID);

    // Assert: the caller draws a new value
    assertThat(value).isNull();
  }

  private static SecureRandom seeded() {
    try {
      // SHA1PRNG seeded before its first draw is deterministic, unlike the platform's default
      SecureRandom random = SecureRandom.getInstance("SHA1PRNG");
      random.setSeed(42L);
      return random;
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static OwnerReference owner(String airlock, String uid) {
    return new OwnerReferenceBuilder()
        .withApiVersion("aisolate.dev/v1")
        .withKind("Airlock")
        .withName(airlock)
        .withUid(uid)
        .withController(true)
        .build();
  }

  /**
   * The lending's Secret holding {@code secret} as its data (none when null), and {@code owners}.
   */
  private static Secret ownedBy(String secret, OwnerReference... owners) {
    Secret built = LendingSecrets.build(LENDING, VALUE, LENDER, NS);
    Map<String, String> data = new HashMap<>(built.getData());
    if (secret == null) {
      data.remove("secret");
    } else {
      data.put("secret", secret);
    }
    return new SecretBuilder(built)
        .editMetadata()
        .withOwnerReferences(owners)
        .endMetadata()
        .withData(data)
        .build();
  }

  /** A text as a Secret's data holds it. */
  private static String held(String text) {
    return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.US_ASCII));
  }

  private static String decode(String data) {
    return new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8);
  }
}
