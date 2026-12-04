package com.reportix.aisolate.airlock.domain.airlock;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * What a chat client may see of an airlock: enough to pick a version and post to it, and, for a
 * token its door admits, to reach a version's tools.
 *
 * @param space the id of its space, which its endpoints name
 * @param conversations whether it keeps conversations, so a client may name them and ask for
 *     history
 * @param versions in version order; none before its first deploy
 */
public record AirlockSummaryDTO(
    String id,
    String space,
    String name,
    String description,
    boolean conversations,
    List<Version> versions) {

  /**
   * @param endpoint where a chat client posts its messages
   * @param tools the tools its model may call
   * @param toolsEndpoint the door, where an MCP client lists and calls those tools; null, and then
   *     left out, unless the door admits the asking token
   */
  public record Version(
      String version,
      String description,
      String endpoint,
      List<String> tools,
      @JsonProperty("tools_endpoint") @JsonInclude(JsonInclude.Include.NON_NULL)
          String toolsEndpoint) {}
}
