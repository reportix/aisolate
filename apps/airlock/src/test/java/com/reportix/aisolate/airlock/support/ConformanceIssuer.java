package com.reportix.aisolate.airlock.support;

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
import java.util.Map;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

/**
 * The issuer a conformance runner signs its cases' claims with: an RSA key of its own, its JWKS
 * served on 127.0.0.1, once for every context the runner starts.
 */
public final class ConformanceIssuer {

  private final RSAKey key;
  private final String jwksUrl;

  private ConformanceIssuer(RSAKey key, String jwksUrl) {
    this.key = key;
    this.jwksUrl = jwksUrl;
  }

  public static ConformanceIssuer start() {
    RSAKey key;
    try {
      key = new RSAKeyGenerator(2048).keyID("conformance").generate();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
    try {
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
      return new ConformanceIssuer(
          key, "http://127.0.0.1:" + server.getAddress().getPort() + "/certs");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Where the pod reads the issuer's keys. */
  public String jwksUrl() {
    return jwksUrl;
  }

  /**
   * A case's claims, with the file's issuer and audience, issued now for five minutes, signed.
   *
   * @param token the case file's {@code token}: {@code issuer} and {@code audience}
   */
  public String bearer(JsonNode claims, JsonNode token) {
    Map<String, Object> payload =
        ConformanceAsserts.JSON.treeToValue(
            claims, new TypeReference<LinkedHashMap<String, Object>>() {});
    long now = Instant.now().getEpochSecond();
    payload.put("iss", token.path("issuer").asString());
    payload.put("aud", token.path("audience").asString());
    payload.put("iat", now);
    payload.put("exp", now + 300);
    try {
      JWSObject jws =
          new JWSObject(
              new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("conformance").build(),
              new Payload(payload));
      jws.sign(new RSASSASigner(key));
      return jws.serialize();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
