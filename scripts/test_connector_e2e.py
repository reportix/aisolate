# The connector runs' shared helpers (scripts/connector_e2e.py) and the fake tool server's list, which a run reaches
# only on an install: how they encode, read and judge is proven here, on recorded values. The standard library and
# pytest alone, as connector_e2e.py imports nothing else: pythonTest runs this under libs/sdk-python's environment.
import base64
import json

import pytest
from connector_e2e import (
    FAKE,
    FAKE_IMAGE,
    RUN_LABEL,
    audiences,
    basic_credentials,
    cookies_of,
    evidence_of,
    exchanged_said,
    fake_objects,
    foreign,
    json_lines,
    login_action,
    mark_of,
    missing_sources,
    none_held,
    outside_wrong,
    quoted_quotes,
    same_origin,
    signature,
    sourced_figures,
    strays,
    unavailable_of,
)
from connector_tool_server import TOOLS, listed
from lending_e2e import Failed

SEARCH, READ = "archive/search_minutes", "archive/read_minute"
OUTSIDE = (SEARCH, READ)


@pytest.mark.parametrize(("client", "secret", "joined"), [
    pytest.param("aisolate", "s3cr3t", "aisolate:s3cr3t", id="plain"),
    # RFC 6749 2.3.1: each form-encoded before the join, so a colon or a plus in the secret cannot move the split
    pytest.param("aisolate", "a b+c:d/e", "aisolate:a+b%2Bc%3Ad%2Fe", id="form-encoded"),
])
def test_given_a_client_and_its_secret_when_encoded_then_the_basic_credentials(client, secret, joined):
    # Arrange
    wanted = base64.b64encode(joined.encode()).decode()

    # Act
    encoded = basic_credentials(client, secret)

    # Assert
    assert encoded == wanted


def test_given_a_token_when_its_signature_is_taken_then_its_third_part():
    # Arrange
    token = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJlcmljIn0.c2lnbmF0dXJl"

    # Act
    found = signature(token)

    # Assert
    assert found == "c2lnbmF0dXJl"


@pytest.mark.parametrize(("claims", "expected"), [
    pytest.param({"aud": "archive-api"}, ["archive-api"], id="one, as text"),
    pytest.param({"aud": ["aisolate", "account"]}, ["aisolate", "account"], id="a list"),
    pytest.param({}, [], id="none"),
    pytest.param({"aud": 7}, [], id="neither"),
])
def test_given_claims_when_their_audiences_are_read_then_a_list(claims, expected):
    # Arrange: the claims above

    # Act
    found = audiences(claims)

    # Assert
    assert found == expected


def test_given_a_log_when_its_json_lines_are_read_then_the_objects_alone():
    # Arrange
    text = '{"listening": 8080}\nstarting\n[1, 2]\n{"http": "POST", "aud": "archive-api"}\n{broken\n'

    # Act
    found = json_lines(text)

    # Assert
    assert found == [{"listening": 8080}, {"http": "POST", "aud": "archive-api"}]


@pytest.mark.parametrize(("unmarked", "env"), [
    pytest.param((), {"PORT": "8080", "AUDIENCE": "archive-api"}, id="every tool marked"),
    pytest.param(("read_minute",), {"PORT": "8080", "AUDIENCE": "archive-api", "UNMARKED": "read_minute"},
                 id="a lost mark"),
])
def test_given_the_tools_unmarked_when_the_fake_is_made_then_its_env_and_labels(unmarked, env):
    # Arrange
    run = "connector-answer"

    # Act
    objects = fake_objects(run, unmarked=unmarked)

    # Assert
    assert [(o["kind"], o["metadata"]["name"]) for o in objects] == [
        ("ConfigMap", FAKE), ("Deployment", FAKE), ("Service", FAKE), ("NetworkPolicy", FAKE)]
    assert all(o["metadata"]["labels"] == {RUN_LABEL: run, "app": FAKE} for o in objects)
    container = objects[1]["spec"]["template"]["spec"]["containers"][0]
    assert {e["name"]: e["value"] for e in container["env"]} == env
    assert container["image"] == FAKE_IMAGE


@pytest.mark.parametrize(("unmarked", "marked"), [
    pytest.param(frozenset(), ["search_minutes", "read_minute"], id="none taken away"),
    pytest.param(frozenset({"read_minute"}), ["search_minutes"], id="read_minute's taken away"),
])
def test_given_the_tools_unmarked_when_the_fake_lists_them_then_those_lose_their_annotations(unmarked, marked):
    # Arrange: the fake's own tools

    # Act
    tools = listed(unmarked)

    # Assert: every tool still listed, in order, and only the marked ones read-only
    assert [t["name"] for t in tools] == [t["name"] for t in TOOLS]
    assert [t["name"] for t in tools if (t.get("annotations") or {}).get("readOnlyHint") is True] == marked
    assert all({k: v for k, v in t.items() if k != "annotations"} == {k: v for k, v in s.items() if k != "annotations"}
               for t, s in zip(tools, TOOLS, strict=True))


