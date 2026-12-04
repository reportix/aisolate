package com.halvardfinch.audit.pre_llm;

import static org.assertj.core.api.Assertions.assertThat;

import com.halvardfinch.audit.support.FakeAIsolateManager;
import com.halvardfinch.audit.support.FakeExchange;
import com.reportix.aisolate.sdk.Conversation;
import com.reportix.aisolate.sdk.PastQuestion;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class SessionMemoryTest {

  private static final Instant AT = Instant.parse("2026-12-03T09:00:00Z");

  private final SessionMemory memory = new SessionMemory();
  private final FakeAIsolateManager aisolate = new FakeAIsolateManager();

  private static Conversation asked(String... questions) {
    List<PastQuestion> past = Stream.of(questions).map(text -> new PastQuestion(text, AT)).toList();
    return Conversation.of("a-conversation", past);
  }

  @Test
  void givenFourEarlierQuestions_whenRecalled_thenTheLastThreeOldestFirstEachCutTo200() {
    // Arrange
    FakeExchange next =
        new FakeExchange("and last year?", asked("first", "second", "third", "x".repeat(250)));

    // Act
    memory.recall(next, aisolate);

    // Assert
    assertThat(next.context)
        .containsExactly(
            "The user's recent questions, oldest first: second | third | " + "x".repeat(200));
  }

  @Test
  void givenAnEmptyConversation_whenRecalled_thenNothingIsAdded() {
    // Arrange
    FakeExchange first = new FakeExchange("Which invoices have no contract?");

    // Act
    memory.recall(first, aisolate);

    // Assert
    assertThat(first.context).isEmpty();
  }

  @Test
  void givenARecallWithQuestions_whenAnEmptyConversationFollows_thenNothingOfTheFirst() {
    // Arrange
    memory.recall(
        new FakeExchange("and last year?", asked("Which invoices have no contract?")), aisolate);
    FakeExchange other = new FakeExchange("Payments to related parties above 10,000 EUR?");

    // Act
    memory.recall(other, aisolate);

    // Assert
    assertThat(other.context).isEmpty();
  }

  @Test
  void givenAQuestionWithAnEmojiAtTheCut_whenRecalled_thenTheEmojiIsWhole() {
    // Arrange
    FakeExchange next =
        new FakeExchange("and last year?", asked("x".repeat(199) + "\uD83D\uDE00" + "tail"));

    // Act
    memory.recall(next, aisolate);

    // Assert
    assertThat(next.context)
        .containsExactly(
            "The user's recent questions, oldest first: " + "x".repeat(199) + "\uD83D\uDE00");
  }
}
