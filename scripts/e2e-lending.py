#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.13"
# dependencies = ["httpx2==2.16.2"]
# ///
# Lending through the backend end to end, on a running install with the backend (docs/lending.md): two lending
# airlocks in two spaces, a Java one (--lender java=…) and a Python one (--lender python=…), lend the same tool (--tool)
# to one borrowing airlock in a third space (--borrower, a version with Python code that lists <lending airlock>/<tool>
# of both beside a tool of its own), and every write goes through the backend's API, as a developer would make it: the
# Java lender lends through its airlock's PUT and has its lending version moved, the Python lender lends through a
# deploy of its project with a lending block and withdraws. One PASS or FAIL line a step:
#
#   1. The refusals. The borrower's project is deployed three times before any lending, its version listing its own
#      tools and one borrowed tool: <--ghost>/<tool>, of an airlock that does not exist; <Java lender>/<--unlent-tool>,
#      a tool that lender's version lists and does not lend; and <Python lender>/<tool>. Each is a 400 whose errors are
#      the one sentence "aisolate.yaml: AirlockVersion <name>: spec.tools <airlock>/<tool> is not lent to this airlock",
#      the three answers the same bytes but for that name, and nothing of the borrower saved.
#   2. Lending, both ways. The Java lender's airlock PUT with its form as read and a lending block naming its version
#      and the borrower; the Python lender's project deployed with that block in its Airlock document. Each lending
#      endpoint (GET …/lending, as the developer) holds the entry, in its block and among its borrowers, and each record
#      (GET …/lending/events) a lent row naming the borrower, the tool and the lending version, with the developer as
#      its actor, and no borrower_version: the borrower's version lists no borrowed tool yet (--setup), so no version
#      of it borrows.
#   3. The borrower deploys with its project's tools, the borrowed ones among them: saved, the cluster applied; this
#      deploy is the save that writes one borrower_version at each lending airlock (a row after the newest before it),
#      naming the borrowing version and the model its llm resolves to (over the borrowing airlock's models and its
#      space's). Then the run waits for the borrowing version's pods, and until the lending Secrets agree on both
#      lendings, then the kubelet's time (below).
#   4. It answers from both. The person asks the borrower --question, streamed, at most three times, until the model
#      called both borrowed tools and its own and the done frame sources a figure from the evidence of each. A lending
#      failure ends the step at once, naming its word: a tool_error event of a borrowed tool (lender_unreachable,
#      not_lent, failed, limit or any other), or, in the ask's exchange line, an entry of a borrowed tool with an error
#      or one among its unavailable. An ask is made again only for the model's own choices: a tool it did not call at
#      all, a call of its own tool that failed on the arguments it chose, or rows that answered and that the answer did
#      not cite; the step's line says, for each ask made again, which tools the model called. As the auditor: the
#      ask's exchange line holds each borrowed call with its lender (space, airlock, version), the rows the evidence
#      counted and a rows_hash H, no arguments in clear; each lender's tool_call lines of that trace name the borrower
#      and hold H, the person, sealed.
#   5. What each side sees. Each lending endpoint counts the borrower's calls today, one or more, by one person, and
#      lists the borrowing version with its model, the entry lending; the borrower's version answer
#      (GET …/versions/<v>, as the developer) says both borrowed tools lent: true.
#   6. A new model. The borrower deployed again with llm: --other-llm (an airlock model naming another model, which is
#      never asked): one more borrower_version at each lending airlock, with that model; deployed back with its llm, one
#      more, with the first model. Then its pods are waited for again.
#   7. A moved lending version. The Java lender's project deployed as v2 with the same tools and as v3 without --tool
#      (each its version document alone, so the airlock is not saved); the lending endpoint's moves name v3 lacking the
#      tool, with the borrower, and v2 lacking nothing; the PUT that moves the block to v3 is refused with
#      "lending.to[<i>].tools <tool> is not a tool of version v3" and changes nothing; the PUT that moves it to v2
#      records one version_moved, v1 to v2. Once the Secrets agree on the lending from v2 and the kubelet had its time,
#      the person asks --moved-question, at most three times until the model calls that lender's tool, a lending
#      failure ending the step at once as in step 4: the exchange line names lender version v2, and the lender's
#      tool_call line of the trace names version v2 and the borrower.
#   8. A withdrawal. The Python lender's project deployed with its block without the borrower's entry: one withdrawn
#      row, why removed. Once the Secrets no longer name it and the kubelet had its time, the person's JSON answer to
#      --question holds {call_id: null, tool: <Python lender>/<tool>, error: not_lent} and its exchange line's
#      unavailable names it; the version answer says that tool lent: false, the other lent: true, and counts one more
#      not_lent of that lending airlock among the last day's errors than before the ask.
#   9. The record. Each lending airlock's events since the run began (by id), read as the auditor, are exactly the
#      sequence the steps wrote, newest first: Java: version_moved, borrower_version three times (the first model, the
#      other, the first), lent; Python: withdrawn, the same three borrower_version, lent; every row the developer's, the
#      borrower's as written. Read as the developer, the borrower_version rows name no actor.
#
# With --setup the run first makes the install ready for step 1, through the backend's API: it deploys a lending
# version that is missing from its project, puts each lending airlock's block without an entry for the borrower and
# naming the --lender version (other entries kept), and deploys the borrower's version from its project with its own
# tools alone when it lists more (so that step 3's deploy is the save that makes it borrow), then waits until the
# lending Secrets of those versions name no lending between them and the kubelet had its time. Without it, the run
# checks that state and stops (exit 2) when it does not hold. A failure before the first step prints a FAIL line and
# exits 2. With
# --withdraw it ends by removing the entry it made from the Java lender's block (the Python one's goes in step 8), after
# a FAIL too.
#
# The lendings. Every lending is the backend's to write: its resync writes each Airlock whole from what it holds, so a
# lending written through the API stands, unlike one patched on the Airlock (scripts/e2e-borrowing.py). What the run
# waits for is the controller's: each version's lending Secret, <space>-<airlock>-<version>-lending, read through
# kubectl and never printed, whose borrowed.json (the borrowing version's) names each lending with its version, its
# address and a secret, and whose lent.json (the lending version's) names each borrowing airlock with the SHA-256 of
# that same secret. A lending stands once both agree, a withdrawal once neither names the other; the pods read them from
# files the kubelet refreshes every 60 to 90 seconds, so the run then waits 90 seconds more and checks nothing changed
# meanwhile (scripts/lending_e2e.py: Lendings.files, Lendings.settle).
#
# The audit endpoint is read as the auditor, by airlock, from the run's start (the lines' ts) and by user or trace; an
# ask's exchange line is the person's one at that version from the ask's start on, waited for up to 60 s. The start is
# this machine's clock and ts the pods': the window assumes the two agree within a few seconds, as on a kind cluster on
# this machine. The install must seal (platform.audit.text: sealed, the default): what the steps compare stays
# readable, and the arguments must be absent from every tool entry.
#
# The run leaves behind: a lending version --setup deployed because it was missing; the borrowing airlock and its
# version (deployed by step 3, with its first model again); the Java lender's versions v2 and v3 with their pods, its
# block naming v2 (with --withdraw, without the borrower's entry); the Python lender's block without that entry; the
# record's rows of steps 2 to 8 and those --setup and --withdraw write; the developer's mark of the rows read as seen;
# the person's exchange lines at the borrower (one per ask) and the lent calls' tool_call lines at each lender; the
# person's audit key when they had none. Its last line says so.
#
#   uv run scripts/e2e-lending.py --api https://api.aisolate.example.com --airlocks https://aisolate.example.com \
#     --operators-token-url https://id.example.com/realms/aisolate/protocol/openid-connect/token \
#     --users-token-url https://id.example.com/realms/acme/protocol/openid-connect/token \
#     --lender java=hr-space/hr-contracts/v1 --lender python=people-space/hr-staff/v1 \
#     --borrower planning-space/workforce-cost/v1 --tool read_contract_terms --unlent-tool fetch_salary \
#     --project hr-contracts=projects/company-hr-hr-contracts --project hr-staff=projects/company-hr-hr-staff \
#     --project workforce-cost=projects/company-planning --other-llm gpt-other \
#     --question 'With read_budget, read the travel budget of Engineering; with hr-contracts__read_contract_terms and
#                with hr-staff__read_contract_terms, each called with no filters, read my own contract terms: what is
#                the travel budget of Engineering, and how many vacation days do I get according to each?' \
#     --moved-question 'Read my own contract terms with hr-contracts__read_contract_terms, called with no filters:
#                      how many vacation days do I get?' \
#     --namespace aisolate --setup --withdraw
#
#   --api <url>                  the backend: the deploys, the airlocks, the lending endpoints, the versions, the audit
#   --airlocks <url>             the release host: the borrowing version's chat endpoint
#   --operators-token-url <url>  the token endpoint of the operators' identity provider (the developer, the auditor)
#   --users-token-url <url>      the token endpoint of the users' identity provider (the person)
#   --lender java=<space>/<airlock>/<version>, --lender python=<space>/<airlock>/<version>
#                                the two lending versions, chat versions with Java and with Python code, each listing
#                                --tool, of airlocks in two spaces; the Java one also lists --unlent-tool
#   --borrower <space>/<airlock>/<version>
#                                the borrowing version, in a third space, which step 3 deploys
#   --tool <tool>                the tool both lend: one that reads the asking person's own rows
#   --unlent-tool <tool>         a tool the Java lending version lists and never lends (step 1)
#   --ghost <airlock>            an airlock id no airlock has (step 1); default ghost
#   --project <airlock>=<dir>    each of the three airlocks' project (aisolate create, then built): its aisolate.yaml,
#                                with the Airlock document first and the version's tools and llm on one line each, and
#                                its code, build/libs/<name>.jar or build/aisolate/<name>.zip, as aisolate build leaves
#                                them. The borrower's version lists its own tools and <lender>/<tool> of both lenders
#                                (the company-planning template's lists hr-contracts/read_contract_terms alone: add the
#                                other lender's), and its Airlock names the model --other-llm
#   --other-llm <id>             a model of the borrowing airlock (its Airlock document's llms) naming another model
#                                than its version's llm: deployed in step 6, never asked
#   --question <text>            step 4's question (and step 8's): one that needs the borrower's own tool and both
#                                borrowed ones, naming each as the model is offered it, <airlock>__<tool>
#   --moved-question <text>      step 7's: one that leads the model to the Java lender's tool
#   --setup, --withdraw          see above
#   --namespace <ns>             the install's namespace: the Secrets, the pods
#   --kube-context <ctx>         the kube context of kubectl; default the current one (KUBECONFIG)
#
# The people, from the environment, each signing in by a direct grant (grant_type=password):
#   E2E_PERSON_USER, E2E_PERSON_PASSWORD       the person, at the users' provider: a role the three airlocks (or their
#                                              spaces) admit, whose e-mail is a row each lent tool reads (the company-hr
#                                              template's hr.contract_terms), and who reads a budget row of the
#                                              company-planning template (an employee reads the all-staff ones)
#   E2E_CLIENT_ID                              the client the person asks through; default aisolate-chat
#   E2E_DEVELOPER_USER, E2E_DEVELOPER_PASSWORD a developer of the three spaces, at the operators' provider: every write
#                                              is theirs, and they read the lending endpoints and the version
#   E2E_AUDITOR_USER, E2E_AUDITOR_PASSWORD     the auditor (aisolate-auditor), at the operators' provider: the audit
#                                              lines and the record
#   E2E_OPERATORS_CLIENT_ID                    the client the developer and the auditor sign in through; default
#                                              aisolate-ui
# Every client must allow direct grants. The passwords stay in this process (each is taken out of the environment
# before kubectl runs); no command line carries one, nor a token, nor a lending's secret, which the run reads from the
# Secrets to compare its hash and never prints. Whatever the run prints goes through scrub(): no token or secret.
#
# Preconditions: uv (which brings Python 3.13 and the pinned httpx2), kubectl with get on the namespace's Secrets, pods
# and AirlockVersions; the backend with the lending endpoints and the chart passing platform.lending.maxAirlocks; the
# two lending versions running, with a model that calls tools in the borrower's space; the three projects built;
# and the people above. A version's pod makes a person's audit key at their first sealed line when they have none.
# Exit status: 0 when every step passes, 1 at the first FAIL, 2 for a usage or precondition error.
# Checked with uvx ruff@0.17.6 check scripts/.
import argparse
import asyncio
import base64
import json
import os
import re
import shutil
import subprocess
import sys
import time
import traceback
import uuid
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from pathlib import Path

