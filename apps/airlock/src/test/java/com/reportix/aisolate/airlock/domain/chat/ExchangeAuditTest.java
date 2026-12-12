package com.reportix.aisolate.airlock.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.Lender;
import com.reportix.aisolate.airlock.domain.chat.audit.RequestFormat;
import com.reportix.aisolate.airlock.domain.chat.audit.Unavailable;
import com.reportix.aisolate.config.AirlockDocument;
import com.reportix.aisolate.config.Borrowed;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** What an exchange's events make of its audit line's calls, borrowed and own. */
class ExchangeAuditTest {

  private static final String BORROWED = "hr-contracts/read_headcount";

  /**
   * The version v2 of the airlock {@code hr-contracts} of the space {@code hr-acme}, which lends.
   */
  private static final Lender LENDER =
      new Lender("hr-acme", "hr-contracts", "v2", Borrowed.AIRLOCK);

  static Stream<Arguments> whatCameOfABorrowedCall() {
    return Stream.of(
        arguments(named("its evidence", evidence("call-2", BORROWED, 4)), null, 4),
        // A call that failed was made all the same, to the lender its call named: the entry keeps
        // that one, so an error that names none does not take it away
        arguments(
            named("a failure", new ChatEvent.ToolError("call-2", BORROWED, "failed", null, null)),
            "failed",
            null),
        arguments(
            named(
                "the lender's limit",
                new ChatEvent.ToolError("call-2", BORROWED, "limit", null, null)),
            "limit",
            null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("whatCameOfABorrowedCall")
  void givenABorrowedCall_whenItsLineIsBuilt_thenItsEntryNamesItsLenderWhateverCameOfIt(
      ChatEvent cameOfIt, String error, Integer rows) {
    // Arrange
    ExchangeAudit exchange = exchange();
    exchange.accept(
        new ChatEvent.ToolCall("call-2", BORROWED, Map.of("department", "Engineering"), LENDER));
    exchange.accept(cameOfIt);
    exchange.accept(new ChatEvent.AnswerChunk("Engineering has 42 people."));

    // Act
    AuditEvent line = exchange.toEvent(Instant.now(), 0, null);

    // Assert
    assertThat(line.tools())
        .singleElement()
        .satisfies(tool -> {
          assertThat(tool.name()).isEqualTo(BORROWED);
          assertThat(tool.lender()).isEqualTo(LENDER);
          assertThat(tool.error()).isEqualTo(error);
          assertThat(tool.rows()).isEqualTo(rows);
          // Rows, or nothing: never the passages a connector's call alone counts
          assertThat(tool.passages()).isNull();
        });
    assertThat(line.unavailable()).isNull();
  }

  @Test
  void
      givenAConnectorsCallThatAnsweredPassages_whenTheLineIsBuilt_thenItsEntryCountsPassagesNotRows() {
    // Arrange
    Lender archive = new Lender("records", "archive", "v1", Borrowed.CONNECTOR);
    String hash = RowsHash.ofPassages(List.of("The board met.", "Travel was approved."));
    ExchangeAudit exchange = exchange();
    exchange.accept(
        new ChatEvent.ToolCall(
            "call-1", "archive/search_minutes", Map.of("query", "travel"), archive));
    exchange.accept(
        new ChatEvent.Evidence(
            "ev-1",
            "call-1",
            "archive/search_minutes",
            "search_minutes",
            2,
            List.of(),
            null,
            null,
            null,
            "archive",
            true,
            null,
            hash,
            true));
    exchange.accept(new ChatEvent.AnswerChunk("The minutes say so."));

    // Act
    AuditEvent line = exchange.toEvent(Instant.now(), 0, null);

    // Assert
    assertThat(line.tools())
        .singleElement()
        .satisfies(tool -> {
          assertThat(tool.rows()).isNull();
          assertThat(tool.passages()).isEqualTo(2);
          assertThat(tool.rowsHash()).isEqualTo(hash);
          assertThat(tool.lender()).isEqualTo(archive);
        });
  }

  @Test
  void givenUnavailableTools_whenTheLineIsBuilt_thenEachIsUnavailableInItsOrderAndNoneIsACall() {
    // Arrange: told before the model was asked, which then called an own tool alone
    ExchangeAudit exchange = exchange();
    exchange.accept(new ChatEvent.ToolError(null, "budget/read_budget", "not_lent", null, null));
    exchange.accept(
        new ChatEvent.ToolError(
            null, "hr-contracts/read_headcount", "lender_unreachable", null, null));
    exchange.accept(new ChatEvent.ToolCall("call-1", "read_cost_rates", Map.of(), null));
    exchange.accept(evidence("call-1", "read_cost_rates", 1));
    exchange.accept(new ChatEvent.AnswerChunk("A person costs 120,000 EUR a year."));

    // Act
    AuditEvent line = exchange.toEvent(Instant.now(), 0, null);

    // Assert
    assertThat(line.unavailable())
        .containsExactly(
            new Unavailable("budget/read_budget", "not_lent"),
            new Unavailable("hr-contracts/read_headcount", "lender_unreachable"));
    assertThat(line.tools()).extracting(AuditEvent.Tool::name).containsExactly("read_cost_rates");
  }

  @Test
  void givenAnOwnCall_whenTheLineIsBuilt_thenItNamesNoLenderAndNothingUnavailable() {
    // Arrange
    ExchangeAudit exchange = exchange();
    exchange.accept(new ChatEvent.ToolCall("call-1", "read_cost_rates", Map.of(), null));
    exchange.accept(evidence("call-1", "read_cost_rates", 1));
    exchange.accept(new ChatEvent.AnswerChunk("A person costs 120,000 EUR a year."));

    // Act
    AuditEvent line = exchange.toEvent(Instant.now(), 0, null);

    // Assert: so its line keeps the bytes it had before either field
    assertThat(line.tools()).singleElement().extracting(AuditEvent.Tool::lender).isNull();
    assertThat(line.unavailable()).isNull();
  }

  private static ChatEvent.Evidence evidence(String callId, String tool, int rows) {
    return new ChatEvent.Evidence(
        "ev-" + callId.substring("call-".length()),
        callId,
        tool,
        "hr.headcount",
        rows,
        List.of(),
        "v2.25d47e24e424",
        List.of("department-totals"),
        "b6b78ec101a3",
        "hr",
        false,
        "094a23cf1ad953edb9e4e66b758a5871a7fa2c11eedba5fbd18a66f4fbc10e38",
        "7effd156f3720746a60878afaadbf97bdb58f80d0805f3a7948faaa3a3611f19",
        false);
  }

  private static ExchangeAudit exchange() {
    return new ExchangeAudit(
        new AirlockDefinition(
            "workforce-cost",
            "v1",
            "",
            "58ea46666797",
            "planning",
            "Workforce cost",
            new AirlockDocument.Access(List.of("eric@example.com"), List.of("*")),
            "ollama",
            // Its own tools alone: a borrowed tool is never one of the version's
            List.of("read_cost_rates"),
            List.of(),
            List.of(),
            "prompt",
            new AirlockDefinition.HandlerSelection(null, null, null, null),
            false,
            null,
            null),
        "eric@example.com",
        "workforce-chat",
        RequestFormat.CHAT,
        null,
        "How many people does Engineering have?");
  }
}
