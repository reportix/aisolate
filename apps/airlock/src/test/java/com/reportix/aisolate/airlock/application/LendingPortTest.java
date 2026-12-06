package com.reportix.aisolate.airlock.application;

import static com.reportix.aisolate.airlock.support.LentFixture.OTHER_SECRET;
import static com.reportix.aisolate.airlock.support.LentFixture.SECRET;
import static com.reportix.aisolate.airlock.support.LentFixture.UNKNOWN_SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.infrastructure.config.RevisionHeaderFilter;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.LentFixture;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.config.Lent;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.apache.juli.logging.LogFactory;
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
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The lending port of a chat version's pod, before the entry's controller, with real Keycloak
 * tokens: everything on it but a proven request to the entry is one 404, decided before any token
 * is read, and the entry's path is that 404 on the pod's own port. That holds for what the
 * connector refuses itself and dispatches to the error page too. The documents are the chat's,
 * served for acme-hr's v1 alone, as a cluster's pod serves one version: the version it lends from.
 * The lent file is lent-file.json's, two borrowing airlocks and their secrets.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(
    initializers = {AirlockTestConfig.class, ChatEndpointSecurityTest.Documents.class})
@Import(LendingPortTest.Stubs.class)
@ExtendWith(OutputCaptureExtension.class)
class LendingPortTest {

  /** Every token the pod decoded, so that a test shows none was looked at. */
  static final AtomicInteger DECODED = new AtomicInteger();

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

