package com.reportix.aisolate.backend.domain.conversation;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * A request the conversation endpoints refuse, with the status and the sentence the caller gets.
 */
@Getter
public class ConversationException extends RuntimeException {

  private final HttpStatus status;

  public ConversationException(HttpStatus status, String detail) {
    super(detail);
    this.status = status;
  }
}
