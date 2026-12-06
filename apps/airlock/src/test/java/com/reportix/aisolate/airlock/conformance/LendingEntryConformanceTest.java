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
import com.reportix.aisolate.airlock.infrastructure.lending.LendingGate;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.LentFixture;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.DiscoveredAirlock;
import com.reportix.aisolate.config.Lent;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.apache.catalina.connector.Connector;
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
 * {@code conformance/cases/lending/entry.json}: the lending entry as a borrowing airlock's pod
 * meets it, on the pod's lending connector, through its real HTTP chain, the port's filter,
 * admission and audit trail, and the real MCP client relaying to a stub of the version's MCP
 * server, which records what it receives. The pod serves the case's version, lends what the case's
 * lent.json says and has no ingest, so its lines are clear. Shared with the Python airlock.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = LendingEntryConformanceTest.Pod.class)
@Import(LendingEntryConformanceTest.Stubs.class)
class LendingEntryConformanceTest {

  /** Decimals exact, so a number compares by its value and the file's text keeps it. */
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private static final JsonNode FILE = read();

  private static final RSAKey ISSUER_KEY = rsaKey();

  /** The issuer's keys, served once for every context this class starts. */
  private static final String JWKS = serveJwks();

  private static final ToolServer TOOL_SERVER = ToolServer.start();

  /** The version's lending directory, as the controller mounts it: every pod of this class's. */
  private static final Path LENDING = lendingDirectory();

  /**
   * The pod's clock, which the door's limit reads: each case starts a day after the last, so no
   * window carries over and every request of a case is at one instant.
   */
  private static final AtomicReference<Instant> NOW =
      new AtomicReference<>(Instant.parse("2026-12-05T10:00:00Z"));

  /** The version the pod serves: the file's, with the case's testers. */
  private static final AtomicReference<AirlockDefinition> SERVED = new AtomicReference<>();

  /** A line's fields that differ on every run: the runner does not compare them. */
  private static final List<String> VARYING = List.of("ts", "trace_id", "duration_ms");

