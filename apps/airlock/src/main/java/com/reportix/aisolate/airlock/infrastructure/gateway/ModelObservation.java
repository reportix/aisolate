package com.reportix.aisolate.airlock.infrastructure.gateway;

import com.reportix.aisolate.airlock.domain.gateway.AnswerAssembly;
import com.reportix.aisolate.airlock.domain.gateway.Ending;
import com.reportix.aisolate.airlock.domain.gateway.GatewayCall;
import com.reportix.aisolate.airlock.infrastructure.config.LlmCatalog;
import io.micrometer.common.KeyValues;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.observation.ChatModelObservationDocumentation;
import org.springframework.ai.chat.observation.DefaultChatModelObservationConvention;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * A gateway's model call as Spring AI observes an airlock's: its span {@code chat <model>} inside
 * the gateway's, and its token counter {@code gen_ai.client.token.usage}, which keeps its tag keys,
 * so the pod's filter tags it by airlock and version. The observation is made of counts alone: its
 * prompt holds no message and its options the catalogue's model name only, and its answer the
 * server's token counts, no message either.
 */
public final class ModelObservation {

  /** The model's catalogue id on its span, as an airlock's model spans carry it. */
  private static final String LLM = "aisolate.llm";

  private final ObservationRegistry registry;

  public ModelObservation(ObservationRegistry registry) {
    this.registry = registry;
  }

  /**
   * Observes {@code body}, the call, under the current observation: the gateway's.
   *
   * @param answer what the call delivered, read once it ended for the server's token counts
   */
  public Ending call(
      LlmCatalog.Entry entry, GatewayCall call, Supplier<Ending> body, AnswerAssembly answer) {
    ChatModelObservationContext context =
        ChatModelObservationContext.builder()
            .prompt(new Prompt(List.of(), ChatOptions.builder().model(entry.model()).build()))
            .provider(entry.provider())
            .streaming(call.request().stream())
            .build();
    return ChatModelObservationDocumentation.CHAT_MODEL_OPERATION
        .observation(null, spans(entry), () -> context, registry)
        .observe(() -> {
          Ending ending = body.get();
          // No counts reported, no answer to count: the meter is not moved by a failure's zero
          if (answer.inputTokens() != null || answer.outputTokens() != null) {
            context.setResponse(
                new ChatResponse(
                    List.of(),
                    ChatResponseMetadata.builder()
                        .model(entry.model())
                        .usage(new DefaultUsage(answer.inputTokens(), answer.outputTokens()))
                        .build()));
          }
          return ending;
        });
  }

  private static DefaultChatModelObservationConvention spans(LlmCatalog.Entry entry) {
    return new DefaultChatModelObservationConvention() {
      @Override
      public KeyValues getHighCardinalityKeyValues(ChatModelObservationContext context) {
        return super.getHighCardinalityKeyValues(context).and(LLM, entry.id());
      }
    };
  }
}
