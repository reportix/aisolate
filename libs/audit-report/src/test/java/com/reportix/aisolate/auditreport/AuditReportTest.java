package com.reportix.aisolate.auditreport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** A context per row, its keys as typed dimensions, and the row's facts in it. */
class AuditReportTest {

  private static final String LINE =
      "{\"ts\":\"2026-10-03T09:00:00Z\",\"event\":\"exchange\",\"trace_id\":\"t-1\","
          + "\"space\":\"aldermoor\",\"airlock\":\"cardiology\","
          + "\"outcome\":\"error\",\"duration_ms\":5}";

  private static final AuditReport.Period OCTOBER =
      new AuditReport.Period(LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-31"));

  /** The day of the lending entry's two example lines. */
  private static final LocalDate EXAMPLES_DAY = LocalDate.parse("2026-12-05");

  /** The day of the borrowing example's exchange line. */
  private static final LocalDate BORROWED_DAY = LocalDate.parse("2026-12-06");

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void givenAuditLine_whenReported_thenAContextOfItsExchangeOverThePeriodAndItsFacts() {
    // Arrange
    AuditLine line = AuditLine.parse(LINE);

    // Act
    String xml = xml(line);

    // Assert
    assertThat(xml)
        .isEqualTo(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <xbrl xmlns="http://www.xbrl.org/2003/instance"
              xmlns:xbrli="http://www.xbrl.org/2003/instance"
              xmlns:aisolate="https://aisolate.ai/xbrl/audit/2026-10-26"
              xmlns:link="http://www.xbrl.org/2003/linkbase"
              xmlns:xlink="http://www.w3.org/1999/xlink"
              xmlns:xbrldi="http://xbrl.org/2006/xbrldi"
              xmlns:lei="http://standards.iso.org/iso/17442">
              <link:schemaRef xlink:type="simple" \
            xlink:href="https://aisolate.ai/xbrl/audit/2026-10-26/aisolate-audit-2026-10-26.xsd"/>
              <unit id="u-1">
                <measure>xbrli:pure</measure>
              </unit>
              <context id="c-1">
                <entity>
                  <identifier scheme="http://standards.iso.org/iso/17442">529900ALDERMOORHSP32</identifier>
                </entity>
                <period>
                  <startDate>2026-10-01</startDate>
                  <endDate>2026-10-31</endDate>
                </period>
                <scenario>
                  <xbrldi:typedMember dimension="aisolate:ExchangeAxis">
                    <aisolate:ExchangeId>t-1</aisolate:ExchangeId>
                  </xbrldi:typedMember>
                </scenario>
              </context>
              <aisolate:Space contextRef="c-1">aldermoor</aisolate:Space>
              <aisolate:Airlock contextRef="c-1">cardiology</aisolate:Airlock>
              <aisolate:ExchangeTime contextRef="c-1">2026-10-03T09:00:00Z</aisolate:ExchangeTime>
              <aisolate:Outcome contextRef="c-1">error</aisolate:Outcome>
              <aisolate:Duration contextRef="c-1">PT0.005S</aisolate:Duration>
            </xbrl>
            """);
  }

  @ParameterizedTest
  @CsvSource({
    "'\"user\":\"eric@example.com\",\"client\":\"acme-chat\",', eric@example.com",
    "'\"client\":\"acme-batch\",', acme-batch"
  })
  void givenAsker_whenReported_thenTheUserFactIsTheEmailOrTheMachineClientsId(
      String asker, String user) {
    // Arrange
    AuditLine line = AuditLine.parse(LINE.replace("\"outcome\"", asker + "\"outcome\""));

    // Act
    String xml = xml(line);

    // Assert
    assertThat(xml).contains("<aisolate:User contextRef=\"c-1\">" + user + "</aisolate:User>");
  }

  @Test
  void givenToolCall_whenReported_thenAContextOfItsExchangeAndPositionWithItsRowsAPureNumber() {
    // Arrange
    AuditLine line =
        AuditLine.parse(
            LINE.replace(
                "\"outcome\"",
                "\"tools\":[{\"name\":\"read_records\",\"data_source\":\"ehr\",\"rows\":3}],"
                    + "\"outcome\""));

    // Act
    String xml = xml(line);

    // Assert
    assertThat(xml)
        .contains(
            """
                <scenario>
                  <xbrldi:typedMember dimension="aisolate:ExchangeAxis">
                    <aisolate:ExchangeId>t-1</aisolate:ExchangeId>
                  </xbrldi:typedMember>
                  <xbrldi:typedMember dimension="aisolate:ToolCallAxis">
                    <aisolate:ToolCallPosition>1</aisolate:ToolCallPosition>
                  </xbrldi:typedMember>
                </scenario>
              </context>
              <aisolate:ToolName contextRef="c-2">read_records</aisolate:ToolName>
              <aisolate:DataSource contextRef="c-2">ehr</aisolate:DataSource>
              <aisolate:RowsReturned contextRef="c-2" unitRef="u-1" decimals="INF">3</aisolate:RowsReturned>
            """);
  }

  static Stream<Arguments> texts() {
    return Stream.of(
        arguments(
            "\"question\":\"Is 1 < 2 && \\\"b\\\" > a?\",",
            "<aisolate:Question contextRef=\"c-1\">Is 1 &lt; 2 &amp;&amp; &quot;b&quot; &gt;"
                + " a?</aisolate:Question>"),
        // A bare CR would read as a line feed; a bell is no XML character
        arguments(
            "\"question\":\"one\\r\\ntwo\\u0007\",",
            "<aisolate:Question contextRef=\"c-1\">one&#13;\ntwo�</aisolate:Question>"),
        // An empty answer is a fact, an empty string
        arguments("\"answer\":\"\",", "<aisolate:Answer contextRef=\"c-1\"/>"));
  }

  @ParameterizedTest
  @MethodSource("texts")
  void givenText_whenReported_thenItsFactAsXmlHoldsIt(String field, String fact) {
    // Arrange
    AuditLine line = AuditLine.parse(LINE.replace("\"outcome\"", field + "\"outcome\""));

    // Act
    String xml = xml(line);

    // Assert
    assertThat(xml).contains(fact);
  }

  @Test
  void givenASealedLine_whenReported_thenNoQuestionAndNoAnswerFact() {
    // Arrange: the pod logged dont_know and sealed the answer that says so
    AuditLine line = AuditLine.parse(sealed("awkward-text"));

    // Act
    String xml = xml(line);

    // Assert: no text fact, and the outcome as logged, which no answer is left to read it from
    assertThat(xml)
        .doesNotContain("aisolate:Question", "aisolate:Answer")
        .contains("<aisolate:Outcome contextRef=\"c-1\">dont_know</aisolate:Outcome>");
  }

  @Test
  void givenALentCallAndItsRefusal_whenReported_thenTheCallIsLeftOutAndTheRefusalIsARefusal()
      throws IOException {
    // Arrange: the two lines of the lending entry, as its pod writes them; and the same two
    // without their borrower, as the door writes a call and a refusal of its own
    List<String> lent = List.of(example("tool-call-lent.json"), example("refusal-lent.json"));
    List<String> atTheDoor = lent.stream().map(AuditReportTest::withoutBorrower).toList();

    // Act
    String reported = xml(lent);
    String reportedAtTheDoor = xml(atTheDoor);

    // Assert: the report reads exchanges and refusals alone, so the call adds no row, as a call at
    // the door adds none; the refusal is one row, reported as any refusal, nothing of its borrower
    assertThat(reported)
        .isEqualTo(reportedAtTheDoor)
        .contains(
            "<aisolate:ExchangeId>7893fc148c67a1c51ee4abc71fbafe56</aisolate:ExchangeId>",
            "<aisolate:User contextRef=\"c-1\">jasmine@example.com</aisolate:User>",
            "<aisolate:Outcome contextRef=\"c-1\">refused</aisolate:Outcome>")
        .doesNotContain(
            "7d4deef3dc15c5233aabbc34c02b1d31", "context id=\"c-2\"", "planning", "workforce-cost");
  }

  @Test
  void givenABorrowedCall_whenReported_thenItIsACallOfItsName() throws IOException {
    // Arrange: the exchange line of a question that borrowed, as its pod writes it; and the same
    // line without its call's lender and without the tool it could not offer, as an exchange of
    // the airlock's own calls is written
    String borrowed = example("exchange-borrowed.json");
    String own = withoutLenderAndUnavailable(borrowed);

    // Act
    String reported = xml(List.of(borrowed), BORROWED_DAY);
    String reportedOwn = xml(List.of(own), BORROWED_DAY);

    // Assert: the borrowed call is a tool call as any, of its name in the documents' form, its data
    // source and its rows; neither the airlock that lent it nor the tool the exchange could not
    // offer is a fact, and that tool is no call
    assertThat(reported)
        .isEqualTo(reportedOwn)
        .contains(
            "<aisolate:ToolName contextRef=\"c-2\">read_cost_rates</aisolate:ToolName>",
            "<aisolate:ToolName contextRef=\"c-3\">hr-contracts/read_headcount</aisolate:ToolName>",
            "<aisolate:DataSource contextRef=\"c-3\">hr</aisolate:DataSource>",
            "<aisolate:RowsReturned contextRef=\"c-3\" unitRef=\"u-1\" decimals=\"INF\">4"
                + "</aisolate:RowsReturned>",
            "<aisolate:VerifierName contextRef=\"c-4\">FigureVerifier</aisolate:VerifierName>")
        .doesNotContain("hr-acme", "budget", "not_lent", "context id=\"c-5\"");
  }

  @ParameterizedTest
  @ValueSource(strings = {"space", "airlock"})
  void givenAuditLineWithoutAnIdentifier_whenParsed_thenRefused(String field) {
    // Arrange
    String line = LINE.replace("\"" + field + "\":", "\"other\":");

    // Act
    Throwable thrown = catchThrowable(() -> AuditLine.parse(line));

    // Assert
    assertThat(thrown)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("no space or airlock");
  }

  /**
   * A case's sealed line of {@code conformance/cases/audit/sealing.json}. The file leaves the wrap
   * of the line's key out, which no report reads.
   */
  private static String sealed(String caseId) {
    for (JsonNode c : JSON.readTree(audit("sealing.json").toFile()).path("cases")) {
      if (c.path("id").asString().equals(caseId)) {
        return JSON.writeValueAsString(c.path("expect").path("line"));
      }
    }
    throw new IllegalStateException("sealing.json has no case " + caseId);
  }

  /** An example line of {@code conformance/cases/audit}, one line as its pod writes it. */
  private static String example(String file) throws IOException {
    return Files.readString(audit(file)).strip();
  }

  private static String withoutBorrower(String line) {
    ObjectNode written = (ObjectNode) JSON.readTree(line);
    written.remove("borrower");
    return JSON.writeValueAsString(written);
  }

  private static String withoutLenderAndUnavailable(String line) {
    ObjectNode written = (ObjectNode) JSON.readTree(line);
    written.remove("unavailable");
    written.path("tools").forEach(tool -> ((ObjectNode) tool).remove("lender"));
    return JSON.writeValueAsString(written);
  }

  private static Path audit(String file) {
    String cases = System.getProperty("aisolate.conformance.dir");
    if (cases == null) {
      throw new IllegalStateException("the build passes aisolate.conformance.dir");
    }
    return Path.of(cases, "audit", file);
  }

  private static String xml(AuditLine line) {
    return AuditReport.of(List.of(line), OCTOBER, AuditReport.Entity.parse("529900ALDERMOORHSP32"))
        .xml();
  }

  /** The report of these log lines over the examples' day, as the backend's export builds it. */
  private static String xml(List<String> logLines) {
    return xml(logLines, EXAMPLES_DAY);
  }

  /** The report of these log lines over that day, as the backend's export builds it. */
  private static String xml(List<String> logLines, LocalDate day) {
    return AuditReport.of(
            logLines.stream().map(AuditLine::parse).filter(Objects::nonNull).toList(),
            new AuditReport.Period(day, day),
            AuditReport.Entity.parse("529900ALDERMOORHSP32"))
        .xml();
  }
}
