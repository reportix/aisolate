package com.reportix.aisolate.backend.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.JWSSigner;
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
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/admission/token.json} against the backend's check of a person's token:
 * the cases the pods' resource server passes, on a {@link UserTokens} pointed at a JWKS this test
 * serves as the issuer's. A token a pod answers 401 is refused; one a pod lets on is its {@code
 * sub}. The 401's header and body are the pods' answer, which this check does not give.
 */
class UserTokenConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Set<String> TIMES = Set.of("iat", "exp", "nbf");

  private static final RSAKey ISSUER_KEY = rsaKey();
  private static final RSAKey OTHER_KEY = rsaKey();
  private static final JsonNode FILE = read();

  private static HttpServer issuer;
  private static UserTokens userTokens;

  @BeforeAll
  static void serveTheIssuersKeys() throws IOException {
    // UserTokens takes no audience: it requires its own, which the cases must carry
    assertThat(FILE.path("audience").asString())
        .as("the cases' audience is the one UserTokens requires")
        .isEqualTo(UserTokens.AUDIENCE);
    issuer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    byte[] jwks = new JWKSet(ISSUER_KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
    issuer.createContext(
        "/certs",
        exchange -> {
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, jwks.length);
          exchange.getResponseBody().write(jwks);
          exchange.close();
        });
    issuer.start();
    userTokens =
        new UserTokens(
            new UsersIdentityProperties(
                FILE.path("issuer").asString(),
                "http://127.0.0.1:" + issuer.getAddress().getPort() + "/certs"));
  }

  @AfterAll
  static void stopServing() {
    issuer.stop(0);
  }

  static Stream<Arguments> cases() {
    List<Arguments> cases = new ArrayList<>();
    FILE.path("cases").forEach(c -> cases.add(arguments(named(c.path("id").asString(), c))));
    return cases.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenBearer_whenChecked_thenItsSubOrRefused(JsonNode token) throws Exception {
    // Arrange
    Map<String, Object> claims = claims(token);
    String bearer = bearer(token, claims);

    // Act
    AtomicReference<String> subject = new AtomicReference<>();
    Throwable refusal = catchThrowable(() -> subject.set(userTokens.subject(bearer)));

    // Assert
    if (token.path("expect").isString()) {
      assertThat(token.path("expect").asString()).isEqualTo("valid");
      assertThat(refusal).isNull();
      assertThat(subject.get()).isEqualTo(claims.get("sub"));
    } else {
      assertThat(token.path("expect").asInt()).isEqualTo(401);
      assertThat(refusal)
          .isExactlyInstanceOf(UserTokenRefusedException.class)
          .hasMessage("user token refused");
      for (Throwable cause = refusal; bearer != null && cause != null; cause = cause.getCause()) {
        assertThat(String.valueOf(cause.getMessage()).contains(bearer))
            .as("the token in a cause's message")
            .isFalse();
      }
    }
  }

  /** The case's claims merged over the base ones, its times made absolute. */
  private static Map<String, Object> claims(JsonNode token) {
    Map<String, Object> claims =
        JSON.treeToValue(
            FILE.path("base_claims"), new TypeReference<LinkedHashMap<String, Object>>() {});
    token
        .path("claims")
        .properties()
        .forEach(claim -> {
          if (claim.getValue().isNull()) {
            claims.remove(claim.getKey());
          } else {
            claims.put(claim.getKey(), JSON.treeToValue(claim.getValue(), Object.class));
          }
        });
    long now = Instant.now().getEpochSecond();
    TIMES.forEach(name -> {
      if (claims.get(name) instanceof Number relative) {
        claims.put(name, now + relative.longValue());
      }
    });
    return claims;
  }

  /** The case's bearer value; null for no token at all. */
  private static String bearer(JsonNode token, Map<String, Object> claims) throws Exception {
    if (token.has("raw")) {
      return token.path("raw").asString();
    }
    if (token.path("signed_by").isNull()) {
      return null;
    }
    Payload payload = new Payload(claims);
    return switch (token.path("signed_by").asString()) {
      case "issuer_key" -> rs256(payload, new RSASSASigner(ISSUER_KEY));
      case "other_key" -> rs256(payload, new RSASSASigner(OTHER_KEY));
      case "none" -> new PlainObject(new PlainHeader(), payload).serialize();
      case "hs256_public" -> {
        JWSObject jws =
            new JWSObject(
                new JWSHeader.Builder(JWSAlgorithm.HS256).keyID("conformance").build(), payload);
        jws.sign(new MACSigner(ISSUER_KEY.toRSAPublicKey().getEncoded()));
        yield jws.serialize();
      }
      default ->
          throw new IllegalArgumentException(
              "unknown signed_by: " + token.path("signed_by").asString());
    };
  }

  private static String rs256(Payload payload, JWSSigner signer) throws Exception {
    JWSObject jws =
        new JWSObject(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("conformance").build(), payload);
    jws.sign(signer);
    return jws.serialize();
  }

  private static RSAKey rsaKey() {
    try {
      // Both under the same kid: only the signature tells them apart.
      return new RSAKeyGenerator(2048).keyID("conformance").generate();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static JsonNode read() {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(cases, "admission", "token.json").toFile());
  }
}
