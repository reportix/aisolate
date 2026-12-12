package com.reportix.aisolate.airlock.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditKeys;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditSink;
import com.reportix.aisolate.airlock.domain.chat.audit.Borrower;
import com.reportix.aisolate.airlock.domain.chat.audit.ConnectorCallLine;
import com.reportix.aisolate.airlock.domain.chat.audit.RequestFormat;
import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;
import com.reportix.aisolate.airlock.domain.chat.audit.ToolCallLine;
import com.reportix.aisolate.airlock.domain.connector.ConnectorError;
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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code conformance/cases/audit/}: the audit line as the airlock writes it, shared with the Python
 * airlock. In this package because {@link ExchangeAudit} is the chat package's own.
 */
class AuditConformanceTest {

  /** As the pod's own mapper writes the line: nothing configured. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Where the schema says what a tool entry requires. */
  private static final String TOOL = "/properties/tools/items";

  /** As the airlock reads a tool result: exact decimals. */
  private static final JsonMapper EXACT =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  /** One line of each kind and shape: a pod without an ingest writes them, as each shows. */
  static Stream<String> examples() {
    return Stream.of(
        "exchange.json",
        "refusal.json",
        "refusal-tester.json",
        "refusal-door.json",
        "error.json",
        "tool-error.json",
        "tool-call.json",
        "tool-call-error.json",
        "tool-call-lent.json",
        "refusal-lent.json",
        "openai.json",
        "exchange-borrowed.json",
        "exchange-connector.json",
        "exchange-connector-passages.json",
        "tool-call-connector.json",
        "tool-call-connector-error.json",
        "refusal-connector.json");
  }

