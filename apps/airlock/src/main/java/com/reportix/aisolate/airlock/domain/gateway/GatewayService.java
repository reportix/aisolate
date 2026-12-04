package com.reportix.aisolate.airlock.domain.gateway;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.airlock.AuditUnavailableException;
import com.reportix.aisolate.airlock.domain.airlock.GatewayAdmission;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine;
import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.json.JsonMapper;

/**
 * The call of an admitted request, between its two lines: the request line, in the pod's buffer
 * before the model is called; the call through the model's route, answered to the caller as it
 * ends; the answer line, whatever the ending. Nothing reaches a model before it is recorded.
 */
@Slf4j
public class GatewayService {

  /**
   * One of the gateway's models as its lines name it, and its route.
   *
   * @param model its gateway id, the catalogue's name of it and its provider
   */
  public record Route(GatewayLine.Model model, ModelRoute route) {

    public Route {
      Objects.requireNonNull(model, "model");
      Objects.requireNonNull(route, "route");
    }
  }

  private final Map<String, Route> routes;
  private final AuditLog auditLog;
  private final ExchangeTracing tracing;
  private final JsonMapper jsonMapper;
  private final boolean failClosed;
  private final long maxAnswerBytes;
  private final Duration maxDuration;
  private final Duration readTimeout;

  /**
   * @param routes by the gateway's model id: the models of the gateways this pod serves that its
   *     catalogue holds
   * @param failClosed {@code platform.audit.failClosed}: a request line the buffer did not keep
   *     refuses the request (true), or the call goes ahead and the drop is counted (false)
   * @param maxAnswerBytes {@code platform.gateway.maxAnswerBytes}
   * @param maxDuration the exchange's maximum duration, counted from the request's arrival
   * @param readTimeout the model read timeout
   */
  public GatewayService(
      Map<String, Route> routes,
      AuditLog auditLog,
      ExchangeTracing tracing,
      JsonMapper jsonMapper,
      boolean failClosed,
      long maxAnswerBytes,
      Duration maxDuration,
      Duration readTimeout) {
    this.routes = Map.copyOf(routes);
    this.auditLog = auditLog;
    this.tracing = tracing;
    this.jsonMapper = jsonMapper;
    this.failClosed = failClosed;
    this.maxAnswerBytes = maxAnswerBytes;
    this.maxDuration = maxDuration;
    this.readTimeout = readTimeout;
  }

  /**
   * Calls the model the request names and answers the caller, the request's two lines around the
   * call; both share the trace id and are sealed with the person's key, or in a development install
   * written in clear.
   *
   * @param personKey the key of the person the lines name; null in a development install's pod,
   *     which writes both in clear, and when it could not be had and a sealing pod does not fail
   *     closed, which drops both lines and counts them
   * @throws AuditUnavailableException the request line was not kept and the pod fails closed (503):
   *     nothing was sent, no model was called, and no answer line follows
   */
  public void complete(
      GatewayAdmission.Admission admission,
      SealingKey personKey,
      GatewayRequest request,
      CallerChannel caller) {
    AirlockDefinition gateway = admission.gateway();
    // The gateway's own entry, which the request was checked against: the line's model id is
    // never read from the body
    String modelId =
        gateway.gateway().models().stream()
            .filter(request.modelId()::equals)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("a model the gateway does not offer"));
    Route route = routes.get(modelId);
    if (route == null) {
      // Only a pod serving more than its one gateway may lack a model's catalogue entry
      log.warn("gateway model {} has no entry in this pod's catalogue", modelId);
      caller.json(502, jsonMapper.writeValueAsBytes(AnswerRelay.unreachable()));
      return;
    }
    Asker person = admission.person();
    String traceId = tracing.traceId();
    GatewayLine.Request requestLine =
        GatewayLine.Request.of(
            admission.began(),
            traceId,
            gateway.spaceId(),
            gateway.id(),
            gateway.version(),
            gateway.revision(),
            person.user(),
            person.client(),
            person.assertedBy(),
            route.model(),
            request.stream(),
            request.messageCount(),
            request.toolCount(),
            request.bytes(),
            request.body());
    if (!auditLog.record(requestLine, personKey) && failClosed) {
      throw new AuditUnavailableException();
    }
    RelayedAnswer relay =
        new RelayedAnswer(caller, maxAnswerBytes, request.usageAsked(), jsonMapper);
    GatewayCall call =
        new GatewayCall(
            request,
            route.model().name(),
            admission.began().plus(maxDuration),
            readTimeout,
            traceId);
    Ending reported = null;
    try {
      reported = route.route().call(call, relay);
    } catch (RuntimeException failed) {
      // A route never throws for the model's server: this failure is the pod's own. Its type
      // alone, since a message could quote what was asked
      log.error(
          "gateway model {}: the call failed in the pod ({})",
          modelId,
          failed.getClass().getSimpleName());
    }
    Ending ending = relay.ending(reported);
    Instant end = Instant.now();
    AnswerAssembly delivered = relay.delivered();
    GatewayLine.Model model = route.model();
    auditLog.record(
        GatewayLine.Answer.of(
            GatewayLine.answerTs(requestLine.ts(), end),
            traceId,
            gateway.spaceId(),
            gateway.id(),
            gateway.version(),
            gateway.revision(),
            person.user(),
            person.client(),
            person.assertedBy(),
            new GatewayLine.AnsweredModel(
                model.id(),
                model.name(),
                model.provider(),
                delivered.inputTokens(),
                delivered.outputTokens()),
            request.stream(),
            ending.outcome(),
            ending.status(),
            delivered.toolCalls(),
            delivered.size(),
            Duration.between(admission.began(), end).toMillis(),
            delivered.message()),
        personKey);
  }
}
