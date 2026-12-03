package com.reportix.aisolate.backend.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

/**
 * A version's row as the repository reads it: a developer's, an opened one, and one built in the
 * AIsolate UI with what its builder and its reviewer left on it. The built rows are written by SQL:
 * nothing builds one yet.
 */
@SpringBootTest(classes = BackendApplication.class)
// A database of its own: the other classes list every space and airlock there is.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=aisolate_version_rows")
class AirlockVersionRepositoryIntegrationTest {

  @Autowired AirlockVersionRepository versions;
  @Autowired JdbcClient db;

  @Test
  void givenADevelopersVersion_whenRead_thenNotOpenedAndNotBuilt() {
    // Arrange
    String airlock = airlockWithItsV1();

    // Act
    Row row = versions.find(airlock, "v1").orElseThrow();

    // Assert
    assertThat(row.opened()).isFalse();
    assertThat(row.built()).isNull();
  }

  @Test
  void givenAVersionADeveloperOpened_whenRead_thenOpenedAndNotBuilt() {
    // Arrange
    String airlock = airlockWithItsV1();
    db.sql("UPDATE airlock_versions SET opened = true WHERE airlock_id = ?")
        .param(airlock)
        .update();

    // Act
    Row row = versions.find(airlock, "v1").orElseThrow();

    // Assert
    assertThat(row.opened()).isTrue();
    assertThat(row.built()).isNull();
  }

  @Test
  void givenABuiltVersion_whenRead_thenWhatItsBuilderAndItsReviewerLeftOnIt() {
    // Arrange: a request that waits, refused once before, and Invalid since a deploy
    String airlock = airlockWithItsV1();
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition, built_from, built_by,"
                + " state, testers, invalid_reason, publication_note, review_note, running_since)"
                + " VALUES (?, 'summer', '{}'::jsonb, 'v1', 'guest@example.com',"
                + " 'awaiting_approval', '[\"guest@example.com\", \"eric@example.com\"]'::jsonb,"
                + " 'the tool read_records is gone', 'Ready for the team.', 'Shorten the prompt.',"
                + " '2026-12-01T09:30:00Z')")
        .param(airlock)
        .update();

    // Act: by each way a row is read alone or with the others
    Row found = versions.find(airlock, "summer").orElseThrow();
    List<Row> listed = versions.list(airlock);

    // Assert: the testers in the order they were listed, the builder first
    assertThat(found.opened()).isFalse();
    assertThat(found.built())
        .isEqualTo(
            new Built(
                "v1",
                "guest@example.com",
                Built.State.AWAITING_APPROVAL,
                List.of("guest@example.com", "eric@example.com"),
                "the tool read_records is gone",
                "Ready for the team.",
                "Shorten the prompt.",
                Instant.parse("2026-12-01T09:30:00Z")));
    assertThat(listed).extracting(Row::version).containsExactly("summer", "v1");
    assertThat(listed.getFirst().built()).isEqualTo(found.built());
    assertThat(listed.getLast().built()).isNull();
  }

  @ParameterizedTest
  @EnumSource(Built.State.class)
  void givenABuiltVersionInAnyStateOfTheDesign_whenRead_thenThatState(Built.State state) {
    // Arrange: the row holds the state by the word the code stores; nothing else is on it yet
    String airlock = airlockWithItsV1();
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition, built_from, built_by,"
                + " state) VALUES (?, 'summer', '{}'::jsonb, 'v1', 'guest@example.com', ?)")
        .params(airlock, state.stored())
        .update();

    // Act
    Built built = versions.find(airlock, "summer").orElseThrow().built();

    // Assert
    assertThat(built)
        .isEqualTo(new Built("v1", "guest@example.com", state, null, null, null, null, null));
  }

  /** A space of its own with one airlock and its version v1, as a developer's save leaves them. */
  private String airlockWithItsV1() {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    String airlock = "contracts-" + suffix;
    db.sql("INSERT INTO spaces (id, name) VALUES (?, 'HR')").param("hr-" + suffix).update();
    db.sql("INSERT INTO airlocks (id, space_id, name) VALUES (?, ?, 'Contracts')")
        .params(airlock, "hr-" + suffix)
        .update();
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition)"
                + " VALUES (?, 'v1', '{}'::jsonb)")
        .param(airlock)
        .update();
    return airlock;
  }
}
