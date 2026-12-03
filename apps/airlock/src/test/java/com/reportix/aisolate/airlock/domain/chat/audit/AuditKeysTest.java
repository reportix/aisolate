package com.reportix.aisolate.airlock.domain.chat.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.support.AuditBackendStub;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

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

  @Test
  void givenAPerson_whenTheirKeyIsAsked_thenTheBackendIsAskedWithTheTokenAndTheFourNames() {
    // Arrange
    AuditKeys keys = keys();

    // Act
    SealingKey key = keys.keyOf("acme", "hr", "v1", "8f2c-eric");

    // Assert: the version's ingest token, stripped as the sink sends it
    assertThat(backend.keyRequests()).hasSize(1);
    AuditBackendStub.KeyRequest request = backend.keyRequests().getFirst();
    assertThat(request.authorization()).isEqualTo("Bearer the-ingest-token");
    assertThat(request.contentType()).isEqualTo("application/json");
    assertThat(request.body())
        .isEqualTo(
            JSON.valueToTree(
                Map.of("space", "acme", "airlock", "hr", "version", "v1", "subject", "8f2c-eric")));
    assertThat(key.keyId()).isEqualTo(AuditBackendStub.KEY_ID);
    assertThat(key.publicKey().getEncoded()).isEqualTo(AuditBackendStub.publicKey());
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

  static Stream<Arguments> answersThatAreNoUsableKey() throws Exception {
    KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
    rsa.initialize(2048);
    byte[] rsa2048 = rsa.generateKeyPair().getPublic().getEncoded();
    String rsaOaep = AuditBackendStub.keyAnswer(AuditBackendStub.KEY_ID, publicKey(), "RSA-OAEP");
    String smallKey = AuditBackendStub.keyAnswer(AuditBackendStub.KEY_ID, rsa2048, "RSA-OAEP-256");
    String shortId = AuditBackendStub.keyAnswer("pk_1", publicKey(), "RSA-OAEP-256");
    String withoutPublicKey =
        JSON.writeValueAsString(
            Map.of("key_id", AuditBackendStub.KEY_ID, "algorithm", "RSA-OAEP-256"));
    String withoutKeyId =
        JSON.writeValueAsString(
            Map.of(
                "public_key",
                Base64.getEncoder().encodeToString(publicKey()),
                "algorithm",
                "RSA-OAEP-256"));
    return Stream.of(
        failure("403", stub -> stub.answerKeys(403, "")),
        failure("429", stub -> stub.answerKeys(429, "")),
        failure("503", stub -> stub.answerKeys(503, "")),
        failure("500", stub -> stub.answerKeys(500, "")),
        failure("a 200 that is no JSON", stub -> stub.answerKeys(200, "<html>ok</html>")),
        failure("a 200 naming RSA-OAEP", stub -> stub.answerKeys(200, rsaOaep)),
        failure("a 200 holding an RSA-2048 key", stub -> stub.answerKeys(200, smallKey)),
        failure("a 200 with the key id pk_1", stub -> stub.answerKeys(200, shortId)),
        failure("a 200 without public_key", stub -> stub.answerKeys(200, withoutPublicKey)),
        failure("a 200 without key_id", stub -> stub.answerKeys(200, withoutKeyId)),
        failure("a closed port", AuditBackendStub::pause));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answersThatAreNoUsableKey")
  void givenAnAnswerThatIsNoUsableKey_whenAsked_thenUnavailableAndNotCached(
      Consumer<AuditBackendStub> failing) {
    // Arrange
    AuditKeys keys = keys();
    failing.accept(backend);

    // Act
    Throwable thrown = catchThrowable(() -> keys.keyOf("acme", "hr", "v1", "8f2c-eric"));
    int asked = backend.keyRequests().size();
    recover();
    SealingKey key = keys.keyOf("acme", "hr", "v1", "8f2c-eric");

    // Assert: the failure was not kept, the next request asked the backend again
    assertThat(thrown).isInstanceOf(AuditKeyUnavailableException.class);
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
}
