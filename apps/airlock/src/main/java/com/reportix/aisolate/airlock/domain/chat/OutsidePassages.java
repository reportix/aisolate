package com.reportix.aisolate.airlock.domain.chat;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A connector's passages, as the asking pod reads a lender of kind connector (design 5.6, 6.1):
 * only in the one form a connector writes passages, or not at all. In that form nothing in it is
 * one of AIsolate's marks: no row, no column, no labels, no rule, no query; each passage is text,
 * whatever it looks like. Whose result it is comes from borrowed.json (Lender), never from here. A
 * member given twice, in any object at any depth, makes it unreadable.
 *
 * <p>Logs nothing and throws nothing: everything it reads is a lender's text, and a parser's
 * message quotes it.
 *
 * @param entity the tool's name, as the connector writes it
 * @param dataSource the tool server's id
 * @param passages the texts, in order; index 1 is the first
 * @param more the connector cut the result to its bounds ({@code truncated}), which the model is
 *     told
 */
record OutsidePassages(String entity, String dataSource, List<String> passages, boolean more) {

  /** A passages result of a connector holds none of these, or holds each as null. */
  private static final List<String> NONE_OF =
      List.of("columns", "rows", "labels", "rule_version", "rules", "sql_hash", "obligations_hash");

  /** OutsideRows' reader: Jackson's limits, and a member given twice refused at any depth. */
  private static final JsonMapper TREE =
      JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

  /** The passages of the text when it is a connector's; else null. */
  static OutsidePassages read(String json) {
    if (json == null) {
      return null;
    }
    try {
      JsonNode result = TREE.readTree(json);
      return ofAConnector(result)
          ? new OutsidePassages(
              result.get("entity").stringValue(),
              result.get("data_source").stringValue(),
              texts(result.get("passages")),
              result.get("truncated").booleanValue())
          : null;
    } catch (JacksonException unreadable) {
      // Its message quotes the text, which holds passages: dropped here, never logged nor passed on
      return null;
    }
  }

  /** Printed by its counts alone: the rest is the lender's text. */
  @Override
  public String toString() {
    return "OutsidePassages[passages=" + passages.size() + ", more=" + more + "]";
  }

  private static boolean ofAConnector(JsonNode result) {
    if (result == null || !result.isObject()) {
      return false;
    }
    for (String mark : NONE_OF) {
      JsonNode member = result.get(mark);
      if (member != null && !member.isNull()) {
        return false;
      }
    }
    JsonNode passages = result.get("passages");
    JsonNode rowCount = result.get("row_count");
    JsonNode truncated = result.get("truncated");
    if (!isString(result.get("entity"))
        || !isString(result.get("data_source"))
        || truncated == null
        || !truncated.isBoolean()
        || passages == null
        || !passages.isArray()) {
      return false;
    }
    for (JsonNode passage : passages) {
      // Text alone: a passage is what the model quotes, never a record whose members it could cite
      if (!passage.isString()) {
        return false;
      }
    }
    return rowCount != null
        && rowCount.isIntegralNumber()
        && rowCount.canConvertToInt()
        && rowCount.intValue() == passages.size();
  }

  private static List<String> texts(JsonNode passages) {
    List<String> texts = new ArrayList<>(passages.size());
    passages.forEach(passage -> texts.add(passage.stringValue()));
    return List.copyOf(texts);
  }

  private static boolean isString(JsonNode node) {
    return node != null && node.isString();
  }
}
