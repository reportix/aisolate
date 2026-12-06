package com.reportix.aisolate.airlock.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.airlock.infrastructure.conversation.BackendConversations;
import com.reportix.aisolate.airlock.infrastructure.conversation.ConversationsFactory;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import com.reportix.aisolate.sdk.Conversation;
import com.reportix.aisolate.sdk.PastQuestion;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/conversations/pod.json}: where a pod keeps a person's conversation (C6),
 * the calls it makes to the backend (C2, C4) against a stub scripted by the case, what a handler is
 * handed, what is counted and what is logged (C7). Shared with the Python airlock.
 */
@ExtendWith(OutputCaptureExtension.class)
class ConversationsPodConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode POD = read();
  private static final String OPEN = "/v1/conversations/open";
  private static final String EXCHANGES = "/v1/conversations/exchanges";

  /** The runner's waits, the file's: short, so that the cases that wait stay fast. */
  private static final BackendConversations.Waits WAITS =
      new BackendConversations.Waits(
          millis("connect_ms"),
          millis("open_ms"),
          millis("append_ms"),
          stream(POD.path("waits").path("pauses_ms"))
              .map(pause -> Duration.ofMillis(pause.asLong()))
              .toList(),
          BackendConversations.Waits.DEFAULT.history());

  /** Every address the process's proxy selector was asked about. */
  private static final List<URI> ASKED = new CopyOnWriteArrayList<>();

  /**
   * A process-wide proxy, as one set for the model's egress would be: the pod must not use it, so
   * it records what it is asked and sends nothing anywhere.
   */
  private static final ProxySelector RECORDING =
      new ProxySelector() {
        @Override
        public List<Proxy> select(URI uri) {
          ASKED.add(uri);
          return List.of(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
      };

  @TempDir Path dir;

  private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

  /** Where the pod keeps conversations: its backend client, its own memory and the choice. */
  private final Logger logger =
      (Logger) LoggerFactory.getLogger(ConversationsFactory.class.getPackageName());

  private Path tokenFile;
  private ProxySelector proxies;

  @BeforeEach
  void listen() throws IOException {
    tokenFile = Files.writeString(dir.resolve("token"), POD.path("ingest_token_file").asString());
    ASKED.clear();
    proxies = ProxySelector.getDefault();
    ProxySelector.setDefault(RECORDING);
    logged.list.clear();
    logged.start();
    logger.addAppender(logged);
  }

  @AfterEach
  void stopListening() {
    ProxySelector.setDefault(proxies);
    logger.detachAppender(logged);
    logged.stop();
  }

  static Stream<Arguments> cases() {
    return stream(POD.path("cases")).map(c -> arguments(named(c.path("id").asString(), c)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenWhatTheBackendAnswers_whenAConversationIsOpenedAndRecorded_thenTheCallsViewCountsAndLog(
      JsonNode c, CapturedOutput output) throws IOException {
    // Arrange
    JsonNode expect = c.path("expect");
    MeterRegistry meters = new SimpleMeterRegistry();
    try (ScriptedBackend backend = new ScriptedBackend(c.path("open"), c.path("append"))) {
      if (is(c.path("open"), "unreachable")) {
        backend.stop();
      }
      ConversationsFactory pod =
          new ConversationsFactory(
              c.path("backend").asBoolean() ? backend.url() : "",
              tokenFile.toString(),
              meters,
              WAITS);

      // Act
      long opening = System.nanoTime();
      OpenConversation conversation =
          pod.openFor(
              airlock(c.path("keep").asBoolean()),
              jwt(POD.path("subject").asString()),
              text(c.path("requested")));
      Duration opened = Duration.ofNanos(System.nanoTime() - opening);
      Conversation view = conversation.view();
      if (is(c.path("append"), "unreachable")) {
        backend.stop();
      }
      long recording = System.nanoTime();
      if (!c.path("record").isNull()) {
        record(conversation, c.path("record"));
      }
      Duration recorded = Duration.ofNanos(System.nanoTime() - recording);
      Conversation viewAfter = conversation.view();

      // Assert: what reached the backend, in order: the open, then each attempt of the append
      List<JsonNode> requests = new ArrayList<>();
      if (!expect.path("open_request").isNull()) {
        requests.add(expect.path("open_request"));
      }
      stream(expect.path("append_requests")).forEach(requests::add);
      assertThat(backend.received()).hasSameSizeAs(requests);
      for (int i = 0; i < requests.size(); i++) {
        assertRequest(backend.received().get(i), requests.get(i));
      }
      assertView(view, expect.path("view"));
      // The view is what the open answered: the exchange's own record is not in it.
      assertView(viewAfter, expect.path("view"));
      assertThat(risen(meters))
          .containsExactlyInAnyOrderElementsOf(risenBy(expect.path("metrics")));
      assertLog(expect.path("log"));
      if (expect.has("within_ms")) {
        assertThat(opened).isLessThan(Duration.ofMillis(expect.path("within_ms").asLong()));
      }
      if (expect.has("append_attempts")) {
        // Nothing listens, so the attempts show in the pauses between them alone.
        Duration paused =
            WAITS.pauses().subList(0, expect.path("append_attempts").asInt() - 1).stream()
                .reduce(Duration.ZERO, Duration::plus);
        assertThat(recorded).isGreaterThanOrEqualTo(paused);
      }
      assertThat(output.getAll()).doesNotContain(secretsOf(c));
      assertThat(ASKED).as("a proxy was consulted").isEmpty();
    }
  }

  @Test
  void givenAPodWithoutTheUrl_whenTheStepsRun_thenItsOwnMemoryKeepsEachConversationApart(
      CapturedOutput output) throws IOException {
    // Arrange
    JsonNode inProcess = POD.path("in_process");
    MeterRegistry meters = new SimpleMeterRegistry();
    try (ScriptedBackend backend = new ScriptedBackend(null, null)) {
      ConversationsFactory pod = new ConversationsFactory("", tokenFile.toString(), meters, WAITS);
      OpenConversation last = null;
      Map<String, OpenConversation> named = new HashMap<>();

      // Act / Assert: each open sees what the steps before it recorded in its conversation alone,
      // and a view stays what it was when its conversation was opened
      for (JsonNode step : inProcess.path("steps")) {
        if (step.has("open")) {
          last =
              pod.openFor(
                  airlock(true),
                  jwt(step.path("open").path("subject").asString()),
                  text(step.path("open").path("requested")));
          if (step.has("as")) {
            named.put(step.path("as").asString(), last);
          }
          assertView(last.view(), step.path("expect_view"));
        } else if (step.has("view")) {
          assertView(named.get(step.path("view").asString()).view(), step.path("expect_view"));
        } else {
          record(last, step.path("record"));
        }
      }
      assertThat(backend.received()).hasSize(inProcess.path("expect_requests").asInt());
      assertThat(risen(meters))
          .containsExactlyInAnyOrderElementsOf(risenBy(inProcess.path("expect_metrics")));
      assertThat(logged.list).isEmpty();
      assertThat(output.getAll()).doesNotContain(POD.path("user_token").asString());
      assertThat(ASKED).as("a proxy was consulted").isEmpty();
    }
  }

  @Test
  void givenAUrlWithoutTheIngestTokenFile_whenThePodStarts_thenItRefusesNamingBoth() {
    // Act / Assert: the ingest token is what the backend's two calls are authorised by
    assertThatThrownBy(() ->
            new ConversationsFactory(
                "http://backend.aisolate.svc:8085/v1/conversations",
                "",
                new SimpleMeterRegistry(),
                WAITS))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AISOLATE_CONVERSATIONS_URL")
        .hasMessageContaining("AISOLATE_AUDIT_TOKEN_FILE");
  }

  private void assertRequest(ScriptedBackend.Received received, JsonNode expected) {
    assertThat(received.method()).isEqualTo("POST");
    assertThat(received.path()).isEqualTo(expected.path("path").asString());
    assertThat(JSON.readTree(received.body())).isEqualTo(expected.path("body"));
    if (received.path().equals(OPEN)) {
      // Each listed header once, with that value: a second bearer or person's token is no C2.
      assertThat(received.headers()).containsKeys("authorization", "aisolate-user-token");
      expected
          .path("headers")
          .properties()
          .forEach(header ->
              assertThat(received.headers().get(header.getKey()))
                  .as(header.getKey())
                  .containsExactly(header.getValue().asString()));
      assertThat(received.headers().get("authorization")).hasSize(1);
      assertThat(received.headers().get("aisolate-user-token")).hasSize(1);
    } else {
      // The person's token goes to the open alone.
      assertThat(received.headers().get("authorization"))
          .containsExactly("Bearer " + POD.path("ingest_token").asString());
      assertThat(received.headers().get("content-type")).containsExactly("application/json");
      assertThat(received.headers()).doesNotContainKey("aisolate-user-token");
      // Compared as JSON, an escape and the character it stands for are one: the text tells them
      // apart. The backend's bound on the body holds only if each is written as itself.
      String lowerCase = received.body().toLowerCase(Locale.ROOT);
      beyondAscii(expected.path("body"))
          .forEach(character -> {
            assertThat(received.body()).contains(character);
            escapes(character)
                .forEach(escape -> assertThat(lowerCase).as(character).doesNotContain(escape));
          });
    }
  }

  /**
   * The JSON escapes a character could be written as, in lower case: a backslash, a {@code u} and
   * four hex digits for each of its UTF-16 units, so both halves of a pair for a character beyond
   * U+FFFF.
   */
  private static Stream<String> escapes(String character) {
    return character.chars().mapToObj(unit -> String.format(Locale.ROOT, "\\u%04x", unit));
  }

  /** Every character beyond ASCII in the strings of a JSON value, each once. */
  private static Stream<String> beyondAscii(JsonNode json) {
    Stream<String> own =
        json.isString()
            ? json.asString().codePoints().filter(c -> c > 0x7F).mapToObj(Character::toString)
            : Stream.empty();
    return Stream.concat(own, json.values().stream().flatMap(value -> beyondAscii(value)))
        .distinct();
  }

  private static void assertView(Conversation view, JsonNode expected) {
    assertThat(view.id()).isEqualTo(expected.path("id").asString());
    assertThat(view.questions())
        .containsExactlyElementsOf(
            stream(expected.path("questions"))
                .map(question ->
                    new PastQuestion(
                        question.path("text").asString(),
                        Instant.parse(question.path("at").asString())))
                .toList());
  }

  /** C7's lines in order; {@code <class>} stands for an exception's class, each runtime's own. */
  private void assertLog(JsonNode expected) {
    List<ILoggingEvent> events = List.copyOf(logged.list);
    assertThat(events).hasSameSizeAs(expected);
    for (int i = 0; i < events.size(); i++) {
      JsonNode line = expected.get(i);
      String message = line.path("message").asString();
      assertThat(events.get(i).getLevel().toString()).isEqualTo(line.path("level").asString());
      if (message.endsWith("<class>")) {
        String prefix = message.substring(0, message.length() - "<class>".length());
        assertThat(events.get(i).getFormattedMessage())
            .startsWith(prefix)
            .matches(Pattern.quote(prefix) + "[A-Za-z_$][A-Za-z0-9_$.]*");
      } else {
        assertThat(events.get(i).getFormattedMessage()).isEqualTo(message);
      }
    }
  }

  /** One increment of a series: its name and labels. */
  record Risen(String name, Map<String, String> labels, double count) {}

  private static List<Risen> risen(MeterRegistry meters) {
    return meters.getMeters().stream()
        .filter(meter -> meter.getId().getName().startsWith("aisolate.conversation."))
        .filter(meter -> meter instanceof Counter counter && counter.count() > 0)
        .map(meter ->
            new Risen(
                meter.getId().getName(),
                meter.getId().getTags().stream()
                    .collect(Collectors.toMap(Tag::getKey, Tag::getValue)),
                ((Counter) meter).count()))
        .toList();
  }

  /** Each series the case lists, risen by one. */
  private static List<Risen> risenBy(JsonNode metrics) {
    return stream(metrics)
        .map(metric -> {
          Map<String, String> labels = new HashMap<>();
          metric
              .path("labels")
              .properties()
              .forEach(l -> labels.put(l.getKey(), l.getValue().asString()));
          return new Risen(metric.path("name").asString(), labels, 1.0);
        })
        .toList();
  }

  /** What no line may carry: both tokens, the ticket, the id, every question and the answer. */
  private static String[] secretsOf(JsonNode c) {
    List<String> secrets = new ArrayList<>();
    secrets.add(POD.path("user_token").asString());
    secrets.add(POD.path("ingest_token").asString());
    if (c.path("requested").isString()) {
      secrets.add(c.path("requested").asString());
    }
    if (c.path("record").isObject()) {
      secrets.add(c.path("record").path("question").asString());
      if (c.path("record").path("answer").isString()) {
        secrets.add(c.path("record").path("answer").asString());
      }
    }
    JsonNode body = c.path("open").path("body");
    if (body.path("ticket").isString() && !body.path("ticket").asString().isBlank()) {
      secrets.add(body.path("ticket").asString());
    }
    for (JsonNode question : body.path("questions")) {
      if (question.path("text").isString()) {
        secrets.add(question.path("text").asString());
      }
    }
    return secrets.toArray(String[]::new);
  }

  private static void record(OpenConversation conversation, JsonNode record) {
    conversation.record(
        Instant.parse(record.path("at").asString()),
        text(record.path("trace_id")),
        record.path("question").asString(),
        text(record.path("answer")));
  }

  private static AirlockDefinition airlock(boolean keep) {
    JsonNode airlock = POD.path("airlock");
    return new AirlockDefinition(
        airlock.path("id").asString(),
        airlock.path("version").asString(),
        "",
        "conformance",
        airlock.path("space").asString(),
        "HR contracts",
        null,
        "ollama",
        List.of(),
        List.of(),
        List.of(),
        "You answer questions about contracts.",
        TestAirlocks.NO_HANDLERS,
        keep,
        null,
        null);
  }

  private static Jwt jwt(String subject) {
    return Jwt.withTokenValue(POD.path("user_token").asString())
        .header("alg", "RS256")
        .subject(subject)
        .build();
  }

  private static String text(JsonNode node) {
    return node.isString() ? node.asString() : null;
  }

  private static boolean is(JsonNode node, String word) {
    return node.isString() && node.asString().equals(word);
  }

  private static Duration millis(String wait) {
    return Duration.ofMillis(POD.path("waits").path(wait).asLong());
  }

  private static Stream<JsonNode> stream(JsonNode array) {
    return StreamSupport.stream(array.spliterator(), false);
  }

  private static JsonNode read() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "conversations", "pod.json").toFile());
  }

  /**
   * The backend's two calls as a case scripts them. The open is answered {@code {status, body}} (a
   * string body as its text, any other as its JSON), with the case's {@code headers} if any, or
   * never ({@code "hangs"}); the append's attempts by the list's statuses in order, or never. What
   * a case does not script is answered 500. Each answer closes its connection, so a stopped stub is
   * never reached through one kept open. Every request is kept, in order.
   */
  private static final class ScriptedBackend implements AutoCloseable {

    /** One request: header names lower-case, every value of each, in order. */
    record Received(String method, String path, Map<String, List<String>> headers, String body) {}

    private final JsonNode open;
    private final JsonNode append;
    private final AtomicInteger appends = new AtomicInteger();
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpServer server;
    private boolean stopped;

    ScriptedBackend(JsonNode open, JsonNode append) {
      this.open = open;
      this.append = append;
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
        String path = exchange.getRequestURI().getRawPath();
        received.add(
            new Received(
                exchange.getRequestMethod(),
                path,
                headers,
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        JsonNode answer =
            switch (path) {
              case OPEN -> open;
              case EXCHANGES -> append == null ? null : append.get(appends.getAndIncrement());
              default -> null;
            };
        if (answer != null && is(answer, "hangs")) {
          Thread.sleep(Duration.ofMinutes(5));
          return;
        }
        int status = 500;
        String body = "";
        if (answer != null && answer.isNumber()) {
          status = answer.asInt();
          body = status / 100 == 2 ? "{\"position\":1}" : "{\"status\":" + status + "}";
        } else if (answer != null && answer.isObject()) {
          status = answer.path("status").asInt();
          JsonNode scripted = answer.path("body");
          body = scripted.isString() ? scripted.asString() : JSON.writeValueAsString(scripted);
          answer
              .path("headers")
              .properties()
              .forEach(header ->
                  exchange.getResponseHeaders().add(header.getKey(), header.getValue().asString()));
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.getResponseHeaders().add("Connection", "close");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
      } catch (InterruptedException stopped) {
        // The case is over: the pod gave up on this answer long ago.
        Thread.currentThread().interrupt();
      }
    }
  }
}
