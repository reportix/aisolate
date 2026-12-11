package com.reportix.aisolate.airlock.infrastructure.connector;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * A connector's pod's tool server ({@code aisolate.connector.*}), as the controller renders it for
 * a connector and no other version (design section 5.1): {@code AISOLATE_CONNECTOR_TOOL_SERVER},
 * {@code _URL}, {@code _AUDIENCE}, {@code _CLIENT_ID}, {@code _CLIENT_SECRET}, {@code _TOKEN_URI}
 * and {@code _MAX_ANSWER_BYTES}. Each is empty or null when not given.
 *
 * @param toolServer the tool server's id, which the connector's block names
 * @param url the tool server's address, which the exchanged token goes to alone
 * @param audience the tool server's audience, always asked for in the exchange
 * @param clientId the client the exchange authenticates as; empty: the pod's one audience
 * @param clientSecret that client's secret, which goes to the token endpoint alone
 * @param tokenUri the identity provider's token endpoint; empty: the issuer's discovery document
 *     names it
 * @param maxAnswerBytes the most bytes an answer of the tool server may hold
 */
@ConfigurationProperties("aisolate.connector")
public record ConnectorProperties(
    String toolServer,
    String url,
    String audience,
    String clientId,
    String clientSecret,
    String tokenUri,
    @DefaultValue("262144") long maxAnswerBytes) {

  /** Without the secret: whether one was given, never what. */
  @Override
  public String toString() {
    return "ConnectorProperties[toolServer="
        + toolServer
        + ", url="
        + url
        + ", audience="
        + audience
        + ", clientId="
        + clientId
        + ", clientSecret="
        + (given(clientSecret) ? "given" : "none")
        + ", tokenUri="
        + tokenUri
        + ", maxAnswerBytes="
        + maxAnswerBytes
        + "]";
  }

  /** Whether a variable was given: neither absent nor blank, as an unset one renders empty. */
  static boolean given(String value) {
    return value != null && !value.isBlank();
  }
}
