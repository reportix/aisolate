package com.reportix.aisolate.airlock.domain.connector;

import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * The connector's outside tool server (design section 5.4), always asked as the person: every
 * request carries the grant's token, and the handshake made with it. What the server answers comes
 * to its tools, its result, or one of the words of Decision 12, and nothing of its text more.
 */
public interface ToolServer {

  /** The pages a list follows at most (Decision 10): the tools past them are not offered. */
  int MAX_PAGES = 10;

  /**
   * The server's tools for this grant's person, every page up to ten, the handshake first when none
   * was made.
   */
  Listing list(Grant grant);

  /** tools/call with the arguments as given and no _meta. */
  Called call(Grant grant, String tool, Map<String, Object> arguments);

  /**
   * A tool as the server listed it, each part as it wrote it (null when absent; the name null too
   * when it is no text). Printed by its name alone: the rest is the server's text.
   */
  record ListedTool(String name, JsonNode description, JsonNode inputSchema, JsonNode annotations) {
    @Override
    public String toString() {
      return "ListedTool[name=" + name + "]";
    }
  }

  sealed interface Listing permits Listed, ListFailed {}

  /** cut: the server had more than ten pages, or repeated a cursor. Printed by its counts alone. */
  record Listed(List<ListedTool> tools, int pages, boolean cut) implements Listing {
    public Listed {
      tools = List.copyOf(tools);
    }

    @Override
    public String toString() {
      return "Listed[tools=" + tools.size() + ", pages=" + pages + ", cut=" + cut + "]";
    }
  }

  /** SERVER_UNREACHABLE or SERVER_FAILED. */
  record ListFailed(ConnectorError error) implements Listing {}

  sealed interface Called permits Answered, CallFailed {}

  /**
   * The JSON-RPC result, an object, for the conversion, which reads its {@code isError} as it reads
   * the rest. Printed without it: it is the server's text.
   */
  record Answered(JsonNode result) implements Called {
    @Override
    public String toString() {
      return "Answered[result not shown]";
    }
  }

  /**
   * SERVER_UNREACHABLE, SERVER_FAILED, SERVER_ERROR (a JSON-RPC error), UNREADABLE or TOO_LARGE.
   */
  record CallFailed(ConnectorError error) implements Called {}
}
