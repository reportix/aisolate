package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.personkey.PersonKey;
import com.reportix.aisolate.backend.domain.personkey.PersonKeyDirectory;
import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import com.reportix.aisolate.backend.infrastructure.keys.KeyService;
import com.reportix.aisolate.backend.infrastructure.keys.KeyServiceUnavailableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeySubject;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.identity.testing.Http;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A person's audit key for an airlock pod: asked on the ingest port alone, with the ingest token of
 * the version that asks; made the first time and the same ever after; and made for no caller the
 * token does not admit, nor past the airlock's limit of new keys.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=aisolate_audit_keys")
// A database of its own: the keys made here must not meet the rows other classes count.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@ExtendWith(OutputCaptureExtension.class)
class AuditKeyIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** How long the test of several pods waits for one of them before it fails. */
  private static final long PATIENCE_SECONDS = 60;

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;
  @Autowired ConfigurableApplicationContext context;
  @Autowired PersonKeyDirectory directory;

  /** The backend's own key service, which a test can keep from making a key. */
  @MockitoSpyBean KeyService keys;

  // A space of its own for each test: the limit counts an airlock's new keys, and the tests share
  // one backend.
  private final String space = "s" + UUID.randomUUID().toString().substring(0, 8);
  private final String airlock = "hr";
  private final String subject = newSubject();

  // The key

  @Test
  void givenAPersonWithoutAKey_whenAsked_thenAKeyIsMadeAndAnswered() throws Exception {
    // Arrange: a subject that is not ASCII, which must reach the table as the pod wrote it
    String person = subject + "-zoë";

    // Act
    HttpResponse<String> response = ask(space, airlock, "v1", person);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode answer = JSON.readTree(response.body());
    assertThat(answer.propertyNames()).containsExactly("key_id", "public_key", "algorithm");
    String keyId = answer.path("key_id").asString();
    assertThat(keyId).matches("^pk_[0-9a-f]{16}$");
    assertThat(answer.path("algorithm").asString()).isEqualTo("RSA-OAEP-256");
    byte[] der = Base64.getDecoder().decode(answer.path("public_key").asString());
    RSAPublicKey key =
        (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
    assertThat(key.getModulus().bitLength()).isEqualTo(3072);
    List<Map<String, Object>> rows =
        db.sql("SELECT key_id, purpose, public_key FROM person_keys WHERE subject = ?")
            .param(person)
            .query()
            .listOfRows();
    assertThat(rows).hasSize(1);
    assertThat(rows.getFirst())
        .containsEntry("key_id", keyId)
        .containsEntry("purpose", "audit-text");
    assertThat((byte[]) rows.getFirst().get("public_key")).isEqualTo(der);
  }

  @Test
  void
      givenAPersonWithAMemoryKeyAlone_whenTheirAuditKeyIsAsked_thenAnAuditKeyIsMadeAndNotTheMemoryKey()
          throws Exception {
    // Arrange: a person who opened a conversation before any line of theirs was sealed
    PersonKey memory = directory.getOrCreate(subject, KeyPurpose.MEMORY);

    // Act
    HttpResponse<String> response = ask(space, airlock, "v1", subject);

    // Assert: a key of its own purpose; the memory key stays the backend's, whatever a pod asks
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode answer = JSON.readTree(response.body());
    assertThat(answer.path("key_id").asString()).isNotEqualTo(memory.keyId());
    byte[] der = Base64.getDecoder().decode(answer.path("public_key").asString());
    RSAPublicKey key =
        (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
    assertThat(key.getModulus().bitLength()).isEqualTo(3072);
    assertThat(
            db.sql("SELECT purpose FROM person_keys WHERE subject = ? ORDER BY purpose")
                .param(subject)
                .query(String.class)
                .list())
        .containsExactly("audit-text", "memory");
  }

  @ParameterizedTest
  @CsvSource({
    "the same version, hr, v1",
    "another version of the airlock, hr, v2",
    "another airlock, sales, v1"
  })
  void givenAPersonWithAKey_whenAskedAgain_thenTheSameKey(
      String asker, String askingAirlock, String askingVersion) {
    // Arrange
    JsonNode first = key(ask(space, airlock, "v1", subject));
    clearInvocations(keys);

    // Act
    HttpResponse<String> again = ask(space, askingAirlock, askingVersion, subject);

    // Assert: the stored key, answered without the key service making or opening a key; it is
    // asked only which provider and master key it wraps under now, to tell a key it does not open
    assertThat(key(again)).as(asker).isEqualTo(first);
    assertThat(rowsOf(subject)).isEqualTo(1);
    verify(keys, never()).createKeyPair(anyString(), any());
    verify(keys, never()).createDataKey(anyString(), any());
    verify(keys, never()).unwrap(anyString(), any(), any(), anyString());
  }

  @Test
  void givenEightPodsAskingForOneNewPerson_whenAtOnce_thenAllGetTheSameKey() throws Exception {
    // Arrange: a key service that makes no key before all eight have asked it for one, so each pod
    // has found no key by then and goes on to store its own
    CyclicBarrier pods = new CyclicBarrier(8);
    doAnswer(
            creation -> {
              pods.await(PATIENCE_SECONDS, TimeUnit.SECONDS);
              return creation.callRealMethod();
            })
        .when(keys)
        .createKeyPair(subject, KeyPurpose.AUDIT_TEXT);
    String token = token(space, airlock, "v1");
    String request = request(space, airlock, "v1", subject);

    // Act: a pod that gets no answer fails the test, at the barrier or here; none hangs it
    List<HttpResponse<String>> answers = new ArrayList<>();
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Future<HttpResponse<String>>> asked = new ArrayList<>();
      for (int pod = 0; pod < 8; pod++) {
        asked.add(pool.submit(() -> ask(token, request)));
      }
      for (Future<HttpResponse<String>> answer : asked) {
        answers.add(answer.get(2 * PATIENCE_SECONDS, TimeUnit.SECONDS));
      }
    } finally {
      pool.shutdownNow();
    }

    // Assert
    assertThat(answers).hasSize(8);
    assertThat(answers.stream().map(AuditKeyIntegrationTest::key).distinct()).hasSize(1);
    assertThat(rowsOf(subject)).isEqualTo(1);
  }

  // Who is refused

  @Test
  void givenNoToken_whenAsked_then401() {
    // Arrange
    String request = request(space, airlock, "v1", subject);

    // Act
    HttpResponse<String> response = ask(null, request);

    // Assert
    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(rowsOf(subject)).isZero();
  }

  /** Each gives the token sent for a key of airlock hr, version v1, of the space under test. */
  static Stream<Arguments> tokensNotThatVersions() {
    return Stream.of(
        notThatVersions("another version's ingest token", s -> token(s, "hr", "v2")),
        notThatVersions("another airlock's ingest token", s -> token(s, "sales", "v1")),
        notThatVersions(
            "the version's code token",
            s -> AuditIngestToken.ofCode(BackendTestConfig.INGEST_KEY, s, "hr", "v1")),
        notThatVersions("another space's ingest token", s -> token("other", "hr", "v1")),
        notThatVersions(
            "another install's ingest token",
            s -> AuditIngestToken.of("other-key", s, "hr", "v1")));
  }

  private static Arguments notThatVersions(String name, UnaryOperator<String> token) {
    return arguments(named(name, token));
  }

  @ParameterizedTest
  @MethodSource("tokensNotThatVersions")
  void givenATokenThatIsNotThatVersions_whenAsked_then403(UnaryOperator<String> token) {
    // Arrange
    String presented = token.apply(space);
    String request = request(space, airlock, "v1", subject);

    // Act
    HttpResponse<String> response = ask(presented, request);

    // Assert
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(response.body().contains(presented)).as("the token in the answer").isFalse();
    assertThat(response.body()).doesNotContain(subject);
    assertThat(rowsOf(subject)).isZero();
  }

  @ParameterizedTest
  @MethodSource("tokensNotThatVersions")
  void givenATokenThatIsNotThatVersions_whenAskedForAPersonWithAKey_then403AndNoKey(
      UnaryOperator<String> token) {
    // Arrange: the key is there to be found, by a caller that is admitted
    JsonNode stored = key(ask(space, airlock, "v1", subject));
    String request = request(space, airlock, "v1", subject);

    // Act
    HttpResponse<String> response = ask(token.apply(space), request);

    // Assert: refused before anything is looked up
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(response.body())
        .doesNotContain(stored.path("key_id").asString(), stored.path("public_key").asString());
  }

  @ParameterizedTest
  @CsvSource({"code, SPACE/hr, v1", "code/SPACE, hr, v1", "code, SPACE, hr/v1"})
  void givenTheVersionsCodeToken_whenAskedUnderNamesThatSpellWhatItSigns_then403(
      String asSpace, String asAirlock, String asVersion) {
    // Arrange: the code token signs code/<space>/<airlock>/<version>, and so would the ingest
    // token of these three names, joined by slashes as well. No version has a name with a slash:
    // the token is no version's ingest token
    String codeToken = AuditIngestToken.ofCode(BackendTestConfig.INGEST_KEY, space, "hr", "v1");
    String request =
        request(
            asSpace.replace("SPACE", space), asAirlock.replace("SPACE", space), asVersion, subject);

    // Act
    HttpResponse<String> response = ask(codeToken, request);

    // Assert
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(rowsOf(subject)).isZero();
  }

  /**
   * Each gives, from the fields of a request the backend takes, the body sent in their place, with
   * what the refusal names.
   */
  static Stream<Arguments> bodiesThatAreNoRequest() {
    Stream<Arguments> wholeBodies =
        Stream.of(
            noRequest("not JSON", fields -> "not json", "not a JSON object"),
            noRequest("empty", fields -> "", "not a JSON object"),
            noRequest("an array", fields -> "[" + json(fields) + "]", "not a JSON object"),
            noRequest(
                "of 5 KiB", fields -> json(with(fields, "more", "x".repeat(5 * 1024))), "4 KiB"),
            // counted in bytes: this one has fewer than 4,096 characters
            noRequest(
                "of 5 KiB in fewer characters",
                fields -> json(with(fields, "more", "€".repeat(5 * 1024 / 3))),
                "4 KiB"));
    Stream<Arguments> fieldByField =
        Stream.of("space", "airlock", "version", "subject")
            .flatMap(field ->
                Stream.of(
                    noRequest("without " + field, fields -> json(with(fields, field, null)), field),
                    noRequest(
                        "with a blank " + field, fields -> json(with(fields, field, "  ")), field),
                    noRequest(
                        "with a number as " + field,
                        fields -> json(with(fields, field, 7)),
                        field)));
    return Stream.concat(wholeBodies, fieldByField);
  }

  private static Arguments noRequest(
      String name, Function<Map<String, Object>, String> body, String named) {
    return arguments(named(name, body), named);
  }

  /** The fields with one of them changed, or left out when the value is null. */
  private static Map<String, Object> with(Map<String, Object> fields, String field, Object value) {
    Map<String, Object> changed = new LinkedHashMap<>(fields);
    if (value == null) {
      changed.remove(field);
    } else {
      changed.put(field, value);
    }
    return changed;
  }

  @ParameterizedTest
  @MethodSource("bodiesThatAreNoRequest")
  void givenABodyThatIsNoRequest_whenAsked_then400(
      Function<Map<String, Object>, String> body, String named) {
    // Arrange: the version's own token, so nothing but the body can refuse
    String token = token(space, airlock, "v1");
    String sent = body.apply(fields(space, airlock, "v1", subject));
    long stored = rows();

    // Act
    HttpResponse<String> response = ask(token, sent);

    // Assert: no row for the subject, nor for whatever else the body could have been read as
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("detail").asString()).contains(named);
    assertThat(response.body().contains(token)).as("the token in the answer").isFalse();
    assertThat(response.body()).doesNotContain(subject);
    assertThat(rowsOf(subject)).isZero();
    assertThat(rows()).isEqualTo(stored);
  }

  /** From a prefix of its own to the subject, as JSON writes it between its quotes. */
  static Stream<Arguments> subjectsNoKeyIsFor() {
    return Stream.of(
        arguments(
            named(
                "of 1,025 bytes",
                (UnaryOperator<String>)
                    unique -> unique + "s".repeat(KeySubject.MAX_BYTES + 1 - unique.length())),
            "longer than 1024 bytes"),
        arguments(
            named("holding U+0000", (UnaryOperator<String>) unique -> unique + "\\u0000"),
            "U+0000"),
        // half a pair, which a lenient encoder writes as the ? of another person's subject
        arguments(
            named("not well-formed Unicode", (UnaryOperator<String>) unique -> unique + "\\ud800"),
            "not well-formed Unicode"));
  }

  @ParameterizedTest
  @MethodSource("subjectsNoKeyIsFor")
  void givenASubjectNoKeyIsFor_whenAsked_then400(UnaryOperator<String> noKeyIsFor, String named) {
    // Arrange: the version's own token, so nothing but the subject can refuse
    String written = noKeyIsFor.apply(subject);
    String request = request(space, airlock, "v1", "SUBJECT").replace("SUBJECT", written);
    String sentence =
        catchThrowable(() -> KeySubject.require(JSON.readValue('"' + written + '"', String.class)))
            .getMessage();
    long stored = rows();

    // Act
    HttpResponse<String> response = ask(token(space, airlock, "v1"), request);

    // Assert: the table cannot be asked for a subject that holds U+0000, so it is counted whole
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo(sentence)
        .contains(named);
    assertThat(response.body()).doesNotContain(subject);
    assertThat(rows()).isEqualTo(stored);
  }

  @Test
  void givenATokenThatIsNotThatVersionsAndASubjectNoKeyIsFor_whenAsked_then403() {
    // Arrange
    String request = request(space, airlock, "v1", subject + "\u0000");

    // Act
    HttpResponse<String> response = ask(token(space, airlock, "v2"), request);

    // Assert: the token is checked before the subject is judged
    assertThat(response.statusCode()).isEqualTo(403);
  }

  // The key service

  @Test
  void givenTheKeyServiceUnavailable_whenANewPersonAsks_then503AndAKnownPersonIsStillServed() {
    // Arrange: a person with a key, then a key service that makes none and cannot name its master
    // key either, so it cannot tell whether that key is one it opens
    String known = newSubject();
    JsonNode knownKey = key(ask(space, airlock, "v1", known));
    doThrow(new KeyServiceUnavailableException("the key service is down", null))
        .when(keys)
        .createKeyPair(anyString(), any());
    doThrow(new KeyServiceUnavailableException("the key service is down", null))
        .when(keys)
        .masterKeyRef();

    // Act
    HttpResponse<String> refused = ask(space, airlock, "v1", subject);
    HttpResponse<String> served = ask(space, airlock, "v1", known);

    // Assert
    assertThat(refused.statusCode()).isEqualTo(503);
    assertThat(refused.body()).doesNotContain(subject);
    assertThat(rowsOf(subject)).isZero();
    assertThat(key(served)).isEqualTo(knownKey);
  }

  // Keys the present master key does not open

  @Test
  void givenAPersonWhoseKeyAnotherMasterKeyWrapped_whenAsked_thenServedAndAWarningNamesTheKeyAlone(
      CapturedOutput output) {
    // Arrange: the person's key, as a render that made a new master key left it
    String person = newSubject();
    JsonNode stored = key(ask(space, airlock, "v1", person));
    db.sql("UPDATE person_keys SET master_key_ref = '00000000' WHERE subject = ?")
        .param(person)
        .update();

    try {
      // Act
      HttpResponse<String> served = ask(space, airlock, "v1", person);

      // Assert: still the person's key, since refusing it would lock them out; the operator is
      // told which key, where, and never whose
      assertThat(key(served)).isEqualTo(stored);
      assertThat(output.getAll())
          .contains(
              "audit key "
                  + stored.path("key_id").asString()
                  + " served to "
                  + space
                  + "/"
                  + airlock
                  + "/v1 is not wrapped under the present master key")
          .doesNotContain(person);
    } finally {
      // The count at start below must meet only its own rows
      db.sql("DELETE FROM person_keys WHERE subject = ?").param(person).update();
    }
  }

  @Test
  void givenAuditKeysOfAnotherMasterKeyOrProvider_whenTheBackendIsReady_thenOneErrorCountsThem(
      CapturedOutput output) {
    // Arrange: two audit keys under another master key, one of another provider, and a memory key
    // under another master key, which seals no line and is not counted
    List<String> persons = List.of(newSubject(), newSubject(), newSubject(), newSubject());
    storeAsAnotherKeyService(persons.get(0), "audit-text", "secret", "00000000");
    storeAsAnotherKeyService(persons.get(1), "audit-text", "secret", "0000ffff");
    storeAsAnotherKeyService(
        persons.get(2), "audit-text", "aws-kms", BackendTestConfig.AUDIT_KEY_REF);
    storeAsAnotherKeyService(persons.get(3), "memory", "secret", "00000000");

    try {
      // Act
      ready();

      // Assert: once, at the error level, with the number and never a person
      assertThat(output.getAll())
          .containsOnlyOnce(
              "persons whose audit key the present key service and master key did not wrap: 3;"
                  + " the lines sealed for them cannot be opened with the present master key");
      persons.forEach(person -> assertThat(output.getAll()).doesNotContain(person));
    } finally {
      persons.forEach(
          person -> db.sql("DELETE FROM person_keys WHERE subject = ?").param(person).update());
    }
  }

  @Test
  void givenNoAuditKeyOfAnotherMasterKey_whenTheBackendIsReady_thenNothingIsSaid(
      CapturedOutput output) {
    // Arrange: a person whose key the present master key wrapped
    key(ask(space, airlock, "v1", subject));

    // Act
    ready();

    // Assert
    assertThat(output.getAll()).doesNotContain("persons whose audit key");
  }

  @Test
  void givenAKeyServiceThatCannotNameItsMasterKey_whenTheBackendIsReady_thenTheCountIsSkipped(
      CapturedOutput output) {
    // Arrange: a key of another master key, and a key service that cannot tell which is its own
    String person = newSubject();
    storeAsAnotherKeyService(person, "audit-text", "secret", "00000000");
    doThrow(new KeyServiceUnavailableException("no master key", null)).when(keys).masterKeyRef();

    try {
      // Act
      Throwable thrown = catchThrowable(this::ready);

      // Assert: no answer rather than a wrong one, and the start goes on
      assertThat(thrown).isNull();
      assertThat(output.getAll()).doesNotContain("persons whose audit key");
    } finally {
      db.sql("DELETE FROM person_keys WHERE subject = ?").param(person).update();
    }
  }

  // The port

  @Test
  void givenTheApiPort_whenTheKeyEndpointIsCalled_then404() {
    // Arrange: the request the ingest port answers with a key
    String token = token(space, airlock, "v1");
    String request = request(space, airlock, "v1", subject);
    HttpRequest onTheApiPort =
        Http.bearer(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/audit/keys")),
                token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(request))
            .build();
    HttpRequest asAGet =
        Http.bearer(HttpRequest.newBuilder(ingestUri("/v1/audit/keys")), token).GET().build();

    // Act
    HttpResponse<String> api = Http.send(onTheApiPort);
    HttpResponse<String> get = Http.send(asAGet);

    // Assert
    assertThat(api.statusCode()).isEqualTo(404);
    assertThat(get.statusCode()).isEqualTo(404);
    assertThat(rowsOf(subject)).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"/v1/audit/%6Beys", "/v1/%61udit/keys"})
  void givenTheKeyPathWrittenOtherwise_whenPostedToTheApiPort_then404AndNoKey(String path) {
    // Arrange: the version's own token and a request the ingest port answers with a key; the
    // handlers' mapping decodes the path, so the port's filter must judge it decoded as well
    HttpRequest onTheApiPort =
        Http.bearer(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)),
                token(space, airlock, "v1"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(request(space, airlock, "v1", subject)))
            .build();

    // Act
    HttpResponse<String> response = Http.send(onTheApiPort);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
    assertThat(rowsOf(subject)).isZero();
  }

  // The limit

  /**
   * A backend that makes two new keys a minute for an airlock. A backend of its own, on the same
   * database: Spring builds it for this class and hands the enclosing tests' fields its beans.
   */
  @Nested
  @TestPropertySource(properties = "aisolate.audit.keys.new-per-minute=2")
  class WithTwoNewKeysAMinute {

    @Test
    void givenTheLimitReached_whenANewPersonAsks_then429AndAKnownPersonIsStillServed() {
      // Arrange: the airlock's two new keys of this minute, the second asked by another of its
      // versions; the first person asking again in between takes none of the two
      String first = newSubject();
      JsonNode firstKey = key(ask(space, airlock, "v1", first));
      key(ask(space, airlock, "v1", first));
      key(ask(space, airlock, "v2", newSubject()));

      // Act
      HttpResponse<String> refused = ask(space, airlock, "v1", subject);
      HttpResponse<String> known = ask(space, airlock, "v1", first);
      HttpResponse<String> ofAnotherAirlock = ask(space, "sales", "v1", newSubject());

      // Assert
      assertThat(refused.statusCode()).isEqualTo(429);
      assertThat(refused.body()).doesNotContain(subject);
      assertThat(rowsOf(subject)).isZero();
      assertThat(key(known)).isEqualTo(firstKey);
      assertThat(ofAnotherAirlock.statusCode()).isEqualTo(200);
    }

    @Test
    void givenRequestsThatWereRefused_whenNewPersonsAsk_thenTheAirlocksLimitIsStillWhole() {
      // Arrange: more refusals than the limit, each naming the airlock: another version's token,
      // and a subject no key is for from the version itself
      for (int refusal = 0; refusal < 3; refusal++) {
        ask(token(space, airlock, "v2"), request(space, airlock, "v1", newSubject()));
        ask(space, airlock, "v1", newSubject() + "\u0000");
      }

      // Act
      HttpResponse<String> first = ask(space, airlock, "v1", newSubject());
      HttpResponse<String> second = ask(space, airlock, "v1", newSubject());

      // Assert: a caller without the airlock's token cannot use up its new keys
      assertThat(first.statusCode()).isEqualTo(200);
      assertThat(second.statusCode()).isEqualTo(200);
    }

    @Test
    void givenTheKeyServiceUnavailable_whenNewPersonsAsk_thenEachCountsAgainstTheAirlocksMinute() {
      // Arrange: a key service that makes no key
      String first = newSubject();
      String second = newSubject();
      doThrow(new KeyServiceUnavailableException("the key service is down", null))
          .when(keys)
          .createKeyPair(anyString(), any());

      // Act
      HttpResponse<String> firstRefused = ask(space, airlock, "v1", first);
      HttpResponse<String> secondRefused = ask(space, airlock, "v1", second);
      HttpResponse<String> third = ask(space, airlock, "v1", subject);

      // Assert: the limit bounds what an airlock has the backend ask of the key service, whether
      // or not a key came of it; a failing key service is not asked without bound
      assertThat(firstRefused.statusCode()).isEqualTo(503);
      assertThat(secondRefused.statusCode()).isEqualTo(503);
      assertThat(third.statusCode()).isEqualTo(429);
      assertThat(rowsOf(first)).isZero();
      assertThat(rowsOf(second)).isZero();
      assertThat(rowsOf(subject)).isZero();
    }
  }

  // Helpers

  private static String newSubject() {
    return "u-" + UUID.randomUUID();
  }

  private static String token(String space, String airlock, String version) {
    return AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, version);
  }

  private static Map<String, Object> fields(
      String space, String airlock, String version, String subject) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("space", space);
    fields.put("airlock", airlock);
    fields.put("version", version);
    fields.put("subject", subject);
    return fields;
  }

  private static String json(Map<String, Object> fields) {
    return JSON.writeValueAsString(fields);
  }

  /** What a pod of that version sends for the subject. */
  private static String request(String space, String airlock, String version, String subject) {
    return json(fields(space, airlock, version, subject));
  }

  /** As a pod of that version asks: with its own ingest token. */
  private HttpResponse<String> ask(String space, String airlock, String version, String subject) {
    return ask(token(space, airlock, version), request(space, airlock, version, subject));
  }

  private HttpResponse<String> ask(String token, String request) {
    return Http.send(
        Http.bearer(HttpRequest.newBuilder(ingestUri("/v1/audit/keys")), token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(request))
            .build());
  }

  private URI ingestUri(String path) {
    return URI.create("http://localhost:" + auditIngestConnector.getLocalPort() + path);
  }

  /** The key a 200 answers: its id, its public key and the algorithm. */
  private static JsonNode key(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readTree(response.body());
  }

  private long rowsOf(String subject) {
    return db.sql("SELECT count(*) FROM person_keys WHERE subject = ?")
        .param(subject)
        .query(Long.class)
        .single();
  }

  private long rows() {
    return db.sql("SELECT count(*) FROM person_keys").query(Long.class).single();
  }

  /** A row as another key service, or this one under another master key, would have stored it. */
  private void storeAsAnotherKeyService(
      String person, String purpose, String provider, String masterKeyRef) {
    db.sql(
            "INSERT INTO person_keys (key_id, subject, purpose, public_key, wrapped_key, provider,"
                + " master_key_ref) VALUES (?, ?, ?, ?, ?, ?, ?)")
        .params(
            "pk_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
            person,
            purpose,
            "audit-text".equals(purpose) ? new byte[] {1} : new byte[0],
            new byte[] {1},
            provider,
            masterKeyRef)
        .update();
  }

  /** The backend's start, as far as what runs once it is ready goes. */
  private void ready() {
    context.publishEvent(
        new ApplicationReadyEvent(
            new SpringApplication(BackendApplication.class),
            new String[0],
            context,
            Duration.ZERO));
  }
}
