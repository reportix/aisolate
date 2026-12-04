"""The pod's own memory: bounded, the idlest conversation evicted first, safe across exchanges."""

import asyncio
import threading
from datetime import UTC, datetime

import pytest

from aisolate_airlock.conversations import InProcessConversations

pytestmark = pytest.mark.anyio
AT = datetime(2026, 12, 3, 10, 15, 30, 123000, tzinfo=UTC)


async def test_given_a_thousand_and_one_conversations_when_the_last_is_recorded_then_the_idlest_is_gone():
    # Arrange: a full memory, conversation-0 recorded again, conversation-1 only opened since
    memory = InProcessConversations()
    for n in range(InProcessConversations.MAX_CONVERSATIONS):
        await _record_in(memory, f"conversation-{n}", f"Question {n}")
    await _record_in(memory, "conversation-0", "Question 0, again")
    memory.open("u-1", "conversation-1")

    # Act
    await _record_in(memory, f"conversation-{InProcessConversations.MAX_CONVERSATIONS}", "One too many")

    # Assert: the one whose last record is oldest went, whatever was opened or recorded first
    assert _questions_of(memory, "conversation-1") == []
    assert _questions_of(memory, "conversation-0") == ["Question 0", "Question 0, again"]
    assert _questions_of(memory, "conversation-2") == ["Question 2"]
    assert _questions_of(memory, f"conversation-{InProcessConversations.MAX_CONVERSATIONS}") == ["One too many"]


def test_given_eight_records_at_once_when_opened_then_all_eight():
    # Arrange: eight exchanges of one conversation, each with the conversation it opened
    memory = InProcessConversations()
    opened = [memory.open("u-1", "conversation-8") for _ in range(8)]
    together = threading.Barrier(8)

    def record(n: int) -> None:
        together.wait()
        asyncio.run(opened[n].record(AT, None, f"Question {n}", None))

    threads = [threading.Thread(target=record, args=(n,)) for n in range(8)]

    # Act
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()

    # Assert
    assert sorted(_questions_of(memory, "conversation-8")) == sorted(f"Question {n}" for n in range(8))


async def test_given_an_open_conversation_when_another_exchange_is_recorded_in_it_then_its_view_stays_as_it_was_opened():
    # Arrange: a handler of the first exchange still reading its view
    memory = InProcessConversations()
    first = memory.open("u-1", "conversation-v")
    await first.record(AT, None, "What is my notice period?", '{"answer":"Three months."}')
    second = memory.open("u-1", "conversation-v")

    # Act
    await second.record(AT, None, "And for a manager?", None)

    # Assert
    assert first.view.questions == ()
    assert [q.text for q in second.view.questions] == ["What is my notice period?"]
    assert _questions_of(memory, "conversation-v") == ["What is my notice period?", "And for a manager?"]


async def _record_in(memory: InProcessConversations, id: str, question: str) -> None:
    await memory.open("u-1", id).record(AT, None, question, None)


def _questions_of(memory: InProcessConversations, id: str) -> list[str]:
    return [q.text for q in memory.open("u-1", id).view.questions]
