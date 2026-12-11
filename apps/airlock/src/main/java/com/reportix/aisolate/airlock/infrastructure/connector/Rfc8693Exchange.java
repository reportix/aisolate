package com.reportix.aisolate.airlock.infrastructure.connector;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.reportix.aisolate.airlock.domain.connector.ConnectorError;
import com.reportix.aisolate.airlock.domain.connector.TokenExchange;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * The exchange of RFC 8693 at the identity provider's token endpoint (design section 5.3; Decisions
 * 5 and 6): the person's token for one meant for the tool server alone, the client authenticated by
 * {@code client_secret_basic}.
 *
 * <p>The person's token goes in the form alone and the secret in the {@code Authorization} header
 * alone, to the token endpoint alone: the pod's client follows no redirect. Neither, nor the
 * exchanged token nor a body of the identity provider's, reaches a log line or an exception: a
 * failure is logged once by its word, with no cause, since what the JDK's client and the JSON
 * reader throw quotes what they were given.
 */
@Slf4j
public final class Rfc8693Exchange implements TokenExchange {

  /** The identity provider's second, the connection and the discovery included. */
  public static final Duration LIMIT = Duration.ofSeconds(1);

  private static final String TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange";

  private static final String ACCESS_TOKEN = "urn:ietf:params:oauth:token-type:access_token";

  /**
   * A JWS in its compact form: three Base64URL parts, the signature's possibly empty. A token of
   * any other form is no token the connector can read, nor one it could put in a header.
   */
  private static final Pattern JWT =
      Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*");

  private static final Failed REFUSED = new Failed(ConnectorError.EXCHANGE_REFUSED);

  private static final Failed UNREACHABLE = new Failed(ConnectorError.EXCHANGE_UNREACHABLE);

  /** Each failure's line: its word, and nothing the identity provider said. */
  private static final String ENDED = "the connector's exchange ended {}";

  /** What the line of a token naming one of the pod's own audiences adds to its word. */
  private static final String NAMES_AISOLATE =
      ": the identity provider answered a token naming AIsolate's own audience, which the"
          + " connector never hands on: the realm puts that audience in the tokens it gives the"
          + " exchange's client";

  private final HttpClient http;
  private final TokenEndpoint endpoint;
  private final String authorization;
  private final String audience;
  private final Set<String> ownAudiences;
  private final Duration limit;
  private final JsonMapper json;

  /**
   * @param http the pod's one client, {@link ConnectorHttp#client()}: one that follows no redirect
   * @param clientId the client the tool server's block names, the pod's audience by default
   * @param audience the tool server's audience, always sent
   * @param ownAudiences the audiences the pod accepts: a token naming one is never handed on; at
   *     least one
   * @param limit {@link #LIMIT} in a pod
   * @throws IllegalArgumentException a client that follows redirects, no audience for the tool
   *     server, a limit that is not positive, or no audience the pod accepts; the message quotes
   *     nothing given
   */
  public Rfc8693Exchange(
      HttpClient http,
      TokenEndpoint endpoint,
      String clientId,
      String clientSecret,
      String audience,
      Set<String> ownAudiences,
      Duration limit,
      JsonMapper json) {
    if (http.followRedirects() != HttpClient.Redirect.NEVER) {
      // A Location would take the person's token and the secret to an address the install never
      // named
      throw new IllegalArgumentException("the connector's exchange's client follows no redirect");
    }
    if (audience == null || audience.isBlank()) {
      // Without it the identity provider answers a token naming every audience the client may ask
      // for, AIsolate's own among them (section 4.4)
      throw new IllegalArgumentException(
          "the connector's exchange needs the tool server's audience");
    }
    if (!limit.isPositive()) {
      throw new IllegalArgumentException("the connector's exchange needs a positive limit");
    }
    if (ownAudiences.isEmpty()) {
      // With none, a token naming AIsolate's own audience would be handed on unnoticed
      throw new IllegalArgumentException(
          "the connector's exchange needs the audiences the pod accepts");
    }
    this.http = http;
    this.endpoint = endpoint;
    this.authorization = "Basic " + basic(clientId, clientSecret);
    this.audience = audience;
    this.ownAudiences = Set.copyOf(ownAudiences);
    this.limit = limit;
    this.json = json;
  }

