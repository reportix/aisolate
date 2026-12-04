package com.reportix.aisolate.sdk;

import java.time.Instant;

/**
 * One of the person's earlier questions: the text as typed, and when it was asked.
 *
 * @param text the question as typed
 * @param at when it was asked; null in a conversation the caller carries in its request, as
 *     OpenAI's chat completion format does, which says no time
 */
public record PastQuestion(String text, Instant at) {}
