package com.reportix.aisolate.backend.domain.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.SealedQuestion;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.Slot;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionOperations;

@SpringBootTest(classes = BackendApplication.class)
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=aisolate_conversations")
class ConversationRepositoryIntegrationTest {

  private static final String SPACE = "hr-space";
  private static final String AIRLOCK = "hr-contracts";
  private static final String ANOTHER_AIRLOCK = "hr-policies";
  private static final String KEY_ID = "pk_0123456789abcdef";
  private static final Instant AT = Instant.parse("2026-12-03T10:15:30.123Z");

  @Autowired ConversationRepository repository;
  @Autowired JdbcClient db;
  @Autowired TransactionOperations transactions;

  /** A person of the test's own: the class's rows meet in one airlock. */
  private static String subject() {
    return "s-" + UUID.randomUUID();
  }

  private static String conversationId() {
    return UUID.randomUUID().toString();
  }

  private static String ticket() {
    return UUID.randomUUID().toString().replace("-", "");
  }

  /**
   * What the table takes for a sealed question: any bytes longer than a nonce and a tag. The
   * repository opens nothing, so they need not be a sealed text; the first tells one exchange's
   * from another's.
   */
  private static byte[] sealed(long marker) {
    byte[] bytes = new byte[29];
    bytes[0] = (byte) marker;
    return bytes;
  }

  private static Instant at(long position) {
    return AT.plusSeconds(position);
  }

  /** One exchange stored as an append stores it: its slot and its row in one transaction. */
  private Slot append(String airlock, String subject, String conversationId) {
    return transactions.execute(s -> {
      Slot slot = repository.take(SPACE, airlock, subject, conversationId, KEY_ID);
      repository.insert(
          slot, at(slot.position()), "v1", null, ticket(), sealed(slot.position()), null);
      return slot;
    });
  }

  /** As many exchanges, in one conversation; answers its row. */
  private long conversationOf(int exchanges, String subject, String conversationId) {
    return Stream.generate(() -> append(AIRLOCK, subject, conversationId))
        .limit(exchanges)
        .toList()
        .get(0)
        .conversation();
  }

  /** Moves the conversation's last exchange that many days back, by the backend's clock. */
  private long idleFor(int days, long conversation) {
    db.sql(
            "UPDATE conversations SET last_exchange_at = now() - make_interval(days => ?)"
                + " WHERE id = ?")
        .params(days, conversation)
        .update();
    return conversation;
  }

  private long nextPosition(long conversation) {
    return db.sql("SELECT next_position FROM conversations WHERE id = ?")
        .param(conversation)
        .query(Long.class)
        .single();
  }

  private List<Long> positionsOf(long conversation) {
    return db.sql("SELECT position FROM conversation_exchanges WHERE conversation = ? ORDER BY 1")
        .param(conversation)
        .query(Long.class)
        .list();
  }

  private List<Long> conversationsOf(String subject) {
    return db.sql("SELECT id FROM conversations WHERE subject = ? ORDER BY 1")
        .param(subject)
        .query(Long.class)
        .list();
  }

  private boolean exists(long conversation) {
    return db.sql("SELECT count(*) FROM conversations WHERE id = ?")
            .param(conversation)
            .query(Long.class)
            .single()
        == 1;
  }

  // Positions

  @Test
  void givenThreeExchanges_whenTaken_thenPositionsOneTwoThree() {
    // Arrange
    String subject = subject();
    String id = conversationId();

    // Act
    List<Slot> slots = Stream.generate(() -> append(AIRLOCK, subject, id)).limit(3).toList();

    // Assert: in one row, whose next position is the fourth
    assertThat(slots).extracting(Slot::position).containsExactly(1L, 2L, 3L);
    assertThat(slots).extracting(Slot::conversation).containsOnly(slots.get(0).conversation());
    assertThat(nextPosition(slots.get(0).conversation())).isEqualTo(4);
  }

