package com.reportix.aisolate.backend.domain.airlock;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.reportix.aisolate.config.AirlockDocument;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

/**
 * One outside tool server an airlock defines, by the id its connectors name: its address, the
 * audience its tokens name, and the client of the exchange at the identity provider, none for
 * AIsolate's own. The client's secret is write-only: typed once, Jackson never serialises it, so it
 * reaches neither a stored definition nor a response nor a log line; {@code secret_ref} names the
 * Secret that holds it.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ToolServerFormDTO(
    String id,
    String url,
    String audience,
    String clientId,
    String secretRef,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String clientSecret) {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  public ToolServerFormDTO {
    id = strip(id);
    url = strip(url);
    audience = strip(audience);
    secretRef = strip(secretRef);
    // A blank text of a form is none: the client of the exchange is then AIsolate's own. The
    // loader's sentence for a blank clientId is for a document, where it was written so.
    clientId = clientId == null || clientId.isBlank() ? null : clientId.strip();
  }

  /** The row as the airlock's document holds it: the secret stays in its Secret. */
  public AirlockDocument.ToolServer toToolServer() {
    return new AirlockDocument.ToolServer(
        id, url, audience, clientId, secretRef.isEmpty() ? null : secretRef);
  }

  /** The row as the API returns it, so no secret reaches a log line through it. */
  @Override
  public String toString() {
    return "ToolServerFormDTO" + JSON.writeValueAsString(this);
  }

  private static String strip(String s) {
    return s == null ? "" : s.strip();
  }
}
