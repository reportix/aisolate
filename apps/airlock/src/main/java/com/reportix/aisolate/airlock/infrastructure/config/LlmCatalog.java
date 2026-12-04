package com.reportix.aisolate.airlock.infrastructure.config;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.BedrockModels;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * The airlock's LLMs as the controller rendered them into the airlock pod's env: {@code
 * AISOLATE_LLM}, the main one's id, and {@code AISOLATE_LLM_<i>_ID}, {@code _PROVIDER}, {@code
 * _URL}, {@code _MODEL}, an {@code openai} one's optional {@code _API_KEY} and a {@code bedrock}
 * one's {@code _ACCESS_KEY_ID} and {@code _SECRET_ACCESS_KEY}, read until the first missing {@code
 * _ID}. The controller resolved the levels; the pod never does. A gateway's pod is given its models
 * alone and no {@code AISOLATE_LLM}.
 *
 * @param main the id of the LLM that answers the exchange, one of {@code entries}; null when the
 *     catalogue was read without one
 */
public record LlmCatalog(String main, List<Entry> entries) {

  /**
   * @param apiKey the bearer of an {@code openai} one, from its Secret; null without one
   * @param accessKeyId the IAM access key of a {@code bedrock} one, from its Secret; null otherwise
   * @param secretAccessKey the secret of that access key; null otherwise
   * @param region the AWS Region a {@code bedrock} one's URL names, which signs its requests; null
   *     otherwise
   */
  public record Entry(
      String id,
      String provider,
      String url,
      String model,
      @JsonIgnore String apiKey,
      @JsonIgnore String accessKeyId,
      @JsonIgnore String secretAccessKey,
      @JsonIgnore String region) {

    public Entry(String id, String provider, String url, String model) {
      this(id, provider, url, model, null);
    }

    public Entry(String id, String provider, String url, String model, String apiKey) {
      this(id, provider, url, model, apiKey, null, null, null);
    }

    /**
     * The same model at another URL, its keys and its Region kept: the Region is the one the
     * catalog's URL named, which signs the requests wherever they go.
     */
    public Entry withUrl(String url) {
      return new Entry(id, provider, url, model, apiKey, accessKeyId, secretAccessKey, region);
    }

    /** Without the keys: an entry ends up in logs and failure messages. */
    @Override
    public String toString() {
      return "Entry[id="
          + id
          + ", provider="
          + provider
          + ", url="
          + url
          + ", model="
          + model
          + "]";
    }
  }

  /**
   * Refused at the start, as {@code DataSourceLogin.check}: a wrong entry would otherwise fail at
   * its first question, and a second entry with one id would silently replace the first.
   *
   * @param env the pod's environment by variable name, null for an unset one
   * @param mainRequired whether {@code AISOLATE_LLM} must name the main one: false for a gateway's
   *     pod alone. Without it a blank one is none, and one it names is still one of the entries.
   */
  public static LlmCatalog read(UnaryOperator<String> env, boolean mainRequired) {
    String main = env.apply("AISOLATE_LLM");
    if (blank(main)) {
      if (mainRequired) {
        throw new IllegalStateException("AISOLATE_LLM is blank");
      }
      main = null;
    }
    List<Entry> entries = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    for (int i = 0; env.apply("AISOLATE_LLM_" + i + "_ID") != null; i++) {
      String prefix = "AISOLATE_LLM_" + i + "_";
      boolean bedrock = AirlockVersionDocument.BEDROCK.equals(env.apply(prefix + "PROVIDER"));
      Entry entry =
          new Entry(
              env.apply(prefix + "ID"),
              env.apply(prefix + "PROVIDER"),
              env.apply(prefix + "URL"),
              env.apply(prefix + "MODEL"),
              blank(env.apply(prefix + "API_KEY")) ? null : env.apply(prefix + "API_KEY"),
              bedrock ? env.apply(prefix + "ACCESS_KEY_ID") : null,
              bedrock ? env.apply(prefix + "SECRET_ACCESS_KEY") : null,
              bedrock ? BedrockModels.region(env.apply(prefix + "URL")) : null);
      for (String field : List.of("ID", "URL", "MODEL")) {
        if (blank(env.apply(prefix + field))) {
          throw new IllegalStateException(prefix + field + " is blank");
        }
      }
      if (!ids.add(entry.id())) {
        throw new IllegalStateException("model " + entry.id() + " is defined twice");
      }
      if (!AirlockVersionDocument.PROVIDERS.contains(entry.provider())) {
        throw new IllegalStateException(
            "model "
                + entry.id()
                + ": provider "
                + entry.provider()
                + " is not one of "
                + AirlockVersionDocument.PROVIDERS);
      }
      if (bedrock) {
        checkBedrock(entry, prefix);
      }
      entries.add(entry);
    }
    if (main != null && !ids.contains(main)) {
      throw new IllegalStateException(
          "AISOLATE_LLM " + main + " is none of the AISOLATE_LLM_<i>_ID");
    }
    return new LlmCatalog(main, List.copyOf(entries));
  }

  /** Its keys and its Region: Bedrock signs every request with both. */
  private static void checkBedrock(Entry entry, String prefix) {
    if (blank(entry.accessKeyId())) {
      throw new IllegalStateException(prefix + "ACCESS_KEY_ID is blank");
    }
    if (blank(entry.secretAccessKey())) {
      throw new IllegalStateException(prefix + "SECRET_ACCESS_KEY is blank");
    }
    if (entry.region() == null) {
      throw new IllegalStateException(
          "model " + entry.id() + ": the URL " + BedrockModels.REGION_RULE);
    }
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }
}
