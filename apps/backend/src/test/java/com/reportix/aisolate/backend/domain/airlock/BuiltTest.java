package com.reportix.aisolate.backend.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Built;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

class BuiltTest {

  private static final String GONE = "the tool read_records is gone";

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {
        "DRAFT, -, true",
        "AWAITING_APPROVAL, -, true",
        "PUBLISHED, -, true",
        "STOPPED, -, false",
        "WITHDRAWN, -, false",
        "DRAFT, " + GONE + ", false",
        "AWAITING_APPROVAL, " + GONE + ", false",
        "PUBLISHED, " + GONE + ", false",
        "STOPPED, " + GONE + ", false",
        "WITHDRAWN, " + GONE + ", false"
      })
  void givenAStateAndWhyItIsInvalid_whenAskedWhetherItRuns_thenOnlyAFittingOneNotStoppedOrWithdrawn(
      Built.State state, String invalidReason, boolean runs) {
    // Arrange
    Built built = built(state, invalidReason);

    // Act
    boolean answer = built.runs();

    // Assert
    assertThat(answer).isEqualTo(runs);
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {
        "DRAFT, -, true",
        "AWAITING_APPROVAL, -, true",
        "PUBLISHED, -, false",
        "STOPPED, -, false",
        "WITHDRAWN, -, false",
        // Invalid, it runs nothing and is a draft still: its builder repairs it by saving
        "DRAFT, " + GONE + ", true",
        "AWAITING_APPROVAL, " + GONE + ", true"
      })
  void givenAState_whenAskedWhetherItIsADraft_thenADraftAndARequestThatWaits(
      Built.State state, String invalidReason, boolean draft) {
    // Arrange
    Built built = built(state, invalidReason);

    // Act
    boolean answer = built.isDraft();

    // Assert
    assertThat(answer).isEqualTo(draft);
  }

  @ParameterizedTest
  @CsvSource({
    "DRAFT, draft",
    "AWAITING_APPROVAL, awaiting_approval",
    "PUBLISHED, published",
    "STOPPED, stopped",
    "WITHDRAWN, withdrawn"
  })
  void givenAState_whenStoredOrWrittenAsJson_thenTheDesignsWord(Built.State state, String word) {
    // Arrange
    JsonMapper json = JsonMapper.builder().build();

    // Act
    String stored = state.stored();
    String written = json.writeValueAsString(state);

    // Assert
    assertThat(stored).isEqualTo(word);
    assertThat(written).isEqualTo('"' + word + '"');
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {
        "draft, DRAFT",
        "awaiting_approval, AWAITING_APPROVAL",
        "published, PUBLISHED",
        "stopped, STOPPED",
        "withdrawn, WITHDRAWN",
        // Only the design's word names a state: no constant's name, no other case, nothing around
        // it
        "DRAFT, -",
        "Draft, -",
        "awaiting-approval, -",
        "' draft', -",
        "invalid, -",
        "'', -",
        "-, -"
      })
  void givenAWord_whenReadAsAState_thenTheStateTheDesignCallsSoOrNone(
      String word, Built.State expected) {
    // Arrange: the word, as a request or a row holds it

    // Act
    Optional<Built.State> state = Built.State.of(word);

    // Assert
    assertThat(state).isEqualTo(Optional.ofNullable(expected));
  }

  private static Built built(Built.State state, String invalidReason) {
    return new Built("v1", "guest@example.com", state, null, invalidReason, null, null, null);
  }
}
