package com.reportix.aisolate.airlock.application;

import com.reportix.aisolate.airlock.domain.airlock.Admitted;
import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService;
import com.reportix.aisolate.airlock.domain.chat.AgentLoopService;
import com.reportix.aisolate.airlock.domain.chat.ChatAnswer;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.airlock.infrastructure.conversation.ConversationsFactory;
import com.reportix.aisolate.airlock.infrastructure.plugins.ExchangeManagerFactory;
import com.reportix.aisolate.airlock.infrastructure.stream.SseStream;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * The endpoint of an airlock version: one message in, a stream of events out, or the whole exchange
 * as one JSON document for the caller that asks for it. The path's version must be the one this pod
 * serves: there is no version-less route.
 */
@RestController
@RequiredArgsConstructor
public class ChatController {

  /**
   * One question, not a document: the platform's bound keeps a single request off the model for
   * minutes.
   */
  public static final int MAX_QUESTION_LENGTH = 4000;

  /**
   * A conversation's id, the whole value: the client's own, and long enough that {@code default},
   * the id of a request that names none, is never one.
   */
  public static final String CONVERSATION_ID = "[A-Za-z0-9_-]{8,64}";

  /**
   * One question, and the conversation it belongs to.
   *
   * @param conversation the client's id of the conversation; absent or null names none
   */
  public record ChatRequest(
      @NotBlank @Size(max = MAX_QUESTION_LENGTH) String message,
      @Pattern(regexp = CONVERSATION_ID) String conversation) {}

  private final AirlockAdmissionService airlockAdmission;
  private final ExchangeManagerFactory managers;
  private final ConversationsFactory conversations;
  private final AgentLoopService agentLoop;
  private final ExchangeTracing tracing;
  private final JsonMapper jsonMapper;

  // Both handlers match an Accept of "*/*" or none, and Spring then ranks consumes before produces:
  // the one declaring it wins, so the stream stays the default and JSON is only for who asks.
  @PostMapping(
      value = "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/chat",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public void chat(
      @PathVariable String spaceId,
      @PathVariable String airlockId,
      @PathVariable String version,
      @AuthenticationPrincipal Jwt jwt,
      @Valid @RequestBody ChatRequest request,
      HttpServletResponse response)
      throws IOException {
    tracing.exchange(
        spaceId,
        airlockId,
        version,
        () -> {
          // Admission first: while nothing is written, a failure can still become a status code.
          Admitted admitted =
              airlockAdmission.admit(
                  spaceId, airlockId, version, jwt, request.message(), request.conversation());
          // After the admission: a refused request opens nothing and sends the person's token
          // nowhere.
          OpenConversation conversation =
              conversations.openFor(admitted.airlock(), jwt, request.conversation());
          agentLoop.answerUserMessage(
              admitted.airlock(),
              request.message(),
              managers.createFor(admitted.airlock(), jwt),
              jwt.getClaimAsString("azp"),
              admitted.sealingKey(),
              conversation,
              new SseStream(response, jsonMapper).open());
          return null;
        });
  }

  @PostMapping(
      value = "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/chat",
      produces = MediaType.APPLICATION_JSON_VALUE)
  public ChatAnswer chatAsJson(
      @PathVariable String spaceId,
      @PathVariable String airlockId,
      @PathVariable String version,
      @AuthenticationPrincipal Jwt jwt,
      @Valid @RequestBody ChatRequest request) {
    return tracing.exchange(
        spaceId,
        airlockId,
        version,
        () -> {
          Admitted admitted =
              airlockAdmission.admit(
                  spaceId, airlockId, version, jwt, request.message(), request.conversation());
          return agentLoop.collectAnswer(
              admitted.airlock(),
              request.message(),
              managers.createFor(admitted.airlock(), jwt),
              jwt.getClaimAsString("azp"),
              admitted.sealingKey(),
              conversations.openFor(admitted.airlock(), jwt, request.conversation()));
        });
  }
}
