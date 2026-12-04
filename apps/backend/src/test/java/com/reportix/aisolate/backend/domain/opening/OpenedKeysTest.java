package com.reportix.aisolate.backend.domain.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.lang.ref.WeakReference;
import java.math.BigInteger;
import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;

/**
 * A person's key in memory, per opening: gone at the earlier of {@link OpenedKeys#KEPT} after its
 * unwrap and its opening's expiry, or when its opening ends. The scheduler is one the test runs by
 * hand, holding each removal as a real one's queue does until it runs, and running one already due
 * at once, as a real one does; the clock moves only when the test moves it, so each removal is seen
 * to come from where the test says.
 */
class OpenedKeysTest {

  private static final Instant START = Instant.parse("2026-10-16T09:00:00Z");

  /** An opening's eight hours: far beyond any key's five minutes. */
  private static final Instant FAR = START.plus(Duration.ofHours(8));

  private static final long OPENING = 7;

  private final RSAPrivateKey first = new AKey();
  private final RSAPrivateKey second = new AKey();

  private final HandClock clock = new HandClock(START);
  private final HandScheduler scheduler = new HandScheduler(clock);
  private final OpenedKeys keys = new OpenedKeys(scheduler, clock);

  @Test
  void givenAKeyKept_whenFiveMinutesPass_thenItIsGone() {
    // Arrange: unwrapped a minute before it was kept, so its five minutes end four minutes on
    Instant unwrappedAt = START.minus(Duration.ofMinutes(1));
    keys.keep(OPENING, first, unwrappedAt, FAR);
    boolean keptUntilThen = keys.get(OPENING).isPresent();
    List<Instant> asked = scheduler.queued.stream().map(Queued::at).toList();

    // Act: the scheduler runs what is due by then; the clock is left where it was, so the
    // removal alone takes the key
    scheduler.runDueBy(unwrappedAt.plus(OpenedKeys.KEPT));

    // Assert
    assertThat(keptUntilThen).isTrue();
    assertThat(asked).containsExactly(unwrappedAt.plus(OpenedKeys.KEPT));
    assertThat(keys.get(OPENING)).isEmpty();
  }

  @Test
  void givenAKeyKept_whenForgotten_thenItIsGone() {
    // Arrange
    keys.keep(OPENING, first, START, FAR);

    // Act
    keys.forget(OPENING);

    // Assert: and its removal, when it comes, finds nothing to take
    assertThat(keys.get(OPENING)).isEmpty();
    scheduler.runDueBy(START.plus(OpenedKeys.KEPT));
    assertThat(keys.get(OPENING)).isEmpty();
  }

  @Test
  void givenAKeyKeptAgain_whenTheFirstRemovalFires_thenTheSecondStays() {
    // Arrange: the same key, unwrapped again a minute later, as a second read after the first
    // key was taken would
    keys.keep(OPENING, first, START, FAR);
    clock.advance(Duration.ofMinutes(1));
    keys.keep(OPENING, first, clock.instant(), FAR);

    // Act
    scheduler.runDueBy(START.plus(OpenedKeys.KEPT));

    // Assert: kept for five minutes from its second unwrap
    assertThat(keys.get(OPENING)).containsSame(first);
    scheduler.runDueBy(START.plus(OpenedKeys.KEPT).plus(Duration.ofMinutes(1)));
    assertThat(keys.get(OPENING)).isEmpty();
  }

  static Stream<Arguments> bounds() {
    Instant fiveMinutes = START.minus(Duration.ofMinutes(1)).plus(OpenedKeys.KEPT);
    Instant expiry = START.plus(Duration.ofMinutes(2));
    return Stream.of(
        arguments("five minutes from the unwrap, before the expiry", FAR, fiveMinutes),
        arguments("the opening's expiry, before five minutes", expiry, expiry));
  }

  // At the earlier of the two, whatever the scheduler does: a removal that runs late, or never,
  // does not keep the key in use
  @ParameterizedTest(name = "{0}")
  @MethodSource("bounds")
  void givenAKeyKept_whenTheEarlierOfItsBoundsComes_thenItIsNotHandedOut(
      String earlier, Instant expiresAt, Instant until) {
    // Arrange: unwrapped a minute before it was kept
    keys.keep(OPENING, first, START.minus(Duration.ofMinutes(1)), expiresAt);
    clock.advance(Duration.between(START, until).minusNanos(1));
    boolean keptUntilThen = keys.get(OPENING).isPresent();

    // Act: the bound comes; the scheduler is not run
    clock.advance(Duration.ofNanos(1));

    // Assert: and it was asked to remove the key exactly then
    assertThat(keptUntilThen).isTrue();
    assertThat(keys.get(OPENING)).isEmpty();
    assertThat(scheduler.queued).extracting(Queued::at).containsExactly(until);
  }

  // Decision 12: two openings of one person unwrap separately, each kept under its own opening
  @Test
  void givenTwoOpeningsKept_whenOneIsForgotten_thenTheOtherStays() {
    // Arrange
    keys.keep(OPENING, first, START, FAR);
    keys.keep(OPENING + 1, second, START, FAR);

    // Act
    keys.forget(OPENING);

    // Assert
    assertThat(keys.get(OPENING)).isEmpty();
    assertThat(keys.get(OPENING + 1)).containsSame(second);
  }

