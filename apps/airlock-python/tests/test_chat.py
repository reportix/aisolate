import asyncio
import io
import json
import logging
import re
import threading
import time
from dataclasses import replace
from datetime import UTC, datetime

import jsonschema
import pytest
from aisolate import AirlockRef, Conversation, Evidence, Stage, Status, Verdict
from aisolate import Principal as SdkPrincipal
from aisolate.build import Handler
from aisolate_runtime import borrowed
from opentelemetry import trace
from support import (AIRLOCK, APPENDED, EMPTY, ERIC, GOOD, IN_FORMAT, INGEST_TOKEN, IVY, KEEPER, LEO, OBLIGATIONS_HASH,
                     OPENED, PATH, RECALL, SALARY, WORKFORCE_COST_PATH, AuditBackend, ConversationRecall, FakeLenders,
                     Model, ModelUnavailable, People, Reply, ToolCallFailedException, Tools, Trickling, Verifier, frames,
                     harness, lab, lines, open_sealed, person, pod_log, prompt, record_submissions, tool_call,
                     workforce_cost)

from aisolate_airlock import audit, conversations, jsonw, mcp_client, prompts
from aisolate_airlock.audit_keys import AuditKeys
from aisolate_airlock.conversations import APPENDS, Conversations
from aisolate_airlock.evidence import outside_passages
from aisolate_airlock.exchange import (COULD_NOT_COMPLETE, MAX_TOOL_CALLS_PER_EXCHANGE, AgentLoop, Manager,
                                       chat_answer)
from aisolate_airlock.lenders import Listed, ListFailed, NotLent, Unreachable
from aisolate_airlock.mcp_client import ToolSpec
from conftest import SPANS, conformance_dir, read_case

pytestmark = pytest.mark.anyio
SCHEMA = json.loads((conformance_dir() / "audit" / "audit-event.schema.json").read_text(encoding="utf-8"))
ASK = {"message": "What is my gross salary?"}
DRAFT = replace(AIRLOCK, version="trial", testers=("eric@example.com",))
DRAFT_PATH = PATH.replace("/versions/v1/", "/versions/trial/")
_SERVER = "http post /v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/chat"


async def test_given_admitted_question_when_streamed_then_events_in_order_and_one_audit_line():
    # Arrange
    model = Model(Reply("", [tool_call()]), IN_FORMAT)
    tools = Tools(SALARY)
    client, out = harness(model, tools)
    SPANS.clear()

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert response.status_code == 200
    assert response.headers["content-type"] == "text/event-stream;charset=UTF-8"
    assert response.headers["x-aisolate-revision"] == "7b2280eab4b5"
    events = frames(response.text)
    assert [kind for kind, _ in events] == ["tool_call", "evidence", "answer_chunk", "done"]
    assert list(events[1][1]) == ["id", "call_id", "tool", "entity", "row_count", "columns", "rule_version", "rules",
                                  "sql_hash", "data_source", "outside", "type"]
    assert events[1][1]["outside"] is False
    assert events[2][1] == {"content": "Your gross salary is 78,000 EUR.", "type": "answer_chunk"}
    assert events[3][1]["provenance"] == {"status": "all_sourced", "sourced": 1, "computed": 0, "unsourced": 0,
                                          "mismatch": 0}
    assert tools.calls == [("read_my_records", {"entity": "hr.compensation"}, "good",
                            {"airlock": "hr", "version": "v1", "revision": "7b2280eab4b5"})]
    shown = model.calls[1]["messages"][-1]["content"]
    assert shown == ('{"evidence_id":"ev-1","row_count":1,"rows":[{"row":"r1","self":true,"employee_id":3,'
                     '"full_name":"Elena Varga","gross_salary":78000.00}]}')
    [line] = lines(out)
    jsonschema.validate(line, SCHEMA)
    assert (line["outcome"], line["evidence"], line["model"]["calls"], line["model"]["input_tokens"]) == (
        "answered", ["ev-1"], 2, 100)
    assert line["tools"][0]["rows_hash"] == audit.rows_hash([{"self": True, "employee_id": 3,
                                                              "full_name": "Elena Varga", "gross_salary": 78000}])
    exchange = next(s for s in SPANS.get_finished_spans() if s.name == "exchange acme/hr")
    assert line["trace_id"] == format(exchange.context.trace_id, "032x")
    assert exchange.attributes["aisolate.outcome"] == "answered"
    assert exchange.attributes["aisolate.figures.sourced"] == "1"


async def test_given_a_tool_result_with_a_fingerprint_when_streamed_then_the_evidence_event_carries_rules_and_no_fingerprint():
    # Arrange: the tool server answers with the rule it applied and the fingerprint of it
    client, out = harness(Model(Reply("", [tool_call()]), IN_FORMAT), Tools(SALARY))

    # Act: the stream read to its end, so the line written after its last frame is there to read
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert: the browser learns which rules matched; what they bound is the audit line's alone, as the rows' hash is
    [evidence] = [data for kind, data in frames(response.text) if kind == "evidence"]
    assert evidence["rules"] == ["own-row"]
    assert "obligations_hash" not in evidence
    assert OBLIGATIONS_HASH not in response.text
    [tool] = lines(out)[0]["tools"]
    assert (tool["rules"], tool["obligations_hash"]) == (["own-row"], OBLIGATIONS_HASH)


@pytest.mark.parametrize("sent", [
    OBLIGATIONS_HASH,
    "",
    # A tool server of an older image sends none: the line must not say nothing was applied
    None,
], ids=["a fingerprint", "nothing applied", "none, from an older tool server"])
async def test_given_a_tool_result_when_the_exchange_ends_then_the_line_carries_its_rules_and_the_fingerprint_as_sent(
        sent):
    # Arrange
    result = {name: value for name, value in SALARY.items() if name != "obligations_hash"}
    if sent is not None:
        result = {**SALARY, "obligations_hash": sent}
    client, out = harness(Model(Reply("", [tool_call()]), IN_FORMAT), Tools(result))

    # Act
    await client.post(PATH, json=ASK, headers=GOOD)

    # Assert: present on the entry whatever was sent, null included
    [tool] = lines(out)[0]["tools"]
    assert tool["rules"] == ["own-row"]
    assert "obligations_hash" in tool
    assert tool["obligations_hash"] == sent


async def test_given_accept_json_when_asked_then_one_document_with_the_twelve_fields():
    # Arrange
    client, _ = harness(Model(Reply("", [tool_call()]), IN_FORMAT), Tools(SALARY))

    # Act
    response = await client.post(PATH, json=ASK, headers={**GOOD, "Accept": "application/json"})

    # Assert
    body = response.json()
    assert list(body) == ["answer", "dont_know", "segments", "figures", "tables", "quotes", "provenance", "evidence",
                          "tool_errors", "verification", "revision", "trace_id"]
    assert body["tool_errors"] == []
    assert body["evidence"] == [{"id": "ev-1", "source": "read_my_records", "name": "hr.compensation", "rows": 1,
                                 "data_source": "hr", "outside": False}]
    assert body["verification"] == {"verified": False, "verdicts": []}
    assert len(body["trace_id"]) == 32


# A borrowed call that hit its lender's limit, and a borrowed tool the exchange did not offer: each event as the
# exchange emits it, its lender the audit line's alone.
LENT_BY = {"space": "hr-acme", "airlock": "hr-contracts", "version": "v2", "kind": "airlock"}
BORROWED_EVENTS = [
    {"id": "call-2", "tool": "hr-contracts/read_headcount", "args": {"department": "Engineering"}, "type": "tool_call",
     "_lender": LENT_BY},
    {"call_id": "call-2", "tool": "hr-contracts/read_headcount", "error": "limit", "type": "tool_error",
     "_data_source": None, "_lender": LENT_BY},
    {"call_id": None, "tool": "budget/read_budget", "error": "not_lent", "type": "tool_error"},
]


async def test_given_a_borrowed_calls_events_when_streamed_then_nothing_of_its_lender_is_written(monkeypatch):
    # Arrange: an exchange that emits a borrowed call's events, as the exchange will (Task 8's)
    async def borrowing(self, airlock, message, manager, client, emit, *rest, **named):
        for event in BORROWED_EVENTS:
            emit(event)

    monkeypatch.setattr(AgentLoop, "answer_user_message", borrowing)
    client, _ = harness(Model())

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert: the browser has the tool by its documents' name, and nothing else of where it is lent
    assert frames(response.text) == [
        ("tool_call", {"id": "call-2", "tool": "hr-contracts/read_headcount", "args": {"department": "Engineering"},
                       "type": "tool_call"}),
        ("tool_error", {"call_id": "call-2", "tool": "hr-contracts/read_headcount", "error": "limit",
                        "type": "tool_error"}),
        ("tool_error", {"call_id": None, "tool": "budget/read_budget", "error": "not_lent", "type": "tool_error"})]
    assert "hr-acme" not in response.text


async def test_given_an_unavailable_tool_when_collected_then_its_tool_error_has_no_call_id():
    # Arrange: a borrowed tool the exchange did not offer, told before the model was asked
    events = [BORROWED_EVENTS[2], {"content": "I don't know.", "type": "answer_chunk"}]

    # Act
    answer = chat_answer(events, "r1", None)

    # Assert: as the stream told it, a null call id written as null, since it was no call
    assert answer["tool_errors"] == [{"call_id": None, "tool": "budget/read_budget", "error": "not_lent"}]
    assert jsonw.dumps(answer["tool_errors"][0]) == '{"call_id":null,"tool":"budget/read_budget","error":"not_lent"}'


@pytest.mark.parametrize("headers", [{}, {"Authorization": "Bearer bad"}, {"Authorization": "Basic good"}],
                         ids=["no-token", "bad-token", "not-bearer"])
async def test_given_no_valid_token_when_asked_then_401_with_challenge_and_model_never_called(headers):
    # Arrange
    model = Model()
    client, out = harness(model)

    # Act
    response = await client.post(PATH, json=ASK, headers=headers)

    # Assert
    assert response.status_code == 401
    assert response.text == '{"status":401,"title":"Unauthorized"}'
    assert response.headers["www-authenticate"] == (
        'Bearer resource_metadata="http://aisolate.localhost/.well-known/oauth-protected-resource"')
    assert (model.calls, out.getvalue()) == ([], "")


@pytest.mark.parametrize(("claims", "reason"), [({"realm_access": {"roles": ["intern"]}}, "role"),
                                                ({"azp": "other-app"}, "client")], ids=["role", "client"])
async def test_given_unlisted_role_or_client_when_asked_then_403_and_one_refusal_line(claims, reason):
    # Arrange
    model = Model()
    client, out = harness(model, verifier=Verifier(**claims))
    before = audit.REFUSALS.labels(airlock="hr", version="v1", reason=reason)._value.get()

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert (response.status_code, response.json()["detail"]) == (403, "forbidden")
    [line] = lines(out)
    jsonschema.validate(line, SCHEMA)
    assert (line["event"], line["outcome"], line["reason"], line["question"]) == (
        "refusal", "refused", reason, ASK["message"])
    assert model.calls == []
    assert audit.REFUSALS.labels(airlock="hr", version="v1", reason=reason)._value.get() == before + 1


@pytest.mark.parametrize(("azp", "status", "logged"), [("knime", 200, None), ("n8n", 403, "acme/hr does not admit client n8n")],
                         ids=["listed", "unlisted"])
async def test_given_machine_client_when_asked_then_admitted_by_its_client_id_alone(caplog, azp, status, logged):
    # Arrange
    client, _ = harness(Model(Reply("", [tool_call()]), IN_FORMAT), Tools(SALARY),
                        verifier=Verifier(email=None, azp=azp), airlock=replace(AIRLOCK, clients=("knime",)))

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert response.status_code == status
    assert [r.getMessage().split(": ", 1)[1] for r in caplog.records if "does not admit" in r.getMessage()] == (
        [logged] if logged else [])


async def test_given_draft_when_admitted_non_tester_asks_then_403_and_refusal_line_with_reason_tester(caplog):
    # Arrange: the airlock admits nora, by its role and its client; the draft's testers do not list her
    model = Model()
    client, out = harness(model, verifier=Verifier(email="nora@example.com"), airlock=DRAFT)
    before = audit.REFUSALS.labels(airlock="hr", version="trial", reason="tester")._value.get()

    # Act
    response = await client.post(DRAFT_PATH, json=ASK, headers=GOOD)

    # Assert: the 403 of any refusal, and the one line that says why
    assert (response.status_code, response.json()["detail"]) == (403, "forbidden")
    [line] = lines(out)
    jsonschema.validate(line, SCHEMA)
    assert (line["event"], line["outcome"], line["reason"], line["user"], line["airlock"], line["version"],
            line["question"]) == ("refusal", "refused", "tester", "nora@example.com", "hr", "trial", ASK["message"])
    assert model.calls == []
    assert audit.REFUSALS.labels(airlock="hr", version="trial", reason="tester")._value.get() == before + 1
    assert [r.getMessage().split(": ", 1)[1] for r in caplog.records if "does not admit" in r.getMessage()] == [
        "acme/hr does not admit client acme-chat: not a tester of draft trial"]


@pytest.mark.parametrize("conversation", [None, "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10"], ids=["none", "named"])
async def test_given_draft_when_admitted_non_tester_asks_in_a_conversation_then_the_tester_refusal_names_it(
        conversation):
    # Arrange: the airlock admits nora, by its role and its client; the draft's testers do not list her
    client, out = harness(Model(), verifier=Verifier(email="nora@example.com"), airlock=DRAFT)
    body = ASK if conversation is None else {**ASK, "conversation": conversation}

    # Act
    response = await client.post(DRAFT_PATH, json=body, headers=GOOD)

    # Assert: the id the request named, null when none, right after client as on every line
    assert response.status_code == 403
    [line] = lines(out)
    jsonschema.validate(line, SCHEMA)
    assert (line["reason"], line["conversation"]) == ("tester", conversation)
    keys = list(line)
    assert keys[keys.index("client"):keys.index("client") + 3] == ["client", "conversation", "text"]


