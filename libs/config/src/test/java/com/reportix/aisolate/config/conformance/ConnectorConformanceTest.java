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
 * {@code conformance/cases/documents/connector.json}: whether an AirlockVersion is a connector, the
 * tool server it names and the tools it offers, or that the loader refuses it; shared with the
 * Python loader.
 */
class ConnectorConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode FILE = read();

  @TempDir Path documents;

  static Stream<Arguments> cases() {
    return StreamSupport.stream(FILE.path("cases").spliterator(), false)
        .map(c -> arguments(named(c.path("id").asString(), c)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenAVersionWithTheFragmentOfTheCase_whenLoaded_thenItsConnectorOrItsRefusal(JsonNode c)
      throws IOException {
    // Arrange: the fragment as it stands in the document, appended to the version's text
    String version = FILE.path("version").asString();
    for (Map.Entry<String, JsonNode> file : FILE.path("base").properties()) {
      String text = file.getValue().asString();
      if (file.getKey().equals(version)) {
        text += c.path("fragment").asString();
      }
      Files.writeString(documents.resolve(file.getKey()), text);
    }
    Configuration[] loaded = new Configuration[1];

    // Act
    Throwable thrown = catchThrowable(() -> loaded[0] = ConfigurationLoader.load(documents));

    // Assert
    JsonNode expect = c.path("expect");
    if (expect.has("connector")) {
      assertThat(thrown).isNull();
      // Compared as JSON, as the Python runner compares its own reading: a component added to the
      // block without its case fails here. Null is a chat version.
      JsonNode spec = JSON.valueToTree(loaded[0].airlockVersions().get("archive-v1").spec());
      assertThat(spec.path("connector")).isEqualTo(expect.path("connector"));
      assertThat(spec.path("tools")).isEqualTo(expect.path("tools"));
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
    return JSON.readTree(Path.of(dir, "documents", "connector.json").toFile());
  }
}
