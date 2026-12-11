package com.reportix.aisolate.airlock.domain.connector;

import com.reportix.aisolate.airlock.domain.chat.RowsHash;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedSet;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a connector's tool server answered, as the result an asking airlock already reads (design
 * section 5.6, Decision 15), so that a connector's result and an airlock's arrive in one form: rows
 * when the value is a list of flat records, passages for the rest of its text, each within fixed
 * bounds. Nothing the server sends sets one of AIsolate's own marks: a row's {@code self} or {@code
 * row}, labels, a rule version, the data source; its {@code _meta} is never read. Its error text
 * goes nowhere: a failure is its kind alone.
 *
 * <p>Logs nothing: everything it reads is the server's text.
 */
public final class ConnectorResults {

  /** The most rows a result holds; {@code truncated} when more arrived. */
  public static final int MAX_ROWS = 100;

  /** The most columns the kept rows may have between them; more and the result is passages. */
  public static final int MAX_COLUMNS = 50;

  /** The most code points a column's name may hold. */
  public static final int MAX_KEY = 64;

  /** The most passages a result holds; {@code truncated} when more arrived. */
  public static final int MAX_PASSAGES = 20;

  /** The most code points the passages hold between them; {@code truncated} when cut. */
  public static final int MAX_CHARACTERS = 32_000;

  /**
   * The keys AIsolate reads or writes inside a row: {@code self} marks the asking person's own
   * ({@code Grounding}), which no outside server may claim; {@code row} is the handle the asking
   * pod shows the model each row under, which a server's own {@code row} would replace, so the
   * model would cite a handle that names another row.
   */
  public static final Set<String> RESERVED = Set.of("self", "row");

  private static final String TEXT = "text";

