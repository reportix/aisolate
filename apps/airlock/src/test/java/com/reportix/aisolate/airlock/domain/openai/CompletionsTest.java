package com.reportix.aisolate.airlock.domain.openai;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class CompletionsTest {

  @Test
  void givenATracedExchange_whenItsHeaderIsMade_thenItsTraceIdAndTheSecondTheRequestArrived() {
    // Arrange: a request that arrived three quarters into a second
    Instant arrived = Instant.parse("2025-12-05T16:00:00.750Z");

    // Act
    Completions.Header header =
        Completions.header("4bf92f3577b34da6a3ce929d0e0e4736", arrived, "hr-contracts");

    // Assert: the second it arrived in, never the next one
    assertThat(header)
        .isEqualTo(
            new Completions.Header(
                "chatcmpl-4bf92f3577b34da6a3ce929d0e0e4736", 1764950400L, "hr-contracts"));
  }

  @Test
  void givenAnExchangeNothingTraces_whenItsHeaderIsMade_thenThirtyTwoRandomHexDigits() {
    // Arrange
    Instant arrived = Instant.parse("2025-12-05T16:00:00Z");

    // Act
    Completions.Header first = Completions.header(null, arrived, "hr-contracts");
    Completions.Header second = Completions.header(null, arrived, "hr-contracts");

    // Assert: an id all the same, and never the same one twice
    assertThat(first.id()).matches("chatcmpl-[0-9a-f]{32}");
    assertThat(second.id()).matches("chatcmpl-[0-9a-f]{32}").isNotEqualTo(first.id());
  }

  @Test
  void givenADocumentBeyondAscii_whenACompletionAndALastChunkCarryIt_thenItsBytesUnchanged() {
    // Arrange: as the pod's mapper writes an answer, characters of two, three and four bytes, a
    // line separator as itself and a control character as its escape
    JsonMapper json = JsonMapper.builder().build();
    byte[] document =
        json.writeValueAsBytes(Map.of("answer", "\u00fc \u20ac \uD83D\uDE42 \u2028 \u0007"));
    Completions completions = new Completions(json);
    Completions.Header header =
        new Completions.Header("chatcmpl-4bf92f3577b34da6a3ce929d0e0e4736", 0, "hr-contracts");

    // Act
    byte[] completion = completions.completion(header, "Yes.", 1, 1, document);
    byte[] lastChunk =
        completions.lastChunk(header, 1, 1, document).getBytes(StandardCharsets.UTF_8);

    // Assert: the document is the last member, its bytes as they came
    ByteArrayOutputStream tail = new ByteArrayOutputStream();
    tail.writeBytes(",\"aisolate\":".getBytes(StandardCharsets.UTF_8));
    tail.writeBytes(document);
    tail.writeBytes("}".getBytes(StandardCharsets.UTF_8));
    assertThat(completion).endsWith(tail.toByteArray());
    assertThat(lastChunk).endsWith(tail.toByteArray());
  }
}
