package com.reportix.aisolate.identity;

import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Stateless OAuth 2.1 resource server. Issuer and audience come from Boot properties; a request
 * without a valid token is refused with 401 before anything else runs. The customer's chat calls
 * from the browser, so its origin is allowed for CORS.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties(IdentityProperties.class)
public class SecurityConfig {

  /**
   * RFC 9728 discovery document, served by Spring Security's protected-resource metadata filter.
   */
  public static final String RESOURCE_METADATA_PATH = "/.well-known/oauth-protected-resource";

  /**
   * What a version's OpenAI paths end in, after its version's path: OpenAI's base path. A gateway
   * answers there, and a chat version too, beside its chat endpoint.
   */
  public static final String OPENAI_BASE_PATH = "/openai/v1";

  /**
   * A version's OpenAI paths, a gateway's or a chat version's, its base URL and all under it,
   * matched as Spring routes a request: on the path within the process, segment by segment, each
   * decoded. So {@code %6Fpenai} is such a path as its controller would serve it, and another path
   * that merely holds {@code /openai/v1/}, such as the backend's for an airlock named {@code
   * openai} and its version {@code v1}, is not. The name is older than chat versions' paths.
   */
  private static final RequestMatcher GATEWAY_PATHS =
      PathPatternRequestMatcher.pathPattern(
          "/v1/spaces/*/airlocks/*/versions/*" + OPENAI_BASE_PATH + "/**");

  private static final String PROBLEM_UNAUTHORIZED = "{\"status\":401,\"title\":\"Unauthorized\"}";

  /**
   * OpenAI's error object, which an OpenAI client reads its error from. Like the problem document,
   * it does not say why the token was refused.
   */
  private static final String OPENAI_UNAUTHORIZED =
      "{\"error\":{\"message\":\"unauthorized\",\"type\":\"invalid_request_error\","
          + "\"param\":null,\"code\":\"invalid_api_key\"}}";

  /**
   * The AIsolate UI roles by their exact names. Normalising every role instead would let any group
   * spelt {@code AIsolate_Admin} (Okta's {@code groups}) grant backend access. Developers are no
   * realm role: a space names its own.
   */
  private static final Map<String, String> AUTHORITIES =
      Map.of(
          "aisolate-admin", "ROLE_AISOLATE_ADMIN",
          "aisolate-auditor", "ROLE_AISOLATE_AUDITOR",
          "aisolate-audit-approver", "ROLE_AISOLATE_AUDIT_APPROVER");

  @Bean
  SecurityFilterChain apiSecurity(
      HttpSecurity http,
      IdentityProperties properties,
      OAuth2ResourceServerProperties resourceServer)
      throws Exception {
    requireAudience(resourceServer);
    String publicUrl = properties.publicUrl();
    String issuer = resourceServer.getJwt().getIssuerUri();
    AuthenticationEntryPoint unauthorized = unauthorized(publicUrl);
    return http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(csrf -> csrf.disable())
        .cors(Customizer.withDefaults())
        .authorizeHttpRequests(auth ->
            auth.requestMatchers(
                    // the management port's: the kubelet's and the scraper's, names and counts
                    // only
                    "/actuator/health/**",
                    "/actuator/prometheus",
                    // the backend's readiness on its own port, which the AIsolate UI probes
                    "/readyz",
                    "/.well-known/**")
                .permitAll()
                .anyRequest()
                .authenticated())
        .oauth2ResourceServer(oauth2 ->
            oauth2
                .jwt(jwt ->
                    jwt.jwtAuthenticationConverter(rolesFromClaimPath(properties.rolesClaim())))
                // The document names AIsolate (its public URL) and the customer's IdP: a
                // generic client learns where to send the user from here.
                .protectedResourceMetadata(metadata ->
                    metadata.protectedResourceMetadataCustomizer(doc ->
                        doc.resource(publicUrl)
                            .authorizationServer(issuer)
                            .tlsClientCertificateBoundAccessTokens(false)
                            .scope("aisolate")
                            .resourceName("AIsolate")))
                .authenticationEntryPoint(unauthorized))
        .build();
  }

