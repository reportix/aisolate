package com.reportix.aisolate.airlock.infrastructure.connector;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The exchange a connector's pod asks of the identity provider (RFC 8693, Keycloak's standard token
 * exchange), against the image the product builds from and the test realm acme: every case section
 * 4.4 of the connectors design measured by hand, so that the connector is built on behaviour this
 * suite proves, and an image that answers otherwise fails here before it fails a person.
 *
 * <p>No test shows a token: claims are read from a token's decoded payload, and a refusal shows
 * Keycloak's error and its description alone.
 */
class KeycloakExchangeTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The exchange client of the realm acme, as a tool server's clientId and secret name it. */
  private static final String CLIENT = "aisolate";

  private static final String SECRET = "aisolate-exchange-secret";

  /** The tool server's audience, the one the client may ask for. */
  private static final String AUDIENCE = "archive-api";

  private static final String ACCESS_TOKEN = "urn:ietf:params:oauth:token-type:access_token";

  @Test
  void
      givenAPersonsTokenFromThePublicChatClient_whenExchangedForTheToolServersAudience_thenATokenForThatPersonMeantForTheServerAlone()
          throws InterruptedException {
    // Arrange: eric's token as the chat obtains it, then a pause past the second it was issued in,
    // so that a token issued now for the realm's full lifespan would end after his
    String eric = Tokens.forUser("eric", "password");
    Thread.sleep(Duration.ofMillis(1100));

    // Act
    HttpResponse<String> response = exchange(CLIENT, SECRET, eric, AUDIENCE);

    // Assert: the same person with their roles and e-mail, issued to aisolate, meant for the tool
    // server alone, and ending when the person's token ends: an exchange never extends it
    String exchanged = issued(response);
    assertThat(JSON.readTree(response.body()).path("issued_token_type").asString())
        .isEqualTo(ACCESS_TOKEN);
    JsonNode claims = claims(exchanged);
    JsonNode person = claims(eric);
    assertThat(claims.path("sub").asString()).isNotBlank().isEqualTo(person.path("sub").asString());
    assertThat(claims.path("email").asString()).isEqualTo("eric@example.com");
    assertThat(strings(claims.path("realm_access").path("roles"))).contains("employee");
    assertThat(claims.path("azp").asString()).isEqualTo(CLIENT);
    assertThat(strings(claims.path("aud"))).containsExactly(AUDIENCE);
    assertThat(claims.path("exp").asLong())
        .isPositive()
        .isLessThanOrEqualTo(person.path("exp").asLong());
  }

  @Test
  void givenTheSameRequestWithoutTheAudienceParameter_whenExchanged_thenTheTokenNamesAIsolateToo() {
    // Arrange: aisolate holds the realm's default scopes, the aisolate scope among them, as a
    // client an admin creates in a realm whose people's tokens name AIsolate
    String eric = Tokens.forUser("eric", "password");

    // Act
    HttpResponse<String> response = exchange(CLIENT, SECRET, eric, null);

    // Assert: an airlock would take this token, so a tool server holding it could ask one as the
    // person: why the connector always sends the audience and refuses a token naming aisolate
    assertThat(strings(claims(issued(response)).path("aud"))).contains(CLIENT);
  }

  /**
   * An exchange the identity provider refuses: the client that asks (a null secret is a public
   * client, which names itself in the form), the person's token, the audience it asks for, and the
   * status of the refusal.
   */
  record Refused(
      String clientId, String secret, Supplier<String> subjectToken, String audience, int status) {}

  static Stream<Arguments> refusals() {
    Supplier<String> eric = () -> Tokens.forUser("eric", "password");
    Supplier<String> notForAIsolate =
        () -> Tokens.forUser(Keycloak.usersIssuerUri(), "other-app", "eric", "password");
    return Stream.of(
        arguments(
            named("a wrong secret", new Refused(CLIENT, "not-the-secret", eric, AUDIENCE, 401))),
        arguments(
            named(
                "an audience the client may not ask for",
                new Refused(CLIENT, SECRET, eric, "ledger-api", 400))),
        arguments(
            named(
                "an audience that does not exist",
                new Refused(CLIENT, SECRET, eric, "nowhere-api", 400))),
        arguments(
            named(
                "a token that does not name aisolate in its audience",
                new Refused(CLIENT, SECRET, notForAIsolate, AUDIENCE, 403))),
        arguments(
            named(
                "an expired token",
                new Refused(CLIENT, SECRET, KeycloakExchangeTest::expired, AUDIENCE, 400))),
        arguments(
            named(
                "a text that is no token",
                new Refused(CLIENT, SECRET, () -> "not-a-token", AUDIENCE, 400))),
        arguments(
            named(
                "the public chat client asking in its own name, with no secret",
                new Refused("acme-chat", null, eric, AUDIENCE, 400))),
        // The realm's own client without the switch, which the connector's tests of a refusal use
        arguments(
            named(
                "aisolate-closed, which may not exchange",
                new Refused("aisolate-closed", "aisolate-closed-secret", eric, AUDIENCE, 400))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusals")
  void givenARequestTheIdentityProviderRefuses_whenExchanged_thenRefusedWithItsStatus(
      Refused refused) {
    // Arrange
    String subjectToken = refused.subjectToken().get();

    // Act
    HttpResponse<String> response =
        exchange(refused.clientId(), refused.secret(), subjectToken, refused.audience());

    // Assert
    assertThat(response.statusCode()).as(refusal(response)).isEqualTo(refused.status());
  }

  @Test
  void givenTheClientWithoutTheSwitch_whenItExchanges_thenRefused400() {
    // Arrange: the switch "Standard token exchange" turned off on aisolate, as an admin may
    String eric = Tokens.forUser("eric", "password");
    exchangeSwitch(false);
    try {
      // Act
      HttpResponse<String> response = exchange(CLIENT, SECRET, eric, AUDIENCE);

      // Assert
      assertThat(response.statusCode()).as(refusal(response)).isEqualTo(400);
    } finally {
      // The realm is this test JVM's, which every other test here exchanges in: on again, whatever
      // happened
      exchangeSwitch(true);
    }
  }

  @Test
  void
      givenAPersonWhoseSessionsEnded_whenTheirTokenStillWithinItsLifetimeIsExchanged_thenRefused400() {
    // Arrange: paul's token, then every session of his ended at the identity provider, as an admin
    // ends them; paul rather than eric, whose tokens the other tests here exchange
    String paul = Tokens.forUser("paul", "password");
    admin(
        HttpRequest.newBuilder(URI.create(adminRealm() + "/users/" + paulsId() + "/logout"))
            .POST(HttpRequest.BodyPublishers.noBody()));

    // Act
    HttpResponse<String> response = exchange(CLIENT, SECRET, paul, AUDIENCE);

    // Assert: his token had not expired, so the session is what the identity provider refused on
    assertThat(claims(paul).path("exp").asLong()).isGreaterThan(Instant.now().getEpochSecond());
    assertThat(response.statusCode()).as(refusal(response)).isEqualTo(400);
  }

  @Test
  void
      givenAWarmIdentityProvider_whenAPersonsTokenIsExchanged_thenItAnswersWithinTheConnectorsSecond() {
    // Arrange: one exchange first, so that the measure leaves out what the first request of a JVM
    // and of a client costs once
    String eric = Tokens.forUser("eric", "password");
    exchange(CLIENT, SECRET, eric, AUDIENCE);

    // Act
    long start = System.nanoTime();
    HttpResponse<String> response = exchange(CLIENT, SECRET, eric, AUDIENCE);
    Duration took = Duration.ofNanos(System.nanoTime() - start);

    // Assert: the connector waits one second for the identity provider and fails the request
    // after it (design section 5.3); by hand the exchange took 12 to 27 ms
    assertThat(response.statusCode()).as(refusal(response)).isEqualTo(200);
    assertThat(took).isLessThan(Duration.ofSeconds(1));
  }

  @Test
  void givenTheProductsDockerfile_whenTheFixtureStarts_thenItRunsTheImageTheDockerfileBuildsFrom()
      throws IOException {
    // Arrange: the image the product's Keycloak is built from, read here on its own
    String from =
        Files.readAllLines(Keycloak.DOCKER.resolve("keycloak/Dockerfile")).stream()
            .filter(line -> line.startsWith("FROM "))
            .findFirst()
            .orElseThrow()
            .substring("FROM ".length())
            .trim();

    // Act
    String running = Keycloak.KEYCLOAK.getDockerImageName();

    // Assert: every case above holds for the identity provider the product ships, so a newer one
    // in the Dockerfile is proven here before it is shipped
    assertThat(running).isEqualTo(from);
  }

  @Test
  void givenTheComposeStack_whenItStartsKeycloak_thenItRunsTheImageTheseTestsProve() {
    // Arrange
    JsonNode compose =
        YAMLMapper.builder().build().readTree(Keycloak.DOCKER.resolve("compose.yaml").toFile());

    // Act
    String local = compose.path("services").path("keycloak").path("image").asString();

    // Assert: the laptop's identity provider is the one the exchange is proven on, so a bump of
    // the Dockerfile that leaves compose behind fails here
    assertThat(local).isEqualTo(Keycloak.IMAGE);
  }

  /**
   * The connector's request (design section 5.3): the five parameters, the audience left out when
   * null, and the client authenticated by client_secret_basic, or named in the form when it has no
   * secret, as a public client asks.
   */
  private static HttpResponse<String> exchange(
      String clientId, String secret, String subjectToken, String audience) {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange");
    form.put("subject_token", subjectToken);
    form.put("subject_token_type", ACCESS_TOKEN);
    form.put("requested_token_type", ACCESS_TOKEN);
    if (audience != null) {
      form.put("audience", audience);
    }
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(Keycloak.usersTokenEndpoint()))
            .header("Content-Type", "application/x-www-form-urlencoded");
    if (secret == null) {
      form.put("client_id", clientId);
    } else {
      request.header("Authorization", "Basic " + basic(clientId, secret));
    }
    String body =
        form.entrySet().stream()
            .map(e -> encoded(e.getKey()) + "=" + encoded(e.getValue()))
            .collect(Collectors.joining("&"));
    return Http.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build());
  }

  /** RFC 6749 section 2.3.1: the id and the secret each form-url-encoded, joined by a colon. */
  private static String basic(String clientId, String secret) {
    return Base64.getEncoder()
        .encodeToString((encoded(clientId) + ":" + encoded(secret)).getBytes(UTF_8));
  }

  private static String encoded(String value) {
    return URLEncoder.encode(value, UTF_8);
  }

  /** The token of a 200; anything else fails with the refusal's error, never a body with one. */
  private static String issued(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(refusal(response)).isEqualTo(200);
    return JSON.readTree(response.body()).path("access_token").asString();
  }

  /**
   * What a failed status assertion shows: Keycloak's error and its description, which hold no
   * token; a 200's body holds one, so it is never shown.
   */
  private static String refusal(HttpResponse<String> response) {
    if (response.statusCode() == 200) {
      return "a token was issued";
    }
    JsonNode body = JSON.readTree(response.body());
    return body.path("error").asString() + ": " + body.path("error_description").asString();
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

  /**
   * eric's token from expiring-app, which names aisolate in its audience and lives one second, two
   * seconds after it was issued: expired, and nothing else wrong with it.
   */
  private static String expired() {
    String token = Tokens.forUser(Keycloak.usersIssuerUri(), "expiring-app", "eric", "password");
    try {
      Thread.sleep(Duration.ofSeconds(2));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
    return token;
  }

  /** Turns the switch "Standard token exchange" of the client aisolate on or off. */
  private static void exchangeSwitch(boolean on) {
    String clients = adminRealm() + "/clients";
    String id =
        JSON.readTree(
                admin(HttpRequest.newBuilder(URI.create(clients + "?clientId=" + CLIENT)).GET()))
            .get(0)
            .path("id")
            .asString();
    ObjectNode client =
        (ObjectNode) JSON.readTree(admin(HttpRequest.newBuilder(URI.create(clients + "/" + id))));
    ((ObjectNode) client.path("attributes"))
        .put("standard.token.exchange.enabled", String.valueOf(on));
    admin(
        HttpRequest.newBuilder(URI.create(clients + "/" + id))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(client))));
  }

  private static String paulsId() {
    return JSON.readTree(
            admin(
                HttpRequest.newBuilder(
                    URI.create(adminRealm() + "/users?username=paul&exact=true"))))
        .get(0)
        .path("id")
        .asString();
  }

  /** The admin API of the realm acme. */
  private static String adminRealm() {
    return keycloak() + "/admin/realms/acme";
  }

  /**
   * A request to the admin API as Keycloak's bootstrap admin, which must succeed; its body. A
   * client's representation holds its secret, so a failure shows the status alone.
   */
  private static String admin(HttpRequest.Builder request) {
    String admin = Tokens.forUser(keycloak() + "/realms/master", "admin-cli", "admin", "admin");
    HttpResponse<String> response = Http.send(Http.bearer(request, admin).build());
    assertThat(response.statusCode()).as("the admin API's status").isBetween(200, 299);
    return response.body();
  }

  private static String keycloak() {
    return "http://" + Keycloak.KEYCLOAK.getHost() + ":" + Keycloak.KEYCLOAK.getMappedPort(8080);
  }
}
