package com.reportix.aisolate.backend.application;

import static com.reportix.aisolate.backend.support.BuildLab.ANSWER;
import static com.reportix.aisolate.backend.support.BuildLab.ASKER;
import static com.reportix.aisolate.backend.support.BuildLab.AUDITOR;
import static com.reportix.aisolate.backend.support.BuildLab.GUEST;
import static com.reportix.aisolate.backend.support.BuildLab.QUESTION;
import static com.reportix.aisolate.backend.support.BuildLab.SPACE;
import static com.reportix.aisolate.backend.support.BuildLab.SPACE_ID;
import static com.reportix.aisolate.backend.support.BuildLab.detail;
import static com.reportix.aisolate.backend.support.BuildLab.exchange;
import static com.reportix.aisolate.backend.support.BuildLab.form;
import static com.reportix.aisolate.backend.support.BuildLab.refusal;
import static com.reportix.aisolate.backend.support.BuildLab.unique;
import static com.reportix.aisolate.backend.support.BuildLab.versionsOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.builder.BuildRecordService;
import com.reportix.aisolate.backend.domain.builder.VersionEvent;
import com.reportix.aisolate.backend.domain.builder.VersionEvents;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.BuildLab;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a built version's exchanges came to, in numbers and never in text, and the record of the
 * steps of a space's versions, as each caller reads them: a builder the counts and the rows of
 * their own versions; the space's developers and the admin the counts of every built version of it
 * and every row; the auditor every row. jasmine develops build-lab; guest and the auditor build in
 * it; andrew is the admin. Each test builds on an airlock of its own, and what it left running is
 * stopped after it.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=aisolate_build_record")
