package com.reportix.aisolate.airlock.domain.chat.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.config.AuditText;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.crypto.BadPaddingException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class GatewayLineTest {

  /** The caller's words, the tool it offered, the model's answer and an argument it chose. */
  static final String PROMPT = "Which meeting room is free on Friday afternoon?";

  static final String CALLERS_TOOL = "find_free_rooms";
  static final String ANSWER = "Room Kestrel is free after two o'clock.";
  static final String ARGUMENT = "kestrel-wing-north";

  /** When the gateway began admitting the request. */
  static final Instant ASKED = Instant.parse("2026-12-04T09:30:12.345Z");

  static final String TRACE_ID = "9f2c4e6a8b0d4f1e3a5c7e9b1d3f5a7c";

  /** The stub's key, which the backend would answer for the person. */
  static final SealingKey KEY =
      SealingKey.of(AuditBackendStub.KEY_ID, AuditBackendStub.publicKey());

  /** As the pod's own mapper builds the line: nothing configured. */
  static final JsonMapper JSON = JsonMapper.builder().build();

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @TempDir Path dir;

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  static Stream<Arguments> lines() {
    return Stream.of(
        arguments(
            named("the request line", request()),
            "request",
            List.of(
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
                "sealed")),
        arguments(
            named("the answer line", answer()),
            "answer",
            List.of(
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
                "outcome",
                "status",
                "tool_call_count",
                "answer_bytes",
                "duration_ms",
                "sealed")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lines")
  void givenAGatewayLine_whenRecorded_thenTheBufferHoldsItSealedInItsOrder(
      GatewayLine line, String text, List<String> keys) throws Exception {
    // Arrange
    AuditLog log = sealing();

    // Act
    record(log, line);

    // Assert: the readable fields in their order, text after client, the text in sealed alone
    // and opening to the value given
    assertThat(buffered()).hasSize(1);
    String stored = buffered().getFirst();
    assertThat(stored).doesNotContain(PROMPT, CALLERS_TOOL, ANSWER, ARGUMENT);
    JsonNode written = JSON.readTree(stored);
    assertThat(names(written)).isEqualTo(keys);
    assertThat(written.path("text").asString()).isEqualTo("sealed");
    assertThat(written.has(text)).isFalse();
    assertThat(names(written.path("sealed").path("parts"))).containsExactly(text, "tools");
    assertThat(written.path("sealed").path("parts").path("tools")).isEmpty();
    Map<String, String> opened = SealOpener.open(written, AuditBackendStub.privateKey());
    assertThat(opened.keySet()).containsExactly(text);
    assertThat(JSON.readTree(opened.get(text))).isEqualTo(textOf(line));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lines")
  void givenAGatewayLine_whenRecorded_thenStdoutPrintsTheStoredLineWithItsPartDigested(
      GatewayLine line, String text, List<String> keys) throws Exception {
    // Arrange
    AuditLog log = sealing();

    // Act
    record(log, line);

    // Assert: the stored line, the readable fields in the same order, but its part's nonce and
    // ciphertext replaced by the SHA-256 of the ciphertext as stored
    assertThat(audit.lines()).hasSize(1);
    String printed = audit.lines().getFirst();
    assertThat(printed).doesNotContain(PROMPT, CALLERS_TOOL, ANSWER, ARGUMENT, "\"n\"", "\"c\"");
    JsonNode stdout = JSON.readTree(printed);
    JsonNode stored = JSON.readTree(buffered().getFirst());
    assertThat(names(stdout)).isEqualTo(keys);
    assertThat(names(stdout.path("sealed"))).isEqualTo(names(stored.path("sealed")));
    JsonNode part = stdout.path("sealed").path("parts").path(text);
    assertThat(names(part)).containsExactly("sha256");
    assertThat(part.path("sha256").asString())
        .isEqualTo(sha256(stored.path("sealed").path("parts").path(text).path("c").asString()));
    ObjectNode expected = (ObjectNode) stored.deepCopy();
    ((ObjectNode) expected.path("sealed").path("parts")).set(text, part);
    assertThat(stdout).isEqualTo(expected);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lines")
  void givenADevelopmentInstall_whenAGatewayLineIsRecordedWithoutAKey_thenItIsInClearEverywhere(
      GatewayLine line, String text, List<String> keys) throws Exception {
    // Arrange: an ingest and platform.audit.text clear, so the pod asked for no key
    AuditLog log = clearInstall();

    // Act
    record(log, line, null);

    // Assert: the readable fields in the sealed line's order, text after client saying clear, and
    // the line's text in sealed's place, as written; the same line on stdout, no digest of it
    assertThat(buffered()).hasSize(1);
    String stored = buffered().getFirst();
    JsonNode written = JSON.readTree(stored);
    List<String> clearKeys = new ArrayList<>(keys);
    clearKeys.set(clearKeys.indexOf("sealed"), text);
    assertThat(names(written)).isEqualTo(clearKeys);
    assertThat(written.path("text").asString()).isEqualTo("clear");
    assertThat(written.get(text)).isEqualTo(textOf(line));
    assertThat(audit.lines()).containsExactly(stored);
    assertThat(meters.counter(AuditLog.DROPPED).count()).isZero();
  }

  @Test
  void givenTheRequestLinesSeal_whenPutOnItsAnswerLine_thenItDoesNotOpen() throws Exception {
    // Arrange: one request's two lines, its call ending in the millisecond it began. They share
    // the trace id, the identifiers and the key, so only their ts tells the additional
    // authenticated data of the request line's part from that of the same part on the answer line
    AuditLog log = sealing();
    log.record(request(), KEY);
    log.record(answer(GatewayLine.answerTs(ASKED, ASKED.plusNanos(400_000))), KEY);
    byte[] privateKey = AuditBackendStub.privateKey();
    ObjectNode requestLine = (ObjectNode) JSON.readTree(buffered().get(0));
    ObjectNode answerLine = (ObjectNode) JSON.readTree(buffered().get(1));
    answerLine.set("sealed", requestLine.get("sealed").deepCopy());
    // With the request line's ts it opens: nothing but the ts stops it
    ObjectNode atTheRequestsTs = answerLine.deepCopy().put("ts", requestLine.get("ts").asString());
    assertThat(SealOpener.open(atTheRequestsTs, privateKey)).containsOnlyKeys("request");

    // Act
    Throwable thrown = catchThrowable(() -> SealOpener.open(answerLine, privateKey));

    // Assert: refused by the cipher
    assertThat(thrown).isInstanceOf(BadPaddingException.class);
  }

  static Stream<Arguments> ends() {
    return Stream.of(
        arguments(
            named("in the same millisecond", "2026-12-04T09:30:12.345900Z"),
            "2026-12-04T09:30:12.345Z",
            "2026-12-04T09:30:12.346Z"),
        arguments(
            named("at the same instant", "2026-12-04T09:30:12.345Z"),
            "2026-12-04T09:30:12.345Z",
            "2026-12-04T09:30:12.346Z"),
        arguments(
            named(
                "in the same millisecond as a request begun within one",
                "2026-12-04T09:30:12.345800Z"),
            "2026-12-04T09:30:12.345600Z",
            "2026-12-04T09:30:12.346Z"),
        arguments(
            named("in the next millisecond", "2026-12-04T09:30:12.346100Z"),
            "2026-12-04T09:30:12.345Z",
            "2026-12-04T09:30:12.346Z"),
        arguments(
            named("later", "2026-12-04T09:30:14.002750Z"),
            "2026-12-04T09:30:12.345Z",
            "2026-12-04T09:30:14.002Z"),
        arguments(
            named("before the request, the clock set back", "2026-12-04T09:30:12.100Z"),
            "2026-12-04T09:30:12.345Z",
            "2026-12-04T09:30:12.346Z"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("ends")
  void givenTheEndOfACall_whenItsAnswerLinesTsIsTaken_thenALaterMillisecondThanTheRequestLines(
      String end, String requestTs, String expected) {
    // Act
    Instant ts = GatewayLine.answerTs(Instant.parse(requestTs), Instant.parse(end));

    // Assert: the millisecond, never the request line's own
    assertThat(ts).isEqualTo(Instant.parse(expected));
    assertThat(ts).isAfter(request(Instant.parse(requestTs)).ts());
  }

  @Test
  void givenTheFactoriesOfTheTwoLines_whenUsed_thenEachLinesEventAndTsToTheMillisecond() {
    // Arrange
    Instant withinAMillisecond = ASKED.plusNanos(654_321);

    // Act
    GatewayLine.Request request = request(withinAMillisecond);
    GatewayLine.Answer answer = answer(withinAMillisecond);

    // Assert: the additional authenticated data binds ts as written, to the millisecond
    assertThat(request.event()).isEqualTo("gateway_request");
    assertThat(answer.event()).isEqualTo("gateway_answer");
    assertThat(request.ts()).isEqualTo(ASKED);
    assertThat(answer.ts()).isEqualTo(ASKED);
  }

  static Stream<Arguments> linesTheSchemaRefuses() {
    GatewayLine.Request r = request();
    GatewayLine.Answer a = answer();
    return Stream.of(
        refused(
            "a request line of the answer's event",
            "event",
            () ->
                new GatewayLine.Request(
                    r.ts(),
                    "gateway_answer",
                    r.traceId(),
                    r.space(),
                    r.airlock(),
                    r.version(),
                    r.revision(),
                    r.user(),
                    r.client(),
                    r.assertedBy(),
                    r.model(),
                    r.stream(),
                    r.messageCount(),
                    r.toolCount(),
                    r.requestBytes(),
                    r.request())),
        refused(
            "an answer line of the request's event",
            "event",
            () ->
                new GatewayLine.Answer(
                    a.ts(),
                    "gateway_request",
                    a.traceId(),
                    a.space(),
                    a.airlock(),
                    a.version(),
                    a.revision(),
                    a.user(),
                    a.client(),
                    a.assertedBy(),
                    a.model(),
                    a.stream(),
                    a.outcome(),
                    a.status(),
                    a.toolCallCount(),
                    a.answerBytes(),
                    a.durationMs(),
                    a.answer())),
        refused(
            "a request line without a space",
            "space",
            () ->
                GatewayLine.Request.of(
                    r.ts(),
                    r.traceId(),
                    null,
                    r.airlock(),
                    r.version(),
                    r.revision(),
                    r.user(),
                    r.client(),
                    r.assertedBy(),
                    r.model(),
                    r.stream(),
                    r.messageCount(),
                    r.toolCount(),
                    r.requestBytes(),
                    r.request())),
        refused(
            "a request line without a request",
            "request",
            () ->
                GatewayLine.Request.of(
                    r.ts(),
                    r.traceId(),
                    r.space(),
                    r.airlock(),
                    r.version(),
                    r.revision(),
                    r.user(),
                    r.client(),
                    r.assertedBy(),
                    r.model(),
                    r.stream(),
                    r.messageCount(),
                    r.toolCount(),
                    r.requestBytes(),
                    null)),
        refused(
            "an answer line without an outcome",
            "outcome",
            () -> answer(a.ts(), null, 200, a.answer(), a.model())),
        refused(
            "an answer line without a model",
            "model",
            () -> answer(a.ts(), GatewayLine.Outcome.ANSWERED, 200, a.answer(), null)),
        refused(
            "a model without an id",
            "id",
            () -> new GatewayLine.AnsweredModel(null, "qwen3.6:27b-q4_K_M", "ollama", 1, 1)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("linesTheSchemaRefuses")
  void givenAFieldTheSchemaRequires_whenMissing_thenTheLineIsRefusedNamingIt(
      Supplier<Object> made, String field) {
    // Act
    Throwable thrown = catchThrowable(made::get);

    // Assert: refused when made, so no line the backend would refuse reaches the buffer
    assertThat(thrown).isInstanceOfAny(IllegalArgumentException.class, NullPointerException.class);
    assertThat(thrown).hasMessageContaining(field);
  }

  private static Arguments refused(String name, String field, Supplier<Object> made) {
    return arguments(named(name, made), field);
  }

  /** A pod with an ingest: its sink never sends (nothing started), so the buffer keeps the line. */
  private AuditLog sealing() throws IOException {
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

  /**
   * A pod of a development install: an ingest and {@code platform.audit.text} clear, no keys. Its
   * sink never sends (nothing started), so the buffer keeps the line.
   */
  private AuditLog clearInstall() throws IOException {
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

  static void record(AuditLog log, GatewayLine line) {
    record(log, line, KEY);
  }

  static void record(AuditLog log, GatewayLine line, SealingKey key) {
    switch (line) {
      case GatewayLine.Request request -> log.record(request, key);
      case GatewayLine.Answer answer -> log.record(answer, key);
    }
  }

  private static JsonNode textOf(GatewayLine line) {
    return switch (line) {
      case GatewayLine.Request request -> request.request();
      case GatewayLine.Answer answer -> answer.answer();
    };
  }

  static GatewayLine.Request request() {
    return request(ASKED);
  }

  /** A person's own request, nobody asserting it: a chat completion with a system message. */
  static GatewayLine.Request request(Instant ts) {
    return request(ts, "elena@example.com", "acme-notebook", null);
  }

  static GatewayLine.Request request(Instant ts, String user, String client, String assertedBy) {
    return GatewayLine.Request.of(
        ts,
        TRACE_ID,
        "acme",
        "models",
        "v1",
        "4c8e2a6f0b3d",
        user,
        client,
        assertedBy,
        new GatewayLine.Model("qwen", "qwen3.6:27b-q4_K_M", "ollama"),
        false,
        2,
        1,
        301,
        JSON.readTree(
            """
            {"model":"qwen","messages":[{"role":"system","content":"Be brief."},\
            {"role":"user","content":"%s"}],"temperature":0.2,\
            "tools":[{"type":"function","function":{"name":"%s","parameters":{"type":"object"}}}]}
            """
                .formatted(PROMPT, CALLERS_TOOL)));
  }

  static GatewayLine.Answer answer() {
    return answer(GatewayLine.answerTs(ASKED, ASKED.plusMillis(1657)));
  }

  static GatewayLine.Answer answer(Instant ts) {
    return answer(
        ts,
        GatewayLine.Outcome.ANSWERED,
        200,
        assistantMessage(),
        new GatewayLine.AnsweredModel("qwen", "qwen3.6:27b-q4_K_M", "ollama", 120, 18));
  }

  static GatewayLine.Answer answer(
      Instant ts,
      GatewayLine.Outcome outcome,
      Integer status,
      JsonNode message,
      GatewayLine.AnsweredModel model) {
    return GatewayLine.Answer.of(
        ts,
        TRACE_ID,
        "acme",
        "models",
        "v1",
        "4c8e2a6f0b3d",
        "elena@example.com",
        "acme-notebook",
        null,
        model,
        false,
        outcome,
        status,
        message == null ? 0 : message.path("tool_calls").size(),
        message == null ? 0 : 214,
        1657,
        message);
  }

  /** The assistant's message as delivered: its text and the tool call it asked for. */
  static JsonNode assistantMessage() {
    return JSON.readTree(
        """
        {"role":"assistant","content":"%s","tool_calls":[{"id":"call_1","type":"function",\
        "function":{"name":"%s","arguments":"{\\"wing\\":\\"%s\\"}"}}]}
        """
            .formatted(ANSWER, CALLERS_TOOL, ARGUMENT));
  }

  static List<String> names(JsonNode object) {
    return new ArrayList<>(object.propertyNames());
  }

  static String sha256(String text) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }
}
