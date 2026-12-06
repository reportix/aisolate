package com.reportix.aisolate.airlock.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.reportix.aisolate.airlock.AirlockApplication;
import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.HandlerCatalog;
import com.reportix.aisolate.airlock.domain.chat.Handlers;
import com.reportix.aisolate.airlock.infrastructure.conversation.BackendConversations;
import com.reportix.aisolate.airlock.infrastructure.conversation.ConversationsFactory;
import com.reportix.aisolate.airlock.support.AirlockTestConfig;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.FakeHandlerCatalog;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import com.reportix.aisolate.airlock.support.TestIssuer;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.DiscoveredAirlock;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/conversations/history.json}: a person's history requests (H4) as the
 * served pod answers them, its token checked by its resource server, against a stub of the
 * backend's history (H5) scripted by the case, and what it relays of the answer (H6). The airlock
 * and where the pod keeps conversations are the case's; nothing else of the pod is. Shared with the
 * Python airlock.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = AirlockApplication.class)
@ContextConfiguration(initializers = ConversationHistoryConformanceTest.Pod.class)
@Import(ConversationHistoryConformanceTest.Stubs.class)
@ExtendWith(OutputCaptureExtension.class)
class ConversationHistoryConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode HISTORY = read();
  private static final TestIssuer ISSUER = TestIssuer.start();

  /** Stands for the person's token in an expected header: the very value the runner sent. */
  private static final String PERSONS_TOKEN = "<the person's token>";

  /** What follows {@code /conversations/} in a request's path: the id it names. */
  private static final Pattern NAMED = Pattern.compile("/conversations/(.+)");

  /** The runner's waits, the file's: short, so that the case that hangs stays fast. */
  private static final BackendConversations.Waits WAITS =
      new BackendConversations.Waits(
          Duration.ofMillis(HISTORY.path("waits").path("connect_ms").asLong()),
          Duration.ofSeconds(3),
          Duration.ofSeconds(3),
          List.of(),
          Duration.ofMillis(HISTORY.path("waits").path("history_ms").asLong()));

  /** The pod's own issuer, the LLMs it starts with, and documents it starts from. */
  static final class Pod implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(ISSUER.properties())
          .and(AirlockTestConfig.LLMS)
          .and(
              "aisolate.config.dir="
                  + Path.of("src/test/resources/documents-security").toAbsolutePath())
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
    CaseAirlock caseAirlock() {
      return new CaseAirlock();
    }

    @Bean
    @Primary
    CaseConversations caseConversations() {
      return new CaseConversations();
    }

    @Bean
    @Primary
    CountingHandlers countingHandlers() {
      return new CountingHandlers();
    }
  }

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @TempDir Path dir;
  @LocalServerPort int port;
  @Autowired ScriptedChatModel model;
  @Autowired CaseAirlock airlock;
  @Autowired CaseConversations conversations;
  @Autowired CountingHandlers handlers;

  private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

  /** Where the pod keeps conversations and asks the backend for history. */
  private final Logger logger =
      (Logger) LoggerFactory.getLogger(ConversationsFactory.class.getPackageName());

  @BeforeEach
  void listen() {
    model.reset();
    handlers.ran.set(0);
    logged.list.clear();
    logged.start();
    logger.addAppender(logged);
  }

  @AfterEach
  void stopListening() {
    logger.detachAppender(logged);
    logged.stop();
  }

  @AfterAll
  static void stopTheIssuer() {
    ISSUER.close();
  }

  static Stream<Arguments> cases() {
    return stream(HISTORY.path("cases")).map(c -> arguments(named(c.path("id").asString(), c)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenAHistoryRequest_whenThePodServesIt_thenItsAnswerTheBackendsRequestAndTheLog(
      JsonNode c, CapturedOutput output) throws Exception {
    // Arrange
    JsonNode expect = c.path("expect");
    JsonNode request = c.path("request");
    String bearer = bearer(c.path("person").asString());
    airlock.serve(definition(c));
    Path tokenFile =
        Files.writeString(dir.resolve("token"), HISTORY.path("ingest_token").asString());
    try (ScriptedBackend backend = new ScriptedBackend(c.path("backend_answer"))) {
      conversations.use(
          c.path("backend").asBoolean()
              ? new BackendConversations(
                  URI.create(backend.url()), tokenFile, new SimpleMeterRegistry(), WAITS)
              : null);
      if (is(c.path("backend_answer"), "unreachable")) {
        backend.stop();
      }

      // Act
      long asking = System.nanoTime();
      HttpResponse<byte[]> response = send(request, bearer);
      Duration answered = Duration.ofNanos(System.nanoTime() - asking);

      // Assert: the pod's answer
      assertThat(response.statusCode())
          .as("body: %s", new String(response.body(), StandardCharsets.UTF_8))
          .isEqualTo(expect.path("status").asInt());
      // On every answer, whatever the case says: H4 asks it of each, refusals included
      assertThat(directives(response)).as("Cache-Control").contains("no-store");
      if (expect.path("body").isString()) {
        // Byte for byte: the backend's body as it came, never read and written again
        assertThat(response.body())
            .isEqualTo(expect.path("body").asString().getBytes(StandardCharsets.UTF_8));
        assertThat(response.headers().firstValue("Content-Type"))
            .hasValueSatisfying(type -> assertThat(type).startsWith("application/json"));
      }
      // What reached the backend: the one request, or none
      if (expect.path("backend_request").isNull()) {
        assertThat(backend.received()).isEmpty();
      } else {
        assertThat(backend.received()).hasSize(1);
        assertRequest(backend.received().getFirst(), expect.path("backend_request"), bearer);
      }
      assertLog(expect.path("log"));
      if (expect.has("within_ms")) {
        assertThat(answered).isLessThan(Duration.ofMillis(expect.path("within_ms").asLong()));
      }
      // Nothing of an exchange: no handler, no audit line, no model
      assertThat(handlers.ran).hasValue(0);
      assertThat(audit.lines()).isEmpty();
      assertThat(model.prompts()).isEmpty();
      // Nothing of the backend's refusal reaches the person, and nothing secret the log
      String marker = HISTORY.path("backend_marker").asString();
      assertThat(new String(response.body(), StandardCharsets.UTF_8)).doesNotContain(marker);
      assertThat(output.getAll()).doesNotContain(secretsOf(request, bearer));
    }
  }

  private HttpResponse<byte[]> send(JsonNode request, String bearer)
      throws IOException, InterruptedException {
    JsonNode served = HISTORY.path("airlock");
    String query = request.path("query").isString() ? "?" + request.path("query").asString() : "";
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:"
                        + port
                        + "/v1/spaces/"
                        + request.path("space").asString(served.path("space").asString())
                        + "/airlocks/"
                        + served.path("id").asString()
                        + "/versions/"
                        + request.path("version").asString(served.path("version").asString())
                        + request.path("path").asString()
                        + query))
            .method(request.path("method").asString(), HttpRequest.BodyPublishers.noBody());
    if (bearer != null) {
      builder.header("Authorization", "Bearer " + bearer);
    }
    try (HttpClient client = HttpClient.newHttpClient()) {
      return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }
  }

  /** Each directive of every {@code Cache-Control} the answer carries, in lower case. */
  private static List<String> directives(HttpResponse<?> response) {
    return response.headers().allValues("Cache-Control").stream()
        .flatMap(value -> Arrays.stream(value.split(",")))
        .map(directive -> directive.strip().toLowerCase(Locale.ROOT))
        .toList();
  }

  private static void assertRequest(
      ScriptedBackend.Received received, JsonNode expected, String bearer) {
    assertThat(received.method()).isEqualTo(expected.path("method").asString());
    assertThat(received.path()).isEqualTo(expected.path("path").asString());
    assertThat(received.query()).isEqualTo(expected.path("query").asString());
    // Each listed header once, with that value: a second bearer or person's token is no H5
    expected
        .path("headers")
        .properties()
        .forEach(header -> {
          String value = header.getValue().asString();
          assertThat(received.headers().get(header.getKey()))
              .as(header.getKey())
              .containsExactly(PERSONS_TOKEN.equals(value) ? bearer : value);
        });
    assertThat(received.body()).isEmpty();
  }

  /** The conversation code's lines in order; {@code <class>} stands for an exception's class. */
  private void assertLog(JsonNode expected) {
    List<ILoggingEvent> events = List.copyOf(logged.list);
    assertThat(events)
        .extracting(ILoggingEvent::getFormattedMessage)
        .hasSameSizeAs(stream(expected).toList());
    for (int i = 0; i < events.size(); i++) {
      JsonNode line = expected.get(i);
      String message = line.path("message").asString();
      assertThat(events.get(i).getLevel().toString()).isEqualTo(line.path("level").asString());
      if (message.endsWith("<class>")) {
        String prefix = message.substring(0, message.length() - "<class>".length());
        assertThat(events.get(i).getFormattedMessage())
            .matches(Pattern.quote(prefix) + "[A-Za-z_$][A-Za-z0-9_$.]*");
      } else {
        assertThat(events.get(i).getFormattedMessage()).isEqualTo(message);
      }
    }
  }

  /**
   * What no line may carry: the person's token, the ingest token, the backend's refusal, and the id
   * the request's path named, but {@code default}, a word any line may hold.
   */
  private static String[] secretsOf(JsonNode request, String bearer) {
    List<String> secrets = new ArrayList<>();
    if (bearer != null) {
      secrets.add(bearer);
    }
    secrets.add(HISTORY.path("ingest_token").asString());
    secrets.add(HISTORY.path("backend_marker").asString());
    var named = NAMED.matcher(request.path("path").asString());
    if (named.matches() && !named.group(1).equals("default")) {
      secrets.add(named.group(1));
    }
    return secrets.toArray(String[]::new);
  }

  /** The bearer the case's person sends; null for none. */
  private static String bearer(String person) {
    return switch (person) {
      case "none" -> null;
      case "invalid" -> "not-a-token";
      case "not-a-tester" -> token(HISTORY.path("persons").path("admitted"));
      default -> token(HISTORY.path("persons").path(person));
    };
  }

  private static String token(JsonNode person) {
    return ISSUER.person(
        person.path("sub").asString(),
        person.path("email").asString(),
        person.path("azp").asString(),
        stream(person.path("roles")).map(JsonNode::asString).toList());
  }

  /**
   * The served version as the case has it: whether its airlock keeps conversations, and for {@code
   * not-a-tester} a draft whose testers are the file's.
   */
  private static AirlockDefinition definition(JsonNode c) {
    JsonNode served = HISTORY.path("airlock");
    List<String> testers =
        c.path("person").asString().equals("not-a-tester")
            ? stream(HISTORY.path("draft_testers")).map(JsonNode::asString).toList()
            : null;
    return new AirlockDefinition(
        served.path("id").asString(),
        served.path("version").asString(),
        "",
        "conformance",
        served.path("space").asString(),
        "HR contracts",
        new AirlockDocument.Access(
            stream(served.path("roles")).map(JsonNode::asString).toList(),
            stream(served.path("callers")).map(JsonNode::asString).toList()),
        "ollama",
        List.of(),
        List.of(),
        List.of(),
        "You answer questions about contracts.",
        TestAirlocks.NO_HANDLERS,
        c.path("keep").asBoolean(),
        testers,
        null);
  }

  private static boolean is(JsonNode node, String word) {
    return node.isString() && node.asString().equals(word);
  }

  private static Stream<JsonNode> stream(JsonNode array) {
    return StreamSupport.stream(array.spliterator(), false);
  }

  private static JsonNode read() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "conversations", "history.json").toFile());
  }

  /** The one version the pod serves, the case's. */
  static final class CaseAirlock implements AirlockCatalog {

    private volatile AirlockDefinition served = definition(HISTORY.path("cases").get(0));

    void serve(AirlockDefinition airlock) {
      served = airlock;
    }

    @Override
    public Optional<AirlockDefinition> findAirlock(String id, String version) {
      AirlockDefinition airlock = served;
      return airlock.id().equals(id) && airlock.version().equals(version)
          ? Optional.of(airlock)
          : Optional.empty();
    }

    @Override
    public List<DiscoveredAirlock> listAirlocks() {
      return List.of();
    }

    @Override
    public List<AirlockDefinition> served() {
      return List.of(served);
    }

    @Override
    public String revision() {
      return "conformance";
    }
  }

  /** The case's: the backend's history at the stub's URL, or no URL at all. */
  static final class CaseConversations extends ConversationsFactory {

    private volatile BackendConversations backend;

    CaseConversations() {
      super("", null, new SimpleMeterRegistry(), WAITS);
    }

    void use(BackendConversations backend) {
      this.backend = backend;
    }

    @Override
    public Optional<BackendConversations> backend() {
      return Optional.ofNullable(backend);
    }
  }

  /** Counts every resolution of the handlers and every recall of its one memory. */
  static final class CountingHandlers implements HandlerCatalog {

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

  /**
   * The backend's history as a case scripts it: {@code {status, body}} (a string body as its text,
   * any other as its JSON, none for a 204), or never ({@code "hangs"}). What a case does not script
   * is answered 500. Each answer closes its connection. Every request is kept, in order.
   */
  private static final class ScriptedBackend implements AutoCloseable {

    /** One request: its raw path and query, header names lower-case with every value. */
    record Received(
        String method, String path, String query, Map<String, List<String>> headers, String body) {}

    private final JsonNode answer;
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpServer server;
    private boolean stopped;

    ScriptedBackend(JsonNode answer) {
      this.answer = answer;
      try {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      server.createContext("/", this::handle);
      server.setExecutor(threads);
      server.start();
    }

    String url() {
      return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/conversations";
    }

    List<Received> received() {
      return List.copyOf(received);
    }

    void stop() {
      if (!stopped) {
        server.stop(0);
        stopped = true;
      }
    }

    @Override
    public void close() {
      stop();
      threads.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
      try (exchange) {
        Map<String, List<String>> headers = new HashMap<>();
        exchange
            .getRequestHeaders()
            .forEach((name, values) ->
                headers
                    .computeIfAbsent(name.toLowerCase(Locale.ROOT), lower -> new ArrayList<>())
                    .addAll(values));
        received.add(
            new Received(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getRawPath(),
                exchange.getRequestURI().getRawQuery(),
                headers,
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        if (is(answer, "hangs")) {
          Thread.sleep(Duration.ofMinutes(5));
          return;
        }
        int status = 500;
        String body = "";
        if (answer.isObject()) {
          status = answer.path("status").asInt();
          JsonNode scripted = answer.path("body");
          body =
              scripted.isMissingNode()
                  ? ""
                  : scripted.isString() ? scripted.asString() : JSON.writeValueAsString(scripted);
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.getResponseHeaders().add("Connection", "close");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
      } catch (InterruptedException over) {
        // The case is over: the pod gave up on this answer long ago.
        Thread.currentThread().interrupt();
      }
    }
  }
}
