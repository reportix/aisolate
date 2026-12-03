package com.reportix.aisolate.backend.domain.builder;

import com.fasterxml.jackson.annotation.JsonValue;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The {@code version_events} table, the record of every step of a version opened for building or
 * built in the AIsolate UI. Append-only as {@code credential_events} is: a row is written as {@code
 * aisolate_audit_writer}, which may INSERT and SELECT, and a trigger refuses UPDATE, DELETE and
 * TRUNCATE whoever asks.
 *
 * <p>Unlike a credential's event, which is kept even when what it records was refused, a row here
 * joins the transaction of the step it records: the two commit together or not at all, so the
 * record never names a step that did not happen and no step happens unrecorded.
 */
@Repository
@RequiredArgsConstructor
public class VersionEvents {

  /** The steps of the design, each stored by its name there. */
  public enum Action {
    OPENED,
    CLOSED,
    BUILT,
    PUBLICATION_ASKED,
    APPROVED,
    REFUSED,
    WITHDRAWN,
    STOPPED,
    RESTARTED,
    INVALID,
    REPAIRED;

    /** The word the row holds and the API answers: the design's name for the step. */
    @JsonValue
    public String stored() {
      return name().toLowerCase(Locale.ROOT);
    }

    private static Action of(String stored) {
      return valueOf(stored.toUpperCase(Locale.ROOT));
    }
  }

  /** The most rows one read returns; the next page is asked for with the oldest row's id. */
  static final int PAGE = 500;

  private final JdbcClient db;

  /**
   * One row, in the caller's transaction and never in one of its own: alone it would commit
   * whatever became of its step. The transaction is the writer's role for the INSERT only and under
   * the role it was found in again after it, since the step's own statements may follow: the
   * backend's own, or a lesser one the step took for its transaction, which a plain {@code RESET
   * ROLE} would raise to the backend's own in silence. When the INSERT fails no role is given back:
   * the transaction is lost, and the step with it.
   *
   * @param actor who took the step: the e-mail as sent, else the username; {@code aisolate} for the
   *     backend's own
   * @param builtBy the version's builder, lower-cased as the row holds it; null on a developer's
   *     version
   * @param note what the step carries; null for nothing
   * @throws org.springframework.transaction.IllegalTransactionStateException no transaction to join
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void record(
      String actor,
      Action action,
      String space,
      String airlock,
      String version,
      String builtBy,
      String note) {
    String found = db.sql("SELECT current_user").query(String.class).single();
    db.sql("SET LOCAL ROLE aisolate_audit_writer").update();
    db.sql(
            "INSERT INTO version_events (actor, action, space, airlock, version, built_by, note)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?)")
        .params(actor, action.stored(), space, airlock, version, builtBy, note)
        .update();
    // SET LOCAL ROLE takes no parameter; set_config is the same setting, local to the transaction.
    db.sql("SELECT set_config('role', ?, true)").param(found).query(String.class).single();
  }

  /**
   * The rows that name all of what is given, newest first, {@link #PAGE} at most. A null argument
   * admits any value. An e-mail is compared as stored: the caller folds it as the rows' were.
   *
   * @param builtBy the rows of this builder's versions alone
   * @param before only the rows older than the one of this id
   */
  public List<VersionEvent> list(
      String space, String airlock, String version, String builtBy, Long before) {
    StringBuilder where = new StringBuilder(" WHERE true");
    List<Object> params = new ArrayList<>();
    add(where, params, "space = ?", space);
    add(where, params, "airlock = ?", airlock);
    add(where, params, "version = ?", version);
    add(where, params, "built_by = ?", builtBy);
    add(where, params, "id < ?", before);
    params.add(PAGE);
    return db.sql(
            "SELECT id, at, actor, action, space, airlock, version, built_by, note"
                + " FROM version_events"
                + where
                + " ORDER BY id DESC LIMIT ?")
        .params(params)
        .query(VersionEvents::readRow)
        .list();
  }

  private static void add(StringBuilder where, List<Object> params, String clause, Object value) {
    if (value != null) {
      where.append(" AND ").append(clause);
      params.add(value);
    }
  }

  private static VersionEvent readRow(ResultSet rs, int n) throws SQLException {
    return new VersionEvent(
        rs.getLong("id"),
        rs.getObject("at", OffsetDateTime.class).toInstant(),
        rs.getString("actor"),
        Action.of(rs.getString("action")),
        rs.getString("space"),
        rs.getString("airlock"),
        rs.getString("version"),
        rs.getString("built_by"),
        rs.getString("note"));
  }
}
