package com.reportix.aisolate.controller.reconciler;

import static com.reportix.aisolate.controller.support.TestResources.FIXTURES;
import static com.reportix.aisolate.controller.support.TestResources.NS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.ConfigurationLoader;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.SpaceDocument;
import com.reportix.aisolate.controller.api.v1.Airlock;
import com.reportix.aisolate.controller.api.v1.AirlockVersion;
import com.reportix.aisolate.controller.api.v1.Global;
import com.reportix.aisolate.controller.api.v1.ResourceStatus;
import com.reportix.aisolate.controller.api.v1.Space;
import com.reportix.aisolate.controller.reconciler.airlockversion.AirlockVersionReconciler;
import com.reportix.aisolate.controller.render.ControllerProperties;
import com.reportix.aisolate.controller.render.Renderer;
import com.reportix.aisolate.controller.support.TestResources;
import com.reportix.aisolate.controller.support.TestSettings;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.http.RecordedRequest;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.ErrorStatusUpdateControl;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * The version reconciler against a CRUD-mode mock API server: what one pass applies, what it
 * deletes, what it reports. The JOSDK context is a mock: the reconciler reaches the API through the
 * client it was built with.
 */
@EnableKubernetesMockClient(crud = true)
@ExtendWith(OutputCaptureExtension.class)
class AirlockVersionReconcilerTest {

  private static final String HR_V1 = "hr-assistant-v1";
  private static final String HR_POD = "hr-acme-hr-assistant-v1-airlock";
  private static final String HR_MCP = "hr-acme-hr-assistant-v1-mcp-server";
  private static final String HR_CONFIG = "hr-acme-hr-assistant-v1-config";
  private static final String FF_V1 = "founders-finance-v1";
  private static final String FF_POD = "hr-acme-founders-finance-v1-airlock";
  private static final String MINUTES = "hr-assistant-minutes";
  private static final String MINUTES_POD = "hr-acme-hr-assistant-minutes-airlock";

  /** The Secret the fixture's tool server minutes names, which the backend would write. */
  private static final String MINUTES_SECRET = "hr-acme-hr-assistant-ts-minutes-m4n5o6";

  private static final String NO_CLIENT_SECRET =
      "AirlockVersion hr-assistant-minutes: toolServers[minutes].secretRef: no Secret"
          + " hr-acme-hr-assistant-ts-minutes-m4n5o6 with a clientSecret in the namespace";

  /** The fixture's installation without the AIsolate UI's backend, which writes no Secret. */
  private static final ControllerProperties HEADLESS =
      TestSettings.withoutAuditIngest(TestSettings.SETTINGS);

  KubernetesClient client;
  KubernetesMockServer server;
  private AirlockVersionReconciler reconciler;

  /** How many of the cluster's requests {@link #received} has taken. */
  private int read;

  @BeforeEach
  void reconciler() {
    reconciler = reconcilerWith(TestSettings.SETTINGS);
  }

  private AirlockVersionReconciler reconcilerWith(ControllerProperties settings) {
    return new AirlockVersionReconciler(
        new Releases(client, new Renderer(settings), NS, Releases.BY_UPDATE, settings));
  }

