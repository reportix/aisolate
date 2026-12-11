package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.backend.support.SealedLines;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.catalina.connector.Connector;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A development install ({@code aisolate.audit.text=clear}, the chart's {@code platform.audit.text:
 * clear}): the ingest takes the clear lines its pods write and keeps the sealed ones a pod wrote
 * before a switch, the readers show a clear line's text as they show a line stored before sealing,
 * and the backend says at start that it seals nothing.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = {"aisolate.test.database=audit_clear", "aisolate.audit.text=clear"})
// A database of its own: the clear lines stored here must not meet the classes that prove the
// table holds no text
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
// Registered for the class, so its capture holds the backend's start, which runs before the first
// test
@ExtendWith(OutputCaptureExtension.class)
class AuditClearInstallIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String WARNING =
      "this install does not seal audit text (AISOLATE_AUDIT_TEXT=clear): every question, answer"
          + " and tool argument is stored in clear; for development only";

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;

  private final String space = "s" + UUID.randomUUID().toString().substring(0, 8);
  private final String airlock = "hr";

  /** A question this test alone asks: short, so the PDF prints it on one line. */
  private final String question =
      "What does m" + UUID.randomUUID().toString().substring(0, 8) + " earn?";

  @Test
  void givenAClearInstall_whenAClearLineIsIngested_thenStoredClearAndReadWithItsText()
      throws IOException {
    // Arrange
    String line = clearLine();

    // Act
    HttpResponse<String> stored = ingest(line);

    // Assert: read as a line stored before sealing is, its text in the line, and still chained
    assertThat(stored.statusCode()).as(stored.body()).isEqualTo(201);
    long id = JSON.readTree(stored.body()).path("id").asLong();
    JsonNode event = get("/v1/audit/events/" + id).path("event");
    assertThat(event.path("text").asString()).isEqualTo("clear");
    assertThat(event.path("question").asString()).isEqualTo(question);
    JsonNode listed = get("/v1/audit/events?space=" + space).path("events");
    assertThat(listed.size()).isEqualTo(1);
    assertThat(listed.path(0).path("text").asString()).isEqualTo("clear");
    assertThat(listed.path(0).path("key_id").isNull()).isTrue();
    assertThat(pdf("/v1/audit/events/" + id + "/export?format=pdf")).contains(question);
    JsonNode verification = get("/v1/audit/verify?space=" + space + "&airlock=" + airlock);
    assertThat(verification.path("status").asString()).isEqualTo("ok");
    assertThat(verification.path("events").asLong()).isEqualTo(1);
  }

  @Test
  void givenAClearInstall_whenASealedLineIsIngested_thenStoredSealed() {
    // Arrange: a line a pod sealed, and buffered, before the install was switched to clear
    String line = SealedLines.sealed("exchange", Map.of("space", space, "airlock", airlock));

    // Act
    HttpResponse<String> stored = ingest(line);

    // Assert: kept as it was sealed, its text in the seal alone
    assertThat(stored.statusCode()).as(stored.body()).isEqualTo(201);
    long id = JSON.readTree(stored.body()).path("id").asLong();
    JsonNode event = get("/v1/audit/events/" + id).path("event");
    assertThat(event.has("question")).isFalse();
    assertThat(event.path("sealed")).isEqualTo(JSON.readTree(line).path("sealed"));
    JsonNode listed = get("/v1/audit/events?space=" + space).path("events").path(0);
    assertThat(listed.path("text").asString()).isEqualTo("sealed");
    assertThat(listed.path("key_id").asString()).isEqualTo(SealedLines.keyId());
  }

  @Test
  void
      givenASealedExchangeWithABorrowedCall_whenIngested_thenItIsStoredWithItsLenderAndUnavailable() {
    // Arrange: a question that borrowed a tool, sealed by a pod before the install was switched to
    // clear; then the same exchange as this install's pods write it, in clear
    Map<String, Object> ours = Map.of("space", space, "airlock", airlock);
    String sealed = SealedLines.sealed("exchange-borrowed", ours);
    String clear = SealedLines.clearMarked("exchange-borrowed", ours);

    // Act
    HttpResponse<String> sealedStored = ingest(sealed);
    HttpResponse<String> clearStored = ingest(clear);

    // Assert: each read with the borrowed call's lender and the unavailable tool as its pod wrote
    // them, the sealed one without its text and the clear one with it; and the two chained
    Map<String, HttpResponse<String>> stored = Map.of(sealed, sealedStored, clear, clearStored);
    stored.forEach((line, response) -> {
      assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
      JsonNode sent = JSON.readTree(line);
      JsonNode event =
          get("/v1/audit/events/" + JSON.readTree(response.body()).path("id").asLong())
              .path("event");
      assertThat(event.path("tools").path(1).path("lender"))
          .isEqualTo(sent.path("tools").path(1).path("lender"))
          .isEqualTo(
              JSON.readTree(
                  "{\"space\":\"hr-acme\",\"airlock\":\"hr-contracts\",\"version\":\"v2\","
                      + "\"kind\":\"airlock\"}"));
      assertThat(event.path("tools").path(0).has("lender")).isFalse();
      assertThat(event.path("unavailable"))
          .isEqualTo(sent.path("unavailable"))
          .isEqualTo(JSON.readTree("[{\"name\":\"budget/read_budget\",\"error\":\"not_lent\"}]"));
      assertThat(event.path("question")).isEqualTo(sent.path("question"));
    });
    assertThat(JSON.readTree(sealed).has("question")).isFalse();
    assertThat(JSON.readTree(clear).path("question").isString()).isTrue();
    JsonNode verification = get("/v1/audit/verify?space=" + space + "&airlock=" + airlock);
    assertThat(verification.path("status").asString()).isEqualTo("ok");
    assertThat(verification.path("events").asLong()).isEqualTo(2);
  }

  @Test
  void
      givenAClearInstall_whenAGatewaysTwoClearLinesAreIngested_thenStoredClearAndReadWithTheirText() {
    // Arrange: a gateway's request and answer lines as its pod writes them in this install
    Map<String, Object> ours = Map.of("space", space, "airlock", airlock);
    String request = SealedLines.clearMarked("gateway-request", ours);
    String answer = SealedLines.clearMarked("gateway-answer", ours);

    // Act
    HttpResponse<String> requestStored = ingest(request);
    HttpResponse<String> answerStored = ingest(answer);

    // Assert: each read with its own text in place, listed with its model and no key, and
    // chained; the trace pairs the two
    assertThat(requestStored.statusCode()).as(requestStored.body()).isEqualTo(201);
    assertThat(answerStored.statusCode()).as(answerStored.body()).isEqualTo(201);
    JsonNode requestEvent =
        get("/v1/audit/events/" + JSON.readTree(requestStored.body()).path("id").asLong())
            .path("event");
    JsonNode answerEvent =
        get("/v1/audit/events/" + JSON.readTree(answerStored.body()).path("id").asLong())
            .path("event");
    assertThat(requestEvent.path("text").asString()).isEqualTo("clear");
    assertThat(requestEvent.path("request")).isEqualTo(JSON.readTree(request).path("request"));
    assertThat(answerEvent.path("text").asString()).isEqualTo("clear");
    assertThat(answerEvent.path("answer")).isEqualTo(JSON.readTree(answer).path("answer"));
    JsonNode listed = get("/v1/audit/events?space=" + space).path("events");
    assertThat(listed.size()).isEqualTo(2);
    for (JsonNode summary : listed) {
      assertThat(summary.path("text").asString()).isEqualTo("clear");
      assertThat(summary.path("key_id").isNull()).isTrue();
      assertThat(summary.path("model_id").asString()).isEqualTo("qwen");
    }
    JsonNode verification = get("/v1/audit/verify?space=" + space + "&airlock=" + airlock);
    assertThat(verification.path("status").asString()).isEqualTo("ok");
    assertThat(verification.path("events").asLong()).isEqualTo(2);
  }

  @Test
  void givenAClearInstall_whenTheTextModeIsAsked_thenClear() {
    // Arrange: a person of no role, who reads no audit line: the mode is anyone's signed in
    String guest = Tokens.forOperator("guest", "password");

    // Act
    HttpResponse<String> response = send("/v1/audit/text", guest);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body())).isEqualTo(JSON.readTree("{\"text\":\"clear\"}"));
  }

  @Test
  void givenAClearInstall_whenTheBackendStarts_thenOneWarning(CapturedOutput output) {
    // Arrange: a clear line taken since, whose question no log line may carry either
    assertThat(ingest(clearLine()).statusCode()).isEqualTo(201);

    // Act: the log from the start of the backend this class started on
    String log = output.getAll();

    // Assert
    List<String> warnings = log.lines().filter(entry -> entry.contains(WARNING)).toList();
    assertThat(warnings).hasSize(1);
    assertThat(warnings.getFirst()).contains(" WARN ");
    assertThat(log).doesNotContain(question);
  }

  // Helpers

  /** The exchange as a pod of this install writes it: in clear, saying so, asking this test's. */
  private String clearLine() {
    return SealedLines.clearMarked(
        "exchange", Map.of("space", space, "airlock", airlock, "question", question));
  }

  private HttpResponse<String> ingest(String line) {
    String token = AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1");
    return Http.send(
        Http.bearer(
                HttpRequest.newBuilder(
                    URI.create(
                        "http://localhost:"
                            + auditIngestConnector.getLocalPort()
                            + "/v1/audit/events")),
                token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(line))
            .build());
  }

  /** As the auditor, who reads every space. */
  private JsonNode get(String path) {
    HttpResponse<String> response = send(path, auditor());
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readTree(response.body());
  }

  /** The text of the auditor's PDF export. */
  private String pdf(String path) throws IOException {
    HttpResponse<byte[]> response =
        Http.send(
            Http.bearer(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)),
                    auditor())
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofByteArray());
    assertThat(response.statusCode()).isEqualTo(200);
    try (PDDocument document = Loader.loadPDF(response.body())) {
      return new PDFTextStripper().getText(document);
    }
  }

  private HttpResponse<String> send(String path, String token) {
    return Http.send(
        Http.bearer(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)), token)
            .GET()
            .build());
  }

  private static String auditor() {
    return Tokens.forOperator("auditor", "password");
  }
}