import httpx2
import lending_e2e
from lending_e2e import (
    HIDDEN,
    KUBELET,
    LOG,
    REFRESH,
    Failed,
    Kube,
    Lendings,
    Precondition,
    agree,
    log,
    parted,
    scrub,
    short,
)

SCOPES_USERS = "openid profile email aisolate"
SCOPES_OPERATORS = "openid profile email"
PATH = re.compile(r"^([a-z0-9-]+)/([a-z0-9-]+)/([a-z0-9-]+)$")
RUNTIME_PATH = re.compile(r"^(java|python)=([a-z0-9-]+)/([a-z0-9-]+)/([a-z0-9-]+)$")
PAIR = re.compile(r"^([a-z0-9-]+)=(.+)$", re.DOTALL)
HASH = re.compile(r"^[0-9a-f]{64}$")
# Asks of steps 4 and 7
ASKS = 3
# An exchange's own budget is 8 minutes by default (AISOLATE_EXCHANGE_MAX_DURATION): an answer is awaited longer
ANSWER_TIMEOUT = 600
# A deploy waits for the backend's apply to the cluster
DEPLOY_TIMEOUT = 300
# How long a version's pods may take to be Ready after a deploy
READY = 600


@dataclass
class Project:
    """A project as aisolate create made it and aisolate build built it: its aisolate.yaml by document, and its code."""
    directory: Path
    airlock_doc: str
    version_doc: str
    code: Path
    language: str

    @property
    def documents(self) -> str:
        return f"{self.airlock_doc.rstrip()}\n---\n{self.version_doc.strip()}\n"


@dataclass
class Version(lending_e2e.Version):
    # A lender's: the tool it lends, --tool
    tool: str = ""
    project: Project | None = None

    @property
    def borrowed(self) -> str:
        """A lender's tool as the borrowing side names it in its events, evidence and lines."""
        return f"{self.airlock}/{self.tool}"


@dataclass
class Asked:
    """One question asked: when, and the stream's events or the JSON answer."""
    began: datetime
    events: list = field(default_factory=list)
    answer: dict = field(default_factory=dict)


class Stop(Exception):
    """A step failed, and its FAIL line and output are printed."""


class Unready(Exception):
    """What the run reads before its first step failed (an answer it could not read, a call that did not reach):
    a FAIL line, exit 2."""


def claims_of(token: str) -> dict:
    payload = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))


def instant(ts: str) -> datetime:
    return datetime.fromisoformat(ts)


def frames(text: str) -> list[dict]:
    """The stream's events in order, each its data object, which names its type."""
    events = []
    for block in re.split(r"\r?\n\r?\n", text):
        data = [line[5:].removeprefix(" ") for line in block.splitlines() if line.startswith("data:")]
        if data:
            event = json.loads("\n".join(data))
            if isinstance(event, dict):
                events.append(event)
    return events


def cited(done: dict) -> set[str]:
    """The evidence ids the answer's sourced or computed figures and its sourced tables are drawn from."""
    found: set[str] = set()

    def walk(value) -> None:
        if isinstance(value, dict):
            for key, inner in value.items():
                if key == "evidence" and isinstance(inner, str):
                    found.add(inner)
                else:
                    walk(inner)
        elif isinstance(value, list):
            for inner in value:
                walk(inner)

    for item in [*(done.get("figures") or []), *(done.get("tables") or [])]:
        if isinstance(item, dict) and item.get("status") in ("sourced", "computed"):
            walk({k: v for k, v in item.items() if k in ("source", "computed", "evidence", "rows", "cell")})
    return found


def told(events: list[dict]) -> str:
    """An ask's stream in brief, for a log: each event's type and tool, never rows (no event holds any)."""
    said = []
    for event in events:
        kind = event.get("type")
        if kind == "tool_call":
            said.append(f"tool_call {event.get('id')} {event.get('tool')} "
                        f"{json.dumps(event.get('args'), ensure_ascii=False)}")
        elif kind == "tool_error":
            said.append(f"tool_error {event.get('tool')} {event.get('error')} (call {event.get('call_id')})")
        elif kind == "evidence":
            said.append(f"evidence {event.get('id')} of {event.get('tool')} (call {event.get('call_id')}): "
                        f"{event.get('row_count')} rows")
        elif kind == "done":
            said.append(f"done: {json.dumps(event.get('answer'), ensure_ascii=False)}, figures "
                        f"{json.dumps(event.get('figures'), ensure_ascii=False)}")
        elif kind == "error":
            said.append(f"error: {event.get('message')}")
    return "; ".join(said)


# The project's aisolate.yaml, edited as text: the scripts take no YAML library, and a project the CLI made writes its
# version's tools and llm on one line each, under spec:, two spaces in.
def split_documents(text: str) -> tuple[str, str]:
    """The project's Airlock and AirlockVersion documents, in that order."""
    found: dict[str, str] = {}
    for doc in re.split(r"^---[ \t]*$", text, flags=re.MULTILINE):
        kind = re.search(r"^kind:\s*(\w+)\s*$", doc, re.MULTILINE)
        if kind:
            found[kind.group(1)] = doc
    if set(found) != {"Airlock", "AirlockVersion"}:
        raise Precondition(f"aisolate.yaml holds the documents {sorted(found)}, not one Airlock and one AirlockVersion")
    return found["Airlock"], found["AirlockVersion"]


def line_of(doc: str, key: str) -> re.Match:
    found = list(re.finditer(rf"^  {key}:[ \t]*(.*?)[ \t]*(#.*)?$", doc, re.MULTILINE))
    if len(found) != 1:
        raise Precondition(f"the document has {len(found)} lines '  {key}:', not one")
    return found[0]


def tools_of(doc: str) -> list[str]:
    value = line_of(doc, "tools").group(1)
    if not (value.startswith("[") and value.endswith("]")):
        raise Precondition(f"the version's tools are {value!r}, not a list on one line")
    return [t.strip() for t in value[1:-1].split(",") if t.strip()]


def with_line(doc: str, key: str, value: str) -> str:
    match = line_of(doc, key)
    return doc[:match.start()] + f"  {key}: {value}" + doc[match.end():]


def with_tools(doc: str, tools: list[str]) -> str:
    return with_line(doc, "tools", "[" + ", ".join(tools) + "]")


def renamed(doc: str, airlock: str, before: str, after: str) -> str:
    """The version document as version ``after``: its metadata.name and spec.version."""
    doc, names = re.subn(rf"^  name: {re.escape(airlock)}-{re.escape(before)}\b", f"  name: {airlock}-{after}", doc,
                         count=1, flags=re.MULTILINE)
    if names != 1:
        raise Failed(f"the version document has no metadata.name {airlock}-{before}")
    return with_line(doc, "version", after)


def with_lending(doc: str, block: dict | None) -> str:
    """The Airlock document with spec.lending written as ``block`` (JSON, which YAML reads), in the place of any it had;
    None leaves the key out, which keeps the stored block."""
    lines = doc.rstrip("\n").split("\n")
    kept, skipping = [], False
    for line in lines:
        if re.match(r"^  lending:", line):
            skipping = True
            continue
        if skipping and (line.startswith("   ") or not line.strip()):
            continue
        skipping = False
        kept.append(line)
    if block is not None:
        kept.append(f"  lending: {json.dumps(block, separators=(', ', ': '))}")
    return "\n".join(kept) + "\n"


def entry(borrower: lending_e2e.Version, tool: str) -> dict:
    return {"space": borrower.space, "airlock": borrower.airlock, "tools": [tool]}


def is_entry(item, borrower: lending_e2e.Version) -> bool:
    return isinstance(item, dict) and (item.get("space"), item.get("airlock")) == (borrower.space, borrower.airlock)


def project_of(directory: str, airlock: str) -> Project:
    root = Path(directory).expanduser().resolve()
    try:
        airlock_doc, version_doc = split_documents((root / "aisolate.yaml").read_text(encoding="utf-8"))
    except OSError as unread:
        raise Precondition(f"--project {airlock}={directory}: {unread}") from None
    except Precondition as refused:
        raise Precondition(f"--project {airlock}={directory}: {refused}") from None
    named = re.search(r"^  name:\s*(\S+)", airlock_doc, re.MULTILINE)
    if not named or named.group(1) != airlock:
        raise Precondition(f"--project {airlock}={directory}: its Airlock is {named.group(1) if named else None!r}")
    if (root / "pyproject.toml").exists():
        language, found = "python", sorted((root / "build" / "aisolate").glob("*.zip"))
    else:
        language = "java"
        found = [p for p in sorted((root / "build" / "libs").glob("*.jar")) if not p.name.endswith("-plain.jar")]
    if len(found) != 1:
        raise Precondition(f"--project {airlock}={directory}: {len(found)} built {language} artifacts, not one: run "
                           "aisolate build there")
    return Project(root, airlock_doc, version_doc, found[0], language)


def model_of(llm_id: str, *levels: list) -> list[dict]:
    """The model the id resolves to over the levels, nearest first, as the record names it: {id, provider, model}; none
    when no level defines it."""
    for level in levels:
        for llm in level or []:
            if isinstance(llm, dict) and llm.get("id") == llm_id:
                return [{"id": llm_id, "provider": llm.get("provider"), "model": llm.get("model")}]
    return []


def brief(row: dict) -> str:
    """A record's row in a few words, for a step's line."""
    said = [str(row.get("event"))]
    if row.get("event") == "version_moved":
        said.append(f"{row.get('version_before')} to {row.get('version')}")
    else:
        borrower = row.get("borrower") or {}
        said.append(f"{borrower.get('space')}/{borrower.get('airlock')}")
    if row.get("borrowing_version"):
        models = "+".join(m.get("model") or "" for m in row.get("models") or [])
        said.append(f"version {row['borrowing_version']} {models}")
    if row.get("why"):
        said.append(f"why {row['why']}")
    return " ".join(said)


