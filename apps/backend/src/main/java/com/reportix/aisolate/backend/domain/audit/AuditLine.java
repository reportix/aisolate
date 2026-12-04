package com.reportix.aisolate.backend.domain.audit;

import com.reportix.aisolate.config.AuditText;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * One audit line as stored: its canonical JSON (keys sorted, compact, decimals as written), the
 * digest an exact repeat shares, and the columns read from it. The columns are a function of the
 * body alone, so verify can tell a column changed behind the body's back.
 */
public record AuditLine(String body, String digest, Columns columns) {

  /** What the hash of an airlock's first line chains to. */
  public static final String GENESIS = "0".repeat(64);

  /** A gateway's line written before the model is called, and so without an outcome. */
  public static final String GATEWAY_REQUEST = "gateway_request";

  /** A gateway's line written when the call ends. */
  public static final String GATEWAY_ANSWER = "gateway_answer";

  /**
   * A question at the chat, a request refused, a client's call at the door, and a gateway's two
   * lines.
   */
  static final List<String> EVENTS =
      List.of("exchange", "refusal", "tool_call", GATEWAY_REQUEST, GATEWAY_ANSWER);

  /** An airlock's, of an exchange, a refusal and a call at the door. */
  private static final List<String> AIRLOCK_OUTCOMES =
      List.of("answered", "dont_know", "refused", "error");

  /**
   * A gateway answer line's: how the call it relayed ended. A gateway judges no answer, and a
   * request it refuses writes a refusal line.
   */
  private static final List<String> ANSWER_OUTCOMES =
      List.of("answered", "upstream_error", "cut", "aborted", "timeout");

  /** Every outcome a stored line can have, which the list filters by. */
  static final List<String> OUTCOMES =
      Stream.concat(AIRLOCK_OUTCOMES.stream(), ANSWER_OUTCOMES.stream()).distinct().toList();

  /**
   * The text modes: a pod seals a line's text; a development install's pod, and a line stored
   * before sealing, have it in clear.
   */
  static final String SEALED = AuditText.SEALED.json();

  static final String CLEAR = AuditText.CLEAR.json();

  /**
   * The line's parts a pod seals, besides each tool call's arguments: an exchange's question,
   * answer and grounding, a gateway request line's request, a gateway answer line's answer.
   */
  private static final List<String> PARTS = List.of("question", "answer", "grounding", "request");

  /**
   * A person's key, as the key directory names it: the list's key_id filter takes this form too.
   */
  static final Pattern KEY_ID = Pattern.compile("pk_[0-9a-f]{16}");

  /**
   * What a chained body is written and read with: keys sorted at every depth, compact, decimals as
   * written, a key given twice refused. The record of openings writes its bodies with it too, so
   * both chains hash one canonical form.
   */
  public static final JsonMapper CANONICAL =
      JsonMapper.builder()
          .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
          .build();

  /**
   * The columns of {@code audit_events} besides id, received_at and the chain's: the readable part
   * of the line, none of its text.
   *
   * @param outcome null on a gateway's request line, written before the model is called
   * @param keyId the person's key the text is sealed with; null on a clear line
   * @param textMode {@code sealed}, or {@code clear} for a line stored before sealing or a
   *     development install's
   * @param modelId the gateway's model id on a gateway's line, its {@code model.id}; null on an
   *     exchange or a refusal, whose model has none
   */
  public record Columns(
      Instant ts,
      String space,
      String airlock,
      String version,
      String revision,
      String event,
      String traceId,
      String user,
      String client,
      String outcome,
      String reason,
      String keyId,
      String textMode,
      Integer sourced,
      Integer computed,
      Integer unsourced,
      Integer mismatch,
      Integer inputTokens,
      Integer outputTokens,
      Long durationMs,
      String modelId) {}

  /**
   * @param install whether the install seals its lines' text: what decides if a clear line is taken
   * @throws AuditException 400 when {@code json} is no audit line: no object, or no {@code ts},
   *     {@code event}, {@code space}, {@code airlock} or {@code version} of the kinds the pods
   *     write, or not the outcome its event has ({@link #requireOutcome}); and when its text is not
   *     as the install takes it ({@link #requireText})
   */
  public static AuditLine parse(String json, AuditText install) {
    Map<String, Object> line;
    try {
      line = read(json);
    } catch (JacksonException | ClassCastException e) {
      throw AuditException.invalid("not a JSON object");
    }
    Columns columns = columnsOf(line);
    if (columns.ts() == null) throw AuditException.invalid("ts: required, an ISO-8601 instant");
    if (!in(EVENTS, columns.event())) throw AuditException.invalid("event: " + oneOf(EVENTS));
    requireOutcome(line, columns.event(), columns.outcome());
    required("space", columns.space());
    required("airlock", columns.airlock());
    required("version", columns.version());
    requireText(line, install);
    String body = CANONICAL.writeValueAsString(line);
    return new AuditLine(body, sha256(body), columns);
  }

