package com.reportix.aisolate.backend.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The backend's clock for a test that needs days or hours to pass: in UTC, it starts at the
 * system's now, so the months the record's partitions hold exist, and runs on with it, so the
 * instants of two steps still rise as they do in an install. {@link #advance} moves it forward,
 * never back: the record's ids and instants rise together.
 *
 * <p>The record's partitions hold the month the backend started in and the next (the retention
 * makes them at the start), so a test class may move its clock less than 28 days in all, whatever
 * day it starts on. {@link #advance} refuses to go past them: an event there would find no
 * partition, and the test would fail far from its cause.
 */
public final class MovableClock extends Clock {

  private final AtomicReference<Duration> ahead = new AtomicReference<>(Duration.ZERO);

  /** The first instant no partition holds: the start of the month after next. */
  private final Instant partitionsEnd =
      YearMonth.now(ZoneOffset.UTC).plusMonths(2).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();

  /**
   * @throws IllegalArgumentException a negative duration: the clock never goes back
   * @throws IllegalStateException an advance past the months the record's partitions hold; the
   *     clock stays where it was
   */
  public void advance(Duration by) {
    if (by.isNegative()) {
      throw new IllegalArgumentException("a clock that goes back breaks the record's order");
    }
    ahead.updateAndGet(current -> {
      Duration next = current.plus(by);
      if (!Instant.now().plus(next).isBefore(partitionsEnd)) {
        throw new IllegalStateException(
            "moved "
                + next
                + " ahead, the clock would pass "
                + partitionsEnd
                + ", where the record's partitions end: move it less in this class");
      }
      return next;
    });
  }

  @Override
  public Instant instant() {
    return Instant.now().plus(ahead.get());
  }

  @Override
  public ZoneId getZone() {
    return ZoneOffset.UTC;
  }

  /**
   * @throws UnsupportedOperationException any zone but UTC: the backend reads its clock in UTC
   */
  @Override
  public Clock withZone(ZoneId zone) {
    if (ZoneOffset.UTC.equals(zone)) {
      return this;
    }
    throw new UnsupportedOperationException("UTC only");
  }
}
