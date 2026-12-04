package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.infrastructure.security.UserTokenRefusedException;
import com.reportix.aisolate.backend.infrastructure.security.UserTokens;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.json.JsonMapper;

/**
 * The backend's API accepts an operator's token from AIsolate's realm and nothing that only
 * resembles one; a person's token is checked apart, against the users' identity provider alone.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class)
@ContextConfiguration(initializers = BackendTestConfig.class)
class TokenIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @LocalServerPort int port;
  @Autowired UserTokens userTokens;

  static Stream<Arguments> tokensNotForAIsolate() {
    String developer = Tokens.forOperator("jasmine", "password");
    return Stream.of(
        // A developer's real token from AIsolate's realm, issued to a client without the audience.
        arguments(
            named(
                "issued for another audience",
                Tokens.forUser(Keycloak.operatorsIssuerUri(), "other-app", "jasmine", "password"))),
        // Every claim is right, only the signature is not the IdP's.
        arguments(
            named(
                "with a signature the IdP never made",
                developer.substring(0, developer.lastIndexOf('.') + 1) + "AAAA")));
  }

  @ParameterizedTest
  @MethodSource("tokensNotForAIsolate")
  void givenTokenNotForAIsolate_whenListingSpaces_then401(String token) {
    // Arrange
    HttpRequest request =
        HttpRequest.newBuilder(uri("/v1/spaces"))
            .header("Authorization", "Bearer " + token)
            .GET()
            .build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert
    assertThat(response.statusCode()).isEqualTo(401);
  }

  @Test
  void givenAPersonsToken_whenTheApiIsAsked_then401() {
    // Arrange: a person's real token, audience aisolate, from the users' identity provider, whose
    // issuer the backend knows for the conversation's open
    HttpRequest request =
        HttpRequest.newBuilder(uri("/v1/spaces"))
            .header("Authorization", "Bearer " + Tokens.forUser("eric", "password"))
            .GET()
            .build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert: the API port keeps accepting operators' tokens only
    assertThat(response.statusCode()).isEqualTo(401);
  }

  @Test
  void givenAnOperatorsToken_whenCheckedAsAPersons_thenRefused() {
    // Arrange: an operator's real token, audience aisolate, from AIsolate's realm
    String token = Tokens.forOperator("andrew", "password");

    // Act
    Throwable thrown = catchThrowable(() -> userTokens.subject(token));

    // Assert: an operator's token never opens a person's memory
    assertThat(thrown).isExactlyInstanceOf(UserTokenRefusedException.class);
  }

  @Test
  void givenAPersonsToken_whenChecked_thenItsSub() {
    // Arrange
    String token = Tokens.forUser("eric", "password");
    String sub =
        JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1])).path("sub").asString();

    // Act
    String subject = userTokens.subject(token);

    // Assert
    assertThat(subject).isNotBlank().isEqualTo(sub);
  }

  private URI uri(String path) {
    return URI.create("http://localhost:" + port + path);
  }
}