async def test_given_draft_when_tester_asks_then_admitted():
    # Arrange: eric holds the airlock's role and is the draft's tester, in whatever case of the letters A to Z
    client, out = harness(Model(Reply("", [tool_call()]), IN_FORMAT), Tools(SALARY),
                          verifier=Verifier(email="Eric@Example.com"), airlock=DRAFT)

    # Act
    response = await client.post(DRAFT_PATH, json=ASK, headers=GOOD)

    # Assert: answered, and nothing refused
    assert response.status_code == 200
    assert [line["event"] for line in lines(out)] == ["exchange"]


@pytest.mark.parametrize(("claims", "testers", "reason", "user"), [
    ({"email": "eric@example.com", "realm_access": {"roles": ["intern"]}}, ("eric@example.com",), "role",
     "eric@example.com"),
    ({"email": "eric@example.com", "azp": "n8n"}, ("eric@example.com",), "client", "eric@example.com"),
    ({"email": None, "azp": "knime"}, ("eric@example.com",), "tester", "u-1"),
    ({"email": None}, ("eric@example.com",), "tester", "u-1"),
    ({"email": ""}, ("eric@example.com",), "tester", ""),
    ({"email": "eric@example.com"}, (), "tester", "eric@example.com"),
], ids=["a tester without the role", "a tester from another client", "the machine client", "no e-mail", "an empty e-mail",
        "a draft nobody can ask"])
async def test_given_draft_when_asked_then_the_airlock_decides_first_and_its_testers_after(claims, testers, reason,
                                                                                         user):
    # Arrange: knime is the airlock's machine client, admitted by its client id alone where the version is no draft
    model = Model()
    client, out = harness(model, verifier=Verifier(**claims), airlock=replace(DRAFT, clients=("knime",), testers=testers))

    # Act
    response = await client.post(DRAFT_PATH, json=ASK, headers=GOOD)

    # Assert: the line names the e-mail claim as sent, an empty one too, and the sub only of a token without one
    assert response.status_code == 403
    assert [(line["reason"], line["user"]) for line in lines(out)] == [(reason, user)]
    assert model.calls == []


@pytest.mark.parametrize(("claims", "user"), [
    ({"email": "Eric@Example.com"}, "Eric@Example.com"),
    ({"email": ""}, ""),
    ({"email": None, "azp": "knime", "sub": "sa-1"}, "sa-1"),
], ids=["an e-mail, its case kept", "an empty e-mail", "no e-mail: the machine client's sub"])
async def test_given_admitted_token_when_answered_then_the_exchange_line_names_its_email_as_sent(claims, user):
    # Arrange: the airlock admits by role, so a token whose e-mail claim is the empty string is answered; the
    # schema's user is the claim as sent, and Java writes it so (AgentLoopService)
    client, out = harness(Model(Reply("", [tool_call()]), IN_FORMAT), Tools(SALARY), verifier=Verifier(**claims),
                          airlock=replace(AIRLOCK, clients=("knime",)))

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert response.status_code == 200
    assert [(line["event"], line["user"]) for line in lines(out)] == [("exchange", user)]


@pytest.mark.parametrize(("path", "body", "status", "detail"), [
    ("/v1/spaces/other/airlocks/hr/versions/v1/chat", ASK, 404, "unknown airlock"),
    ("/v1/spaces/acme/airlocks/sales/versions/v1/chat", ASK, 404, "unknown airlock"),
    ("/v1/spaces/acme/airlocks/hr/versions/v2/chat", ASK, 404, "unknown airlock"),
    (PATH, {"message": "  "}, 400, "message is blank or too long"),
    (PATH, {"message": "x" * 4001}, 400, "message is blank or too long"),
    (PATH, {"other": "x"}, 400, "message is blank or too long"),
], ids=["space", "airlock", "version", "blank", "too-long", "missing"])
async def test_given_unknown_airlock_or_bad_message_when_asked_then_problem_and_no_audit_line(path, body, status,
                                                                                             detail):
    # Arrange
    client, out = harness(Model())

    # Act
    response = await client.post(path, json=body, headers=GOOD)

    # Assert
    assert (response.status_code, response.json()["detail"]) == (status, detail)
    assert response.headers["content-type"] == "application/problem+json"
    assert out.getvalue() == ""


async def test_given_no_ingest_when_a_person_asks_then_no_thread_is_asked_for_a_key(monkeypatch):
    # Arrange: a pod without an ingest has no key to ask for; nothing else in this exchange takes a thread either
    client, out = harness(Model(Reply("", [tool_call()]), IN_FORMAT), Tools(SALARY))
    submitted = record_submissions(monkeypatch)

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert: answered, its line clear, and no thread pool was handed anything
    assert response.status_code == 200
    assert lines(out)[0]["text"] == "clear"
    assert submitted == []


@pytest.fixture
def backend():
    stub = AuditBackend()
    yield stub
    stub.close()


def _sealing(backend, tmp_path, max_bytes: int = 1 << 20, fail_closed: bool = True) -> tuple[audit.AuditSink, AuditKeys]:
    """A pod with an ingest, its keys asked of the stub. Nothing sends, so the buffer keeps lines."""
    token = tmp_path / "token"
    token.write_text("the-ingest-token\n")
    sink = audit.AuditSink(backend.ingest_url, str(token), str(tmp_path / "buffer"), max_bytes, fail_closed)
    sink.dir.mkdir()
    return sink, AuditKeys(backend.keys_url, str(token))


async def test_given_a_full_buffer_when_asked_then_unavailable_before_any_key_is_asked(backend, tmp_path):
    # Arrange: failing closed, and the buffer holds nothing more
    sink, keys = _sealing(backend, tmp_path, max_bytes=0)
    model = Model()
    client, out = harness(model, sink=sink, keys=keys, verifier=Verifier(email="ivy@other.example"))

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert: an admitted question's line could not be kept, so its key is not worth asking
    assert (response.status_code, response.json()["detail"]) == (503, "audit unavailable")
    assert backend.key_requests == []
    assert (out.getvalue(), model.calls) == ("", [])


async def test_given_an_unknown_airlock_when_asked_then_not_found_before_any_key_is_asked(backend, tmp_path):
    # Arrange: a 404 writes no line, so it needs no key
    sink, keys = _sealing(backend, tmp_path)
    client, out = harness(Model(), sink=sink, keys=keys)

    # Act
    response = await client.post("/v1/spaces/acme/airlocks/sales/versions/v1/chat", json=ASK, headers=GOOD)

    # Assert
    assert (response.status_code, response.json()["detail"]) == (404, "unknown airlock")
    assert backend.key_requests == []
    assert out.getvalue() == ""


@pytest.mark.parametrize(("verifier", "airlock", "sub"), [
    (Verifier(), AIRLOCK, "u-1"),
    (Verifier(email=None, azp="knime", sub="sa-1"), replace(AIRLOCK, clients=("knime",)), "sa-1"),
], ids=["a person with an e-mail", "a machine client"])
async def test_given_a_person_when_admitted_then_the_key_of_their_sub_is_asked(verifier, airlock, sub, backend,
                                                                               tmp_path):
    # Arrange
    sink, keys = _sealing(backend, tmp_path)
    client, out = harness(Model(Reply("", [tool_call()]), IN_FORMAT), Tools(SALARY), verifier=verifier,
                          airlock=airlock, sink=sink, keys=keys)

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert: the person is the token's sub, never the e-mail, which can change hands; their key seals the line
    assert response.status_code == 200
    [request] = backend.key_requests
    assert json.loads(request.body) == {"space": "acme", "airlock": "hr", "version": "v1", "subject": sub}
    [line] = lines(out)
    jsonschema.validate(line, SCHEMA)
    assert (line["text"], line["sealed"]["key_id"]) == ("sealed", AuditBackend.KEY_ID)


@pytest.mark.parametrize("role", ["employee", "intern"], ids=["admitted", "refused"])
async def test_given_no_key_and_fail_closed_when_asked_then_audit_unavailable_and_no_line(role, backend, tmp_path):
    # Arrange: employee would be admitted, intern refused; the backend makes no key now
    backend.answer_keys(503, "")
    sink, keys = _sealing(backend, tmp_path)
    model = Model()
    client, out = harness(model, sink=sink, keys=keys, verifier=Verifier(realm_access={"roles": [role]}))

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert: refused before the role is looked at, and no line, sealed or clear
    assert (response.status_code, response.json()["detail"]) == (503, "audit unavailable")
    assert len(backend.key_requests) == 1
    assert (out.getvalue(), list(sink.dir.iterdir()), model.calls) == ("", [], [])


async def test_given_a_refused_role_when_asked_then_its_refusal_is_sealed(backend, tmp_path):
    # Arrange: a valid token, so the person is known and the refusal sealed for them
    sink, keys = _sealing(backend, tmp_path)
    client, out = harness(Model(), sink=sink, keys=keys, verifier=Verifier(realm_access={"roles": ["intern"]}))

    # Act
    response = await client.post(PATH, json={"message": "What does Eric earn?"}, headers=GOOD)

    # Assert
    assert (response.status_code, response.json()["detail"]) == (403, "forbidden")
    assert "What does Eric earn?" not in out.getvalue()
    [line] = lines(out)
    jsonschema.validate(line, SCHEMA)
    assert (line["text"], line["outcome"]) == ("sealed", "refused")
    assert open_sealed(line, AuditBackend.private_key())["question"] == '"What does Eric earn?"'


async def test_given_draft_when_admitted_non_tester_asks_then_its_refusal_is_sealed(backend, tmp_path):
    # Arrange: the airlock admits nora, by its role and its client; the draft's testers do not list her
    sink, keys = _sealing(backend, tmp_path)
    client, out = harness(Model(), sink=sink, keys=keys, airlock=DRAFT, verifier=Verifier(email="nora@example.com"))

    # Act
    response = await client.post(DRAFT_PATH, json={"message": "What does Eric earn?"}, headers=GOOD)

    # Assert: sealed for her as a refused role's line is, its reason readable beside it
    assert (response.status_code, response.json()["detail"]) == (403, "forbidden")
    assert "What does Eric earn?" not in out.getvalue()
    [line] = lines(out)
    jsonschema.validate(line, SCHEMA)
    assert (line["text"], line["outcome"], line["reason"]) == ("sealed", "refused", "tester")
    assert open_sealed(line, AuditBackend.private_key())["question"] == '"What does Eric earn?"'


async def test_given_no_key_and_not_failing_closed_when_a_role_is_refused_then_forbidden_and_the_line_is_dropped(
        backend, tmp_path):
    # Arrange
    backend.answer_keys(503, "")
    sink, keys = _sealing(backend, tmp_path, fail_closed=False)
    client, out = harness(Model(), sink=sink, keys=keys, fail_closed=False,
                          verifier=Verifier(realm_access={"roles": ["intern"]}))
    dropped = audit.DROPPED._value.get()

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert: the refusal stands; its line is dropped and counted, never written in clear
    assert (response.status_code, response.json()["detail"]) == (403, "forbidden")
    assert (out.getvalue(), list(sink.dir.iterdir())) == ("", [])
    assert audit.DROPPED._value.get() == dropped + 1


async def test_given_model_invents_a_tool_when_answering_then_told_it_is_not_available_and_no_frame():
    # Arrange
    model = Model(Reply("", [tool_call("drop_tables")]), "Hello, I can help with HR.")
    client, out = harness(model, Tools())

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert [kind for kind, _ in frames(response.text)] == ["answer_chunk", "done"]
    assert model.calls[0]["messages"][-1]["role"] == "user"
    assert model.calls[1]["messages"][-1] == {"role": "tool", "content": "Tool not available: drop_tables",
                                              "tool_name": "drop_tables"}
    assert lines(out)[0]["tools"] == []


async def test_given_rules_grant_no_row_when_answered_then_exactly_i_dont_know():
    # Arrange
    client, out = harness(Model(Reply("", [tool_call()]), "Your salary is 99,000 EUR."), Tools(EMPTY))

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert frames(response.text)[2][1]["content"] == prompts.I_DONT_KNOW
    assert lines(out)[0]["outcome"] == "dont_know"


@pytest.mark.parametrize(("failure", "error", "data_source", "answer"), [
    (ToolCallFailedException("The data source refused the login", "login_refused", "hr"), "login_refused", "hr",
     prompts.COULD_NOT_REACH_DATA),
    (ToolCallFailedException("The data source could not be reached", "unreachable", "hr"), "unreachable", "hr",
     prompts.COULD_NOT_REACH_DATA),
    (ToolCallFailedException("the tool server could not be reached"), "failed", None, prompts.I_DONT_KNOW),
], ids=["login-refused", "unreachable", "failed"])
async def test_given_tool_call_fails_when_answered_then_its_category_reaches_the_stream_and_the_audit(
        failure, error, data_source, answer):
    # Arrange
    model = Model(Reply("", [tool_call()]), "Your salary is 99,000 EUR.")
    client, out = harness(model, Tools(failure))

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert model.calls[1]["messages"][-1]["content"] == f"Error: {failure}"
    assert frames(response.text)[1] == ("tool_error", {"call_id": "call-1", "tool": "read_my_records", "error": error,
                                                       "type": "tool_error"})
    assert frames(response.text)[2][1]["content"] == answer
    # Nothing was applied to a call that failed: neither the rules nor their fingerprint
    assert lines(out)[0]["tools"] == [{"name": "read_my_records", "args": None, "data_source": data_source,
                                      "rows": None, "rule_version": None, "rules": None, "obligations_hash": None,
                                      "sql_hash": None, "rows_hash": None, "error": error}]
    jsonschema.validate(lines(out)[0], SCHEMA)


@pytest.mark.parametrize(("second", "answer"), [
    (ToolCallFailedException("The data source could not be reached", "unreachable", "sales"),
     prompts.COULD_NOT_REACH_DATA),
    (ToolCallFailedException("Invalid arguments: unknown op: regex"), prompts.I_DONT_KNOW),
], ids=["every-call-on-its-data-source", "one-call-otherwise"])
async def test_given_two_failed_calls_when_answered_then_could_not_reach_only_when_every_one_failed_on_its_data(
        second, answer):
    # Arrange
    model = Model(Reply("", [tool_call(), tool_call()]), "Your salary is 99,000 EUR.")
    tools = Tools(ToolCallFailedException("The data source refused the login", "login_refused", "hr"), second)
    client, _ = harness(model, tools)

    # Act
    response = await client.post(PATH, json=ASK, headers={**GOOD, "Accept": "application/json"})

    # Assert
    body = response.json()
    assert body["answer"] == answer
    assert [e["error"] for e in body["tool_errors"]] == ["login_refused", second.error]