  @Test
  void givenOneIdForTwoPeople_whenTaken_thenTwoConversations() {
    // Arrange: one id, as two people's clients may name it, and one person's in two airlocks
    String id = conversationId();
    String person = subject();
    String another = subject();
    Slot first = append(AIRLOCK, person, id);

    // Act
    Slot ofAnotherPerson = append(AIRLOCK, another, id);
    Slot inAnotherAirlock = append(ANOTHER_AIRLOCK, person, id);

    // Assert: each starts at 1 in a row of its own, and is read with its own exchange alone
    List<Slot> slots = List.of(first, ofAnotherPerson, inAnotherAirlock);
    assertThat(slots).extracting(Slot::position).containsOnly(1L);
    assertThat(slots).extracting(Slot::conversation).doesNotHaveDuplicates();
    assertThat(repository.last(SPACE, AIRLOCK, person, id, 20)).hasSize(1);
    assertThat(repository.last(SPACE, AIRLOCK, another, id, 20)).hasSize(1);
    assertThat(repository.last(SPACE, ANOTHER_AIRLOCK, person, id, 20)).hasSize(1);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "0af7651916cd43dd8448eb211c80319c")
  void givenAnExchange_whenStored_thenItsRowHoldsWhatItWasGiven(String traceId) {
    // Arrange
    String subject = subject();
    String id = conversationId();
    String ticket = ticket();

    // Act
    Slot slot =
        transactions.execute(s -> {
          Slot taken = repository.take(SPACE, AIRLOCK, subject, id, KEY_ID);
          repository.insert(taken, AT, "v2", traceId, ticket, sealed(7), null);
          return taken;
        });

    // Assert
    Map<String, Object> row =
        db.sql(
                "SELECT at, version, trace_id, ticket, question"
                    + " FROM conversation_exchanges WHERE conversation = ? AND position = ?")
            .params(slot.conversation(), slot.position())
            .query()
            .singleRow();
    assertThat(((Timestamp) row.get("at")).toInstant()).isEqualTo(AT);
    assertThat(row.get("version")).isEqualTo("v2");
    assertThat(row.get("trace_id")).isEqualTo(traceId);
    assertThat(row.get("ticket")).isEqualTo(ticket);
    assertThat((byte[]) row.get("question")).isEqualTo(sealed(7));
  }

  static Stream<Arguments> answers() {
    return Stream.of(
        arguments(named("a sealed answer", sealed(8))),
        // too large to keep, or none: the question is kept all the same
        arguments(named("none", null)));
  }

  @ParameterizedTest
  @MethodSource("answers")
  void givenAnExchangeWithAnAnswer_whenInserted_thenBothColumnsHoldWhatWasGiven(byte[] answer) {
    // Arrange
    String subject = subject();
    String id = conversationId();

    // Act
    Slot slot =
        transactions.execute(s -> {
          Slot taken = repository.take(SPACE, AIRLOCK, subject, id, KEY_ID);
          repository.insert(taken, AT, "v1", null, ticket(), sealed(7), answer);
          return taken;
        });

    // Assert: each in its own column, neither taken for the other
    Map<String, Object> row =
        db.sql(
                "SELECT question, answer FROM conversation_exchanges"
                    + " WHERE conversation = ? AND position = ?")
            .params(slot.conversation(), slot.position())
            .query()
            .singleRow();
    assertThat((byte[]) row.get("question")).isEqualTo(sealed(7));
    assertThat((byte[]) row.get("answer")).isEqualTo(answer);
  }

  @Test
  void givenAnIdleConversation_whenTakenAgain_thenItsLastExchangeIsNow() {
    // Arrange: retention and the eviction of the idlest both read this time
    String subject = subject();
    String id = conversationId();
    long conversation = idleFor(31, append(AIRLOCK, subject, id).conversation());

    // Act
    append(AIRLOCK, subject, id);

    // Assert
    boolean now =
        db.sql(
                "SELECT last_exchange_at > now() - interval '1 minute'"
                    + " FROM conversations WHERE id = ?")
            .param(conversation)
            .query(Boolean.class)
            .single();
    assertThat(now).isTrue();
  }

  @Test
  void givenAConversationUnderOneKey_whenTakenUnderAnother_thenItNamesTheKeyInUse() {
    // Arrange: a memory key that no longer opens is replaced, and its conversations go on
    String subject = subject();
    String id = conversationId();
    long conversation = append(AIRLOCK, subject, id).conversation();
    String replacement = "pk_fedcba9876543210";

    // Act
    Slot slot = repository.take(SPACE, AIRLOCK, subject, id, replacement);

    // Assert: the same conversation, at its next position
    assertThat(slot).isEqualTo(new Slot(conversation, 2));
    assertThat(
            db.sql("SELECT key_id FROM conversations WHERE id = ?")
                .param(conversation)
                .query(String.class)
                .single())
        .isEqualTo(replacement);
  }

