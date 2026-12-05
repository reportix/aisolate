package com.reportix.aisolate.controller.reconciler;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.Borrowing;
import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Metadata;
import com.reportix.aisolate.controller.api.v1.Airlock;
import com.reportix.aisolate.controller.api.v1.AirlockVersion;
import com.reportix.aisolate.controller.api.v1.Global;
import com.reportix.aisolate.controller.api.v1.ResourceStatus;
import com.reportix.aisolate.controller.api.v1.Space;
import com.reportix.aisolate.controller.release.Lendings;
import com.reportix.aisolate.controller.release.Release;
import com.reportix.aisolate.controller.render.ControllerProperties;
import com.reportix.aisolate.controller.render.LendingSecrets;
import com.reportix.aisolate.controller.render.LendingView;
import com.reportix.aisolate.controller.render.Owners;
import com.reportix.aisolate.controller.render.Renderer;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.KubernetesResourceList;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.Service;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.apps.DeploymentStatus;
import io.fabric8.kubernetes.api.model.networking.v1.Ingress;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.FilterWatchListDeletable;
import io.fabric8.kubernetes.client.dsl.NonDeletingOperation;
import io.fabric8.kubernetes.client.dsl.Resource;
import io.javaoperatorsdk.operator.api.reconciler.ErrorStatusUpdateControl;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * What every reconciler shares: a space as one release, the render, create-or-apply, the prune.
 * Each pass reads the API (not a cache) so the four kinds are seen together.
 */
@Slf4j
@RequiredArgsConstructor
public class Releases {

  public static final String FIELD_MANAGER = "aisolate-controller";

  /** The kinds a render produces: what a pass deletes once the render stops producing it. */
  private static final List<Class<? extends HasMetadata>> RENDERED_KINDS =
      List.of(
          ConfigMap.class,
          Secret.class,
          Deployment.class,
          Service.class,
          Ingress.class,
          NetworkPolicy.class);

  /** Writes one object: creates it when missing, brings it to the desired state otherwise. */
  public interface Applier {
    HasMetadata apply(NonDeletingOperation<HasMetadata> object);
  }

  /**
   * Server-side apply, this controller as the field manager, conflicts forced: it owns these. The
   * apply creates a missing object too: a plain create would leave every field to the client's own
   * manager, and a field the renderer stops emitting would then never leave the object.
   */
  public static final Applier BY_SERVER_SIDE_APPLY =
      object -> object.fieldManager(FIELD_MANAGER).forceConflicts().serverSideApply();

  /** Create, else update: the CRUD mock server of the tests speaks no apply-patch. */
  public static final Applier BY_UPDATE = object -> object.createOr(NonDeletingOperation::update);

  private final KubernetesClient client;
  private final Renderer renderer;
  private final String namespace;
  private final Applier applier;
  private final ControllerProperties settings;

  /** Every lending's secret is drawn from it: the platform's source, which seeds itself. */
  private final SecureRandom random = new SecureRandom();

  /**
   * The Global and every Space, Airlock and AirlockVersion of the namespace, listed in one pass; an
   * install without a Global reads as an empty one.
   */
  public record Snapshot(
      GlobalDocument global,
      List<Space> spaces,
      List<Airlock> airlocks,
      List<AirlockVersion> versions) {

    /** The Space {@code airlock} names; empty while either does not exist. */
    public Optional<String> findSpaceOf(String airlock) {
      return airlocks.stream()
          .filter(a -> name(a).equals(airlock) && a.getSpec() != null)
          .map(a -> a.getSpec().space())
          .filter(space -> spaces.stream().anyMatch(s -> name(s).equals(space)))
          .findFirst();
    }

    /** The Airlock {@code version} names; empty while either does not exist. */
    public Optional<String> findAirlockOf(String version) {
      return versions.stream()
          .filter(v -> name(v).equals(version) && v.getSpec() != null)
          .map(v -> v.getSpec().airlock())
          .filter(airlock -> airlocks.stream().anyMatch(a -> name(a).equals(airlock)))
          .findFirst();
    }
  }

