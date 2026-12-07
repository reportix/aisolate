package com.reportix.aisolate.backend.domain.builder;

import static com.reportix.aisolate.backend.support.BuildLab.GUEST;
import static com.reportix.aisolate.backend.support.BuildLab.PAYSLIPS_GONE;
import static com.reportix.aisolate.backend.support.BuildLab.SPACE_ID;
import static com.reportix.aisolate.backend.support.BuildLab.exchange;
import static com.reportix.aisolate.backend.support.BuildLab.form;
import static com.reportix.aisolate.backend.support.BuildLab.refusal;
import static com.reportix.aisolate.backend.support.BuildLab.toolCall;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built.State;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.domain.lending.LendingRecord;
import com.reportix.aisolate.backend.infrastructure.builder.BuilderProperties;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterSyncService;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.BuildLab;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.backend.support.SealedLines;
import io.fabric8.kubernetes.api.model.GenericKubernetesResource;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Drafts nobody asks are stopped (§7.3): a draft is idle when it started running, and was last
 * asked, more than {@code platform.builder.idleDays} days ago (7 here), and only a draft is judged
 * (R8). Each test writes its versions with the times it needs and hands the audit lines over as a
 * pod would, then runs what the schedule runs. jasmine develops build-lab; guest builds in it.
 */
// The mock extension first: it hands out the client the backend applies with.
@EnableKubernetesMockClient(crud = true)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class)
// A database of its own: the model the lab defines for all of AIsolate would reach every other
// class's airlocks.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
// The schedule's runs and the resync are pushed out of reach: the tests run the stop themselves.
@TestPropertySource(
    properties = {
      "aisolate.cluster.namespace=aisolate",
      "aisolate.cluster.resync=PT24H",
      "aisolate.builder.idle-interval=PT24H",
      "aisolate.test.database=aisolate_idle_drafts"
    })