  /**
   * A gateway's request line is written before the model is called: it has no outcome, not even a
   * null one, which a column would read as none. A gateway's answer line has the outcomes of a call
   * it relays, an airlock's lines those of an exchange.
   */
  private static void requireOutcome(Map<String, Object> line, String event, String outcome) {
    switch (event) {
      case GATEWAY_REQUEST -> {
        if (line.containsKey("outcome")) {
          throw AuditException.invalid("outcome: none on a " + GATEWAY_REQUEST);
        }
      }
      case GATEWAY_ANSWER -> {
        if (!in(ANSWER_OUTCOMES, outcome)) {
          throw AuditException.invalid("outcome: " + oneOf(ANSWER_OUTCOMES));
        }
      }
      default -> {
        if (!in(AIRLOCK_OUTCOMES, outcome)) {
          throw AuditException.invalid("outcome: " + oneOf(AIRLOCK_OUTCOMES));
        }
      }
    }
  }

  /** An immutable list's contains throws on null, which a line without the field gives. */
  private static boolean in(List<String> values, String value) {
    return value != null && values.contains(value);
  }

  /** {@code a, b or c}. */
  static String oneOf(List<String> values) {
    return String.join(", ", values.subList(0, values.size() - 1)) + " or " + values.getLast();
  }

  /** Whether the event is one of a gateway's two lines. */
  static boolean isGateway(String event) {
    return GATEWAY_REQUEST.equals(event) || GATEWAY_ANSWER.equals(event);
  }

  /**
   * A sealed line is taken in either install, checked alike: a pod of an install switched to clear
   * may still hold lines it sealed before. A clear line only in a development install, and only
   * when it says it is clear and holds no seal, so no line is ever stored as both, and a gateway's
   * the text of its kind ({@link #requireGatewayText}). A sealing install's table takes no
   * question, answer, grounding, request or tool arguments in clear.
   */
  private static void requireText(Map<String, Object> line, AuditText install) {
    Object text = line.get("text");
    if (SEALED.equals(text)) {
      requireSealed(line);
    } else if (install != AuditText.CLEAR) {
      throw AuditException.invalid("text: sealed is required");
    } else if (!CLEAR.equals(text)) {
      throw AuditException.invalid("text: sealed or clear is required");
    } else if (line.containsKey("sealed")) {
      // A key alone, its value null included, as on a sealed line
      throw AuditException.invalid("sealed: not on a clear line");
    } else {
      requireGatewayText(text(line.get("event")), line);
    }
  }

  /**
   * A gateway's clear line holds its own text and no other, as its seal holds its own part: a
   * request line its {@code request}, always; an answer line its {@code answer}, null when nothing
   * was delivered. Neither holds an exchange's question or grounding, nor the other line's text, so
   * a reader finds a gateway's text where its kind puts it.
   */
  private static void requireGatewayText(String event, Map<String, Object> line) {
    if (GATEWAY_REQUEST.equals(event) && line.get("request") == null) {
      throw AuditException.invalid("request: required on a " + GATEWAY_REQUEST);
    }
    for (String other : notOn(event)) {
      if (line.containsKey(other)) throw AuditException.invalid(other + ": none on a " + event);
    }
  }

  /**
   * A sealed line: it carries none of the parts a pod seals and carries the seal they went into. No
   * more is checked: the readable fields are stored as the pod wrote them. A refusal names a field,
   * never its value.
   */
  private static void requireSealed(Map<String, Object> line) {
    // A key alone, its value null included: a sealed line has none of them
    for (String part : PARTS) {
      if (line.containsKey(part)) throw AuditException.invalid(part + ": not on a sealed line");
    }
    Object tools = line.get("tools");
    List<?> calls = tools instanceof List<?> list ? list : List.of();
    for (int i = 0; i < calls.size(); i++) {
      if (calls.get(i) instanceof Map<?, ?> call && call.containsKey("args")) {
        throw AuditException.invalid("tools[" + i + "].args: not on a sealed line");
      }
    }
    if (!(line.get("sealed") instanceof Map<?, ?> seal)) {
      throw AuditException.invalid("sealed: an object is required");
    }
    if (!Integer.valueOf(1).equals(seal.get("v"))) {
      throw AuditException.invalid("sealed: v must be 1");
    }
    if (!(seal.get("key_id") instanceof String keyId && KEY_ID.matcher(keyId).matches())) {
      throw AuditException.invalid("sealed: key_id must be pk_ and 16 hex digits");
    }
    if (!(seal.get("wrapped_key") instanceof String wrapped && !wrapped.isBlank())) {
      throw AuditException.invalid("sealed: wrapped_key must be a non-blank string");
    }
    if (!(seal.get("parts") instanceof Map<?, ?> parts)) {
      throw AuditException.invalid("sealed: parts must be an object");
    }
    for (String part : PARTS) {
      if (parts.containsKey(part) && !(parts.get(part) instanceof Map)) {
        throw AuditException.invalid("sealed: parts." + part + " must be an object");
      }
    }
    requireGatewayParts(text(line.get("event")), parts);
    // One part per tool call, [] without one; a tools that is no array has no count to match
    int count = tools == null ? 0 : tools instanceof List<?> list ? list.size() : -1;
    if (!(parts.get("tools") instanceof List<?> toolParts) || toolParts.size() != count) {
      throw AuditException.invalid("sealed: parts.tools must be an array as long as tools");
    }
    for (int i = 0; i < toolParts.size(); i++) {
      if (toolParts.get(i) != null && !(toolParts.get(i) instanceof Map)) {
        throw AuditException.invalid("sealed: parts.tools[" + i + "] must be null or an object");
      }
    }
  }

