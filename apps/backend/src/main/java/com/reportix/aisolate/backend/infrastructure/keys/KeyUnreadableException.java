package com.reportix.aisolate.backend.infrastructure.keys;

/** This wrapped key does not open, and asking again will not change it. Never carries a key. */
public class KeyUnreadableException extends RuntimeException {

  public enum Reason {
    /** Wrapped under another master key than the one in use. */
    KEY_CHANGED,
    /** Wrapped by another provider than the one in use. */
    PROVIDER_CHANGED,
    /** Not the bytes that were stored, or not for this subject and purpose. */
    DAMAGED
  }

  private final Reason reason;

  /**
   * @param cause what the cryptography said, or null when the refusal came before any
   */
  public KeyUnreadableException(Reason reason, Throwable cause) {
    super("the key cannot be opened: " + reason, cause);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
