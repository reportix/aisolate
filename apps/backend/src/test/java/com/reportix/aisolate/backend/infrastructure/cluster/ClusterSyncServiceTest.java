package com.reportix.aisolate.backend.infrastructure.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.deploy.DeployResultDTO.Cluster;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterSyncService.Reason;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterSyncService.Synced;
import com.reportix.aisolate.config.GlobalDocument;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.Status;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.http.RecordedRequest;
import io.fabric8.mockwebserver.utils.BodyProvider;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

// A cluster of its own for each test: what one test tells the API server to answer, and what it
// leaves there, never reaches the next.
@EnableKubernetesMockClient(crud = true)
@ExtendWith(OutputCaptureExtension.class)
class ClusterSyncServiceTest {

  KubernetesClient client; // injected by the mock server extension
  KubernetesMockServer server;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String GLOBALS = "/apis/aisolate.dev/v1/namespaces/aisolate/globals";

  private static final String PATH = "/apis/aisolate.dev/v1/namespaces/aisolate/spaces";

  private static final String AIRLOCKS = "/apis/aisolate.dev/v1/namespaces/aisolate/airlocks";

  private static final String VERSIONS =
      "/apis/aisolate.dev/v1/namespaces/aisolate/airlockversions";

  /** What the client adds to a write the API server is to try and not store. */
  private static final String DRY_RUN = "?dryRun=All";

  /** The create of v1, the developer's version: no draft, so written without being tried. */
  private static final String V1_CREATED = "POST " + VERSIONS;

  private static final String DROPS_DRAFT =
      "the cluster's AirlockVersion definition is older than this backend and drops spec.draft:"
          + " apply this release's CRDs, then save again";

  /** Why the controller held archive-v1 back, as its status says it. */
  private static final String PROBLEM =
      "AirlockVersion archive-v1: toolServers[archive].url: the host archive.internal.example is"
          + " not allowed: the admin maps it in platform.egress.hosts or proxies it in"
          + " platform.egress.proxy.domains";

  /** The AirlockVersion of the version summer, which guest built from v1 of hr-contracts. */
  private static final String BUILT = "hr-contracts-summer";

  private static final List<String> TESTERS = List.of("guest@example.com", "eric@example.com");

  private static final Space SPACE = aSpace("hr-acme", "HR Acme");

  private static final Airlock CONTRACTS = anAirlock("hr-contracts", "hr-acme", "HR contracts");

  /** A second space, for what a sync of every space does. */
  private static final Space LEGAL = aSpace("legal-acme", "Legal Acme");

  private static final Airlock BRIEFS = anAirlock("legal-briefs", "legal-acme", "Legal briefs");

  private final SpaceRepository spaces = mock(SpaceRepository.class);
  private final AirlockRepository airlocks = mock(AirlockRepository.class);
  private final AirlockVersionRepository versions = mock(AirlockVersionRepository.class);
  private final GlobalRepository globals = mock(GlobalRepository.class);

  /** How many of the requests this test's cluster received the test has read. */
  private int read;

  /** The client the sync under test asks this test's cluster with. */
  private KubernetesClient impatient;

  /** The syncs this test made, each closed after it with the client its reads built. */
  private final List<ClusterSyncService> syncs = new ArrayList<>();

  // The backend's client tries a 5xx again ten times, after 100 ms and then twice as long each
  // time up to 3.2 s: about 19 seconds for every request of a test whose API server keeps
  // failing. This one gives up at once, and fails the same way.
  @BeforeEach
  void buildTheImpatientClient() {
    impatient =
        new KubernetesClientBuilder()
            .withConfig(
                new ConfigBuilder(client.getConfiguration())
                    .withRequestRetryBackoffLimit(0)
                    .build())
            .build();
  }

  @AfterEach
  void closeTheImpatientClient() {
    syncs.forEach(ClusterSyncService::close);
    impatient.close();
  }

  private static Space aSpace(String id, String name) {
    return new Space(
        id,
        name,
        "",
        List.of("jasmine@example.com"),
        List.of("guest@example.com"),
        List.of("employee"),
        List.of(),
        List.of(),
        "jasmine",
        null,
        null,
        null,
        null);
  }

  private static Airlock anAirlock(String id, String spaceId, String name) {
    return new Airlock(
        id,
        spaceId,
        1,
        2,
        "jasmine",
        null,
        null,
        null,
        new AirlockFormDTO(
            id, name, "", List.of(), List.of("*"), null, null, null, null, null, null, null));
  }

  private static GenericKubernetesResource space(String resourceVersion) {
    GenericKubernetesResource space = new GenericKubernetesResource();
    space.setApiVersion("aisolate.dev/v1");
    space.setKind("Space");
    space.setMetadata(
        new ObjectMetaBuilder()
            .withName("acme")
            .withNamespace("aisolate")
            .withResourceVersion(resourceVersion)
            .build());
    space.setAdditionalProperty("spec", Map.of("displayName", "Acme"));
    return space;
  }

  private static Status conflict(String reason) {
    return new StatusBuilder().withCode(409).withReason(reason).withStatus("Failure").build();
  }

  @Test
  void givenStatusWriteBetweenReadAndPut_whenCreateOrUpdate_thenRetriesOverLatestVersion()
      throws InterruptedException {
    // Arrange: the Space exists; the controller bumps it once between the update's GET and PUT
    server.expect().post().withPath(PATH).andReturn(409, conflict("AlreadyExists")).always();
    server.expect().get().withPath(PATH + "/acme").andReturn(200, space("1")).once();
    server.expect().get().withPath(PATH + "/acme").andReturn(200, space("2")).always();
    server.expect().put().withPath(PATH + "/acme").andReturn(409, conflict("Conflict")).once();
    server.expect().put().withPath(PATH + "/acme").andReturn(200, space("3")).once();

    // Act
    ClusterSyncService.createOrUpdate(
        client
            .genericKubernetesResources(ClusterSyncService.SPACES)
            .inNamespace("aisolate")
            .resource(space(null)));

    // Assert: create, read, PUT refused; create, read again, PUT applied
    assertThat(server.getRequestCount()).isEqualTo(6);
    assertThat(server.getLastRequest().getMethod()).isEqualTo("PUT");
    assertThat(server.getLastRequest().getBody().readUtf8()).contains("\"resourceVersion\":\"2\"");
  }

