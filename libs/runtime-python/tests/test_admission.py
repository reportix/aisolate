from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import admission
from aisolate_runtime.identity import Principal, Unauthorized, bearer, roles

AIRLOCK = case_file("admission/airlock.json")


def _form(case: dict[str, Any]) -> str:
    """Which admission judges the case, by the JSON value true of ``door`` or ``lending`` alone. One marked both is the
    file's mistake, told rather than judged by whichever mark is read first."""
    door, lending = case.get("door") is True, case.get("lending") is True
    if door and lending:
        raise ValueError(f"{case['id']} is marked door and lending")
    return "door" if door else "lending" if lending else "chat"


CHAT_CASES = [c for c in AIRLOCK["cases"] if _form(c) == "chat"]
DOOR_CASES = [c for c in AIRLOCK["cases"] if _form(c) == "door"]
LENDING_CASES = [c for c in AIRLOCK["cases"] if _form(c) == "lending"]


def _access(airlock: str) -> tuple[list[str], list[str], list[str], list[str]]:
    own = AIRLOCK["airlocks"][airlock]
    roles = list(dict.fromkeys(AIRLOCK["space"]["roles"] + own["roles"]))
    return roles, own["callers"], own.get("clients", []), own.get("toolCallers", [])


@pytest.mark.parametrize("case", CHAT_CASES, ids=[c["id"] for c in CHAT_CASES])
def test_given_conformance_claims_when_admission_decided_then_as_java(case: dict[str, Any]) -> None:
    # Arrange: a case without testers is a version that is no draft, never a draft with none
    roles, callers, clients, _ = _access(case["airlock"])
    principal = Principal.of(case["claims"], "realm_access.roles")

    # Act
    failure = principal.admission_failure(roles, callers, clients, testers=case.get("testers"))

    # Assert
    assert failure is None if case["expect"]["admitted"] else failure == case["expect"]["reason"]


@pytest.mark.parametrize("case", DOOR_CASES, ids=[c["id"] for c in DOOR_CASES])
def test_given_conformance_claims_when_admitted_at_the_door_then_as_java(case: dict[str, Any]) -> None:
    # Arrange: a case without testers is a version that is no draft, never a draft with none
    roles, _, clients, tool_callers = _access(case["airlock"])
    principal = Principal.of(case["claims"], "realm_access.roles")

    # Act
    failure = principal.tool_caller_admission_failure(roles, tool_callers, clients, testers=case.get("testers"))

    # Assert
    assert failure is None if case["expect"]["admitted"] else failure == case["expect"]["reason"]


@pytest.mark.parametrize("case", LENDING_CASES, ids=[c["id"] for c in LENDING_CASES])
def test_given_conformance_claims_when_admitted_at_the_lending_entry_then_as_java(case: dict[str, Any]) -> None:
    # Arrange: neither callers nor toolCallers, which the lending form must never read
    roles, _, clients, _ = _access(case["airlock"])
    principal = Principal.of(case["claims"], "realm_access.roles")

    # Act
    failure = principal.lending_admission_failure(roles, clients, testers=case.get("testers"))

    # Assert
    assert failure is None if case["expect"]["admitted"] else failure == case["expect"]["reason"]


@pytest.mark.parametrize("case", AIRLOCK["cases"], ids=[c["id"] for c in AIRLOCK["cases"]])
def test_given_a_lending_admission_when_it_refuses_then_never_for_the_client(case: dict[str, Any]) -> None:
    # Arrange: every token of the file, those the chat and the door refuse for their calling client among them (no
    # azp, one no list holds, a tool caller at the chat, a caller at the door): the lending stands in the place of
    # every caller list, so no client is refused
    roles, _, clients, _ = _access(case["airlock"])
    principal = Principal.of(case["claims"], "realm_access.roles")

    # Act
    failure = principal.lending_admission_failure(roles, clients, testers=case.get("testers"))

    # Assert
    assert failure != "client"


_EMPLOYEE = {"sub": "u-2", "email": "eric@example.com", "azp": "acme-chat", "realm_access": {"roles": ["employee"]}}


