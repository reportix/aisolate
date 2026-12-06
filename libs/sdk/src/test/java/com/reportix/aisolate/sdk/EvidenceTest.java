package com.reportix.aisolate.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EvidenceTest {

  @Test
  void givenABorrowedTool_whenItsEvidenceIsMade_thenSourceIsTheToolAndTheAirlockIsNamed() {
    // Arrange / Act
    Evidence evidence = Evidence.borrowed("ev-2", "hr-contracts/read_headcount", "{}");

    // Assert
    assertThat(evidence.id()).isEqualTo("ev-2");
    assertThat(evidence.source()).isEqualTo("hr-contracts/read_headcount");
    assertThat(evidence.contentJson()).isEqualTo("{}");
    assertThat(evidence.lendingAirlock()).isEqualTo("hr-contracts");
  }

  @Test
  void givenThreeArguments_whenMade_thenTheLendingAirlockIsEmpty() {
    // Arrange / Act
    Evidence evidence = new Evidence("ev-1", "read_headcount", "{}");

    // Assert
    assertThat(evidence.lendingAirlock()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "read_headcount",
        "a/b/c",
        "/read",
        "hr-contracts/",
        "Hr/read",
        "hr-contracts/read/headcount"
      })
  void givenANameThatIsNoBorrowedTool_whenMade_thenItIsRefused(String name) {
    // Arrange / Act
    Throwable refused = catchThrowable(() -> Evidence.borrowed("ev-2", name, "{}"));

    // Assert
    assertThat(refused)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("<airlock>/<tool>");
  }
}
