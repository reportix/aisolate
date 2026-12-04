package com.reportix.aisolate.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.reportix.aisolate.backend.support.Containers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * An install's versions as the builders migration leaves them, every one a developer's and none
 * opened, and what the row refuses of a version built in the AIsolate UI: one that is built by
 * halves, opened, with code of its own, in no state of the five, or following no version of its
 * airlock.
 */
class V6MigrationIntegrationTest {

  /** The migration's name: its number may change before the branch merges, its name does not. */
  private static final String MIGRATION = "builders";

  /** The columns the migration adds: the developer's switch, then what a built version records. */
  private static final String ADDED =
      "opened, built_from, built_by, state, testers, invalid_reason, publication_note,"
          + " review_note, running_since";

  /** The start of every row the tests below insert; each goes on with the columns it sets. */
  private static final String INSERT =
      "INSERT INTO airlock_versions (airlock_id, version, definition, ";

  /** The migrated database the rows are tried in: hr-bot with its v1, another airlock's v2. */
  private static String migrated;

  @BeforeAll
  static void migrateWithAVersionToBuildFrom() throws SQLException {
    migrated = freshDatabase("v6_migration_rows");
    migrate(migrated, versionOf(migrated, MIGRATION, 0));
    execute(
        migrated,
        """
        INSERT INTO spaces (id, name) VALUES ('hr', 'HR');
        INSERT INTO airlocks (id, space_id, name) VALUES ('hr-bot', 'hr', 'HR bot'),
                                                         ('other', 'hr', 'Other');
        INSERT INTO airlock_versions (airlock_id, version, definition, jar_digest) VALUES
          ('hr-bot', 'v1', '{}', 'sha256:ab'), ('other', 'v2', '{}', 'sha256:cd');
        """);
  }

  @Test
  void givenVersionsFromBeforeBuilders_whenMigrated_thenNotOpenedAndNotBuilt() throws SQLException {
    // Arrange: one version a deploy brought with its code, one saved in the UI
    String url = freshDatabase("v6_migration");
    migrate(url, versionOf(url, MIGRATION, -1));
    execute(
        url,
        """
        INSERT INTO spaces (id, name) VALUES ('hr', 'HR');
        INSERT INTO airlocks (id, space_id, name) VALUES ('hr-bot', 'hr', 'HR bot');
        INSERT INTO airlock_versions (airlock_id, version, definition, jar_digest) VALUES
          ('hr-bot', 'v1', '{"llm": "granite"}', 'sha256:ab'),
          ('hr-bot', 'v2', '{"llm": "granite"}', NULL);
        """);

    // Act
    migrate(url, versionOf(url, MIGRATION, 0));

    // Assert
    assertThat(rows(url, "SELECT version, " + ADDED + " FROM airlock_versions ORDER BY version"))
        .containsExactly(
            "v1|f|null|null|null|null|null|null|null|null",
            "v2|f|null|null|null|null|null|null|null|null");
  }

  @Test
  void givenAWholeBuiltRow_whenInserted_thenKept() throws SQLException {
    // Arrange: what every refused row below is, less its one fault
    String insert =
        INSERT
            + "built_from, built_by, state) VALUES ('hr-bot', 'whole', '{}', 'v1',"
            + " 'guest@example.com', 'draft')";

    // Act
    execute(migrated, insert);

    // Assert
    assertThat(rows(migrated, "SELECT " + ADDED + " FROM airlock_versions WHERE version = 'whole'"))
        .containsExactly("f|v1|guest@example.com|draft|null|null|null|null|null");
  }

