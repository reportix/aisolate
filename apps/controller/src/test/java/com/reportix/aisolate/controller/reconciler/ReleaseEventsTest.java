package com.reportix.aisolate.controller.reconciler;

import static com.reportix.aisolate.controller.support.TestResources.chatVersion;
import static com.reportix.aisolate.controller.support.TestResources.version;
import static com.reportix.aisolate.controller.support.TestResources.withLending;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.SpaceDocument;
import com.reportix.aisolate.controller.api.v1.Airlock;
import com.reportix.aisolate.controller.api.v1.AirlockVersion;
import com.reportix.aisolate.controller.api.v1.Space;
import com.reportix.aisolate.controller.reconciler.airlock.AirlockReconciler;
import com.reportix.aisolate.controller.reconciler.airlockversion.AirlockVersionReconciler;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder;
import io.javaoperatorsdk.operator.api.config.informer.InformerEventSourceConfiguration;
import io.javaoperatorsdk.operator.api.reconciler.EventSourceContext;
import io.javaoperatorsdk.operator.processing.event.ResourceID;
import io.javaoperatorsdk.operator.processing.event.source.EventSource;
import io.javaoperatorsdk.operator.processing.event.source.IndexerResourceCache;
import io.javaoperatorsdk.operator.processing.event.source.informer.InformerEventSource;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A status patch bumps no generation; a Deployment's status must still reach its airlock. A
 * document change reaches the airlocks of its own space, not every airlock. A lending reaches both
 * of its airlocks: a borrower's change its lenders, a lender's change its borrowers' versions, and
 * a lending Secret's change its owner and the versions of both; and both reconcilers register the
 * sources that carry those changes.
 */
class ReleaseEventsTest {

  private static final String NS = "aisolate";

  private static final List<Airlock> AIRLOCKS =
      List.of(
          airlockIn("hr-assistant", "hr"),
          airlockIn("hr-payroll", "hr"),
          airlockIn("fin-reports", "fin"),
          airlockWithoutSpec("draft"));

  /**
   * Two airlocks lend, one of them to two borrowers, the second named in a space it is not in; one
   * names no airlock in its entry, which the loader refuses and the cache may still hold for a
   * moment.
   */
  private static final List<Airlock> LENDING_AIRLOCKS =
      List.of(
          lends(
              "hr-contracts",
              "hr",
              borrower("planning", "workforce-cost"),
              borrower("planning", "budget")),
          lends("hr-assistant", "hr", borrower("finance", "budget")),
          lends("cost-budget", "finance", borrower("planning", null)),
          airlockIn("workforce-cost", "planning"),
          airlockIn("budget", "finance"),
          airlockWithoutSpec("draft"));

  private static final List<AirlockVersion> VERSIONS =
      List.of(
          versionOf("hr-contracts", "v1"),
          versionOf("hr-contracts", "v2"),
          versionOf("hr-assistant", "v1"),
          versionOf("workforce-cost", "v1"),
          versionOf("budget", "v1"),
          versionOf("cost-budget", "v1"),
          versionOf("draft", "v1"),
          versionWithoutSpec("unnamed-v1"));

  @ParameterizedTest
  @CsvSource(
      value = {"1, 1, false", "1, 2, true", "null, 1, true"},
      nullValues = "null")
  void givenTwoStatesOfADocument_whenFiltered_thenOnlyAGenerationChangeIsAnEvent(
      Long before, Long after, boolean event) {
    // Arrange
    Airlock old = new Airlock();
    old.setMetadata(new ObjectMetaBuilder().withName("a").withGeneration(before).build());
    Airlock now = new Airlock();
    now.setMetadata(new ObjectMetaBuilder().withName("a").withGeneration(after).build());

    // Act
    boolean changed = ReleaseEvents.generationChanged(old, now);

    // Assert
    assertThat(changed).isEqualTo(event);
  }

  @Test
  void givenDeploymentOwnedByAnAirlock_whenMapped_thenItsAirlockAndNoUpdateFilter() {
    // Arrange
    Deployment deployment =
        new DeploymentBuilder()
            .withNewMetadata()
            .withName("hr-acme-hr-assistant-airlock")
            .withNamespace("aisolate")
            .addNewOwnerReference()
            .withApiVersion("aisolate.dev/v1")
            .withKind("Airlock")
            .withName("hr-assistant")
            .withUid("uid-hr")
            .endOwnerReference()
            .endMetadata()
            .build();

    // Act
    InformerEventSourceConfiguration<Deployment> owned =
        ReleaseEvents.configureOwned(Deployment.class, Airlock.class);

    // Assert: every update counts, a status change included
    assertThat(owned.getSecondaryToPrimaryMapper().toPrimaryResourceIDs(deployment))
        .containsExactly(new ResourceID("hr-assistant", "aisolate"));
    assertThat(owned.getInformerConfig().getOnUpdateFilter()).isNull();
  }

