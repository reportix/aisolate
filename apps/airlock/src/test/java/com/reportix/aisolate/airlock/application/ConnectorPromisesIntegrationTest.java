package com.reportix.aisolate.airlock.application;

import static com.reportix.aisolate.airlock.support.ConnectorPod.BACKEND;
import static com.reportix.aisolate.airlock.support.ConnectorPod.CLIENT_SECRET;
import static com.reportix.aisolate.airlock.support.ConnectorPod.IDENTITY_PROVIDER;
import static com.reportix.aisolate.airlock.support.ConnectorPod.SERVER;
import static com.reportix.aisolate.airlock.support.ConnectorPod.call;
import static com.reportix.aisolate.airlock.support.ConnectorPod.list;
import static com.reportix.aisolate.airlock.support.OutsideToolServer.SERVER_ERROR_TEXT;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.connector.ConnectorError;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.ConnectorPod;
import com.reportix.aisolate.airlock.support.ConnectorPodTest;
import com.reportix.aisolate.airlock.support.LentFixture;
import com.reportix.aisolate.airlock.support.OutsideToolServer;
import com.reportix.aisolate.airlock.support.OutsideToolServer.Received;
import com.reportix.aisolate.airlock.support.OutsideToolServer.TokenCheck;
import com.reportix.aisolate.airlock.support.TokenEndpointStub;
import com.reportix.aisolate.identity.testing.Tokens;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The promises of the connectors design's section 12 that a connector's pod keeps, measured at
 * {@link ConnectorPod}'s pod as a borrowing airlock's pod meets it: the tool server receives a
 * token of its own, for the person, and never theirs; the secret and the tokens go nowhere,
 * whatever the tool server and the identity provider answer; a redirect moves no token. Every
 * request asks as paul, with a fresh token per test, so that each test makes its own exchange; the
 * three tests make 39 counted calls, under the pod's 40 a minute.
 *
 * <p>The other rows of section 12 are held where they are built. A person the connector does not
 * admit reaches nothing, and no call goes without its record: {@code ConnectorEntryIntegrationTest}
 * and {@code ConnectorEntryTest}. Only a read-only tool is offered: {@code OfferedToolsTest}, and a
 * tool that loses its mark in {@code ConnectorEntryIntegrationTest}. Nothing from the server sets
 * one of AIsolate's marks: {@code ConnectorResultsTest}. The asking pod never reaches the server,
 * and the connector's pod reaches no model: the cluster check, {@code scripts/e2e-connector.py}.
 */
