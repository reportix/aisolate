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
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class UserTokensTest {

  private static final RSAKey KEY = rsaKey();

  /** The users' identity provider, away: nothing listens where it would be. */
  private static final String AWAY = "http://127.0.0.1:" + closedPort();

  private static final UsersIdentityProperties PROVIDER_AWAY =
      new UsersIdentityProperties(AWAY + "/realms/acme", AWAY + "/realms/acme/certs");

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
      assertThat(String.valueOf(cause.getMessage())).doesNotContain(token);
    }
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
      assertThat(String.valueOf(cause.getMessage())).doesNotContain(token);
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

  /** RS256 with the person's key; HS256 keyed with its public half, which anyone can fetch. */
  private static String signed(JWSAlgorithm algorithm, String issuer) {
    try {
      JWSObject jws =
          new JWSObject(
              new JWSHeader.Builder(algorithm).keyID(KEY.getKeyID()).build(),
              new Payload(claims(issuer)));
      jws.sign(
          JWSAlgorithm.HS256.equals(algorithm)
              ? new MACSigner(KEY.toRSAPublicKey().getEncoded())
              : new RSASSASigner(KEY));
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

  private static int closedPort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
