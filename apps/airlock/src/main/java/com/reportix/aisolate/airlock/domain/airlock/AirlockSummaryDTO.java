package com.reportix.aisolate.airlock.domain.airlock;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * What a chat client may see of an airlock: enough to pick a version and post to it.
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
   * @param models the models a gateway serves, in its order, by the ids a request names; null for a
   *     chat version, and then left out, so a chat version is listed as it was
   */
  public record Version(
      String version,
      String description,
      String kind,
      String endpoint,
      @JsonInclude(JsonInclude.Include.NON_NULL) List<String> tools,
      @JsonInclude(JsonInclude.Include.NON_NULL) List<String> models) {

    public static final String CHAT = "chat";
    public static final String GATEWAY = "gateway";
  }
}
