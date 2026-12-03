package com.reportix.aisolate.sdk;

import java.time.Instant;

/** One of the person's earlier questions: the text as typed, and when it was asked. */
public record PastQuestion(String text, Instant at) {}
