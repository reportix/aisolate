package com.reportix.aisolate.airlock.infrastructure.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.airlock.domain.chat.OpenConversation;
import com.reportix.aisolate.sdk.PastQuestion;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The pod's own memory: bounded, the idlest conversation evicted first, safe across exchanges. */
class InProcessConversationsTest {

  private static final Instant AT = Instant.parse("2026-12-03T10:15:30.123Z");

  /** An exchange's answer document, which the pod's own memory takes and does not keep. */
  private static final String ANSWER = "{\"answer\":\"Three months.\",\"dont_know\":false}";

  private final InProcessConversations memory = new InProcessConversations();

  @Test
  void givenAThousandAndOneConversations_whenTheLastIsRecorded_thenTheIdlestIsGone() {
    // Arrange: a full memory, conversation-0 recorded again, conversation-1 only opened since
    for (int n = 0; n < InProcessConversations.MAX_CONVERSATIONS; n++) {
      recordIn("conversation-" + n, "Question " + n);
    }
    recordIn("conversation-0", "Question 0, again");
    memory.open("u-1", "conversation-1");

    // Act
    recordIn("conversation-" + InProcessConversations.MAX_CONVERSATIONS, "One too many");

    // Assert: the one whose last record is oldest went, whatever was opened or recorded first
    assertThat(questionsOf("conversation-1")).isEmpty();
    assertThat(questionsOf("conversation-0")).containsExactly("Question 0", "Question 0, again");
    assertThat(questionsOf("conversation-2")).containsExactly("Question 2");
    assertThat(questionsOf("conversation-" + InProcessConversations.MAX_CONVERSATIONS))
        .containsExactly("One too many");
  }

  @Test
  void givenEightRecordsAtOnce_whenOpened_thenAllEight() throws Exception {
    // Arrange: eight exchanges of one conversation, each with the conversation it opened
    CyclicBarrier together = new CyclicBarrier(8);
    List<OpenConversation> opened =
        IntStream.range(0, 8).mapToObj(n -> memory.open("u-1", "conversation-8")).toList();

    // Act
    try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
      List<Future<?>> records =
          IntStream.range(0, 8)
              .<Future<?>>mapToObj(n ->
                  threads.submit(() -> {
                    together.await();
                    opened.get(n).record(AT, null, "Question " + n, ANSWER);
                    return null;
                  }))
              .toList();
      for (Future<?> record : records) {
        record.get();
      }
    }

    // Assert
    assertThat(questionsOf("conversation-8"))
        .containsExactlyInAnyOrderElementsOf(
            IntStream.range(0, 8).mapToObj(n -> "Question " + n).toList());
  }

  @Test
  void givenAnOpenConversation_whenAnotherExchangeIsRecordedInIt_thenItsViewStaysAsItWasOpened() {
    // Arrange: a handler of the first exchange still reading its view
    OpenConversation first = memory.open("u-1", "conversation-v");
    first.record(AT, null, "What is my notice period?", ANSWER);
    OpenConversation second = memory.open("u-1", "conversation-v");

    // Act
    second.record(AT, null, "And for a manager?", null);

    // Assert
    assertThat(first.view().questions()).isEmpty();
    assertThat(second.view().questions())
        .extracting(PastQuestion::text)
        .containsExactly("What is my notice period?");
    assertThat(questionsOf("conversation-v"))
        .containsExactly("What is my notice period?", "And for a manager?");
  }

  private void recordIn(String id, String question) {
    memory.open("u-1", id).record(AT, null, question, ANSWER);
  }

  private List<String> questionsOf(String id) {
    return memory.open("u-1", id).view().questions().stream().map(PastQuestion::text).toList();
  }
}
