package com.reportix.aisolate.airlock.domain.chat.audit;

/**
 * How a request reached the airlock, as its audit line names it: on the chat endpoint, or in
 * OpenAI's chat completion format. The line writes each field only when it is set, so a line of the
 * chat endpoint keeps the bytes it had before OpenAI's format.
 *
 * @param format {@code openai} for a request in OpenAI's format; null for the chat endpoint's
 * @param callerSystemText {@code ignored} when such a request held a system or developer message,
 *     which the exchange never reads; null otherwise
 */
public record RequestFormat(String format, String callerSystemText) {

  /** The chat endpoint's: its lines carry neither field. */
  public static final RequestFormat CHAT = new RequestFormat(null, null);

  /**
   * A request in OpenAI's format.
   *
   * @param sentSystemText whether its body held a system or developer message
   */
  public static RequestFormat openAi(boolean sentSystemText) {
    return new RequestFormat("openai", sentSystemText ? "ignored" : null);
  }
}
