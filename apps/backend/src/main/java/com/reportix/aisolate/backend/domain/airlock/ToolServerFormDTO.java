package com.reportix.aisolate.backend.domain.airlock;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.reportix.aisolate.config.AirlockDocument;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

/**
 * One outside tool server an airlock defines, by the id its connectors name: its address, the
 * audience its tokens name, and the client of the exchange at the identity provider, none for
 * AIsolate's own. The client's secret is write-only: typed once, Jackson never serialises it, so it
 * reaches neither a stored definition nor a response nor a log line. It becomes a Secret the
 * airlock owns, under the key {@code clientSecret}, and {@code secret_ref} its name ({@link
 * DataSourceSecrets}), kept until a typed secret replaces it; another client asks for it again.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ToolServerFormDTO(
    String id,
    String url,
    String audience,
    String clientId,
    String secretRef,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String clientSecret)
    implements SecretRow<ToolServerFormDTO> {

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

  /** A typed secret replaces the row's Secret; a blank one keeps it. */
  @Override
  public boolean bringsCredentials() {
    return clientSecret != null && !clientSecret.isBlank();
  }

  @Override
  public ToolServerFormDTO withSecretRef(String ref) {
    return new ToolServerFormDTO(id, url, audience, clientId, ref, clientSecret);
  }

  @Override
  public Map<String, String> secretData() {
    return Map.of("clientSecret", clientSecret);
  }

  @Override
  public String listField() {
    return "tool_servers";
  }

  @Override
  public String credentialField() {
    return "client_secret";
  }

  @Override
  public String secretKind() {
    return "ts";
  }

  /**
   * The secret goes to the identity provider alone, never to the tool server's address, and is the
   * secret of the client {@code client_id} names, AIsolate's own when none: a new address or
   * audience keeps it, another client asks for it again.
   */
  @Override
  public String boundTo() {
    return clientId == null ? "" : clientId;
  }

  @Override
  public String boundField() {
    return "client_id";
  }

  /**
   * A new tool server needs its secret, typed or kept: a row with neither, in the API's words. A
   * row's {@code secret_ref} counts however it was set; {@link DataSourceSecrets#problems} judges
   * the name.
   */
  public static List<String> credentialProblems(List<ToolServerFormDTO> rows) {
    List<String> errors = new ArrayList<>();
    for (int i = 0; i < rows.size(); i++) {
      ToolServerFormDTO row = rows.get(i);
      if (!row.bringsCredentials() && row.secretRef().isEmpty()) {
        errors.add("tool_servers[" + i + "].client_secret: required");
      }
    }
    return errors;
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