  // A stopped or withdrawn version leaves the cluster: its pods go with the resource that owns
  // them, and nothing but the backend would ever take that resource away.
  @Test
  void
      givenAStoppedBuiltVersionStillInTheCluster_whenTheSpaceIsApplied_thenItsAirlockVersionIsDeleted() {
    // Arrange: applied while it was a draft, stopped since
    theClusterTriesTheDraft("created", RecordedRequest::getUtf8Body);
    ClusterSyncService sync = syncOf(opened(), built(Built.State.DRAFT, TESTERS));
    Cluster whileADraft = sync.sync("hr-acme");
    boolean ranBefore = inCluster(BUILT) != null;
    when(versions.listInSpace("hr-acme"))
        .thenReturn(List.of(opened(), built(Built.State.STOPPED, TESTERS)));

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: the version it follows stays
    assertThat(whileADraft).isEqualTo(Cluster.ok());
    assertThat(ranBefore).isTrue();
    assertThat(outcome).isEqualTo(Cluster.ok());
    assertThat(inCluster(BUILT)).isNull();
    assertThat(inCluster("hr-contracts-v1")).isNotNull();
  }

  // The backend removes what it knows to run nothing, by name. What it holds no row for is not
  // its to judge: another install's, or a resource someone applied by hand.
  @Test
  void givenAnAirlockVersionTheBackendDoesNotKnow_whenTheSpaceIsApplied_thenLeftAlone() {
    // Arrange: beside a stopped version's resource, which makes the backend look for what to
    // remove, one that no row names
    create("applied-by-hand-v1");
    create(BUILT);
    ClusterSyncService sync = syncOf(opened(), built(Built.State.STOPPED, TESTERS));

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert
    assertThat(outcome).isEqualTo(Cluster.ok());
    assertThat(inCluster("applied-by-hand-v1")).isNotNull();
    assertThat(inCluster(BUILT)).isNull();
  }

  // The removal goes before any document of the space, also when nothing fails: gone before the
  // version it follows is applied, a version that runs nothing never runs beside that version's
  // new code.
  @Test
  void
      givenAStoppedVersionInTheCluster_whenTheSpaceIsApplied_thenItIsRemovedBeforeAnyDocumentIsApplied()
          throws InterruptedException {
    // Arrange: an API server that answers every request
    create(BUILT);
    ClusterSyncService sync = syncOf(opened(), built(Built.State.STOPPED, TESTERS));
    received();

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: the Global, which a space is never applied without, then the removal, then the space
    assertThat(outcome).isEqualTo(Cluster.ok());
    assertThat(received().stream().map(ClusterSyncServiceTest::line))
        .containsExactly(
            "POST " + GLOBALS,
            "GET " + VERSIONS,
            "DELETE " + VERSIONS + "/" + BUILT,
            "POST " + PATH,
            "POST " + AIRLOCKS,
            V1_CREATED);
  }

  // What runs nothing leaves the cluster whatever else fails. The removal goes first, so no
  // document the API server refuses afterwards can leave a stopped version its pods.
  @Test
  void
      givenAStoppedVersionInTheClusterAndASpaceTheClusterRefuses_whenApplied_thenTheVersionIsGone() {
    // Arrange: applied whole while it was a draft. Stopped since, and the API server now refuses
    // the Space's update, as it would a backend that lost the right to it
    theClusterTriesTheDraft("created", RecordedRequest::getUtf8Body);
    ClusterSyncService sync = syncOf(opened(), built(Built.State.DRAFT, TESTERS));
    Cluster whileADraft = sync.sync("hr-acme");
    boolean ranBefore = inCluster(BUILT) != null;
    when(versions.listInSpace("hr-acme"))
        .thenReturn(List.of(opened(), built(Built.State.STOPPED, TESTERS)));
    server.expect().put().withPath(PATH + "/hr-acme").andReturn(403, "{}").always();

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: the sync failed for the Space, and the stopped version is gone all the same
    assertThat(whileADraft).isEqualTo(Cluster.ok());
    assertThat(ranBefore).isTrue();
    assertThat(outcome.applied()).isFalse();
    assertThat(outcome.problem()).contains("PUT", PATH + "/hr-acme");
    assertThat(inCluster(BUILT)).isNull();
  }

  // The same one level up. A space is not applied over a Global that failed, and for as long as
  // the API server refuses the Global a stopped version would keep its pods: what runs nothing is
  // removed all the same, and nothing else of the space reaches the cluster.
  @Test
  void
      givenAGlobalTheClusterRefusesAndAStoppedVersionInTheCluster_whenTheSpaceIsSynced_thenTheVersionIsGoneAndNoDocumentIsApplied()
          throws InterruptedException {
    // Arrange: a stopped version's resource, and an API server that refuses the Global's write
    create(BUILT);
    server.expect().post().withPath(GLOBALS).andReturn(403, "{}").always();
    ClusterSyncService sync = syncOf(opened(), built(Built.State.STOPPED, TESTERS));
    received();

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: the caller is told of the Global, which failed first
    assertThat(inCluster(BUILT)).isNull();
    assertThat(outcome.applied()).isFalse();
    assertThat(outcome.problem()).contains("POST", GLOBALS);
    assertThat(received().stream().map(ClusterSyncServiceTest::line))
        .filteredOn(ClusterSyncServiceTest::isAStoredWrite)
        .containsExactly("POST " + GLOBALS);
    assertThat(inCluster("hr-contracts-v1")).isNull();
  }

