package com.reportix.aisolate.backend.domain.lending;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Borrower;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Connector;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Model;
import com.reportix.aisolate.backend.domain.lending.LendingEvents.Event;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The lending record's table: nothing changes or removes a row, a row is written in a transaction
 * that is the caller's alone, an airlock's rows are read newest first, a page at a time, only a
 * {@code borrower_version} row names connectors, and the reconciliation looks up an entry's last
 * lend in an index.
 */
@SpringBootTest(classes = BackendApplication.class)
// A database of its own: the rows here name airlocks that do not exist, and a reconciliation of
// another class's would take them for lendings that ended.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=aisolate_lending_events")
class LendingEventsIntegrationTest {

  private static final String JASMINE = "jasmine@example.com";

  private static final List<String> READ = List.of("read_contract_terms");

  private static final List<String> BOTH = List.of("read_contract_terms", "read_payroll");

  @Autowired LendingEvents events;
  @Autowired JdbcClient db;
  @Autowired TransactionOperations transactions;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE lending_events SET actor = 'x'",
        "DELETE FROM lending_events",
        "TRUNCATE lending_events"
      })
  void givenALendingEvent_whenUpdatedDeletedOrTruncated_thenRefused(String sql) {
    // Arrange: a row for the change to meet, asked as the backend's own role, the table's owner
    String space = unique("hr");
    LendingEvent row = lent(space, "hr-contracts", READ);
    recorded(row);

    // Act
    var change = assertThatThrownBy(() -> db.sql(sql).update());

    // Assert
    change.isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");
    assertThat(events.list(space, "hr-contracts", null))
        .extracting(LendingEvent::actor)
        .containsExactly(JASMINE);
  }

  @Test
  void givenRows_whenListed_thenNewestFirstAndPagedBefore() {
    // Arrange: one row of each event of one airlock, a row of another airlock of the space and one
    // of another space; then more rows than a page, of a third airlock, at once as the table's
    // owner
    String space = unique("hr");
    String airlock = "hr-contracts";
    Borrower borrower = new Borrower("planning", "workforce-cost");
    List<LendingEvent> written =
        List.of(
            lent(space, airlock, READ),
            new LendingEvent(
                0,
                null,
                JASMINE,
                Event.TOOLS_CHANGED,
                space,
                airlock,
                "v1",
                borrower,
                BOTH,
                READ,
                null,
                null,
                null,
                null,
                null,
                null),
            new LendingEvent(
                0,
                null,
                JASMINE,
                Event.VERSION_MOVED,
                space,
                airlock,
                "v2",
                null,
                null,
                null,
                "v1",
                null,
                null,
                null,
                null,
                null),
            new LendingEvent(
                0,
                null,
                "aisolate",
                Event.BORROWER_VERSION,
                space,
                airlock,
                "v2",
                borrower,
                null,
                null,
                null,
                "v3",
                List.of(new Model("granite", "ollama", "granite4.1:8b")),
                List.of(new Connector("records", "archive")),
                null,
                null),
            new LendingEvent(
                0,
                null,
                JASMINE,
                Event.WITHDRAWN,
                space,
                airlock,
                "v2",
                borrower,
                BOTH,
                null,
                null,
                null,
                null,
                null,
                "removed",
                null));
    written.forEach(this::recorded);
    recorded(lent(space, "hr-payroll", READ));
    recorded(lent(unique("sales"), airlock, READ));
    // Named apart from n, so that ORDER BY n is the number's order and not the text's
    db.sql(
            "INSERT INTO lending_events (actor, event, space, airlock, version, borrower_space,"
                + " borrower, tools) SELECT ?, 'lent', ?, 'hr-many', n::text AS version,"
                + " 'planning', 'workforce-cost', '[\"read_contract_terms\"]'::jsonb FROM"
                + " generate_series(1, 501) AS n ORDER BY n")
        .params(JASMINE, space)
        .update();

    // Act
    List<LendingEvent> newest = events.list(space, airlock, null);
    List<LendingEvent> older = events.list(space, airlock, newest.get(1).id());
    List<LendingEvent> page = events.list(space, "hr-many", null);

    // Assert: the airlock's own rows, every column as written, newest first; before a row, the
    // rows older than it; a page holds the newest five hundred
    assertThat(newest)
        .usingRecursiveFieldByFieldElementComparatorIgnoringFields("id", "at")
        .containsExactlyElementsOf(written.reversed());
    assertThat(newest)
        .allSatisfy(row -> {
          assertThat(row.id()).isPositive();
          assertThat(row.at()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        });
    assertThat(older).containsExactlyElementsOf(newest.subList(2, newest.size()));
    assertThat(page).hasSize(LendingEvents.PAGE);
    assertThat(page.getFirst().version()).isEqualTo("501");
    assertThat(page.getLast().version()).isEqualTo("2");
  }

  // A connector is named on the row of a borrowing version alone (V14): every other row is about
  // the lending entry, and a reader that took connectors off it would be told what was never so.
  @ParameterizedTest
  @EnumSource(mode = EnumSource.Mode.EXCLUDE, names = "BORROWER_VERSION")
  void givenConnectorsOnARowOfTheEntry_whenInserted_thenRefusedByTheCheck(Event event) {
    // Arrange: lent, tools_changed, version_moved and withdrawn, each a row as the record writes
    // it, but naming a connector
    String space = unique("hr");
    Borrower borrower = new Borrower("planning", "workforce-cost");
    LendingEvent written =
        switch (event) {
          case LENT -> LendingEvent.lent(JASMINE, space, "hr-contracts", "v1", borrower, READ);
          case TOOLS_CHANGED ->
              LendingEvent.toolsChanged(JASMINE, space, "hr-contracts", "v1", borrower, BOTH, READ);
          case VERSION_MOVED ->
              LendingEvent.versionMoved(JASMINE, space, "hr-contracts", "v2", "v1");
          case WITHDRAWN ->
              LendingEvent.withdrawn(
                  JASMINE, space, "hr-contracts", "v1", borrower, READ, "removed");
          case BORROWER_VERSION -> throw new IllegalArgumentException("may name connectors");
        };
    LendingEvent row = naming(written, List.of(new Connector("records", "archive")));

    // Act
    var recorded = assertThatThrownBy(() -> recorded(row));

    // Assert: and nothing written
    recorded
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .hasMessageContaining("lending_events_connectors_only_on_borrower_version");
    assertThat(events.list(space, "hr-contracts", null)).isEmpty();
  }

  @Test
  void givenNoTransaction_whenRecorded_thenRefused() {
    // Arrange
    String space = unique("hr");

    // Act
    var recorded = assertThatThrownBy(() -> events.record(lent(space, "hr-contracts", READ)));

    // Assert: alone, the row would commit whatever became of the save that caused it
    recorded.isInstanceOf(IllegalTransactionStateException.class);
    assertThat(events.list(space, "hr-contracts", null)).isEmpty();
  }

  // Two tabs of one developer: the one that read before the newest row came answers last.
  @Test
  void givenARowMarkedSeen_whenAnOlderOneIsMarked_thenTheNewerStays() {
    // Arrange
    String space = unique("hr");
    events.markSeen(space, "hr-contracts", JASMINE, 42);

    // Act
    events.markSeen(space, "hr-contracts", JASMINE, 41);

    // Assert: and nobody else has been shown anything
    assertThat(events.seen(space, "hr-contracts", JASMINE)).isEqualTo(42);
    assertThat(events.seen(space, "hr-contracts", "eric@example.com")).isZero();
  }

  // The reconciliation runs reachedSinceLent before each marked transaction commits, and its
  // subquery once for each borrower_version row: an entry's last lent row must be looked up in the
  // index, its event among the index's conditions, not sifted from the entry's rows in the table.
  // No plan's text shows whether event comes before id, which makes the lookup one descent: the
  // index's definition does, and is asserted beside the plan.
  // The record is the test's own, analysed in its transaction, so the plan does not depend on other
  // tests' rows; with sequential scans priced out, its few thousand rows are not simply read whole.
  // lastOfEachEntry is not asserted: on this record alone the planner read it through
  // lending_events_airlock, by a small margin of cost.
  @Test
  void
      givenARecord_whenReachedSinceLentIsPlanned_thenEachEntrysLastLentIsLookedUpInTheEntryIndex() {
    // Arrange, then Act, in one transaction that rolls back: the record and the setting end with it
    String space = unique("hr");
    List<String> plan =
        transactions.execute(status -> {
          status.setRollbackOnly();
          // Arrange
          aRecord(space);
          db.sql("ANALYZE lending_events").update();
          db.sql("SET LOCAL enable_seqscan = off").update();

          // Act
          return db.sql("EXPLAIN (COSTS OFF) " + LendingEvents.REACHED_SINCE_LENT)
              .query(String.class)
              .list();
        });

    // Assert: the subquery's scan, the one that names the table l, and its index conditions; then
    // the index's columns, event before id
    assertThat(String.join("\n", plan))
        .containsPattern(
            "using lending_events_entry on lending_events l\n"
                + " +Index Cond: .*\\(event = 'lent'::text\\)");
    assertThat(
            db.sql("SELECT indexdef FROM pg_indexes WHERE indexname = 'lending_events_entry'")
                .query(String.class)
                .single())
        .endsWith("(space, airlock, borrower_space, borrower, event, id DESC)");
  }

  private static LendingEvent lent(String space, String airlock, List<String> tools) {
    return new LendingEvent(
        0,
        null,
        JASMINE,
        Event.LENT,
        space,
        airlock,
        "v1",
        new Borrower("planning", "workforce-cost"),
        tools,
        null,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  /**
   * A record as the reconciliation meets it, written in the caller's transaction as the table's
   * owner. Four lending airlocks are lent to three borrowers each and their tools changed twice,
   * then five borrowing versions are written forty times each; every second borrower's entry is
   * withdrawn, lent again and written as often since. Most of its 3,244 rows are borrower_version.
   */
  private void aRecord(String space) {
    String entries = " FROM generate_series(1, 4) AS a, generate_series(1, 3) AS b";
    String everySecond = " WHERE b % 2 = 0";
    String lent =
        "INSERT INTO lending_events (actor, event, space, airlock, version, borrower_space,"
            + " borrower, tools) SELECT :actor, 'lent', :space, 'lending-' || a, 'v1',"
            + " 'planning', 'borrower-' || b, '[\"read_contract_terms\"]'::jsonb"
            + entries;
    String toolsChanged =
        "INSERT INTO lending_events (actor, event, space, airlock, version, borrower_space,"
            + " borrower, tools, tools_before) SELECT :actor, 'tools_changed', :space,"
            + " 'lending-' || a, 'v1', 'planning', 'borrower-' || b, '[\"read_contract_terms\","
            + " \"read_payroll\"]'::jsonb, '[\"read_contract_terms\"]'::jsonb"
            + entries
            + ", generate_series(1, 2)";
    // Ordered so that each round writes every borrowing version once, as models change over time
    String written =
        "INSERT INTO lending_events (actor, event, space, airlock, version, borrower_space,"
            + " borrower, borrowing_version, models) SELECT 'aisolate', 'borrower_version', :space,"
            + " 'lending-' || a, 'v1', 'planning', 'borrower-' || b, 'v' || v, '[]'::jsonb"
            + entries
            + ", generate_series(1, 40) AS n, generate_series(1, 5) AS v";
    String withdrawn =
        "INSERT INTO lending_events (actor, event, space, airlock, version, borrower_space,"
            + " borrower, tools, why) SELECT :actor, 'withdrawn', :space, 'lending-' ||"
            + " a, 'v1', 'planning', 'borrower-' || b, '[\"read_contract_terms\","
            + " \"read_payroll\"]'::jsonb, 'removed'"
            + entries;
    List.of(
            lent,
            toolsChanged,
            written + " ORDER BY n, v",
            withdrawn + everySecond,
            lent + everySecond,
            written + everySecond + " ORDER BY n, v")
        .forEach(step -> db.sql(step).param("actor", JASMINE).param("space", space).update());
  }

  /** One row, committed by a transaction that holds nothing else. */
  /** The row with {@code connectors}, every other column as it was. */
  private static LendingEvent naming(LendingEvent row, List<Connector> connectors) {
    return new LendingEvent(
        row.id(),
        row.at(),
        row.actor(),
        row.event(),
        row.space(),
        row.airlock(),
        row.version(),
        row.borrower(),
        row.tools(),
        row.toolsBefore(),
        row.versionBefore(),
        row.borrowingVersion(),
        row.models(),
        connectors,
        row.why(),
        row.unseen());
  }

  private void recorded(LendingEvent row) {
    transactions.executeWithoutResult(status -> events.record(row));
  }

  /** A space no other test of the class names: they share the table, which keeps every row. */
  private static String unique(String name) {
    return name + "-" + UUID.randomUUID().toString().substring(0, 8);
  }
}
