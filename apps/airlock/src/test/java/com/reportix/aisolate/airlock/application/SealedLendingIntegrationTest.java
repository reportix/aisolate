package com.reportix.aisolate.airlock.application;

import static com.reportix.aisolate.airlock.support.LentFixture.SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.infrastructure.lending.LendingGate;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.LentFixture;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The lending entry on a pod with an ingest: a lent call's line, and a refused one's, leave it
 * sealed for the person, on stdout, in the buffer and to the backend, its borrower readable, while
 * the borrowing pod gets the tool's answer. The backend is a stub with key pairs of its own, so the
 * test opens what the pod sealed. The pod serves acme-hr's v1 alone, lent.json is lent-file.json's
 * (workforce-cost is lent read_records), and it allows one call a minute per person.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(
    initializers = {
      AirlockTestConfig.class,
      ChatEndpointSecurityTest.Documents.class,
      SealedLendingIntegrationTest.Ingest.class
    })
@Import(SealedLendingIntegrationTest.Stubs.class)
@ExtendWith(OutputCaptureExtension.class)
class SealedLendingIntegrationTest {

  /** A value of the row the tool answers: it goes to the borrowing pod and nowhere else. */
  private static final String ROW_VALUE = "Eric Lindholm";

  /** A value of the arguments sent: sealed, never in clear. */
  private static final String SENT = "إريك";

  /** The backend's ingest port: it outlives each test, as the Spring context does. */
  static final AuditBackendStub BACKEND = AuditBackendStub.start();

  /** The pod's clock, for its key cache and its limit, which each test moves a day on. */
  static final AtomicReference<Instant> NOW =
      new AtomicReference<>(Instant.parse("2026-12-05T10:00:00Z"));

  private static final Path POD = podDirectory();

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @TempDir static Path lending;

