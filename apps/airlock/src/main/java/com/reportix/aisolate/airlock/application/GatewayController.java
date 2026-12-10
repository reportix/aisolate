package com.reportix.aisolate.airlock.application;

import com.reportix.aisolate.airlock.domain.airlock.AirlockCatalog;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.airlock.AirlockNotFoundException;
import com.reportix.aisolate.airlock.domain.airlock.AuditUnavailableException;
import com.reportix.aisolate.airlock.domain.airlock.GatewayAdmission;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.gateway.AnswerRelay;
import com.reportix.aisolate.airlock.domain.gateway.GatewayRefusal;
import com.reportix.aisolate.airlock.domain.gateway.GatewayRequest;
import com.reportix.aisolate.airlock.domain.gateway.GatewayService;
import com.reportix.aisolate.airlock.domain.openai.CompletionRefusal;
import com.reportix.aisolate.airlock.domain.openai.Completions;
import com.reportix.aisolate.airlock.infrastructure.config.AirlockProperties;
import com.reportix.aisolate.airlock.infrastructure.config.Llms;
import com.reportix.aisolate.identity.SecurityConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A version's two OpenAI paths, which a caller reaches with OpenAI's own client: its base URL the
 * version's {@code …/openai/v1}, its API key the person's token. Every answer is in OpenAI's
 * format, a refusal's included, so the client shows it; the airlock's problem documents stay the
 * chat path's. Which version the path names decides: a chat version is handed to {@link
 * AirlockOpenAi}, before any of a gateway's tracing, and answers as the exchange it is; a gateway
 * answers here; a path that names no version of this pod, or a connector, is 404 {@code not_found}.
 */
@RestController
@RequiredArgsConstructor
@Slf4j
public class GatewayController {

  private static final String BASE =
      "/v1/spaces/{space}/airlocks/{airlock}/versions/{version}" + SecurityConfig.OPENAI_BASE_PATH;

  private final AirlockCatalog airlocks;
  private final GatewayAdmission admission;
  private final GatewayService service;
  private final ExchangeTracing tracing;
  private final Llms llms;
  private final AirlockProperties properties;
  private final JsonMapper jsonMapper;
  private final Completions completions;
  private final AirlockOpenAi airlockOpenAi;

  /** A status and the JSON the caller is answered with. */
  private record Answer(int status, ObjectNode body) {}

  /**
   * What one path does once it may answer: the answer, or null once it answered the caller itself.
   * A refusal it throws is answered in OpenAI's format.
   */
  @FunctionalInterface
  private interface Handling {
    Answer handle() throws IOException;
  }

  /**
   * A chat version's model list ({@link AirlockOpenAi#models}), or the gateway's models, in its own
   * order. A gateway's stops after admission: answered, it writes no line; refused there, the
   * refusal writes its line, as admission writes every refusal.
   */
  @GetMapping(BASE + "/models")
  public void models(
      @PathVariable String space,
      @PathVariable String airlock,
      @PathVariable String version,
      @AuthenticationPrincipal Jwt jwt,
      HttpServletRequest request,
      HttpServletResponse response)
      throws IOException {
    if (chatVersion(space, airlock, version)) {
      airlockOpenAi.models(space, airlock, version, jwt, request, response);
      return;
    }
    tracing.gateway(
        space,
        airlock,
        version,
        () -> {
          respond(
              response,
              () -> {
                GatewayAdmission.Admission admitted =
                    admission.admit(space, airlock, version, jwt, onBehalfOf(request));
                return new Answer(
                    200, completions.modelList(admitted.gateway().gateway().models()));
              });
          return null;
        });
  }