  // The sync of every space heals what a failed apply left behind, a failed removal included: it
  // must not wait for the Global either.
  @Test
  void
      givenAGlobalTheClusterRefusesAndWhatRunsNothingInTwoSpaces_whenEverySpaceIsSyncedAgain_thenAllOfItIsGoneAndNoSpaceIsApplied(
          CapturedOutput output) throws InterruptedException {
    // Arrange: a stopped version's resource in one space, a withdrawn one's in another
    create(BUILT);
    create("legal-briefs-spring");
    server.expect().post().withPath(GLOBALS).andReturn(403, "{}").always();
    ClusterSyncService sync = syncOf(opened(), built(Built.State.STOPPED, TESTERS));
    alsoInLegal(opened(BRIEFS), built(BRIEFS, "spring", Built.State.WITHDRAWN, TESTERS));
    received();

    // Act
    sync.resyncAll();

    // Assert: it answers nobody, so the Global's failure is in the log
    assertThat(inCluster(BUILT)).isNull();
    assertThat(inCluster("legal-briefs-spring")).isNull();
    assertThat(output).contains("the Global could not be applied to the cluster", GLOBALS);
    assertThat(received().stream().map(ClusterSyncServiceTest::line))
        .filteredOn(ClusterSyncServiceTest::isAStoredWrite)
        .containsExactly("POST " + GLOBALS);
    assertThat(inCluster("hr-contracts-v1")).isNull();
    assertThat(inCluster("legal-briefs-v1")).isNull();
  }

  // The removal is all such a sync does for the space, and its failure must become neither the
  // answer nor an exception a save would end with: the Global failed first.
  @Test
  void
      givenAGlobalTheClusterRefusesAndAVersionItWillNotDelete_whenTheSpaceIsSynced_thenTheCallerIsToldOfTheGlobal(
          CapturedOutput output) {
    // Arrange
    create(BUILT);
    server.expect().post().withPath(GLOBALS).andReturn(403, "{}").always();
    server.expect().delete().withPath(VERSIONS + "/" + BUILT).andReturn(500, "{}").always();
    ClusterSyncService sync = syncOf(opened(), built(Built.State.STOPPED, TESTERS));

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: the delete's failure is in the log
    assertThat(outcome.applied()).isFalse();
    assertThat(outcome.problem()).contains("POST", GLOBALS).doesNotContain("DELETE");
    assertThat(output).contains("what runs nothing could not be removed from the cluster");
  }

  // One space whose removal fails must not keep the next space's version running.
  @Test
  void
      givenAGlobalTheClusterRefusesAndASpaceWhoseVersionItWillNotDelete_whenEverySpaceIsSyncedAgain_thenTheNextSpacesVersionIsGone() {
    // Arrange: hr-acme comes first, and its stopped version's resource cannot be deleted
    create(BUILT);
    create("legal-briefs-spring");
    server.expect().post().withPath(GLOBALS).andReturn(403, "{}").always();
    server.expect().delete().withPath(VERSIONS + "/" + BUILT).andReturn(500, "{}").always();
    ClusterSyncService sync = syncOf(opened(), built(Built.State.STOPPED, TESTERS));
    alsoInLegal(opened(BRIEFS), built(BRIEFS, "spring", Built.State.WITHDRAWN, TESTERS));

    // Act
    sync.resyncAll();

    // Assert
    assertThat(inCluster(BUILT)).isNotNull();
    assertThat(inCluster("legal-briefs-spring")).isNull();
  }

  // Most spaces hold nothing to remove, and a refused Global must not make each of them ask the
  // cluster what it holds at every sync.
  @ParameterizedTest
  @ValueSource(strings = {"sync", "resyncAll"})
  void
      givenAGlobalTheClusterRefusesAndNothingToRemove_whenSynced_thenTheGlobalsWriteIsAllTheClusterIsAsked(
          String through) throws InterruptedException {
    // Arrange: every built version of the space runs
    server.expect().post().withPath(GLOBALS).andReturn(403, "{}").always();
    ClusterSyncService sync = syncOf(opened(), built(Built.State.PUBLISHED, TESTERS));

    // Act: the sync after a write, or the one of every space
    if (through.equals("sync")) {
      sync.sync("hr-acme");
    } else {
      sync.resyncAll();
    }

    // Assert
    assertThat(received().stream().map(ClusterSyncServiceTest::line))
        .containsExactly("POST " + GLOBALS);
  }

  // The removal failing must not cost the space its apply either: what a developer deployed still
  // reaches the cluster, and the caller is told of the delete, the first thing that failed.
  @Test
  void
      givenAClusterThatWillNotDeleteWhatRunsNothing_whenApplied_thenTheRestIsAppliedAndTheSyncFails() {
    // Arrange: a stopped version's resource, and an API server that fails to delete it
    create(BUILT);
    server.expect().delete().withPath(VERSIONS + "/" + BUILT).andReturn(500, "{}").always();
    ClusterSyncService sync = syncOf(opened(), built(Built.State.STOPPED, TESTERS));

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert
    assertThat(inCluster("hr-contracts-v1")).isNotNull();
    assertThat(outcome.applied()).isFalse();
    assertThat(outcome.problem()).contains("DELETE", VERSIONS + "/" + BUILT);
  }

  // One resource the cluster will not delete must not keep another version's pods running.
  @ParameterizedTest
  @ValueSource(strings = {"summer", "autumn"})
  void givenTwoVersionsThatRunNothingAndOneTheClusterWillNotDelete_whenApplied_thenTheOtherIsGone(
      String notDeleted) {
    // Arrange: whichever of the two the cluster lists first
    String other = notDeleted.equals("summer") ? "autumn" : "summer";
    create("hr-contracts-summer");
    create("hr-contracts-autumn");
    server
        .expect()
        .delete()
        .withPath(VERSIONS + "/hr-contracts-" + notDeleted)
        .andReturn(500, "{}")
        .always();
    ClusterSyncService sync =
        syncOf(
            opened(),
            built("summer", Built.State.STOPPED, TESTERS),
            built("autumn", Built.State.WITHDRAWN, TESTERS));

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert
    assertThat(inCluster("hr-contracts-" + other)).isNull();
    assertThat(inCluster("hr-contracts-" + notDeleted)).isNotNull();
    assertThat(outcome.applied()).isFalse();
    assertThat(outcome.problem()).contains("DELETE", "hr-contracts-" + notDeleted);
  }

