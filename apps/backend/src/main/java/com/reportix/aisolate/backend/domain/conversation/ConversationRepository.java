package com.reportix.aisolate.backend.domain.conversation;

import com.reportix.aisolate.backend.infrastructure.keys.KeySubject;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The {@code conversations}, {@code conversation_exchanges} and {@code conversation_events} tables:
 * whose conversations are where, each exchange's question and answer as they were sealed, and an
 * admin's erasures. Nothing is sealed or opened here. A subject no key is for is an {@link
 * IllegalArgumentException} before any statement, as in the key directory: the driver writes a lone
 * surrogate as {@code ?}, another person's subject.
 */
@Repository
public class ConversationRepository {

  private final JdbcClient db;
  private final TransactionOperations transactions;

  public ConversationRepository(JdbcClient db, TransactionOperations transactions) {
    this.db = db;
    this.transactions = transactions;
  }

  /** A conversation's row, and the position one exchange takes in it. */
  public record Slot(long conversation, long position) {}

  /** One stored question, as it was sealed. */
  public record SealedQuestion(long position, Instant at, byte[] question) {}

  /** What went: conversations, and the exchanges they held. */
  public record Counts(int conversations, int exchanges) {}

  /** Where conversations are kept: an airlock of a space. */
  public record Place(String space, String airlock) {}

  /**
   * An airlock's conversations as its operators count them: how many, of how many people, holding
   * how many exchanges, and when the one idle the longest last had an exchange, null when there is
   * none. Readable facts alone: nothing sealed is read.
   */
  public record Stats(int conversations, int people, long exchanges, Instant oldest) {}

  /**
   * A conversation as the person's list shows it, and its oldest kept question as it was sealed, at
   * its position: null, and 0, for a conversation that holds no exchange.
   */
  public record Listed(
      String conversationId,
      Instant createdAt,
      Instant lastExchangeAt,
      int exchanges,
      long oldestPosition,
      byte[] oldestQuestion) {

    /** Neither the id nor the question: a record prints them both. */
    @Override
    public String toString() {
      return "Listed[createdAt="
          + createdAt
          + ", lastExchangeAt="
          + lastExchangeAt
          + ", exchanges="
          + exchanges
          + "]";
    }
  }

