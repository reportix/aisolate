"""Admission, the one place it is decided (Java: ``Principal.admissionFailure``, ``toolCallerAdmissionFailure``,
``lendingAdmissionFailure``): gate 2, the door's or the lending form, then a draft's testers."""

from __future__ import annotations

from collections.abc import Collection
from typing import Literal

Failure = Literal["role", "client", "tester"]
"""Why admission refused, as the audit line's ``reason`` writes it. ``role`` and ``client`` are gate 2's or
the door's, the airlock's own, and the lending form's ``role`` alone; ``tester`` is a draft's: its airlock admits the
token, its testers do not list it."""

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
    caller_listed = isinstance(azp, str) and ("*" in callers or azp in callers)
    refused = None if _is_machine_client(email, azp, clients) else _person_failure(roles, allowed_roles, caller_listed)
    return refused if refused is not None else _draft_failure(email, testers)


def tool_caller_failure(
    email: str | None,
    azp: str | None,
    roles: Collection[str],
    allowed_roles: Collection[str],
    tool_callers: Collection[str],
    clients: Collection[str] = (),
    *,
    testers: Collection[str] | None,
) -> Failure | None:
    """None when admitted at the door to an airlock's tools, else why not (Java:
    ``Principal.toolCallerAdmissionFailure``): gate 2 with ``tool_callers`` in the place of ``callers``, then a
    draft's ``testers`` as at the chat (:func:`failure`).

    A machine client, no ``email`` and ``azp`` one of ``clients``, is admitted only when ``azp`` is one of
    ``tool_callers`` as well, else ``client``; ``roles`` not consulted. Any other token needs one of its ``roles``
    in ``allowed_roles`` (``role``, looked at first) and ``azp`` one of ``tool_callers``, else ``client``. Both
    client tests are exact: ``*`` is no wildcard among the tool callers, so an agent is named before it may call.
    So a draft's door answers its testers alone.

    ``testers`` is None for a version that is no draft, and has no default: a caller that forgot the list
    would open every draft."""
    tool_caller_listed = isinstance(azp, str) and azp in tool_callers
    if _is_machine_client(email, azp, clients):
        refused: Failure | None = None if tool_caller_listed else "client"
    else:
        refused = _person_failure(roles, allowed_roles, tool_caller_listed)
    return refused if refused is not None else _draft_failure(email, testers)


def lending_failure(
    email: str | None,
    azp: str | None,
    roles: Collection[str],
    allowed_roles: Collection[str],
    clients: Collection[str] = (),
    *,
    testers: Collection[str] | None,
) -> Failure | None:
    """None when admitted at the lending entry and for a call marked as lent, else why not (Java:
    ``Principal.lendingAdmissionFailure``): gate 2 with the lending in the place of every caller list, then a draft's
    ``testers`` as at the chat (:func:`failure`).

    The lending is proved before this is asked: by its secret at the entry, by the mark the lending version's airlock
    pod puts on a call it relays from there. That proof is all a caller list would say of the client a token came
    through, so no caller list is taken and no client is refused. A machine client, no ``email`` and ``azp`` one of
    the lending airlock's own ``clients`` (exact; ``*`` is no wildcard), is admitted, ``roles`` not consulted. Any
    other token is admitted when one of its ``roles`` is in ``allowed_roles`` (exact; ``*`` is no wildcard), else
    ``role``; its ``azp`` is not looked at, and a token without one is judged alike. It never answers ``client``.

    ``testers`` is None for a version that is no draft, and has no default: a caller that forgot the list would open
    every draft."""
    # The lending stands where the caller list would: whatever client the token names is listed.
    refused = None if _is_machine_client(email, azp, clients) else _person_failure(roles, allowed_roles, True)
    return refused if refused is not None else _draft_failure(email, testers)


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


def _is_machine_client(email: str | None, azp: str | None, clients: Collection[str]) -> bool:
    """A token without an e-mail from one of the airlock's machine clients: exact, no wildcard."""
    return not isinstance(email, str) and isinstance(azp, str) and azp in clients


def _person_failure(roles: Collection[str], allowed_roles: Collection[str], client_listed: bool) -> Failure | None:
    """Any other token: one of its roles listed, looked at first, then its calling client."""
    if not any(role in allowed_roles for role in roles):
        return "role"
    return None if client_listed else "client"


def _draft_failure(email: str | None, testers: Collection[str] | None) -> Failure | None:
    """Asked only of a token the airlock admits; None ``testers`` is a version that is no draft."""
    return None if testers is None or _is_one_of(email, testers) else "tester"


def _is_one_of(email: str | None, testers: Collection[str]) -> bool:
    # An empty e-mail is nobody's, whatever the list holds: admission holds on its own inputs, not only
    # behind a loader that refuses a blank tester. The empty string exactly, never strip() or
    # isspace(): what white space is differs between Python and Java.
    if not isinstance(email, str) or email == "":
        return False
    asking = lower_ascii(email)
    return any(lower_ascii(tester) == asking for tester in testers)
