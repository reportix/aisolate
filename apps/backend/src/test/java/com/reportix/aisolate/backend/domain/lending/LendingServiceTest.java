package com.reportix.aisolate.backend.domain.lending;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository.Row;
import com.reportix.aisolate.backend.domain.airlock.LendingFormDTO;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.deploy.JarInspector;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.Affected;
import com.reportix.aisolate.backend.domain.lending.LendingDTO.Move;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Borrower;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Model;
import com.reportix.aisolate.backend.domain.lending.LendingEvents.Event;
import com.reportix.aisolate.backend.domain.lending.LendingState.Lent;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import com.reportix.aisolate.config.Borrowed;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * What each reader the route admits ({@link Access#LENDING_READER}) is told of a lending's record:
 * decided here from the caller's roles, the route having admitted them already. And the versions a
 * lending could move to, a connector among them.
 */
class LendingServiceTest {

  private static final String SPACE = "loan-hr";
  private static final String AIRLOCK = "hr-assistant";
  private static final Instant AT = Instant.parse("2026-12-07T09:30:00Z");

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The borrowing airlock of the moves' lending, and what it is lent. */
  private static final Borrower WORKFORCE_COST = new Borrower("loan-plan", "workforce-cost");

  private static final List<String> READ = List.of("read_records");

  private final AirlockRepository airlocks = mock(AirlockRepository.class);
  private final AirlockVersionRepository versions = mock(AirlockVersionRepository.class);
  private final LendingState lending = mock(LendingState.class);
  private final LendingEvents events = mock(LendingEvents.class);
  private final Access access = mock(Access.class);
  private final LendingService service =
      new LendingService(
          airlocks,
          versions,
          mock(SpaceRepository.class),
          mock(GlobalRepository.class),
          lending,
          events,
          mock(AuditRepository.class),
          access,
          TransactionOperations.withoutTransaction(),
          JsonMapper.builder().build(),
          Clock.systemUTC());

  // Whoever is neither the admin nor the auditor is a developer of the space, since the route
  // admitted them: the borrowing space's person is hidden from them by role, e-mail or none. With
  // no e-mail, nothing is kept for them, so they are told nothing of what they have seen.
  @Test
  void
      givenADeveloperWhoseTokenCarriesNoEmail_whenReadingTheRecord_thenNoActorOnBorrowerVersionAndNoMark() {
    // Arrange: the record holds a borrowing version saved by a person of loan-plan, and the
    // lending as jasmine of loan-hr saved it
    when(access.admin()).thenReturn(false);
    when(access.auditor()).thenReturn(false);
    when(access.readsAsDeveloper(SPACE)).thenReturn(false);
    when(access.callerEmail()).thenReturn(null);
    Borrower borrower = new Borrower("loan-plan", "workforce-cost");
    LendingEvent borrowerVersion =
        new LendingEvent(
            2,
            AT,
            "eric@example.com",
            Event.BORROWER_VERSION,
            SPACE,
            AIRLOCK,
            "v1",
            borrower,
            null,
            null,
            null,
            "v1",
            List.of(new Model("granite", "ollama", "granite4.1:8b")),
            List.of(),
            null,
            null);
    LendingEvent lent =
        new LendingEvent(
            1,
            AT,
            "jasmine@example.com",
            Event.LENT,
            SPACE,
            AIRLOCK,
            "v1",
            borrower,
            List.of("read_records"),
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    when(events.list(SPACE, AIRLOCK, null)).thenReturn(List.of(borrowerVersion, lent));

    // Act
    List<LendingEvent> read = service.events(SPACE, AIRLOCK, null);

    // Assert: the borrower_version row's actor is null, and nothing is marked: no row is told
    // unseen, and none is marked seen. The lending team's own person on the lent row is named, as
    // the stored row has it
    assertThat(read)
        .extracting(LendingEvent::event, LendingEvent::actor, LendingEvent::unseen)
        .containsExactly(
            tuple(Event.BORROWER_VERSION, null, null),
            tuple(Event.LENT, "jasmine@example.com", null));
    verify(events, never()).markSeen(any(), any(), any(), anyLong());
  }

  static Stream<Arguments>
      givenAConnectorBesideTheLendingVersion_whenTheLendingIsRead_thenAMoveNoSchemaCompared() {
    Affected lentToCost = new Affected("read_records", List.of(WORKFORCE_COST));
    Move lacks = new Move("c2", List.of(lentToCost), List.of());
    return Stream.of(
        // v2's code asks read_records for less than v1's: compared, since both have code. c1 has
        // no code to compare.
        arguments(
            named("a chat version lending", "v1"),
            Borrowed.AIRLOCK,
            List.of(
                new Move("v2", List.of(), List.of(lentToCost)),
                new Move("c1", List.of(), List.of()),
                lacks)),
        // The connector lending has no code: no schema of v1's or v2's is compared with it
        arguments(
            named("a connector lending", "c1"),
            Borrowed.CONNECTOR,
            List.of(
                new Move("v1", List.of(), List.of()),
                new Move("v2", List.of(), List.of()),
                lacks)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource
  void givenAConnectorBesideTheLendingVersion_whenTheLendingIsRead_thenAMoveNoSchemaCompared(
      String named, String kind, List<Move> moves) {
    // Arrange: the block names v1 or c1 and lends read_records to workforce-cost. v1 and v2 are
    // chat versions with code, whose read_records ask for a department and for nothing; c1 is a
    // connector whose tool server calls a tool read_records too, and c2 one offering search_minutes
    when(airlocks.require(SPACE, AIRLOCK))
        .thenReturn(
            airlock(
                SPACE,
                AIRLOCK,
                new LendingFormDTO(
                    named,
                    List.of(
                        new LendingFormDTO.Borrower(
                            WORKFORCE_COST.space(), WORKFORCE_COST.airlock(), READ)))));
    when(airlocks.find(WORKFORCE_COST.airlock()))
        .thenReturn(Optional.of(airlock(WORKFORCE_COST.space(), WORKFORCE_COST.airlock(), null)));
    // The lending version's kind, so that the Lent is one LendingState would give: the moves never
    // read it, and no version of workforce-cost borrows here to be told of a connector
    when(lending.lent())
        .thenReturn(
            List.of(
                new Lent(
                    SPACE,
                    AIRLOCK,
                    named,
                    WORKFORCE_COST.space(),
                    WORKFORCE_COST.airlock(),
                    READ,
                    kind)));
    Map<String, Object> department =
        Map.of(
            "type",
            "object",
            "properties",
            Map.of("department", Map.of("type", "string")),
            "required",
            List.of("department"));
    when(versions.list(AIRLOCK))
        .thenReturn(
            List.of(
                chat("v1", department),
                chat("v2", Map.of("type", "object")),
                connector("c1", "read_records"),
                connector("c2", "search_minutes")));

    // Act
    LendingDTO read = service.lending(SPACE, AIRLOCK);

    // Assert: every version but the one named, a connector included, which lacks what it does
    // not list and is never told another schema
    assertThat(read.moves()).isEqualTo(moves);
  }

  /** An airlock of that space as a developer's save leaves it, with its block or none. */
  private static Airlock airlock(String space, String id, LendingFormDTO block) {
    OffsetDateTime at = AT.atOffset(ZoneOffset.UTC);
    return new Airlock(
        id,
        space,
        1,
        0,
        "jasmine",
        "Jasmine",
        at,
        at,
        new AirlockFormDTO(
            id, null, null, null, List.of("*"), null, null, null, null, null, block, null));
  }

  /** A developer's chat version of the lending airlock, its code's read_records of that schema. */
  private static Row chat(String version, Map<String, Object> schema) {
    JarInspector.Contents code =
        new JarInspector.Contents(
            "sha256:" + version,
            1,
            List.of(new JarInspector.Tool("read_records", "", "hr-tools", "acme_hr", schema)),
            List.of(),
            List.of(),
            "java");
    return row(version, "{\"llm\":\"granite\",\"tools\":[\"read_records\"]}", code);
  }

  /** A connector of the lending airlock offering that tool of the tool server archive. */
  private static Row connector(String version, String tool) {
    return row(
        version,
        "{\"connector\":{\"tool_server\":\"archive\"},\"tools\":[\"" + tool + "\"]}",
        null);
  }

  private static Row row(String version, String definition, JarInspector.Contents code) {
    OffsetDateTime at = AT.atOffset(ZoneOffset.UTC);
    return new Row(
        AIRLOCK,
        SPACE,
        version,
        "",
        1,
        "jasmine",
        "Jasmine",
        at,
        at,
        JSON.readTree(definition),
        code,
        false,
        null);
  }
}
