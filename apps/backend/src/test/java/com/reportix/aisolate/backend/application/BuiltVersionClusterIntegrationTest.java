package com.reportix.aisolate.backend.application;

import static com.reportix.aisolate.backend.support.BuildLab.AIRLOCK;
import static com.reportix.aisolate.backend.support.BuildLab.BOTH_TOOLS;
import static com.reportix.aisolate.backend.support.BuildLab.CODE_WITHOUT_PAYSLIPS;
import static com.reportix.aisolate.backend.support.BuildLab.GUEST;
import static com.reportix.aisolate.backend.support.BuildLab.PAYSLIPS_GONE;
import static com.reportix.aisolate.backend.support.BuildLab.PROJECT;
import static com.reportix.aisolate.backend.support.BuildLab.PROJECT_WITHOUT_PAYSLIPS;
import static com.reportix.aisolate.backend.support.BuildLab.SPACE;
import static com.reportix.aisolate.backend.support.BuildLab.SPACE_ID;
import static com.reportix.aisolate.backend.support.BuildLab.errors;
import static com.reportix.aisolate.backend.support.BuildLab.form;
import static com.reportix.aisolate.backend.support.BuildLab.send;
import static com.reportix.aisolate.backend.support.BuildLab.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.InvalidFormException;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.builder.BuildFormDTO;
import com.reportix.aisolate.backend.domain.builder.BuildService;
import com.reportix.aisolate.backend.domain.builder.VersionEvent;
import com.reportix.aisolate.backend.domain.builder.VersionEvents;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.BuildLab;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.plugins.testing.PluginJars;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.http.RecordedRequest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A built version follows the version it was built from, in the database and in the cluster. A
 * deploy or a save of that version re-checks what was built from it: what no longer fits becomes
 * Invalid and leaves the cluster, what fits again is repaired and returns, and what runs is
 * rendered again with the new code. The model a built version that runs has chosen is kept by every
 * save that would take it away, as any version's is. jasmine develops build-lab; guest builds in
 * it. Each test deploys an airlock of its own.
 */
// The mock extension first: it hands out the client the backend applies with. Its store takes a
// dry run as it takes a write, so what a draft's dry run asks of the cluster, and in which order,
// is ClusterSyncServiceTest's to check: here, what a caller is answered and what the cluster holds.
@EnableKubernetesMockClient(crud = true)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class)
// A database of its own: the models these tests define for all of AIsolate, and delete, would
// reach every other class's airlocks.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
// The resync is scheduled every five minutes: pushed out of reach, so only a write applies.
@TestPropertySource(
    properties = {
      "aisolate.cluster.namespace=aisolate",
      "aisolate.cluster.resync=PT24H",
      "aisolate.test.database=aisolate_built_cluster"
    })
