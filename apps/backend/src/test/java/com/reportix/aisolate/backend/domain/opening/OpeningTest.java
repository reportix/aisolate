package com.reportix.aisolate.backend.domain.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.opening.Opening.State;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/** Which lines an opening covers, and its state as of an instant. */
class OpeningTest {

  private static final String KEY = "pk_00000000000000a1";
  private static final Instant REQUESTED_AT = Instant.parse("2026-10-20T09:00:00Z");
  private static final Instant EXPIRES_AT = Instant.parse("2026-10-21T17:00:00Z");
  private static final Duration LAPSE = Duration.ofDays(7);

  /** An opening of KEY on 2026-10-16 alone, in this scope, in this state. */
  private static Opening opening(String space, String airlock, State state) {
    boolean open = state == State.APPROVED || state == State.CLOSED || state == State.EXPIRED;
    return new Opening(
        1,
        KEY,
        "elena@example.com",
        "acme-chat",
        LocalDate.parse("2026-10-16"),
        LocalDate.parse("2026-10-16"),
        space,
        airlock,
        "a complaint names this person",
        "auditor-sub",
        "auditor@example.com",
        "auditor",
        state,
        REQUESTED_AT,
        null,
        null,
        null,
        null,
        open ? EXPIRES_AT : null,
        null);
  }

  /** A line's readable part: what covers reads, the rest left out. */
  private static AuditLine.Columns line(String keyId, String ts, String space, String airlock) {
    return new AuditLine.Columns(
        Instant.parse(ts),
        space,
        airlock,
        "v1",
        null,
        "exchange",
        null,
        "elena@example.com",
        "acme-chat",
        "answered",
        null,
        keyId,
        "sealed",
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  // Decision 2: whole UTC days, both included, as the audit list reads its dates.
  @ParameterizedTest(name = "{0}: covered {1}")
  @CsvSource({
    "2026-10-16T00:00:00Z,        true",
    "2026-10-16T23:59:59.999999Z, true",
    "2026-10-15T23:59:59.999999Z, false",
    "2026-10-17T00:00:00Z,        false"
  })
  void givenThePeriodsEdges_whenALineIsJudged_thenFromItsFirstInstantToTheNextDaysFirst(
      String ts, boolean covered) {
    // Arrange
    Opening opening = opening(null, null, State.APPROVED);

    // Act
    boolean judged = opening.covers(line(KEY, ts, "acme", "hr"));

    // Assert
    assertThat(judged).isEqualTo(covered);
  }

  @ParameterizedTest(name = "scope {0}/{1}, line of {2} in {3}/{4}: covered {5}")
  @CsvSource(
      nullValues = "-",
      value = {
        // No scope: any space's lines
        "-,    -,  pk_00000000000000a1, acme,    hr,      true",
        "-,    -,  pk_00000000000000a1, hr-acme, acme-hr, true",
        // A space: that space's lines alone, of any of its airlocks
        "acme, -,  pk_00000000000000a1, acme,    hr,      true",
        "acme, -,  pk_00000000000000a1, acme,    sales,   true",
        "acme, -,  pk_00000000000000a1, hr-acme, acme-hr, false",
        // An airlock: that space's airlock alone, not one of the same id in another space
        "acme, hr, pk_00000000000000a1, acme,    hr,      true",
        "acme, hr, pk_00000000000000a1, acme,    sales,   false",
        "acme, hr, pk_00000000000000a1, other,   hr,      false",
        // Another person's key: never, whatever the scope
        "-,    -,  pk_00000000000000ff, acme,    hr,      false",
        "acme, hr, pk_00000000000000ff, acme,    hr,      false",
        // A line stored before sealing names no key
        "-,    -,  -,                   acme,    hr,      false"
      })
  void givenAScope_whenALineIsJudged_thenItsSpaceAndAirlock(
      String space,
      String airlock,
      String keyId,
      String lineSpace,
      String lineAirlock,
      boolean covered) {
    // Arrange: a line inside the period, so nothing but the scope and the key decide
    Opening opening = opening(space, airlock, State.APPROVED);

    // Act
    boolean judged = opening.covers(line(keyId, "2026-10-16T12:00:00Z", lineSpace, lineAirlock));

    // Assert
    assertThat(judged).isEqualTo(covered);
  }

  static Stream<Arguments> instants() {
    return Stream.of(
        arguments(
            named("requested 6 days 23 hours ago", opening(null, null, State.REQUESTED)),
            REQUESTED_AT.plus(Duration.ofDays(6).plusHours(23)),
            State.REQUESTED),
        arguments(
            named("requested 7 days ago", opening(null, null, State.REQUESTED)),
            REQUESTED_AT.plus(LAPSE),
            State.LAPSED),
        arguments(
            named("approved, one instant before it expires", opening(null, null, State.APPROVED)),
            EXPIRES_AT.minusNanos(1),
            State.APPROVED),
        arguments(
            named("approved, at the instant it expires", opening(null, null, State.APPROVED)),
            EXPIRES_AT,
            State.EXPIRED),
        arguments(
            named("denied, long after", opening(null, null, State.DENIED)),
            REQUESTED_AT.plus(Duration.ofDays(30)),
            State.DENIED),
        arguments(
            named("closed, after it would have expired", opening(null, null, State.CLOSED)),
            EXPIRES_AT.plus(Duration.ofDays(1)),
            State.CLOSED));
  }

  // Decision 8: the answer says the state as of now, whatever the record says yet.
  @ParameterizedTest(name = "{0}")
  @MethodSource("instants")
  void givenTime_whenTheStateIsAsked_thenAsOfNow(Opening opening, Instant now, State expected) {
    // Arrange: the opening and the instant given

    // Act
    State state = opening.stateAt(now, LAPSE);

    // Assert
    assertThat(state).isEqualTo(expected);
  }
}