  /** The ingest, the version's ingest token and the buffer, as the controller mounts them. */
  static final class Ingest
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(
              "aisolate.audit.url=" + BACKEND.ingestUrl(),
              "aisolate.audit.token-file=" + POD.resolve("token"),
              "aisolate.audit.buffer-dir=" + POD.resolve("buffer"),
              "aisolate.tools.calls-per-minute=1",
              // One version, as a cluster's pod serves: the version it lends from
              "aisolate.airlock=acme-hr",
              "aisolate.version=v1")
          .applyTo(context);
    }
  }

  @DynamicPropertySource
  static void lendingPort(DynamicPropertyRegistry properties) {
    properties.add("aisolate.lending.dir", lending::toString);
    properties.add("aisolate.lending.port", () -> "0");
  }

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
          .tool("read_records", args -> FakeToolClient.evidence(1, "own-record"))
          .tool("aggregate_records", args -> FakeToolClient.evidence(1));
    }

    @Bean
    InstantSource podClock() {
      return NOW::get;
    }
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired Connector lendingConnector;
  @Autowired McpToolClient toolServer;

  @BeforeEach
  void reset() throws IOException {
    BACKEND.reset();
    LentFixture.write(lending);
    ((FakeToolClient) toolServer).relays().clear();
    // Every test asks for its keys afresh, and every person's window of calls is empty
    NOW.set(NOW.get().plus(Duration.ofDays(1)));
  }

  @Test
  void givenAnIngest_whenALentToolIsCalled_thenTheLineIsSealedForThePersonAndItsBorrowerIsReadable(
      CapturedOutput log) throws Exception {
    // Arrange: eric, who holds a role of hr-acme
    String eric = person("eric");
    String arguments = "{\"entity\":\"hr.compensation\",\"name\":\"" + SENT + "\"}";

    // Act
    HttpResponse<String> response = post(eric, call("read_records", arguments));

    // Assert: the borrowing pod gets the row; the line is sealed for eric's sub, opens to the
    // arguments sent, which were relayed with the borrower's mark, and names the borrower readably
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains(ROW_VALUE);
    String received = receivedLines(1).getFirst();
    JsonNode line = JSON.readTree(received);
    assertThat(line.path("event").asString()).isEqualTo("tool_call");
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(line.path("borrower"))
        .isEqualTo(
            JSON.readTree(
                "{\"space\":\"planning\",\"airlock\":\"workforce-cost\",\"version\":\"v1\"}"));
    assertThat(BACKEND.keyRequests())
        .extracting(request -> request.body().path("subject").asString())
        .containsExactly(subOf(eric));
    Map<String, String> opened = SealOpener.open(line, AuditBackendStub.privateKey());
    assertThat(JSON.readTree(opened.get("tools[0].args"))).isEqualTo(JSON.readTree(arguments));
    assertThat(((FakeToolClient) toolServer).relays())
        .singleElement()
        .extracting(FakeToolClient.Relay::borrower)
        .isEqualTo("workforce-cost");
    // Neither on stdout, where the sealed line is, nor at the backend, nor in the buffer
    assertThat(log.getAll()).contains(audit.lines().getFirst());
    List<String> copies =
        Stream.concat(Stream.of(received, log.getAll()), buffered().stream()).toList();
    assertThat(copies).allSatisfy(text -> assertThat(text).doesNotContain(ROW_VALUE, SENT));
  }

  static Stream<Arguments> refusedCalls() {
    return Stream.of(
        arguments(named("a person without a role", "jasmine"), "read_records", 1, "role"),
        arguments(named("a tool lent to another airlock", "eric"), "aggregate_records", 1, "tool"),
        arguments(named("a call past the limit", "eric"), "read_records", 2, "limit"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusedCalls")
  void givenARefusedLentCall_whenItsLineIsOpened_thenItHoldsTheArgumentsSent(
      String username, String tool, int calls, String reason) throws Exception {
    // Arrange: the limit allows one call a minute, so the second of two is refused
    String asker = person(username);
    String arguments = "{\"entity\":\"hr.compensation\",\"name\":\"" + SENT + "\"}";
    for (int call = 1; call < calls; call++) {
      post(asker, call(tool, arguments));
    }

    // Act
    HttpResponse<String> response = post(asker, call(tool, arguments));

    // Assert: the refusal sealed for the person, its arguments in its sealed part, never in clear;
    // its borrower readable
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode refusal =
        receivedLines(calls).stream()
            .map(JSON::readTree)
            .filter(line -> "refusal".equals(line.path("event").asString()))
            .findFirst()
            .orElseThrow();
    assertThat(refusal.path("reason").asString()).isEqualTo(reason);
    assertThat(refusal.path("text").asString()).isEqualTo("sealed");
    assertThat(refusal.path("borrower").path("airlock").asString()).isEqualTo("workforce-cost");
    assertThat(refusal.toString()).doesNotContain(SENT);
    Map<String, String> opened = SealOpener.open(refusal, AuditBackendStub.privateKey());
    assertThat(JSON.readTree(opened.get("tools[0].args"))).isEqualTo(JSON.readTree(arguments));
  }

  @ParameterizedTest
  @ValueSource(strings = {"eric", "jasmine"})
  void givenNoAuditKeyOnAPodThatFailsClosed_whenALentToolIsCalled_then503AndNothingRelayed(
      String username) {
    // Arrange: the backend makes no key now, and the pod fails closed, as it does by default.
    // eric holds a role, jasmine none, so her call would be refused with a line sealed for her:
    // the key is asked before the person is judged
    BACKEND.answerKeys(503, "");

    // Act
    HttpResponse<String> response = post(person(username), call("read_records", "{}"));

    // Assert: no lent call without its record, and no line, sealed or clear
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("audit unavailable");
    assertThat(((FakeToolClient) toolServer).relays()).isEmpty();
    assertThat(audit.lines()).isEmpty();
    assertThat(BACKEND.received()).isEmpty();
  }

  private static String call(String tool, String arguments) {
    return "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\""
        + tool
        + "\",\"arguments\":"
        + arguments
        + "}}";
  }

  /** At the entry, with workforce-cost's secret and the version it states. */
  private HttpResponse<String> post(String bearer, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:" + lendingConnector.getLocalPort() + LendingGate.PATH))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header(LendingGate.SECRET_HEADER, SECRET)
            .header(LendingGate.VERSION_HEADER, "v1")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
    return Http.send(Http.bearer(request, bearer).build());
  }

  /** The lines the ingest took, once it has taken this many. */
  private static List<String> receivedLines(int count) {
    await().atMost(Duration.ofSeconds(60)).until(() -> BACKEND.received().size() >= count);
    return List.copyOf(BACKEND.received());
  }

  /** A person's token, as their chat obtains it. */
  private static String person(String username) {
    return Tokens.forUser(username, "password");
  }

  /** The person a token names: the subject their audit key is asked for. */
  private static String subOf(String token) {
    String payload = token.split("\\.")[1];
    return JSON.readTree(Base64.getUrlDecoder().decode(payload)).path("sub").asString();
  }

  private static List<String> buffered() {
    try (Stream<Path> files = Files.list(POD.resolve("buffer"))) {
      return files
          .filter(file -> file.getFileName().toString().endsWith(".json"))
          .map(SealedLendingIntegrationTest::read)
          .flatMap(Optional::stream)
          .toList();
    } catch (NoSuchFileException none) {
      return List.of();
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

  private static Path podDirectory() {
    try {
      Path pod = Files.createTempDirectory("aisolate-sealed-lending-pod");
      Files.writeString(pod.resolve("token"), "the-ingest-token\n");
      return pod;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