  // Every pass lists the namespace and re-validates; cache by resourceVersion if the
  // versions grow many
  public Snapshot read() {
    Global global =
        client.resources(Global.class).inNamespace(namespace).withName(GlobalDocument.NAME).get();
    return new Snapshot(
        global == null
            ? GlobalDocument.empty()
            : new GlobalDocument(new Metadata(GlobalDocument.NAME), global.getSpec()),
        client.resources(Space.class).inNamespace(namespace).list().getItems(),
        client.resources(Airlock.class).inNamespace(namespace).list().getItems(),
        client.resources(AirlockVersion.class).inNamespace(namespace).list().getItems());
  }

  /** One space's release: a broken space elsewhere leaves it alone. */
  public Release load(Snapshot snapshot, String space) {
    return Release.of(
        space,
        snapshot.global(),
        snapshot.spaces(),
        snapshot.airlocks(),
        snapshot.versions(),
        settings.egress(),
        settings.llms().bedrock().crossRegion(),
        settings.otlpEndpoint(),
        settings.auditEnabled());
  }

  /** What discovery lists to a chat client, every space whose release loads, and its pods. */
  public List<HasMetadata> renderDiscovery(Snapshot snapshot) {
    List<Configuration> valid = new ArrayList<>();
    for (Space space : snapshot.spaces()) {
      Release release = load(snapshot, space.getMetadata().getName());
      if (release.valid()) {
        valid.add(release.configuration());
      }
    }
    // Not the controller of it: several owners, and garbage collection waits for the last one.
    List<OwnerReference> owners =
        snapshot.spaces().stream()
            .map(space ->
                new OwnerReferenceBuilder()
                    .withApiVersion(space.getApiVersion())
                    .withKind(space.getKind())
                    .withName(name(space))
                    .withUid(space.getMetadata().getUid())
                    .build())
            .toList();
    return renderer.renderDiscovery(valid, owners);
  }

  /**
   * The versions of {@code airlocks} the release leaves out, each told: such a version serves no
   * one until it is valid again.
   */
  public static List<String> heldBack(Snapshot snapshot, Release release, Set<String> airlocks) {
    return snapshot.versions().stream()
        .filter(v -> v.getSpec() != null && airlocks.contains(v.getSpec().airlock()))
        .map(Releases::name)
        .filter(v -> !release.serves("AirlockVersion", v))
        .sorted()
        .map(v -> "AirlockVersion " + v + " is held back: " + HELD_BACK)
        .toList();
  }

  /**
   * Why a held-back version runs nothing: its pods hold the roles that may ask, which the documents
   * may narrow.
   */
  public static final String HELD_BACK = "it serves no one until it is valid again";

  /** {@code lending}: what its pods read of lending, from {@link #lendingOf}. */
  public List<HasMetadata> render(
      Release release, String version, Owners owners, LendingView lending) {
    return renderer.render(release.configuration(), version, owners, lending);
  }

  /**
   * What one version's pods read of lending, and what it lists and may not borrow.
   *
   * @param problems one sentence per borrowed tool it lists and is not given, for its status
   */
  public record VersionLending(LendingView view, List<String> problems) {
    public VersionLending {
      problems = List.copyOf(problems);
    }
  }

