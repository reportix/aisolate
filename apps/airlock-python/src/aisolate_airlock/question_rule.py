"""What a question must be to reach an exchange, whichever way it came (``QuestionRule``): the chat endpoint holds its
``message`` to it, and a request in OpenAI's format its question and each earlier one. An earlier question the caller
carries is held to it as well, since a stored one could never be otherwise and a handler reads both alike."""

from aisolate_airlock.answer_format import java_strip

MAX_LENGTH = 4000
"""One question, not a document: the platform's bound keeps a single request off the model for minutes. In UTF-16
units, as Java's ``String.length()`` and the chat endpoint's ``@Size`` count."""


def admits(text: str) -> bool:
    """Whether ``text`` is a question an airlock takes: not blank as the chat endpoint's ``@NotBlank`` judges it, which
    calls ``String.isBlank``, so as :func:`java_strip` strips (an em space is blank, a no-break space is not), and at
    most :data:`MAX_LENGTH` UTF-16 units, a character outside the Basic Multilingual Plane two and a lone surrogate
    one, where ``len`` would count code points."""
    return bool(java_strip(text)) and len(text.encode("utf-16-le", "surrogatepass")) // 2 <= MAX_LENGTH
