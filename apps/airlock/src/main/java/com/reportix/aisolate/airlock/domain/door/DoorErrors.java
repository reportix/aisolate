package com.reportix.aisolate.airlock.domain.door;

import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse.JSONRPCError;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The JSON-RPC errors the door writes itself, worded as both runtimes word them: the body's faults
 * (400, with no id, since a request that is no request has none to answer), and the refusals of a
 * request admission let through (200, answering its id). Every other answer is the MCP server's,
 * written by the SDK.
 */
public final class DoorErrors {

  /** A body that is not JSON. */
  public static final JSONRPCError PARSE_ERROR = new JSONRPCError(-32700, "Parse error");

  /**
   * Not one request object with {@code "jsonrpc": "2.0"}, a string {@code method} and, when it has
   * one, a string or integer {@code id}: a batch, a response, a scalar.
   */
  public static final JSONRPCError INVALID_REQUEST = new JSONRPCError(-32600, "Invalid Request");

  /**
   * A {@code tools/call} whose {@code params} is no object with a string {@code name} within MCP's
   * tool-name grammar and an absent or object {@code arguments}, or whose arguments nest deeper
   * than its line holds them ({@link DoorRequest#MAX_ARGUMENTS_DEPTH}).
   */
  public static final JSONRPCError INVALID_PARAMS = new JSONRPCError(-32602, "Invalid params");

  /** An {@code MCP-Protocol-Version} header naming a version the door does not speak. */
  public static JSONRPCError unsupportedProtocolVersion(String version) {
    return new JSONRPCError(-32600, "Unsupported protocol version: " + version);
  }

  /** A method the door does not serve: anything but the handshake, the list and a call. */
  public static JSONRPCError methodNotFound(String method) {
    return new JSONRPCError(-32601, "Method not found: " + method);
  }

  /** A call to a tool the version does not list. */
  public static JSONRPCError unknownTool(String name) {
    return new JSONRPCError(-32602, "Unknown tool: " + name);
  }

  /**
   * A call past what a person may make in a minute: the install's figure, never the pod's share.
   */
  public static JSONRPCError limitReached(int callsPerMinute) {
    return new JSONRPCError(
        -32000, "Tool call limit reached: " + callsPerMinute + " calls per minute");
  }

  /**
   * A list or a call while the version's tools could not be listed yet: the MCP server could not be
   * reached or rejected the listing. {@code sentence} is the pod's fixed one, never the cause's.
   */
  public static JSONRPCError toolsUnlisted(String sentence) {
    return new JSONRPCError(-32603, sentence);
  }

  /**
   * The whole response: {@code jsonrpc}, {@code id} (null included), {@code error} with {@code
   * code} and {@code message}, in that order. Written here rather than by the SDK's mapper, which
   * leaves a null id out.
   */
  public static Map<String, Object> response(Object id, JSONRPCError error) {
    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("code", error.code());
    detail.put("message", error.message());
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("jsonrpc", "2.0");
    body.put("id", id);
    body.put("error", detail);
    return body;
  }

  private DoorErrors() {}
}
