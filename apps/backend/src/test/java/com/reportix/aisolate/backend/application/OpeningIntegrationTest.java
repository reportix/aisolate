package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.opening.Opening;
import com.reportix.aisolate.backend.domain.opening.Opening.State;
import com.reportix.aisolate.backend.domain.opening.OpeningRepository;
import com.reportix.aisolate.backend.support.BackendTestConfig;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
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
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Requesting an opening of a person's audit text, and reading the requests and their record: the
 * auditor alone requests; the auditor, the approver and the admin read; a developer and a person
 * with no role reach none of it. The lines are the shared vectors', ingested once with their
 * versions' ingest tokens, all sealed with the vectors' key.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=aisolate_openings")
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpeningIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String OPENINGS = "/v1/audit/openings";

  /** The vectors' person: every case is sealed with their key. */
  private static final String KEY = SealedLines.keyId();

  private static final String REASON = "A complaint of 2026-10-17 names this person's exchanges.";

  /** Decision 6: what the approved event says when nobody but the requester was asked. */
  private static final String AT_ONCE = "this install opens a request without a second person";

  private static final Duration LAPSE = Duration.ofDays(7);

  /** jasmine develops it: a developer is among the callers refused. */
  private static final String DEVELOPED =
      """
      {"id":"openings-lab","name":"Openings lab","developers":["jasmine@example.com"],
       "roles":["employee"]}
      """;

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;
  @Autowired OpeningRepository repository;

  /** This test's callers, each with a token fetched once a test: a token lives five minutes. */
  private Backend backend;

  @BeforeAll
  void theVectorsLinesAndASpaceJasmineDevelops() {
    // Decision 4 takes the newest line by id: no-trace-id, elena's, goes last (ruling 3)
    List<String> cases = new ArrayList<>(SealedLines.cases());
    cases.remove("no-trace-id");
    cases.add("no-trace-id");
    for (String id : cases) {
      // 201 each, a new line: the order of the ids is the order sent
      assertThat(ingest(SealedLines.sealed(id)).statusCode()).as(id).isEqualTo(201);
    }
    Backend setup = new Backend(port);
    assertThat(setup.send("andrew", "POST", "/v1/spaces", DEVELOPED).statusCode()).isEqualTo(201);
    assertThat(setup.send("jasmine", "GET", "/v1/spaces/openings-lab", "").statusCode())
        .isEqualTo(200);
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
  // nothing, a developer and a person with no role reach no opening: none of them requests.
  @ParameterizedTest
  @ValueSource(strings = {"approver", "andrew", "jasmine", "guest"})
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

  static Stream<Arguments> malformed() {
    String day = "2026-10-16";
    return Stream.of(
        arguments(
            named("a key id that is no key's", form("pk_1", day, day, "acme", null, REASON)),
            "key_id"),
        arguments(named("no key id", form(null, day, day, "acme", null, REASON)), "key_id"),
        arguments(
            named("from as no date", form(KEY, "16/10/2026", day, "acme", null, REASON)), "from"),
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
    // Arrange: one of the auditor's and one of the person who holds both roles
    long byAuditor = requested("auditor");
    long byBoth = requested("auditor-approver");

    // Act
    Map<String, List<Long>> all = new LinkedHashMap<>();
    for (String reader : List.of("auditor", "approver", "andrew")) {
      all.put(reader, ids(listAll(reader, "view=all")));
    }
    List<Integer> refused =
        Stream.of("jasmine", "guest")
            .map(caller -> backend.send(caller, "GET", OPENINGS, "").statusCode())
            .toList();
    List<JsonNode> mine = listAll("auditor", "view=mine");
    List<JsonNode> waitingForApprover = listAll("approver", "view=waiting");
    List<JsonNode> waitingForBoth = listAll("auditor-approver", "view=waiting");

    // Assert: what is waiting is never one's own request, which one may not decide
    assertThat(all.get("auditor")).contains(byAuditor, byBoth);
    assertThat(all.get("approver")).isEqualTo(all.get("auditor"));
    assertThat(all.get("andrew")).isEqualTo(all.get("auditor"));
    assertThat(refused).containsOnly(403);
    assertThat(ids(mine)).contains(byAuditor).doesNotContain(byBoth);
    assertThat(mine)
        .allSatisfy(opening -> {
          assertThat(opening.path("mine").asBoolean()).isTrue();
          assertThat(opening.path("requester").asString()).isEqualTo("auditor@example.com");
        });
    assertThat(ids(waitingForApprover)).contains(byAuditor, byBoth);
    assertThat(ids(waitingForBoth)).contains(byAuditor).doesNotContain(byBoth);
    assertThat(waitingForBoth)
        .allSatisfy(opening -> {
          assertThat(opening.path("state").asString()).isEqualTo("requested");
          assertThat(opening.path("mine").asBoolean()).isFalse();
        });
  }

  @Test
  void givenAStateAsked_whenListed_thenThoseInItAlone() {
    // Arrange
    long requested = requested("auditor");

    // Act
    List<JsonNode> inRequested = listAll("approver", "state=requested");
    List<JsonNode> inDenied = listAll("approver", "state=denied");

    // Assert
    assertThat(ids(inRequested)).contains(requested);
    assertThat(inRequested)
        .allSatisfy(opening -> assertThat(opening.path("state").asString()).isEqualTo("requested"));
    assertThat(ids(inDenied)).doesNotContain(requested);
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

  @ParameterizedTest(name = "{0}: {1}")
  @CsvSource({"auditor, 200", "approver, 200", "andrew, 200", "jasmine, 403", "guest, 403"})
  void givenAnOpening_whenReadByIdOrItsEvents_thenTheReadersSeeItAndOthersDoNot(
      String caller, int status) {
    // Arrange
    long id = requested("auditor");
    long unknown = id + 1_000_000;
    // The role first: a caller refused learns nothing of which ids exist
    int ofTheUnknown = status == 200 ? 404 : 403;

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
    assertThat(statuses).containsExactly(status, status, status, ofTheUnknown, ofTheUnknown);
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
    "/v1/audit/openings?cursor=next,          cursor",
    "/v1/audit/openings/events?opening=one,   opening",
    "/v1/audit/openings/events?before=next,   before"
  })
  void givenAQueryOutsideItsWords_whenRead_then400NamingIt(String path, String parameter) {
    // Arrange: a reader, so nothing but the query refuses

    // Act
    HttpResponse<String> response = backend.send("approver", "GET", path, "");

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .startsWith(parameter + ": ");
  }

  /** An install whose requests open without a second person: a context of its own. */
  @Nested
  @TestPropertySource(properties = "aisolate.audit.openings.approvals=1")
  class OneApproval {

    @LocalServerPort int onePort;

    @Test
    void givenOneApprovalSufficing_whenRequested_thenApprovedAtOnce() {
      // Arrange
      Backend one = new Backend(onePort);
      String form = form(KEY, "2026-10-16", "2026-10-16", "acme", null, REASON);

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
    private final Map<String, String> tokens = new HashMap<>();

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
