package com.reportix.aisolate.backend.infrastructure.security;

import com.reportix.aisolate.identity.SecurityConfig;
import java.time.Duration;
import java.util.List;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoderInitializationException;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

/**
 * Checks a person's token as the airlock pods admit it ({@code libs/identity} {@link
 * SecurityConfig} over Spring Boot's resource-server defaults): an RS256 signature from the users'
 * identity provider's keys, {@code iss} exactly its issuer, {@code aud} holding {@link #AUDIENCE},
 * {@code exp} and {@code nbf} with 60 seconds of skew, a non-blank {@code sub}. {@code
 * conformance/cases/admission/token.json} pins it, as it pins the pods.
 *
 * <p>The decoder is a field, never a bean: Spring Boot builds the API's decoder, for the operators'
 * tokens, only while no {@link JwtDecoder} bean exists, so a bean here would put the users'
 * identity provider in its place on the API (ArchitectureTest).
 */
@Component
public class UserTokens {

  /** The header a pod carries a person's token in, on the conversation's open alone. */
  public static final String HEADER = "AIsolate-User-Token";

  /** The audience a person's token must hold, as the pods require it. */
  public static final String AUDIENCE = "aisolate";

  /**
   * The pod waits three seconds for the open, two of them to connect, then goes on with an empty
   * conversation: a discovery or key fetch that outlasts it would hold an ingest port's thread for
   * nobody, up to Spring's default of 30 seconds each.
   */
  private static final Duration KEYS_CONNECT_TIMEOUT = Duration.ofSeconds(2);

  private static final Duration KEYS_READ_TIMEOUT = Duration.ofSeconds(3);

  private final JwtDecoder decoder;

  public UserTokens(UsersIdentityProperties properties) {
    String issuer = properties.issuerUri();
    String jwkSetUri = properties.jwkSetUri();
    // the timestamps with 60 seconds of skew, the typ header and a certificate-bound token's
    // certificate come with Spring Security's defaults, as on the pods
    OAuth2TokenValidator<Jwt> checks =
        JwtValidators.createDefaultWithValidators(
            List.of(
                new JwtIssuerValidator(issuer),
                new JwtAudienceValidator(AUDIENCE),
                SecurityConfig.subjectRequired()));
    // Built at the first token, as Spring Boot builds a decoder from an issuer: the discovery and
    // the keys are fetched then, so the backend starts while the provider is away, and a build
    // that failed is tried again at the next token.
    this.decoder =
        new SupplierJwtDecoder(() -> {
          NimbusJwtDecoder built =
              (StringUtils.hasText(jwkSetUri)
                      ? NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                      : NimbusJwtDecoder.withIssuerLocation(issuer))
                  .restOperations(keysClient())
                  // RS256 alone, as the token cases pin it: on discovery Spring would take every
                  // algorithm the issuer's keys allow
                  .jwsAlgorithm(SignatureAlgorithm.RS256)
                  .build();
          built.setJwtValidator(checks);
          return built;
        });
  }

  /**
   * The client of the discovery and the key fetches, within the pod's wait. The builder takes a
   * {@code RestOperations} alone, which Spring marks for removal; Spring Security's own default is
   * one too.
   */
  @SuppressWarnings("removal")
  private static RestTemplate keysClient() {
    SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
    requests.setConnectTimeout(KEYS_CONNECT_TIMEOUT);
    requests.setReadTimeout(KEYS_READ_TIMEOUT);
    return new RestTemplate(requests);
  }

  /**
   * The person: the token's sub.
   *
   * @throws UserTokenRefusedException no token, or one that fails any check; its message is "user
   *     token refused"
   * @throws IdentityProviderUnavailableException the issuer's keys cannot be fetched now
   */
  public String subject(String token) {
    if (token == null || token.isBlank()) {
      throw new UserTokenRefusedException();
    }
    try {
      return decoder.decode(token).getSubject();
    } catch (BadJwtException refused) {
      throw new UserTokenRefusedException();
    } catch (JwtException | JwtDecoderInitializationException unavailable) {
      // Spring's resource server draws the same line (JwtAuthenticationProvider): the decoder
      // throws any other failure for the keys, fetched or discovered, never for the token
      throw new IdentityProviderUnavailableException(unavailable);
    }
  }
}