@dataclass
class Run:
    args: argparse.Namespace
    # Kept out of the dataclass's repr, which a traceback may print
    passwords: dict = field(repr=False)
    users: dict = field(default_factory=dict)
    lenders: list[Version] = field(default_factory=list)
    borrower: Version | None = None
    tool: str = ""
    start: str = ""
    # The newest record id of each lending airlock when the run began
    since: dict = field(default_factory=dict)
    # The person's e-mail and client, and the developer's actor, from their tokens
    person: tuple = ("", "")
    actor: str = ""
    # The models the record should name: the borrowing version's llm, and --other-llm
    first_model: list = field(default_factory=list)
    other_model: list = field(default_factory=list)
    llm: str = ""
    # What the Java lender's version is moved to (step 7)
    moved: Version | None = None
    # The entries the run wrote and has not yet removed, by lending airlock
    made: set = field(default_factory=set)
    # The lending versions --setup deployed because they were missing
    setup_deployed: list = field(default_factory=list)
    kube: Kube = field(init=False)
    lendings: Lendings = field(init=False)

    def __post_init__(self) -> None:
        self.kube = Kube(self.args.namespace, self.args.kube_context)
        self.lendings = Lendings(self.kube)

    @property
    def java(self) -> Version:
        return self.lenders[0]

    @property
    def python(self) -> Version:
        return self.lenders[1]

    # Fresh for each use: a token lives minutes, and the run lasts longer.
    async def token(self, http: httpx2.AsyncClient, who: str) -> str:
        user, password = self.users[who], self.passwords[who]
        if who == "person":
            url, client, scope = self.args.users_token_url, self.args.client, SCOPES_USERS
        else:
            url, client, scope = self.args.operators_token_url, self.args.operators_client, SCOPES_OPERATORS
        response = await http.post(url, data={"grant_type": "password", "client_id": client, "username": user,
                                              "password": password, "scope": scope})
        # A provider's error page may be no JSON: it is a refusal like any other, never a crash.
        try:
            token = response.json().get("access_token") if response.status_code == 200 else None
        except ValueError:
            token = None
        if not isinstance(token, str) or not token:
            raise Failed(f"{user} could not sign in through {client}: HTTP {response.status_code} "
                         f"{short(response.text, 200)}")
        HIDDEN.add(token)
        return token

    async def call(self, method: str, path: str, who: str, timeout: float = 60, **kwargs) -> httpx2.Response:
        """One call of the backend's API as ``who``, logged with its status."""
        async with httpx2.AsyncClient(timeout=timeout) as http:
            headers = {"Authorization": f"Bearer {await self.token(http, who)}", **kwargs.pop("headers", {})}
            response = await http.request(method, f"{self.args.api}{path}", headers=headers, **kwargs)
        log(f"{method} {path} as the {who}: HTTP {response.status_code}")
        return response

    async def read(self, path: str, who: str, **params) -> dict | list:
        response = await self.call("GET", path, who, params=params)
        if response.status_code != 200:
            raise Failed(f"GET {path} as the {who} answered HTTP {response.status_code}: {short(response.text, 400)}")
        return response.json()

    def airlock_path(self, v: lending_e2e.Version) -> str:
        return f"/v1/spaces/{v.space}/airlocks/{v.airlock}"

    async def deploy(self, v: Version, documents: str) -> httpx2.Response:
        """The project's code and these documents into the version's space, as the developer: the CLI's one call."""
        project = v.project
        files = {"jar": (project.code.name, project.code.read_bytes(),
                         "application/zip" if project.language == "python" else "application/java-archive")}
        data = {"language": project.language, "documents": documents, "variables": "{}"}
        response = await self.call("POST", f"/v1/spaces/{v.space}/deploy", "developer", timeout=DEPLOY_TIMEOUT,
                                   files=files, data=data)
        log(f"the deploy's answer: {short(response.text, 1500)}")
        return response

    async def deployed(self, v: Version, documents: str, what: str) -> dict:
        """A deploy that must be saved and applied to the cluster: its answer."""
        return self.applied(await self.deploy(v, documents), what)

    @staticmethod
    def applied(response: httpx2.Response, what: str) -> dict:
        """A deploy's answer, which must say it was saved and applied to the cluster."""
        if response.status_code != 200:
            raise Failed(f"the deploy of {what} answered HTTP {response.status_code}: {short(response.text, 800)}")
        answer = response.json()
        if not (answer.get("cluster") or {}).get("applied"):
            raise Failed(f"the deploy of {what} was saved but not applied to the cluster: "
                         f"{short(answer.get('cluster'))}")
        return answer

    async def put_lending(self, v: Version, block) -> httpx2.Response:
        """The lending airlock's PUT, as its developer, with its form as read and the lending block replaced."""
        airlock = await self.read(self.airlock_path(v), "developer")
        form = dict(airlock.get("form") or {})
        if form.get("id") != v.airlock:
            raise Failed(f"GET {self.airlock_path(v)} has no form of airlock {v.airlock}: {short(airlock)}")
        form["lending"] = block
        response = await self.call("PUT", self.airlock_path(v), "developer", json=form)
        log(f"the PUT's answer: {short(response.text, 1500)}")
        return response

    async def block_of(self, v: lending_e2e.Version) -> dict | None:
        return (await self.read(self.airlock_path(v), "developer")).get("lending")

    async def events(self, v: lending_e2e.Version, who: str = "auditor") -> list[dict]:
        """The lending airlock's record since the run began, newest first (every page)."""
        rows, before = [], None
        while True:
            page = await self.read(f"{self.airlock_path(v)}/lending/events", who,
                                   **({"before": str(before)} if before else {}))
            if not isinstance(page, list):
                raise Failed(f"the record answered no list: {short(page)}")
            fresh = [row for row in page if row.get("id", 0) > self.since.get(v.airlock, 0)]
            rows += fresh
            if len(fresh) < len(page) or not page:
                break
            before = page[-1]["id"]
        log(f"the record of {v.space}/{v.airlock} since the run began, as the {who}: {short(rows, 3000)}")
        return rows

    async def newest_id(self, v: lending_e2e.Version) -> int:
        page = await self.read(f"{self.airlock_path(v)}/lending/events", "auditor")
        return page[0]["id"] if page else 0

    async def lending_answer(self, v: lending_e2e.Version) -> dict:
        answer = await self.read(f"{self.airlock_path(v)}/lending", "developer")
        log(f"the lending of {v.space}/{v.airlock}: {short(answer, 3000)}")
        return answer

    async def version_answer(self, v: lending_e2e.Version) -> dict:
        answer = await self.read(f"{self.airlock_path(v)}/versions/{v.name}", "developer")
        log(f"the version {v.path}: borrowed {short(answer.get('borrowed'))}, borrowed_errors "
            f"{short(answer.get('borrowed_errors'))}, main_llm {short(answer.get('main_llm'))}")
        return answer

    # The audit
    async def lines(self, v: lending_e2e.Version, **filters: str) -> list[dict]:
        """The summaries of the airlock's lines since the run's start that match the filters, every page."""
        found, cursor = [], None
        while True:
            params = {"space": v.space, "airlock": v.airlock, "from": self.start, "limit": "200", **filters}
            if cursor:
                params["cursor"] = cursor
            page = await self.read("/v1/audit/events", "auditor", **params)
            if not isinstance(page, dict) or not isinstance(page.get("events"), list):
                raise Failed(f"the audit list answered {short(page, 300)}")
            found += page["events"]
            cursor = page.get("next_cursor")
            if not cursor:
                return found

    async def line(self, summary: dict) -> dict:
        answer = await self.read(f"/v1/audit/events/{summary['id']}", "auditor")
        log(f"audit line {summary['id']}: {short(answer, 2500)}")
        return answer["event"]

    async def awaited(self, v: lending_e2e.Version, what: str, match, count: int = 1, **filters: str) -> list[dict]:
        """The airlock's line summaries that match, once ``count`` of them are there and a few seconds more have
        brought no other: a pod hands its lines to the backend after it answers."""
        found: list[dict] = []
        for _ in range(60):
            found = [s for s in await self.lines(v, **filters) if match(s)]
            if len(found) >= count:
                break
            await asyncio.sleep(1)
        if len(found) < count:
            raise Failed(f"{len(found)} {what} of {v.path} since {self.start} after 60 s, not {count}")
        await asyncio.sleep(3)
        return [s for s in await self.lines(v, **filters) if match(s)]

    async def exchange_line(self, since: datetime | None = None, trace: str = "") -> dict:
        """The borrower's exchange line of one ask: the person's one at the version from the ask's start on (each ask
        waits for the one before it, so the pod's clock may lag this machine's by a second or two), or the trace's."""
        b = self.borrower
        if trace:
            found = await self.awaited(b, f"exchange lines of trace {trace}", lambda s: s.get("event") == "exchange",
                                       trace_id=trace)
        else:
            after = since - timedelta(seconds=2)
            found = await self.awaited(
                b, f"exchange lines of {self.person[0]} since {since:%H:%M:%S}",
                lambda s: s.get("event") == "exchange" and s.get("version") == b.name and instant(s["ts"]) >= after,
                user=self.person[0])
        if len(found) != 1:
            raise Failed(f"one ask, {len(found)} exchange lines at {b.path}: {short(found, 800)}")
        line = await self.line(found[0])
        if line.get("text") != "sealed":
            raise Failed(f"the line's text is {line.get('text')!r}, not sealed: the install must seal")
        return line

    async def lent_calls(self, v: Version, trace: str, count: int) -> list[dict]:
        """The lending airlock's tool_call lines of the trace, at least ``count``."""
        found = await self.awaited(v, f"tool_call lines of trace {trace}", lambda s: s.get("event") == "tool_call",
                                   count=count, trace_id=trace)
        return [(summary, await self.line(summary)) for summary in found]

    def check_lent_line(self, summary: dict, lent: dict, lender: Version, version: str) -> str:
        """A lending airlock's tool_call line of a borrowed call, as step 4 and 7 check it; its rows_hash."""
        tools = lent.get("tools")
        borrower = {"space": self.borrower.space, "airlock": self.borrower.airlock, "version": self.borrower.name}
        if not isinstance(tools, list) or len(tools) != 1 or not isinstance(tools[0], dict):
            raise Failed(f"line {summary['id']} holds {short(tools)}, not one tool entry")
        if lent.get("borrower") != borrower:
            raise Failed(f"line {summary['id']} names borrower {lent.get('borrower')!r}, not {borrower}")
        if tools[0].get("name") != self.tool or "args" in tools[0] or lent.get("text") != "sealed":
            raise Failed(f"line {summary['id']}'s entry is {short(tools[0])}, text {lent.get('text')!r}: not "
                         f"{self.tool}, sealed, its arguments not in clear")
        if (summary.get("user") or "").lower() != self.person[0].lower():
            raise Failed(f"line {summary['id']} names {summary.get('user')!r}, not {self.person[0]}")
        if (lent.get("version"), lent.get("outcome")) != (version, "answered"):
            raise Failed(f"line {summary['id']} is version {lent.get('version')!r}'s, outcome {lent.get('outcome')!r};"
                         f" {lender.airlock} lends from {version}")
        return tools[0].get("rows_hash")

    async def ask(self, question: str, stream: bool) -> Asked:
        """One question to the borrowing version's chat as the person, in a conversation of its own."""
        b = self.borrower
        async with httpx2.AsyncClient(timeout=60) as auth:
            headers = {"Authorization": f"Bearer {await self.token(auth, 'person')}"}
        body = {"message": question, "conversation": f"e2e-lending-{uuid.uuid4().hex}"}
        accept = "text/event-stream" if stream else "application/json"
        began = datetime.now(UTC)
        url = f"{self.args.airlocks}/v1/spaces/{b.space}/airlocks/{b.airlock}/versions/{b.name}/chat"
        async with httpx2.AsyncClient(timeout=ANSWER_TIMEOUT) as http:
            response = await http.post(url, json=body, headers={**headers, "Accept": accept})
        log(f"{b.airlock} asked {question!r}: HTTP {response.status_code} after "
            f"{(datetime.now(UTC) - began).total_seconds():.0f} s")
        if response.status_code != 200:
            raise Failed(f"{b.airlock}'s chat answered HTTP {response.status_code} {short(response.text, 300)}")
        if not stream:
            answer = response.json()
            log(f"the answer: {short(answer, 3000)}")
            if not isinstance(answer, dict):
                raise Failed(f"the JSON answer is no object: {short(answer)}")
            return Asked(began, answer=answer)
        try:
            events = frames(response.text)
        except ValueError:
            raise Failed(f"the stream holds a frame that is no JSON: {short(response.text, 600)}") from None
        log(f"the stream: {short(told(events), 3000)}")
        return Asked(began, events=events)

    # The cluster
    async def ready_pods(self, v: lending_e2e.Version) -> list[str]:
        pods = (await self.kube.json("get", "pods", "-l", v.selector, "-o", "json", quiet=True)).get("items") or []
        return [p["metadata"]["name"] for p in pods
                if (p.get("status") or {}).get("phase") == "Running" and not p["metadata"].get("deletionTimestamp")
                and all(c.get("ready") for c in (p.get("status") or {}).get("containerStatuses") or [{}])]

    async def ready(self, *versions: lending_e2e.Version) -> float:
        """Waits until the controller has rendered each version's AirlockVersion as last written (its status's
        observedGeneration is its generation) and every pod of the version, its airlock pod and MCP server, carries
        that revision and is Running and Ready, no pod of an older one left: a deploy returns before the controller
        rolls the pods, and an ask in between would meet the old ones. The seconds it took."""
        started = time.monotonic()
        for v in versions:
            selector = f"aisolate.dev/space={v.space},aisolate.dev/airlock={v.airlock},aisolate.dev/version={v.name}"
            while True:
                # An AirlockVersion names its airlock alone: the Airlock of that id must be the version's space's
                found = (await self.kube.resource("airlocks", quiet=True)).get("items") or []
                airlock = next((a for a in found if (a.get("metadata") or {}).get("name") == v.airlock), {})
                documents = (await self.kube.resource("airlockversions", quiet=True)).get("items") or []
                doc = next((d for d in documents if (d.get("spec") or {}).get("airlock") == v.airlock
                            and (d.get("spec") or {}).get("version") == v.name
                            and (airlock.get("spec") or {}).get("space") == v.space), {})
                status = doc.get("status") or {}
                revision = status.get("revision")
                rendered = bool(revision) and status.get("observedGeneration") == (doc.get("metadata") or {}).get(
                    "generation")
                pods = (await self.kube.json("get", "pods", "-l", selector, "-o", "json", quiet=True)).get("items")
                roles: dict = {}
                for pod in pods or []:
                    held = pod.get("status") or {}
                    ok = (held.get("phase") == "Running" and not pod["metadata"].get("deletionTimestamp")
                          and (pod["metadata"].get("annotations") or {}).get("aisolate.dev/revision") == revision
                          and all(c.get("ready") for c in held.get("containerStatuses") or [{"ready": False}]))
                    roles.setdefault((pod["metadata"].get("labels") or {}).get("aisolate.dev/role"), []).append(ok)
                if rendered and set(roles) >= {"airlock", "tool-server"} and all(all(oks) for oks in roles.values()):
                    break
                if time.monotonic() - started > READY:
                    raise Failed(f"the pods of {v.path} are not all Ready at revision {revision} after {READY} s "
                                 f"(Airlock {v.airlock} in space {(airlock.get('spec') or {}).get('space')!r}, its "
                                 f"version rendered: {rendered}): {short(roles)}")
                await asyncio.sleep(3)
        took = time.monotonic() - started
        log(f"the pods of {', '.join(v.path for v in versions)} Ready after {took:.0f} s")
        return took

    async def view(self, versions: list[lending_e2e.Version]) -> dict:
        """The versions' lending Secrets, by version path (not logged one by one)."""
        return {v.path: await self.lendings.files(v) for v in versions}

    async def settle_lent(self, pairs: list[tuple[Version, list[Version]]]) -> float:
        """Waits until the Secrets agree on each lending of ``pairs`` (lending version, and the other versions of its
        airlock, which must name the borrower no more), then the kubelet's time."""
        versions = [self.borrower, *(v for lender, others in pairs for v in (lender, *others))]

        def pending(view: dict) -> list[str]:
            left = [f"{lender.path} to {self.borrower.airlock}" for lender, _ in pairs
                    if not agree(view, lender, self.borrower, self.tool)]
            left += [f"{other.path} still names {self.borrower.airlock}" for _, others in pairs for other in others
                     if self.borrower.airlock in view[other.path]["lent"]]
            return left

        return await self.lendings.settle(
            lambda: self.view(versions), pending,
            lambda left: f"after {REFRESH} s the lending Secrets do not agree: {left}; the Airlocks' problems say why")

    def secrets_of(self, lenders: list[Version]) -> str:
        """The lending Secrets settle_parted and withdraw read, as their lines name them."""
        return f"the lending Secrets of {', '.join(v.path for v in [self.borrower, *lenders])}"

    async def settle_parted(self, lenders: list[Version]) -> float:
        """Waits until neither the borrowing version's lending Secret nor those lending versions' names a lending
        between them, then the kubelet's time."""
        versions = [self.borrower, *lenders]
        return await self.lendings.settle(
            lambda: self.view(versions),
            lambda view: [f"{v.path} and {self.borrower.airlock}" for v in lenders
                          if not parted(view, v, self.borrower)],
            lambda left: f"after {REFRESH} s the lending Secrets still name the lending of {left}")

    # The record's checks
    async def new_rows(self, v: Version, before: int, who: str = "auditor") -> list[dict]:
        return [row for row in await self.events(v, who) if row["id"] > before]

    def row_is(self, row: dict, event: str, lender: Version, **fields) -> str:
        """Why the row is not that event of that lending airlock with those fields; "" when it is."""
        wanted = {"event": event, "space": lender.space, "airlock": lender.airlock, **fields}
        wrong = {k: row.get(k) for k, v in wanted.items() if row.get(k) != v}
        return f"{brief(row)} has {wrong}, not {({k: wanted[k] for k in wrong})}" if wrong else ""

    def borrower_row(self, row: dict, lender: Version, models: list, version: str) -> str:
        return self.row_is(row, "borrower_version", lender, version=version,
                           borrower={"space": self.borrower.space, "airlock": self.borrower.airlock},
                           borrowing_version=self.borrower.name, models=models, tools=None, why=None)

    # --setup
    async def setup(self) -> str:
        done, b = [], self.borrower
        for v in self.lenders:
            if (await self.call("GET", f"{self.airlock_path(v)}/versions/{v.name}", "developer")).status_code == 404:
                response = await self.deploy(v, v.project.documents)
                if response.status_code == 200:
                    self.setup_deployed.append(v.path)
                self.applied(response, f"{v.path} from its project")
                done.append(f"{v.path} deployed from its project")
        await self.ready(*self.lenders)
        for v in self.lenders:
            block = await self.block_of(v) or {}
            others = [e for e in block.get("to") or [] if not is_entry(e, self.borrower)]
            if block.get("version") == v.name and len(others) == len(block.get("to") or []):
                continue
            response = await self.put_lending(v, {"version": v.name, "to": others})
            if response.status_code != 200:
                raise Failed(f"the PUT of {v.airlock}'s lending answered HTTP {response.status_code}: "
                             f"{short(response.text, 600)}")
            done.append(f"{v.airlock}'s block now names {v.name} and no entry for {b.airlock}")
        # The borrower's version lists its own tools alone, after the lendings went: no record row is written, and
        # step 3's deploy is the save that makes it borrow
        response = await self.call("GET", f"{self.airlock_path(b)}/versions/{b.name}", "developer")
        listed = ((response.json().get("form") or {}).get("tools") if response.status_code == 200 else None)
        if listed != self.own_tools:
            own = with_tools(b.project.version_doc, self.own_tools)
            await self.deployed(b, f"{b.project.airlock_doc.rstrip()}\n---\n{own}",
                                f"{b.path} with its own tools alone")
            done.append(f"{b.path} deployed listing {', '.join(self.own_tools)} alone (it listed {listed})")
        else:
            done.append(f"{b.path} lists {', '.join(self.own_tools)} alone already")
        await self.ready(b)
        took = await self.settle_parted(self.lenders)
        return (f"{'; '.join(done)}; {self.secrets_of(self.lenders)} name no lending between them, the kubelet had "
                f"{KUBELET} s, {took:.0f} s in all")

    # Step 1
    async def refusals(self) -> str:
        b = self.borrower
        own = [t for t in tools_of(b.project.version_doc) if "/" not in t]
        name = re.search(r"^  name:\s*(\S+)", b.project.version_doc, re.MULTILINE).group(1)
        before_airlock = await self.call("GET", self.airlock_path(b), "developer")
        before_version = await self.call("GET", f"{self.airlock_path(b)}/versions/{b.name}", "developer")
        named = [f"{self.args.ghost}/{self.tool}", f"{self.java.airlock}/{self.args.unlent_tool}",
                 f"{self.python.airlock}/{self.tool}"]
        bodies, said = [], []
        for borrowed in named:
            documents = f"{b.project.airlock_doc.rstrip()}\n---\n{with_tools(b.project.version_doc, own + [borrowed])}"
            response = await self.deploy(b, documents)
            sentence = f"aisolate.yaml: AirlockVersion {name}: spec.tools {borrowed} is not lent to this airlock"
            errors = response.json().get("errors") if response.status_code == 400 else None
            if response.status_code != 400 or errors != [sentence]:
                raise Failed(f"the deploy listing {borrowed} answered HTTP {response.status_code} "
                             f"{short(response.text, 800)}, not 400 with the errors [{sentence!r}]")
            bodies.append(response.content.replace(borrowed.encode(), b"<name>"))
            said.append(borrowed)
        if len(set(bodies)) != 1:
            raise Failed(f"the three answers differ but for the name: {[short(b.decode(), 600) for b in bodies]}")
        after_airlock = await self.call("GET", self.airlock_path(b), "developer")
        after_version = await self.call("GET", f"{self.airlock_path(b)}/versions/{b.name}", "developer")
        for what, before, after in (("airlock", before_airlock, after_airlock),
                                    ("version", before_version, after_version)):
            if before.status_code != after.status_code or (
                    before.status_code == 200
                    and (before.json().get("revision"), before.json().get("updated_at"))
                    != (after.json().get("revision"), after.json().get("updated_at"))):
                raise Failed(f"the borrower's {what} changed: HTTP {before.status_code} then {after.status_code}, "
                             f"{short(before.text, 300)} then {short(after.text, 300)}")
        kept = "absent" if before_airlock.status_code == 404 else (
            f"revision {before_airlock.json().get('revision')}, its version "
            + ("absent" if before_version.status_code == 404 else f"revision {before_version.json().get('revision')}"))
        return (f"{', '.join(said)}: three 400s, errors [\"{sentence.replace(said[-1], '<name>')}\"], the bodies the "
                f"same bytes but for the name ({len(bodies[0])} bytes); the borrowing airlock as it was ({kept})")

    # Step 2
    async def lend(self) -> str:
        j, p, b = self.java, self.python, self.borrower
        # The Java lender, through its airlock's PUT
        block = await self.block_of(j) or {}
        others = [e for e in block.get("to") or [] if not is_entry(e, b)]
        wanted_java = {"version": j.name, "to": [*others, entry(b, self.tool)]}
        response = await self.put_lending(j, wanted_java)
        if response.status_code != 200:
            raise Failed(f"the PUT of {j.airlock}'s lending answered HTTP {response.status_code}: "
                         f"{short(response.text, 800)}")
        # Saved: --withdraw must know of the entry whatever the checks below find
        self.made.add(j.airlock)
        if response.json().get("lending") != wanted_java:
            raise Failed(f"the PUT answered the lending {short(response.json().get('lending'))}, not {wanted_java}")
        # The Python lender, through a deploy of its project with the block
        block = await self.block_of(p) or {}
        others = [e for e in block.get("to") or [] if not is_entry(e, b)]
        wanted_python = {"version": p.name, "to": [*others, entry(b, self.tool)]}
        response = await self.deploy(p, f"{with_lending(p.project.airlock_doc, wanted_python).rstrip()}\n---\n"
                                        f"{p.project.version_doc.strip()}\n")
        # Saved is enough for the entry to stand, applied to the cluster or not: --withdraw must know it
        if response.status_code == 200:
            self.made.add(p.airlock)
        answer = self.applied(response, f"{p.airlock} with its lending")
        if not (answer.get("airlock") or {}).get("updated"):
            raise Failed(f"the deploy did not save the airlock: {short(answer.get('airlock'))}")
        said = []
        for v, wanted in ((j, wanted_java), (p, wanted_python)):
            lending = await self.lending_answer(v)
            if lending.get("lending") != wanted:
                raise Failed(f"{v.airlock}'s lending endpoint holds the block {short(lending.get('lending'))}, not "
                             f"{wanted}")
            borrowing = [x for x in lending.get("borrowers") or [] if is_entry(x, b)]
            # No version of the borrower borrows yet: --setup left it listing its own tools alone
            if len(borrowing) != 1 or borrowing[0].get("tools") != [self.tool] or borrowing[0].get("versions"):
                raise Failed(f"{v.airlock}'s lending endpoint lists the borrowers {short(lending.get('borrowers'))}: "
                             f"not the entry with the tools [{self.tool}] and no version borrowing")
            rows = await self.events(v, "developer")
            if len(rows) != 1:
                raise Failed(f"{v.airlock}'s record holds {[brief(r) for r in rows]} since the run began, not one lent "
                             "row: no version of the borrower lists the tool yet, so no borrower_version")
            wrong = self.row_is(rows[0], "lent", v, version=v.name, actor=self.actor, tools=[self.tool],
                                borrower={"space": b.space, "airlock": b.airlock})
            if wrong:
                raise Failed(f"{v.airlock}'s lent row: {wrong}")
            said.append(f"{v.airlock}: the endpoint's block and borrowers hold the entry (lends "
                        f"{str(borrowing[0].get('lends')).lower()}, no version borrowing), the record's one row since "
                        f"the run began is lent {rows[0]['id']}: {b.space}/{b.airlock}, {self.tool}, {v.name}, actor "
                        f"{rows[0].get('actor')}, no borrower_version")
        return (f"{j.airlock} through its airlock's PUT, {p.airlock} through a deploy of its project with a lending "
                f"block; {'; '.join(said)}")

    # Step 3
    async def borrower_deploys(self) -> str:
        b = self.borrower
        before = {v.airlock: await self.newest_id(v) for v in self.lenders}
        answer = await self.deployed(b, b.project.documents, b.path)
        version = answer.get("version") or {}
        airlock = await self.read(self.airlock_path(b), "developer")
        space = await self.read(f"/v1/spaces/{b.space}", "developer")
        self.llm = line_of(b.project.version_doc, "llm").group(1)
        self.first_model = model_of(self.llm, airlock.get("llms"), space.get("llms"))
        self.other_model = model_of(self.args.other_llm, airlock.get("llms"), space.get("llms"))
        if not self.first_model or not self.other_model or self.first_model[0]["model"] == self.other_model[0]["model"]:
            raise Failed(f"the borrowing airlock's llm {self.llm} resolves to {self.first_model} and --other-llm "
                         f"{self.args.other_llm} to {self.other_model}: two models are needed")
        said = []
        for v in self.lenders:
            # The deploy that makes the version list the borrowed tool is the save that writes the row
            rows = await self.new_rows(v, before[v.airlock])
            wrong = self.borrower_row(rows[0], v, self.first_model, v.name) if len(rows) == 1 else ""
            if len(rows) != 1 or wrong:
                raise Failed(f"after the deploy {v.airlock}'s record has {[brief(r) for r in rows]}, not one "
                             f"borrower_version of {b.name} with {self.first_model}{': ' + wrong if wrong else ''}")
            said.append(f"{v.airlock}'s row {rows[0]['id']}")
        pods = await self.ready(b, *self.lenders)
        took = await self.settle_lent([(v, []) for v in self.lenders])
        return (f"saved as {b.name} (revision {version.get('revision')}, "
                f"{'created' if version.get('created') else 'updated'}), applied; this deploy wrote one "
                f"borrower_version of {b.name} with {self.first_model[0]['model']} ({self.llm}) at each lender: "
                f"{', '.join(said)}; its pods Ready "
                f"after {pods:.0f} s, the Secrets agree on both lendings and the kubelet had {KUBELET} s, "
                f"{took:.0f} s more")

    async def ask_lent(self, question: str, needed: list[str], cite: list[str]) -> tuple:
        """Asks the borrower the question, streamed, at most ASKS times, until the model has called each tool of
        ``needed`` and the done frame sources a figure from the evidence of each tool of ``cite``. A lending failure is
        no choice of the model's, and no ask again would mend it: a tool_error event of a borrowed tool, an entry of the
        ask's exchange line for one with an error, or one among the line's unavailable, ends the step at once, naming
        the word. The ask is made again only for the model's own choices: a tool it did not call at all, a call of its
        own tool that failed on its arguments, or rows that answered and that the answer did not cite. The ask, its
        exchange line, the evidence used by tool, the done frame, why each ask before was made again (with the tools
        the model called), and the number of asks."""
        tries = []
        for n in range(1, ASKS + 1):
            asked = await self.ask(question, stream=True)
            events = asked.events
            failed = [e for e in events if e.get("type") == "tool_error" and e.get("tool") in self.borrowed_names]
            if failed:
                said = ", ".join(f"{e.get('tool')} {e.get('error')} (call {e.get('call_id')})" for e in failed)
                raise Failed(f"ask {n}: the stream holds the tool errors {said}: a lending failed, which no ask again "
                             "mends")
            line = await self.exchange_line(asked.began)
            erred = [t for t in line.get("tools") or [] if isinstance(t, dict) and t.get("name") in self.borrowed_names
                     and t.get("error") is not None]
            unavailable = [u for u in line.get("unavailable") or [] if isinstance(u, dict)
                           and u.get("name") in self.borrowed_names]
            if erred or unavailable:
                raise Failed(f"ask {n}: the exchange line of trace {line.get('trace_id')} holds the borrowed calls "
                             f"{short(erred, 800)} and unavailable {short(unavailable, 400)}: a lending failed, "
                             "which no ask again mends")
            calls = {e.get("id"): e for e in events if e.get("type") == "tool_call"}
            evidence = {e.get("call_id"): e for e in events if e.get("type") == "evidence"}
            errors = {e.get("call_id"): e for e in events if e.get("type") == "tool_error"}
            done = next((e for e in events if e.get("type") == "done"), {})
            sources = cited(done)
            used, why = {}, ""
            for name in needed:
                made = [c for c, call in calls.items() if call.get("tool") == name]
                if not made:
                    why = f"no call of {name}"
                    break
                held = [evidence[c] for c in made if c in evidence]
                if not held:
                    if name in self.borrowed_names or not all(c in errors for c in made):
                        raise Failed(f"ask {n}: the calls of {name} gave no evidence: {short(told(events), 1500)}")
                    why = f"its calls of {name} failed: {', '.join(str(errors[c].get('error')) for c in made)}"
                    break
                citing = [ev for ev in held if ev.get("id") in sources]
                if name in cite and not citing:
                    why = f"the answer cites no figure of {name}'s evidence"
                    break
                used[name] = (citing or held)[0]
            if not why:
                if tries:
                    log(f"asked {n} times, the asks before made again for the model's choices: {' | '.join(tries)}")
                return asked, line, used, done, tries, n
            called = ", ".join(f"{c.get('tool')}" for c in calls.values()) or "no tool"
            tries.append(f"ask {n}: the model called {called}; {why}")
            log(tries[-1])
        raise Failed(f"{ASKS} asks, and in none did the model call {', '.join(needed)}"
                     + (f" and cite {', '.join(cite)}" if cite else "") + f": {' | '.join(tries)}")

    def borrowed_entries(self, line: dict, v: Version, lender: dict, rows: int | None = None) -> list[dict]:
        """The exchange line's entries of the lender's borrowed tool, each with that lender, a row count (the
        evidence's when given, for one of them at least) and a rows_hash, no arguments in clear: ask_lent already
        failed the step on any entry with an error."""
        entries = [t for t in line.get("tools") or [] if isinstance(t, dict) and t.get("name") == v.borrowed]
        if (not entries or any(t.get("lender") != lender or not isinstance(t.get("rows"), int)
                               or not HASH.match(t.get("rows_hash") or "") or "args" in t for t in entries)
                or (rows is not None and not any(t.get("rows") == rows for t in entries))):
            counted = f" ({rows}, the evidence's)" if rows is not None else ""
            raise Failed(f"the exchange line holds {short(entries, 1200)} for {v.borrowed}: not calls with lender "
                         f"{lender}, rows{counted} and a rows_hash, no args in clear")
        return entries

    # Step 4
    async def from_both(self) -> str:
        needed = [*self.borrowed_names, *self.own_tools]
        _, line, used, done, tries, n = await self.ask_lent(self.args.question, needed, needed)
        trace = line.get("trace_id")
        if not isinstance(trace, str) or not trace:
            raise Failed(f"the exchange line has trace_id {trace!r}")
        said = []
        for v in self.lenders:
            ev = used[v.borrowed]
            entries = self.borrowed_entries(line, v, {"space": v.space, "airlock": v.airlock, "version": v.name},
                                            ev.get("row_count"))
            hashes = sorted(t["rows_hash"] for t in entries)
            lent = await self.lent_calls(v, trace, len(hashes))
            found = sorted(self.check_lent_line(s, ln, v, v.name) for s, ln in lent)
            if found != hashes:
                raise Failed(f"{v.airlock}'s lines of trace {trace} hold rows_hash {found}, the exchange line's calls "
                             f"{hashes}")
            said.append(f"{v.borrowed}: lender {v.path}, {ev.get('row_count')} rows, rows_hash {hashes[0][:12]}…, "
                        f"and {v.airlock}'s tool_call line {', '.join(str(s['id']) for s, _ in lent)} names borrower "
                        f"{self.borrower.path}, the same hash")
        figures = sorted(f.get("id") for f in done.get("figures") or [] if cited({"figures": [f]}))
        drawn = ", ".join(f"{k} ({e.get('id')})" for k, e in used.items())
        return (f"ask {n}: the answer {json.dumps(done.get('answer'), ensure_ascii=False)} sources "
                f"{', '.join(figures)} from the evidence of {drawn}; no borrowed tool erred in the stream or on the "
                f"line; exchange line of trace {trace}: {'; '.join(said)}"
                + (f"; asked again for the model's choices: {' | '.join(tries)}" if tries else ""))

    @property
    def own_tools(self) -> list[str]:
        return [t for t in tools_of(self.borrower.project.version_doc) if "/" not in t]

    @property
    def borrowed_names(self) -> list[str]:
        return [v.borrowed for v in self.lenders]

    # Step 5
    async def seen(self) -> str:
        b, today = self.borrower, datetime.now(UTC).date().isoformat()
        said = []
        for v in self.lenders:
            lending = await self.lending_answer(v)
            days = [c for c in lending.get("calls") or [] if is_entry(c, b) and c.get("day") == today]
            if len(days) != 1 or not (days[0].get("calls") or 0) >= 1 or days[0].get("people") != 1:
                raise Failed(f"{v.airlock}'s lending counts {short(lending.get('calls'))}: not one row of "
                             f"{b.space}/{b.airlock} today ({today}) with one call or more and one person")
            borrowing = [x for x in lending.get("borrowers") or [] if is_entry(x, b)]
            wanted = [{"version": b.name, "models": self.first_model}]
            if len(borrowing) != 1 or not borrowing[0].get("lends") or borrowing[0].get("versions") != wanted:
                raise Failed(f"{v.airlock}'s lending lists {short(borrowing)}: not the entry lending, with the "
                             f"versions {wanted}")
            said.append(f"{v.airlock}: {days[0]['calls']} calls by {days[0]['people']} person today, {b.name} with "
                        f"{self.first_model[0]['model']}, lends true")
        version = await self.version_answer(b)
        wanted = [{"name": v.borrowed, "airlock": v.airlock, "lent": True} for v in self.lenders]
        if version.get("borrowed") != wanted:
            raise Failed(f"the version answer's borrowed is {short(version.get('borrowed'))}, not {wanted}")
        return f"{'; '.join(said)}; the version answer's borrowed: both lent: true"

    # Step 6
    async def new_model(self) -> str:
        b, said = self.borrower, []
        for llm, models, what in ((self.args.other_llm, self.other_model, "with --other-llm"),
                                  (self.llm, self.first_model, "back")):
            before = {v.airlock: await self.newest_id(v) for v in self.lenders}
            documents = f"{b.project.airlock_doc.rstrip()}\n---\n{with_line(b.project.version_doc, 'llm', llm)}"
            await self.deployed(b, documents, f"{b.path} {what}")
            for v in self.lenders:
                rows = await self.new_rows(v, before[v.airlock])
                if len(rows) != 1 or self.borrower_row(rows[0], v, models, v.name):
                    raise Failed(f"after the deploy {what}, {v.airlock}'s record has {[brief(r) for r in rows]}, not "
                                 f"one borrower_version of {b.name} with {models}"
                                 + (f": {self.borrower_row(rows[0], v, models, v.name)}" if rows else ""))
            said.append(f"llm {llm}: one borrower_version with {models[0]['model']} at each")
        pods = await self.ready(b)
        return f"{'; '.join(said)}; its pods Ready again after {pods:.0f} s"

    # Step 7
    async def moved_version(self) -> str:
        j, b = self.java, self.borrower
        v2 = Version("java", j.space, j.airlock, "v2", tool=j.tool, project=j.project)
        v3 = Version("java", j.space, j.airlock, "v3", tool=j.tool, project=j.project)
        tools = tools_of(j.project.version_doc)
        for v, listed in ((v2, tools), (v3, [t for t in tools if t != self.tool])):
            doc = with_tools(renamed(j.project.version_doc, j.airlock, j.name, v.name), listed)
            answer = await self.deployed(v, doc.strip() + "\n", f"{v.path}")
            if (answer.get("airlock") or {}).get("updated"):
                raise Failed(f"the deploy of {v.path} saved the airlock: {short(answer.get('airlock'))}")
        lending = await self.lending_answer(j)
        moves = {m.get("version"): m for m in lending.get("moves") or []}
        lacks = [{"tool": self.tool, "borrowers": [{"space": b.space, "airlock": b.airlock}]}]
        if not set(moves) >= {"v2", "v3"} or moves["v3"].get("lacks") != lacks or moves["v2"].get("lacks"):
            raise Failed(f"the lending's moves are {short(lending.get('moves'), 1500)}: not v3 lacking {lacks} and v2 "
                         "lacking nothing")
        block = lending.get("lending") or {}
        index = next(i for i, e in enumerate(block.get("to") or []) if is_entry(e, b))
        before = await self.newest_id(j)
        response = await self.put_lending(j, {**block, "version": "v3"})
        sentence = f"lending.to[{index}].tools {self.tool} is not a tool of version v3"
        errors = response.json().get("errors") if response.status_code == 400 else None
        if errors != [sentence]:
            raise Failed(f"the move to v3 answered HTTP {response.status_code} {short(response.text, 800)}, not 400 "
                         f"with the errors [{sentence!r}]")
        if (await self.block_of(j) or {}).get("version") != j.name or await self.new_rows(j, before):
            raise Failed("the refused move to v3 changed the block or the record")
        response = await self.put_lending(j, {**block, "version": "v2"})
        if response.status_code != 200 or (response.json().get("lending") or {}).get("version") != "v2":
            raise Failed(f"the move to v2 answered HTTP {response.status_code}: {short(response.text, 800)}")
        rows = await self.new_rows(j, before)
        wrong = self.row_is(rows[0], "version_moved", j, version="v2", version_before=j.name, actor=self.actor,
                            borrower=None) if len(rows) == 1 else ""
        if len(rows) != 1 or wrong:
            raise Failed(f"after the move to v2 the record has {[brief(r) for r in rows]}, not one version_moved from "
                         f"{j.name} to v2{': ' + wrong if wrong else ''}")
        self.moved = v2
        pods = await self.ready(v2)
        took = await self.settle_lent([(v2, [j])])
        _, line, _, _, tries, n = await self.ask_lent(self.args.moved_question, [j.borrowed], [])
        trace = line.get("trace_id")
        entries = self.borrowed_entries(line, v2, {"space": j.space, "airlock": j.airlock, "version": "v2"})
        lent = await self.lent_calls(v2, trace, len(entries))
        hashes = sorted(self.check_lent_line(s, ln, v2, "v2") for s, ln in lent)
        if hashes != sorted(t.get("rows_hash") for t in entries):
            raise Failed(f"{j.airlock}'s lines of trace {trace} hold rows_hash {hashes}, the exchange line's calls "
                         f"{sorted(t.get('rows_hash') for t in entries)}")
        return (f"{v2.path} and {v3.path} (without {self.tool}) deployed, the airlock not saved; moves: v3 lacks "
                f"{self.tool} for {b.space}/{b.airlock}, v2 nothing; the move to v3 refused: [\"{sentence}\"], "
                f"nothing changed; the move to v2: one version_moved {j.name} to v2 (row {rows[0]['id']}); v2 Ready "
                f"after {pods:.0f} s, the Secrets agree and the kubelet had {KUBELET} s, {took:.0f} s more; ask {n}: "
                f"the exchange line of trace {trace} names lender version v2, and {j.airlock}'s tool_call line "
                f"{', '.join(str(s['id']) for s, _ in lent)} version v2 and borrower {b.path}; no borrowed tool erred"
                + (f"; asked again for the model's choices: {' | '.join(tries)}" if tries else ""))

    async def not_lent_count(self) -> int:
        version = await self.version_answer(self.borrower)
        return next((int((e.get("errors") or {}).get("not_lent") or 0) for e in version.get("borrowed_errors") or []
                     if e.get("airlock") == self.python.airlock), 0)

    # Step 8
    async def withdrawn(self) -> str:
        p, b = self.python, self.borrower
        block = await self.block_of(p) or {}
        rest = {"version": block.get("version") or p.name, "to": [e for e in block.get("to") or []
                                                                  if not is_entry(e, b)]}
        before = await self.newest_id(p)
        response = await self.deploy(p, f"{with_lending(p.project.airlock_doc, rest).rstrip()}\n---\n"
                                        f"{p.project.version_doc.strip()}\n")
        if response.status_code == 200:
            self.made.discard(p.airlock)
        self.applied(response, f"{p.airlock} without the entry")
        rows = await self.new_rows(p, before)
        wrong = self.row_is(rows[0], "withdrawn", p, why="removed", tools=[self.tool], version=p.name,
                            actor=self.actor, borrower={"space": b.space, "airlock": b.airlock}
                            ) if len(rows) == 1 else ""
        if len(rows) != 1 or wrong:
            raise Failed(f"after the withdrawal the record has {[brief(r) for r in rows]}, not one withdrawn, why "
                         f"removed{': ' + wrong if wrong else ''}")
        await self.ready(p)
        took = await self.settle_parted([p])
        counted = await self.not_lent_count()
        asked = await self.ask(self.args.question, stream=False)
        wanted = {"call_id": None, "tool": p.borrowed, "error": "not_lent"}
        if wanted not in (asked.answer.get("tool_errors") or []):
            raise Failed(f"the answer's tool errors are {short(asked.answer.get('tool_errors'))}, without {wanted}")
        line = await self.exchange_line(trace=asked.answer.get("trace_id") or "")
        unavailable = line.get("unavailable") or []
        if {"name": p.borrowed, "error": "not_lent"} not in unavailable:
            raise Failed(f"the exchange line's unavailable is {short(unavailable)}, without {p.borrowed} not_lent")
        version = await self.version_answer(b)
        lent = {x.get("name"): x.get("lent") for x in version.get("borrowed") or []}
        if lent != {p.borrowed: False, self.java.borrowed: True}:
            raise Failed(f"the version answer's borrowed is {short(version.get('borrowed'))}: not {p.borrowed} false "
                         f"and {self.java.borrowed} true")
        now = await self.not_lent_count()
        if now != counted + 1:
            raise Failed(f"the version answer counts {now} not_lent of {p.airlock} over the last day, {counted} before "
                         f"the ask: not one more ({short(version.get('borrowed_errors'))})")
        return (f"{p.airlock} deployed without the entry: one withdrawn, why removed (row {rows[0]['id']}); the "
                f"Secrets no longer name it and the kubelet had {KUBELET} s, {took:.0f} s in all; the answer holds "
                f"{json.dumps(wanted)}, its line's unavailable {json.dumps(unavailable)}; the version answer: "
                f"{p.borrowed} lent false, {self.java.borrowed} lent true, not_lent of {p.airlock} {counted} then "
                f"{now} over the last day")

    # Step 9
    async def record(self) -> str:
        b = self.borrower
        borrower = {"space": b.space, "airlock": b.airlock}
        common = {"actor": self.actor}

        def models_rows(lender: Version, version: str) -> list[dict]:
            return [{"event": "borrower_version", "version": version, "borrower": borrower,
                     "borrowing_version": b.name, "models": m, **common}
                    for m in (self.first_model, self.other_model, self.first_model)]

        j, p = self.java, self.python
        expected = {
            j.airlock: [{"event": "version_moved", "version": "v2", "version_before": j.name, "borrower": None,
                         **common},
                        *models_rows(j, j.name),
                        {"event": "lent", "version": j.name, "borrower": borrower, "tools": [self.tool], **common}],
            p.airlock: [{"event": "withdrawn", "version": p.name, "borrower": borrower, "tools": [self.tool],
                         "why": "removed", **common},
                        *models_rows(p, p.name),
                        {"event": "lent", "version": p.name, "borrower": borrower, "tools": [self.tool], **common}],
        }
        said = []
        for v in self.lenders:
            rows = await self.events(v)
            wanted = expected[v.airlock]
            if [r.get("id") for r in rows] != sorted((r.get("id") for r in rows), reverse=True):
                raise Failed(f"{v.airlock}'s record is not newest first: {[r.get('id') for r in rows]}")
            wrong = [f"{i}: {brief(row)} has {({k: row.get(k) for k in w if row.get(k) != w[k]})}"
                     for i, (row, w) in enumerate(zip(rows, wanted, strict=False))
                     if any(row.get(k) != w[k] for k in w) or (row.get("space"), row.get("airlock"))
                     != (v.space, v.airlock)]
            if len(rows) != len(wanted) or wrong:
                raise Failed(f"{v.airlock}'s record since the run began is {[brief(r) for r in rows]}, not "
                             f"{[brief(w) for w in wanted]}{': ' + '; '.join(wrong) if wrong else ''}")
            as_developer = await self.events(v, "developer")
            actors = {r["id"]: r.get("actor") for r in as_developer}
            hidden = [r["id"] for r in rows if r["event"] == "borrower_version" and actors.get(r["id"]) is not None]
            shown = [r["id"] for r in rows if r["event"] != "borrower_version" and actors.get(r["id"]) != self.actor]
            if set(actors) != {r["id"] for r in rows} or hidden or shown:
                raise Failed(f"read as the developer, {v.airlock}'s record names the actors {actors}: the "
                             f"borrower_version rows {hidden} name one, the others {shown} not {self.actor}")
            said.append(f"{v.airlock}: {', '.join(brief(r) for r in rows)} (ids {rows[-1]['id']} to {rows[0]['id']})")
        return (f"as the auditor, every row {self.actor}'s, each lending airlock's record since the run began is "
                f"exactly its sequence, newest first: {'; '.join(said)}; as the developer, no actor on a "
                "borrower_version row")

    async def withdraw(self) -> str:
        """The entries the run made and still stand removed, each through its airlock's PUT, the version kept."""
        removed = []
        for v in self.lenders:
            if v.airlock not in self.made:
                continue
            block = await self.block_of(v) or {}
            rest = [e for e in block.get("to") or [] if not is_entry(e, self.borrower)]
            if len(rest) != len(block.get("to") or []):
                response = await self.put_lending(v, {"version": block.get("version"), "to": rest})
                if response.status_code != 200:
                    raise Failed(f"the PUT that removes {v.airlock}'s entry answered HTTP {response.status_code}: "
                                 f"{short(response.text, 600)}")
                removed.append(v.airlock)
            self.made.discard(v.airlock)
        lenders = [self.moved or self.java, self.python]
        took = await self.lendings.wait_for(
            lambda: self.view([self.borrower, *lenders]),
            lambda view: [v.path for v in lenders if not parted(view, v, self.borrower)], every=2,
            failure=lambda left: f"after {REFRESH} s the lending Secrets still name the lending of {left}")
        return (f"the entry for {self.borrower.space}/{self.borrower.airlock} removed from "
                f"{', '.join(removed) or 'no block (none held it)'}; {self.secrets_of(lenders)} name no lending "
                f"between them after {took:.0f} s")

    # The pods' own reasons for a failure are in their logs, the backend's in its own: a FAIL shows them.
    def diagnose(self, versions: list[lending_e2e.Version]) -> None:
        def kubectl(*words: str) -> tuple[str, str]:
            done = subprocess.run(self.kube.command(*words), check=False, capture_output=True, text=True, timeout=120)
            return done.stdout, done.stderr

        print(f"--- the cluster at the failure (namespace {self.args.namespace})")
        try:
            for each in versions:
                selector = f"aisolate.dev/space={each.space},aisolate.dev/airlock={each.airlock}"
                print(scrub("".join(kubectl("get", "pods", "-l", selector, "-o", "wide"))), end="")
                pods, complaint = kubectl("get", "pods", "-l", selector, "-o", "name")
                print(scrub(complaint), end="")
                for pod in pods.split():
                    print(f"--- logs {pod}")
                    print(scrub("".join(kubectl("logs", pod, "--all-containers", "--prefix", "--tail=40"))), end="")
            for each in {v.airlock: v for v in versions}.values():
                held = "".join(kubectl("get", "airlocks.aisolate.dev", each.airlock, "-o", "json"))
                try:
                    airlock = json.loads(held)
                    held = json.dumps({"spec.lending": (airlock.get("spec") or {}).get("lending"),
                                       "status.problems": (airlock.get("status") or {}).get("problems")})
                except ValueError:
                    pass
                print(f"--- Airlock {each.airlock}")
                print(scrub(held.strip()))
            print("--- logs deploy/backend")
            print(scrub("".join(kubectl("logs", "deploy/backend", "--tail=60"))), end="")
        # A hung API server must not hang a FAIL's diagnosis: the first call it leaves unanswered is the last made
        except subprocess.TimeoutExpired:
            print("--- kubectl gave no answer in 120 s: the diagnosis ends here")


