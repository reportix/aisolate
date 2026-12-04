package com.reportix.aisolate.backend.domain.opening;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The {@code audit_openings} table: each request and where it stands. Written as the backend's own
 * role, never as {@code aisolate_audit_writer}, which may not touch it; its record is {@link
 * OpeningRecord}'s, in the same transaction.
 */
@Repository
@RequiredArgsConstructor
public class OpeningRepository {

  private static final String COLUMNS =
      "id, key_id, person_user, person_client, period_from, period_to, space, airlock, reason,"
          + " requester_sub, requester, requester_role, state, requested_at, decided_by_sub,"
          + " decided_by, decided_at, note, expires_at, ended_at";

  /**
   * The state as of an instant, as {@link Opening#stateAt} gives it: the parameters are the lapse's
   * cut (a request made at it or before has lapsed) and the instant (an approved opening that
   * expires at it or before has expired). Kept to that method's words, which a test holds at both
   * edges.
   */
  private static final String STATE_NOW =
      "(CASE WHEN state = 'requested' AND requested_at <= ? THEN 'lapsed'"
          + " WHEN state = 'approved' AND expires_at <= ? THEN 'expired' ELSE state END)";

  private final JdbcClient db;

  /**
   * Which openings a list holds; a null criterion holds every one.
   *
   * @param requesterSub only the openings of this requester
   * @param notRequesterSub only the openings of another requester than this one
   * @param stateNow only those in this state as of {@code now}
   * @param now the instant the states are told as of
   * @param lapse how long a request waits for a decision
   */
  public record Filter(
      String requesterSub,
      String notRequesterSub,
      Opening.State stateNow,
      Instant now,
      Duration lapse) {}

  /**
   * A new request, as {@code opening} holds it.
   *
   * @param opening its id and every decision's column are the table's, not read
   * @return the row as stored, its id the table's
   */
  public Opening insert(Opening opening) {
    return db.sql(
            "INSERT INTO audit_openings (key_id, person_user, person_client, period_from,"
                + " period_to, space, airlock, reason, requester_sub, requester, requester_role,"
                + " state, requested_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING "
                + COLUMNS)
        .params(
            opening.keyId(),
            opening.user(),
            opening.client(),
            opening.from(),
            opening.to(),
            opening.space(),
            opening.airlock(),
            opening.reason(),
            opening.requesterSub(),
            opening.requester(),
            opening.requesterRole(),
            opening.state().stored(),
            Timestamp.from(opening.requestedAt()))
        .query(OpeningRepository::read)
        .single();
  }

  /**
   * The request approved, open until {@code expiresAt}.
   *
   * @param bySub the approver's token {@code sub}; null where nobody but the requester was asked
   * @param by the approver as a record names a person; null alike
   * @return the row as stored
   */
  public Opening approve(
      long id, String bySub, String by, Instant at, String note, Instant expiresAt) {
    return db.sql(
            "UPDATE audit_openings SET state = 'approved', decided_by_sub = ?, decided_by = ?,"
                + " decided_at = ?, note = ?, expires_at = ? WHERE id = ? RETURNING "
                + COLUMNS)
        .params(bySub, by, Timestamp.from(at), note, Timestamp.from(expiresAt), id)
        .query(OpeningRepository::read)
        .single();
  }

  public Optional<Opening> find(long id) {
    return db.sql("SELECT " + COLUMNS + " FROM audit_openings WHERE id = ?")
        .param(id)
        .query(OpeningRepository::read)
        .optional();
  }

  /** Newest first, below {@code before} when given, {@code limit} at most. */
  public List<Opening> list(Filter f, Long before, int limit) {
    StringBuilder where = new StringBuilder(" WHERE true");
    List<Object> params = new ArrayList<>();
    if (f.requesterSub() != null) {
      where.append(" AND requester_sub = ?");
      params.add(f.requesterSub());
    }
    if (f.notRequesterSub() != null) {
      where.append(" AND requester_sub <> ?");
      params.add(f.notRequesterSub());
    }
    if (f.stateNow() != null) {
      // To the microsecond the table keeps: a stored instant is at or before now exactly when it
      // is at or before now cut to the microsecond, so the answer agrees with stateAt's.
      Instant now = f.now().truncatedTo(ChronoUnit.MICROS);
      where.append(" AND ").append(STATE_NOW).append(" = ?");
      params.add(Timestamp.from(now.minus(f.lapse())));
      params.add(Timestamp.from(now));
      params.add(f.stateNow().stored());
    }
    if (before != null) {
      where.append(" AND id < ?");
      params.add(before);
    }
    params.add(limit);
    return db.sql(
            "SELECT " + COLUMNS + " FROM audit_openings" + where + " ORDER BY id DESC LIMIT ?")
        .params(params)
        .query(OpeningRepository::read)
        .list();
  }

  private static Opening read(ResultSet rs, int n) throws SQLException {
    return new Opening(
        rs.getLong("id"),
        rs.getString("key_id"),
        rs.getString("person_user"),
        rs.getString("person_client"),
        rs.getObject("period_from", LocalDate.class),
        rs.getObject("period_to", LocalDate.class),
        rs.getString("space"),
        rs.getString("airlock"),
        rs.getString("reason"),
        rs.getString("requester_sub"),
        rs.getString("requester"),
        rs.getString("requester_role"),
        Opening.State.of(rs.getString("state")),
        instant(rs, "requested_at"),
        rs.getString("decided_by_sub"),
        rs.getString("decided_by"),
        instant(rs, "decided_at"),
        rs.getString("note"),
        instant(rs, "expires_at"),
        instant(rs, "ended_at"));
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }
}
