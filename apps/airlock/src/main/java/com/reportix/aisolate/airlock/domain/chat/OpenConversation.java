package com.reportix.aisolate.airlock.domain.chat;

import com.reportix.aisolate.sdk.Conversation;
import com.reportix.aisolate.sdk.PastQuestion;
import java.time.Instant;
import java.util.List;

/**
 * One exchange's conversation as the pod holds it: what the handlers see, and how the exchange is
 * recorded.
 *
 * <p>Its id and its questions are what the person typed, and the answers it records what they were
 * told: an implementation's {@code toString} never prints them, and neither does a log line, a span
 * or a metric.
 *
 * <p>None of its methods throws, and {@link #view()} is never null: the backend or the pod's memory
 * failing behind it is the implementation's to absorb, since memory never fails an exchange. The
 * exchange takes the view before any handler runs and fails there on a null one, at its cause
 * rather than inside a developer's memory handler.
 */
public interface OpenConversation {

  /** The id the request named; null when it named none. The audit line's. Never throws. */
  String requested();

  /**
   * What a handler sees: the requested id or "default", and the earlier questions. Never null,
   * never throws: an empty conversation when none could be opened.
   */
  Conversation view();

  /**
   * After the audit line, for an exchange that was answered. Never throws.
   *
   * @param at when the exchange began: the audit line's {@code ts}
   * @param traceId the audit line's {@code trace_id}; null where nothing traces
   * @param question the question as the person typed it
   * @param answer the exchange's JSON answer document, the one a caller asking for JSON is sent,
   *     byte for byte once encoded in UTF-8; null when there is none to keep
   */
  void record(Instant at, String traceId, String question, String answer);

  /** An airlock that keeps none: empty, and nothing is recorded. */
  static OpenConversation none(String requested) {
    Conversation view = Conversation.of(requested, List.of());
    // Not a record: its toString would print the id.
    return new OpenConversation() {
      @Override
      public String requested() {
        return requested;
      }

      @Override
      public Conversation view() {
        return view;
      }

      @Override
      public void record(Instant at, String traceId, String question, String answer) {}
    };
  }

  /**
   * A conversation the caller carries in its request, as OpenAI's format does: it names none, so
   * its id reads "default", and its earlier questions come without the time each was asked. Nothing
   * is recorded: the caller keeps it, not the airlock.
   *
   * @param earlierQuestions the earlier questions, oldest first; the last 20 are kept
   */
  static OpenConversation carried(List<String> earlierQuestions) {
    Conversation view =
        Conversation.of(
            null, earlierQuestions.stream().map(text -> new PastQuestion(text, null)).toList());
    // Not a record: its toString would print the questions.
    return new OpenConversation() {
      @Override
      public String requested() {
        return null;
      }

      @Override
      public Conversation view() {
        return view;
      }

      @Override
      public void record(Instant at, String traceId, String question, String answer) {}
    };
  }
}
