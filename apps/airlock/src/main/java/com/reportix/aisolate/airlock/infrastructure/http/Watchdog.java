package com.reportix.aisolate.airlock.infrastructure.http;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.locks.LockSupport;

/**
 * Stops a stream that went silent or ran out of time, a model's at the gateway: {@code stop} runs
 * once, after {@code idle} without a {@link #touch}, or at the deadline, whichever comes first. A
 * stream's reader blocks on its next line, which no timeout of the HTTP client bounds once the
 * headers came; the stop closes what it reads from, so the reader fails, and {@link #fired} tells
 * it why. A virtual thread waits for the moment, until {@link #close}.
 */
public final class Watchdog implements AutoCloseable {

  private final long idle;
  private final long deadline;
  private final Runnable stop;
  private final Thread waiting;

  /** When the stream last gave a sign, by {@link System#nanoTime()}. */
  private volatile long touched;

  private volatile boolean fired;
  private volatile boolean closed;

  /**
   * @param idle how long the stream may stay silent: the gateway's model read timeout
   * @param deadline when the stream must have ended: the gateway's exchange's maximum duration
   * @param stop closes the stream; it may run while the stream is being read
   */
  public Watchdog(Duration idle, Instant deadline, Runnable stop) {
    long now = System.nanoTime();
    this.idle = idle.toNanos();
    this.deadline = now + Duration.between(Instant.now(), deadline).toNanos();
    this.stop = stop;
    this.touched = now;
    this.waiting = Thread.ofVirtual().name("gateway-watchdog").start(this::watch);
  }

  /** The stream gave a sign: the silence is counted again from now. */
  public void touch() {
    touched = System.nanoTime();
  }

  /** Whether the stream was stopped for its silence or its deadline. */
  public boolean fired() {
    return fired;
  }

  /** The stream ended: nothing is stopped any more. */
  @Override
  public void close() {
    closed = true;
    LockSupport.unpark(waiting);
  }

  private void watch() {
    while (!closed) {
      long now = System.nanoTime();
      long left = Math.min(touched + idle - now, deadline - now);
      if (left <= 0) {
        if (closed) return;
        // Set first: the reader, failing once the stream is closed, asks why
        fired = true;
        stop.run();
        return;
      }
      LockSupport.parkNanos(left);
    }
  }
}
