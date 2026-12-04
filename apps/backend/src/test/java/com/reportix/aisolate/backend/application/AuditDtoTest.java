package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.audit.AuditLine;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.domain.opening.Opened;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a read within an opening serves, printed rather than written as JSON: as a log line or a
 * debugger would show it. Each holds the line's text, which no such rendering may carry.
 */
class AuditDtoTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String QUESTION = "What is my gross salary?";
  private static final String ANSWER = "Your gross salary is 78,000 EUR.";
  private static final String GROUNDING = "a sentence of the grounding";
  private static final String ARGUMENT = "hr.compensation";
  private static final String REQUEST = "a message of a gateway's request";

  static Stream<Arguments> rendered() {
    ObjectNode grounding = JSON.createObjectNode().put("text", GROUNDING);
    ObjectNode arguments = JSON.createObjectNode().put("entity", ARGUMENT);
    ObjectNode request = JSON.createObjectNode().put("content", REQUEST);
    ObjectNode clearLine = JSON.createObjectNode().put("question", QUESTION).put("answer", ANSWER);
    Opened opened =
        new Opened(
            "opened",
            QUESTION,
            JSON.getNodeFactory().stringNode(ANSWER),
            grounding,
            request,
            List.of(arguments),
            clearLine);
    AuditRepository.Row row =
        new AuditRepository.Row(
            3,
            Instant.EPOCH,
            new AuditLine.Columns(
                Instant.EPOCH,
                "acme",
                "hr",
                "v1",
                null,
                "exchange",
                null,
                null,
                null,
                "answered",
                null,
                "pk_00000000000000a1",
                "sealed",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null),
            "0".repeat(64),
            "1".repeat(64),
            "{\"text\":\"sealed\"}");
    return Stream.of(
        arguments(named("the opened text", opened), "Opened[status=opened]"),
        arguments(
            named(
                "the list's summary of it", new AuditController.OpenedSummary("opened", QUESTION)),
            "OpenedSummary[status=opened]"),
        arguments(
            named("a listed line", AuditController.SummaryDTO.of(row, opened)),
            "opened=OpenedSummary[status=opened]"),
        arguments(
            named("a line read", AuditController.EventDTO.of(row, opened)),
            "opened=Opened[status=opened]"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rendered")
  void givenOpenedText_whenPrinted_thenItsStatusAndNoText(Object value, String status) {
    // Arrange: each value as a read within an opening holds it, text and all

    // Act
    String printed = value.toString();

    // Assert
    assertThat(printed).contains(status);
    assertThat(printed)
        .doesNotContain(QUESTION)
        .doesNotContain(ANSWER)
        .doesNotContain(GROUNDING)
        .doesNotContain(REQUEST)
        .doesNotContain(ARGUMENT);
  }
}
