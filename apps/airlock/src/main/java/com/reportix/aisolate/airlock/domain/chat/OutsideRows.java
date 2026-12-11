package com.reportix.aisolate.airlock.domain.chat;

import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A connector's result, as the asking pod reads a lender of kind connector (design 5.6, 6.2): only
 * in the one form a connector writes rows, or not at all. In that form nothing in it is one of
 * AIsolate's marks: no row holds self or row, and no labels, rule, query or passages are there. A
 * row's own member row is refused as its self is, whatever its value: row is the handle the model
 * is shown each row under, which the row's own would replace, so a figure could be written from
 * another row than the one the model read. Whose result it is comes from borrowed.json (Lender),
 * never from here. A member given twice, in any object at any depth, makes it unreadable: a
 * connector never writes one, and two readers need not take one alike.
 *
 * <p>Logs nothing and throws nothing: everything it reads is a lender's text, and a parser's
 * message quotes it.
 *
 * @param evidence the result, read as every result is ({@link ToolEvidence#read}), decimals as
 *     written
 * @param more the connector cut the result to its bounds ({@code truncated}), which the model is
 *     told
 */
record OutsideRows(ToolEvidence evidence, boolean more) {

  /** A rows result of a connector holds none of these, or holds each as null. */
  private static final List<String> NONE_OF =
      List.of("labels", "rule_version", "rules", "sql_hash", "obligations_hash", "passages");

  /**
   * Jackson's own limits, which refuse a text nested past 500 levels, as the evidence reader's and
   * the Python reader's do; and a member given twice refused at any depth, before the evidence
   * reader, which binds each copy in turn, ever sees it.
   */
  private static final JsonMapper TREE =
      JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

  /** The rows of the text when it is a connector's; else null. */
  static OutsideRows read(String json) {
    if (json == null) {
      return null;
    }
    try {
      JsonNode result = TREE.readTree(json);
      return ofAConnector(result)
          ? new OutsideRows(ToolEvidence.read(json), result.get("truncated").booleanValue())
          : null;
    } catch (JacksonException unreadable) {
      // Its message quotes the text, which holds rows: dropped here, never logged nor passed on
      return null;
    }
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
    JsonNode columns = result.get("columns");
    JsonNode rows = result.get("rows");
    JsonNode rowCount = result.get("row_count");
    JsonNode truncated = result.get("truncated");
    if (!isString(result.get("entity"))
        || !isString(result.get("data_source"))
        || truncated == null
        || !truncated.isBoolean()
        || columns == null
        || !columns.isArray()
        || rows == null
        || !rows.isArray()) {
      return false;
    }
    for (JsonNode column : columns) {
      if (!column.isString()) {
        return false;
      }
    }
    for (JsonNode row : rows) {
      // Whatever its value: self is the asking person's own row, which no outside server may mark;
      // row is the handle the model is shown, which the row's own member would replace
      if (!row.isObject() || row.has("self") || row.has("row")) {
        return false;
      }
    }
    return rowCount != null
        && rowCount.isIntegralNumber()
        && rowCount.canConvertToInt()
        && rowCount.intValue() == rows.size();
  }

  private static boolean isString(JsonNode node) {
    return node != null && node.isString();
  }
}
