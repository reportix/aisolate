package com.reportix.aisolate.backend.infrastructure.keys;

import java.nio.charset.StandardCharsets;

/**
 * Which subjects a key can be for. One judgment, for the key service that binds a wrapped key to
 * its subject and for whoever looks a key up by it: where the two differ, a subject one of them
 * takes is another person's to the other.
 */
public final class KeySubject {

  private KeySubject() {}

  /**
   * Refuses a subject that is missing, blank or not well-formed Unicode. A lenient encoder, the
   * JDK's {@code getBytes} and a database driver's alike, writes a lone surrogate as {@code ?}:
   * such a subject would share its bytes with another person's, whose wrapped key would open for it
   * and whose row would answer for it.
   *
   * @throws IllegalArgumentException for a subject no key can be bound to
   */
  public static void require(String subject) {
    if (subject == null || subject.isBlank()) {
      throw new IllegalArgumentException("a key belongs to a subject: none was given");
    }
    // an encoder of its own for each call: one is not safe to share between threads
    if (!StandardCharsets.UTF_8.newEncoder().canEncode(subject)) {
      throw new IllegalArgumentException(
          "the subject is not well-formed Unicode: no key can be bound to it");
    }
  }
}
