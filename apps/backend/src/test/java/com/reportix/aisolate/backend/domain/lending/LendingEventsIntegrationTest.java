package com.reportix.aisolate.backend.domain.lending;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Borrower;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Model;
import com.reportix.aisolate.backend.domain.lending.LendingEvents.Event;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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
 * that is the caller's alone, an airlock's rows are read newest first, a page at a time, and an
 * index serves the reconciliation's scans.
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

  // The reconciliation reads the whole record before each marked transaction commits. A test's
  // few rows are read cheapest from the table itself, which says nothing of a long record: with
  // sequential scans priced out, the plan names the index each scan can be served by.
  @Test
  void
      givenTheReconciliationsScans_whenPlannedWithoutSequentialScans_thenTheEntryIndexServesThem() {
    // Arrange
    Map<String, String> scans =
        Map.of(
            "lastOfEachEntry", LendingEvents.LAST_OF_EACH_ENTRY,
            "modelsSinceLent", LendingEvents.MODELS_SINCE_LENT);

    // Act: SET LOCAL ends with the transaction, so the setting reaches no other test
    Map<String, String> plans =
        transactions.execute(status -> {
          db.sql("SET LOCAL enable_seqscan = off").update();
          Map<String, String> planned = new TreeMap<>();
          scans.forEach((scan, sql) ->
              planned.put(
                  scan, String.join("\n", db.sql("EXPLAIN " + sql).query(String.class).list())));
          return planned;
        });

    // Assert
    assertThat(plans)
        .allSatisfy((scan, plan) -> assertThat(plan).as(scan).contains("lending_events_entry"));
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
        null);
  }

  /** One row, committed by a transaction that holds nothing else. */
  private void recorded(LendingEvent row) {
    transactions.executeWithoutResult(status -> events.record(row));
  }

  /** A space no other test of the class names: they share the table, which keeps every row. */
  private static String unique(String name) {
    return name + "-" + UUID.randomUUID().toString().substring(0, 8);
  }
}
