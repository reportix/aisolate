package com.reportix.aisolate.airlock.infrastructure.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.connector.ConnectorError;
import com.reportix.aisolate.airlock.domain.connector.TokenExchange.Exchanged;
import com.reportix.aisolate.airlock.domain.connector.TokenExchange.Failed;
import com.reportix.aisolate.airlock.domain.connector.TokenExchange.Outcome;
import com.reportix.aisolate.airlock.support.KeycloakAdmin;
import com.reportix.aisolate.airlock.support.TokenEndpointStub;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The connector's exchange against the identity provider the product ships and the test realm acme,
 * through a stub that forwards each request to Keycloak and keeps what it carried: the client
 * {@code aisolate} with its secret, the tool server's audience {@code archive-api}, and the pod
 * accepting {@code aisolate} alone. No test shows a token: claims are read from its decoded
 * payload.
 */
class Rfc8693ExchangeKeycloakTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String CLIENT = "aisolate";

  private static final String SECRET = "aisolate-exchange-secret";

  private static final String AUDIENCE = "archive-api";

  private static final Set<String> OWN = Set.of("aisolate");

  /**
   * Longer than the pod's second: what the first exchange of a cold container costs is not what
   * these tests prove; KeycloakExchangeTest measures a warm one against the second.
   */
  private static final Duration LIMIT = Duration.ofSeconds(10);

  private TokenEndpointStub keycloak;

  @BeforeEach
  void startStub() {
    keycloak = TokenEndpointStub.forwardingToKeycloak();
  }

  @AfterEach
  void stopStub() {
    keycloak.close();
  }

  @Test
  void givenAPersonsToken_whenExchanged_thenATokenForThatPersonMeantForTheToolServer() {
    // Arrange
    String eric = Tokens.forUser("eric", "password");

    // Act
    Outcome outcome = exchange(CLIENT, SECRET, AUDIENCE, eric);

    // Assert: the same person, issued to aisolate, meant for the tool server alone, and read to
    // end no later than the person's own token
    assertThat(outcome).isInstanceOf(Exchanged.class);
    Exchanged exchanged = (Exchanged) outcome;
    JsonNode claims = claims(exchanged.token());
    JsonNode person = claims(eric);
    assertThat(claims.path("sub").asString()).isNotBlank().isEqualTo(person.path("sub").asString());
    assertThat(claims.path("azp").asString()).isEqualTo(CLIENT);
    assertThat(strings(claims.path("aud"))).containsExactly(AUDIENCE);
    assertThat(exchanged.expiresAt())
        .isEqualTo(Instant.ofEpochSecond(claims.path("exp").asLong()))
        .isBeforeOrEqualTo(Instant.ofEpochSecond(person.path("exp").asLong()));
    assertThat(keycloak.tokenRequests()).hasSize(1);
    assertThat(keycloak.tokenRequests().getFirst().audience()).isEqualTo(AUDIENCE);
  }

  /** What the identity provider refuses: the client's secret, the audience and the person. */
  record Refused(String secret, String audience, Supplier<String> subjectToken) {}

  static Stream<Arguments> refusals() {
    Supplier<String> eric = () -> Tokens.forUser("eric", "password");
    return Stream.of(
        arguments(named("a wrong secret", new Refused("not-the-secret", AUDIENCE, eric))),
        arguments(
            named(
                "the audience ledger-api, which aisolate may not ask for",
                new Refused(SECRET, "ledger-api", eric))),
        arguments(
            named(
                "a token of other-app, which does not name aisolate",
                new Refused(
                    SECRET,
                    AUDIENCE,
                    () ->
                        Tokens.forUser(
                            Keycloak.usersIssuerUri(), "other-app", "eric", "password")))),
        // paul rather than eric, whose tokens the other tests exchange
        arguments(
            named(
                "paul's token after his sessions ended",
                new Refused(
                    SECRET,
                    AUDIENCE,
                    () -> {
                      String paul = Tokens.forUser("paul", "password");
                      KeycloakAdmin.endSessions("paul");
                      return paul;
                    }))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusals")
  void givenWhatTheIdentityProviderRefuses_whenExchanged_thenExchangeRefused(Refused refused) {
    // Arrange
    String subjectToken = refused.subjectToken().get();

    // Act
    Outcome outcome = exchange(CLIENT, refused.secret(), refused.audience(), subjectToken);

    // Assert
    assertThat(outcome).isEqualTo(new Failed(ConnectorError.EXCHANGE_REFUSED));
  }

  @Test
  void givenAToolServerWhoseAudienceIsAIsolatesOwn_whenExchanged_thenExchangeRefused() {
    // Arrange: a tool server given aisolate as its audience, which a save should refuse
    String eric = Tokens.forUser("eric", "password");

    // Act
    Outcome outcome = exchange(CLIENT, SECRET, "aisolate", eric);

    // Assert: whatever Keycloak answers, no token an airlock would take is handed on
    assertThat(outcome).isNotInstanceOf(Exchanged.class);
    assertThat(outcome).isEqualTo(new Failed(ConnectorError.EXCHANGE_REFUSED));
  }

  private Outcome exchange(String clientId, String secret, String audience, String subjectToken) {
    return new Rfc8693Exchange(
            ConnectorHttp.client(),
            TokenEndpoint.given(keycloak.tokenUri()),
            clientId,
            secret,
            audience,
            OWN,
            LIMIT,
            JSON)
        .exchange(subjectToken);
  }

  /** A JWT's claims, its middle part decoded: asserted on, so that the token is never shown. */
  private static JsonNode claims(String token) {
    return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
  }

  /** A claim that is one string or an array of them, such as aud, as the list of its strings. */
  private static List<String> strings(JsonNode claim) {
    List<String> strings = new ArrayList<>();
    if (claim.isArray()) {
      for (JsonNode value : claim) {
        strings.add(value.asString());
      }
    } else if (claim.isString()) {
      strings.add(claim.asString());
    }
    return strings;
  }
}