  /** What an answer may carry besides the headers a case names: the HTTP server's own framing. */
  private static final Set<String> FRAMING =
      Set.of("content-length", "date", "connection", "keep-alive", "transfer-encoding");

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
              "aisolate.tools.pods=" + limit.path("pods").asInt(),
              "aisolate.lending.dir=" + LENDING,
              "aisolate.lending.port=0")
          .and(AirlockTestConfig.LLMS)
          .applyTo(context);
    }
  }

  @TestConfiguration
  static class Stubs {
    /** The model a version would ask: the entry asks none, which every case checks. */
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

  /** Serves the case's version alone: the one version the pod lends from. */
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
  @Autowired Connector lendingConnector;
  @Autowired ScriptedChatModel model;

  static Stream<Arguments> cases() {
    return casesWhere(false);
  }

  static Stream<Arguments> casesOnAPodOfTheirOwn() {
    return casesWhere(true);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenACase_whenItsRequestsArePosted_thenTheEntryAnswersAndRecordsAsPinned(JsonNode c)
      throws IOException {
    run(c);
  }

  /**
   * The pod's MCP client keeps the version's tool list once a listing succeeded, so a case whose
   * listing fails, or that shows the MCP server was not asked for its list, needs a pod that has
   * not listed yet: a fresh one.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("casesOnAPodOfTheirOwn")
  @DirtiesContext(methodMode = DirtiesContext.MethodMode.BEFORE_METHOD)
  void givenACaseThatListsFirst_whenItsRequestsArePosted_thenAnsweredAsPinned(JsonNode c)
      throws IOException {
    run(c);
  }

  private void run(JsonNode c) throws IOException {
    // Arrange
    String id = c.path("id").asString();
    SERVED.set(definition(c));
    TOOL_SERVER.serve(answers(c), c.path("listing").path("status").asInt(0));
    NOW.set(NOW.get().plus(Duration.ofDays(1)));
    model.reset();
    lend(c.has("lent") ? c.path("lent") : FILE.path("lent"));
    String bearer = bearer(c.path("claims"));
    int at = 0;
    for (JsonNode request : c.path("requests")) {
      String step = id + " request " + at++;
      if (request.has("lent")) {
        lend(request.path("lent"));
      }
      int linesBefore = audit.lines().size();
      int relaysBefore = TOOL_SERVER.calls().size();
      int listingsBefore = TOOL_SERVER.listings();

      // Act
      Answer answer = send(c, request, bearer);

      // Assert
      JsonNode expect = request.path("expect");
      List<String> written = audit.lines();
      List<String> lines = written.subList(linesBefore, written.size());
      List<ToolServer.Received> received = List.copyOf(TOOL_SERVER.calls());
      List<ToolServer.Received> relays = received.subList(relaysBefore, received.size());
      assertThat(answer.status()).as(step + ": status").isEqualTo(expect.path("status").asInt());
      assertAnswer(step, request, answer, expect);
      assertRelayed(step, relays, expect, bearer);
      assertLine(step, lines, expect);
      if (expect.has("listed")) {
        assertThat(TOOL_SERVER.listings() > listingsBefore)
            .as(step + ": the MCP server asked for its list")
            .isEqualTo(expect.path("listed").asBoolean());
      }
    }
    assertThat(model.prompts()).as(id + ": the entry asks no model").isEmpty();
  }

  private static void assertAnswer(String step, JsonNode request, Answer answer, JsonNode expect) {
    expect
        .path("headers")
        .properties()
        .forEach(header ->
            assertThat(answer.header(header.getKey()))
                .as(step + ": header " + header.getKey())
                .containsExactly(header.getValue().asString()));
    if (expect.path("only_headers").asBoolean()) {
      Set<String> named = new HashSet<>(FRAMING);
      expect
          .path("headers")
          .propertyNames()
          .forEach(name -> named.add(name.toLowerCase(Locale.ROOT)));
      assertThat(answer.headers().keySet()).as(step + ": only these headers").isSubsetOf(named);
    }
    if (expect.path("status").asInt() == 202) {
      assertThat(answer.body()).as(step + ": a notification's answer").isEmpty();
      return;
    }
    JsonNode body = JSON.readTree(answer.body());
    if (expect.has("body")) {
      assertSame(step + ": body", body, expect.path("body"), true);
    }
    if (expect.has("detail")) {
      assertThat(body.path("detail").asString())
          .as(step + ": detail")
          .isEqualTo(expect.path("detail").asString());
    }
    if (expect.has("problem")) {
      assertSame(step + ": problem", body, expect.path("problem"), false);
    }
    if (expect.has("result") || expect.has("tools") || expect.has("call")) {
      // An answer of the MCP server's, or the entry's own result, goes back with the request's id
      assertSame(step + ": id", body.path("id"), JSON.readTree(text(request)).path("id"), true);
    }
    if (expect.has("result")) {
      assertSame(step + ": result", body.path("result"), expect.path("result"), false);
    }
    if (expect.has("tools")) {
      List<String> names = new ArrayList<>();
      body.path("result").path("tools").forEach(tool -> names.add(tool.path("name").asString()));
      assertThat(names)
          .as(step + ": tools")
          .containsExactlyElementsOf(strings(expect.path("tools")));
    }
    if (expect.has("call")) {
      JsonNode result = body.path("result");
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
    String traceId = line.path("trace_id").asString();
    if (expect.has("trace_id")) {
      assertThat(traceId).as(step + ": trace_id").isEqualTo(expect.path("trace_id").asString());
    }
    if (expect.has("trace_id_not")) {
      assertThat(traceId)
          .as(step + ": trace_id, one of the pod's own")
          .matches("[0-9a-f]{32}")
          .isNotEqualTo(expect.path("trace_id_not").asString());
    }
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

  /** The case's lent.json, or none for null, as the kubelet swaps the Secret's file. */
  private static void lend(JsonNode text) throws IOException {
    if (text.isNull()) {
      Files.deleteIfExists(LENDING.resolve(Lent.FILE));
    } else {
      LentFixture.write(LENDING, text.asString());
    }
  }

  /** A response as read off the wire: its status, its headers by lowercase name, its body. */
  record Answer(int status, Map<String, List<String>> headers, String body) {

    List<String> header(String name) {
      return headers.getOrDefault(name.toLowerCase(Locale.ROOT), List.of());
    }
  }

  private Answer send(JsonNode c, JsonNode request, String bearer) {
    // A POST by default; a GET, a DELETE or an OPTIONS goes without a body
    String method = request.path("method").asString("POST");
    byte[] body =
        List.of("GET", "DELETE", "OPTIONS").contains(method) ? new byte[0] : bytes(request);
    URI uri = uri(request);
    Map<String, List<String>> headers = headers(c, request, bearer);
    boolean sendable =
        headers.values().stream()
            .flatMap(List::stream)
            .allMatch(value -> value.chars().allMatch(ch -> ch >= 0x20 && ch < 0x7f));
    return sendable
        ? overTheJdksClient(uri, method, body, headers)
        : overASocket(uri, method, body, headers);
  }

  /** Where the request goes: the entry on the lending port, or a path of the pod's own port. */
  private URI uri(JsonNode request) {
    String path =
        switch (request.path("at").asString("entry")) {
          case "entry" -> request.path("path").asString(LendingGate.PATH);
          case "door" -> door();
          case "chat-port" -> LendingGate.PATH;
          default -> throw new IllegalArgumentException(request.path("at").asString());
        };
    int to =
        "entry".equals(request.path("at").asString("entry"))
            ? lendingConnector.getLocalPort()
            : port;
    return URI.create("http://localhost:" + to + path);
  }

  /**
   * The headers every request carries, by name in any case: the token, the secret and the stated
   * version, each field of a list sent once; the request's own replace the default of their name, a
   * null leaving it out.
   */
  private static Map<String, List<String>> headers(JsonNode c, JsonNode request, String bearer) {
    Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    headers.put("Content-Type", List.of("application/json"));
    headers.put("Accept", List.of("application/json, text/event-stream"));
    headers.put("Authorization", List.of("Bearer " + bearer));
    headers.put(
        LendingGate.SECRET_HEADER,
        fields(
            c,
            request,
            "secret",
            "secrets",
            FILE.path("secrets").path("workforce-cost").asString()));
    headers.put(
        LendingGate.VERSION_HEADER,
        fields(c, request, "borrowing_version", "borrowing_versions", "v1"));
    request
        .path("headers")
        .properties()
        .forEach(header -> {
          if (header.getValue().isNull()) {
            headers.remove(header.getKey());
          } else {
            headers.put(header.getKey(), List.of(header.getValue().asString()));
          }
        });
    headers.values().removeIf(List::isEmpty);
    return headers;
  }

  /**
   * The fields of one header: the request's list, else the request's value, else the case's, else
   * the default; a null value sends none.
   */
  private static List<String> fields(
      JsonNode c, JsonNode request, String one, String many, String otherwise) {
    if (request.has(many)) {
      return strings(request.path(many));
    }
    JsonNode value = request.has(one) ? request.path(one) : c.path(one);
    if (value.isMissingNode()) {
      return List.of(otherwise);
    }
    return value.isNull() ? List.of() : List.of(value.asString());
  }

  private static Answer overTheJdksClient(
      URI uri, String method, byte[] body, Map<String, List<String>> headers) {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(uri)
            .method(
                method,
                body.length == 0 && !"POST".equals(method)
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body));
    headers.forEach((name, values) -> values.forEach(value -> builder.header(name, value)));
    try (HttpClient http = HttpClient.newHttpClient()) {
      HttpResponse<String> response =
          http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
      Map<String, List<String>> answered = new TreeMap<>();
      response
          .headers()
          .map()
          .forEach((name, values) -> answered.put(name.toLowerCase(Locale.ROOT), values));
      return new Answer(response.statusCode(), answered, response.body());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /**
   * The request's bytes as written, for a header value the JDK's client refuses to send: a line
   * break folded into it. One connection, closed after the answer.
   */
  private static Answer overASocket(
      URI uri, String method, byte[] body, Map<String, List<String>> headers) {
    StringBuilder head = new StringBuilder(method + " " + uri.getRawPath() + " HTTP/1.1\r\n");
    head.append("Host: ").append(uri.getHost()).append(':').append(uri.getPort()).append("\r\n");
    head.append("Connection: close\r\n");
    headers.forEach((name, values) ->
        values.forEach(value -> head.append(name).append(": ").append(value).append("\r\n")));
    head.append("Content-Length: ").append(body.length).append("\r\n\r\n");
    try (Socket socket = new Socket(uri.getHost(), uri.getPort())) {
      socket.setSoTimeout(20_000);
      socket.getOutputStream().write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
      socket.getOutputStream().write(body);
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
      String payload = headAndBody.length > 1 ? headAndBody[1] : "";
      if (answered.getOrDefault("transfer-encoding", List.of()).contains("chunked")) {
        payload = unchunked(payload);
      }
      return new Answer(
          Integer.parseInt(lines[0].split(" ")[1]),
          answered,
          new String(payload.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String unchunked(String chunked) {
    StringBuilder body = new StringBuilder();
    int at = 0;
    while (true) {
      int end = chunked.indexOf("\r\n", at);
      int size = Integer.parseInt(chunked.substring(at, end).trim(), 16);
      if (size == 0) {
        return body.toString();
      }
      body.append(chunked, end + 2, end + 2 + size);
      at = end + 2 + size + 2;
    }
  }

  /** The request's bytes: its body as UTF-8, padded with spaces to pad_to bytes when given. */
  private static byte[] bytes(JsonNode request) {
    byte[] body = request.path("body").asString("").getBytes(StandardCharsets.UTF_8);
    if (!request.has("pad_to")) {
      return body;
    }
    byte[] padded = Arrays.copyOf(body, request.path("pad_to").asInt());
    Arrays.fill(padded, body.length, padded.length, (byte) ' ');
    return padded;
  }

  private static String text(JsonNode request) {
    return new String(bytes(request), StandardCharsets.UTF_8);
  }

  private static String door() {
    JsonNode version = FILE.path("version");
    return "/v1/spaces/"
        + version.path("space").asString()
        + "/airlocks/"
        + version.path("airlock").asString()
        + "/versions/"
        + version.path("version").asString()
        + "/mcp";
  }

  /** The file's version, with the case's testers, which make it a draft. */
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
            strings(version.path("toolCallers"))),
        "granite",
        strings(version.path("tools")),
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
          boolean ownPod =
              c.has("listing")
                  || StreamSupport.stream(c.path("requests").spliterator(), false)
                      .anyMatch(request -> request.path("expect").has("listed"));
          if (ownPod == listsFirst) {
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
    return JSON.readTree(Path.of(cases, "lending", "entry.json").toFile());
  }

  private static Path lendingDirectory() {
    try {
      return Files.createTempDirectory("aisolate-lending-entry");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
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
   * tools, answers each call as the case says, and keeps every call and counts every list it
   * receives.
   */
  static final class ToolServer {

    /** One tools/call as the server received it. */
    record Received(String name, JsonNode arguments, JsonNode meta, String authorization) {}

    private final HttpServer server;
    private final List<Received> calls = new CopyOnWriteArrayList<>();
    private final AtomicInteger listings = new AtomicInteger();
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

    int listings() {
      return listings.get();
    }

    private void handle(HttpExchange exchange) throws IOException {
      String authorization = exchange.getRequestHeaders().getFirst("Authorization");
      // Like the real server: no bearer, no answer
      if (authorization == null) {
        status(exchange, 401);
        return;
      }
      ByteArrayOutputStream read = new ByteArrayOutputStream();
      exchange.getRequestBody().transferTo(read);
      JsonNode request = JSON.readTree(read.toByteArray());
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
          listings.incrementAndGet();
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
