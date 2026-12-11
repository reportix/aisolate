package com.reportix.aisolate.airlock.infrastructure.connector;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.connector.ConnectorError;
import com.reportix.aisolate.airlock.domain.connector.TokenExchange.Exchanged;
import com.reportix.aisolate.airlock.domain.connector.TokenExchange.Failed;
import com.reportix.aisolate.airlock.domain.connector.TokenExchange.Outcome;
import com.reportix.aisolate.airlock.support.TokenEndpointStub;
import com.reportix.aisolate.airlock.support.TokenEndpointStub.Received;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

/**
 * The connector's exchange (RFC 8693, design section 5.3; Decisions 4 to 6): what it sends, what
 * each answer of the identity provider comes to, how long it waits, how the token endpoint is
 * discovered, and what never reaches a log line. Driven over real sockets with the pod's own client
 * against a stub that answers as each test sets. No test shows a token or the secret: they are
 * compared, never asserted equal.
 */
@ExtendWith(OutputCaptureExtension.class)
class Rfc8693ExchangeTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The person's token, as the lending entry received it. */
  private static final String SUBJECT = "eyJhbGciOiJSUzI1NiJ9.the-persons-token.c2lnbmF0dXJl";

  /** A client id and a secret that form-encoding changes, so that a test sees it applied. */
  private static final String CLIENT_ID = "aisolate:connector";

  private static final String SECRET = "the exchange's secret+/=é";

  /** The tool server's audience. */
  private static final String AUDIENCE = "archive-api";

  /** The audiences the pod itself accepts, which an exchanged token must never name. */
  private static final Set<String> OWN = Set.of("aisolate");

  /** The limit a test that waits gives in place of the second. */
  private static final Duration WAIT = Duration.ofMillis(200);

  /** In every body the stub answers, so that a log that quoted one would show it. */
  private static final String MARKER = "body-marker-5c0e1f";

  private static final String ACCESS_TOKEN = "urn:ietf:params:oauth:token-type:access_token";

  /** The exchanged token's own end, as its payload's exp. */
  private static final long EXP = 1_900_000_000L;

  /** A token for the tool server alone, the identity provider's answer to a good request. */
  private static final String ISSUED = issued("\"archive-api\"");

  private static final SpanContext SPAN =
      SpanContext.create(
          "4bf92f3577b34da6a3ce929d0e0e4736",
          "00f067aa0ba902b7",
          TraceFlags.getSampled(),
          TraceState.builder().put("vendor", "value").build());

  private TokenEndpointStub stub;

  @BeforeEach
  void startStub() {
    stub = TokenEndpointStub.start();
  }

  @AfterEach
  void stopStub() {
    stub.close();
  }

  @Test
  void givenAnExchange_whenSent_thenThePostHoldsTheFiveParametersAndNoOther() {
    // Arrange: a current span with baggage, which nothing sent to the identity provider carries
    stub.answer(200, tokenAnswer(ISSUED));
    Context current =
        Context.root()
            .with(Span.wrap(SPAN))
            .with(Baggage.builder().put("person", "pat@example.com").build());

    // Act
    try (Scope scope = current.makeCurrent()) {
      exchange().exchange(SUBJECT);
    }

    // Assert: section 5.3's five parameters and the client authenticated by client_secret_basic
    // (RFC 6749 2.3.1: each of the id and the secret form-encoded, then Base64)
    assertThat(stub.received()).hasSize(1);
    Received sent = stub.received().getFirst();
    assertThat(sent.method()).isEqualTo("POST");
    assertThat(sent.path()).isEqualTo(TokenEndpointStub.TOKEN_PATH);
    assertThat(sent.parameterNames())
        .containsExactlyInAnyOrder(
            "grant_type",
            "subject_token",
            "subject_token_type",
            "requested_token_type",
            "audience");
    assertThat(sent.holds("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange"))
        .as("grant_type is the token exchange")
        .isTrue();
    assertThat(sent.holds("subject_token", SUBJECT))
        .as("subject_token is the person's token as received")
        .isTrue();
    assertThat(sent.holds("subject_token_type", ACCESS_TOKEN))
        .as("subject_token_type is an access token")
        .isTrue();
    assertThat(sent.holds("requested_token_type", ACCESS_TOKEN))
        .as("requested_token_type is an access token")
        .isTrue();
    assertThat(sent.audience()).isEqualTo(AUDIENCE);
    assertThat(sent.authorizedAs("Basic " + basic(CLIENT_ID, SECRET)))
        .as("Authorization is Basic of the form-encoded id and secret")
        .isTrue();
    assertThat(sent.header("Content-Type")).isEqualTo("application/x-www-form-urlencoded");
    assertThat(sent.header("Accept")).isEqualTo("application/json");
    assertThat(sent.headerNames())
        .noneMatch(name -> name.startsWith("aisolate-"))
        .doesNotContain("traceparent", "tracestate", "baggage");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"\"archive-api\"", "[\"archive-api\"]", "[\"archive-api\",\"ledger-api\"]"})
  void givenA200WithATokenForTheAudience_whenExchanged_thenExchangedWithItsExp(String aud) {
    // Arrange
    String issued = issued(aud);
    stub.answer(200, tokenAnswer(issued));

    // Act
    Outcome outcome = exchange().exchange(SUBJECT);

    // Assert
    assertThat(outcome).isInstanceOf(Exchanged.class);
    Exchanged exchanged = (Exchanged) outcome;
    assertThat(exchanged.token().equals(issued)).as("the token is the one issued").isTrue();
    assertThat(exchanged.expiresAt()).isEqualTo(Instant.ofEpochSecond(EXP));
  }

  @ParameterizedTest
  @ValueSource(strings = {"[\"archive-api\",\"aisolate\"]", "\"aisolate\"", "[\"aisolate\"]"})
  void givenA200WhoseTokenNamesAnAudienceThePodAccepts_whenExchanged_thenExchangeRefused(
      String aud) {
    // Arrange: a token an airlock would take, which a tool server could ask one with as the person
    stub.answer(200, tokenAnswer(issued(aud)));

    // Act
    Outcome outcome = exchange().exchange(SUBJECT);

    // Assert
    assertThat(outcome).isEqualTo(new Failed(ConnectorError.EXCHANGE_REFUSED));
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"ledger-api\"", "[\"ledger-api\",\"other-api\"]", "[]"})
  void givenA200WhoseTokenDoesNotNameTheToolServer_whenExchanged_thenExchangeRefused(String aud) {
    // Arrange
    stub.answer(200, tokenAnswer(issued(aud)));

    // Act
    Outcome outcome = exchange().exchange(SUBJECT);

    // Assert
    assertThat(outcome).isEqualTo(new Failed(ConnectorError.EXCHANGE_REFUSED));
  }

  static Stream<Arguments> refusalsAndTheirLine() {
    return Stream.of(
        arguments(
            named(
                "a token naming the tool server and AIsolate",
                (Consumer<TokenEndpointStub>)
                    stub ->
                        stub.answer(200, tokenAnswer(issued("[\"archive-api\",\"aisolate\"]")))),
            true),
        arguments(
            named(
                "a token naming AIsolate alone",
                (Consumer<TokenEndpointStub>)
                    stub -> stub.answer(200, tokenAnswer(issued("\"aisolate\"")))),
            true),
        arguments(
            named(
                "a token naming another tool server",
                (Consumer<TokenEndpointStub>)
                    stub -> stub.answer(200, tokenAnswer(issued("\"ledger-api\"")))),
            false),
        arguments(
            named(
                "the identity provider's 400",
                (Consumer<TokenEndpointStub>)
                    stub -> stub.answer(400, "{\"error\":\"invalid_grant\"}")),
            false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusalsAndTheirLine")
  void givenARefusal_whenExchanged_thenALineOfItsOwnExactlyWhenTheTokenNamesAIsolate(
      Consumer<TokenEndpointStub> answer, boolean namesAisolate, CapturedOutput log) {
    // Arrange
    answer.accept(stub);

    // Act
    Outcome outcome = exchange().exchange(SUBJECT);

    // Assert: refused alike, but an admin can tell a realm that gives the connector's client a
    // token an airlock would take; the line names no token, no claim and no audience
    assertThat(outcome).isEqualTo(new Failed(ConnectorError.EXCHANGE_REFUSED));
    String all = log.getAll();
    assertThat(all.contains("the connector's exchange ended exchange_refused"))
        .as("the failure, by its word")
        .isTrue();
    assertThat(all.contains("a token naming AIsolate's own audience"))
        .as("the line of its own")
        .isEqualTo(namesAisolate);
    assertThat(all.contains(SUBJECT) || all.contains("ledger-api") || all.contains("\"aisolate"))
        .as("a token or an audience in the log")
        .isFalse();
  }

  static Stream<Arguments> refusals() {
    return Stream.of(400, 401, 403)
        .map(status ->
            arguments(
                named(
                    "a " + status,
                    (Consumer<TokenEndpointStub>)
                        stub ->
                            stub.answer(
                                status,
                                "{\"error\":\"invalid_grant\",\"error_description\":\""
                                    + MARKER
                                    + " "
                                    + SUBJECT
                                    + "\"}"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusals")
  void givenARefusal_whenExchanged_thenExchangeRefused(Consumer<TokenEndpointStub> answer) {
    // Arrange
    answer.accept(stub);

    // Act
    Outcome outcome = exchange().exchange(SUBJECT);

    // Assert
    assertThat(outcome).isEqualTo(new Failed(ConnectorError.EXCHANGE_REFUSED));
  }

  static Stream<Arguments> answersThatAreNoToken() {
    return Stream.of(
        row("a 500", stub -> stub.answer(500, "text/plain", MARKER)),
        row("a 404", stub -> stub.answer(404, "text/html", "<p>" + MARKER + "</p>")),
        row(
            "a 302 to another address",
            stub -> stub.redirect(stub.issuer().resolve("/elsewhere?marker=" + MARKER))),
        row("a 200 that is no JSON", stub -> stub.answer(200, "text/html", "<p>" + MARKER)),
        row("a 200 that is no object", stub -> stub.answer(200, "[\"" + MARKER + "\"]")),
        row(
            "a 200 without access_token",
            stub -> stub.answer(200, "{\"token_type\":\"Bearer\",\"marker\":\"" + MARKER + "\"}")),
        row(
            "a 200 whose access_token is no string",
            stub -> stub.answer(200, "{\"access_token\":42}")),
        row(
            "a 200 whose token is no JWT",
            stub -> stub.answer(200, tokenAnswer("opaque-" + MARKER))),
        row(
            "a 200 whose token has a part that is no Base64URL",
            stub -> stub.answer(200, tokenAnswer("eyJhbGciOiJSUzI1NiJ9.not base64!.c2ln"))),
        row(
            "a 200 whose payload is no JSON",
            stub -> stub.answer(200, tokenAnswer(part("{}") + "." + part(MARKER) + ".c2ln"))),
        row(
            "a 200 whose payload has no numeric exp",
            stub ->
                stub.answer(200, tokenAnswer(jwt("{\"aud\":\"archive-api\",\"exp\":\"soon\"}")))),
        row(
            "a 200 whose payload has no exp",
            stub -> stub.answer(200, tokenAnswer(jwt("{\"aud\":\"archive-api\"}")))),
        row(
            "a 200 whose payload has no aud",
            stub -> stub.answer(200, tokenAnswer(jwt("{\"exp\":" + EXP + "}")))),
        row(
            "a 200 past 64 KiB, a token for the audience in it",
            stub -> stub.answer(200, padded(tokenAnswer(ISSUED)))),
        row(
            "a 200 whose aud is no audience",
            stub ->
                stub.answer(
                    200, tokenAnswer(jwt("{\"aud\":[\"archive-api\",7],\"exp\":" + EXP + "}")))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answersThatAreNoToken")
  void givenAnAnswerThatIsNoToken_whenExchanged_thenExchangeUnreachable(
      Consumer<TokenEndpointStub> answer) {
    // Arrange
    answer.accept(stub);

    // Act
    Outcome outcome = exchange().exchange(SUBJECT);

    // Assert: one request, at the token endpoint; a redirect's address is never asked, so the
    // person's token and the secret go nowhere else
    assertThat(outcome).isEqualTo(new Failed(ConnectorError.EXCHANGE_UNREACHABLE));
    assertThat(stub.received()).hasSize(1).allMatch(Received::isTokenRequest);
  }

  @Test
  void
      givenAnIdentityProviderThatDoesNotAnswerInTime_whenExchanged_thenExchangeUnreachableWithinTheLimit() {
    // Arrange
    stub.delay(Duration.ofSeconds(5)).answer(200, tokenAnswer(ISSUED));
    Rfc8693Exchange exchange = exchange(TokenEndpoint.given(stub.tokenUri()), WAIT);
    long start = System.nanoTime();

    // Act
    Outcome outcome = exchange.exchange(SUBJECT);

    // Assert
    Duration took = Duration.ofNanos(System.nanoTime() - start);
    assertThat(outcome).isEqualTo(new Failed(ConnectorError.EXCHANGE_UNREACHABLE));
    assertThat(took).isLessThan(WAIT.plus(Duration.ofMillis(200)));
  }

  @Test
  void givenNoListener_whenExchanged_thenExchangeUnreachable() {
    // Arrange
    TokenEndpoint nowhere =
        TokenEndpoint.given(refusedPort().resolve(TokenEndpointStub.TOKEN_PATH));

    // Act
    Outcome outcome = exchange(nowhere, Rfc8693Exchange.LIMIT).exchange(SUBJECT);

    // Assert
    assertThat(outcome).isEqualTo(new Failed(ConnectorError.EXCHANGE_UNREACHABLE));
  }

  @Test
  void
      givenAnIssuer_whenTheEndpointIsDiscovered_thenItsTokenEndpointIsUsedAndDiscoveryIsAskedOnce() {
    // Arrange
    stub.answer(200, tokenAnswer(ISSUED));
    Rfc8693Exchange exchange = exchange(discovered(), Rfc8693Exchange.LIMIT);

    // Act
    Outcome first = exchange.exchange(SUBJECT);
    Outcome second = exchange.exchange(SUBJECT);

    // Assert: the endpoint is read once and kept for the pod's life
    assertThat(first).isInstanceOf(Exchanged.class);
    assertThat(second).isInstanceOf(Exchanged.class);
    assertThat(stub.discoveries()).hasSize(1);
    assertThat(stub.tokenRequests()).hasSize(2);
  }

  static Stream<Arguments> failedDiscoveries() {
    return Stream.of(
        row("a 500", stub -> stub.discovery(500, "{\"marker\":\"" + MARKER + "\"}")),
        row("a 200 that is no JSON", stub -> stub.discovery(200, "<p>" + MARKER)),
        row(
            "a 200 without token_endpoint",
            stub -> stub.discovery(200, "{\"issuer\":\"" + stub.issuer() + "\"}")),
        row(
            "a 200 whose token_endpoint is relative",
            stub -> stub.discovery(200, "{\"token_endpoint\":\"/token\"}")),
        row(
            "a 200 whose token_endpoint is no URI",
            stub -> stub.discovery(200, "{\"token_endpoint\":\"http://a host/" + MARKER + "\"}")),
        row(
            "a 200 whose token_endpoint is of no web scheme",
            stub -> stub.discovery(200, "{\"token_endpoint\":\"ftp://127.0.0.1/token\"}")),
        row(
            "a 200 past 64 KiB, naming the token endpoint",
            stub ->
                stub.discovery(
                    200,
                    padded(
                        "{\"issuer\":\""
                            + stub.issuer()
                            + "\",\"token_endpoint\":\""
                            + stub.tokenUri()
                            + "\"}"))),
        row(
            "a 302 to another address",
            stub ->
                stub.discoveryRedirect(
                    stub.issuer().resolve("/elsewhere" + TokenEndpointStub.DISCOVERY_PATH))),
        row("no answer within the limit", stub -> stub.delay(Duration.ofSeconds(5))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("failedDiscoveries")
  void givenADiscoveryThatFails_whenExchangedTwice_thenUnreachableThenAskedAgain(
      Consumer<TokenEndpointStub> discovery) {
    // Arrange
    stub.answer(200, tokenAnswer(ISSUED));
    discovery.accept(stub);
    Rfc8693Exchange exchange = exchange(discovered(), WAIT);

    // Act: the identity provider recovers between the two
    Outcome first = exchange.exchange(SUBJECT);
    stub.delay(Duration.ZERO).discoveryNamingItself();
    Outcome second = exchange.exchange(SUBJECT);

    // Assert: a failure is not kept, so the next request asks again; nothing is asked anywhere
    // else, a redirect's address included
    assertThat(first).isEqualTo(new Failed(ConnectorError.EXCHANGE_UNREACHABLE));
    assertThat(second).isInstanceOf(Exchanged.class);
    assertThat(stub.discoveries()).hasSize(2);
    assertThat(stub.tokenRequests()).hasSize(1);
    assertThat(stub.requests()).isEqualTo(3);
  }

  @Test
  void givenADiscoveredEndpointOfAnotherScheme_whenExchanged_thenExchangeUnreachable() {
    // Arrange: an https issuer whose document names a plain http endpoint, which would carry the
    // secret and the person's token in clear
    URI issuer = URI.create("https://idp.example.test");
    stub.answer(200, tokenAnswer(ISSUED))
        .discovery(
            200, "{\"issuer\":\"" + issuer + "\",\"token_endpoint\":\"" + stub.tokenUri() + "\"}");
    HttpClient http = stub.clientStandingFor(issuer, ConnectorHttp.client());
    TokenEndpoint endpoint = TokenEndpoint.discovered(issuer, http, JSON);

    // Act
    Outcome outcome =
        new Rfc8693Exchange(
                http, endpoint, CLIENT_ID, SECRET, AUDIENCE, OWN, Rfc8693Exchange.LIMIT, JSON)
            .exchange(SUBJECT);

    // Assert: the document was read, and nothing was sent where it pointed
    assertThat(outcome).isEqualTo(new Failed(ConnectorError.EXCHANGE_UNREACHABLE));
    assertThat(stub.discoveries()).hasSize(1);
    assertThat(stub.tokenRequests()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = HttpClient.Redirect.class,
      names = {"NORMAL", "ALWAYS"})
  void givenAClientThatFollowsRedirects_whenTheExchangeIsMade_thenRefused(
      HttpClient.Redirect redirect) {
    // Arrange: a client that would take the person's token and the secret wherever a Location
    // names
    HttpClient following = HttpClient.newBuilder().followRedirects(redirect).build();

    // Act
    Throwable thrown =
        catchThrowable(() ->
            new Rfc8693Exchange(
                following,
                TokenEndpoint.given(stub.tokenUri()),
                CLIENT_ID,
                SECRET,
                AUDIENCE,
                OWN,
                Rfc8693Exchange.LIMIT,
                JSON));

    // Assert
    assertThat(thrown)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("the connector's exchange's client follows no redirect");
  }

  @ParameterizedTest
  @EnumSource(
      value = HttpClient.Redirect.class,
      names = {"NORMAL", "ALWAYS"})
  void givenAClientThatFollowsRedirects_whenTheDiscoveryIsMade_thenRefused(
      HttpClient.Redirect redirect) {
    // Arrange: a document read through it could be any address's
    HttpClient following = HttpClient.newBuilder().followRedirects(redirect).build();

    // Act
    Throwable thrown =
        catchThrowable(() -> TokenEndpoint.discovered(stub.issuer(), following, JSON));

    // Assert
    assertThat(thrown)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("a discovery's client follows no redirect");
  }

  @Test
  void givenNoAudienceThePodAccepts_whenMade_thenRefused() {
    // Act: with none, a token naming AIsolate's own audience would be handed on unnoticed
    Throwable thrown =
        catchThrowable(() ->
            new Rfc8693Exchange(
                ConnectorHttp.client(),
                TokenEndpoint.given(stub.tokenUri()),
                CLIENT_ID,
                SECRET,
                AUDIENCE,
                Set.of(),
                Rfc8693Exchange.LIMIT,
                JSON));

    // Assert: the secret is in no message
    assertThat(thrown)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("the connector's exchange needs the audiences the pod accepts");
  }

  @Test
  void givenEveryCaseAbove_whenTheirLogIsRead_thenItHoldsNoTokenSecretOrBody(CapturedOutput log) {
    // Arrange: every answer above, and one that quotes what the request carried
    List<Consumer<TokenEndpointStub>> answers = new ArrayList<>();
    Stream.of(refusals(), answersThatAreNoToken())
        .flatMap(rows -> rows)
        .map(Rfc8693ExchangeTest::setup)
        .forEach(answers::add);
    answers.add(
        stub -> stub.answer(400, "{\"error\":\"" + SUBJECT + " " + SECRET + " " + MARKER + "\"}"));
    answers.add(stub -> stub.answer(500, "text/plain", basic(CLIENT_ID, SECRET) + " " + MARKER));
    for (String aud : List.of("\"aisolate\"", "\"ledger-api\"")) {
      answers.add(stub -> stub.answer(200, tokenAnswer(issued(aud))));
    }
    List<Outcome> outcomes = new ArrayList<>();

    // Act
    for (Consumer<TokenEndpointStub> answer : answers) {
      answer.accept(stub);
      outcomes.add(exchange().exchange(SUBJECT));
    }
    stub.answer(200, tokenAnswer(ISSUED)).delay(Duration.ofSeconds(5));
    outcomes.add(exchange(TokenEndpoint.given(stub.tokenUri()), WAIT).exchange(SUBJECT));
    stub.delay(Duration.ZERO);
    outcomes.add(
        exchange(TokenEndpoint.given(refusedPort().resolve("/token")), WAIT).exchange(SUBJECT));
    for (Arguments row : failedDiscoveries().toList()) {
      stub.discoveryNamingItself().delay(Duration.ZERO);
      setup(row).accept(stub);
      outcomes.add(exchange(discovered(), WAIT).exchange(SUBJECT));
    }
    stub.delay(Duration.ZERO).discoveryNamingItself().answer(200, tokenAnswer(ISSUED));
    outcomes.add(exchange().exchange(SUBJECT));

    // Assert: nothing the request carried or an answer held is in the log, and each failure is one
    // line naming its word
    String all = log.getAll();
    for (String secret :
        List.of(
            SUBJECT,
            ISSUED,
            issued("\"aisolate\""),
            issued("\"ledger-api\""),
            SECRET,
            encoded(SECRET),
            basic(CLIENT_ID, SECRET),
            MARKER)) {
      assertThat(all.contains(secret)).as("the log holds a token, the secret or a body").isFalse();
    }
    List<String> logged =
        all.lines()
            .filter(line -> line.contains("the connector's exchange ended "))
            // The word alone, whatever the line says after it
            .map(line -> line.substring(line.indexOf("ended ") + "ended ".length()).split(":")[0])
            .map(String::strip)
            .toList();
    List<String> failed =
        outcomes.stream()
            .filter(Failed.class::isInstance)
            .map(outcome -> ((Failed) outcome).error().json())
            .toList();
    assertThat(failed)
        .hasSize(outcomes.size() - 1)
        .contains("exchange_refused", "exchange_unreachable");
    assertThat(logged).containsExactlyElementsOf(failed);
  }

  private Rfc8693Exchange exchange() {
    return exchange(TokenEndpoint.given(stub.tokenUri()), Rfc8693Exchange.LIMIT);
  }

  private static Rfc8693Exchange exchange(TokenEndpoint endpoint, Duration limit) {
    return new Rfc8693Exchange(
        ConnectorHttp.client(), endpoint, CLIENT_ID, SECRET, AUDIENCE, OWN, limit, JSON);
  }

  private TokenEndpoint discovered() {
    return TokenEndpoint.discovered(stub.issuer(), ConnectorHttp.client(), JSON);
  }

  private static Arguments row(String name, Consumer<TokenEndpointStub> setup) {
    return arguments(named(name, setup));
  }

  @SuppressWarnings("unchecked")
  private static Consumer<TokenEndpointStub> setup(Arguments row) {
    return ((Named<Consumer<TokenEndpointStub>>) row.get()[0]).getPayload();
  }

  /**
   * That JSON object with one more member, a text that takes it one byte past the 64 KiB an answer
   * of the identity provider may hold, and that holds the marker.
   */
  private static String padded(String json) {
    String member = ",\"padding\":\"" + MARKER + "\"}";
    int past = ConnectorHttp.MAX_IDENTITY_PROVIDER_ANSWER + 1;
    String head = json.substring(0, json.length() - 1);
    String filled =
        head
            + member.substring(0, member.length() - 2)
            + "x".repeat(past - head.length() - member.length())
            + "\"}";
    assertThat(filled.getBytes(UTF_8)).hasSize(past);
    return filled;
  }

  /** The identity provider's answer to a good request, holding that token. */
  private static String tokenAnswer(String accessToken) {
    return "{\"access_token\":\""
        + accessToken
        + "\",\"issued_token_type\":\""
        + ACCESS_TOKEN
        + "\",\"token_type\":\"Bearer\",\"expires_in\":300}";
  }

  /** A token for the person, naming that aud (its JSON text) and ending at EXP. */
  private static String issued(String aud) {
    return jwt("{\"sub\":\"6b1e\",\"azp\":\"aisolate\",\"aud\":" + aud + ",\"exp\":" + EXP + "}");
  }

  /** A JWT of that payload, its signature never checked by the connector. */
  private static String jwt(String payload) {
    return part("{\"alg\":\"RS256\",\"typ\":\"JWT\"}") + "." + part(payload) + ".c2lnbmF0dXJl";
  }

  private static String part(String json) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(UTF_8));
  }

  private static String basic(String clientId, String secret) {
    return Base64.getEncoder()
        .encodeToString((encoded(clientId) + ":" + encoded(secret)).getBytes(UTF_8));
  }

  private static String encoded(String value) {
    return URLEncoder.encode(value, UTF_8);
  }

  /** The address of a port nothing listens on. */
  private static URI refusedPort() {
    try (ServerSocket socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
      return URI.create("http://127.0.0.1:" + socket.getLocalPort());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
