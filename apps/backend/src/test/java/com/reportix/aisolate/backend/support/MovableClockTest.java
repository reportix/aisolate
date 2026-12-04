package com.reportix.aisolate.backend.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The tests' clock refuses what would break the record: going back, or past its partitions. */
class MovableClockTest {

  @Test
  void givenAnAdvancePastTheRecordsPartitions_whenAdvanced_thenRefusedAndTheClockStays() {
    // Arrange: two months on is past the month after this one, whatever today is
    MovableClock clock = new MovableClock();
    clock.advance(Duration.ofDays(1));

    // Act / Assert
    assertThatThrownBy(() -> clock.advance(Duration.ofDays(62)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("partitions");
    assertThat(clock.instant())
        .isBetween(
            Instant.now().plus(Duration.ofHours(23)), Instant.now().plus(Duration.ofDays(2)));
  }

  @Test
  void givenANegativeDuration_whenAdvanced_thenRefused() {
    // Arrange
    MovableClock clock = new MovableClock();

    // Act / Assert
    assertThatThrownBy(() -> clock.advance(Duration.ofSeconds(-1)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
