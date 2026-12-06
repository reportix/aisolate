package com.reportix.aisolate.airlock.domain.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.airlock.AuditUnavailableException;
import com.reportix.aisolate.airlock.domain.airlock.GatewayAdmission;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditKeys;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditSink;
import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine;
import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.AuditText;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Decision 10 with a real trail: a request line the buffer did not keep refuses the request when
 * the pod fails closed, and otherwise lets the call go ahead, its drop counted as an airlock's is.
 * The endpoint's own cases are GatewayForwardIntegrationTest's.
 */
class GatewayServiceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The key the backend would answer for the person. */
  private static final SealingKey KEY =
      SealingKey.of(AuditBackendStub.KEY_ID, AuditBackendStub.publicKey());

  private static final AirlockDefinition GATEWAY =
      new AirlockDefinition(
          "forward-models",
          "v1",
          "",
          "r-5d2c8a91",
          "hr-acme",
          "Forward models",
          new AirlockDocument.Access(List.of(), List.of()),
          null,
          List.of(),
          List.of(),
          List.of(),
          null,
          TestAirlocks.NO_HANDLERS,
          false,
          List.of(),
          new AirlockVersionDocument.Gateway(List.of("granite"), List.of()));

  private static final String ANSWER =
      """
      {"id":"chatcmpl-1","object":"chat.completion","created":1,"model":"granite4.1:8b",
       "choices":[{"index":0,"message":{"role":"assistant","content":"Kestrel is free."},
        "finish_reason":"stop"}],"usage":{"prompt_tokens":9,"completion_tokens":4}}\
      """;

  @TempDir Path dir;

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  /** The calls that reached the model's route. */
  private final List<GatewayCall> calls = new ArrayList<>();

  /** The statuses the caller was sent. */
  private final List<Integer> sent = new ArrayList<>();

  @Test
  void
      givenARequestLineTheBufferDidNotKeep_whenNotFailingClosed_thenTheCallGoesAheadAndTheDropCounted()
          throws Exception {
    // Arrange: the buffer's directory is gone, so the disk refuses every line
    GatewayService service = service(false);

    // Act
    service.complete(admission(), KEY, request(), caller());

    // Assert: the model was called and the caller answered; the request line and the answer
    // line were both dropped, and both counted
    assertThat(calls).hasSize(1);
    assertThat(sent).containsExactly(200);
    assertThat(meters.counter(AuditLog.DROPPED).count()).isEqualTo(2);
    assertThat(
            meters
                .counter(
                    AuditLog.GATEWAY_REQUESTS,
                    "airlock",
                    "forward-models",
                    "version",
                    "v1",
                    "model",
                    "granite",
                    "outcome",
                    "answered")
                .count())
        .isEqualTo(1);
  }

  @Test
  void givenARequestLineTheBufferDidNotKeep_whenFailingClosed_thenRefusedBeforeTheModelIsCalled()
      throws Exception {
    // Arrange
    GatewayService service = service(true);

    // Act
    Throwable thrown =
        catchThrowable(() -> service.complete(admission(), KEY, request(), caller()));

    // Assert: nothing reaches a model before it is recorded, and no answer line follows
    assertThat(thrown).isInstanceOf(AuditUnavailableException.class);
    assertThat(calls).isEmpty();
    assertThat(sent).isEmpty();
    assertThat(meters.counter(AuditLog.DROPPED).count()).isEqualTo(1);
  }

  /**
   * A body as deep as the gateway takes: its request line, a level deeper, is built, sealed and
   * kept, so the call goes ahead even failing closed.
   */
  @Test
  void
      givenABodyNestedToTheGatewaysDepth_whenCompletedFailingClosed_thenItsLineKeptAndTheModelCalled()
          throws Exception {
    // Arrange: a buffer the disk takes
    Files.createDirectories(dir.resolve("buffer"));
    GatewayService service = service(true, dir.resolve("buffer"));
    int inner = GatewayRequest.MAX_DEPTH - 5;
    String body =
        "{\"model\":\"granite\",\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"}],"
            + "\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"f\",\"parameters\":"
            + "{\"a\":".repeat(inner)
            + "{}"
            + "}".repeat(inner)
            + "}}]}";

    // Act
    service.complete(admission(), KEY, request(body), caller());

    // Assert: both lines in the buffer, none dropped
    assertThat(calls).hasSize(1);
    assertThat(meters.counter(AuditLog.DROPPED).count()).isZero();
    try (Stream<Path> files = Files.list(dir.resolve("buffer"))) {
      assertThat(files.map(file -> JSON.readTree(file.toFile()).path("event").asString()))
          .containsExactlyInAnyOrder("gateway_request", "gateway_answer");
    }
  }

  /** A sealing pod's trail whose buffer the disk refuses, and granite's route, which answers. */
  private GatewayService service(boolean failClosed) throws IOException {
    return service(failClosed, dir.resolve("gone"));
  }

  /** A sealing pod's trail buffered in that directory, and granite's route, which answers. */
  private GatewayService service(boolean failClosed, Path buffer) throws IOException {
    Path token = Files.writeString(dir.resolve("token"), "the-ingest-token\n");
    AuditSink refusing =
        new AuditSink(
            URI.create("http://127.0.0.1:9/v1/audit/events"),
            token,
            buffer,
            1024 * 1024,
            failClosed,
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            meters);
    AuditKeys keys =
        new AuditKeys(
            URI.create("http://127.0.0.1:9/v1/audit/keys"), token, InstantSource.system());
    AuditLog auditLog =
        new AuditLog(JSON, meters, refusing, false, keys, failClosed, AuditText.SEALED);
    ModelRoute granite =
        (call, relay) -> {
          calls.add(call);
          relay.answer((ObjectNode) JSON.readTree(ANSWER), ANSWER.getBytes(StandardCharsets.UTF_8));
          return new Ending(GatewayLine.Outcome.ANSWERED, 200);
        };
    return new GatewayService(
        Map.of(
            "granite",
            new GatewayService.Route(
                new GatewayLine.Model("granite", "granite4.1:8b", "ollama"), granite)),
        auditLog,
        new ExchangeTracing(ObservationRegistry.NOOP),
        JSON,
        failClosed,
        4096,
        Duration.ofMinutes(8),
        Duration.ofSeconds(90));
  }

  private static GatewayAdmission.Admission admission() {
    Asker eric = Asker.ofToken("u-1", "eric@example.com", "acme-chat");
    return new GatewayAdmission.Admission(GATEWAY, eric, eric, KEY, Instant.now());
  }

  private static GatewayRequest request() {
    return request(
        "{\"model\":\"granite\",\"messages\":[{\"role\":\"user\",\"content\":\"Which room?\"}]}");
  }

  private static GatewayRequest request(String body) {
    return GatewayRequest.parse(
        body.getBytes(StandardCharsets.UTF_8),
        1_048_576,
        List.of("granite"),
        id -> AirlockVersionDocument.OLLAMA);
  }

  private CallerChannel caller() {
    return new CallerChannel() {
      @Override
      public boolean json(int status, byte[] body) {
        sent.add(status);
        return true;
      }

      @Override
      public boolean openStream() {
        throw new AssertionError("a plain answer opens no stream");
      }

      @Override
      public boolean event(String data) {
        throw new AssertionError("a plain answer sends no event");
      }
    };
  }
}
