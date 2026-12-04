package com.reportix.aisolate.backend.domain.audit;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * At most perMinute acquisitions per airlock in any 60 seconds. In memory: each backend replica
 * counts its own.
 */
public class NewKeyLimiter {

  private static final Duration WINDOW = Duration.ofSeconds(60);

  private final int perMinute;
  private final InstantSource clock;

  /** When each airlock's acquisitions of the last 60 seconds were made, oldest first. */
  private final Map<String, Deque<Instant>> acquired = new HashMap<>();

  public NewKeyLimiter(int perMinute, InstantSource clock) {
    this.perMinute = perMinute;
    this.clock = clock;
  }

  /**
   * @param airlock {@code <space>/<airlock>}: the limit is the airlock's, over all its versions
   * @return false when the airlock made its perMinute in the last 60 seconds; a refusal takes none
   */
  public synchronized boolean tryAcquire(String airlock) {
    Instant now = clock.instant();
    Instant left = now.minus(WINDOW);
    // every airlock's, not this one's alone: an airlock that asks no more would keep its last
    // minute for as long as the backend runs
    acquired
        .values()
        .removeIf(times -> {
          while (!times.isEmpty() && !times.peekFirst().isAfter(left)) {
            times.removeFirst();
          }
          return times.isEmpty();
        });
    Deque<Instant> times = acquired.computeIfAbsent(airlock, name -> new ArrayDeque<>());
    if (times.size() >= perMinute) {
      return false;
    }
    times.addLast(now);
    return true;
  }
}