  // A draft that cannot be applied, for whatever cause, fails the sync at its end and holds
  // nothing back: the documents after it are a developer's deploy as much as those before it.
  @Test
  void givenADraftWhoseDryRunFails_whenApplied_thenTheVersionAfterItIsAppliedAndTheSyncFails() {
    // Arrange: the draft comes before the version it follows, as rows come by name. The API
    // server answers its dry run with an error, which is no dropped spec.draft
    server.expect().post().withPath(VERSIONS + DRY_RUN).andReturn(500, "{}").always();
    ClusterSyncService sync = syncOf(built(Built.State.DRAFT, TESTERS), opened());

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: the caller is told of the dry run, not of a definition that drops drafts
    assertThat(inCluster("hr-contracts-v1")).isNotNull();
    assertThat(inCluster(BUILT)).isNull();
    assertThat(outcome.applied()).isFalse();
    assertThat(outcome.problem()).contains("POST", VERSIONS + DRY_RUN);
  }

  // The caller is told the first thing that failed, in the order things are done. The removal
  // goes first, so its failure is the answer whatever document fails after it: one that stops the
  // apply, or a draft, which does not.
  @ParameterizedTest
  @ValueSource(strings = {"the Space", "a draft"})
  void givenARemovalAndADocumentThatBothFail_whenTheSpaceIsApplied_thenTheCallerIsToldOfTheRemoval(
      String document) {
    // Arrange: a stopped version the cluster will not delete, and the Space's create refused or the
    // draft's dry run answered with an error
    create("hr-contracts-autumn");
    server
        .expect()
        .delete()
        .withPath(VERSIONS + "/hr-contracts-autumn")
        .andReturn(500, "{}")
        .always();
    if (document.equals("the Space")) {
      server.expect().post().withPath(PATH).andReturn(403, "{}").always();
    } else {
      server.expect().post().withPath(VERSIONS + DRY_RUN).andReturn(500, "{}").always();
    }
    ClusterSyncService sync =
        syncOf(
            opened(),
            built(Built.State.DRAFT, TESTERS),
            built("autumn", Built.State.STOPPED, TESTERS));

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert
    assertThat(outcome.applied()).isFalse();
    assertThat(outcome.problem()).contains("DELETE", VERSIONS + "/hr-contracts-autumn");
  }

  // The word goes with a draft kept out, not with the first failure: its builder is told why the
  // draft runs nowhere whatever else of the space failed, before the draft or after it.
  @ParameterizedTest
  @ValueSource(strings = {"before it", "after it"})
  void givenAnotherFailureBesideADraftKeptOut_whenTheSpaceIsSynced_thenTheAnswerStillSaysWhy(
      String failed) {
    // Arrange: a cluster that prunes spec.draft, and a stopped version it will not delete, which
    // is tried first, or the create of v1, which comes after the draft, refused
    theClusterTriesTheDraft("created", ClusterSyncServiceTest::withoutDraft);
    ClusterSyncService sync;
    if (failed.equals("before it")) {
      create("hr-contracts-autumn");
      server
          .expect()
          .delete()
          .withPath(VERSIONS + "/hr-contracts-autumn")
          .andReturn(500, "{}")
          .always();
      sync =
          syncOf(
              opened(),
              built(Built.State.DRAFT, TESTERS),
              built("autumn", Built.State.STOPPED, TESTERS));
    } else {
      server.expect().post().withPath(VERSIONS).andReturn(403, "{}").always();
      sync = syncOf(built(Built.State.DRAFT, TESTERS), opened());
    }

    // Act
    Optional<Synced> synced = sync.syncAfterWriteSayingWhy("hr-acme");

    // Assert
    assertThat(synced).contains(new Synced(false, Reason.DEFINITION_DROPS_DRAFT));
  }

  // Review Focus 1. Helm installs a chart's CRDs on the first install only, so an upgraded install
  // may keep the AirlockVersion definition of before drafts. Such an API server prunes spec.draft
  // in silence, and the draft would answer everyone its airlock admits. It must never be stored
  // so, not even until a delete: the backend asks first, with a dry run.
  @ParameterizedTest
  @ValueSource(strings = {"created", "updated"})
  void
      givenAClusterThatDropsSpecDraft_whenADraftIsApplied_thenTheResourceIsDeletedAndTheSyncFailsSayingWhy(
          String how) throws InterruptedException {
    // Arrange: an API server that answers a draft without its spec.draft. Created: the draft is
    // new to the cluster. Updated: the cluster holds an earlier state of the same version
    theClusterTriesTheDraft(how, ClusterSyncServiceTest::withoutDraft);
    ClusterSyncService sync = syncOf(opened(), built(Built.State.DRAFT, TESTERS));
    received();

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: the draft was tried and never written: the one create the cluster was to store is
    // v1's. What the cluster held of the draft is gone, and the caller is told what to do
    List<String> asked = askedOfTheVersions();
    assertThat(asked).startsWith(v1ThenTried(how).toArray(String[]::new));
    assertThat(asked)
        .filteredOn(ClusterSyncServiceTest::isAStoredWrite)
        .containsExactly(V1_CREATED);
    assertThat(inCluster("hr-contracts-v1")).isNotNull();
    assertThat(inCluster(BUILT)).isNull();
    assertThat(outcome).isEqualTo(Cluster.failed(DROPS_DRAFT));
  }

