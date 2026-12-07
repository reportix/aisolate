package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.backend.support.SealedLines;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Monitoring's traces end to end, against a stand-in trace store that answers as Jaeger does: the
 * list from the audit trail, a trace's audit line and its steps, who reads which.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=traces")
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
class TraceIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The status the stand-in answers a trace id with; 200 and the recorded trace otherwise. */
  private static final Map<String, Integer> STORE_STATUS = new ConcurrentHashMap<>();

  /** The recorded trace the stand-in answers a trace id with: jaeger-trace.json unless named. */
  private static final Map<String, String> STORE_TRACE = new ConcurrentHashMap<>();

  /** A trace a test made, which the stand-in answers its trace id with before any recorded one. */
  private static final Map<String, byte[]> STORE_MADE = new ConcurrentHashMap<>();

  /**
   * The root of jaeger-trace-joined.json and of jaeger-trace-joined-java.json: the borrowing pod's
   * HTTP span, which names no space.
   */
  private static final String BORROWING_ROOT =
      "http post /v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/chat";

  /** The borrowing pod's spans of jaeger-trace-joined.json, each before its children. */
  private static final String BORROWING =
      BORROWING_ROOT
          + ";exchange planning/workforce-cost;borrowed tools;tool"
          + " hr-contracts/read_contract_terms";

  /**
   * The lending pod's spans of jaeger-trace-joined.json and its tool server's, each before its
   * children: the lending entry's HTTP span first, which names no space either.
   */
  private static final String LENDING =
      "http post /lending/mcp;lending hr-acme/hr-contracts;http POST /mcp;"
          + "governed query read_contract_terms;sql hr";

  /**
   * Every span of jaeger-trace-joined-java.json, each before its children; its twin
   * jaeger-trace-joined-java-before.json holds the same spans.
   */
  private static final String JAVA =
      BORROWING_ROOT
          + ";exchange planning/workforce-cost;admission;borrowed tools"
          + ";http post /lending/mcp;lending hr-acme/hr-contracts"
          + ";execute_tool read_contract_terms;tool hr-contracts/read_contract_terms"
          + ";http post /lending/mcp;lending hr-acme/hr-contracts"
          + ";admission;tool read_contract_terms"
          + ";http post /mcp;governed query read_contract_terms;sql hr";

  private static final HttpServer JAEGER = jaeger();

  @DynamicPropertySource
  static void traceStore(DynamicPropertyRegistry registry) {
    registry.add(
        "aisolate.tracing.query-url",
        () -> "http://localhost:" + JAEGER.getAddress().getPort() + "/");
  }

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;

  /** Each test's own airlock, so a list filtered by it holds that test's lines alone. */
  private final String airlock = "a" + UUID.randomUUID().toString().substring(0, 8);

  @ParameterizedTest
  @CsvSource({
    "andrew, hr-acme, 200, 200, 1",
    "jasmine, hr-acme, 200, 200, 1",
    // A developer of hr-acme only: another space's trace is as unknown as none
    "jasmine, other, 404, 200, 0",
    "auditor, hr-acme, 403, 403, 0"
  })
  void givenAUser_whenReadingTraces_thenAllowedByRoleAndSpace(
      String username, String space, int trace, int list, int listed) {
    // Arrange
    String traceId = ingest(space);
    String user = Tokens.forOperator(username, "password");

    // Act
    HttpResponse<String> one = send("/v1/traces/" + traceId, user);
    HttpResponse<String> page = send("/v1/traces?airlock=" + airlock, user);

    // Assert
    assertThat(one.statusCode()).as(one.body()).isEqualTo(trace);
    assertThat(page.statusCode()).isEqualTo(list);
    if (list == 200) assertThat(JSON.readTree(page.body()).path("traces")).hasSize(listed);
  }

  @ParameterizedTest
  @CsvSource({"andrew, 200", "jasmine, 200", "auditor, 403"})
  void givenAUser_whenAskingForMonitoringsViews_thenTracingForTheAdminAndDevelopersOnly(
      String username, int status) {
    // Arrange
    String user = Tokens.forOperator(username, "password");

    // Act
    HttpResponse<String> response = send("/v1/monitoring", user);

    // Assert
    assertThat(response.statusCode()).isEqualTo(status);
    if (status == 200) {
      assertThat(JSON.readTree(response.body()).path("tracing").asBoolean()).isTrue();
    }
  }

  @Test
  void givenAHeldTrace_whenRead_thenTheAuditLineAndTheStepTreeWithoutAnythingNoSpanMayCarry() {
    // Arrange
    String traceId = ingest("hr-acme");

    // Act
    HttpResponse<String> response = send("/v1/traces/" + traceId, admin());

    // Assert: the line as stored, which is sealed
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).doesNotContain("a description no span may carry");
    JsonNode trace = JSON.readTree(response.body());
    assertThat(trace.path("event").path("trace_id").asString()).isEqualTo(traceId);
    assertThat(trace.path("event").path("text").asString()).isEqualTo("sealed");
    assertThat(trace.path("event").has("question")).isFalse();
    assertThat(trace.path("spans_status").asString()).isEqualTo("held");
    JsonNode exchange = trace.path("steps").path(0).path("children").path(0);
    assertThat(exchange.path("kind").asString()).isEqualTo("exchange");
    assertThat(kinds(exchange.path("children")))
        .containsExactly("admission", "handler", "model", "tool", "verifier");
    JsonNode tool = exchange.path("children").path(3);
    assertThat(tool.path("attributes").path("aisolate.tool").asString()).isEqualTo("read_records");
    JsonNode mcp = tool.path("children").path(0);
    assertThat(mcp.path("service").asString()).isEqualTo("tool-server");
    assertThat(kinds(mcp.path("children"))).containsExactly("query");
    JsonNode verifier = exchange.path("children").path(4);
    assertThat(verifier.path("error").asBoolean()).isTrue();
    assertThat(verifier.path("error_type").asString()).isEqualTo("java.lang.IllegalStateException");
  }

  @ParameterizedTest
  @CsvSource({
    "andrew, hr-acme, 404, gone",
    "andrew, hr-acme, 503, unavailable",
    // The recorded spans are all hr-acme's, its pod's HTTP root as the exchange span under it is:
    // a developer of planning reading that trace through a line of planning is left with none
    "guest, planning, 200, gone"
  })
  void givenATraceTheStoreCannotShow_whenRead_thenTheAuditLineAndWhy(
      String username, String space, int storeStatus, String spansStatus) {
    // Arrange
    joinedSpaces();
    String traceId = ingest(space);
    STORE_STATUS.put(traceId, storeStatus);

    // Act
    HttpResponse<String> response =
        send("/v1/traces/" + traceId, Tokens.forOperator(username, "password"));

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode trace = JSON.readTree(response.body());
    assertThat(trace.path("spans_status").asString()).isEqualTo(spansStatus);
    assertThat(trace.path("steps").isNull()).isTrue();
    assertThat(trace.path("event").path("trace_id").asString()).isEqualTo(traceId);
  }

  /**
   * An exchange of planning that borrowed a tool of hr-acme: one trace id, the exchange's line in
   * planning, the lent call's line in hr-acme, and the spans of both pods
   * (jaeger-trace-joined.json). This is the test that fails when a team is shown a span of a space
   * it does not read.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        // A developer of the borrowing space: its exchange, its pod's spans, its HTTP root among
        // them, and nothing of the lending pod's, its HTTP span included
        "guest | exchange | " + BORROWING_ROOT + " | " + BORROWING,
        // A developer of the lending space: its pod's line, and its pod's spans alone, under the
        // lending entry's HTTP span as the root, timed from its own start, not the exchange's
        "jasmine | tool_call | http post /lending/mcp | " + LENDING,
        // A developer of both, and the admin: the exchange's line and every span
        "approver | exchange | " + BORROWING_ROOT + " | " + BORROWING + ";" + LENDING,
        "andrew | exchange | " + BORROWING_ROOT + " | " + BORROWING + ";" + LENDING
      })
  void givenAJoinedTrace_whenReadByEachCaller_thenTheSpansOfTheSpacesItReadsAlone(
      String username, String event, String root, String spans) {
    // Arrange
    joinedSpaces();
    String traceId = ingestJoined("jaeger-trace-joined.json");

    // Act
    HttpResponse<String> response =
        send("/v1/traces/" + traceId, Tokens.forOperator(username, "password"));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode trace = JSON.readTree(response.body());
    assertThat(trace.path("event").path("event").asString()).isEqualTo(event);
    assertThat(trace.path("event").path("trace_id").asString()).isEqualTo(traceId);
    assertThat(trace.path("answer_event").isNull()).isTrue();
    assertThat(trace.path("spans_status").asString()).isEqualTo("held");
    JsonNode steps = trace.path("steps");
    assertThat(steps).hasSize(1);
    assertThat(steps.path(0).path("name").asString()).isEqualTo(root);
    assertThat(steps.path(0).path("start_us").asLong()).isZero();
    assertThat(names(steps)).containsExactly(spans.split(";"));
  }

  /**
   * The same exchange as Java pods record it, with the lending pod's list under {@code borrowed
   * tools} and its call under the borrowed tool span, below Spring AI's untagged {@code
   * execute_tool}. In jaeger-trace-joined-java.json each pod names its instance, so each is a
   * process of its own; in jaeger-trace-joined-java-before.json, as pods before this release record
   * it, none does, and the store merges both airlock pods into one process and gives the tool
   * server another. A process that names no instance places none of its untagged spans.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        // A developer of the borrowing space: its pod's spans, the HTTP root and execute_tool
        // placed by the tagged spans below them, and nothing of the lending pod's or the tool
        // server's
        "jaeger-trace-joined-java.json | guest | "
            + BORROWING_ROOT
            + " | "
            + BORROWING_ROOT
            + ";exchange planning/workforce-cost;admission;borrowed tools"
            + ";execute_tool read_contract_terms;tool hr-contracts/read_contract_terms",
        // A developer of the lending space: the lending pod's spans of the list and of the call,
        // each under its HTTP span as a root, and the tool server's, of the tool span they serve
        "jaeger-trace-joined-java.json | jasmine"
            + " | http post /lending/mcp;http post /lending/mcp"
            + " | http post /lending/mcp;lending hr-acme/hr-contracts"
            + ";http post /lending/mcp;lending hr-acme/hr-contracts"
            + ";admission;tool read_contract_terms"
            + ";http post /mcp;governed query read_contract_terms;sql hr",
        // A developer of both, and the admin: every span
        "jaeger-trace-joined-java.json | approver | " + BORROWING_ROOT + " | " + JAVA,
        "jaeger-trace-joined-java.json | andrew | " + BORROWING_ROOT + " | " + JAVA,
        // A developer of one space: its tagged spans alone, each a root where its parent is an
        // untagged span the merged process cannot place
        "jaeger-trace-joined-java-before.json | guest"
            + " | exchange planning/workforce-cost;tool hr-contracts/read_contract_terms"
            + " | exchange planning/workforce-cost;admission;borrowed tools"
            + ";tool hr-contracts/read_contract_terms",
        "jaeger-trace-joined-java-before.json | jasmine"
            + " | lending hr-acme/hr-contracts;lending hr-acme/hr-contracts"
            + " | lending hr-acme/hr-contracts;lending hr-acme/hr-contracts;admission"
            + ";tool read_contract_terms",
        // A reader of both spaces reads every space present, so it is shown what nothing places
        "jaeger-trace-joined-java-before.json | approver | " + BORROWING_ROOT + " | " + JAVA,
        "jaeger-trace-joined-java-before.json | andrew | " + BORROWING_ROOT + " | " + JAVA
      })
  void givenAJoinedTraceOfJavaPods_whenReadByEachCaller_thenTheSpansOfTheSpacesItReadsAlone(
      String fixture, String username, String roots, String names) {
    // Arrange
    joinedSpaces();
    String traceId = ingestJoined(fixture);

    // Act
    HttpResponse<String> response =
        send("/v1/traces/" + traceId, Tokens.forOperator(username, "password"));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode trace = JSON.readTree(response.body());
    assertThat(trace.path("spans_status").asString()).isEqualTo("held");
    JsonNode steps = trace.path("steps");
    assertThat(steps.valueStream().map(s -> s.path("name").asString()))
        .containsExactly(roots.split(";"));
    assertThat(names(steps)).containsExactly(names.split(";"));
    // The instances decide which spans are shown, and the page names none of them: not even to
    // the admin, who is shown every span
    assertThat(response.body())
        .doesNotContain(
            "service.instance.id",
            "5e8f2c1a-9b47-4d3e-8a61-c2f04b7d9e13",
            "a3d71f6b-2e94-4c58-b07a-61e9c4f2d815",
            "7c29e5b0-d1f3-4a86-9e42-0b5d8a3f6c71");
  }

  /**
   * The backend reads 2000 spans of a trace at most: a trace with more is refused whole, never cut
   * short, and its page reads gone with its audit line, as when the store no longer holds it.
   */
  @ParameterizedTest
  @CsvSource({"2000, held", "2001, gone"})
  void givenATraceOfManySpans_whenRead_thenGoneOverTheCap(int count, String spansStatus) {
    // Arrange
    String traceId = ingest("hr-acme");
    STORE_MADE.put(traceId, made(count));

    // Act
    JsonNode trace = get("/v1/traces/" + traceId);

    // Assert
    assertThat(trace.path("event").path("trace_id").asString()).isEqualTo(traceId);
    assertThat(trace.path("spans_status").asString()).isEqualTo(spansStatus);
    if (spansStatus.equals("held")) {
      assertThat(trace.path("steps")).hasSize(1);
      assertThat(trace.path("steps").path(0).path("children")).hasSize(count - 1);
    } else {
      assertThat(trace.path("steps").isNull()).isTrue();
    }
  }

  /**
   * A tree of 200 levels is answered whole, every level in a body the client reads to its end; one
   * level more is gone, as a trace over the span cap is: deeper, the serializer would stop nesting
   * after the 200 was sent and leave the page a body cut short.
   */
  @ParameterizedTest
  @CsvSource({"200, held", "201, gone"})
  void givenATraceOfSomeDepth_whenRead_thenWholeUpToTwoHundredLevelsAndGoneBeyond(
      int depth, String spansStatus) {
    // Arrange
    String traceId = ingest("hr-acme");
    STORE_MADE.put(traceId, chain(depth));

    // Act
    JsonNode trace = get("/v1/traces/" + traceId);

    // Assert
    assertThat(trace.path("event").path("trace_id").asString()).isEqualTo(traceId);
    assertThat(trace.path("spans_status").asString()).isEqualTo(spansStatus);
    int levels = 0;
    for (JsonNode level = trace.path("steps");
        !level.isEmpty();
        level = level.path(0).path("children")) {
      levels++;
    }
    assertThat(levels).isEqualTo(spansStatus.equals("held") ? depth : 0);
  }

  @Test
  void givenThreeExchanges_whenListedTwoAtATime_thenNewestFirstWithTheirCalls() {
    // Arrange
    List<String> ingested = new ArrayList<>();
    for (int i = 0; i < 3; i++) ingested.add(ingest("hr-acme"));

    // Act
    JsonNode first = get("/v1/traces?airlock=" + airlock + "&limit=2");
    JsonNode second =
        get(
            "/v1/traces?airlock="
                + airlock
                + "&limit=2&cursor="
                + first.path("next_cursor").asString());

    // Assert: no summary carries a question; the trace id tells the exchanges apart
    List<JsonNode> listed = new ArrayList<>();
    first.path("traces").forEach(listed::add);
    second.path("traces").forEach(listed::add);
    assertThat(listed.stream().map(t -> t.path("trace_id").asString()))
        .containsExactlyElementsOf(ingested.reversed());
    assertThat(listed).noneMatch(t -> t.has("question"));
    JsonNode newest = first.path("traces").path(0);
    assertThat(newest.path("user").asString()).isEqualTo("eric@example.com");
    assertThat(newest.path("model").asString()).isEqualTo("qwen3.6:27b-q4_K_M");
    assertThat(newest.path("model_calls").asInt()).isEqualTo(2);
    assertThat(newest.path("tool_calls").asInt()).isEqualTo(1);
    assertThat(newest.path("input_tokens").asInt()).isEqualTo(1840);
  }

  @Test
  void givenTheRemovedQuestionSearch_whenTracesListed_thenItFiltersNothing() {
    // Arrange: q searched the question, which no stored line holds in clear any more
    ingest("hr-acme");
    ingest("hr-acme");

    // Act
    JsonNode page = get("/v1/traces?airlock=" + airlock + "&q=salary");

    // Assert
    assertThat(page.path("traces")).hasSize(2);
  }

  @Test
  void givenAnExchangeAndTwoGatewayCalls_whenListedOneAtATime_thenOneRowPerTrace() {
    // Arrange: newest last; one call answered, one whose pod stopped before its answer line
    String exchange = ingest("hr-acme");
    String answered = ingestGateway("hr-acme", true);
    String unanswered = ingestGateway("hr-acme", false);

    // Act: a page per row, so a request line and its answer line could fall on two pages
    List<JsonNode> listed = new ArrayList<>();
    String cursor = null;
    do {
      JsonNode page =
          get(
              "/v1/traces?airlock="
                  + airlock
                  + "&limit=1"
                  + (cursor == null ? "" : "&cursor=" + cursor));
      page.path("traces").forEach(listed::add);
      cursor = page.path("next_cursor").isNull() ? null : page.path("next_cursor").asString();
    } while (cursor != null);

    // Assert: the answered call as its answer line, the other as its request line, no answer
    assertThat(listed.stream().map(t -> t.path("trace_id").asString()))
        .containsExactly(unanswered, answered, exchange);
    JsonNode open = listed.get(0);
    assertThat(open.path("event").asString()).isEqualTo("gateway_request");
    assertThat(open.path("outcome").asString()).isEqualTo("no_answer");
    assertThat(open.path("status").isNull()).isTrue();
    assertThat(open.path("model").asString()).isEqualTo("qwen3.6:27b-q4_K_M");
    assertThat(open.path("duration_ms").isNull()).isTrue();
    JsonNode done = listed.get(1);
    assertThat(done.path("event").asString()).isEqualTo("gateway_answer");
    assertThat(done.path("outcome").asString()).isEqualTo("answered");
    assertThat(done.path("status").asInt()).isEqualTo(200);
    assertThat(done.path("model").asString()).isEqualTo("qwen3.6:27b-q4_K_M");
    assertThat(done.path("input_tokens").asInt()).isEqualTo(214);
    assertThat(done.path("output_tokens").asInt()).isEqualTo(38);
    assertThat(done.path("duration_ms").asLong()).isEqualTo(1657);
    // An exchange as it always was: its own outcome, no status
    JsonNode chat = listed.get(2);
    assertThat(chat.path("event").asString()).isEqualTo("exchange");
    assertThat(chat.path("outcome").asString()).isEqualTo("answered");
    assertThat(chat.path("status").isNull()).isTrue();
    assertThat(chat.path("model_calls").asInt()).isEqualTo(2);
  }

  /**
   * The vectors' call: its request line at 09:30:12.345, its answer line at 09:30:14.002. Listed to
   * an end between the two, the answer line is outside the period, so the request line stands for
   * the call: it is not hidden behind an answer line that is not listed.
   */
  @Test
  void givenAGatewayCallAnsweredAfterThePeriodsEnd_whenListed_thenItsRequestLineStandsForIt() {
    // Arrange
    String traceId = ingestGateway("hr-acme", true);

    // Act
    JsonNode within = get("/v1/traces?airlock=" + airlock + "&to=2026-12-04T09:30:13Z");
    JsonNode whole = get("/v1/traces?airlock=" + airlock + "&to=2026-12-04T09:30:15Z");

    // Assert
    assertThat(within.path("traces")).hasSize(1);
    assertThat(within.path("traces").path(0).path("trace_id").asString()).isEqualTo(traceId);
    assertThat(within.path("traces").path(0).path("event").asString()).isEqualTo("gateway_request");
    assertThat(within.path("traces").path(0).path("outcome").asString()).isEqualTo("no_answer");
    assertThat(whole.path("traces")).hasSize(1);
    assertThat(whole.path("traces").path(0).path("event").asString()).isEqualTo("gateway_answer");
  }

  @Test
  void givenAnAnsweredGatewayCall_whenItsTraceIsRead_thenItsRequestLineWithItsAnswerLine() {
    // Arrange
    String traceId = ingestGateway("hr-acme", true);

    // Act
    JsonNode trace = get("/v1/traces/" + traceId);

    // Assert: both lines as stored, sealed
    assertThat(trace.path("event").path("event").asString()).isEqualTo("gateway_request");
    assertThat(trace.path("event").path("trace_id").asString()).isEqualTo(traceId);
    assertThat(trace.path("event").path("text").asString()).isEqualTo("sealed");
    assertThat(trace.path("answer_event").path("event").asString()).isEqualTo("gateway_answer");
    assertThat(trace.path("answer_event").path("trace_id").asString()).isEqualTo(traceId);
    assertThat(trace.path("answer_event_id").asLong())
        .isGreaterThan(trace.path("event_id").asLong());
    assertThat(trace.path("spans_status").asString()).isEqualTo("held");
  }

  @Test
  void givenAGatewayRequestWithoutItsAnswer_whenItsTraceIsRead_thenTheRequestLineAlone() {
    // Arrange: the pod stopped mid-call
    String traceId = ingestGateway("hr-acme", false);

    // Act
    JsonNode trace = get("/v1/traces/" + traceId);

    // Assert
    assertThat(trace.path("event").path("event").asString()).isEqualTo("gateway_request");
    assertThat(trace.path("answer_event").isNull()).isTrue();
    assertThat(trace.path("answer_event_id").isNull()).isTrue();
  }

  @Test
  void givenAnExchange_whenItsTraceIsRead_thenNoAnswerLineBesideIt() {
    // Arrange
    String traceId = ingest("hr-acme");

    // Act
    JsonNode trace = get("/v1/traces/" + traceId);

    // Assert
    assertThat(trace.path("event").path("event").asString()).isEqualTo("exchange");
    assertThat(trace.path("answer_event").isNull()).isTrue();
  }

  // Helpers

  /**
   * Stores a sealed exchange of this test's airlock in {@code space}; returns its trace id, which
   * tells it from the test's other lines.
   */
  private String ingest(String space) {
    String traceId = UUID.randomUUID().toString().replace("-", "");
    store(
        space,
        SealedLines.sealed(
            "exchange", Map.of("trace_id", traceId, "space", space, "airlock", airlock)));
    return traceId;
  }

  /**
   * The joined trace's two spaces and who reads them: guest develops planning, jasmine hr-acme (as
   * the seed has it), approver both. Written in this class's own database, so no other class meets
   * them; the same each time, so any test may ask first.
   */
  private void joinedSpaces() {
    db.sql(
            "INSERT INTO spaces (id, name, definition) VALUES ('planning', 'Planning',"
                + " '{\"developers\": [\"guest@example.com\", \"approver@example.com\"]}')"
                + " ON CONFLICT (id) DO UPDATE SET definition = EXCLUDED.definition")
        .update();
    db.sql(
            "UPDATE spaces SET definition = jsonb_set(definition, '{developers}',"
                + " '[\"jasmine@example.com\", \"approver@example.com\"]') WHERE id = 'hr-acme'")
        .update();
  }

  /**
   * Stores the lines of an exchange of planning that borrowed a tool of hr-acme, under one trace id
   * of its own, which the stand-in answers with {@code fixture}, such an exchange's trace as the
   * store gives it: the exchange's line, then the lent call's. Each pod ships its own lines, so the
   * lending pod's may well arrive last, and the newest line is then not the exchange's.
   */
  private String ingestJoined(String fixture) {
    String traceId = UUID.randomUUID().toString().replace("-", "");
    STORE_TRACE.put(traceId, fixture);
    Map<String, Object> borrowing =
        Map.of("trace_id", traceId, "space", "planning", "airlock", airlock, "version", "v1");
    store("planning", SealedLines.sealed("exchange-borrowed", borrowing));
    Map<String, Object> lending =
        Map.of("trace_id", traceId, "space", "hr-acme", "airlock", airlock, "version", "v1");
    store("hr-acme", SealedLines.sealed("tool-call-lent", lending));
    return traceId;
  }

  /**
   * Stores a gateway call of this test's airlock in {@code space}: its request line, then its
   * answer line when {@code answered}; returns its trace id.
   */
  private String ingestGateway(String space, boolean answered) {
    String traceId = UUID.randomUUID().toString().replace("-", "");
    Map<String, Object> readable = Map.of("trace_id", traceId, "space", space, "airlock", airlock);
    store(space, SealedLines.sealed("gateway-request", readable));
    if (answered) {
      store(space, SealedLines.sealed("gateway-answer", readable));
    }
    return traceId;
  }

  private void store(String space, String line) {
    HttpResponse<String> response =
        Http.send(
            Http.bearer(
                    HttpRequest.newBuilder(
                        URI.create(
                            "http://localhost:"
                                + auditIngestConnector.getLocalPort()
                                + "/v1/audit/events")),
                    AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(line))
                .build());
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
  }

  /** Every step's name, each before its children, as the page lists them. */
  private static List<String> names(JsonNode steps) {
    List<String> names = new ArrayList<>();
    steps.forEach(s -> {
      names.add(s.path("name").asString());
      names.addAll(names(s.path("children")));
    });
    return names;
  }

  private static List<String> kinds(JsonNode steps) {
    List<String> kinds = new ArrayList<>();
    steps.forEach(s -> kinds.add(s.path("kind").asString()));
    return kinds;
  }

  private JsonNode get(String path) {
    HttpResponse<String> response = send(path, admin());
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readTree(response.body());
  }

  private HttpResponse<String> send(String path, String token) {
    return Http.send(
        Http.bearer(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)), token)
            .GET()
            .build());
  }

  private static String admin() {
    return Tokens.forOperator("andrew", "password");
  }

  private static HttpServer jaeger() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      server.createContext(
          "/api/traces/",
          exchange -> {
            String id = exchange.getRequestURI().getPath().substring("/api/traces/".length());
            int status = STORE_STATUS.getOrDefault(id, 200);
            byte[] body =
                status != 200
                    ? "{\"data\":null,\"errors\":[]}".getBytes(StandardCharsets.UTF_8)
                    : STORE_MADE.containsKey(id)
                        ? STORE_MADE.get(id)
                        : recorded(STORE_TRACE.getOrDefault(id, "jaeger-trace.json"));
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
          });
      server.start();
      return server;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * A trace of hr-acme as the store answers it, of this many spans: an exchange span and the rest
   * its children, so that its depth is no part of what the test reads.
   */
  private static byte[] made(int count) {
    ObjectNode trace = JSON.createObjectNode();
    ArrayNode spans = trace.putArray("spans");
    for (int i = 0; i < count; i++) {
      ObjectNode span = spans.addObject();
      span.put("spanID", "%016x".formatted(i + 1));
      span.put("operationName", i == 0 ? "exchange hr-acme/acme-hr" : "chat granite4.1:8b");
      ArrayNode references = span.putArray("references");
      if (i > 0)
        references.addObject().put("refType", "CHILD_OF").put("spanID", "%016x".formatted(1));
      span.put("startTime", 1_792_399_413_459_030L + i);
      span.put("duration", 10);
      span.put("processID", "p1");
      ArrayNode tags = span.putArray("tags");
      if (i == 0) {
        tags.addObject().put("key", "aisolate.space").put("type", "string").put("value", "hr-acme");
      }
    }
    trace.putObject("processes").putObject("p1").put("serviceName", "aisolate-airlock");
    ObjectNode body = JSON.createObjectNode();
    body.putArray("data").add(trace);
    return JSON.writeValueAsBytes(body);
  }

  /**
   * A trace of hr-acme as the store answers it: a chain of this many spans, each under the one
   * before.
   */
  private static byte[] chain(int depth) {
    ObjectNode trace = JSON.createObjectNode();
    ArrayNode spans = trace.putArray("spans");
    for (int i = 0; i < depth; i++) {
      ObjectNode span = spans.addObject();
      span.put("spanID", "%016x".formatted(i + 1));
      span.put("operationName", i == 0 ? "exchange hr-acme/acme-hr" : "chat granite4.1:8b");
      ArrayNode references = span.putArray("references");
      if (i > 0)
        references.addObject().put("refType", "CHILD_OF").put("spanID", "%016x".formatted(i));
      span.put("startTime", 1_792_399_413_459_030L + i);
      span.put("duration", 10);
      span.put("processID", "p1");
      span.putArray("tags")
          .addObject()
          .put("key", "aisolate.space")
          .put("type", "string")
          .put("value", "hr-acme");
    }
    trace.putObject("processes").putObject("p1").put("serviceName", "aisolate-airlock");
    ObjectNode body = JSON.createObjectNode();
    body.putArray("data").add(trace);
    return JSON.writeValueAsBytes(body);
  }

  private static byte[] recorded(String name) throws IOException {
    try (InputStream in = TraceIntegrationTest.class.getResourceAsStream("/traces/" + name)) {
      return in.readAllBytes();
    }
  }
}
