package com.reportix.aisolate.backend.domain.builder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built.State;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.ConflictException;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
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

  /**
   * v1 as its developer opened it: its code publishes three tools, it lists two of them, and it
   * defines mistral for itself alone.
   */
  private static final Row OPENED =
      new Row(
          "hr-assistant",
          "hr-space",
          "v1",
          "",
          1,
          "jasmine",
          null,
          null,
          null,
          JSON.readTree(
              """
              {"llm":"granite","prompt":"You are the HR assistant.",
               "tools":["read_records","export_payslips"],
               "context_preparators":[],"memory_handlers":[],"verifiers":[],
               "llms":[{"id":"mistral","provider":"ollama","url":"http://ollama:11434",
                        "model":"mistral-small3.2"}]}
              """),
          new JarInspector.Contents(
              "sha256:ab",
              10,
              List.of(
                  new JarInspector.Tool("read_records", "Reads.", "hr-tools", "acme_hr"),
                  new JarInspector.Tool("aggregate_records", "Sums.", "hr-tools", "acme_hr"),
                  new JarInspector.Tool("export_payslips", "Exports.", "payroll", "acme_hr")),
              List.of(),
              List.of(),
              "java"),
          true,
          null);

  private static final String NO_MISTRAL =
      "llm: no model named mistral in this airlock, its space or AIsolate";

  static Stream<Arguments> choices() {
    return Stream.of(
        arguments(
            named(
                "every chosen tool listed and the model known",
                List.of("read_records", "export_payslips")),
            "granite",
            List.of()),
        arguments(named("no tool, and a model of AIsolate's", List.of()), "oss", List.of()),
        arguments(
            named(
                "a tool its code publishes and it does not list",
                List.of("read_records", "aggregate_records")),
            "granite",
            List.of("tools: aggregate_records is not a tool v1 offers")),
        arguments(
            named("an unknown tool", List.of("drop_tables")),
            "granite",
            List.of("tools: drop_tables is not a tool v1 offers")),
        // R6: the models are the airlock's, its space's and AIsolate's, never the opened version's
        arguments(
            named("a model only the opened version defines", List.of("read_records")),
            "mistral",
            List.of(NO_MISTRAL)),
        arguments(
            named("a tool not offered, chosen twice, and an unknown model", twice("drop_tables")),
            "mistral",
            List.of("tools: drop_tables is not a tool v1 offers", NO_MISTRAL)),
        // No model picked is the form's to refuse, not a model that fits nowhere
        arguments(named("no model picked", List.of("read_records")), "", List.of()));
  }

  @ParameterizedTest
  @MethodSource("choices")
  void givenAChoice_whenChecked_thenTheProblemsItHas(
      List<String> tools, String llm, List<String> expected) {
    // Arrange: the models every version of the airlock sees, without v1's own mistral
    List<String> modelIds = List.of("qwen", "granite", "oss");

    // Act
    List<String> problems = BuildRules.fitProblems(OPENED, modelIds, llm, tools);

    // Assert
    assertThat(problems).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({
    "AWAITING_APPROVAL, state: an awaiting_approval version cannot be saved",
    "PUBLISHED,         state: a published version cannot be saved",
    "STOPPED,           state: a stopped version cannot be saved",
    "WITHDRAWN,         state: a withdrawn version cannot be saved"
  })
  void givenAStateAStepDoesNotStartFrom_whenRequired_then409NamingTheStateAndTheStep(
      State state, String refusal) {
    // Arrange
    Built built = built(state);

    // Act
    var step = assertThatThrownBy(() -> BuildRules.requireState(built, "saved", State.DRAFT));

    // Assert
    step.isInstanceOfSatisfying(
        ConflictException.class, refused -> assertThat(refused.fieldError()).isEqualTo(refusal));
  }

  @ParameterizedTest
  @EnumSource(
      value = State.class,
      names = {"DRAFT", "AWAITING_APPROVAL"})
  void givenAStateAStepStartsFrom_whenRequired_thenNothingIsRefused(State state) {
    // Arrange
    Built built = built(state);

    // Act
    var step =
        assertThatCode(
            () -> BuildRules.requireState(built, "stopped", State.DRAFT, State.AWAITING_APPROVAL));

    // Assert
    step.doesNotThrowAnyException();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "3 | 3 | state: you run 3 drafts in this space, the most a builder may"
            + " (platform.builder.maxDrafts)",
        "1 | 1 | state: you run 1 draft in this space, the most a builder may"
            + " (platform.builder.maxDrafts)",
        // The limit was lowered since they were built
        "5 | 3 | state: you run 5 drafts in this space, more than the 3 a builder may"
            + " (platform.builder.maxDrafts)"
      })
  void givenABuilderAtOrPastTheLimit_whenRoomForADraftIsRequired_then409NamingTheLimit(
      int running, int most, String refusal) {
    // Arrange: the drafts the builder runs in the space, and the most a builder may

    // Act
    var step = assertThatThrownBy(() -> BuildRules.requireRoomForADraft(running, most));

    // Assert
    step.isInstanceOfSatisfying(
        ConflictException.class, refused -> assertThat(refused.fieldError()).isEqualTo(refusal));
  }

  @ParameterizedTest
  @CsvSource({"0, 1", "0, 3", "2, 3"})
  void givenABuilderBelowTheLimit_whenRoomForADraftIsRequired_thenNothingIsRefused(
      int running, int most) {
    // Arrange: the drafts the builder runs in the space, and the most a builder may

    // Act
    var step = assertThatCode(() -> BuildRules.requireRoomForADraft(running, most));

    // Assert
    step.doesNotThrowAnyException();
  }

  private static List<String> twice(String name) {
    return List.of(name, name);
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
