package com.reportix.aisolate.airlock.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.OpenAiStub;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/audit/text-mode.json} on a gateway's pod: a gateway follows the
 * install's audit text mode exactly as an airlock pod does, so each case holds of its request, its
 * answer and its refusal lines as it holds of an exchange's line. Each case starts a gateway's pod
 * of its own, as the controller renders one, against a stub of the backend's ingest port and a
 * model server that answers with the case's marker too. Java alone: the Python airlock refuses a
 * gateway.
 *
 * <p>One difference, by design: a gateway needs the backend, which keeps its lines whole, so a
 * gateway's pod without an ingest answers 503 and writes no line, whatever the setting, where an
 * airlock pod writes clear lines to stdout.
 */
@ExtendWith(OutputCaptureExtension.class)
class GatewayAuditTextConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode TEXT_MODE = read();
  private static final String QUESTION = TEXT_MODE.path("question").asString();

  /** A token of the question that no other text of the run holds, looked for in its place. */
  private static final String MARKER = TEXT_MODE.path("marker").asString();

  /** The model's answer holds the marker too, so the answer line is looked for as the request's. */
  private static final String ANSWER = "Clause " + MARKER + " asks for three months' notice.";

  private static final String VARIABLE = "AISOLATE_AUDIT_TEXT";

  /** The backend's ingest port and the gateway's model server, for every case alike. */
  private static final AuditBackendStub BACKEND = AuditBackendStub.start();

  private static final OpenAiStub MODEL = OpenAiStub.start();

  /** Attached once the pod has started, which sets logging up afresh. */
  private final AuditCapture audit = new AuditCapture();

  /** The pod's own disk: its ingest token and its buffer. */
  @TempDir Path pod;

  @BeforeEach
  void reset() throws IOException {
    BACKEND.reset();
    MODEL.reset();
    Files.writeString(pod.resolve("token"), "the-ingest-token\n");
  }

  @AfterAll
  static void stopTheStubs() {
    BACKEND.close();
    MODEL.close();
  }

  static Stream<Arguments> cases() {
    return TEXT_MODE
        .path("cases")
        .valueStream()
        .map(c -> arguments(named(c.path("id").asString(), c)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenAnInstallsMode_whenAGatewayIsAsked_thenItsLinesAndWhereTheQuestionIs(
      JsonNode c, CapturedOutput stdout) {
    // Arrange
    JsonNode expect = c.path("expect");
    if (expect.has("start")) {
      // Act
      Throwable refused = catchThrowable(() -> start(c).close());

      // Assert: refused as an airlock pod's start is, naming the setting as written
      assertThat(refused)
          .rootCause()
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(expect.path("start").asString());
      return;
    }
    try (ConfigurableApplicationContext started = start(c)) {
      int port = started.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
      String eric = Tokens.forUser("eric", "password");
      String ivy = Tokens.forUser("ivy", "password");
      MODEL.answer(answer(), answer());
      audit.attach();
      try {
        if (!c.path("ingest").asBoolean()) {
          // Act
          HttpResponse<String> response = ask(port, eric);

          // Assert: no backend to keep its lines, so no model, no key, no line
          assertThat(response.statusCode()).as(response.body()).isEqualTo(503);
          assertThat(MODEL.requests()).isEmpty();
          assertThat(BACKEND.keyRequests()).isEmpty();
          assertThat(audit.lines()).isEmpty();
          assertThat(stdout.getAll()).doesNotContain(MARKER);
          return;
        }

        // Act: the ingest takes a call's two lines and a refusal's; with it away (503) a second
        // call's two lines wait in the buffer
        assertThat(ask(port, eric).statusCode()).isEqualTo(200);
        await()
            .atMost(Duration.ofSeconds(60))
            .until(() -> BACKEND.received().size() == 2 && buffered().isEmpty());
        assertThat(ask(port, ivy).statusCode()).isEqualTo(403);
        await()
            .atMost(Duration.ofSeconds(60))
            .until(() -> BACKEND.received().size() == 3 && buffered().isEmpty());
        BACKEND.answerIngest(503);
        assertThat(ask(port, eric).statusCode()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(10)).until(() -> buffered().size() == 2);

        // Assert: every copy of every line says the case's text; stdout holds the trail's lines
        String text = expect.path("text").asString();
        List<String> printed = audit.lines();
        assertThat(printed).hasSize(5);
        assertThat(stdout.getAll()).contains(printed);
        assertThat(events(BACKEND.received()))
            .containsExactly("gateway_request", "gateway_answer", "refusal");
        assertThat(events(buffered()))
            .containsExactlyInAnyOrder("gateway_request", "gateway_answer");
        List<String> copies = new ArrayList<>(printed);
        copies.addAll(BACKEND.received());
        copies.addAll(buffered());
        assertThat(copies)
            .hasSize(10)
            .allSatisfy(line -> {
              JsonNode written = JSON.readTree(line);
              assertThat(written.path("text").asString()).isEqualTo(text);
              // A gateway line's text is its request or its answer, in place when it is clear
              String part = textOf(written.path("event").asString());
              if (part != null) assertThat(written.has(part)).isEqualTo(text.equals("clear"));
            });
        assertThat(BACKEND.keyRequests().isEmpty())
            .isEqualTo(!expect.path("key_asked").asBoolean());
        Set<String> found = new TreeSet<>();
        if (stdout.getAll().contains(MARKER)) found.add("stdout");
        if (buffered().stream().anyMatch(line -> line.contains(MARKER))) found.add("buffer");
        if (BACKEND.received().stream().anyMatch(line -> line.contains(MARKER))) {
          found.add("ingest");
        }
        assertThat(found)
            .containsExactlyInAnyOrderElementsOf(
                expect.path("question_in").valueStream().map(JsonNode::asString).toList());
      } finally {
        audit.detach();
      }
    }
  }

  /** The field a gateway line's text is in; null for a refusal, which holds none. */
  private static String textOf(String event) {
    return switch (event) {
      case "gateway_request" -> "request";
      case "gateway_answer" -> "answer";
      default -> null;
    };
  }

  private static List<String> events(List<String> lines) {
    return lines.stream().map(line -> JSON.readTree(line).path("event").asString()).toList();
  }

  private static OpenAiStub.Answer answer() {
    return OpenAiStub.Answer.completion(
        JSON.writeValueAsString(Map.of("role", "assistant", "content", ANSWER)), 21, 7);
  }

  /** A gateway's pod of the case's settings, on ports of its own. */
  private ConfigurableApplicationContext start(JsonNode c) {
    return new SpringApplicationBuilder(AirlockApplication.class)
        .initializers(settings(c))
        .properties("server.port=0", "management.server.port=0")
        .run();
  }

  /**
   * As the controller renders a gateway's pod: the documents, the ingest's URL, token and buffer,
   * or none, its models' catalogue alone and no {@code AISOLATE_LLM}; the case's variable where an
   * operator's would be, in the environment, in place of any the machine exports.
   */
  private ApplicationContextInitializer<ConfigurableApplicationContext> settings(JsonNode c) {
    return context -> {
      ConfigurableEnvironment environment = context.getEnvironment();
      Map<String, Object> variables = new HashMap<>(environment.getSystemEnvironment());
      variables.remove(VARIABLE);
      if (c.has("text")) variables.put(VARIABLE, c.path("text").asString());
      String name = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
      environment
          .getPropertySources()
          .replace(name, new SystemEnvironmentPropertySource(name, variables));
      List<String> settings =
          new ArrayList<>(
              List.of(
                  "spring.security.oauth2.resourceserver.jwt.issuer-uri="
                      + Keycloak.usersIssuerUri(),
                  "aisolate.config.dir="
                      + Path.of("src/test/resources/documents-gateway").toAbsolutePath(),
                  "aisolate.airlock=forward-models",
                  "aisolate.version=v1",
                  "aisolate.audit.buffer-dir=" + pod.resolve("buffer"),
                  "AISOLATE_LLM_0_ID=gpt",
                  "AISOLATE_LLM_0_PROVIDER=openai",
                  "AISOLATE_LLM_0_URL=" + MODEL.url() + "/v1",
                  "AISOLATE_LLM_0_MODEL=gpt-4.1-mini",
                  "AISOLATE_LLM_1_ID=granite",
                  "AISOLATE_LLM_1_PROVIDER=ollama",
                  "AISOLATE_LLM_1_URL=" + MODEL.url(),
                  "AISOLATE_LLM_1_MODEL=granite4.1:8b",
                  "AISOLATE_LLM_2_ID=phi",
                  "AISOLATE_LLM_2_PROVIDER=ollama",
                  "AISOLATE_LLM_2_URL=" + MODEL.url(),
                  "AISOLATE_LLM_2_MODEL=phi4-mini"));
      if (c.path("ingest").asBoolean()) {
        settings.add("aisolate.audit.url=" + BACKEND.ingestUrl());
        settings.add("aisolate.audit.token-file=" + pod.resolve("token"));
      }
      TestPropertyValues.of(settings).applyTo(context);
    };
  }

  /** The case's question to granite, as OpenAI's chat completions take it. */
  private static HttpResponse<String> ask(int port, String token) {
    String body =
        JSON.writeValueAsString(
            Map.of(
                "model",
                "granite",
                "messages",
                List.of(Map.of("role", "user", "content", QUESTION))));
    return Http.send(
        Http.bearer(
                HttpRequest.newBuilder(
                    URI.create(
                        "http://localhost:"
                            + port
                            + "/v1/spaces/hr-acme/airlocks/forward-models/versions/v1/openai/v1"
                            + "/chat/completions")),
                token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build());
  }

  /** The lines waiting on the pod's disk; none where it keeps no buffer. */
  private List<String> buffered() {
    Path buffer = pod.resolve("buffer");
    if (!Files.isDirectory(buffer)) return List.of();
    try (Stream<Path> files = Files.list(buffer)) {
      return files
          .filter(file -> file.getFileName().toString().endsWith(".json"))
          .sorted()
          .map(GatewayAuditTextConformanceTest::readLine)
          .flatMap(Optional::stream)
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** None when the sender took it between the listing and the read. */
  private static Optional<String> readLine(Path file) {
    try {
      return Optional.of(Files.readString(file));
    } catch (NoSuchFileException taken) {
      return Optional.empty();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static JsonNode read() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "audit", "text-mode.json").toFile());
  }
}
