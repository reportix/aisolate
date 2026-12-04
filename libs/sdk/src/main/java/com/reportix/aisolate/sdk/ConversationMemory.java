package com.reportix.aisolate.sdk;

/**
 * What the model is told of the conversation so far. AIsolate keeps the conversation, when the
 * airlock says so, and records each exchange in it itself; a memory reads it from {@link
 * Exchange#conversation()} and decides in {@link #recall} what the model is told. {@link #remember}
 * is there for a memory that keeps something of its own. Found like a {@link ToolPlugin}: every
 * concrete class implementing it is one. One instance serves every exchange of the airlock,
 * concurrently: keep it thread-safe.
 */
public interface ConversationMemory {

  /**
   * Before the model, after the context preparators: add what the conversation says, as context.
   */
  void recall(Exchange exchange, AIsolateManager aisolate);

  /**
   * After the answer went out, whatever the verdicts were, for what this memory keeps of its own:
   * AIsolate records the exchange without it. Failures are logged, nothing else.
   */
  default void remember(Exchange exchange, Answer answer, AIsolateManager aisolate) {}

  /** Where it runs among the airlock's conversation memories: ascending, then by class name. */
  default int order() {
    return 0;
  }
}
