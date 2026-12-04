package com.reportix.aisolate.identity;

/**
 * How AIsolate folds an e-mail before it compares or stores it. The letters {@code A} to {@code Z}
 * become {@code a} to {@code z} and nothing else changes, so the Python runtimes, which fold the
 * same 26 letters, hold the same two e-mails for one person on every input. Lower-casing by the
 * language's own tables does not give that: the tables are not the same from one language to the
 * other, and they fold letters that only look like a plain one into it.
 *
 * <p>The rule is written twice in Java: here, and in the config library's {@code Names}, which
 * tells an e-mail listed twice by it and keeps its own copy of this fold because neither library
 * depends on the other. A change to one is a change to both.
 */
public final class Emails {

  /**
   * {@code email} with its letters {@code A} to {@code Z} lower-cased; every other character as it
   * is, a capital that is no {@code A} to {@code Z} included, and nothing trimmed.
   */
  public static String lower(String email) {
    char[] folded = email.toCharArray();
    for (int i = 0; i < folded.length; i++) {
      if (folded[i] >= 'A' && folded[i] <= 'Z') {
        folded[i] = (char) (folded[i] + ('a' - 'A'));
      }
    }
    return new String(folded);
  }

  private Emails() {}
}
