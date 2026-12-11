"""``conformance/cases/audit/sealing.json``: the lines the Java airlock seals from given randomness, which the Python
airlock must seal byte for byte, and one wrap of the line key by each runtime, which every runner opens."""

import base64
import copy
import json
from collections import deque

import jsonschema
import pytest

from aisolate_airlock import jsonw, seal
from conftest import conformance_dir, read_case
from support import TAMPERS, DoesNotOpen, line_key, open_sealed, tampered

# The wrap this runner's own runtime made; the file holds the Java airlock's beside it.
RUNTIME = "python"
# The tamper table is written over the Java airlock's wrap (conformance/README.md): every runner changes the same line.
TAMPERED = "java"

VECTORS = read_case("audit", "sealing.json")


def _schema(name: str) -> dict:
    return json.loads((conformance_dir() / "audit" / name).read_text(encoding="utf-8"))


# The schema of each event's line: a chat line's or a gateway's. An event neither names has no schema, and fails.
CHAT_LINE = _schema("audit-event.schema.json")
GATEWAY_LINE = _schema("gateway-line.schema.json")
SCHEMAS = {"exchange": CHAT_LINE, "refusal": CHAT_LINE, "tool_call": CHAT_LINE, "gateway_request": GATEWAY_LINE, "gateway_answer": GATEWAY_LINE}
CASES = VECTORS["cases"]
IDS = [case["id"] for case in CASES]
KEY = seal.sealing_key(VECTORS["key"]["key_id"], base64.b64decode(VECTORS["key"]["public_key"]))
# This runtime's wrap must be there; any other the file holds is opened too.
RUNTIMES = list(dict.fromkeys([RUNTIME, *VECTORS["wrapped_keys"]]))
# What a connector's call holds and no other call does.
CONNECTORS_KEYS = ("passages", "truncated", "description_hash")
# A borrowed call's lender, its keys in the schema's order.
LENDERS_KEYS = list(CHAT_LINE["properties"]["tools"]["items"]["properties"]["lender"]["properties"])


def _private_key(key: str) -> bytes:
    return base64.b64decode(VECTORS[key]["private_key"])


def _case(id: str) -> dict:
    return next(case for case in CASES if case["id"] == id)


def _randomness(case: dict) -> deque[bytes]:
    """The file's line key, then the case's nonces: what seal asks for, in the order it asks."""
    return deque(base64.b64decode(text) for text in [VECTORS["line_key"], *case["nonces"]])


def _sealed_now(case: dict) -> tuple[dict, deque[bytes]]:
    """The case's line sealed by this runtime with the case's randomness, and what of it was not asked for."""
    randomness = _randomness(case)

    def random(size: int) -> bytes:
        # Fails when seal asks for more than the case holds, or for another size than the next has
        following = randomness.popleft()
        assert len(following) == size
        return following

    return seal.seal(case["line"], KEY, random), randomness


def _sealed(case: dict, runtime: str) -> dict:
    """The case's expected line with one runtime's wrap of the line key: a whole sealed line."""
    line = copy.deepcopy(case["expect"]["line"])
    line["sealed"]["wrapped_key"] = VECTORS["wrapped_keys"][runtime]
    return line


def _parts(line: dict) -> dict:
    """What opening must give: each part the line has by its name, as ``open_sealed`` names it. A field that is null
    has no part, nor one its kind does not have: a gateway's line has none of a chat line's text, a chat line no
    request, and a ``tool_call`` line no question."""
    parts = {field: line[field] for field in ("question", "answer", "grounding", "request")
             if line.get(field) is not None}
    parts |= {f"tools[{call}].args": tool["args"] for call, tool in enumerate(line.get("tools") or [])
              if tool["args"] is not None}
    return parts


@pytest.mark.parametrize("case", CASES, ids=IDS)
def test_given_a_case_when_sealed_with_its_randomness_then_the_line_of_the_case(case):
    # Act
    sealed, unasked = _sealed_now(case)

    # Assert: the wrap is random, so the case leaves it out; the rest is pinned byte for byte
    del sealed["sealed"]["wrapped_key"]
    assert jsonw.dumps(sealed) == jsonw.dumps(case["expect"]["line"])
    assert not unasked, "nonces the case holds and no part asked for"


@pytest.mark.parametrize("case", CASES, ids=IDS)
def test_given_a_case_when_sealed_then_its_wrapped_key_opens_to_the_line_key(case):
    # Act
    sealed, _ = _sealed_now(case)

    # Assert
    assert line_key(sealed, _private_key("key")) == base64.b64decode(VECTORS["line_key"])


