package com.reportix.aisolate.airlock.domain.gateway;

import com.reportix.aisolate.airlock.domain.chat.audit.AuditSeal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The assistant's message as it is delivered, which the answer line seals as {@code answer}, with
 * the token counts the model's server reported. A plain answer's message is {@link #set} whole; a
 * stream's is assembled from its chunks as OpenAI's own client assembles it: the role, the text,
 * the refusal, and each tool call by its index, its name and arguments joined from their pieces.
 *
 * <p>{@link #size()} is what {@code answer_bytes} records and {@code maxAnswerBytes} bounds: the
 * UTF-8 length of the canonical JSON of the message ({@link AuditSeal#canonical}), which the answer
 * line's part holds, or of the same with each decimal written in full, as the backend stores a line
 * in clear, whichever is longer ({@link WrittenInFull#length}); a stream's message is built of
 * strings alone, which have no other form. A stream's is kept as it grows, each piece of text
 * measured once, so a stream of many small chunks costs what its text does; {@link #sizeWith} says
 * what it will be with one more chunk, before it is sent.
 */
public final class AnswerAssembly {

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  /** A plain answer's message, as delivered. */
  private ObjectNode whole;

  private long wholeSize;

  private String role;
  private Text content;
  private Text refusal;
  private final TreeMap<Integer, ToolCall> toolCalls = new TreeMap<>();
  private long streamedSize;

  private Integer inputTokens;
  private Integer outputTokens;

  /**
   * A stream's chunk: its first choice's delta, and its {@code usage} when it has one. A null in a
   * delta is nothing delivered.
   *
   * @throws IllegalStateException a plain answer's message was set
   */
  public void add(ObjectNode chunk) {
    if (whole != null) {
      throw new IllegalStateException("a plain answer's message was set");
    }
    Delta delta = Delta.of(chunk);
    streamedSize = sizeAfter(delta);
    apply(delta);
    usage(chunk.get("usage"));
  }

  /**
   * A plain answer's message, as delivered.
   *
   * @param message the {@code choices[0].message} of the {@code chat.completion}; null when none
   *     was delivered
   */
  public void set(ObjectNode message) {
    whole = message;
    wholeSize = message == null ? 0 : WrittenInFull.length(message);
  }

  /**
   * The token counts the model's server reported, its {@code prompt_tokens} and {@code
   * completion_tokens}; a count it did not report stays as it was.
   */
  public void usage(JsonNode usage) {
    if (usage == null || !usage.isObject()) return;
    Integer prompt = count(usage.get("prompt_tokens"));
    Integer completion = count(usage.get("completion_tokens"));
    if (prompt != null) inputTokens = prompt;
    if (completion != null) outputTokens = completion;
  }

  /**
   * Whether every field of the chunk that the message is assembled from has the type it is read as:
   * its {@code choices} a list, the first an object, its {@code delta} an object, the role, the
   * text and the refusal strings, the tool calls a list of objects, each with an integer index,
   * string id and type, and a function object of a string name and arguments. Absent or null is
   * nothing delivered. A chunk that is not readable would reach the caller and not the line.
   */
  public static boolean readable(ObjectNode chunk) {
    JsonNode choices = chunk.get("choices");
    if (absent(choices)) return true;
    if (!choices.isArray()) return false;
    if (choices.isEmpty()) return true;
    if (!choices.get(0).isObject()) return false;
    JsonNode delta = choices.get(0).get("delta");
    if (absent(delta)) return true;
    if (!delta.isObject() || !strings(delta, "role", "content", "refusal")) return false;
    JsonNode calls = delta.get("tool_calls");
    if (absent(calls)) return true;
    if (!calls.isArray()) return false;
    for (JsonNode call : calls) {
      if (!call.isObject() || !strings(call, "id", "type")) return false;
      JsonNode index = call.get("index");
      if (!absent(index) && !(index.isIntegralNumber() && index.canConvertToInt())) return false;
      JsonNode function = call.get("function");
      if (!absent(function) && !(function.isObject() && strings(function, "name", "arguments"))) {
        return false;
      }
    }
    return true;
  }

  /** What {@link #size()} will be once {@code chunk} is added. */
  public long sizeWith(ObjectNode chunk) {
    return whole != null ? wholeSize : sizeAfter(Delta.of(chunk));
  }

  /** The message as delivered; null when nothing was. */
  public ObjectNode message() {
    if (whole != null) return whole;
    if (role == null && content == null && refusal == null && toolCalls.isEmpty()) return null;
    ObjectNode message = NODES.objectNode();
    if (role != null) message.put("role", role);
    if (content != null) message.put("content", content.text.toString());
    if (refusal != null) message.put("refusal", refusal.text.toString());
    if (!toolCalls.isEmpty()) {
      ArrayNode calls = message.putArray("tool_calls");
      toolCalls.values().forEach(call -> calls.add(call.node()));
    }
    return message;
  }

  /** The UTF-8 length of the canonical JSON of {@link #message()}; 0 when nothing was delivered. */
  public long size() {
    return whole != null ? wholeSize : streamedSize;
  }

  /** How many tool calls the model asked for in what was delivered. */
  public int toolCalls() {
    if (whole != null) {
      JsonNode calls = whole.get("tool_calls");
      return calls != null && calls.isArray() ? calls.size() : 0;
    }
    return toolCalls.size();
  }

  /** Null when the model's server reported none. */
  public Integer inputTokens() {
    return inputTokens;
  }

  /** Null when the model's server reported none. */
  public Integer outputTokens() {
    return outputTokens;
  }

  private static boolean absent(JsonNode value) {
    return value == null || value.isNull();
  }

  /** Whether each of these fields of {@code node} is a string, or absent, or null. */
  private static boolean strings(JsonNode node, String... fields) {
    for (String field : fields) {
      JsonNode value = node.get(field);
      if (!absent(value) && !value.isString()) return false;
    }
    return true;
  }

  private static Integer count(JsonNode value) {
    return value != null && value.isIntegralNumber() && value.canConvertToInt()
        ? value.intValue()
        : null;
  }

  /**
   * The size of the message the stream will have once {@code delta} is applied, computed from the
   * sizes kept of what was delivered: the punctuation of the canonical JSON around each text.
   */
  private long sizeAfter(Delta delta) {
    List<Long> entries = new ArrayList<>();
    String nextRole = delta.role() != null ? delta.role() : role;
    if (nextRole != null) entries.add(entry("role", json(nextRole)));
    Long nextContent = Text.sizeWith(content, delta.content());
    if (nextContent != null) entries.add(entry("content", nextContent));
    Long nextRefusal = Text.sizeWith(refusal, delta.refusal());
    if (nextRefusal != null) entries.add(entry("refusal", nextRefusal));
    SortedSet<Integer> indexes = new TreeSet<>(toolCalls.keySet());
    indexes.addAll(delta.toolCalls().keySet());
    if (!indexes.isEmpty()) {
      List<Long> calls = new ArrayList<>();
      for (int index : indexes) {
        calls.add(ToolCall.sizeWith(toolCalls.get(index), delta.toolCalls().get(index)));
      }
      entries.add(entry("tool_calls", list(calls)));
    }
    return entries.isEmpty() ? 0 : list(entries);
  }

  private void apply(Delta delta) {
    if (delta.role() != null) role = delta.role();
    content = Text.append(content, delta.content());
    refusal = Text.append(refusal, delta.refusal());
    delta
        .toolCalls()
        .forEach(
            (index, piece) -> toolCalls.computeIfAbsent(index, i -> new ToolCall()).add(piece));
  }

  /**
   * {@code "key":value}, its value's size given. The keys are the message's own, plain ASCII: their
   * quotes and their letters.
   */
  private static long entry(String key, long value) {
    return key.length() + 2 + 1 + value;
  }

  /** An object or an array of these entries or items: its brackets and the commas between. */
  private static long list(List<Long> sizes) {
    return 2 + sizes.stream().mapToLong(Long::longValue).sum() + Math.max(0, sizes.size() - 1);
  }

  /** The size of a string's canonical JSON, quotes included, as AuditSeal writes it. */
  private static long json(String text) {
    return AuditSeal.canonical(NODES.stringNode(text)).length;
  }

  /** One text the stream delivers in pieces, and the size of its canonical JSON. */
  private static final class Text {

    private final StringBuilder text = new StringBuilder();
    private long size = json("");

    /**
     * The text's size with {@code more} after it; null when there is no text and no more. A
     * character outside the basic plane may come in two pieces, half its surrogate pair in each: a
     * lone half is written as one byte, the pair as four, so the half kept at the end is measured
     * again with what follows it.
     */
    static Long sizeWith(Text text, String more) {
      if (more == null) return text == null ? null : text.size;
      if (text == null) return json(more);
      String tail = text.highSurrogateAtTheEnd();
      return text.size - json(tail) + json(tail + more);
    }

    static Text append(Text text, String more) {
      if (more == null) return text;
      Text appended = text == null ? new Text() : text;
      appended.size = sizeWith(appended, more);
      appended.text.append(more);
      return appended;
    }

    private String highSurrogateAtTheEnd() {
      int last = text.length() - 1;
      return last >= 0 && Character.isHighSurrogate(text.charAt(last))
          ? String.valueOf(text.charAt(last))
          : "";
    }
  }

  /**
   * One tool call as delivered: its id and type as the last piece that had them said, its name and
   * arguments joined from every piece.
   */
  private static final class ToolCall {

    private String id;
    private String type;
    private Text name;
    private Text arguments;

    static long sizeWith(ToolCall call, ToolPiece piece) {
      ToolCall current = call == null ? new ToolCall() : call;
      ToolPiece more = piece == null ? ToolPiece.NONE : piece;
      List<Long> function = new ArrayList<>();
      Long nextArguments = Text.sizeWith(current.arguments, more.arguments());
      if (nextArguments != null) function.add(entry("arguments", nextArguments));
      Long nextName = Text.sizeWith(current.name, more.name());
      if (nextName != null) function.add(entry("name", nextName));
      List<Long> entries = new ArrayList<>();
      if (!function.isEmpty()) entries.add(entry("function", list(function)));
      String nextId = more.id() != null ? more.id() : current.id;
      if (nextId != null) entries.add(entry("id", json(nextId)));
      String nextType = more.type() != null ? more.type() : current.type;
      if (nextType != null) entries.add(entry("type", json(nextType)));
      return list(entries);
    }

    void add(ToolPiece piece) {
      if (piece.id() != null) id = piece.id();
      if (piece.type() != null) type = piece.type();
      name = Text.append(name, piece.name());
      arguments = Text.append(arguments, piece.arguments());
    }

    ObjectNode node() {
      ObjectNode node = NODES.objectNode();
      if (id != null) node.put("id", id);
      if (type != null) node.put("type", type);
      if (name != null || arguments != null) {
        ObjectNode function = node.putObject("function");
        if (name != null) function.put("name", name.text.toString());
        if (arguments != null) function.put("arguments", arguments.text.toString());
      }
      return node;
    }
  }

  /** What one chunk's tool call holds; a field it does not have is null. */
  private record ToolPiece(String id, String type, String name, String arguments) {

    static final ToolPiece NONE = new ToolPiece(null, null, null, null);

    /** Two pieces of one tool call in the same chunk, in their order. */
    ToolPiece then(ToolPiece next) {
      return new ToolPiece(
          next.id != null ? next.id : id,
          next.type != null ? next.type : type,
          joined(name, next.name),
          joined(arguments, next.arguments));
    }

    private static String joined(String first, String second) {
      if (first == null) return second;
      return second == null ? first : first + second;
    }
  }

  /** What one chunk delivers: its first choice's delta, the text fields it has and tool calls. */
  private record Delta(
      String role, String content, String refusal, Map<Integer, ToolPiece> toolCalls) {

    /** What a chunk delivers that it can be read for; a field of another type is none. */
    static Delta of(ObjectNode chunk) {
      JsonNode delta = chunk.path("choices").path(0).path("delta");
      Map<Integer, ToolPiece> calls = new TreeMap<>();
      // An object's fields are no tool calls: only a list's items are read
      JsonNode pieces =
          delta.path("tool_calls").isArray() ? delta.path("tool_calls") : NODES.arrayNode();
      for (int i = 0; i < pieces.size(); i++) {
        JsonNode piece = pieces.get(i);
        JsonNode function = piece.path("function");
        // OpenAI and Ollama number every piece; one without is read by its place in the chunk
        int index = piece.path("index").isIntegralNumber() ? piece.path("index").intValue() : i;
        ToolPiece read =
            new ToolPiece(
                text(piece.get("id")),
                text(piece.get("type")),
                text(function.get("name")),
                text(function.get("arguments")));
        calls.merge(index, read, ToolPiece::then);
      }
      return new Delta(
          text(delta.get("role")), text(delta.get("content")), text(delta.get("refusal")), calls);
    }

    private static String text(JsonNode value) {
      return value != null && value.isString() ? value.stringValue() : null;
    }
  }
}
