package com.reportix.aisolate.config.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.config.Configuration;
import com.reportix.aisolate.config.ConfigurationException;
import com.reportix.aisolate.config.ConfigurationLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/documents/draft.json}: whether an AirlockVersion is a draft and who its
 * testers are, or that the loader refuses it; shared with the Python loader.
 */
class DraftConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode FILE = read();

  @TempDir Path documents;

  static Stream<Arguments> cases() {
    return StreamSupport.stream(FILE.path("cases").spliterator(), false)
        .map(c -> arguments(named(c.path("id").asString(), c)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenVersionWithTheDraftBlockOfTheCase_whenLoaded_thenItsTestersOrItsRefusal(JsonNode c)
      throws IOException {
    // Arrange: the block as it stands in the document, appended to the version's text; no block,
    // no draft
    String version = FILE.path("version").asString();
    for (Map.Entry<String, JsonNode> file : FILE.path("base").properties()) {
      String text = file.getValue().asString();
      if (file.getKey().equals(version) && !c.path("draft").isNull()) {
        text += c.path("draft").asString();
      }
      Files.writeString(documents.resolve(file.getKey()), text);
    }
    Configuration[] loaded = new Configuration[1];

    // Act
    Throwable thrown = catchThrowable(() -> loaded[0] = ConfigurationLoader.load(documents));

    // Assert
    JsonNode expect = c.path("expect");
    if (expect.has("testers")) {
      assertThat(thrown).isNull();
      List<String> testers = loaded[0].airlockVersions().get("hr-v1").spec().draftTesters();
      // Null is a version that is no draft; an empty list is a draft nobody can ask.
      if (expect.path("testers").isNull()) {
        assertThat(testers).isNull();
      } else {
        assertThat(testers).isEqualTo(strings(expect.path("testers")));
      }
    } else {
      assertThat(thrown).isInstanceOf(ConfigurationException.class);
      if (expect.has("problems")) {
        assertThat(((ConfigurationException) thrown).problems())
            .containsExactlyInAnyOrderElementsOf(strings(expect.path("problems")));
      } else {
        assertThat(expect.path("refused").asBoolean()).isTrue();
      }
    }
  }

  private static List<String> strings(JsonNode array) {
    return array.valueStream().map(JsonNode::asString).toList();
  }

  private static JsonNode read() {
    String dir = System.getProperty("aisolate.conformance.dir");
    if (dir == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(dir, "documents", "draft.json").toFile());
  }
}
