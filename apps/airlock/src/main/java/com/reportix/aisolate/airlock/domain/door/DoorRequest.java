package com.reportix.aisolate.airlock.domain.door;

import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse.JSONRPCError;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamWriteConstraints;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One JSON-RPC message to the door, read before anything else is asked of it: what admission, the
 * door's own checks and the SDK need, and nothing more. The SDK is handed a request built from this
 * reading alone, never the body, so a field the door does not read (a call's own {@code _meta}, an
 * {@code initialize}'s capabilities) can neither break a request nor change what is relayed. A body
 * that is no such message is refused here, before the buffer, the version or the token's person are
 * looked at, so it leaves no line.
 *
 * @param id the request's id, a string or an integer that fits a {@code long}; null for a
 *     notification
 * @param method the JSON-RPC method, as sent
 * @param tool for {@code tools/call}, the tool it names, within MCP's tool-name grammar; null for
 *     any other method
 * @param arguments for {@code tools/call}, the arguments it sends, {@code {}} when it sends none;
 *     null for any other method. Numbers keep their exact value: a decimal is a {@code BigDecimal}
 * @param notification true when the message has no id: nothing answers it
 * @param protocolVersion for {@code initialize}, the protocol version it offers when it offers one
 *     as text; null otherwise, which the SDK answers with the latest
 */
public record DoorRequest(
    Object id,
    String method,
    String tool,
    Map<String, Object> arguments,
    boolean notification,
    String protocolVersion) {

  public static final String INITIALIZE = "initialize";

  public static final String TOOLS_CALL = "tools/call";

  /**
   * How deep a call's arguments may nest, the arguments themselves the first level: as deep as the
   * call's line holds them. Jackson writes 500 levels at most, and the line puts three above them
   * (the line, its {@code tools} and the call's entry), one more than the request does (the request
   * and its {@code params}), so arguments the reader takes one level deeper would be relayed with a
   * line that cannot be written in clear. They are refused when the request is read, so no call
   * goes out without its record.
   */
  public static final int MAX_ARGUMENTS_DEPTH = StreamWriteConstraints.DEFAULT_MAX_DEPTH - 3;

  /**
   * Decimals as {@code BigDecimal}, so an argument is relayed and sealed as the value sent; a
   * second value after the first is no single message.
   */
  private static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};

  /**
   * MCP's tool names: 1 to 128 ASCII letters, digits, {@code _}, {@code .} and {@code -}, matched
   * against the whole name. A name outside it is no tool's, and the line of a refused call would
   * carry it in clear, so the caller's text is refused before it can reach one.
   */
  private static final Pattern TOOL_NAME = Pattern.compile("[A-Za-z0-9_.-]{1,128}");

  /**
   * A body the door refuses before admission, with the status and the JSON-RPC error it answers.
   * Its message is the error's, never the body's text.
   */
  public static final class Malformed extends RuntimeException {

    private final int status;
    private final JSONRPCError error;

    public Malformed(int status, JSONRPCError error) {
      super(error.message(), null, false, false);
      this.status = status;
      this.error = error;
    }

    public int status() {
      return status;
    }

    public JSONRPCError error() {
      return error;
    }
  }

  /**
   * The body's text: UTF-8, read strictly. Bytes that are no UTF-8 anywhere in it are no JSON text,
   * never replaced with U+FFFD, so the arguments a refused call's line seals are those sent.
   *
   * @throws Malformed 400 with {@link DoorErrors#PARSE_ERROR}
   */
  public static String text(byte[] body) {
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(body))
          .toString();
    } catch (CharacterCodingException notUtf8) {
      throw new Malformed(400, DoorErrors.PARSE_ERROR);
    }
  }

  /**
   * @throws Malformed 400 with {@link DoorErrors#PARSE_ERROR} for a body that is not JSON, {@link
   *     DoorErrors#INVALID_REQUEST} for one that is not one request object, {@link
   *     DoorErrors#INVALID_PARAMS} for a {@code tools/call} without its name, with a name outside
   *     MCP's tool-name grammar, with arguments that are no object, or with arguments nested deeper
   *     than {@value #MAX_ARGUMENTS_DEPTH} levels
   */
  public static DoorRequest parse(String body) {
    JsonNode message;
    try {
      message = JSON.readTree(body);
    } catch (JacksonException notJson) {
      throw new Malformed(400, DoorErrors.PARSE_ERROR);
    }
    if (message == null || message.isMissingNode()) {
      throw new Malformed(400, DoorErrors.PARSE_ERROR);
    }
    if (!message.isObject()
        || !(message.get("jsonrpc") instanceof JsonNode version
            && version.isString()
            && "2.0".equals(version.asString()))
        || !(message.get("method") instanceof JsonNode named && named.isString())) {
      throw new Malformed(400, DoorErrors.INVALID_REQUEST);
    }
    boolean notification = !message.has("id");
    Object id = notification ? null : idOf(message.get("id"));
    String method = message.get("method").asString();
    JsonNode params = message.get("params");
    if (!TOOLS_CALL.equals(method)) {
      return new DoorRequest(id, method, null, null, notification, offeredVersion(method, params));
    }
    if (params == null
        || !params.isObject()
        || !(params.get("name") instanceof JsonNode tool
            && tool.isString()
            && isToolName(tool.asString()))
        || (params.has("arguments") && !params.get("arguments").isObject())) {
      throw new Malformed(400, DoorErrors.INVALID_PARAMS);
    }
    // Arguments the line could not hold would be relayed with no record of them: refused here, as
    // arguments that are no object are, so nothing after the reading sees the call
    if (params.has("arguments") && depthOf(params.get("arguments")) > MAX_ARGUMENTS_DEPTH) {
      throw new Malformed(400, DoorErrors.INVALID_PARAMS);
    }
    Map<String, Object> arguments =
        params.has("arguments") ? JSON.convertValue(params.get("arguments"), OBJECT) : Map.of();
    return new DoorRequest(
        id, method, params.get("name").asString(), arguments, notification, null);
  }

  /**
   * Levels of objects and arrays, {@code value} the first, as Jackson counts them; measured without
   * recursion, so no depth the reader takes can exhaust the stack.
   */
  private static int depthOf(JsonNode value) {
    int deepest = 0;
    Deque<Map.Entry<JsonNode, Integer>> pending = new ArrayDeque<>();
    pending.push(Map.entry(value, 1));
    while (!pending.isEmpty()) {
      Map.Entry<JsonNode, Integer> next = pending.pop();
      int depth = next.getValue();
      deepest = Math.max(deepest, depth);
      for (JsonNode child : next.getKey().values()) {
        if (child.isContainer()) {
          pending.push(Map.entry(child, depth + 1));
        }
      }
    }
    return deepest;
  }

  /** What an {@code initialize} offers as text; anything else offers nothing. */
  private static String offeredVersion(String method, JsonNode params) {
    if (INITIALIZE.equals(method)
        && params != null
        && params.get("protocolVersion") instanceof JsonNode offered
        && offered.isString()) {
      return offered.asString();
    }
    return null;
  }

  /**
   * Whether this is a tool name in MCP's grammar: what a call may name, and so what the door may
   * list.
   */
  public static boolean isToolName(String name) {
    return TOOL_NAME.matcher(name).matches();
  }

  /**
   * MCP's ids: a string or an integer, never null; anything else is no request. An integer beyond a
   * {@code long} too: the SDK's request takes a string, an {@code Integer} or a {@code Long} alone,
   * so the door could not answer it.
   */
  private static Object idOf(JsonNode id) {
    if (id.isString()) {
      return id.asString();
    }
    if (id.isIntegralNumber() && id.canConvertToLong()) {
      return id.numberValue();
    }
    throw new Malformed(400, DoorErrors.INVALID_REQUEST);
  }
}
