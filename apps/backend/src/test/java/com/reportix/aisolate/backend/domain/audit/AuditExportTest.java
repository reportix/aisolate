package com.reportix.aisolate.backend.domain.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.domain.opening.Opened;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.infrastructure.crypto.AuditTextOpener;
import com.reportix.aisolate.backend.support.SealedLines;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.w3c.dom.NodeList;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The PDF names who asked, a person by e-mail and a machine client by its client id, the airlock a
 * lent call came from, the tool server a connector's call went to, the airlock that lent a borrowed
 * call and whether it is a connector, and the borrowed tools an exchange could not offer, counts
 * the passages a call answered, names the event of a line that is no exchange, and prints the text
 * of a line stored before sealing from its body. A sealed line's text is printed and reported only
 * when the export's opening opened it. The XBRL report holds exchanges and refusals alone. The PDF
 * and the XBRL report are an airlock's: a gateway's lines are in the JSON export alone, with an
 * opening or without.
 */
class AuditExportTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The person the vectors' gateway lines are about, a subject an identity was asserted for. */
  private static final String GATEWAY_USER =
      JSON.readTree(SealedLines.sealed("gateway-request")).path("user").asString();

  /** A whole number no long holds, as a pod's line could give a count. */
  private static final BigInteger BEYOND_A_LONG = new BigInteger("98765432109876543210");

  private final AuditExport export =
      new AuditExport(new AuditProperties(null, 8085, 84, "529900ALDERMOORHSP32", ""));

  @ParameterizedTest
  @CsvSource({
    "'\"user\":\"eric@example.com\",\"client\":\"acme-chat\",', eric@example.com",
    "'\"client\":\"acme-batch\",', acme-batch"
  })
  void givenAsker_whenPdfExported_thenTheUserFieldIsTheEmailOrTheMachineClientsId(
      String asker, String user) throws IOException {
    // Arrange
    String body =
        "{\"ts\":\"2026-10-03T09:00:00Z\",\"event\":\"exchange\",\"space\":\"aldermoor\","
            + "\"airlock\":\"cardiology\","
            + asker
            + "\"outcome\":\"error\",\"duration_ms\":5}";
    AuditRepository.Row row =
        new AuditRepository.Row(1, Instant.now(), AuditLine.columnsOf(body), null, null, body);

    // Act
    byte[] pdf = export.pdf(List.of(row), Map.of(), heading("aldermoor", null));

    // Assert
    assertThat(text(pdf)).contains("User " + user);
  }

  @Test
  void givenALineStoredBeforeSealing_whenPdfExported_thenItsQuestionAndAnswerFromItsBody()
      throws IOException {
    // Arrange: a clear line, which no column holds the text of: its body alone does
    String body =
        "{\"ts\":\"2026-10-03T09:00:00Z\",\"event\":\"exchange\",\"space\":\"aldermoor\","
            + "\"airlock\":\"cardiology\",\"user\":\"eric@example.com\","
            + "\"question\":\"What is my gross salary?\","
            + "\"answer\":\"Your gross salary is 78,000 EUR.\","
            + "\"tools\":[{\"name\":\"read_my_records\",\"args\":{\"entity\":\"hr.compensation\"},"
            + "\"rows\":1}],"
            + "\"outcome\":\"answered\",\"duration_ms\":5}";
    AuditRepository.Row row =
        new AuditRepository.Row(1, Instant.now(), AuditLine.columnsOf(body), null, null, body);

    // Act
    byte[] pdf = export.pdf(List.of(row), Map.of(), heading("aldermoor", null));

    // Assert
    // and its calls as they always were: no opening opened it, so no arguments
    assertThat(text(pdf))
        .contains(
            "Question What is my gross salary?",
            "Answer Your gross salary is 78,000 EUR.",
            "Tools read_my_records (1 row)")
        .doesNotContain("Text sealed", "hr.compensation");
  }

  @Test
  void givenAnOpenedLine_whenPrinted_thenItsQuestionAnswerAndArguments() throws Exception {
    // Arrange: a call with arguments, one that recorded none, one with empty arguments; and a line
    // the opening does not cover
    AuditRepository.Row covered = row(1, "failed-call-between-two");
    AuditRepository.Row other = row(2, "exchange");

    // Act
    byte[] pdf =
        export.pdf(
            List.of(covered, other),
            Map.of(1L, opened("failed-call-between-two")),
            heading("acme", 7L));

    // Assert
    assertThat(text(pdf))
        .contains(
            "Opening 7",
            "Question What is my gross salary, and what does the policy say about it?",
            "Answer Your gross salary is 78,000 EUR. I couldn't reach the rest of the data.",
            "Tools read_my_records {\"entity\":\"hr.compensation\"} (1 row),"
                + " read_records (login_refused), read_policy {} (0 rows)",
            // the line it does not cover, as without an opening
            "Text sealed",
            "Tools read_my_records (1 row)");
  }

  @Test
  void givenAnUnreadableLine_whenPrinted_thenCannotBeOpened() throws IOException {
    // Arrange
    AuditRepository.Row row = row(1, "exchange");

    // Act
    byte[] pdf = export.pdf(List.of(row), Map.of(1L, Opened.UNREADABLE), heading("acme", 7L));

    // Assert: nothing of its text, its arguments included
    assertThat(text(pdf))
        .contains("Text cannot be opened", "Tools read_my_records (1 row)")
        .doesNotContain("Question", "Answer", "Text sealed", "hr.compensation", "gross salary");
  }

  @Test
  void givenAnOpenedLine_whenReported_thenItsQuestionAndAnswerFacts() throws Exception {
    // Arrange: one line opened, one the opening does not cover, one that did not open
    List<AuditRepository.Row> rows =
        List.of(row(1, "exchange"), row(2, "failed-call-between-two"), row(3, "awkward-text"));
    Map<Long, Opened> opened = Map.of(1L, opened("exchange"), 3L, Opened.UNREADABLE);

    // Act
    byte[] xbrl = export.xbrl(rows, opened, "2026-10-16", "2026-10-16");

    // Assert: every line reported, the opened one alone with its question and answer
    assertThat(facts(xbrl, "Outcome")).hasSize(3);
    assertThat(facts(xbrl, "Question")).containsExactly("What is my gross salary?");
    assertThat(facts(xbrl, "Answer")).containsExactly("Your gross salary is 78,000 EUR.");
  }

  @Test
  void givenAPeriodHoldingAGatewaysTwoLines_whenPdfExported_thenTheyAreLeftOutAndNotCounted()
      throws IOException {
    // Arrange: newest first, as the export reads them
    List<AuditRepository.Row> rows = rows("gateway-answer", "gateway-request", "exchange");

    // Act
    byte[] pdf = export.pdf(rows, Map.of(), heading("acme", null));

    // Assert: the exchange's block alone; a gateway's lines name the person by subject
    assertThat(text(pdf))
        .contains("Events 1", "acme / hr / v1", "User eric@example.com")
        .doesNotContain("/ models /", GATEWAY_USER);
  }

  @Test
  void givenAPeriodHoldingAGatewaysTwoLines_whenXbrlExported_thenTheReportHoldsTheExchangeAlone() {
    // Arrange
    List<AuditRepository.Row> rows = rows("gateway-answer", "gateway-request", "exchange");

    // Act
    String xbrl =
        new String(export.xbrl(rows, Map.of(), "2026-10-01", "2026-12-31"), StandardCharsets.UTF_8);

    // Assert: the gateway's lines share a trace id and a person no exchange has
    JsonNode exchange = JSON.readTree(SealedLines.sealed("exchange"));
    JsonNode gateway = JSON.readTree(SealedLines.sealed("gateway-request"));
    assertThat(xbrl)
        .contains(exchange.path("trace_id").asString())
        .doesNotContain(gateway.path("trace_id").asString(), GATEWAY_USER);
  }

  @Test
  void givenAGatewaysTwoLinesOpenedByTheExportsOpening_whenPdfExported_thenStillLeftOut()
      throws Exception {
    // Arrange: the opening opened all three lines, as a read within it serves them
    List<AuditRepository.Row> rows = rows("gateway-answer", "gateway-request", "exchange");
    Map<Long, Opened> opened =
        Map.of(1L, opened("gateway-answer"), 2L, opened("gateway-request"), 3L, opened("exchange"));

    // Act
    byte[] pdf = export.pdf(rows, opened, heading("acme", 7L));

    // Assert: the exchange opened, and nothing of the gateway's lines, their request and answer
    // included
    assertThat(text(pdf))
        .contains("Opening 7", "Events 1", "Question What is my gross salary?")
        .doesNotContain("/ models /", GATEWAY_USER, "room");
  }

  @Test
  void givenAGatewaysTwoLinesOpenedByTheExportsOpening_whenXbrlExported_thenTheExchangeAlone()
      throws Exception {
    // Arrange
    List<AuditRepository.Row> rows = rows("gateway-answer", "gateway-request", "exchange");
    Map<Long, Opened> opened =
        Map.of(1L, opened("gateway-answer"), 2L, opened("gateway-request"), 3L, opened("exchange"));

    // Act
    byte[] xbrl = export.xbrl(rows, opened, "2026-10-01", "2026-12-31");

    // Assert: one line reported, the exchange, with its question; none of a gateway's text
    assertThat(facts(xbrl, "Outcome")).hasSize(1);
    assertThat(facts(xbrl, "Question")).containsExactly("What is my gross salary?");
    assertThat(new String(xbrl, StandardCharsets.UTF_8))
        .doesNotContain(
            JSON.readTree(SealedLines.sealed("gateway-request")).path("trace_id").asString(),
            GATEWAY_USER,
            "room");
  }

  @Test
  void givenAToolCallLine_whenPdfExported_thenItsEventItsToolWithItsRowsAndItsTextSealed()
      throws IOException {
    // Arrange: one call a client made at the door, as the ingest stores it
    AuditRepository.Row row = row(1, "tool-call");

    // Act
    byte[] pdf = export.pdf(List.of(row), Map.of(), heading("acme", null));

    // Assert
    assertThat(text(pdf))
        .contains("Event tool_call", "Tools read_my_records (1 row)", "Text sealed");
  }

  @Test
  void givenAnOpenedToolCallLine_whenPrinted_thenItsCallWithItsArgumentsAndNoQuestion()
      throws Exception {
    // Arrange: one call a client made at the door, which the export's opening opened
    AuditRepository.Row row = row(1, "tool-call");

    // Act
    byte[] pdf = export.pdf(List.of(row), Map.of(1L, opened("tool-call")), heading("acme", 7L));

    // Assert: its text is its call's arguments; a call at the door asked no question
    assertThat(text(pdf))
        .contains(
            "Event tool_call", "Tools read_my_records {\"entity\":\"hr.compensation\"} (1 row)")
        .doesNotContain("Question", "Answer", "Text sealed");
  }

  @Test
  void givenADoorRefusal_whenPdfExported_thenItsCallRefusedNeverRunAndItsTextSealed()
      throws IOException {
    // Arrange: a call the door refused for its tool, as the ingest stores it: its arguments sealed
    AuditRepository.Row row = row(1, "refusal-door");

    // Act
    byte[] pdf = export.pdf(List.of(row), Map.of(), heading("acme", null));

    // Assert: the call it named never ran, so it neither failed nor read a row
    assertThat(text(pdf))
        .contains(
            "Event refusal",
            "Outcome refused, tool",
            "Tools read_all_records (refused)",
            "Text sealed")
        .doesNotContain("(failed)", "Question", "Answer");
  }

  @Test
  void givenAnOpenedDoorRefusal_whenPrinted_thenItsRefusedCallWithItsArgumentsAndNoQuestion()
      throws Exception {
    // Arrange: the export's opening opened the refused call's one part, its arguments
    AuditRepository.Row row = row(1, "refusal-door");

    // Act
    byte[] pdf = export.pdf(List.of(row), Map.of(1L, opened("refusal-door")), heading("acme", 7L));

    // Assert: a request at the door asked no question and got no answer: neither is printed
    assertThat(text(pdf))
        .contains(
            "Event refusal", "Tools read_all_records {\"entity\":\"hr.compensation\"} (refused)")
        .doesNotContain("(failed)", "Question", "Answer", "Text sealed");
  }

  @ParameterizedTest
  @CsvSource({"exchange, ''", "refusal, refusal", "refusal-door, refusal"})
  void givenALineOfTheVectors_whenPdfExported_thenItsEventNamedUnlessAnExchange(
      String caseId, String named) throws IOException {
    // Arrange
    AuditRepository.Row row = row(1, caseId);

    // Act
    String text = text(export.pdf(List.of(row), Map.of(), heading("acme", null)));

    // Assert: an exchange is what a line is unless it says otherwise
    if (named.isEmpty()) {
      assertThat(text).doesNotContain("Event exchange");
    } else {
      assertThat(text).contains("Event " + named);
    }
  }

  static Stream<Arguments> linesWithAndWithoutABorrower() throws GeneralSecurityException {
    String lent = SealedLines.sealed("tool-call-lent");
    String block = "User eric@example.com Borrower planning/workforce-cost/v1 Outcome answered";
    String none = "User eric@example.com Outcome answered";
    return Stream.of(
        arguments(named("a lent call", lent), Map.of(), block),
        arguments(
            named("a lent call the export's opening opened", lent),
            Map.of(1L, opened("tool-call-lent")),
            block),
        arguments(
            named(
                "a lent call's refusal", SealedLines.sealedExample("refusal-lent.json", Map.of())),
            Map.of(),
            "User jasmine@example.com Borrower planning/workforce-cost/v1 Outcome refused, role"),
        arguments(named("a call at the door", SealedLines.sealed("tool-call")), Map.of(), none),
        // The ingest stores the field as the pod wrote it, unchecked: any value but an object of
        // three names prints nothing of it
        arguments(
            named("borrower null", lentCall(line -> line.putNull("borrower"))), Map.of(), none),
        arguments(
            named(
                "borrower a string",
                lentCall(line -> line.put("borrower", "planning/workforce-cost/v1"))),
            Map.of(),
            none),
        arguments(
            named(
                "borrower an array of the three",
                lentCall(line ->
                    line.putArray("borrower").add("planning").add("workforce-cost").add("v1"))),
            Map.of(),
            none),
        arguments(
            named(
                "borrower without its version", lentCall(line -> borrower(line).remove("version"))),
            Map.of(),
            none),
        arguments(
            named(
                "borrower whose airlock is null",
                lentCall(line -> borrower(line).putNull("airlock"))),
            Map.of(),
            none),
        arguments(
            named(
                "borrower whose version is a number",
                lentCall(line -> borrower(line).put("version", 1))),
            Map.of(),
            none));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("linesWithAndWithoutABorrower")
  void givenALentCall_whenExportedAsPdf_thenItsBlockNamesTheBorrower(
      String body, Map<Long, Opened> opened, String block) throws IOException {
    // Arrange
    AuditRepository.Row row =
        new AuditRepository.Row(1, Instant.now(), AuditLine.columnsOf(body), null, null, body);

    // Act
    String text = text(export.pdf(List.of(row), opened, heading("acme", null)));

    // Assert: the borrower right after who asked, when the line names it as three names; beside
    // that block, nothing of a borrower, neither a part of one nor its value as stored. No other
    // field of these lines holds the label or the two names
    assertThat(text).contains(block);
    assertThat(text.replace(block, "")).doesNotContain("Borrower", "planning", "workforce-cost");
  }

  static Stream<Arguments> exchangesWithAndWithoutBorrowedCalls() throws GeneralSecurityException {
    String borrowed = SealedLines.sealed("exchange-borrowed");
    String own = "read_cost_rates (1 row)";
    String lent = "hr-contracts/read_headcount (4 rows, lent by hr-acme/hr-contracts/v2)";
    String calls = own + ", " + lent;
    String notLent = "budget/read_budget (not_lent)";
    // Not lent: as an own call, its name in the documents' form
    String asOwn = own + ", hr-contracts/read_headcount (4 rows)";
    return Stream.of(
        arguments(
            named("a borrowed call and an unavailable tool", borrowed), Map.of(), calls, notLent),
        arguments(
            named("both, opened by the export's opening", borrowed),
            Map.of(1L, opened("exchange-borrowed")),
            "read_cost_rates {\"department\":\"Engineering\",\"entity\":\"planning.cost_rates\"} (1"
                + " row), hr-contracts/read_headcount"
                + " {\"by\":\"location\",\"department\":\"Engineering\",\"entity\":\"hr.headcount\"}"
                + " (4 rows, lent by hr-acme/hr-contracts/v2)",
            notLent),
        arguments(
            named(
                "a borrowed call that failed",
                borrowedExchange(line -> {
                  tool(line, 1).putNull("rows");
                  tool(line, 1).put("error", "lender_unreachable");
                })),
            Map.of(),
            own
                + ", hr-contracts/read_headcount (lender_unreachable, lent by"
                + " hr-acme/hr-contracts/v2)",
            notLent),
        arguments(
            named(
                "two unavailable tools",
                borrowedExchange(line ->
                    unavailable(line)
                        .addObject()
                        .put("name", "hr-contracts/read_salaries")
                        .put("error", "lender_unreachable"))),
            Map.of(),
            calls,
            notLent + ", hr-contracts/read_salaries (lender_unreachable)"),
        arguments(
            named("an exchange of its own calls", SealedLines.sealed("exchange")),
            Map.of(),
            "read_my_records (1 row)",
            null),
        // The ingest stores a readable field as the pod wrote it, unchecked: a lender that is not
        // an
        // object of three names prints nothing of it, nor does an unavailable tool that is not a
        // name
        // and a word
        arguments(
            named("lender null", borrowedExchange(line -> tool(line, 1).putNull("lender"))),
            Map.of(),
            asOwn,
            notLent),
        arguments(
            named(
                "lender a string",
                borrowedExchange(line -> tool(line, 1).put("lender", "hr-acme/hr-contracts/v2"))),
            Map.of(),
            asOwn,
            notLent),
        arguments(
            named(
                "lender an array of the three",
                borrowedExchange(line ->
                    tool(line, 1).putArray("lender").add("hr-acme").add("hr-contracts").add("v2"))),
            Map.of(),
            asOwn,
            notLent),
        arguments(
            named(
                "lender without its version",
                borrowedExchange(line -> lender(line).remove("version"))),
            Map.of(),
            asOwn,
            notLent),
        arguments(
            named(
                "lender whose airlock is null",
                borrowedExchange(line -> lender(line).putNull("airlock"))),
            Map.of(),
            asOwn,
            notLent),
        arguments(
            named(
                "lender whose version is a number",
                borrowedExchange(line -> lender(line).put("version", 2))),
            Map.of(),
            asOwn,
            notLent),
        arguments(
            named("unavailable null", borrowedExchange(line -> line.putNull("unavailable"))),
            Map.of(),
            calls,
            null),
        arguments(
            named("unavailable empty", borrowedExchange(line -> line.putArray("unavailable"))),
            Map.of(),
            calls,
            null),
        arguments(
            named(
                "unavailable one tool, not in a list",
                borrowedExchange(line ->
                    line.putObject("unavailable")
                        .put("name", "budget/read_budget")
                        .put("error", "not_lent"))),
            Map.of(),
            calls,
            null),
        arguments(
            named(
                "an unavailable tool without its error, beside one that reads",
                borrowedExchange(line ->
                    unavailable(line).insertObject(0).put("name", "hr-contracts/read_salaries"))),
            Map.of(),
            calls,
            notLent),
        arguments(
            named(
                "an unavailable tool whose name is a number",
                borrowedExchange(line -> ((ObjectNode) unavailable(line).path(0)).put("name", 7))),
            Map.of(),
            calls,
            null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("exchangesWithAndWithoutBorrowedCalls")
  void givenABorrowedCall_whenExported_thenItsLendingAirlockAndTheUnavailableToolsArePrinted(
      String body, Map<Long, Opened> opened, String tools, String unavailable) throws IOException {
    // Arrange
    AuditRepository.Row row =
        new AuditRepository.Row(1, Instant.now(), AuditLine.columnsOf(body), null, null, body);

    // Act
    String text = text(export.pdf(List.of(row), opened, heading("planning", null)));

    // Assert: each call with its outcome, a borrowed one with the airlock that lent it; then the
    // borrowed tools the exchange could not offer, each with why, right after the calls, and no
    // such line when there are none. Nothing else between the calls and the tokens
    assertThat(text)
        .contains(
            "Tools "
                + tools
                + (unavailable == null ? "" : " Unavailable " + unavailable)
                + " Tokens");
    if (unavailable == null) assertThat(text).doesNotContain("Unavailable");
  }

  // A connector's lines are a lending entry's, with the tool server they went to; a connector's
  // call may answer passages, and the asking airlock's line says which lender is a connector
  static Stream<Arguments> aConnectorsLines() {
    String block = "Borrower planning/workforce-cost/v1 Tool server archive Outcome ";
    return Stream.of(
        arguments(
            named(
                "a connector's call that answered passages",
                connectorCall(
                    call -> call.put("name", "read_minute").putNull("rows").put("passages", 2))),
            List.of(block + "answered", "Tools read_minute (2 passages)")),
        arguments(
            named(
                "a connector's call that answered one passage",
                connectorCall(call -> call.putNull("rows").put("passages", 1))),
            List.of(block + "answered", "Tools search_minutes (1 passage)")),
        arguments(
            named("a connector's call that answered rows", connectorCall(call -> {})),
            List.of(block + "answered", "Tools search_minutes (3 rows)")),
        arguments(
            named(
                "a connector's call that failed",
                SealedLines.sealedExample("tool-call-connector-error.json", Map.of())),
            List.of(block + "error", "Tools read_minute (server_error)")),
        arguments(
            named(
                "a connector's refusal",
                SealedLines.sealedExample("refusal-connector.json", Map.of())),
            List.of(block + "refused, client", "Tools search_minutes (refused)")),
        arguments(
            named(
                "an exchange's call lent by a connector",
                SealedLines.sealedExample("exchange-connector.json", Map.of())),
            List.of(
                "User eric@example.com Outcome answered",
                "Tools archive/search_minutes (3 rows, lent by records/archive/v1, a connector)")),
        arguments(
            named(
                "an exchange's call lent by a connector, answered with passages",
                SealedLines.sealedExample("exchange-connector-passages.json", Map.of())),
            List.of(
                "Tools archive/search_minutes (2 passages, lent by records/archive/v1, a"
                    + " connector)")),
        arguments(
            named(
                "an exchange's call lent by a connector that failed",
                connectorExchange(call -> call.putNull("rows").put("error", "lender_unreachable"))),
            List.of(
                "Tools archive/search_minutes (lender_unreachable, lent by records/archive/v1, a"
                    + " connector)")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("aConnectorsLines")
  void givenAConnectorsLines_whenExported_thenTheToolServerThePassagesAndTheLendersKind(
      String body, List<String> printed) throws IOException {
    // Arrange
    AuditRepository.Row row =
        new AuditRepository.Row(1, Instant.now(), AuditLine.columnsOf(body), null, null, body);

    // Act
    String text = text(export.pdf(List.of(row), Map.of(), heading("records", null)));

    // Assert: the tool server right after the borrower, on the connector's lines alone
    assertThat(text).contains(printed);
    assertThat(text.split("Tool server", -1).length - 1)
        .as("the Tool server fields printed")
        .isEqualTo(printed.getFirst().startsWith("Borrower") ? 1 : 0);
  }

  // The ingest stores a readable field as the pod wrote it, unchecked: a tool server that is not
  // text prints nothing, a count that is not a whole number reads as none, and a kind of a lender
  // that is not a connector, or of a lender that prints nothing, says nothing of a connector
  static Stream<Arguments> aConnectorsLinesAsAPodMightWriteThem() {
    return Stream.of(
        arguments(
            named(
                "tool_server null", connectorCall(line -> {}, line -> line.putNull("tool_server"))),
            "Tools search_minutes (3 rows)",
            "Tool server"),
        arguments(
            named(
                "tool_server a number",
                connectorCall(line -> {}, line -> line.put("tool_server", 7))),
            "Tools search_minutes (3 rows)",
            "Tool server"),
        arguments(
            named(
                "tool_server empty",
                connectorCall(line -> {}, line -> line.put("tool_server", ""))),
            "Tools search_minutes (3 rows)",
            "Tool server"),
        // A count beyond a long, which no pod writes and the ingest stores unchecked: its digits
        arguments(
            named(
                "passages beyond a long",
                connectorCall(call -> call.putNull("rows").put("passages", BEYOND_A_LONG))),
            "Tools search_minutes (" + BEYOND_A_LONG + " passages)",
            "failed"),
        arguments(
            named(
                "rows beyond a long",
                connectorCall(call -> call.put("rows", BEYOND_A_LONG.negate()))),
            "Tools search_minutes (" + BEYOND_A_LONG.negate() + " rows)",
            "failed"),
        arguments(
            named(
                "passages a decimal, beside no rows",
                connectorCall(call -> call.putNull("rows").put("passages", 2.5))),
            "Tools search_minutes (failed)",
            "passage"),
        arguments(
            named(
                "passages a string, beside rows", connectorCall(call -> call.put("passages", "2"))),
            "Tools search_minutes (3 rows)",
            "passage"),
        arguments(
            named(
                "a lender of kind airlock",
                connectorExchange(
                    call -> ((ObjectNode) call.path("lender")).put("kind", "airlock"))),
            "Tools archive/search_minutes (3 rows, lent by records/archive/v1)",
            "a connector"),
        arguments(
            named(
                "a lender of kind connector without its version",
                connectorExchange(call -> ((ObjectNode) call.path("lender")).remove("version"))),
            "Tools archive/search_minutes (3 rows)",
            "a connector"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("aConnectorsLinesAsAPodMightWriteThem")
  void givenAConnectorsLineAsAPodMightWriteIt_whenExported_thenNothingOfAFieldThatDoesNotRead(
      String body, String tools, String absent) throws IOException {
    // Arrange
    AuditRepository.Row row =
        new AuditRepository.Row(1, Instant.now(), AuditLine.columnsOf(body), null, null, body);

    // Act
    String text = text(export.pdf(List.of(row), Map.of(), heading("records", null)));

    // Assert: the call as if the field were not there
    assertThat(text).contains(tools + " Tokens").doesNotContain(absent);
  }

  @Test
  void givenAnExchangeAndAToolCallLine_whenXbrlExported_thenTheReportHoldsTheExchangeAlone()
      throws Exception {
    // Arrange: the report knows exchanges and refusals, and a tool_call line is neither
    List<AuditRepository.Row> rows = List.of(row(1, "exchange"), row(2, "tool-call"));

    // Act
    byte[] xbrl = export.xbrl(rows, Map.of(), null, null);

    // Assert: every context is the exchange's own, its tool call's or its verifier run's
    assertThat(facts(xbrl, "ExchangeId"))
        .isNotEmpty()
        .containsOnly(
            AuditLine.CANONICAL
                .readTree(SealedLines.sealed("exchange"))
                .path("trace_id")
                .asString());
    assertThat(facts(xbrl, "Outcome")).hasSize(1);
    assertThat(facts(xbrl, "ToolName")).containsExactly("read_my_records");
  }

  // Helpers

  private static AuditExport.Heading heading(String space, Long opening) {
    return new AuditExport.Heading(space, null, null, null, Instant.now(), "eric", opening);
  }

  /** The lent call's sealed line, as a pod sends it, after {@code change}. */
  private static String lentCall(Consumer<ObjectNode> change) {
    ObjectNode line = (ObjectNode) JSON.readTree(SealedLines.sealed("tool-call-lent"));
    change.accept(line);
    return JSON.writeValueAsString(line);
  }

  /** The connector's call's line, sealed as a pod seals it, after {@code change} of its call. */
  private static String connectorCall(Consumer<ObjectNode> change) {
    return connectorCall(change, line -> {});
  }

  /** {@link #connectorCall(Consumer)}, the line itself then changed by {@code changeLine}. */
  private static String connectorCall(
      Consumer<ObjectNode> change, Consumer<ObjectNode> changeLine) {
    ObjectNode line =
        (ObjectNode) JSON.readTree(SealedLines.sealedExample("tool-call-connector.json", Map.of()));
    change.accept((ObjectNode) line.path("tools").path(0));
    changeLine.accept(line);
    return JSON.writeValueAsString(line);
  }

  /**
   * The exchange whose call a connector lent, sealed as a pod seals it, after {@code change} of
   * that call.
   */
  private static String connectorExchange(Consumer<ObjectNode> change) {
    ObjectNode line =
        (ObjectNode) JSON.readTree(SealedLines.sealedExample("exchange-connector.json", Map.of()));
    change.accept((ObjectNode) line.path("tools").path(0));
    return JSON.writeValueAsString(line);
  }

  private static ObjectNode borrower(ObjectNode line) {
    return (ObjectNode) line.path("borrower");
  }

  /** The borrowed exchange's sealed line, as a pod sends it, after {@code change}. */
  private static String borrowedExchange(Consumer<ObjectNode> change) {
    ObjectNode line = (ObjectNode) JSON.readTree(SealedLines.sealed("exchange-borrowed"));
    change.accept(line);
    return JSON.writeValueAsString(line);
  }

  private static ObjectNode tool(ObjectNode line, int call) {
    return (ObjectNode) line.path("tools").path(call);
  }

  private static ObjectNode lender(ObjectNode line) {
    return (ObjectNode) tool(line, 1).path("lender");
  }

  private static ArrayNode unavailable(ObjectNode line) {
    return (ArrayNode) line.path("unavailable");
  }

  /** The case's sealed line, as a pod sends it. */
  private static AuditRepository.Row row(long id, String caseId) {
    String body = SealedLines.sealed(caseId);
    return new AuditRepository.Row(id, Instant.now(), AuditLine.columnsOf(body), null, null, body);
  }

  /**
   * The case's line as a read within an opening serves it, opened with the vectors' key. Its text
   * fields are left empty: the exports report from the line before sealing alone.
   */
  private static Opened opened(String caseId) throws GeneralSecurityException {
    JsonNode line = AuditLine.CANONICAL.readTree(SealedLines.sealed(caseId));
    byte[] pkcs8 =
        Base64.getDecoder()
            .decode(SealedLines.vectors().path("key").path("private_key").asString());
    Map<String, JsonNode> parts = AuditTextOpener.open(line, AuditTextOpener.privateKey(pkcs8));
    return new Opened("opened", null, null, null, null, null, AuditTextOpener.clear(line, parts));
  }

  /** The PDF's text, its whitespace one space: a value the PDF wraps reads as one line. */
  private static String text(byte[] pdf) throws IOException {
    try (PDDocument document = Loader.loadPDF(pdf)) {
      return new PDFTextStripper().getText(document).replaceAll("\\s+", " ");
    }
  }

  /** The cases' sealed lines as stored rows, in this order, their ids from 1. */
  private static List<AuditRepository.Row> rows(String... caseIds) {
    List<AuditRepository.Row> rows = new ArrayList<>();
    for (String caseId : caseIds) rows.add(row(rows.size() + 1, caseId));
    return rows;
  }

  /** The texts of the report's facts of that concept, in document order. */
  private static List<String> facts(byte[] xml, String concept) throws Exception {
    NodeList nodes =
        DocumentBuilderFactory.newNSInstance()
            .newDocumentBuilder()
            .parse(new ByteArrayInputStream(xml))
            .getElementsByTagNameNS("*", concept);
    return IntStream.range(0, nodes.getLength())
        .mapToObj(i -> nodes.item(i).getTextContent())
        .toList();
  }
}
