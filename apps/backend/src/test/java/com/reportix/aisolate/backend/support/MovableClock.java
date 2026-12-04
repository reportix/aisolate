package com.reportix.aisolate.backend.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The backend's clock for a test that needs days or hours to pass: in UTC, it starts at the
 * system's now, so the months the record's partitions hold exist, and runs on with it, so the
 * instants of two steps still rise as they do in an install. {@link #advance} moves it forward,
 * never back: the record's ids and instants rise together.
 */
public final class MovableClock extends Clock {

  private final AtomicReference<Duration> ahead = new AtomicReference<>(Duration.ZERO);

  /**
   * @throws IllegalArgumentException a negative duration: the clock never goes back
   */
  public void advance(Duration by) {
    if (by.isNegative()) {
      throw new IllegalArgumentException("a clock that goes back breaks the record's order");
    }
    ahead.accumulateAndGet(by, Duration::plus);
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
