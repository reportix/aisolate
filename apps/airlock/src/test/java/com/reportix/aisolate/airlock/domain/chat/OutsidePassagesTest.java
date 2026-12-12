package com.reportix.aisolate.airlock.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.airlock.domain.connector.ConnectorResults;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * A connector's passages as the asking pod reads them (design 5.6, 6.1): what a connector writes
 * for passages is read as written, and hashed as the connector hashed it; what it writes for rows
 * is not passages; and the conformance file's base text is the connector's own.
 */
class OutsidePassagesTest {

  /** A tool server's answer as {@code ConnectorResults}' callers read it: decimals as written. */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private static final String TOOL = "search_minutes";

  private static final String TOOL_SERVER = "archive";

  @Test
  void givenTheConnectorsOwnPassages_whenRead_thenItsTextsInOrderAndTheConnectorsHash() {
    // Arrange: what ConnectorResults writes for two text blocks of archive's search_minutes
    ConnectorResults.Passages written = twoPassages();

    // Act
    OutsidePassages read = OutsidePassages.read(written.text());

    // Assert: the asking side's hash of what it read is the one the connector's line holds
    assertThat(read.entity()).isEqualTo(TOOL);
    assertThat(read.dataSource()).isEqualTo(TOOL_SERVER);
    assertThat(read.passages())
        .containsExactly("The board met on 3 March 2025.", "Travel was discussed and approved.");
    assertThat(read.more()).isFalse();
    assertThat(RowsHash.ofPassages(read.passages())).isEqualTo(written.rowsHash());
  }

  @Test
  void givenEachFormOfTheConnector_whenReadAsTheOther_thenRefused() {
    // Arrange: one record, which the connector writes as rows (its content, which the protocol
    // requires, empty); two text blocks, which it writes as passages
    JsonNode server =
        JSON.readTree(
            "{\"content\":[],"
                + "\"structuredContent\":{\"minutes\":[{\"meeting\":\"Board 2025-03\"}]}}");
    String rowsText =
        ((ConnectorResults.Rows) ConnectorResults.convert(TOOL, TOOL_SERVER, server)).text();
    String passagesText = twoPassages().text();

    // Act
    OutsidePassages rowsAsPassages = OutsidePassages.read(rowsText);
    OutsideRows passagesAsRows = OutsideRows.read(passagesText);

    // Assert: no text is both, so a result is never shown the model in two forms
    assertThat(rowsAsPassages).isNull();
    assertThat(passagesAsRows).isNull();
  }

  @Test
  void givenPassagesRead_whenPrinted_thenTheirCountsAloneAndNoText() {
    // Arrange
    OutsidePassages read = OutsidePassages.read(twoPassages().text());

    // Act
    String printed = read.toString();

    // Assert: a log line or a message that prints it never carries the lender's text
    assertThat(printed)
        .isEqualTo("OutsidePassages[passages=2, more=false]")
        .doesNotContain("The board met on 3 March 2025.", "Travel was discussed and approved.");
  }

  @Test
  void givenNoText_whenRead_thenItIsNotPassages() {
    // Act
    OutsidePassages read = OutsidePassages.read(null);

    // Assert
    assertThat(read).isNull();
  }

  /**
   * The conformance file's base text is the connector's own, so the cases, each the base with one
   * change, test what a connector sends.
   */
  @Test
  void givenTheBaseCase_whenTheConnectorWritesTheSameResult_thenItIsItsText() {
    // Arrange
    String written = twoPassages().text();

    // Act
    String text = caseText("a-connectors-passages");

    // Assert
    assertThat(text).isEqualTo(written);
  }

  /** What the connector writes for archive's two text blocks: the conformance file's base. */
  private static ConnectorResults.Passages twoPassages() {
    JsonNode server =
        JSON.readTree(
            "{\"content\":[{\"type\":\"text\",\"text\":\"The board met on 3 March 2025.\"},"
                + "{\"type\":\"text\",\"text\":\"Travel was discussed and approved.\"}]}");
    return (ConnectorResults.Passages) ConnectorResults.convert(TOOL, TOOL_SERVER, server);
  }

  /** The text of a case of conformance/cases/lending/outside-passages.json. */
  private static String caseText(String id) {
    String dir = System.getProperty("aisolate.conformance.dir");
    if (dir == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    for (JsonNode c :
        JSON.readTree(Path.of(dir, "lending", "outside-passages.json").toFile()).path("cases")) {
      if (id.equals(c.path("id").asString())) {
        return c.path("text").asString();
      }
    }
    throw new IllegalStateException("no case " + id);
  }
}
