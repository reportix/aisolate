package com.reportix.aisolate.airlock.domain.chat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code rows_hash} of an audit line's tool call, the same whether the model or the door made
 * the call ({@code conformance/cases/audit/rows-hash.json}).
 */
public final class RowsHash {

  /** The canonical form {@code rows_hash} is taken of; never configured, so never different. */
  private static final JsonMapper CANONICAL = JsonMapper.builder().build();

  private RowsHash() {}

  /**
   * The rows as an auditor re-running the query gets them: sha256 of the rows as compact JSON, each
   * row's keys sorted, a number as plain decimal text without trailing zeros.
   */
  public static String of(List<Map<String, Object>> rows) {
    List<Map<String, Object>> canonical = new ArrayList<>();
    for (Map<String, Object> row : rows) {
      Map<String, Object> sorted = new TreeMap<>();
      row.forEach((column, value) ->
          sorted.put(
              column, value instanceof Number ? Grounding.plain(Grounding.number(value)) : value));
      canonical.add(sorted);
    }
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(
                      CANONICAL.writeValueAsString(canonical).getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * A tool's passages: {@link #of} the records {@code {"text": <passage>}}, in order. The
   * connector's {@code tool_call} line and the asking airlock's exchange line both hash a call's
   * passages with it, so the two lines of one call hold one hash and join on it.
   */
  public static String ofPassages(List<String> passages) {
    return of(passages.stream().map(text -> Map.<String, Object>of("text", text)).toList());
  }
}
