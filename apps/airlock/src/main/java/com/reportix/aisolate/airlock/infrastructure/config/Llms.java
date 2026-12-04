package com.reportix.aisolate.airlock.infrastructure.config;

import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.sdk.Llm;
import com.reportix.aisolate.sdk.LlmException;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.web.client.RestClient;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;

/**
 * The pod's LLM catalog, one client per LLM, built once at start.
 *
 * @param main the one that answers the exchange; null in a discovery pod, which serves no airlock,
 *     and in a gateway's, whose models answer its callers alone
 */
public record Llms(CatalogLlm main, Map<String, CatalogLlm> byId) {

  static final Llms NONE = new Llms(null, Map.of());

  /**
   * @param readTimeout the model read timeout, for the clients that are not Boot's
   */
  static Llms connect(
      LlmCatalog catalog,
      RestClient.Builder http,
      ObservationRegistry observations,
      RetryTemplate retry,
      Duration readTimeout) {
    Map<String, CatalogLlm> byId =
        catalog.entries().stream()
            .collect(
                Collectors.toUnmodifiableMap(
                    LlmCatalog.Entry::id,
                    entry ->
                        switch (entry.provider()) {
                          case AirlockVersionDocument.OPENAI ->
                              new OpenAiLlm(entry, http, observations, readTimeout);
                          case AirlockVersionDocument.BEDROCK ->
                              new BedrockLlm(
                                  entry,
                                  StaticCredentialsProvider.create(
                                      AwsBasicCredentials.create(
                                          entry.accessKeyId(), entry.secretAccessKey())),
                                  observations,
                                  readTimeout);
                          default -> new OllamaLlm(entry, http, observations, retry);
                        }));
    // An immutable map refuses a null key: a catalogue read without a main one has none to look up.
    return new Llms(catalog.main() == null ? null : byId.get(catalog.main()), byId);
  }

  /** The provider of the model by this id; null when the catalogue has none by it. */
  public String providerOf(String id) {
    CatalogLlm llm = id == null ? null : byId.get(id);
    return llm == null ? null : llm.provider();
  }

  /** What {@code aisolate.llm(id)} returns. */
  public Llm get(String id) {
    CatalogLlm llm = id == null ? null : byId.get(id);
    if (llm == null) {
      throw new LlmException("no model named " + id + " in this airlock's space or globally");
    }
    return llm;
  }
}