def test_given_the_realms_objects_when_judged_then_those_without_the_mark_are_foreign():
    # Arrange
    mark = mark_of("connector-answer")
    found = [("clients", "1", "aisolate", f"Made by a run, {mark}: deleted at its end."),
             ("clients", "2", "archive-api", "The archive's own client"),
             ("client-scopes", "3", "archive-api", "")]

    # Act
    others = foreign(found, mark)

    # Assert
    assert others == ["client archive-api", "client scope archive-api"]


# A done frame as an asking pod sends it, over three calls: read_budget's rows (ev-1), the archive's rows (ev-2) and
# the archive's passages (ev-3). A figure of each kind of citation draws on its own evidence, so each reader is seen.
DONE = {
    "figures": [
        {"id": "f1", "display": "25,000 EUR", "value": "25000", "status": "sourced",
         "source": {"evidence": "ev-1", "entity": "finance.budgets", "column": "amount_eur", "row_key": "5"}},
        {"id": "f2", "display": "3", "value": "3", "status": "sourced",
         "source": {"evidence": "ev-2", "entity": "search_minutes", "column": "decisions", "row_key": "2"}},
        {"id": "f3", "display": "…", "status": "mismatch", "reason": "no such row",
         "source": {"evidence": "ev-2", "entity": "search_minutes", "column": "decisions", "row_key": "9"}},
        {"id": "u1", "display": "2027", "status": "unsourced"}],
    "quotes": [
        {"id": "q1", "status": "quoted", "evidence": "ev-3", "index": 1, "text": "The board adopted the 2027 budget."},
        {"id": "q2", "status": "mismatch", "evidence": "ev-3", "index": 1, "text": "The board rejected it.",
         "reason": "these words are not in the passage"}],
    "type": "done",
}


@pytest.mark.parametrize(("evidence", "expected"), [
    pytest.param(["ev-1"], ["f1"], id="the budget's"),
    pytest.param(["ev-2"], ["f2"], id="the archive's rows, the mismatch left out"),
    pytest.param(["ev-3"], [], id="passages, which no figure cites"),
])
def test_given_a_done_frame_when_its_sourced_figures_are_read_then_those_of_the_evidence(evidence, expected):
    # Arrange: DONE

    # Act
    found = sourced_figures(DONE, evidence)

    # Assert
    assert [f["id"] for f in found] == expected


def test_given_a_done_frame_when_its_quotes_are_read_then_the_quoted_ones_of_the_evidence():
    # Arrange: DONE

    # Act
    found = quoted_quotes(DONE, ["ev-3"])

    # Assert
    assert [q["id"] for q in found] == ["q1"]


@pytest.mark.parametrize(("evidence", "expected"), [
    pytest.param([{"id": "ev-1", "source": "read_budget", "outside": False},
                  {"id": "ev-2", "source": SEARCH, "outside": True},
                  {"id": "ev-3", "source": READ, "outside": True}], [], id="as their sources say"),
    pytest.param([{"id": "ev-1", "source": "read_budget", "outside": True}],
                 ["ev-1 of read_budget says outside True, not false"], id="a governed tool's marked outside"),
    pytest.param([{"id": "ev-2", "source": SEARCH}],
                 ["ev-2 of archive/search_minutes says outside None, not true"], id="no outside"),
    pytest.param([{"id": "ev-3", "source": READ, "outside": "true"}],
                 ["ev-3 of archive/read_minute says outside 'true', not true"], id="text, not a boolean"),
])
def test_given_a_documents_evidence_when_judged_then_each_wrong_outside(evidence, expected):
    # Arrange: the evidence above

    # Act
    wrong = outside_wrong(evidence, OUTSIDE)

    # Assert
    assert wrong == expected


@pytest.mark.parametrize(("line", "expected"), [
    pytest.param({"tools": []}, {}, id="none: the member is left out"),
    pytest.param({"unavailable": [{"name": SEARCH, "error": "not_lent"}, {"name": READ, "error": "not_lent"}]},
                 {SEARCH: "not_lent", READ: "not_lent"}, id="a withdrawal"),
    pytest.param({"unavailable": [{"name": READ, "error": "not_lent"}]}, {READ: "not_lent"}, id="a lost mark"),
    pytest.param(None, {}, id="no line"),
])
def test_given_an_exchange_line_when_its_unavailable_tools_are_read_then_by_name(line, expected):
    # Arrange: the line above

    # Act
    found = unavailable_of(line)

    # Assert
    assert found == expected


