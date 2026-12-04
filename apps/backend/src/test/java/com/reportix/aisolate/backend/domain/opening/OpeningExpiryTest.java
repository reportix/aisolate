package com.reportix.aisolate.backend.domain.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;

@ExtendWith(OutputCaptureExtension.class)
class OpeningExpiryTest {

  // The schedule calls run: a run that fails is logged and the next one tries again, whatever
  // the scheduler would do with what it threw. A lapse or an expiry left unrecorded serves nothing
  // meanwhile: every answer and every read tells the state as of now.
  @Test
  void givenTheSettlementFails_whenTheJobRuns_thenLoggedAndTheNextRunTries(CapturedOutput output) {
    // Arrange: the database is away for the first run and back for the second
    OpeningService openings = mock(OpeningService.class);
    when(openings.settleDue())
        .thenThrow(new DataAccessResourceFailureException("database away"))
        .thenReturn(2);
    OpeningExpiry expiry = new OpeningExpiry(openings);

    // Act / Assert
    assertThatCode(expiry::run).doesNotThrowAnyException();
    assertThat(output).contains("the next run tries again").contains("database away");
    assertThatCode(expiry::run).doesNotThrowAnyException();
    verify(openings, times(2)).settleDue();
  }
}
