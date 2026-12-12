package com.reportix.aisolate.backend.domain.lending;

import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.lending.LendingEvent.Borrower;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Connector;
import com.reportix.aisolate.backend.domain.lending.LendingEvent.Model;
import com.reportix.aisolate.backend.domain.lending.LendingEvents.Event;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The rows the reconciliation appends, made by their factories: each holds only its event's fields,
 * so none can break V11's or V14's CHECKs, holds them as the factory was given them, and carries
 * nothing the table assigns (its id and instant) or that is no column ({@code unseen}).
 */
class LendingEventTest {

  private static final String ACTOR = "jasmine@example.com";
  private static final String SPACE = "lend-hr";
  private static final String AIRLOCK = "hr-records";
  private static final Borrower BORROWER = new Borrower("lend-plan", "wc-planning");
  private static final List<String> TOOLS = List.of("read_records");

  /** What a tools_changed row lends now, apart from {@link #TOOLS}, which it lent before. */
  private static final List<String> BOTH = List.of("read_records", "export_payslips");

  private static final List<Model> MODELS =
      List.of(new Model("granite", "ollama", "granite4.1:8b"));

  private static final List<Connector> CONNECTORS =
      List.of(new Connector("lend-records", "archive"));

  /** The events whose row says what is lent. */
  private static final Set<Event> LENDING =
      Set.of(Event.LENT, Event.TOOLS_CHANGED, Event.WITHDRAWN);

  // Each factory with its arguments, and the row those arguments make: a factory's two versions,
  // or its two lists of tools, differ, so a factory that swapped them would fail.
  static Stream<Arguments> factories() {
    return Stream.of(
        arguments(
            Event.LENT,
            (Supplier<LendingEvent>)
                () -> LendingEvent.lent(ACTOR, SPACE, AIRLOCK, "v1", BORROWER, TOOLS),
            rowWith(Event.LENT, "v1", BORROWER, TOOLS, null, null, null, null, null, null)),
        arguments(
            Event.TOOLS_CHANGED,
            (Supplier<LendingEvent>)
                () -> LendingEvent.toolsChanged(ACTOR, SPACE, AIRLOCK, "v1", BORROWER, BOTH, TOOLS),
            rowWith(
                Event.TOOLS_CHANGED, "v1", BORROWER, BOTH, TOOLS, null, null, null, null, null)),
        arguments(
            Event.VERSION_MOVED,
            (Supplier<LendingEvent>)
                () -> LendingEvent.versionMoved(ACTOR, SPACE, AIRLOCK, "v2", "v1"),
            rowWith(Event.VERSION_MOVED, "v2", null, null, null, "v1", null, null, null, null)),
        arguments(
            Event.WITHDRAWN,
            (Supplier<LendingEvent>)
                () ->
                    LendingEvent.withdrawn(
                        ACTOR, SPACE, AIRLOCK, "v1", BORROWER, TOOLS, LendingRecord.REMOVED),
            rowWith(
                Event.WITHDRAWN,
                "v1",
                BORROWER,
                TOOLS,
                null,
                null,
                null,
                null,
                null,
                LendingRecord.REMOVED)),
        arguments(
            Event.BORROWER_VERSION,
            (Supplier<LendingEvent>)
                () ->
                    LendingEvent.borrowerVersion(
                        ACTOR, SPACE, AIRLOCK, "v1", BORROWER, "v3", MODELS, CONNECTORS),
            rowWith(
                Event.BORROWER_VERSION,
                "v1",
                BORROWER,
                null,
                null,
                null,
                "v3",
                MODELS,
                CONNECTORS,
                null)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("factories")
  void givenEachFactory_whenMade_thenOnlyTheFieldsItsEventHoldsAsPassed(
      Event event, Supplier<LendingEvent> factory, LendingEvent passed) {
    // Arrange: the factory of that event, over the same lending airlock

    // Act
    LendingEvent row = factory.get();

    // Assert: every field as passed; then V11's three CHECKs, then the rest of what only one event
    // holds, V14's connectors among it
    SoftAssertions softly = new SoftAssertions();
    softly.assertThat(row).as("every field as passed").isEqualTo(passed);
    softly.assertThat(row.event()).isEqualTo(event);
    softly.assertThat(row.actor()).isEqualTo(ACTOR);
    softly.assertThat(row.space()).isEqualTo(SPACE);
    softly.assertThat(row.airlock()).isEqualTo(AIRLOCK);
    softly.assertThat(row.version()).isNotNull();
    softly
        .assertThat(row.borrower() == null)
        .as("borrower null")
        .isEqualTo(event == Event.VERSION_MOVED);
    softly.assertThat(row.why() != null).as("why set").isEqualTo(event == Event.WITHDRAWN);
    softly
        .assertThat(row.borrowingVersion() != null)
        .as("borrowingVersion set")
        .isEqualTo(event == Event.BORROWER_VERSION);
    softly
        .assertThat(row.versionBefore() != null)
        .as("versionBefore set")
        .isEqualTo(event == Event.VERSION_MOVED);
    softly
        .assertThat(row.toolsBefore() != null)
        .as("toolsBefore set")
        .isEqualTo(event == Event.TOOLS_CHANGED);
    softly
        .assertThat(row.models() != null)
        .as("models set")
        .isEqualTo(event == Event.BORROWER_VERSION);
    softly
        .assertThat(row.connectors() != null)
        .as("connectors set")
        .isEqualTo(event == Event.BORROWER_VERSION);
    softly.assertThat(row.tools() != null).as("tools set").isEqualTo(LENDING.contains(event));
    softly.assertThat(row.id()).as("id").isZero();
    softly.assertThat(row.at()).as("at").isNull();
    softly.assertThat(row.unseen()).as("unseen").isNull();
    softly.assertAll();
  }

  /** The row of the lending airlock by {@link #ACTOR} with those fields, none of the table's. */
  private static LendingEvent rowWith(
      Event event,
      String version,
      Borrower borrower,
      List<String> tools,
      List<String> toolsBefore,
      String versionBefore,
      String borrowingVersion,
      List<Model> models,
      List<Connector> connectors,
      String why) {
    return new LendingEvent(
        0,
        null,
        ACTOR,
        event,
        SPACE,
        AIRLOCK,
        version,
        borrower,
        tools,
        toolsBefore,
        versionBefore,
        borrowingVersion,
        models,
        connectors,
        why,
        null);
  }
}