  /**
   * The 401 of a request without a usable token, whatever the process: the challenge on every path,
   * and the body in the format its caller reads, OpenAI's on a gateway's paths, the problem
   * document everywhere else. Which body is chosen by the path alone: the status and the challenge,
   * what decides, are the same.
   */
  static AuthenticationEntryPoint unauthorized(String publicUrl) {
    String challenge = "Bearer resource_metadata=\"" + publicUrl + RESOURCE_METADATA_PATH + "\"";
    return (request, response, exception) -> {
      // Written directly: sendError() would dispatch to /error and run this entry point twice.
      response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
      // RFC 9728: tell generic clients where the discovery document is.
      response.setHeader("WWW-Authenticate", challenge);
      // JSON is UTF-8 (RFC 8259); a writer given no charset is ISO-8859-1 and says so in the header
      response.setCharacterEncoding(StandardCharsets.UTF_8.name());
      if (GATEWAY_PATHS.matches(request)) {
        response.setContentType("application/json");
        response.getWriter().write(OPENAI_UNAUTHORIZED);
      } else {
        response.setContentType("application/problem+json");
        response.getWriter().write(PROBLEM_UNAUTHORIZED);
      }
    };
  }

  /**
   * A token without a {@code sub} names nobody: refused while the token is validated, so the caller
   * gets 401 like any unusable token, not the 500 of a {@link Principal} that cannot be built.
   * Spring Boot adds every such bean to the resource server's decoder.
   */
  @Bean
  public static OAuth2TokenValidator<Jwt> subjectRequired() {
    return new JwtClaimValidator<>(
        JwtClaimNames.SUB, sub -> sub instanceof String subject && !subject.isBlank());
  }

  /**
   * A token issued to any other client of the organisation's IdP would otherwise be accepted: an
   * app whose properties lose the audience fails to start instead.
   */
  public static void requireAudience(OAuth2ResourceServerProperties resourceServer) {
    List<String> audiences = resourceServer.getJwt().getAudiences();
    if (audiences == null || audiences.stream().allMatch(String::isBlank)) {
      throw new IllegalStateException(
          "spring.security.oauth2.resourceserver.jwt.audiences is empty: tokens must be bound to"
              + " AIsolate's audience");
    }
  }

  /**
   * The AIsolate UI roles become Spring authorities, {@code aisolate-admin} -> {@code
   * ROLE_AISOLATE_ADMIN}, {@code aisolate-auditor} -> {@code ROLE_AISOLATE_AUDITOR} and {@code
   * aisolate-audit-approver} -> {@code ROLE_AISOLATE_AUDIT_APPROVER}; no other role becomes one.
   * The claim path is configuration, not IdP-specific code.
   */
  static Converter<Jwt, AbstractAuthenticationToken> rolesFromClaimPath(String rolesClaim) {
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(jwt ->
        Principal.roles(jwt.getClaims(), rolesClaim).stream()
            .map(AUTHORITIES::get)
            .filter(Objects::nonNull)
            .distinct()
            .<GrantedAuthority>map(SimpleGrantedAuthority::new)
            .toList());
    return converter;
  }

  @Bean
  CorsConfigurationSource corsConfigurationSource(IdentityProperties properties) {
    CorsConfiguration cors = new CorsConfiguration();
    // Any browser-based client may discover and call AIsolate; the token, not the origin,
    // decides.
    cors.setAllowedOriginPatterns(properties.cors().allowedOrigins());
    cors.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
    // If-Match: the AIsolate UI's saves name what their form was read at.
    cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "If-Match"));
    // The backend's answer to a save: whether the cluster took it, and for a draft why not; an
    // export's file name.
    cors.setExposedHeaders(
        List.of("AIsolate-Cluster", "AIsolate-Cluster-Reason", "Content-Disposition"));
    cors.setMaxAge(3600L);
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/v1/**", cors);
    source.registerCorsConfiguration("/.well-known/**", cors);
    // The AIsolate UI probes readiness from the browser to learn when AIsolate is back.
    source.registerCorsConfiguration("/readyz", cors);
    return source;
  }
}
