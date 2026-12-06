package com.reportix.aisolate.airlock.domain.chat;

import java.util.Set;
import lombok.Getter;

/**
 * The tool returned an error result (a data source that refused or could not be reached, invalid
 * arguments, an unknown tool), or the tool server could not be asked; for a borrowed tool, its
 * lending airlock did not lend it, could not be reached, or did not answer the call.
 */
@Getter
public class ToolCallFailedException extends RuntimeException {

  public static final String LOGIN_REFUSED = "login_refused";
  public static final String UNREACHABLE = "unreachable";
  public static final String FAILED = "failed";

  /** A borrowed tool its lending airlock does not lend this airlock, or no longer does. */
  public static final String NOT_LENT = "not_lent";

  /** A borrowed tool whose lending airlock could not be reached. */
  public static final String LENDER_UNREACHABLE = "lender_unreachable";

  /** A borrowed call past the person's calls per minute at its lending airlock. */
  public static final String LIMIT = "limit";

  /** The tool server could not be asked: all its caller learns, whatever the cause said. */
  public static final String SERVER_UNREACHABLE = "the tool server could not be reached";

  /** The tool server refused the request, its bearer or its pin. */
  public static final String SERVER_REJECTED = "the tool server rejected the request";

  /** What the model is told of a borrowed call that is {@code not_lent}. */
  public static final String NO_LONGER_LENT = "the tool is no longer lent to this airlock";

  /** What the model is told of a borrowed call that is {@code lender_unreachable}. */
  public static final String LENDER_UNREACHABLE_SENTENCE =
      "the lending airlock could not be reached";

  /** What the model is told of a borrowed call its lending airlock did not answer as decided. */
  public static final String LENDER_FAILED = "the lending airlock could not answer the call";

  private static final Set<String> CATEGORIES = Set.of(LOGIN_REFUSED, UNREACHABLE, FAILED);

  /** A tool server's three, and the three the borrowing pod alone gives. */
  private static final Set<String> WORDS =
      Set.of(LOGIN_REFUSED, UNREACHABLE, FAILED, NOT_LENT, LENDER_UNREACHABLE, LIMIT);

  /**
   * {@code login_refused}, {@code unreachable} or {@code failed}, and for a borrowed call {@code
   * not_lent}, {@code lender_unreachable} or {@code limit}: all the chat and audit learn.
   */
  private final String error;

  /** The data source the tool server named; null when it named none. */
  private final String dataSource;

  public ToolCallFailedException(String message) {
    this(message, FAILED, null);
  }

  /**
   * @param error the tool server's category; anything but the three known ones is {@code failed}
   */
  public ToolCallFailedException(String message, Object error, Object dataSource) {
    super(message);
    this.error = categoryOf(error);
    this.dataSource = dataSource instanceof String id ? id : null;
  }

  /** The word as given: the one constructor that takes the borrowing pod's words. */
  private ToolCallFailedException(String message, String word) {
    super(message);
    this.error = word;
    this.dataSource = null;
  }

  /**
   * A borrowed call's failure, with no data source: the lending entry answers a failed call with
   * its text alone.
   *
   * @param sentence what the model is told after {@code Error: }
   * @param error one of the six words
   * @throws IllegalArgumentException for any other word, which no reader of the line knows
   */
  public static ToolCallFailedException borrowed(String sentence, String error) {
    if (error == null || !WORDS.contains(error)) {
      throw new IllegalArgumentException("not an error word of a tool call: " + error);
    }
    return new ToolCallFailedException(sentence, error);
  }

  /**
   * A tool server's category as the audit records it: one of the three, else {@code failed}. The
   * borrowing pod's words are not among them: a tool server that sent one would pass for a lender.
   */
  public static String categoryOf(Object error) {
    return error instanceof String known && CATEGORIES.contains(known) ? known : FAILED;
  }

  /**
   * The data source could not be read: the user should hear so, not "I don't know". A lending
   * airlock not reached, or a tool it no longer lends, is a source the exchange could not read.
   */
  public boolean dataUnreadable() {
    return LOGIN_REFUSED.equals(error)
        || UNREACHABLE.equals(error)
        || LENDER_UNREACHABLE.equals(error)
        || NOT_LENT.equals(error);
  }
}
