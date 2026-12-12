package com.reportix.aisolate.backend.domain.lending;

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
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code lending_events} table, the lending record ({@link LendingRecord}). Append-only as
 * {@code version_events} is: a row is written as {@code aisolate_audit_writer}, which may INSERT
 * and SELECT, and a trigger refuses UPDATE, DELETE and TRUNCATE whoever asks. A row joins the
 * transaction of the save it records, so the two commit together or not at all.
 */
@Repository
@RequiredArgsConstructor
public class LendingEvents {

  /** The events of the design (section 7.3), each stored by its name there. */
  public enum Event {
    LENT,
    TOOLS_CHANGED,
    VERSION_MOVED,
    WITHDRAWN,
    BORROWER_VERSION;

    /** The word the row holds and the API answers: the design's name for the event. */
    @JsonValue
    public String stored() {
      return name().toLowerCase(Locale.ROOT);
    }

    private static Event of(String stored) {
      return valueOf(stored.toUpperCase(Locale.ROOT));
    }
  }

  /** The most rows one read returns; the next page is asked for with the oldest row's id. */
  static final int PAGE = 500;

  private static final String COLUMNS =
      "id, at, actor, event, space, airlock, version, borrower_space, borrower, tools::text AS"
          + " tools, tools_before::text AS tools_before, version_before, borrowing_version,"
          + " models::text AS models, connectors::text AS connectors, why";

  /** {@link #lastOfEachEntry}'s scan. */
  static final String LAST_OF_EACH_ENTRY =
      "SELECT DISTINCT ON (space, airlock, borrower_space, borrower) "
          + COLUMNS
          + " FROM lending_events WHERE event IN ('lent', 'tools_changed', 'withdrawn')"
          + " ORDER BY space, airlock, borrower_space, borrower, id DESC";

  /**
   * {@link #reachedSinceLent}'s scan. Its subquery, run for each {@code borrower_version} row,
   * finds the entry's last {@code lent} row with one lookup in {@code lending_events_entry} (V12).
   * The outer columns are e's, its one table; the subquery names each of its own.
   */
  static final String REACHED_SINCE_LENT =
      "SELECT DISTINCT ON (space, airlock, borrower_space, borrower, borrowing_version) "
          + COLUMNS
          + " FROM lending_events e WHERE event = 'borrower_version' AND id > COALESCE(("
          + "SELECT max(l.id) FROM lending_events l WHERE l.event = 'lent' AND l.space ="
          + " e.space AND l.airlock = e.airlock AND l.borrower_space = e.borrower_space AND"
          + " l.borrower = e.borrower), 0)"
          + " ORDER BY space, airlock, borrower_space, borrower, borrowing_version, id DESC";

  /** The advisory lock of every reconciliation: "LENDINGS", apart from every other one. */
  private static final long LOCK = 0x4C454E44494E4753L;

  private static final TypeReference<List<String>> TOOLS = new TypeReference<>() {};
  private static final TypeReference<List<LendingEvent.Model>> MODELS = new TypeReference<>() {};
  private static final TypeReference<List<LendingEvent.Connector>> CONNECTORS =
      new TypeReference<>() {};

  private final JdbcClient db;
  private final JsonMapper json;

  /**
   * The reconciliation's one lock for the install, held to the transaction's end: two transactions
   * that compare the record with the rows at once would append the same change twice.
   *
   * @throws org.springframework.transaction.IllegalTransactionStateException no transaction to join
   */
  @Transactional(propagation = Propagation.MANDATORY)
  void lockForReconciliation() {
    db.sql("SELECT pg_advisory_xact_lock(?)").param(LOCK).query().listOfRows();
  }

