package com.reportix.aisolate.controller.reconciler.airlock;

import com.reportix.aisolate.controller.api.v1.Airlock;
import com.reportix.aisolate.controller.api.v1.AirlockVersion;
import com.reportix.aisolate.controller.api.v1.Global;
import com.reportix.aisolate.controller.api.v1.ResourceStatus;
import com.reportix.aisolate.controller.api.v1.Space;
import com.reportix.aisolate.controller.reconciler.ReleaseEvents;
import com.reportix.aisolate.controller.reconciler.Releases;
import com.reportix.aisolate.controller.release.Lendings;
import com.reportix.aisolate.controller.release.Release;
import com.reportix.aisolate.controller.render.LendingSecrets;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.ErrorStatusUpdateControl;
import io.javaoperatorsdk.operator.api.reconciler.EventSourceContext;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import io.javaoperatorsdk.operator.processing.event.source.EventSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;

/**
 * One airlock: whether its space's release loads, which of its versions it holds back, and the
 * secret of each of its lendings that holds. Those Secrets are all the airlock owns, and this is
 * their one writer; each of its versions runs its own pods.
 */
@RequiredArgsConstructor
public class AirlockReconciler implements Reconciler<Airlock> {

  private static final String KIND = "Airlock";

  private final Releases releases;

  @Override
  public UpdateControl<Airlock> reconcile(Airlock airlock, Context<Airlock> context) {
    String name = airlock.getMetadata().getName();
    Long generation = airlock.getMetadata().getGeneration();
    Releases.Snapshot snapshot = releases.read();
    Lendings.Resolved resolved = releases.resolveLendings(snapshot, name);
    // The secret of a lending that no longer holds goes here, before any write: a withdrawal never
    // waits on an unrelated write the API refuses, and a quota on Secrets gets its slot back first.
    // So does the pod pair the airlock ran of its own before versions, which an install upgraded
    // still holds until this sweeps it.
    // ponytail: six narrowed lists every pass; once no install predates versions, Secrets alone
    // need listing
    releases.deleteOwnedExcept(KIND, name, name, LendingSecrets.named(resolved.live()));
    releases.ensureLendingSecrets(airlock, resolved.live());
    String named = airlock.getSpec() == null ? null : airlock.getSpec().space();
    ResourceStatus status =
        snapshot
            .findSpaceOf(name)
            .map(space -> releases.load(snapshot, space))
            .map(release -> statusOf(snapshot, release, name, generation, resolved.notes()))
            .orElseGet(() ->
                ResourceStatus.orphaned(
                    generation,
                    named == null
                        ? "spec.space is required"
                        : "its Space " + named + " does not exist"));
    return Releases.patchIfChanged(airlock, status);
  }

  /**
   * A lending that does not hold now is stale, not wrong: the airlock stays {@code Ready}, and its
   * lending team reads why after the versions it holds back.
   */
  private static ResourceStatus statusOf(
      Releases.Snapshot snapshot,
      Release release,
      String name,
      Long generation,
      List<String> lendingNotes) {
    if (!release.serves(KIND, name)) {
      return ResourceStatus.invalid(generation, release.problemsOf(KIND, name));
    }
    List<String> problems = new ArrayList<>(Releases.heldBack(snapshot, release, Set.of(name)));
    problems.addAll(lendingNotes);
    return ResourceStatus.ready(release.configuration().revision(), generation, null, problems);
  }

  @Override
  public ErrorStatusUpdateControl<Airlock> updateErrorStatus(
      Airlock airlock, Context<Airlock> context, Exception e) {
    return Releases.patchApplyFailed(airlock, e);
  }

  /**
   * The Global changes every release; a Space or an Airlock changes the release of its own space,
   * so it reaches that space's airlocks; a version reaches the airlock it names, so a lending
   * version stopped, made a draft or deployed without a lent tool reaches its lender. An Airlock
   * also reaches the airlocks that lend to it, whatever space they name, so a borrower that left
   * that space or was deleted ends its lendings; a lending Secret reaches the airlock that owns it,
   * which makes it anew when it is deleted by hand.
   */
  @Override
  public List<EventSource<?, Airlock>> prepareEventSources(EventSourceContext<Airlock> context) {
    return List.of(
        ReleaseEvents.all(Global.class, context),
        ReleaseEvents.keyed(
            Space.class, s -> s.getMetadata().getName(), ReleaseEvents::spaceNamedBy, context),
        ReleaseEvents.keyed(
            Airlock.class, ReleaseEvents::spaceNamedBy, ReleaseEvents::spaceNamedBy, context),
        ReleaseEvents.lenders(context),
        ReleaseEvents.oneNamed(AirlockVersion.class, Airlock.class, ReleaseEvents::airlockNamedBy),
        ReleaseEvents.lendingSecretsOwned(context));
  }
}
