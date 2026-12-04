package com.reportix.aisolate.backend.application;

import com.reportix.aisolate.backend.domain.Creator;
import com.reportix.aisolate.backend.domain.conversation.ConversationException;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.Counts;
import com.reportix.aisolate.backend.infrastructure.keys.KeySubject;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import com.reportix.aisolate.config.Names;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * An admin erases a person's conversations without reading them, on the API port alone: all of
 * theirs, or those of a space, of an airlock, or of both. One row of {@code conversation_events}
 * records it, also when nothing went: who, when, whose, where and how many, never text. The
 * person's memory key stays: what they ask next is kept under it, in conversations begun afresh.
 */
@RestController
@RequiredArgsConstructor
public class ConversationController {

  private final ConversationRepository conversations;
  private final TransactionOperations transactions;

  /**
   * @param subject whose: the person's {@code sub} at the users' identity provider
   * @param space only there; absent for every space
   * @param airlock only there; absent for every airlock
   * @return how many conversations went, and how many exchanges with them
   */
  @DeleteMapping("/v1/conversations")
  @PreAuthorize(Access.ADMIN)
  public Counts erase(
      @RequestParam String subject,
      @RequestParam(required = false) String space,
      @RequestParam(required = false) String airlock,
      @AuthenticationPrincipal Jwt jwt) {
    requireSubject(subject);
    requireId("space", space);
    requireId("airlock", airlock);
    String actor = Creator.of(jwt.getClaims()).username();
    // one transaction: the record commits with the erasure it records, or neither does
    return transactions.execute(status -> {
      Counts erased = conversations.erase(subject, space, airlock);
      conversations.recordErasure(actor, subject, space, airlock, erased);
      return erased;
    });
  }

  /** Refused by the parameter's name, as the conversation endpoints refuse a field. */
  private static void requireSubject(String subject) {
    try {
      KeySubject.require(subject);
    } catch (IllegalArgumentException noKeyIsFor) {
      // blank, or a subject no key can be for: no conversation is theirs, and a lone surrogate
      // would reach the database as ?, another person's subject
      throw new ConversationException(HttpStatus.BAD_REQUEST, "subject");
    }
  }

  /**
   * Absent, or an id a space or an airlock can have: a blank one would be recorded as a place that
   * cannot exist.
   */
  private static void requireId(String parameter, String id) {
    if (id != null && !Names.SLUG.matcher(id).matches()) {
      throw new ConversationException(HttpStatus.BAD_REQUEST, parameter);
    }
  }
}
