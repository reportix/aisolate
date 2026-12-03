package com.reportix.aisolate.backend.application;

import static com.reportix.aisolate.backend.support.BuildLab.AUDITOR;
import static com.reportix.aisolate.backend.support.BuildLab.BOTH_TOOLS;
import static com.reportix.aisolate.backend.support.BuildLab.GUEST;
import static com.reportix.aisolate.backend.support.BuildLab.PAYSLIPS_GONE;
import static com.reportix.aisolate.backend.support.BuildLab.PROJECT;
import static com.reportix.aisolate.backend.support.BuildLab.SPACE_ID;
import static com.reportix.aisolate.backend.support.BuildLab.detail;
import static com.reportix.aisolate.backend.support.BuildLab.errors;
import static com.reportix.aisolate.backend.support.BuildLab.form;
import static com.reportix.aisolate.backend.support.BuildLab.versionsOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.builder.VersionEvent;
import com.reportix.aisolate.backend.domain.builder.VersionEvents;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.BuildLab;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The steps that move a built version between its states (C3): its builder asks for publication, a
 * developer of the space or the admin approves the request or refuses it, its builder stops and
 * restarts it, and its builder, a developer or the admin withdraws it. jasmine develops build-lab;
 * guest and the auditor build in it; andrew is the admin. Each test builds on an airlock of its
 * own, and what it left running is stopped after it.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=aisolate_publication")