async def step(run: Run, title: str, work, versions: list[lending_e2e.Version]) -> None:
    """One PASS or FAIL line; the step's log only when it fails."""
    LOG.clear()
    started = time.monotonic()
    try:
        detail = await work()
    # Whatever stopped the step is its FAIL, shown with what it said: an assertion's sentence, else the trace.
    except Exception as failure:
        print(f"FAIL {title} ({time.monotonic() - started:.0f}s)")
        print(scrub("\n".join(LOG)))
        if isinstance(failure, Failed):
            print(scrub(f"{datetime.now(UTC):%H:%M:%S} {failure}"))
        else:
            print(scrub("".join(traceback.format_exception(failure))))
        run.diagnose(versions)
        raise Stop from failure
    print(scrub(f"PASS {title}: {detail} ({time.monotonic() - started:.0f}s)"), flush=True)


def lenders_of(values: list[str] | None) -> list[Version]:
    """--lender, given twice: java=… and python=…, Java's first."""
    found = {}
    for value in values or []:
        match = RUNTIME_PATH.match(value)
        if not match:
            raise Precondition(f"--lender {value}: expected java=<space>/<airlock>/<version> or python=…")
        if match.group(1) in found:
            raise Precondition(f"--lender {match.group(1)}= given twice")
        found[match.group(1)] = Version(*match.groups())
    if set(found) != {"java", "python"}:
        raise Precondition("--lender must be given twice, java=… and python=…")
    return [found["java"], found["python"]]


