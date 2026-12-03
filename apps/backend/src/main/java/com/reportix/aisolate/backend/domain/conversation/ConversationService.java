package com.reportix.aisolate.backend.domain.conversation;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.SealedQuestion;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.Slot;
import com.reportix.aisolate.backend.domain.conversation.ConversationTicket.Claims;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.infrastructure.conversation.ConversationProperties;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Address;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Part;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationUnreadableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeyServiceUnavailableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeySubject;
import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException;
import com.reportix.aisolate.backend.infrastructure.security.IdentityProviderUnavailableException;
import com.reportix.aisolate.backend.infrastructure.security.UserTokenRefusedException;
import com.reportix.aisolate.backend.infrastructure.security.UserTokens;
import com.reportix.aisolate.config.AuditIngestToken;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.crypto.SecretKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A pod's two calls for a person's conversation, on the ingest port. The open (C2) checks the
 * version's ingest token and the person's token, and answers the person's last questions in that
 * conversation with a ticket; the append (C4) stores one question under that ticket, sealed with
 * the person's memory key, without the person's token. Each refusal is the first failing check's,
 * in the contract's order, and holds nothing that is stored.
 *
 * <p>Nothing here logs, or puts into what it throws, a question, a ticket, a token, a subject or a
 * conversation id: a log line names the airlock alone.
 */
@Service
@Slf4j
public class ConversationService {

  /** The questions an open recalls: the conversation's last. */
  static final int RECALLED = 20;

  /** The pods admit 12,000 bytes; the developer's code shares the pod and its ingest token. */
  static final int MAX_QUESTION_BYTES = 16_384;

  /** The most of a body read: a request, as the audit's ingest takes a line, not a document. */
  public static final int MAX_BODY_BYTES = 1024 * 1024;

  /** The id of the conversation of a request that names none, which no client can name. */
  static final String DEFAULT = "default";

  /** The whole id; {@link #DEFAULT} is one character short of it. */
  private static final Pattern CONVERSATION_ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");

  /**
   * The instants an exchange may have begun at: those of four-digit years, which is every instant
   * {@code Instant.toString} writes without a sign. PostgreSQL takes far more; no pod's clock does.
   */
  private static final Instant FIRST = Instant.parse("0001-01-01T00:00:00Z");

  private static final Instant LAST = Instant.parse("9999-12-31T23:59:59.999999999Z");

  /** A key given twice would leave the reader to choose: such a body is not the request. */
  private static final JsonMapper JSON =
      JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

  /** C2's body: {@code conversation} null when the request named none. */
  public record OpenRequest(String space, String airlock, String version, String conversation) {

    /** Without the conversation id, which no log line carries: a record prints it. */
    @Override
    public String toString() {
      return "OpenRequest[version=" + space + "/" + airlock + "/" + version + "]";
    }
  }

  /** A question the person asked, and when its exchange began. */
  public record Question(String text, Instant at) {

    /** Without the text: a record prints it. */
    @Override
    public String toString() {
      return "Question[at=" + at + "]";
    }
  }

  /** C2's answer: {@code conversation} is {@link #DEFAULT} when the request named none. */
  public record Opened(String conversation, List<Question> questions, String ticket) {

    /** Neither the conversation id, nor a question, nor the ticket: a record prints them all. */
    @Override
    public String toString() {
      return "Opened[questions=" + (questions == null ? null : questions.size()) + "]";
    }
  }

  /** C4's body. */
  public record AppendRequest(String ticket, Instant at, String traceId, String question) {

    /** Neither the ticket nor the question: a record prints both. */
    @Override
    public String toString() {
      return "AppendRequest[at=" + at + ", traceId=" + traceId + "]";
    }
  }

  /** The position the exchange took; {@code repeat} when its ticket had stored it already. */
  public record Appended(long position, boolean repeat) {}

  private final AirlockRepository airlocks;
  private final ConversationRepository conversations;
  private final ConversationTicket tickets;
  private final MemoryKeys memoryKeys;
  private final UserTokens userTokens;
  private final AuditProperties audit;
  private final ConversationProperties bounds;
  private final TransactionOperations transactions;
  private final Counter unreadable;

  public ConversationService(
      AirlockRepository airlocks,
      ConversationRepository conversations,
      ConversationTicket tickets,
      MemoryKeys memoryKeys,
      UserTokens userTokens,
      AuditProperties audit,
      ConversationProperties bounds,
      TransactionOperations transactions,
      MeterRegistry meters) {
    this.airlocks = airlocks;
    this.conversations = conversations;
    this.tickets = tickets;
    this.memoryKeys = memoryKeys;
    this.userTokens = userTokens;
    this.audit = audit;
    this.bounds = bounds;
    this.transactions = transactions;
    this.unreadable =
        Counter.builder("aisolate.conversations.unreadable")
            .description("stored questions that did not open")
            .register(meters);
  }