  /**
   * One row, in the caller's transaction, as {@code VersionEvents.record} writes one: never in a
   * transaction of its own, which would commit whatever became of the save. The writer's role for
   * the INSERT alone, then the role the transaction was found in again; when the INSERT fails no
   * role is given back, and the transaction is lost with the save. Its id and instant are the
   * table's; {@code unseen} is no column.
   *
   * @throws org.springframework.transaction.IllegalTransactionStateException no transaction to join
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void record(LendingEvent row) {
    String found = db.sql("SELECT current_user").query(String.class).single();
    db.sql("SET LOCAL ROLE aisolate_audit_writer").update();
    db.sql(
            "INSERT INTO lending_events (actor, event, space, airlock, version, borrower_space,"
                + " borrower, tools, tools_before, version_before, borrowing_version, models,"
                + " connectors, why) VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?,"
                + " ?::jsonb, ?::jsonb, ?)")
        .params(
            row.actor(),
            row.event().stored(),
            row.space(),
            row.airlock(),
            row.version(),
            row.borrower() == null ? null : row.borrower().space(),
            row.borrower() == null ? null : row.borrower().airlock(),
            toJson(row.tools()),
            toJson(row.toolsBefore()),
            row.versionBefore(),
            row.borrowingVersion(),
            toJson(row.models()),
            toJson(row.connectors()),
            row.why())
        .update();
    // SET LOCAL ROLE takes no parameter; set_config is the same setting, local to the transaction.
    db.sql("SELECT set_config('role', ?, true)").param(found).query(String.class).single();
  }

  /**
   * The rows of one lending airlock, newest first, {@link #PAGE} at most.
   *
   * @param before only the rows older than the one of this id; null for the newest
   */
  public List<LendingEvent> list(String space, String airlock, Long before) {
    List<Object> params = new ArrayList<>(List.of(space, airlock));
    String older = "";
    if (before != null) {
      older = " AND id < ?";
      params.add(before);
    }
    params.add(PAGE);
    return db.sql(
            "SELECT "
                + COLUMNS
                + " FROM lending_events WHERE space = ? AND airlock = ?"
                + older
                + " ORDER BY id DESC LIMIT ?")
        .params(params)
        .query(this::readRow)
        .list();
  }

  /**
   * The newest row of the lending airlock's record the developer was shown ({@code lending_seen});
   * 0 when they were shown none, which every row's id is above.
   *
   * @param email as {@code Access.callerEmail} gives it
   */
  public long seen(String space, String airlock, String email) {
    return db.sql("SELECT seen FROM lending_seen WHERE space = ? AND airlock = ? AND email = ?")
        .params(space, airlock, email)
        .query(Long.class)
        .optional()
        .orElse(0L);
  }

  /**
   * Records that the developer was shown the lending airlock's record up to the row {@code newest}.
   * The greater of the stored and the given id is kept, so a page read in an older tab, which
   * answers after a newer one, moves nothing back. The backend's own role owns the table, and
   * writes it outside the record's append-only rule: it is no part of the record.
   */
  public void markSeen(String space, String airlock, String email, long newest) {
    db.sql(
            "INSERT INTO lending_seen (space, airlock, email, seen) VALUES (?, ?, ?, ?) ON"
                + " CONFLICT (space, airlock, email) DO UPDATE SET seen ="
                + " GREATEST(lending_seen.seen, EXCLUDED.seen)")
        .params(space, airlock, email, newest)
        .update();
  }

  /**
   * For each lending entry the record names, its last {@code lent}, {@code tools_changed} or {@code
   * withdrawn}: whether the record says it lends, and what.
   */
  List<LendingEvent> lastOfEachEntry() {
    return db.sql(LAST_OF_EACH_ENTRY).query(this::readRow).list();
  }

  /** For each lending airlock the record names, its last row: the version the record holds. */
  List<LendingEvent> lastOfEachAirlock() {
    return db.sql(
            "SELECT DISTINCT ON (space, airlock) "
                + COLUMNS
                + " FROM lending_events ORDER BY space, airlock, id DESC")
        .query(this::readRow)
        .list();
  }

  /**
   * For each borrowing version, its last {@code borrower_version} written since its entry was last
   * {@code lent}, with its models and its connectors: an entry lent anew has seen neither yet, so
   * every version borrowing from it is written again.
   */
  List<LendingEvent> reachedSinceLent() {
    return db.sql(REACHED_SINCE_LENT).query(this::readRow).list();
  }

  private String toJson(List<?> list) {
    return list == null ? null : json.writeValueAsString(list);
  }

  private LendingEvent readRow(ResultSet rs, int n) throws SQLException {
    String borrower = rs.getString("borrower");
    Event event = Event.of(rs.getString("event"));
    List<LendingEvent.Connector> connectors = fromJson(rs.getString("connectors"), CONNECTORS);
    if (connectors == null && event == Event.BORROWER_VERSION) {
      // A row written before V14 added the column, when no release lent from a connector: the
      // version reached none.
      connectors = List.of();
    }
    return new LendingEvent(
        rs.getLong("id"),
        rs.getObject("at", OffsetDateTime.class).toInstant(),
        rs.getString("actor"),
        event,
        rs.getString("space"),
        rs.getString("airlock"),
        rs.getString("version"),
        borrower == null
            ? null
            : new LendingEvent.Borrower(rs.getString("borrower_space"), borrower),
        fromJson(rs.getString("tools"), TOOLS),
        fromJson(rs.getString("tools_before"), TOOLS),
        rs.getString("version_before"),
        rs.getString("borrowing_version"),
        fromJson(rs.getString("models"), MODELS),
        connectors,
        rs.getString("why"),
        null);
  }

  private <T> List<T> fromJson(String text, TypeReference<List<T>> type) {
    return text == null ? null : List.copyOf(json.readValue(text, type));
  }
}