  @Test
  void givenSpaceChanged_whenMapped_thenOnlyItsAirlocks() {
    // Arrange
    InformerEventSourceConfiguration<Space> source =
        ReleaseEvents.configureKeyed(
            Space.class,
            Airlock.class,
            s -> s.getMetadata().getName(),
            ReleaseEvents::spaceNamedBy,
            AIRLOCKS::stream);

    // Act
    var airlocks = source.getSecondaryToPrimaryMapper().toPrimaryResourceIDs(space("hr"));

    // Assert: the namespace travels with the id, the other spaces' airlocks are not woken
    assertThat(airlocks)
        .containsExactlyInAnyOrder(
            new ResourceID("hr-assistant", NS), new ResourceID("hr-payroll", NS));
  }

  @Test
  void givenAirlockWithoutSpec_whenMapped_thenNothing() {
    // Arrange
    InformerEventSourceConfiguration<Airlock> source =
        ReleaseEvents.configureKeyed(
            Airlock.class,
            Airlock.class,
            ReleaseEvents::spaceNamedBy,
            ReleaseEvents::spaceNamedBy,
            AIRLOCKS::stream);
    InformerEventSourceConfiguration<Airlock> ofItsSpace =
        ReleaseEvents.configureOneNamed(Airlock.class, Space.class, ReleaseEvents::spaceNamedBy);

    // Act
    var airlocks =
        source.getSecondaryToPrimaryMapper().toPrimaryResourceIDs(airlockWithoutSpec("x"));
    var spaces =
        ofItsSpace.getSecondaryToPrimaryMapper().toPrimaryResourceIDs(airlockWithoutSpec("x"));

    // Assert: no space named, no primary; an airlock in the cache with no spec matches nothing
    assertThat(airlocks).isEmpty();
    assertThat(spaces).isEmpty();
    assertThat(ReleaseEvents.keyedBy(null, ReleaseEvents::spaceNamedBy, AIRLOCKS.stream()))
        .isEmpty();
    assertThat(
            ReleaseEvents.keyedBy(
                "hr", ReleaseEvents::spaceNamedBy, Stream.of(airlockWithoutSpec("draft"))))
        .isEmpty();
  }

  @Test
  void givenAirlockChanged_whenMappedForSpaces_thenItsSpace() {
    // Arrange
    InformerEventSourceConfiguration<Airlock> source =
        ReleaseEvents.configureOneNamed(Airlock.class, Space.class, ReleaseEvents::spaceNamedBy);

    // Act
    var spaces =
        source.getSecondaryToPrimaryMapper().toPrimaryResourceIDs(airlockIn("hr-assistant", "hr"));

    // Assert
    assertThat(spaces).containsExactly(new ResourceID("hr", NS));
  }

