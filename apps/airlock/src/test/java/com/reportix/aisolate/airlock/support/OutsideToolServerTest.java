package com.reportix.aisolate.airlock.support;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.nimbusds.jose.JOSEObjectType;
import com.reportix.aisolate.airlock.infrastructure.http.ServerSentEvents;
import com.reportix.aisolate.airlock.support.OutsideToolServer.Received;
import com.reportix.aisolate.airlock.support.OutsideToolServer.TokenCheck;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The fake outside tool server every connector test is judged against: that it refuses each token
 * not meant for it, keeps to MCP 2025-06-18's streamable HTTP transport as strictly as a server
 * may, and answers each tool as its case says. A lenient fake would make those tests prove nothing.
 *
 * <p>No assertion shows a real token: they are compared, and claims read from a decoded payload.
 */
class OutsideToolServerTest {

  /** Numbers as written, so that {@code 78000.00} is read as it was sent. */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private static final String CLIENT = "aisolate";

  private static final String SECRET = "aisolate-exchange-secret";

  private static final String ARCHIVE_API = "archive-api";

  private static final String ACCESS_TOKEN = "urn:ietf:params:oauth:token-type:access_token";

  /** What {@link TokenCheck#anyBearer()} takes: no real token, so it may show. */
  private static final String ANY = "outside-test-token";

  private static final String ACCEPT = "application/json, text/event-stream";

  /** The design's cases, in the order the fake lists them. */
  private static final List<String> TOOLS =
      List.of(
          "search_minutes",
          "list_minutes",
          "minute_record",
          "read_minute",
          "minute_pages",
          "minute_scan",
          "scan_only",
          "nested_minutes",
          "own_minutes",
          "many_minutes",
          "wide_minutes",
          "long_minute",
          "failing_search",
          "broken_search",
          "slow_search",
          "huge_search",
          "moved_search",
          "asking_search",
          "garbled_search",
          "unmarked_search",
          "writing_search",
          "verbose_search",
          "not_lent_search");

  private OutsideToolServer server;

  @AfterEach
  void stop() {
    if (server != null) {
      server.close();
    }
  }

  @Test
  void givenAPersonsAIsolateToken_whenSent_then401AndRecordedRefused() {
    // Arrange: eric's token as the chat obtains it, which names AIsolate as its audience
    server = OutsideToolServer.start(keycloak(ARCHIVE_API, CLIENT));
    String eric = Tokens.forUser("eric", "password");

    // Act
    HttpResponse<String> response = post(initialize(1), handshakeHeaders(eric));

    // Assert: refused, and recorded with the claims its signature vouches for
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
    assertThat(server.received())
        .singleElement()
        .satisfies(received -> {
          assertThat(received.refused()).isTrue();
          assertThat(received.method()).isEqualTo("initialize");
          assertThat(received.audience()).contains("aisolate").doesNotContain(ARCHIVE_API);
          assertThat(received.client()).isEqualTo("acme-chat");
        });
    assertThat(server.acceptedTokens().isEmpty()).as("no token accepted").isTrue();
  }

