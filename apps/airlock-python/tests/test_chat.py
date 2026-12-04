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
from aisolate import AirlockRef, Conversation, Stage
from aisolate import Principal as SdkPrincipal
from aisolate.build import Handler
from aisolate_runtime.identity import Principal
from support import (AIRLOCK, EMPTY, GOOD, IN_FORMAT, OBLIGATIONS_HASH, PATH, SALARY, AuditBackend,
                     ConversationBackend, Model, ModelUnavailable, People, Reply, ToolCallFailedException, Tools,
                     Trickling, Verifier, frames, harness, lines, open_sealed, person, pod_log, record_submissions,
                     tool_call)

from aisolate_airlock import audit, conversations, prompts, tracing
from aisolate_airlock.app import ForbiddenException, Settings, create_app
from aisolate_airlock.audit_keys import AuditKeys
from aisolate_airlock.conversations import APPENDS, Conversations
from aisolate_airlock.exchange import MAX_TOOL_CALLS_PER_EXCHANGE, AgentLoop, Manager
from conftest import SPANS, conformance_dir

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
                                  "sql_hash", "data_source", "type"]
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
                                 "data_source": "hr"}]
    assert body["verification"] == {"verified": False, "verdicts": []}
    assert len(body["trace_id"]) == 32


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

OPENAI_ROUTE = "/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/openai/v1/chat/completions"


def headless_agent(model, tools) -> tuple[AgentLoop, audit.AuditLog, io.StringIO]:
    """The exchange of a pod without an ingest, and its stdout."""
    out = io.StringIO()
    audit_log = audit.AuditLog(audit.AuditSink(None, None, None, 0, True), out=out)
    return AgentLoop(model, tools, [], audit_log), audit_log, out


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


async def test_given_an_openai_request_the_airlock_refuses_when_admitted_then_its_refusal_line_names_the_format(caplog):
    # Arrange: the airlock admits employees, not an intern; the request came in OpenAI's format without system text,
    # on a route of its own
    agent, audit_log, out = headless_agent(Model(), Tools())
    pod = create_app(AIRLOCK, agent, Verifier(), audit_log,
                     Settings("http://aisolate.localhost", "http://idp/realms/acme"))
    intern = Principal.of({**Verifier.claims, "realm_access": {"roles": ["intern"]}})
    path = "/v1/spaces/acme/airlocks/hr/versions/v1/openai/v1/chat/completions"

    # Act
    with tracing.tracer.start_as_current_span("exchange acme/hr") as exchange_span, \
            pytest.raises(ForbiddenException) as refused:
        await pod.state.admit("acme", "hr", "v1", intern, ASK["message"], None, path, exchange_span,
                              route=OPENAI_ROUTE, request_format=audit.RequestFormat.openai(False))

    # Assert: 403, and its one line names the format after client and no system text at all; the pod's log names the
    # route the request came by
    assert refused.value.response.status_code == 403
    [line] = lines(out)
    jsonschema.validate(line, SCHEMA)
    assert (line["event"], line["reason"], line["format"]) == ("refusal", "role", "openai")
    assert "caller_system_text" not in line
    keys = list(line)
    assert keys[keys.index("client"):keys.index("client") + 4] == ["client", "format", "conversation", "text"]
    assert [r.getMessage() for r in caplog.records if r.getMessage().startswith("403 ")] == [
        f"403 POST {OPENAI_ROUTE}: acme/hr does not admit roles [intern] from client acme-chat"]


# ── a person's conversation, kept at the backend (the twins of ConversationChatIntegrationTest) ──

INGEST_TOKEN = "ingest-token-of-memory-lab"
KEEPER = replace(AIRLOCK, space="memory-lab", id="keeper", tools=(), data_sources=(),
                 system_prompt="You are the memory lab's assistant.", memories=("ConversationRecall",),
                 keeps_conversations=True)
FORGETTER = replace(KEEPER, id="forgetter", keeps_conversations=False)
KEEPERS_DRAFT = replace(KEEPER, testers=("eric@acme.example",))
ERIC = person("u-eric", "eric@acme.example", ["employee"])
LEO = person("u-leo", "leo@acme.example", ["employee"])
IVY = person("u-ivy", "ivy@acme.example", ["intern"])
OPENED = "/v1/conversations/open"
APPENDED = "/v1/conversations/exchanges"


class ConversationRecall:
    """Tells the model the conversation's id and every earlier question, as a context message."""

    def recall(self, exchange, aisolate):
        conversation = exchange.conversation
        exchange.add_context(f"Conversation {conversation.id}, asked before:"
                             + "".join(f" [{q.text}]" for q in conversation.questions))


RECALL = Handler("ConversationRecall", Stage.CONVERSATION_MEMORY, 0, None, ConversationRecall())


@pytest.fixture
def conversation_backend():
    stub = ConversationBackend(INGEST_TOKEN)
    yield stub
    stub.stop()


@pytest.fixture
def ingest_token_file(tmp_path):
    written = tmp_path / "ingest-token"
    written.write_text(INGEST_TOKEN + "\n", encoding="utf-8")
    return str(written)


def lab(model, conversation_backend, ingest_token_file, airlock=KEEPER):
    """A pod of the memory lab's v1, which recalls the conversation before the model, on ``conversation_backend``."""
    return harness(model, airlock=airlock, verifier=People(), handlers=[RECALL],
                   conversations=Conversations(conversation_backend.url, ingest_token_file))


async def ask(client, airlock, token, message, conversation, accept="text/event-stream"):
    body = {"message": message} if conversation is None else {"message": message, "conversation": conversation}
    return await client.post(f"/v1/spaces/memory-lab/airlocks/{airlock.id}/versions/v1/chat", json=body,
                             headers={"Authorization": f"Bearer {token}", "Accept": accept})


def streamed(response) -> list[tuple[str, dict]]:
    assert response.status_code == 200, response.text
    return frames(response.text)


def prompt(model, n: int) -> str:
    """Everything the model was sent on its nth call."""
    return "\n".join(m["content"] for m in model.calls[n]["messages"])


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
