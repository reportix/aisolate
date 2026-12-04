from aisolate import AIsolateManager, Exchange, memory

KEEP = 3
MAX_QUESTION_LENGTH = 200


@memory(order=1, description="Remember the conversation")
class SessionMemory:
    """Tells the model the last three questions of this conversation, so that "and what about last year?"
    makes sense. AIsolate keeps them: sealed, per person and per conversation, when the airlock keeps
    conversations (spec.conversations.keep in aisolate.yaml); when it does not, nothing is recalled. Each
    question is cut to its first 200 characters."""

    def recall(self, exchange: Exchange, aisolate: AIsolateManager) -> None:
        previous = [shorten(question.text) for question in exchange.conversation.questions[-KEEP:]]
        if previous:
            exchange.add_context("The user's recent questions, oldest first: " + " | ".join(previous))


def shorten(question: str) -> str:
    return question[:MAX_QUESTION_LENGTH]
