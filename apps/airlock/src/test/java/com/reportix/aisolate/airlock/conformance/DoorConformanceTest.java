package com.reportix.aisolate.airlock.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.CaseCatalog;
import com.reportix.aisolate.airlock.support.ConformanceAsserts;
import com.reportix.aisolate.airlock.support.ConformanceIssuer;
import com.reportix.aisolate.airlock.support.McpServerStub;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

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

  private static final JsonMapper JSON = ConformanceAsserts.JSON;

  private static final JsonNode FILE = read();

  /** The issuer's keys, served once for every context this class starts. */
  private static final ConformanceIssuer ISSUER = ConformanceIssuer.start();

  private static final McpServerStub TOOL_SERVER =
      McpServerStub.start(FILE.path("tool_server").path("tools"), JSON);

  /**
   * The pod's clock, which the door's limit reads: each case starts a day after the last, so no
   * window carries over and every request of a case is at one instant.
   */
  private static final AtomicReference<Instant> NOW =
      new AtomicReference<>(Instant.parse("2026-12-04T10:00:00Z"));

  /** The version the pod serves: the file's, with the case's tool callers or testers. */
  private static final CaseCatalog SERVED =
      new CaseCatalog(FILE.path("version").path("revision").asString());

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
      return SERVED;
    }

    @Bean
    InstantSource podClock() {
      return NOW::get;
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
    SERVED.serve(CaseCatalog.definition(FILE.path("version"), c));
    TOOL_SERVER.serve(McpServerStub.answers(FILE, c), c.path("listing").path("status").asInt(0));
    NOW.set(NOW.get().plus(Duration.ofDays(1)));
    model.reset();
    String bearer = ISSUER.bearer(c.path("claims"), FILE.path("token"));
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
      List<McpServerStub.Received> received = List.copyOf(TOOL_SERVER.calls());
      List<McpServerStub.Received> relays = received.subList(relaysBefore, received.size());
      assertThat(response.statusCode())
          .as(step + ": status")
          .isEqualTo(expect.path("status").asInt());
      assertAnswer(step, request, response, expect);
      ConformanceAsserts.assertRelayed(step, relays, expect, bearer);
      ConformanceAsserts.assertLine(step, lines, expect);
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
      ConformanceAsserts.assertSame(step + ": body", answer, expect.path("body"), true);
    }
    if (expect.has("detail")) {
      assertThat(answer.path("detail").asString())
          .as(step + ": detail")
          .isEqualTo(expect.path("detail").asString());
    }
    if (expect.has("problem")) {
      ConformanceAsserts.assertSame(step + ": problem", answer, expect.path("problem"), false);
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
      ConformanceAsserts.assertSame(
          step + ": id", answer.path("id"), JSON.readTree(body(request)).path("id"), true);
    }
    if (expect.has("result")) {
      ConformanceAsserts.assertSame(
          step + ": result", answer.path("result"), expect.path("result"), false);
    }
    if (expect.has("tools")) {
      List<String> names = new ArrayList<>();
      answer.path("result").path("tools").forEach(tool -> names.add(tool.path("name").asString()));
      assertThat(names)
          .as(step + ": tools")
          .containsExactlyElementsOf(CaseCatalog.strings(expect.path("tools")));
    }
    if (expect.has("call")) {
      ConformanceAsserts.assertCall(step, answer.path("result"), expect.path("call"));
    }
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
    return ConformanceAsserts.CASE_FILES.readTree(Path.of(cases, "door", "door.json").toFile());
  }
}
