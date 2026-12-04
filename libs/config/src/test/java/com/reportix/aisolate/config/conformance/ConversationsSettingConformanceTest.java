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
import java.util.LinkedHashMap;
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
 * {@code conformance/cases/conversations/setting.json}: whether an airlock keeps conversations, off
 * unless its document says so, and the loader's refusals; shared with the Python loader.
 */
class ConversationsSettingConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode FILE = read();

  @TempDir Path documents;

  static Stream<Arguments> cases() {
    return StreamSupport.stream(FILE.path("cases").spliterator(), false)
        .map(c -> arguments(named(c.path("id").asString(), c)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenAnAirlocksConversations_whenLoaded_thenWhetherItKeepsThemOrTheProblems(JsonNode c)
      throws IOException {
    // Arrange
    Map<String, JsonNode> files = new LinkedHashMap<>();
    FILE.path("base").properties().forEach(f -> files.put(f.getKey(), f.getValue()));
    c.path("files").properties().forEach(f -> files.put(f.getKey(), f.getValue()));
    for (Map.Entry<String, JsonNode> file : files.entrySet()) {
      Files.writeString(documents.resolve(file.getKey()), JSON.writeValueAsString(file.getValue()));
    }
    Configuration[] loaded = new Configuration[1];

    // Act
    Throwable thrown = catchThrowable(() -> loaded[0] = ConfigurationLoader.load(documents));

    // Assert
    JsonNode expect = c.path("expect");
    if (expect.has("keep")) {
      assertThat(thrown).isNull();
      assertThat(loaded[0].airlockOf("hr-v1").keepsConversations())
          .isEqualTo(expect.path("keep").booleanValue());
    } else if (expect.has("problems")) {
      assertThat(problemsOf(thrown))
          .containsExactlyInAnyOrderElementsOf(
              expect.path("problems").valueStream().map(JsonNode::asString).toList());
    } else {
      // The field's name only: Jackson's words for an unknown field are not the Python loader's.
      String field = expect.required("problem_naming").asString();
      assertThat(problemsOf(thrown)).filteredOn(problem -> problem.contains(field)).hasSize(1);
    }
  }

  private static List<String> problemsOf(Throwable thrown) {
    assertThat(thrown).isInstanceOf(ConfigurationException.class);
    return ((ConfigurationException) thrown).problems();
  }

  private static JsonNode read() {
    String dir = System.getProperty("aisolate.conformance.dir");
    if (dir == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(dir, "conversations", "setting.json").toFile());
  }
}
