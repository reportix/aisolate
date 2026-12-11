package com.reportix.aisolate.airlock.domain.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code description_hash} of a connector's call (Decision 17): the SHA-256, lower-case hex, of
 * the compact JSON of the tool's name, description and input schema as its server listed them, keys
 * sorted at every depth and numbers as written. Each expected hash is computed here, of the JSON
 * written out by hand.
 */
class DescriptionHashTest {

  /** The server's JSON as the pod reads it ({@code HttpToolServer}): decimals as written. */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .build();

  @Test
  void givenAListedTool_whenHashed_thenTheSha256OfItsCanonicalJson() {
    // Arrange
    JsonNode description = JSON.readTree("\"Searches the minutes.\"");
    JsonNode schema =
        JSON.readTree("{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}}}");

    // Act
    String hash = DescriptionHash.of("search_minutes", description, schema);

    // Assert
    assertThat(hash)
        .isEqualTo(
            sha256(
                "{\"description\":\"Searches the minutes.\",\"inputSchema\":{\"properties\":"
                    + "{\"query\":{\"type\":\"string\"}},\"type\":\"object\"},"
                    + "\"name\":\"search_minutes\"}"));
  }

  @Test
  void givenTheSameToolWithItsKeysReordered_whenHashed_thenTheSameHash() {
    // Arrange: the same schema, its keys in another order at every depth
    JsonNode description = JSON.readTree("\"Searches the minutes.\"");
    JsonNode schema =
        JSON.readTree(
            "{\"type\":\"object\",\"required\":[\"query\"],\"properties\":{\"query\":"
                + "{\"type\":\"string\",\"description\":\"Words to find.\"},\"year\":"
                + "{\"type\":\"integer\"}}}");
    JsonNode reordered =
        JSON.readTree(
            "{\"properties\":{\"year\":{\"type\":\"integer\"},\"query\":{\"description\":"
                + "\"Words to find.\",\"type\":\"string\"}},\"required\":[\"query\"],"
                + "\"type\":\"object\"}");

    // Act
    String hash = DescriptionHash.of("search_minutes", description, schema);
    String again = DescriptionHash.of("search_minutes", description, reordered);

    // Assert
    assertThat(again).isEqualTo(hash);
  }

  @Test
  void givenNoDescription_whenHashed_thenItIsNull() {
    // Arrange
    JsonNode schema = JSON.readTree("{\"type\":\"object\"}");

    // Act
    String hash = DescriptionHash.of("read_minutes", null, schema);

    // Assert
    assertThat(hash)
        .isEqualTo(
            sha256(
                "{\"description\":null,\"inputSchema\":{\"type\":\"object\"},"
                    + "\"name\":\"read_minutes\"}"));
  }

  @Test
  void givenADecimalInTheSchema_whenHashed_thenWrittenAsListed() {
    // Arrange
    JsonNode schema =
        JSON.readTree(
            "{\"type\":\"object\",\"properties\":{\"score\":{\"type\":\"number\","
                + "\"minimum\":1.50}}}");

    // Act
    String hash = DescriptionHash.of("rank_minutes", null, schema);

    // Assert: 1.50, not 1.5
    assertThat(hash)
        .isEqualTo(
            sha256(
                "{\"description\":null,\"inputSchema\":{\"properties\":{\"score\":"
                    + "{\"minimum\":1.50,\"type\":\"number\"}},\"type\":\"object\"},"
                    + "\"name\":\"rank_minutes\"}"));
  }

  /**
   * A number the hash would write as more than Jackson reads back (1,000 characters), or that
   * Jackson writes no plain form of at all (a scale past 9,999 either way): few characters as
   * listed, it would make the pod write and hash thousands, and no auditor could read it again.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"1e1000", "1e-999", "-1e1000", "1e99999", "0e99999"})
  void givenANumberTooLongWrittenInFull_whenHashed_thenRefused(String number) {
    // Arrange
    JsonNode schema =
        JSON.readTree(
            "{\"type\":\"object\",\"properties\":{\"score\":{\"type\":\"number\",\"maximum\":"
                + number
                + "}}}");

    // Act
    boolean writable = DescriptionHash.writable(schema);
    Throwable refused = catchThrowable(() -> DescriptionHash.of("rank_minutes", null, schema));

    // Assert
    assertThat(writable).isFalse();
    assertThat(refused).isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"1e999", "1e-998", "-1e998", "12345", "0.5"})
  void givenANumberWithinWhatJacksonReads_whenHashed_thenWrittenInFull(String number) {
    // Arrange
    JsonNode schema =
        JSON.readTree(
            "{\"type\":\"object\",\"properties\":{\"score\":{\"type\":\"number\",\"maximum\":"
                + number
                + "}}}");
    String written = JSON.readTree(number).decimalValue().toPlainString();

    // Act
    boolean writable = DescriptionHash.writable(schema);
    String hash = DescriptionHash.of("rank_minutes", null, schema);

    // Assert
    assertThat(writable).isTrue();
    assertThat(hash)
        .isEqualTo(
            sha256(
                "{\"description\":null,\"inputSchema\":{\"properties\":{\"score\":"
                    + "{\"maximum\":"
                    + written
                    + ",\"type\":\"number\"}},\"type\":\"object\"},\"name\":\"rank_minutes\"}"));
  }

  @Test
  void givenACharacterOutsideTheBasicPlane_whenHashed_thenItsUtf8() {
    // Arrange: written as the character, never as an escaped pair of UTF-16 units
    JsonNode description = JSON.readTree("\"Finds 📜 minutes.\"");

    // Act
    String hash = DescriptionHash.of("search_minutes", description, null);

    // Assert
    assertThat(hash)
        .isEqualTo(
            sha256(
                "{\"description\":\"Finds 📜 minutes.\",\"inputSchema\":null,"
                    + "\"name\":\"search_minutes\"}"));
  }

  private static String sha256(String json) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
