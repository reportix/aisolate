package com.reportix.aisolate.backend.domain.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The tables of openings as the migration leaves them: the record refuses to change or lose a row,
 * whoever asks, its writer touches no request, and a request that breaks a rule is not stored.
 */
@SpringBootTest(classes = BackendApplication.class)
// A database of its own: the rows below are not the record of any opening the other classes make.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=aisolate_openings_migration")
class AuditOpeningsMigrationTest {

  private static final String OWNER = "aisolate";
  private static final String WRITER = "aisolate_audit_writer";

  @Autowired JdbcClient db;
  @Autowired TransactionOperations transactions;

  static Stream<Arguments> changes() {
    // TRUNCATE of a partition does not reach its parent's trigger: each month carries its own
    String month =
        "audit_opening_events_"
            + YearMonth.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyy_MM"));
    return Stream.of(
        arguments(OWNER, "UPDATE audit_opening_events SET actor = 'x'", "append-only"),
        arguments(OWNER, "DELETE FROM audit_opening_events", "append-only"),
        arguments(OWNER, "TRUNCATE audit_opening_events", "append-only"),
        arguments(OWNER, "TRUNCATE " + month, "append-only"),
        arguments(WRITER, "UPDATE audit_opening_events SET actor = 'x'", "permission denied"),
        arguments(WRITER, "DELETE FROM audit_opening_events", "permission denied"),
        // A request's state is the service's, as the backend's own role: the record's writer may
        // only add to the record
        arguments(WRITER, "UPDATE audit_openings SET note = 'x'", "permission denied"));
  }

  @ParameterizedTest
  @MethodSource("changes")
  void givenTheRecord_whenChangedOrEmptied_thenRefused(String role, String sql, String refusal) {
    // Arrange: a row for the change to meet, as the record's writer adds one
    transactions.executeWithoutResult(status -> {
      db.sql("SET LOCAL ROLE " + WRITER).update();
      db.sql(
              "INSERT INTO audit_opening_events (at, opening_id, event, actor, body, prev_hash,"
                  + " hash) VALUES (now(), 1, 'read', NULL, '{}', repeat('0', 64), repeat('0',"
                  + " 64))")
          .update();
    });
    int rows = count();

    // Act
    Throwable thrown =
        catchThrowable(() ->
            transactions.executeWithoutResult(status -> {
              db.sql("SET LOCAL ROLE " + role).update();
              db.sql(sql).update();
            }));

    // Assert
    assertThat(thrown)
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .hasMessageContaining(refusal);
    assertThat(count()).isEqualTo(rows);
  }

  @Test
  void givenTheAuditTrail_whenMigrated_thenAPersonsLinesAreFoundByTheirKey() {
    // Act
    String index =
        db.sql(
                "SELECT indexdef FROM pg_indexes WHERE tablename = 'audit_events' AND indexname"
                    + " = 'audit_events_key'")
            .query(String.class)
            .single();

    // Assert
    assertThat(index).endsWith("(key_id, id)");
  }

  static Stream<Arguments> brokenRules() {
    return Stream.of(
        arguments(named("a key id that is no key's", Map.of("key_id", "'pk_1'"))),
        arguments(named("no reason", Map.of("reason", "''"))),
        arguments(named("a role that requests nothing", Map.of("requester_role", "'admin'"))),
        arguments(named("a state of no request", Map.of("state", "'open'"))),
        arguments(
            named("a period that ends before it starts", Map.of("period_to", "'2026-10-15'"))),
        arguments(named("an airlock without its space", Map.of("airlock", "'hr'"))),
        arguments(named("a request that expires", Map.of("expires_at", "now()"))),
        arguments(named("an opening approved without an end", Map.of("state", "'approved'"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("brokenRules")
  void givenARequestThatBreaksARule_whenStored_thenRefused(Map<String, String> broken) {
    // Arrange: a request as it is first stored, then the one value that breaks a rule
    Map<String, String> row = new LinkedHashMap<>();
    row.put("key_id", "'pk_00000000000000a1'");
    row.put("period_from", "'2026-10-16'");
    row.put("period_to", "'2026-10-16'");
    row.put("reason", "'Suspected fraud.'");
    row.put("requester_sub", "'4f1c-sub'");
    row.put("requester", "'auditor@example.com'");
    row.put("requester_role", "'auditor'");
    row.put("state", "'requested'");
    row.put("requested_at", "now()");
    stored(row);
    row.putAll(broken);

    // Act
    Throwable thrown = catchThrowable(() -> stored(row));

    // Assert
    assertThat(thrown)
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .hasMessageContaining("violates check constraint");
  }

  private void stored(Map<String, String> row) {
    db.sql(
            "INSERT INTO audit_openings ("
                + String.join(", ", row.keySet())
                + ") VALUES ("
                + String.join(", ", row.values())
                + ")")
        .update();
  }

  private int count() {
    return db.sql("SELECT count(*)::int FROM audit_opening_events").query(Integer.class).single();
  }
}
