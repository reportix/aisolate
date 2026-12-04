package com.reportix.aisolate.backend.domain.conversation;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonRawValue;
import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.Listed;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.SealedExchange;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Address;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Part;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationUnreadableException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.SecretKey;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * A person's history, on the ingest port (H5): their conversations in an airlock, newest first; one
 * conversation's exchanges, oldest first, each answer the document the pod stored, embedded as it
 * was written; the removal of one conversation, or of all of theirs there. A pod asks with its
 * version's ingest token and the person's token, and only that person's rows of that airlock
 * answer. Each refusal is the first failing check's, in the contract's order, and holds nothing
 * that is stored.
 *
 * <p>A stored text that does not open fails nothing: a title is then null and an exchange
 * unreadable, and each is counted (plan E's decisions 8 and 12). Nor does a memory key that does
 * not open, whose every text is then unreadable: reading never makes nor replaces a key, which the
 * person's next question does (plan D's decision 2), so that a backend started on a wrong master
 * key costs no one their conversations for merely reading them. Nothing here logs, or puts into
 * what it throws, a question, an answer, a title, a conversation id, a cursor, a token or a
 * subject.
 */
@Service
public class ConversationHistoryService {

  public static final int DEFAULT_LIMIT = 50;
  public static final int MAX_LIMIT = 100;

  /** In code points: a character outside the BMP is never cut in two. */
  public static final int TITLE_LENGTH = 80;

  /** No leading zero, so that one limit has one spelling, as in the pods (H4). */
  private static final Pattern LIMIT = Pattern.compile("[1-9][0-9]{0,2}");

  /** As the pods admit it (H4): base64url without padding, or a position, and no longer. */
  private static final Pattern CURSOR = Pattern.compile("[A-Za-z0-9_-]{1,200}");

  /**
   * A list's cursor once decoded (decision 9): the last exchange's time in epoch microseconds, then
   * the conversation's id. Never before 1970, as no last exchange is.
   */
  private static final Pattern LIST_CURSOR =
      Pattern.compile(
          "(0|[1-9][0-9]{0,17})\\.(" + ConversationService.DEFAULT + "|[A-Za-z0-9_-]{8,64})");

  /** A read's, in clear (within {@link #CURSOR}): the last position returned, at least 1. */
  private static final Pattern READ_CURSOR = Pattern.compile("[1-9][0-9]{0,17}");

  /**
   * The latest time a cursor may carry, the last of the four-digit years: a later one would reach
   * PostgreSQL, which holds no such time, and fail there instead of here.
   */
  private static final long LAST_MICROS =
      ChronoUnit.MICROS.between(Instant.EPOCH, Instant.parse("9999-12-31T23:59:59.999999Z"));

  private static final Base64.Encoder BASE64URL = Base64.getUrlEncoder().withoutPadding();

  /** Who asks, and where: the version's ingest token, the person's token, the path's place. */
  public record Asked(
      String ingestToken, String userToken, String space, String airlock, String version) {

    /** Neither token: a record prints them both. */
    @Override
    public String toString() {
      return "Asked[version=" + space + "/" + airlock + "/" + version + "]";
    }
  }

  /**
   * One conversation of the list; {@code title} null when its oldest kept question did not open.
   */
  public record Summary(
      String id,
      String title,
      @JsonProperty("created_at") Instant createdAt,
      @JsonProperty("last_exchange_at") Instant lastExchangeAt,
      int exchanges) {

    /** Neither the id nor the title: a record prints them both. */
    @Override
    public String toString() {
      return "Summary[createdAt="
          + createdAt
          + ", lastExchangeAt="
          + lastExchangeAt
          + ", exchanges="
          + exchanges
          + "]";
    }
  }

  /** A page of the list; {@code nextCursor} null on the last. */
  public record Listing(
      List<Summary> conversations, @JsonProperty("next_cursor") String nextCursor) {

    /** Not the cursor, which holds an id: a record prints it, and each summary. */
    @Override
    public String toString() {
      return "Listing[conversations="
          + (conversations == null ? null : conversations.size())
          + ", last="
          + (nextCursor == null)
          + "]";
    }
  }

