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

/** conformance/cases/lending/outside-rows.json: a connector's result as the asking pod reads it. */
class OutsideRowsConformanceTest {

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
        JSON.readTree(Path.of(dir, "lending", "outside-rows.json").toFile()).path("cases")) {
      cases.add(arguments(named(c.path("id").asString(), c)));
    }
    return cases.stream();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void givenAConnectorsResult_whenRead_thenItIsReadInItsOneFormOrNotAtAll(JsonNode c) {
    // Arrange
    String text = c.path("text").asString();

    // Act
    OutsideRows read = OutsideRows.read(text);

    // Assert
    JsonNode expect = c.path("expect");
    if (!expect.path("readable").booleanValue()) {
      assertThat(read).isNull();
      return;
    }
    assertThat(read).isNotNull();
    // The rows the evidence holds, not only those the form was checked on: a member given twice
    // must be read as one value by both, or a row checked clean could arrive holding self
    assertThat(read.evidence().rows())
        .allSatisfy(row -> assertThat(row).doesNotContainKeys("self", "row"));
    if (expect.has("more")) {
      assertThat(read.more()).isEqualTo(expect.path("more").booleanValue());
    }
    if (expect.has("row_count")) {
      assertThat(read.evidence().rowCount()).isEqualTo(expect.path("row_count").intValue());
      assertThat(read.evidence().rows()).hasSize(expect.path("row_count").intValue());
    }
  }
}
