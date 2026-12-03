package com.reportix.aisolate.airlock.domain.chat.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The pod's client of the backend's key endpoint, and its cache. */
class AuditKeysTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @TempDir Path dir;

  private final AtomicReference<Instant> now =
      new AtomicReference<>(Instant.parse("2026-12-03T10:00:00Z"));
  private final InstantSource clock = now::get;
  private AuditBackendStub backend;
  private Path token;

  @BeforeEach
  void startTheBackend() throws Exception {
    backend = AuditBackendStub.start();
    token = dir.resolve("token");
    Files.writeString(token, "the-ingest-token\n");
  }

  @AfterEach
  void stopTheBackend() {
    backend.close();
  }

  @Test
  void givenAnIngestUrl_whenTheKeysUrlIsDerived_thenItsLastSegmentIsKeys() {
    // Arrange
    URI ingest = URI.create("http://backend.ns.svc:8085/v1/audit/events");

    // Act
    URI keys = AuditKeys.keysUrlOf(ingest);

    // Assert
    assertThat(keys).isEqualTo(URI.create("http://backend.ns.svc:8085/v1/audit/keys"));
  }

  /**
   * {@code conformance/cases/audit/keys.json}: the request each runtime sends, and what it makes of
   * each answer. The runner's own server stands in for the backend's ingest port.
   */
  static Stream<Arguments> sharedCases() {
    return StreamSupport.stream(KEYS.path("cases").spliterator(), false)
        .map(c -> arguments(named(c.path("id").asString(), c)));
  }

  /** One request as the runner's server received it. */
  private record Received(String method, String path, Headers headers, String body) {}

  @ParameterizedTest(name = "{0}")
  @MethodSource("sharedCases")
  void givenTheBackendsAnswer_whenAKeyIsAsked_thenTheRequestAndTheOutcomeAreTheSharedCases(
      JsonNode testCase) throws Exception {
    // Arrange
    Files.writeString(token, KEYS.path("token_file").asString());
    ObjectNode asker = (ObjectNode) KEYS.path("asker").deepCopy();
    if (testCase.has("asker")) asker.setAll((ObjectNode) testCase.path("asker"));
    List<Received> received = new CopyOnWriteArrayList<>();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          String body =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          received.add(
              new Received(
                  exchange.getRequestMethod(),
                  exchange.getRequestURI().getRawPath(),
                  exchange.getRequestHeaders(),
                  body));
          if (testCase.path("status").isNull()) {
            // Closed without a status line: no answer at all
            exchange.close();
            return;
          }
          byte[] answer = testCase.path("body").asString().getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(
              testCase.path("status").asInt(), answer.length == 0 ? -1 : answer.length);
          if (answer.length > 0) exchange.getResponseBody().write(answer);
          exchange.close();
        });
    server.start();
    URI ingest =
        URI.create(
            "http://127.0.0.1:"
                + server.getAddress().getPort()
                + KEYS.path("ingest_path").asString());
    AuditKeys keys = new AuditKeys(AuditKeys.keysUrlOf(ingest), token, clock);

    // Act
    SealingKey[] key = new SealingKey[1];
    Throwable thrown;
    try {
      thrown =
          catchThrowable(() ->
              key[0] =
                  keys.keyOf(
                      asker.path("space").asString(),
                      asker.path("airlock").asString(),
                      asker.path("version").asString(),
                      asker.path("subject").asString()));
    } finally {
      server.stop(0);
    }

    // Assert
    JsonNode expect = testCase.path("expect");
    if (expect.path("asked").asBoolean(true)) {
      JsonNode request = KEYS.path("request");
      assertThat(received).hasSize(1);
      Received sent = received.getFirst();
      assertThat(sent.method()).isEqualTo(request.path("method").asString());
      assertThat(sent.path()).isEqualTo(request.path("path").asString());
      request
          .path("headers")
          .properties()
          .forEach(header ->
              assertThat(sent.headers().get(header.getKey()))
                  .as(header.getKey())
                  .containsExactly(header.getValue().asString()));
      assertThat(sent.body()).isEqualTo(request.path("body").asString());
    } else {
      assertThat(received).isEmpty();
    }
    if (expect.has("key")) {
      assertThat(thrown).isNull();
      assertThat(key[0].keyId()).isEqualTo(expect.path("key").path("key_id").asString());
      assertThat(key[0].publicKey().getEncoded())
          .isEqualTo(Base64.getDecoder().decode(expect.path("key").path("public_key").asString()));
    } else if (expect.has("unavailable")) {
      assertThat(thrown)
          .isInstanceOf(AuditKeyUnavailableException.class)
          .hasMessage(expect.path("unavailable").asString())
          .hasNoCause();
    } else {
      assertThat(thrown)
          .isInstanceOf(AuditKeyUnavailableException.class)
          .hasMessageStartingWith(expect.path("unavailable_prefix").asString())
          .hasNoCause();
    }
  }

  @Test
  void givenAKeyInTheCache_whenAskedAgainWithinTheHour_thenTheBackendIsNotAsked() {
    // Arrange
    AuditKeys keys = keys();
    SealingKey first = keys.keyOf("acme", "hr", "v1", "8f2c-eric");

    // Act
    SealingKey again = keys.keyOf("acme", "hr", "v1", "8f2c-eric");
    now.set(now.get().plus(AuditKeys.KEPT));
    SealingKey anHourLater = keys.keyOf("acme", "hr", "v1", "8f2c-eric");

    // Assert
    assertThat(again).isEqualTo(first);
    assertThat(anHourLater).isEqualTo(first);
    assertThat(backend.keyRequests()).hasSize(2);
  }

  @Test
  void givenMoreThanTenThousandPersons_whenAsked_thenTheLeastRecentlyUsedIsForgotten() {
    // Arrange: one key for all, so only the count of requests tells what was cached
    AuditKeys keys = keys();
    IntStream.rangeClosed(0, AuditKeys.MAX_ENTRIES)
        .forEach(person -> keys.keyOf("acme", "hr", "v1", "person-" + person));
    int asked = backend.keyRequests().size();

    // Act: the second first, since asking the first again forgets the next least recent
    keys.keyOf("acme", "hr", "v1", "person-1");
    keys.keyOf("acme", "hr", "v1", "person-0");

    // Assert
    assertThat(asked).isEqualTo(AuditKeys.MAX_ENTRIES + 1);
    assertThat(backend.keyRequests()).hasSize(asked + 1);
    assertThat(backend.keyRequests().getLast().body().path("subject").asString())
        .isEqualTo("person-0");
  }

  /**
   * Whether a failure is kept, which the shared cases do not tell: a status, a 200 that is no key,
   * and no answer at all, from a port nothing listens on, which keys.json cannot serve.
   */
  static Stream<Arguments> answersThatAreNoUsableKey() {
    return Stream.of(
        arguments(
            named("503", (Consumer<AuditKeysTest>) test -> test.backend.answerKeys(503, "")),
            "the backend answered 503"),
        arguments(
            named(
                "a 200 that is no JSON",
                (Consumer<AuditKeysTest>) test -> test.backend.answerKeys(200, "<html>ok</html>")),
            "the backend answered 200 with no usable key"),
        arguments(
            named("a closed port", (Consumer<AuditKeysTest>) test -> test.backend.pause()),
            "the backend could not be asked: ConnectException"),
        arguments(
            named(
                "no token file",
                (Consumer<AuditKeysTest>)
                    test -> {
                      try {
                        Files.delete(test.token);
                      } catch (IOException e) {
                        throw new UncheckedIOException(e);
                      }
                    }),
            "the backend could not be asked: NoSuchFileException"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answersThatAreNoUsableKey")
  void givenAnAnswerThatIsNoUsableKey_whenAsked_thenUnavailableAndNotCached(
      Consumer<AuditKeysTest> failing, String refusal) throws IOException {
    // Arrange
    AuditKeys keys = keys();
    failing.accept(this);

    // Act
    Throwable thrown = catchThrowable(() -> keys.keyOf("acme", "hr", "v1", "8f2c-eric"));
    int asked = backend.keyRequests().size();
    recover();
    Files.writeString(token, "the-ingest-token\n");
    SealingKey key = keys.keyOf("acme", "hr", "v1", "8f2c-eric");

    // Assert: the status or the failure's type alone, nothing chained to it; the failure was not
    // kept, the next request asked the backend again
    assertThat(thrown)
        .isInstanceOf(AuditKeyUnavailableException.class)
        .hasMessage(refusal)
        .hasNoCause();
    assertThat(key.keyId()).isEqualTo(AuditBackendStub.KEY_ID);
    assertThat(backend.keyRequests()).hasSize(asked + 1);
    assertThat(backend.keyRequests().getLast().body().path("subject").asString())
        .isEqualTo("8f2c-eric");
  }

  @Test
  void givenTheTokenFileReplaced_whenAsked_thenTheNewTokenIsSent() throws Exception {
    // Arrange: two persons, so the second is asked of the backend too
    AuditKeys keys = keys();
    keys.keyOf("acme", "hr", "v1", "8f2c-eric");

    // Act
    Files.writeString(token, "the-renewed-token\n");
    keys.keyOf("acme", "hr", "v1", "0b1d-nora");

    // Assert
    assertThat(backend.keyRequests())
        .extracting(AuditBackendStub.KeyRequest::authorization)
        .containsExactly("Bearer the-ingest-token", "Bearer the-renewed-token");
  }

  static Stream<Arguments> answersThatRepeatTheSubject() {
    String subject = "8f2c-eric@example.com";
    return Stream.of(
        failure("a 400 quoting it", stub -> stub.answerKeys(400, "no key for " + subject)),
        failure("a 200 that is it, no JSON", stub -> stub.answerKeys(200, subject)),
        failure(
            "a 200 naming it as the key id",
            stub ->
                stub.answerKeys(
                    200, AuditBackendStub.keyAnswer(subject, publicKey(), "RSA-OAEP-256"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answersThatRepeatTheSubject")
  void givenAnUnavailableKey_whenRefused_thenTheMessageHoldsNoSubject(
      Consumer<AuditBackendStub> failing) {
    // Arrange: the backend's answer says who was asked for, as an error page might
    AuditKeys keys = keys();
    failing.accept(backend);

    // Act
    Throwable thrown =
        catchThrowable(() -> keys.keyOf("acme", "hr", "v1", "8f2c-eric@example.com"));

    // Assert: neither the message nor anything it carries, as a log line would print it
    assertThat(thrown).isInstanceOf(AuditKeyUnavailableException.class);
    StringWriter printed = new StringWriter();
    thrown.printStackTrace(new PrintWriter(printed));
    assertThat(printed.toString()).doesNotContain("8f2c-eric");
  }

  private AuditKeys keys() {
    return new AuditKeys(backend.keysUrl(), token, clock);
  }

  /** Answers the key again, listening again if it stopped. */
  private void recover() {
    backend.resume();
    backend.answerKeys(
        200, AuditBackendStub.keyAnswer(AuditBackendStub.KEY_ID, publicKey(), "RSA-OAEP-256"));
  }

  private static byte[] publicKey() {
    return AuditBackendStub.publicKey();
  }

  private static Arguments failure(String name, Consumer<AuditBackendStub> failing) {
    return arguments(named(name, failing));
  }

  private static final JsonNode KEYS = shared();

  private static JsonNode shared() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "audit", "keys.json").toFile());
  }
}
