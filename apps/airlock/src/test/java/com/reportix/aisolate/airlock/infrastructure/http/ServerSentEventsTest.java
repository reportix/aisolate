package com.reportix.aisolate.airlock.infrastructure.http;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The data of a stream's events as server-sent events frame them: what the gateway relays and a
 * connector reads its tool server's answer from.
 */
class ServerSentEventsTest {

  private static final long NO_LIMIT = Long.MAX_VALUE;

  @Test
  void givenDataLinesSplitAcrossEvents_whenRead_thenEachEventsDataJoinedByLineBreaks()
      throws IOException {
    // Arrange: one event of two data lines, one written with no space after the colon
    ServerSentEvents events = events("data: first\ndata:second\n\ndata: third\n\n", NO_LIMIT);
    AtomicInteger signs = new AtomicInteger();

    // Act
    List<String> read = readAll(events, signs::incrementAndGet);

    // Assert: the sign ran at each of the five lines, which is what keeps a watchdog quiet
    assertThat(read).containsExactly("first\nsecond", "third");
    assertThat(signs).hasValue(5);
  }

  @ParameterizedTest
  @ValueSource(strings = {"\r\n", "\r", "\n"})
  void givenLinesEndedByCrLfCrAndLf_whenRead_thenEachEnds(String end) throws IOException {
    // Arrange: one byte per read, so that a CR and its LF come apart between two reads
    String stream = "data: one" + end + end + "data: two" + end + "data: three" + end + end;
    ServerSentEvents events = new ServerSentEvents(trickle(stream), NO_LIMIT);

    // Act
    List<String> read = readAll(events, () -> {});

    // Assert
    assertThat(read).containsExactly("one", "two\nthree");
  }

  @Test
  void givenACommentOnlyEvent_whenRead_thenSkipped() throws IOException {
    // Arrange: what a server sends to keep its connection alive
    ServerSentEvents events = events(": keep-alive\n\n: still here\n\ndata: answer\n\n", NO_LIMIT);

    // Act
    List<String> read = readAll(events, () -> {});

    // Assert
    assertThat(read).containsExactly("answer");
  }

  @Test
  void givenFieldsOtherThanData_whenRead_thenOnlyTheDataKept() throws IOException {
    // Arrange: an MCP server names its events and may number them
    ServerSentEvents events =
        events("event: message\nid: 7\nretry: 1000\ndata: {\"id\":1}\n\n", NO_LIMIT);

    // Act
    List<String> read = readAll(events, () -> {});

    // Assert
    assertThat(read).containsExactly("{\"id\":1}");
  }

  @Test
  void givenAStreamEndingInTheMiddleOfAnEvent_whenRead_thenThatEventDropped() throws IOException {
    // Arrange: no blank line after the second event's data
    ServerSentEvents events = events("data: whole\n\ndata: cut off\n", NO_LIMIT);

    // Act
    List<String> read = readAll(events, () -> {});

    // Assert
    assertThat(read).containsExactly("whole");
  }

  static Stream<Arguments> eventsPastTheLimit() {
    return Stream.of(
        arguments(named("one line past it", "data: " + "x".repeat(20) + "\n\n")),
        arguments(
            named(
                "lines each within it, together past it",
                "data: 12\n" + ": comment\n" + "data: 34\n" + "data: 56\n\n")));
  }

  @ParameterizedTest
  @MethodSource("eventsPastTheLimit")
  void givenAnEventPastTheLimit_whenRead_thenTooLarge(String stream) {
    // Arrange: every line since the last event counts, a comment's too
    ServerSentEvents events = events(stream, 25);

    // Act + Assert
    assertThatThrownBy(() -> events.next(() -> {})).isInstanceOf(TooLarge.class);
  }

  @Test
  void givenEventsEachWithinTheLimitThatTogetherPassIt_whenRead_thenEachCountedAlone()
      throws IOException {
    // Arrange: lines of exactly the limit, 12 bytes each, the line ends not counted
    String stream =
        ": 1234567890\n\n" + ": 1234567890\n\n" + "data: 123456\n\n" + "data: 654321\n\n";
    ServerSentEvents events = events(stream, 12);

    // Act
    List<String> read = readAll(events, () -> {});

    // Assert
    assertThat(read).containsExactly("123456", "654321");
  }

  private static ServerSentEvents events(String stream, long limit) {
    return new ServerSentEvents(new ByteArrayInputStream(stream.getBytes(UTF_8)), limit);
  }

  private static List<String> readAll(ServerSentEvents events, Runnable sign) throws IOException {
    List<String> read = new ArrayList<>();
    for (String data = events.next(sign); data != null; data = events.next(sign)) {
      read.add(data);
    }
    return read;
  }

  /** A stream that gives one byte per read, as a slow server's packets may. */
  private static InputStream trickle(String stream) {
    byte[] bytes = stream.getBytes(UTF_8);
    return new InputStream() {
      private int next;

      @Override
      public int read() {
        return next < bytes.length ? bytes[next++] & 0xff : -1;
      }

      @Override
      public int read(byte[] into, int offset, int length) {
        if (next >= bytes.length) {
          return -1;
        }
        if (length == 0) {
          return 0;
        }
        into[offset] = bytes[next++];
        return 1;
      }
    };
  }
}
