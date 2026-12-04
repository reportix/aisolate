package com.reportix.aisolate.airlock.domain.gateway;

import com.reportix.aisolate.airlock.domain.chat.audit.AuditSeal;
import java.math.BigDecimal;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.databind.JsonNode;

/**
 * A request or an answer as every writer of the audit trail may write it. The pod keeps a decimal
 * as it came, and its canonical form ({@link AuditSeal#canonical}), which the sealed part holds and
 * a line in clear is sent in, writes it as {@link BigDecimal#toString} does: {@code 1E+999} in six
 * characters, {@code 1E+1} in four. The backend stores a line in clear with each decimal written in
 * full: {@code 1E+999} as a 1 and 999 zeros, {@code 1E+1} as {@code 10}. Each writer writes every
 * decimal of a value one way, so a gateway bounds what its lines keep by the longer of the two
 * whole forms: neither the line it sends nor what the backend stores passes the size the gateway's
 * limits gave its largest line, and every reader reads each number back.
 */
final class WrittenInFull {

  /**
   * The longest a number may be once written in full, without an exponent: Jackson's own bound on a
   * number's written length, which every reader of the trail parses under. {@code 1e-1200} is a few
   * characters as sent, but written in full ({@code 0.000…1}) 1,202 characters that no reader could
   * read back, and {@code 1e9999} ten thousand.
   */
  static final int MAX_NUMBER_LENGTH = StreamReadConstraints.DEFAULT_MAX_NUM_LEN;

  /**
   * Jackson writes no decimal in full whose scale passes this either way ({@code
   * GeneratorBase.MAX_BIG_DECIMAL_SCALE}), a zero among them, which it would otherwise write as
   * {@code 0}.
   */
  private static final int MAX_PLAIN_SCALE = 9999;

  private WrittenInFull() {}

  /** Whether every number of the value, written in full, is within {@link #MAX_NUMBER_LENGTH}. */
  static boolean readable(JsonNode node) {
    if (node.isBigDecimal()) {
      BigDecimal value = node.decimalValue();
      return Math.abs((long) value.scale()) <= MAX_PLAIN_SCALE
          && plainLength(value) <= MAX_NUMBER_LENGTH;
    }
    for (JsonNode child : node) {
      if (!readable(child)) return false;
    }
    return true;
  }

  /**
   * The UTF-8 length of the longer of the value's two forms: its canonical JSON, which the line's
   * part holds sealed and a line in clear is sent in, and the same with each decimal written in
   * full, which the backend stores of a line in clear. Not each decimal at its longer: no writer
   * mixes the two forms in one value, so that sum would refuse a value no writer writes past the
   * limit. Asked of a value that is {@link #readable}, whose every number is within reach.
   */
  static long length(JsonNode value) {
    return AuditSeal.canonical(value).length + Math.max(0, growth(value));
  }

  /**
   * How much longer the value's decimals are written in full than as {@link BigDecimal#toString}
   * writes them, the canonical form's: less than nothing when they are shorter in full on the whole
   * ({@code 1E+1} is {@code 10}), which {@link #length} counts as nothing, the canonical form then
   * being the longer.
   */
  private static long growth(JsonNode node) {
    if (node.isBigDecimal()) {
      BigDecimal value = node.decimalValue();
      return plainLength(value) - value.toString().length();
    }
    long growth = 0;
    for (JsonNode child : node) growth += growth(child);
    return growth;
  }

  /**
   * The length of {@link BigDecimal#toPlainString}, counted rather than written: {@code
   * 1e-999999999} would be a gigabyte of zeros. The parser's own bound keeps an integer, which has
   * no exponent, within it already.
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
