package com.reportix.aisolate.sdk;

import java.util.List;

/**
 * The conversation an exchange belongs to, as a handler may read it: its id and the person's
 * earlier questions. AIsolate keeps it, on an airlock that keeps conversations, and records each
 * exchange in it. A handler sees this conversation alone: no call lists the person's other
 * conversations or another person's, and none answers an earlier answer.
 */
public interface Conversation {

  /**
   * The id of a request that names none. No client can send it: an id a request names has eight
   * characters at least.
   */
  String DEFAULT_ID = "default";

  /** The most earlier questions a handler is handed: the last ones. */
  int MAX_QUESTIONS = 20;

  /** The id the request named, or {@value #DEFAULT_ID}. */
  String id();

  /** The person's earlier questions in this conversation, oldest first; the last 20 at most. */
  List<PastQuestion> questions();

  /**
   * An immutable conversation: a null id reads {@value #DEFAULT_ID}, a null list none, more than
   * {@value #MAX_QUESTIONS} questions the last {@value #MAX_QUESTIONS}.
   */
  static Conversation of(String id, List<PastQuestion> questions) {
    record Immutable(String id, List<PastQuestion> questions) implements Conversation {}
    List<PastQuestion> all = questions == null ? List.of() : questions;
    return new Immutable(
        id == null ? DEFAULT_ID : id,
        List.copyOf(all.subList(Math.max(0, all.size() - MAX_QUESTIONS), all.size())));
  }
}