  // The bounds

  @Test
  void givenFiveExchangesAndABoundOfThree_whenTrimmed_thenTheNewestThreeStay() {
    // Arrange
    long conversation = conversationOf(5, subject(), conversationId());

    // Act
    int removed = repository.trim(conversation, 3);

    // Assert: and the next is the sixth, so no position is used twice
    assertThat(removed).isEqualTo(2);
    assertThat(positionsOf(conversation)).containsExactly(3L, 4L, 5L);
    assertThat(nextPosition(conversation)).isEqualTo(6);
  }

  @ParameterizedTest
  @ValueSource(ints = {5, 6, 200})
  void givenExchangesWithinTheBound_whenTrimmed_thenAllStay(int maxExchanges) {
    // Arrange: what nearly every append finds
    long conversation = conversationOf(5, subject(), conversationId());

    // Act
    int removed = repository.trim(conversation, maxExchanges);

    // Assert
    assertThat(removed).isZero();
    assertThat(positionsOf(conversation)).containsExactly(1L, 2L, 3L, 4L, 5L);
  }

  /** Five days: the third is then the idlest of the person's three, and stays all the same. */
  @ParameterizedTest
  @ValueSource(ints = {0, 5})
  void givenTwoConversationsAndABoundOfTwo_whenAThirdIsMade_thenTheIdlestGoes(int newestIdleDays) {
    // Arrange: another person's and another airlock's are idle longer than any of the person's
    String person = subject();
    long idlest = idleFor(3, conversationOf(2, person, conversationId()));
    long other = idleFor(2, conversationOf(2, person, conversationId()));
    long ofAnotherPerson = idleFor(9, append(AIRLOCK, subject(), conversationId()).conversation());
    long inAnotherAirlock =
        idleFor(9, append(ANOTHER_AIRLOCK, person, conversationId()).conversation());
    long newest = idleFor(newestIdleDays, append(AIRLOCK, person, conversationId()).conversation());

    // Act
    int evicted = repository.evictIdlest(SPACE, AIRLOCK, person, 2, newest);

    // Assert: one went, with its exchanges
    assertThat(evicted).isEqualTo(1);
    assertThat(exists(idlest)).isFalse();
    assertThat(positionsOf(idlest)).isEmpty();
    assertThat(List.of(other, ofAnotherPerson, inAnotherAirlock, newest)).allMatch(this::exists);
  }

  @Test
  void givenTwoConversationsAndABoundOfThree_whenAThirdIsMade_thenAllStay() {
    // Arrange: what nearly every new conversation finds
    String person = subject();
    idleFor(3, append(AIRLOCK, person, conversationId()).conversation());
    idleFor(2, append(AIRLOCK, person, conversationId()).conversation());
    long newest = append(AIRLOCK, person, conversationId()).conversation();

    // Act
    int evicted = repository.evictIdlest(SPACE, AIRLOCK, person, 3, newest);

    // Assert
    assertThat(evicted).isZero();
    assertThat(conversationsOf(person)).hasSize(3);
  }

  // What is recalled

  @Test
  void givenTwentyFiveExchanges_whenTheLastTwentyAreAsked_thenSixToTwentyFiveOldestFirst() {
    // Arrange
    String subject = subject();
    String id = conversationId();
    conversationOf(25, subject, id);

    // Act
    List<SealedQuestion> last = repository.last(SPACE, AIRLOCK, subject, id, 20);

    // Assert: each with its own time and its own bytes
    assertThat(last)
        .extracting(SealedQuestion::position)
        .containsExactlyElementsOf(LongStream.rangeClosed(6, 25).boxed().toList());
    assertThat(last)
        .allSatisfy(question -> {
          assertThat(question.at()).isEqualTo(at(question.position()));
          assertThat(question.question()).isEqualTo(sealed(question.position()));
        });
  }

  @Test
  void givenNoSuchConversation_whenAsked_thenNone() {
    // Arrange
    String subject = subject();

    // Act
    List<SealedQuestion> last = repository.last(SPACE, AIRLOCK, subject, conversationId(), 20);

    // Assert: and asking made no row
    assertThat(last).isEmpty();
    assertThat(conversationsOf(subject)).isEmpty();
  }

