package com.reportix.aisolate.backend.application;

import static com.reportix.aisolate.backend.application.ConversationPod.JSON;
import static com.reportix.aisolate.backend.application.ConversationPod.ingestToken;
import static com.reportix.aisolate.backend.application.ConversationPod.openBody;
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
import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.infrastructure.security.UserTokens;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.identity.testing.Tokens;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;

/**
 * The open's check of a person's token (C2, check 5) against a users' identity provider served
 * here: keys that cannot be fetched are its absence, a 503, never a refusal; and a person whose
 * subject no key can be for is refused as a token is, before any key is made.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=conversation_person_tokens")
@ContextConfiguration(
    initializers = {
      BackendTestConfig.class,
      OwnDatabase.class,
      ConversationPersonTokenIntegrationTest.UsersProviderServedHere.class
    })
class ConversationPersonTokenIntegrationTest {

  /** The provider's signing key, whose public half it serves. */
  private static final RSAKey SERVED = rsaKey("users");

  /** A key it rotated to while away: it never served that one. */
  private static final RSAKey ROTATED = rsaKey("rotated");

  /** While set, the provider answers its keys' address with 503. */
  private static final AtomicBoolean AWAY = new AtomicBoolean();

  private static final HttpServer PROVIDER = provider();

  private static final String ISSUER = "http://127.0.0.1:" + PROVIDER.getAddress().getPort();

  /**
   * After BackendTestConfig, into its property source: the users' issuer is the one served here.
   */
  static final class UsersProviderServedHere
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext context) {
      TestPropertyValues.of(
              "aisolate.users.issuer-uri=" + ISSUER,
              "aisolate.users.jwk-set-uri=" + ISSUER + "/certs")
          .applyTo(context);
    }
  }

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;

  private final String admin = Tokens.forOperator("andrew", "password");

  /** The test's own: an airlock's id is the install's, whatever its space. */
  private final String airlock = "tokens-" + UUID.randomUUID().toString().substring(0, 8);

  private ConversationPod pod;
  private String space;

  @BeforeEach
  void aSpaceOfItsOwn() {
    pod = new ConversationPod(port, auditIngestConnector.getLocalPort());
    space = pod.space(admin, Map.of(airlock, true));
  }

  @AfterEach
  void theProviderIsBack() {
    AWAY.set(false);
  }

  @AfterAll
  static void stopServing() {
    PROVIDER.stop(0);
  }

  @Test
  void givenTheUsersKeysCannotBeFetched_whenOpened_then503AndNothingWritten() {
    // Arrange: a key the backend has never seen, so it must fetch the provider's keys, which it
    // cannot while the provider is away
    String subject = "away-" + UUID.randomUUID();
    String token = signed(ROTATED, subject);
    AWAY.set(true);

    // Act
    HttpResponse<String> response = open(token);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(503);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("identity provider unavailable");
    assertThat(keys()).isZero();
  }

  static Stream<Arguments> subjects() {
    return Stream.of(
        arguments(named("an ordinary one", "a-person-of-the-provider"), 200),
        arguments(named("1,024 bytes, the longest a key is made for", "é".repeat(512)), 200),
        arguments(named("1,025 bytes", "é".repeat(512) + "a"), 401),
        // the token carries it escaped: no UTF-8 can carry it, and a driver writes it as ?
        arguments(named("a lone surrogate", "a\uD800b"), 401),
        arguments(named("U+0000, which the table cannot hold", "a\u0000b"), 401));
  }

  @ParameterizedTest
  @MethodSource("subjects")
  void givenASubject_whenOpened_thenOpenedOnlyWhenAKeyCanBeForIt(String subject, int status) {
    // Arrange: a token the provider signed, its subject the case's
    String token = signed(SERVED, subject);
    long before = keys();

    // Act
    HttpResponse<String> response = open(token);

    // Assert: a key is made for the subjects it can be for, and for no other
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    if (status == 401) {
      assertThat(JSON.readTree(response.body()).path("detail").asString())
          .isEqualTo("user token refused");
    }
    assertThat(keys()).isEqualTo(before + (status == 200 ? 1 : 0));
  }

  private HttpResponse<String> open(String userToken) {
    return pod.open(
        ingestToken(space, airlock, "v1"),
        userToken,
        openBody(space, airlock, "v1", "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10"));
  }

  private long keys() {
    return db.sql("SELECT count(*) FROM person_keys").query(Long.class).single();
  }

  /**
   * A person's token as the provider issues one, signed RS256 with that key. The claims are written
   * here, the subject escaped as JSON escapes it: a library would write a lone surrogate as ?
   * before it signs.
   */
  private static String signed(RSAKey key, String subject) {
    long now = Instant.now().getEpochSecond();
    String claims =
        "{\"iss\":\"%s\",\"aud\":\"%s\",\"sub\":%s,\"iat\":%d,\"exp\":%d}"
            .formatted(ISSUER, UserTokens.AUDIENCE, escaped(subject), now - 10, now + 300);
    try {
      JWSObject jws =
          new JWSObject(
              new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
              new Payload(claims));
      jws.sign(new RSASSASigner(key));
      return jws.serialize();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** A JSON string, each quote, backslash, control character and surrogate as {@code \\uXXXX}. */
  private static String escaped(String text) {
    StringBuilder json = new StringBuilder("\"");
    for (char c : text.toCharArray()) {
      if (c < 0x20 || c == '"' || c == '\\' || Character.isSurrogate(c)) {
        json.append("\\u%04x".formatted((int) c));
      } else {
        json.append(c);
      }
    }
    return json.append('"').toString();
  }

  private static RSAKey rsaKey(String id) {
    try {
      return new RSAKeyGenerator(2048).keyID(id).generate();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** Its keys at {@code /certs}, the served key's public half alone; a 503 while away. */
  private static HttpServer provider() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      byte[] keys = new JWKSet(SERVED.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
      server.createContext(
          "/certs",
          exchange -> {
            if (AWAY.get()) {
              exchange.sendResponseHeaders(503, -1);
            } else {
              exchange.getResponseHeaders().add("Content-Type", "application/json");
              exchange.sendResponseHeaders(200, keys.length);
              exchange.getResponseBody().write(keys);
            }
            exchange.close();
          });
      server.start();
      return server;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
