"""Admission, the one place it is decided (Java: ``Principal.admissionFailure``): gate 2, then a draft's testers."""

from __future__ import annotations

from collections.abc import Collection
from typing import Literal

Failure = Literal["role", "client", "tester"]
"""Why admission refused, as the audit line's ``reason`` writes it. ``role`` and ``client`` are gate 2's,
the airlock's own; ``tester`` is a draft's: its airlock admits the token, its testers do not list it."""

_A_TO_Z = str.maketrans("ABCDEFGHIJKLMNOPQRSTUVWXYZ", "abcdefghijklmnopqrstuvwxyz")


def lower_ascii(text: str) -> str:
    """``text`` with its letters ``A`` to ``Z`` lower-cased; every other character as it is, a capital
    that is no ``A`` to ``Z`` included, and nothing trimmed (Java: ``Emails.lower``). How an e-mail is
    folded before it is compared, here and in the loader's check for a tester listed twice.

    Never ``str.lower()`` or ``casefold()``. Their tables are not Java's (Java 25 lower-cases 27
    capitals that Python 3.13 leaves as they are), so the two runtimes would not admit the same people;
    and they fold letters that only look like a plain one into it, the Kelvin sign into ``k``."""
    return text.translate(_A_TO_Z)


def failure(
    email: str | None,
    azp: str | None,
    roles: Collection[str],
    allowed_roles: Collection[str],
    callers: Collection[str],
    clients: Collection[str] = (),
    *,
    testers: Collection[str] | None,
) -> Failure | None:
    """None when admitted, else why not.

    Gate 2. None for a machine client: no ``email`` and ``azp`` one of ``clients`` (exact; ``*`` is no
    wildcard there; roles and ``callers`` not consulted). Otherwise None when one of the token's
    ``roles`` is in ``allowed_roles`` (exact, case-sensitive; ``*`` is no wildcard; no e-mail needed)
    and ``azp`` one of ``callers`` (exact; ``*`` admits any present azp); else why not, the role
    looked at first.

    A draft. Of those gate 2 admits, a draft answers its ``testers`` alone: ``email`` must be a string,
    not the empty one, that equals one of them once :func:`lower_ascii` has folded both, nothing else
    folded and nothing trimmed; else ``tester``. So a machine client, a token without an e-mail and a
    token whose e-mail is the empty string are refused by every draft, whatever its testers hold, and
    a draft with no testers admits nobody. Gate 2 decides first, so a tester the airlock does not
    admit is refused as anyone else is, with ``role`` or ``client``.

    ``testers`` is None for a version that is no draft, and has no default: a caller that forgot the
    list would open every draft."""
    refused = _airlock_failure(email, azp, roles, allowed_roles, callers, clients)
    if refused is not None or testers is None:
        return refused
    return None if _is_one_of(email, testers) else "tester"


def admits(
    email: str | None,
    azp: str | None,
    roles: Collection[str],
    allowed_roles: Collection[str],
    callers: Collection[str],
    clients: Collection[str] = (),
    *,
    testers: Collection[str] | None,
) -> bool:
    return failure(email, azp, roles, allowed_roles, callers, clients, testers=testers) is None


def _airlock_failure(
    email: str | None,
    azp: str | None,
    roles: Collection[str],
    allowed_roles: Collection[str],
    callers: Collection[str],
    clients: Collection[str],
) -> Failure | None:
    if not isinstance(email, str) and isinstance(azp, str) and azp in clients:
        return None
    if not any(role in allowed_roles for role in roles):
        return "role"
    if not isinstance(azp, str) or ("*" not in callers and azp not in callers):
        return "client"
    return None


def _is_one_of(email: str | None, testers: Collection[str]) -> bool:
    # An empty e-mail is nobody's, whatever the list holds: admission holds on its own inputs, not only
    # behind a loader that refuses a blank tester. The empty string exactly, never strip() or
    # isspace(): what white space is differs between Python and Java.
    if not isinstance(email, str) or email == "":
        return False
    asking = lower_ascii(email)
    return any(lower_ascii(tester) == asking for tester in testers)
