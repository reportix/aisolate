package com.reportix.aisolate.airlock.domain.gateway;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * One call to a model on behalf of an admitted request.
 *
 * @param request what the caller sent, checked; its body is never changed
 * @param modelName the catalogue's name of the model, which its server knows it by
 * @param deadline when the exchange's maximum duration runs out, counted from the request's arrival
 * @param readTimeout the model read timeout: how long the model's server may stay silent
 * @param traceId the trace of the exchange, which its lines share; null when nothing traces it
 */
public record GatewayCall(
    GatewayRequest request,
    String modelName,
    Instant deadline,
    Duration readTimeout,
    String traceId) {

  public GatewayCall {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(modelName, "modelName");
    Objects.requireNonNull(deadline, "deadline");
    Objects.requireNonNull(readTimeout, "readTimeout");
  }
}
