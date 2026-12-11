package com.reportix.aisolate.airlock.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.infrastructure.lending.LendingGate;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.CaseCatalog;
import com.reportix.aisolate.airlock.support.ConformanceAsserts;
import com.reportix.aisolate.airlock.support.ConformanceIssuer;
import com.reportix.aisolate.airlock.support.LentFixture;
import com.reportix.aisolate.airlock.support.McpServerStub;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.config.Lent;
import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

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

  private static final JsonMapper JSON = ConformanceAsserts.JSON;

  private static final JsonNode FILE = read();

  /** The issuer's keys, served once for every context this class starts. */
  private static final ConformanceIssuer ISSUER = ConformanceIssuer.start();

  private static final McpServerStub TOOL_SERVER =
      McpServerStub.start(FILE.path("tool_server").path("tools"), JSON);

  /** The version's lending directory, as the controller mounts it: every pod of this class's. */
  private static final Path LENDING = lendingDirectory();

  /**
   * The pod's clock, which the door's limit reads: each case starts a day after the last, so no
   * window carries over and every request of a case is at one instant.
   */
  private static final AtomicReference<Instant> NOW =
      new AtomicReference<>(Instant.parse("2026-12-05T10:00:00Z"));

  /** The version the pod serves and lends from: the file's, with the case's testers. */
  private static final CaseCatalog SERVED =
      new CaseCatalog(FILE.path("version").path("revision").asString());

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
              "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=" + ISSUER.jwksUrl(),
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
      return SERVED;
    }

    @Bean
    InstantSource podClock() {
      return NOW::get;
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
    SERVED.serve(CaseCatalog.definition(FILE.path("version"), c));
    TOOL_SERVER.serve(McpServerStub.answers(FILE, c), c.path("listing").path("status").asInt(0));
    NOW.set(NOW.get().plus(Duration.ofDays(1)));
    model.reset();
    lend(c.has("lent") ? c.path("lent") : FILE.path("lent"));
    String bearer = ISSUER.bearer(c.path("claims"), FILE.path("token"));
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
      List<McpServerStub.Received> received = List.copyOf(TOOL_SERVER.calls());
      List<McpServerStub.Received> relays = received.subList(relaysBefore, received.size());
      assertThat(answer.status()).as(step + ": status").isEqualTo(expect.path("status").asInt());
      assertAnswer(step, request, answer, expect);
      ConformanceAsserts.assertRelayed(step, relays, expect, bearer);
      assertTrace(step, ConformanceAsserts.assertLine(step, lines, expect), expect);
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
      ConformanceAsserts.assertSame(step + ": body", body, expect.path("body"), true);
    }
    if (expect.has("detail")) {
      assertThat(body.path("detail").asString())
          .as(step + ": detail")
          .isEqualTo(expect.path("detail").asString());
    }
    if (expect.has("problem")) {
      ConformanceAsserts.assertSame(step + ": problem", body, expect.path("problem"), false);
    }
    if (expect.has("result") || expect.has("tools") || expect.has("call")) {
      // An answer of the MCP server's, or the entry's own result, goes back with the request's id
      ConformanceAsserts.assertSame(
          step + ": id", body.path("id"), JSON.readTree(text(request)).path("id"), true);
    }
    if (expect.has("result")) {
      ConformanceAsserts.assertSame(
          step + ": result", body.path("result"), expect.path("result"), false);
    }
    if (expect.has("tools")) {
      List<String> names = new ArrayList<>();
      body.path("result").path("tools").forEach(tool -> names.add(tool.path("name").asString()));
      assertThat(names)
          .as(step + ": tools")
          .containsExactlyElementsOf(CaseCatalog.strings(expect.path("tools")));
    }
    if (expect.has("call")) {
      ConformanceAsserts.assertCall(step, body.path("result"), expect.path("call"));
    }
  }

  /** The line's trace, which the generic line assert leaves out: taken, or the pod's own. */
  private static void assertTrace(String step, JsonNode line, JsonNode expect) {
    if (line == null) {
      return;
    }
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
      return CaseCatalog.strings(request.path(many));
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
    return ConformanceAsserts.CASE_FILES.readTree(Path.of(cases, "lending", "entry.json").toFile());
  }

  private static Path lendingDirectory() {
    try {
      return Files.createTempDirectory("aisolate-lending-entry");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
