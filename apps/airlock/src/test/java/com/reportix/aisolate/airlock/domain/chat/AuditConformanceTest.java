package com.reportix.aisolate.airlock.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditKeys;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditSink;
import com.reportix.aisolate.airlock.domain.chat.audit.RequestFormat;
import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AuditText;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code conformance/cases/audit/}: the audit line as the airlock writes it, shared with the Python
 * airlock. In this package because {@link ExchangeAudit} and {@link ChatExchange#rowsHash} are the
 * chat package's own.
 */
class AuditConformanceTest {

  /** As the pod's own mapper writes the line: nothing configured. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** As the airlock reads a tool result: exact decimals. */
  private static final JsonMapper EXACT =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  /** A pod without an ingest writes them, as each example shows. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "exchange.json",
        "refusal.json",
        "refusal-tester.json",
        "error.json",
        "tool-error.json",
        "openai.json"
      })
  void givenExampleLine_whenItsEventIsRecorded_thenTheSameLineInSchemaOrder(String example)
      throws Exception {
    // Arrange: what the line says of its text is AuditLog's, not the event's
    String expected = Files.readString(path(example), StandardCharsets.UTF_8).strip();
    AuditEvent event = event(expected);

    // Act
    new AuditLog(JSON, new SimpleMeterRegistry()).record(event, null);

    // Assert: a clear line's keys are the schema's properties without sealed, those it has
    assertThat(audit.lines()).containsExactly(expected);
    JsonNode schema = EXACT.readTree(path("audit-event.schema.json").toFile());
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("text").asString()).isEqualTo("clear");
    assertThat(names(line))
        .isEqualTo(had(without(names(schema.path("properties")), "sealed"), line));
    assertThat(names(line)).containsAll(required(schema, "clear"));
    JsonNode tool = schema.path("properties").path("tools").path("items");
    line.path("tools")
        .forEach(entry -> assertThat(names(entry)).isEqualTo(names(tool.path("properties"))));
  }

  /** The same events on a pod with an ingest, sealed with the key of the vectors. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "exchange.json",
        "refusal.json",
        "refusal-tester.json",
        "error.json",
        "tool-error.json",
        "openai.json"
      })
  void givenExampleLine_whenItsEventIsRecordedSealed_thenTheSchemasSealedKeysInOrder(
      String example, @TempDir Path dir) throws Exception {
    // Arrange: its sink never sends and its keys are never asked: the key is given
    String clear = Files.readString(path(example), StandardCharsets.UTF_8).strip();
    AuditEvent event = event(clear);
    Path token = Files.writeString(dir.resolve("token"), "the-ingest-token");
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    AuditLog sealing =
        new AuditLog(
            JSON,
            meters,
            new AuditSink(
                URI.create("http://127.0.0.1:9/v1/audit/events"),
                token,
                dir,
                1024 * 1024,
                true,
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                meters),
            true,
            new AuditKeys(
                URI.create("http://127.0.0.1:9/v1/audit/keys"), token, InstantSource.system()),
            true,
            AuditText.SEALED);
    JsonNode vectors = EXACT.readTree(path("sealing.json").toFile()).path("key");
    SealingKey key =
        SealingKey.of(
            vectors.path("key_id").asString(),
            Base64.getDecoder().decode(vectors.path("public_key").asString()));

    // Act
    sealing.record(event, key);

    // Assert: a sealed line's keys are the properties without question, answer and grounding,
    // those it has
    JsonNode schema = EXACT.readTree(path("audit-event.schema.json").toFile());
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(names(line))
        .isEqualTo(
            had(
                without(names(schema.path("properties")), "question", "answer", "grounding"),
                line));
    assertThat(names(line)).containsAll(required(schema, "sealed"));
    // and the example's readable fields as they are, format and caller_system_text among them
    // where it has them
    JsonNode readable = JSON.readTree(clear);
    without(names(readable), "text", "question", "answer", "grounding", "tools")
        .forEach(name -> assertThat(line.get(name)).as(name).isEqualTo(readable.get(name)));
    JsonNode tool = schema.path("properties").path("tools").path("items");
    line.path("tools")
        .forEach(entry ->
            assertThat(names(entry)).isEqualTo(without(names(tool.path("properties")), "args")));
    JsonNode sealed = schema.path("properties").path("sealed");
    assertThat(names(line.path("sealed"))).isEqualTo(names(sealed.path("properties")));
    assertThat(names(sealed.path("properties").path("parts").path("properties")))
        .containsSubsequence(names(line.path("sealed").path("parts")));
  }

  static Stream<Arguments> outcomes() {
    return cases("outcome.json");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("outcomes")
  void givenExchangeEndingWithAnswerOrFailure_whenItsLineIsBuilt_thenOutcomeReasonAndAnswer(
      JsonNode outcome) {
    // Arrange
    ExchangeAudit exchange =
        new ExchangeAudit(
            airlock(), "eric@example.com", "acme-chat", RequestFormat.CHAT, null, "q");
    if (!outcome.path("answer").isNull()) {
      exchange.accept(new ChatEvent.AnswerChunk(outcome.path("answer").asString()));
    }
    switch (outcome.path("failure").isNull() ? "" : outcome.path("failure").asString()) {
      case "" -> {}
      case "llm_unavailable" -> exchange.accept(ChatEvent.Error.MODEL_UNAVAILABLE);
      case "no_model_endpoint" -> exchange.accept(ChatEvent.Error.NO_MODEL_ENDPOINT);
      // As the agent loop ends a spent budget: the reason, then the stream's error event
      case String reason -> {
        exchange.failedWith(reason);
        exchange.accept(ChatEvent.Error.COULD_NOT_COMPLETE);
      }
    }

    // Act
    AuditEvent line = exchange.toEvent(Instant.now(), 0, null);

    // Assert
    JsonNode expect = outcome.path("expect");
    assertThat(line.outcome().json()).isEqualTo(expect.path("outcome").asString());
    assertThat(line.reason()).isEqualTo(text(expect.path("reason")));
    assertThat(line.answer()).isEqualTo(text(expect.path("answer_on_the_line")));
  }

  static Stream<Arguments> rowsHashes() {
    return cases("rows-hash.json");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rowsHashes")
  void givenToolResultRows_whenHashed_thenTheCanonicalTextsHash(JsonNode rows) throws Exception {
    // Arrange
    List<Map<String, Object>> parsed =
        EXACT.treeToValue(rows.path("rows"), new TypeReference<List<Map<String, Object>>>() {});

    // Act
    String hash = ChatExchange.rowsHash(parsed);

    // Assert
    assertThat(hash).isEqualTo(rows.path("rows_hash").asString());
    assertThat(sha256(rows.path("canonical").asString()))
        .isEqualTo(rows.path("rows_hash").asString());
  }

  static Stream<Arguments> groundings() {
    return cases("grounding-strip.json");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("groundings")
  void givenAnswersGrounding_whenRecorded_thenTheLineKeepsItWithoutCellValues(JsonNode strip) {
    // Arrange
    Map<String, Object> grounding =
        EXACT.treeToValue(strip.path("grounding"), new TypeReference<Map<String, Object>>() {});
    AuditEvent event =
        new AuditEvent(
            Instant.parse("2026-10-16T20:58:38.434Z"),
            AuditEvent.Event.EXCHANGE,
            null,
            "acme",
            "hr",
            "v1",
            "7b2280eab4b5",
            null,
            null,
            null,
            null,
            null,
            "q",
            "a",
            AuditEvent.Outcome.ANSWERED,
            null,
            List.of(),
            List.of(),
            List.of(),
            new AuditEvent.Figures(0, 0, 0, 0),
            grounding,
            null,
            0);

    // Act
    new AuditLog(JSON, new SimpleMeterRegistry()).record(event, null);

    // Assert
    assertThat(EXACT.readTree(audit.lines().getFirst()).path("grounding"))
        .isEqualTo(strip.path("expect"));
  }

  private static AirlockDefinition airlock() {
    return new AirlockDefinition(
        "hr",
        "v1",
        "",
        "7b2280eab4b5",
        "acme",
        "HR",
        new AirlockDocument.Access(List.of("eric@example.com"), List.of("*")),
        "ollama",
        List.of(),
        List.of(),
        "prompt",
        new AirlockDefinition.HandlerSelection(null, null, null, null),
        false,
        null);
  }

  private static Stream<Arguments> cases(String file) {
    List<Arguments> cases = new ArrayList<>();
    EXACT
        .readTree(path(file).toFile())
        .path("cases")
        .forEach(c -> cases.add(arguments(named(c.path("id").asString(), c))));
    return cases.stream();
  }

  /** The example's event: the line without {@code text}, which AuditLog adds. */
  private static AuditEvent event(String example) {
    ObjectNode line = (ObjectNode) JSON.readTree(example);
    line.remove("text");
    return JSON.treeToValue(line, AuditEvent.class);
  }

  private static List<String> names(JsonNode object) {
    return new ArrayList<>(object.propertyNames());
  }

  private static List<String> without(List<String> names, String... left) {
    List<String> kept = new ArrayList<>(names);
    kept.removeAll(List.of(left));
    return kept;
  }

  /**
   * The names the line has, in their order among {@code names}: a key the schema does not require
   * is left off a line that has nothing to say in it, and keeps its place on one that does.
   */
  private static List<String> had(List<String> names, JsonNode line) {
    return names.stream().filter(line::has).toList();
  }

  /** The keys the schema requires of a line whose {@code text} is this. */
  private static Set<String> required(JsonNode schema, String text) {
    Set<String> required = new HashSet<>();
    schema.path("required").forEach(name -> required.add(name.asString()));
    for (JsonNode rule : schema.path("allOf")) {
      if (rule.path("if").path("properties").path("text").path("const").asString().equals(text)) {
        rule.path("then").path("required").forEach(name -> required.add(name.asString()));
      }
    }
    return required;
  }

  private static String text(JsonNode node) {
    return node.isNull() ? null : node.asString();
  }

  private static String sha256(String text) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  private static Path path(String file) {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return Path.of(cases, "audit", file);
  }
}
