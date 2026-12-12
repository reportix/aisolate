package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.opening.OpenedKeys;
import com.reportix.aisolate.backend.domain.opening.OpeningEvent;
import com.reportix.aisolate.backend.domain.opening.OpeningExpiry;
import com.reportix.aisolate.backend.domain.opening.OpeningReader;
import com.reportix.aisolate.backend.domain.opening.OpeningRecord;
import com.reportix.aisolate.backend.domain.personkey.PersonKeyDirectory;
import com.reportix.aisolate.backend.infrastructure.keys.KeyService;
import com.reportix.aisolate.backend.infrastructure.keys.KeyServiceUnavailableException;
import com.reportix.aisolate.backend.infrastructure.keys.SecretKeyService;
import com.reportix.aisolate.backend.infrastructure.keys.VectorKey;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.MovableClock;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.backend.support.SealedLines;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.catalina.connector.Connector;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionOperations;
import org.w3c.dom.NodeList;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reading a person's lines within an opening: its requester alone reads them, the lines it covers
 * alone carry their text, only while it is open, and never without its record; a developer's within
 * the spaces they develop as they read. The lines are the shared vectors', and the person's lines
 * in jasmine's space and in another, sealed again for those spaces, ingested once, sealed with the
 * vectors' key, whose row the key directory holds for {@value #PERSON}, wrapped under the tests'
 * master key; every test stores that row again first.
 *
 * <p>The database is the class's own and its lines and record accumulate: each test reads under an
 * opening of its own and counts the events of that opening alone, and the lines a test adds sit on
 * days or under a key no other test's opening covers. The backend's clock is a {@link
 * MovableClock}; the job's schedule is pushed out of reach, and a test that needs it runs it.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = {
      "aisolate.test.database=aisolate_opening_reads",
      "aisolate.audit.openings.interval=PT24H"
    })
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@AutoConfigureMockMvc
@Import(OpeningReadIntegrationTest.Time.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpeningReadIntegrationTest {

  /**
   * One clock for the class's contexts, the restarted one's included: they append to one record,
   * whose ids and instants rise together.
   *
   * <p>The time budget: three expiries of 8 hours, twice the five minutes a key is kept, and two
   * minutes, about 24 hours in all. The record's partitions hold this month and the next, so the
   * total must stay under 28 days whatever day the class starts on; {@link MovableClock#advance}
   * refuses to go further, naming the cause.
   */
  private static final MovableClock CLOCK = new MovableClock();

  @TestConfiguration
  static class Time {
    @Bean
    @Primary
    MovableClock movableClock() {
      return CLOCK;
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String EVENTS = "/v1/audit/events";
  private static final String EXPORT = "/v1/audit/export";
  private static final String OPENINGS = "/v1/audit/openings";

  /** The vectors' key: every case is sealed with it. */
  private static final String KEY = SealedLines.keyId();

  /** Another person's key, which no opening here names. */
  private static final String OTHER_KEY =
      SealedLines.vectors().path("other_key").path("key_id").asString();

  /** Whose key the vectors' is, as the key directory records it. */
  private static final String PERSON = "vector-person";

  /** The vectors' lines in the space acme on 2026-10-16: what the class's usual opening covers. */
  private static final List<String> COVERED =
      List.of("exchange", "error-without-answer", "failed-call-between-two", "awkward-text");

  /** Words of every question and answer of the cases a refused read is asked for. */
  private static final String TEXT = "gross salary";

  private static final String REASON = "A complaint of 2026-10-17 names this person's exchanges.";
  private static final Duration HOURS = Duration.ofHours(8);

  /** jasmine develops it. */
  private static final String LAB = "openings-lab";

  /** A space nobody develops. */
  private static final String OTHER = "openings-other";

  /** The day of the person's lines in those two spaces, which no other test's opening covers. */
  private static final String LAB_DAY = "2026-10-27";

  /** The cases whose lines are in jasmine's space on that day. */
  private static final List<String> IN_THE_LAB = List.of("exchange", "failed-call-between-two");

  /** The airlock of the vectors' exchange that borrowed a tool, as {@code <space>/<airlock>}. */
  private static final String BORROWING = "planning/workforce-cost";

  /** The airlock that lent it the tool, as that exchange's call names it. */
  private static final String LENDING = "hr-acme/hr-contracts";

  /** A connector's line of a call it served, records/archive's, in clear as its pod writes it. */
  private static final String TOOL_CALL_CONNECTOR = "tool-call-connector.json";

  /** The exchange that borrowed the connector's tool, planning/workforce-cost's, in clear. */
  private static final String EXCHANGE_CONNECTOR = "exchange-connector.json";

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;
  @Autowired MovableClock clock;
  @Autowired OpeningExpiry expiry;
  @Autowired OpeningReader reader;
  @Autowired TransactionOperations transactions;

  /** For a token no sign-in of the test realm gives: one without a sub. */
  @Autowired MockMvc mvc;

  /** The backend's own key service, which a test can make unavailable. */
  @MockitoSpyBean KeyService keyService;

  /** The key directory, whose unwrap a test can hold while another request goes on. */
  @MockitoSpyBean PersonKeyDirectory directory;

  /** The record, which a test can make fail. */
  @MockitoSpyBean OpeningRecord record;

  /** The keys in memory, which the tests look into. */
  @MockitoSpyBean OpenedKeys keys;

  /** The vectors' lines by case. */
  private final Map<String, Long> lines = new HashMap<>();

  /** The person's lines in jasmine's space, by case. */
  private final Map<String, Long> inTheLab = new HashMap<>();

  /** The person's exchange in the space nobody develops, on the same day. */
  private long inTheOther;

  /** This test's callers, each with a token fetched once a test: a token lives five minutes. */
  private Backend backend;

  @BeforeAll
  void theVectorsLinesAndTwoSpaces() {
    for (String id : SealedLines.cases()) {
      lines.put(id, ingested(SealedLines.sealed(id)));
    }
    int minute = 0;
    for (String id : IN_THE_LAB) {
      inTheLab.put(id, ingested(SealedLines.resealed(id, onTheDay(LAB, minute++))));
    }
    inTheOther = ingested(SealedLines.resealed("exchange", onTheDay(OTHER, minute)));
    Backend setup = new Backend(port);
    assertThat(
            setup
                .send("andrew", "POST", "/v1/spaces", space(LAB, "jasmine@example.com"))
                .statusCode())
        .isEqualTo(201);
    assertThat(setup.send("andrew", "POST", "/v1/spaces", space(OTHER)).statusCode())
        .isEqualTo(201);
  }

  @BeforeEach
  void theVectorsKeyAndTheCallers() {
    VectorKey.store(db, (SecretKeyService) keyService, PERSON);
    backend = new Backend(port);
  }

  @Test
  void
      givenAnApprovedOpening_whenTheRequesterLists_thenItsLinesCarryTheirQuestionAndTheOthersNone() {
    // Arrange
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    String query = EVENTS + "?limit=200&key_id=" + KEY + "&from=2026-10-16&to=2026-10-19";

    // Act
    JsonNode page = backend.get("auditor", query + "&opening=" + opening);
    HttpResponse<String> without = backend.send("auditor", "GET", query, "");

    // Assert: the four the opening covers, each with its question alone
    Map<Long, JsonNode> listed = byId(page);
    for (String id : COVERED) {
      JsonNode opened = listed.get(lines.get(id)).path("opened");
      assertThat(opened.propertyNames()).as(id).containsExactly("status", "question");
      assertThat(opened.path("status").asString()).as(id).isEqualTo("opened");
      assertThat(opened.path("question")).as(id).isEqualTo(clear(id).path("question"));
    }
    // out of its scope, and out of its period: listed, never opened
    assertThat(listed.get(lines.get("refusal")).has("opened")).isFalse();
    assertThat(listed.get(lines.get("no-trace-id")).has("opened")).isFalse();
    assertThat(listed.values().stream().filter(s -> s.has("opened")))
        .extracting(s -> s.path("id").asLong())
        .containsExactlyInAnyOrderElementsOf(ids(COVERED));
    JsonNode read = only(events(opening), "read");
    assertThat(read.propertyNames())
        .containsExactlyInAnyOrder(
            "at", "event", "opening", "actor", "lines", "first_id", "last_id");
    assertThat(read.path("actor").asString()).isEqualTo("auditor@example.com");
    assertThat(read.path("lines").asInt()).isEqualTo(4);
    assertThat(read.path("first_id").asLong())
        .isEqualTo(ids(COVERED).stream().mapToLong(Long::longValue).min().orElseThrow());
    assertThat(read.path("last_id").asLong())
        .isEqualTo(ids(COVERED).stream().mapToLong(Long::longValue).max().orElseThrow());
    // without the opening, the list as it was before openings
    assertThat(without.statusCode()).isEqualTo(200);
    assertThat(without.body()).doesNotContain("\"opened\"");
  }

  @Test
  void givenAnApprovedOpening_whenTheRequesterReadsALine_thenEveryPart() {
    // Arrange
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    long id = lines.get("exchange");

    // Act
    HttpResponse<String> response = readLine("auditor", id, opening);
    HttpResponse<String> without = backend.send("auditor", "GET", EVENTS + "/" + id, "");

    // Assert: each part as the pod had it before sealing
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode read = JSON.readTree(response.body());
    JsonNode opened = read.path("opened");
    JsonNode clear = clear("exchange");
    assertThat(opened.propertyNames())
        .containsExactly("status", "question", "answer", "grounding", "tools");
    assertThat(opened.path("status").asString()).isEqualTo("opened");
    assertThat(opened.path("question")).isEqualTo(clear.path("question"));
    // an airlock's answer is still a JSON string on the wire
    assertThat(opened.path("answer").isString()).isTrue();
    assertThat(opened.path("answer")).isEqualTo(clear.path("answer"));
    assertThat(opened.path("grounding")).isEqualTo(clear.path("grounding"));
    assertThat(opened.path("tools")).hasSize(1);
    assertThat(opened.path("tools").get(0)).isEqualTo(clear.path("tools").get(0).path("args"));
    // the line as stored, so its hash still verifies from what the reader received
    String stored = storedBody(id);
    assertThat(response.body()).contains("\"event\":" + stored);
    assertThat(read.path("hash").asString())
        .isEqualTo(sha256(read.path("prev_hash").asString() + stored));
    assertThat(without.body()).doesNotContain("\"opened\"");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"tool-call", "refusal-door"})
  void givenAnOpeningOfTheDoorsDay_whenTheRequesterReadsADoorLine_thenItsCallsArgumentsAlone(
      String caseId) {
    // Arrange: a call at the door and a call the door refused, each on the vectors' day of the door
    long opening = approved("2026-12-04", "2026-12-04", "acme", null);
    long id = lines.get(caseId);

    // Act
    HttpResponse<String> response = readLine("auditor", id, opening);

    // Assert: no question or answer, which a door request has none of; the call's arguments as
    // the pod had them before sealing
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode opened = JSON.readTree(response.body()).path("opened");
    assertThat(opened.propertyNames()).containsExactly("status", "tools");
    assertThat(opened.path("status").asString()).isEqualTo("opened");
    assertThat(opened.path("tools")).hasSize(1);
    assertThat(opened.path("tools").get(0))
        .isEqualTo(clear(caseId).path("tools").get(0).path("args"));
    assertThat(only(events(opening), "read").path("lines").asInt()).isEqualTo(1);
  }

  @Test
  void givenAnOpeningOfAGatewaysDay_whenItsTwoLinesAreRead_thenTheRequestAndTheAnswer() {
    // Arrange: the gateway's airlock alone, on the day of its two lines
    long opening = approved("2026-12-04", "2026-12-04", "acme", "models");
    long request = lines.get("gateway-request");
    long answer = lines.get("gateway-answer");

    // Act
    HttpResponse<String> requestRead = readLine("auditor", request, opening);
    HttpResponse<String> answerRead = readLine("auditor", answer, opening);

    // Assert: each line's one part as the pod had it before sealing, and no call, a gateway's
    // lines having none of their own
    assertThat(requestRead.statusCode()).as(requestRead.body()).isEqualTo(200);
    assertThat(answerRead.statusCode()).as(answerRead.body()).isEqualTo(200);
    JsonNode openedRequest = JSON.readTree(requestRead.body()).path("opened");
    assertThat(openedRequest.propertyNames()).containsExactly("status", "request", "tools");
    assertThat(openedRequest.path("status").asString()).isEqualTo("opened");
    assertThat(openedRequest.path("request")).isEqualTo(clear("gateway-request").path("request"));
    assertThat(openedRequest.path("tools")).isEmpty();
    JsonNode openedAnswer = JSON.readTree(answerRead.body()).path("opened");
    assertThat(openedAnswer.propertyNames()).containsExactly("status", "answer", "tools");
    assertThat(openedAnswer.path("status").asString()).isEqualTo("opened");
    // the assistant message, the object the line holds in clear
    assertThat(openedAnswer.path("answer").isObject()).isTrue();
    assertThat(openedAnswer.path("answer")).isEqualTo(clear("gateway-answer").path("answer"));
    assertThat(openedAnswer.path("tools")).isEmpty();
    // each read on the record, of its line alone
    assertThat(
            events(opening).stream()
                .filter(e -> kindOf(e).equals("read"))
                .map(e -> e.path("event").path("first_id").asLong()))
        .containsExactly(answer, request);
  }

  @Test
  void givenAnotherPersonsLine_whenReadUnderTheOpening_thenItComesBackSealed() {
    // Arrange: the exchange as another person's pod would have sealed it, under their key
    ObjectNode line = (ObjectNode) SealedLines.JSON.readTree(SealedLines.sealed("exchange"));
    ((ObjectNode) line.path("sealed")).put("key_id", OTHER_KEY);
    long theirs = ingested(SealedLines.JSON.writeValueAsString(line));
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    String day = "&from=2026-10-16&to=2026-10-16";

    // Act
    JsonNode page =
        backend.get("auditor", EVENTS + "?limit=200&space=acme" + day + "&opening=" + opening);
    HttpResponse<String> single = readLine("auditor", theirs, opening);
    JsonNode underTheirKey = backend.get("auditor", EVENTS + "?key_id=" + OTHER_KEY + day);

    // Assert: listed beside the person's, never opened; read alone, nothing covered, nothing done
    Map<Long, JsonNode> listed = byId(page);
    assertThat(listed.get(theirs).has("opened")).isFalse();
    assertThat(listed.get(theirs).path("key_id").asString()).isEqualTo(OTHER_KEY);
    assertThat(single.statusCode()).as(single.body()).isEqualTo(200);
    assertThat(JSON.readTree(single.body()).has("opened")).isFalse();
    assertThat(single.body()).doesNotContain(TEXT);
    assertThat(only(events(opening), "read").path("lines").asInt()).isEqualTo(4);
    assertThat(kinds(events(opening)))
        .containsExactly("read", "key_unwrapped", "approved", "requested");
    // the list's key_id filter: their line alone
    assertThat(byId(underTheirKey).keySet()).containsExactly(theirs);
  }

  @Test
  void givenTheFirstRead_whenRead_thenTheKeyIsUnwrappedOnceAndRecorded() {
    // Arrange
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);

    // Act
    HttpResponse<String> first = readLine("auditor", lines.get("exchange"), opening);
    HttpResponse<String> second = readLine("auditor", lines.get("exchange"), opening);

    // Assert
    assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
    assertThat(second.statusCode()).as(second.body()).isEqualTo(200);
    List<JsonNode> recorded = events(opening);
    assertThat(kinds(recorded))
        .containsExactly("read", "read", "key_unwrapped", "approved", "requested");
    JsonNode unwrapped = only(recorded, "key_unwrapped");
    assertThat(unwrapped.propertyNames())
        .containsExactlyInAnyOrder("at", "event", "opening", "actor", "provider", "master_key_ref");
    assertThat(unwrapped.path("provider").asString()).isEqualTo("secret");
    assertThat(unwrapped.path("master_key_ref").asString())
        .isEqualTo(BackendTestConfig.AUDIT_KEY_REF);
    assertThat(unwrapped.path("actor").asString()).isEqualTo("auditor@example.com");
    verify(directory, times(1)).unwrap(any());
  }

  @Test
  void givenFiveMinutesSinceTheUnwrap_whenReadAgain_thenUnwrappedAgainAndRecorded() {
    // Arrange
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    assertThat(readLine("auditor", lines.get("exchange"), opening).statusCode()).isEqualTo(200);

    // Act
    clock.advance(OpenedKeys.KEPT);
    HttpResponse<String> again = readLine("auditor", lines.get("exchange"), opening);

    // Assert
    assertThat(again.statusCode()).as(again.body()).isEqualTo(200);
    assertThat(kinds(events(opening)))
        .containsExactly("read", "key_unwrapped", "read", "key_unwrapped", "approved", "requested");
  }

  // Not the requester's opening, whoever reads: the admin, who reads what the auditor reads;
  // another auditor, who is also an approver; and the approver, who reads no line at all
  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "andrew,           not your opening",
    "auditor-approver, not your opening",
    "approver,         forbidden"
  })
  void givenAReaderWhoIsNotTheRequester_whenTheyNameTheOpening_then403AndNoText(
      String caller, String detail) {
    // Arrange
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);

    // Act
    HttpResponse<String> listed =
        backend.send(caller, "GET", EVENTS + "?key_id=" + KEY + "&opening=" + opening, "");
    HttpResponse<String> single = readLine(caller, lines.get("exchange"), opening);

    // Assert
    for (HttpResponse<String> refused : List.of(listed, single)) {
      assertThat(refused.statusCode()).as(refused.body()).isEqualTo(403);
      assertThat(detail(refused)).isEqualTo(detail);
      assertThat(refused.body()).doesNotContain(TEXT);
    }
    assertThat(kinds(events(opening))).containsExactly("approved", "requested");
  }

  // Decision 9: the audit endpoints hold a developer to the spaces they develop, and the opening
  // serves its scope alone
  @Test
  void givenADevelopersApprovedOpening_whenTheyRead_thenTheLinesOfTheirSpaceOpen() {
    // Arrange: jasmine's request for her space on the day, approved
    long opening = developersOpening(LAB, LAB_DAY);
    String day = EVENTS + "?limit=200&key_id=" + KEY + "&from=" + LAB_DAY + "&to=" + LAB_DAY;

    // Act
    JsonNode page = backend.get("jasmine", day + "&opening=" + opening);
    HttpResponse<String> other = readLine("jasmine", inTheOther, opening);

    // Assert: her space's lines, each with its question; the other space's, which the auditor
    // lists, neither listed nor read
    Map<Long, JsonNode> listed = byId(page);
    assertThat(listed.keySet()).containsExactlyInAnyOrderElementsOf(inTheLab.values());
    inTheLab.forEach((id, line) -> {
      JsonNode opened = listed.get(line).path("opened");
      assertThat(opened.path("status").asString()).as(id).isEqualTo("opened");
      assertThat(opened.path("question")).as(id).isEqualTo(clear(id).path("question"));
    });
    assertThat(byId(backend.get("auditor", day)).keySet()).contains(inTheOther);
    assertThat(other.statusCode()).as(other.body()).isEqualTo(403);
    assertThat(other.body()).doesNotContain(TEXT);
    List<JsonNode> recorded = events(opening);
    assertThat(kinds(recorded)).containsExactly("read", "key_unwrapped", "approved", "requested");
    JsonNode read = only(recorded, "read");
    assertThat(read.path("actor").asString()).isEqualTo("jasmine@example.com");
    assertThat(read.path("lines").asInt()).isEqualTo(IN_THE_LAB.size());
  }

  // Decision 9: a developer reads within the spaces they develop as of the read, whatever their
  // opening covers. She still develops her lab, so the list answers, without the opening's line.
  @Test
  void givenADeveloperTakenOffTheSpace_whenReadingWithinTheirOpening_thenNothingIsServed() {
    // Arrange: a space of this test's own with the person's line, jasmine's opening of it
    // approved, then the admin takes her off its list
    String leaving = "openings-leaving";
    String day = "2026-10-28";
    assertThat(
            backend
                .send("andrew", "POST", "/v1/spaces", space(leaving, "jasmine@example.com"))
                .statusCode())
        .isEqualTo(201);
    long line =
        ingested(
            SealedLines.resealed(
                "exchange", Map.of("space", leaving, "airlock", "lab", "ts", day + "T09:00:00Z")));
    long opening = developersOpening(leaving, day);
    HttpResponse<String> takenOff =
        backend.send("andrew", "PUT", "/v1/spaces/" + leaving, space(leaving));
    assertThat(takenOff.statusCode()).as(takenOff.body()).isEqualTo(200);
    String onTheDay = EVENTS + "?limit=200&key_id=" + KEY + "&from=" + day + "&to=" + day;

    // Act
    HttpResponse<String> listed =
        backend.send("jasmine", "GET", onTheDay + "&opening=" + opening, "");
    HttpResponse<String> single = readLine("jasmine", line, opening);

    // Assert
    assertThat(listed.statusCode()).as(listed.body()).isEqualTo(200);
    assertThat(byId(JSON.readTree(listed.body())).keySet()).doesNotContain(line);
    assertThat(single.statusCode()).as(single.body()).isEqualTo(403);
    for (HttpResponse<String> answer : List.of(listed, single)) {
      assertThat(answer.body()).doesNotContain(TEXT, "\"opened\"");
    }
    assertThat(kinds(events(opening))).containsExactly("approved", "requested");
    verify(directory, never()).unwrap(any());
  }

  // A line at the door is a line like any other: a developer's request finds it by its key in
  // their space, and their opening serves its call's arguments as an auditor's does
  @Test
  void givenADevelopersOpeningOfTheirSpacesDoorLines_whenTheyReadEach_thenItsCallsArgumentsAlone() {
    // Arrange: a space of this test's own, jasmine its developer, holding the person's call at
    // its door and a call its door refused, and her request for that day approved
    String doors = "openings-door";
    String day = "2026-10-29";
    assertThat(
            backend
                .send("andrew", "POST", "/v1/spaces", space(doors, "jasmine@example.com"))
                .statusCode())
        .isEqualTo(201);
    Map<String, Long> doorLines = new LinkedHashMap<>();
    int minute = 0;
    for (String caseId : List.of("tool-call", "refusal-door")) {
      String ts = String.format("%sT09:%02d:00Z", day, minute++);
      doorLines.put(
          caseId,
          ingested(
              SealedLines.resealed(caseId, Map.of("space", doors, "airlock", "lab", "ts", ts))));
    }
    long opening = developersOpening(doors, day);

    // Act
    Map<String, HttpResponse<String>> reads = new LinkedHashMap<>();
    doorLines.forEach((caseId, line) -> reads.put(caseId, readLine("jasmine", line, opening)));

    // Assert: each opens to its one call's arguments, as the pod had them before sealing, and
    // each read is on the record as hers
    reads.forEach((caseId, response) -> {
      assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
      JsonNode opened = JSON.readTree(response.body()).path("opened");
      assertThat(opened.propertyNames()).as(caseId).containsExactly("status", "tools");
      assertThat(opened.path("status").asString()).as(caseId).isEqualTo("opened");
      assertThat(opened.path("tools")).as(caseId).hasSize(1);
      assertThat(opened.path("tools").get(0))
          .as(caseId)
          .isEqualTo(clear(caseId).path("tools").get(0).path("args"));
    });
    List<JsonNode> recorded =
        events(opening).stream().filter(entry -> "read".equals(kindOf(entry))).toList();
    assertThat(recorded)
        .hasSize(2)
        .allSatisfy(read ->
            assertThat(read.path("event").path("actor").asString())
                .isEqualTo("jasmine@example.com"));
  }

  // Openings are unchanged by borrowing: one question that borrowed a tool leaves two lines sealed
  // for the same person, one in each airlock's chain, and an opening of either airlock reads its
  // own. Each case ingests its question's lines on a day of its own, which no other opening covers
  static Stream<Arguments> theTwoSidesOfABorrowedCall() {
    return Stream.of(
        arguments(
            named(
                "an opening of the borrowing airlock reads its exchange, not the lender's line",
                BORROWING),
            "2026-11-03"),
        arguments(
            named(
                "an opening of the lending airlock reads its lent call, not the borrower's"
                    + " exchange",
                LENDING),
            "2026-11-04"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("theTwoSidesOfABorrowedCall")
  void givenAnOpeningOfTheBorrowingOrTheLendingAirlock_whenItReads_thenItOpensItsOwnLineAlone(
      String airlock, String day) {
    // Arrange: the question's two lines under one trace id: the borrowing airlock's exchange, and
    // the lending airlock's line of the call it relayed two seconds in, the same call; then the
    // auditor's opening of one of the two airlocks on that day, approved
    String trace = UUID.randomUUID().toString().replace("-", "");
    JsonNode exchange = clear("exchange-borrowed");
    ObjectNode relayed = (ObjectNode) exchange.path("tools").path(1).deepCopy();
    relayed.remove("lender");
    relayed.put("name", "read_headcount");
    Map<String, Long> lineOf = new HashMap<>();
    lineOf.put(
        BORROWING,
        ingested(
            SealedLines.resealed(
                "exchange-borrowed", Map.of("ts", day + "T10:42:17.381Z", "trace_id", trace))));
    lineOf.put(
        LENDING,
        ingested(
            SealedLines.sealedExample(
                "tool-call-lent.json",
                Map.of(
                    "space",
                    "hr-acme",
                    "ts",
                    day + "T10:42:19.204Z",
                    "trace_id",
                    trace,
                    "tools",
                    List.of(relayed)))));
    // What each line held before sealing: a call relayed at the lending entry asks no question
    Map<String, JsonNode> textOf =
        Map.of(
            BORROWING,
            exchange,
            LENDING,
            JSON.createObjectNode().set("tools", JSON.valueToTree(List.of(relayed))));
    long own = lineOf.get(airlock);
    long other = lineOf.get(airlock.equals(BORROWING) ? LENDING : BORROWING);
    String[] named = airlock.split("/");
    long opening = approved(day, day, named[0], named[1]);
    String onTheDay = EVENTS + "?limit=200&key_id=" + KEY + "&from=" + day + "&to=" + day;

    // Act
    JsonNode page = backend.get("auditor", onTheDay + "&opening=" + opening);
    HttpResponse<String> ownRead = readLine("auditor", own, opening);
    HttpResponse<String> otherRead = readLine("auditor", other, opening);

    // Assert: both lines listed, as the auditor lists every space, and its own line alone opened;
    // read alone, its own opens to every part it sealed, the other comes back as stored, with no
    // text; and every read on the record served its own line alone
    Map<Long, JsonNode> listed = byId(page);
    assertThat(listed.keySet()).containsExactlyInAnyOrder(own, other);
    assertThat(opened(listed)).containsExactly(own);
    assertThat(ownRead.statusCode()).as(ownRead.body()).isEqualTo(200);
    JsonNode opened = JSON.readTree(ownRead.body()).path("opened");
    JsonNode text = textOf.get(airlock);
    assertThat(opened.path("status").asString()).isEqualTo("opened");
    for (String part : List.of("question", "answer", "grounding")) {
      assertThat(opened.path(part)).as(part).isEqualTo(text.path(part));
    }
    assertThat(opened.path("tools").valueStream().toList())
        .isEqualTo(text.path("tools").valueStream().map(call -> call.path("args")).toList());
    assertThat(otherRead.statusCode()).as(otherRead.body()).isEqualTo(200);
    assertThat(JSON.readTree(otherRead.body()).has("opened")).isFalse();
    if (airlock.equals(LENDING)) {
      assertThat(otherRead.body() + page).doesNotContain(exchange.path("question").asString());
    }
    List<JsonNode> recorded = events(opening);
    assertThat(kinds(recorded))
        .containsExactly("read", "read", "key_unwrapped", "approved", "requested");
    assertThat(recorded.stream().filter(e -> kindOf(e).equals("read")).map(e -> e.path("event")))
        .allSatisfy(read -> {
          assertThat(read.path("lines").asInt()).isEqualTo(1);
          assertThat(read.path("first_id").asLong()).isEqualTo(own);
          assertThat(read.path("last_id").asLong()).isEqualTo(own);
        });
  }

  // Openings are unchanged by a connector: the question that borrowed its tool leaves the asking
  // airlock's exchange and the connector's own line of the call, sealed for the same person under
  // one trace id. The connector's team reads what was asked of its tool server, the call's
  // arguments; the asking team its question and answer; neither the other's
  @Test
  void givenAnOpeningOfTheConnectorsAirlock_whenItsCallIsRead_thenItsArgumentsAndNoneOfTheAskers() {
    // Arrange: the exchange of planning/workforce-cost and the line of records/archive's connector
    // for the call it made, on a day of their own; an opening of each airlock on that day, approved
    String day = "2026-11-05";
    String trace = UUID.randomUUID().toString().replace("-", "");
    JsonNode exchange = JSON.readTree(SealedLines.example(EXCHANGE_CONNECTOR));
    JsonNode asked = exchange.path("tools").path(0);
    ObjectNode served =
        (ObjectNode)
            JSON.readTree(SealedLines.example(TOOL_CALL_CONNECTOR))
                .path("tools")
                .path(0)
                .deepCopy();
    served.put("name", "search_minutes");
    served.set("args", asked.path("args"));
    served.set("rows_hash", asked.path("rows_hash"));
    long call =
        ingested(
            SealedLines.sealedExample(
                TOOL_CALL_CONNECTOR,
                Map.of("ts", day + "T10:05:30.842Z", "trace_id", trace, "tools", List.of(served))));
    long question =
        ingested(
            SealedLines.sealedExample(
                EXCHANGE_CONNECTOR, Map.of("ts", day + "T10:05:31.274Z", "trace_id", trace)));
    long connectors = approved(day, day, "records", "archive");
    long askers = approved(day, day, "planning", "workforce-cost");

    // Act
    HttpResponse<String> callByConnectors = readLine("auditor", call, connectors);
    HttpResponse<String> questionByConnectors = readLine("auditor", question, connectors);
    HttpResponse<String> callByAskers = readLine("auditor", call, askers);
    HttpResponse<String> questionByAskers = readLine("auditor", question, askers);

    // Assert: the connector's opening opens its call to the arguments sent to the tool server, and
    // not the exchange; the asker's opens its exchange, and not the connector's call. Compared
    // without printing either text
    for (HttpResponse<String> read :
        List.of(callByConnectors, questionByConnectors, callByAskers, questionByAskers)) {
      assertThat(read.statusCode()).isEqualTo(200);
    }
    JsonNode opened = JSON.readTree(callByConnectors.body()).path("opened");
    assertThat(opened.propertyNames()).containsExactly("status", "tools");
    assertThat(opened.path("status").asString()).isEqualTo("opened");
    assertThat(opened.path("tools").equals(JSON.createArrayNode().add(served.path("args"))))
        .as("the connector's call opens to the arguments it sent")
        .isTrue();
    JsonNode askersOpened = JSON.readTree(questionByAskers.body()).path("opened");
    assertThat(askersOpened.path("status").asString()).isEqualTo("opened");
    assertThat(askersOpened.path("question").equals(exchange.path("question")))
        .as("the asking airlock's exchange opens to its question")
        .isTrue();
    assertThat(JSON.readTree(questionByConnectors.body()).has("opened")).isFalse();
    assertThat(JSON.readTree(callByAskers.body()).has("opened")).isFalse();
    String asker = exchange.path("question").asString();
    String argument = asked.path("args").path("query").asString();
    assertThat(questionByConnectors.body().contains(asker))
        .as("the connector's opening serves the asker's question")
        .isFalse();
    assertThat(callByAskers.body().contains(argument))
        .as("the asker's opening serves the connector's arguments")
        .isFalse();
    // each opening's record holds one read, of its own line
    for (Map.Entry<Long, Long> own :
        Map.<Long, Long>of(connectors, call, askers, question).entrySet()) {
      JsonNode read = only(events(own.getKey()), "read");
      assertThat(read.path("lines").asInt()).isEqualTo(1);
      assertThat(read.path("first_id").asLong()).isEqualTo(own.getValue());
    }
  }

  static Stream<Arguments> readsWithoutASub() {
    Stream<String> reads =
        Stream.of(
            EVENTS + "?key_id=" + KEY + "&opening=",
            EVENTS + "/{line}?opening=",
            EXPORT + "?format=json&space=acme&opening=",
            EVENTS + "/{line}/export?format=json&opening=");
    return reads.flatMap(read -> Stream.of("none", "blank").map(sub -> arguments(read, sub)));
  }

  // An opening is its requester's by the token's sub: a token without one, or with a blank one,
  // could be told no opening is theirs, so the read is refused before the opening is looked at,
  // nothing unwrapped and nothing recorded
  @ParameterizedTest(name = "{0}, sub {1}")
  @MethodSource("readsWithoutASub")
  void givenATokenWithoutASub_whenReadWithinAnOpening_then403AndNothingDone(String read, String sub)
      throws Exception {
    // Arrange
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    String uri = read.replace("{line}", String.valueOf(lines.get("exchange"))) + opening;

    // Act
    MockHttpServletResponse response =
        mvc.perform(get(uri).with(withoutASub(sub))).andReturn().getResponse();

    // Assert
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(403);
    assertThat(JSON.readTree(response.getContentAsString()).path("detail").asString())
        .isEqualTo("forbidden");
    assertThat(response.getContentAsString()).doesNotContain(TEXT);
    assertThat(kinds(events(opening))).containsExactly("approved", "requested");
    assertThat(keys.get(opening)).isEmpty();
    verify(directory, never()).unwrap(any());
  }

  /** The auditor's role, an e-mail and a name, and no sub, or a blank one. */
  private static RequestPostProcessor withoutASub(String sub) {
    return jwt()
        .jwt(token -> {
          token.claim("email", "nosub@example.com").claim("preferred_username", "nosub");
          if (sub.equals("blank")) {
            token.subject(" ");
          } else {
            token.claims(claims -> claims.remove("sub"));
          }
        })
        .authorities(List.of(new SimpleGrantedAuthority("ROLE_AISOLATE_AUDITOR")));
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"requested", "denied", "withdrawn", "closed", "expired"})
  void givenAnOpeningThatIsNotOpen_whenRead_then409AndNoText(String state) {
    // Arrange: expired by the clock alone, before the job ran
    long opening = inState(state);
    List<String> before = kinds(events(opening));

    // Act
    HttpResponse<String> listed =
        backend.send("auditor", "GET", EVENTS + "?key_id=" + KEY + "&opening=" + opening, "");
    HttpResponse<String> single = readLine("auditor", lines.get("exchange"), opening);

    // Assert
    for (HttpResponse<String> refused : List.of(listed, single)) {
      assertThat(refused.statusCode()).as(refused.body()).isEqualTo(409);
      assertThat(detail(refused)).isEqualTo("the opening is " + state);
      assertThat(refused.body()).doesNotContain(TEXT);
    }
    assertThat(kinds(events(opening))).isEqualTo(before);
  }

  // A close that commits while the read opens the lines, after the read's first look at the
  // opening: the read's record, written under the row's lock, sees it, so no text leaves after the
  // opening's end. The unwrap happened all the same, and a key service's log shows it: the record
  // shows it too, alone, with no read
  @Test
  void givenACloseDuringTheRead_whenTheRecordIsWritten_then409AndNoTextAndTheUnwrapAloneRecorded()
      throws Exception {
    // Arrange: the requester's token, fetched for the request, lets the close leave at once
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      doAnswer(
              unwrap -> {
                HttpResponse<String> closed =
                    pool.submit(() -> step("auditor", opening, "close", ""))
                        .get(30, TimeUnit.SECONDS);
                assertThat(closed.statusCode()).as(closed.body()).isEqualTo(200);
                return unwrap.callRealMethod();
              })
          .when(directory)
          .unwrap(any());

      // Act
      HttpResponse<String> response = readLine("auditor", lines.get("exchange"), opening);

      // Assert
      assertThat(response.statusCode()).as(response.body()).isEqualTo(409);
      assertThat(detail(response)).isEqualTo("the opening is closed");
      assertThat(response.body()).doesNotContain(TEXT);
    }
    List<JsonNode> recorded = events(opening);
    assertThat(kinds(recorded)).containsExactly("key_unwrapped", "closed", "approved", "requested");
    assertUnwrapRecorded(only(recorded, "key_unwrapped"));
    assertThat(keys.get(opening)).isEmpty();
  }

  // No text is served without its record: a read whose record fails serves nothing and keeps no
  // key, so the next read unwraps again and that unwrap is on the record
  @Test
  void givenTheRecordCannotBeWritten_whenRead_then503AndNoTextAndNoKeyKept() {
    // Arrange: the record refuses the read's first event, and takes the next read's
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    doThrow(new DataAccessResourceFailureException("the record's database does not answer"))
        .doCallRealMethod()
        .when(recordItself())
        .append(anyLong(), any(OpeningEvent.Kind.class), any(), anyMap());

    // Act
    HttpResponse<String> refused = readLine("auditor", lines.get("exchange"), opening);
    boolean kept = keys.get(opening).isPresent();
    HttpResponse<String> next = readLine("auditor", lines.get("exchange"), opening);

    // Assert: the next read unwraps again, and records it
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(503);
    assertThat(detail(refused)).isEqualTo("the record cannot be written");
    assertThat(refused.body()).doesNotContain(TEXT).doesNotContain("\"question\"");
    assertThat(kept).isFalse();
    assertThat(next.statusCode()).as(next.body()).isEqualTo(200);
    assertThat(kinds(events(opening)))
        .containsExactly("read", "key_unwrapped", "approved", "requested");
  }

  @Test
  void givenTheKeyServiceUnavailable_whenRead_then503WaitingAndNothingRecorded() {
    // Arrange
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    doThrow(new KeyServiceUnavailableException("the key service does not answer", null))
        .when(keyService)
        .unwrap(anyString(), any(), any(), anyString());

    // Act
    HttpResponse<String> response = readLine("auditor", lines.get("exchange"), opening);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(503);
    assertThat(detail(response)).isEqualTo("waiting for the key service");
    assertThat(response.body()).doesNotContain(TEXT);
    assertThat(kinds(events(opening))).containsExactly("approved", "requested");
    assertThat(keys.get(opening)).isEmpty();
  }

  @Test
  void givenALineThatDoesNotOpen_whenRead_thenUnreadableAndRecorded() {
    // Arrange: the exchange with another trace id, which every part's seal is bound to, on a day
    // of its own, the 15th, so no other test's opening covers it
    String moved =
        SealedLines.sealed(
            "exchange",
            Map.of("trace_id", "00000000000000000000000000000015", "ts", "2026-10-15T08:00:00Z"));
    long broken = ingested(moved);
    long opening = approved("2026-10-15", "2026-10-16", "acme", null);

    // Act
    JsonNode page =
        backend.get(
            "auditor",
            EVENTS + "?key_id=" + KEY + "&from=2026-10-15&to=2026-10-16&opening=" + opening);
    HttpResponse<String> single = readLine("auditor", broken, opening);

    // Assert: it says it cannot be opened, with no part of its text; the others open
    Map<Long, JsonNode> listed = byId(page);
    assertThat(listed.get(broken).path("opened").propertyNames()).containsExactly("status");
    assertThat(listed.get(broken).path("opened").path("status").asString()).isEqualTo("unreadable");
    for (String id : COVERED) {
      assertThat(listed.get(lines.get(id)).path("opened").path("status").asString())
          .as(id)
          .isEqualTo("opened");
    }
    assertThat(single.statusCode()).as(single.body()).isEqualTo(200);
    JsonNode opened = JSON.readTree(single.body()).path("opened");
    assertThat(opened.propertyNames()).containsExactly("status");
    assertThat(opened.path("status").asString()).isEqualTo("unreadable");
    // the list's read: its key, the line that did not open, the four that did; then the single
    // read, the key kept, which served no text
    List<JsonNode> recorded = events(opening);
    assertThat(kinds(recorded))
        .containsExactly(
            "unreadable", "read", "unreadable", "key_unwrapped", "approved", "requested");
    for (JsonNode unreadable :
        recorded.stream()
            .filter(e -> kindOf(e).equals("unreadable"))
            .map(e -> e.path("event"))
            .toList()) {
      assertThat(unreadable.propertyNames())
          .containsExactlyInAnyOrder("at", "event", "opening", "actor", "reason", "line_id");
      assertThat(unreadable.path("reason").asString()).isEqualTo("line");
      assertThat(unreadable.path("line_id").asLong()).isEqualTo(broken);
    }
    assertThat(only(recorded, "read").path("lines").asInt()).isEqualTo(4);
  }

  static Stream<Arguments> keysThatDoNotOpen() {
    return Stream.of(
        arguments(
            named(
                "wrapped under another master key",
                "UPDATE person_keys SET master_key_ref = 'deadbeef' WHERE key_id = ?"),
            "key_changed"),
        arguments(
            named(
                "wrapped by another provider",
                "UPDATE person_keys SET provider = 'aws-kms' WHERE key_id = ?"),
            "provider_changed"),
        arguments(
            named(
                "damaged",
                "UPDATE person_keys SET wrapped_key = decode(repeat('ab', 64), 'hex')"
                    + " WHERE key_id = ?"),
            "damaged"),
        arguments(
            named(
                "another purpose's",
                "UPDATE person_keys SET purpose = 'memory', public_key = ''::bytea"
                    + " WHERE key_id = ?"),
            "no_key"),
        arguments(named("no row", "DELETE FROM person_keys WHERE key_id = ?"), "no_key"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("keysThatDoNotOpen")
  void givenAKeyThatDoesNotOpen_whenRead_thenEveryCoveredLineUnreadableAndOneEvent(
      String change, String reason) {
    // Arrange
    db.sql(change).param(KEY).update();
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);

    // Act
    JsonNode page =
        backend.get(
            "auditor",
            EVENTS + "?key_id=" + KEY + "&from=2026-10-16&to=2026-10-16&opening=" + opening);

    // Assert
    Map<Long, JsonNode> listed = byId(page);
    for (String id : COVERED) {
      JsonNode opened = listed.get(lines.get(id)).path("opened");
      assertThat(opened.propertyNames()).as(id).containsExactly("status");
      assertThat(opened.path("status").asString()).as(id).isEqualTo("unreadable");
    }
    List<JsonNode> recorded = events(opening);
    assertThat(kinds(recorded)).containsExactly("unreadable", "approved", "requested");
    JsonNode unreadable = recorded.getFirst().path("event");
    assertThat(unreadable.propertyNames())
        .containsExactlyInAnyOrder("at", "event", "opening", "actor", "reason", "lines");
    assertThat(unreadable.path("reason").asString()).isEqualTo(reason);
    assertThat(unreadable.path("lines").asInt()).isEqualTo(4);
    assertThat(keys.get(opening)).isEmpty();
  }

  // The period's edges through the endpoints, where a bound off by one would open a line of the
  // day after the period: a line at 00:00Z of its first day is covered, one at 00:00Z of the day
  // after its last is not. Those two lines sit on days no other test's opening names; their ts is
  // bound into their seal, so the first is covered and does not open.
  @Test
  void givenThePeriodsEdges_whenRead_thenFromItsFirstInstantToTheNextDaysFirst() {
    // Arrange
    long first = ingested(SealedLines.sealed("exchange", Map.of("ts", "2026-10-21T00:00:00Z")));
    long next = ingested(SealedLines.sealed("exchange", Map.of("ts", "2026-10-22T00:00:00Z")));
    long nineteenth = approved("2026-10-19", "2026-10-19", "acme", null);
    long between = approved("2026-10-17", "2026-10-18", "acme", null);
    long twentyFirst = approved("2026-10-21", "2026-10-21", "acme", null);
    String week = EVENTS + "?limit=200&key_id=" + KEY + "&from=2026-10-16&to=2026-10-22";

    // Act
    Map<Long, JsonNode> onThe19th = byId(backend.get("auditor", week + "&opening=" + nineteenth));
    Map<Long, JsonNode> onNoLine = byId(backend.get("auditor", week + "&opening=" + between));
    Map<Long, JsonNode> onThe21st = byId(backend.get("auditor", week + "&opening=" + twentyFirst));

    // Assert
    assertThat(opened(onThe19th)).containsExactly(lines.get("no-trace-id"));
    assertThat(onThe19th.get(lines.get("no-trace-id")).path("opened").path("question"))
        .isEqualTo(clear("no-trace-id").path("question"));
    JsonNode read = only(events(nineteenth), "read");
    assertThat(read.path("lines").asInt()).isEqualTo(1);
    assertThat(read.path("first_id").asLong()).isEqualTo(lines.get("no-trace-id"));
    assertThat(read.path("last_id").asLong()).isEqualTo(lines.get("no-trace-id"));
    assertThat(opened(onNoLine)).isEmpty();
    assertThat(kinds(events(between))).containsExactly("approved", "requested");
    assertThat(opened(onThe21st)).containsExactly(first);
    assertThat(onThe21st.get(next).has("opened")).isFalse();
    // the 19th's read alone and the 21st's unwrapped; the opening that covers no line did not
    verify(directory, times(2)).unwrap(any());
  }

  @Test
  void
      givenTheWholePath_whenAnAuditorRequestsAndAnApproverApproves_thenTheRequesterReadsUntilItExpires() {
    // Arrange: the person's lines and key are the class's; the request is the auditor's own
    String request = form("2026-10-16", "2026-10-16", "acme", null);

    // Act
    HttpResponse<String> requested = backend.send("auditor", "POST", OPENINGS, request);
    long opening = JSON.readTree(requested.body()).path("id").asLong();
    HttpResponse<String> approved = step("approver", opening, "approve", "");
    HttpResponse<String> open = readLine("auditor", lines.get("exchange"), opening);
    clock.advance(HOURS);
    HttpResponse<String> late = readLine("auditor", lines.get("exchange"), opening);
    expiry.run();

    // Assert
    assertThat(requested.statusCode()).as(requested.body()).isEqualTo(201);
    assertThat(approved.statusCode()).as(approved.body()).isEqualTo(200);
    assertThat(open.statusCode()).as(open.body()).isEqualTo(200);
    assertThat(JSON.readTree(open.body()).path("opened").path("question"))
        .isEqualTo(clear("exchange").path("question"));
    assertThat(late.statusCode()).as(late.body()).isEqualTo(409);
    assertThat(detail(late)).isEqualTo("the opening is expired");
    assertThat(late.body()).doesNotContain(TEXT);
    assertThat(kinds(events(opening)).reversed())
        .containsExactly("requested", "approved", "key_unwrapped", "read", "expired");
    assertThat(backend.get("auditor", OPENINGS + "/verify").path("status").asString())
        .isEqualTo("ok");
    assertThat(keys.get(opening)).isEmpty();
  }

  @Test
  void givenAnOpening_whenExportedInEachFormat_thenTextForItsLinesAlone() throws Exception {
    // Arrange: the export spans the 16th and the 19th; the opening covers the 16th. The person's
    // lines alone, by their key: another test's line under another key repeats the exchange's
    // trace id, and the XBRL report keeps an exchange's first line alone, the newest here
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    String query =
        EXPORT + "?space=acme&key_id=" + KEY + "&from=2026-10-16&to=2026-10-19&opening=" + opening;

    // Act
    Map<String, HttpResponse<byte[]>> files = exports(query);

    // Assert
    files.forEach((format, file) ->
        assertThat(file.statusCode()).as(format + ": " + utf8(file)).isEqualTo(200));
    // The PDF: the four questions of the 16th, each call with its arguments
    String pdf = pdfText(files.get("pdf").body());
    assertThat(pdf)
        .contains(
            "Opening " + opening,
            "Question What is my gross salary?",
            "Question What is my gross salary, and what does the policy say about it?",
            "Answer Your gross salary is 78,000 EUR.",
            "Tools read_my_records {\"entity\":\"hr.compensation\"} (1 row),"
                + " read_records (login_refused), read_policy {} (0 rows)");
    assertThat(pdf.split("Question ", -1)).hasSize(COVERED.size() + 1);
    // the 19th's, which the opening does not cover, sealed
    assertThat(block(pdf, "2026-10-19 10:43:05 UTC"))
        .contains("Text sealed")
        .doesNotContain("Question", "Answer");
    // The XBRL: a question for each of the four
    assertThat(facts(files.get("xbrl").body(), "Question"))
        .hasSize(COVERED.size())
        .contains(
            "What is my gross salary?",
            "What is my gross salary, and what does the policy say about it?");
    // The JSON: each line as stored, opened on the four alone
    Map<Long, JsonNode> json = byId(JSON.readTree(files.get("json").body()));
    assertThat(opened(json)).containsExactlyInAnyOrderElementsOf(ids(COVERED));
    for (String id : COVERED) {
      JsonNode exported = json.get(lines.get(id));
      assertThat(exported.path("opened").path("question"))
          .as(id)
          .isEqualTo(clear(id).path("question"));
      assertThat(exported.path("event")).as(id).isEqualTo(JSON.readTree(storedBody(lines.get(id))));
    }
    // One read for each export, of the four
    List<JsonNode> recorded = events(opening);
    assertThat(kinds(recorded))
        .containsExactly("read", "read", "read", "key_unwrapped", "approved", "requested");
    recorded.stream()
        .filter(e -> kindOf(e).equals("read"))
        .forEach(read -> assertThat(read.path("event").path("lines").asInt()).isEqualTo(4));
  }

  @Test
  void givenAnOpeningOfAGatewaysDay_whenExportedInEachFormat_thenTheJsonExportAloneReadsItsLines()
      throws Exception {
    // Arrange: the gateway's two lines, which the PDF and the XBRL report leave out; the export
    // names the opening's airlock, as a door's lines of that day in hr are no gateway's
    long opening = approved("2026-12-04", "2026-12-04", "acme", "models");
    String query =
        EXPORT
            + "?space=acme&airlock=models&key_id="
            + KEY
            + "&from=2026-12-04&to=2026-12-04&opening="
            + opening;
    long request = lines.get("gateway-request");
    long answer = lines.get("gateway-answer");

    // Act
    Map<String, HttpResponse<byte[]>> files = exports(query);

    // Assert
    files.forEach((format, file) ->
        assertThat(file.statusCode()).as(format + ": " + utf8(file)).isEqualTo(200));
    assertThat(pdfText(files.get("pdf").body())).contains("Opening " + opening, "Events 0");
    assertThat(facts(files.get("xbrl").body(), "Outcome")).isEmpty();
    Map<Long, JsonNode> json = byId(JSON.readTree(files.get("json").body()));
    assertThat(opened(json)).containsExactlyInAnyOrder(request, answer);
    assertThat(json.get(request).path("opened").path("request"))
        .isEqualTo(clear("gateway-request").path("request"));
    // One read, the JSON export's, of both lines: the PDF and the XBRL report held neither, and
    // the record names no line a file left out
    List<JsonNode> recorded = events(opening);
    assertThat(kinds(recorded)).containsExactly("read", "key_unwrapped", "approved", "requested");
    JsonNode read = only(recorded, "read");
    assertThat(read.path("lines").asInt()).isEqualTo(2);
    assertThat(read.path("first_id").asLong()).isEqualTo(Math.min(request, answer));
    assertThat(read.path("last_id").asLong()).isEqualTo(Math.max(request, answer));
  }

  @Test
  void givenAnOpening_whenOneEventIsExported_thenItsText() throws Exception {
    // Arrange
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    long id = lines.get("failed-call-between-two");
    String question = clear("failed-call-between-two").path("question").asString();

    // Act
    Map<String, HttpResponse<byte[]>> files =
        exports(EVENTS + "/" + id + "/export?opening=" + opening);

    // Assert
    files.forEach((format, file) ->
        assertThat(file.statusCode()).as(format + ": " + utf8(file)).isEqualTo(200));
    assertThat(pdfText(files.get("pdf").body()))
        .contains(
            "Opening " + opening,
            "Events 1",
            "Question " + question,
            "Tools read_my_records {\"entity\":\"hr.compensation\"} (1 row),"
                + " read_records (login_refused), read_policy {} (0 rows)");
    assertThat(facts(files.get("xbrl").body(), "Question")).containsExactly(question);
    JsonNode json = JSON.readTree(files.get("json").body()).path("events");
    assertThat(json).hasSize(1);
    assertThat(json.get(0).path("opened").path("question").asString()).isEqualTo(question);
    // One read for each export, of that line
    List<JsonNode> recorded = events(opening);
    assertThat(kinds(recorded))
        .containsExactly("read", "read", "read", "key_unwrapped", "approved", "requested");
    recorded.stream()
        .filter(e -> kindOf(e).equals("read"))
        .map(e -> e.path("event"))
        .forEach(read -> {
          assertThat(read.path("lines").asInt()).isEqualTo(1);
          assertThat(read.path("first_id").asLong()).isEqualTo(id);
          assertThat(read.path("last_id").asLong()).isEqualTo(id);
        });
  }

  @Test
  void givenAnExportWithoutAnOpening_whenMade_thenAsBefore() throws Exception {
    // Arrange: an opening of the auditor's that covers the lines, which the exports do not name
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    long recordBefore = recordSize();
    String list = EXPORT + "?space=acme&from=2026-10-16&to=2026-10-19";
    String event = EVENTS + "/" + lines.get("failed-call-between-two") + "/export";

    // Act
    List<Map<String, HttpResponse<byte[]>>> made = List.of(exports(list), exports(event));

    // Assert: in each format, nothing of the text, and nothing on the record
    for (Map<String, HttpResponse<byte[]>> files : made) {
      files.forEach((format, file) ->
          assertThat(file.statusCode()).as(format + ": " + utf8(file)).isEqualTo(200));
      assertThat(pdfText(files.get("pdf").body()))
          .contains("Text sealed", "Tools read_my_records (1 row)")
          .doesNotContain("Opening", "Question", "Answer", TEXT, "hr.compensation");
      assertThat(facts(files.get("xbrl").body(), "Question")).isEmpty();
      assertThat(facts(files.get("xbrl").body(), "Answer")).isEmpty();
      assertThat(utf8(files.get("json"))).doesNotContain("\"opened\"", TEXT);
    }
    assertThat(recordSize()).isEqualTo(recordBefore);
    assertThat(kinds(events(opening))).containsExactly("approved", "requested");
  }

  @Test
  void givenAnExpiredOpening_whenExported_then409AndNoFile() {
    // Arrange: expired by the clock alone, before the job ran
    long opening = inState("expired");
    List<String> before = kinds(events(opening));

    // Act
    List<HttpResponse<byte[]>> refused = new ArrayList<>();
    refused.addAll(exports(EXPORT + "?space=acme&opening=" + opening).values());
    refused.addAll(
        exports(EVENTS + "/" + lines.get("exchange") + "/export?opening=" + opening).values());

    // Assert
    for (HttpResponse<byte[]> response : refused) {
      assertThat(response.statusCode()).as(utf8(response)).isEqualTo(409);
      assertThat(JSON.readTree(response.body()).path("detail").asString())
          .isEqualTo("the opening is expired");
      assertThat(response.headers().firstValue("Content-Disposition")).isEmpty();
      assertThat(utf8(response)).doesNotContain(TEXT);
    }
    assertThat(kinds(events(opening))).isEqualTo(before);
  }

  // Beyond the brief's table: what this task adds to hold its guarantees

  // The export's key_id and airlock filters, which let a reader export exactly an opening's lines.
  // Each case ingests its three lines on a day of its own, which no opening covers.
  static Stream<Arguments> exportFilters() {
    return Stream.of(
        arguments(named("the key", "&key_id=" + KEY), "2026-10-23", List.of("mine/hr", "mine/pay")),
        arguments(
            named("the airlock", "&airlock=hr"), "2026-10-24", List.of("mine/hr", "theirs/hr")),
        arguments(
            named("both", "&key_id=" + KEY + "&airlock=hr"), "2026-10-25", List.of("mine/hr")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("exportFilters")
  void givenTheKeyOrAirlockFilter_whenExported_thenTheirLinesAlone(
      String filter, String day, List<String> expected) {
    // Arrange: the person's line in two airlocks, another person's in one
    String at = day + "T08:00:00Z";
    ingested(SealedLines.sealed("exchange", Map.of("ts", at)));
    ingested(SealedLines.sealed("exchange", Map.of("ts", at, "airlock", "pay")));
    ObjectNode theirs =
        (ObjectNode) SealedLines.JSON.readTree(SealedLines.sealed("exchange", Map.of("ts", at)));
    ((ObjectNode) theirs.path("sealed")).put("key_id", OTHER_KEY);
    ingested(SealedLines.JSON.writeValueAsString(theirs));

    // Act
    HttpResponse<byte[]> json =
        backend.download(
            "auditor", EXPORT + "?format=json&space=acme&from=" + day + "&to=" + day + filter);

    // Assert
    assertThat(json.statusCode()).as(utf8(json)).isEqualTo(200);
    List<String> exported = new ArrayList<>();
    JSON.readTree(json.body())
        .path("events")
        .forEach(e -> {
          JsonNode line = e.path("event");
          String whose =
              line.path("sealed").path("key_id").asString().equals(KEY) ? "mine" : "theirs";
          exported.add(whose + "/" + line.path("airlock").asString());
        });
    assertThat(exported).containsExactlyInAnyOrderElementsOf(expected);
  }

  // Decision 12: the key is kept until five minutes later or the opening's end, whichever comes
  // first. The clock is not moved, so only the end can have taken it.
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"closed by its requester", "expired, recorded by the job"})
  void givenAKeyKept_whenTheOpeningEnds_thenItIsForgotten(String end) {
    // Arrange
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    assertThat(readLine("auditor", lines.get("exchange"), opening).statusCode()).isEqualTo(200);
    boolean keptUntilThen = keys.get(opening).isPresent();

    // Act
    if (end.startsWith("closed")) {
      assertThat(step("auditor", opening, "close", "").statusCode()).isEqualTo(200);
    } else {
      // due now by the table alone, so the clock stays within the key's five minutes
      db.sql("UPDATE audit_openings SET expires_at = ? WHERE id = ?")
          .params(Timestamp.from(clock.instant()), opening)
          .update();
      expiry.run();
    }

    // Assert
    assertThat(keptUntilThen).isTrue();
    assertThat(keys.get(opening)).isEmpty();
  }

  // The key goes with its opening's expiry when that comes before its five minutes, whether or
  // not the job has recorded the expiry yet
  @Test
  void givenAnOpeningExpiringWithinFiveMinutes_whenItsExpiryComes_thenItsKeyIsGone() {
    // Arrange: due in a minute by the table
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    Duration minute = Duration.ofMinutes(1);
    db.sql("UPDATE audit_openings SET expires_at = ? WHERE id = ?")
        .params(Timestamp.from(clock.instant().plus(minute)), opening)
        .update();
    assertThat(readLine("auditor", lines.get("exchange"), opening).statusCode()).isEqualTo(200);
    boolean keptUntilThen = keys.get(opening).isPresent();

    // Act: the minute passes, the job not run
    clock.advance(minute);

    // Assert
    assertThat(keptUntilThen).isTrue();
    assertThat(keys.get(opening)).isEmpty();
  }

  // The five minutes count from the unwrap, not from the commit that follows it: an unwrap that
  // took a while has its time counted from before it
  @Test
  void givenAnUnwrapThatTookTime_whenFiveMinutesPassFromIt_thenItsKeyIsGone() {
    // Arrange: two minutes go by while the key service unwraps
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    Duration slow = Duration.ofMinutes(2);
    doAnswer(
            unwrap -> {
              clock.advance(slow);
              return unwrap.callRealMethod();
            })
        .when(directory)
        .unwrap(any());
    assertThat(readLine("auditor", lines.get("exchange"), opening).statusCode()).isEqualTo(200);
    boolean keptUntilThen = keys.get(opening).isPresent();

    // Act: the rest of the five minutes from the unwrap
    clock.advance(OpenedKeys.KEPT.minus(slow));

    // Assert
    assertThat(keptUntilThen).isTrue();
    assertThat(keys.get(opening)).isEmpty();
  }

  // An end that commits between the read's commit and the keeping of its key has already
  // evicted, before there was a key to evict: the read looks at the opening again once it kept it
  @Test
  void givenAnEndCommittedBeforeTheKeyIsKept_whenRead_thenTheKeyIsNotKept() throws Exception {
    // Arrange
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      doAnswer(
              keep -> {
                HttpResponse<String> closed =
                    pool.submit(() -> step("auditor", opening, "close", ""))
                        .get(30, TimeUnit.SECONDS);
                assertThat(closed.statusCode()).as(closed.body()).isEqualTo(200);
                return keep.callRealMethod();
              })
          .when(keys)
          .keep(anyLong(), any(), any(), any());

      // Act
      HttpResponse<String> response = readLine("auditor", lines.get("exchange"), opening);

      // Assert: the read committed first, so it is served and recorded before the close
      assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }
    assertThat(kinds(events(opening)))
        .containsExactly("closed", "read", "key_unwrapped", "approved", "requested");
    assertThat(keys.get(opening)).isEmpty();
  }

  // The record never shows a read at or after the opening's expiry: the read is judged again as
  // of the instant its record is stamped, which the job's ended_at cannot precede. Its unwrap is
  // recorded alone, as it happened
  @Test
  void givenTheOpeningExpiringWhileTheRecordIsWritten_whenRead_then409AndTheUnwrapAloneRecorded() {
    // Arrange: due in a minute, and the minute passes as the record takes the read's first event
    long opening = approved("2026-10-16", "2026-10-16", "acme", null);
    Duration minute = Duration.ofMinutes(1);
    db.sql("UPDATE audit_openings SET expires_at = ? WHERE id = ?")
        .params(Timestamp.from(clock.instant().plus(minute)), opening)
        .update();
    doAnswer(
            append -> {
              clock.advance(minute);
              return append.callRealMethod();
            })
        .doCallRealMethod()
        .when(recordItself())
        .append(anyLong(), any(OpeningEvent.Kind.class), any(), anyMap());

    // Act
    HttpResponse<String> response = readLine("auditor", lines.get("exchange"), opening);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(409);
    assertThat(detail(response)).isEqualTo("the opening is expired");
    assertThat(response.body()).doesNotContain(TEXT);
    List<JsonNode> recorded = events(opening);
    assertThat(kinds(recorded)).containsExactly("key_unwrapped", "approved", "requested");
    assertUnwrapRecorded(only(recorded, "key_unwrapped"));
    assertThat(keys.get(opening)).isEmpty();
  }

  // Its unwrap and its record each need a transaction of their own: inside a caller's, the record
  // would commit with the caller, after the key was kept and the text handed back
  @Test
  void givenACallersTransaction_whenRead_thenRefused() {
    // Arrange: refused before anything is read, so no opening and no line are needed
    List<AuditRepository.Row> none = List.of();

    // Act
    Throwable refused = catchThrowable(() -> transactions.execute(status -> reader.read(1, none)));

    // Assert
    assertThat(refused).isInstanceOf(IllegalStateException.class);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "/v1/audit/events?key_id=pk_1,          key_id: pk_ and 16 hex digits",
    "/v1/audit/events?opening=abc,          opening: an opening's id",
    "/v1/audit/events/1?opening=abc,        opening: an opening's id",
    "/v1/audit/export?format=json&key_id=pk_1, key_id: pk_ and 16 hex digits",
    "/v1/audit/export?format=json&opening=abc, opening: an opening's id",
    "/v1/audit/events/1/export?format=json&opening=abc, opening: an opening's id"
  })
  void givenAMalformedKeyIdOrOpening_whenRead_then400NamingIt(String path, String detail) {
    // Arrange: the auditor, whom the endpoints' role admits, so nothing but the parameter refuses

    // Act
    HttpResponse<String> response = backend.send("auditor", "GET", path, "");

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(detail(response)).isEqualTo(detail);
  }

  /** A second backend on the same database: as a restart leaves a person's key, nowhere. */
  @Nested
  // A property no code reads: it only makes this class's configuration differ, so Spring starts it
  // a context of its own, with an empty OpenedKeys, as a restarted backend has
  @TestPropertySource(properties = "aisolate.test.backend=restarted")
  class Restarted {

    @LocalServerPort int restartedPort;

    @Test
    void givenARestart_whenReadAgain_thenUnwrappedAgain() {
      // Arrange: read once on the first backend, which keeps the key
      long opening = approved("2026-10-16", "2026-10-16", "acme", null);
      assertThat(readLine("auditor", lines.get("exchange"), opening).statusCode()).isEqualTo(200);
      Backend restarted = new Backend(restartedPort);

      // Act
      HttpResponse<String> again =
          restarted.send(
              "auditor", "GET", EVENTS + "/" + lines.get("exchange") + "?opening=" + opening, "");

      // Assert
      assertThat(again.statusCode()).as(again.body()).isEqualTo(200);
      assertThat(JSON.readTree(again.body()).path("opened").path("status").asString())
          .isEqualTo("opened");
      assertThat(kinds(events(opening)))
          .containsExactly(
              "read", "key_unwrapped", "read", "key_unwrapped", "approved", "requested");
    }
  }

  // Helpers

  /** A request's body; a null is sent as JSON null. */
  private static String form(String from, String to, String space, String airlock) {
    ObjectNode form = JSON.createObjectNode();
    form.put("key_id", KEY);
    form.put("from", from);
    form.put("to", to);
    form.put("space", space);
    form.put("airlock", airlock);
    form.put("reason", REASON);
    return JSON.writeValueAsString(form);
  }

  /** The auditor's request, which the table took; its id. */
  private long requested(String from, String to, String space, String airlock) {
    HttpResponse<String> response =
        backend.send("auditor", "POST", OPENINGS, form(from, to, space, airlock));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    return JSON.readTree(response.body()).path("id").asLong();
  }

  /** The auditor's request, approved by the approver; its id. */
  private long approved(String from, String to, String space, String airlock) {
    long id = requested(from, to, space, airlock);
    HttpResponse<String> response = step("approver", id, "approve", "");
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return id;
  }

  /** jasmine's request for the space on the day, approved by the approver; its id. */
  private long developersOpening(String space, String day) {
    HttpResponse<String> response =
        backend.send("jasmine", "POST", OPENINGS, form(day, day, space, null));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    long id = JSON.readTree(response.body()).path("id").asLong();
    HttpResponse<String> approved = step("approver", id, "approve", "");
    assertThat(approved.statusCode()).as(approved.body()).isEqualTo(200);
    return id;
  }

  /** A space's form: these its developers. */
  private static String space(String id, String... developers) {
    ObjectNode form = JSON.createObjectNode();
    form.put("id", id);
    form.put("name", id);
    ArrayNode listed = form.putArray("developers");
    for (String developer : developers) {
      listed.add(developer);
    }
    form.putArray("roles").add("employee");
    return JSON.writeValueAsString(form);
  }

  /** A line's readable fields in the space on {@link #LAB_DAY}, at 09:00 and the minutes given. */
  private static Map<String, Object> onTheDay(String space, int minute) {
    return Map.of(
        "space", space, "airlock", "lab", "ts", String.format("%sT09:%02d:00Z", LAB_DAY, minute));
  }

  /** An opening of the auditor's on the 16th in acme, in the state named as of now. */
  private long inState(String state) {
    long id =
        List.of("closed", "expired").contains(state)
            ? approved("2026-10-16", "2026-10-16", "acme", null)
            : requested("2026-10-16", "2026-10-16", "acme", null);
    HttpResponse<String> response =
        switch (state) {
          case "denied" -> step("approver", id, "deny", "{\"note\":\"Another period.\"}");
          case "withdrawn" -> step("auditor", id, "withdraw", "");
          case "closed" -> step("auditor", id, "close", "");
          default -> null;
        };
    if (response != null) {
      assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }
    if (state.equals("expired")) {
      clock.advance(HOURS);
    }
    return id;
  }

  /** A key_unwrapped event with its usual fields: the auditor's, of the tests' master key. */
  private static void assertUnwrapRecorded(JsonNode unwrapped) {
    assertThat(unwrapped.propertyNames())
        .containsExactlyInAnyOrder("at", "event", "opening", "actor", "provider", "master_key_ref");
    assertThat(unwrapped.path("actor").asString()).isEqualTo("auditor@example.com");
    assertThat(unwrapped.path("provider").asString()).isEqualTo("secret");
    assertThat(unwrapped.path("master_key_ref").asString())
        .isEqualTo(BackendTestConfig.AUDIT_KEY_REF);
  }

  /**
   * The spied record behind its transactional proxy: a call on the proxy to stub it would meet the
   * proxy's MANDATORY transaction first, outside any.
   */
  private OpeningRecord recordItself() {
    return AopTestUtils.getUltimateTargetObject(record);
  }

  private HttpResponse<String> step(String caller, long id, String step, String body) {
    return backend.send(caller, "POST", OPENINGS + "/" + id + "/" + step, body);
  }

  /** One line, read under the opening. */
  private HttpResponse<String> readLine(String caller, long line, long opening) {
    return backend.send(caller, "GET", EVENTS + "/" + line + "?opening=" + opening, "");
  }

  /** The opening's record, newest first, each entry with its body as {@code event}. */
  private List<JsonNode> events(long opening) {
    return backend
        .get("auditor", OPENINGS + "/events?opening=" + opening)
        .path("events")
        .valueStream()
        .toList();
  }

  private static String kindOf(JsonNode entry) {
    return entry.path("event").path("event").asString();
  }

  /** The events' kinds, newest first. */
  private static List<String> kinds(List<JsonNode> events) {
    return events.stream().map(OpeningReadIntegrationTest::kindOf).toList();
  }

  /** The body of the one event of this kind. */
  private static JsonNode only(List<JsonNode> events, String kind) {
    List<JsonNode> of = events.stream().filter(e -> kindOf(e).equals(kind)).toList();
    assertThat(of).as(kind).hasSize(1);
    return of.getFirst().path("event");
  }

  /** A page's lines by id. */
  private static Map<Long, JsonNode> byId(JsonNode page) {
    Map<Long, JsonNode> byId = new HashMap<>();
    page.path("events").forEach(s -> byId.put(s.path("id").asLong(), s));
    return byId;
  }

  /** The ids of the lines that carry {@code opened}. */
  private static List<Long> opened(Map<Long, JsonNode> listed) {
    return listed.entrySet().stream()
        .filter(e -> e.getValue().has("opened"))
        .map(Map.Entry::getKey)
        .toList();
  }

  private List<Long> ids(List<String> cases) {
    return cases.stream().map(lines::get).toList();
  }

  /** The case's line before sealing, as the test reads JSON: what an opened part must equal. */
  private static JsonNode clear(String caseId) {
    return JSON.readTree(SealedLines.clear(caseId));
  }

  /** The export at this path, in each format, each a file of its own and a read of its own. */
  private Map<String, HttpResponse<byte[]>> exports(String path) {
    Map<String, HttpResponse<byte[]>> files = new LinkedHashMap<>();
    for (String format : List.of("pdf", "xbrl", "json")) {
      String query = (path.contains("?") ? "&" : "?") + "format=" + format;
      files.put(format, backend.download("auditor", path + query));
    }
    return files;
  }

  /** The PDF's text, its whitespace one space: a value the PDF wraps reads as one line. */
  private static String pdfText(byte[] pdf) throws IOException {
    try (PDDocument document = Loader.loadPDF(pdf)) {
      return new PDFTextStripper().getText(document).replaceAll("\\s+", " ");
    }
  }

  /** The PDF's block of the line at this time: from its first line to the next line's. */
  private static String block(String pdf, String head) {
    int start = pdf.indexOf(head);
    assertThat(start).as(head).isNotNegative();
    int next = pdf.indexOf(" UTC acme / ", start + head.length());
    return pdf.substring(start, next < 0 ? pdf.length() : next);
  }

  /** The texts of the report's facts of that concept, in document order. */
  private static List<String> facts(byte[] xml, String concept) throws Exception {
    NodeList nodes =
        DocumentBuilderFactory.newNSInstance()
            .newDocumentBuilder()
            .parse(new ByteArrayInputStream(xml))
            .getElementsByTagNameNS("*", concept);
    return IntStream.range(0, nodes.getLength())
        .mapToObj(i -> nodes.item(i).getTextContent())
        .toList();
  }

  private static String utf8(HttpResponse<byte[]> response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  /** Every event the record holds, of every opening. */
  private long recordSize() {
    return db.sql("SELECT count(*) FROM audit_opening_events").query(Long.class).single();
  }

  private String storedBody(long id) {
    return db.sql("SELECT body FROM audit_events WHERE id = ?")
        .param(id)
        .query(String.class)
        .single();
  }

  private static String detail(HttpResponse<String> response) {
    return JSON.readTree(response.body()).path("detail").asString();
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

  /** A pod's line, with the ingest token of the version it names: its id, a new line. */
  private long ingested(String line) {
    JsonNode readable = JSON.readTree(line);
    String token =
        AuditIngestToken.of(
            BackendTestConfig.INGEST_KEY,
            readable.path("space").asString(),
            readable.path("airlock").asString(),
            readable.path("version").asString());
    URI uri =
        URI.create("http://localhost:" + auditIngestConnector.getLocalPort() + "/v1/audit/events");
    HttpResponse<String> response =
        Http.send(
            Http.bearer(HttpRequest.newBuilder(uri), token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(line))
                .build());
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    return JSON.readTree(response.body()).path("id").asLong();
  }

  /** One context's backend as its callers reach it. */
  private static final class Backend {

    private final int port;
    // Concurrent: a test sends a close from another thread while a read waits
    private final Map<String, String> tokens = new ConcurrentHashMap<>();

    Backend(int port) {
      this.port = port;
    }

    HttpResponse<String> send(String caller, String method, String path, String body) {
      String token = tokens.computeIfAbsent(caller, user -> Tokens.forOperator(user, "password"));
      HttpRequest.Builder request =
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
              .header("Content-Type", "application/json")
              .method(
                  method,
                  method.equals("GET")
                      ? HttpRequest.BodyPublishers.noBody()
                      : HttpRequest.BodyPublishers.ofString(body));
      return Http.send(Http.bearer(request, token).build());
    }

    /** A file, its bytes as sent. */
    HttpResponse<byte[]> download(String caller, String path) {
      String token = tokens.computeIfAbsent(caller, user -> Tokens.forOperator(user, "password"));
      HttpRequest request =
          Http.bearer(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)), token)
              .GET()
              .build();
      return Http.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    JsonNode get(String caller, String path) {
      HttpResponse<String> response = send(caller, "GET", path, "");
      assertThat(response.statusCode()).as(path + ": " + response.body()).isEqualTo(200);
      return JSON.readTree(response.body());
    }
  }
}
