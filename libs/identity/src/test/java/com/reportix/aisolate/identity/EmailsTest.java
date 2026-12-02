package com.reportix.aisolate.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class EmailsTest {

  // By code point, not as characters: an editor that normalises the file would turn the Kelvin sign
  // into the K it must not be taken for.
  private static final String KELVIN_SIGN = Character.toString(0x212A);
  private static final String DOTLESS_I = Character.toString(0x0131);
  private static final String CAPITAL_E_WITH_ACUTE = Character.toString(0x00C9);
  private static final String SMALL_E_WITH_ACUTE = Character.toString(0x00E9);
  private static final String CAPITAL_I_WITH_DOT = Character.toString(0x0130);

  /** Capitals of Unicode 16.0, one of them outside the basic plane: Java 25 lower-cases both. */
  private static final String CAPITAL_RAMS_HORN = Character.toString(0xA7CB);

  private static final String GARAY_CAPITAL_A = Character.toString(0x10D50);

  static Stream<Arguments> emails() {
    return Stream.of(
        arguments(named("the letters A to Z", "Eric@EXAMPLE.com"), "eric@example.com"),
        arguments(
            named("every one of them", "ABCDEFGHIJKLMNOPQRSTUVWXYZ"), "abcdefghijklmnopqrstuvwxyz"),
        arguments(
            named(
                "the letters A to Z around a letter that is none",
                "JOS" + SMALL_E_WITH_ACUTE + "@EXAMPLE.com"),
            "jos" + SMALL_E_WITH_ACUTE + "@example.com"),
        unchanged(
            "the Kelvin sign, which lower-casing folds into k",
            "eri" + KELVIN_SIGN + "@example.com"),
        unchanged(
            "a dotless i, which equalsIgnoreCase takes for an i",
            "m" + DOTLESS_I + "a@example.com"),
        unchanged("a capital with an accent", "jos" + CAPITAL_E_WITH_ACUTE + "@example.com"),
        unchanged("a capital I with a dot", CAPITAL_I_WITH_DOT + "@example.com"),
        unchanged(
            "capitals only a newer Unicode lower-cases",
            "mo" + CAPITAL_RAMS_HORN + GARAY_CAPITAL_A + "@example.com"),
        unchanged("what stands beside the letters in ASCII", "@[`{ 0-9.+_"),
        unchanged("the empty string", ""));
  }

  private static Arguments unchanged(String what, String email) {
    return arguments(named(what, email), email);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("emails")
  void givenEmail_whenLowered_thenTheLettersAToZAloneAreFolded(String email, String expected) {
    // Arrange / Act
    String lowered = Emails.lower(email);

    // Assert
    assertThat(lowered).isEqualTo(expected);
  }
}
