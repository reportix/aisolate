package com.reportix.aisolate.airlock.domain.door;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * How many calls a person may make through this pod's door: its share of the install's figure in
 * any 60 seconds, by the token's {@code sub}. A version runs several pods, which keep no state with
 * one another, so each admits {@code max(1, ⌊callsPerMinute / pods⌋)}: together they never pass the
 * install's figure, and counting across pods would put a shared store in every call's path.
 *
 * <p>The window slides: a call is admitted when fewer than the share were admitted in the 60
 * seconds before it, a call made exactly 60 seconds earlier no longer among them. A refused call is
 * not counted, so a client that retries is let through as soon as its oldest call leaves the
 * window. A person whose window is empty is forgotten, so the pod holds only those who called in
 * the last minute.
 */
public final class DoorLimit {

  private static final Duration WINDOW = Duration.ofSeconds(60);

  private final int callsPerMinute;
  private final int share;
  private final InstantSource clock;

  /** Each person's admitted calls, oldest first; touched only inside the map's own compute. */
  private final Map<String, Deque<Instant>> windows = new ConcurrentHashMap<>();

  /**
   * @param callsPerMinute the install's figure, which the refusal names
   * @param pods how many pods of the version share it
   * @throws IllegalArgumentException a figure below one or no pod: no install renders either, so
   *     the pod does not start on it
   */
  public DoorLimit(int callsPerMinute, int pods, InstantSource clock) {
    if (callsPerMinute < 1) {
      throw new IllegalArgumentException(
          "aisolate.tools.calls-per-minute must be at least 1, not " + callsPerMinute);
    }
    if (pods < 1) {
      throw new IllegalArgumentException("aisolate.tools.pods must be at least 1, not " + pods);
    }
    this.callsPerMinute = callsPerMinute;
    this.share = Math.max(1, callsPerMinute / pods);
    this.clock = clock;
  }

  /**
   * The pod's clock: the JVM's monotonic one as an instant source, as Python's door reads {@code
   * time.monotonic}. A window is a span of elapsed time, which a step of the wall clock (NTP
   * setting it back or forth) must not stretch or cut short. Its instants count from the epoch at
   * the source's making; only their differences mean anything.
   */
  public static InstantSource monotonic() {
    long origin = System.nanoTime();
    return () -> Instant.EPOCH.plusNanos(System.nanoTime() - origin);
  }

  /** The install's figure, never this pod's share: what a person is told they may make. */
  public int callsPerMinute() {
    return callsPerMinute;
  }

  /**
   * Admits one call of this person's, counting it, when their window has room; else counts nothing.
   *
   * @param subject the token's {@code sub}: an e-mail can change hands, a sub cannot
   */
  public boolean tryAcquire(String subject) {
    Instant now = clock.instant();
    Instant horizon = now.minus(WINDOW);
    forgetBefore(horizon);
    boolean[] admitted = {false};
    windows.compute(
        subject,
        (person, window) -> {
          Deque<Instant> calls = window == null ? new ArrayDeque<>() : window;
          dropBefore(calls, horizon);
          if (calls.size() < share) {
            calls.addLast(now);
            admitted[0] = true;
          }
          return calls.isEmpty() ? null : calls;
        });
    return admitted[0];
  }

  /** How many people the pod holds a window for: those who called in the last minute. */
  int remembered() {
    return windows.size();
  }

  /** Every window that emptied since: its person is let go. */
  private void forgetBefore(Instant horizon) {
    windows
        .keySet()
        .forEach(person ->
            windows.computeIfPresent(
                person,
                (key, calls) -> {
                  dropBefore(calls, horizon);
                  return calls.isEmpty() ? null : calls;
                }));
  }

  /** A call made at the horizon or before it is out of the window. */
  private static void dropBefore(Deque<Instant> calls, Instant horizon) {
    while (!calls.isEmpty() && !calls.peekFirst().isAfter(horizon)) {
      calls.pollFirst();
    }
  }
}