async def test_given_model_keeps_calling_tools_when_budget_spent_then_answers_without_tools_from_evidence():
    # Arrange: four different calls, so none is a repeat answered from an earlier one
    model = Model(Reply("", [tool_call(arguments={"entity": "hr.compensation", "limit": n}) for n in range(4)]),
                  IN_FORMAT)
    client, out = harness(model, Tools(SALARY, SALARY, SALARY))

    # Act
    await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    last = model.calls[1]
    assert last["tools"] is None
    assert last["messages"][-1]["content"].startswith(prompts.ANSWER_NOW + "\n\n[ev-1] ")
    assert [t["rows"] for t in lines(out)[0]["tools"]] == [1, 1, 1]


async def test_given_model_repeats_a_tool_call_when_answering_then_run_once_and_the_repeat_told_it_has_the_result():
    # Arrange: the same call twice, then the answer
    model = Model(Reply("", [tool_call()]), Reply("", [tool_call()]), IN_FORMAT)
    tools = Tools(SALARY, SALARY)
    client, out = harness(model, tools)

    # Act
    await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert len(tools.calls) == 1
    first, repeat = model.calls[1]["messages"][-1]["content"], model.calls[2]["messages"][-1]["content"]
    assert repeat == prompts.REPEATED_CALL % "read_my_records" + "\n\n" + first
    [line] = lines(out)
    assert (len(line["tools"]), line["evidence"], line["model"]["calls"]) == (1, ["ev-1"], 3)


async def test_given_model_twice_out_of_format_when_grounding_then_asks_in_format_retries_once_and_shows_raw():
    # Arrange
    model = Model(Reply("", [tool_call()]), "It is 78,000 EUR.", "not json", "[1]")
    client, out = harness(model, Tools(SALARY))

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert model.calls[2]["schema"] == prompts.ANSWER_FORMAT_SCHEMA
    assert model.calls[2]["messages"][-1]["content"].startswith(prompts.ANSWER_IN_FORMAT + "\n\n[ev-1] ")
    assert model.calls[3]["messages"][-1]["content"] == prompts.RETRY % "it is not JSON"
    done = frames(response.text)[-1][1]
    assert (done["answer"], done["provenance"]["status"]) == ("It is 78,000 EUR.", "has_unsourced")
    assert lines(out)[0]["model"]["calls"] == 4


async def test_given_model_answers_without_tools_when_tools_offered_then_nudged_once():
    # Arrange
    model = Model("I think 50,000.", Reply("", [tool_call()]), IN_FORMAT)
    client, _ = harness(model, Tools(SALARY))

    # Act
    await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert model.calls[1]["messages"][-2:] == [{"role": "assistant", "content": "I think 50,000."},
                                               {"role": "user", "content": prompts.USE_TOOLS_NUDGE}]


@pytest.mark.parametrize(("accept", "status"), [("text/event-stream", 200), ("application/json", 503)])
async def test_given_model_unreachable_when_asked_then_model_unavailable_and_reason_llm_unavailable(accept, status):
    # Arrange
    client, out = harness(Model(ModelUnavailable("ConnectError")))

    # Act
    response = await client.post(PATH, json=ASK, headers={**GOOD, "Accept": accept})

    # Assert
    assert response.status_code == status
    if status == 200:
        assert frames(response.text) == [("error", {"message": prompts.ERROR_MODEL_UNAVAILABLE, "type": "error"})]
    else:
        assert response.json()["detail"] == prompts.ERROR_MODEL_UNAVAILABLE
    [line] = lines(out)
    assert (line["outcome"], line["reason"], line["model"]["calls"], line["figures"]) == (
        "error", "llm_unavailable", 1, None)


async def test_given_exchange_when_traced_then_no_span_carries_what_was_said_or_who_asked():
    # Arrange
    client, _ = harness(Model(Reply("", [tool_call()]), IN_FORMAT), Tools(SALARY))
    SPANS.clear()

    # Act
    await client.post(PATH, json={**ASK, "conversation": "conversation-traced"}, headers=GOOD)

    # Assert
    names = [s.name for s in SPANS.get_finished_spans()]
    assert {"admission", "tool read_my_records", "exchange acme/hr", _SERVER} <= set(names)
    said = [ASK["message"], "78,000", "elena", "Elena", "employee", "78000", "conversation-traced"]
    for span in SPANS.get_finished_spans():
        text = json.dumps({"name": span.name, "attributes": dict(span.attributes or {}),
                           "events": [e.name for e in span.events], "status": span.status.description})
        assert not any(s in text for s in said), text


async def test_given_model_still_calls_tools_when_it_may_not_then_error_and_no_answer():
    # Arrange: each of the two rounds ends only on the request that overruns its own budget
    requests = 2 * (MAX_TOOL_CALLS_PER_EXCHANGE + 1)
    model = Model(*[Reply("", [tool_call()]) for _ in range(requests)])
    client, out = harness(model, Tools(SALARY, SALARY, SALARY))

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert len(model.calls) == requests
    assert model.calls[-1]["tools"] is None
    assert model.calls[-1]["messages"][-1] == {"role": "tool", "content": "Tool not available: read_my_records",
                                               "tool_name": "read_my_records"}
    events = frames(response.text)
    assert events[-1] == ("error", {"message": prompts.ERROR_COULD_NOT_COMPLETE, "type": "error"})
    assert "done" not in [kind for kind, _ in events]
    assert lines(out)[0]["reason"] == "internal"


async def test_given_token_without_email_when_refused_then_audit_user_is_sub():
    # Arrange
    client, out = harness(Model(Reply("", [])), Tools(SALARY), verifier=Verifier(email=None, azp="n8n", sub="sa-1"),
                        airlock=replace(AIRLOCK, clients=("knime",)))

    # Act
    response = await client.post(PATH, json=ASK, headers=GOOD)

    # Assert
    assert response.status_code == 403
    [line] = lines(out)
    assert line["user"] == "sa-1"


# ── a request in OpenAI's format, as the exchange and admission take it ──

def headless_agent(model, tools, lenders=None, max_duration=480.0) -> tuple[AgentLoop, audit.AuditLog, io.StringIO]:
    """The exchange of a pod without an ingest, and its stdout; ``lenders`` what it borrows from, none unless given."""
    out = io.StringIO()
    audit_log = audit.AuditLog(audit.AuditSink(None, None, None, 0, True), out=out)
    return AgentLoop(model, tools, [], audit_log, max_duration, lenders=lenders), audit_log, out


async def test_given_the_openai_format_when_answered_then_the_line_names_it_and_the_model_is_returned():
    # Arrange: a request in OpenAI's format whose caller sent system text; two model calls, each reporting its tokens
    agent, _, out = headless_agent(Model(Reply("", [tool_call()], 100, 20), Reply(IN_FORMAT, [], 100, 20)),
                                   Tools(SALARY))
    manager = Manager(SdkPrincipal("u-1", "elena@acme.example", frozenset({"employee"})),
                      AirlockRef(AIRLOCK.space, AIRLOCK.id, AIRLOCK.version, AIRLOCK.revision))
    events = []

    # Act
    used = await agent.answer_user_message(AIRLOCK, ASK["message"], manager, "acme-chat", events.append, "good",
                                           conversation=conversations.none(None),
                                           request_format=audit.RequestFormat.openai(True))

    # Assert: the line says how the request came, after client; the caller is handed what the line says the model
    # used, so the two never disagree
    [line] = lines(out)
    jsonschema.validate(line, SCHEMA)
    assert (line["outcome"], line["format"], line["caller_system_text"]) == ("answered", "openai", "ignored")
    keys = list(line)
    assert keys[keys.index("client"):keys.index("client") + 5] == [
        "client", "format", "caller_system_text", "conversation", "text"]
    assert used == {"provider": "ollama", "name": "qwen3.6:27b-q4_K_M", "calls": 2, "input_tokens": 200,
                    "output_tokens": 40}
    assert used == line["model"]


# ── a person's conversation, kept at the backend (the twins of ConversationChatIntegrationTest) ──

FORGETTER = replace(KEEPER, id="forgetter", keeps_conversations=False)
KEEPERS_DRAFT = replace(KEEPER, testers=("eric@acme.example",))


async def ask(client, airlock, token, message, conversation, accept="text/event-stream"):
    body = {"message": message} if conversation is None else {"message": message, "conversation": conversation}
    return await client.post(f"/v1/spaces/memory-lab/airlocks/{airlock.id}/versions/v1/chat", json=body,
                             headers={"Authorization": f"Bearer {token}", "Accept": accept})


def streamed(response) -> list[tuple[str, dict]]:
    assert response.status_code == 200, response.text
    return frames(response.text)


