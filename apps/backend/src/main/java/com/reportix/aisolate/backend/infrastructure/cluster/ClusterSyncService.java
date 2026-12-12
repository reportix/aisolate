package com.reportix.aisolate.backend.infrastructure.cluster;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersion;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.Documents;
import com.reportix.aisolate.backend.domain.deploy.DeployResultDTO.Cluster;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.domain.space.SpacesDeletedDTO;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.ConfigurationLoader;
import com.reportix.aisolate.config.Names;
import com.reportix.aisolate.config.SpaceDocument;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.NonDeletingOperation;
import io.fabric8.kubernetes.client.dsl.Resource;
import io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The cluster follows the database: after a write, the space's documents (the Global, the Space,
 * then its Airlocks, then their AirlockVersions), each created or replaced, and every space again
 * now and then, so a failed apply heals. A version's code stays here: its pods fetch it from the
 * ingest port. Failures are reported, never thrown: the database is the source of truth.
 *
 * <p>Nothing is deleted from the cluster by a sync but the AirlockVersion of a version built in the
 * AIsolate UI that runs nothing any more (stopped, withdrawn or Invalid: it has no document), and
 * that of a draft the cluster would not keep to its testers ({@link #DROPS_DRAFT}). What runs
 * nothing is removed before the space's documents are applied, and whatever becomes of them and of
 * the Global. A draft is tried on the cluster, as a server-side dry run, before it is stored there.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ClusterSyncService implements AutoCloseable {

  static final ResourceDefinitionContext GLOBALS = buildContext("Global", "globals");
  static final ResourceDefinitionContext SPACES = buildContext("Space", "spaces");
  static final ResourceDefinitionContext AIRLOCKS = buildContext("Airlock", "airlocks");
  static final ResourceDefinitionContext AIRLOCK_VERSIONS =
      buildContext("AirlockVersion", "airlockversions");

  /** Under ingress-nginx's default 60 s read timeout, so the answer still reaches the caller. */
  public static final Duration PODS_PATIENCE = Duration.ofSeconds(45);

  /**
   * How long {@link #statusOf} waits for the API server to connect, and as long again for its
   * answer: a read gives up within about twice this, 4 s. A page waits for that read, and its
   * answer goes on without the state.
   */
  static final Duration GLANCE_PATIENCE = Duration.ofSeconds(2);

  /**
   * What a sync answers when the API server gave a draft back without {@code spec.draft}: it prunes
   * what its definition of AirlockVersion does not know, in silence, and Helm installs a chart's
   * CRDs on the first install only, so an upgraded install may still hold the older definition.
   * Such a draft would answer everyone its airlock admits.
   */
  static final String DROPS_DRAFT =
      "the cluster's AirlockVersion definition is older than this backend and drops spec.draft:"
          + " apply this release's CRDs, then save again";

  /**
   * Why a sync failed, for the failures the AIsolate UI explains to whoever wrote. A fixed word,
   * never the failure's text: a builder is told nothing else of the cluster.
   */
  public enum Reason {
    /** A draft came back from the API server without its testers: {@link #DROPS_DRAFT}. */
    DEFINITION_DROPS_DRAFT("definition-drops-draft");

    private final String word;

    Reason(String word) {
      this.word = word;
    }

    /** The word a response carries. */
    public String word() {
      return word;
    }
  }

  /**
   * What the sync after a write came to.
   *
   * @param reason why not, where there is a word for it; null when applied and for any other
   *     failure
   */
  public record Synced(boolean applied, Reason reason) {}

  /** A sync as its caller is told it, with the word for why it failed where there is one. */
  private record Outcome(Cluster cluster, Reason reason) {
    static Outcome of(Cluster cluster) {
      return new Outcome(cluster, null);
    }
  }

  /**
   * A space as the database holds it when its sync reads it.
   *
   * @param rows every version of the space's airlocks
   * @param documents what the space is rendered as: a version that runs nothing is not among them
   */
  private record Committed(List<AirlockVersionRepository.Row> rows, List<Object> documents) {}

  /**
   * A draft the cluster would not keep to its testers was kept out of it, and then what the cluster
   * holds under the draft's name could not be deleted: that failure is the cause. Its own type,
   * since the draft is kept out all the same and its builder is still told why.
   */
  private static final class KeptOutNotDeleted extends RuntimeException {
    KeptOutNotDeleted(RuntimeException notDeleted) {
      super(notDeleted.getMessage(), notDeleted);
    }

    RuntimeException notDeleted() {
      return (RuntimeException) getCause();
    }
  }

  private static final int CONFLICT_TRIES = 5;

  private static final Set<String> RENDERED_ROLES =
      Set.of(Names.AIRLOCK_ROLE, Names.TOOL_SERVER_ROLE);

  /** Each kind names its parent: the parent goes first. The Global has its own apply. */
  private static final List<Class<?>> APPLY_ORDER =
      List.of(SpaceDocument.class, AirlockDocument.class, AirlockVersionDocument.class);

  private static final Map<String, ResourceDefinitionContext> CONTEXTS =
      Map.of(
          "Global",
          GLOBALS,
          "Space",
          SPACES,
          "Airlock",
          AIRLOCKS,
          "AirlockVersion",
          AIRLOCK_VERSIONS);

  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  // The CRD's strings are plain: a null field must vanish, not become "null".
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .changeDefaultPropertyInclusion(
              inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
          .build();

  private final ClusterProperties properties;
  private final ObjectProvider<KubernetesClient> client;
  private final SpaceRepository spaces;
  private final AirlockRepository airlocks;
  private final AirlockVersionRepository versions;
  private final GlobalRepository globals;
  private final ApplicationEventPublisher events;
  private final Map<String, Object> spaceLocks = new ConcurrentHashMap<>();

  /** Every apply of the Global reads it under this lock, so the last one holds the latest. */
  private final Object globalLock = new Object();

  /**
   * The client {@link #statusOf} reads with, the shared one's configuration but for its patience
   * ({@link #glance()}); null until the first read, closed with this service.
   */
  private KubernetesClient glance;

  /** Syncs share it, a reset holds it alone: no sync applies rows it read before the reset. */
  private final ReadWriteLock resetLock = new ReentrantReadWriteLock();

  /**
   * After an AIsolate UI write committed: whether the cluster took the space, empty without one.
   * Why not is logged; the response only says so.
   */
  public Optional<Boolean> syncAfterWrite(String spaceId) {
    return syncAfterWriteSayingWhy(spaceId).map(Synced::applied);
  }

  /**
   * {@link #syncAfterWrite} for a write's answer, which also says why the space was not applied:
   * with the {@link Reason} of a failure that has one, whoever wrote.
   */
  public Optional<Synced> syncAfterWriteSayingWhy(String spaceId) {
    if (!properties.enabled()) {
      return Optional.empty();
    }
    Outcome outcome = syncSayingWhy(spaceId);
    Cluster cluster = outcome.cluster();
    if (!cluster.applied()) {
      log.warn("space {} not applied to the cluster: {}", spaceId, cluster.problem());
    }
    return Optional.of(new Synced(cluster.applied(), outcome.reason()));
  }

  /** After a write of a global LLM or data source: whether the cluster took the Global. */
  public Optional<Boolean> syncGlobalAfterWrite() {
    if (!properties.enabled()) {
      return Optional.empty();
    }
    resetLock.readLock().lock();
    try {
      applyGlobal(client.getObject());
      return Optional.of(true);
    } catch (RuntimeException failed) {
      log.warn("the Global could not be applied to the cluster", failed);
      return Optional.of(false);
    } finally {
      resetLock.readLock().unlock();
    }
  }

  /**
   * Heals what a failed apply left behind, an API server that was away included. The Global is
   * applied once, before the spaces; if it fails, their documents wait for the next round, and only
   * what runs nothing in them is removed.
   */
  @Scheduled(
      initialDelayString = "${aisolate.cluster.resync:PT5M}",
      fixedDelayString = "${aisolate.cluster.resync:PT5M}")
  public void resyncAll() {
    if (!properties.enabled()) {
      return;
    }
    // With no space yet, nothing else writes the Global.
    boolean globalApplied = syncGlobalAfterWrite().orElse(false);
    for (Space space : spaces.list()) {
      if (!globalApplied) {
        removeOnly(space.id());
        continue;
      }
      Cluster outcome = syncSpace(space.id());
      if (!outcome.applied()) {
        log.warn("space {} not applied to the cluster: {}", space.id(), outcome.problem());
      }
    }
  }

  /**
   * Everything of one space, the Global first. One space's syncs run one at a time, each reading
   * what is committed when it starts, so the last to apply holds every save that came before it.
   */
  public Cluster sync(String spaceId) {
    if (!properties.enabled()) {
      return Cluster.failed("no cluster configured");
    }
    return syncSayingWhy(spaceId).cluster();
  }

  private Outcome syncSayingWhy(String spaceId) {
    // Limit: per-JVM locks, as the chart runs one backend; Postgres advisory locks if it runs more.
    resetLock.readLock().lock();
    try {
      // Every airlock sees it: a space must never exist without it, so it goes before the space,
      // and a space is not applied over a Global that failed.
      try {
        applyGlobal(client.getObject());
      } catch (RuntimeException failed) {
        log.warn("the Global could not be applied to the cluster", failed);
        removeOnlyLocked(spaceId);
        return Outcome.of(Cluster.failed(describe(failed)));
      }
      return applySpaceLocked(spaceId);
    } finally {
      resetLock.readLock().unlock();
    }
  }

  /** One space with the same locks as {@link #sync}, for a caller that applied the Global. */
  private Cluster syncSpace(String spaceId) {
    resetLock.readLock().lock();
    try {
      return applySpaceLocked(spaceId).cluster();
    } finally {
      resetLock.readLock().unlock();
    }
  }

  /** {@link #removeOnlyLocked} with the same locks as {@link #sync}. */
  private void removeOnly(String spaceId) {
    resetLock.readLock().lock();
    try {
      removeOnlyLocked(spaceId);
    } finally {
      resetLock.readLock().unlock();
    }
  }

  private Outcome applySpaceLocked(String spaceId) {
    synchronized (spaceLocks.computeIfAbsent(spaceId, id -> new Object())) {
      return applySpace(spaceId);
    }
  }

  /**
   * All a space gets while the Global cannot be applied: what runs nothing in it leaves the
   * cluster, and none of its documents is applied. The API server may refuse the Global for as long
   * as it likes, and a version that was stopped must not keep its pods until it relents. Nothing is
   * answered: the caller is told of the Global, which failed first, and a failure here is in the
   * log.
   */
  private void removeOnlyLocked(String spaceId) {
    synchronized (spaceLocks.computeIfAbsent(spaceId, id -> new Object())) {
      try {
        removeWhatRunsNothing(client.getObject(), read(spaceId));
      } catch (RuntimeException failed) {
        log.warn(
            "space {}: what runs nothing could not be removed from the cluster", spaceId, failed);
      }
    }
  }

  private Committed read(String spaceId) {
    Space space = spaces.require(spaceId);
    List<Airlock> ofTheSpace = airlocks.list(spaceId);
    List<AirlockVersionRepository.Row> rows = versions.listInSpace(spaceId);
    return new Committed(rows, Documents.toDocuments(space, ofTheSpace, rows));
  }

  /**
   * One space: first what runs nothing is removed, then its documents are applied. The removal and
   * each draft fail on their own: the failure is kept, the rest goes on, and the sync fails at its
   * end. A document that is no draft stops the apply where it fails, as it always did. The caller
   * is told the first thing that failed; what failed after it is in the log. A draft kept out
   * because the cluster would not keep it to its testers gives the answer its {@link Reason},
   * whatever else failed before or after it.
   */
  private Outcome applySpace(String spaceId) {
    String problem = null;
    boolean draftDropped = false;
    try {
      Committed space = read(spaceId);
      List<Object> documents = space.documents();
      KubernetesClient k8s = client.getObject();
      // First, and whatever becomes of the applies: a version that runs nothing must not keep
      // its pods because the API server refuses another document of the space. Gone before the
      // version it follows is applied, it never runs beside that version's new code either.
      try {
        removeWhatRunsNothing(k8s, space);
      } catch (RuntimeException failed) {
        log.warn(
            "space {}: what runs nothing could not be removed from the cluster", spaceId, failed);
        problem = describe(failed);
      }
      for (Class<?> kind : APPLY_ORDER) {
        for (Object document : documents) {
          if (!kind.isInstance(document)) {
            continue;
          }
          if (document instanceof AirlockVersionDocument version
              && version.spec().draftTesters() != null) {
            // A draft that is not applied, kept out of the cluster or failed, holds nothing
            // back: the documents after it are what a developer deployed.
            try {
              if (!applyDraft(k8s, version)) {
                draftDropped = true;
                problem = problem == null ? DROPS_DRAFT : problem;
              }
            } catch (KeptOutNotDeleted failed) {
              // Kept out all the same, so its builder is told why. The delete that failed is the
              // sync's failure, as any other.
              draftDropped = true;
              log.warn(
                  "space {}: draft {} kept out of the cluster, and what the cluster holds under its"
                      + " name could not be deleted",
                  spaceId,
                  version.name(),
                  failed.notDeleted());
              problem = problem == null ? describe(failed.notDeleted()) : problem;
            } catch (RuntimeException failed) {
              log.warn("space {}: draft {} could not be applied", spaceId, version.name(), failed);
              problem = problem == null ? describe(failed) : problem;
            }
            continue;
          }
          createOrUpdate(
              k8s.genericKubernetesResources(CONTEXTS.get(ConfigurationLoader.kind(document)))
                  .inNamespace(properties.namespace())
                  .resource(toResource(document)));
        }
      }
      if (problem == null) {
        log.info(
            "space {} applied to namespace {}: {} document(s)",
            spaceId,
            properties.namespace(),
            documents.size());
        return Outcome.of(Cluster.ok());
      }
    } catch (RuntimeException failed) {
      log.warn("space {} could not be applied to the cluster", spaceId, failed);
      problem = problem == null ? describe(failed) : problem;
    }
    if (draftDropped) {
      log.warn("space {} not applied whole to the cluster: {}", spaceId, DROPS_DRAFT);
    }
    return new Outcome(
        Cluster.failed(problem), draftDropped ? Reason.DEFINITION_DROPS_DRAFT : null);
  }

  /**
   * A draft, tried on the cluster before it is stored there. An API server whose definition of
   * AirlockVersion is older than this backend stores a draft without {@code spec.draft} and says
   * nothing, and as stored it answers everyone its airlock admits. That must not exist, not even
   * for the moment before a delete, which may fail. So the write is first sent as a server-side dry
   * run: the API server validates and prunes as it would, answers what it would store, and stores
   * nothing. The write follows only if that answer names the testers the draft was sent with. One
   * more request for a draft; no other document is tried.
   *
   * <p>If the answer does not name them, nothing is written, and what the cluster holds under the
   * draft's name is deleted: an earlier state of the same version, which as stored is not this
   * draft either.
   *
   * <p>Like {@link #createOrUpdate} it creates, or updates over the latest resourceVersion, and
   * starts again when the controller's status write gets in between.
   *
   * @return whether the cluster holds the draft, kept to its testers
   * @throws KeptOutNotDeleted when the draft was kept out and what the cluster holds under its name
   *     could not be deleted
   */
  private boolean applyDraft(KubernetesClient k8s, AirlockVersionDocument draft) {
    for (int attempt = 1; ; attempt++) {
      try {
        return tryThenApply(k8s, draft);
      } catch (KubernetesClientException failed) {
        if (failed.getCode() != HttpURLConnection.HTTP_CONFLICT || attempt == CONFLICT_TRIES) {
          throw failed;
        }
      }
    }
  }

  /**
   * One go of {@link #applyDraft}.
   *
   * @throws KubernetesClientException with a 409 when the version read was replaced, or removed,
   *     before the write over it arrived
   * @throws KeptOutNotDeleted as {@link #applyDraft} does
   */
  private boolean tryThenApply(KubernetesClient k8s, AirlockVersionDocument draft) {
    var airlockVersions =
        k8s.genericKubernetesResources(AIRLOCK_VERSIONS).inNamespace(properties.namespace());
    List<String> testers = draft.spec().draftTesters();
    GenericKubernetesResource resource = toResource(draft);
    Resource<GenericKubernetesResource> named =
        airlockVersions.withName(resource.getMetadata().getName());
    GenericKubernetesResource stored;
    try {
      Resource<GenericKubernetesResource> creating = airlockVersions.resource(resource);
      if (!keepsTheTesters(testers, creating.dryRun().create())) {
        // The create would have gone through: the cluster holds nothing under this name.
        return false;
      }
      stored = creating.create();
    } catch (KubernetesClientException exists) {
      if (exists.getCode() != HttpURLConnection.HTTP_CONFLICT) {
        throw exists;
      }
      GenericKubernetesResource current = named.get();
      if (current == null) {
        throw exists;
      }
      // Over the version just read, for the dry run and for the write: neither reads again.
      resource.getMetadata().setResourceVersion(current.getMetadata().getResourceVersion());
      Resource<GenericKubernetesResource> updating = airlockVersions.resource(resource);
      if (!keepsTheTesters(testers, updating.dryRun().update())) {
        return keptOut(named);
      }
      stored = updating.update();
    }
    // The dry run is the first line and this the second. They are two requests, and the
    // definition can change between them (the CRDs replaced while the backend runs), so what the
    // API server answered the write with, which is what it stored, is read as well. Stored
    // without its testers the draft is deleted before the next document is applied.
    if (!keepsTheTesters(testers, stored)) {
      return keptOut(named);
    }
    return true;
  }

  /**
   * Deletes what the cluster holds under the name of a draft it would not keep to its testers.
   *
   * @return false: the cluster does not hold the draft
   * @throws KeptOutNotDeleted when the delete failed
   */
  private static boolean keptOut(Resource<GenericKubernetesResource> named) {
    try {
      named.delete();
    } catch (RuntimeException notDeleted) {
      throw new KeptOutNotDeleted(notDeleted);
    }
    return false;
  }

  /**
   * Whether the API server's answer names the testers the draft was sent with, an empty list
   * included: what a definition that knows {@code spec.draft} gives back, and an older one prunes.
   */
  private static boolean keepsTheTesters(List<String> testers, GenericKubernetesResource answer) {
    return testers.equals(answer.get("spec", "draft", "testers"));
  }

  /**
   * A built version that runs nothing has no document, and its AirlockVersion must leave the
   * cluster: the controller's pods go with the resource that owns them, and nothing else would ever
   * take it away. One list of the namespace, then a delete for each resource named as such a row of
   * this space. Whatever else the namespace holds is left alone: other spaces' versions, and a
   * resource no row names, which is not the backend's to judge. Version names are unique across the
   * install, so a name is this space's row or nobody's.
   *
   * <p>A resource the cluster will not delete does not keep the others: each is tried.
   *
   * @throws RuntimeException the first failure, once every resource was tried
   */
  private void removeWhatRunsNothing(KubernetesClient k8s, Committed space) {
    Set<String> rendered =
        space.documents().stream()
            .filter(AirlockVersionDocument.class::isInstance)
            .map(document -> ((AirlockVersionDocument) document).name())
            .collect(Collectors.toSet());
    Set<String> runNothing =
        space.rows().stream()
            .filter(row -> row.built() != null)
            .map(AirlockVersionRepository.Row::name)
            .filter(name -> !rendered.contains(name))
            .collect(Collectors.toSet());
    if (runNothing.isEmpty()) {
      // Most spaces: nothing was built in them, or all of it runs.
      return;
    }
    var resources =
        k8s.genericKubernetesResources(AIRLOCK_VERSIONS).inNamespace(properties.namespace());
    RuntimeException first = null;
    for (GenericKubernetesResource resource : resources.list().getItems()) {
      String name = resource.getMetadata().getName();
      if (!runNothing.contains(name)) {
        continue;
      }
      try {
        resources.withName(name).delete();
        log.info("AirlockVersion {} removed from the cluster: it runs nothing", name);
      } catch (RuntimeException failed) {
        log.warn("AirlockVersion {} runs nothing and was not removed: {}", name, describe(failed));
        first = first == null ? failed : first;
      }
    }
    if (first != null) {
      throw first;
    }
  }

  private void applyGlobal(KubernetesClient k8s) {
    synchronized (globalLock) {
      createOrUpdate(
          k8s.genericKubernetesResources(GLOBALS)
              .inNamespace(properties.namespace())
              .resource(toResource(globals.document())));
    }
  }

  /**
   * The document's resource, created from it when the cluster has none: the owner of the Secrets of
   * its data sources. An existing one is left as it is; the sync after the save updates it. A Space
   * or Airlock created here goes again if the save rolls back.
   *
   * @param document a Global, Space, Airlock or AirlockVersion document
   */
  public GenericKubernetesResource findOrCreate(Object document) {
    ResourceDefinitionContext kind = CONTEXTS.get(ConfigurationLoader.kind(document));
    var resources =
        client.getObject().genericKubernetesResources(kind).inNamespace(properties.namespace());
    GenericKubernetesResource resource = toResource(document);
    String name = resource.getMetadata().getName();
    GenericKubernetesResource existing = resources.withName(name).get();
    if (existing != null) {
      return existing;
    }
    GenericKubernetesResource created;
    try {
      created = resources.resource(resource).create();
    } catch (KubernetesClientException raced) {
      // A sync created it between the read and the create.
      if (raced.getCode() != HttpURLConnection.HTTP_CONFLICT) {
        throw raced;
      }
      return resources.withName(name).get();
    }
    // Not the Global: the install's, another save may already own Secrets by it.
    if (!GLOBALS.getKind().equals(kind.getKind())) {
      events.publishEvent(new ResourceCreated(kind, name, created.getMetadata().getUid()));
    }
    return created;
  }

  /**
   * The state the controller last reported on the AirlockVersion of that name for the spec it
   * holds: its {@code status.phase} and {@code status.problems}, read with one {@code GET}, which
   * the backend's Role allows, not tried again, and given up after {@link #GLANCE_PATIENCE} to
   * connect or as long again for the answer, about 4 s at most. Empty without a cluster, when the
   * cluster holds no such resource, when the controller has written no status on it yet or none for
   * its spec since the last save ({@link #ofTheCurrentSpec}), and when the read fails: the state is
   * an addition to an answer, which goes on without it. A failure is logged naming the resource and
   * the answer's code, or without an answer the class of what failed, never its body.
   *
   * @param name the AirlockVersion's {@code metadata.name}, {@code <airlock>-<version>}
   */
  public Optional<AirlockVersion.ClusterStatus> statusOf(String name) {
    if (!properties.enabled()) {
      return Optional.empty();
    }
    GenericKubernetesResource resource;
    try {
      resource =
          glance()
              .genericKubernetesResources(AIRLOCK_VERSIONS)
              .inNamespace(properties.namespace())
              .withName(name)
              .get();
    } catch (RuntimeException failed) {
      // The exception's message may quote what the API server answered: its code alone is logged,
      // else the class of what failed, which the client wraps in its own exception (a timeout).
      log.warn(
          "the state of AirlockVersion {} could not be read: {}",
          name,
          failed instanceof KubernetesClientException answered && answered.getCode() > 0
              ? "HTTP " + answered.getCode()
              : Objects.requireNonNullElse(failed.getCause(), failed).getClass().getSimpleName());
      return Optional.empty();
    }
    if (resource == null
        || !(resource.getAdditionalProperties().get("status") instanceof Map<?, ?> status)
        || !(status.get("phase") instanceof String phase)
        || !ofTheCurrentSpec(resource.getMetadata().getGeneration(), status)) {
      return Optional.empty();
    }
    List<String> problems =
        status.get("problems") instanceof List<?> listed
            ? listed.stream().filter(String.class::isInstance).map(String.class::cast).toList()
            : List.of();
    return Optional.of(new AirlockVersion.ClusterStatus(phase, problems));
  }

  /**
   * Whether the status is the controller's report on the spec the resource holds: its {@code
   * observedGeneration} is the resource's {@code metadata.generation}, which every change of the
   * spec raises. A status without it, beside a generation, says nothing of which spec it reports
   * on. A resource without a generation is taken as it is.
   */
  private static boolean ofTheCurrentSpec(Long generation, Map<?, ?> status) {
    if (generation == null) {
      return true;
    }
    return status.get("observedGeneration") instanceof Number observed
        && observed.longValue() >= generation;
  }

  /**
   * The shared client's configuration with no try again and {@link #GLANCE_PATIENCE}: the shared
   * client tries a 5xx again ten times, about 19 seconds, and waits 10 seconds for an answer, which
   * suit a sync and not a page. Built on the first read, from the shared client, which a cluster
   * configures.
   */
  private synchronized KubernetesClient glance() {
    if (glance == null) {
      int patience = (int) GLANCE_PATIENCE.toMillis();
      glance =
          new KubernetesClientBuilder()
              .withConfig(
                  new ConfigBuilder(client.getObject().getConfiguration())
                      .withRequestRetryBackoffLimit(0)
                      .withConnectionTimeout(patience)
                      .withRequestTimeout(patience)
                      .build())
              .build();
    }
    return glance;
  }

  /** The client of {@link #statusOf}, when one was built; the shared one is the context's. */
  @Override
  public synchronized void close() {
    if (glance != null) {
      glance.close();
      glance = null;
    }
  }

  /**
   * No row defines a resource a rolled-back save created. The uid guard keeps one someone deleted
   * and created again under its name since. It cannot keep one a same-id save adopted between the
   * rollback and this delete: that save's sync or the scheduled resync brings the resource back,
   * but garbage collection takes its Secrets, whose credentials wait for its next save. Failures
   * are logged: the controller runs it until the next reset.
   */
  @TransactionalEventListener(phase = TransactionPhase.AFTER_ROLLBACK)
  public void handleResourceCreated(ResourceCreated event) {
    try {
      Resource<GenericKubernetesResource> resource =
          client
              .getObject()
              .genericKubernetesResources(event.kind())
              .inNamespace(properties.namespace())
              .withName(event.name());
      GenericKubernetesResource current = resource.get();
      if (current != null && event.uid().equals(current.getMetadata().getUid())) {
        resource.delete();
      }
    } catch (RuntimeException failed) {
      log.warn(
          "{} {} could not be deleted: {}",
          event.kind().getKind(),
          event.name(),
          failed.getMessage());
    }
  }

  /**
   * The cluster's half of the reset, after the database's: the Secrets the Spaces and Airlocks name
   * (their data sources', LLMs' and tool servers'), then every such resource and every
   * AirlockVersion in the namespace; the controller's objects follow their owners. Waits for the
   * airlock and tool-server pods, so a deploy right after does not meet the old Deployments on
   * their way out.
   */
  public SpacesDeletedDTO.Cluster clear(Duration patience) {
    String namespace = properties.namespace();
    resetLock.writeLock().lock();
    try {
      KubernetesClient k8s = client.getObject();
      List<ResourceDefinitionContext> kinds = List.of(AIRLOCK_VERSIONS, AIRLOCKS, SPACES);
      // By name: the backend may create and delete Secrets, never list them.
      for (ResourceDefinitionContext kind : kinds) {
        for (GenericKubernetesResource resource :
            k8s.genericKubernetesResources(kind).inNamespace(namespace).list().getItems()) {
          for (String list : List.of("dataSources", "llms", "toolServers")) {
            if (resource.get("spec", list) instanceof List<?> rows) {
              rows.stream()
                  .filter(Map.class::isInstance)
                  .map(row -> ((Map<?, ?>) row).get("secretRef"))
                  .filter(String.class::isInstance)
                  .forEach(
                      ref -> k8s.secrets().inNamespace(namespace).withName((String) ref).delete());
            }
          }
        }
      }
      for (ResourceDefinitionContext kind : kinds) {
        // One by one: a collection delete needs the deletecollection verb as well.
        for (GenericKubernetesResource resource :
            k8s.genericKubernetesResources(kind).inNamespace(namespace).list().getItems()) {
          k8s.genericKubernetesResources(kind)
              .inNamespace(namespace)
              .withName(resource.getMetadata().getName())
              .delete();
        }
      }
      boolean podsGone = waitForPods(k8s, namespace, patience);
      log.info("namespace {} cleared; airlock and tool-server pods gone: {}", namespace, podsGone);
      return new SpacesDeletedDTO.Cluster(podsGone, null);
    } catch (RuntimeException failed) {
      log.warn("namespace {} could not be cleared", namespace, failed);
      return new SpacesDeletedDTO.Cluster(false, describe(failed));
    } finally {
      resetLock.writeLock().unlock();
    }
  }

  /**
   * Created, or updated over the latest resourceVersion. The space lock keeps this backend's own
   * syncs apart; the controller's status write between update's read and its PUT is still a 409:
   * read again and retry, as client-go's RetryOnConflict does, instead of leaving the cluster a
   * save behind.
   */
  static <T extends HasMetadata> void createOrUpdate(Resource<T> resource) {
    for (int attempt = 1; ; attempt++) {
      try {
        resource.createOr(NonDeletingOperation::update);
        return;
      } catch (KubernetesClientException failed) {
        if (failed.getCode() != HttpURLConnection.HTTP_CONFLICT || attempt == CONFLICT_TRIES) {
          throw failed;
        }
      }
    }
  }

  // Polls inside one request; an async status endpoint if pods outlive PODS_PATIENCE.
  private static boolean waitForPods(KubernetesClient k8s, String namespace, Duration patience) {
    long deadline = System.nanoTime() + patience.toNanos();
    while (true) {
      // The controller's own pod carries the role label too: only the two kinds it renders count.
      // Filtered here, not by an `in` selector, which the fabric8 test mock does not parse.
      boolean gone =
          k8s.pods().inNamespace(namespace).withLabel(Names.ROLE_LABEL).list().getItems().stream()
              .map(pod -> pod.getMetadata().getLabels().get(Names.ROLE_LABEL))
              .noneMatch(RENDERED_ROLES::contains);
      if (gone || System.nanoTime() >= deadline) {
        return gone;
      }
      try {
        Thread.sleep(Math.min(1000, patience.toMillis()));
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
  }

  /** One document as its resource: our frame (apiVersion, kind) around its metadata and spec. */
  private GenericKubernetesResource toResource(Object document) {
    Map<String, Object> fields = JSON.convertValue(document, MAP);
    GenericKubernetesResource resource = new GenericKubernetesResource();
    resource.setApiVersion(ConfigurationLoader.API_VERSION);
    resource.setKind(ConfigurationLoader.kind(document));
    resource.setMetadata(
        new ObjectMetaBuilder()
            .withName((String) ((Map<?, ?>) fields.get("metadata")).get("name"))
            .withNamespace(properties.namespace())
            .build());
    resource.setAdditionalProperty("spec", fields.get("spec"));
    return resource;
  }

  /** The failure's message, else its type: what the caller is told. */
  private static String describe(RuntimeException failed) {
    return failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage();
  }

  private static ResourceDefinitionContext buildContext(String kind, String plural) {
    return new ResourceDefinitionContext.Builder()
        .withGroup(ConfigurationLoader.GROUP)
        .withVersion("v1")
        .withKind(kind)
        .withPlural(plural)
        .withNamespaced(true)
        .build();
  }
}
