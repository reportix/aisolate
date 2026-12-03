package com.reportix.aisolate.backend.domain.builder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.domain.space.SpaceService;
import com.reportix.aisolate.backend.domain.space.SpacesDeletedDTO;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The record of the versions' steps: a row commits with the step it records or not at all, nothing
 * changes or removes one, and it outlives the spaces it names.
 */
@SpringBootTest(classes = BackendApplication.class)
// A database of its own: the reset below takes every space, the other classes' seed included.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=aisolate_version_events")
class VersionEventsIntegrationTest {

  /** A developer of the space, and two who build in it. */
  private static final String JASMINE = "jasmine@example.com";

  private static final String GUEST = "guest@example.com";
  private static final String NORA = "nora@example.com";

  /** The admin, who resets the spaces. */
  private static final String ANDREW = "andrew@example.com";

  @Autowired VersionEvents events;
  @Autowired AirlockVersionRepository versions;
  @Autowired SpaceService spaces;
  @Autowired JdbcClient db;
  @Autowired TransactionOperations transactions;

  @Test
  void givenAStep_whenRecordedInItsTransaction_thenOneRowWithWhoAndWhen() {
    // Arrange
    String space = unique("hr");

    // Act
    transactions.executeWithoutResult(
        step -> events.record(GUEST, Action.BUILT, space, "contracts", "summer", GUEST, "from v1"));

    // Assert
    List<VersionEvent> recorded = events.list(space, null, null, null, null);
    assertThat(recorded).hasSize(1);
    VersionEvent row = recorded.getFirst();
    assertThat(row)
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0, null, GUEST, Action.BUILT, space, "contracts", "summer", GUEST, "from v1"));
    assertThat(row.id()).isPositive();
    assertThat(row.at()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
  }

  @ParameterizedTest
  @EnumSource(Action.class)
  void givenAnyStepOfTheDesign_whenRecorded_thenTheRowNamesIt(Action action) {
    // Arrange
    String space = unique("hr");

    // Act
    recorded(JASMINE, action, space, "contracts", "v1", null, null);

    // Assert: the table knows the step by the word the code writes, and reads it back as the step
    assertThat(events.list(space, null, null, null, null))
        .extracting(VersionEvent::action)
        .containsExactly(action);
    assertThat(
            db.sql("SELECT action FROM version_events WHERE space = ?")
                .param(space)
                .query(String.class)
                .single())
        .isEqualTo(action.stored());
  }

  // The record never says what did not happen.
  @Test
  void givenAStepThatRollsBack_whenRecorded_thenNoRow() {
    // Arrange
    String space = unique("hr");

    // Act
    transactions.executeWithoutResult(step -> {
      events.record(GUEST, Action.BUILT, space, "contracts", "summer", GUEST, "from v1");
      step.setRollbackOnly();
    });

    // Assert
    assertThat(events.list(space, null, null, null, null)).isEmpty();
  }

  // Nor does a step happen that the record does not say.
  @Test
  void givenAStepWhoseRecordIsRefused_whenItGoesOnAndCommits_thenTheStepIsNotKept() {
    // Arrange: a step that writes its version's row, and a row the record cannot take (no actor)
    String space = unique("hr");
    String airlock = unique("contracts");
    developersVersion(space, airlock);

    // Act: the step swallows what the record threw and ends as if all were well
    var step =
        assertThatThrownBy(() ->
            transactions.executeWithoutResult(status -> {
              db.sql("UPDATE airlock_versions SET opened = true WHERE airlock_id = ?")
                  .param(airlock)
                  .update();
              try {
                events.record(null, Action.OPENED, space, airlock, "v1", null, null);
              } catch (DataAccessException swallowed) {
                // goes on
              }
            }));

    // Assert
    step.isInstanceOf(UnexpectedRollbackException.class);
    assertThat(versions.find(airlock, "v1").orElseThrow().opened()).isFalse();
    assertThat(events.list(space, null, null, null, null)).isEmpty();
  }

  @Test
  void givenARecordedStep_whenTheTransactionGoesOn_thenItRunsAsTheBackendsRoleAgain() {
    // Arrange: the record's role may read and add to the record and touch nothing else
    String space = unique("hr");
    String airlock = unique("contracts");
    developersVersion(space, airlock);
    String backend = db.sql("SELECT current_user").query(String.class).single();

    // Act: the step records first, then writes its version's row
    String after =
        transactions.execute(step -> {
          events.record(JASMINE, Action.OPENED, space, airlock, "v1", null, null);
          db.sql("UPDATE airlock_versions SET opened = true WHERE airlock_id = ?")
              .param(airlock)
              .update();
          return db.sql("SELECT current_user").query(String.class).single();
        });

    // Assert
    assertThat(after).isEqualTo(backend);
    assertThat(versions.find(airlock, "v1").orElseThrow().opened()).isTrue();
    assertThat(events.list(space, null, null, null, null)).hasSize(1);
  }

  // A step that took a lesser role for its transaction keeps it: the record must neither raise it
  // to the backend's own in silence nor leave it under the record's writer. The audit trail's
  // writes run under such a role.
  @Test
  void givenATransactionUnderALesserRole_whenRecorded_thenItIsStillUnderThatRole() {
    // Arrange: a lesser role of the test's own, which is neither the backend's nor the writer's:
    // were it the writer's, a record that left its role on the transaction would pass. It needs no
    // right, since the step only asks who it runs as. Roles are the server's, so it may exist
    String space = unique("hr");
    String lesser = "aisolate_test_lesser_step";
    db.sql(
            "DO $$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = '"
                + lesser
                + "') THEN CREATE ROLE "
                + lesser
                + " NOLOGIN; END IF; END $$")
        .update();
    String backend = db.sql("SELECT current_user").query(String.class).single();

    // Act
    String after =
        transactions.execute(step -> {
          db.sql("SET LOCAL ROLE " + lesser).update();
          events.record(JASMINE, Action.OPENED, space, "contracts", "v1", null, null);
          return db.sql("SELECT current_user").query(String.class).single();
        });

    // Assert: still the lesser role inside, and the backend's own once the transaction ended
    assertThat(after).isEqualTo(lesser).isNotEqualTo(backend);
    assertThat(db.sql("SELECT current_user").query(String.class).single()).isEqualTo(backend);
    assertThat(events.list(space, null, null, null, null)).hasSize(1);
  }

  @Test
  void givenTwoStepsInOneTransaction_whenRecorded_thenBothRowsAndTheBackendsRoleBetweenAndAfter() {
    // Arrange
    String space = unique("hr");
    String backend = db.sql("SELECT current_user").query(String.class).single();

    // Act
    List<String> roles =
        transactions.execute(step -> {
          events.record(GUEST, Action.BUILT, space, "contracts", "summer", GUEST, "from v1");
          String between = db.sql("SELECT current_user").query(String.class).single();
          events.record(GUEST, Action.REPAIRED, space, "contracts", "summer", GUEST, null);
          String afterBoth = db.sql("SELECT current_user").query(String.class).single();
          return List.of(between, afterBoth);
        });

    // Assert
    assertThat(roles).containsExactly(backend, backend);
    assertThat(events.list(space, null, null, null, null))
        .extracting(VersionEvent::action)
        .containsExactly(Action.REPAIRED, Action.BUILT);
  }

  @Test
  void givenNoTransaction_whenRecorded_thenRefused() {
    // Arrange
    String space = unique("hr");

    // Act
    var recorded =
        assertThatThrownBy(
            () -> events.record(GUEST, Action.BUILT, space, "contracts", "summer", GUEST, null));

    // Assert: alone, the row would commit whatever became of its step
    recorded.isInstanceOf(IllegalTransactionStateException.class);
    assertThat(events.list(space, null, null, null, null)).isEmpty();
  }

  @Test
  void givenTheRecordsRoleWithoutItsRightToAdd_whenRecorded_thenRefused() {
    // Arrange: only the role the record is written as loses the right; the backend's keeps it
    String space = unique("hr");
    db.sql("REVOKE INSERT ON version_events FROM aisolate_audit_writer").update();
    try {

      // Act
      var recorded =
          assertThatThrownBy(
              () -> recorded(GUEST, Action.BUILT, space, "c", "summer", GUEST, null));

      // Assert: the row is written with that role's rights, not with the backend's own
      recorded
          .isInstanceOf(DataAccessException.class)
          .rootCause()
          .hasMessageContaining("permission denied");
      assertThat(events.list(space, null, null, null, null)).isEmpty();
    } finally {
      db.sql("GRANT INSERT ON version_events TO aisolate_audit_writer").update();
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE version_events SET note = 'x'",
        "DELETE FROM version_events",
        "TRUNCATE version_events"
      })
  void givenTheRecord_whenChanged_thenRefusedAsAppendOnly(String sql) {
    // Arrange: a row for the change to meet, asked as the backend's own role, the table's owner
    String space = unique("hr");
    recorded(GUEST, Action.BUILT, space, "contracts", "summer", GUEST, "from v1");

    // Act
    var change = assertThatThrownBy(() -> db.sql(sql).update());

    // Assert
    change.isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("append-only");
    assertThat(events.list(space, null, null, null, null))
        .extracting(VersionEvent::note)
        .containsExactly("from v1");
  }

  @Test
  void givenRowsOfTwoBuilders_whenListedForOne_thenOnlyTheirs() {
    // Arrange: a developer opens a version, two builders build from it, one asks to publish
    String space = unique("hr");
    recorded(JASMINE, Action.OPENED, space, "contracts", "v1", null, null);
    recorded(GUEST, Action.BUILT, space, "contracts", "summer", GUEST, "from v1");
    recorded(NORA, Action.BUILT, space, "contracts", "autumn", NORA, "from v1");
    recorded(GUEST, Action.PUBLICATION_ASKED, space, "contracts", "summer", GUEST, "Ready.");
    // a developer's step on a builder's version is a row of that builder's version
    recorded(JASMINE, Action.REFUSED, space, "contracts", "summer", GUEST, "Shorten it.");

    // Act
    List<VersionEvent> theirs = events.list(space, null, null, GUEST, null);

    // Assert
    assertThat(theirs)
        .extracting(VersionEvent::action)
        .containsExactly(Action.REFUSED, Action.PUBLICATION_ASKED, Action.BUILT);
    assertThat(theirs).extracting(VersionEvent::builtBy).containsOnly(GUEST);
  }

  @Test
  void givenABuilderWhoseEmailLowerCasingFoldsIntoAnothers_whenListedForOne_thenOnlyTheirs() {
    // Arrange: the Kelvin sign is no k, by code point so that no editor normalises it into one
    String space = unique("hr");
    String erik = "erik@example.com";
    String kelvin = "eri" + Character.toString(0x212A) + "@example.com";
    recorded(erik, Action.BUILT, space, "contracts", "summer", erik, null);
    recorded(kelvin, Action.BUILT, space, "contracts", "autumn", kelvin, null);

    // Act
    List<VersionEvent> eriks = events.list(space, null, null, erik, null);
    List<VersionEvent> kelvins = events.list(space, null, null, kelvin, null);

    // Assert: compared as stored; the callers fold what may be folded before they ask
    assertThat(eriks).extracting(VersionEvent::version).containsExactly("summer");
    assertThat(kelvins).extracting(VersionEvent::version).containsExactly("autumn");
  }

  static Stream<Arguments> whatARowNames() {
    return Stream.of(
        Arguments.of("its space", null, null, List.of("4", "3", "2", "1")),
        Arguments.of("its airlock", "contracts", null, List.of("3", "2", "1")),
        Arguments.of("its version", "contracts", "summer", List.of("2")),
        Arguments.of("a version's name in every airlock", null, "summer", List.of("4", "2")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("whatARowNames")
  void givenTheRecordOfASpace_whenListedByWhatARowNames_thenThoseRowsNewestFirst(
      String named, String airlock, String version, List<String> notes) {
    // Arrange: two airlocks of the space and a row of another space; the notes count the steps
    String space = unique("hr");
    recorded(JASMINE, Action.OPENED, space, "contracts", "v1", null, "1");
    recorded(GUEST, Action.BUILT, space, "contracts", "summer", GUEST, "2");
    recorded(NORA, Action.BUILT, space, "contracts", "autumn", NORA, "3");
    recorded(GUEST, Action.BUILT, space, "payroll", "summer", GUEST, "4");
    recorded(GUEST, Action.BUILT, unique("sales"), "leads", "summer", GUEST, "5");

    // Act
    List<VersionEvent> listed = events.list(space, airlock, version, null, null);

    // Assert
    assertThat(listed).extracting(VersionEvent::note).containsExactlyElementsOf(notes);
  }

  @Test
  void givenRowsOfTwoSpaces_whenListedForAnySpace_thenBoth() {
    // Arrange
    String hr = unique("hr");
    String sales = unique("sales");
    recorded(JASMINE, Action.OPENED, hr, "contracts", "v1", null, null);
    recorded(JASMINE, Action.OPENED, sales, "leads", "v1", null, null);

    // Act
    List<VersionEvent> listed = events.list(null, null, null, null, null);

    // Assert
    assertThat(listed).extracting(VersionEvent::space).contains(hr, sales);
  }

  @Test
  void givenARowsId_whenListedBeforeIt_thenOnlyTheOlderRowsNewestFirst() {
    // Arrange
    String space = unique("hr");
    recorded(JASMINE, Action.OPENED, space, "contracts", "v1", null, "1");
    recorded(GUEST, Action.BUILT, space, "contracts", "summer", GUEST, "2");
    recorded(GUEST, Action.STOPPED, space, "contracts", "summer", GUEST, "3");
    long newest = events.list(space, null, null, null, null).getFirst().id();

    // Act
    List<VersionEvent> older = events.list(space, null, null, null, newest);

    // Assert
    assertThat(older).extracting(VersionEvent::note).containsExactly("2", "1");
  }

  @Test
  void givenMoreRowsThanAPage_whenListed_thenTheNewestFiveHundred() {
    // Arrange: 501 rows at once, as the table's owner; the notes count them
    String space = unique("hr");
    db.sql(
            "INSERT INTO version_events (actor, action, space, airlock, version, note)"
                + " SELECT ?, 'opened', ?, 'contracts', 'v1', n::text AS note"
                + " FROM generate_series(1, 501) AS n ORDER BY n")
        .params(JASMINE, space)
        .update();

    // Act
    List<VersionEvent> page = events.list(space, null, null, null, null);

    // Assert
    assertThat(page).hasSize(500);
    assertThat(page.getFirst().note()).isEqualTo("501");
    assertThat(page.getLast().note()).isEqualTo("2");
  }

  // The reset of SpacesResetIntegrationTest: the admin's DELETE /spaces.
  @Test
  void givenASpaceWithBuiltVersions_whenSpacesAreReset_thenRowsGoAndTheRecordStays() {
    // Arrange: an opened version, a draft built from it (by SQL: nothing builds one yet) and the
    // record of both steps
    String space = unique("hr");
    String airlock = unique("contracts");
    developersVersion(space, airlock);
    db.sql("UPDATE airlock_versions SET opened = true WHERE airlock_id = ?")
        .param(airlock)
        .update();
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition, built_from, built_by,"
                + " state, testers, running_since) VALUES (?, 'summer', '{}'::jsonb, 'v1', ?,"
                + " 'draft', '[\"guest@example.com\", \"eric@example.com\"]'::jsonb, now())")
        .params(airlock, GUEST)
        .update();
    recorded(JASMINE, Action.OPENED, space, airlock, "v1", null, null);
    recorded(GUEST, Action.BUILT, space, airlock, "summer", GUEST, "from v1");
    assertThat(versions.list(airlock)).hasSize(2);

    // Act
    SpacesDeletedDTO deleted = resetByTheAdmin();

    // Assert: the opened version goes with the draft that follows it, and the record keeps both,
    // with the draft's end
    assertThat(deleted.versions()).isGreaterThanOrEqualTo(2);
    assertThat(versions.list(airlock)).isEmpty();
    assertThat(db.sql("SELECT count(*) FROM spaces").query(Integer.class).single()).isZero();
    assertThat(events.list(space, null, null, null, null))
        .extracting(VersionEvent::action)
        .containsExactly(Action.WITHDRAWN, Action.BUILT, Action.OPENED);
  }

  // The reset ends every built version it deletes, and the record, which outlives them, says so:
  // one withdrawn row for each that was not withdrawn already, by the admin who reset, in the
  // reset's transaction.
  @Test
  void
      givenBuiltVersionsInEveryState_whenSpacesAreReset_thenEachNotWithdrawnIsWithdrawnByTheAdmin() {
    // Arrange: one built version in each state, by SQL, so that the record holds nothing else
    String space = unique("hr");
    String airlock = unique("contracts");
    developersVersion(space, airlock);
    List<String> states =
        List.of("draft", "awaiting_approval", "published", "stopped", "withdrawn");
    for (String state : states) {
      db.sql(
              "INSERT INTO airlock_versions (airlock_id, version, definition, built_from, built_by,"
                  + " state, running_since) VALUES (?, ?, '{}'::jsonb, 'v1', ?, ?, now())")
          .params(airlock, state.replace('_', '-'), GUEST, state)
          .update();
    }

    // Act
    resetByTheAdmin();

    // Assert
    String reset = "the spaces were reset";
    assertThat(events.list(space, null, null, null, null))
        .extracting(
            VersionEvent::version,
            VersionEvent::action,
            VersionEvent::actor,
            VersionEvent::builtBy,
            VersionEvent::note)
        .containsExactlyInAnyOrder(
            tuple("draft", Action.WITHDRAWN, ANDREW, GUEST, reset),
            tuple("awaiting-approval", Action.WITHDRAWN, ANDREW, GUEST, reset),
            tuple("published", Action.WITHDRAWN, ANDREW, GUEST, reset),
            tuple("stopped", Action.WITHDRAWN, ANDREW, GUEST, reset));
  }

  /** What the admin's {@code DELETE /v1/spaces} runs, under the admin's token. */
  private SpacesDeletedDTO resetByTheAdmin() {
    Jwt token =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .claim("sub", "andrew")
            .claim("email", ANDREW)
            .claim("preferred_username", "andrew")
            .build();
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(token, List.of()));
    try {
      return spaces.deleteAll();
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  /** A name no other test of the class uses: they share the record, and the reset takes all. */
  private static String unique(String name) {
    return name + "-" + UUID.randomUUID().toString().substring(0, 8);
  }

  /** One step's row, committed by a transaction that holds nothing else. */
  private void recorded(
      String actor,
      Action action,
      String space,
      String airlock,
      String version,
      String builtBy,
      String note) {
    transactions.executeWithoutResult(
        step -> events.record(actor, action, space, airlock, version, builtBy, note));
  }

  /** A space with one airlock and its version v1, as a developer's save leaves them. */
  private void developersVersion(String space, String airlock) {
    db.sql("INSERT INTO spaces (id, name) VALUES (?, 'HR')").param(space).update();
    db.sql("INSERT INTO airlocks (id, space_id, name) VALUES (?, ?, 'Contracts')")
        .params(airlock, space)
        .update();
    db.sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition)"
                + " VALUES (?, 'v1', '{}'::jsonb)")
        .param(airlock)
        .update();
  }
}
