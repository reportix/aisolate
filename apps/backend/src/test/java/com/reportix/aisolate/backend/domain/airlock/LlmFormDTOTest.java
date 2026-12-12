package com.reportix.aisolate.backend.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

class LlmFormDTOTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final TypeReference<List<LlmFormDTO>> ROWS = new TypeReference<>() {};

  /** A Bedrock row up to its URL. */
  private static final String CLAUDE = "{\"id\":\"claude\",\"provider\":\"bedrock\",\"url\":";

  private static final String MODEL = ",\"model\":\"anthropic.claude-haiku-4-5-20251001-v1:0\"";

  /** A Bedrock row up to its credentials, its closing brace left out. */
  private static final String BEDROCK =
      CLAUDE + "\"https://bedrock-runtime.eu-central-1.amazonaws.com\"" + MODEL;

  private static final String KEYS = ",\"access_key_id\":\"AKID\",\"secret_access_key\":\"s3cret\"";

  private static List<LlmFormDTO> rows(String json) {
    return JSON.readValue(json, ROWS);
  }

  @Test
  void givenAnOpenAiRowWithAKey_whenStored_thenValidAndTheKeyLeavesNoTrace() {
    // Arrange
    LlmFormDTO row =
        rows("""
        [{"id":"gpt","provider":"openai","url":"https://api.openai.com/v1",
          "model":"gpt-4o-mini","api_key":"sk-s3cret"}]
        """)
            .getFirst();

    // Act
    List<String> errors = LlmFormDTO.validate(List.of(row));
    String stored = JSON.writeValueAsString(row);

    // Assert
    assertThat(errors).isEmpty();
    assertThat(row.bringsCredentials()).isTrue();
    assertThat(row.secretData()).containsExactly(Map.entry("apiKey", "sk-s3cret"));
    assertThat(stored.contains("sk-s3cret")).as("the API key stored").isFalse();
    assertThat(stored.contains("api_key")).as("api_key stored").isFalse();
    assertThat(row.toString().contains("sk-s3cret")).as("the API key printed").isFalse();
    assertThat(row.toLlm().secretRef()).isNull();
  }

  @Test
  void givenABedrockRowWithItsKeys_whenStored_thenValidAndTheKeysLeaveNoTrace() {
    // Arrange: both keys typed once, with the spaces a paste brings
    LlmFormDTO row =
        rows("""
        [{"id":"claude","provider":"bedrock",
          "url":"https://bedrock-runtime.eu-central-1.amazonaws.com",
          "model":"eu.anthropic.claude-haiku-4-5-20251001-v1:0",
          "access_key_id":" AKIDT3ST81 ","secret_access_key":" aws-s3cret-82 "}]
        """)
            .getFirst();

    // Act
    List<String> errors = LlmFormDTO.validate(List.of(row));
    String stored = JSON.writeValueAsString(row);

    // Assert: its Secret holds both, stripped; no response, document or log line holds either
    assertThat(errors).isEmpty();
    assertThat(row.bringsCredentials()).isTrue();
    assertThat(row.secretData())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of("accessKeyId", "AKIDT3ST81", "secretAccessKey", "aws-s3cret-82"));
    assertThat(row.credentialField()).isEqualTo("access_key_id");
    assertThat(row.secretKind()).isEqualTo("llm");
    assertThat(stored.contains("AKIDT3ST81")).as("the access key id stored").isFalse();
    assertThat(stored.contains("aws-s3cret-82")).as("the secret key stored").isFalse();
    assertThat(stored.contains("access_key_id")).as("access_key_id stored").isFalse();
    assertThat(stored.contains("secret_access_key")).as("secret_access_key stored").isFalse();
    assertThat(row.toString().contains("AKIDT3ST81")).as("the access key id printed").isFalse();
    assertThat(row.toString().contains("aws-s3cret-82")).as("the secret key printed").isFalse();
    assertThat(row.toLlm().secretRef()).isNull();
  }

  @Test
  void givenAnOllamaRowNamingASecret_whenRead_thenItNamesNone() {
    // Arrange: a model switched from OpenAI-compatible to Ollama, sent back with its old Secret
    String json =
        """
        [{"id":"gpt","provider":"ollama","url":"http://ollama:11434","model":"gemma3",
          "secret_ref":"acme-llm-gpt-a1b2c3"}]
        """;

    // Act
    LlmFormDTO row = rows(json).getFirst();

    // Assert: its Secret goes once the save commits
    assertThat(row.secretRef()).isEmpty();
    assertThat(row.toLlm().secretRef()).isNull();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\"id\":\"gpt\",\"provider\":\"openai\",\"url\":\"https://api.openai.com/v1\","
            + "\"model\":\"gpt-4o-mini\"}|",
        "{\"id\":\"gpt\",\"provider\":\"openai\",\"url\":\"http://ollama:11434/v1\","
            + "\"model\":\"granite4.1:8b\",\"api_key\":\"ollama\"}|",
        "{\"id\":\"qwen\",\"provider\":\"vllm\",\"url\":\"http://vllm:8000/v1\","
            + "\"model\":\"c\"}|llms[0].provider: vllm is not one of [ollama, openai, bedrock]",
        "{\"id\":\"granite\",\"provider\":\"ollama\",\"url\":\"http://ollama:11434\",\"model\":\"g\",\"api_key\":\"sk\"}|llms[0].api_key:"
            + " an Ollama model takes no API key",
        "{\"id\":\"gpt\",\"provider\":\"openai\",\"url\":\"https://api.openai.com/v1?key=sk\",\"model\":\"m\"}|llms[0].url:"
            + " carries the parameter key; give the credentials in their own fields",
        "{\"id\":\"granite\",\"provider\":\"ollama\",\"url\":\"http://ollama:11434\","
            + "\"model\":\" \"}|llms[0].model: required",
        "{\"id\":\"granite\",\"provider\":\"ollama\",\"url\":\"http://o:11434\","
            + "\"model\":\"m\"},{\"id\":\"granite\",\"provider\":\"ollama\","
            + "\"url\":\"http://o:11434\",\"model\":\"m\"}|llms[1].id: granite is listed twice",
        // A Bedrock model: its URL names the Region that signs, and its Secret holds two keys
        BEDROCK + KEYS + "}|",
        BEDROCK + ",\"secret_ref\":\"acme-llm-claude-a1b2c3\"}|",
        CLAUDE
            + "\"https://bedrock.example.com\""
            + MODEL
            + KEYS
            + "}|llms[0].url: names no AWS Region: a Bedrock URL's host holds"
            + " bedrock-runtime.<region>, as in https://bedrock-runtime.eu-central-1.amazonaws.com",
        CLAUDE
            + "\"https://bedrock.example.com?key=sk\""
            + MODEL
            + KEYS
            + "}|llms[0].url: carries the parameter key; give the credentials in their own fields",
        BEDROCK + "}|llms[0].access_key_id: required & llms[0].secret_access_key: required",
        BEDROCK
            + ",\"access_key_id\":\"AKID\"}|llms[0].secret_access_key: required with"
            + " access_key_id",
        BEDROCK
            + ",\"secret_access_key\":\"s3cret\",\"secret_ref\":\"acme-llm-claude-a1b2c3\"}"
            + "|llms[0].access_key_id: required with secret_access_key",
        BEDROCK
            + KEYS
            + ",\"api_key\":\"sk\"}|llms[0].api_key: a Bedrock model takes an access key, not an"
            + " API key",
        "{\"id\":\"gpt\",\"provider\":\"openai\",\"url\":\"https://api.openai.com/v1\","
            + "\"model\":\"m\",\"access_key_id\":\"AKID\"}|llms[0].access_key_id: only a Bedrock"
            + " model takes an access key",
        "{\"id\":\"granite\",\"provider\":\"ollama\",\"url\":\"http://ollama:11434\","
            + "\"model\":\"g\",\"secret_access_key\":\"s3cret\"}|llms[0].access_key_id: only a"
            + " Bedrock model takes an access key",
      })
  void givenRows_whenValidated_thenTheirProblemOrNone(String row, String expected) {
    // Arrange: one row, or several separated by commas
    List<LlmFormDTO> rows = rows("[" + row + "]");

    // Act
    List<String> errors = LlmFormDTO.validate(rows);

    // Assert: no message, one, or several joined by " & "
    assertThat(errors).isEqualTo(expected == null ? List.of() : List.of(expected.split(" & ")));
  }

  @Test
  void givenUrlWithACredential_whenValidate_thenTheRowIsNamedAndTheUrlNeverEchoed() {
    // Arrange: which URLs carry one is UrlsTest's
    List<LlmFormDTO> rows =
        rows(
            """
            [{"id":"granite","provider":"ollama","url":"http://user:hunter2@ollama:11434",
              "model":"g"}]
            """);

    // Act
    List<String> errors = LlmFormDTO.validate(rows);

    // Assert
    assertThat(errors).singleElement().asString().startsWith("llms[0].url: carries");
    assertThat(errors.getFirst().contains("hunter2")).as("the password in the error").isFalse();
  }
}
