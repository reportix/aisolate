package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.doReturn;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The door to an airlock version's tools with real Keycloak tokens, before and around admission:
 * what it refuses, in which order, with which bodies, and the one line a refusal leaves. The
 * documents are the chat's: acme-hr opens its tools to agents, the others to no one.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(
    initializers = {AirlockTestConfig.class, ChatEndpointSecurityTest.Documents.class})
@Import(DoorEndpointSecurityTest.Stubs.class)
class DoorEndpointSecurityTest {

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

    /** The spans the pod would send to the OTLP endpoint. */
    @Bean
    InMemorySpanExporter spans() {
      return InMemorySpanExporter.create();
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String DOOR = "/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/mcp";

  private static final String INITIALIZE =
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"an agent\",\"version\":\"1.0\"}}}";

  private static final String LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";

  private static final String CALL =
      "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"read_records\",\"arguments\":{\"entity\":\"hr.compensation\"}}}";

  private static final String INITIALIZED =
      "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";

  private static final String DISCOVER =
      "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"server/discover\"}";

  /** The bound on a body, in bytes: one byte more is refused. */
  private static final int BOUND = 65_536;

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @MockitoSpyBean AuditLog auditLog;
  @Autowired InMemorySpanExporter spans;
  @Autowired SdkTracerProvider tracerProvider;

  @BeforeEach
  void resetSpans() {
    spans.reset();
  }

  @ParameterizedTest
  @ValueSource(strings = {"POST", "GET", "DELETE"})
  void givenNoToken_whenAnyMethodAtTheDoor_then401AsAtTheChatAndNoLine(String method) {
    // Arrange
    HttpRequest request =
        HttpRequest.newBuilder(door(DOOR))
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(LIST))
            .build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert: the token is looked at before anything else, and the challenge is the chat's
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.headers().firstValue("WWW-Authenticate"))
        .hasValue(
            "Bearer"
                + " resource_metadata=\"http://localhost:8080/.well-known/oauth-protected-resource\"");
    assertThat(response.body()).isEqualTo("{\"status\":401,\"title\":\"Unauthorized\"}");
    assertThat(audit.lines()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"GET", "DELETE"})
  void givenAToolCaller_whenGetOrDelete_then405AllowingPostAndNoLine(String method) {
    // Arrange: the door is stateless, so it opens no stream and has no session to end
    HttpRequest.Builder request =
        HttpRequest.newBuilder(door(DOOR))
            .header("Accept", "application/json, text/event-stream")
            .method(method, HttpRequest.BodyPublishers.noBody());

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, agents("eric")).build());

    // Assert
    assertThat(response.statusCode()).isEqualTo(405);
    assertThat(response.headers().firstValue("Allow")).hasValue("POST");
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(JSON.readTree("{\"title\":\"Method Not Allowed\",\"status\":405}"));
    assertThat(audit.lines()).isEmpty();
  }

  /** What a request sends: its content type, its protocol header (null: none) and its body. */
  record Sent(String contentType, String protocolVersion, String body) {}

  static Stream<Arguments> bodiesTheDoorRefuses() {
    String parseError =
        "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32700,\"message\":\"Parse"
            + " error\"}}";
    String invalidRequest =
        "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32600,\"message\":\"Invalid"
            + " Request\"}}";
    String invalidParams =
        "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32602,\"message\":\"Invalid"
            + " params\"}}";
    return Stream.of(
        arguments(
            named("not JSON", new Sent("application/json", null, "{\"jsonrpc\":\"2.0\",")),
            400,
            parseError),
        arguments(named("no body", new Sent("application/json", null, "")), 400, parseError),
        arguments(
            named("two messages", new Sent("application/json", null, LIST + " " + LIST)),
            400,
            parseError),
        arguments(
            named("a batch", new Sent("application/json", null, "[" + LIST + "]")),
            400,
            invalidRequest),
        arguments(
            named(
                "no jsonrpc",
                new Sent("application/json", null, "{\"id\":2,\"method\":\"tools/list\"}")),
            400,
            invalidRequest),
        arguments(
            named(
                "a null id, which MCP does not allow",
                new Sent(
                    "application/json",
                    null,
                    "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"tools/list\"}")),
            400,
            invalidRequest),
        arguments(
            named(
                "an integer id beyond a long, which the SDK cannot answer",
                new Sent(
                    "application/json",
                    null,
                    "{\"jsonrpc\":\"2.0\",\"id\":99999999999999999999,\"method\":\"tools/list\"}")),
            400,
            invalidRequest),
        arguments(
            named(
                "a tools/call without a name",
                new Sent(
                    "application/json",
                    null,
                    "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\","
                        + "\"params\":{\"arguments\":{}}}")),
            400,
            invalidParams),
        arguments(
            named(
                "a tools/call whose arguments are no object",
                new Sent(
                    "application/json",
                    null,
                    "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\","
                        + "\"params\":{\"name\":\"read_records\",\"arguments\":[\"hr\"]}}")),
            400,
            invalidParams),
        arguments(
            named("a tool named by nothing", new Sent("application/json", null, callNamed(""))),
            400,
            invalidParams),
        arguments(
            named(
                "a tool name of 129 characters",
                new Sent("application/json", null, callNamed("a".repeat(129)))),
            400,
            invalidParams),
        arguments(
            named(
                "a tool name with a space",
                new Sent("application/json", null, callNamed("read records"))),
            400,
            invalidParams),
        arguments(
            named(
                "a tool name with a letter outside ASCII, a Cyrillic a",
                new Sent("application/json", null, callNamed("re\u0430d_records"))),
            400,
            invalidParams),
        arguments(
            named(
                "a protocol of the 2026-07-28 era, as a client's probe sends it",
                new Sent("application/json", "2026-07-28", DISCOVER)),
            400,
            "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32600,"
                + "\"message\":\"Unsupported protocol version: 2026-07-28\"}}"),
        arguments(
            named(
                "one byte over the bound",
                new Sent("application/json", null, padded(LIST, BOUND + 1))),
            413,
            "{\"title\":\"Content Too Large\",\"status\":413,"
                + "\"detail\":\"the body is over 65536 bytes\"}"),
        arguments(
            named("text/plain", new Sent("text/plain", null, LIST)),
            415,
            "{\"title\":\"Unsupported Media Type\",\"status\":415,"
                + "\"detail\":\"the body is not application/json\"}"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("bodiesTheDoorRefuses")
  void givenABodyTheDoorRefuses_whenARefusedPersonPostsIt_thenTheExactBodyAndNoLine(
      Sent sent, int status, String body) {
    // Arrange: eric through acme-chat, whom admission would refuse with a line, so the body is
    // shown to be judged first
    HttpRequest.Builder request =
        HttpRequest.newBuilder(door(DOOR))
            .header("Content-Type", sent.contentType())
            .POST(HttpRequest.BodyPublishers.ofString(sent.body()));
    if (sent.protocolVersion() != null) {
      request.header("MCP-Protocol-Version", sent.protocolVersion());
    }

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, chat("eric")).build());

    // Assert
    assertThat(response.statusCode()).isEqualTo(status);
    assertThat(JSON.readTree(response.body())).isEqualTo(JSON.readTree(body));
    assertThat(audit.lines()).isEmpty();
  }

  static Stream<Arguments> bytesThatAreNoUtf8() {
    return Stream.of(
        arguments(named("a continuation byte alone", new byte[] {(byte) 0x80})),
        arguments(named("an overlong form", new byte[] {(byte) 0xC0, (byte) 0xAF})),
        arguments(
            named("an encoded surrogate", new byte[] {(byte) 0xED, (byte) 0xA0, (byte) 0x80})),
        arguments(named("a byte that never starts a character", new byte[] {(byte) 0xFF})),
        arguments(named("a sequence cut short", new byte[] {(byte) 0xE2, (byte) 0x82})));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("bytesThatAreNoUtf8")
  void givenBytesThatAreNoUtf8InACallsArguments_whenARefusedPersonPostsThem_thenParseErrorNoLine(
      byte[] notUtf8) {
    // Arrange: read with a replacement character, a refused call's sealed arguments would not be
    // what was sent; eric through acme-chat would be refused with a line, so the body is first
    ByteArrayOutputStream call = new ByteArrayOutputStream();
    call.writeBytes(
        ("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
                + "{\"name\":\"read_records\",\"arguments\":{\"entity\":\"hr.")
            .getBytes(StandardCharsets.UTF_8));
    call.writeBytes(notUtf8);
    call.writeBytes("\"}}}".getBytes(StandardCharsets.UTF_8));
    HttpRequest.Builder request =
        HttpRequest.newBuilder(door(DOOR))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(call.toByteArray()));

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, chat("eric")).build());

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32700,"
                    + "\"message\":\"Parse error\"}}"));
    assertThat(audit.lines()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"Read.records-v2_9", "x"})
  void givenAToolNameWithinTheGrammar_whenARefusedPersonCallsIt_thenItReachesAdmission(
      String shortName) {
    // Arrange: the grammar's longest name too; admission refuses eric through acme-chat, so the
    // name is shown to have passed the body's check by the line naming it
    for (String name : List.of(shortName, "a".repeat(128))) {
      int linesBefore = audit.lines().size();

      // Act
      HttpResponse<String> response = post(DOOR, chat("eric"), callNamed(name));

      // Assert
      assertThat(response.statusCode()).isEqualTo(403);
      List<JsonNode> lines = audit.events().subList(linesBefore, audit.events().size());
      assertThat(lines)
          .singleElement()
          .satisfies(line ->
              assertThat(line.path("tools").path(0).path("name").asString()).isEqualTo(name));
    }
  }

  @Test
  void givenABodyOfExactlyTheBound_whenAToolCallerPostsIt_thenAnswered() {
    // Arrange: the bound itself is allowed; only a byte more is refused
    String body = padded(LIST, BOUND);

    // Act
    HttpResponse<String> response = post(DOOR, agents("eric"), body);

    // Assert
    assertThat(body.getBytes(StandardCharsets.UTF_8)).hasSize(BOUND);
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("result").path("tools").isArray()).isTrue();
  }

  @ParameterizedTest
  @CsvSource({
    "hr-acme, short-app, v1",
    "hr-acme, no-such, v1",
    "hr-acme, acme-hr, v2",
    "strict-space, acme-hr, v1"
  })
  void givenNoDoorThere_whenAToolCallerPosts_then404AndNoLine(
      String space, String airlock, String version) {
    // Arrange: short-app lists no tool caller, so none of its versions has a door
    String path = "/v1/spaces/" + space + "/airlocks/" + airlock + "/versions/" + version + "/mcp";

    // Act
    HttpResponse<String> response = post(path, agents("eric"), LIST);

    // Assert: a version without a door is an unknown one
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("unknown airlock");
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenAFullBuffer_whenAToolCallerPosts_then503AndNoLine() {
    // Arrange: failing closed on a full buffer, as the sink says once it is
    doReturn(false).when(auditLog).accepting();

    // Act
    HttpResponse<String> response = post(DOOR, agents("eric"), LIST);

    // Assert
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("audit unavailable");
    assertThat(audit.lines()).isEmpty();
  }

  static Stream<Arguments> requestsOfAPersonThroughTheChatsCaller() {
    return Stream.of(
        arguments(named("initialize", INITIALIZE), "[]"),
        arguments(named("notifications/initialized", INITIALIZED), "[]"),
        arguments(named("tools/list", LIST), "[]"),
        arguments(
            named("tools/call", CALL),
            "[{\"name\":\"read_records\",\"args\":{\"entity\":\"hr.compensation\"},"
                + "\"data_source\":null,\"rows\":null,\"rule_version\":null,\"rules\":null,"
                + "\"obligations_hash\":null,\"sql_hash\":null,\"rows_hash\":null,\"error\":null}]"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requestsOfAPersonThroughTheChatsCaller")
  void givenAPersonThroughACallerOfTheChatOnly_whenAtTheDoor_then403AndOneRefusalLine(
      String body, String tools) {
    // Arrange: acme-chat is among acme-hr's callers, not its tool callers
    String eric = chat("eric");

    // Act
    HttpResponse<String> response = post(DOOR, eric, body);

    // Assert: the chat's 403, whatever the method; the line names no question, and the call when
    // it was one
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree("{\"title\":\"Forbidden\",\"status\":403,\"detail\":\"forbidden\"}"));
    assertThat(audit.lines()).hasSize(1);
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("event").asString()).isEqualTo("refusal");
    assertThat(line.path("outcome").asString()).isEqualTo("refused");
    assertThat(line.path("reason").asString()).isEqualTo("client");
    assertThat(line.path("user").asString()).isEqualTo("eric@example.com");
    assertThat(line.path("client").asString()).isEqualTo("acme-chat");
    assertThat(line.path("space").asString()).isEqualTo("hr-acme");
    assertThat(line.path("airlock").asString()).isEqualTo("acme-hr");
    assertThat(line.path("version").asString()).isEqualTo("v1");
    assertThat(line.path("conversation").isNull()).isTrue();
    assertThat(line.path("question").isNull()).isTrue();
    assertThat(line.path("answer").isNull()).isTrue();
    assertThat(line.path("tools")).isEqualTo(JSON.readTree(tools));
    // The refusal's trace is the door's: its root, and admission under it
    String traceId = line.path("trace_id").asString();
    tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);
    List<SpanData> trace =
        spans.getFinishedSpanItems().stream()
            .filter(span -> span.getTraceId().equals(traceId))
            .toList();
    SpanData root = spanNamed(trace, "door hr-acme/acme-hr");
    SpanData admission = spanNamed(trace, "admission");
    assertThat(admission.getParentSpanId()).isEqualTo(root.getSpanId());
    assertThat(attribute(admission, "aisolate.reason")).isEqualTo("client");
    assertThat(attribute(root, "aisolate.outcome")).isEqualTo("refused");
  }

  /** {@code body} followed by spaces up to {@code bytes} bytes: still one JSON value. */
  private static String padded(String body, int bytes) {
    return body + " ".repeat(bytes - body.getBytes(StandardCharsets.UTF_8).length);
  }

  /** A person's token through agents, acme-hr's one tool caller. */
  private static String agents(String username) {
    return Tokens.forUser(Keycloak.usersIssuerUri(), "agents", username, "password");
  }

  /** A call to the tool of this name, its arguments the usual ones. */
  private static String callNamed(String name) {
    return "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":"
        + JSON.writeValueAsString(name)
        + ",\"arguments\":{\"entity\":\"hr.compensation\"}}}";
  }

  /** A person's token through acme-chat, a caller of the chat alone. */
  private static String chat(String username) {
    return Tokens.forUser(username, "password");
  }

  private HttpResponse<String> post(String path, String bearer, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(door(path))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(body));
    return Http.send(Http.bearer(request, bearer).build());
  }

  private URI door(String path) {
    return URI.create("http://localhost:" + port + path);
  }

  private static SpanData spanNamed(List<SpanData> trace, String name) {
    return trace.stream()
        .filter(span -> name.equals(span.getName()))
        .findFirst()
        .orElseThrow(() ->
            new AssertionError(
                name + " is not among " + trace.stream().map(SpanData::getName).toList()));
  }

  private static String attribute(SpanData span, String key) {
    return span.getAttributes().get(AttributeKey.stringKey(key));
  }
}