def projects_of(values: list[str] | None, versions: list[Version]) -> None:
    found = {}
    for value in values or []:
        match = PAIR.match(value)
        if not match:
            raise Precondition(f"--project {value!r}: expected <airlock>=<directory>")
        found[match.group(1)] = match.group(2)
    missing = [v.airlock for v in versions if v.airlock not in found]
    extra = [a for a in found if a not in {v.airlock for v in versions}]
    if missing or extra:
        raise Precondition(f"--project must name each of the three airlocks once: missing {missing}, unknown {extra}")
    for v in versions:
        v.project = project_of(found[v.airlock], v.airlock)


async def prepare(args: argparse.Namespace) -> Run:
    missing = [name for name in ("E2E_PERSON_USER", "E2E_PERSON_PASSWORD", "E2E_DEVELOPER_USER",
                                 "E2E_DEVELOPER_PASSWORD", "E2E_AUDITOR_USER", "E2E_AUDITOR_PASSWORD")
               if not os.environ.get(name)]
    if missing:
        raise Precondition(f"set {' '.join(missing)} (see the header)")
    if not shutil.which("kubectl"):
        raise Precondition("needs kubectl on the PATH")
    lenders = lenders_of(args.lender)
    match = PATH.match(args.borrower or "")
    if not match:
        raise Precondition(f"--borrower {args.borrower}: expected <space>/<airlock>/<version>")
    borrower = Version("python", *match.groups())
    everyone = [*lenders, borrower]
    if len({v.airlock for v in everyone}) != 3 or len({v.space for v in everyone}) != 3:
        raise Precondition("--lender and --borrower must name three airlocks in three spaces")
    projects_of(args.project, everyone)
    users = {who: os.environ[f"E2E_{who.upper()}_USER"] for who in ("person", "developer", "auditor")}
    # The passwords leave the environment, so that no kubectl this run starts inherits them.
    passwords = {who: os.environ.pop(f"E2E_{who.upper()}_PASSWORD") for who in ("person", "developer", "auditor")}
    for v in lenders:
        v.tool = args.tool
    run = Run(args, passwords, users, lenders, borrower, args.tool)
    # Each signs in once here, so that a wrong password or client stops the run before its first step.
    async with httpx2.AsyncClient(timeout=60) as http:
        for who in ("person", "developer", "auditor"):
            try:
                claims = claims_of(await run.token(http, who))
            except (Failed, httpx2.HTTPError) as refused:
                raise Precondition(str(refused)) from None
            except (IndexError, ValueError):
                raise Precondition(f"the {who}'s token is no JWT: the run reads who it is from it") from None
            if who == "person":
                run.person = (claims.get("email") or claims.get("sub") or "", claims.get("azp") or "")
            elif who == "developer":
                # Who the record names as the actor: the token's e-mail, else its username
                run.actor = claims.get("email") or claims.get("preferred_username") or ""
    try:
        await check(run)
    except Failed as failed:
        raise Precondition(str(failed)) from None
    except (httpx2.HTTPError, OSError, ValueError, KeyError, TypeError) as failure:
        raise Unready(f"{type(failure).__name__}: {failure}") from None
    return run