  @ParameterizedTest
  @ValueSource(strings = {"guest@example.com,eric@example.com", ""})
  void givenAClusterThatKeepsSpecDraft_whenADraftIsApplied_thenApplied(String testers)
      throws InterruptedException {
    // Arrange: its testers, or none at all, which is a draft nobody can ask and still a draft
    List<String> sent = testers.isEmpty() ? List.of() : List.of(testers.split(","));
    theClusterTriesTheDraft("created", RecordedRequest::getUtf8Body);
    ClusterSyncService sync = syncOf(opened(), built(Built.State.DRAFT, sent));
    received();

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: tried, then written: one more request than a version that is no draft
    assertThat(askedOfTheVersions()).isEqualTo(v1ThenTried("created", "POST " + VERSIONS));
    assertThat(outcome).isEqualTo(Cluster.ok());
    List<String> stored = inCluster(BUILT).get("spec", "draft", "testers");
    assertThat(stored).isEqualTo(sent);
  }

  // What most syncs meet: the draft is in the cluster already. The update is tried over the
  // version just read and written over the same, so here too the dry run is one more request.
  @Test
  void givenADraftTheClusterHoldsAlready_whenAppliedAgain_thenTriedAndUpdatedOverWhatWasRead()
      throws InterruptedException {
    // Arrange
    theClusterTriesTheDraft("updated", RecordedRequest::getUtf8Body);
    ClusterSyncService sync = syncOf(opened(), built(Built.State.DRAFT, TESTERS));
    received();

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: the read serves the dry run and the write
    assertThat(askedOfTheVersions())
        .isEqualTo(v1ThenTried("updated", "PUT " + VERSIONS + "/" + BUILT));
    assertThat(outcome).isEqualTo(Cluster.ok());
    List<String> stored = inCluster(BUILT).get("spec", "draft", "testers");
    assertThat(stored).isEqualTo(TESTERS);
  }

  // The controller writes the draft's status whenever it likes. A write over a version that is
  // no longer the latest is refused, and the draft is tried and written again over the latest.
  @Test
  void givenAStatusWriteBeforeTheUpdateArrives_whenADraftIsApplied_thenTriedAgainAndApplied()
      throws InterruptedException {
    // Arrange: the update is refused once, as one over a version replaced since it was read
    theClusterTriesTheDraft("updated", RecordedRequest::getUtf8Body);
    server
        .expect()
        .put()
        .withPath(VERSIONS + "/" + BUILT)
        .andReturn(409, conflict("Conflict"))
        .once();
    ClusterSyncService sync = syncOf(opened(), built(Built.State.DRAFT, TESTERS));
    received();

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: all of it twice, the dry run included
    List<String> asked = v1ThenTried("updated", "PUT " + VERSIONS + "/" + BUILT);
    asked.addAll(asked.subList(1, asked.size()));
    assertThat(askedOfTheVersions()).isEqualTo(asked);
    assertThat(outcome).isEqualTo(Cluster.ok());
    List<String> stored = inCluster(BUILT).get("spec", "draft", "testers");
    assertThat(stored).isEqualTo(TESTERS);
  }

  // The second line. The dry run and the write are two requests, and the definition can change
  // between them (the CRDs replaced while the backend runs): what the API server stored is read
  // too, and a draft stored without its testers is taken away at once.
  @ParameterizedTest
  @ValueSource(strings = {"created", "updated"})
  void
      givenADefinitionThatChangesBetweenTheDryRunAndTheApply_whenADraftIsApplied_thenDeletedAndTheSyncFails(
          String how) throws InterruptedException {
    // Arrange: the dry run comes back whole, the write that follows it without spec.draft
    theClusterTriesTheDraft(how, RecordedRequest::getUtf8Body);
    if (how.equals("updated")) {
      server
          .expect()
          .put()
          .withPath(VERSIONS + "/" + BUILT)
          .andReply(200, ClusterSyncServiceTest::withoutDraft)
          .always();
    } else {
      server
          .expect()
          .post()
          .withPath(VERSIONS)
          .andReply(201, ClusterSyncServiceTest::withoutDraft)
          .always();
    }
    ClusterSyncService sync = syncOf(opened(), built(Built.State.DRAFT, TESTERS));
    received();

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: tried, written, and the last thing asked of the cluster is to take the draft away
    assertThat(askedOfTheVersions())
        .isEqualTo(
            v1ThenTried(
                how,
                how.equals("updated") ? "PUT " + VERSIONS + "/" + BUILT : "POST " + VERSIONS,
                "DELETE " + VERSIONS + "/" + BUILT));
    assertThat(inCluster(BUILT)).isNull();
    assertThat(outcome).isEqualTo(Cluster.failed(DROPS_DRAFT));
  }

  // A draft kept out is kept out whatever the delete after it comes to, and its builder is told
  // why. The delete's failure is still the sync's: its text is the answer, since nothing failed
  // before it.
  @ParameterizedTest
  @ValueSource(strings = {"by the dry run", "by the write"})
  void
      givenAClusterThatDropsSpecDraftAndWillNotDeleteIt_whenADraftIsApplied_thenTheSyncFailsOnTheDeleteSayingWhy(
          String dropped, CapturedOutput output) {
    // Arrange: the cluster holds an earlier state of the version. It prunes spec.draft from what
    // its dry run answers, or only from what the write stores, and refuses to delete either
    BodyProvider<Object> tried =
        dropped.equals("by the dry run")
            ? ClusterSyncServiceTest::withoutDraft
            : RecordedRequest::getUtf8Body;
    theClusterTriesTheDraft("updated", tried);
    if (dropped.equals("by the write")) {
      server
          .expect()
          .put()
          .withPath(VERSIONS + "/" + BUILT)
          .andReply(200, ClusterSyncServiceTest::withoutDraft)
          .always();
    }
    server.expect().delete().withPath(VERSIONS + "/" + BUILT).andReturn(500, "{}").always();
    ClusterSyncService sync = syncOf(opened(), built(Built.State.DRAFT, TESTERS));

    // Act
    Optional<Synced> synced = sync.syncAfterWriteSayingWhy("hr-acme");

    // Assert
    assertThat(synced).contains(new Synced(false, Reason.DEFINITION_DROPS_DRAFT));
    assertThat(answered(output))
        .startsWith("Failure executing: DELETE")
        .contains(VERSIONS + "/" + BUILT);
  }