  /*
   * The key outlives its opening's end in memory if anything but the map's entry holds it: the
   * queued removal is what could. Only the collector can tell whether an object is still reachable
   * without walking every field by reflection, so the test lets go of the key, keeps the removal
   * queued, and asks for collections until the key's weak reference clears. A removal that holds
   * the key keeps it reachable from the queue, and the reference never clears: that failure is
   * certain. Passing needs System.gc() to collect, which HotSpot's collectors do unless
   * -XX:+DisableExplicitGC is set (this build does not set it); fifty tries bound a collector that
   * declines some of them.
   */
  @Test
  void givenAKeyForgotten_whenItsRemovalIsStillQueued_thenNothingHoldsIt() throws Exception {
    // Arrange: kept and forgotten in a frame of its own, so the test holds the key no more
    WeakReference<RSAPrivateKey> key = keptThenForgotten();

    // Act
    boolean collected = collected(key);

    // Assert: the removal was still queued throughout
    assertThat(scheduler.queued).hasSize(1);
    assertThat(collected).isTrue();
  }

  private WeakReference<RSAPrivateKey> keptThenForgotten() {
    RSAPrivateKey key = new AKey();
    keys.keep(OPENING, key, START, FAR);
    keys.forget(OPENING);
    return new WeakReference<>(key);
  }

  // A bound already past when the key is kept: an unwrap whose record waited the five minutes, or
  // an expiry passed meanwhile. The scheduler runs such a removal at once, here before keep
  // returns, which is the worst a scheduler's own thread can do; were the key kept after its
  // removal ran, nothing would ever remove it, and no read is made to find it stale. Whether the
  // map still holds it is seen as the test above sees it: get would take it, so it is not asked.
  @Test
  void givenItsBoundAlreadyPast_whenKept_thenNothingHoldsTheKey() throws Exception {
    // Arrange: unwrapped five minutes and more before it is kept
    Instant unwrappedAt = START.minus(OpenedKeys.KEPT).minusSeconds(1);

    // Act
    WeakReference<RSAPrivateKey> key = keptAt(unwrappedAt);
    boolean collected = collected(key);

    // Assert: its removal ran at once, and found it
    assertThat(scheduler.queued).isEmpty();
    assertThat(collected).isTrue();
  }

  @Test
  void givenASchedulerThatRefuses_whenKept_thenRefusedAndNothingKept() {
    // Arrange: a key kept without its removal would outlive its bound
    scheduler.refusing = true;

    // Act
    Throwable refused = catchThrowable(() -> keys.keep(OPENING, first, START, FAR));

    // Assert: within its five minutes, so get would hand it out were it kept
    assertThat(refused).isInstanceOf(TaskRejectedException.class);
    assertThat(keys.get(OPENING)).isEmpty();
  }

  private WeakReference<RSAPrivateKey> keptAt(Instant unwrappedAt) {
    RSAPrivateKey key = new AKey();
    keys.keep(OPENING, key, unwrappedAt, FAR);
    return new WeakReference<>(key);
  }

  private static boolean collected(WeakReference<?> reference) throws InterruptedException {
    for (int tries = 0; tries < 50 && reference.get() != null; tries++) {
      System.gc();
      Thread.sleep(20);
    }
    return reference.get() == null;
  }

  /** A removal the scheduler was asked to run at {@code at}. */
  private record Queued(Instant at, Runnable task) {}

  /**
   * A scheduler the test runs by hand: it holds each task until the test runs it, but runs one
   * already due at once, as a real scheduler does; or it refuses every task.
   */
  private static final class HandScheduler implements TaskScheduler {

    private final List<Queued> queued = new ArrayList<>();
    private final Clock clock;
    private boolean refusing;

    HandScheduler(Clock clock) {
      this.clock = clock;
    }

    @Override
    public ScheduledFuture<?> schedule(Runnable task, Instant at) {
      if (refusing) {
        throw new TaskRejectedException("the scheduler is shut down");
      }
      if (at.isAfter(clock.instant())) {
        queued.add(new Queued(at, task));
      } else {
        task.run();
      }
      // the keys never cancel a removal: they ask nothing of its future
      return null;
    }

    /** Runs, once, each task due by {@code now}, as the scheduler would by then. */
    void runDueBy(Instant now) {
      List<Queued> due = queued.stream().filter(q -> !q.at().isAfter(now)).toList();
      queued.removeAll(due);
      due.forEach(q -> q.task().run());
    }

    @Override
    public ScheduledFuture<?> schedule(Runnable task, Trigger trigger) {
      throw new UnsupportedOperationException("the keys schedule at an instant");
    }

    @Override
    public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, Instant start, Duration period) {
      throw new UnsupportedOperationException("the keys schedule at an instant");
    }

    @Override
    public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, Duration period) {
      throw new UnsupportedOperationException("the keys schedule at an instant");
    }

    @Override
    public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Instant start, Duration delay) {
      throw new UnsupportedOperationException("the keys schedule at an instant");
    }

    @Override
    public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Duration delay) {
      throw new UnsupportedOperationException("the keys schedule at an instant");
    }
  }

  /**
   * A key the keys only hold, never use: a plain object, so no mocking library keeps a reference to
   * it that would hide one the keys keep.
   */
  private static final class AKey implements RSAPrivateKey {

    @Override
    public BigInteger getPrivateExponent() {
      return BigInteger.ONE;
    }

    @Override
    public BigInteger getModulus() {
      return BigInteger.ONE;
    }

    @Override
    public String getAlgorithm() {
      return "RSA";
    }

    @Override
    public String getFormat() {
      return null;
    }

    @Override
    public byte[] getEncoded() {
      return null;
    }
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
