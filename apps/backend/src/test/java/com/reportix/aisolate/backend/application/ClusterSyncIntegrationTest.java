package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.credential.CredentialRepository;
import com.reportix.aisolate.backend.domain.credential.CredentialService;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterSyncService;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import com.reportix.aisolate.plugins.testing.PluginJars;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.http.RecordedRequest;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A deploy ends in the cluster: the Space, Airlock and AirlockVersion resources, a Secret per data
 * source login owned by the resource that defines it, and no ConfigMap of code: the pods fetch it.
 * The AIsolate UI's edits follow.
 */
// The mock extension first: it injects the client Spring's context (built per class) hands out.
@EnableKubernetesMockClient(crud = true)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class)
@ContextConfiguration(initializers = BackendTestConfig.class)
// The resync is scheduled every five minutes: pushed out of reach, so only the tests call it.
@TestPropertySource(
    properties = {"aisolate.cluster.namespace=aisolate", "aisolate.cluster.resync=PT24H"})
@Import(ClusterSyncIntegrationTest.MockCluster.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@ExtendWith(OutputCaptureExtension.class)
class ClusterSyncIntegrationTest {

  static KubernetesClient client; // injected by the mock server extension
  static KubernetesMockServer server;

  @TestConfiguration
  static class MockCluster {
    @Bean
    @Primary
    KubernetesClient kubernetesClient() {
      return client;
    }
  }

  static final ResourceDefinitionContext GLOBALS = context("Global", "globals");
  static final ResourceDefinitionContext SPACES = context("Space", "spaces");
  static final ResourceDefinitionContext AIRLOCKS = context("Airlock", "airlocks");
  static final ResourceDefinitionContext AIRLOCK_VERSIONS =
      context("AirlockVersion", "airlockversions");
  static final JsonMapper JSON = JsonMapper.builder().build();
  static final String SPACE_PATH = "/v1/spaces/cluster-lab";
  static final String AIRLOCK_PATH = SPACE_PATH + "/airlocks/cluster-assistant";
  static final String GLOBAL_PATH = "/apis/aisolate.dev/v1/namespaces/aisolate/globals/aisolate";

  /** The space as the admin saves it: employees ask, jasmine develops, and its LLM granite. */
  static final String SPACE_FORM =
      """
      {"id":"cluster-lab","name":"Cluster lab",
       "developers":["jasmine@example.com"],"roles":["employee"],
       "llms":[{"id":"granite","provider":"ollama","url":"http://host.minikube.internal:11434",
                "model":"granite4.1:8b"}]%s}
      """;

  /** The project file: cluster-assistant with its data source's login from .env, and its v1. */
  static final String DOCUMENTS =
      """
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: cluster-assistant}
      spec:
        dataSources:
          - id: acme_hr
            url: jdbc:postgresql://acme-db.aisolate.svc:5432/acme_hr
            username: ${HR_USERNAME}
            password: ${HR_PASSWORD}
      ---
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: cluster-assistant-v1}
      spec:
        airlock: cluster-assistant
        version: v1
        llm: granite
        prompt: Answer from the tools.
        tools: [read_records, aggregate_records]
      """;

  static final String VARIABLES = "{\"HR_USERNAME\":\"reader\",\"HR_PASSWORD\":\"hunter2\"}";

  static final String SECRETS = "/api/v1/namespaces/aisolate/secrets";

  /** A tool server's client secret, typed once: no answer, log line or Secret name holds it. */
  static final String CLIENT_SECRET = "ts-Cl13nt-s3cret-Q7";

  /**
   * A lending of a version no airlock of these tests has: the form passes, the save's end refuses.
   */
  static final String LENDS_A_MISSING_VERSION =
      "{\"version\":\"v1\",\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
          + "\"tools\":[\"search_minutes\"]}]}";

  /** The airlock's data source block of {@link #DOCUMENTS}: without it the file brings no login. */
  static final String LOGIN =
      DOCUMENTS.substring(DOCUMENTS.indexOf("  dataSources:"), DOCUMENTS.indexOf("---"));

  @LocalServerPort int port;
  @Autowired ClusterSyncService clusterSync;
  @Autowired ScheduledTaskHolder scheduled;
  @Autowired CredentialRepository rows;
  @Autowired CredentialService credentials;
  @Autowired JdbcClient db;
  private final String jasmine = Tokens.forOperator("jasmine", "password");
  private final String rita = Tokens.forOperator("andrew", "password");

  // Airlock ids are global in the backend: this class owns cluster-lab and its names alone.
  // Per test, because the Spring context (and its port) exists only once an instance does: 201 the
  // first time, 409 after.
  @BeforeEach
  void createSpaceAndAirlock() {
    assertThat(post("/v1/spaces", SPACE_FORM.formatted("")).statusCode()).isIn(201, 409);
    assertThat(
            post(SPACE_PATH + "/airlocks", "{\"id\":\"cluster-assistant\",\"name\":\"Cluster\"}")
                .statusCode())
        .isIn(201, 409);
  }

  @Test
  @Order(1)
  void
      givenDeployWithCredentials_whenCommitted_thenResourcesAndSecretAreAppliedAndNoCodeConfigMap() {
    // Arrange: the HR tools jar the test support compiles
    byte[] jar = projectJar(Map.of());

    // Act
    HttpResponse<String> response = deploy(jar, DOCUMENTS, VARIABLES);

    // Assert: the response says applied, the mock holds what the controller renders from
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("cluster").path("applied").asBoolean()).isTrue();
    GenericKubernetesResource space = resource(SPACES, "cluster-lab");
    // The roles ask; the developers stay in the backend
    assertThat(space.<Map<String, Object>>get("spec", "access"))
        .isEqualTo(Map.of("roles", List.of("employee")));
    assertThat((List<Map<String, String>>) space.get("spec", "llms"))
        .singleElement()
        .satisfies(
            llm -> assertThat(llm).containsEntry("url", "http://host.minikube.internal:11434"));
    // Every airlock sees the install's Global, applied with the space even when it is empty
    assertThat(resource(GLOBALS, "aisolate")).isNotNull();
    GenericKubernetesResource airlock = resource(AIRLOCKS, "cluster-assistant");
    assertThat((String) airlock.get("spec", "space")).isEqualTo("cluster-lab");
    // The space's roles ask it; it lists none of its own
    assertThat((List<String>) airlock.get("spec", "access", "roles")).isEmpty();
    assertThat((List<String>) airlock.get("spec", "access", "callers")).containsExactly("*");
    assertThat((Object) airlock.get("spec", "llm")).isNull();
    GenericKubernetesResource version = resource(AIRLOCK_VERSIONS, "cluster-assistant-v1");
    assertThat((String) version.get("spec", "airlock")).isEqualTo("cluster-assistant");
    assertThat((String) version.get("spec", "version")).isEqualTo("v1");
    assertThat((String) version.get("spec", "llm")).isEqualTo("granite");
    assertThat((String) version.get("spec", "prompt")).isEqualTo("Answer from the tools.");
    assertThat((String) version.get("spec", "jar", "digest")).startsWith("sha256:");
    assertThat((List<String>) version.get("spec", "jar", "tools"))
        .containsExactly("read_records", "aggregate_records");
    String secretRef = secretRefOf(airlock);
    assertThat(secretRef).matches("cluster-lab-cluster-assistant-ds-acme-hr-[a-z0-9]{6}");
    Secret secret = client.secrets().inNamespace("aisolate").withName(secretRef).get();
    assertThat(decode(secret, "username")).isEqualTo("reader");
    assertThat(decode(secret, "password")).isEqualTo("hunter2");
    assertThat(secret.getType()).isEqualTo("Opaque");
    assertThat(secret.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> {
          assertThat(owner.getKind()).isEqualTo("Airlock");
          assertThat(owner.getName()).isEqualTo("cluster-assistant");
          assertThat(owner.getUid()).isEqualTo(airlock.getMetadata().getUid());
        });
    JsonNode dataSource =
        JSON.readTree(get(AIRLOCK_PATH).body()).path("form").path("data_sources").path(0);
    assertThat(dataSource.path("secret_ref").asString()).isEqualTo(secretRef);
    assertThat(dataSource.has("password") || dataSource.has("username")).isFalse();
    assertThat(client.configMaps().inNamespace("aisolate").list().getItems()).isEmpty();
  }

  @Test
  @Order(2)
  void givenDeployedAirlock_whenEditedWithoutPassword_thenItFollowsAndKeepsSecretJarAndWhatRuns() {
    // Arrange: an AIsolate UI edit, not a deploy
    String secretRef = secretRefOf(resource(AIRLOCKS, "cluster-assistant"));

    // Act
    HttpResponse<String> response = put(AIRLOCK_PATH, form("In one sentence.", ""));

    // Assert: the UI tells "saved" from "saved, not applied" by this header
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(response.headers().firstValue("AIsolate-Cluster")).contains("applied");
    GenericKubernetesResource airlock = resource(AIRLOCKS, "cluster-assistant");
    assertThat((String) airlock.get("spec", "description")).isEqualTo("In one sentence.");
    assertThat(secretRefOf(airlock)).isEqualTo(secretRef);
    GenericKubernetesResource version = resource(AIRLOCK_VERSIONS, "cluster-assistant-v1");
    assertThat((String) version.get("spec", "prompt")).isEqualTo("Answer from the tools.");
    assertThat((String) version.get("spec", "jar", "digest")).startsWith("sha256:");
  }

  @Test
  @Order(3)
  void givenNewPassword_whenEdited_thenANewSecretAndTheOldOneDeleted() {
    // Arrange
    String old = secretRefOf(resource(AIRLOCKS, "cluster-assistant"));

    // Act
    HttpResponse<String> response = put(AIRLOCK_PATH, form("Again.", "n3w-pass"));

    // Assert
    assertThat(response.body().contains("n3w-pass")).as("the new password in the answer").isFalse();
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    String renewed = secretRefOf(resource(AIRLOCKS, "cluster-assistant"));
    assertThat(renewed).isNotEqualTo(old);
    assertThat(decode(client.secrets().inNamespace("aisolate").withName(renewed).get(), "password"))
        .isEqualTo("n3w-pass");
    assertThat(client.secrets().inNamespace("aisolate").withName(old).get()).isNull();
  }

  @Test
  @Order(4)
  void givenNewAirlockNamingAnothersSecret_whenCreated_thenRefusedUntilItBringsItsOwnLogin() {
    // Arrange: an airlock made from cluster-assistant's page, its data source as that one keeps
    // it, then with a login of its own
    String source = secretRefOf(resource(AIRLOCKS, "cluster-assistant"));
    String reused =
        """
        {"id":"cluster-other","name":"Other",
         "data_sources":[{"id":"acme_hr",
                          "url":"jdbc:postgresql://acme-db.aisolate.svc:5432/acme_hr",
                          "secret_ref":"%s"}]}
        """
            .formatted(source);
    String ownLogin =
        reused.replace(
            "\"secret_ref\":\"" + source + "\"",
            "\"username\":\"reader\",\"password\":\"other-pass\"");

    // Act
    HttpResponse<String> refused = post(SPACE_PATH + "/airlocks", reused);
    HttpResponse<String> created = post(SPACE_PATH + "/airlocks", ownLogin);

    // Assert: an airlock keeps only the Secrets made for it
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(refused.body()).path("errors").get(0).asString())
        .isEqualTo("data_sources[0].secret_ref: not a Secret of this airlock");
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    String own = secretRefOf(resource(AIRLOCKS, "cluster-other"));
    assertThat(own).matches("cluster-lab-cluster-other-ds-acme-hr-[a-z0-9]{6}");
    assertThat(decode(client.secrets().inNamespace("aisolate").withName(own).get(), "password"))
        .isEqualTo("other-pass");
    assertThat(client.secrets().inNamespace("aisolate").withName(source).get()).isNotNull();
  }

  @Test
  @Order(5)
  void givenSpaceDataSourceWithPassword_whenSaved_thenSecretOwnedByTheSpaceResource() {
    // Arrange: every airlock of the space reads it
    String withDataSource =
        SPACE_FORM.formatted(
            ",\"data_sources\":[{\"id\":\"hr-documents\","
                + "\"url\":\"jdbc:postgresql://acme-db.aisolate.svc:5432/acme_hr\","
                + "\"username\":\"preparator\",\"password\":\"d0cs\"}]");

    // Act
    HttpResponse<String> response = put(SPACE_PATH, withDataSource);

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body().contains("d0cs")).as("the password in the answer").isFalse();
    String secretRef =
        JSON.readTree(response.body()).path("data_sources").path(0).path("secret_ref").asString();
    assertThat(secretRef).matches("cluster-lab-ds-hr-documents-[a-z0-9]{6}");
    GenericKubernetesResource space = resource(SPACES, "cluster-lab");
    assertThat(secretRefOf(space)).isEqualTo(secretRef);
    Secret secret = client.secrets().inNamespace("aisolate").withName(secretRef).get();
    assertThat(decode(secret, "password")).isEqualTo("d0cs");
    assertThat(secret.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> {
          assertThat(owner.getKind()).isEqualTo("Space");
          assertThat(owner.getName()).isEqualTo("cluster-lab");
          assertThat(owner.getUid()).isEqualTo(space.getMetadata().getUid());
        });
  }

  /** The space with its data source's typed password: the Secret name the save gave it. */
  private String saveSpacePassword(String password) {
    HttpResponse<String> saved =
        put(
            SPACE_PATH,
            SPACE_FORM.formatted(
                ",\"data_sources\":[{\"id\":\"hr-documents\","
                    + "\"url\":\"jdbc:postgresql://acme-db.aisolate.svc:5432/acme_hr\","
                    + "\"username\":\"preparator\",\"password\":\""
                    + password
                    + "\"}]"));
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    return JSON.readTree(saved.body()).path("data_sources").path(0).path("secret_ref").asString();
  }

  @Test
  @Order(6)
  void givenATypedPassword_whenSaved_thenARowHoldsCiphertextNotThePassword() {
    // Arrange
    String password = "s3al-me-pls";

    // Act
    String ref = saveSpacePassword(password);

    // Assert
    CredentialRepository.Row row = rows.find(ref).orElseThrow();
    assertThat(new String(row.ciphertext(), StandardCharsets.ISO_8859_1).contains(password))
        .as("the password in the sealed row")
        .isFalse();
    assertThat(row.keyId()).matches("[0-9a-f]{8}");
    assertThat(row.nonce()).hasSize(12);
    assertThat(row.ownerKind()).isEqualTo("space");
    assertThat(row.owner()).isEqualTo("cluster-lab");
    assertThat(row.itemId()).isEqualTo("hr-documents");
    assertThat(rows.events(ref))
        .singleElement()
        .satisfies(event -> {
          assertThat(event.action()).isEqualTo("stored");
          assertThat(event.actor()).isEqualTo("andrew@example.com");
        });
  }

  @Test
  @Order(7)
  void givenAReplacedPassword_whenSaved_thenTheOldRowGoesWithADeletedEvent() {
    // Arrange
    String old = saveSpacePassword("0ld-pass");

    // Act
    String replacement = saveSpacePassword("n3w-pass");

    // Assert
    assertThat(replacement).isNotEqualTo(old);
    assertThat(rows.find(old)).isEmpty();
    assertThat(rows.events(old).getLast().action()).isEqualTo("deleted");
    assertThat(rows.find(replacement)).isPresent();
  }

  @Test
  @Order(8)
  void givenAGlobalLlmWithAKey_whenDeleted_thenItsRowGoes() {
    // Arrange
    HttpResponse<String> created =
        admin(
            "POST",
            "/v1/llms",
            "{\"id\":\"sealed-gpt\",\"provider\":\"openai\","
                + "\"url\":\"https://api.openai.example/v1\",\"model\":\"gpt-4o-mini\","
                + "\"api_key\":\"sk-s3aled\"}",
            null);
    String ref = JSON.readTree(created.body()).path("secret_ref").asString();
    assertThat(rows.find(ref)).isPresent();

    // Act
    HttpResponse<String> deleted = admin("DELETE", "/v1/llms/sealed-gpt", "", null);

    // Assert
    assertThat(deleted.statusCode()).isEqualTo(204);
    assertThat(rows.find(ref)).isEmpty();
    assertThat(rows.events(ref).getLast().action()).isEqualTo("deleted");
  }

  // Neither test creates a Secret beyond the space save: they run before the late ones that make
  // the mock refuse it.
  @Test
  @Order(9)
  void givenAPasswordGrantToken_whenRevealed_then403NoAuthTimeAndTheRefusalIsRecorded() {
    // Arrange: Keycloak's password grant starts no browser login, so its token has no auth_time;
    // the 200 path (fresh login, no-store, value) is CredentialRevealIntegrationTest's
    String payload =
        new String(Base64.getUrlDecoder().decode(rita.split("\\.")[1]), StandardCharsets.UTF_8);
    assertThat(JSON.readTree(payload).has("auth_time")).as("auth_time in the token").isFalse();
    String ref = saveSpacePassword("r3veal-me");

    // Act
    HttpResponse<String> response = admin("POST", "/v1/credentials/" + ref + "/reveal", "", null);

    // Assert
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(JSON.readTree(response.body()).path("reason").asString()).isEqualTo("no_auth_time");
    assertThat(response.body().contains("r3veal-me")).as("the password in the answer").isFalse();
    assertThat(rows.events(ref).getLast().action()).isEqualTo("reveal_refused");
  }

  // A connector's page shows its state: the single answer of a connector carries what the
  // controller wrote on its AirlockVersion. A list never asks the cluster, and no other version's
  // state is shown, whatever its resource holds.
  @Test
  @Order(10)
  void givenAConnectorTheControllerHeldBack_whenRead_thenItsAnswerAloneCarriesThatState() {
    // Arrange: cluster-state defines archive, with a connector and a chat version; the controller
    // held the connector back for its tool server's host, and runs the chat version
    String id = "cluster-state";
    saveArchive(id, CLIENT_SECRET);
    HttpResponse<String> connector =
        post(
            airlockPath(id) + "/versions",
            "{\"version\":\"v1\",\"connector\":{\"tool_server\":\"archive\"},"
                + "\"tools\":[\"search_minutes\"]}");
    assertThat(connector.statusCode()).as(connector.body()).isEqualTo(201);
    HttpResponse<String> chat =
        post(
            airlockPath(id) + "/versions",
            "{\"version\":\"chat\",\"llm\":\"granite\",\"tools\":[]}");
    assertThat(chat.statusCode()).as(chat.body()).isEqualTo(201);
    String problem =
        "AirlockVersion cluster-state-v1: toolServers[archive].url: the host"
            + " archive.internal.example is not allowed: the admin maps it in"
            + " platform.egress.hosts or proxies it in platform.egress.proxy.domains";
    reported(id + "-v1", Map.of("phase", "Invalid", "problems", List.of(problem)));
    reported(id + "-chat", Map.of("phase", "Ready", "problems", List.of()));

    // Act
    HttpResponse<String> readConnector = get(airlockPath(id) + "/versions/v1");
    HttpResponse<String> readChat = get(airlockPath(id) + "/versions/chat");
    HttpResponse<String> listed = get(airlockPath(id) + "/versions");

    // Assert
    assertThat(JSON.readTree(readConnector.body()).path("cluster_status"))
        .isEqualTo(
            JSON.createObjectNode()
                .put("phase", "Invalid")
                .set("problems", JSON.createArrayNode().add(problem)));
    assertThat(JSON.readTree(readChat.body()).get("cluster_status").isNull()).isTrue();
    assertThat(JSON.readTree(listed.body()).valueStream().toList())
        .hasSize(2)
        .allSatisfy(version -> assertThat(version.get("cluster_status").isNull()).isTrue());
  }

  // The cluster holds no version before the sync of its create, which comes after its answer is
  // made: that answer has no state to read, and asks the cluster nothing of it.
  @Test
  @Order(10)
  void givenAConnectorCreated_whenAnswered_thenNoStateAndTheClusterNotAskedForIt()
      throws InterruptedException {
    // Arrange
    String id = "cluster-created";
    saveArchive(id, CLIENT_SECRET);
    requestLines();

    // Act
    HttpResponse<String> created =
        post(
            airlockPath(id) + "/versions",
            "{\"version\":\"v1\",\"connector\":{\"tool_server\":\"archive\"},"
                + "\"tools\":[\"search_minutes\"]}");

    // Assert: the sync after it created its resource, and nothing read it
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    assertThat(JSON.readTree(created.body()).get("cluster_status").isNull()).isTrue();
    String versions = "/apis/aisolate.dev/v1/namespaces/aisolate/airlockversions";
    assertThat(requestLines())
        .contains("POST " + versions)
        .doesNotContain("GET " + versions + "/" + id + "-v1");
  }

  // An update's answer reads no state either: the sync that applies the save comes after the
  // answer is made, so the cluster still holds the spec before it, and the state of that spec. The
  // version's GET alone reads it, once the controller has reported on the saved spec
  @Test
  @Order(10)
  void givenAConnectorTheControllerReportedOn_whenUpdated_thenTheAnswerCarriesNoState() {
    // Arrange: cluster-updated's connector v1, which the controller runs and reported Ready on
    String id = "cluster-updated";
    saveArchive(id, CLIENT_SECRET);
    String connector =
        "{\"version\":\"v1\",\"connector\":{\"tool_server\":\"archive\"},\"tools\":%s}";
    HttpResponse<String> created =
        post(airlockPath(id) + "/versions", connector.formatted("[\"search_minutes\"]"));
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    reported(id + "-v1", Map.of("phase", "Ready", "problems", List.of()));
    assertThat(JSON.readTree(get(airlockPath(id) + "/versions/v1").body()).path("cluster_status"))
        .as("the state the GET reads")
        .isEqualTo(
            JSON.createObjectNode().put("phase", "Ready").set("problems", JSON.createArrayNode()));

    // Act
    HttpResponse<String> updated =
        put(
            airlockPath(id) + "/versions/v1",
            connector.formatted("[\"search_minutes\",\"read_minute\"]"));

    // Assert
    assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
    JsonNode answer = JSON.readTree(updated.body());
    assertThat(answer.has("cluster_status")).isTrue();
    assertThat(answer.get("cluster_status").isNull()).isTrue();
  }

  @Test
  @Order(10)
  void givenGatewayCreatedThroughTheApi_whenApplied_thenItsDocumentHoldsItsBlockAlone() {
    // Arrange: a space of its own, so the other tests' saves of cluster-lab's models stay theirs
    String space =
        SPACE_FORM
            .formatted("")
            .replace("\"id\":\"cluster-lab\"", "\"id\":\"gateway-lab\"")
            .replace("\"name\":\"Cluster lab\"", "\"name\":\"Gateway lab\"");
    assertThat(admin("POST", "/v1/spaces", space, null).statusCode()).isIn(201, 409);
    assertThat(
            post(
                    "/v1/spaces/gateway-lab/airlocks",
                    "{\"id\":\"gateway-models\",\"name\":\"Models\"}")
                .statusCode())
        .isIn(201, 409);

    // Act
    HttpResponse<String> response =
        post(
            "/v1/spaces/gateway-lab/airlocks/gateway-models/versions",
            "{\"version\":\"v1\",\"gateway\":{\"models\":[\"granite\"],"
                + "\"on_behalf_of\":[\"reporting\"]}}");

    // Assert: what the controller renders a gateway from; nothing of a chat version beside it
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    assertThat(response.headers().firstValue("AIsolate-Cluster")).contains("applied");
    GenericKubernetesResource version = resource(AIRLOCK_VERSIONS, "gateway-models-v1");
    assertThat(version.<Map<String, Object>>get("spec", "gateway"))
        .isEqualTo(Map.of("models", List.of("granite"), "onBehalfOf", List.of("reporting")));
    Map<String, Object> spec = version.get("spec");
    assertThat(spec).doesNotContainKeys("llm", "prompt", "preLLM", "postLLM", "jar", "draft");
    assertThat((List<String>) version.get("spec", "tools")).isEmpty();
  }

  @Test
  @Order(10)
  void givenToolCallersSavedInTheUi_whenApplied_thenTheAirlockNamesThemAndASaveWithoutNoneAtAll() {
    // Arrange: the form opens the tools to one agent, then a save leaves the list out
    String opened =
        form("Again.", "")
            .replace("\"callers\":[\"*\"],", "\"callers\":[\"*\"],\"tool_callers\":[\"agents\"],");

    // Act
    HttpResponse<String> saved = put(AIRLOCK_PATH, opened);
    List<String> named =
        resource(AIRLOCKS, "cluster-assistant").get("spec", "access", "toolCallers");
    HttpResponse<String> closed = put(AIRLOCK_PATH, form("Again.", ""));
    Map<String, Object> access = resource(AIRLOCKS, "cluster-assistant").get("spec", "access");

    // Assert: none leaves no key, so an airlock without tool callers renders as it did before them
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(named).containsExactly("agents");
    assertThat(closed.statusCode()).as(closed.body()).isEqualTo(200);
    assertThat(access).containsOnlyKeys("roles", "callers");
  }

  @Test
  @Order(10)
  void givenALendingThatHolds_whenSaved_thenItIsAnsweredByGetAndWrittenToTheCluster() {
    // Arrange: the deployed v1 lists read_records; the form lends it, then a save leaves it out
    String lending =
        "{\"version\":\"v1\",\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
            + "\"tools\":[\"read_records\"]}]}";
    String lends =
        form("Again.", "")
            .replace("\"callers\":[\"*\"],", "\"callers\":[\"*\"],\"lending\":" + lending + ",");

    // Act
    HttpResponse<String> saved = put(AIRLOCK_PATH, lends);
    JsonNode read = JSON.readTree(get(AIRLOCK_PATH).body());
    Map<String, Object> written = resource(AIRLOCKS, "cluster-assistant").get("spec", "lending");
    HttpResponse<String> withdrawn = put(AIRLOCK_PATH, form("Again.", ""));
    Map<String, Object> spec = resource(AIRLOCKS, "cluster-assistant").get("spec");

    // Assert: the controller reads the block the backend answers; none leaves no key
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(saved.headers().firstValue("AIsolate-Cluster")).contains("applied");
    assertThat(read.path("lending")).isEqualTo(JSON.readTree(lending));
    assertThat(read.path("form").path("lending")).isEqualTo(JSON.readTree(lending));
    assertThat(written)
        .isEqualTo(
            Map.of(
                "version",
                "v1",
                "to",
                List.of(
                    Map.of(
                        "space",
                        "planning",
                        "airlock",
                        "workforce-cost",
                        "tools",
                        List.of("read_records")))));
    assertThat(withdrawn.statusCode()).as(withdrawn.body()).isEqualTo(200);
    assertThat(spec).doesNotContainKey("lending");
  }

  @Test
  @Order(10)
  void givenALendingThatDoesNotHold_whenSavedInTheUi_thenRefusedAndTheClusterAirlockUntouched()
      throws InterruptedException {
    // Arrange: the deployed v1 lists read_records and aggregate_records; the form lends another
    String lending =
        "{\"version\":\"v1\",\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
            + "\"tools\":[\"read_payroll\"]}]}";
    String lends =
        form("Never saved.", "")
            .replace("\"callers\":[\"*\"],", "\"callers\":[\"*\"],\"lending\":" + lending + ",");
    GenericKubernetesResource before = resource(AIRLOCKS, "cluster-assistant");
    recordedRequests();

    // Act
    HttpResponse<String> refused = put(AIRLOCK_PATH, lends);
    List<String> requests = requestLines();

    // Assert: refused before the save wrote anything to the cluster
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
    assertThat(JSON.readTree(refused.body()).path("errors").valueStream().map(JsonNode::asString))
        .containsExactly("lending.to[0].tools read_payroll is not a tool of version v1");
    assertThat(requests)
        .noneMatch(line ->
            !line.startsWith("GET ")
                && line.contains("/apis/aisolate.dev/v1/namespaces/aisolate/airlocks"));
    assertThat(resource(AIRLOCKS, "cluster-assistant")).isEqualTo(before);
  }

  @Test
  @Order(10)
  void
      givenATypedClientSecret_whenTheAirlockIsSaved_thenASecretTheAirlockOwnsHoldsItAndTheRowIsSealed() {
    // Arrange: the airlock without tool servers; its developer types archive's secret once
    String id = "cluster-archive";
    createAirlock(id);

    // Act
    HttpResponse<String> saved =
        put(airlockPath(id), archiveForm(id, Map.of("client_secret", CLIENT_SECRET)));

    // Assert: the answer names the Secret and holds nothing of the secret
    assertThat(saved.statusCode()).isEqualTo(200);
    JsonNode answer = JSON.readTree(saved.body());
    String ref = answer.path("tool_servers").path(0).path("secret_ref").asString();
    assertThat(ref).matches("cluster-lab-" + id + "-ts-archive-[a-z0-9]{6}");
    assertThat(answer.path("form").path("tool_servers").path(0).path("secret_ref").asString())
        .isEqualTo(ref);
    assertThat(holdsTheSecret(saved.body(), CLIENT_SECRET))
        .as("the secret in the answer")
        .isFalse();
    assertThat(saved.body().contains("client_secret"))
        .as("the answer names client_secret")
        .isFalse();
    // Nor does the stored definition: the secret leaves the form for its Secret alone
    String definition =
        db.sql("SELECT definition::text FROM airlocks WHERE id = ?")
            .param(id)
            .query(String.class)
            .single();
    assertThat(definition.contains("client_secret"))
        .as("the stored definition names client_secret")
        .isFalse();
    assertThat(holdsTheSecret(definition, CLIENT_SECRET))
        .as("the secret in the stored definition")
        .isFalse();
    // The Secret the Airlock resource owns holds it under the key the pods read
    GenericKubernetesResource airlock = resource(AIRLOCKS, id);
    assertThat(toolServerRefOf(airlock)).isEqualTo(ref);
    Secret secret = client.secrets().inNamespace("aisolate").withName(ref).get();
    assertThat(secret.getData().keySet()).containsExactly("clientSecret");
    assertThat(secret.getData().get("clientSecret").equals(encode(CLIENT_SECRET)))
        .as("the Secret holds the secret as typed")
        .isTrue();
    assertThat(secret.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> {
          assertThat(owner.getKind()).isEqualTo("Airlock");
          assertThat(owner.getName()).isEqualTo(id);
          assertThat(owner.getUid()).isEqualTo(airlock.getMetadata().getUid());
        });
    // One row holds it sealed, and its store is on the record of credentials
    assertThat(credentialsOf(id)).containsExactly(ref);
    CredentialRepository.Row row = rows.find(ref).orElseThrow();
    assertThat(row.kind()).isEqualTo("ts");
    assertThat(row.ownerKind()).isEqualTo("airlock");
    assertThat(row.owner()).isEqualTo("cluster-lab/" + id);
    assertThat(row.itemId()).isEqualTo("archive");
    assertThat(new String(row.ciphertext(), StandardCharsets.ISO_8859_1).contains(CLIENT_SECRET))
        .as("the secret in the ciphertext")
        .isFalse();
    assertThat(rows.events(ref))
        .singleElement()
        .satisfies(event -> {
          assertThat(event.action()).isEqualTo("stored");
          assertThat(event.actor()).isEqualTo("jasmine@example.com");
        });
  }

  @Test
  @Order(10)
  void givenTheRowsAsRead_whenTheAirlockIsSavedAgain_thenTheSecretStaysAndNoEventIsWritten()
      throws InterruptedException {
    // Arrange: the form as the AIsolate UI read it, saved from another tab with a new description
    String id = "cluster-archive-read";
    String ref = saveArchive(id, CLIENT_SECRET);
    ObjectNode read = (ObjectNode) JSON.readTree(get(airlockPath(id)).body()).path("form");
    read.put("description", "Saved from the Overview.");
    recordedRequests();

    // Act
    HttpResponse<String> saved = put(airlockPath(id), JSON.writeValueAsString(read));
    List<String> requests = requestLines();

    // Assert: the tool server stays with its Secret; nothing is made, replaced or recorded
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(JSON.readTree(saved.body()).path("description").asString())
        .isEqualTo("Saved from the Overview.");
    assertThat(toolServerOf(saved).path("secret_ref").asString()).isEqualTo(ref);
    assertThat(requests)
        .noneMatch(
            line -> line.startsWith("POST " + SECRETS) || line.startsWith("DELETE " + SECRETS));
    assertThat(client.secrets().inNamespace("aisolate").withName(ref).get()).isNotNull();
    assertThat(credentialsOf(id)).containsExactly(ref);
    assertThat(rows.events(ref))
        .extracting(CredentialRepository.Event::action)
        .containsExactly("stored");
  }

  @ParameterizedTest(name = "a new {0}")
  @Order(10)
  @CsvSource({"url, https://records.internal.example/mcp", "audience, records-api"})
  void givenANewUrlOrAudience_whenSavedWithoutTheSecret_thenItIsKept(String field, String value) {
    // Arrange: the secret goes to the identity provider alone, never to the tool server
    String id = "cluster-archive-moved";
    String ref = saveArchive(id, CLIENT_SECRET);

    // Act
    HttpResponse<String> saved = put(airlockPath(id), archiveForm(id, Map.of(field, value)));

    // Assert
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(toolServerOf(saved).path("secret_ref").asString()).isEqualTo(ref);
    assertThat(toolServerOf(saved).path(field).asString()).isEqualTo(value);
    List<Map<String, Object>> written = resource(AIRLOCKS, id).get("spec", "toolServers");
    assertThat(written.getFirst()).containsEntry(field, value).containsEntry("secretRef", ref);
    assertThat(client.secrets().inNamespace("aisolate").withName(ref).get()).isNotNull();
    assertThat(rows.events(ref))
        .extracting(CredentialRepository.Event::action)
        .containsExactly("stored");
  }

  @Test
  @Order(10)
  void givenANewClientId_whenSavedWithoutTheSecret_thenRequiredAgain() {
    // Arrange: the secret is the secret of the client client_id names, AIsolate's own here
    String id = "cluster-archive-client";
    String ref = saveArchive(id, CLIENT_SECRET);

    // Act
    HttpResponse<String> refused =
        put(airlockPath(id), archiveForm(id, Map.of("client_id", "records-exchange")));

    // Assert
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(errorsOf(refused))
        .containsExactly("tool_servers[0].client_secret: required again with a new client_id");
    assertThat(toolServerOf(get(airlockPath(id))).path("secret_ref").asString()).isEqualTo(ref);
  }

  static Stream<Arguments> givenANewIdForAKeptSecret_whenSaved_thenItsSecretIsRequired() {
    return Stream.of(
        arguments(
            named("the row as the AIsolate UI adds it", false),
            "tool_servers[0].client_secret: required"),
        arguments(
            named("the old row's Secret name under the new id", true),
            "tool_servers[0].secret_ref: not a Secret of this airlock"));
  }

  @ParameterizedTest(name = "{0}")
  @Order(10)
  @MethodSource
  void givenANewIdForAKeptSecret_whenSaved_thenItsSecretIsRequired(
      boolean namesTheOldSecret, String expected) {
    // Arrange: archive's address under another id is a removal and an addition, so the new id's
    // secret is asked for
    String id = "cluster-archive-renamed";
    String ref = saveArchive(id, CLIENT_SECRET);
    Map<String, String> renamed = new LinkedHashMap<>(Map.of("id", "records"));
    if (namesTheOldSecret) {
      renamed.put("secret_ref", ref);
    }

    // Act
    HttpResponse<String> refused = put(airlockPath(id), archiveForm(id, renamed));

    // Assert
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(errorsOf(refused)).containsExactly(expected);
    assertThat(toolServerOf(get(airlockPath(id))).path("id").asString()).isEqualTo("archive");
  }

  @Test
  @Order(10)
  void givenAReplacedSecret_whenSaved_thenTheOldSecretAndRowGoWithADeletedEvent() {
    // Arrange
    String id = "cluster-archive-replaced";
    String old = saveArchive(id, CLIENT_SECRET);

    // Act
    String renewed = saveArchive(id, "ts-r3placed-Q8");

    // Assert
    assertThat(renewed).isNotEqualTo(old).matches("cluster-lab-" + id + "-ts-archive-[a-z0-9]{6}");
    assertThat(client.secrets().inNamespace("aisolate").withName(old).get()).isNull();
    assertThat(rows.find(old)).isEmpty();
    assertThat(rows.events(old))
        .extracting(CredentialRepository.Event::action)
        .containsExactly("stored", "deleted");
    Secret secret = client.secrets().inNamespace("aisolate").withName(renewed).get();
    assertThat(secret.getData().get("clientSecret").equals(encode("ts-r3placed-Q8")))
        .as("the new Secret holds the new secret")
        .isTrue();
    assertThat(credentialsOf(id)).containsExactly(renewed);
    // The resource names the renewed Secret: the change that restarts the connector
    assertThat(toolServerRefOf(resource(AIRLOCKS, id))).isEqualTo(renewed);
  }

  static Stream<Arguments>
      givenATypedSecretAndASaveRefusedLate_whenSaved_thenNoSecretNoRowNoEvent() {
    return Stream.of(
        arguments(named("a create", "POST"), "cluster-late-new"),
        arguments(named("an update", "PUT"), "cluster-late"));
  }

  @ParameterizedTest(name = "{0}")
  @Order(10)
  @MethodSource
  void givenATypedSecretAndASaveRefusedLate_whenSaved_thenNoSecretNoRowNoEvent(
      String method, String id) throws InterruptedException {
    // Arrange: the form passes; its lending names a version the airlock lacks, which the save's
    // last check refuses after the row is written
    if (method.equals("PUT")) {
      createAirlock(id);
    }
    ObjectNode form =
        (ObjectNode) JSON.readTree(archiveForm(id, Map.of("client_secret", CLIENT_SECRET)));
    form.set("lending", JSON.readTree(LENDS_A_MISSING_VERSION));
    String path = method.equals("PUT") ? airlockPath(id) : SPACE_PATH + "/airlocks";
    recordedRequests();

    // Act
    HttpResponse<String> refused = send(path, method, JSON.writeValueAsString(form));
    List<String> requests = requestLines();

    // Assert: no Secret, no sealed row and no stored event outlive the refusal
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(errorsOf(refused))
        .containsExactly("lending.version v1 is no version of this airlock");
    assertThat(holdsTheSecret(refused.body(), CLIENT_SECRET))
        .as("the secret in the answer")
        .isFalse();
    assertThat(requests).noneMatch(line -> line.startsWith("POST " + SECRETS));
    assertThat(client.secrets().inNamespace("aisolate").list().getItems())
        .extracting(secret -> secret.getMetadata().getName())
        .noneMatch(name -> name.startsWith("cluster-lab-" + id + "-ts-"));
    assertThat(credentialsOf(id)).isEmpty();
    assertThat(credentialEventsOf(id)).isZero();
  }

  @Test
  @Order(10)
  void givenAnotherOwnersSecretName_whenSent_thenRefused() {
    // Arrange: archive's Secret of one airlock, named in another airlock's new form
    String source = saveArchive("cluster-archive-source", CLIENT_SECRET);
    String id = "cluster-archive-other";

    // Act
    HttpResponse<String> refused =
        post(SPACE_PATH + "/airlocks", archiveForm(id, Map.of("secret_ref", source)));

    // Assert: an airlock keeps only the Secrets made for it
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(errorsOf(refused))
        .containsExactly("tool_servers[0].secret_ref: not a Secret of this airlock");
    assertThat(get(airlockPath(id)).statusCode()).isEqualTo(404);
    assertThat(client.secrets().inNamespace("aisolate").withName(source).get()).isNotNull();
  }

  @Test
  @Order(11)
  void givenJarAboveTheFormerConfigMapCeiling_whenDeployed_thenStoredAndApplied() {
    // Arrange: the same jar with a 1.2 MB random resource (zeros would deflate away), past 1 MiB
    byte[] padding = new byte[1_200_000];
    new java.util.Random(7).nextBytes(padding);
    byte[] jar = projectJar(Map.of("padding.bin", padding));

    // Act
    HttpResponse<String> response = deploy(jar, DOCUMENTS, VARIABLES);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("cluster").path("applied").asBoolean()).isTrue();
    assertThat(
            (String)
                resource(AIRLOCK_VERSIONS, "cluster-assistant-v1").get("spec", "jar", "digest"))
        .isEqualTo(JSON.readTree(response.body()).path("jar").path("digest").asString());
    assertThat(client.configMaps().inNamespace("aisolate").list().getItems()).isEmpty();
  }

  @Test
  @Order(12)
  void givenResourcesGoneFromTheCluster_whenTheScheduledResyncRuns_thenTheyAreBack() {
    // Arrange: an apply that failed, or an API server that lost them
    client
        .genericKubernetesResources(AIRLOCK_VERSIONS)
        .inNamespace("aisolate")
        .withName("cluster-assistant-v1")
        .delete();
    client
        .genericKubernetesResources(AIRLOCKS)
        .inNamespace("aisolate")
        .withName("cluster-assistant")
        .delete();
    client
        .genericKubernetesResources(SPACES)
        .inNamespace("aisolate")
        .withName("cluster-lab")
        .delete();

    // Act
    clusterSync.resyncAll();

    // Assert: healed, and the healing is scheduled, not only callable
    assertThat((List<String>) resource(SPACES, "cluster-lab").get("spec", "access", "roles"))
        .containsExactly("employee");
    assertThat((String) resource(AIRLOCKS, "cluster-assistant").get("spec", "space"))
        .isEqualTo("cluster-lab");
    assertThat(
            (String)
                resource(AIRLOCK_VERSIONS, "cluster-assistant-v1").get("spec", "jar", "digest"))
        .startsWith("sha256:");
    assertThat(scheduled.getScheduledTasks())
        .anySatisfy(task ->
            assertThat(task.getTask().toString())
                .isEqualTo(ClusterSyncService.class.getName() + ".resyncAll"));
  }

  @Test
  @Order(13)
  void givenGlobalDataSourceWithALogin_whenSavedEditedAndDeleted_thenTheGlobalOwnsItsSecret() {
    // Arrange: ledger is the install's; acme_hr too, read by an airlock that defines none
    String ledger =
        """
        {"id":"ledger","url":"jdbc:postgresql://audit-db.aisolate.svc:5432/ledger",
         "username":"auditor","password":"l3dger"}
        """;
    String acme =
        """
        {"id":"acme_hr","url":"jdbc:postgresql://acme-db.aisolate.svc:5432/acme_hr",
         "username":"reader","password":"hunter2"}
        """;
    String withoutLogin = DOCUMENTS.replace(LOGIN, "").replace("cluster-assistant", "cluster-nine");

    // Act
    HttpResponse<String> created = admin("POST", "/v1/data-sources", ledger, null);
    String readAt = JSON.readTree(created.body()).path("updated_at").asString();
    String secretRef = JSON.readTree(created.body()).path("secret_ref").asString();
    Secret secret = client.secrets().inNamespace("aisolate").withName(secretRef).get();
    GenericKubernetesResource aisolate = resource(GLOBALS, "aisolate");
    // The form sends back a Secret name it read, or any other: the stored one stays
    HttpResponse<String> edited =
        admin(
            "PUT",
            "/v1/data-sources/ledger",
            "{\"url\":\"jdbc:postgresql://audit-db.aisolate.svc:5432/ledger\","
                + "\"secret_ref\":\"someone-elses\"}",
            "\"" + readAt + "\"");
    HttpResponse<String> global = admin("POST", "/v1/data-sources", acme, null);
    HttpResponse<String> deployed = deploy(projectJar(Map.of()), withoutLogin, null);
    HttpResponse<String> refused = admin("DELETE", "/v1/data-sources/acme_hr", "", null);
    HttpResponse<String> deleted = admin("DELETE", "/v1/data-sources/ledger", "", null);
    // Its own acme_hr first: then the global one may go, as the other tests expect
    deploy(projectJar(Map.of()), DOCUMENTS.replace("cluster-assistant", "cluster-nine"), VARIABLES);
    HttpResponse<String> freed = admin("DELETE", "/v1/data-sources/acme_hr", "", null);

    // Assert
    assertThat(created.body().contains("l3dger")).as("the password in the answer").isFalse();
    assertThat(created.body().contains("auditor")).as("the username in the answer").isFalse();
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    assertThat(created.headers().firstValue("AIsolate-Cluster")).contains("applied");
    assertThat(secretRef).matches("aisolate-ds-ledger-[a-z0-9]{6}");
    assertThat(decode(secret, "password")).isEqualTo("l3dger");
    assertThat(secret.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> {
          assertThat(owner.getKind()).isEqualTo("Global");
          assertThat(owner.getName()).isEqualTo("aisolate");
          assertThat(owner.getUid()).isEqualTo(aisolate.getMetadata().getUid());
        });
    assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
    assertThat(JSON.readTree(edited.body()).path("secret_ref").asString()).isEqualTo(secretRef);
    assertThat(global.statusCode()).as(global.body()).isEqualTo(201);
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(refused.body()).path("errors").get(0).asString())
        .startsWith(
            "id: cluster-lab/cluster-nine/v1 would have no data source acme_hr, which its plugin")
        .endsWith(" reads; define it on its space first");
    assertThat(deleted.statusCode()).isEqualTo(204);
    assertThat(client.secrets().inNamespace("aisolate").withName(secretRef).get()).isNull();
    assertThat(freed.statusCode()).as(freed.body()).isEqualTo(204);
    assertThat((List<?>) resource(GLOBALS, "aisolate").get("spec", "dataSources")).isEmpty();
  }

  @Test
  @Order(14)
  void givenFileWithALogin_whenDeployedTwice_thenItsSecretIsTheAirlocksAndItsResourceFollows() {
    // Arrange: a new airlock, its data source's login from the variables, deployed then again
    String documents =
        DOCUMENTS
            .replace("cluster-assistant", "cluster-block")
            .replace("spec:\n  dataSources:", "spec:\n  description: First.\n  dataSources:");
    byte[] jar = projectJar(Map.of());

    // Act
    HttpResponse<String> created = deploy(jar, documents, VARIABLES);
    HttpResponse<String> updated = deploy(jar, documents.replace("First.", "Second."), VARIABLES);

    // Assert
    assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
    assertThat(JSON.readTree(created.body()).path("airlock").path("created").asBoolean()).isTrue();
    assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
    assertThat(JSON.readTree(updated.body()).path("airlock").path("created").asBoolean()).isFalse();
    assertThat(JSON.readTree(updated.body()).path("airlock").path("updated").asBoolean()).isTrue();
    assertThat(JSON.readTree(updated.body()).path("version").path("revision").asInt()).isEqualTo(2);
    GenericKubernetesResource resource = resource(AIRLOCKS, "cluster-block");
    assertThat((String) resource.get("spec", "description")).isEqualTo("Second.");
    String secretRef = secretRefOf(resource);
    assertThat(secretRef).matches("cluster-lab-cluster-block-ds-acme-hr-[a-z0-9]{6}");
    Secret secret = client.secrets().inNamespace("aisolate").withName(secretRef).get();
    assertThat(decode(secret, "username")).isEqualTo("reader");
    assertThat(decode(secret, "password")).isEqualTo("hunter2");
    assertThat(secret.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> assertThat(owner.getKind()).isEqualTo("Airlock"));
    assertThat(updated.body().contains("hunter2")).as("the password in the answer").isFalse();
  }

  @Test
  @Order(15)
  void givenGlobalOpenAiModelWithAKey_whenSavedEditedAndMadeOllama_thenItsSecretHoldsItThenGoes() {
    // Arrange: an OpenAI-compatible model with its API key, typed once
    String gpt =
        """
        {"id":"gpt","provider":"openai","url":"https://api.openai.example/v1",
         "model":"gpt-4o-mini","api_key":"sk-l1ve-k3y"}
        """;

    // Act
    HttpResponse<String> created = admin("POST", "/v1/llms", gpt, null);
    String secretRef = JSON.readTree(created.body()).path("secret_ref").asString();
    Secret secret = client.secrets().inNamespace("aisolate").withName(secretRef).get();
    List<Map<String, Object>> served = resource(GLOBALS, "aisolate").get("spec", "llms");
    // The form sends no key back: the stored one stays
    HttpResponse<String> edited =
        admin(
            "PUT",
            "/v1/llms/gpt",
            "{\"provider\":\"openai\",\"url\":\"https://api.openai.example/v1\","
                + "\"model\":\"gpt-4.1-mini\"}",
            null);
    HttpResponse<String> moved =
        admin(
            "PUT",
            "/v1/llms/gpt",
            "{\"provider\":\"openai\",\"url\":\"https://elsewhere.example/v1\","
                + "\"model\":\"gpt-4.1-mini\"}",
            null);
    HttpResponse<String> ollama =
        admin(
            "PUT",
            "/v1/llms/gpt",
            "{\"provider\":\"ollama\",\"url\":\"http://host.minikube.internal:11434\","
                + "\"model\":\"gemma3\"}",
            null);
    HttpResponse<String> deleted = admin("DELETE", "/v1/llms/gpt", "", null);

    // Assert: the key in a Secret of the Global's, named in its document, never in a response
    assertThat(created.body().contains("sk-l1ve-k3y")).as("the API key in the answer").isFalse();
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
    assertThat(secretRef).matches("aisolate-llm-gpt-[a-z0-9]{6}");
    assertThat(decode(secret, "apiKey")).isEqualTo("sk-l1ve-k3y");
    assertThat(secret.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> assertThat(owner.getKind()).isEqualTo("Global"));
    assertThat(served)
        .filteredOn(llm -> "gpt".equals(llm.get("id")))
        .singleElement()
        .satisfies(llm -> assertThat(llm.get("secretRef")).isEqualTo(secretRef));
    assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
    assertThat(JSON.readTree(edited.body()).path("secret_ref").asString()).isEqualTo(secretRef);
    assertThat(moved.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(moved.body()).path("errors").get(0).asString())
        .isEqualTo("api_key: required again with a new url");
    assertThat(ollama.statusCode()).as(ollama.body()).isEqualTo(200);
    assertThat(JSON.readTree(ollama.body()).path("secret_ref").asString("")).isEmpty();
    assertThat(client.secrets().inNamespace("aisolate").withName(secretRef).get()).isNull();
    assertThat(deleted.statusCode()).isEqualTo(204);
  }

  @Test
  @Order(16)
  void givenSpaceOpenAiModelWithAKey_whenSaved_thenSecretOwnedByTheSpaceResource() {
    // Arrange: the space as the AIsolate UI read it, a model with a key added
    JsonNode space = JSON.readTree(admin("GET", SPACE_PATH, "", null).body());
    ((ArrayNode) space.path("llms"))
        .addObject()
        .put("id", "gpt")
        .put("provider", "openai")
        .put("url", "https://api.openai.example/v1")
        .put("model", "gpt-4o-mini")
        .put("api_key", "sk-sp4ce-k3y");

    // Act
    HttpResponse<String> response = put(SPACE_PATH, JSON.writeValueAsString(space));

    // Assert
    assertThat(response.body().contains("sk-sp4ce-k3y")).as("the API key in the answer").isFalse();
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode gpt = JSON.readTree(response.body()).path("llms").get(1);
    assertThat(gpt.path("id").asString()).isEqualTo("gpt");
    String secretRef = gpt.path("secret_ref").asString();
    assertThat(secretRef).matches("cluster-lab-llm-gpt-[a-z0-9]{6}");
    Secret secret = client.secrets().inNamespace("aisolate").withName(secretRef).get();
    assertThat(decode(secret, "apiKey")).isEqualTo("sk-sp4ce-k3y");
    assertThat(secret.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> assertThat(owner.getKind()).isEqualTo("Space"));
    List<Map<String, Object>> llms = resource(SPACES, "cluster-lab").get("spec", "llms");
    assertThat(llms.get(1).get("secretRef")).isEqualTo(secretRef);
  }

  @Test
  @Order(17)
  void
      givenSpaceBedrockModelWithItsKeys_whenSaved_thenItsSecretHoldsBothAndTheUrlChangeAsksForThemAgain() {
    // Arrange: the space as the AIsolate UI read it, a Bedrock model with its two keys first
    JsonNode space = JSON.readTree(admin("GET", SPACE_PATH, "", null).body());
    ((ArrayNode) space.path("llms"))
        .insertObject(0)
        .put("id", "claude")
        .put("provider", "bedrock")
        .put("url", "https://bedrock-runtime.eu-central-1.amazonaws.com")
        .put("model", "eu.anthropic.claude-haiku-4-5-20251001-v1:0")
        .put("access_key_id", "AKIDCLUSTER81")
        .put("secret_access_key", "aws-s3cret-82");

    // Act
    HttpResponse<String> saved = put(SPACE_PATH, JSON.writeValueAsString(space));
    JsonNode claude = JSON.readTree(saved.body()).path("llms").get(0);
    String secretRef = claude.path("secret_ref").asString();
    Secret secret = client.secrets().inNamespace("aisolate").withName(secretRef).get();
    // The form as it came back, the model moved to another Region without its keys
    JsonNode again = JSON.readTree(saved.body());
    ((ObjectNode) again.path("llms").get(0))
        .put("url", "https://bedrock-runtime.us-east-1.amazonaws.com");
    HttpResponse<String> moved = put(SPACE_PATH, JSON.writeValueAsString(again));

    // Assert: both keys in a Secret of the Space's, named in its document, never in a response
    assertThat(saved.body().contains("AKIDCLUSTER81"))
        .as("the access key id in the answer")
        .isFalse();
    assertThat(saved.body().contains("aws-s3cret-82")).as("the secret key in the answer").isFalse();
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(claude.path("id").asString()).isEqualTo("claude");
    assertThat(secretRef).matches("cluster-lab-llm-claude-[a-z0-9]{6}");
    assertThat(decode(secret, "accessKeyId")).isEqualTo("AKIDCLUSTER81");
    assertThat(decode(secret, "secretAccessKey")).isEqualTo("aws-s3cret-82");
    assertThat(secret.getData()).containsOnlyKeys("accessKeyId", "secretAccessKey");
    assertThat(secret.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> assertThat(owner.getKind()).isEqualTo("Space"));
    List<Map<String, Object>> llms = resource(SPACES, "cluster-lab").get("spec", "llms");
    assertThat(llms.getFirst().get("secretRef")).isEqualTo(secretRef);
    assertThat(rows.find(secretRef)).isPresent();
    assertThat(moved.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(moved.body()).path("errors").get(0).asString())
        .isEqualTo("llms[0].access_key_id: required again with a new url");
    assertThat(moved.body().contains("AKIDCLUSTER81"))
        .as("the access key id in the answer")
        .isFalse();
    assertThat(moved.body().contains("aws-s3cret-82")).as("the secret key in the answer").isFalse();
  }

  @Test
  @Order(18)
  void givenSpaceOpenAiModelWithAKey_whenMadeBedrockAtTheSameUrl_thenItsKeysAreAskedForAgain() {
    // Arrange: an OpenAI-compatible model on Bedrock's own endpoint, its API key in a Secret
    JsonNode space = JSON.readTree(admin("GET", SPACE_PATH, "", null).body());
    ((ArrayNode) space.path("llms"))
        .insertObject(0)
        .put("id", "mantle")
        .put("provider", "openai")
        .put("url", "https://bedrock-runtime.eu-central-1.amazonaws.com/openai/v1")
        .put("model", "openai.gpt-oss-20b-1:0")
        .put("api_key", "bedrock-api-k3y");
    HttpResponse<String> saved = put(SPACE_PATH, JSON.writeValueAsString(space));
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    JsonNode switched = JSON.readTree(saved.body());
    ((ObjectNode) switched.path("llms").get(0)).put("provider", "bedrock");

    // Act: the same URL and no keys, so the row would keep a Secret holding an API key alone
    HttpResponse<String> refused = put(SPACE_PATH, JSON.writeValueAsString(switched));

    // Assert
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(refused.body()).path("errors").valueStream().map(JsonNode::asString))
        .containsExactly("llms[0].access_key_id: required again with a new provider");
    assertThat(refused.body().contains("bedrock-api-k3y"))
        .as("the API key in the answer")
        .isFalse();
  }

  @Test
  @Order(19)
  void givenTwoSpaces_whenResyncAllRuns_thenTheGlobalIsWrittenOnce() throws InterruptedException {
    // Arrange: a second space beside cluster-lab, and the mock's request log emptied
    String secondSpace =
        SPACE_FORM
            .formatted("")
            .replace("\"id\":\"cluster-lab\"", "\"id\":\"cluster-lab-2\"")
            .replace("\"name\":\"Cluster lab\"", "\"name\":\"Cluster lab 2\"");
    assertThat(post("/v1/spaces", secondSpace).statusCode()).isIn(201, 409);
    recordedRequests();

    // Act
    clusterSync.resyncAll();

    // Assert: only PUTs count, createOr's POST (409) and GET come with each of them
    List<String> puts =
        recordedRequests().stream()
            .filter(request -> request.getMethod().equals("PUT"))
            .map(RecordedRequest::getPath)
            .toList();
    assertThat(puts).filteredOn(GLOBAL_PATH::equals).hasSize(1);
    assertThat(puts)
        .contains(
            "/apis/aisolate.dev/v1/namespaces/aisolate/spaces/cluster-lab",
            "/apis/aisolate.dev/v1/namespaces/aisolate/spaces/cluster-lab-2");
  }

  @Test
  @Order(20)
  void givenClusterRefusesTheSecret_whenAirlockCreatedWithALogin_thenNoRowNoResourceNoSecret()
      throws InterruptedException {
    // Arrange: the Airlock resource is created, its Secret refused as a full quota refuses it; a
    // 5xx would not do, the client retries it and the retry reaches the mock's store
    server
        .expect()
        .post()
        .withPath("/api/v1/namespaces/aisolate/secrets")
        .andReturn(403, "{}")
        .once();
    String id = "cluster-refused";
    String withLogin =
        """
        {"id":"%s","name":"Refused",
         "data_sources":[{"id":"acme_hr",
                          "url":"jdbc:postgresql://acme-db.aisolate.svc:5432/acme_hr",
                          "username":"reader","password":"refused-pass"}]}
        """
            .formatted(id);
    recordedRequests();

    // Act
    HttpResponse<String> refused = post(SPACE_PATH + "/airlocks", withLogin);
    List<String> requests = requestLines();

    // Assert: the rollback takes the cluster's objects along with the row
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
    assertThat(refused.body()).contains("nothing was saved");
    assertThat(get(SPACE_PATH + "/airlocks/" + id).statusCode()).isEqualTo(404);
    assertThat(requests).contains("POST /apis/aisolate.dev/v1/namespaces/aisolate/airlocks");
    assertThat(
            client.genericKubernetesResources(AIRLOCKS).inNamespace("aisolate").withName(id).get())
        .isNull();
    assertThat(client.secrets().inNamespace("aisolate").list().getItems())
        .extracting(secret -> secret.getMetadata().getName())
        .noneMatch(name -> name.startsWith("cluster-lab-" + id + "-"));
  }

  @Test
  @Order(21)
  void givenClusterRefusesTheKeysSecret_whenCreatedWithALoginAndAKey_thenTheLoginsSecretGoesToo()
      throws InterruptedException {
    // Arrange: the login's Secret taken, the key's refused. The mock matches by method and path
    // alone, so the login's 201 is an expectation too: its store never holds that Secret.
    String secrets = "/api/v1/namespaces/aisolate/secrets";
    server.expect().post().withPath(secrets).andReturn(201, "{}").once();
    server.expect().post().withPath(secrets).andReturn(403, "{}").once();
    String id = "cluster-keyed";
    String withLoginAndKey =
        """
        {"id":"%s","name":"Keyed",
         "llms":[{"id":"gpt","provider":"openai","url":"https://api.openai.example/v1",
                  "model":"gpt-4o-mini","api_key":"sk-k3yed"}],
         "data_sources":[{"id":"acme_hr",
                          "url":"jdbc:postgresql://acme-db.aisolate.svc:5432/acme_hr",
                          "username":"reader","password":"keyed-pass"}]}
        """
            .formatted(id);
    recordedRequests();

    // Act
    HttpResponse<String> refused = post(SPACE_PATH + "/airlocks", withLoginAndKey);
    List<String> requests = requestLines();

    // Assert: the key's refusal deletes none of the login's; the rollback does
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
    assertThat(refused.body()).contains("nothing was saved");
    assertThat(get(SPACE_PATH + "/airlocks/" + id).statusCode()).isEqualTo(404);
    assertThat(requests).contains("POST /apis/aisolate.dev/v1/namespaces/aisolate/airlocks");
    assertThat(requests)
        .anyMatch(line ->
            line.matches("DELETE " + secrets + "/cluster-lab-" + id + "-ds-acme-hr-[a-z0-9]{6}"));
    assertThat(
            client.genericKubernetesResources(AIRLOCKS).inNamespace("aisolate").withName(id).get())
        .isNull();
    assertThat(client.secrets().inNamespace("aisolate").list().getItems())
        .extracting(secret -> secret.getMetadata().getName())
        .noneMatch(name -> name.startsWith("cluster-lab-" + id + "-"));
  }

  @Test
  @Order(20)
  void givenEveryPathOfTheSecret_whenRun_thenTheLogHoldsItNowhere(CapturedOutput output) {
    // Arrange: one secret down every path it takes
    String secret = "ts-l0g-n0where-Q9";
    String id = "cluster-archive-logged";

    // Act: a save; a save the cluster refuses; a reveal; a refused reveal (no auth_time)
    String ref = saveArchive(id, secret);
    server.expect().post().withPath(SECRETS).andReturn(422, "{}").once();
    HttpResponse<String> refused =
        put(airlockPath(id), archiveForm(id, Map.of("client_secret", secret)));
    CredentialService.Revealed revealed =
        credentials.reveal(
            ref,
            Map.of(
                "email",
                "andrew@example.com",
                "azp",
                "aisolate-ui",
                "auth_time",
                Instant.now().getEpochSecond()));
    HttpResponse<String> refusedReveal =
        admin("POST", "/v1/credentials/" + ref + "/reveal", "", null);

    // Assert: each path ran, and nothing written holds the secret, as typed or as a Secret holds it
    assertThat(errorsOf(refused))
        .containsExactly(
            "tool_servers[0].client_secret: the cluster did not take the credentials; nothing was"
                + " saved");
    assertThat(secret.equals(revealed.values().get("clientSecret"))).as("revealed").isTrue();
    assertThat(refusedReveal.statusCode()).isEqualTo(403);
    // The capture is live: the refusal's own line is in it
    assertThat(output.getAll())
        .contains("airlock cluster-lab/" + id + ": the cluster did not take the credentials");
    assertThat(holdsTheSecret(output.getAll(), secret)).as("the secret in the log").isFalse();
  }

  @Test
  @Order(22)
  void givenApiServerGone_whenDeployed_thenCredentialsRefusedElseStoredAndReportedNotApplied() {
    // Arrange: the database is the source of truth; the cluster is reported, never required, but
    // credentials have nowhere to go without it
    server.shutdown();
    String withoutLogin = DOCUMENTS.replace(LOGIN, "");

    // Act
    HttpResponse<String> refused = deploy(projectJar(Map.of()), DOCUMENTS, VARIABLES);
    HttpResponse<String> stored = deploy(projectJar(Map.of()), withoutLogin, null);

    // Assert
    assertThat(refused.statusCode()).isEqualTo(400);
    assertThat(JSON.readTree(refused.body()).path("errors").get(0).asString())
        .isEqualTo(
            "Airlock cluster-assistant: data_sources[0].password: the cluster did not take the"
                + " credentials; nothing was saved");
    assertThat(refused.body().contains("hunter2")).as("the password in the answer").isFalse();
    assertThat(stored.statusCode()).isEqualTo(200);
    JsonNode cluster = JSON.readTree(stored.body()).path("cluster");
    assertThat(cluster.path("applied").asBoolean()).isFalse();
    assertThat(cluster.path("problem").asString()).isNotBlank();
  }

  /** The form of cluster-assistant as the AIsolate UI sends it back: nothing of what runs. */
  private static String form(String description, String password) {
    return """
    {"id":"cluster-assistant","name":"Cluster","description":"%s","callers":["*"],
     "data_sources":[{"id":"acme_hr",
                      "url":"jdbc:postgresql://acme-db.aisolate.svc:5432/acme_hr",
                      "username":"reader","password":"%s"}]}
    """
        .formatted(description, password);
  }

  private static String airlockPath(String id) {
    return SPACE_PATH + "/airlocks/" + id;
  }

  /** The airlock as its developer creates it, without tool servers; 409 when it exists. */
  private void createAirlock(String id) {
    assertThat(
            post(SPACE_PATH + "/airlocks", "{\"id\":\"" + id + "\",\"name\":\"Archive\"}")
                .statusCode())
        .isIn(201, 409);
  }

  /**
   * The airlock {@code id} as the AIsolate UI sends it, with the one tool server archive, {@code
   * fields} written over the row's own.
   */
  private static String archiveForm(String id, Map<String, String> fields) {
    ObjectNode row =
        JSON.createObjectNode()
            .put("id", "archive")
            .put("url", "https://archive.internal.example/mcp")
            .put("audience", "archive-api");
    fields.forEach(row::put);
    ObjectNode form = JSON.createObjectNode().put("id", id).put("name", "Archive");
    form.putArray("callers").add("*");
    form.putArray("tool_servers").add(row);
    return JSON.writeValueAsString(form);
  }

  /** The airlock with archive, its client secret typed: the name of the Secret the save made. */
  private String saveArchive(String id, String secret) {
    createAirlock(id);
    HttpResponse<String> saved =
        put(airlockPath(id), archiveForm(id, Map.of("client_secret", secret)));
    assertThat(saved.statusCode()).isEqualTo(200);
    return toolServerOf(saved).path("secret_ref").asString();
  }

  /** The answer's first tool server. */
  private static JsonNode toolServerOf(HttpResponse<String> answer) {
    return JSON.readTree(answer.body()).path("tool_servers").path(0);
  }

  /** The Secret name of the resource's first tool server. */
  private static String toolServerRefOf(GenericKubernetesResource resource) {
    List<Map<String, Object>> toolServers = resource.get("spec", "toolServers");
    return (String) toolServers.getFirst().get("secretRef");
  }

  private static List<String> errorsOf(HttpResponse<String> refused) {
    return JSON.readTree(refused.body())
        .path("errors")
        .valueStream()
        .map(JsonNode::asString)
        .toList();
  }

  /**
   * Whether the text holds the secret as typed or as its Secret holds it, never printing either.
   */
  private static boolean holdsTheSecret(String text, String secret) {
    return text.contains(secret) || text.contains(encode(secret));
  }

  private static String encode(String value) {
    return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
  }

  /** The Secrets the credentials table holds sealed for the airlock of cluster-lab. */
  private List<String> credentialsOf(String airlock) {
    return db.sql("SELECT secret_ref FROM credentials WHERE owner = ? ORDER BY secret_ref")
        .param("cluster-lab/" + airlock)
        .query(String.class)
        .list();
  }

  /** How many lines the record of credentials holds of the airlock of cluster-lab. */
  private long credentialEventsOf(String airlock) {
    return db.sql("SELECT count(*) FROM credential_events WHERE owner = ?")
        .param("cluster-lab/" + airlock)
        .query(Long.class)
        .single();
  }

  /** The HR tools plugin as a project's build writes it. */
  private static byte[] projectJar(Map<String, byte[]> extraEntries) {
    Map<String, byte[]> entries = new LinkedHashMap<>(PluginJars.compile(PluginJars.HR_TOOLS));
    entries.putAll(extraEntries);
    return PluginJars.buildJar(entries);
  }

  /**
   * The controller writes this status on the AirlockVersion of that name, as after a pass over the
   * spec it holds: observed at its generation.
   */
  private static void reported(String name, Map<String, Object> status) {
    GenericKubernetesResource version = resource(AIRLOCK_VERSIONS, name);
    Map<String, Object> observed = new LinkedHashMap<>(status);
    observed.put("observedGeneration", version.getMetadata().getGeneration());
    version.setAdditionalProperty("status", observed);
    client
        .genericKubernetesResources(AIRLOCK_VERSIONS)
        .inNamespace("aisolate")
        .resource(version)
        .updateStatus();
  }

  private static GenericKubernetesResource resource(ResourceDefinitionContext kind, String name) {
    GenericKubernetesResource resource =
        client.genericKubernetesResources(kind).inNamespace("aisolate").withName(name).get();
    assertThat(resource).as(name).isNotNull();
    return resource;
  }

  /** The Secret name of the resource's first data source. */
  private static String secretRefOf(GenericKubernetesResource resource) {
    List<Map<String, Object>> dataSources = resource.get("spec", "dataSources");
    return (String) dataSources.getFirst().get("secretRef");
  }

  private static String decode(Secret secret, String key) {
    return new String(
        Base64.getDecoder().decode(secret.getData().get(key)), StandardCharsets.UTF_8);
  }

  private HttpResponse<String> deploy(byte[] jar, String documents, String variables) {
    Map<String, Object> parts = new LinkedHashMap<>();
    parts.put("jar", new Http.FilePart("project.jar", jar));
    parts.put("documents", documents);
    if (variables != null) {
      parts.put("variables", variables);
    }
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + SPACE_PATH + "/deploy"));
    return Http.send(Http.bearer(Http.multipart(request, "POST", parts), jasmine).build());
  }

  private HttpResponse<String> get(String path) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
    return Http.send(Http.bearer(request, jasmine).build());
  }

  /** The install's own parts are the admin's. */
  private HttpResponse<String> admin(String method, String path, String body, String ifMatch) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(body));
    if (ifMatch != null) {
      request.header("If-Match", ifMatch);
    }
    return Http.send(Http.bearer(request, rita).build());
  }

  private HttpResponse<String> put(String path, String body) {
    return send(path, "PUT", body);
  }

  private HttpResponse<String> post(String path, String body) {
    return send(path, "POST", body);
  }

  private HttpResponse<String> send(String path, String method, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(body));
    // The space itself is the admin's; what is in it, its developer's.
    boolean spaceItself = path.equals("/v1/spaces") || path.equals(SPACE_PATH);
    return Http.send(Http.bearer(request, spaceItself ? rita : jasmine).build());
  }

  /** Every request the mock server has seen since the last call, in order. */
  private static List<RecordedRequest> recordedRequests() throws InterruptedException {
    List<RecordedRequest> requests = new ArrayList<>();
    for (RecordedRequest request = server.takeRequest(100, TimeUnit.MILLISECONDS);
        request != null;
        request = server.takeRequest(100, TimeUnit.MILLISECONDS)) {
      requests.add(request);
    }
    return requests;
  }

  /** {@link #recordedRequests}, each as {@code <method> <path>}. */
  private static List<String> requestLines() throws InterruptedException {
    return recordedRequests().stream()
        .map(request -> request.getMethod() + " " + request.getPath())
        .toList();
  }

  private static ResourceDefinitionContext context(String kind, String plural) {
    return new ResourceDefinitionContext.Builder()
        .withGroup("aisolate.dev")
        .withVersion("v1")
        .withKind(kind)
        .withPlural(plural)
        .withNamespaced(true)
        .build();
  }
}