  static Stream<Arguments> rowsThatAreNotWhole() {
    String built = "'hr-bot', 'b1', '{}', 'v1', 'guest@example.com', ";
    return Stream.of(
        Arguments.of(
            "a state without built_from",
            INSERT + "state) VALUES ('hr-bot', 'b1', '{}', 'draft')",
            "built_version_whole"),
        Arguments.of(
            "built_from without built_by",
            INSERT + "built_from, state) VALUES ('hr-bot', 'b1', '{}', 'v1', 'draft')",
            "built_version_whole"),
        Arguments.of(
            "built_from and built_by without a state",
            INSERT
                + "built_from, built_by) VALUES ('hr-bot', 'b1', '{}', 'v1', 'guest@example.com')",
            "built_version_whole"),
        Arguments.of(
            "opened with built_from",
            INSERT + "built_from, built_by, state, opened) VALUES (" + built + "'draft', true)",
            "built_version_is_not_opened"),
        Arguments.of(
            "built_from with jar_digest",
            INSERT
                + "built_from, built_by, state, jar_digest) VALUES ("
                + built
                + "'draft', 'sha256:ef')",
            "built_version_has_no_code"),
        Arguments.of(
            "the state live",
            INSERT + "built_from, built_by, state) VALUES (" + built + "'live')",
            "airlock_versions_state_check"),
        // v2 is a version, of another airlock
        Arguments.of(
            "built_from naming no version of the airlock",
            INSERT
                + "built_from, built_by, state) VALUES ('hr-bot', 'b1', '{}', 'v2',"
                + " 'guest@example.com', 'draft')",
            "built_from_is_a_version"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rowsThatAreNotWhole")
  void givenABuiltRowThatIsNotWhole_whenInserted_thenRefused(
      String fault, String insert, String constraint) {
    // Arrange: the migrated database, where the same row without its fault is kept

    // Act
    var inserted = assertThatThrownBy(() -> execute(migrated, insert));

    // Assert: by the constraint the fault is for, not by another mistake of the row
    inserted.isInstanceOf(SQLException.class).hasMessageContaining('"' + constraint + '"');
  }

  @Test
  void givenTheRoleTheRecordIsWrittenAs_whenItsRightsAreRead_thenToAddAndToReadAlone()
      throws SQLException {
    // Arrange: the migrated database
    String rights =
        "SELECT privilege_type FROM information_schema.role_table_grants WHERE table_name ="
            + " 'version_events' AND grantee = 'aisolate_audit_writer' ORDER BY privilege_type";

    // Act
    List<String> granted = rows(migrated, rights);

    // Assert: no right to change or remove a row, were the triggers ever gone
    assertThat(granted).containsExactly("INSERT", "SELECT");
  }

  /** A database of its own in the shared container, so the other classes' seed never meets it. */
  private static String freshDatabase(String name) throws SQLException {
    var postgres = Containers.aisolate();
    execute(postgres.getJdbcUrl(), "DROP DATABASE IF EXISTS " + name);
    execute(postgres.getJdbcUrl(), "CREATE DATABASE " + name);
    return "jdbc:postgresql://"
        + postgres.getHost()
        + ":"
        + postgres.getMappedPort(5432)
        + "/"
        + name;
  }

  private static Flyway flyway(String url, String target) {
    var configuration =
        Flyway.configure()
            .dataSource(url, "aisolate", "aisolate")
            .locations("classpath:db/migration");
    return (target == null ? configuration : configuration.target(target)).load();
  }

  private static void migrate(String url, String target) {
    flyway(url, target).migrate();
  }

  /**
   * The version Flyway knows the migration of that name by, or the one {@code offset} places from
   * it in the order they run: -1 is the schema as an install has it before this migration.
   */
  private static String versionOf(String url, String name, int offset) {
    MigrationInfo[] all = flyway(url, null).info().all();
    for (int i = 0; i < all.length; i++) {
      if (all[i].getDescription().equals(name)) {
        return all[i + offset].getVersion().getVersion();
      }
    }
    throw new IllegalStateException("no migration named " + name);
  }

  private static void execute(String url, String sql) throws SQLException {
    try (Connection db = DriverManager.getConnection(url, "aisolate", "aisolate");
        Statement statement = db.createStatement()) {
      statement.execute(sql);
    }
  }

  /** Every row of the query, its columns joined by {@code |}. */
  private static List<String> rows(String url, String sql) throws SQLException {
    try (Connection db = DriverManager.getConnection(url, "aisolate", "aisolate");
        Statement statement = db.createStatement();
        ResultSet rows = statement.executeQuery(sql)) {
      List<String> joined = new ArrayList<>();
      while (rows.next()) {
        StringBuilder row = new StringBuilder();
        for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
          row.append(i == 1 ? "" : "|").append(rows.getString(i));
        }
        joined.add(row.toString());
      }
      return joined;
    }
  }
}