@pytest.mark.parametrize(
    "ask",
    [
        lambda: admission.failure("eric@example.com", "acme-chat", ["employee"], ["employee"], ["*"]),
        lambda: admission.failure("eric@example.com", "acme-chat", ["employee"], ["employee"], ["*"], (), None),
        lambda: admission.admits("eric@example.com", "acme-chat", ["employee"], ["employee"], ["*"]),
        lambda: Principal.of(_EMPLOYEE).admission_failure(["employee"], ["*"]),
        lambda: Principal.of(_EMPLOYEE).admission_failure(["employee"], ["*"], (), None),
        lambda: admission.tool_caller_failure("eric@example.com", "agents", ["employee"], ["employee"], ["agents"]),
        lambda: admission.tool_caller_failure(
            "eric@example.com", "agents", ["employee"], ["employee"], ["agents"], (), None),
        lambda: Principal.of(_EMPLOYEE).tool_caller_admission_failure(["employee"], ["acme-chat"]),
        lambda: Principal.of(_EMPLOYEE).tool_caller_admission_failure(["employee"], ["acme-chat"], (), None),
    ],
    ids=["failure", "failure-positional", "admits", "principal", "principal-positional", "tool-caller-failure",
         "tool-caller-failure-positional", "tool-caller-principal", "tool-caller-principal-positional"],
)
def test_given_testers_left_out_when_admission_asked_then_the_call_fails_at_once(ask: Any) -> None:
    # Arrange: a caller that forgot the list would open every draft, so none may leave it out

    # Act / Assert
    with pytest.raises(TypeError):
        ask()


@pytest.mark.parametrize(
    "ask",
    [
        lambda: admission.lending_failure("eric@example.com", "workforce-chat", ["employee"], ["employee"]),
        lambda: admission.lending_failure("eric@example.com", "workforce-chat", ["employee"], ["employee"], (), None),
        lambda: Principal.of(_EMPLOYEE).lending_admission_failure(["employee"]),
        lambda: Principal.of(_EMPLOYEE).lending_admission_failure(["employee"], (), None),
    ],
    ids=["lending-failure", "lending-failure-positional", "lending-principal", "lending-principal-positional"],
)
def test_given_testers_left_out_when_lending_admission_asked_then_the_call_fails_at_once(ask: Any) -> None:
    # Arrange: a caller that forgot the list would open every draft at the lending entry, so none may leave it out

    # Act / Assert
    with pytest.raises(TypeError):
        ask()


@pytest.mark.parametrize(
    ("testers", "admitted"),
    [(None, True), (["eric@example.com"], True), (["nora@example.com"], False), ([], False)],
    ids=["no draft", "its tester", "another's draft", "a draft nobody can ask"],
)
def test_given_admitted_token_when_admits_asked_then_true_only_where_no_failure(
        testers: list[str] | None, admitted: bool) -> None:
    # Arrange / Act
    answer = admission.admits("eric@example.com", "acme-chat", ["employee"], ["employee"], ["*"], testers=testers)

    # Assert
    assert answer is admitted


@pytest.mark.parametrize("testers", [[""], ["", "eric@example.com"], ["eric@example.com"], []],
                         ids=["an empty entry", "an empty entry among others", "one tester", "none"])
def test_given_empty_email_claim_when_draft_asked_then_refused_as_no_tester(testers: list[str]) -> None:
    # Arrange: admission holds on its own inputs, not only behind a loader that refuses a blank tester
    principal = Principal.of(_EMPLOYEE | {"email": ""})

    # Act
    failure = principal.admission_failure(["employee"], ["*"], testers=testers)

    # Assert
    assert failure == "tester"


@pytest.mark.parametrize("email", [" ", "\t", "\u00a0", "\u2003"],
                         ids=["a space", "a tab", "a no-break space", "an em space"])
def test_given_email_of_white_space_when_draft_asked_then_compared_as_any_other_email(email: str) -> None:
    # Arrange: only the empty string is empty. What white space is differs between Python and Java (a
    # no-break space is none to Java's isBlank), so neither language trims the e-mail or tests it for one
    principal = Principal.of(_EMPLOYEE | {"email": email})

    # Act
    listed = principal.admission_failure(["employee"], ["*"], testers=[email])
    not_listed = principal.admission_failure(["employee"], ["*"], testers=["eric@example.com"])

    # Assert
    assert (listed, not_listed) == (None, "tester")


