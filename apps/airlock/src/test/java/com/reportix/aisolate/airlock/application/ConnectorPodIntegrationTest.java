package com.reportix.aisolate.airlock.application;

import static com.reportix.aisolate.airlock.support.LentFixture.SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.infrastructure.config.Llms;
import com.reportix.aisolate.airlock.infrastructure.lending.LendingGate;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.Lent;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A connector's pod as the controller renders one, with real Keycloak tokens: pinned to records'
 * archive v1, a connector of its airlock's tool server; no model variable, no ingest (its lines go
 * to stdout alone), its lending directory, the tool call limits and the connector's own variables,
 * which nothing reads yet. It is never asked a question: its chat, its history, its door and its
 * OpenAI paths are those of an unknown version, and its lending port answers 404 to every request,
 * a proven borrower's included, until a connector has a lending entry of its own.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = ConnectorPodIntegrationTest.ConnectorPod.class)
@TestPropertySource(properties = {"aisolate.airlock=archive", "aisolate.version=v1"})
@ExtendWith(OutputCaptureExtension.class)
class ConnectorPodIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The tool server's client secret, as its Secret gives it: recognisable in any output. */
  static final String CLIENT_SECRET = "connector-client-secret-7Qm2vX9pLw4Rt8Zk";

  private static final String VERSION = "/v1/spaces/records/airlocks/archive/versions/";

  private static final String NOT_FOUND = "{\"status\":404,\"title\":\"Not Found\"}";

  private static final String OPENAI_NOT_FOUND =
      "{\"error\":{\"message\":\"no airlock version answers at this path\","
          + "\"type\":\"invalid_request_error\",\"param\":null,\"code\":\"not_found\"}}";

  private static final String LIST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";

  private static final String CALL =
      "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":"
          + "\"search_minutes\",\"arguments\":{\"query\":\"budget\"}}}";

  @TempDir static Path lending;

  /**
   * As the controller renders a connector's pod: the documents, the connector's variables of its
   * tool server (no client id, since the document writes none) and the person's call limit; no
   * {@code AISOLATE_LLM*}, no {@code AISOLATE_TOOL_SERVER_URL} and no ingest.
   */
  static final class ConnectorPod
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(
              "spring.security.oauth2.resourceserver.jwt.issuer-uri=" + Keycloak.usersIssuerUri(),
              "aisolate.config.dir="
                  + Path.of("src/test/resources/documents-connector").toAbsolutePath(),
              "AISOLATE_TOOLS_CALLS_PER_MINUTE=30",
              "AISOLATE_TOOLS_PODS=1",
              "AISOLATE_CONNECTOR_TOOL_SERVER=archive",
              "AISOLATE_CONNECTOR_URL=https://archive.internal.example/mcp",
              "AISOLATE_CONNECTOR_AUDIENCE=archive-api",
              "AISOLATE_CONNECTOR_CLIENT_SECRET=" + CLIENT_SECRET,
              "AISOLATE_CONNECTOR_MAX_ANSWER_BYTES=262144")
          .applyTo(context);
    }
  }

  @DynamicPropertySource
  static void lendingPort(DynamicPropertyRegistry properties) {
    properties.add("aisolate.lending.dir", lending::toString);
    properties.add("aisolate.lending.port", () -> "0");
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @LocalManagementPort int managementPort;
  @Autowired Connector lendingConnector;
  @Autowired Llms llms;

  /** As the controller writes them for a version its airlock lends to workforce-cost. */
  @BeforeEach
  void theLendingFiles() throws IOException {
    Files.writeString(
        lending.resolve(Lent.FILE),
        "{\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
            + "\"tools\":[\"search_minutes\"],\"secretSha256\":\""
            + Lent.sha256Hex(SECRET)
            + "\"}]}");
    Files.writeString(lending.resolve(Borrowed.FILE), "{\"from\":[]}");
  }

  @Test
  void givenAConnectorsPod_whenStarted_thenReadyWithoutAModel() {
    // Arrange
    HttpRequest readiness =
        HttpRequest.newBuilder(
                URI.create("http://localhost:" + managementPort + "/actuator/health/readiness"))
            .GET()
            .build();

    // Act
    HttpResponse<String> response = Http.send(readiness);

    // Assert: it took traffic without being given a model, and holds a client of none
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("status").asString()).isEqualTo("UP");
    assertThat(llms.main()).isNull();
    assertThat(llms.byId()).isEmpty();
  }

  /** A person's request at the chat or the history, by its method and the path after a version. */
  record Asked(String method, String path) {}

  static Stream<Arguments> chatAndHistory() {
    return Stream.of(
        arguments(named("its chat", new Asked("POST", "/chat"))),
        arguments(named("its history", new Asked("GET", "/conversations"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("chatAndHistory")
  void givenAConnectorsPod_whenAPersonAsksItsChatOrReadsItsHistory_then404(Asked asked) {
    // Arrange: eric holds employee, records' role, and comes through acme-chat, archive's caller
    String eric = Tokens.forUser("eric", "password");
    HttpResponse<String> unknown = send(asked, "v9", eric);

    // Act
    HttpResponse<String> response = send(asked, "v1", eric);

    // Assert: the answer of a version that does not exist; nothing admitted or refused, so no line
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(withoutInstance(response.body())).isEqualTo(withoutInstance(unknown.body()));
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenAConnectorsPod_whenItsDoorIsCalledByAToolCaller_then404() {
    // Arrange: eric through agents, the one tool caller archive names
    String eric = Tokens.forUser(Keycloak.usersIssuerUri(), "agents", "eric", "password");
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + VERSION + "v1/mcp"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(LIST));

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, eric).build());

    // Assert: a version without a door is an unknown one, whatever its airlock names
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("unknown airlock");
    assertThat(audit.lines()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"models", "chat/completions"})
  void givenAConnectorsPod_whenItsOpenAiPathsAreCalled_then404(String path) {
    // Arrange: a connector is no chat version, so these paths go to a gateway's admission, which
    // finds no gateway
    String eric = Tokens.forUser("eric", "password");
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + VERSION + "v1/openai/v1/" + path))
            .header("Content-Type", "application/json");
    if (path.equals("models")) {
      request.GET();
    } else {
      request.POST(
          HttpRequest.BodyPublishers.ofString(
              "{\"model\":\"granite\",\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"}]}"));
    }

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, eric).build());

    // Assert: OpenAI's error object; nothing admitted or refused, so no line
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.body()).isEqualTo(OPENAI_NOT_FOUND);
    assertThat(audit.lines()).isEmpty();
  }

  static Stream<Arguments> lendingSecrets() {
    // The right secret with its last character changed: one lent.json holds no hash of
    String changed = SECRET.substring(0, SECRET.length() - 1) + (SECRET.endsWith("A") ? "B" : "A");
    return Stream.of(
        arguments(named("no secret", null)),
        arguments(named("a changed one", changed)),
        arguments(named("the right one", SECRET)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lendingSecrets")
  void givenAConnectorsPod_whenItsLendingPortIsCalled_then404AndNoLine(String secret) {
    // Arrange: a person's token as workforce-cost's pod would send it, and the version it states
    HttpRequest.Builder request = lendingRequest(secret, CALL);

    // Act
    HttpResponse<String> response =
        Http.send(Http.bearer(request, Tokens.forUser("eric", "password")).build());

    // Assert: the lending port's own 404, the proven borrower's included; nothing relayed or
    // written
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.headers().allValues("Content-Type"))
        .containsExactly("application/problem+json");
    assertThat(response.body()).isEqualTo(NOT_FOUND);
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenAConnectorsPod_whenStartedAndCalled_thenNoOutputHoldsTheClientSecret(
      CapturedOutput output) {
    // Arrange: a person at each of its entrances, and a proven borrower at its lending port
    String eric = Tokens.forUser("eric", "password");
    String agents = Tokens.forUser(Keycloak.usersIssuerUri(), "agents", "eric", "password");

    // Act
    send(new Asked("POST", "/chat"), "v1", eric);
    send(new Asked("GET", "/conversations"), "v1", eric);
    Http.send(
        Http.bearer(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + VERSION + "v1/mcp"))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(LIST)),
                agents)
            .build());
    Http.send(
        Http.bearer(
                HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + VERSION + "v1/openai/v1/models"))
                    .GET(),
                eric)
            .build());
    Http.send(Http.bearer(lendingRequest(SECRET, CALL), eric).build());

    // Assert: the pod's start is in the output, and the secret nowhere in it
    assertThat(output.getAll()).contains("config_loaded").doesNotContain(CLIENT_SECRET);
  }

  /** The chat (as a document) or the history of {@code version}, with a person's token. */
  private HttpResponse<String> send(Asked asked, String version, String bearer) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + VERSION + version + asked.path()))
            .header("Accept", "application/json");
    if (asked.method().equals("POST")) {
      request
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"What do the minutes say?\"}"));
    } else {
      request.GET();
    }
    return Http.send(Http.bearer(request, bearer).build());
  }

  /** A request at the lending entry, with the secret when there is one, stating version v1. */
  private HttpRequest.Builder lendingRequest(String secret, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:" + lendingConnector.getLocalPort() + LendingGate.PATH))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header(LendingGate.VERSION_HEADER, "v1")
            .POST(HttpRequest.BodyPublishers.ofString(body));
    return secret == null ? request : request.header(LendingGate.SECRET_HEADER, secret);
  }

  /** A problem document without the path it names, which differs between two paths. */
  private static JsonNode withoutInstance(String problem) {
    JsonNode document = JSON.readTree(problem);
    ((ObjectNode) document).remove("instance");
    return document;
  }
}
