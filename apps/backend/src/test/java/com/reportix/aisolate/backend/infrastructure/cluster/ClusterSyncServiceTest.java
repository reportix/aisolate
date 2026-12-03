package com.reportix.aisolate.backend.infrastructure.cluster;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.deploy.DeployResultDTO.Cluster;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.config.GlobalDocument;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.Status;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.http.RecordedRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

// A cluster of its own for each test: what one test tells the API server to answer, and what it
// leaves there, never reaches the next.
@EnableKubernetesMockClient(crud = true)
class ClusterSyncServiceTest {

  KubernetesClient client; // injected by the mock server extension
  KubernetesMockServer server;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String PATH = "/apis/aisolate.dev/v1/namespaces/aisolate/spaces";

  private static final String VERSIONS =
      "/apis/aisolate.dev/v1/namespaces/aisolate/airlockversions";

  /** The AirlockVersion of the version summer, which guest built from v1 of hr-contracts. */
  private static final String BUILT = "hr-contracts-summer";

  private static final List<String> TESTERS = List.of("guest@example.com", "eric@example.com");

  private static final Space SPACE =
      new Space(
          "hr-acme",
          "HR Acme",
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

  private static final Airlock CONTRACTS =
      new Airlock(
          "hr-contracts",
          "hr-acme",
          1,
          2,
          "jasmine",
          null,
          null,
          null,
          new AirlockFormDTO(
              "hr-contracts", "HR contracts", "", List.of(), List.of("*"), null, null, null));

  private final SpaceRepository spaces = mock(SpaceRepository.class);
  private final AirlockRepository airlocks = mock(AirlockRepository.class);
  private final AirlockVersionRepository versions = mock(AirlockVersionRepository.class);
  private final GlobalRepository globals = mock(GlobalRepository.class);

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

  // Review Focus 1. Helm installs a chart's CRDs on the first install only, so an upgraded install
  // may keep the AirlockVersion definition of before drafts. Such an API server prunes spec.draft
  // in silence, and the draft would answer everyone its airlock admits.
  @ParameterizedTest
  @ValueSource(strings = {"created", "updated"})
  void
      givenAClusterThatDropsSpecDraft_whenADraftIsApplied_thenTheResourceIsDeletedAndTheSyncFailsSayingWhy(
          String how) throws InterruptedException {
    // Arrange: an API server that answers a write of an AirlockVersion without its spec.draft.
    // Created: the draft is new to the cluster. Updated: the cluster holds it without the block,
    // as an apply whose delete failed would have left it
    if (how.equals("updated")) {
      create(BUILT);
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

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert: the last thing the backend asked of the cluster is to take the draft away, and the
    // caller is told what to do about it
    RecordedRequest last = server.getLastRequest();
    assertThat(last.getMethod()).isEqualTo("DELETE");
    assertThat(last.getPath()).isEqualTo(VERSIONS + "/" + BUILT);
    assertThat(inCluster(BUILT)).isNull();
    assertThat(outcome)
        .isEqualTo(
            Cluster.failed(
                "the cluster's AirlockVersion definition is older than this backend and drops"
                    + " spec.draft: apply this release's CRDs, then save again"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"guest@example.com,eric@example.com", ""})
  void givenAClusterThatKeepsSpecDraft_whenADraftIsApplied_thenApplied(String testers) {
    // Arrange: its testers, or none at all, which is a draft nobody can ask and still a draft
    List<String> sent = testers.isEmpty() ? List.of() : List.of(testers.split(","));
    ClusterSyncService sync = syncOf(opened(), built(Built.State.DRAFT, sent));

    // Act
    Cluster outcome = sync.sync("hr-acme");

    // Assert
    assertThat(outcome).isEqualTo(Cluster.ok());
    List<String> stored = inCluster(BUILT).get("spec", "draft", "testers");
    assertThat(stored).isEqualTo(sent);
  }

  /** The request's resource as an API server that knows no spec.draft answers it. */
  private static String withoutDraft(RecordedRequest request) {
    ObjectNode resource = (ObjectNode) JSON.readTree(request.getUtf8Body());
    ((ObjectNode) resource.path("spec")).remove("draft");
    return JSON.writeValueAsString(resource);
  }

  /** The sync of hr-acme over this test's cluster, its airlock hr-contracts holding these rows. */
  private ClusterSyncService syncOf(Row... rows) {
    when(spaces.require("hr-acme")).thenReturn(SPACE);
    when(airlocks.list("hr-acme")).thenReturn(List.of(CONTRACTS));
    when(versions.listInSpace("hr-acme")).thenReturn(List.of(rows));
    when(globals.document()).thenReturn(GlobalDocument.empty());
    return new ClusterSyncService(
        new ClusterProperties("aisolate"),
        new StaticListableBeanFactory(Map.of("client", client))
            .getBeanProvider(KubernetesClient.class),
        spaces,
        airlocks,
        versions,
        globals,
        event -> {});
  }

  /** v1 of hr-contracts as a developer deployed it and opened it for building. */
  private static Row opened() {
    return new Row(
        "hr-contracts",
        "hr-acme",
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
            List.of(new JarInspector.Tool("read_records", "", "hr-tools", "acme_hr")),
            List.of(),
            List.of(),
            "java"),
        true,
        null);
  }

  /** The version summer that guest built from v1, in that state. */
  private static Row built(Built.State state, List<String> testers) {
    return new Row(
        "hr-contracts",
        "hr-acme",
        "summer",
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

  /** The AirlockVersion the cluster holds under that name; null for none. */
  private GenericKubernetesResource inCluster(String name) {
    return client
        .genericKubernetesResources(ClusterSyncService.AIRLOCK_VERSIONS)
        .inNamespace("aisolate")
        .withName(name)
        .get();
  }
}
