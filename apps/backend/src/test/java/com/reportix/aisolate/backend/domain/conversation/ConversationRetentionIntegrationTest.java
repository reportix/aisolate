package com.reportix.aisolate.backend.domain.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.Creator;
import com.reportix.aisolate.backend.domain.airlock.AirlockFormDTO;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.airlock.ConversationsFormDTO;
import com.reportix.aisolate.backend.domain.audit.AuditService;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.Slot;
import com.reportix.aisolate.backend.domain.space.SpaceFormDTO;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.config.AuditIngestToken;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The retention job, run by each test itself: the idle conversations of an airlock that keeps them
 * go after its days in force, and every conversation of an airlock that keeps none or no longer
 * exists goes, each with its exchanges; the audit trail stays.
 */
@SpringBootTest(classes = BackendApplication.class)
// A database of its own: a run removes every conversation of a place that keeps none, anyone's.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=conversation_retention")
@ExtendWith(OutputCaptureExtension.class)
class ConversationRetentionIntegrationTest {

  private static final Instant AT = Instant.parse("2026-12-03T10:15:30.123Z");
  private static final Creator ADMIN = new Creator("andrew", "Andrew");

  @Autowired ConversationRetention retention;
  @Autowired ConversationRepository conversations;
  @Autowired SpaceRepository spaces;
  @Autowired AirlockRepository airlocks;
  @Autowired AuditService audit;
  @Autowired JdbcClient db;
  @Autowired TransactionOperations transactions;

  /** Each test's own; an airlock's id is the install's, whatever its space. */
  private final String suffix = UUID.randomUUID().toString().substring(0, 8);

  private final String space = "retention-" + suffix;

  @BeforeEach
  void aSpaceOfItsOwn() {
    spaces.insert(new SpaceFormDTO(space, null, null, null, null, null, null), ADMIN);
  }

  // The days in force

  @ParameterizedTest
  @MethodSource("daysInForce")
  void givenAConversationIdleLongerThanItsDaysInForce_whenRetentionRuns_thenRemovedWithItsExchanges(
      Integer retentionDays, int idleDaysThatGo, int idleDaysThatStay) {
    // Arrange
    String airlock = airlock("keeps", new ConversationsFormDTO(true, retentionDays));
    long goes = idleFor(idleDaysThatGo, conversation(airlock, 3));
    long stays = idleFor(idleDaysThatStay, conversation(airlock, 2));

    // Act
    retention.run();

    // Assert
    assertThat(exists(goes)).isFalse();
    assertThat(exchangesOf(goes)).isZero();
    assertThat(exists(stays)).isTrue();
    assertThat(exchangesOf(stays)).isEqualTo(2);
  }

  /** The airlock's days, null for the install's 30; the cap is the install's 90. */
  static Stream<Arguments> daysInForce() {
    return Stream.of(
        arguments(named("the install's days: idle 31 goes, 29 stays", null), 31, 29),
        arguments(named("the airlock's own 7: idle 8 goes, 6 stays", 7), 8, 6),
        arguments(named("365, more than the cap: idle 91 goes, 89 stays", 365), 91, 89));
  }

  // Places that keep none

  @Test
  void givenKeepSwitchedOff_whenRetentionRuns_thenAllOfItsConversationsGo() {
    // Arrange: one stored a minute ago, and another airlock's, which keeps them
    String airlock = airlock("switched-off", new ConversationsFormDTO(true, null));
    long recent = idleForMinutes(1, conversation(airlock, 2));
    long older = idleFor(3, conversation(airlock, 1));
    String keeping = airlock("keeps", new ConversationsFormDTO(true, null));
    long kept = conversation(keeping, 1);
    airlocks.update(
        airlock,
        airlocks.find(airlock).orElseThrow().form().withConversations(ConversationsFormDTO.OFF));

    // Act
    retention.run();

    // Assert
    assertThat(List.of(recent, older)).noneMatch(this::exists);
    assertThat(exchangesOf(recent) + exchangesOf(older)).isZero();
    assertThat(exists(kept)).isTrue();
  }

  @Test
  void givenAnAirlockThatNoLongerExists_whenRetentionRuns_thenItsConversationsGo() {
    // Arrange: no reference holds a conversation to its airlock (decision 8)
    String airlock = airlock("deleted", new ConversationsFormDTO(true, null));
    long orphan = conversation(airlock, 2);
    db.sql("DELETE FROM airlocks WHERE id = ?").param(airlock).update();

    // Act
    retention.run();

    // Assert
    assertThat(exists(orphan)).isFalse();
    assertThat(exchangesOf(orphan)).isZero();
  }

