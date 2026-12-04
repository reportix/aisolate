package com.reportix.aisolate.backend.domain.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.support.Containers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * An install's audit lines as V5 leaves them: the two text columns go, and each line stays, marked
 * clear, with the body its chain was computed over.
 */
class AuditSealingMigrationTest {

  private static final String DATABASE = "audit_sealing_migration";

  @Test
  void givenLinesStoredBeforeSealing_whenMigrated_thenTheyAreClearAndTheirChainVerifies()
      throws SQLException {
    // Arrange: two lines of one airlock, the second chained to the first, the table append-only
    String url = freshDatabase();
    migrate(url, "4");
    String first =
        insertAsStoredBeforeSealing(
            url,
            AuditLine.GENESIS,
            "2026-10-18T09:11:57.006Z",
            "What is my gross salary?",
            "Your gross salary is 78,000 EUR.");
    insertAsStoredBeforeSealing(
        url, first, "2026-10-18T09:12:40Z", "And my notice period?", "Three months.");

    // Act
    migrate(url, "5");

    // Assert
    assertThat(
            query(
                url,
                "SELECT table_name || '.' || column_name FROM information_schema.columns WHERE"
                    + " table_name LIKE 'audit_events%' AND column_name IN ('question',"
                    + " 'answer')"))
        .as("the text columns, of the table and of its partitions")
        .isEmpty();
    assertThat(
            query(
                url,
                "SELECT text_mode || ', ' || coalesce(key_id, 'no key') FROM audit_events ORDER BY"
                    + " id"))
        .containsExactly("clear, no key", "clear, no key");
    // Today's code reads today's table (V10 adds the model id column): the lines verify once the
    // later migrations ran too, which change no line
    migrate(url, "latest");
    AuditService.Verification verification = service(url).verify("acme", "hr");
    assertThat(verification.status()).isEqualTo("ok");
    assertThat(verification.events()).isEqualTo(2);
    assertThatThrownBy(() ->
            execute(
                url,
                "UPDATE audit_events SET text_mode = 'sealed', key_id ="
                    + " 'pk_00000000000000a1'"))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("append-only");
  }

  /**
   * One line as the code before sealing stored it: its question and its answer in the body and in
   * the two columns read from it. Returns its hash, which the next line chains to.
   */
  private static String insertAsStoredBeforeSealing(
      String url, String prevHash, String ts, String question, String answer) throws SQLException {
    // Canonical, as the ingest wrote it: the keys sorted, nothing between them
    String body =
        """
        {"airlock":"hr","answer":"%s","event":"exchange","outcome":"answered","question":"%s",\
        "space":"acme","ts":"%s","user":"eric@example.com","version":"v1"}\
        """
            .formatted(answer, question, ts);
    String hash = AuditLine.sha256(prevHash + body);
    try (Connection db = DriverManager.getConnection(url, "aisolate", "aisolate");
        PreparedStatement insert =
            db.prepareStatement(
                "INSERT INTO audit_events (ts, space, airlock, version, event, user_email,"
                    + " outcome, question, answer, body, digest, prev_hash, hash) VALUES (?,"
                    + " 'acme', 'hr', 'v1', 'exchange', 'eric@example.com', 'answered', ?, ?, ?,"
                    + " ?, ?, ?)")) {
      insert.setTimestamp(1, Timestamp.from(Instant.parse(ts)));
      insert.setString(2, question);
      insert.setString(3, answer);
      insert.setString(4, body);
      insert.setString(5, AuditLine.sha256(body));
      insert.setString(6, prevHash);
      insert.setString(7, hash);
      insert.executeUpdate();
    }
    return hash;
  }

  /** The audit trail over that database, as the backend wires it. */
  private static AuditService service(String url) {
    DataSource database = new DriverManagerDataSource(url, "aisolate", "aisolate");
    return new AuditService(
        new AuditRepository(JdbcClient.create(database)),
        new AuditProperties(null, 8085, 84, null, ""),
        new AuditProperties.Gateway(1048576, 1048576),
        new TransactionTemplate(new DataSourceTransactionManager(database)));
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
