"""JSON written as the Java airlock's Jackson writes it: compact, keys in insertion order, non-ASCII
unescaped, control characters as upper-case ``\\u00XX``, a decimal as ``BigDecimal.toString``; and read as
Jackson 3.3 reads it, within its reader's limits.

Every line the two runtimes must agree on byte for byte (the audit line, ``rows_hash``, the SSE
frames, what the model is shown) goes through :func:`dumps`. What the Java airlock reads with Jackson, the
chat request and the open's answer, goes through :func:`read_request` and :func:`read_answer`.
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


def dumps(value, sort_keys: bool = False) -> str:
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
    if isinstance(value, dict):
        items = sorted(value.items()) if sort_keys else value.items()
        return "{" + ",".join(_string(str(k)) + ":" + dumps(v, sort_keys) for k, v in items) + "}"
    if isinstance(value, (list, tuple)):
        return "[" + ",".join(dumps(v, sort_keys) for v in value) + "]"
    raise TypeError(f"not JSON: {type(value).__name__}")


def loads(text: str):
    """As the airlock reads a tool result: exact decimals, never floats."""
    return json.loads(text, parse_float=decimal.Decimal)


def utf8_text(text: str) -> str:
    """The text as Java writes a String as UTF-8 (``String.getBytes``, its logger, ``BodyPublishers.ofString``): a lone
    surrogate, which UTF-8 cannot hold, becomes ``?``."""
    return _SURROGATE.sub("?", text)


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
Jackson skips unread and whose fields hold far less."""

# The tokens the limits concern: a string, a bracket, a colon, and a number long enough to pass its limit (a shorter
# one cannot, and the regex skips it unseen), taken from its first character alone. Possessive, so that a string that
# never ends costs one pass, not one a character.
_TOKEN = re.compile(r'"[^"\\]*+(?:\\.[^"\\]*+)*+"|[\[\]{}:]|(?<![-+.0-9eE])[-+.0-9eE]{1001,}+', re.DOTALL)


def read_request(body: bytes):
    """The chat request as the Java airlock's Jackson reads it: ValueError for a body it refuses (no JSON, NaN or
    Infinity, or past one of the reader's limits), every number as its source text, as Jackson coerces a scalar into a
    String field. The encoding is detected as json.loads detects it."""
    text = body.decode(json.detect_encoding(body), "surrogatepass")
    _check(text, _utf8_over, strings=False)
    return json.loads(text, parse_int=str, parse_float=str, parse_constant=_not_a_number)


def read_answer(content: bytes):
    """The open's answer as ``BackendConversations`` reads it: decoded from UTF-8 with what Java replaces replaced,
    ValueError for an answer Jackson refuses, numbers as ``Decimal``, so a number is never mistaken for a string."""
    text = java_text(content)
    _check(text, _utf16_over, strings=True)
    return json.loads(text, parse_int=decimal.Decimal, parse_float=decimal.Decimal, parse_constant=_not_a_number)


def java_text(data: bytes) -> str:
    """UTF-8 decoded as Java decodes it (``new String(bytes, UTF_8)``, ``BodyHandlers.ofString``): a malformed sequence
    replaced, never refused, and a byte-order mark kept."""
    return data.decode("utf-8", _JAVA_REPLACE)


def _check(text: str, name_over, strings: bool) -> None:
    """ValueError at the first of the reader's limits the text passes, in one pass over it: a document nested past
    the limit is refused at its 501st bracket, whatever follows."""
    depth = 0
    name = None
    for match in _TOKEN.finditer(text):
        token = match.group()
        first = token[0]
        if first == '"':
            if strings and _utf16_over(token, MAX_STRING):
                raise ValueError("a string longer than the reader takes")
            name = token
            continue
        if first in "[{":
            depth += 1
            if depth > MAX_DEPTH:
                raise ValueError("nested deeper than the reader takes")
        elif first in "]}":
            depth -= 1
        elif first == ":":
            if name is not None and name_over(name, MAX_NAME):
                raise ValueError("a name longer than the reader takes")
        elif len(token) - sum(token.count(c) for c in "+-.eE") > MAX_NUMBER_DIGITS:
            raise ValueError("a number longer than the reader takes")
        name = None


def _utf8_over(token: str, limit: int) -> bool:
    """Whether a string token decodes to more than ``limit`` UTF-8 bytes; one that cannot, at four bytes a
    character at most, is not decoded."""
    return 4 * (len(token) - 2) > limit and len(json.loads(token).encode("utf-8", "surrogatepass")) > limit


def _utf16_over(token: str, limit: int) -> bool:
    """Whether a string token decodes to more than ``limit`` UTF-16 units; one that cannot, at two units a character
    at most, is not decoded."""
    return 2 * (len(token) - 2) > limit and len(json.loads(token).encode("utf-16-le", "surrogatepass")) // 2 > limit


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
