"""JSON written as the Java airlock's Jackson writes it: compact, keys in insertion order, non-ASCII
unescaped, control characters as upper-case ``\\u00XX``, a decimal as ``BigDecimal.toString``; and read as
Jackson 3.3 reads it, within its reader's limits.

Every line the two runtimes must agree on byte for byte (the audit line, ``rows_hash``, the SSE
frames, what the model is shown) goes through :func:`dumps`. What the Java airlock reads with Jackson, the
chat request, the open's answer and OpenAI's chat completion request, goes through :func:`read_request`,
:func:`read_answer` and :func:`read_completion_request`.
"""

import codecs
import decimal
import json
import math
import re

# json.dumps writes \u001f; Jackson writes \u001F. An escaped backslash before it is not an escape.
_LOWER_HEX = re.compile(r"(?<!\\)((?:\\\\)*)\\u00([0-9a-f]{2})")


def _string(text: str) -> str:
    return _LOWER_HEX.sub(lambda m: m.group(1) + "\\u00" + m.group(2).upper(),
                          json.dumps(text, ensure_ascii=False))


def _double(x: float) -> str:
    if math.isnan(x) or math.isinf(x):
        return '"NaN"' if math.isnan(x) else ('"Infinity"' if x > 0 else '"-Infinity"')
    if x == 0 or 1e-3 <= abs(x) < 1e7:
        return repr(x)
    # Double.toString: the same shortest digits as repr, written d.dddE<exp> outside [1e-3, 1e7).
    sign, digits, exponent = decimal.Decimal(repr(x)).normalize().as_tuple()
    if len(digits) == 1:  # Java then takes the closest two-digit decimal: 5e-324 is 4.9E-324
        sign, digits, exponent = decimal.Decimal(f"{decimal.Decimal(x):.1e}").normalize().as_tuple()
    mantissa = "".join(map(str, digits))
    return ("-" if sign else "") + mantissa[0] + "." + (mantissa[1:] or "0") + "E" + str(len(digits) + exponent - 1)


def _java_order(item) -> bytes:
    """A key as Java's ``String`` orders it, by UTF-16 code unit: a ``TreeMap`` and Jackson's sorted map entries both
    do. Python's own order is by code point, which puts a key outside the Basic Multilingual Plane after U+FFFF where
    Java puts its surrogates before U+E000."""
    return str(item[0]).encode("utf-16-be", "surrogatepass")


class _Written(str):
    """Text already written, waiting on :func:`dumps`'s stack for its place among the values."""


def dumps(value, sort_keys: bool = False) -> str:
    """Iterative, so that no depth the reader takes can exhaust the stack: a tool's result is read up to 500 levels
    (:data:`MAX_DEPTH`), and what was read is written again, its rows hashed and shown to the model."""
    written: list[str] = []
    pending: list = [value]
    while pending:
        item = pending.pop()
        if type(item) is _Written:
            written.append(item)
        elif isinstance(item, dict):
            items = sorted(item.items(), key=_java_order) if sort_keys else list(item.items())
            pending.append(_Written("}"))
            for at in range(len(items) - 1, -1, -1):
                name, member = items[at]
                pending.append(member)
                pending.append(_Written(("," if at else "") + _string(str(name)) + ":"))
            pending.append(_Written("{"))
        elif isinstance(item, (list, tuple)):
            pending.append(_Written("]"))
            for at in range(len(item) - 1, -1, -1):
                pending.append(item[at])
                if at:
                    pending.append(_Written(","))
            pending.append(_Written("["))
        else:
            written.append(_scalar(item))
    return "".join(written)


def _scalar(value) -> str:
    if value is None:
        return "null"
    if value is True:
        return "true"
    if value is False:
        return "false"
    if isinstance(value, str):
        return _string(value)
    if isinstance(value, int):
        return str(value)
    if isinstance(value, decimal.Decimal):
        return str(value.copy_abs() if value.is_zero() else value)  # BigDecimal has no negative zero
    if isinstance(value, float):
        return _double(value)
    raise TypeError(f"not JSON: {type(value).__name__}")


def loads(text: str):
    """As the airlock reads a tool result: exact decimals, never floats."""
    return json.loads(text, parse_float=decimal.Decimal)


def utf8_text(text: str) -> str:
    """The text as Java writes a String as UTF-8 (``String.getBytes``, its logger, ``BodyPublishers.ofString``): a lone
    surrogate, which UTF-8 cannot hold, becomes ``?``."""
    return _SURROGATE.sub("?", text)


def dumps_utf8(value) -> str:
    """:func:`dumps`, as Jackson's UTF-8 generator writes it, the JSON answer Spring MVC sends: text that UTF-8 holds
    whole. A high and a low surrogate that two strings brought together are one character, as Java's UTF-16 holds
    them; a lone surrogate, which UTF-8 cannot hold, is its escape (``\\uD800``). Encoded, these are the bytes the
    Java airlock writes."""
    joined = dumps(value).encode("utf-16-le", "surrogatepass").decode("utf-16-le", "surrogatepass")
    return _SURROGATE.sub(lambda m: "\\u%04X" % ord(m.group()), joined)


