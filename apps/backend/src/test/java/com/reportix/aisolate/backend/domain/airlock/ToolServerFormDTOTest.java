package com.reportix.aisolate.backend.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.config.AirlockDocument;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class ToolServerFormDTOTest {

  // Nothing is configured on the backend's mapper: the naming strategy is on the classes.
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static ToolServerFormDTO row(String json) {
    return JSON.readValue(json, ToolServerFormDTO.class);
  }

  @Test
  void givenATypedSecret_whenSerialised_thenNoSecretAndNoClientSecretKey() {
    // Arrange: the row as the AIsolate UI sends it, the secret typed once
    ToolServerFormDTO row =
        row(
            """
            {"id":"archive","url":"https://archive.internal.example/mcp",
             "audience":"archive-api","client_id":"aisolate","client_secret":"s3cret-Value-7"}
            """);

    // Act
    String written = JSON.writeValueAsString(row);
    String logged = row.toString();

    // Assert: read in, never written out, so neither a stored definition nor an answer nor a log
    // line holds it
    assertThat(row.clientSecret()).isEqualTo("s3cret-Value-7");
    assertThat(written.contains("s3cret-Value-7")).as("the client secret written").isFalse();
    assertThat(written.contains("client_secret")).as("client_secret written").isFalse();
    assertThat(logged.contains("s3cret-Value-7")).as("the client secret logged").isFalse();
    assertThat(logged.contains("client_secret")).as("client_secret logged").isFalse();
    assertThat(logged).startsWith("ToolServerFormDTO{").contains("\"client_id\":\"aisolate\"");
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"\"", "\"  \"", "null"})
  void givenABlankClientId_whenRead_thenNone(String clientId) {
    // Arrange: a blank text of a form is none, as everywhere else in it
    String json =
        """
        {"id":"archive","url":"https://archive.internal.example/mcp","audience":"archive-api",
         "client_id":%s}
        """
            .formatted(clientId);

    // Act
    ToolServerFormDTO row = row(json);

    // Assert: the tool server's client is then AIsolate's own
    assertThat(row.clientId()).isNull();
    assertThat(row.toToolServer().clientId()).isNull();
  }

  @ParameterizedTest
  @CsvSource(
      value = {
        "'', ",
        "' ', ",
        "records-archive-ts-archive-k3x9pa, records-archive-ts-archive-k3x9pa"
      })
  void givenARow_whenAsDocument_thenTheFields(String secretRef, String expected) {
    // Arrange: padded as pasted, with a secret typed beside it
    ToolServerFormDTO row =
        new ToolServerFormDTO(
            " archive ",
            " https://archive.internal.example/mcp\t",
            " archive-api ",
            " aisolate ",
            secretRef,
            "s3cret-Value-7");

    // Act
    AirlockDocument.ToolServer document = row.toToolServer();

    // Assert: stripped; a row not yet given a Secret names none; nothing of the secret itself,
    // which only its Secret holds
    assertThat(document)
        .isEqualTo(
            new AirlockDocument.ToolServer(
                "archive",
                "https://archive.internal.example/mcp",
                "archive-api",
                "aisolate",
                expected));
  }

  /** archive with its Secret already made, and the client {@code clientId} names. */
  private static ToolServerFormDTO kept(String clientId) {
    return new ToolServerFormDTO(
        "archive",
        "https://archive.internal.example/mcp",
        "archive-api",
        clientId,
        "records-archive-ts-archive-k3x9pa",
        null);
  }

  /** minutes as the form sends it: a Secret's name, a secret, both or neither. */
  private static ToolServerFormDTO minutes(String secretRef, String clientSecret) {
    return new ToolServerFormDTO(
        "minutes",
        "https://minutes.internal.example/mcp",
        "minutes-api",
        null,
        secretRef,
        clientSecret);
  }

  static Stream<Arguments> givenARow_whenCredentialProblems_thenRequiredWithNeitherSecretNorName() {
    return Stream.of(
        arguments(named("a typed secret", minutes(null, "s3cret-Value-7")), List.of()),
        arguments(
            named("a Secret's name", minutes("records-archive-ts-minutes-p2m8qa", null)),
            List.of()),
        arguments(
            named("neither", minutes(null, null)),
            List.of("tool_servers[1].client_secret: required")),
        arguments(
            named("a blank secret and a blank name", minutes(" ", "   ")),
            List.of("tool_servers[1].client_secret: required")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenARow_whenCredentialProblems_thenRequiredWithNeitherSecretNorName(
      ToolServerFormDTO row, List<String> expected) {
    // Arrange: behind a row that keeps its Secret, so the sentence names the row it is about
    List<ToolServerFormDTO> rows = List.of(kept(null), row);

    // Act
    List<String> problems = ToolServerFormDTO.credentialProblems(rows);

    // Assert: a new tool server needs its secret; a saved one keeps its Secret until replaced
    assertThat(problems).containsExactlyElementsOf(expected);
    assertThat(problems).noneMatch(problem -> problem.contains("s3cret-Value-7"));
  }

  @Test
  void givenATypedSecret_whenAsASecretRow_thenItsSecretHoldsItUnderClientSecret() {
    // Arrange
    ToolServerFormDTO row = minutes(null, "s3cret-Value-7");

    // Act
    Map<String, String> data = row.secretData();
    ToolServerFormDTO named = row.withSecretRef("records-archive-ts-minutes-p2m8qa");

    // Assert: the key the pods read; the row keeps everything else when its Secret is named
    assertThat(row.bringsCredentials()).isTrue();
    assertThat(data).containsOnlyKeys("clientSecret");
    assertThat(data.get("clientSecret")).isEqualTo(row.clientSecret());
    assertThat(named).isEqualTo(minutes("records-archive-ts-minutes-p2m8qa", "s3cret-Value-7"));
    assertThat(List.of(row.listField(), row.credentialField(), row.secretKind()))
        .containsExactly("tool_servers", "client_secret", "ts");
  }

  @ParameterizedTest
  @CsvSource(value = {"aisolate-archive, aisolate-archive", "'', ''"})
  void givenAClientId_whenBoundTo_thenTheSecretIsThatClientsAlone(String clientId, String bound) {
    // Arrange: none is AIsolate's own client
    ToolServerFormDTO row = kept(clientId);

    // Act
    String boundTo = row.boundTo();

    // Assert: the secret goes to the identity provider for that client, never to the address
    assertThat(boundTo).isEqualTo(bound);
    assertThat(row.boundField()).isEqualTo("client_id");
  }
}
