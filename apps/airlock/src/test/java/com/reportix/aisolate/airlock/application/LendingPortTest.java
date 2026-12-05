package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.infrastructure.config.RevisionHeaderFilter;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The lending port of a chat version's pod, before the entry's controller, with real Keycloak
 * tokens: everything on it but a proven request to the entry is one 404, decided before any token
 * is read, and the entry's path is that 404 on the pod's own port. The documents are the chat's;
 * the lent file is lent-file.json's, two borrowing airlocks and their secrets.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(
    initializers = {AirlockTestConfig.class, ChatEndpointSecurityTest.Documents.class})
@Import(LendingPortTest.Stubs.class)
@ExtendWith(OutputCaptureExtension.class)
class LendingPortTest {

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

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final JsonNode LENT_FILE = lentFile();

  /** A lending's secret the file holds the hash of: workforce-cost's. */
  private static final String SECRET = LENT_FILE.path("secrets").path("workforce-cost").asString();

  /** The other lending's. */
  private static final String OTHER_SECRET =
      LENT_FILE.path("secrets").path("budget-view").asString();

  /** A secret in form that the file holds no hash of: 'lending conformance secret no. 3'. */
  private static final String UNKNOWN_SECRET = "bGVuZGluZyBjb25mb3JtYW5jZSBzZWNyZXQgbm8uIDM";

  private static final String NOT_FOUND = "{\"status\":404,\"title\":\"Not Found\"}";

  /** What a 404 of the port may carry: the HTTP server's own framing, no header of the pod's. */
  private static final Set<String> FRAMING =
      Set.of("content-type", "content-length", "date", "connection", "keep-alive");

  private static final String CHAT = "/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/chat";

  private static final String DOOR = "/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/mcp";

  private static final String LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";

  @TempDir static Path lending;

