package com.reportix.aisolate.airlock.application;

import static com.reportix.aisolate.airlock.support.ConnectorPod.IDENTITY_PROVIDER;
import static com.reportix.aisolate.airlock.support.ConnectorPod.SERVER;
import static com.reportix.aisolate.airlock.support.ConnectorPod.TOOL_SERVER;
import static com.reportix.aisolate.airlock.support.ConnectorPod.call;
import static com.reportix.aisolate.airlock.support.ConnectorPod.initialize;
import static com.reportix.aisolate.airlock.support.ConnectorPod.list;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.reportix.aisolate.airlock.domain.chat.RowsHash;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.connector.ConnectorError;
import com.reportix.aisolate.airlock.domain.connector.ConnectorResults;
import com.reportix.aisolate.airlock.domain.connector.DescriptionHash;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.ConnectorPod;
import com.reportix.aisolate.airlock.support.ConnectorPodTest;
import com.reportix.aisolate.airlock.support.OutsideToolServer;
import com.reportix.aisolate.airlock.support.OutsideToolServer.Received;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.identity.testing.Keycloak;
import com.reportix.aisolate.identity.testing.Tokens;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.core.StreamWriteConstraints;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * A connector's lending entry as a borrowing airlock's pod meets it (design sections 5.2 to 5.6),
 * on {@link ConnectorPod}'s pod: workforce-cost's secret and a person's real Keycloak token, the
 * pod exchanging it at the identity provider and asking the outside tool server as the person.
 * Every request carries eric's token, a fresh one per test, so that each test's first call makes
 * its own exchange, unless a test says otherwise; the limit's test asks as leo.
 */
@ConnectorPodTest
class ConnectorEntryIntegrationTest {

  /** The server's JSON and the borrower's as the pod reads them: decimals as written. */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private static final TypeReference<List<Map<String, Object>>> ROWS = new TypeReference<>() {};

  private static final String BORROWER =
      "{\"space\":\"planning\",\"airlock\":\"workforce-cost\",\"version\":\"v1\"}";

  /**
   * The deepest arguments a call's line holds, in nested objects: Jackson's write depth, less the
   * line's own object, its tools and the call's entry above them.
   */
  private static final int DEEPEST = StreamWriteConstraints.DEFAULT_MAX_DEPTH - 3;

  /** The tools lent and listed that the server does not mark read-only, or lists out of shape. */
  private static final List<String> NOT_OFFERED =
      List.of("unmarked_search", "writing_search", "verbose_search");

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @Autowired Connector lendingConnector;
  @Autowired InMemorySpanExporter spans;
  @Autowired SdkTracerProvider tracerProvider;

  /** The pod's own, spied on so a test can fill its buffer. */
  @Autowired AuditLog auditLog;

  private final String eric = Tokens.forUser("eric", "password");

  @BeforeEach
  void reset() throws IOException {
    ConnectorPod.reset();
    // An earlier test's spans flushed now, so none is taken for this one's
    finishedSpans();
    spans.reset();
  }

