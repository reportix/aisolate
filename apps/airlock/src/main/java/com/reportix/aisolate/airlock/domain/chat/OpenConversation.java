package com.reportix.aisolate.airlock.domain.chat;

import com.reportix.aisolate.sdk.Conversation;
import java.time.Instant;
import java.util.List;

/**
 * One exchange's conversation as the pod holds it: what the handlers see, and how the exchange is
 * recorded.
 *
 * <p>Its id and its questions are what the person typed: an implementation's {@code toString} never
 * prints them, and neither does a log line, a span or a metric.
 */
public interface OpenConversation {

  /** The id the request named; null when it named none. The audit line's. */
  String requested();

  /** What a handler sees: the requested id or "default", and the earlier questions. */
  Conversation view();

  /**
   * After the audit line, for an exchange that was answered. Never throws.
   *
   * @param at when the exchange began: the audit line's {@code ts}
   * @param traceId the audit line's {@code trace_id}; null where nothing traces
   * @param question the question as the person typed it
   */
  void record(Instant at, String traceId, String question);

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
      public void record(Instant at, String traceId, String question) {}
    };
  }
}
