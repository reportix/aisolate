package com.reportix.aisolate.airlock.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.DiscoveredAirlock;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code conformance/cases/door/door.json}: the door to a version's tools as a client meets it,
 * through the pod's real HTTP chain, admission and audit trail, and the real MCP client relaying to
 * a stub of the version's MCP server, which records what it receives. The pod serves the case's
 * version and has no ingest, so its lines are clear. Shared with the Python airlock.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = DoorConformanceTest.Pod.class)
@Import(DoorConformanceTest.Stubs.class)
class DoorConformanceTest {

  /** Decimals exact, so a number compares by its value and the file's text keeps it. */
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private static final JsonNode FILE = read();

  private static final RSAKey ISSUER_KEY = rsaKey();

  /** The issuer's keys, served once for every context this class starts. */
  private static final String JWKS = serveJwks();

  private static final ToolServer TOOL_SERVER = ToolServer.start();

  /**
   * The pod's clock, which the door's limit reads: each case starts a day after the last, so no
   * window carries over and every request of a case is at one instant.
   */
  private static final AtomicReference<Instant> NOW =
      new AtomicReference<>(Instant.parse("2026-12-04T10:00:00Z"));

  /** The version the pod serves: the file's, with the case's tool callers or testers. */
  private static final AtomicReference<AirlockDefinition> SERVED = new AtomicReference<>();

  /** A line's fields that differ on every run: the runner does not compare them. */
  private static final List<String> VARYING = List.of("ts", "trace_id", "duration_ms");

