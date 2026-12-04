package com.reportix.aisolate.airlock.application;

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
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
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
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The door on a pod with an ingest: a call's line, and a refused call's, leave it sealed for the
 * caller, on stdout, in the buffer and to the backend, while the caller gets the tool's answer. The
 * backend is a stub with key pairs of its own, so the test opens what the pod sealed. The pod
 * allows one call a minute per person, so a person's second call is refused by the limit.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(
    initializers = {
      AirlockTestConfig.class,
      ChatEndpointSecurityTest.Documents.class,
      SealedDoorIntegrationTest.Ingest.class
    })
@Import(SealedDoorIntegrationTest.Stubs.class)
@ExtendWith(OutputCaptureExtension.class)
class SealedDoorIntegrationTest {

  /** A value of the row the tool answers: it goes to the caller and nowhere else. */
  private static final String ROW_VALUE = "Eric Lindholm";

  private static final String DOOR = "/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/mcp";

  /** The backend's ingest port: it outlives each test, as the Spring context does. */
  static final AuditBackendStub BACKEND = AuditBackendStub.start();

  /** The pod's clock, for its key cache and its limit, which each test moves a day on. */
  static final AtomicReference<Instant> NOW =
      new AtomicReference<>(Instant.parse("2026-12-04T10:00:00Z"));

  /** When set, every relay waits here until as many have arrived as it counts. */
  static final AtomicReference<CountDownLatch> TOGETHER = new AtomicReference<>();