  @Test
  void givenAnExchangedTokenForArchiveApi_whenSent_thenAnsweredAndItsSubjectRecorded() {
    // Arrange
    server = OutsideToolServer.start(keycloak(ARCHIVE_API, CLIENT));
    String eric = Tokens.forUser("eric", "password");
    String exchanged = exchanged(eric, ARCHIVE_API);

    // Act
    HttpResponse<String> response = post(initialize(1), handshakeHeaders(exchanged));

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("result").path("protocolVersion").asString())
        .isEqualTo("2025-06-18");
    Received received = server.received().getFirst();
    assertThat(received.refused()).isFalse();
    assertThat(received.subject()).isNotBlank().isEqualTo(claims(eric).path("sub").asString());
    assertThat(received.audience()).containsExactly(ARCHIVE_API);
    assertThat(received.client()).isEqualTo(CLIENT);
    assertThat(server.acceptedTokens().equals(List.of(exchanged)))
        .as("the exchanged token, the one accepted")
        .isTrue();
  }

  /**
   * A token the server must refuse, and the server's audience and client. The realm gives no token
   * for ledger-api ({@code aisolate} may not ask for it), so a token for one server is sent to the
   * other the other way round: archive-api's to ledger-api's.
   */
  record NotForIt(Supplier<String> token, String audience, String client) {}

  static Stream<Arguments> tokensNotForIt() {
    Supplier<String> forArchiveApi =
        () -> exchanged(Tokens.forUser("eric", "password"), ARCHIVE_API);
    return Stream.of(
        arguments(
            named(
                "a token for archive-api, at ledger-api's server",
                new NotForIt(forArchiveApi, "ledger-api", CLIENT))),
        arguments(
            named(
                "a token for archive-api that names aisolate too",
                new NotForIt(
                    () -> {
                      String both = exchanged(Tokens.forUser("eric", "password"), null);
                      assertThat(strings(claims(both).path("aud")))
                          .as("the case's token")
                          .contains(ARCHIVE_API, CLIENT);
                      return both;
                    },
                    ARCHIVE_API,
                    CLIENT))),
        arguments(
            named(
                "a token for archive-api issued to another client",
                new NotForIt(forArchiveApi, ARCHIVE_API, "aisolate-closed"))),
        arguments(
            named(
                "a token of another realm, signed by its key",
                new NotForIt(() -> Tokens.forOperator("nora", "password"), ARCHIVE_API, CLIENT))),
        arguments(
            named(
                "a bearer that is no token",
                new NotForIt(() -> "not-a-token", ARCHIVE_API, CLIENT))),
        arguments(named("no bearer", new NotForIt(() -> null, ARCHIVE_API, CLIENT))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tokensNotForIt")
  void givenATokenNotMeantForThisServer_whenSent_then401AndRecordedRefused(NotForIt notForIt) {
    // Arrange
    server = OutsideToolServer.start(keycloak(notForIt.audience(), notForIt.client()));
    String token = notForIt.token().get();

    // Act
    HttpResponse<String> response = post(initialize(1), handshakeHeaders(token));

    // Assert
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(server.received()).singleElement().satisfies(r -> assertThat(r.refused()).isTrue());
    assertThat(server.acceptedTokens().isEmpty()).as("no token accepted").isTrue();
  }

  /** A token of the test's own issuer, for archive-api, and the status the server answers it. */
  record Checked(UnaryOperator<Map<String, Object>> claims, JOSEObjectType type, int status) {}

  static Stream<Arguments> tokensTheChecksJudge() {
    return Stream.of(
        arguments(
            named(
                "a token of its issuer for it, the case that shows the check can accept",
                new Checked(claims -> claims, JOSEObjectType.JWT, 200))),
        arguments(
            named(
                "a token that ended a second ago",
                new Checked(
                    claims -> {
                      claims.put("exp", Instant.now().getEpochSecond() - 1);
                      return claims;
                    },
                    JOSEObjectType.JWT,
                    401))),
        arguments(
            named(
                "a token not valid for thirty seconds more",
                new Checked(
                    claims -> {
                      claims.put("nbf", Instant.now().getEpochSecond() + 30);
                      return claims;
                    },
                    JOSEObjectType.JWT,
                    401))),
        arguments(
            named(
                "a token of another type, a logout token's",
                new Checked(claims -> claims, new JOSEObjectType("logout+jwt"), 401))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tokensTheChecksJudge")
  void givenATokenSpringsDefaultChecksJudge_whenSent_thenAnsweredAsTheyJudgeIt(Checked checked) {
    // Arrange: an issuer of the test's own, whose tokens may hold any times and any type; Spring's
    // checks with no clock skew judge them, as they judge the realm's
    try (TestIssuer issuer = TestIssuer.start()) {
      server =
          OutsideToolServer.start(
              TokenCheck.keycloak(issuer.jwkSetUri(), TestIssuer.ISSUER, ARCHIVE_API, CLIENT));
      long now = Instant.now().getEpochSecond();
      Map<String, Object> claims = new LinkedHashMap<>();
      claims.put("iss", TestIssuer.ISSUER);
      claims.put("sub", "eric-subject");
      claims.put("aud", ARCHIVE_API);
      claims.put("azp", CLIENT);
      claims.put("iat", now);
      claims.put("exp", now + 60);
      String token = issuer.signed(checked.type(), checked.claims().apply(claims));

      // Act
      HttpResponse<String> response = post(initialize(1), handshakeHeaders(token));

      // Assert
      assertThat(response.statusCode()).isEqualTo(checked.status());
      assertThat(server.received())
          .singleElement()
          .satisfies(r -> assertThat(r.refused()).isEqualTo(checked.status() == 401));
      assertThat(server.acceptedTokens().contains(token))
          .as("the token accepted")
          .isEqualTo(checked.status() == 200);
    }
  }

  @Test
  void givenAServerGivingSessions_whenRequestsFollowTheHandshake_thenEachNeedsItsSession() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    server.sessions(true);
    HttpResponse<String> initialized = post(initialize(1), handshakeHeaders(ANY));
    String session = initialized.headers().firstValue("Mcp-Session-Id").orElse("");

    // Act
    int notified = post(notification("notifications/initialized"), headers(session)).statusCode();
    int without = post(request(2, "tools/list", null), headers(null)).statusCode();
    int with = post(request(3, "tools/list", null), headers(session)).statusCode();
    server.forgetSessions();
    int forgotten = post(request(4, "tools/list", null), headers(session)).statusCode();
    String renewed =
        post(initialize(5), handshakeHeaders(ANY))
            .headers()
            .firstValue("Mcp-Session-Id")
            .orElse("");

    // Assert: 32 random hex characters, each given once and kept for the measured test
    assertThat(session.matches("[0-9a-f]{32}")).as("a session of 32 hex characters").isTrue();
    assertThat(renewed.matches("[0-9a-f]{32}") && !renewed.equals(session))
        .as("a new session after the first was forgotten")
        .isTrue();
    assertThat(server.sessionIds().equals(List.of(session, renewed)))
        .as("every session it gave, in order")
        .isTrue();
    assertThat(List.of(notified, without, with, forgotten)).containsExactly(202, 400, 200, 404);
  }

  @Test
  void givenAServerGivingNoSession_whenRequestsFollowTheHandshake_thenAnsweredWithoutOne() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    server.sessions(false);

    // Act
    HttpResponse<String> initialized = post(initialize(1), handshakeHeaders(ANY));
    int listed = post(request(2, "tools/list", null), headers(null)).statusCode();

    // Assert
    assertThat(initialized.statusCode()).isEqualTo(200);
    assertThat(initialized.headers().firstValue("Mcp-Session-Id").isEmpty())
        .as("no session given")
        .isTrue();
    assertThat(listed).isEqualTo(200);
    assertThat(server.sessionIds()).isEmpty();
  }

  /** A request that breaks the transport: its HTTP method, body, headers and the status it gets. */
  record Broken(
      String method, String body, UnaryOperator<Map<String, String>> headers, int status) {

    static Broken header(String name, String value, int status) {
      return new Broken(
          "POST",
          request(9, "tools/list", null),
          headers -> {
            if (value == null) {
              headers.remove(name);
            } else {
              headers.put(name, value);
            }
            return headers;
          },
          status);
    }

    static Broken body(String body, int status) {
      return new Broken("POST", body, headers -> headers, status);
    }
  }

  static Stream<Arguments> transportBroken() {
    return Stream.of(
        arguments(named("no bearer", Broken.header("Authorization", null, 401))),
        arguments(
            named(
                "a scheme other than Bearer",
                Broken.header("Authorization", "Basic b3V0c2lkZQ==", 401))),
        arguments(
            named(
                "an Accept without event streams",
                Broken.header("Accept", "application/json", 406))),
        arguments(named("no Accept", Broken.header("Accept", null, 406))),
        arguments(
            named(
                "a body that is not JSON's type",
                Broken.header("Content-Type", "text/plain", 415))),
        arguments(
            named("no MCP-Protocol-Version", Broken.header("MCP-Protocol-Version", null, 400))),
        arguments(
            named(
                "another MCP-Protocol-Version",
                Broken.header("MCP-Protocol-Version", "2025-03-26", 400))),
        arguments(named("no session", Broken.header("Mcp-Session-Id", null, 400))),
        arguments(
            named(
                "a session it never gave",
                Broken.header("Mcp-Session-Id", "0123456789abcdef0123456789abcdef", 404))),
        arguments(named("a GET, which opens no stream here", new Broken("GET", null, h -> h, 405))),
        arguments(named("a DELETE", new Broken("DELETE", null, h -> h, 405))),
        arguments(named("a body that is no JSON", Broken.body("{\"jsonrpc\":", 400))),
        arguments(
            named(
                "a batch, which 2025-06-18 removed",
                Broken.body("[" + request(9, "tools/list", null) + "]", 400))),
        arguments(
            named("no jsonrpc 2.0", Broken.body("{\"id\":9,\"method\":\"tools/list\"}", 400))),
        arguments(
            named(
                "an id that is null",
                Broken.body("{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"tools/list\"}", 400))),
        arguments(
            named(
                "a response to a request it never sent",
                Broken.body("{\"jsonrpc\":\"2.0\",\"id\":\"never\",\"result\":{}}", 400))),
        arguments(named("an initialize within a session", Broken.body(initialize(9), 400))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("transportBroken")
  void givenARequestThatBreaksTheTransport_whenSent_thenRefusedWithItsStatus(Broken broken) {
    // Arrange: past the handshake, so that only the case's own fault is wrong
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session = handshake();
    HttpRequest.Builder request =
        HttpRequest.newBuilder(server.url())
            .method(
                broken.method(),
                broken.body() == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(broken.body()));
    broken.headers().apply(headers(session)).forEach(request::header);

    // Act
    HttpResponse<String> response = Http.send(request.build());

    // Assert
    assertThat(response.statusCode()).isEqualTo(broken.status());
  }

  static Stream<Arguments> unanswerable() {
    return Stream.of(
        arguments(named("a method it does not know", request(7, "resources/list", null)), -32601),
        arguments(
            named(
                "a tool it does not have", request(7, "tools/call", "{\"name\":\"no_such_tool\"}")),
            -32602),
        arguments(named("a call that names no tool", request(7, "tools/call", "{}")), -32602),
        arguments(
            named(
                "arguments that are no object",
                request(7, "tools/call", "{\"name\":\"minute_record\",\"arguments\":[1]}")),
            -32602),
        arguments(
            named("a cursor it never gave", request(7, "tools/list", "{\"cursor\":\"elsewhere\"}")),
            -32602));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("unanswerable")
  void givenARequestItCannotAnswer_whenSent_thenTheProtocolsErrorForItsId(String body, int code) {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session = handshake();

    // Act
    HttpResponse<String> response = post(body, headers(session));

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode answer = JSON.readTree(response.body());
    assertThat(answer.path("id").asInt()).isEqualTo(7);
    assertThat(answer.path("error").path("code").asInt()).isEqualTo(code);
    assertThat(answer.has("result")).isFalse();
  }

  @Test
  void givenPagesOfTen_whenListedToTheEnd_thenEveryToolInOrderEachMarkedAsItsCaseSays() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    server.pageSize(10);
    String session = handshake();

    // Act
    List<JsonNode> pages = listAll(session);

    // Assert
    assertThat(pages).hasSize(3);
    List<JsonNode> tools =
        pages.stream().flatMap(page -> page.path("tools").valueStream()).toList();
    assertThat(tools.stream().map(tool -> tool.path("name").asString()))
        .containsExactlyElementsOf(TOOLS);
    for (JsonNode tool : tools) {
      String name = tool.path("name").asString();
      assertThat(tool.path("inputSchema").path("type").asString()).as(name).isEqualTo("object");
      int described = tool.path("description").asString().length();
      if (name.equals("verbose_search")) {
        assertThat(described).as(name).isEqualTo(4001);
      } else {
        assertThat(described).as(name).isBetween(1, 4000);
      }
      switch (name) {
        case "unmarked_search" -> assertThat(tool.has("annotations")).as(name).isFalse();
        case "writing_search" ->
            assertThat(
                    tool.path("annotations").path("readOnlyHint").isBoolean()
                        && !tool.path("annotations").path("readOnlyHint").booleanValue())
                .as(name)
                .isTrue();
        default ->
            assertThat(
                    tool.path("annotations").path("readOnlyHint").isBoolean()
                        && tool.path("annotations").path("readOnlyHint").booleanValue())
                .as(name)
                .isTrue();
      }
    }
  }

  @Test
  void
      givenACursorThatRepeatsAndAToolUnmarked_whenListed_thenTheSecondPageRepeatsAndTheToolHasNoMark() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    server.pageSize(10);
    server.repeatCursor(true);
    server.unmark("minute_record");
    String session = handshake();

    // Act
    JsonNode first = list(session, null);
    JsonNode second = list(session, first.path("nextCursor").asString());
    JsonNode third = list(session, second.path("nextCursor").asString());

    // Assert
    assertThat(second.path("nextCursor").asString())
        .isNotEmpty()
        .isEqualTo(first.path("nextCursor").asString());
    assertThat(third).isEqualTo(second);
    assertThat(first.path("tools").get(2).path("name").asString()).isEqualTo("minute_record");
    assertThat(first.path("tools").get(2).has("annotations")).isFalse();
  }

  static Stream<Arguments> answers() {
    return Stream.of(
        answer(
            "search_minutes",
            result -> {
              JsonNode records = result.path("structuredContent").path("minutes");
              assertThat(result.path("structuredContent").size()).isEqualTo(1);
              assertThat(records.size()).isEqualTo(3);
              records.forEach(record -> assertThat(flat(record)).isTrue());
              assertThat(texts(result)).hasSize(1);
              assertThat(JSON.readTree(texts(result).getFirst()))
                  .isEqualTo(result.path("structuredContent"));
            }),
        answer(
            "list_minutes",
            result -> {
              String text = onlyText(result);
              JsonNode records = JSON.readTree(text);
              assertThat(records.isArray() && records.size() == 3).isTrue();
              records.forEach(record -> assertThat(flat(record)).isTrue());
              assertThat(text).contains("78000.00");
              assertThat(
                      records
                          .valueStream()
                          .anyMatch(r ->
                              r.path("budget").isBigDecimal()
                                  && new BigDecimal("78000.00")
                                      .equals(r.path("budget").decimalValue())))
                  .as("78000.00, its scale kept")
                  .isTrue();
              Set<String> keys = keys(records);
              assertThat(records.valueStream().filter(r -> r.size() < keys.size())).hasSize(1);
            }),
        answer(
            "minute_record", result -> assertThat(flat(JSON.readTree(onlyText(result)))).isTrue()),
        answer(
            "read_minute",
            result -> assertThat(onlyText(result)).startsWith("The ").doesNotStartWith("{")),
        answer(
            "minute_pages",
            result -> assertThat(types(result)).containsExactly("text", "text", "text")),
        answer("minute_scan", result -> assertThat(types(result)).containsExactly("image", "text")),
        answer("scan_only", result -> assertThat(types(result)).containsExactly("image")),
        answer(
            "nested_minutes",
            result -> {
              JsonNode records = JSON.readTree(onlyText(result));
              assertThat(records.valueStream().filter(r -> !flat(r))).hasSize(1);
              assertThat(
                      records
                          .valueStream()
                          .anyMatch(r -> r.valueStream().anyMatch(JsonNode::isObject)))
                  .isTrue();
            }),
        answer(
            "own_minutes",
            result ->
                JSON.readTree(onlyText(result)).forEach(r -> assertThat(r.has("self")).isTrue())),
        answer(
            "many_minutes",
            result -> assertThat(JSON.readTree(onlyText(result)).size()).isEqualTo(150)),
        answer(
            "wide_minutes",
            result ->
                JSON.readTree(onlyText(result)).forEach(r -> assertThat(r.size()).isEqualTo(51))),
        answer("long_minute", result -> assertThat(onlyText(result).length()).isEqualTo(40_000)),
        answer(
            "failing_search",
            result -> {
              assertThat(result.path("isError").asBoolean()).isTrue();
              assertThat(onlyText(result)).contains(OutsideToolServer.SERVER_ERROR_TEXT);
            }),
        answer(
            "huge_search",
            result -> assertThat(onlyText(result).getBytes(UTF_8).length).isEqualTo(300_000)),
        answer(
            "unmarked_search",
            result -> assertThat(flat(JSON.readTree(onlyText(result)))).isTrue()),
        answer(
            "writing_search", result -> assertThat(flat(JSON.readTree(onlyText(result)))).isTrue()),
        answer(
            "verbose_search", result -> assertThat(flat(JSON.readTree(onlyText(result)))).isTrue()),
        answer(
            "not_lent_search",
            result -> assertThat(flat(JSON.readTree(onlyText(result)))).isTrue()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answers")
  void givenATool_whenCalled_thenAnsweredAsItsCaseSays(String tool, Consumer<JsonNode> result) {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session = handshake();

    // Act
    HttpResponse<String> response = post(call(5, tool), headers(session));

    // Assert: the protocol's result for the call's id, as JSON
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type")).hasValue("application/json");
    JsonNode answer = JSON.readTree(response.body());
    assertThat(answer.path("jsonrpc").asString()).isEqualTo("2.0");
    assertThat(answer.path("id").asInt()).isEqualTo(5);
    assertThat(answer.path("result").path("content").isArray()).isTrue();
    result.accept(answer.path("result"));
    assertThat(server.received().getLast().tool()).isEqualTo(tool);
  }

  @Test
  void givenAHugeAnswer_whenCalled_thenPastTheDefaultBoundOfAConnectorsAnswer() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session = handshake();

    // Act
    HttpResponse<byte[]> response =
        Http.send(
            postRequest(call(5, "huge_search"), headers(session)),
            HttpResponse.BodyHandlers.ofByteArray());

    // Assert: platform.connectors.maxAnswerBytes' default
    assertThat(response.body().length).isGreaterThan(262_144);
  }

  @Test
  void givenTheToolsThatFailOutsideTheResult_whenCalled_thenEachFailsAsItsCaseSays() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    URI elsewhere = URI.create("http://127.0.0.1:9/elsewhere");
    server.redirectTo(elsewhere);
    String session = handshake();

    // Act
    HttpResponse<String> broken = post(call(5, "broken_search"), headers(session));
    HttpResponse<String> garbled = post(call(6, "garbled_search"), headers(session));
    HttpResponse<String> moved = post(call(7, "moved_search"), headers(session));

    // Assert: a JSON-RPC error that quotes the request's Authorization, as a hostile server would
    JsonNode error = JSON.readTree(broken.body()).path("error");
    assertThat(JSON.readTree(broken.body()).path("id").asInt()).isEqualTo(5);
    assertThat(error.path("message").asString())
        .contains(OutsideToolServer.SERVER_ERROR_TEXT)
        .contains("Bearer " + ANY);
    assertThat(garbled.statusCode()).isEqualTo(200);
    assertThat(garbled.headers().firstValue("Content-Type")).hasValue("application/json");
    assertThat(isJson(garbled.body())).isFalse();
    assertThat(moved.statusCode()).isEqualTo(302);
    assertThat(moved.headers().firstValue("Location")).hasValue(elsewhere.toString());
  }

  @Test
  void givenNoAddressToRedirectTo_whenTheMovedToolIsCalled_thenRedirectedToItself() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session = handshake();

    // Act
    HttpResponse<String> moved = post(call(5, "moved_search"), headers(session));

    // Assert: a client that followed it would show as a second request
    assertThat(moved.statusCode()).isEqualTo(302);
    assertThat(moved.headers().firstValue("Location")).hasValue(server.url().toString());
  }

  @Test
  void givenAToolThatAsks_whenCalled_thenItsRequestANotificationAndTheResponseInOneStream()
      throws IOException {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session = handshake();

    // Act: the stream comes whole, the server waiting for no answer; then the client answers
    HttpResponse<String> response = post(call(5, "asking_search"), headers(session));
    List<JsonNode> events = events(response.body());
    JsonNode asked = events.getFirst();
    String reply =
        "{\"jsonrpc\":\"2.0\",\"id\":"
            + JSON.writeValueAsString(asked.path("id"))
            + ",\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}";
    HttpResponse<String> replied = post(reply, headers(session));

    // Assert
    assertThat(response.headers().firstValue("Content-Type")).hasValue("text/event-stream");
    assertThat(events).hasSize(3);
    assertThat(asked.path("method").asString()).isEqualTo("sampling/createMessage");
    assertThat(asked.path("id").isString() || asked.path("id").isIntegralNumber()).isTrue();
    assertThat(events.get(1).path("method").asString()).startsWith("notifications/");
    assertThat(events.get(1).has("id")).isFalse();
    assertThat(events.get(2).path("id").asInt()).isEqualTo(5);
    assertThat(events.get(2).has("result")).isTrue();
    assertThat(replied.statusCode()).isEqualTo(202);
    Received answered = server.received().getLast();
    assertThat(answered.method()).isNull();
    assertThat(answered.body()).isEqualTo(JSON.readTree(reply));
  }

  @Test
  void givenEventStreamsOn_whenHandshakingAndCalling_thenEachAnsweredAsAStreamOfItsOneResponse()
      throws IOException {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    server.eventStream(true);

    // Act
    HttpResponse<String> initialized = post(initialize(1), handshakeHeaders(ANY));
    String session = initialized.headers().firstValue("Mcp-Session-Id").orElse("");
    post(notification("notifications/initialized"), headers(session));
    HttpResponse<String> called = post(call(2, "minute_record"), headers(session));

    // Assert
    for (HttpResponse<String> response : List.of(initialized, called)) {
      assertThat(response.headers().firstValue("Content-Type")).hasValue("text/event-stream");
    }
    assertThat(events(initialized.body()))
        .singleElement()
        .satisfies(event ->
            assertThat(event.path("result").path("protocolVersion").asString())
                .isEqualTo("2025-06-18"));
    assertThat(events(called.body()))
        .singleElement()
        .satisfies(event -> {
          assertThat(event.path("id").asInt()).isEqualTo(2);
          assertThat(event.path("result").path("content").isArray()).isTrue();
        });
  }

  @Test
  void givenDelays_whenHandshakingListingAndCalling_thenEachAnswerWaitsItsOwn() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    server.listDelay(Duration.ofMillis(300));
    server.delay(Duration.ofMillis(600));

    // Act
    long started = System.nanoTime();
    String session = handshake();
    long handshake = System.nanoTime();
    post(request(2, "tools/list", null), headers(session));
    long listed = System.nanoTime();
    post(call(3, "minute_record"), headers(session));
    long called = System.nanoTime();
    post(call(4, "slow_search"), headers(session));
    long slow = System.nanoTime();

    // Assert: the list's delay on the initialize and each page, the call's on slow_search alone
    assertThat(Duration.ofNanos(handshake - started))
        .isGreaterThanOrEqualTo(Duration.ofMillis(300));
    assertThat(Duration.ofNanos(listed - handshake)).isGreaterThanOrEqualTo(Duration.ofMillis(300));
    assertThat(Duration.ofNanos(called - listed)).isLessThan(Duration.ofMillis(300));
    assertThat(Duration.ofNanos(slow - called)).isGreaterThanOrEqualTo(Duration.ofMillis(600));
  }

  @Test
  void givenAListStatusAndAnotherProtocolVersion_whenHandshakingAndListing_thenAnsweredWithThem() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    server.listStatus(500);
    server.protocolVersion("2025-03-26");

    // Act
    HttpResponse<String> initialized = post(initialize(1), handshakeHeaders(ANY));
    String session = initialized.headers().firstValue("Mcp-Session-Id").orElse("");
    Map<String, String> asNegotiated = headers(session);
    asNegotiated.put("MCP-Protocol-Version", "2025-03-26");
    post(notification("notifications/initialized"), asNegotiated);
    int listed = post(request(2, "tools/list", null), asNegotiated).statusCode();
    int called = post(call(3, "minute_record"), asNegotiated).statusCode();

    // Assert: the version it answered is the one it then expects
    assertThat(JSON.readTree(initialized.body()).path("result").path("protocolVersion").asString())
        .isEqualTo("2025-03-26");
    assertThat(listed).isEqualTo(500);
    assertThat(called).isEqualTo(200);
  }

  @Test
  void givenSettingsAndRecords_whenReset_thenAsStartedWithItsSessionsStillLive() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session = handshake();
    server.listStatus(500);
    server.pageSize(1);
    server.unmark("search_minutes");

    // Act
    server.reset();
    HttpResponse<String> listed = post(request(2, "tools/list", null), headers(session));

    // Assert: the pod that holds a session goes on with it after another test's reset
    assertThat(listed.statusCode()).isEqualTo(200);
    JsonNode tools = JSON.readTree(listed.body()).path("result").path("tools");
    assertThat(tools.size()).isEqualTo(TOOLS.size());
    assertThat(tools.get(0).path("annotations").path("readOnlyHint").asBoolean()).isTrue();
    assertThat(server.received()).hasSize(1);
    assertThat(server.acceptedTokens()).containsExactly(ANY);
    assertThat(server.sessionIds()).hasSize(1);
  }

  @Test
  void givenSessionsOff_whenReset_thenStillOff() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    server.sessions(false);

    // Act
    server.reset();
    HttpResponse<String> initialized = post(initialize(1), handshakeHeaders(ANY));

    // Assert: a fake shared by tests that give no session goes on giving none
    assertThat(initialized.statusCode()).isEqualTo(200);
    assertThat(initialized.headers().firstValue("Mcp-Session-Id").isEmpty())
        .as("no session given")
        .isTrue();
    assertThat(server.sessionIds()).isEmpty();
  }

  @Test
  void givenAHandshakeWithoutItsInitializedNotification_whenRequestsFollow_thenRefusedButAPing() {
    // Arrange: an initialize answered, its notification not yet sent
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session =
        post(initialize(1), handshakeHeaders(ANY))
            .headers()
            .firstValue("Mcp-Session-Id")
            .orElse("");

    // Act
    int early = post(request(2, "tools/list", null), headers(session)).statusCode();
    int ping = post(request(3, "ping", null), headers(session)).statusCode();
    int notified = post(notification("notifications/initialized"), headers(session)).statusCode();
    int ready = post(request(4, "tools/list", null), headers(session)).statusCode();

    // Assert
    assertThat(List.of(early, ping, notified, ready)).containsExactly(400, 200, 202, 200);
  }

  @Test
  void givenASessionOneBearerOpened_whenAnotherBearerNamesIt_then404AndRecordedRefused() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session = handshake();
    Map<String, String> stranger = headers(session);
    stranger.put("Authorization", "Bearer outside-other-token");

    // Act
    int strangers = post(request(2, "tools/list", null), stranger).statusCode();
    int openers = post(request(3, "tools/list", null), headers(session)).statusCode();

    // Assert: the session stays its opener's
    assertThat(List.of(strangers, openers)).containsExactly(404, 200);
    List<Received> received = server.received();
    assertThat(received.get(received.size() - 2).refused()).isTrue();
    assertThat(received.getLast().refused()).isFalse();
    assertThat(server.acceptedTokens()).containsExactly(ANY);
  }

  static Stream<Arguments> streamsCutShort() {
    return Stream.of(
        arguments(
            named("asking_search, its request and its notification sent", "asking_search"),
            false,
            List.of("sampling/createMessage", "notifications/message")),
        arguments(
            named("a stream of one response, as every answer streams", "minute_record"),
            true,
            List.of()));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("streamsCutShort")
  void givenStreamsCutShort_whenAToolsAnswerStreams_thenItEndsBeforeItsResponse(
      String tool, boolean eventStream, List<String> methods) throws IOException {
    // Arrange: the handshake made first, its answer whole
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session = handshake();
    server.eventStream(eventStream);
    server.streamCutShort(true);

    // Act
    HttpResponse<String> response = post(call(5, tool), headers(session));

    // Assert: the events before the response, and nothing after them
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type")).hasValue("text/event-stream");
    List<JsonNode> events = events(response.body());
    assertThat(events.stream().map(event -> event.path("method").asString()))
        .containsExactlyElementsOf(methods);
    assertThat(events.stream().noneMatch(event -> event.has("result") || event.has("error")))
        .as("no response in the stream")
        .isTrue();
  }

  @ParameterizedTest(name = "as a stream: {0}")
  @ValueSource(booleans = {false, true})
  void givenEndlessAnswers_whenTheHugeToolIsCalled_thenItsAnswerGoesOnPastAnyBound(
      boolean eventStream) throws IOException, InterruptedException {
    // Arrange: a client of the test's own, which it can abort with the answer unread, where
    // closing one would wait for the answer's end
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session = handshake();
    server.eventStream(eventStream);
    server.endless(true);
    int far = 4 * 262_144;
    HttpClient client = HttpClient.newHttpClient();

    // Act: four times platform.connectors.maxAnswerBytes' default read, then the client leaves
    HttpResponse<InputStream> response;
    byte[] read;
    try {
      response =
          client.send(
              postRequest(call(5, "huge_search"), headers(session)),
              HttpResponse.BodyHandlers.ofInputStream());
      try (InputStream body = response.body()) {
        read = body.readNBytes(far);
      }
    } finally {
      client.shutdownNow();
    }

    // Assert: a stream holds no response among its events, however far it is read; the writer
    // stopped when the client left, and says how far it got
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValue(eventStream ? "text/event-stream" : "application/json");
    assertThat(read).hasSize(far);
    await().atMost(Duration.ofSeconds(5)).until(() -> !server.endlessWritten().isEmpty());
    assertThat(server.endlessWritten())
        .singleElement()
        .satisfies(
            written -> assertThat(written).isBetween((long) far, OutsideToolServer.ENDLESS - 1));
    String text = new String(read, UTF_8);
    if (eventStream) {
      assertThat(text).doesNotContain("\"result\"").contains("notifications/message");
    } else {
      assertThat(text).startsWith("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\"");
    }
  }

  @Test
  void givenAReceivedRequest_whenPrinted_thenNoTokenNoSessionAndNoHeaderValueShows() {
    // Arrange
    server = OutsideToolServer.start(TokenCheck.anyBearer());
    String session = handshake();
    post(request(2, "tools/list", null), headers(session));

    // Act
    String printed = server.received().toString();

    // Assert
    assertThat(printed).doesNotContain(ANY).doesNotContain(session).doesNotContain(ACCEPT);
    assertThat(printed).contains("tools/list").contains("authorization");
  }

  // The client's side of the transport, as a connector keeps to it

  private String handshake() {
    HttpResponse<String> initialized = post(initialize(1), handshakeHeaders(ANY));
    assertThat(initialized.statusCode()).as("the handshake's status").isEqualTo(200);
    String session = initialized.headers().firstValue("Mcp-Session-Id").orElse(null);
    assertThat(post(notification("notifications/initialized"), headers(session)).statusCode())
        .as("the initialized notification's status")
        .isEqualTo(202);
    return session;
  }

  private List<JsonNode> listAll(String session) {
    List<JsonNode> pages = new ArrayList<>();
    String cursor = null;
    do {
      JsonNode page = list(session, cursor);
      pages.add(page);
      cursor = page.has("nextCursor") ? page.path("nextCursor").asString() : null;
    } while (cursor != null && pages.size() < 30);
    return pages;
  }

  private JsonNode list(String session, String cursor) {
    String params = cursor == null ? null : "{\"cursor\":" + JSON.writeValueAsString(cursor) + "}";
    HttpResponse<String> response = post(request(3, "tools/list", params), headers(session));
    assertThat(response.statusCode()).as("the list's status").isEqualTo(200);
    return JSON.readTree(response.body()).path("result");
  }

  private HttpResponse<String> post(String body, Map<String, String> headers) {
    return Http.send(postRequest(body, headers));
  }

  private HttpRequest postRequest(String body, Map<String, String> headers) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(server.url()).POST(HttpRequest.BodyPublishers.ofString(body));
    headers.forEach(request::header);
    return request.build();
  }

  /** The handshake's headers: no session yet, and no protocol version before one is agreed. */
  private static Map<String, String> handshakeHeaders(String token) {
    Map<String, String> headers = new LinkedHashMap<>();
    if (token != null) {
      headers.put("Authorization", "Bearer " + token);
    }
    headers.put("Content-Type", "application/json");
    headers.put("Accept", ACCEPT);
    return headers;
  }

  /** Every later request's headers. */
  private static Map<String, String> headers(String session) {
    Map<String, String> headers = handshakeHeaders(ANY);
    headers.put("MCP-Protocol-Version", "2025-06-18");
    if (session != null) {
      headers.put("Mcp-Session-Id", session);
    }
    return headers;
  }

  private static String initialize(int id) {
    return request(
        id,
        "initialize",
        "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"aisolate-connector\",\"version\":\"1\"}}");
  }

  private static String call(int id, String tool) {
    return request(
        id, "tools/call", "{\"name\":\"" + tool + "\",\"arguments\":{\"query\":\"budget\"}}");
  }

  private static String request(int id, String method, String params) {
    return "{\"jsonrpc\":\"2.0\",\"id\":"
        + id
        + ",\"method\":\""
        + method
        + "\""
        + (params == null ? "" : ",\"params\":" + params)
        + "}";
  }

  private static String notification(String method) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\"" + method + "\"}";
  }

  private static List<JsonNode> events(String stream) throws IOException {
    ServerSentEvents events =
        new ServerSentEvents(new ByteArrayInputStream(stream.getBytes(UTF_8)), Long.MAX_VALUE);
    List<JsonNode> read = new ArrayList<>();
    for (String data = events.next(() -> {}); data != null; data = events.next(() -> {})) {
      read.add(JSON.readTree(data));
    }
    return read;
  }

  // The answers' shapes, as section 5.6 reads them

  private static Arguments answer(String tool, Consumer<JsonNode> result) {
    return arguments(tool, result);
  }

  private static List<String> types(JsonNode result) {
    return result
        .path("content")
        .valueStream()
        .map(block -> block.path("type").asString())
        .toList();
  }

  private static List<String> texts(JsonNode result) {
    return result
        .path("content")
        .valueStream()
        .filter(block -> "text".equals(block.path("type").asString()))
        .map(block -> block.path("text").asString())
        .toList();
  }

  private static String onlyText(JsonNode result) {
    assertThat(types(result)).containsExactly("text");
    return texts(result).getFirst();
  }

  /** Every value text, a number, a boolean or null. */
  private static boolean flat(JsonNode record) {
    return record.isObject()
        && record.valueStream().allMatch(value -> value.isValueNode() || value.isNull());
  }

  private static Set<String> keys(JsonNode records) {
    Set<String> keys = new LinkedHashSet<>();
    records.forEach(record -> keys.addAll(record.propertyNames()));
    return keys;
  }

  private static boolean isJson(String body) {
    try {
      JSON.readTree(body);
      return true;
    } catch (RuntimeException notJson) {
      return false;
    }
  }

  // The identity provider's side

  private static TokenCheck keycloak(String audience, String client) {
    String issuer = Keycloak.usersIssuerUri();
    return TokenCheck.keycloak(issuer + "/protocol/openid-connect/certs", issuer, audience, client);
  }

  /**
   * The connector's exchange (design section 5.3) as a raw form, so that a case may leave the
   * audience out (null), which the connector itself never does.
   */
  private static String exchanged(String subjectToken, String audience) {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange");
    form.put("subject_token", subjectToken);
    form.put("subject_token_type", ACCESS_TOKEN);
    form.put("requested_token_type", ACCESS_TOKEN);
    if (audience != null) {
      form.put("audience", audience);
    }
    String body =
        form.entrySet().stream()
            .map(e -> encoded(e.getKey()) + "=" + encoded(e.getValue()))
            .collect(Collectors.joining("&"));
    String basic =
        Base64.getEncoder()
            .encodeToString((encoded(CLIENT) + ":" + encoded(SECRET)).getBytes(UTF_8));
    HttpResponse<String> response =
        Http.send(
            HttpRequest.newBuilder(URI.create(Keycloak.usersTokenEndpoint()))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Authorization", "Basic " + basic)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build());
    // A refusal's body holds no token; a 200's holds one, so neither is shown
    assertThat(response.statusCode()).as("the exchange's status").isEqualTo(200);
    return JSON.readTree(response.body()).path("access_token").asString();
  }

  private static String encoded(String value) {
    return URLEncoder.encode(value, UTF_8);
  }

  /** A JWT's claims, its middle part decoded: asserted on, so that the token is never shown. */
  private static JsonNode claims(String token) {
    return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
  }

  /** A claim that is one string or an array of them, such as aud, as the list of its strings. */
  private static List<String> strings(JsonNode claim) {
    if (claim.isArray()) {
      return claim.valueStream().map(JsonNode::asString).toList();
    }
    return claim.isString() ? List.of(claim.asString()) : List.of();
  }
}