  /**
   * Reads a text block as the client reads the answer, and writes and reads the result: decimals as
   * written ({@code 78000.00} stays {@code 78000.00}), for the borrower, its figures and the rows'
   * hash; a text with anything after its one value is no value.
   */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};

  private ConnectorResults() {}

  /**
   * The server's result as rows, passages or the empty result; else why it is none.
   *
   * @param tool the tool called, the result's {@code entity}
   * @param toolServer the tool server's id, the result's {@code data_source}
   * @param result the JSON-RPC {@code result} as the client read it, numbers as written
   */
  public static Converted convert(String tool, String toolServer, JsonNode result) {
    // First, so a failure is the server's whatever else it sent with it
    if (result != null && result.isObject() && isTrue(result.get("isError"))) {
      return new Failed(ConnectorError.SERVER_ERROR);
    }
    if (!ofTheProtocol(result)) {
      return new Failed(ConnectorError.UNREADABLE);
    }
    try {
      return read(tool, toolServer, result);
    } catch (JacksonException unwritable) {
      // What Jackson will not write or read back: a structured content nested past a writer's
      // depth, which only a reader more lenient than the client's lets in. Its message may quote
      // the server's text, so it goes nowhere
      return new Failed(ConnectorError.UNREADABLE);
    }
  }

  /** The empty result's text (Decision 14). */
  public static String empty(String tool, String toolServer) {
    return JSON.writeValueAsString(rowsResult(tool, toolServer, List.of(), List.of(), false));
  }

  /** What {@link #convert} makes of a server's result. */
  public sealed interface Converted permits Rows, Passages, Failed {}

  /**
   * Rows, or the empty result. Printed by its counts alone: the rest is the server's text.
   *
   * @param text the result's JSON as the borrower gets it
   * @param structured its parse, decimals as written
   * @param rows the rows kept
   * @param rowsHash {@link RowsHash#of} the rows kept, as the borrower reads them (Decision 17)
   * @param truncated more than {@link #MAX_ROWS} arrived
   */
  public record Rows(
      String text, Map<String, Object> structured, int rows, String rowsHash, boolean truncated)
      implements Converted {
    @Override
    public String toString() {
      return "Rows[rows=" + rows + ", truncated=" + truncated + "]";
    }
  }

  /**
   * Passages. Printed by its counts alone: the rest is the server's text.
   *
   * @param text the result's JSON as the borrower gets it
   * @param structured its parse
   * @param passages the passages kept
   * @param rowsHash {@link RowsHash#of} the passages kept as {@code {"text": <passage>}}, in order
   *     (Decision 17)
   * @param truncated a passage or part of one was left out
   */
  public record Passages(
      String text, Map<String, Object> structured, int passages, String rowsHash, boolean truncated)
      implements Converted {
    @Override
    public String toString() {
      return "Passages[passages=" + passages + ", truncated=" + truncated + "]";
    }
  }

  /** SERVER_ERROR (isError) or UNREADABLE (no result of the protocol). */
  public record Failed(ConnectorError error) implements Converted {}

  /**
   * A {@code CallToolResult} of MCP 2025-06-18: an object; its {@code content} a list of objects
   * each with a text {@code type}, a text block's {@code text} text; its {@code structuredContent},
   * if any, an object; its {@code isError}, if any, {@code true} or {@code false}.
   */
  private static boolean ofTheProtocol(JsonNode result) {
    if (result == null || !result.isObject()) {
      return false;
    }
    JsonNode isError = result.get("isError");
    JsonNode structured = result.get("structuredContent");
    JsonNode content = result.get("content");
    if ((isError != null && !isError.isBoolean())
        || (structured != null && !structured.isObject())
        || content == null
        || !content.isArray()) {
      return false;
    }
    for (JsonNode item : content) {
      JsonNode type = item.get("type");
      if (!item.isObject() || type == null || !type.isString()) {
        return false;
      }
      if (TEXT.equals(type.stringValue())) {
        JsonNode text = item.get(TEXT);
        if (text == null || !text.isString()) {
          return false;
        }
      }
    }
    return true;
  }

  private static Converted read(String tool, String toolServer, JsonNode result) {
    // An object, the protocol says; one with no keys is no value, so the texts are read without it
    JsonNode structured = result.get("structuredContent");
    if (structured != null && structured.isEmpty()) {
      structured = null;
    }
    List<String> texts = texts(result.get("content"));
    JsonNode value =
        structured != null
            ? structured
            : texts.size() == 1 ? objectOrArray(texts.getFirst()) : null;
    List<JsonNode> records = value == null ? null : records(value);
    if (records != null) {
      List<JsonNode> kept = records.subList(0, Math.min(records.size(), MAX_ROWS));
      SequencedSet<String> columns = new LinkedHashSet<>();
      kept.forEach(record -> columns.addAll(record.propertyNames()));
      if (columns.size() <= MAX_COLUMNS) {
        return rows(rowsResult(tool, toolServer, columns, kept, records.size() > MAX_ROWS));
      }
    }
    List<String> passages = new ArrayList<>();
    if (structured != null) {
      passages.add(JSON.writeValueAsString(structured));
      passages.addAll(withoutItsCopy(texts, structured));
    } else {
      passages.addAll(texts);
    }
    return passages.isEmpty()
        ? rows(rowsResult(tool, toolServer, List.of(), List.of(), false))
        : passages(tool, toolServer, passages);
  }

  /**
   * The text of the content's text blocks, in order: pictures, sound, files and links are dropped,
   * and so is an empty text, which nothing can quote.
   */
  private static List<String> texts(JsonNode content) {
    List<String> texts = new ArrayList<>();
    for (JsonNode item : content) {
      if (TEXT.equals(item.get("type").stringValue())) {
        String text = item.get(TEXT).stringValue();
        if (!text.isEmpty()) {
          texts.add(text);
        }
      }
    }
    return texts;
  }

  /** The text's one JSON value when it is an object or an array; else null. */
  private static JsonNode objectOrArray(String text) {
    try {
      JsonNode value = JSON.readTree(text);
      return value.isObject() || value.isArray() ? value : null;
    } catch (JacksonException notJson) {
      // Its message quotes the text, which is a passage and nothing more
      return null;
    }
  }

  /**
   * The records of a value that is one of the three forms of rows, every one of them flat; else
   * null. Every record is judged, those past the hundredth too, so one nested value anywhere keeps
   * the whole result as text the model can quote, rather than losing it unseen. A record with no
   * keys is no value: it is skipped, so rows of none are the empty result.
   */
  private static List<JsonNode> records(JsonNode value) {
    if (value.isArray()) {
      return allFlat(value);
    }
    if (flat(value)) {
      return value.isEmpty() ? List.of() : List.of(value);
    }
    if (value.size() == 1) {
      JsonNode member = value.iterator().next();
      return member.isArray() ? allFlat(member) : null;
    }
    return null;
  }

  private static List<JsonNode> allFlat(JsonNode array) {
    List<JsonNode> records = new ArrayList<>(array.size());
    for (JsonNode record : array) {
      if (!flat(record)) {
        return null;
      }
      if (!record.isEmpty()) {
        records.add(record);
      }
    }
    return records;
  }

  /**
   * An object whose keys are of 1 to {@link #MAX_KEY} code points, none {@link #RESERVED}, and
   * whose values are text, numbers, {@code true}, {@code false} or {@code null}. A number must be
   * one {@link RowsHash} can write in full: {@code 1e999999999} is eleven characters as sent and a
   * billion written out.
   */
  private static boolean flat(JsonNode record) {
    if (!record.isObject()) {
      return false;
    }
    for (Map.Entry<String, JsonNode> member : record.properties()) {
      String key = member.getKey();
      int length = key.codePointCount(0, key.length());
      JsonNode value = member.getValue();
      if (length < 1
          || length > MAX_KEY
          || RESERVED.contains(key)
          || !(value.isString()
              || value.isBoolean()
              || value.isNull()
              || (value.isNumber() && DescriptionHash.writable(value)))) {
        return false;
      }
    }
    return true;
  }

  /**
   * A rows result, its keys in Decision 15's order: every row has every column, in the columns'
   * order, a key its record lacks as {@code null}. No {@code rule_version}, {@code rules}, {@code
   * sql_hash} or {@code obligations_hash}: no rule of AIsolate's applied.
   */
  private static ObjectNode rowsResult(
      String tool,
      String toolServer,
      Iterable<String> columns,
      List<JsonNode> records,
      boolean truncated) {
    ObjectNode result = JsonNodeFactory.instance.objectNode();
    result.put("entity", tool);
    result.put("row_count", records.size());
    ArrayNode columnNames = result.putArray("columns");
    columns.forEach(columnNames::add);
    ArrayNode rows = result.putArray("rows");
    for (JsonNode record : records) {
      ObjectNode row = rows.addObject();
      for (String column : columns) {
        JsonNode value = record.get(column);
        row.set(column, value == null ? row.nullNode() : value);
      }
    }
    result.put("truncated", truncated);
    result.putNull("labels");
    result.put("data_source", toolServer);
    return result;
  }

  @SuppressWarnings("unchecked")
  private static Rows rows(ObjectNode result) {
    String text = JSON.writeValueAsString(result);
    Map<String, Object> structured = JSON.readValue(text, OBJECT);
    // The rows as the borrower parses them, so the asking side can make the same hash
    List<Map<String, Object>> rows = (List<Map<String, Object>>) structured.get("rows");
    return new Rows(
        text,
        Collections.unmodifiableMap(structured),
        rows.size(),
        RowsHash.of(rows),
        result.get("truncated").booleanValue());
  }

  /**
   * The text blocks but the first that parses to the structured content itself: the protocol has a
   * server send its structured content serialised in a text block too, which would say it twice.
   */
  private static List<String> withoutItsCopy(List<String> texts, JsonNode structured) {
    List<String> rest = new ArrayList<>(texts);
    for (int i = 0; i < rest.size(); i++) {
      if (structured.equals(objectOrArray(rest.get(i)))) {
        rest.remove(i);
        break;
      }
    }
    return rest;
  }

  /**
   * At most {@link #MAX_PASSAGES} passages and {@link #MAX_CHARACTERS} code points between them, in
   * order: a passage past the bound is cut, never inside a character, and the rest left out.
   */
  private static Passages passages(String tool, String toolServer, List<String> candidates) {
    List<String> kept = new ArrayList<>();
    int left = MAX_CHARACTERS;
    boolean truncated = false;
    for (String passage : candidates) {
      if (kept.size() == MAX_PASSAGES || left == 0) {
        truncated = true;
        break;
      }
      int length = passage.codePointCount(0, passage.length());
      if (length > left) {
        kept.add(passage.substring(0, passage.offsetByCodePoints(0, left)));
        truncated = true;
        break;
      }
      kept.add(passage);
      left -= length;
    }
    ObjectNode result = JsonNodeFactory.instance.objectNode();
    result.put("entity", tool);
    result.put("row_count", kept.size());
    ArrayNode texts = result.putArray("passages");
    kept.forEach(texts::add);
    result.put("truncated", truncated);
    result.put("data_source", toolServer);
    String text = JSON.writeValueAsString(result);
    return new Passages(
        text,
        Collections.unmodifiableMap(JSON.readValue(text, OBJECT)),
        kept.size(),
        RowsHash.of(kept.stream().map(passage -> Map.<String, Object>of(TEXT, passage)).toList()),
        truncated);
  }

  private static boolean isTrue(JsonNode flag) {
    return flag != null && flag.isBoolean() && flag.booleanValue();
  }
}
