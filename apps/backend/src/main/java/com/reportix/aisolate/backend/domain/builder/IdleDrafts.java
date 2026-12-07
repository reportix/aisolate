package com.reportix.aisolate.backend.domain.builder;

import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import com.reportix.aisolate.backend.domain.lending.LendingRecord;
import com.reportix.aisolate.backend.infrastructure.builder.BuilderProperties;
import com.reportix.aisolate.backend.infrastructure.cluster.ClusterSyncService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Drafts nobody uses are stopped (§7.3): a draft that neither started running, answered an exchange
 * nor had its tools called through its door in the last {@code platform.builder.idleDays} days
 * ({@link AirlockVersionRepository#stopIdle}). Its builder starts it again from the Build page; a
 * request awaiting approval waits for its reviewer and is not stopped (R8). At the start, then
 * every hour ({@code aisolate.builder.idle-interval}).
 *
 * <p>The backend takes the step itself, so the record names {@code aisolate} as who took it and
 * says for how long the draft was idle. A stopped version runs nothing and has no document: the
 * sync of its space after the stop takes its pods away.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class IdleDrafts {

  /** Who the record names for a step the backend takes itself. */
  static final String ACTOR = "aisolate";

  private final AirlockVersionRepository versions;
  private final VersionEvents events;
  private final LendingRecord record;
  private final ClusterSyncService clusterSync;
  private final BuilderProperties properties;
  private final TransactionOperations transactions;
  private final Clock clock;

  /** The schedule's run: one that fails is logged, and the next one tries again. */
  @Scheduled(initialDelay = 0, fixedDelayString = "${aisolate.builder.idle-interval:PT1H}")
  public void run() {
    try {
      stopIdle();
    } catch (RuntimeException failed) {
      log.warn("idle drafts: none stopped this time, the next run tries again", failed);
    }
  }

  /**
   * Stops the idle drafts, each with its {@code stopped} event in the same transaction, then syncs
   * once each space that lost one. A sync that fails is logged by the sync, and the scheduled
   * resync heals it: the drafts are stopped all the same.
   *
   * @return the versions stopped, as stored now
   */
  public List<Row> stopIdle() {
    String note = "idle for " + properties.idleDays() + " days";
    // In Java, where every idleDays the properties take is a time: in the database the largest
    // reach back past the earliest timestamp it holds, and the stop would fail every hour.
    Instant cutoff = clock.instant().minus(Duration.ofDays(properties.idleDays()));
    List<Row> stopped =
        transactions.execute(status -> {
          List<Row> idle = versions.stopIdle(cutoff);
          // A stopped draft borrows no more. Nothing stopped is nothing for the record to compare,
          // and this runs at every start and every hour.
          if (!idle.isEmpty()) {
            record.changed();
          }
          for (Row row : idle) {
            events.record(
                ACTOR,
                Action.STOPPED,
                row.spaceId(),
                row.airlockId(),
                row.version(),
                row.built().by(),
                note);
          }
          return idle;
        });
    if (!stopped.isEmpty()) {
      log.info(
          "idle drafts: stopped {}, {}",
          stopped.stream().map(row -> row.spaceId() + "/" + row.label()).toList(),
          note);
    }
    // After the commit: a sync reads what is committed.
    stopped.stream().map(Row::spaceId).distinct().forEach(clusterSync::syncAfterWrite);
    return stopped;
  }
}
