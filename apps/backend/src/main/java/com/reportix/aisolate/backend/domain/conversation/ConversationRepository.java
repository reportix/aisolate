package com.reportix.aisolate.backend.domain.conversation;

import com.reportix.aisolate.backend.infrastructure.keys.KeySubject;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The {@code conversations} and {@code conversation_exchanges} tables: whose conversations are
 * where, and each exchange's question as it was sealed. Nothing is sealed or opened here. A subject
 * no key is for is an {@link IllegalArgumentException} before any statement, as in the key
 * directory: the driver writes a lone surrogate as {@code ?}, another person's subject.
 */
@Repository
public class ConversationRepository {

  private final JdbcClient db;

  public ConversationRepository(JdbcClient db) {
    this.db = db;
  }

  /** A conversation's row, and the position one exchange takes in it. */
  public record Slot(long conversation, long position) {}

  /** One stored question, as it was sealed. */
  public record SealedQuestion(long position, Instant at, byte[] question) {}

  /** The position the ticket stored at; empty when it stored nothing. */
  public Optional<Long> positionOf(String ticketId) {
    return db.sql("SELECT position FROM conversation_exchanges WHERE ticket = ?")
        .param(ticketId)
        .query(Long.class)
        .optional();
  }

  /**
   * In the caller's transaction: the conversation, made if needed, and the position its next
   * exchange takes.
   */
  public Slot take(
      String space, String airlock, String subject, String conversationId, String keyId) {
    // a lone surrogate reaches the database as ?, and the exchange would go into another person's
    // conversation
    KeySubject.require(subject);
    // one statement: the row's lock orders the appends that arrive at once, and a rollback gives
    // the position back
    return db.sql(
            "INSERT INTO conversations (space, airlock, subject, conversation_id, key_id,"
                + " next_position) VALUES (?, ?, ?, ?, ?, 2)"
                + " ON CONFLICT (space, airlock, subject, conversation_id) DO UPDATE"
                + " SET next_position = conversations.next_position + 1,"
                + " last_exchange_at = now(), key_id = EXCLUDED.key_id"
                + " RETURNING id, next_position - 1")
        .params(space, airlock, subject, conversationId, keyId)
        .query((rs, n) -> new Slot(rs.getLong(1), rs.getLong(2)))
        .single();
  }

  /**
   * In the caller's transaction, with the slot it took. A ticket that stored already is a {@code
   * DuplicateKeyException}.
   */
  public void insert(
      Slot slot,
      Instant at,
      String version,
      String traceId,
      String ticketId,
      byte[] sealedQuestion) {
    db.sql(
            "INSERT INTO conversation_exchanges (conversation, position, at, version, trace_id,"
                + " ticket, question) VALUES (?, ?, ?, ?, ?, ?, ?)")
        .params(
            slot.conversation(),
            slot.position(),
            Timestamp.from(at),
            version,
            traceId,
            ticketId,
            sealedQuestion)
        .update();
  }

  /** Removes the exchanges below the newest maxExchanges. */
  public int trim(long conversation, int maxExchanges) {
    // the position just below the newest maxExchanges; none when the conversation is within its
    // bound, and then nothing compares below it
    return db.sql(
            "DELETE FROM conversation_exchanges WHERE conversation = ? AND position <= ("
                + "SELECT position FROM conversation_exchanges WHERE conversation = ?"
                + " ORDER BY position DESC OFFSET ? LIMIT 1)")
        .params(conversation, conversation, maxExchanges)
        .update();
  }

  /**
   * Removes the person's conversations of that airlock beyond maxPerPerson, the longest idle first,
   * never {@code newest}.
   */
  public int evictIdlest(
      String space, String airlock, String subject, int maxPerPerson, long newest) {
    // a lone surrogate reaches the database as ?, and another person's conversations would go
    KeySubject.require(subject);
    // newest is no candidate, whatever its time says: it takes one place of the bound, and the
    // others keep the rest, the last used first
    return db.sql(
            "DELETE FROM conversations WHERE id IN ("
                + "SELECT id FROM conversations"
                + " WHERE space = ? AND airlock = ? AND subject = ? AND id <> ?"
                + " ORDER BY last_exchange_at DESC, id DESC OFFSET ?)")
        .params(space, airlock, subject, newest, maxPerPerson - 1)
        .update();
  }

  /**
   * The newest {@code limit} exchanges, oldest first; empty for a conversation that does not exist.
   */
  public List<SealedQuestion> last(
      String space, String airlock, String subject, String conversationId, int limit) {
    // a lone surrogate reaches the database as ?, and another person's conversation would answer
    KeySubject.require(subject);
    return db.sql(
            "SELECT position, at, question FROM ("
                + "SELECT e.position, e.at, e.question FROM conversation_exchanges e"
                + " JOIN conversations c ON c.id = e.conversation"
                + " WHERE c.space = ? AND c.airlock = ? AND c.subject = ?"
                + " AND c.conversation_id = ?"
                + " ORDER BY e.position DESC LIMIT ?) newest ORDER BY position")
        .params(space, airlock, subject, conversationId, limit)
        .query((rs, n) ->
            new SealedQuestion(
                rs.getLong("position"),
                rs.getObject("at", OffsetDateTime.class).toInstant(),
                rs.getBytes("question")))
        .list();
  }
}
