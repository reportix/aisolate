package com.reportix.aisolate.backend.domain.lending;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.AirlockVersionRepository;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.global.GlobalRepository;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Borrower;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Model;
import com.reportix.aisolate.backend.domain.lending.LendingEvents.Event;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * What each reader the route admits ({@link Access#LENDING_READER}) is told of a lending's record:
 * decided here from the caller's roles, the route having admitted them already.
 */
class LendingServiceTest {

  private static final String SPACE = "loan-hr";
  private static final String AIRLOCK = "hr-assistant";
  private static final Instant AT = Instant.parse("2026-12-07T09:30:00Z");

  private final LendingEvents events = mock(LendingEvents.class);
  private final Access access = mock(Access.class);
  private final LendingService service =
      new LendingService(
          mock(AirlockRepository.class),
          mock(AirlockVersionRepository.class),
          mock(SpaceRepository.class),
          mock(GlobalRepository.class),
          mock(LendingState.class),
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
}