  /**
   * One exchange of a read. {@code unreadable} when its question or its kept answer did not open,
   * and both are then null; {@code answer} null as well when none was kept, and else the document
   * as the pod wrote it, embedded and never written again (decision 4).
   */
  public record Exchange(
      long position,
      Instant at,
      String version,
      @JsonProperty("trace_id") String traceId,
      boolean unreadable,
      String question,
      @JsonRawValue String answer) {

    /** Neither text: a record prints them both. */
    @Override
    public String toString() {
      return "Exchange[position="
          + position
          + ", at="
          + at
          + ", version="
          + version
          + ", traceId="
          + traceId
          + ", unreadable="
          + unreadable
          + "]";
    }
  }

  /** A page of a conversation's exchanges; {@code nextCursor} null on the last. */
  public record Read(
      String id, List<Exchange> exchanges, @JsonProperty("next_cursor") String nextCursor) {

    /** Not the id, nor the exchanges' texts: a record prints them all. */
    @Override
    public String toString() {
      return "Read[exchanges="
          + (exchanges == null ? null : exchanges.size())
          + ", nextCursor="
          + nextCursor
          + "]";
    }
  }

  /** Where a list's page ends: its last conversation's last exchange, and its id. */
  private record ListCursor(Instant at, String id) {

    /** Without the id: a record prints it. */
    @Override
    public String toString() {
      return "ListCursor[at=" + at + "]";
    }
  }

  private final ConversationAccess access;
  private final ConversationRepository conversations;
  private final Counter unreadable;

  ConversationHistoryService(
      ConversationAccess access, ConversationRepository conversations, MeterRegistry meters) {
    this.access = access;
    this.conversations = conversations;
    this.unreadable = ConversationAccess.unreadable(meters);
  }

  /**
   * {@code GET /v1/conversations/{space}/{airlock}}: limit and cursor as the query gave them, null
   * when it did not.
   */
  public Listing list(Asked asked, String limit, String cursor) {
    // 1
    access.requireIngestToken(asked.ingestToken());
    // 2
    requireVersion(asked.version());
    int max = requireLimit(limit);
    ListCursor after = cursor == null ? null : listCursor(cursor);
    // 3, 4, 5
    Airlock airlock = admitted(asked);
    String subject = access.subject(asked.userToken(), airlock);
    // one row beyond the page: whether another page follows
    List<Listed> rows =
        conversations.list(
            asked.space(),
            asked.airlock(),
            subject,
            after == null ? null : after.at(),
            after == null ? null : after.id(),
            max + 1);
    List<Listed> page = rows.subList(0, Math.min(max, rows.size()));
    // 7: only for a page with a text to open, so that a page without one asks the key service
    // nothing; null when the person has no key that opens
    SecretKey key =
        page.stream().anyMatch(listed -> listed.oldestQuestion() != null)
            ? access.existingMemoryKey(subject, airlock).orElse(null)
            : null;
    List<Summary> summaries =
        page.stream()
            .map(listed ->
                new Summary(
                    listed.conversationId(),
                    title(listed, key, asked, subject),
                    listed.createdAt(),
                    listed.lastExchangeAt(),
                    listed.exchanges()))
            .toList();
    return new Listing(summaries, rows.size() > max ? listCursor(page.getLast()) : null);
  }