  /**
   * What {@code version} lends and what its airlock is lent, resolved from this snapshot's Airlocks
   * and releases alone, and the borrowed tools it lists that it is not given. Who lends what to
   * whom, from which version and at which address never comes from a lending Secret: a Secret gives
   * the value alone, matched to a lending by name, and only when the lending Airlock of the
   * snapshot's uid owns it. So a Secret no block names, or one another Airlock owns, reaches no pod
   * and opens no path.
   *
   * <p>A lending whose Secret gives no value yet is still lent: the borrower is not told otherwise
   * while the lender's pass has yet to write it, and no pod holds anything of it until then.
   *
   * @param release the release of the version's space, loaded from {@code snapshot}, which serves
   *     it
   */
  public VersionLending lendingOf(Snapshot snapshot, Release release, String version) {
    AirlockVersionDocument served = release.configuration().airlockVersions().get(version);
    // A gateway runs no tool: it lends nothing and borrows nothing
    if (served.isGateway()) {
      return new VersionLending(LendingView.NONE, List.of());
    }
    String airlock = served.spec().airlock();
    String label = served.spec().version();
    // Only the lending version's pod answers a lending: the airlock's other versions, a draft
    // among them, lend nothing
    List<Lendings.Live> lends =
        Lendings.resolve(airlock, snapshot.airlocks(), release).live().stream()
            .filter(lending -> lending.version().equals(label))
            .toList();
    List<Lendings.Live> lentToIt = lendingsTo(snapshot, release, airlock);

    List<LendingView.Lent> lent = new ArrayList<>();
    Map<String, Secret> ownSecrets = listLendingSecrets(Renderer.AIRLOCK, airlock, lends);
    for (Lendings.Live lending : lends) {
      String secret = readLendingSecret(snapshot, ownSecrets, lending);
      // Until the lender's pass writes it; that write's event brings this pass back
      if (secret != null) {
        lent.add(
            new LendingView.Lent(
                lending.borrowerSpace(),
                lending.borrower(),
                lending.tools(),
                LendingSecrets.sha256Hex(secret)));
      }
    }

    Map<String, List<String>> lentTools = new LinkedHashMap<>();
    lentToIt.forEach(lending -> lentTools.put(lending.lender(), lending.tools()));
    Borrowing.Checked checked =
        Borrowing.check(served.tools(), lentTools, settings.lending().maxAirlocks());
    List<LendingView.Borrowed> borrowed = new ArrayList<>();
    Map<String, Secret> lentSecrets =
        listLendingSecrets(LendingSecrets.BORROWER, airlock, lentToIt);
    for (Lendings.Live lending : lentToIt) {
      String secret = readLendingSecret(snapshot, lentSecrets, lending);
      // Every chat version of the airlock holds every lending's secret, also one that lists
      // none of its tools: its tools are what this version lists and is given
      if (secret != null) {
        borrowed.add(
            new LendingView.Borrowed(
                lending.lenderSpace(),
                lending.lender(),
                lending.version(),
                secret,
                checked.admitted().getOrDefault(lending.lender(), List.of())));
      }
    }
    return new VersionLending(
        new LendingView(lent, borrowed),
        checked.problems().stream()
            .map(problem -> "AirlockVersion " + version + ": " + problem)
            .toList());
  }

  /**
   * The lendings to {@code airlock} that hold now: those of every other Airlock whose block names
   * it, each resolved as that Airlock's own pass resolves it, from its own space's release. Only
   * lendings whose borrower is {@code airlock} are kept, so what is not lent to it reads the same
   * whether the lending airlock does not exist, lacks the tool or lends it to another.
   *
   * @param own the release of {@code airlock}'s space, from the same snapshot
   */
  private List<Lendings.Live> lendingsTo(Snapshot snapshot, Release own, String airlock) {
    // Each space's release once per pass, the version's own already loaded
    Map<String, Release> releases = new HashMap<>();
    releases.put(own.configuration().airlocks().get(airlock).spec().space(), own);
    List<Lendings.Live> lendings = new ArrayList<>();
    for (Airlock lender : snapshot.airlocks()) {
      String name = name(lender);
      if (name.equals(airlock) || !namesInItsBlock(lender, airlock)) {
        continue;
      }
      snapshot
          .findSpaceOf(name)
          .map(space -> releases.computeIfAbsent(space, s -> load(snapshot, s)))
          .ifPresent(release ->
              Lendings.resolve(name, snapshot.airlocks(), release).live().stream()
                  .filter(lending -> lending.borrower().equals(airlock))
                  .forEach(lendings::add));
    }
    return lendings;
  }

  /** Whether {@code lender}'s block names {@code airlock}, whatever space it names. */
  private static boolean namesInItsBlock(Airlock lender, String airlock) {
    AirlockDocument.Spec spec = lender.getSpec();
    return spec != null
        && spec.lending() != null
        && spec.lending().to().stream().anyMatch(entry -> airlock.equals(entry.airlock()));
  }