  /**
   * A gateway's line seals its own part and no other: a request line its {@code request}, always;
   * an answer line its {@code answer}, or none when the answer passed its limit and was not
   * delivered. Neither seals an exchange's question or grounding, nor the other line's part.
   */
  private static void requireGatewayParts(String event, Map<?, ?> parts) {
    if (GATEWAY_REQUEST.equals(event) && !parts.containsKey("request")) {
      throw AuditException.invalid("sealed: parts.request is required on a " + GATEWAY_REQUEST);
    }
    for (String other : notOn(event)) {
      if (parts.containsKey(other)) {
        throw AuditException.invalid("sealed: parts." + other + ": none on a " + event);
      }
    }
  }

  /**
   * The texts a gateway's line never holds, sealed or clear: an exchange's question and grounding,
   * and the other line's; none for an airlock's line.
   */
  private static List<String> notOn(String event) {
    if (GATEWAY_REQUEST.equals(event)) return List.of("question", "answer", "grounding");
    if (GATEWAY_ANSWER.equals(event)) return List.of("question", "grounding", "request");
    return List.of();
  }

  /** The columns a stored body gives, for verify. */
  public static Columns columnsOf(String body) {
    return columnsOf(read(body));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> read(String json) {
    return (Map<String, Object>) CANONICAL.readValue(json, LinkedHashMap.class);
  }

  private static Columns columnsOf(Map<String, Object> line) {
    Map<?, ?> figures = line.get("figures") instanceof Map<?, ?> m ? m : Map.of();
    Map<?, ?> model = line.get("model") instanceof Map<?, ?> m ? m : Map.of();
    Map<?, ?> seal = line.get("sealed") instanceof Map<?, ?> m ? m : Map.of();
    return new Columns(
        instant(line.get("ts")),
        text(line.get("space")),
        text(line.get("airlock")),
        text(line.get("version")),
        text(line.get("revision")),
        text(line.get("event")),
        text(line.get("trace_id")),
        text(line.get("user")),
        text(line.get("client")),
        text(line.get("outcome")),
        text(line.get("reason")),
        text(seal.get("key_id")),
        // A line stored before sealing names no mode
        SEALED.equals(line.get("text")) ? SEALED : CLEAR,
        integer(figures.get("sourced")),
        integer(figures.get("computed")),
        integer(figures.get("unsourced")),
        integer(figures.get("mismatch")),
        integer(model.get("input_tokens")),
        integer(model.get("output_tokens")),
        line.get("duration_ms") instanceof Number n && whole(n) ? n.longValue() : null,
        isGateway(text(line.get("event"))) ? text(model.get("id")) : null);
  }

  /** The chain: {@code sha256(prev_hash || body)}, both as text. */
  public static String chain(String prevHash, String body) {
    return sha256(prevHash + body);
  }

  static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String text(Object value) {
    return value instanceof String s ? s : null;
  }

  private static void required(String field, String value) {
    if (value == null || value.isBlank()) throw AuditException.invalid(field + ": required");
  }

  /** Microseconds, as PostgreSQL keeps a timestamp. */
  private static Instant instant(Object value) {
    if (!(value instanceof String s)) return null;
    try {
      return Instant.parse(s).truncatedTo(ChronoUnit.MICROS);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private static Integer integer(Object value) {
    return value instanceof Number n
            && whole(n)
            && n.longValue() >= Integer.MIN_VALUE
            && n.longValue() <= Integer.MAX_VALUE
        ? n.intValue()
        : null;
  }

  private static boolean whole(Number n) {
    return n instanceof Integer
        || n instanceof Long
        || (n instanceof BigInteger b && b.bitLength() < 64)
        || (n instanceof BigDecimal d && d.scale() <= 0 && d.toBigInteger().bitLength() < 64);
  }
}
