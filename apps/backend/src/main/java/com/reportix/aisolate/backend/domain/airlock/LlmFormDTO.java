package com.reportix.aisolate.backend.domain.airlock;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.reportix.aisolate.config.AirlockVersionDocument;
import com.reportix.aisolate.config.BedrockModels;
import com.reportix.aisolate.config.Llm;
import com.reportix.aisolate.config.Names;
import com.reportix.aisolate.config.Urls;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

/**
 * One model of a space, an airlock or the install: {@code {id, provider, url, model}}, every field
 * required. An {@code openai} one may have an API key; a {@code bedrock} one needs an access key,
 * its id and its secret. Write-only, as a data source's password, they become a Secret and {@code
 * secret_ref} its name ({@link DataSourceSecrets}). Only an {@code openai} or a {@code bedrock} row
 * names one: another provider's drops it, and its Secret goes once the save commits.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LlmFormDTO(
    String id,
    String provider,
    String url,
    String model,
    String secretRef,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String apiKey,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String accessKeyId,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String secretAccessKey)
    implements SecretRow<LlmFormDTO> {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  public LlmFormDTO {
    id = strip(id);
    provider = strip(provider);
    url = strip(url);
    model = strip(model);
    secretRef =
        AirlockVersionDocument.OPENAI.equals(provider)
                || AirlockVersionDocument.BEDROCK.equals(provider)
            ? strip(secretRef)
            : "";
  }

  /** A document's model as a row: its Secret's name, if any, and no key. */
  public static LlmFormDTO of(Llm llm) {
    return new LlmFormDTO(
        llm.id(), llm.provider(), llm.url(), llm.model(), llm.secretRef(), null, null, null);
  }

  /** The rows as sent, none null. */
  public static List<LlmFormDTO> clean(List<LlmFormDTO> rows) {
    return rows == null ? List.of() : rows.stream().filter(Objects::nonNull).toList();
  }

  public static List<Llm> toLlms(List<LlmFormDTO> rows) {
    return rows.stream().map(LlmFormDTO::toLlm).toList();
  }

  /** The row as a document holds it: the key stays in its Secret. */
  public Llm toLlm() {
    return new Llm(id, provider, url, model, secretRef.isEmpty() ? null : secretRef);
  }

  /** A Bedrock row's keys, either of them typed, replace its Secret; another's API key does. */
  @Override
  public boolean bringsCredentials() {
    return bedrock() ? typed(accessKeyId) || typed(secretAccessKey) : typed(apiKey);
  }

  @Override
  public LlmFormDTO withSecretRef(String ref) {
    return new LlmFormDTO(id, provider, url, model, ref, apiKey, accessKeyId, secretAccessKey);
  }

  /** A Bedrock row's Secret holds its access key, both parts; another's, its API key. */
  @Override
  public Map<String, String> secretData() {
    return bedrock()
        ? Map.of("accessKeyId", accessKeyId.strip(), "secretAccessKey", secretAccessKey.strip())
        : Map.of("apiKey", apiKey.strip());
  }

  @Override
  public String listField() {
    return "llms";
  }

  @Override
  public String credentialField() {
    return bedrock() ? "access_key_id" : "api_key";
  }

  @Override
  public String secretKind() {
    return "llm";
  }

  /**
   * One message per problem, each naming its row and field: {@code llms[1].id: …}. A row's {@code
   * secret_ref} counts as its keys, however it was set: a space's or an airlock's save keeps the
   * one the client sent, and an update gives a row without one the stored row's ({@link
   * DataSourceSecrets#keepRefs}). {@link DataSourceSecrets#problems} then judges the name: with a
   * cluster it refuses any but the stored row's, so any sent on a create ({@code secret_ref: not a
   * Secret of this space}); without one, a name AIsolate would give the owner passes, as for an
   * {@code openai} row.
   */
  public static List<String> validate(List<LlmFormDTO> rows) {
    return validate(rows, true);
  }

  /**
   * A version's rows, as {@link #validate} but asking no Bedrock row for its keys: a version holds
   * none, and {@link VersionFormDTO#validate} refuses such a row whole.
   */
  static List<String> validateKeyless(List<LlmFormDTO> rows) {
    return validate(rows, false);
  }

  private static List<String> validate(List<LlmFormDTO> rows, boolean keyed) {
    List<String> errors = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    for (int i = 0; i < rows.size(); i++) {
      LlmFormDTO row = rows.get(i);
      String at = "llms[" + i + "].";
      if (row.id().isEmpty()) {
        errors.add(at + "id: required");
      } else if (!Names.LLM_ID.matcher(row.id()).matches()) {
        errors.add(at + "id: " + Names.LLM_ID_RULE);
      } else if (!ids.add(row.id())) {
        errors.add(at + "id: " + row.id() + " is listed twice");
      }
      String provider = AirlockVersionDocument.providerProblem(row.provider());
      if (row.provider().isEmpty()) {
        errors.add(at + "provider: required");
      } else if (provider != null) {
        errors.add(at + "provider: " + provider);
      } else if (row.bedrock()) {
        if (keyed) {
          row.checkAccessKey(at, errors);
        }
      } else {
        if (typed(row.accessKeyId()) || typed(row.secretAccessKey())) {
          errors.add(at + "access_key_id: only a Bedrock model takes an access key");
        }
        if (typed(row.apiKey()) && !AirlockVersionDocument.OPENAI.equals(row.provider())) {
          errors.add(at + "api_key: an Ollama model takes no API key");
        }
      }
      String urlProblem = row.url().isEmpty() ? null : Urls.problem(row.url());
      if (row.url().isEmpty()) {
        errors.add(at + "url: required");
      } else if (urlProblem != null) {
        errors.add(at + "url: " + urlProblem);
      } else if (row.bedrock() && BedrockModels.region(row.url()) == null) {
        // The Region signs every request: the pod could not call the model without it.
        errors.add(at + "url: " + BedrockModels.REGION_RULE);
      }
      if (row.model().isEmpty()) {
        errors.add(at + "model: required");
      }
    }
    return errors;
  }

  /** Both parts of the access key, or neither and a kept Secret; never an API key. */
  private void checkAccessKey(String at, List<String> errors) {
    if (typed(apiKey)) {
      errors.add(at + "api_key: a Bedrock model takes an access key, not an API key");
    }
    boolean id = typed(accessKeyId);
    boolean secret = typed(secretAccessKey);
    if (!id && !secret && secretRef.isEmpty()) {
      errors.add(at + "access_key_id: required");
      errors.add(at + "secret_access_key: required");
    } else if (id && !secret) {
      errors.add(at + "secret_access_key: required with access_key_id");
    } else if (secret && !id) {
      errors.add(at + "access_key_id: required with secret_access_key");
    }
  }

  private boolean bedrock() {
    return AirlockVersionDocument.BEDROCK.equals(provider);
  }

  /** The row as the API returns it, so no key reaches a log line through it. */
  @Override
  public String toString() {
    return "LlmFormDTO" + JSON.writeValueAsString(this);
  }

  private static String strip(String s) {
    return s == null ? "" : s.strip();
  }

  private static boolean typed(String credential) {
    return credential != null && !credential.isBlank();
  }
}
