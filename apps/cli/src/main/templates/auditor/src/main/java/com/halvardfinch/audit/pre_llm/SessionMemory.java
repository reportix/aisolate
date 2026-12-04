package com.halvardfinch.audit.pre_llm;

import com.reportix.aisolate.sdk.AIsolateManager;
import com.reportix.aisolate.sdk.ConversationMemory;
import com.reportix.aisolate.sdk.Description;
import com.reportix.aisolate.sdk.Exchange;
import com.reportix.aisolate.sdk.PastQuestion;
import java.util.List;

/**
 * Tells the model the last three questions of this conversation, so that "and what about last
 * year?" makes sense. AIsolate keeps them: sealed, per person and per conversation, when the
 * airlock keeps conversations (spec.conversations.keep in aisolate.yaml); when it does not, nothing
 * is recalled. Each question is cut to its first 200 characters.
 */
@Description("Remember the conversation")
public final class SessionMemory implements ConversationMemory {
  static final int KEEP = 3;
  static final int MAX_QUESTION_LENGTH = 200;

  @Override
  public int order() {
    return 1;
  }

  @Override
  public void recall(Exchange exchange, AIsolateManager aisolate) {
    List<PastQuestion> asked = exchange.conversation().questions();
    List<String> previous =
        asked.subList(Math.max(0, asked.size() - KEEP), asked.size()).stream()
            .map(question -> shorten(question.text()))
            .toList();
    if (!previous.isEmpty()) {
      exchange.addContext(
          "The user's recent questions, oldest first: " + String.join(" | ", previous));
    }
  }

  static String shorten(String question) {
    return question.codePointCount(0, question.length()) <= MAX_QUESTION_LENGTH
        ? question
        : question.substring(0, question.offsetByCodePoints(0, MAX_QUESTION_LENGTH));
  }
}