  @Test
  void givenAnyMapper_whenOnlyStatusChanged_thenNoEvent() {
    // Arrange
    Space before = space("hr");
    before.getMetadata().setGeneration(3L);
    Space statusOnly = space("hr");
    statusOnly.getMetadata().setGeneration(3L);
    Space edited = space("hr");
    edited.getMetadata().setGeneration(4L);
    InformerEventSourceConfiguration<Space> airlocksOfSpace =
        ReleaseEvents.configureKeyed(
            Space.class,
            Airlock.class,
            s -> s.getMetadata().getName(),
            ReleaseEvents::spaceNamedBy,
            AIRLOCKS::stream);
    InformerEventSourceConfiguration<Space> spaceOf =
        ReleaseEvents.configureOneNamed(Space.class, Space.class, s -> s.getMetadata().getName());

    Airlock lenderBefore = lends("hr-contracts", "hr", borrower("planning", "workforce-cost"));
    lenderBefore.getMetadata().setGeneration(3L);
    Airlock lenderStatusOnly = lends("hr-contracts", "hr", borrower("planning", "workforce-cost"));
    lenderStatusOnly.getMetadata().setGeneration(3L);
    Airlock lendingEdited = lends("hr-contracts", "hr", borrower("planning", "workforce-cost"));
    lendingEdited.getMetadata().setGeneration(4L);
    InformerEventSourceConfiguration<Airlock> lenders =
        ReleaseEvents.configureLenders(LENDING_AIRLOCKS::stream);
    InformerEventSourceConfiguration<Airlock> airlockAndItsBorrowers =
        ReleaseEvents.configureAirlockAndItsBorrowers(VERSIONS::stream);

    // Act + Assert: like every document source, only a new generation is an event
    for (var source : List.of(airlocksOfSpace, spaceOf)) {
      assertThat(source.getInformerConfig().getOnUpdateFilter().accept(statusOnly, before))
          .isFalse();
      assertThat(source.getInformerConfig().getOnUpdateFilter().accept(edited, before)).isTrue();
    }
    // A lending is the Airlock's spec, so its change is a new generation and passes
    for (var source : List.of(lenders, airlockAndItsBorrowers)) {
      assertThat(
              source.getInformerConfig().getOnUpdateFilter().accept(lenderStatusOnly, lenderBefore))
          .isFalse();
      assertThat(source.getInformerConfig().getOnUpdateFilter().accept(lendingEdited, lenderBefore))
          .isTrue();
    }
  }

  @ParameterizedTest
  @CsvSource(
      value = {
        "workforce-cost, planning, hr-contracts",
        // Out of the space its lender names: that lender still hears of it, and withdraws
        "workforce-cost, finance,  hr-contracts",
        "budget,         finance,  hr-contracts hr-assistant",
        "hr-contracts,   hr,       ''",
        "draft,          null,     ''"
      },
      nullValues = "null")
  void givenAnAirlockChanged_whenMappedForAirlocks_thenTheAirlocksThatLendToIt(
      String changed, String space, String lenders) {
    // Arrange
    InformerEventSourceConfiguration<Airlock> source =
        ReleaseEvents.configureLenders(LENDING_AIRLOCKS::stream);
    Airlock airlock = space == null ? airlockWithoutSpec(changed) : airlockIn(changed, space);

    // Act
    var woken = source.getSecondaryToPrimaryMapper().toPrimaryResourceIDs(airlock);

    // Assert: an airlock without a spec, without a block or naming none in an entry is no lender
    assertThat(woken).containsExactlyInAnyOrderElementsOf(ids(lenders));
  }

  @ParameterizedTest
  @CsvSource({
    "hr-contracts,   hr-contracts-v1 hr-contracts-v2 workforce-cost-v1 budget-v1",
    "workforce-cost, workforce-cost-v1",
    "cost-budget,    cost-budget-v1",
    "draft,          draft-v1"
  })
  void givenAnAirlockThatLends_whenMappedForVersions_thenItsOwnVersionsAndItsBorrowers(
      String changed, String versions) {
    // Arrange
    InformerEventSourceConfiguration<Airlock> source =
        ReleaseEvents.configureAirlockAndItsBorrowers(VERSIONS::stream);
    Airlock airlock =
        LENDING_AIRLOCKS.stream()
            .filter(a -> a.getMetadata().getName().equals(changed))
            .findFirst()
            .orElseThrow();

    // Act
    var woken = source.getSecondaryToPrimaryMapper().toPrimaryResourceIDs(airlock);

    // Assert: whatever space an entry names; no block, no spec or an entry naming none adds none
    assertThat(woken).containsExactlyInAnyOrderElementsOf(ids(versions));
  }

  static Stream<Arguments> lendingSecretsForVersions() {
    return Stream.of(
        arguments(
            named("labelled with both airlocks", lendingSecret("hr-contracts", "workforce-cost")),
            "hr-contracts-v1 hr-contracts-v2 workforce-cost-v1"),
        arguments(named("labelled with its role alone", lendingSecret(null, null)), ""),
        arguments(named("without labels", withoutLabels(lendingSecret(null, null))), ""));
  }

  @ParameterizedTest
  @MethodSource("lendingSecretsForVersions")
  void givenALendingSecret_whenMappedForVersions_thenTheVersionsOfBothAirlocks(
      Secret secret, String versions) {
    // Arrange
    InformerEventSourceConfiguration<Secret> source =
        ReleaseEvents.configureLendingSecretsOfVersions(VERSIONS::stream);

    // Act
    var woken = source.getSecondaryToPrimaryMapper().toPrimaryResourceIDs(secret);

    // Assert
    assertThat(woken).containsExactlyInAnyOrderElementsOf(ids(versions));
  }