def utf8_body(value) -> bytes:
    """A request body as Jackson's UTF-8 generator writes it: compact, non-ASCII as UTF-8, and a lone surrogate, which
    UTF-8 cannot hold, as its escape (``\\uD800``)."""
    text = json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    return _SURROGATE.sub(lambda m: "\\u%04X" % ord(m.group()), text).encode("utf-8")


_SURROGATE = re.compile("[\ud800-\udfff]")

# The limits of Jackson 3.3.0's reader (StreamReadConstraints' defaults, which neither Java reader changes): no limit
# on a document's length or its tokens. Each was measured on the Java airlock's chat request and on the answer
# BackendConversations reads.
MAX_DEPTH = 500
"""Levels of objects and lists, the outermost one counted."""
MAX_NUMBER_DIGITS = 1_000
"""A number's digits, of its integer, its fraction and its exponent; its sign, dot and e are not counted."""
MAX_NAME = 50_000
"""A name, decoded: in UTF-8 bytes where Jackson reads bytes (the request), in UTF-16 units where it reads text (the
open's answer)."""
MAX_STRING = 100_000_000
"""A string, decoded, in UTF-16 units: checked where Jackson reads it, so not in the request, whose ignored keys
Jackson skips unread."""

# What a number's source text holds beside its digits.
_NOT_DIGITS = str.maketrans("", "", "+-.eE")


def read_request(body: bytes):
    """The chat request as the Java airlock's Jackson reads it: ValueError for a body it refuses (no JSON, NaN or
    Infinity, or past one of the reader's limits), every number as its source text, as Jackson coerces a scalar into a
    String field. UTF-8, -16 or -32, with a byte-order mark or without, as json.loads detects it and as Jackson
    detects it; decoded strictly, since Jackson refuses bytes that are no UTF-8 wherever they stand, an encoded
    surrogate and an ignored value's too. Strictly in UTF-16 as well, where Jackson does not: an unpaired surrogate
    there is refused here and replaced by U+FFFD in Java, a difference conformance/README.md records."""
    value = _parse(body.decode(json.detect_encoding(body)), _digits)
    _walk(value, _utf8_length, strings=False)
    return value


def read_text(text: str):
    """A JSON text as Jackson 3.3 reads one from a string, as the door reads its request once decoded strictly:
    ValueError for a text it refuses (no JSON, a second value, NaN or Infinity, or past one of the reader's limits on
    depth, a number's digits and a name), a decimal as a ``Decimal`` and an integer as an ``int``, so that a value
    keeps what was sent. A byte-order mark is no JSON text, as there."""
    return _read_text(text, lambda digits: decimal.Decimal(_digits(digits)))


def read_text_keeping_decimals(text: str, names_once: bool = False):
    """:func:`read_text`, refusing the same texts, but each decimal kept as its source text, a :class:`Number`, for a
    reader that converts only the values Jackson binds (``evidence.outside_rows``): Jackson never converts a member it
    skips, and a ``Decimal`` refuses an exponent it takes. An integer is still an ``int``, which no conversion refuses.
    A name given twice in one object is its last value, as :func:`read_text` keeps it; with ``names_once`` it is
    refused at any depth, as ``STRICT_DUPLICATE_DETECTION`` reads it, the same name in two objects taken."""
    return _read_text(text, lambda digits: Number(_digits(digits)), _once if names_once else None)


def _read_text(text: str, decimal_of, pairs=None):
    try:
        value = json.loads(text, parse_int=lambda digits: int(_digits(digits)), parse_float=decimal_of,
                           parse_constant=_not_a_number, object_pairs_hook=pairs)
    except RecursionError:
        raise ValueError("nested deeper than the reader takes") from None
    _walk(value, _utf16_length, strings=False)
    return value


class Number:
    """A number of the open's answer, or a decimal of a connector's result before its rows are read, as its source
    text: never a ``str``, so that it is never mistaken for one, and never converted, since Jackson's reader takes a
    value that neither a ``Decimal`` nor a float holds (``1e9999999999999999999``), and a conversion would refuse the
    answer for it."""

    __slots__ = ("text",)

    def __init__(self, text: str) -> None:
        self.text = text

    def __repr__(self) -> str:
        return f"Number({self.text})"


def read_answer(content: bytes):
    """The open's answer as ``BackendConversations`` reads it: decoded from UTF-8 with what Java replaces replaced,
    ValueError for an answer Jackson refuses, every number as its source text, a :class:`Number`."""
    value = _parse(java_text(content), lambda text: Number(_digits(text)))
    _walk(value, _utf16_length, strings=True)
    return value


def read_completion_request(text: str):
    """OpenAI's chat completion request as ``CompletionRequest`` reads it, from the text its strict decoding gave:
    ValueError for a body its Jackson refuses, every number a :class:`Number`. Read whole into a tree, with
    ``STRICT_DUPLICATE_DETECTION`` and ``FAIL_ON_TRAILING_TOKENS``: a name given twice at any depth is refused, and so
    is anything after the one value, and every string is held to the string limit. Read from text, as Java reads it:
    a byte-order mark is a character before the value, and a name is counted in UTF-16 units."""
    value = _parse(text, lambda number: Number(_digits(number)), _once)
    _walk(value, _utf16_length, strings=True)
    return value


