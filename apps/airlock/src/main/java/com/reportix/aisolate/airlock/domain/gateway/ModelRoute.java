package com.reportix.aisolate.airlock.domain.gateway;

/**
 * How a gateway reaches one of its models: the request sent on to the model's server, the answer or
 * the failure handed to the relay. A route holds the catalogue's credentials of its model and
 * nothing of the caller's: the caller's token never reaches it.
 */
@FunctionalInterface
public interface ModelRoute {

  /**
   * Calls the model once, never retried, and answers the caller through {@code relay}: the answer,
   * or OpenAI's error object for a failure.
   *
   * @return how the call ended as the route saw it; the relay knows better when it cut the answer
   *     or the caller left
   */
  Ending call(GatewayCall call, AnswerRelay relay);
}
