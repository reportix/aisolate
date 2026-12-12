package com.reportix.aisolate.backend.domain.airlock;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.config.AirlockDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class ToolServerFormDTOTest {

  // The application configures nothing on its mapper: the naming strategy is on the classes.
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
    assertThat(written).doesNotContain("s3cret-Value-7", "client_secret");
    assertThat(logged).doesNotContain("s3cret-Value-7", "client_secret");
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
}
