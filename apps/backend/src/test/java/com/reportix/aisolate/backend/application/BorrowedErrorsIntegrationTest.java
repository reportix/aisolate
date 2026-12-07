package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.clearInvocations;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The errors of a version's borrowed tools, which its single answer reads as the audit's writer
 * after its save has committed: no caller inside a transaction can make the read leave the audit's
 * role set on it.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=borrowed_errors")
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
class BorrowedErrorsIntegrationTest {

  /** The seeded space, which jasmine develops and whose LLM granite is. */
  private static final String SPACE = "hr-acme";

  @LocalServerPort int port;

  /** The audit's own, whose calls a test can watch. */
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
