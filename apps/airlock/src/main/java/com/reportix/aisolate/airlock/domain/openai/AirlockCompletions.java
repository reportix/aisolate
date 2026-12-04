package com.reportix.aisolate.airlock.domain.openai;

import com.reportix.aisolate.airlock.domain.airlock.Admitted;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.AgentLoopService;
import com.reportix.aisolate.airlock.domain.chat.ChatAnswer;
import com.reportix.aisolate.airlock.domain.chat.ChatEvent;
import com.reportix.aisolate.airlock.domain.chat.ExchangeFailedException;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.gateway.CallerChannel;
import com.reportix.aisolate.sdk.AIsolateManager;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The exchange of an admitted request in OpenAI's chat completion format, answered in that format.
 * It runs as a question from the chat endpoint runs, through the same agent loop and every gate in
 * it, with the conversation the caller carries, which nothing records, and its audit line names the
 * format.
 *
 * <p>Plain, the caller gets one {@code chat.completion}, or 502 {@code exchange_failed} with the
 * airlock's own sentence. Streamed, the stream opens before the exchange runs, as the chat
 * endpoint's does; the answer goes out as one content chunk when the exchange hands it over, and
 * once the exchange has ended, its line written, the last chunk with the usage and the answer
 * document, then {@code [DONE]}. An exchange that fails ends the stream with OpenAI's error object
 * instead, and no {@code [DONE]}, so OpenAI's client raises an error rather than return an empty
 * answer. A caller that leaves stops the writing, never the exchange, which runs to its line.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AirlockCompletions {

  private final AgentLoopService agentLoop;
  private final Completions completions;
  private final ExchangeTracing tracing;

  /** The pod's, which writes the chat endpoint's JSON answer: the document is in its bytes. */
  private final JsonMapper jsonMapper;

  /**
   * Runs the exchange and answers the caller. Never throws for the exchange: a failure is the
   * caller's 502 or the stream's last event.
   *
   * @param header what the completion and each chunk begin with
   * @param manager what the developer's handlers may know of this exchange
   * @param client the OAuth client the token was issued to, for the audit line only
   */
  public void complete(
      Admitted admitted,
      CompletionRequest request,
      Completions.Header header,
      AIsolateManager manager,
      String client,
      CallerChannel caller) {
    if (request.stream()) {
      stream(admitted, request, header, manager, client, caller);
    } else {
      plain(admitted, request, header, manager, client, caller);
    }
  }

  private void plain(
      Admitted admitted,
      CompletionRequest request,
      Completions.Header header,
      AIsolateManager manager,
      String client,
      CallerChannel caller) {
    List<ChatEvent> events = new ArrayList<>();
    AuditEvent.Model model;
    try {
      model = run(admitted, request, manager, client, events::add);
    } catch (RuntimeException broken) {
      logByItsClass(admitted.airlock(), broken);
      caller.json(502, error(ChatEvent.Error.COULD_NOT_COMPLETE));
      return;
    }
    ChatAnswer answer;
    try {
      answer = document(admitted, events);
    } catch (ExchangeFailedException failed) {
      caller.json(502, error(failed.getError()));
      return;
    }
    caller.json(
        200,
        completions.completion(
            header,
            answer.answer(),
            model.inputTokens(),
            model.outputTokens(),
            jsonMapper.writeValueAsBytes(answer)));
  }

  private void stream(
      Admitted admitted,
      CompletionRequest request,
      Completions.Header header,
      AIsolateManager manager,
      String client,
      CallerChannel caller) {
    CallerStream stream = new CallerStream(caller);
    List<ChatEvent> events = new ArrayList<>();
    AuditEvent.Model model;
    try {
      model =
          run(
              admitted,
              request,
              manager,
              client,
              event -> {
                events.add(event);
                switch (event) {
                  case ChatEvent.AnswerChunk answer ->
                      stream.send(completions.contentChunk(header, answer.content()));
                  case ChatEvent.Error failed -> stream.fail(failed);
                  default -> {}
                }
              });
    } catch (RuntimeException broken) {
      logByItsClass(admitted.airlock(), broken);
      // The stream's last event, unless the exchange already ended it with its own
      stream.fail(ChatEvent.Error.COULD_NOT_COMPLETE);
      return;
    }
    if (stream.failed) {
      return;
    }
    stream.send(
        completions.lastChunk(
            header,
            model.inputTokens(),
            model.outputTokens(),
            jsonMapper.writeValueAsBytes(document(admitted, events))));
    stream.send(Completions.DONE);
  }

  /** The exchange, as the chat endpoint runs it, with the conversation the caller carries. */
  private AuditEvent.Model run(
      Admitted admitted,
      CompletionRequest request,
      AIsolateManager manager,
      String client,
      Consumer<ChatEvent> sink) {
    return agentLoop.answerUserMessage(
        admitted.airlock(),
        request.question(),
        manager,
        client,
        admitted.sealingKey(),
        request.conversation(),
        request.format(),
        sink);
  }

  /**
   * The chat endpoint's JSON answer from the same events, under the same trace.
   *
   * @throws ExchangeFailedException the exchange ended in an {@code error} event
   */
  private ChatAnswer document(Admitted admitted, List<ChatEvent> events) {
    return ChatAnswer.from(events, admitted.airlock().revision(), tracing.traceId());
  }

  /** OpenAI's error object for an exchange that failed, with the airlock's own sentence. */
  private byte[] error(ChatEvent.Error failed) {
    return jsonMapper.writeValueAsBytes(
        completions.error(CompletionRefusal.exchangeFailed(failed.message())));
  }

  /**
   * Only an exchange that broke its contract throws out of the agent loop: a bug. Logged by its
   * class alone, as the chat endpoint logs it, since its message could quote the question.
   */
  private static void logByItsClass(AirlockDefinition airlock, RuntimeException broken) {
    log.error(
        "exchange failed for {}/{}: {}",
        airlock.spaceId(),
        airlock.id(),
        broken.getClass().getSimpleName());
  }

  /**
   * The stream to the caller: nothing is written after the first write that failed, and nothing
   * after the error object that ends a failed exchange.
   */
  private final class CallerStream {

    private final CallerChannel caller;
    private boolean open;
    private boolean failed;

    CallerStream(CallerChannel caller) {
      this.caller = caller;
      this.open = caller.openStream();
    }

    void send(String data) {
      if (open && !failed) {
        open = caller.event(data);
      }
    }

    /** The error object as the stream's last event; the first failure alone is told. */
    void fail(ChatEvent.Error failure) {
      if (failed) {
        return;
      }
      send(new String(error(failure), StandardCharsets.UTF_8));
      failed = true;
    }
  }
}
