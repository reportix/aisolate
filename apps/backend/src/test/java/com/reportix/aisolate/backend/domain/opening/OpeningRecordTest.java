package com.reportix.aisolate.backend.domain.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.audit.AuditRetention;
import com.reportix.aisolate.backend.domain.opening.OpeningEvent.Kind;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.Task;
import org.springframework.scheduling.config.TaskExecutionOutcome.Status;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The record of openings: one chain for the install that a change, a removal or a race breaks
 * visibly, written with the step it records or not at all, printed once that step committed, and
 * kept as long as the audit trail.
 */
@SpringBootTest(classes = BackendApplication.class)
// A database of its own: each test below starts the install's one chain afresh.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=aisolate_opening_record")
class OpeningRecordTest {

  private static final String AUDITOR = "auditor@example.com";
  private static final String APPROVER = "approver@example.com";

  /** The logger the backend's logback configuration prints alone, for a SIEM. */
  private static final String STDOUT = "aisolate.audit.openings";

  @Autowired OpeningRecord record;
  @Autowired AuditRetention retention;
  @Autowired AuditRepository trail;
  @Autowired AuditProperties audit;
  @Autowired JdbcClient db;
  @Autowired TransactionOperations transactions;
  @Autowired ScheduledTaskHolder scheduled;

  private final ListAppender<ILoggingEvent> printed = new ListAppender<>();
  private final Logger logger = (Logger) LoggerFactory.getLogger(STDOUT);

  @BeforeEach
  void aChainOfItsOwn() {
    // The retention runs once at the start, on the scheduler's thread: months made or dropped
    // while it runs would race its own
    Task startup =
        scheduled.getScheduledTasks().stream()
            .map(ScheduledTask::getTask)
            .filter(task -> task.toString().equals(AuditRetention.class.getName() + ".run"))
            .findFirst()
            .orElseThrow();
    await()
        .atMost(Duration.ofMinutes(1))
        .until(() ->
            Set.of(Status.SUCCESS, Status.ERROR)
                .contains(startup.getLastExecutionOutcome().status()));
    // One chain for the install: a test that breaks it would break the verify of every test
    // after it. Its owner drops whole months, as retention does, and the two it writes into
    // come back.
    db.sql("SELECT audit_opening_events_drop_before('9999-12-01')").query(Integer.class).single();
    retention.run();
    printed.list.clear();
    printed.start();
    logger.addAppender(printed);
  }

  @AfterEach
  void detach() {
    logger.detachAppender(printed);
    printed.stop();
  }

  @Test
  void givenEvents_whenAppended_thenOneChainThatVerifies() {
    // Arrange: two openings, the record's chain runs across both
    List<OpeningEvent> events =
        List.of(
            event(1, Kind.REQUESTED, AUDITOR),
            event(1, Kind.APPROVED, APPROVER),
            event(2, Kind.REQUESTED, AUDITOR));

    // Act
    events.forEach(this::appended);

    // Assert
    List<OpeningRecord.Entry> chain = record.list(null, null).reversed();
    assertThat(chain)
        .extracting(OpeningRecord.Entry::body)
        .containsExactlyElementsOf(events.stream().map(OpeningEvent::body).toList());
    assertThat(chain.getFirst().prevHash()).isEqualTo("0".repeat(64));
    for (int i = 0; i < chain.size(); i++) {
      OpeningRecord.Entry entry = chain.get(i);
      if (i > 0) assertThat(entry.prevHash()).isEqualTo(chain.get(i - 1).hash());
      assertThat(entry.hash()).isEqualTo(AuditLine.chain(entry.prevHash(), entry.body()));
    }
    OpeningRecord.Verification verification = record.verify();
    assertThat(verification)
        .isEqualTo(
            new OpeningRecord.Verification(
                "ok",
                3,
                chain.getFirst().id(),
                chain.getLast().id(),
                chain.getLast().hash(),
                null));
  }