  @Test
  void
      givenAPersonBothSidesAdmit_whenTheirBorrowerLists_thenTheLentMarkedToolsAsTheServerGaveThem() {
    // Act
    HttpResponse<String> response = entry(eric, list());

    // Assert: in the lending's order, the marked ones alone, each as the server listed it
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode tools = JSON.readTree(response.body()).path("result").path("tools");
    assertThat(tools.valueStream().map(tool -> tool.path("name").asString()).toList())
        .containsExactlyElementsOf(
            ConnectorPod.LENT.stream().filter(tool -> !NOT_OFFERED.contains(tool)).toList());
    assertThat(tools)
        .allSatisfy(tool ->
            assertThat(tool.propertyNames()).containsExactly("name", "description", "inputSchema"));
    assertThat(
            tools.valueStream().filter(tool -> tool.path("name").asString().equals("read_minute")))
        .singleElement()
        .isEqualTo(
            JSON.readTree(
                "{\"name\":\"read_minute\",\"description\":\"Returns the text of one minute.\","
                    + "\"inputSchema\":{\"type\":\"object\",\"properties\":{\"query\":{\"type\":"
                    + "\"string\",\"description\":\"What to look for in the minutes\"}}}}"));
    // The list was asked as eric, with a token of its own, issued to aisolate for archive-api
    assertThat(
            SERVER.received().stream().filter(received -> "tools/list".equals(received.method())))
        .singleElement()
        .satisfies(received -> {
          assertThat(received.refused()).isFalse();
          assertThat(received.subject()).isEqualTo(subOf(eric));
          assertThat(received.client()).isEqualTo("aisolate");
          assertThat(received.audience()).containsExactly("archive-api");
        });
    assertThat(IDENTITY_PROVIDER.tokenRequests()).hasSize(1);
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void
      givenAPersonBothSidesAdmit_whenTheirBorrowerCallsARowsTool_thenRowsAndASealedLineWithBorrowerAndToolServer()
          throws Exception {
    // Arrange: the tool as it is listed to the borrower, which is as the server listed it; the
    // list's own spans set aside
    JsonNode listed = listedTool("search_minutes");
    finishedSpans();
    spans.reset();

    // Act
    HttpResponse<String> response = entry(eric, call("search_minutes", "{\"query\":\"budget\"}"));

    // Assert: the rows, in the form an airlock's result has, from the tool server
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode result = JSON.readTree(response.body()).path("result");
    assertThat(result.path("isError").asBoolean()).isFalse();
    JsonNode structured = result.path("structuredContent");
    assertThat(structured.path("entity").asString()).isEqualTo("search_minutes");
    assertThat(structured.path("row_count").asInt()).isEqualTo(3);
    assertThat(structured.path("columns"))
        .isEqualTo(JSON.readTree("[\"minute\",\"meeting\",\"held_on\",\"attendees\"]"));
    assertThat(structured.path("data_source").asString()).isEqualTo(TOOL_SERVER);
    assertThat(structured.path("labels").isNull()).isTrue();
    assertThat(JSON.readTree(result.path("content").path(0).path("text").asString()))
        .isEqualTo(structured);
    // Its line: sealed for eric, the borrower and the tool server readable, the rows' hash over
    // what the borrower got and the tool as it was listed
    JsonNode line = onlyLine("tool_call");
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(line.path("outcome").asString()).isEqualTo("answered");
    assertThat(line.path("borrower")).isEqualTo(JSON.readTree(BORROWER));
    assertThat(line.path("tool_server").asString()).isEqualTo(TOOL_SERVER);
    JsonNode entry = line.path("tools").path(0);
    assertThat(entry.path("name").asString()).isEqualTo("search_minutes");
    assertThat(entry.path("rows").asInt()).isEqualTo(3);
    assertThat(entry.path("passages").isNull()).isTrue();
    assertThat(entry.path("rows_hash").asString())
        .isEqualTo(RowsHash.of(JSON.convertValue(structured.path("rows"), ROWS)));
    assertThat(entry.path("description_hash").asString())
        .isEqualTo(
            DescriptionHash.of(
                "search_minutes", listed.path("description"), listed.path("inputSchema")));
    assertThat(entry.path("data_source").asString()).isEqualTo(TOOL_SERVER);
    assertThat(
            JSON.readTree(
                SealOpener.open(line, AuditBackendStub.privateKey()).get("tools[0].args")))
        .isEqualTo(JSON.readTree("{\"query\":\"budget\"}"));
    // Its spans, under the request's: the exchange (kept from the list), the list and the call,
    // with counts and outcomes
    assertThat(span("token exchange").getAttributes().get(outcome())).isEqualTo("kept");
    SpanData list = span("tool server list");
    assertThat(list.getAttributes().get(outcome())).isEqualTo("listed");
    assertThat(list.getAttributes().get(AttributeKey.stringKey("aisolate.tools.offered")))
        .isEqualTo(String.valueOf(ConnectorPod.LENT.size() - NOT_OFFERED.size()));
    SpanData tool = span("tool search_minutes");
    assertThat(tool.getAttributes().get(outcome())).isEqualTo("answered");
    assertThat(tool.getAttributes().get(AttributeKey.stringKey("aisolate.tool_server")))
        .isEqualTo(TOOL_SERVER);
    assertThat(tool.getAttributes().get(AttributeKey.stringKey("aisolate.rows"))).isEqualTo("3");
    SpanData root = span("lending records/archive");
    assertThat(List.of(span("token exchange"), list, tool))
        .allSatisfy(child -> assertThat(child.getParentSpanId()).isEqualTo(root.getSpanId()));
  }

  @Test
  void givenAPersonBothSidesAdmit_whenTheirBorrowerCallsAText_thenPassages() {
    // Act
    HttpResponse<String> response = entry(eric, call("read_minute", "{\"query\":\"budget\"}"));

    // Assert
    JsonNode structured = JSON.readTree(response.body()).path("result").path("structuredContent");
    assertThat(structured.path("entity").asString()).isEqualTo("read_minute");
    assertThat(structured.path("row_count").asInt()).isEqualTo(1);
    assertThat(structured.path("passages")).hasSize(1);
    assertThat(structured.has("rows")).isFalse();
    assertThat(structured.path("data_source").asString()).isEqualTo(TOOL_SERVER);
    JsonNode entry = onlyLine("tool_call").path("tools").path(0);
    assertThat(entry.path("passages").asInt()).isEqualTo(1);
    assertThat(entry.path("rows").isNull()).isTrue();
  }

  @Test
  void givenAnUnmarkedTool_whenCalled_thenUnknownToolAndTheServerReceivedNoCall() {
    // Act
    HttpResponse<String> response = entry(eric, call("unmarked_search", "{\"query\":\"budget\"}"));

    // Assert: lent and listed, but not marked read-only: never sent
    assertThat(JSON.readTree(response.body()).path("error"))
        .isEqualTo(
            JSON.readTree("{\"code\":-32602,\"message\":\"Unknown tool: unmarked_search\"}"));
    assertThat(methods()).doesNotContain("tools/call");
    assertThat(onlyLine("refusal").path("reason").asString()).isEqualTo("tool");
  }

  @Test
  void
      givenAToolThatLosesItsMarkBetweenTwoRequests_whenListedThenCalled_thenItLeavesTheListAndIsRefused() {
    // Arrange: listed while the server marks it
    List<String> before = names(entry(eric, list()));
    SERVER.unmark("search_minutes");

    // Act: the list is asked again at each request, never kept
    List<String> after = names(entry(eric, list()));
    HttpResponse<String> called = entry(eric, call("search_minutes", "{\"query\":\"budget\"}"));

    // Assert
    assertThat(before).contains("search_minutes");
    assertThat(after).doesNotContain("search_minutes").hasSize(before.size() - 1);
    assertThat(JSON.readTree(called.body()).path("error").path("message").asString())
        .isEqualTo("Unknown tool: search_minutes");
    assertThat(methods()).doesNotContain("tools/call");
    assertThat(onlyLine("refusal").path("reason").asString()).isEqualTo("tool");
  }

  static Stream<Arguments> peopleTheConnectorDoesNotAdmit() {
    Supplier<String> jasmine = () -> Tokens.forUser("jasmine", "password");
    Supplier<String> reporting =
        () -> Tokens.forClient(Keycloak.usersIssuerUri(), "reporting", "reporting-secret");
    return Stream.of(
        arguments(named("jasmine, who holds no role", jasmine), "role"),
        arguments(named("reporting's own token, a machine client's", reporting), "client"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("peopleTheConnectorDoesNotAdmit")
  void
      givenAPersonTheConnectorDoesNotAdmit_whenListedAndCalled_thenNoRequestAtTheIdentityProviderOrTheServer(
          Supplier<String> person, String reason) throws IOException {
    // Arrange: what the server's answer with nothing left looks like to the borrower, as eric
    String servers = entry(eric, call("scan_only", "{}")).body();
    ConnectorPod.reset();
    String token = person.get();

    // Act
    HttpResponse<String> listed = entry(token, list());
    HttpResponse<String> called = entry(token, call("scan_only", "{}"));

    // Assert: no tools, and the empty result in the same bytes as the server's, so the borrower
    // cannot tell the two apart; neither the identity provider nor the server learns they tried
    assertThat(JSON.readTree(listed.body()).path("result").path("tools"))
        .isEqualTo(JSON.readTree("[]"));
    assertThat(called.body()).isEqualTo(servers);
    assertThat(
            JSON.readTree(called.body())
                .path("result")
                .path("content")
                .path(0)
                .path("text")
                .asString())
        .isEqualTo(ConnectorResults.empty("scan_only", TOOL_SERVER));
    JsonNode refusal = onlyLine("refusal");
    assertThat(refusal.path("reason").asString()).isEqualTo(reason);
    assertThat(refusal.path("tool_server").asString()).isEqualTo(TOOL_SERVER);
    assertThat(refusal.path("borrower")).isEqualTo(JSON.readTree(BORROWER));
    assertThat(IDENTITY_PROVIDER.requests()).isZero();
    assertThat(SERVER.received()).isEmpty();
  }

  @Test
  void givenAFullAuditBuffer_whenCalled_then503AndNoRequestAtTheIdentityProviderOrTheServer() {
    // Arrange: failing closed, the pod cannot keep another line
    doReturn(false).when(auditLog).accepting();

    // Act
    HttpResponse<String> response = entry(eric, call("search_minutes", "{\"query\":\"budget\"}"));

    // Assert: no call without its record
    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                "{\"title\":\"Service Unavailable\",\"status\":503,\"detail\":\"audit"
                    + " unavailable\"}"));
    assertThat(IDENTITY_PROVIDER.requests()).isZero();
    assertThat(SERVER.received()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenAPersonPastTheLimit_whenCalled_thenLimitReached() {
    // Arrange: leo's calls of the last minute, as many as a person may make, each served
    String leo = Tokens.forUser("leo", "password");
    for (int i = 0; i < ConnectorPod.CALLS_PER_MINUTE; i++) {
      assertServed(entry(leo, call("search_minutes", "{\"query\":\"budget\"}")));
    }

    // Act
    HttpResponse<String> response = entry(leo, call("search_minutes", "{\"query\":\"budget\"}"));

    // Assert: the install's figure; the call never reached the server
    assertThat(JSON.readTree(response.body()).path("error"))
        .isEqualTo(
            JSON.readTree(
                "{\"code\":-32000,\"message\":\"Tool call limit reached: "
                    + ConnectorPod.CALLS_PER_MINUTE
                    + " calls per minute\"}"));
    assertThat(methods().stream().filter("tools/call"::equals))
        .hasSize(ConnectorPod.CALLS_PER_MINUTE);
    assertThat(onlyLine("refusal").path("reason").asString()).isEqualTo("limit");
  }

  static Stream<Arguments> failures() {
    return Stream.of(
        failure(
            "the identity provider answers 401",
            () ->
                IDENTITY_PROVIDER.answer(
                    401,
                    "{\"error\":\"unauthorized_client\",\"error_description\":\""
                        + OutsideToolServer.SERVER_ERROR_TEXT
                        + "\"}"),
            "search_minutes",
            ConnectorError.EXCHANGE_REFUSED),
        failure(
            "the identity provider answers after two seconds",
            () -> IDENTITY_PROVIDER.delay(Duration.ofSeconds(2)),
            "search_minutes",
            ConnectorError.EXCHANGE_UNREACHABLE),
        failure(
            "the server's handshake takes two seconds, past the list's limit",
            () -> SERVER.listDelay(Duration.ofSeconds(2)),
            "search_minutes",
            ConnectorError.SERVER_UNREACHABLE),
        failure(
            "the server answers the list 500",
            () -> SERVER.listStatus(500),
            "search_minutes",
            ConnectorError.SERVER_FAILED),
        failure(
            "the server's result is an error",
            () -> {},
            "failing_search",
            ConnectorError.SERVER_ERROR),
        failure(
            "the server's answer is no JSON",
            () -> {},
            "garbled_search",
            ConnectorError.UNREADABLE),
        failure(
            "the server's answer is past the bound",
            () -> {},
            "huge_search",
            ConnectorError.TOO_LARGE));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("failures")
  void givenEachFailure_whenCalled_thenAFailedCallWithItsWordOnItsLine(
      Runnable setup, String tool, ConnectorError error) {
    // Arrange
    setup.run();

    // Act
    HttpResponse<String> response = entry(eric, call(tool, "{\"query\":\"budget\"}"));

    // Assert: the entry's fixed sentence, never what the identity provider or the server said
    JsonNode result = JSON.readTree(response.body()).path("result");
    assertThat(result.path("isError").asBoolean()).isTrue();
    assertThat(result.path("content").path(0).path("text").asString()).isEqualTo(error.sentence());
    assertThat(response.body().contains(OutsideToolServer.SERVER_ERROR_TEXT)).isFalse();
    JsonNode line = onlyLine("tool_call");
    assertThat(line.path("outcome").asString()).isEqualTo("error");
    assertThat(line.path("tool_server").asString()).isEqualTo(TOOL_SERVER);
    assertThat(line.path("tools").path(0).path("error").asString()).isEqualTo(error.json());
    assertThat(line.toString().contains(OutsideToolServer.SERVER_ERROR_TEXT)).isFalse();
  }

  @Test
  void
      givenTheHandshake_whenSentByTheBorrower_thenAnsweredWithNoRequestAtTheIdentityProviderOrTheServer() {
    // Act
    HttpResponse<String> response = entry(eric, initialize());

    // Assert: answered from no tool, asking nobody
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode result = JSON.readTree(response.body()).path("result");
    assertThat(result.path("serverInfo").path("name").asString()).isEqualTo("records/archive");
    assertThat(result.path("capabilities").has("tools")).isTrue();
    assertThat(IDENTITY_PROVIDER.requests()).isZero();
    assertThat(SERVER.received()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenThreeCallsOfOnePerson_whenMade_thenOneExchange() {
    // Act: three calls of one exchange of the borrower's
    List<HttpResponse<String>> answers =
        Stream.of("search_minutes", "read_minute", "minute_record")
            .map(tool -> entry(eric, call(tool, "{\"query\":\"budget\"}")))
            .toList();

    // Assert: one exchange, and one handshake made with its token; the list asked each time
    answers.forEach(ConnectorEntryIntegrationTest::assertServed);
    assertThat(IDENTITY_PROVIDER.tokenRequests()).hasSize(1);
    assertThat(methods())
        .containsExactly(
            "initialize",
            "notifications/initialized",
            "tools/list",
            "tools/call",
            "tools/list",
            "tools/call",
            "tools/list",
            "tools/call");
    assertThat(SERVER.acceptedTokens()).hasSize(1);
    assertThat(
            finishedSpans().stream()
                .filter(span -> span.getName().equals("token exchange"))
                .map(span -> span.getAttributes().get(outcome())))
        .containsExactly("exchanged", "kept", "kept");
  }

  @ParameterizedTest
  @ValueSource(ints = {401, 403})
  void givenTheToolServerRefusingTheExchangedToken_whenThePersonCallsAgain_thenANewExchange(
      int status) {
    // Arrange: the server refuses eric's exchanged token once, at its list
    SERVER.status("tools/list", status);
    HttpResponse<String> refused = entry(eric, call("search_minutes", "{\"query\":\"budget\"}"));
    SERVER.reset();

    // Act
    HttpResponse<String> again = entry(eric, call("search_minutes", "{\"query\":\"budget\"}"));

    // Assert: the refused call failed with its word, and the next did not reuse the refused token
    // until its end: the identity provider was asked again
    JsonNode failed = JSON.readTree(refused.body()).path("result");
    assertThat(failed.path("isError").asBoolean()).isTrue();
    assertThat(failed.path("content").path(0).path("text").asString())
        .isEqualTo(ConnectorError.SERVER_FAILED.sentence());
    assertServed(again);
    assertThat(IDENTITY_PROVIDER.tokenRequests()).hasSize(2);
    assertThat(
            finishedSpans().stream()
                .filter(span -> span.getName().equals("token exchange"))
                .map(span -> span.getAttributes().get(outcome())))
        .containsExactly("exchanged", "exchanged");
  }

  @Test
  void
      givenArgumentsDeeperThanTheLineHolds_whenCalled_then400InvalidParamsAtTheReadingAndNothingAskedOrWritten() {
    // Arrange: two levels more than the line holds, past what the reader takes at all
    HttpResponse<String> deeper = entry(eric, call("search_minutes", nested(DEEPEST + 2)));

    // Act
    HttpResponse<String> tooDeep = entry(eric, call("search_minutes", nested(DEEPEST + 1)));

    // Assert: refused when the body is read, as every entry refuses a body that is no call, before
    // the probe of the line is reached; nothing is asked and no call goes out without its record
    assertThat(deeper.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(deeper.body()).path("error").path("code").asInt()).isEqualTo(-32700);
    assertThat(tooDeep.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(tooDeep.body()))
        .isEqualTo(
            JSON.readTree(
                "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32602,"
                    + "\"message\":\"Invalid params\"}}"));
    verify(auditLog, never()).holds(any());
    assertThat(IDENTITY_PROVIDER.requests()).isZero();
    assertThat(SERVER.received()).isEmpty();
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenTheDeepestArgumentsTheLineHolds_whenCalled_thenServedWithTheirSealedLine()
      throws Exception {
    // Act
    HttpResponse<String> response = entry(eric, call("search_minutes", nested(DEEPEST)));

    // Assert: sent, and recorded with what was sent
    assertServed(response);
    assertThat(
            SERVER.received().stream().filter(received -> "tools/call".equals(received.method())))
        .hasSize(1);
    assertThat(onlyLine("tool_call").path("outcome").asString()).isEqualTo("answered");
  }

  @Test
  void
      givenACallWithExactDecimalsANestedObjectAndNonAsciiText_whenMade_thenTheServerReadsTheSameValues() {
    // Arrange: decimals with trailing zeros, a nested object and list, text outside ASCII
    String arguments =
        "{\"query\":\"Protokoll der Sitzung in Zürich – 東京の議事録 – مذكرة\","
            + "\"budget\":78000.00,\"ratio\":0.1250,\"filters\":{\"since\":\"2026-01-01\","
            + "\"quarters\":[1,2.50,\"Q3\"],\"chair\":{\"role\":\"treasurer\",\"approved\":true,"
            + "\"note\":null}}}";

    // Act
    entry(eric, call("search_minutes", arguments));

    // Assert: the name and the arguments alone, each value as the borrower wrote it
    assertThat(
            SERVER.received().stream().filter(received -> "tools/call".equals(received.method())))
        .singleElement()
        .satisfies(received ->
            assertThat(received.body().path("params"))
                .isEqualTo(
                    JSON.readTree(
                        "{\"name\":\"search_minutes\",\"arguments\":" + arguments + "}")));
  }

  /** Arguments that many objects deep: {@code {"a":{"a":…{"a":1}…}}}. */
  private static String nested(int depth) {
    return "{\"a\":".repeat(depth) + "1" + "}".repeat(depth);
  }

  /** A call the server answered and the entry returned: a result that is no failure. */
  private static void assertServed(HttpResponse<String> response) {
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode isError = JSON.readTree(response.body()).path("result").path("isError");
    assertThat(isError.isBoolean() && !isError.booleanValue()).as("a result, no failure").isTrue();
  }

  private HttpResponse<String> entry(String bearer, String body) {
    return ConnectorPod.entry(lendingConnector, bearer, body);
  }

  /** The tool as it is listed to the borrower. */
  private JsonNode listedTool(String name) {
    JsonNode tools = JSON.readTree(entry(eric, list()).body()).path("result").path("tools");
    return tools
        .valueStream()
        .filter(tool -> tool.path("name").asString().equals(name))
        .findFirst()
        .orElseThrow(() -> new AssertionError(name + " is not listed"));
  }

  private static List<String> names(HttpResponse<String> response) {
    return JSON.readTree(response.body())
        .path("result")
        .path("tools")
        .valueStream()
        .map(tool -> tool.path("name").asString())
        .toList();
  }

  /** The JSON-RPC method of each request the server received, in order. */
  private static List<String> methods() {
    return SERVER.received().stream().map(Received::method).toList();
  }

  /** The test's one line of that event. */
  private JsonNode onlyLine(String event) {
    List<JsonNode> lines =
        audit.events().stream()
            .filter(line -> event.equals(line.path("event").asString()))
            .toList();
    assertThat(lines).hasSize(1);
    return lines.getFirst();
  }

  private SpanData span(String name) {
    List<SpanData> finished = finishedSpans();
    return finished.stream()
        .filter(span -> span.getName().equals(name))
        .findFirst()
        .orElseThrow(() ->
            new AssertionError(
                "no span " + name + " among " + finished.stream().map(SpanData::getName).toList()));
  }

  /** Every span the pod ended, those its batch held flushed first. */
  private List<SpanData> finishedSpans() {
    tracerProvider.forceFlush().join(10, TimeUnit.SECONDS);
    return spans.getFinishedSpanItems();
  }

  private static AttributeKey<String> outcome() {
    return AttributeKey.stringKey("aisolate.outcome");
  }

  /** The person a token names: the subject the exchanged token names too. */
  private static String subOf(String token) {
    String payload = token.split("\\.")[1];
    return JSON.readTree(Base64.getUrlDecoder().decode(payload)).path("sub").asString();
  }

  private static Arguments failure(String name, Runnable setup, String tool, ConnectorError error) {
    return arguments(named(error.json() + ": " + name, setup), tool, error);
  }
}
