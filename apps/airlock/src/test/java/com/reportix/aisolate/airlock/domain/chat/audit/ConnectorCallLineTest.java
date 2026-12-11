package com.reportix.aisolate.airlock.domain.chat.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.connector.ConnectorError;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.config.AuditText;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A connector's lines: one {@code tool_call} per call it serves and one {@code refusal} per call
 * its entry turns away, each naming the borrowing airlock and the tool server, written by the one
 * writer every line of the pod goes through.
 */
class ConnectorCallLineTest {

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @TempDir Path dir;

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  @Test
  void givenAConnectorsCall_whenWrittenClear_thenItsKeysInTheSchemasOrder() {
    // Arrange: a pod without an ingest, which writes clear lines
    AuditLog log = new AuditLog(JSON, meters);

    // Act
    log.record(rowsCall(), null);

    // Assert: text after borrower and tool_server after text, where both runtimes' sealers leave
    // it; every key of the entry written, null where no rule of AIsolate's applied
    assertThat(audit.lines())
        .containsExactly(
            "{\"ts\":\"2026-12-11T09:14:23.506Z\",\"event\":\"tool_call\","
                + "\"trace_id\":\"b2f0c07bb4e99bf29e72dbcd85d75c07\",\"space\":\"records\","
                + "\"airlock\":\"archive\",\"version\":\"v1\",\"revision\":\"d40aae5b6ef2\","
                + "\"user\":\"eric@example.com\",\"client\":\"workforce-chat\","
                + "\"borrower\":{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
                + "\"version\":\"v1\"},\"text\":\"clear\",\"tool_server\":\"archive\","
                + "\"outcome\":\"answered\",\"tools\":[{\"name\":\"search_minutes\","
                + "\"args\":{\"query\":\"hiring plan\"},\"data_source\":\"archive\",\"rows\":3,"
                + "\"passages\":null,\"rule_version\":null,\"rules\":null,"
                + "\"obligations_hash\":null,\"sql_hash\":null,\"rows_hash\":\""
                + ROWS_HASH
                + "\",\"truncated\":false,\"description_hash\":\""
                + DESCRIPTION_HASH
                + "\",\"error\":null}],\"duration_ms\":846}");
  }