  /**
   * The lending Secrets labelled {@code label=airlock} by name, listed only when {@code lendings}
   * needs one. The labels narrow the list and decide nothing: a Secret found is matched to a
   * lending by its name and read by its owner.
   */
  private Map<String, Secret> listLendingSecrets(
      String label, String airlock, List<Lendings.Live> lendings) {
    if (lendings.isEmpty()) {
      return Map.of();
    }
    return client
        .secrets()
        .inNamespace(namespace)
        .withLabel(Renderer.MANAGED_BY, "controller")
        .withLabel(Renderer.ROLE, LendingSecrets.ROLE_LENDING)
        .withLabel(label, airlock)
        .list()
        .getItems()
        .stream()
        .collect(Collectors.toMap(Releases::name, secret -> secret));
  }

  /**
   * The lending's secret, or null unless its Secret is owned by the lending Airlock whose uid the
   * snapshot holds: never a uid the Secret itself names.
   */
  private static String readLendingSecret(
      Snapshot snapshot, Map<String, Secret> secrets, Lendings.Live lending) {
    Secret found = secrets.get(lending.secretName());
    String uid =
        snapshot.airlocks().stream()
            .filter(a -> name(a).equals(lending.lender()))
            .map(a -> a.getMetadata().getUid())
            .findFirst()
            .orElse(null);
    return found == null ? null : LendingSecrets.read(found, lending, uid);
  }

  public void apply(List<HasMetadata> objects) {
    for (HasMetadata object : objects) {
      applier.apply(client.resource(object).inNamespace(namespace));
    }
  }

  /**
   * The lendings of {@code lender} that hold now, from this snapshot alone: every Airlock of the
   * namespace, and the release of the lender's own space. None while it or its space does not
   * exist.
   */
  public Lendings.Resolved resolveLendings(Snapshot snapshot, String lender) {
    return snapshot
        .findSpaceOf(lender)
        .map(space -> Lendings.resolve(lender, snapshot.airlocks(), load(snapshot, space)))
        .orElseGet(() -> new Lendings.Resolved(List.of(), List.of()));
  }

  /**
   * Writes the Secret of each lending of {@code live} that is missing or not as wanted. A value is
   * kept only from a Secret {@code lender} owns by uid, so whatever else bears the name gets a new
   * one. An unchanged lending writes nothing: a write is an event for both airlocks' versions. The
   * caller prunes first, with {@link LendingSecrets#named}: a refused write here leaves no
   * withdrawn lending's Secret behind.
   */
  public void ensureLendingSecrets(Airlock lender, List<Lendings.Live> live) {
    OwnerReference owner =
        Owners.of(List.of(lender)).of(lender.getKind(), name(lender)).orElseThrow();
    for (Lendings.Live lending : live) {
      Secret found = client.secrets().inNamespace(namespace).withName(lending.secretName()).get();
      String kept =
          found == null ? null : LendingSecrets.read(found, lending, lender.getMetadata().getUid());
      Secret wanted =
          LendingSecrets.build(
              lending, kept == null ? LendingSecrets.newSecret(random) : kept, owner, namespace);
      if (kept == null || differs(found, wanted)) {
        apply(List.of(wanted));
        log.info(
            "wrote Secret {}: {} lends to {}{}",
            lending.secretName(),
            lending.lender(),
            lending.borrower(),
            kept == null ? ", a new secret" : "");
      }
    }
  }

  /** What a write would change; a kept value is the same text, so the data compares whole. */
  private static boolean differs(Secret found, Secret wanted) {
    return !Objects.equals(found.getMetadata().getLabels(), wanted.getMetadata().getLabels())
        || !Objects.equals(
            found.getMetadata().getOwnerReferences(), wanted.getMetadata().getOwnerReferences())
        || !Objects.equals(found.getType(), wanted.getType())
        || !Objects.equals(found.getData(), wanted.getData());
  }