def test_given_the_fakes_request_lines_when_judged_then_those_not_its_own_token_for_the_person():
    # Arrange
    own = {"http": "POST", "method": "tools/call", "aud": "archive-api", "azp": "aisolate", "sub": "s-1",
           "status": 200}
    lines = [own, {**own, "aud": ["archive-api"], "status": 202}, {**own, "aud": ["archive-api", "aisolate"]},
             {**own, "sub": "s-2"}, {**own, "status": 401}]

    # Act
    found = strays(lines, "archive-api", "aisolate", "s-1")

    # Assert
    assert [json.dumps(line, sort_keys=True) for line in found] == [
        json.dumps(line, sort_keys=True) for line in lines[2:]]


@pytest.mark.parametrize(("claims", "said"), [
    pytest.param({"aud": "archive-api", "azp": "aisolate", "sub": "s-1", "scope": "archive-api", "exp": 1},
                 {"aud": ["archive-api"], "azp": "aisolate", "sub": "s-1"}, id="what the steps check alone"),
    pytest.param({"aud": ["archive-api", "aisolate"], "azp": "aisolate", "sub": "s-1"},
                 {"aud": ["archive-api", "aisolate"], "azp": "aisolate", "sub": "s-1"}, id="two audiences"),
    pytest.param({}, {"aud": [], "azp": None, "sub": None}, id="none of them"),
])
def test_given_an_exchanged_tokens_claims_when_read_then_what_the_steps_check(claims, said):
    # Arrange: the claims above

    # Act
    found = exchanged_said(claims)

    # Assert
    assert found == said


LOGIN = "/realms/acme/login-actions/authenticate"


@pytest.mark.parametrize(("page", "action"), [
    pytest.param(f'<form id="kc-form-login" action="http://kc.localhost:8180{LOGIN}?session_code=c&amp;execution=e" '
                 'method="post">', f"http://kc.localhost:8180{LOGIN}?session_code=c&execution=e",
                 id="its entities read"),
    pytest.param(f'<form action="https://elsewhere.example/take" method="post"></form><form method="post" '
                 f'id="kc-form-login" action="{LOGIN}">', LOGIN, id="the login form's, not another form's"),
    pytest.param(f'<form id="kc-register-form" action="{LOGIN}">', "", id="no login form"),
    pytest.param('<form id="kc-form-login" method="post">', "", id="a login form without an action"),
])
def test_given_a_login_page_when_its_action_is_read_then_the_login_forms_alone(page, action):
    # Arrange: the page above

    # Act
    found = login_action(page)

    # Assert
    assert found == action


TOKEN_URL = "http://keycloak.localhost:18080/realms/acme/protocol/openid-connect/token"


@pytest.mark.parametrize(("action", "sent_to"), [
    pytest.param(f"http://keycloak.localhost:8180{LOGIN}?session_code=c",
                 f"http://keycloak.localhost:18080{LOGIN}?session_code=c", id="the configured host on another port"),
    # The admin's password goes to the identity provider's origin alone, whatever origin the page's form names
    pytest.param(f"https://elsewhere.example{LOGIN}?session_code=c",
                 f"http://keycloak.localhost:18080{LOGIN}?session_code=c", id="a hostile action on another origin"),
    pytest.param("//elsewhere.example/take", "http://keycloak.localhost:18080/take", id="a scheme-relative action"),
    pytest.param("https://someone@elsewhere.example:8443/take", "http://keycloak.localhost:18080/take",
                 id="a user and a port of its own"),
    pytest.param(f"{LOGIN}?execution=e", f"http://keycloak.localhost:18080{LOGIN}?execution=e",
                 id="a relative action"),
])
def test_given_a_forms_action_when_sent_then_on_the_identity_providers_origin(action, sent_to):
    # Arrange: the action above, and TOKEN_URL, the origin the run reaches the identity provider on

    # Act
    url = same_origin(action, TOKEN_URL)

    # Assert
    assert url == sent_to


