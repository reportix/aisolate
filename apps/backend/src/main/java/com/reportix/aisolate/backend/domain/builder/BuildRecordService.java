package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.AirlockNotFoundException;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * What the building pages read of what happened to a space's versions: the counts of a built
 * version's exchanges, and the record of every step ({@link VersionEvents}). The route's check
 * admits to the space; which versions' counts and which rows of the record a caller reads is
 * decided here, by who built each version.
 *
 * <p>The counts are numbers and never text: what was asked and answered stays in the audit, which a
 * builder who is no developer never reads.
 */
@Service
@RequiredArgsConstructor
public class BuildRecordService {

  private final SpaceRepository spaces;
  private final BuildService builds;
  private final AuditRepository audit;
  private final VersionEvents events;
  private final Access access;
  private final TransactionOperations transactions;

  /**
   * The counts of a built version's exchanges, from the audit lines it wrote: any built version of
   * the space for a developer of it and the admin, their own for a builder who is neither. Lines
   * older than the audit's retention are gone, and what they counted with them; lines received
   * before the version was created are an earlier version's of the same name, and not counted.
   *
   * @throws AirlockNotFoundException no such built version in the space, or not the caller's to
   *     read; a developer's version is none
   */
  public CountsDTO counts(String spaceId, String airlockId, String version) {
    Space space = spaces.require(spaceId);
    builds.airlockOf(spaceId, airlockId, version);
    Row row = builds.requireBuilt(airlockId, version);
    if (!access.developsOrAdmin(space)) {
      builds.requireOwn(row);
    }
    return CountsDTO.of(
        transactions.execute(status -> {
          audit.becomeWriter();
          return audit.countsOf(spaceId, airlockId, version, row.createdAt().toInstant());
        }));
  }

  /**
   * The record of the space's versions, newest first, {@link VersionEvents#PAGE} rows at most:
   * every row for the admin, a developer of the space and the auditor; the rows of their own
   * versions for a builder who is none of those, which leaves out the opening and the closing of a
   * developer's version, since those name no builder. The space is the path's, so another space's
   * rows are never among them. The admin and the auditor also read the record of a space that is
   * gone, which it outlives.
   *
   * @param airlockId the rows of this airlock alone; null or blank for every airlock
   * @param version the rows of versions of this name alone; null or blank for any
   * @param before only the rows older than the one of this id, the next page; null for the newest
   */
  public List<VersionEvent> events(String spaceId, String airlockId, String version, Long before) {
    String builtBy = null;
    boolean everyRow =
        access.admin()
            || access.auditor()
            || spaces.find(spaceId).filter(access::developsOrAdmin).isPresent();
    if (!everyRow) {
      builtBy = access.callerEmail();
      if (builtBy == null) {
        // Not left null, which would list everyone's: without an e-mail nothing is theirs.
        return List.of();
      }
    }
    return events.list(spaceId, blankToNull(airlockId), blankToNull(version), builtBy, before);
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value;
  }
}
