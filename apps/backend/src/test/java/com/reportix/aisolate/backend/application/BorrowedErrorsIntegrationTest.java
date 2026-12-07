package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.airlock.AirlockService;
import com.reportix.aisolate.backend.domain.audit.AuditRepository;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The errors of a version's borrowed tools, which its single answer reads as the audit's writer
 * after its save has committed: a read that fails never makes an error of a save that took effect,
 * and no caller inside a transaction can make the read leave the audit's role set on it.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=borrowed_errors")
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
class BorrowedErrorsIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The seeded space, which jasmine develops and whose LLM granite is. */
  private static final String SPACE = "hr-acme";

  @LocalServerPort int port;

  /** The audit's own, whose read of the errors a test can make fail. */
  @MockitoSpyBean AuditRepository audit;

  @Autowired AirlockService airlocks;
  @Autowired TransactionOperations transactions;

  private final String jasmine = Tokens.forOperator("jasmine", "password");

  /** Each test's own; an airlock's id is the install's, whatever its space. */
  private final String airlock = "errors-" + UUID.randomUUID().toString().substring(0, 8);

  @BeforeEach
  void anAirlockOfItsOwn() {
    HttpResponse<String> created =
        send(
            "POST",
            "/v1/spaces/" + SPACE + "/airlocks",
            "{\"id\":\"" + airlock + "\",\"name\":\"" + airlock + "\"}");
    assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
  }

  /**
   * A retried create would meet 409 for a version that exists, and a retried edit would be refused
   * for the revision it counted: the save's answer says the errors are not known instead.
   */
  @ParameterizedTest
  @CsvSource({"POST, '', 201, 1", "PUT, /v1, 200, 2"})
  void givenAnAuditReadThatFails_whenAVersionIsSavedInTheUi_thenTheSaveAnsweredWithErrorsNull(
      String method, String path, int status, int revision) {
    // Arrange: v1 saved before the read fails, for the edit
    if (method.equals("PUT")) {
      HttpResponse<String> first = send("POST", versions(), form("First."));
      assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
    }
    doThrow(new DataAccessResourceFailureException("the audit cannot be read"))
        .when(audit)
        .borrowedErrors(any(), any(), any(), any());

    // Act
    HttpResponse<String> saved = send(method, versions() + path, form("Saved."));

    // Assert: the answer of the save, which took effect
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(status);
    JsonNode version = JSON.readTree(saved.body());
    assertThat(version.has("borrowed_errors")).isTrue();
    assertThat(version.path("borrowed_errors").isNull()).isTrue();
    assertThat(version.path("revision").asInt()).isEqualTo(revision);
    assertThat(version.path("description").asString()).isEqualTo("Saved.");
  }

  @Test
  void givenAnOpenTransaction_whenASingleVersionIsRead_thenRefusedBeforeTheAuditsRoleIsTaken() {
    // Arrange
    HttpResponse<String> saved = send("POST", versions(), form("First."));
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);
    clearInvocations(audit);

    // Act
    Throwable thrown =
        catchThrowable(
            () -> transactions.execute(status -> airlocks.findVersion(SPACE, airlock, "v1")));

    // Assert: the role would hold to the end of the caller's transaction
    assertThat(thrown).isInstanceOf(IllegalStateException.class);
    verify(audit, never()).becomeWriter();
  }

  private String versions() {
    return "/v1/spaces/" + SPACE + "/airlocks/" + airlock + "/versions";
  }

  private static String form(String description) {
    return "{\"version\":\"v1\",\"description\":\""
        + description
        + "\",\"tools\":[],\"llm\":\"granite\",\"prompt\":\"Answer from the tools.\"}";
  }

  private HttpResponse<String> send(String method, String path, String body) {
    return Http.send(
        Http.bearer(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)), jasmine)
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(body))
            .build());
  }
}