  @Test
  void givenRelease_whenVersionReconciled_thenItsObjectsExistOwnedByItAndStatusPending() {
    // Arrange
    TestResources.applyFixtures(client);

    // Act
    UpdateControl<AirlockVersion> control = reconciler.reconcile(get(HR_V1), context());

    // Assert: this version's pair and ConfigMap, nothing of its sibling
    Deployment deployment = deployment(HR_POD);
    assertThat(deployment.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> {
          assertThat(owner.getKind()).isEqualTo("AirlockVersion");
          assertThat(owner.getName()).isEqualTo(HR_V1);
        });
    assertThat(deployment(HR_MCP)).isNotNull();
    assertThat(client.services().inNamespace(NS).withName(HR_MCP).get()).isNotNull();
    assertThat(client.network().v1().ingresses().inNamespace(NS).withName(HR_POD).get())
        .isNotNull();
    assertThat(client.configMaps().inNamespace(NS).withName(HR_CONFIG).get().getData())
        .containsOnlyKeys(
            "Global-aisolate.yaml",
            "Space-hr-acme.yaml",
            "Airlock-hr-assistant.yaml",
            "AirlockVersion-hr-assistant-v1.yaml");
    assertThat(deployment(FF_POD)).isNull();
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.PENDING);
    assertThat(status.revision())
        .isEqualTo(Renderer.selectServedDocuments(FIXTURES, HR_V1).revision());
    assertThat(status.conditions())
        .singleElement()
        .satisfies(c -> assertThat(c.getType()).isEqualTo("Ready"));
  }

  @Test
  void givenVersionDropsItsTools_whenReconciled_thenItsMcpServerGoesAndTheRestStays() {
    // Arrange: a first pass, a sibling's pass, the jar ConfigMap of the backend's
    TestResources.applyFixtures(client);
    reconciler.reconcile(get(HR_V1), context());
    reconciler.reconcile(get(FF_V1), context());
    client
        .resource(
            new ConfigMapBuilder()
                .withNewMetadata()
                .withName("hr-acme-hr-assistant-v1-jar")
                .withNamespace(NS)
                .withLabels(Map.of(Renderer.SPACE, "hr-acme"))
                .endMetadata()
                .build())
        .create();
    // The code stays deployed; the model may call none of its tools any more
    TestResources.updateVersion(client, HR_V1, s -> TestResources.withTools(s, List.of()));

    // Act
    reconciler.reconcile(get(HR_V1), context());

    // Assert: the render no longer produces the MCP server, so its objects are deleted; its
    // airlock pod, its jar and the sibling's pod stay
    assertThat(deployment(HR_MCP)).isNull();
    assertThat(client.services().inNamespace(NS).withName(HR_MCP).get()).isNull();
    assertThat(client.network().v1().networkPolicies().inNamespace(NS).withName(HR_MCP).get())
        .isNull();
    assertThat(deployment(HR_POD)).isNotNull();
    assertThat(deployment(FF_POD)).isNotNull();
    assertThat(client.configMaps().inNamespace(NS).withName("hr-acme-hr-assistant-v1-jar").get())
        .isNotNull();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "its airlock deleted, its Airlock hr-assistant does not exist",
    "its space deleted, the Space of its Airlock hr-assistant does not exist",
    "its spec removed, spec.airlock is required"
  })
  void givenItNamesNoExistingAirlock_whenReconciled_thenPendingOrphanedAndItsObjectsDeleted(
      String change, String problem) {
    // Arrange: a first pass, then hr-assistant or hr-acme goes before its version does, or the
    // spec goes
    TestResources.applyFixtures(client);
    reconciler.reconcile(get(HR_V1), context());
    switch (change) {
      case "its airlock deleted" ->
          client.resources(Airlock.class).inNamespace(NS).withName("hr-assistant").delete();
      case "its space deleted" ->
          client.resources(Space.class).inNamespace(NS).withName("hr-acme").delete();
      default -> {
        AirlockVersion version = get(HR_V1);
        version.setSpec(null);
        client.resource(version).update();
      }
    }

    // Act
    UpdateControl<AirlockVersion> control = reconciler.reconcile(get(HR_V1), context());

    // Assert: a version of no airlock is not an error, and it runs nothing
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.PENDING);
    assertThat(status.problems()).containsExactly(problem);
    assertNothingRuns(HR_POD, HR_MCP, HR_CONFIG);
  }

  @Test
  void givenReleaseBecomesInvalid_whenReconciled_thenInvalidWithItsProblemsAndNothingOfItRuns() {
    // Arrange: the space comes to list a blank role
    TestResources.applyFixtures(client);
    reconciler.reconcile(get(HR_V1), context());
    narrowSpaceRoles(List.of(" "));

    // Act
    UpdateControl<AirlockVersion> control = reconciler.reconcile(get(HR_V1), context());

    // Assert: fails closed, since its pods would keep the last good access lists
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.INVALID);
    assertThat(status.problems()).hasSize(2).last().isEqualTo(Releases.HELD_BACK);
    assertThat(status.problems().getFirst())
        .contains("release invalid: Space/hr-acme")
        .contains("spec.access.roles");
    assertNothingRuns(HR_POD, HR_MCP, HR_CONFIG);
  }

  @Test
  void givenItsAirlockNamesAnUnknownProvider_whenReconciled_thenInvalidNamingItAndNothingRuns() {
    // Arrange: a first pass, then the loader's problem on its airlock
    TestResources.applyFixtures(client);
    reconciler.reconcile(get(FF_V1), context());
    TestResources.updateAirlock(
        client,
        "founders-finance",
        s ->
            TestResources.withLlms(
                s,
                List.of(new Llm("gemma", "gpt", "http://host.minikube.internal:11434", "gemma3"))));

    // Act
    UpdateControl<AirlockVersion> control = reconciler.reconcile(get(FF_V1), context());

    // Assert: the version is left out with its airlock
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.INVALID);
    assertThat(status.problems())
        .containsExactly("its Airlock founders-finance is invalid", Releases.HELD_BACK);
    assertThat(deployment(FF_POD)).isNull();
  }

  @Test
  void givenTheSettingRefusesItsModel_whenReconciled_thenInvalidAndNothingRuns() {
    // Arrange: a first pass, then its airlock gains a global profile, which the install's
    // geography setting does not admit
    TestResources.applyFixtures(client);
    reconciler.reconcile(get(FF_V1), context());
    TestResources.updateAirlock(
        client,
        "founders-finance",
        s ->
            TestResources.withLlms(
                s,
                List.of(
                    new Llm(
                        "nova",
                        "bedrock",
                        "https://" + TestSettings.BEDROCK_HOST,
                        "global.amazon.nova-micro-v1:0",
                        "hr-acme-founders-finance-llm-nova-s1t2u3"))));

    // Act
    UpdateControl<AirlockVersion> control = reconciler.reconcile(get(FF_V1), context());

    // Assert: held back as for an unmapped host, naming the model and the setting
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.INVALID);
    assertThat(status.problems())
        .containsExactly(
            "AirlockVersion founders-finance-v1: llms[nova].model: global.amazon.nova-micro-v1:0 is"
                + " a global profile, which platform.llms.bedrock.crossRegion geography does not"
                + " admit",
            Releases.HELD_BACK);
    assertNothingRuns(
        FF_POD, "hr-acme-founders-finance-v1-mcp-server", "hr-acme-founders-finance-v1-config");
  }

  @Test
  void givenOneAirlockThatKeepsConversations_whenBothVersionsReconciled_thenOnlyItsPodsReadSo() {
    // Arrange: hr-assistant keeps conversations for 30 days, as the API server holds it;
    // founders-finance says nothing of them
    TestResources.applyFixtures(client);
    TestResources.updateAirlock(
        client,
        "hr-assistant",
        s -> TestResources.withConversations(s, new AirlockDocument.Conversations(true, 30)));

    // Act
    reconciler.reconcile(get(HR_V1), context());
    reconciler.reconcile(get(FF_V1), context());

    // Assert: the documents each version's pods mount, loaded as a pod loads them
    Map<String, String> keeping = documents(HR_CONFIG);
    assertThat(ConfigurationLoader.parse(keeping).airlockOf(HR_V1).spec().conversations())
        .isEqualTo(new AirlockDocument.Conversations(true, 30));
    Map<String, String> silent = documents("hr-acme-founders-finance-v1-config");
    assertThat(ConfigurationLoader.parse(silent).airlockOf(FF_V1).keepsConversations()).isFalse();
    assertThat(silent.get("Airlock-founders-finance.yaml")).doesNotContain("conversations");
  }

  @Test
  void givenVersionBreaksAndARoleLeavesTheSpace_whenBothReconciled_thenNeitherAdmitsItsHolders() {
    // Arrange: both versions run; then founders-finance-v1 breaks and the ceo role leaves the
    // space, the only list that let its holders ask founders-finance
    TestResources.applyFixtures(client);
    reconciler.reconcile(get(HR_V1), context());
    reconciler.reconcile(get(FF_V1), context());
    assertThat(deployment(FF_POD)).isNotNull();
    TestResources.breakJarDigest(client, FF_V1);
    narrowSpaceRoles(List.of("hr"));

    // Act
    UpdateControl<AirlockVersion> sibling = reconciler.reconcile(get(HR_V1), context());
    UpdateControl<AirlockVersion> held = reconciler.reconcile(get(FF_V1), context());

    // Assert: the valid sibling serves the narrowed list; the broken one serves no one
    assertThat(sibling.getResource().orElseThrow().getStatus().phase())
        .isNotEqualTo(ResourceStatus.INVALID);
    String served =
        client
            .configMaps()
            .inNamespace(NS)
            .withName(HR_CONFIG)
            .get()
            .getData()
            .get("Space-hr-acme.yaml");
    assertThat(served).contains("- hr").doesNotContain("ceo");
    ResourceStatus status = held.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.INVALID);
    assertThat(status.problems()).last().isEqualTo(Releases.HELD_BACK);
    assertNothingRuns(
        FF_POD, "hr-acme-founders-finance-v1-mcp-server", "hr-acme-founders-finance-v1-config");
  }

  static Stream<List<String>> testerLists() {
    // The second is a draft nobody can ask: still a draft when it reaches its pods
    return Stream.of(List.of("eric@example.com", "nora@example.com"), List.of());
  }

  @ParameterizedTest
  @MethodSource("testerLists")
  void givenDraftVersion_whenReconciled_thenItsPodsDocumentCarriesTheTesters(List<String> testers) {
    // Arrange: the resource as the API server holds it and gives it back
    AirlockVersionDocument.Draft draft = new AirlockVersionDocument.Draft(testers);
    TestResources.applyFixtures(client);
    TestResources.updateVersion(client, HR_V1, s -> TestResources.withDraft(s, draft));

    // Act
    reconciler.reconcile(get(HR_V1), context());

    // Assert: nothing of the list is lost between the resource and the pods' mount
    Map<String, String> served =
        client.configMaps().inNamespace(NS).withName(HR_CONFIG).get().getData();
    assertThat(ConfigurationLoader.parse(served).airlockVersions().get(HR_V1).spec().draft())
        .isEqualTo(draft);
  }

  @Test
  void givenDraftWithoutItsTesters_whenReconciled_thenInvalidNamingTheFieldAndNothingRuns() {
    // Arrange: a first pass, then a resource the definition's rule would have refused
    TestResources.applyFixtures(client);
    reconciler.reconcile(get(HR_V1), context());
    TestResources.updateVersion(
        client, HR_V1, s -> TestResources.withDraft(s, new AirlockVersionDocument.Draft(null)));

    // Act
    UpdateControl<AirlockVersion> control = reconciler.reconcile(get(HR_V1), context());

    // Assert: fails closed; served as a version that is no draft it would answer everyone its
    // airlock admits
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.INVALID);
    assertThat(status.problems())
        .containsExactly(
            "AirlockVersion-hr-assistant-v1.yaml: AirlockVersion hr-assistant-v1:"
                + " spec.draft.testers is required",
            Releases.HELD_BACK);
    assertNothingRuns(HR_POD, HR_MCP, HR_CONFIG);
  }

  @Test
  void givenApplyRejected_whenErrorStatusUpdated_thenInvalidWithTheServersMessage() {
    // Arrange
    TestResources.applyFixtures(client);
    KubernetesClientException rejected =
        new KubernetesClientException(
            new StatusBuilder()
                .withCode(422)
                .withMessage(
                    "Deployment.apps \""
                        + HR_POD
                        + "\" is invalid: spec.selector: field is immutable")
                .build());

    // Act
    ErrorStatusUpdateControl<AirlockVersion> control =
        reconciler.updateErrorStatus(get(HR_V1), context(), rejected);

    // Assert: the status says the apply failed and why, instead of keeping the last good one
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.INVALID);
    assertThat(status.problems())
        .singleElement()
        .satisfies(p -> assertThat(p).contains("apply failed").contains("field is immutable"));
  }

  @ParameterizedTest(name = "its pods rolled out: {0}")
  @ValueSource(booleans = {false, true})
  void givenABorrowedToolNobodyLends_whenReconciled_thenItIsInTheStatusPendingOrReady(
      boolean rolledOut) {
    // Arrange: hr-assistant-v1 also lists a tool of founders-finance, which lends nothing
    TestResources.applyFixtures(client);
    TestResources.updateVersion(
        client,
        HR_V1,
        s ->
            TestResources.withTools(
                s,
                Stream.concat(s.tools().stream(), Stream.of("founders-finance/read_budget"))
                    .toList()));
    AirlockVersionReconciler versions =
        rolledOut ? new AirlockVersionReconciler(rolledOutReleases()) : reconciler;

    // Act
    ResourceStatus status =
        versions.reconcile(get(HR_V1), context()).getResource().orElseThrow().getStatus();

    // Assert: told in either phase, and never held back for it
    assertThat(status.phase()).isEqualTo(rolledOut ? ResourceStatus.READY : ResourceStatus.PENDING);
    assertThat(status.problems())
        .containsExactly(
            "AirlockVersion hr-assistant-v1: spec.tools founders-finance/read_budget is not lent"
                + " to this airlock");
    assertThat(deployment(HR_POD)).isNotNull();
  }

  @Test
  void givenGlobalLlmChanged_whenReconciled_thenTheVersionsRevisionAndCatalogFollow() {
    // Arrange: hr-assistant-v1 runs the global granite; the admin moves it to another model
    TestResources.applyFixtures(client);
    String before =
        reconciler
            .reconcile(get(HR_V1), context())
            .getResource()
            .orElseThrow()
            .getStatus()
            .revision();
    Global global = client.resources(Global.class).inNamespace(NS).withName("aisolate").get();
    GlobalDocument.Spec g = global.getSpec();
    Llm granite = g.llms().getFirst();
    global.setSpec(
        new GlobalDocument.Spec(
            List.of(
                new Llm(granite.id(), granite.provider(), granite.url(), "granite4.1:3b"),
                g.llms().getLast()),
            g.dataSources()));
    client.resource(global).update();

    // Act
    ResourceStatus status =
        reconciler.reconcile(get(HR_V1), context()).getResource().orElseThrow().getStatus();

    // Assert: a global change rolls the version's pods
    assertThat(status.revision()).isNotEqualTo(before);
    assertThat(
            deployment(HR_POD)
                .getSpec()
                .getTemplate()
                .getSpec()
                .getContainers()
                .getFirst()
                .getEnv()
                .stream()
                .filter(e -> e.getName().equals("AISOLATE_LLM_0_MODEL"))
                .findFirst()
                .orElseThrow()
                .getValue())
        .isEqualTo("granite4.1:3b");
  }

  @Test
  void
      givenAConnectorWithAnUnmappedHost_whenReconciled_thenInvalidWithTheSentenceAndNothingOfItRuns() {
    // Arrange: a first pass, then its tool server moves to a host the admin neither maps nor
    // proxies
    TestResources.applyFixtures(client);
    ResourceStatus before =
        reconciler.reconcile(get(MINUTES), context()).getResource().orElseThrow().getStatus();
    TestResources.updateAirlock(
        client,
        "hr-assistant",
        s ->
            TestResources.withToolServers(
                s,
                List.of(
                    new AirlockDocument.ToolServer(
                        "minutes",
                        "https://minutes.example.org/mcp",
                        "minutes-api",
                        "aisolate-minutes",
                        MINUTES_SECRET))));

    // Act
    UpdateControl<AirlockVersion> control = reconciler.reconcile(get(MINUTES), context());

    // Assert: what it rendered goes, and the sentence names the host, never the address; the
    // admin's or the team's edit brings the pass back, not a clock
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(control.getScheduleDelay()).isEmpty();
    assertThat(before.phase()).isEqualTo(ResourceStatus.PENDING);
    assertThat(status.phase()).isEqualTo(ResourceStatus.INVALID);
    assertThat(status.problems())
        .containsExactly(
            "AirlockVersion hr-assistant-minutes: toolServers[minutes].url: the host"
                + " minutes.example.org is not allowed: the admin maps it in platform.egress.hosts"
                + " or proxies it in platform.egress.proxy.domains",
            Releases.HELD_BACK);
    assertThat(ownedBy(MINUTES)).isEmpty();
  }

  @Test
  void givenAConnectorNamingAnUnknownToolServer_whenReconciled_thenInvalidAndNothingOfItRuns() {
    // Arrange: a first pass, then the connector names a tool server its airlock does not define
    TestResources.applyFixtures(client);
    ResourceStatus before =
        reconciler.reconcile(get(MINUTES), context()).getResource().orElseThrow().getStatus();
    TestResources.updateVersion(
        client,
        MINUTES,
        s -> TestResources.connector("hr-assistant", "minutes", "agenda", s.tools()));

    // Act
    UpdateControl<AirlockVersion> control = reconciler.reconcile(get(MINUTES), context());

    // Assert
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(before.phase()).isEqualTo(ResourceStatus.PENDING);
    assertThat(status.phase()).isEqualTo(ResourceStatus.INVALID);
    assertThat(status.problems()).hasSize(2).last().isEqualTo(Releases.HELD_BACK);
    assertThat(status.problems().getFirst())
        .contains("spec.connector.toolServer agenda is no tool server of this airlock");
    assertThat(ownedBy(MINUTES)).isEmpty();
  }

  @ParameterizedTest(name = "its Secret {0}")
  @ValueSource(strings = {"deleted", "without the key", "with an empty clientSecret"})
  void
      givenAConnectorOnAnInstallWithoutABackend_whenItsSecretIsAbsentOrHoldsNoClientSecret_thenInvalidNothingRunsAndThePassComesBackIn30Seconds(
          String change) {
    // Arrange: a first pass while its Secret holds a client secret, then the Secret changes
    AirlockVersionReconciler headless = reconcilerWith(HEADLESS);
    TestResources.applyFixtures(client);
    client
        .resource(toolServerSecret(Map.of(Renderer.CLIENT_SECRET_KEY, "a-client-secret")))
        .create();
    ResourceStatus before =
        headless.reconcile(get(MINUTES), context()).getResource().orElseThrow().getStatus();
    switch (change) {
      case "deleted" -> client.secrets().inNamespace(NS).withName(MINUTES_SECRET).delete();
      case "without the key" ->
          client.resource(toolServerSecret(Map.of("client_secret", "a-client-secret"))).update();
      default -> client.resource(toolServerSecret(Map.of(Renderer.CLIENT_SECRET_KEY, ""))).update();
    }

    // Act: a pass, and the next one, which finds its status already told
    UpdateControl<AirlockVersion> control = headless.reconcile(get(MINUTES), context());
    UpdateControl<AirlockVersion> next =
        headless.reconcile(control.getResource().orElseThrow(), context());

    // Assert: its pod could not start, and nothing else would bring the pass back once the
    // Secret is made, so every pass asks for the next
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(before.phase()).isEqualTo(ResourceStatus.PENDING);
    assertThat(status.phase()).isEqualTo(ResourceStatus.INVALID);
    assertThat(status.problems()).containsExactly(NO_CLIENT_SECRET, Releases.HELD_BACK);
    assertThat(ownedBy(MINUTES)).isEmpty();
    assertThat(control.getScheduleDelay()).contains(30_000L);
    assertThat(next.isNoUpdate()).isTrue();
    assertThat(next.getScheduleDelay()).contains(30_000L);
  }

  @Test
  void givenThatSecretMadeThen_whenReconciledAgain_thenItsObjectsAreRendered() {
    // Arrange: a first pass before the pipeline applies the Secret
    AirlockVersionReconciler headless = reconcilerWith(HEADLESS);
    TestResources.applyFixtures(client);
    ResourceStatus before =
        headless.reconcile(get(MINUTES), context()).getResource().orElseThrow().getStatus();
    client
        .resource(toolServerSecret(Map.of(Renderer.CLIENT_SECRET_KEY, "a-client-secret")))
        .create();

    // Act
    UpdateControl<AirlockVersion> control = headless.reconcile(get(MINUTES), context());

    // Assert: served as any version, and asked back no sooner than its events bring it
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(before.problems()).containsExactly(NO_CLIENT_SECRET, Releases.HELD_BACK);
    assertThat(status.phase()).isEqualTo(ResourceStatus.PENDING);
    assertThat(status.problems()).isEmpty();
    assertThat(deployment(MINUTES_POD)).isNotNull();
    assertThat(ownedBy(MINUTES)).isNotEmpty();
    assertThat(control.getScheduleDelay()).isEmpty();
  }

  @Test
  void givenAConnectorOnAnInstallWithABackend_whenItsSecretIsAbsent_thenItsObjectsAreRendered()
      throws InterruptedException {
    // Arrange: the backend writes the Secret when the tool server is saved, so nothing reads it
    TestResources.applyFixtures(client);
    received();

    // Act: the pass, as the cluster received it
    UpdateControl<AirlockVersion> control = reconciler.reconcile(get(MINUTES), context());
    List<String> pass = received();

    // Assert: the pass did not even ask for the Secret, which the backend's install never checks
    assertThat(pass)
        .isNotEmpty()
        .noneMatch(request ->
            request.startsWith("GET ") && request.contains("/secrets/" + MINUTES_SECRET));
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(client.secrets().inNamespace(NS).withName(MINUTES_SECRET).get()).isNull();
    assertThat(status.phase()).isEqualTo(ResourceStatus.PENDING);
    assertThat(status.problems()).isEmpty();
    assertThat(deployment(MINUTES_POD)).isNotNull();
    assertThat(control.getScheduleDelay()).isEmpty();
  }

  @Test
  void givenAConnectorAndItsSecret_whenReconciled_thenNoStatusEventOrLogLineHoldsTheSecretsValue(
      CapturedOutput output) {
    // Arrange: a value no other text holds, under the Secret's own key
    String value = "recognisable-client-secret-7f3a9c";
    AirlockVersionReconciler headless = reconcilerWith(HEADLESS);
    TestResources.applyFixtures(client);
    client.resource(toolServerSecret(Map.of(Renderer.CLIENT_SECRET_KEY, value))).create();
    List<ResourceStatus> statuses = new ArrayList<>();
    List<String> texts = new ArrayList<>();

    // Act: a pass that renders the connector, then one that holds it back for a misspelt key
    // with a sentence about that very Secret, and deletes what it rendered
    statuses.add(
        headless.reconcile(get(MINUTES), context()).getResource().orElseThrow().getStatus());
    rendered().stream()
        .filter(object -> !object.getMetadata().getName().equals(MINUTES_SECRET))
        .map(object -> client.getKubernetesSerialization().asJson(object))
        .forEach(texts::add);
    String pod = client.getKubernetesSerialization().asJson(deployment(MINUTES_POD));
    client.resource(toolServerSecret(Map.of("client_secret", value))).update();
    statuses.add(
        headless.reconcile(get(MINUTES), context()).getResource().orElseThrow().getStatus());

    // Assert: the capture holds the controller's own lines; the value stays in its Secret, plain
    // or encoded, and the pod is given it by reference alone
    String encoded = Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    assertThat(statuses)
        .extracting(ResourceStatus::phase)
        .containsExactly(ResourceStatus.PENDING, ResourceStatus.INVALID);
    assertThat(statuses.getLast().problems()).contains(NO_CLIENT_SECRET);
    assertThat(output.getAll()).contains("deleted Deployment " + MINUTES_POD);
    texts.add(output.getAll());
    statuses.forEach(status -> texts.add(client.getKubernetesSerialization().asJson(status)));
    client.v1().events().inNamespace(NS).list().getItems().stream()
        .map(event -> client.getKubernetesSerialization().asJson(event))
        .forEach(texts::add);
    assertThat(texts).noneMatch(text -> text.contains(value) || text.contains(encoded));
    assertThat(pod).contains(MINUTES_SECRET);
  }

  /** The space hr-acme as the cluster holds it, its roles replaced. */
  private void narrowSpaceRoles(List<String> roles) {
    SpaceDocument.Spec s = FIXTURES.spaces().get("hr-acme").spec();
    Space space = client.resources(Space.class).inNamespace(NS).withName("hr-acme").get();
    space.setSpec(
        new SpaceDocument.Spec(
            s.displayName(),
            s.description(),
            new SpaceDocument.Access(roles),
            s.llms(),
            s.dataSources()));
    client.resource(space).update();
  }

  @SuppressWarnings("unchecked")
  private static Context<AirlockVersion> context() {
    return mock(Context.class);
  }

  private AirlockVersion get(String name) {
    return client.resources(AirlockVersion.class).inNamespace(NS).withName(name).get();
  }

  /** No pod, no Service and no Ingress rule: nothing answers for it. */
  private void assertNothingRuns(String airlockPod, String mcpServer, String configMap) {
    assertThat(deployment(airlockPod)).isNull();
    assertThat(deployment(mcpServer)).isNull();
    assertThat(client.services().inNamespace(NS).withName(airlockPod).get()).isNull();
    assertThat(client.network().v1().ingresses().inNamespace(NS).withName(airlockPod).get())
        .isNull();
    assertThat(client.configMaps().inNamespace(NS).withName(configMap).get()).isNull();
  }

  private Deployment deployment(String name) {
    return client.apps().deployments().inNamespace(NS).withName(name).get();
  }

  /**
   * The cluster as {@link #reconciler} reaches it, every Deployment read as rolled out with its one
   * pod ready: the mock API server runs no Deployment controller to report it, and its update drops
   * a status written by hand.
   */
  private Releases rolledOutReleases() {
    return new Releases(
        client,
        new Renderer(TestSettings.SETTINGS),
        NS,
        Releases.BY_UPDATE,
        TestSettings.SETTINGS) {
      @Override
      public Rollout readRollout(String deployment) {
        return new Rollout(1, true);
      }
    };
  }

  /** The Secret of the fixture's tool server minutes, as the API server gives it back. */
  private static Secret toolServerSecret(Map<String, String> data) {
    Map<String, String> encoded = new TreeMap<>();
    data.forEach((key, value) ->
        encoded.put(
            key, Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))));
    return new SecretBuilder()
        .withNewMetadata()
        .withName(MINUTES_SECRET)
        .withNamespace(NS)
        .endMetadata()
        .withType("Opaque")
        .withData(encoded)
        .build();
  }

  /** Every object of the kinds the controller renders, in the namespace, whoever wrote it. */
  private List<HasMetadata> rendered() {
    List<HasMetadata> all = new ArrayList<>();
    all.addAll(client.configMaps().inNamespace(NS).list().getItems());
    all.addAll(client.secrets().inNamespace(NS).list().getItems());
    all.addAll(client.apps().deployments().inNamespace(NS).list().getItems());
    all.addAll(client.services().inNamespace(NS).list().getItems());
    all.addAll(client.network().v1().ingresses().inNamespace(NS).list().getItems());
    all.addAll(client.network().v1().networkPolicies().inNamespace(NS).list().getItems());
    return all;
  }

  /** What {@code version} owns, each as its kind and name: nothing of it runs when empty. */
  private List<String> ownedBy(String version) {
    return rendered().stream()
        .filter(object ->
            object.getMetadata().getOwnerReferences().stream()
                .anyMatch(owner ->
                    "AirlockVersion".equals(owner.getKind()) && version.equals(owner.getName())))
        .map(object -> object.getKind() + "/" + object.getMetadata().getName())
        .toList();
  }

  /** The documents of a version's ConfigMap, by file name. */
  private Map<String, String> documents(String configMap) {
    return client.configMaps().inNamespace(NS).withName(configMap).get().getData();
  }

  /**
   * The requests the cluster received since the last call, each as its method and its path decoded.
   */
  private List<String> received() throws InterruptedException {
    List<String> requests = new ArrayList<>();
    for (int count = server.getRequestCount(); read < count; read++) {
      RecordedRequest request = server.takeRequest();
      requests.add(
          request.getMethod() + " " + URLDecoder.decode(request.getPath(), StandardCharsets.UTF_8));
    }
    return requests;
  }
}
