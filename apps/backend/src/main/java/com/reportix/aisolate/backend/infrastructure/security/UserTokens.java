package com.reportix.aisolate.backend.infrastructure.security;

import com.reportix.aisolate.identity.SecurityConfig;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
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
 * <p>A check waits {@link #WAIT} at most for the provider's keys, the discovery and the fetch
 * together, then answers that the provider is unavailable: it never queues behind the checks ahead
 * of it, however many wait on a provider that does not answer.
 *
 * <p>The decoder is a field, never a bean: Spring Boot builds the API's decoder, for the operators'
 * tokens, only while no {@link JwtDecoder} bean exists, so a bean here would put the users'
 * identity provider in its place on the API (ArchitectureTest).
 */
@Component
public class UserTokens {

  /**
   * The header a pod carries a person's token in, on the conversation's open and the person's
   * history alone.
   */
  public static final String HEADER = "AIsolate-User-Token";

  /** The audience a person's token must hold, as the pods require it. */
  public static final String AUDIENCE = "aisolate";

  /**
   * The most a check waits: the pod waits three seconds for the open, then goes on with an empty
   * conversation, so a check that outlasts it would answer nobody.
   */
  static final Duration WAIT = Duration.ofSeconds(3);

  /**
   * Each request to the provider's two addresses, within the check's own wait: a discovery or key
   * fetch that outlasted it would hold its thread for nobody, up to Spring's default of 30 seconds
   * each.
   */
  private static final Duration KEYS_CONNECT_TIMEOUT = Duration.ofSeconds(2);

  private static final Duration KEYS_READ_TIMEOUT = Duration.ofSeconds(3);

  private final Supplier<JwtDecoder> build;

  /**
   * One build at a time; a check whose wait ran out is interrupted while it waits here, so none
   * waits on after its caller has gone.
   */
  private final ReentrantLock building = new ReentrantLock();

  private volatile JwtDecoder decoder;

  /**
   * Each check on a thread of its own, which its caller waits for {@link #WAIT} and then
   * interrupts: a fetch that does not answer, or a lock it waits on, then holds no caller.
   */
  private final ExecutorService checks =
      Executors.newThreadPerTaskExecutor(
          Thread.ofVirtual().name("users-token-check-", 0).factory());

  public UserTokens(UsersIdentityProperties properties) {
    String issuer = properties.issuerUri();
    String jwkSetUri = properties.jwkSetUri();
    // the timestamps with 60 seconds of skew, the typ header and a certificate-bound token's
    // certificate come with Spring Security's defaults, as on the pods
    OAuth2TokenValidator<Jwt> validations =
        JwtValidators.createDefaultWithValidators(
            List.of(
                new JwtIssuerValidator(issuer),
                new JwtAudienceValidator(AUDIENCE),
                SecurityConfig.subjectRequired()));
    // Built at the first token, as Spring Boot builds a decoder from an issuer: the discovery and
    // the keys are fetched then, so the backend starts while the provider is away, and a build
    // that failed is tried again at the next token.
    this.build =
        () -> {
          NimbusJwtDecoder built =
              (StringUtils.hasText(jwkSetUri)
                      ? NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                      : NimbusJwtDecoder.withIssuerLocation(issuer))
                  .restOperations(keysClient())
                  // RS256 alone, as the token cases pin it: on discovery Spring would take every
                  // algorithm the issuer's keys allow
                  .jwsAlgorithm(SignatureAlgorithm.RS256)
                  .build();
          built.setJwtValidator(validations);
          return built;
        };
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
   * @throws IdentityProviderUnavailableException the issuer's keys cannot be had now, or not within
   *     {@link #WAIT}
   */
  public String subject(String token) {
    if (token == null || token.isBlank()) {
      throw new UserTokenRefusedException();
    }
    Future<String> check = checks.submit(() -> decoder().decode(token).getSubject());
    try {
      return check.get(WAIT.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException late) {
      check.cancel(true);
      throw new IdentityProviderUnavailableException(late);
    } catch (InterruptedException stopped) {
      check.cancel(true);
      Thread.currentThread().interrupt();
      throw new IdentityProviderUnavailableException(stopped);
    } catch (ExecutionException failed) {
      throw answer(failed.getCause());
    }
  }

  /**
   * Spring's resource server draws the same line (JwtAuthenticationProvider): the decoder throws
   * any other failure for the keys, fetched or discovered, never for the token.
   */
  private static RuntimeException answer(Throwable failure) {
    if (failure instanceof BadJwtException) {
      return new UserTokenRefusedException();
    }
    if (failure instanceof JwtException || failure instanceof JwtDecoderInitializationException) {
      return new IdentityProviderUnavailableException(failure);
    }
    if (failure instanceof RuntimeException fault) {
      return fault;
    }
    if (failure instanceof Error error) {
      throw error;
    }
    // the check throws nothing checked but its interruption, which comes only once its caller has
    // gone; the class alone, as for every failure of the fetch
    return new IllegalStateException(failure.getClass().getSimpleName());
  }

  /**
   * The decoder, built at the first check that needs it. A build that failed is wrapped as Spring's
   * {@code SupplierJwtDecoder} wraps it, and tried again by the next check.
   */
  private JwtDecoder decoder() throws InterruptedException {
    JwtDecoder built = decoder;
    if (built != null) {
      return built;
    }
    building.lockInterruptibly();
    try {
      if (decoder == null) {
        try {
          decoder = build.get();
        } catch (RuntimeException failed) {
          throw new JwtDecoderInitializationException(
              "the users' identity provider's decoder could not be built", failed);
        }
      }
      return decoder;
    } finally {
      building.unlock();
    }
  }
}
