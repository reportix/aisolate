package com.reportix.aisolate.backend.domain.builder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.config.Names;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class BuildFormDTOTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final int MAX_PROMPT = 8000;

  private static final String GUEST = "guest@example.com";

  private static final BuildFormDTO FORM =
      new BuildFormDTO(
          "hr-assistant",
          "v1",
          "summer",
          "Summer contracts.",
          "granite",
          "You answer about summer contracts.",
          List.of("read_records"),
          List.of("eric@example.com"));

  /** One character Java holds as two: a prompt is measured in characters, not in those halves. */
  private static final String TWO_CHARS = Character.toString(0x1F600);

  static Stream<Arguments> forms() {
    return Stream.of(
        arguments(named("a form that breaks no rule", FORM), List.of()),
        arguments(
            named(
                "nothing filled in",
                new BuildFormDTO(null, null, null, null, null, null, null, null)),
            List.of(
                "airlock_id: required",
                "from: required",
                "version: required",
                "llm: pick the model that answers")),
        arguments(
            named("a name with a capital and a space", FORM.withVersion("V 2")),
            List.of("version: " + Names.VERSION_RULE)),
        arguments(
            named("the name the AIsolate UI keeps for its own page", FORM.withVersion("new")),
            List.of("version: new is reserved")),
        arguments(
            named("a version built from itself", FORM.withFrom("summer")),
            List.of("from: a version is not built from itself")),
        arguments(
            named("a prompt of the most characters", FORM.withPrompt("x".repeat(MAX_PROMPT))),
            List.of()),
        arguments(
            named("a prompt one character longer", FORM.withPrompt("x".repeat(MAX_PROMPT + 1))),
            List.of("prompt: at most 8000 characters, not 8001")),
        arguments(
            named(
                "a prompt of the most characters, each held as two",
                FORM.withPrompt(TWO_CHARS.repeat(MAX_PROMPT))),
            List.of()),
        // As a note: it travels in the version's documents and in the discovery every space shares
        arguments(
            named("a description of the most characters", FORM.withDescription("x".repeat(2000))),
            List.of()),
        arguments(
            named("a description one character longer", FORM.withDescription("x".repeat(2001))),
            List.of("description: at most 2000 characters, not 2001")),
        arguments(
            named(
                "a description of the most characters, each held as two",
                FORM.withDescription(TWO_CHARS.repeat(2000))),
            List.of()),
        arguments(
            named("a tool chosen twice", FORM.withTools(List.of("read_records", "read_records"))),
            List.of("tools: lists read_records twice")),
        arguments(
            named(
                "a tool that is blank, and one that is absent",
                FORM.withTools(Arrays.asList("read_records", " ", null))),
            List.of("tools: must not contain a blank name")));
  }

  @ParameterizedTest
  @MethodSource("forms")
  void givenAForm_whenValidated_thenOneMessagePerProblemNamingItsField(
      BuildFormDTO form, List<String> expected) {
    // Arrange: the form

    // Act
    List<String> errors = form.validate(MAX_PROMPT);

    // Assert
    assertThat(errors).isEqualTo(expected);
  }

  static Stream<Arguments> versionNames() {
    return Stream.of(
        arguments("", List.of("version: required")),
        arguments("V 2", List.of("version: " + Names.VERSION_RULE)),
        arguments("x".repeat(32), List.of("version: " + Names.VERSION_RULE)),
        arguments("new", List.of("version: new is reserved")),
        arguments("summer", List.of()));
  }

  // A developer's version and a built one are named under one rule, so neither form keeps a copy
  // of it that could drift from the other's.
  @ParameterizedTest
  @MethodSource("versionNames")
  void givenAVersionName_whenEitherFormIsValidated_thenBothSayWhatTheOneRuleSays(
      String name, List<String> expected) {
    // Arrange: a developer's form that breaks no other rule
    VersionFormDTO developers =
        new VersionFormDTO(name, "", null, null, "granite", "", null, null, null, null, null);

    // Act
    List<String> rule = VersionFormDTO.nameProblems(name);
    List<String> built = aboutTheName(FORM.withVersion(name).validate(MAX_PROMPT));
    List<String> developed = aboutTheName(developers.validate());

    // Assert
    assertThat(rule).isEqualTo(expected);
    assertThat(built).isEqualTo(expected);
    assertThat(developed).isEqualTo(expected);
  }

  private static List<String> aboutTheName(List<String> errors) {
    return errors.stream().filter(error -> error.startsWith("version: ")).toList();
  }

  // R19: a Python pod reads each of the three as the end of a line, Java as a character. What
  // follows one in a prompt would be read there as lines of the version's document.
  @ParameterizedTest
  @ValueSource(ints = {0x0085, 0x2028, 0x2029})
  void givenALineBreakOnlyAPythonPodReads_whenValidated_thenThePromptAndTheDescriptionAreRefused(
      int codePoint) {
    // Arrange: in the middle of the prompt, and at the end of the description, where trimming
    // must not hide it
    String lineBreak = Character.toString(codePoint);
    BuildFormDTO form =
        FORM.withPrompt("Answer." + lineBreak + "---")
            .withDescription("Summer contracts." + lineBreak);

    // Act
    List<String> errors = form.validate(MAX_PROMPT);

    // Assert
    String held =
        String.format("holds U+%04X, a line break AIsolate does not take: remove it", codePoint);
    assertThat(errors).containsExactly("description: " + held, "prompt: " + held);
  }

  // PostgreSQL stores no U+0000 in a text or a jsonb: unrefused here, the write fails as a 500.
  @Test
  void givenTheNullCharacter_whenValidated_thenEachTextHoldingItIsRefusedByItsField() {
    // Arrange: in the prompt, at the end of the description, and in a tool's name
    String nul = Character.toString(0x0000);
    BuildFormDTO form =
        FORM.withPrompt("Answer." + nul)
            .withDescription("Summer contracts." + nul)
            .withTools(List.of("read" + nul + "records"));

    // Act
    List<String> errors = form.validate(MAX_PROMPT);

    // Assert
    String held = "holds U+0000, a character AIsolate does not take: remove it";
    assertThat(errors).containsExactly("description: " + held, "prompt: " + held, "tools: " + held);
  }

  static Stream<Arguments> testerLists() {
    // By code point, so that no editor folds them: a dotless i and the Kelvin sign
    String dotless = "m" + Character.toString(0x0131) + "a@example.com";
    String kelvin = "eri" + Character.toString(0x212A) + "@example.com";
    return Stream.of(
        arguments(named("none: the builder alone", List.of()), List.of(GUEST)),
        arguments(
            named("the builder among them, last", List.of("eric@example.com", GUEST)),
            List.of(GUEST, "eric@example.com")),
        arguments(
            named(
                "in another case and twice",
                List.of(
                    "Eric@Example.com",
                    "eric@EXAMPLE.com",
                    "GUEST@example.com",
                    "nora@example.com")),
            List.of(GUEST, "eric@example.com", "nora@example.com")),
        // R5: the letters A to Z alone are lower-cased, so letters that only look alike stay two
        arguments(
            named(
                "letters that only look like a plain one",
                List.of("mia@example.com", dotless, "erik@example.com", kelvin)),
            List.of(GUEST, "mia@example.com", dotless, "erik@example.com", kelvin)),
        arguments(
            named("nothing trimmed", List.of(" eric@example.com")),
            List.of(GUEST, " eric@example.com")),
        arguments(
            named("an absent entry, kept for its refusal", Arrays.asList("eric@example.com", null)),
            Arrays.asList(GUEST, "eric@example.com", null)));
  }

  @ParameterizedTest
  @MethodSource("testerLists")
  void givenTesters_whenListedWithTheirBuilder_thenLowerCasedOnceAndTheBuilderFirst(
      List<String> sent, List<String> expected) {
    // Arrange
    BuildFormDTO form = FORM.withTesters(sent);

    // Act
    List<String> stored = form.testersWith(GUEST);

    // Assert
    assertThat(stored).isEqualTo(expected);
  }

  static Stream<Arguments> storedTesters() {
    return Stream.of(
        arguments(named("e-mails, each once", List.of(GUEST, "eric@example.com")), List.of()),
        arguments(
            named("a name that is no e-mail", List.of(GUEST, "eric")),
            List.of("testers: eric is no e-mail")),
        arguments(
            named("a blank entry and an absent one", Arrays.asList(GUEST, " ", null)),
            List.of("testers: must not contain a blank e-mail")),
        arguments(
            named("an e-mail with a space in it", List.of(GUEST, " eric@example.com")),
            List.of("testers: \" eric@example.com\" has a space in it")),
        arguments(
            named(
                "an e-mail ending in a line break only a Python pod reads",
                List.of(GUEST, "eric@example.com" + Character.toString(0x2028))),
            List.of("testers: holds U+2028, a line break AIsolate does not take: remove it")),
        arguments(
            named(
                "two of those line breaks",
                List.of(
                    GUEST,
                    "eric" + Character.toString(0x0085) + "@example.com",
                    "nora@example.com" + Character.toString(0x2029))),
            List.of(
                "testers: holds U+0085, a line break AIsolate does not take: remove it",
                "testers: holds U+2029, a line break AIsolate does not take: remove it")),
        arguments(
            named(
                "an e-mail holding the null character",
                List.of(GUEST, "eric@example.com" + Character.toString(0x0000))),
            List.of("testers: holds U+0000, a character AIsolate does not take: remove it")),
        // The longest address mail carries (RFC 5321), in characters as a prompt is counted
        arguments(
            named("an e-mail of the most characters", List.of(GUEST, emailOf(254))), List.of()),
        arguments(
            named("an e-mail one character longer", List.of(GUEST, emailOf(255))),
            List.of("testers: an e-mail holds at most 254 characters, not 255")),
        arguments(named("the most testers, the builder among them", testers(200)), List.of()),
        // Refused for its length alone, before each of them is looked at
        arguments(
            named("one tester more", testers(201)),
            List.of("testers: at most 200, you among them, not 201")));
  }

  /** An e-mail of that many characters. */
  private static String emailOf(int characters) {
    String domain = "@example.com";
    return "e".repeat(characters - domain.length()) + domain;
  }

  /** That many testers, the builder first. */
  private static List<String> testers(int count) {
    return Stream.concat(
            Stream.of(GUEST),
            IntStream.range(1, count).mapToObj(i -> "tester-" + i + "@example.com"))
        .toList();
  }

  // What the loader refuses in a draft's document is refused before it is stored: a list stored
  // and then refused would keep its draft from running for as long as the row holds it.
  @ParameterizedTest
  @MethodSource("storedTesters")
  void givenTheTestersAsStored_whenChecked_thenWhatTheLoaderOrAPythonPodWouldRefuse(
      List<String> stored, List<String> expected) {
    // Arrange: the list as it would be stored

    // Act
    List<String> problems = BuildFormDTO.testerProblems(stored);

    // Assert
    assertThat(problems).isEqualTo(expected);
  }

  @Test
  void givenAForm_whenItsDefinitionIsAsked_thenItsModelPromptAndToolsAndNothingOfItsOwnBesides() {
    // Arrange: the form, with what a builder never sets left out

    // Act
    VersionFormDTO definition = FORM.toDefinition();

    // Assert: no handler and no model of its own; those are the opened version's and the airlock's
    assertThat(definition)
        .isEqualTo(
            new VersionFormDTO(
                "summer",
                "Summer contracts.",
                List.of(),
                List.of(),
                "granite",
                "You answer about summer contracts.",
                List.of("read_records"),
                List.of(),
                List.of(),
                null,
                null));
  }

  @Test
  void givenNoPrompt_whenItsDefinitionIsAsked_thenThePromptEveryVersionWithoutOneHas() {
    // Arrange: a document without a prompt is one the loader refuses
    BuildFormDTO form = FORM.withPrompt("  ");

    // Act
    VersionFormDTO definition = form.toDefinition();

    // Assert
    assertThat(definition.prompt()).isEqualTo(VersionFormDTO.DEFAULT_PROMPT);
  }

  @Test
  void givenTheJsonOfAForm_whenRead_thenSnakeCaseKeysAndWhatIsAbsentIsEmpty() {
    // Arrange: as the AIsolate UI sends it, a key the form does not know included
    String body =
        """
        {"airlock_id":" hr-assistant ","from":"v1","version":" summer ","llm":" granite ",
         "prompt":" Keep my spaces. ","tools":["read_records"],"state":"draft"}
        """;

    // Act
    BuildFormDTO form = JSON.readValue(body, BuildFormDTO.class);

    // Assert: the names are trimmed, the prompt is kept as written
    assertThat(form)
        .isEqualTo(
            new BuildFormDTO(
                "hr-assistant",
                "v1",
                "summer",
                "",
                "granite",
                " Keep my spaces. ",
                List.of("read_records"),
                List.of()));
  }
}
