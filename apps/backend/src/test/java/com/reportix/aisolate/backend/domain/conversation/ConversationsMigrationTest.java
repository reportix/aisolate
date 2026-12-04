package com.reportix.aisolate.backend.domain.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.support.Containers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/**
 * The conversation tables come after audit sealing and builders: an install that already ran V5 and
 * V6 runs V7 alone, and V7 leaves V5's audit table and V6's versions and record of building as they
 * were. Both V6 and V7 add an append-only events table with a grant to the role that writes the
 * trails; neither takes a name of the other's.
 */
class ConversationsMigrationTest {

  private static final String DATABASE = "conversations_migration";

  @Test
  void
      givenADatabaseThatRanAuditSealingAndBuilders_whenMigrated_thenTheConversationTablesComeAndTheOthersStay()
          throws SQLException {
    // Arrange: an install of the version before conversations, with builders
    String url = freshDatabase();
    migrate(url, "6");
    List<String> auditColumns = columnsOf(url, "audit_events");
    List<String> versionColumns = columnsOf(url, "airlock_versions");
    List<String> recordColumns = columnsOf(url, "version_events");

    // Act
    migrate(url, "7");

    // Assert: in that order, each once, and nothing of audit_events or of builders changed
    assertThat(
            query(
                url,
                "SELECT version || ' ' || description FROM flyway_schema_history WHERE version IS"
                    + " NOT NULL ORDER BY installed_rank"))
        .endsWith("5 audit sealing", "6 builders", "7 conversations");
    assertThat(
            query(
                url,
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'"
                    + " AND table_name LIKE 'conversation%' ORDER BY table_name"))
        .containsExactly("conversation_events", "conversation_exchanges", "conversations");
    assertThat(columnsOf(url, "audit_events")).isEqualTo(auditColumns).contains("text_mode text");
    assertThat(columnsOf(url, "airlock_versions"))
        .isEqualTo(versionColumns)
        .contains("built_from text");
    assertThat(columnsOf(url, "version_events")).isEqualTo(recordColumns);
    // The role that writes the trails adds an erasure's row and changes none, and adds a step of
    // building as before
    for (String table : List.of("conversation_events", "version_events")) {
      assertThat(
              query(
                  url,
                  "SELECT privilege_type FROM information_schema.role_table_grants WHERE grantee ="
                      + " 'aisolate_audit_writer' AND table_name = '"
                      + table
                      + "' ORDER BY privilege_type"))
          .as(table)
          .containsExactly("INSERT", "SELECT");
    }
    // Each events table keeps its own refusal: one function and two triggers each
    assertThat(
            query(
                url,
                "SELECT c.relname || ' ' || t.tgname || ' ' || p.proname FROM pg_trigger t JOIN"
                    + " pg_class c ON c.oid = t.tgrelid JOIN pg_proc p ON p.oid = t.tgfoid WHERE"
                    + " NOT t.tgisinternal AND c.relname IN ('conversation_events',"
                    + " 'version_events') ORDER BY 1"))
        .containsExactly(
            "conversation_events conversation_events_append_only conversation_events_refuse",
            "conversation_events conversation_events_no_truncate conversation_events_refuse",
            "version_events version_events_append_only version_events_refuse",
            "version_events version_events_no_truncate version_events_refuse");
  }

  /** A database of its own in the shared container, so the other classes' rows never meet it. */
  private static String freshDatabase() throws SQLException {
    var postgres = Containers.aisolate();
    execute(postgres.getJdbcUrl(), "DROP DATABASE IF EXISTS " + DATABASE);
    execute(postgres.getJdbcUrl(), "CREATE DATABASE " + DATABASE);
    return "jdbc:postgresql://"
        + postgres.getHost()
        + ":"
        + postgres.getMappedPort(5432)
        + "/"
        + DATABASE;
  }

  private static void migrate(String url, String target) {
    Flyway.configure()
        .dataSource(url, "aisolate", "aisolate")
        .locations("classpath:db/migration")
        .target(target)
        .load()
        .migrate();
  }

  private static List<String> columnsOf(String url, String table) throws SQLException {
    return query(
        url,
        "SELECT column_name || ' ' || data_type FROM information_schema.columns WHERE table_name"
            + " = '"
            + table
            + "' ORDER BY ordinal_position");
  }

  private static void execute(String url, String sql) throws SQLException {
    try (Connection db = DriverManager.getConnection(url, "aisolate", "aisolate");
        Statement statement = db.createStatement()) {
      statement.execute(sql);
    }
  }

  /** The first column of every row. */
  private static List<String> query(String url, String sql) throws SQLException {
    List<String> values = new ArrayList<>();
    try (Connection db = DriverManager.getConnection(url, "aisolate", "aisolate");
        Statement statement = db.createStatement();
        ResultSet rows = statement.executeQuery(sql)) {
      while (rows.next()) values.add(rows.getString(1));
    }
    return values;
  }
}
