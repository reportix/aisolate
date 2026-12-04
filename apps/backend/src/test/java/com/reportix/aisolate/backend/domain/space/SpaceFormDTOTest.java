package com.reportix.aisolate.backend.domain.space;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.domain.airlock.DataSourceFormDTO;
import com.reportix.aisolate.backend.domain.airlock.LlmFormDTO;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SpaceFormDTOTest {

  // By code point, not as a character: an editor that normalises the file would write the Kelvin
  // sign as the K it must not be taken for.
  private static final String KELVIN_SIGN = Character.toString(0x212A);

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "' '                | ceo  | developers: must not contain a blank e-mail",
        "nora               | ceo  | developers: nora is no e-mail",
        "JASMINE@example.com | ceo  | developers: lists jasmine@example.com twice",
        "nora@example.com   | ' ceo' | roles: \" ceo\" has a space in it",
        "nora@example.com   | *    | roles: * is no role: list each role; only callers take * for"
            + " any"
      })
  void givenBadDeveloperOrRole_whenValidate_thenExactlyItsError(
      String developer, String role, String error) {
    // Arrange: a developer is an e-mail compared without case; a role is matched exactly
    SpaceFormDTO form =
        new SpaceFormDTO(
            "hr-space",
            "HR",
            null,
            List.of("jasmine@example.com", developer),
            null,
            List.of(role),
            null,
            null);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).containsExactly(error);
  }

  @Test
  void givenABuilderThatIsNoEmail_whenValidated_thenRefused() {
    // Arrange: a builder is named by e-mail, as a developer is
    SpaceFormDTO form = form(List.of("guest@example.com", "eric"));

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).containsExactly("builders: eric is no e-mail");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "' '               | builders: must not contain a blank e-mail",
        "GUEST@example.com | builders: lists guest@example.com twice"
      })
  void givenABuilderBlankOrListedTwice_whenValidated_thenExactlyItsError(
      String builder, String error) {
    // Arrange
    SpaceFormDTO form = form(List.of("guest@example.com", builder));

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).containsExactly(error);
  }

  @Test
  void givenAPersonOnBothLists_whenValidated_thenNoError() {
    // Arrange: such a person is the space's developer; the form need not choose for them
    SpaceFormDTO form =
        new SpaceFormDTO(
            "hr-space",
            "HR",
            null,
            List.of("jasmine@example.com"),
            List.of("jasmine@example.com"),
            List.of("ceo"),
            null,
            null);

    // Act
    List<String> errors = form.validate();

    // Assert
    assertThat(errors).isEmpty();
  }

  @Test
  void givenBuildersAsTyped_whenFormRead_thenUnpaddedWithTheLettersAToZAloneLowerCased() {
    // Arrange: what the row keeps is what the token's e-mail is compared with, folded alike
    String kelvin = "eri" + KELVIN_SIGN + "@example.com";

    // Act
    SpaceFormDTO form = form(List.of(" Guest@Example.COM ", kelvin));

    // Assert: the Kelvin sign is no k, so that entry is nobody's e-mail but its own
    assertThat(form.builders()).containsExactly("guest@example.com", kelvin);
  }

  @Test
  void givenAFormThatNamesNoBuilders_whenValidated_thenNoErrorAndTheListIsAbsent() {
    // Arrange: a request written before spaces had builders
    SpaceFormDTO form = form(null);

    // Act
    List<String> errors = form.validate();

    // Assert: absent, not empty, so that a save can tell the two apart
    assertThat(errors).isEmpty();
    assertThat(form.builders()).isNull();
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "absent",
      value = {
        // the form's builders | the stored ones | what the save keeps
        "absent            | guest@example.com | guest@example.com",
        "''                | guest@example.com | ''",
        "eric@example.com  | guest@example.com | eric@example.com"
      },
      delimiter = '|')
  void givenStoredBuilders_whenTheFormTakesThemIfAbsent_thenOnlyAnAbsentListIsReplaced(
      String submitted, String stored, String kept) {
    // Arrange
    SpaceFormDTO form = form(list(submitted));

    // Act
    SpaceFormDTO filled = form.withBuildersIfAbsent(list(stored));

    // Assert: an empty list is the admin's choice of no builder and stays
    assertThat(filled.builders()).isEqualTo(list(kept));
    assertThat(filled).usingRecursiveComparison().ignoringFields("builders").isEqualTo(form);
  }

  @Test
  void givenBrokenRows_whenValidate_thenTheRowErrorsComeBackPrefixed() {
    // Arrange: everything else on the form is valid, so only the delegated rows can fail
    SpaceFormDTO form =
        new SpaceFormDTO(
            "hr-space",
            "HR",
            null,
            List.of("jasmine@example.com"),
            List.of("guest@example.com"),
            List.of("ceo"),
            List.of(
                new LlmFormDTO(
                    "granite",
                    "mistral",
                    "http://ollama:11434",
                    "granite4.1:8b",
                    null,
                    null,
                    null,
                    null)),
            List.of(
                new DataSourceFormDTO("acme_hr", "jdbc:postgresql://db/hr", null, "reader", null)));

    // Act
    List<String> errors = form.validate();

    // Assert: one error each from the row validators, prefixed with their place; what the rows
    // say is the row tests'
    assertThat(errors)
        .satisfiesExactly(
            llm -> assertThat(llm).startsWith("llms[0]."),
            dataSource -> assertThat(dataSource).startsWith("data_sources[0]."));
  }

  /** A valid form of hr-space with these builders; null for a form that names none. */
  private static SpaceFormDTO form(List<String> builders) {
    return new SpaceFormDTO(
        "hr-space",
        "HR",
        null,
        List.of("jasmine@example.com"),
        builders,
        List.of("ceo"),
        null,
        null);
  }

  /** A cell of the table as a list: null for an absent one, none for an empty one. */
  private static List<String> list(String cell) {
    return cell == null ? null : cell.isEmpty() ? List.of() : List.of(cell);
  }
}
