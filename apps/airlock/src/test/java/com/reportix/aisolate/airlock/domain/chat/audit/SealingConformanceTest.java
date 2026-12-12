package com.reportix.aisolate.airlock.domain.chat.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.reportix.aisolate.airlock.support.SealOpener;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * {@code conformance/cases/audit/sealing.json}: the lines the Java airlock seals from given
 * randomness, which the Python airlock must seal byte for byte, and one wrap of the line key by
 * each runtime, which every runner opens.
 */
class SealingConformanceTest {

  /** The wrap this runner's own runtime made; the file may hold another runtime's beside it. */
  private static final String RUNTIME = "java";

  /** As the pod's own mapper writes the line: nothing configured. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** As every runner reads the cases: exact decimals. */
  private static final JsonMapper EXACT =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  /** The schema of each event's line; an event it does not name has none, and fails. */
  private static final Map<String, String> SCHEMAS =
      Map.of(
          "exchange", "audit-event.schema.json",
          "refusal", "audit-event.schema.json",
          "tool_call", "audit-event.schema.json",
          "gateway_request", "gateway-line.schema.json",
          "gateway_answer", "gateway-line.schema.json");

  /** What a connector's call holds and no other call does. */
  private static final List<String> CONNECTORS_KEYS =
      List.of("passages", "truncated", "description_hash");