  /**
   * Deletes what the controller rendered for the {@code kind/name} owner and {@code keep} does not
   * name: an earlier render's objects. Each of the six lists asks the API for the objects of {@code
   * airlock} alone (the controller's label and the airlock's), not for the namespace's; the owner
   * reference then confirms whose they are. The backend's Secrets carry no managed-by label, so
   * they are never listed.
   *
   * @param airlock the airlock the owner belongs to, or is; null when unknown (a version without a
   *     spec), and then the namespace's objects are listed
   */
  public void deleteOwnedExcept(String kind, String name, String airlock, List<HasMetadata> keep) {
    Set<String> kept =
        keep.stream()
            .map(o -> o.getKind() + "/" + o.getMetadata().getName())
            .collect(Collectors.toSet());
    for (Class<? extends HasMetadata> type : RENDERED_KINDS) {
      for (HasMetadata object : listRendered(type, airlock)) {
        boolean owned =
            object.getMetadata().getOwnerReferences().stream()
                .anyMatch(owner -> kind.equals(owner.getKind()) && name.equals(owner.getName()));
        if (owned && !kept.contains(object.getKind() + "/" + object.getMetadata().getName())) {
          client.resource(object).delete();
          log.info(
              "deleted {} {}: {} {} no longer renders it",
              object.getKind(),
              object.getMetadata().getName(),
              kind,
              name);
        }
      }
    }
  }

  private <T extends HasMetadata> List<T> listRendered(Class<T> type, String airlock) {
    FilterWatchListDeletable<T, KubernetesResourceList<T>, Resource<T>> rendered =
        client.resources(type).inNamespace(namespace).withLabel(Renderer.MANAGED_BY, "controller");
    if (airlock != null) {
      rendered = rendered.withLabel(Renderer.AIRLOCK, airlock);
    }
    return rendered.list().getItems();
  }

  /** The new template's pods serving: not one pod of the old template still ready meanwhile. */
  public record Rollout(Integer readyReplicas, boolean complete) {}

  public Rollout readRollout(String deployment) {
    Deployment d = client.apps().deployments().inNamespace(namespace).withName(deployment).get();
    if (d == null || d.getStatus() == null) {
      return new Rollout(null, false);
    }
    DeploymentStatus status = d.getStatus();
    Long generation = d.getMetadata().getGeneration();
    int replicas = d.getSpec().getReplicas() == null ? 1 : d.getSpec().getReplicas();
    boolean observed =
        generation == null
            || (status.getObservedGeneration() != null
                && status.getObservedGeneration() >= generation);
    boolean complete =
        observed
            && Objects.equals(status.getUpdatedReplicas(), replicas)
            && Objects.equals(status.getReadyReplicas(), replicas)
            && (status.getUnavailableReplicas() == null || status.getUnavailableReplicas() == 0);
    return new Rollout(status.getReadyReplicas(), complete);
  }

  private static String name(HasMetadata resource) {
    return resource.getMetadata().getName();
  }

  /** The status patched only when it changed. */
  public static <R extends CustomResource<?, ResourceStatus>> UpdateControl<R> patchIfChanged(
      R resource, ResourceStatus status) {
    if (status.sameAs(resource.getStatus())) {
      return UpdateControl.noUpdate();
    }
    resource.setStatus(status);
    return UpdateControl.patchStatus(resource);
  }

  /** An apply the API server refused: said on the resource, not hidden behind the last good one. */
  public static <R extends CustomResource<?, ResourceStatus>>
      ErrorStatusUpdateControl<R> patchApplyFailed(R resource, Exception e) {
    resource.setStatus(
        ResourceStatus.invalid(
            resource.getMetadata().getGeneration(), List.of("apply failed: " + extractMessage(e))));
    return ErrorStatusUpdateControl.patchStatus(resource);
  }

  /** The API server's own words when it refused, else the exception's. */
  public static String extractMessage(Exception e) {
    if (e instanceof KubernetesClientException k
        && k.getStatus() != null
        && k.getStatus().getMessage() != null) {
      return k.getStatus().getMessage();
    }
    return String.valueOf(e.getMessage());
  }
}