  static Stream<Arguments> lendingSecretsForAirlocks() {
    return Stream.of(
        // Its owner hears, not the airlock its labels name, and writes the labels back
        arguments(
            named(
                "owned by its lender, its labels edited by hand",
                ownedBy("Airlock", "hr-contracts", lendingSecret("budget", "hr-assistant"))),
            "hr-contracts"),
        arguments(named("written by hand", lendingSecret("hr-contracts", "workforce-cost")), ""),
        arguments(
            named(
                "owned by a version",
                ownedBy(
                    "AirlockVersion",
                    "hr-contracts-v2",
                    lendingSecret("hr-contracts", "workforce-cost"))),
            ""));
  }

  @ParameterizedTest
  @MethodSource("lendingSecretsForAirlocks")
  void givenALendingSecret_whenMappedForAirlocks_thenItsOwner(Secret secret, String airlocks) {
    // Arrange
    InformerEventSourceConfiguration<Secret> source =
        ReleaseEvents.configureLendingSecretsOwned(Airlock.class);

    // Act
    var woken = source.getSecondaryToPrimaryMapper().toPrimaryResourceIDs(secret);

    // Assert
    assertThat(woken).containsExactlyInAnyOrderElementsOf(ids(airlocks));
  }

  @Test
  void givenTheSecretSources_whenConfigured_thenTheySelectTheLendingRoleAndFilterNoUpdate() {
    // Act
    List<InformerEventSourceConfiguration<Secret>> sources =
        List.of(
            ReleaseEvents.configureLendingSecretsOwned(Airlock.class),
            ReleaseEvents.configureLendingSecretsOfVersions(VERSIONS::stream));

    // Assert: no other Secret of the namespace enters the cache, and a Secret has no generation,
    // so every update of one is an event
    for (var source : sources) {
      assertThat(source.getInformerConfig().getLabelSelector())
          .isEqualTo("aisolate.dev/role=lending");
      assertThat(source.getInformerConfig().getOnUpdateFilter()).isNull();
      assertThat(source.getInformerConfig().inheritsNamespacesFromController()).isTrue();
    }
  }

  @Test
  void
      givenTheAirlockReconciler_whenItsEventSourcesArePrepared_thenTheLendingSourcesAreAmongThem() {
    // Arrange: workforce-cost borrows from hr-contracts, which owns that lending's Secret
    EventSourceContext<Airlock> context = contextOf(Airlock.class, LENDING_AIRLOCKS);
    Airlock borrower = airlockIn("workforce-cost", "planning");
    Secret secret =
        ownedBy("Airlock", "hr-contracts", lendingSecret("hr-contracts", "workforce-cost"));

    // Act
    List<EventSource<?, Airlock>> sources =
        new AirlockReconciler(null).prepareEventSources(context);

    // Assert: beside the source keyed by space, one wakes a borrower's lenders, whatever space
    // they are in; a lending Secret wakes its owner, its one writer
    assertThat(mapped(sources, Airlock.class, borrower))
        .containsExactlyInAnyOrder(idSet("workforce-cost"), idSet("hr-contracts"));
    assertThat(mapped(sources, Secret.class, secret)).containsExactly(idSet("hr-contracts"));
  }

  @Test
  void
      givenTheAirlockVersionReconciler_whenItsEventSourcesArePrepared_thenTheLendingSourcesAreAmongThem() {
    // Arrange: hr-contracts lends to workforce-cost and to budget
    EventSourceContext<AirlockVersion> context = contextOf(AirlockVersion.class, VERSIONS);
    Airlock lender = LENDING_AIRLOCKS.getFirst();
    Secret secret = lendingSecret("hr-contracts", "workforce-cost");

    // Act
    List<EventSource<?, AirlockVersion>> sources =
        new AirlockVersionReconciler(null).prepareEventSources(context);

    // Assert: a lender's change wakes its borrowers' versions beside its own; a lending Secret's
    // change, the versions of both its airlocks
    assertThat(mapped(sources, Airlock.class, lender))
        .containsExactly(idSet("hr-contracts-v1 hr-contracts-v2 workforce-cost-v1 budget-v1"));
    assertThat(mapped(sources, Secret.class, secret))
        .containsExactly(idSet("hr-contracts-v1 hr-contracts-v2 workforce-cost-v1"));
  }