  static Stream<Arguments> cases() {
    List<Arguments> cases = new ArrayList<>();
    vectors().path("cases").forEach(c -> cases.add(arguments(named(c.path("id").asString(), c))));
    return cases.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenACase_whenSealedWithItsRandomness_thenTheLineOfTheCase(JsonNode c) {
    // Arrange
    JsonNode vectors = vectors();
    Deque<byte[]> randomness = randomness(vectors, c);

    // Act
    ObjectNode sealed = AuditSeal.seal(line(c), key(vectors), size -> next(randomness, size));

    // Assert: the wrap is random, so the case leaves it out; the rest is pinned byte for byte
    ((ObjectNode) sealed.get("sealed")).remove("wrapped_key");
    String line = JSON.writeValueAsString(sealed);
    assertThat(c.has("expect"))
        .withFailMessage("no expect.line: the Java airlock seals this case as%n%s", line)
        .isTrue();
    assertThat(line).isEqualTo(JSON.writeValueAsString(c.path("expect").path("line")));
    assertThat(randomness).as("nonces the case holds and no part asked for").isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenACase_whenSealed_thenItsWrappedKeyOpensToTheLineKey(JsonNode c) throws Exception {
    // Arrange
    JsonNode vectors = vectors();
    Deque<byte[]> randomness = randomness(vectors, c);

    // Act
    ObjectNode sealed = AuditSeal.seal(line(c), key(vectors), size -> next(randomness, size));

    // Assert
    assertThat(SealOpener.lineKey(sealed, privateKey(vectors, "key")))
        .isEqualTo(base64(vectors.path("line_key")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenACase_whenItsToolEntriesAreRead_thenEachHasTheSchemasKeysInOrder(JsonNode c) {
    // Arrange: a case must seal the line an airlock writes, every readable field of a call in it
    JsonNode tool = read("audit-event.schema.json").path("properties").path("tools").path("items");
    List<String> keys = new ArrayList<>(tool.path("properties").propertyNames());

    boolean connector = isConnectorsCall(line(c));

    // Act
    List<List<String>> before = keysOfEach(line(c).path("tools"));
    List<List<String>> after = keysOfEach(c.path("expect").path("line").path("tools"));

    // Assert: rules and obligations_hash among them, readable after sealing as before, a borrowed
    // call's lender, which an own tool's call does not have at all, and a connector's call's
    // passages, truncated and description_hash, which no other call has
    assertThat(before)
        .allSatisfy(entry -> assertThat(entry).isEqualTo(keysOf(keys, entry, connector)));
    assertThat(after).hasSameSizeAs(before);
    for (int call = 0; call < after.size(); call++) {
      List<String> sealedKeys = keysOf(keys, before.get(call), connector);
      sealedKeys.remove("args");
      assertThat(after.get(call)).isEqualTo(sealedKeys);
    }
    // and a lender's own keys, all of them in the schema's order, before sealing and after: a
    // schema does not see order, and both runtimes must write the same bytes
    line(c).path("tools").forEach(entry -> assertLendersKeysInOrder(tool, entry));
    c.path("expect")
        .path("line")
        .path("tools")
        .forEach(entry -> assertLendersKeysInOrder(tool, entry));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenACase_whenItsSealedLineIsWhole_thenItIsAnAuditLineOfItsEventsSchema(JsonNode c) {
    // Arrange: the schema requires the wrap, which the case leaves out: this runtime's is put back
    ObjectNode line = sealed(vectors(), c, RUNTIME);
    Schema schema =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(read(SCHEMAS.get(line.path("event").asString())));

    // Act
    List<?> refusals = schema.validate(line);

    // Assert
    assertThat(refusals).isEmpty();
  }

  @Test
  void givenTheBorrowingExchange_whenItsLenderAndUnavailableAreTakenAway_thenItsPartsStillOpen()
      throws Exception {
    // Arrange: both are readable and in no part's additional authenticated data, so what keeps them
    // as written is the trail's hash chain, not the seal
    JsonNode vectors = vectors();
    JsonNode c = caseOf(vectors, "exchange-borrowed");
    ObjectNode sealed = sealed(vectors, c, RUNTIME);
    assertThat(sealed.has("unavailable")).isTrue();
    assertThat(sealed.path("tools").path(1).has("lender")).isTrue();
    sealed.remove("unavailable");
    sealed.path("tools").forEach(call -> ((ObjectNode) call).remove("lender"));

    // Act
    Map<String, String> opened = SealOpener.open(sealed, privateKey(vectors, "key"));

    // Assert: every part the line has, the borrowed call's args among them, and no other
    Map<String, JsonNode> text = new LinkedHashMap<>();
    opened.forEach((part, json) -> text.put(part, EXACT.readTree(json)));
    assertThat(text).isEqualTo(parts(line(c))).containsKey("tools[1].args");
  }

  static Stream<Arguments> wraps() {
    JsonNode vectors = vectors();
    // This runtime's wrap must be there; any other the file holds is opened too
    Set<String> runtimes = new LinkedHashSet<>(List.of(RUNTIME));
    runtimes.addAll(vectors.path("wrapped_keys").propertyNames());
    List<Arguments> wraps = new ArrayList<>();
    for (JsonNode c : vectors.path("cases")) {
      for (String runtime : runtimes) {
        wraps.add(
            arguments(named(c.path("id").asString() + ", wrapped by " + runtime, c), runtime));
      }
    }
    return wraps.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("wraps")
  void givenACase_whenItsLineIsOpenedWithEitherRuntimesWrap_thenTheTextOfTheCase(
      JsonNode c, String runtime) throws Exception {
    // Arrange
    JsonNode vectors = vectors();
    assertThat(vectors.path("wrapped_keys").has(runtime))
        .withFailMessage(() ->
            "no wrapped_keys.%s: the Java airlock wraps line_key under key as%n%s"
                .formatted(runtime, wrapMadeNow(vectors, c)))
        .isTrue();
    ObjectNode sealed = sealed(vectors, c, runtime);

    // Act
    Map<String, String> opened = SealOpener.open(sealed, privateKey(vectors, "key"));

    // Assert: every part the line has, and no other
    Map<String, JsonNode> text = new LinkedHashMap<>();
    opened.forEach((part, json) -> text.put(part, EXACT.readTree(json)));
    assertThat(text).isEqualTo(parts(line(c)));
  }

  static Stream<String> tampers() {
    return AuditSealTest.TAMPERS.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tampers")
  void givenTheExchange_whenTampered_thenItDoesNotOpen(String tamper) throws Exception {
    // Arrange: the file's line opens as it is, so only the tamper can be what stops it
    JsonNode vectors = vectors();
    ObjectNode sealed = sealed(vectors, caseOf(vectors, "exchange"), RUNTIME);
    ObjectNode elsewhere = sealed(vectors, caseOf(vectors, "no-trace-id"), RUNTIME);
    assertThat(SealOpener.open(sealed, privateKey(vectors, "key"))).isNotEmpty();
    ObjectNode tampered =
        AuditSealTest.tampered(
            tamper, sealed, elsewhere, vectors.path("other_key").path("key_id").asString());
    byte[] opener = privateKey(vectors, tamper.equals("another-persons-key") ? "other_key" : "key");

    // Act
    Throwable thrown = catchThrowable(() -> SealOpener.open(tampered, opener));

    // Assert: refused by the cipher, not for a key or a line that could not be read
    assertThat(thrown).isInstanceOf(BadPaddingException.class);
  }

  /** The case's expected line with one runtime's wrap of the line key: a whole sealed line. */
  private static ObjectNode sealed(JsonNode vectors, JsonNode c, String runtime) {
    JsonNode line = c.path("expect").path("line");
    assertThat(line.isObject()).as("the case has an expect.line").isTrue();
    ObjectNode sealed = (ObjectNode) line.deepCopy();
    ((ObjectNode) sealed.get("sealed"))
        .put("wrapped_key", vectors.path("wrapped_keys").path(runtime).asString());
    return sealed;
  }

  private static String wrapMadeNow(JsonNode vectors, JsonNode c) {
    Deque<byte[]> randomness = randomness(vectors, c);
    return AuditSeal.seal(line(c), key(vectors), size -> next(randomness, size))
        .path("sealed")
        .path("wrapped_key")
        .asString();
  }

  /**
   * What opening must give: each part the line has by its name, as {@link SealOpener} names it. A
   * field that is null has no part, nor one its kind does not have: a {@code tool_call} line has no
   * question.
   */
  private static Map<String, JsonNode> parts(ObjectNode line) {
    Map<String, JsonNode> parts = new LinkedHashMap<>();
    // A gateway's line has none of a chat line's text, a chat line no request, and a tool_call
    // line no question: missing is not having it, as null is
    for (String field : List.of("question", "answer", "grounding", "request")) {
      JsonNode value = line.path(field);
      if (!value.isNull() && !value.isMissingNode()) parts.put(field, value);
    }
    int call = 0;
    for (JsonNode tool : line.path("tools")) {
      String name = "tools[" + call++ + "].args";
      if (!tool.path("args").isNull()) parts.put(name, tool.get("args"));
    }
    return parts;
  }

  /** The file's line key, then the case's nonces: what seal asks for, in the order it asks. */
  private static Deque<byte[]> randomness(JsonNode vectors, JsonNode c) {
    Deque<byte[]> randomness = new ArrayDeque<>();
    randomness.add(base64(vectors.path("line_key")));
    c.path("nonces").forEach(nonce -> randomness.add(base64(nonce)));
    return randomness;
  }

  /** Fails when seal asks for more than the case holds, or for another size than the next has. */
  private static byte[] next(Deque<byte[]> randomness, int size) {
    byte[] next = randomness.remove();
    assertThat(next).hasSize(size);
    return next;
  }

  private static ObjectNode line(JsonNode c) {
    return (ObjectNode) c.path("line");
  }

  private static SealingKey key(JsonNode vectors) {
    JsonNode key = vectors.path("key");
    return SealingKey.of(key.path("key_id").asString(), base64(key.path("public_key")));
  }

  private static byte[] privateKey(JsonNode vectors, String key) {
    return base64(vectors.path(key).path("private_key"));
  }

  private static JsonNode caseOf(JsonNode vectors, String id) {
    for (JsonNode c : vectors.path("cases")) {
      if (c.path("id").asString().equals(id)) return c;
    }
    throw new IllegalStateException("sealing.json has no case " + id);
  }

  private static byte[] base64(JsonNode text) {
    return Base64.getDecoder().decode(text.asString());
  }

  /**
   * The schema's keys of a tool entry: its lender only where the entry has one, and passages,
   * truncated and description_hash on a connector's call alone.
   */
  private static List<String> keysOf(List<String> keys, List<String> entry, boolean connector) {
    List<String> held = new ArrayList<>(keys);
    if (!entry.contains("lender")) held.remove("lender");
    if (!connector) held.removeAll(CONNECTORS_KEYS);
    return held;
  }

  /**
   * A borrowed call's lender holds every key the schema gives it, in the schema's order, as {@code
   * AuditConformanceTest} checks it on the examples' lines.
   */
  private static void assertLendersKeysInOrder(JsonNode tool, JsonNode entry) {
    if (entry.has("lender")) {
      assertThat(new ArrayList<>(entry.get("lender").propertyNames()))
          .as("a lender's keys")
          .isEqualTo(
              new ArrayList<>(
                  tool.path("properties").path("lender").path("properties").propertyNames()));
    }
  }

  /** A connector's {@code tool_call} line: its refusal's entry is any refused call's. */
  private static boolean isConnectorsCall(JsonNode line) {
    return line.path("event").asString().equals("tool_call") && line.has("tool_server");
  }

  private static List<List<String>> keysOfEach(JsonNode tools) {
    List<List<String>> keys = new ArrayList<>();
    tools.forEach(tool -> keys.add(new ArrayList<>(tool.propertyNames())));
    return keys;
  }

  private static JsonNode vectors() {
    return read("sealing.json");
  }

  private static JsonNode read(String file) {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return EXACT.readTree(Path.of(cases, "audit", file).toFile());
  }
}