  /** One exchange as it was stored: its question and its answer sealed, the answer null if none. */
  public record SealedExchange(
      long position, Instant at, String version, String traceId, byte[] question, byte[] answer) {

    /** Neither text: a record prints them both. */
    @Override
    public String toString() {
      return "SealedExchange[position="
          + position
          + ", at="
          + at
          + ", version="
          + version
          + ", traceId="
          + traceId
          + "]";
    }
  }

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
   * In the caller's transaction, with the slot it took; sealedAnswer null when no answer is kept. A
   * ticket that stored already is a {@code DuplicateKeyException}.
   */
  public void insert(
      Slot slot,
      Instant at,
      String version,
      String traceId,
      String ticketId,
      byte[] sealedQuestion,
      byte[] sealedAnswer) {
    db.sql(
            "INSERT INTO conversation_exchanges (conversation, position, at, version, trace_id,"
                + " ticket, question, answer) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
        .params(
            slot.conversation(),
            slot.position(),
            Timestamp.from(at),
            version,
            traceId,
            ticketId,
            sealedQuestion,
            sealedAnswer)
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
    // One snapshot, so two races are accepted: an append to the idlest at the very instant a new
    // conversation evicts it loses that exchange, and two new conversations at once can leave the
    // person one over the bound until their next new one. Each reaches the person's own rows alone,
    // and memory is not fail-closed.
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

  /** The airlock's counts, whoever's its conversations are. */
  public Stats stats(String space, String airlock) {
    // One statement, so the numbers are of one moment: an exchange appended between two reads
    // would count in one and not the other. The exchanges are counted per conversation, on their
    // primary key, so conversations and people are counted over conversations alone, not made
    // distinct again over every exchange a join would give.
    return db.sql(
            "SELECT count(*)::int AS conversations, count(DISTINCT c.subject)::int AS people,"
                + " coalesce(sum(held.exchanges), 0)::bigint AS exchanges,"
                + " min(c.last_exchange_at) AS oldest"
                + " FROM conversations c CROSS JOIN LATERAL ("
                + "SELECT count(*) AS exchanges FROM conversation_exchanges e"
                + " WHERE e.conversation = c.id) held"
                + " WHERE c.space = ? AND c.airlock = ?")
        .params(space, airlock)
        .query((rs, n) -> {
          OffsetDateTime oldest = rs.getObject("oldest", OffsetDateTime.class);
          return new Stats(
              rs.getInt("conversations"),
              rs.getInt("people"),
              rs.getLong("exchanges"),
              oldest == null ? null : oldest.toInstant());
        })
        .single();
  }

  // A person's history: what they see of their own, and what they remove.

  /**
   * The person's conversations of that airlock, newest first: by their last exchange, then by id
   * under the {@code "C"} collation, so that the order and a cursor's comparison are the same in
   * every database (decision 9). After (afterAt, afterId) when both are given; at most limit.
   */
  public List<Listed> list(
      String space, String airlock, String subject, Instant afterAt, String afterId, int limit) {
    // a lone surrogate reaches the database as ?, and another person's conversations would answer
    KeySubject.require(subject);
    boolean after = afterAt != null && afterId != null;
    List<Object> params = new ArrayList<>(List.of(space, airlock, subject));
    if (after) {
      OffsetDateTime at = afterAt.atOffset(ZoneOffset.UTC);
      params.addAll(List.of(at, at, afterId));
    }
    params.add(limit);
    return db.sql(
            "SELECT c.conversation_id, c.created_at, c.last_exchange_at,"
                + " (SELECT count(*) FROM conversation_exchanges e"
                + " WHERE e.conversation = c.id)::int AS exchanges,"
                + " oldest.position, oldest.question"
                + " FROM conversations c LEFT JOIN LATERAL ("
                + "SELECT e.position, e.question FROM conversation_exchanges e"
                + " WHERE e.conversation = c.id ORDER BY e.position LIMIT 1) oldest ON TRUE"
                + " WHERE c.space = ? AND c.airlock = ? AND c.subject = ?"
                + (after
                    ? " AND (c.last_exchange_at < ? OR (c.last_exchange_at = ?"
                        + " AND c.conversation_id COLLATE \"C\" < ?))"
                    : "")
                + " ORDER BY c.last_exchange_at DESC, c.conversation_id COLLATE \"C\" DESC"
                + " LIMIT ?")
        .params(params)
        .query((rs, n) ->
            new Listed(
                rs.getString("conversation_id"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("last_exchange_at", OffsetDateTime.class).toInstant(),
                rs.getInt("exchanges"),
                rs.getLong("position"),
                rs.getBytes("question")))
        .list();
  }

  /**
   * The conversation's exchanges at positions above {@code after}, oldest first, at most limit;
   * empty when the person has no such conversation in that airlock.
   */
  public Optional<List<SealedExchange>> exchanges(
      String space, String airlock, String subject, String conversationId, long after, int limit) {
    // a lone surrogate reaches the database as ?, and another person's conversation would answer
    KeySubject.require(subject);
    // Two statements: a conversation removed between them answers no exchanges, as it would a
    // moment later
    return db.sql(
            "SELECT id FROM conversations"
                + " WHERE space = ? AND airlock = ? AND subject = ? AND conversation_id = ?")
        .params(space, airlock, subject, conversationId)
        .query(Long.class)
        .optional()
        .map(conversation ->
            db.sql(
                    "SELECT position, at, version, trace_id, question, answer"
                        + " FROM conversation_exchanges WHERE conversation = ? AND position > ?"
                        + " ORDER BY position LIMIT ?")
                .params(conversation, after, limit)
                .query((rs, n) ->
                    new SealedExchange(
                        rs.getLong("position"),
                        rs.getObject("at", OffsetDateTime.class).toInstant(),
                        rs.getString("version"),
                        rs.getString("trace_id"),
                        rs.getBytes("question"),
                        rs.getBytes("answer")))
                .list());
  }

  // Removal: retention, the admin's erasure, the reset, the person's own. Each removes
  // conversations with their exchanges and counts both.

  /**
   * Removes the person's conversation of that id in that airlock: none when they have none by that
   * id there.
   */
  public Counts deleteOne(String space, String airlock, String subject, String conversationId) {
    // a lone surrogate reaches the database as ?, and another person's conversation would go
    KeySubject.require(subject);
    return delete(
        "space = ? AND airlock = ? AND subject = ? AND conversation_id = ?",
        space,
        airlock,
        subject,
        conversationId);
  }

  /** Removes the airlock's conversations whose last exchange is before {@code before}. */
  public Counts deleteIdle(String space, String airlock, Instant before) {
    // an append that lands meanwhile makes its conversation's last exchange now: the row the
    // delete waited for no longer qualifies, and stays
    return delete(
        "space = ? AND airlock = ? AND last_exchange_at < ?",
        space,
        airlock,
        Timestamp.from(before));
  }

  /** Removes every conversation of any place but these: none kept, every one goes. */
  public Counts deleteOutside(Collection<Place> keeping) {
    return delete(
        "NOT EXISTS (SELECT 1 FROM unnest(?::text[], ?::text[]) AS kept (space, airlock)"
            + " WHERE kept.space = conversations.space AND kept.airlock = conversations.airlock)",
        keeping.stream().map(Place::space).toArray(String[]::new),
        keeping.stream().map(Place::airlock).toArray(String[]::new));
  }

  /**
   * Removes the person's conversations: of that space and that airlock, each null for any. Counted
   * exactly: they are locked first, so an append to one of them either is counted or waits and then
   * lands, after the erasure, in a conversation of its own.
   */
  public Counts erase(String subject, String space, String airlock) {
    // a lone surrogate reaches the database as ?, and another person's conversations would go
    KeySubject.require(subject);
    return transactions.execute(status -> {
      Long[] locked =
          db.sql(
                  "SELECT id FROM conversations WHERE subject = ? AND space = coalesce(?, space)"
                      + " AND airlock = coalesce(?, airlock) FOR UPDATE")
              .params(subject, space, airlock)
              .query(Long.class)
              .list()
              .toArray(Long[]::new);
      // one parameter, the array: a Long[] passed alone would be read as the parameters
      return delete("id = ANY (?)", (Object) locked);
    });
  }

  /** Every conversation, with its exchanges: the install's clean slate. */
  public Counts deleteAll() {
    return delete("TRUE");
  }

  /**
   * One row of {@code conversation_events}, written as {@code aisolate_audit_writer}, which may
   * insert and read and nothing else. In the caller's transaction when there is one, as its last
   * statement: the record then commits with what it records, or neither does.
   */
  public void recordErasure(
      String actor, String subject, String space, String airlock, Counts counts) {
    // a lone surrogate reaches the database as ?: the record would name another person
    KeySubject.require(subject);
    transactions.executeWithoutResult(status -> {
      db.sql("SET LOCAL ROLE aisolate_audit_writer").update();
      db.sql(
              "INSERT INTO conversation_events (actor, action, subject, space, airlock,"
                  + " conversations, exchanges) VALUES (?, 'erased', ?, ?, ?, ?, ?)")
          .params(actor, subject, space, airlock, counts.conversations(), counts.exchanges())
          .update();
    });
  }

  /**
   * One statement: the conversations the condition selects go, their exchanges with them (ON DELETE
   * CASCADE), counted as the statement found them.
   */
  private Counts delete(String condition, Object... params) {
    return db.sql(
            "WITH gone AS (DELETE FROM conversations WHERE "
                + condition
                + " RETURNING id) SELECT (SELECT count(*) FROM gone)::int,"
                + " (SELECT count(*) FROM conversation_exchanges"
                + " WHERE conversation IN (SELECT id FROM gone))::int")
        .params(params)
        .query((rs, n) -> new Counts(rs.getInt(1), rs.getInt(2)))
        .single();
  }
}
