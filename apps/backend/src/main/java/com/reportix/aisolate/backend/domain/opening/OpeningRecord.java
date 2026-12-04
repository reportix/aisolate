package com.reportix.aisolate.backend.domain.opening;

import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.audit.AuditService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * The {@code audit_opening_events} table, the record of every step of every opening. Append-only as
 * {@code audit_events} is: it is read and written as {@code aisolate_audit_writer}, which may
 * INSERT and SELECT, and a trigger refuses UPDATE, DELETE and TRUNCATE whoever asks. One chain for
 * the install, {@code hash = sha256(prev_hash || body)} from {@link AuditLine#GENESIS}, so a row
 * changed or taken out breaks what {@link #verify} walks. Its months are the audit trail's: the
 * retention drops them with the trail's, and the reset leaves them.
 */
@Repository
@RequiredArgsConstructor
public class OpeningRecord {

  /** The most rows one read returns, and one step of verify's walk. */
  public static final int PAGE = 500;

  /** The class half of the chain's lock, "OPEN": apart from every other advisory lock. */
  private static final int CHAIN_LOCK = 0x4F50454E;

  /** Printed alone, one line per event, by the backend's logback configuration: for a SIEM. */
  private static final Logger STDOUT = LoggerFactory.getLogger("aisolate.audit.openings");

  private final JdbcClient db;
  private final TransactionOperations transactions;
  private final Clock clock;

  /**
   * A row as {@link #list} gives it: its instant, its link in the chain and its body. The instant
   * is the column's, so a body that is no event's is still listed, for verify to name.
   */
  public record Entry(long id, Instant at, String prevHash, String hash, String body) {}

  // snake_case like the audit trail's verification, which the AIsolate UI already reads.
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  public record Verification(
      String status,
      long events,
      Long firstId,
      Long lastId,
      String head,
      AuditService.Broken broken) {}

  /**
   * One event, stamped and chained here, in the caller's transaction and never in one of its own:
   * the step and its record commit together or not at all. The writer's role and the chain's
   * advisory lock come first, so two steps at once never take the same head; then {@code at}, from
   * the backend's clock, so ids and instants rise together and a month retention drops never takes
   * a row the chain still runs through. The columns are those of the body built here: a caller
   * cannot hand in an event they disagree with. Printed to stdout once the transaction commits,
   * never for a step rolled back.
   *
   * @param actor who acted: the e-mail as sent, else the username; null where no person did
   * @param fields every field of the event, null where empty: the map may hold nulls (a {@code
   *     HashMap} or a {@code LinkedHashMap}; {@code Map.of} holds none)
   * @return the event as stored
   * @throws IllegalArgumentException a field named as a column; the transaction is lost with it
   * @throws org.springframework.transaction.IllegalTransactionStateException no transaction to join
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public OpeningEvent append(
      long openingId, OpeningEvent.Kind kind, String actor, Map<String, Object> fields) {
    OpeningEvent event =
        asWriter(() -> {
          lockChain();
          OpeningEvent stamped = OpeningEvent.of(clock.instant(), openingId, kind, actor, fields);
          chain(stamped);
          return stamped;
        });
    printAfterCommit(event);
    return event;
  }

  /**
   * An event made elsewhere, at the instant it names: for a test that needs a chosen month. The
   * public {@link #append(long, OpeningEvent.Kind, String, Map)} is the backend's.
   *
   * @throws IllegalArgumentException an event whose columns are not what its body gives
   */
  @Transactional(propagation = Propagation.MANDATORY)
  void append(OpeningEvent event) {
    if (!event.equals(OpeningEvent.fromBody(event.body()))) {
      throw new IllegalArgumentException("the event's columns are not what its body gives");
    }
    asWriter(() -> {
      lockChain();
      chain(event);
      return null;
    });
    printAfterCommit(event);
  }

  /** Until the transaction ends: one event chained at a time, across replicas. */
  private void lockChain() {
    db.sql("SELECT pg_advisory_xact_lock(?, 0)").param(CHAIN_LOCK).query().listOfRows();
  }

  /** The row of {@code event}, linked to the newest; under the chain's lock. */
  private void chain(OpeningEvent event) {
    String prev = head().orElse(AuditLine.GENESIS);
    db.sql(
            "INSERT INTO audit_opening_events (at, opening_id, event, actor, body, prev_hash,"
                + " hash) VALUES (?, ?, ?, ?, ?, ?, ?)")
        .params(
            Timestamp.from(event.at()),
            event.openingId(),
            event.kind().stored(),
            event.actor(),
            event.body(),
            prev,
            AuditLine.chain(prev, event.body()))
        .update();
  }

  private static void printAfterCommit(OpeningEvent event) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            STDOUT.info("{}", event.body());
          }
        });
  }

  /**
   * Newest first, {@link #PAGE} at most; of one opening when {@code openingId} is given; older than
   * {@code before} when given.
   */
  public List<Entry> list(Long openingId, Long before) {
    StringBuilder where = new StringBuilder(" WHERE true");
    List<Object> params = new ArrayList<>();
    if (openingId != null) {
      where.append(" AND opening_id = ?");
      params.add(openingId);
    }
    if (before != null) {
      where.append(" AND id < ?");
      params.add(before);
    }
    params.add(PAGE);
    return transactions.execute(status ->
        asWriter(() ->
            db.sql(
                    "SELECT id, at, prev_hash, hash, body FROM audit_opening_events"
                        + where
                        + " ORDER BY id DESC LIMIT ?")
                .params(params)
                .query((rs, n) ->
                    new Entry(
                        rs.getLong("id"),
                        rs.getObject("at", OffsetDateTime.class).toInstant(),
                        rs.getString("prev_hash"),
                        rs.getString("hash"),
                        rs.getString("body")))
                .list()));
  }

  /**
   * As the audit trail's verify, without space and airlock: oldest to newest, each row's prev_hash
   * must be the hash of the row before it ({@code removed} otherwise), and its hash and columns
   * what its body gives ({@code altered}). The oldest row kept anchors the walk: retention drops
   * whole months before it.
   */
  public Verification verify() {
    return transactions.execute(status ->
        asWriter(() -> {
          Extent extent =
              db.sql("SELECT count(*), min(id), max(id) FROM audit_opening_events")
                  .query((rs, n) ->
                      new Extent(
                          rs.getLong(1), rs.getObject(2, Long.class), rs.getObject(3, Long.class)))
                  .single();
          String head = head().orElse(null);
          Row last = null;
          List<Row> page;
          while (!(page = walk(last == null ? 0 : last.id())).isEmpty()) {
            for (Row row : page) {
              String reason = check(last, row);
              if (reason != null) {
                return new Verification(
                    "broken",
                    extent.events(),
                    extent.firstId(),
                    extent.lastId(),
                    head,
                    new AuditService.Broken(row.id(), reason));
              }
              last = row;
            }
          }
          return new Verification(
              "ok", extent.events(), extent.firstId(), extent.lastId(), head, null);
        }));
  }

  // Retention, as the owner: the writer may neither create nor drop a month.

  /** The month holding {@code day}, in UTC, as its own partition; nothing when it exists. */
  public void ensurePartition(Instant day) {
    db.sql("SELECT audit_opening_events_partition((? AT TIME ZONE 'UTC')::date)")
        .param(Timestamp.from(day))
        .query()
        .listOfRows();
  }

  /** Drops every month before the one holding {@code keepFrom}; returns how many. */
  public int dropBefore(Instant keepFrom) {
    return db.sql("SELECT audit_opening_events_drop_before((? AT TIME ZONE 'UTC')::date)")
        .param(Timestamp.from(keepFrom))
        .query(Integer.class)
        .single();
  }

  /**
   * {@code work} as the writer, then under the role the transaction was found in again: the
   * backend's own, or a lesser one the step took, which a plain {@code RESET ROLE} would raise to
   * the backend's own in silence. When {@code work} fails no role is given back: the transaction is
   * lost, and the step with it.
   */
  private <T> T asWriter(Supplier<T> work) {
    String found = db.sql("SELECT current_user").query(String.class).single();
    db.sql("SET LOCAL ROLE aisolate_audit_writer").update();
    T result = work.get();
    // SET LOCAL ROLE takes no parameter; set_config is the same setting, local to the transaction.
    db.sql("SELECT set_config('role', ?, true)").param(found).query(String.class).single();
    return result;
  }

  /** The hash of the newest row. */
  private Optional<String> head() {
    return db.sql("SELECT hash FROM audit_opening_events ORDER BY id DESC LIMIT 1")
        .query(String.class)
        .optional();
  }

  private record Extent(long events, Long firstId, Long lastId) {}

  /** A row with every column verify compares with its body. */
  private record Row(
      long id,
      Instant at,
      long openingId,
      String event,
      String actor,
      String body,
      String prevHash,
      String hash) {}

  /** The chain after {@code after}, oldest first, a page of it. */
  private List<Row> walk(long after) {
    return db.sql(
            "SELECT id, at, opening_id, event, actor, body, prev_hash, hash FROM"
                + " audit_opening_events WHERE id > ? ORDER BY id LIMIT ?")
        .params(after, PAGE)
        .query(OpeningRecord::readRow)
        .list();
  }

  private static String check(Row previous, Row row) {
    if (previous != null && !previous.hash().equals(row.prevHash())) return "removed";
    boolean intact = AuditLine.chain(row.prevHash(), row.body()).equals(row.hash()) && agrees(row);
    return intact ? null : "altered";
  }

  /** The columns are what the body gives; a body that is no event's gives none. */
  private static boolean agrees(Row row) {
    try {
      return OpeningEvent.fromBody(row.body())
          .equals(
              new OpeningEvent(
                  row.body(),
                  row.at(),
                  row.openingId(),
                  OpeningEvent.Kind.of(row.event()),
                  row.actor()));
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private static Row readRow(ResultSet rs, int n) throws SQLException {
    return new Row(
        rs.getLong("id"),
        rs.getObject("at", OffsetDateTime.class).toInstant(),
        rs.getLong("opening_id"),
        rs.getString("event"),
        rs.getString("actor"),
        rs.getString("body"),
        rs.getString("prev_hash"),
        rs.getString("hash"));
  }
}