async def check(run: Run) -> None:
    """What the run reads before its first step: the spaces, the projects against the versions, the lendings."""
    args, b = run.args, run.borrower
    for v in (*run.lenders, b):
        space = await run.read(f"/v1/spaces/{v.space}", "developer")
        if run.actor.lower() not in [d.lower() for d in space.get("developers") or []]:
            raise Precondition(f"{run.users['developer']} ({run.actor}) is no developer of {v.space}")
        if v.project.language != v.runtime:
            raise Precondition(f"the project of {v.airlock} is {v.project.language}, not {v.runtime}")
    listed = tools_of(b.project.version_doc)
    absent = [v.borrowed for v in run.lenders if v.borrowed not in listed]
    if absent or not run.own_tools:
        raise Precondition(f"the borrower's project lists the tools {listed}: it must list its own and {absent}")
    if not re.search(rf"^\s+-?\s*\{{?\s*id:\s*{re.escape(args.other_llm)}\b", b.project.airlock_doc, re.MULTILINE):
        raise Precondition(f"the borrower's project's Airlock names no model {args.other_llm} among its llms")
    line_of(b.project.version_doc, "llm")
    for v in run.lenders:
        tools = tools_of(v.project.version_doc)
        if args.tool not in tools or (v is run.java and args.unlent_tool not in tools):
            raise Precondition(f"the project of {v.airlock} lists {tools}: it must list {args.tool}"
                               + (f" and {args.unlent_tool}" if v is run.java else ""))
        response = await run.call("GET", f"{run.airlock_path(v)}/versions/{v.name}", "developer")
        if response.status_code == 404 and args.setup:
            continue
        if response.status_code != 200:
            raise Precondition(f"GET the version {v.path} answered HTTP {response.status_code}"
                               + (": pass --setup to deploy it" if response.status_code == 404 else ""))
        version = response.json()
        language = ((version.get("jar") or {}).get("language")) or "java"
        if language != v.runtime or args.tool not in ((version.get("form") or {}).get("tools") or []):
            raise Precondition(f"{v.path} runs {language} code with the tools "
                               f"{(version.get('form') or {}).get('tools')}: not {v.runtime} with {args.tool}")
        if not args.setup:
            block = await run.block_of(v) or {}
            if any(is_entry(e, b) for e in block.get("to") or []) or block.get("version") not in (None, v.name):
                raise Precondition(f"{v.airlock}'s lending block is {block}: step 1 needs it without an entry for "
                                   f"{b.airlock}, naming {v.name}; pass --setup")
            if not await run.ready_pods(v):
                raise Precondition(f"no Running airlock pod of {v.path} (kubectl get pods -l {v.selector})")
    if not args.setup:
        # Step 3's deploy must be the save that makes the borrower borrow
        response = await run.call("GET", f"{run.airlock_path(b)}/versions/{b.name}", "developer")
        listed = (response.json().get("form") or {}).get("tools") or [] if response.status_code == 200 else []
        if any(name in listed for name in run.borrowed_names):
            raise Precondition(f"{b.path} lists the tools {listed}: step 3 needs it listing no borrowed tool, so that "
                               "its deploy is the save that makes it borrow; pass --setup")


