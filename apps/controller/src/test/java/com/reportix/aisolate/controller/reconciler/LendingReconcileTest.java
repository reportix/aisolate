package com.reportix.aisolate.controller.reconciler;

import static com.reportix.aisolate.controller.support.TestResources.NS;
import static com.reportix.aisolate.controller.support.TestResources.airlockIn;
import static com.reportix.aisolate.controller.support.TestResources.chatVersion;
import static com.reportix.aisolate.controller.support.TestResources.connector;
import static com.reportix.aisolate.controller.support.TestResources.withLending;
import static com.reportix.aisolate.controller.support.TestResources.withToolServers;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.config.SpaceDocument;
import com.reportix.aisolate.controller.api.v1.Airlock;
import com.reportix.aisolate.controller.api.v1.AirlockVersion;
import com.reportix.aisolate.controller.api.v1.ResourceStatus;
import com.reportix.aisolate.controller.reconciler.airlock.AirlockReconciler;
import com.reportix.aisolate.controller.reconciler.airlockversion.AirlockVersionReconciler;
import com.reportix.aisolate.controller.release.Lendings;
import com.reportix.aisolate.controller.render.ControllerProperties;
import com.reportix.aisolate.controller.render.LendingSecrets;
import com.reportix.aisolate.controller.render.Renderer;
import com.reportix.aisolate.controller.support.TestResources;
import com.reportix.aisolate.controller.support.TestSettings;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.ServicePort;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.apps.DeploymentSpec;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyIngressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeer;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPort;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.http.RecordedRequest;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Both reconcilers on one API server, as the cluster runs them: the lending Airlock's pass writes
 * each lending's secret, and each version's pass renders what its pods read of lending from the
 * resources alone, taking from a lending Secret its value and nothing else. A version is told in
 * its status what it lists and may not borrow, and keeps running. A connector lends as a chat
 * version lends, and borrows nothing.
 */
@EnableKubernetesMockClient(crud = true)
class LendingReconcileTest {

  private static final String LENDER = "hr-contracts";
  private static final String BORROWER = "workforce-cost";
  private static final String BORROWER_V1 = "workforce-cost-v1";
  private static final String LENDING = "lending.hr-contracts.workforce-cost";

  private static final String LENDER_V1_POD = Renderer.airlockPodName("hr", LENDER, "v1");
  private static final String LENDER_V2_POD = Renderer.airlockPodName("hr", LENDER, "v2");
  private static final String BORROWER_POD = Renderer.airlockPodName("planning", BORROWER, "v1");
  private static final String LENDER_V1_FILES = Renderer.lendingSecretName("hr", LENDER, "v1");
  private static final String LENDER_V2_FILES = Renderer.lendingSecretName("hr", LENDER, "v2");
  private static final String BORROWER_FILES =
      Renderer.lendingSecretName("planning", BORROWER, "v1");

  private static final String ARCHIVE = "archive";
  private static final String ARCHIVE_V1 = "archive-v1";
  private static final String ARCHIVE_LENDING = "lending.archive.workforce-cost";
  private static final String ARCHIVE_POD = Renderer.airlockPodName("records", ARCHIVE, "v1");
  private static final String ARCHIVE_FILES = Renderer.lendingSecretName("records", ARCHIVE, "v1");

  /** archive's tool server, reached through the egress proxy as the settings' hosted model is. */
  private static final AirlockDocument.ToolServer MINUTES =
      new AirlockDocument.ToolServer(
          "minutes",
          "https://" + TestSettings.PROXIED_HOST + "/minutes/mcp",
          "minutes-api",
          null,
          "records-archive-ts-minutes-a1b2c3");

  private static final String NOTHING_LENT = "{\"to\":[]}";
  private static final String NOTHING_BORROWED = "{\"from\":[]}";
  private static final String FROM_BORROWER =
      "from {aisolate.dev/airlock=workforce-cost, aisolate.dev/role=airlock}";
  private static final String NOT_LENT =
      "AirlockVersion workforce-cost-v1: spec.tools hr-contracts/read_headcount is not lent to"
          + " this airlock";

  /** 43 base64url characters, as the controller's own values are: only its owner tells it apart. */
  private static final String FORGED = "forged_by_hand-not_the_controllers_own_text";

  KubernetesClient client;
  KubernetesMockServer server;
  private AirlockReconciler airlocks;
  private AirlockVersionReconciler versions;

  /** How many of the cluster's requests {@link #received} has taken. */
  private int read;

  @BeforeEach
  void reconcilers() {
    reconcilersWith(TestSettings.SETTINGS);
  }

  private void reconcilersWith(ControllerProperties settings) {
    Releases releases =
        new Releases(client, new Renderer(settings), NS, Releases.BY_UPDATE, settings);
    airlocks = new AirlockReconciler(releases);
    versions = new AirlockVersionReconciler(releases);
  }