  // Only a draft is tried first. Every other document costs the cluster what it always did.
  @Test
  void givenDocumentsWithoutADraft_whenTheSpaceIsApplied_thenASingleRequestEachAsBefore()
      throws InterruptedException {
    // Arrange: a developer's version and a published one built from it, new to the cluster
    ClusterSyncService sync = syncOf(opened(), built(Built.State.PUBLISHED, TESTERS));
    received();

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: the Global, the Space, the Airlock and the two versions, a create each
    assertThat(outcome).isEqualTo(Cluster.ok());
    assertThat(received().stream().map(ClusterSyncServiceTest::line))
        .containsExactly(
            "POST " + GLOBALS,
            "POST " + PATH,
            "POST " + AIRLOCKS,
            "POST " + VERSIONS,
            "POST " + VERSIONS);
  }

  // A connector's page shows its state: a connector held back for what no save checks, a host the
  // admin has not mapped, is Invalid on its resource with the controller's sentence.
  @Test
  void givenAVersionHeldBack_whenItsStatusIsRead_thenInvalidWithItsProblems()
      throws InterruptedException {
    // Arrange: the controller held archive-v1 back for its tool server's host
    createWithStatus("archive-v1", reported(1L, "Invalid"));
    ClusterSyncService sync = syncOf();
    received();

    // Act
    Optional<AirlockVersion.ClusterStatus> status = sync.statusOf("archive-v1");

    // Assert: one GET of that resource, the Role's verb
    assertThat(status).contains(new AirlockVersion.ClusterStatus("Invalid", List.of(PROBLEM)));
    assertThat(received().stream().map(ClusterSyncServiceTest::line))
        .containsExactly("GET " + VERSIONS + "/archive-v1");
  }

  @Test
  void givenNoSuchResource_whenRead_thenEmpty() {
    // Arrange: the cluster holds no archive-v1, not yet or no more
    ClusterSyncService sync = syncOf();

    // Act
    Optional<AirlockVersion.ClusterStatus> status = sync.statusOf("archive-v1");

    // Assert
    assertThat(status).isEmpty();
  }

  @Test
  void givenAVersionTheControllerHasNotReportedOn_whenItsStatusIsRead_thenEmpty() {
    // Arrange: just applied, no status written on it yet
    create("archive-v1");
    ClusterSyncService sync = syncOf();

    // Act
    Optional<AirlockVersion.ClusterStatus> status = sync.statusOf("archive-v1");

    // Assert
    assertThat(status).isEmpty();
  }

  // The state is an addition to the answer: a read that fails must not fail it, and the log names
  // what was asked, never what the API server answered.
  @Test
  void givenTheServerFails_whenRead_thenEmpty(CapturedOutput output) {
    // Arrange
    server
        .expect()
        .get()
        .withPath(VERSIONS + "/archive-v1")
        .andReturn(500, "{\"message\":\"the-answers-own-body\"}")
        .always();
    ClusterSyncService sync = syncOf();

    // Act
    Optional<AirlockVersion.ClusterStatus> status = sync.statusOf("archive-v1");

    // Assert
    assertThat(status).isEmpty();
    assertThat(output)
        .contains("the state of AirlockVersion archive-v1 could not be read: HTTP 500")
        .doesNotContain("the-answers-own-body");
  }

  // A page waits for this read: a failure is not tried again, as the shared client tries a 5xx
  // again for about 19 seconds, and an API server slow to answer is given up after a while.
  @Test
  void givenTheSharedClientRetries_whenTheServerFails_thenTheStateIsAskedOnce()
      throws InterruptedException {
    // Arrange: the sync over a client as patient as the backend's
    server
        .expect()
        .get()
        .withPath(VERSIONS + "/archive-v1")
        .andReturn(500, "{\"message\":\"failed\"}")
        .always();
    ClusterSyncService sync = syncOver(client);
    received();

    // Act
    Optional<AirlockVersion.ClusterStatus> status = sync.statusOf("archive-v1");

    // Assert
    assertThat(status).isEmpty();
    assertThat(received().stream().map(ClusterSyncServiceTest::line))
        .containsExactly("GET " + VERSIONS + "/archive-v1");
  }

  @Test
  void givenAnApiServerSlowToAnswer_whenTheStateIsRead_thenGivenUpWithinItsPatience(
      CapturedOutput output) {
    // Arrange: an answer that comes after the client's own request timeout; the reading client
    // built and connected before the clock starts, by a read of a resource the cluster lacks
    createWithStatus("archive-v1", reported(1L, "Ready"));
    server
        .expect()
        .get()
        .delay(5, TimeUnit.SECONDS)
        .withPath(VERSIONS + "/archive-v1")
        .andReturn(200, inCluster("archive-v1"))
        .always();
    ClusterSyncService sync = syncOver(client);
    assertThat(sync.statusOf("warm-up")).isEmpty();

    // Act
    long started = System.nanoTime();
    Optional<AirlockVersion.ClusterStatus> status = sync.statusOf("archive-v1");
    Duration waited = Duration.ofNanos(System.nanoTime() - started);

    // Assert: before the answer comes, which the shared client, patient for 10 seconds, would wait
    // for; at most its patience to connect and as long again for the answer. The log names what
    // gave up, not the client's wrapper of it
    assertThat(status).isEmpty();
    assertThat(waited).isLessThan(ClusterSyncService.GLANCE_PATIENCE.multipliedBy(2));
    assertThat(output)
        .containsPattern(
            "the state of AirlockVersion archive-v1 could not be read: \\w*Timeout\\w*Exception")
        .doesNotContain("could not be read: KubernetesClientException");
  }

