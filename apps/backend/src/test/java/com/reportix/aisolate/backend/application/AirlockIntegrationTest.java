package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.ToolJars;
import com.reportix.aisolate.config.BorrowedTool;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import com.reportix.aisolate.plugins.testing.PluginJars;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The AIsolate UI's API, driven the way the UI drives it: the admin sets up a space with its
 * developers and the roles that may ask every airlock of it, a developer creates an airlock in it,
 * which may add roles of its own, and adds named versions, each serving at once on its own
 * endpoint. An edit saves the airlock or the version in place and bumps its revision; the id and
 * the name stay. A version saved here has no code: the code comes with a deploy.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class)
@ContextConfiguration(initializers = BackendTestConfig.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AirlockIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The seeded space and its seeded airlock. */
  private static final String SPACE = "/v1/spaces/hr-acme";

  private static final String SEEDED = SPACE + "/airlocks/acme-hr";

  private static final String AIRLOCK = SPACE + "/airlocks/hr-app-1";

  /** Created by its tests: two roles, an airlock that lists one of them, then that one removed. */
  private static final String LEDGER = "/v1/spaces/ledger";

  /** Created by the lending tests: an airlock of its own with versions of every kind. */
  private static final String LENDING_LAB = "/v1/spaces/lending-lab";

  private static final String LAB_CONTRACTS = LENDING_LAB + "/airlocks/lab-contracts";

  /** Created by the borrowing tests: an airlock of lending-lab whose versions borrow. */
  private static final String LAB_BORROWER = LENDING_LAB + "/airlocks/lab-borrower";

  /**
   * A version's save refused for a borrowed tool that is not lent answers this, the tool read as
   * {@code X}: the whole body, so nothing in it tells one face from another, a time or an id of the
   * request included.
   */
  private static final String NOT_LENT =
      "{\"detail\":\"invalid form\",\"status\":400,\"title\":\"Bad Request\","
          + "\"errors\":[\"tools: X is not lent to this airlock\"]}";

  /** A borrowed tool of an airlock that exists nowhere: the face every other is compared with. */
  private static final String NOTHING_OF_THAT_ID = "ghost/read_records";

  /** lab-contracts' v1 as a deploy writes it: both HR tools. */
  private static final String LAB_VERSION =
      """
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: lab-contracts-v1}
      spec:
        airlock: lab-contracts
        version: v1
        llm: granite
        prompt: Answer from the tools.
        tools: [read_records, aggregate_records]
      """;

  private static final byte[] HR_TOOLS_JAR = PluginJars.buildPluginJar(PluginJars.HR_TOOLS);

  /** Created by the connector tests: an airlock of the seeded space that defines archive. */
  private static final String MINUTES_ARCHIVE = SPACE + "/airlocks/minutes-archive";

  /** A connector offering two of archive's tools, as the AIsolate UI sends it. */
  private static final String CONNECTOR =
      """
      {"version":"v1","description":"The council's minutes.",
       "connector":{"tool_server":"archive"},"tools":["search_minutes","read_minute"]}
      """;

  /** Created by the tests of section 4.3's sentences: an airlock of lending-lab that borrows. */
  private static final String LAB_COST = LENDING_LAB + "/airlocks/lab-cost";

  /** lab-terms__ and 54 characters: the model would see 65, one more than it takes. */
  private static final String TOO_LONG = "t".repeat(54);

  /** MCP takes a dot in a tool's name; the models do not. */
  private static final String DOTTED = "read.contract_terms";

  /** lab-terms' code: a contract tool, and the names the models cannot take. */
  private static final byte[] TERMS_JAR =
      ToolJars.publishing("TermsTools", List.of("read_contract_terms", TOO_LONG, DOTTED));

  /** lab-cost's code: its own tool, and one named as the model would see one borrowed. */
  private static final byte[] COST_JAR =
      ToolJars.publishing(
          "LabCostTools", List.of("estimate_cost", "lab-terms__read_contract_terms"));

  @LocalServerPort int port;
  @LocalManagementPort int managementPort;
  @Autowired DataSource dataSource;
  @Autowired JdbcClient db;

  private final String jasmine = Tokens.forOperator("jasmine", "password");
  private final String rita = Tokens.forOperator("andrew", "password");
  private final String auditor = Tokens.forOperator("auditor", "password");

  /** No LLM: its airlocks set their own. jasmine develops it, employees ask. */
  private static final String SPACE_FORM =
      """
      {"id":"sandbox","name":"Sandbox","description":"Try things out.",
       "developers":["jasmine@example.com"],"roles":["employee"]}
      """;

  private static final String AIRLOCK_FORM =
      """
      {"id":"hr-app-1","name":"HR app 1","description":"Pay questions."}
      """;

  /** Its LLM granite is the space's. */
  private static final String VERSION_FORM =
      """
      {"version":"v1","description":"Pay questions in EUR.",
       "tools":[],"llm":"granite",
       "prompt":"You are the HR assistant. All amounts are in EUR."}
      """;

  /** ledger-app's form as its conversations test left it, then {@code %s} inside the object. */
  private static final String LEDGER_APP_FORM =
      """
      {"id":"ledger-app","name":"Ledger app","roles":[],"callers":["ledger-chat"],
       "conversations":{"keep":true,"retention_days":30}%s}
      """;

  @ParameterizedTest
  @Order(1)
  @CsvSource({"auditor, ''", "jasmine, developer", "rita, admin"})
  void givenCaller_whenListingSpaces_thenTheSeededSpaceOnlyWhereTheyMayOpenItWithTheirRole(
      String caller, String role) {
    // Arrange: the auditor develops none, jasmine develops hr-acme, rita is the admin
    String token = Map.of("auditor", auditor, "jasmine", jasmine, "rita", rita).get(caller);

    // Act
    HttpResponse<String> response = get(token, "/v1/spaces");

    // Assert: one who develops none sees no space at all, not a 403
    assertThat(response.statusCode()).isEqualTo(200);
    List<JsonNode> seeded =
        JSON.readTree(response.body())
            .valueStream()
            .filter(s -> s.path("id").asString().equals("hr-acme"))
            .toList();
    assertThat(seeded.stream().map(s -> s.path("caller_role").asString()))
        .containsExactlyElementsOf(role.isEmpty() ? List.of() : List.of(role));
  }

  @ParameterizedTest
  @Order(1)
  @ValueSource(strings = {"/v1/directory/people?q=nor", SPACE + "/users", SEEDED + "/users"})
  void givenRemovedEndpoint_whenCalledByTheAdmin_then404(String path) {
    // Arrange / Act: the directory and the user lists are gone; developers are typed e-mails
    HttpResponse<String> response = get(rita, path);

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
  }

  @ParameterizedTest
  @Order(1)
  @CsvSource({
    "api, /readyz, true",
    "api, /actuator/prometheus, false",
    "management, /actuator/prometheus, true",
    "management, /actuator/health/readiness, true"
  })
  void givenNoToken_whenProbed_thenReadinessOnTheApiPortAndActuatorOnlyOnTheManagementPort(
      String which, String path, boolean answers) {
    // Arrange: the AIsolate UI probes the API's host; the kubelet and a scraper the management port
    int target = "api".equals(which) ? port : managementPort;

    // Act
    HttpResponse<String> response =
        Http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + target + path)).build());

    // Assert
    assertThat(response.statusCode() == 200)
        .as("%s %s: %s", which, path, response.statusCode())
        .isEqualTo(answers);
  }

  @Test
  @Order(2)
  void givenSeededAirlock_whenRead_thenItCarriesItsFormAndItsMigratedV1RunsWhatItRan() {
    // Arrange / Act: the seed is a V2 airlock that named its model; V3 made that its v1
    JsonNode space = JSON.readTree(get(jasmine, SPACE).body());
    JsonNode airlock = JSON.readTree(get(jasmine, SEEDED).body());
    JsonNode version = JSON.readTree(get(jasmine, SEEDED + "/versions/v1").body());

    // Assert: the space names its developers, roles, LLM and data sources; the airlock replaces
    // none of them
    assertThat(space.path("name").asString()).isEqualTo("HR Acme");
    assertThat(strings(space.path("developers"))).containsExactly("jasmine@example.com");
    assertThat(strings(space.path("roles"))).containsExactly("ceo");
    assertThat(space.has("members")).isFalse();
    assertThat(space.path("caller_role").asString()).isEqualTo("developer");
    assertThat(space.has("callers")).isFalse();
    assertThat(space.path("llms").path(0).path("id").asString()).isEqualTo("granite");
    assertThat(space.path("llms").path(0).path("url").asString())
        .isEqualTo("http://host.minikube.internal:11434");
    assertThat(space.has("provider") || space.has("llm_url")).isFalse();
    JsonNode dataSource = space.path("data_sources").path(0);
    assertThat(dataSource.path("id").asString()).isEqualTo("acme_hr");
    assertThat(dataSource.path("secret_ref").asString()).isEqualTo("hr-acme-ds-acme-hr-seed01");
    assertThat(dataSource.has("password") || dataSource.has("username")).isFalse();
    assertThat(airlock.path("name").asString()).isEqualTo("Acme HR assistant");
    assertThat(airlock.path("description").asString())
        .isEqualTo("Answers people, pay and HR document questions.");
    assertThat(strings(airlock.path("roles"))).containsExactly("employee");
    assertThat(airlock.has("users")).isFalse();
    assertThat(strings(airlock.path("callers"))).containsExactly("*");
    assertThat(airlock.path("llms").isEmpty()).isTrue();
    assertThat(airlock.path("data_sources").isEmpty()).isTrue();
    assertThat(airlock.path("versions").asInt()).isEqualTo(1);
    assertThat(airlock.path("revision").asInt()).isEqualTo(1);
    assertThat(airlock.path("created_by").asString()).isEqualTo("jasmine");
    assertThat(airlock.has("endpoint") || airlock.has("jar") || airlock.has("main_llm")).isFalse();
    JsonNode form = airlock.path("form");
    assertThat(form.path("id").asString()).isEqualTo("acme-hr");
    assertThat(form.has("llm") || form.has("prompt") || form.has("tools")).isFalse();
    assertThat(form.path("data_sources").isEmpty()).isTrue();
    // Its row was written before the setting and holds no such key: it keeps no conversations
    assertThat(airlock.path("conversations").path("keep").isBoolean()).isTrue();
    assertThat(airlock.path("conversations").path("keep").asBoolean()).isFalse();
    // What ran moved to v1, with the code's place and the model resolved from the space
    assertThat(version.path("airlock_id").asString()).isEqualTo("acme-hr");
    assertThat(version.path("version").asString()).isEqualTo("v1");
    assertThat(version.path("revision").asInt()).isEqualTo(1);
    assertThat(version.path("created_by").asString()).isEqualTo("jasmine");
    assertThat(version.path("endpoint").asString())
        .endsWith("/v1/spaces/hr-acme/airlocks/acme-hr/versions/v1/chat");
    assertThat(version.path("jar").isNull()).isTrue();
    JsonNode run = version.path("form");
    assertThat(run.path("llm").asString()).isEqualTo("granite");
    assertThat(run.path("prompt").asString()).startsWith("You are the Acme HR assistant.");
    assertThat(version.path("main_llm").path("from").asString()).isEqualTo("space");
    assertThat(version.path("main_llm").path("model").asString()).isEqualTo("granite4.1:8b");
    assertThat(strings(run.path("tools"))).isEmpty();
    assertThat(strings(run.path("context_preparators"))).isEmpty();
    assertThat(strings(run.path("memory_handlers"))).isEmpty();
    assertThat(strings(run.path("verifiers"))).isEmpty();
    assertThat(run.has("data_sources") || run.has("roles") || run.has("callers")).isFalse();
  }

  @Test
  @Order(3)
  void givenInvalidSpaceForm_whenCreateSpace_then400WithFieldErrorsButNoneForTheBlankName() {
    // Arrange
    String bad =
        """
        {"id":"Bad Id","name":""}
        """;

    // Act
    HttpResponse<String> response = post(rita, "/v1/spaces", bad);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .anySatisfy(e -> assertThat(e).startsWith("id:"))
        .noneMatch(e -> e.startsWith("name:"))
        .noneMatch(e -> e.startsWith("developers:") || e.startsWith("roles:"));
  }

  @Test
  @Order(4)
  void givenAdmin_whenCreateSpace_thenCreatedWithItsDevelopersAndRoles() {
    // Arrange / Act
    HttpResponse<String> created = post(rita, "/v1/spaces", SPACE_FORM);
    JsonNode spaces = JSON.readTree(get(rita, "/v1/spaces").body());

    // Assert
    assertThat(created.statusCode()).isEqualTo(201);
    JsonNode space = JSON.readTree(created.body());
    assertThat(space.path("created_by").asString()).isEqualTo("andrew");
    assertThat(space.path("description").asString()).isEqualTo("Try things out.");
    assertThat(strings(space.path("developers"))).containsExactly("jasmine@example.com");
    assertThat(strings(space.path("roles"))).containsExactly("employee");
    assertThat(space.path("llms").isEmpty()).isTrue();
    assertThat(space.has("callers") || space.has("tools") || space.has("airlocks")).isFalse();
    assertThat(spaces.valueStream().map(s -> s.path("id").asString()))
        .contains("hr-acme", "sandbox");
  }

  @Test
  @Order(5)
  void givenUnknownSpace_whenCreateAirlock_then404() {
    // Arrange / Act: the admin's 404; anyone else is no developer of it, a 403
    HttpResponse<String> response = post(rita, "/v1/spaces/no-such-space/airlocks", AIRLOCK_FORM);

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
  }

  @Test
  @Order(6)
  void givenInvalidAirlock_whenCreate_then400WithTheIdErrorButNoneForTheBlankName() {
    // Arrange
    String bad =
        """
        {"id":"HR APP","name":""}
        """;

    // Act
    HttpResponse<String> response = post(jasmine, SPACE + "/airlocks", bad);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .anySatisfy(e -> assertThat(e).startsWith("id:"))
        .noneMatch(e -> e.startsWith("name:"));
  }

  @Test
  @Order(7)
  void givenDeveloper_whenCreateThenAddVersion_thenAirlockStartsEmptyAndV1HasItsEndpoint() {
    // Arrange: the form names a model and a prompt; the airlock's form holds nothing that runs
    String form = AIRLOCK_FORM.replace("}\n", ",\"llm\":\"granite\",\"prompt\":\"Ignored.\"}\n");

    // Act: the airlock comes first; its versions after
    HttpResponse<String> response = post(jasmine, SPACE + "/airlocks", form);
    JsonNode stored = JSON.readTree(get(jasmine, AIRLOCK).body());
    JsonNode none = JSON.readTree(get(jasmine, AIRLOCK + "/versions").body());
    HttpResponse<String> added = post(jasmine, AIRLOCK + "/versions", VERSION_FORM);
    JsonNode versions = JSON.readTree(get(jasmine, AIRLOCK + "/versions").body());

    // Assert: at revision 1 without a version; v1 serves on its own endpoint, without code
    assertThat(response.statusCode()).isEqualTo(201);
    JsonNode created = JSON.readTree(response.body());
    assertThat(stored).isEqualTo(created);
    assertThat(created.path("id").asString()).isEqualTo("hr-app-1");
    assertThat(created.path("space_id").asString()).isEqualTo("hr-acme");
    assertThat(created.path("name").asString()).isEqualTo("HR app 1");
    assertThat(created.path("description").asString()).isEqualTo("Pay questions.");
    assertThat(created.path("revision").asInt()).isEqualTo(1);
    assertThat(created.path("created_by").asString()).isEqualTo("jasmine");
    // A populated space lists no role of its own on a new airlock
    assertThat(strings(created.path("roles"))).isEmpty();
    assertThat(created.path("versions").asInt()).isZero();
    assertThat(created.has("endpoint") || created.has("jar") || created.has("definition"))
        .isFalse();
    assertThat(created.path("form").has("llm")).isFalse();
    assertThat(none.isEmpty()).isTrue();
    assertThat(added.statusCode()).as(added.body()).isEqualTo(201);
    assertThat(versions.valueStream().map(v -> v.path("version").asString())).containsExactly("v1");
    JsonNode v1 = versions.get(0);
    assertThat(v1.path("airlock_id").asString()).isEqualTo("hr-app-1");
    assertThat(v1.path("description").asString()).isEqualTo("Pay questions in EUR.");
    assertThat(v1.path("revision").asInt()).isEqualTo(1);
    assertThat(v1.path("created_by").asString()).isEqualTo("jasmine");
    assertThat(v1.path("endpoint").asString())
        .endsWith("/v1/spaces/hr-acme/airlocks/hr-app-1/versions/v1/chat");
    assertThat(v1.path("jar").isNull()).isTrue();
    assertThat(v1.path("main_llm").path("from").asString()).isEqualTo("space");
    assertThat(JSON.readTree(get(jasmine, AIRLOCK).body()).path("versions").asInt()).isEqualTo(1);
  }

  static Stream<Arguments> givenIdTaken_whenCreateAgain_then409SayingItExists() {
    return Stream.of(
        arguments(
            named("a space", "/v1/spaces"),
            SPACE_FORM,
            "id",
            "A space with the id sandbox already exists."),
        // Its own cluster name is taken too: the plain answer comes first
        arguments(
            named("an airlock, in its space", SPACE + "/airlocks"),
            AIRLOCK_FORM,
            "id",
            "An airlock with the id hr-app-1 already exists in this space."),
        // Airlock ids are unique across spaces
        arguments(
            named("an airlock, in another space", "/v1/spaces/sandbox/airlocks"),
            AIRLOCK_FORM,
            "id",
            "An airlock with the id hr-app-1 already exists in space hr-acme."),
        arguments(
            named("a version", AIRLOCK + "/versions"),
            VERSION_FORM,
            "version",
            "A version named v1 already exists in this airlock."));
  }

  @ParameterizedTest
  @Order(8)
  @MethodSource
  void givenIdTaken_whenCreateAgain_then409SayingItExists(
      String path, String form, String field, String message) {
    // Arrange: each one created by the tests above

    // Act
    HttpResponse<String> response = post(rita, path, form);

    // Assert
    assertConflict(response, field, message);
  }

  @ParameterizedTest
  @Order(9)
  @CsvSource({"GET, /airlocks/hr-app-1", "PUT, /airlocks/hr-app-1"})
  void givenAirlock_whenAddressedThroughAnotherSpace_then404(String method, String path) {
    // Arrange: a valid body, so only the space decides

    // Act
    HttpResponse<String> response =
        send(method, jasmine, "/v1/spaces/sandbox" + path, AIRLOCK_FORM);

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("unknown airlock");
  }

  @Test
  @Order(10)
  void givenAirlock_whenDeveloperEditsIt_thenSavedInPlaceWithTheIdLocked() {
    // Arrange: an LLM of its own beside the space's; a save names who may ask, as the form does
    String renamed =
        """
        {"id":"hr-app-1","name":"HR app one","description":"Pay and leave questions.",
         "roles":["employee","ceo"],"callers":["*"],
         "llms":[{"id":"nomic","provider":"ollama","url":"http://ollama:11434",
                  "model":"nomic-embed-text"}]}
        """;
    String moved =
        """
        {"id":"hr-app-2","name":"HR app one"}
        """;

    // Act
    HttpResponse<String> response = put(jasmine, AIRLOCK, renamed);
    HttpResponse<String> refused = put(jasmine, AIRLOCK, moved);

    // Assert: the same airlock, one revision on
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode airlock = JSON.readTree(response.body());
    assertThat(airlock.path("name").asString()).isEqualTo("HR app one");
    assertThat(airlock.path("description").asString()).isEqualTo("Pay and leave questions.");
    assertThat(airlock.path("llms").path(0).path("model").asString()).isEqualTo("nomic-embed-text");
    assertThat(airlock.path("revision").asInt()).isEqualTo(2);
    assertThat(OffsetDateTime.parse(airlock.path("updated_at").asString()))
        .isAfter(OffsetDateTime.parse(airlock.path("created_at").asString()));
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(errors(refused)).containsExactly("id: cannot be changed");
  }

  @Test
  @Order(11)
  void givenAirlockFormNamingWhatRuns_whenSaved_thenIgnoredAndTheVersionStays() {
    // Arrange: a stale tab, or a hand-made request, sends a model, a prompt and tools
    String form =
        """
        {"id":"hr-app-1","name":"HR app one","callers":["*"],
         "llm":"gemma","prompt":"From the form.","tools":["read_records"]}
        """;
    int before = JSON.readTree(get(jasmine, AIRLOCK).body()).path("revision").asInt();

    // Act
    HttpResponse<String> response = put(jasmine, AIRLOCK, form);

    // Assert: saved; what runs is v1's and only its own save or a deploy sets it
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode saved = JSON.readTree(response.body());
    assertThat(saved.path("revision").asInt()).isEqualTo(before + 1);
    assertThat(saved.path("form").has("llm")).isFalse();
    JsonNode v1 = JSON.readTree(get(jasmine, AIRLOCK + "/versions/v1").body());
    assertThat(v1.path("form").path("llm").asString()).isEqualTo("granite");
    assertThat(v1.path("revision").asInt()).isEqualTo(1);
  }

  @Test
  @Order(12)
  void givenAirlock_whenVersionCreated_thenV2AtRevisionOneOnItsOwnEndpoint() {
    // Arrange
    String v2 = versionForm("v2");

    // Act
    HttpResponse<String> response = post(jasmine, AIRLOCK + "/versions", v2);
    JsonNode versions = JSON.readTree(get(jasmine, AIRLOCK + "/versions").body());

    // Assert: listed by name, and the airlock counts both
    assertThat(response.statusCode()).isEqualTo(201);
    JsonNode created = JSON.readTree(response.body());
    assertThat(created.path("version").asString()).isEqualTo("v2");
    assertThat(created.path("revision").asInt()).isEqualTo(1);
    assertThat(created.path("endpoint").asString())
        .endsWith("/v1/spaces/hr-acme/airlocks/hr-app-1/versions/v2/chat");
    assertThat(versions.valueStream().map(v -> v.path("version").asString()))
        .containsExactly("v1", "v2");
    assertThat(JSON.readTree(get(jasmine, AIRLOCK).body()).path("versions").asInt()).isEqualTo(2);
  }

  @Test
  @Order(13)
  void givenVersion_whenSavedInPlace_thenItsRevisionCountsTheSave() {
    // Arrange: the same name, another prompt and description
    String edited =
        VERSION_FORM
            .replace("All amounts are in EUR.", "Amounts are in EUR.")
            .replace("Pay questions in EUR.", "Pay questions.");

    // Act
    HttpResponse<String> response = put(jasmine, AIRLOCK + "/versions/v1", edited);
    JsonNode v2 = JSON.readTree(get(jasmine, AIRLOCK + "/versions/v2").body());

    // Assert: the same version, one revision on; v2 is untouched
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode v1 = JSON.readTree(response.body());
    assertThat(v1.path("version").asString()).isEqualTo("v1");
    assertThat(v1.path("revision").asInt()).isEqualTo(2);
    assertThat(v1.path("description").asString()).isEqualTo("Pay questions.");
    assertThat(v1.path("form").path("prompt").asString())
        .isEqualTo("You are the HR assistant. Amounts are in EUR.");
    assertThat(OffsetDateTime.parse(v1.path("updated_at").asString()))
        .isAfter(OffsetDateTime.parse(v1.path("created_at").asString()));
    assertThat(v2.path("revision").asInt()).isEqualTo(1);
  }

  @ParameterizedTest
  @Order(17)
  @CsvSource({"GET, v9", "PUT, v9"})
  void givenUnknownVersion_whenAddressed_then404UnknownVersion(String method, String version) {
    // Arrange / Act
    HttpResponse<String> response =
        send(method, jasmine, AIRLOCK + "/versions/" + version, VERSION_FORM);

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("unknown version");
  }

  @Test
  @Order(18)
  void givenInvalidVersionForm_whenCreateVersion_then400WithOneErrorPerField() {
    // Arrange: every field broken, a URL with a password in it, a model bringing a key
    String bad =
        """
        {"version":"V 1","context_preparators":[" "],"llm":"granite",
         "llms":[{"id":"granite","provider":"mistral",
                  "url":"http://ollama:hunter2@ollama:11434","model":"m"},
                 {"id":"gpt","provider":"openai","url":"https://api.openai.example/v1",
                  "model":"m","api_key":"sk-nope"}],"tools":[" "]}
        """;

    // Act
    HttpResponse<String> response = post(jasmine, AIRLOCK + "/versions", bad);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .contains(
            "version: 1 to 31 lowercase letters, digits or dashes, not starting or ending with a"
                + " dash",
            "context_preparators: must not contain a blank name",
            "llms[0].provider: mistral is not one of [ollama, openai, bedrock]",
            "llms[1].api_key: a version's model takes no API key; define the model on its airlock",
            "tools: must not contain a blank name")
        .anySatisfy(e -> assertThat(e).startsWith("llms[0].url: carries a password"));
    assertThat(response.body().contains("hunter2")).as("the password in the answer").isFalse();
    assertThat(response.body().contains("sk-nope")).as("the API key in the answer").isFalse();
    assertThat(JSON.readTree(get(jasmine, AIRLOCK).body()).path("versions").asInt()).isEqualTo(2);
  }

  @Test
  @Order(19)
  void givenFullNameOfAnotherAirlocksVersion_whenCreated_then409Collides() {
    // Arrange: hr-app-1-eu/v1 and hr-app-1/eu-v1 would be one resource, hr-app-1-eu-v1
    String sibling =
        """
        {"id":"hr-app-1-eu","name":"HR app 1 EU"}
        """;
    assertThat(post(jasmine, SPACE + "/airlocks", sibling).statusCode()).isEqualTo(201);
    assertThat(post(jasmine, SPACE + "/airlocks/hr-app-1-eu/versions", VERSION_FORM).statusCode())
        .isEqualTo(201);

    // Act
    HttpResponse<String> collides = post(jasmine, AIRLOCK + "/versions", versionForm("eu-v1"));

    // Assert
    assertConflict(
        collides,
        "version",
        "The name eu-v1 can't be used here: it would collide with the version hr-app-1-eu/v1 in"
            + " space hr-acme. Choose another name.");
  }

  @Test
  @Order(20)
  void givenVersion_whenRenamed_then400CannotChange() {
    // Arrange
    String renamed = VERSION_FORM.replace("\"version\":\"v1\"", "\"version\":\"v1-renamed\"");

    // Act
    HttpResponse<String> response = put(jasmine, AIRLOCK + "/versions/v1", renamed);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response)).containsExactly("version: cannot change; create a version");
  }

  @ParameterizedTest
  @Order(14)
  @CsvSource({"GET", "PUT"})
  void givenUnknownAirlock_whenAddressed_then404UnknownAirlock(String method) {
    // Arrange / Act
    HttpResponse<String> response =
        send(method, jasmine, SPACE + "/airlocks/hr-app-9", AIRLOCK_FORM.replace("-1", "-9"));

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo("unknown airlock");
  }

  @Test
  @Order(15)
  void givenPasswordInLlmUrlAndForeignSecret_whenSaved_then400NeverEchoingThePassword() {
    // Arrange: the form is valid but for the password in its model's URL and a data source naming
    // the seeded airlock's Secret, which hr-app-1 does not own (it stores no acme_hr)
    String bad =
        """
        {"id":"hr-app-1","callers":["*"],
         "llms":[{"id":"granite","provider":"ollama",
                  "url":"http://ollama:hunter2@ollama:11434","model":"m"}],
         "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/hr",
                          "secret_ref":"hr-acme-ds-acme-hr-seed01"}]}
        """;

    // Act
    HttpResponse<String> response = put(jasmine, AIRLOCK, bad);

    // Assert: both fields are named, the password is nowhere in the answer
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .satisfiesExactly(
            e -> assertThat(e).startsWith("llms[0].url: carries a password"),
            e ->
                assertThat(e)
                    .isEqualTo("data_sources[0].secret_ref: not a Secret of this airlock"));
    assertThat(response.body().contains("hunter2")).as("the password in the answer").isFalse();
  }

  @Test
  @Order(15)
  void givenNoCluster_whenASecretIsTyped_thenRefused() {
    // Arrange: a new airlock with a tool server, its client secret typed
    String typed =
        """
        {"id":"hr-archive","name":"Archive","callers":["*"],
         "tool_servers":[{"id":"archive","url":"https://archive.internal.example/mcp",
                          "audience":"archive-api","client_secret":"ts-n0-cluster-Q7"}]}
        """;

    // Act
    HttpResponse<String> response = post(jasmine, SPACE + "/airlocks", typed);

    // Assert: a secret has nowhere to go without a cluster, and nothing is saved
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            "tool_servers[0].client_secret: no cluster is configured to keep it in a Secret");
    assertThat(response.body().contains("ts-n0-cluster-Q7"))
        .as("the client secret in the answer")
        .isFalse();
    assertThat(get(jasmine, SPACE + "/airlocks/hr-archive").statusCode()).isEqualTo(404);
  }

  static Stream<Arguments> givenFormJustRead_whenSavedTwiceWithWhatItRead_then200Then409() {
    return Stream.of(
        // The space's own form is the admin's to save
        arguments(named("a space", SPACE), "", "rita"),
        arguments(named("an airlock", AIRLOCK), "", "jasmine"),
        // A version's form is under form: the rest is read-only
        arguments(named("a version", AIRLOCK + "/versions/v2"), "/form", "jasmine"));
  }

  @ParameterizedTest
  @Order(16)
  @MethodSource
  void givenFormJustRead_whenSavedTwiceWithWhatItRead_then200Then409(
      String path, String form, String saver) {
    // Arrange: the UI sends back what it read, quoted as an ETag
    String token = saver.equals("rita") ? rita : jasmine;
    JsonNode read = JSON.readTree(get(token, path).body());
    String ifMatch = "\"" + read.path("updated_at").asString() + "\"";
    String body = JSON.writeValueAsString(read.at(form));

    // Act
    HttpResponse<String> first = putIfMatch(token, path, body, ifMatch);
    HttpResponse<String> second = putIfMatch(token, path, body, ifMatch);
    JsonNode stored = JSON.readTree(get(token, path).body());

    // Assert: a current value saves; the first save made it stale, and still stands
    assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
    assertConflict(
        second,
        "updated_at",
        "Saved by someone else since you opened it; reload it and save again.");
    assertThat(stored.path("updated_at")).isEqualTo(JSON.readTree(first.body()).path("updated_at"));
  }

  static Stream<Arguments> givenTwoCreatesRacingForOneId_whenBothInsert_thenOne201AndOne409() {
    return Stream.of(
        arguments(named("space", "/v1/spaces"), SPACE_FORM.replace("sandbox", "raced")),
        arguments(
            named("airlock", SPACE + "/airlocks"), AIRLOCK_FORM.replace("hr-app-1", "raced-app")));
  }

  @ParameterizedTest
  @Order(21)
  @MethodSource
  void givenTwoCreatesRacingForOneId_whenBothInsert_thenOne201AndOne409(String path, String body)
      throws Exception {
    // Arrange: both requests released together; the names lock makes one wait for the other
    CountDownLatch go = new CountDownLatch(1);
    Callable<Integer> create =
        () -> {
          go.await();
          return post(rita, path, body).statusCode();
        };

    // Act
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<Integer> first = pool.submit(create);
      Future<Integer> second = pool.submit(create);
      go.countDown();

      // Assert: neither is a 500
      assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(201, 409);
    }
  }

  @Test
  @Order(22)
  void givenRoleNotOfTheSpace_whenCreateAirlock_thenCreatedWithItAsItsOwn() {
    // Arrange: intern is no role of hr-acme; its holders may ask this airlock alone
    String own =
        """
        {"id":"intern-app","name":"Intern app","roles":["intern"]}
        """;

    // Act
    HttpResponse<String> response = post(jasmine, SPACE + "/airlocks", own);

    // Assert
    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(strings(JSON.readTree(response.body()).path("roles"))).containsExactly("intern");
  }

  @Test
  @Order(24)
  void givenNoCaller_whenUpdateAirlock_then400NeverWidenedToAny() {
    // Arrange: a save in place has no default, it names its callers
    String form = "{\"id\":\"hr-app-1\",\"name\":\"HR app one\",\"roles\":[],\"callers\":[]}";

    // Act
    HttpResponse<String> response = put(jasmine, AIRLOCK, form);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response)).containsExactly("callers: must name at least one calling client");
  }

  @Test
  @Order(25)
  void givenRoleListedOnAnAirlock_whenRemovedFromTheSpace_thenSavedAndTheAirlockKeepsIt() {
    // Arrange: a space of two roles, whose airlock also lists founder as its own
    String ledger =
        """
        {"id":"ledger","name":"Ledger","roles":["employee","founder"]}
        """;
    assertThat(post(rita, "/v1/spaces", ledger).statusCode()).isEqualTo(201);
    assertThat(
            post(
                    rita,
                    LEDGER + "/airlocks",
                    "{\"id\":\"ledger-app\",\"name\":\"Ledger app\"," + "\"roles\":[\"founder\"]}")
                .statusCode())
        .isEqualTo(201);
    String withoutFounder = ledger.replace(",\"founder\"", "");

    // Act
    HttpResponse<String> response = put(rita, LEDGER, withoutFounder);

    // Assert: no "remove it there first": founders may still ask ledger-app, and it alone
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(strings(JSON.readTree(response.body()).path("roles"))).containsExactly("employee");
    assertThat(
            strings(JSON.readTree(get(rita, LEDGER + "/airlocks/ledger-app").body()).path("roles")))
        .containsExactly("founder");
  }

  @Test
  @Order(26)
  void givenAirlockSavedWithNoOwnRole_whenSaved_thenStoredWithNone() {
    // Arrange: ledger-app drops founder and narrows its callers
    String narrowed =
        """
        {"id":"ledger-app","name":"Ledger app","roles":[],"callers":["ledger-chat"]}
        """;

    // Act
    HttpResponse<String> airlock = put(rita, LEDGER + "/airlocks/ledger-app", narrowed);

    // Assert
    assertThat(airlock.statusCode()).isEqualTo(200);
    JsonNode saved = JSON.readTree(airlock.body());
    assertThat(strings(saved.path("roles"))).isEmpty();
    assertThat(strings(saved.path("callers"))).containsExactly("ledger-chat");
  }

  @Test
  @Order(27)
  void givenAnAirlock_whenSavedWithConversations_thenReadBack() {
    // Arrange: ledger-app as its last save left it, now keeping conversations
    String app = LEDGER + "/airlocks/ledger-app";
    String form =
        """
        {"id":"ledger-app","name":"Ledger app","roles":[],"callers":["ledger-chat"],
         "conversations":{"keep":true,"retention_days":%d}}
        """;
    JsonNode kept = JSON.readTree("{\"keep\":true,\"retention_days\":30}");

    // Act
    HttpResponse<String> saved = put(rita, app, form.formatted(30));
    JsonNode read = JSON.readTree(get(rita, app).body());
    HttpResponse<String> refused = put(rita, app, form.formatted(0));
    JsonNode after = JSON.readTree(get(rita, app).body());

    // Assert: the row answers what was saved; kept for no day is refused, and the row stays
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(read.path("conversations")).isEqualTo(kept);
    assertThat(read.path("form").path("conversations")).isEqualTo(kept);
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(errors(refused)).containsExactly("conversations.retention_days: at least 1");
    assertThat(after.path("conversations")).isEqualTo(kept);
  }

  @Test
  @Order(28)
  void givenSpaceWithoutRoles_whenCreateAirlock_thenCreatedThatNoOneMayAskYet() {
    // Arrange: a space by name only
    String empty = "/v1/spaces/empty-space";
    HttpResponse<String> space =
        post(rita, "/v1/spaces", "{\"id\":\"empty-space\",\"name\":\"Empty space\"}");

    // Act
    HttpResponse<String> response =
        post(rita, empty + "/airlocks", "{\"id\":\"empty-app\",\"name\":\"Empty app\"}");

    // Assert: allowed, just useless until roles are listed on the space or the airlock
    assertThat(space.statusCode()).isEqualTo(201);
    assertThat(strings(JSON.readTree(space.body()).path("developers"))).isEmpty();
    assertThat(strings(JSON.readTree(space.body()).path("roles"))).isEmpty();
    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(strings(JSON.readTree(response.body()).path("roles"))).isEmpty();
    // The name the UI shows comes from the token's name claim, stored beside the username.
    assertThat(JSON.readTree(response.body()).path("created_by").asString()).isEqualTo("andrew");
    assertThat(JSON.readTree(response.body()).path("created_by_name").asString())
        .isEqualTo("Andrew Hale");
  }

  @Test
  @Order(29)
  void givenAnAirlock_whenSavedWithToolCallers_thenReadBackAndASaveWithoutThemLeavesNone() {
    // Arrange: ledger-app opens its tools to one agent, then a save sends no such key; the seeded
    // airlock's row was stored before the field
    String app = LEDGER + "/airlocks/ledger-app";

    // Act
    HttpResponse<String> saved =
        put(rita, app, LEDGER_APP_FORM.formatted(",\"tool_callers\":[\"agents\"]"));
    JsonNode read = JSON.readTree(get(rita, app).body());
    HttpResponse<String> without = put(rita, app, LEDGER_APP_FORM.formatted(""));
    JsonNode after = JSON.readTree(get(rita, app).body());
    JsonNode seeded = JSON.readTree(get(jasmine, SEEDED).body());

    // Assert: a list wherever the AIsolate UI reads it, empty when none
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(strings(JSON.readTree(saved.body()).path("tool_callers"))).containsExactly("agents");
    assertThat(strings(read.path("tool_callers"))).containsExactly("agents");
    assertThat(strings(read.path("form").path("tool_callers"))).containsExactly("agents");
    assertThat(List.copyOf(read.propertyNames()))
        .containsSequence("clients", "tool_callers", "llms");
    assertThat(without.statusCode()).as(without.body()).isEqualTo(200);
    assertThat(after.path("tool_callers").isArray()).isTrue();
    assertThat(after.path("tool_callers").isEmpty()).isTrue();
    assertThat(after.path("form").path("tool_callers").isEmpty()).isTrue();
    assertThat(seeded.path("tool_callers").isArray()).isTrue();
    assertThat(seeded.path("tool_callers").isEmpty()).isTrue();
  }

  @ParameterizedTest
  @Order(29)
  @CsvSource(
      delimiter = '|',
      value = {
        "\"*\"|tool_callers: * is no wildcard: list each client id",
        "\" \"|tool_callers: must not contain a blank client id",
        "\"agents\",\"agents\"|tool_callers: lists agents twice"
      })
  void givenABadToolCallerList_whenSaved_then400InTheLoadersWords(String list, String expected) {
    // Arrange: what the loader the pods start with would refuse, refused here first
    String form = LEDGER_APP_FORM.formatted(",\"tool_callers\":[" + list + "]");

    // Act
    HttpResponse<String> response = put(rita, LEDGER + "/airlocks/ledger-app", form);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response)).containsExactly(expected);
  }

  @Test
  @Order(30)
  void givenClusterNameOfAnAirlock_whenCreateSpace_then409NamingTheClash() {
    // Arrange: the seeded airlock's pods and Secrets are named hr-acme-acme-hr-…
    String clash = "{\"id\":\"hr-acme-acme-hr\",\"name\":\"Clash\"}";

    // Act
    HttpResponse<String> response = post(rita, "/v1/spaces", clash);

    // Assert
    assertConflict(
        response,
        "id",
        "The id hr-acme-acme-hr can't be used here: it would collide with the airlock"
            + " acme-hr in space hr-acme. Choose another id.");
  }

  @ParameterizedTest
  @Order(31)
  @CsvSource(
      delimiter = '|',
      value = {"acme-acme-hr | the airlock acme-hr in space hr-acme", "acme | the space hr-acme"})
  void givenClusterNameTaken_whenCreateAirlockInAnotherSpace_then409NamingTheClash(
      String id, String other) {
    // Arrange: space hr with this airlock would name its objects like the seeded ones
    post(rita, "/v1/spaces", "{\"id\":\"hr\",\"name\":\"HR\"}");

    // Act
    HttpResponse<String> response =
        post(rita, "/v1/spaces/hr/airlocks", "{\"id\":\"" + id + "\",\"name\":\"X\"}");

    // Assert
    assertConflict(
        response,
        "id",
        "The id "
            + id
            + " can't be used here: it would collide with "
            + other
            + ". Choose another"
            + " id.");
  }

  static Stream<Arguments> givenNameWhoseIdWouldCollide_whenCreatedWithoutId_thenTheIdStepsPast() {
    return Stream.of(
        // hr-acme-acme-hr is the cluster name of the seeded hr-acme/acme-hr
        arguments(named("a space", "/v1/spaces"), "HR Acme Acme HR", "hr-acme-acme-hr-2"),
        // hr/acme-acme-hr would be named like the seeded hr-acme/acme-hr, and
        // hr/acme-acme-hr-2 like the space hr-acme-acme-hr-2 the first case created
        arguments(named("an airlock", "/v1/spaces/hr/airlocks"), "Acme Acme HR", "acme-acme-hr-3"));
  }

  @ParameterizedTest
  @Order(33)
  @MethodSource
  void givenNameWhoseIdWouldCollide_whenCreatedWithoutId_thenTheIdStepsPast(
      String path, String name, String id) {
    // Arrange: the AIsolate UI sends no id, so its user could not fix a collision
    post(rita, "/v1/spaces", "{\"id\":\"hr\",\"name\":\"HR\"}");

    // Act
    HttpResponse<String> response = post(rita, path, "{\"name\":\"" + name + "\"}");

    // Assert
    assertThat(response.statusCode()).isEqualTo(201);
    assertThat(JSON.readTree(response.body()).path("id").asString()).isEqualTo(id);
  }

  @Test
  @Order(34)
  void givenAnotherCreateHoldingTheNames_whenCreateAirlock_thenItWaitsAndSeesWhatThatOneAdded()
      throws Exception {
    // Arrange: a create in flight, as the backend runs one, adding the space hr-acme-lock-app
    try (Connection inFlight = dataSource.getConnection();
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      inFlight.setAutoCommit(false);
      try (Statement sql = inFlight.createStatement()) {
        sql.execute("SELECT pg_advisory_xact_lock(" + SpaceRepository.NAMES_LOCK + ")");
        sql.execute("INSERT INTO spaces (id, name) VALUES ('hr-acme-lock-app', 'Lock')");
      }

      // Act: an airlock whose cluster name that space would take
      Future<HttpResponse<String>> create =
          pool.submit(
              () -> post(jasmine, SPACE + "/airlocks", "{\"id\":\"lock-app\",\"name\":\"L\"}"));
      boolean waited = queuesBehind(inFlight);
      inFlight.commit();

      // Assert: it waited for the lock, then found the space; without it, both would pass
      assertThat(waited).isTrue();
      assertConflict(
          create.get(),
          "id",
          "The id lock-app can't be used here: it would collide with the space"
              + " hr-acme-lock-app. Choose another id.");
    }
  }

  @Test
  @Order(35)
  void givenVersionsResolvingTheSpacesLlm_whenSpaceSavedWithoutIt_then400NamingThemAndKept() {
    // Arrange: two airlocks' v1 answer with the space's granite; neither level defines it
    String space =
        """
        {"id":"llm-home","name":"LLM home","roles":["employee"]%s}
        """;
    String llm =
        ",\"llms\":[{\"id\":\"granite\",\"provider\":\"ollama\",\"url\":\"http://ollama:11434\","
            + "\"model\":\"granite4.1:8b\"}]";
    String home = "/v1/spaces/llm-home";
    assertThat(post(rita, "/v1/spaces", space.formatted(llm)).statusCode()).isEqualTo(201);
    for (String id : List.of("llm-app", "llm-app-2")) {
      assertThat(
              post(rita, home + "/airlocks", "{\"id\":\"" + id + "\",\"name\":\"LLM app\"}")
                  .statusCode())
          .isEqualTo(201);
      answersWith(home, id, "granite");
    }

    // Act
    HttpResponse<String> response = put(rita, home, space.formatted(""));

    // Assert: the controller would hold both back; the space keeps its LLM
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            "llms: llm-home/llm-app-2/v1 and llm-home/llm-app/v1 would have no model granite;"
                + " define it on their airlock or version first");
    assertThat(JSON.readTree(get(rita, home).body()).path("llms").path(0).path("id").asString())
        .isEqualTo("granite");
  }

  @Test
  @Order(36)
  void givenLlmMovedToTheAirlocks_whenOneSavedWithoutIt_then400AndTheSpaceSaveWentThrough() {
    // Arrange: the admin moves the LLM from the space to the airlocks, in that order
    String home = "/v1/spaces/llm-home";
    String airlock =
        """
        {"id":"%s","name":"LLM app","callers":["*"]%s}
        """;
    String llm =
        ",\"llms\":[{\"id\":\"granite\",\"provider\":\"ollama\",\"url\":\"http://ollama:11434\","
            + "\"model\":\"granite4.1:8b\"}]";
    for (String id : List.of("llm-app", "llm-app-2")) {
      assertThat(put(rita, home + "/airlocks/" + id, airlock.formatted(id, llm)).statusCode())
          .isEqualTo(200);
    }
    HttpResponse<String> spaceCleared =
        put(rita, home, "{\"id\":\"llm-home\",\"name\":\"LLM home\"}");

    // Act
    HttpResponse<String> response =
        put(rita, home + "/airlocks/llm-app", airlock.formatted("llm-app", ""));

    // Assert
    assertThat(spaceCleared.statusCode()).as(spaceCleared.body()).isEqualTo(200);
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            "llms: llm-home/llm-app/v1 would have no model granite; define it on their space or"
                + " version first");
  }

  @Test
  @Order(37)
  void givenLongSpaceId_whenAirlockOrVersionNamedPast63Characters_then400NamingTheLength() {
    // Arrange: 22 characters of space; Kubernetes names a version's MCP server
    // <space>-<airlock>-<version>-mcp-server, at most 63 characters
    String space = "/v1/spaces/acme-financial-holding";
    assertThat(
            post(
                    rita,
                    "/v1/spaces",
                    "{\"id\":\"acme-financial-holding\",\"name\":\"Acme\",\"llms\":[{\"id\":"
                        + "\"granite\",\"provider\":\"ollama\",\"url\":\"http://ollama:11434\","
                        + "\"model\":\"g\"}]}")
                .statusCode())
        .isEqualTo(201);

    // Act
    HttpResponse<String> airlock =
        post(
            rita,
            space + "/airlocks",
            "{\"id\":\"acme-hr-assistant-for-employees-at\",\"name\":\"X\"}");
    String fits = "acme-hr-assistant-for-empl";
    HttpResponse<String> fitting =
        post(rita, space + "/airlocks", "{\"id\":\"" + fits + "\",\"name\":\"X\"}");
    String versions = space + "/airlocks/" + fits + "/versions";
    HttpResponse<String> v1 = post(rita, versions, "{\"version\":\"v1\",\"llm\":\"granite\"}");
    HttpResponse<String> v10 = post(rita, versions, "{\"version\":\"v10\",\"llm\":\"granite\"}");

    // Assert: the controller would refuse both; the backend says so before anything is saved
    assertThat(airlock.statusCode()).isEqualTo(400);
    assertThat(errors(airlock))
        .containsExactly(
            "id: at most 26 characters in the space acme-financial-holding: its versions run as"
                + " <space>-<airlock>-<version>-mcp-server, and Kubernetes allows 63");
    assertThat(fitting.statusCode()).as(fitting.body()).isEqualTo(201);
    assertThat(v1.statusCode()).as(v1.body()).isEqualTo(201);
    assertThat(v10.statusCode()).isEqualTo(400);
    assertThat(errors(v10))
        .containsExactly(
            "version: it would run as"
                + " acme-financial-holding-acme-hr-assistant-for-empl-v10-mcp-server, 64"
                + " characters; Kubernetes allows 63 (shorten the space, the airlock or the version"
                + " name)");
  }

  @Test
  @Order(38)
  void givenGlobalLlm_whenAVersionAnswersWithIt_thenItResolvesFromGlobalAndItsDeleteWaits() {
    // Arrange: gemma is the install's; v1 of an airlock of the seeded space names it
    String gemma =
        """
        {"id":"gemma","provider":"ollama","url":"http://ollama:11434","model":"gemma3:4b"}
        """;
    HttpResponse<String> created = post(rita, "/v1/llms", gemma);
    HttpResponse<String> again = post(rita, "/v1/llms", gemma);
    HttpResponse<String> invalid =
        post(rita, "/v1/llms", "{\"id\":\"Gemma\",\"provider\":\"vllm\",\"url\":\"\"}");
    assertThat(
            post(jasmine, SPACE + "/airlocks", "{\"id\":\"global-app\",\"name\":\"G\"}")
                .statusCode())
        .isEqualTo(201);
    answersWith(SPACE, "global-app", "gemma");
    String app = SPACE + "/airlocks/global-app";
    HttpResponse<String> version = get(jasmine, app + "/versions/v1");
    String readAt = JSON.readTree(created.body()).path("updated_at").asString();
    JsonNode listed = JSON.readTree(get(jasmine, app + "/versions").body());
    JsonNode llms = JSON.readTree(get(jasmine, "/v1/llms").body());

    // Act
    HttpResponse<String> stale =
        putIfMatch(rita, "/v1/llms/gemma", gemma, "\"2020-01-01T00:00:00Z\"");
    HttpResponse<String> edited =
        putIfMatch(
            rita, "/v1/llms/gemma", gemma.replace("gemma3:4b", "gemma3:12b"), "\"" + readAt + "\"");
    HttpResponse<String> refused = send("DELETE", rita, "/v1/llms/gemma", "");
    answersWith(SPACE, "global-app", "granite");
    HttpResponse<String> deleted = send("DELETE", rita, "/v1/llms/gemma", "");

    // Assert
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    assertThat(again.statusCode()).isEqualTo(409);
    assertThat(errors(again)).containsExactly("id: a model gemma already exists");
    assertThat(invalid.statusCode()).isEqualTo(400);
    assertThat(errors(invalid))
        .containsExactly(
            "id: 1 to 41 lowercase letters, digits, _ or -, starting with a letter or digit",
            "provider: vllm is not one of [ollama, openai, bedrock]",
            "url: required",
            "model: required");
    assertThat(JSON.readTree(version.body()).path("main_llm").path("from").asString())
        .isEqualTo("global");
    assertThat(listed.valueStream().map(v -> v.path("main_llm").path("model").asString()))
        .containsExactly("gemma3:4b");
    assertThat(llms.valueStream().map(l -> l.path("id").asString())).contains("gemma");
    assertThat(JSON.readTree(get(jasmine, "/v1/llms/nope").body()).path("detail").asString())
        .isEqualTo("no model named nope");
    assertThat(stale.statusCode()).isEqualTo(409);
    assertThat(errors(stale))
        .containsExactly(
            "updated_at: Saved by someone else since you opened it; reload it and save again.");
    assertThat(JSON.readTree(edited.body()).path("model").asString()).isEqualTo("gemma3:12b");
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(errors(refused))
        .containsExactly(
            "id: hr-acme/global-app/v1 would have no model gemma; define it on its space first");
    assertThat(deleted.statusCode()).isEqualTo(204);
    assertThat(get(jasmine, "/v1/llms/gemma").statusCode()).isEqualTo(404);
  }

  @Test
  @Order(39)
  void givenGatewayForm_whenCreated_thenItReadsBackAsSavedWithItsModelsAndItsOpenAiBaseUrl() {
    // Arrange: granite is the seeded space's; reporting may name the person it asks for
    assertThat(
            post(jasmine, SPACE + "/airlocks", "{\"id\":\"gateway-catalogue\",\"name\":\"Models\"}")
                .statusCode())
        .isEqualTo(201);
    String versions = SPACE + "/airlocks/gateway-catalogue/versions";
    String gateway =
        """
        {"version":"v1","description":"The models our systems call.",
         "gateway":{"models":["granite"],"on_behalf_of":["reporting"]}}
        """;

    // Act
    HttpResponse<String> created = post(jasmine, versions, gateway);
    HttpResponse<String> withPrompt =
        post(jasmine, versions, gateway.replace("\"v1\"", "\"v2\",\"prompt\":\"Be brief.\""));
    HttpResponse<String> nowhere =
        post(jasmine, versions, gateway.replace("\"v1\"", "\"v2\"").replace("granite", "gemma"));
    JsonNode v1 = JSON.readTree(get(jasmine, versions + "/v1").body());

    // Assert: what an OpenAI client is given, and the models with where each is defined
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    assertThat(v1).isEqualTo(JSON.readTree(created.body()));
    assertThat(v1.path("form").path("gateway"))
        .isEqualTo(JSON.readTree("{\"models\":[\"granite\"],\"on_behalf_of\":[\"reporting\"]}"));
    assertThat(v1.path("form").path("prompt").asString()).isEmpty();
    assertThat(v1.path("form").path("llm").asString()).isEmpty();
    assertThat(v1.path("endpoint").asString())
        .endsWith("/v1/spaces/hr-acme/airlocks/gateway-catalogue/versions/v1/openai/v1");
    assertThat(v1.path("main_llm").isNull()).isTrue();
    assertThat(v1.path("gateway_models")).hasSize(1);
    assertThat(v1.path("gateway_models").path(0).path("id").asString()).isEqualTo("granite");
    assertThat(v1.path("gateway_models").path(0).path("from").asString()).isEqualTo("space");
    assertThat(withPrompt.statusCode()).isEqualTo(400);
    assertThat(errors(withPrompt))
        .containsExactly(
            "prompt: a gateway tells the model nothing; its callers send their own messages");
    assertThat(nowhere.statusCode()).isEqualTo(400);
    assertThat(errors(nowhere))
        .containsExactly(
            "gateway.models: no model named gemma in this airlock's space or globally");
    // A chat version lists no models of a gateway
    JsonNode chat = JSON.readTree(get(jasmine, SEEDED + "/versions/v1").body());
    assertThat(chat.path("gateway_models").isNull()).isTrue();
    assertThat(chat.path("form").path("gateway").isNull()).isTrue();
  }

  @Test
  @Order(40)
  void givenGatewayOfferingTheSpacesModel_whenSpaceThenAirlockSavedWithoutIt_then400NamingIt() {
    // Arrange: models of gateway-home offers the space's granite and nothing else defines it
    String space =
        """
        {"id":"gateway-home","name":"Gateway home","roles":["employee"]%s}
        """;
    String llm =
        ",\"llms\":[{\"id\":\"granite\",\"provider\":\"ollama\",\"url\":\"http://ollama:11434\","
            + "\"model\":\"granite4.1:8b\"}]";
    String home = "/v1/spaces/gateway-home";
    String airlock =
        """
        {"id":"gateway-hub","name":"Hub","callers":["*"]%s}
        """;
    assertThat(post(rita, "/v1/spaces", space.formatted(llm)).statusCode()).isEqualTo(201);
    assertThat(post(rita, home + "/airlocks", airlock.formatted("")).statusCode()).isEqualTo(201);
    HttpResponse<String> gateway =
        post(
            rita,
            home + "/airlocks/gateway-hub/versions",
            "{\"version\":\"models\",\"gateway\":{\"models\":[\"granite\"]}}");
    assertThat(gateway.statusCode()).as(gateway.body()).isEqualTo(201);

    // Act: the space's save first; then granite moves to the airlock, whose save comes last
    HttpResponse<String> spaceSave = put(rita, home, space.formatted(""));
    HttpResponse<String> moved = put(rita, home + "/airlocks/gateway-hub", airlock.formatted(llm));
    HttpResponse<String> spaceCleared = put(rita, home, space.formatted(""));
    HttpResponse<String> airlockSave =
        put(rita, home + "/airlocks/gateway-hub", airlock.formatted(""));

    // Assert: the words a chat version's model gets
    assertThat(spaceSave.statusCode()).isEqualTo(400);
    assertThat(errors(spaceSave))
        .containsExactly(
            "llms: gateway-home/gateway-hub/models would have no model granite; define it on their"
                + " airlock or version first");
    assertThat(moved.statusCode()).as(moved.body()).isEqualTo(200);
    assertThat(spaceCleared.statusCode()).as(spaceCleared.body()).isEqualTo(200);
    assertThat(airlockSave.statusCode()).isEqualTo(400);
    assertThat(errors(airlockSave))
        .containsExactly(
            "llms: gateway-home/gateway-hub/models would have no model granite; define it on their"
                + " space or version first");
  }

  static Stream<Arguments>
      givenALendingThatDoesNotHold_whenTheAirlockIsSaved_thenRefusedInOneSentenceAndNothingSaved() {
    return Stream.of(
        arguments(
            named("no version of the airlock", lending("v9", "read_records")),
            "lending.version v9 is no version of this airlock"),
        arguments(
            named("a gateway", lending("gw", "read_records")),
            "lending.version gw is a gateway: a gateway runs no tool and cannot lend"),
        arguments(
            named("a built draft", lending("draft", "read_records")),
            "lending.version draft is a draft: a draft answers its testers alone and cannot lend"),
        // Its testers still alone ask it, so it is a draft as far as lending goes
        arguments(
            named("a built version awaiting approval", lending("waiting", "read_records")),
            "lending.version waiting is a draft: a draft answers its testers alone and cannot"
                + " lend"),
        arguments(
            named("a tool the version lacks", lending("v1", "read_payroll")),
            "lending.to[0].tools read_payroll is not a tool of version v1"));
  }

  @ParameterizedTest(name = "{0}")
  @Order(41)
  @MethodSource
  void givenALendingThatDoesNotHold_whenTheAirlockIsSaved_thenRefusedInOneSentenceAndNothingSaved(
      String lending, String expected) {
    // Arrange: lab-contracts has a deployed v1, a gateway, and built versions of each state
    lendingLab();
    String before = get(jasmine, LAB_CONTRACTS).body();

    // Act
    HttpResponse<String> response = put(jasmine, LAB_CONTRACTS, labForm(lending));

    // Assert: one sentence, and the airlock as it was, its revision included
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response)).containsExactly(expected);
    assertThat(JSON.readTree(get(jasmine, LAB_CONTRACTS).body())).isEqualTo(JSON.readTree(before));
  }

  static Stream<Arguments> givenALendingTheVersionsNeedNotHold_whenSaved_thenSaved() {
    return Stream.of(
        // A chat version and no draft, which lends nothing while it runs nothing
        arguments(named("a stopped built version", lending("stopped", "read_records"))),
        arguments(named("an Invalid built version", lending("broken", "read_records"))),
        // A withdrawal: no entry, so nothing is held to the versions, whatever it names
        arguments(named("no entry", "{\"version\":\"v9\",\"to\":[]}")));
  }

  @ParameterizedTest(name = "{0}")
  @Order(42)
  @MethodSource
  void givenALendingTheVersionsNeedNotHold_whenSaved_thenSaved(String lending) {
    // Arrange
    lendingLab();

    // Act
    HttpResponse<String> response = put(jasmine, LAB_CONTRACTS, labForm(lending));

    // Assert: saved as sent, and answered so
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(get(jasmine, LAB_CONTRACTS).body()).path("lending"))
        .isEqualTo(JSON.readTree(lending));
  }

  @Test
  @Order(43)
  void givenAnAirlockThatLends_whenSavedWithoutTheKey_thenItLendsNothing() {
    // Arrange: v1 lends read_records to planning's workforce-cost
    lendingLab();
    String lending = lending("v1", "read_records");
    HttpResponse<String> lent = put(jasmine, LAB_CONTRACTS, labForm(lending));
    JsonNode read = JSON.readTree(get(jasmine, LAB_CONTRACTS).body());

    // Act: the key left out, as tool_callers are: the API takes what it is sent
    HttpResponse<String> saved = put(jasmine, LAB_CONTRACTS, labForm(null));
    JsonNode after = JSON.readTree(get(jasmine, LAB_CONTRACTS).body());

    // Assert
    assertThat(lent.statusCode()).as(lent.body()).isEqualTo(200);
    assertThat(read.path("lending")).isEqualTo(JSON.readTree(lending));
    assertThat(read.path("form").path("lending")).isEqualTo(JSON.readTree(lending));
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(after.path("lending").isNull()).isTrue();
    assertThat(after.path("form").path("lending").isNull()).isTrue();
  }

  static Stream<Arguments> givenTheLendingVersion_whenSavedWithoutALentTool_thenRefused() {
    String sentence =
        "tools: aggregate_records is lent by this airlock's lending (lending.to[0]); take it out of"
            + " the lending first";
    return Stream.of(
        arguments(named("in the version's form", false), sentence),
        arguments(named("by a deploy", true), "AirlockVersion lab-contracts-v1: " + sentence));
  }

  @ParameterizedTest(name = "{0}")
  @Order(44)
  @MethodSource
  void givenTheLendingVersion_whenSavedWithoutALentTool_thenRefused(
      boolean deploy, String expected) {
    // Arrange: v1 lends aggregate_records, which its code still carries
    lendingLab();
    HttpResponse<String> lent =
        put(jasmine, LAB_CONTRACTS, labForm(lending("v1", "aggregate_records")));
    assertThat(lent.statusCode()).as(lent.body()).isEqualTo(200);
    String before = get(jasmine, LAB_CONTRACTS + "/versions/v1").body();

    // Act: v1 saved listing read_records alone
    HttpResponse<String> response =
        deploy
            ? deployLab(LAB_VERSION.replace("[read_records, aggregate_records]", "[read_records]"))
            : put(
                jasmine,
                LAB_CONTRACTS + "/versions/v1",
                "{\"version\":\"v1\",\"llm\":\"granite\",\"prompt\":\"Answer from the tools.\","
                    + "\"tools\":[\"read_records\"]}");

    // Assert: a tool leaves a borrower by the lending alone; the version is as it was
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response)).containsExactly(expected);
    assertThat(JSON.readTree(get(jasmine, LAB_CONTRACTS + "/versions/v1").body()))
        .isEqualTo(JSON.readTree(before));
  }

  @Test
  @Order(45)
  void givenANewAirlockWhoseLendingNamesAVersion_whenCreated_thenRefusedAndNoAirlock() {
    // Arrange: a new airlock has no version yet, so its lending names none of its own
    lendingLab();
    String form =
        "{\"id\":\"lab-newcomer\",\"name\":\"Lab newcomer\",\"callers\":[\"*\"],\"lending\":"
            + lending("v1", "read_records")
            + "}";

    // Act
    HttpResponse<String> response = post(jasmine, LENDING_LAB + "/airlocks", form);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly("lending.version v1 is no version of this airlock");
    assertThat(get(jasmine, LENDING_LAB + "/airlocks/lab-newcomer").statusCode()).isEqualTo(404);
  }

  static Stream<Arguments>
      givenABorrowedToolThatIsNotLent_whenAVersionIsSavedInTheUi_thenOneSentenceForEveryFace() {
    return Stream.of(
        arguments(named("no airlock of that id anywhere", "ghost/read_records")),
        arguments(named("lent to another airlock alone", "lab-lender/aggregate_records")),
        arguments(
            named("lent to an airlock of that id in another space", "lab-lender/read_records")));
  }

  @ParameterizedTest(name = "{0}")
  @Order(46)
  @MethodSource
  void givenABorrowedToolThatIsNotLent_whenAVersionIsSavedInTheUi_thenOneSentenceForEveryFace(
      String name) {
    // Arrange: lab-borrower's v1 lists no tool
    borrowingLab();
    String v1 = get(jasmine, LAB_BORROWER + "/versions/v1").body();
    String tools = ",\"llm\":\"granite\",\"tools\":[\"" + name + "\"]}";

    // Act: a new version, and v1 saved in place
    HttpResponse<String> created =
        post(jasmine, LAB_BORROWER + "/versions", "{\"version\":\"v2\"" + tools);
    HttpResponse<String> saved =
        put(jasmine, LAB_BORROWER + "/versions/v1", "{\"version\":\"v1\"" + tools);

    // Assert: the form's one sentence, and answers that tell this face from another by the name
    // alone
    String sentence = "tools: " + name + " is not lent to this airlock";
    assertThat(created.statusCode()).as(created.body()).isEqualTo(400);
    assertThat(errors(created)).containsExactly(sentence);
    assertThat(created.body().replace(name, "X")).isEqualTo(NOT_LENT);
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(400);
    assertThat(errors(saved)).containsExactly(sentence);
    assertThat(saved.body().replace(name, "X")).isEqualTo(NOT_LENT);
    assertThat(get(jasmine, LAB_BORROWER + "/versions/v2").statusCode()).isEqualTo(404);
    assertThat(JSON.readTree(get(jasmine, LAB_BORROWER + "/versions/v1").body()))
        .isEqualTo(JSON.readTree(v1));
  }

  @Test
  @Order(47)
  void givenAGatewayListingABorrowedTool_whenSaved_thenRefusedByTheGatewaysRuleAlone() {
    // Arrange: a gateway runs no tool, so it borrows none
    borrowingLab();
    String gateway =
        "{\"version\":\"gw\",\"gateway\":{\"models\":[\"granite\"]},"
            + "\"tools\":[\"ghost/read_records\"]}";

    // Act
    HttpResponse<String> response = post(jasmine, LAB_BORROWER + "/versions", gateway);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly("tools: a gateway runs no tool; its callers send their own");
  }

  static Stream<Arguments>
      givenABorrowedToolThatIsNotLent_whenTheVersionIsRead_thenLentFalseWhateverTheReason() {
    return Stream.of(
        arguments(named("no airlock of that id anywhere", NOTHING_OF_THAT_ID)),
        arguments(named("no such tool of the airlock", "lab-payroll/no_such_tool")),
        arguments(named("lent to another airlock alone", "lab-lender/aggregate_records")),
        arguments(
            named("lent to an airlock of that id in another space", "lab-lender/read_records")),
        arguments(named("lent, its lending version a built draft", "lab-drafts/read_records")),
        arguments(
            named(
                "lent, its lending version a stopped built version", "lab-stopped/read_records")));
  }

  @ParameterizedTest(name = "{0}")
  @Order(48)
  @MethodSource
  void givenABorrowedToolThatIsNotLent_whenTheVersionIsRead_thenLentFalseWhateverTheReason(
      String name) {
    // Arrange: lab-borrower's faces lists the tool as a version saved before the lending changed,
    // written in the database since a save refuses it today; and the same version as it reads
    // listing a tool of an airlock that exists nowhere, which every face is compared with
    lentLab();
    String nothing = readFacesListing(NOTHING_OF_THAT_ID);
    facesListing(name);

    // Act
    HttpResponse<String> response = get(jasmine, LAB_BORROWER + "/versions/faces");

    // Assert: the name, its airlock and lent false, and nothing else; and the whole answer, every
    // field of it, tells this face from the one where nothing exists by the name alone
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    String airlock = BorrowedTool.parse(name).airlock();
    assertThat(JSON.readTree(response.body()).path("borrowed"))
        .isEqualTo(
            JSON.readTree(
                "[{\"name\":\""
                    + name
                    + "\",\"airlock\":\""
                    + airlock
                    + "\",\"lent\":false,\"outside\":false}]"));
    assertThat(masked(response.body(), name)).isEqualTo(masked(nothing, NOTHING_OF_THAT_ID));
  }

  @Test
  @Order(49)
  void givenALentTool_whenTheVersionIsRead_thenLentTrue() {
    // Arrange: lab-payroll lends read_records to lab-borrower, whose version lent lists it
    lentLab();
    HttpResponse<String> saved =
        post(
            jasmine,
            LAB_BORROWER + "/versions",
            "{\"version\":\"lent\",\"llm\":\"granite\",\"tools\":[\"lab-payroll/read_records\"]}");

    // Act
    HttpResponse<String> response = get(jasmine, LAB_BORROWER + "/versions/lent");

    // Assert: the save's answer says it too; no call of the last day failed
    JsonNode lent =
        JSON.readTree(
            "[{\"name\":\"lab-payroll/read_records\",\"airlock\":\"lab-payroll\",\"lent\":true,"
                + "\"outside\":false}]");
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);
    assertThat(JSON.readTree(saved.body()).path("borrowed")).isEqualTo(lent);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode read = JSON.readTree(response.body());
    assertThat(read.path("borrowed")).isEqualTo(lent);
    assertThat(read.path("borrowed_errors")).isEqualTo(JSON.readTree("[]"));
  }

  @Test
  @Order(50)
  void
      givenBorrowedCallsThatFailedAndUnavailableTools_whenTheVersionIsRead_thenErrorsOfTheLastDayByLendingAirlock() {
    // Arrange: lab-borrower's calls borrows lab-payroll's read_records. Its exchange lines of the
    // last day hold borrowed calls that failed and one that answered, a call of a tool of its own
    // that failed, and borrowed tools it could not offer. Not counted: its line of 25 hours ago, a
    // line of its v1, and a line of it that is no exchange. It was created two days ago, so the
    // day alone keeps out the line of 25 hours ago
    lentLab();
    HttpResponse<String> saved =
        post(
            jasmine,
            LAB_BORROWER + "/versions",
            "{\"version\":\"calls\",\"llm\":\"granite\",\"tools\":[\"lab-payroll/read_records\"]}");
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);
    Instant now = Instant.now();
    createdAt("calls", now.minus(2, ChronoUnit.DAYS));
    borrowerLine(
        "calls",
        "exchange",
        now.minus(1, ChronoUnit.HOURS),
        List.of(ownCall("failed"), payrollCall("failed"), payrollCall(null)),
        List.of(unavailable("lab-lender/aggregate_records", "not_lent")));
    borrowerLine(
        "calls",
        "exchange",
        now,
        List.of(payrollCall("limit"), payrollCall("failed")),
        List.of(
            unavailable("lab-lender/aggregate_records", "not_lent"),
            unavailable("lab-payroll/read_records", "lender_unreachable")));
    for (String[] uncounted :
        new String[][] {
          {"calls", "exchange", "25"}, {"v1", "exchange", "0"}, {"calls", "refusal", "0"}
        }) {
      borrowerLine(
          uncounted[0],
          uncounted[1],
          now.minus(Long.parseLong(uncounted[2]), ChronoUnit.HOURS),
          List.of(payrollCall("failed")),
          List.of(unavailable("lab-lender/aggregate_records", "not_lent")));
    }

    // Act
    HttpResponse<String> response = get(jasmine, LAB_BORROWER + "/versions/calls");

    // Assert: by lending airlock, each error word counted
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("borrowed_errors"))
        .isEqualTo(
            JSON.readTree(
                """
                [{"airlock":"lab-lender","errors":{"not_lent":2}},
                 {"airlock":"lab-payroll","errors":{"failed":2,"lender_unreachable":1,"limit":1}}]
                """));
  }

  @Test
  @Order(51)
  void givenTheVersionList_whenRead_thenBorrowedWithoutErrors() {
    // Arrange: lab-borrower's listed borrows lab-payroll's read_records, and a call of it failed in
    // the last hour
    lentLab();
    HttpResponse<String> saved =
        post(
            jasmine,
            LAB_BORROWER + "/versions",
            "{\"version\":\"listed\",\"llm\":\"granite\",\"tools\":[\"lab-payroll/read_records\"]}");
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);
    borrowerLine("listed", "exchange", Instant.now(), List.of(payrollCall("failed")), List.of());

    // Act
    HttpResponse<String> response = get(jasmine, LAB_BORROWER + "/versions");

    // Assert: each version with its borrowed tools, and errors as null: the single version's answer
    // alone carries them
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    Map<String, JsonNode> byName = new LinkedHashMap<>();
    JSON.readTree(response.body())
        .valueStream()
        .forEach(version -> byName.put(version.path("version").asString(), version));
    assertThat(byName.get("listed").path("borrowed"))
        .isEqualTo(
            JSON.readTree(
                "[{\"name\":\"lab-payroll/read_records\",\"airlock\":\"lab-payroll\","
                    + "\"lent\":true,\"outside\":false}]"));
    assertThat(byName.get("v1").path("borrowed")).isEqualTo(JSON.readTree("[]"));
    assertThat(byName.values())
        .allSatisfy(version -> {
          assertThat(version.has("borrowed_errors")).isTrue();
          assertThat(version.path("borrowed_errors").isNull()).isTrue();
        });
    assertThat(
            JSON.readTree(get(jasmine, LAB_BORROWER + "/versions/listed").body())
                .path("borrowed_errors"))
        .isEqualTo(JSON.readTree("[{\"airlock\":\"lab-payroll\",\"errors\":{\"failed\":1}}]"));
  }

  @Test
  @Order(52)
  void
      givenLinesBeforeTheVersionWasCreated_whenTheVersionIsRead_thenOnlyTheErrorsSinceItsCreation() {
    // Arrange: lab-borrower's again borrows lab-payroll's read_records. A call of it failed two
    // hours ago, when lab-lender's aggregate_records could not be offered either, and one met its
    // limit an hour ago. Then again was created half an hour ago, as a version created again under
    // its name would be, and one more call failed
    lentLab();
    HttpResponse<String> saved =
        post(
            jasmine,
            LAB_BORROWER + "/versions",
            "{\"version\":\"again\",\"llm\":\"granite\",\"tools\":[\"lab-payroll/read_records\"]}");
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);
    Instant now = Instant.now();
    borrowerLine(
        "again",
        "exchange",
        now.minus(2, ChronoUnit.HOURS),
        List.of(payrollCall("failed")),
        List.of(unavailable("lab-lender/aggregate_records", "not_lent")));
    borrowerLine(
        "again",
        "exchange",
        now.minus(1, ChronoUnit.HOURS),
        List.of(payrollCall("limit")),
        List.of());
    createdAt("again", now.minus(30, ChronoUnit.MINUTES));
    borrowerLine("again", "exchange", now, List.of(payrollCall("failed")), List.of());

    // Act
    HttpResponse<String> response = get(jasmine, LAB_BORROWER + "/versions/again");

    // Assert: the last call alone; the former version's errors are not this one's
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("borrowed_errors"))
        .isEqualTo(JSON.readTree("[{\"airlock\":\"lab-payroll\",\"errors\":{\"failed\":1}}]"));
  }

  static Stream<Arguments>
      givenABorrowedToolSection43Refuses_whenAVersionIsSavedInTheUi_thenItsSentenceInTheFormsWords() {
    List<String> nine = new ArrayList<>();
    for (int i = 1; i <= 9; i++) {
      nine.add("lab-lender-" + i + "/read_records");
    }
    return Stream.of(
        arguments(
            named("past the limit of lending airlocks", nine),
            "tools: lab-lender-9/read_records: this version borrows from more than 8 airlocks"
                + " (platform.lending.maxAirlocks)"),
        arguments(
            named("a model's name of 65 characters", List.of("lab-terms/" + TOO_LONG)),
            "tools: lab-terms/"
                + TOO_LONG
                + ": the model would see it as lab-terms__"
                + TOO_LONG
                + ", longer than 64 characters"),
        arguments(
            named("a character the models do not take", List.of("lab-terms/" + DOTTED)),
            "tools: lab-terms/read.contract_terms: the model would see it as"
                + " lab-terms__read.contract_terms, which holds a character outside A-Z a-z 0-9 _"
                + " -"),
        arguments(
            named(
                "the name of another tool",
                List.of("lab-terms__read_contract_terms", "lab-terms/read_contract_terms")),
            "tools: lab-terms/read_contract_terms: the model would see it as"
                + " lab-terms__read_contract_terms, the name of another tool of this version"));
  }

  @ParameterizedTest(name = "{0}")
  @Order(53)
  @MethodSource
  void givenABorrowedToolSection43Refuses_whenAVersionIsSavedInTheUi_thenItsSentenceInTheFormsWords(
      List<String> tools, String expected) {
    // Arrange: lab-cost's v1, saved in place so that its code, which publishes the own tool the
    // last row lists, stays; every borrowed tool listed is lent to lab-cost
    costLab();
    String v1 = get(jasmine, LAB_COST + "/versions/v1").body();
    Map<String, Object> form = new LinkedHashMap<>();
    form.put("version", "v1");
    form.put("llm", "granite");
    form.put("prompt", "Estimate what the work costs.");
    form.put("tools", tools);

    // Act
    HttpResponse<String> response =
        put(jasmine, LAB_COST + "/versions/v1", JSON.writeValueAsString(form));

    // Assert: the deploy's sentence with spec.tools read as tools:, alone, and v1 as it was
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response)).containsExactly(expected);
    assertThat(JSON.readTree(get(jasmine, LAB_COST + "/versions/v1").body()))
        .isEqualTo(JSON.readTree(v1));
  }

  @Test
  @Order(54)
  void givenANameWithTwoSlashes_whenTheVersionIsRead_thenItIsNoBorrowedTool() {
    // Arrange: lab-borrower's faces lists a/b/c, written in the database since a save refuses it
    lentLab();
    facesListing("a/b/c");

    // Act
    HttpResponse<String> response = get(jasmine, LAB_BORROWER + "/versions/faces");

    // Assert: a name with a / that is no borrowed tool names nothing
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode read = JSON.readTree(response.body());
    assertThat(strings(read.path("form").path("tools"))).containsExactly("a/b/c");
    assertThat(read.path("borrowed")).isEqualTo(JSON.readTree("[]"));
  }

  static Stream<Arguments> givenAConnectorForm_whenSaved_thenEachSentenceOfTheDesign() {
    String granite =
        "{\"id\":\"granite\",\"provider\":\"ollama\",\"url\":\"http://ollama:11434\","
            + "\"model\":\"granite4.1:8b\"}";
    return Stream.of(
        arguments(
            named("an empty block", "{\"connector\":{}}"),
            List.of("connector.toolServer is required")),
        arguments(
            named(
                "a tool server the airlock lacks", "{\"connector\":{\"tool_server\":\"minutes\"}}"),
            List.of("connector.toolServer minutes is no tool server of this airlock")),
        arguments(
            named("a model that answers", "{\"llm\":\"granite\"}"),
            List.of("connector: a connector has no llm")),
        arguments(
            named("a model of its own", "{\"llms\":[" + granite + "]}"),
            List.of("connector: a connector has no llms")),
        arguments(
            named("a prompt", "{\"prompt\":\"Answer.\"}"),
            List.of("connector: a connector has no prompt")),
        arguments(
            named("a context preparator", "{\"context_preparators\":[\"Prep\"]}"),
            List.of("connector: a connector has no preLLM")),
        arguments(
            named("a conversation memory", "{\"memory_handlers\":[\"Memory\"]}"),
            List.of("connector: a connector has no preLLM")),
        arguments(
            named("a verifier", "{\"verifiers\":[\"Check\"]}"),
            List.of("connector: a connector has no postLLM")),
        arguments(
            named("a gateway block", "{\"gateway\":{\"models\":[\"granite\"]}}"),
            List.of("connector: a connector has no gateway")),
        arguments(
            named("no tool", "{\"tools\":[]}"),
            List.of("tools: a connector lists at least one tool")),
        arguments(
            named("a borrowed tool", "{\"tools\":[\"budget/read_budget\"]}"),
            List.of("tools: budget/read_budget is a borrowed tool: a connector borrows nothing")),
        // The rule of every version's tools
        arguments(
            named("a tool listed twice", "{\"tools\":[\"search_minutes\",\"search_minutes\"]}"),
            List.of("tools: lists search_minutes twice")));
  }

  @ParameterizedTest(name = "{0}")
  @Order(55)
  @MethodSource
  void givenAConnectorForm_whenSaved_thenEachSentenceOfTheDesign(
      String fields, List<String> expected) {
    // Arrange: minutes-archive defines the tool server archive; the connector form holds one more
    // field, or one field changed
    toolServerAirlock(MINUTES_ARCHIVE);

    // Act
    HttpResponse<String> refused =
        post(jasmine, MINUTES_ARCHIVE + "/versions", connectorForm("refused", fields));

    // Assert: each sentence in the loader's words, without spec., and nothing saved
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
    assertThat(errors(refused)).isEqualTo(expected);
    assertThat(get(jasmine, MINUTES_ARCHIVE + "/versions/refused").statusCode()).isEqualTo(404);
  }

  @Test
  @Order(56)
  void givenAConnector_whenSavedAndRead_thenTheBlockAndNoEndpointNoModel() {
    // Arrange
    toolServerAirlock(MINUTES_ARCHIVE);

    // Act
    HttpResponse<String> created =
        post(jasmine, MINUTES_ARCHIVE + "/versions", connectorForm("v1", "{}"));
    HttpResponse<String> read = get(jasmine, MINUTES_ARCHIVE + "/versions/v1");

    // Assert: it is never asked, so no endpoint, and it runs no model; no default prompt either
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    JsonNode v1 = JSON.readTree(read.body());
    assertThat(v1).isEqualTo(JSON.readTree(created.body()));
    assertThat(v1.path("form").path("connector"))
        .isEqualTo(JSON.readTree("{\"tool_server\":\"archive\"}"));
    assertThat(strings(v1.path("form").path("tools")))
        .containsExactly("search_minutes", "read_minute");
    assertThat(v1.path("form").path("prompt").asString()).isEmpty();
    assertThat(v1.path("form").path("gateway").isNull()).isTrue();
    assertThat(v1.path("endpoint").isNull()).isTrue();
    assertThat(v1.path("main_llm").isNull()).isTrue();
    assertThat(v1.path("gateway_models").isNull()).isTrue();
    assertThat(v1.path("borrowed")).isEqualTo(JSON.readTree("[]"));
    // A chat version carries no block
    JsonNode chat = JSON.readTree(get(jasmine, SEEDED + "/versions/v1").body());
    assertThat(chat.path("form").path("connector").isNull()).isTrue();
  }

  // A connector's state is the controller's, on its AirlockVersion: without a cluster there is
  // none, so the single answer, the save's answers and the list say null, never a made-up phase.
  @Test
  @Order(56)
  void givenNoCluster_whenAConnectorIsRead_thenNoClusterStatus() {
    // Arrange: an airlock of its own that defines archive
    String path = SPACE + "/airlocks/state-archive";
    toolServerAirlock(path);

    // Act: the connector created, saved again, read, and listed
    HttpResponse<String> created = post(jasmine, path + "/versions", connectorForm("v1", "{}"));
    HttpResponse<String> saved =
        put(
            jasmine,
            path + "/versions/v1",
            connectorForm("v1", "{\"description\":\"The minutes, saved again.\"}"));
    HttpResponse<String> read = get(jasmine, path + "/versions/v1");
    HttpResponse<String> listed = get(jasmine, path + "/versions");

    // Assert: each answer names cluster_status, and it is null
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(read.statusCode()).as(read.body()).isEqualTo(200);
    assertThat(listed.statusCode()).as(listed.body()).isEqualTo(200);
    List<JsonNode> answers = new ArrayList<>();
    answers.add(JSON.readTree(created.body()));
    answers.add(JSON.readTree(saved.body()));
    answers.add(JSON.readTree(read.body()));
    JSON.readTree(listed.body()).valueStream().forEach(answers::add);
    assertThat(answers)
        .hasSize(4)
        .allSatisfy(answer -> {
          assertThat(answer.has("cluster_status")).as(answer.toString()).isTrue();
          assertThat(answer.get("cluster_status").isNull()).as(answer.toString()).isTrue();
        });
  }

  @Test
  @Order(56)
  void givenAChatVersion_whenRead_thenNoClusterStatus() {
    // Arrange: the seeded airlock's v1, a chat version

    // Act
    HttpResponse<String> read = get(jasmine, SEEDED + "/versions/v1");

    // Assert: the key is there for every version, and only a connector's may hold a state
    assertThat(read.statusCode()).as(read.body()).isEqualTo(200);
    JsonNode v1 = JSON.readTree(read.body());
    assertThat(v1.path("form").path("connector").isNull()).isTrue();
    assertThat(v1.has("cluster_status")).isTrue();
    assertThat(v1.get("cluster_status").isNull()).isTrue();
  }

  static Stream<Arguments>
      givenAConnectorsToolServerRenamed_whenTheAirlockIsSaved_thenSentenceThree() {
    // The new id is a new tool server: it asks for its secret, in the same answer
    String secret = "tool_servers[0].client_secret: required";
    String v1 = "toolServers archive is used by the connector v1; take the version out first";
    String v2 = "toolServers archive is used by the connector v2; take the version out first";
    String v10 = "toolServers archive is used by the connector v10; take the version out first";
    return Stream.of(
        arguments(named("one connector", "renamed-one"), List.of("v1"), List.of(secret, v1)),
        // Created v10 first: the sentences follow the versions' names, digits as numbers
        arguments(
            named("two connectors", "renamed-two"),
            List.of("v10", "v2"),
            List.of(secret, v2, v10)));
  }

  @ParameterizedTest(name = "{0}")
  @Order(57)
  @MethodSource
  void givenAConnectorsToolServerRenamed_whenTheAirlockIsSaved_thenSentenceThree(
      String airlock, List<String> connectors, List<String> expected) {
    // Arrange: the airlock defines archive, its connectors name it, and a chat version names none;
    // the form gives archive's address another id, as a person renaming it would: no secret typed
    String path = SPACE + "/airlocks/" + airlock;
    toolServerAirlock(path);
    for (String connector : connectors) {
      HttpResponse<String> created =
          post(jasmine, path + "/versions", connectorForm(connector, "{}"));
      assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    }
    HttpResponse<String> chat = post(jasmine, path + "/versions", versionForm("chat"));
    assertThat(chat.statusCode()).as(chat.body()).isEqualTo(201);
    String before = get(jasmine, path).body();

    ObjectNode renamedForm = (ObjectNode) JSON.readTree(toolServerForm(airlock, "records"));
    ((ObjectNode) renamedForm.path("tool_servers").path(0)).remove("secret_ref");

    // Act
    HttpResponse<String> renamed = put(jasmine, path, JSON.writeValueAsString(renamedForm));
    HttpResponse<String> kept =
        put(
            jasmine,
            path,
            toolServerForm(airlock, "archive").replace("\"Minutes\"", "\"Minutes, renamed\""));

    // Assert: a removal and an addition, told at once: the addition's secret, and the connectors
    // keeping the save from the removal; a save that keeps archive goes through
    assertThat(renamed.statusCode()).as(renamed.body()).isEqualTo(400);
    assertThat(errors(renamed)).isEqualTo(expected);
    assertThat(kept.statusCode()).as(kept.body()).isEqualTo(200);
    JsonNode saved = JSON.readTree(kept.body());
    assertThat(saved.path("name").asString()).isEqualTo("Minutes, renamed");
    assertThat(saved.path("revision").asInt())
        .isEqualTo(JSON.readTree(before).path("revision").asInt() + 1);
    assertThat(saved.path("tool_servers").path(0).path("id").asString()).isEqualTo("archive");
  }

  @Test
  @Order(57)
  void givenAToolServerNoConnectorNames_whenTheAirlockDropsIt_thenSaved() {
    // Arrange: the airlock defines archive and minutes, and its one connector names archive
    String airlock = "two-tool-servers";
    String path = SPACE + "/airlocks/" + airlock;
    ObjectNode both = (ObjectNode) JSON.readTree(toolServerForm(airlock, "archive"));
    ((ArrayNode) both.path("tool_servers"))
        .addObject()
        .put("id", "minutes")
        .put("url", "https://minutes.internal.example/mcp")
        .put("audience", "minutes-api")
        .put("secret_ref", "hr-acme-" + airlock + "-ts-minutes-def456");
    HttpResponse<String> created =
        post(jasmine, SPACE + "/airlocks", JSON.writeValueAsString(both));
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    HttpResponse<String> connector = post(jasmine, path + "/versions", connectorForm("v1", "{}"));
    assertThat(connector.statusCode()).as(connector.body()).isEqualTo(201);

    // Act
    HttpResponse<String> dropped = put(jasmine, path, toolServerForm(airlock, "archive"));

    // Assert: sentence 3 is about a tool server a connector names, and no connector names minutes
    assertThat(dropped.statusCode()).as(dropped.body()).isEqualTo(200);
    assertThat(JSON.readTree(dropped.body()).path("tool_servers"))
        .extracting(server -> server.path("id").asString())
        .containsExactly("archive");
  }

  @Test
  @Order(58)
  void givenAVersionWithCode_whenMadeAConnector_thenItHasNoJar() {
    // Arrange: lab-archive of lending-lab defines archive, and its v1 has code a deploy brought
    lendingLab();
    String path = LENDING_LAB + "/airlocks/lab-archive";
    HttpResponse<String> airlock =
        post(
            jasmine,
            LENDING_LAB + "/airlocks",
            toolServerForm("lab-archive", "archive").replace("hr-acme-", "lending-lab-"));
    assertThat(airlock.statusCode()).as(airlock.body()).isEqualTo(201);
    HttpResponse<String> deployed = deployLab(LAB_VERSION.replace("lab-contracts", "lab-archive"));
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    String before = get(jasmine, path + "/versions/v1").body();

    // Act
    HttpResponse<String> refused =
        put(jasmine, path + "/versions/v1", connectorForm("v1", "{\"tools\":[\"read_records\"]}"));

    // Assert: a connector runs no code, so the save is refused and v1 stays as it was
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
    assertThat(errors(refused)).containsExactly("connector: a connector has no jar");
    assertThat(JSON.readTree(get(jasmine, path + "/versions/v1").body()))
        .isEqualTo(JSON.readTree(before));
  }

  /**
   * An airlock of the seeded space, created by jasmine once, that defines the tool server archive,
   * its Secret named as AIsolate would name it: a backend without a cluster keeps such a name.
   *
   * @param path the airlock's
   */
  private void toolServerAirlock(String path) {
    if (get(jasmine, path).statusCode() == 200) {
      return;
    }
    String airlock = path.substring(path.lastIndexOf('/') + 1);
    HttpResponse<String> created =
        post(jasmine, SPACE + "/airlocks", toolServerForm(airlock, "archive"));
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
  }

  /**
   * The form of an airlock of the seeded space with one tool server of this id at archive's
   * address, its Secret named as AIsolate would name it.
   */
  private static String toolServerForm(String airlock, String toolServer) {
    return """
    {"id":"%1$s","name":"Minutes","callers":["*"],
     "tool_servers":[{"id":"%2$s","url":"https://archive.internal.example/mcp",
                      "audience":"archive-api","secret_ref":"hr-acme-%1$s-ts-%2$s-abc123"}]}
    """
        .formatted(airlock, toolServer);
  }

  /** {@link #CONNECTOR} under this name, each field of {@code fields} set over it. */
  private static String connectorForm(String version, String fields) {
    ObjectNode form = (ObjectNode) JSON.readTree(CONNECTOR);
    form.put("version", version);
    form.setAll((ObjectNode) JSON.readTree(fields));
    return JSON.writeValueAsString(form);
  }

  /**
   * lending-lab's lab-cost, as DeployIntegrationTest's planning has workforce-cost: its v1 deployed
   * with code that publishes estimate_cost and a tool named as the model would see
   * lab-terms/read_contract_terms. And the airlocks of lending-lab that lend to it: lab-lender-1 to
   * 9, each read_records and aggregate_records, and lab-terms, read_contract_terms and the names
   * the models cannot take.
   */
  private void costLab() {
    lendingLab();
    if (get(rita, LENDING_LAB + "/airlocks/lab-terms").statusCode() == 200) {
      return;
    }
    HttpResponse<String> cost =
        deployLab(
            COST_JAR,
            """
            apiVersion: aisolate.dev/v1
            kind: Airlock
            metadata: {name: lab-cost}
            spec:
            ---
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata: {name: lab-cost-v1}
            spec:
              airlock: lab-cost
              version: v1
              llm: granite
              prompt: Estimate what the work costs.
              tools: [estimate_cost]
            """);
    assertThat(cost.statusCode()).as(cost.body()).isEqualTo(200);
    for (int i = 1; i <= 9; i++) {
      deployLender(
          "lab-lender-" + i,
          "{version: v1, to: [{space: lending-lab, airlock: lab-cost, tools: [read_records,"
              + " aggregate_records]}]}");
    }
    HttpResponse<String> terms =
        deployLab(
            TERMS_JAR,
            """
            apiVersion: aisolate.dev/v1
            kind: Airlock
            metadata: {name: lab-terms}
            spec:
              lending: {version: v1, to: [{space: lending-lab, airlock: lab-cost, tools: [%1$s]}]}
            ---
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata: {name: lab-terms-v1}
            spec:
              airlock: lab-terms
              version: v1
              llm: granite
              prompt: Answer from the contracts.
              tools: [%1$s]
            """
                .formatted(String.join(", ", "read_contract_terms", TOO_LONG, DOTTED)));
    assertThat(terms.statusCode()).as(terms.body()).isEqualTo(200);
  }

  /** lab-borrower's version as created then: its {@code created_at}, written in the database. */
  private void createdAt(String version, Instant created) {
    int updated =
        db.sql(
                "UPDATE airlock_versions SET created_at = ? WHERE airlock_id = 'lab-borrower'"
                    + " AND version = ?")
            .params(Timestamp.from(created), version)
            .update();
    assertThat(updated).isEqualTo(1);
  }

  /**
   * {@link #borrowingLab}, and the airlocks of lending-lab that lend lab-borrower read_records, or
   * seem to: lab-payroll by its v1; lab-drafts and lab-stopped by b1, a built version that lends
   * nothing, a draft and a stopped one. And lab-borrower's faces, listing no tool.
   */
  private void lentLab() {
    borrowingLab();
    if (get(rita, LENDING_LAB + "/airlocks/lab-payroll").statusCode() == 200) {
      return;
    }
    String toBorrower = "{space: lending-lab, airlock: lab-borrower, tools: [read_records]}";
    deployLender("lab-payroll", "{version: v1, to: [" + toBorrower + "]}");
    for (String lender : List.of("lab-drafts", "lab-stopped")) {
      deployLender(lender, null);
      // As a builder leaves it once stopped: a stopped version keeps its testers for a restart.
      db.sql(
              "INSERT INTO airlock_versions (airlock_id, version, definition, built_from, built_by,"
                  + " state, testers, running_since) VALUES (?, 'b1', '{\"llm\":\"granite\","
                  + "\"tools\":[\"read_records\"]}'::jsonb, 'v1', 'builder@example.com',"
                  + " 'stopped', '[\"builder@example.com\"]'::jsonb, now())")
          .param(lender)
          .update();
      // A lending may name a stopped built version, which lends nothing while it runs nothing.
      deployLender(lender, "{version: b1, to: [" + toBorrower + "]}");
    }
    // Restarted, it is its builder's draft again, which answers its testers alone.
    db.sql(
            "UPDATE airlock_versions SET state = 'draft', running_since = now()"
                + " WHERE airlock_id = 'lab-drafts' AND version = 'b1'")
        .update();
    HttpResponse<String> faces =
        post(
            jasmine,
            LAB_BORROWER + "/versions",
            "{\"version\":\"faces\",\"llm\":\"granite\",\"tools\":[]}");
    assertThat(faces.statusCode()).as(faces.body()).isEqualTo(201);
  }

  /** A lending airlock of lending-lab deployed with its v1 and this block, or with none. */
  private void deployLender(String airlock, String lending) {
    HttpResponse<String> deployed =
        deployLab(
            "apiVersion: aisolate.dev/v1\nkind: Airlock\nmetadata: {name: "
                + airlock
                + "}\nspec:\n"
                + (lending == null ? "" : "  lending: " + lending + "\n")
                + "---\n"
                + LAB_VERSION.replace("lab-contracts", airlock));
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
  }

  /**
   * lab-borrower's faces listing that tool alone, written in the database: its revision and its
   * {@code updated_at} stay, so a read tells one listing from another by the tool alone.
   */
  private void facesListing(String tool) {
    int updated =
        db.sql(
                "UPDATE airlock_versions SET definition = jsonb_set(definition, '{tools}',"
                    + " CAST(? AS jsonb)) WHERE airlock_id = 'lab-borrower' AND version = 'faces'")
            .param(JSON.writeValueAsString(List.of(tool)))
            .update();
    assertThat(updated).isEqualTo(1);
  }

  /** lab-borrower's faces as its developer reads it, listing that tool alone. */
  private String readFacesListing(String tool) {
    facesListing(tool);
    HttpResponse<String> read = get(jasmine, LAB_BORROWER + "/versions/faces");
    assertThat(read.statusCode()).as(read.body()).isEqualTo(200);
    return read.body();
  }

  /** The answer with the borrowed tool's name read as {@code X} and its airlock as {@code A}. */
  private static JsonNode masked(String answer, String name) {
    String airlock = BorrowedTool.parse(name).airlock();
    return JSON.readTree(
        answer.replace(name, "X").replace("\"airlock\":\"" + airlock + "\"", "\"airlock\":\"A\""));
  }

  /**
   * One line of lab-borrower's trail, as the ingest would store it: written here, since the ingest
   * takes every line as received now.
   *
   * @param tools its calls, as its pod writes them
   * @param unavailable the borrowed tools it could not offer, each with its error word
   */
  private void borrowerLine(
      String version,
      String event,
      Instant received,
      List<Map<String, Object>> tools,
      List<Map<String, Object>> unavailable) {
    db.sql("SELECT audit_events_partition(CAST(? AS date))")
        .param(received.atZone(ZoneOffset.UTC).toLocalDate())
        .query()
        .listOfRows();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("ts", received.toString());
    body.put("event", event);
    body.put("space", "lending-lab");
    body.put("airlock", "lab-borrower");
    body.put("version", version);
    body.put("tools", tools);
    body.put("unavailable", unavailable);
    db.sql(
            "INSERT INTO audit_events (received_at, ts, space, airlock, version, event,"
                + " user_email, client, outcome, text_mode, body, digest, prev_hash, hash) VALUES"
                + " (?, ?, 'lending-lab', 'lab-borrower', ?, ?, 'eric@example.com',"
                + " 'workforce-chat', 'answered', 'clear', ?, ?, '', '')")
        .params(
            Timestamp.from(received),
            Timestamp.from(received),
            version,
            event,
            JSON.writeValueAsString(body),
            UUID.randomUUID().toString())
        .update();
  }

  /** A call of lab-payroll's read_records as the line holds it; null for one that answered. */
  private static Map<String, Object> payrollCall(String error) {
    Map<String, Object> call = new LinkedHashMap<>();
    call.put("name", "lab-payroll/read_records");
    call.put(
        "lender",
        Map.of(
            "space", "lending-lab", "airlock", "lab-payroll", "version", "v1", "kind", "airlock"));
    call.put("rows", error == null ? 1 : null);
    call.put("error", error);
    return call;
  }

  /** A call of a tool of the version's own, which names no lender. */
  private static Map<String, Object> ownCall(String error) {
    Map<String, Object> call = new LinkedHashMap<>();
    call.put("name", "estimate_cost");
    call.put("rows", null);
    call.put("error", error);
    return call;
  }

  private static Map<String, Object> unavailable(String name, String error) {
    return Map.of("name", name, "error", error);
  }

  /**
   * lending-lab's lab-borrower once, its v1 listing no tool, and lab-lender, whose v1 lends
   * aggregate_records to lending-lab's lab-other and read_records to an airlock of lab-borrower's
   * id in another space: nothing lent to lab-borrower.
   */
  private void borrowingLab() {
    lendingLab();
    if (get(rita, LAB_BORROWER).statusCode() == 200) {
      return;
    }
    HttpResponse<String> airlock =
        post(
            jasmine,
            LENDING_LAB + "/airlocks",
            "{\"id\":\"lab-borrower\",\"name\":\"Lab borrower\",\"callers\":[\"*\"]}");
    assertThat(airlock.statusCode()).as(airlock.body()).isEqualTo(201);
    HttpResponse<String> v1 =
        post(
            jasmine,
            LAB_BORROWER + "/versions",
            "{\"version\":\"v1\",\"llm\":\"granite\",\"tools\":[]}");
    assertThat(v1.statusCode()).as(v1.body()).isEqualTo(201);
    HttpResponse<String> lender =
        deployLab(
            """
            apiVersion: aisolate.dev/v1
            kind: Airlock
            metadata: {name: lab-lender}
            spec:
              lending:
                version: v1
                to:
                  - {space: lending-lab, airlock: lab-other, tools: [aggregate_records]}
                  - {space: elsewhere, airlock: lab-borrower, tools: [read_records]}
            ---
            """
                + LAB_VERSION.replace("lab-contracts", "lab-lender"));
    assertThat(lender.statusCode()).as(lender.body()).isEqualTo(200);
  }

  /**
   * lending-lab and its lab-contracts once: v1 deployed with the HR tools, the gateway gw, and
   * versions built from v1, each in its state, written as the build pages leave them.
   */
  private void lendingLab() {
    if (get(rita, LAB_CONTRACTS).statusCode() == 200) {
      return;
    }
    HttpResponse<String> space =
        post(
            rita,
            "/v1/spaces",
            """
            {"id":"lending-lab","name":"Lending lab","developers":["jasmine@example.com"],
             "roles":["employee"],
             "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434",
                      "model":"granite4.1:8b"}],
             "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/hr",
                              "secret_ref":"lending-lab-ds-acme-hr-abc123"}]}
            """);
    assertThat(space.statusCode()).as(space.body()).isEqualTo(201);
    HttpResponse<String> airlock = post(jasmine, LENDING_LAB + "/airlocks", labForm(null));
    assertThat(airlock.statusCode()).as(airlock.body()).isEqualTo(201);
    HttpResponse<String> v1 = deployLab(LAB_VERSION);
    assertThat(v1.statusCode()).as(v1.body()).isEqualTo(200);
    HttpResponse<String> gateway =
        post(
            jasmine,
            LAB_CONTRACTS + "/versions",
            "{\"version\":\"gw\",\"gateway\":{\"models\":[\"granite\"]}}");
    assertThat(gateway.statusCode()).as(gateway.body()).isEqualTo(201);
    builtVersion("draft", "draft", null);
    builtVersion("waiting", "awaiting_approval", null);
    builtVersion("stopped", "stopped", null);
    builtVersion("broken", "published", "the tool read_records is gone");
  }

  /** A version of lab-contracts built from v1, listing read_records; testers while a draft. */
  private void builtVersion(String version, String state, String invalid) {
    boolean draft = state.equals("draft") || state.equals("awaiting_approval");
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition, built_from, built_by,"
                + " state, testers, invalid_reason, running_since) VALUES ('lab-contracts', ?,"
                + " '{\"llm\":\"granite\",\"tools\":[\"read_records\"]}'::jsonb, 'v1',"
                + " 'builder@example.com', ?, ?::jsonb, ?, now())")
        .params(version, state, draft ? "[\"builder@example.com\"]" : null, invalid)
        .update();
  }

  /** lab-contracts' form, with this lending block or none. */
  private static String labForm(String lending) {
    return "{\"id\":\"lab-contracts\",\"name\":\"Lab contracts\",\"callers\":[\"*\"]"
        + (lending == null ? "" : ",\"lending\":" + lending)
        + "}";
  }

  /** A block lending that version's tool to workforce-cost of planning. */
  private static String lending(String version, String tool) {
    return "{\"version\":\""
        + version
        + "\",\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\",\"tools\":[\""
        + tool
        + "\"]}]}";
  }

  /** jasmine's deploy of this project file into lending-lab, with the HR tools. */
  private HttpResponse<String> deployLab(String documents) {
    return deployLab(HR_TOOLS_JAR, documents);
  }

  /** jasmine's deploy of this project file into lending-lab, with this code. */
  private HttpResponse<String> deployLab(byte[] jar, String documents) {
    Map<String, Object> parts = new LinkedHashMap<>();
    parts.put("jar", new Http.FilePart("project.jar", jar));
    parts.put("documents", documents);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + LENDING_LAB + "/deploy"));
    return Http.send(Http.bearer(Http.multipart(request, "POST", parts), jasmine).build());
  }

  /** What runs is a version's: v1 of the airlock, created or saved, answering with that model. */
  private void answersWith(String spacePath, String airlockId, String llm) {
    String versions = spacePath + "/airlocks/" + airlockId + "/versions";
    String form = "{\"version\":\"v1\",\"llm\":\"" + llm + "\"}";
    HttpResponse<String> saved =
        get(rita, versions + "/v1").statusCode() == 404
            ? post(rita, versions, form)
            : put(rita, versions + "/v1", form);
    assertThat(saved.statusCode()).as(saved.body()).isIn(200, 201);
  }

  private static String versionForm(String version) {
    return VERSION_FORM.replace("\"version\":\"v1\"", "\"version\":\"" + version + "\"");
  }

  private HttpResponse<String> putIfMatch(String bearer, String path, String body, String ifMatch) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .header("If-Match", ifMatch)
            .PUT(HttpRequest.BodyPublishers.ofString(body));
    return Http.send(Http.bearer(request, bearer).build());
  }

  /** Whether another session waits on an advisory lock within ten seconds. */
  private static boolean queuesBehind(Connection session) throws Exception {
    for (int i = 0; i < 100; i++) {
      try (Statement sql = session.createStatement();
          ResultSet waiting =
              sql.executeQuery(
                  "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted")) {
        waiting.next();
        if (waiting.getInt(1) > 0) {
          return true;
        }
      }
      Thread.sleep(100);
    }
    return false;
  }

  /** A 409 whose message the form shows on {@code field}. */
  private static void assertConflict(HttpResponse<String> response, String field, String message) {
    assertThat(response.statusCode()).isEqualTo(409);
    assertThat(JSON.readTree(response.body()).path("detail").asString()).isEqualTo(message);
    assertThat(errors(response)).containsExactly(field + ": " + message);
  }

  private static List<String> errors(HttpResponse<String> response) {
    return strings(JSON.readTree(response.body()).path("errors"));
  }

  private static List<String> strings(JsonNode array) {
    return array.valueStream().map(JsonNode::asString).toList();
  }

  private HttpResponse<String> get(String bearer, String path) {
    return send("GET", bearer, path, null);
  }

  private HttpResponse<String> post(String bearer, String path, String body) {
    return send("POST", bearer, path, body);
  }

  private HttpResponse<String> put(String bearer, String path, String body) {
    return send("PUT", bearer, path, body);
  }

  private HttpResponse<String> send(String method, String bearer, String path, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .method(
                method,
                method.equals("GET")
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));
    return Http.send(Http.bearer(request, bearer).build());
  }
}
