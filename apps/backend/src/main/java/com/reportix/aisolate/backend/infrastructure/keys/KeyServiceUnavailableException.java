package com.reportix.aisolate.backend.infrastructure.keys;

/**
 * The key service cannot serve now: it is down, it refuses, or it has no master key. Unlike {@link
 * KeyUnreadableException} it says nothing about the key asked for, which may open later.
 */
public class KeyServiceUnavailableException extends RuntimeException {

  public KeyServiceUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
