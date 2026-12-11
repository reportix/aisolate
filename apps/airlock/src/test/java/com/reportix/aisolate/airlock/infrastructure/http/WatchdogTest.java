package com.reportix.aisolate.airlock.infrastructure.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** The watchdog of a stream, a model's at the gateway or a tool server's at a connector. */
class WatchdogTest {

  @Test
  void givenADeadlineReached_whenTheStreamIsStopped_thenOnAThreadNamedForEveryStreamItWatches()
      throws InterruptedException {
    // Arrange: a deadline already past, so the stop runs at once
    AtomicReference<String> thread = new AtomicReference<>();
    CountDownLatch stopped = new CountDownLatch(1);

    // Act
    try (Watchdog watchdog =
        new Watchdog(
            Duration.ofMinutes(1),
            Instant.now(),
            () -> {
              thread.set(Thread.currentThread().getName());
              stopped.countDown();
            })) {
      assertThat(stopped.await(5, TimeUnit.SECONDS)).as("stopped").isTrue();
      assertThat(watchdog.fired()).isTrue();
    }

    // Assert: it serves the gateway and the connector alike, so it is named for neither
    assertThat(thread.get()).isEqualTo("stream-watchdog");
  }
}
