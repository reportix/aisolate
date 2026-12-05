package com.reportix.aisolate.controller.reconciler;

import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.controller.api.v1.Airlock;
import com.reportix.aisolate.controller.api.v1.AirlockVersion;
import com.reportix.aisolate.controller.render.LendingSecrets;
import com.reportix.aisolate.controller.render.Renderer;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.Secret;
import io.javaoperatorsdk.operator.api.config.informer.InformerEventSourceConfiguration;
import io.javaoperatorsdk.operator.api.reconciler.EventSourceContext;
import io.javaoperatorsdk.operator.processing.event.ResourceID;
import io.javaoperatorsdk.operator.processing.event.source.EventSource;
import io.javaoperatorsdk.operator.processing.event.source.informer.InformerEventSource;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * How a change reaches the reconcilers: a document can change the release of its own space, so it
 * maps to the airlocks of that space and to the versions of its airlock (and a Space to the Spaces,
 * which discovery lists together); a Global changes every release, so it maps to every primary; a
 * Deployment maps to the AirlockVersion that owns it. A lending crosses spaces: an Airlock maps to
 * the Airlocks that lend to it and to its borrowers' versions, and a lending Secret to the Airlock
 * that owns it and to the versions of both its airlocks.
 */
public final class ReleaseEvents {

  /**
   * What both lending Secret sources watch, and nothing else: the version's own lending Secret, the
   * token and audit Secrets bear another role and stay out of the controller's cache.
   */
  static final String LENDING_ROLE = Renderer.ROLE + "=" + LendingSecrets.ROLE_LENDING;

  /**
   * A status patch bumps no generation: only a document change is a new revision of the release.
   */
  static <R extends HasMetadata> boolean generationChanged(R before, R after) {
    Long b = before.getMetadata().getGeneration();
    Long a = after.getMetadata().getGeneration();
    return b == null || a == null || !b.equals(a);
  }

  /** Every document change of {@code kind} triggers every primary in the cache. */
  public static <R extends HasMetadata, P extends HasMetadata> EventSource<R, P> all(
      Class<R> kind, EventSourceContext<P> context) {
    return new InformerEventSource<>(
        InformerEventSourceConfiguration.from(kind, context.getPrimaryResourceClass())
            .withSecondaryToPrimaryMapper(resource ->
                context
                    .getPrimaryCache()
                    .list()
                    .map(ResourceID::fromResource)
                    .collect(Collectors.toSet()))
            .withOnUpdateFilter((newer, older) -> generationChanged(older, newer))
            .build());
  }

  /**
   * A change of {@code kind} triggers the primaries keyed by what it names: the airlocks of the
   * space it names, the versions of the airlock it names; the release of that space is all it can
   * change. A primary that moves maps through its old and its new self, so the siblings of both
   * hear of it.
   */
  public static <R extends HasMetadata, P extends HasMetadata> EventSource<R, P> keyed(
      Class<R> kind,
      Function<R, String> keyNamed,
      Function<P, String> keyOf,
      EventSourceContext<P> context) {
    return new InformerEventSource<>(
        configureKeyed(
            kind,
            context.getPrimaryResourceClass(),
            keyNamed,
            keyOf,
            () -> context.getPrimaryCache().list()));
  }

  /** The primaries come from {@code primaries}: the cache, or a list in a test. */
  static <R extends HasMetadata, P extends HasMetadata>
      InformerEventSourceConfiguration<R> configureKeyed(
          Class<R> kind,
          Class<P> primary,
          Function<R, String> keyNamed,
          Function<P, String> keyOf,
          Supplier<Stream<P>> primaries) {
    return InformerEventSourceConfiguration.from(kind, primary)
        .withSecondaryToPrimaryMapper(
            resource -> keyedBy(keyNamed.apply(resource), keyOf, primaries.get()))
        .withOnUpdateFilter((newer, older) -> generationChanged(older, newer))
        .build();
  }

  /** The ids of the primaries keyed {@code key}; none when nothing is named. */
  static <P extends HasMetadata> Set<ResourceID> keyedBy(
      String key, Function<P, String> keyOf, Stream<P> primaries) {
    return key == null ? Set.of() : keyedByAny(Set.of(key), keyOf, primaries);
  }

