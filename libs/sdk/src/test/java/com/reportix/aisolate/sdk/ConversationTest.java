package com.reportix.aisolate.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ConversationTest {

  private static final Instant FIRST_ASKED = Instant.parse("2026-12-01T09:00:00Z");

  @Test
  void givenNoId_whenBuilt_thenTheDefaultConversationWithoutQuestions() {
    // Arrange: nothing to arrange, the nulls are the input

    // Act
    Conversation conversation = Conversation.of(null, null);

    // Assert
    assertThat(conversation)
        .extracting(Conversation::id, Conversation::questions)
        .containsExactly("default", List.of());
  }

  @Test
  void givenQuestions_whenBuilt_thenAnImmutableCopyOldestFirst() {
    // Arrange
    List<PastQuestion> asked = new ArrayList<>(List.of(question(1), question(2)));

    // Act
    Conversation conversation = Conversation.of("abcdefgh", asked);
    asked.add(question(3));

    // Assert
    assertThat(conversation.questions()).containsExactly(question(1), question(2));
    assertThatThrownBy(() -> conversation.questions().add(question(4)))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void givenTwentyFiveQuestions_whenBuilt_thenTheLastTwenty() {
    // Arrange
    List<PastQuestion> asked = questions(1, 25);

    // Act
    Conversation conversation = Conversation.of("abcdefgh", asked);

    // Assert
    assertThat(conversation.questions()).containsExactlyElementsOf(questions(6, 25));
  }

  @Test
  void givenAMemoryThatOnlyRecalls_whenItRemembers_thenNothingHappens() {
    // Arrange: compiles only while remember is optional
    ConversationMemory recallOnly =
        new ConversationMemory() {
          @Override
          public void recall(Exchange exchange, AIsolateManager aisolate) {}
        };

    // Act / Assert
    assertThatCode(() -> recallOnly.remember(null, null, null)).doesNotThrowAnyException();
  }

  private static PastQuestion question(int number) {
    return new PastQuestion("question " + number, FIRST_ASKED.plusSeconds(60L * number));
  }

  private static List<PastQuestion> questions(int first, int last) {
    return IntStream.rangeClosed(first, last).mapToObj(ConversationTest::question).toList();
  }
}
