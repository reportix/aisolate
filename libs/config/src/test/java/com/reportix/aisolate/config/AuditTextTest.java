package com.reportix.aisolate.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class AuditTextTest {

  /** A value of the setting, and the mode it is read as or the refusal's sentence. */
  static Stream<Arguments> values() {
    return Stream.of(
        // An absent or empty setting seals: no install is clear unless it says so exactly
        arguments(null, "SEALED"),
        arguments("", "SEALED"),
        arguments("  ", "SEALED"),
        arguments("sealed", "SEALED"),
        arguments("clear", "CLEAR"),
        // Near misses are refused rather than read as either mode, so a typo stops the start
        arguments("Clear", "AISOLATE_AUDIT_TEXT must be sealed or clear, not \"Clear\""),
        arguments("CLEAR", "AISOLATE_AUDIT_TEXT must be sealed or clear, not \"CLEAR\""),
        arguments(" clear", "AISOLATE_AUDIT_TEXT must be sealed or clear, not \" clear\""),
        arguments("plain", "AISOLATE_AUDIT_TEXT must be sealed or clear, not \"plain\""));
  }

  @ParameterizedTest
  @MethodSource("values")
  void givenAValue_whenRead_thenTheModeOrTheRefusal(String value, String expected) {
    // Arrange / Act: the mode's name, or the sentence it was refused with
    String outcome;
    try {
      outcome = AuditText.of(value).name();
    } catch (IllegalArgumentException refused) {
      outcome = refused.getMessage();
    }

    // Assert
    assertThat(outcome).isEqualTo(expected);
  }

  @ParameterizedTest
  @EnumSource(AuditText.class)
  void givenAMode_whenWrittenAndReadAgain_thenTheSameModeInLowerCase(AuditText mode) {
    // Act: the line's text and the setting write the mode as one word
    String written = mode.json();

    // Assert
    assertThat(written).isEqualTo(mode.name().toLowerCase(Locale.ROOT));
    assertThat(AuditText.of(written)).isEqualTo(mode);
  }
}
