package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockNotFoundException;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built.State;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.ConflictException;
import com.reportix.aisolate.backend.domain.airlock.InvalidFormException;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.lending.LendingRecord;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.builder.BuilderProperties;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The steps that move a built version between its states (C3 of the builders' design): its builder
 * asks for publication, a developer of the space or the admin approves the request or refuses it,
 * its builder stops it and restarts it, and its builder, a developer or the admin withdraws it.
 * Each step is one transaction that locks the version's row, checks the state and the caller,
 * writes and records ({@link VersionEvents}); the state and the Invalid reason are read from the
 * row once its lock is held. What the cluster runs follows from the row: the sync after the step
 * renders a version that runs and removes one that runs nothing. A built version may lend or
 * borrow, and each step changes what it runs, so each marks its transaction for the lending record
 * ({@link LendingRecord#changed}).
 *
 * <p>The backend's one lock order, which every transaction follows for the locks it takes: the
 * names lock ({@code SpaceRepository#lockNames}) before any row; then the space's row, the
 * airlock's, the developer's version a built version follows, the built version's; and the lending
 * record's lock last, as the transaction commits ({@link LendingRecord#changed}). {@code approve}
 * takes the airlock's row first, for its count, and {@code restart} the space's and the followed
 * version's; the other steps lock the built version's row alone. A create, a deploy and a build
 * take the names lock first: a deploy then the airlock's row and its version's, a build the space's
 * and the version followed. The install's reset takes every lock of the order: the names lock,
 * every space's row, every airlock's, every developer's version, the built versions ({@code
 * SpaceService#deleteAll}). So the reset waits for a transaction under way at the first lock they
 * share, while it holds nothing that transaction waits for. An INSERT also takes a share lock on
 * the row its foreign key names, which only the reset's {@code FOR UPDATE} blocks: an airlock or a
 * version is inserted under the names lock, which the reset holds throughout, and a version's code
 * under that version's own row lock.
 *
 * <p>Who takes which step: {@code ask}, {@code stop} and {@code restart} are its builder's alone,
 * and anyone else, a developer and the admin included, is answered as for a version that does not
 * exist ({@link BuildService#requireOwn}). {@code withdraw} is its builder's, a developer's of the
 * space or the admin's. {@code approve} and {@code refuse} are behind the developers' check of
 * their routes, so a builder who is no developer never reaches them, and a developer approves a
 * version they built themselves, as they may deploy any version.
 */
@Service
@RequiredArgsConstructor
public class PublicationService {

  private final SpaceRepository spaces;
  private final AirlockRepository airlocks;
  private final AirlockVersionRepository versions;
  private final GlobalRepository globals;
  private final BuildService builds;
  private final BuiltVersionRecheck recheck;
  private final VersionEvents events;
  private final LendingRecord record;
  private final Access access;
  private final BuilderProperties properties;
  private final TransactionOperations transactions;

  /**
   * Its builder asks for its publication: a draft awaits approval, and still runs as a draft. A new
   * request starts without a review, so the note of an earlier refusal goes.
   *
   * @param note for the reviewer; null or blank for none
   * @throws InvalidFormException the note is longer than a note may be
   * @throws AirlockNotFoundException no such built version in the space, or not the caller's
   * @throws ConflictException it is no draft; or it is Invalid
   */
  public BuiltVersionDTO ask(String spaceId, String airlockId, String version, String note) {
    String asked = BuildRules.note(note, false);
    return transactions.execute(status -> {
      Space space = spaces.require(spaceId);
      Airlock airlock = builds.airlockOf(spaceId, airlockId, version);
      Row row = lockBuilt(airlockId, version);
      builds.requireOwn(row);
      Built built = row.built();
      String verb = "sent for approval";
      BuildRules.requireState(built, verb, State.DRAFT);
      BuildRules.requireValid(built, verb);
      versions.setState(airlockId, version, State.AWAITING_APPROVAL);
      versions.setNotes(airlockId, version, asked, null);
      record.changed();
      return recorded(Action.PUBLICATION_ASKED, space, airlock, row, asked);
    });
  }

  /**
   * A reviewer approves the request they read: the version is published, its tester list goes, and
   * everyone its airlock admits may ask it. The approval names the save it approves, so who lets a
   * version go live is who read it.
   *
   * <p>The airlock's row is locked before the published versions are counted, so two approvals in
   * one airlock count one after the other and the limit holds when both come at once.
   *
   * @param ifMatch the {@code updated_at} the reviewer read the request at ({@link
   *     ConflictException#requireUnchanged}); required
   * @throws InvalidFormException no {@code ifMatch}
   * @throws AirlockNotFoundException no such built version in the space
   * @throws ConflictException it awaits no approval; it was saved since it was read; it is Invalid;
   *     or the airlock has as many published built versions as an airlock may
   */
  public BuiltVersionDTO approve(String spaceId, String airlockId, String version, String ifMatch) {
    if (ifMatch == null || ifMatch.isBlank()) {
      throw new InvalidFormException(
          List.of("If-Match: required, the updated_at the request was read at"));
    }
    return transactions.execute(status -> {
      Space space = spaces.require(spaceId);
      // The building routes' one 404 first: the lock refuses another space's airlock in its own
      // words, and would hold its row until then.
      builds.airlockOf(spaceId, airlockId, version);
      Airlock airlock = airlocks.lock(spaceId, airlockId);
      Row row = lockBuilt(airlockId, version);
      Built built = row.built();
      BuildRules.requireState(built, "approved", State.AWAITING_APPROVAL);
      // What a published version runs of its own, its prompt, its model and its tools, changes by
      // a save alone; a save needs the state draft and moves updated_at, and a state step moves
      // neither. So a request whose updated_at is the one its reviewer read holds what they read,
      // however often its builder stopped, restarted or asked again in between.
      ConflictException.requireUnchanged("updated_at", ifMatch, row.updatedAt());
      BuildRules.requireValid(built, "approved");
      BuildRules.requireRoomToPublish(
          versions.countPublished(airlockId), properties.maxPublished());
      versions.setState(airlockId, version, State.PUBLISHED);
      record.changed();
      return recorded(Action.APPROVED, space, airlock, row, null);
    });
  }

  /**
   * A reviewer refuses the request, saying why: the version is its builder's draft again, running
   * from now, with the reviewer's note beside its builder's. One that is Invalid may be refused:
   * that is how it returns to its builder, who repairs it.
   *
   * @param note why; required
   * @throws InvalidFormException no note, or one longer than a note may be
   * @throws AirlockNotFoundException no such built version in the space
   * @throws ConflictException it awaits no approval
   */
  public BuiltVersionDTO refuse(String spaceId, String airlockId, String version, String note) {
    String why = BuildRules.note(note, true);
    return transactions.execute(status -> {
      Space space = spaces.require(spaceId);
      Airlock airlock = builds.airlockOf(spaceId, airlockId, version);
      Row row = lockBuilt(airlockId, version);
      Built built = row.built();
      BuildRules.requireState(built, "refused", State.AWAITING_APPROVAL);
      versions.setState(airlockId, version, State.DRAFT);
      versions.setNotes(airlockId, version, built.publicationNote(), why);
      record.changed();
      return recorded(Action.REFUSED, space, airlock, row, why);
    });
  }

  /**
   * Its builder stops a draft or a request: it runs nothing and keeps its definition, its testers
   * included, for a restart. A published version is withdrawn, not stopped.
   *
   * @throws AirlockNotFoundException no such built version in the space, or not the caller's
   * @throws ConflictException it is neither a draft nor a request
   */
  public BuiltVersionDTO stop(String spaceId, String airlockId, String version) {
    return transactions.execute(status -> {
      Space space = spaces.require(spaceId);
      Airlock airlock = builds.airlockOf(spaceId, airlockId, version);
      Row row = lockBuilt(airlockId, version);
      builds.requireOwn(row);
      BuildRules.requireState(row.built(), "stopped", State.DRAFT, State.AWAITING_APPROVAL);
      versions.setState(airlockId, version, State.STOPPED);
      record.changed();
      return recorded(Action.STOPPED, space, airlock, row, null);
    });
  }

  /**
   * Its builder restarts a stopped version: it is a draft again, running from now, and counts
   * against the drafts its builder may run. It is fitted against the version it follows as that one
   * is now, opened still or closed since, by the comparison a deploy makes ({@link
   * BuiltVersionRecheck#refit}): a deploy does not check a stopped version, so this is where what
   * changed meanwhile is found. One that no longer fits returns as an Invalid draft, which its
   * builder repairs by saving, since a stopped version cannot be edited (R9).
   *
   * <p>The space's row is locked first, as a build locks it, so two restarts, or a restart and a
   * build, count the builder's drafts one after the other; then the version it follows, so that no
   * deploy changes what it is fitted against.
   *
   * @throws AirlockNotFoundException no such built version in the space, or not the caller's
   * @throws ConflictException it is not stopped; or its builder runs as many drafts in the space as
   *     a builder may
   */
  public BuiltVersionDTO restart(String spaceId, String airlockId, String version) {
    return transactions.execute(status -> {
      Airlock airlock = builds.airlockOf(spaceId, airlockId, version);
      // Read unlocked for whose it is and what it follows, which no step changes.
      Row read = builds.requireBuilt(airlockId, version);
      builds.requireOwn(read);
      Space space = spaces.lock(spaceId);
      Row followed =
          versions
              .lock(airlockId, read.built().from())
              .orElseThrow(() -> BuildService.unknown(read));
      Row row = lockBuilt(airlockId, version);
      Built built = row.built();
      BuildRules.requireState(built, "restarted", State.STOPPED);
      BuildRules.requireRoomForADraft(
          versions.countRunningDrafts(spaceId, built.by()), properties.maxDrafts());
      versions.setState(airlockId, version, State.DRAFT);
      record.changed();
      events.record(
          access.actor(), Action.RESTARTED, spaceId, airlockId, version, built.by(), null);
      recheck.refit(row, followed, globals.document(), space, airlock);
      return answer(space, airlock, row);
    });
  }

  /**
   * Its builder, a developer of the space or the admin withdraws it: it runs nothing, for good, and
   * its row is kept for the record. Anyone else is answered as for a version that does not exist.
   *
   * @throws AirlockNotFoundException no such built version in the space, or not the caller's to
   *     withdraw
   * @throws ConflictException it is withdrawn already
   */
  public BuiltVersionDTO withdraw(String spaceId, String airlockId, String version) {
    return transactions.execute(status -> {
      Space space = spaces.require(spaceId);
      Airlock airlock = builds.airlockOf(spaceId, airlockId, version);
      Row row = lockBuilt(airlockId, version);
      if (!access.developsOrAdmin(space)) {
        builds.requireOwn(row);
      }
      BuildRules.requireState(
          row.built(),
          "withdrawn",
          State.DRAFT,
          State.AWAITING_APPROVAL,
          State.PUBLISHED,
          State.STOPPED);
      versions.setState(airlockId, version, State.WITHDRAWN);
      record.changed();
      return recorded(Action.WITHDRAWN, space, airlock, row, null);
    });
  }

  /**
   * The built version's row, locked until the step's transaction ends; a developer's version is
   * none on the building routes.
   */
  private Row lockBuilt(String airlockId, String version) {
    return versions
        .lock(airlockId, version)
        .filter(row -> row.built() != null)
        .orElseThrow(() -> BuildService.unknown(airlockId, version));
  }

  /**
   * Records the step on the version as it was before it, and answers the version as it is now.
   *
   * @param note what the step carries, as stored; null for nothing
   */
  private BuiltVersionDTO recorded(
      Action action, Space space, Airlock airlock, Row before, String note) {
    events.record(
        access.actor(),
        action,
        space.id(),
        before.airlockId(),
        before.version(),
        before.built().by(),
        note);
    return answer(space, airlock, before);
  }

  private BuiltVersionDTO answer(Space space, Airlock airlock, Row before) {
    Row now =
        versions
            .find(before.airlockId(), before.version())
            .orElseThrow(() -> BuildService.unknown(before));
    return builds.describe(space, airlock, now);
  }
}
