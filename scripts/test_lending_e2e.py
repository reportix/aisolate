# The end-to-end scripts' shared helpers, which a run reaches only on an install: how they read and judge an ask is
# proven here, on recorded events. The standard library and pytest alone, as lending_e2e.py imports nothing
# else: pythonTest runs this under libs/sdk-python's environment.
import pytest
from lending_e2e import cited, frames, lending_failures

BORROWED = "hr-contracts/read_contract_terms"
OWN = "read_budget"
LENDER = {"space": "hr-space", "airlock": "hr-contracts", "version": "v1"}


def call(call_id: str, tool: str) -> dict:
    return {"id": call_id, "tool": tool, "args": {}, "type": "tool_call"}


def evidence(evidence_id: str, call_id: str, tool: str) -> dict:
    return {"id": evidence_id, "call_id": call_id, "tool": tool, "entity": "hr.contract_terms", "row_count": 1,
            "type": "evidence"}


def tool_error(call_id: str | None, tool: str, error: str) -> dict:
    return {"call_id": call_id, "tool": tool, "error": error, "type": "tool_error"}


# The error frame of an exchange that crashed, as the pods word it (docs/api.md, SSE events)
CRASHED = "The assistant could not complete the request"
DONE = {"answer": "You get 25 vacation days.", "figures": [], "tables": [], "type": "done"}
CLEAN_LINE = {"tools": [{"name": OWN, "rows": 1, "rows_hash": "a" * 64},
                        {"name": BORROWED, "lender": LENDER, "rows": 1, "rows_hash": "b" * 64}]}


@pytest.mark.parametrize(("events", "line", "expected"), [
    pytest.param(
        [call("call-1", BORROWED), tool_error("call-1", BORROWED, "lender_unreachable"), DONE], None,
        [f"the stream's tool_error lender_unreachable of {BORROWED} (call call-1)"],
        id="a borrowed tool_error"),
    # A borrowed tool not offered to the model, told before the model was asked: e2e-borrowing.py judges the stream
    # without the exchange line, so this tool_error is how it learns of it
    pytest.param(
        [tool_error(None, BORROWED, "not_lent"), DONE], None,
        [f"the stream's tool_error not_lent of {BORROWED} (told before the model was asked)"],
        id="a borrowed tool_error told before the model was asked"),
    # One lender's tool was never called while the other lender's call crashed: judged by the needed tools in order,
    # the ask would be asked again for the tool not called before the crashed call was looked at
    pytest.param(
        [call("call-1", BORROWED), DONE], None,
        [f"the call call-1 of {BORROWED} has neither an evidence nor a tool_error"],
        id="a borrowed call, last of the needed tools, with neither evidence nor error"),
    pytest.param(
        [call("call-1", BORROWED), evidence("ev-1", "call-1", BORROWED), {"message": CRASHED, "type": "error"}], None,
        [f"the stream ended in the error {CRASHED!r}, after the call call-1 of {BORROWED}"],
        id="a stream error event after a borrowed call"),
    # Any error frame ends the step, not only one after a borrowed call: an exchange that failed is no choice of the
    # model's
    pytest.param(
        [call("call-1", OWN), evidence("ev-1", "call-1", OWN), {"message": CRASHED, "type": "error"}], None,
        [f"the stream ended in the error {CRASHED!r}, before any call of {BORROWED} or hr-staff/read_contract_terms"],
        id="a stream error event before any borrowed call"),
    pytest.param(
        [call("call-1", BORROWED), evidence("ev-1", "call-1", BORROWED), DONE],
        {"tools": [{"name": BORROWED, "lender": LENDER, "error": "failed"}]},
        [f"the exchange line's entry of {BORROWED} holds the error failed"],
        id="a line entry of a borrowed tool with an error"),
    pytest.param(
        [DONE], {"tools": [], "unavailable": [{"name": BORROWED, "error": "not_lent"}]},
        [f"the exchange line names {BORROWED} unavailable: not_lent"],
        id="a borrowed unavailable"),
    # The model chose the arguments: asking again is a fair second chance, and nothing of a lending failed
    pytest.param(
        [call("call-1", OWN), tool_error("call-1", OWN, "failed"), call("call-2", BORROWED),
         evidence("ev-1", "call-2", BORROWED), DONE],
        {"tools": [{"name": OWN, "error": "failed"}, CLEAN_LINE["tools"][1]]},
        [],
        id="an own tool's tool_error on its arguments"),
    pytest.param(
        [call("call-1", OWN), evidence("ev-1", "call-1", OWN), call("call-2", BORROWED),
         evidence("ev-2", "call-2", BORROWED), DONE],
        CLEAN_LINE,
        [],
        id="a clean ask"),
])
def test_given_an_ask_when_judged_then_a_lending_failure_or_none(events, line, expected):
    # Arrange
    borrowed = {BORROWED, "hr-staff/read_contract_terms"}

    # Act
    failures = lending_failures(events, line, borrowed)

    # Assert
    assert failures == expected


