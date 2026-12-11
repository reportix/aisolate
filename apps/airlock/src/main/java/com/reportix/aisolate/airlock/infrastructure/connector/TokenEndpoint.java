package com.reportix.aisolate.airlock.infrastructure.connector;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Where the connector's exchange is sent (Decision 4): the address the install gives, or the one
 * the issuer's discovery document names, read at the first exchange and kept for the pod's life.
 */
public final class TokenEndpoint {

  private static final String DISCOVERY = "/.well-known/openid-configuration";

  private final URI issuer;
  private final HttpClient http;
  private final JsonMapper json;
  private volatile URI known;

  private TokenEndpoint(URI known, URI issuer, HttpClient http, JsonMapper json) {
    this.known = known;
    this.issuer = issuer;
    this.http = http;
    this.json = json;
  }

  /**
   * The address the install gives ({@code AISOLATE_CONNECTOR_TOKEN_URI}).
   *
   * @throws IllegalArgumentException it is no absolute http or https address; the message does not
   *     quote it
   */
  public static TokenEndpoint given(URI tokenUri) {
    if (!isWebAddress(tokenUri)) {
      throw new IllegalArgumentException("a token endpoint is an absolute http or https address");
    }
    return new TokenEndpoint(tokenUri, null, null, null);
  }

  /**
   * Reads {@code token_endpoint} from {@code <issuer>/.well-known/openid-configuration} once; asks
   * again after a failure.
   *
   * @param http the pod's one client, {@link ConnectorHttp#client()}: one that follows no redirect
   * @throws IllegalArgumentException the issuer is no absolute http or https address, or the client
   *     follows redirects
   */
  public static TokenEndpoint discovered(URI issuer, HttpClient http, JsonMapper json) {
    if (http.followRedirects() != HttpClient.Redirect.NEVER) {
      // A Location would have the document, and so the address the person's token and the secret
      // go to, read from wherever it names
      throw new IllegalArgumentException("a discovery's client follows no redirect");
    }
    if (!isWebAddress(issuer)) {
      throw new IllegalArgumentException("an issuer is an absolute http or https address");
    }
    return new TokenEndpoint(null, issuer, http, json);
  }

  /**
   * Empty when it could not be had within the time left. Two requests that find it unread may each
   * read it: either answer is the same document's, and neither waits on the other.
   */
  Optional<URI> uri(Duration within) {
    URI read = known;
    if (read != null) {
      return Optional.of(read);
    }
    Optional<URI> discovered = discover(within);
    discovered.ifPresent(uri -> known = uri);
    return discovered;
  }

  private Optional<URI> discover(Duration within) {
    if (!within.isPositive()) {
      return Optional.empty();
    }
    String base = issuer.toString();
    HttpRequest request;
    try {
      request =
          HttpRequest.newBuilder(
                  URI.create(
                      (base.endsWith("/") ? base.substring(0, base.length() - 1) : base)
                          + DISCOVERY))
              .timeout(within)
              .header("Accept", "application/json")
              .GET()
              .build();
    } catch (IllegalArgumentException unusable) {
      return Optional.empty();
    }
    HttpResponse<String> response = ConnectorHttp.answered(http, request, within);
    if (response == null || response.statusCode() != 200 || response.body() == null) {
      // None in time, another status, or a document past what is read of one
      return Optional.empty();
    }
    JsonNode endpoint;
    try {
      endpoint = json.readTree(response.body()).path("token_endpoint");
    } catch (JacksonException unreadable) {
      return Optional.empty();
    }
    if (!endpoint.isString()) {
      return Optional.empty();
    }
    URI uri;
    try {
      uri = new URI(endpoint.stringValue());
    } catch (URISyntaxException notAnAddress) {
      return Optional.empty();
    }
    // An https issuer's document naming an http endpoint would have the secret and the person's
    // token sent in clear
    return isWebAddress(uri) && (isHttps(uri) || sameScheme(uri, issuer))
        ? Optional.of(uri)
        : Optional.empty();
  }

  private static boolean isWebAddress(URI uri) {
    return uri != null
        && uri.isAbsolute()
        && uri.getHost() != null
        && ("http".equalsIgnoreCase(uri.getScheme()) || isHttps(uri));
  }

  private static boolean isHttps(URI uri) {
    return "https".equalsIgnoreCase(uri.getScheme());
  }

  private static boolean sameScheme(URI uri, URI other) {
    return uri.getScheme().equalsIgnoreCase(other.getScheme());
  }
}
