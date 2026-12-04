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
 * The conversation tables come after audit sealing: an install that already ran V5 runs V6 alone,
 * and V6 leaves V5's audit table as V5 left it.
 */
class ConversationsMigrationTest {

  private static final String DATABASE = "conversations_migration";

  @Test
  void
      givenADatabaseThatRanAuditSealing_whenMigrated_thenTheConversationTablesComeAndTheAuditTableStays()
          throws SQLException {
    // Arrange: an install of the version before conversations
    String url = freshDatabase();
    migrate(url, "5");
    List<String> auditColumns = columnsOf(url, "audit_events");

    // Act
    migrate(url, "6");

    // Assert: in that order, each once, and nothing of audit_events changed
    assertThat(
            query(
                url,
                "SELECT version || ' ' || description FROM flyway_schema_history WHERE version IS"
                    + " NOT NULL ORDER BY installed_rank"))
        .endsWith("5 audit sealing", "6 conversations");
    assertThat(
            query(
                url,
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'"
                    + " AND table_name LIKE 'conversation%' ORDER BY table_name"))
        .containsExactly("conversation_events", "conversation_exchanges", "conversations");
    assertThat(columnsOf(url, "audit_events")).isEqualTo(auditColumns).contains("text_mode text");
    // The role that writes the trails adds an erasure's row and changes none
    assertThat(
            query(
                url,
                "SELECT privilege_type FROM information_schema.role_table_grants WHERE grantee ="
                    + " 'aisolate_audit_writer' AND table_name = 'conversation_events' ORDER BY"
                    + " privilege_type"))
        .containsExactly("INSERT", "SELECT");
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
