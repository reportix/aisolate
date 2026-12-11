package com.reportix.aisolate.airlock.support;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An issuer of the test's own: its JWKS served on 127.0.0.1, and tokens signed with its key for any
 * claims. Unlike the shared Keycloak, it gives one person a new token with other roles, as their
 * identity provider does when an admin takes a role away.
 */
public final class TestIssuer implements AutoCloseable {

  /**
   * The issuer the pod is configured with; nothing is fetched from it, the JWKS is served apart.
   */
  public static final String ISSUER = "http://issuer.test/realms/acme";

  private final RSAKey key;
  private final HttpServer server;

  private TestIssuer(RSAKey key, HttpServer server) {
    this.key = key;
    this.server = server;
  }

  public static TestIssuer start() {
    try {
      RSAKey key = new RSAKeyGenerator(2048).keyID("test-issuer").generate();
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      byte[] jwks = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
      server.createContext(
          "/certs",
          exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, jwks.length);
            exchange.getResponseBody().write(jwks);
            exchange.close();
          });
      server.start();
      return new TestIssuer(key, server);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The pod's resource-server settings for this issuer, as a test applies them. */
  public List<String> properties() {
    return List.of(
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=" + ISSUER,
        "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=" + jwkSetUri());
  }

  /** Where its keys are served. */
  public String jwkSetUri() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/certs";
  }

  /**
   * A person's token: {@code sub}, {@code email}, {@code azp} and their roles at {@code
   * realm_access.roles}, issued now for an hour, to AIsolate's audience.
   */
  public String person(String sub, String email, String azp, List<String> roles) {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("sub", sub);
    claims.put("email", email);
    claims.put("azp", azp);
    claims.put("realm_access", Map.of("roles", roles));
    return token(claims);
  }

  /** Signed with the issuer's key, {@code iss}, {@code aud}, {@code iat} and {@code exp} added. */
  public String token(Map<String, Object> claims) {
    Map<String, Object> all = new LinkedHashMap<>(claims);
    long now = Instant.now().getEpochSecond();
    all.put("iss", ISSUER);
    all.put("aud", "aisolate");
    all.put("iat", now);
    all.put("exp", now + 3600);
    return signed(null, all);
  }

  /**
   * Exactly these claims, nothing added, signed with the issuer's key: a token a check must refuse
   * for its type or its times alone.
   *
   * @param type the header's {@code typ}; null for none
   */
  public String signed(JOSEObjectType type, Map<String, Object> claims) {
    try {
      JWSObject jws =
          new JWSObject(
              new JWSHeader.Builder(JWSAlgorithm.RS256).type(type).keyID(key.getKeyID()).build(),
              new Payload(claims));
      jws.sign(new RSASSASigner(key));
      return jws.serialize();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
