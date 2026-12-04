package com.reportix.aisolate.toolserver.domain.rules;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The fingerprint of the restrictions a governed query applied, for the audit line: two calls
 * applied the same restrictions exactly when their fingerprints are equal, whatever the order or
 * the names of the rules that granted them. A row filter that binds the asker's own identity gives
 * each person their own fingerprint, as it gives them their own rows.
 *
 * <p>The Python tool server computes the same text and hash ({@code
 * conformance/cases/rules/obligations-hash.json}), so every choice below is spelled out rather than
 * left to either language's defaults.
 */
public final class ObligationsHash {

  /**
   * Compact, keys in insertion order, non-ASCII as it is, control characters as Jackson escapes
   * them, decimals in plain notation. Its own writer, so no change to another one moves the hash.
   */
  private static final JsonMapper CANONICAL =
      JsonMapper.builder().enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN).build();

  /**
   * By UTF-8 bytes, which is code point order: Python's own string order. Java's {@code
   * String.compareTo} orders UTF-16 units and would put a character past U+FFFF before U+FFFF.
   */
  private static final Comparator<String> BY_UTF8_BYTES =
      (a, b) ->
          Arrays.compareUnsigned(
              a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));

  /**
   * The text the fingerprint is taken of: {@code all_rows}, {@code hidden}, {@code masked}, {@code
   * min_group_size}, {@code rows}, {@code rule_version}, in that order. The matched rules' names
   * are not in it: the result's {@code rules} carries them.
   *
   * @param ruleVersion the revision of the policy the query was evaluated under
   */
  public static String canonical(String ruleVersion, Obligations obligations) {
    Map<String, Object> text = new LinkedHashMap<>();
    text.put("all_rows", obligations.allRows());
    text.put("hidden", sorted(obligations.hidden()));
    text.put("masked", sorted(obligations.masked()));
    text.put("min_group_size", obligations.minGroupSize());
    // A rule granting every row makes the predicates moot: they restrict nothing.
    text.put("rows", obligations.allRows() ? List.of() : rows(obligations.rows()));
    text.put("rule_version", ruleVersion);
    return CANONICAL.writeValueAsString(text);
  }

  /** {@link #canonical}'s SHA-256: 64 lower-case hex digits. */
  public static String of(String ruleVersion, Obligations obligations) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(canonical(ruleVersion, obligations).getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<String> sorted(Collection<String> columns) {
    return columns.stream().sorted(BY_UTF8_BYTES).toList();
  }

  /**
   * Each predicate once, by its own text: two rules granting the same one, or the same value bound
   * as {@code 2} and {@code 2.0}, restrict the same rows.
   */
  private static List<Map<String, Object>> rows(List<RowPredicate> predicates) {
    Map<String, Map<String, Object>> byText = new TreeMap<>(BY_UTF8_BYTES);
    for (RowPredicate predicate : predicates) {
      Map<String, Object> written = new LinkedHashMap<>();
      written.put("column", predicate.column());
      written.put("value", value(predicate.value()));
      byText.putIfAbsent(CANONICAL.writeValueAsString(written), written);
    }
    return List.copyOf(byText.values());
  }

  /**
   * A bound value is a rule's literal or a principal attribute: a token claim, or whatever the
   * identity join's driver returned. A decimal loses its scale, so {@code 2.50} from one driver and
   * {@code 2.5} from another are one value; bytes (a {@code bytea} column's) are their lower-case
   * hex, as their {@code toString} is the array's identity, which changes from call to call;
   * anything else that is no JSON value is written as its text.
   */
  private static Object value(Object value) {
    return switch (value) {
      case null -> null;
      case String text -> text;
      case Boolean flag -> flag;
      case Byte _, Short _, Integer _, Long _, BigInteger _ -> value;
      case BigDecimal decimal -> decimal.stripTrailingZeros();
      case Double number when Double.isFinite(number) ->
          BigDecimal.valueOf(number).stripTrailingZeros();
      case Float number when Float.isFinite(number) ->
          new BigDecimal(number.toString()).stripTrailingZeros();
      case byte[] bytes -> HexFormat.of().formatHex(bytes);
      default -> value.toString();
    };
  }

  private ObligationsHash() {}
}
