package com.reportix.aisolate.backend.domain.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.TaskScheduler;

/**
 * A person's key in memory, per opening: gone {@link OpenedKeys#KEPT} after it was kept, or when
 * its opening ends. The scheduler is one the test runs by hand, and the clock moves only when the
 * test moves it, so each removal is seen to come from where the test says.
 */
class OpenedKeysTest {

  private static final Instant START = Instant.parse("2026-10-16T09:00:00Z");

  private static final long OPENING = 7;

  /** The keys are only held, never used: any two distinct objects tell them apart. */
  private final RSAPrivateKey first = mock(RSAPrivateKey.class);

  private final RSAPrivateKey second = mock(RSAPrivateKey.class);

  private final HandClock clock = new HandClock(START);
  private final List<Removal> scheduled = new ArrayList<>();
  private OpenedKeys keys;

  /** A removal the scheduler was asked to run at {@code at}. */
  private record Removal(Instant at, Runnable task) {}

  @BeforeEach
  void aSchedulerRunByHand() {
    TaskScheduler scheduler = mock(TaskScheduler.class);
    when(scheduler.schedule(any(Runnable.class), any(Instant.class)))
        .thenAnswer(asked -> {
          scheduled.add(new Removal(asked.getArgument(1), asked.getArgument(0)));
          return null;
        });
    keys = new OpenedKeys(scheduler, clock);
  }

  @Test
  void givenAKeyKept_whenFiveMinutesPass_thenItIsGone() {
    // Arrange
    keys.keep(OPENING, first);
    boolean keptUntilThen = keys.get(OPENING).isPresent();
    List<Instant> asked = scheduled.stream().map(Removal::at).toList();

    // Act: the scheduler runs what is due by then; the clock is left where it was, so the
    // removal alone takes the key
    runDueBy(START.plus(OpenedKeys.KEPT));

    // Assert
    assertThat(keptUntilThen).isTrue();
    assertThat(asked).containsExactly(START.plus(OpenedKeys.KEPT));
    assertThat(keys.get(OPENING)).isEmpty();
  }

  @Test
  void givenAKeyKept_whenForgotten_thenItIsGone() {
    // Arrange
    keys.keep(OPENING, first);

    // Act
    keys.forget(OPENING);

    // Assert: and its removal, when it comes, finds nothing to take
    assertThat(keys.get(OPENING)).isEmpty();
    runDueBy(START.plus(OpenedKeys.KEPT));
    assertThat(keys.get(OPENING)).isEmpty();
  }

  @Test
  void givenAKeyKeptAgain_whenTheFirstRemovalFires_thenTheSecondStays() {
    // Arrange: the same key, unwrapped again a minute later, as a second read after the first
    // key was taken would; the same instant would do as well
    keys.keep(OPENING, first);
    clock.advance(Duration.ofMinutes(1));
    keys.keep(OPENING, first);

    // Act
    runDueBy(START.plus(OpenedKeys.KEPT));

    // Assert: kept for five minutes from its second keeping
    assertThat(keys.get(OPENING)).containsSame(first);
    runDueBy(START.plus(OpenedKeys.KEPT).plus(Duration.ofMinutes(1)));
    assertThat(keys.get(OPENING)).isEmpty();
  }

  // At most five minutes, whatever the scheduler does: a removal that runs late, or never, does
  // not keep the key in use
  @Test
  void givenAKeyKept_whenFiveMinutesPassBeforeItsRemovalRuns_thenItIsNotHandedOut() {
    // Arrange
    keys.keep(OPENING, first);

    // Act
    clock.advance(OpenedKeys.KEPT);

    // Assert
    assertThat(keys.get(OPENING)).isEmpty();
  }

  // Decision 12: two openings of one person unwrap separately, each kept under its own opening
  @Test
  void givenTwoOpeningsKept_whenOneIsForgotten_thenTheOtherStays() {
    // Arrange
    keys.keep(OPENING, first);
    keys.keep(OPENING + 1, second);

    // Act
    keys.forget(OPENING);

    // Assert
    assertThat(keys.get(OPENING)).isEmpty();
    assertThat(keys.get(OPENING + 1)).containsSame(second);
  }

  /** Runs, once, each removal due by {@code now}, as the scheduler would by then. */
  private void runDueBy(Instant now) {
    List<Removal> due = scheduled.stream().filter(r -> !r.at().isAfter(now)).toList();
    scheduled.removeAll(due);
    due.forEach(r -> r.task().run());
  }

  /** A clock that moves only when the test moves it. */
  private static final class HandClock extends Clock {

    private Instant now;

    HandClock(Instant start) {
      this.now = start;
    }

    void advance(Duration by) {
      now = now.plus(by);
    }

    @Override
    public Instant instant() {
      return now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException("UTC only");
    }
  }
}
