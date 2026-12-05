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
import tools.jackson.databind.node.ObjectNode;

/**
 * The PDF names who asked, a person by e-mail and a machine client by its client id, and the
 * airlock a lent call came from, names the event of a line that is no exchange, and prints the text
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

  private static ObjectNode borrower(ObjectNode line) {
    return (ObjectNode) line.path("borrower");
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
