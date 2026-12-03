package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.builder.VersionEvent;
import com.reportix.aisolate.backend.domain.builder.VersionEvents;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import com.reportix.aisolate.plugins.testing.PluginJars;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A developer opens a deployed version for building and closes it again; a builder of the space
 * reads what an opened version offers. jasmine develops build-lab, guest builds in it. Each test
 * creates and deploys an airlock of its own, so none stands on what another left.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=builders")
// A database of its own: the model defined here for all of AIsolate would reach every other
// class's airlocks.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BuildIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String SPACE_ID = "build-lab";

  private static final String SPACE = "/v1/spaces/" + SPACE_ID;

  private static final String OPENED = SPACE + "/build/opened";

  private static final String DATA_SOURCE =
      """
      "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/hr",
                       "secret_ref":"%s-ds-acme-hr-abc123"}]
      """;

  /** Three tools: the HR plugin's two and the payroll plugin's one, all reading acme_hr. */
  private static final byte[] CODE =
      PluginJars.buildJar(PluginJars.compile(PluginJars.HR_TOOLS, PluginJars.PAYROLL_TOOLS));

  /**
   * v1 of an airlock: it lists two of the three tools its code publishes, answers with granite and
   * defines mistral for itself alone.
   */
  private static final String PROJECT =
      """
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: %1$s-v1}
      spec:
        airlock: %1$s
        version: v1
        description: Answers HR questions.
        llm: granite
        prompt: You are the HR assistant.
        tools: [read_records, export_payslips]
        llms:
          - {id: mistral, provider: ollama, url: "http://ollama:11434", model: "mistral-small3.2"}
      """;

  /** The airlock's own models: qwen, and a granite of its own before the space's. */
  private static final String AIRLOCK =
      """
      {"id":"%s","name":"HR assistant",
       "llms":[{"id":"qwen","provider":"ollama","url":"http://ollama:11434","model":"qwen3.6:27b-q4_K_M"},
               {"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:3b"}]}
      """;

  private final String jasmine = Tokens.forOperator("jasmine", "password");
  private final String guest = Tokens.forOperator("guest", "password");
  private final String andrew = Tokens.forOperator("andrew", "password");

  @LocalServerPort int port;
  @Autowired VersionEvents events;

  /**
   * The admin's part: a model for all of AIsolate, the space with its developer, its builder, its
   * own granite and the data source the tools read, and a second space jasmine does not develop.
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
         "developers":["jasmine@example.com"],"builders":["guest@example.com"],
         "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"}],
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
    // the models are the airlock's, then the space's and AIsolate's, each id once and the nearest
    // definition of it, without mistral, which is the version's own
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

  /** An airlock of its own in the space, its v1 deployed with the three tools' code. */
  private String deployedAirlock(String space, String bearer) {
    String airlock = unique();
    created(bearer, "/v1/spaces/" + space + "/airlocks", AIRLOCK.formatted(airlock));
    Map<String, Object> parts = new LinkedHashMap<>();
    parts.put("jar", new Http.FilePart("project.jar", CODE));
    parts.put("documents", PROJECT.formatted(airlock));
    HttpResponse<String> deployed =
        send(
            Http.multipart(
                HttpRequest.newBuilder(uri("/v1/spaces/" + space + "/deploy")), "POST", parts),
            bearer);
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    return airlock;
  }

  /** jasmine's switch, on v1 of the airlock addressed through the space. */
  private HttpResponse<String> setOpened(String space, String airlock, boolean opened) {
    return send(
        HttpRequest.newBuilder(
                uri("/v1/spaces/" + space + "/airlocks/" + airlock + "/versions/v1/opened"))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString("{\"opened\":" + opened + "}")),
        jasmine);
  }

  /** v1 of the airlock in build-lab, as its developer reads it. */
  private JsonNode version(String airlock) {
    HttpResponse<String> response = get(jasmine, SPACE + "/airlocks/" + airlock + "/versions/v1");
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readTree(response.body());
  }

  /** The record of v1 of the airlock in build-lab, newest first. */
  private List<VersionEvent> events(String airlock) {
    return events.list(SPACE_ID, airlock, "v1", null, null);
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

  private static Stream<String> errors(HttpResponse<String> response) {
    return JSON.readTree(response.body()).path("errors").valueStream().map(JsonNode::asString);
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