  // The ticket

  @Test
  void givenATicketThatStored_whenItStoresAgain_thenRefusedAndItsPositionIsKnown() {
    // Arrange
    String subject = subject();
    String id = conversationId();
    String ticket = ticket();
    Slot first =
        transactions.execute(s -> {
          Slot slot = repository.take(SPACE, AIRLOCK, subject, id, KEY_ID);
          repository.insert(slot, AT, "v1", null, ticket, sealed(1), null);
          return slot;
        });

    // Act: as an append does, the slot and the row in one transaction
    var again =
        assertThatThrownBy(() ->
            transactions.executeWithoutResult(s -> {
              Slot slot = repository.take(SPACE, AIRLOCK, subject, id, KEY_ID);
              repository.insert(slot, AT, "v1", null, ticket, sealed(2), null);
            }));

    // Assert: and the slot went back with the transaction, so the position was not spent
    again.isInstanceOf(DuplicateKeyException.class);
    assertThat(repository.positionOf(ticket)).contains(first.position());
    assertThat(positionsOf(first.conversation())).containsExactly(1L);
    assertThat(nextPosition(first.conversation())).isEqualTo(2);
  }

  @Test
  void givenATicketThatStoredNothing_whenItsPositionIsAsked_thenNone() {
    // Arrange
    String ticket = ticket();

    // Act
    var position = repository.positionOf(ticket);

    // Assert
    assertThat(position).isEmpty();
  }

  // The tables' own rules

  @Test
  void givenAConversation_whenDeleted_thenItsExchangesGo() {
    // Arrange
    long conversation = conversationOf(3, subject(), conversationId());

    // Act
    db.sql("DELETE FROM conversations WHERE id = ?").param(conversation).update();

    // Assert
    assertThat(positionsOf(conversation)).isEmpty();
  }

  @ParameterizedTest
  @MethodSource("idsThatAreNoConversationId")
  void givenAnIdThatIsNoConversationId_whenStored_thenRefused(String id) {
    // Arrange
    String subject = subject();

    // Act
    var stored = assertThatThrownBy(() -> repository.take(SPACE, AIRLOCK, subject, id, KEY_ID));

    // Assert: by the table's own check, whatever the caller checked before
    stored
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasStackTraceContaining("conversations_conversation_id_check");
    assertThat(conversationsOf(subject)).isEmpty();
  }

  /** Named: a test report would print the long one in full, and the newline as a line's end. */
  static Stream<Arguments> idsThatAreNoConversationId() {
    return Stream.of(
        arguments("short"),
        arguments("has space"),
        arguments(named("65 letters", "x".repeat(65))),
        arguments(named("an id and a newline", "abcdefgh\n")));
  }

  @ParameterizedTest
  @MethodSource("traceIdsThatAreNone")
  void givenATraceIdThatIsNoTraceId_whenStored_thenRefused(String traceId) {
    // Arrange
    String subject = subject();
    String id = conversationId();

    // Act
    var stored =
        assertThatThrownBy(() ->
            transactions.executeWithoutResult(s -> {
              Slot slot = repository.take(SPACE, AIRLOCK, subject, id, KEY_ID);
              repository.insert(slot, AT, "v1", traceId, ticket(), sealed(1), null);
            }));

    // Assert: by the table's own check, whatever the caller checked before; the column is kept in
    // clear, and free text there would be the one thing of an exchange stored readable
    stored
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasStackTraceContaining("conversation_exchanges_trace_id_check");
    assertThat(conversationsOf(subject)).isEmpty();
  }

  /** The audit line's trace id is 32 lowercase hexadecimal characters; what is stored is too. */
  static Stream<Arguments> traceIdsThatAreNone() {
    return Stream.of(
        arguments(named("31 characters", "0af7651916cd43dd8448eb211c80319")),
        arguments(named("upper case", "0AF7651916CD43DD8448EB211C80319C")),
        arguments(named("a sentence", "What is my notice period?")));
  }

