package com.reportix.aisolate.identity;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * What every AIsolate process says about itself to callers ({@code aisolate.*}). The identity
 * provider itself is configured through Spring Security's resource-server properties.
 *
 * @param publicUrl builds endpoint links and the 401 challenge
 * @param rolesClaim dot path of the roles claim in the customer's tokens: the AIsolate UI roles and
 *     the roles the rules and handlers see
 * @param cors browser origins allowed to call the API; the token decides, not the origin
 */
@ConfigurationProperties("aisolate")
public record IdentityProperties(
    String publicUrl,
    @DefaultValue(Principal.DEFAULT_ROLES_CLAIM) String rolesClaim,
    @DefaultValue Cors cors) {

  public record Cors(@DefaultValue("*") List<String> allowedOrigins) {}

  /**
   * The endpoint of one airlock version: the URL a chat client posts its messages to.
   *
   * @param version the version's label within the airlock, for example {@code v1}
   */
  public String chatEndpoint(String spaceId, String airlockId, String version) {
    return versionUrl(spaceId, airlockId, version) + "/chat";
  }

  /**
   * The OpenAI base URL of one gateway: an OpenAI client is given it and appends {@code
   * /chat/completions} and {@code /models}.
   *
   * @param version the gateway's label within the airlock
   */
  public String gatewayEndpoint(String spaceId, String airlockId, String version) {
    return versionUrl(spaceId, airlockId, version) + SecurityConfig.OPENAI_BASE_PATH;
  }

  /**
   * The door of one airlock version: the URL an MCP client lists and calls its tools at, beside its
   * chat endpoint, so the version's own Ingress rule routes both.
   *
   * @param version the version's label within the airlock, for example {@code v1}
   */
  public String toolsEndpoint(String spaceId, String airlockId, String version) {
    return versionUrl(spaceId, airlockId, version) + "/mcp";
  }

  private String versionUrl(String spaceId, String airlockId, String version) {
    return publicUrl + "/v1/spaces/" + spaceId + "/airlocks/" + airlockId + "/versions/" + version;
  }
}
