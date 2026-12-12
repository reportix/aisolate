package com.reportix.aisolate.airlock.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * conformance/cases/lending/outside-passages.json: a connector's passages as the asking pod reads
 * them.
 */
class OutsidePassagesConformanceTest {

  /** As every conformance runner reads its file: exact decimals. */
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  static Stream<Arguments> cases() {
    String dir = System.getProperty("aisolate.conformance.dir");
    if (dir == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    List<Arguments> cases = new ArrayList<>();
    for (JsonNode c :
        JSON.readTree(Path.of(dir, "lending", "outside-passages.json").toFile()).path("cases")) {
      cases.add(arguments(named(c.path("id").asString(), c)));
    }
    return cases.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenAConnectorsResult_whenReadAsPassages_thenItIsReadInItsOneFormOrNotAtAll(JsonNode c) {
    // Arrange
    String text = c.path("text").asString();

    // Act
    OutsidePassages read = OutsidePassages.read(text);

    // Assert
    JsonNode expect = c.path("expect");
    if (!expect.path("readable").booleanValue()) {
      assertThat(read).isNull();
      return;
    }
    assertThat(read).isNotNull();
    // Each passage checked as it is held, not as it is typed: erasure lets a List<String> hold what
    // is no text, which the model would then be shown as a passage
    assertThat(read.passages())
        .allSatisfy(passage -> assertThat(passage).isInstanceOf(String.class));
    if (expect.has("more")) {
      assertThat(read.more()).isEqualTo(expect.path("more").booleanValue());
    }
    if (expect.has("passages")) {
      assertThat(read.passages()).hasSize(expect.path("passages").intValue());
    }
  }
}
