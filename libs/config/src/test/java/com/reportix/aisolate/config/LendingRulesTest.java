package com.reportix.aisolate.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The block's rules against {@code conformance/cases/documents/lending.json}, which pins the
 * loader's sentences in both runtimes: the backend's airlock form refuses with these, so a sentence
 * that drifted from the loader's would tell a developer one thing in the AIsolate UI and another in
 * {@code aisolate validate}.
 */
class LendingRulesTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final YAMLMapper YAML = YAMLMapper.builder().build();
  private static final JsonNode FILE = read();

  /** The cases the loader refuses for the block; the others it reads, or refuses in parsing. */
  static Stream<Arguments> refusedBlocks() {
    return StreamSupport.stream(FILE.path("cases").spliterator(), false)
        .filter(c -> c.path("expect").has("problems"))
        .map(c -> arguments(named(c.path("id").asString(), c)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("refusedBlocks")
  void givenALendingBlock_whenChecked_thenTheLoadersWordsWithoutItsPrefix(JsonNode c) {
    // Arrange: the block as the loader reads it, from the airlock's text with the case's appended
    String file = FILE.path("airlock").asString();
    JsonNode airlock =
        YAML.readTree(FILE.path("base").path(file).asString() + c.path("lending").asString());
    String id = airlock.path("metadata").path("name").asString();
    AirlockDocument.Lending lending =
        YAML.treeToValue(airlock.path("spec").path("lending"), AirlockDocument.Lending.class);
    String prefix = file + ": Airlock " + id + ": spec.";
    // A line without the prefix is kept whole, so it fails the comparison rather than passing it
    List<String> expected =
        c.path("expect")
            .path("problems")
            .valueStream()
            .map(JsonNode::asString)
            .map(line -> line.startsWith(prefix) ? line.substring(prefix.length()) : line)
            .toList();

    // Act
    List<String> problems = LendingRules.problems(id, lending);

    // Assert: in order, though the file compares them as a set: it lists them in the loader's order
    assertThat(problems).containsExactlyElementsOf(expected);
  }

  @Test
  void givenNoBlock_whenChecked_thenNothing() {
    // Arrange: every airlock written before the block has none
    AirlockDocument.Lending lending = null;

    // Act
    List<String> problems = LendingRules.problems("hr", lending);

    // Assert
    assertThat(problems).isEmpty();
  }

  private static JsonNode read() {
    String dir = System.getProperty("aisolate.conformance.dir");
    if (dir == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return JSON.readTree(Path.of(dir, "documents", "lending.json").toFile());
  }
}
