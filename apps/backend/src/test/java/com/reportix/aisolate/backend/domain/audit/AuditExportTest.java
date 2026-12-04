package com.reportix.aisolate.backend.domain.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.support.SealedLines;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The PDF names who asked, a person by e-mail and a machine client by its client id, and prints the
 * text of a line stored before sealing from its body. The PDF and the XBRL report are an airlock's:
 * a gateway's lines are in the JSON export alone.
 */
class AuditExportTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The person the vectors' gateway lines are about, a subject an identity was asserted for. */
  private static final String GATEWAY_USER =
      JSON.readTree(SealedLines.sealed("gateway-request")).path("user").asString();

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
  void givenAPeriodHoldingAGatewaysTwoLines_whenPdfExported_thenTheyAreLeftOutAndNotCounted()
      throws IOException {
    // Arrange: newest first, as the export reads them
    List<AuditRepository.Row> rows = rows("gateway-answer", "gateway-request", "exchange");
    AuditExport export = new AuditExport(new AuditProperties(null, 8085, 84, "aisolate:acme"));

    // Act
    byte[] pdf =
        export.pdf(rows, new AuditExport.Heading("acme", null, null, null, Instant.now(), "eric"));

    // Assert: the exchange's block alone; a gateway's lines name the person by subject
    try (PDDocument document = Loader.loadPDF(pdf)) {
      assertThat(new PDFTextStripper().getText(document))
          .contains("Events 1", "acme / hr / v1", "User eric@example.com")
          .doesNotContain("/ models /", GATEWAY_USER);
    }
  }

  @Test
  void givenAPeriodHoldingAGatewaysTwoLines_whenXbrlExported_thenTheReportHoldsTheExchangeAlone() {
    // Arrange
    List<AuditRepository.Row> rows = rows("gateway-answer", "gateway-request", "exchange");
    AuditExport export = new AuditExport(new AuditProperties(null, 8085, 84, "aisolate:acme"));

    // Act
    String xbrl = new String(export.xbrl(rows, "2026-10-01", "2026-12-31"), StandardCharsets.UTF_8);

    // Assert: the gateway's lines share a trace id and a person no exchange has
    JsonNode exchange = JSON.readTree(SealedLines.sealed("exchange"));
    JsonNode gateway = JSON.readTree(SealedLines.sealed("gateway-request"));
    assertThat(xbrl)
        .contains(exchange.path("trace_id").asString())
        .doesNotContain(gateway.path("trace_id").asString(), GATEWAY_USER);
  }

  /** The cases' sealed lines as stored rows, in this order. */
  private static List<AuditRepository.Row> rows(String... caseIds) {
    List<AuditRepository.Row> rows = new ArrayList<>();
    for (String caseId : caseIds) {
      String body = SealedLines.sealed(caseId);
      rows.add(
          new AuditRepository.Row(
              rows.size() + 1, Instant.now(), AuditLine.columnsOf(body), null, null, body));
    }
    return rows;
  }
}
