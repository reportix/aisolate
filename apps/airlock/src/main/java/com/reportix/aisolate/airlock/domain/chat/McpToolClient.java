package com.reportix.aisolate.airlock.domain.chat;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import java.util.List;
import java.util.Map;

/**
 * One tool server as the chat runtime and the door see it: list the tools, call a tool, relay a
 * call from the door. The implementation authorises every call as the user of the current request;
 * neither the chat runtime nor the door sees, carries or names a credential.
 */
public interface McpToolClient {

  /** One tool as the tool server advertises it: name, description and JSON input schema. */
  record ToolSpec(String name, String description, String inputSchema) {}

  /**
   * A tool server's result to a call relayed from the door, read as far as the door needs it.
   *
   * @param text the result's first text content, as the server wrote it; empty when it has none
   * @param isError the result's {@code isError}
   * @param error for an error result, its category from {@code _meta}: {@code login_refused},
   *     {@code unreachable} or {@code failed}, which is also what any other value reads as; null
   *     for a result
   * @param dataSource the data source {@code _meta} names; null when it names none
   */
  record Relayed(String text, boolean isError, String error, String dataSource) {}

  /**
   * MCP {@code tools/list} with the airlock pin in {@code _meta}. The list is fixed for the pod's
   * life and the same for any admitted token; the airlock decides which names the model sees.
   *
   * @throws ToolCallFailedException the server could not be reached or rejected the request
   */
  List<ToolSpec> listTools(AirlockDefinition airlock);

  /**
   * MCP {@code tools/call}. Returns the text content of the result, the evidence JSON. The
   * airlock's id travels in {@code _meta.airlock}: the tool server loads its rules at the revision
   * in {@code _meta.revision} and applies them to the user named in the token. The airlock is
   * passed whole, never as a string, so its id cannot be confused with or derived from a
   * model-supplied argument.
   *
   * @throws ToolCallFailedException when the tool server flags the result as an error; its {@code
   *     _meta} {@code error} and {@code data_source} say why and where
   */
  String callTool(String toolName, Map<String, Object> arguments, AirlockDefinition airlock);

  /**
   * MCP {@code tools/call} for the door: the version's pin and {@code "door": true} in {@code
   * _meta}, so the tool server admits the token by the airlock's tool callers, and the bearer of
   * the current request, as for any call. The tool server's error result is an answer for the
   * door's caller, so it is returned, not thrown.
   *
   * @throws ToolCallFailedException the server could not be reached or rejected the request; its
   *     message is one of the fixed sentences, never what the server or the transport said
   */
  Relayed relay(String toolName, Map<String, Object> arguments, AirlockDefinition airlock);
}
