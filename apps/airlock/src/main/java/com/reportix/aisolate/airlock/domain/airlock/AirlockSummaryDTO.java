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
 *     history at its chat versions; a gateway keeps none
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
   * @param kind {@link #CHAT} or {@link #GATEWAY}
   * @param endpoint where a chat client posts its messages; a gateway's OpenAI base URL, which an
   *     OpenAI client appends its paths to
   * @param tools the tools a chat version's model may call; null for a gateway, and then left out
   * @param toolsEndpoint the door, where an MCP client lists and calls a chat version's tools;
   *     null, and then left out, unless the door admits the asking token, and always for a gateway,
   *     which runs no tool
   * @param models the models a gateway serves, in its order, by the ids a request names; null for a
   *     chat version, and then left out, so a chat version is listed as it was
   */
  public record Version(
      String version,
      String description,
      String kind,
      String endpoint,
      @JsonInclude(JsonInclude.Include.NON_NULL) List<String> tools,
      @JsonProperty("tools_endpoint") @JsonInclude(JsonInclude.Include.NON_NULL)
          String toolsEndpoint,
      @JsonInclude(JsonInclude.Include.NON_NULL) List<String> models) {

    public static final String CHAT = "chat";
    public static final String GATEWAY = "gateway";
  }
}
