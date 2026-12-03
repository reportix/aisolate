package com.reportix.aisolate.backend.domain.builder;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.domain.builder.VersionEvents.Action;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

class VersionEventTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void givenARowOfTheRecord_whenWrittenAsJson_thenSnakeCaseKeysAndTheStepByItsWord() {
    // Arrange
    VersionEvent row =
        new VersionEvent(
            7,
            Instant.parse("2026-12-01T09:30:00Z"),
            "jasmine@example.com",
            Action.PUBLICATION_ASKED,
            "hr-space",
            "hr-contracts",
            "summer",
            "guest@example.com",
            "Ready for the team.");

    // Act
    String written = JSON.writeValueAsString(row);

    // Assert
    assertThat(JSON.readTree(written))
        .isEqualTo(
            JSON.readTree(
                """
                {"id": 7, "at": "2026-12-01T09:30:00Z", "actor": "jasmine@example.com",
                 "action": "publication_asked", "space": "hr-space", "airlock": "hr-contracts",
                 "version": "summer", "built_by": "guest@example.com",
                 "note": "Ready for the team."}\
                """));
  }

  @ParameterizedTest
  @CsvSource({
    "OPENED, opened",
    "CLOSED, closed",
    "BUILT, built",
    "PUBLICATION_ASKED, publication_asked",
    "APPROVED, approved",
    "REFUSED, refused",
    "WITHDRAWN, withdrawn",
    "STOPPED, stopped",
    "RESTARTED, restarted",
    "INVALID, invalid",
    "REPAIRED, repaired"
  })
  void givenAStep_whenStored_thenTheDesignsWord(Action action, String word) {
    // Arrange: the eleven steps of the design, each by the name the design gives it

    // Act
    String stored = action.stored();

    // Assert
    assertThat(stored).isEqualTo(word);
  }
}