@ConnectorPodTest
class ConnectorPromisesIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String QUERY = "{\"query\":\"budget\"}";

  /** The tools lent and listed that the server does not mark read-only, or lists out of shape. */
  private static final List<String> NOT_OFFERED =
      List.of("unmarked_search", "writing_search", "verbose_search");

  /** What the lending offers workforce-cost, in the lending's order. */
  private static final List<String> OFFERED =
      ConnectorPod.LENT.stream().filter(tool -> !NOT_OFFERED.contains(tool)).toList();

  /** The tools whose answer is hostile or malformed, with the word each call's line records. */
  private static final Map<String, ConnectorError> HOSTILE =
      Map.of(
          "broken_search", ConnectorError.SERVER_ERROR,
          "failing_search", ConnectorError.SERVER_ERROR,
          "garbled_search", ConnectorError.UNREADABLE,
          "huge_search", ConnectorError.TOO_LARGE,
          "moved_search", ConnectorError.SERVER_FAILED);

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @Autowired Connector lendingConnector;
  @Autowired InMemorySpanExporter spans;
  @Autowired SdkTracerProvider tracerProvider;

  private final String paul = Tokens.forUser("paul", "password");

  @BeforeEach
  void reset() throws IOException {
    ConnectorPod.reset();
    // An earlier test's spans flushed now, so none is taken for this one's
    finishedSpans();
    spans.reset();
  }

  @Test
  void
      givenEveryToolOfTheFake_whenListedAndCalled_thenEveryRequestTheServerReceivedCarriedATokenOfItsOwnForThePerson() {
    // Arrange: the list in pages of five, and a slow tool that answers within the call's limit
    SERVER.pageSize(5);
    SERVER.delay(Duration.ofMillis(200));

    // Act: the list, then every tool offered
    List<String> offered = names(entry(paul, list()));
    offered.forEach(tool -> entry(paul, call(tool, QUERY)));
    // asking_search's request of the server's own is answered, and that answer not waited for
    await().atMost(Duration.ofSeconds(10)).until(() -> refusals().size() == 1);

    // Assert: every kind of request the connector sends
    assertThat(offered).containsExactlyElementsOf(OFFERED);
    List<Received> received = SERVER.received();
    assertThat(received.stream().filter(request -> "initialize".equals(request.method())))
        .hasSize(1);
    assertThat(
            received.stream()
                .filter(request -> "notifications/initialized".equals(request.method())))
        .hasSize(1);
    // Five pages for the list and for each call's
    assertThat(received.stream().filter(request -> "tools/list".equals(request.method())))
        .hasSize(5 * (1 + OFFERED.size()));
    assertThat(toolsCalled()).containsExactlyElementsOf(OFFERED);
    assertThat(refusals()).hasSize(1);
    // Each accepted, for paul, issued to aisolate for the tool server's audience alone
    String subject = subOf(paul);
    assertThat(received)
        .allSatisfy(request -> {
          assertThat(request.refused()).isFalse();
          assertThat(request.subject()).isEqualTo(subject);
          assertThat(request.client()).isEqualTo("aisolate");
          assertThat(request.audience()).containsExactly("archive-api");
        });
    // One token of its own, from the pod's one exchange, on every request; paul's on none, in no
    // header and no body
    List<String> accepted = SERVER.acceptedTokens();
    // A count, never the list: printed, it would show every token the server accepted
    assertThat(accepted.size()).as("tokens the server accepted").isEqualTo(1);
    assertThat(accepted.contains(paul)).as("paul's own token accepted").isFalse();
    String bearer = "Bearer " + accepted.getFirst();
    assertThat(
            received.stream()
                .allMatch(
                    request -> List.of(bearer).equals(request.headers().get("authorization"))))
        .as("every request carries the exchanged token, and it alone")
        .isTrue();
    assertThat(received.stream().anyMatch(request -> carries(request, paul)))
        .as("a request carrying paul's own token")
        .isFalse();
  }

  @Test
  void
      givenHostileAndMalformedAnswers_whenEveryToolIsCalledAndEveryExchangeFails_thenNoTokenSecretOrHeaderValueInTheLogSpansOrLines(
          CapturedOutput output) {
    // Arrange: sessions on, so that every request after the handshake carries one; a slow tool
    // that answers within the call's limit; two more of paul's tokens, each to be refused at the
    // exchange
    SERVER.sessions(true);
    SERVER.delay(Duration.ofMillis(200));
    String refused = Tokens.forUser("paul", "password");
    String late = Tokens.forUser("paul", "password");
    List<String> answers = new ArrayList<>();

    // Act: every tool, the hostile and malformed among them, broken_search's quoting its bearer
    answers.add(entry(paul, list()).body());
    OFFERED.forEach(tool -> answers.add(entry(paul, call(tool, QUERY)).body()));
    await().atMost(Duration.ofSeconds(10)).until(() -> refusals().size() == 1);
    // Then the identity provider refuses, its description quoting the subject token
    IDENTITY_PROVIDER.answer(401, refusalQuoting(refused));
    answers.add(entry(refused, list()).body());
    answers.add(entry(refused, call("search_minutes", QUERY)).body());
    // Then it answers past the exchange's second
    IDENTITY_PROVIDER.answer(401, refusalQuoting(late)).delay(Duration.ofSeconds(2));
    answers.add(entry(late, list()).body());
    answers.add(entry(late, call("search_minutes", QUERY)).body());
    // Every line the ingest will take, taken
    await()
        .atMost(Duration.ofSeconds(60))
        .until(() -> BACKEND.received().size() >= audit.lines().size());

    // Assert: what was measured ran as staged: sessions given and carried, every hostile answer
    // and both failed exchanges recorded with their words, the pod's log captured
    assertThat(SERVER.sessionIds().isEmpty()).as("no session given").isFalse();
    assertThat(
            SERVER.received().stream()
                .anyMatch(request -> request.headers().containsKey("mcp-session-id")))
        .as("a request carrying a session")
        .isTrue();
    Map<String, String> words = callWords();
    HOSTILE.forEach((tool, error) -> assertThat(words.get(tool)).as(tool).isEqualTo(error.json()));
    assertThat(
            audit.events().stream()
                .filter(line -> "tool_call".equals(line.path("event").asString()))
                .map(line -> line.path("tools").path(0).path("error").asString()))
        .contains(
            ConnectorError.EXCHANGE_REFUSED.json(), ConnectorError.EXCHANGE_UNREACHABLE.json());
    // Booleans, never the log itself: it is the text under suspicion
    String log = output.getAll();
    assertThat(log.contains("the tool server's tools/call ended server_error"))
        .as("the pod's warning of the call that ended server_error, in the captured log")
        .isTrue();
    assertThat(log.contains("the connector's exchange ended exchange_refused"))
        .as("the pod's warning of the refused exchange, in the captured log")
        .isTrue();
    assertThat(log.contains("the connector's exchange ended exchange_unreachable"))
        .as("the pod's warning of the late exchange, in the captured log")
        .isTrue();
    // Nothing secret anywhere: named by what it is, never shown
    Map<String, String> secrets = secrets(paul, refused, late);
    assertThat(foundIn(log, secrets)).as("in the pod's log and stdout").isEmpty();
    assertThat(foundIn(spansText(), secrets)).as("in the spans").isEmpty();
    assertThat(foundIn(String.join("\n", audit.lines()), secrets))
        .as("in the audit lines")
        .isEmpty();
    assertThat(foundIn(String.join("\n", BACKEND.received()), secrets))
        .as("in the lines the ingest took")
        .isEmpty();
    assertThat(foundIn(String.join("\n", answers), secrets))
        .as("in the borrower's answers")
        .isEmpty();
  }

  static Stream<Arguments> redirects() {
    return Stream.of(
        arguments(
            named("the tool server answers moved_search 302", (Consumer<URI>) SERVER::redirectTo),
            "moved_search",
            ConnectorError.SERVER_FAILED,
            (Supplier<List<String>>) ConnectorPromisesIntegrationTest::toolsCalled,
            List.of("moved_search")),
        arguments(
            named(
                "the identity provider answers the exchange 302",
                (Consumer<URI>) IDENTITY_PROVIDER::redirect),
            "search_minutes",
            ConnectorError.EXCHANGE_UNREACHABLE,
            (Supplier<List<String>>)
                () ->
                    IDENTITY_PROVIDER.received().stream()
                        .map(TokenEndpointStub.Received::path)
                        .toList(),
            List.of(TokenEndpointStub.TOKEN_PATH)));
  }

  /**
   * @param asked what the address that redirected received: the tools called at the tool server,
   *     the paths asked at the identity provider
   * @param once what it must have received: the tool's call, or one request at the token endpoint
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("redirects")
  void givenARedirect_whenCalled_thenAFailedCallAndNoRequestAtTheSecondAddress(
      Consumer<URI> redirect,
      String tool,
      ConnectorError error,
      Supplier<List<String>> asked,
      List<String> once) {
    try (OutsideToolServer second = OutsideToolServer.start(TokenCheck.anyBearer())) {
      // Arrange: a Location naming a second server, which records any request at any path
      redirect.accept(second.url());

      // Act
      HttpResponse<String> response = entry(paul, call(tool, QUERY));

      // Assert: a failed call with its word; one request where the pod was told to ask, and none
      // at the second address, so the token stays where the airlock sent it
      JsonNode result = JSON.readTree(response.body()).path("result");
      assertThat(result.path("isError").asBoolean()).isTrue();
      // A boolean: an answer that is not the sentence may hold what the server wrote
      assertThat(result.path("content").path(0).path("text").asString().equals(error.sentence()))
          .as("the answer's text is the fixed sentence for %s", error.json())
          .isTrue();
      assertThat(callWords()).containsExactly(Map.entry(tool, error.json()));
      assertThat(asked.get()).containsExactlyElementsOf(once);
      assertThat(second.received()).isEmpty();
    }
  }

  /** The tools the server was asked to call, in order. */
  private static List<String> toolsCalled() {
    return SERVER.received().stream()
        .filter(request -> "tools/call".equals(request.method()))
        .map(Received::tool)
        .toList();
  }

  private HttpResponse<String> entry(String bearer, String body) {
    return ConnectorPod.entry(lendingConnector, bearer, body);
  }

  private static List<String> names(HttpResponse<String> response) {
    return JSON.readTree(response.body())
        .path("result")
        .path("tools")
        .valueStream()
        .map(tool -> tool.path("name").asString())
        .toList();
  }

  /**
   * The connector's answers to the server's own requests: {@code -32601}, as for a method it does
   * not know.
   */
  private static List<Received> refusals() {
    return SERVER.received().stream()
        .filter(request ->
            request.method() == null
                && request.body() != null
                && request.body().path("error").path("code").asInt() == -32601)
        .toList();
  }

  /** Whether the request holds that text in any header's value or in its body. */
  private static boolean carries(Received request, String text) {
    return request.headers().values().stream()
            .flatMap(List::stream)
            .anyMatch(value -> value.contains(text))
        || (request.body() != null && request.body().toString().contains(text));
  }

  /** Each call's tool and the word on its line, in the order called; null for one answered. */
  private Map<String, String> callWords() {
    Map<String, String> words = new LinkedHashMap<>();
    audit.events().stream()
        .filter(line -> "tool_call".equals(line.path("event").asString()))
        .map(line -> line.path("tools").path(0))
        .forEach(call ->
            words.put(
                call.path("name").asString(),
                call.path("error").isNull() ? null : call.path("error").asString()));
    return words;
  }

  /** An identity provider's refusal whose description quotes the subject token, as one may. */
  private static String refusalQuoting(String subjectToken) {
    return "{\"error\":\"invalid_grant\",\"error_description\":\""
        + SERVER_ERROR_TEXT
        + ": the subject token "
        + subjectToken
        + " is not active\"}";
  }

  /**
   * What must go nowhere, by what it is: paul's tokens, every token the server accepted and its
   * signature alone, the exchange's secret and its Basic credentials, the lending's secret, every
   * session the server gave, and the server's own text.
   */
  private static Map<String, String> secrets(String... personsTokens) {
    Map<String, String> secrets = new LinkedHashMap<>();
    for (int i = 0; i < personsTokens.length; i++) {
      secrets.put("paul's token " + (i + 1), personsTokens[i]);
      secrets.put("paul's token " + (i + 1) + "'s signature", signatureOf(personsTokens[i]));
    }
    List<String> accepted = SERVER.acceptedTokens();
    for (int i = 0; i < accepted.size(); i++) {
      secrets.put("the exchanged token " + (i + 1), accepted.get(i));
      secrets.put("the exchanged token " + (i + 1) + "'s signature", signatureOf(accepted.get(i)));
    }
    secrets.put("the exchange's client secret", CLIENT_SECRET);
    secrets.put(
        "the exchange's Basic credentials",
        Base64.getEncoder()
            .encodeToString(
                (URLEncoder.encode("aisolate", UTF_8)
                        + ":"
                        + URLEncoder.encode(CLIENT_SECRET, UTF_8))
                    .getBytes(UTF_8)));
    secrets.put("workforce-cost's lending secret", LentFixture.SECRET);
    List<String> sessions = SERVER.sessionIds();
    for (int i = 0; i < sessions.size(); i++) {
      secrets.put("the session " + (i + 1), sessions.get(i));
    }
    secrets.put("the server's text", SERVER_ERROR_TEXT);
    return secrets;
  }

  /** The names of the secrets the text holds: never their values, so a failure quotes none. */
  private static List<String> foundIn(String text, Map<String, String> secrets) {
    return secrets.entrySet().stream()
        .filter(secret -> text.contains(secret.getValue()))
        .map(Map.Entry::getKey)
        .toList();
  }

  /** A JWT's signature, its third part. */
  private static String signatureOf(String token) {
    return token.split("\\.")[2];
  }

  /** Every finished span: its name, its attributes, its events and its status. */
  private String spansText() {
    List<SpanData> finished = finishedSpans();
    assertThat(finished.stream().anyMatch(span -> span.getName().equals("token exchange")))
        .as("a token exchange span among those finished")
        .isTrue();
    StringBuilder text = new StringBuilder();
    for (SpanData span : finished) {
      text.append(span.getName()).append(' ').append(span.getAttributes()).append('\n');
      for (EventData event : span.getEvents()) {
        text.append(event.getName()).append(' ').append(event.getAttributes()).append('\n');
      }
      text.append(span.getStatus().getDescription()).append('\n');
    }
    return text.toString();
  }

  /** Every span the pod ended, those its batch held flushed first. */
  private List<SpanData> finishedSpans() {
    tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);
    return spans.getFinishedSpanItems();
  }

  /** The person a token names: the subject the exchanged token names too. */
  private static String subOf(String token) {
    String payload = token.split("\\.")[1];
    return JSON.readTree(Base64.getUrlDecoder().decode(payload)).path("sub").asString();
  }
}
