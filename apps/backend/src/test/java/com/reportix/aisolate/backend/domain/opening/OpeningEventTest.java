package com.reportix.aisolate.backend.domain.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.opening.OpeningEvent.Kind;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * The body of an event of the record: what the chain hashes and the stdout line prints, so one
 * event has one text, and the columns are what it gives.
 */
class OpeningEventTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Nanoseconds the table cannot keep. */
  private static final Instant AT = Instant.parse("2026-10-16T09:11:57.123456789Z");

  @Test
  void givenAnEvent_whenMade_thenItsBodyIsCanonical() {
    // Arrange: the fields in no order, an empty one, and one that holds an object so that the
    // order is seen below the top as well
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("reason", "Suspected fraud.");
    fields.put("airlock", null);
    fields.put("space", "acme");
    fields.put("key_id", "pk_00000000000000a1");
    Map<String, Object> inner = new LinkedHashMap<>();
    inner.put("z", 1);
    inner.put("a", null);
    fields.put("nested", inner);

    // Act
    OpeningEvent event = OpeningEvent.of(AT, 42, Kind.REQUESTED, "auditor@example.com", fields);

    // Assert
    assertThat(event.body())
        .isEqualTo(
            """
            {"actor":"auditor@example.com","airlock":null,"at":"2026-10-16T09:11:57.123456Z",\
            "event":"requested","key_id":"pk_00000000000000a1","nested":{"a":null,"z":1},\
            "opening":42,"reason":"Suspected fraud.","space":"acme"}\
            """);
    assertThat(event.at()).isEqualTo(Instant.parse("2026-10-16T09:11:57.123456Z"));
  }

  static Stream<Arguments> events() {
    // The person's events and the job's, which names no one
    return Stream.of(Kind.values())
        .map(kind ->
            arguments(
                kind, kind == Kind.LAPSED || kind == Kind.EXPIRED ? null : "approver@example.com"));
  }

  @ParameterizedTest
  @MethodSource("events")
  void givenAStoredBody_whenRead_thenTheColumnsItGives(Kind kind, String actor) {
    // Arrange
    Map<String, Object> fields = new HashMap<>();
    fields.put("note", null);
    OpeningEvent event = OpeningEvent.of(AT, 42, kind, actor, fields);

    // Act
    OpeningEvent read = OpeningEvent.fromBody(event.body());

    // Assert
    assertThat(read).isEqualTo(event);
  }

  @Test
  void givenTextWithEveryKindOfCharacter_whenMade_thenItReadsBack() {
    // Arrange: a SIEM splits on the newline; the rest are what an escape gets wrong
    String reason = "a|b\nc\u001Fd é 日本 😀 \"\\";

    // Act
    OpeningEvent event =
        OpeningEvent.of(AT, 42, Kind.REQUESTED, "auditor@example.com", Map.of("reason", reason));

    // Assert: one line, which reads back as written
    assertThat(event.body()).doesNotContain("\n", "\u001F").contains("é 日本 😀");
    assertThat(JSON.readTree(event.body()).path("reason").asString()).isEqualTo(reason);
    assertThat(OpeningEvent.fromBody(event.body())).isEqualTo(event);
  }

  // The columns come from the arguments alone: a field of the same name would make the body say
  // another event than the row's columns, which verify would call altered.
  @ParameterizedTest
  @ValueSource(strings = {"at", "event", "opening", "actor"})
  void givenAFieldNamedAsAColumn_whenMade_thenRefused(String name) {
    // Arrange
    Map<String, Object> fields = Map.of(name, "x");

    // Act
    Throwable thrown =
        catchThrowable(() -> OpeningEvent.of(AT, 42, Kind.READ, "auditor@example.com", fields));

    // Assert
    assertThat(thrown).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(name);
  }

  // verify reads every stored body: one that is no event is a row altered, not a failed walk.
  @ParameterizedTest
  @ValueSource(
      strings = {
        "not json",
        "[]",
        "null",
        "{\"at\":\"2026-10-16T09:11:57.123456Z\",\"event\":\"read\",\"actor\":null}",
        "{\"at\":\"yesterday\",\"event\":\"read\",\"opening\":42,\"actor\":null}",
        "{\"at\":\"2026-10-16T09:11:57.123456Z\",\"event\":\"peeked\",\"opening\":42}",
        "{\"at\":\"2026-10-16T09:11:57.123456Z\",\"event\":\"read\",\"opening\":4.2}"
      })
  void givenABodyThatIsNoEvent_whenRead_thenRefused(String body) {
    // Act
    Throwable thrown = catchThrowable(() -> OpeningEvent.fromBody(body));

    // Assert
    assertThat(thrown).isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @CsvSource({
    "REQUESTED, requested",
    "APPROVED, approved",
    "DENIED, denied",
    "WITHDRAWN, withdrawn",
    "LAPSED, lapsed",
    "CLOSED, closed",
    "EXPIRED, expired",
    "KEY_UNWRAPPED, key_unwrapped",
    "READ, read",
    "UNREADABLE, unreadable"
  })
  void givenAKind_whenStored_thenTheColumnsWord(Kind kind, String word) {
    // Act
    String stored = kind.stored();

    // Assert
    assertThat(stored).isEqualTo(word);
  }
}
