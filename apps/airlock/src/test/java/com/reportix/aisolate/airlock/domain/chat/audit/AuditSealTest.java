package com.reportix.aisolate.airlock.domain.chat.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.support.SealOpener;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import javax.crypto.BadPaddingException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.IntNode;
import tools.jackson.databind.node.ObjectNode;

class AuditSealTest {

  /** The rows of the tamper table of {@code conformance/README.md}, audit/sealing.json, by id. */
  static final List<String> TAMPERS =
      List.of(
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

  /** As the pod's own mapper builds the line: nothing configured. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final SecureRandom RANDOM = new SecureRandom();

  private static final IntFunction<byte[]> FRESH =
      size -> {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return bytes;
      };

  private static final BigInteger THREE = BigInteger.valueOf(3);

  /** 65537, the exponent of every key the backend makes. */
  private static final BigInteger F4 = RSAKeyGenParameterSpec.F4;

  private static final String NOT_RSA = "public key: not an RSA key";
  private static final String NOT_65537 = "public key: an RSA key with the exponent 65537";

  private static final String KEY_ID = "pk_3f9c1e7a52b04d18";
  private static final String ANOTHER_KEY_ID = "pk_00000000000000b2";
  private static final String QUESTION = "What is my gross salary?";

  /** The id a chat request named, C1's. */
  private static final String CONVERSATION = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10";

  private static final String ANSWER = "Your gross salary is 78,000 EUR.";
  private static final String ARGUMENT = "hr.compensation";
  private static final String PROMPT = "Which meeting room is free on Friday afternoon?";
  private static final String CALLERS_TOOL = "find_free_rooms";

  private static final Map<String, Object> GROUNDING =
      Map.of(
          "segments",
          List.of(Map.of("text", ANSWER)),
          "figures",
          List.of(),
          "tables",
          List.of(),
          "quotes",
          List.of());

  private static KeyPair person;

  /** The tamper {@code another-persons-key} needs a second pair of the scheme's size. */
  private static KeyPair anotherPerson;

  private static SealingKey key;

  @BeforeAll
  static void makeTheKeys() throws Exception {
    KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
    rsa.initialize(3072);
    person = rsa.generateKeyPair();
    anotherPerson = rsa.generateKeyPair();
    key = SealingKey.of(KEY_ID, person.getPublic().getEncoded());
  }

  @Test
  void givenALine_whenSealed_thenItHoldsNoTextAndOpensToIt() throws Exception {
    // Arrange
    ObjectNode line = exchange();

    // Act
    ObjectNode sealed = AuditSeal.seal(line, key, FRESH);

    // Assert
    assertThat(sealed.get("text").asString()).isEqualTo("sealed");
    assertThat(sealed.propertyNames()).doesNotContain("question", "answer", "grounding");
    assertThat(sealed.get("tools"))
        .hasSize(1)
        .allSatisfy(tool -> assertThat(tool.propertyNames()).doesNotContain("args"));
    assertThat(sealed.get("sealed").get("v")).isEqualTo(IntNode.valueOf(1));
    assertThat(sealed.get("sealed").get("key_id").asString()).isEqualTo(KEY_ID);
    assertThat(JSON.writeValueAsString(sealed)).doesNotContain(QUESTION, ANSWER, ARGUMENT);
    Map<String, String> opened = SealOpener.open(sealed, person.getPrivate().getEncoded());
    assertThat(opened.keySet()).containsExactly("question", "answer", "grounding", "tools[0].args");
    assertThat(JSON.readTree(opened.get("question"))).isEqualTo(line.get("question"));
    assertThat(JSON.readTree(opened.get("answer"))).isEqualTo(line.get("answer"));
    assertThat(JSON.readTree(opened.get("grounding"))).isEqualTo(line.get("grounding"));
    assertThat(JSON.readTree(opened.get("tools[0].args")))
        .isEqualTo(line.get("tools").get(0).get("args"));
  }

  @Test
  void givenALine_whenSealed_thenItsKeysAreInWireOrder() {
    // Arrange
    ObjectNode line = exchange();

    // Act
    ObjectNode sealed = AuditSeal.seal(line, key, FRESH);

    // Assert: the readable fields together at the front, as a SIEM reads the line
    assertThat(names(sealed))
        .containsExactly(
            "ts",
            "event",
            "trace_id",
            "space",
            "airlock",
            "version",
            "revision",
            "user",
            "client",
            "conversation",
            "text",
            "outcome",
            "reason",
            "tools",
            "evidence",
            "verifiers",
            "figures",
            "model",
            "duration_ms",
            "sealed");
    assertThat(names(sealed.get("tools").get(0)))
        .containsExactly(
            "name",
            "data_source",
            "rows",
            "rule_version",
            "rules",
            "obligations_hash",
            "sql_hash",
            "rows_hash",
            "error");
    assertThat(names(sealed.get("sealed"))).containsExactly("v", "key_id", "wrapped_key", "parts");
    assertThat(names(sealed.get("sealed").get("parts")))
        .containsExactly("question", "answer", "grounding", "tools");
    assertThat(names(sealed.get("sealed").get("parts").get("question"))).containsExactly("n", "c");
  }

  @Test
  void givenALineNamingAConversation_whenSealed_thenTheIdStaysReadableBeforeTextAndIsNoPart()
      throws Exception {
    // Arrange
    ObjectNode line = exchange();
    line.put("conversation", CONVERSATION);

    // Act
    ObjectNode sealed = AuditSeal.seal(line, key, FRESH);

    // Assert: read as the client is, in clear on the line; the seal holds the four texts alone
    List<String> names = names(sealed);
    assertThat(names.subList(names.indexOf("client"), names.indexOf("client") + 3))
        .containsExactly("client", "conversation", "text");
    assertThat(sealed.get("conversation").asString()).isEqualTo(CONVERSATION);
    assertThat(SealOpener.open(sealed, person.getPrivate().getEncoded()).keySet())
        .containsExactly("question", "answer", "grounding", "tools[0].args");
  }

  @Test
  void givenALine_whenSealedTwice_thenNothingRepeats() {
    // Arrange
    ObjectNode line = exchange();

    // Act
    JsonNode first = AuditSeal.seal(line, key, FRESH).get("sealed");
    JsonNode second = AuditSeal.seal(line, key, FRESH).get("sealed");

    // Assert: a fresh line key, wrapped afresh, and a fresh nonce for every part
    assertThat(first.get("wrapped_key")).isNotEqualTo(second.get("wrapped_key"));
    List<JsonNode> firstParts = parts(first);
    List<JsonNode> secondParts = parts(second);
    assertThat(firstParts).hasSize(4).hasSameSizeAs(secondParts);
    for (int i = 0; i < firstParts.size(); i++) {
      assertThat(firstParts.get(i).get("n")).isNotEqualTo(secondParts.get(i).get("n"));
      assertThat(firstParts.get(i).get("c")).isNotEqualTo(secondParts.get(i).get("c"));
    }
  }

  @Test
  void givenALineWithoutAnAnswer_whenSealed_thenThatPartIsAbsent() {
    // Arrange: the model never answered and no tool was called
    ObjectNode line = line("4bf92f3577b34da6a3ce929d0e0e4736", null, null, List.of());

    // Act
    JsonNode parts = AuditSeal.seal(line, key, FRESH).get("sealed").get("parts");

    // Assert
    assertThat(names(parts)).containsExactly("question", "tools");
    assertThat(parts.get("tools").isArray()).isTrue();
    assertThat(parts.get("tools")).isEmpty();
  }

  @Test
  void givenAFailedCallBetweenTwo_whenSealed_thenItsEntryIsNull() throws Exception {
    // Arrange: a failed call records no arguments, and the third ran with none
    ObjectNode line =
        line(
            "4bf92f3577b34da6a3ce929d0e0e4736",
            ANSWER,
            GROUNDING,
            List.of(ran(Map.of("entity", ARGUMENT)), failed(), ran(Map.of())));

    // Act
    ObjectNode sealed = AuditSeal.seal(line, key, FRESH);

    // Assert: every call keeps its place
    JsonNode tools = sealed.get("sealed").get("parts").get("tools");
    assertThat(tools).hasSize(3);
    assertThat(names(tools.get(0))).containsExactly("n", "c");
    assertThat(tools.get(1).isNull()).isTrue();
    assertThat(names(tools.get(2))).containsExactly("n", "c");
    assertThat(sealed.get("tools").get(1).get("error").asString()).isEqualTo("login_refused");
    Map<String, String> opened = SealOpener.open(sealed, person.getPrivate().getEncoded());
    assertThat(opened.keySet())
        .containsExactly("question", "answer", "grounding", "tools[0].args", "tools[2].args");
    assertThat(opened.get("tools[2].args")).isEqualTo("{}");
  }

  @Test
  void givenARequestLine_whenSealed_thenNoRequestIsReadableAndThePartOpens() throws Exception {
    // Arrange
    ObjectNode line = gatewayRequest();

    // Act
    ObjectNode sealed = AuditSeal.seal(line, key, FRESH);

    // Assert: the readable fields stay in their order, text after client, the body in sealed alone
    assertThat(names(sealed))
        .containsExactly(
            "ts",
            "event",
            "trace_id",
            "space",
            "airlock",
            "version",
            "revision",
            "user",
            "client",
            "text",
            "asserted_by",
            "model",
            "stream",
            "message_count",
            "tool_count",
            "request_bytes",
            "sealed");
    assertThat(sealed.get("text").asString()).isEqualTo("sealed");
    JsonNode parts = sealed.get("sealed").get("parts");
    assertThat(names(parts)).containsExactly("request", "tools");
    assertThat(parts.get("tools").isArray()).isTrue();
    assertThat(parts.get("tools")).isEmpty();
    // The caller's words and the names it chose, a tool's among them
    assertThat(JSON.writeValueAsString(sealed)).doesNotContain(PROMPT, CALLERS_TOOL);
    Map<String, String> opened = SealOpener.open(sealed, person.getPrivate().getEncoded());
    assertThat(opened.keySet()).containsExactly("request");
    assertThat(JSON.readTree(opened.get("request"))).isEqualTo(line.get("request"));
  }

  @Test
  void givenARequestPart_whenCopiedToAnswer_thenItDoesNotOpen() throws Exception {
    // Arrange: the line opens as sealed; the copy keeps its line key and every readable field, so
    // only the name its place gives it can stop it
    ObjectNode sealed = AuditSeal.seal(gatewayRequest(), key, FRESH);
    byte[] privateKey = person.getPrivate().getEncoded();
    assertThat(SealOpener.open(sealed, privateKey)).containsOnlyKeys("request");
    ObjectNode parts = (ObjectNode) sealed.get("sealed").get("parts");
    parts.set("answer", parts.get("request").deepCopy());

    // Act
    Throwable thrown = catchThrowable(() -> SealOpener.open(sealed, privateKey));

    // Assert: refused by the cipher
    assertThat(thrown).isInstanceOf(BadPaddingException.class);
  }

  @Test
  void
      givenALineWithEveryPart_whenSealed_thenTheRequestsNonceFollowsTheGroundingsAndPrecedesArgs() {
    // Arrange: no line has a request beside a chat line's text, but the order is the scheme's and
    // both runtimes keep it
    ObjectNode line = exchange();
    line.set("request", gatewayRequest().get("request"));
    List<String> given = new ArrayList<>();
    IntFunction<byte[]> recorded =
        size -> {
          byte[] bytes = FRESH.apply(size);
          given.add(Base64.getEncoder().encodeToString(bytes));
          return bytes;
        };

    // Act
    JsonNode parts = AuditSeal.seal(line, key, recorded).get("sealed").get("parts");

    // Assert: the line key first, then one nonce per part, in this order
    assertThat(names(parts)).containsExactly("question", "answer", "grounding", "request", "tools");
    assertThat(given.subList(1, given.size()))
        .containsExactly(
            parts.get("question").get("n").asString(),
            parts.get("answer").get("n").asString(),
            parts.get("grounding").get("n").asString(),
            parts.get("request").get("n").asString(),
            parts.get("tools").get(0).get("n").asString());
  }

  @Test
  void givenASealedLine_whenDigested_thenEachPartIsTheSha256OfItsCiphertextAsStored()
      throws Exception {
    // Arrange: every kind of part, a failed call's null among them
    ObjectNode sealed =
        AuditSeal.seal(
            line(
                "4bf92f3577b34da6a3ce929d0e0e4736",
                ANSWER,
                GROUNDING,
                List.of(ran(Map.of("entity", ARGUMENT)), failed(), ran(Map.of()))),
            key,
            FRESH);
    String before = JSON.writeValueAsString(sealed);

    // Act
    ObjectNode digested = AuditSeal.digested(sealed);

    // Assert: the sealed line left as it was; the copy is that line but for its parts, each in its
    // place, a null staying null
    assertThat(JSON.writeValueAsString(sealed)).isEqualTo(before);
    JsonNode parts = sealed.get("sealed").get("parts");
    JsonNode digestedParts = digested.get("sealed").get("parts");
    assertThat(names(digested)).isEqualTo(names(sealed));
    assertThat(names(digested.get("sealed"))).isEqualTo(names(sealed.get("sealed")));
    assertThat(names(digestedParts)).isEqualTo(names(parts));
    for (String name : List.of("question", "answer", "grounding")) {
      assertThat(digestedParts.get(name)).isEqualTo(digestOf(parts.get(name)));
    }
    assertThat(digestedParts.get("tools").get(0)).isEqualTo(digestOf(parts.get("tools").get(0)));
    assertThat(digestedParts.get("tools").get(1).isNull()).isTrue();
    assertThat(digestedParts.get("tools").get(2)).isEqualTo(digestOf(parts.get("tools").get(2)));
    ObjectNode expected = sealed.deepCopy();
    ((ObjectNode) expected.get("sealed")).set("parts", digestedParts);
    assertThat(digested).isEqualTo(expected);
  }

  static Stream<Arguments> notSealedLines() {
    // A method source runs after @BeforeAll, so the key is made
    ObjectNode withoutCiphertext = AuditSeal.seal(exchange(), key, FRESH);
    ((ObjectNode) withoutCiphertext.get("sealed").get("parts").get("answer")).remove("c");
    return Stream.of(
        arguments(named("a clear line", AuditSeal.clear(exchange())), "the line is not sealed"),
        arguments(named("a part without its ciphertext", withoutCiphertext), "a part has no c"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("notSealedLines")
  void givenWhatIsNoSealedLine_whenDigested_thenRefusedNamingWhat(ObjectNode line, String message) {
    // Act
    Throwable thrown = catchThrowable(() -> AuditSeal.digested(line));

    // Assert
    assertThat(thrown).isInstanceOf(IllegalStateException.class).hasMessage(message);
  }

  private static JsonNode digestOf(JsonNode part) throws Exception {
    return JSON.createObjectNode().put("sha256", GatewayLineTest.sha256(part.get("c").asString()));
  }

  static Stream<String> tampers() {
    return TAMPERS.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tampers")
  void givenASealedLine_whenTampered_thenItDoesNotOpen(String tamper) throws Exception {
    // Arrange: the line opens as sealed, so only the tamper can be what stops it
    ObjectNode sealed = AuditSeal.seal(exchange(), key, FRESH);
    ObjectNode elsewhere = AuditSeal.seal(line(null, ANSWER, GROUNDING, List.of()), key, FRESH);
    assertThat(SealOpener.open(sealed, person.getPrivate().getEncoded())).isNotEmpty();
    ObjectNode tampered = tampered(tamper, sealed, elsewhere, ANOTHER_KEY_ID);
    KeyPair opener = tamper.equals("another-persons-key") ? anotherPerson : person;

    // Act
    Throwable thrown =
        catchThrowable(() -> SealOpener.open(tampered, opener.getPrivate().getEncoded()));

    // Assert: refused by the cipher, not for a key or a line that could not be read
    assertThat(thrown).isInstanceOf(BadPaddingException.class);
  }

  static Stream<Arguments> linesToMark() {
    ObjectNode withoutConversation = exchange();
    withoutConversation.remove("conversation");
    return Stream.of(
        arguments(named("a line as AuditLog builds it", exchange()), "conversation"),
        // as a line written before the field existed
        arguments(named("a line without a conversation", withoutConversation), "client"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("linesToMark")
  void givenALine_whenMarkedClear_thenTextFollowsItsConversationOrClientAndTheRestIsUntouched(
      ObjectNode line, String followed) {
    // Arrange
    ObjectNode asBuilt = line.deepCopy();

    // Act
    ObjectNode clear = AuditSeal.clear(line);

    // Assert: the text stays in its place, tool arguments included
    List<String> expected = names(asBuilt);
    expected.add(expected.indexOf(followed) + 1, "text");
    assertThat(names(clear)).isEqualTo(expected);
    assertThat(clear.get("text").asString()).isEqualTo("clear");
    assertThat(names(asBuilt))
        .allSatisfy(name -> assertThat(clear.get(name)).isEqualTo(asBuilt.get(name)));
    assertThat(names(clear.get("tools").get(0))).isEqualTo(names(asBuilt.get("tools").get(0)));
  }

  static Stream<Arguments> markings() {
    return Stream.of(
        arguments(named("cleared", (UnaryOperator<ObjectNode>) AuditSeal::clear), "clear"),
        arguments(
            named("sealed", (UnaryOperator<ObjectNode>) line -> AuditSeal.seal(line, key, FRESH)),
            "sealed"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("markings")
  void givenALineWithABorrower_whenClearedOrSealed_thenTextFollowsIt(
      UnaryOperator<ObjectNode> mark, String text) {
    // Arrange: a lent call's line, which has no conversation
    ObjectNode line = lentCall();

    // Act
    ObjectNode marked = mark.apply(line);

    // Assert: the borrowing airlock read beside who asked through it, as it was given
    List<String> names = names(marked);
    assertThat(names.subList(names.indexOf("user"), names.indexOf("user") + 4))
        .containsExactly("user", "client", "borrower", "text");
    assertThat(marked.get("text").asString()).isEqualTo(text);
    assertThat(names(marked.get("borrower"))).containsExactly("space", "airlock", "version");
    assertThat(marked.get("borrower")).isEqualTo(line.get("borrower"));
  }

  @Test
  void givenASealedLentCall_whenItsBorrowerIsChanged_thenItsPartsStillOpen() throws Exception {
    // Arrange: the borrower is readable and in no part's additional authenticated data, as the
    // schema says, so what keeps it as written is the trail's hash chain, not the seal
    ObjectNode sealed = AuditSeal.seal(lentCall(), key, FRESH);
    ((ObjectNode) sealed.get("borrower"))
        .put("space", "finance")
        .put("airlock", "budget-view")
        .put("version", "v3");

    // Act
    Map<String, String> opened = SealOpener.open(sealed, person.getPrivate().getEncoded());

    // Assert
    assertThat(opened).containsOnlyKeys("tools[0].args");
    assertThat(JSON.readTree(opened.get("tools[0].args")))
        .isEqualTo(JSON.valueToTree(Map.of("entity", ARGUMENT)));
  }

  static Stream<Arguments> notAuditKeys() throws Exception {
    KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
    ec.initialize(256);
    KeyPairGenerator rsa2048 = KeyPairGenerator.getInstance("RSA");
    rsa2048.initialize(2048);
    return Stream.of(
        arguments(
            named("an EC public key", KEY_ID),
            ec.generateKeyPair().getPublic().getEncoded(),
            Set.of(NOT_RSA)),
        arguments(
            named("an RSA-2048 key", KEY_ID),
            rsa2048.generateKeyPair().getPublic().getEncoded(),
            Set.of("public key: RSA of at least 3,072 bits")),
        arguments(named("eight random bytes", KEY_ID), FRESH.apply(8), Set.of(NOT_RSA)),
        // A backend's answer without public_key
        arguments(named("no bytes", KEY_ID), null, Set.of("public key: none")),
        arguments(
            named("an RSA-3072 key of the exponent 3", KEY_ID), withExponent(3), Set.of(NOT_65537)),
        // RSA under 1 encrypts nothing. The JDK's own provider cannot read such a key, so it is
        // refused as no RSA key; a provider registered after it may read it (Testcontainers
        // registers BouncyCastle when it reaches Docker over TLS), and then its exponent is
        // refused: either sentence, never taken
        arguments(
            named("an RSA-3072 key of the exponent 1", KEY_ID),
            withExponent(1),
            Set.of(NOT_RSA, NOT_65537)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("notAuditKeys")
  void givenBytesThatAreNoAuditKey_whenTaken_thenRefused(
      String keyId, byte[] publicKey, Set<String> refusals) {
    // Arrange: the person's own id and key are taken, so each refusal is of what the case changed
    assertThat(SealingKey.of(KEY_ID, person.getPublic().getEncoded())).isEqualTo(key);

    // Act
    Throwable thrown = catchThrowable(() -> SealingKey.of(keyId, publicKey));

    // Assert: the pod's own sentence, so a refusal for another reason does not pass for this one
    assertThat(thrown).isInstanceOf(IllegalArgumentException.class);
    assertThat(thrown.getMessage()).isIn(refusals);
  }

  /**
   * The id is bound into every part's additional authenticated data between {@code |}: an id of
   * another shape could pass for other fields, and null is a backend's answer without key_id.
   */
  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {"pk_1", "pk_3f9c1e7a|2b04d18", "pk_3F9C1E7A52B04D18", "pk_3f9c1e7a52b04d181"})
  void givenAnIdThatIsNoKeyId_whenTaken_thenRefused(String keyId) {
    // Arrange: the person's own id and key are taken, so the refusal is of the id
    assertThat(SealingKey.of(KEY_ID, person.getPublic().getEncoded())).isEqualTo(key);

    // Act
    Throwable thrown = catchThrowable(() -> SealingKey.of(keyId, person.getPublic().getEncoded()));

    // Assert
    assertThat(thrown).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("key id");
  }

  /** What seal is given. */
  record Sealing(ObjectNode line, SealingKey key, IntFunction<byte[]> random) {

    Sealing withRandom(IntFunction<byte[]> other) {
      return new Sealing(line, key, other);
    }

    Sealing withKey(SealingKey other) {
      return new Sealing(line, other, random);
    }

    Sealing changed(Consumer<ObjectNode> change) {
      change.accept(line);
      return this;
    }
  }

  static Stream<Arguments> whatSealCannotUse() {
    return Stream.of(
        refusal("a line key of 31 bytes", "line key", s -> s.withRandom(sizes(31))),
        refusal("a nonce of 11 bytes", "nonce", s -> s.withRandom(sizes(32, 11))),
        refusal("no randomness at all", "line key", s -> s.withRandom(size -> null)),
        refusal("a line without client", "client", s -> s.changed(l -> l.remove("client"))),
        refusal("a line that says its text", "text", s -> s.changed(l -> l.put("text", "clear"))),
        refusal("no space", "space", s -> s.changed(l -> l.remove("space"))),
        refusal("a null airlock", "airlock", s -> s.changed(l -> l.putNull("airlock"))),
        refusal("a version that is no text", "version", s -> s.changed(l -> l.put("version", 1))),
        refusal("an empty ts", "ts", s -> s.changed(l -> l.put("ts", ""))),
        refusal(
            "a key whose exponent became 1 after it was taken",
            "the exponent 65537",
            s -> s.withKey(refusedBySeal(personsKey(), personsKey().getModulus(), BigInteger.ONE))),
        refusal(
            "a key whose exponent became 3 after it was taken",
            "the exponent 65537",
            s -> s.withKey(refusedBySeal(personsKey()))),
        refusal(
            "a key whose modulus became 2,048 bits after it was taken",
            "3,072 bits",
            s -> s.withKey(refusedBySeal(personsKey(), bits2048(), F4))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("whatSealCannotUse")
  void givenWhatSealCannotUse_whenSealed_thenRefusedNamingItWithoutTextOrKey(
      UnaryOperator<Sealing> change, String named) {
    // Arrange: every byte seal is given is recorded, so none of them can hide in a message
    Sealing sealing = change.apply(new Sealing(exchange(), key, FRESH));
    Recorder recorder = new Recorder();
    IntFunction<byte[]> random = recorder.recording(sealing.random());

    // Act
    Throwable thrown = catchThrowable(() -> AuditSeal.seal(sealing.line(), sealing.key(), random));

    // Assert: one type, which AuditLog catches; the message names what, never a value
    assertThat(thrown).isInstanceOf(IllegalStateException.class).hasMessageContaining(named);
    // A line or a key that cannot be used is refused before any randomness is asked: only a case
    // that changes the randomness may have been given some
    if (sealing.random() == FRESH) assertThat(recorder.given()).isEmpty();
    List<String> secrets = new ArrayList<>(List.of(QUESTION, ANSWER, ARGUMENT));
    secrets.addAll(recorder.given());
    secrets.add(Base64.getEncoder().encodeToString(person.getPublic().getEncoded()));
    secrets.add(((RSAPublicKey) person.getPublic()).getModulus().toString());
    secrets.add(((RSAPublicKey) person.getPublic()).getModulus().toString(16));
    for (Throwable cause = thrown; cause != null; cause = cause.getCause()) {
      assertThat(String.valueOf(cause.getMessage())).doesNotContain(secrets.toArray(String[]::new));
    }
  }

  static Stream<Arguments> linesClearCannotPlace() {
    return Stream.of(
        arguments(
            named("a line without client", (Consumer<ObjectNode>) line -> line.remove("client")),
            "client"),
        arguments(
            named(
                "a line that already says its text",
                (Consumer<ObjectNode>) line -> line.put("text", "sealed")),
            "text"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("linesClearCannotPlace")
  void givenALineClearCannotPlace_whenMarkedClear_thenRefusedNamingTheField(
      Consumer<ObjectNode> change, String field) {
    // Arrange
    ObjectNode line = exchange();
    change.accept(line);

    // Act
    Throwable thrown = catchThrowable(() -> AuditSeal.clear(line));

    // Assert
    assertThat(thrown)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(field)
        .hasMessageNotContaining(QUESTION);
  }

  private static Arguments refusal(String name, String named, UnaryOperator<Sealing> change) {
    return arguments(named(name, change), named);
  }

  /**
   * A key seal refuses itself: {@code real}'s modulus under the exponent 3, which the JDK's own
   * provider wraps with, so only seal's own check stands in its way, in every JVM.
   */
  static SealingKey refusedBySeal(RSAPublicKey real) {
    return refusedBySeal(real, real.getModulus(), THREE);
  }

  /**
   * A key seal refuses itself: the record took {@code real} as it is, and it answers {@code
   * modulus} and {@code exponent} afterwards. An RSAPublicKey is an interface, whose answers the
   * record checked once, when it was made; seal checks them again when it is called.
   */
  static SealingKey refusedBySeal(RSAPublicKey real, BigInteger modulus, BigInteger exponent) {
    boolean[] taken = {false};
    SealingKey key =
        new SealingKey(
            KEY_ID,
            new RSAPublicKey() {
              @Override
              public BigInteger getPublicExponent() {
                return taken[0] ? exponent : real.getPublicExponent();
              }

              @Override
              public BigInteger getModulus() {
                return taken[0] ? modulus : real.getModulus();
              }

              @Override
              public String getAlgorithm() {
                return "RSA";
              }

              @Override
              public String getFormat() {
                return real.getFormat();
              }

              @Override
              public byte[] getEncoded() {
                return real.getEncoded();
              }
            });
    taken[0] = true;
    return key;
  }

  private static RSAPublicKey personsKey() {
    return (RSAPublicKey) person.getPublic();
  }

  /** A number of 2,048 bits, which seal refuses as a modulus before it could be used as one. */
  private static BigInteger bits2048() {
    return personsKey().getModulus().shiftRight(1024);
  }

  /**
   * The person's own modulus under an exponent of one byte, as the DER SubjectPublicKeyInfo: the
   * JDK's own DER of the exponent 3 with its last byte, the exponent's, changed, as the JDK's own
   * provider makes no key of the exponent 1.
   */
  private static byte[] withExponent(int exponent) throws GeneralSecurityException {
    byte[] spki =
        KeyFactory.getInstance("RSA")
            .generatePublic(new RSAPublicKeySpec(personsKey().getModulus(), THREE))
            .getEncoded();
    // The exponent is the DER's last INTEGER: its tag, its length, 3
    assertThat(Arrays.copyOfRange(spki, spki.length - 3, spki.length)).containsExactly(2, 1, 3);
    spki[spki.length - 1] = (byte) exponent;
    return spki;
  }

  /** Randomness that answers these sizes in turn, whatever is asked: fresh bytes each. */
  private static IntFunction<byte[]> sizes(int... sizes) {
    int[] next = {0};
    return asked -> FRESH.apply(sizes[next[0]++]);
  }

  /** Remembers every byte seal is given, as base64 and as hex. */
  static final class Recorder {
    private final List<String> given = new ArrayList<>();

    IntFunction<byte[]> recording(IntFunction<byte[]> random) {
      return size -> {
        byte[] bytes = random.apply(size);
        if (bytes != null) {
          given.add(Base64.getEncoder().encodeToString(bytes));
          given.add(HexFormat.of().formatHex(bytes));
        }
        return bytes;
      };
    }

    List<String> given() {
      return given;
    }
  }

  /**
   * A copy of a sealed line after one row of the tamper table. {@code elsewhere} is another sealed
   * line, onto whose readable fields the seal is moved; {@code anotherKeyId} names another person's
   * key. {@code another-persons-key} changes nothing here: there it is the private key that is
   * another's.
   */
  static ObjectNode tampered(
      String tamper, JsonNode sealedLine, JsonNode elsewhere, String anotherKeyId) {
    ObjectNode line = (ObjectNode) sealedLine.deepCopy();
    ObjectNode sealed = (ObjectNode) line.get("sealed");
    ObjectNode parts = (ObjectNode) sealed.get("parts");
    ObjectNode question = (ObjectNode) parts.get("question");
    switch (tamper) {
      case "ciphertext-flipped" -> question.put("c", flipped(question.get("c"), false));
      case "tag-flipped" -> question.put("c", flipped(question.get("c"), true));
      case "nonce-flipped" -> question.put("n", flipped(question.get("n"), false));
      case "part-moved-within-the-line" -> parts.set("question", parts.get("answer"));
      case "sealed-moved-to-another-line" -> {
        ObjectNode other = (ObjectNode) elsewhere.deepCopy();
        other.set("sealed", sealed);
        return other;
      }
      case "space-changed" -> changed(line, "space");
      case "airlock-changed" -> changed(line, "airlock");
      case "version-changed" -> changed(line, "version");
      case "ts-changed" -> changed(line, "ts");
      case "trace-id-changed" -> changed(line, "trace_id");
      case "key-id-changed" -> sealed.put("key_id", anotherKeyId);
      case "wrapped-key-flipped" ->
          sealed.put("wrapped_key", flipped(sealed.get("wrapped_key"), false));
      case "another-persons-key" -> {}
      default -> throw new IllegalArgumentException(tamper);
    }
    return line;
  }

  /** The base64 value with the lowest bit of its first or last byte inverted. */
  private static String flipped(JsonNode base64, boolean last) {
    byte[] bytes = Base64.getDecoder().decode(base64.asString());
    bytes[last ? bytes.length - 1 : 0] ^= 1;
    return Base64.getEncoder().encodeToString(bytes);
  }

  /** The field with its first character replaced by the next one: {@code acme} is {@code bcme}. */
  private static void changed(ObjectNode line, String field) {
    String value = line.get(field).asString();
    line.put(field, (char) (value.charAt(0) + 1) + value.substring(1));
  }

  private static ObjectNode exchange() {
    return line(
        "4bf92f3577b34da6a3ce929d0e0e4736",
        ANSWER,
        GROUNDING,
        List.of(ran(Map.of("entity", ARGUMENT))));
  }

  /** The line as AuditLog builds it from an event, before it says what its text is. */
  private static ObjectNode line(
      String traceId, String answer, Map<String, Object> grounding, List<AuditEvent.Tool> tools) {
    return JSON.valueToTree(
        new AuditEvent(
            Instant.parse("2026-10-16T20:58:38.434Z"),
            AuditEvent.Event.EXCHANGE,
            traceId,
            "acme",
            "hr",
            "v1",
            "7b2280eab4b5",
            "eric@example.com",
            "acme-chat",
            null,
            null,
            null,
            null,
            null,
            QUESTION,
            answer,
            answer == null ? AuditEvent.Outcome.ERROR : AuditEvent.Outcome.ANSWERED,
            answer == null ? "llm_unavailable" : null,
            tools,
            null,
            List.of(),
            List.of(),
            null,
            grounding,
            null,
            6114));
  }

  /**
   * A call lent to another airlock, as AuditLog builds its line before it says what its text is.
   */
  private static ObjectNode lentCall() {
    return JSON.valueToTree(
        new ToolCallLine(
            Instant.parse("2026-12-05T09:21:07.642Z"),
            "7d4deef3dc15c5233aabbc34c02b1d31",
            "acme",
            "hr-contracts",
            "v2",
            "25d47e24e424",
            "eric@example.com",
            "workforce-chat",
            new Borrower("planning", "workforce-cost", "v1"),
            AuditEvent.Outcome.ANSWERED,
            List.of(
                new ToolCallLine.Tool(
                    "read_headcount",
                    Map.of("entity", ARGUMENT),
                    "hr",
                    1,
                    "v2.25d47e24e424",
                    List.of("department-totals"),
                    "094a23cf1ad953edb9e4e66b758a5871a7fa2c11eedba5fbd18a66f4fbc10e38",
                    "410046b31209",
                    "faa6dcfaaba5f325a7fadfefbd3f7e2b31a324080b633e14195b4b56d06a4924",
                    null)),
            388));
  }

  /**
   * A gateway's request line as the pod builds it, before it says what its text is: the readable
   * fields in the order they are written, the request body as received last.
   */
  private static ObjectNode gatewayRequest() {
    return (ObjectNode)
        JSON.readTree(
            """
            {"ts":"2026-12-04T09:30:12.345Z","event":"gateway_request",\
            "trace_id":"9f2c4e6a8b0d4f1e3a5c7e9b1d3f5a7c","space":"acme","airlock":"models",\
            "version":"v1","revision":"4c8e2a6f0b3d","user":"elena@example.com",\
            "client":"acme-notebook","asserted_by":null,\
            "model":{"id":"qwen","name":"qwen3.6:27b-q4_K_M","provider":"ollama"},\
            "stream":false,"message_count":1,"tool_count":1,"request_bytes":214,\
            "request":{"model":"qwen","messages":[{"role":"user","content":"%s"}],\
            "tools":[{"type":"function","function":{"name":"%s","parameters":{"type":"object"}}}]}}
            """
                .formatted(PROMPT, CALLERS_TOOL));
  }

  private static AuditEvent.Tool ran(Map<String, Object> args) {
    return new AuditEvent.Tool(
        "read_my_records",
        null,
        args,
        "hr",
        1,
        null,
        "v1.7b2280eab4b5",
        List.of("own-record"),
        "faadcc93a2bd8092ca115b85c4bb74f868ea4f0bdfad2505431d364c6199d856",
        "3f9a1c0d2b7e",
        "5c1e9b0a4d7f",
        null);
  }

  private static AuditEvent.Tool failed() {
    return new AuditEvent.Tool(
        "read_my_records",
        null,
        null,
        "hr",
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        "login_refused");
  }

  private static List<String> names(JsonNode object) {
    return new ArrayList<>(object.propertyNames());
  }

  /** Every part of a seal, in the order the randomness is asked for them. */
  private static List<JsonNode> parts(JsonNode sealed) {
    JsonNode parts = sealed.get("parts");
    List<JsonNode> all =
        new ArrayList<>(
            List.of(parts.get("question"), parts.get("answer"), parts.get("grounding")));
    parts.get("tools").forEach(all::add);
    return all;
  }
}