@pytest.mark.parametrize(("set_cookies", "cookie"), [
    pytest.param(["AUTH_SESSION_ID=a1.kc-0; Version=1; Path=/realms/acme/; SameSite=None; Secure; HttpOnly",
                  "KC_RESTART=r3start; Version=1; Path=/realms/acme/; HttpOnly"],
                 "AUTH_SESSION_ID=a1.kc-0; KC_RESTART=r3start", id="their attributes left out"),
    pytest.param(["  KC_STATE_CHECKER=st ; Path=/"], "KC_STATE_CHECKER=st", id="spaces around"),
    pytest.param(["Secure; HttpOnly", "AUTH_SESSION_ID=a1"], "AUTH_SESSION_ID=a1", id="a header with no name=value"),
    pytest.param(["KC_AUTH_SESSION_HASH=h=="], "KC_AUTH_SESSION_HASH=h==", id="a value holding ="),
    pytest.param([], "", id="none"),
])
def test_given_set_cookie_headers_when_sent_back_then_each_name_and_value(set_cookies, cookie):
    # Arrange: the headers above

    # Act
    found = cookies_of(set_cookies)

    # Assert
    assert found == cookie


def test_given_frames_when_a_tools_evidence_is_read_then_its_evidence_frames_in_order():
    # Arrange
    events = [{"type": "tool_call", "tool": SEARCH}, {"type": "evidence", "id": "ev-1", "tool": SEARCH},
              {"type": "evidence", "id": "ev-2", "tool": READ}, {"type": "evidence", "id": "ev-3", "tool": SEARCH},
              {"type": "done"}]

    # Act
    found = evidence_of(events, SEARCH)

    # Assert
    assert [e["id"] for e in found] == ["ev-1", "ev-3"]


SOURCES = ("read_budget", SEARCH, READ)


@pytest.mark.parametrize(("evidence", "missing"), [
    pytest.param([{"source": "read_budget"}, {"source": SEARCH}, {"source": READ}], [], id="each"),
    # The passages' evidence, whose outside the step checks, may not go unchecked behind the rows'
    pytest.param([{"source": "read_budget"}, {"source": SEARCH}], [READ], id="the passages' missing"),
    pytest.param([{"source": "read_budget"}, {"source": READ}], [SEARCH], id="the rows' missing"),
    pytest.param([{"source": SEARCH}, {"source": READ}, {"source": SEARCH}], ["read_budget"],
                 id="the governed tool's missing"),
    pytest.param([], list(SOURCES), id="none"),
])
def test_given_a_documents_evidence_when_its_sources_are_asked_for_then_those_it_lacks(evidence, missing):
    # Arrange: the evidence above

    # Act
    found = missing_sources(evidence, SOURCES)

    # Assert
    assert found == missing


def test_given_clean_logs_when_judged_then_how_many_distinct_values_were_looked_for():
    # Arrange: a token held twice, as a run may add the one it already holds, and a password never set
    held = {"a token": ["tok-1", "tok-1", "tok-2"], "the client's secret": ["s3cret-1"], "a password": ["", None]}

    # Act
    looked = none_held({"the connector's log": "started\nanswered", "the backend's log": "ready"}, held)

    # Assert: what a step says it looked for counts each value once
    assert looked == {"a token": 2, "the client's secret": 1, "a password": 0}


@pytest.mark.parametrize(("texts", "named"), [
    pytest.param({"the connector's log": "exchange with s3cret-1", "the backend's log": "ready"},
                 {"the connector's log": ["the client's secret"]}, id="a secret"),
    pytest.param({"the connector's log": "started", "the backend's log": "bearer eyJhbGciOiJub25lIn0.eyJ9.c2ln"},
                 {"the backend's log": ["text of a JWT's form"]}, id="a JWT's form"),
])
def test_given_a_log_holding_a_value_when_judged_then_refused_naming_where_and_what(texts, named):
    # Arrange: the texts above

    # Act
    with pytest.raises(Failed) as refused:
        none_held(texts, {"the client's secret": ["s3cret-1"]})

    # Assert: named, never shown
    said = str(refused.value)
    leaked = "s3cret-1" in said
    assert not leaked  # first: a failing comparison below would print the text
    assert said == str(named)


@pytest.mark.parametrize(("texts", "said"), [
    # A log read from no pod is empty: a run that looked in it proved nothing
    pytest.param({"the connector's log": "", "the backend's log": "ready"},
                 "the connector's log is empty, which proves nothing", id="no pod's log"),
    pytest.param({"the connector's log": "started", "the backend's log": " \n"},
                 "the backend's log is empty, which proves nothing", id="a blank log"),
    pytest.param({"the connector's log": "", "the backend's log": ""},
                 "the connector's log and the backend's log are empty, which proves nothing", id="both"),
])
def test_given_an_empty_log_when_judged_then_refused(texts, said):
    # Arrange: the texts above

    # Act
    with pytest.raises(Failed) as refused:
        none_held(texts, {"the client's secret": ["s3cret-1"]})

    # Assert
    assert str(refused.value) == said