  /** C2; ingestToken and userToken null without one. */
  public Opened open(String ingestToken, String userToken, OpenRequest request) {
    Objects.requireNonNull(request, "request");
    return open(ingestToken, userToken, () -> checked(request));
  }

  /**
   * C2 as a pod sends it: the body as it came, of which more than {@link #MAX_BODY_BYTES} is
   * refused; null without one.
   */
  public Opened open(String ingestToken, String userToken, byte[] body) {
    return open(ingestToken, userToken, () -> openRequest(body));
  }

  /** C4. */
  public Appended append(String ingestToken, AppendRequest request) {
    Objects.requireNonNull(request, "request");
    return append(ingestToken, request.ticket(), () -> checked(request));
  }

  /**
   * C4 as a pod sends it: the body as it came, of which more than {@link #MAX_BODY_BYTES} is
   * refused; null without one.
   */
  public Appended append(String ingestToken, byte[] body) {
    // check 1 before the body is read, as in the open: the ticket is in the body, so a body that
    // is not a JSON object is refused before check 2, which has no ticket to judge (decision 12)
    requireIngestToken(ingestToken);
    JsonNode json = object(body);
    String ticket = text(json.get("ticket"));
    return append(ingestToken, ticket, () -> appendRequest(ticket, json));
  }

  /** C2's checks in their order; {@code body} is check 2. */
  private Opened open(String ingestToken, String userToken, Supplier<OpenRequest> body) {
    // 1
    requireIngestToken(ingestToken);
    // 2
    OpenRequest request = body.get();
    // 3
    requireVersionsToken(ingestToken, request.space(), request.airlock(), request.version());
    // 4
    Airlock airlock = keeping(request.space(), request.airlock());
    // 5
    String subject = subject(userToken, airlock);
    // 6
    MemoryKeys.InUse key = memoryKey(subject, airlock);
    String conversation = request.conversation() == null ? DEFAULT : request.conversation();
    List<Question> questions =
        recalled(request.space(), request.airlock(), subject, conversation, key.key());
    return new Opened(
        conversation,
        questions,
        tickets.issue(
            request.space(), request.airlock(), request.version(), subject, conversation));
  }

  /** C4's checks in their order; {@code fields} is check 4. */
  private Appended append(String ingestToken, String ticket, Supplier<AppendRequest> fields) {
    // 1
    requireIngestToken(ingestToken);
    // 2
    Claims claims = tickets.verify(ticket);
    // 3
    requireVersionsToken(ingestToken, claims.space(), claims.airlock(), claims.version());
    // 4
    AppendRequest request = fields.get();
    // 5
    Airlock airlock = keeping(claims.space(), claims.airlock());
    // 6
    Optional<Long> stored = conversations.positionOf(claims.id());
    if (stored.isPresent()) {
      return new Appended(stored.get(), true);
    }
    // 7: before the transaction, which MemoryKeys refuses to be asked in
    MemoryKeys.InUse key = memoryKey(claims.subject(), airlock);
    return store(claims, request, key);
  }

  /**
   * One transaction: the conversation's row, made if needed and locked, gives the position, at
   * which the question is sealed; then the bounds. Appends that arrive at once wait on that row.
   */
  private Appended store(Claims claims, AppendRequest request, MemoryKeys.InUse key) {
    byte[] question = request.question().getBytes(UTF_8);
    try {
      return transactions.execute(status -> {
        Slot slot =
            conversations.take(
                claims.space(),
                claims.airlock(),
                claims.subject(),
                claims.conversation(),
                key.keyId());
        Address address =
            new Address(
                claims.space(),
                claims.airlock(),
                claims.conversation(),
                slot.position(),
                claims.subject());
        byte[] sealed = ConversationSeal.seal(key.key(), address, Part.QUESTION, question);
        conversations.insert(
            slot, request.at(), claims.version(), request.traceId(), claims.id(), sealed);
        conversations.trim(slot.conversation(), bounds.maxExchanges());
        if (slot.position() == 1) {
          conversations.evictIdlest(
              claims.space(),
              claims.airlock(),
              claims.subject(),
              bounds.maxPerPerson(),
              slot.conversation());
        }
        return new Appended(slot.position(), false);
      });
    } catch (DuplicateKeyException repeat) {
      // The same ticket, stored by a call that took the conversation's row first. This
      // transaction rolled back, giving its position back; the first one's is the answer.
      return conversations
          .positionOf(claims.id())
          .map(position -> new Appended(position, true))
          .orElseThrow(() -> notStored(repeat));
    } catch (DataAccessException failure) {
      throw notStored(failure);
    }
  }