async def test_given_a_conversation_when_the_second_question_is_asked_then_the_model_is_told_the_first(
        conversation_backend, ingest_token_file):
    # Arrange: the first exchange streams, the second is collected
    model = Model("Three months.", "Six months.")
    client, _ = lab(model, conversation_backend, ingest_token_file)
    streamed(await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0001"))

    # Act
    second = await ask(client, KEEPER, ERIC, "And for a manager?", "conversation-0001", "application/json")

    # Assert
    assert second.status_code == 200, second.text
    assert "Conversation conversation-0001, asked before:" in prompt(model, 0)
    assert "asked before: [" not in prompt(model, 0)
    assert "Conversation conversation-0001, asked before: [What is my notice period?]" in prompt(model, 1)


async def test_given_another_conversation_when_asked_then_nothing_of_the_first(conversation_backend, ingest_token_file):
    # Arrange
    model = Model("Three months.", "Twenty days.", "Twenty days.")
    client, _ = lab(model, conversation_backend, ingest_token_file)
    streamed(await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0002"))

    # Act: another id, then none named
    streamed(await ask(client, KEEPER, ERIC, "How many days of leave?", "conversation-0003"))
    streamed(await ask(client, KEEPER, ERIC, "How many days of leave?", None))

    # Assert
    assert "Conversation conversation-0003, asked before:" in prompt(model, 1)
    assert "What is my notice period?" not in prompt(model, 1)
    assert "Conversation default, asked before:" in prompt(model, 2)
    assert "What is my notice period?" not in prompt(model, 2)


async def test_given_another_person_when_they_ask_under_the_same_id_then_nothing_of_the_first(
        conversation_backend, ingest_token_file):
    # Arrange
    model = Model("Three months.", "Three months.")
    client, _ = lab(model, conversation_backend, ingest_token_file)
    streamed(await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0004"))

    # Act
    streamed(await ask(client, KEEPER, LEO, "And mine?", "conversation-0004"))

    # Assert: the id is the client's, the person is the token's
    assert "Conversation conversation-0004, asked before:" in prompt(model, 1)
    assert "What is my notice period?" not in prompt(model, 1)


async def test_given_the_pod_started_again_when_the_conversation_goes_on_then_the_first_question_is_still_there(
        conversation_backend, ingest_token_file):
    # Arrange
    client, _ = lab(Model("Three months."), conversation_backend, ingest_token_file)
    streamed(await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0005"))

    # Act: a second pod of the same version, on the same backend
    restarted = Model("Six months.")
    again, _ = lab(restarted, conversation_backend, ingest_token_file)
    streamed(await ask(again, KEEPER, ERIC, "And for a manager?", "conversation-0005"))

    # Assert
    assert "Conversation conversation-0005, asked before: [What is my notice period?]" in prompt(restarted, 0)


async def test_given_a_person_the_airlock_does_not_admit_when_they_ask_then_the_backend_hears_nothing(
        conversation_backend, ingest_token_file):
    # Arrange: an intern, whom the airlock does not list
    model = Model()
    client, out = lab(model, conversation_backend, ingest_token_file)

    # Act
    streamed_ = await ask(client, KEEPER, IVY, "What is my notice period?", "conversation-0009")
    collected = await ask(client, KEEPER, IVY, "What is my notice period?", "conversation-0009", "application/json")

    # Assert: refused before any conversation is opened, so the person's token went nowhere; the refusal's line
    # names the conversation all the same
    assert (streamed_.status_code, collected.status_code) == (403, 403)
    assert conversation_backend.requests == []
    assert model.calls == []
    assert [(line["event"], line["conversation"]) for line in lines(out)] == [("refusal", "conversation-0009")] * 2


async def test_given_a_draft_that_keeps_conversations_when_a_person_who_is_no_tester_asks_then_the_backend_hears_nothing(
        conversation_backend, ingest_token_file):
    # Arrange: leo holds the airlock's role, and the draft's testers list eric alone
    model = Model()
    client, out = lab(model, conversation_backend, ingest_token_file, airlock=KEEPERS_DRAFT)

    # Act
    streamed_ = await ask(client, KEEPERS_DRAFT, LEO, "What is my notice period?", "conversation-0041")
    collected = await ask(client, KEEPERS_DRAFT, LEO, "What is my notice period?", "conversation-0041",
                          "application/json")

    # Assert: refused at admission, before any open, so nothing is appended and the person's token went nowhere;
    # the refusal's line names the conversation all the same
    assert (streamed_.status_code, collected.status_code) == (403, 403)
    assert conversation_backend.requests == []
    assert model.calls == []
    assert [(line["event"], line["reason"], line["conversation"]) for line in lines(out)] == [
        ("refusal", "tester", "conversation-0041")] * 2


@pytest.mark.parametrize("accept", ["text/event-stream", "application/json"])
async def test_given_a_draft_that_keeps_conversations_when_its_tester_asks_then_opened_and_appended_like_anyone(
        accept, conversation_backend, ingest_token_file):
    # Arrange: eric is the draft's tester, and asked it once before
    model = Model("Three months.", "Six months.")
    client, _ = lab(model, conversation_backend, ingest_token_file, airlock=KEEPERS_DRAFT)
    streamed(await ask(client, KEEPERS_DRAFT, ERIC, "What is my notice period?", "conversation-0042"))

    # Act
    response = await ask(client, KEEPERS_DRAFT, ERIC, "And for a manager?", "conversation-0042", accept)

    # Assert: each exchange opened with the version it asked and appended after its line, and the second recalls
    # the first
    assert response.status_code == 200, response.text
    assert [path for path, _, _ in conversation_backend.requests] == [OPENED, APPENDED, OPENED, APPENDED]
    opened = json.loads(conversation_backend.requests[2][2])
    assert (opened["airlock"], opened["version"], opened["conversation"]) == ("keeper", "v1", "conversation-0042")
    assert json.loads(conversation_backend.requests[3][2])["question"] == "And for a manager?"
    assert "Conversation conversation-0042, asked before: [What is my notice period?]" in prompt(model, 1)


@pytest.mark.parametrize("accept", ["text/event-stream", "application/json"])
async def test_given_the_askers_audit_key_unavailable_when_they_ask_then_503_and_no_conversation_is_opened(
        accept, backend, conversation_backend, ingest_token_file, tmp_path):
    # Arrange: the same pod with an audit ingest, failing closed, and the backend makes no audit key now
    backend.answer_keys(503, "")
    sink, keys = _sealing(backend, tmp_path)
    model = Model()
    client, out = harness(model, airlock=KEEPER, verifier=People(), handlers=[RECALL], sink=sink, keys=keys,
                          conversations=Conversations(conversation_backend.url, ingest_token_file))

    # Act
    response = await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0031", accept)

    # Assert: refused at admission, before the open, so the person's token went nowhere
    assert (response.status_code, response.json()["detail"]) == (503, "audit unavailable")
    assert len(backend.key_requests) == 1
    assert conversation_backend.requests == []
    assert (out.getvalue(), model.calls) == ("", [])


async def test_given_no_audit_key_and_not_failing_closed_when_asked_then_answered_without_a_line_and_remembered(
        backend, conversation_backend, ingest_token_file, tmp_path):
    # Arrange: the same pod with an audit ingest that does not fail closed; the backend makes no audit key now
    backend.answer_keys(503, "")
    sink, keys = _sealing(backend, tmp_path, fail_closed=False)
    client, out = harness(Model("Three months."), airlock=KEEPER, verifier=People(), handlers=[RECALL], sink=sink,
                          keys=keys, fail_closed=False,
                          conversations=Conversations(conversation_backend.url, ingest_token_file))
    before = datetime.now(UTC).replace(microsecond=0)

    # Act
    response = await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0032", "application/json")

    # Assert: the answer stands and its line is dropped, sealed nowhere and clear nowhere
    assert response.status_code == 200, response.text
    answer = response.json()
    assert answer["answer"] == "Three months."
    assert (out.getvalue(), list(sink.dir.iterdir())) == ("", [])
    # The exchange is remembered all the same, with what the line would have carried: its start and its trace
    assert [path for path, _, _ in conversation_backend.requests] == [OPENED, APPENDED]
    appended = json.loads(conversation_backend.requests[-1][2])
    assert appended["question"] == "What is my notice period?"
    assert len(appended["trace_id"]) == 32 and appended["trace_id"] == answer["trace_id"]
    assert before <= datetime.fromisoformat(appended["at"]) <= datetime.now(UTC)


@pytest.mark.parametrize("body", ['{"message":" ","conversation":"conversation-0014"}',
                                  '{"message":"What is my notice period?","conversation":"short"}'],
                         ids=["bad-message", "bad-conversation"])
async def test_given_a_body_that_is_no_request_when_asked_then_400_and_the_backend_hears_nothing(
        conversation_backend, ingest_token_file, body):
    # Arrange
    model = Model()
    client, out = lab(model, conversation_backend, ingest_token_file)

    # Act
    responses = [await client.post("/v1/spaces/memory-lab/airlocks/keeper/versions/v1/chat", content=body.encode(),
                                   headers={"Authorization": f"Bearer {ERIC}", "Content-Type": "application/json",
                                            "Accept": accept})
                 for accept in ("text/event-stream", "application/json")]

    # Assert: refused before the admission, so before any conversation is opened
    assert [r.status_code for r in responses] == [400, 400]
    assert (conversation_backend.requests, model.calls, out.getvalue()) == ([], [], "")


async def test_given_an_airlock_that_keeps_none_when_asked_then_the_backend_is_not_called(conversation_backend,
                                                                                         ingest_token_file):
    # Arrange
    model = Model("Three months.", "Six months.")
    client, _ = lab(model, conversation_backend, ingest_token_file, airlock=FORGETTER)

    # Act
    streamed(await ask(client, FORGETTER, ERIC, "What is my notice period?", "conversation-0006"))
    streamed(await ask(client, FORGETTER, ERIC, "And for a manager?", "conversation-0006"))

    # Assert: the handler is handed the id the request named, and never a question
    assert conversation_backend.requests == []
    assert "Conversation conversation-0006, asked before:" in prompt(model, 1)
    assert "asked before: [" not in prompt(model, 1)


async def test_given_the_backend_is_down_when_asked_then_the_answer_all_the_same(conversation_backend,
                                                                                  ingest_token_file, caplog):
    # Arrange
    model = Model("Three months.", "Three months.")
    client, _ = lab(model, conversation_backend, ingest_token_file)
    conversation_backend.stop()

    # Act
    events = streamed(await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0007"))
    collected = await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0007", "application/json")

    # Assert: memory is not fail-closed; the operator reads why
    assert events[-1][0] == "done"
    assert collected.status_code == 200, collected.text
    assert collected.json()["answer"] == "Three months."
    for n in (0, 1):
        assert "Conversation conversation-0007, asked before:" in prompt(model, n)
        assert "asked before: [" not in prompt(model, n)
    not_opened = [r.getMessage() for r in caplog.records if "conversation not opened" in r.getMessage()]
    assert not_opened == ["conversation not opened for memory-lab/keeper: ConnectError"] * 2


async def test_given_a_backend_whose_answer_never_ends_when_asked_then_the_answer_once_the_opens_wait_is_over(
        ingest_token_file, caplog):
    # Arrange: an answer whose body comes a byte at a time, each within the read's timeout
    trickling = Trickling()
    model = Model("Three months.")
    client, _ = harness(model, airlock=KEEPER, verifier=People(), handlers=[RECALL],
                        conversations=Conversations(trickling.url, ingest_token_file, open_wait=0.5))

    # Act
    started = time.monotonic()
    try:
        events = streamed(await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0013"))
    finally:
        trickling.stop()
    elapsed = time.monotonic() - started

    # Assert: the wait bounds the open whole, so the backend holds no exchange
    assert elapsed < 2.5
    assert events[-1][0] == "done"
    assert "asked before: [" not in prompt(model, 0)
    assert [r.getMessage() for r in caplog.records if "conversation not opened" in r.getMessage()] == [
        "conversation not opened for memory-lab/keeper: TimeoutError"]


async def test_given_an_append_cancelled_at_shutdown_when_it_stops_then_counted_failed_logged_and_cancelled_still(
        conversation_backend, ingest_token_file, caplog):
    # Arrange: an append the backend holds, as one still running when the pod stops and cancels what runs
    held = threading.Event()
    conversation_backend.at_append = lambda: held.wait(10)
    conversation = await Conversations(conversation_backend.url, ingest_token_file).open_for(
        KEEPER, "u-eric", ERIC, "conversation-0035")
    failed = APPENDS.labels(airlock="keeper", result="failed", version="v1")._value.get()
    recording = asyncio.ensure_future(conversation.record(datetime.now(UTC), None, "What is my notice period?",
                                                         None))
    while [path for path, _, _ in conversation_backend.requests] != [OPENED, APPENDED]:
        await asyncio.sleep(0.01)

    # Act
    recording.cancel()
    try:
        with pytest.raises(asyncio.CancelledError):
            await recording
    finally:
        held.set()

    # Assert: counted and logged by its class, as the Java pod counts and logs an interrupted append
    assert APPENDS.labels(airlock="keeper", result="failed", version="v1")._value.get() == failed + 1
    assert [r.getMessage() for r in caplog.records if "not stored" in r.getMessage()] == [
        "conversation exchange not stored for memory-lab/keeper: CancelledError"]


async def test_given_an_exchange_when_it_ran_then_the_persons_token_went_to_the_open_alone(
        conversation_backend, ingest_token_file, caplog, capsys):
    # Arrange
    caplog.set_level(logging.DEBUG)
    client, _ = lab(Model("Three months."), conversation_backend, ingest_token_file)

    # Act
    streamed(await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0008"))

    # Assert: the open carried both tokens, the append the ingest token alone
    assert [path for path, _, _ in conversation_backend.requests] == [OPENED, APPENDED]
    (_, opened, _), (_, appended, append_body) = conversation_backend.requests
    assert (opened["aisolate-user-token"], opened["authorization"]) == (ERIC, f"Bearer {INGEST_TOKEN}")
    assert appended["authorization"] == f"Bearer {INGEST_TOKEN}"
    assert "aisolate-user-token" not in appended
    assert ERIC not in append_body
    # The audit trail carries the question and the conversation by design, on its own stream; the pod's log neither.
    log = caplog.text + capsys.readouterr().out
    assert "conversation_opened airlock=memory-lab/keeper questions=0" in log
    for secret in (ERIC, INGEST_TOKEN, "conversation-0008", "What is my notice period?"):
        assert secret not in log, secret


async def test_given_an_answered_exchange_when_it_ends_then_its_line_comes_first_and_the_append_carries_its_ts_trace_and_question(
        conversation_backend, ingest_token_file):
    # Arrange: what the audit trail held when the append arrived
    client, out = lab(Model("Three months."), conversation_backend, ingest_token_file)
    conversation_backend.at_append = out.getvalue

    # Act
    events = streamed(await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0010"))

    # Assert: done, the line, the append, and only then the end of the stream
    [line] = lines(out)
    assert events[-1][0] == "done"
    assert conversation_backend.seen == [out.getvalue()]
    assert [path for path, _, _ in conversation_backend.requests] == [OPENED, APPENDED]
    appended = json.loads(conversation_backend.requests[-1][2])
    assert (appended["at"], appended["trace_id"], appended["question"]) == (
        line["ts"], line["trace_id"], line["question"])
    assert len(line["trace_id"]) == 32
    assert line["conversation"] == "conversation-0010"


@pytest.mark.parametrize(("reply", "outcome", "recorded"), [
    ("Three months.", "answered", True),
    ("I don't know.", "dont_know", True),
    (ModelUnavailable("ConnectError"), "error", False),
], ids=["answered", "dont-know", "error"])
async def test_given_an_exchange_ending_so_when_it_ends_then_recorded_only_when_the_person_got_an_answer(
        conversation_backend, ingest_token_file, reply, outcome, recorded):
    # Arrange
    client, out = lab(Model(reply), conversation_backend, ingest_token_file)

    # Act
    await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0011")

    # Assert: after an error the person asks again, and the question that failed is no earlier question
    assert lines(out)[0]["outcome"] == outcome
    assert [path for path, _, _ in conversation_backend.requests] == [OPENED] + ([APPENDED] if recorded else [])


class BrokenConversation:
    """A conversation that breaks its contract: its view is None, or reading it raises."""

    requested = "conversation-0012"

    def __init__(self, raises: bool):
        self._raises = raises

    @property
    def view(self) -> Conversation:
        if self._raises:
            raise RuntimeError("a bug in the conversation's code")
        return None

    async def record(self, at: datetime, trace_id: str | None, question: str, answer: str | None) -> None:
        pass


class Hands:
    """Conversations that hand every exchange the one they were given."""

    def __init__(self, conversation):
        self.conversation = conversation

    async def open_for(self, airlock, subject, user_token, requested):
        return self.conversation


@pytest.mark.parametrize("raises", [True, False], ids=["view-raises", "view-none"])
@pytest.mark.parametrize(("accept", "status"), [("text/event-stream", 200), ("application/json", 500)],
                         ids=["stream", "json"])
async def test_given_a_conversation_whose_view_is_broken_when_asked_then_it_ends_with_an_error_and_still_its_line(
        raises, accept, status, caplog):
    # Arrange
    model = Model()
    client, out = harness(model, conversations=Hands(BrokenConversation(raises)))

    # Act
    response = await client.post(PATH, json=ASK, headers={**GOOD, "Accept": accept})

    # Assert: the person gets an end, the audit trail its line, and no handler or model ran on it
    assert response.status_code == status
    if status == 200:
        assert frames(response.text) == [("error", {"message": prompts.ERROR_COULD_NOT_COMPLETE, "type": "error"})]
    else:
        assert response.json()["detail"] == prompts.ERROR_COULD_NOT_COMPLETE
    [line] = lines(out)
    assert (line["outcome"], line["reason"], line["conversation"]) == ("error", "internal", "conversation-0012")
    assert model.calls == []
    # The pod's log names the bug by its class alone, never by its message, and holds no traceback of it
    failed = [r for r in caplog.records if r.getMessage().startswith("exchange failed for")]
    assert [(r.levelname, r.getMessage(), r.exc_info) for r in failed] == [
        ("ERROR", f"exchange failed for acme/hr: {'RuntimeError' if raises else 'TypeError'}", None)]
    assert "a bug in the conversation's code" not in caplog.text
    assert "OpenConversation.view is None" not in caplog.text


class RaisingRecord:
    """A conversation whose record breaks its contract and raises, its message quoting what it should not."""

    requested = "conversation-0015"
    view = Conversation("conversation-0015", ())

    async def record(self, at: datetime, trace_id: str | None, question: str, answer: str | None) -> None:
        raise RuntimeError(f"could not store {question!r} of {self.requested}")


@pytest.mark.parametrize("accept", ["text/event-stream", "application/json"], ids=["stream", "json"])
async def test_given_a_record_that_raises_when_the_exchange_ends_then_the_answer_stands(caplog, accept):
    # Arrange
    client, out = harness(Model("Three months."), airlock=replace(AIRLOCK, tools=()),
                          conversations=Hands(RaisingRecord()))

    # Act
    response = await client.post(PATH, json=ASK, headers={**GOOD, "Accept": accept})

    # Assert: the person has the answer and the audit trail its line; the log names the class and nothing it said
    assert response.status_code == 200
    if accept == "text/event-stream":
        assert [kind for kind, _ in frames(response.text)] == ["answer_chunk", "done"]
    else:
        assert response.json()["answer"] == "Three months."
    [line] = lines(out)
    assert (line["outcome"], line["conversation"]) == ("answered", "conversation-0015")
    warned = [r.getMessage() for r in caplog.records if "not recorded" in r.getMessage()]
    assert warned == ["conversation exchange not recorded for acme/hr: RuntimeError"]
    assert ASK["message"] not in caplog.text
    assert "could not store" not in caplog.text


async def test_given_a_question_with_a_lone_surrogate_when_answered_then_a_question_mark_where_java_writes_text(
        conversation_backend, ingest_token_file):
    # Arrange
    client, out = lab(Model("Three months."), conversation_backend, ingest_token_file)

    # Act
    body = b'{"message":"Is my \\ud800 notice?","conversation":"conversation-0016"}'
    headers = {"Authorization": f"Bearer {ERIC}", "Content-Type": "application/json"}
    events = streamed(await client.post("/v1/spaces/memory-lab/airlocks/keeper/versions/v1/chat", content=body,
                                        headers=headers))

    # Assert: an ordinary exchange; its line and its append carry ? where the Java pod's encoder writes one
    assert events[-1][0] == "done"
    [line] = lines(out)
    assert (line["outcome"], line["question"]) == ("answered", "Is my ? notice?")
    assert json.loads(conversation_backend.requests[-1][2])["question"] == "Is my ? notice?"


@pytest.mark.parametrize(("surrogates", "status"), [(4000, 200), (4001, 400)], ids=["4000", "4001"])
async def test_given_a_message_of_lone_surrogates_when_asked_then_each_counts_one_unit_of_its_length(
        surrogates, status):
    # Arrange
    client, _ = harness(Model("Hello."), airlock=replace(AIRLOCK, tools=()))

    # Act
    response = await client.post(PATH, content=b'{"message":"' + b"\\ud800" * surrogates + b'"}',
                                 headers={**GOOD, "Content-Type": "application/json", "Accept": "application/json"})

    # Assert
    assert response.status_code == status


async def test_given_a_body_nested_far_past_the_reader_limit_when_asked_then_400_at_once(caplog):
    # Arrange: 100,000 levels, closed
    model = Model()
    client, out = harness(model)
    body = b'{"message":"hi","x":' + b"[" * 100_000 + b"]" * 100_000 + b"}"

    # Act
    started = time.monotonic()
    response = await client.post(PATH, content=body, headers={**GOOD, "Content-Type": "application/json"})

    # Assert: the framework's 400, as Java answers it, without a line, a model call or a RecursionError
    assert time.monotonic() - started < 1.0
    assert response.status_code == 400
    assert (out.getvalue(), model.calls) == ("", [])
    assert "Recursion" not in caplog.text


async def test_given_an_answer_whose_question_is_no_utf8_when_asked_then_handed_over_as_java_decodes_it(
        conversation_backend, ingest_token_file):
    # Arrange: a question's text with a byte UTF-8 has no place for, which Java replaces and does not refuse
    conversation_backend.open_answer = (
        b'{"conversation":"conversation-0017","questions":[{"text":"What is my \xff notice?",'
        b'"at":"2026-12-03T10:15:30.123Z"}],"ticket":"t-1","max_answer_bytes":262144}')
    model = Model("Three months.")
    client, _ = lab(model, conversation_backend, ingest_token_file)

    # Act
    streamed(await ask(client, KEEPER, ERIC, "And for a manager?", "conversation-0017"))

    # Assert
    assert "Conversation conversation-0017, asked before: [What is my � notice?]" in prompt(model, 0)


_HI = '{"message":"hi"}'
# Each read by the Java airlock as its Jackson detects it: 200 and an answered line (measured on 2026-12-03).
ENCODED = {
    "utf8-bom": b"\xef\xbb\xbf" + _HI.encode("utf-8"),
    "utf16be-bom": b"\xfe\xff" + _HI.encode("utf-16-be"), "utf16le-bom": b"\xff\xfe" + _HI.encode("utf-16-le"),
    "utf16be": _HI.encode("utf-16-be"), "utf16le": _HI.encode("utf-16-le"),
    "utf32be-bom": b"\x00\x00\xfe\xff" + _HI.encode("utf-32-be"),
    "utf32le-bom": b"\xff\xfe\x00\x00" + _HI.encode("utf-32-le"),
    "utf32be": _HI.encode("utf-32-be"), "utf32le": _HI.encode("utf-32-le"),
}


@pytest.mark.parametrize("accept", ["text/event-stream", "application/json"], ids=["stream", "json"])
@pytest.mark.parametrize("body", ENCODED.values(), ids=ENCODED.keys())
async def test_given_a_body_in_a_unicode_encoding_java_detects_when_asked_then_answered(body, accept):
    # Arrange
    client, out = harness(Model("Hello."), airlock=replace(AIRLOCK, tools=()))

    # Act
    response = await client.post(PATH, content=body,
                                 headers={**GOOD, "Content-Type": "application/json", "Accept": accept})

    # Assert
    assert response.status_code == 200
    [line] = lines(out)
    assert (line["outcome"], line["question"]) == ("answered", "hi")


# Bytes that are no UTF-8, each refused by the Java airlock wherever it stands, an ignored value's too: 400, no line.
NOT_UTF8 = {"continuation": b"\x80", "overlong-two": b"\xc0\xaf", "overlong-three": b"\xe0\x80\xaf",
            "encoded-surrogate": b"\xed\xa0\x80", "never-a-start": b"\xff", "cut-short": b"\xe2\x82"}
PLACES = {"message": (b'{"message":"a', b'b"}'), "conversation": (b'{"message":"hi","conversation":"abcd', b'efgh"}'),
          "name": (b'{"message":"hi","a', b'b":1}'), "ignored-value": (b'{"message":"hi","x":"a', b'b"}')}


@pytest.mark.parametrize("accept", ["text/event-stream", "application/json"], ids=["stream", "json"])
@pytest.mark.parametrize("place", PLACES.values(), ids=PLACES.keys())
@pytest.mark.parametrize("bad", NOT_UTF8.values(), ids=NOT_UTF8.keys())
async def test_given_bytes_that_are_no_utf8_anywhere_in_the_body_when_asked_then_400_and_no_line(bad, place, accept):
    # Arrange
    model = Model()
    client, out = harness(model, airlock=replace(AIRLOCK, tools=()))

    # Act
    response = await client.post(PATH, content=place[0] + bad + place[1],
                                 headers={**GOOD, "Content-Type": "application/json", "Accept": accept})

    # Assert
    assert response.status_code == 400
    assert (out.getvalue(), model.calls) == ("", [])


# ── the answer an exchange is recorded with (the twins of ConversationChatIntegrationTest's) ──

@pytest.mark.parametrize("said", ["Drei Monate – für Führungskräfte sechs 📅.",
                                  "Drei Monate \ud800 für Führungskräfte."], ids=["beyond-ascii", "a-lone-surrogate"])
async def test_given_a_json_caller_when_answered_then_the_stored_answer_is_its_body_byte_for_byte(
        said, conversation_backend, ingest_token_file):
    # Arrange: a lone surrogate, which UTF-8 cannot hold, is an escape in the body, as Jackson writes it to bytes
    client, _ = lab(Model(said), conversation_backend, ingest_token_file)

    # Act
    response = await ask(client, KEEPER, ERIC, "And for managers?", "conversation-0051", "application/json")

    # Assert: the backend holds the very bytes the caller was sent
    assert response.status_code == 200, response.text
    [stored] = conversation_backend.stored
    assert stored["question"] == "And for managers?"
    assert stored["answer"].encode("utf-8") == response.content
    # The append's own body holds the answer's characters as themselves, never as escapes: the backend's bound on it
    # assumes a JSON string at most doubles the document. The question is ASCII, so only the answer can hold them
    assert "für Führungskräfte" in conversation_backend.requests[-1][2]


async def test_given_a_streaming_caller_when_answered_then_the_stored_answer_is_the_document_a_json_caller_gets(
        conversation_backend, ingest_token_file):
    # Arrange: the same answer, however asked
    said = "Drei Monate – für Führungskräfte sechs."
    client, _ = lab(Model(said, said), conversation_backend, ingest_token_file)

    # Act: the same question, streamed, then as JSON
    streamed(await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0052"))
    collected = await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0053", "application/json")

    # Assert: each document names its own exchange's trace, and is otherwise the other's, byte for byte
    assert collected.status_code == 200, collected.text
    first, second = conversation_backend.stored
    assert re.fullmatch("[0-9a-f]{32}", first["trace_id"]) and first["trace_id"] != second["trace_id"]
    assert json.loads(first["answer"])["trace_id"] == first["trace_id"]
    assert second["answer"].encode("utf-8") == collected.content
    assert first["answer"].replace(first["trace_id"], second["trace_id"]) == second["answer"]


async def test_given_an_answer_that_cannot_be_written_when_recorded_then_its_question_is_kept_without_it(
        conversation_backend, ingest_token_file, caplog, monkeypatch):
    # Arrange: a document that no writer takes, as a bug in what makes it would give
    client, _ = lab(Model("Three months."), conversation_backend, ingest_token_file)
    monkeypatch.setattr("aisolate_airlock.exchange.chat_answer",
                        lambda events, revision, trace_id: {"answer": object()})

    # Act
    events = streamed(await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-0054"))

    # Assert: the person has the answer, the conversation its question; the log names the class alone
    assert events[-1][0] == "done"
    [stored] = conversation_backend.stored
    assert (stored["question"], stored["answer"]) == ("What is my notice period?", None)
    assert [r.getMessage() for r in caplog.records if "answer not kept" in r.getMessage()] == [
        "conversation answer not kept for memory-lab/keeper: TypeError"]


# ── a person's history, beside the chat endpoint (the twins of ConversationHistoryIntegrationTest) ──

CONVERSATION = "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/conversations/{id}"
"""H4's route of one conversation, as a span or a log line may name it."""


async def history(client, token, method, path=""):
    """A history request: ``path`` after ``…/conversations``, empty for the airlock's."""
    return await client.request(method, f"/v1/spaces/memory-lab/airlocks/keeper/versions/v1/conversations{path}",
                                headers={"Authorization": f"Bearer {token}"})


def ids(listed) -> list[str]:
    assert listed.status_code == 200, listed.text
    return [conversation["id"] for conversation in listed.json()["conversations"]]


class CountingRecall(ConversationRecall):
    """The airlock's one conversation memory, counting each recall."""

    def __init__(self):
        self.ran = 0

    def recall(self, exchange, aisolate):
        self.ran += 1
        super().recall(exchange, aisolate)


async def test_given_two_people_when_each_lists_then_each_sees_their_own(conversation_backend, ingest_token_file):
    # Arrange: each asked once, in a conversation of their own
    client, _ = lab(Model("Three months.", "Twenty days."), conversation_backend, ingest_token_file)
    await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-of-eric", "application/json")
    await ask(client, KEEPER, LEO, "How many days of leave?", "conversation-of-leo", "application/json")

    # Act
    erics = await history(client, ERIC, "GET")
    leos = await history(client, LEO, "GET")

    # Assert: the person is the token's sub, and the backend was handed that very token
    assert ids(erics) == ["conversation-of-eric"]
    assert ids(leos) == ["conversation-of-leo"]
    assert [headers["aisolate-user-token"] for method, _, headers in conversation_backend.history_requests
            if method == "GET"] == [ERIC, LEO]


async def test_given_a_person_the_airlock_no_longer_admits_when_they_list_read_or_delete_then_403_and_the_backend_is_not_called(
        conversation_backend, ingest_token_file):
    # Arrange: leo asked while his token held the airlock's role; his new one holds none of its
    client, _ = lab(Model("Twenty days."), conversation_backend, ingest_token_file)
    await ask(client, KEEPER, LEO, "How many days of leave?", "conversation-of-leo", "application/json")
    leo_without_the_role = person("u-leo", "leo@acme.example", ["intern"])
    before = len(conversation_backend.requests)

    # Act
    statuses = [(await history(client, leo_without_the_role, method, path)).status_code
                for method, path in (("GET", ""), ("GET", "/conversation-of-leo"), ("DELETE", "/conversation-of-leo"),
                                     ("DELETE", ""))]

    # Assert: refused at admission, so his token went nowhere, and his conversation is still there
    assert statuses == [403, 403, 403, 403]
    assert len(conversation_backend.requests) == before
    assert ids(await history(client, LEO, "GET")) == ["conversation-of-leo"]


async def test_given_a_history_request_when_served_then_no_handler_ran_and_no_line_was_written(
        conversation_backend, ingest_token_file):
    # Arrange: one exchange, which ran the memory and wrote its line
    recall = CountingRecall()
    model = Model("Three months.")
    client, out = harness(model, airlock=KEEPER, verifier=People(),
                          handlers=[Handler("ConversationRecall", Stage.CONVERSATION_MEMORY, 0, None, recall)],
                          conversations=Conversations(conversation_backend.url, ingest_token_file))
    await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-of-eric", "application/json")
    recall.ran = 0
    written = len(lines(out))

    # Act: each of the four
    statuses = [(await history(client, ERIC, method, path)).status_code
                for method, path in (("GET", ""), ("GET", "/conversation-of-eric"),
                                     ("DELETE", "/conversation-of-eric"), ("DELETE", ""))]

    # Assert
    assert statuses == [200, 200, 204, 204]
    assert recall.ran == 0
    assert len(lines(out)) == written
    assert len(model.calls) == 1


async def test_given_a_history_request_when_traced_then_no_span_carries_the_id(conversation_backend,
                                                                               ingest_token_file):
    # Arrange
    client, _ = lab(Model("Three months."), conversation_backend, ingest_token_file)
    await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-of-eric", "application/json")
    SPANS.clear()

    # Act
    read = await history(client, ERIC, "GET", "/conversation-of-eric")
    deleted = await history(client, ERIC, "DELETE", "/conversation-of-eric")

    # Assert: the server span names the route, never the path, and nothing else holds the id
    assert (read.status_code, deleted.status_code) == (200, 204)
    traced = SPANS.get_finished_spans()
    assert [span.name for span in traced if span.name.startswith("http ")] == [
        f"http get {CONVERSATION}", f"http delete {CONVERSATION}"]
    assert [span.attributes["http.route"] for span in traced if span.name.startswith("http ")] == [CONVERSATION] * 2
    for span in traced:
        text = json.dumps({"name": span.name, "attributes": dict(span.attributes or {}),
                           "events": [e.name for e in span.events], "status": span.status.description})
        assert "conversation-of-eric" not in text and "/v1/spaces/memory-lab" not in text, text


async def test_given_a_refused_history_request_when_logged_then_the_line_names_no_id(
        conversation_backend, ingest_token_file, caplog, capsys):
    # Arrange: eric reads his own; leo without the airlock's role; then eric with the backend down
    caplog.set_level(logging.DEBUG)
    client, _ = lab(Model("Three months."), conversation_backend, ingest_token_file)
    await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-of-eric", "application/json")
    leo_without_the_role = person("u-leo", "leo@acme.example", ["intern"])

    # Act
    served = await history(client, ERIC, "GET", "/conversation-of-eric")
    forbidden = await history(client, leo_without_the_role, "GET", "/conversation-of-leo")
    conversation_backend.stop()
    unavailable = await history(client, ERIC, "GET", "/conversation-of-eric")

    # Assert: each line names the airlock and the route, never the path, the id or the token
    assert (served.status_code, forbidden.status_code, unavailable.status_code) == (200, 403, 503)
    log = pod_log(caplog) + capsys.readouterr().out
    assert f"403 GET {CONVERSATION}: memory-lab/keeper does not admit roles" in log
    assert "conversation history not served for memory-lab/keeper: ConnectError" in log
    for secret in ("conversation-of-leo", "conversation-of-eric", leo_without_the_role, ERIC, INGEST_TOKEN,
                   "/v1/spaces/memory-lab"):
        assert secret not in log, secret


async def test_given_ssl_cert_file_names_no_bundle_when_a_person_asks_and_lists_then_both_reach_the_backend(
        conversation_backend, ingest_token_file, tmp_path, monkeypatch):
    # Arrange: a pod whose environment names a CA bundle that is not there, which an SSL context reading the
    # environment fails to load
    monkeypatch.setenv("SSL_CERT_FILE", str(tmp_path / "no-such-bundle.pem"))
    client, _ = lab(Model("Three months."), conversation_backend, ingest_token_file)
    await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-of-eric", "application/json")

    # Act
    listed = await history(client, ERIC, "GET")

    # Assert: the open, the append and the history request each trust the system's CAs alone, as the Java pod does
    # (docs/configuration.md)
    assert ids(listed) == ["conversation-of-eric"]


async def test_given_no_audit_key_and_a_full_buffer_when_a_person_reads_their_history_then_served_and_no_key_asked(
        backend, conversation_backend, ingest_token_file, tmp_path):
    # Arrange: a pod failing closed whose audit trail can keep nothing now, after eric's exchange
    client, _ = lab(Model("Three months."), conversation_backend, ingest_token_file)
    await ask(client, KEEPER, ERIC, "What is my notice period?", "conversation-of-eric", "application/json")
    backend.answer_keys(503, "")
    sink, keys = _sealing(backend, tmp_path, max_bytes=0)
    sealed, out = harness(Model(), airlock=KEEPER, verifier=People(), handlers=[RECALL], sink=sink, keys=keys,
                          conversations=Conversations(conversation_backend.url, ingest_token_file))

    # Act
    listed = await history(sealed, ERIC, "GET")

    # Assert: reading one's history is no exchange, so the trail neither waits for room nor asks a key (decision 2)
    assert ids(listed) == ["conversation-of-eric"]
    assert backend.key_requests == []
    assert out.getvalue() == ""


async def test_given_another_origin_when_it_preflights_a_delete_then_allowed():
    # Arrange: the sample chat deletes a conversation from its own origin
    client, _ = harness(Model())

    # Act
    response = await client.options(
        "/v1/spaces/acme/airlocks/hr/versions/v1/conversations/9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10",
        headers={"Origin": "http://localhost:3000", "Access-Control-Request-Method": "DELETE",
                 "Access-Control-Request-Headers": "authorization"})

    # Assert: without DELETE among the allowed methods the browser never sends the delete
    assert response.status_code in (200, 204)
    assert response.headers["access-control-allow-origin"] == "http://localhost:3000"
    assert "DELETE" in [method.strip() for method in response.headers["access-control-allow-methods"].split(",")]


# ── borrowing: the tools other airlocks lend the version (the twins of AgentLoopServiceTest's) ──

# Its own estimate_cost, and three tools two airlocks lend it
BORROWING = workforce_cost("estimate_cost", "hr-contracts/read_headcount", "hr-contracts/read_salaries",
                           "budget/read_budget")
TEAM_SCHEMA = '{"type":"object","properties":{"team":{"type":"string"}}}'
NO_ARGUMENTS = '{"type":"object","properties":{}}'
ESTIMATE_COST = (ToolSpec("estimate_cost", "What a workforce costs a year", NO_ARGUMENTS),)
# The lending version of hr-contracts, as borrowed.json names it, an airlock's
HR_CONTRACTS_V2 = {"space": "hr-acme", "airlock": "hr-contracts", "version": "v2", "kind": "airlock"}
# One team's headcount, as hr-contracts' MCP server writes the result of read_headcount
HEADCOUNT_ROWS = [{"team": "Payroll", "headcount": 12}]
HEADCOUNT = jsonw.dumps({"entity": "hr.headcount", "row_count": 1, "columns": ["team", "headcount"],
                         "rows": HEADCOUNT_ROWS, "rule_version": "2", "rules": ["lent-headcount"],
                         "sql_hash": "9d4e1f0a2b3c", "data_source": "acme_hr",
                         "labels": {"row_key": None, "subject": "team", "period": None, "units": {},
                                    "unit_columns": {}, "decimals": {}, "masked": [], "function": None, "facts": []},
                         "obligations_hash": ""})
QUERY_SCHEMA = '{"type":"object","properties":{"query":{"type":"string"}}}'
# archive of records, a connector by its kind in the borrowing cases' borrowed.json, and its answer to search_minutes in
# the case where its tool server's two text blocks became two passages
CONNECTOR_CASES = read_case("lending", "borrowing.json")
ARCHIVE = borrowed.parse(CONNECTOR_CASES["borrowed"]).lending("archive")
MINUTES_CASE = next(case for case in CONNECTOR_CASES["cases"] if case["id"] == "a-connectors-passages")
[MINUTES] = MINUTES_CASE["lenders"]["archive"]["calls"]["search_minutes"]["result"]["content"]


def citing(text: str, evidence: str, row: str, column: str) -> str:
    """An answer in the format whose one figure, f1, is that cell."""
    return json.dumps({"text": text, "figures": [{"id": "f1", "cell": {"evidence": evidence, "row": row,
                                                                       "column": column}}],
                       "quotes": [], "dont_know": False})


def lend_every_tool(*own_results) -> tuple[Tools, FakeLenders]:
    """Every tool of BORROWING lent and listed: estimate_cost on its own MCP server, answering ``own_results`` in order,
    the three borrowed ones by the two airlocks borrowed.json names."""
    lenders = (FakeLenders().lending(FakeLenders.HR_CONTRACTS, FakeLenders.BUDGET)
               .tool("hr-contracts", "read_headcount", TEAM_SCHEMA, lambda args: HEADCOUNT)
               .tool("hr-contracts", "read_salaries", NO_ARGUMENTS, lambda args: jsonw.dumps(SALARY))
               .tool("budget", "read_budget", NO_ARGUMENTS, lambda args: jsonw.dumps(SALARY)))
    return Tools(*own_results, listed=ESTIMATE_COST), lenders


def unavailable(tool: str, error: str) -> dict:
    """The tool_error of a borrowed tool not offered, as the exchange emits it: no call, nothing for the line alone."""
    return {"call_id": None, "tool": tool, "error": error, "type": "tool_error"}


def offered(model, n: int = 0) -> list[str]:
    """The names the model was offered on its nth call; none for a call sent without tools."""
    return [tool["name"] for tool in model.calls[n]["tools"] or []]


async def borrowing_exchange(model, tools, lenders, airlock=BORROWING, message="Headcount?", max_duration=480.0,
                             events=None) -> tuple[list[dict], dict]:
    """One exchange run as the pod runs it, the person's token ``good``: every event as the exchange emits it, with
    what only the line reads, into ``events`` when given; and its line."""
    events = [] if events is None else events
    agent, _, out = headless_agent(model, tools, lenders, max_duration)
    manager = Manager(SdkPrincipal("u-1", "elena@acme.example", frozenset({"employee"})),
                      AirlockRef(airlock.space, airlock.id, airlock.version, airlock.revision))
    await agent.answer_user_message(airlock, message, manager, "acme-chat", events.append, "good",
                                    conversation=conversations.none(None))
    [line] = lines(out)
    return events, line


class Recorder:
    """A verifier that keeps the evidence it was handed."""

    def __init__(self):
        self.seen = []

    def verify(self, answer, evidence, aisolate):
        self.seen.extend(evidence)
        return Verdict(Status.PASS, "seen")


async def test_given_a_borrowed_tool_offered_when_the_model_calls_it_then_it_is_called_by_its_lending_name_and_grounded():
    # Arrange: the version borrows read_headcount; hr-contracts' list holds read_payroll too, which neither the version
    # lists nor borrowed.json names. Asked at the chat endpoint, so the stream is what a browser reads
    recorder = Recorder()
    airlock = workforce_cost("estimate_cost", "hr-contracts/read_headcount", verifiers=("Recorder",))
    tools = Tools(listed=ESTIMATE_COST)
    lenders = (FakeLenders().lending(FakeLenders.HR_CONTRACTS)
               .tool("hr-contracts", "read_headcount", TEAM_SCHEMA, lambda args: HEADCOUNT)
               .tool("hr-contracts", "read_payroll", NO_ARGUMENTS, lambda args: jsonw.dumps(SALARY)))
    model = Model(Reply("", [tool_call("hr-contracts__read_headcount", '{"team":"Payroll"}')]), json.dumps({
        "text": "Payroll has {f1} people.\n\n{t1}",
        "figures": [{"id": "f1", "cell": {"evidence": "ev-1", "row": "r1", "column": "headcount"}},
                    {"id": "t1", "table": {"evidence": "ev-1", "rows": ["r1"], "columns": ["team", "headcount"]}}],
        "quotes": [], "dont_know": False}))
    client, out = harness(model, tools, handlers=[Handler("Recorder", Stage.ANSWER_VERIFIER, 1, None, recorder)],
                          airlock=airlock, lenders=lenders)

    # Act
    response = await client.post(WORKFORCE_COST_PATH, json={"message": "How many people work in payroll?"},
                                 headers=GOOD)

    # Assert: offered under the model's name, as hr-contracts' list describes it, after the own tool; read_payroll
    # under no name
    first = model.calls[0]["tools"]
    assert offered(model) == ["estimate_cost", "hr-contracts__read_headcount"]
    assert (first[1]["description"], first[1]["input_schema"]) == ("read_headcount as hr-contracts lends it",
                                                                   TEAM_SCHEMA)
    # one list, given 3 s of the 8 min left; one call by the tool's name at the lending version, with the model's
    # arguments, the person's token and this version's label, given 20 s
    assert lenders.lists == [FakeLenders.ListRequest((FakeLenders.HR_CONTRACTS,), "good", "v1", 3.0)]
    assert lenders.calls == [FakeLenders.Call("hr-contracts", "read_headcount", {"team": "Payroll"}, "good", "v1",
                                              20.0)]
    assert tools.calls == []
    # the stream names it as the documents do; its lender rides with the call for the line alone
    events = frames(response.text)
    assert events[0] == ("tool_call", {"id": "call-1", "tool": "hr-contracts/read_headcount",
                                       "args": {"team": "Payroll"}, "type": "tool_call"})
    kind, evidence = events[1]
    assert (kind, evidence["call_id"], evidence["tool"], evidence["row_count"]) == (
        "evidence", "call-1", "hr-contracts/read_headcount", 1)
    assert "hr-acme" not in response.text
    # grounded in the borrowed rows, the table captioned with the documents' name and the arguments the list's
    # schema declares
    kind, done = events[-1]
    assert kind == "done"
    assert done["answer"].startswith("Payroll has 12 people.")
    assert (done["figures"][0]["status"], done["figures"][0]["source"]["evidence"]) == ("sourced", "ev-1")
    assert done["tables"][0]["call"] == {"tool": "hr-contracts/read_headcount", "args": {"team": "Payroll"}}
    # the verifier knows whose rows they are
    assert recorder.seen == [Evidence("ev-1", "hr-contracts/read_headcount", HEADCOUNT, "hr-contracts")]
    # the line's entry names its lender, right after its name, and the rows by their hash
    [line] = lines(out)
    jsonschema.validate(line, SCHEMA)
    assert line["outcome"] == "answered"
    [entry] = line["tools"]
    assert (entry["name"], entry["lender"]) == ("hr-contracts/read_headcount", HR_CONTRACTS_V2)
    assert list(entry)[:2] == ["name", "lender"]
    assert entry["rows_hash"] == audit.rows_hash(HEADCOUNT_ROWS)
    assert "unavailable" not in line


async def test_given_the_lender_lists_nothing_when_asked_then_the_model_is_not_offered_its_tools_and_nothing_is_said():
    # Arrange: hr-contracts does not admit the person, or lends nothing: its list is empty. The model asks for one of
    # its tools all the same
    tools, lenders = lend_every_tool()
    lenders.listing("hr-contracts", Listed(()))
    model = Model(Reply("", [tool_call("hr-contracts__read_headcount", '{"team":"Payroll"}')]), "I cannot tell.")

    # Act
    events, line = await borrowing_exchange(model, tools, lenders)

    # Assert: its tools are offered under no name, and nothing says why: no tool error, nothing on the line; the name
    # the model asked for anyway runs nothing
    assert offered(model) == ["estimate_cost", "budget__read_budget"]
    assert "hr-contracts" not in json.dumps(model.calls[0]["tools"])
    assert [e for e in events if e["type"] == "tool_error"] == []
    assert lenders.calls == []
    assert "Tool not available: hr-contracts__read_headcount" in prompt(model, 1)
    assert "unavailable" not in line
    assert line["tools"] == []


async def test_given_unavailable_tools_when_asked_then_each_is_a_tool_error_before_the_model_and_on_the_line():
    # Arrange: budget is silent, staffing has no entry in borrowed.json, hr-contracts' list lacks read_salaries;
    # read_headcount is lent and listed
    airlock = workforce_cost("estimate_cost", "budget/read_budget", "staffing/read_vacancies",
                             "hr-contracts/read_headcount", "hr-contracts/read_salaries")
    lenders = (FakeLenders().lending(FakeLenders.HR_CONTRACTS, FakeLenders.BUDGET)
               .tool("hr-contracts", "read_headcount", TEAM_SCHEMA, lambda args: HEADCOUNT)
               .listing("budget", Unreachable()))
    events, before_the_model = [], []
    model = Model(Reply("", [tool_call("hr-contracts__read_headcount", '{"team":"Payroll"}')]),
                  citing("Payroll has {f1} people.", "ev-1", "r1", "headcount"),
                  on_call=lambda: before_the_model or before_the_model.append(list(events)))

    # Act
    _, line = await borrowing_exchange(model, Tools(listed=ESTIMATE_COST), lenders, airlock=airlock, events=events)

    # Assert: one tool error each, no call id, in spec.tools order, all before the model is asked; staffing, which
    # borrowed.json does not name, was never listed
    reported = [unavailable("budget/read_budget", mcp_client.LENDER_UNREACHABLE),
                unavailable("staffing/read_vacancies", mcp_client.NOT_LENT),
                unavailable("hr-contracts/read_salaries", mcp_client.NOT_LENT)]
    assert before_the_model == [reported]
    assert [e for e in events if e["type"] == "tool_error"] == reported
    [listed] = lenders.lists
    assert set(listed.lendings) == {FakeLenders.HR_CONTRACTS, FakeLenders.BUDGET}
    assert offered(model) == ["estimate_cost", "hr-contracts__read_headcount"]
    # on the line in unavailable, none in tools, which holds the one call; the answer stands
    assert line["unavailable"] == [{"name": "budget/read_budget", "error": "lender_unreachable"},
                                   {"name": "staffing/read_vacancies", "error": "not_lent"},
                                   {"name": "hr-contracts/read_salaries", "error": "not_lent"}]
    assert [tool["name"] for tool in line["tools"]] == ["hr-contracts/read_headcount"]
    assert line["outcome"] == "answered"
    jsonschema.validate(line, SCHEMA)


@pytest.mark.parametrize(("listing", "word"), [
    (NotLent(), mcp_client.NOT_LENT),
    (Unreachable(), mcp_client.LENDER_UNREACHABLE),
    (ListFailed(), mcp_client.FAILED),
    # No lending entry's answer comes to no listing: a client that gives none breaks Lenders' contract
    (None, mcp_client.FAILED),
], ids=["404", "silent", "anything else", "no listing given"])
async def test_given_a_list_that_ends_without_tools_when_asked_then_each_of_its_tools_is_reported_by_its_word(listing,
                                                                                                           word):
    # Arrange
    tools, lenders = lend_every_tool()
    lenders.listing("hr-contracts", listing)
    model = Model("Hello!", "Hello!")

    # Act
    events, _ = await borrowing_exchange(model, tools, lenders, message="hi")

    # Assert: both of its tools, by the list's word; budget's offered
    assert [e for e in events if e["type"] == "tool_error"] == [unavailable("hr-contracts/read_headcount", word),
                                                                unavailable("hr-contracts/read_salaries", word)]
    assert offered(model) == ["estimate_cost", "budget__read_budget"]


async def test_given_a_greeting_while_every_borrowed_tool_is_unavailable_when_answered_then_the_greeting_stands():
    # Arrange: no borrowed.json at all; the model greets, and greets again when nudged
    lenders = FakeLenders()
    model = Model("Hello!", "Hello!")

    # Act
    events, line = await borrowing_exchange(model, Tools(listed=ESTIMATE_COST), lenders, message="hi")

    # Assert: the greeting as written, never "I don't know": an unavailable tool is no failed call. Nor an attempt:
    # the nudge still came, as for any greeting with a tool offered
    assert [e["content"] for e in events if e["type"] == "answer_chunk"] == ["Hello!"]
    assert len(model.calls) == 2
    assert [e for e in events if e["type"] == "tool_error"] == [
        unavailable("hr-contracts/read_headcount", mcp_client.NOT_LENT),
        unavailable("hr-contracts/read_salaries", mcp_client.NOT_LENT),
        unavailable("budget/read_budget", mcp_client.NOT_LENT)]
    # nothing to list, so nobody was asked
    assert lenders.lists == []
    assert (line["outcome"], line["answer"], len(line["unavailable"]), line["tools"]) == ("answered", "Hello!", 3, [])


@pytest.mark.parametrize("description", ["", " \t "], ids=["empty", "blank"])
async def test_given_a_listed_tool_without_a_description_when_offered_then_it_is_described_by_its_documents_name(
        description):
    # Arrange: hr-contracts' list gives read_headcount no description, which no tool offered may lack
    tools, lenders = lend_every_tool()
    lenders.listing("hr-contracts", Listed((ToolSpec("read_headcount", description, TEAM_SCHEMA),)))
    model = Model("Hello!", "Hello!")

    # Act
    events, _ = await borrowing_exchange(model, tools, lenders, message="hi")

    # Assert: offered all the same, and the exchange answered
    [described] = [t["description"] for t in model.calls[0]["tools"] if t["name"] == "hr-contracts__read_headcount"]
    assert described == "hr-contracts/read_headcount"
    assert [e["content"] for e in events if e["type"] == "answer_chunk"] == ["Hello!"]


async def test_given_three_calls_one_borrowed_when_the_model_asks_a_fourth_then_it_is_not_run():
    # Arrange: read_salaries is not on hr-contracts' list, so it is unavailable and no call; the model makes three
    # calls, one of them borrowed, then asks for a fourth, borrowed too
    tools, lenders = lend_every_tool(SALARY, SALARY)
    lenders.listing("hr-contracts", Listed((ToolSpec("read_headcount", "Headcount by team", TEAM_SCHEMA),)))
    model = Model(Reply("", [tool_call("estimate_cost", "{}")]),
                  Reply("", [tool_call("hr-contracts__read_headcount", '{"team":"Payroll"}')]),
                  Reply("", [tool_call("estimate_cost", '{"limit":5}')]),
                  Reply("", [tool_call("budget__read_budget", "{}")]),
                  citing("Payroll has {f1} people.", "ev-2", "r2", "headcount"))

    # Act
    _, line = await borrowing_exchange(model, tools, lenders, message="What does payroll cost?")

    # Assert: three calls ran, the borrowed one among them; the fourth never reached budget, and the model answered
    # from the evidence with no tool to call
    assert len(tools.calls) == 2
    assert [call.tool for call in lenders.calls] == ["read_headcount"]
    assert model.calls[-1]["tools"] is None
    assert model.calls[-1]["messages"][-1]["content"].startswith(prompts.ANSWER_NOW)
    assert (len(line["tools"]), len(line["unavailable"])) == (3, 1)


async def test_given_the_same_borrowed_call_twice_when_run_then_the_lender_is_called_once():
    # Arrange: the same call twice, its keys in another order the second time
    tools, lenders = lend_every_tool()
    model = Model(Reply("", [tool_call("hr-contracts__read_headcount", '{"team":"Payroll","limit":5}')]),
                  Reply("", [tool_call("hr-contracts__read_headcount", '{"limit":5,"team":"Payroll"}')]),
                  citing("Payroll has {f1} people.", "ev-1", "r1", "headcount"))

    # Act
    _, line = await borrowing_exchange(model, tools, lenders)

    # Assert: the repeat is told by the name the model called, and costs the lender nothing
    assert len(lenders.calls) == 1
    assert prompts.REPEATED_CALL % "hr-contracts__read_headcount" in prompt(model, 2)
    assert len(line["tools"]) == 1


async def test_given_every_call_unreachable_when_answered_then_the_data_could_not_be_reached():
    # Arrange: hr-contracts listed in time, then did not answer the call
    def silent(args):
        raise ToolCallFailedException.borrowed(mcp_client.LENDER_UNREACHABLE_SENTENCE, mcp_client.LENDER_UNREACHABLE)

    tools, lenders = lend_every_tool()
    lenders.tool("hr-contracts", "read_headcount", TEAM_SCHEMA, silent)
    model = Model(Reply("", [tool_call("hr-contracts__read_headcount", '{"team":"Payroll"}')]),
                  "Payroll has 40 people.")

    # Act
    events, line = await borrowing_exchange(model, tools, lenders)

    # Assert: the model heard the sentence, the person that the data could not be reached; the failed call keeps its
    # lender, and names no data source
    assert "Error: " + mcp_client.LENDER_UNREACHABLE_SENTENCE in prompt(model, 1)
    assert [e for e in events if e["type"] == "tool_error"] == [
        {"call_id": "call-1", "tool": "hr-contracts/read_headcount", "error": mcp_client.LENDER_UNREACHABLE,
         "type": "tool_error", "_data_source": None, "_lender": HR_CONTRACTS_V2}]
    assert [e["content"] for e in events if e["type"] == "answer_chunk"] == [prompts.COULD_NOT_REACH_DATA]
    [entry] = line["tools"]
    assert (entry["error"], entry["lender"]["airlock"], entry["data_source"]) == (
        "lender_unreachable", "hr-contracts", None)


async def test_given_little_time_left_when_listing_then_the_budget_is_the_time_left():
    # Arrange: an exchange of 500 ms, less than the 3 s a list may take
    tools, lenders = lend_every_tool()

    # Act
    await borrowing_exchange(Model("Hello!", "Hello!"), tools, lenders, message="hi", max_duration=0.5)

    # Assert: the exchange's own limit holds
    [listed] = lenders.lists
    assert 0 < listed.budget <= 0.5


@pytest.mark.parametrize("lent", [False, True], ids=["no borrowed.json: every tool not_lent with no list to make",
                                                     "a borrowed.json whose tools need their lists"])
async def test_given_no_time_left_when_the_borrowing_starts_when_asked_then_it_ends_on_its_deadline_having_told_nothing(
        lent):
    # Arrange: an exchange whose budget is spent by the time its borrowed tools would be offered
    tools, lenders = lend_every_tool() if lent else (Tools(listed=ESTIMATE_COST), FakeLenders())
    model = Model("Hello!", "Hello!")

    # Act
    events, line = await borrowing_exchange(model, tools, lenders, message="hi", max_duration=0)

    # Assert: alike whether a list would have been needed or not: borrowed.json not read, nothing told unavailable, no
    # lending airlock asked, no model asked
    assert (lenders.reads, lenders.lists) == (0, [])
    assert events == [COULD_NOT_COMPLETE]
    assert model.calls == []
    assert (line["outcome"], line["reason"]) == ("error", "deadline")
    assert "unavailable" not in line


async def test_given_two_exchanges_when_the_file_changes_between_then_the_second_reads_it_and_lists_again():
    # Arrange: budget's lending is withdrawn between the two
    tools, lenders = lend_every_tool()
    model = Model("Hello!", "Hello!", "Hello!", "Hello!")

    # Act
    first, _ = await borrowing_exchange(model, tools, lenders, message="hi")
    lenders.lending(FakeLenders.HR_CONTRACTS)
    second, _ = await borrowing_exchange(model, tools, lenders, message="hi")

    # Assert: read and listed anew; nothing of the first exchange's kept
    assert lenders.reads == 2
    assert [listed.lendings for listed in lenders.lists] == [(FakeLenders.HR_CONTRACTS, FakeLenders.BUDGET),
                                                             (FakeLenders.HR_CONTRACTS,)]
    assert [e for e in first if e["type"] == "tool_error"] == []
    assert [e for e in second if e["type"] == "tool_error"] == [unavailable("budget/read_budget",
                                                                            mcp_client.NOT_LENT)]
    assert offered(model, 2) == ["estimate_cost", "hr-contracts__read_headcount", "hr-contracts__read_salaries"]


async def test_given_the_deadline_passes_before_a_borrowed_call_when_the_model_makes_it_then_no_lender_is_asked_nor_blamed():
    # Arrange: the lists end in time; the model then takes longer than the exchange has left
    airlock = workforce_cost("estimate_cost", "hr-contracts/read_headcount")
    lenders = (FakeLenders().lending(FakeLenders.HR_CONTRACTS)
               .tool("hr-contracts", "read_headcount", TEAM_SCHEMA, lambda args: HEADCOUNT))
    model = Model(Reply("", [tool_call("hr-contracts__read_headcount", '{"team":"Payroll"}')]),
                  citing("Payroll has {f1} people.", "ev-1", "r1", "headcount"), on_call=lambda: time.sleep(0.5))

    # Act
    events, line = await borrowing_exchange(model, Tools(listed=ESTIMATE_COST), lenders, airlock=airlock,
                                            max_duration=0.3)

    # Assert: the exchange ends on its deadline; hr-contracts was listed, never called, and the line holds no call of
    # it, so nothing counts against it
    assert (len(lenders.lists), lenders.calls) == (1, [])
    assert [e for e in events if e["type"] == "tool_call"] == []
    assert events[-1] == COULD_NOT_COMPLETE
    assert (line["outcome"], line["reason"], line["tools"]) == ("error", "deadline", [])


@pytest.mark.parametrize(("called_as", "tool", "lender"), [
    ("estimate_cost", "estimate_cost", None),
    ("hr-contracts__read_headcount", "hr-contracts/read_headcount", HR_CONTRACTS_V2),
], ids=["own", "borrowed"])
async def test_given_a_call_whose_result_text_is_null_when_run_then_it_is_an_unreadable_result(called_as, tool, lender):
    # Arrange: both tools answer the text null, which reads as no evidence at all
    airlock = workforce_cost("estimate_cost", "hr-contracts/read_headcount")
    lenders = (FakeLenders().lending(FakeLenders.HR_CONTRACTS)
               .tool("hr-contracts", "read_headcount", TEAM_SCHEMA, lambda args: "null"))
    model = Model(Reply("", [tool_call(called_as, "{}")]), "Payroll has 40 people.")

    # Act
    events, line = await borrowing_exchange(model, Tools("null", listed=ESTIMATE_COST), lenders, airlock=airlock)

    # Assert: a failed call, as for text that is no JSON; the exchange goes on and answers
    assert [e for e in events if e["type"] == "tool_error"] == [
        {"call_id": "call-1", "tool": tool, "error": "failed", "type": "tool_error", "_data_source": None,
         **({} if lender is None else {"_lender": lender})}]
    assert "Error: the tool server returned an unreadable result" in prompt(model, 1)
    assert [e for e in events if e["type"] == "error"] == []
    assert [e["content"] for e in events if e["type"] == "answer_chunk"] == [prompts.I_DONT_KNOW]
    [entry] = line["tools"]
    assert (entry["name"], entry["error"]) == (tool, "failed")


ROWS_AND_PASSAGES = '{"entity":"x","row_count":1,"columns":[],"rows":[],"passages":["Memo."]}'


@pytest.mark.parametrize(("called_as", "tool", "lender", "result", "refused"), [
    pytest.param("estimate_cost", "estimate_cost", None, ROWS_AND_PASSAGES, True, id="own"),
    pytest.param("hr-contracts__read_headcount", "hr-contracts/read_headcount", HR_CONTRACTS_V2, ROWS_AND_PASSAGES,
                 True, id="borrowed from an airlock"),
    # A member given twice is read as its last, as Java's tree reads it, so the two runtimes agree
    pytest.param("estimate_cost", "estimate_cost", None,
                 '{"entity":"x","row_count":0,"passages":null,"passages":["Memo."]}', True,
                 id="own, passages twice, the last not null"),
    pytest.param("estimate_cost", "estimate_cost", None,
                 '{"entity":"x","row_count":0,"rows":[],"passages":["Memo."],"passages":null}', False,
                 id="own, passages twice, the last null"),
])
async def test_given_an_airlocks_result_with_passages_when_run_then_it_is_unreadable_unless_its_last_passages_is_null(
        called_as, tool, lender, result, refused):
    # Arrange: both tools answer the result; passages come from a connector alone (design 6.1)
    airlock = workforce_cost("estimate_cost", "hr-contracts/read_headcount")
    lenders = (FakeLenders().lending(FakeLenders.HR_CONTRACTS)
               .tool("hr-contracts", "read_headcount", TEAM_SCHEMA, lambda args: result))
    model = Model(Reply("", [tool_call(called_as, "{}")]), "Payroll has 40 people.")

    # Act
    events, line = await borrowing_exchange(model, Tools(result, listed=ESTIMATE_COST), lenders, airlock=airlock)

    # Assert: refused, a failed call told the fixed sentence; else an empty evidence, as today. Either way I don't
    # know, and the passage in no event, with what only the line reads, and not on the line
    assert [e for e in events if e["type"] == "tool_error"] == ([
        {"call_id": "call-1", "tool": tool, "error": "failed", "type": "tool_error", "_data_source": None,
         **({} if lender is None else {"_lender": lender})}] if refused else [])
    assert [m["content"] for m in model.calls[1]["messages"] if m["role"] == "tool"] == [
        "Error: the tool server returned an unreadable result" if refused
        else '{"evidence_id":"ev-1","row_count":0,"rows":[]}']
    assert len([e for e in events if e["type"] == "evidence"]) == (0 if refused else 1)
    assert [e["content"] for e in events if e["type"] == "answer_chunk"] == [prompts.I_DONT_KNOW]
    assert "Memo." not in json.dumps(events)
    assert "Memo." not in json.dumps(line)


def nested_headcount(depth: int) -> str:
    """read_headcount's result nested ``depth`` levels deep, the outermost object counted as Jackson counts it: the
    result, its rows and its one row, whose headcount is lists within lists."""
    cell = "[" * (depth - 3) + "]" * (depth - 3)
    return ('{"entity":"hr.headcount","row_count":1,"columns":["team","headcount"],"rows":[{"team":"Payroll",'
            f'"headcount":{cell}}}],"rule_version":"2","rules":[],"sql_hash":"9d4e1f0a2b3c","data_source":"acme_hr",'
            '"labels":null,"obligations_hash":""}')


# A call of each kind, as the model names it, and as the events and the line name it
CALLED = [pytest.param("estimate_cost", "estimate_cost", id="own"),
          pytest.param("hr-contracts__read_headcount", "hr-contracts/read_headcount", id="borrowed")]


@pytest.mark.parametrize("depth", [499, 500], ids=["just under the reader's depth", "at it"])
@pytest.mark.parametrize(("called_as", "tool"), CALLED)
async def test_given_a_result_text_nested_up_to_the_readers_depth_when_answered_then_it_is_read_shown_and_recorded(
        called_as, tool, depth):
    # Arrange: a text Java's reader takes, whose deepest cell the answer's table cites, so the cell is hashed, shown
    # to the model, grounded, streamed and written on the line. Asked at the chat endpoint
    text = nested_headcount(depth)
    airlock = workforce_cost("estimate_cost", "hr-contracts/read_headcount")
    lenders = (FakeLenders().lending(FakeLenders.HR_CONTRACTS)
               .tool("hr-contracts", "read_headcount", TEAM_SCHEMA, lambda args: text))
    model = Model(Reply("", [tool_call(called_as, "{}")]), json.dumps({
        "text": "{t1}", "figures": [{"id": "t1", "table": {"evidence": "ev-1", "rows": ["r1"],
                                                           "columns": ["team", "headcount"]}}],
        "quotes": [], "dont_know": False}))
    client, out = harness(model, Tools(text, listed=ESTIMATE_COST), airlock=airlock, lenders=lenders)

    # Act
    response = await client.post(WORKFORCE_COST_PATH, json={"message": "Headcount?"}, headers=GOOD)

    # Assert: read as Java reads it, never the end of the exchange
    events = frames(response.text)
    assert [kind for kind, _ in events] == ["tool_call", "evidence", "answer_chunk", "done"]
    assert events[-1][1]["tables"][0]["status"] == "sourced"
    assert model.calls[1]["messages"][-1]["content"].startswith('{"evidence_id":"ev-1","row_count":1,"rows":[')
    [line] = lines(out)
    assert line["outcome"] == "answered"
    [entry] = line["tools"]
    assert (entry["name"], entry["error"]) == (tool, None)
    assert entry["rows_hash"] == audit.rows_hash(jsonw.read_text(text)["rows"])


@pytest.mark.parametrize("depth", [501, 600, 100_000], ids=["one past the reader's depth", "600", "past the parser's"])
@pytest.mark.parametrize(("called_as", "tool"), CALLED)
async def test_given_a_result_text_nested_past_the_readers_depth_when_run_then_it_is_an_unreadable_result(called_as,
                                                                                                        tool, depth):
    # Arrange: a text Java's reader refuses for its depth, past 500 levels, which a lending airlock of another team
    # may send as much as the own tool server
    text = nested_headcount(depth)
    airlock = workforce_cost("estimate_cost", "hr-contracts/read_headcount")
    lenders = (FakeLenders().lending(FakeLenders.HR_CONTRACTS)
               .tool("hr-contracts", "read_headcount", TEAM_SCHEMA, lambda args: text))
    model = Model(Reply("", [tool_call(called_as, "{}")]), "Payroll has 40 people.")

    # Act
    events, line = await borrowing_exchange(model, Tools(text, listed=ESTIMATE_COST), lenders, airlock=airlock)

    # Assert: refused as it is read, before anything of it is emitted, walked or shown: a failed call the model is
    # told of, as for text that is no JSON, and its entry on the line names the failure, so the lender is blamed and
    # not the pod that borrows
    assert [e["type"] for e in events] == ["tool_call", "tool_error", "answer_chunk", "done"]
    assert [(e["tool"], e["error"]) for e in events if e["type"] == "tool_error"] == [(tool, "failed")]
    assert "Error: the tool server returned an unreadable result" in prompt(model, 1)
    assert [e["content"] for e in events if e["type"] == "answer_chunk"] == [prompts.I_DONT_KNOW]
    assert line["outcome"] == "dont_know"
    [entry] = line["tools"]
    assert (entry["name"], entry["error"], entry["rows_hash"]) == (tool, "failed", None)


async def test_given_a_version_that_borrows_nothing_when_answered_then_no_lender_is_asked():
    # Arrange: borrowed.json lends this airlock tools its version does not list
    _, lenders = lend_every_tool()
    model = Model(Reply("", [tool_call()]), IN_FORMAT)

    # Act
    await borrowing_exchange(model, Tools(SALARY), lenders, airlock=AIRLOCK, message=ASK["message"])

    # Assert: not even the file is read; the version's own tools alone are offered
    assert (lenders.reads, lenders.lists) == (0, [])
    assert offered(model) == ["read_my_records"]


async def test_given_a_borrowed_call_when_traced_then_the_lists_run_in_their_span_and_the_call_in_one_naming_its_lender():
    # Arrange: the lenders note the span current when asked, whose trace context the real client sends
    tools, lenders = lend_every_tool()
    current_when_asked = []
    lenders.on_ask = lambda: current_when_asked.append(trace.get_current_span().name)
    model = Model(Reply("", [tool_call("hr-contracts__read_headcount", '{"team":"Payroll"}')]),
                  citing("Payroll has {f1} people.", "ev-1", "r1", "headcount"))
    client, _ = harness(model, tools, airlock=BORROWING, lenders=lenders)
    SPANS.clear()

    # Act
    await client.post(WORKFORCE_COST_PATH, json={"message": "Headcount?"}, headers=GOOD)

    # Assert: each named once it ended
    assert current_when_asked == ["borrowed tools", "tool hr-contracts/read_headcount"]
    spans = SPANS.get_finished_spans()
    root = next(s for s in spans if s.name == "exchange planning/workforce-cost")
    lists = next(s for s in spans if s.name == "borrowed tools")
    assert lists.parent.span_id == root.context.span_id
    assert {key: lists.attributes[key] for key in ("aisolate.space", "aisolate.airlock", "aisolate.version")} == {
        "aisolate.space": "planning", "aisolate.airlock": "workforce-cost", "aisolate.version": "v1"}
    call = next(s for s in spans if s.name == "tool hr-contracts/read_headcount")
    assert {key: call.attributes[key] for key in ("aisolate.tool", "aisolate.lender", "aisolate.rows")} == {
        "aisolate.tool": "hr-contracts/read_headcount", "aisolate.lender": "hr-contracts", "aisolate.rows": "1"}
    # no secret in any span, in its name, an attribute or an event
    secrets = (FakeLenders.HR_CONTRACTS.secret, FakeLenders.BUDGET.secret)
    for span in spans:
        said = json.dumps({"name": span.name, "attributes": dict(span.attributes or {}),
                           "events": [e.name for e in span.events]})
        assert not any(secret in said for secret in secrets), said


async def test_given_a_connectors_passages_when_called_then_the_tool_span_counts_passages_and_no_rows():
    # Arrange: archive, a connector by borrowed.json, answers two passages, of which the model quotes the second
    lenders = FakeLenders().lending(ARCHIVE).tool("archive", "search_minutes", QUERY_SCHEMA,
                                                  lambda args: MINUTES["text"])
    model = Model(Reply("", [tool_call("archive__search_minutes", '{"query":"travel"}')]),
                  MINUTES_CASE["model"][1]["answer"])
    client, _ = harness(model, Tools(listed=()), airlock=workforce_cost("archive/search_minutes"), lenders=lenders)
    SPANS.clear()

    # Act
    await client.post(WORKFORCE_COST_PATH, json={"message": MINUTES_CASE["question"]}, headers=GOOD)

    # Assert: the passages' number, as the connector's own span holds it, and no passage's text in any span, its name,
    # an attribute or an event. The passages are the case's own, each as json.dumps writes it inside a string, so no
    # change of the case's wording leaves the check looking for text no answer holds
    spans = SPANS.get_finished_spans()
    call = next(s for s in spans if s.name == "tool archive/search_minutes")
    assert {key: call.attributes[key] for key in ("aisolate.lender", "aisolate.passages")} == {
        "aisolate.lender": "archive", "aisolate.passages": "2"}
    assert "aisolate.rows" not in call.attributes
    passages = [json.dumps(passage, ensure_ascii=False)[1:-1]
                for passage in outside_passages(MINUTES["text"]).passages]
    for span in spans:
        said = json.dumps({"name": span.name, "attributes": dict(span.attributes or {}),
                           "events": [e.name for e in span.events]}, ensure_ascii=False)
        assert not any(passage in said for passage in passages), said


async def test_given_an_own_tool_under_a_borrowed_tools_model_name_when_asked_then_the_exchange_fails_closed():
    # Arrange: the version's own code publishes a tool under the very name the model is offered a borrowed one,
    # which the controller refuses; the pod holds to it too
    airlock = workforce_cost("hr-contracts__read_headcount", "hr-contracts/read_headcount")
    lenders = (FakeLenders().lending(FakeLenders.HR_CONTRACTS)
               .tool("hr-contracts", "read_headcount", TEAM_SCHEMA, lambda args: HEADCOUNT))
    own = (ToolSpec("hr-contracts__read_headcount", "Our own headcount", TEAM_SCHEMA),)
    model = Model(Reply("", [tool_call("hr-contracts__read_headcount", '{"team":"Payroll"}')]), "Payroll has 12.")

    # Act
    events, line = await borrowing_exchange(model, Tools(SALARY, listed=own), lenders, airlock=airlock)

    # Assert: neither is run under a name that is two tools'; nothing is answered
    assert model.calls == []
    assert lenders.calls == []
    assert events[-1] == COULD_NOT_COMPLETE
    assert (line["outcome"], line["reason"]) == ("error", "internal")
