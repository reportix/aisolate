package com.reportix.aisolate.backend.domain.builder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built.State;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.ConflictException;
import com.reportix.aisolate.backend.domain.airlock.InvalidFormException;
import com.reportix.aisolate.backend.domain.airlock.LlmFormDTO;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.config.GlobalDocument;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.Metadata;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class BuildRulesTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String NO_CODE =
      "opened: a version without code cannot be opened for building";
  private static final String BUILT = "opened: a built version cannot be opened for building";
  private static final String GATEWAY = "opened: a gateway cannot be opened for building";
  private static final String CONNECTOR = "opened: a connector cannot be opened for building";

  private static final JarInspector.Contents CODE =
      new JarInspector.Contents(
          "sha256:ab",
          10,
          List.of(new JarInspector.Tool("read_records", "Reads.", "hr-tools", "acme_hr", null)),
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
            List.of(BUILT)),
        // It has no code either; that it is a gateway is what keeps it closed: a builder chooses
        // a model, a prompt and tools, and a gateway has none of them
        arguments(named("a gateway", gateway()), List.of(GATEWAY)),
        // Its tools are its tool server's: a builder reaches them through a version that borrows
        // them, and a connector borrows nothing and runs no model
        arguments(named("a connector", connector()), List.of(CONNECTOR)));
  }

  /** A connector of the airlock, as its developer created it in the AIsolate UI. */
  private static Row connector() {
    return new Row(
        "hr-assistant",
        "hr-space",
        "archive",
        "",
        1,
        "jasmine",
        null,
        null,
        null,
        JSON.readTree(
            """
            {"llm":"","prompt":"","tools":["search_minutes"],"context_preparators":[],
             "memory_handlers":[],"verifiers":[],"llms":[],"connector":{"tool_server":"archive"}}
            """),
        null,
        false,
        null);
  }

  /** A gateway of the airlock, as its developer created it in the AIsolate UI. */
  private static Row gateway() {
    return new Row(
        "hr-assistant",
        "hr-space",
        "models",
        "",
        1,
        "jasmine",
        null,
        null,
        null,
        JSON.readTree(
            """
            {"llm":"","prompt":"","tools":[],"context_preparators":[],"memory_handlers":[],
             "verifiers":[],"llms":[],"gateway":{"models":["granite"],"on_behalf_of":[]}}
            """),
        null,
        false,
        null);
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
                  new JarInspector.Tool("read_records", "Reads.", "hr-tools", "acme_hr", null),
                  new JarInspector.Tool("aggregate_records", "Sums.", "hr-tools", "acme_hr", null),
                  new JarInspector.Tool("export_payslips", "Exports.", "payroll", "acme_hr", null)),
              List.of(),
              List.of(),
              "java"),
          true,
          null);

  private static final String MISTRAL_ITS_OWN = "llm: mistral is v1's own model";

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
            named("a model the opened version defines for itself", List.of("read_records")),
            "mistral",
            List.of(MISTRAL_ITS_OWN)),
        arguments(
            named("a model nobody defines", List.of("read_records")),
            "nope",
            List.of("llm: no model named nope in this airlock, its space or AIsolate")),
        arguments(
            named(
                "a tool not offered, chosen twice, and the version's own model",
                twice("drop_tables")),
            "mistral",
            List.of("tools: drop_tables is not a tool v1 offers", MISTRAL_ITS_OWN)),
        // No model picked is the form's to refuse, not a model that fits nowhere
        arguments(named("no model picked", List.of("read_records")), "", List.of()));
  }

  @ParameterizedTest
  @MethodSource("choices")
  void givenAChoice_whenChecked_thenTheProblemsItHas(
      List<String> tools, String llm, List<String> expected) {
    // Arrange: the models a version built from v1 may choose
    List<String> modelIds = List.of("qwen", "granite", "oss");

    // Act
    List<String> problems = BuildRules.fitProblems(OPENED, modelIds, llm, tools);

    // Assert
    assertThat(problems).isEqualTo(expected);
  }

  // A built version's document carries the models the version it follows defines for itself, for
  // its handlers. Under one of their ids its pods would answer with that model, whatever the
  // catalogue defines under the same id: so none of those ids is offered, the catalogue's
  // included.
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "mistral | qwen:qwen3.6, granite:granite4.1:3b, gemma:gemma3:4b, oss:gpt-oss",
        "gemma   | qwen:qwen3.6, granite:granite4.1:3b, oss:gpt-oss",
        "qwen    | granite:granite4.1:3b, gemma:gemma3:4b, oss:gpt-oss",
        "oss     | qwen:qwen3.6, granite:granite4.1:3b, gemma:gemma3:4b"
      })
  void givenAnOpenedVersionWithAModelOfItsOwn_whenAskedWhatABuiltVersionMayChoose_thenNotThatId(
      String itsOwn, String offered) {
    // Arrange: the airlock defines qwen and a granite before the space's; the space granite and
    // gemma; AIsolate oss. v1 defines one model for itself
    Row opened = opened(itsOwn);

    // Act
    List<OpenedVersionDTO.Model> models = BuildRules.modelsOffered(opened, GLOBAL, SPACE, AIRLOCK);

    // Assert: nearest first, each id once and as the nearest level defines it
    assertThat(models.stream().map(model -> model.id() + ":" + model.model()))
        .containsExactly(offered.split(", "));
  }

  /** {@link #OPENED}, defining for itself one model of that id. */
  private static Row opened(String itsOwn) {
    ObjectNode definition = ((ObjectNode) OPENED.definition()).deepCopy();
    ((ObjectNode) definition.path("llms").path(0)).put("id", itsOwn);
    return new Row(
        OPENED.airlockId(),
        OPENED.spaceId(),
        OPENED.version(),
        OPENED.description(),
        OPENED.revision(),
        OPENED.createdBy(),
        OPENED.createdByName(),
        OPENED.createdAt(),
        OPENED.updatedAt(),
        definition,
        OPENED.jar(),
        true,
        null);
  }

  private static LlmFormDTO model(String id, String model) {
    return new LlmFormDTO(id, "ollama", "http://ollama:11434", model, null, null, null, null);
  }

  private static final GlobalDocument GLOBAL =
      new GlobalDocument(
          new Metadata(GlobalDocument.NAME),
          new GlobalDocument.Spec(
              List.of(new Llm("oss", "ollama", "http://ollama:11434", "gpt-oss", null)), null));

  private static final Space SPACE =
      new Space(
          "hr-space",
          "HR",
          "",
          List.of("jasmine@example.com"),
          List.of("guest@example.com"),
          List.of(),
          List.of(model("granite", "granite4.1:8b"), model("gemma", "gemma3:4b")),
          List.of(),
          "jasmine",
          null,
          null,
          null,
          null);

  private static final Airlock AIRLOCK =
      new Airlock(
          "hr-assistant",
          "hr-space",
          1,
          1,
          "jasmine",
          null,
          null,
          null,
          new AirlockFormDTO(
              "hr-assistant",
              "HR assistant",
              "",
              List.of(),
              List.of("*"),
              null,
              null,
              List.of(model("qwen", "qwen3.6"), model("granite", "granite4.1:3b")),
              null,
              null,
              null,
              null));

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

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "20 | 20 | state: this airlock has 20 published built versions, the most it may"
            + " (platform.builder.maxPublished)",
        "1 | 1 | state: this airlock has 1 published built version, the most it may"
            + " (platform.builder.maxPublished)",
        // The limit was lowered since they were published
        "25 | 20 | state: this airlock has 25 published built versions, more than the 20 it may"
            + " (platform.builder.maxPublished)"
      })
  void givenAnAirlockAtOrPastTheLimit_whenRoomToPublishIsRequired_then409NamingTheLimit(
      int published, int most, String refusal) {
    // Arrange: the airlock's published built versions, and the most it may have

    // Act
    var step = assertThatThrownBy(() -> BuildRules.requireRoomToPublish(published, most));

    // Assert
    step.isInstanceOfSatisfying(
        ConflictException.class, refused -> assertThat(refused.fieldError()).isEqualTo(refusal));
  }

  @ParameterizedTest
  @CsvSource({"0, 1", "0, 20", "19, 20"})
  void givenAnAirlockBelowTheLimit_whenRoomToPublishIsRequired_thenNothingIsRefused(
      int published, int most) {
    // Arrange: the airlock's published built versions, and the most it may have

    // Act
    var step = assertThatCode(() -> BuildRules.requireRoomToPublish(published, most));

    // Assert
    step.doesNotThrowAnyException();
  }

  // Invalid is a reason beside the state: whatever the state allows, an Invalid version runs
  // nothing and cannot be sent for approval or approved.
  @ParameterizedTest
  @CsvSource({"sent for approval", "approved"})
  void givenAnInvalidVersion_whenAStepRequiresThatItFits_then409NamingTheStep(String verb) {
    // Arrange
    Built invalid =
        new Built("v1", "guest@example.com", State.DRAFT, null, "tools: x", null, null, null);

    // Act
    var step = assertThatThrownBy(() -> BuildRules.requireValid(invalid, verb));

    // Assert
    step.isInstanceOfSatisfying(
        ConflictException.class,
        refused ->
            assertThat(refused.fieldError())
                .isEqualTo("state: an Invalid version cannot be " + verb));
    assertThatCode(() -> BuildRules.requireValid(built(State.DRAFT), verb))
        .doesNotThrowAnyException();
  }

  static Stream<Arguments> notesTaken() {
    String twoChars = Character.toString(0x1F600);
    return Stream.of(
        arguments(named("none", null), false, null),
        arguments(named("a blank one, which is none", " \n "), false, null),
        arguments(named("one as written, its spaces kept", " Ready. "), false, " Ready. "),
        arguments(named("the most characters", "x".repeat(2000)), false, "x".repeat(2000)),
        arguments(
            named("the most characters, each held as two", twoChars.repeat(2000)),
            false,
            twoChars.repeat(2000)),
        arguments(named("one where one is required", "Shorten it."), true, "Shorten it."));
  }

  @ParameterizedTest
  @MethodSource("notesTaken")
  void givenANoteThatBreaksNoRule_whenRead_thenAsStored(
      String sent, boolean required, String stored) {
    // Arrange: a request's note, or a refusal's, which is required

    // Act
    String read = BuildRules.note(sent, required);

    // Assert
    assertThat(read).isEqualTo(stored);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      nullValues = "none",
      value = {
        "2001 | false | note: at most 2000 characters, not 2001",
        "2001 | true  | note: at most 2000 characters, not 2001",
        "none | true  | note: required",
        "0    | true  | note: required"
      })
  void givenANoteThatBreaksARule_whenRead_then400NamingTheField(
      Integer characters, boolean required, String refusal) {
    // Arrange: that many characters; none sends no note
    String sent = characters == null ? null : "x".repeat(characters);

    // Act
    var read = assertThatThrownBy(() -> BuildRules.note(sent, required));

    // Assert
    read.isInstanceOfSatisfying(
        InvalidFormException.class,
        refused -> assertThat(refused.getErrors()).containsExactly(refusal));
  }

  // PostgreSQL stores no U+0000 in a text: unrefused here, the step fails as a 500.
  @ParameterizedTest
  @CsvSource({"false", "true"})
  void givenANoteHoldingTheNullCharacter_whenRead_then400NamingTheField(boolean required) {
    // Arrange: a request's note, or a refusal's
    String sent = "Ready." + Character.toString(0x0000);

    // Act
    var read = assertThatThrownBy(() -> BuildRules.note(sent, required));

    // Assert
    read.isInstanceOfSatisfying(
        InvalidFormException.class,
        refused ->
            assertThat(refused.getErrors())
                .containsExactly(
                    "note: holds U+0000, a character AIsolate does not take: remove it"));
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