# A borrowing version's stream as its pod sends it: four calls, each with its evidence, and the done frame. Each kind of
# citation draws on an evidence of its own, so that each is seen: a sourced figure on the first lender's, a computed one
# on the own tool's first call, a sourced table on its second, and a mismatched figure on the other lender's, which the
# answer gathered and does not draw on.
STREAM = (
    'event: tool_call\n'
    'data: {"id":"call-1","tool":"hr-contracts/read_contract_terms","args":{},"type":"tool_call"}\n'
    '\n'
    'event: evidence\n'
    'data: {"id":"ev-1","call_id":"call-1","tool":"hr-contracts/read_contract_terms","entity":"hr.contract_terms",'
    '"row_count":1,"columns":["vacation_days"],"data_source":"hr","type":"evidence"}\n'
    '\n'
    'event: tool_call\n'
    'data: {"id":"call-2","tool":"read_budget","args":{"department":"Engineering"},"type":"tool_call"}\n'
    '\n'
    'event: evidence\n'
    'data: {"id":"ev-2","call_id":"call-2","tool":"read_budget","entity":"planning.budget","row_count":2,'
    '"columns":["amount"],"data_source":"planning","type":"evidence"}\n'
    '\n'
    'event: tool_call\n'
    'data: {"id":"call-3","tool":"read_budget","args":{"department":"Sales"},"type":"tool_call"}\n'
    '\n'
    'event: evidence\n'
    'data: {"id":"ev-3","call_id":"call-3","tool":"read_budget","entity":"planning.budget","row_count":1,'
    '"columns":["amount"],"data_source":"planning","type":"evidence"}\n'
    '\n'
    'event: tool_call\n'
    'data: {"id":"call-4","tool":"hr-staff/read_contract_terms","args":{},"type":"tool_call"}\n'
    '\n'
    'event: evidence\n'
    'data: {"id":"ev-4","call_id":"call-4","tool":"hr-staff/read_contract_terms","entity":"hr.contract_terms",'
    '"row_count":1,"columns":["vacation_days"],"data_source":"hr","type":"evidence"}\n'
    '\n'
    'event: answer_chunk\n'
    'data: {"content":"You get 25 vacation days, or 30; the travel budget is 12,000 EUR.","type":"answer_chunk"}\n'
    '\n'
    'event: done\n'
    'data: {"evidence_ids":["ev-1","ev-2","ev-3","ev-4"],"grounded":true,'
    '"answer":"You get 25 vacation days, or 30; the travel budget is 12,000 EUR.",'
    '"figures":['
    '{"id":"f1","display":"25","value":"25","status":"sourced","source":{"evidence":"ev-1",'
    '"entity":"hr.contract_terms","column":"vacation_days","row_key":"7"}},'
    '{"id":"f2","display":"12,000 EUR","value":"12000","status":"computed","computed":{"op":"sum","of":['
    '{"evidence":"ev-2","column":"amount","row_key":"1","value":"7000"},'
    '{"evidence":"ev-2","column":"amount","row_key":"2","value":"5000"}]}},'
    '{"id":"f3","display":"30","status":"mismatch","reason":"the row says 25","source":{"evidence":"ev-4",'
    '"entity":"hr.contract_terms","column":"vacation_days","row_key":"7"}}],'
    '"tables":[{"id":"t1","status":"sourced","evidence":"ev-3","rows":[[{"display":"4,000","value":"4000",'
    '"status":"sourced","source":{"evidence":"ev-3","row_key":"1"}}]]}],'
    '"quotes":[],"provenance":{"status":"has_mismatch","sourced":2,"computed":1,"unsourced":0,"mismatch":1},'
    '"type":"done"}\n'
    '\n'
)


def test_given_frames_when_read_then_each_event():
    # Arrange
    text = STREAM

    # Act
    events = frames(text)

    # Assert
    assert [e["type"] for e in events] == [*["tool_call", "evidence"] * 4, "answer_chunk", "done"]
    assert events[0] == {"id": "call-1", "tool": BORROWED, "args": {}, "type": "tool_call"}
    assert (events[3]["call_id"], events[3]["row_count"]) == ("call-2", 2)


def test_given_a_done_frame_when_cited_then_its_evidence_ids():
    # Arrange
    done = frames(STREAM)[-1]

    # Act
    found = cited(done)

    # Assert: the mismatched figure's ev-4 is gathered evidence, not drawn on
    assert found == {"ev-1", "ev-2", "ev-3"}
