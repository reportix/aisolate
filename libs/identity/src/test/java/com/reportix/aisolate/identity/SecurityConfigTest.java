package com.reportix.aisolate.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

class SecurityConfigTest {

  private static List<String> authoritiesOf(String... roles) {
    Jwt jwt =
        Jwt.withTokenValue("t")
            .header("alg", "RS256")
            .claim("realm_access", Map.of("roles", List.of(roles)))
            .build();
    return SecurityConfig.rolesFromClaimPath("realm_access.roles")
        .convert(jwt)
        .getAuthorities()
        .stream()
        .map(GrantedAuthority::getAuthority)
        // Spring Security adds the factor the token proves; the roles are what is under test.
        .filter(authority -> authority.startsWith("ROLE_"))
        .toList();
  }

  @Test
  void givenTheAIsolateRolesAndTheDroppedDeveloperRole_whenConverted_thenTheirAuthoritiesOnly() {
    // Arrange / Act: a space names its developers; the old realm role grants nothing
    List<String> authorities =
        authoritiesOf("aisolate-developer", "aisolate-admin", "aisolate-auditor", "ceo");

    // Assert
    assertThat(authorities)
        .containsExactlyInAnyOrder("ROLE_AISOLATE_ADMIN", "ROLE_AISOLATE_AUDITOR");
  }

  @Test
  void givenTheApproverRole_whenConverted_thenItsAuthority() {
    // Arrange / Act: a person may hold the approver's role beside the other two
    List<String> authorities =
        authoritiesOf("aisolate-admin", "aisolate-auditor", "aisolate-audit-approver");

    // Assert
    assertThat(authorities)
        .containsExactlyInAnyOrder(
            "ROLE_AISOLATE_ADMIN", "ROLE_AISOLATE_AUDITOR", "ROLE_AISOLATE_AUDIT_APPROVER");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"AIsolate-Admin", "aisolate_auditor", "AISOLATE_ADMIN", "aisolate_audit_approver"})
  void givenARoleThatOnlyNormalisesToAnAIsolateRole_whenConverted_thenNoAuthority(String role) {
    // Arrange / Act
    List<String> authorities = authoritiesOf(role);

    // Assert
    assertThat(authorities).isEmpty();
  }

  static Stream<Arguments> subjects() {
    return Stream.of(
        Arguments.of(null, true),
        Arguments.of(" ", true),
        Arguments.of(42, true),
        Arguments.of("u-1", false));
  }

  @ParameterizedTest
  @MethodSource("subjects")
  void givenASubClaim_whenTheTokenIsValidated_thenRefusedUnlessANonBlankString(
      Object sub, boolean refused) {
    // Arrange
    Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "RS256").claim("aud", "aisolate");
    if (sub != null) {
      builder.claim("sub", sub);
    }

    // Act
    boolean hasErrors = SecurityConfig.subjectRequired().validate(builder.build()).hasErrors();

    // Assert
    assertThat(hasErrors).isEqualTo(refused);
  }

  static Stream<Arguments> unauthorizedRequests() {
    String version = "/v1/spaces/acme/airlocks/models/versions/v1";
    String problem = "{\"status\":401,\"title\":\"Unauthorized\"}";
    String openAi =
        "{\"error\":{\"message\":\"unauthorized\",\"type\":\"invalid_request_error\","
            + "\"param\":null,\"code\":\"invalid_api_key\"}}";
    // JSON is UTF-8: a servlet container names ISO-8859-1 for a writer given no charset
    String json = "application/json;charset=UTF-8";
    String problemJson = "application/problem+json;charset=UTF-8";
    return Stream.of(
        Arguments.of(version + "/openai/v1/models", json, openAi),
        Arguments.of(version + "/openai/v1/chat/completions", json, openAi),
        // The base URL itself, which an OpenAI client is given
        Arguments.of(version + "/openai/v1", json, openAi),
        // Encoded, routed as decoded: %6F is o
        Arguments.of(version + "/%6Fpenai/v1/models", json, openAi),
        Arguments.of(version + "/chat", problemJson, problem),
        Arguments.of("/v1/airlocks", problemJson, problem),
        Arguments.of("/v1/spaces/acme", problemJson, problem),
        // The backend's paths of an airlock named openai and its version v1: no gateway's route
        Arguments.of("/v1/spaces/acme/build/versions/openai/v1/ask", problemJson, problem),
        Arguments.of("/v1/code/acme/openai/v1/sha256:9f2c", problemJson, problem));
  }

  @ParameterizedTest
  @MethodSource("unauthorizedRequests")
  void givenARequestWithoutAUsableToken_whenRefused_thenItsPathsFormatAndTheSameChallenge(
      String path, String contentType, String body) throws Exception {
    // Arrange: an OpenAI client reads its error from OpenAI's format, every other caller from the
    // problem document
    MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
    request.setRequestURI(path);
    MockHttpServletResponse response = new MockHttpServletResponse();

    // Act
    SecurityConfig.unauthorized("https://aisolate.example")
        .commence(request, response, new BadCredentialsException("no token"));

    // Assert: whichever body, the status and the challenge that names the discovery document
    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(response.getHeader("WWW-Authenticate"))
        .isEqualTo(
            "Bearer"
                + " resource_metadata=\"https://aisolate.example/.well-known/oauth-protected-resource\"");
    assertThat(response.getContentType()).isEqualTo(contentType);
    assertThat(response.getContentAsString()).isEqualTo(body);
  }

  @Test
  void givenNoAudience_whenTheSecurityIsBuilt_thenTheAppRefusesToStart() {
    // Arrange
    OAuth2ResourceServerProperties resourceServer = new OAuth2ResourceServerProperties();

    // Act
    Throwable thrown = catchThrowable(() -> SecurityConfig.requireAudience(resourceServer));

    // Assert
    assertThat(thrown).isInstanceOf(IllegalStateException.class).hasMessageContaining("audiences");
  }
}
