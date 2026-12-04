package com.reportix.aisolate.backend.domain.conversation;

import com.reportix.aisolate.backend.domain.airlock.Airlock;
import com.reportix.aisolate.backend.domain.airlock.AirlockRepository;
import com.reportix.aisolate.backend.infrastructure.audit.AuditProperties;
import com.reportix.aisolate.backend.infrastructure.keys.KeyServiceUnavailableException;
import com.reportix.aisolate.backend.infrastructure.keys.KeySubject;
import com.reportix.aisolate.backend.infrastructure.keys.KeyUnreadableException;
import com.reportix.aisolate.backend.infrastructure.security.IdentityProviderUnavailableException;
import com.reportix.aisolate.backend.infrastructure.security.UserTokenRefusedException;
import com.reportix.aisolate.backend.infrastructure.security.UserTokens;
import com.reportix.aisolate.config.AuditIngestToken;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Optional;
import javax.crypto.SecretKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * The checks the open and the append (C2, C4) and a person's history (H5) share, each refusing as
 * its contracts' row says. Each caller makes them in its contract's order; a log line names the
 * airlock alone, never whose conversation it is.
 */
@Component
@Slf4j
class ConversationAccess {

  private final AirlockRepository airlocks;
  private final MemoryKeys memoryKeys;
  private final UserTokens userTokens;
  private final AuditProperties audit;

  ConversationAccess(
      AirlockRepository airlocks,
      MemoryKeys memoryKeys,
      UserTokens userTokens,
      AuditProperties audit) {
    this.airlocks = airlocks;
    this.memoryKeys = memoryKeys;
    this.userTokens = userTokens;
    this.audit = audit;
  }

  /**
   * Each stored text that does not open, in recall and in history (plan E's decision 12): one
   * counter, which Micrometer gives every service that registers it.
   */
  static Counter unreadable(MeterRegistry meters) {
    return Counter.builder("aisolate.conversations.unreadable")
        .description("stored texts that did not open, in recall and in history")
        .register(meters);
  }

  /** 401: no bearer at all. */
  void requireIngestToken(String ingestToken) {
    if (ingestToken == null || ingestToken.isBlank()) {
      throw new ConversationException(HttpStatus.UNAUTHORIZED, "an ingest token is required");
    }
  }

  /** 403: the token is not that version's, of that airlock in that space. */
  void requireVersionsToken(String ingestToken, String space, String airlock, String version) {
    if (!AuditIngestToken.matches(audit.ingestKey(), ingestToken, space, airlock, version)) {
      throw new ConversationException(HttpStatus.FORBIDDEN, "forbidden");
    }
  }

  /**
   * 409 unless the backend's own row says so: the airlock of that id, in that space, keeping
   * conversations. One that does not exist answers as one that keeps none (plan D's decision 12).
   */
  Airlock keeping(String space, String airlock) {
    return airlocks
        .find(airlock)
        // the id compared too: the driver writes a lone surrogate as ?, and the row found would
        // be another airlock's than the one the token was checked for
        .filter(found -> found.spaceId().equals(space) && found.id().equals(airlock))
        .filter(found -> found.conversations().keep())
        .orElseThrow(() ->
            new ConversationException(HttpStatus.CONFLICT, "the airlock keeps no conversations"));
  }

  /**
   * The person: the token's {@code sub}, which a key must be able to be for. 401 for a token
   * refused, 503 while the users' identity provider cannot say.
   */
  String subject(String userToken, Airlock airlock) {
    String subject;
    try {
      subject = userTokens.subject(userToken);
    } catch (UserTokenRefusedException refused) {
      throw new ConversationException(HttpStatus.UNAUTHORIZED, "user token refused");
    } catch (IdentityProviderUnavailableException unavailable) {
      // the cause's class alone: what the fetch said is the provider's, and not for every line
      log.warn(
          "conversation of {} not served: the users' identity provider is unavailable ({})",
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

  /**
   * For a question asked, the open and the append: made on the person's first, and replaced when it
   * no longer opens (plan D's decision 2). 503 while the key service cannot serve. Never inside a
   * transaction: MemoryKeys refuses it.
   */
  MemoryKeys.InUse memoryKey(String subject, Airlock airlock) {
    try {
      return memoryKeys.of(subject);
    } catch (KeyServiceUnavailableException | KeyUnreadableException unavailable) {
      // KeyUnreadableException here is a key just made that does not open either: the key
      // service's fault, not the person's
      throw keyServiceUnavailable(airlock, unavailable);
    }
  }

  /**
   * For reading the person's history: their key when they have one that opens, else empty, and
   * every text then unreadable. Never made nor replaced, so that a person who merely reads keeps
   * their conversations through a backend started on a wrong master key; their next question
   * replaces it. 503 while the key service cannot serve. Never inside a transaction.
   */
  Optional<SecretKey> existingMemoryKey(String subject, Airlock airlock) {
    try {
      return memoryKeys.existing(subject).map(MemoryKeys.InUse::key);
    } catch (KeyServiceUnavailableException unavailable) {
      throw keyServiceUnavailable(airlock, unavailable);
    }
  }

  private static ConversationException keyServiceUnavailable(
      Airlock airlock, RuntimeException unavailable) {
    // the class alone: a key service's message is its own
    log.warn(
        "conversation of {} not served: the key service is unavailable ({})",
        airlock.label(),
        unavailable.getClass().getSimpleName());
    return new ConversationException(HttpStatus.SERVICE_UNAVAILABLE, "key service unavailable");
  }
}