// A database of its own: the model the lab defines for all of AIsolate would reach every other
// class's airlocks.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BuildRecordIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final TypeReference<List<VersionEvent>> EVENTS = new TypeReference<>() {};

  /** A space where only the admin works: jasmine develops build-lab alone. */
  private static final String OTHER_SPACE = "build-other";

  /** The record of build-lab's versions. */
  private static final String RECORD = SPACE + "/build/events";

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;
  @Autowired VersionEvents events;
  @Autowired BuildRecordService record;
  @Autowired TransactionOperations transactions;

  private final BuildLab lab = new BuildLab(() -> port, () -> db);
  private final String jasmine = lab.jasmine;
  private final String guest = lab.guest;
  private final String auditor = lab.auditor;
  private final String andrew = lab.andrew;

  /** The admin's part: the lab's space, and a second one jasmine does not develop. */
  @BeforeAll
  void createTheSpaces() {
    lab.createTheSpace();
    lab.created(
        andrew,
        "/v1/spaces",
        """
        {"id":"build-other","name":"Build other",
         "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"}],
        """
            + lab.dataSource(OTHER_SPACE)
            + "}");
  }

  @AfterEach
  void stopWhatRunsInTheSharedSpace() {
    lab.stopWhatRunsInTheSharedSpace();
  }

  // The counts

  @Test
  void givenExchangesOfAVersion_whenCounted_thenExchangesDontKnowAndTheVerdicts() {
    // Arrange: guest's draft answered three times, once "I don't know", once with no verifier;
    // a request from someone on no tester list was refused; v1, another version, was asked too
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    Instant now = Instant.now();
    ingested(exchange(airlock, "summer", now, "answered"));
    ingested(exchange(airlock, "summer", now, "dont_know", "PASS", "WARN"));
    ingested(exchange(airlock, "summer", now, "answered", "PASS", "FAIL"));
    ingested(refusal(airlock, "summer", now));
    ingested(exchange(airlock, "v1", now, "dont_know", "FAIL"));

    // Act
    HttpResponse<String> response = lab.get(guest, countsOf(airlock, "summer"));

    // Assert: the refusal counts nowhere
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                """
                {"exchanges":3,"dont_know":1,"verifications":{"pass":2,"warn":1,"fail":1}}
                """));
  }

  // The trail is kept by names: a version of the same name before this one (one the spaces' reset
  // ended, say) left lines under them. The counts read from this version's creation on, which also
  // spares them every month of the trail older than it.
  @Test
  void givenALineReceivedBeforeTheVersionWasBuilt_whenCounted_thenNotCounted() {
    // Arrange: a line under build-lab, the airlock and summer before guest built summer, one after
    String airlock = lab.openedAirlock();
    ingested(exchange(airlock, "summer", Instant.now(), "dont_know", "FAIL"));
    lab.built(guest, form(airlock, "summer"));
    ingested(exchange(airlock, "summer", Instant.now(), "answered", "PASS"));

    // Act
    HttpResponse<String> response = lab.get(guest, countsOf(airlock, "summer"));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                """
                {"exchanges":1,"dont_know":0,"verifications":{"pass":1,"warn":0,"fail":0}}
                """));
  }

  // Counts are what leaves the audit in clear for a builder: what was asked, what was answered and
  // who asked are the askers' and the audit's, never the builder's.
  @Test
  void givenCounts_whenReturned_thenNoQuestionAnswerOrUserInTheJson() {
    // Arrange: eric asked guest's draft about his salary
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    ingested(exchange(airlock, "summer", Instant.now(), "answered", "PASS"));

    // Act
    HttpResponse<String> response = lab.get(guest, countsOf(airlock, "summer"));

    // Assert: exactly the keys of Counts, each a number
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode counts = JSON.readTree(response.body());
    assertThat(counts.propertyNames())
        .containsExactlyInAnyOrder("exchanges", "dont_know", "verifications");
    JsonNode verifications = counts.path("verifications");
    assertThat(verifications.propertyNames()).containsExactlyInAnyOrder("pass", "warn", "fail");
    assertThat(List.of(counts.path("exchanges"), counts.path("dont_know")))
        .allSatisfy(count -> assertThat(count.isNumber()).isTrue());
    assertThat(verifications.valueStream())
        .allSatisfy(count -> assertThat(count.isNumber()).isTrue());
    assertThat(response.body()).doesNotContain(QUESTION, ANSWER, ASKER, "eric");
  }

  // A line the ingest takes is any JSON object naming its version: one whose verifiers are no list
  // still is an exchange, and adds no verdict rather than failing every count of its version.
  @Test
  void givenAnExchangeWhoseLineHoldsNoListOfVerifiers_whenCounted_thenAnExchangeAndNoVerdict() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    Instant now = Instant.now();
    ingested(exchange(airlock, "summer", now, "answered").replace("\"verifiers\":[],", ""));
    ingested(
        exchange(airlock, "summer", now, "answered")
            .replace("\"verifiers\":[]", "\"verifiers\":\"PASS\""));

    // Act
    HttpResponse<String> response = lab.get(guest, countsOf(airlock, "summer"));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                """
                {"exchanges":2,"dont_know":0,"verifications":{"pass":0,"warn":0,"fail":0}}
                """));
  }

  // A version that is not theirs is, to a builder, a version that does not exist: the answers are
  // the same to the letter, so none tells which names others have taken.
  @Test
  void givenAnotherBuildersVersion_whenABuilderAsksItsCounts_then404AndADeveloperGetsThem() {
    // Arrange: guest's draft, asked once; the auditor builds in build-lab too
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    ingested(exchange(airlock, "summer", Instant.now(), "answered", "PASS"));

    // Act
    HttpResponse<String> byAnotherBuilder = lab.get(auditor, countsOf(airlock, "summer"));
    HttpResponse<String> ofNothing = lab.get(auditor, countsOf(airlock, "nothing"));
    HttpResponse<String> byADeveloper = lab.get(jasmine, countsOf(airlock, "summer"));
    HttpResponse<String> byTheAdmin = lab.get(andrew, countsOf(airlock, "summer"));

    // Assert
    assertThat(ofNothing.statusCode()).isEqualTo(404);
    assertThat(byAnotherBuilder.statusCode()).isEqualTo(404);
    assertThat(byAnotherBuilder.body()).isEqualTo(ofNothing.body()).doesNotContain("guest");
    assertThat(List.of(byADeveloper, byTheAdmin))
        .allSatisfy(response -> {
          assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
          assertThat(JSON.readTree(response.body()).path("exchanges").asLong()).isEqualTo(1);
        });
  }

  // The counts are a built version's: on the building routes a developer's version is none.
  @Test
  void givenADevelopersVersion_whenItsCountsAreAsked_then404() {
    // Arrange: v1, which jasmine deployed and opened, was asked
    String airlock = lab.openedAirlock();
    ingested(exchange(airlock, "v1", Instant.now(), "answered", "PASS"));

    // Act
    HttpResponse<String> byItsDeveloper = lab.get(jasmine, countsOf(airlock, "v1"));
    HttpResponse<String> byABuilder = lab.get(guest, countsOf(airlock, "v1"));

    // Assert
    assertThat(List.of(byItsDeveloper, byABuilder))
        .allSatisfy(response -> {
          assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
          assertThat(detail(response)).isEqualTo("unknown version");
        });
  }

  // The space in the path is the one the caller was checked against: a version of another space's
  // airlock is not reached by naming it under one's own.
  @Test
  void givenAVersionOfAnotherSpace_whenItsCountsAreAskedThroughTheCallersSpace_then404() {
    // Arrange: the admin's draft in build-other; jasmine develops build-lab alone
    String airlock = otherSpacesDraft();

    // Act
    HttpResponse<String> byADeveloper = lab.get(jasmine, countsOf(SPACE_ID, airlock, "summer"));
    HttpResponse<String> byItsBuilder = lab.get(andrew, countsOf(SPACE_ID, airlock, "summer"));
    HttpResponse<String> inItsSpace = lab.get(andrew, countsOf(OTHER_SPACE, airlock, "summer"));

    // Assert: not even its own builder reads them through a space it is not in
    assertThat(List.of(byADeveloper, byItsBuilder))
        .allSatisfy(response -> {
          assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
          assertThat(detail(response)).isEqualTo("unknown version");
        });
    assertThat(inItsSpace.statusCode()).as(inItsSpace.body()).isEqualTo(200);
  }

  // The record

  @ParameterizedTest
  @ValueSource(strings = {"jasmine", "andrew", "auditor"})
  void givenTheRecord_whenADeveloperTheAdminOrTheAuditorReadsIt_thenEveryRowOfTheSpace(
      String reader) {
    // Arrange
    String airlock = recorded();

    // Act
    HttpResponse<String> response = lab.get(bearer(reader), RECORD + "?airlock=" + airlock);

    // Assert: newest first, every builder's rows and the opening, which names none; the auditor,
    // who builds in build-lab too, reads them as the auditor
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    List<VersionEvent> rows = events(response);
    assertThat(rows)
        .extracting(VersionEvent::version, VersionEvent::action, VersionEvent::builtBy)
        .containsExactly(
            tuple("summer", Action.STOPPED, GUEST),
            tuple("theirs", Action.BUILT, AUDITOR),
            tuple("summer", Action.BUILT, GUEST),
            tuple("v1", Action.OPENED, null));
    assertThat(rows.getFirst())
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0, null, GUEST, Action.STOPPED, SPACE_ID, airlock, "summer", GUEST, null));
    assertThat(JSON.readTree(response.body()).path(0).propertyNames())
        .containsExactlyInAnyOrder(
            "id", "at", "actor", "action", "space", "airlock", "version", "built_by", "note");
  }

  @Test
  void givenTheRecord_whenABuilderReadsIt_thenOnlyRowsOfTheirOwnVersions() {
    // Arrange
    String airlock = recorded();

    // Act
    HttpResponse<String> ofTheAirlock = lab.get(guest, RECORD + "?airlock=" + airlock);
    HttpResponse<String> ofTheAuditors =
        lab.get(guest, RECORD + "?airlock=" + airlock + "&version=theirs");
    HttpResponse<String> ofTheSpace = lab.get(guest, RECORD);

    // Assert: neither the opening, which names no builder, nor what the auditor built; with no
    // airlock named, too, nothing someone else built
    assertThat(ofTheAirlock.statusCode()).as(ofTheAirlock.body()).isEqualTo(200);
    assertThat(events(ofTheAirlock))
        .extracting(VersionEvent::version, VersionEvent::action)
        .containsExactly(tuple("summer", Action.STOPPED), tuple("summer", Action.BUILT));
    assertThat(events(ofTheAuditors)).isEmpty();
    assertThat(events(ofTheSpace))
        .isNotEmpty()
        .allSatisfy(row -> assertThat(row.builtBy()).isEqualTo(GUEST));
  }

  @Test
  void givenTheRecordOfAnotherSpace_whenRead_thenNotInIt() {
    // Arrange: the admin's draft in build-other, built from the v1 the admin opened there
    String airlock = otherSpacesDraft();

    // Act: build-lab's record by those who read all of it, whole and named by build-other's
    // airlock; build-other's own, by the admin
    List<HttpResponse<String>> whole =
        List.of(jasmine, andrew, auditor).stream().map(reader -> lab.get(reader, RECORD)).toList();
    List<HttpResponse<String>> named =
        List.of(jasmine, andrew, auditor).stream()
            .map(reader -> lab.get(reader, RECORD + "?airlock=" + airlock))
            .toList();
    HttpResponse<String> itsOwn =
        lab.get(andrew, "/v1/spaces/" + OTHER_SPACE + "/build/events?airlock=" + airlock);

    // Assert: the space is always the path's, so naming another space's airlock finds nothing
    assertThat(whole)
        .allSatisfy(response ->
            assertThat(events(response))
                .isNotEmpty()
                .allSatisfy(row -> {
                  assertThat(row.space()).isEqualTo(SPACE_ID);
                  assertThat(row.airlock()).isNotEqualTo(airlock);
                }));
    assertThat(named).allSatisfy(response -> assertThat(events(response)).isEmpty());
    assertThat(events(itsOwn))
        .extracting(VersionEvent::space, VersionEvent::action)
        .containsExactly(tuple(OTHER_SPACE, Action.BUILT), tuple(OTHER_SPACE, Action.OPENED));
  }

  @Test
  void givenTheRecord_whenReadBeforeARow_thenTheRowsOlderThanItAlone() {
    // Arrange
    String airlock = recorded();
    List<VersionEvent> all = events(lab.get(jasmine, RECORD + "?airlock=" + airlock));

    // Act
    HttpResponse<String> older =
        lab.get(jasmine, RECORD + "?airlock=" + airlock + "&before=" + all.get(1).id());

    // Assert
    assertThat(older.statusCode()).as(older.body()).isEqualTo(200);
    assertThat(events(older)).containsExactlyElementsOf(all.subList(2, all.size()));
  }

  // The record outlives the spaces it names: what a space that is gone recorded is still read by
  // those who read every space's, and by nobody else.
  @ParameterizedTest
  @ValueSource(strings = {"andrew", "auditor"})
  void givenTheRecordOfASpaceThatIsGone_whenTheAdminOrTheAuditorReadsIt_thenItsRows(String reader) {
    // Arrange: a row naming a space that does not exist any more
    String gone = "gone-" + unique();
    transactions.executeWithoutResult(
        step -> events.record(GUEST, Action.BUILT, gone, "hr-old", "summer", GUEST, "from v1"));
    String path = "/v1/spaces/" + gone + "/build/events";

    // Act
    HttpResponse<String> response = lab.get(bearer(reader), path);
    HttpResponse<String> byItsBuilder = lab.get(guest, path);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(events(response))
        .extracting(VersionEvent::space, VersionEvent::version, VersionEvent::action)
        .containsExactly(tuple(gone, "summer", Action.BUILT));
    assertThat(byItsBuilder.statusCode()).isEqualTo(403);
  }

  // The check never lets such a caller through as a builder, for who builds is told by e-mail; were
  // one to pass it, a filter left empty would list everyone's rows.
  @Test
  void givenACallerWhoseTokenCarriesNoEmail_whenTheRecordIsRead_thenNoRow() {
    // Arrange: neither the admin nor the auditor, and no e-mail
    String airlock = recorded();
    Jwt token =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .claim("sub", "4f1c-sub")
            .claim("preferred_username", "guest")
            .build();
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(token, List.of()));
    try {

      // Act
      List<VersionEvent> read = record.events(SPACE_ID, airlock, null, null);

      // Assert
      assertThat(read).isEmpty();
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  /**
   * The record of an airlock of its own in build-lab: jasmine opened its v1, guest built summer
   * from it, the auditor, who builds in build-lab too, built theirs, and guest stopped summer.
   */
  private String recorded() {
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.built(auditor, form(airlock, "theirs"));
    lab.stepped(guest, airlock, "summer", "stop", null);
    return airlock;
  }

  /** An airlock of build-other, its v1 opened by the admin, who built the draft summer from it. */
  private String otherSpacesDraft() {
    String airlock = lab.deployedAirlock(OTHER_SPACE, andrew);
    assertThat(lab.setOpened(andrew, OTHER_SPACE, airlock, "v1", true).statusCode()).isEqualTo(200);
    HttpResponse<String> built = lab.build(andrew, OTHER_SPACE, form(airlock, "summer"));
    assertThat(built.statusCode()).as(built.body()).isEqualTo(201);
    return airlock;
  }

  private void ingested(String line) {
    BuildLab.ingested(auditIngestConnector.getLocalPort(), line);
  }

  private static String countsOf(String airlock, String version) {
    return countsOf(SPACE_ID, airlock, version);
  }

  private static String countsOf(String space, String airlock, String version) {
    return versionsOf(space) + "/" + airlock + "/" + version + "/counts";
  }

  private static List<VersionEvent> events(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readValue(response.body(), EVENTS);
  }

  private String bearer(String person) {
    return switch (person) {
      case "guest" -> guest;
      case "jasmine" -> jasmine;
      case "andrew" -> andrew;
      case "auditor" -> auditor;
      default -> throw new IllegalArgumentException(person);
    };
  }
}