  // What the run leaves alone, and what it says

  @Test
  void givenConversationsRemoved_whenRetentionRan_thenTheAuditTrailIsUntouched() {
    // Arrange: the airlock's exchanges are on the audit trail too, which keeps them for years
    String airlock = airlock("audited", new ConversationsFormDTO(true, null));
    long goes = idleFor(31, conversation(airlock, 2));
    audit.ingest(
        AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, "v1"), line(airlock));
    long lines = auditLines();
    assertThat(lines).isPositive();

    // Act
    retention.run();

    // Assert
    assertThat(exists(goes)).isFalse();
    assertThat(auditLines()).isEqualTo(lines);
  }

  @Test
  void givenConversationsRemoved_whenRetentionRan_thenItLogsTheCountsAndNoOne(
      CapturedOutput output) {
    // Arrange
    String airlock = airlock("logged", new ConversationsFormDTO(true, null));
    String subject = subject();
    String conversationId = conversationId();
    idleFor(31, conversation(airlock, subject, conversationId, 3));

    // Act
    retention.run();

    // Assert: counts, and neither whose nor which conversation nor where
    assertThat(output.getOut())
        .contains("conversation retention: removed 1 conversations and 3 exchanges")
        .doesNotContain(subject)
        .doesNotContain(conversationId)
        .doesNotContain(airlock);
  }

  // Helpers

  /** An airlock of the test's space, with the conversations setting given; answers its id. */
  private String airlock(String kind, ConversationsFormDTO conversations) {
    String id = kind + "-" + suffix;
    airlocks.insert(
        space,
        new AirlockFormDTO(id, null, null, null, null, null, null, null, conversations),
        ADMIN);
    return id;
  }

  private static String subject() {
    return "s-" + UUID.randomUUID();
  }

  private static String conversationId() {
    return UUID.randomUUID().toString();
  }

  /** A person's conversation of the airlock with that many exchanges; answers its row. */
  private long conversation(String airlock, int exchanges) {
    return conversation(airlock, subject(), conversationId(), exchanges);
  }

  /** Each exchange as an append stores it: its slot and its row in one transaction. */
  private long conversation(String airlock, String subject, String conversationId, int exchanges) {
    long conversation = 0;
    for (int i = 0; i < exchanges; i++) {
      conversation =
          transactions.execute(s -> {
            Slot slot = conversations.take(space, airlock, subject, conversationId, "pk_test");
            conversations.insert(
                slot,
                AT.plusSeconds(slot.position()),
                "v1",
                null,
                UUID.randomUUID().toString(),
                new byte[29]);
            return slot.conversation();
          });
    }
    return conversation;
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

  private long idleForMinutes(int minutes, long conversation) {
    db.sql(
            "UPDATE conversations SET last_exchange_at = now() - make_interval(mins => ?)"
                + " WHERE id = ?")
        .params(minutes, conversation)
        .update();
    return conversation;
  }

  private boolean exists(long conversation) {
    return db.sql("SELECT count(*) FROM conversations WHERE id = ?")
            .param(conversation)
            .query(Long.class)
            .single()
        == 1;
  }

  private long exchangesOf(long conversation) {
    return db.sql("SELECT count(*) FROM conversation_exchanges WHERE conversation = ?")
        .param(conversation)
        .query(Long.class)
        .single();
  }

  private long auditLines() {
    return db.sql("SELECT count(*) FROM audit_events").query(Long.class).single();
  }

  /** An exchange line of the airlock, as its pod writes it. */
  private String line(String airlock) {
    return """
    {"ts":"2026-12-03T10:15:30.123Z","event":"exchange","trace_id":"4bf92f3577b34da6a3ce929d0e0e4736",\
    "space":"%s","airlock":"%s","version":"v1","revision":"7b2280eab4b5",\
    "user":"jasmine@example.com","client":"acme-chat","question":"What is my notice period?",\
    "answer":"Three months.","outcome":"answered","reason":null,"tools":[],"evidence":[],\
    "verifiers":[],"figures":{"sourced":0,"computed":0,"unsourced":0,"mismatch":0},\
    "grounding":null,"model":{"provider":"ollama","name":"granite4.1:8b","calls":1,\
    "input_tokens":184,"output_tokens":21},"duration_ms":611}\
    """
        .formatted(space, airlock);
  }
}
