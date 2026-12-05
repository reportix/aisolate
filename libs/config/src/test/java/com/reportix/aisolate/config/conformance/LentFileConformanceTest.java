package com.reportix.aisolate.config.conformance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.config.Lent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code conformance/cases/lending/lent-file.json}: the entry of a chat version's lent file that
 * holds a secret's hash, or none, as both of its pods read the file; shared with the Python reader.
 */
class LentFileConformanceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNode FILE = read();

  @TempDir Path dir;

  static Stream<Arguments> cases() {
    return StreamSupport.stream(FILE.path("cases").spliterator(), false)
        .map(c -> arguments(named(c.path("id").asString(), c)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenALentFileAndASecret_whenAsked_thenTheEntryThatHoldsItOrNone(JsonNode c)
      throws IOException {
    // Arrange: the case's text in the file's place, else the controller's; null is no file
    JsonNode text = c.has("file") ? c.path("file") : FILE.path("file");
    if (!text.isNull()) {
      Files.writeString(dir.resolve(Lent.FILE), text.asString());
    }
    String secret = c.path("secret").isNull() ? null : c.path("secret").asString();

    // Act
    Optional<Lent.Entry> holder = Lent.read(dir.toString()).holderOf(secret);

    // Assert
    JsonNode expected = c.path("expect").path("holder");
    if (expected.isNull()) {
      assertThat(holder).isEmpty();
    } else {
      assertThat(holder)
          .hasValueSatisfying(entry -> {
            assertThat(entry.space()).isEqualTo(expected.path("space").asString());
            assertThat(entry.airlock()).isEqualTo(expected.path("airlock").asString());
            assertThat(entry.tools()).isEqualTo(strings(expected.path("tools")));
          });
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
    return JSON.readTree(Path.of(dir, "lending", "lent-file.json").toFile());
  }
}
