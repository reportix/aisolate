package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.audit.AuditException;
import com.reportix.aisolate.backend.domain.opening.Opening;
import com.reportix.aisolate.backend.domain.opening.Opening.State;
import com.reportix.aisolate.backend.domain.opening.OpeningEvent;
import com.reportix.aisolate.backend.domain.opening.OpeningExpiry;
import com.reportix.aisolate.backend.domain.opening.OpeningRecord;
import com.reportix.aisolate.backend.domain.opening.OpeningRepository;
import com.reportix.aisolate.backend.domain.opening.OpeningService;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.MovableClock;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.backend.support.SealedLines;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Requesting an opening of a person's audit text, deciding it, ending it, and reading the requests
 * and their record: the auditor requests for any space and a space's developer for that space; an
 * approver other than the requester decides; the requester withdraws and closes; the auditor, the
 * approver and the admin read every request and the record, a developer their own requests and
 * their events; a person with no role reaches none of it. The lines are the shared vectors', and
 * the person's lines in jasmine's space and in another, ingested once with their versions' ingest
 * tokens, all sealed with the vectors' key, one of the other space's under another key's id.
 *
 * <p>The backend's clock is a {@link MovableClock}, which the tests move on by a lapse or an
 * expiry, and they run the job themselves: its schedule is pushed out of reach. The database is the
 * class's own and its rows accumulate, so each test asserts on its own openings, or on counts taken
 * as it starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = {
      "aisolate.test.database=aisolate_openings",
      "aisolate.audit.openings.interval=PT24H"
    })
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@AutoConfigureMockMvc
@Import(OpeningIntegrationTest.Time.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OpeningIntegrationTest {

  /**
   * One clock for the class's contexts, the nested one's included: they append to one record, whose
   * ids and instants must rise together, so a context started after the others moved the clock
   * starts where they left it.
   *
   * <p>The time budget: the tests move it on by three lapses of 7 days and three expiries of 8
   * hours, 22 days in all. The record's partitions hold this month and the next, so the total must
   * stay under 28 days whatever day the class starts on; {@link MovableClock#advance} refuses to go
   * further, naming the cause. A test that can make its row due through the table moves nothing.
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
  private static final String OPENINGS = "/v1/audit/openings";

  /** The vectors' person: every case is sealed with their key. */
  private static final String KEY = SealedLines.keyId();

  private static final String REASON = "A complaint of 2026-10-17 names this person's exchanges.";

  /** Decision 6: what the approved event says when nobody but the requester was asked. */
  private static final String AT_ONCE = "this install opens a request without a second person";

  private static final Duration LAPSE = Duration.ofDays(7);

  /** How long an approved opening stays open: the setting's default. */
  private static final Duration HOURS = Duration.ofHours(8);

  private static final String NOTE = "Within the complaint's scope and period.";
  private static final String DENIAL = "The complaint names another period.";

  /** jasmine develops it: she requests for it alone, and reads her own requests alone. */
  private static final String LAB = "openings-lab";

  private static final String DEVELOPED =
      """
      {"id":"openings-lab","name":"Openings lab","developers":["jasmine@example.com"],
       "roles":["employee"]}
      """;

  /** A space nobody develops, which holds the person's lines too. */
  private static final String OTHER = "openings-other";

  /** A key whose one line is in the other space. */
  private static final String OTHERS_ONLY = "pk_00000000000000c4";

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;
  @Autowired OpeningRepository repository;
  @Autowired OpeningService service;
  @Autowired OpeningExpiry expiry;
  @Autowired MovableClock clock;
  @Autowired TransactionOperations transactions;
  @Autowired OpeningRecord record;

  /** For a token no sign-in of the test realm gives: one without a sub. */
  @Autowired MockMvc mvc;

  /** This test's callers, each with a token fetched once a test: a token lives five minutes. */
  private Backend backend;

  @BeforeAll
  void theLinesTheVectorsAndTwoSpaces() {
    // The person's lines in jasmine's space, then in the other, before the vectors': the newest
    // under the key is elena's in acme, then ruth's in the other space, so a developer's request
    // shows that it looks within its scope
    List<String> lines = new ArrayList<>();
    lines.add(SealedLines.sealed("exchange", inThe(LAB, "lab-a", "ivy@example.com", "lab-chat")));
    lines.add(
        SealedLines.sealed("exchange", inThe(LAB, "lab-b", "omar@example.com", "lab-portal")));
    lines.add(
        SealedLines.sealed("exchange", inThe(OTHER, "other", "ruth@example.com", "other-chat")));
    ObjectNode othersOnly =
        (ObjectNode)
            SealedLines.JSON.readTree(
                SealedLines.sealed(
                    "exchange", inThe(OTHER, "other", "paul@example.com", "other-portal")));
    // Its key rewritten without sealing the line again: a request looks the key up and opens no
    // line, so the seal under the old key matters to no test
    ((ObjectNode) othersOnly.get("sealed")).put("key_id", OTHERS_ONLY);
    lines.add(SealedLines.JSON.writeValueAsString(othersOnly));
    // Decision 4 takes the newest line by id: no-trace-id, elena's, goes last (ruling 3)
    List<String> cases = new ArrayList<>(SealedLines.cases());
    cases.remove("no-trace-id");
    cases.add("no-trace-id");
    cases.forEach(id -> lines.add(SealedLines.sealed(id)));
    for (String line : lines) {
      // 201 each, a new line: the order of the ids is the order sent
      assertThat(ingest(line).statusCode()).as(line).isEqualTo(201);
    }
    Backend setup = new Backend(port);
    assertThat(setup.send("andrew", "POST", "/v1/spaces", DEVELOPED).statusCode()).isEqualTo(201);
    assertThat(setup.send("jasmine", "GET", "/v1/spaces/" + LAB, "").statusCode()).isEqualTo(200);
    String other =
        """
        {"id":"openings-other","name":"Openings other","developers":[],"roles":["employee"]}
        """;
    assertThat(setup.send("andrew", "POST", "/v1/spaces", other).statusCode()).isEqualTo(201);
  }

  @BeforeEach
  void callers() {
    backend = new Backend(port);
  }

  @Test
  void givenAnAuditor_whenRequesting_thenRequestedAndRecorded() {
    // Arrange
    String form = form(KEY, "2026-10-16", "2026-10-16", "acme", null, REASON);

    // Act
    HttpResponse<String> response = backend.send("auditor", "POST", OPENINGS, form);

    // Assert: the person is the newest line's, no-trace-id's; the vectors' key has no row yet
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    JsonNode opening = JSON.readTree(response.body());
    long id = opening.path("id").asLong();
    assertThat(opening.path("state").asString()).isEqualTo("requested");
    assertThat(opening.path("key_id").asString()).isEqualTo(KEY);
    assertThat(opening.path("user").asString()).isEqualTo("elena@example.com");
    assertThat(opening.path("client").asString()).isEqualTo("acme-chat");
    assertThat(opening.path("subject").isNull()).isTrue();
    assertThat(opening.path("from").asString()).isEqualTo("2026-10-16");
    assertThat(opening.path("to").asString()).isEqualTo("2026-10-16");
    assertThat(opening.path("space").asString()).isEqualTo("acme");
    assertThat(opening.path("airlock").isNull()).isTrue();
    assertThat(opening.path("reason").asString()).isEqualTo(REASON);
    assertThat(opening.path("requester").asString()).isEqualTo("auditor@example.com");
    assertThat(opening.path("requester_role").asString()).isEqualTo("auditor");
    assertThat(opening.path("mine").asBoolean()).isTrue();
    assertThat(Instant.parse(opening.path("requested_at").asString())).isNotNull();
    for (String undecided : List.of("decided_by", "decided_at", "note", "expires_at", "ended_at")) {
      assertThat(opening.path(undecided).isNull()).as(undecided).isTrue();
    }
    List<JsonNode> events = events("auditor", id);
    assertThat(events).hasSize(1);
    JsonNode event = events.getFirst().path("event");
    assertThat(event.propertyNames())
        .containsExactlyInAnyOrder(
            "at", "event", "opening", "actor", "role", "key_id", "user", "client", "from", "to",
            "space", "airlock", "reason");
    assertThat(event.path("event").asString()).isEqualTo("requested");
    assertThat(event.path("opening").asLong()).isEqualTo(id);
    assertThat(event.path("actor").asString()).isEqualTo("auditor@example.com");
    assertThat(event.path("role").asString()).isEqualTo("auditor");
    assertThat(event.path("key_id").asString()).isEqualTo(KEY);
    assertThat(event.path("user").asString()).isEqualTo("elena@example.com");
    assertThat(event.path("client").asString()).isEqualTo("acme-chat");
    assertThat(event.path("from").asString()).isEqualTo("2026-10-16");
    assertThat(event.path("to").asString()).isEqualTo("2026-10-16");
    assertThat(event.path("space").asString()).isEqualTo("acme");
    assertThat(event.path("airlock").isNull()).isTrue();
    assertThat(event.path("reason").asString()).isEqualTo(REASON);
    assertThat(Instant.parse(events.getFirst().path("at").asString()))
        .isEqualTo(Instant.parse(event.path("at").asString()));
    assertThat(backend.get("auditor", OPENINGS + "/verify").path("status").asString())
        .isEqualTo("ok");
  }

  // The approver decides and reads no line, the admin reads what the auditor reads and asks
  // nothing, a person with no role reaches no opening: none of them requests. A developer requests
  // for their own space (decision 7's tests below).
  @ParameterizedTest
  @ValueSource(strings = {"approver", "andrew", "guest"})
  void givenACallerWhoMayNotRequest_whenRequesting_then403AndNothingRecorded(String caller) {
    // Arrange
    String form = form(KEY, "2026-10-16", "2026-10-16", "acme", null, REASON);
    long rows = count("audit_openings");
    long events = count("audit_opening_events");

    // Act
    HttpResponse<String> response = backend.send(caller, "POST", OPENINGS, form);

    // Assert
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(count("audit_openings")).isEqualTo(rows);
    assertThat(count("audit_opening_events")).isEqualTo(events);
  }

  // A space's developer (decisions 6 to 8)

  // Decision 7: the person is the newest line's within the request's scope, the space and its
  // airlock when named, so a developer learns nothing of their lines elsewhere. The newest line
  // under the key is elena's, in acme, and the newest in the other space ruth's.
  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "the space,         ,      omar@example.com, lab-portal",
    "one airlock of it, lab-a, ivy@example.com,  lab-chat"
  })
  void givenADeveloper_whenRequestingForTheirSpace_thenCreatedAsDeveloper(
      String scope, String airlock, String user, String client) {
    // Arrange
    String form = form(KEY, "2026-10-16", "2026-10-16", LAB, airlock, REASON);

    // Act
    HttpResponse<String> response = backend.send("jasmine", "POST", OPENINGS, form);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    JsonNode opening = JSON.readTree(response.body());
    assertThat(opening.path("state").asString()).isEqualTo("requested");
    assertThat(opening.path("requester").asString()).isEqualTo("jasmine@example.com");
    assertThat(opening.path("requester_role").asString()).isEqualTo("developer");
    assertThat(opening.path("space").asString()).isEqualTo(LAB);
    assertThat(opening.path("user").asString()).isEqualTo(user);
    assertThat(opening.path("client").asString()).isEqualTo(client);
    assertThat(opening.path("mine").asBoolean()).isTrue();
    List<JsonNode> events = events("approver", opening.path("id").asLong());
    assertThat(kinds(events)).containsExactly("requested");
    JsonNode requested = events.getFirst().path("event");
    assertThat(requested.path("actor").asString()).isEqualTo("jasmine@example.com");
    assertThat(requested.path("role").asString()).isEqualTo("developer");
    assertThat(requested.path("user").asString()).isEqualTo(user);
    assertThat(requested.path("client").asString()).isEqualTo(client);
    assertThat(requested.path("space").asString()).isEqualTo(LAB);
  }

  static Stream<Arguments> notTheirSpace() {
    List<String> required =
        List.of("space: required: a developer requests for one of their spaces");
    String notTheirs = "not a developer of this space";
    return Stream.of(
        arguments(named("no space", null), 400, "invalid form", required),
        arguments(named("a blank space", " \t "), 400, "invalid form", required),
        arguments(named("a space she does not develop", OTHER), 403, notTheirs, List.of()),
        arguments(
            named("a space that does not exist", "openings-none"), 403, notTheirs, List.of()));
  }

  // Decision 7, after the key id's form: nothing of the person is looked for until the space is
  // one the developer develops, and nothing is written for a refused request. The other space
  // holds the person's lines, which the refusal does not name.
  @ParameterizedTest(name = "{0}")
  @MethodSource("notTheirSpace")
  void givenADeveloper_whenRequestingWithoutASpaceOrForAnother_thenRefusedAndNothingRecorded(
      String space, int status, String detail, List<String> errors) {
    // Arrange
    String form = form(KEY, "2026-10-16", "2026-10-16", space, null, REASON);
    long rows = count("audit_openings");
    long events = count("audit_opening_events");

    // Act
    HttpResponse<String> response = backend.send("jasmine", "POST", OPENINGS, form);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    assertThat(detail(response)).isEqualTo(detail);
    assertThat(errors(response)).isEqualTo(errors);
    assertThat(response.body()).doesNotContain("ruth@example.com", "other-chat");
    assertThat(count("audit_openings")).isEqualTo(rows);
    assertThat(count("audit_opening_events")).isEqualTo(events);
  }

  @Test
  void givenADeveloper_whenTheKeysLinesAreInAnotherSpaceOnly_then404AndNothingOfThem() {
    // Arrange: the key's one line, which a request for every space would name, is in the other
    String form = form(OTHERS_ONLY, "2026-10-16", "2026-10-16", LAB, null, REASON);
    assertThat(
            db.sql("SELECT count(*) FROM audit_events WHERE key_id = ? AND space = ?")
                .params(OTHERS_ONLY, OTHER)
                .query(Long.class)
                .single())
        .isEqualTo(1);
    long rows = count("audit_openings");
    long events = count("audit_opening_events");

    // Act
    HttpResponse<String> response = backend.send("jasmine", "POST", OPENINGS, form);

    // Assert: as for a key no line carries, so she cannot tell the person has lines elsewhere
    assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
    assertThat(detail(response)).isEqualTo("no audit line carries this key");
    assertThat(response.body()).doesNotContain("paul@example.com", "other-portal", OTHER);
    assertThat(count("audit_openings")).isEqualTo(rows);
    assertThat(count("audit_opening_events")).isEqualTo(events);
  }

  // Decision 6: the auditor's role decides, so an auditor whom a space's list names requests as
  // the auditor, with the auditor's scope, whether naming no space or the one they develop: the
  // person is the newest line anywhere's, where a developer naming that space, which holds no line,
  // would be 404
  @ParameterizedTest(name = "space {0}")
  @NullSource
  @ValueSource(strings = "openings-audited")
  void givenADeveloperWhoAudits_whenRequesting_thenAsAuditor(String space) {
    // Arrange: the auditor on a space's list; the first row makes the space, the second finds it
    String audited =
        """
        {"id":"openings-audited","name":"Openings audited","developers":["auditor@example.com"],
         "roles":["employee"]}
        """;
    assertThat(backend.send("andrew", "POST", "/v1/spaces", audited).statusCode()).isIn(201, 409);
    String form = form(KEY, "2026-10-16", "2026-10-16", space, null, REASON);

    // Act
    HttpResponse<String> response = backend.send("auditor", "POST", OPENINGS, form);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    JsonNode opening = JSON.readTree(response.body());
    assertThat(opening.path("requester_role").asString()).isEqualTo("auditor");
    assertThat(opening.path("space").isNull() ? null : opening.path("space").asString())
        .isEqualTo(space);
    assertThat(opening.path("user").asString()).isEqualTo("elena@example.com");
    JsonNode requested = events("auditor", opening.path("id").asLong()).getFirst().path("event");
    assertThat(requested.path("role").asString()).isEqualTo("auditor");
  }

  // Decision 6: the admin's role answers for neither requester, even where a space's list names
  // the admin, as the AIsolate UI shows the admin as admin in every space
  @Test
  void givenTheAdminOnASpacesList_whenRequesting_then403AndNothingRecorded() {
    // Arrange: andrew on jasmine's space's list, which changes nothing else of his: the admin's
    // role opens every space already
    String listsAndrew =
        DEVELOPED.replace(
            "\"jasmine@example.com\"", "\"jasmine@example.com\",\"andrew@example.com\"");
    HttpResponse<String> listed = backend.send("andrew", "PUT", "/v1/spaces/" + LAB, listsAndrew);
    assertThat(listed.statusCode()).as(listed.body()).isEqualTo(200);
    assertThat(
            JSON.readTree(listed.body()).path("developers").valueStream().map(JsonNode::asString))
        .contains("andrew@example.com");
    long rows = count("audit_openings");
    long events = count("audit_opening_events");

    // Act: for that space, and for every space
    List<HttpResponse<String>> answers =
        Stream.of(LAB, null)
            .map(space ->
                backend.send(
                    "andrew",
                    "POST",
                    OPENINGS,
                    form(KEY, "2026-10-16", "2026-10-16", space, null, REASON)))
            .toList();

    // Assert
    assertThat(answers).extracting(HttpResponse::statusCode).containsOnly(403);
    assertThat(answers).extracting(OpeningIntegrationTest::detail).containsOnly("forbidden");
    assertThat(count("audit_openings")).isEqualTo(rows);
    assertThat(count("audit_opening_events")).isEqualTo(events);
  }

  // Decision 8: her own requests, each of them and their events; the others', the waiting ones
  // and the whole record not
  @Test
  void givenADeveloper_whenReadingOpenings_thenTheirOwnAlone() {
    // Arrange: one request of hers, one of the auditor's
    long theirs = requestedInTheLab();
    long another = requested("auditor");
    List<String> paths =
        List.of(
            OPENINGS,
            OPENINGS + "?view=all",
            OPENINGS + "?view=waiting",
            OPENINGS + "/" + theirs,
            OPENINGS + "/" + another,
            OPENINGS + "/events?opening=" + theirs,
            OPENINGS + "/events?opening=" + another,
            OPENINGS + "/events",
            OPENINGS + "/verify");

    // Act
    List<JsonNode> mine = listAll("jasmine", "view=mine");
    Map<String, HttpResponse<String>> answers = new LinkedHashMap<>();
    paths.forEach(path -> answers.put(path, backend.send("jasmine", "GET", path, "")));

    // Assert
    assertThat(ids(mine)).contains(theirs).doesNotContain(another);
    assertThat(mine)
        .allSatisfy(opening -> {
          assertThat(opening.path("mine").asBoolean()).isTrue();
          assertThat(opening.path("requester").asString()).isEqualTo("jasmine@example.com");
        });
    Map<String, String> said = new LinkedHashMap<>();
    answers.forEach((path, answer) ->
        said.put(
            path, answer.statusCode() + (answer.statusCode() == 200 ? "" : " " + detail(answer))));
    assertThat(said)
        .containsExactly(
            entry(OPENINGS, "403 forbidden"),
            entry(OPENINGS + "?view=all", "403 forbidden"),
            entry(OPENINGS + "?view=waiting", "403 forbidden"),
            entry(OPENINGS + "/" + theirs, "200"),
            entry(OPENINGS + "/" + another, "403 not your opening"),
            entry(OPENINGS + "/events?opening=" + theirs, "200"),
            entry(OPENINGS + "/events?opening=" + another, "403 not your opening"),
            entry(OPENINGS + "/events", "403 forbidden"),
            entry(OPENINGS + "/verify", "403 forbidden"));
    JsonNode own = JSON.readTree(answers.get(OPENINGS + "/" + theirs).body());
    assertThat(own.path("id").asLong()).isEqualTo(theirs);
    assertThat(own.path("mine").asBoolean()).isTrue();
    JsonNode record = JSON.readTree(answers.get(OPENINGS + "/events?opening=" + theirs).body());
    assertThat(
            record.path("events").valueStream().map(e -> e.path("event").path("opening").asLong()))
        .containsExactly(theirs);
    for (String refused :
        List.of(OPENINGS + "/" + another, OPENINGS + "/events?opening=" + another)) {
      assertThat(answers.get(refused).body()).doesNotContain("elena@example.com", "acme-chat");
    }
  }

  // Decision 8: she ends her own as the auditor does
  @ParameterizedTest(name = "{1} while {0}")
  @CsvSource({"requested, withdraw, withdrawn", "approved, close, closed"})
  void givenADevelopersRequest_whenTheyWithdrawOrClose_thenItEnds(
      String state, String step, String ended) {
    // Arrange
    long id = requestedInTheLab();
    if (state.equals("approved")) {
      assertThat(step("approver", id, "approve", note(NOTE)).statusCode()).isEqualTo(200);
    }

    // Act
    HttpResponse<String> response = step("jasmine", id, step, "");

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("state").asString()).isEqualTo(ended);
    List<JsonNode> events = events("jasmine", id);
    assertThat(kinds(events).getFirst()).isEqualTo(ended);
    assertThat(events.getFirst().path("event").path("actor").asString())
        .isEqualTo("jasmine@example.com");
  }

  static Stream<Arguments> malformed() {
    String day = "2026-10-16";
    return Stream.of(
        arguments(
            named("a key id that is no key's", form("pk_1", day, day, "acme", null, REASON)),
            "key_id"),
        arguments(named("no key id", form(null, day, day, "acme", null, REASON)), "key_id"),
        arguments(
            named("from as no date", form(KEY, "16/10/2026", day, "acme", null, REASON)), "from"),
        // Dates the parser takes outside years 1 to 9999: PostgreSQL's date cannot hold the first
        // two, and neither the third's 1 BC nor the fourth's 10000 is a day anyone audits
        arguments(
            named("from in the year -50000", form(KEY, "-50000-01-01", day, "acme", null, REASON)),
            "from"),
        arguments(
            named(
                "from in the year 9999999", form(KEY, "+9999999-01-01", day, "acme", null, REASON)),
            "from"),
        arguments(
            named(
                "from in the year 0", form(KEY, "0000-12-31", "0001-01-01", "acme", null, REASON)),
            "from"),
        arguments(
            named(
                "to in the year 10000",
                form(KEY, "9999-12-31", "+10000-01-01", "acme", null, REASON)),
            "to"),
        arguments(
            named("to before from", form(KEY, day, "2026-10-15", "acme", null, REASON)), "to"),
        arguments(
            named("32 days", form(KEY, "2026-10-01", "2026-11-01", "acme", null, REASON)), "to"),
        arguments(
            named("an airlock without its space", form(KEY, day, day, null, "hr", REASON)),
            "airlock"),
        arguments(
            named("a space that is no space's id", form(KEY, day, day, "Acme HR", null, REASON)),
            "space"),
        arguments(named("a blank reason", form(KEY, day, day, "acme", null, " \t ")), "reason"),
        arguments(
            named(
                "a reason of 2,001 characters",
                form(KEY, day, day, "acme", null, "a".repeat(2001))),
            "reason"),
        arguments(
            named(
                "a reason holding U+0000", form(KEY, day, day, "acme", null, "before\u0000after")),
            "reason"),
        arguments(
            named(
                "a reason that is no text",
                "{\"key_id\":\""
                    + KEY
                    + "\",\"from\":\""
                    + day
                    + "\",\"to\":\""
                    + day
                    + "\","
                    + "\"reason\":[\"why\"]}"),
            "reason"),
        arguments(named("a body that is no JSON object", "[]"), "body"),
        arguments(named("a body that is no JSON", "{\"key_id\":"), "body"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("malformed")
  void givenAMalformedRequest_whenSent_then400NamingTheField(String body, String field) {
    // Arrange
    long rows = count("audit_openings");

    // Act
    HttpResponse<String> response = backend.send("auditor", "POST", OPENINGS, body);

    // Assert: that field and no other, so the parts that are right are not reported
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    JsonNode problem = JSON.readTree(response.body());
    assertThat(problem.path("detail").asString()).isEqualTo("invalid form");
    List<String> errors = problem.path("errors").valueStream().map(JsonNode::asString).toList();
    assertThat(errors).isNotEmpty().allMatch(error -> error.startsWith(field + ": "));
    assertThat(count("audit_openings")).isEqualTo(rows);
  }

  @Test
  void givenTheLongestPeriod_whenRequested_thenAccepted() {
    // Arrange: 31 days, both counted (decision 2)
    String form = form(KEY, "2026-10-01", "2026-10-31", null, null, REASON);

    // Act
    HttpResponse<String> response = backend.send("auditor", "POST", OPENINGS, form);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    JsonNode opening = JSON.readTree(response.body());
    assertThat(opening.path("from").asString()).isEqualTo("2026-10-01");
    assertThat(opening.path("to").asString()).isEqualTo("2026-10-31");
    assertThat(opening.path("space").isNull()).isTrue();
  }

  @Test
  void givenAKeyNoLineCarries_whenRequested_then404() {
    // Arrange
    String form = form("pk_00000000000000ff", "2026-10-16", "2026-10-16", "acme", null, REASON);
    long rows = count("audit_openings");

    // Act
    HttpResponse<String> response = backend.send("auditor", "POST", OPENINGS, form);

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("no audit line carries this key");
    assertThat(count("audit_openings")).isEqualTo(rows);
  }

  @Test
  void givenAKeyInTheDirectory_whenRequested_thenItsSubjectAndItsNewestLinesPerson() {
    // Arrange: a line sealed with a key the directory holds, which the vectors' key is not
    String keyId = "pk_00000000000000b2";
    ObjectNode line = (ObjectNode) SealedLines.JSON.readTree(SealedLines.sealed("exchange"));
    ((ObjectNode) line.get("sealed")).put("key_id", keyId);
    assertThat(ingest(SealedLines.JSON.writeValueAsString(line)).statusCode()).isEqualTo(201);
    db.sql(
            "INSERT INTO person_keys (key_id, subject, purpose, public_key, wrapped_key, provider,"
                + " master_key_ref) VALUES (?, 'openings-person', 'audit-text', ?, ?, 'secret', ?)")
        .params(keyId, new byte[] {1}, new byte[] {1}, BackendTestConfig.AUDIT_KEY_REF)
        .update();

    // Act
    HttpResponse<String> response =
        backend.send(
            "auditor",
            "POST",
            OPENINGS,
            form(keyId, "2026-10-16", "2026-10-16", null, null, REASON));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    JsonNode opening = JSON.readTree(response.body());
    assertThat(opening.path("subject").asString()).isEqualTo("openings-person");
    assertThat(opening.path("user").asString()).isEqualTo("eric@example.com");
    JsonNode read = backend.get("approver", OPENINGS + "/" + opening.path("id").asLong());
    assertThat(read.path("subject").asString()).isEqualTo("openings-person");
  }

  @Test
  void givenRequests_whenListedByEachReader_thenWhatTheyMaySee() {
    // Arrange: one of the auditor's, one of the person who holds both roles, one of a developer's
    long byAuditor = requested("auditor");
    long byBoth = requested("auditor-approver");
    long byDeveloper = requestedInTheLab();

    // Act
    Map<String, List<Long>> all = new LinkedHashMap<>();
    for (String reader : List.of("auditor", "approver", "andrew")) {
      all.put(reader, ids(listAll(reader, "view=all")));
    }
    // Every request (the list's default) and what waits: a developer reads her own alone
    List<Integer> refused =
        Stream.of("jasmine", "guest")
            .flatMap(caller ->
                Stream.of(OPENINGS, OPENINGS + "?view=waiting")
                    .map(path -> backend.send(caller, "GET", path, "").statusCode()))
            .toList();
    List<JsonNode> mine = listAll("auditor", "view=mine");
    List<JsonNode> developersOwn = listAll("jasmine", "view=mine");
    List<JsonNode> waitingForApprover = listAll("approver", "view=waiting");
    List<JsonNode> waitingForBoth = listAll("auditor-approver", "view=waiting");

    // Assert: what is waiting is never one's own request, which one may not decide
    assertThat(all.get("auditor")).contains(byAuditor, byBoth, byDeveloper);
    assertThat(all.get("approver")).isEqualTo(all.get("auditor"));
    assertThat(all.get("andrew")).isEqualTo(all.get("auditor"));
    assertThat(refused).containsOnly(403);
    assertThat(ids(mine)).contains(byAuditor).doesNotContain(byBoth, byDeveloper);
    assertThat(ids(developersOwn)).contains(byDeveloper).doesNotContain(byAuditor, byBoth);
    assertThat(mine)
        .allSatisfy(opening -> {
          assertThat(opening.path("mine").asBoolean()).isTrue();
          assertThat(opening.path("requester").asString()).isEqualTo("auditor@example.com");
        });
    assertThat(ids(waitingForApprover)).contains(byAuditor, byBoth, byDeveloper);
    assertThat(ids(waitingForBoth)).contains(byAuditor, byDeveloper).doesNotContain(byBoth);
    assertThat(waitingForBoth)
        .allSatisfy(opening -> {
          assertThat(opening.path("state").asString()).isEqualTo("requested");
          assertThat(opening.path("mine").asBoolean()).isFalse();
        });
  }

  @Test
  void givenAStateAsked_whenListed_thenThoseInItAlone() {
    // Arrange: one of each, so neither list's assertion holds of an empty one
    long requested = requested("auditor");
    long denied = requested("auditor");
    assertThat(step("approver", denied, "deny", note(DENIAL)).statusCode()).isEqualTo(200);

    // Act
    List<JsonNode> inRequested = listAll("approver", "state=requested");
    List<JsonNode> inDenied = listAll("approver", "state=denied");

    // Assert
    assertThat(ids(inRequested)).contains(requested).doesNotContain(denied);
    assertThat(inRequested)
        .allSatisfy(opening -> assertThat(opening.path("state").asString()).isEqualTo("requested"));
    assertThat(ids(inDenied)).contains(denied).doesNotContain(requested);
    assertThat(inDenied)
        .allSatisfy(opening -> assertThat(opening.path("state").asString()).isEqualTo("denied"));
  }

  // The list's state is decided in SQL, the answer's by Opening.stateAt: the two must agree at
  // the edges, to the microsecond the table keeps.
  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "a request one microsecond before it lapses,     false, -PT0.000001S, REQUESTED, LAPSED",
    "a request at the instant it lapses,             false, PT0S,         LAPSED,    REQUESTED",
    "an opening one microsecond before it expires,   true,  -PT0.000001S, APPROVED,  EXPIRED",
    "an opening at the instant it expires,           true,  PT0S,         EXPIRED,   APPROVED"
  })
  void givenTheLapseAndTheExpiry_whenListedByState_thenAsTheOpeningsStateAtSays(
      String description, boolean approved, Duration fromTheEdge, State expected, State not) {
    // Arrange: approved by the table alone, the record left out, for the edge of its expiry
    long id = requested("auditor");
    Opening requested = repository.find(id).orElseThrow();
    Instant at = requested.requestedAt();
    Opening opening =
        approved
            ? repository.approve(id, null, null, at, "an edge", at.plus(Duration.ofHours(8)))
            : requested;
    Instant edge = approved ? opening.expiresAt() : at.plus(LAPSE);
    Instant now = edge.plus(fromTheEdge);

    // Act
    List<Long> listed = rowIds(new OpeningRepository.Filter(null, null, expected, now, LAPSE));
    List<Long> notListed = rowIds(new OpeningRepository.Filter(null, null, not, now, LAPSE));

    // Assert
    assertThat(opening.stateAt(now, LAPSE)).isEqualTo(expected);
    assertThat(listed).contains(id);
    assertThat(notListed).doesNotContain(id);
  }

  // The role first: a caller it refuses learns nothing of which ids exist. A developer, whom it
  // admits for her own requests, is refused another's (decision 8) and told an id that is none,
  // as a read within an opening and a step already tell her.
  @ParameterizedTest(name = "{0}: {1}, verify {2}, an unknown id {3}")
  @CsvSource({
    "auditor,  200, 200, 404",
    "approver, 200, 200, 404",
    "andrew,   200, 200, 404",
    "jasmine,  403, 403, 404",
    "guest,    403, 403, 403"
  })
  void givenAnOpening_whenReadByIdOrItsEvents_thenTheReadersSeeItAndOthersDoNot(
      String caller, int ofTheOpening, int ofTheRecord, int ofTheUnknown) {
    // Arrange: the auditor's
    long id = requested("auditor");
    long unknown = id + 1_000_000;

    // Act
    List<Integer> statuses =
        Stream.of(
                OPENINGS + "/" + id,
                OPENINGS + "/events?opening=" + id,
                OPENINGS + "/verify",
                OPENINGS + "/" + unknown,
                OPENINGS + "/events?opening=" + unknown)
            .map(path -> backend.send(caller, "GET", path, "").statusCode())
            .toList();

    // Assert
    assertThat(statuses)
        .containsExactly(ofTheOpening, ofTheOpening, ofTheRecord, ofTheUnknown, ofTheUnknown);
  }

  @ParameterizedTest(name = "{0}: mine {1}")
  @CsvSource({"auditor, true", "approver, false", "andrew, false", "auditor-approver, false"})
  void givenAnOpening_whenReadByEachReader_thenMineForItsRequesterAlone(
      String reader, boolean mine) {
    // Arrange
    long id = requested("auditor");

    // Act
    JsonNode opening = backend.get(reader, OPENINGS + "/" + id);

    // Assert
    assertThat(opening.path("id").asLong()).isEqualTo(id);
    assertThat(opening.path("mine").asBoolean()).isEqualTo(mine);
  }

  @Test
  void givenAnApprover_whenTheAuditIsRead_then403() {
    // Arrange: a line the auditor reads
    long line = db.sql("SELECT max(id) FROM audit_events").query(Long.class).single();
    assertThat(backend.send("auditor", "GET", "/v1/audit/events/" + line, "").statusCode())
        .isEqualTo(200);

    // Act
    List<HttpResponse<String>> answers =
        Stream.of(
                "/v1/audit/events",
                "/v1/audit/events/" + line,
                "/v1/audit/export?format=json",
                "/v1/audit/events/" + line + "/export?format=json",
                "/v1/audit/verify?space=acme&airlock=hr")
            .map(path -> backend.send("approver", "GET", path, ""))
            .toList();

    // Assert: the approver reads no line
    assertThat(answers).extracting(HttpResponse::statusCode).containsOnly(403);
    assertThat(answers)
        .extracting(HttpResponse::body)
        .noneMatch(body -> body.contains(KEY) || body.contains("acme-chat"));
  }

  @Test
  void givenMoreThanAPage_whenListed_thenTheCursorWalksIt() {
    // Arrange: five requests, the auditor's newest
    List<Long> five = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      five.add(requested("auditor"));
    }

    // Act: every page of two, from the first
    List<JsonNode> pages = new ArrayList<>();
    String cursor = null;
    do {
      JsonNode page =
          backend.get(
              "auditor",
              OPENINGS + "?view=mine&limit=2" + (cursor == null ? "" : "&cursor=" + cursor));
      pages.add(page);
      cursor = page.path("next_cursor").isString() ? page.path("next_cursor").asString() : null;
    } while (cursor != null);

    // Assert: newest first, each once, and every one the list holds
    List<Long> walked =
        pages.stream()
            .flatMap(page -> ids(page.path("openings").valueStream().toList()).stream())
            .toList();
    assertThat(walked.subList(0, 5)).containsExactlyElementsOf(five.reversed());
    assertThat(walked).doesNotHaveDuplicates().isSortedAccordingTo(Comparator.reverseOrder());
    assertThat(walked).containsExactlyElementsOf(ids(listAll("auditor", "view=mine")));
    for (JsonNode page : pages.subList(0, pages.size() - 1)) {
      List<Long> ids = ids(page.path("openings").valueStream().toList());
      assertThat(ids).hasSize(2);
      assertThat(page.path("next_cursor").asString()).isEqualTo(String.valueOf(ids.getLast()));
    }
    assertThat(pages.getLast().path("openings").size()).isBetween(1, 2);
    assertThat(pages.getLast().path("next_cursor").isNull()).isTrue();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "/v1/audit/openings?view=other,           view",
    "/v1/audit/openings?state=open,           state",
    "/v1/audit/openings?state=REQUESTED,      state",
    "/v1/audit/openings?limit=0,              limit",
    "/v1/audit/openings?limit=201,            limit",
    "/v1/audit/openings?limit=abc,            limit",
    "/v1/audit/openings/abc,                  id",
    "/v1/audit/openings/99999999999999999999, id",
    "/v1/audit/openings?cursor=next,          cursor",
    "/v1/audit/openings/events?opening=one,   opening",
    "/v1/audit/openings/events?before=next,   before"
  })
  void givenAQueryOutsideItsWords_whenRead_then400NamingIt(String path, String parameter) {
    // Arrange: a reader, so nothing but the query refuses

    // Act
    HttpResponse<String> response = backend.send("approver", "GET", path, "");

    // Assert: named once, then what it takes
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .startsWith(parameter + ": ")
        .doesNotStartWith(parameter + ": " + parameter);
  }

  // The role is judged before any parameter: a caller it refuses learns nothing from one that is
  // malformed, and no id past a long is bound before the role is asked.
  @ParameterizedTest(name = "{0} {1}")
  @CsvSource({
    "GET,  /v1/audit/openings?limit=abc",
    "GET,  /v1/audit/openings/abc",
    "GET,  /v1/audit/openings/99999999999999999999",
    "POST, /v1/audit/openings/abc/approve",
    "POST, /v1/audit/openings/99999999999999999999/deny",
    "POST, /v1/audit/openings/abc/withdraw",
    "POST, /v1/audit/openings/99999999999999999999/close"
  })
  void givenAMalformedIdOrLimit_whenAGuestSendsIt_then403(String method, String path) {
    // Arrange: guest has no role of the openings

    // Act
    HttpResponse<String> response = backend.send("guest", method, path, note(NOTE));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(403);
  }

  @ParameterizedTest(name = "{0} {2} {1}")
  @CsvSource({
    "approver, abc,                  approve",
    "approver, 99999999999999999999, deny",
    "auditor,  abc,                  withdraw",
    "auditor,  99999999999999999999, close"
  })
  void givenAMalformedId_whenStepped_then400NamingIt(String caller, String id, String step) {
    // Arrange: a caller the step's role admits, so nothing but the id refuses

    // Act
    HttpResponse<String> response =
        backend.send(caller, "POST", OPENINGS + "/" + id + "/" + step, note(NOTE));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(detail(response)).startsWith("id: ");
  }

  // Deciding

  @Test
  void givenARequest_whenAnApproverApproves_thenApprovedForTheHoursAndRecorded() {
    // Arrange
    long id = requested("auditor");

    // Act
    HttpResponse<String> response = step("approver", id, "approve", note(NOTE));

    // Assert: open for the hours from the decision, which the record names its approver for
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode opening = JSON.readTree(response.body());
    assertThat(opening.path("state").asString()).isEqualTo("approved");
    assertThat(opening.path("decided_by").asString()).isEqualTo("approver@example.com");
    Instant decidedAt = Instant.parse(opening.path("decided_at").asString());
    assertThat(Instant.parse(opening.path("expires_at").asString()))
        .isEqualTo(decidedAt.plus(HOURS));
    assertThat(opening.path("note").asString()).isEqualTo(NOTE);
    assertThat(opening.path("ended_at").isNull()).isTrue();
    assertThat(opening.path("mine").asBoolean()).isFalse();
    assertThat(opening("auditor", id).path("state").asString()).isEqualTo("approved");
    List<JsonNode> events = events("auditor", id);
    assertThat(kinds(events)).containsExactly("approved", "requested");
    JsonNode approved = events.getFirst().path("event");
    assertThat(approved.propertyNames())
        .containsExactlyInAnyOrder("at", "event", "opening", "actor", "note");
    assertThat(approved.path("actor").asString()).isEqualTo("approver@example.com");
    assertThat(approved.path("note").asString()).isEqualTo(NOTE);
  }

  @ParameterizedTest(name = "body {0}")
  @ValueSource(strings = {"", "{}", "{\"note\":null}", "{\"note\":\" \\t \"}"})
  void givenARequest_whenApprovedWithoutANote_thenApprovedAndTheNoteNull(String body) {
    // Arrange: approve takes a note, and needs none
    long id = requested("auditor");

    // Act
    HttpResponse<String> response = step("approver", id, "approve", body);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode opening = JSON.readTree(response.body());
    assertThat(opening.path("state").asString()).isEqualTo("approved");
    assertThat(opening.path("note").isNull()).isTrue();
    JsonNode approved = events("auditor", id).getFirst().path("event");
    assertThat(approved.path("event").asString()).isEqualTo("approved");
    assertThat(approved.has("note")).isTrue();
    assertThat(approved.path("note").isNull()).isTrue();
  }

  @ParameterizedTest(name = "body {0}")
  @ValueSource(strings = {"", "{}", "{\"note\":null}", "{\"note\":\" \\t \"}"})
  void givenARequest_whenDeniedWithoutANote_then400AndStillRequested(String body) {
    // Arrange
    long id = requested("auditor");

    // Act
    HttpResponse<String> response = step("approver", id, "deny", body);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response)).containsExactly("note: required");
    assertThat(opening("auditor", id).path("state").asString()).isEqualTo("requested");
    assertThat(kinds(events("auditor", id))).containsExactly("requested");
  }

  static Stream<Arguments> malformedNotes() {
    return Stream.of(
        arguments(named("a note that is no text", "{\"note\":5}"), "note"),
        arguments(named("a note of 2,001 characters", note("a".repeat(2001))), "note"),
        arguments(named("a note holding U+0000", note("before\u0000after")), "note"),
        arguments(named("a body that is no JSON object", "[]"), "body"),
        arguments(named("a body that is no JSON", "{\"note\":"), "body"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("malformedNotes")
  void givenAMalformedNote_whenApproved_then400NamingTheFieldAndStillRequested(
      String body, String field) {
    // Arrange
    long id = requested("auditor");

    // Act
    HttpResponse<String> response = step("approver", id, "approve", body);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response)).isNotEmpty().allMatch(error -> error.startsWith(field + ": "));
    assertThat(kinds(events("auditor", id))).containsExactly("requested");
  }

  @Test
  void givenARequest_whenDenied_thenDeniedWithTheNote() {
    // Arrange
    long id = requested("auditor");

    // Act
    HttpResponse<String> response = step("approver", id, "deny", note(DENIAL));

    // Assert: decided and ended at once, never open
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode opening = JSON.readTree(response.body());
    assertThat(opening.path("state").asString()).isEqualTo("denied");
    assertThat(opening.path("decided_by").asString()).isEqualTo("approver@example.com");
    assertThat(opening.path("note").asString()).isEqualTo(DENIAL);
    assertThat(opening.path("ended_at").asString())
        .isEqualTo(opening.path("decided_at").asString());
    assertThat(opening.path("expires_at").isNull()).isTrue();
    List<JsonNode> events = events("auditor", id);
    assertThat(kinds(events)).containsExactly("denied", "requested");
    JsonNode denied = events.getFirst().path("event");
    assertThat(denied.propertyNames())
        .containsExactlyInAnyOrder("at", "event", "opening", "actor", "note");
    assertThat(denied.path("actor").asString()).isEqualTo("approver@example.com");
    assertThat(denied.path("note").asString()).isEqualTo(DENIAL);
  }

  // Two people: the person who holds both roles requests, and may then decide anyone's request
  // but this one.
  @Test
  void givenTheirOwnRequest_whenTheApproverApprovesOrDenies_then403() {
    // Arrange
    long id = requested("auditor-approver");

    // Act
    List<HttpResponse<String>> answers =
        List.of(
            step("auditor-approver", id, "approve", note(NOTE)),
            step("auditor-approver", id, "deny", note(DENIAL)));

    // Assert
    assertThat(answers).extracting(HttpResponse::statusCode).containsExactly(403, 403);
    assertThat(answers)
        .extracting(OpeningIntegrationTest::detail)
        .containsOnly("an approver never decides their own request");
    assertThat(opening("auditor-approver", id).path("state").asString()).isEqualTo("requested");
    assertThat(kinds(events("auditor-approver", id))).containsExactly("requested");
  }

  @Test
  void givenTwoApproversAtOnce_whenBothApprove_thenOneDecisionAndOneEvent() throws Exception {
    // Arrange: both tokens fetched first, so the two approvals leave together
    long id = requested("auditor");
    List<String> approvers = List.of("approver", "auditor-approver");
    approvers.forEach(approver -> opening(approver, id));
    CountDownLatch go = new CountDownLatch(1);
    List<HttpResponse<String>> answers = new ArrayList<>();

    // Act
    try (ExecutorService pool = Executors.newFixedThreadPool(approvers.size())) {
      List<Future<HttpResponse<String>>> pending =
          approvers.stream()
              .map(approver ->
                  pool.submit(() -> {
                    go.await();
                    return step(approver, id, "approve", note(NOTE));
                  }))
              .toList();
      go.countDown();
      for (Future<HttpResponse<String>> answer : pending) {
        answers.add(answer.get(30, TimeUnit.SECONDS));
      }
    }

    // Assert: the row's lock makes one decision; the other finds it taken
    assertThat(answers).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
    HttpResponse<String> refused =
        answers.stream().filter(answer -> answer.statusCode() == 409).findFirst().orElseThrow();
    assertThat(detail(refused)).isEqualTo("the opening is approved");
    assertThat(kinds(events("auditor", id))).containsExactly("approved", "requested");
    assertThat(opening("auditor", id).path("decided_by").asString())
        .isIn("approver@example.com", "auditor-approver@example.com");
  }

  // Ending

  @Test
  void givenARequest_whenTheRequesterWithdraws_thenWithdrawn() {
    // Arrange: auditor-approver holds the auditor's role too, and the request is not theirs
    long id = requested("auditor");

    // Act
    HttpResponse<String> byAnother = step("auditor-approver", id, "withdraw", "");
    HttpResponse<String> response = step("auditor", id, "withdraw", "");

    // Assert
    assertThat(byAnother.statusCode()).isEqualTo(403);
    assertThat(detail(byAnother)).isEqualTo("not your opening");
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode opening = JSON.readTree(response.body());
    assertThat(opening.path("state").asString()).isEqualTo("withdrawn");
    assertThat(Instant.parse(opening.path("ended_at").asString())).isNotNull();
    for (String undecided : List.of("decided_by", "decided_at", "note", "expires_at")) {
      assertThat(opening.path(undecided).isNull()).as(undecided).isTrue();
    }
    List<JsonNode> events = events("auditor", id);
    assertThat(kinds(events)).containsExactly("withdrawn", "requested");
    JsonNode withdrawn = events.getFirst().path("event");
    assertThat(withdrawn.propertyNames())
        .containsExactlyInAnyOrder("at", "event", "opening", "actor");
    assertThat(withdrawn.path("actor").asString()).isEqualTo("auditor@example.com");
  }

  @Test
  void givenAnApprovedOpening_whenTheRequesterCloses_thenClosed() {
    // Arrange
    long id = approved("auditor");

    // Act
    HttpResponse<String> byAnother = step("auditor-approver", id, "close", "");
    HttpResponse<String> response = step("auditor", id, "close", "");
    HttpResponse<String> again = step("auditor", id, "close", "");

    // Assert: ended early, its expiry kept as the decision gave it
    assertThat(byAnother.statusCode()).isEqualTo(403);
    assertThat(detail(byAnother)).isEqualTo("not your opening");
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode opening = JSON.readTree(response.body());
    assertThat(opening.path("state").asString()).isEqualTo("closed");
    Instant endedAt = Instant.parse(opening.path("ended_at").asString());
    assertThat(endedAt).isBefore(Instant.parse(opening.path("expires_at").asString()));
    assertThat(again.statusCode()).isEqualTo(409);
    assertThat(detail(again)).isEqualTo("the opening is closed");
    List<JsonNode> events = events("auditor", id);
    assertThat(kinds(events)).containsExactly("closed", "approved", "requested");
    JsonNode closed = events.getFirst().path("event");
    assertThat(closed.propertyNames()).containsExactlyInAnyOrder("at", "event", "opening", "actor");
    assertThat(closed.path("actor").asString()).isEqualTo("auditor@example.com");
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "approve a denied request,     denied,    approver, approve",
    "approve a withdrawn request,  withdrawn, approver, approve",
    "approve an approved request,  approved,  approver, approve",
    "withdraw an approved opening, approved,  auditor,  withdraw",
    "close a request,              requested, auditor,  close"
  })
  void givenAStateThatDoesNotAllowIt_whenStepped_then409(
      String description, String state, String caller, String step) {
    // Arrange
    long id = inState(state);
    List<String> before = kinds(events("auditor", id));

    // Act
    HttpResponse<String> response = step(caller, id, step, note(NOTE));

    // Assert: nothing moved, nothing recorded
    assertThat(response.statusCode()).as(response.body()).isEqualTo(409);
    assertThat(detail(response)).isEqualTo("the opening is " + state);
    assertThat(opening("auditor", id).path("state").asString()).isEqualTo(state);
    assertThat(kinds(events("auditor", id))).isEqualTo(before);
  }

  // Time

  @Test
  void givenNoDecisionForSevenDays_whenTheJobRuns_thenLapsedAndRecorded() {
    // Arrange
    long id = requested("auditor");

    // Act: the job an hour before the lapse, then at it
    clock.advance(LAPSE.minusHours(1));
    expiry.run();
    JsonNode beforeTheLapse = opening("approver", id);
    List<String> recordedBefore = kinds(events("approver", id));
    clock.advance(Duration.ofHours(1));
    expiry.run();
    JsonNode atTheLapse = opening("approver", id);
    List<JsonNode> recorded = events("approver", id);

    // Assert: the backend took the step, so no person is named
    assertThat(beforeTheLapse.path("state").asString()).isEqualTo("requested");
    assertThat(recordedBefore).containsExactly("requested");
    assertThat(atTheLapse.path("state").asString()).isEqualTo("lapsed");
    assertThat(Instant.parse(atTheLapse.path("ended_at").asString())).isNotNull();
    assertThat(kinds(recorded)).containsExactly("lapsed", "requested");
    JsonNode lapsed = recorded.getFirst().path("event");
    assertThat(lapsed.propertyNames()).containsExactlyInAnyOrder("at", "event", "opening", "actor");
    assertThat(lapsed.path("actor").isNull()).isTrue();
    assertThat(repository.find(id).orElseThrow().state()).isEqualTo(State.LAPSED);
  }

  // An approved opening serves nothing from its expires_at on, whatever the record says yet; the
  // first step taken on it records the expiry, and the job finds nothing left to record.
  @Test
  void givenAnApprovedOpening_whenEightHoursPass_thenExpiredBeforeAndAfterTheJob() {
    // Arrange
    long id = approved("auditor");

    // Act
    clock.advance(HOURS);
    JsonNode beforeTheJob = opening("auditor", id);
    List<String> recordedBefore = kinds(events("auditor", id));
    HttpResponse<String> close = step("auditor", id, "close", "");
    List<JsonNode> recordedByTheClose = events("auditor", id);
    expiry.run();
    List<JsonNode> recordedAfterTheJob = events("auditor", id);

    // Assert
    assertThat(beforeTheJob.path("state").asString()).isEqualTo("expired");
    assertThat(recordedBefore).containsExactly("approved", "requested");
    assertThat(close.statusCode()).as(close.body()).isEqualTo(409);
    assertThat(detail(close)).isEqualTo("the opening is expired");
    assertThat(kinds(recordedByTheClose)).containsExactly("expired", "approved", "requested");
    JsonNode expired = recordedByTheClose.getFirst().path("event");
    assertThat(expired.propertyNames())
        .containsExactlyInAnyOrder("at", "event", "opening", "actor");
    assertThat(expired.path("actor").isNull()).isTrue();
    Opening row = repository.find(id).orElseThrow();
    assertThat(row.state()).isEqualTo(State.EXPIRED);
    assertThat(row.endedAt()).isNotNull();
    assertThat(recordedAfterTheJob).isEqualTo(recordedByTheClose);
  }

  @Test
  void givenARequestPastItsLapse_whenApprovedOrWithdrawn_then409AndLapsedRecordedOnce() {
    // Arrange: seven days without a decision, the job not run since
    long id = requested("auditor");
    clock.advance(LAPSE);

    // Act
    HttpResponse<String> approve = step("approver", id, "approve", note(NOTE));
    List<JsonNode> recordedByTheApproval = events("auditor", id);
    HttpResponse<String> withdraw = step("auditor", id, "withdraw", "");

    // Assert: the first step records the lapse, the second finds it recorded
    assertThat(approve.statusCode()).as(approve.body()).isEqualTo(409);
    assertThat(detail(approve)).isEqualTo("the opening is lapsed");
    assertThat(kinds(recordedByTheApproval)).containsExactly("lapsed", "requested");
    assertThat(recordedByTheApproval.getFirst().path("event").path("actor").isNull()).isTrue();
    assertThat(withdraw.statusCode()).as(withdraw.body()).isEqualTo(409);
    assertThat(detail(withdraw)).isEqualTo("the opening is lapsed");
    assertThat(events("auditor", id)).isEqualTo(recordedByTheApproval);
    assertThat(repository.find(id).orElseThrow().state()).isEqualTo(State.LAPSED);
  }

  // The job never waits for a row a step or a read holds: it would stamp the end with an instant
  // read before the wait. The next run ends it.
  @Test
  void givenADueRowHeld_whenTheJobRuns_thenItIsLeftForTheNextRun() throws Exception {
    // Arrange: approved by the table alone to expire as it is approved, so no clock moves
    long id = requested("auditor");
    Instant at = repository.find(id).orElseThrow().requestedAt();
    repository.approve(id, null, null, at, "due at once", at);

    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      // Act: a run while a step holds the row, then one after
      transactions.execute(status -> {
        repository.lock(id);
        Future<?> run = pool.submit(expiry::run);
        // Assert: the run ends without waiting, and leaves the row as it is
        assertThatCode(() -> run.get(10, TimeUnit.SECONDS)).doesNotThrowAnyException();
        assertThat(kinds(events("auditor", id))).containsExactly("requested");
        return null;
      });
      expiry.run();
    }

    // Assert
    assertThat(repository.find(id).orElseThrow().state()).isEqualTo(State.EXPIRED);
    assertThat(kinds(events("auditor", id))).containsExactly("expired", "requested");
  }

  // After every test above: the record holds every step they took, and its chain still verifies.
  @Test
  @Order(Integer.MAX_VALUE)
  void givenEveryStep_whenTheRecordIsVerified_thenOk() {
    // Arrange: each step once more, so the record holds them when this test runs alone
    long closed = approved("auditor");
    assertThat(step("auditor", closed, "close", "").statusCode()).isEqualTo(200);
    long denied = requested("auditor");
    assertThat(step("approver", denied, "deny", note(DENIAL)).statusCode()).isEqualTo(200);
    long withdrawn = requested("auditor");
    assertThat(step("auditor", withdrawn, "withdraw", "").statusCode()).isEqualTo(200);
    long lapses = requested("auditor");
    long expires = approved("auditor");
    clock.advance(LAPSE);
    expiry.run();

    // Act
    JsonNode verification = backend.get("auditor", OPENINGS + "/verify");

    // Assert
    assertThat(verification.path("status").asString()).as(verification.toString()).isEqualTo("ok");
    assertThat(kinds(events("auditor", closed))).containsExactly("closed", "approved", "requested");
    assertThat(kinds(events("auditor", denied))).containsExactly("denied", "requested");
    assertThat(kinds(events("auditor", withdrawn))).containsExactly("withdrawn", "requested");
    assertThat(kinds(events("auditor", lapses))).containsExactly("lapsed", "requested");
    assertThat(kinds(events("auditor", expires)))
        .containsExactly("expired", "approved", "requested");
  }

  // The read's lock: Task 6 reads a person's lines under it, in the transaction that writes the
  // read's record, so an end committed meanwhile is seen and an end asked meanwhile waits.

  @Test
  void givenAnApprovedOpening_whenItsRequesterLocksItReadable_thenTheOpening() {
    // Arrange
    long id = approved("auditor");
    Opening row = repository.find(id).orElseThrow();

    // Act
    Opening locked =
        as(row.requesterSub(), () -> transactions.execute(status -> service.lockReadable(id)));

    // Assert
    assertThat(locked).isEqualTo(row);
  }

  @ParameterizedTest(name = "{0}: {1} {2}")
  @CsvSource({
    "an unknown opening,                           404, unknown opening",
    "another's opening,                            403, not your opening",
    "a request,                                    409, the opening is requested",
    "a closed opening,                             409, the opening is closed",
    "an opening past its expiry before the job,    409, the opening is expired"
  })
  void givenAnOpeningNotReadable_whenLockedReadable_thenRefused(
      String which, int status, String detail) {
    // Arrange
    long id =
        switch (which) {
          case "a request" -> requested("auditor");
          case "a closed opening" -> {
            long closed = approved("auditor");
            assertThat(step("auditor", closed, "close", "").statusCode()).isEqualTo(200);
            yield closed;
          }
          default -> approved("auditor");
        };
    String requester = repository.find(id).orElseThrow().requesterSub();
    long asked = which.startsWith("an unknown") ? id + 1_000_000 : id;
    String caller = which.startsWith("another's") ? "another-person" : requester;
    if (which.contains("expiry")) {
      clock.advance(HOURS);
    }

    // Act / Assert
    assertThatThrownBy(
            () -> as(caller, () -> transactions.execute(s -> service.lockReadable(asked))))
        .isInstanceOfSatisfying(
            AuditException.class,
            refused -> {
              assertThat(refused.getStatus().value()).isEqualTo(status);
              assertThat(refused.getMessage()).isEqualTo(detail);
            });
  }

  // Outside a transaction its lock would end with its own statement, before any read
  @Test
  void givenNoTransaction_whenLockedReadable_thenRefused() {
    // Arrange
    long id = approved("auditor");
    String requester = repository.find(id).orElseThrow().requesterSub();

    // Act / Assert
    assertThatThrownBy(() -> as(requester, () -> service.lockReadable(id)))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  @Test
  void givenTheReadableLockHeld_whenTheRequesterCloses_thenTheCloseWaitsForTheRead()
      throws Exception {
    // Arrange: the requester's token fetched first, so the close leaves at once
    long id = approved("auditor");
    String requester = repository.find(id).orElseThrow().requesterSub();
    opening("auditor", id);

    List<Instant> heldUntil = new ArrayList<>();

    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      // Act: the close sent while a read holds the row
      Future<HttpResponse<String>> close =
          as(
              requester,
              () ->
                  transactions.execute(status -> {
                    service.lockReadable(id);
                    Future<HttpResponse<String>> pending =
                        pool.submit(() -> step("auditor", id, "close", ""));
                    // Assert: it waits for the read
                    assertThatThrownBy(() -> pending.get(1, TimeUnit.SECONDS))
                        .isInstanceOf(TimeoutException.class);
                    heldUntil.add(clock.instant().truncatedTo(ChronoUnit.MICROS));
                    return pending;
                  }));

      // Assert: then takes its step once the read is done, stamped as of then
      HttpResponse<String> closed = close.get(30, TimeUnit.SECONDS);
      assertThat(closed.statusCode()).as(closed.body()).isEqualTo(200);
      assertThat(Instant.parse(JSON.readTree(closed.body()).path("ended_at").asString()))
          .isAfterOrEqualTo(heldUntil.getFirst());
    }
    assertThat(opening("auditor", id).path("state").asString()).isEqualTo("closed");
  }

  // A step judges the time once it holds the row: an opening that expired while the close waited
  // for a read is expired, not closed, and its expiry is recorded.
  @Test
  void givenAnOpeningThatExpiresWhileTheCloseWaits_whenTheReadEnds_then409AndExpiredRecorded()
      throws Exception {
    // Arrange: the requester's token fetched first, so the close leaves at once
    long id = approved("auditor");
    String requester = repository.find(id).orElseThrow().requesterSub();
    opening("auditor", id);

    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      // Act: the close waits for the read, during which the opening's hours run out
      Future<HttpResponse<String>> close =
          as(
              requester,
              () ->
                  transactions.execute(status -> {
                    service.lockReadable(id);
                    Future<HttpResponse<String>> pending =
                        pool.submit(() -> step("auditor", id, "close", ""));
                    assertThatThrownBy(() -> pending.get(1, TimeUnit.SECONDS))
                        .isInstanceOf(TimeoutException.class);
                    clock.advance(HOURS);
                    return pending;
                  }));
      HttpResponse<String> answer = close.get(30, TimeUnit.SECONDS);

      // Assert
      assertThat(answer.statusCode()).as(answer.body()).isEqualTo(409);
      assertThat(detail(answer)).isEqualTo("the opening is expired");
    }
    assertThat(kinds(events("auditor", id))).containsExactly("expired", "approved", "requested");
    assertThat(repository.find(id).orElseThrow().state()).isEqualTo(State.EXPIRED);
  }

  // The read's transaction is lost with its refusal: a caller that catches it and writes on
  // commits nothing, so no read is recorded for an opening that was not readable.
  @Test
  void givenARefusedRead_whenTheCallerCatchesItAndWritesOn_thenNothingCommits() {
    // Arrange: a request, which no read opens
    long id = requested("auditor");
    String requester = repository.find(id).orElseThrow().requesterSub();
    Map<String, Object> read = new HashMap<>();
    read.put("lines", 1);
    read.put("first_id", 1);
    read.put("last_id", 1);

    // Act / Assert
    assertThatThrownBy(() ->
            as(
                requester,
                () ->
                    transactions.execute(status -> {
                      try {
                        service.lockReadable(id);
                      } catch (AuditException refused) {
                        // a caller that goes on as if it had not been refused
                      }
                      return record.append(id, OpeningEvent.Kind.READ, "auditor@example.com", read);
                    })))
        .isInstanceOf(UnexpectedRollbackException.class);
    assertThat(kinds(events("auditor", id))).containsExactly("requested");
  }

  static Stream<Arguments> callsThatNeedTheSub() {
    Stream<Arguments> calls =
        Stream.of(
            arguments("a request", "ROLE_AISOLATE_AUDITOR", null, "POST", ""),
            arguments("approve", "ROLE_AISOLATE_AUDIT_APPROVER", "requested", "POST", "/approve"),
            arguments("deny", "ROLE_AISOLATE_AUDIT_APPROVER", "requested", "POST", "/deny"),
            arguments("withdraw", "ROLE_AISOLATE_AUDITOR", "requested", "POST", "/withdraw"),
            arguments("close", "ROLE_AISOLATE_AUDITOR", "approved", "POST", "/close"),
            arguments("the caller's list", "ROLE_AISOLATE_AUDITOR", null, "GET", "?view=mine"),
            arguments(
                "what waits for the caller",
                "ROLE_AISOLATE_AUDIT_APPROVER",
                null,
                "GET",
                "?view=waiting"));
    return calls.flatMap(call ->
        Stream.of("none", "blank")
            .map(sub -> {
              Object[] args = call.get();
              return arguments(args[0], sub, args[1], args[2], args[3], args[4]);
            }));
  }

  // An opening is its requester's by the token's sub, and an approver is told from the requester
  // by it: without one, a step would be taken in nobody's name, and a blank one would pass for
  // anyone's but the requester's. Refused as a role a token lacks, before anything is written.
  @ParameterizedTest(name = "{0}, sub {1}")
  @MethodSource("callsThatNeedTheSub")
  void givenATokenWithoutASub_whenACallNeedsIt_then403AndNothingWritten(
      String call, String sub, String role, String state, String method, String path)
      throws Exception {
    // Arrange: a step acts on an opening of the auditor's that allows it
    Long id = state == null ? null : inState(state);
    String uri = OPENINGS + (id == null ? "" : "/" + id) + path;
    String body =
        id == null ? form(KEY, "2026-10-16", "2026-10-16", "acme", null, REASON) : note(DENIAL);
    long rows = count("audit_openings");
    long events = count("audit_opening_events");

    // Act
    MockHttpServletRequestBuilder request = method.equals("GET") ? get(uri) : post(uri);
    MockHttpServletResponse response =
        mvc.perform(
                request
                    .with(withoutASub(sub, role))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andReturn()
            .getResponse();

    // Assert
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(403);
    assertThat(JSON.readTree(response.getContentAsString()).path("detail").asString())
        .isEqualTo("forbidden");
    assertThat(count("audit_openings")).isEqualTo(rows);
    assertThat(count("audit_opening_events")).isEqualTo(events);
    if (id != null) {
      assertThat(repository.find(id).orElseThrow().state().stored()).isEqualTo(state);
    }
  }

  /** An operators' token with the role, the e-mail and the name, and no sub, or a blank one. */
  private static RequestPostProcessor withoutASub(String sub, String role) {
    return jwt()
        .jwt(token -> {
          token.claim("email", "nosub@example.com").claim("preferred_username", "nosub");
          if (sub.equals("blank")) {
            token.subject(" ");
          } else {
            token.claims(claims -> claims.remove("sub"));
          }
        })
        .authorities(List.of(new SimpleGrantedAuthority(role)));
  }

  /** An install whose requests open without a second person: a context of its own. */
  @Nested
  @TestPropertySource(properties = "aisolate.audit.openings.approvals=1")
  class OneApproval {

    @LocalServerPort int onePort;

    @Test
    void givenOneApprovalSufficing_whenRequested_thenApprovedAtOnce() {
      // Arrange: the record's newest instant, which this context's clock must not go back from
      Backend one = new Backend(onePort);
      String form = form(KEY, "2026-10-16", "2026-10-16", "acme", null, REASON);
      Instant newest =
          db.sql("SELECT coalesce(max(at), to_timestamp(0)) FROM audit_opening_events")
              .query(OffsetDateTime.class)
              .single()
              .toInstant();

      // Act
      HttpResponse<String> response = one.send("auditor", "POST", OPENINGS, form);

      // Assert: open for the hours from the request, both events in its one transaction
      assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
      JsonNode opening = JSON.readTree(response.body());
      Instant requestedAt = Instant.parse(opening.path("requested_at").asString());
      assertThat(opening.path("state").asString()).isEqualTo("approved");
      assertThat(Instant.parse(opening.path("expires_at").asString()))
          .isEqualTo(requestedAt.plus(Duration.ofHours(8)));
      assertThat(opening.path("decided_by").isNull()).isTrue();
      assertThat(opening.path("note").asString()).isEqualTo(AT_ONCE);
      List<JsonNode> events =
          one.get("auditor", OPENINGS + "/events?opening=" + opening.path("id").asLong())
              .path("events")
              .valueStream()
              .toList();
      assertThat(events)
          .extracting(event -> event.path("event").path("event").asString())
          .containsExactly("approved", "requested");
      JsonNode approved = events.getFirst().path("event");
      assertThat(approved.propertyNames())
          .containsExactlyInAnyOrder("at", "event", "opening", "actor", "note");
      assertThat(approved.path("actor").isNull()).isTrue();
      assertThat(approved.path("note").asString()).isEqualTo(AT_ONCE);
      assertThat(events.getLast().path("event").path("actor").asString())
          .isEqualTo("auditor@example.com");
      assertThat(events)
          .allSatisfy(event ->
              assertThat(Instant.parse(event.path("at").asString())).isAfterOrEqualTo(newest));
    }
  }

  // Helpers

  /** A request's body; a null is sent as JSON null. */
  private static String form(
      String keyId, String from, String to, String space, String airlock, String reason) {
    ObjectNode form = JSON.createObjectNode();
    form.put("key_id", keyId);
    form.put("from", from);
    form.put("to", to);
    form.put("space", space);
    form.put("airlock", airlock);
    form.put("reason", reason);
    return JSON.writeValueAsString(form);
  }

  /** A request of the caller's on the 16th in acme, which the table took; its id. */
  private long requested(String caller) {
    HttpResponse<String> response =
        backend.send(
            caller, "POST", OPENINGS, form(KEY, "2026-10-16", "2026-10-16", "acme", null, REASON));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    return JSON.readTree(response.body()).path("id").asLong();
  }

  /** jasmine's request on the 16th in her space, which the table took; its id. */
  private long requestedInTheLab() {
    HttpResponse<String> response =
        backend.send(
            "jasmine", "POST", OPENINGS, form(KEY, "2026-10-16", "2026-10-16", LAB, null, REASON));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    return JSON.readTree(response.body()).path("id").asLong();
  }

  /** A line's readable fields for one of the person's lines in a test's own space. */
  private static Map<String, Object> inThe(
      String space, String airlock, String user, String client) {
    return Map.of("space", space, "airlock", airlock, "user", user, "client", client);
  }

  /** A request of the caller's, approved by the approver; its id. */
  private long approved(String caller) {
    long id = requested(caller);
    HttpResponse<String> response = step("approver", id, "approve", note(NOTE));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return id;
  }

  /** An opening of the auditor's in the state named, by the steps that lead there. */
  private long inState(String state) {
    long id = state.equals("approved") ? approved("auditor") : requested("auditor");
    String step =
        switch (state) {
          case "denied" -> "deny";
          case "withdrawn" -> "withdraw";
          default -> null;
        };
    if (step != null) {
      String caller = step.equals("deny") ? "approver" : "auditor";
      assertThat(step(caller, id, step, note(DENIAL)).statusCode()).isEqualTo(200);
    }
    return id;
  }

  /** A step on the opening: approve, deny, withdraw or close. */
  private HttpResponse<String> step(String caller, long id, String step, String body) {
    return backend.send(caller, "POST", OPENINGS + "/" + id + "/" + step, body);
  }

  /** A decision's body. */
  private static String note(String note) {
    ObjectNode body = JSON.createObjectNode();
    body.put("note", note);
    return JSON.writeValueAsString(body);
  }

  private JsonNode opening(String caller, long id) {
    return backend.get(caller, OPENINGS + "/" + id);
  }

  /** The events' kinds, newest first. */
  private static List<String> kinds(List<JsonNode> events) {
    return events.stream().map(event -> event.path("event").path("event").asString()).toList();
  }

  private static String detail(HttpResponse<String> response) {
    return JSON.readTree(response.body()).path("detail").asString();
  }

  private static List<String> errors(HttpResponse<String> response) {
    return JSON.readTree(response.body())
        .path("errors")
        .valueStream()
        .map(JsonNode::asString)
        .toList();
  }

  /** {@code work} as the token of {@code subject} would have it, with no other claim. */
  private static <T> T as(String subject, Supplier<T> work) {
    Jwt token = Jwt.withTokenValue("test").header("alg", "none").subject(subject).build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(token));
    try {
      return work.get();
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  /** Every opening the list gives for the query, page after page. */
  private List<JsonNode> listAll(String caller, String query) {
    List<JsonNode> all = new ArrayList<>();
    String cursor = null;
    do {
      JsonNode page =
          backend.get(
              caller,
              OPENINGS + "?limit=200&" + query + (cursor == null ? "" : "&cursor=" + cursor));
      page.path("openings").forEach(all::add);
      cursor = page.path("next_cursor").isString() ? page.path("next_cursor").asString() : null;
    } while (cursor != null);
    return all;
  }

  private static List<Long> ids(List<JsonNode> openings) {
    return openings.stream().map(opening -> opening.path("id").asLong()).toList();
  }

  private List<Long> rowIds(OpeningRepository.Filter filter) {
    return repository.list(filter, null, 10_000).stream().map(Opening::id).toList();
  }

  /** The opening's record, newest first. */
  private List<JsonNode> events(String caller, long id) {
    return backend
        .get(caller, OPENINGS + "/events?opening=" + id)
        .path("events")
        .valueStream()
        .toList();
  }

  private long count(String table) {
    return db.sql("SELECT count(*) FROM " + table).query(Long.class).single();
  }

  /** A pod's line, with the ingest token of the version it names. */
  private HttpResponse<String> ingest(String line) {
    JsonNode readable = JSON.readTree(line);
    String token =
        AuditIngestToken.of(
            BackendTestConfig.INGEST_KEY,
            readable.path("space").asString(),
            readable.path("airlock").asString(),
            readable.path("version").asString());
    URI uri =
        URI.create("http://localhost:" + auditIngestConnector.getLocalPort() + "/v1/audit/events");
    return Http.send(
        Http.bearer(HttpRequest.newBuilder(uri), token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(line))
            .build());
  }

  /** One context's backend as its callers reach it. */
  private static final class Backend {

    private final int port;
    // Concurrent: two callers of one test may send at once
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

    JsonNode get(String caller, String path) {
      HttpResponse<String> response = send(caller, "GET", path, "");
      assertThat(response.statusCode()).as(path + ": " + response.body()).isEqualTo(200);
      return JSON.readTree(response.body());
    }
  }
}