@Import(IdleDraftsIntegrationTest.MockCluster.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IdleDraftsIntegrationTest {

  static KubernetesClient client; // injected by the mock server extension

  @TestConfiguration
  static class MockCluster {
    // With one instance for the whole class Spring builds the backend before the extension hands
    // the client out: the bean is made when the first write asks for it.
    @Bean
    @Primary
    @Lazy
    KubernetesClient kubernetesClient() {
      return client;
    }
  }

  private static final ResourceDefinitionContext AIRLOCK_VERSIONS =
      new ResourceDefinitionContext.Builder()
          .withGroup("aisolate.dev")
          .withVersion("v1")
          .withKind("AirlockVersion")
          .withPlural("airlockversions")
          .withNamespaced(true)
          .build();

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired IdleDrafts idleDrafts;
  @Autowired VersionEvents events;
  @Autowired LendingRecord record;
  @Autowired AirlockVersionRepository versions;
  @Autowired JdbcClient db;
  @Autowired TransactionOperations transactions;
  @Autowired ClusterSyncService clusterSync;
  @Autowired Clock clock;

  private final BuildLab lab = new BuildLab(() -> port, () -> db, true);

  @BeforeAll
  void createTheSpace() {
    lab.createTheSpace();
  }

  @AfterEach
  void stopWhatRunsInTheSharedSpace() {
    lab.stopWhatRunsInTheSharedSpace();
  }

  @Test
  void
      givenADraftRunningEightDaysWithoutAnExchange_whenIdleDraftsAreStopped_thenStoppedWithASystemEvent() {
    // Arrange: guest's draft, running since eight days ago and asked nothing since
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(8));

    // Act
    List<Row> stopped = idleDrafts.stopIdle();

    // Assert: stopped by the backend, which the record names as aisolate, saying for how long; its
    // testers are kept for a restart, as its builder's stop keeps them
    assertThat(stopped)
        .extracting(Row::label, row -> row.built().state())
        .containsExactly(tuple(airlock + "/summer", State.STOPPED));
    Built stored = versions.find(airlock, "summer").orElseThrow().built();
    assertThat(stored.state()).isEqualTo(State.STOPPED);
    assertThat(stored.testers()).containsExactly(GUEST);
    assertThat(events(airlock, "summer"))
        .singleElement()
        .usingRecursiveComparison()
        .ignoringFields("id", "at")
        .isEqualTo(
            new VersionEvent(
                0,
                null,
                "aisolate",
                Action.STOPPED,
                SPACE_ID,
                airlock,
                "summer",
                GUEST,
                "idle for 7 days"));
  }

  @Test
  void givenADraftRunningEightDaysWithAnExchangeYesterday_whenIdleDraftsAreStopped_thenItRuns() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(8));
    ingested(exchange(airlock, "summer", daysAgo(1), "answered", "PASS"));

    // Act
    List<Row> stopped = idleDrafts.stopIdle();

    // Assert
    assertThat(stopped).isEmpty();
    assertThat(stateOf(airlock, "summer")).isEqualTo(State.DRAFT);
    assertThat(events(airlock, "summer")).isEmpty();
  }

  // A call through the draft's door is someone using it, as a question is: the agent that calls a
  // draft's tools asks it nothing, and its draft must not stop under it.
  @Test
  void
      givenADraftRunningEightDaysCalledThroughItsDoorYesterday_whenIdleDraftsAreStopped_thenItRuns() {
    // Arrange: no exchange in eight days, one tool call yesterday
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(8));
    ingested(toolCall(airlock, "summer", daysAgo(1)));

    // Act
    List<Row> stopped = idleDrafts.stopIdle();

    // Assert
    assertThat(stopped).isEmpty();
    assertThat(stateOf(airlock, "summer")).isEqualTo(State.DRAFT);
    assertThat(events(airlock, "summer")).isEmpty();
  }

  @Test
  void givenADraftRestartedYesterdayWhoseLastExchangeIsOld_whenIdleDraftsAreStopped_thenItRuns() {
    // Arrange: asked ten days ago, and running again since yesterday
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(1));
    ingested(exchange(airlock, "summer", daysAgo(10), "answered", "PASS"));

    // Act
    List<Row> stopped = idleDrafts.stopIdle();

    // Assert
    assertThat(stopped).isEmpty();
    assertThat(stateOf(airlock, "summer")).isEqualTo(State.DRAFT);
    assertThat(events(airlock, "summer")).isEmpty();
  }

  // What keeps a draft is an exchange that happened inside the window (its ts), not one the trail
  // received inside it: the search is bounded by when lines were received, and judged by when
  // they happened.
  @Test
  void givenAnExchangeReceivedNowThatHappenedInsideTheWindow_whenIdleDraftsAreStopped_thenItRuns() {
    // Arrange: running eight days, asked six days ago, the line handed over only now
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(8));
    ingested(exchange(airlock, "summer", daysAgo(6), "answered", "PASS"));

    // Act
    List<Row> stopped = idleDrafts.stopIdle();

    // Assert
    assertThat(stopped).isEmpty();
    assertThat(stateOf(airlock, "summer")).isEqualTo(State.DRAFT);
  }

  @Test
  void
      givenAnExchangeReceivedNowThatHappenedBeforeTheWindow_whenIdleDraftsAreStopped_thenStopped() {
    // Arrange: running eight days, asked eight days ago, the line handed over only now
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(8));
    ingested(exchange(airlock, "summer", daysAgo(8), "answered", "PASS"));

    // Act
    List<Row> stopped = idleDrafts.stopIdle();

    // Assert
    assertThat(stopped).extracting(Row::label).containsExactly(airlock + "/summer");
    assertThat(stateOf(airlock, "summer")).isEqualTo(State.STOPPED);
  }

  // The trail is partitioned by when it received a line: the months before the window are never
  // read, so a line received more than a day before it is not, whatever its pod's clock wrote.
  @Test
  void
      givenAnExchangeReceivedBeforeTheWindowThoughDatedInsideIt_whenIdleDraftsAreStopped_thenStopped() {
    // Arrange: a line received ten days ago, its pod's clock nine days ahead
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(8));
    receivedAt(daysAgo(10), daysAgo(1), airlock, "summer");

    // Act
    List<Row> stopped = idleDrafts.stopIdle();

    // Assert
    assertThat(stopped).extracting(Row::label).containsExactly(airlock + "/summer");
    assertThat(stateOf(airlock, "summer")).isEqualTo(State.STOPPED);
  }

  // An admin who wants no draft ever stopped writes the largest value the chart takes: its window
  // reaches back before any line or draft could exist.
  @Test
  void givenIdleDaysOfTheLargestValue_whenIdleDraftsAreStopped_thenNothingStoppedAndNothingFails() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(8));
    IdleDrafts never =
        new IdleDrafts(
            versions,
            events,
            record,
            clusterSync,
            new BuilderProperties(3, 20, Integer.MAX_VALUE, 8000),
            transactions,
            clock);

    // Act
    List<Row> stopped = never.stopIdle();

    // Assert
    assertThat(stopped).isEmpty();
    assertThat(stateOf(airlock, "summer")).isEqualTo(State.DRAFT);
    assertThat(events(airlock, "summer")).isEmpty();
  }

  // R8: a request waits for its reviewer, whose delay must not cost its builder the request; a
  // published version is everyone's the airlock admits.
  @ParameterizedTest
  @ValueSource(strings = {"awaiting_approval", "published"})
  void givenAnIdleVersionThatIsNoDraft_whenIdleDraftsAreStopped_thenUntouched(String state) {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, state);
    runningSince(airlock, "summer", daysAgo(8));

    // Act
    List<Row> stopped = idleDrafts.stopIdle();

    // Assert
    assertThat(stopped).isEmpty();
    assertThat(stateOf(airlock, "summer").stored()).isEqualTo(state);
    assertThat(events(airlock, "summer")).isEmpty();
  }

  @Test
  void givenARefusedRequestOnlyAsARefusalLine_whenIdleIsJudged_thenARefusalIsNoExchange() {
    // Arrange: none of its testers asked it in eight days; leo, on no tester list, was refused
    // yesterday
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(8));
    ingested(refusal(airlock, "summer", daysAgo(1)));

    // Act
    List<Row> stopped = idleDrafts.stopIdle();

    // Assert
    assertThat(stopped).extracting(Row::label).containsExactly(airlock + "/summer");
    assertThat(stateOf(airlock, "summer")).isEqualTo(State.STOPPED);
  }

  // A draft is judged by its own exchanges: the airlock's other versions answer for themselves.
  @Test
  void
      givenADraftWhoseAirlockWasAskedYesterdayThroughAnotherVersion_whenIdleDraftsAreStopped_thenStopped() {
    // Arrange: v1, the version the draft follows, answered yesterday
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(8));
    ingested(exchange(airlock, "v1", daysAgo(1), "answered", "PASS"));

    // Act
    List<Row> stopped = idleDrafts.stopIdle();

    // Assert
    assertThat(stopped).extracting(Row::label).containsExactly(airlock + "/summer");
    assertThat(stateOf(airlock, "summer")).isEqualTo(State.STOPPED);
  }

  // An Invalid draft runs nothing, and still counts against its builder's drafts: idle all the
  // same, it is stopped as any draft is, and keeps why it is Invalid.
  @Test
  void givenAnInvalidDraftRunningEightDaysWithoutAnExchange_whenIdleDraftsAreStopped_thenStopped() {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    lab.setInvalid(airlock, "summer", PAYSLIPS_GONE);
    runningSince(airlock, "summer", daysAgo(8));

    // Act
    List<Row> stopped = idleDrafts.stopIdle();

    // Assert
    assertThat(stopped).extracting(Row::label).containsExactly(airlock + "/summer");
    Built stored = versions.find(airlock, "summer").orElseThrow().built();
    assertThat(stored.state()).isEqualTo(State.STOPPED);
    assertThat(stored.invalidReason()).isEqualTo(PAYSLIPS_GONE);
  }

  // What runs nothing leaves the cluster: the space's sync after the stop takes its pods away.
  @Test
  void givenAnIdleDraftInTheCluster_whenIdleDraftsAreStopped_thenItLeavesTheCluster() {
    // Arrange: guest's draft, built through its route, so the cluster runs it
    String airlock = lab.openedAirlock();
    lab.built(lab.guest, form(airlock, "summer"));
    boolean ranBefore = inCluster(airlock, "summer") != null;
    runningSince(airlock, "summer", daysAgo(8));

    // Act
    idleDrafts.stopIdle();

    // Assert: the version it follows stays
    assertThat(ranBefore).isTrue();
    assertThat(inCluster(airlock, "summer")).isNull();
    assertThat(inCluster(airlock, "v1")).isNotNull();
  }

  // Two backends judge at once: each locks what it stops, so the second judges the draft as the
  // first left it, stopped, and neither stops it twice.
  @Test
  void givenTwoRunsAtOnce_whenIdleDraftsAreStopped_thenTheDraftIsStoppedOnceAndRecordedOnce()
      throws Exception {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(8));
    List<Future<List<Row>>> runs = new ArrayList<>();
    try (ExecutorService backends = Executors.newFixedThreadPool(2)) {

      // Act: the draft's row is held here, so both runs wait for it before they stop anything
      transactions.executeWithoutResult(held -> {
        versions.lock(airlock, "summer");
        runs.add(backends.submit(idleDrafts::stopIdle));
        runs.add(backends.submit(idleDrafts::stopIdle));
        lab.awaitWaitingForARow(2);
      });
      List<Row> stopped = new ArrayList<>(runs.get(0).get());
      stopped.addAll(runs.get(1).get());

      // Assert
      assertThat(stopped).extracting(Row::label).containsExactly(airlock + "/summer");
      assertThat(events(airlock, "summer"))
          .extracting(VersionEvent::actor, VersionEvent::action)
          .containsExactly(tuple("aisolate", Action.STOPPED));
    }
  }

  // A step under way holds the draft's row: the stop waits for it and judges the row as the step
  // left it.
  @Test
  void
      givenItsBuilderStoppingAnIdleDraft_whenIdleDraftsAreStoppedMeanwhile_thenOnlyTheBuildersStop()
          throws Exception {
    // Arrange
    String airlock = lab.openedAirlock();
    lab.builtRow(airlock, "summer", "v1", GUEST, "draft");
    runningSince(airlock, "summer", daysAgo(8));
    try (ExecutorService backend = Executors.newSingleThreadExecutor()) {

      // Act: guest's stop has locked and written the row when the run comes, and commits once the
      // run waits for it
      Future<List<Row>> run =
          transactions.execute(step -> {
            versions.lock(airlock, "summer");
            versions.setState(airlock, "summer", State.STOPPED);
            events.record(GUEST, Action.STOPPED, SPACE_ID, airlock, "summer", GUEST, null);
            Future<List<Row>> waiting = backend.submit(idleDrafts::stopIdle);
            lab.awaitWaitingForARow(1);
            return waiting;
          });

      // Assert
      assertThat(run.get()).isEmpty();
      assertThat(events(airlock, "summer"))
          .extracting(VersionEvent::actor, VersionEvent::action)
          .containsExactly(tuple(GUEST, Action.STOPPED));
    }
  }

  private void runningSince(String airlock, String version, Instant since) {
    assertThat(
            db.sql(
                    "UPDATE airlock_versions SET running_since = ? WHERE airlock_id = ? AND"
                        + " version = ?")
                .params(Timestamp.from(since), airlock, version)
                .update())
        .isEqualTo(1);
  }

  /**
   * An exchange line of the version as the trail would hold one received at {@code received}, in
   * that month's partition, which the trail makes the first time it receives a line in that month,
   * and sealed, as the ingest requires. Written here because the ingest takes every line now.
   */
  private void receivedAt(Instant received, Instant ts, String airlock, String version) {
    db.sql("SELECT audit_events_partition(CAST(? AS date))")
        .param(received.atZone(ZoneOffset.UTC).toLocalDate())
        .query()
        .listOfRows();
    db.sql(
            "INSERT INTO audit_events (received_at, ts, space, airlock, version, event, outcome,"
                + " key_id, text_mode, body, digest, prev_hash, hash) VALUES (?, ?, ?, ?, ?,"
                + " 'exchange', 'answered', ?, 'sealed', '{}', ?, '', '')")
        .params(
            Timestamp.from(received),
            Timestamp.from(ts),
            SPACE_ID,
            airlock,
            version,
            SealedLines.keyId(),
            UUID.randomUUID().toString())
        .update();
  }

  private static Instant daysAgo(int days) {
    return Instant.now().minus(days, ChronoUnit.DAYS);
  }

  private void ingested(String line) {
    BuildLab.ingested(auditIngestConnector.getLocalPort(), line);
  }

  private State stateOf(String airlock, String version) {
    return versions.find(airlock, version).orElseThrow().built().state();
  }

  /** The record of a version of the airlock in build-lab, newest first. */
  private List<VersionEvent> events(String airlock, String version) {
    return events.list(SPACE_ID, airlock, version, null, null);
  }

  private static GenericKubernetesResource inCluster(String airlock, String version) {
    return client
        .genericKubernetesResources(AIRLOCK_VERSIONS)
        .inNamespace("aisolate")
        .withName(airlock + "-" + version)
        .get();
  }
}
