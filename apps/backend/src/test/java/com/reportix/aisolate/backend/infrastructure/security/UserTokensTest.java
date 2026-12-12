package com.reportix.aisolate.backend.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.PlainHeader;
import com.nimbusds.jose.PlainObject;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class UserTokensTest {

  /** The users' identity provider's signing key. Its JWKS entry names no algorithm. */
  private static final RSAKey PROVIDER_KEY = rsaKey();

  /** The users' identity provider, away: nothing listens where it would be. */
  private static final String AWAY = "http://127.0.0.1:" + closedPort();

  private static final UsersIdentityProperties PROVIDER_AWAY =
      new UsersIdentityProperties(AWAY + "/realms/acme", AWAY + "/realms/acme/certs");

  /** The users' identity provider, served here: its discovery document and its keys. */
  private static final HttpServer PROVIDER = provider();

  private static final String ISSUER = "http://127.0.0.1:" + PROVIDER.getAddress().getPort();

  /** A provider that takes the connection and never answers: only a read timeout ends the wait. */
  private static final ServerSocket SILENT = silent();

  @AfterAll
  static void stopServing() throws IOException {
    PROVIDER.stop(0);
    SILENT.close();
  }

  static Stream<Arguments> providersAway() {
    return Stream.of(
        arguments(named("its keys' address on a closed port", PROVIDER_AWAY)),
        arguments(
            named(
                "its discovery on a closed port",
                new UsersIdentityProperties(AWAY + "/realms/acme", ""))));
  }

  @ParameterizedTest
  @MethodSource("providersAway")
  void givenTheKeysCannotBeFetched_whenATokenIsChecked_thenUnavailableNotRefused(
      UsersIdentityProperties provider) {
    // Arrange: made while the provider is away, as the backend starts; the token passes every
    // check but the one that needs the issuer's keys
    UserTokens userTokens = new UserTokens(provider);
    String token = signed(JWSAlgorithm.RS256, provider.issuerUri());

    // Act
    Throwable thrown = catchThrowable(() -> userTokens.subject(token));

    // Assert
    assertThat(thrown)
        .isExactlyInstanceOf(IdentityProviderUnavailableException.class)
        .hasMessage("identity provider unavailable");
    for (Throwable cause = thrown; cause != null; cause = cause.getCause()) {
      assertThat(String.valueOf(cause.getMessage()).contains(token))
          .as("the token in a cause's message")
          .isFalse();
    }
  }

  static Stream<Arguments> providersThatNeverAnswer() {
    String silent = "http://127.0.0.1:" + SILENT.getLocalPort();
    return Stream.of(
        arguments(
            named(
                "its keys' address",
                new UsersIdentityProperties(
                    silent + "/realms/acme", silent + "/realms/acme/certs"))),
        arguments(
            named("its discovery", new UsersIdentityProperties(silent + "/realms/acme", ""))));
  }

  @ParameterizedTest
  @MethodSource("providersThatNeverAnswer")
  void givenAProviderThatNeverAnswers_whenATokenIsChecked_thenUnavailableWithinItsWait(
      UsersIdentityProperties provider) {
    // Arrange
    UserTokens userTokens = new UserTokens(provider);
    String token = signed(JWSAlgorithm.RS256, provider.issuerUri());

    // Act
    long start = System.nanoTime();
    Throwable thrown = catchThrowable(() -> userTokens.subject(token));
    Duration waited = Duration.ofNanos(System.nanoTime() - start);

    // Assert: the check's own wait of three seconds ended it, the pod's own wait, well within
    // Spring's default of 30 seconds a fetch
    assertThat(thrown).isExactlyInstanceOf(IdentityProviderUnavailableException.class);
    assertThat(waited)
        .isGreaterThanOrEqualTo(UserTokens.WAIT)
        .isLessThan(UserTokens.WAIT.plusSeconds(1));
    for (Throwable cause = thrown; cause != null; cause = cause.getCause()) {
      assertThat(String.valueOf(cause.getMessage()).contains(token))
          .as("the token in a cause's message")
          .isFalse();
    }
  }

  @ParameterizedTest
  @MethodSource("providersThatNeverAnswer")
  void givenAProviderThatNeverAnswers_whenChecksArriveAtOnce_thenEachUnavailableWithinItsOwnWait(
      UsersIdentityProperties provider) throws Exception {
    // Arrange: five checks at once, as five pods open conversations; one at a time, each would wait
    // for the attempts of those ahead of it as well as its own
    UserTokens userTokens = new UserTokens(provider);
    String token = signed(JWSAlgorithm.RS256, provider.issuerUri());
    CountDownLatch go = new CountDownLatch(1);
    Callable<Duration> check =
        () -> {
          go.await();
          long start = System.nanoTime();
          assertThat(catchThrowable(() -> userTokens.subject(token)))
              .isExactlyInstanceOf(IdentityProviderUnavailableException.class);
          return Duration.ofNanos(System.nanoTime() - start);
        };

    // Act
    List<Duration> waits = new ArrayList<>();
    try (ExecutorService callers = Executors.newFixedThreadPool(5)) {
      List<Future<Duration>> checks = new ArrayList<>();
      for (int caller = 0; caller < 5; caller++) {
        checks.add(callers.submit(check));
      }
      go.countDown();
      for (Future<Duration> waited : checks) {
        waits.add(waited.get(60, TimeUnit.SECONDS));
      }
    }

    // Assert
    assertThat(waits)
        .hasSize(5)
        .allSatisfy(waited -> assertThat(waited).isLessThan(UserTokens.WAIT.plusSeconds(1)));
  }

  @Test
  void givenDiscoveredKeysThatNameNoAlgorithm_whenATokenIsChecked_thenRs256Alone() {
    // Arrange: from such a key Spring alone would take every RSA algorithm; the two tokens differ
    // in their algorithm only
    UserTokens userTokens = new UserTokens(new UsersIdentityProperties(ISSUER, ""));
    String rs256 = signed(JWSAlgorithm.RS256, ISSUER);
    String ps256 = signed(JWSAlgorithm.PS256, ISSUER);

    // Act
    String subject = userTokens.subject(rs256);
    Throwable thrown = catchThrowable(() -> userTokens.subject(ps256));

    // Assert
    assertThat(subject).isEqualTo("u-1");
    assertThat(thrown).isExactlyInstanceOf(UserTokenRefusedException.class);
  }

  static Stream<Arguments> refusedTokens() {
    String issuer = PROVIDER_AWAY.issuerUri();
    return Stream.of(
        arguments(named("not a token", "not.a.jwt")),
        arguments(
            named(
                "unsigned",
                new PlainObject(new PlainHeader(), new Payload(claims(issuer))).serialize())),
        arguments(named("signed with HS256", signed(JWSAlgorithm.HS256, issuer))));
  }

  @ParameterizedTest
  @MethodSource("refusedTokens")
  void givenARefusedToken_whenRefused_thenTheMessageIsFixed(String token) {
    // Arrange: refused before any key is needed, so the provider being away changes nothing
    UserTokens userTokens = new UserTokens(PROVIDER_AWAY);

    // Act
    Throwable thrown = catchThrowable(() -> userTokens.subject(token));

    // Assert
    assertThat(thrown)
        .isExactlyInstanceOf(UserTokenRefusedException.class)
        .hasMessage("user token refused");
    for (Throwable cause = thrown; cause != null; cause = cause.getCause()) {
      assertThat(String.valueOf(cause.getMessage()).contains(token))
          .as("the token in a cause's message")
          .isFalse();
    }
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = "  ")
  void givenABlankToken_whenChecked_thenRefused(String token) {
    // Arrange: no token is refused, never taken for the provider being away
    UserTokens userTokens = new UserTokens(PROVIDER_AWAY);

    // Act
    Throwable thrown = catchThrowable(() -> userTokens.subject(token));

    // Assert
    assertThat(thrown)
        .isExactlyInstanceOf(UserTokenRefusedException.class)
        .hasMessage("user token refused");
  }

  /** A person's claims from this issuer: for AIsolate, current. */
  private static Map<String, Object> claims(String issuer) {
    long now = Instant.now().getEpochSecond();
    return Map.of(
        "iss", issuer, "aud", UserTokens.AUDIENCE, "sub", "u-1", "iat", now - 10, "exp", now + 300);
  }

  /**
   * Signed with the users' identity provider's key (RS256, PS256); HS256 keyed with its public
   * half, which anyone can fetch.
   */
  private static String signed(JWSAlgorithm algorithm, String issuer) {
    try {
      JWSObject jws =
          new JWSObject(
              new JWSHeader.Builder(algorithm).keyID(PROVIDER_KEY.getKeyID()).build(),
              new Payload(claims(issuer)));
      jws.sign(
          JWSAlgorithm.HS256.equals(algorithm)
              ? new MACSigner(PROVIDER_KEY.toRSAPublicKey().getEncoded())
              : new RSASSASigner(PROVIDER_KEY));
      return jws.serialize();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static RSAKey rsaKey() {
    try {
      return new RSAKeyGenerator(2048).keyID("users").generate();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** Its discovery document names its own address as the issuer, as a provider's does. */
  private static HttpServer provider() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      String issuer = "http://127.0.0.1:" + server.getAddress().getPort();
      serve(
          server,
          "/.well-known/openid-configuration",
          "{\"issuer\":\"" + issuer + "\",\"jwks_uri\":\"" + issuer + "/certs\"}");
      serve(server, "/certs", new JWKSet(PROVIDER_KEY.toPublicJWK()).toString());
      server.start();
      return server;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void serve(HttpServer server, String path, String json) {
    byte[] body = json.getBytes(StandardCharsets.UTF_8);
    server.createContext(
        path,
        exchange -> {
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
  }

  /** Listening, so the connection completes in its backlog, and never accepting. */
  private static ServerSocket silent() {
    try {
      return new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static int closedPort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
