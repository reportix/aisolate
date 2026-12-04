from datetime import UTC, datetime

from aisolate import Conversation, PastQuestion
from support import FakeAIsolateManager, FakeExchange

from halvardfinch_audit.pre_llm.memory import SessionMemory

AT = datetime(2026, 12, 3, 9, 0, tzinfo=UTC)


def asked(*questions: str) -> Conversation:
    return Conversation("a-conversation", tuple(PastQuestion(text, AT) for text in questions))


def test_given_four_earlier_questions_when_recalled_then_the_last_three_oldest_first_each_cut_to_200():
    # Arrange
    following = FakeExchange("and last year?", asked("first", "second", "third", "x" * 250))

    # Act
    SessionMemory().recall(following, FakeAIsolateManager())

    # Assert
    assert following.context == ["The user's recent questions, oldest first: second | third | " + "x" * 200]


def test_given_an_empty_conversation_when_recalled_then_nothing_is_added():
    # Arrange
    first = FakeExchange("Which invoices have no contract?")

    # Act
    SessionMemory().recall(first, FakeAIsolateManager())

    # Assert
    assert first.context == []


def test_given_a_recall_with_questions_when_an_empty_conversation_follows_then_nothing_of_the_first():
    # Arrange
    memory, aisolate = SessionMemory(), FakeAIsolateManager()
    memory.recall(FakeExchange("and last year?", asked("Which invoices have no contract?")), aisolate)
    other = FakeExchange("Payments to related parties above 10,000 EUR?")

    # Act
    memory.recall(other, aisolate)

    # Assert
    assert other.context == []


def test_given_a_question_with_an_emoji_at_the_cut_when_recalled_then_the_emoji_is_whole():
    # Arrange
    following = FakeExchange("and last year?", asked("x" * 199 + "\U0001F600" + "tail"))

    # Act
    SessionMemory().recall(following, FakeAIsolateManager())

    # Assert
    assert following.context == ["The user's recent questions, oldest first: " + "x" * 199 + "\U0001F600"]