async def main() -> None:
    parser = argparse.ArgumentParser(description="Lending through the backend end to end (see the header for the "
                                                 "people, the steps and what a run leaves behind).")
    parser.add_argument("--api", required=True, help="the backend's URL")
    parser.add_argument("--airlocks", required=True, help="the release host: the borrowing version's chat endpoint")
    parser.add_argument("--operators-token-url", required=True, help="where the developer and the auditor sign in")
    parser.add_argument("--users-token-url", required=True, help="where the person signs in")
    parser.add_argument("--lender", action="append", metavar="RUNTIME=SPACE/AIRLOCK/VERSION",
                        help="a lending version, java=… and python=…, both required")
    parser.add_argument("--borrower", required=True, metavar="SPACE/AIRLOCK/VERSION",
                        help="the borrowing version, with Python code")
    parser.add_argument("--tool", required=True, help="the tool both lend")
    parser.add_argument("--unlent-tool", required=True, help="a tool the Java lending version lists and never lends")
    parser.add_argument("--ghost", default="ghost", help="an airlock id no airlock has (default: ghost)")
    parser.add_argument("--project", action="append", metavar="AIRLOCK=DIR",
                        help="each airlock's project, built; all three required")
    parser.add_argument("--other-llm", required=True, help="the borrowing airlock's model that names another model")
    parser.add_argument("--question", required=True, help="step 4's question, that needs all three tools")
    parser.add_argument("--moved-question", required=True, help="step 7's, that leads to the Java lender's tool")
    parser.add_argument("--setup", action="store_true", help="make the install ready for step 1 first")
    parser.add_argument("--withdraw", action="store_true", help="remove the lendings the run made at its end")
    parser.add_argument("--namespace", required=True, help="the install's namespace")
    parser.add_argument("--kube-context", default="", help="the kube context of kubectl (default: current)")
    args = parser.parse_args()
    args.api, args.airlocks = args.api.rstrip("/"), args.airlocks.rstrip("/")
    args.client = os.environ.get("E2E_CLIENT_ID") or "aisolate-chat"
    args.operators_client = os.environ.get("E2E_OPERATORS_CLIENT_ID") or "aisolate-ui"
    try:
        run = await prepare(args)
    except Precondition as unmet:
        print(f"{sys.argv[0]}: {scrub(str(unmet))}", file=sys.stderr)
        sys.exit(2)
    except Unready as failure:
        print(scrub(f"FAIL before the first step: {failure}"))
        sys.exit(2)
    began = time.monotonic()
    j, p, b = run.java, run.python, run.borrower
    everyone = [j, p, b]
    print(f"lending through the backend end to end on {args.api}: {run.users['developer']} writes, "
          f"{run.users['person']} asks through {args.client}, {run.users['auditor']} reads the audit and the record; "
          f"{j.path} and {p.path} lend {run.tool} to {b.path}")
    try:
        if args.setup:
            await step(run, f"setup: {j.airlock} and {p.airlock} run and lend nothing to {b.airlock}, which lists its "
                            "own tools alone", run.setup, everyone)
        # The record and the audit since here: --setup's own rows are before it
        try:
            run.since = {v.airlock: await run.newest_id(v) for v in run.lenders}
        except (Failed, httpx2.HTTPError, OSError, ValueError, KeyError, TypeError) as failure:
            said = str(failure) if isinstance(failure, Failed) else f"{type(failure).__name__}: {failure}"
            print(scrub(f"FAIL before the first step: the records' newest rows could not be read: {said}"))
            sys.exit(2)
        run.start = datetime.now(UTC).replace(microsecond=0).strftime("%Y-%m-%dT%H:%M:%SZ")
        print(f"the run's start: the audit from {run.start}, the records after ids "
              f"{', '.join(f'{k} {v}' for k, v in run.since.items())}")
        await step(run, f"1. the deploys of {b.airlock} listing {args.ghost}/{run.tool}, "
                        f"{j.airlock}/{args.unlent_tool} and {p.airlock}/{run.tool} before any lending: three 400s, "
                        "the one sentence each, equal bytes but for the name", run.refusals, [b])
        await step(run, f"2. {j.airlock} lends through its airlock's PUT, {p.airlock} through a deploy with a "
                        f"lending block: each lending endpoint holds the entry, each record a lent row with "
                        f"{run.actor} as actor and no borrower_version, {b.airlock} borrowing nothing yet", run.lend,
                   everyone)
        await step(run, f"3. {b.airlock} deploys with the borrowed tools: saved, and this deploy writes one "
                        "borrower_version at each lender with its model; the Secrets agree", run.borrower_deploys,
                   everyone)
        await step(run, f"4. the person's answer cites {', '.join(run.borrowed_names)} and "
                        f"{', '.join(run.own_tools)}, no borrowed tool erring; the exchange line names each lender "
                        "with rows_hash H, each lender's tool_call line the borrower with H", run.from_both, everyone)
        await step(run, "5. each lending endpoint counts the calls today by one person and lists the version with its "
                        "model; the version answer says both lent: true", run.seen, everyone)
        await step(run, f"6. {b.airlock} deployed with llm {args.other_llm}, then back: one borrower_version at each "
                        "lender each time, with that model", run.new_model, everyone)
        await step(run, f"7. {j.airlock}-v2 and -v3 (without {run.tool}): moves name v3 lacking it, the move to v3 "
                        "refused, the move to v2 one version_moved; asked again, the lent call is v2's",
                   run.moved_version, everyone)
        await step(run, f"8. {p.airlock}'s entry removed: withdrawn, why removed; the answer holds not_lent and its "
                        "line unavailable; the version answer lent: false and one more not_lent",
                   run.withdrawn, everyone)
        await step(run, "9. each lending airlock's record since the run began is exactly its sequence, newest first",
                   run.record, [j, p])
        if args.withdraw:
            await step(run, f"withdraw: the entries the run made removed; the lending Secrets of {b.airlock} and the "
                            "lending versions name no lending between them", run.withdraw, everyone)
    except Stop:
        if args.withdraw and run.made:
            try:
                print(scrub(f"--withdraw after the FAIL: {await run.withdraw()}"))
            except (Failed, ValueError, OSError, httpx2.HTTPError, subprocess.SubprocessError) as failure:
                print(scrub(f"--withdraw after the FAIL could not remove the lendings: {failure}"))
        elif run.made:
            print(f"left behind: the entries for {b.airlock} the run wrote in the blocks of "
                  f"{' and '.join(sorted(run.made))}")
        if run.setup_deployed:
            print(f"left behind: {' and '.join(run.setup_deployed)}, which --setup deployed as missing")
        sys.exit(1)
    lending = ("the Java lender's block naming v2 without the borrower's entry" if args.withdraw
               else "the Java lender's block naming v2 and lending to the borrower")
    deployed = (f"{' and '.join(run.setup_deployed)}, which --setup deployed as missing; " if run.setup_deployed
                else "")
    print(f"PASS lending through the backend end to end ({time.monotonic() - began:.0f}s); left behind: {deployed}"
          f"{b.path} deployed with its llm {run.llm}; {j.airlock}'s versions v2 and v3 and their pods; {lending}; "
          f"{p.airlock}'s block without that entry; the records' rows of the run; the developer's mark of the rows "
          f"read as seen; the person's exchange lines at {b.airlock} and the lent calls' tool_call lines at each "
          "lender; the person's audit key when they had none")


if __name__ == "__main__":
    # A line at a time into a pipe too, so that a run watched through tee shows its steps as they end
    sys.stdout.reconfigure(line_buffering=True)
    asyncio.run(main())