  /** The ids of the primaries keyed by one of {@code keys}; a primary keyed by nothing is none. */
  static <P extends HasMetadata> Set<ResourceID> keyedByAny(
      Set<String> keys, Function<P, String> keyOf, Stream<P> primaries) {
    return primaries
        .filter(p -> {
          // An immutable set throws on contains(null): a primary without a spec is keyed by none
          String key = keyOf.apply(p);
          return key != null && keys.contains(key);
        })
        .map(ResourceID::fromResource)
        .collect(Collectors.toSet());
  }

  /**
   * A change of an Airlock triggers the Airlocks whose block lends to it, whatever space their
   * entry names: the lender's pass decides whether the entry holds, so a borrower that left the
   * space named, or was deleted, still brings that pass, which removes the lending's Secret.
   */
  public static EventSource<Airlock, Airlock> lenders(EventSourceContext<Airlock> context) {
    return new InformerEventSource<>(configureLenders(() -> context.getPrimaryCache().list()));
  }

  /** The Airlocks come from {@code airlocks}: the cache, or a list in a test. */
  static InformerEventSourceConfiguration<Airlock> configureLenders(
      Supplier<Stream<Airlock>> airlocks) {
    return InformerEventSourceConfiguration.from(Airlock.class, Airlock.class)
        .withSecondaryToPrimaryMapper(borrower -> {
          String name = borrower.getMetadata().getName();
          if (name == null) return Set.of();
          return airlocks
              .get()
              .filter(lender -> borrowersNamedBy(lender).contains(name))
              .map(ResourceID::fromResource)
              .collect(Collectors.toSet());
        })
        .withOnUpdateFilter((newer, older) -> generationChanged(older, newer))
        .build();
  }

  /**
   * A change of a lending Secret triggers the Airlock that owns it, the one writer of it: a Secret
   * deleted by hand is made anew, and one whose labels were edited by hand is written back. Its
   * owner reference, not its labels, names that Airlock, since a hand can edit a label to name
   * another.
   */
  public static EventSource<Secret, Airlock> lendingSecretsOwned(
      EventSourceContext<Airlock> context) {
    return new InformerEventSource<>(
        configureLendingSecretsOwned(context.getPrimaryResourceClass()));
  }

  /** The default mapper follows the owner references of the lender's kind; no update filter. */
  static InformerEventSourceConfiguration<Secret> configureLendingSecretsOwned(
      Class<Airlock> lender) {
    return InformerEventSourceConfiguration.from(Secret.class, lender)
        .withLabelSelector(LENDING_ROLE)
        .build();
  }

  /**
   * A change of an Airlock triggers its own versions and the versions of every airlock its block
   * lends to, whatever space the entry names: what a lending gives both sides is resolved again in
   * each version's pass. An entry removed reaches its former borrower through its old self, and
   * through the delete of the lending's Secret, which the lender's pass prunes.
   */
  public static EventSource<Airlock, AirlockVersion> airlockAndItsBorrowers(
      EventSourceContext<AirlockVersion> context) {
    return new InformerEventSource<>(
        configureAirlockAndItsBorrowers(() -> context.getPrimaryCache().list()));
  }

  /** The versions come from {@code versions}: the cache, or a list in a test. */
  static InformerEventSourceConfiguration<Airlock> configureAirlockAndItsBorrowers(
      Supplier<Stream<AirlockVersion>> versions) {
    return InformerEventSourceConfiguration.from(Airlock.class, AirlockVersion.class)
        .withSecondaryToPrimaryMapper(airlock -> {
          Set<String> airlocks = new HashSet<>(borrowersNamedBy(airlock));
          airlocks.add(airlock.getMetadata().getName());
          return keyedByAny(airlocks, ReleaseEvents::airlockNamedBy, versions.get());
        })
        .withOnUpdateFilter((newer, older) -> generationChanged(older, newer))
        .build();
  }