  // The controller reports on the spec it last saw, and says which with observedGeneration: a state
  // written before the last save is that of a spec the version no longer has, which the page would
  // show as the connector's now.
  @ParameterizedTest(name = "observed generation {0}, saved {1} times since created")
  @CsvSource({"1, 0, true", "2, 1, true", "1, 1, false", ", 0, false", ", 1, false"})
  void givenAStatus_whenRead_thenItsStateOnlyWhenItIsOfTheCurrentSpec(
      Long observed, int saves, boolean read) {
    // Arrange: created at generation 1, each save of its spec one more
    createWithStatus("archive-v1", reported(observed, "Invalid"));
    for (int save = 1; save <= saves; save++) {
      String tool = "search_minutes_" + save;
      client
          .genericKubernetesResources(ClusterSyncService.AIRLOCK_VERSIONS)
          .inNamespace("aisolate")
          .withName("archive-v1")
          .edit(resource -> {
            resource.setAdditionalProperty(
                "spec", Map.of("airlock", "archive", "tools", List.of(tool)));
            return resource;
          });
    }
    assertThat(inCluster("archive-v1").getMetadata().getGeneration()).isEqualTo(1L + saves);
    ClusterSyncService sync = syncOf();

    // Act
    Optional<AirlockVersion.ClusterStatus> state = sync.statusOf("archive-v1");

    // Assert
    assertThat(state)
        .isEqualTo(
            read
                ? Optional.of(new AirlockVersion.ClusterStatus("Invalid", List.of(PROBLEM)))
                : Optional.empty());
  }

  // An API server keeps a generation on every resource; one without it says nothing of which spec
  // its status reports on, so the status is taken as it is rather than dropped.
  @Test
  void givenAResourceWithoutAGeneration_whenItsStatusIsRead_thenItsStateAsWritten() {
    // Arrange: the resource as an API server that keeps no generation would answer it, its status
    // without observedGeneration
    createWithStatus("archive-v1", reported(null, "Invalid"));
    GenericKubernetesResource withoutGeneration = inCluster("archive-v1");
    withoutGeneration.getMetadata().setGeneration(null);
    server
        .expect()
        .get()
        .withPath(VERSIONS + "/archive-v1")
        .andReturn(200, withoutGeneration)
        .always();
    ClusterSyncService sync = syncOf();

    // Act
    Optional<AirlockVersion.ClusterStatus> state = sync.statusOf("archive-v1");

    // Assert
    assertThat(state).contains(new AirlockVersion.ClusterStatus("Invalid", List.of(PROBLEM)));
  }

  /**
   * What the API server answers when the draft is tried: {@code answer} over the resource sent, and
   * nothing stored. Said by each test, since the mock stores a dry run as it stores a write.
   *
   * @param how created: the draft is new to the cluster; updated: the cluster holds an earlier
   *     state of the version, so the create is refused and an update is tried
   */
  private void theClusterTriesTheDraft(String how, BodyProvider<Object> answer) {
    if (how.equals("updated")) {
      create(BUILT);
      server
          .expect()
          .post()
          .withPath(VERSIONS + DRY_RUN)
          .andReturn(409, conflict("AlreadyExists"))
          .always();
      server
          .expect()
          .put()
          .withPath(VERSIONS + "/" + BUILT + DRY_RUN)
          .andReply(200, answer)
          .always();
    } else {
      server.expect().post().withPath(VERSIONS + DRY_RUN).andReply(201, answer).always();
    }
  }

  /**
   * What a sync of v1 and the draft asks about AirlockVersions: v1's create, what trying the draft
   * asks before anything of it is written, then {@code after}.
   */
  private static List<String> v1ThenTried(String how, String... after) {
    List<String> asked = new ArrayList<>(List.of(V1_CREATED, "POST " + VERSIONS + DRY_RUN));
    if (how.equals("updated")) {
      // Refused, since the cluster holds the version: read, and an update tried over what was read
      asked.add("GET " + VERSIONS + "/" + BUILT);
      asked.add("PUT " + VERSIONS + "/" + BUILT + DRY_RUN);
    }
    asked.addAll(List.of(after));
    return asked;
  }

  /** Whether the request, as its method and path, is a create or an update the cluster stores. */
  private static boolean isAStoredWrite(String request) {
    return (request.startsWith("POST ") || request.startsWith("PUT "))
        && !request.endsWith(DRY_RUN);
  }

  /** The requests this test's cluster received since the last call, in the order they came. */
  private List<RecordedRequest> received() throws InterruptedException {
    List<RecordedRequest> requests = new ArrayList<>();
    for (int count = server.getRequestCount(); read < count; read++) {
      requests.add(server.takeRequest());
    }
    return requests;
  }

  /**
   * Those of them about AirlockVersions, each as its method and path. Whose create one is, the
   * order tells: the mock keeps no body of a request it has answered.
   */
  private List<String> askedOfTheVersions() throws InterruptedException {
    return received().stream()
        .map(ClusterSyncServiceTest::line)
        .filter(request -> request.contains(VERSIONS))
        .toList();
  }

  private static String line(RecordedRequest request) {
    return request.getMethod() + " " + request.getPath();
  }

  /**
   * The text hr-acme's sync after a write failed with. Its caller is answered whether it applied
   * and the word for why, never the text, which the log keeps.
   */
  private static String answered(CapturedOutput output) {
    String said = "space hr-acme not applied to the cluster: ";
    return output
        .getAll()
        .lines()
        .filter(line -> line.contains(said))
        .map(line -> line.substring(line.indexOf(said) + said.length()))
        .findFirst()
        .orElseThrow();
  }

