package com.reportix.aisolate.airlock.domain.connector;

import java.time.Instant;

/**
 * How a connector's pod has the person's token exchanged for one meant for its tool server: one
 * form today, RFC 8693, behind this interface so that another is an addition (design section 5.3).
 */
public interface TokenExchange {

  /**
   * Never throws for anything the identity provider or the network does: each comes to a {@link
   * Failed} with its word, and is not retried.
   *
   * @param subjectToken the person's token, as the lending entry received it
   */
  Outcome exchange(String subjectToken);

  sealed interface Outcome permits Exchanged, Failed {}

  /**
   * A token for the tool server alone.
   *
   * @param token the exchanged token, sent to the tool server's address alone
   * @param expiresAt its own {@code exp}
   */
  record Exchanged(String token, Instant expiresAt) implements Outcome {

    /** {@code expiresAt} alone: a record prints every component, the token among them. */
    @Override
    public String toString() {
      return "Exchanged[expiresAt=" + expiresAt + "]";
    }
  }

  /** {@code EXCHANGE_REFUSED} or {@code EXCHANGE_UNREACHABLE}. */
  record Failed(ConnectorError error) implements Outcome {}
}
