package com.reportix.aisolate.backend.domain.audit;

import com.reportix.aisolate.backend.domain.opening.OpeningRecord;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The months of the audit trail and of the record of openings: this one and the next exist before a
 * line or an event needs them, and those older than {@code aisolate.audit.retention-months} are
 * dropped whole, from both at one cutoff, so the record of who read the lines is kept as long as
 * the lines. At the start, then every six hours. Runs as the owner: the writer may neither create
 * nor drop a partition.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AuditRetention {

  private final AuditRepository repository;
  private final OpeningRecord openings;
  private final AuditProperties properties;
  private final TransactionOperations transactions;

  @Scheduled(initialDelay = 0, fixedDelayString = "${aisolate.audit.retention-interval:PT6H}")
  public void run() {
    YearMonth month = YearMonth.now(ZoneOffset.UTC);
    repository.ensurePartition(start(month));
    repository.ensurePartition(start(month.plusMonths(1)));
    openings.ensurePartition(start(month));
    openings.ensurePartition(start(month.plusMonths(1)));
    Instant keepFrom = start(month.minusMonths(properties.retentionMonths()));
    int dropped = repository.dropBefore(keepFrom);
    if (dropped > 0) {
      log.info(
          "audit trail: dropped {} months older than {} months",
          dropped,
          properties.retentionMonths());
    }
    int droppedFromRecord = openings.dropBefore(keepFrom);
    if (droppedFromRecord > 0) {
      log.info(
          "record of openings: dropped {} months older than {} months",
          droppedFromRecord,
          properties.retentionMonths());
    }
  }

  /**
   * The install's clean slate ({@code DELETE /v1/spaces}): every month dropped, this one and the
   * next back, in one transaction, so no line finds its partition gone. The record of openings
   * stays: the person keys it was read with outlive the reset, and so does the record.
   *
   * @return how many lines went
   */
  public int dropAll() {
    return transactions.execute(status -> {
      int lines = repository.countAll();
      YearMonth month = YearMonth.now(ZoneOffset.UTC);
      repository.dropBefore(start(month.plusMonths(2)));
      repository.ensurePartition(start(month));
      repository.ensurePartition(start(month.plusMonths(1)));
      log.info("audit trail: the reset dropped {} lines", lines);
      return lines;
    });
  }

  private static Instant start(YearMonth month) {
    return month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
  }
}
