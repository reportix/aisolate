package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.ConflictException;
import com.reportix.aisolate.backend.domain.builder.BuildFormDTO;
import com.reportix.aisolate.backend.domain.builder.BuildService;
import com.reportix.aisolate.backend.domain.builder.BuiltVersionDTO;
import com.reportix.aisolate.backend.domain.builder.VersionEvent;
import com.reportix.aisolate.backend.domain.builder.VersionEvents;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.infrastructure.builder.BuilderProperties;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.config.Names;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import com.reportix.aisolate.plugins.testing.PluginJars;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A developer opens a deployed version for building and closes it again; a builder of the space
 * reads what an opened version offers, builds a draft from it, saves it, lists and reads what was
 * built. jasmine develops build-lab; guest and the auditor build in it. Each test creates and
 * deploys an airlock of its own, and what it left running is stopped after it, so none stands on
 * what another left.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=builders")
// For the callers no sign-in gives: a token without an e-mail, an e-mail written in capitals.
@AutoConfigureMockMvc
// A database of its own: the model defined here for all of AIsolate would reach every other
// class's airlocks.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BuildIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String SPACE_ID = "build-lab";

  private static final String SPACE = "/v1/spaces/" + SPACE_ID;

  private static final String OPENED = SPACE + "/build/opened";

  private static final String GUEST = "guest@example.com";
  private static final String AUDITOR = "auditor@example.com";

  /** The space of the forms that break a rule, and what stands in it for them to name. */
  private static final String RULES_SPACE = "build-rules";

  private static final String RULES = "rules-hr";
  private static final String RULES_PAY = "rules-pay";
  private static final String RULES_FAR = "rules-far";

  private static final String NOT_OPENED = " opened for building";

  private static final String UNCHANGED =
      "updated_at: Saved by someone else since you opened it; reload it and save again.";

  private static final String BUILT_ELSEWHERE =
      "version: a built version is changed on the Build page";

  private static final String DATA_SOURCE =
      """
      "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/hr",
                       "secret_ref":"%s-ds-acme-hr-abc123"}]
      """;

  /** A space with its developer, its builders, a granite of its own and the tools' data source. */
  private static final String A_SPACE =
      """
      {"id":"%1$s","name":"%1$s",
       "developers":["jasmine@example.com"],"builders":[%2$s],
       "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"}],
      """;

  /** Three tools: the HR plugin's two and the payroll plugin's one, all reading acme_hr. */
  private static final byte[] CODE =
      PluginJars.buildJar(PluginJars.compile(PluginJars.HR_TOOLS, PluginJars.PAYROLL_TOOLS));

  /**
   * A version of an airlock: it lists two of the three tools its code publishes, answers with the
   * model the third argument names and defines a model for itself alone under the id the fourth
   * names.
   */
  private static final String PROJECT =
      """
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: %1$s-%2$s}
      spec:
        airlock: %1$s
        version: %2$s
        description: Answers HR questions.
        llm: %3$s
        prompt: You are the HR assistant.
        tools: [read_records, export_payslips]
        llms:
          - {id: %4$s, provider: ollama, url: "http://ollama:11434", model: "mistral-small3.2"}
      """;

  /** The airlock's own models: qwen, and a granite of its own before the space's. */
  private static final String AIRLOCK =
      """
      {"id":"%s","name":"HR assistant",
       "llms":[{"id":"qwen","provider":"ollama","url":"http://ollama:11434","model":"qwen3.6:27b-q4_K_M"},
               {"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:3b"}]}
      """;

  /** What a built row holds as its definition: a model, a prompt, a tool, nothing of its own. */
  private static final String DEFINITION =
      """
      {"llm":"qwen","prompt":"You answer about contracts.","tools":["read_records"],
       "context_preparators":[],"memory_handlers":[],"verifiers":[],"llms":[]}
      """;

  private final String jasmine = Tokens.forOperator("jasmine", "password");
  private final String guest = Tokens.forOperator("guest", "password");
  private final String auditor = Tokens.forOperator("auditor", "password");
  private final String andrew = Tokens.forOperator("andrew", "password");

  @LocalServerPort int port;
  @Autowired VersionEvents events;
  @Autowired AirlockVersionRepository versions;
  @Autowired JdbcClient db;
  @Autowired MockMvc mvc;
  @Autowired ApplicationContext context;

  /**
   * The admin's part: a model for all of AIsolate, the space with its developer, its two builders,
   * a granite of its own, a model no airlock of it defines and the data source the tools read, and
   * a second space jasmine does not develop. Then what the forms that break a rule name.
   */
  @BeforeAll
  void createTheSpaces() {
    created(
        andrew,
        "/v1/llms",
        """
        {"id":"oss","provider":"ollama","url":"http://ollama:11434","model":"gpt-oss:20b"}
        """);
    created(
        andrew,
        "/v1/spaces",
        """
        {"id":"build-lab","name":"Build lab",
         "developers":["jasmine@example.com"],
         "builders":["guest@example.com","auditor@example.com"],
         "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"},
                 {"id":"gemma","provider":"ollama","url":"http://ollama:11434","model":"gemma3:4b"}],
        """
            + DATA_SOURCE.formatted(SPACE_ID)
            + "}");
    created(
        andrew,
        "/v1/spaces",
        """
        {"id":"build-other","name":"Build other",
         "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"}],
        """
            + DATA_SOURCE.formatted("build-other")
            + "}");
    createWhatTheRulesName();
  }

  /**
   * build-rules, where guest and the auditor build. Its airlock rules-hr has v1 opened and v2
   * opened once and closed since; guest's draft and two versions guest published, one following
   * each of them; and a version the auditor published. rules-pay has v7 opened. rules-far is
   * build-other's, its v1 opened by the admin. The built rows are written by SQL: nothing publishes
   * a version yet.
   */
  private void createWhatTheRulesName() {
    created(
        andrew,
        "/v1/spaces",
        A_SPACE.formatted(RULES_SPACE, "\"guest@example.com\",\"auditor@example.com\"")
            + DATA_SOURCE.formatted(RULES_SPACE)
            + "}");
    created(jasmine, "/v1/spaces/" + RULES_SPACE + "/airlocks", AIRLOCK.formatted(RULES));
    deployed(RULES_SPACE, RULES, "v1", jasmine);
    deployed(RULES_SPACE, RULES, "v2", jasmine);
    created(jasmine, "/v1/spaces/" + RULES_SPACE + "/airlocks", AIRLOCK.formatted(RULES_PAY));
    deployed(RULES_SPACE, RULES_PAY, "v7", jasmine);
    created(andrew, "/v1/spaces/build-other/airlocks", AIRLOCK.formatted(RULES_FAR));
    deployed("build-other", RULES_FAR, "v1", andrew);
    for (String[] opened :
        new String[][] {
          {RULES_SPACE, RULES, "v1"},
          {RULES_SPACE, RULES, "v2"},
          {RULES_SPACE, RULES_PAY, "v7"},
          {"build-other", RULES_FAR, "v1"}
        }) {
      assertThat(setOpened(andrew, opened[0], opened[1], opened[2], true).statusCode())
          .isEqualTo(200);
    }
    builtRow(RULES, "mine-draft", "v1", GUEST, "draft");
    builtRow(RULES, "mine-live", "v1", GUEST, "published");
    builtRow(RULES, "mine-old", "v2", GUEST, "published");
    builtRow(RULES, "theirs-live", "v1", AUDITOR, "published");
    assertThat(setOpened(andrew, RULES_SPACE, RULES, "v2", false).statusCode()).isEqualTo(200);
  }

  // The limit counts what a builder runs in a space, and build-lab is every test's: what one test
  // left running would stand in the next one's way. A stopped version counts for nothing.
  @AfterEach
  void stopWhatRunsInTheSharedSpace() {
    db.sql(
            "UPDATE airlock_versions v SET state = 'stopped' FROM airlocks a WHERE a.id ="
                + " v.airlock_id AND a.space_id = ? AND v.state IN ('draft', 'awaiting_approval')")
        .param(SPACE_ID)
        .update();
  }

  @Test
  void givenADeployedVersion_whenItsDeveloperOpensIt_thenOpenedAndOneOpenedEvent() {
    // Arrange
    String airlock = deployedAirlock(SPACE_ID, jasmine);

    // Act
    HttpResponse<String> response = setOpened(SPACE_ID, airlock, true);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("opened").asBoolean()).isTrue();
    assertThat(version(airlock).path("opened").asBoolean()).isTrue();
    assertThat(events(airlock))
        .singleElement()
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0,
                null,
                "jasmine@example.com",
                Action.OPENED,
                SPACE_ID,
                airlock,
                "v1",
                null,
                null));
  }

  @Test
  void givenAnOpenedVersion_whenOpenedAgain_thenNothingChangesAndNoSecondEvent() {
    // Arrange
    String airlock = deployedAirlock(SPACE_ID, jasmine);
    assertThat(setOpened(SPACE_ID, airlock, true).statusCode()).isEqualTo(200);
    JsonNode before = version(airlock);

    // Act
    HttpResponse<String> response = setOpened(SPACE_ID, airlock, true);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("opened").asBoolean()).isTrue();
    assertThat(version(airlock)).isEqualTo(before);
    assertThat(events(airlock)).extracting(VersionEvent::action).containsExactly(Action.OPENED);
  }

  @Test
  void givenAnOpenedVersion_whenClosed_thenClosedAndOneClosedEvent() {
    // Arrange
    String airlock = deployedAirlock(SPACE_ID, jasmine);
    assertThat(setOpened(SPACE_ID, airlock, true).statusCode()).isEqualTo(200);

    // Act
    HttpResponse<String> response = setOpened(SPACE_ID, airlock, false);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("opened").asBoolean()).isFalse();
    assertThat(version(airlock).path("opened").asBoolean()).isFalse();
    List<VersionEvent> recorded = events(airlock);
    assertThat(recorded)
        .extracting(VersionEvent::action)
        .containsExactly(Action.CLOSED, Action.OPENED);
    assertThat(recorded.getFirst())
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0,
                null,
                "jasmine@example.com",
                Action.CLOSED,
                SPACE_ID,
                airlock,
                "v1",
                null,
                null));
  }

  @Test
  void givenAVersionWithoutCode_whenOpened_then400WithItsProblem() {
    // Arrange: a version saved in the AIsolate UI, which no deploy has brought code to
    String airlock = unique();
    created(jasmine, SPACE + "/airlocks", AIRLOCK.formatted(airlock));
    created(
        jasmine,
        SPACE + "/airlocks/" + airlock + "/versions",
        "{\"version\":\"v1\",\"llm\":\"granite\"}");

    // Act
    HttpResponse<String> response = setOpened(SPACE_ID, airlock, true);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly("opened: a version without code cannot be opened for building");
    assertThat(version(airlock).path("opened").asBoolean()).isFalse();
    assertThat(events(airlock)).isEmpty();
  }

  @Test
  void givenAnOpenedVersion_whenABuilderListsOpened_thenItsPromptModelAndTheToolsItLists() {
    // Arrange
    String airlock = deployedAirlock(SPACE_ID, jasmine);
    assertThat(setOpened(SPACE_ID, airlock, true).statusCode()).isEqualTo(200);

    // Act
    HttpResponse<String> response = get(guest, OPENED);

    // Assert: aggregate_records, which its code publishes and it does not list, is not offered;
    // the models are the airlock's, then gemma, which the space alone defines, then AIsolate's,
    // each id once and the nearest definition of it (the airlock's granite, not the space's),
    // without mistral, which is the version's own
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(opened(response, airlock))
        .isEqualTo(
            JSON.readTree(
                """
                {"airlock_id":"%s","airlock_name":"HR assistant","version":"v1",
                 "description":"Answers HR questions.","llm":"granite",
                 "prompt":"You are the HR assistant.",
                 "tools":[{"name":"read_records",
                           "description":"Reads the rows of an entity the user may see.",
                           "data_source":"acme_hr"},
                          {"name":"export_payslips","description":"Exports the user's payslips.",
                           "data_source":"acme_hr"}],
                 "models":[{"id":"qwen","model":"qwen3.6:27b-q4_K_M"},
                           {"id":"granite","model":"granite4.1:3b"},
                           {"id":"gemma","model":"gemma3:4b"},
                           {"id":"oss","model":"gpt-oss:20b"}],
                 "max_prompt_chars":8000}
                """
                    .formatted(airlock)));
    // A builder is shown no model's URL or provider, and no Secret
    assertThat(response.body())
        .doesNotContain("\"url\"")
        .doesNotContain("\"provider\"")
        .doesNotContain("\"secret_ref\"");
  }

  @Test
  void givenAClosedVersion_whenOpenedAreListed_thenNotThere() {
    // Arrange: opened, then closed
    String airlock = deployedAirlock(SPACE_ID, jasmine);
    assertThat(setOpened(SPACE_ID, airlock, true).statusCode()).isEqualTo(200);
    assertThat(setOpened(SPACE_ID, airlock, false).statusCode()).isEqualTo(200);

    // Act
    HttpResponse<String> response = get(guest, OPENED);

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).valueStream())
        .extracting(entry -> entry.path("airlock_id").asString())
        .doesNotContain(airlock);
  }

  @Test
  void givenOpening_whenDone_thenRevisionAndUpdatedAtAreUnchanged() {
    // Arrange: the version's page as a developer read it before the switch
    String airlock = deployedAirlock(SPACE_ID, jasmine);
    JsonNode read = version(airlock);

    // Act
    HttpResponse<String> opened = setOpened(SPACE_ID, airlock, true);
    HttpResponse<String> saved =
        send(
            HttpRequest.newBuilder(uri(SPACE + "/airlocks/" + airlock + "/versions/v1"))
                .header("Content-Type", "application/json")
                .header("If-Match", "\"" + read.path("updated_at").asString() + "\"")
                .PUT(
                    HttpRequest.BodyPublishers.ofString(
                        JSON.writeValueAsString(read.path("form")))),
            jasmine);

    // Assert: the switch is no save, so the page read before it still saves
    assertThat(opened.statusCode()).as(opened.body()).isEqualTo(200);
    JsonNode answer = JSON.readTree(opened.body());
    assertThat(answer.path("revision")).isEqualTo(read.path("revision"));
    assertThat(answer.path("updated_at")).isEqualTo(read.path("updated_at"));
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
  }

  // A developer of one space reaches no other space's version by naming it under their own.
  @Test
  void givenAVersionOfAnotherSpace_whenOpenedThroughTheDevelopersSpace_then404AndStillClosed() {
    // Arrange: build-other's airlock, deployed by the admin; jasmine develops build-lab alone
    String airlock = deployedAirlock("build-other", andrew);

    // Act
    HttpResponse<String> response = setOpened(SPACE_ID, airlock, true);

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
    JsonNode stored =
        JSON.readTree(
            get(andrew, "/v1/spaces/build-other/airlocks/" + airlock + "/versions/v1").body());
    assertThat(stored.path("opened").asBoolean()).isFalse();
    assertThat(events.list(null, airlock, null, null, null)).isEmpty();
  }

  @Test
  void givenAnOpenedVersionAnsweringWithAModelOfItsOwn_whenABuilderListsOpened_thenNoModelPicked() {
    // Arrange: v1 answers with a qwen it defines for itself, while its airlock defines a qwen too,
    // another model under the same id
    String airlock = unique();
    created(jasmine, SPACE + "/airlocks", AIRLOCK.formatted(airlock));
    HttpResponse<String> deployed =
        deploy(SPACE_ID, PROJECT.formatted(airlock, "v1", "qwen", "qwen"), jasmine);
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    assertThat(setOpened(SPACE_ID, airlock, true).statusCode()).isEqualTo(200);

    // Act
    HttpResponse<String> response = get(guest, OPENED);

    // Assert: no built version answers with v1's own model, and its id would pick the airlock's
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode offered = opened(response, airlock);
    assertThat(offered.path("llm").asString()).isEmpty();
    assertThat(offered.path("models").valueStream())
        .contains(JSON.readTree("{\"id\":\"qwen\",\"model\":\"qwen3.6:27b-q4_K_M\"}"));
  }

  // A body without the field must not read as false and close a version nobody asked to close.
  @Test
  void givenAnOpenedVersion_whenTheSwitchIsSentWithoutItsValue_then400AndStillOpened() {
    // Arrange
    String airlock = openedAirlock();

    // Act
    HttpResponse<String> response = putOpened(jasmine, SPACE_ID, airlock, "v1", "{}");

    // Assert: nothing is recorded but the opening
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response)).containsExactly("opened: required, true or false");
    assertThat(version(airlock).path("opened").asBoolean()).isTrue();
    assertThat(events(airlock)).extracting(VersionEvent::action).containsExactly(Action.OPENED);
  }

  @Test
  void givenABuiltVersion_whenADeveloperOpensIt_then400AndNothingRecorded() {
    // Arrange
    String airlock = openedAirlock();
    built(guest, form(airlock, "summer"));

    // Act
    HttpResponse<String> response = setOpened(jasmine, SPACE_ID, airlock, "summer", true);

    // Assert: a builder builds from the version it follows, never from it
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly("opened: a built version cannot be opened for building");
    assertThat(versions.find(airlock, "summer").orElseThrow().opened()).isFalse();
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.BUILT);
  }

  @Test
  void givenAnOpenedVersion_whenABuilderBuilds_thenADraftCopyingWhatWasSentAndABuiltEvent() {
    // Arrange
    String airlock = openedAirlock();
    JsonNode offered = opened(get(guest, OPENED), airlock);

    // Act
    HttpResponse<String> response = build(guest, SPACE_ID, form(airlock, "summer"));

    // Assert: a draft of its builder, who is its first tester, following v1 as it is now
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    JsonNode draft = JSON.readTree(response.body());
    assertThat(without(draft, "endpoint", "created_at", "updated_at", "opened"))
        .isEqualTo(
            JSON.readTree(
                """
                {"airlock_id":"%s","version":"summer","description":"Summer contracts.",
                 "state":"draft","built_from":"v1","built_by":"guest@example.com",
                 "testers":["guest@example.com","eric@example.com"],"llm":"qwen",
                 "prompt":"You answer about summer contracts.","tools":["read_records"],
                 "invalid_reason":null,"publication_note":null,"review_note":null,"revision":1}
                """
                    .formatted(airlock)));
    assertThat(draft.path("opened")).isEqualTo(offered);
    assertThat(draft.path("endpoint").asString())
        .endsWith(SPACE + "/airlocks/" + airlock + "/versions/summer/chat");
    assertThat(draft.path("updated_at")).isEqualTo(draft.path("created_at"));
    // The row: no code of its own, its builder's as any version is its creator's, running since now
    Row row = versions.find(airlock, "summer").orElseThrow();
    assertThat(row.jar()).isNull();
    assertThat(row.opened()).isFalse();
    assertThat(row.createdBy()).isEqualTo("guest");
    assertThat(row.built().runningSince()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    assertThat(row.built())
        .usingRecursiveComparison()
        .ignoringFields("runningSince")
        .isEqualTo(
            new Built(
                "v1",
                GUEST,
                Built.State.DRAFT,
                List.of(GUEST, "eric@example.com"),
                null,
                null,
                null,
                null));
    assertThat(events(airlock, "summer"))
        .singleElement()
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0, null, GUEST, Action.BUILT, SPACE_ID, airlock, "summer", GUEST, "from v1"));
  }

  @Test
  void givenTestersInAnotherCaseAndTwice_whenBuilt_thenLowerCasedOnceAndTheBuilderFirst() {
    // Arrange
    String airlock = openedAirlock();
    BuildFormDTO form =
        form(airlock, "summer")
            .withTesters(
                List.of(
                    "Eric@Example.com",
                    "eric@EXAMPLE.com",
                    "Nora@example.com",
                    "GUEST@example.com"));

    // Act
    JsonNode draft = built(guest, form);

    // Assert: as answered and as stored, which is what the draft's document will carry
    List<String> expected = List.of(GUEST, "eric@example.com", "nora@example.com");
    assertThat(draft.path("testers").valueStream().map(JsonNode::asString))
        .containsExactlyElementsOf(expected);
    assertThat(versions.find(airlock, "summer").orElseThrow().built().testers())
        .isEqualTo(expected);
  }

  // Whose a version is is told by the stored e-mail: one written in capitals by the token must
  // name the same builder as the space's list and the next sign-in do.
  @Test
  void givenABuilderWhoseTokenWritesTheirEmailInCapitals_whenTheyBuild_thenItIsTheirsLowerCased()
      throws Exception {
    // Arrange
    String airlock = openedAirlock();
    Map<String, Object> claims =
        Map.of("email", "Guest@EXAMPLE.com", "preferred_username", "guest");

    // Act
    MvcResult result = buildAs(claims, null, form(airlock, "summer"));

    // Assert: built by the lower-cased e-mail, recorded as acted by the e-mail as sent, and their
    // own to read and to save under the token the realm gives them
    assertThat(result.getResponse().getStatus())
        .as(result.getResponse().getContentAsString())
        .isEqualTo(201);
    Built stored = versions.find(airlock, "summer").orElseThrow().built();
    assertThat(stored.by()).isEqualTo(GUEST);
    assertThat(stored.testers()).containsExactly(GUEST, "eric@example.com");
    assertThat(events(airlock, "summer"))
        .singleElement()
        .satisfies(event -> {
          assertThat(event.actor()).isEqualTo("Guest@EXAMPLE.com");
          assertThat(event.builtBy()).isEqualTo(GUEST);
        });
    assertThat(read(guest, airlock, "summer").statusCode()).isEqualTo(200);
    assertThat(save(guest, form(airlock, "summer"), null).statusCode()).isEqualTo(200);
  }

  static Stream<Arguments> formsThatBreakARule() {
    BuildFormDTO form = form(RULES, "summer");
    List<Arguments> rows = new ArrayList<>();
    // from: only a developer's version that is opened now, or the caller's own published version
    // while the version that one follows is opened
    rows.add(broken("from: a closed version", form.withFrom("v2"), notOpened("v2", RULES)));
    rows.add(
        broken("from: a version of another airlock", form.withFrom("v7"), notOpened("v7", RULES)));
    rows.add(broken("from: no version at all", form.withFrom("v9"), notOpened("v9", RULES)));
    rows.add(
        broken(
            "from: a draft, the caller's own",
            form.withFrom("mine-draft"),
            notOpened("mine-draft", RULES)));
    rows.add(
        broken(
            "from: someone else's published version",
            form.withFrom("theirs-live"),
            notOpened("theirs-live", RULES)));
    rows.add(
        broken(
            "from: the caller's published version, whose opened version was closed since",
            form.withFrom("mine-old"),
            "from: v2, which mine-old follows, is not" + NOT_OPENED + " any more"));
    rows.add(
        broken(
            "from: the version being built itself",
            form.withFrom("summer"),
            "from: a version is not built from itself"));
    rows.add(
        broken(
            "from: an opened version of another space's airlock",
            form.withAirlockId(RULES_FAR),
            notOpened("v1", RULES_FAR)));
    rows.add(
        broken(
            "from: a version of no airlock",
            form.withAirlockId("rules-none"),
            notOpened("v1", "rules-none")));
    rows.add(broken("version: V 2", form.withVersion("V 2"), "version: " + Names.VERSION_RULE));
    // The longest name a version may have. In rules-hr its objects are named with not a character
    // to spare; rules-pay is one character longer, and a draft stored there would be one the
    // controller refuses to render.
    String longest = "summer-" + "x".repeat(24);
    rows.add(
        broken(
            "version: one whose objects would be named too long",
            form.withAirlockId(RULES_PAY).withFrom("v7").withVersion(longest),
            "version: it would run as build-rules-rules-pay-"
                + longest
                + "-mcp-server, 64 characters; Kubernetes allows 63 (shorten the space, the"
                + " airlock or the version name)"));
    rows.add(
        broken(
            "prompt: 8001 characters",
            form.withPrompt("x".repeat(8001)),
            "prompt: at most 8000 characters, not 8001"));
    rows.add(
        broken(
            "llm: unknown",
            form.withLlm("nope"),
            "llm: no model named nope in this airlock, its space or AIsolate"));
    rows.add(
        broken(
            "llm: the opened version's own",
            form.withLlm("mistral"),
            "llm: no model named mistral in this airlock, its space or AIsolate"));
    rows.add(broken("llm: none picked", form.withLlm(""), "llm: pick the model that answers"));
    rows.add(
        broken(
            "tools: one its code publishes and v1 does not list",
            form.withTools(List.of("read_records", "aggregate_records")),
            "tools: aggregate_records is not a tool v1 offers"));
    rows.add(
        broken("testers: eric", form.withTesters(List.of("eric")), "testers: eric is no e-mail"));
    // R19: a line break only a Python pod reads, by code point so that no editor takes it away
    for (int codePoint : new int[] {0x0085, 0x2028, 0x2029}) {
      String lineBreak = Character.toString(codePoint);
      String name = String.format("U+%04X", codePoint);
      String held = "holds " + name + ", a line break AIsolate does not take: remove it";
      rows.add(
          broken(
              "prompt: " + name,
              form.withPrompt("Answer." + lineBreak + "---" + lineBreak + "spec: {}"),
              "prompt: " + held));
      rows.add(
          broken(
              "description: " + name,
              form.withDescription("Summer contracts." + lineBreak),
              "description: " + held));
      rows.add(
          broken(
              "testers: " + name,
              form.withTesters(List.of("eric@example.com" + lineBreak)),
              "testers: " + held));
    }
    return rows.stream();
  }

  private static Arguments broken(String what, BuildFormDTO form, String problem) {
    return arguments(named(what, form), problem);
  }

  private static String notOpened(String from, String airlock) {
    return "from: " + from + " is not a version of " + airlock + NOT_OPENED;
  }

  @ParameterizedTest
  @MethodSource("formsThatBreakARule")
  void givenAFormThatBreaksARule_whenBuilt_then400NamingTheField(
      BuildFormDTO form, String problem) {
    // Arrange: build-rules as createWhatTheRulesName left it, where guest builds

    // Act
    HttpResponse<String> response = build(guest, RULES_SPACE, form);

    // Assert: refused for that one reason, and nothing built or recorded
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response)).containsExactly(problem);
    assertThat(versions.find(form.airlockId(), form.version())).isEmpty();
    assertThat(events.list(null, form.airlockId(), form.version(), null, null)).isEmpty();
  }

  // R10: its builder changes a published version by building a new draft from it, which follows
  // the opened version the published one follows.
  @Test
  void givenAPublishedVersionTheCallerBuilt_whenTheyBuildFromIt_thenADraftFollowingWhatItFollows() {
    // Arrange: published by SQL: nothing publishes a version yet
    String airlock = openedAirlock();
    builtRow(airlock, "live", "v1", GUEST, "published");

    // Act
    HttpResponse<String> response = build(guest, SPACE_ID, form(airlock, "next").withFrom("live"));

    // Assert: it follows v1, never the built version, and the record says what it was built from
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    assertThat(JSON.readTree(response.body()).path("built_from").asString()).isEqualTo("v1");
    assertThat(versions.find(airlock, "next").orElseThrow().built().from()).isEqualTo("v1");
    assertThat(events(airlock, "next")).extracting(VersionEvent::note).containsExactly("from live");
  }

  @Test
  void givenANameAVersionOfTheAirlockHas_whenBuilt_then409NamingTheField() {
    // Arrange
    String airlock = openedAirlock();
    built(guest, form(airlock, "summer"));

    // Act: as the save of a developer's version of a name taken is refused
    HttpResponse<String> response =
        build(guest, SPACE_ID, form(airlock, "summer").withPrompt("Another one."));

    // Assert
    assertThat(response.statusCode()).isEqualTo(409);
    assertThat(errors(response))
        .containsExactly("version: A version named summer already exists in this airlock.");
    assertThat(versions.find(airlock, "summer").orElseThrow().revision()).isEqualTo(1);
    assertThat(events(airlock, "summer")).hasSize(1);
  }

  @Test
  void givenAPromptOfExactly8000Characters_whenBuilt_thenAccepted() {
    // Arrange
    String airlock = openedAirlock();
    String prompt = "x".repeat(8000);

    // Act
    HttpResponse<String> response =
        build(guest, SPACE_ID, form(airlock, "summer").withPrompt(prompt));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    assertThat(JSON.readTree(response.body()).path("prompt").asString()).isEqualTo(prompt);
  }

  @Test
  void givenABuilderWithThreeRunningDrafts_whenTheyBuildAFourth_then409NamingTheLimit() {
    // Arrange: three of guest's own in build-lab, one of them awaiting approval (by SQL: nothing
    // asks for publication yet). Not counted: the auditor's draft there, and guest's own in
    // build-rules
    String airlock = openedAirlock();
    built(auditor, form(airlock, "theirs"));
    built(guest, form(airlock, "one"));
    built(guest, form(airlock, "two"));
    built(guest, form(airlock, "three"));
    setState(airlock, "two", "awaiting_approval");

    // Act: a fourth; then again once one of the three was stopped
    HttpResponse<String> fourth = build(guest, SPACE_ID, form(airlock, "four"));
    boolean builtAtTheLimit = versions.find(airlock, "four").isPresent();
    setState(airlock, "three", "stopped");
    HttpResponse<String> afterOneStopped = build(guest, SPACE_ID, form(airlock, "four"));

    // Assert: refused at the limit with nothing built or recorded; a stopped one frees a place
    assertThat(fourth.statusCode()).as(fourth.body()).isEqualTo(409);
    assertThat(detail(fourth))
        .isEqualTo(
            "you run 3 drafts in this space, the most a builder may"
                + " (platform.builder.maxDrafts)");
    assertThat(builtAtTheLimit).isFalse();
    assertThat(afterOneStopped.statusCode()).as(afterOneStopped.body()).isEqualTo(201);
    assertThat(events(airlock, "four"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.BUILT);
  }

  // Review Focus 4. Two builds that each counted before the other inserted would both pass a
  // limit that has room for one.
  @Test
  void givenTheLimitOfOne_whenTheSameBuilderBuildsTwiceAtOnce_thenExactlyOneSucceeds()
      throws Exception {
    // Arrange: the building service as a backend whose limit is one runs it, over this backend's
    // database; guest runs nothing in build-lab. The two builds are from two airlocks, so that
    // they share nothing but the space and the builder the limit counts by
    String here = openedAirlock();
    String there = openedAirlock();
    CyclicBarrier together = new CyclicBarrier(2);
    try (GenericApplicationContext limited = new GenericApplicationContext(context);
        ExecutorService callers = Executors.newFixedThreadPool(2)) {
      limited.registerBean(
          BuilderProperties.class,
          () -> new BuilderProperties(1, 20, 7, 8000),
          bean -> bean.setPrimary(true));
      limited.registerBean(BuildService.class);
      limited.refresh();
      BuildService service = limited.getBean(BuildService.class);

      // Act
      Future<Object> first =
          callers.submit(() -> buildAsGuest(service, together, form(here, "one")));
      Future<Object> second =
          callers.submit(() -> buildAsGuest(service, together, form(there, "two")));
      List<Object> outcomes = List.of(first.get(), second.get());

      // Assert: one draft and one refusal that names the limit, one row and one built event
      assertThat(outcomes).filteredOn(BuiltVersionDTO.class::isInstance).hasSize(1);
      assertThat(outcomes)
          .filteredOn(ConflictException.class::isInstance)
          .singleElement()
          .extracting(refusal -> ((ConflictException) refusal).getMessage())
          .isEqualTo(
              "you run 1 draft in this space, the most a builder may"
                  + " (platform.builder.maxDrafts)");
      assertThat(Stream.of(here, there).flatMap(airlock -> versions.list(airlock).stream()))
          .filteredOn(row -> row.built() != null)
          .hasSize(1);
      assertThat(
              Stream.of(here, there)
                  .flatMap(airlock -> events.list(SPACE_ID, airlock, null, GUEST, null).stream()))
          .extracting(VersionEvent::action)
          .containsExactly(Action.BUILT);
    }
  }

  /** One build as guest on a thread of its own; a refusal at the limit is its outcome. */
  private static Object buildAsGuest(
      BuildService service, CyclicBarrier together, BuildFormDTO form) throws Exception {
    Jwt token =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .claim("sub", "guest")
            .claim("email", GUEST)
            .claim("preferred_username", "guest")
            .build();
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(token, List.of()));
    try {
      together.await();
      return service.build(SPACE_ID, form);
    } catch (ConflictException refused) {
      return refused;
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  @Test
  void givenADraft_whenItsBuilderSavesANewPrompt_thenSavedAndTheRevisionGrows() {
    // Arrange
    String airlock = openedAirlock();
    JsonNode draft = built(guest, form(airlock, "summer"));
    BuildFormDTO edited =
        form(airlock, "summer")
            .withDescription("Autumn contracts.")
            .withLlm("oss")
            .withPrompt("You answer about autumn contracts.")
            .withTools(List.of("export_payslips", "read_records"))
            .withTesters(List.of("Nora@example.com"));

    // Act
    HttpResponse<String> response = save(guest, edited, draft);

    // Assert: what was sent, at the next revision; still a draft of its builder, who stays its
    // first tester; and a save that repairs nothing records nothing
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode saved = JSON.readTree(response.body());
    assertThat(without(saved, "endpoint", "created_at", "updated_at", "opened"))
        .isEqualTo(
            JSON.readTree(
                """
                {"airlock_id":"%s","version":"summer","description":"Autumn contracts.",
                 "state":"draft","built_from":"v1","built_by":"guest@example.com",
                 "testers":["guest@example.com","nora@example.com"],"llm":"oss",
                 "prompt":"You answer about autumn contracts.",
                 "tools":["export_payslips","read_records"],
                 "invalid_reason":null,"publication_note":null,"review_note":null,"revision":2}
                """
                    .formatted(airlock)));
    assertThat(saved.path("created_at")).isEqualTo(draft.path("created_at"));
    assertThat(saved.path("updated_at")).isNotEqualTo(draft.path("updated_at"));
    assertThat(JSON.readTree(read(guest, airlock, "summer").body())).isEqualTo(saved);
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.BUILT);
  }

  // A version that is not theirs is, to a builder, a version that does not exist: the two
  // answers are the same to the letter, so neither tells which names are taken by others.
  @Test
  void givenADraft_whenAnotherBuilderReadsOrSavesIt_then404() {
    // Arrange: guest's draft; the auditor builds in the same space
    String airlock = openedAirlock();
    JsonNode draft = built(guest, form(airlock, "summer"));

    // Act
    HttpResponse<String> read = read(auditor, airlock, "summer");
    HttpResponse<String> saved =
        save(auditor, form(airlock, "summer").withPrompt("Mine now."), null);
    HttpResponse<String> readOfNone = read(auditor, airlock, "nothing");

    // Assert
    assertThat(read.statusCode()).isEqualTo(404);
    assertThat(saved.statusCode()).isEqualTo(404);
    assertThat(read.body()).isEqualTo(readOfNone.body()).doesNotContain("guest");
    assertThat(saved.body()).isEqualTo(readOfNone.body());
    assertThat(JSON.readTree(read(guest, airlock, "summer").body())).isEqualTo(draft);
  }

  // A developer reviews and withdraws a builder's version and never edits it; nor does the admin.
  @ParameterizedTest
  @ValueSource(strings = {"jasmine", "andrew"})
  void givenADraft_whenADeveloperWhoDidNotBuildItSavesIt_then404(String caller) {
    // Arrange: jasmine develops build-lab, andrew is the admin; both read the draft
    String bearer = caller.equals("jasmine") ? jasmine : andrew;
    String airlock = openedAirlock();
    JsonNode draft = built(guest, form(airlock, "summer"));

    // Act
    HttpResponse<String> read = read(bearer, airlock, "summer");
    HttpResponse<String> saved =
        save(bearer, form(airlock, "summer").withPrompt("Reviewed and rewritten."), null);

    // Assert
    assertThat(read.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(read.body())).isEqualTo(draft);
    assertThat(saved.statusCode()).isEqualTo(404);
    assertThat(JSON.readTree(read(guest, airlock, "summer").body())).isEqualTo(draft);
  }

  @Test
  void givenADraft_whenSavedWithAnotherNameAirlockOrFrom_then400CannotBeChanged() {
    // Arrange: a second airlock and a second opened version, so each change names something a
    // build could have named
    String airlock = openedAirlock();
    String elsewhere = openedAirlock();
    deployed(SPACE_ID, airlock, "v2", jasmine);
    assertThat(setOpened(jasmine, SPACE_ID, airlock, "v2", true).statusCode()).isEqualTo(200);
    JsonNode draft = built(guest, form(airlock, "summer"));
    BuildFormDTO form = form(airlock, "summer");

    // Act: each save on the draft's own path
    HttpResponse<String> renamed =
        save(guest, SPACE_ID, airlock, "summer", form.withVersion("autumn"), null);
    HttpResponse<String> moved =
        save(guest, SPACE_ID, airlock, "summer", form.withAirlockId(elsewhere), null);
    HttpResponse<String> refollowed =
        save(guest, SPACE_ID, airlock, "summer", form.withFrom("v2"), null);

    // Assert
    assertThat(List.of(renamed.statusCode(), moved.statusCode(), refollowed.statusCode()))
        .containsOnly(400);
    assertThat(errors(renamed)).containsExactly("version: cannot be changed");
    assertThat(errors(moved)).containsExactly("airlock_id: cannot be changed");
    assertThat(errors(refollowed)).containsExactly("from: cannot be changed");
    assertThat(JSON.readTree(read(guest, airlock, "summer").body())).isEqualTo(draft);
    assertThat(versions.find(airlock, "autumn")).isEmpty();
    assertThat(versions.find(elsewhere, "summer")).isEmpty();
  }

  // Every other save answers a page read before another save with 409 on updated_at.
  @Test
  void givenAStaleIfMatch_whenSaved_then409AsEveryOtherSave() {
    // Arrange: the draft as read, then saved once from that page
    String airlock = openedAirlock();
    JsonNode read = built(guest, form(airlock, "summer"));
    HttpResponse<String> first =
        save(guest, form(airlock, "summer").withPrompt("The first save."), read);
    assertThat(first.statusCode()).as(first.body()).isEqualTo(200);

    // Act: a second save from the same page
    HttpResponse<String> stale =
        save(guest, form(airlock, "summer").withPrompt("The second save."), read);

    // Assert
    assertThat(stale.statusCode()).isEqualTo(409);
    assertThat(errors(stale)).containsExactly(UNCHANGED);
    assertThat(JSON.readTree(read(guest, airlock, "summer").body()))
        .isEqualTo(JSON.readTree(first.body()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"awaiting_approval", "published", "stopped", "withdrawn"})
  void givenAVersionThatIsNoDraftAnyMore_whenItsBuilderSavesIt_then409NamingItsState(String state) {
    // Arrange: by SQL: nothing takes a version out of draft yet
    String airlock = openedAirlock();
    built(guest, form(airlock, "summer"));
    setState(airlock, "summer", state);
    JsonNode before = JSON.readTree(read(guest, airlock, "summer").body());

    // Act
    HttpResponse<String> response =
        save(guest, form(airlock, "summer").withPrompt("Edited after all."), null);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(409);
    assertThat(errors(response))
        .containsExactly(
            "state: "
                + (state.startsWith("a") ? "an " : "a ")
                + state
                + " version cannot be saved");
    assertThat(JSON.readTree(read(guest, airlock, "summer").body())).isEqualTo(before);
  }

  @Test
  void givenADraft_whenSavedWithAFormThatBreaksARule_then400AndUnchanged() {
    // Arrange
    String airlock = openedAirlock();
    JsonNode draft = built(guest, form(airlock, "summer"));
    BuildFormDTO broken =
        form(airlock, "summer")
            .withLlm("mistral")
            .withPrompt("x".repeat(8001))
            .withTools(List.of("aggregate_records"))
            .withTesters(List.of("eric"));

    // Act
    HttpResponse<String> response = save(guest, broken, draft);

    // Assert: every problem at once, as a form shows them
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactlyInAnyOrder(
            "prompt: at most 8000 characters, not 8001",
            "tools: aggregate_records is not a tool v1 offers",
            "llm: no model named mistral in this airlock, its space or AIsolate",
            "testers: eric is no e-mail");
    assertThat(JSON.readTree(read(guest, airlock, "summer").body())).isEqualTo(draft);
  }

  // Closing stops new builds from the version; what was built from it stays its builder's to edit.
  @Test
  void givenADraftWhoseOpenedVersionWasClosed_whenSavedAndBuiltFromAgain_thenSavedAndNoNewBuild() {
    // Arrange
    String airlock = openedAirlock();
    JsonNode draft = built(guest, form(airlock, "summer"));
    assertThat(setOpened(SPACE_ID, airlock, false).statusCode()).isEqualTo(200);

    // Act
    HttpResponse<String> saved =
        save(guest, form(airlock, "summer").withPrompt("Edited after the closing."), draft);
    HttpResponse<String> another = build(guest, SPACE_ID, form(airlock, "autumn"));

    // Assert
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(another.statusCode()).isEqualTo(400);
    assertThat(errors(another)).containsExactly(notOpened("v1", airlock));
    assertThat(versions.find(airlock, "autumn")).isEmpty();
  }

  // A deploy of the opened version marks what no longer fits it; here the mark is written by SQL,
  // since no deploy checks built versions yet.
  @Test
  void
      givenADraftMarkedInvalid_whenItsBuilderSavesAFormThatFits_thenTheReasonGoesAndARepairedEvent() {
    // Arrange
    String airlock = openedAirlock();
    built(guest, form(airlock, "summer"));
    setInvalid(airlock, "summer", "tools: lookup_rates is not a tool v1 offers");
    JsonNode invalid = JSON.readTree(read(guest, airlock, "summer").body());

    // Act: first a form that does not fit, then one that does
    HttpResponse<String> stillBroken =
        save(guest, form(airlock, "summer").withTools(List.of("lookup_rates")), null);
    List<Action> afterTheRefusal =
        events(airlock, "summer").stream().map(VersionEvent::action).toList();
    HttpResponse<String> repaired = save(guest, form(airlock, "summer"), null);

    // Assert: its builder is shown why, a save that does not fit repairs nothing, one that fits
    // does and is recorded with no note
    assertThat(invalid.path("invalid_reason").asString())
        .isEqualTo("tools: lookup_rates is not a tool v1 offers");
    assertThat(stillBroken.statusCode()).isEqualTo(400);
    assertThat(afterTheRefusal).containsExactly(Action.BUILT);
    assertThat(repaired.statusCode()).as(repaired.body()).isEqualTo(200);
    assertThat(JSON.readTree(repaired.body()).path("invalid_reason").isNull()).isTrue();
    assertThat(versions.find(airlock, "summer").orElseThrow().built().invalidReason()).isNull();
    assertThat(events(airlock, "summer").getFirst())
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0, null, GUEST, Action.REPAIRED, SPACE_ID, airlock, "summer", GUEST, null));
  }

  @Test
  void givenTwoBuilders_whenEachListsVersions_thenEachSeesTheirOwnAndADeveloperSeesBoth() {
    // Arrange
    String airlock = openedAirlock();
    built(guest, form(airlock, "mine"));
    built(auditor, form(airlock, "theirs"));

    // Act
    List<String> guests = listed(guest, airlock);
    List<String> auditors = listed(auditor, airlock);
    List<String> developers = listed(jasmine, airlock);
    List<String> admins = listed(andrew, airlock);
    HttpResponse<String> everyAirlock = get(guest, versionsOf(SPACE_ID));

    // Assert: with no airlock named, too, a builder is answered nothing someone else built
    assertThat(guests).containsExactly("mine");
    assertThat(auditors).containsExactly("theirs");
    assertThat(developers).containsExactly("mine", "theirs");
    assertThat(admins).containsExactly("mine", "theirs");
    assertThat(JSON.readTree(everyAirlock.body()).valueStream())
        .isNotEmpty()
        .allSatisfy(entry -> assertThat(entry.path("built_by").asString()).isEqualTo(GUEST));
  }

  @Test
  void givenBuiltVersionsInSeveralStates_whenListedByState_thenThoseInIt() {
    // Arrange: by SQL: nothing takes a version out of draft yet
    String airlock = openedAirlock();
    built(guest, form(airlock, "drafted"));
    builtRow(airlock, "live", "v1", GUEST, "published");
    builtRow(airlock, "old", "v1", GUEST, "withdrawn");
    String ofTheAirlock = versionsOf(SPACE_ID) + "?airlock=" + airlock;

    // Act
    HttpResponse<String> published = get(guest, ofTheAirlock + "&state=published");
    HttpResponse<String> any = get(guest, ofTheAirlock + "&state=");

    // Assert: a published version names no testers any more
    assertThat(published.statusCode()).as(published.body()).isEqualTo(200);
    assertThat(JSON.readTree(published.body()).valueStream())
        .singleElement()
        .satisfies(entry -> {
          assertThat(entry.path("version").asString()).isEqualTo("live");
          assertThat(entry.path("state").asString()).isEqualTo("published");
          assertThat(entry.path("testers").isNull()).isTrue();
        });
    assertThat(
            JSON.readTree(any.body()).valueStream().map(entry -> entry.path("version").asString()))
        .containsExactly("drafted", "live", "old");
  }

  // Spring would bind the state by its constant's name; the API names it by the design's word.
  @ParameterizedTest
  @ValueSource(strings = {"DRAFT", "running", "draft,stopped"})
  void givenAStateTheDesignDoesNotName_whenVersionsAreListed_then400(String state) {
    // Arrange: guest builds in build-lab

    // Act
    HttpResponse<String> response = get(guest, versionsOf(SPACE_ID) + "?state=" + state);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            "state: draft, awaiting_approval, published, stopped or withdrawn, not " + state);
  }

  // The building routes answer for built versions alone: through them a builder reads no
  // developer's version, the opened one they build from included, and changes none.
  @Test
  void givenADevelopersVersion_whenReadOrSavedOnTheBuildingRoute_then404() {
    // Arrange
    String airlock = openedAirlock();
    JsonNode before = version(airlock);

    // Act
    HttpResponse<String> read = read(guest, airlock, "v1");
    HttpResponse<String> readByItsDeveloper = read(jasmine, airlock, "v1");
    HttpResponse<String> saved = save(jasmine, form(airlock, "v1").withFrom("v1"), null);

    // Assert
    assertThat(read.statusCode()).isEqualTo(404);
    assertThat(readByItsDeveloper.statusCode()).isEqualTo(404);
    assertThat(saved.statusCode()).isEqualTo(404);
    assertThat(version(airlock)).isEqualTo(before);
    assertThat(listed(jasmine, airlock)).isEmpty();
  }

  // The space in the path is the one the caller was checked against: a version of another space's
  // airlock is not reached by naming it under one's own.
  @Test
  void givenADraftOfAnotherSpace_whenReachedThroughTheCallersSpace_then404() {
    // Arrange: build-other's airlock, opened and built from by the admin; jasmine develops and
    // guest builds in build-lab alone
    String airlock = deployedAirlock("build-other", andrew);
    assertThat(setOpened(andrew, "build-other", airlock, "v1", true).statusCode()).isEqualTo(200);
    HttpResponse<String> draft = build(andrew, "build-other", form(airlock, "summer"));
    assertThat(draft.statusCode()).as(draft.body()).isEqualTo(201);

    // Act
    HttpResponse<String> readByABuilder = read(guest, airlock, "summer");
    HttpResponse<String> readByADeveloper = read(jasmine, airlock, "summer");
    HttpResponse<String> savedByItsBuilder =
        save(andrew, SPACE_ID, airlock, "summer", form(airlock, "summer"), null);
    List<String> listedByADeveloper = listed(jasmine, airlock);

    // Assert: not even its own builder saves it through a space it is not in
    assertThat(readByABuilder.statusCode()).isEqualTo(404);
    assertThat(readByADeveloper.statusCode()).isEqualTo(404);
    assertThat(savedByItsBuilder.statusCode()).isEqualTo(404);
    assertThat(listedByADeveloper).isEmpty();
    assertThat(versions.find(airlock, "summer").orElseThrow().revision()).isEqualTo(1);
  }

  @Test
  void givenABuiltVersion_whenADeveloperSavesItOnTheVersionRouteOrDeploysOntoIt_thenRefused() {
    // Arrange: the draft as the versions' route shows it to its space's developer
    String airlock = openedAirlock();
    built(guest, form(airlock, "summer"));
    JsonNode read = version(airlock, "summer");
    Row before = versions.find(airlock, "summer").orElseThrow();

    // Act
    HttpResponse<String> saved =
        put(
            jasmine,
            SPACE + "/airlocks/" + airlock + "/versions/summer",
            JSON.writeValueAsString(read.path("form")));
    HttpResponse<String> deployed =
        deploy(SPACE_ID, PROJECT.formatted(airlock, "summer", "granite", "mistral"), jasmine);

    // Assert: neither changes it, and no code reaches a version that follows another's
    assertThat(saved.statusCode()).isEqualTo(400);
    assertThat(errors(saved)).containsExactly(BUILT_ELSEWHERE);
    assertThat(deployed.statusCode()).isEqualTo(400);
    assertThat(errors(deployed))
        .containsExactly("AirlockVersion " + airlock + "-summer: " + BUILT_ELSEWHERE);
    assertThat(versions.find(airlock, "summer").orElseThrow()).isEqualTo(before);
    assertThat(before.jar()).isNull();
  }

  @Test
  void
      givenABuiltVersion_whenItsAirlocksVersionsAreListed_thenItIsThereWithWhoBuiltItAndItsState() {
    // Arrange
    String airlock = openedAirlock();
    built(guest, form(airlock, "summer"));
    setInvalid(airlock, "summer", "tools: lookup_rates is not a tool v1 offers");

    // Act
    HttpResponse<String> response = get(jasmine, SPACE + "/airlocks/" + airlock + "/versions");

    // Assert: beside the version it follows, which is nobody's build
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    List<JsonNode> listed = JSON.readTree(response.body()).valueStream().toList();
    assertThat(listed)
        .extracting(entry -> entry.path("version").asString())
        .containsExactly("summer", "v1");
    JsonNode built = listed.getFirst();
    assertThat(built.path("built_from").asString()).isEqualTo("v1");
    assertThat(built.path("built_by").asString()).isEqualTo(GUEST);
    assertThat(built.path("state").asString()).isEqualTo("draft");
    assertThat(built.path("invalid_reason").asString())
        .isEqualTo("tools: lookup_rates is not a tool v1 offers");
    assertThat(built.path("jar").isNull()).isTrue();
    assertThat(built.path("form").path("prompt").asString())
        .isEqualTo("You answer about summer contracts.");
    JsonNode followed = listed.getLast();
    assertThat(followed.path("opened").asBoolean()).isTrue();
    assertThat(Stream.of("built_from", "built_by", "state", "invalid_reason").map(followed::path))
        .allMatch(JsonNode::isNull);
  }

  // The saves above a version check what every version beneath them resolves: a built version
  // there must not keep its airlock or its space from being saved.
  @Test
  void givenABuiltVersion_whenItsAirlockAndItsSpaceAreSaved_thenBothSavesGoThrough() {
    // Arrange: a space of its own, which the save changes
    String space = "build-saves";
    String spaceBody =
        A_SPACE.formatted(space, "\"guest@example.com\"") + DATA_SOURCE.formatted(space);
    created(andrew, "/v1/spaces", spaceBody + "}");
    String airlock = deployedAirlock(space, jasmine);
    assertThat(setOpened(space, airlock, true).statusCode()).isEqualTo(200);
    HttpResponse<String> draft = build(guest, space, form(airlock, "summer"));
    assertThat(draft.statusCode()).as(draft.body()).isEqualTo(201);
    String airlockBody = AIRLOCK.formatted(airlock).strip();

    // Act
    HttpResponse<String> airlockSaved =
        put(
            jasmine,
            "/v1/spaces/" + space + "/airlocks/" + airlock,
            airlockBody.substring(0, airlockBody.length() - 1)
                + ",\"description\":\"Saved with a draft beneath it.\",\"callers\":[\"*\"]}");
    HttpResponse<String> spaceSaved =
        put(
            andrew,
            "/v1/spaces/" + space,
            spaceBody + ",\"description\":\"Saved with a draft beneath it.\"}");

    // Assert
    assertThat(airlockSaved.statusCode()).as(airlockSaved.body()).isEqualTo(200);
    assertThat(spaceSaved.statusCode()).as(spaceSaved.body()).isEqualTo(200);
    assertThat(versions.find(airlock, "summer").orElseThrow().built().state())
        .isEqualTo(Built.State.DRAFT);
  }

  // Review Focus 5.
  @Test
  void givenABuilderTakenOffTheSpace_whenTheyReachTheirDraft_then403AndADeveloperStillSeesIt() {
    // Arrange: a space of its own, whose builders the admin then empties
    String space = "build-leave";
    String body = A_SPACE + DATA_SOURCE.formatted(space) + "}";
    created(andrew, "/v1/spaces", body.formatted(space, "\"guest@example.com\""));
    String airlock = deployedAirlock(space, jasmine);
    assertThat(setOpened(space, airlock, true).statusCode()).isEqualTo(200);
    HttpResponse<String> draft = build(guest, space, form(airlock, "summer"));
    assertThat(draft.statusCode()).as(draft.body()).isEqualTo(201);
    String theirs = versionsOf(space) + "/" + airlock + "/summer";
    HttpResponse<String> emptied = put(andrew, "/v1/spaces/" + space, body.formatted(space, ""));
    assertThat(emptied.statusCode()).as(emptied.body()).isEqualTo(200);

    // Act
    List<HttpResponse<String>> theirOwn =
        List.of(
            get(guest, theirs),
            save(guest, space, airlock, "summer", form(airlock, "summer"), null),
            get(guest, versionsOf(space)),
            build(guest, space, form(airlock, "autumn")),
            get(guest, "/v1/spaces/" + space + "/build/opened"));
    HttpResponse<String> buildSpaces = get(guest, "/v1/build/spaces");
    HttpResponse<String> readByADeveloper = get(jasmine, theirs);
    HttpResponse<String> listedByADeveloper = get(jasmine, versionsOf(space));

    // Assert: they reach nothing any more; the version keeps its state and its builder, and a
    // developer still sees it
    assertThat(theirOwn)
        .allSatisfy(response -> {
          assertThat(response.statusCode()).isEqualTo(403);
          assertThat(detail(response))
              .isEqualTo(
                  "You are not a builder of space "
                      + space
                      + ": ask its admin to add you as Builder.");
        });
    assertThat(buildSpaces.body()).doesNotContain(space);
    assertThat(readByADeveloper.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(readByADeveloper.body())).isEqualTo(JSON.readTree(draft.body()));
    assertThat(JSON.readTree(listedByADeveloper.body()).valueStream())
        .singleElement()
        .satisfies(entry -> {
          assertThat(entry.path("version").asString()).isEqualTo("summer");
          assertThat(entry.path("state").asString()).isEqualTo("draft");
          assertThat(entry.path("built_by").asString()).isEqualTo(GUEST);
        });
    assertThat(versions.find(airlock, "autumn")).isEmpty();
  }

  // A version's builder is known by e-mail: a caller without one could build what nobody owns.
  @Test
  void givenAnAdminWhoseTokenHasNoEmail_whenTheyBuild_then400() throws Exception {
    // Arrange
    String airlock = openedAirlock();
    Map<String, Object> claims = Map.of("preferred_username", "andrew");

    // Act
    MvcResult result = buildAs(claims, "ROLE_AISOLATE_ADMIN", form(airlock, "summer"));

    // Assert
    assertThat(result.getResponse().getStatus()).isEqualTo(400);
    assertThat(errors(result)).containsExactly("your token carries no e-mail");
    assertThat(versions.find(airlock, "summer")).isEmpty();
    assertThat(events(airlock, "summer")).isEmpty();
  }

  /** An airlock of its own in the space, its v1 deployed with the three tools' code. */
  private String deployedAirlock(String space, String bearer) {
    String airlock = unique();
    created(bearer, "/v1/spaces/" + space + "/airlocks", AIRLOCK.formatted(airlock));
    deployed(space, airlock, "v1", bearer);
    return airlock;
  }

  /** An airlock of its own in build-lab, its v1 deployed and opened for building. */
  private String openedAirlock() {
    String airlock = deployedAirlock(SPACE_ID, jasmine);
    assertThat(setOpened(SPACE_ID, airlock, true).statusCode()).isEqualTo(200);
    return airlock;
  }

  /** The version deployed onto the airlock: it answers with granite and defines mistral. */
  private void deployed(String space, String airlock, String version, String bearer) {
    HttpResponse<String> deployed =
        deploy(space, PROJECT.formatted(airlock, version, "granite", "mistral"), bearer);
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
  }

  private HttpResponse<String> deploy(String space, String project, String bearer) {
    Map<String, Object> parts = new LinkedHashMap<>();
    parts.put("jar", new Http.FilePart("project.jar", CODE));
    parts.put("documents", project);
    return send(
        Http.multipart(
            HttpRequest.newBuilder(uri("/v1/spaces/" + space + "/deploy")), "POST", parts),
        bearer);
  }

  /** jasmine's switch, on v1 of the airlock addressed through the space. */
  private HttpResponse<String> setOpened(String space, String airlock, boolean opened) {
    return setOpened(jasmine, space, airlock, "v1", opened);
  }

  private HttpResponse<String> setOpened(
      String bearer, String space, String airlock, String version, boolean opened) {
    return putOpened(bearer, space, airlock, version, "{\"opened\":" + opened + "}");
  }

  private HttpResponse<String> putOpened(
      String bearer, String space, String airlock, String version, String body) {
    return send(
        HttpRequest.newBuilder(
                uri(
                    "/v1/spaces/"
                        + space
                        + "/airlocks/"
                        + airlock
                        + "/versions/"
                        + version
                        + "/opened"))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body)),
        bearer);
  }

  /** v1 of the airlock in build-lab, as its developer reads it. */
  private JsonNode version(String airlock) {
    return version(airlock, "v1");
  }

  /** A version of the airlock in build-lab, as its developer reads it on the versions' route. */
  private JsonNode version(String airlock, String version) {
    HttpResponse<String> response =
        get(jasmine, SPACE + "/airlocks/" + airlock + "/versions/" + version);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readTree(response.body());
  }

  /** The record of v1 of the airlock in build-lab, newest first. */
  private List<VersionEvent> events(String airlock) {
    return events(airlock, "v1");
  }

  /** The record of a version of the airlock in build-lab, newest first. */
  private List<VersionEvent> events(String airlock, String version) {
    return events.list(SPACE_ID, airlock, version, null, null);
  }

  /** The one opened version of the airlock in the list. */
  private static JsonNode opened(HttpResponse<String> response, String airlock) {
    List<JsonNode> theirs =
        JSON.readTree(response.body())
            .valueStream()
            .filter(entry -> entry.path("airlock_id").asString().equals(airlock))
            .toList();
    assertThat(theirs).hasSize(1);
    return theirs.getFirst();
  }

  /**
   * What a builder sends to build {@code name} from v1 of the airlock: a model the airlock defines,
   * a prompt of their own, one of the two tools v1 lists and one tester.
   */
  private static BuildFormDTO form(String airlock, String name) {
    return new BuildFormDTO(
        airlock,
        "v1",
        name,
        "Summer contracts.",
        "qwen",
        "You answer about summer contracts.",
        List.of("read_records"),
        List.of("eric@example.com"));
  }

  private static String versionsOf(String space) {
    return "/v1/spaces/" + space + "/build/versions";
  }

  private HttpResponse<String> build(String bearer, String space, BuildFormDTO form) {
    return send(
        HttpRequest.newBuilder(uri(versionsOf(space)))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(form))),
        bearer);
  }

  /** The draft the form builds in build-lab, as the build answers it. */
  private JsonNode built(String bearer, BuildFormDTO form) {
    HttpResponse<String> response = build(bearer, SPACE_ID, form);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    return JSON.readTree(response.body());
  }

  /** A save of the built version of build-lab the form names, sent with the page it was read at. */
  private HttpResponse<String> save(String bearer, BuildFormDTO form, JsonNode readAt) {
    return save(bearer, SPACE_ID, form.airlockId(), form.version(), form, readAt);
  }

  /**
   * @param readAt the version as read before the save, for its {@code If-Match}; null sends none
   */
  private HttpResponse<String> save(
      String bearer,
      String space,
      String airlock,
      String version,
      BuildFormDTO form,
      JsonNode readAt) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(uri(versionsOf(space) + "/" + airlock + "/" + version))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(form)));
    if (readAt != null) {
      request.header("If-Match", "\"" + readAt.path("updated_at").asString() + "\"");
    }
    return send(request, bearer);
  }

  /** A built version of build-lab on the building route, as the caller is answered. */
  private HttpResponse<String> read(String bearer, String airlock, String version) {
    return get(bearer, versionsOf(SPACE_ID) + "/" + airlock + "/" + version);
  }

  /** The names of the built versions the caller lists for the airlock in build-lab. */
  private List<String> listed(String bearer, String airlock) {
    HttpResponse<String> response = get(bearer, versionsOf(SPACE_ID) + "?airlock=" + airlock);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readTree(response.body())
        .valueStream()
        .map(entry -> entry.path("version").asString())
        .toList();
  }

  /**
   * A built version in a state no route reaches yet, written as the building steps would leave it:
   * running since now, its builder its only tester while it is a draft.
   */
  private void builtRow(String airlock, String version, String from, String by, String state) {
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition, built_from, built_by,"
                + " state, testers, running_since) VALUES (?, ?, ?::jsonb, ?, ?, ?, ?::jsonb,"
                + " now())")
        .params(
            airlock,
            version,
            DEFINITION,
            from,
            by,
            state,
            List.of("draft", "awaiting_approval").contains(state) ? "[\"" + by + "\"]" : null)
        .update();
  }

  /** The state a later step would have left the version in: nothing takes those steps yet. */
  private void setState(String airlock, String version, String state) {
    assertThat(
            db.sql("UPDATE airlock_versions SET state = ? WHERE airlock_id = ? AND version = ?")
                .params(state, airlock, version)
                .update())
        .isEqualTo(1);
  }

  /** What a deploy of the opened version would leave on a version that no longer fits it. */
  private void setInvalid(String airlock, String version, String reason) {
    assertThat(
            db.sql(
                    "UPDATE airlock_versions SET invalid_reason = ? WHERE airlock_id = ? AND"
                        + " version = ?")
                .params(reason, airlock, version)
                .update())
        .isEqualTo(1);
  }

  /** The answer without the fields named: those that hold a time, or are compared apart. */
  private static JsonNode without(JsonNode answer, String... fields) {
    ObjectNode copy = ((ObjectNode) answer).deepCopy();
    copy.remove(List.of(fields));
    return copy;
  }

  /**
   * A caller no sign-in of the test realm gives, on the route itself: the token's claims and what
   * the realm grants it.
   */
  private MvcResult buildAs(Map<String, Object> claims, String authority, BuildFormDTO form)
      throws Exception {
    return mvc.perform(
            post(versionsOf(SPACE_ID))
                .with(
                    jwt()
                        .jwt(token -> claims.forEach(token::claim))
                        .authorities(
                            authority == null
                                ? List.of()
                                : List.of(new SimpleGrantedAuthority(authority))))
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(form)))
        .andReturn();
  }

  private static List<String> errors(MvcResult result) throws Exception {
    return JSON.readTree(result.getResponse().getContentAsString())
        .path("errors")
        .valueStream()
        .map(JsonNode::asString)
        .toList();
  }

  /** An airlock id no other test uses. */
  private static String unique() {
    return "hr-" + UUID.randomUUID().toString().substring(0, 8);
  }

  private void created(String bearer, String path, String body) {
    HttpResponse<String> response =
        send(
            HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)),
            bearer);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
  }

  private HttpResponse<String> put(String bearer, String path, String body) {
    return send(
        HttpRequest.newBuilder(uri(path))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body)),
        bearer);
  }

  private static Stream<String> errors(HttpResponse<String> response) {
    return JSON.readTree(response.body()).path("errors").valueStream().map(JsonNode::asString);
  }

  private static String detail(HttpResponse<String> response) {
    return JSON.readTree(response.body()).path("detail").asString();
  }

  private HttpResponse<String> get(String bearer, String path) {
    return send(HttpRequest.newBuilder(uri(path)).GET(), bearer);
  }

  private URI uri(String path) {
    return URI.create("http://localhost:" + port + path);
  }

  private static HttpResponse<String> send(HttpRequest.Builder request, String bearer) {
    return Http.send(Http.bearer(request, bearer).build());
  }
}
