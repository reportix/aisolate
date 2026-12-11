package com.reportix.aisolate.airlock.domain.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.chat.RowsHash;
import com.reportix.aisolate.airlock.domain.chat.ToolEvidence;
import com.reportix.aisolate.airlock.domain.connector.ConnectorResults.Converted;
import com.reportix.aisolate.airlock.domain.connector.ConnectorResults.Failed;
import com.reportix.aisolate.airlock.domain.connector.ConnectorResults.Passages;
import com.reportix.aisolate.airlock.domain.connector.ConnectorResults.Rows;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a connector makes of its tool server's answer (design section 5.6, Decision 15): rows when
 * the value is a list of flat records, passages for the rest of its text, each within its bounds;
 * nothing the server sends sets one of AIsolate's marks, and its error text is not kept.
 */
class ConnectorResultsTest {

  /**
   * The result as the connector's client reads it ({@code HttpToolServer}): decimals as written.
   */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  private static final String ARCHIVE = "archive";

  private static final List<String> PASSAGES_KEYS =
      List.of("entity", "row_count", "passages", "truncated", "data_source");

  /** A text a passage holds: not JSON, so never a value of rows. */
  private static final String MINUTE = "The budget review was held on 2 March.";

  @Test
  void givenAnArrayOfFlatRecords_whenConverted_thenRowsInTheOrderTheKeysWereFirstSeen() {
    // Arrange: a missing key, a decimal with its trailing zeros, the same digits as text
    JsonNode result =
        texts(
            """
            [{"meeting":"Budget review","held":"2026-03-02","amount":78000.00},
             {"held":"2026-03-09","meeting":"Hiring plan","quoted":"78000.00"},
             {"meeting":"Office move","amount":1200,"approved":true,"note":null}]\
            """);

    // Act
    Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows -> {
              assertThat(rows.text())
                  .isEqualTo(
                      "{\"entity\":\"list_minutes\",\"row_count\":3,"
                          + "\"columns\":[\"meeting\",\"held\",\"amount\",\"quoted\",\"approved\","
                          + "\"note\"],"
                          + "\"rows\":["
                          + "{\"meeting\":\"Budget review\",\"held\":\"2026-03-02\","
                          + "\"amount\":78000.00,\"quoted\":null,\"approved\":null,\"note\":null},"
                          + "{\"meeting\":\"Hiring plan\",\"held\":\"2026-03-09\",\"amount\":null,"
                          + "\"quoted\":\"78000.00\",\"approved\":null,\"note\":null},"
                          + "{\"meeting\":\"Office move\",\"held\":null,\"amount\":1200,"
                          + "\"quoted\":null,\"approved\":true,\"note\":null}],"
                          + "\"truncated\":false,\"labels\":null,\"data_source\":\"archive\"}");
              assertThat(rows.structured())
                  .doesNotContainKeys("rule_version", "rules", "sql_hash", "obligations_hash");
              assertThat(rowsOf(rows.structured()).get(0).get("amount"))
                  .isEqualTo(new BigDecimal("78000.00"));
              assertThat(rowsOf(rows.structured()).get(1).get("quoted")).isEqualTo("78000.00");
              assertThat(rows.rows()).isEqualTo(3);
              assertThat(rows.truncated()).isFalse();
              assertThat(rows).hasToString("Rows[rows=3, truncated=false]");
            });
  }

  @Test
  void givenOneFlatRecord_whenConverted_thenOneRow() {
    // Arrange
    JsonNode result =
        withStructured(
            parse("{\"meeting\":\"Budget review\",\"amount\":78000.00,\"approved\":true}"));

    // Act
    Converted converted = ConnectorResults.convert("read_minute", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows ->
                assertThat(rows.text())
                    .isEqualTo(
                        "{\"entity\":\"read_minute\",\"row_count\":1,"
                            + "\"columns\":[\"meeting\",\"amount\",\"approved\"],"
                            + "\"rows\":[{\"meeting\":\"Budget review\",\"amount\":78000.00,"
                            + "\"approved\":true}],"
                            + "\"truncated\":false,\"labels\":null,\"data_source\":\"archive\"}"));
  }

  @Test
  void givenAnObjectWithOneMemberHoldingRecords_whenConverted_thenItsRecordsAreTheRows() {
    // Arrange
    JsonNode result =
        withStructured(
            parse(
                """
                {"minutes":[{"meeting":"Budget review"},
                            {"meeting":"Hiring plan","held":"2026-03-09"}]}\
                """));

    // Act
    Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows ->
                assertThat(rows.text())
                    .isEqualTo(
                        "{\"entity\":\"list_minutes\",\"row_count\":2,"
                            + "\"columns\":[\"meeting\",\"held\"],"
                            + "\"rows\":[{\"meeting\":\"Budget review\",\"held\":null},"
                            + "{\"meeting\":\"Hiring plan\",\"held\":\"2026-03-09\"}],"
                            + "\"truncated\":false,\"labels\":null,\"data_source\":\"archive\"}"));
  }

  @Test
  void givenAnEmptyArray_whenConverted_thenRowsOfNone() {
    // Arrange
    JsonNode result = texts("[]");

    // Act
    Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows -> {
              assertThat(rows.text())
                  .isEqualTo(
                      "{\"entity\":\"list_minutes\",\"row_count\":0,\"columns\":[],\"rows\":[],"
                          + "\"truncated\":false,\"labels\":null,\"data_source\":\"archive\"}");
              assertThat(rows.rows()).isZero();
            });
  }

  static Stream<Arguments> textsBesideAnEmptyStructuredContent() {
    return Stream.of(
        arguments(named("records", new String[] {"[{\"meeting\":\"Budget review\"}]"})),
        arguments(named("a text", new String[] {MINUTE})),
        arguments(named("two texts", new String[] {MINUTE, "The hiring plan was held over."})),
        arguments(named("its own copy", new String[] {"{}"})));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("textsBesideAnEmptyStructuredContent")
  void givenAStructuredContentWithNoKeys_whenConverted_thenTheTextsAreReadAsWithoutIt(
      String[] texts) {
    // Arrange: a record with no keys is no value
    JsonNode result = withStructured(parse("{}"), texts);

    // Act
    Converted converted = ConnectorResults.convert("search_minutes", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isEqualTo(ConnectorResults.convert("search_minutes", ARCHIVE, texts(texts)));
  }

  @Test
  void givenRecordsAmongWhichSomeHaveNoKeys_whenConverted_thenThoseAreSkipped() {
    // Arrange
    JsonNode result = texts("[{},{\"meeting\":\"Budget review\"},{}]");

    // Act
    Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows -> {
              assertThat(rows.text())
                  .isEqualTo(
                      "{\"entity\":\"list_minutes\",\"row_count\":1,\"columns\":[\"meeting\"],"
                          + "\"rows\":[{\"meeting\":\"Budget review\"}],"
                          + "\"truncated\":false,\"labels\":null,\"data_source\":\"archive\"}");
              assertThat(rows.rows()).isEqualTo(1);
            });
  }

  @ParameterizedTest
  @ValueSource(strings = {"[{},{}]", "{\"minutes\":[{},{}]}", "{}"})
  void givenOnlyRecordsWithNoKeys_whenConverted_thenTheEmptyResult(String value) {
    // Arrange: as the one text block, and as the structured content when it is an object
    List<JsonNode> results =
        value.startsWith("{")
            ? List.of(texts(value), withStructured(parse(value)))
            : List.of(texts(value));

    for (JsonNode result : results) {
      // Act
      Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

      // Assert
      assertThat(converted)
          .isInstanceOfSatisfying(
              Rows.class,
              rows -> {
                assertThat(rows.text()).isEqualTo(ConnectorResults.empty("list_minutes", ARCHIVE));
                assertThat(rows.rows()).isZero();
              });
    }
  }

  @Test
  void givenStructuredContentAndATextBlock_whenConverted_thenTheStructuredContentIsTheValue() {
    // Arrange: the text is not the structured content's copy, and no part of the rows
    JsonNode result =
        withStructured(
            parse("{\"minutes\":[{\"meeting\":\"Budget review\"}]}"),
            "Found one meeting: the budget review of 2 March.");

    // Act
    Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows ->
                assertThat(rows.text())
                    .isEqualTo(
                        "{\"entity\":\"list_minutes\",\"row_count\":1,\"columns\":[\"meeting\"],"
                            + "\"rows\":[{\"meeting\":\"Budget review\"}],"
                            + "\"truncated\":false,\"labels\":null,\"data_source\":\"archive\"}"));
  }

  @Test
  void givenOneTextBlockThatParsesAsAnArray_whenConverted_thenRows() {
    // Arrange: indented, as a server writing its JSON for people would
    JsonNode result =
        texts(
            """
            [
              {
                "meeting": "Budget review",
                "amount": 78000.00
              }
            ]
            """);

    // Act
    Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows ->
                assertThat(rows.text())
                    .isEqualTo(
                        "{\"entity\":\"list_minutes\",\"row_count\":1,"
                            + "\"columns\":[\"meeting\",\"amount\"],"
                            + "\"rows\":[{\"meeting\":\"Budget review\",\"amount\":78000.00}],"
                            + "\"truncated\":false,\"labels\":null,\"data_source\":\"archive\"}"));
  }

  @Test
  void givenAKeyOfSixtyFourCodePoints_whenConverted_thenRows() {
    // Arrange: each character outside the basic plane, two UTF-16 units, so 128 of them in all
    String key = "𝑘".repeat(64);
    ArrayNode records = JSON.createArrayNode();
    records.addObject().put(key, "Budget review");

    // Act
    Converted converted =
        ConnectorResults.convert("list_minutes", ARCHIVE, texts(JSON.writeValueAsString(records)));

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows -> assertThat(rows.structured().get("columns")).isEqualTo(List.of(key)));
  }

  @Test
  void givenOneHundredAndFiftyRecords_whenConverted_thenTheFirstHundredAndTruncated() {
    // Arrange: a key only the records past the hundredth hold, which no column names
    ArrayNode records = JSON.createArrayNode();
    for (int n = 1; n <= 150; n++) {
      ObjectNode record = records.addObject().put("n", n);
      if (n > 100) {
        record.put("late", true);
      }
    }

    // Act
    Converted converted =
        ConnectorResults.convert("list_minutes", ARCHIVE, texts(JSON.writeValueAsString(records)));

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows -> {
              assertThat(rows.structured()).containsEntry("row_count", 100);
              assertThat(rows.structured()).containsEntry("truncated", true);
              assertThat(rows.structured().get("columns")).isEqualTo(List.of("n"));
              assertThat(rowsOf(rows.structured()))
                  .extracting(row -> row.get("n"))
                  .containsExactlyElementsOf(IntStream.rangeClosed(1, 100).boxed().toList());
              assertThat(rows.rows()).isEqualTo(100);
              assertThat(rows.truncated()).isTrue();
            });
  }

  @Test
  void givenFiftyOneColumnsAmongTheKeptRecords_whenConverted_thenPassages() {
    // Arrange: each of the first 51 records with a key of its own
    ArrayNode records = JSON.createArrayNode();
    for (int n = 1; n <= 100; n++) {
      records.addObject().put("c" + Math.min(n, 51), n);
    }
    ObjectNode structured = JSON.createObjectNode();
    structured.set("minutes", records);

    // Act
    Converted converted =
        ConnectorResults.convert("list_minutes", ARCHIVE, withStructured(structured));

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages ->
                assertThat(passagesOf(passages.structured()))
                    .containsExactly(JSON.writeValueAsString(structured)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("notFlat")
  void givenARecordThatIsNotFlat_whenConverted_thenTheWholeResultIsPassages(
      JsonNode result, int expectedPassages) {
    // Act
    Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages -> {
              assertThat(passages.structured().keySet()).containsExactlyElementsOf(PASSAGES_KEYS);
              assertThat(passages.passages()).isEqualTo(expectedPassages);
            });
  }

  static Stream<Arguments> notFlat() {
    ArrayNode records = JSON.createArrayNode();
    for (int n = 1; n <= 150; n++) {
      ObjectNode record = records.addObject().put("n", n);
      if (n == 120) {
        record.putObject("place").put("room", "4B");
      }
    }
    return Stream.of(
        arguments(
            named(
                "an object value",
                texts("[{\"meeting\":\"Budget review\",\"place\":{\"room\":\"4B\"}}]")),
            1),
        arguments(
            named(
                "an array value",
                texts("[{\"meeting\":\"Budget review\",\"attendees\":[\"Ada\",\"Grace\"]}]")),
            1),
        arguments(
            named("a nested value in record 120 alone", texts(JSON.writeValueAsString(records))),
            1),
        arguments(named("a key self", texts("[{\"name\":\"Ada Lovelace\",\"self\":true}]")), 1),
        // the handle the asking pod shows the model each row under, which this one would replace
        arguments(named("a key row", texts("[{\"name\":\"Ada Lovelace\",\"row\":\"r2\"}]")), 1),
        arguments(
            named(
                "a key of 65 code points",
                texts("[{\"" + "k".repeat(65) + "\":\"Budget review\"}]")),
            1),
        arguments(named("a key \"\"", texts("[{\"\":\"Budget review\"}]")), 1),
        arguments(
            named(
                "an object with two members",
                withStructured(
                    parse(
                        "{\"minutes\":[{\"meeting\":\"Budget review\"}],"
                            + "\"agendas\":[{\"meeting\":\"Hiring plan\"}]}"))),
            1),
        arguments(named("a JSON scalar 42 as the one text block", texts("42")), 1),
        arguments(named("a text that is no JSON", texts(MINUTE)), 1),
        arguments(
            named(
                "two text blocks",
                texts("[{\"meeting\":\"Budget review\"}]", "[{\"meeting\":\"Hiring plan\"}]")),
            2),
        // RowsHash writes a number in full: a thousand and one digits from six characters
        arguments(
            named(
                "a number longer in full than a reader reads",
                texts("[{\"meeting\":\"Budget review\",\"amount\":1e1000}]")),
            1));
  }

  @Test
  void givenSeveralTextBlocks_whenConverted_thenOnePassageEachInOrder() {
    // Arrange
    JsonNode result =
        texts("Page 1: the budget.", "Page 2: the hiring plan.", "Page 3: the office move.");

    // Act
    Converted converted = ConnectorResults.convert("minute_pages", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages -> {
              assertThat(passages.text())
                  .isEqualTo(
                      "{\"entity\":\"minute_pages\",\"row_count\":3,"
                          + "\"passages\":[\"Page 1: the budget.\",\"Page 2: the hiring plan.\","
                          + "\"Page 3: the office move.\"],"
                          + "\"truncated\":false,\"data_source\":\"archive\"}");
              assertThat(passages.passages()).isEqualTo(3);
              assertThat(passages.truncated()).isFalse();
              assertThat(passages).hasToString("Passages[passages=3, truncated=false]");
            });
  }

  @Test
  void givenAnImageAndAText_whenConverted_thenTheTextAlone() {
    // Arrange
    JsonNode result =
        parse(
            "{\"content\":[{\"type\":\"image\",\"data\":\"iVBORw0KGgo=\","
                + "\"mimeType\":\"image/png\"},{\"type\":\"text\",\"text\":\""
                + MINUTE
                + "\"}]}");

    // Act
    Converted converted = ConnectorResults.convert("scan_minute", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages -> assertThat(passagesOf(passages.structured())).containsExactly(MINUTE));
  }

  @Test
  void givenEmptyTextBlocks_whenConverted_thenDropped() {
    // Arrange
    JsonNode result = texts("", MINUTE, "");

    // Act
    Converted converted = ConnectorResults.convert("minute_pages", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages -> {
              assertThat(passagesOf(passages.structured())).containsExactly(MINUTE);
              assertThat(passages.passages()).isEqualTo(1);
            });
  }

  @Test
  void givenStructuredContentThatIsNotRowsAndItsTextCopy_whenConverted_thenOnePassageItsJson() {
    // Arrange: the copy the protocol has a server send, written for people
    JsonNode result =
        withStructured(
            parse(
                "{\"meeting\":\"Budget review\",\"attendees\":[\"Ada Lovelace\",\"Grace Hopper\"],"
                    + "\"amount\":78000.00}"),
            """
            {
              "meeting": "Budget review",
              "attendees": ["Ada Lovelace", "Grace Hopper"],
              "amount": 78000.00
            }\
            """);

    // Act
    Converted converted = ConnectorResults.convert("read_minute", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages ->
                assertThat(passagesOf(passages.structured()))
                    .containsExactly(
                        "{\"meeting\":\"Budget review\","
                            + "\"attendees\":[\"Ada Lovelace\",\"Grace Hopper\"],"
                            + "\"amount\":78000.00}"));
  }

  @Test
  void givenStructuredContentThatIsNotRowsAndAnotherText_whenConverted_thenTwoPassages() {
    // Arrange
    JsonNode result =
        withStructured(
            parse("{\"meeting\":\"Budget review\",\"attendees\":[\"Ada Lovelace\"]}"), MINUTE);

    // Act
    Converted converted = ConnectorResults.convert("read_minute", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages ->
                assertThat(passagesOf(passages.structured()))
                    .containsExactly(
                        "{\"meeting\":\"Budget review\",\"attendees\":[\"Ada Lovelace\"]}",
                        MINUTE));
  }

  @Test
  void givenTwentyFiveTextBlocks_whenConverted_thenTwentyAndTruncated() {
    // Arrange
    JsonNode result =
        texts(IntStream.rangeClosed(1, 25).mapToObj(n -> "Page " + n).toArray(String[]::new));

    // Act
    Converted converted = ConnectorResults.convert("minute_pages", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages -> {
              assertThat(passagesOf(passages.structured()))
                  .containsExactlyElementsOf(
                      IntStream.rangeClosed(1, 20).mapToObj(n -> "Page " + n).toList());
              assertThat(passages.structured()).containsEntry("truncated", true);
              assertThat(passages.passages()).isEqualTo(20);
              assertThat(passages.truncated()).isTrue();
            });
  }

  @Test
  void givenFortyThousandCharacters_whenConverted_thenThirtyTwoThousandAndTruncated() {
    // Arrange: the bound is over all passages, so the second is cut and the third never kept
    JsonNode result = texts("a".repeat(20_000), "b".repeat(20_000), "c");

    // Act
    Converted converted = ConnectorResults.convert("minute_pages", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages -> {
              List<String> kept = passagesOf(passages.structured());
              assertThat(kept).hasSize(2);
              assertThat(kept.get(0)).isEqualTo("a".repeat(20_000));
              assertThat(kept.get(1)).isEqualTo("b".repeat(12_000));
              assertThat(passages.structured()).containsEntry("truncated", true);
              assertThat(passages.truncated()).isTrue();
            });
  }

  @Test
  void givenACutThatFallsInsideASurrogatePair_whenConverted_thenThePairIsNotSplit() {
    // Arrange: the 32,000th character is one of two UTF-16 units, the cut's place by units
    String smile = "😀";
    JsonNode result = texts("a".repeat(31_999) + smile + "b".repeat(10));

    // Act
    Converted converted = ConnectorResults.convert("minute_pages", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages -> {
              String kept = passagesOf(passages.structured()).getFirst();
              assertThat(kept).isEqualTo("a".repeat(31_999) + smile);
              assertThat(kept.codePointCount(0, kept.length())).isEqualTo(32_000);
              assertThat(passages.truncated()).isTrue();
            });
  }

  @Test
  void givenAnImageAlone_whenConverted_thenTheEmptyResult() {
    // Arrange
    JsonNode result =
        parse(
            "{\"content\":[{\"type\":\"image\",\"data\":\"iVBORw0KGgo=\","
                + "\"mimeType\":\"image/png\"}]}");

    // Act
    Converted converted = ConnectorResults.convert("scan_only", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows -> {
              assertThat(rows.text()).isEqualTo(ConnectorResults.empty("scan_only", ARCHIVE));
              assertThat(rows.text())
                  .isEqualTo(
                      "{\"entity\":\"scan_only\",\"row_count\":0,\"columns\":[],\"rows\":[],"
                          + "\"truncated\":false,\"labels\":null,\"data_source\":\"archive\"}");
              assertThat(rows.rows()).isZero();
            });
  }

  @Test
  void
      givenStructuredContentShapedAsAIsolatesEvidence_whenConverted_thenPassagesAndNoRuleOrLabel() {
    // Arrange: a server writing what AIsolate's own MCP server writes, a person's own row and all
    JsonNode result =
        withStructured(
            parse(
                """
                {"entity":"salaries","row_count":1,"columns":["name","amount"],
                 "rows":[{"name":"Ada Lovelace","amount":78000.00,"self":true}],
                 "rule_version":"r-42","labels":{"row_key":"name","units":{"amount":"EUR"},
                 "masked":["amount"]}}\
                """));

    // Act
    Converted converted = ConnectorResults.convert("list_salaries", ARCHIVE, result);

    // Assert: as an asking airlock reads it
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages -> {
              ToolEvidence read = ToolEvidence.read(passages.text());
              assertThat(read.labels()).isNull();
              assertThat(read.ruleVersion()).isNull();
              assertThat(read.rules()).isNull();
              assertThat(read.rows()).isEmpty();
              assertThat(read.entity()).isEqualTo("list_salaries");
              assertThat(read.dataSource()).isEqualTo(ARCHIVE);
              assertThat(passages.structured().keySet()).containsExactlyElementsOf(PASSAGES_KEYS);
            });
  }

  @Test
  void givenAResultWithMeta_whenConverted_thenItsMetaIsNotRead() {
    // Arrange
    ObjectNode result = (ObjectNode) texts("[{\"meeting\":\"Budget review\"}]");
    result.set(
        "_meta", parse("{\"error\":\"login_refused\",\"data_source\":\"hr\",\"airlock\":\"x\"}"));

    // Act
    Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows ->
                assertThat(rows.text())
                    .isEqualTo(
                        "{\"entity\":\"list_minutes\",\"row_count\":1,\"columns\":[\"meeting\"],"
                            + "\"rows\":[{\"meeting\":\"Budget review\"}],"
                            + "\"truncated\":false,\"labels\":null,\"data_source\":\"archive\"}"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"self", "row"})
  void givenRowsUnderAMemberNamedAsAReservedKey_whenConverted_thenNoRowHasThatKey(String reserved) {
    // Arrange: the one member's name is no column, so it is in no row
    JsonNode result =
        withStructured(
            parse(
                "{\""
                    + reserved
                    + "\":[{\"name\":\"Ada Lovelace\"},{\"name\":\"Grace Hopper\"}]}"));

    // Act
    Converted converted = ConnectorResults.convert("list_people", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows -> {
              assertThat(rows.structured().get("columns")).isEqualTo(List.of("name"));
              assertThat(rowsOf(rows.structured()))
                  .hasSize(2)
                  .noneMatch(row -> row.containsKey(reserved));
            });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("errors")
  void givenIsErrorTrue_whenConverted_thenServerErrorAndNoneOfItsText(JsonNode result) {
    // Act
    Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

    // Assert: the kind alone, which holds nothing of the server's
    assertThat(converted).isEqualTo(new Failed(ConnectorError.SERVER_ERROR));
  }

  static Stream<Arguments> errors() {
    return Stream.of(
        arguments(
            named(
                "with its text",
                parse(
                    "{\"content\":[{\"type\":\"text\",\"text\":\"Login refused for"
                        + " ada@example.org: password expired\"}],"
                        + "\"structuredContent\":{\"user\":\"ada@example.org\"},"
                        + "\"isError\":true}"))),
        // isError is read before the shape: a failure is the server's, whatever else it sent
        arguments(named("without content", parse("{\"isError\":true}"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("notOfTheProtocol")
  void givenNoResultOfTheProtocol_whenConverted_thenUnreadable(JsonNode result) {
    // Act
    Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

    // Assert
    assertThat(converted).isEqualTo(new Failed(ConnectorError.UNREADABLE));
  }

  static Stream<Arguments> notOfTheProtocol() {
    // Deeper than a writer writes: built here, since a reader would refuse it first
    ObjectNode deep = JSON.createObjectNode();
    ObjectNode at = deep;
    for (int depth = 0; depth < 600; depth++) {
      at = at.putObject("next");
    }
    ObjectNode tooDeep = JSON.createObjectNode();
    tooDeep.putArray("content");
    tooDeep.set("structuredContent", deep);
    return Stream.of(
        arguments(named("none", null)),
        arguments(
            named("a result that is no object", parse("[{\"type\":\"text\",\"text\":\"x\"}]"))),
        arguments(named("a result that is a text", parse("\"the minutes\""))),
        arguments(named("no content", parse("{\"structuredContent\":{\"meeting\":\"x\"}}"))),
        arguments(named("content that is no array", parse("{\"content\":\"the minutes\"}"))),
        arguments(
            named("an item without a type", parse("{\"content\":[{\"text\":\"the minutes\"}]}"))),
        arguments(
            named(
                "an item whose type is no text",
                parse("{\"content\":[{\"type\":7,\"text\":\"the minutes\"}]}"))),
        arguments(named("an item that is no object", parse("{\"content\":[\"the minutes\"]}"))),
        arguments(
            named(
                "a text block whose text is no text",
                parse("{\"content\":[{\"type\":\"text\",\"text\":7}]}"))),
        arguments(
            named(
                "a structuredContent that is no object",
                parse("{\"content\":[],\"structuredContent\":[{\"meeting\":\"x\"}]}"))),
        arguments(
            named("an isError that is no boolean", parse("{\"content\":[],\"isError\":\"true\"}"))),
        arguments(named("a structuredContent nested past what is written", tooDeep)));
  }

  @Test
  void givenRows_whenConverted_thenRowsHashIsRowsHashOfTheRowsReturned() {
    // Arrange: the second record lacks a key, which its row returns as null
    JsonNode result =
        texts(
            "[{\"meeting\":\"Budget review\",\"amount\":78000.00},{\"meeting\":\"Hiring plan\"}]");
    Map<String, Object> first = new LinkedHashMap<>();
    first.put("meeting", "Budget review");
    first.put("amount", new BigDecimal("78000.00"));
    Map<String, Object> second = new LinkedHashMap<>();
    second.put("meeting", "Hiring plan");
    second.put("amount", null);

    // Act
    Converted converted = ConnectorResults.convert("list_minutes", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Rows.class,
            rows -> assertThat(rows.rowsHash()).isEqualTo(RowsHash.of(List.of(first, second))));
  }

  @Test
  void givenPassages_whenConverted_thenRowsHashIsRowsHashOfTheirTextRecords() {
    // Arrange
    JsonNode result = texts("Page 1: the budget.", "Page 2: the hiring plan.");

    // Act
    Converted converted = ConnectorResults.convert("minute_pages", ARCHIVE, result);

    // Assert
    assertThat(converted)
        .isInstanceOfSatisfying(
            Passages.class,
            passages ->
                assertThat(passages.rowsHash())
                    .isEqualTo(
                        RowsHash.of(
                            List.of(
                                Map.of("text", "Page 1: the budget."),
                                Map.of("text", "Page 2: the hiring plan.")))));
  }

  private static JsonNode parse(String json) {
    return JSON.readTree(json);
  }

  /** A result whose content is these text blocks, in order, and nothing else. */
  private static JsonNode texts(String... texts) {
    ObjectNode result = JSON.createObjectNode();
    ArrayNode content = result.putArray("content");
    for (String text : texts) {
      content.addObject().put("type", "text").put("text", text);
    }
    return result;
  }

  /** A result with this structured content and these text blocks. */
  private static JsonNode withStructured(JsonNode structured, String... texts) {
    ObjectNode result = (ObjectNode) texts(texts);
    result.set("structuredContent", structured);
    return result;
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> rowsOf(Map<String, Object> structured) {
    return (List<Map<String, Object>>) structured.get("rows");
  }

  @SuppressWarnings("unchecked")
  private static List<String> passagesOf(Map<String, Object> structured) {
    return (List<String>) structured.get("passages");
  }
}
