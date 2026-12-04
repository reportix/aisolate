package com.reportix.aisolate.airlock.domain.openai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
  void givenADocumentNoWriterWrites_whenACompletionAndALastChunkCarryIt_thenItsBytesUnchanged() {
    // Arrange: characters of two, three and four bytes and a line separator as themselves; a space
    // after a colon, an escape of a character a writer leaves as itself and a number's exponent,
    // which a document read and written again would lose
    byte[] document =
        "{\"answer\": \"\u00fc \u20ac \uD83D\uDE42 \u2028 \\u00fc\",\"value\":1.0E7}"
            .getBytes(StandardCharsets.UTF_8);
    Completions completions = new Completions(JsonMapper.builder().build());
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

  @Test
  void
      givenNoContent_whenACompletionOrAContentChunkIsWritten_thenRefusedRatherThanAnEmptyMessage() {
    // Arrange: null is the last chunk's empty delta, which a completion or a content chunk is not
    Completions completions = new Completions(JsonMapper.builder().build());
    Completions.Header header =
        new Completions.Header("chatcmpl-4bf92f3577b34da6a3ce929d0e0e4736", 0, "hr-contracts");

    // Act
    Throwable completion =
        catchThrowable(() ->
            completions.completion(header, null, 1, 1, "{}".getBytes(StandardCharsets.UTF_8)));
    Throwable chunk = catchThrowable(() -> completions.contentChunk(header, null));

    // Assert
    assertThat(completion).isInstanceOf(NullPointerException.class);
    assertThat(chunk).isInstanceOf(NullPointerException.class);
  }
}