@pytest.mark.parametrize(("case", "runtime"), [(case, runtime) for case in CASES for runtime in RUNTIMES],
                         ids=[f"{id}, wrapped by {runtime}" for id in IDS for runtime in RUNTIMES])
def test_given_a_case_when_its_line_is_opened_with_either_runtimes_wrap_then_the_text_of_the_case(case, runtime):
    # Arrange
    assert runtime in VECTORS["wrapped_keys"], (
        f"no wrapped_keys.{runtime}: the Python airlock wraps line_key under key as\n"
        + _sealed_now(case)[0]["sealed"]["wrapped_key"])
    sealed = _sealed(case, runtime)

    # Act
    opened = open_sealed(sealed, _private_key("key"))

    # Assert: every part the line has, and no other
    assert {part: jsonw.loads(text) for part, text in opened.items()} == _parts(case["line"])


@pytest.mark.parametrize("case", CASES, ids=IDS)
def test_given_a_case_when_its_sealed_line_is_whole_then_it_is_an_audit_line_of_its_events_schema(case):
    # Arrange: the schema requires the wrap, which the case leaves out: this runtime's is put back
    line = _sealed(case, RUNTIME)

    # Act
    written = json.loads(jsonw.dumps(line))

    # Assert
    jsonschema.validate(written, SCHEMAS[written["event"]])


@pytest.mark.parametrize("case", CASES, ids=IDS)
def test_given_a_case_when_its_tool_entries_are_read_then_each_has_the_schemas_keys_in_order(case):
    # Arrange: a case must seal the line an airlock writes, every readable field of a call in it
    keys = list(CHAT_LINE["properties"]["tools"]["items"]["properties"])

    # A connector's tool_call line: its refusal's entry is any refused call's
    connector = case["line"]["event"] == "tool_call" and "tool_server" in case["line"]

    # Act: a gateway's lines have no tools, so no entry to check
    before = [list(tool) for tool in case["line"].get("tools", [])]
    after = [list(tool) for tool in case["expect"]["line"].get("tools", [])]

    # Assert: rules and obligations_hash among them, readable after sealing as before, a borrowed call's lender, which an
    # own tool's call does not have at all, and a connector's call's passages, truncated and description_hash, which no
    # other call has
    held = [[key for key in keys if (key != "lender" or "lender" in entry) and (connector or key not in CONNECTORS_KEYS)]
            for entry in before]
    assert before == held
    assert after == [[key for key in entry if key != "args"] for entry in held]
    # and a lender's own keys, all of them in the schema's order, before sealing and after: a schema does not see order,
    # and both runtimes must write the same bytes
    lenders = [list(tool["lender"]) for line in (case["line"], case["expect"]["line"])
               for tool in line.get("tools", []) if "lender" in tool]
    assert all(lender == LENDERS_KEYS for lender in lenders)


def test_given_the_borrowing_exchange_when_its_lender_and_unavailable_are_taken_away_then_its_parts_still_open():
    # Arrange: both are readable and in no part's additional authenticated data, so what keeps them as written is the
    # trail's hash chain, not the seal
    case = _case("exchange-borrowed")
    sealed = _sealed(case, RUNTIME)
    assert "unavailable" in sealed and "lender" in sealed["tools"][1]
    del sealed["unavailable"]
    for call in sealed["tools"]:
        call.pop("lender", None)

    # Act
    opened = open_sealed(sealed, _private_key("key"))

    # Assert: every part the line has, the borrowed call's args among them, and no other
    assert {part: jsonw.loads(text) for part, text in opened.items()} == _parts(case["line"])
    assert "tools[1].args" in opened


@pytest.mark.parametrize("tamper", TAMPERS)
def test_given_the_exchange_when_tampered_then_it_does_not_open(tamper):
    # Arrange: the file's line opens as it is, so only the tamper can be what stops it
    sealed = _sealed(_case("exchange"), TAMPERED)
    elsewhere = _sealed(_case("no-trace-id"), TAMPERED)
    assert open_sealed(sealed, _private_key("key"))
    changed = tampered(tamper, sealed, elsewhere, VECTORS["other_key"]["key_id"])
    opener = _private_key("other_key" if tamper == "another-persons-key" else "key")

    # Act / Assert: refused by the cipher, not for a key or a line that could not be read
    with pytest.raises(DoesNotOpen):
        open_sealed(changed, opener)