  @Test
  void givenALendingMade_whenReconciled_thenTheSecretTheHashTheAddressAndBothRulesExist() {
    // Arrange
    applyFixtures(lendsTo("planning", "v2"));

    // Act
    Map<String, ResourceStatus> statuses = reconcile(LENDER);

    // Assert: the lending pod holds the hash alone, the borrowing pod the value
    String secret = valueOf(LENDING);
    assertThat(secret).matches("[A-Za-z0-9_-]{43}");
    assertThat(file(LENDER_V2_FILES, Renderer.LENT_FILE))
        .isEqualTo(
            "{\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
                + "\"tools\":[\"read_headcount\"],\"secretSha256\":\""
                + sha256(secret)
                + "\"}]}");
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE))
        .isEqualTo(borrowedFrom("v2", secret, "read_headcount"));
    // Written out, not built by the naming helper: a change of that helper moves the address
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE))
        .contains("\"url\":\"http://hr-hr-contracts-v2-airlock:8082/lending/mcp\"");
    assertThat(lendingRules(LENDER_V2_POD)).containsExactly(FROM_BORROWER);
    assertThat(lendingRules(BORROWER_POD)).containsExactly(toLender("v2"));
    assertThat(file(LENDER_V1_FILES, Renderer.LENT_FILE)).isEqualTo(NOTHING_LENT);
    assertThat(lendingRules(LENDER_V1_POD)).isEmpty();
    assertThat(statuses.get(BORROWER_V1).problems()).isEmpty();
  }

  @Test
  void givenTheLendingWithdrawn_whenReconciled_thenAllOfItIsGoneAndNoDeploymentChanged() {
    // Arrange: both airlocks run before the lending is made, then while it holds
    applyFixtures(null);
    Map<String, String> revisions = revisionsOf(reconcile(LENDER));
    Map<String, DeploymentSpec> specs = deploymentSpecs();
    updateLending(lendsTo("planning", "v2"));
    Map<String, String> whileLent = revisionsOf(reconcile(LENDER));
    Map<String, DeploymentSpec> specsWhileLent = deploymentSpecs();
    List<String> rulesWhileLent = lendingRules(BORROWER_POD);

    // Act
    updateLending(null);
    Map<String, ResourceStatus> statuses = reconcile(LENDER);

    // Assert: neither making nor withdrawing it restarts a pod of either airlock
    assertThat(rulesWhileLent).containsExactly(toLender("v2"));
    assertThat(lendingSecretNames()).isEmpty();
    assertThat(file(LENDER_V2_FILES, Renderer.LENT_FILE)).isEqualTo(NOTHING_LENT);
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE)).isEqualTo(NOTHING_BORROWED);
    assertThat(lendingRules(LENDER_V2_POD)).isEmpty();
    assertThat(lendingRules(BORROWER_POD)).isEmpty();
    assertThat(specs).hasSize(6);
    assertThat(specsWhileLent).isEqualTo(specs);
    assertThat(deploymentSpecs()).isEqualTo(specs);
    assertThat(whileLent).isEqualTo(revisions);
    assertThat(revisionsOf(statuses)).isEqualTo(revisions);
  }

  @Test
  void givenTheLendingVersionMoved_whenReconciled_thenTheAddressAndTheRulesFollow() {
    // Arrange: v1 and v2 both serve read_headcount
    applyFixtures(lendsTo("planning", "v2"));
    Map<String, String> revisions = revisionsOf(reconcile(LENDER));
    Map<String, DeploymentSpec> specs = deploymentSpecs();
    String secret = valueOf(LENDING);

    // Act
    updateLending(lendsTo("planning", "v1"));
    Map<String, ResourceStatus> statuses = reconcile(LENDER);

    // Assert: the lending moves with its secret; no pod restarts
    assertThat(valueOf(LENDING)).isEqualTo(secret);
    assertThat(file(LENDER_V1_FILES, Renderer.LENT_FILE)).contains(sha256(secret));
    assertThat(lendingRules(LENDER_V1_POD)).containsExactly(FROM_BORROWER);
    assertThat(file(LENDER_V2_FILES, Renderer.LENT_FILE)).isEqualTo(NOTHING_LENT);
    assertThat(lendingRules(LENDER_V2_POD)).isEmpty();
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE))
        .isEqualTo(borrowedFrom("v1", secret, "read_headcount"));
    assertThat(lendingRules(BORROWER_POD)).containsExactly(toLender("v1"));
    assertThat(deploymentSpecs()).isEqualTo(specs);
    assertThat(revisionsOf(statuses)).isEqualTo(revisions);
  }

  @Test
  void givenTheBorrowingAirlockInAnotherSpaceThanTheOneNamed_whenReconciled_thenItIsLentNothing() {
    // Arrange: the block names workforce-cost of finance; the workforce-cost there is planning's
    applyFixtures(lendsTo("finance", "v2"));
    client.resource(TestResources.space("finance")).create();

    // Act
    Map<String, ResourceStatus> statuses = reconcile(LENDER);

    // Assert: the space ties a lending to the team it was written for
    assertThat(lendingSecretNames()).isEmpty();
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE)).isEqualTo(NOTHING_BORROWED);
    assertThat(file(LENDER_V2_FILES, Renderer.LENT_FILE)).isEqualTo(NOTHING_LENT);
    assertThat(lendingRules(BORROWER_POD)).isEmpty();
    assertThat(lendingRules(LENDER_V2_POD)).isEmpty();
    assertThat(statuses.get(BORROWER_V1).problems()).containsExactly(NOT_LENT);
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"it moves", "it is deleted and made again there"})
  void
      givenTheBorrowingAirlockMovesToAnotherSpace_whenReconciled_thenItsSecretGoesAndItReadsNothing(
          String how) {
    // Arrange: the lending holds, and finance is another team's space
    applyFixtures(lendsTo("planning", "v2"));
    client.resource(TestResources.space("finance")).create();
    reconcile(LENDER);
    String movedFiles = Renderer.lendingSecretName("finance", BORROWER, "v1");
    String movedPod = Renderer.airlockPodName("finance", BORROWER, "v1");

    // Act: the airlock now under that id reads nothing even before the lending Airlock's pass
    if (how.equals("it moves")) {
      TestResources.updateAirlock(client, BORROWER, s -> airlockIn("finance"));
    } else {
      client.resources(Airlock.class).inNamespace(NS).withName(BORROWER).delete();
      client.resource(TestResources.airlock(BORROWER, airlockIn("finance"))).create();
    }
    Map<String, ResourceStatus> beforeItsPass = reconcileVersions();
    List<String> secretsBeforeItsPass = lendingSecretNames();
    String borrowedBeforeItsPass = file(movedFiles, Renderer.BORROWED_FILE);
    String lentBeforeItsPass = file(LENDER_V2_FILES, Renderer.LENT_FILE);
    Map<String, ResourceStatus> statuses = reconcile(LENDER);

    // Assert
    assertThat(secretsBeforeItsPass).containsExactly(LENDING);
    assertThat(borrowedBeforeItsPass).isEqualTo(NOTHING_BORROWED);
    assertThat(lentBeforeItsPass).isEqualTo(NOTHING_LENT);
    assertThat(beforeItsPass.get(BORROWER_V1).problems()).containsExactly(NOT_LENT);
    assertThat(lendingSecretNames()).isEmpty();
    assertThat(file(movedFiles, Renderer.BORROWED_FILE)).isEqualTo(NOTHING_BORROWED);
    assertThat(lendingRules(movedPod)).isEmpty();
    assertThat(file(LENDER_V2_FILES, Renderer.LENT_FILE)).isEqualTo(NOTHING_LENT);
    assertThat(lendingRules(LENDER_V2_POD)).isEmpty();
    assertThat(statuses.get(BORROWER_V1).problems()).containsExactly(NOT_LENT);
  }

  @Test
  void
      givenABorrowedToolThatIsNotLent_whenReconciled_thenItIsInTheVersionsProblemsAndTheVersionKeepsRunning() {
    // Arrange: read_vacancies is lent to nobody
    applyFixtures(lendsTo("planning", "v2"));
    TestResources.updateVersion(
        client,
        BORROWER_V1,
        s ->
            TestResources.withTools(
                s,
                List.of(
                    "estimate_cost",
                    "hr-contracts/read_headcount",
                    "hr-contracts/read_vacancies")));

    // Act
    Map<String, ResourceStatus> statuses = reconcile(LENDER);

    // Assert: one team's decision never stops another team's version
    ResourceStatus status = statuses.get(BORROWER_V1);
    assertThat(status.phase()).isIn(ResourceStatus.PENDING, ResourceStatus.READY);
    assertThat(status.problems())
        .containsExactly(
            "AirlockVersion workforce-cost-v1: spec.tools hr-contracts/read_vacancies is not lent"
                + " to this airlock");
    assertThat(deployment(BORROWER_POD)).isNotNull();
    assertThat(deployment(Renderer.mcpServerName("planning", BORROWER, "v1"))).isNotNull();
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE))
        .isEqualTo(borrowedFrom("v2", valueOf(LENDING), "read_headcount"));
  }

  @Test
  void givenALendingVersionStopped_whenReconciled_thenNothingIsLentAndTheBorrowerIsTold() {
    // Arrange
    applyFixtures(lendsTo("planning", "v2"));
    reconcile(LENDER);

    // Act
    client.resources(AirlockVersion.class).inNamespace(NS).withName("hr-contracts-v2").delete();
    Map<String, ResourceStatus> statuses = reconcile(LENDER);

    // Assert
    assertThat(lendingSecretNames()).isEmpty();
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE)).isEqualTo(NOTHING_BORROWED);
    assertThat(lendingRules(BORROWER_POD)).isEmpty();
    assertThat(statuses.get(BORROWER_V1).phase()).isNotEqualTo(ResourceStatus.INVALID);
    assertThat(statuses.get(BORROWER_V1).problems()).containsExactly(NOT_LENT);
  }

  @Test
  void givenALendingSecretNoBlockNames_whenReconciled_thenNoPodIsGivenItAndNoRuleIsRendered() {
    // Arrange: hr-contracts lends to workforce-cost alone; budget of finance lists its tool, and
    // a Secret with the lending labels, owned by hr-contracts by uid, names budget
    applyFixtures(lendsTo("planning", "v2"));
    client.resource(TestResources.space("finance")).create();
    client.resource(TestResources.airlock("budget", airlockIn("finance"))).create();
    client
        .resource(
            TestResources.version(
                "budget-v1",
                chatVersion(
                    "budget", "v1", List.of("estimate_cost", "hr-contracts/read_headcount"))))
        .create();
    reconcile(LENDER);
    String secret = valueOf(LENDING);
    client
        .resource(
            LendingSecrets.build(
                new Lendings.Live(
                    "hr",
                    LENDER,
                    "v2",
                    Borrowed.AIRLOCK,
                    "finance",
                    "budget",
                    List.of("read_headcount")),
                FORGED,
                ownedBy(LENDER, airlock(LENDER).getMetadata().getUid()),
                NS))
        .create();

    // Act: the versions' passes before the lending Airlock's own pass removes it
    Map<String, ResourceStatus> statuses = reconcileVersions();

    // Assert: what a pod is told derives from the blocks, never from a Secret's labels
    String budgetFiles = Renderer.lendingSecretName("finance", "budget", "v1");
    assertThat(file(budgetFiles, Renderer.BORROWED_FILE)).isEqualTo(NOTHING_BORROWED);
    assertThat(lendingRules(Renderer.airlockPodName("finance", "budget", "v1"))).isEmpty();
    assertThat(file(LENDER_V2_FILES, Renderer.LENT_FILE))
        .isEqualTo(
            "{\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
                + "\"tools\":[\"read_headcount\"],\"secretSha256\":\""
                + sha256(secret)
                + "\"}]}");
    assertThat(lendingRules(LENDER_V2_POD)).containsExactly(FROM_BORROWER);
    assertThat(statuses.get("budget-v1").problems())
        .containsExactly(
            "AirlockVersion budget-v1: spec.tools hr-contracts/read_headcount is not lent to this"
                + " airlock");
    assertThat(versionFiles()).noneMatch(text -> text.contains(FORGED));
    assertThat(versionFiles()).noneMatch(text -> text.contains(sha256(FORGED)));
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"another airlock", "an earlier airlock of the same name"})
  void givenALendingSecretOwnedByAnotherAirlock_whenReconciled_thenItsValueReachesNoPod(
      String owner) {
    // Arrange: the lending holds; its Secret, there before the lending Airlock's pass, is not
    // that Airlock's by uid
    applyFixtures(lendsTo("planning", "v2"));
    String uid =
        owner.equals("another airlock")
            ? airlock(BORROWER).getMetadata().getUid()
            : "uid-of-an-earlier-hr-contracts";
    client
        .resource(
            LendingSecrets.build(
                new Lendings.Live(
                    "hr",
                    LENDER,
                    "v2",
                    Borrowed.AIRLOCK,
                    "planning",
                    BORROWER,
                    List.of("read_headcount")),
                FORGED,
                ownedBy(owner.equals("another airlock") ? BORROWER : LENDER, uid),
                NS))
        .create();

    // Act
    Map<String, ResourceStatus> statuses = reconcileVersions();

    // Assert: the lending holds and waits for its secret, so the borrower is told nothing
    assertThat(versionFiles()).noneMatch(text -> text.contains(FORGED));
    assertThat(versionFiles()).noneMatch(text -> text.contains(sha256(FORGED)));
    assertThat(file(LENDER_V2_FILES, Renderer.LENT_FILE)).isEqualTo(NOTHING_LENT);
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE)).isEqualTo(NOTHING_BORROWED);
    assertThat(lendingRules(LENDER_V2_POD)).isEmpty();
    assertThat(lendingRules(BORROWER_POD)).isEmpty();
    assertThat(statuses.get(BORROWER_V1).problems()).isEmpty();
  }

  @Test
  void
      givenAForgedSecretNamingTheBorrower_whenReconciled_thenOnlyTheLendingTheResourcesNameReachesItsPods() {
    // Arrange: hr-contracts lends to workforce-cost; budget of finance names nobody, yet a Secret
    // with the lending labels, a value of the right shape and budget as its owner by uid names
    // workforce-cost as its borrower
    applyFixtures(lendsTo("planning", "v2"));
    client.resource(TestResources.space("finance")).create();
    client.resource(TestResources.airlock("budget", airlockIn("finance"))).create();
    reconcile(LENDER);
    String secret = valueOf(LENDING);
    client
        .resource(
            LendingSecrets.build(
                new Lendings.Live(
                    "finance",
                    "budget",
                    "v1",
                    Borrowed.AIRLOCK,
                    "planning",
                    BORROWER,
                    List.of("read_headcount")),
                FORGED,
                ownedBy("budget", airlock("budget").getMetadata().getUid()),
                NS))
        .create();

    // Act: the versions' passes before budget's own pass removes it
    Map<String, ResourceStatus> statuses = reconcileVersions();

    // Assert: who lends to an airlock comes from the blocks, never from a Secret's labels, even
    // under a real Airlock's ownership
    assertThat(lendingSecretNames()).contains("lending.budget.workforce-cost");
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE))
        .isEqualTo(borrowedFrom("v2", secret, "read_headcount"));
    assertThat(lendingRules(BORROWER_POD)).containsExactly(toLender("v2"));
    assertThat(versionFiles()).noneMatch(text -> text.contains(FORGED));
    assertThat(statuses.get(BORROWER_V1).problems()).isEmpty();
  }

  @Test
  void
      givenALenderWhoseSpaceIsInvalid_whenTheBorrowersVersionIsReconciled_thenThePassCompletesAndItIsToldNotLent() {
    // Arrange: budget of finance lends its v1's read_headcount to workforce-cost as well, which
    // lists it, but finance lists a blank role, so its release loads nothing
    applyFixtures(lendsTo("planning", "v2"));
    client
        .resource(
            TestResources.space(
                "finance",
                new SpaceDocument.Spec(
                    null, null, new SpaceDocument.Access(List.of(" ")), null, null)))
        .create();
    client
        .resource(
            TestResources.version(
                "budget-v1", chatVersion("budget", "v1", List.of("read_headcount"))))
        .create();
    client
        .resource(
            TestResources.airlock(
                "budget",
                withLending(
                    airlockIn("finance"),
                    new AirlockDocument.Lending(
                        "v1",
                        List.of(
                            new AirlockDocument.Borrower(
                                "planning", BORROWER, List.of("read_headcount")))))))
        .create();
    TestResources.updateVersion(
        client,
        BORROWER_V1,
        s ->
            TestResources.withTools(
                s,
                List.of("estimate_cost", "hr-contracts/read_headcount", "budget/read_headcount")));
    airlocks.reconcile(airlock(LENDER), context());
    ResourceStatus[] status = new ResourceStatus[1];

    // Act
    Throwable thrown =
        catchThrowable(() ->
            status[0] =
                versions
                    .reconcile(version(BORROWER_V1), context())
                    .getResource()
                    .orElseThrow()
                    .getStatus());

    // Assert: another team's broken space costs this version that lender's tools alone
    assertThat(thrown).isNull();
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE))
        .isEqualTo(borrowedFrom("v2", valueOf(LENDING), "read_headcount"));
    assertThat(lendingRules(BORROWER_POD)).containsExactly(toLender("v2"));
    assertThat(status[0].problems())
        .containsExactly(
            "AirlockVersion workforce-cost-v1: spec.tools budget/read_headcount is not lent to"
                + " this airlock");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"its Secret collected", "its Secret not collected yet"})
  void givenTheLendingAirlockDeleted_whenReconciled_thenTheBorrowerReadsNothingAndIsTold(
      String collected) {
    // Arrange: the lending holds
    applyFixtures(lendsTo("planning", "v2"));
    reconcile(LENDER);

    // Act: the API server's garbage collection deletes the Secret it owned, in its own time
    client.resources(Airlock.class).inNamespace(NS).withName(LENDER).delete();
    if (collected.equals("its Secret collected")) {
      client.secrets().inNamespace(NS).withName(LENDING).delete();
    }
    Map<String, ResourceStatus> statuses = reconcileVersions();

    // Assert
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE)).isEqualTo(NOTHING_BORROWED);
    assertThat(lendingRules(BORROWER_POD)).isEmpty();
    assertThat(statuses.get(BORROWER_V1).problems()).containsExactly(NOT_LENT);
  }

  @Test
  void
      givenNineLendingAirlocksAndTheDefaultLimit_whenReconciled_thenTheNinthsToolsAreLeftOutAndTold() {
    // Arrange: lender-1 to lender-9 of hr each lend read_headcount to workforce-cost, whose
    // version names them from lender-9 down: lender-1 is the ninth it names, though first by name
    applyFixtures(null);
    List<String> lenders = IntStream.rangeClosed(1, 9).mapToObj(i -> "lender-" + i).toList();
    List<String> tools = new ArrayList<>(List.of("estimate_cost"));
    lenders.reversed().forEach(lender -> tools.add(lender + "/read_headcount"));
    for (String lender : lenders) {
      client
          .resource(
              TestResources.version(
                  lender + "-v1", chatVersion(lender, "v1", List.of("read_headcount"))))
          .create();
      client
          .resource(
              TestResources.airlock(
                  lender,
                  withLending(
                      airlockIn("hr"),
                      new AirlockDocument.Lending(
                          "v1",
                          List.of(
                              new AirlockDocument.Borrower(
                                  "planning", BORROWER, List.of("read_headcount")))))))
          .create();
    }
    TestResources.updateVersion(client, BORROWER_V1, s -> TestResources.withTools(s, tools));

    // Act
    Map<String, ResourceStatus> statuses = reconcile(lenders.toArray(String[]::new));

    // Assert: the eight first named are given; the ninth's secret is held, its tools are not
    String expected =
        lenders.stream()
            .map(lender ->
                borrowedEntry(
                    lender,
                    "v1",
                    valueOf("lending." + lender + ".workforce-cost"),
                    lender.equals("lender-1") ? List.of() : List.of("read_headcount")))
            .collect(Collectors.joining(",", "{\"from\":[", "]}"));
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE)).isEqualTo(expected);
    assertThat(statuses.get(BORROWER_V1).problems())
        .containsExactly(
            "AirlockVersion workforce-cost-v1: spec.tools lender-1/read_headcount: this version"
                + " borrows from more than 8 airlocks (platform.lending.maxAirlocks)");
  }

  @Test
  void givenAGatewayOfTheBorrowingAirlock_whenReconciled_thenItHasNoLendingSecretAndNoEgressRule() {
    // Arrange
    applyFixtures(lendsTo("planning", "v2"));
    client
        .resource(
            TestResources.version(
                "workforce-cost-gw", TestResources.gateway(BORROWER, "gw", List.of("granite"))))
        .create();

    // Act
    Map<String, ResourceStatus> statuses = reconcile(LENDER);

    // Assert: a gateway runs no tool, so the path is closed to it though the ingress rule's
    // selector names its airlock
    String gatewayPod = Renderer.airlockPodName("planning", BORROWER, "gw");
    assertThat(deployment(gatewayPod)).isNotNull();
    assertThat(
            client
                .secrets()
                .inNamespace(NS)
                .withName(Renderer.lendingSecretName("planning", BORROWER, "gw"))
                .get())
        .isNull();
    assertThat(lendingRules(gatewayPod)).isEmpty();
    assertThat(statuses.get("workforce-cost-gw").problems()).isEmpty();
    assertThat(lendingRules(BORROWER_POD)).containsExactly(toLender("v2"));
  }

  @Test
  void
      givenAConnectorThatLends_whenReconciled_thenItsLentFileHoldsTheHashAndTheBorrowersFileNamesItAsAConnector() {
    // Arrange: hr-contracts' v2 and archive's connector both lend to workforce-cost
    applyFixtures(lendsTo("planning", "v2"));
    applyArchive();

    // Act
    Map<String, ResourceStatus> statuses = reconcile(LENDER, ARCHIVE);

    // Assert: the connector lends as a chat version lends; each entry is its own lender's kind
    String secret = valueOf(ARCHIVE_LENDING);
    assertThat(file(ARCHIVE_FILES, Renderer.LENT_FILE))
        .isEqualTo(
            "{\"to\":[{\"space\":\"planning\",\"airlock\":\"workforce-cost\","
                + "\"tools\":[\"search_minutes\"],\"secretSha256\":\""
                + sha256(secret)
                + "\"}]}");
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE))
        .isEqualTo(
            "{\"from\":["
                + borrowedEntry(
                    "records", ARCHIVE, "v1", Borrowed.CONNECTOR, secret, List.of("search_minutes"))
                + ","
                + borrowedEntry(LENDER, "v2", valueOf(LENDING), List.of("read_headcount"))
                + "]}");
    // Written out, not built by the naming helper: the address is the connector's Service, which
    // serves the lending port
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE))
        .contains(
            "\"kind\":\"connector\",\"url\":\"http://records-archive-v1-airlock:8082/lending/mcp\"");
    assertThat(client.services().inNamespace(NS).withName(ARCHIVE_POD).get().getSpec().getPorts())
        .extracting(ServicePort::getPort)
        .containsExactly(Renderer.LENDING_PORT);
    assertThat(lendingRules(ARCHIVE_POD)).containsExactly(FROM_BORROWER);
    assertThat(lendingRules(BORROWER_POD))
        .containsExactlyInAnyOrder(toArchive("v1"), toLender("v2"));
    assertThat(statuses.get(BORROWER_V1).problems()).isEmpty();
    assertThat(statuses.get(ARCHIVE_V1).problems()).isEmpty();
  }

  @Test
  void
      givenAConnectorsAirlockThatIsLentTo_whenReconciled_thenTheConnectorBorrowsNothingAndItsChatSiblingHoldsTheLending()
          throws InterruptedException {
    // Arrange: hr-contracts lends its v2's read_headcount to archive, whose chat version lists it
    // beside the connector
    applyFixtures(
        new AirlockDocument.Lending(
            "v2",
            List.of(new AirlockDocument.Borrower("records", ARCHIVE, List.of("read_headcount")))));
    applyArchive();
    client
        .resource(
            TestResources.version(
                "archive-chat",
                chatVersion(
                    ARCHIVE, "chat", List.of("file_minutes", "hr-contracts/read_headcount"))))
        .create();

    // Act: every pass, then each of archive's versions' alone, as the cluster received them
    Map<String, ResourceStatus> statuses = reconcile(LENDER, ARCHIVE);
    received();
    versions.reconcile(version(ARCHIVE_V1), context());
    List<String> connectorsPass = received();
    versions.reconcile(version("archive-chat"), context());
    List<String> chatsPass = received();

    // Assert: the connector's pod, which holds an outside server's client secret, holds no
    // lending's secret and reaches no lending pod, and its pass does not even read one; it still
    // lends its own
    String secret = valueOf("lending.hr-contracts.archive");
    String lentToArchive = LendingSecrets.BORROWER + "=" + ARCHIVE;
    assertThat(file(ARCHIVE_FILES, Renderer.BORROWED_FILE)).isEqualTo(NOTHING_BORROWED);
    assertThat(lendingRules(ARCHIVE_POD)).containsExactly(FROM_BORROWER);
    assertThat(statuses.get(ARCHIVE_V1).problems()).isEmpty();
    assertThat(connectorsPass).noneMatch(request -> request.contains(lentToArchive));
    assertThat(chatsPass).anyMatch(request -> request.contains(lentToArchive));
    String chatFiles = Renderer.lendingSecretName("records", ARCHIVE, "chat");
    assertThat(file(chatFiles, Renderer.BORROWED_FILE))
        .isEqualTo(
            "{\"from\":[" + borrowedEntry(LENDER, "v2", secret, List.of("read_headcount")) + "]}");
    assertThat(lendingRules(Renderer.airlockPodName("records", ARCHIVE, "chat")))
        .containsExactly(toLender("v2"));
    assertThat(statuses.get("archive-chat").problems()).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"lending.version moves", "the version is edited in place"})
  void
      givenTheLendingVersionBecomesAConnector_whenReconciled_thenTheBorrowersKindFollowsAndComesBack(
          String how) {
    // Arrange: archive lends search_minutes of a chat version, archive-v2 beside its connector or
    // archive-v1 before it is one
    applyFixtures(lendsTo("planning", "v2"));
    applyArchive();
    Runnable toConnector;
    Runnable back;
    if (how.equals("lending.version moves")) {
      client
          .resource(
              TestResources.version(
                  "archive-v2", chatVersion(ARCHIVE, "v2", List.of("search_minutes"))))
          .create();
      updateArchiveLending("v2");
      toConnector = () -> updateArchiveLending("v1");
      back = () -> updateArchiveLending("v2");
    } else {
      AirlockVersionDocument.Spec chat = chatVersion(ARCHIVE, "v1", List.of("search_minutes"));
      AirlockVersionDocument.Spec minutes = archiveConnector();
      TestResources.updateVersion(client, ARCHIVE_V1, s -> chat);
      toConnector = () -> TestResources.updateVersion(client, ARCHIVE_V1, s -> minutes);
      back = () -> TestResources.updateVersion(client, ARCHIVE_V1, s -> chat);
    }
    reconcile(LENDER, ARCHIVE);
    String secret = valueOf(ARCHIVE_LENDING);
    List<String> kinds = new ArrayList<>(List.of(archiveKind()));
    List<String> lendings = new ArrayList<>(List.of(file(ARCHIVE_LENDING, LendingSecrets.LENDING)));
    List<String> written = new ArrayList<>(List.of(resourceVersionOf(ARCHIVE_LENDING)));

    // Act
    for (Runnable change : List.of(toConnector, back)) {
      change.run();
      reconcile(LENDER, ARCHIVE);
      kinds.add(archiveKind());
      lendings.add(file(ARCHIVE_LENDING, LendingSecrets.LENDING));
      written.add(resourceVersionOf(ARCHIVE_LENDING));
    }

    // Assert: the lending Airlock's pass rewrites the Secret each time, whose event brings the
    // borrower's pass back; the secret itself is kept
    assertThat(kinds).containsExactly(Borrowed.AIRLOCK, Borrowed.CONNECTOR, Borrowed.AIRLOCK);
    assertThat(lendings)
        .extracting(json -> json.contains("\"kind\":\"connector\""))
        .containsExactly(false, true, false);
    assertThat(written).doesNotHaveDuplicates();
    assertThat(valueOf(ARCHIVE_LENDING)).isEqualTo(secret);
  }

  @Test
  void givenTheConnectorDeleted_whenReconciled_thenTheBorrowersEntryAndBothRulesAreGone() {
    // Arrange: hr-contracts' v2 and archive's connector both lend to workforce-cost
    applyFixtures(lendsTo("planning", "v2"));
    applyArchive();
    reconcile(LENDER, ARCHIVE);

    // Act: the API server's garbage collection deletes what the connector owned, as its owner
    // references tell it
    client.resources(AirlockVersion.class).inNamespace(NS).withName(ARCHIVE_V1).delete();
    collectWhatIsOwnedBy("AirlockVersion", ARCHIVE_V1);
    Map<String, ResourceStatus> statuses = reconcile(LENDER, ARCHIVE);

    // Assert: the lending's secret and both ends of its path are gone; hr-contracts' lending stays
    assertThat(lendingSecretNames()).containsExactly(LENDING);
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE))
        .isEqualTo(borrowedFrom("v2", valueOf(LENDING), "read_headcount"));
    assertThat(lendingRules(BORROWER_POD)).containsExactly(toLender("v2"));
    assertThat(client.network().v1().networkPolicies().inNamespace(NS).withName(ARCHIVE_POD).get())
        .isNull();
    assertThat(statuses.get(BORROWER_V1).problems())
        .containsExactly(
            "AirlockVersion workforce-cost-v1: spec.tools archive/search_minutes is not lent to"
                + " this airlock");
  }

  @Test
  void
      givenALimitOfOneAirlockAndAVersionBorrowingFromAConnectorAndAnAirlock_whenReconciled_thenTheSecondIsLeftOutAndTold() {
    // Arrange: workforce-cost-v1 names archive's connector, then hr-contracts
    reconcilersWith(TestSettings.withMaxLendingAirlocks(TestSettings.SETTINGS, 1));
    applyFixtures(lendsTo("planning", "v2"));
    applyArchive();

    // Act
    Map<String, ResourceStatus> statuses = reconcile(LENDER, ARCHIVE);

    // Assert: the connector counts as one airlock; the second's secret is held, its tools are not
    assertThat(file(BORROWER_FILES, Renderer.BORROWED_FILE))
        .isEqualTo(
            "{\"from\":["
                + borrowedEntry(
                    "records",
                    ARCHIVE,
                    "v1",
                    Borrowed.CONNECTOR,
                    valueOf(ARCHIVE_LENDING),
                    List.of("search_minutes"))
                + ","
                + borrowedEntry(LENDER, "v2", valueOf(LENDING), List.of())
                + "]}");
    assertThat(statuses.get(BORROWER_V1).problems())
        .containsExactly(
            "AirlockVersion workforce-cost-v1: spec.tools hr-contracts/read_headcount: this version"
                + " borrows from more than 1 airlocks (platform.lending.maxAirlocks)");
  }

  /**
   * The Global; hr with hr-contracts, lending {@code lending}, whose v1 and v2 both serve
   * read_headcount; planning with workforce-cost, whose v1 lists its own estimate_cost and
   * hr-contracts' read_headcount.
   */
  private void applyFixtures(AirlockDocument.Lending lending) {
    client.resource(TestResources.global()).create();
    client.resource(TestResources.space("hr")).create();
    client.resource(TestResources.space("planning")).create();
    client
        .resource(
            TestResources.version(
                "hr-contracts-v1", chatVersion(LENDER, "v1", List.of("read_headcount"))))
        .create();
    client
        .resource(
            TestResources.version(
                "hr-contracts-v2", chatVersion(LENDER, "v2", List.of("read_headcount"))))
        .create();
    client
        .resource(
            TestResources.version(
                BORROWER_V1,
                chatVersion(
                    BORROWER, "v1", List.of("estimate_cost", "hr-contracts/read_headcount"))))
        .create();
    client.resource(TestResources.airlock(LENDER, withLending(airlockIn("hr"), lending))).create();
    client.resource(TestResources.airlock(BORROWER, airlockIn("planning"))).create();
  }

  /** hr-contracts lends {@code version}'s read_headcount to workforce-cost of {@code space}. */
  private static AirlockDocument.Lending lendsTo(String space, String version) {
    return new AirlockDocument.Lending(
        version, List.of(new AirlockDocument.Borrower(space, BORROWER, List.of("read_headcount"))));
  }

  private void updateLending(AirlockDocument.Lending lending) {
    TestResources.updateAirlock(client, LENDER, s -> withLending(s, lending));
  }

  /**
   * Beside {@link #applyFixtures}: records with archive, whose connector archive-v1 takes
   * search_minutes from its tool server minutes and lends it to workforce-cost of planning;
   * workforce-cost-v1 lists it before hr-contracts' read_headcount.
   */
  private void applyArchive() {
    client.resource(TestResources.space("records")).create();
    client.resource(TestResources.version(ARCHIVE_V1, archiveConnector())).create();
    client
        .resource(
            TestResources.airlock(
                ARCHIVE,
                withLending(
                    withToolServers(airlockIn("records"), List.of(MINUTES)),
                    archiveLendsFrom("v1"))))
        .create();
    TestResources.updateVersion(
        client,
        BORROWER_V1,
        s ->
            TestResources.withTools(
                s,
                List.of("estimate_cost", "archive/search_minutes", "hr-contracts/read_headcount")));
  }

  private static AirlockVersionDocument.Spec archiveConnector() {
    return connector(ARCHIVE, "v1", MINUTES.id(), List.of("search_minutes"));
  }

  /** archive lends {@code version}'s search_minutes to workforce-cost of planning. */
  private static AirlockDocument.Lending archiveLendsFrom(String version) {
    return new AirlockDocument.Lending(
        version,
        List.of(new AirlockDocument.Borrower("planning", BORROWER, List.of("search_minutes"))));
  }

  private void updateArchiveLending(String version) {
    TestResources.updateAirlock(client, ARCHIVE, s -> withLending(s, archiveLendsFrom(version)));
  }

  /** The kind workforce-cost-v1's file gives archive's lending, read as its pod reads it. */
  private String archiveKind() {
    return Borrowed.parse(file(BORROWER_FILES, Renderer.BORROWED_FILE))
        .lending(ARCHIVE)
        .orElseThrow()
        .kind();
  }

  private String resourceVersionOf(String secret) {
    return client
        .secrets()
        .inNamespace(NS)
        .withName(secret)
        .get()
        .getMetadata()
        .getResourceVersion();
  }

  /**
   * As the API server's garbage collection does once {@code kind/name} is gone: every object whose
   * owner reference names it is deleted. The mock server collects nothing by itself.
   */
  private void collectWhatIsOwnedBy(String kind, String name) {
    List<HasMetadata> all = new ArrayList<>();
    all.addAll(client.configMaps().inNamespace(NS).list().getItems());
    all.addAll(client.secrets().inNamespace(NS).list().getItems());
    all.addAll(client.apps().deployments().inNamespace(NS).list().getItems());
    all.addAll(client.services().inNamespace(NS).list().getItems());
    all.addAll(client.network().v1().ingresses().inNamespace(NS).list().getItems());
    all.addAll(client.network().v1().networkPolicies().inNamespace(NS).list().getItems());
    all.stream()
        .filter(object ->
            object.getMetadata().getOwnerReferences().stream()
                .anyMatch(owner -> kind.equals(owner.getKind()) && name.equals(owner.getName())))
        .forEach(object -> client.resource(object).delete());
  }

  /**
   * As the events would: each lending Airlock's pass, then every version's. Each version's status
   * by name.
   */
  private Map<String, ResourceStatus> reconcile(String... lenders) {
    for (String lender : lenders) {
      airlocks.reconcile(airlock(lender), context());
    }
    return reconcileVersions();
  }

  private Map<String, ResourceStatus> reconcileVersions() {
    Map<String, ResourceStatus> statuses = new TreeMap<>();
    for (AirlockVersion version :
        client.resources(AirlockVersion.class).inNamespace(NS).list().getItems()) {
      statuses.put(
          version.getMetadata().getName(),
          versions.reconcile(version, context()).getResource().orElseThrow().getStatus());
    }
    return statuses;
  }

  private static Map<String, String> revisionsOf(Map<String, ResourceStatus> statuses) {
    Map<String, String> revisions = new TreeMap<>();
    statuses.forEach((version, status) -> revisions.put(version, status.revision()));
    return revisions;
  }

  /** Every Deployment's spec by name: the namespace holds both airlocks' pods alone. */
  private Map<String, DeploymentSpec> deploymentSpecs() {
    return client.apps().deployments().inNamespace(NS).list().getItems().stream()
        .collect(Collectors.toMap(d -> d.getMetadata().getName(), Deployment::getSpec));
  }

  private Deployment deployment(String name) {
    return client.apps().deployments().inNamespace(NS).withName(name).get();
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

  /** The lending Secrets of the namespace, by the role label. */
  private List<String> lendingSecretNames() {
    return client
        .secrets()
        .inNamespace(NS)
        .withLabel(Renderer.ROLE, LendingSecrets.ROLE_LENDING)
        .list()
        .getItems()
        .stream()
        .map(s -> s.getMetadata().getName())
        .toList();
  }

  /** Every file of every version's lending Secret, decoded. */
  private List<String> versionFiles() {
    return client.secrets().inNamespace(NS).list().getItems().stream()
        .filter(s -> s.getMetadata().getName().endsWith("-lending"))
        .flatMap(s -> s.getData().values().stream())
        .map(LendingReconcileTest::decode)
        .toList();
  }

  private String valueOf(String lending) {
    return file(lending, LendingSecrets.SECRET);
  }

  private String file(String secret, String key) {
    Secret found = client.secrets().inNamespace(NS).withName(secret).get();
    return decode(found.getData().get(key));
  }

  /**
   * The rules of {@code pod}'s NetworkPolicy on the lending port, each as its direction and its
   * peer's pod labels.
   */
  private List<String> lendingRules(String pod) {
    NetworkPolicy policy =
        client.network().v1().networkPolicies().inNamespace(NS).withName(pod).get();
    List<String> rules = new ArrayList<>();
    for (NetworkPolicyIngressRule rule : policy.getSpec().getIngress()) {
      if (onLendingPort(rule.getPorts())) {
        rule.getFrom().forEach(peer -> rules.add("from " + labelsOf(peer)));
      }
    }
    for (NetworkPolicyEgressRule rule : policy.getSpec().getEgress()) {
      if (onLendingPort(rule.getPorts())) {
        rule.getTo().forEach(peer -> rules.add("to " + labelsOf(peer)));
      }
    }
    return rules;
  }

  private static boolean onLendingPort(List<NetworkPolicyPort> ports) {
    return ports.stream()
        .anyMatch(port ->
            port.getPort() != null
                && Integer.valueOf(Renderer.LENDING_PORT).equals(port.getPort().getIntVal()));
  }

  private static String labelsOf(NetworkPolicyPeer peer) {
    return new TreeMap<>(peer.getPodSelector().getMatchLabels()).toString();
  }

  /** The egress rule of a workforce-cost pod to hr-contracts' {@code version}. */
  private static String toLender(String version) {
    return "to {aisolate.dev/airlock=hr-contracts, aisolate.dev/role=airlock, aisolate.dev/version="
        + version
        + "}";
  }

  /** The egress rule of a workforce-cost pod to archive's {@code version}. */
  private static String toArchive(String version) {
    return "to {aisolate.dev/airlock=archive, aisolate.dev/role=airlock, aisolate.dev/version="
        + version
        + "}";
  }

  /** The borrowed.json of a workforce-cost version that borrows from hr-contracts alone. */
  private static String borrowedFrom(String version, String secret, String... tools) {
    return "{\"from\":[" + borrowedEntry(LENDER, version, secret, List.of(tools)) + "]}";
  }

  /** One entry of a borrowed.json, a lender of hr whose lending version is a chat version. */
  private static String borrowedEntry(
      String lender, String version, String secret, List<String> tools) {
    return borrowedEntry("hr", lender, version, Borrowed.AIRLOCK, secret, tools);
  }

  /**
   * One entry of a borrowed.json, a lender of {@code space} whose lending version is {@code kind}.
   */
  private static String borrowedEntry(
      String space, String lender, String version, String kind, String secret, List<String> tools) {
    return "{\"space\":\""
        + space
        + "\",\"airlock\":\""
        + lender
        + "\",\"version\":\""
        + version
        + "\",\"kind\":\""
        + kind
        + "\",\"url\":\"http://"
        + Renderer.airlockPodName(space, lender, version)
        + ":8082/lending/mcp\",\"secret\":\""
        + secret
        + "\",\"tools\":["
        + tools.stream().map(tool -> "\"" + tool + "\"").collect(Collectors.joining(","))
        + "]}";
  }

  private static OwnerReference ownedBy(String airlock, String uid) {
    return new OwnerReferenceBuilder()
        .withApiVersion("aisolate.dev/v1")
        .withKind("Airlock")
        .withName(airlock)
        .withUid(uid)
        .withController(true)
        .build();
  }

  /** Computed here, not by the controller's helper: the pod compares with this very hash. */
  private static String sha256(String secret) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(secret.getBytes(StandardCharsets.US_ASCII)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String decode(String data) {
    return new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8);
  }

  private Airlock airlock(String name) {
    return client.resources(Airlock.class).inNamespace(NS).withName(name).get();
  }

  private AirlockVersion version(String name) {
    return client.resources(AirlockVersion.class).inNamespace(NS).withName(name).get();
  }

  @SuppressWarnings("unchecked")
  private static <R extends HasMetadata> Context<R> context() {
    return mock(Context.class);
  }
}
