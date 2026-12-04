package com.reportix.aisolate.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** How a version's document says whether it is a draft, and to whom, and how discovery reads it. */
class AirlockVersionDocumentTest {

  @Test
  void givenVersionThatIsNoDraft_whenItsDraftTestersAreRead_thenNull() {
    // Arrange
    AirlockVersionDocument.Spec spec = spec(null);

    // Act
    List<String> testers = spec.draftTesters();

    // Assert: null is what tells admission to ask no more than the airlock does
    assertThat(testers).isNull();
  }

  static Stream<List<String>> testerLists() {
    // The first is a draft nobody can ask: still a draft, so an empty list, never null
    return Stream.of(List.of(), List.of("eric@example.com", "nora@example.com"));
  }

  @ParameterizedTest
  @MethodSource("testerLists")
  void givenDraft_whenItsDraftTestersAreRead_thenItsList(List<String> testers) {
    // Arrange
    AirlockVersionDocument.Spec spec = spec(new AirlockVersionDocument.Draft(testers));

    // Act
    List<String> read = spec.draftTesters();

    // Assert
    assertThat(read).isNotNull().isEqualTo(testers);
  }

  @Test
  void givenDraftWithoutItsList_whenItsDraftTestersAreRead_thenRefusedNotReadAsNoDraft() {
    // Arrange: the loader refuses such a document; one built past it must not open the draft
    AirlockVersionDocument.Spec spec = spec(new AirlockVersionDocument.Draft(null));

    // Act
    Throwable thrown = catchThrowable(spec::draftTesters);

    // Assert
    assertThat(thrown)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("hr-assistant/v1: spec.draft.testers is required");
  }

  @Test
  void givenDraftWithoutItsListPastTheLoader_whenDiscovered_thenRefusedNotListedAsNoDraft() {
    // Arrange: listed without testers, the draft would be shown to everyone its airlock admits
    Configuration loaded = ConfigurationLoader.load(Path.of("src/test/resources/documents"));
    Map<String, AirlockVersionDocument> versions = new LinkedHashMap<>(loaded.airlockVersions());
    versions.put(
        "hr-assistant-v1",
        new AirlockVersionDocument(
            new Metadata("hr-assistant-v1"), spec(new AirlockVersionDocument.Draft(null))));
    Configuration broken =
        new Configuration(
            loaded.revision(), loaded.global(), loaded.spaces(), loaded.airlocks(), versions);

    // Act
    Throwable thrown = catchThrowable(() -> DiscoveredAirlock.of(broken));

    // Assert
    assertThat(thrown)
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("hr-assistant/v1: spec.draft.testers is required");
  }

  private static AirlockVersionDocument.Spec spec(AirlockVersionDocument.Draft draft) {
    return new AirlockVersionDocument.Spec(
        "hr-assistant", "v1", null, null, "qwen", "You answer.", null, null, null, null, draft);
  }
}
