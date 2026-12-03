package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A pod with an ingest, as the controller renders it: every audit line leaves it sealed with the
 * asker's key, on stdout, in the buffer and to the backend, while the caller still gets the whole
 * answer. The backend is a stub with a key pair of its own, so the test opens what the pod sealed.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(
    initializers = {
      AirlockTestConfig.class,
      ChatEndpointSecurityTest.Documents.class,
      SealedChatIntegrationTest.Ingest.class
    })
@Import({ChatEndpointSecurityTest.Stubs.class, SealedChatIntegrationTest.Clock.class})
@ExtendWith(OutputCaptureExtension.class)
class SealedChatIntegrationTest {

  private static final String QUESTION = "What does the walrus clause say?";
  private static final String ANSWER = "The walrus clause gives three months.";
  private static final String ARGUMENT = "walrus-clause";

  /** The backend's ingest port: it outlives each test, as the Spring context does. */
  static final AuditBackendStub BACKEND = AuditBackendStub.start();

  /** The pod's clock for its key cache, which each test moves past the hour. */
  static final AtomicReference<Instant> NOW =
      new AtomicReference<>(Instant.parse("2026-12-03T10:00:00Z"));

  private static final Path POD = podDirectory();

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The ingest's URL, the version's ingest token and the buffer, as the controller mounts them. */
  static final class Ingest
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(
              "aisolate.audit.url=" + BACKEND.ingestUrl(),
              "aisolate.audit.token-file=" + POD.resolve("token"),
              "aisolate.audit.buffer-dir=" + POD.resolve("buffer"))
          .applyTo(context);
    }
  }

  @TestConfiguration
  static class Clock {
    @Bean
    InstantSource auditKeysClock() {
      return NOW::get;
    }
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired ScriptedChatModel model;

  @BeforeEach
  void reset() {
    model.reset();
    BACKEND.reset();
    // Every test asks for its key afresh: what was cached an hour ago is not kept
    NOW.set(NOW.get().plus(Duration.ofDays(1)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"text/event-stream", "application/json"})
  void givenAnIngest_whenAPersonAsks_thenNoTextLeavesInClear(String accept, CapturedOutput log)
      throws Exception {
    // Arrange: one tool call with a known argument, then a known sentence
    script();

    // Act
    HttpResponse<String> response = chat(accept);

    // Assert: the caller gets everything; the trail, the backend and the pod's log get nothing
    assertThat(response.statusCode()).isEqualTo(200);
    if (accept.equals("application/json")) {
      assertThat(JSON.readTree(response.body()).path("answer").asString()).isEqualTo(ANSWER);
    } else {
      assertThat(response.body()).contains(ANSWER).contains(ARGUMENT).contains("\"type\":\"done\"");
    }
    assertThat(audit.lines()).hasSize(1);
    String received = receivedLineOf(audit.events().getFirst().path("trace_id").asString());
    // The pod's stdout is what the capture holds: the trail's line is on it
    assertThat(log.getAll()).contains(audit.lines().getFirst());
    assertThat(List.of(received, audit.lines().getFirst(), log.getAll()))
        .allSatisfy(text -> assertThat(text).doesNotContain(QUESTION, ANSWER, ARGUMENT));
    Map<String, String> opened =
        SealOpener.open(JSON.readTree(received), AuditBackendStub.privateKey());
    assertThat(JSON.readTree(opened.get("question")).asString()).isEqualTo(QUESTION);
    assertThat(JSON.readTree(opened.get("answer")).asString()).isEqualTo(ANSWER);
    assertThat(JSON.readTree(opened.get("tools[0].args")).path("entity").asString())
        .isEqualTo(ARGUMENT);
  }

  @Test
  void givenTheIngestAway_whenAPersonAsks_thenTheBufferedFileIsSealed() throws Exception {
    // Arrange
    BACKEND.answerIngest(503);
    script();

    try {
      // Act
      HttpResponse<String> response = chat("application/json");

      // Assert: the line waits on the pod's disk, sealed like every other copy
      assertThat(response.statusCode()).isEqualTo(200);
      String traceId = JSON.readTree(response.body()).path("trace_id").asString();
      String buffered = bufferedLineOf(traceId).orElseThrow();
      assertThat(buffered).doesNotContain(QUESTION, ANSWER, ARGUMENT);
      assertThat(JSON.readTree(buffered).path("text").asString()).isEqualTo("sealed");
    } finally {
      // The next test's line is not held behind this one
      BACKEND.answerIngest(201);
      await().atMost(Duration.ofSeconds(60)).until(() -> buffered().isEmpty());
    }
  }

  @Test
  void givenTheKeyEndpointDownAfterAdmission_whenTheExchangeEnds_thenItsLineIsSealedAndKept()
      throws Exception {
    // Arrange: the key endpoint answers admission alone, and while the model is asked the cached
    // key expires, so a line that asked for its key again would find none
    BACKEND.failKeysFrom(2);
    script();
    model.onCall(() -> NOW.set(NOW.get().plus(Duration.ofDays(1))));

    // Act
    HttpResponse<String> response = chat("application/json");

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    String traceId = JSON.readTree(response.body()).path("trace_id").asString();
    JsonNode received = JSON.readTree(receivedLineOf(traceId));
    assertThat(received.path("text").asString()).isEqualTo("sealed");
    assertThat(SealOpener.open(received, AuditBackendStub.privateKey())).containsKey("question");
    assertThat(BACKEND.keyRequests()).hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"text/event-stream", "application/json"})
  void givenTheKeyEndpointDown_whenAPersonAsks_then503AndTheModelIsNotCalled(String accept) {
    // Arrange: failing closed, the install's default
    BACKEND.failKeysFrom(1);
    script();

    // Act
    HttpResponse<String> response = chat(accept);

    // Assert: refused before the exchange, the stream not yet opened, so nothing to keep
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("audit unavailable");
    assertThat(model.prompts()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  private void script() {
    model
        .toolCall("read_records", "{\"entity\":\"" + ARGUMENT + "\"}")
        .answer("{\"text\":\"" + ANSWER + "\",\"figures\":[],\"quotes\":[],\"dont_know\":false}");
  }

  private HttpResponse<String> chat(String accept) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:"
                        + port
                        + "/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/chat"))
            .header("Content-Type", "application/json")
            .header("Accept", accept)
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    JSON.writeValueAsString(Map.of("message", QUESTION))));
    return Http.send(Http.bearer(request, Tokens.forUser("eric", "password")).build());
  }

  /** The line the ingest took for this exchange, once the pod's sender has handed it over. */
  private static String receivedLineOf(String traceId) {
    await()
        .atMost(Duration.ofSeconds(60))
        .until(() -> BACKEND.received().stream().anyMatch(line -> traceOf(line).equals(traceId)));
    return BACKEND.received().stream()
        .filter(line -> traceOf(line).equals(traceId))
        .findFirst()
        .orElseThrow();
  }

  private static Optional<String> bufferedLineOf(String traceId) {
    return buffered().stream().filter(line -> traceOf(line).equals(traceId)).findFirst();
  }

  private static List<String> buffered() {
    try (Stream<Path> files = Files.list(POD.resolve("buffer"))) {
      return files
          .filter(file -> file.getFileName().toString().endsWith(".json"))
          .map(SealedChatIntegrationTest::read)
          .flatMap(Optional::stream)
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** None when the sender took it between the listing and the read. */
  private static Optional<String> read(Path file) {
    try {
      return Optional.of(Files.readString(file));
    } catch (NoSuchFileException taken) {
      return Optional.empty();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String traceOf(String line) {
    return JSON.readTree(line).path("trace_id").asString();
  }

  private static Path podDirectory() {
    try {
      Path pod = Files.createTempDirectory("aisolate-sealing-pod");
      Files.writeString(pod.resolve("token"), "the-ingest-token\n");
      return pod;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