  private static final Path POD = podDirectory();

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The ingest, the version's ingest token and the buffer, as the controller mounts them. */
  static final class Ingest
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(
              "aisolate.audit.url=" + BACKEND.ingestUrl(),
              "aisolate.audit.token-file=" + POD.resolve("token"),
              "aisolate.audit.buffer-dir=" + POD.resolve("buffer"),
              "aisolate.tools.calls-per-minute=1")
          .applyTo(context);
    }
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
          .tool(
              "read_records",
              args -> {
                awaitTheOthers();
                return FakeToolClient.evidence(1, "own-record");
              })
          .tool("aggregate_records", args -> FakeToolClient.evidence(1));
    }

    @Bean
    InstantSource podClock() {
      return NOW::get;
    }
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired McpToolClient toolServer;

  @BeforeEach
  void reset() {
    BACKEND.reset();
    ((FakeToolClient) toolServer).relays().clear();
    // Every test asks for its keys afresh, and every person's window of calls is empty
    NOW.set(NOW.get().plus(Duration.ofDays(1)));
  }

  @AfterEach
  void release() {
    TOGETHER.set(null);
  }

  static Stream<Arguments> argumentsSent() {
    return Stream.of(
        arguments(
            named(
                "a right-to-left name",
                "{\"entity\":\"hr.compensation\",\"name\":\"\u0625\u0631\u064a\u0643\"}"),
            "\u0625\u0631\u064a\u0643"),
        arguments(
            named(
                "an emoji outside the basic plane",
                "{\"entity\":\"hr.compensation\",\"note\":\"😀\"}"),
            "😀"),
        arguments(named("no arguments at all", null), null),
        arguments(named("empty arguments", "{}"), null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("argumentsSent")
  void givenAnIngest_whenAToolCallerCalls_thenTheLineIsSealedForThemAndOpensToTheArgumentsSent(
      String arguments, String distinct, CapturedOutput log) throws Exception {
    // Arrange: eric, through the tool caller agents
    String eric = agents("eric");
    JsonNode sent = JSON.readTree(arguments == null ? "{}" : arguments);

    // Act
    HttpResponse<String> response = post(eric, call("read_records", arguments));

    // Assert: the caller gets the row; the line is sealed for eric's sub and opens to exactly the
    // arguments sent, which were relayed as they are
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains(ROW_VALUE);
    String received = receivedLines(1).getFirst();
    JsonNode line = JSON.readTree(received);
    assertThat(line.path("event").asString()).isEqualTo("tool_call");
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(BACKEND.keyRequests())
        .extracting(request -> request.body().path("subject").asString())
        .containsExactly(subOf(eric));
    Map<String, String> opened = SealOpener.open(line, AuditBackendStub.privateKey());
    assertThat(JSON.readTree(opened.get("tools[0].args"))).isEqualTo(sent);
    assertThat(((FakeToolClient) toolServer).relays())
        .singleElement()
        .satisfies(relay -> assertThat(JSON.<JsonNode>valueToTree(relay.args())).isEqualTo(sent));
    // Neither on stdout, where the sealed line is, nor at the backend, nor in the buffer
    assertThat(log.getAll()).contains(audit.lines().getFirst());
    List<String> copies =
        Stream.concat(Stream.of(received, log.getAll()), buffered().stream()).toList();
    assertThat(copies).allSatisfy(text -> assertThat(text).doesNotContain(ROW_VALUE));
    if (distinct != null) {
      assertThat(copies).allSatisfy(text -> assertThat(text).doesNotContain(distinct));
    }
  }

  @Test
  void givenTheIngestAway_whenAToolCallerCalls_thenTheBufferedLineIsSealed() {
    // Arrange
    BACKEND.answerIngest(503);

    try {
      // Act
      HttpResponse<String> response =
          post(agents("eric"), call("read_records", "{\"name\":\"\u0625\u0631\u064a\u0643\"}"));

      // Assert: the line waits on the pod's disk, sealed like every other copy
      assertThat(response.statusCode()).isEqualTo(200);
      await().atMost(Duration.ofSeconds(60)).until(() -> !buffered().isEmpty());
      String buffered = buffered().getFirst();
      assertThat(buffered).doesNotContain("\u0625\u0631\u064a\u0643", ROW_VALUE);
      assertThat(JSON.readTree(buffered).path("text").asString()).isEqualTo("sealed");
    } finally {
      // The next test's lines are not held behind this one
      BACKEND.answerIngest(201);
      await().atMost(Duration.ofSeconds(60)).until(() -> buffered().isEmpty());
    }
  }

  static Stream<Arguments> refusedCalls() {
    return Stream.of(
        arguments(named("a tool the version does not list", "read_all_records"), 1, "tool"),
        arguments(named("a call past the limit", "read_records"), 2, "limit"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusedCalls")
  void givenARefusedCall_whenItsLineIsOpened_thenItHoldsTheArgumentsSent(
      String tool, int calls, String reason) throws Exception {
    // Arrange: the limit allows one call a minute, so the second of two is refused
    String eric = agents("eric");
    String arguments = "{\"entity\":\"hr.compensation\",\"name\":\"\u0625\u0631\u064a\u0643\"}";
    for (int call = 1; call < calls; call++) {
      post(eric, call(tool, arguments));
    }

    // Act
    HttpResponse<String> response = post(eric, call(tool, arguments));

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("error").isObject()).isTrue();
    JsonNode refusal =
        receivedLines(calls).stream()
            .map(JSON::readTree)
            .filter(line -> "refusal".equals(line.path("event").asString()))
            .findFirst()
            .orElseThrow();
    assertThat(refusal.path("reason").asString()).isEqualTo(reason);
    assertThat(refusal.toString()).doesNotContain("\u0625\u0631\u064a\u0643");
    Map<String, String> opened = SealOpener.open(refusal, AuditBackendStub.privateKey());
    assertThat(JSON.readTree(opened.get("tools[0].args"))).isEqualTo(JSON.readTree(arguments));
  }

  @Test
  void givenTwoToolCallers_whenTheyCallAtOnce_thenEachGoesAsItselfIsSealedForItselfAndLimitedAlone()
      throws Exception {
    // Arrange: each person's key is their own; both relays are held until both are in flight
    BACKEND.answerKeysPerPerson();
    String eric = agents("eric");
    String leo = agents("leo");
    // Made now: an RSA-3072 pair can take longer than the pod waits for a key
    AuditBackendStub.privateKeyOf(subOf(eric));
    AuditBackendStub.privateKeyOf(subOf(leo));
    TOGETHER.set(new CountDownLatch(2));

    // Act
    HttpResponse<String> ericsCall;
    HttpResponse<String> leosCall;
    try (ExecutorService both = Executors.newVirtualThreadPerTaskExecutor()) {
      CompletableFuture<HttpResponse<String>> ericCalls =
          CompletableFuture.supplyAsync(
              () -> post(eric, call("read_records", "{\"asker\":\"eric\"}")), both);
      CompletableFuture<HttpResponse<String>> leoCalls =
          CompletableFuture.supplyAsync(
              () -> post(leo, call("read_records", "{\"asker\":\"leo\"}")), both);
      ericsCall = ericCalls.get(60, TimeUnit.SECONDS);
      leosCall = leoCalls.get(60, TimeUnit.SECONDS);
    }
    TOGETHER.set(null);
    HttpResponse<String> ericsSecond = post(eric, call("read_records", "{\"asker\":\"eric\"}"));

    // Assert: both answered, a limit of one a minute notwithstanding, each relayed with its own
    // bearer; each line sealed with its own person's key, which the other's does not open
    assertThat(List.of(ericsCall, leosCall))
        .allSatisfy(answer -> {
          assertThat(answer.statusCode()).isEqualTo(200);
          assertThat(JSON.readTree(answer.body()).path("result").path("isError").asBoolean())
              .isFalse();
        });
    assertThat(((FakeToolClient) toolServer).relays())
        .hasSize(2)
        .allSatisfy(relay ->
            assertThat(((JwtAuthenticationToken) relay.caller()).getToken().getTokenValue())
                .isEqualTo("eric".equals(relay.args().get("asker")) ? eric : leo));
    List<JsonNode> calls =
        receivedLines(3).stream()
            .map(JSON::readTree)
            .filter(line -> "tool_call".equals(line.path("event").asString()))
            .toList();
    assertThat(calls).hasSize(2);
    for (JsonNode line : calls) {
      boolean erics = "eric@example.com".equals(line.path("user").asString());
      byte[] own = AuditBackendStub.privateKeyOf(subOf(erics ? eric : leo));
      byte[] others = AuditBackendStub.privateKeyOf(subOf(erics ? leo : eric));
      assertThat(
              JSON.readTree(SealOpener.open(line, own).get("tools[0].args"))
                  .path("asker")
                  .asString())
          .isEqualTo(erics ? "eric" : "leo");
      assertThat(catchThrowable(() -> SealOpener.open(line, others)))
          .isInstanceOf(GeneralSecurityException.class);
    }
    // Eric's window holds his own call alone: his second is refused, leo's call took nothing of it
    assertThat(JSON.readTree(ericsSecond.body()).path("error").path("code").asInt())
        .isEqualTo(-32000);
  }

  /** Holds a relay until the latch's count of relays have arrived, when a test set one. */
  private static void awaitTheOthers() {
    CountDownLatch together = TOGETHER.get();
    if (together == null) {
      return;
    }
    together.countDown();
    try {
      together.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static String call(String tool, String arguments) {
    return "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\""
        + tool
        + "\""
        + (arguments == null ? "" : ",\"arguments\":" + arguments)
        + "}}";
  }

  private HttpResponse<String> post(String bearer, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + DOOR))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
    return Http.send(Http.bearer(request, bearer).build());
  }

  /** The lines the ingest took, once it has taken this many. */
  private static List<String> receivedLines(int count) {
    await().atMost(Duration.ofSeconds(60)).until(() -> BACKEND.received().size() >= count);
    return List.copyOf(BACKEND.received());
  }

  /** A person's token through agents, acme-hr's one tool caller. */
  private static String agents(String username) {
    return Tokens.forUser(Keycloak.usersIssuerUri(), "agents", username, "password");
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
          .map(SealedDoorIntegrationTest::read)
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
      Path pod = Files.createTempDirectory("aisolate-sealed-door-pod");
      Files.writeString(pod.resolve("token"), "the-ingest-token\n");
      return pod;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
