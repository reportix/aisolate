package com.reportix.aisolate.airlock.infrastructure.config;

import io.micrometer.observation.ObservationRegistry;
import java.net.ProxySelector;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.ai.bedrock.converse.BedrockChatOptions;
import org.springframework.ai.bedrock.converse.BedrockProxyChatModel;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.regions.Region;

/**
 * One catalog LLM on Amazon Bedrock ({@link CatalogLlm}), through its Converse API. Its URL is the
 * runtime endpoint, whose Region signs the requests. Chat is Spring AI's Converse model on a client
 * AIsolate builds ({@link BedrockClient}), wrapped in {@link BedrockChat}; embed is refused.
 */
public final class BedrockLlm implements CatalogLlm {

  private final LlmCatalog.Entry entry;
  private final ChatModel chatModel;

  /**
   * @param credentials the model's keys, as the AWS SDK reads them
   * @param readTimeout the pod's model read timeout
   */
  BedrockLlm(
      LlmCatalog.Entry entry,
      AwsCredentialsProvider credentials,
      ObservationRegistry observations,
      Duration readTimeout) {
    this.entry = entry;
    BedrockProxyChatModel converse =
        new BedrockProxyChatModel(
            BedrockClient.runtime(
                URI.create(entry.url()),
                Region.of(entry.region()),
                credentials,
                readTimeout,
                ProxySelector.getDefault()),
            BedrockClient.NO_ASYNC,
            // No temperature, as for openai: the grounding checks, not sampling, make answers
            // reliable
            BedrockChatOptions.builder().model(entry.model()).build(),
            observations,
            ToolCallingManager.builder().observationRegistry(observations).build());
    converse.setObservationConvention(CatalogLlm.chatSpans(entry));
    this.chatModel = new BedrockChat(converse, entry);
  }

  @Override
  public String provider() {
    return entry.provider();
  }

  @Override
  public ChatModel chatModel() {
    return chatModel;
  }

  @Override
  public float[] embed(String text) {
    return embed(List.of(text)).getFirst();
  }

  /**
   * Bedrock embeds through InvokeModel, with a request body per model family; a mapper per family
   * goes here.
   */
  @Override
  public List<float[]> embed(List<String> texts) {
    throw CatalogLlm.cannotEmbed(entry);
  }

  @Override
  public String chat(String prompt) {
    return chatModel.call(prompt);
  }
}
