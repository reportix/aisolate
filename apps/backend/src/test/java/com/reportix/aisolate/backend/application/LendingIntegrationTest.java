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
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Connector;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The two lending endpoints (section 7.4 of the lending design): who reads an airlock's lending and
 * its record, and what leaves the backend. jasmine develops loan-hr, where the lending airlocks
 * live, and loan-plan, where the borrowing airlocks live; auditor-approver, who holds the auditor's
 * role, develops loan-team, a second borrowing space, alone, and lends from it in one test of the
 * record; guest builds in all three and develops none; loan-other has no developer and no builder;
 * andrew is the admin. Each test lends from an airlock of its own, so its answers hold its own rows
 * alone.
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

  /** A borrowing space whose developer works in no other space of this class. */
  private static final String TEAM = "loan-team";

  /** A space none of this class's people works in. */
  private static final String OTHER = "loan-other";

  /** loan-team's developer, a person of the borrowing side the lending team is never told of. */
  private static final String TEAM_DEVELOPER = "auditor-approver@example.com";

  private static final String JASMINE = "jasmine@example.com";
  private static final String ERIC = "eric@example.com";
  private static final String IVY = "ivy@example.com";

  private static final List<String> READ = List.of("read_records");
  private static final List<String> PAYSLIPS = List.of("export_payslips");
  private static final List<String> BOTH = List.of("read_records", "export_payslips");

  /** loan-plan's granite, as its form defines it. */
  private static final Model GRANITE = new Model("granite", "ollama", "granite4.1:8b");

  /** A space with that developer, guest its builder, two models and the tools' source. */
  private static final String SPACE =
      """
      {"id":"%1$s","name":"%1$s","developers":["%2$s"],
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

  /**
   * A lending airlock defining the tool server archive, its form as the AIsolate UI sends it back:
   * with the Secret name it read, one AIsolate would give it, which a backend without a cluster
   * keeps.
   */
  private static final String ARCHIVE =
      """
      {"id":"%1$s","name":"Minutes","callers":["*"],
       "tool_servers":[{"id":"archive","url":"https://archive.internal.example/mcp",
                        "audience":"archive-api","secret_ref":"loan-hr-%1$s-ts-archive-abc123"}],
       "lending":%2$s}
      """;

  /** An archive airlock's v1: a connector offering two of its tool server's tools. */
  private static final String MINUTES =
      """
      {"version":"v1","description":"The council's minutes.",
       "connector":{"tool_server":"archive"},"tools":["search_minutes","read_minute"]}
      """;

  private static final List<String> SEARCH = List.of("search_minutes");

  /** A lending airlock as LENDER is, which also defines ARCHIVE's tool server archive. */
  private static final String LENDER_WITH_ARCHIVE =
      """
      {"id":"%1$s","name":"HR assistant","callers":["*"],
       "llms":[{"id":"qwen","provider":"ollama","url":"http://ollama:11434","model":"qwen3.6:27b-q4_K_M"},
               {"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:3b"}],
       "tool_servers":[{"id":"archive","url":"https://archive.internal.example/mcp",
                        "audience":"archive-api","secret_ref":"loan-hr-%1$s-ts-archive-abc123"}],
       "lending":%2$s}
      """;

  /** A connector c1 offering its tool server's read_records, a name its airlock's v1 lists too. */
  private static final String RECORDS_CONNECTOR =
      """
      {"version":"c1","description":"The archived records.",
       "connector":{"tool_server":"archive"},"tools":["read_records"]}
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
    Map<String, String> developers =
        Map.of(LENDERS, JASMINE, BORROWERS, JASMINE, TEAM, TEAM_DEVELOPER);
    developers.forEach((space, developer) -> {
      if (lab.get(andrew, "/v1/spaces/" + space).statusCode() == 404) {
        lab.created(
            andrew, "/v1/spaces", SPACE.formatted(space, developer) + lab.dataSource(space) + "}");
      }
    });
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
    // A developer of a space that no longer exists, as of one that never did: no list names them
    "jasmine,  loan-gone,  lending,        403",
    // The same callers, the record
    "andrew,   loan-hr,    lending/events, 200",
    "auditor,  loan-hr,    lending/events, 200",
    "jasmine,  loan-hr,    lending/events, 200",
    "jasmine,  loan-other, lending/events, 403",
    "guest,    loan-hr,    lending/events, 403",
    "guest,    loan-other, lending/events, 403",
    "approver, loan-hr,    lending/events, 403",
    "jasmine,  loan-gone,  lending/events, 403"
  })
  void givenEachCaller_whenTheLendingIsRead_thenAdmittedOrRefused(
      String caller, String space, String path, int status) {
    // Arrange: an airlock that exists, in the space read but for the space that is gone, so a
    // refusal is never an unknown airlock's
    String airlock = space.equals(LENDERS) ? readable : otherSpaces;
    String bearer = token(caller);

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
                BORROWERS,
                wc,
                READ,
                true,
                List.of(new BorrowingVersion("v1", List.of(GRANITE), List.of()))),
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
    // Arrange: workforce-cost's calls on two days, by eric and ivy, one of them received a minute
    // before midnight and dated by a pod whose clock leads by two; budget's by a machine client,
    // which names no person; and lines that are no lent call of the 30 whole days ending today: a
    // refusal, a call through the airlock's own door, a call received 31 days ago, and two
    // received now that a pod dated on the part of a day 30 days back and tomorrow
    String lender = lender();
    Instant now = Instant.now();
    Instant yesterday = now.minus(1, ChronoUnit.DAYS);
    Instant midnight = now.truncatedTo(ChronoUnit.DAYS);
    Borrower wc = new Borrower(BORROWERS, "workforce-cost");
    Borrower budget = new Borrower(BORROWERS, "budget");
    line(lender, "tool_call", now, now, ERIC, wc);
    line(lender, "tool_call", now, now, ERIC, wc);
    line(lender, "tool_call", now, now, IVY, wc);
    line(lender, "tool_call", midnight.minusSeconds(60), midnight.plusSeconds(60), ERIC, wc);
    line(lender, "tool_call", yesterday, yesterday, ERIC, wc);
    line(lender, "tool_call", now, now, null, budget);
    line(lender, "refusal", now, now, ERIC, wc);
    line(lender, "tool_call", now, now, ERIC, null);
    Instant monthAgo = now.minus(31, ChronoUnit.DAYS);
    line(lender, "tool_call", monthAgo, monthAgo, ERIC, wc);
    line(lender, "tool_call", now, now.minus(30, ChronoUnit.DAYS), ERIC, wc);
    line(lender, "tool_call", now, now.plus(1, ChronoUnit.DAYS), ERIC, wc);

    // Act
    HttpResponse<String> response = lab.get(jasmine, lendingPath(LENDERS, lender));

    // Assert: numbers, and no person's e-mail; the line its pod dated ahead counts on the day it
    // was dated, once that day has come, and is not lost for having been received the day before
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
    assertThat(JSON.readValue(response.body(), LendingDTO.class).calls())
        .containsExactly(
            new DayCount(BORROWERS, "budget", today, 1, 0),
            new DayCount(BORROWERS, "workforce-cost", today.minusDays(1), 1, 1),
            new DayCount(BORROWERS, "workforce-cost", today, 4, 2));
    assertThat(response.body()).doesNotContain(ERIC).doesNotContain(IVY);
  }

  @Test
  void
      givenAVersionLackingALentToolAndOneWithAnotherSchema_whenRead_thenMovesNameThemAndWhoBorrows() {
    // Arrange: v1 lends read_records to wc and budget, and export_payslips to budget; its third
    // entry names an airlock loan-plan does not hold, which lends nothing and is named by no move.
    // s1, guest's stopped version, runs nothing; v2 lists no export_payslips; v3's read_records
    // asks for a department; v4 has v3's code as stored before a deploy read input schemas, so
    // nothing is known to differ. d1, guest's draft of v1, g1, a gateway, and v1 itself are no
    // versions to move to
    String lender = lender();
    String wc = borrower(BORROWERS);
    String budget = borrower(BORROWERS);
    String gone = "gone-" + UUID.randomUUID().toString().substring(0, 8);
    lent(
        lender,
        lending(
            "v1",
            entry(BORROWERS, wc, READ),
            entry(BORROWERS, budget, BOTH),
            entry(BORROWERS, gone, BOTH)));
    built(lender, "s1", READ);
    ok(lab.step(guest, LENDERS, lender, "s1", "stop", null));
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
    HttpResponse<String> gateway =
        lab.post(
            jasmine,
            "/v1/spaces/" + LENDERS + "/airlocks/" + lender + "/versions",
            """
            {"version":"g1","description":"The models.",
             "gateway":{"models":["granite"],"on_behalf_of":[]}}
            """);
    assertThat(gateway.statusCode()).as(gateway.body()).isEqualTo(201);

    // Act
    LendingDTO read = lendingOf(jasmine, lender);

    // Assert
    assertThat(read.borrowers())
        .extracting(Borrowing::airlock, Borrowing::lends)
        .containsExactly(tuple(wc, true), tuple(budget, true), tuple(gone, false));
    Borrower budgets = new Borrower(BORROWERS, budget);
    Borrower wcs = new Borrower(BORROWERS, wc);
    assertThat(read.moves())
        .containsExactly(
            new Move(
                "s1",
                List.of(
                    new Affected("read_records", List.of(wcs, budgets)),
                    new Affected("export_payslips", List.of(budgets))),
                List.of()),
            new Move("v2", List.of(new Affected("export_payslips", List.of(budgets))), List.of()),
            new Move(
                "v3",
                List.of(),
                List.of(
                    new Affected("read_records", List.of(new Borrower(BORROWERS, wc), budgets)))),
            new Move("v4", List.of(), List.of()));
  }

  // A connector lends

  @Test
  void givenAConnectorAsTheLendingVersion_whenTheAirlockIsSaved_thenItLends() {
    // Arrange: archive's v1 is a connector offering search_minutes and read_minute
    String archive = archive();
    String wc = borrower(BORROWERS);

    // Act
    HttpResponse<String> saved =
        lab.put(
            jasmine,
            airlockPath(archive),
            ARCHIVE.formatted(archive, lending("v1", entry(BORROWERS, wc, SEARCH))));

    // Assert: the lending answers that it lends, and the record holds the one lent row
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    LendingDTO read = lendingOf(jasmine, archive);
    assertThat(read.lending())
        .isEqualTo(
            new LendingFormDTO("v1", List.of(new LendingFormDTO.Borrower(BORROWERS, wc, SEARCH))));
    assertThat(read.borrowers())
        .containsExactly(new Borrowing(BORROWERS, wc, SEARCH, true, List.of()));
    assertThat(read.moves()).isEmpty();
    assertThat(events(andrew, archive, null))
        .extracting(
            LendingEvent::event, LendingEvent::version, LendingEvent::borrower, LendingEvent::tools)
        .containsExactly(tuple(Event.LENT, "v1", new Borrower(BORROWERS, wc), SEARCH));
  }

  @Test
  void givenAToolTheConnectorDoesNotList_whenLent_thenRefused() {
    // Arrange: archive's v1 offers no delete_minute, whatever its tool server lists
    String archive = archive();
    String wc = borrower(BORROWERS);

    // Act
    HttpResponse<String> refused =
        lab.put(
            jasmine,
            airlockPath(archive),
            ARCHIVE.formatted(
                archive, lending("v1", entry(BORROWERS, wc, List.of("delete_minute")))));

    // Assert: checked against the connector's tools, as against a chat version's; nothing lent
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
    assertThat(BuildLab.errors(refused))
        .containsExactly("lending.to[0].tools delete_minute is not a tool of version v1");
    assertThat(lendingOf(jasmine, archive).lending()).isNull();
    assertThat(events(andrew, archive, null)).isEmpty();
  }

  @Test
  void givenALentToolDropped_whenTheConnectorIsSaved_thenSentenceNine() {
    // Arrange: archive lends v1's search_minutes to wc
    String archive = archive();
    String wc = borrower(BORROWERS);
    ok(
        lab.put(
            jasmine,
            airlockPath(archive),
            ARCHIVE.formatted(archive, lending("v1", entry(BORROWERS, wc, SEARCH)))));
    String before = lab.get(jasmine, airlockPath(archive) + "/versions/v1").body();

    // Act: the connector saved without search_minutes
    HttpResponse<String> refused =
        lab.put(
            jasmine,
            airlockPath(archive) + "/versions/v1",
            MINUTES.replace("[\"search_minutes\",\"read_minute\"]", "[\"read_minute\"]"));

    // Assert: a tool leaves a borrower by the lending alone; v1 stays as it was
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
    assertThat(BuildLab.errors(refused))
        .containsExactly(
            "tools: search_minutes is lent by this airlock's lending (lending.to[0]); take it out"
                + " of the lending first");
    assertThat(JSON.readTree(lab.get(jasmine, airlockPath(archive) + "/versions/v1").body()))
        .isEqualTo(JSON.readTree(before));
  }

  // The marks of an outside tool server: the lending side's rows alone

  @Test
  void
      givenToolsLentByAConnectorAChatVersionAndNoOne_whenTheBorrowerIsRead_thenOnlyTheConnectorsAreOutside() {
    // Arrange: archive's connector lends search_minutes to wc, and lender's chat version v1 lends
    // read_records; wc's v1 borrows both, and two tools no one lends it, written in the database
    // since a save refuses them: archive's read_minute, and a tool of ghost. wc's v1 is read while
    // no airlock ghost exists; then ghost is made a connector that lends search_minutes to another
    // airlock alone
    String archive = archive();
    String lender = lender();
    String wc = borrower(BORROWERS);
    String ghost = "ghost-" + UUID.randomUUID().toString().substring(0, 8);
    ok(
        lab.put(
            jasmine,
            airlockPath(archive),
            ARCHIVE.formatted(archive, lending("v1", entry(BORROWERS, wc, SEARCH)))));
    lent(lender, lending("v1", entry(BORROWERS, wc, READ)));
    borrowing(
        BORROWERS, wc, "v1", "granite", archive + "/search_minutes", lender + "/read_records");
    listing(wc, "v1", archive + "/read_minute");
    listing(wc, "v1", ghost + "/search_minutes");
    String withoutGhost = versionOf(wc, "v1").body();
    archive(ghost);
    ok(
        lab.put(
            jasmine,
            airlockPath(ghost),
            ARCHIVE.formatted(
                ghost, lending("v1", entry(BORROWERS, borrower(BORROWERS), SEARCH)))));

    // Act
    HttpResponse<String> read = versionOf(wc, "v1");

    // Assert: outside only where the airlock the name names lends that tool now from a connector;
    // the answer is the same bytes whether ghost exists or not
    assertThat(JSON.readTree(read.body()).path("borrowed"))
        .isEqualTo(
            JSON.readTree(
                """
                [{"name":"%1$s/search_minutes","airlock":"%1$s","lent":true,"outside":true},
                 {"name":"%2$s/read_records","airlock":"%2$s","lent":true,"outside":false},
                 {"name":"%1$s/read_minute","airlock":"%1$s","lent":false,"outside":false},
                 {"name":"%3$s/search_minutes","airlock":"%3$s","lent":false,"outside":false}]
                """
                    .formatted(archive, lender, ghost)));
    assertThat(read.body()).isEqualTo(withoutGhost);
  }

  @Test
  void givenALendingMovedToAConnector_whenTheBorrowerIsRead_thenItsToolsAreOutside() {
    // Arrange: lender's chat version v1 lends read_records to wc, whose v1 borrows it; lender also
    // defines the tool server archive, and its connector c1 offers a read_records of that server
    String lender = lender();
    String wc = borrower(BORROWERS);
    lentWithArchive(lender, lending("v1", entry(BORROWERS, wc, READ)));
    lab.created(jasmine, airlockPath(lender) + "/versions", RECORDS_CONNECTOR);
    borrowing(BORROWERS, wc, "v1", "granite", lender + "/read_records");
    JsonNode fromChat = borrowed(wc, "v1");

    // Act: the lending moved to c1, then back to v1
    lentWithArchive(lender, lending("c1", entry(BORROWERS, wc, READ)));
    JsonNode fromConnector = borrowed(wc, "v1");
    lentWithArchive(lender, lending("v1", entry(BORROWERS, wc, READ)));
    JsonNode backToChat = borrowed(wc, "v1");

    // Assert: lent throughout, and outside while a connector lends it
    String mark =
        """
        [{"name":"%1$s/read_records","airlock":"%1$s","lent":true,"outside":%2$s}]
        """;
    assertThat(fromChat).isEqualTo(JSON.readTree(mark.formatted(lender, false)));
    assertThat(fromConnector).isEqualTo(JSON.readTree(mark.formatted(lender, true)));
    assertThat(backToChat).isEqualTo(JSON.readTree(mark.formatted(lender, false)));
  }

  // The connectors a borrowing version reaches, as the lending and its record name them

  @Test
  void givenABorrowingVersion_whenTheLendingIsRead_thenItsConnectors() {
    // Arrange: lender's chat version lends read_records to loan-team's wc, and archive's connector
    // lends it search_minutes; loan-team's developer saves wc's v1 borrowing both
    String lender = lender();
    String archive = archive();
    String team = token("auditor-approver");
    String wc = borrower(team, TEAM);
    lent(lender, lending("v1", entry(TEAM, wc, READ)));
    ok(
        lab.put(
            jasmine,
            airlockPath(archive),
            ARCHIVE.formatted(archive, lending("v1", entry(TEAM, wc, SEARCH)))));
    borrowingBy(
        team, TEAM, wc, "v1", "granite", lender + "/read_records", archive + "/search_minutes");

    // Act
    HttpResponse<String> read = lab.get(jasmine, lendingPath(LENDERS, lender));
    LendingDTO fromArchive = lendingOf(jasmine, archive);
    HttpResponse<String> record = lab.get(jasmine, lendingPath(LENDERS, lender) + "/events");

    // Assert: at the chat lender as at the connector, the version with its model and the connector
    // it reaches; the record's row names it too, and still no person of loan-team
    assertThat(read.statusCode()).as(read.body()).isEqualTo(200);
    assertThat(JSON.readTree(read.body()).path("borrowers").path(0).path("versions").path(0))
        .isEqualTo(
            JSON.readTree(
                """
                {"version":"v1",
                 "models":[{"id":"granite","provider":"ollama","model":"granite4.1:8b"}],
                 "connectors":[{"space":"%s","airlock":"%s"}]}
                """
                    .formatted(LENDERS, archive)));
    List<Connector> reached = List.of(new Connector(LENDERS, archive));
    assertThat(fromArchive.borrowers())
        .containsExactly(
            new Borrowing(
                TEAM,
                wc,
                SEARCH,
                true,
                List.of(new BorrowingVersion("v1", List.of(GRANITE), reached))));
    assertThat(record.statusCode()).as(record.body()).isEqualTo(200);
    assertThat(JSON.readValue(record.body(), EVENTS))
        .extracting(LendingEvent::event, LendingEvent::actor, LendingEvent::connectors)
        .containsExactly(
            tuple(Event.BORROWER_VERSION, null, reached), tuple(Event.LENT, JASMINE, null));
    assertThat(record.body()).doesNotContain(TEAM_DEVELOPER);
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

  // The auditor's role answers first, as the admin's does: one whom the space's list names as well
  // reads the record as the auditor, never as a developer of the space.
  @Test
  void
      givenTheAuditorWhoAlsoDevelopsTheSpace_whenReadingTheRecord_thenEveryActorAsStoredAndNothingMarked() {
    // Arrange: auditor-approver, who holds the auditor's role, lends from an airlock of loan-team,
    // the space they develop; jasmine saves a version of loan-plan's airlock that borrows from it
    String auditorWhoDevelops = token("auditor-approver");
    String lender = lab.deployedAirlock(TEAM, auditorWhoDevelops);
    String borrower = borrower(BORROWERS);
    lent(auditorWhoDevelops, TEAM, lender, lending("v1", entry(BORROWERS, borrower, READ)));
    borrowing(BORROWERS, borrower, "v1", "granite", lender + "/read_records");

    // Act
    List<LendingEvent> read = events(auditorWhoDevelops, TEAM, lender, null);

    // Assert: the borrowing version names jasmine, who saved it
    assertThat(read)
        .extracting(LendingEvent::event, LendingEvent::actor, LendingEvent::unseen)
        .containsExactly(
            tuple(Event.BORROWER_VERSION, JASMINE, null), tuple(Event.LENT, TEAM_DEVELOPER, null));
    assertThat(seen(TEAM, lender)).isEmpty();
  }

  // Ruling R14: the row's actor is a person of the borrowing space, whom the design does not give
  // the lending team (section 7.3: the version and its model ids).
  @Test
  void givenABorrowerVersionRow_whenADeveloperReadsTheRecord_thenNoPersonOfTheBorrowingSpace() {
    // Arrange: loan-team's developer saves a version of its airlock that borrows the lent tool
    String lender = lender();
    String borrower = borrower(token("auditor-approver"), TEAM);
    lent(lender, lending("v1", entry(TEAM, borrower, READ)));
    borrowingBy(
        token("auditor-approver"), TEAM, borrower, "v1", "granite", lender + "/read_records");

    // Act
    HttpResponse<String> developer = lab.get(jasmine, lendingPath(LENDERS, lender) + "/events");
    List<LendingEvent> audited = events(auditor, lender, null);

    // Assert: the auditor reads the row as stored
    assertThat(developer.statusCode()).as(developer.body()).isEqualTo(200);
    assertThat(JSON.readValue(developer.body(), EVENTS))
        .extracting(LendingEvent::event, LendingEvent::actor)
        .containsExactly(tuple(Event.BORROWER_VERSION, null), tuple(Event.LENT, JASMINE));
    assertThat(developer.body()).doesNotContain(TEAM_DEVELOPER);
    assertThat(audited)
        .extracting(LendingEvent::event, LendingEvent::actor)
        .containsExactly(tuple(Event.BORROWER_VERSION, TEAM_DEVELOPER), tuple(Event.LENT, JASMINE));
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
    List<LendingEvent> audited = events(auditor, lender, null);

    // Assert: the record outlives the airlock, for the auditor too; the lending answer needs it
    assertThat(record.statusCode()).as(record.body()).isEqualTo(200);
    assertThat(JSON.readValue(record.body(), EVENTS))
        .extracting(LendingEvent::event, LendingEvent::unseen)
        .containsExactly(tuple(Event.LENT, null));
    assertThat(audited)
        .extracting(LendingEvent::event, LendingEvent::unseen)
        .containsExactly(tuple(Event.LENT, null));
    assertThat(lab.get(andrew, lendingPath(LENDERS, lender)).statusCode()).isEqualTo(404);
  }

  /** An airlock of its own in loan-hr, its v1 deployed listing read_records and export_payslips. */
  private String lender() {
    return lab.deployedAirlock(LENDERS, jasmine);
  }

  /**
   * An airlock of its own in loan-hr defining the tool server archive and lending nothing, its v1 a
   * connector offering search_minutes and read_minute.
   */
  private String archive() {
    String archive = "archive-" + UUID.randomUUID().toString().substring(0, 8);
    archive(archive);
    return archive;
  }

  /** {@link #archive()} under that id. */
  private void archive(String archive) {
    lab.created(jasmine, "/v1/spaces/" + LENDERS + "/airlocks", ARCHIVE.formatted(archive, "null"));
    lab.created(jasmine, airlockPath(archive) + "/versions", MINUTES);
  }

  /** A borrowing airlock of its own in the space, jasmine's, with no version. */
  private String borrower(String space) {
    return borrower(jasmine, space);
  }

  /** A borrowing airlock of its own in the space, created by the caller, with no version. */
  private String borrower(String bearer, String space) {
    String id = "wc-" + UUID.randomUUID().toString().substring(0, 8);
    lab.created(bearer, "/v1/spaces/" + space + "/airlocks", BORROWER.formatted(id));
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

  /** jasmine's chat version of the borrowing airlock, saved in the AIsolate UI with those tools. */
  private void borrowing(
      String space, String airlock, String version, String llm, String... tools) {
    borrowingBy(jasmine, space, airlock, version, llm, tools);
  }

  /** A chat version of the borrowing airlock saved in the AIsolate UI by the caller. */
  private void borrowingBy(
      String bearer, String space, String airlock, String version, String llm, String... tools) {
    String form =
        "{\"version\":\""
            + version
            + "\",\"llm\":\""
            + llm
            + "\",\"tools\":"
            + JSON.writeValueAsString(Arrays.asList(tools))
            + "}";
    HttpResponse<String> saved =
        lab.post(bearer, "/v1/spaces/" + space + "/airlocks/" + airlock + "/versions", form);
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);
  }

  /**
   * A tool written in the database at the end of the tools of a version of a borrowing airlock of
   * loan-plan, as a version saved before the lending changed lists it: a save refuses a borrowed
   * tool that is not lent.
   */
  private void listing(String airlock, String version, String tool) {
    int updated =
        db.sql(
                "UPDATE airlock_versions SET definition = jsonb_set(definition, '{tools}',"
                    + " (definition -> 'tools') || CAST(? AS jsonb)) WHERE airlock_id = ? AND"
                    + " version = ?")
            .params(JSON.writeValueAsString(List.of(tool)), airlock, version)
            .update();
    assertThat(updated).isEqualTo(1);
  }

  /** A version of a borrowing airlock of loan-plan as jasmine reads it, which must be answered. */
  private HttpResponse<String> versionOf(String airlock, String version) {
    HttpResponse<String> read =
        lab.get(
            jasmine, "/v1/spaces/" + BORROWERS + "/airlocks/" + airlock + "/versions/" + version);
    assertThat(read.statusCode()).as(read.body()).isEqualTo(200);
    return read;
  }

  /** The borrowed tools of that version, as jasmine reads it ({@link #versionOf}). */
  private JsonNode borrowed(String airlock, String version) {
    return JSON.readTree(versionOf(airlock, version).body()).path("borrowed");
  }

  /**
   * jasmine's save of the lending airlock's form defining the tool server archive, with that
   * lending, which must go through.
   */
  private void lentWithArchive(String lender, String lending) {
    ok(lab.put(jasmine, airlockPath(lender), LENDER_WITH_ARCHIVE.formatted(lender, lending)));
  }

  /** jasmine's save of the lending airlock's form with that lending, which must go through. */
  private void lent(String lender, String lending) {
    lent(jasmine, LENDERS, lender, lending);
  }

  /** The caller's save of the form of a lending airlock of the space, which must go through. */
  private void lent(String bearer, String space, String lender, String lending) {
    ok(
        lab.put(
            bearer,
            "/v1/spaces/" + space + "/airlocks/" + lender,
            LENDER.formatted(lender, lending)));
  }

  /**
   * One line of the lending airlock's trail, as the ingest would store it: written here, since the
   * ingest takes every line as received now.
   *
   * @param received when the trail received it
   * @param at when its pod dated it
   * @param user its person, null for a machine client's
   * @param borrower the borrowing airlock it names, null for a call through the airlock's own door
   */
  private void line(
      String airlock, String event, Instant received, Instant at, String user, Borrower borrower) {
    db.sql("SELECT audit_events_partition(CAST(? AS date))")
        .param(received.atZone(ZoneOffset.UTC).toLocalDate())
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
            Timestamp.from(received),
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
    return events(bearer, LENDERS, lender, before);
  }

  /** A page of the record of a lending airlock of the space, as the admitted caller is answered. */
  private List<LendingEvent> events(String bearer, String space, String lender, Long before) {
    HttpResponse<String> response =
        lab.get(
            bearer,
            lendingPath(space, lender) + "/events" + (before == null ? "" : "?before=" + before));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readValue(response.body(), EVENTS);
  }

  /** Who has been shown the lending airlock's record, and its newest row they were shown. */
  private List<Tuple> seen(String lender) {
    return seen(LENDERS, lender);
  }

  /** Who has been shown the record of a lending airlock of the space, and its newest row. */
  private List<Tuple> seen(String space, String lender) {
    return db.sql("SELECT email, seen FROM lending_seen WHERE space = ? AND airlock = ?")
        .params(space, lender)
        .query((rs, n) -> tuple(rs.getString("email"), rs.getLong("seen")))
        .list();
  }

  /** The bearer of one of the operators' realm's users, signed in once for the class. */
  private static String token(String user) {
    return TOKENS.computeIfAbsent(user, name -> Tokens.forOperator(name, "password"));
  }

  /** The body of a refusal without its {@code instance}, the path it answered. */
  private static ObjectNode withoutInstance(HttpResponse<String> response) {
    ObjectNode body = (ObjectNode) JSON.readTree(response.body());
    body.remove("instance");
    return body;
  }

  private static String airlockPath(String airlock) {
    return "/v1/spaces/" + LENDERS + "/airlocks/" + airlock;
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