@Import(BuiltVersionClusterIntegrationTest.MockCluster.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BuiltVersionClusterIntegrationTest {

  static KubernetesClient client; // injected by the mock server extension
  static KubernetesMockServer server;

  @TestConfiguration
  static class MockCluster {
    // With one instance for the whole class Spring builds the backend before the extension hands
    // the client out: the bean is made when the first write asks for it.
    @Bean
    @Primary
    @Lazy
    KubernetesClient kubernetesClient() {
      return client;
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final ResourceDefinitionContext AIRLOCK_VERSIONS =
      new ResourceDefinitionContext.Builder()
          .withGroup("aisolate.dev")
          .withVersion("v1")
          .withKind("AirlockVersion")
          .withPlural("airlockversions")
          .withNamespaced(true)
          .build();

  private static final ResourceDefinitionContext AIRLOCKS =
      new ResourceDefinitionContext.Builder()
          .withGroup("aisolate.dev")
          .withVersion("v1")
          .withKind("Airlock")
          .withPlural("airlocks")
          .withNamespaced(true)
          .build();

  /** Where the backend asks the API server to try an AirlockVersion's create and not store it. */
  private static final String TRIED =
      "/apis/aisolate.dev/v1/namespaces/aisolate/airlockversions?dryRun=All";

  /** Other code that still publishes the two tools v1 lists, under a stricter read_records. */
  private static final byte[] STRICTER_CODE = PluginJars.buildPluginJar(PluginJars.STRICT_HR_TOOLS);

  /** The airlock as a project file writes it: its models, without qwen. */
  private static final String AIRLOCK_WITHOUT_QWEN =
      """
      apiVersion: aisolate.dev/v1
      kind: Airlock
      metadata: {name: %s}
      spec:
        llms:
          - {id: granite, provider: ollama, url: "http://ollama:11434", model: "granite4.1:3b"}
      ---
      """;

  @LocalServerPort int port;
  @Autowired VersionEvents events;
  @Autowired AirlockVersionRepository versions;
  @Autowired JdbcClient db;
  @Autowired BuildService buildService;
  @Autowired AirlockService airlockService;
  @Autowired TransactionOperations transactions;

  private final BuildLab lab = new BuildLab(() -> port, () -> db, true);
  private final String jasmine = lab.jasmine;
  private final String guest = lab.guest;
  private final String andrew = lab.andrew;

  @BeforeAll
  void createTheSpace() {
    lab.createTheSpace();
  }

  @AfterEach
  void stopWhatRunsInTheSharedSpace() {
    lab.stopWhatRunsInTheSharedSpace();
  }

  // What one test tells the API server to answer never reaches the next.
  @AfterEach
  void forgetWhatTheClusterWasToldToAnswer() {
    server.clearExpectations();
  }

  @Test
  void
      givenADraftChoosingTwoTools_whenTheOpenedVersionIsDeployedWithoutOneOfThem_thenInvalidWithTheReasonAndAnInvalidEvent() {
    // Arrange: the draft runs, so the cluster holds its AirlockVersion
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS));
    boolean ranBefore = inCluster(airlock, "summer") != null;

    // Act
    HttpResponse<String> deployed = lab.deployWithoutPayslips(airlock, jasmine);

    // Assert: the deploy is its developer's to make and goes through; the draft keeps its state
    // and what its builder chose, says why it runs nothing, and the record names who deployed
    assertThat(ranBefore).isTrue();
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    JsonNode draft = JSON.readTree(lab.read(guest, airlock, "summer").body());
    assertThat(draft.path("invalid_reason").asString())
        .contains("export_payslips")
        .isEqualTo(PAYSLIPS_GONE);
    assertThat(draft.path("state").asString()).isEqualTo("draft");
    assertThat(draft.path("tools").valueStream().map(JsonNode::asString))
        .containsExactlyElementsOf(BOTH_TOOLS);
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.INVALID, Action.BUILT);
    assertThat(events(airlock, "summer").getFirst())
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0,
                null,
                "jasmine@example.com",
                Action.INVALID,
                SPACE_ID,
                airlock,
                "summer",
                GUEST,
                PAYSLIPS_GONE));
    // It runs nothing: its AirlockVersion left the cluster with the deploy, and v1's stayed
    assertThat(inCluster(airlock, "summer")).isNull();
    assertThat(inCluster(airlock, "v1")).isNotNull();
  }

  // A developer's save of the version on its page changes what it offers as a deploy does.
  @Test
  void
      givenADraftChoosingTwoTools_whenTheOpenedVersionIsSavedOnItsPageWithoutOneOfThem_thenInvalidAsByADeploy() {
    // Arrange: v1's form as its developer reads it, with export_payslips taken off its list
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS));
    ObjectNode edited = (ObjectNode) lab.version(airlock).path("form");
    edited.putArray("tools").add("read_records");

    // Act
    HttpResponse<String> saved =
        lab.put(
            jasmine,
            SPACE + "/airlocks/" + airlock + "/versions/v1",
            JSON.writeValueAsString(edited));

    // Assert: the save answers for the whole space, the draft's removal included
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(saved.headers().firstValue("AIsolate-Cluster")).hasValue("applied");
    assertThat(versions.find(airlock, "summer").orElseThrow().built().invalidReason())
        .isEqualTo(PAYSLIPS_GONE);
    assertThat(events(airlock, "summer").getFirst())
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0,
                null,
                "jasmine@example.com",
                Action.INVALID,
                SPACE_ID,
                airlock,
                "summer",
                GUEST,
                PAYSLIPS_GONE));
    assertThat(inCluster(airlock, "summer")).isNull();
  }

  @Test
  void
      givenAnInvalidVersion_whenTheOpenedVersionIsDeployedWithTheToolAgain_thenRepairedByTheDeployAndARepairedEvent() {
    // Arrange: Invalid by a deploy that took export_payslips away
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS));
    assertThat(lab.deployWithoutPayslips(airlock, jasmine).statusCode()).isEqualTo(200);
    Row invalid = versions.find(airlock, "summer").orElseThrow();

    // Act: the admin deploys v1 with both tools again
    HttpResponse<String> deployed =
        lab.deploy(SPACE_ID, PROJECT.formatted(airlock, "v1", "granite", "mistral"), andrew);

    // Assert: it fits again without its builder doing anything, and the record says who repaired
    assertThat(invalid.built().invalidReason()).isEqualTo(PAYSLIPS_GONE);
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    Row repaired = versions.find(airlock, "summer").orElseThrow();
    assertThat(repaired.built().invalidReason()).isNull();
    assertThat(repaired.built().state()).isEqualTo(Built.State.DRAFT);
    // No save of its own: the page its builder read before still saves
    assertThat(repaired.revision()).isEqualTo(invalid.revision());
    assertThat(repaired.updatedAt()).isEqualTo(invalid.updatedAt());
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.REPAIRED, Action.INVALID, Action.BUILT);
    assertThat(events(airlock, "summer").getFirst())
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0,
                null,
                "andrew@example.com",
                Action.REPAIRED,
                SPACE_ID,
                airlock,
                "summer",
                GUEST,
                null));
    // It runs again, on the code just deployed and for its testers alone
    GenericKubernetesResource running = inCluster(airlock, "summer");
    assertThat(running).isNotNull();
    assertThat((String) running.get("spec", "jar", "digest")).isEqualTo(digestOf(airlock));
    assertThat(names(running, "spec", "draft", "testers"))
        .containsExactly(GUEST, "eric@example.com");
  }

  @Test
  void givenAnInvalidDraft_whenItsBuilderSavesWithoutTheMissingTool_thenRepairedBySaving() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS));
    assertThat(lab.deployWithoutPayslips(airlock, jasmine).statusCode()).isEqualTo(200);

    // Act: first with the tool that is gone, then without it
    HttpResponse<String> stillBroken =
        lab.save(guest, form(airlock, "summer").withTools(BOTH_TOOLS), null);
    boolean ranInBetween = inCluster(airlock, "summer") != null;
    HttpResponse<String> saved = lab.save(guest, form(airlock, "summer"), null);

    // Assert
    assertThat(stillBroken.statusCode()).isEqualTo(400);
    assertThat(errors(stillBroken)).containsExactly(PAYSLIPS_GONE);
    assertThat(ranInBetween).isFalse();
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(JSON.readTree(saved.body()).path("invalid_reason").isNull()).isTrue();
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.REPAIRED, Action.INVALID, Action.BUILT);
    assertThat(events(airlock, "summer").getFirst().actor()).isEqualTo(GUEST);
    GenericKubernetesResource running = inCluster(airlock, "summer");
    assertThat(running).isNotNull();
    assertThat(names(running, "spec", "tools")).containsExactly("read_records");
    assertThat((String) running.get("spec", "jar", "digest")).isEqualTo(digestOf(airlock));
  }

  // §6.3 and §8: a request still behaves as a draft; a stopped version leaves the cluster and a
  // restarted one comes back to its testers; on approval the tester list goes; a withdrawn version
  // leaves for good. Each step answers for the whole space, as a save does.
  @Test
  void givenADraft_whenItGoesThroughTheSteps_thenTheClusterHoldsWhatEachStateRuns() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    List<HttpResponse<String>> steps = new ArrayList<>();

    // Act: what the cluster holds after each step
    steps.add(lab.step(guest, airlock, "summer", "ask", "Ready."));
    List<String> testersAsked = names(inCluster(airlock, "summer"), "spec", "draft", "testers");
    steps.add(lab.step(guest, airlock, "summer", "stop", null));
    GenericKubernetesResource whileStopped = inCluster(airlock, "summer");
    steps.add(lab.step(guest, airlock, "summer", "restart", null));
    List<String> testersRestarted = names(inCluster(airlock, "summer"), "spec", "draft", "testers");
    steps.add(lab.step(guest, airlock, "summer", "ask", null));
    steps.add(lab.approve(jasmine, airlock, "summer"));
    GenericKubernetesResource published = inCluster(airlock, "summer");
    steps.add(lab.step(guest, airlock, "summer", "withdraw", null));
    GenericKubernetesResource whileWithdrawn = inCluster(airlock, "summer");

    // Assert
    assertThat(steps)
        .allSatisfy(step -> {
          assertThat(step.statusCode()).as(step.body()).isEqualTo(200);
          assertThat(step.headers().firstValue("AIsolate-Cluster")).hasValue("applied");
        });
    assertThat(testersAsked).containsExactly(GUEST, "eric@example.com");
    assertThat(whileStopped).isNull();
    assertThat(testersRestarted).containsExactly(GUEST, "eric@example.com");
    assertThat(published).isNotNull();
    assertThat((Object) published.get("spec", "draft")).isNull();
    assertThat((String) published.get("spec", "jar", "digest")).isEqualTo(digestOf(airlock));
    assertThat(whileWithdrawn).isNull();
    assertThat(inCluster(airlock, "v1")).isNotNull();
  }

  @Test
  void givenAWithdrawnVersion_whenTheOpenedVersionChanges_thenItIsNotChecked() {
    // Arrange: withdrawn by SQL, so that the record holds its build alone
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS));
    lab.setState(airlock, "summer", "withdrawn");

    // Act
    HttpResponse<String> deployed = lab.deployWithoutPayslips(airlock, jasmine);

    // Assert: no event, no reason
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    Built stored = versions.find(airlock, "summer").orElseThrow().built();
    assertThat(stored.invalidReason()).isNull();
    assertThat(stored.state()).isEqualTo(Built.State.WITHDRAWN);
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.BUILT);
  }

  // R2: Invalid is a reason beside the state. A version awaiting approval or published that no
  // longer fits keeps what it was, and one that runs nothing anyway is left as it is.
  @Test
  void
      givenBuiltVersionsInEveryState_whenTheOpenedVersionIsDeployedWithoutTheirTool_thenThoseThatRunBecomeInvalidAndKeepTheirState() {
    // Arrange: one version per state, each choosing both tools (by SQL, so that the record holds
    // nothing but what the deploy adds)
    String airlock = lab.openedAirlock();
    List<String> states =
        List.of("draft", "awaiting_approval", "published", "stopped", "withdrawn");
    for (String state : states) {
      lab.builtRow(airlock, named(state), "v1", GUEST, state);
    }
    db.sql(
            "UPDATE airlock_versions SET definition = jsonb_set(definition, '{tools}',"
                + " '[\"read_records\",\"export_payslips\"]') WHERE airlock_id = ? AND built_from"
                + " IS NOT NULL")
        .param(airlock)
        .update();

    // Act
    HttpResponse<String> deployed = lab.deployWithoutPayslips(airlock, jasmine);

    // Assert
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    for (String state : states) {
      boolean ran = List.of("draft", "awaiting_approval", "published").contains(state);
      Built stored = versions.find(airlock, named(state)).orElseThrow().built();
      assertThat(stored.state().stored()).as(state).isEqualTo(state);
      assertThat(stored.invalidReason()).as(state).isEqualTo(ran ? PAYSLIPS_GONE : null);
      assertThat(events(airlock, named(state)))
          .as(state)
          .extracting(VersionEvent::action)
          .isEqualTo(ran ? List.of(Action.INVALID) : List.of());
    }
  }

  // The reason is what its builder reads to repair it: it must say what is wrong now, and a
  // version must not be called repaired while the model it answers with is gone. The record says
  // it too, so that it tells what the version was Invalid for at any time.
  @Test
  void
      givenAnInvalidVersionWhoseModelWentSince_whenTheOpenedVersionOffersItsToolAgain_thenStillInvalidForTheModelAndRecordedSo() {
    // Arrange: a model for all of AIsolate that only this draft answers with. Once the draft is
    // Invalid nothing keeps the model, and the admin deletes it
    String model = "oss-" + UUID.randomUUID().toString().substring(0, 8);
    lab.created(andrew, "/v1/llms", aModel(model));
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS).withLlm(model));
    assertThat(lab.deployWithoutPayslips(airlock, jasmine).statusCode()).isEqualTo(200);
    assertThat(delete(andrew, "/v1/llms/" + model).statusCode()).isEqualTo(204);

    // Act
    HttpResponse<String> deployed =
        lab.deploy(SPACE_ID, PROJECT.formatted(airlock, "v1", "granite", "mistral"), jasmine);

    // Assert: still Invalid, for what is wrong now, which an invalid row by who deployed names
    String modelGone = "llm: no model named " + model + " in this airlock, its space or AIsolate";
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    assertThat(versions.find(airlock, "summer").orElseThrow().built().invalidReason())
        .isEqualTo(modelGone);
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action, VersionEvent::note)
        .containsExactly(
            tuple(Action.INVALID, modelGone),
            tuple(Action.INVALID, PAYSLIPS_GONE),
            tuple(Action.BUILT, "from v1"));
    assertThat(events(airlock, "summer").getFirst().actor()).isEqualTo("jasmine@example.com");
    assertThat(inCluster(airlock, "summer")).isNull();
  }

  // A row says a change: a re-check that finds the version Invalid for the reason it had writes
  // none.
  @Test
  void givenAnInvalidVersion_whenTheOpenedVersionIsDeployedAgainLackingTheSameTool_thenNoNewRow() {
    // Arrange: Invalid by a deploy that took export_payslips away
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS));
    assertThat(lab.deployWithoutPayslips(airlock, jasmine).statusCode()).isEqualTo(200);

    // Act
    HttpResponse<String> deployed = lab.deployWithoutPayslips(airlock, andrew);

    // Assert
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    assertThat(versions.find(airlock, "summer").orElseThrow().built().invalidReason())
        .isEqualTo(PAYSLIPS_GONE);
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.INVALID, Action.BUILT);
  }

  // §6.2: the rules ship in the code, so what was built must run what its developer deployed last.
  @Test
  void
      givenABuiltVersionInTheCluster_whenTheOpenedVersionIsRedeployedWithOtherCode_thenItsAirlockVersionCarriesTheNewDigest() {
    // Arrange: the draft as the cluster holds it after the build
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    String digestBefore = digestOf(airlock);
    GenericKubernetesResource before = inCluster(airlock, "summer");

    // Act: v1 lists the same tools; its code is other code
    HttpResponse<String> deployed =
        lab.deploy(
            SPACE_ID,
            STRICTER_CODE,
            PROJECT.formatted(airlock, "v1", "granite", "mistral"),
            jasmine);

    // Assert: before, v1's code with the draft's own model, prompt, tools and testers
    assertThat(before).isNotNull();
    assertThat((String) before.get("spec", "jar", "digest")).isEqualTo(digestBefore);
    assertThat((String) before.get("spec", "llm")).isEqualTo("qwen");
    assertThat((String) before.get("spec", "prompt"))
        .isEqualTo("You answer about summer contracts.");
    assertThat(names(before, "spec", "tools")).containsExactly("read_records");
    assertThat(names(before, "spec", "draft", "testers"))
        .containsExactly(GUEST, "eric@example.com");
    // After: the same draft, nothing recorded, on the code just deployed
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    String digestAfter = digestOf(airlock);
    assertThat(digestAfter).isNotEqualTo(digestBefore);
    GenericKubernetesResource after = inCluster(airlock, "summer");
    assertThat((String) after.get("spec", "jar", "digest")).isEqualTo(digestAfter);
    assertThat(names(after, "spec", "jar", "tools")).containsExactlyElementsOf(BOTH_TOOLS);
    assertThat(names(after, "spec", "draft", "testers")).containsExactly(GUEST, "eric@example.com");
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.BUILT);
  }

  // A built version's handlers are the opened version's, always, and a handler may ask at run
  // time for a model its version defines for itself. So the built version's document carries
  // those models, read from the version it follows at every render, as its handlers and code are.
  @Test
  void
      givenADraftInTheCluster_whenTheOpenedVersionIsDeployedWithAnotherModelOfItsOwn_thenTheDraftCarriesIt() {
    // Arrange: v1 defines mistral for itself; the draft answers with the airlock's qwen
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    List<String> before = ownModels(inCluster(airlock, "summer"));

    // Act: v1 deployed defining nomic instead
    HttpResponse<String> deployed =
        lab.deploy(SPACE_ID, PROJECT.formatted(airlock, "v1", "granite", "nomic"), jasmine);

    // Assert: v1's own models before and after, and still the model its builder chose
    assertThat(before).containsExactly("mistral");
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    GenericKubernetesResource after = inCluster(airlock, "summer");
    assertThat(ownModels(after)).containsExactly("nomic");
    assertThat((String) after.get("spec", "llm")).isEqualTo("qwen");
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.BUILT);
  }

  // A builder never chooses one of those models and never shadows one. Under an id the opened
  // version defines for itself a built version's pods would answer with that model, whatever its
  // space defines under the same id: so the id is not offered, the space's model included.
  @Test
  void
      givenAnOpenedVersionDefiningForItselfAModelItsSpaceDefinesToo_whenOffered_thenNotThatModel() {
    // Arrange: build-lab defines a gemma, and v1 one of its own
    String airlock = openedAirlockDefining("gemma");

    // Act
    HttpResponse<String> response = lab.get(guest, SPACE + "/build/opened");

    // Assert: the airlock's and AIsolate's, and of the space's two the granite alone
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode offered =
        JSON.readTree(response.body())
            .valueStream()
            .filter(opened -> opened.path("airlock_id").asString().equals(airlock))
            .findFirst()
            .orElseThrow();
    assertThat(offered.path("models").valueStream().map(model -> model.path("id").asString()))
        .contains("qwen", "granite")
        .doesNotContain("gemma");
  }

  @Test
  void givenAnOpenedVersionDefiningForItselfAModelItsSpaceDefinesToo_whenBuiltChoosingIt_then400() {
    // Arrange
    String airlock = openedAirlockDefining("gemma");

    // Act
    HttpResponse<String> built =
        lab.build(guest, SPACE_ID, form(airlock, "summer").withLlm("gemma"));

    // Assert
    assertThat(built.statusCode()).isEqualTo(400);
    assertThat(errors(built)).containsExactly("llm: gemma is v1's own model");
    assertThat(versions.find(airlock, "summer")).isEmpty();
  }

  // The same rule after the build: a deploy that gives the opened version a model of its own
  // under the id a built version chose would have that version answer with another model. It
  // runs nothing until the id is the catalogue's alone again.
  @Test
  void
      givenADraftAnsweringWithItsSpacesModel_whenADeployGivesTheOpenedVersionThatId_thenInvalidUntilADeployDropsIt() {
    // Arrange: the draft answers with the space's gemma; v1 defines mistral for itself
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withLlm("gemma"));

    // Act: v1 deployed with a gemma of its own, then with its mistral again
    HttpResponse<String> shadowing =
        lab.deploy(SPACE_ID, PROJECT.formatted(airlock, "v1", "granite", "gemma"), jasmine);
    String reason = versions.find(airlock, "summer").orElseThrow().built().invalidReason();
    boolean ranMeanwhile = inCluster(airlock, "summer") != null;
    HttpResponse<String> restoring =
        lab.deploy(SPACE_ID, PROJECT.formatted(airlock, "v1", "granite", "mistral"), jasmine);

    // Assert
    assertThat(shadowing.statusCode()).as(shadowing.body()).isEqualTo(200);
    assertThat(reason).isEqualTo("llm: gemma is v1's own model");
    assertThat(ranMeanwhile).isFalse();
    assertThat(restoring.statusCode()).as(restoring.body()).isEqualTo(200);
    assertThat(versions.find(airlock, "summer").orElseThrow().built().invalidReason()).isNull();
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.REPAIRED, Action.INVALID, Action.BUILT);
    assertThat((String) inCluster(airlock, "summer").get("spec", "llm")).isEqualTo("gemma");
  }

  // R12, at each level a model is defined on: the space.
  @Test
  void
      givenABuiltVersionThatRuns_whenTheSpaceWouldLoseItsModel_thenTheSaveIsRefusedAsForAnyVersion() {
    // Arrange: a space of its own, whose gemma no airlock defines; the draft answers with it
    String space = "built-" + unique();
    String airlock = draftAnsweringWithGemma(space);

    // Act
    HttpResponse<String> saved = lab.put(andrew, "/v1/spaces/" + space, aSpace(space, false));

    // Assert
    assertThat(saved.statusCode()).isEqualTo(400);
    assertThat(errors(saved))
        .containsExactly(
            "llms: "
                + space
                + "/"
                + airlock
                + "/summer would have no model gemma; define it on their airlock or version"
                + " first");
    assertThat(modelsOf(lab.get(andrew, "/v1/spaces/" + space))).contains("gemma");
  }

  @Test
  void givenAStoppedVersion_whenTheSpaceWouldLoseItsModel_thenTheSaveGoesThrough() {
    // Arrange: stopped by SQL, the step being checked elsewhere
    String space = "built-" + unique();
    String airlock = draftAnsweringWithGemma(space);
    lab.setState(airlock, "summer", "stopped");

    // Act
    HttpResponse<String> saved = lab.put(andrew, "/v1/spaces/" + space, aSpace(space, false));

    // Assert: it runs nothing, so it holds nothing back
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(modelsOf(lab.get(andrew, "/v1/spaces/" + space))).containsExactly("granite");
  }

  // R12: the airlock.
  @Test
  void
      givenABuiltVersionThatRuns_whenItsAirlockWouldLoseItsModel_thenTheSaveIsRefusedAsForAnyVersion() {
    // Arrange: the draft answers with qwen, which its airlock alone defines
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    String path = SPACE + "/airlocks/" + airlock;

    // Act: the airlock saved with its granite alone
    HttpResponse<String> saved =
        lab.put(
            jasmine,
            path,
            """
            {"id":"%s","name":"HR assistant","callers":["*"],
             "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:3b"}]}
            """
                .formatted(airlock));

    // Assert
    assertThat(saved.statusCode()).isEqualTo(400);
    assertThat(errors(saved)).containsExactly(wouldLoseQwen(airlock));
    assertThat(modelsOf(lab.get(jasmine, path))).contains("qwen");
  }

  // Whether an airlock keeps conversations, and for how long, is the airlock's and none of its
  // versions': a developer's save of it changes no built version's row and rechecks none, which
  // only a deploy or a save of the version it follows does. The built version's pods read it from
  // the Airlock, as every version's do.
  @Test
  void
      givenBuiltVersions_whenTheirAirlockIsSavedToKeepConversations_thenTheirRowsAndRecordStayAndTheAirlockKeeps() {
    // Arrange: summer runs; autumn holds a reason a recheck would find gone, and so repair
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    lab.built(guest, form(airlock, "autumn"));
    lab.setInvalid(airlock, "autumn", PAYSLIPS_GONE);
    AirlockVersionRepository.Row summer = versions.find(airlock, "summer").orElseThrow();
    AirlockVersionRepository.Row autumn = versions.find(airlock, "autumn").orElseThrow();
    List<VersionEvent> recorded = events(airlock, "autumn");

    // Act
    HttpResponse<String> saved =
        lab.put(
            jasmine,
            SPACE + "/airlocks/" + airlock,
            """
            {"id":"%s","name":"HR assistant","callers":["*"],
             "llms":[{"id":"qwen","provider":"ollama","url":"http://ollama:11434","model":"qwen3.6:27b-q4_K_M"},
                     {"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:3b"}],
             "conversations":{"keep":true,"retention_days":30}}
            """
                .formatted(airlock));

    // Assert: both rows as they were, nothing recorded, and the Airlock keeps conversations while
    // summer runs in the cluster as the draft it was
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(versions.find(airlock, "summer")).contains(summer);
    assertThat(versions.find(airlock, "autumn")).contains(autumn);
    assertThat(events(airlock, "autumn")).isEqualTo(recorded);
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(VersionEvents.Action.BUILT);
    Map<String, Object> kept =
        client
            .genericKubernetesResources(AIRLOCKS)
            .inNamespace("aisolate")
            .withName(airlock)
            .get()
            .get("spec", "conversations");
    assertThat(kept).isEqualTo(Map.of("keep", true, "retentionDays", 30));
    GenericKubernetesResource draft = inCluster(airlock, "summer");
    Map<String, Object> spec = draft.get("spec");
    assertThat(names(draft, "spec", "draft", "testers")).containsExactly(GUEST, "eric@example.com");
    assertThat(spec).doesNotContainKey("conversations");
  }

  // What a deploy makes Invalid leaves the cluster in the deploy's own sync, even when that sync
  // cannot apply the space: left there, it would go on answering with the tool its developer
  // just withdrew, on the code of before, for as long as the cluster refuses.
  @Test
  void givenADeployThatMakesADraftInvalid_whenTheClusterRefusesTheSpace_thenTheDraftIsGoneFromIt() {
    // Arrange: the draft runs with both tools; the API server then refuses the Space's update
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS));
    boolean ranBefore = inCluster(airlock, "summer") != null;
    server
        .expect()
        .put()
        .withPath("/apis/aisolate.dev/v1/namespaces/aisolate/spaces/" + SPACE_ID)
        .andReturn(403, "{}")
        .once();

    // Act
    HttpResponse<String> deployed = lab.deployWithoutPayslips(airlock, jasmine);

    // Assert: the deploy is saved and says the cluster did not take it
    assertThat(ranBefore).isTrue();
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    assertThat(JSON.readTree(deployed.body()).path("cluster").path("applied").asBoolean())
        .isFalse();
    assertThat(versions.find(airlock, "summer").orElseThrow().built().invalidReason())
        .isEqualTo(PAYSLIPS_GONE);
    assertThat(inCluster(airlock, "summer")).isNull();
  }

  // Review Focus 1 as a builder meets it. The draft is saved and runs nowhere, and the answer says
  // why with a fixed word, for the Build page to put into a sentence. The failure's text stays in
  // the backend's log: a builder is told nothing else of the cluster.
  @Test
  void givenAClusterThatDropsSpecDraft_whenADraftIsBuiltAndSaved_thenBothAnswerNotAppliedAndWhy() {
    // Arrange: an API server whose definition of AirlockVersion knows no spec.draft
    String airlock = lab.openedAirlock();
    server
        .expect()
        .post()
        .withPath(TRIED)
        .andReply(201, BuiltVersionClusterIntegrationTest::withoutDraft)
        .always();

    // Act
    HttpResponse<String> built = lab.build(guest, SPACE_ID, form(airlock, "summer"));
    HttpResponse<String> saved =
        lab.save(guest, form(airlock, "summer").withTools(BOTH_TOOLS), null);

    // Assert: both are stored, and neither put the draft in the cluster
    assertThat(built.statusCode()).as(built.body()).isEqualTo(201);
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(List.of(built, saved))
        .allSatisfy(answer -> {
          assertThat(answer.headers().firstValue("AIsolate-Cluster")).hasValue("not applied");
          assertThat(answer.headers().firstValue("AIsolate-Cluster-Reason"))
              .hasValue("definition-drops-draft");
        });
    assertThat(inCluster(airlock, "summer")).isNull();
  }

  @Test
  void
      givenAClusterThatKeepsSpecDraft_whenADraftIsBuiltAndSaved_thenBothAnswerAppliedAndNoReason() {
    // Arrange
    String airlock = lab.openedAirlock();

    // Act
    HttpResponse<String> built = lab.build(guest, SPACE_ID, form(airlock, "summer"));
    HttpResponse<String> saved =
        lab.save(guest, form(airlock, "summer").withTools(BOTH_TOOLS), null);

    // Assert
    assertThat(built.statusCode()).as(built.body()).isEqualTo(201);
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(List.of(built, saved))
        .allSatisfy(answer -> {
          assertThat(answer.headers().firstValue("AIsolate-Cluster")).hasValue("applied");
          assertThat(answer.headers().firstValue("AIsolate-Cluster-Reason")).isEmpty();
        });
    assertThat(inCluster(airlock, "summer")).isNotNull();
  }

  // The cluster's reason is the space's, whoever wrote: a developer's save of the airlock or of a
  // version on its page answers it as a builder's step does, in the same word.
  @ParameterizedTest
  @ValueSource(strings = {"the airlock", "v1 on its page"})
  void givenAClusterThatDropsSpecDraft_whenADeveloperSavesInTheSpace_thenNotAppliedAndWhy(
      String what) {
    // Arrange: an API server whose definition of AirlockVersion knows no spec.draft, and a draft
    // of the space it keeps out
    String airlock = lab.openedAirlock();
    server
        .expect()
        .post()
        .withPath(TRIED)
        .andReply(201, BuiltVersionClusterIntegrationTest::withoutDraft)
        .always();
    assertThat(lab.build(guest, SPACE_ID, form(airlock, "summer")).statusCode()).isEqualTo(201);
    String airlockBody = AIRLOCK.formatted(airlock).strip();
    ObjectNode version = (ObjectNode) lab.version(airlock).path("form");
    version.put("description", "Saved while the cluster keeps drafts out.");

    // Act
    HttpResponse<String> saved =
        what.equals("the airlock")
            ? lab.put(
                jasmine,
                SPACE + "/airlocks/" + airlock,
                airlockBody.substring(0, airlockBody.length() - 1)
                    + ",\"description\":\"Saved while the cluster keeps drafts out.\","
                    + "\"callers\":[\"*\"]}")
            : lab.put(
                jasmine,
                SPACE + "/airlocks/" + airlock + "/versions/v1",
                JSON.writeValueAsString(version));

    // Assert
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(saved.headers().firstValue("AIsolate-Cluster")).hasValue("not applied");
    assertThat(saved.headers().firstValue("AIsolate-Cluster-Reason"))
        .hasValue("definition-drops-draft");
    assertThat(inCluster(airlock, "summer")).isNull();
  }

  // The word is for the one failure a Build page explains. Any other failure is answered as it
  // always was, on the building routes and on the developers'.
  @ParameterizedTest
  @ValueSource(strings = {"a draft, by its builder", "the airlock, by its developer"})
  void givenAClusterThatFailsForAnotherCause_whenSaved_thenNotAppliedAndNoReason(String what) {
    // Arrange: the draft runs; then the API server refuses the space's update once, as it would
    // a backend that lost the right to it. A 5xx would not do: the client tries it again
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    server
        .expect()
        .put()
        .withPath("/apis/aisolate.dev/v1/namespaces/aisolate/spaces/" + SPACE_ID)
        .andReturn(403, "{}")
        .once();
    String airlockBody = AIRLOCK.formatted(airlock).strip();

    // Act
    HttpResponse<String> saved =
        what.startsWith("a draft")
            ? lab.save(guest, form(airlock, "summer").withTools(BOTH_TOOLS), null)
            : lab.put(
                jasmine,
                SPACE + "/airlocks/" + airlock,
                airlockBody.substring(0, airlockBody.length() - 1)
                    + ",\"description\":\"Saved while the cluster refuses.\",\"callers\":[\"*\"]}");

    // Assert
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    assertThat(saved.headers().firstValue("AIsolate-Cluster")).hasValue("not applied");
    assertThat(saved.headers().firstValue("AIsolate-Cluster-Reason")).isEmpty();
  }

  // R12: a deploy whose file rewrites the airlock. It is refused whole, as for any version: Invalid
  // is for code that no longer fits, and the catalogue has its own answer. A deploy that takes a
  // tool away as well is refused the same way, since the airlock is saved before the version: the
  // tool never goes, and nothing is marked.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void
      givenABuiltVersionThatRuns_whenADeployWouldTakeItsModelFromTheAirlock_thenTheDeployIsRefusedAsForAnyVersion(
          boolean takingAToolAsWell) {
    // Arrange: the draft answers with the airlock's qwen and chooses both tools
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withTools(BOTH_TOOLS));
    JsonNode before = lab.version(airlock);

    // Act: v1 as it stands, or without export_payslips, with an Airlock document that defines no
    // qwen any more
    HttpResponse<String> deployed =
        takingAToolAsWell
            ? lab.deploy(
                SPACE_ID,
                CODE_WITHOUT_PAYSLIPS,
                AIRLOCK_WITHOUT_QWEN.formatted(airlock)
                    + PROJECT_WITHOUT_PAYSLIPS.formatted(airlock),
                jasmine)
            : lab.deploy(
                SPACE_ID,
                AIRLOCK_WITHOUT_QWEN.formatted(airlock)
                    + PROJECT.formatted(airlock, "v1", "granite", "mistral"),
                jasmine);

    // Assert: nothing deployed, nothing marked, nothing recorded
    assertThat(deployed.statusCode()).isEqualTo(400);
    assertThat(errors(deployed))
        .containsExactly("Airlock " + airlock + ": " + wouldLoseQwen(airlock));
    assertThat(lab.version(airlock)).isEqualTo(before);
    assertThat(modelsOf(lab.get(jasmine, SPACE + "/airlocks/" + airlock))).contains("qwen");
    assertThat(versions.find(airlock, "summer").orElseThrow().built().invalidReason()).isNull();
    assertThat(events(airlock, "summer"))
        .extracting(VersionEvent::action)
        .containsExactly(Action.BUILT);
    assertThat(inCluster(airlock, "summer")).isNotNull();
  }

  // R12: AIsolate's own models, whose save runs the same check over every space.
  @Test
  void
      givenABuiltVersionThatRuns_whenAIsolateWouldLoseItsModel_thenTheDeleteIsRefusedAsForAnyVersion() {
    // Arrange: a model for all of AIsolate that only this draft answers with
    String model = "oss-" + UUID.randomUUID().toString().substring(0, 8);
    lab.created(andrew, "/v1/llms", aModel(model));
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withLlm(model));

    // Act
    HttpResponse<String> deleted = delete(andrew, "/v1/llms/" + model);

    // Assert
    assertThat(deleted.statusCode()).isEqualTo(400);
    assertThat(errors(deleted))
        .containsExactly(
            "id: "
                + SPACE_ID
                + "/"
                + airlock
                + "/summer would have no model "
                + model
                + "; define it on its space first");
    assertThat(lab.get(andrew, "/v1/llms/" + model).statusCode()).isEqualTo(200);
  }

  @ParameterizedTest
  @ValueSource(strings = {"stopped", "withdrawn", "invalid"})
  void givenABuiltVersionThatRunsNothing_whenAIsolateWouldLoseItsModel_thenTheDeleteGoesThrough(
      String why) {
    // Arrange: by SQL, the steps being checked elsewhere
    String model = "oss-" + UUID.randomUUID().toString().substring(0, 8);
    lab.created(andrew, "/v1/llms", aModel(model));
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer").withLlm(model));
    if (why.equals("invalid")) {
      lab.setInvalid(airlock, "summer", PAYSLIPS_GONE);
    } else {
      lab.setState(airlock, "summer", why);
    }

    // Act
    HttpResponse<String> deleted = delete(andrew, "/v1/llms/" + model);

    // Assert
    assertThat(deleted.statusCode()).as(deleted.body()).isEqualTo(204);
    assertThat(lab.get(andrew, "/v1/llms/" + model).statusCode()).isEqualTo(404);
  }

  // A save checks the draft against the version it follows and a deploy re-checks the drafts of
  // the version it changes. Were the two to read past each other, a draft could choose a tool the
  // deploy has just taken away and still be marked as fitting: it would run with a tool its
  // developer withdrew. The save holds the followed version's row, so it waits for the deploy.
  @Test
  void
      givenADeployTakingAToolAway_whenADraftIsSavedChoosingThatToolAtTheSameMoment_thenTheSaveWaitsAndIsRefused()
          throws Exception {
    // Arrange: v1 offers both tools and the draft chooses read_records alone
    String airlock = lab.openedAirlock();
    lab.built(guest, form(airlock, "summer"));
    VersionFormDTO withoutPayslips =
        new VersionFormDTO(
            "v1",
            "Answers HR questions.",
            List.of(),
            List.of(),
            "granite",
            "You are the HR assistant.",
            List.of("read_records"),
            List.of(),
            List.of(),
            null,
            null);
    BuildFormDTO choosingPayslips = form(airlock, "summer").withTools(BOTH_TOOLS);
    List<Future<Object>> outcomes = new ArrayList<>();
    try (ExecutorService callers = Executors.newFixedThreadPool(2)) {

      // Act: the draft's row is held here, so the save of v1 stops where it re-checks the draft,
      // its change to v1 made and not committed. The draft's save starts then: it must not go by
      // v1 as it was. Released, the save of v1 ends first, then the draft's
      transactions.executeWithoutResult(held -> {
        versions.lock(airlock, "summer");
        outcomes.add(
            callers.submit(() ->
                as(
                    "jasmine",
                    () ->
                        airlockService.updateVersion(
                            SPACE_ID, airlock, "v1", withoutPayslips, null))));
        lab.awaitWaitingForARow(1);
        outcomes.add(
            callers.submit(() ->
                as(
                    "guest",
                    () -> buildService.save(SPACE_ID, airlock, "summer", choosingPayslips, null))));
        lab.awaitWaitingForARow(2);
      });
      Object deployed = outcomes.get(0).get();
      Object saved = outcomes.get(1).get();

      // Assert: v1 was saved, and the draft's save was checked against it and refused, so the
      // draft still fits: it chooses no tool v1 does not offer and is not Invalid
      assertThat(deployed).isInstanceOf(AirlockVersion.class);
      assertThat(saved)
          .isInstanceOfSatisfying(
              InvalidFormException.class,
              refused -> assertThat(refused.getErrors()).containsExactly(PAYSLIPS_GONE));
      Row draft = versions.find(airlock, "summer").orElseThrow();
      assertThat(VersionFormDTO.from(draft, JSON).tools()).containsExactly("read_records");
      assertThat(draft.built().invalidReason()).isNull();
    }
  }

  /** One step as a person of the compose realm, on the calling thread; a refusal is its outcome. */
  private static Object as(String username, Callable<Object> step) throws Exception {
    Jwt token =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .claim("sub", username)
            .claim("email", username + "@example.com")
            .claim("preferred_username", username)
            .build();
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(token, List.of()));
    try {
      return step.call();
    } catch (InvalidFormException refused) {
      return refused;
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  /**
   * A space of its own with an airlock of its own, v1 deployed and opened, and guest's draft summer
   * there, answering with the space's gemma.
   *
   * @return the airlock
   */
  private String draftAnsweringWithGemma(String space) {
    lab.created(andrew, "/v1/spaces", aSpace(space, true));
    String airlock = unique();
    lab.created(jasmine, "/v1/spaces/" + space + "/airlocks", AIRLOCK.formatted(airlock));
    lab.deployed(space, airlock, "v1", jasmine);
    assertThat(lab.setOpened(space, airlock, true).statusCode()).isEqualTo(200);
    HttpResponse<String> draft = lab.build(guest, space, form(airlock, "summer").withLlm("gemma"));
    assertThat(draft.statusCode()).as(draft.body()).isEqualTo(201);
    return airlock;
  }

  /**
   * A space jasmine develops and guest builds in, with its granite and the tools' data source.
   *
   * @param gemma whether it also defines gemma, which no airlock of it does
   */
  private String aSpace(String id, boolean gemma) {
    return """
    {"id":"%1$s","name":"%1$s",
     "developers":["jasmine@example.com"],"builders":["guest@example.com"],
     "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"}%2$s],
    """
            .formatted(
                id,
                gemma
                    ? ",{\"id\":\"gemma\",\"provider\":\"ollama\",\"url\":\"http://ollama:11434\","
                        + "\"model\":\"gemma3:4b\"}"
                    : "")
        + lab.dataSource(id)
        + "}";
  }

  private static String aModel(String id) {
    return """
    {"id":"%s","provider":"ollama","url":"http://ollama:11434","model":"gpt-oss:20b"}
    """
        .formatted(id);
  }

  private static String wouldLoseQwen(String airlock) {
    return "llms: "
        + SPACE_ID
        + "/"
        + airlock
        + "/summer would have no model qwen; define it on their space or version first";
  }

  /** The name of the version written in that state: a version's name takes no underscore. */
  private static String named(String state) {
    return "in-" + state.replace('_', '-');
  }

  /** The ids of the models a space or an airlock defines, as its own route answers it. */
  private static List<String> modelsOf(HttpResponse<String> answer) {
    JsonNode body = JSON.readTree(answer.body());
    JsonNode llms = body.has("llms") ? body.path("llms") : body.path("form").path("llms");
    return llms.valueStream().map(llm -> llm.path("id").asString()).toList();
  }

  /** The digest of the code v1 of the airlock in build-lab holds now. */
  private String digestOf(String airlock) {
    return lab.version(airlock).path("jar").path("digest").asString();
  }

  /** The names a resource lists at a path, typed where they are read: the cluster's are not. */
  private static List<String> names(GenericKubernetesResource resource, Object... path) {
    return resource.get(path);
  }

  /**
   * An airlock of build-lab whose v1, opened for building, defines for itself a model of that id.
   */
  private String openedAirlockDefining(String itsOwn) {
    String airlock = lab.openedAirlock();
    HttpResponse<String> deployed =
        lab.deploy(SPACE_ID, PROJECT.formatted(airlock, "v1", "granite", itsOwn), jasmine);
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
    return airlock;
  }

  /** The ids of the models an AirlockVersion defines for itself, as the cluster holds them. */
  private static List<String> ownModels(GenericKubernetesResource version) {
    List<Map<String, Object>> llms = version.get("spec", "llms");
    return llms == null ? List.of() : llms.stream().map(llm -> (String) llm.get("id")).toList();
  }

  /** The request's resource as an API server that knows no spec.draft answers it. */
  private static String withoutDraft(RecordedRequest request) {
    ObjectNode resource = (ObjectNode) JSON.readTree(request.getUtf8Body());
    ((ObjectNode) resource.path("spec")).remove("draft");
    return JSON.writeValueAsString(resource);
  }

  /** The version's AirlockVersion as the cluster holds it; null when it holds none. */
  private static GenericKubernetesResource inCluster(String airlock, String version) {
    return client
        .genericKubernetesResources(AIRLOCK_VERSIONS)
        .inNamespace("aisolate")
        .withName(airlock + "-" + version)
        .get();
  }

  private HttpResponse<String> delete(String bearer, String path) {
    return send(HttpRequest.newBuilder(lab.uri(path)).DELETE(), bearer);
  }

  /** The record of a version of the airlock in build-lab, newest first. */
  private List<VersionEvent> events(String airlock, String version) {
    return events.list(SPACE_ID, airlock, version, null, null);
  }
}
