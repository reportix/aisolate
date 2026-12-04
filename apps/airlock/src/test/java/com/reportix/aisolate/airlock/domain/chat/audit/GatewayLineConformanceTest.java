package com.reportix.aisolate.airlock.domain.chat.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.config.AuditText;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code conformance/cases/audit/gateway-line.schema.json}: a gateway's two lines as the airlock
 * writes them, the stored line and its stdout copy, each valid and with its keys in the order of
 * its event's {@code properties}: sealed, and a development install's in clear. The Python airlock
 * writes no gateway line: its pod refuses a gateway, and its runner holds the sealed lines of
 * {@code sealing.json} to the same schema.
 */
class GatewayLineConformanceTest {

  /** As the pod's own mapper writes the line: nothing configured. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final JsonNode SCHEMA = JSON.readTree(path("gateway-line.schema.json").toFile());

  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

  private static final Schema LINE = SCHEMAS.getSchema(SCHEMA);

  /** A part as the stored line holds it: its nonce and its ciphertext. */
  private static final Schema SEALED_PART = definition("part");

  /** A part as the stdout copy prints it: the SHA-256 of its ciphertext. */
  private static final Schema DIGESTED_PART = definition("digested_part");

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @TempDir Path dir;

  /** Each outcome as a call ends with it: what the caller got, and what was delivered. */
  static Stream<Arguments> lines() {
    GatewayLine.AnsweredModel counted =
        new GatewayLine.AnsweredModel("qwen", "qwen3.6:27b-q4_K_M", "ollama", 120, 18);
    GatewayLine.AnsweredModel uncounted =
        new GatewayLine.AnsweredModel("qwen", "qwen3.6:27b-q4_K_M", "ollama", null, null);
    JsonNode message = GatewayLineTest.assistantMessage();
    return Stream.of(
        arguments(named("a person's own request", GatewayLineTest.request())),
        arguments(
            named(
                "a request a machine client asserted",
                GatewayLineTest.request(
                    GatewayLineTest.ASKED,
                    "4f1d2c3b-9a8e-4d7c-b6a5-0e1f2a3b4c5d",
                    "reporting",
                    "reporting"))),
        answer("answered", GatewayLine.Outcome.ANSWERED, 200, message, counted),
        answer(
            "upstream_error, rejected", GatewayLine.Outcome.UPSTREAM_ERROR, 400, null, uncounted),
        answer("cut mid-stream", GatewayLine.Outcome.CUT, 200, message, counted),
        answer("aborted mid-stream", GatewayLine.Outcome.ABORTED, 200, message, uncounted),
        answer("aborted before any status", GatewayLine.Outcome.ABORTED, null, null, uncounted),
        answer("timeout", GatewayLine.Outcome.TIMEOUT, 504, null, uncounted));
  }