# The rows of Java's EmailsTest. The letters outside ASCII are written as escapes: an editor that
# normalises the file would write the Kelvin sign as the K it must not be taken for.
@pytest.mark.parametrize(
    ("email", "expected"),
    [
        ("Eric@EXAMPLE.com", "eric@example.com"),
        ("ABCDEFGHIJKLMNOPQRSTUVWXYZ", "abcdefghijklmnopqrstuvwxyz"),
        ("JOS\u00e9@EXAMPLE.com", "jos\u00e9@example.com"),
        ("eri\u212a@example.com", "eri\u212a@example.com"),
        ("m\u0131a@example.com", "m\u0131a@example.com"),
        ("jos\u00c9@example.com", "jos\u00c9@example.com"),
        ("\u0130@example.com", "\u0130@example.com"),
        ("mo\ua7cb\U00010d50@example.com", "mo\ua7cb\U00010d50@example.com"),
        ("@[`{ 0-9.+_", "@[`{ 0-9.+_"),
        ("", ""),
    ],
    ids=[
        "the letters A to Z",
        "every one of them",
        "the letters A to Z around a letter that is none",
        "the Kelvin sign, which lower-casing folds into k",
        "a dotless i, which Java's equalsIgnoreCase takes for an i",
        "a capital with an accent",
        "a capital I with a dot",
        "capitals only a newer Unicode lower-cases",
        "what stands beside the letters in ASCII",
        "the empty string",
    ],
)
def test_given_email_when_lowered_then_the_letters_a_to_z_alone_are_folded(email: str, expected: str) -> None:
    # Arrange / Act
    lowered = admission.lower_ascii(email)

    # Assert
    assert lowered == expected


def test_given_every_character_when_lowered_then_only_a_to_z_change() -> None:
    # Arrange: all of Unicode, so that no table of a later Python can fold a letter Java leaves alone
    capitals = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"

    # Act
    lowered = {chr(point): admission.lower_ascii(chr(point)) for point in range(0x110000)}
    changed = {character: lower for character, lower in lowered.items() if lower != character}

    # Assert
    assert changed == {capital: chr(ord(capital) + 32) for capital in capitals}


@pytest.mark.parametrize("sub", [None, "", "  ", 7])
def test_given_no_usable_sub_when_principal_made_then_unauthorized(sub: Any) -> None:
    # Arrange
    claims = {"email": "a@example.com"} | ({} if sub is None else {"sub": sub})

    # Act / Assert
    with pytest.raises(Unauthorized, match="token has no sub claim"):
        Principal.of(claims)


@pytest.mark.parametrize(
    ("claims", "expected"),
    [
        ({"realm_access": {"roles": ["a", 1, "b"]}}, ["a", "b"]),
        ({"realm_access": {"roles": "a"}}, ["a"]),
        ({"realm_access": {"roles": {"a": 1}}}, []),
        ({"realm_access": ["roles"]}, []),
        ({}, []),
    ],
)
def test_given_roles_claim_shapes_when_read_then_strings_only(claims: dict[str, Any], expected: list[str]) -> None:
    # Arrange / Act / Assert
    assert roles(claims, "realm_access.roles") == expected


def test_given_identity_value_when_principal_made_then_attributes_hold_it() -> None:
    # Arrange / Act
    principal = Principal.of({"sub": "u", "email": "e@x", "azp": 3}, identity_attribute="employee_id", identity_value=7)

    # Assert
    assert principal.attributes == {"sub": "u", "email": "e@x", "employee_id": 7}
    assert principal.azp is None


@pytest.mark.parametrize(
    ("header", "expected"), [("Bearer abc", "abc"), ("bearer  abc ", "abc"), ("Basic abc", None), ("Bearer ", None), (None, None)]
)
def test_given_authorization_header_when_bearer_read_then_token_or_none(header: str | None, expected: str | None) -> None:
    # Arrange / Act / Assert
    assert bearer(header) == expected
