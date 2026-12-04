package com.reportix.aisolate.backend.domain.opening;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Records the lapses and the expiries (decision 8): a request undecided {@code
 * aisolate.audit.openings.lapse-days} after it was made, an approved opening from its {@code
 * expires_at} on ({@link OpeningService#settleDue}). At the start, then every minute ({@code
 * aisolate.audit.openings.interval}).
 *
 * <p>The record waits for it, nothing else does: every answer tells an opening's state as of now,
 * and a read is refused from {@code expires_at} on whether the {@code expired} event is written yet
 * or not.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OpeningExpiry {

  private final OpeningService openings;

  /** The schedule's run: one that fails is logged, and the next one tries again. */
  @Scheduled(initialDelay = 0, fixedDelayString = "${aisolate.audit.openings.interval:PT1M}")
  public void run() {
    try {
      int ended = openings.settleDue();
      if (ended > 0) {
        log.info("openings: {} lapsed or expired, each recorded", ended);
      }
    } catch (RuntimeException failed) {
      log.warn("openings: no lapse or expiry recorded this time, the next run tries again", failed);
    }
  }
}
