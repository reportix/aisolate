package com.reportix.aisolate.backend.infrastructure.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.support.SealedLines;
import java.math.BigInteger;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPrivateCrtKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.crypto.BadPaddingException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The backend's opener held to the vectors both airlock runtimes seal to ({@code
 * conformance/cases/audit/sealing.json}): it opens what either runtime wrapped, and nothing a
 * tamper of plan B's table touched.
 */
class AuditTextOpenerTest {

  /** Both must be in the file: the backend opens lines whichever runtime sealed them. */
  private static final List<String> RUNTIMES = List.of("java", "python");

  private static final String NOT_RSA = "private key: not a PKCS#8 RSA key";
  private static final String TOO_SMALL = "private key: RSA of at least 3,072 bits";
  private static final String NOT_65537 = "private key: an RSA key with the exponent 65537";

  // exact decimals, as every runner reads the cases
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  static Stream<Arguments> cases() {
    return SealedLines.cases().stream().map(id -> arguments(named(id, id)));
  }

  static Stream<Arguments> wraps() {
    List<Arguments> wraps = new ArrayList<>();
    for (String id : SealedLines.cases()) {
      for (String runtime : RUNTIMES) {
        wraps.add(arguments(named(id + ", wrapped by " + runtime, id), runtime));
      }
    }
    return wraps.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("wraps")
  void givenACaseOfTheVectors_whenOpenedWithEitherRuntimesWrap_thenTheTextOfTheCase(
      String caseId, String runtime) throws Exception {
    // Arrange
    ObjectNode line = sealed(caseId);
    ((ObjectNode) line.get("sealed")).put("wrapped_key", wrap(runtime));

    // Act
    Map<String, JsonNode> opened = AuditTextOpener.open(line, privateKey("key"));

    // Assert: every part the case has, and no other
    assertThat(opened).isEqualTo(parts(caseId));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenAStoredLine_whenOpened_thenItOpensAsThePodSentIt(String caseId) throws Exception {
    // Arrange: the table keeps the canonical body, keys sorted and numbers as BigDecimal reads
    // them, not the bytes the pod sent
    JsonNode stored = stored(caseId);

    // Act
    Map<String, JsonNode> opened = AuditTextOpener.open(stored, privateKey("key"));

    // Assert
    assertThat(opened).isEqualTo(parts(caseId));
  }

  /** The rows of plan B's tamper table, by id. */
  static Stream<String> tampers() {
    return Stream.of(
        "ciphertext-flipped",
        "tag-flipped",
        "nonce-flipped",
        "part-moved-within-the-line",
        "sealed-moved-to-another-line",
        "space-changed",
        "airlock-changed",
        "version-changed",
        "ts-changed",
        "trace-id-changed",
        "key-id-changed",
        "wrapped-key-flipped",
        "another-persons-key");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tampers")
  void givenTheExchange_whenTampered_thenItDoesNotOpen(String tamper) throws Exception {
    // Arrange: the line opens as it is, so only the tamper can be what stops it
    ObjectNode exchange = sealed("exchange");
    assertThat(AuditTextOpener.open(exchange, privateKey("key"))).isNotEmpty();
    ObjectNode tampered = tampered(tamper, exchange, sealed("no-trace-id"));
    RSAPrivateKey opener = privateKey(tamper.equals("another-persons-key") ? "other_key" : "key");

    // Act
    Throwable thrown = catchThrowable(() -> AuditTextOpener.open(tampered, opener));

    // Assert: a GeneralSecurityException from the cipher itself, not from a line that could not be
    // read, which would refuse whatever the seal said
    assertThat(thrown).isInstanceOf(BadPaddingException.class);
  }

  @Test
  void givenAFailedCallBetweenTwo_whenOpened_thenItsArgumentsAreAbsentAndTheOthersInPlace()
      throws Exception {
    // Arrange
    ObjectNode line = sealed("failed-call-between-two");
    JsonNode calls = line("failed-call-between-two").get("tools");

    // Act
    Map<String, JsonNode> opened = AuditTextOpener.open(line, privateKey("key"));

    // Assert: the third call opens only as tools[2].args, its place on the line, so the failed
    // call between is counted though it has no part
    assertThat(opened).doesNotContainKey("tools[1].args");
    assertThat(opened)
        .containsEntry("tools[0].args", calls.get(0).get("args"))
        .containsEntry("tools[2].args", calls.get(2).get("args"));
  }

  static Stream<Arguments> forms() {
    List<Arguments> forms = new ArrayList<>();
    for (String id : SealedLines.cases()) {
      forms.add(arguments(named(id + ", as sent", sealed(id)), id));
      forms.add(arguments(named(id + ", as stored", stored(id)), id));
    }
    return forms.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("forms")
  void givenALineAndItsParts_whenMadeClear_thenTheLineBeforeSealing(JsonNode line, String caseId)
      throws Exception {
    // Arrange
    Map<String, JsonNode> parts = AuditTextOpener.open(line, privateKey("key"));
    ObjectNode expected = line(caseId);
    expected.put("text", "clear");

    // Act
    ObjectNode clear = AuditTextOpener.clear(line, parts);

    // Assert: as trees, a stored line's keys being sorted; a part the line lacks is there as null,
    // as the pod writes it
    assertThat(clear).isEqualTo(expected);
  }

  static Stream<Arguments> notAuditKeys() throws Exception {
    KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
    ec.initialize(256);
    KeyPairGenerator rsa2048 = KeyPairGenerator.getInstance("RSA");
    rsa2048.initialize(2048);
    byte[] random = new byte[8];
    new SecureRandom().nextBytes(random);
    return Stream.of(
        arguments(named("an EC key", ec.generateKeyPair().getPrivate().getEncoded()), NOT_RSA),
        arguments(
            named("an RSA-2048 key", rsa2048.generateKeyPair().getPrivate().getEncoded()),
            TOO_SMALL),
        arguments(named("eight random bytes", random), NOT_RSA),
        arguments(named("an RSA-3072 key of the exponent 3", withExponent3()), NOT_65537));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("notAuditKeys")
  void givenBytesThatAreNoAuditKey_whenRead_thenRefused(byte[] pkcs8, String refusal) {
    // Arrange: the vectors' key is read, so each refusal is of what the case changed
    assertThat(AuditTextOpener.privateKey(privateKeyBytes("key"))).isNotNull();

    // Act
    Throwable thrown = catchThrowable(() -> AuditTextOpener.privateKey(pkcs8));

    // Assert: the opener's own sentence, so a refusal for another reason does not pass for this one
    assertThat(thrown).isInstanceOf(IllegalArgumentException.class).hasMessage(refusal);
  }

  /** What opening must give: each part the case's line has, by its name. */
  private static Map<String, JsonNode> parts(String caseId) {
    ObjectNode line = line(caseId);
    Map<String, JsonNode> parts = new LinkedHashMap<>();
    for (String field : List.of("question", "answer", "grounding")) {
      if (line.hasNonNull(field)) parts.put(field, line.get(field));
    }
    int call = 0;
    for (JsonNode tool : line.get("tools")) {
      String name = "tools[" + call++ + "].args";
      if (tool.hasNonNull("args")) parts.put(name, tool.get("args"));
    }
    return parts;
  }

  /**
   * One row of the tamper table applied to a copy of {@code exchange}. Flipped: the lowest bit of
   * the first or last byte under the base64. Changed: the field's first character replaced by the
   * next one.
   */
  private static ObjectNode tampered(String tamper, ObjectNode exchange, ObjectNode elsewhere) {
    ObjectNode line = exchange.deepCopy();
    ObjectNode seal = (ObjectNode) line.get("sealed");
    ObjectNode parts = (ObjectNode) seal.get("parts");
    ObjectNode question = (ObjectNode) parts.get("question");
    switch (tamper) {
      case "ciphertext-flipped" -> question.put("c", flipped(question.get("c"), false));
      case "tag-flipped" -> question.put("c", flipped(question.get("c"), true));
      case "nonce-flipped" -> question.put("n", flipped(question.get("n"), false));
      case "part-moved-within-the-line" -> parts.set("question", parts.get("answer").deepCopy());
      case "sealed-moved-to-another-line" -> {
        ObjectNode other = elsewhere.deepCopy();
        other.set("sealed", seal);
        return other;
      }
      case "space-changed" -> changed(line, "space");
      case "airlock-changed" -> changed(line, "airlock");
      case "version-changed" -> changed(line, "version");
      case "ts-changed" -> changed(line, "ts");
      case "trace-id-changed" -> changed(line, "trace_id");
      case "key-id-changed" ->
          seal.put("key_id", vectors().path("other_key").path("key_id").asString());
      case "wrapped-key-flipped" ->
          seal.put("wrapped_key", flipped(seal.get("wrapped_key"), false));
      case "another-persons-key" -> {}
      default -> throw new IllegalArgumentException(tamper);
    }
    return line;
  }

  private static String flipped(JsonNode base64, boolean last) {
    byte[] bytes = Base64.getDecoder().decode(base64.asString());
    bytes[last ? bytes.length - 1 : 0] ^= 1;
    return Base64.getEncoder().encodeToString(bytes);
  }

  private static void changed(ObjectNode line, String field) {
    String value = line.get(field).asString();
    line.put(field, (char) (value.charAt(0) + 1) + value.substring(1));
  }

  /**
   * The vectors' key with its public exponent made 3 and nothing else changed: refused for the
   * exponent alone. The JDK's key factory takes the parts without checking they agree.
   */
  private static byte[] withExponent3() throws Exception {
    KeyFactory rsa = KeyFactory.getInstance("RSA");
    RSAPrivateCrtKey key =
        (RSAPrivateCrtKey) rsa.generatePrivate(new PKCS8EncodedKeySpec(privateKeyBytes("key")));
    return rsa.generatePrivate(
            new RSAPrivateCrtKeySpec(
                key.getModulus(),
                BigInteger.valueOf(3),
                key.getPrivateExponent(),
                key.getPrimeP(),
                key.getPrimeQ(),
                key.getPrimeExponentP(),
                key.getPrimeExponentQ(),
                key.getCrtCoefficient()))
        .getEncoded();
  }

  /** The case's sealed line as a pod sends it, with the Java airlock's wrap. */
  private static ObjectNode sealed(String caseId) {
    return (ObjectNode) JSON.readTree(SealedLines.sealed(caseId));
  }

  /** The case's sealed line as the table stores it. */
  private static JsonNode stored(String caseId) {
    return JSON.readTree(AuditLine.parse(SealedLines.sealed(caseId)).body());
  }

  /** The case's line before sealing. */
  private static ObjectNode line(String caseId) {
    return (ObjectNode) JSON.readTree(SealedLines.clear(caseId));
  }

  private static String wrap(String runtime) {
    JsonNode wrap = vectors().path("wrapped_keys").path(runtime);
    assertThat(wrap.isString()).as("sealing.json has wrapped_keys.%s", runtime).isTrue();
    return wrap.asString();
  }

  private static RSAPrivateKey privateKey(String key) {
    return AuditTextOpener.privateKey(privateKeyBytes(key));
  }

  private static byte[] privateKeyBytes(String key) {
    return Base64.getDecoder().decode(vectors().path(key).path("private_key").asString());
  }

  private static JsonNode vectors() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "audit", "sealing.json").toFile());
  }
}