  @Test
  void givenAppendsAtOnce_whenSixteenThreads_thenTheChainHolds() throws Exception {
    // Arrange: sixteen steps that start together, each in its own transaction
    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService threads = Executors.newFixedThreadPool(16)) {
      List<Future<?>> appends =
          IntStream.rangeClosed(1, 16)
              .<Future<?>>mapToObj(opening ->
                  threads.submit(() -> {
                    start.await();
                    appended(event(opening, Kind.REQUESTED, AUDITOR));
                    return null;
                  }))
              .toList();

      // Act
      start.countDown();
      for (Future<?> append : appends) append.get(1, TimeUnit.MINUTES);
    }

    // Assert: none chained to a head another had already taken
    assertThat(count()).isEqualTo(16);
    OpeningRecord.Verification verification = record.verify();
    assertThat(verification.status()).isEqualTo("ok");
    assertThat(verification.events()).isEqualTo(16);
  }

  @Test
  void givenABodyChanged_whenVerified_thenAlteredAtThatRow() {
    // Arrange
    List<Long> ids = threeEvents();
    behindTheTrigger(
        "UPDATE audit_opening_events SET body = replace(body, 'approver@', 'auditor@') WHERE id ="
            + " ?",
        ids.get(1));

    // Act
    OpeningRecord.Verification verification = record.verify();

    // Assert
    assertThat(verification.status()).isEqualTo("broken");
    assertThat(verification.broken().id()).isEqualTo(ids.get(1));
    assertThat(verification.broken().reason()).isEqualTo("altered");
  }

  @Test
  void givenAColumnChanged_whenVerified_thenAltered() {
    // Arrange: the body and its hash as they were, the column a reader filters on rewritten
    List<Long> ids = threeEvents();
    behindTheTrigger(
        "UPDATE audit_opening_events SET actor = 'someone@example.com' WHERE id = ?", ids.get(1));

    // Act
    OpeningRecord.Verification verification = record.verify();

    // Assert
    assertThat(verification.status()).isEqualTo("broken");
    assertThat(verification.broken().id()).isEqualTo(ids.get(1));
    assertThat(verification.broken().reason()).isEqualTo("altered");
  }

  @Test
  void givenARowTakenOut_whenVerified_thenRemovedAtTheNext() {
    // Arrange
    List<Long> ids = threeEvents();
    behindTheTrigger("DELETE FROM audit_opening_events WHERE id = ?", ids.get(1));

    // Act
    OpeningRecord.Verification verification = record.verify();

    // Assert: the next row no longer links
    assertThat(verification.status()).isEqualTo("broken");
    assertThat(verification.events()).isEqualTo(2);
    assertThat(verification.broken().id()).isEqualTo(ids.get(2));
    assertThat(verification.broken().reason()).isEqualTo("removed");
  }

  @Test
  void givenNoTransaction_whenAppended_thenRefused() {
    // Arrange
    OpeningEvent event = event(1, Kind.REQUESTED, AUDITOR);

    // Act
    Throwable thrown = catchThrowable(() -> record.append(event));

    // Assert: alone, the row would commit whatever became of its step
    assertThat(thrown).isInstanceOf(IllegalTransactionStateException.class);
    assertThat(count()).isZero();
    assertThat(printed.list).isEmpty();
  }

  @Test
  void givenARolledBackTransaction_whenAppended_thenNoRowAndNoStdoutLine() {
    // Arrange
    OpeningEvent event = event(1, Kind.REQUESTED, AUDITOR);

    // Act
    transactions.executeWithoutResult(step -> {
      record.append(event);
      step.setRollbackOnly();
    });

    // Assert: the SIEM is never told of a step that did not happen
    assertThat(count()).isZero();
    assertThat(printed.list).isEmpty();
  }

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void givenACommit_whenAppended_thenTheBodyIsOneStdoutLine(CapturedOutput output) {
    // Arrange: a reason a SIEM would split in two were it printed as written
    OpeningEvent event =
        OpeningEvent.of(
            Instant.now(),
            1,
            Kind.REQUESTED,
            AUDITOR,
            Map.of("reason", "Two lines:\n{\"event\":\"closed\"}"));

    // Act
    int beforeCommit =
        transactions.execute(step -> {
          record.append(event);
          return printed.list.size();
        });

    // Assert: nothing until the commit, then the body alone, and on stdout a line of its own that
    // the log's pattern does not wrap
    assertThat(beforeCommit).isZero();
    assertThat(printed.list)
        .extracting(ILoggingEvent::getFormattedMessage)
        .containsExactly(event.body());
    assertThat(output.getOut().lines().filter(line -> line.contains(event.body())))
        .containsExactly(event.body());
  }

  @Test
  void givenOldMonths_whenRetentionRuns_thenTheyGoAndVerifyStartsAtTheOldestKept() {
    // Arrange: events of a month beyond the retention, of the oldest month it keeps and of now;
    // the audit trail has both months too
    YearMonth month = YearMonth.now(ZoneOffset.UTC);
    YearMonth beyond = month.minusMonths(audit.retentionMonths() + 1);
    YearMonth oldestKept = month.minusMonths(audit.retentionMonths());
    for (YearMonth old : List.of(beyond, oldestKept)) {
      record.ensurePartition(start(old));
      trail.ensurePartition(start(old));
    }
    appended(event(start(beyond).plus(Duration.ofDays(3)), 1, Kind.REQUESTED, AUDITOR));
    appended(event(start(beyond).plus(Duration.ofDays(4)), 1, Kind.APPROVED, APPROVER));
    appended(event(start(oldestKept).plus(Duration.ofDays(3)), 1, Kind.CLOSED, AUDITOR));
    appended(event(2, Kind.REQUESTED, AUDITOR));
    List<OpeningRecord.Entry> kept = record.list(null, null).subList(0, 2).reversed();

    // Act
    retention.run();

    // Assert: both tables lose the same months
    assertThat(record.list(null, null).reversed()).isEqualTo(kept);
    OpeningRecord.Verification verification = record.verify();
    assertThat(verification.status()).isEqualTo("ok");
    assertThat(verification.events()).isEqualTo(2);
    assertThat(verification.firstId()).isEqualTo(kept.getFirst().id());
    assertThat(partitionExists("audit_opening_events", beyond)).isFalse();
    assertThat(partitionExists("audit_events", beyond)).isFalse();
    assertThat(partitionExists("audit_opening_events", oldestKept)).isTrue();
    assertThat(partitionExists("audit_events", oldestKept)).isTrue();
  }

  @Test
  void givenNextMonthMissing_whenRetentionRuns_thenBothTablesHaveThisMonthAndTheNext() {
    // Arrange: an event of next month would find no month to go into
    YearMonth next = YearMonth.now(ZoneOffset.UTC).plusMonths(1);
    db.sql("DROP TABLE " + partition("audit_opening_events", next)).update();
    db.sql("DROP TABLE " + partition("audit_events", next)).update();

    // Act
    retention.run();

    // Assert
    for (YearMonth month : List.of(next.minusMonths(1), next)) {
      assertThat(partitionExists("audit_opening_events", month)).isTrue();
      assertThat(partitionExists("audit_events", month)).isTrue();
    }
  }

  // Decision 14: a person's keys outlive the reset, so the record of who read with them does too.
  @Test
  void givenARecord_whenTheAuditTrailIsReset_thenTheRecordStays() {
    // Arrange
    List<Long> ids = threeEvents();

    // Act
    retention.dropAll();

    // Assert
    assertThat(record.list(null, null))
        .extracting(OpeningRecord.Entry::id)
        .containsExactly(ids.get(2), ids.get(1), ids.get(0));
    assertThat(record.verify().status()).isEqualTo("ok");
  }

  static Stream<Arguments> stepRoles() {
    // A lesser role of the test's own, neither the backend's nor the writer's: were it the
    // writer's, an append that left its role on the transaction would pass
    return Stream.of(
        arguments(named("the backend's own", null)),
        arguments(named("a lesser one the step took", "aisolate_test_lesser_step")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("stepRoles")
  void givenARoleTakenForTheStep_whenAppended_thenTheStepKeepsItsRole(String role) {
    // Arrange: roles are the server's, so the lesser one may exist already
    if (role != null) {
      db.sql(
              "DO $$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = '"
                  + role
                  + "') THEN CREATE ROLE "
                  + role
                  + " NOLOGIN; END IF; END $$")
          .update();
    }
    String backend = currentUser();

    // Act
    List<String> roles =
        transactions.execute(step -> {
          if (role != null) db.sql("SET LOCAL ROLE " + role).update();
          String before = currentUser();
          record.append(event(1, Kind.READ, AUDITOR));
          return List.of(before, currentUser());
        });

    // Assert: the step's statements after the append run as they did before it
    assertThat(roles.get(1)).isEqualTo(roles.get(0)).isEqualTo(role == null ? backend : role);
    assertThat(currentUser()).isEqualTo(backend);
    assertThat(count()).isEqualTo(1);
  }

  @Test
  void givenEventsOfTwoOpenings_whenListedForOne_thenItsEventsNewestFirst() {
    // Arrange
    List<Long> ids = threeEvents();

    // Act
    List<OpeningRecord.Entry> listed = record.list(1L, null);

    // Assert: the third event is the second opening's
    assertThat(listed).extracting(OpeningRecord.Entry::id).containsExactly(ids.get(1), ids.get(0));
  }

  @Test
  void givenAnEventsId_whenListedBeforeIt_thenOnlyTheOlderNewestFirst() {
    // Arrange
    List<Long> ids = threeEvents();

    // Act
    List<OpeningRecord.Entry> listed = record.list(null, ids.get(2));

    // Assert
    assertThat(listed).extracting(OpeningRecord.Entry::id).containsExactly(ids.get(1), ids.get(0));
  }

  @Test
  void givenMoreEventsThanAPage_whenListed_thenTheNewestPage() {
    // Arrange: more rows than a page at once, as the table's owner: a list reads no chain
    db.sql(
            "INSERT INTO audit_opening_events (at, opening_id, event, body, prev_hash, hash)"
                + " SELECT now(), n, 'read', '{}', '', '' FROM generate_series(1, ?) AS n ORDER BY"
                + " n")
        .param(OpeningRecord.PAGE + 1)
        .update();

    // Act
    List<OpeningRecord.Entry> page = record.list(null, null);

    // Assert: the newest first, and the oldest left for the next page
    long newest = db.sql("SELECT max(id) FROM audit_opening_events").query(Long.class).single();
    assertThat(page).hasSize(OpeningRecord.PAGE);
    assertThat(page.getFirst().id()).isEqualTo(newest);
    assertThat(record.list(null, page.getLast().id())).hasSize(1);
  }

  /**
   * Requested and approved for the first opening, requested for the second, each committed; their
   * ids, oldest first.
   */
  private List<Long> threeEvents() {
    appended(event(1, Kind.REQUESTED, AUDITOR));
    appended(event(1, Kind.APPROVED, APPROVER));
    appended(event(2, Kind.REQUESTED, AUDITOR));
    return record.list(null, null).reversed().stream().map(OpeningRecord.Entry::id).toList();
  }

  /** The owner may switch the trigger off; the chain is what still tells. */
  private void behindTheTrigger(String sql, long id) {
    transactions.executeWithoutResult(status -> {
      db.sql("ALTER TABLE audit_opening_events DISABLE TRIGGER audit_opening_events_append_only")
          .update();
      db.sql(sql).param(id).update();
      db.sql("ALTER TABLE audit_opening_events ENABLE TRIGGER audit_opening_events_append_only")
          .update();
    });
  }

  /** One step's event, committed by a transaction that holds nothing else. */
  private void appended(OpeningEvent event) {
    transactions.executeWithoutResult(step -> record.append(event));
  }

  private static OpeningEvent event(long opening, Kind kind, String actor) {
    return event(Instant.now(), opening, kind, actor);
  }

  private static OpeningEvent event(Instant at, long opening, Kind kind, String actor) {
    return OpeningEvent.of(at, opening, kind, actor, Map.of("note", "Within the period."));
  }

  private int count() {
    return db.sql("SELECT count(*)::int FROM audit_opening_events").query(Integer.class).single();
  }

  private String currentUser() {
    return db.sql("SELECT current_user").query(String.class).single();
  }

  private boolean partitionExists(String table, YearMonth month) {
    return db.sql("SELECT to_regclass(?) IS NOT NULL")
        .param(partition(table, month))
        .query(Boolean.class)
        .single();
  }

  private static String partition(String table, YearMonth month) {
    return table + "_" + month.format(DateTimeFormatter.ofPattern("yyyy_MM"));
  }

  private static Instant start(YearMonth month) {
    return month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
  }
}
