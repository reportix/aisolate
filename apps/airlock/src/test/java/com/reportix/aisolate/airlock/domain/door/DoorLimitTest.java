package com.reportix.aisolate.airlock.domain.door;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The calls a person may make through one pod's door: the pod's share of the install's figure, over
 * the 60 seconds before each call, by the token's {@code sub}.
 */
class DoorLimitTest {

  private static final Instant START = Instant.parse("2026-12-04T10:00:00Z");

  private final AtomicReference<Instant> now = new AtomicReference<>(START);
  private final InstantSource clock = now::get;

  @ParameterizedTest(name = "a third call {0} ms after the first: {1}")
  @CsvSource({"59999, false", "60000, true", "60001, true"})
  void givenALimitOfTwoFilledAt0And59Seconds_whenAThirdCallComes_thenItPassesOnceTheFirstLeft(
      long millis, boolean passes) {
    // Arrange: the window slides with each call; a calendar minute would have let 60.000 and
    // 59.999 alike through, or neither
    DoorLimit limit = new DoorLimit(2, 1, clock);
    boolean first = limit.tryAcquire("u-eric");
    now.set(START.plusSeconds(59));
    boolean second = limit.tryAcquire("u-eric");
    now.set(START.plusMillis(millis));

    // Act
    boolean third = limit.tryAcquire("u-eric");

    // Assert
    assertThat(List.of(first, second)).containsExactly(true, true);
    assertThat(third).isEqualTo(passes);
  }

  @Test
  void givenThirtyCallsAMinuteOverThreePods_whenAPersonCallsElevenTimes_thenTenPass() {
    // Arrange: the pods of a version together never pass the install's figure
    DoorLimit limit = new DoorLimit(30, 3, clock);

    // Act
    List<Boolean> calls = new ArrayList<>();
    for (int call = 0; call < 11; call++) {
      calls.add(limit.tryAcquire("u-eric"));
    }

    // Assert
    assertThat(calls.subList(0, 10)).containsOnly(true);
    assertThat(calls.get(10)).isFalse();
  }

  @Test
  void givenMorePodsThanCalls_whenAPersonCallsTwice_thenOnePasses() {
    // Arrange: a pod's share is never below one, or a person could call nowhere
    DoorLimit limit = new DoorLimit(2, 3, clock);

    // Act
    boolean first = limit.tryAcquire("u-eric");
    boolean second = limit.tryAcquire("u-eric");

    // Assert
    assertThat(first).isTrue();
    assertThat(second).isFalse();
  }

  @Test
  void givenThreePods_whenTheLimitIsNamed_thenItIsTheInstallsFigureNotThePodsShare() {
    // Arrange
    DoorLimit limit = new DoorLimit(30, 3, clock);

    // Act
    int named = limit.callsPerMinute();

    // Assert: what the caller is told is the figure its install set
    assertThat(named).isEqualTo(30);
  }

  @Test
  void givenOnePersonAtTheLimit_whenAnotherCalls_thenTheOtherPasses() {
    // Arrange
    DoorLimit limit = new DoorLimit(1, 1, clock);
    limit.tryAcquire("u-eric");

    // Act
    boolean nora = limit.tryAcquire("u-nora");
    boolean eric = limit.tryAcquire("u-eric");

    // Assert: each person has a window of their own
    assertThat(nora).isTrue();
    assertThat(eric).isFalse();
  }

  @Test
  void givenARefusedCall_whenTheFirstCallLeavesTheWindow_thenTheRefusedOneDidNotCount() {
    // Arrange: a refused call would otherwise keep a client that retries refused for good
    DoorLimit limit = new DoorLimit(1, 1, clock);
    limit.tryAcquire("u-eric");
    now.set(START.plusSeconds(30));
    boolean refused = limit.tryAcquire("u-eric");
    now.set(START.plusMillis(60_001));

    // Act
    boolean afterTheFirst = limit.tryAcquire("u-eric");

    // Assert
    assertThat(refused).isFalse();
    assertThat(afterTheFirst).isTrue();
  }

  @Test
  void givenPeopleWhoCalledOverAMinuteAgo_whenSomeoneCalls_thenOnlyTheLastMinutesAreRemembered() {
    // Arrange: eric at 0 s and nora at 30 s; leo calls at 70 s, when eric's window is empty
    DoorLimit limit = new DoorLimit(30, 1, clock);
    limit.tryAcquire("u-eric");
    now.set(START.plusSeconds(30));
    limit.tryAcquire("u-nora");
    now.set(START.plusSeconds(70));

    // Act
    limit.tryAcquire("u-leo");

    // Assert: eric, who called over a minute ago, is no longer held
    assertThat(limit.remembered()).isEqualTo(2);
  }

  @ParameterizedTest(name = "{0} calls a minute over {1} pods")
  @CsvSource({"0, 1", "-1, 1", "30, 0", "30, -2"})
  void givenNoCallOrNoPod_whenTheLimitIsMade_thenRefused(int callsPerMinute, int pods) {
    // Arrange, Act, Assert: a figure the chart could not have rendered stops the pod's start
    assertThatThrownBy(() -> new DoorLimit(callsPerMinute, pods, clock))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void givenManyCallsAtOnce_whenOnePersonMakesThem_thenExactlyThePodsShareIsAdmitted()
      throws InterruptedException {
    // Arrange: 64 calls at the same instant, a share of 10
    DoorLimit limit = new DoorLimit(30, 3, clock);
    CountDownLatch start = new CountDownLatch(1);
    AtomicInteger admitted = new AtomicInteger();
    List<Thread> threads = new ArrayList<>();
    for (int call = 0; call < 64; call++) {
      threads.add(
          Thread.ofVirtual()
              .start(() -> {
                await(start);
                if (limit.tryAcquire("u-eric")) {
                  admitted.incrementAndGet();
                }
              }));
    }

    // Act
    start.countDown();
    for (Thread thread : threads) {
      thread.join(TimeUnit.SECONDS.toMillis(30));
    }

    // Assert
    assertThat(admitted.get()).isEqualTo(10);
  }

  @Test
  void givenThePodsClock_whenRead_thenItIsElapsedTimeNotTheWallClock() {
    // Arrange: the pod's windows are spans of elapsed time, as Python's time.monotonic gives them,
    // so a step of the wall clock (NTP setting it back or forth) moves no window
    InstantSource monotonic = DoorLimit.monotonic();

    // Act
    Instant first = monotonic.instant();
    Instant second = monotonic.instant();

    // Assert: it counts from its own making, never from the wall clock's reading, and never back
    assertThat(first).isBefore(Instant.EPOCH.plus(Duration.ofDays(1)));
    assertThat(second).isAfterOrEqualTo(first);
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
