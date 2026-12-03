package com.reportix.aisolate.backend.domain.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class NewKeyLimiterTest {

  private static final String AIRLOCK = "hr-acme/acme-hr";
  private static final Instant START = Instant.parse("2026-12-03T09:00:00Z");

  /** How long the test of many callers waits for one of them before it fails. */
  private static final long PATIENCE_SECONDS = 60;

  private final AtomicReference<Instant> now = new AtomicReference<>(START);

  /** A clock moved by hand. */
  private final InstantSource clock = now::get;

  private void atSecond(int second) {
    now.set(START.plusSeconds(second));
  }

  @Test
  void givenALimitOfThree_whenAFourthComesWithinTheMinute_thenRefused() {
    // Arrange
    NewKeyLimiter limiter = new NewKeyLimiter(3, clock);
    List<Boolean> admitted = new ArrayList<>();

    // Act
    for (int second : List.of(0, 1, 2, 3)) {
      atSecond(second);
      admitted.add(limiter.tryAcquire(AIRLOCK));
    }

    // Assert
    assertThat(admitted).containsExactly(true, true, true, false);
  }

  @Test
  void givenARefusedAirlock_whenSixtySecondsPassedSinceItsFirst_thenAdmittedAgain() {
    // Arrange: the airlock's three at 0, 10 and 20 seconds, and a fourth refused
    NewKeyLimiter limiter = new NewKeyLimiter(3, clock);
    for (int second : List.of(0, 10, 20)) {
      atSecond(second);
      limiter.tryAcquire(AIRLOCK);
    }
    atSecond(30);
    boolean fourth = limiter.tryAcquire(AIRLOCK);

    // Act
    atSecond(59);
    boolean beforeTheMinute = limiter.tryAcquire(AIRLOCK);
    atSecond(60);
    boolean atTheMinute = limiter.tryAcquire(AIRLOCK);
    boolean oneMore = limiter.tryAcquire(AIRLOCK);

    // Assert: only the first has left the last 60 seconds, so one is admitted and no more. A count
    // that began again at the minute would admit three, and one that kept the refused two would
    // admit none
    assertThat(fourth).isFalse();
    assertThat(beforeTheMinute).isFalse();
    assertThat(atTheMinute).isTrue();
    assertThat(oneMore).isFalse();
  }

  @Test
  void givenOneAirlockAtItsLimit_whenAnotherAsks_thenAdmitted() {
    // Arrange
    NewKeyLimiter limiter = new NewKeyLimiter(1, clock);
    limiter.tryAcquire(AIRLOCK);

    // Act
    boolean sameAirlock = limiter.tryAcquire(AIRLOCK);
    boolean anotherAirlock = limiter.tryAcquire("hr-acme/acme-payroll");

    // Assert
    assertThat(sameAirlock).isFalse();
    assertThat(anotherAirlock).isTrue();
  }

  @Test
  void givenAHundredCallersAtOnce_whenTheLimitIsSixty_thenSixtyAreAdmitted() throws Exception {
    // Arrange: a hundred callers released by one latch
    NewKeyLimiter limiter = new NewKeyLimiter(60, clock);
    CountDownLatch go = new CountDownLatch(1);
    Callable<Boolean> ask =
        () -> {
          go.await();
          return limiter.tryAcquire(AIRLOCK);
        };

    // Act: a caller that does not come back fails the test; none hangs it
    List<Boolean> admitted = new ArrayList<>();
    ExecutorService pool = Executors.newFixedThreadPool(100);
    try {
      List<Future<Boolean>> answers = new ArrayList<>();
      for (int caller = 0; caller < 100; caller++) {
        answers.add(pool.submit(ask));
      }
      go.countDown();
      for (Future<Boolean> answer : answers) {
        admitted.add(answer.get(PATIENCE_SECONDS, TimeUnit.SECONDS));
      }
    } finally {
      pool.shutdownNow();
    }

    // Assert
    assertThat(admitted).filteredOn(Boolean::booleanValue).hasSize(60);
    assertThat(admitted).hasSize(100);
  }
}
