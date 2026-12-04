package com.reportix.aisolate.backend.domain.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.support.SealedLines;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.w3c.dom.NodeList;
import tools.jackson.databind.json.JsonMapper;

/**
 * The PDF names who asked, a person by e-mail and a machine client by its client id, names the
 * event of a line that is no exchange, and prints the text of a line stored before sealing from its
 * body. The XBRL report holds exchanges and refusals alone.
 */
class AuditExportTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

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
    AuditExport export =
        new AuditExport(new AuditProperties(null, 8085, 84, "529900ALDERMOORHSP32"));

    // Act
    byte[] pdf =
        export.pdf(
            List.of(row),
            new AuditExport.Heading("aldermoor", null, null, null, Instant.now(), "eric"));

    // Assert
    try (PDDocument document = Loader.loadPDF(pdf)) {
      assertThat(new PDFTextStripper().getText(document)).contains("User " + user);
    }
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
            + "\"outcome\":\"answered\",\"duration_ms\":5}";
    AuditRepository.Row row =
        new AuditRepository.Row(1, Instant.now(), AuditLine.columnsOf(body), null, null, body);
    AuditExport export =
        new AuditExport(new AuditProperties(null, 8085, 84, "529900ALDERMOORHSP32"));

    // Act
    byte[] pdf =
        export.pdf(
            List.of(row),
            new AuditExport.Heading("aldermoor", null, null, null, Instant.now(), "eric"));

    // Assert
    try (PDDocument document = Loader.loadPDF(pdf)) {
      assertThat(new PDFTextStripper().getText(document))
          .contains("Question What is my gross salary?", "Answer Your gross salary is 78,000 EUR.")
          .doesNotContain("Text sealed");
    }
  }

  @Test
  void givenAToolCallLine_whenPdfExported_thenItsEventItsToolWithItsRowsAndItsTextSealed()
      throws IOException {
    // Arrange: one call a client made at the door, as the ingest stores it
    AuditRepository.Row row = stored(SealedLines.sealed("tool-call"));

    // Act
    byte[] pdf = export().pdf(List.of(row), heading());

    // Assert
    assertThat(text(pdf))
        .contains("Event tool_call", "Tools read_my_records (1 row)", "Text sealed");
  }

  @ParameterizedTest
  @CsvSource({"exchange, ''", "refusal, refusal", "refusal-door, refusal"})
  void givenALineOfTheVectors_whenPdfExported_thenItsEventNamedUnlessAnExchange(
      String caseId, String named) throws IOException {
    // Arrange
    AuditRepository.Row row = stored(SealedLines.sealed(caseId));

    // Act
    String text = text(export().pdf(List.of(row), heading()));

    // Assert: an exchange is what a line is unless it says otherwise
    if (named.isEmpty()) {
      assertThat(text).doesNotContain("Event exchange");
    } else {
      assertThat(text).contains("Event " + named);
    }
  }

  @Test
  void givenAnExchangeAndAToolCallLine_whenXbrlExported_thenTheReportHoldsTheExchangeAlone()
      throws Exception {
    // Arrange: the report knows exchanges and refusals, and a tool_call line is neither
    String exchange = SealedLines.sealed("exchange");
    String toolCall = SealedLines.sealed("tool-call");

    // Act
    byte[] xbrl = export().xbrl(List.of(stored(exchange), stored(toolCall)), null, null);

    // Assert: every context is the exchange's own, its tool call's or its verifier run's
    assertThat(texts(xbrl, "ExchangeId"))
        .isNotEmpty()
        .containsOnly(JSON.readTree(exchange).path("trace_id").asString());
    assertThat(texts(xbrl, "Outcome")).hasSize(1);
    assertThat(texts(xbrl, "ToolName")).containsExactly("read_my_records");
  }

  /** The line as the ingest stores it, its columns read from it. */
  private static AuditRepository.Row stored(String line) {
    AuditLine parsed = AuditLine.parse(line);
    return new AuditRepository.Row(1, Instant.now(), parsed.columns(), null, null, parsed.body());
  }

  private static AuditExport export() {
    return new AuditExport(new AuditProperties(null, 8085, 84, "529900ALDERMOORHSP32"));
  }

  private static AuditExport.Heading heading() {
    return new AuditExport.Heading("acme", null, null, null, Instant.now(), "eric");
  }

  private static String text(byte[] pdf) throws IOException {
    try (PDDocument document = Loader.loadPDF(pdf)) {
      return new PDFTextStripper().getText(document);
    }
  }

  /** The texts of the XML's elements of that local name, in document order. */
  private static List<String> texts(byte[] xml, String name) throws Exception {
    NodeList nodes =
        DocumentBuilderFactory.newNSInstance()
            .newDocumentBuilder()
            .parse(new ByteArrayInputStream(xml))
            .getElementsByTagNameNS("*", name);
    return IntStream.range(0, nodes.getLength())
        .mapToObj(i -> nodes.item(i).getTextContent())
        .toList();
  }
}
