package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import com.reportix.aisolate.backend.domain.builder.BuildFormDTO;
import com.reportix.aisolate.backend.domain.lending.LendingDTO;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.Affected;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.Borrowing;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.BorrowingVersion;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.DayCount;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.Move;
import com.reportix.aisolate.backend.domain.lending.LendingEvent;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Borrower;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Model;
import com.reportix.aisolate.backend.domain.lending.LendingEvents.Event;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.BuildLab;
import com.reportix.aisolate.identity.testing.Tokens;
import com.reportix.aisolate.plugins.testing.PluginJars;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The two lending endpoints (section 7.4 of the lending design): who reads an airlock's lending and
 * its record, and what leaves the backend. jasmine develops loan-hr, where the lending airlocks
 * live, and loan-plan, where the borrowing airlocks live; guest builds in both and develops
 * neither; loan-other has no developer and no builder; andrew is the admin. Each test lends from an
 * airlock of its own, so its answers hold its own rows alone.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class)
@ContextConfiguration(initializers = BackendTestConfig.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LendingIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final TypeReference<List<LendingEvent>> EVENTS = new TypeReference<>() {};

  /** Where the lending airlocks live. */
  private static final String LENDERS = "loan-hr";

  /** Where the borrowing airlocks live. */
  private static final String BORROWERS = "loan-plan";

  /** A space none of this class's people works in. */
  private static final String OTHER = "loan-other";

  private static final String JASMINE = "jasmine@example.com";
  private static final String ERIC = "eric@example.com";
  private static final String IVY = "ivy@example.com";

  private static final List<String> READ = List.of("read_records");
  private static final List<String> PAYSLIPS = List.of("export_payslips");
  private static final List<String> BOTH = List.of("read_records", "export_payslips");

  /** loan-plan's granite, as its form defines it. */
  private static final Model GRANITE = new Model("granite", "ollama", "granite4.1:8b");

  /** A space with jasmine its developer, guest its builder, two models and the tools' source. */
  private static final String SPACE =
      """
      {"id":"%1$s","name":"%1$s","developers":["jasmine@example.com"],
       "builders":["guest@example.com"],
       "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"},
               {"id":"gemma","provider":"ollama","url":"http://ollama:11434","model":"gemma3:4b"}],
      """;

  /** A lending airlock as its form is sent back: BuildLab's airlock, with the lending given. */
  private static final String LENDER =
      """
      {"id":"%s","name":"HR assistant","callers":["*"],
       "llms":[{"id":"qwen","provider":"ollama","url":"http://ollama:11434","model":"qwen3.6:27b-q4_K_M"},
               {"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:3b"}],
       "lending":%s}
      """;

  /** A borrowing airlock with no model of its own: its versions answer with its space's. */
  private static final String BORROWER =
      """
      {"id":"%s","name":"Workforce cost","callers":["*"]}
      """;

  /** A version of an airlock deployed with the code it is sent with, listing those tools. */
  private static final String VERSION =
      """
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: %1$s-%2$s}
      spec:
        airlock: %1$s
        version: %2$s
        description: Answers HR questions.
        llm: granite
        prompt: You are the HR assistant.
        tools: [%3$s]
      """;

  /** The HR plugin's read_records asking for a department, and the payroll tool as before. */
  private static final byte[] DEPARTMENT_CODE =
      PluginJars.buildPluginJar(
          new PluginJars.Plugin(
              "com.example.hr.DepartmentTools",
              """
              package com.example.hr;

              import com.reportix.aisolate.sdk.*;
              import java.util.List;
              import java.util.Map;

              public class DepartmentTools implements ToolPlugin {
                public String name() {
                  return "hr-tools";
                }

                public String dataSource() {
                  return "acme_hr";
                }

                public List<Entity> entities() {
                  return List.of();
                }

                public List<Tool> tools() {
                  return List.of(
                      new Tool("read_records", "Reads one department's rows.",
                          Map.of("type", "object",
                              "properties", Map.of("department", Map.of("type", "string")),
                              "required", List.of("department")),
                          null),
                      new Tool("export_payslips", "Exports the user's payslips.", Map.of(), null));
                }
              }
              """));

  private static final Map<String, String> TOKENS = new ConcurrentHashMap<>();

  @LocalServerPort int port;
  @Autowired JdbcClient db;

  private final BuildLab lab = new BuildLab(() -> port, () -> db);
  private final String jasmine = lab.jasmine;
  private final String guest = lab.guest;
  private final String auditor = lab.auditor;
  private final String andrew = lab.andrew;

  /** The lending airlock every caller of the matrix reads in loan-hr, and one in loan-other. */
  private String readable;

  private String otherSpaces;

  @BeforeAll
  void theSpacesAndTheMatrixAirlocks() {
    for (String space : List.of(LENDERS, BORROWERS)) {
      if (lab.get(andrew, "/v1/spaces/" + space).statusCode() == 404) {
        lab.created(andrew, "/v1/spaces", SPACE.formatted(space) + lab.dataSource(space) + "}");
      }
    }
    if (lab.get(andrew, "/v1/spaces/" + OTHER).statusCode() == 404) {
      lab.created(andrew, "/v1/spaces", "{\"id\":\"%1$s\",\"name\":\"%1$s\"}".formatted(OTHER));
    }
    readable = lender();
    lent(readable, lending("v1", entry(BORROWERS, "workforce-cost", READ)));
    otherSpaces = BuildLab.unique();
    lab.created(
        andrew, "/v1/spaces/" + OTHER + "/airlocks", BORROWER.formatted(otherSpaces).strip());
  }

  // Who reads: the guarantee

  @ParameterizedTest(name = "{0} reads {2} in {1}: {3}")
  @CsvSource({
    // The admin, the auditor and a developer of the space
    "andrew,   loan-hr,    lending,        200",
    "auditor,  loan-hr,    lending,        200",
    "jasmine,  loan-hr,    lending,        200",
    // A developer of another space, a builder of the space alone, a person with no role there,
    // and a role of its own that reads no lending
    "jasmine,  loan-other, lending,        403",
    "guest,    loan-hr,    lending,        403",
    "guest,    loan-other, lending,        403",
    "approver, loan-hr,    lending,        403",
    // The same callers, the record
    "andrew,   loan-hr,    lending/events, 200",
    "auditor,  loan-hr,    lending/events, 200",
    "jasmine,  loan-hr,    lending/events, 200",
    "jasmine,  loan-other, lending/events, 403",
    "guest,    loan-hr,    lending/events, 403",
    "guest,    loan-other, lending/events, 403",
    "approver, loan-hr,    lending/events, 403"
  })
  void givenEachCaller_whenTheLendingIsRead_thenAdmittedOrRefused(
      String caller, String space, String path, int status) {
    // Arrange: an airlock that exists in the space read, so a refusal is never an unknown one's
    String airlock = space.equals(LENDERS) ? readable : otherSpaces;
    String bearer = TOKENS.computeIfAbsent(caller, user -> Tokens.forOperator(user, "password"));

    // Act
    HttpResponse<String> read =
        lab.get(bearer, "/v1/spaces/" + space + "/airlocks/" + airlock + "/" + path);

    // Assert: a refusal is the one the airlock's own page gives the same caller
    assertThat(read.statusCode()).as(read.body()).isEqualTo(status);
    if (status != 200) {
      HttpResponse<String> airlockPage =
          lab.get(bearer, "/v1/spaces/" + space + "/airlocks/" + airlock);
      assertThat(read.statusCode()).isEqualTo(airlockPage.statusCode());
      assertThat(withoutInstance(read)).isEqualTo(withoutInstance(airlockPage));
      assertThat(BuildLab.detail(read))
          .isEqualTo(
              "You are not a developer of space "
                  + space
                  + ": ask its admin to add you as Developer.");
    }
  }

  // What the lending answers

  @Test
  void givenALendingWithTwoBorrowers_whenRead_thenEachWithItsToolsVersionsAndModels() {
    // Arrange: wc's v1 borrows read_records and answers with loan-plan's granite, its v2 borrows
    // nothing; the second entry names an airlock of loan-hr as if it were loan-plan's
    String lender = lender();
    String wc = borrower(BORROWERS);
    String elsewhere = borrower(LENDERS);
    lent(lender, lending("v1", entry(BORROWERS, wc, READ), entry(BORROWERS, elsewhere, PAYSLIPS)));
    borrowing(BORROWERS, wc, "v1", "granite", lender + "/read_records");
    borrowing(BORROWERS, wc, "v2", "gemma");

    // Act
    LendingDTO read = lendingOf(jasmine, lender);

    // Assert
    assertThat(read.lending())
        .isEqualTo(
            new LendingFormDTO(
                "v1",
                List.of(
                    new LendingFormDTO.Borrower(BORROWERS, wc, READ),
                    new LendingFormDTO.Borrower(BORROWERS, elsewhere, PAYSLIPS))));
    assertThat(read.borrowers())
        .containsExactly(
            new Borrowing(
                BORROWERS, wc, READ, true, List.of(new BorrowingVersion("v1", List.of(GRANITE)))),
            new Borrowing(BORROWERS, elsewhere, PAYSLIPS, false, List.of()));
  }

  // Ruling R11: a published built version is never stopped by its builder, who stops a draft or a
  // request alone, and a restart makes a draft. This test takes the other path Decision 3 allows:
  // the block names a built version while it is stopped.
  @Test
  void givenALendingVersionStopped_whenRead_thenEveryBorrowerLendsFalse() {
    // Arrange: wc borrowed read_records from v1; guest built s1 from v1 and stopped it, and the
    // block moved to s1, naming budget too
    String lender = lender();
    String wc = borrower(BORROWERS);
    String budget = borrower(BORROWERS);
    lent(lender, lending("v1", entry(BORROWERS, wc, READ)));
    borrowing(BORROWERS, wc, "v1", "granite", lender + "/read_records");
    built(lender, "s1", READ);
    ok(lab.step(guest, LENDERS, lender, "s1", "stop", null));
    lent(lender, lending("s1", entry(BORROWERS, wc, READ), entry(BORROWERS, budget, READ)));

    // Act
    LendingDTO read = lendingOf(jasmine, lender);

    // Assert
    assertThat(read.borrowers())
        .containsExactly(
            new Borrowing(BORROWERS, wc, READ, false, List.of()),
            new Borrowing(BORROWERS, budget, READ, false, List.of()));
  }

  @Test
  void givenLentCallsOnTwoDays_whenRead_thenCallsAndPeoplePerBorrowerPerDay() {
    // Arrange: workforce-cost's calls on two days, by eric and ivy; budget's by a machine client,
    // which names no person; and three lines that are no lent call of the last 30 days: a
    // refusal, a call through the airlock's own door and a call 31 days old
    String lender = lender();
    Instant now = Instant.now();
    Instant yesterday = now.minus(1, ChronoUnit.DAYS);
    Borrower wc = new Borrower(BORROWERS, "workforce-cost");
    Borrower budget = new Borrower(BORROWERS, "budget");
    line(lender, "tool_call", now, ERIC, wc);
    line(lender, "tool_call", now, ERIC, wc);
    line(lender, "tool_call", now, IVY, wc);
    line(lender, "tool_call", yesterday, ERIC, wc);
    line(lender, "tool_call", now, null, budget);
    line(lender, "refusal", now, ERIC, wc);
    line(lender, "tool_call", now, ERIC, null);
    line(lender, "tool_call", now.minus(31, ChronoUnit.DAYS), ERIC, wc);

    // Act
    HttpResponse<String> response = lab.get(jasmine, lendingPath(LENDERS, lender));

    // Assert: numbers, and no person's e-mail
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
    assertThat(JSON.readValue(response.body(), LendingDTO.class).calls())
        .containsExactly(
            new DayCount(BORROWERS, "budget", today, 1, 0),
            new DayCount(BORROWERS, "workforce-cost", today.minusDays(1), 1, 1),
            new DayCount(BORROWERS, "workforce-cost", today, 3, 2));
    assertThat(response.body()).doesNotContain(ERIC).doesNotContain(IVY);
  }

  @Test
  void
      givenAVersionLackingALentToolAndOneWithAnotherSchema_whenRead_thenMovesNameThemAndWhoBorrows() {
    // Arrange: v1 lends read_records to wc and budget, and export_payslips to budget; v2 lists no
    // export_payslips; v3's read_records asks for a department; v4 has v3's code as stored before
    // a deploy read input schemas, so nothing is known to differ; d1, guest's draft of v1, and v1
    // itself are no versions to move to
    String lender = lender();
    String wc = borrower(BORROWERS);
    String budget = borrower(BORROWERS);
    lent(lender, lending("v1", entry(BORROWERS, wc, READ), entry(BORROWERS, budget, BOTH)));
    ok(
        lab.deploy(
            LENDERS,
            BuildLab.CODE_WITHOUT_PAYSLIPS,
            VERSION.formatted(lender, "v2", "read_records"),
            jasmine));
    ok(
        lab.deploy(
            LENDERS,
            DEPARTMENT_CODE,
            VERSION.formatted(lender, "v3", "read_records, export_payslips"),
            jasmine));
    ok(
        lab.deploy(
            LENDERS,
            DEPARTMENT_CODE,
            VERSION.formatted(lender, "v4", "read_records, export_payslips"),
            jasmine));
    db.sql(
            "UPDATE airlock_versions SET jar_tools = (SELECT jsonb_agg(t - 'input_schema') FROM"
                + " jsonb_array_elements(jar_tools) t) WHERE airlock_id = ? AND version = 'v4'")
        .param(lender)
        .update();
    built(lender, "d1", READ);

    // Act
    LendingDTO read = lendingOf(jasmine, lender);

    // Assert
    Borrower budgets = new Borrower(BORROWERS, budget);
    assertThat(read.moves())
        .containsExactly(
            new Move("v2", List.of(new Affected("export_payslips", List.of(budgets))), List.of()),
            new Move(
                "v3",
                List.of(),
                List.of(
                    new Affected("read_records", List.of(new Borrower(BORROWERS, wc), budgets)))),
            new Move("v4", List.of(), List.of()));
  }

  // The record

  @Test
  void givenNewRows_whenADeveloperReadsTheRecord_thenUnseenOnceThenSeen() {
    // Arrange: two rows jasmine has not been shown
    String lender = lender();
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", READ)));
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", BOTH)));

    // Act: she reads the record twice; two more rows come, and she reads the page before the
    // newest of them, then the newest page
    List<LendingEvent> first = events(jasmine, lender, null);
    List<LendingEvent> again = events(jasmine, lender, null);
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", READ)));
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", BOTH)));
    long newest = events(andrew, lender, null).getFirst().id();
    List<LendingEvent> older = events(jasmine, lender, newest);
    List<LendingEvent> latest = events(jasmine, lender, null);

    // Assert: a page older than the newest marks nothing, so the row it showed is new still
    assertThat(first).extracting(LendingEvent::unseen).containsExactly(true, true);
    assertThat(again).extracting(LendingEvent::unseen).containsExactly(false, false);
    assertThat(older).extracting(LendingEvent::unseen).containsExactly(true, false, false);
    assertThat(latest).extracting(LendingEvent::unseen).containsExactly(true, true, false, false);
    assertThat(seen(lender)).containsExactly(tuple(JASMINE, newest));
  }

  @Test
  void givenTheAuditor_whenReadingTheRecord_thenUnseenNullAndNothingMarked() {
    // Arrange
    String lender = lender();
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", READ)));

    // Act
    List<LendingEvent> read = events(auditor, lender, null);

    // Assert: jasmine is shown the row as new still
    assertThat(read).extracting(LendingEvent::unseen).containsExactly((Boolean) null);
    assertThat(seen(lender)).isEmpty();
    assertThat(events(jasmine, lender, null))
        .extracting(LendingEvent::unseen)
        .containsExactly(true);
  }

  @Test
  void givenAGoneAirlock_whenTheAdminReadsItsRecord_thenItsRows() {
    // Arrange: deleted by SQL, its versions with it: no endpoint deletes one airlock, and the
    // reset takes every space, which the other classes of this database share
    String lender = lender();
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", READ)));
    db.sql("DELETE FROM airlocks WHERE id = ?").param(lender).update();

    // Act
    HttpResponse<String> record = lab.get(andrew, lendingPath(LENDERS, lender) + "/events");

    // Assert: the record outlives the airlock; the lending answer needs it
    assertThat(record.statusCode()).as(record.body()).isEqualTo(200);
    assertThat(JSON.readValue(record.body(), EVENTS))
        .extracting(LendingEvent::event, LendingEvent::unseen)
        .containsExactly(tuple(Event.LENT, null));
    assertThat(lab.get(andrew, lendingPath(LENDERS, lender)).statusCode()).isEqualTo(404);
  }

  /** An airlock of its own in loan-hr, its v1 deployed listing read_records and export_payslips. */
  private String lender() {
    return lab.deployedAirlock(LENDERS, jasmine);
  }

  /** A borrowing airlock of its own in the space, with no version. */
  private String borrower(String space) {
    String id = "wc-" + UUID.randomUUID().toString().substring(0, 8);
    lab.created(jasmine, "/v1/spaces/" + space + "/airlocks", BORROWER.formatted(id));
    return id;
  }

  /**
   * guest's draft of a lending airlock, built from its v1 with those tools; jasmine opens v1 first,
   * which leaves a version already opened as it is.
   */
  private void built(String airlock, String version, List<String> tools) {
    assertThat(lab.setOpened(jasmine, LENDERS, airlock, "v1", true).statusCode()).isEqualTo(200);
    HttpResponse<String> built =
        lab.build(
            guest,
            LENDERS,
            new BuildFormDTO(
                airlock,
                "v1",
                version,
                "Built.",
                "qwen",
                "You answer from the tools.",
                tools,
                List.of(ERIC)));
    assertThat(built.statusCode()).as(built.body()).isEqualTo(201);
  }

  /** A chat version of the borrowing airlock saved in the AIsolate UI, listing those tools. */
  private void borrowing(
      String space, String airlock, String version, String llm, String... tools) {
    String form =
        "{\"version\":\""
            + version
            + "\",\"llm\":\""
            + llm
            + "\",\"tools\":"
            + JSON.writeValueAsString(Arrays.asList(tools))
            + "}";
    HttpResponse<String> saved =
        lab.post(jasmine, "/v1/spaces/" + space + "/airlocks/" + airlock + "/versions", form);
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);
  }

  /** jasmine's save of the lending airlock's form with that lending, which must go through. */
  private void lent(String lender, String lending) {
    ok(
        lab.put(
            jasmine,
            "/v1/spaces/" + LENDERS + "/airlocks/" + lender,
            LENDER.formatted(lender, lending)));
  }

  /**
   * One line of the lending airlock's trail, as the ingest would store it, received and dated then:
   * written here, since the ingest takes every line as received now.
   *
   * @param user its person, null for a machine client's
   * @param borrower the borrowing airlock it names, null for a call through the airlock's own door
   */
  private void line(String airlock, String event, Instant at, String user, Borrower borrower) {
    db.sql("SELECT audit_events_partition(CAST(? AS date))")
        .param(at.atZone(ZoneOffset.UTC).toLocalDate())
        .query()
        .listOfRows();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("ts", at.toString());
    body.put("event", event);
    body.put("space", LENDERS);
    body.put("airlock", airlock);
    body.put("version", "v1");
    body.put("user", user);
    if (borrower != null) {
      body.put(
          "borrower",
          Map.of("space", borrower.space(), "airlock", borrower.airlock(), "version", "v1"));
    }
    boolean refused = event.equals("refusal");
    db.sql(
            "INSERT INTO audit_events (received_at, ts, space, airlock, version, event,"
                + " user_email, client, outcome, reason, text_mode, body, digest, prev_hash, hash)"
                + " VALUES (?, ?, ?, ?, 'v1', ?, ?, ?, ?, ?, 'clear', ?, ?, '', '')")
        .params(
            Timestamp.from(at),
            Timestamp.from(at),
            LENDERS,
            airlock,
            event,
            user,
            user == null ? "reporting" : "workforce-chat",
            refused ? "refused" : "answered",
            refused ? "not_lent" : null,
            JSON.writeValueAsString(body),
            UUID.randomUUID().toString())
        .update();
  }

  /** The lending as the caller is answered, who must be admitted. */
  private LendingDTO lendingOf(String bearer, String lender) {
    HttpResponse<String> response = lab.get(bearer, lendingPath(LENDERS, lender));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readValue(response.body(), LendingDTO.class);
  }

  /** A page of the lending airlock's record as the caller is answered, who must be admitted. */
  private List<LendingEvent> events(String bearer, String lender, Long before) {
    HttpResponse<String> response =
        lab.get(
            bearer,
            lendingPath(LENDERS, lender) + "/events" + (before == null ? "" : "?before=" + before));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readValue(response.body(), EVENTS);
  }

  /** Who has been shown the lending airlock's record, and its newest row they were shown. */
  private List<Tuple> seen(String lender) {
    return db.sql("SELECT email, seen FROM lending_seen WHERE space = ? AND airlock = ?")
        .params(LENDERS, lender)
        .query((rs, n) -> tuple(rs.getString("email"), rs.getLong("seen")))
        .list();
  }

  /** The body of a refusal without its {@code instance}, the path it answered. */
  private static ObjectNode withoutInstance(HttpResponse<String> response) {
    ObjectNode body = (ObjectNode) JSON.readTree(response.body());
    body.remove("instance");
    return body;
  }

  private static String lendingPath(String space, String lender) {
    return "/v1/spaces/" + space + "/airlocks/" + lender + "/lending";
  }

  private static String lending(String version, String... entries) {
    return "{\"version\":\"" + version + "\",\"to\":[" + String.join(",", entries) + "]}";
  }

  private static String entry(String space, String airlock, List<String> tools) {
    return "{\"space\":\""
        + space
        + "\",\"airlock\":\""
        + airlock
        + "\",\"tools\":"
        + JSON.writeValueAsString(tools)
        + "}";
  }

  private static void ok(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
  }
}