// A database of its own: the model the lab defines for all of AIsolate would reach every other
// class's airlocks.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PublicationIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** What guest writes when asking for publication. */
  private static final String ASKED = "Ready: it answers about summer contracts.";

  /** What a reviewer writes when refusing. */
  private static final String REFUSED = "Shorten the prompt.";

  /** The steps, as their routes name them, each with the verb its refusal says. */
  private static final Map<String, String> VERBS =
      Map.of(
          "ask", "sent for approval",
          "approve", "approved",
          "refuse", "refused",
          "stop", "stopped",
          "restart", "restarted",
          "withdraw", "withdrawn");

  /** The states each step starts from, as C3 lists them. */
  private static final Map<String, List<String>> FROM =
      Map.of(
          "ask", List.of("draft"),
          "approve", List.of("awaiting_approval"),
          "refuse", List.of("awaiting_approval"),
          "stop", List.of("draft", "awaiting_approval"),
          "restart", List.of("stopped"),
          "withdraw", List.of("draft", "awaiting_approval", "published", "stopped"));

  private static final List<String> STATES =
      List.of("draft", "awaiting_approval", "published", "stopped", "withdrawn");

  /** One character Java holds as two: a note is measured in characters, as a prompt is. */
  private static final String TWO_CHARS = Character.toString(0x1F600);

  private static final String AT_THE_DRAFT_LIMIT =
      "you run 3 drafts in this space, the most a builder may (platform.builder.maxDrafts)";

  private static final String AT_THE_PUBLISHED_LIMIT =
      "this airlock has 20 published built versions, the most it may"
          + " (platform.builder.maxPublished)";

  @LocalServerPort int port;
  @Autowired VersionEvents events;
  @Autowired AirlockVersionRepository versions;
  @Autowired AirlockRepository airlocks;
  @Autowired SpaceRepository spaces;
  @Autowired JdbcClient db;
  @Autowired TransactionOperations transactions;

  private final BuildLab lab = new BuildLab(() -> port, () -> db);
  private final String jasmine = lab.jasmine;
  private final String guest = lab.guest;
  private final String auditor = lab.auditor;
  private final String andrew = lab.andrew;

  /** A space where only the admin works: jasmine develops build-lab alone. */
  private static final String OTHER_SPACE = "build-other";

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

  static Stream<Arguments> theTable() {
    List<Arguments> rows = new ArrayList<>();
    // Each step C3 lists, by each caller it names: B is guest, D is jasmine or andrew
    rows.add(row("draft", "ask", "guest", 200, "awaiting_approval", Action.PUBLICATION_ASKED));
    for (String reviewer : List.of("jasmine", "andrew")) {
      rows.add(row("awaiting_approval", "approve", reviewer, 200, "published", Action.APPROVED));
      rows.add(row("awaiting_approval", "refuse", reviewer, 200, "draft", Action.REFUSED));
    }
    rows.add(row("draft", "stop", "guest", 200, "stopped", Action.STOPPED));
    rows.add(row("awaiting_approval", "stop", "guest", 200, "stopped", Action.STOPPED));
    rows.add(row("stopped", "restart", "guest", 200, "draft", Action.RESTARTED));
    for (String before : FROM.get("withdraw")) {
      for (String caller : List.of("guest", "jasmine", "andrew")) {
        rows.add(row(before, "withdraw", caller, 200, "withdrawn", Action.WITHDRAWN));
      }
    }
    // Every state a step does not start from, by the caller who could otherwise take it
    for (String step : VERBS.keySet().stream().sorted().toList()) {
      String caller = List.of("approve", "refuse").contains(step) ? "jasmine" : "guest";
      for (String before : STATES) {
        if (!FROM.get(step).contains(before)) {
          rows.add(row(before, step, caller, 409, before, null));
        }
      }
    }
    // The builder's own steps, by a developer or the admin: a version that is not theirs is one
    // that does not exist, as a save answers them
    for (String step : List.of("ask", "stop", "restart")) {
      for (String caller : List.of("jasmine", "andrew")) {
        String before = FROM.get(step).getFirst();
        rows.add(row(before, step, caller, 404, before, null));
      }
    }
    return rows.stream();
  }

  private static Arguments row(
      String before, String step, String caller, int status, String after, Action event) {
    return arguments(before, step, caller, status, after, event);
  }

  // C3: every listed step by its listed caller goes through and is recorded; every step from a
  // state not listed is 409 and records nothing.
  @ParameterizedTest(name = "{1} by {2} from {0}: {3}, then {4}, recorded {5}")
  @MethodSource("theTable")
  void givenAVersionInAState_whenAStepIsTaken_thenTheStateAndTheEventOfTheTable(
      String before, String step, String caller, int status, String after, Action event) {
    // Arrange: guest's version in the state before, on an airlock of its own
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, before);

    // Act: an approval names what its reviewer read
    HttpResponse<String> response =
        step.equals("approve")
            ? lab.approve(bearer(caller), airlock, "summer")
            : lab.step(bearer(caller), airlock, "summer", step, noteOf(step));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    assertThat(stateOf(airlock, "summer").stored()).isEqualTo(after);
    if (event == null) {
      assertThat(events(airlock, "summer")).isEmpty();
    } else {
      assertThat(JSON.readTree(response.body()).path("state").asString()).isEqualTo(after);
      assertThat(events(airlock, "summer"))
          .singleElement()
          .usingRecursiveComparison()
          .ignoringFields("id", "at")
          .isEqualTo(
              new VersionEvent(
                  0,
                  null,
                  caller + "@example.com",
                  event,
                  SPACE_ID,
                  airlock,
                  "summer",
                  GUEST,
                  noteOf(step)));
    }
    if (status == 409) {
      assertThat(errors(response))
          .containsExactly(
              "state: "
                  + (before.startsWith("a") ? "an " : "a ")
                  + before
                  + " version cannot be "
                  + VERBS.get(step));
    }
  }

  // §8: a builder never approves a version they built. R11: the developers' check is what says so.
  @Test
  void givenARequest_whenItsBuilderWhoIsNoDeveloperApproves_then403() {
    // Arrange: guest builds in build-lab and develops it not
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.stepped(guest, airlock, "summer", "ask", ASKED);

    // Act
    HttpResponse<String> response = lab.approve(guest, airlock, "summer");

    // Assert: refused as anyone who is no developer of the space is, and still a request
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(detail(response))
        .isEqualTo(
            "You are not a developer of space build-lab: ask its admin to add you as Developer.");
    assertThat(stateOf(airlock, "summer")).isEqualTo(Built.State.AWAITING_APPROVAL);
    assertThat(actions(airlock, "summer")).containsExactly(Action.PUBLICATION_ASKED, Action.BUILT);
  }

  // §4: a developer may deploy any version, so they may publish one they built themselves.
  @Test
  void givenARequestByADeveloper_whenThatDeveloperApprovesIt_thenPublished() {
    // Arrange: jasmine develops build-lab and builds there too
    String airlock = lab.openedAirlock();
    lab.built(jasmine, form(airlock, "summer"));
    lab.stepped(jasmine, airlock, "summer", "ask", ASKED);

    // Act
    HttpResponse<String> response = lab.approve(jasmine, airlock, "summer");

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("state").asString()).isEqualTo("published");
    assertThat(events(airlock, "summer").getFirst())
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0,
                null,
                "jasmine@example.com",
                Action.APPROVED,
                SPACE_ID,
                airlock,
                "summer",
                "jasmine@example.com",
                null));
  }

  @ParameterizedTest
  @ValueSource(strings = {"jasmine", "andrew"})
  void
      givenARequest_whenAnotherDeveloperOrTheAdminApproves_thenPublishedTheTestersGoneAndAnApprovedEvent(
          String reviewer) {
    // Arrange: guest's draft, with eric as a tester, sent for approval
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    JsonNode asked = lab.stepped(guest, airlock, "summer", "ask", ASKED);

    // Act
    HttpResponse<String> response = lab.approve(bearer(reviewer), airlock, "summer");

    // Assert: everyone its airlock admits may ask it now, so it names no testers; what its builder
    // wrote stays, and no save was counted
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode published = JSON.readTree(response.body());
    assertThat(published.path("state").asString()).isEqualTo("published");
    assertThat(published.path("testers").isNull()).isTrue();
    assertThat(published.path("publication_note").asString()).isEqualTo(ASKED);
    assertThat(published.path("revision")).isEqualTo(asked.path("revision"));
    Built stored = versions.find(airlock, "summer").orElseThrow().built();
    assertThat(stored.state()).isEqualTo(Built.State.PUBLISHED);
    assertThat(stored.testers()).isNull();
    assertThat(asked.path("testers").valueStream().map(JsonNode::asString))
        .containsExactly(GUEST, "eric@example.com");
    assertThat(events(airlock, "summer").getFirst())
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0,
                null,
                reviewer + "@example.com",
                Action.APPROVED,
                SPACE_ID,
                airlock,
                "summer",
                GUEST,
                null));
  }

  @Test
  void givenARequest_whenRefusedWithoutANote_then400() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.stepped(guest, airlock, "summer", "ask", ASKED);
    String refuse = versionsOf(SPACE_ID) + "/" + airlock + "/summer/refuse";

    // Act: no body, no note, a null one and a blank one
    List<HttpResponse<String>> responses =
        List.of(
            lab.step(jasmine, airlock, "summer", "refuse", null),
            lab.post(jasmine, refuse, "{}"),
            lab.post(jasmine, refuse, "{\"note\":null}"),
            lab.post(jasmine, refuse, "{\"note\":\" \\n \"}"));

    // Assert: a refusal says why, or it is none
    assertThat(responses)
        .allSatisfy(response -> {
          assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
          assertThat(errors(response)).containsExactly("note: required");
        });
    assertThat(stateOf(airlock, "summer")).isEqualTo(Built.State.AWAITING_APPROVAL);
    assertThat(actions(airlock, "summer")).containsExactly(Action.PUBLICATION_ASKED, Action.BUILT);
  }

  @Test
  void givenARequest_whenRefusedWithANote_thenDraftAgainWithTheNoteAndARefusedEventCarryingIt() {
    // Arrange: a request whose draft has run for three days
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.stepped(guest, airlock, "summer", "ask", ASKED);
    ranForThreeDays(airlock, "summer");

    // Act
    HttpResponse<String> response = lab.step(jasmine, airlock, "summer", "refuse", REFUSED);

    // Assert: its builder's again, with the reviewer's note beside their own, its testers kept,
    // and running from now: its idle days count from the refusal
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode refused = JSON.readTree(response.body());
    assertThat(refused.path("state").asString()).isEqualTo("draft");
    assertThat(refused.path("review_note").asString()).isEqualTo(REFUSED);
    assertThat(refused.path("publication_note").asString()).isEqualTo(ASKED);
    assertThat(refused.path("testers").valueStream().map(JsonNode::asString))
        .containsExactly(GUEST, "eric@example.com");
    assertThat(versions.find(airlock, "summer").orElseThrow().built().runningSince())
        .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    assertThat(events(airlock, "summer").getFirst())
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0,
                null,
                "jasmine@example.com",
                Action.REFUSED,
                SPACE_ID,
                airlock,
                "summer",
                GUEST,
                REFUSED));
    // A draft again: its builder saves it
    assertThat(lab.save(guest, form(airlock, "summer"), null).statusCode()).isEqualTo(200);
  }

  // A new request starts without a review, and a note left out is none.
  @Test
  void givenARefusedRequest_whenItsBuilderAsksAgainWithoutANote_thenNeitherNoteIsLeft() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.stepped(guest, airlock, "summer", "ask", ASKED);
    lab.stepped(jasmine, airlock, "summer", "refuse", REFUSED);

    // Act: as the AIsolate UI sends an empty note
    HttpResponse<String> response =
        lab.post(guest, versionsOf(SPACE_ID) + "/" + airlock + "/summer/ask", "{\"note\":\"\"}");

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode asked = JSON.readTree(response.body());
    assertThat(asked.path("state").asString()).isEqualTo("awaiting_approval");
    assertThat(asked.path("publication_note").isNull()).isTrue();
    assertThat(asked.path("review_note").isNull()).isTrue();
    assertThat(events(airlock, "summer").getFirst())
        .satisfies(event -> {
          assertThat(event.action()).isEqualTo(Action.PUBLICATION_ASKED);
          assertThat(event.note()).isNull();
        });
  }

  @Test
  void givenTwentyPublishedBuiltVersionsOfAnAirlock_whenOneMoreIsApproved_then409NamingTheLimit() {
    // Arrange: 19 published, one of them Invalid, which counts as well; and two requests. Not
    // counted: v1, which is a developer's version, and a version another airlock published
    String airlock = lab.openedAirlock();
    for (int i = 1; i <= 19; i++) {
      lab.builtRow(airlock, "live-" + i, "v1", GUEST, "published");
    }
    lab.setInvalid(airlock, "live-1", PAYSLIPS_GONE);
    String elsewhere = lab.openedAirlock();
    lab.builtRow(elsewhere, "live", "v1", GUEST, "published");
    lab.builtRow(airlock, "twentieth", "v1", GUEST, "awaiting_approval");
    lab.builtRow(airlock, "one-more", "v1", AUDITOR, "awaiting_approval");

    // Act
    HttpResponse<String> twentieth = lab.approve(jasmine, airlock, "twentieth");
    HttpResponse<String> oneMore = lab.approve(jasmine, airlock, "one-more");

    // Assert
    assertThat(twentieth.statusCode()).as(twentieth.body()).isEqualTo(200);
    assertThat(oneMore.statusCode()).as(oneMore.body()).isEqualTo(409);
    assertThat(detail(oneMore)).isEqualTo(AT_THE_PUBLISHED_LIMIT);
    assertThat(stateOf(airlock, "one-more")).isEqualTo(Built.State.AWAITING_APPROVAL);
    assertThat(events(airlock, "one-more")).isEmpty();
  }

  @Test
  void givenAStoppedVersion_whenRestartedAtTheDraftLimit_then409() {
    // Arrange: guest's version stopped after three days of running, and three drafts guest runs,
    // one of them a request
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "paused", "v1", GUEST, "stopped");
    ranForThreeDays(airlock, "paused");
    lab.built(guest, form(airlock, "one"));
    lab.built(guest, form(airlock, "two"));
    lab.built(guest, form(airlock, "three"));
    lab.stepped(guest, airlock, "two", "ask", null);

    // Act: at the limit; then again once one of the three was stopped
    HttpResponse<String> atTheLimit = lab.step(guest, airlock, "paused", "restart", null);
    Built atTheLimitStored = versions.find(airlock, "paused").orElseThrow().built();
    lab.stepped(guest, airlock, "three", "stop", null);
    HttpResponse<String> afterOneStopped = lab.step(guest, airlock, "paused", "restart", null);

    // Assert: the limit build checks, with nothing changed or recorded; a stopped one frees a
    // place, and the restart runs from now: its idle days count from it (C3)
    assertThat(atTheLimit.statusCode()).as(atTheLimit.body()).isEqualTo(409);
    assertThat(detail(atTheLimit)).isEqualTo(AT_THE_DRAFT_LIMIT);
    assertThat(atTheLimitStored.state()).isEqualTo(Built.State.STOPPED);
    assertThat(atTheLimitStored.runningSince()).isBefore(Instant.now().minus(2, ChronoUnit.DAYS));
    assertThat(afterOneStopped.statusCode()).as(afterOneStopped.body()).isEqualTo(200);
    assertThat(versions.find(airlock, "paused").orElseThrow().built().runningSince())
        .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    assertThat(actions(airlock, "paused")).containsExactly(Action.RESTARTED);
  }

  static Stream<Arguments> whatChangedWhileItWasStopped() {
    return Stream.of(
        arguments(named("a tool it chose is gone from v1", "tool"), PAYSLIPS_GONE),
        arguments(
            named("v1 took the id of the model it chose for a model of its own", "model"),
            "llm: qwen is v1's own model"));
  }

  // R9: a stopped version cannot be edited, so it comes back to be repaired; a deploy does not
  // check a stopped version, so the restart is where it is found.
  @ParameterizedTest
  @MethodSource("whatChangedWhileItWasStopped")
  void givenAStoppedVersionThatNoLongerFits_whenRestarted_thenDraftAndInvalidWithBothEvents(
      String change, String reason) {
    // Arrange: guest's draft answering with qwen and choosing both tools, stopped; then v1
    // deployed again
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS));
    lab.stepped(guest, airlock, "summer", "stop", null);
    HttpResponse<String> deployed =
        change.equals("tool")
            ? lab.deployWithoutPayslips(airlock, jasmine)
            : lab.deploy(SPACE_ID, PROJECT.formatted(airlock, "v1", "granite", "qwen"), jasmine);
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    String reasonWhileStopped =
        versions.find(airlock, "summer").orElseThrow().built().invalidReason();

    // Act
    HttpResponse<String> response = lab.step(guest, airlock, "summer", "restart", null);

    // Assert: a draft again, Invalid for what is wrong now, and both recorded, the restart first
    assertThat(reasonWhileStopped).isNull();
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode restarted = JSON.readTree(response.body());
    assertThat(restarted.path("state").asString()).isEqualTo("draft");
    assertThat(restarted.path("invalid_reason").asString()).isEqualTo(reason);
    assertThat(actions(airlock, "summer"))
        .containsExactly(Action.INVALID, Action.RESTARTED, Action.STOPPED, Action.BUILT);
    assertThat(events(airlock, "summer").getFirst())
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0, null, GUEST, Action.INVALID, SPACE_ID, airlock, "summer", GUEST, reason));
    // Its builder repairs it by saving what fits: one of v1's tools, and a model the airlock
    // defines
    HttpResponse<String> repaired =
        lab.save(guest, form(airlock, "summer").withLlm("granite"), null);
    assertThat(repaired.statusCode()).as(repaired.body()).isEqualTo(200);
    assertThat(JSON.readTree(repaired.body()).path("invalid_reason").isNull()).isTrue();
  }

  @Test
  void
      givenAStoppedVersionThatWasInvalidAndFitsNow_whenRestarted_thenDraftAndRepairedWithBothEvents() {
    // Arrange: guest's draft choosing both tools, made Invalid by a deploy and stopped so; then
    // v1 deployed with both tools again, which does not check a stopped version
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS));
    assertThat(lab.deployWithoutPayslips(airlock, jasmine).statusCode()).isEqualTo(200);
    lab.stepped(guest, airlock, "summer", "stop", null);
    lab.deployed(SPACE_ID, airlock, "v1", jasmine);
    String reasonWhileStopped =
        versions.find(airlock, "summer").orElseThrow().built().invalidReason();

    // Act
    HttpResponse<String> response = lab.step(guest, airlock, "summer", "restart", null);

    // Assert
    assertThat(reasonWhileStopped).isEqualTo(PAYSLIPS_GONE);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("invalid_reason").isNull()).isTrue();
    assertThat(actions(airlock, "summer"))
        .containsExactly(
            Action.REPAIRED, Action.RESTARTED, Action.STOPPED, Action.INVALID, Action.BUILT);
    assertThat(events(airlock, "summer").getFirst().actor()).isEqualTo(GUEST);
  }

  // A version that is not theirs is, to a builder, a version that does not exist: the answers are
  // the same to the letter, so none tells which names others have taken.
  @Test
  void givenAVersionOfAnotherBuilder_whenABuilderStopsRestartsAsksOrWithdrawsIt_then404() {
    // Arrange: guest's draft and guest's stopped version; the auditor builds in the same space
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.builtRow(airlock, "paused", "v1", GUEST, "stopped");

    // Act
    List<HttpResponse<String>> responses =
        List.of(
            lab.step(auditor, airlock, "summer", "ask", ASKED),
            lab.step(auditor, airlock, "summer", "stop", null),
            lab.step(auditor, airlock, "summer", "withdraw", null),
            lab.step(auditor, airlock, "paused", "restart", null));
    HttpResponse<String> none = lab.step(auditor, airlock, "nothing", "stop", null);

    // Assert
    assertThat(none.statusCode()).isEqualTo(404);
    assertThat(responses)
        .allSatisfy(response -> {
          assertThat(response.statusCode()).isEqualTo(404);
          assertThat(response.body()).isEqualTo(none.body()).doesNotContain("guest");
        });
    assertThat(stateOf(airlock, "summer")).isEqualTo(Built.State.DRAFT);
    assertThat(stateOf(airlock, "paused")).isEqualTo(Built.State.STOPPED);
    assertThat(actions(airlock, "summer")).containsExactly(Action.BUILT);
    assertThat(events(airlock, "paused")).isEmpty();
  }

  // The space in the path is the one the caller was checked against: no step reaches a version of
  // another space's airlock by naming it under one's own. A developer of build-lab would otherwise
  // refuse or withdraw what build-other's people built, and a builder's own steps would count their
  // drafts in the wrong space.
  @Test
  void givenVersionsOfAnotherSpace_whenEachStepReachesThemThroughTheCallersSpace_then404() {
    // Arrange: build-other's airlock, opened by the admin, who builds a draft there and asks for
    // its publication; beside it, the admin's versions in the state each other step starts from
    String airlock = lab.deployedAirlock(OTHER_SPACE, andrew);
    assertThat(lab.setOpened(andrew, OTHER_SPACE, airlock, "v1", true).statusCode()).isEqualTo(200);
    HttpResponse<String> built = lab.build(andrew, OTHER_SPACE, form(airlock, "summer"));
    assertThat(built.statusCode()).as(built.body()).isEqualTo(201);
    HttpResponse<String> asked = lab.step(andrew, OTHER_SPACE, airlock, "summer", "ask", ASKED);
    assertThat(asked.statusCode()).as(asked.body()).isEqualTo(200);
    String admin = "andrew@example.com";
    lab.builtRow(airlock, "to-refuse", "v1", admin, "awaiting_approval");
    lab.builtRow(airlock, "to-withdraw", "v1", admin, "published");
    lab.builtRow(airlock, "to-stop", "v1", admin, "draft");
    lab.builtRow(airlock, "to-restart", "v1", admin, "stopped");
    lab.builtRow(airlock, "to-ask", "v1", admin, "draft");
    Map<String, Built.State> before =
        Map.of(
            "summer", Built.State.AWAITING_APPROVAL,
            "to-refuse", Built.State.AWAITING_APPROVAL,
            "to-withdraw", Built.State.PUBLISHED,
            "to-stop", Built.State.DRAFT,
            "to-restart", Built.State.STOPPED,
            "to-ask", Built.State.DRAFT);

    // Act: through build-lab, which jasmine develops: she approves with what the admin's own
    // reading names, refuses and withdraws; the admin, their builder, stops, restarts and asks
    List<HttpResponse<String>> responses =
        List.of(
            lab.approve(jasmine, SPACE_ID, airlock, "summer", JSON.readTree(asked.body())),
            lab.step(jasmine, SPACE_ID, airlock, "to-refuse", "refuse", REFUSED),
            lab.step(jasmine, SPACE_ID, airlock, "to-withdraw", "withdraw", null),
            lab.step(andrew, SPACE_ID, airlock, "to-stop", "stop", null),
            lab.step(andrew, SPACE_ID, airlock, "to-restart", "restart", null),
            lab.step(andrew, SPACE_ID, airlock, "to-ask", "ask", ASKED));

    // Assert: each one the 404 of a version that does not exist, nothing changed, and nothing
    // recorded but the admin's own steps in build-other
    assertThat(responses)
        .allSatisfy(response -> {
          assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
          assertThat(detail(response)).isEqualTo("unknown version");
        });
    before.forEach(
        (version, state) -> assertThat(stateOf(airlock, version)).as(version).isEqualTo(state));
    assertThat(events.list(null, airlock, null, null, null))
        .extracting(VersionEvent::space, VersionEvent::version, VersionEvent::action)
        .containsExactly(
            tuple(OTHER_SPACE, "summer", Action.PUBLICATION_ASKED),
            tuple(OTHER_SPACE, "summer", Action.BUILT),
            tuple(OTHER_SPACE, "v1", Action.OPENED));
  }

  // §8, and Review Focus 5: a developer withdraws what a builder can no longer reach.
  @ParameterizedTest
  @ValueSource(strings = {"guest", "jasmine", "andrew"})
  void givenAPublishedVersion_whenItsBuilderADeveloperOrTheAdminWithdraws_thenWithdrawn(
      String caller) {
    // Arrange: published through the steps
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.stepped(guest, airlock, "summer", "ask", ASKED);
    assertThat(lab.approve(jasmine, airlock, "summer").statusCode()).isEqualTo(200);

    // Act
    HttpResponse<String> response = lab.step(bearer(caller), airlock, "summer", "withdraw", null);

    // Assert: kept for the record, in a state nothing leaves
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("state").asString()).isEqualTo("withdrawn");
    assertThat(stateOf(airlock, "summer")).isEqualTo(Built.State.WITHDRAWN);
    assertThat(events(airlock, "summer").getFirst())
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0,
                null,
                caller + "@example.com",
                Action.WITHDRAWN,
                SPACE_ID,
                airlock,
                "summer",
                GUEST,
                null));
  }

  // §6.3: to change a published version its builder builds a new draft from it, which needs an
  // approval of its own.
  @Test
  void
      givenAPublishedVersion_whenItsBuilderBuildsFromIt_thenANewDraftFollowingTheSameOpenedVersion() {
    // Arrange: published through the steps
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.stepped(guest, airlock, "summer", "ask", ASKED);
    assertThat(lab.approve(jasmine, airlock, "summer").statusCode()).isEqualTo(200);

    // Act: what the published version holds, as the AIsolate UI copies it into the form
    HttpResponse<String> response =
        lab.build(guest, SPACE_ID, form(airlock, "autumn").withFrom("summer"));

    // Assert: it follows v1, never the published version, which runs on as it was
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    JsonNode draft = JSON.readTree(response.body());
    assertThat(draft.path("built_from").asString()).isEqualTo("v1");
    assertThat(draft.path("state").asString()).isEqualTo("draft");
    assertThat(draft.path("prompt").asString()).isEqualTo("You answer about summer contracts.");
    assertThat(events(airlock, "autumn"))
        .extracting(VersionEvent::note)
        .containsExactly("from summer");
    assertThat(stateOf(airlock, "summer")).isEqualTo(Built.State.PUBLISHED);
  }

  @Test
  void givenANoteOf2001Characters_whenAskedOrRefused_then400() {
    // Arrange: guest's draft and guest's request
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.builtRow(airlock, "asked", "v1", GUEST, "awaiting_approval");
    String tooLong = "x".repeat(2001);

    // Act: one character too many; then the most, each character held by Java as two
    HttpResponse<String> asked = lab.step(guest, airlock, "summer", "ask", tooLong);
    HttpResponse<String> refused = lab.step(jasmine, airlock, "asked", "refuse", tooLong);
    HttpResponse<String> theMost =
        lab.step(guest, airlock, "summer", "ask", TWO_CHARS.repeat(2000));

    // Assert: counted in characters, as the prompt's limit is
    assertThat(List.of(asked, refused))
        .allSatisfy(response -> {
          assertThat(response.statusCode()).isEqualTo(400);
          assertThat(errors(response)).containsExactly("note: at most 2000 characters, not 2001");
        });
    assertThat(stateOf(airlock, "asked")).isEqualTo(Built.State.AWAITING_APPROVAL);
    assertThat(events(airlock, "asked")).isEmpty();
    assertThat(theMost.statusCode()).as(theMost.body()).isEqualTo(200);
    assertThat(JSON.readTree(theMost.body()).path("publication_note").asString())
        .isEqualTo(TWO_CHARS.repeat(2000));
  }

  // PostgreSQL stores no U+0000 in a text: before the note refused it, the step failed as a 500.
  @Test
  void givenANoteHoldingTheNullCharacter_whenAskedOrRefused_then400NamingTheNote() {
    // Arrange: guest's draft and guest's request
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.builtRow(airlock, "asked", "v1", GUEST, "awaiting_approval");
    String held = "Ready." + Character.toString(0x0000);

    // Act
    HttpResponse<String> asked = lab.step(guest, airlock, "summer", "ask", held);
    HttpResponse<String> refused = lab.step(jasmine, airlock, "asked", "refuse", held);

    // Assert: refused by the field, and neither step taken
    assertThat(List.of(asked, refused))
        .allSatisfy(response -> {
          assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
          assertThat(errors(response))
              .containsExactly("note: holds U+0000, a character AIsolate does not take: remove it");
        });
    assertThat(stateOf(airlock, "summer")).isEqualTo(Built.State.DRAFT);
    assertThat(stateOf(airlock, "asked")).isEqualTo(Built.State.AWAITING_APPROVAL);
    assertThat(events(airlock, "asked")).isEmpty();
  }

  // Review Focus 3. The reviewer must not let go live a version that runs nothing, and refusing it
  // is how it returns to its builder, who alone can repair it.
  @Test
  void
      givenARequestMadeInvalidByADeploy_whenApproved_then409AndWhenRefusedThenItsBuilderCanRepairIt() {
    // Arrange: guest's request choosing both tools; then a deploy takes export_payslips away
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS));
    lab.stepped(guest, airlock, "summer", "ask", ASKED);
    assertThat(lab.deployWithoutPayslips(airlock, jasmine).statusCode()).isEqualTo(200);

    // Act
    HttpResponse<String> approved = lab.approve(jasmine, airlock, "summer");
    HttpResponse<String> refused = lab.step(jasmine, airlock, "summer", "refuse", REFUSED);
    HttpResponse<String> saved = lab.save(guest, form(airlock, "summer"), null);

    // Assert: not approved; refused, it is a draft that is still Invalid; saved without the tool
    // that is gone, it is repaired
    assertThat(approved.statusCode()).as(approved.body()).isEqualTo(409);
    assertThat(errors(approved)).containsExactly("state: an Invalid version cannot be approved");
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(200);
    JsonNode returned = JSON.readTree(refused.body());
    assertThat(returned.path("state").asString()).isEqualTo("draft");
    assertThat(returned.path("invalid_reason").asString()).isEqualTo(PAYSLIPS_GONE);
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(JSON.readTree(saved.body()).path("invalid_reason").isNull()).isTrue();
    assertThat(actions(airlock, "summer"))
        .containsExactly(
            Action.REPAIRED,
            Action.REFUSED,
            Action.INVALID,
            Action.PUBLICATION_ASKED,
            Action.BUILT);
  }

  // §8: who lets a draft go live is who read it. Its builder alone can put another prompt under
  // review by stopping the request, restarting it, saving and asking again: an approval of what was
  // read before must not publish what was saved since.
  @Test
  void
      givenARequestSavedAgainSinceTheReviewerReadIt_whenApproved_then409AndStillAwaitingApproval() {
    // Arrange: the reviewer reads the request; then its builder saves another prompt and asks again
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.stepped(guest, airlock, "summer", "ask", ASKED);
    JsonNode read = JSON.readTree(lab.read(jasmine, airlock, "summer").body());
    lab.stepped(guest, airlock, "summer", "stop", null);
    lab.stepped(guest, airlock, "summer", "restart", null);
    HttpResponse<String> saved =
        lab.save(guest, form(airlock, "summer").withPrompt("You answer about anything."), null);
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    lab.stepped(guest, airlock, "summer", "ask", ASKED);

    // Act: with what the reviewer read; then with what they read now
    HttpResponse<String> stale = lab.approve(jasmine, airlock, "summer", read);
    Built afterTheStaleApproval = versions.find(airlock, "summer").orElseThrow().built();
    List<Action> recordedThen = actions(airlock, "summer");
    HttpResponse<String> reread = lab.approve(jasmine, airlock, "summer");

    // Assert: refused as a stale save is, with nothing changed or recorded
    assertThat(stale.statusCode()).as(stale.body()).isEqualTo(409);
    assertThat(errors(stale))
        .containsExactly(
            "updated_at: Saved by someone else since you opened it; reload it and save again.");
    assertThat(afterTheStaleApproval.state()).isEqualTo(Built.State.AWAITING_APPROVAL);
    assertThat(afterTheStaleApproval.testers()).containsExactly(GUEST, "eric@example.com");
    assertThat(recordedThen)
        .doesNotContain(Action.APPROVED)
        .first()
        .isEqualTo(Action.PUBLICATION_ASKED);
    assertThat(reread.statusCode()).as(reread.body()).isEqualTo(200);
    JsonNode published = JSON.readTree(reread.body());
    assertThat(published.path("state").asString()).isEqualTo("published");
    assertThat(published.path("prompt").asString()).isEqualTo("You answer about anything.");
  }

  @Test
  void givenARequest_whenApprovedWithoutIfMatch_then400() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.stepped(guest, airlock, "summer", "ask", ASKED);

    // Act
    HttpResponse<String> response = lab.approve(jasmine, airlock, "summer", null);

    // Assert: what is approved must not depend on the client remembering to say what it read
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly("If-Match: required, the updated_at the request was read at");
    assertThat(stateOf(airlock, "summer")).isEqualTo(Built.State.AWAITING_APPROVAL);
    assertThat(actions(airlock, "summer")).containsExactly(Action.PUBLICATION_ASKED, Action.BUILT);
  }

  // A step is no save: what was read is what is published when no save came between.
  @Test
  void
      givenARequestRefusedAndAskedAgainUnchanged_whenApprovedWithWhatWasReadBefore_thenPublished() {
    // Arrange: the reviewer reads the request and refuses it; its builder asks again unchanged
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.stepped(guest, airlock, "summer", "ask", ASKED);
    JsonNode read = JSON.readTree(lab.read(jasmine, airlock, "summer").body());
    lab.stepped(jasmine, airlock, "summer", "refuse", REFUSED);
    lab.stepped(guest, airlock, "summer", "ask", ASKED);

    // Act
    HttpResponse<String> response = lab.approve(jasmine, airlock, "summer", read);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode published = JSON.readTree(response.body());
    assertThat(published.path("state").asString()).isEqualTo("published");
    assertThat(published.path("prompt").asString()).isEqualTo(read.path("prompt").asString());
  }

  // An Invalid version runs nothing: it cannot be sent for approval, and its builder may still
  // stop it and withdraw it.
  @Test
  void givenAnInvalidDraft_whenItsBuilderAsksStopsAndWithdrawsIt_thenOnlyTheRequestIsRefused() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.setInvalid(airlock, "summer", PAYSLIPS_GONE);

    // Act
    HttpResponse<String> asked = lab.step(guest, airlock, "summer", "ask", ASKED);
    HttpResponse<String> stopped = lab.step(guest, airlock, "summer", "stop", null);
    HttpResponse<String> withdrawn = lab.step(guest, airlock, "summer", "withdraw", null);

    // Assert
    assertThat(asked.statusCode()).as(asked.body()).isEqualTo(409);
    assertThat(errors(asked))
        .containsExactly("state: an Invalid version cannot be sent for approval");
    assertThat(stopped.statusCode()).as(stopped.body()).isEqualTo(200);
    assertThat(withdrawn.statusCode()).as(withdrawn.body()).isEqualTo(200);
    assertThat(actions(airlock, "summer"))
        .containsExactly(Action.WITHDRAWN, Action.STOPPED, Action.BUILT);
  }

  // The limit holds when two approvals come at once: each counts the published versions with the
  // airlock's row held, so the second counts what the first published.
  @Test
  void
      givenRoomForOneMorePublishedVersion_whenTwoRequestsAreApprovedAtOnce_thenExactlyOneIsPublished()
          throws Exception {
    // Arrange: 19 published and two requests
    String airlock = lab.openedAirlock();
    for (int i = 1; i <= 19; i++) {
      lab.builtRow(airlock, "live-" + i, "v1", GUEST, "published");
    }
    lab.builtRow(airlock, "one", "v1", GUEST, "awaiting_approval");
    lab.builtRow(airlock, "two", "v1", AUDITOR, "awaiting_approval");
    List<Future<HttpResponse<String>>> approvals = new ArrayList<>();
    try (ExecutorService reviewers = Executors.newFixedThreadPool(2)) {

      // Act: the airlock's row is held here, so both approvals wait for it before they count;
      // released, one counts after the other committed. Were the count not behind that lock,
      // neither would wait, and this would fail
      transactions.executeWithoutResult(held -> {
        airlocks.lock(SPACE_ID, airlock);
        approvals.add(reviewers.submit(() -> lab.approve(jasmine, airlock, "one")));
        approvals.add(reviewers.submit(() -> lab.approve(andrew, airlock, "two")));
        lab.awaitWaitingForARow(2);
      });
      List<HttpResponse<String>> answers = List.of(approvals.get(0).get(), approvals.get(1).get());

      // Assert: one published, one refused at the limit, 20 published in all
      assertThat(answers).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
      assertThat(answers)
          .filteredOn(answer -> answer.statusCode() == 409)
          .singleElement()
          .satisfies(refusal -> assertThat(detail(refusal)).isEqualTo(AT_THE_PUBLISHED_LIMIT));
      assertThat(versions.list(airlock))
          .filteredOn(row -> row.built() != null)
          .filteredOn(row -> row.built().state() == Built.State.PUBLISHED)
          .hasSize(20);
    }
  }

  // The limit holds when two restarts come at once: each counts its builder's drafts with the
  // space's row held, as a build does, so the second counts what the first restarted.
  @Test
  void
      givenRoomForOneMoreDraft_whenItsBuilderRestartsTwoStoppedVersionsAtOnce_thenExactlyOneRestarts()
          throws Exception {
    // Arrange: guest runs two drafts and has two stopped versions
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "one"));
    lab.built(guest, form(airlock, "two"));
    lab.builtRow(airlock, "paused-a", "v1", GUEST, "stopped");
    lab.builtRow(airlock, "paused-b", "v1", GUEST, "stopped");
    List<Future<HttpResponse<String>>> restarts = new ArrayList<>();
    try (ExecutorService builders = Executors.newFixedThreadPool(2)) {

      // Act: the space's row is held here, so both restarts wait for it before they count
      transactions.executeWithoutResult(held -> {
        spaces.lock(SPACE_ID);
        restarts.add(builders.submit(() -> lab.step(guest, airlock, "paused-a", "restart", null)));
        restarts.add(builders.submit(() -> lab.step(guest, airlock, "paused-b", "restart", null)));
        lab.awaitWaitingForARow(2);
      });
      List<HttpResponse<String>> answers = List.of(restarts.get(0).get(), restarts.get(1).get());

      // Assert: one restarted, one refused at the limit, three drafts run
      assertThat(answers).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
      assertThat(answers)
          .filteredOn(answer -> answer.statusCode() == 409)
          .singleElement()
          .satisfies(refusal -> assertThat(detail(refusal)).isEqualTo(AT_THE_DRAFT_LIMIT));
      assertThat(versions.countRunningDrafts(SPACE_ID, GUEST)).isEqualTo(3);
    }
  }

  private String bearer(String person) {
    return switch (person) {
      case "guest" -> guest;
      case "jasmine" -> jasmine;
      case "andrew" -> andrew;
      default -> throw new IllegalArgumentException(person);
    };
  }

  /** The note a step of the table sends: a request's and a refusal's; null for the others. */
  private static String noteOf(String step) {
    return switch (step) {
      case "ask" -> ASKED;
      case "refuse" -> REFUSED;
      default -> null;
    };
  }

  /** Backdates when the version started running, as three days of running would leave it. */
  private void ranForThreeDays(String airlock, String version) {
    db.sql(
            "UPDATE airlock_versions SET running_since = now() - interval '3 days' WHERE"
                + " airlock_id = ? AND version = ?")
        .params(airlock, version)
        .update();
  }

  private Built.State stateOf(String airlock, String version) {
    return versions.find(airlock, version).orElseThrow().built().state();
  }

  /** The record of a version of the airlock in build-lab, newest first. */
  private List<VersionEvent> events(String airlock, String version) {
    return events.list(SPACE_ID, airlock, version, null, null);
  }

  private List<Action> actions(String airlock, String version) {
    return events(airlock, version).stream().map(VersionEvent::action).toList();
  }
}
