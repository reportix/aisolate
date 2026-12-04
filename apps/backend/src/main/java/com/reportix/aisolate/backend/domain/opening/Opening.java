package com.reportix.aisolate.backend.domain.opening;

import com.reportix.aisolate.backend.domain.audit.AuditLine;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;

/**
 * One row of {@code audit_openings}: a request to read one person's sealed audit lines for a
 * period, and where it stands. The person is told by the key their lines are sealed with.
 *
 * @param user the {@code user} of the newest line sealed with the key when the request was made,
 *     for a developer's within its space (and airlock)
 * @param client that line's {@code client}
 * @param from the period's first day, in UTC
 * @param to the period's last day, in UTC, included
 * @param space the only space whose lines it covers; null for every space
 * @param airlock the only airlock of {@code space} whose lines it covers; null for all of them
 * @param requesterSub the requester's token {@code sub}: whose the opening is
 * @param requester the requester as a record names a person: the e-mail as sent, else the username
 * @param requesterRole {@code auditor} for a holder of the auditor's role, else {@code developer}
 * @param state as stored; {@link #stateAt} gives it as of an instant
 * @param expiresAt from when an approved opening serves nothing; null until approved
 * @param endedAt when it was denied, withdrawn, closed, or its lapse or expiry recorded
 */
public record Opening(
    long id,
    String keyId,
    String user,
    String client,
    LocalDate from,
    LocalDate to,
    String space,
    String airlock,
    String reason,
    String requesterSub,
    String requester,
    String requesterRole,
    State state,
    Instant requestedAt,
    String decidedBySub,
    String decidedBy,
    Instant decidedAt,
    String note,
    Instant expiresAt,
    Instant endedAt) {

  /** The seven states of the design, each stored by its name there. */
  public enum State {
    REQUESTED,
    APPROVED,
    DENIED,
    WITHDRAWN,
    LAPSED,
    CLOSED,
    EXPIRED;

    /** The word the column holds and the API says. */
    public String stored() {
      return name().toLowerCase(Locale.ROOT);
    }

    /**
     * Exactly the stored word, as the API takes it.
     *
     * @throws IllegalArgumentException no state's word
     */
    public static State of(String stored) {
      for (State state : values()) {
        if (state.stored().equals(stored)) return state;
      }
      throw new IllegalArgumentException("state");
    }
  }

  /**
   * The state as of {@code now}: {@code LAPSED} for a request undecided {@code lapse} after it was
   * made, {@code EXPIRED} for an approved opening from its {@code expiresAt} on, whatever the row
   * says yet: the job that records them runs a minute apart. Else the stored state.
   */
  public State stateAt(Instant now, Duration lapse) {
    if (state == State.REQUESTED && !now.isBefore(requestedAt.plus(lapse))) return State.LAPSED;
    if (state == State.APPROVED && !now.isBefore(expiresAt)) return State.EXPIRED;
    return state;
  }

  /**
   * Whether the opening covers the line: sealed with its key, of a {@code ts} within its period
   * (from 00:00Z of {@code from} to 00:00Z of the day after {@code to}, that instant excluded), and
   * of its space and airlock when it names them. An airlock is named only with its space, so one of
   * the same id in another space is not covered.
   */
  public boolean covers(AuditLine.Columns line) {
    if (!keyId.equals(line.keyId())) return false;
    Instant start = from.atStartOfDay(ZoneOffset.UTC).toInstant();
    Instant end = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    if (line.ts().isBefore(start) || !line.ts().isBefore(end)) return false;
    if (space != null && !space.equals(line.space())) return false;
    return airlock == null || airlock.equals(line.airlock());
  }
}
