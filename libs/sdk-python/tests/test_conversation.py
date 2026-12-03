import dataclasses

import pytest

from aisolate import Conversation


def test_given_no_arguments_when_a_conversation_is_built_then_default_and_empty() -> None:
    # Arrange / Act
    conversation = Conversation()

    # Assert
    assert conversation == Conversation("default", ())
    with pytest.raises(dataclasses.FrozenInstanceError):
        conversation.id = "abcdefgh"
