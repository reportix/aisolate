package com.reportix.aisolate.backend.application;

import static com.reportix.aisolate.backend.application.ConversationPod.JSON;
import static com.reportix.aisolate.backend.application.ConversationPod.ingestToken;
import static com.reportix.aisolate.backend.application.ConversationPod.openBody;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.conversation.MemoryKeys;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Address;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Part;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.identity.testing.Tokens;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.node.ObjectNode;

/**
 * The install's bounds, made small: a conversation keeps its newest exchanges, a person keeps so
 * many conversations in an airlock, the idlest going first, and an answer document larger than the
 * install keeps is not kept while its question is. An append's body is read up to 1 MiB and twice
 * that largest answer; an open's, up to 1 MiB.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = {
      "aisolate.test.database=conversation_bounds",
      "aisolate.conversations.max-exchanges=3",
      "aisolate.conversations.max-per-person=2",
      "aisolate.conversations.max-answer-bytes=64"
    })
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
class ConversationBoundsIntegrationTest {

  private static final Instant AT = Instant.parse("2026-12-03T10:15:30.123Z");

  /** 64 characters and 64 bytes of UTF-8: the largest answer kept, as the pod wrote it. */
  private static final String AT_THE_LIMIT = "{\"answer\": \"" + "a".repeat(50) + "\"}";

  /** 64 characters as well, one of them two bytes of UTF-8: one byte too many. */
  private static final String ONE_BYTE_OVER = "{\"answer\": \"é" + "a".repeat(49) + "\"}";

  /** 1 MiB, and twice the largest answer kept. */
  private static final int APPEND_LIMIT = 1024 * 1024 + 2 * 64;

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;
  @Autowired MemoryKeys memoryKeys;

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

  @Test
  void givenAnAnswerOfTheLimit_whenStored_thenKept() {
    // Arrange
    assertThat(AT_THE_LIMIT.getBytes(UTF_8)).hasSize(64);

    // Act
    long position =
        pod.store(
            token(),
            eric,
            openBody(space, airlock, "v1", "answer-at-the-limit"),
            AT,
            "the question",
            AT_THE_LIMIT);

    // Assert: byte for byte, the space after its colon too
    String subject = ConversationPod.subject(eric);
    byte[] opened =
        ConversationSeal.open(
            memoryKeys.of(subject).key(),
            new Address(space, airlock, "answer-at-the-limit", position, subject),
            Part.ANSWER,
            sealedAnswer("answer-at-the-limit"));
    assertThat(opened).isEqualTo(AT_THE_LIMIT.getBytes(UTF_8));
  }

  @Test
  void givenAnAnswerOneByteOverTheLimit_whenStored_thenTheQuestionAloneIsKept() {
    // Arrange: as many characters as the limit's, so that bytes are what is counted
    assertThat(ONE_BYTE_OVER).hasSameSizeAs(AT_THE_LIMIT);
    assertThat(ONE_BYTE_OVER.getBytes(UTF_8)).hasSize(65);
    String ticket = pod.ticket(token(), eric, openBody(space, airlock, "v1", "answer-over"));

    // Act: never refused for the answer's size, so that the question is kept whatever it is
    HttpResponse<String> appended =
        pod.append(
            token(),
            ConversationPod.appendJson(ticket, AT, "the question")
                .put("answer", ONE_BYTE_OVER)
                .toString());

    // Assert
    assertThat(appended.statusCode()).as(appended.body()).isEqualTo(201);
    assertThat(sealedAnswer("answer-over")).isNull();
    assertThat(texts("answer-over")).containsExactly("the question");
  }

  @Test
  void givenABodyOfTheAppendLimit_whenSent_thenRead() {
    // Arrange: padded in a key neither call reads
    String conversation = "body-limits";
    String atTheLimit =
        padded(
            ConversationPod.appendJson(
                pod.ticket(token(), eric, openBody(space, airlock, "v1", conversation)),
                AT,
                "read"),
            APPEND_LIMIT);
    String oneByteMore =
        padded(
            ConversationPod.appendJson(
                pod.ticket(token(), eric, openBody(space, airlock, "v1", conversation)),
                AT.plusSeconds(1),
                "refused"),
            APPEND_LIMIT + 1);
    String anOpenOfTheAppendLimit =
        padded(
            (ObjectNode) JSON.readTree(openBody(space, airlock, "v1", conversation)), APPEND_LIMIT);

    // Act
    HttpResponse<String> read = pod.append(token(), atTheLimit);
    HttpResponse<String> refused = pod.append(token(), oneByteMore);
    HttpResponse<String> opened = pod.open(token(), eric, anOpenOfTheAppendLimit);

    // Assert: each refusal names the limit it read; the open reads 1 MiB as before
    assertThat(read.statusCode()).as(read.body()).isEqualTo(201);
    assertThat(refused.statusCode()).as(refused.body()).isEqualTo(400);
    assertThat(detail(refused)).isEqualTo("larger than 1048704 bytes");
    assertThat(opened.statusCode()).as(opened.body()).isEqualTo(400);
    assertThat(detail(opened)).isEqualTo("larger than 1 MiB");
    assertThat(texts(conversation)).containsExactly("read");
  }

  private String token() {
    return ingestToken(space, airlock, "v1");
  }

  /** The body, its padding making it that many bytes of UTF-8. */
  private static String padded(ObjectNode body, int bytes) {
    int without = body.put("padding", "").toString().getBytes(UTF_8).length;
    String padded = body.put("padding", "a".repeat(bytes - without)).toString();
    assertThat(padded.getBytes(UTF_8)).hasSize(bytes);
    return padded;
  }

  /** The answer column of the test's conversation's one exchange: null when none is kept. */
  private byte[] sealedAnswer(String conversation) {
    return db.sql(
            "SELECT e.answer FROM conversation_exchanges e JOIN conversations c"
                + " ON c.id = e.conversation WHERE c.space = ? AND c.conversation_id = ?")
        .params(space, conversation)
        // an Optional for each row: a NULL is a row all the same
        .query((rs, n) -> Optional.ofNullable(rs.getBytes(1)))
        .single()
        .orElse(null);
  }

  private static String detail(HttpResponse<String> response) {
    return JSON.readTree(response.body()).path("detail").asString();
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