  @ParameterizedTest
  @MethodSource("conversationIds")
  void givenAConversationId_whenStored_thenKept(String id) {
    // Arrange
    String subject = subject();

    // Act
    Slot slot = repository.take(SPACE, AIRLOCK, subject, id, KEY_ID);

    // Assert
    assertThat(slot.position()).isEqualTo(1);
    assertThat(
            db.sql("SELECT conversation_id FROM conversations WHERE id = ?")
                .param(slot.conversation())
                .query(String.class)
                .single())
        .isEqualTo(id);
  }

  /** The id of a request that names none, then the shortest and the longest a client may send. */
  static Stream<Arguments> conversationIds() {
    return Stream.of(
        arguments("default"),
        arguments("abcdEF_-"),
        arguments(named("64 letters", "x".repeat(64))));
  }

  /** What is asked of the tables for a person, by a subject and under a conversation id. */
  private interface Asked {
    void of(ConversationRepository repository, String subject, String conversationId);
  }

  @ParameterizedTest
  @MethodSource("askedForAPerson")
  void givenASubjectNoKeyIsFor_whenTheTablesAreAsked_thenRefusedBeforeAnyStatement(Asked asked) {
    // Arrange: the driver writes a lone surrogate as ?, which is this other person's subject
    String stem = subject();
    String id = conversationId();
    long ofThePersonItWouldReach = append(AIRLOCK, stem + "?", id).conversation();

    // Act
    var answered = assertThatThrownBy(() -> asked.of(repository, stem + "\uD800", id));

    // Assert: and that person's conversation is as it was
    answered.isInstanceOf(IllegalArgumentException.class);
    assertThat(positionsOf(ofThePersonItWouldReach)).containsExactly(1L);
    assertThat(nextPosition(ofThePersonItWouldReach)).isEqualTo(2);
  }

  static Stream<Arguments> askedForAPerson() {
    Asked take = (repository, subject, id) -> repository.take(SPACE, AIRLOCK, subject, id, KEY_ID);
    Asked last = (repository, subject, id) -> repository.last(SPACE, AIRLOCK, subject, id, 20);
    // a bound of one and a newest that is no row's: every conversation of the subject would go
    Asked evictIdlest =
        (repository, subject, id) -> repository.evictIdlest(SPACE, AIRLOCK, subject, 1, 0);
    Asked erase = (repository, subject, id) -> repository.erase(subject, null, null);
    return Stream.of(
        arguments(named("take", take)),
        arguments(named("last", last)),
        arguments(named("evictIdlest", evictIdlest)),
        arguments(named("erase", erase)));
  }

  // An admin's erasures: append-only, at the database

  /** In a transaction that first became the role, as the backend writes its append-only tables. */
  private <T> T as(String role, Supplier<T> work) {
    return transactions.execute(s -> {
      db.sql("SET LOCAL ROLE " + role).update();
      return work.get();
    });
  }

  @ParameterizedTest
  @MethodSource("changes")
  void givenAnErasureRecorded_whenChangedOrRemoved_thenRefused(
      String role, String sql, String refusal) {
    // Arrange: recorded as the role the backend records it as, which may insert and read
    long id =
        as(
            "aisolate_audit_writer",
            () ->
                db.sql(
                        "INSERT INTO conversation_events (actor, action, subject, conversations,"
                            + " exchanges) VALUES ('andrew', 'erased', ?, 2, 41) RETURNING id")
                    .param(subject())
                    .query(Long.class)
                    .single());

    // Act
    var change = assertThatThrownBy(() -> as(role, () -> db.sql(sql).update()));

    // Assert: and the record is as it was
    change.isInstanceOf(DataAccessException.class).hasStackTraceContaining(refusal);
    assertThat(
            db.sql("SELECT actor FROM conversation_events WHERE id = ?")
                .param(id)
                .query(String.class)
                .single())
        .isEqualTo("andrew");
  }

  /** The owner is refused by the trigger; the writer has no right that would reach it. */
  static Stream<Arguments> changes() {
    String update = "UPDATE conversation_events SET actor = 'changed'";
    String delete = "DELETE FROM conversation_events";
    String truncate = "TRUNCATE conversation_events";
    return Stream.of(
        arguments("aisolate", update, "append-only"),
        arguments("aisolate", delete, "append-only"),
        arguments("aisolate", truncate, "append-only"),
        arguments("aisolate_audit_writer", update, "permission denied"),
        arguments("aisolate_audit_writer", delete, "permission denied"),
        arguments("aisolate_audit_writer", truncate, "permission denied"));
  }
}
