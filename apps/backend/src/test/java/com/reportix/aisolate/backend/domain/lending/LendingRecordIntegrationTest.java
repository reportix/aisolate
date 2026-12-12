package com.reportix.aisolate.backend.domain.lending;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import com.reportix.aisolate.backend.domain.builder.BuildFormDTO;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Borrower;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Connector;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Model;
import com.reportix.aisolate.backend.domain.lending.LendingEvents.Event;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.BuildLab;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.json.JsonMapper;

/**
 * The lending record, written by the services' own saves: each change of what an airlock lends, and
 * each new model or connector a borrowing version reaches, appended once in the save's transaction
 * and by whoever saved, and nothing for a save that changes neither. jasmine develops the three
 * spaces; guest builds in them; andrew is the admin. Each test lends from airlocks of its own, so
 * its record holds its own rows alone.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=aisolate_lending_record")
// A database of its own: the reset below takes every space, and what is lent is read across the
// install, so another class's lendings would reach these records.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LendingRecordIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Where the lending airlocks live. */
  private static final String LENDERS = "lend-hr";

  /** Where the borrowing airlocks live. */
  private static final String BORROWERS = "lend-plan";

  /** A space for connectors alone, so that a row names a connector's space apart from lend-hr. */
  private static final String RECORDS = "lend-records";

  private static final String JASMINE = "jasmine@example.com";
  private static final String GUEST = "guest@example.com";
  private static final String ANDREW = "andrew@example.com";

  /** Who the record names for the backend's own reconciliation. */
  private static final String AISOLATE = "aisolate";

  private static final List<String> READ = List.of("read_records");
  private static final List<String> PAYSLIPS = List.of("export_payslips");
  private static final List<String> BOTH = List.of("read_records", "export_payslips");
  private static final List<String> SEARCH = List.of("search_minutes");

  /** Each space's granite and gemma, as its form defines them. */
  private static final Model GRANITE = new Model("granite", "ollama", "granite4.1:8b");

  private static final Model GEMMA = new Model("gemma", "ollama", "gemma3:4b");

  /** A borrowing airlock's own model. */
  private static final String QWEN = "qwen3.6:27b-q4_K_M";

  /** The model a test gives that qwen in its place. */
  private static final String OTHER_QWEN = "qwen3.6:35b";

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

  /** LENDER defining the tool server archive as ARCHIVE does, for a connector of its own. */
  private static final String LENDER_WITH_ARCHIVE =
      """
      {"id":"%1$s","name":"HR assistant","callers":["*"],
       "llms":[{"id":"qwen","provider":"ollama","url":"http://ollama:11434","model":"qwen3.6:27b-q4_K_M"},
               {"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:3b"}],
       "tool_servers":[{"id":"archive","url":"https://archive.internal.example/mcp",
                        "audience":"archive-api","secret_ref":"lend-hr-%1$s-ts-archive-abc123"}],
       "lending":%2$s}
      """;

  /** A connector c1 offering its tool server's read_records, a name its airlock's v1 lists too. */
  private static final String RECORDS_CONNECTOR =
      """
      {"version":"c1","connector":{"tool_server":"archive"},"tools":["read_records"]}
      """;

  /**
   * An airlock of a space defining the tool server archive, its form as the AIsolate UI sends it
   * back: with the Secret name it read, one AIsolate would give it, which a backend without a
   * cluster keeps.
   */
  private static final String ARCHIVE =
      """
      {"id":"%1$s","name":"Minutes","callers":["*"],
       "tool_servers":[{"id":"archive","url":"https://archive.internal.example/mcp",
                        "audience":"archive-api","secret_ref":"%2$s-%1$s-ts-archive-abc123"}],
       "lending":%3$s}
      """;

  /** Its v1: a connector offering two of its tool server's tools. */
  private static final String MINUTES =
      """
      {"version":"v1","connector":{"tool_server":"archive"},"tools":["search_minutes","read_minute"]}
      """;

  /** A borrowing airlock with a qwen of its own, which neither space defines. */
  private static final String BORROWER =
      """
      {"id":"%s","name":"Workforce cost","callers":["*"],
       "llms":[{"id":"qwen","provider":"ollama","url":"http://ollama:11434","model":"%s"}]}
      """;

  /** A version of a borrowing airlock with code: its own read_records and the borrowed tool. */
  private static final String BORROWING_PROJECT =
      """
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: %1$s-%2$s}
      spec:
        airlock: %1$s
        version: %2$s
        description: Estimates workforce costs.
        llm: granite
        prompt: You estimate workforce costs.
        tools: [read_records, %3$s]
      """;

  /** An airlock whose lending names the version the same file deploys. */
  private static final String LENDING_PROJECT =
      """
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: %1$s}
      spec:
        lending:
          version: %2$s
          to:
            - {space: lend-plan, airlock: workforce-cost, tools: [read_records]}
      ---
      """;

  @LocalServerPort int port;
  @Autowired JdbcClient db;
  @Autowired LendingEvents events;
  @Autowired LendingRecord record;
  @Autowired AirlockService airlocks;
  @Autowired ScheduledTaskHolder scheduled;

  private final BuildLab lab = new BuildLab(() -> port, () -> db);
  private final String jasmine = lab.jasmine;
  private final String guest = lab.guest;
  private final String andrew = lab.andrew;

  /** Before each test, since the reset takes every space with it. */
  @BeforeEach
  void theSpaces() {
    for (String space : List.of(LENDERS, BORROWERS, RECORDS)) {
      if (lab.get(andrew, "/v1/spaces/" + space).statusCode() == 404) {
        lab.created(andrew, "/v1/spaces", SPACE.formatted(space) + lab.dataSource(space) + "}");
      }
    }
  }

  /**
   * After each test. guest builds in both spaces, and the limit counts what a builder runs in a
   * space: the tests that build in lend-plan leave three drafts running there, as many as guest may
   * run, and a fourth such test could then be refused its build.
   */
  @AfterEach
  void stopWhatRuns() {
    for (String space : List.of(LENDERS, BORROWERS)) {
      lab.stopWhatRunsIn(space);
    }
  }

  // What is lent

  @Test
  void givenANewEntry_whenTheAirlockIsSaved_thenLentWithItsToolsAndActor() {
    // Arrange: hr-… lends nothing yet; its v1 lists read_records and export_payslips
    Lender lender = lender();

    // Act
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", READ)));

    // Assert
    assertRecord(lender, lender.lent(JASMINE, "v1", wc(), READ));
  }

  @Test
  void givenAnEntry_whenItsToolsChange_thenToolsChangedBeforeAndAfter() {
    // Arrange
    Lender lender = lender();
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", READ)));

    // Act
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", BOTH)));

    // Assert
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", wc(), READ),
        lender.toolsChanged(JASMINE, "v1", wc(), BOTH, READ));
  }

  @Test
  void givenALending_whenItsVersionMoves_thenVersionMovedAndTheNextRowsCarryTheNewVersion() {
    // Arrange: v2 lists the same tools, so the entry lends on through the move
    Lender lender = lender();
    lab.deployed(LENDERS, lender.airlock(), "v2", jasmine);
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", READ)));

    // Act
    lent(lender, lending("v2", entry(BORROWERS, "workforce-cost", READ)));
    lent(lender, lending("v2", entry(BORROWERS, "workforce-cost", BOTH)));

    // Assert
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", wc(), READ),
        lender.moved(JASMINE, "v2", "v1"),
        lender.toolsChanged(JASMINE, "v2", wc(), BOTH, READ));
  }

  // A move to a version that lends nothing is written once: the withdrawal written with it carries
  // the version moved to, so the next save of the same lending finds no move left to write.
  @Test
  void givenALending_whenItMovesToAVersionThatCannotLend_thenVersionMovedAndWithdrawnOnce() {
    // Arrange: s1, which guest built from v1 with read_records and stopped, may be named and
    // lends nothing
    Lender lender = lender();
    built(lender.airlock(), "s1", READ);
    ok(lab.step(guest, LENDERS, lender.airlock(), "s1", "stop", null));
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", READ)));

    // Act: the move, then the same save again
    lent(lender, lending("s1", entry(BORROWERS, "workforce-cost", READ)));
    lent(lender, lending("s1", entry(BORROWERS, "workforce-cost", READ)));

    // Assert
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", wc(), READ),
        lender.moved(JASMINE, "s1", "v1"),
        lender.withdrawn(JASMINE, "s1", wc(), READ, "version"));
  }

  @Test
  void givenAnEntry_whenRemoved_thenWithdrawnRemoved() {
    // Arrange
    Lender lender = lender();
    lent(
        lender,
        lending(
            "v1", entry(BORROWERS, "budget", PAYSLIPS), entry(BORROWERS, "workforce-cost", READ)));

    // Act
    lent(lender, lending("v1", entry(BORROWERS, "workforce-cost", READ)));

    // Assert: the other entry lends on, unrecorded
    Borrower budget = new Borrower(BORROWERS, "budget");
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", budget, PAYSLIPS),
        lender.lent(JASMINE, "v1", wc(), READ),
        lender.withdrawn(JASMINE, "v1", budget, PAYSLIPS, "removed"));
  }

  // A published version is never stopped by its builder, who stops a draft or a request alone, and
  // a restart makes a draft, which lends nothing: a published version stops running when a deploy
  // of the version it follows makes it Invalid, and runs again once the next deploy repairs it.
  @Test
  void givenAPublishedBuiltLendingVersion_whenStoppedAndRestarted_thenWithdrawnVersionThenLent() {
    // Arrange: guest built p1 from v1 with export_payslips, jasmine published it, and it lends
    Lender lender = lender();
    String airlock = lender.airlock();
    published(airlock, "p1", PAYSLIPS);
    lent(lender, lending("p1", entry(BORROWERS, "workforce-cost", PAYSLIPS)));

    // Act
    ok(
        lab.deploy(
            LENDERS,
            BuildLab.CODE_WITHOUT_PAYSLIPS,
            BuildLab.PROJECT_WITHOUT_PAYSLIPS.formatted(airlock),
            jasmine));
    lab.deployed(LENDERS, airlock, "v1", jasmine);

    // Assert
    assertRecord(
        lender,
        lender.lent(JASMINE, "p1", wc(), PAYSLIPS),
        lender.withdrawn(JASMINE, "p1", wc(), PAYSLIPS, "version"),
        lender.lent(JASMINE, "p1", wc(), PAYSLIPS));
  }

  // The withdrawal marks its transaction: unmarked, the entry would stay recorded as lent until the
  // next marked commit anywhere, under that commit's actor, or the schedule's, as aisolate. Its
  // builder withdraws it here, so the row's actor is not the lending's developer.
  @Test
  void givenAPublishedBuiltLendingVersion_whenWithdrawn_thenWithdrawnVersionAsWhoWithdrew() {
    // Arrange: guest built p1 from v1 with export_payslips, jasmine published it, and it lends
    Lender lender = lender();
    String airlock = lender.airlock();
    published(airlock, "p1", PAYSLIPS);
    lent(lender, lending("p1", entry(BORROWERS, "workforce-cost", PAYSLIPS)));

    // Act: by its builder, whom the step admits beside a developer of the space and the admin
    ok(lab.step(guest, LENDERS, airlock, "p1", "withdraw", null));

    // Assert: the lending still names p1, which runs nothing any more, so why is version
    assertRecord(
        lender,
        lender.lent(JASMINE, "p1", wc(), PAYSLIPS),
        lender.withdrawn(GUEST, "p1", wc(), PAYSLIPS, "version"));
  }

  @Test
  void givenLendings_whenEverySpaceIsDeleted_thenEachWithdrawnDeleted() {
    // Arrange: one lender in each space
    Lender hr = lender();
    lent(
        hr,
        lending(
            "v1", entry(BORROWERS, "budget", PAYSLIPS), entry(BORROWERS, "workforce-cost", READ)));
    Lender planning = new Lender(BORROWERS, lab.deployedAirlock(BORROWERS, jasmine));
    lent(planning, lending("v1", entry(LENDERS, "contracts-reader", READ)));

    // Act
    HttpResponse<String> reset =
        BuildLab.send(HttpRequest.newBuilder(lab.uri("/v1/spaces")).DELETE(), andrew);

    // Assert: by the admin who reset, each with what it lent
    assertThat(reset.statusCode()).as(reset.body()).isEqualTo(200);
    Borrower budget = new Borrower(BORROWERS, "budget");
    Borrower reader = new Borrower(LENDERS, "contracts-reader");
    assertRecord(
        hr,
        hr.lent(JASMINE, "v1", budget, PAYSLIPS),
        hr.lent(JASMINE, "v1", wc(), READ),
        hr.withdrawn(ANDREW, "v1", budget, PAYSLIPS, "deleted"),
        hr.withdrawn(ANDREW, "v1", wc(), READ, "deleted"));
    assertRecord(
        planning,
        planning.lent(JASMINE, "v1", reader, READ),
        planning.withdrawn(ANDREW, "v1", reader, READ, "deleted"));
  }

  @Test
  void givenARefusedSave_whenItRollsBack_thenNoRow() {
    // Arrange: the second entry lends a tool v1 does not list, which the save refuses
    Lender lender = lender();

    // Act
    HttpResponse<String> refused =
        lend(
            lender,
            lending(
                "v1",
                entry(BORROWERS, "workforce-cost", READ),
                entry(BORROWERS, "budget", List.of("read_payroll"))));

    // Assert: not even the entry that would have lent
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
    assertRecord(lender);
  }

  // A failure while the record is written, just before the save commits, takes the save with it:
  // no lending is saved that the record does not say.
  @Test
  void givenARecordThatCannotBeWritten_whenAMarkedSaveCommits_thenTheSaveRollsBack() {
    // Arrange: the role the record is written as loses its right to add
    Lender lender = lender();
    db.sql("REVOKE INSERT ON lending_events FROM aisolate_audit_writer").update();
    try {

      // Act
      var saved = assertThatThrownBy(() -> savedOutsideARequest(lender));

      // Assert
      saved.isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("permission");
      assertThat(airlocks.findAirlock(LENDERS, lender.airlock()).form().lending()).isNull();
      assertRecord(lender);
    } finally {
      db.sql("GRANT INSERT ON lending_events TO aisolate_audit_writer").update();
    }
  }

  // Review focus: one deploy creates the version and lends it. The reconciliation comes once, as
  // the deploy commits: had it come with each save inside the deploy, the second deploy, whose
  // airlock names v2 before v2 is saved, would record a withdrawal and a second lent.
  @Test
  void givenAProjectThatCreatesAVersionAndLendsIt_whenDeployed_thenOneLentAndNoWithdrawn() {
    // Arrange: an airlock no deploy has made yet
    Lender lender = new Lender(LENDERS, BuildLab.unique());
    String airlock = lender.airlock();

    // Act: its first deploy, then one that lends a v2 it creates
    ok(lab.deploy(LENDERS, lendingProject(airlock, "v1"), jasmine));
    ok(lab.deploy(LENDERS, lendingProject(airlock, "v2"), jasmine));

    // Assert
    assertRecord(lender, lender.lent(JASMINE, "v1", wc(), READ), lender.moved(JASMINE, "v2", "v1"));
  }

  @Test
  void givenTheSameSave_whenRepeated_thenNoNewRow() {
    // Arrange: a lending, and a version that borrows from it
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    String form = lending("v1", entry(BORROWERS, wc, READ));
    lent(lender, form);
    borrowing(BORROWERS, wc, "v1", "granite", lender.tool("read_records"));
    List<LendingEvent> before = rowsOf(lender);

    // Act
    lent(lender, form);

    // Assert
    assertThat(before)
        .extracting(LendingEvent::event)
        .containsExactly(Event.LENT, Event.BORROWER_VERSION);
    assertThat(rowsOf(lender)).isEqualTo(before);
  }

  // borrower_version: one test per save that can give a borrowing version a new model

  @Test
  void givenALentTool_whenABorrowingVersionIsDeployed_thenBorrowerVersionWithItsModel() {
    // Arrange
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    lent(lender, lending("v1", entry(BORROWERS, wc, READ)));

    // Act
    ok(
        lab.deploy(
            BORROWERS,
            BORROWING_PROJECT.formatted(wc, "v1", lender.tool("read_records")),
            jasmine));

    // Assert: the model resolved over the version's levels, here its space's granite
    Borrower borrower = new Borrower(BORROWERS, wc);
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", borrower, READ),
        lender.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)));
  }

  @Test
  void givenABorrowingVersion_whenItsLlmChanges_thenBorrowerVersionWithTheNewModel() {
    // Arrange
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    lent(lender, lending("v1", entry(BORROWERS, wc, READ)));
    borrowing(BORROWERS, wc, "v1", "granite", lender.tool("read_records"));

    // Act
    ok(
        lab.put(
            jasmine,
            versions(BORROWERS, wc) + "/v1",
            versionForm("v1", "gemma", lender.tool("read_records"))));

    // Assert
    Borrower borrower = new Borrower(BORROWERS, wc);
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", borrower, READ),
        lender.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)),
        lender.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GEMMA)));
  }

  @Test
  void givenABorrowingVersion_whenItsAirlocksModelOfThatIdChanges_thenBorrowerVersion() {
    // Arrange: the version answers with its airlock's qwen
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    lent(lender, lending("v1", entry(BORROWERS, wc, READ)));
    borrowing(BORROWERS, wc, "v1", "qwen", lender.tool("read_records"));

    // Act: the same id, another model
    ok(
        lab.put(
            jasmine,
            "/v1/spaces/" + BORROWERS + "/airlocks/" + wc,
            BORROWER.formatted(wc, OTHER_QWEN)));

    // Assert
    Borrower borrower = new Borrower(BORROWERS, wc);
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", borrower, READ),
        lender.borrowerVersion(
            JASMINE, "v1", borrower, "v1", List.of(new Model("qwen", "ollama", QWEN))),
        lender.borrowerVersion(
            JASMINE, "v1", borrower, "v1", List.of(new Model("qwen", "ollama", OTHER_QWEN))));
  }

  // Review focus: the version borrows from two airlocks, and each of their records learns it.
  @Test
  void givenABorrowingVersion_whenItsSpacesModelOfThatIdChanges_thenBorrowerVersion() {
    // Arrange: a space of its own, whose gemma only this test changes; its version answers with
    // gemma and borrows from two lending airlocks
    String space = "plan-" + suffix();
    String gemma =
        """
        {"id":"%s","name":"Planning","developers":["jasmine@example.com"],
         "llms":[{"id":"gemma","provider":"ollama","url":"http://ollama:11434","model":"%s"}]}
        """;
    lab.created(andrew, "/v1/spaces", gemma.formatted(space, "gemma3:4b"));
    String wc = borrower(space);
    Lender contracts = lender();
    Lender payroll = lender();
    lent(contracts, lending("v1", entry(space, wc, READ)));
    lent(payroll, lending("v1", entry(space, wc, PAYSLIPS)));
    borrowing(
        space, wc, "v1", "gemma", contracts.tool("read_records"), payroll.tool("export_payslips"));

    // Act
    ok(lab.put(andrew, "/v1/spaces/" + space, gemma.formatted(space, "gemma3:12b")));

    // Assert
    Borrower borrower = new Borrower(space, wc);
    Model before = GEMMA;
    Model after = new Model("gemma", "ollama", "gemma3:12b");
    assertRecord(
        contracts,
        contracts.lent(JASMINE, "v1", borrower, READ),
        contracts.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(before)),
        contracts.borrowerVersion(ANDREW, "v1", borrower, "v1", List.of(after)));
    assertRecord(
        payroll,
        payroll.lent(JASMINE, "v1", borrower, PAYSLIPS),
        payroll.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(before)),
        payroll.borrowerVersion(ANDREW, "v1", borrower, "v1", List.of(after)));
  }

  @Test
  void givenABorrowingVersion_whenTheGlobalModelOfThatIdChanges_thenBorrowerVersion() {
    // Arrange: a model of AIsolate's that only this test names
    String id = "oss-" + suffix();
    String model =
        """
        {"id":"%s","provider":"ollama","url":"http://ollama:11434","model":"%s"}
        """;
    lab.created(andrew, "/v1/llms", model.formatted(id, "gpt-oss:20b"));
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    lent(lender, lending("v1", entry(BORROWERS, wc, READ)));
    borrowing(BORROWERS, wc, "v1", id, lender.tool("read_records"));

    // Act
    ok(lab.put(andrew, "/v1/llms/" + id, model.formatted(id, "gpt-oss:120b")));

    // Assert
    Borrower borrower = new Borrower(BORROWERS, wc);
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", borrower, READ),
        lender.borrowerVersion(
            JASMINE, "v1", borrower, "v1", List.of(new Model(id, "ollama", "gpt-oss:20b"))),
        lender.borrowerVersion(
            ANDREW, "v1", borrower, "v1", List.of(new Model(id, "ollama", "gpt-oss:120b"))));
  }

  @Test
  void givenAVersionListingATool_whenTheToolIsLentLater_thenBorrowerVersion() {
    // Arrange: written by SQL, since a save refuses a borrowed tool that is not lent: a version
    // comes to list one when the lending is withdrawn after it was saved
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    versionRow(
        wc, "v1", "{\"llm\":\"granite\",\"tools\":[\"" + lender.tool("read_records") + "\"]}");

    // Act
    lent(lender, lending("v1", entry(BORROWERS, wc, READ)));

    // Assert: the lending's save writes it, by its developer
    Borrower borrower = new Borrower(BORROWERS, wc);
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", borrower, READ),
        lender.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)));
  }

  @Test
  void givenALendingWithdrawnAndLentAgain_whenReconciled_thenBorrowerVersionAgain() {
    // Arrange: the version borrowed, then the lending withdrew the entry
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    String lends = lending("v1", entry(BORROWERS, wc, READ));
    lent(lender, lends);
    borrowing(BORROWERS, wc, "v1", "granite", lender.tool("read_records"));
    lent(lender, lending("v1"));

    // Act
    lent(lender, lends);

    // Assert: the same model, written again for the lending made anew
    Borrower borrower = new Borrower(BORROWERS, wc);
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", borrower, READ),
        lender.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)),
        lender.withdrawn(JASMINE, "v1", borrower, READ, "removed"),
        lender.lent(JASMINE, "v1", borrower, READ),
        lender.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)));
  }

  @Test
  void givenAnOpenedBorrowingVersion_whenABuilderBuildsADraft_thenBorrowerVersionForTheDraft() {
    // Arrange: the borrowing airlock's v1, with code, opened for building
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    openedBorrowing(lender, wc);

    // Act: guest's draft keeps the borrowed tool and answers with the airlock's qwen
    HttpResponse<String> built = lab.build(guest, BORROWERS, draft(lender, wc));

    // Assert
    assertThat(built.statusCode()).as(built.body()).isEqualTo(201);
    Borrower borrower = new Borrower(BORROWERS, wc);
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", borrower, READ),
        lender.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)),
        lender.borrowerVersion(
            GUEST, "v1", borrower, "d1", List.of(new Model("qwen", "ollama", QWEN))));
  }

  // A draft's save marks its transaction: unmarked, the draft would answer with the new model
  // unrecorded until the next marked commit anywhere, under that commit's actor, or the
  // schedule's, as aisolate. Its builder is the one caller the save admits.
  @Test
  void
      givenAnOpenedBorrowingVersion_whenABuilderSavesTheirDraftWithAnotherModel_thenBorrowerVersionAsTheBuilder() {
    // Arrange: guest's d1 of the borrowing airlock's v1 answers with the airlock's qwen
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    openedBorrowing(lender, wc);
    BuildFormDTO draft = drafted(lender, wc);

    // Act: the same draft, answering with its space's granite
    HttpResponse<String> saved =
        lab.save(guest, BORROWERS, wc, "d1", draft.withLlm("granite"), null);

    // Assert
    ok(saved);
    Borrower borrower = new Borrower(BORROWERS, wc);
    assertRecord(
        lender,
        lender.lent(JASMINE, "v1", borrower, READ),
        lender.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)),
        lender.borrowerVersion(
            GUEST, "v1", borrower, "d1", List.of(new Model("qwen", "ollama", QWEN))),
        lender.borrowerVersion(GUEST, "v1", borrower, "d1", List.of(GRANITE)));
  }

  // A stopped version runs nothing, so the airlock's save that changes its model writes nothing
  // for it, and the restart, which runs it again, is what makes the new model one it answers with.
  // The restart marks its transaction: unmarked, the model would wait for the next marked commit
  // anywhere, or the schedule's aisolate. A builder stops only a draft or a request, never a
  // published version, and the restart is their step alone.
  @Test
  void
      givenAStoppedBorrowingBuiltVersion_whenItsModelChangedWhileStoppedAndItIsRestarted_thenBorrowerVersionAsWhoRestarted() {
    // Arrange: guest's d1 answers with the airlock's qwen and is stopped; jasmine then gives that
    // qwen another model, which writes no row
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    openedBorrowing(lender, wc);
    drafted(lender, wc);
    ok(lab.step(guest, BORROWERS, wc, "d1", "stop", null));
    ok(
        lab.put(
            jasmine,
            "/v1/spaces/" + BORROWERS + "/airlocks/" + wc,
            BORROWER.formatted(wc, OTHER_QWEN)));
    Borrower borrower = new Borrower(BORROWERS, wc);
    LendingEvent lentRow = lender.lent(JASMINE, "v1", borrower, READ);
    LendingEvent deployedRow =
        lender.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE));
    LendingEvent builtRow =
        lender.borrowerVersion(
            GUEST, "v1", borrower, "d1", List.of(new Model("qwen", "ollama", QWEN)));
    assertRecord(lender, lentRow, deployedRow, builtRow);

    // Act
    ok(lab.step(guest, BORROWERS, wc, "d1", "restart", null));

    // Assert
    assertRecord(
        lender,
        lentRow,
        deployedRow,
        builtRow,
        lender.borrowerVersion(
            GUEST, "v1", borrower, "d1", List.of(new Model("qwen", "ollama", OTHER_QWEN))));
  }

  @Test
  void givenABorrowingVersion_whenSavedWithTheSameModel_thenNoRow() {
    // Arrange
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    lent(lender, lending("v1", entry(BORROWERS, wc, READ)));
    borrowing(BORROWERS, wc, "v1", "granite", lender.tool("read_records"));
    List<LendingEvent> before = rowsOf(lender);

    // Act: another prompt, the same model
    ok(
        lab.put(
            jasmine,
            versions(BORROWERS, wc) + "/v1",
            "{\"version\":\"v1\",\"llm\":\"granite\",\"prompt\":\"Estimate.\",\"tools\":[\""
                + lender.tool("read_records")
                + "\"]}"));

    // Assert
    assertThat(rowsOf(lender)).hasSize(2).isEqualTo(before);
  }

  static Stream<Arguments> versionsThatDoNotBorrow() {
    return Stream.of(
        arguments(
            "a gateway listing the lent tool",
            "{\"gateway\":{\"models\":[\"granite\"]},\"tools\":[\"%s/read_records\"]}"),
        arguments(
            "a chat version listing a tool of the lender not lent to it",
            "{\"llm\":\"granite\",\"tools\":[\"%s/export_payslips\"]}"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("versionsThatDoNotBorrow")
  void givenAGatewayOrAVersionNotListingTheTool_whenSaved_thenNoRow(
      String kind, String definition) {
    // Arrange: written by SQL, since the version's own form refuses either; read_records is lent
    Lender lender = lender();
    String wc = borrower(BORROWERS);
    lent(lender, lending("v1", entry(BORROWERS, wc, READ)));
    versionRow(wc, "v1", definition.formatted(lender.airlock()));

    // Act: a save the record follows, of the borrowing airlock as it is
    ok(
        lab.put(
            jasmine, "/v1/spaces/" + BORROWERS + "/airlocks/" + wc, BORROWER.formatted(wc, QWEN)));

    // Assert
    assertRecord(lender, lender.lent(JASMINE, "v1", new Borrower(BORROWERS, wc), READ));
  }

  // borrower_version's connectors: a change of the connectors a borrowing version reaches is told
  // as a change of its model is, at every airlock that lends to it

  @Test
  void givenABorrowerThatStartsBorrowingFromAConnector_whenReconciled_thenABorrowerVersionWithIt() {
    // Arrange: hr's chat version lends read_records to wc, whose v1 borrows it; archive, a
    // connector of lend-records, lends wc search_minutes, which no version of wc lists yet
    Lender hr = lender();
    Lender archive = connector(RECORDS, "archive");
    String wc = borrower(BORROWERS);
    lent(hr, lending("v1", entry(BORROWERS, wc, READ)));
    borrowing(BORROWERS, wc, "v1", "granite", hr.tool("read_records"));
    lentFromConnector(archive, lending("v1", entry(BORROWERS, wc, SEARCH)));

    // Act: wc's v1 saved listing archive's search_minutes too
    ok(
        lab.put(
            jasmine,
            versions(BORROWERS, wc) + "/v1",
            versionForm("v1", "granite", hr.tool("read_records"), archive.tool("search_minutes"))));

    // Assert: one more borrower_version at hr, the same model with the connector; archive's own
    // record names archive too, so the row is the same at every lender
    Borrower borrower = new Borrower(BORROWERS, wc);
    List<Connector> reached = List.of(new Connector(RECORDS, archive.airlock()));
    assertRecord(
        hr,
        hr.lent(JASMINE, "v1", borrower, READ),
        hr.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)),
        hr.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE), reached));
    assertRecord(
        archive,
        archive.lent(JASMINE, "v1", borrower, SEARCH),
        archive.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE), reached));
  }

  // Review focus: a lending version moved between a chat version and a connector changes the
  // connectors of every version borrowing through it, and so the row at each airlock lending to
  // that borrower, not at the moved one alone.
  @Test
  void givenALendingMovedToAConnector_whenReconciled_thenABorrowerVersionNamesItAtEveryLender() {
    // Arrange: hr's chat v1 lends read_records to wc, and hr's connector c1 offers a read_records
    // of its tool server archive; payroll's chat v1 lends export_payslips to wc; wc's v1 borrows
    // both
    Lender hr = lender();
    Lender payroll = lender();
    String wc = borrower(BORROWERS);
    lentWithArchive(hr, lending("v1", entry(BORROWERS, wc, READ)));
    lab.created(jasmine, versions(LENDERS, hr.airlock()), RECORDS_CONNECTOR);
    lent(payroll, lending("v1", entry(BORROWERS, wc, PAYSLIPS)));
    borrowing(
        BORROWERS, wc, "v1", "granite", hr.tool("read_records"), payroll.tool("export_payslips"));

    // Act: hr's lending moved to c1, then back to v1
    lentWithArchive(hr, lending("c1", entry(BORROWERS, wc, READ)));
    lentWithArchive(hr, lending("v1", entry(BORROWERS, wc, READ)));

    // Assert: at hr and at payroll alike, the version reaches hr while c1 lends, then nothing
    Borrower borrower = new Borrower(BORROWERS, wc);
    List<Connector> reached = List.of(new Connector(LENDERS, hr.airlock()));
    assertRecord(
        hr,
        hr.lent(JASMINE, "v1", borrower, READ),
        hr.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)),
        hr.moved(JASMINE, "c1", "v1"),
        hr.borrowerVersion(JASMINE, "c1", borrower, "v1", List.of(GRANITE), reached),
        hr.moved(JASMINE, "v1", "c1"),
        hr.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)));
    assertRecord(
        payroll,
        payroll.lent(JASMINE, "v1", borrower, PAYSLIPS),
        payroll.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)),
        payroll.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE), reached),
        payroll.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)));
  }

  // The connectors are written in one order whatever order they lend in, so a reconciliation that
  // reads them again finds what it wrote.
  @Test
  void givenNothingChanged_whenReconciledAgain_thenNoRow() {
    // Arrange: wc's v1 borrows from hr's chat version and from two connectors, minutes of lend-hr
    // and archive of lend-records: by id archive comes first, by space minutes
    Lender hr = lender();
    Lender archive = connector(RECORDS, "archive");
    Lender minutes = connector(LENDERS, "minutes");
    String wc = borrower(BORROWERS);
    lent(hr, lending("v1", entry(BORROWERS, wc, READ)));
    lentFromConnector(archive, lending("v1", entry(BORROWERS, wc, SEARCH)));
    lentFromConnector(minutes, lending("v1", entry(BORROWERS, wc, SEARCH)));
    String form =
        versionForm(
            "v1",
            "granite",
            hr.tool("read_records"),
            archive.tool("search_minutes"),
            minutes.tool("search_minutes"));
    HttpResponse<String> saved = lab.post(jasmine, versions(BORROWERS, wc), form);
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);
    List<Lender> lenders = List.of(hr, archive, minutes);
    List<List<LendingEvent>> before = lenders.stream().map(this::rowsOf).toList();

    // Act: the schedule's run, then the same save of the version again
    record.reconcileAll();
    ok(lab.put(jasmine, versions(BORROWERS, wc) + "/v1", form));

    // Assert: no new row at any lender; the version's row names the connectors by space, then by
    // airlock
    assertThat(lenders.stream().map(this::rowsOf).toList()).isEqualTo(before);
    Borrower borrower = new Borrower(BORROWERS, wc);
    assertRecord(
        hr,
        hr.lent(JASMINE, "v1", borrower, READ),
        hr.borrowerVersion(
            JASMINE,
            "v1",
            borrower,
            "v1",
            List.of(GRANITE),
            List.of(
                new Connector(LENDERS, minutes.airlock()),
                new Connector(RECORDS, archive.airlock()))));
  }

  // V14 adds the column to the rows already written: a borrower_version row of before it names no
  // connector, which is none, and the reconciliation takes it for what it last wrote.
  @Test
  void givenARowWrittenBeforeTheColumn_whenRead_thenNoConnectors() {
    // Arrange: hr lends read_records to wc, whose v1, written by SQL, borrows it; its
    // borrower_version row written by SQL as the record wrote one before V14
    Lender hr = lender();
    String wc = borrower(BORROWERS);
    lent(hr, lending("v1", entry(BORROWERS, wc, READ)));
    versionRow(wc, "v1", "{\"llm\":\"granite\",\"tools\":[\"" + hr.tool("read_records") + "\"]}");
    db.sql(
            "INSERT INTO lending_events (actor, event, space, airlock, version, borrower_space,"
                + " borrower, borrowing_version, models) VALUES (?, 'borrower_version', ?, ?,"
                + " 'v1', ?, ?, 'v1', ?::jsonb)")
        .params(
            JASMINE,
            LENDERS,
            hr.airlock(),
            BORROWERS,
            wc,
            JSON.writeValueAsString(List.of(GRANITE)))
        .update();

    // Act
    record.reconcileAll();

    // Assert: read as no connector, and nothing written; the row's column is null still
    Borrower borrower = new Borrower(BORROWERS, wc);
    assertRecord(
        hr,
        hr.lent(JASMINE, "v1", borrower, READ),
        hr.borrowerVersion(JASMINE, "v1", borrower, "v1", List.of(GRANITE)));
    assertThat(
            db.sql(
                    "SELECT connectors IS NULL FROM lending_events WHERE space = ? AND airlock = ?"
                        + " AND event = 'borrower_version'")
                .params(LENDERS, hr.airlock())
                .query(Boolean.class)
                .list())
        .containsExactly(true);
  }

  // Each reconciliation compares the whole install, so the next marked commit anywhere would
  // record this change under its own actor. None comes between the SQL and the run here, so the
  // schedule records it, as aisolate.
  @Test
  void givenAChangeNoServiceMarked_whenTheScheduleRuns_thenRecordedAsAisolate() {
    // Arrange: the lending written into the airlock's row by SQL, which no service saw
    Lender lender = lender();
    db.sql(
            "UPDATE airlocks SET definition = jsonb_set(definition, '{lending}', ?::jsonb) WHERE"
                + " id = ?")
        .params(lending("v1", entry(BORROWERS, "workforce-cost", READ)), lender.airlock())
        .update();
    assertRecord(lender);

    // Act
    record.reconcileAll();

    // Assert: recorded, and the run is the schedule's, not only callable
    assertRecord(lender, lender.lent(AISOLATE, "v1", wc(), READ));
    assertThat(scheduled.getScheduledTasks())
        .anySatisfy(task ->
            assertThat(task.getTask().toString())
                .isEqualTo(LendingRecord.class.getName() + ".reconcileAll"));
  }

  // A save outside any request, such as a scheduled step's, has no token to name its actor.
  @Test
  void givenAMarkedSaveOutsideARequest_whenItCommits_thenRecordedAsAisolate() {
    // Arrange: the test's own thread, with nobody signed in
    Lender lender = lender();

    // Act
    savedOutsideARequest(lender);

    // Assert
    assertRecord(lender, lender.lent(AISOLATE, "v1", wc(), READ));
  }

  /**
   * A lending airlock of its own and the record's rows about it.
   *
   * @param space its space
   * @param airlock its id
   */
  private record Lender(String space, String airlock) {

    /** A tool of its, as a borrowing version names it. */
    String tool(String name) {
      return airlock + "/" + name;
    }

    LendingEvent lent(String actor, String version, Borrower borrower, List<String> tools) {
      return row(actor, Event.LENT, version, borrower, tools, null, null, null, null, null, null);
    }

    LendingEvent toolsChanged(
        String actor, String version, Borrower borrower, List<String> tools, List<String> before) {
      return row(
          actor,
          Event.TOOLS_CHANGED,
          version,
          borrower,
          tools,
          before,
          null,
          null,
          null,
          null,
          null);
    }

    LendingEvent moved(String actor, String version, String before) {
      return row(
          actor, Event.VERSION_MOVED, version, null, null, null, before, null, null, null, null);
    }

    LendingEvent withdrawn(
        String actor, String version, Borrower borrower, List<String> tools, String why) {
      return row(
          actor, Event.WITHDRAWN, version, borrower, tools, null, null, null, null, null, why);
    }

    /** A borrowing version that reaches no connector. */
    LendingEvent borrowerVersion(
        String actor, String version, Borrower borrower, String borrowing, List<Model> models) {
      return borrowerVersion(actor, version, borrower, borrowing, models, List.of());
    }

    LendingEvent borrowerVersion(
        String actor,
        String version,
        Borrower borrower,
        String borrowing,
        List<Model> models,
        List<Connector> connectors) {
      return row(
          actor,
          Event.BORROWER_VERSION,
          version,
          borrower,
          null,
          null,
          null,
          borrowing,
          models,
          connectors,
          null);
    }

    private LendingEvent row(
        String actor,
        Event event,
        String version,
        Borrower borrower,
        List<String> tools,
        List<String> toolsBefore,
        String versionBefore,
        String borrowingVersion,
        List<Model> models,
        List<Connector> connectors,
        String why) {
      return new LendingEvent(
          0,
          null,
          actor,
          event,
          space,
          airlock,
          version,
          borrower,
          tools,
          toolsBefore,
          versionBefore,
          borrowingVersion,
          models,
          connectors,
          why,
          null);
    }
  }

  /** An airlock of its own in lend-hr, its v1 deployed listing read_records and export_payslips. */
  private Lender lender() {
    return new Lender(LENDERS, lab.deployedAirlock(LENDERS, jasmine));
  }

  /**
   * An airlock of its own in the space, its id starting with that name, defining the tool server
   * archive and lending nothing; its v1 a connector offering search_minutes and read_minute.
   */
  private Lender connector(String space, String name) {
    Lender connector = new Lender(space, name + "-" + suffix());
    lab.created(
        jasmine,
        "/v1/spaces/" + space + "/airlocks",
        ARCHIVE.formatted(connector.airlock(), space, "null"));
    lab.created(jasmine, versions(space, connector.airlock()), MINUTES);
    return connector;
  }

  /** A borrowing airlock of its own in the space, with no version. */
  private String borrower(String space) {
    String id = "wc-" + suffix();
    lab.created(jasmine, "/v1/spaces/" + space + "/airlocks", BORROWER.formatted(id, QWEN));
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
                List.of("eric@example.com")));
    assertThat(built.statusCode()).as(built.body()).isEqualTo(201);
  }

  /** {@link #built}, asked for publication by guest and published by jasmine as she read it. */
  private void published(String airlock, String version, List<String> tools) {
    built(airlock, version, tools);
    ok(lab.step(guest, LENDERS, airlock, version, "ask", null));
    HttpResponse<String> read =
        lab.get(jasmine, BuildLab.versionsOf(LENDERS) + "/" + airlock + "/" + version);
    ok(lab.approve(jasmine, LENDERS, airlock, version, JSON.readTree(read.body())));
  }

  /**
   * The lender's v1 lends read_records to the borrowing airlock, whose v1, with code, borrows it
   * and is opened for building.
   */
  private void openedBorrowing(Lender lender, String wc) {
    lent(lender, lending("v1", entry(BORROWERS, wc, READ)));
    ok(
        lab.deploy(
            BORROWERS,
            BORROWING_PROJECT.formatted(wc, "v1", lender.tool("read_records")),
            jasmine));
    assertThat(lab.setOpened(jasmine, BORROWERS, wc, "v1", true).statusCode()).isEqualTo(200);
  }

  /** {@link #draft}, built by guest: the test's setup, which must go through. */
  private BuildFormDTO drafted(Lender lender, String wc) {
    BuildFormDTO draft = draft(lender, wc);
    HttpResponse<String> built = lab.build(guest, BORROWERS, draft);
    assertThat(built.statusCode()).as(built.body()).isEqualTo(201);
    return draft;
  }

  /** A chat version of the borrowing airlock saved in the AIsolate UI, listing those tools. */
  private void borrowing(
      String space, String airlock, String version, String llm, String... tools) {
    HttpResponse<String> saved =
        lab.post(jasmine, versions(space, airlock), versionForm(version, llm, tools));
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);
  }

  /** A developer's version of the airlock with that definition, as a save would store it. */
  private void versionRow(String airlock, String version, String definition) {
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition) VALUES (?, ?,"
                + " ?::jsonb)")
        .params(airlock, version, definition)
        .update();
  }

  /** jasmine's save of the lending airlock's form with that lending. */
  private HttpResponse<String> lend(Lender lender, String lending) {
    return lab.put(
        jasmine,
        "/v1/spaces/" + lender.space() + "/airlocks/" + lender.airlock(),
        LENDER.formatted(lender.airlock(), lending));
  }

  /** {@link #lend}, where it is the test's setup or its step and must go through. */
  private void lent(Lender lender, String lending) {
    ok(lend(lender, lending));
  }

  /**
   * jasmine's save of a lending airlock's form defining the tool server archive, with that lending.
   */
  private void lentWithArchive(Lender lender, String lending) {
    ok(
        lab.put(
            jasmine,
            "/v1/spaces/" + lender.space() + "/airlocks/" + lender.airlock(),
            LENDER_WITH_ARCHIVE.formatted(lender.airlock(), lending)));
  }

  /** jasmine's save of the form of a {@link #connector}'s airlock, with that lending. */
  private void lentFromConnector(Lender connector, String lending) {
    ok(
        lab.put(
            jasmine,
            "/v1/spaces/" + connector.space() + "/airlocks/" + connector.airlock(),
            ARCHIVE.formatted(connector.airlock(), connector.space(), lending)));
  }

  /** The service's save of the lending airlock lending v1's read_records, with no request. */
  private void savedOutsideARequest(Lender lender) {
    AirlockFormDTO stored = airlocks.findAirlock(lender.space(), lender.airlock()).form();
    airlocks.updateAirlock(
        lender.space(),
        lender.airlock(),
        stored.withLending(
            new LendingFormDTO(
                "v1", List.of(new LendingFormDTO.Borrower(BORROWERS, "workforce-cost", READ)))),
        null);
  }

  /** The record's rows about the lending airlock, oldest first. */
  private List<LendingEvent> rowsOf(Lender lender) {
    return events.list(lender.space(), lender.airlock(), null).reversed();
  }

  /** The record holds exactly these rows about the lending airlock, oldest first. */
  private void assertRecord(Lender lender, LendingEvent... expected) {
    assertThat(rowsOf(lender))
        .usingRecursiveFieldByFieldElementComparatorIgnoringFields("id", "at")
        .containsExactly(expected);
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

  /**
   * guest's draft d1 of the borrowing airlock's v1, as the build sends it: it keeps the borrowed
   * tool and answers with the airlock's qwen.
   */
  private static BuildFormDTO draft(Lender lender, String wc) {
    return new BuildFormDTO(
        wc,
        "v1",
        "d1",
        "Costs.",
        "qwen",
        "You estimate costs.",
        List.of(lender.tool("read_records")),
        List.of("eric@example.com"));
  }

  private static String versionForm(String version, String llm, String... tools) {
    return "{\"version\":\""
        + version
        + "\",\"llm\":\""
        + llm
        + "\",\"tools\":"
        + JSON.writeValueAsString(Arrays.asList(tools))
        + "}";
  }

  private static String lendingProject(String airlock, String version) {
    return LENDING_PROJECT.formatted(airlock, version)
        + BuildLab.PROJECT.formatted(airlock, version, "granite", "mistral");
  }

  private static String versions(String space, String airlock) {
    return "/v1/spaces/" + space + "/airlocks/" + airlock + "/versions";
  }

  /** The borrower most entries name, in the borrowers' space; it need not exist. */
  private static Borrower wc() {
    return new Borrower(BORROWERS, "workforce-cost");
  }

  private static void ok(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }
}
