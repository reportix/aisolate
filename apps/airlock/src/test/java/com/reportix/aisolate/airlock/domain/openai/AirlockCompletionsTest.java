package com.reportix.aisolate.airlock.domain.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;

import com.reportix.aisolate.airlock.domain.airlock.Admitted;
import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.AgentLoopService;
import com.reportix.aisolate.airlock.domain.chat.ChatEvent;
import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.RequestFormat;
import com.reportix.aisolate.airlock.domain.gateway.CallerChannel;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.FakeAIsolateManager;
import com.reportix.aisolate.airlock.support.FakeHandlerCatalog;
import com.reportix.aisolate.airlock.support.FakeLenders;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.ScriptedChatModel;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An admitted request's exchange, answered in OpenAI's format to a caller that records every write
 * and can be gone from any one of them on. The exchange is the real one, on a scripted model.
 */
@ExtendWith(OutputCaptureExtension.class)
class AirlockCompletionsTest {

  /** hr-acme/acme-hr at revision 1, without tools: the model answers at once. */
  private static final AirlockDefinition AIRLOCK =
      TestAirlocks.acmeHr("1", "ollama", List.of(), TestAirlocks.NO_HANDLERS);

  private static final Completions.Header HEADER =
      new Completions.Header(
          "chatcmpl-4bf92f3577b34da6a3ce929d0e0e4736", 1_764_835_200L, "acme-hr");

  private static final String QUESTION = "What is my notice period?";

  private static final String ANSWER = "Three months.";

  private static final String MODEL_UNAVAILABLE =
      "{\"error\":{\"message\":\"The model is not available right now. Please try again in a"
          + " moment.\",\"type\":\"server_error\",\"param\":null,\"code\":\"exchange_failed\"}}";

  private static final String COULD_NOT_COMPLETE =
      "{\"error\":{\"message\":\"The assistant could not complete the request\","
          + "\"type\":\"server_error\",\"param\":null,\"code\":\"exchange_failed\"}}";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  private final ScriptedChatModel model = new ScriptedChatModel();
  private final ExchangeTracing tracing = new ExchangeTracing(ObservationRegistry.NOOP);

  /** The real exchange, spied on, so that a test can make it break as no real one does. */
  private final AgentLoopService agentLoop =
      spy(
          new AgentLoopService(
              model,
              "ollama",
              new FakeToolClient(),
              new FakeLenders(),
              new FakeHandlerCatalog(),
              JSON,
              Duration.ofMinutes(8),
              tracing,
              new AuditLog(JSON, new SimpleMeterRegistry())));

  private final AirlockCompletions completions =
      new AirlockCompletions(agentLoop, new Completions(JSON), tracing, JSON);

  private final RecordingCaller caller = new RecordingCaller();

  /** One write to the caller: {@code json}, {@code open} or {@code event}. */
  record Call(String kind, int status, String body) {

    static Call json(int status, String body) {
      return new Call("json", status, body);
    }

    static Call open() {
      return new Call("open", 200, null);
    }

    static Call event(String data) {
      return new Call("event", 200, data);
    }
  }

  /** Records every write; gone from the write numbered {@code goneFrom} on, counted from 0. */
  static final class RecordingCaller implements CallerChannel {

    final List<Call> calls = new ArrayList<>();
    int goneFrom = Integer.MAX_VALUE;

    @Override
    public boolean json(int status, byte[] body) {
      return record(Call.json(status, new String(body, StandardCharsets.UTF_8)));
    }

    @Override
    public boolean openStream() {
      return record(Call.open());
    }

    @Override
    public boolean event(String data) {
      return record(Call.event(data));
    }

    private boolean record(Call call) {
      calls.add(call);
      return calls.size() <= goneFrom;
    }
  }

  @Test
  void givenAPlainRequest_whenAnswered_thenOneCompletionWithTheAnswerItsUsageAndTheDocument() {
    // Arrange
    model.reportingTokens(120, 30).answer(ANSWER);

    // Act
    complete(false);

    // Assert
    assertThat(caller.calls)
        .singleElement()
        .extracting(Call::kind, Call::status)
        .containsExactly("json", 200);
    JsonNode completion = JSON.readTree(caller.calls.getFirst().body());
    assertThat(completion.path("id").asString()).isEqualTo(HEADER.id());
    assertThat(completion.path("object").asString()).isEqualTo("chat.completion");
    assertThat(completion.path("model").asString()).isEqualTo("acme-hr");
    JsonNode choice = completion.path("choices").get(0);
    assertThat(choice.path("message").path("content").asString()).isEqualTo(ANSWER);
    assertThat(choice.path("finish_reason").asString()).isEqualTo("stop");
    assertThat(completion.path("usage"))
        .isEqualTo(
            JSON.readTree("{\"prompt_tokens\":120,\"completion_tokens\":30,\"total_tokens\":150}"));
    assertThat(completion.path("aisolate").path("answer").asString()).isEqualTo(ANSWER);
    assertThat(completion.path("aisolate").path("revision").asString()).isEqualTo("1");
    assertThat(line().path("outcome").asString()).isEqualTo("answered");
  }

