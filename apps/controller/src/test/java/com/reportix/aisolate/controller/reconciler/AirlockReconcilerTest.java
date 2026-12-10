package com.reportix.aisolate.controller.reconciler;

import static com.reportix.aisolate.controller.support.TestResources.FIXTURES;
import static com.reportix.aisolate.controller.support.TestResources.NS;
import static com.reportix.aisolate.controller.support.TestResources.airlockIn;
import static com.reportix.aisolate.controller.support.TestResources.chatVersion;
import static com.reportix.aisolate.controller.support.TestResources.withLending;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.SpaceDocument;
import com.reportix.aisolate.controller.api.v1.Airlock;
import com.reportix.aisolate.controller.api.v1.ResourceStatus;
import com.reportix.aisolate.controller.api.v1.Space;
import com.reportix.aisolate.controller.reconciler.airlock.AirlockReconciler;
import com.reportix.aisolate.controller.render.Renderer;
import com.reportix.aisolate.controller.support.TestResources;
import com.reportix.aisolate.controller.support.TestSettings;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.http.RecordedRequest;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The airlock reconciler reports its space's release and keeps the secret of each lending of its
 * own that holds; it writes nothing else, except that it sweeps the pod pair an airlock ran by
 * itself before versions.
 */
@EnableKubernetesMockClient(crud = true)
class AirlockReconcilerTest {

  private static final String LENDER = "hr-contracts";
  private static final String BORROWER = "workforce-cost";
  private static final String BUDGET = "budget";
  private static final String TO_BORROWER = "lending.hr-contracts.workforce-cost";
  private static final String TO_BUDGET = "lending.hr-contracts.budget";
  private static final String SECRET = "[A-Za-z0-9_-]{43}";

  KubernetesClient client;
  KubernetesMockServer server;
  private AirlockReconciler reconciler;

  /** How many of the server's requests {@link #received} has handed out. */
  private int read;

  @BeforeEach
  void reconciler() {
    reconciler =
        new AirlockReconciler(
            new Releases(
                client,
                new Renderer(TestSettings.SETTINGS),
                NS,
                Releases.BY_UPDATE,
                TestSettings.SETTINGS));
  }