  /** The request's resource as an API server that knows no spec.draft answers it. */
  private static String withoutDraft(RecordedRequest request) {
    ObjectNode resource = (ObjectNode) JSON.readTree(request.getUtf8Body());
    ((ObjectNode) resource.path("spec")).remove("draft");
    return JSON.writeValueAsString(resource);
  }

  /** The sync of hr-acme over this test's cluster, its airlock hr-contracts holding these rows. */
  private ClusterSyncService syncOf(Row... rows) {
    return syncOver(impatient, rows);
  }

  /** {@link #syncOf} with this client as the backend's shared one. */
  private ClusterSyncService syncOver(KubernetesClient shared, Row... rows) {
    when(spaces.list()).thenReturn(List.of(SPACE));
    when(spaces.require("hr-acme")).thenReturn(SPACE);
    when(airlocks.list("hr-acme")).thenReturn(List.of(CONTRACTS));
    when(versions.listInSpace("hr-acme")).thenReturn(List.of(rows));
    when(globals.document()).thenReturn(GlobalDocument.empty());
    ClusterSyncService sync =
        new ClusterSyncService(
            new ClusterProperties("aisolate"),
            new StaticListableBeanFactory(Map.of("client", shared))
                .getBeanProvider(KubernetesClient.class),
            spaces,
            airlocks,
            versions,
            globals,
            event -> {});
    syncs.add(sync);
    return sync;
  }

  /** The database holds legal-acme beside hr-acme, its airlock legal-briefs holding these rows. */
  private void alsoInLegal(Row... rows) {
    when(spaces.list()).thenReturn(List.of(SPACE, LEGAL));
    when(spaces.require("legal-acme")).thenReturn(LEGAL);
    when(airlocks.list("legal-acme")).thenReturn(List.of(BRIEFS));
    when(versions.listInSpace("legal-acme")).thenReturn(List.of(rows));
  }

  /** v1 of hr-contracts as a developer deployed it and opened it for building. */
  private static Row opened() {
    return opened(CONTRACTS);
  }

  /** v1 of that airlock as a developer deployed it and opened it for building. */
  private static Row opened(Airlock airlock) {
    return new Row(
        airlock.id(),
        airlock.spaceId(),
        "v1",
        "",
        1,
        "jasmine",
        null,
        null,
        null,
        JSON.readTree(
            """
            {"llm":"granite","prompt":"p","tools":["read_records"],"verifiers":[],
             "context_preparators":[],"memory_handlers":[],"llms":[]}
            """),
        new JarInspector.Contents(
            "sha256:ab",
            10,
            List.of(new JarInspector.Tool("read_records", "", "hr-tools", "acme_hr", null)),
            List.of(),
            List.of(),
            "java"),
        true,
        null);
  }

  /** The version summer that guest built from v1, in that state. */
  private static Row built(Built.State state, List<String> testers) {
    return built("summer", state, testers);
  }

  /** A version of that name that guest built from v1 of hr-contracts, in that state. */
  private static Row built(String version, Built.State state, List<String> testers) {
    return built(CONTRACTS, version, state, testers);
  }

  /** A version of that name that guest built from v1 of that airlock, in that state. */
  private static Row built(
      Airlock airlock, String version, Built.State state, List<String> testers) {
    return new Row(
        airlock.id(),
        airlock.spaceId(),
        version,
        "",
        1,
        "guest",
        null,
        null,
        null,
        JSON.readTree(
            """
            {"llm":"granite","prompt":"q","tools":["read_records"],"verifiers":[],
             "context_preparators":[],"memory_handlers":[],"llms":[]}
            """),
        null,
        false,
        new Built("v1", "guest@example.com", state, testers, null, null, null, null));
  }

  /** An AirlockVersion the cluster holds under that name, with no spec.draft. */
  private void create(String name) {
    GenericKubernetesResource resource = new GenericKubernetesResource();
    resource.setApiVersion("aisolate.dev/v1");
    resource.setKind("AirlockVersion");
    resource.setMetadata(new ObjectMetaBuilder().withName(name).withNamespace("aisolate").build());
    resource.setAdditionalProperty("spec", Map.of("airlock", "hr-contracts"));
    client
        .genericKubernetesResources(ClusterSyncService.AIRLOCK_VERSIONS)
        .inNamespace("aisolate")
        .resource(resource)
        .create();
  }

  /** An AirlockVersion the cluster holds under that name, with the status the controller wrote. */
  private void createWithStatus(String name, Map<String, Object> status) {
    GenericKubernetesResource resource = new GenericKubernetesResource();
    resource.setApiVersion("aisolate.dev/v1");
    resource.setKind("AirlockVersion");
    resource.setMetadata(new ObjectMetaBuilder().withName(name).withNamespace("aisolate").build());
    resource.setAdditionalProperty("spec", Map.of("airlock", "archive"));
    resource.setAdditionalProperty("status", status);
    client
        .genericKubernetesResources(ClusterSyncService.AIRLOCK_VERSIONS)
        .inNamespace("aisolate")
        .resource(resource)
        .create();
  }

  /**
   * A status as the controller writes it for the spec of that generation, held back for {@link
   * #PROBLEM} or not as the phase says; without observedGeneration for null.
   */
  private static Map<String, Object> reported(Long observedGeneration, String phase) {
    Map<String, Object> status = new LinkedHashMap<>();
    status.put("phase", phase);
    status.put("problems", phase.equals("Invalid") ? List.of(PROBLEM) : List.of());
    if (observedGeneration != null) status.put("observedGeneration", observedGeneration);
    return status;
  }

  /** The AirlockVersion the cluster holds under that name; null for none. */
  private GenericKubernetesResource inCluster(String name) {
    return client
        .genericKubernetesResources(ClusterSyncService.AIRLOCK_VERSIONS)
        .inNamespace("aisolate")
        .withName(name)
        .get();
  }
}
