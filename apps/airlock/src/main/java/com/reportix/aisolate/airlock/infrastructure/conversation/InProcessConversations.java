package com.reportix.aisolate.airlock.infrastructure.conversation;

import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.sdk.Conversation;
import com.reportix.aisolate.sdk.PastQuestion;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * The pod's own memory of conversations, for an airlock that keeps them in a pod given no backend:
 * each conversation by the person's subject and its id, its last {@value
 * Conversation#MAX_QUESTIONS} questions, at most {@value #MAX_CONVERSATIONS} conversations. Full,
 * the idlest goes first: the one whose last record is oldest, an open alone being no use of it. A
 * restart empties it. Thread-safe: one instance serves every exchange.
 */
public final class InProcessConversations {

  /** The pod's memory stays bounded whoever asks. */
  static final int MAX_CONVERSATIONS = 1_000;

  /** In the order of their last record, the idlest first. Guarded by itself. */
  private final LinkedHashMap<Key, Deque<PastQuestion>> conversations = new LinkedHashMap<>();

  private record Key(String subject, String id) {}

  /**
   * The conversation as it stands now: a later record of another exchange is not in this one's
   * view.
   *
   * @param subject the person's, from their token
   * @param requested the id the request named; null for none, which is {@value
   *     Conversation#DEFAULT_ID}
   */
  public OpenConversation open(String subject, String requested) {
    Key key = new Key(subject, requested == null ? Conversation.DEFAULT_ID : requested);
    List<PastQuestion> questions;
    synchronized (conversations) {
      Deque<PastQuestion> kept = conversations.get(key);
      questions = kept == null ? List.of() : List.copyOf(kept);
    }
    return new Kept(key, requested, Conversation.of(requested, questions));
  }

  private void record(Key key, PastQuestion question) {
    synchronized (conversations) {
      // Taken out and put back: the conversation recorded last is the least idle.
      Deque<PastQuestion> kept = conversations.remove(key);
      if (kept == null) {
        kept = new ArrayDeque<>();
      }
      kept.addLast(question);
      if (kept.size() > Conversation.MAX_QUESTIONS) {
        kept.removeFirst();
      }
      conversations.put(key, kept);
      if (conversations.size() > MAX_CONVERSATIONS) {
        Iterator<Key> idlest = conversations.keySet().iterator();
        idlest.next();
        idlest.remove();
      }
    }
  }

  /** Not a record: its toString would print the id and the person's questions. */
  private final class Kept implements OpenConversation {

    private final Key key;
    private final String requested;
    private final Conversation view;

    private Kept(Key key, String requested, Conversation view) {
      this.key = key;
      this.requested = requested;
      this.view = view;
    }

    @Override
    public String requested() {
      return requested;
    }

    @Override
    public Conversation view() {
      return view;
    }

    /** The answer is not kept: a handler is handed questions alone, and nothing here reads one. */
    @Override
    public void record(Instant at, String traceId, String question, String answer) {
      InProcessConversations.this.record(key, new PastQuestion(question, at));
    }
  }
}
