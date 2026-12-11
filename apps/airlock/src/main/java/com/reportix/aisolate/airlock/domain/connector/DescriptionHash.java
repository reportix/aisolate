package com.reportix.aisolate.airlock.domain.connector;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The {@code description_hash} of a connector's call line (Decision 17): nothing pins what a tool
 * server says of a tool (design section 5.5), so each call's line holds a hash of the tool as it
 * was listed for that call, and a change shows afterwards.
 */
public final class DescriptionHash {

  /**
   * The longest a number may be once written in full: Jackson's own bound on a number's length,
   * which a reader of the hashed JSON parses under. {@code 1e1000} is six characters as listed, a
   * thousand and one in full.
   */
  static final int MAX_NUMBER_LENGTH = StreamReadConstraints.DEFAULT_MAX_NUM_LEN;

  /**
   * Jackson writes no decimal in full whose scale passes this either way ({@code
   * GeneratorBase.MAX_BIG_DECIMAL_SCALE}), a zero among them.
   */
  private static final int MAX_PLAIN_SCALE = 9999;

  /**
   * The tool's canonical JSON: compact, keys sorted at every depth, a decimal in full, its digits
   * as the server wrote them ({@code 1.50} as {@code 1.50}, never {@code 1.5}) and an exponent
   * written out ({@code 1e2} and {@code 1E+2} both as {@code 100}). Never configured further, so
   * never different.
   */
  private static final JsonMapper CANONICAL =
      JsonMapper.builder()
          .enable(JsonNodeFeature.WRITE_PROPERTIES_SORTED)
          .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
          .build();

  private DescriptionHash() {}

  /**
   * The SHA-256, lower-case hex, of the compact JSON of {@code {"description", "inputSchema",
   * "name"}} as the server listed them, {@code null} for a part it left out.
   *
   * @param description as the pod read it, null when absent
   * @param inputSchema as the pod read it, decimals as {@code BigDecimal}, so a number is hashed as
   *     the server wrote it ({@code 1.50}, never {@code 1.5}); null when absent
   * @throws IllegalArgumentException when a number of them is not {@link #writable}; its message
   *     holds none of the server's text
   */
  public static String of(String name, JsonNode description, JsonNode inputSchema) {
    if (!writable(description) || !writable(inputSchema)) {
      throw new IllegalArgumentException(
          "the tool holds a number longer than " + MAX_NUMBER_LENGTH + " characters in full");
    }
    ObjectNode tool = JsonNodeFactory.instance.objectNode();
    tool.put("name", name);
    tool.set("description", present(description) ? description : tool.nullNode());
    tool.set("inputSchema", present(inputSchema) ? inputSchema : tool.nullNode());
    MessageDigest sha256;
    try {
      sha256 = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    // Written as characters and encoded here, into the digest alone: Jackson's generator to bytes
    // has a setting of its own for a character outside the basic plane, and a description of
    // thousands of characters is never held twice
    try (Writer utf8 =
        new OutputStreamWriter(
            new DigestOutputStream(OutputStream.nullOutputStream(), sha256),
            StandardCharsets.UTF_8)) {
      CANONICAL.writeValue(utf8, tool);
    } catch (IOException e) {
      // A writer to nowhere, which never fails
      throw new UncheckedIOException(e);
    }
    return HexFormat.of().formatHex(sha256.digest());
  }

  /**
   * Whether every number of the value, written in full, is within {@link #MAX_NUMBER_LENGTH}: one
   * that is not would make the pod write and hash thousands of characters for a few the server
   * sent, and no reader could read it back. An integer is within it already, by the parser's own
   * bound.
   *
   * @param value null for none
   */
  static boolean writable(JsonNode value) {
    if (value == null) {
      return true;
    }
    if (value.isBigDecimal()) {
      BigDecimal number = value.decimalValue();
      return Math.abs((long) number.scale()) <= MAX_PLAIN_SCALE
          && plainLength(number) <= MAX_NUMBER_LENGTH;
    }
    for (JsonNode child : value) {
      if (!writable(child)) {
        return false;
      }
    }
    return true;
  }

  private static boolean present(JsonNode part) {
    return part != null && !part.isMissingNode();
  }

  /**
   * The length of {@link BigDecimal#toPlainString}, counted rather than written: {@code 1e-9999}
   * would be ten thousand characters.
   */
  private static long plainLength(BigDecimal value) {
    long sign = value.signum() < 0 ? 1 : 0;
    long digits = value.precision();
    long scale = value.scale();
    if (scale <= 0) {
      // The digits and as many zeros as the scale is below zero; a zero is "0" whatever its scale
      return value.signum() == 0 ? 1 : sign + digits - scale;
    }
    // A point among the digits, or "0." and the zeros before them
    return digits > scale ? sign + digits + 1 : sign + 2 + scale;
  }
}
