package com.aldermoor.ehr.pre_llm;

import static org.assertj.core.api.Assertions.assertThat;

import com.aldermoor.ehr.support.FakeAIsolateManager;
import com.aldermoor.ehr.support.FakeExchange;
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
    FakeExchange first = new FakeExchange("What was Julian's last troponin?");

    // Act
    memory.recall(first, aisolate);

    // Assert
    assertThat(first.context).isEmpty();
  }

  @Test
  void givenARecallWithQuestions_whenAnEmptyConversationFollows_thenNothingOfTheFirst() {
    // Arrange
    memory.recall(
        new FakeExchange("and last year?", asked("What was Julian's last troponin?")), aisolate);
    FakeExchange other = new FakeExchange("Average blood pressure by age group?");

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
