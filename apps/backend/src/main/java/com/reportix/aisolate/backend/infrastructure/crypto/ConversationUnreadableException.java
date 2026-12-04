package com.reportix.aisolate.backend.infrastructure.crypto;

/**
 * A stored text of a conversation does not open, and asking again will not change it: its bytes are
 * not the ones that were sealed, or they were sealed for another place, another person or under
 * another key. It carries neither text nor key, nor whose conversation it is: its message is the
 * same for every text, so a line that logs it says nothing a log may not hold.
 */
public final class ConversationUnreadableException extends RuntimeException {

  /**
   * Made by the seal alone.
   *
   * @param cause what the cryptography said, or null when the refusal came before any
   */
  ConversationUnreadableException(Throwable cause) {
    super("the stored text cannot be opened", cause);
  }
}