  static final class Pod implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      JsonNode token = FILE.path("token");
      JsonNode limit = FILE.path("limit");
      TestPropertyValues.of(
              "spring.security.oauth2.resourceserver.jwt.issuer-uri="
                  + token.path("issuer").asString(),
              "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=" + JWKS,
              "spring.security.oauth2.resourceserver.jwt.audiences="
                  + token.path("audience").asString(),
              // Documents the start reads; the case's version replaces them (Stubs)
              "aisolate.config.dir="
                  + Path.of("src/test/resources/documents-security").toAbsolutePath(),
              "aisolate.tool-server.url=" + TOOL_SERVER.url(),
              // A 401's challenge names it
              "aisolate.public-url=" + FILE.path("public_url").asString(),
              "aisolate.tools.calls-per-minute=" + limit.path("callsPerMinute").asInt(),
              "aisolate.tools.pods=" + limit.path("pods").asInt())
          .and(AirlockTestConfig.LLMS)
          .applyTo(context);
    }
  }

  @TestConfiguration
  static class Stubs {
    /** The model a version would ask: the door asks none, which every case checks. */
    @Bean
    @Primary
    ScriptedChatModel scriptedChatModel() {
      return new ScriptedChatModel();
    }

    @Bean
    @Primary
    AirlockCatalog servedCase() {
      return new CaseCatalog();
    }

    @Bean
    InstantSource podClock() {
      return NOW::get;
    }
  }

  /** Serves the case's version alone. */
  static final class CaseCatalog implements AirlockCatalog {

    @Override
    public Optional<AirlockDefinition> findAirlock(String id, String version) {
      return Optional.ofNullable(SERVED.get())
          .filter(served -> served.id().equals(id) && served.version().equals(version));
    }

    @Override
    public List<DiscoveredAirlock> listAirlocks() {
      return List.of();
    }

    @Override
    public List<AirlockDefinition> served() {
      return Optional.ofNullable(SERVED.get()).stream().toList();
    }

    @Override
    public String revision() {
      return FILE.path("version").path("revision").asString();
    }
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired ScriptedChatModel model;

  static Stream<Arguments> cases() {
    return casesWhere(false);
  }

  static Stream<Arguments> casesOnAPodOfTheirOwn() {
    return casesWhere(true);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenACase_whenItsRequestsArePosted_thenTheDoorAnswersAndRecordsAsPinned(JsonNode c) {
    run(c);
  }

  /**
   * A version's first listing happens once per pod, and its door's tools are added from it, so a
   * case whose listing fails, or whose version lists tools of its own, needs a pod that has not
   * listed yet: a fresh one.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("casesOnAPodOfTheirOwn")
  @DirtiesContext(methodMode = DirtiesContext.MethodMode.BEFORE_METHOD)
  void givenACaseThatListsFirst_whenItsRequestsArePosted_thenAnsweredAsPinned(JsonNode c) {
    run(c);
  }

  private void run(JsonNode c) {
    // Arrange
    String id = c.path("id").asString();
    SERVED.set(definition(c));
    TOOL_SERVER.serve(answers(c), c.path("listing").path("status").asInt(0));
    NOW.set(NOW.get().plus(Duration.ofDays(1)));
    model.reset();
    String bearer = bearer(c.path("claims"));
    int at = 0;
    for (JsonNode request : c.path("requests")) {
      String step = id + " request " + at++;
      int linesBefore = audit.lines().size();
      int relaysBefore = TOOL_SERVER.calls().size();

      // Act
      HttpResponse<String> response = post(request, bearer);

      // Assert
      JsonNode expect = request.path("expect");
      List<String> written = audit.lines();
      List<String> lines = written.subList(linesBefore, written.size());
      List<ToolServer.Received> received = List.copyOf(TOOL_SERVER.calls());
      List<ToolServer.Received> relays = received.subList(relaysBefore, received.size());
      assertThat(response.statusCode())
          .as(step + ": status")
          .isEqualTo(expect.path("status").asInt());
      assertAnswer(step, request, response, expect);
      assertRelayed(step, relays, expect, bearer);
      assertLine(step, lines, expect);
    }
    assertThat(model.prompts()).as(id + ": the door asks no model").isEmpty();
  }

  private static void assertAnswer(
      String step, JsonNode request, HttpResponse<String> response, JsonNode expect) {
    if (expect.path("status").asInt() == 202) {
      assertThat(response.body()).as(step + ": a notification's answer").isEmpty();
      return;
    }
    JsonNode answer = JSON.readTree(response.body());
    if (expect.has("body")) {
      assertSame(step + ": body", answer, expect.path("body"), true);
    }
    if (expect.has("detail")) {
      assertThat(answer.path("detail").asString())
          .as(step + ": detail")
          .isEqualTo(expect.path("detail").asString());
    }
    if (expect.has("problem")) {
      assertSame(step + ": problem", answer, expect.path("problem"), false);
    }
    expect
        .path("headers")
        .properties()
        .forEach(header ->
            assertThat(response.headers().firstValue(header.getKey()))
                .as(step + ": header " + header.getKey())
                .hasValue(header.getValue().asString()));
    if (expect.has("result") || expect.has("tools") || expect.has("call")) {
      // An answer of the MCP server's goes back with the request's id
      assertSame(step + ": id", answer.path("id"), JSON.readTree(body(request)).path("id"), true);
    }
    if (expect.has("result")) {
      assertSame(step + ": result", answer.path("result"), expect.path("result"), false);
    }
    if (expect.has("tools")) {
      List<String> names = new ArrayList<>();
      answer.path("result").path("tools").forEach(tool -> names.add(tool.path("name").asString()));
      assertThat(names)
          .as(step + ": tools")
          .containsExactlyElementsOf(strings(expect.path("tools")));
    }
    if (expect.has("call")) {
      JsonNode result = answer.path("result");
      JsonNode call = expect.path("call");
      String text = result.path("content").path(0).path("text").asString();
      assertThat(result.path("content").size()).as(step + ": one content").isEqualTo(1);
      assertThat(text)
          .as(step + ": the text, byte for byte")
          .isEqualTo(call.path("text").asString());
      assertThat(result.path("isError").asBoolean())
          .as(step + ": isError")
          .isEqualTo(call.path("isError").asBoolean());
      boolean structured =
          result.has("structuredContent")
              && same(result.path("structuredContent"), JSON.readTree(text), false);
      assertThat(structured)
          .as(step + ": structured")
          .isEqualTo(call.path("structured").asBoolean());
      assertThat(result.has("_meta")).as(step + ": no _meta passed on").isFalse();
    }
  }

  private static void assertRelayed(
      String step, List<ToolServer.Received> relays, JsonNode expect, String bearer) {
    if (!expect.has("relayed") || expect.path("relayed").isNull()) {
      assertThat(relays).as(step + ": nothing relayed").isEmpty();
      return;
    }
    JsonNode relayed = expect.path("relayed");
    assertThat(relays).as(step + ": one call relayed").hasSize(1);
    ToolServer.Received received = relays.getFirst();
    assertThat(received.name())
        .as(step + ": relayed name")
        .isEqualTo(relayed.path("name").asString());
    assertSame(
        step + ": relayed arguments", received.arguments(), relayed.path("arguments"), false);
    assertSame(step + ": relayed _meta", received.meta(), relayed.path("_meta"), false);
    // Not in the file, which knows no token: the call goes as the person who made it
    assertThat(received.authorization()).as(step + ": bearer").isEqualTo("Bearer " + bearer);
  }

  private static void assertLine(String step, List<String> lines, JsonNode expect) {
    if (!expect.has("line") || expect.path("line").isNull()) {
      assertThat(lines).as(step + ": no line").isEmpty();
      return;
    }
    assertThat(lines).as(step + ": one line").hasSize(1);
    // As the pod prints it, in UTF-8: an unpaired surrogate, which UTF-8 cannot hold, is ?
    String printed =
        new String(lines.getFirst().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    ObjectNode line = (ObjectNode) JSON.readTree(printed);
    VARYING.forEach(field -> assertThat(line.has(field)).as(step + ": " + field).isTrue());
    VARYING.forEach(line::remove);
    assertSame(step + ": line", line, expect.path("line"), true);
  }

  /** Objects with the same keys (in the same order when {@code ordered}), numbers as decimals. */
  private static void assertSame(String step, JsonNode actual, JsonNode expected, boolean ordered) {
    assertThat(same(actual, expected, ordered))
        .as("%s%n  was:      %s%n  expected: %s", step, actual, expected)
        .isTrue();
  }

  private static boolean same(JsonNode actual, JsonNode expected, boolean ordered) {
    if (actual == null) {
      return false;
    }
    if (expected.isNumber()) {
      return actual.isNumber() && actual.decimalValue().compareTo(expected.decimalValue()) == 0;
    }
    if (expected.isObject()) {
      if (!actual.isObject()) {
        return false;
      }
      List<String> names = new ArrayList<>(actual.propertyNames());
      List<String> wanted = new ArrayList<>(expected.propertyNames());
      if (ordered
          ? !names.equals(wanted)
          : !(names.size() == wanted.size() && names.containsAll(wanted))) {
        return false;
      }
      return wanted.stream().allMatch(name -> same(actual.get(name), expected.get(name), ordered));
    }
    if (expected.isArray()) {
      if (!actual.isArray() || actual.size() != expected.size()) {
        return false;
      }
      for (int item = 0; item < expected.size(); item++) {
        if (!same(actual.get(item), expected.get(item), ordered)) {
          return false;
        }
      }
      return true;
    }
    return actual.equals(expected);
  }

  private HttpResponse<String> post(JsonNode request, String bearer) {
    // A POST by default; a GET, a DELETE or an OPTIONS goes without a body
    String method = request.path("method").asString("POST");
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path()))
            .method(
                method,
                List.of("GET", "DELETE", "OPTIONS").contains(method)
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(bytes(request)));
    Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    headers.put("Content-Type", "application/json");
    headers.put("Accept", "application/json, text/event-stream");
    headers.put("Authorization", "Bearer " + bearer);
    // A case's header replaces the default of that name; a null leaves it out
    request
        .path("headers")
        .properties()
        .forEach(header -> {
          if (header.getValue().isNull()) {
            headers.remove(header.getKey());
          } else {
            headers.put(header.getKey(), header.getValue().asString());
          }
        });
    headers.forEach(builder::header);
    try (HttpClient http = HttpClient.newHttpClient()) {
      return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /**
   * The request's bytes: its body as UTF-8, or the bytes its body_base64 holds, padded with spaces
   * to pad_to bytes when given.
   */
  private static byte[] bytes(JsonNode request) {
    byte[] body =
        request.has("body_base64")
            ? Base64.getDecoder().decode(request.path("body_base64").asString())
            : request.path("body").asString().getBytes(StandardCharsets.UTF_8);
    if (!request.has("pad_to")) {
      return body;
    }
    byte[] padded = Arrays.copyOf(body, request.path("pad_to").asInt());
    Arrays.fill(padded, body.length, padded.length, (byte) ' ');
    return padded;
  }

  private static String body(JsonNode request) {
    return new String(bytes(request), StandardCharsets.UTF_8);
  }

  private static String path() {
    JsonNode version = FILE.path("version");
    return "/v1/spaces/"
        + version.path("space").asString()
        + "/airlocks/"
        + version.path("airlock").asString()
        + "/versions/"
        + version.path("version").asString()
        + "/mcp";
  }

  /** The file's version, with the case's tool callers, testers or tools in the place of its own. */
  private static AirlockDefinition definition(JsonNode c) {
    JsonNode version = FILE.path("version");
    return new AirlockDefinition(
        version.path("airlock").asString(),
        version.path("version").asString(),
        "",
        version.path("revision").asString(),
        version.path("space").asString(),
        version.path("airlock").asString(),
        new AirlockDocument.Access(
            strings(version.path("roles")),
            strings(version.path("callers")),
            strings(version.path("clients")),
            strings(c.has("toolCallers") ? c.path("toolCallers") : version.path("toolCallers"))),
        "granite",
        strings(c.has("tools") ? c.path("tools") : version.path("tools")),
        List.of(),
        "",
        TestAirlocks.NO_HANDLERS,
        false,
        c.has("testers") ? strings(c.path("testers")) : null,
        null);
  }

  /** The tool server's answers with the case's laid over them, tool by tool. */
  private static Map<String, JsonNode> answers(JsonNode c) {
    Map<String, JsonNode> answers = new HashMap<>();
    FILE.path("tool_server")
        .path("answers")
        .properties()
        .forEach(answer -> answers.put(answer.getKey(), answer.getValue()));
    c.path("answers")
        .properties()
        .forEach(answer -> answers.put(answer.getKey(), answer.getValue()));
    return answers;
  }

  /** The case's claims, with the issuer, the audience and a lifetime, signed by the issuer. */
  private static String bearer(JsonNode claims) {
    Map<String, Object> payload =
        JSON.treeToValue(claims, new TypeReference<LinkedHashMap<String, Object>>() {});
    long now = Instant.now().getEpochSecond();
    payload.put("iss", FILE.path("token").path("issuer").asString());
    payload.put("aud", FILE.path("token").path("audience").asString());
    payload.put("iat", now);
    payload.put("exp", now + 300);
    try {
      JWSObject jws =
          new JWSObject(
              new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("conformance").build(),
              new Payload(payload));
      jws.sign(new RSASSASigner(ISSUER_KEY));
      return jws.serialize();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<String> strings(JsonNode list) {
    List<String> strings = new ArrayList<>();
    list.forEach(item -> strings.add(item.asString()));
    return strings;
  }

  private static Stream<Arguments> casesWhere(boolean listsFirst) {
    List<Arguments> cases = new ArrayList<>();
    FILE.path("cases")
        .forEach(c -> {
          if ((c.has("listing") || c.has("tools")) == listsFirst) {
            cases.add(arguments(named(c.path("id").asString(), c)));
          }
        });
    return cases.stream();
  }

  private static JsonNode read() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "door", "door.json").toFile());
  }

  private static RSAKey rsaKey() {
    try {
      return new RSAKeyGenerator(2048).keyID("conformance").generate();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String serveJwks() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      byte[] jwks =
          new JWKSet(ISSUER_KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
      server.createContext(
          "/certs",
          exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, jwks.length);
            exchange.getResponseBody().write(jwks);
            exchange.close();
          });
      server.start();
      return "http://127.0.0.1:" + server.getAddress().getPort() + "/certs";
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * The version's MCP server, no more than a handshake, a list and a call need: it lists the file's
   * tools, answers each call as the case says, and keeps every call it receives.
   */
  static final class ToolServer {

    /** One tools/call as the server received it. */
    record Received(String name, JsonNode arguments, JsonNode meta, String authorization) {}

    private final HttpServer server;
    private final List<Received> calls = new CopyOnWriteArrayList<>();
    private volatile Map<String, JsonNode> answers = Map.of();
    private volatile int listingStatus;

    private ToolServer(HttpServer server) {
      this.server = server;
    }

    static ToolServer start() {
      try {
        ToolServer stub =
            new ToolServer(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0));
        stub.server.createContext("/mcp", stub::handle);
        stub.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        stub.server.start();
        return stub;
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    String url() {
      return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    /**
     * @param listingStatus the HTTP status every tools/list gets instead of the list; 0: the list
     */
    void serve(Map<String, JsonNode> answers, int listingStatus) {
      this.answers = Map.copyOf(answers);
      this.listingStatus = listingStatus;
    }

    List<Received> calls() {
      return calls;
    }

    private void handle(HttpExchange exchange) throws IOException {
      String authorization = exchange.getRequestHeaders().getFirst("Authorization");
      // Like the real server: no bearer, no answer
      if (authorization == null) {
        status(exchange, 401);
        return;
      }
      JsonNode request = JSON.readTree(exchange.getRequestBody().readAllBytes());
      String method = request.path("method").asString();
      JsonNode params = request.path("params");
      if (method.startsWith("notifications/")) {
        status(exchange, 202);
        return;
      }
      switch (method) {
        case "initialize" ->
            respond(
                exchange,
                request.path("id"),
                JSON.readTree(
                    "{\"protocolVersion\":\""
                        + params.path("protocolVersion").asString()
                        + "\",\"capabilities\":{\"tools\":{}},"
                        + "\"serverInfo\":{\"name\":\"stub-mcp-server\",\"version\":\"0.1.0\"}}"));
        case "tools/list" -> {
          if (listingStatus != 0) {
            status(exchange, listingStatus);
          } else {
            ObjectNode result = JSON.createObjectNode();
            result.set("tools", FILE.path("tool_server").path("tools"));
            respond(exchange, request.path("id"), result);
          }
        }
        case "tools/call" -> {
          String name = params.path("name").asString();
          calls.add(
              new Received(
                  name,
                  params.has("arguments") ? params.get("arguments") : null,
                  params.has("_meta") ? params.get("_meta") : null,
                  authorization));
          JsonNode answer = answers.get(name);
          if (answer != null && answer.has("status")) {
            status(exchange, answer.path("status").asInt());
          } else {
            respond(exchange, request.path("id"), resultOf(name, answer));
          }
        }
        default -> status(exchange, 404);
      }
    }

    /** The MCP result of an answer: its text, isError and, when it has one, its _meta. */
    private static JsonNode resultOf(String name, JsonNode answer) {
      ObjectNode result = JSON.createObjectNode();
      ObjectNode content = result.putArray("content").addObject();
      content.put("type", "text");
      if (answer == null) {
        content.put("text", "unknown tool " + name);
        result.put("isError", true);
        return result;
      }
      content.put("text", answer.path("text").asString());
      result.put("isError", answer.path("isError").asBoolean());
      if (answer.has("_meta") && !answer.path("_meta").isNull()) {
        result.set("_meta", answer.path("_meta"));
      }
      return result;
    }

    private static void respond(HttpExchange exchange, JsonNode id, JsonNode result)
        throws IOException {
      ObjectNode response = JSON.createObjectNode();
      response.put("jsonrpc", "2.0");
      response.set("id", id);
      response.set("result", result);
      byte[] body = JSON.writeValueAsBytes(response);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    }

    private static void status(HttpExchange exchange, int status) throws IOException {
      exchange.sendResponseHeaders(status, -1);
      exchange.close();
    }
  }
}
