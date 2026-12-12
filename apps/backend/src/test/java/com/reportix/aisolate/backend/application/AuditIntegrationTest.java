package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.audit.AuditService;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.Containers;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.backend.support.SealedLines;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.catalina.connector.Connector;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;
import org.w3c.dom.NodeList;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The audit trail end to end, in a sealing install (the default): the ingest takes a line only
 * sealed and only with the ingest token of the version it names, the table keeps what it took and
 * no text, the chain shows what changed, and the admin and the auditor read all of it, a developer
 * only their spaces' events. A development install is {@link AuditClearInstallIntegrationTest}.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=audit")
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
class AuditIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** A line as the table keeps it: its keys sorted at every depth, nothing between them. */
  private static final JsonMapper AS_STORED =
      JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

  /** Text that base64 could spell by chance: a short word among a seal's letters. */
  private static final Pattern BASE64_LETTERS = Pattern.compile("[A-Za-z0-9+/=]*");

  /** The largest request a gateway takes, its default ({@code aisolate.gateway.*}). */
  private static final int LARGEST_REQUEST = 1_048_576;

  /**
   * The largest line the ingest takes for the defaults: base64 of the larger part and its 16-byte
   * tag, and 64 KiB for the readable part, 4 × ceil((1,048,576 + 16) / 3) + 65,536.
   */
  private static final int LARGEST_LINE = 1_463_660;

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired AuditRepository repository;
  @Autowired AuditService audit;
  @Autowired TransactionOperations transactions;

  private final String space = "s" + UUID.randomUUID().toString().substring(0, 8);
  private final String airlock = "hr";

  // Ingest

  @Test
  void givenNoToken_whenIngesting_then401() {
    // Arrange
    String line = line(space, airlock, "q");

    // Act
    HttpResponse<String> response = ingest(null, line);

    // Assert
    assertThat(response.statusCode()).isEqualTo(401);
  }

  /** Each gives the token sent for a line of the space under test. */
  static Stream<Arguments> tokensNotTheVersions() {
    String developer = Tokens.forOperator("jasmine", "password");
    return Stream.of(
        arguments(named("another airlock's of the space", tokenFor("sales", "v1"))),
        arguments(named("another version's of the airlock", tokenFor("hr", "v2"))),
        arguments(
            named(
                "the same version in another space",
                (UnaryOperator<String>)
                    s -> AuditIngestToken.of(BackendTestConfig.INGEST_KEY, "other", "hr", "v1"))),
        arguments(
            named(
                "another install's",
                (UnaryOperator<String>) s -> AuditIngestToken.of("other-key", s, "hr", "v1"))),
        arguments(named("a developer's own token", (UnaryOperator<String>) s -> developer)));
  }

  private static UnaryOperator<String> tokenFor(String airlock, String version) {
    return s -> AuditIngestToken.of(BackendTestConfig.INGEST_KEY, s, airlock, version);
  }

  @ParameterizedTest
  @MethodSource("tokensNotTheVersions")
  void givenATokenNotTheIngestTokenOfTheNamedVersion_whenIngesting_then403AndNothingStored(
      UnaryOperator<String> token) {
    // Arrange
    String line = line(space, airlock, "q");

    // Act
    HttpResponse<String> response = ingest(token.apply(space), line);

    // Assert
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(verify(space, airlock, auditor()).path("events").asLong()).isZero();
  }

  @ParameterizedTest
  @CsvSource({"code, SPACE/hr, v1", "code/SPACE, hr, v1", "code, SPACE, hr/v1"})
  void
      givenTheVersionsCodeToken_whenIngestingUnderNamesThatSpellWhatItSigns_then403AndNothingStored(
          String asSpace, String asAirlock, String asVersion) {
    // Arrange: the code token signs code/<space>/<airlock>/<version>, and these three names joined
    // by slashes are that text as well. No version has a name with a slash
    String codeToken = AuditIngestToken.ofCode(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    String namedSpace = asSpace.replace("SPACE", space);
    String namedAirlock = asAirlock.replace("SPACE", space);
    // Sealed, so that nothing but the token can be what refuses it
    String line =
        SealedLines.sealed(
            "exchange", Map.of("space", namedSpace, "airlock", namedAirlock, "version", asVersion));

    // Act
    HttpResponse<String> response = ingest(codeToken, line);

    // Assert: refused as any token that is not the version's
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(verify(namedSpace, namedAirlock, auditor()).path("events").asLong()).isZero();
  }

  @Test
  void givenTheAirlocksToken_whenTwoLinesIngested_thenEachIsStoredAndTheSecondChainsToTheFirst() {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");

    // Act
    HttpResponse<String> first = ingest(token, line(space, airlock, "first"));
    HttpResponse<String> second = ingest(token, line(space, airlock, "second"));

    // Assert
    assertThat(first.statusCode()).isEqualTo(201);
    assertThat(second.statusCode()).isEqualTo(201);
    JsonNode one = event(JSON.readTree(first.body()).path("id").asLong());
    JsonNode two = event(JSON.readTree(second.body()).path("id").asLong());
    assertThat(one.path("prev_hash").asString()).isEqualTo(AuditLine.GENESIS);
    assertThat(two.path("prev_hash").asString()).isEqualTo(one.path("hash").asString());
    assertThat(two.path("event").path("trace_id").asString())
        .isEqualTo("trace-" + space + "-second");
  }

  @Test
  void givenTheDoorsLines_whenIngestedAfterAnExchange_thenEachIsStoredAndChainedToTheOneBefore() {
    // Arrange: a client's call at the door and a call the door refused, sealed as the vectors seal
    // them, after a question at the chat: one airlock, one chain
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    Map<String, Object> here = Map.of("space", space, "airlock", airlock);
    long asked =
        JSON.readTree(ingest(token, line(space, airlock, "asked")).body()).path("id").asLong();

    // Act
    HttpResponse<String> called = ingest(token, SealedLines.sealed("tool-call", here));
    HttpResponse<String> refused = ingest(token, SealedLines.sealed("refusal-door", here));

    // Assert
    assertThat(called.statusCode()).as(called.body()).isEqualTo(201);
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(201);
    JsonNode exchange = event(asked);
    JsonNode toolCall = event(JSON.readTree(called.body()).path("id").asLong());
    JsonNode refusal = event(JSON.readTree(refused.body()).path("id").asLong());
    assertThat(toolCall.path("prev_hash").asString()).isEqualTo(exchange.path("hash").asString());
    assertThat(refusal.path("prev_hash").asString()).isEqualTo(toolCall.path("hash").asString());
    JsonNode listed = get("/v1/audit/events?space=" + space, auditor()).path("events");
    assertThat(listed.valueStream().map(e -> e.path("event").asString()))
        .containsExactly("refusal", "tool_call", "exchange");
    assertThat(listed.valueStream().map(e -> e.path("outcome").asString()))
        .containsExactly("refused", "answered", "answered");
    JsonNode verification = verify(space, airlock, auditor());
    assertThat(verification.path("status").asString()).isEqualTo("ok");
    assertThat(verification.path("events").asLong()).isEqualTo(3);
  }

  @ParameterizedTest
  @ValueSource(strings = {"tool-call-lent.json", "refusal-lent.json"})
  void givenASealedLentCallOrItsRefusal_whenIngested_thenStoredChainedAndAnsweredWithItsBorrower(
      String example) throws SQLException {
    // Arrange: a question at the chat, then the lending entry's line of the version it names (v2),
    // sealed as a pod seals it: one airlock, one chain
    long asked =
        JSON.readTree(
                ingest(
                        AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1"),
                        line(space, airlock, "asked"))
                    .body())
            .path("id")
            .asLong();
    String line = SealedLines.sealedExample(example, Map.of("space", space, "airlock", airlock));
    JsonNode sent = JSON.readTree(line);
    String token =
        AuditIngestToken.of(
            BackendTestConfig.INGEST_KEY, space, airlock, sent.path("version").asString());

    // Act
    HttpResponse<String> response = ingest(token, line);

    // Assert: the body is the line as the pod wrote it, its keys sorted, the borrower among them;
    // it chains to the line before it, and the API answers the borrower in the line's readable part
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    long id = JSON.readTree(response.body()).path("id").asLong();
    String stored = AS_STORED.writeValueAsString(AS_STORED.readValue(line, LinkedHashMap.class));
    assertThat(query("SELECT body FROM audit_events WHERE id = " + id)).containsExactly(stored);
    JsonNode read = event(id);
    assertThat(read.path("event").path("borrower"))
        .isEqualTo(sent.path("borrower"))
        .isEqualTo(
            JSON.readTree(
                "{\"space\":\"planning\",\"airlock\":\"workforce-cost\",\"version\":\"v1\"}"));
    assertThat(read.path("prev_hash").asString()).isEqualTo(event(asked).path("hash").asString());
    assertThat(read.path("hash").asString())
        .isEqualTo(sha256(read.path("prev_hash").asString() + stored));
    JsonNode verification = verify(space, airlock, auditor());
    assertThat(verification.path("status").asString()).isEqualTo("ok");
    assertThat(verification.path("events").asLong()).isEqualTo(2);
  }

  // A connector's pod writes a lending entry's lines, with the tool server each call went to: they
  // are its airlock's chain, as any airlock's, whatever the call answered
  @Test
  void givenAConnectorsCallAndRefusal_whenIngested_thenTakenChainedAndListed() throws SQLException {
    // Arrange: the connector archive's call, answered with passages, and a call it refused for the
    // machine client that made it, each sealed as its pod seals it
    String connector = "archive";
    ObjectNode call =
        (ObjectNode)
            JSON.readTree(
                SealedLines.sealedExample("tool-call-connector.json", Map.of("space", space)));
    ((ObjectNode) call.path("tools").path(0)).putNull("rows").put("passages", 2);
    String called = JSON.writeValueAsString(call);
    String refused = SealedLines.sealedExample("refusal-connector.json", Map.of("space", space));
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, connector, "v1");

    // Act
    HttpResponse<String> first = ingest(token, called);
    HttpResponse<String> second = ingest(token, refused);

    // Assert: each stored as its pod wrote it, its keys sorted; the refusal chains to the call, and
    // both are listed under the connector's airlock, newest first
    assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
    assertThat(second.statusCode()).as(second.body()).isEqualTo(201);
    long callId = JSON.readTree(first.body()).path("id").asLong();
    long refusalId = JSON.readTree(second.body()).path("id").asLong();
    assertThat(query("SELECT body FROM audit_events WHERE id = " + callId))
        .containsExactly(
            AS_STORED.writeValueAsString(AS_STORED.readValue(called, LinkedHashMap.class)));
    assertThat(query("SELECT body FROM audit_events WHERE id = " + refusalId))
        .containsExactly(
            AS_STORED.writeValueAsString(AS_STORED.readValue(refused, LinkedHashMap.class)));
    JsonNode readCall = event(callId);
    JsonNode readRefusal = event(refusalId);
    assertThat(readRefusal.path("prev_hash").asString())
        .isEqualTo(readCall.path("hash").asString());
    JsonNode verification = verify(space, connector, auditor());
    assertThat(verification.path("status").asString()).isEqualTo("ok");
    assertThat(verification.path("events").asLong()).isEqualTo(2);
    JsonNode listed =
        get("/v1/audit/events?space=" + space + "&airlock=" + connector, auditor()).path("events");
    assertThat(listed.valueStream().map(e -> e.path("id").asLong()))
        .containsExactly(refusalId, callId);
    assertThat(listed.valueStream().map(e -> e.path("event").asString()))
        .containsExactly("refusal", "tool_call");
    assertThat(listed.valueStream().map(e -> e.path("outcome").asString()))
        .containsExactly("refused", "answered");
    assertThat(listed.path(0).path("reason").asString()).isEqualTo("client");
    // the detail holds the tool server as written, and the call's readable fields
    for (JsonNode read : List.of(readCall, readRefusal)) {
      assertThat(read.path("event").path("tool_server").asString()).isEqualTo(connector);
      assertThat(read.path("event").path("borrower"))
          .isEqualTo(
              JSON.readTree(
                  "{\"space\":\"planning\",\"airlock\":\"workforce-cost\",\"version\":\"v1\"}"));
    }
    JsonNode tool = readCall.path("event").path("tools").path(0);
    JsonNode sent = call.path("tools").path(0);
    assertThat(tool.path("rows").isNull()).isTrue();
    assertThat(tool.path("passages").asInt()).isEqualTo(2);
    assertThat(tool.path("truncated").isBoolean()).isTrue();
    assertThat(tool.path("truncated").asBoolean()).isFalse();
    assertThat(tool.path("description_hash")).isEqualTo(sent.path("description_hash"));
    assertThat(tool.path("rows_hash")).isEqualTo(sent.path("rows_hash"));
    assertThat(tool.has("args")).isFalse();
  }

  @Test
  void
      givenASealedExchangeWithABorrowedCall_whenIngested_thenItIsStoredWithItsLenderAndUnavailable()
          throws SQLException {
    // Arrange: a question at the chat, then a question that borrowed a tool, sealed as a pod seals
    // it: one airlock, one chain
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    long asked =
        JSON.readTree(ingest(token, line(space, airlock, "asked")).body()).path("id").asLong();
    String line =
        SealedLines.sealed("exchange-borrowed", Map.of("space", space, "airlock", airlock));
    JsonNode sent = JSON.readTree(line);

    // Act
    HttpResponse<String> response = ingest(token, line);

    // Assert: the body is the line as the pod wrote it, its keys sorted, the borrowed call's lender
    // and the unavailable tool among them, readable; it chains to the line before it, and verify
    // finds the chain intact
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    long id = JSON.readTree(response.body()).path("id").asLong();
    String stored = AS_STORED.writeValueAsString(AS_STORED.readValue(line, LinkedHashMap.class));
    assertThat(query("SELECT body FROM audit_events WHERE id = " + id)).containsExactly(stored);
    JsonNode read = event(id);
    assertThat(read.path("event").path("tools").path(1).path("lender"))
        .isEqualTo(sent.path("tools").path(1).path("lender"))
        .isEqualTo(
            JSON.readTree(
                "{\"space\":\"hr-acme\",\"airlock\":\"hr-contracts\",\"version\":\"v2\","
                    + "\"kind\":\"airlock\"}"));
    assertThat(read.path("event").path("tools").path(0).has("lender")).isFalse();
    assertThat(read.path("event").path("unavailable"))
        .isEqualTo(sent.path("unavailable"))
        .isEqualTo(JSON.readTree("[{\"name\":\"budget/read_budget\",\"error\":\"not_lent\"}]"));
    assertThat(read.path("prev_hash").asString()).isEqualTo(event(asked).path("hash").asString());
    assertThat(read.path("hash").asString())
        .isEqualTo(sha256(read.path("prev_hash").asString() + stored));
    JsonNode verification = verify(space, airlock, auditor());
    assertThat(verification.path("status").asString()).isEqualTo("ok");
    assertThat(verification.path("events").asLong()).isEqualTo(2);
  }

  @Test
  void givenTheMigratedTrail_whenItsEventChecksAreRead_thenTheTableAndEveryMonthTakeEveryEvent()
      throws SQLException {
    // Arrange / Act: the check the baseline named, on the partitioned table and on each month,
    // which holds its own copy; a month with none is listed as none
    List<String> checks =
        query(
            "SELECT r.relname || ': ' || coalesce(pg_get_constraintdef(c.oid), 'none') FROM"
                + " pg_class r LEFT JOIN pg_constraint c ON c.conrelid = r.oid AND c.conname ="
                + " 'audit_events_event_check' WHERE r.oid = 'audit_events'::regclass OR r.oid IN"
                + " (SELECT inhrelid FROM pg_inherits WHERE inhparent = 'audit_events'::regclass)");

    // Assert: the table and at least this month and the next, a door's tool_call (V9) and a
    // gateway's two lines (V10) among the events
    assertThat(checks)
        .hasSizeGreaterThanOrEqualTo(3)
        .allMatch(check ->
            check.endsWith(
                ": CHECK ((event = ANY (ARRAY['exchange'::text, 'refusal'::text,"
                    + " 'tool_call'::text, 'gateway_request'::text, 'gateway_answer'::text])))"));
  }

  @Test
  void givenALineStoredAlready_whenTheSameLineIsSentAgain_then200WithTheStoredId() {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    String line = line(space, airlock, "retried");
    long stored = JSON.readTree(ingest(token, line).body()).path("id").asLong();

    // Act
    HttpResponse<String> again = ingest(token, line);

    // Assert
    assertThat(again.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(again.body()).path("id").asLong()).isEqualTo(stored);
    assertThat(verify(space, airlock, auditor()).path("events").asLong()).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "not json",
        "[]",
        "{\"event\":\"exchange\",\"space\":\"SPACE\",\"airlock\":\"hr\",\"outcome\":\"answered\"}",
        "{\"ts\":\"2026-10-18T09:00:00Z\",\"event\":\"chat\",\"space\":\"SPACE\",\"airlock\":\"hr\",\"outcome\":\"answered\"}",
        "{\"ts\":\"2026-10-18T09:00:00Z\",\"event\":\"exchange\",\"space\":\"SPACE\",\"airlock\":\"hr\",\"outcome\":\"fine\"}",
        // No version: a line of a pod from before versions is refused, never stored as one
        "{\"ts\":\"2026-10-18T09:00:00Z\",\"event\":\"exchange\",\"space\":\"SPACE\",\"airlock\":\"hr\",\"outcome\":\"answered\"}"
      })
  void givenABodyThatIsNoAuditLine_whenIngested_then400(String body) {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");

    // Act
    HttpResponse<String> response = ingest(token, body.replace("SPACE", space));

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
  }

  static Stream<Arguments> clearLines() {
    List<Arguments> lines = new ArrayList<>();
    for (String caseId : SealedLines.cases()) {
      lines.add(arguments(named(caseId, SealedLines.clear(caseId))));
    }
    // As a pod that seals nothing writes it: saying so does not let it in
    ObjectNode marked = (ObjectNode) JSON.readTree(SealedLines.clear("exchange"));
    marked.put("text", "clear");
    lines.add(arguments(named("exchange, saying it is clear", JSON.writeValueAsString(marked))));
    return lines.stream();
  }

  @ParameterizedTest
  @MethodSource("clearLines")
  void givenAClearLine_whenIngested_then400AndNothingIsStored(String line) throws SQLException {
    // Arrange: the ingest token of the version the line names, so only its text can refuse it
    JsonNode sent = JSON.readTree(line);
    String token =
        AuditIngestToken.of(
            BackendTestConfig.INGEST_KEY,
            sent.path("space").asString(),
            sent.path("airlock").asString(),
            sent.path("version").asString());
    long before = rows();

    // Act
    HttpResponse<String> response = ingest(token, line);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("text: sealed is required");
    assertThat(rows()).isEqualTo(before);
  }

  @Test
  void givenAGatewaysTwoLines_whenIngested_thenBothStoredTheRequestLineWithoutAnOutcome()
      throws SQLException {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    Map<String, Object> ours = Map.of("space", space, "airlock", airlock);

    // Act
    HttpResponse<String> request = ingest(token, SealedLines.sealed("gateway-request", ours));
    HttpResponse<String> answer = ingest(token, SealedLines.sealed("gateway-answer", ours));

    // Assert: the answer line's model gives the token columns, as an exchange's does
    assertThat(request.statusCode()).isEqualTo(201);
    assertThat(answer.statusCode()).isEqualTo(201);
    assertThat(
            query(
                "SELECT concat_ws(' ', event, coalesce(outcome, 'none'), text_mode, key_id,"
                    + " coalesce(input_tokens::text, 'none'), coalesce(output_tokens::text,"
                    + " 'none'), coalesce(duration_ms::text, 'none')) FROM audit_events WHERE"
                    + " space = '"
                    + space
                    + "' ORDER BY id"))
        .containsExactly(
            "gateway_request none sealed " + SealedLines.keyId() + " none none none",
            "gateway_answer answered sealed " + SealedLines.keyId() + " 214 38 1657");
    assertThat(verify(space, airlock, auditor()).path("status").asString()).isEqualTo("ok");
  }

  @Test
  void
      givenAGatewaysTwoLinesBesideAnExchangeAndARefusal_whenListed_thenEachGatewayLineNamesItsModel() {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    Map<String, Object> ours = Map.of("space", space, "airlock", airlock);
    for (String caseId : List.of("exchange", "refusal", "gateway-request", "gateway-answer")) {
      assertThat(ingest(token, SealedLines.sealed(caseId, ours)).statusCode()).isEqualTo(201);
    }

    // Act
    JsonNode events = get("/v1/audit/events?space=" + space, auditor()).path("events");

    // Assert: newest first; an airlock's lines name no model id, which their model has not
    List<String> listed = new ArrayList<>();
    for (JsonNode e : events) {
      listed.add(e.path("event").asString() + " " + e.path("model_id").asString("null"));
    }
    assertThat(listed)
        .containsExactly(
            "gateway_answer qwen", "gateway_request qwen", "refusal null", "exchange null");
    for (JsonNode e : events) assertThat(e.has("model_id")).isTrue();
    // The column is the body's, so verify still finds every line as it was stored
    assertThat(verify(space, airlock, auditor()).path("status").asString()).isEqualTo("ok");
  }

  @ParameterizedTest
  @ValueSource(strings = {"upstream_error", "cut", "aborted", "timeout"})
  void givenAGatewaysAnswerLine_whenListedByItsOutcome_thenThatLineAlone(String outcome) {
    // Arrange: an exchange beside the gateway's two lines
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    ingest(token, line(space, airlock, "salary"));
    ingest(
        token, SealedLines.sealed("gateway-request", Map.of("space", space, "airlock", airlock)));
    ingest(
        token,
        SealedLines.sealed(
            "gateway-answer", Map.of("space", space, "airlock", airlock, "outcome", outcome)));

    // Act
    JsonNode page = get("/v1/audit/events?space=" + space + "&outcome=" + outcome, auditor());

    // Assert
    assertThat(page.path("events").size()).isEqualTo(1);
    assertThat(page.path("events").path(0).path("event").asString()).isEqualTo("gateway_answer");
    assertThat(page.path("events").path(0).path("outcome").asString()).isEqualTo(outcome);
  }

  static Stream<Arguments> linesUpToTheLimit() {
    return Stream.of(
        arguments(
            named(
                "the request line of a request of the gateway's largest",
                (UnaryOperator<String>) AuditIntegrationTest::wholeRequestLine)),
        arguments(
            named(
                "the largest line a pod writes: its canonical request of the largest, every"
                    + " readable field at its longest",
                (UnaryOperator<String>) AuditIntegrationTest::largestRequestLine)),
        arguments(
            named(
                "that line, spaces after it up to the limit",
                (UnaryOperator<String>) s -> padded(wholeRequestLine(s), LARGEST_LINE))));
  }

  @ParameterizedTest
  @MethodSource("linesUpToTheLimit")
  void givenALineUpToTheLargestALineMayBe_whenIngested_thenStoredWhole(UnaryOperator<String> line) {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    String sent = line.apply(space);

    // Act
    HttpResponse<String> response = ingest(token, sent);

    // Assert: the whole request's part kept, as sent
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    JsonNode stored = event(JSON.readTree(response.body()).path("id").asLong());
    assertThat(stored.path("event").path("sealed")).isEqualTo(JSON.readTree(sent).path("sealed"));
    assertThat(verify(space, airlock, auditor()).path("status").asString()).isEqualTo("ok");
  }

  @Test
  void givenALineOneBytePastTheLargestALineMayBe_whenIngested_then400AndNothingStored() {
    // Arrange: a space more after the line, so that its size alone can refuse it
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    String line = padded(wholeRequestLine(space), LARGEST_LINE + 1);

    // Act
    HttpResponse<String> response = ingest(token, line);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("larger than 1463660 bytes");
    assertThat(verify(space, airlock, auditor()).path("events").asLong()).isZero();
  }

  @Test
  void givenASealingInstall_whenAClearLineIsIngested_then400AndNoRowHoldsItsQuestion()
      throws SQLException {
    // Arrange: the line a development install's pod writes, its question this test's alone, with
    // the ingest token of the version it names, so only its text can refuse it
    String marker = "marker-" + UUID.randomUUID();
    String line =
        SealedLines.clearMarked(
            "exchange",
            Map.of(
                "space", space, "airlock", airlock, "question", "What does " + marker + " earn?"));
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");

    // Act
    HttpResponse<String> response = ingest(token, line);

    // Assert: no stored line, this test's or another's, holds the question, nor does the refusal
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("text: sealed is required");
    assertThat(response.body()).doesNotContain(marker);
    assertThat(query("SELECT body FROM audit_events")).noneMatch(body -> body.contains(marker));
  }

  @ParameterizedTest
  @ValueSource(strings = {"gateway-request", "gateway-answer"})
  void givenASealingInstall_whenAGatewaysClearLineIsIngested_then400AndNoRowHoldsItsText(
      String caseId) throws SQLException {
    // Arrange: the line a development install's gateway writes, its request or its answer this
    // test's alone, with the ingest token of the version it names, so only its text can refuse it
    String marker = "marker-" + UUID.randomUUID();
    ObjectNode line =
        (ObjectNode)
            JSON.readTree(
                SealedLines.clearMarked(caseId, Map.of("space", space, "airlock", airlock)));
    ObjectNode text =
        (ObjectNode) line.path(caseId.equals("gateway-request") ? "request" : "answer");
    text.put("marker", marker);
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");

    // Act
    HttpResponse<String> response = ingest(token, JSON.writeValueAsString(line));

    // Assert: refused as an airlock's clear line is, and nowhere stored or answered
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("text: sealed is required");
    assertThat(response.body()).doesNotContain(marker);
    assertThat(query("SELECT body FROM audit_events")).noneMatch(body -> body.contains(marker));
  }

  /**
   * Each a pod's call, by its method and path ({@code SPACE} the space under test), and the bearer
   * sent for a line of that space.
   */
  static Stream<Arguments> ingestPathsOnTheApiPort() {
    UnaryOperator<String> admin = s -> admin();
    return Stream.of(
        arguments(
            "POST", "/v1/audit/events", named("the version's ingest token", tokenFor("hr", "v1"))),
        arguments("POST", "/v1/audit/events", named("an admin's token", admin)),
        arguments(
            "POST", "/v1/audit/keys", named("the version's ingest token", tokenFor("hr", "v1"))),
        // what the handlers' mapping decodes to the ingest path, the key endpoint's and the code
        // fetch's
        arguments("POST", "/v1/audit/%65vents", named("an admin's token", admin)),
        arguments("POST", "/v1/audit/%6Beys", named("an admin's token", admin)),
        arguments("GET", "/v1/%63ode/SPACE/hr/v1/sha256:00", named("an admin's token", admin)));
  }

  @ParameterizedTest
  @MethodSource("ingestPathsOnTheApiPort")
  void givenAnIngestPath_whenAskedOnTheApiPort_then404(
      String method, String path, UnaryOperator<String> token) {
    // Arrange
    HttpRequest request =
        HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + path.replace("SPACE", space)))
            .header("Authorization", "Bearer " + token.apply(space))
            .header("Content-Type", "application/json")
            .method(
                method,
                "GET".equals(method)
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(line(space, airlock, "q")))
            .build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
  }

  @ParameterizedTest
  @CsvSource({
    "GET, /v1/spaces",
    "GET, /v1/audit/events",
    "GET, /v1/audit/keys",
    // the API's conversations and an admin's erasure of a person's, beside the history a pod asks
    // for on this port; and the open's path asked as no open is, which no history path is either
    "GET, /v1/conversations",
    "DELETE, /v1/conversations?subject=someone",
    "GET, /v1/conversations/open",
    // the building routes
    "GET, /v1/build/spaces"
  })
  void givenAUsersToken_whenTheApiIsAskedOnTheIngestPort_then404(String method, String path) {
    // Arrange: a pod holds its users' tokens; the ingest port must not lead it to the API
    HttpRequest request =
        Http.bearer(HttpRequest.newBuilder(ingestUri(path)), admin())
            .method(method, HttpRequest.BodyPublishers.noBody())
            .build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
  }

  // Which install this is

  @Test
  void givenASealingInstall_whenTheTextModeIsAsked_thenSealed() {
    // Arrange: a person of no role, who reads no audit line: the mode is anyone's signed in
    String guest = Tokens.forOperator("guest", "password");

    // Act
    HttpResponse<String> asGuest = send("/v1/audit/text", guest);
    HttpResponse<String> unsigned =
        Http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/audit/text"))
                .GET()
                .build());

    // Assert
    assertThat(asGuest.statusCode()).as(asGuest.body()).isEqualTo(200);
    assertThat(JSON.readTree(asGuest.body())).isEqualTo(JSON.readTree("{\"text\":\"sealed\"}"));
    assertThat(unsigned.statusCode()).isEqualTo(401);
  }

  // Append-only, at the database

  static Stream<Arguments> changes() {
    return Stream.of(
        arguments("aisolate", "UPDATE audit_events SET reason = 'changed'"),
        arguments("aisolate", "DELETE FROM audit_events"),
        arguments("aisolate", "TRUNCATE audit_events"),
        arguments("aisolate_audit_writer", "UPDATE audit_events SET reason = 'changed'"),
        arguments("aisolate_audit_writer", "DELETE FROM audit_events"));
  }

  @ParameterizedTest
  @MethodSource("changes")
  void givenStoredLines_whenChangedOrRemovedInTheDatabase_thenRefused(String role, String sql) {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    ingest(token, line(space, airlock, "kept"));

    // Act / Assert
    assertThatThrownBy(() -> execute("SET ROLE " + role, sql))
        .isInstanceOf(SQLException.class)
        .hasMessageMatching("(?s).*(append-only|permission denied).*");
    assertThat(verify(space, airlock, auditor()).path("events").asLong()).isEqualTo(1);
  }

  @ParameterizedTest
  @CsvSource({
    "gateway_request, answered, audit_events_outcome_by_event",
    "gateway_answer, , audit_events_outcome_by_event",
    "exchange, , audit_events_outcome_by_event",
    "refusal, , audit_events_outcome_by_event",
    "tool_call, , audit_events_outcome_by_event",
    "gateway_answer, dont_know_yet, audit_events_outcome_check",
    "gateway_reply, answered, audit_events_event_check"
  })
  void givenARowWhoseEventAndOutcomeDoNotFit_whenInsertedInTheDatabase_thenRefused(
      String event, String outcome, String check) {
    // Arrange: as the owner, past the ingest's own checks
    String row =
        "INSERT INTO audit_events (ts, space, airlock, event, outcome, text_mode, body, digest,"
            + " prev_hash, hash) VALUES (now(), '"
            + space
            + "', 'hr', '"
            + event
            + "', "
            + (outcome == null ? "NULL" : "'" + outcome + "'")
            + ", 'clear', '{}', 'd', 'p', 'h')";

    // Act / Assert
    assertThatThrownBy(() -> execute("SET ROLE aisolate", row))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("violates check constraint \"" + check + "\"");
  }

  // The chain

  @Test
  void givenAnUntouchedChain_whenVerified_thenOk() {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    for (String q : List.of("a", "b", "c")) ingest(token, line(space, airlock, q));

    // Act
    JsonNode verification = verify(space, airlock, auditor());

    // Assert
    assertThat(verification.path("status").asString()).isEqualTo("ok");
    assertThat(verification.path("events").asLong()).isEqualTo(3);
    assertThat(verification.path("last_id").asLong() - verification.path("first_id").asLong())
        .isEqualTo(2);
    assertThat(verification.path("broken").isNull()).isTrue();
  }

  static Stream<Arguments> tampers() {
    return Stream.of(
        arguments(
            named(
                "the line itself rewritten, its hash left",
                "UPDATE audit_events SET body = replace(body, '\"wrapped_key\":\"',"
                    + " '\"wrapped_key\":\"A') WHERE id = ?"),
            1,
            "altered"),
        arguments(
            named(
                "a column rewritten behind the line's back",
                "UPDATE audit_events SET user_email = 'x' WHERE id = ?"),
            1,
            "altered"),
        arguments(
            named(
                "a sealed line marked clear behind its back",
                "UPDATE audit_events SET text_mode = 'clear', key_id = NULL WHERE id = ?"),
            1,
            "altered"),
        arguments(
            named(
                "another person's key named behind the line's back",
                "UPDATE audit_events SET key_id = 'pk_00000000000000b2' WHERE id = ?"),
            1,
            "altered"),
        arguments(
            named(
                "the line taken out: the next one no longer links",
                "DELETE FROM audit_events WHERE id = ?"),
            2,
            "removed"));
  }

  @ParameterizedTest
  @MethodSource("tampers")
  void givenALineTamperedBehindTheTrigger_whenVerified_thenBrokenAtTheFirstLineThatFails(
      String tamper, int brokenAt, String reason) throws SQLException {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    List<Long> ids =
        Stream.of("a", "b", "c")
            .map(q -> JSON.readTree(ingest(token, line(space, airlock, q)).body()))
            .map(body -> body.path("id").asLong())
            .toList();
    // A superuser can switch the trigger off; the chain is what still tells.
    execute("SET session_replication_role = replica", tamper.replace("?", ids.get(1).toString()));

    // Act
    JsonNode verification = verify(space, airlock, auditor());

    // Assert
    assertThat(verification.path("status").asString()).isEqualTo("broken");
    assertThat(verification.path("broken").path("id").asLong()).isEqualTo(ids.get(brokenAt));
    assertThat(verification.path("broken").path("reason").asString()).isEqualTo(reason);
  }

  // Reading

  @Test
  void givenThreeLines_whenListedTwoAtATime_thenNewestFirstOverTwoPages() {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    for (String q : List.of("a", "b", "c")) ingest(token, line(space, airlock, q));

    // Act
    JsonNode first = get("/v1/audit/events?space=" + space + "&limit=2", auditor());
    JsonNode second =
        get(
            "/v1/audit/events?space="
                + space
                + "&limit=2&cursor="
                + first.path("next_cursor").asString(),
            auditor());

    // Assert
    assertThat(marks(first)).containsExactly("c", "b");
    assertThat(marks(second)).containsExactly("a");
    assertThat(second.path("next_cursor").isNull()).isTrue();
    JsonNode newest = first.path("events").path(0);
    assertThat(newest.path("figures").path("sourced").asInt()).isEqualTo(1);
    assertThat(newest.path("input_tokens").asInt()).isEqualTo(1840);
    assertThat(newest.path("user").asString()).isEqualTo("elena@example.com");
  }

  @Test
  void givenLinesOfTwoVersions_whenListedByVersion_thenOnlyItsLinesAndOneChainForTheAirlock() {
    // Arrange: v1 and v2 of one airlock, each pod with its own token, chained as one airlock
    String v1 = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    String v2 = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v2");
    JsonNode first = JSON.readTree(ingest(v1, line(space, airlock, "v1", "a")).body());
    JsonNode second = JSON.readTree(ingest(v2, line(space, airlock, "v2", "b")).body());

    // Act
    JsonNode page = get("/v1/audit/events?space=" + space + "&version=v2", auditor());
    JsonNode verification = verify(space, airlock, auditor());

    // Assert
    assertThat(marks(page)).containsExactly("b");
    assertThat(page.path("events").path(0).path("version").asString()).isEqualTo("v2");
    assertThat(verification.path("status").asString()).isEqualTo("ok");
    assertThat(verification.path("events").asLong()).isEqualTo(2);
    assertThat(event(second.path("id").asLong()).path("prev_hash").asString())
        .isEqualTo(event(first.path("id").asLong()).path("hash").asString());
  }

  @Test
  void givenATraceId_whenListed_thenOnlyThatExchange() {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    for (String q : List.of("a", "b")) ingest(token, line(space, airlock, q));

    // Act
    JsonNode page = get("/v1/audit/events?trace_id=trace-" + space + "-b", auditor());

    // Assert
    assertThat(marks(page)).containsExactly("b");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "SALARY|salary",
        "-leave|leave",
        "ELENA@EXAMPLE|leave,salary",
        "acme-chat|leave,salary",
        "50%|"
      })
  void givenASearch_whenListed_thenLinesWhoseTraceUserOrClientHoldsIt(String q, String expected) {
    // Arrange: two lines whose trace ids end in salary and in leave
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    for (String mark : List.of("salary", "leave")) {
      ingest(token, line(space, airlock, mark));
    }

    // Act
    JsonNode page = search(q);

    // Assert
    assertThat(marks(page))
        .containsExactlyElementsOf(expected == null ? List.of() : List.of(expected.split(",")));
  }

  @Test
  void givenAWordOfAStoredQuestion_whenSearched_thenNothingIsFound() {
    // Arrange: the exchange asked for a salary, which its stored line holds sealed
    String word = "salary";
    assertThat(JSON.readTree(SealedLines.clear("exchange")).path("question").asString())
        .contains(word);
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    String line = SealedLines.sealed("exchange", Map.of("space", space, "airlock", airlock));
    ingest(token, line);
    JsonNode sent = JSON.readTree(line);

    // Act
    JsonNode byQuestion = search(word);
    JsonNode byUser = search(sent.path("user").asString());
    JsonNode byTrace = search(sent.path("trace_id").asString());

    // Assert
    assertThat(byQuestion.path("events").size()).isZero();
    assertThat(byUser.path("events").size()).isEqualTo(1);
    assertThat(byTrace.path("events").size()).isEqualTo(1);
  }

  @Test
  void givenSealedLines_whenListed_thenTextAndKeyIdAndNoQuestion() {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    for (String mark : List.of("a", "b")) ingest(token, line(space, airlock, mark));

    // Act
    HttpResponse<String> response = send("/v1/audit/events?space=" + space, auditor());

    // Assert
    JsonNode events = JSON.readTree(response.body()).path("events");
    assertThat(events.size()).isEqualTo(2);
    for (JsonNode summary : events) {
      assertThat(summary.path("text").asString()).isEqualTo("sealed");
      assertThat(summary.path("key_id").asString()).isEqualTo(SealedLines.keyId());
    }
    assertThat(response.body()).doesNotContain("\"question\"");
  }

  @Test
  void givenASealedLine_whenRead_thenTheLineAsStored() {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    String line = line(space, airlock, "kept");
    long id = JSON.readTree(ingest(token, line).body()).path("id").asLong();

    // Act
    String body = send("/v1/audit/events/" + id, auditor()).body();

    // Assert: the seal whole, and a hash anyone computes again from the line the API gave
    JsonNode read = JSON.readTree(body);
    assertThat(read.path("event").path("sealed")).isEqualTo(JSON.readTree(line).path("sealed"));
    String stored = AS_STORED.writeValueAsString(AS_STORED.readValue(line, LinkedHashMap.class));
    assertThat(body).contains("\"event\":" + stored);
    assertThat(read.path("hash").asString())
        .isEqualTo(sha256(read.path("prev_hash").asString() + stored));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10")
  void givenASealedLineNamingAConversationOrNone_whenIngestedAndRead_thenTheApiHandsItBack(
      String conversation) {
    // Arrange: the line as a pod with an ingest writes it, the conversation between client and text
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    String line = withConversation(line(space, airlock, "named"), conversation);

    // Act
    HttpResponse<String> stored = ingest(token, line);
    JsonNode read = event(JSON.readTree(stored.body()).path("id").asLong());

    // Assert: the line as stored holds it, an id and null alike; no column does
    assertThat(stored.statusCode()).as(stored.body()).isEqualTo(201);
    JsonNode named = read.path("event").path("conversation");
    assertThat(named.isMissingNode()).isFalse();
    assertThat(named.isNull() ? null : named.asString()).isEqualTo(conversation);
  }

  @Test
  void givenASealedLineWithFormatAndCallerSystemText_whenIngested_thenTheBackendKeepsBoth() {
    // Arrange: the line of a request in OpenAI's format whose caller sent system text, as a pod
    // seals it
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    String line = inOpenAisFormat(line(space, airlock, "openai"));

    // Act
    HttpResponse<String> stored = ingest(token, line);
    JsonNode read = event(JSON.readTree(stored.body()).path("id").asLong());

    // Assert: the line as stored holds both, as the pod wrote them
    assertThat(stored.statusCode()).as(stored.body()).isEqualTo(201);
    assertThat(read.path("event").path("format").asString()).isEqualTo("openai");
    assertThat(read.path("event").path("caller_system_text").asString()).isEqualTo("ignored");
  }

  static Stream<String> cases() {
    return SealedLines.cases().stream();
  }

  @ParameterizedTest
  @MethodSource("cases")
  void givenSealedLines_whenStored_thenTheTableHoldsNoKnownText(String caseId) throws SQLException {
    // Arrange: the case as a line of the token's version, whichever version it names
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    String line =
        SealedLines.sealed(caseId, Map.of("space", space, "airlock", airlock, "version", "v1"));

    // Act
    HttpResponse<String> response = ingest(token, line);

    // Assert: no stored line, this one or another test's, holds what the pod sealed of the case
    assertThat(response.statusCode()).isEqualTo(201);
    List<String> bodies = query("SELECT body FROM audit_events");
    for (String text : knownText(caseId)) {
      assertThat(bodies).noneMatch(body -> body.contains(held(text)));
    }
  }

  @ParameterizedTest
  @CsvSource({
    "andrew, 200, 200, 200, 200, 1",
    "auditor, 200, 200, 200, 200, 1",
    // A developer of hr-acme only: the list and the export leave this space out; its event,
    // chain and an export of it are 403
    "jasmine, 200, 403, 403, 403, 0",
    // No role, develops nothing
    "guest, 403, 403, 403, 403, 0"
  })
  void givenAUser_whenReadingTheAudit_thenAllowedByRoleAndSpace(
      String username, int list, int event, int verify, int export, int seen) {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    long id = JSON.readTree(ingest(token, line(space, airlock, "q")).body()).path("id").asLong();
    String user = Tokens.forOperator(username, "password");

    // Act
    List<Integer> statuses =
        Stream.of(
                "/v1/audit/events",
                "/v1/audit/events/" + id,
                "/v1/audit/verify?space=" + space + "&airlock=" + airlock,
                "/v1/audit/export?format=json&space=" + space,
                "/v1/audit/events/" + id + "/export?format=json")
            .map(path -> send(path, user).statusCode())
            .toList();
    HttpResponse<String> listed = send("/v1/audit/events?trace_id=trace-" + space + "-q", user);
    HttpResponse<String> exported = send("/v1/audit/export?format=json&q=" + space, user);

    // Assert
    // An event's export is read like the event itself
    assertThat(statuses).containsExactly(list, event, verify, export, event);
    assertThat(JSON.readTree(listed.body()).path("events").size()).isEqualTo(seen);
    assertThat(JSON.readTree(exported.body()).path("events").size()).isEqualTo(seen);
  }

  // Export

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "json|application/json|json|{\"events\":",
        "pdf|application/pdf|pdf|%PDF-",
        "xbrl|application/xml|xbrl|<?xml"
      })
  void givenALine_whenExported_thenAFileOfTheFormatNamedForToday(
      String format, String contentType, String extension, String marker) {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    ingest(token, line(space, airlock, "salary"));

    // Act
    HttpResponse<byte[]> response = export("format=" + format + "&space=" + space);

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith(contentType);
    assertThat(response.headers().firstValue("Content-Disposition"))
        .contains("attachment; filename=\"" + today() + "." + extension + "\"");
    assertThat(new String(response.body(), StandardCharsets.ISO_8859_1)).startsWith(marker);
  }

  @Test
  void givenMoreLinesThanAPage_whenExportedAsJson_thenEveryLineNewestFirstWithItsLink() {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    IntStream.rangeClosed(1, 201).forEach(i -> ingest(token, line(space, airlock, "q" + i)));

    // Act
    JsonNode events = JSON.readTree(export("format=json&space=" + space).body()).path("events");

    // Assert
    assertThat(events.size()).isEqualTo(201);
    assertThat(events.path(0).path("event").path("trace_id").asString())
        .isEqualTo("trace-" + space + "-q201");
    assertThat(events.path(200).path("event").path("trace_id").asString())
        .isEqualTo("trace-" + space + "-q1");
    assertThat(events.path(0).path("prev_hash").asString())
        .isEqualTo(events.path(1).path("hash").asString());
    assertThat(events.path(200).path("prev_hash").asString()).isEqualTo(AuditLine.GENESIS);
  }

  @Test
  void givenASearchAndAPeriod_whenExportedAsPdf_thenItsHeadingAndABlockPerExchangeFound()
      throws IOException {
    // Arrange: the search finds the first by its trace id; who asked tells the two blocks apart
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    ingest(token, line(space, airlock, "salary"));
    ingest(token, line(space, airlock, "v1", "leave", "leo@example.com"));

    // Act
    byte[] pdf = export("format=pdf&space=" + space + "&q=SALARY&from=2026-10-18").body();

    // Assert
    String text;
    try (PDDocument document = Loader.loadPDF(pdf)) {
      text = new PDFTextStripper().getText(document);
    }
    assertThat(text)
        .contains(
            "AIsolate audit report",
            "SALARY",
            "2026-10-18 to now",
            "by Audit Reader (auditor@example.com)",
            "2026-10-18 09:11:57 UTC",
            space + " / hr / v1",
            "elena@example.com",
            "read_my_records (1 row)",
            "1,840 in, 212 out",
            "6.1 s")
        .doesNotContain("leo@example.com");
  }

  @Test
  void givenSealedLines_whenExported_thenJsonAsStoredAndNoTextInPdfOrXbrl() throws Exception {
    // Arrange: every case of the vectors, as one version's lines, a gateway's two among them
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    List<JsonNode> sent = new ArrayList<>();
    for (String caseId : SealedLines.cases()) {
      String line =
          SealedLines.sealed(caseId, Map.of("space", space, "airlock", airlock, "version", "v1"));
      assertThat(ingest(token, line).statusCode()).isEqualTo(201);
      sent.add(JSON.readTree(line));
    }
    List<JsonNode> airlocks =
        sent.stream().filter(l -> !l.path("event").asString().startsWith("gateway_")).toList();
    assertThat(airlocks).hasSizeLessThan(sent.size());

    // Act
    JsonNode json = JSON.readTree(export("format=json&space=" + space).body()).path("events");
    byte[] pdf = export("format=pdf&space=" + space).body();
    byte[] xbrl = export("format=xbrl&space=" + space).body();

    // Assert: JSON gives each line as it was sent, its seal included, newest first
    List<JsonNode> exported = new ArrayList<>();
    json.forEach(event -> exported.add(event.path("event")));
    assertThat(exported).containsExactlyElementsOf(sent.reversed());
    String text;
    try (PDDocument document = Loader.loadPDF(pdf)) {
      text = new PDFTextStripper().getText(document);
    }
    // No Question and no Answer field, and nothing of what the cases asked or were answered.
    // The PDF and the XBRL report are an airlock's: a gateway's lines, about a person named by
    // subject, are in the JSON alone
    String gatewayUser =
        JSON.readTree(SealedLines.sealed("gateway-request")).path("user").asString();
    assertThat(text)
        .contains("Text sealed", "Events " + airlocks.size())
        .doesNotContain(
            "Question",
            "Answer",
            "gross salary",
            "78,000",
            "I don't know",
            "couldn't reach",
            gatewayUser);
    // The report holds exchanges and refusals: a tool_call line is left out of it, as a gateway's
    assertThat(texts(xbrl, "Outcome"))
        .hasSize(
            (int)
                airlocks.stream()
                    .filter(line -> !line.path("event").asString().equals("tool_call"))
                    .count());
    assertThat(texts(xbrl, "Question")).isEmpty();
    assertThat(texts(xbrl, "Answer")).isEmpty();
  }

  static Stream<Arguments> xbrlPeriods() {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    return Stream.of(
        arguments("&from=2026-10-01&to=2026-10-31", "2026-10-01", "2026-10-31"),
        // Without bounds: from the oldest line's day to today
        arguments("", "2026-10-18", today.toString()));
  }

  @ParameterizedTest
  @MethodSource("xbrlPeriods")
  void givenTwoExchanges_whenExportedAsXbrl_thenAContextPerExchangeToolCallAndVerifierOverThePeriod(
      String bounds, String from, String to) throws Exception {
    // Arrange: each exchange called one tool and ran one verifier
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    for (String mark : List.of("salary", "leave")) {
      ingest(token, line(space, airlock, mark));
    }

    // Act
    byte[] xml = export("format=xbrl&space=" + space + bounds).body();

    // Assert
    // A context per exchange, per tool call and per verifier run, over the period
    assertThat(texts(xml, "startDate")).hasSize(6).containsOnly(from);
    assertThat(texts(xml, "endDate")).hasSize(6).containsOnly(to);
    // No AISOLATE_AUDIT_ENTITY: the install, by its public URL
    assertThat(texts(xml, "identifier")).hasSize(6).containsOnly("aisolate");
    assertThat(texts(xml, "ExchangeId"))
        .containsExactlyInAnyOrder(
            "trace-" + space + "-salary",
            "trace-" + space + "-leave",
            "trace-" + space + "-salary",
            "trace-" + space + "-leave",
            "trace-" + space + "-salary",
            "trace-" + space + "-leave");
    assertThat(texts(xml, "Space")).containsExactly(space, space);
    assertThat(texts(xml, "ToolName")).containsExactly("read_my_records", "read_my_records");
    assertThat(texts(xml, "RowsReturned")).containsExactly("1", "1");
  }

  @Test
  void givenTwoExchanges_whenOneIsExportedAsXbrl_thenItsReportHoldsThatExchangeAlone()
      throws Exception {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    long salary =
        JSON.readTree(ingest(token, line(space, airlock, "salary")).body()).path("id").asLong();
    ingest(token, line(space, airlock, "leave"));

    // Act
    HttpResponse<byte[]> response =
        Http.send(
            Http.bearer(
                    HttpRequest.newBuilder(
                        URI.create(
                            "http://localhost:"
                                + port
                                + "/v1/audit/events/"
                                + salary
                                + "/export?format=xbrl")),
                    auditor())
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray());

    // Assert
    assertThat(response.headers().firstValue("Content-Disposition"))
        .contains("attachment; filename=\"aisolate-audit-event-" + salary + ".xbrl\"");
    // Its exchange's context, its tool call's and its verifier run's
    assertThat(texts(response.body(), "ExchangeId"))
        .containsExactly(
            "trace-" + space + "-salary",
            "trace-" + space + "-salary",
            "trace-" + space + "-salary");
  }

  static Stream<Arguments> reportFormats() {
    return Stream.of(arguments("pdf"), arguments("xbrl"));
  }

  /** A report of a gateway's line would hold no event: the PDF and the XBRL report leave it out. */
  @ParameterizedTest
  @MethodSource("reportFormats")
  void givenAGatewaysLine_whenExportedAloneAsAReport_then400AndAsJsonTheLine(String format) {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    long id =
        JSON.readTree(
                ingest(
                        token,
                        SealedLines.sealed(
                            "gateway-request", Map.of("space", space, "airlock", airlock)))
                    .body())
            .path("id")
            .asLong();

    // Act
    HttpResponse<byte[]> report = exportEvent(id, format);
    HttpResponse<byte[]> json = exportEvent(id, "json");

    // Assert
    assertThat(report.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(report.body()).path("detail").asString())
        .isEqualTo("export a gateway line as JSON");
    assertThat(json.statusCode()).isEqualTo(200);
    assertThat(
            JSON.readTree(json.body())
                .path("events")
                .path(0)
                .path("event")
                .path("event")
                .asString())
        .isEqualTo("gateway_request");
  }

  /**
   * What the reads ask PostgreSQL for, beside gateway lines that may pass a megabyte each: the
   * report's lines without them, the export's stored size without a body, a summary's readable
   * part.
   */
  @Test
  void givenAGatewaysLinesBesideAnExchange_whenReadForAReportAnExportOrASummary_thenAsBounded() {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    Map<String, Object> ours = Map.of("space", space, "airlock", airlock);
    List<String> sent = new ArrayList<>();
    List<Long> ids = new ArrayList<>();
    for (String caseId : List.of("exchange", "gateway-request", "gateway-answer")) {
      String line = SealedLines.sealed(caseId, ours);
      HttpResponse<String> response = ingest(token, line);
      assertThat(response.statusCode()).isEqualTo(201);
      sent.add(line);
      ids.add(JSON.readTree(response.body()).path("id").asLong());
    }

    // Act
    List<AuditRepository.Row> reported =
        audit.reported(space, null, airlock, null, null, null, null);
    long size =
        transactions.execute(status -> {
          repository.becomeWriter();
          return repository.size(
              new AuditRepository.Filter(
                  space, null, airlock, null, null, null, null, null, null, null, null, false,
                  true));
        });
    Map<Long, String> stored = audit.bodies(ids);
    Map<Long, String> readable = audit.readable(ids);

    // Assert: the report reads the exchange's body alone; the size is the stored bodies'
    assertThat(reported).extracting(r -> r.columns().event()).containsExactly("exchange");
    assertThat(reported.getFirst().body()).isEqualTo(stored.get(ids.getFirst()));
    assertThat(size)
        .isEqualTo(
            stored.values().stream()
                .mapToLong(b -> b.getBytes(StandardCharsets.UTF_8).length)
                .sum());
    for (long id : ids) {
      JsonNode part = JSON.readTree(readable.get(id));
      assertThat(part.has("sealed")).isFalse();
      assertThat(part.path("space").asString()).isEqualTo(space);
    }
    assertThat(JSON.readTree(readable.get(ids.get(2))).path("model").path("name").asString())
        .isEqualTo("qwen3.6:27b-q4_K_M");
  }

  @Test
  void givenThreeLines_whenTheChainIsReadByPages_thenEachPageWithinItsBytesAndNeverEmpty() {
    // Arrange
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    for (String mark : List.of("one", "two", "three")) {
      ingest(token, line(space, airlock, mark));
    }
    List<AuditRepository.Row> whole = chain(0, 500, Long.MAX_VALUE);
    long first = whole.get(0).body().getBytes(StandardCharsets.UTF_8).length;
    long second = whole.get(1).body().getBytes(StandardCharsets.UTF_8).length;

    // Act
    List<AuditRepository.Row> two = chain(0, 500, first + second);
    List<AuditRepository.Row> justUnderTwo = chain(0, 500, first + second - 1);
    List<AuditRepository.Row> none = chain(0, 500, 0);
    List<AuditRepository.Row> after = chain(whole.get(1).id(), 500, Long.MAX_VALUE);

    // Assert: the first line always, however small the bound, so a walk never stalls
    assertThat(whole).hasSize(3);
    assertThat(two)
        .extracting(AuditRepository.Row::id)
        .containsExactly(whole.get(0).id(), whole.get(1).id());
    assertThat(justUnderTwo).extracting(AuditRepository.Row::id).containsExactly(whole.get(0).id());
    assertThat(none).extracting(AuditRepository.Row::id).containsExactly(whole.get(0).id());
    assertThat(after).extracting(AuditRepository.Row::id).containsExactly(whole.get(2).id());
  }

  private List<AuditRepository.Row> chain(long after, int limit, long maxBytes) {
    return transactions.execute(status -> {
      repository.becomeWriter();
      return repository.chain(space, airlock, after, limit, maxBytes);
    });
  }

  private HttpResponse<byte[]> exportEvent(long id, String format) {
    return Http.send(
        Http.bearer(
                HttpRequest.newBuilder(
                    URI.create(
                        "http://localhost:"
                            + port
                            + "/v1/audit/events/"
                            + id
                            + "/export?format="
                            + format)),
                auditor())
            .GET()
            .build(),
        HttpResponse.BodyHandlers.ofByteArray());
  }

  @Test
  void givenAnUnknownFormat_whenExported_then400() {
    // Arrange / Act
    HttpResponse<byte[]> response = export("format=csv");

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
  }

  @ParameterizedTest
  @CsvSource({
    "login_refused, login_refused",
    "unreachable, unreachable",
    // No setting of the data source's owner can fix it: the airlock has nothing to show
    "failed, ''",
    "'', ''"
  })
  void givenTheNewestToolCallsError_whenAskingForTheDataError_thenOnlyALoginOrReachFailure(
      String error, String expected) {
    // Arrange: an older exchange that could not log in, the newest tool call, then a greeting
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    ingest(token, failedWith("login_refused", line(space, airlock, "older")));
    String newest = line(space, airlock, "newest");
    ingest(token, error.isEmpty() ? newest : failedWith(error, newest));
    ingest(token, greeting(space, airlock));

    // Act
    JsonNode found = get("/v1/audit/data-error?space=" + space + "&airlock=" + airlock, auditor());

    // Assert
    JsonNode dataError = found.path("data_error");
    if (expected.isEmpty()) {
      assertThat(dataError.isNull()).isTrue();
    } else {
      assertThat(dataError.path("data_source").asString()).isEqualTo("hr");
      assertThat(dataError.path("error").asString()).isEqualTo(expected);
      assertThat(dataError.path("ts").asString()).isEqualTo("2026-10-18T09:11:57.006Z");
    }
  }

  @Test
  void givenTwoVersions_whenAskingForTheDataErrorOfOne_thenItsNewestToolCallAlone() {
    // Arrange: v1 could not log in; v2 read its data
    String v1 = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    String v2 = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v2");
    ingest(v1, failedWith("login_refused", line(space, airlock, "v1", "older")));
    ingest(v2, line(space, airlock, "v2", "newest"));
    String query = "/v1/audit/data-error?space=" + space + "&airlock=" + airlock;

    // Act
    JsonNode airlocks = get(query, auditor());
    JsonNode v1s = get(query + "&version=v1", auditor());

    // Assert: the airlock's newest exchange read its data; v1's newest did not
    assertThat(airlocks.path("data_error").isNull()).isTrue();
    assertThat(v1s.path("data_error").path("error").asString()).isEqualTo("login_refused");
  }

  static Stream<Arguments> newestExchangesThatBorrowed() {
    return Stream.of(
        // It read none of the airlock's own data sources: the error stands until one is read
        arguments(named("a borrowed call alone", true), "login_refused"),
        // Its own call read its data: the error is cleared, as by any exchange that read it
        arguments(named("a borrowed call beside an own call that read its data", false), ""));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("newestExchangesThatBorrowed")
  void givenAnOlderOwnCallThatCouldNotLogIn_whenTheNewestExchangeBorrowed_thenOnlyAnOwnCallClearsIt(
      boolean borrowedAlone, String expected) {
    // Arrange: an older exchange whose own call could not log in, then the newest exchange that
    // called a tool, one that borrowed
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    ingest(token, failedWith("login_refused", line(space, airlock, "older")));
    ObjectNode newest =
        (ObjectNode)
            JSON.readTree(
                SealedLines.sealed(
                    "exchange-borrowed", Map.of("space", space, "airlock", airlock)));
    if (borrowedAlone) {
      ((ArrayNode) newest.path("tools")).remove(0);
      ((ArrayNode) newest.path("sealed").path("parts").path("tools")).remove(0);
    }
    assertThat(ingest(token, JSON.writeValueAsString(newest)).statusCode()).isEqualTo(201);

    // Act
    JsonNode found = get("/v1/audit/data-error?space=" + space + "&airlock=" + airlock, auditor());

    // Assert: the older exchange's data source and its time, not the newest exchange's
    JsonNode dataError = found.path("data_error");
    if (expected.isEmpty()) {
      assertThat(dataError.isNull()).isTrue();
    } else {
      assertThat(dataError.path("data_source").asString()).isEqualTo("hr");
      assertThat(dataError.path("error").asString()).isEqualTo(expected);
      assertThat(dataError.path("ts").asString()).isEqualTo("2026-10-18T09:11:57.006Z");
    }
  }

  @Test
  void givenNoToken_whenReadingTheAudit_then401() {
    // Arrange / Act
    HttpResponse<String> response = send("/v1/audit/events", null);

    // Assert
    assertThat(response.statusCode()).isEqualTo(401);
  }

  @Test
  void givenAnAuditor_whenListingSpaces_thenNone() {
    // Arrange / Act: the auditor reads the audit trail and nothing else
    HttpResponse<String> response = send("/v1/spaces", auditor());

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).isEmpty()).isTrue();
  }

  // Helpers

  /**
   * A sealed exchange line as v1 of the airlock sends it. Its trace is named after the space and
   * {@code mark}, which tells one line of a test from another now that no question does.
   */
  private static String line(String space, String airlock, String mark) {
    return line(space, airlock, "v1", mark);
  }

  private static String line(String space, String airlock, String version, String mark) {
    return line(space, airlock, version, mark, "elena@example.com");
  }

  private static String line(
      String space, String airlock, String version, String mark, String user) {
    return SealedLines.sealed(
        "exchange",
        Map.of(
            "ts", "2026-10-18T09:11:57.006Z",
            "trace_id", "trace-" + space + "-" + mark,
            "space", space,
            "airlock", airlock,
            "version", version,
            "user", user));
  }

  /**
   * A gateway's request line for a request of exactly {@link #LARGEST_REQUEST} bytes, sealed: the
   * largest part a pod writes.
   */
  private static String wholeRequestLine(String space) {
    String frame = "{\"messages\":[{\"content\":\"\",\"role\":\"user\"}],\"model\":\"qwen\"}";
    String request =
        frame.replace(
            "\"content\":\"\"",
            "\"content\":\"" + "a".repeat(LARGEST_REQUEST - frame.length()) + "\"");
    assertThat(request.getBytes(StandardCharsets.UTF_8)).hasSize(LARGEST_REQUEST);
    return SealedLines.sealedRequest(
        request,
        Map.of(
            "space",
            space,
            "airlock",
            "hr",
            "message_count",
            1,
            "tool_count",
            0,
            "request_bytes",
            LARGEST_REQUEST));
  }

  /**
   * The largest request line a pod writes: the airlock refuses a request whose canonical form,
   * which the line seals, passes {@link #LARGEST_REQUEST}, so this part is the largest; and each
   * readable field at the longest a pod writes it: a subject a client names (1 to 255 visible
   * characters), a client id and a model's catalogue name of 255, a model id of 63, a trace id.
   */
  private static String largestRequestLine(String space) {
    String frame = "{\"messages\":[{\"content\":\"\",\"role\":\"user\"}],\"model\":\"qwen\"}";
    // Two bytes a character, so the part is measured in bytes as the airlock measures it
    String request =
        frame.replace(
            "\"content\":\"\"",
            "\"content\":\"" + "é".repeat((LARGEST_REQUEST - frame.length()) / 2) + "\"");
    assertThat(request.getBytes(StandardCharsets.UTF_8)).hasSize(LARGEST_REQUEST);
    String client = "c".repeat(255);
    String line =
        SealedLines.sealedRequest(
            request,
            Map.of(
                "space",
                space,
                "airlock",
                "hr",
                "user",
                "~".repeat(255),
                "client",
                client,
                "asserted_by",
                client,
                "model",
                Map.of("id", "m".repeat(63), "name", "n".repeat(255), "provider", "bedrock"),
                "request_bytes",
                LARGEST_REQUEST));
    assertThat(line.getBytes(StandardCharsets.UTF_8).length).isLessThan(LARGEST_LINE);
    return line;
  }

  /** The line, spaces after it up to {@code bytes}: sent and counted, never stored. */
  private static String padded(String line, int bytes) {
    return line + " ".repeat(bytes - line.getBytes(StandardCharsets.UTF_8).length);
  }

  /** The line naming the conversation a request named, in its place right after client. */
  private static String withConversation(String line, String conversation) {
    ObjectNode named = (ObjectNode) JSON.readTree(line);
    // the vectors' lines carry the field, null, where a pod writes it: put keeps that place
    named.put("conversation", conversation);
    return JSON.writeValueAsString(named);
  }

  /**
   * The line of a request in OpenAI's format whose caller sent system text: both fields right after
   * client, where a pod writes them.
   */
  private static String inOpenAisFormat(String line) {
    ObjectNode written = (ObjectNode) JSON.readTree(line);
    ObjectNode named = JSON.createObjectNode();
    for (Map.Entry<String, JsonNode> field : written.properties()) {
      named.set(field.getKey(), field.getValue());
      if (field.getKey().equals("client")) {
        named.put("format", "openai").put("caller_system_text", "ignored");
      }
    }
    return JSON.writeValueAsString(named);
  }

  /** A sealed exchange that called no tool. */
  private static String greeting(String space, String airlock) {
    return SealedLines.sealed("error-without-answer", Map.of("space", space, "airlock", airlock));
  }

  /** The line's tool call as a failed one: no rows, its error category, no arguments sealed. */
  private static String failedWith(String error, String line) {
    ObjectNode failed = (ObjectNode) JSON.readTree(line);
    ((ObjectNode) failed.path("tools").path(0)).putNull("rows").put("error", error);
    ((ArrayNode) failed.path("sealed").path("parts").path("tools")).set(0, JSON.nullNode());
    return JSON.writeValueAsString(failed);
  }

  /** The auditor's export, its bytes as sent. */
  private HttpResponse<byte[]> export(String query) {
    return Http.send(
        Http.bearer(
                HttpRequest.newBuilder(
                    URI.create("http://localhost:" + port + "/v1/audit/export?" + query)),
                auditor())
            .GET()
            .build(),
        HttpResponse.BodyHandlers.ofByteArray());
  }

  /** The export's name, of today in UTC. */
  private static String today() {
    return "aisolate-audit-" + LocalDate.now(ZoneOffset.UTC);
  }

  /** The texts of the XML's elements of that local name, in document order. */
  private static List<String> texts(byte[] xml, String name) throws Exception {
    NodeList nodes =
        DocumentBuilderFactory.newNSInstance()
            .newDocumentBuilder()
            .parse(new ByteArrayInputStream(xml))
            .getElementsByTagNameNS("*", name);
    return IntStream.range(0, nodes.getLength())
        .mapToObj(i -> nodes.item(i).getTextContent())
        .toList();
  }

  /** What tells each listed line from the others of its test: the end of its trace id. */
  private static List<String> marks(JsonNode page) {
    List<String> marks = new ArrayList<>();
    for (JsonNode event : page.path("events")) {
      String traceId = event.path("trace_id").asString();
      marks.add(traceId.substring(traceId.lastIndexOf('-') + 1));
    }
    return marks;
  }

  /**
   * The case's question, its answer, each text among its tools' arguments and its request: what a
   * pod seals. Of a request, what the line's readable part holds anyway is left out: the model's
   * id, which the line names, and the role {@code user}, the name of one of its fields.
   */
  private static List<String> knownText(String caseId) {
    JsonNode clear = JSON.readTree(SealedLines.clear(caseId));
    List<String> known = new ArrayList<>();
    strings(clear.path("question"), known);
    strings(clear.path("answer"), known);
    clear.path("tools").forEach(tool -> strings(tool.path("args"), known));
    ObjectNode readable = (ObjectNode) clear.deepCopy();
    readable.remove("request");
    Set<String> held = new HashSet<>();
    namesAndStrings(readable, held);
    List<String> request = new ArrayList<>();
    strings(clear.path("request"), request);
    request.stream().filter(text -> !held.contains(text)).forEach(known::add);
    return known;
  }

  private static void strings(JsonNode node, List<String> into) {
    if (node.isString()) {
      into.add(node.asString());
    } else {
      node.forEach(child -> strings(child, into));
    }
  }

  /** Every string of the value and every name of a field in it, at any depth. */
  private static void namesAndStrings(JsonNode node, Set<String> into) {
    node.properties().forEach(field -> into.add(field.getKey()));
    if (node.isString()) {
      into.add(node.asString());
    } else {
      node.forEach(child -> namesAndStrings(child, into));
    }
  }

  /**
   * The text as a stored line would hold it, escaped as JSON is. A text of base64's letters alone
   * (the question "hi") is looked for as a whole value: a seal may spell it by chance.
   */
  private static String held(String text) {
    String value = JSON.writeValueAsString(text);
    return BASE64_LETTERS.matcher(text).matches() ? value : value.substring(1, value.length() - 1);
  }

  private static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The auditor's search of the space under test, as the Audit page's one box sends it. */
  private JsonNode search(String q) {
    return get(
        "/v1/audit/events?space=" + space + "&q=" + URLEncoder.encode(q, StandardCharsets.UTF_8),
        auditor());
  }

  private HttpResponse<String> ingest(String token, String line) {
    return Http.send(
        Http.bearer(HttpRequest.newBuilder(ingestUri("/v1/audit/events")), token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(line))
            .build());
  }

  private URI ingestUri(String path) {
    return URI.create("http://localhost:" + auditIngestConnector.getLocalPort() + path);
  }

  private JsonNode event(long id) {
    return get("/v1/audit/events/" + id, auditor());
  }

  private JsonNode verify(String space, String airlock, String token) {
    return get("/v1/audit/verify?space=" + space + "&airlock=" + airlock, token);
  }

  private JsonNode get(String path, String token) {
    HttpResponse<String> response = send(path, token);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readTree(response.body());
  }

  private HttpResponse<String> send(String path, String token) {
    return Http.send(
        Http.bearer(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)), token)
            .GET()
            .build());
  }

  private static String auditor() {
    return Tokens.forOperator("auditor", "password");
  }

  private static String admin() {
    return Tokens.forOperator("andrew", "password");
  }

  /** On the audit database, as the container's superuser, after {@code setup} on the connection. */
  private static void execute(String setup, String sql) throws SQLException {
    try (Connection connection = DriverManager.getConnection(url(), "aisolate", "aisolate");
        Statement statement = connection.createStatement()) {
      statement.execute(setup);
      statement.execute(sql);
    }
  }

  /** The lines the table holds, every space's. */
  private static long rows() throws SQLException {
    return Long.parseLong(query("SELECT count(*) FROM audit_events").getFirst());
  }

  /** The first column of every row, read on the audit database as its owner. */
  private static List<String> query(String sql) throws SQLException {
    List<String> values = new ArrayList<>();
    try (Connection connection = DriverManager.getConnection(url(), "aisolate", "aisolate");
        Statement statement = connection.createStatement();
        ResultSet rows = statement.executeQuery(sql)) {
      while (rows.next()) values.add(rows.getString(1));
    }
    return values;
  }

  private static String url() {
    var postgres = Containers.aisolate();
    return "jdbc:postgresql://"
        + postgres.getHost()
        + ":"
        + postgres.getMappedPort(5432)
        + "/audit";
  }
}
