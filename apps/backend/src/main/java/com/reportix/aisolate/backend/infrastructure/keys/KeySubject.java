package com.reportix.aisolate.backend.infrastructure.keys;

import java.nio.charset.StandardCharsets;

/**
 * Which subjects a key can be for. One judgment, for the key service that binds a wrapped key to
 * its subject and for whoever looks a key up by it: where the two differ, a subject one of them
 * takes is another person's to the other.
 */
public final class KeySubject {

  /**
   * The longest subject a key is made for, in bytes of UTF-8. OpenID Connect bounds a {@code sub}
   * at 255 ASCII characters, and the table's unique index cannot hold a subject of about 2,700
   * bytes, which would be refused only when its key is stored, after the key was made. 1,024 leaves
   * room for issuers that are not OpenID Connect's.
   */
  public static final int MAX_BYTES = 1024;

  private KeySubject() {}

  /**
   * Refuses a subject that is missing, blank or not well-formed Unicode, one that holds U+0000 and
   * one longer than {@link #MAX_BYTES}. A lenient encoder, the JDK's {@code getBytes} and a
   * database driver's alike, writes a lone surrogate as {@code ?}: such a subject would share its
   * bytes with another person's, whose wrapped key would open for it and whose row would answer for
   * it. The table holds neither U+0000 nor a subject that long: refused here, such a subject is the
   * caller's fault before a key is made, not the database's after.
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
    if (subject.indexOf('\u0000') >= 0) {
      throw new IllegalArgumentException(
          "the subject holds the character U+0000: no key can be bound to it");
    }
    // well-formed, so these are the bytes the table counts; no character takes less than one
    if (subject.length() > MAX_BYTES
        || subject.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
      throw new IllegalArgumentException(
          "the subject is longer than " + MAX_BYTES + " bytes: no key can be bound to it");
    }
  }
}