    /** The resource server's decoder, counting each call before it decodes. */
    @Bean
    static BeanPostProcessor countedJwtDecoder() {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
          if (bean instanceof JwtDecoder decoder) {
            return (JwtDecoder)
                token -> {
                  DECODED.incrementAndGet();
                  return decoder.decode(token);
                };
          }
          return bean;
        }
      };
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String NOT_FOUND = "{\"status\":404,\"title\":\"Not Found\"}";

  /** What a 404 of the port may carry: the HTTP server's own framing, no header of the pod's. */
  private static final Set<String> FRAMING =
      Set.of("content-type", "content-length", "date", "connection", "keep-alive");

  private static final String CHAT = "/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/chat";

  private static final String DOOR = "/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/mcp";

  private static final String LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";

  /**
   * The methods Spring Security's 401 names in Allow when the connector refuses a TRACE. Tomcat
   * lists them from a HashSet (StandardWrapper.getServletMethods), so their order is none the pod
   * fixes: a Tomcat or JDK bump may change it.
   */
  private static final Set<String> ALLOWED =
      Set.of("HEAD", "DELETE", "POST", "GET", "OPTIONS", "PUT");

  /** The logger of the connector's parsing, which quotes a header line it refuses whole. */
  private static final String PARSING_LOGGER = "org.apache.coyote.http11.Http11Processor";

  @TempDir static Path lending;

  @DynamicPropertySource
  static void lendingPort(DynamicPropertyRegistry properties) {
    properties.add("aisolate.lending.dir", lending::toString);
    properties.add("aisolate.lending.port", () -> "0");
    properties.add("aisolate.airlock", () -> "acme-hr");
    properties.add("aisolate.version", () -> "v1");
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired Connector lendingConnector;
  @Autowired ScriptedChatModel model;

  @BeforeEach
  void theControllersFile() throws IOException {
    model.reset();
    LentFixture.write(lending);
  }

  static Stream<Arguments> anythingAsked() {
    List<Arguments> asked = new ArrayList<>();
    for (String method : List.of("GET", "POST", "DELETE", "OPTIONS", "TRACE")) {
      for (String path :
          List.of(
              "/lending/mcp",
              "/",
              "/v1/airlocks",
              "/actuator/health",
              "/.well-known/oauth-protected-resource",
              CHAT,
              DOOR,
              "/WEB-INF/x",
              "/META-INF/x",
              "/web-inf/web.xml")) {
        asked.add(arguments(method, path));
      }
    }
    return asked.stream();
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("anythingAsked")
  void givenNoSecret_whenAnythingIsAskedOnTheLendingPort_thenTheSame404AndNoLine(
      String method, String path) {
    // Arrange: an OPTIONS is a browser's preflight; a TRACE and a path under WEB-INF or META-INF
    // the connector refuses itself, and dispatches to the error page
    List<String> headers =
        "OPTIONS".equals(method)
            ? List.of("Origin: http://localhost:3000", "Access-Control-Request-Method: POST")
            : List.of();

    // Act
    Answer answer = send(lendingConnector.getLocalPort(), method, path, headers);

    // Assert
    assertTheLendingNotFound(answer);
    assertThat(audit.lines()).isEmpty();
  }

  static Stream<Arguments> tokensAtThreePlaces() {
    List<Arguments> asked = new ArrayList<>();
    List<Arguments> tokens =
        List.of(
            arguments(named("no token", (Supplier<String>) () -> null)),
            arguments(
                named(
                    "a token the pod refuses, AIsolate's own realm's",
                    (Supplier<String>) () -> Tokens.forOperator("nora", "password"))),
            arguments(
                named(
                    "a person's valid one",
                    (Supplier<String>) () -> Tokens.forUser("eric", "password"))));
    for (String asks : List.of("POST /lending/mcp", "TRACE /other", "GET /WEB-INF/x")) {
      for (Arguments token : tokens) {
        asked.add(arguments(asks, token.get()[0]));
      }
    }
    return asked.stream();
  }

  @ParameterizedTest(name = "{0}, {1}")
  @MethodSource("tokensAtThreePlaces")
  void givenASecretThePodHoldsNoHashOf_whenAsked_then404WhateverTheToken(
      String asks, Supplier<String> token, CapturedOutput output) {
    // Arrange: a secret in form, the hash of which no entry holds
    String bearer = token.get();
    List<String> headers = new ArrayList<>(List.of("AIsolate-Lending: " + UNKNOWN_SECRET));
    if (bearer != null) {
      headers.add("Authorization: Bearer " + bearer);
    }
    String[] methodAndPath = asks.split(" ");
    int decodedBefore = DECODED.get();

    // Act
    Answer answer =
        send(lendingConnector.getLocalPort(), methodAndPath[0], methodAndPath[1], headers);
    int decodedOnTheLendingPort = DECODED.get() - decodedBefore;
    int decodedBeforeTheChatPort = DECODED.get();
    HttpResponse<String> control =
        Http.send(
            Http.bearer(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/airlocks")),
                    bearer)
                .build());
    int decodedOnTheChatPort = DECODED.get() - decodedBeforeTheChatPort;

    // Assert: never the 401, and no token decoded, which would say it was looked at first; the
    // same token on the chat port is decoded, so the count sees a decode where there is one
    assertTheLendingNotFound(answer);
    assertThat(decodedOnTheLendingPort).isZero();
    assertThat(control.statusCode()).isIn(200, 401);
    assertThat(decodedOnTheChatPort).isEqualTo(bearer == null ? 0 : 1);
    assertThat(audit.lines()).isEmpty();
    assertNoLineHolds(output, UNKNOWN_SECRET);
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
  void givenTheSecretInANearForm_whenAsked_then404(List<String> fields, CapturedOutput output) {
    // Arrange: no token, so that a secret taken would be the 401
    HttpRequest.Builder request = entry();
    fields.forEach(field -> request.header("AIsolate-Lending", field));

    // Act
    HttpResponse<String> response = Http.send(request.build());

    // Assert
    assertTheLendingNotFound(response);
    assertThat(audit.lines()).isEmpty();
    assertNoLineHolds(output, SECRET.substring(0, 42));
    fields.forEach(field -> assertNoLineHolds(output, field));
  }

  @Test
  void givenTheSecretWithATrailingSpace_whenAsked_thenTheConnectorHandsOverTheSecretAlone(
      CapturedOutput output) {
    // Arrange: white space around a field's value is no part of it (RFC 9110, section 5.5), and the
    // connector drops it before any filter runs. A value handed over with the space is no secret
    // to the gate (LendingGateTest).
    HttpRequest request = entry().header("AIsolate-Lending", SECRET + " ").build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert: the secret itself was read, so the token's 401
    assertTheChatsUnauthorized(response);
    assertThat(audit.lines()).isEmpty();
    assertNoLineHolds(output, SECRET, Lent.sha256Hex(SECRET));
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
    "POST, /LENDING/MCP",
    "TRACE, /other",
    "GET, /WEB-INF/x"
  })
  void givenTheRightSecret_whenAnotherPathIsAskedOnTheLendingPort_then404(
      String method, String path, CapturedOutput output) {
    // Arrange: a person's valid token too, which every one of these would otherwise take
    List<String> headers =
        List.of(
            "Content-Type: application/json",
            "AIsolate-Lending: " + SECRET,
            "Authorization: Bearer " + Tokens.forUser("eric", "password"));
    int decodedBefore = DECODED.get();

    // Act
    Answer answer = send(lendingConnector.getLocalPort(), method, path, headers);

    // Assert
    assertTheLendingNotFound(answer);
    assertThat(DECODED.get() - decodedBefore).isZero();
    assertThat(audit.lines()).isEmpty();
    assertThat(model.prompts()).isEmpty();
    assertNoLineHolds(output, SECRET, Lent.sha256Hex(SECRET));
  }

  @ParameterizedTest
  @ValueSource(strings = {"/lending/mcp", "/lending/%6Dcp"})
  void givenTheRightSecretAndNoToken_whenTheEntryIsAsked_then401WithTheChatsChallenge(
      String path, CapturedOutput output) {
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
    assertNoLineHolds(output, SECRET, Lent.sha256Hex(SECRET));
  }

  @Test
  void givenTheRightSecret_whenTheEntryIsTraced_thenSpringSecuritysAnswerAndNotTheGates(
      CapturedOutput output) {
    // Arrange: a proven request to the entry whose answer the connector refuses: its error page
    // goes on, as a proven request's does
    List<String> headers = List.of("AIsolate-Lending: " + SECRET);

    // Act
    Answer answer = send(lendingConnector.getLocalPort(), "TRACE", "/lending/mcp", headers);

    // Assert: Spring Security's 401, with the connector's Allow, which the gate's 404 never has
    assertThat(answer.status()).isEqualTo(401);
    assertThat(answer.header("WWW-Authenticate"))
        .containsExactly(
            "Bearer"
                + " resource_metadata=\"http://localhost:8080/.well-known/oauth-protected-resource\"");
    assertThat(answer.header("Allow"))
        .singleElement()
        .satisfies(
            allow -> assertThat(allow.split(",\\s*")).containsExactlyInAnyOrderElementsOf(ALLOWED));
    assertThat(answer.body()).isEqualTo("{\"status\":401,\"title\":\"Unauthorized\"}");
    assertThat(audit.lines()).isEmpty();
    assertNoLineHolds(output, SECRET, Lent.sha256Hex(SECRET));
  }

  @ParameterizedTest
  @ValueSource(strings = {"aisolate-lending", "AISOLATE-LENDING", "aIsOlAtE-lEnDiNg"})
  void givenTheRightSecretUnderAnotherCaseOfTheHeadersName_whenAsked_thenProven(
      String name, CapturedOutput output) {
    // Arrange: a header's name is the same name in any case
    HttpRequest request = entry().header(name, SECRET).build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert: it reaches the token's 401
    assertTheChatsUnauthorized(response);
    assertNoLineHolds(output, SECRET, Lent.sha256Hex(SECRET));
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
      String path, boolean secret, boolean token, CapturedOutput output) {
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
    assertNoLineHolds(output, SECRET, Lent.sha256Hex(SECRET));
  }

  @ParameterizedTest
  @ValueSource(strings = {"/lending/mcp", "/lending/%6Dcp;x=1", "//lending/./mcp"})
  void givenTheChatPort_whenTheLendingPathIsTraced_then404(String path, CapturedOutput output) {
    // Arrange: the connector refuses a TRACE itself and dispatches its error to the error page,
    // which is judged by the path the request arrived with
    List<String> headers =
        List.of(
            "AIsolate-Lending: " + SECRET,
            "Authorization: Bearer " + Tokens.forUser("eric", "password"));
    int decodedBefore = DECODED.get();

    // Act
    Answer answer = send(port, "TRACE", path, headers);

    // Assert
    assertTheLendingNotFound(answer);
    assertThat(DECODED.get() - decodedBefore).isZero();
    assertNoLineHolds(output, SECRET, Lent.sha256Hex(SECRET));
  }

  @ParameterizedTest
  @CsvSource({"TRACE, /other", "GET, /WEB-INF/x"})
  void givenTheChatPort_whenTheConnectorRefusesAnotherPath_thenItsErrorPageAsBefore(
      String method, String path) {
    // Act: any other error page of the pod's own port is none of the lending port's filter's
    Answer answer = send(port, method, path, List.of());

    // Assert
    assertThat(answer.status()).isEqualTo(401);
    assertThat(answer.header("WWW-Authenticate")).hasSize(1);
    assertThat(answer.body()).isEqualTo("{\"status\":401,\"title\":\"Unauthorized\"}");
  }

  @Test
  void givenTheLentFileRewritten_whenAskedAgain_thenTheNewFileDecides(CapturedOutput output)
      throws IOException {
    // Arrange: both lendings proven by the controller's file
    assertTheChatsUnauthorized(Http.send(entry().header("AIsolate-Lending", SECRET).build()));
    JsonNode file = JSON.readTree(LentFixture.TEXT);
    String withoutWorkforceCost =
        "{\"to\":[" + JSON.writeValueAsString(lentTo(file, "budget-view")) + "]}";

    // Act: workforce-cost's lending withdrawn, with no restart
    LentFixture.write(lending, withoutWorkforceCost);
    HttpResponse<String> withdrawn = Http.send(entry().header("AIsolate-Lending", SECRET).build());
    HttpResponse<String> kept = Http.send(entry().header("AIsolate-Lending", OTHER_SECRET).build());
    // Act: and made anew
    LentFixture.write(lending);
    HttpResponse<String> lentAnew = Http.send(entry().header("AIsolate-Lending", SECRET).build());

    // Assert
    assertTheLendingNotFound(withdrawn);
    assertTheChatsUnauthorized(kept);
    assertTheChatsUnauthorized(lentAnew);
    assertThat(audit.lines()).isEmpty();
    assertNoLineHolds(output, SECRET, OTHER_SECRET);
  }

  /**
   * lent-file.json's cases of a file that is not the controller's, or of none, each sent with a
   * lending's secret: the pod lends nothing.
   */
  static Stream<Arguments> filesThatAreNotTheControllers() {
    Set<String> secrets =
        LentFixture.CASES
            .path("secrets")
            .valueStream()
            .map(JsonNode::asString)
            .collect(Collectors.toSet());
    List<Arguments> cases = new ArrayList<>();
    LentFixture.CASES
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
  void givenNoLentFileOrOneThatIsNotTheControllers_whenAsked_then404(
      String file, String secret, CapturedOutput output) throws IOException {
    // Arrange
    if (file == null) {
      Files.delete(lending.resolve(Lent.FILE));
    } else {
      LentFixture.write(lending, file);
    }

    // Act
    HttpResponse<String> response = Http.send(entry().header("AIsolate-Lending", secret).build());

    // Assert
    assertTheLendingNotFound(response);
    assertThat(audit.lines()).isEmpty();
    assertNoLineHolds(output, secret);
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

  /** The secret's line, each way the connector refuses it, with the right secret in it. */
  static Stream<Arguments> headerLinesTheConnectorRefuses() {
    return Stream.of(
        arguments(named("a control character after it", "AIsolate-Lending: " + SECRET + "\u0001")),
        arguments(named("DEL after it", "AIsolate-Lending: " + SECRET + "\u007f")),
        arguments(named("NUL within it", "AIsolate-Lending: " + SECRET + "\u0000x")),
        arguments(named("a space before the colon", "AIsolate-Lending : " + SECRET)),
        arguments(named("a name that is no token", "AIsolate(Lending: " + SECRET)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("headerLinesTheConnectorRefuses")
  void givenTheSecretInAHeaderLineTheConnectorRefuses_whenSent_thenItsOwn400AndNoLineHoldsIt(
      String line, CapturedOutput output) {
    // Arrange: the connector logs the first header line it refuses, whole, unless told otherwise
    List<String> headers = List.of(line);

    // Act
    Answer answer = send(lendingConnector.getLocalPort(), "POST", "/lending/mcp", headers);

    // Assert: the connector's own answer, before any filter, and the line in no log line
    assertThat(answer.status()).isEqualTo(400);
    assertThat(answer.header("WWW-Authenticate")).isEmpty();
    assertThat(audit.lines()).isEmpty();
    assertNoLineHolds(output, SECRET, "AIsolate-Lending:");
  }

  @Test
  void givenThePod_whenStarted_thenTheConnectorsParsingLoggerHasInfoOff() {
    // Act: as the connector asks (Tomcat's own logging), and as the pod's logging has it
    boolean connectorLogsInfo = LogFactory.getLog(PARSING_LOGGER).isInfoEnabled();
    boolean podLogsInfo = LoggerFactory.getLogger(PARSING_LOGGER).isInfoEnabled();

    // Assert: Tomcat writes its first refused header line at INFO, so INFO off is what keeps a
    // secret or a token out of every line; later ones it writes at DEBUG
    assertThat(connectorLogsInfo).isFalse();
    assertThat(podLogsInfo).isFalse();
    assertThat(LoggerFactory.getLogger(PARSING_LOGGER).isWarnEnabled()).isTrue();
  }

  /** A response as read off the wire: its status, its headers by lowercase name, its body. */
  record Answer(int status, Map<String, List<String>> headers, String body) {

    static Answer of(HttpResponse<String> response) {
      Map<String, List<String>> headers = new TreeMap<>();
      response
          .headers()
          .map()
          .forEach((name, values) -> headers.put(name.toLowerCase(Locale.ROOT), values));
      return new Answer(response.statusCode(), headers, response.body());
    }

    List<String> header(String name) {
      return headers.getOrDefault(name.toLowerCase(Locale.ROOT), List.of());
    }
  }

  private static void assertTheLendingNotFound(HttpResponse<String> response) {
    assertTheLendingNotFound(Answer.of(response));
  }

  private static void assertTheLendingNotFound(Answer answer) {
    assertThat(answer.status()).isEqualTo(404);
    assertThat(answer.header("Content-Type")).containsExactly("application/problem+json");
    assertThat(answer.body()).isEqualTo(NOT_FOUND);
    assertThat(answer.header("WWW-Authenticate")).isEmpty();
    assertThat(answer.header("Allow")).isEmpty();
    assertThat(answer.header(RevisionHeaderFilter.HEADER)).isEmpty();
    assertThat(answer.headers().keySet()).isSubsetOf(FRAMING);
  }

  private static void assertTheChatsUnauthorized(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.headers().firstValue("WWW-Authenticate"))
        .hasValue(
            "Bearer"
                + " resource_metadata=\"http://localhost:8080/.well-known/oauth-protected-resource\"");
    assertThat(response.body()).isEqualTo("{\"status\":401,\"title\":\"Unauthorized\"}");
  }

  /** No line the pod wrote, through any logger, holds any of these texts. */
  private static void assertNoLineHolds(CapturedOutput output, String... texts) {
    assertThat(output.getAll()).doesNotContain(texts);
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

  /**
   * Sent as a client sends it: through the JDK's client, or over a socket of its own for what that
   * client refuses to send, a TRACE or a header line that is not HTTP's. Each header is {@code
   * name: value}.
   */
  private static Answer send(int port, String method, String path, List<String> headers) {
    boolean wellFormed =
        headers.stream().allMatch(header -> header.matches("[A-Za-z-]+: [\\x20-\\x7e]*"));
    if (!"TRACE".equals(method) && wellFormed) {
      HttpRequest.Builder request = request(URI.create("http://localhost:" + port + path), method);
      headers.forEach(header -> {
        String[] nameAndValue = header.split(": ", 2);
        request.header(nameAndValue[0], nameAndValue[1]);
      });
      return Answer.of(Http.send(request.build()));
    }
    return overASocket(port, method, path, headers);
  }

  /** The request's bytes as written, one connection, closed after the answer. */
  private static Answer overASocket(int port, String method, String path, List<String> headers) {
    StringBuilder request = new StringBuilder(method + " " + path + " HTTP/1.1\r\n");
    request.append("Host: localhost:").append(port).append("\r\n");
    request.append("Connection: close\r\n");
    headers.forEach(header -> request.append(header).append("\r\n"));
    String body = "TRACE".equals(method) || "GET".equals(method) ? "" : LIST;
    if (!body.isEmpty()) {
      request.append("Content-Length: ").append(body.length()).append("\r\n");
    }
    request.append("\r\n").append(body);
    try (Socket socket = new Socket("localhost", port)) {
      socket.setSoTimeout(10_000);
      socket.getOutputStream().write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
      String answer =
          new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
      String[] headAndBody = answer.split("\r\n\r\n", 2);
      String[] lines = headAndBody[0].split("\r\n");
      Map<String, List<String>> answered = new TreeMap<>();
      for (String line : List.of(lines).subList(1, lines.length)) {
        int colon = line.indexOf(':');
        answered
            .computeIfAbsent(
                line.substring(0, colon).toLowerCase(Locale.ROOT), name -> new ArrayList<>())
            .add(line.substring(colon + 1).strip());
      }
      return new Answer(
          Integer.parseInt(lines[0].split(" ")[1]),
          answered,
          headAndBody.length > 1 ? headAndBody[1] : "");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static JsonNode lentTo(JsonNode file, String airlock) {
    return file.path("to")
        .valueStream()
        .filter(entry -> airlock.equals(entry.path("airlock").asString()))
        .findFirst()
        .orElseThrow();
  }
}
