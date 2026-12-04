package com.reportix.aisolate.airlock.domain.gateway;

import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine;
import java.util.Objects;

/**
 * How a call to a model ended, as its answer line records it.
 *
 * @param status the HTTP status the caller got
 */
public record Ending(GatewayLine.Outcome outcome, int status) {

  public Ending {
    Objects.requireNonNull(outcome, "outcome");
  }
}
