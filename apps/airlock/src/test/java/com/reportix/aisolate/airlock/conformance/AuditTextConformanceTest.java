package com.reportix.aisolate.airlock.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/audit/text-mode.json}: what an airlock pod writes where, by whether it
 * has the backend's ingest and what {@code AISOLATE_AUDIT_TEXT} says. Each case starts a pod of its
 * own, as the controller renders one, against a stub of the backend's ingest port, and a person
 * asks it. Shared with the Python airlock.
 */
@ExtendWith(OutputCaptureExtension.class)
class AuditTextConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode TEXT_MODE = read();
  private static final String QUESTION = TEXT_MODE.path("question").asString();

  /**
   * A token of the question that no other text of the run holds: looked for in place of the whole
   * question, so any part of it in clear that holds the marker is found too.
   */
  private static final String MARKER = TEXT_MODE.path("marker").asString();

  private static final String VARIABLE = "AISOLATE_AUDIT_TEXT";
  private static final String ANSWER =
      "{\"text\":\"Three months.\",\"figures\":[],\"quotes\":[],\"dont_know\":false}";

  /** The backend's ingest port, for every case alike. */
  private static final AuditBackendStub BACKEND = AuditBackendStub.start();

  /** The model and the tool server; the backend is the stub. */
  @TestConfiguration
  static class Stubs {
    @Bean
    @Primary
    ScriptedChatModel scriptedChatModel() {
      return new ScriptedChatModel();
    }

    @Bean
    @Primary
    McpToolClient fakeToolClient() {
      return new FakeToolClient()
          .tool("read_records", args -> FakeToolClient.evidence(1, "own-record"));
    }
  }

  /** Attached once the pod has started, which sets logging up afresh. */
  private final AuditCapture audit = new AuditCapture();

  /** The pod's own disk: its ingest token and its buffer. */
  @TempDir Path pod;

  @BeforeEach
  void reset() throws IOException {
    BACKEND.reset();
    Files.writeString(pod.resolve("token"), "the-ingest-token\n");
  }

  @AfterAll
  static void stopBackend() {
    BACKEND.close();
  }

  static Stream<Arguments> cases() {
    return TEXT_MODE
        .path("cases")
        .valueStream()
        .map(c -> arguments(named(c.path("id").asString(), c)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenAnInstallsMode_whenAPersonAsks_thenTheLineAndWhereTheQuestionIs(
      JsonNode c, CapturedOutput stdout) {
    // Arrange
    JsonNode expect = c.path("expect");
    boolean ingest = c.path("ingest").asBoolean();
    if (expect.has("start")) {
      // Act
      Throwable refused = catchThrowable(() -> start(c).close());

      // Assert: the start is refused, before any question, naming the setting as written
      assertThat(refused)
          .rootCause()
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(expect.path("start").asString());
      return;
    }
    try (ConfigurableApplicationContext started = start(c)) {
      int port = started.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
      ScriptedChatModel model = started.getBean(ScriptedChatModel.class);
      // Each exchange reads a record, then answers, as the airlock's prompt asks; at most two
      for (int exchange = 0; exchange < 2; exchange++) {
        model.toolCall("read_records", "{}").answer(ANSWER);
      }
      audit.attach();
      try {
        // Act: the ingest takes the first line; with one, the second waits in the buffer
        String first = ask(port);
        if (ingest) {
          // Taken and gone from the disk, so the buffer holds the second line alone
          await()
              .atMost(Duration.ofSeconds(60))
              .until(() -> lineOf(BACKEND.received(), first).isPresent() && buffered().isEmpty());
          BACKEND.answerIngest(503);
          String second = ask(port);
          await()
              .atMost(Duration.ofSeconds(10))
              .until(() -> lineOf(buffered(), second).isPresent());
        }

        // Assert: every copy of every line says the case's text; stdout holds the trail's lines
        List<String> printed = audit.lines();
        assertThat(printed).hasSize(ingest ? 2 : 1);
        assertThat(stdout.getAll()).contains(printed);
        List<String> copies = new ArrayList<>(printed);
        copies.addAll(BACKEND.received());
        copies.addAll(buffered());
        assertThat(copies)
            .hasSize(ingest ? 4 : 1)
            .allSatisfy(line ->
                assertThat(JSON.readTree(line).path("text").asString())
                    .isEqualTo(expect.path("text").asString()));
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

  /** A pod of the case's settings, on ports of its own. */
  private ConfigurableApplicationContext start(JsonNode c) {
    return new SpringApplicationBuilder(AirlockApplication.class, Stubs.class)
        .initializers(new AirlockTestConfig(), settings(c))
        .properties("server.port=0", "management.server.port=0")
        .run();
  }

  /**
   * The airlock's documents, the ingest's URL, token and buffer as the controller mounts them, or
   * none, and the case's variable where an operator's would be: in the environment, in place of any
   * the machine exports.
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
                  "aisolate.config.dir="
                      + Path.of("src/test/resources/documents-security").toAbsolutePath(),
                  "aisolate.tool-server.url=http://hr-acme-acme-hr-mcp-server:8081/mcp",
                  "aisolate.audit.buffer-dir=" + pod.resolve("buffer")));
      if (c.path("ingest").asBoolean()) {
        settings.add("aisolate.audit.url=" + BACKEND.ingestUrl());
        settings.add("aisolate.audit.token-file=" + pod.resolve("token"));
      }
      TestPropertyValues.of(settings).applyTo(context);
    };
  }

  /** The exchange's trace id. */
  private static String ask(int port) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:"
                        + port
                        + "/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/chat"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    JSON.writeValueAsString(Map.of("message", QUESTION))));
    HttpResponse<String> response =
        Http.send(Http.bearer(request, Tokens.forUser("eric", "password")).build());
    assertThat(response.statusCode()).as("body: %s", response.body()).isEqualTo(200);
    return JSON.readTree(response.body()).path("trace_id").asString();
  }

  private static Optional<String> lineOf(List<String> lines, String traceId) {
    return lines.stream()
        .filter(line -> JSON.readTree(line).path("trace_id").asString().equals(traceId))
        .findFirst();
  }

  /** The lines waiting on the pod's disk; none where it keeps no buffer. */
  private List<String> buffered() {
    Path buffer = pod.resolve("buffer");
    if (!Files.isDirectory(buffer)) return List.of();
    try (Stream<Path> files = Files.list(buffer)) {
      return files
          .filter(file -> file.getFileName().toString().endsWith(".json"))
          .map(AuditTextConformanceTest::readLine)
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