  @Test
  void givenAStreamedRequest_whenAnswered_thenOpenedBeforeTheModelThenTheChunksAndDone() {
    // Arrange: what the caller had been sent when the model was asked
    List<Call> beforeTheModel = new ArrayList<>();
    model.reportingTokens(120, 30).onCall(() -> beforeTheModel.addAll(caller.calls)).answer(ANSWER);

    // Act
    complete(true);

    // Assert: the stream opened before the exchange ran, then one content chunk, the last chunk
    // and DONE
    assertThat(beforeTheModel).containsExactly(Call.open());
    assertThat(caller.calls)
        .extracting(Call::kind)
        .containsExactly("open", "event", "event", "event");
    JsonNode content = JSON.readTree(caller.calls.get(1).body());
    assertThat(content.path("id").asString()).isEqualTo(HEADER.id());
    assertThat(content.path("choices").get(0).path("delta"))
        .isEqualTo(JSON.readTree("{\"role\":\"assistant\",\"content\":\"" + ANSWER + "\"}"));
    assertThat(content.path("choices").get(0).path("finish_reason").asString()).isEqualTo("stop");
    assertThat(content.has("usage")).isFalse();
    // The last chunk holds no choice, as OpenAI's own usage chunk
    JsonNode last = JSON.readTree(caller.calls.get(2).body());
    assertThat(last.path("choices").isArray()).isTrue();
    assertThat(last.path("choices").isEmpty()).isTrue();
    assertThat(last.path("usage").path("total_tokens").asInt()).isEqualTo(150);
    assertThat(last.path("aisolate").path("answer").asString()).isEqualTo(ANSWER);
    assertThat(caller.calls.get(3).body()).isEqualTo(Completions.DONE);
    assertThat(line().path("outcome").asString()).isEqualTo("answered");
  }

  static Stream<Arguments> failedExchanges() {
    return Stream.of(
        arguments(named("plain", false), List.of(Call.json(502, MODEL_UNAVAILABLE))),
        arguments(named("streamed", true), List.of(Call.open(), Call.event(MODEL_UNAVAILABLE))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("failedExchanges")
  void givenTheModelUnavailable_whenAsked_thenThe502OrTheErrorEventLastAndNoDone(
      boolean stream, List<Call> expected) {
    // Arrange
    model.onCall(() -> {
      throw new TransientAiException("connection refused");
    });

    // Act
    complete(stream);

    // Assert: the airlock's own sentence, and nothing after it
    assertThat(caller.calls).containsExactlyElementsOf(expected);
    assertThat(line().path("outcome").asString()).isEqualTo("error");
  }

  @Test
  void
      givenAnErrorAfterTheAnswer_whenStreamed_thenTheErrorObjectLastAndNeitherTheLastChunkNorDone() {
    // Arrange: an exchange whose answer went out before it failed
    doAnswer(
            invocation -> {
              Consumer<ChatEvent> sink = invocation.getArgument(7);
              sink.accept(new ChatEvent.AnswerChunk(ANSWER));
              sink.accept(ChatEvent.Error.COULD_NOT_COMPLETE);
              return new AuditEvent.Model("ollama", "scripted-model", 1, 120, 30);
            })
        .when(agentLoop)
        .answerUserMessage(
            any(), any(), any(), any(), any(), any(), any(RequestFormat.class), any());

    // Act
    complete(true);

    // Assert
    assertThat(caller.calls).extracting(Call::kind).containsExactly("open", "event", "event");
    assertThat(JSON.readTree(caller.calls.get(1).body()).path("object").asString())
        .isEqualTo("chat.completion.chunk");
    assertThat(caller.calls.get(2).body()).isEqualTo(COULD_NOT_COMPLETE);
  }

  @ParameterizedTest(name = "gone from write {0}")
  @ValueSource(ints = {0, 1, 2, 3})
  void givenTheCallerGone_whenTheStreamIsWritten_thenNothingAfterTheFirstFailedWriteAndTheLine(
      int goneFrom) {
    // Arrange: 0 the stream's opening, 1 the content chunk, 2 the last chunk, 3 DONE
    model.answer(ANSWER);
    caller.goneFrom = goneFrom;

    // Act: nothing is thrown
    complete(true);

    // Assert: the write that failed is the last one tried; the exchange ran to its line
    assertThat(caller.calls).hasSize(goneFrom + 1);
    assertThat(model.prompts()).hasSize(1);
    JsonNode line = line();
    assertThat(line.path("outcome").asString()).isEqualTo("answered");
    assertThat(line.path("format").asString()).isEqualTo("openai");
  }

  static Stream<Arguments> brokenExchanges() {
    return Stream.of(
        arguments(named("plain", false), List.of(Call.json(502, COULD_NOT_COMPLETE))),
        arguments(named("streamed", true), List.of(Call.open(), Call.event(COULD_NOT_COMPLETE))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("brokenExchanges")
  void givenAnExceptionThrownOutOfTheExchange_whenAsked_thenExchangeFailedAndItsClassAloneLogged(
      boolean stream, List<Call> expected, CapturedOutput output) {
    // Arrange: a bug of AIsolate's own, whose message quotes the question
    doThrow(new IllegalStateException("could not answer " + QUESTION))
        .when(agentLoop)
        .answerUserMessage(
            any(), any(), any(), any(), any(), any(), any(RequestFormat.class), any());

    // Act
    complete(stream);

    // Assert: told as any failure is told, and logged by its class, never its message
    assertThat(caller.calls).containsExactlyElementsOf(expected);
    assertThat(output.getAll().lines().filter(line -> line.contains("exchange failed for")))
        .singleElement()
        .satisfies(line ->
            assertThat(line)
                .endsWith("exchange failed for hr-acme/acme-hr: IllegalStateException"));
    assertThat(output.getAll()).doesNotContain(QUESTION);
  }

  private void complete(boolean stream) {
    completions.complete(
        new Admitted(AIRLOCK, null),
        new CompletionRequest(QUESTION, List.of(), false, stream),
        HEADER,
        FakeAIsolateManager.forEric(),
        "acme-chat",
        caller);
  }

  /** The exchange's one line, which names the request's format. */
  private JsonNode line() {
    assertThat(audit.events()).hasSize(1);
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("event").asString()).isEqualTo("exchange");
    assertThat(line.path("format").asString()).isEqualTo("openai");
    return line;
  }
}