  /**
   * The SDK's own context over a primary cache that holds {@code primaries}: what a reconciler's
   * sources are built from, with no operator started.
   */
  @SuppressWarnings("unchecked")
  private static <P extends HasMetadata> EventSourceContext<P> contextOf(
      Class<P> primary, List<P> primaries) {
    IndexerResourceCache<P> cache = mock(IndexerResourceCache.class);
    when(cache.list()).thenAnswer(invocation -> primaries.stream());
    return new EventSourceContext<>(cache, null, null, primary);
  }

  /** What each of the sources over {@code kind} maps {@code changed} to, one set per source. */
  @SuppressWarnings("unchecked")
  private static <R extends HasMetadata> List<Set<ResourceID>> mapped(
      List<? extends EventSource<?, ?>> sources, Class<R> kind, R changed) {
    return sources.stream()
        .filter(source -> source.resourceType().equals(kind))
        .map(source ->
            ((InformerEventSource<R, ?>) source)
                .configuration()
                .getSecondaryToPrimaryMapper()
                .toPrimaryResourceIDs(changed))
        .toList();
  }

  /** {@link #ids} as a source maps them: a set, in no order. */
  private static Set<ResourceID> idSet(String names) {
    return Set.copyOf(ids(names));
  }

  /** The ids of the space-separated names, in the test's namespace; none for an empty text. */
  private static List<ResourceID> ids(String names) {
    return Arrays.stream(names.split(" "))
        .filter(name -> !name.isEmpty())
        .map(name -> new ResourceID(name, NS))
        .toList();
  }

  private static AirlockDocument.Borrower borrower(String space, String airlock) {
    return new AirlockDocument.Borrower(space, airlock, List.of("read_headcount"));
  }

  private static Airlock lends(String name, String space, AirlockDocument.Borrower... to) {
    Airlock airlock = airlockIn(name, space);
    airlock.setSpec(withLending(airlock.getSpec(), new AirlockDocument.Lending("v2", List.of(to))));
    return airlock;
  }

  /** The version {@code <airlock>-<label>}, its spec naming the same airlock and label. */
  private static AirlockVersion versionOf(String airlock, String label) {
    return version(airlock + "-" + label, chatVersion(airlock, label, List.of()));
  }

  private static AirlockVersion versionWithoutSpec(String name) {
    AirlockVersion version = new AirlockVersion();
    version.setMetadata(new ObjectMetaBuilder().withName(name).withNamespace(NS).build());
    return version;
  }

  /**
   * The Secret of {@code hr-contracts}' lending to {@code workforce-cost}, labelled with the two
   * airlocks given; a null one leaves its label out.
   */
  private static Secret lendingSecret(String lender, String borrower) {
    Map<String, String> labels = new HashMap<>();
    labels.put("aisolate.dev/managed-by", "controller");
    labels.put("aisolate.dev/role", "lending");
    if (lender != null) {
      labels.put("aisolate.dev/airlock", lender);
    }
    if (borrower != null) {
      labels.put("aisolate.dev/borrower", borrower);
    }
    return new SecretBuilder()
        .withNewMetadata()
        .withName("lending.hr-contracts.workforce-cost")
        .withNamespace(NS)
        .withLabels(labels)
        .endMetadata()
        .build();
  }

  private static Secret withoutLabels(Secret secret) {
    secret.getMetadata().setLabels(null);
    return secret;
  }

  private static Secret ownedBy(String kind, String name, Secret secret) {
    return new SecretBuilder(secret)
        .editMetadata()
        .addNewOwnerReference()
        .withApiVersion("aisolate.dev/v1")
        .withKind(kind)
        .withName(name)
        .withUid("uid-" + name)
        .endOwnerReference()
        .endMetadata()
        .build();
  }

  private static Space space(String name) {
    Space space = new Space();
    space.setMetadata(new ObjectMetaBuilder().withName(name).withNamespace(NS).build());
    space.setSpec(new SpaceDocument.Spec(null, null, null, null, null));
    return space;
  }

  private static Airlock airlockIn(String name, String space) {
    Airlock airlock = airlockWithoutSpec(name);
    airlock.setSpec(new AirlockDocument.Spec(space, null, null, null, null, null));
    return airlock;
  }

  private static Airlock airlockWithoutSpec(String name) {
    Airlock airlock = new Airlock();
    airlock.setMetadata(new ObjectMetaBuilder().withName(name).withNamespace(NS).build());
    return airlock;
  }
}
