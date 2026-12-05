package com.reportix.aisolate.airlock.domain.chat;

/**
 * What a question must be to reach an exchange, whichever way it came: the chat endpoint holds its
 * {@code message} to it through its annotations, and a request in OpenAI's format holds its
 * question and each earlier one to it through {@link #admits}. An earlier question the caller
 * carries is held to it as well, since a stored one could never be otherwise and a handler reads
 * both alike.
 */
public final class QuestionRule {

  /**
   * One question, not a document: the platform's bound keeps a single request off the model for
   * minutes. In UTF-16 units, as {@code String.length()} and the chat endpoint's {@code @Size}
   * count.
   */
  public static final int MAX_LENGTH = 4000;

  private QuestionRule() {}

  /**
   * Whether {@code text} is a question an airlock takes: not blank as the chat endpoint's
   * {@code @NotBlank} judges it, and at most {@value #MAX_LENGTH} UTF-16 units. Hibernate
   * Validator's {@code @NotBlank} calls {@link String#isBlank()}, so blank is {@link
   * Character#isWhitespace(int)}'s: EM SPACE is blank, NO-BREAK SPACE is not. {@code
   * CompletionRequestTest} feeds the same texts to both and fails where they part.
   */
  public static boolean admits(String text) {
    return !text.isBlank() && text.length() <= MAX_LENGTH;
  }
}
