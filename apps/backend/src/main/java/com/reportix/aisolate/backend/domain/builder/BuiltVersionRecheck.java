package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockNotFoundException;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import com.reportix.aisolate.config.GlobalDocument;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a save of a version does to the versions built from it. A built version runs the code and
 * the handlers of the version it follows, so when a deploy or a developer's save changes that
 * version, every version built from it is checked against it again: one that no longer fits (a tool
 * it chose is no longer listed) becomes Invalid and runs nothing until its builder repairs it, and
 * one that was Invalid and fits again is repaired by the save itself. Both are recorded in {@link
 * VersionEvents}, by whoever saved.
 *
 * <p>Invalid is a reason beside the state, not a state: a version that awaits approval or is
 * published keeps what it was. A stopped and a withdrawn version are not checked: they run nothing
 * whatever becomes of the version they follow. A stopped version is checked when it is restarted,
 * by the same comparison ({@link #refit}).
 *
 * <p>A class of its own, since the save of a developer's version calls it and the building steps
 * call that save's service.
 */
@Service
@RequiredArgsConstructor
public class BuiltVersionRecheck {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final SpaceRepository spaces;
  private final AirlockRepository airlocks;
  private final AirlockVersionRepository versions;
  private final GlobalRepository globals;
  private final VersionEvents events;
  private final Access access;

  /**
   * Checks every version built from {@code openedVersion} that is a draft, awaits approval or is
   * published against that version as just saved, in the saving transaction: the mark and the save
   * commit together, so no built version is ever rendered against a version it was not checked
   * against. The caller holds the saved version's row; the built rows are locked here, after it,
   * the order a draft's own save takes the two in.
   *
   * <p>The reason of a version that was Invalid and still does not fit follows what is wrong now,
   * and when it changes an {@code invalid} row names the new one, so that the record says what the
   * version was Invalid for at any time.
   *
   * @param openedVersion the version just saved, opened for building now or closed since
   * @throws AirlockNotFoundException the airlock is not in the space, or has no such version
   * @throws org.springframework.transaction.IllegalTransactionStateException no transaction to join
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recheck(String spaceId, String airlockId, String openedVersion) {
    List<Row> built = versions.lockBuiltFrom(airlockId, openedVersion);
    if (built.isEmpty()) {
      return;
    }
    Row opened =
        versions
            .find(airlockId, openedVersion)
            .orElseThrow(() ->
                new AirlockNotFoundException(airlockId + "/" + openedVersion, "unknown version"));
    GlobalDocument global = globals.document();
    Space space = spaces.require(spaceId);
    Airlock airlock = airlocks.require(spaceId, airlockId);
    for (Row row : built) {
      refit(row, opened, global, space, airlock);
    }
  }

  /**
   * Checks one built version against the version it follows as that one is now, and marks it
   * Invalid or repaired by comparing the reason it had with the reason it has now: {@code invalid}
   * is recorded with the reason when it fitted and does not now, or does not fit for another reason
   * than it had; {@code repaired} when it did not and does now; nothing when it fits as it did, or
   * does not fit for the reason it had. A save of the followed version checks what was built from
   * it here; a restart checks the version it starts again, which no save checked while it was
   * stopped. Either row names whoever's step caused the check.
   *
   * @param row the built version, its row locked by the caller: its reason is the one it had
   * @param opened the version it follows, as stored now
   * @throws org.springframework.transaction.IllegalTransactionStateException no transaction to join
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void refit(Row row, Row opened, GlobalDocument global, Space space, Airlock airlock) {
    VersionFormDTO chosen = VersionFormDTO.from(row, JSON);
    List<String> problems =
        BuildRules.fitProblems(opened, global, space, airlock, chosen.llm(), chosen.tools());
    String reason = problems.isEmpty() ? null : String.join("; ", problems);
    String before = row.built().invalidReason();
    if (Objects.equals(reason, before)) {
      return;
    }
    versions.setInvalidReason(row.airlockId(), row.version(), reason);
    if (reason == null) {
      record(Action.REPAIRED, space.id(), row, null);
    } else {
      record(Action.INVALID, space.id(), row, reason);
    }
  }

  private void record(Action action, String spaceId, Row row, String note) {
    events.record(
        access.actor(), action, spaceId, row.airlockId(), row.version(), row.built().by(), note);
  }
}
