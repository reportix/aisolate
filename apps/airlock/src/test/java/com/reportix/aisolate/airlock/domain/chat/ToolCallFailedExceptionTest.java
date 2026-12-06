package com.reportix.aisolate.airlock.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** The error words a failed tool call carries, a tool server's three and the borrowing pod's. */
class ToolCallFailedExceptionTest {

  @ParameterizedTest
  @CsvSource({
    "login_refused, true",
    "unreachable, true",
    "failed, false",
    "not_lent, true",
    "lender_unreachable, true",
    "limit, false"
  })
  void givenAnErrorWord_whenABorrowedFailureIsMade_thenItKeepsTheWordAndTellsIfTheDataWasRead(
      String word, boolean dataUnreadable) {
    // Arrange: a source not reached, or withdrawn, is data the person should hear could not be
    // read, not "I don't know"

    // Act
    ToolCallFailedException failed = ToolCallFailedException.borrowed("a sentence", word);

    // Assert
    assertThat(failed.getError()).isEqualTo(word);
    assertThat(failed).hasMessage("a sentence").hasNoCause();
    assertThat(failed.getDataSource()).isNull();
    assertThat(failed.dataUnreadable()).isEqualTo(dataUnreadable);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"disk_on_fire", "Not_Lent"})
  void givenAnyOtherWord_whenABorrowedFailureIsMade_thenItIsRefused(String word) {
    // Arrange: a word no reader of the line knows would be recorded as written

    // Act
    Throwable refused = catchThrowable(() -> ToolCallFailedException.borrowed("a sentence", word));

    // Assert
    assertThat(refused).isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"not_lent", "lender_unreachable", "limit"})
  void givenABorrowingPodsWord_whenAToolServerSendsIt_thenItReadsAsFailed(String word) {
    // Arrange: the new words come from the borrowing pod alone, never from a tool server's _meta

    // Act
    ToolCallFailedException failed = new ToolCallFailedException("its text", word, null);

    // Assert
    assertThat(ToolCallFailedException.categoryOf(word)).isEqualTo(ToolCallFailedException.FAILED);
    assertThat(failed.getError()).isEqualTo(ToolCallFailedException.FAILED);
  }
}