  /**
   * A change of a lending Secret triggers the versions of its lender and of its borrower, from its
   * labels: the lender's pass writes it when a lending is made or changes and deletes it when the
   * lending is withdrawn, so both sides render again from the resources and take its value anew. A
   * label is only a key here: a version's pass reads no lending from it.
   */
  public static EventSource<Secret, AirlockVersion> lendingSecretsOfVersions(
      EventSourceContext<AirlockVersion> context) {
    return new InformerEventSource<>(
        configureLendingSecretsOfVersions(() -> context.getPrimaryCache().list()));
  }

  /** No update filter: a Secret has no generation, and its data is the change. */
  static InformerEventSourceConfiguration<Secret> configureLendingSecretsOfVersions(
      Supplier<Stream<AirlockVersion>> versions) {
    return InformerEventSourceConfiguration.from(Secret.class, AirlockVersion.class)
        .withLabelSelector(LENDING_ROLE)
        .withSecondaryToPrimaryMapper(secret -> {
          Map<String, String> labels = secret.getMetadata().getLabels();
          Set<String> airlocks =
              labels == null
                  ? Set.of()
                  : Stream.of(labels.get(Renderer.AIRLOCK), labels.get(LendingSecrets.BORROWER))
                      .filter(Objects::nonNull)
                      .collect(Collectors.toSet());
          return keyedByAny(airlocks, ReleaseEvents::airlockNamedBy, versions.get());
        })
        .build();
  }

  /**
   * The airlocks {@code lender}'s block names, whatever space each entry names; none while it has
   * no spec or no block, and an entry naming none adds none. A version's pass finds its lenders by
   * this same rule ({@link Releases#lendingOf}), so a lender's change wakes the versions whose pass
   * reads its lendings.
   */
  static Set<String> borrowersNamedBy(Airlock lender) {
    AirlockDocument.Spec spec = lender.getSpec();
    if (spec == null || spec.lending() == null) return Set.of();
    return spec.lending().to().stream()
        .map(AirlockDocument.Borrower::airlock)
        .filter(Objects::nonNull)
        .collect(Collectors.toSet());
  }

  /**
   * A change of {@code kind} triggers the one primary it names, in the namespace it changed in; the
   * other primaries have no business with it.
   */
  public static <R extends HasMetadata, P extends HasMetadata> EventSource<R, P> oneNamed(
      Class<R> kind, Class<P> primary, Function<R, String> named) {
    return new InformerEventSource<>(configureOneNamed(kind, primary, named));
  }

  static <R extends HasMetadata, P extends HasMetadata>
      InformerEventSourceConfiguration<R> configureOneNamed(
          Class<R> kind, Class<P> primary, Function<R, String> named) {
    return InformerEventSourceConfiguration.from(kind, primary)
        .withSecondaryToPrimaryMapper(resource -> {
          String name = named.apply(resource);
          return name == null
              ? Set.of()
              : Set.of(new ResourceID(name, resource.getMetadata().getNamespace()));
        })
        .withOnUpdateFilter((newer, older) -> generationChanged(older, newer))
        .build();
  }

  /** The Space {@code airlock} names; null while it has no spec or names none. */
  public static String spaceNamedBy(Airlock airlock) {
    return airlock.getSpec() == null ? null : airlock.getSpec().space();
  }

  /** The Airlock {@code version} names; null while it has no spec or names none. */
  public static String airlockNamedBy(AirlockVersion version) {
    return version.getSpec() == null ? null : version.getSpec().airlock();
  }

  /** An owned object triggers its owner; every update counts, so its status changes too. */
  public static <R extends HasMetadata, P extends HasMetadata> EventSource<R, P> owned(
      Class<R> kind, EventSourceContext<P> context) {
    return new InformerEventSource<>(configureOwned(kind, context.getPrimaryResourceClass()));
  }

  /** The default mapper follows the owner references of the primary's kind; no update filter. */
  static <R extends HasMetadata> InformerEventSourceConfiguration<R> configureOwned(
      Class<R> kind, Class<? extends HasMetadata> primary) {
    return InformerEventSourceConfiguration.from(kind, primary).build();
  }

  private ReleaseEvents() {}
}
