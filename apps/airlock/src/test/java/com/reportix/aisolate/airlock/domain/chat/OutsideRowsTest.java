package com.reportix.aisolate.airlock.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.connector.ConnectorResults;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A connector's result as the asking pod reads it (design 5.6, 6.2): what a connector writes for
 * rows is read as written, anything else it writes is not rows, and the conformance file's texts
 * are the connector's own.
 */
class OutsideRowsTest {

  /**
   * A tool server's answer as {@code ConnectorResults}' callers read it: decimals as written, so
   * {@code 78000.00} stays {@code 78000.00}.
   */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private static final String TOOL = "search_minutes";

  private static final String TOOL_SERVER = "archive";

  @Test
  void givenWhatAConnectorWritesForRows_whenRead_thenItIsReadableAsWritten() {
    // Arrange: two records, and 101, as a tool server would answer them
    ConnectorResults.Rows two =
        (ConnectorResults.Rows) ConnectorResults.convert(TOOL, TOOL_SERVER, records(2));
    ConnectorResults.Rows cut =
        (ConnectorResults.Rows) ConnectorResults.convert(TOOL, TOOL_SERVER, records(101));

    // Act
    OutsideRows readTwo = OutsideRows.read(two.text());
    OutsideRows readCut = OutsideRows.read(cut.text());
    OutsideRows readEmpty = OutsideRows.read(ConnectorResults.empty(TOOL, TOOL_SERVER));

    // Assert: the same rows, and the cut said
    assertThat(readTwo.more()).isFalse();
    assertThat(RowsHash.of(readTwo.evidence().rows())).isEqualTo(two.rowsHash());
    assertThat(readCut.more()).isTrue();
    assertThat(readCut.evidence().rows()).hasSize(ConnectorResults.MAX_ROWS);
    assertThat(readEmpty.evidence().rows()).isEmpty();
  }

  @Test
  void givenADecimalWithItsTrailingZeros_whenRead_thenItIsKeptAsWritten() {
    // Arrange: the model is shown the value, and a figure written in, as the connector wrote it
    String text =
        ((ConnectorResults.Rows) ConnectorResults.convert(TOOL, TOOL_SERVER, minutes())).text();

    // Act
    OutsideRows read = OutsideRows.read(text);

    // Assert
    assertThat(read.evidence().rows().getFirst().get("amount"))
        .isEqualTo(new BigDecimal("78000.00"));
  }

  @Test
  void givenWhatAConnectorWritesForPassages_whenRead_thenItIsNotRows() {
    // Arrange
    ConnectorResults.Passages passages =
        (ConnectorResults.Passages)
            ConnectorResults.convert(TOOL, TOOL_SERVER, text("The board met."));

    // Act
    OutsideRows read = OutsideRows.read(passages.text());

    // Assert: no rows; a connector's passages are OutsidePassages' to read
    assertThat(read).isNull();
  }

  @Test
  void givenNoText_whenRead_thenItIsNotRows() {
    // Act
    OutsideRows read = OutsideRows.read(null);

    // Assert
    assertThat(read).isNull();
  }

  static Stream<Arguments> theConnectorsOwnTexts() {
    return Stream.of(
        arguments(
            "a-connectors-rows",
            ((ConnectorResults.Rows) ConnectorResults.convert(TOOL, TOOL_SERVER, minutes()))
                .text()),
        arguments("a-connectors-empty-result", ConnectorResults.empty(TOOL, TOOL_SERVER)),
        arguments(
            "passages",
            ((ConnectorResults.Passages)
                    ConnectorResults.convert(
                        TOOL,
                        TOOL_SERVER,
                        text(
                            "Board 2025-03: the budget was approved.",
                            "Board 2025-06: the hiring plan was approved.")))
                .text()));
  }

  /**
   * The conformance file's base text is the connector's own, so the cases, each the base with one
   * change, test what a connector sends; and so are its empty result's and its passages'.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("theConnectorsOwnTexts")
  void givenACaseWhoseTextIsAConnectorsOwn_whenTheConnectorWritesTheSameResult_thenItIsItsText(
      String id, String written) {
    // Act
    String text = caseText(id);

    // Assert
    assertThat(text).isEqualTo(written);
  }

  /**
   * A {@code CallToolResult} of n records, {@code {"minutes": [{"minute": 1}, …]}}, its structured
   * content serialised in a text block too, as the protocol has a server send it.
   */
  private static JsonNode records(int n) {
    ObjectNode structured = JSON.createObjectNode();
    ArrayNode minutes = structured.putArray("minutes");
    for (int minute = 1; minute <= n; minute++) {
      minutes.addObject().put("minute", minute);
    }
    ObjectNode result = (ObjectNode) text(JSON.writeValueAsString(structured));
    result.set("structuredContent", structured);
    return result;
  }

  /** A {@code CallToolResult} whose content is these text blocks, in order, and nothing else. */
  private static JsonNode text(String... texts) {
    ObjectNode result = JSON.createObjectNode();
    ArrayNode content = result.putArray("content");
    for (String text : texts) {
      content.addObject().put("type", "text").put("text", text);
    }
    return result;
  }

  /** The two records of the conformance file's base text, as a tool server sends them. */
  private static JsonNode minutes() {
    return JSON.readTree(
        """
        {"content":[{"type":"text","text":"{\\"minutes\\":[{\\"meeting\\":\\"Board 2025-03\\",\\"amount\\":78000.00},{\\"meeting\\":\\"Board 2025-06\\",\\"amount\\":41000}]}"}],
         "structuredContent":{"minutes":[{"meeting":"Board 2025-03","amount":78000.00},
                                         {"meeting":"Board 2025-06","amount":41000}]}}\
        """);
  }

  /** The text of a case of conformance/cases/lending/outside-rows.json. */
  private static String caseText(String id) {
    String dir = System.getProperty("aisolate.conformance.dir");
    if (dir == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    for (JsonNode c :
        JSON.readTree(Path.of(dir, "lending", "outside-rows.json").toFile()).path("cases")) {
      if (id.equals(c.path("id").asString())) {
        return c.path("text").asString();
      }
    }
    throw new IllegalStateException("no case " + id);
  }
}
