package com.reportix.aisolate.airlock.domain.chat.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.reportix.aisolate.airlock.support.AuditBackendStub;
import com.reportix.aisolate.airlock.support.AuditCapture;
import com.reportix.aisolate.airlock.support.SealOpener;
import com.reportix.aisolate.config.AuditText;
import com.reportix.aisolate.config.Borrowed;
import com.reportix.aisolate.sdk.Verdict;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class AuditLogTest {

  @RegisterExtension final AuditCapture audit = new AuditCapture();

  @Test
  void givenEvent_whenRecorded_thenOneJsonLineWithSnakeCaseFields() {
    // Arrange: the mapper as it is, with no naming strategy of its own
    AuditEvent event =
        new AuditEvent(
            Instant.parse("2026-10-16T20:15:30.123Z"),
            AuditEvent.Event.EXCHANGE,
            "4bf92f3577b34da6a3ce929d0e0e4736",
            "hr-acme",
            "acme-hr",
            "v1",
            "7b2280eab4b5",
            "eric@example.com",
            "acme-chat",
            null,
            null,
            null,
            "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10",
            null,
            "What is my salary?",
            "Your salary is 78,000 EUR.",
            AuditEvent.Outcome.ANSWERED,
            null,
            List.of(
                new AuditEvent.Tool(
                    "read_records",
                    null,
                    Map.of("limit", 10),
                    "hr-documents",
                    1,
                    null,
                    "7b2280eab4b5",
                    RULES,
                    FINGERPRINT,
                    "abc123def456",
                    "9f86d0",
                    null)),
            null,
            List.of("ev-1"),
            List.of(new AuditEvent.Verifier("FigureVerifier", Verdict.Status.PASS)),
            new AuditEvent.Figures(1, 0, 0, 0),
            Map.of("segments", List.of(Map.of("text", "Your salary is 78,000 EUR."))),
            new AuditEvent.Model("ollama", "qwen3", 2, 200, 40),
            1840);

    // Act
    new AuditLog(JsonMapper.builder().build(), new SimpleMeterRegistry()).record(event, null);

    // Assert: one message, one object, every field named in snake case, in a fixed order; no
    // ingest, so the text is in clear and the line says so
    assertThat(audit.lines()).hasSize(1);
    assertThat(audit.lines().getFirst()).doesNotContain("\n");
    JsonNode line = audit.events().getFirst();
    assertThat(new ArrayList<>(line.propertyNames()))
        .containsExactly(
            "ts",
            "event",
            "trace_id",
            "space",
            "airlock",
            "version",
            "revision",
            "user",
            "client",
            "conversation",
            "text",
            "question",
            "answer",
            "outcome",
            "reason",
            "tools",
            "evidence",
            "verifiers",
            "figures",
            "grounding",
            "model",
            "duration_ms");
    assertThat(line.path("ts").asString()).isEqualTo("2026-10-16T20:15:30.123Z");
    assertThat(line.path("event").asString()).isEqualTo("exchange");
    assertThat(line.path("trace_id").asString()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    assertThat(line.path("conversation").asString())
        .isEqualTo("9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10");
    assertThat(line.path("outcome").asString()).isEqualTo("answered");
    assertThat(line.path("reason").isNull()).isTrue();
    JsonNode tool = line.path("tools").get(0);
    assertThat(new ArrayList<>(tool.propertyNames()))
        .containsExactly(
            "name",
            "args",
            "data_source",
            "rows",
            "rule_version",
            "rules",
            "obligations_hash",
            "sql_hash",
            "rows_hash",
            "error");
    assertThat(tool.path("error").isNull()).isTrue();
    assertThat(tool.path("args").path("limit").asInt()).isEqualTo(10);
    assertThat(tool.path("rows_hash").asString()).isEqualTo("9f86d0");
    assertThat(new ArrayList<>(line.path("figures").propertyNames()))
        .containsExactly("sourced", "computed", "unsourced", "mismatch");
    assertThat(tool.path("data_source").asString()).isEqualTo("hr-documents");
    assertThat(line.path("verifiers").get(0).path("verdict").asString()).isEqualTo("PASS");
    assertThat(new ArrayList<>(line.path("model").propertyNames()))
        .containsExactly("provider", "name", "calls", "input_tokens", "output_tokens");
    assertThat(line.path("duration_ms").asLong()).isEqualTo(1840);
  }

  @Test
  void givenRefusal_whenRecorded_thenNullsAndEmptyListsStayOnTheLine() {
    // Arrange: nothing ran, so there is no answer, no trace and no model to name
    AuditEvent refusal =
        AuditEvent.refusal(
            Instant.parse("2026-10-16T20:15:30.123Z"),
            null,
            "hr-acme",
            "acme-hr",
            "v1",
            "7b2280eab4b5",
            "ivy@example.com",
            "acme-chat",
            null,
            "hi",
            "user",
            3);

    // Act
    new AuditLog(JsonMapper.builder().build(), new SimpleMeterRegistry()).record(refusal, null);

    // Assert: a reader finds every field on every line
    JsonNode line = audit.events().getFirst();
    assertThat(line.propertyNames()).hasSize(22);
    assertThat(line.path("conversation").isNull()).isTrue();
    assertThat(line.path("figures").isNull()).isTrue();
    assertThat(line.path("event").asString()).isEqualTo("refusal");
    assertThat(line.path("outcome").asString()).isEqualTo("refused");
    assertThat(line.path("reason").asString()).isEqualTo("user");
    assertThat(line.path("answer").isNull()).isTrue();
    assertThat(line.path("model").isNull()).isTrue();
    assertThat(line.path("tools")).isEmpty();
    assertThat(line.path("evidence")).isEmpty();
    assertThat(line.path("verifiers")).isEmpty();
  }

  @Test
  void givenToolCallLine_whenRecorded_thenOneLineWithItsKeysInWireOrder() {
    // Arrange: a call the door relayed; no conversation, no question, no answer
    ToolCallLine call = toolCall();

    // Act
    new AuditLog(JSON, meters).record(call, null);

    // Assert: the event after ts, text after client, and the entry an exchange's, rules and
    // fingerprint included
    assertThat(audit.lines()).hasSize(1);
    JsonNode line = audit.events().getFirst();
    assertThat(new ArrayList<>(line.propertyNames()))
        .containsExactly(
            "ts",
            "event",
            "trace_id",
            "space",
            "airlock",
            "version",
            "revision",
            "user",
            "client",
            "text",
            "outcome",
            "tools",
            "duration_ms");
    assertThat(line.path("event").asString()).isEqualTo("tool_call");
    assertThat(line.path("text").asString()).isEqualTo("clear");
    assertThat(line.path("outcome").asString()).isEqualTo("answered");
    assertThat(line.path("tools")).hasSize(1);
    JsonNode tool = line.path("tools").get(0);
    assertThat(new ArrayList<>(tool.propertyNames()))
        .containsExactly(
            "name",
            "args",
            "data_source",
            "rows",
            "rule_version",
            "rules",
            "obligations_hash",
            "sql_hash",
            "rows_hash",
            "error");
    assertThat(tool.path("args").path("entity").asString()).isEqualTo(ARGUMENT);
    assertThat(tool.path("rules").get(0).asString()).isEqualTo("own-record");
    assertThat(tool.path("obligations_hash").asString()).isEqualTo(FINGERPRINT);
  }

  @Test
  void givenToolCallLine_whenRecorded_thenCountedOnceAsADoorCallAndAsNothingElse() {
    // Arrange
    AuditLog log = new AuditLog(JSON, meters);

    // Act
    log.record(toolCall(), null);

    // Assert: by the version's tool and the outcome; it is no exchange, so no exchange meter moves
    assertThat(
            meters
                .get(AuditLog.DOOR_CALLS)
                .tags(
                    "airlock",
                    "hr",
                    "version",
                    "v1",
                    "tool",
                    "read_my_records",
                    "outcome",
                    "answered")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(meters.find(AuditLog.DOOR_CALLS).counters()).hasSize(1);
    assertThat(meters.find("aisolate.exchanges").counters()).isEmpty();
    assertThat(meters.find("aisolate.tool.calls").counters()).isEmpty();
    assertThat(meters.find("aisolate.exchange.duration").timers()).isEmpty();
  }

  @Test
  void
      givenASealingLog_whenAToolCallLineIsRecordedWithoutAKey_thenNothingIsWrittenAndTheDropIsCounted()
          throws Exception {
    // Arrange: admission could not have the key and the pod does not fail closed
    AuditLog log = sealing(false);

    // Act
    log.record(toolCall(), null);

    // Assert: never the clear line instead; the call still counts
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
    assertThat(meters.counter(AuditLog.DROPPED).count()).isEqualTo(1);
    assertThat(meters.find(AuditLog.DOOR_CALLS).counter().count()).isEqualTo(1);
  }

  @Test
  void givenASealingLog_whenAToolCallLineIsRecordedWithAKey_thenItsArgumentsAreSealedAlone()
      throws Exception {
    // Arrange
    AuditLog log = sealing(true);

    // Act
    log.record(toolCall(), KEY);

    // Assert: the same line on stdout and in the buffer; the arguments its one part, which opens
    assertThat(audit.lines()).hasSize(1);
    String stdout = audit.lines().getFirst();
    assertThat(buffered()).containsExactly(stdout);
    assertThat(stdout).doesNotContain(ARGUMENT);
    JsonNode line = JSON.readTree(stdout);
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(line.path("tools").get(0).has("args")).isFalse();
    Map<String, String> opened = SealOpener.open(line, AuditBackendStub.privateKey());
    assertThat(opened).containsOnlyKeys("tools[0].args");
    assertThat(JSON.readTree(opened.get("tools[0].args")).path("entity").asString())
        .isEqualTo(ARGUMENT);
  }

  @Test
  void givenADoorRefusal_whenRecorded_thenCountedAsARefusalByItsReason() {
    // Arrange: a call past the person's limit, refused at the door
    AuditEvent refusal = doorRefusal();

    // Act
    new AuditLog(JSON, meters).record(refusal, null);

    // Assert: as any refusal, and as no door call: nothing was relayed
    assertThat(
            meters
                .get("aisolate.refusals")
                .tags("airlock", "hr", "version", "v1", "reason", "limit")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(
            meters
                .get("aisolate.exchanges")
                .tags("airlock", "hr", "version", "v1", "outcome", "refused")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(meters.find(AuditLog.DOOR_CALLS).counters()).isEmpty();
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("question").isNull()).isTrue();
    assertThat(line.path("conversation").isNull()).isTrue();
    assertThat(line.path("tools").get(0).path("name").asString()).isEqualTo("read_records");
  }

  @Test
  void givenALentCall_whenRecorded_thenCountedByBorrowerAndNotAtTheDoor() {
    // Arrange
    AuditLog log = new AuditLog(JSON, meters);

    // Act
    log.record(lentCall(), null);

    // Assert: once, by the borrowing airlock and the lent tool, each label from a closed set; no
    // door call and no exchange of the lending airlock
    Counter lent =
        meters
            .get(AuditLog.LENDING_CALLS)
            .tags(
                "airlock",
                "hr-contracts",
                "version",
                "v2",
                "borrower",
                "workforce-cost",
                "tool",
                "read_headcount",
                "outcome",
                "answered")
            .counter();
    assertThat(lent.count()).isEqualTo(1);
    assertThat(lent.getId().getTags())
        .extracting(Tag::getKey)
        .containsExactlyInAnyOrder("airlock", "version", "borrower", "tool", "outcome");
    assertThat(meters.find(AuditLog.LENDING_CALLS).counters()).hasSize(1);
    assertThat(meters.find(AuditLog.DOOR_CALLS).counters()).isEmpty();
    assertThat(meters.find(AuditLog.LENDING_REFUSALS).counters()).isEmpty();
    assertThat(meters.find("aisolate.exchanges").counters()).isEmpty();
  }

  @Test
  void givenARefusedLentCall_whenRecorded_thenCountedAsARefusalAndByBorrower() {
    // Arrange: a person the lending airlock does not admit, through a borrowing airlock
    AuditLog log = new AuditLog(JSON, meters);

    // Act
    log.record(lendingRefusal(), null);

    // Assert: as every refusal, and once more by the borrowing airlock; the tool a refused call
    // named is the caller's text, so it labels nothing
    assertThat(
            meters
                .get("aisolate.refusals")
                .tags("airlock", "hr-contracts", "version", "v2", "reason", "role")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(
            meters
                .get("aisolate.exchanges")
                .tags("airlock", "hr-contracts", "version", "v2", "outcome", "refused")
                .counter()
                .count())
        .isEqualTo(1);
    Counter lent =
        meters
            .get(AuditLog.LENDING_REFUSALS)
            .tags(
                "airlock",
                "hr-contracts",
                "version",
                "v2",
                "borrower",
                "workforce-cost",
                "reason",
                "role")
            .counter();
    assertThat(lent.count()).isEqualTo(1);
    assertThat(lent.getId().getTags())
        .extracting(Tag::getKey)
        .containsExactlyInAnyOrder("airlock", "version", "borrower", "reason");
    assertThat(meters.find(AuditLog.LENDING_REFUSALS).counters()).hasSize(1);
    assertThat(meters.find(AuditLog.LENDING_CALLS).counters()).isEmpty();
    assertThat(meters.find(AuditLog.DOOR_CALLS).counters()).isEmpty();
  }

  static Stream<Arguments> borrowedCallOutcomes() {
    return Stream.of(
        arguments(named("answered", null), "answered"),
        // A call that failed was made all the same: it counts by its lender, its error word its
        // outcome
        arguments(named("no longer lent", "not_lent"), "not_lent"),
        arguments(named("its lender unreachable", "lender_unreachable"), "lender_unreachable"),
        arguments(named("past the lender's limit", "limit"), "limit"),
        arguments(named("failed", "failed"), "failed"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("borrowedCallOutcomes")
  void givenAnExchangeWithABorrowedCall_whenRecorded_thenItCountsByItsLender(
      String error, String outcome) {
    // Arrange
    AuditEvent event = borrowingExchange(List.of(borrowed(error)), null);

    // Act
    new AuditLog(JSON, meters).record(event, null);

    // Assert: once by the lending airlock and the tool's documents' name, each label of a closed
    // set, and once more as any call is
    Counter borrowed =
        meters
            .get(AuditLog.BORROWING_CALLS)
            .tags(
                "airlock",
                "workforce-cost",
                "version",
                "v1",
                "lender",
                "hr-contracts",
                "tool",
                "hr-contracts/read_headcount",
                "outcome",
                outcome)
            .counter();
    assertThat(borrowed.count()).isEqualTo(1);
    assertThat(borrowed.getId().getTags())
        .extracting(Tag::getKey)
        .containsExactlyInAnyOrder("airlock", "version", "lender", "tool", "outcome");
    assertThat(meters.find(AuditLog.BORROWING_CALLS).counters()).hasSize(1);
    assertThat(
            meters
                .get("aisolate.tool.calls")
                .tags(
                    "airlock",
                    "workforce-cost",
                    "version",
                    "v1",
                    "tool",
                    "hr-contracts/read_headcount")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(meters.find(AuditLog.BORROWING_UNAVAILABLE).counters()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"not_lent", "lender_unreachable", "failed"})
  void givenAnUnavailableTool_whenRecorded_thenItCountsByItsReason(String reason) {
    // Arrange: a borrowed tool the exchange did not offer, and no call
    AuditEvent event =
        borrowingExchange(List.of(), List.of(new Unavailable("budget/read_budget", reason)));

    // Act
    new AuditLog(JSON, meters).record(event, null);

    // Assert: by the airlock its name says lends it, never as a call: it was none
    Counter unavailable =
        meters
            .get(AuditLog.BORROWING_UNAVAILABLE)
            .tags(
                "airlock",
                "workforce-cost",
                "version",
                "v1",
                "lender",
                "budget",
                "tool",
                "budget/read_budget",
                "reason",
                reason)
            .counter();
    assertThat(unavailable.count()).isEqualTo(1);
    assertThat(unavailable.getId().getTags())
        .extracting(Tag::getKey)
        .containsExactlyInAnyOrder("airlock", "version", "lender", "tool", "reason");
    assertThat(meters.find(AuditLog.BORROWING_UNAVAILABLE).counters()).hasSize(1);
    assertThat(meters.find("aisolate.tool.calls").counters()).isEmpty();
    assertThat(meters.find(AuditLog.BORROWING_CALLS).counters()).isEmpty();
  }

  @Test
  void givenAnOwnCall_whenRecorded_thenNoBorrowingCounterMoves() {
    // Arrange
    AuditEvent event = exchange();

    // Act
    new AuditLog(JSON, meters).record(event, null);

    // Assert
    assertThat(
            meters
                .get("aisolate.tool.calls")
                .tags("airlock", "hr", "version", "v1", "tool", "read_records")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(meters.find(AuditLog.BORROWING_CALLS).counters()).isEmpty();
    assertThat(meters.find(AuditLog.BORROWING_UNAVAILABLE).counters()).isEmpty();
  }

  static Stream<Arguments> nothingUnavailable() {
    return Stream.of(arguments(named("null", null)), arguments(named("an empty list", List.of())));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("nothingUnavailable")
  void givenNothingUnavailable_whenRecorded_thenTheLineHasNoUnavailable(List<Unavailable> nothing) {
    // Arrange
    AuditEvent event = borrowingExchange(List.of(borrowed(null)), nothing);

    // Act
    new AuditLog(JSON, meters).record(event, null);

    // Assert: not even [] or null, so an exchange that borrowed everything keeps an exchange's
    // bytes
    assertThat(event.unavailable()).isNull();
    assertThat(audit.events().getFirst().has("unavailable")).isFalse();
  }

  static Stream<Arguments> unavailableToolsTheSchemaHasNoPlaceFor() {
    return Stream.of(
        arguments(named("an own tool", "read_budget"), "not_lent", "read_budget"),
        arguments(
            named("a name with a second slash", "budget/read/budget"),
            "not_lent",
            "budget/read/budget"),
        arguments(named("no name", null), "not_lent", "null"),
        // A call's words: a tool reported unavailable was never called
        arguments(named("the limit", "budget/read_budget"), "limit", "limit"),
        arguments(
            named("a data source's word", "budget/read_budget"), "unreachable", "unreachable"),
        arguments(named("no reason", "budget/read_budget"), null, "null"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("unavailableToolsTheSchemaHasNoPlaceFor")
  void givenAnUnavailableToolTheSchemaHasNoPlaceFor_whenMade_thenRefusedNamingWhy(
      String name, String error, String named) {
    // Act
    Throwable thrown = catchThrowable(() -> new Unavailable(name, error));

    // Assert: no line the schema refuses, and no label of an open set
    assertThat(thrown).isInstanceOf(IllegalArgumentException.class).hasMessageEndingWith(named);
  }

  @ParameterizedTest
  @CsvSource(
      // The message holds an apostrophe, the default quote
      quoteCharacter = '"',
      nullValues = "null",
      value = {
        "null,a,v1,airlock,java.lang.NullPointerException,space",
        "s,null,v1,airlock,java.lang.NullPointerException,airlock",
        "s,a,null,airlock,java.lang.NullPointerException,version",
        "s,a,v1,null,java.lang.NullPointerException,kind",
        "s,a,v1,gateway,java.lang.IllegalArgumentException,a lender's kind is airlock or connector",
        "s,a,v1,Connector,java.lang.IllegalArgumentException,a lender's kind is airlock or"
            + " connector"
      })
  void givenALenderWithoutOneOfItsFourOrAnotherKind_whenMade_thenRefusedSayingWhy(
      String space,
      String airlock,
      String version,
      String kind,
      Class<? extends RuntimeException> refusal,
      String message) {
    // Act
    Throwable thrown = catchThrowable(() -> new Lender(space, airlock, version, kind));

    // Assert: never a null on a stored line, nor a null tag value of the borrowing counters, and
    // never a kind the schema does not hold; each refused by its own check, which the message names
    assertThat(thrown).isInstanceOf(refusal).hasMessage(message);
  }

  static Stream<Arguments> lentRefusalsTheSchemaHasNoLineFor() {
    return Stream.of(
        // It would pass for the door's refusal
        arguments(
            named("no borrower", null),
            "read_headcount",
            "role",
            NullPointerException.class,
            "borrower"),
        arguments(named("no tool", BORROWER), null, "role", NullPointerException.class, "tool"),
        // The entry refuses no client, neither caller list being consulted: the reason is the
        // person's, the tool's or the limit's
        arguments(
            named("the reason client", BORROWER),
            "read_headcount",
            "client",
            IllegalArgumentException.class,
            "client"),
        arguments(
            named("no reason", BORROWER),
            "read_headcount",
            null,
            IllegalArgumentException.class,
            "null"),
        // An exchange's failure, and a reason of no set at all: neither may become a label
        arguments(
            named("an exchange's reason", BORROWER),
            "read_headcount",
            "internal",
            IllegalArgumentException.class,
            "internal"),
        arguments(
            named("a reason in another case", BORROWER),
            "read_headcount",
            "Role",
            IllegalArgumentException.class,
            "Role"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("lentRefusalsTheSchemaHasNoLineFor")
  void givenALentCallsRefusalTheSchemaHasNoLineFor_whenBuilt_thenRefusedNamingWhy(
      Borrower borrower,
      String tool,
      String reason,
      Class<? extends RuntimeException> refusal,
      String named) {
    // Act
    Throwable thrown = catchThrowable(() -> lendingRefusal(borrower, tool, reason));

    // Assert: nothing to write, so no line the schema refuses and no label of an open set
    assertThat(thrown).isInstanceOf(refusal).hasMessageEndingWith(named);
  }

  @ParameterizedTest
  @ValueSource(strings = {"role", "tester", "tool", "limit"})
  void givenAReasonALentCallIsRefusedFor_whenBuilt_thenTheRefusalHasIt(String reason) {
    // Act
    AuditEvent refusal = lendingRefusal(BORROWER, "read_headcount", reason);

    // Assert
    assertThat(refusal.reason()).isEqualTo(reason);
    assertThat(refusal.borrower()).isEqualTo(BORROWER);
    assertThat(refusal.tools()).extracting(AuditEvent.Tool::name).containsExactly("read_headcount");
  }

  static Stream<Arguments> borrowersWithoutAName() {
    return Stream.of(
        arguments(named("no space", null), "workforce-cost", "v1", "space"),
        arguments(named("no airlock", "planning"), null, "v1", "airlock"),
        arguments(named("no version", "planning"), "workforce-cost", null, "version"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("borrowersWithoutAName")
  void givenABorrowerWithoutOneOfItsNames_whenMade_thenRefusedNamingWhich(
      String space, String airlock, String version, String missing) {
    // Act
    Throwable thrown = catchThrowable(() -> new Borrower(space, airlock, version));

    // Assert: never a null on a stored line, nor a null tag value of the lending counters
    assertThat(thrown).isInstanceOf(NullPointerException.class).hasMessage(missing);
  }

  @ParameterizedTest
  @ValueSource(strings = {"tool-call.json", "tool-call-error.json", "refusal-door.json"})
  void givenADoorsLineWithoutABorrower_whenWritten_thenItsBytesAreAsBeforeTheField(String example)
      throws Exception {
    // Arrange: the example's event as the door builds it, which names no borrower
    String expected = Files.readString(conformance(example), StandardCharsets.UTF_8).strip();
    Consumer<AuditLog> door = asTheDoorBuildsIt(expected);
    AuditLog log = new AuditLog(JSON, meters);

    // Act
    door.accept(log);

    // Assert: the very bytes it had before the field, not even a null in its place
    assertThat(audit.lines()).containsExactly(expected);
    assertThat(audit.events().getFirst().has("borrower")).isFalse();
  }

  @Test
  void
      givenASealingPodWithoutTheKey_whenALentCallIsRecorded_thenNothingIsWrittenAndTheDropIsCounted()
          throws Exception {
    // Arrange: the person's key could not be had and the pod does not fail closed
    AuditLog log = sealing(false);

    // Act
    log.record(lentCall(), null);

    // Assert: never the clear line instead, its readable borrower included; the call still counts
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
    assertThat(meters.counter(AuditLog.DROPPED).count()).isEqualTo(1);
    assertThat(meters.find(AuditLog.LENDING_CALLS).counter().count()).isEqualTo(1);
  }

  private static final String QUESTION = "What does the walrus clause say?";
  private static final String ANSWER = "The walrus clause gives three months.";
  private static final String ARGUMENT = "walrus-clause";
  private static final String QUOTE = "Either party may end the walrus agreement with notice.";

  /** What the tool server says it applied: the rule that matched, and its restrictions' hash. */
  private static final List<String> RULES = List.of("own-record");

  private static final String FINGERPRINT =
      "faadcc93a2bd8092ca115b85c4bb74f868ea4f0bdfad2505431d364c6199d856";

  /** As the pod's own mapper builds the line: nothing configured. */
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The stub's key, which the backend would answer for the asker. */
  private static final SealingKey KEY =
      SealingKey.of(AuditBackendStub.KEY_ID, AuditBackendStub.publicKey());

  @TempDir Path dir;

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final ListAppender<ILoggingEvent> podLog = new ListAppender<>();
  private final Logger podLogger = (Logger) LoggerFactory.getLogger(AuditLog.class);
  private AuditBackendStub backend;

  @BeforeEach
  void listenToThePodLog() {
    podLog.start();
    podLogger.addAppender(podLog);
  }

  @AfterEach
  void stop() {
    podLogger.detachAppender(podLog);
    if (backend != null) backend.close();
  }

  @Test
  void givenASealingLog_whenRecordedWithAKey_thenStdoutAndTheBufferHoldTheSealedLineAlone()
      throws Exception {
    // Arrange
    AuditLog log = sealing(true);

    // Act
    log.record(exchange(), KEY);

    // Assert: one line, the same on stdout and in the buffer, and no text of it in clear
    assertThat(audit.lines()).hasSize(1);
    String stdout = audit.lines().getFirst();
    assertThat(buffered()).containsExactly(stdout);
    assertThat(stdout).doesNotContain(QUESTION, ANSWER, ARGUMENT, QUOTE);
    JsonNode line = JSON.readTree(stdout);
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    Map<String, String> opened = SealOpener.open(line, AuditBackendStub.privateKey());
    assertThat(JSON.readTree(opened.get("question")).asString()).isEqualTo(QUESTION);
    assertThat(JSON.readTree(opened.get("answer")).asString()).isEqualTo(ANSWER);
    assertThat(opened.get("grounding")).contains(QUOTE);
    assertThat(JSON.readTree(opened.get("tools[0].args")).path("entity").asString())
        .isEqualTo(ARGUMENT);
  }

  @Test
  void givenASealingLog_whenRecordedWithoutAKey_thenNothingIsWrittenAndTheDropIsCounted()
      throws Exception {
    // Arrange: admission could not have the key and the pod does not fail closed
    AuditLog log = sealing(false);

    // Act
    log.record(exchange(), null);

    // Assert: never the clear line instead; the exchange still counts
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
    assertThat(meters.counter("aisolate.audit.dropped").count()).isEqualTo(1);
    assertThat(exchangesCounted()).isEqualTo(1);
  }

  static Stream<Arguments> sealsThatFail() {
    return Stream.of(
        arguments(
            named("a key seal refuses", (Supplier<SealingKey>) AuditLogTest::refusedKey), "acme"),
        arguments(named("a line without a space", (Supplier<SealingKey>) () -> KEY), null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("sealsThatFail")
  void givenASealThatFails_whenRecorded_thenNothingIsWrittenAndTheDropIsCounted(
      Supplier<SealingKey> key, String space) throws Exception {
    // Arrange
    AuditLog log = sealing(true);
    AuditEvent event = exchange(space);

    // Act: it must not throw, the exchange is over
    log.record(event, key.get());

    // Assert: dropped and counted, never the clear line; the pod's log names the failure's type
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
    assertThat(meters.counter("aisolate.audit.dropped").count()).isEqualTo(1);
    assertThat(exchangesCounted()).isEqualTo(1);
    assertThat(podLog.list)
        .extracting(ILoggingEvent::getFormattedMessage)
        .anySatisfy(message -> assertThat(message).contains("IllegalStateException"))
        .allSatisfy(message -> assertThat(message).doesNotContain(QUESTION, ANSWER, ARGUMENT));
    assertThat(podLog.list).allSatisfy(logged -> assertThat(logged.getThrowableProxy()).isNull());
  }

  @Test
  void givenNoIngest_whenRecorded_thenTheClearLineSaysSo() {
    // Arrange: a headless pod has no backend, so no key
    AuditLog log = new AuditLog(JSON, meters);

    // Act
    log.record(exchange(), null);
    log.record(exchange(), KEY);

    // Assert: text after the conversation that follows client, the text in place, and the key
    // changed nothing
    assertThat(audit.lines()).hasSize(2);
    assertThat(audit.lines().get(1)).isEqualTo(audit.lines().getFirst());
    JsonNode line = audit.events().getFirst();
    List<String> keys = new ArrayList<>(line.propertyNames());
    assertThat(keys.subList(keys.indexOf("client") + 1, keys.indexOf("client") + 3))
        .containsExactly("conversation", "text");
    assertThat(line.path("text").asString()).isEqualTo("clear");
    assertThat(line.path("question").asString()).isEqualTo(QUESTION);
    assertThat(line.has("sealed")).isFalse();
  }

  @Test
  void givenAChatEndpointLine_whenWritten_thenItHoldsNeitherFormatNorCallerSystemText()
      throws Exception {
    // Arrange: exchange.json's event, which names no format, as an exchange of the chat endpoint
    String example = Files.readString(conformance("exchange.json"), StandardCharsets.UTF_8).strip();
    ObjectNode written = (ObjectNode) JSON.readTree(example);
    written.remove("text");
    AuditEvent event = JSON.treeToValue(written, AuditEvent.class);

    // Act
    new AuditLog(JSON, meters).record(event, null);

    // Assert: the very bytes it had before OpenAI's format, not even a null in their place
    assertThat(audit.lines()).containsExactly(example);
    JsonNode line = audit.events().getFirst();
    assertThat(line.has("format")).isFalse();
    assertThat(line.has("caller_system_text")).isFalse();
  }

  @Test
  void givenAnOpenAiLine_whenSealed_thenFormatAndCallerSystemTextAreReadableAfterClient()
      throws Exception {
    // Arrange: a request in OpenAI's format whose caller sent system text
    AuditLog log = sealing(true);

    // Act
    log.record(exchange("acme", RequestFormat.openAi(true)), KEY);

    // Assert: readable beside who asked, and text still right after conversation
    JsonNode line = audit.events().getFirst();
    List<String> keys = new ArrayList<>(line.propertyNames());
    assertThat(keys.subList(keys.indexOf("user"), keys.indexOf("user") + 6))
        .containsExactly("user", "client", "format", "caller_system_text", "conversation", "text");
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    assertThat(line.path("format").asString()).isEqualTo("openai");
    assertThat(line.path("caller_system_text").asString()).isEqualTo("ignored");
    // The parts open under the additional authenticated data the scheme has always named, which
    // holds neither field
    Map<String, String> opened = SealOpener.open(line, AuditBackendStub.privateKey());
    assertThat(JSON.readTree(opened.get("question")).asString()).isEqualTo(QUESTION);
    assertThat(JSON.readTree(opened.get("answer")).asString()).isEqualTo(ANSWER);
    assertThat(opened).containsKeys("grounding", "tools[0].args");
  }

  static Stream<Arguments> appliedRestrictions() {
    return Stream.of(
        arguments(named("a rule matched", RULES), FINGERPRINT),
        // [] and "" say nothing was applied: written as they are, never dropped or made null
        arguments(named("nothing matched", List.of()), ""),
        // A tool server of an older image sends no fingerprint: the line does not invent one
        arguments(named("no fingerprint sent", RULES), null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("appliedRestrictions")
  void givenAToolCallWithRulesAndAFingerprint_whenRecorded_thenBothAreOnTheEntryInWireOrder(
      List<String> rules, String fingerprint) {
    // Arrange
    AuditEvent event =
        exchange("acme", List.of(ran(Map.of("entity", ARGUMENT), rules, fingerprint)));

    // Act
    new AuditLog(JSON, meters).record(event, null);

    // Assert: every key always there, null included, so a reader finds both on every entry
    JsonNode tool = audit.events().getFirst().path("tools").get(0);
    assertThat(new ArrayList<>(tool.propertyNames()))
        .containsExactly(
            "name",
            "args",
            "data_source",
            "rows",
            "rule_version",
            "rules",
            "obligations_hash",
            "sql_hash",
            "rows_hash",
            "error");
    assertThat(tool.path("rules").valueStream().map(JsonNode::asString))
        .containsExactlyElementsOf(rules);
    assertThat(tool.path("rules").isArray()).isTrue();
    assertThat(tool.get("obligations_hash").isNull()).isEqualTo(fingerprint == null);
    assertThat(fingerprint == null ? null : tool.get("obligations_hash").asString())
        .isEqualTo(fingerprint);
  }

  @Test
  void givenASealingLog_whenAToolCallIsRecorded_thenRulesAndTheFingerprintStayReadable()
      throws Exception {
    // Arrange
    AuditLog log = sealing(true);

    // Act
    log.record(exchange(), KEY);

    // Assert: what was applied is read without an opening; the call's part is its arguments alone
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("text").asString()).isEqualTo("sealed");
    JsonNode tool = line.path("tools").get(0);
    assertThat(tool.has("args")).isFalse();
    assertThat(tool.path("rules").valueStream().map(JsonNode::asString))
        .containsExactlyElementsOf(RULES);
    assertThat(tool.path("obligations_hash").asString()).isEqualTo(FINGERPRINT);
    Map<String, String> opened = SealOpener.open(line, AuditBackendStub.privateKey());
    assertThat(JSON.readTree(opened.get("tools[0].args")))
        .isEqualTo(JSON.valueToTree(Map.of("entity", ARGUMENT)));
  }

  @Test
  void
      givenAFailedCallBetweenTwoThatRan_whenRecorded_thenItsRulesAndFingerprintAreNullAndTheOthersKeepTheirs()
          throws Exception {
    // Arrange: the second call's data source refused the login, so nothing was applied to it
    AuditLog log = sealing(true);
    AuditEvent event =
        exchange(
            "acme",
            List.of(
                ran(Map.of("entity", ARGUMENT), RULES, FINGERPRINT),
                new AuditEvent.Tool(
                    "read_records",
                    null,
                    null,
                    "hr",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    "login_refused"),
                ran(Map.of(), List.of(), "")));

    // Act
    log.record(event, KEY);

    // Assert: each entry keeps its own, the failed one's present and null
    JsonNode line = audit.events().getFirst();
    JsonNode tools = line.path("tools");
    assertThat(tools).hasSize(3);
    assertThat(tools.get(0).path("rules").valueStream().map(JsonNode::asString))
        .containsExactlyElementsOf(RULES);
    assertThat(tools.get(0).path("obligations_hash").asString()).isEqualTo(FINGERPRINT);
    assertThat(tools.get(1).has("rules")).isTrue();
    assertThat(tools.get(1).get("rules").isNull()).isTrue();
    assertThat(tools.get(1).has("obligations_hash")).isTrue();
    assertThat(tools.get(1).get("obligations_hash").isNull()).isTrue();
    assertThat(tools.get(2).path("rules").isArray()).isTrue();
    assertThat(tools.get(2).path("rules")).isEmpty();
    assertThat(tools.get(2).path("obligations_hash").asString()).isEmpty();
    JsonNode parts = line.path("sealed").path("parts").path("tools");
    assertThat(parts).hasSize(3);
    assertThat(parts.get(0).isObject()).isTrue();
    assertThat(parts.get(1).isNull()).isTrue();
    assertThat(parts.get(2).isObject()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenASealingLog_whenTheKeyCannotBeHad_thenUnavailableOrNoKeyByTheRule(boolean failClosed)
      throws Exception {
    // Arrange
    backend = AuditBackendStub.start().answerKeys(503, "");
    AuditLog log = sealing(failClosed);

    // Act
    Throwable thrown = catchThrowable(() -> log.sealingKey("acme", "hr", "v1", "8f2c-eric"));
    SealingKey key = failClosed ? null : log.sealingKey("acme", "hr", "v1", "8f2c-eric");

    // Assert: failing closed, the request is refused; otherwise it runs and its line is dropped
    if (failClosed) {
      assertThat(thrown).isInstanceOf(AuditKeyUnavailableException.class);
    } else {
      assertThat(thrown).isNull();
      assertThat(key).isNull();
    }
    assertThat(podLog.list)
        .extracting(ILoggingEvent::getFormattedMessage)
        .isNotEmpty()
        .allSatisfy(message -> assertThat(message).doesNotContain("8f2c-eric"));
  }

  @Test
  void givenNoIngest_whenTheKeyIsAsked_thenNoneAndTheBackendIsNotAsked() {
    // Arrange: asking the keys of a pod without an ingest is a mistake of the code, not a refusal
    AuditLog log = new AuditLog(JSON, meters);
    assertThat(catchThrowable(() -> AuditKeys.OFF.keyOf("acme", "hr", "v1", "8f2c-eric")))
        .isInstanceOf(IllegalStateException.class);

    // Act
    SealingKey key = log.sealingKey("acme", "hr", "v1", "8f2c-eric");

    // Assert
    assertThat(key).isNull();
  }

  @Test
  void givenAnIngestAndClearText_whenRecorded_thenTheClearLineGoesEverywhereAndNoKeyIsAsked()
      throws Exception {
    // Arrange: a development install's pod. Its keys are none: asking them would throw, so a key
    // asked is a failure here, not a quiet null
    AuditLog log =
        new AuditLog(JSON, meters, sink(true), true, AuditKeys.OFF, true, AuditText.CLEAR);

    // Act
    SealingKey key = log.sealingKey("acme", "hr", "v1", "8f2c-eric");
    log.record(exchange(), key);

    // Assert: the one clear line, the same on stdout and in the buffer the backend is sent from
    assertThat(log.seals()).isFalse();
    assertThat(key).isNull();
    assertThat(audit.lines()).hasSize(1);
    assertThat(buffered()).containsExactly(audit.lines().getFirst());
    JsonNode line = audit.events().getFirst();
    assertThat(line.path("text").asString()).isEqualTo("clear");
    assertThat(line.has("sealed")).isFalse();
    assertThat(line.path("question").asString()).isEqualTo(QUESTION);
    assertThat(line.path("tools").get(0).path("args").path("entity").asString())
        .isEqualTo(ARGUMENT);
    assertThat(meters.counter(AuditLog.DROPPED).count()).isZero();
  }

  @Test
  void
      givenAnIngestAndClearText_whenTheDoorsLinesAreRecorded_thenBothClearEverywhereAndNoKeyIsAsked()
          throws Exception {
    // Arrange: a development install's pod, whose door relayed one call and refused another. Its
    // keys are none: asking them would throw, so a key asked is a failure here, not a quiet null
    AuditLog log =
        new AuditLog(JSON, meters, sink(true), true, AuditKeys.OFF, true, AuditText.CLEAR);

    // Act
    SealingKey key = log.sealingKey("acme", "hr", "v1", "8f2c-eric");
    log.record(toolCall(), key);
    log.record(doorRefusal(), key);

    // Assert: the door's lines take the one writer's decision, so each is clear where an
    // exchange's is, the same on stdout and in the buffer the backend is sent from, none dropped
    assertThat(key).isNull();
    assertThat(audit.lines()).hasSize(2);
    assertThat(buffered()).containsExactlyElementsOf(audit.lines());
    assertThat(audit.events())
        .extracting(line -> line.path("event").asString())
        .containsExactly("tool_call", "refusal");
    for (JsonNode line : audit.events()) {
      assertThat(line.path("text").asString()).isEqualTo("clear");
      assertThat(line.has("sealed")).isFalse();
      assertThat(line.path("tools").get(0).path("args").path("entity").asString())
          .isEqualTo(ARGUMENT);
    }
    assertThat(meters.counter(AuditLog.DROPPED).count()).isZero();
  }

  static Stream<Arguments> keysThatDoNotMatchTheMode() {
    return Stream.of(
        arguments(named("an ingest, sealed, no keys", true), AuditText.SEALED, false),
        arguments(named("an ingest, clear, keys", true), AuditText.CLEAR, true),
        arguments(named("no ingest, sealed, keys", false), AuditText.SEALED, true),
        arguments(named("no ingest, clear, keys", false), AuditText.CLEAR, true));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("keysThatDoNotMatchTheMode")
  void givenKeysThatDoNotMatchTheMode_whenTheLogIsMade_thenRefused(
      boolean ingest, AuditText text, boolean withKeys) throws Exception {
    // Arrange: keys go exactly with a pod that seals, an ingest and sealed text, so that a pod
    // never asks for a key it will not seal with, nor goes without one it must seal with
    AuditSink sink = ingest ? sink(true) : AuditSink.OFF;
    AuditKeys keys = withKeys ? keys() : AuditKeys.OFF;

    // Act
    Throwable thrown =
        catchThrowable(() -> new AuditLog(JSON, meters, sink, true, keys, true, text));

    // Assert
    assertThat(thrown).isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenAPod_whenAskedWhetherItSeals_thenWhetherItHasAnIngest(boolean ingest) throws Exception {
    // Arrange
    AuditLog log = ingest ? sealing(true) : new AuditLog(JSON, meters);

    // Act
    boolean seals = log.seals();

    // Assert
    assertThat(seals).isEqualTo(ingest);
  }

  @Test
  void givenASealingLog_whenARequestLineIsRecorded_thenTrueWithTheLineInTheBuffer()
      throws Exception {
    // Arrange
    AuditLog log = sealing(true);

    // Act
    boolean kept = log.record(GatewayLineTest.request(), KEY);

    // Assert: the gateway calls its model on this answer alone
    assertThat(kept).isTrue();
    assertThat(buffered()).hasSize(1);
    assertThat(meters.counter(AuditLog.DROPPED).count()).isZero();
  }

  @Test
  void givenADevelopmentInstall_whenAGatewaysTwoLinesAreRecordedWithoutAKey_thenBothInClear()
      throws Exception {
    // Arrange: a development install's pod, an ingest and clear text, whose admission asked for no
    // key
    AuditLog log =
        new AuditLog(JSON, meters, sink(true), true, AuditKeys.OFF, true, AuditText.CLEAR);

    // Act
    boolean kept = log.record(GatewayLineTest.request(), null);
    log.record(GatewayLineTest.answer(), null);

    // Assert: the gateway calls its model on the request line kept; both lines, each the same on
    // stdout and in the buffer the backend is sent from, carry their text in clear
    assertThat(kept).isTrue();
    assertThat(audit.lines()).hasSize(2);
    assertThat(buffered()).containsExactlyInAnyOrderElementsOf(audit.lines());
    JsonNode request = audit.events().get(0);
    JsonNode answer = audit.events().get(1);
    assertThat(request.path("text").asString()).isEqualTo("clear");
    assertThat(answer.path("text").asString()).isEqualTo("clear");
    assertThat(request.has("sealed")).isFalse();
    assertThat(answer.has("sealed")).isFalse();
    assertThat(request.path("request")).isEqualTo(GatewayLineTest.request().request());
    assertThat(answer.path("answer")).isEqualTo(GatewayLineTest.assistantMessage());
    assertThat(meters.counter(AuditLog.DROPPED).count()).isZero();
    assertThat(gatewayRequestsCounted()).isEqualTo(1);
  }

  @ParameterizedTest
  @EnumSource(AuditText.class)
  void givenAPodWithoutAnIngest_whenAskedWhetherItHasOne_thenNoWhateverItsText(AuditText text) {
    // Arrange: a headless pod, which a gateway answers nobody from, told either text
    AuditLog log = new AuditLog(JSON, meters, AuditSink.OFF, true, AuditKeys.OFF, true, text);

    // Act
    boolean hasIngest = log.hasIngest();

    // Assert
    assertThat(hasIngest).isFalse();
  }

  @ParameterizedTest
  @EnumSource(AuditText.class)
  void givenAPodWithAnIngest_whenAskedWhetherItHasOne_thenYesWhateverItsText(AuditText text)
      throws Exception {
    // Arrange
    AuditKeys keys = text == AuditText.SEALED ? keys() : AuditKeys.OFF;
    AuditLog log = new AuditLog(JSON, meters, sink(true), true, keys, true, text);

    // Act
    boolean hasIngest = log.hasIngest();

    // Assert
    assertThat(hasIngest).isTrue();
  }

  static Stream<Arguments> gatewayLinesNotWritten() {
    return Stream.of(
        arguments(
            named("a sealing pod without the person's key", true),
            (Supplier<SealingKey>) () -> null),
        arguments(
            named("a sealing pod whose key seal refuses", true),
            (Supplier<SealingKey>) AuditLogTest::refusedKey),
        arguments(named("a pod without an ingest", false), (Supplier<SealingKey>) () -> KEY));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("gatewayLinesNotWritten")
  void givenAGatewayLineThatCannotBeSealed_whenRecorded_thenFalseNeverInClearAndTheDropCounted(
      boolean seals, Supplier<SealingKey> key) throws Exception {
    // Arrange
    AuditLog log = seals ? sealing(true) : new AuditLog(JSON, meters);

    // Act: neither throws
    boolean kept = log.record(GatewayLineTest.request(), key.get());
    log.record(GatewayLineTest.answer(), key.get());

    // Assert: nothing written anywhere, the clear line least of all; both drops counted, and the
    // answer line still counts its request
    assertThat(kept).isFalse();
    assertThat(audit.lines()).isEmpty();
    assertThat(buffered()).isEmpty();
    assertThat(meters.counter(AuditLog.DROPPED).count()).isEqualTo(2);
    assertThat(gatewayRequestsCounted()).isEqualTo(1);
    assertThat(podLog.list)
        .extracting(ILoggingEvent::getFormattedMessage)
        .hasSize(2)
        .allSatisfy(message ->
            assertThat(message)
                .doesNotContain(
                    GatewayLineTest.PROMPT,
                    GatewayLineTest.CALLERS_TOOL,
                    GatewayLineTest.ANSWER,
                    GatewayLineTest.ARGUMENT,
                    "elena@example.com"));
    assertThat(podLog.list).allSatisfy(logged -> assertThat(logged.getThrowableProxy()).isNull());
  }

  @Test
  void givenAFullBufferThatDoesNotFailClosed_whenARequestLineIsRecorded_thenFalseYetOnStdout()
      throws Exception {
    // Arrange: a buffer of no room, which takes nothing more when the pod does not fail closed
    AuditLog log = sealingInto(dir.resolve("buffer"), 0, false);

    // Act
    boolean kept = log.record(GatewayLineTest.request(), KEY);

    // Assert: not kept and counted; the call goes ahead, so the SIEM still has its copy
    assertThat(kept).isFalse();
    assertThat(buffered()).isEmpty();
    assertThat(meters.counter(AuditLog.DROPPED).count()).isEqualTo(1);
    assertThat(audit.events()).hasSize(1);
    assertThat(audit.events().getFirst().path("event").asString()).isEqualTo("gateway_request");
  }

  @Test
  void givenABufferThatCannotWriteFailingClosed_whenARequestLineIsRecorded_thenFalseAndNoCopy()
      throws Exception {
    // Arrange: the buffer's directory is gone, so the disk refuses the line
    AuditLog log = sealingInto(dir.resolve("gone"), 1024 * 1024, true);

    // Act
    boolean kept = log.record(GatewayLineTest.request(), KEY);

    // Assert: the request is refused and reaches no model, so no request line may say it did
    assertThat(kept).isFalse();
    assertThat(meters.counter(AuditLog.DROPPED).count()).isEqualTo(1);
    assertThat(audit.lines()).isEmpty();
  }

  @Test
  void givenABufferThatCannotWriteFailingClosed_whenAnAnswerLineIsRecorded_thenNotKeptYetOnStdout()
      throws Exception {
    // Arrange: the buffer's directory is gone, so the disk refuses the line
    AuditLog log = sealingInto(dir.resolve("gone"), 1024 * 1024, true);

    // Act
    log.record(GatewayLineTest.answer(), KEY);

    // Assert: its request did reach the model, so the stdout copy, the only one left, is written
    assertThat(meters.counter(AuditLog.DROPPED).count()).isEqualTo(1);
    assertThat(audit.events()).hasSize(1);
    JsonNode printed = audit.events().getFirst();
    assertThat(printed.path("event").asString()).isEqualTo("gateway_answer");
    assertThat(printed.path("sealed").path("parts").path("answer").has("sha256")).isTrue();
    assertThat(gatewayRequestsCounted()).isEqualTo(1);
  }

  @ParameterizedTest
  @EnumSource(GatewayLine.Outcome.class)
  void givenAnAnswerLine_whenRecorded_thenItsRequestCountsByAirlockVersionModelAndOutcome(
      GatewayLine.Outcome outcome) throws Exception {
    // Arrange
    AuditLog log = sealing(true);
    GatewayLine.Answer answer =
        GatewayLineTest.answer(
            GatewayLineTest.ASKED.plusSeconds(2),
            outcome,
            outcome == GatewayLine.Outcome.ABORTED ? null : 200,
            null,
            new GatewayLine.AnsweredModel("qwen", "qwen3.6:27b-q4_K_M", "ollama", null, null));

    // Act
    log.record(GatewayLineTest.request(), KEY);
    log.record(answer, KEY);

    // Assert: once, from the answer line, by the gateway's model id; no exchange of an airlock
    assertThat(
            meters
                .get("aisolate.gateway.requests")
                .tags(
                    "airlock",
                    "models",
                    "version",
                    "v1",
                    "model",
                    "qwen",
                    "outcome",
                    outcome.name().toLowerCase(Locale.ROOT))
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(gatewayRequestsCounted()).isEqualTo(1);
    assertThat(exchangesCounted()).isZero();
  }

  /** A pod with an ingest: its sink never sends (nothing started), so the buffer keeps the line. */
  private AuditLog sealing(boolean failClosed) throws IOException {
    return new AuditLog(JSON, meters, sink(failClosed), true, keys(), failClosed, AuditText.SEALED);
  }

  private AuditSink sink(boolean failClosed) throws IOException {
    Files.createDirectories(dir.resolve("buffer"));
    return new AuditSink(
        URI.create("http://127.0.0.1:9/v1/audit/events"),
        token(),
        dir.resolve("buffer"),
        1024 * 1024,
        failClosed,
        Duration.ofSeconds(1),
        Duration.ofSeconds(1),
        meters);
  }

  /** A pod with an ingest whose buffer is that directory, bounded so. */
  private AuditLog sealingInto(Path buffer, long maxBytes, boolean failClosed) throws IOException {
    AuditSink sink =
        new AuditSink(
            URI.create("http://127.0.0.1:9/v1/audit/events"),
            token(),
            buffer,
            maxBytes,
            failClosed,
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            meters);
    return new AuditLog(JSON, meters, sink, true, keys(), failClosed, AuditText.SEALED);
  }

  private AuditKeys keys() throws IOException {
    URI keysUrl =
        backend != null ? backend.keysUrl() : URI.create("http://127.0.0.1:9/v1/audit/keys");
    return new AuditKeys(keysUrl, token(), InstantSource.system());
  }

  private Path token() throws IOException {
    return Files.writeString(dir.resolve("token"), "the-ingest-token\n");
  }

  private static Path conformance(String file) {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return Path.of(cases, "audit", file);
  }

  private List<String> buffered() throws IOException {
    List<String> lines = new ArrayList<>();
    // A pod without an ingest has no buffer
    if (!Files.isDirectory(dir.resolve("buffer"))) return lines;
    try (Stream<Path> files = Files.list(dir.resolve("buffer"))) {
      for (Path file : files.sorted().toList()) lines.add(Files.readString(file));
    }
    return lines;
  }

  private double gatewayRequestsCounted() {
    return meters.find("aisolate.gateway.requests").counters().stream()
        .mapToDouble(Counter::count)
        .sum();
  }

  private double exchangesCounted() {
    return meters.find("aisolate.exchanges").counters().stream().mapToDouble(Counter::count).sum();
  }

  /**
   * Its exponent became 3 after the record took it. The JDK's own provider wraps under 3 and
   * refuses 1, so with 3 this fails in every JVM if seal stops checking the key.
   */
  private static SealingKey refusedKey() {
    return AuditSealTest.refusedBySeal((RSAPublicKey) KEY.publicKey());
  }

  private static AuditEvent exchange() {
    return exchange("acme");
  }

  /** A call relayed from the door that read one row, with one tool argument. */
  private static ToolCallLine toolCall() {
    return new ToolCallLine(
        Instant.parse("2026-12-04T10:12:44.318Z"),
        "4736b1a101e8a3463825f937d0aa8cd1",
        "acme",
        "hr",
        "v1",
        "7b2280eab4b5",
        "eric@example.com",
        "acme-agent",
        null,
        AuditEvent.Outcome.ANSWERED,
        List.of(
            new ToolCallLine.Tool(
                "read_my_records",
                Map.of("entity", ARGUMENT),
                "hr",
                1,
                "v1.7b2280eab4b5",
                List.of("own-record"),
                FINGERPRINT,
                "3f9a1c0d2b7e",
                "5c1e9b0a4d7f2e8c3b6a1d0f9e8c7b6a5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a",
                null)),
        412);
  }

  /** A call past the person's limit, refused at the door, its arguments sent. */
  private static AuditEvent doorRefusal() {
    return AuditEvent.doorRefusal(
        Instant.parse("2026-12-04T10:15:31.507Z"),
        "2a39a441390f5387542bcdc7971dc1e0",
        "acme",
        "hr",
        "v1",
        "7b2280eab4b5",
        "eric@example.com",
        "acme-agent",
        "read_records",
        Map.of("entity", ARGUMENT),
        "limit",
        2);
  }

  /** The airlock {@code workforce-cost} of the space {@code planning}, as its pod stated v1. */
  private static final Borrower BORROWER = new Borrower("planning", "workforce-cost", "v1");

  /**
   * The version v2 of the airlock {@code hr-contracts} of the space {@code hr-acme}, which lends.
   */
  private static final Lender LENDER =
      new Lender("hr-acme", "hr-contracts", "v2", Borrowed.AIRLOCK);

  /** A call lent to another airlock and relayed by the lending entry, which read one row. */
  private static ToolCallLine lentCall() {
    return new ToolCallLine(
        Instant.parse("2026-12-05T09:21:07.642Z"),
        "7d4deef3dc15c5233aabbc34c02b1d31",
        "acme",
        "hr-contracts",
        "v2",
        "25d47e24e424",
        "eric@example.com",
        "workforce-chat",
        BORROWER,
        AuditEvent.Outcome.ANSWERED,
        List.of(
            new ToolCallLine.Tool(
                "read_headcount",
                Map.of("entity", ARGUMENT),
                "hr",
                1,
                "v2.25d47e24e424",
                List.of("department-totals"),
                FINGERPRINT,
                "410046b31209",
                "faa6dcfaaba5f325a7fadfefbd3f7e2b31a324080b633e14195b4b56d06a4924",
                null)),
        388);
  }

  /** The same lent call by a person the lending airlock does not admit, its arguments sent. */
  private static AuditEvent lendingRefusal() {
    return lendingRefusal(BORROWER, "read_headcount", "role");
  }

  /** The same lent call's refusal, from that borrower, of that tool, for that reason. */
  private static AuditEvent lendingRefusal(Borrower borrower, String tool, String reason) {
    return AuditEvent.lendingRefusal(
        Instant.parse("2026-12-05T09:24:51.118Z"),
        "7893fc148c67a1c51ee4abc71fbafe56",
        "acme",
        "hr-contracts",
        "v2",
        "25d47e24e424",
        "jasmine@example.com",
        "workforce-chat",
        borrower,
        tool,
        Map.of("entity", ARGUMENT),
        reason,
        3);
  }

  /**
   * The example's event as the door builds it, to be recorded: its call by the door's line, its
   * refusal by the door's refusal builder.
   */
  private static Consumer<AuditLog> asTheDoorBuildsIt(String example) {
    ObjectNode line = (ObjectNode) JSON.readTree(example);
    line.remove("text");
    if (line.path("event").asString().equals(ToolCallLine.EVENT)) {
      // A method of the record, not one of its fields
      line.remove("event");
      ToolCallLine call = JSON.treeToValue(line, ToolCallLine.class);
      return log -> log.record(call, null);
    }
    JsonNode tool = line.path("tools").path(0);
    AuditEvent refusal =
        AuditEvent.doorRefusal(
            Instant.parse(line.path("ts").asString()),
            line.path("trace_id").asString(),
            line.path("space").asString(),
            line.path("airlock").asString(),
            line.path("version").asString(),
            line.path("revision").asString(),
            line.path("user").asString(),
            line.path("client").asString(),
            tool.path("name").asString(),
            JSON.treeToValue(tool.path("args"), new TypeReference<Map<String, Object>>() {}),
            line.path("reason").asString(),
            line.path("duration_ms").asLong());
    return log -> log.record(refusal, null);
  }

  private static AuditEvent exchange(String space) {
    return exchange(space, RequestFormat.CHAT);
  }

  private static AuditEvent exchange(String space, RequestFormat format) {
    return exchange(space, format, List.of(ran(Map.of("entity", ARGUMENT), RULES, FINGERPRINT)));
  }

  private static AuditEvent exchange(String space, List<AuditEvent.Tool> tools) {
    return exchange(space, RequestFormat.CHAT, tools);
  }

  /** A call that ran and returned evidence. */
  private static AuditEvent.Tool ran(
      Map<String, Object> args, List<String> rules, String fingerprint) {
    return new AuditEvent.Tool(
        "read_records",
        null,
        args,
        "hr",
        1,
        null,
        "v1.7b2280eab4b5",
        rules,
        fingerprint,
        "3f9a1c0d2b7e",
        "5c1e9b0a4d7f2e8c3b6a1d0f9e8c7b6a5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a",
        null);
  }

  private static AuditEvent exchange(
      String space, RequestFormat format, List<AuditEvent.Tool> tools) {
    return exchange(space, "hr", format, tools, null);
  }

  /** An exchange of the airlock {@code workforce-cost}, which borrows. */
  private static AuditEvent borrowingExchange(
      List<AuditEvent.Tool> tools, List<Unavailable> unavailable) {
    return exchange("planning", "workforce-cost", RequestFormat.CHAT, tools, unavailable);
  }

  /**
   * A call the airlock {@code hr-contracts} lends, which read four rows, or failed with that error.
   */
  private static AuditEvent.Tool borrowed(String error) {
    return error == null
        ? new AuditEvent.Tool(
            "hr-contracts/read_headcount",
            LENDER,
            Map.of("entity", ARGUMENT),
            "hr",
            4,
            null,
            "v2.25d47e24e424",
            List.of("department-totals"),
            "094a23cf1ad953edb9e4e66b758a5871a7fa2c11eedba5fbd18a66f4fbc10e38",
            "b6b78ec101a3",
            "7effd156f3720746a60878afaadbf97bdb58f80d0805f3a7948faaa3a3611f19",
            null)
        : new AuditEvent.Tool(
            "hr-contracts/read_headcount",
            LENDER,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            error);
  }

  /** An exchange with each of the four texts: question, answer, a tool argument, a quote. */
  private static AuditEvent exchange(
      String space,
      String airlock,
      RequestFormat format,
      List<AuditEvent.Tool> tools,
      List<Unavailable> unavailable) {
    return new AuditEvent(
        Instant.parse("2026-10-16T20:15:30.123Z"),
        AuditEvent.Event.EXCHANGE,
        "4bf92f3577b34da6a3ce929d0e0e4736",
        space,
        airlock,
        "v1",
        "7b2280eab4b5",
        "eric@example.com",
        "acme-chat",
        null,
        format.format(),
        format.callerSystemText(),
        null,
        null,
        QUESTION,
        ANSWER,
        AuditEvent.Outcome.ANSWERED,
        null,
        tools,
        unavailable,
        List.of("ev-1", "ev-2"),
        List.of(),
        new AuditEvent.Figures(0, 0, 0, 0),
        Map.of(
            "segments",
            List.of(Map.of("text", ANSWER)),
            "figures",
            List.of(),
            "tables",
            List.of(),
            "quotes",
            List.of(Map.of("id", "q1", "status", "quoted", "evidence", "ev-2", "text", QUOTE))),
        new AuditEvent.Model("ollama", "qwen3", 2, 200, 40),
        1840);
  }
}