def java_text(data: bytes) -> str:
    """UTF-8 decoded as Java decodes it (``new String(bytes, UTF_8)``, ``BodyHandlers.ofString``): a malformed sequence
    replaced, never refused, and a byte-order mark kept."""
    return data.decode("utf-8", _JAVA_REPLACE)


def _parse(text: str, number, pairs=None):
    """The C parser, each number through ``number`` and, when ``pairs`` is given, each object's names and values
    through it. Its own depth, the interpreter's C recursion limit (9,992 levels where the pod reads a request), is far
    past the reader's 500, which the walk enforces: a body that passes it is refused as one past 500."""
    try:
        return json.loads(text, parse_int=number, parse_float=number, parse_constant=_not_a_number,
                          object_pairs_hook=pairs)
    except RecursionError:
        raise ValueError("nested deeper than the reader takes") from None


def _once(pairs: list[tuple[str, object]]) -> dict:
    """An object whose every name is given once, as ``STRICT_DUPLICATE_DETECTION`` reads it: a caller could mean one
    value and the airlock read the other."""
    value = dict(pairs)
    if len(value) != len(pairs):
        raise ValueError("a name given twice")
    return value


def _digits(text: str) -> str:
    """A number's source text, refused past the reader's limit on its digits."""
    if len(text.translate(_NOT_DIGITS)) > MAX_NUMBER_DIGITS:
        raise ValueError("a number longer than the reader takes")
    return text


def _walk(value, name_length, strings: bool) -> None:
    """One pass over what the parser gave, iterative so that no depth of the value can exhaust the stack: ValueError
    at a 501st level, at a name longer than ``name_length`` allows or holding a lone surrogate, which Jackson takes in
    a value but not in a name, and with ``strings`` at a string past the limit. A name given twice is seen once, its
    last value: the parser keeps no other (conformance/README.md)."""
    pending = [(value, 1)] if isinstance(value, (dict, list)) else []
    while pending:
        node, depth = pending.pop()
        if depth > MAX_DEPTH:
            raise ValueError("nested deeper than the reader takes")
        if isinstance(node, dict):
            for name in node:
                try:
                    too_long = name_length(name) > MAX_NAME
                except UnicodeEncodeError:
                    raise ValueError("a name with a lone surrogate, which the reader refuses") from None
                if too_long:
                    raise ValueError("a name longer than the reader takes")
            node = node.values()
        for child in node:
            if isinstance(child, (dict, list)):
                pending.append((child, depth + 1))
            elif strings and isinstance(child, str) and _string_over(child):
                raise ValueError("a string longer than the reader takes")


def depth(value) -> int:
    """Levels of objects and lists, ``value`` the first, as :data:`MAX_DEPTH` counts them; 0 for a scalar. Iterative, so
    that no depth the reader takes can exhaust the stack."""
    deepest = 0
    pending = [(value, 1)] if isinstance(value, (dict, list)) else []
    while pending:
        node, level = pending.pop()
        deepest = max(deepest, level)
        for child in node.values() if isinstance(node, dict) else node:
            if isinstance(child, (dict, list)):
                pending.append((child, level + 1))
    return deepest


def _string_over(text: str) -> bool:
    """Past the string limit in UTF-16 units; one that cannot be, at two units a character at most, is not encoded."""
    return 2 * len(text) > MAX_STRING and len(text.encode("utf-16-le", "surrogatepass")) // 2 > MAX_STRING


def _utf8_length(name: str) -> int:
    """A request's name in UTF-8 bytes; UnicodeEncodeError for a lone surrogate."""
    return len(name.encode("utf-8"))


def _utf16_length(name: str) -> int:
    """An answer's name in UTF-16 units; UnicodeEncodeError for a lone surrogate."""
    return len(name.encode("utf-16-le")) // 2


def _not_a_number(constant: str):
    raise ValueError(f"{constant} is no JSON number")


def _java_replacement(error: UnicodeDecodeError) -> tuple[str, int]:
    """Java's UTF-8 decoder, as ``BodyHandlers.ofString`` decodes: one U+FFFD for each malformed sequence, as Python's
    ``replace``, except that Java takes an encoded surrogate (``ED`` then ``A0`` to ``BF``) as one sequence of three
    bytes, or of two when cut short, where Python replaces each byte. Measured alike on 200,529 byte strings of one
    to six bytes."""
    data, start = error.object, error.start
    if data[start] == 0xED and start + 1 < len(data) and 0xA0 <= data[start + 1] <= 0xBF:
        return "\ufffd", start + 3 if start + 2 < len(data) and 0x80 <= data[start + 2] <= 0xBF else start + 2
    return "\ufffd", error.end


_JAVA_REPLACE = "aisolate.java-replace"
codecs.register_error(_JAVA_REPLACE, _java_replacement)