  /**
   * {@code GET /v1/conversations/{space}/{airlock}/{id}}: limit and cursor as the query gave them,
   * null when it did not.
   */
  public Read read(Asked asked, String id, String limit, String cursor) {
    // 1
    access.requireIngestToken(asked.ingestToken());
    // 2
    requireVersion(asked.version());
    int max = requireLimit(limit);
    long after = cursor == null ? 0 : readCursor(cursor);
    requireId(id);
    // 3, 4, 5
    Airlock airlock = admitted(asked);
    String subject = access.subject(asked.userToken(), airlock);
    // 6, with one row beyond the page: whether another page follows
    List<SealedExchange> rows =
        conversations
            .exchanges(asked.space(), asked.airlock(), subject, id, after, max + 1)
            .orElseThrow(ConversationHistoryService::noSuchConversation);
    List<SealedExchange> page = rows.subList(0, Math.min(max, rows.size()));
    // 7: only for a page with a text to open; null when the person has no key that opens
    SecretKey key = page.isEmpty() ? null : access.existingMemoryKey(subject, airlock).orElse(null);
    List<Exchange> exchanges =
        page.stream().map(sealed -> exchange(sealed, key, asked, id, subject)).toList();
    return new Read(
        id, exchanges, rows.size() > max ? Long.toString(page.getLast().position()) : null);
  }

  /**
   * {@code DELETE /v1/conversations/{space}/{airlock}/{id}}: the conversation with its exchanges,
   * or 404 when the person has none by that id there. No key is asked for: nothing is opened.
   */
  public void delete(Asked asked, String id) {
    // 1
    access.requireIngestToken(asked.ingestToken());
    // 2
    requireVersion(asked.version());
    requireId(id);
    // 3, 4, 5
    Airlock airlock = admitted(asked);
    String subject = access.subject(asked.userToken(), airlock);
    // 6
    if (conversations.deleteOne(asked.space(), asked.airlock(), subject, id).conversations() == 0) {
      throw noSuchConversation();
    }
  }

  /**
   * {@code DELETE /v1/conversations/{space}/{airlock}}: every conversation of the person's there,
   * whether there were any or not. No {@code conversation_events} row: those record an admin's
   * erasures, and this is the person's own.
   */
  public void deleteAll(Asked asked) {
    // 1
    access.requireIngestToken(asked.ingestToken());
    // 2
    requireVersion(asked.version());
    // 3, 4, 5
    Airlock airlock = admitted(asked);
    conversations.erase(access.subject(asked.userToken(), airlock), asked.space(), asked.airlock());
  }

  /** Checks 3 and 4: the version's token, then the airlock keeping conversations. */
  private Airlock admitted(Asked asked) {
    access.requireVersionsToken(
        asked.ingestToken(), asked.space(), asked.airlock(), asked.version());
    return access.keeping(asked.space(), asked.airlock());
  }

  /**
   * The oldest kept question, opened at its own position and cut to {@link #TITLE_LENGTH}; null
   * when it does not open, counted, or when the conversation holds no exchange.
   */
  private String title(Listed listed, SecretKey key, Asked asked, String subject) {
    if (listed.oldestQuestion() == null) {
      return null;
    }
    Address address =
        new Address(
            asked.space(),
            asked.airlock(),
            listed.conversationId(),
            listed.oldestPosition(),
            subject);
    String question = opened(key, address, listed.oldestQuestion());
    if (question == null) {
      unreadable.increment();
      return null;
    }
    return question.codePointCount(0, question.length()) <= TITLE_LENGTH
        ? question
        : question.substring(0, question.offsetByCodePoints(0, TITLE_LENGTH));
  }

  /**
   * Its question and its answer opened at its own position; unreadable, and counted once, when
   * either does not.
   */
  private Exchange exchange(
      SealedExchange sealed, SecretKey key, Asked asked, String id, String subject) {
    Address address = new Address(asked.space(), asked.airlock(), id, sealed.position(), subject);
    String question = opened(key, address, sealed.question());
    String answer = sealed.answer() == null ? null : document(key, address, sealed.answer());
    boolean readable = question != null && (sealed.answer() == null || answer != null);
    if (!readable) {
      unreadable.increment();
    }
    return new Exchange(
        sealed.position(),
        sealed.at(),
        sealed.version(),
        sealed.traceId(),
        !readable,
        readable ? question : null,
        readable ? answer : null);
  }

