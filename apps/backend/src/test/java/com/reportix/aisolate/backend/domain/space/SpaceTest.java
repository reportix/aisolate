package com.reportix.aisolate.backend.domain.space;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class SpaceTest {

  // By code point, not as characters: an editor that normalises the file would write the Kelvin
  // sign as the K it must not be taken for.
  private static final String KELVIN_SIGN = Character.toString(0x212A);
  private static final String DOTLESS_I = Character.toString(0x0131);

  @ParameterizedTest
  @CsvSource(
      nullValues = "null",
      value = {
        "jasmine@example.com, true",
        "Jasmine@Example.COM, true",
        "nora@example.com,    false",
        "null,                false"
      })
  void givenADeveloper_whenDevelops_thenTheEmailMatchesWithoutCase(String email, boolean expected) {
    // Arrange
    Space space = space(List.of("jasmine@example.com"), List.of());

    // Act
    boolean develops = space.develops(email);

    // Assert
    assertThat(develops).isEqualTo(expected);
  }

  static Stream<Arguments> askers() {
    return Stream.of(
        arguments(named("the e-mail as listed", "guest@example.com"), true),
        arguments(named("the e-mail in another case", "Guest@EXAMPLE.com"), true),
        arguments(named("a builder listed in another case", "mia@example.com"), true),
        arguments(named("the space's developer, who is no builder", "jasmine@example.com"), false),
        arguments(named("someone else", "nora@example.com"), false),
        arguments(named("no e-mail", null), false),
        arguments(named("an empty e-mail", ""), false),
        arguments(
            named(
                "a dotless i, which equalsIgnoreCase takes for an i",
                "m" + DOTLESS_I + "a@example.com"),
            false),
        arguments(
            named(
                "the Kelvin sign, which lower-casing folds into k",
                "eri" + KELVIN_SIGN + "@example.com"),
            false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("askers")
  void givenBuilders_whenBuilds_thenTheEmailMatchesWithTheLettersAToZAloneFolded(
      String email, boolean expected) {
    // Arrange: one listed as the form stores them, one as a row written by hand might hold them
    Space space =
        space(
            List.of("jasmine@example.com"),
            List.of("guest@example.com", "Mia@Example.com", "erik@example.com"));

    // Act
    boolean builds = space.builds(email);

    // Assert
    assertThat(builds).isEqualTo(expected);
  }

  // The check holds on its own inputs, not only behind a form that refuses a blank builder.
  @Test
  void givenAnEmptyEntryAmongTheBuilders_whenAnEmptyEmailAsks_thenItBuildsNothing() {
    // Arrange: a list no form would store
    Space space = space(List.of(), List.of(""));

    // Act
    boolean builds = space.builds("");

    // Assert
    assertThat(builds).isFalse();
  }

  private static Space space(List<String> developers, List<String> builders) {
    return new Space(
        "hr",
        "HR",
        "",
        developers,
        builders,
        List.of("ceo"),
        List.of(),
        List.of(),
        null,
        null,
        null,
        null,
        null);
  }
}
