package com.reportix.aisolate.backend.application;

import static com.reportix.aisolate.backend.application.ConversationPod.JSON;
import static com.reportix.aisolate.backend.application.ConversationPod.ingestToken;
import static com.reportix.aisolate.backend.application.ConversationPod.openBody;
import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.identity.testing.Tokens;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;

/**
 * The install's bounds, made small: a conversation keeps its newest exchanges, and a person keeps
 * so many conversations in an airlock, the idlest going first.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = {
      "aisolate.test.database=conversation_bounds",
      "aisolate.conversations.max-exchanges=3",
      "aisolate.conversations.max-per-person=2"
    })
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
class ConversationBoundsIntegrationTest {

  private static final Instant AT = Instant.parse("2026-12-03T10:15:30.123Z");

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;

  private final String admin = Tokens.forOperator("andrew", "password");
  private final String eric = Tokens.forUser("eric", "password");

  /** The test's own: an airlock's id is the install's, whatever its space. */
  private final String airlock = "bounded-" + UUID.randomUUID().toString().substring(0, 8);

  private ConversationPod pod;
  private String space;

  @BeforeEach
  void aSpaceOfItsOwn() {
    pod = new ConversationPod(port, auditIngestConnector.getLocalPort());
    space = pod.space(admin, Map.of(airlock, true));
  }

  @Test
  void givenFiveExchanges_whenOpened_thenTheNewestThree() {
    // Arrange
    for (int i = 1; i <= 5; i++) {
      store("five-exchanges", "question " + i, AT.plusSeconds(i));
    }

    // Act
    List<String> recalled = texts("five-exchanges");

    // Assert: the two oldest are gone from the table as well
    assertThat(recalled).containsExactly("question 3", "question 4", "question 5");
    assertThat(
            db.sql(
                    "SELECT e.position FROM conversation_exchanges e JOIN conversations c"
                        + " ON c.id = e.conversation WHERE c.space = ? ORDER BY e.position")
                .param(space)
                .query(Long.class)
                .list())
        .containsExactly(3L, 4L, 5L);
  }

  @Test
  void givenTwoConversations_whenAThirdIsStored_thenTheIdlestIsGone() {
    // Arrange: the first is the idlest
    store("conversation-1", "first", AT);
    store("conversation-2", "second", AT.plusSeconds(1));

    // Act
    store("conversation-3", "third", AT.plusSeconds(2));

    // Assert
    assertThat(texts("conversation-1")).isEmpty();
    assertThat(texts("conversation-2")).containsExactly("second");
    assertThat(texts("conversation-3")).containsExactly("third");
    assertThat(
            db.sql("SELECT conversation_id FROM conversations WHERE space = ? ORDER BY id")
                .param(space)
                .query(String.class)
                .list())
        .containsExactly("conversation-2", "conversation-3");
  }

  private void store(String conversation, String question, Instant at) {
    pod.store(
        ingestToken(space, airlock, "v1"),
        eric,
        openBody(space, airlock, "v1", conversation),
        at,
        question);
  }

  private List<String> texts(String conversation) {
    HttpResponse<String> opened =
        pod.open(
            ingestToken(space, airlock, "v1"), eric, openBody(space, airlock, "v1", conversation));
    assertThat(opened.statusCode()).as(opened.body()).isEqualTo(200);
    return JSON.readTree(opened.body())
        .path("questions")
        .valueStream()
        .map(question -> question.path("text").asString())
        .toList();
  }
}