  /**
   * A chat version's question ({@link AirlockOpenAi#completions}), or a gateway's call. A
   * gateway's, after admission, the body: its size (413), then what it holds (400, or 404 for a
   * model the gateway does not offer), each refusal with its line; then the person's key (503);
   * then the call between its two lines, which answers the caller ({@link
   * GatewayService#complete}), or 503 when its request line was not kept and the pod fails closed.
   * The body is read from the request's stream, to the limit and one byte more.
   */
  @PostMapping(BASE + "/chat/completions")
  public void completions(
      @PathVariable String space,
      @PathVariable String airlock,
      @PathVariable String version,
      @AuthenticationPrincipal Jwt jwt,
      HttpServletRequest request,
      HttpServletResponse response)
      throws IOException {
    if (chatVersion(space, airlock, version)) {
      airlockOpenAi.completions(space, airlock, version, jwt, request, response);
      return;
    }
    tracing.gateway(
        space,
        airlock,
        version,
        () -> {
          respond(
              response,
              () -> {
                GatewayAdmission.Admission admitted =
                    admission.admit(space, airlock, version, jwt, onBehalfOf(request));
                GatewayRequest parsed;
                try {
                  parsed =
                      GatewayRequest.parse(
                          bounded(request),
                          properties.gateway().maxRequestBytes(),
                          admitted.gateway().gateway().models(),
                          llms::providerOf);
                } catch (GatewayRefusal refused) {
                  // Its line, then the refusal again, which respond() answers
                  throw admission.refuse(admitted, refused);
                }
                service.complete(
                    admitted,
                    admission.personKey(admitted),
                    parsed,
                    new ServletCallerChannel(response));
                return null;
              });
          return null;
        });
  }

  /**
   * A chat version of this pod. Anything else goes to the gateway's admission, which answers 404
   * for what is no gateway: a connector among them, which is never asked.
   */
  private boolean chatVersion(String space, String airlock, String version) {
    return airlocks
        .findAirlock(airlock, version)
        .filter(found -> found.spaceId().equals(space))
        .filter(AirlockDefinition::chat)
        .isPresent();
  }

  /**
   * Who a client names: the header's value, null without it. Sent more than once, it is read as
   * HTTP combines field lines, joined by a comma and a space, which names no one subject.
   */
  private static String onBehalfOf(HttpServletRequest request) {
    List<String> values = Collections.list(request.getHeaders(GatewayAdmission.ON_BEHALF_OF));
    return values.isEmpty() ? null : String.join(", ", values);
  }

  /**
   * The body, never read past the limit and one byte: one its Content-Length declares past the
   * limit is refused unread, a chunked one as soon as that one byte more has come, so a caller
   * cannot make the pod read or hold more than it takes.
   */
  private byte[] bounded(HttpServletRequest request) throws IOException {
    long limit = properties.gateway().maxRequestBytes();
    if (request.getContentLengthLong() > limit) {
      throw GatewayRefusal.tooLarge();
    }
    // One byte past the limit is enough to know, and no more is asked for; a limit beyond what
    // one array holds is read as that much
    byte[] body =
        request.getInputStream().readNBytes((int) Math.min(limit, Integer.MAX_VALUE - 9) + 1);
    if (body.length > limit) {
      throw GatewayRefusal.tooLarge();
    }
    return body;
  }

  /**
   * Answers what {@code handling} returns, unless it answered itself, or its refusal: OpenAI's
   * error object, sent at once, since a refused body may still be arriving and the caller is not
   * kept waiting on it.
   */
  private void respond(HttpServletResponse response, Handling handling) throws IOException {
    Answer answer;
    try {
      answer = handling.handle();
      if (answer == null) {
        return;
      }
    } catch (GatewayRefusal refused) {
      // The reason, a closed set, and never the param, which may hold a key the caller chose;
      // the line says which gateway and who
      log.warn("gateway request refused: {}", refused.reason());
      answer =
          error(
              refused.status(),
              refused.getMessage(),
              refused.status() == 403 ? "permission_error" : "invalid_request_error",
              refused.param(),
              refused.code());
    } catch (AuditUnavailableException unavailable) {
      answer = error(503, "audit unavailable", "server_error", null, "audit_unavailable");
    } catch (AirlockNotFoundException unknown) {
      answer = notFound();
    }
    new ServletCallerChannel(response)
        .json(answer.status(), jsonMapper.writeValueAsBytes(answer.body()));
  }

  /** A path no version of this pod serves, in the words a chat version's paths use too. */
  private Answer notFound() {
    CompletionRefusal notFound = CompletionRefusal.notFound();
    return new Answer(notFound.status(), completions.error(notFound));
  }

  /** OpenAI's error object: {@code {"error": {"message", "type", "param", "code"}}}. */
  private static Answer error(int status, String message, String type, String param, String code) {
    return new Answer(status, AnswerRelay.error(message, type, param, code));
  }
}