  /**
   * The question, or null when it does not open: sealed under a memory key since replaced, or one
   * that no longer opens (key null), or changed where it is stored. Anything else the seal throws
   * is a fault, not a text to skip.
   */
  private static String opened(SecretKey key, Address address, byte[] sealed) {
    if (key == null) {
      return null;
    }
    try {
      return new String(ConversationSeal.open(key, address, Part.QUESTION, sealed), UTF_8);
    } catch (ConversationUnreadableException doesNotOpen) {
      return null;
    }
  }

  /**
   * The answer document as it was stored, or null when it does not open, or opens to anything but
   * one JSON object: it is embedded in the read as it stands, where anything else would make the
   * read no JSON, or another document than the one stored. Judged by the strict reader the append
   * judged it with, UTF-8 included.
   */
  private static String document(SecretKey key, Address address, byte[] sealed) {
    if (key == null) {
      return null;
    }
    byte[] plain;
    try {
      plain = ConversationSeal.open(key, address, Part.ANSWER, sealed);
    } catch (ConversationUnreadableException doesNotOpen) {
      return null;
    }
    try {
      JsonNode json = ConversationService.JSON.readTree(plain);
      return json != null && json.isObject() ? new String(plain, UTF_8) : null;
    } catch (JacksonException notJson) {
      // never the cause: a parser's message quotes what it read
      return null;
    }
  }

  private static String listCursor(Listed last) {
    long micros = ChronoUnit.MICROS.between(Instant.EPOCH, last.lastExchangeAt());
    return BASE64URL.encodeToString(
        (micros + "." + last.conversationId()).getBytes(StandardCharsets.US_ASCII));
  }

  /** Its form once decoded, and a time PostgreSQL holds; else 400 {@code cursor}. */
  private static ListCursor listCursor(String cursor) {
    Matcher form = LIST_CURSOR.matcher(decoded(cursor));
    if (!form.matches()) {
      throw invalid("cursor");
    }
    long micros = Long.parseLong(form.group(1));
    if (micros > LAST_MICROS) {
      throw invalid("cursor");
    }
    return new ListCursor(Instant.EPOCH.plus(micros, ChronoUnit.MICROS), form.group(2));
  }

  /** The cursor's text, or "" when it is no base64url: no form matches that. */
  private static String decoded(String cursor) {
    if (!CURSOR.matcher(cursor).matches()) {
      return "";
    }
    try {
      // a byte outside ASCII decodes to U+FFFD, which no form holds
      return new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII);
    } catch (IllegalArgumentException notBase64) {
      return "";
    }
  }

  /** The last position returned; else 400 {@code cursor}. */
  private static long readCursor(String cursor) {
    if (!READ_CURSOR.matcher(cursor).matches()) {
      throw invalid("cursor");
    }
    return Long.parseLong(cursor);
  }

  /** As the open names one: not blank. A version that is not the token's is refused at check 3. */
  private static void requireVersion(String version) {
    if (version == null || version.isBlank()) {
      throw invalid("version");
    }
  }

  /** {@link #DEFAULT_LIMIT} when absent; else 1 to {@link #MAX_LIMIT}, as the pods admit it. */
  private static int requireLimit(String limit) {
    if (limit == null) {
      return DEFAULT_LIMIT;
    }
    if (!LIMIT.matcher(limit).matches() || Integer.parseInt(limit) > MAX_LIMIT) {
      throw invalid("limit");
    }
    return Integer.parseInt(limit);
  }

  /**
   * {@code default}, or an id a client may name. No pod sends another (it answers 404 itself,
   * decision 10), so a 400 here is no person's.
   */
  private static void requireId(String id) {
    if (!ConversationService.DEFAULT.equals(id)
        && !ConversationService.CONVERSATION_ID.matcher(id).matches()) {
      throw invalid("id");
    }
  }

  private static ConversationException noSuchConversation() {
    return new ConversationException(HttpStatus.NOT_FOUND, "no such conversation");
  }

  private static ConversationException invalid(String detail) {
    return new ConversationException(HttpStatus.BAD_REQUEST, detail);
  }
}
