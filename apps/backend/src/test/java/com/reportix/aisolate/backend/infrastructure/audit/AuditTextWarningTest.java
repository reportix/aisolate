package com.reportix.aisolate.backend.infrastructure.audit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** The start's warning: a development install's alone, so an operator never learns to skip it. */
@ExtendWith(OutputCaptureExtension.class)
class AuditTextWarningTest {

  private static final String WARNING =
      "this install does not seal audit text (AISOLATE_AUDIT_TEXT=clear): every question, answer"
          + " and tool argument is stored in clear; for development only";

  @ParameterizedTest
  @CsvSource({"clear, 1", "sealed, 0", "'', 0"})
  void givenAnInstall_whenReady_thenWarnedOnlyIfClear(
      String text, int warnings, CapturedOutput output) {
    // Arrange
    AuditTextWarning warning =
        new AuditTextWarning(new AuditProperties(null, 8085, 84, null, text));

    // Act
    warning.warnIfClear();

    // Assert
    assertThat(output.getAll().lines().filter(line -> line.contains(WARNING))).hasSize(warnings);
  }
}