  @Test
  void givenValidRelease_whenReconciled_thenReadyAtTheReleaseRevisionAndNothingApplied() {
    // Arrange
    TestResources.applyFixtures(client);

    // Act
    UpdateControl<Airlock> control = reconciler.reconcile(get("hr-assistant"), context());

    // Assert
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.READY);
    assertThat(status.revision()).isEqualTo(FIXTURES.revision());
    assertThat(client.apps().deployments().inNamespace(NS).list().getItems()).isEmpty();
    assertThat(client.configMaps().inNamespace(NS).list().getItems()).isEmpty();
  }

  @Test
  void givenItsLlmNamesAnUnknownProvider_whenReconciled_thenInvalidNamingIt() {
    // Arrange
    TestResources.applyFixtures(client);
    TestResources.updateAirlock(
        client,
        "founders-finance",
        s ->
            TestResources.withLlms(
                s,
                List.of(new Llm("gemma", "gpt", "http://host.minikube.internal:11434", "gemma3"))));

    // Act
    UpdateControl<Airlock> control = reconciler.reconcile(get("founders-finance"), context());

    // Assert
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.INVALID);
    assertThat(status.problems())
        .singleElement()
        .satisfies(p ->
            assertThat(p)
                .contains("spec.llms[0].provider gpt is not one of [ollama, openai, bedrock]"));
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "founders-finance, AirlockVersion founders-finance-v1 is held back",
    "hr-assistant, ''"
  })
  void givenOneVersionInvalid_whenItsAirlockReconciled_thenReadyNamingItThereOnly(
      String airlock, String heldBack) {
    // Arrange
    TestResources.applyFixtures(client);
    TestResources.breakJarDigest(client, "founders-finance-v1");

    // Act
    UpdateControl<Airlock> control = reconciler.reconcile(get(airlock), context());

    // Assert: the sibling airlock is not told about another airlock's version
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.READY);
    if (heldBack.isEmpty()) {
      assertThat(status.problems()).isEmpty();
    } else {
      assertThat(status.problems()).singleElement().asString().startsWith(heldBack);
    }
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "a Space that does not exist, its Space hr-acme does not exist",
    "no spec, spec.space is required"
  })
  void givenItNamesNoExistingSpace_whenReconciled_thenPendingOrphaned(
      String names, String problem) {
    // Arrange
    Airlock airlock = TestResources.airlocks().getFirst();
    if (names.equals("no spec")) {
      airlock.setSpec(null);
    }
    client.resource(airlock).create();

    // Act
    UpdateControl<Airlock> control = reconciler.reconcile(get("hr-assistant"), context());

    // Assert
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.PENDING);
    assertThat(status.problems()).containsExactly(problem);
  }

  @Test
  void givenObjectsOfThePreVersionPodPair_whenReconciled_thenOnlyWhatTheAirlockOwnsIsSwept() {
    // Arrange: an install upgraded keeps the pair the airlock itself owned; a version's ConfigMap
    // and a sibling's stay
    TestResources.applyFixtures(client);
    client.resource(ownedBy("Airlock", "hr-assistant", "hr-acme-hr-assistant-config")).create();
    client
        .resource(ownedBy("AirlockVersion", "hr-assistant-v1", "hr-acme-hr-assistant-v1-config"))
        .create();
    client
        .resource(ownedBy("Airlock", "founders-finance", "hr-acme-founders-finance-config"))
        .create();

    // Act
    reconciler.reconcile(get("hr-assistant"), context());

    // Assert
    assertThat(client.configMaps().inNamespace(NS).list().getItems())
        .extracting(m -> m.getMetadata().getName())
        .containsExactlyInAnyOrder(
            "hr-acme-hr-assistant-v1-config", "hr-acme-founders-finance-config");
  }

  @Test
  void
      givenALendingThatHolds_whenItsAirlockReconciled_thenOneSecretOfItsOwnWithA43CharacterValue() {
    // Arrange
    applyLendingFixtures(lending("v2", entry("planning", BORROWER, "read_headcount")));
    Airlock lender = get(LENDER);

    // Act
    UpdateControl<Airlock> control = reconciler.reconcile(lender, context());

    // Assert: owned by this Airlock alone, so the cluster deletes it with the Airlock
    assertThat(secretNames()).containsExactly(TO_BORROWER);
    Secret secret = secret(TO_BORROWER);
    assertThat(secret.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> {
          assertThat(owner.getKind()).isEqualTo("Airlock");
          assertThat(owner.getName()).isEqualTo(LENDER);
          assertThat(owner.getUid()).isNotNull().isEqualTo(lender.getMetadata().getUid());
          assertThat(owner.getController()).isTrue();
        });
    assertThat(valueOf(secret)).matches(SECRET);
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.READY);
    assertThat(status.problems()).isEmpty();
  }

  @Test
  void givenTheSameLending_whenReconciledAgain_thenTheSecretIsTheSameObjectAndValue()
      throws InterruptedException {
    // Arrange
    applyLendingFixtures(lending("v2", entry("planning", BORROWER, "read_headcount")));
    reconciler.reconcile(get(LENDER), context());
    Secret first = secret(TO_BORROWER);
    received();

    // Act
    reconciler.reconcile(get(LENDER), context());

    // Assert: not written at all, so no event reaches either airlock's versions. The requests say
    // it: the mock API server, as the API server, keeps the resourceVersion of a write that
    // changes nothing
    assertThat(received())
        .contains("GET /api/v1/namespaces/" + NS + "/secrets/" + TO_BORROWER)
        .allMatch(request -> request.startsWith("GET "));
    Secret second = secret(TO_BORROWER);
    assertThat(second.getMetadata().getUid()).isEqualTo(first.getMetadata().getUid());
    assertThat(second.getMetadata().getResourceVersion())
        .isEqualTo(first.getMetadata().getResourceVersion());
    assertThat(valueOf(second)).isEqualTo(valueOf(first));
  }

  @Test
  void givenAnEntryRemoved_whenReconciled_thenItsSecretIsGoneAndTheOthersStay() {
    // Arrange
    applyLendingFixtures(
        lending(
            "v2",
            entry("planning", BORROWER, "read_headcount"),
            entry("finance", BUDGET, "read_headcount")));
    reconciler.reconcile(get(LENDER), context());
    Secret budget = secret(TO_BUDGET);
    updateLending(lending("v2", entry("finance", BUDGET, "read_headcount")));

    // Act
    reconciler.reconcile(get(LENDER), context());

    // Assert: the other lending untouched
    assertThat(secretNames()).containsExactly(TO_BUDGET);
    assertThat(secret(TO_BUDGET).getMetadata().getResourceVersion())
        .isEqualTo(budget.getMetadata().getResourceVersion());
    assertThat(valueOf(secret(TO_BUDGET))).isEqualTo(valueOf(budget));
  }

  @Test
  void givenAWriteThatIsRefused_whenReconciled_thenAWithdrawnLendingsSecretIsStillGone() {
    // Arrange: workforce-cost withdrawn and cost-budget added in one change, and the API refusing
    // the create of cost-budget's Secret as a quota on Secrets would
    applyLendingFixtures(
        lending(
            "v2",
            entry("planning", BORROWER, "read_headcount"),
            entry("finance", BUDGET, "read_headcount")));
    client.resource(TestResources.airlock("cost-budget", airlockIn("finance"))).create();
    reconciler.reconcile(get(LENDER), context());
    Secret budget = secret(TO_BUDGET);
    updateLending(
        lending(
            "v2",
            entry("finance", BUDGET, "read_headcount"),
            entry("finance", "cost-budget", "read_headcount")));
    server
        .expect()
        .post()
        .withPath("/api/v1/namespaces/" + NS + "/secrets")
        .andReturn(
            403,
            new StatusBuilder()
                .withCode(403)
                .withReason("Forbidden")
                .withMessage(
                    "secrets \"lending.hr-contracts.cost-budget\" is forbidden: exceeded quota")
                .build())
        .once();

    // Act
    Throwable refused = catchThrowable(() -> reconciler.reconcile(get(LENDER), context()));

    // Assert: the pass fails as any refused write does, and the withdrawal did not wait on it
    assertThat(refused).isInstanceOf(KubernetesClientException.class);
    assertThat(secretNames()).containsExactly(TO_BUDGET);
    assertThat(secret(TO_BUDGET).getMetadata().getResourceVersion())
        .isEqualTo(budget.getMetadata().getResourceVersion());
    assertThat(valueOf(secret(TO_BUDGET))).isEqualTo(valueOf(budget));
  }

  @Test
  void givenAnEntryRemovedAndAddedAgain_whenReconciledEachTime_thenTheSecondValueDiffers() {
    // Arrange
    AirlockDocument.Lending lends = lending("v2", entry("planning", BORROWER, "read_headcount"));
    applyLendingFixtures(lends);
    reconciler.reconcile(get(LENDER), context());
    String first = valueOf(secret(TO_BORROWER));

    // Act
    updateLending(new AirlockDocument.Lending("v2", List.of()));
    reconciler.reconcile(get(LENDER), context());
    Secret removed = secret(TO_BORROWER);
    updateLending(lends);
    reconciler.reconcile(get(LENDER), context());

    // Assert: a lending made anew is a new secret, so a borrower once removed holds none of it
    assertThat(removed).isNull();
    assertThat(valueOf(secret(TO_BORROWER))).matches(SECRET).isNotEqualTo(first);
  }

  @Test
  void givenAnEntrysToolsChange_whenReconciled_thenTheValueStaysAndTheJsonFollows() {
    // Arrange
    applyLendingFixtures(lending("v2", entry("planning", BORROWER, "read_headcount")));
    reconciler.reconcile(get(LENDER), context());
    String first = valueOf(secret(TO_BORROWER));
    updateLending(lending("v2", entry("planning", BORROWER, "read_headcount", "read_vacancies")));

    // Act
    reconciler.reconcile(get(LENDER), context());

    // Assert
    Secret secret = secret(TO_BORROWER);
    assertThat(valueOf(secret)).isEqualTo(first);
    assertThat(jsonOf(secret))
        .isEqualTo(
            "{\"lender\":{\"space\":\"hr\",\"airlock\":\"hr-contracts\",\"version\":\"v2\","
                + "\"kind\":\"airlock\"},"
                + "\"borrower\":{\"space\":\"planning\",\"airlock\":\"workforce-cost\"},"
                + "\"tools\":[\"read_headcount\",\"read_vacancies\"]}");
  }

  @Test
  void givenTheLendingVersionMoves_whenReconciled_thenTheValueStaysAndTheJsonNamesTheNewVersion() {
    // Arrange: v1 and v2 both serve read_headcount
    applyLendingFixtures(lending("v1", entry("planning", BORROWER, "read_headcount")));
    reconciler.reconcile(get(LENDER), context());
    String first = valueOf(secret(TO_BORROWER));
    updateLending(lending("v2", entry("planning", BORROWER, "read_headcount")));

    // Act
    reconciler.reconcile(get(LENDER), context());

    // Assert: the lending moves, it is not made anew
    Secret secret = secret(TO_BORROWER);
    assertThat(valueOf(secret)).isEqualTo(first);
    assertThat(jsonOf(secret))
        .isEqualTo(
            "{\"lender\":{\"space\":\"hr\",\"airlock\":\"hr-contracts\",\"version\":\"v2\","
                + "\"kind\":\"airlock\"},"
                + "\"borrower\":{\"space\":\"planning\",\"airlock\":\"workforce-cost\"},"
                + "\"tools\":[\"read_headcount\"]}");
  }

  @Test
  void givenTheLendingVersionBecomesADraft_whenReconciled_thenEverySecretOfItsLendingsIsGone() {
    // Arrange
    applyLendingFixtures(
        lending(
            "v2",
            entry("planning", BORROWER, "read_headcount"),
            entry("finance", BUDGET, "read_headcount")));
    reconciler.reconcile(get(LENDER), context());
    String toBorrower = valueOf(secret(TO_BORROWER));
    String toBudget = valueOf(secret(TO_BUDGET));

    // Act: a draft, then no draft again
    TestResources.updateVersion(
        client,
        "hr-contracts-v2",
        s ->
            TestResources.withDraft(
                s, new AirlockVersionDocument.Draft(List.of("tester@example.com"))));
    UpdateControl<Airlock> control = reconciler.reconcile(get(LENDER), context());
    List<String> whileDraft = secretNames();
    TestResources.updateVersion(client, "hr-contracts-v2", s -> TestResources.withDraft(s, null));
    reconciler.reconcile(get(LENDER), context());

    // Assert: a draft answers its testers alone; started again, each lending is made anew
    assertThat(whileDraft).isEmpty();
    assertThat(control.getResource().orElseThrow().getStatus().phase())
        .isEqualTo(ResourceStatus.READY);
    assertThat(secretNames()).containsExactlyInAnyOrder(TO_BORROWER, TO_BUDGET);
    assertThat(valueOf(secret(TO_BORROWER))).matches(SECRET).isNotEqualTo(toBorrower);
    assertThat(valueOf(secret(TO_BUDGET))).matches(SECRET).isNotEqualTo(toBudget);
  }

  @Test
  void givenTheBorrowingAirlockIsDeleted_whenReconciled_thenItsSecretIsGone() {
    // Arrange
    applyLendingFixtures(
        lending(
            "v2",
            entry("planning", BORROWER, "read_headcount"),
            entry("finance", BUDGET, "read_headcount")));
    reconciler.reconcile(get(LENDER), context());
    client.resources(Airlock.class).inNamespace(NS).withName(BORROWER).delete();

    // Act
    reconciler.reconcile(get(LENDER), context());

    // Assert
    assertThat(secretNames()).containsExactly(TO_BUDGET);
  }

  @Test
  void givenTheLendersReleaseInvalid_whenReconciled_thenEverySecretOfItsLendingsIsGone() {
    // Arrange: a blank role refuses the whole space of hr
    applyLendingFixtures(
        lending(
            "v2",
            entry("planning", BORROWER, "read_headcount"),
            entry("finance", BUDGET, "read_headcount")));
    reconciler.reconcile(get(LENDER), context());
    List<String> whileValid = secretNames();
    Space hr = client.resources(Space.class).inNamespace(NS).withName("hr").get();
    hr.setSpec(
        new SpaceDocument.Spec(null, null, new SpaceDocument.Access(List.of(" ")), null, null));
    client.resource(hr).update();

    // Act
    UpdateControl<Airlock> control = reconciler.reconcile(get(LENDER), context());

    // Assert: an airlock its release does not serve lends nothing, and says why as today
    assertThat(whileValid).containsExactlyInAnyOrder(TO_BORROWER, TO_BUDGET);
    assertThat(secretNames()).isEmpty();
    assertThat(control.getResource().orElseThrow().getStatus().phase())
        .isEqualTo(ResourceStatus.INVALID);
  }

  @Test
  void
      givenASecretOfThatNameOwnedByAnEarlierAirlockOfTheSameName_whenReconciled_thenANewValueReplacesIt() {
    // Arrange: the Airlock deleted and made again before the cluster collected its Secret
    AirlockDocument.Lending lends = lending("v2", entry("planning", BORROWER, "read_headcount"));
    applyLendingFixtures(lends);
    Airlock earlier = get(LENDER);
    reconciler.reconcile(earlier, context());
    String first = valueOf(secret(TO_BORROWER));
    client.resources(Airlock.class).inNamespace(NS).withName(LENDER).delete();
    client.resource(TestResources.airlock(LENDER, withLending(airlockIn("hr"), lends))).create();
    Airlock again = get(LENDER);

    // Act
    reconciler.reconcile(again, context());

    // Assert: the mock API server gives each its own uid, as the API server does
    assertThat(again.getMetadata().getUid()).isNotEqualTo(earlier.getMetadata().getUid());
    Secret secret = secret(TO_BORROWER);
    assertThat(secret.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> assertThat(owner.getUid()).isEqualTo(again.getMetadata().getUid()));
    assertThat(valueOf(secret)).matches(SECRET).isNotEqualTo(first);
  }

  @Test
  void givenAValueCutShortByHand_whenReconciled_thenANewValueReplacesIt() {
    // Arrange
    applyLendingFixtures(lending("v2", entry("planning", BORROWER, "read_headcount")));
    reconciler.reconcile(get(LENDER), context());
    Secret edited = secret(TO_BORROWER);
    String cut = valueOf(edited).substring(0, 42);
    edited.getData().put("secret", encode(cut));
    client.resource(edited).update();

    // Act
    reconciler.reconcile(get(LENDER), context());

    // Assert: a value of the wrong shape is never sent on, nor hashed for the lending pod
    assertThat(valueOf(secret(TO_BORROWER))).matches(SECRET).doesNotStartWith(cut);
  }

  @Test
  void givenTwoPairsOfIdsThatJoinAlike_whenReconciled_thenTwoSecretsWithTheirOwnValues() {
    // Arrange: workforce-cost lending to budget, and workforce lending to cost-budget: joined by a
    // hyphen, both read workforce-cost-budget
    applyLendingFixtures(null);
    client
        .resource(
            TestResources.version(
                "workforce-cost-v1", chatVersion(BORROWER, "v1", List.of("estimate_cost"))))
        .create();
    client
        .resource(
            TestResources.version(
                "workforce-v1", chatVersion("workforce", "v1", List.of("estimate_cost"))))
        .create();
    TestResources.updateAirlock(
        client,
        BORROWER,
        s -> withLending(s, lending("v1", entry("finance", BUDGET, "estimate_cost"))));
    client
        .resource(
            TestResources.airlock(
                "workforce",
                withLending(
                    airlockIn("planning"),
                    lending("v1", entry("finance", "cost-budget", "estimate_cost")))))
        .create();
    client.resource(TestResources.airlock("cost-budget", airlockIn("finance"))).create();

    // Act
    reconciler.reconcile(get(BORROWER), context());
    reconciler.reconcile(get("workforce"), context());

    // Assert
    assertThat(secretNames())
        .containsExactlyInAnyOrder(
            "lending.workforce-cost.budget", "lending.workforce.cost-budget");
    Secret first = secret("lending.workforce-cost.budget");
    Secret second = secret("lending.workforce.cost-budget");
    assertThat(first.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> assertThat(owner.getName()).isEqualTo(BORROWER));
    assertThat(second.getMetadata().getOwnerReferences())
        .singleElement()
        .satisfies(owner -> assertThat(owner.getName()).isEqualTo("workforce"));
    assertThat(valueOf(first)).isNotEqualTo(valueOf(second));
  }

  @Test
  void givenALendingThatDoesNotHold_whenReconciled_thenReadyWithTheNoteInItsProblems() {
    // Arrange: budget is finance's, not planning's; v1 held back, to show the order
    applyLendingFixtures(lending("v2", entry("planning", BUDGET, "read_headcount")));
    TestResources.breakJarDigest(client, "hr-contracts-v1");

    // Act
    UpdateControl<Airlock> control = reconciler.reconcile(get(LENDER), context());

    // Assert: stale, not wrong: the lending team is told, and its airlock keeps serving
    ResourceStatus status = control.getResource().orElseThrow().getStatus();
    assertThat(status.phase()).isEqualTo(ResourceStatus.READY);
    assertThat(status.problems())
        .containsExactly(
            "AirlockVersion hr-contracts-v1 is held back: " + Releases.HELD_BACK,
            "Airlock hr-contracts: spec.lending.to[0]: no airlock budget in space planning: it"
                + " lends to nobody");
    assertThat(secretNames()).isEmpty();
  }

  /**
   * The Global; the spaces hr, planning and finance; hr-contracts in hr, lending {@code lending},
   * with v1 and v2 both serving read_headcount; workforce-cost in planning and budget in finance.
   */
  private void applyLendingFixtures(AirlockDocument.Lending lending) {
    client.resource(TestResources.global()).create();
    Stream.of("hr", "planning", "finance")
        .forEach(space -> client.resource(TestResources.space(space)).create());
    client
        .resource(
            TestResources.version(
                "hr-contracts-v1",
                chatVersion(LENDER, "v1", List.of("read_headcount", "read_payroll"))))
        .create();
    client
        .resource(
            TestResources.version(
                "hr-contracts-v2",
                chatVersion(LENDER, "v2", List.of("read_headcount", "read_vacancies"))))
        .create();
    client.resource(TestResources.airlock(LENDER, withLending(airlockIn("hr"), lending))).create();
    client.resource(TestResources.airlock(BORROWER, airlockIn("planning"))).create();
    client.resource(TestResources.airlock(BUDGET, airlockIn("finance"))).create();
  }

  private void updateLending(AirlockDocument.Lending lending) {
    TestResources.updateAirlock(client, LENDER, s -> withLending(s, lending));
  }

  private static AirlockDocument.Lending lending(String version, AirlockDocument.Borrower... to) {
    return new AirlockDocument.Lending(version, List.of(to));
  }

  private static AirlockDocument.Borrower entry(String space, String airlock, String... tools) {
    return new AirlockDocument.Borrower(space, airlock, List.of(tools));
  }

  /** Every Secret of the namespace: the airlock reconciler writes none but its lendings'. */
  private List<String> secretNames() {
    return client.secrets().inNamespace(NS).list().getItems().stream()
        .map(s -> s.getMetadata().getName())
        .toList();
  }

  private Secret secret(String name) {
    return client.secrets().inNamespace(NS).withName(name).get();
  }

  /** The requests the cluster received since the last call, each as its method and path. */
  private List<String> received() throws InterruptedException {
    List<String> requests = new ArrayList<>();
    for (int count = server.getRequestCount(); read < count; read++) {
      RecordedRequest request = server.takeRequest();
      requests.add(request.getMethod() + " " + request.getPath());
    }
    return requests;
  }

  private static String valueOf(Secret secret) {
    return decode(secret.getData().get("secret"));
  }

  private static String jsonOf(Secret secret) {
    return decode(secret.getData().get("lending"));
  }

  private static String decode(String data) {
    return new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8);
  }

  private static String encode(String text) {
    return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
  }

  private static ConfigMap ownedBy(String kind, String owner, String name) {
    String airlock = kind.equals("Airlock") ? owner : owner.replaceAll("-v\\d+$", "");
    return new ConfigMapBuilder()
        .withNewMetadata()
        .withName(name)
        .withNamespace(NS)
        .withLabels(Map.of(Renderer.MANAGED_BY, "controller", Renderer.AIRLOCK, airlock))
        .addNewOwnerReference()
        .withApiVersion("aisolate.dev/v1")
        .withKind(kind)
        .withName(owner)
        .withUid("uid-" + owner)
        .endOwnerReference()
        .endMetadata()
        .build();
  }

  @SuppressWarnings("unchecked")
  private static Context<Airlock> context() {
    return mock(Context.class);
  }

  private Airlock get(String name) {
    return client.resources(Airlock.class).inNamespace(NS).withName(name).get();
  }
}