  /** Each word, and whether the call reached the tool server: the exchange comes before it. */
  static Stream<Arguments> failedCalls() {
    return Stream.of(
        arguments(ConnectorError.EXCHANGE_REFUSED, false),
        arguments(ConnectorError.EXCHANGE_UNREACHABLE, false),
        arguments(ConnectorError.SERVER_UNREACHABLE, true),
        arguments(ConnectorError.SERVER_FAILED, true),
        arguments(ConnectorError.SERVER_ERROR, true),
        arguments(ConnectorError.UNREADABLE, true),
        arguments(ConnectorError.TOO_LARGE, true));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("failedCalls")
  void givenAFailedCall_whenWritten_thenItsWordAndItsArgsWhenSent(
      ConnectorError error, boolean sent) throws Exception {
    // Arrange: the same call through a clear pod and a sealing one; a call that failed at the
    // exchange was never listed either, so it has no description hash
    ConnectorCallLine line =
        failedCall(
            ConnectorCallLine.Tool.failed(
                "read_minute", ARGS, "archive", sent ? DESCRIPTION_HASH : null, error));
    AuditLog sealing = sealing();

    // Act
    new AuditLog(JSON, meters).record(line, null);
    sealing.record(line, KEY);

    // Assert: the word, and nothing of a result; the arguments held when the call was sent, sealed
    // as any call's, and null when it never left the pod: AIsolate cannot know what an outside
    // server ran, only what it was asked
    List<JsonNode> written = audit.events();
    assertThat(written).hasSize(2);
    JsonNode clear = written.get(0).path("tools").get(0);
    assertThat(written.get(0).path("outcome").asString()).isEqualTo("error");
    assertThat(clear.path("error").asString()).isEqualTo(error.json());
    assertThat(List.of("rows", "passages", "rows_hash", "truncated"))
        .allSatisfy(field -> assertThat(clear.get(field).isNull()).as(field).isTrue());
    assertThat(clear.path("data_source").asString()).isEqualTo("archive");
    String sealedLine = audit.lines().get(1);
    assertThat(sealedLine).doesNotContain(ARGUMENT);
    Map<String, String> opened =
        SealOpener.open(JSON.readTree(sealedLine), AuditBackendStub.privateKey());
    if (sent) {
      assertThat(JSON.readTree(JSON.writeValueAsString(ARGS))).isEqualTo(clear.get("args"));
      assertThat(JSON.readTree(opened.get("tools[0].args")).path("id").asString())
          .isEqualTo(ARGUMENT);
    } else {
      assertThat(clear.get("args").isNull()).isTrue();
      assertThat(opened).isEmpty();
    }
  }

  static Stream<Arguments> linesWithoutABorrowerOrAToolServer() {
    return Stream.of(
        refused(
            "a call without a borrower",
            () ->
                call(
                    null,
                    "archive",
                    ConnectorCallLine.Tool.failed(
                        "read_minute", ARGS, "archive", null, ConnectorError.EXCHANGE_REFUSED)),
            IllegalArgumentException.class),
        refused(
            "a call without a tool server",
            () ->
                call(
                    BORROWER,
                    null,
                    ConnectorCallLine.Tool.failed(
                        "read_minute", ARGS, "archive", null, ConnectorError.EXCHANGE_REFUSED)),
            IllegalArgumentException.class),
        refused(
            "a refusal without a borrower",
            () -> connectorRefusal(null, "archive", "role"),
            NullPointerException.class),
        refused(
            "a refusal without a tool server",
            () -> connectorRefusal(BORROWER, null, "role"),
            NullPointerException.class));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("linesWithoutABorrowerOrAToolServer")
  void givenALineWithoutABorrowerOrAToolServer_whenBuilt_thenRefused(
      ThrowingCallable build, Class<? extends RuntimeException> refusal) {
    // Act
    Throwable thrown = catchThrowable(build);

    // Assert: every line a connector writes names both, and the schema has no line without them
    assertThat(thrown).isInstanceOf(refusal);
  }

  static Stream<Arguments> callsTheSchemaHasNoLineFor() {
    ConnectorCallLine.Tool answered = rowsCall().tools().getFirst();
    return Stream.of(
        arguments(named("no call", List.of()), AuditEvent.Outcome.ANSWERED),
        arguments(named("two calls", List.of(answered, answered)), AuditEvent.Outcome.ANSWERED),
        arguments(named("refused", List.of(answered)), AuditEvent.Outcome.REFUSED),
        arguments(named("don't know", List.of(answered)), AuditEvent.Outcome.DONT_KNOW));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("callsTheSchemaHasNoLineFor")
  void givenOtherThanOneAnsweredOrFailedCall_whenBuilt_thenRefused(
      List<ConnectorCallLine.Tool> tools, AuditEvent.Outcome outcome) {
    // Act
    Throwable thrown = catchThrowable(() -> line(BORROWER, "archive", outcome, tools));

    // Assert
    assertThat(thrown).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void givenAConnectorsRefusal_whenWrittenClear_thenToolServerFollowsText() {
    // Arrange: a machine client's token, which a connector refuses whatever its roles
    AuditEvent refusal = connectorRefusal(BORROWER, "archive", "client");

    // Act
    new AuditLog(JSON, meters).record(refusal, null);

    // Assert: tool_server right after text, which follows conversation; the refused call with its
    // arguments alone
    JsonNode line = audit.events().getFirst();
    assertThat(new ArrayList<>(line.propertyNames()))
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
            "borrower",
            "conversation",
            "text",
            "tool_server",
            "question",
            "answer",
            "outcome",
            "reason",
            "tools",
            "evidence",
            "verifiers",
            "figures",
            "grounding",
            "model",
            "duration_ms");
    assertThat(line.path("tool_server").asString()).isEqualTo("archive");
    assertThat(line.path("reason").asString()).isEqualTo("client");
    assertThat(line.path("tools").get(0).path("name").asString()).isEqualTo("search_minutes");
    assertThat(line.path("tools").get(0).path("args").path("id").asString()).isEqualTo(ARGUMENT);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"tester", "internal"})
  void givenAReasonOutsideTheConnectorsFour_whenARefusalIsBuilt_thenRefused(String reason) {
    // Act: a connector is never a draft, so no tester is asked
    Throwable thrown = catchThrowable(() -> connectorRefusal(BORROWER, "archive", reason));

    // Assert: no line the schema refuses, and no label of an open set
    assertThat(thrown).isInstanceOf(IllegalArgumentException.class);
  }

  /**
   * Calls by how far they went. The exchange and the list come before the tool is checked, so the
   * name a call failed there with is the caller's text.
   */
  static Stream<Arguments> callsByHowFarTheyWent() {
    return Stream.of(
        arguments(named("answered", rowsCall()), "search_minutes", "answered"),
        arguments(
            named(
                "failed at the call",
                failedCall(
                    ConnectorCallLine.Tool.failed(
                        "read_minute",
                        ARGS,
                        "archive",
                        DESCRIPTION_HASH,
                        ConnectorError.SERVER_ERROR))),
            "read_minute",
            "error"),
        arguments(
            named(
                "failed at the exchange",
                failedCall(
                    ConnectorCallLine.Tool.failed(
                        "read_minute", ARGS, "archive", null, ConnectorError.EXCHANGE_REFUSED))),
            "none",
            "error"),
        arguments(
            named(
                "failed at the list",
                failedCall(
                    ConnectorCallLine.Tool.failed(
                        "read_minute", null, "archive", null, ConnectorError.SERVER_FAILED))),
            "none",
            "error"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("callsByHowFarTheyWent")
  void givenAConnectorsCall_whenRecorded_thenItsToolLabelsTheCountOnceTheListOfferedIt(
      ConnectorCallLine call, String tool, String outcome) {
    // Arrange
    AuditLog log = new AuditLog(JSON, meters);

    // Act
    log.record(call, null);

    // Assert: a description hash says the list offered the tool, one of the version's, so its name
    // is of a closed set; without one the label is none, and the line alone keeps the name asked
    assertThat(
            meters
                .get(AuditLog.LENDING_CALLS)
                .tags(
                    "airlock",
                    "archive",
                    "version",
                    "v1",
                    "borrower",
                    "workforce-cost",
                    "tool",
                    tool,
                    "outcome",
                    outcome)
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(meters.find(AuditLog.LENDING_CALLS).counters()).hasSize(1);
    assertThat(audit.events().getFirst().path("tools").get(0).path("name").asString())
        .isEqualTo(call.tools().getFirst().name());
  }

  @Test
  void givenAConnectorsCall_whenRecorded_thenCountedAsALendingCall() {
    // Arrange
    AuditLog log = new AuditLog(JSON, meters);

    // Act
    log.record(rowsCall(), null);

    // Assert: once, as any call the lending entry serves, by its borrowing airlock and its tool,
    // each label from a closed set; no door call and no exchange
    Counter lent =
        meters
            .get(AuditLog.LENDING_CALLS)
            .tags(
                "airlock",
                "archive",
                "version",
                "v1",
                "borrower",
                "workforce-cost",
                "tool",
                "search_minutes",
                "outcome",
                "answered")
            .counter();
    assertThat(lent.count()).isEqualTo(1);
    assertThat(lent.getId().getTags())
        .extracting(Tag::getKey)
        .containsExactlyInAnyOrder("airlock", "version", "borrower", "tool", "outcome");
    assertThat(meters.find(AuditLog.LENDING_CALLS).counters()).hasSize(1);
    assertThat(meters.find(AuditLog.DOOR_CALLS).counters()).isEmpty();
    assertThat(meters.find("aisolate.exchanges").counters()).isEmpty();
  }

  @Test
  void givenAConnectorsRefusal_whenRecorded_thenCountedAsALendingRefusal() {
    // Arrange
    AuditLog log = new AuditLog(JSON, meters);

    // Act
    log.record(connectorRefusal(BORROWER, "archive", "client"), null);

    // Assert: as every refusal, and once more by the borrowing airlock, as any lent call's
    assertThat(
            meters
                .get("aisolate.refusals")
                .tags("airlock", "archive", "version", "v1", "reason", "client")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(
            meters
                .get(AuditLog.LENDING_REFUSALS)
                .tags(
                    "airlock",
                    "archive",
                    "version",
                    "v1",
                    "borrower",
                    "workforce-cost",
                    "reason",
                    "client")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(meters.find(AuditLog.LENDING_CALLS).counters()).isEmpty();
  }

  /** As the pod's own mapper builds the line: nothing configured. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The stub's key, which the backend would answer for the asker. */
  private static final SealingKey KEY =
      SealingKey.of(AuditBackendStub.KEY_ID, AuditBackendStub.publicKey());

  /** The airlock {@code workforce-cost} of the space {@code planning}, as its pod stated v1. */
  private static final Borrower BORROWER = new Borrower("planning", "workforce-cost", "v1");

  private static final String ARGUMENT = "m-2026-118";

  private static final Map<String, Object> ARGS = Map.of("id", ARGUMENT);

  private static final String ROWS_HASH =
      "4e36d920a26b84b85225b76477888b0008131661ad478417ea4bf77f77506ef2";

  private static final String DESCRIPTION_HASH =
      "7be544fcdc4d6f3c2c7d4a2619d6767e2f134b67bad40a0af2cd60fb22c96880";

  /** The connector {@code records/archive/v1} answered three rows to its borrower. */
  private static ConnectorCallLine rowsCall() {
    return line(
        BORROWER,
        "archive",
        AuditEvent.Outcome.ANSWERED,
        List.of(
            ConnectorCallLine.Tool.rows(
                "search_minutes",
                Map.of("query", "hiring plan"),
                "archive",
                3,
                ROWS_HASH,
                false,
                DESCRIPTION_HASH)));
  }

  private static ConnectorCallLine failedCall(ConnectorCallLine.Tool tool) {
    return call(BORROWER, "archive", tool);
  }

  private static ConnectorCallLine call(
      Borrower borrower, String toolServer, ConnectorCallLine.Tool tool) {
    return line(borrower, toolServer, AuditEvent.Outcome.ERROR, List.of(tool));
  }

  private static ConnectorCallLine line(
      Borrower borrower,
      String toolServer,
      AuditEvent.Outcome outcome,
      List<ConnectorCallLine.Tool> tools) {
    return new ConnectorCallLine(
        Instant.parse("2026-12-11T09:14:23.506Z"),
        "b2f0c07bb4e99bf29e72dbcd85d75c07",
        "records",
        "archive",
        "v1",
        "d40aae5b6ef2",
        "eric@example.com",
        "workforce-chat",
        borrower,
        toolServer,
        outcome,
        tools,
        846);
  }

  private static AuditEvent connectorRefusal(Borrower borrower, String toolServer, String reason) {
    return AuditEvent.connectorRefusal(
        Instant.parse("2026-12-11T09:18:45.093Z"),
        "18c008b8ab9bb9f923f26537616b811c",
        "records",
        "archive",
        "v1",
        "d40aae5b6ef2",
        "c1599503-be4d-4391-8beb-2c40ae25d469",
        "workforce-agent",
        borrower,
        toolServer,
        "search_minutes",
        ARGS,
        reason,
        2);
  }

  private static Arguments refused(
      String name, Supplier<?> build, Class<? extends RuntimeException> refusal) {
    return arguments(named(name, (ThrowingCallable) build::get), refusal);
  }

  /** A pod with an ingest whose sink never sends: what it writes is on stdout and in its buffer. */
  private AuditLog sealing() throws Exception {
    Path token = Files.writeString(dir.resolve("token"), "the-ingest-token\n");
    Files.createDirectories(dir.resolve("buffer"));
    AuditSink sink =
        new AuditSink(
            URI.create("http://127.0.0.1:9/v1/audit/events"),
            token,
            dir.resolve("buffer"),
            1024 * 1024,
            true,
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            meters);
    AuditKeys keys =
        new AuditKeys(
            URI.create("http://127.0.0.1:9/v1/audit/keys"), token, InstantSource.system());
    return new AuditLog(JSON, meters, sink, true, keys, true, AuditText.SEALED);
  }
}