  @Override
  public Outcome exchange(String subjectToken) {
    long deadline = System.nanoTime() + limit.toNanos();
    Optional<URI> uri = endpoint.uri(limit);
    if (uri.isEmpty()) {
      return failed(UNREACHABLE);
    }
    Duration left = Duration.ofNanos(deadline - System.nanoTime());
    if (!left.isPositive()) {
      return failed(UNREACHABLE);
    }
    HttpRequest request;
    try {
      request =
          HttpRequest.newBuilder(uri.get())
              .timeout(left)
              .header("Content-Type", "application/x-www-form-urlencoded")
              .header("Accept", "application/json")
              .header("Authorization", authorization)
              .POST(HttpRequest.BodyPublishers.ofString(form(subjectToken)))
              .build();
    } catch (IllegalArgumentException refused) {
      // No cause: the JDK's client quotes the value it refuses
      return failed(UNREACHABLE);
    }
    return outcomeOf(ConnectorHttp.answered(http, request, left));
  }

  /** Decision 6: what the identity provider's answer comes to, a failure logged once. */
  private Outcome outcomeOf(HttpResponse<String> response) {
    if (response == null) {
      return failed(UNREACHABLE);
    }
    int status = response.statusCode();
    if (status == 400 || status == 401 || status == 403) {
      return failed(REFUSED);
    }
    if (status != 200 || response.body() == null) {
      // Any other status, or an answer past what is read of one
      return failed(UNREACHABLE);
    }
    JsonNode token;
    try {
      token = json.readTree(response.body()).path("access_token");
    } catch (JacksonException unreadable) {
      return failed(UNREACHABLE);
    }
    if (!token.isString() || !JWT.matcher(token.stringValue()).matches()) {
      return failed(UNREACHABLE);
    }
    JsonNode payload = payloadOf(token.stringValue());
    List<String> aud = audiencesOf(payload.path("aud"));
    Instant exp = instantOf(payload.path("exp"));
    if (aud == null || exp == null) {
      return failed(UNREACHABLE);
    }
    // A token an airlock would take could ask one as the person, from the tool server
    if (aud.stream().anyMatch(ownAudiences::contains)) {
      // A line of its own, so an admin sees that the realm gives the exchange's client such a
      // token: the identity provider's refusal and this one are not the same fault. Never the
      // token, its claims or the audiences
      log.warn(ENDED + NAMES_AISOLATE, REFUSED.error().json());
      return REFUSED;
    }
    if (!aud.contains(audience)) {
      return failed(REFUSED);
    }
    return new Exchanged(token.stringValue(), exp);
  }

  /**
   * The JWT's payload, its second part Base64URL-decoded, unverified: the token came from the
   * identity provider's endpoint, over the pod's own connection, in answer to its own request. A
   * missing node when it is no JSON object.
   */
  private JsonNode payloadOf(String jwt) {
    try {
      JsonNode payload = json.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]));
      return payload.isObject() ? payload : MissingNode.getInstance();
    } catch (IllegalArgumentException | JacksonException unreadable) {
      return MissingNode.getInstance();
    }
  }

  /** {@code aud}, one string or an array of them; null when it is neither. */
  private static List<String> audiencesOf(JsonNode aud) {
    if (aud.isString()) {
      return List.of(aud.stringValue());
    }
    if (!aud.isArray()) {
      return null;
    }
    List<String> audiences = new ArrayList<>();
    for (JsonNode one : aud) {
      if (!one.isString()) {
        return null;
      }
      audiences.add(one.stringValue());
    }
    return audiences;
  }

  /**
   * {@code exp}, a NumericDate: seconds, possibly with a fraction, which is dropped so that the
   * token is never taken to end later than it does; null when it is no number of an instant.
   */
  private static Instant instantOf(JsonNode exp) {
    if (!exp.isNumber()) {
      return null;
    }
    try {
      BigDecimal seconds = exp.decimalValue().setScale(0, RoundingMode.FLOOR);
      return Instant.ofEpochSecond(seconds.longValueExact());
    } catch (ArithmeticException | DateTimeException outOfRange) {
      return null;
    }
  }

  /** Section 5.3's five parameters, form-encoded, and no other. */
  private String form(String subjectToken) {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("grant_type", TOKEN_EXCHANGE);
    form.put("subject_token", subjectToken);
    form.put("subject_token_type", ACCESS_TOKEN);
    form.put("requested_token_type", ACCESS_TOKEN);
    form.put("audience", audience);
    return form.entrySet().stream()
        .map(parameter -> encoded(parameter.getKey()) + "=" + encoded(parameter.getValue()))
        .collect(Collectors.joining("&"));
  }

  /** RFC 6749 section 2.3.1: the id and the secret each form-encoded, joined by a colon. */
  private static String basic(String clientId, String clientSecret) {
    return Base64.getEncoder()
        .encodeToString((encoded(clientId) + ":" + encoded(clientSecret)).getBytes(UTF_8));
  }

  private static String encoded(String value) {
    return URLEncoder.encode(value, UTF_8);
  }

  /** A failure, logged once by its word alone. */
  private static Failed failed(Failed failure) {
    log.warn(ENDED, failure.error().json());
    return failure;
  }
}