  /**
   * The newest {@link #RECALLED}, oldest first, each opened at its own position. One that does not
   * open is skipped and counted: sealed under a memory key since replaced (decision 2), or changed
   * where it is stored. Anything else the seal throws is a fault, not a text to skip.
   */
  private List<Question> recalled(
      String space, String airlock, String subject, String conversation, SecretKey key) {
    List<Question> questions = new ArrayList<>();
    for (SealedQuestion sealed :
        conversations.last(space, airlock, subject, conversation, RECALLED)) {
      Address address = new Address(space, airlock, conversation, sealed.position(), subject);
      try {
        byte[] text = ConversationSeal.open(key, address, Part.QUESTION, sealed.question());
        questions.add(new Question(new String(text, UTF_8), sealed.at()));
      } catch (ConversationUnreadableException doesNotOpen) {
        unreadable.increment();
      }
    }
    return List.copyOf(questions);
  }

  private static void requireIngestToken(String ingestToken) {
    if (ingestToken == null || ingestToken.isBlank()) {
      throw new ConversationException(HttpStatus.UNAUTHORIZED, "an ingest token is required");
    }
  }

  private void requireVersionsToken(
      String ingestToken, String space, String airlock, String version) {
    if (!AuditIngestToken.matches(audit.ingestKey(), ingestToken, space, airlock, version)) {
      throw new ConversationException(HttpStatus.FORBIDDEN, "forbidden");
    }
  }

  /**
   * By the backend's own row: the airlock of that id, in that space, keeping conversations. One
   * that does not exist answers as one that keeps none (decision 12).
   */
  private Airlock keeping(String space, String airlock) {
    return airlocks
        .find(airlock)
        // the id compared too: the driver writes a lone surrogate as ?, and the row found would
        // be another airlock's than the one the token was checked for
        .filter(found -> found.spaceId().equals(space) && found.id().equals(airlock))
        .filter(found -> found.conversations().keep())
        .orElseThrow(() ->
            new ConversationException(HttpStatus.CONFLICT, "the airlock keeps no conversations"));
  }

  /** The person: the token's {@code sub}, which a key must be able to be for. */
  private String subject(String userToken, Airlock airlock) {
    String subject;
    try {
      subject = userTokens.subject(userToken);
    } catch (UserTokenRefusedException refused) {
      throw new ConversationException(HttpStatus.UNAUTHORIZED, "user token refused");
    } catch (IdentityProviderUnavailableException unavailable) {
      // the cause's class alone: what the fetch said is the provider's, and not for every line
      log.warn(
          "conversation not opened for {}: the users' identity provider is unavailable ({})",
          airlock.label(),
          NestedExceptionUtils.getMostSpecificCause(unavailable).getClass().getSimpleName());
      throw new ConversationException(
          HttpStatus.SERVICE_UNAVAILABLE, "identity provider unavailable");
    }
    try {
      KeySubject.require(subject);
    } catch (IllegalArgumentException noKeyIsFor) {
      // Longer than 1,024 bytes, or not text AIsolate can hold: no key can be bound to it, and a
      // lone surrogate would be written as ?, another person's subject. Refused as the token.
      throw new ConversationException(HttpStatus.UNAUTHORIZED, "user token refused");
    }
    return subject;
  }

  /** Never inside a transaction: MemoryKeys refuses to be asked in one. */
  private MemoryKeys.InUse memoryKey(String subject, Airlock airlock) {
    try {
      return memoryKeys.of(subject);
    } catch (KeyServiceUnavailableException | KeyUnreadableException unavailable) {
      // KeyUnreadableException here is a key just made that does not open either: the key
      // service's fault, not the person's. The class alone: a key service's message is its own.
      log.warn(
          "conversation of {} not served: the key service is unavailable ({})",
          airlock.label(),
          unavailable.getClass().getSimpleName());
      throw new ConversationException(HttpStatus.SERVICE_UNAVAILABLE, "key service unavailable");
    }
  }

