package com.reportix.aisolate.airlock.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.HandlerCatalog;
import com.reportix.aisolate.airlock.domain.chat.Handlers;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.ConversationBackendStub;
import com.reportix.aisolate.airlock.support.FakeHandlerCatalog;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.airlock.support.TestIssuer;
import com.reportix.aisolate.identity.testing.Http;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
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
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.json.JsonMapper;

/**
 * A person's history as the served pod gives it (H4): admitted as a question is, then asked of the
 * backend with the person's token, which {@link ConversationBackendStub} keeps apart by its {@code
 * sub}. Tokens come from an issuer of the test's own, so that one person can be given a new token
 * without the airlock's role.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = ConversationHistoryIntegrationTest.Release.class)
@Import(ConversationHistoryIntegrationTest.Stubs.class)
@ExtendWith(OutputCaptureExtension.class)
class ConversationHistoryIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String SPACE = "history-lab";
  private static final String AIRLOCK = "keeper";
  private static final String INGEST_TOKEN = "ingest-token-of-history-lab";

  /** H4's routes, as a span or a log line may name them. */
  private static final String CONVERSATIONS =
      "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/conversations";

  private static final String CONVERSATION = CONVERSATIONS + "/{id}";

  static final TestIssuer ISSUER = TestIssuer.start();
  static final ConversationBackendStub BACKEND = ConversationBackendStub.start(INGEST_TOKEN);
  static final Path RELEASE = writeRelease();

  static final class Release
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(ISSUER.properties())
          .and(AirlockTestConfig.LLMS)
          .and(
              "aisolate.config.dir=" + RELEASE.resolve("documents"),
              "aisolate.audit.token-file=" + RELEASE.resolve("ingest-token"),
              "aisolate.conversations.url=" + BACKEND.url())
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
    CountingMemory countingMemory() {
      return new CountingMemory();
    }

    /** The spans the pod would send to the OTLP endpoint. */
    @Bean
    InMemorySpanExporter spans() {
      return InMemorySpanExporter.create();
    }
  }

  /** The airlock's one conversation memory, counting what runs: a handler resolved or recalled. */
  static final class CountingMemory implements HandlerCatalog {

    final AtomicInteger ran = new AtomicInteger();
    private final FakeHandlerCatalog handlers =
        new FakeHandlerCatalog()
            .memory("CountingMemory", 0, (exchange, aisolate) -> ran.incrementAndGet());

    @Override
    public Handlers resolveHandlers(AirlockDefinition airlock) {
      ran.incrementAndGet();
      return handlers.resolveHandlers(airlock);
    }
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @LocalServerPort int port;
  @Autowired ScriptedChatModel model;
  @Autowired CountingMemory memory;
  @Autowired InMemorySpanExporter spans;
  @Autowired SdkTracerProvider tracerProvider;

  private final String eric = person("u-eric", "eric@acme.example", "employee");
  private final String leo = person("u-leo", "leo@acme.example", "employee");

  @BeforeEach
  void reset() {
    model.reset();
    BACKEND.reset();
    spans.reset();
  }

  @AfterAll
  static void stop() {
    BACKEND.close();
    ISSUER.close();
  }

  @Test
  void givenTwoPeople_whenEachLists_thenEachSeesTheirOwn() {
    // Arrange: each asked once, in a conversation of their own
    model.answer("Three months.").answer("Twenty days.");
    ask(eric, "What is my notice period?", "conversation-of-eric");
    ask(leo, "How many days of leave?", "conversation-of-leo");

    // Act
    HttpResponse<String> erics = history(eric, "GET", "");
    HttpResponse<String> leos = history(leo, "GET", "");

    // Assert: the person is the token's sub, and the backend was handed that very token
    assertThat(erics.statusCode()).as("body: %s", erics.body()).isEqualTo(200);
    assertThat(leos.statusCode()).as("body: %s", leos.body()).isEqualTo(200);
    assertThat(ids(erics)).containsExactly("conversation-of-eric");
    assertThat(ids(leos)).containsExactly("conversation-of-leo");
    assertThat(BACKEND.requests())
        .filteredOn(request -> request.method().equals("GET"))
        .extracting(request -> request.headers().get("aisolate-user-token"))
        .containsExactly(eric, leo);
  }

  @Test
  void
      givenAPersonTheAirlockNoLongerAdmits_whenTheyListReadOrDelete_then403AndTheBackendIsNotCalled() {
    // Arrange: leo asked while his token held the airlock's role; his new one holds none of its
    model.answer("Twenty days.");
    ask(leo, "How many days of leave?", "conversation-of-leo");
    String leoWithoutTheRole = person("u-leo", "leo@acme.example", "intern");
    int before = BACKEND.requests().size();

    // Act
    List<Integer> statuses =
        List.of(
                history(leoWithoutTheRole, "GET", ""),
                history(leoWithoutTheRole, "GET", "/conversation-of-leo"),
                history(leoWithoutTheRole, "DELETE", "/conversation-of-leo"),
                history(leoWithoutTheRole, "DELETE", ""))
            .stream()
            .map(HttpResponse::statusCode)
            .toList();

    // Assert: refused at admission, so his token went nowhere, and his conversation is still there
    assertThat(statuses).containsExactly(403, 403, 403, 403);
    assertThat(BACKEND.requests()).hasSize(before);
    HttpResponse<String> kept = history(leo, "GET", "");
    assertThat(ids(kept)).containsExactly("conversation-of-leo");
  }

  @Test
  void givenAHistoryRequest_whenServed_thenNoHandlerRanAndNoLineWasWritten() {
    // Arrange: one exchange, which ran the memory and wrote its line
    model.answer("Three months.");
    ask(eric, "What is my notice period?", "conversation-of-eric");
    memory.ran.set(0);
    int lines = audit.lines().size();

    // Act: each of the four
    List<Integer> statuses =
        List.of(
                history(eric, "GET", ""),
                history(eric, "GET", "/conversation-of-eric"),
                history(eric, "DELETE", "/conversation-of-eric"),
                history(eric, "DELETE", ""))
            .stream()
            .map(HttpResponse::statusCode)
            .toList();

    // Assert
    assertThat(statuses).containsExactly(200, 200, 204, 204);
    assertThat(memory.ran).hasValue(0);
    assertThat(audit.lines()).hasSize(lines);
    assertThat(model.prompts()).hasSize(1);
  }

  @Test
  void givenAHistoryRequest_whenTraced_thenNoSpanCarriesTheId() {
    // Arrange
    model.answer("Three months.");
    ask(eric, "What is my notice period?", "conversation-of-eric");
    tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);
    spans.reset();

    // Act
    HttpResponse<String> read = history(eric, "GET", "/conversation-of-eric");
    HttpResponse<String> deleted = history(eric, "DELETE", "/conversation-of-eric");

    // Assert: the server span names the route, never the path, and nothing else holds the id
    assertThat(read.statusCode()).isEqualTo(200);
    assertThat(deleted.statusCode()).isEqualTo(204);
    tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);
    List<SpanData> traced = spans.getFinishedSpanItems();
    assertThat(traced)
        .extracting(SpanData::getName)
        .contains("http get " + CONVERSATION, "http delete " + CONVERSATION);
    assertThat(traced)
        .filteredOn(span -> span.getName().startsWith("http "))
        .extracting(span -> attribute(span, "http.url"))
        .containsOnly(CONVERSATION);
    assertThat(traced)
        .allSatisfy(span -> assertThat(exposed(span)).doesNotContain("conversation-of-eric"));
  }

  @Test
  void givenAChat_whenTraced_thenItsServerSpanNamesTheRouteAndItsExchangeIsAsBefore() {
    // Arrange
    model.answer("Three months.");

    // Act
    ask(eric, "What is my notice period?", "conversation-of-eric");

    // Assert: http.url is the route now; the span's name, its other tags and the exchange beneath
    // it are what they were
    tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);
    String route = "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/chat";
    SpanData server = spanNamed("http post " + route);
    assertThat(attribute(server, "http.url")).isEqualTo(route);
    assertThat(attribute(server, "uri")).isEqualTo(route);
    assertThat(attribute(server, "method")).isEqualTo("POST");
    assertThat(attribute(server, "status")).isEqualTo("200");
    assertThat(attribute(server, "outcome")).isEqualTo("SUCCESS");
    SpanData exchange = spanNamed("exchange " + SPACE + "/" + AIRLOCK);
    assertThat(exchange.getParentSpanId()).isEqualTo(server.getSpanId());
    assertThat(attribute(exchange, "aisolate.airlock")).isEqualTo(AIRLOCK);
    assertThat(spans.getFinishedSpanItems())
        .allSatisfy(span ->
            assertThat(exposed(span))
                .doesNotContain("conversation-of-eric", "/v1/spaces/" + SPACE));
  }

  @Test
  void givenARefusedHistoryRequest_whenLogged_thenTheLineNamesNoId(CapturedOutput output) {
    // Arrange: leo without the airlock's role, then eric with the backend down
    String leoWithoutTheRole = person("u-leo", "leo@acme.example", "intern");

    // Act
    HttpResponse<String> forbidden = history(leoWithoutTheRole, "GET", "/conversation-of-leo");
    BACKEND.stop();
    HttpResponse<String> unavailable = history(eric, "GET", "/conversation-of-eric");

    // Assert: each line names the airlock and the route, never the path, the id or the token
    assertThat(forbidden.statusCode()).isEqualTo(403);
    assertThat(unavailable.statusCode()).isEqualTo(503);
    assertThat(output.getAll())
        .contains(
            "403 GET " + CONVERSATION + ": " + SPACE + "/" + AIRLOCK + " does not admit roles",
            "conversation history not served for " + SPACE + "/" + AIRLOCK + ": ConnectException")
        .doesNotContain(
            "conversation-of-leo",
            "conversation-of-eric",
            leoWithoutTheRole,
            eric,
            INGEST_TOKEN,
            "/v1/spaces/" + SPACE);
  }

  private String person(String sub, String email, String role) {
    return ISSUER.person(sub, email, "acme-chat", List.of(role));
  }

  /** One question, answered as JSON. */
  private void ask(String bearer, String message, String conversation) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(base() + "/chat"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    JSON.writeValueAsString(
                        Map.of("message", message, "conversation", conversation))));
    HttpResponse<String> response = Http.send(Http.bearer(request, bearer).build());
    assertThat(response.statusCode()).as("body: %s", response.body()).isEqualTo(200);
  }

  /** A history request: {@code path} after {@code …/conversations}, empty for the airlock's. */
  private HttpResponse<String> history(String bearer, String method, String path) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(base() + "/conversations" + path))
            .method(method, HttpRequest.BodyPublishers.noBody());
    return Http.send(Http.bearer(request, bearer).build());
  }

  private String base() {
    return "http://localhost:"
        + port
        + "/v1/spaces/"
        + SPACE
        + "/airlocks/"
        + AIRLOCK
        + "/versions/v1";
  }

  private static List<String> ids(HttpResponse<String> list) {
    return StreamSupport.stream(
            JSON.readTree(list.body()).path("conversations").spliterator(), false)
        .map(conversation -> conversation.path("id").asString())
        .toList();
  }

  private SpanData spanNamed(String name) {
    List<SpanData> traced = spans.getFinishedSpanItems();
    return traced.stream()
        .filter(span -> span.getName().equals(name))
        .findFirst()
        .orElseThrow(() ->
            new AssertionError(
                name + " is not among " + traced.stream().map(SpanData::getName).toList()));
  }

  private static String attribute(SpanData span, String key) {
    return span.getAttributes().get(AttributeKey.stringKey(key));
  }

  /** What a span carries out of the pod: its name, its attributes, its events with theirs. */
  private static String exposed(SpanData span) {
    String events =
        span.getEvents().stream()
            .map(event -> event.getName() + " " + event.getAttributes())
            .collect(Collectors.joining(" "));
    return span.getName()
        + " "
        + span.getAttributes()
        + " "
        + events
        + " "
        + span.getStatus().getDescription();
  }

  private static Path writeRelease() {
    try {
      Path root =
          Files.createTempDirectory(Files.createDirectories(Path.of("build")), "history-lab-");
      Path documents = Files.createDirectories(root.resolve("documents"));
      Files.writeString(root.resolve("ingest-token"), INGEST_TOKEN + "\n");
      Files.writeString(
          documents.resolve("space.yaml"),
          """
          apiVersion: aisolate.dev/v1
          kind: Space
          metadata: {name: history-lab}
          spec:
            displayName: History lab
            access: {roles: [employee]}
            llms: [{id: scripted, provider: ollama, url: http://host.minikube.internal:11434, model: scripted}]
          """);
      Files.writeString(
          documents.resolve("airlocks.yaml"),
          """
          apiVersion: aisolate.dev/v1
          kind: Airlock
          metadata: {name: keeper}
          spec:
            space: history-lab
            displayName: Keeper
            access: {roles: [employee], callers: [acme-chat]}
            conversations: {keep: true}
          ---
          apiVersion: aisolate.dev/v1
          kind: AirlockVersion
          metadata: {name: keeper-v1}
          spec:
            airlock: keeper
            version: v1
            llm: scripted
            prompt: You are the history lab's assistant.
            tools: []
          """);
      return root;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