  private static Arguments answer(
      String name,
      GatewayLine.Outcome outcome,
      Integer status,
      JsonNode message,
      GatewayLine.AnsweredModel model) {
    return arguments(
        named(
            name,
            GatewayLineTest.answer(
                GatewayLineTest.ASKED.plusSeconds(2), outcome, status, message, model)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lines")
  void givenAGatewayLine_whenRecorded_thenTheStoredLineIsTheSchemasSealedLineInItsOrder(
      GatewayLine line) throws Exception {
    // Arrange
    AuditLog log = sealing();

    // Act
    GatewayLineTest.record(log, line);

    // Assert
    assertThat(buffered()).hasSize(1);
    JsonNode stored = JSON.readTree(buffered().getFirst());
    assertThat(LINE.validate(stored)).isEmpty();
    assertInTheSchemasOrder(stored);
    parts(stored)
        .forEach(part -> {
          assertThat(SEALED_PART.validate(part)).isEmpty();
          assertThat(DIGESTED_PART.validate(part)).isNotEmpty();
        });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lines")
  void givenAGatewayLine_whenRecorded_thenTheStdoutCopyIsTheSchemasDigestedLineInItsOrder(
      GatewayLine line) throws Exception {
    // Arrange
    AuditLog log = sealing();

    // Act
    GatewayLineTest.record(log, line);

    // Assert
    assertThat(audit.events()).hasSize(1);
    JsonNode printed = audit.events().getFirst();
    assertThat(LINE.validate(printed)).isEmpty();
    assertInTheSchemasOrder(printed);
    parts(printed)
        .forEach(part -> {
          assertThat(DIGESTED_PART.validate(part)).isEmpty();
          assertThat(SEALED_PART.validate(part)).isNotEmpty();
        });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lines")
  void givenADevelopmentInstall_whenAGatewayLineIsRecorded_thenStoredAndPrintedTheSchemasClearLine(
      GatewayLine line) throws Exception {
    // Arrange: an ingest and clear text, so no key
    AuditLog log = clearInstall();

    // Act
    GatewayLineTest.record(log, line, null);

    // Assert: one line, the same in the buffer and on stdout, the schema's clear line in its order
    assertThat(buffered()).hasSize(1);
    assertThat(audit.lines()).containsExactly(buffered().getFirst());
    JsonNode stored = JSON.readTree(buffered().getFirst());
    assertThat(LINE.validate(stored)).isEmpty();
    String event = stored.path("event").asString();
    JsonNode definition = SCHEMA.path("$defs").path(event);
    assertThat(stored.path("text").asString()).isEqualTo("clear");
    assertThat(names(stored)).isEqualTo(without(names(definition.path("properties")), "sealed"));
    assertThat(new HashSet<>(names(stored))).isEqualTo(required(definition, "clear"));
  }

  /**
   * A sealed line's keys are its event's properties without its text, which holds the keys that
   * line requires; {@code sealed} and its parts in the schema's order.
   */
  private static void assertInTheSchemasOrder(JsonNode line) {
    String event = line.path("event").asString();
    JsonNode definition = SCHEMA.path("$defs").path(event);
    String text = event.equals(GatewayLine.REQUEST) ? "request" : "answer";
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(names(line)).isEqualTo(without(names(definition.path("properties")), text));
    assertThat(new HashSet<>(names(line))).isEqualTo(required(definition, "sealed"));
    assertThat(names(line.path("sealed")))
        .isEqualTo(names(SCHEMA.path("$defs").path("sealed").path("properties")));
    JsonNode parts = definition.path("properties").path("sealed").path("properties").path("parts");
    assertThat(names(parts.path("properties")))
        .containsSubsequence(names(line.path("sealed").path("parts")));
  }

  /** Every part the line has, outside {@code tools}, which a gateway line keeps empty. */
  private static List<JsonNode> parts(JsonNode line) {
    List<JsonNode> parts = new ArrayList<>();
    line.path("sealed")
        .path("parts")
        .properties()
        .forEach(part -> {
          if (!part.getKey().equals("tools")) parts.add(part.getValue());
        });
    assertThat(line.path("sealed").path("parts").path("tools")).isEmpty();
    return parts;
  }

  /** One of the schema's definitions as a schema of its own, its references still resolving. */
  private static Schema definition(String name) {
    ObjectNode schema = JSON.createObjectNode();
    schema.put("$schema", SCHEMA.path("$schema").asString());
    schema.set("$defs", SCHEMA.path("$defs").deepCopy());
    schema.put("$ref", "#/$defs/" + name);
    return SCHEMAS.getSchema(schema);
  }

  /** The keys the definition requires of a line whose {@code text} is this. */
  private static Set<String> required(JsonNode definition, String text) {
    Set<String> required = new HashSet<>();
    definition.path("required").forEach(name -> required.add(name.asString()));
    for (JsonNode rule : definition.path("allOf")) {
      if (rule.path("if").path("properties").path("text").path("const").asString().equals(text)) {
        rule.path("then").path("required").forEach(name -> required.add(name.asString()));
      }
    }
    return required;
  }

  /** A pod with an ingest: its sink never sends (nothing started), so the buffer keeps the line. */
  private AuditLog sealing() throws IOException {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    Path token = Files.writeString(dir.resolve("token"), "the-ingest-token\n");
    Files.createDirectories(dir.resolve("buffer"));
    return new AuditLog(
        JSON,
        meters,
        new AuditSink(
            URI.create("http://127.0.0.1:9/v1/audit/events"),
            token,
            dir.resolve("buffer"),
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
  }

  /** A development install's pod: an ingest, clear text and no keys; its sink never sends. */
  private AuditLog clearInstall() throws IOException {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    Path token = Files.writeString(dir.resolve("token"), "the-ingest-token\n");
    Files.createDirectories(dir.resolve("buffer"));
    return new AuditLog(
        JSON,
        meters,
        new AuditSink(
            URI.create("http://127.0.0.1:9/v1/audit/events"),
            token,
            dir.resolve("buffer"),
            1024 * 1024,
            true,
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            meters),
        true,
        AuditKeys.OFF,
        true,
        AuditText.CLEAR);
  }

  private List<String> buffered() throws IOException {
    List<String> lines = new ArrayList<>();
    try (Stream<Path> files = Files.list(dir.resolve("buffer"))) {
      for (Path file : files.sorted().toList()) lines.add(Files.readString(file));
    }
    return lines;
  }

  private static List<String> names(JsonNode object) {
    return new ArrayList<>(object.propertyNames());
  }

  private static List<String> without(List<String> names, String... left) {
    List<String> kept = new ArrayList<>(names);
    kept.removeAll(List.of(left));
    return kept;
  }

  private static Path path(String file) {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return Path.of(cases, "audit", file);
  }
}
