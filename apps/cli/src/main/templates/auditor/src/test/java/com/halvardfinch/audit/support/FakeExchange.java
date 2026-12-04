package com.halvardfinch.audit.support;

import com.reportix.aisolate.sdk.Conversation;
import com.reportix.aisolate.sdk.Evidence;
import com.reportix.aisolate.sdk.Exchange;
import com.reportix.aisolate.sdk.Passage;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** A hand-written {@link Exchange} for handler tests: records what a handler adds. */
public final class FakeExchange implements Exchange {

  private final String question;
  private final Conversation conversation;
  public final List<String> context = new ArrayList<>();
  public final List<Evidence> evidence = new ArrayList<>();

  /** An exchange in the empty conversation {@code default}, as on an airlock keeping none. */
  public FakeExchange(String question) {
    this(question, Conversation.of(Conversation.DEFAULT_ID, List.of()));
  }

  /** An exchange in {@code conversation}, its earlier questions already asked. */
  public FakeExchange(String question, Conversation conversation) {
    this.question = question;
    this.conversation = Objects.requireNonNull(conversation, "conversation");
  }

  @Override
  public String question() {
    return question;
  }

  @Override
  public Conversation conversation() {
    return conversation;
  }

  @Override
  public String addEvidence(String source, List<Passage> passages) {
    if (passages.isEmpty()) {
      return null;
    }
    String id = "ev-" + (evidence.size() + 1);
    evidence.add(new Evidence(id, source, passages.toString()));
    return id;
  }

  @Override
  public void addContext(String text) {
    context.add(text);
  }

  @Override
  public List<Evidence> evidence() {
    return evidence;
  }
}
