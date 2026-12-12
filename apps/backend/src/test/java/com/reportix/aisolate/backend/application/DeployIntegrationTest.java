package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.Creator;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.deploy.DeployService;
import com.reportix.aisolate.backend.domain.deploy.PythonArtifacts;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.BuildLab;
import com.reportix.aisolate.backend.support.ToolJars;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import com.reportix.aisolate.plugins.testing.HandlerJars;
import com.reportix.aisolate.plugins.testing.PluginJars;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A project's jar and its {@code aisolate.yaml}, one AirlockVersion and at most its Airlock,
 * deployed in one call without a cluster: the version is created, or saved in place with its jar
 * when it exists; the airlock is created from the file, or each field the file writes replaces the
 * stored one and the rest is kept; the file and the jar must agree; a refusal leaves nothing
 * written. The space comes from the AIsolate UI first. The tests share their spaces and build on
 * each other, so their order is fixed.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class)
@ContextConfiguration(initializers = BackendTestConfig.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DeployIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String SPACE = "/v1/spaces/deploy-lab";

  private static final String DEPLOY = SPACE + "/deploy";

  private static final String AIRLOCK = SPACE + "/airlocks/hr-assistant";

  private static final String VERSION = AIRLOCK + "/versions/v1";

  /** The space the Airlock document tests deploy into. */
  private static final String BLOCK = "/v1/spaces/deploy-block";

  /** The HR tools, the handbook preparator and a rule set. */
  private static final byte[] PROJECT_JAR = projectJar();

  /**
   * The one version, answering with an LLM of its own whose URL reads a variable with a fallback;
   * the data source the tools read is the space's.
   */
  private static final String PROJECT =
      """
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: hr-assistant-v1}
      spec:
        airlock: hr-assistant
        version: v1
        description: First version of the HR assistant.
        preLLM:
          contextPreparator:
            handlers: [HandbookPreparator]
        llm: qwen
        prompt: You are the HR assistant.
        tools: [read_records, aggregate_records]
        llms:
          - {id: qwen, provider: ollama, url: "${LLM_URL:-http://ollama:11434}", model: "qwen3.6:27b-q4_K_M"}
        postLLM:
          answerVerifier:
            handlers: []
      """;

  /** The borrowing airlock's space, and the airlock, as the lending design names them. */
  private static final String PLANNING = "/v1/spaces/planning";

  private static final String BORROWER = PLANNING + "/airlocks/workforce-cost";

  /** What the deploy puts before each sentence on workforce-cost's v1. */
  private static final String COST_V1 = "aisolate.yaml: AirlockVersion workforce-cost-v1: ";

  /** hr-contracts__ and 50 characters: the model sees 64, the most it takes. */
  private static final String LONGEST = "t".repeat(50);

  /** One character more: the model would see 65. */
  private static final String TOO_LONG = LONGEST + "t";

  /** MCP takes a dot in a tool's name; the models do not. */
  private static final String DOTTED = "read.contract_terms";

  /** The lending airlocks' code: the contract tools, and the names the models cannot take. */
  private static final byte[] CONTRACTS_JAR =
      ToolJars.publishing(
          "ContractTools",
          List.of("read_contract_terms", "fetch_salary", LONGEST, TOO_LONG, DOTTED));

  /** workforce-cost's code: its own tool, and one named as the model would see one borrowed. */
  private static final byte[] COST_JAR =
      ToolJars.publishing(
          "CostTools", List.of("estimate_cost", "hr-contracts__read_contract_terms"));

  /**
   * Every face of a tool that is not lent answers this, the name read as {@code X}: the whole body,
   * so nothing in it tells one face from another, a time or an id of the request included.
   */
  private static final String NOT_LENT =
      "{\"detail\":\"invalid form\",\"status\":400,\"title\":\"Bad Request\",\"errors\":[\""
          + COST_V1
          + "spec.tools X is not lent to this airlock\"]}";

  /**
   * deploy-block's archive, defining the tool server archive with a Secret name AIsolate would give
   * it, which a backend without a cluster keeps; with this lending, {@code null} for none.
   */
  private static final String ARCHIVE =
      """
      {"id":"archive","name":"Archive","callers":["*"],
       "tool_servers":[{"id":"archive","url":"https://archive.internal.example/mcp",
                        "audience":"archive-api",
                        "secret_ref":"deploy-block-archive-ts-archive-abc123"}],
       "lending":%s}
      """;

  /** archive's v1: a connector offering the tool server's search_minutes. */
  private static final String ARCHIVE_V1 =
      "{\"version\":\"v1\",\"connector\":{\"tool_server\":\"archive\"},"
          + "\"tools\":[\"search_minutes\"]}";

  /** The name a deploy gives an airlock while a save of it is under way. */
  private static final String RENAMED = "Renamed by the deploy";

  /** What that save lends: v1's fetch_salary, to planning's workforce-cost. */
  private static final String SAVED_LENDING =
      """
      {"version":"v1","to":[{"space":"planning","airlock":"workforce-cost","tools":["fetch_salary"]}]}
      """;

  private final String jasmine = Tokens.forOperator("jasmine", "password");
  private final String rita = Tokens.forOperator("andrew", "password");

  /** Whether {@link #lenders} has run: once, whichever of its tests comes first. */
  private boolean lendersReady;

  @LocalServerPort int port;
  @Autowired JdbcClient db;
  @Autowired TransactionOperations transactions;
  @Autowired AirlockService airlockService;
  @Autowired DeployService deployService;
  private final BuildLab lab = new BuildLab(() -> port, () -> db);

  /**
   * The AIsolate UI's part, the admin's: the spaces with their roles, jasmine the developer of
   * those she deploys into, and the airlocks made before any deploy.
   */
  @BeforeAll
  void createSpacesAndAirlocks() {
    create(
        "/v1/spaces",
        """
        {"id":"deploy-lab","name":"Deploy lab","llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"}],
         "developers":["jasmine@example.com"],"roles":["employee"],
         "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/hr",
                          "secret_ref":"deploy-lab-ds-acme-hr-abc123"}]}
        """);
    create(
        "/v1/spaces",
        """
        {"id":"deploy-other","name":"Deploy other","roles":["employee"]}
        """);
    create(SPACE + "/airlocks", "{\"id\":\"hr-assistant\",\"name\":\"HR assistant\"}");
    create(
        "/v1/spaces/deploy-other/airlocks",
        "{\"id\":\"foreign-assistant\",\"name\":\"Foreign assistant\"}");
    create(
        "/v1/spaces",
        """
        {"id":"deploy-block","name":"Deploy block","llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"}],
         "developers":["jasmine@example.com"],
         "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/hr",
                          "secret_ref":"deploy-block-ds-acme-hr-abc123"}]}
        """);
    create(
        BLOCK + "/airlocks",
        """
        {"id":"kept-assistant","name":"Kept assistant","description":"From the UI.",
         "roles":["ceo"]}
        """);
  }

  @Test
  @Order(2)
  void givenNoToken_whenDeploy_then401() {
    // Arrange
    Map<String, Object> parts = new LinkedHashMap<>();
    parts.put("jar", new Http.FilePart("project.jar", PROJECT_JAR));
    HttpRequest request =
        Http.multipart(HttpRequest.newBuilder(uri(DEPLOY)), "POST", parts).build();

    // Act
    HttpResponse<String> response = Http.send(request);

    // Assert
    assertThat(response.statusCode()).isEqualTo(401);
  }

  @Test
  @Order(4)
  void givenAirlockOfAnotherSpace_whenDeploy_then409TakenThere() {
    // Arrange: ids are global; the file cannot take it either
    String documents = versionOf("foreign-assistant");

    // Act
    HttpResponse<String> response = deploy(jasmine, DEPLOY, PROJECT_JAR, documents);

    // Assert
    assertThat(response.statusCode()).isEqualTo(409);
    assertThat(errors(response))
        .containsExactly(
            "id: An airlock with the id foreign-assistant already exists in space deploy-other.");
  }

  @Test
  @Order(5)
  void givenAirlockNowhereAndNoAirlockDocument_whenDeploy_then404NamingBothWays() {
    // Arrange
    String documents = versionOf("nowhere-assistant");

    // Act
    HttpResponse<String> response = deploy(jasmine, DEPLOY, PROJECT_JAR, documents);

    // Assert
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo(
            "Airlock nowhere-assistant is not in space deploy-lab: add its Airlock document to"
                + " aisolate.yaml, or create it in the AIsolate UI");
  }

  @Test
  @Order(20)
  void givenAirlockDocumentOfANewAirlock_whenDeploy_thenTheAirlockIsCreatedWithItsVersion() {
    // Arrange
    String documents =
        airlockOf(
                "new-assistant",
                "  displayName: New assistant\n  description: Made by the deploy.\n"
                    + "  access: {roles: [founder]}\n")
            + versionOf("new-assistant");

    // Act
    HttpResponse<String> response = deploy(jasmine, BLOCK + "/deploy", PROJECT_JAR, documents);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.path("airlock").path("created").asBoolean()).isTrue();
    assertThat(body.path("airlock").path("updated").asBoolean()).isFalse();
    assertThat(body.path("version").path("created").asBoolean()).isTrue();
    JsonNode airlock = JSON.readTree(get(jasmine, BLOCK + "/airlocks/new-assistant").body());
    assertThat(airlock.path("name").asString()).isEqualTo("New assistant");
    assertThat(airlock.path("description").asString()).isEqualTo("Made by the deploy.");
    assertThat(strings(airlock.path("roles"))).containsExactly("founder");
    assertThat(strings(airlock.path("callers"))).containsExactly("*");
    assertThat(airlock.path("created_by").asString()).isNotBlank();
    assertThat(airlock.path("versions").asInt()).isEqualTo(1);
    JsonNode version =
        JSON.readTree(get(jasmine, BLOCK + "/airlocks/new-assistant/versions/v1").body());
    assertThat(version.path("form").path("llm").asString()).isEqualTo("qwen");
    assertThat(version.path("jar").path("digest").asString()).startsWith("sha256:");
  }

  @Test
  @Order(21)
  void givenAirlockFromTheUiAndAFileWritingItsDescription_whenDeploy_thenSavedAndItsRolesKept() {
    // Arrange: the file leaves the roles and the name out
    String documents =
        airlockOf("kept-assistant", "  description: From the file.\n")
            + versionOf("kept-assistant");

    // Act
    HttpResponse<String> response = deploy(jasmine, BLOCK + "/deploy", PROJECT_JAR, documents);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode outcome = JSON.readTree(response.body()).path("airlock");
    assertThat(outcome.path("created").asBoolean()).isFalse();
    assertThat(outcome.path("updated").asBoolean()).isTrue();
    JsonNode airlock = JSON.readTree(get(jasmine, BLOCK + "/airlocks/kept-assistant").body());
    assertThat(airlock.path("name").asString()).isEqualTo("Kept assistant");
    assertThat(airlock.path("description").asString()).isEqualTo("From the file.");
    assertThat(airlock.path("revision").asInt()).isEqualTo(2);
    assertThat(strings(airlock.path("roles"))).containsExactly("ceo");
  }

  @Test
  @Order(22)
  void givenTheSameAirlockDocumentAgain_whenDeploy_thenTheAirlockIsNotSavedAndTheVersionIs() {
    // Arrange
    String documents =
        airlockOf("kept-assistant", "  description: From the file.\n")
            + versionOf("kept-assistant");
    String before =
        JSON.readTree(get(jasmine, BLOCK + "/airlocks/kept-assistant").body())
            .path("updated_at")
            .asString();

    // Act
    HttpResponse<String> response = deploy(jasmine, BLOCK + "/deploy", PROJECT_JAR, documents);

    // Assert: a form the UI has open is not made stale by a deploy that changes nothing
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.path("airlock").path("created").asBoolean()).isFalse();
    assertThat(body.path("airlock").path("updated").asBoolean()).isFalse();
    assertThat(body.path("version").path("created").asBoolean()).isFalse();
    assertThat(body.path("version").path("revision").asInt()).isEqualTo(2);
    assertThat(
            JSON.readTree(get(jasmine, BLOCK + "/airlocks/kept-assistant").body())
                .path("updated_at")
                .asString())
        .isEqualTo(before);
  }

  @Test
  @Order(23)
  void givenAirlockDocumentAndARefusedVersion_whenDeploy_then400AndNoAirlockCreatedOrSaved() {
    // Arrange: a handler the code lacks refuses the version after the airlock's save: both roll
    // back
    String refused = "handlers: [HandbookPreparator, Faq]";
    String created =
        airlockOf("refused-assistant", "")
            + versionOf("refused-assistant").replace("handlers: [HandbookPreparator]", refused);
    String updated =
        airlockOf("kept-assistant", "  description: Never saved.\n")
            + versionOf("kept-assistant").replace("handlers: [HandbookPreparator]", refused);

    // Act
    HttpResponse<String> create = deploy(jasmine, BLOCK + "/deploy", PROJECT_JAR, created);
    HttpResponse<String> update = deploy(jasmine, BLOCK + "/deploy", PROJECT_JAR, updated);

    // Assert
    assertThat(create.statusCode()).isEqualTo(400);
    assertThat(update.statusCode()).isEqualTo(400);
    assertThat(get(jasmine, BLOCK + "/airlocks/refused-assistant").statusCode()).isEqualTo(404);
    assertThat(
            JSON.readTree(get(jasmine, BLOCK + "/airlocks/kept-assistant").body())
                .path("description")
                .asString())
        .isEqualTo("From the file.");
  }

  @Test
  @Order(24)
  void givenASpaceBedrockModel_whenDeploy_thenTheResultSaysWhereItsRequestsGo() {
    // Arrange: a space whose Bedrock model keeps a Secret by the name the space gives it (no
    // cluster here), and a new airlock from the file
    create(
        "/v1/spaces",
        """
        {"id":"deploy-notice","name":"Deploy notice","developers":["jasmine@example.com"],
         "llms":[{"id":"claude","provider":"bedrock",
                  "url":"https://bedrock-runtime.eu-central-1.amazonaws.com",
                  "model":"eu.anthropic.claude-haiku-4-5-20251001-v1:0",
                  "secret_ref":"deploy-notice-llm-claude-abc123"}],
         "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/hr",
                          "secret_ref":"deploy-notice-ds-acme-hr-abc123"}]}
        """);
    String documents =
        airlockOf("notice-assistant", "  displayName: Notice\n") + versionOf("notice-assistant");

    // Act
    HttpResponse<String> response =
        deploy(jasmine, "/v1/spaces/deploy-notice/deploy", PROJECT_JAR, documents);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(strings(JSON.readTree(response.body()).path("notices")))
        .containsExactly(
            "model claude: eu.anthropic.claude-haiku-4-5-20251001-v1:0 is a geography profile:"
                + " requests are processed in one of the Regions of its geography, eu.");
  }

  @Test
  @Order(25)
  void givenAirlockFromTheUiWithABedrockModel_whenTheFileListsIt_thenSavedKeepingItsSecret() {
    // Arrange: the AIsolate UI gave the airlock's model its keys (no cluster here: a Secret name
    // the airlock would give); the file lists the model as a project can, with no Secret, and
    // renames the airlock, so the deploy saves it
    String url = "https://bedrock-runtime.eu-central-1.amazonaws.com";
    String model = "anthropic.claude-haiku-4-5-20251001-v1:0";
    String secretRef = "deploy-notice-kept-bedrock-llm-sonnet-abc123";
    create(
        "/v1/spaces/deploy-notice/airlocks",
        """
        {"id":"kept-bedrock","name":"Kept Bedrock",
         "llms":[{"id":"sonnet","provider":"bedrock","url":"%s","model":"%s","secret_ref":"%s"}]}
        """
            .formatted(url, model, secretRef));
    String documents =
        airlockOf(
                "kept-bedrock",
                "  displayName: Kept\n  llms:\n    - {id: sonnet, provider: bedrock, url: \""
                    + url
                    + "\", model: \""
                    + model
                    + "\"}\n")
            + versionOf("kept-bedrock");

    // Act
    HttpResponse<String> response =
        deploy(jasmine, "/v1/spaces/deploy-notice/deploy", PROJECT_JAR, documents);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.path("airlock").path("updated").asBoolean()).isTrue();
    assertThat(strings(body.path("notices")))
        .containsExactly(
            "model claude: eu.anthropic.claude-haiku-4-5-20251001-v1:0 is a geography profile:"
                + " requests are processed in one of the Regions of its geography, eu.",
            "model sonnet: anthropic.claude-haiku-4-5-20251001-v1:0 is a model id: requests are"
                + " processed in the Region of its URL, eu-central-1.");
    JsonNode airlock =
        JSON.readTree(get(jasmine, "/v1/spaces/deploy-notice/airlocks/kept-bedrock").body());
    assertThat(airlock.path("name").asString()).isEqualTo("Kept");
    assertThat(airlock.path("llms").path(0).path("secret_ref").asString()).isEqualTo(secretRef);
  }

  @Test
  @Order(26)
  void givenAProjectFileWhoseVersionIsAGateway_whenDeploy_then400AndNothingStored() {
    // Arrange: a deploy brings code, which a gateway never runs; the file would create its airlock
    String documents =
        airlockOf("gateway-deployed", "")
            + """
            apiVersion: aisolate.dev/v1
            kind: AirlockVersion
            metadata: {name: gateway-deployed-v1}
            spec:
              airlock: gateway-deployed
              version: v1
              gateway: {models: [granite]}
            """;

    // Act
    HttpResponse<String> response = deploy(jasmine, BLOCK + "/deploy", PROJECT_JAR, documents);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            "aisolate.yaml: AirlockVersion gateway-deployed-v1: spec.gateway: a gateway takes no"
                + " code; create it in the AIsolate UI or through the API");
    assertThat(get(jasmine, BLOCK + "/airlocks/gateway-deployed").statusCode()).isEqualTo(404);
  }

  @Test
  @Order(27)
  void givenAGatewayCreatedInTheUi_whenAProjectIsDeployedOntoIt_then400AndNothingStored() {
    // Arrange: v1 of gateway-kept is a gateway; the file would save the airlock, then v1 with code
    create(BLOCK + "/airlocks", "{\"id\":\"gateway-kept\",\"name\":\"Gateway kept\"}");
    create(
        BLOCK + "/airlocks/gateway-kept/versions",
        "{\"version\":\"v1\",\"gateway\":{\"models\":[\"granite\"]}}");
    String documents =
        airlockOf("gateway-kept", "  description: Never saved.\n") + versionOf("gateway-kept");

    // Act
    HttpResponse<String> response = deploy(jasmine, BLOCK + "/deploy", PROJECT_JAR, documents);

    // Assert: refused before the airlock's save; v1 is the gateway it was, without code
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            "AirlockVersion gateway-kept-v1: version: gateway-kept/v1 is a gateway, which takes no"
                + " code");
    JsonNode airlock = JSON.readTree(get(jasmine, BLOCK + "/airlocks/gateway-kept").body());
    assertThat(airlock.path("description").asString()).isEmpty();
    assertThat(airlock.path("revision").asInt()).isEqualTo(1);
    JsonNode v1 = JSON.readTree(get(jasmine, BLOCK + "/airlocks/gateway-kept/versions/v1").body());
    assertThat(v1.path("revision").asInt()).isEqualTo(1);
    assertThat(v1.path("jar").isNull()).isTrue();
    assertThat(strings(v1.path("form").path("gateway").path("models"))).containsExactly("granite");
  }

  @Test
  @Order(27)
  void givenAStoredConnector_whenAProjectNamesIt_thenRefusedAndNothingSaved() {
    // Arrange: v1 of archive is a connector, made through the API; the file would save the
    // airlock, then v1 with code
    archive();
    String documents = airlockOf("archive", "  description: Never saved.\n") + versionOf("archive");

    // Act
    HttpResponse<String> response = deploy(jasmine, BLOCK + "/deploy", PROJECT_JAR, documents);

    // Assert: refused before the airlock's save, in the words a stored gateway gets; v1 is the
    // connector it was, without code
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            "AirlockVersion archive-v1: version: archive/v1 is a connector, which takes no code");
    JsonNode airlock = JSON.readTree(get(jasmine, BLOCK + "/airlocks/archive").body());
    assertThat(airlock.path("description").asString()).isEmpty();
    assertThat(airlock.path("revision").asInt()).isEqualTo(1);
    assertThat(airlock.path("tool_servers").path(0).path("id").asString()).isEqualTo("archive");
    JsonNode v1 = JSON.readTree(get(jasmine, BLOCK + "/airlocks/archive/versions/v1").body());
    assertThat(v1.path("revision").asInt()).isEqualTo(1);
    assertThat(v1.path("jar").isNull()).isTrue();
    assertThat(v1.path("form").path("connector"))
        .isEqualTo(JSON.readTree("{\"tool_server\":\"archive\"}"));
  }

  @Test
  @Order(6)
  void givenJarAndProjectFile_whenDeploy_then200WithAirlockVersionJarAndNoWarning() {
    // Arrange / Act
    HttpResponse<String> response = deploy(jasmine, DEPLOY, PROJECT_JAR, PROJECT);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.path("airlock").path("id").asString()).isEqualTo("hr-assistant");
    assertThat(body.path("airlock").path("name").asString()).isEqualTo("HR assistant");
    JsonNode version = body.path("version");
    assertThat(version.path("version").asString()).isEqualTo("v1");
    assertThat(version.path("description").asString())
        .isEqualTo("First version of the HR assistant.");
    assertThat(version.path("revision").asInt()).isEqualTo(1);
    assertThat(version.path("created").asBoolean()).isTrue();
    assertThat(version.path("endpoint").asString())
        .endsWith("/v1/spaces/deploy-lab/airlocks/hr-assistant/versions/v1/chat");
    assertThat(body.path("jar").path("digest").asString()).matches("sha256:[0-9a-f]{64}");
    assertThat(strings(body.path("jar").path("tools")))
        .containsExactly("read_records", "aggregate_records");
    assertThat(strings(body.path("jar").path("handlers"))).containsExactly("HandbookPreparator");
    assertThat(body.path("warnings").isEmpty()).isTrue();
    // The version sees no Bedrock model
    assertThat(body.path("notices").isArray()).isTrue();
    assertThat(body.path("notices").isEmpty()).isTrue();
    assertThat(body.path("cluster").isNull()).isTrue();
    JsonNode stored = JSON.readTree(get(jasmine, VERSION).body());
    assertThat(stored.path("airlock_id").asString()).isEqualTo("hr-assistant");
    // The variable's fallback, read into the parsed value
    assertThat(stored.path("form").path("llms").path(0).path("url").asString())
        .isEqualTo("http://ollama:11434");
    assertThat(stored.path("main_llm").path("from").asString()).isEqualTo("version");
    assertThat(strings(stored.path("form").path("context_preparators")))
        .containsExactly("HandbookPreparator");
    JsonNode jar = stored.path("jar");
    assertThat(jar.path("digest").asString()).isEqualTo(body.path("jar").path("digest").asString());
    assertThat(jar.path("size").asLong()).isEqualTo(PROJECT_JAR.length);
    assertThat(jar.path("language").asString()).isEqualTo("java");
    assertThat(jar.path("tools").path(0).path("plugin").asString()).isEqualTo("hr-tools");
    assertThat(jar.path("tools").path(0).path("data_source").asString()).isEqualTo("acme_hr");
    assertThat(jar.path("handlers").path(0).path("stage").asString()).isEqualTo("context_prep");
    assertThat(jar.path("rules").path(0).path("entity").asString()).isEqualTo("hr.compensation");
    assertThat(jar.path("rules").path(0).path("rules_count").asInt()).isEqualTo(1);
    // The airlock itself is as the UI made it: a version does not save it
    JsonNode airlock = JSON.readTree(get(jasmine, AIRLOCK).body());
    assertThat(airlock.path("revision").asInt()).isEqualTo(1);
    assertThat(airlock.path("versions").asInt()).isEqualTo(1);
  }

  @Test
  @Order(7)
  void givenSecondDeployOfTheSameVersion_whenDeploy_thenSavedInPlaceAtRevision2() {
    // Arrange / Act
    HttpResponse<String> response = deploy(jasmine, DEPLOY, PROJECT_JAR, PROJECT);

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    JsonNode version = JSON.readTree(response.body()).path("version");
    assertThat(version.path("created").asBoolean()).isFalse();
    assertThat(version.path("revision").asInt()).isEqualTo(2);
    assertThat(list(AIRLOCK + "/versions")).hasSize(1);
  }

  @Test
  @Order(8)
  void givenHandlerNotInTheCode_whenDeploy_then400NamingIt() {
    // Arrange: the version's own check, run once, with the code the deploy brings
    String documents =
        PROJECT.replace("handlers: [HandbookPreparator]", "handlers: [HandbookPreparator, Faq]");

    // Act
    HttpResponse<String> response = deploy(jasmine, DEPLOY, PROJECT_JAR, documents);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            "AirlockVersion hr-assistant-v1: context_preparators: Faq is not a context preparator"
                + " of this version's code");
    assertThat(revision()).isEqualTo(2);
  }

  @Test
  @Order(9)
  void givenCodeToolNotListed_whenDeploy_thenWarning() {
    // Arrange
    String documents =
        PROJECT.replace("tools: [read_records, aggregate_records]", "tools: [read_records]");

    // Act
    HttpResponse<String> response = deploy(jasmine, DEPLOY, PROJECT_JAR, documents);

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(strings(JSON.readTree(response.body()).path("warnings")))
        .containsExactly(
            "tool aggregate_records of this project is not in tools, so the model cannot call"
                + " it");
    assertThat(revision()).isEqualTo(3);
  }

  @Test
  @Order(10)
  void givenVersionReadBeforeADeploy_whenSavedWithWhatItRead_then409AndTheDeployStands() {
    // Arrange: the AIsolate UI opens the version; a deploy then saves it
    JsonNode read = JSON.readTree(get(jasmine, VERSION).body());
    assertThat(deploy(jasmine, DEPLOY, PROJECT_JAR, PROJECT).statusCode()).isEqualTo(200);
    HttpRequest.Builder save =
        HttpRequest.newBuilder(uri(VERSION))
            .header("Content-Type", "application/json")
            .header("If-Match", "\"" + read.path("updated_at").asString() + "\"")
            .PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(read.path("form"))));

    // Act
    HttpResponse<String> response = send(save, jasmine);

    // Assert: the tab's save would have undone the deploy's tools
    assertThat(response.statusCode()).isEqualTo(409);
    assertThat(errors(response))
        .containsExactly(
            "updated_at: Saved by someone else since you opened it; reload it and save again.");
    assertThat(revision()).isEqualTo(read.path("revision").asInt() + 1);
  }

  @Test
  @Order(11)
  void givenASecondVersionName_whenDeploy_thenItRunsBesideTheFirst() {
    // Arrange: the same project under another name, sent as a file part
    byte[] yaml =
        PROJECT
            .replace("hr-assistant-v1", "hr-assistant-v2")
            .replace("version: v1", "version: v2")
            .getBytes(StandardCharsets.UTF_8);
    Map<String, Object> parts = new LinkedHashMap<>();
    parts.put("jar", new Http.FilePart("project.jar", PROJECT_JAR));
    parts.put("documents", new Http.FilePart("aisolate.yaml", yaml, "application/yaml"));

    // Act
    HttpResponse<String> response =
        send(Http.multipart(HttpRequest.newBuilder(uri(DEPLOY)), "POST", parts), jasmine);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("version").path("created").asBoolean()).isTrue();
    assertThat(list(AIRLOCK + "/versions"))
        .extracting(v -> v.path("version").asString())
        .containsExactly("v1", "v2");
    assertThat(JSON.readTree(get(jasmine, AIRLOCK).body()).path("versions").asInt()).isEqualTo(2);
  }

  @Test
  @Order(12)
  void givenCredentialsAndNoCluster_whenDeploy_then400AndNoPasswordInTheAnswer() {
    // Arrange: the variables fill the airlock's data source login; no cluster keeps Secrets here
    String documents =
        airlockOf(
                "hr-assistant",
                """
                  dataSources:
                    - id: payroll
                      url: jdbc:postgresql://acme-db:5432/payroll
                      username: ${HR_USERNAME}
                      password: ${HR_PASSWORD}
                """)
            + PROJECT;
    String variables = "{\"HR_USERNAME\":\"reader\",\"HR_PASSWORD\":\"hunter2\"}";

    // Act
    HttpResponse<String> response = deploy(jasmine, DEPLOY, PROJECT_JAR, documents, variables);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            "Airlock hr-assistant: data_sources[0].password: no cluster is configured to keep it"
                + " in a Secret");
    assertThat(response.body().contains("hunter2")).as("the password in the answer").isFalse();
    assertThat(response.body().contains("reader")).as("the username in the answer").isFalse();
    assertThat(revision()).isEqualTo(4);
  }

  @Test
  @Order(13)
  void givenCodeReadingTheSpacesDataSource_whenSpaceSavedWithoutIt_then400NamingTheVersions() {
    // Arrange: both versions' HR tools read acme_hr, which only the space defines
    String withoutDataSource =
        """
        {"id":"deploy-lab","name":"Deploy lab","llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"}],
         "developers":["jasmine@example.com"],"roles":["employee"]}
        """;

    // Act
    HttpResponse<String> response =
        send(
            HttpRequest.newBuilder(uri(SPACE))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(withoutDataSource)),
            rita);

    // Assert: their tool servers would refuse to start; the space keeps it
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .singleElement()
        .asString()
        .startsWith(
            "data_sources: deploy-lab/hr-assistant/v1 and deploy-lab/hr-assistant/v2 would each"
                + " have no data source acme_hr, which its plugin ")
        .endsWith(" reads; keep it, or define it on the airlock first");
    assertThat(JSON.readTree(get(jasmine, SPACE).body()).path("data_sources")).hasSize(1);
  }

  @Test
  @Order(14)
  void givenAPythonArtifact_whenDeployedAsPython_thenTheManifestIsTheCode() {
    // Arrange: the same project, its code a Python zip, as a new airlock's v1
    String project = airlockOf("py-assistant", "") + versionOf("py-assistant");
    byte[] zip = PythonArtifacts.zip();

    // Act
    HttpResponse<String> response = deployAs("python", zip, project);

    // Assert: read from the manifest, never run; the verifier it lists nowhere is a warning
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode body = JSON.readTree(response.body());
    assertThat(strings(body.path("jar").path("tools")))
        .containsExactly("aggregate_records", "read_records");
    assertThat(strings(body.path("warnings")))
        .containsExactly(
            "verifier SalaryVerifier of this project is listed nowhere and runs nowhere");
    JsonNode stored =
        JSON.readTree(get(jasmine, SPACE + "/airlocks/py-assistant/versions/v1").body());
    assertThat(stored.path("jar").path("language").asString()).isEqualTo("python");
    assertThat(stored.path("jar").path("size").asLong()).isEqualTo(zip.length);
  }

  @Test
  @Order(16)
  void givenFileWithoutAPrompt_whenDeploy_then400ByTheLoader() {
    // Arrange: a version from the UI gets the default prompt; a deploy says what it runs
    String documents = PROJECT.replace("  prompt: You are the HR assistant.\n", "");

    // Act
    HttpResponse<String> response = deploy(jasmine, DEPLOY, PROJECT_JAR, documents);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly("aisolate.yaml: AirlockVersion hr-assistant-v1: spec.prompt is required");
  }

  @ParameterizedTest
  @CsvSource({
    "python, artifact: no aisolate-manifest.json",
    "ruby, 'language: java or python, not ruby'"
  })
  @Order(15)
  void givenAJarSentAsPythonOrAnUnknownLanguage_whenDeploy_then400NamingIt(
      String language, String expected) {
    // Arrange / Act
    HttpResponse<String> response = deployAs(language, PROJECT_JAR, PROJECT);

    // Assert
    assertThat(response.statusCode()).isEqualTo(400);
    assertThat(errors(response)).anySatisfy(error -> assertThat(error).startsWith(expected));
  }

  @Test
  @Order(28)
  void givenALendingNamingAToolTheVersionLacks_whenDeployed_thenTheDesignsSentence() {
    // Arrange: one deploy creates hr-contracts and its v2, and lends a tool v2 does not list
    String project = contractsProject("read_payroll");

    // Act
    HttpResponse<String> response = deploy(jasmine, DEPLOY, PROJECT_JAR, project);

    // Assert: checked once v2 is saved, and refused whole: no airlock, no version
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            "Airlock hr-contracts: lending.to[0].tools read_payroll is not a tool of version v2");
    assertThat(get(jasmine, SPACE + "/airlocks/hr-contracts").statusCode()).isEqualTo(404);
    assertThat(get(jasmine, SPACE + "/airlocks/hr-contracts/versions/v2").statusCode())
        .isEqualTo(404);
  }

  @Test
  @Order(29)
  void givenAProjectThatCreatesAVersionAndLendsIt_whenDeployed_thenSaved() {
    // Arrange: the same deploy, lending a tool v2 lists
    String project = contractsProject("read_records");

    // Act
    HttpResponse<String> response = deploy(jasmine, DEPLOY, PROJECT_JAR, project);

    // Assert: one deploy may create a version and lend it
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode body = JSON.readTree(response.body());
    assertThat(body.path("airlock").path("created").asBoolean()).isTrue();
    assertThat(body.path("version").path("created").asBoolean()).isTrue();
    assertThat(JSON.readTree(get(jasmine, SPACE + "/airlocks/hr-contracts").body()).path("lending"))
        .isEqualTo(
            JSON.readTree(
                "{\"version\":\"v2\",\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
                    + "\"tools\":[\"read_records\"]}]}"));
    assertThat(get(jasmine, SPACE + "/airlocks/hr-contracts/versions/v2").statusCode())
        .isEqualTo(200);
  }

  static Stream<Arguments>
      givenABorrowedToolThatIsNotLent_whenDeployed_thenTheSameAnswerWhateverTheReason() {
    return Stream.of(
        arguments(named("no airlock of that id anywhere", "ghost/read_contract_terms")),
        arguments(named("no such tool of the airlock", "hr-contracts/no_such_tool")),
        arguments(named("lent to another airlock alone", "hr-contracts/fetch_salary")),
        arguments(
            named(
                "lent to an airlock of that id in another space", "hr-other/read_contract_terms")),
        arguments(named("lent, its lending version a built draft", "hr-draft/read_contract_terms")),
        arguments(
            named(
                "lent, its lending version a stopped built version",
                "hr-stopped/read_contract_terms")));
  }

  @ParameterizedTest(name = "{0}")
  @Order(30)
  @MethodSource
  void givenABorrowedToolThatIsNotLent_whenDeployed_thenTheSameAnswerWhateverTheReason(
      String name) {
    // Arrange
    lenders();

    // Act
    HttpResponse<String> response = deployCost("v1", List.of("estimate_cost", name));

    // Assert: one sentence, and the answer tells this face from another by the name alone
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(COST_V1 + "spec.tools " + name + " is not lent to this airlock");
    assertThat(response.body().replace(name, "X")).isEqualTo(NOT_LENT);
    assertThat(get(jasmine, BORROWER + "/versions/v1").statusCode()).isEqualTo(404);
  }

  @Test
  @Order(31)
  void givenALentTool_whenDeployed_thenSavedAsWritten() {
    // Arrange: hr-contracts lends v3's read_contract_terms to planning's workforce-cost
    lenders();
    List<String> tools = List.of("estimate_cost", "hr-contracts/read_contract_terms");

    // Act: v2, so that every refusal's test finds no v1, whatever ran before it
    HttpResponse<String> response = deployCost("v2", tools);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode version = JSON.readTree(get(jasmine, BORROWER + "/versions/v2").body());
    assertThat(strings(version.path("form").path("tools"))).isEqualTo(tools);
  }

  @Test
  @Order(32)
  void givenNineLendingAirlocks_whenDeployed_thenTheWholeVersionIsRefused() {
    // Arrange: hr-lender-1 to 9 each lend read_contract_terms and fetch_salary to workforce-cost
    lenders();
    List<String> tools = new ArrayList<>(List.of("estimate_cost"));
    for (int i = 1; i <= 8; i++) {
      tools.add("hr-lender-" + i + "/read_contract_terms");
    }
    tools.add("hr-lender-9/read_contract_terms");
    tools.add("hr-lender-9/fetch_salary");

    // Act
    HttpResponse<String> response = deployCost("v1", tools);

    // Assert: the ninth airlock's tools, each lent, are past the limit, and the eight go with them
    String past = ": this version borrows from more than 8 airlocks (platform.lending.maxAirlocks)";
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            COST_V1 + "spec.tools hr-lender-9/read_contract_terms" + past,
            COST_V1 + "spec.tools hr-lender-9/fetch_salary" + past);
    assertThat(get(jasmine, BORROWER + "/versions/v1").statusCode()).isEqualTo(404);
  }

  @Test
  @Order(33)
  void givenBorrowedNamesTheModelsCannotTake_whenDeployed_thenEachSentence() {
    // Arrange: hr-contracts lends each of them; workforce-cost's code has a tool named as the model
    // would see hr-contracts/read_contract_terms
    lenders();
    List<String> tools =
        List.of(
            "estimate_cost",
            "hr-contracts__read_contract_terms",
            "hr-contracts/" + LONGEST,
            "hr-contracts/" + TOO_LONG,
            "hr-contracts/" + DOTTED,
            "hr-contracts/read_contract_terms");

    // Act
    HttpResponse<String> response = deployCost("v1", tools);

    // Assert: 64 characters pass; nothing is saved
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            COST_V1
                + "spec.tools hr-contracts/"
                + TOO_LONG
                + ": the model would see it as hr-contracts__"
                + TOO_LONG
                + ", longer than 64 characters",
            COST_V1
                + "spec.tools hr-contracts/read.contract_terms: the model would see it as"
                + " hr-contracts__read.contract_terms, which holds a character outside A-Z a-z 0-9"
                + " _ -",
            COST_V1
                + "spec.tools hr-contracts/read_contract_terms: the model would see it as"
                + " hr-contracts__read_contract_terms, the name of another tool of this version");
    assertThat(get(jasmine, BORROWER + "/versions/v1").statusCode()).isEqualTo(404);
  }

  @Test
  @Order(34)
  void givenALendingThatDoesNotHold_whenADeployUpdatesTheAirlock_thenTheAirlockStaysAsItWas() {
    // Arrange: hr-other lends v1's read_contract_terms; the file lends a tool v1 lacks
    lenders();
    String airlock = SPACE + "/airlocks/hr-other";
    JsonNode before = JSON.readTree(get(jasmine, airlock).body());
    int versionBefore =
        JSON.readTree(get(jasmine, airlock + "/versions/v1").body()).path("revision").asInt();
    String project =
        lenderProject(
            "hr-other",
            "v1",
            "{version: v1, to: [{space: sales, airlock: workforce-cost, tools: [read_payroll]}]}");

    // Act
    HttpResponse<String> response = deploy(jasmine, DEPLOY, CONTRACTS_JAR, project);

    // Assert: the airlock's save and the version's roll back with the refusal
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(errors(response))
        .containsExactly(
            "Airlock hr-other: lending.to[0].tools read_payroll is not a tool of version v1");
    JsonNode after = JSON.readTree(get(jasmine, airlock).body());
    assertThat(after.path("lending")).isEqualTo(before.path("lending"));
    assertThat(after.path("revision")).isEqualTo(before.path("revision"));
    assertThat(after.path("updated_at")).isEqualTo(before.path("updated_at"));
    assertThat(
            JSON.readTree(get(jasmine, airlock + "/versions/v1").body()).path("revision").asInt())
        .isEqualTo(versionBefore);
  }

  static Stream<Arguments>
      givenASaveOfTheAirlockAndADeployAtOnce_whenBothCommit_thenTheLendingIsTheLastWritersAndNothingIsDropped() {
    return Stream.of(
        // The deploy, whose file names no lending, keeps the one the save wrote.
        arguments(named("the save holds the row first", true), true, 200, true),
        // The save, read before the deploy, waits behind it and is refused: it lends nothing.
        arguments(named("the deploy commits first", false), true, 409, false),
        // A deploy that changes nothing of the airlock still holds its row: the save waits for
        // it, then finds the airlock as it read it, and commits.
        arguments(
            named("a deploy leaving the airlock as it was commits first", false),
            false,
            200,
            true));
  }

  @ParameterizedTest(name = "{0}")
  @Order(35)
  @MethodSource
  void
      givenASaveOfTheAirlockAndADeployAtOnce_whenBothCommit_thenTheLendingIsTheLastWritersAndNothingIsDropped(
          boolean saveFirst, boolean renames, int secondAnswers, boolean saveStands)
          throws Exception {
    // Arrange: an airlock lending v1's read_contract_terms, as the AIsolate UI reads it, and the
    // save it makes of it: the same form, lending v1's fetch_salary instead. The deploy renames
    // the airlock and saves v1, or names no Airlock and creates v2
    String airlock = BuildLab.unique();
    lend(airlock, "v1", lendsToCost("v1", "read_contract_terms"));
    String path = SPACE + "/airlocks/" + airlock;
    JsonNode read = JSON.readTree(get(jasmine, path).body());
    assertThat(read.path("lending").isObject()).as(read.toString()).isTrue();
    String ifMatch = "\"" + read.path("updated_at").asString() + "\"";
    ObjectNode saved = (ObjectNode) read.deepCopy();
    saved.set("lending", JSON.readTree(SAVED_LENDING));
    AirlockFormDTO form = JSON.treeToValue(saved, AirlockFormDTO.class);
    String project = renames ? renamedProject(airlock) : lenderVersion(airlock, "v2");
    ExecutorService other = Executors.newSingleThreadExecutor();
    try {

      // Act: the first writer holds the airlock's row, uncommitted, until the second waits for it
      Future<HttpResponse<String>> second =
          transactions.execute(first -> {
            db.sql("SET LOCAL lock_timeout = '5s'").update();
            Future<HttpResponse<String>> waiting;
            if (saveFirst) {
              airlockService.updateAirlock("deploy-lab", airlock, form, ifMatch);
              waiting = other.submit(() -> deploy(jasmine, DEPLOY, CONTRACTS_JAR, project));
            } else {
              deployService.deploy(
                  "deploy-lab",
                  new MockMultipartFile("jar", "project.jar", null, CONTRACTS_JAR),
                  null,
                  project,
                  null,
                  new Creator("jasmine", "Jasmine"));
              waiting =
                  other.submit(() -> putIfMatch(path, JSON.writeValueAsString(saved), ifMatch));
            }
            lab.awaitWaitingForARow(1);
            return waiting;
          });
      HttpResponse<String> answered = second.get(1, TimeUnit.MINUTES);

      // Assert: the airlock is the last writer's, and nothing of the other's that it kept is lost
      JsonNode stored = JSON.readTree(get(jasmine, path).body());
      assertThat(answered.statusCode()).as(answered.body()).isEqualTo(secondAnswers);
      assertThat(stored.path("name").asString())
          .isEqualTo(renames ? RENAMED : read.path("name").asString());
      assertThat(stored.path("lending"))
          .isEqualTo(saveStands ? saved.path("lending") : read.path("lending"));
    } finally {
      // A call still under way is interrupted, never waited for without a limit.
      other.shutdownNow();
    }
  }

  @Test
  @Order(36)
  void
      givenAConnectorLendingIt_whenTheBorrowerDeploys_thenSavedAndBeforeTheLendingTheOneSentence() {
    // Arrange: archive's v1 is a connector offering search_minutes, and archive lends nothing yet;
    // hr-lender-1 to 8 each lend read_contract_terms to workforce-cost
    lenders();
    archive();
    List<String> tools = List.of("estimate_cost", "archive/search_minutes");
    List<String> ninth = new ArrayList<>(List.of("estimate_cost"));
    for (int i = 1; i <= 8; i++) {
      ninth.add("hr-lender-" + i + "/read_contract_terms");
    }
    ninth.add("archive/search_minutes");

    // Act: before the lending, after it, and the connector the ninth airlock the version borrows
    // from
    HttpResponse<String> before = deployCost("v1", tools);
    HttpResponse<String> lent =
        lab.put(
            jasmine,
            BLOCK + "/airlocks/archive",
            ARCHIVE.formatted(
                "{\"version\":\"v1\",\"to\":[{\"space\":\"planning\","
                    + "\"airlock\":\"workforce-cost\",\"tools\":[\"search_minutes\"]}]}"));
    HttpResponse<String> after = deployCost("v5", tools);
    HttpResponse<String> past = deployCost("v1", ninth);

    // Assert: not lent, the one sentence and its face, whoever the lender is; lent, saved as
    // written; past the limit, the count is by name, so a connector's counts like any other
    assertThat(before.statusCode()).as(before.body()).isEqualTo(400);
    assertThat(errors(before))
        .containsExactly(COST_V1 + "spec.tools archive/search_minutes is not lent to this airlock");
    assertThat(before.body().replace("archive/search_minutes", "X")).isEqualTo(NOT_LENT);
    assertThat(lent.statusCode()).as(lent.body()).isEqualTo(200);
    assertThat(after.statusCode()).as(after.body()).isEqualTo(200);
    JsonNode v5 = JSON.readTree(get(jasmine, BORROWER + "/versions/v5").body());
    assertThat(strings(v5.path("form").path("tools"))).isEqualTo(tools);
    assertThat(past.statusCode()).as(past.body()).isEqualTo(400);
    assertThat(errors(past))
        .containsExactly(
            COST_V1
                + "spec.tools archive/search_minutes: this version borrows from more than 8"
                + " airlocks (platform.lending.maxAirlocks)");
    assertThat(get(jasmine, BORROWER + "/versions/v1").statusCode()).isEqualTo(404);
  }

  /**
   * planning and its workforce-cost, and the airlocks of deploy-lab that lend to it, or seem to:
   * hr-contracts lends v3's read_contract_terms and the names the models cannot take to it, and
   * fetch_salary to planning's other; hr-other lends to an airlock of the same id in sales;
   * hr-draft and hr-stopped name a built version that lends nothing, a draft and a stopped one;
   * hr-lender-1 to 9 each lend it two tools. hr-contracts may be there already, as the lending
   * tests above leave it: the deploy replaces its block whole.
   */
  private void lenders() {
    if (lendersReady) {
      return;
    }
    create(
        "/v1/spaces",
        """
        {"id":"planning","name":"Planning","llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"}],
         "developers":["jasmine@example.com"],
         "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/hr",
                          "secret_ref":"planning-ds-acme-hr-abc123"}]}
        """);
    create(PLANNING + "/airlocks", "{\"id\":\"workforce-cost\",\"name\":\"Workforce cost\"}");
    lend(
        "hr-contracts",
        "v3",
        "{version: v3, to: [{space: planning, airlock: workforce-cost, tools: [read_contract_terms,"
            + " "
            + String.join(", ", LONGEST, TOO_LONG, DOTTED)
            + "]}, {space: planning, airlock: other, tools: [fetch_salary]}]}");
    lend(
        "hr-other",
        "v1",
        "{version: v1, to: [{space: sales, airlock: workforce-cost, tools:"
            + " [read_contract_terms]}]}");
    for (String airlock : List.of("hr-draft", "hr-stopped")) {
      lend(airlock, "v1", null);
      // As a builder leaves it once stopped: a stopped version keeps its testers for a restart.
      db.sql(
              "INSERT INTO airlock_versions (airlock_id, version, definition, built_from, built_by,"
                  + " state, testers, running_since) VALUES (?, 'b1', '{\"llm\":\"granite\","
                  + "\"tools\":[\"read_contract_terms\"]}'::jsonb, 'v1', 'builder@example.com',"
                  + " 'stopped', '[\"builder@example.com\"]'::jsonb, now())")
          .params(airlock)
          .update();
      // A lending may name a stopped built version, which lends nothing while it runs nothing.
      lend(airlock, "v1", lendsToCost("b1", "read_contract_terms"));
    }
    // Restarted, it is its builder's draft again, which answers its testers alone.
    db.sql(
            "UPDATE airlock_versions SET state = 'draft', running_since = now()"
                + " WHERE airlock_id = 'hr-draft' AND version = 'b1'")
        .update();
    for (int i = 1; i <= 9; i++) {
      lend("hr-lender-" + i, "v1", lendsToCost("v1", "read_contract_terms, fetch_salary"));
    }
    lendersReady = true;
  }

  /**
   * deploy-block's archive, lending nothing, and its v1, a connector, made through the API once:
   * the first test that needs them makes them.
   */
  private void archive() {
    if (get(jasmine, BLOCK + "/airlocks/archive").statusCode() == 404) {
      create(BLOCK + "/airlocks", ARCHIVE.formatted("null"));
      create(BLOCK + "/airlocks/archive/versions", ARCHIVE_V1);
    }
  }

  /** jasmine's deploy of a lending airlock into deploy-lab with the contract tools. */
  private void lend(String airlock, String version, String lending) {
    HttpResponse<String> deployed =
        deploy(jasmine, DEPLOY, CONTRACTS_JAR, lenderProject(airlock, version, lending));
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
  }

  /** A lending block, in the file's flow style, of these tools to planning's workforce-cost. */
  private static String lendsToCost(String version, String tools) {
    return "{version: "
        + version
        + ", to: [{space: planning, airlock: workforce-cost, tools: ["
        + tools
        + "]}]}";
  }

  /**
   * A lending airlock's Airlock with this block (none when null) and its version listing every
   * contract tool.
   */
  private static String lenderProject(String airlock, String version, String lending) {
    return airlockOf(airlock, lending == null ? "" : "  lending: " + lending + "\n")
        + lenderVersion(airlock, version);
  }

  /**
   * A lending airlock's v1 under another name, its Airlock saying nothing of its lending, which the
   * deploy then keeps as stored.
   */
  private static String renamedProject(String airlock) {
    return airlockOf(airlock, "  displayName: " + RENAMED + "\n") + lenderVersion(airlock, "v1");
  }

  /** A lending airlock's version listing every contract tool. */
  private static String lenderVersion(String airlock, String version) {
    return """
    apiVersion: aisolate.dev/v1
    kind: AirlockVersion
    metadata: {name: %1$s-%2$s}
    spec:
      airlock: %1$s
      version: %2$s
      llm: granite
      prompt: Answer from the contracts.
      tools: [read_contract_terms, fetch_salary, %3$s]
    """
        .formatted(airlock, version, String.join(", ", LONGEST, TOO_LONG, DOTTED));
  }

  /** jasmine's deploy of workforce-cost's version in planning, listing these tools. */
  private HttpResponse<String> deployCost(String version, List<String> tools) {
    String documents =
        """
        apiVersion: aisolate.dev/v1
        kind: AirlockVersion
        metadata: {name: workforce-cost-%1$s}
        spec:
          airlock: workforce-cost
          version: %1$s
          llm: granite
          prompt: Estimate what the workforce costs.
          tools: [%2$s]
        """
            .formatted(version, String.join(", ", tools));
    return deploy(jasmine, PLANNING + "/deploy", COST_JAR, documents);
  }

  /** hr-contracts' Airlock lending v2's {@code tool} to planning's workforce-cost, and its v2. */
  private static String contractsProject(String tool) {
    return airlockOf(
            "hr-contracts",
            "  lending:\n"
                + "    version: v2\n"
                + "    to:\n"
                + "      - {space: planning, airlock: workforce-cost, tools: ["
                + tool
                + "]}\n")
        + versionOf("hr-contracts")
            .replace("{name: hr-contracts-v1}", "{name: hr-contracts-v2}")
            .replace("version: v1", "version: v2");
  }

  /** The project file's version for another airlock: the same code and settings. */
  private static String versionOf(String airlock) {
    return PROJECT
        .replace("{name: hr-assistant-v1}", "{name: " + airlock + "-v1}")
        .replace("airlock: hr-assistant", "airlock: " + airlock);
  }

  /** An Airlock document for the project file, with these spec lines. */
  private static String airlockOf(String airlock, String spec) {
    return """
    apiVersion: aisolate.dev/v1
    kind: Airlock
    metadata: {name: %s}
    spec:
    %s---
    """
        .formatted(airlock, spec);
  }

  private static byte[] projectJar() {
    Map<String, byte[]> entries =
        new LinkedHashMap<>(PluginJars.compile(PluginJars.HR_TOOLS, HandlerJars.HANDBOOK));
    entries.put("aisolate/rules/hr.compensation.json", HandlerJars.rulesFile("hr.compensation"));
    return PluginJars.buildJar(entries);
  }

  private void create(String path, String body) {
    HttpResponse<String> created =
        send(
            HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)),
            rita);
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
  }

  private HttpResponse<String> deploy(String bearer, String path, byte[] jar, String documents) {
    return deploy(bearer, path, jar, documents, null);
  }

  /** jasmine's deploy into deploy-lab with the {@code language} part. */
  private HttpResponse<String> deployAs(String language, byte[] code, String documents) {
    Map<String, Object> parts = new LinkedHashMap<>();
    parts.put("jar", new Http.FilePart("project.zip", code));
    parts.put("language", language);
    parts.put("documents", documents);
    return send(Http.multipart(HttpRequest.newBuilder(uri(DEPLOY)), "POST", parts), jasmine);
  }

  private HttpResponse<String> deploy(
      String bearer, String path, byte[] jar, String documents, String variables) {
    Map<String, Object> parts = new LinkedHashMap<>();
    parts.put("jar", new Http.FilePart("project.jar", jar));
    parts.put("documents", documents);
    if (variables != null) {
      parts.put("variables", variables);
    }
    return send(Http.multipart(HttpRequest.newBuilder(uri(path)), "POST", parts), bearer);
  }

  /** jasmine's save of a form as the AIsolate UI sends it, with the page it was read at. */
  private HttpResponse<String> putIfMatch(String path, String body, String ifMatch) {
    return send(
        HttpRequest.newBuilder(uri(path))
            .header("Content-Type", "application/json")
            .header("If-Match", ifMatch)
            .PUT(HttpRequest.BodyPublishers.ofString(body)),
        jasmine);
  }

  /** v1's revision. */
  private int revision() {
    return JSON.readTree(get(jasmine, VERSION).body()).path("revision").asInt();
  }

  private List<JsonNode> list(String path) {
    HttpResponse<String> response = get(jasmine, path);
    assertThat(response.statusCode()).isEqualTo(200);
    return JSON.readTree(response.body()).valueStream().toList();
  }

  private static List<String> strings(JsonNode array) {
    return array.valueStream().map(JsonNode::asString).toList();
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