  @ParameterizedTest
  @MethodSource("examples")
  void givenExampleLine_whenItsEventIsRecorded_thenTheSameLineInSchemaOrder(String example)
      throws Exception {
    // Arrange: what the line says of its text is AuditLog's, not the event's
    String expected = Files.readString(path(example), StandardCharsets.UTF_8).strip();
    AuditLog log = new AuditLog(JSON, new SimpleMeterRegistry());

    // Act
    record(log, expected, null);

    // Assert: a clear line's keys are those the schema requires of its kind and text, and those
    // it may leave off that it has, in the order of its properties, and so are a tool entry's and
    // its lender's; the line is the example's bytes, so the example's order is checked with it
    assertThat(audit.lines()).containsExactly(expected);
    JsonNode schema = EXACT.readTree(path("audit-event.schema.json").toFile());
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("text").asString()).isEqualTo("clear");
    assertThat(names(line))
        .isEqualTo(inOrder(names(schema.path("properties")), held(schema, line, line, "")));
    JsonNode tool = schema.path("properties").path("tools").path("items");
    line.path("tools")
        .forEach(entry -> {
          assertThat(names(entry))
              .isEqualTo(inOrder(names(tool.path("properties")), held(schema, line, entry, TOOL)));
          assertLendersKeysInOrder(tool, entry);
        });
  }

  /** The same events on a pod with an ingest, sealed with the key of the vectors. */
  @ParameterizedTest
  @MethodSource("examples")
  void givenExampleLine_whenItsEventIsRecordedSealed_thenTheSchemasSealedKeysInOrder(
      String example, @TempDir Path dir) throws Exception {
    // Arrange: its sink never sends and its keys are never asked: the key is given
    String exampleLine = Files.readString(path(example), StandardCharsets.UTF_8).strip();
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
    record(sealing, exampleLine, key);

    // Assert: a sealed line's keys are those the schema requires of its kind and text, and those
    // it may leave off that it has, in the order of its properties, and so are a tool entry's,
    // never with its args
    JsonNode schema = EXACT.readTree(path("audit-event.schema.json").toFile());
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(names(line))
        .isEqualTo(inOrder(names(schema.path("properties")), held(schema, line, line, "")));
    // and the example's readable fields as they are, format, caller_system_text, borrower and
    // unavailable among them where it has them
    JsonNode readable = JSON.readTree(exampleLine);
    List<String> sealedAway = List.of("text", "question", "answer", "grounding", "tools");
    names(readable).stream()
        .filter(name -> !sealedAway.contains(name))
        .forEach(name -> assertThat(line.get(name)).as(name).isEqualTo(readable.get(name)));
    // and each call's entry as the example has it but for its args, a borrowed call's lender among
    // them: sealing takes the args alone
    ArrayNode readableCalls = JSON.createArrayNode();
    readable.path("tools").forEach(call -> readableCalls.add(withoutArgs(call)));
    assertThat(line.get("tools")).isEqualTo(readableCalls);
    JsonNode tool = schema.path("properties").path("tools").path("items");
    line.path("tools")
        .forEach(entry -> {
          assertThat(names(entry))
              .isEqualTo(inOrder(names(tool.path("properties")), held(schema, line, entry, TOOL)))
              .doesNotContain("args");
          // the calls were compared above as trees, which are blind to order, so a lender's is here
          assertLendersKeysInOrder(tool, entry);
        });
    JsonNode sealed = schema.path("properties").path("sealed");
    assertThat(names(line.path("sealed"))).isEqualTo(names(sealed.path("properties")));
    assertThat(names(sealed.path("properties").path("parts").path("properties")))
        .containsSubsequence(names(line.path("sealed").path("parts")));
  }

  /** Each from an example the schema takes as it is. */
  static Stream<Arguments> lendingFieldsTheSchemaForbids() {
    return Stream.of(
        forbidden(
            "an exchange naming a borrower",
            "exchange.json",
            line ->
                line.set(
                    "borrower",
                    EXACT.readTree(path("tool-call-lent.json").toFile()).get("borrower"))),
        forbidden(
            "a lent call refused for its client",
            "refusal-lent.json",
            line -> line.put("reason", "client")),
        forbidden(
            "a lent call's refusal without the call",
            "refusal-lent.json",
            line -> line.putArray("tools")),
        forbidden(
            "a lent call's refusal in OpenAI's format",
            "refusal-lent.json",
            line -> line.put("format", "openai")),
        forbidden(
            "a borrower written as null", "tool-call-lent.json", line -> line.putNull("borrower")),
        forbidden(
            "a borrower with the lending's tools",
            "tool-call-lent.json",
            line -> borrower(line).putArray("tools").add("read_headcount")),
        forbidden(
            "a borrower without its version",
            "tool-call-lent.json",
            line -> borrower(line).remove("version")),
        forbidden(
            "a borrower whose version is no label",
            "tool-call-lent.json",
            line -> borrower(line).put("version", "V1")),
        // An exchange alone offers the model borrowed tools, so no other line names a lender or
        // what was unavailable
        forbidden(
            "a refusal with what was unavailable",
            "refusal.json",
            line -> line.set("unavailable", unavailable())),
        forbidden(
            "a tool_call line with what was unavailable",
            "tool-call.json",
            line -> line.set("unavailable", unavailable())),
        forbidden(
            "a tool_call line whose call has a lender",
            "tool-call.json",
            line -> call(line, 0).set("lender", lender())),
        forbidden(
            "a refusal at the door whose call has a lender",
            "refusal-door.json",
            line -> call(line, 0).set("lender", lender())),
        forbidden(
            "a lender written as null",
            "exchange-borrowed.json",
            line -> call(line, 1).putNull("lender")),
        forbidden(
            "a lender with the lending's secret",
            "exchange-borrowed.json",
            line -> lender(line).put("secret", "the-lending-secret")),
        forbidden(
            "a lender without its version",
            "exchange-borrowed.json",
            line -> lender(line).remove("version")),
        forbidden(
            "a lender whose version is no label",
            "exchange-borrowed.json",
            line -> lender(line).put("version", "V2")),
        // The kind is the controller's word on what lent the call, airlock or connector, and the
        // line always says it
        forbidden(
            "a lender without its kind",
            "exchange-borrowed.json",
            line -> lender(line).remove("kind")),
        forbidden(
            "a lender of a kind that lends nothing",
            "exchange-borrowed.json",
            line -> lender(line).put("kind", "gateway")),
        // No rule of AIsolate's applied to an outside server's answer, so a connector's call holds
        // none
        forbidden(
            "a call lent by a connector with a rule version",
            "exchange-connector.json",
            line -> call(line, 0).put("rule_version", "v1.58ea46666797")),
        forbidden(
            "a call lent by a connector with the rules that matched",
            "exchange-connector.json",
            line -> call(line, 0).putArray("rules")),
        forbidden(
            "a call lent by a connector with a statement's hash",
            "exchange-connector.json",
            line -> call(line, 0).put("sql_hash", "")),
        forbidden(
            "a call lent by a connector with an obligations hash",
            "exchange-connector.json",
            line -> call(line, 0).put("obligations_hash", "")),
        // A tool reported unavailable is none of the exchange's calls: its words are the lists'
        forbidden(
            "a tool unavailable for the limit",
            "exchange-borrowed.json",
            line -> unavailable(line).put("error", "limit")),
        forbidden(
            "a tool unavailable with a call id",
            "exchange-borrowed.json",
            line -> unavailable(line).put("call_id", "call-3")),
        forbidden(
            "an own tool unavailable",
            "exchange-borrowed.json",
            line -> unavailable(line).put("name", "read_budget")),
        forbidden(
            "a tool unavailable whose name has a second slash",
            "exchange-borrowed.json",
            line -> unavailable(line).put("name", "budget/read/budget")),
        forbidden(
            "nothing unavailable written as []",
            "exchange-borrowed.json",
            line -> line.putArray("unavailable")),
        forbidden(
            "nothing unavailable written as null",
            "exchange-borrowed.json",
            line -> line.putNull("unavailable")),
        // A connector's lines name the tool server, which lets its entry refuse a machine client
        // and keeps refusing one at an airlock's
        forbidden(
            "a client refusal at the lending entry without a tool server",
            "refusal-connector.json",
            line -> line.remove("tool_server")),
        forbidden(
            "a connector's refusal for a tester",
            "refusal-connector.json",
            line -> line.put("reason", "tester")),
        forbidden(
            "a tool server on an exchange's line",
            "exchange.json",
            line -> line.put("tool_server", "archive")),
        forbidden(
            "a tool server without a borrower",
            "tool-call-connector.json",
            line -> line.remove("borrower")),
        forbidden(
            "a tool server that is no id",
            "tool-call-connector.json",
            line -> line.put("tool_server", "Archive")),
        forbidden(
            "a connector's entry keys on a lent call's line",
            "tool-call-lent.json",
            line ->
                call(line, 0)
                    .putNull("passages")
                    .put("truncated", false)
                    .put("description_hash", connectorEntry().get("description_hash").asString())),
        forbidden(
            "a connector's word on a lent call's line",
            "tool-call-error.json",
            line -> {
              line.set("borrower", lentBorrower());
              call(line, 0).put("error", "server_error");
            }),
        forbidden(
            "failed on a connector's line",
            "tool-call-connector-error.json",
            line -> call(line, 0).put("error", "failed")),
        forbidden(
            "a connector's call with a rule version",
            "tool-call-connector.json",
            line -> call(line, 0).put("rule_version", "v1.d40aae5b6ef2")),
        forbidden(
            "a connector's answered call with both rows and passages",
            "tool-call-connector.json",
            line -> call(line, 0).put("passages", 3)),
        forbidden(
            "a connector's call never sent, with its arguments",
            "tool-call-connector-error.json",
            line -> call(line, 0).put("error", "exchange_refused")),
        // The asking airlock's line is its exchange line as always: a call it made, its own or
        // borrowed, fails with an airlock's or a borrowing's words, never a connector's
        forbidden(
            "an exchange's own call with a connector's word",
            "exchange.json",
            line -> call(line, 0).put("error", "server_error")),
        forbidden(
            "an exchange's borrowed call with a connector's word",
            "exchange-borrowed.json",
            line -> call(line, 1).put("error", "server_error")),
        // A call a connector lent that answered passages counts them in passages, which no other
        // entry of an exchange's line holds, not even as null: so its rows are null, its hash is
        // the connector's of them, and it failed in nothing
        forbidden(
            "passages on a call an airlock lent",
            "exchange-connector-passages.json",
            line -> ((ObjectNode) call(line, 0).get("lender")).put("kind", "airlock")),
        forbidden(
            "a call lent by a connector with both rows and passages",
            "exchange-connector-passages.json",
            line -> call(line, 0).put("rows", 2)),
        forbidden(
            "a call lent by a connector with passages and no hash of them",
            "exchange-connector-passages.json",
            line -> call(line, 0).putNull("rows_hash")),
        forbidden(
            "a call lent by a connector with passages written as null",
            "exchange-connector-passages.json",
            line -> call(line, 0).putNull("passages")),
        forbidden(
            "a call lent by a connector with passages and an error",
            "exchange-connector-passages.json",
            line -> call(line, 0).put("error", "failed")),
        forbidden(
            "a call lent by a connector that answered rows, with passages written as null",
            "exchange-connector.json",
            line -> call(line, 0).putNull("passages")),
        forbidden(
            "an exchange's own call with passages",
            "exchange.json",
            line -> call(line, 0).putNull("rows").put("passages", 1)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lendingFieldsTheSchemaForbids")
  void givenALineWhoseLendingFieldsTheSchemaForbids_whenValidated_thenRefused(
      String example, Consumer<ObjectNode> change) throws Exception {
    // Arrange: the example is valid as it is, so only the change can be what is refused
    Schema schema =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(EXACT.readTree(path("audit-event.schema.json").toFile()));
    ObjectNode line = (ObjectNode) EXACT.readTree(path(example).toFile());
    assertThat(schema.validate(line)).isEmpty();
    change.accept(line);

    // Act
    List<?> refusals = schema.validate(line);

    // Assert
    assertThat(refusals).isNotEmpty();
  }

  /** Each from an example the schema takes as it is. */
  static Stream<Arguments> lendingFieldsTheSchemaTakes() {
    return Stream.of(
        // An airlock's call that failed holds no rule either, so the schema's rule is on the
        // connector's kind, never on the rule fields being null
        taken(
            "an airlock's borrowed call with every rule field null",
            "exchange-connector.json",
            line -> ((ObjectNode) call(line, 0).get("lender")).put("kind", "airlock")),
        // As the asking pod writes it: the passages' number beside null rows, and their hash
        taken(
            "a call lent by a connector that answered passages",
            "exchange-connector-passages.json",
            line -> {}));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lendingFieldsTheSchemaTakes")
  void givenALineWhoseLendingFieldsTheSchemaTakes_whenValidated_thenValid(
      String example, Consumer<ObjectNode> change) {
    // Arrange
    Schema schema =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(EXACT.readTree(path("audit-event.schema.json").toFile()));
    ObjectNode line = (ObjectNode) EXACT.readTree(path(example).toFile());
    change.accept(line);

    // Act
    List<?> refusals = schema.validate(line);

    // Assert
    assertThat(refusals).isEmpty();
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
    String hash = RowsHash.of(parsed);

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
            null,
            null,
            "q",
            "a",
            AuditEvent.Outcome.ANSWERED,
            null,
            List.of(),
            null,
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
        List.of(),
        "prompt",
        new AirlockDefinition.HandlerSelection(null, null, null, null),
        false,
        null,
        null);
  }

  private static Arguments forbidden(String name, String example, Consumer<ObjectNode> change) {
    return arguments(named(name, example), change);
  }

  private static Arguments taken(String name, String example, Consumer<ObjectNode> change) {
    return arguments(named(name, example), change);
  }

  private static ObjectNode borrower(ObjectNode line) {
    return (ObjectNode) line.get("borrower");
  }

  private static ObjectNode call(ObjectNode line, int index) {
    return (ObjectNode) line.get("tools").get(index);
  }

  /** The borrowed call's lender, its second call's. */
  private static ObjectNode lender(ObjectNode line) {
    return (ObjectNode) call(line, 1).get("lender");
  }

  /** Its first tool reported unavailable. */
  private static ObjectNode unavailable(ObjectNode line) {
    return (ObjectNode) line.get("unavailable").get(0);
  }

  /** What {@code exchange-borrowed.json} reports unavailable. */
  private static JsonNode unavailable() {
    return EXACT.readTree(path("exchange-borrowed.json").toFile()).get("unavailable");
  }

  /** The borrower of {@code tool-call-lent.json}. */
  private static JsonNode lentBorrower() {
    return EXACT.readTree(path("tool-call-lent.json").toFile()).get("borrower");
  }

  /** The call of {@code tool-call-connector.json}. */
  private static JsonNode connectorEntry() {
    return EXACT.readTree(path("tool-call-connector.json").toFile()).path("tools").get(0);
  }

  /** The lender of {@code exchange-borrowed.json}'s borrowed call. */
  private static JsonNode lender() {
    return EXACT
        .readTree(path("exchange-borrowed.json").toFile())
        .path("tools")
        .get(1)
        .get("lender");
  }

  /**
   * A borrowed call's lender holds every key the schema gives it, in the schema's order: a schema
   * does not see order, and both runtimes must write the same bytes.
   */
  private static void assertLendersKeysInOrder(JsonNode tool, JsonNode entry) {
    if (entry.has("lender")) {
      assertThat(names(entry.get("lender")))
          .as("a lender's keys")
          .isEqualTo(names(tool.path("properties").path("lender").path("properties")));
    }
  }

  private static ObjectNode withoutArgs(JsonNode call) {
    ObjectNode readable = (ObjectNode) call.deepCopy();
    readable.remove("args");
    return readable;
  }

  private static Stream<Arguments> cases(String file) {
    List<Arguments> cases = new ArrayList<>();
    EXACT
        .readTree(path(file).toFile())
        .path("cases")
        .forEach(c -> cases.add(arguments(named(c.path("id").asString(), c))));
    return cases.stream();
  }

  /**
   * Records the example's line, built as its writer builds it: the line without {@code text}, which
   * AuditLog adds; a line that names a tool server is a connector's, its {@code tool_call} line as
   * a {@link ConnectorCallLine}, its call by the builder of its kind, and its refusal by {@link
   * AuditEvent#connectorRefusal}; any other {@code tool_call} line as a {@link ToolCallLine}, its
   * failed call by {@link ToolCallLine.Tool#failed}, its borrower when it names one; a refusal
   * without a question, the door's by {@link AuditEvent#doorRefusal} and the lending entry's, which
   * names its borrower, by {@link AuditEvent#lendingRefusal}; any other as an {@link AuditEvent} of
   * the line's fields.
   */
  private static void record(AuditLog log, String example, SealingKey key) {
    ObjectNode line = (ObjectNode) JSON.readTree(example);
    line.remove("text");
    String event = line.path("event").asString();
    if (event.equals("tool_call") && line.has("tool_server")) {
      log.record(connectorCall(line), key);
    } else if (event.equals("refusal") && line.has("tool_server")) {
      log.record(connectorRefusal(line), key);
    } else if (event.equals("tool_call")) {
      log.record(toolCall(line), key);
    } else if (event.equals("refusal") && line.has("borrower")) {
      log.record(lendingRefusal(line), key);
    } else if (event.equals("refusal") && line.path("question").isNull()) {
      log.record(doorRefusal(line), key);
    } else {
      log.record(JSON.treeToValue(line, AuditEvent.class), key);
    }
  }

  private static ToolCallLine toolCall(JsonNode line) {
    JsonNode call = line.path("tools").path(0);
    ToolCallLine.Tool tool =
        call.path("error").isNull()
            ? JSON.treeToValue(call, ToolCallLine.Tool.class)
            : ToolCallLine.Tool.failed(
                call.path("name").asString(),
                text(call.path("data_source")),
                call.path("error").asString());
    return new ToolCallLine(
        Instant.parse(line.path("ts").asString()),
        text(line.path("trace_id")),
        line.path("space").asString(),
        line.path("airlock").asString(),
        line.path("version").asString(),
        line.path("revision").asString(),
        line.path("user").asString(),
        text(line.path("client")),
        line.has("borrower") ? JSON.treeToValue(line.get("borrower"), Borrower.class) : null,
        JSON.treeToValue(line.path("outcome"), AuditEvent.Outcome.class),
        List.of(tool),
        line.path("duration_ms").asLong());
  }

  /**
   * A connector's call, its entry by the builder of what came of it: rows, passages, or the word it
   * failed with.
   */
  private static ConnectorCallLine connectorCall(JsonNode line) {
    JsonNode call = line.path("tools").path(0);
    String name = call.path("name").asString();
    String toolServer = call.path("data_source").asString();
    ConnectorCallLine.Tool tool;
    if (!call.path("error").isNull()) {
      tool =
          ConnectorCallLine.Tool.failed(
              name,
              args(call),
              toolServer,
              text(call.path("description_hash")),
              ConnectorError.valueOf(call.path("error").asString().toUpperCase(Locale.ROOT)));
    } else if (call.path("rows").isNull()) {
      tool =
          ConnectorCallLine.Tool.passages(
              name,
              args(call),
              toolServer,
              call.path("passages").asInt(),
              call.path("rows_hash").asString(),
              call.path("truncated").asBoolean(),
              text(call.path("description_hash")));
    } else {
      tool =
          ConnectorCallLine.Tool.rows(
              name,
              args(call),
              toolServer,
              call.path("rows").asInt(),
              call.path("rows_hash").asString(),
              call.path("truncated").asBoolean(),
              text(call.path("description_hash")));
    }
    return new ConnectorCallLine(
        Instant.parse(line.path("ts").asString()),
        text(line.path("trace_id")),
        line.path("space").asString(),
        line.path("airlock").asString(),
        line.path("version").asString(),
        line.path("revision").asString(),
        line.path("user").asString(),
        text(line.path("client")),
        JSON.treeToValue(line.get("borrower"), Borrower.class),
        line.path("tool_server").asString(),
        JSON.treeToValue(line.path("outcome"), AuditEvent.Outcome.class),
        List.of(tool),
        line.path("duration_ms").asLong());
  }

  /** The call a connector's entry refused, which it always has, by its name and arguments alone. */
  private static AuditEvent connectorRefusal(JsonNode line) {
    JsonNode call = line.path("tools").path(0);
    return AuditEvent.connectorRefusal(
        Instant.parse(line.path("ts").asString()),
        text(line.path("trace_id")),
        line.path("space").asString(),
        line.path("airlock").asString(),
        line.path("version").asString(),
        line.path("revision").asString(),
        line.path("user").asString(),
        text(line.path("client")),
        JSON.treeToValue(line.get("borrower"), Borrower.class),
        line.path("tool_server").asString(),
        call.path("name").asString(),
        args(call),
        line.path("reason").asString(),
        line.path("duration_ms").asLong());
  }

  /** The call it refused, when there was one, by its name and arguments alone. */
  private static AuditEvent doorRefusal(JsonNode line) {
    JsonNode call = line.path("tools").path(0);
    return AuditEvent.doorRefusal(
        Instant.parse(line.path("ts").asString()),
        text(line.path("trace_id")),
        line.path("space").asString(),
        line.path("airlock").asString(),
        line.path("version").asString(),
        line.path("revision").asString(),
        line.path("user").asString(),
        text(line.path("client")),
        call.isMissingNode() ? null : call.path("name").asString(),
        args(call),
        line.path("reason").asString(),
        line.path("duration_ms").asLong());
  }

  /** The lent call it refused, which it always has, by its name and arguments alone. */
  private static AuditEvent lendingRefusal(JsonNode line) {
    JsonNode call = line.path("tools").path(0);
    return AuditEvent.lendingRefusal(
        Instant.parse(line.path("ts").asString()),
        text(line.path("trace_id")),
        line.path("space").asString(),
        line.path("airlock").asString(),
        line.path("version").asString(),
        line.path("revision").asString(),
        line.path("user").asString(),
        text(line.path("client")),
        JSON.treeToValue(line.get("borrower"), Borrower.class),
        call.path("name").asString(),
        args(call),
        line.path("reason").asString(),
        line.path("duration_ms").asLong());
  }

  private static Map<String, Object> args(JsonNode call) {
    return call.path("args").isObject()
        ? JSON.treeToValue(call.path("args"), new TypeReference<Map<String, Object>>() {})
        : null;
  }

  private static List<String> names(JsonNode object) {
    return new ArrayList<>(object.propertyNames());
  }

  /** Those of the names in the order of the schema's. */
  private static List<String> inOrder(List<String> order, Set<String> names) {
    return order.stream().filter(names::contains).toList();
  }

  /**
   * The keys the line ({@code at} empty, {@code node} the line) or one of its tool entries ({@link
   * #TOOL}, {@code node} the entry) holds: those the schema requires of it, and each key no part of
   * the schema ever requires of a line of its event (a line's format, caller_system_text, borrower
   * and unavailable, an entry's lender, and an exchange's entry's passages) where it has it, since
   * it has those only when they are set. A rule whose {@code if} pins another event requires
   * nothing of this line: a connector's call's entry requires passages on its tool_call line alone.
   */
  private static Set<String> held(JsonNode schema, JsonNode line, JsonNode node, String at) {
    Set<String> held = required(schema, line, at);
    Set<String> everRequired = new HashSet<>();
    schema.at(at + "/required").forEach(name -> everRequired.add(name.asString()));
    for (JsonNode rule : schema.path("allOf")) {
      if (ofItsEvent(line, rule.path("if"))) {
        rule.path("then").at(at + "/required").forEach(name -> everRequired.add(name.asString()));
      }
    }
    names(schema.at(at + "/properties")).stream()
        .filter(name -> node.has(name) && !everRequired.contains(name))
        .forEach(held::add);
    return held;
  }

  /**
   * Whether an {@code if} may hold of a line of this one's event: it pins no event, or this one.
   */
  private static boolean ofItsEvent(JsonNode line, JsonNode condition) {
    JsonNode event = condition.path("properties").path("event");
    return event.isMissingNode() || takes(event, line.path("event"));
  }

  /**
   * The keys the schema requires of the line ({@code at} empty) or of each of its tool entries
   * ({@link #TOOL}): its own, and those of every rule whose {@code if} the line meets.
   */
  private static Set<String> required(JsonNode schema, JsonNode line, String at) {
    Set<String> required = new HashSet<>();
    schema.at(at + "/required").forEach(name -> required.add(name.asString()));
    for (JsonNode rule : schema.path("allOf")) {
      if (meets(line, rule.path("if"))) {
        rule.path("then").at(at + "/required").forEach(name -> required.add(name.asString()));
      }
    }
    return required;
  }

  /**
   * As JSON Schema reads an {@code if} the schema writes: every name it requires is there, and each
   * property it pins by {@code const} or {@code enum} is, where the line has it.
   */
  private static boolean meets(JsonNode line, JsonNode condition) {
    for (JsonNode name : condition.path("required")) {
      if (!line.has(name.asString())) return false;
    }
    for (Map.Entry<String, JsonNode> pinned : condition.path("properties").properties()) {
      JsonNode value = line.get(pinned.getKey());
      if (value != null && !takes(pinned.getValue(), value)) return false;
    }
    return true;
  }

  /** Whether the value is one a property's {@code const} or {@code enum} pins it to. */
  private static boolean takes(JsonNode is, JsonNode value) {
    if (is.has("const")) return is.get("const").equals(value);
    if (!is.has("enum")) {
      throw new IllegalStateException("this runner reads an if's const and enum alone");
    }
    boolean among = false;
    for (JsonNode allowed : is.get("enum")) among |= allowed.equals(value);
    return among;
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
