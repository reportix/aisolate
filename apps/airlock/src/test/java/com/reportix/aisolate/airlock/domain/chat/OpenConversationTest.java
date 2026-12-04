package com.reportix.aisolate.airlock.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The conversation of an airlock that keeps none. */
class OpenConversationTest {

  private static final String ID = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10";

  /** An exchange's answer document, as a caller asking for JSON receives it. */
  private static final String ANSWER = "{\"answer\":\"Three months.\",\"dont_know\":false}";

  @ParameterizedTest
  @CsvSource(
      nullValues = "null",
      value = {"null, default", ID + ", " + ID})
  void givenARequestThatNamedAnIdOrNone_whenNone_thenItsViewIsThatIdOrDefaultAndEmpty(
      String requested, String viewed) {
    // Act
    OpenConversation none = OpenConversation.none(requested);

    // Assert: what the line names is what was asked, null staying null
    assertThat(none.requested()).isEqualTo(requested);
    assertThat(none.view().id()).isEqualTo(viewed);
    assertThat(none.view().questions()).isEmpty();
  }

  @Test
  void givenNone_whenAnExchangeIsRecorded_thenNothingIsThrownAndNothingKept() {
    // Arrange
    OpenConversation none = OpenConversation.none(ID);

    // Act / Assert
    assertThatCode(() -> none.record(Instant.now(), null, "What is my notice period?", ANSWER))
        .doesNotThrowAnyException();
    assertThat(none.view().questions()).isEmpty();
  }

  @Test
  void givenNone_whenPrinted_thenNeitherTheIdNorAQuestionNorAnAnswer() {
    // Arrange
    OpenConversation none = OpenConversation.none(ID);
    none.record(Instant.now(), null, "What is my notice period?", ANSWER);

    // Act
    String printed = none.toString();

    // Assert
    assertThat(printed).doesNotContain(ID).doesNotContain("notice").doesNotContain("Three months");
  }
}