  @DynamicPropertySource
  static void lendingPort(DynamicPropertyRegistry properties) {
    properties.add("aisolate.lending.dir", lending::toString);
    properties.add("aisolate.lending.port", () -> "0");
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired Connector lendingConnector;
  @Autowired ScriptedChatModel model;

  @BeforeEach
  void theControllersFile() throws IOException {
    model.reset();
    write(LENT_FILE.path("file").asString());
  }

  static Stream<Arguments> anythingAsked() {
    List<Arguments> asked = new ArrayList<>();
    for (String method : List.of("GET", "POST", "DELETE", "OPTIONS")) {
      for (String path :
          List.of(
              "/lending/mcp",
              "/",
              "/v1/airlocks",
              "/actuator/health",
              "/.well-known/oauth-protected-resource",
              CHAT,
              DOOR)) {
        asked.add(arguments(method, path));
      }
    }
    return asked.stream();
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("anythingAsked")
  void givenNoSecret_whenAnythingIsAskedOnTheLendingPort_thenTheSame404AndNoLine(
      String method, String path) {
    // Arrange: an OPTIONS is a browser's preflight, which the port does not answer either
    HttpRequest.Builder request = request(lendingPort(path), method);
    if ("OPTIONS".equals(method)) {
      request
          .header("Origin", "http://localhost:3000")
          .header("Access-Control-Request-Method", "POST");
    }

    // Act
    HttpResponse<String> response = Http.send(request.build());

    // Assert
    assertTheLendingNotFound(response);
    assertThat(audit.lines()).isEmpty();
  }

  static Stream<Arguments> tokens() {
    return Stream.of(
        arguments(named("no token", (Supplier<String>) () -> null)),
        arguments(
            named(
                "a token the pod refuses, AIsolate's own realm's",
                (Supplier<String>) () -> Tokens.forOperator("nora", "password"))),
        arguments(
            named(
                "a person's valid one",
                (Supplier<String>) () -> Tokens.forUser("eric", "password"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tokens")
  void givenASecretThePodHoldsNoHashOf_whenAsked_then404WhateverTheToken(
      Supplier<String> token, CapturedOutput output) {
    // Arrange: a secret in form, the hash of which no entry holds
    HttpRequest.Builder request = entry().header("AIsolate-Lending", UNKNOWN_SECRET);

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, token.get()).build());

    // Assert: never the 401, which would say the token was looked at first
    assertTheLendingNotFound(response);
    assertThat(audit.lines()).isEmpty();
    assertThat(output.getAll()).doesNotContain(UNKNOWN_SECRET);
  }

  /**
   * Each the header's fields as sent, one value each. A trailing space is not among them: the
   * connector strips it before the gate reads the value, see {@link
   * #givenTheSecretWithATrailingSpace_whenAsked_thenTheConnectorHandsOverTheSecretAlone}.
   */
  static Stream<Arguments> nearForms() {
    return Stream.of(
        arguments(named("its hash", List.of(Lent.sha256Hex(SECRET)))),
        arguments(named("44 characters", List.of(SECRET + "A"))),
        arguments(named("42 characters", List.of(SECRET.substring(0, 42)))),
        arguments(named("base64 with padding", List.of(SECRET + "="))),
        arguments(named("the header twice, right then wrong", List.of(SECRET, UNKNOWN_SECRET))),
        arguments(named("the header twice, wrong then right", List.of(UNKNOWN_SECRET, SECRET))),
        arguments(named("the header twice, right both times", List.of(SECRET, SECRET))),
        arguments(named("right and wrong in one field", List.of(SECRET + ", " + UNKNOWN_SECRET))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("nearForms")
  void givenTheSecretInANearForm_whenAsked_then404(List<String> fields) {
    // Arrange: no token, so that a secret taken would be the 401
    HttpRequest.Builder request = entry();
    fields.forEach(field -> request.header("AIsolate-Lending", field));

    // Act
    HttpResponse<String> response = Http.send(request.build());

    // Assert
    assertTheLendingNotFound(response);
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenTheSecretWithATrailingSpace_whenAsked_thenTheConnectorHandsOverTheSecretAlone() {
    // Arrange: white space around a field's value is no part of it (RFC 9110, section 5.5), and the
    // connector drops it before any filter runs. A value handed over with the space is no secret
    // to the gate (LendingGateTest).
    HttpRequest request = entry().header("AIsolate-Lending", SECRET + " ").build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert: the secret itself was read, so the token's 401
    assertTheChatsUnauthorized(response);
    assertThat(audit.lines()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "GET, /",
    "GET, /.well-known/oauth-protected-resource",
    "GET, /v1/airlocks",
    "POST, " + CHAT,
    "POST, " + DOOR,
    "POST, /lending",
    "POST, /lending/mcp/",
    "POST, /lending/mcp/tools",
    "POST, /LENDING/MCP"
  })
  void givenTheRightSecret_whenAnotherPathIsAskedOnTheLendingPort_then404(
      String method, String path) {
    // Arrange: a person's valid token too, which every one of these would otherwise take
    HttpRequest.Builder request =
        request(lendingPort(path), method)
            .header("Content-Type", "application/json")
            .header("AIsolate-Lending", SECRET);

    // Act
    HttpResponse<String> response =
        Http.send(Http.bearer(request, Tokens.forUser("eric", "password")).build());

    // Assert
    assertTheLendingNotFound(response);
    assertThat(audit.lines()).isEmpty();
    assertThat(model.prompts()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"/lending/mcp", "/lending/%6Dcp"})
  void givenTheRightSecretAndNoToken_whenTheEntryIsAsked_then401WithTheChatsChallenge(String path) {
    // Arrange: the path is the entry's as the container decodes it, whatever its letters' form
    HttpRequest request =
        request(lendingPort(path), "POST")
            .header("Content-Type", "application/json")
            .header("AIsolate-Lending", SECRET)
            .build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert: past the gate, the token is the chat's to judge
    assertTheChatsUnauthorized(response);
    assertThat(audit.lines()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"aisolate-lending", "AISOLATE-LENDING", "aIsOlAtE-lEnDiNg"})
  void givenTheRightSecretUnderAnotherCaseOfTheHeadersName_whenAsked_thenProven(String name) {
    // Arrange: a header's name is the same name in any case
    HttpRequest request = entry().header(name, SECRET).build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert: it reaches the token's 401
    assertTheChatsUnauthorized(response);
  }

  static Stream<Arguments> theLendingPathOnTheChatPort() {
    List<Arguments> asked = new ArrayList<>();
    for (String path :
        List.of(
            "/lending/mcp",
            "/lending/%6Dcp",
            "/lending/./mcp",
            "//lending/mcp",
            "/lending/mcp;x")) {
      for (boolean secret : List.of(false, true)) {
        for (boolean token : List.of(false, true)) {
          asked.add(arguments(path, secret, token));
        }
      }
    }
    return asked.stream();
  }

  @ParameterizedTest(name = "{0}, secret {1}, token {2}")
  @MethodSource("theLendingPathOnTheChatPort")
  void givenTheChatPort_whenTheLendingPathIsAsked_then404WithOrWithoutTheSecretAndTheToken(
      String path, boolean secret, boolean token) {
    // Arrange: the port the Ingress reaches, the path in each form the container decodes to the
    // entry's
    HttpRequest.Builder request =
        request(URI.create("http://localhost:" + port + path), "POST")
            .header("Content-Type", "application/json");
    if (secret) {
      request.header("AIsolate-Lending", SECRET);
    }

    // Act
    HttpResponse<String> response =
        Http.send(Http.bearer(request, token ? Tokens.forUser("eric", "password") : null).build());

    // Assert: a lending's secret opens nothing there
    assertTheLendingNotFound(response);
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenTheLentFileRewritten_whenAskedAgain_thenTheNewFileDecides() throws IOException {
    // Arrange: both lendings proven by the controller's file
    assertTheChatsUnauthorized(Http.send(entry().header("AIsolate-Lending", SECRET).build()));
    JsonNode file = JSON.readTree(LENT_FILE.path("file").asString());
    String withoutWorkforceCost =
        "{\"to\":[" + JSON.writeValueAsString(lentTo(file, "budget-view")) + "]}";

    // Act: workforce-cost's lending withdrawn, with no restart
    write(withoutWorkforceCost);
    HttpResponse<String> withdrawn = Http.send(entry().header("AIsolate-Lending", SECRET).build());
    HttpResponse<String> kept = Http.send(entry().header("AIsolate-Lending", OTHER_SECRET).build());
    // Act: and made anew
    write(LENT_FILE.path("file").asString());
    HttpResponse<String> lentAnew = Http.send(entry().header("AIsolate-Lending", SECRET).build());

    // Assert
    assertTheLendingNotFound(withdrawn);
    assertTheChatsUnauthorized(kept);
    assertTheChatsUnauthorized(lentAnew);
    assertThat(audit.lines()).isEmpty();
  }

  /**
   * lent-file.json's cases of a file that is not the controller's, or of none, each sent with a
   * lending's secret: the pod lends nothing.
   */
  static Stream<Arguments> filesThatAreNotTheControllers() {
    Set<String> secrets =
        LENT_FILE.path("secrets").valueStream().map(JsonNode::asString).collect(Collectors.toSet());
    List<Arguments> cases = new ArrayList<>();
    LENT_FILE
        .path("cases")
        .forEach(c -> {
          if (c.has("file")
              && secrets.contains(c.path("secret").asString())
              && c.path("expect").path("holder").isNull()) {
            String file = c.path("file").isNull() ? null : c.path("file").asString();
            cases.add(arguments(named(c.path("id").asString(), file), c.path("secret").asString()));
          }
        });
    return cases.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("filesThatAreNotTheControllers")
  void givenNoLentFileOrOneThatIsNotTheControllers_whenAsked_then404(String file, String secret)
      throws IOException {
    // Arrange
    if (file == null) {
      Files.delete(lending.resolve(Lent.FILE));
    } else {
      write(file);
    }

    // Act
    HttpResponse<String> response = Http.send(entry().header("AIsolate-Lending", secret).build());

    // Assert
    assertTheLendingNotFound(response);
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenTheChatAndTheDoor_whenAskedOnTheirPort_thenAsBefore() {
    // Arrange: acme-hr answers with evidence alone
    model.toolCall("read_records", "{}").answerCiting("{f1}", "ev-1", "r1", "gross_salary");
    HttpRequest.Builder question =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + CHAT))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"hi\"}"));
    HttpRequest.Builder call =
        request(URI.create("http://localhost:" + port + DOOR), "POST")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream");

    // Act
    HttpResponse<String> answered =
        Http.send(Http.bearer(question, Tokens.forUser("eric", "password")).build());
    HttpResponse<String> listed =
        Http.send(
            Http.bearer(
                    call, Tokens.forUser(Keycloak.usersIssuerUri(), "agents", "eric", "password"))
                .build());

    // Assert: each answered, with the pod's own header that the lending port's 404 never carries
    assertThat(answered.statusCode()).isEqualTo(200);
    assertThat(answered.headers().firstValue(RevisionHeaderFilter.HEADER)).isPresent();
    assertThat(listed.statusCode()).isEqualTo(200);
  }

  private static void assertTheLendingNotFound(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.headers().allValues("Content-Type"))
        .containsExactly("application/problem+json");
    assertThat(response.body()).isEqualTo(NOT_FOUND);
    assertThat(response.headers().firstValue("WWW-Authenticate")).isEmpty();
    assertThat(response.headers().firstValue(RevisionHeaderFilter.HEADER)).isEmpty();
    assertThat(response.headers().map().keySet())
        .map(name -> name.toLowerCase(Locale.ROOT))
        .isSubsetOf(FRAMING);
  }

  private static void assertTheChatsUnauthorized(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.headers().firstValue("WWW-Authenticate"))
        .hasValue(
            "Bearer"
                + " resource_metadata=\"http://localhost:8080/.well-known/oauth-protected-resource\"");
    assertThat(response.body()).isEqualTo("{\"status\":401,\"title\":\"Unauthorized\"}");
  }

  /** A list at the entry, on the lending port, without a token or a secret yet. */
  private HttpRequest.Builder entry() {
    return request(lendingPort("/lending/mcp"), "POST").header("Content-Type", "application/json");
  }

  private URI lendingPort(String path) {
    return URI.create("http://localhost:" + lendingConnector.getLocalPort() + path);
  }

  /** A body with every method but GET's, so that a POST is one a client would send. */
  private static HttpRequest.Builder request(URI uri, String method) {
    return HttpRequest.newBuilder(uri)
        .method(
            method,
            "GET".equals(method)
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(LIST));
  }

  private static JsonNode lentTo(JsonNode file, String airlock) {
    return file.path("to")
        .valueStream()
        .filter(entry -> airlock.equals(entry.path("airlock").asString()))
        .findFirst()
        .orElseThrow();
  }

  private static void write(String text) throws IOException {
    Files.writeString(lending.resolve(Lent.FILE), text);
  }

  private static JsonNode lentFile() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "lending", "lent-file.json").toFile());
  }
}
