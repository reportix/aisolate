package com.reportix.aisolate.airlock.application;

import com.reportix.aisolate.airlock.domain.airlock.Admitted;
import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.AgentLoopService;
import com.reportix.aisolate.airlock.domain.chat.ChatAnswer;
import com.reportix.aisolate.airlock.domain.chat.ChatEvent;
import com.reportix.aisolate.airlock.domain.chat.ExchangeFailedException;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.airlock.domain.chat.QuestionRule;
import com.reportix.aisolate.airlock.infrastructure.conversation.ConversationsFactory;
import com.reportix.aisolate.airlock.infrastructure.plugins.ExchangeManagerFactory;
import com.reportix.aisolate.airlock.infrastructure.stream.SseStream;
import com.reportix.aisolate.sdk.AIsolateManager;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
@Slf4j
public class ChatController {

  /**
   * A conversation's id, the whole value: the client's own, and long enough that {@code default},
   * the id of a request that names none, is never one.
   */
  public static final String CONVERSATION_ID = "[A-Za-z0-9_-]{8,64}";

  /**
   * One question, and the conversation it belongs to.
   *
   * @param message the question, held to {@link QuestionRule}: a request in OpenAI's format holds
   *     its questions to the same rule
   * @param conversation the client's id of the conversation; absent or null names none
   */
  public record ChatRequest(
      @NotBlank @Size(max = QuestionRule.MAX_LENGTH) String message,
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
          AIsolateManager manager = managers.createFor(admitted.airlock(), jwt);
          SseStream stream = new SseStream(response, jsonMapper).open();
          try {
            agentLoop.answerUserMessage(
                admitted.airlock(),
                request.message(),
                manager,
                jwt.getClaimAsString("azp"),
                admitted.sealingKey(),
                conversation,
                stream);
          } catch (RuntimeException broken) {
            // A conversation that broke its contract, thrown out of the loop: the stream has its
            // closing error frame and the audit trail its line already, where the exchange had
            // begun
            logByItsClass(admitted.airlock(), broken);
          }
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
          OpenConversation conversation =
              conversations.openFor(admitted.airlock(), jwt, request.conversation());
          AIsolateManager manager = managers.createFor(admitted.airlock(), jwt);
          try {
            return agentLoop.collectAnswer(
                admitted.airlock(),
                request.message(),
                manager,
                jwt.getClaimAsString("azp"),
                admitted.sealingKey(),
                conversation);
          } catch (ExchangeFailedException failed) {
            throw failed;
          } catch (RuntimeException broken) {
            // A conversation that broke its contract, thrown out of the loop after its line
            logByItsClass(admitted.airlock(), broken);
            // Told as any failure is told: the could-not-complete sentence, 500
            throw new ExchangeFailedException(ChatEvent.Error.COULD_NOT_COMPLETE);
          }
        });
  }

  /**
   * Only an {@link OpenConversation} that breaks its contract is thrown out of the agent loop: a
   * bug. Logged here by its class alone, since its message could quote what the conversation held,
   * and not left to the servlet container, which would log the message with the trace.
   */
  private static void logByItsClass(AirlockDefinition airlock, RuntimeException broken) {
    log.error(
        "exchange failed for {}/{}: {}",
        airlock.spaceId(),
        airlock.id(),
        broken.getClass().getSimpleName());
  }
}
