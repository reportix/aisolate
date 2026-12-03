import dataclasses
from datetime import UTC, datetime, timedelta

import pytest

from aisolate import Conversation, PastQuestion


def test_given_no_arguments_when_a_conversation_is_built_then_default_and_empty() -> None:
    # Arrange / Act
    conversation = Conversation()

    # Assert
    assert conversation == Conversation("default", ())
    with pytest.raises(dataclasses.FrozenInstanceError):
        conversation.id = "abcdefgh"


@pytest.mark.parametrize(("asked", "kept"), [(0, 0), (1, 1), (20, 20), (21, 20), (25, 20)])
def test_given_questions_when_a_conversation_is_built_then_a_tuple_of_the_last_twenty(asked: int, kept: int) -> None:
    # Arrange: a list, oldest first, each asked a minute after the one before
    first = datetime(2026, 12, 3, 10, 0, tzinfo=UTC)
    questions = [PastQuestion(f"Question {n}", first + timedelta(minutes=n)) for n in range(1, asked + 1)]

    # Act
    conversation = Conversation("abcdefgh", questions)

    # Assert
    assert isinstance(conversation.questions, tuple)
    assert conversation.questions == tuple(questions[asked - kept:])
    assert all(q.at.utcoffset() == timedelta(0) for q in conversation.questions)
