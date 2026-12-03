package com.reportix.aisolate.backend.domain.builder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

class BuildRulesTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String NO_CODE =
      "opened: a version without code cannot be opened for building";
  private static final String BUILT = "opened: a built version cannot be opened for building";

  private static final JarInspector.Contents CODE =
      new JarInspector.Contents(
          "sha256:ab",
          10,
          List.of(new JarInspector.Tool("read_records", "Reads.", "hr-tools", "acme_hr")),
          List.of(),
          List.of(),
          "java");

  static Stream<Arguments> versions() {
    return Stream.of(
        arguments(named("a deployed version", row(CODE, null)), List.of()),
        arguments(named("a version saved in the AIsolate UI", row(null, null)), List.of(NO_CODE)),
        // A built version has no code of its own either; that it is built is what keeps it closed
        arguments(named("a draft", row(null, built(Built.State.DRAFT))), List.of(BUILT)),
        arguments(
            named("a published built version", row(null, built(Built.State.PUBLISHED))),
            List.of(BUILT)));
  }

  @ParameterizedTest
  @MethodSource("versions")
  void givenAVersion_whenAskedWhatKeepsItFromBeingOpened_thenItsProblemsOrNone(
      Row row, List<String> expected) {
    // Arrange: the version

    // Act
    List<String> problems = BuildRules.openProblems(row);

    // Assert
    assertThat(problems).isEqualTo(expected);
  }

  private static Row row(JarInspector.Contents jar, Built built) {
    return new Row(
        "hr-assistant",
        "hr-space",
        built == null ? "v1" : "summer",
        "",
        1,
        "jasmine",
        null,
        null,
        null,
        JSON.readTree("{}"),
        jar,
        false,
        built);
  }

  private static Built built(Built.State state) {
    return new Built("v1", "guest@example.com", state, null, null, null, null, null);
  }
}
