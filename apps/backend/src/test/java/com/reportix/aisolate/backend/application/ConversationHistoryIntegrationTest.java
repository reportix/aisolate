package com.reportix.aisolate.backend.application;

import static com.reportix.aisolate.backend.application.ConversationPod.JSON;
import static com.reportix.aisolate.backend.application.ConversationPod.TRACE_ID;
import static com.reportix.aisolate.backend.application.ConversationPod.openBody;
import static com.reportix.aisolate.backend.application.ConversationPod.subject;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.application.ConversationIngestIntegrationTest.KeyServiceThatGoesDown;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.Slot;
import com.reportix.aisolate.backend.domain.conversation.MemoryKeys;
import com.reportix.aisolate.backend.domain.personkey.PersonKeyRepository;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Address;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Part;
import com.reportix.aisolate.backend.infrastructure.keys.CreatedKey;
import com.reportix.aisolate.backend.infrastructure.keys.KeyPurpose;
import com.reportix.aisolate.backend.infrastructure.keys.SecretKeyService;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.identity.testing.Tokens;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.JsonNode;

/**
 * A pod reads and deletes a person's conversations on the ingest port (H5): that person's alone, of
 * that airlock alone; newest first, in pages that neither repeat nor skip one; each answer the
 * document as the pod stored it; a text that does not open is unreadable, never a failure; and each
 * refusal is the first failing check's and holds no stored text.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=conversation_history")
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@Import(KeyServiceThatGoesDown.class)
@ExtendWith(OutputCaptureExtension.class)
class ConversationHistoryIntegrationTest {

  static final String QUESTION = "What is my notice period? HXQV-4410";

  /**
   * An answer document as a pod writes it, with spacing and characters of its own: a document read
   * and written again would not keep them.
   */
  static final String ANSWER =
      "{\"answer\": \"Three months – see § 4.2. KPLM-2287\",  \"dont_know\":false}";

  /** What of {@link #QUESTION} and {@link #ANSWER} no refusal may carry. */
  private static final List<String> MARKERS =
      List.of("HXQV-4410", "notice period", "KPLM-2287", "Three months");

  private static final String CONVERSATION = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10";
  private static final String OTHER = "other-conversation-7";
  private static final Instant AT = Instant.parse("2026-12-03T10:15:30.123Z");

  /** Another master key, the bytes 20 to 3f: what a Secret generated again holds. */
  private static final String ANOTHER_MASTER_KEY = "ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8=";

  /** Two airlocks that keep conversations, and one that keeps none ({@link #airlock}). */
  private static final String KEEPS = "keeps";

  private static final String KEEPS_TOO = "keeps-too";
  private static final String KEEPS_NONE = "keeps-none";

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;
  @Autowired MeterRegistry meters;
  @Autowired MemoryKeys memoryKeys;
  @Autowired PersonKeyRepository personKeys;
  @Autowired ConversationRepository conversations;
  @Autowired TransactionOperations transactions;

  private final String admin = Tokens.forOperator("andrew", "password");
  private final String eric = Tokens.forUser("eric", "password");
  private final String ivy = Tokens.forUser("ivy", "password");

  private ConversationPod pod;

  /** Each test's own, so that no test meets another's conversations. */
  private String space;

  /** Each test's own as well: an airlock's id is the install's, whatever its space. */
  private final String suffix = UUID.randomUUID().toString().substring(0, 8);

  @BeforeEach
  void aSpaceOfItsOwn() {
    pod = new ConversationPod(port, auditIngestConnector.getLocalPort());
    space =
        pod.space(
            admin,
            Map.of(airlock(KEEPS), true, airlock(KEEPS_TOO), true, airlock(KEEPS_NONE), false));
  }

  @AfterEach
  void theKeyServiceServesAgain() {
    KeyServiceThatGoesDown.DOWN.set(false);
  }

  // The list

  @Test
  void givenTwoConversations_whenListed_thenNewestFirstWithTitleTimesAndCounts() {
    // Arrange: a title of 90 characters, the 80th outside the BMP, which a cut by UTF-16 units
    // would split
    String longQuestion = "a".repeat(79) + "😀" + "b".repeat(10);
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);
    store(eric, OTHER, longQuestion, ANSWER, AT.plusSeconds(1));
    store(eric, OTHER, "And for a manager?", null, AT.plusSeconds(2));

    // Act
    HttpResponse<String> response = get(eric, KEEPS, "", "");

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode listed = JSON.readTree(response.body());
    assertThat(listed.propertyNames()).containsExactly("conversations", "next_cursor");
    assertThat(listed.get("next_cursor").isNull()).isTrue();
    JsonNode first = listed.path("conversations").get(0);
    JsonNode second = listed.path("conversations").get(1);
    assertThat(listed.path("conversations")).hasSize(2);
    assertThat(first.propertyNames())
        .containsExactly("id", "title", "created_at", "last_exchange_at", "exchanges");
    assertThat(first.path("id").asString()).isEqualTo(OTHER);
    assertThat(first.path("title").asString()).isEqualTo("a".repeat(79) + "😀");
    assertThat(first.path("exchanges").asInt()).isEqualTo(2);
    assertThat(second.path("id").asString()).isEqualTo(CONVERSATION);
    assertThat(second.path("title").asString()).isEqualTo(QUESTION);
    assertThat(second.path("exchanges").asInt()).isEqualTo(1);
    for (JsonNode summary : listed.path("conversations")) {
      String id = summary.path("id").asString();
      assertThat(Instant.parse(summary.path("created_at").asString()))
          .isEqualTo(stored(id, "created_at"));
      assertThat(Instant.parse(summary.path("last_exchange_at").asString()))
          .isEqualTo(stored(id, "last_exchange_at"));
    }
    assertThat(stored(OTHER, "last_exchange_at")).isAfter(stored(CONVERSATION, "last_exchange_at"));
  }

  @Test
  void givenNoConversationNamed_whenListed_thenUnderDefault() {
    // Arrange
    store(eric, null, QUESTION, ANSWER, AT);

    // Act
    JsonNode listed = listed(eric, KEEPS, "");
    JsonNode read = read(eric, KEEPS, "default", "");
    HttpResponse<String> deleted = delete(eric, KEEPS, "/default");

    // Assert
    assertThat(ids(listed)).containsExactly("default");
    assertThat(read.path("id").asString()).isEqualTo("default");
    assertThat(read.path("exchanges").get(0).path("question").asString()).isEqualTo(QUESTION);
    assertThat(deleted.statusCode()).as(deleted.body()).isEqualTo(204);
    assertThat(ids(listed(eric, KEEPS, ""))).isEmpty();
  }

  @Test
  void givenAPersonWithoutConversations_whenListed_thenEmptyAndNoKeyMade() {
    // Arrange: nora asks no other test of this class
    String nora = Tokens.forUser("nora", "password");

    // Act
    HttpResponse<String> response = get(nora, KEEPS, "", "");

    // Assert: the body exactly, as the pod relays it
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"conversations\":[],\"next_cursor\":null}");
    assertThat(purposes(subject(nora))).isEmpty();
  }

  @Test
  void givenThreePagesOfConversations_whenPaged_thenEachOnceInOrder() {
    // Arrange
    List<String> ids = fiveConversations();

    // Act
    JsonNode first = listed(eric, KEEPS, "&limit=2");
    JsonNode second = listed(eric, KEEPS, "&limit=2&cursor=" + nextCursor(first));
    JsonNode third = listed(eric, KEEPS, "&limit=2&cursor=" + nextCursor(second));

    // Assert: newest first, the last stored on top
    assertThat(ids(first)).containsExactly(ids.get(4), ids.get(3));
    assertThat(ids(second)).containsExactly(ids.get(2), ids.get(1));
    assertThat(ids(third)).containsExactly(ids.get(0));
    assertThat(third.get("next_cursor").isNull()).isTrue();
  }

  @Test
  void givenAConversationThatMovesBetweenPages_whenPaged_thenNoOtherIsRepeatedOrSkipped() {
    // Arrange: page one read, then the person asks again in the conversation last of page three
    List<String> ids = fiveConversations();
    JsonNode first = listed(eric, KEEPS, "&limit=2");
    store(eric, ids.get(0), "One more question", null, AT.plusSeconds(60));

    // Act
    List<String> later = pagedFrom(nextCursor(first), 2);

    // Assert: the moved one is on top of a list from the start, and no other is lost or shown twice
    assertThat(ids(first)).containsExactly(ids.get(4), ids.get(3));
    assertThat(later).containsExactly(ids.get(2), ids.get(1));
    assertThat(ids(listed(eric, KEEPS, "&limit=1"))).containsExactly(ids.get(0));
  }

  @Test
  void givenConversationsOfOneTime_whenPaged_thenByIdInByteOrderAndEachOnce() {
    // Arrange: four last exchanges at one time, the ids ordered one way by their bytes and another
    // by a language's rules, which the database's own collation may follow: a cursor compared
    // otherwise than the list is ordered would repeat some and skip others
    for (String id : List.of("alpha-001", "Beta-0001", "_under-01", "Zeta-0001")) {
      store(eric, id, QUESTION, null, AT);
    }
    db.sql("UPDATE conversations SET last_exchange_at = ? WHERE space = ?")
        .params(OffsetDateTime.parse("2026-12-03T10:16:05.441123Z"), space)
        .update();

    // Act
    List<String> paged = pagedFrom(null, 1);

    // Assert: descending, by byte
    assertThat(paged).containsExactly("alpha-001", "_under-01", "Zeta-0001", "Beta-0001");
  }

  // The read

  @Test
  void givenAConversation_whenRead_thenItsExchangesOldestFirstWithTheirAnswers() {
    // Arrange
    String second = "{\"answer\":\"Six, for a manager.\",\"dont_know\":false,\"sources\":[]}";
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);
    store(eric, CONVERSATION, "And for a manager?", second, AT.plusSeconds(5));

    // Act
    HttpResponse<String> response = get(eric, KEEPS, "/" + CONVERSATION, "");

    // Assert: the stored document itself, embedded as it was written
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/json"));
    JsonNode read = JSON.readTree(response.body());
    assertThat(read.propertyNames()).containsExactly("id", "exchanges", "next_cursor");
    assertThat(read.path("id").asString()).isEqualTo(CONVERSATION);
    assertThat(read.get("next_cursor").isNull()).isTrue();
    assertThat(read.path("exchanges")).hasSize(2);
    JsonNode one = read.path("exchanges").get(0);
    assertThat(one.propertyNames())
        .containsExactly(
            "position", "at", "version", "trace_id", "unreadable", "question", "answer");
    assertThat(one.path("position").asLong()).isEqualTo(1);
    assertThat(one.path("at").asString()).isEqualTo(AT.toString());
    assertThat(one.path("version").asString()).isEqualTo("v1");
    assertThat(one.path("trace_id").asString()).isEqualTo(TRACE_ID);
    assertThat(one.path("unreadable").asBoolean()).isFalse();
    assertThat(one.path("question").asString()).isEqualTo(QUESTION);
    assertThat(one.get("answer")).isEqualTo(JSON.readTree(ANSWER));
    JsonNode two = read.path("exchanges").get(1);
    assertThat(two.path("position").asLong()).isEqualTo(2);
    assertThat(two.path("at").asString()).isEqualTo(AT.plusSeconds(5).toString());
    assertThat(two.path("question").asString()).isEqualTo("And for a manager?");
    assertThat(response.body())
        .contains("\"answer\":" + ANSWER + "}")
        .contains("\"answer\":" + second + "}");
  }

  @Test
  void givenAnExchangeWhoseAnswerWasNotKept_whenRead_thenItsAnswerIsNull() {
    // Arrange
    store(eric, CONVERSATION, QUESTION, null, AT);

    // Act
    JsonNode read = read(eric, KEEPS, CONVERSATION, "");

    // Assert
    JsonNode exchange = read.path("exchanges").get(0);
    assertThat(exchange.path("unreadable").asBoolean()).isFalse();
    assertThat(exchange.path("question").asString()).isEqualTo(QUESTION);
    assertThat(exchange.has("answer")).isTrue();
    assertThat(exchange.get("answer").isNull()).isTrue();
  }

  @Test
  void givenManyExchanges_whenReadInPages_thenOldestFirstAndEachOnce() {
    // Arrange
    for (int i = 1; i <= 7; i++) {
      store(eric, CONVERSATION, "question " + i, ANSWER, AT.plusSeconds(i));
    }

    // Act
    JsonNode first = read(eric, KEEPS, CONVERSATION, "&limit=3");
    JsonNode second = read(eric, KEEPS, CONVERSATION, "&limit=3&cursor=" + nextCursor(first));
    JsonNode third = read(eric, KEEPS, CONVERSATION, "&limit=3&cursor=" + nextCursor(second));

    // Assert: a read's cursor is the last position it returned
    assertThat(positions(first)).containsExactly(1L, 2L, 3L);
    assertThat(nextCursor(first)).isEqualTo("3");
    assertThat(positions(second)).containsExactly(4L, 5L, 6L);
    assertThat(nextCursor(second)).isEqualTo("6");
    assertThat(positions(third)).containsExactly(7L);
    assertThat(third.get("next_cursor").isNull()).isTrue();
    assertThat(third.path("exchanges").get(0).path("question").asString()).isEqualTo("question 7");
  }

  @Test
  void givenACursorPastTheLastExchange_whenRead_thenNoExchanges() {
    // Arrange
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);

    // Act
    JsonNode read = read(eric, KEEPS, CONVERSATION, "&cursor=1");

    // Assert
    assertThat(read.path("exchanges")).isEmpty();
    assertThat(read.get("next_cursor").isNull()).isTrue();
  }

  // Whose, and where

  @Test
  void givenAnotherPersonsConversation_whenListedReadOrDeleted_thenNoneOfIt() {
    // Arrange
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);
    store(ivy, OTHER, "Where is the canteen?", null, AT);
    long erics = exchanges(eric);

    // Act
    JsonNode listed = listed(ivy, KEEPS, "");
    HttpResponse<String> read = get(ivy, KEEPS, "/" + CONVERSATION, "");
    HttpResponse<String> deleted = delete(ivy, KEEPS, "/" + CONVERSATION);
    HttpResponse<String> deletedAll = delete(ivy, KEEPS, "");

    // Assert
    assertThat(ids(listed)).containsExactly(OTHER);
    assertThat(read.statusCode()).as(read.body()).isEqualTo(404);
    assertThat(detail(read)).isEqualTo("no such conversation");
    assertNoText(read);
    assertThat(deleted.statusCode()).as(deleted.body()).isEqualTo(404);
    assertNoText(deleted);
    assertThat(deletedAll.statusCode()).as(deletedAll.body()).isEqualTo(204);
    assertThat(exchanges(eric)).isEqualTo(erics).isEqualTo(1);
    assertThat(exchanges(ivy)).isZero();
    assertThat(ids(listed(eric, KEEPS, ""))).containsExactly(CONVERSATION);
  }

  @Test
  void givenAnotherAirlocksConversation_whenListedOrRead_thenNoneOfIt() {
    // Arrange: the same id in both airlocks, and one id in the first alone
    store(eric, KEEPS, "v1", CONVERSATION, "Asked in the first airlock", null, AT);
    store(eric, KEEPS_TOO, "v1", CONVERSATION, "Asked in the second airlock", null, AT);
    store(eric, KEEPS, "v1", OTHER, QUESTION, ANSWER, AT.plusSeconds(1));

    // Act
    JsonNode inFirst = listed(eric, KEEPS, "");
    JsonNode inSecond = listed(eric, KEEPS_TOO, "");
    JsonNode readInSecond = read(eric, KEEPS_TOO, CONVERSATION, "");
    HttpResponse<String> otherInSecond = get(eric, KEEPS_TOO, "/" + OTHER, "");

    // Assert
    assertThat(ids(inFirst)).containsExactly(OTHER, CONVERSATION);
    assertThat(inFirst.path("conversations").get(1).path("title").asString())
        .isEqualTo("Asked in the first airlock");
    assertThat(ids(inSecond)).containsExactly(CONVERSATION);
    assertThat(inSecond.path("conversations").get(0).path("title").asString())
        .isEqualTo("Asked in the second airlock");
    assertThat(readInSecond.path("exchanges")).hasSize(1);
    assertThat(readInSecond.path("exchanges").get(0).path("question").asString())
        .isEqualTo("Asked in the second airlock");
    assertThat(otherInSecond.statusCode()).as(otherInSecond.body()).isEqualTo(404);
    assertNoText(otherInSecond);
  }

  @Test
  void givenAnyVersionsToken_whenListed_thenTheSameConversations() {
    // Arrange: one conversation carried on by v2 after v1, another of v2 alone
    store(eric, KEEPS, "v1", CONVERSATION, QUESTION, ANSWER, AT);
    store(eric, KEEPS, "v2", CONVERSATION, "And for a manager?", null, AT.plusSeconds(1));
    store(eric, KEEPS, "v2", OTHER, "Where is the canteen?", null, AT.plusSeconds(2));

    // Act
    HttpResponse<String> byV1 = get(eric, KEEPS, "v1", "", "");
    HttpResponse<String> byV2 = get(eric, KEEPS, "v2", "", "");
    HttpResponse<String> readByV2 = get(eric, KEEPS, "v2", "/" + CONVERSATION, "");

    // Assert
    assertThat(byV1.statusCode()).as(byV1.body()).isEqualTo(200);
    assertThat(byV2.statusCode()).as(byV2.body()).isEqualTo(200);
    assertThat(byV2.body()).isEqualTo(byV1.body());
    assertThat(ids(JSON.readTree(byV1.body()))).containsExactly(OTHER, CONVERSATION);
    assertThat(readByV2.statusCode()).as(readByV2.body()).isEqualTo(200);
    assertThat(strings(JSON.readTree(readByV2.body()).path("exchanges"), "version"))
        .containsExactly("v1", "v2");
  }

  // What does not open

  @Test
  void givenAMemoryKeyThatNoLongerOpens_whenListedAndRead_thenUnreadableAndTheKeyKept() {
    // Arrange: leo asks no other test of this class, so no key of his is in memory; his memory key
    // and two exchanges as a backend on another master key kept them
    String leo = Tokens.forUser("leo", "password");
    String staleKey = keptByAnotherMasterKey(subject(leo), CONVERSATION, CONVERSATION);
    double before = unreadable();
    double replacedBefore = replaced();

    // Act
    HttpResponse<String> listed = get(leo, KEEPS, "", "");
    HttpResponse<String> read = get(leo, KEEPS, "/" + CONVERSATION, "");

    // Assert: 200 both, and each text counted once: the title, then each exchange
    assertThat(listed.statusCode()).as(listed.body()).isEqualTo(200);
    JsonNode summary = JSON.readTree(listed.body()).path("conversations").get(0);
    assertThat(summary.path("id").asString()).isEqualTo(CONVERSATION);
    assertThat(summary.has("title")).isTrue();
    assertThat(summary.get("title").isNull()).isTrue();
    assertThat(summary.path("exchanges").asInt()).isEqualTo(2);
    assertThat(read.statusCode()).as(read.body()).isEqualTo(200);
    JsonNode exchanges = JSON.readTree(read.body()).path("exchanges");
    assertThat(exchanges).hasSize(2);
    for (JsonNode exchange : exchanges) {
      assertThat(exchange.path("unreadable").asBoolean()).isTrue();
      assertThat(exchange.get("question").isNull()).isTrue();
      assertThat(exchange.get("answer").isNull()).isTrue();
      assertThat(exchange.path("version").asString()).isEqualTo("v1");
    }
    assertThat(unreadable()).isEqualTo(before + 3);
    assertNoText(listed);
    assertNoText(read);
    // reading is no question asked: the key stays for leo's next question to replace (plan D's
    // decision 2), and a backend on a wrong master key loses no one's conversations to a reader
    assertThat(personKeys.find(subject(leo), KeyPurpose.MEMORY).orElseThrow().keyId())
        .isEqualTo(staleKey);
    assertThat(replaced()).isEqualTo(replacedBefore);
  }

  @Test
  void givenAnAnswerThatDoesNotOpen_whenRead_thenThatExchangeAloneIsUnreadable() {
    // Arrange: one byte of the second answer's ciphertext flipped at rest
    store(eric, CONVERSATION, "first", ANSWER, AT);
    store(eric, CONVERSATION, "second", ANSWER, AT.plusSeconds(1));
    store(eric, CONVERSATION, "third", ANSWER, AT.plusSeconds(2));
    db.sql(
            "UPDATE conversation_exchanges e SET answer = set_byte(e.answer, 20,"
                + " get_byte(e.answer, 20) # 1) FROM conversations c"
                + " WHERE c.id = e.conversation AND c.space = ? AND e.position = 2")
        .param(space)
        .update();
    double before = unreadable();

    // Act
    JsonNode read = read(eric, KEEPS, CONVERSATION, "");

    // Assert
    JsonNode exchanges = read.path("exchanges");
    assertThat(strings(exchanges, "question")).containsExactly("first", null, "third");
    assertThat(exchanges.get(0).path("unreadable").asBoolean()).isFalse();
    assertThat(exchanges.get(0).get("answer")).isEqualTo(JSON.readTree(ANSWER));
    assertThat(exchanges.get(1).path("unreadable").asBoolean()).isTrue();
    assertThat(exchanges.get(1).get("question").isNull()).isTrue();
    assertThat(exchanges.get(1).get("answer").isNull()).isTrue();
    assertThat(exchanges.get(2).path("unreadable").asBoolean()).isFalse();
    assertThat(exchanges.get(2).get("answer")).isEqualTo(JSON.readTree(ANSWER));
    assertThat(unreadable()).isEqualTo(before + 1);
  }

  /**
   * Each opens, and is not one JSON object: embedded as it stands, it would make the read no JSON,
   * or another document than the one stored.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "[1,2]",
        "\"Three months.\"",
        "{\"answer\":\"Three months.\"} {}",
        "{\"answer\":\"Three months.\",\"answer\":\"Six.\"}",
        "{\"answer\":\"Three months.\""
      })
  void givenAnAnswerThatOpensToNoJsonObject_whenRead_thenThatExchangeIsUnreadable(String text) {
    // Arrange: the stored answer sealed again, at its own place under the person's key
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);
    String subject = subject(eric);
    SecretKey key = memoryKeys.of(subject).key();
    Address address = new Address(space, airlock(KEEPS), CONVERSATION, 1, subject);
    db.sql(
            "UPDATE conversation_exchanges e SET answer = ? FROM conversations c"
                + " WHERE c.id = e.conversation AND c.space = ? AND e.position = 1")
        .params(ConversationSeal.seal(key, address, Part.ANSWER, utf8(text)), space)
        .update();
    double before = unreadable();

    // Act
    HttpResponse<String> response = get(eric, KEEPS, "/" + CONVERSATION, "");

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode exchange = JSON.readTree(response.body()).path("exchanges").get(0);
    assertThat(exchange.path("unreadable").asBoolean()).isTrue();
    assertThat(exchange.get("question").isNull()).isTrue();
    assertThat(exchange.get("answer").isNull()).isTrue();
    assertThat(unreadable()).isEqualTo(before + 1);
  }

  // Deletion

  @Test
  void givenAConversation_whenDeleted_then204AndGone() {
    // Arrange
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);
    store(eric, CONVERSATION, "And for a manager?", null, AT.plusSeconds(1));
    store(eric, OTHER, "Where is the canteen?", null, AT.plusSeconds(2));

    // Act
    HttpResponse<String> deleted = delete(eric, KEEPS, "/" + CONVERSATION);
    HttpResponse<String> again = delete(eric, KEEPS, "/" + CONVERSATION);

    // Assert: its exchanges with it, the other conversation untouched
    assertThat(deleted.statusCode()).as(deleted.body()).isEqualTo(204);
    assertThat(deleted.body()).isEmpty();
    assertThat(exchanges(eric)).isEqualTo(1);
    assertThat(ids(listed(eric, KEEPS, ""))).containsExactly(OTHER);
    assertThat(again.statusCode()).as(again.body()).isEqualTo(404);
    assertThat(detail(again)).isEqualTo("no such conversation");
  }

  @Test
  void givenConversations_whenAllAreDeleted_then204AndNoneLeftAndNoRecord() {
    // Arrange
    store(eric, KEEPS, "v1", CONVERSATION, QUESTION, ANSWER, AT);
    store(eric, KEEPS, "v1", OTHER, "Where is the canteen?", null, AT.plusSeconds(1));
    store(eric, KEEPS_TOO, "v1", CONVERSATION, "Asked in the second airlock", null, AT);
    store(ivy, KEEPS, "v1", CONVERSATION, "Asked by another person", null, AT);
    long events = events();

    // Act
    HttpResponse<String> deleted = delete(eric, KEEPS, "");
    HttpResponse<String> again = delete(eric, KEEPS, "");

    // Assert: conversation_events records an admin's erasures alone
    assertThat(deleted.statusCode()).as(deleted.body()).isEqualTo(204);
    assertThat(ids(listed(eric, KEEPS, ""))).isEmpty();
    assertThat(ids(listed(eric, KEEPS_TOO, ""))).containsExactly(CONVERSATION);
    assertThat(ids(listed(ivy, KEEPS, ""))).containsExactly(CONVERSATION);
    assertThat(events()).isEqualTo(events);
    assertThat(again.statusCode()).as(again.body()).isEqualTo(204);
  }

  // The checks, in their order

  /** One request of the pod's, made in the test's own space. */
  @FunctionalInterface
  interface Call {
    HttpResponse<String> made(ConversationHistoryIntegrationTest test);
  }

  static Stream<Arguments> failingRequests() {
    return Stream.of(
        failing(
            "no Authorization",
            401,
            "an ingest token is required",
            t -> t.pod.history("GET", null, t.eric, t.path(KEEPS, "") + "?version=v1")),
        failing(
            "no version",
            400,
            "version",
            t -> t.pod.history("GET", t.token(KEEPS, "v1"), t.eric, t.path(KEEPS, ""))),
        failing(
            "a blank version",
            400,
            "version",
            t ->
                t.pod.history(
                    "GET", t.token(KEEPS, "v1"), t.eric, t.path(KEEPS, "") + "?version=%20")),
        failing("limit 0", 400, "limit", t -> t.get(t.eric, KEEPS, "", "&limit=0")),
        failing("limit 101", 400, "limit", t -> t.get(t.eric, KEEPS, "", "&limit=101")),
        failing("limit abc", 400, "limit", t -> t.get(t.eric, KEEPS, "", "&limit=abc")),
        failing("limit 010", 400, "limit", t -> t.get(t.eric, KEEPS, "", "&limit=010")),
        failing("an empty limit", 400, "limit", t -> t.get(t.eric, KEEPS, "", "&limit=")),
        failing(
            "limit 0 on a read",
            400,
            "limit",
            t -> t.get(t.eric, KEEPS, "/" + CONVERSATION, "&limit=0")),
        failing("a cursor @@", 400, "cursor", t -> t.get(t.eric, KEEPS, "", "&cursor=@@")),
        failing(
            "a cursor that is base64url of no cursor's form",
            400,
            "cursor",
            t -> t.get(t.eric, KEEPS, "", "&cursor=" + base64url("not-a-cursor"))),
        failing(
            "a cursor that is no base64url",
            400,
            "cursor",
            t -> t.get(t.eric, KEEPS, "", "&cursor=A")),
        failing(
            "a cursor of a time no database holds",
            400,
            "cursor",
            t ->
                t.get(
                    t.eric,
                    KEEPS,
                    "",
                    "&cursor=" + base64url("999999999999999999." + CONVERSATION))),
        failing(
            "a read's cursor that is no position",
            400,
            "cursor",
            t -> t.get(t.eric, KEEPS, "/" + CONVERSATION, "&cursor=abc")),
        failing(
            "a read's cursor 0",
            400,
            "cursor",
            t -> t.get(t.eric, KEEPS, "/" + CONVERSATION, "&cursor=0")),
        failing("the id short", 400, "id", t -> t.get(t.eric, KEEPS, "/short", "")),
        failing("the id short, deleted", 400, "id", t -> t.delete(t.eric, KEEPS, "/short")),
        failing(
            "an id of 65 characters",
            400,
            "id",
            t -> t.get(t.eric, KEEPS, "/" + "c".repeat(65), "")),
        failing(
            "v2's token for version=v1",
            403,
            "forbidden",
            t ->
                t.pod.history(
                    "GET", t.token(KEEPS, "v2"), t.eric, t.path(KEEPS, "") + "?version=v1")),
        failing(
            "another airlock's token",
            403,
            "forbidden",
            t ->
                t.pod.history(
                    "GET", t.token(KEEPS_TOO, "v1"), t.eric, t.path(KEEPS, "") + "?version=v1")),
        failing(
            "the airlock that keeps none",
            409,
            "the airlock keeps no conversations",
            t -> t.get(t.eric, KEEPS_NONE, "", "")),
        failing(
            "an airlock that does not exist, under a token derived for it",
            409,
            "the airlock keeps no conversations",
            t -> t.get(t.eric, "no-such-airlock", "", "")),
        failing(
            "no AIsolate-User-Token", 401, "user token refused", t -> t.get(null, KEEPS, "", "")),
        failing(
            "an operator's token", 401, "user token refused", t -> t.get(t.admin, KEEPS, "", "")),
        failing("not.a.token", 401, "user token refused", t -> t.get("not.a.token", KEEPS, "", "")),
        failing(
            "ivy reading an id only eric has",
            404,
            "no such conversation",
            t -> t.get(t.ivy, KEEPS, "/" + CONVERSATION, "")));
  }

  @ParameterizedTest
  @MethodSource("failingRequests")
  void givenAHistoryRequestThatFails_whenAnswered_thenItsStatusAndNoText(
      Call call, int status, String detail) {
    // Arrange: the conversation every failing request names holds a question and its answer
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);

    // Act
    HttpResponse<String> response = call.made(this);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    assertThat(detail(response)).isEqualTo(detail);
    assertNoText(response);
    assertThat(exchanges(eric)).isEqualTo(1);
  }

  static Stream<Arguments> twoFailingChecks() {
    return Stream.of(
        failing(
            "no Authorization, and limit 0: check 1",
            401,
            "an ingest token is required",
            t -> t.pod.history("GET", null, t.eric, t.path(KEEPS, "") + "?version=v1&limit=0")),
        failing(
            "no version, and limit 0: the version first",
            400,
            "version",
            t ->
                t.pod.history("GET", t.token(KEEPS, "v1"), t.eric, t.path(KEEPS, "") + "?limit=0")),
        failing(
            "limit 0 and a cursor @@: the limit first",
            400,
            "limit",
            t -> t.get(t.eric, KEEPS, "", "&limit=0&cursor=@@")),
        failing(
            "a cursor @@ and the id short: the cursor first",
            400,
            "cursor",
            t -> t.get(t.eric, KEEPS, "/short", "&cursor=@@")),
        failing(
            "the id short under another version's token: check 2",
            400,
            "id",
            t ->
                t.pod.history(
                    "GET", t.token(KEEPS, "v2"), t.eric, t.path(KEEPS, "/short") + "?version=v1")),
        failing(
            "a wrong ingest token on the airlock that keeps none: check 3",
            403,
            "forbidden",
            t ->
                t.pod.history(
                    "GET", t.token(KEEPS, "v1"), t.eric, t.path(KEEPS_NONE, "") + "?version=v1")),
        failing(
            "a refused person's token on the airlock that keeps none: check 4",
            409,
            "the airlock keeps no conversations",
            t -> t.get("not.a.token", KEEPS_NONE, "", "")),
        failing(
            "a refused person's token for an id no one has: check 5",
            401,
            "user token refused",
            t -> t.get("not.a.token", KEEPS, "/no-such-conversation", "")));
  }

  @ParameterizedTest
  @MethodSource("twoFailingChecks")
  void givenTwoFailingChecks_whenAsked_thenTheEarlierAnswers(Call call, int status, String detail) {
    // Arrange
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);

    // Act
    HttpResponse<String> response = call.made(this);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    assertThat(detail(response)).isEqualTo(detail);
    assertNoText(response);
  }

  @Test
  void givenTheKeyServiceIsDown_whenAPersonWithConversationsLists_then503(CapturedOutput output) {
    // Arrange: jasmine asks no other test of this class, so no key of hers is in memory
    String jasmine = Tokens.forUser("jasmine", "password");
    String subject = subject(jasmine);
    keptByAnotherMasterKey(subject, CONVERSATION, OTHER);
    KeyServiceThatGoesDown.DOWN.set(true);

    // Act
    HttpResponse<String> listed = get(jasmine, KEEPS, "", "");
    HttpResponse<String> read = get(jasmine, KEEPS, "/" + CONVERSATION, "");
    HttpResponse<String> deleted = delete(jasmine, KEEPS, "/" + CONVERSATION);
    HttpResponse<String> deletedAll = delete(jasmine, KEEPS, "");

    // Assert: deletion needs no key; the warning names the airlock, never whose or which
    assertThat(listed.statusCode()).as(listed.body()).isEqualTo(503);
    assertThat(detail(listed)).isEqualTo("key service unavailable");
    assertThat(read.statusCode()).as(read.body()).isEqualTo(503);
    assertThat(deleted.statusCode()).as(deleted.body()).isEqualTo(204);
    assertThat(deletedAll.statusCode()).as(deletedAll.body()).isEqualTo(204);
    assertThat(exchanges(jasmine)).isZero();
    assertThat(output.getAll())
        .contains("conversation of " + space + "/" + airlock(KEEPS) + " not served")
        .doesNotContain(subject)
        .doesNotContain(CONVERSATION);
  }

  @Test
  void givenKeepSwitchedOff_whenListed_then409() {
    // Arrange
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);
    pod.keep(admin, space, airlock(KEEPS), false);

    // Act
    HttpResponse<String> response = get(eric, KEEPS, "", "");

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(409);
    assertThat(detail(response)).isEqualTo("the airlock keeps no conversations");
    assertNoText(response);
  }

  // The port and the caches

  @Test
  void givenAnyHistoryAnswer_whenRead_thenNoStore() {
    // Arrange
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);

    // Act
    List<HttpResponse<String>> answers =
        List.of(
            get(eric, KEEPS, "", ""),
            get(eric, KEEPS, "/" + CONVERSATION, ""),
            get(ivy, KEEPS, "/" + CONVERSATION, ""),
            get(eric, KEEPS, "", "&limit=0"),
            get("not.a.token", KEEPS, "", ""),
            delete(eric, KEEPS, "/" + CONVERSATION),
            delete(eric, KEEPS, ""));

    // Assert
    assertThat(answers)
        .extracting(HttpResponse::statusCode)
        .containsExactly(200, 200, 404, 400, 401, 204, 204);
    for (HttpResponse<String> answer : answers) {
      assertThat(answer.headers().allValues("Cache-Control"))
          .as("%d", answer.statusCode())
          .containsExactly("no-store");
    }
  }

  @ParameterizedTest
  @CsvSource({
    "GET, '', false",
    "GET, /" + CONVERSATION + ", false",
    "DELETE, /" + CONVERSATION + ", false",
    "DELETE, '', false",
    // what the handlers' mapping decodes to the list's path
    "GET, '', true"
  })
  void givenTheApiPort_whenTheHistoryPathsAreAsked_then404(
      String method, String below, boolean encoded) {
    // Arrange: an admin's token, which the API port takes
    store(eric, CONVERSATION, QUESTION, ANSWER, AT);
    String path = path(KEEPS, below) + "?version=v1";
    if (encoded) {
      path = path.replace("/v1/conversations/", "/v1/%63onversations/");
    }

    // Act
    HttpResponse<String> response = pod.api(method, admin, path, null);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
    assertNoText(response);
    assertThat(exchanges(eric)).isEqualTo(1);
  }

  // Helpers

  private static Arguments failing(String name, int status, String detail, Call call) {
    return arguments(named(name, call), status, detail);
  }

  /** The test's own airlock of that kind; any other name, one that does not exist. */
  private String airlock(String kind) {
    return kind + "-" + suffix;
  }

  /** The ingest token of the version of the test's own airlock of that kind. */
  private String token(String kind, String version) {
    return ConversationPod.ingestToken(space, airlock(kind), version);
  }

  /** The history's path of the airlock of that kind; below it "" or "/" and an id. */
  private String path(String kind, String below) {
    return "/v1/conversations/" + space + "/" + airlock(kind) + below;
  }

  /** A GET of v1, with its ingest token; the query's keys after version, each with its &. */
  private HttpResponse<String> get(String person, String kind, String below, String query) {
    return get(person, kind, "v1", below, query);
  }

  private HttpResponse<String> get(
      String person, String kind, String version, String below, String query) {
    return pod.history(
        "GET", token(kind, version), person, path(kind, below) + "?version=" + version + query);
  }

  private HttpResponse<String> delete(String person, String kind, String below) {
    return pod.history("DELETE", token(kind, "v1"), person, path(kind, below) + "?version=v1");
  }

  /** The list of v1 of the airlock of that kind, which must succeed. */
  private JsonNode listed(String person, String kind, String query) {
    HttpResponse<String> listed = get(person, kind, "", query);
    assertThat(listed.statusCode()).as(listed.body()).isEqualTo(200);
    return JSON.readTree(listed.body());
  }

  /** The read of v1 of the airlock of that kind, which must succeed. */
  private JsonNode read(String person, String kind, String id, String query) {
    HttpResponse<String> read = get(person, kind, "/" + id, query);
    assertThat(read.statusCode()).as(read.body()).isEqualTo(200);
    return JSON.readTree(read.body());
  }

  /** In v1 of the airlock that keeps; conversation null for none named, answer null for none. */
  private void store(
      String person, String conversation, String question, String answer, Instant at) {
    store(person, KEEPS, "v1", conversation, question, answer, at);
  }

  private void store(
      String person,
      String kind,
      String version,
      String conversation,
      String question,
      String answer,
      Instant at) {
    pod.store(
        token(kind, version),
        person,
        openBody(space, airlock(kind), version, conversation),
        at,
        question,
        answer);
  }

  /**
   * The ids of eric's list in the airlock that keeps, page after page from that cursor (null for
   * the first page) to the last.
   */
  private List<String> pagedFrom(String cursor, int limit) {
    List<String> ids = new ArrayList<>();
    String next = cursor;
    do {
      JsonNode page =
          listed(eric, KEEPS, "&limit=" + limit + (next == null ? "" : "&cursor=" + next));
      ids.addAll(ids(page));
      next = page.get("next_cursor").isNull() ? null : nextCursor(page);
    } while (next != null);
    return ids;
  }

  /** Five conversations of eric's in the airlock that keeps, one exchange each, oldest first. */
  private List<String> fiveConversations() {
    List<String> ids = IntStream.rangeClosed(1, 5).mapToObj(i -> "conversation-" + i).toList();
    for (int i = 0; i < ids.size(); i++) {
      store(eric, ids.get(i), "question " + i, null, AT.plusSeconds(i));
    }
    return ids;
  }

  /**
   * The person's memory key as a backend on {@link #ANOTHER_MASTER_KEY} made it, which this one's
   * key service says does not open, and under it, in the airlock that keeps, one exchange of {@link
   * #QUESTION} and {@link #ANSWER} in each conversation named, as that backend stored them: a
   * conversation named twice has two. Answers the key's id.
   */
  private String keptByAnotherMasterKey(String subject, String... conversationIds) {
    SecretKeyService elsewhere = new SecretKeyService(ANOTHER_MASTER_KEY, false);
    CreatedKey made = elsewhere.createDataKey(subject, KeyPurpose.MEMORY);
    String keyId = "pk_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    personKeys.insertIfAbsent(keyId, subject, KeyPurpose.MEMORY, made, SecretKeyService.PROVIDER);
    SecretKey key =
        new SecretKeySpec(
            elsewhere.unwrap(subject, KeyPurpose.MEMORY, made.wrappedKey(), made.masterKeyRef()),
            "AES");
    for (int i = 0; i < conversationIds.length; i++) {
      Instant at = AT.plusSeconds(i);
      String conversation = conversationIds[i];
      transactions.executeWithoutResult(status -> {
        Slot slot = conversations.take(space, airlock(KEEPS), subject, conversation, keyId);
        Address address =
            new Address(space, airlock(KEEPS), conversation, slot.position(), subject);
        conversations.insert(
            slot,
            at,
            "v1",
            TRACE_ID,
            UUID.randomUUID().toString(),
            ConversationSeal.seal(key, address, Part.QUESTION, utf8(QUESTION)),
            ConversationSeal.seal(key, address, Part.ANSWER, utf8(ANSWER)));
      });
    }
    return keyId;
  }

  /** A column of eric's conversation of that id in the airlock that keeps. */
  private Instant stored(String id, String column) {
    return db.sql(
            "SELECT "
                + column
                + " FROM conversations WHERE space = ? AND airlock = ? AND conversation_id = ?")
        .params(space, airlock(KEEPS), id)
        .query((rs, n) -> rs.getObject(1, OffsetDateTime.class).toInstant())
        .single();
  }

  private static List<String> ids(JsonNode listed) {
    return strings(listed.path("conversations"), "id");
  }

  /** That key of each object of the array, null where it is null. */
  private static List<String> strings(JsonNode array, String key) {
    List<String> values = new ArrayList<>();
    array.forEach(
        object -> values.add(object.get(key).isNull() ? null : object.get(key).asString()));
    return values;
  }

  private static List<Long> positions(JsonNode read) {
    List<Long> positions = new ArrayList<>();
    read.path("exchanges").forEach(exchange -> positions.add(exchange.path("position").asLong()));
    return positions;
  }

  private static String nextCursor(JsonNode page) {
    JsonNode cursor = page.get("next_cursor");
    assertThat(cursor.isString()).as("next_cursor of %s", page).isTrue();
    return cursor.asString();
  }

  private static String base64url(String text) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(utf8(text));
  }

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static String detail(HttpResponse<String> response) {
    return JSON.readTree(response.body()).path("detail").asString();
  }

  private static void assertNoText(HttpResponse<String> response) {
    assertThat(response.body()).doesNotContain(MARKERS);
  }

  /** The person's exchanges in the test's space, whatever the airlock. */
  private long exchanges(String person) {
    return db.sql(
            "SELECT count(*) FROM conversation_exchanges e JOIN conversations c"
                + " ON c.id = e.conversation WHERE c.space = ? AND c.subject = ?")
        .params(space, subject(person))
        .query(Long.class)
        .single();
  }

  private long events() {
    return db.sql("SELECT count(*) FROM conversation_events").query(Long.class).single();
  }

  private List<String> purposes(String subject) {
    return db.sql("SELECT purpose FROM person_keys WHERE subject = ? ORDER BY purpose")
        .param(subject)
        .query(String.class)
        .list();
  }

  private double unreadable() {
    return meters.get("aisolate.conversations.unreadable").counter().count();
  }

  private double replaced() {
    return meters.get("aisolate.conversations.keys.replaced").counter().count();
  }
}
