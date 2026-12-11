package com.reportix.aisolate.airlock.domain.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.chat.ToolCallFailedException;
import com.reportix.aisolate.airlock.domain.door.DoorCalls;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A connector's error words, as the line writes them, and the three fixed sentences the borrower is
 * told (Decision 13): the entry's own, so a connector says nothing a door would not.
 */
class ConnectorErrorTest {

  static Stream<Arguments> words() {
    return Stream.of(
        arguments(
            ConnectorError.EXCHANGE_REFUSED,
            "exchange_refused",
            ToolCallFailedException.SERVER_UNREACHABLE),
        arguments(
            ConnectorError.EXCHANGE_UNREACHABLE,
            "exchange_unreachable",
            ToolCallFailedException.SERVER_UNREACHABLE),
        arguments(
            ConnectorError.SERVER_UNREACHABLE,
            "server_unreachable",
            ToolCallFailedException.SERVER_UNREACHABLE),
        arguments(
            ConnectorError.SERVER_FAILED, "server_failed", ToolCallFailedException.SERVER_REJECTED),
        arguments(
            ConnectorError.SERVER_ERROR, "server_error", ToolCallFailedException.SERVER_REJECTED),
        arguments(ConnectorError.UNREADABLE, "unreadable", DoorCalls.UNREADABLE),
        arguments(ConnectorError.TOO_LARGE, "too_large", DoorCalls.UNREADABLE));
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("words")
  void givenAConnectorError_whenWritten_thenItsWordAndItsSentenceAreTheDecidedOnes(
      ConnectorError error, String word, String sentence) {
    // Arrange: the row; a value added to the enum without a sentence does not compile, since
    // sentence() switches over every value

    // Act
    String written = error.json();
    String told = error.sentence();

    // Assert
    assertThat(written).isEqualTo(word);
    assertThat(told).isEqualTo(sentence);
  }
}
