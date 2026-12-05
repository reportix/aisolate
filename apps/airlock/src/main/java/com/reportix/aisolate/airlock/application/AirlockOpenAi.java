package com.reportix.aisolate.airlock.application;

import com.reportix.aisolate.airlock.domain.airlock.Admitted;
import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.airlock.AirlockNotFoundException;
import com.reportix.aisolate.airlock.domain.airlock.AuditUnavailableException;
import com.reportix.aisolate.airlock.domain.airlock.ForbiddenException;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.gateway.CallerChannel;
import com.reportix.aisolate.airlock.domain.openai.AirlockCompletions;
import com.reportix.aisolate.airlock.domain.openai.CompletionRefusal;
import com.reportix.aisolate.airlock.domain.openai.CompletionRequest;
import com.reportix.aisolate.airlock.domain.openai.Completions;
import com.reportix.aisolate.airlock.infrastructure.handler.GlobalExceptionHandler;
import com.reportix.aisolate.airlock.infrastructure.plugins.ExchangeManagerFactory;
import com.reportix.aisolate.sdk.AIsolateManager;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * A chat version's two OpenAI paths, which {@link GatewayController} hands over once the path names
 * a chat version of this pod: the model list, and a question in OpenAI's chat completion format,
 * which runs as a question from the chat endpoint runs, admission first and nothing written before
 * it passes. Every answer is in OpenAI's format, a refusal's included, so OpenAI's client raises
 * it. No conversation is opened at the backend, and none recorded: the caller carries its own.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AirlockOpenAi {

  private final AirlockAdmissionService admission;
  private final ExchangeManagerFactory managers;
  private final AirlockCompletions airlockCompletions;
  private final Completions completions;
  private final ExchangeTracing tracing;
  private final JsonMapper jsonMapper;

  /** What one path does: it answers the caller itself, or throws a refusal. */
  @FunctionalInterface
  private interface Answering {
    void answer(CallerChannel caller) throws IOException;
  }

  /**
   * The version's one model, the airlock's id. Admitted as a request of the person's history is: no
   * line, no audit key and no look at the buffer, since listing a model is no exchange; a person
   * the airlock does not admit is 403 all the same.
   */
  public void models(
      String space,
      String airlock,
      String version,
      Jwt jwt,
      HttpServletRequest request,
      HttpServletResponse response)
      throws IOException {
    tracing.exchange(
        space,
        airlock,
        version,
        () -> {
          respond(
              request,
              response,
              caller -> {
                AirlockDefinition admitted = admission.admitToHistory(space, airlock, version, jwt);
                caller.json(
                    200,
                    jsonMapper.writeValueAsBytes(completions.modelList(List.of(admitted.id()))));
              });
          return null;
        });
  }

  /**
   * After the token and the path, in this order, the first that fails answers: the body, its keys
   * then its values (400), the model (404), then admission as for a question, the buffer and the
   * person's audit key (503), roles, callers, clients and a draft's testers (403, with its refusal
   * line, which names the format). The body is read whole, as the chat endpoint reads its own: the
   * release's Ingress bounds it. Then the exchange, which answers the caller.
   */
  public void completions(
      String space,
      String airlock,
      String version,
      Jwt jwt,
      HttpServletRequest request,
      HttpServletResponse response)
      throws IOException {
    tracing.exchange(
        space,
        airlock,
        version,
        () -> {
          // When it arrived and the trace it runs in: the completion's created and its id
          Instant created = Instant.now();
          String traceId = tracing.traceId();
          respond(
              request,
              response,
              caller -> {
                CompletionRequest parsed =
                    CompletionRequest.parse(request.getInputStream().readAllBytes(), airlock);
                // The request names no conversation: the one it carries has no id
                Admitted admitted =
                    admission.admit(
                        space, airlock, version, jwt, parsed.question(), null, parsed.format());
                AIsolateManager manager = managers.createFor(admitted.airlock(), jwt);
                airlockCompletions.complete(
                    admitted,
                    parsed,
                    Completions.header(traceId, created, admitted.airlock().id()),
                    manager,
                    jwt.getClaimAsString("azp"),
                    caller);
              });
          return null;
        });
  }

  /**
   * Runs {@code answering}, or answers its refusal with OpenAI's error object. Every refusal comes
   * before anything is written, so each is a real status.
   */
  private void respond(
      HttpServletRequest request, HttpServletResponse response, Answering answering)
      throws IOException {
    CallerChannel caller = new ServletCallerChannel(response);
    CompletionRefusal refusal;
    try {
      answering.answer(caller);
      return;
    } catch (CompletionRefusal refused) {
      // Its code and status alone: its caller's sentence and its param may name a key the caller
      // chose
      log.warn("openai request refused: {}", refused.getMessage());
      refusal = refused;
    } catch (AuditUnavailableException unavailable) {
      refusal = CompletionRefusal.auditUnavailable();
    } catch (ForbiddenException denied) {
      // Why, for the operator, in the line every 403 of the pod but a gateway's is logged with, so
      // one alert covers them all: the route, the roles and the client, never the path or the
      // question
      log.warn(
          "403 {} {}: {}",
          request.getMethod(),
          GlobalExceptionHandler.route(request),
          denied.getMessage());
      refusal = CompletionRefusal.forbidden();
    } catch (AirlockNotFoundException unknown) {
      refusal = CompletionRefusal.notFound();
    }
    caller.json(refusal.status(), jsonMapper.writeValueAsBytes(completions.error(refusal)));
  }
}
