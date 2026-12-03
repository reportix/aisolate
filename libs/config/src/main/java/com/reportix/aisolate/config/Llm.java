package com.reportix.aisolate.config;

/**
 * An LLM a version may use, by id: globally, on a space, the airlock or the version, the nearest
 * definition of an id winning ({@link Configuration#llmsOf}). It has no type: the same entry chats
 * or embeds, as far as its model can.
 *
 * @param provider one of {@link AirlockVersionDocument#PROVIDERS}, which the airlock pod has a
 *     client for
 * @param url the model server's base URL, under the same rules as a data source's; an {@code
 *     openai} one's ends in its API version, {@code https://api.openai.com/v1}; a {@code bedrock}
 *     one's is the runtime endpoint, whose host names the Region, {@code
 *     https://bedrock-runtime.eu-central-1.amazonaws.com}
 * @param model the name the server knows, for example {@code granite4.1:8b}
 * @param secretRef the Secret of its keys, by provider: {@code apiKey}, an {@code openai} one's API
 *     key, null without one; {@code accessKeyId} and {@code secretAccessKey}, a {@code bedrock}
 *     one's access key, which it always names. The keys never sit in a document.
 */
public record Llm(String id, String provider, String url, String model, String secretRef) {

  /** An LLM without an API key. */
  public Llm(String id, String provider, String url, String model) {
    this(id, provider, url, model, null);
  }
}