  /** Check 2 on the body as sent: a JSON object, then each field in its order. */
  private static OpenRequest openRequest(byte[] body) {
    JsonNode json = object(body);
    String space = requireName("space", text(json.get("space")));
    String airlock = requireName("airlock", text(json.get("airlock")));
    String version = requireName("version", text(json.get("version")));
    JsonNode conversation = json.get("conversation");
    if (conversation != null && !conversation.isNull() && !conversation.isString()) {
      throw invalid("conversation");
    }
    return new OpenRequest(space, airlock, version, requireConversationId(text(conversation)));
  }

  /** Check 2 on a request already read. */
  private static OpenRequest checked(OpenRequest request) {
    requireName("space", request.space());
    requireName("airlock", request.airlock());
    requireName("version", request.version());
    requireConversationId(request.conversation());
    return request;
  }

  /** Check 4 on the body as sent: each field in its order. */
  private static AppendRequest appendRequest(String ticket, JsonNode json) {
    Instant at = requireAt(instant(json.get("at")));
    String question = requireQuestion(text(json.get("question")));
    JsonNode traceId = json.get("trace_id");
    if (traceId != null && !traceId.isNull() && !traceId.isString()) {
      throw invalid("trace_id");
    }
    return new AppendRequest(ticket, at, requireTraceId(text(traceId)), question);
  }

  /** Check 4 on a request already read. */
  private static AppendRequest checked(AppendRequest request) {
    requireAt(request.at());
    requireQuestion(request.question());
    requireTraceId(request.traceId());
    return request;
  }

  private static String requireName(String field, String name) {
    if (name == null || name.isBlank()) {
      throw invalid(field);
    }
    return name;
  }

  /** Null when none is named. */
  private static String requireConversationId(String id) {
    if (id != null && !CONVERSATION_ID.matcher(id).matches()) {
      throw invalid("conversation");
    }
    return id;
  }

  private static Instant requireAt(Instant at) {
    if (at == null || at.isBefore(FIRST) || at.isAfter(LAST)) {
      throw invalid("at");
    }
    return at;
  }

  /**
   * Not blank, and at most {@link #MAX_QUESTION_BYTES} of UTF-8, which must be able to carry it.
   */
  private static String requireQuestion(String question) {
    // no character takes less than a byte: a question this long is refused before it is encoded
    if (question == null
        || question.isBlank()
        || question.length() > MAX_QUESTION_BYTES
        || !wellFormed(question)
        || question.getBytes(UTF_8).length > MAX_QUESTION_BYTES) {
      throw invalid("question");
    }
    return question;
  }

  /**
   * Null or a string; one the column can hold as it was sent. PostgreSQL's text holds no U+0000,
   * and the driver writes a lone surrogate as {@code ?}.
   */
  private static String requireTraceId(String traceId) {
    if (traceId != null && (traceId.indexOf('\u0000') >= 0 || !wellFormed(traceId))) {
      throw invalid("trace_id");
    }
    return traceId;
  }

  private static boolean wellFormed(String text) {
    // an encoder of its own for each call: one is not safe to share between threads
    return StandardCharsets.UTF_8.newEncoder().canEncode(text);
  }

  /** Decision 12: a body larger than {@link #MAX_BODY_BYTES}, or no JSON object, is no request. */
  private static JsonNode object(byte[] body) {
    if (body != null && body.length > MAX_BODY_BYTES) {
      throw invalid("larger than 1 MiB");
    }
    JsonNode json;
    try {
      json = body == null ? null : JSON.readTree(body);
    } catch (JacksonException notJson) {
      // never the cause: a parser's message quotes what it read
      throw invalid("not a JSON object");
    }
    if (json == null || !json.isObject()) {
      throw invalid("not a JSON object");
    }
    return json;
  }

  /** The string, or null for anything else: a check of that field then names it. */
  private static String text(JsonNode value) {
    return value != null && value.isString() ? value.stringValue() : null;
  }

  /** The instant, or null for anything else: the check of {@code at} then names it. */
  private static Instant instant(JsonNode value) {
    String text = text(value);
    if (text == null) {
      return null;
    }
    try {
      return Instant.parse(text);
    } catch (DateTimeParseException notAnInstant) {
      return null;
    }
  }

  private static ConversationException invalid(String detail) {
    return new ConversationException(HttpStatus.BAD_REQUEST, detail);
  }

  /**
   * Never the cause: PostgreSQL's message quotes the row it refused, the person and the
   * conversation id among it. The SQL state says what failed.
   */
  private static IllegalStateException notStored(DataAccessException failure) {
    String state =
        failure.getMostSpecificCause() instanceof SQLException sql
            ? " (SQL state " + sql.getSQLState() + ")"
            : "";
    return new IllegalStateException(
        "the exchange was not stored: " + failure.getClass().getSimpleName() + state);
  }
}
