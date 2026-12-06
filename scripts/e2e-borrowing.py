#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.13"
# dependencies = ["mcp==2.3.0", "httpx2==2.16.2"]
# ///
# The borrowing side end to end, on a running install (docs/configuration.md, Lending): in its four pairings, a Java
# and a Python borrowing version (--borrower) each against a Java and a Python lending version (--lender), a person
# with a role at all four airlocks asks the borrowing airlock's chat the lending airlock's --question, and the model
# calls the borrowed tool, <lending airlock>/<tool> in the stream. Per pairing, borrower b and lender l:
#
#   1. The person asks b l's question on the streaming chat endpoint, at most three times until a tool_call names
#      <l>/<tool>, its evidence frame names that tool and the done frame sources a figure or a table from that
#      evidence: an ask whose model did not call the tool, or did not cite its rows, is asked again, since the model's
#      choices are not what the run proves; the step's line says how many asks it took.
#   2. As the auditor, filtered by the run's start: b's exchange line of that ask has the call, named <l>/<tool>, with
#      lender l's space, airlock and version, the rows the evidence counted and a rows_hash H; l's tool_call lines of
#      the same trace_id (the join of the two records) name b as their borrower and hold H, through the client the
#      person asked b through, sealed for the person, no arguments in clear.
#   3. The person calls <tool> at l's door through the tool caller (agents) with the tool_call event's arguments: the
#      call's tool_call line at l, which names no borrower, has rows_hash H: the person gets through the borrowed tool
#      the rows they get at the lending airlock.
#   4. The outsider asks b the same question three times: no tool_call or tool_error names <l>/<tool>, b's line of
#      each ask has neither the call nor unavailable, and l has no line of the outsider since the run's start: a person
#      the lending airlock does not admit is not offered its tools, and learns nothing of why.
#
# Then per borrower: 5. its door's tools/list through the tool caller, while the lendings stand, lists its own tools
# alone, no borrowed tool in any form. Per lender, for both borrowers: 6. the lending withdrawn (both borrowing
# airlocks' entries removed from l's spec.lending, read back, then waited for until each borrower's lending Secret names
# l no more and l's names neither, and the kubelet's time more): each borrower's JSON answer to l's question holds
# {call_id: null, tool: <l>/<tool>, error: not_lent} and its exchange line (found by the answer's trace_id) has
# unavailable naming <l>/<tool> with not_lent; 7. the lending written again; 8. l's airlock pod deleted, and once its
# Service has no ready endpoint, each borrower asked at once: its answer holds {call_id: null, tool: <l>/<tool>, error:
# lender_unreachable}; a borrower whose answer does not is asked again, at most three tries in all, its pod deleted
# again first if a new one is Ready by then; the step ends once l has a Ready airlock pod again. With --lend the run
# starts by writing the four lendings, and with --withdraw it ends by removing them. One PASS or FAIL line a step; the
# first FAIL prints the step's output and, from the cluster, the versions' pods, their logs and the lending Airlocks'
# lending and problems, and exits 1. The last line says what the run leaves behind.
#
# The lendings. Each lending version lends its --tool to both borrowing airlocks: spec.lending of its Airlock, {version,
# to: [{space, airlock, tools: [tool]}]}, which the install's Airlock resource definition must have (the chart installs
# its CRDs on its first install alone; the run checks the definition first, as scripts/e2e-lending-entry.py does, and
# says what to apply). The writing, the read-back and the waiting are scripts/lending_e2e.py's. What the run waits for
# is the controller's: the lending Secret of each version, <space>-<airlock>-<version>-lending, read through kubectl and
# never printed, whose borrowed.json, a borrowing version's, names each lending with its version, its address and a
# secret, and whose lent.json, a lending version's, names each borrowing airlock with the SHA-256 of that same secret. A
# lending stands once both Secrets agree; the pods read them from files the kubelet refreshes at its own pace, each pod
# every 60 to 90 seconds, so the run then waits 90 seconds more (KUBELET), and checks the Secrets did not change
# meanwhile. A withdrawal is waited for alike, both Secrets naming the other side no more. On an install with the
# backend, the backend writes each Airlock whole at each resync (AISOLATE_CLUSTER_RESYNC, five minutes by default),
# which drops a lending written by hand, and the controller closes its network path at once, the files following within
# a minute: a borrowing pod then reports the lending airlock unreachable, then its tool not lent. So every ask that
# needs the lendings standing (steps 1, 4, 5 and 8) is made between two readings of the four lendings and Secrets: when
# they differ, a resync came in between, and with --lend the lendings are written again, waited for and the ask made
# again, three tries at most; a lending found dropped before an ask is written again first, which the step's line says.
# Without --lend that step fails, naming the resync. Start a run right after a resync: the first five minutes go
# undisturbed. A lending to a borrowing airlock that stood before the run and that the run changes or removes is said
# before the first step and in the last line, so that it can be put back.
#
# The audit endpoint is read as the auditor, filtered by the airlock, by the run's start (the lines' ts) and, where it
# says, by the user or the trace; an ask's exchange line is the one of that user at that version whose ts follows the
# ask's start, waited for up to 60 s. The start is this machine's clock and ts the pods': the window assumes the two
# agree within a few seconds, as on a kind cluster on this machine. The lines are sealed, so the install must seal
# (platform.audit.text: sealed, the default): what the steps compare stays readable (the event, the tool's name, its
# lender, rows and rows_hash, the borrower, the user, the client, unavailable), and the arguments must be absent from
# every tool entry. Each ask is in a conversation of its own (a new id each time), so that no question is recalled
# into the next.
#
# The run makes nothing but the lendings, as --lend and --withdraw say, and deletes each lending version's airlock pod
# once, which its Deployment replaces. It leaves behind: per pairing, the person's exchange lines at the borrowing
# airlock (one per ask) and the lent calls' tool_call lines at the lending one, one door call's tool_call line at the
# lending airlock, which counts against the person's limit at that door for a minute (platform.tools.callsPerMinute),
# and the outsider's three exchange lines; per lending version, the exchange lines of steps 6 and 8 at each borrowing
# airlock; a conversation of the person's or the outsider's per ask at each borrowing airlock that keeps
# conversations; the person's and the outsider's audit keys when they had none; and the lendings as --lend and
# --withdraw left them. Its last line says so.
#
#   uv run scripts/e2e-borrowing.py --api https://api.aisolate.example.com --airlocks https://aisolate.example.com \
#     --operators-token-url https://id.example.com/realms/aisolate/protocol/openid-connect/token \
#     --users-token-url https://id.example.com/realms/acme/protocol/openid-connect/token \
#     --lender java=hr-space/hr-contracts/v1 --lender python=hr-space/hr-people/v1 \
#     --borrower java=sales-space/workforce-java/v1 --borrower python=sales-space/workforce-python/v1 \
#     --tool hr-contracts=read_contract_terms --tool hr-people=read_contract_terms \
#     --question 'hr-contracts=Read my own contract terms with hr-contracts__read_contract_terms, called with no
#                filters: how many vacation days do I get?' \
#     --question 'hr-people=Read my own contract terms with hr-people__read_contract_terms, called with no filters:
#                how many vacation days do I get?' \
#     --namespace aisolate --lend --withdraw
#
#   --api <url>                  the backend: the audit endpoint
#   --airlocks <url>             the release host: the versions' chat endpoints and doors
#   --operators-token-url <url>  the token endpoint of the operators' identity provider, where the auditor signs in
#   --users-token-url <url>      the token endpoint of the users' identity provider, where the person and the outsider
#                                sign in
#   --lender java=<space>/<airlock>/<version>, --lender python=<space>/<airlock>/<version>
#                                the two lending versions, chat versions with Java and with Python code, each listing
#                                its --tool, of airlocks whose access.toolCallers names the tool caller (step 3)
#   --borrower java=<space>/<airlock>/<version>, --borrower python=<space>/<airlock>/<version>
#                                the two borrowing versions, chat versions with Java and with Python code, each listing
#                                <lending airlock>/<tool> of both lenders, of airlocks whose access.toolCallers names
#                                the tool caller (step 5) and whose callers admit the person's client
#   --tool <lending airlock>=<tool>
#                                per lender, the tool lent and called: one that reads the asking person's own rows
#   --question <lending airlock>=<text>
#                                per lender, the question that leads the model to that lender's tool, and to cite a
#                                figure of its rows: naming the tool as the model is offered it, <airlock>__<tool>, and
#                                how to call it for the asking person's own row helps a small model
#   --lend, --withdraw           write the four lendings before the first step; remove them after the last (see above)
#   --namespace <ns>             the install's namespace: the resources, the Secrets, the pods
#   --kube-context <ctx>         the kube context of kubectl; default the current one (KUBECONFIG)
#
# The people and the clients, from the environment, each signing in by a direct grant (grant_type=password):
#   E2E_PERSON_USER, E2E_PERSON_PASSWORD     the person, at the users' provider: a role all four airlocks (or their
#                                            spaces) admit, and the e-mail of a row each tool reads (the company-hr
#                                            template's database: an hr.contract_terms row)
#   E2E_OUTSIDER_USER, E2E_OUTSIDER_PASSWORD the outsider, at the users' provider: a role both borrowing airlocks (or
#                                            their space) admit and neither lending airlock nor its space does
#   E2E_CLIENT_ID                            the client both ask the borrowing airlocks' chat through; default
#                                            aisolate-chat, the chart's Keycloak's
#   E2E_TOOL_CALLER_CLIENT_ID                the client the person calls the doors through; default agents
#   E2E_AUDITOR_USER, E2E_AUDITOR_PASSWORD   the auditor (aisolate-auditor), at the operators' provider
#   E2E_OPERATORS_CLIENT_ID                  the client the auditor signs in through; default aisolate-ui
# Every client must allow direct grants. The passwords stay in this process: no command line carries them, nor any
# token, nor a lending's secret, which the run reads from the Secrets to compare its hash and never prints.
#
# Where they are. The chart's Keycloak with demoUsers has aisolate-chat in its users' realm, but neither agents nor a
# person of the template's data: create agents there as docker/keycloak/realm-acme.json defines it (a public client,
# direct access grants on, the standard flow off, the aisolate client scope among its default scopes), a person whose
# e-mail is a row of the company-hr template's database, such as eric@example.com (Eric Lindholm) with the role
# employee, and an outsider with a realm role that the borrowing airlocks' space lists and no lending airlock does.
#
# Preconditions: uv (which brings Python 3.13 and the two pinned packages), kubectl with get on the namespace's
# Airlocks, AirlockVersions, Secrets, pods and EndpointSlices, delete of its pods and, for --lend and --withdraw, patch
# of its Airlocks; an Airlock resource definition with spec.lending; the four versions running, each with a model that
# calls tools; and a person, an outsider, the clients and an auditor as above. A version's pod makes a person's audit
# key at their first sealed line when they have none: a 503 "audit unavailable" there is a step's FAIL, not retried.
# Exit status: 0 when every step passes, 1 at the first FAIL, 2 for a usage or precondition error.
# Checked with uvx ruff@0.17.6 check scripts/.
import argparse
import asyncio
import base64
import hashlib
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

import httpx2
import lending_e2e
from lending_e2e import (
    HIDDEN,
    KUBELET,
    LOG,
    REFRESH,
    Dropped,
    Failed,
    Kube,
    Lendings,
    Precondition,
    described_lending,
    entry_for,
    lending_of,
    lending_patch,
    lends,
    lends_exactly,
    log,
    scrub,
    short,
)
from mcp.client import Client
from mcp.client.streamable_http import streamable_http_client

SCOPES_USERS = "openid profile email aisolate"
SCOPES_OPERATORS = "openid profile email"
RUNTIME_PATH = re.compile(r"^(java|python)=([a-z0-9-]+)/([a-z0-9-]+)/([a-z0-9-]+)$")
PAIR = re.compile(r"^([a-z0-9-]+)=(.+)$", re.DOTALL)
KEY_ID = re.compile(r"^pk_[0-9a-f]{16}$")
HASH = re.compile(r"^[0-9a-f]{64}$")
# Asks of step 1 and tries of step 8; asks of the outsider in step 4
ASKS = 3
OUTSIDER_ASKS = 3
# Tries of an ask, or of a lending's settling, that a resync of the backend disturbed
ATTEMPTS = 3
# An exchange's own budget is 8 minutes by default (AISOLATE_EXCHANGE_MAX_DURATION): an answer is awaited longer
ANSWER_TIMEOUT = 600


@dataclass
class Version(lending_e2e.Version):
    # Read from the cluster before the first step
    own: list[str] = field(default_factory=list)
    # A lender's: the tool it lends and the question that leads to it
    tool: str = ""
    question: str = ""

    @property
    def borrowed(self) -> str:
        """A lender's tool as the borrowing side names it in its events, evidence and lines."""
        return f"{self.airlock}/{self.tool}"

    @property
    def model_name(self) -> str:
        """A lender's tool as the borrowing pod offers it to its model."""
        return f"{self.airlock}__{self.tool}"


@dataclass
class Asked:
    """One question asked: when, and the stream's events or the JSON answer."""
    began: datetime
    events: list = field(default_factory=list)
    answer: dict = field(default_factory=dict)


@dataclass
class Pairing:
    """What step 1 found, for the steps after it."""
    began: datetime | None = None
    args: dict = field(default_factory=dict)
    # How many of the stream's tool_call events named the tool, and which of them, in order, the answer cited
    calls: int = 0
    index: int = 0
    evidence: str = ""
    rows: int = -1
    rows_hash: str = ""


class Stop(Exception):
    """A step failed, and its FAIL line and output are printed."""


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
            walk({k: v for k, v in item.items() if k in ("source", "computed", "evidence", "rows")})
    return found


def holds(asked: Asked, l: Version, word: str) -> str:
    """The tool error a JSON answer must hold for a borrowed tool that was not offered, as JSON; "" when it lacks it."""
    wanted = {"call_id": None, "tool": l.borrowed, "error": word}
    return json.dumps(wanted) if wanted in (asked.answer.get("tool_errors") or []) else ""


def told(events: list[dict]) -> str:
    """An ask's stream in brief, for a log: each event's type and tool, never rows (no event holds any)."""
    said = []
    for event in events:
        kind = event.get("type")
        if kind == "tool_call":
            said.append(f"tool_call {event.get('tool')} {json.dumps(event.get('args'), ensure_ascii=False)}")
        elif kind == "tool_error":
            said.append(f"tool_error {event.get('tool')} {event.get('error')} (call {event.get('call_id')})")
        elif kind == "evidence":
            said.append(f"evidence {event.get('id')} of {event.get('tool')}: {event.get('row_count')} rows")
        elif kind == "done":
            said.append(f"done: {json.dumps(event.get('answer'), ensure_ascii=False)}, figures "
                        f"{json.dumps(event.get('figures'), ensure_ascii=False)}, tables "
                        f"{json.dumps(event.get('tables'), ensure_ascii=False)}")
        elif kind == "error":
            said.append(f"error: {event.get('message')}")
    return "; ".join(said)


@dataclass
class Run:
    args: argparse.Namespace
    person: str
    person_password: str
    outsider: str
    outsider_password: str
    client: str
    tool_caller: str
    auditor: str
    auditor_password: str
    operators_client: str
    borrowers: list[Version]
    lenders: list[Version]
    start: str = ""
    # The line's user and client for each who, from their tokens: the e-mail, or the sub without one, and azp
    users: dict = field(default_factory=dict)
    # Per (lending airlock, borrowing airlock), a lending that stood before the run and that it changes or removes
    replaced: dict = field(default_factory=dict)
    notes: list = field(default_factory=list)
    pairings: dict = field(default_factory=dict)
    # How many times the run found a lending dropped and wrote it again
    relent: int = 0
    kube: Kube = field(init=False)
    lendings: Lendings = field(init=False)

    def __post_init__(self) -> None:
        self.kube = Kube(self.args.namespace, self.args.kube_context)
        self.lendings = Lendings(self.kube)

    # Fresh for each use: a token lives minutes, and the run lasts longer.
    async def token(self, http: httpx2.AsyncClient, who: str) -> str:
        if who == "auditor":
            url, client, user, password, scope = (self.args.operators_token_url, self.operators_client, self.auditor,
                                                  self.auditor_password, SCOPES_OPERATORS)
        else:
            user, password = ((self.outsider, self.outsider_password) if who == "outsider"
                              else (self.person, self.person_password))
            client = self.tool_caller if who == "tool_caller" else self.client
            url, scope = self.args.users_token_url, SCOPES_USERS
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

    async def bearer(self, http: httpx2.AsyncClient, who: str) -> dict[str, str]:
        return {"Authorization": f"Bearer {await self.token(http, who)}"}

    def endpoint(self, v: Version, path: str) -> str:
        return f"{self.args.airlocks}/v1/spaces/{v.space}/airlocks/{v.airlock}/versions/{v.name}/{path}"

    def pairing(self, b: Version, l: Version) -> Pairing:
        return self.pairings.setdefault((b.airlock, l.airlock), Pairing())

    async def ask(self, b: Version, who: str, question: str, stream: bool) -> Asked:
        """One question to the borrowing version's chat, in a conversation of its own: the stream's events, or the
        JSON answer."""
        async with httpx2.AsyncClient(timeout=60) as auth:
            headers = await self.bearer(auth, who)
        body = {"message": question, "conversation": f"e2e-borrowing-{uuid.uuid4().hex}"}
        accept = "text/event-stream" if stream else "application/json"
        began = datetime.now(UTC)
        async with httpx2.AsyncClient(timeout=ANSWER_TIMEOUT) as http:
            response = await http.post(self.endpoint(b, "chat"), json=body, headers={**headers, "Accept": accept})
        log(f"{b.airlock} asked by the {who} {question!r}: HTTP {response.status_code} after "
            f"{(datetime.now(UTC) - began).total_seconds():.0f} s")
        if response.status_code != 200:
            hint = (f": the {who} may hold no role the airlock or its space lists, or {self.client} be no caller of "
                    "it" if response.status_code == 403 else "")
            raise Failed(f"{b.airlock}'s chat answered HTTP {response.status_code} {short(response.text, 300)}{hint}")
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

    async def lines(self, http: httpx2.AsyncClient, v: Version, **filters: str) -> list[dict]:
        """The summaries of the airlock's lines since the run's start that match the filters, every page."""
        found, cursor = [], None
        while True:
            params = {"space": v.space, "airlock": v.airlock, "from": self.start, "limit": "200", **filters}
            if cursor:
                params["cursor"] = cursor
            response = await http.get(f"{self.args.api}/v1/audit/events", params=params,
                                      headers=await self.bearer(http, "auditor"))
            page = response.json() if response.status_code == 200 else None
            if not isinstance(page, dict) or not isinstance(page.get("events"), list):
                raise Failed(f"the audit list answered HTTP {response.status_code}: {short(response.text, 300)}")
            found += page["events"]
            cursor = page.get("next_cursor")
            if not cursor:
                return found

    async def line(self, http: httpx2.AsyncClient, summary: dict) -> dict:
        response = await http.get(f"{self.args.api}/v1/audit/events/{summary['id']}",
                                  headers=await self.bearer(http, "auditor"))
        if response.status_code != 200:
            raise Failed(f"HTTP {response.status_code} for audit line {summary['id']}: {short(response.text, 300)}")
        log(f"audit line {summary['id']}: {short(response.json(), 2500)}")
        return response.json()["event"]

    async def awaited(self, http: httpx2.AsyncClient, v: Version, what: str, match, count: int = 1,
                      **filters: str) -> list[dict]:
        """The airlock's line summaries that match, once ``count`` of them are there and a few seconds more have
        brought no other: a pod hands its lines to the backend after it answers."""
        found: list[dict] = []
        for _ in range(60):
            found = [s for s in await self.lines(http, v, **filters) if match(s)]
            if len(found) >= count:
                break
            await asyncio.sleep(1)
        if len(found) < count:
            raise Failed(f"{len(found)} {what} of {v.path} since {self.start} after 60 s, not {count}")
        await asyncio.sleep(3)
        found = [s for s in await self.lines(http, v, **filters) if match(s)]
        log(f"{what} of {v.path}: {short(found, 2000)}")
        return found

    async def exchange_line(self, http: httpx2.AsyncClient, b: Version, who: str, since: datetime) -> dict:
        """The exchange line of the ask that began at ``since``: the user's one at that version from then on (each ask
        waits for the one before it, so the pod's clock may lag this machine's by a second or two)."""
        after = since - timedelta(seconds=2)
        found = await self.awaited(
            http, b, f"exchange lines of {self.users[who][0]} since {since:%H:%M:%S}",
            lambda s: s.get("event") == "exchange" and s.get("version") == b.name and instant(s["ts"]) >= after,
            user=self.users[who][0])
        if len(found) != 1:
            raise Failed(f"one ask, {len(found)} exchange lines of {self.users[who][0]} at {b.path} since "
                         f"{since:%H:%M:%S}")
        line = await self.line(http, found[0])
        if line.get("text") != "sealed":
            raise Failed(f"the line's text is {line.get('text')!r}, not sealed: the install must seal")
        return line

    # The lending Secrets, read through kubectl: the secret itself never leaves this method, only its hash.
    async def secret_files(self, v: Version) -> dict:
        """What the version's lending Secret says: by lending airlock, what borrowed.json names (version, url, tools,
        the secret's SHA-256), and by borrowing airlock, what lent.json names (tools, the hash it holds)."""
        try:
            text = await self.kube.run("get", "secret", v.lending_secret, "-o", "json", "--ignore-not-found",
                                       quiet=True)
        except Failed as failure:
            raise Failed(f"the lending Secret {v.lending_secret} could not be read: {failure}") from None
        if not text.strip():
            return {"borrowed": {}, "lent": {}}
        try:
            data = json.loads(text).get("data") or {}
            borrowed = json.loads(base64.b64decode(data.get("borrowed.json") or "e30="))
            lent = json.loads(base64.b64decode(data.get("lent.json") or "e30="))
        except (ValueError, TypeError):
            # Its content is never shown: it holds the secrets
            raise Failed(f"the lending Secret {v.lending_secret} holds no readable borrowed.json and "
                         "lent.json") from None
        named: dict = {"borrowed": {}, "lent": {}}
        for entry in borrowed.get("from") or [] if isinstance(borrowed, dict) else []:
            if isinstance(entry, dict) and isinstance(entry.get("secret"), str):
                named["borrowed"][entry.get("airlock")] = {
                    "space": entry.get("space"), "version": entry.get("version"), "url": entry.get("url"),
                    "tools": entry.get("tools"),
                    "hash": hashlib.sha256(entry["secret"].encode("ascii", "replace")).hexdigest()}
        for entry in lent.get("to") or [] if isinstance(lent, dict) else []:
            if isinstance(entry, dict):
                named["lent"][entry.get("airlock")] = {"space": entry.get("space"), "tools": entry.get("tools"),
                                                       "hash": entry.get("secretSha256")}
        return named

    async def view(self) -> dict:
        """The four lending Secrets, by airlock (kubectl get secret, one a version, not logged one by one)."""
        return {v.airlock: await self.secret_files(v) for v in (*self.borrowers, *self.lenders)}

    def unsettled(self, view: dict, lenders: list[Version]) -> list[str]:
        """The lendings the Secrets do not yet agree on: the borrowing version's names the lending version at its
        address with the tool, and the lending version's names the borrowing airlock with the tool and the hash of
        that same secret."""
        left = []
        for l in lenders:
            for b in self.borrowers:
                taken = view[b.airlock]["borrowed"].get(l.airlock) or {}
                given = view[l.airlock]["lent"].get(b.airlock) or {}
                if not ((taken.get("space"), taken.get("version"), taken.get("url")) == (l.space, l.name, l.url)
                        and l.tool in (taken.get("tools") or []) and given.get("space") == b.space
                        and l.tool in (given.get("tools") or []) and given.get("hash") == taken.get("hash")):
                    left.append(f"{l.airlock} to {b.airlock}")
        return left

    def unwithdrawn(self, view: dict, l: Version) -> list[str]:
        """The Secrets that still name a withdrawn lending, on either side."""
        return ([f"{b.airlock}'s names {l.airlock}" for b in self.borrowers if l.airlock in view[b.airlock]["borrowed"]]
                + [f"{l.airlock}'s names {b.airlock}" for b in self.borrowers if b.airlock in view[l.airlock]["lent"]])

    async def standing(self, lenders: list[Version]) -> list[Version]:
        """The lenders whose Airlock no longer lends their tool to both borrowing airlocks from their version."""
        dropped = []
        for l in lenders:
            airlock = await self.kube.resource("airlocks", l.airlock, quiet=True)
            if not all(lends(airlock, l, b, l.tool) for b in self.borrowers):
                dropped.append(l)
        return dropped

    async def settle(self, lenders: list[Version]) -> float:
        """Waits until the Secrets agree on each lending, then the kubelet's time, then checks nothing changed
        meanwhile; Dropped when a lending went from its Airlock. The seconds it took."""
        started = time.monotonic()
        standing = [(l, b, l.tool) for l in lenders for b in self.borrowers]
        for _ in range(ATTEMPTS):
            await self.lendings.wait_for(
                self.view, lambda view: self.unsettled(view, lenders), standing=standing, every=2,
                failure=lambda left: f"after {REFRESH} s the lending Secrets do not agree on the lending of {left}: "
                                     "the lending Airlocks' problems below say why")
            before = await self.view()
            await asyncio.sleep(KUBELET)
            if await self.standing(lenders):
                raise Dropped("a lending went from its Airlock while the pods read it: the backend's resync")
            if await self.view() == before:
                return time.monotonic() - started
            log("the lending Secrets changed while the pods read them: waited for again")
        raise Failed(f"the lending Secrets kept changing over {ATTEMPTS} waits of {KUBELET} s")

    async def write(self, lenders: list[Version]) -> str:
        """Lends each lender's tool to both borrowing airlocks, reads each patch back, and waits until the pods read
        them; written again when a resync drops one meanwhile. Says what it did, for the step's line."""
        done = []
        for _ in range(ATTEMPTS):
            try:
                for l in lenders:
                    airlock = await self.kube.resource("airlocks", l.airlock)
                    if all(lends_exactly(airlock, l, b, l.tool) for b in self.borrowers):
                        continue
                    for b in self.borrowers:
                        if entry_for(airlock, b) is not None and (l.airlock, b.airlock) not in self.replaced:
                            self.replaced[(l.airlock, b.airlock)] = described_lending(airlock, b)
                    await self.lendings.lend(l, self.borrowers, l.tool)
                    done.append(f"{l.airlock} written and read back")
                took = await self.settle(lenders)
                return (f"{'; '.join(done) or 'lent so already'}; the Secrets agree and the kubelet had {KUBELET} s, "
                        f"{took:.0f} s in all")
            except Dropped as dropped:
                log(f"{dropped}: written again")
                done.append("dropped meanwhile by a resync")
        raise Failed(f"a resync of the backend dropped a lending {ATTEMPTS} times while the run waited for it")

    async def ensure_lent(self, lenders: list[Version]) -> str:
        """Writes again, and waits for, each lending a resync dropped; what it did, for the step's line."""
        dropped = await self.standing(lenders)
        if not dropped:
            return ""
        names = " and ".join(b.airlock for b in self.borrowers)
        lost = (f"{', '.join(l.airlock for l in dropped)} no longer lend to {names}: on an install with the backend, "
                "its resync writes each Airlock whole and drops a lending written by hand (AISOLATE_CLUSTER_RESYNC, "
                "five minutes by default)")
        if not self.args.lend:
            raise Failed(f"{lost}; rerun with --lend")
        log(f"{lost}: written again")
        self.relent += 1
        return f"; lent again first, a resync having dropped it: {await self.write(dropped)}"

    async def snapshot(self) -> tuple:
        """The lenders whose lending is gone from their Airlock, and the four lending Secrets."""
        found = tuple(l.airlock for l in await self.standing(self.lenders)), await self.view()
        said = f"dropped from {', '.join(found[0])}" if found[0] else "standing"
        log(f"the lendings read (Airlocks and Secrets): {said}")
        return found

    async def lent(self, ask):
        """An ask that needs the four lendings standing throughout: made between two readings of them, and made again,
        the lendings written again first, when a resync came in between. The ask's result, and what was done first."""
        again = ""
        for _ in range(ATTEMPTS):
            again += await self.ensure_lent(self.lenders)
            before = await self.snapshot()
            if before[0]:
                continue
            result = await ask()
            if await self.snapshot() == before:
                return result, again
            log("a resync of the backend dropped a lending during the ask: written again and asked again")
        raise Failed(f"a resync of the backend disturbed {ATTEMPTS} asks in a row")

    # Step 1
    async def grounded(self, b: Version, l: Version) -> str:
        p, tries, again = self.pairing(b, l), [], ""
        for n in range(1, ASKS + 1):
            asked, first = await self.lent(lambda: self.ask(b, "person", l.question, stream=True))
            again += first
            events = asked.events
            calls = [e for e in events if e.get("type") == "tool_call" and e.get("tool") == l.borrowed]
            evidence = {e.get("call_id"): e for e in events
                        if e.get("type") == "evidence" and e.get("tool") == l.borrowed}
            done = next((e for e in events if e.get("type") == "done"), {})
            sources = cited(done)
            used = [(i, c) for i, c in enumerate(calls) if (evidence.get(c.get("id")) or {}).get("id") in sources]
            if used:
                index, call = used[0]
                ev = evidence[call["id"]]
                rows = ev.get("row_count")
                if not isinstance(rows, int) or isinstance(rows, bool) or rows <= 0:
                    raise Failed(f"the evidence {ev.get('id')} of {l.borrowed} counts {rows!r} rows: the person's "
                                 "e-mail must be that of a row the tool reads")
                p.began, p.args, p.calls, p.index, p.evidence, p.rows = (asked.began, call.get("args") or {},
                                                                        len(calls), index, ev["id"], rows)
                figures = [f.get("id") for f in done.get("figures") or [] if ev["id"] in cited({"figures": [f]})]
                tables = [t.get("id") for t in done.get("tables") or [] if ev["id"] in cited({"tables": [t]})]
                return (f"ask {n}: tool_call {call.get('id')} {l.borrowed} {json.dumps(p.args, ensure_ascii=False)}, "
                        f"evidence {ev['id']} of {l.borrowed} ({rows} rows, {ev.get('entity')}), the done frame's "
                        f"{', '.join(figures + tables)} sourced from it: "
                        f"{json.dumps(done.get('answer'), ensure_ascii=False)}"
                        + (f"; asks before: {' | '.join(tries)}" if tries else "") + again)
            why = ("no tool_call named it" if not calls else "no evidence frame of the call named it"
                   if not any(c.get("id") in evidence for c in calls) else "the answer cited no figure or table of it")
            tries.append(f"{n}: {why}")
            log(f"ask {n}: {why}")
        raise Failed(f"{ASKS} asks, and in none did the model call {l.borrowed} and cite its rows: {' | '.join(tries)}")

    # Step 2
    async def joined(self, b: Version, l: Version) -> str:
        p = self.pairing(b, l)
        if p.began is None:
            raise Failed("step 1 found no call")
        async with httpx2.AsyncClient(timeout=60) as http:
            line = await self.exchange_line(http, b, "person", p.began)
            entries = [t for t in line.get("tools") or [] if isinstance(t, dict) and t.get("name") == l.borrowed]
            if len(entries) != p.calls:
                raise Failed(f"the stream named {p.calls} calls of {l.borrowed}, the line holds {len(entries)} entries "
                             f"of it: {short(line.get('tools'), 1500)}")
            entry = entries[p.index]
            lender = {"space": l.space, "airlock": l.airlock, "version": l.name}
            if entry.get("lender") != lender:
                raise Failed(f"the call's entry names lender {entry.get('lender')!r}, not {lender}")
            if list(entry)[:2] != ["name", "lender"]:
                log(f"the entry's keys, as the backend keeps them (sorted, docs/audit.md, Storage): {list(entry)}")
            if entry.get("error") is not None or entry.get("rows") != p.rows:
                raise Failed(f"the entry records rows {entry.get('rows')!r} and error {entry.get('error')!r}; the "
                             f"evidence counted {p.rows} rows")
            if "args" in entry:
                raise Failed(f"the entry holds its arguments in clear: {short(entry)}")
            if not HASH.match(entry.get("rows_hash") or ""):
                raise Failed(f"the entry's rows_hash is {entry.get('rows_hash')!r}, not 64 hex digits")
            p.rows_hash = entry["rows_hash"]
            trace = line.get("trace_id")
            if not isinstance(trace, str) or not trace:
                raise Failed(f"the exchange line has trace_id {trace!r}")
            reached = sorted(t.get("rows_hash") for t in entries if t.get("error") is None)
            calls = await self.awaited(http, l, f"tool_call lines of trace {trace}",
                                       lambda s: s.get("event") == "tool_call", count=len(reached), trace_id=trace)
            hashes, ids = [], []
            for summary in calls:
                lent = await self.line(http, summary)
                tools = lent.get("tools")
                if not isinstance(tools, list) or len(tools) != 1 or not isinstance(tools[0], dict):
                    raise Failed(f"line {summary['id']} holds {short(tools)}, not one tool entry")
                if lent.get("borrower") != {"space": b.space, "airlock": b.airlock, "version": b.name}:
                    raise Failed(f"line {summary['id']} names borrower {lent.get('borrower')!r}, not {b.path}")
                if tools[0].get("name") != l.tool or "args" in tools[0] or lent.get("text") != "sealed":
                    raise Failed(f"line {summary['id']}'s entry is {short(tools[0])}, text {lent.get('text')!r}: "
                                 f"not {l.tool}, sealed, its arguments not in clear")
                if (summary.get("user") or "").lower() != self.users["person"][0].lower() or (
                        summary.get("client") != self.users["person"][1]):
                    raise Failed(f"line {summary['id']} names {summary.get('user')!r} through "
                                 f"{summary.get('client')!r}, not {self.users['person'][0]} through "
                                 f"{self.users['person'][1]}")
                if (lent.get("version"), lent.get("outcome")) != (l.name, "answered"):
                    raise Failed(f"line {summary['id']} is version {lent.get('version')!r}'s, outcome "
                                 f"{lent.get('outcome')!r}")
                hashes.append(tools[0].get("rows_hash"))
                ids.append(summary["id"])
        if sorted(hashes) != reached:
            raise Failed(f"the lent calls' lines hold rows_hash {hashes}, the exchange line's calls {reached}")
        return (f"exchange line of trace {trace}: {l.borrowed}, lender {l.path}, rows {p.rows}, rows_hash "
                f"{p.rows_hash[:12]}…, no args in clear; {l.airlock}'s tool_call line{'s' if len(ids) > 1 else ''} "
                f"{', '.join(map(str, ids))} of that trace: {l.tool}, borrower {b.path}, "
                f"{self.users['person'][0]} through {self.users['person'][1]}, sealed, the same rows_hash")

    # Step 3
    async def door_rows(self, b: Version, l: Version) -> str:
        p = self.pairing(b, l)
        if not p.rows_hash:
            raise Failed("step 2 found no rows_hash")
        async with httpx2.AsyncClient(timeout=60) as auth:
            headers = await self.bearer(auth, "tool_caller")
        began = datetime.now(UTC)
        async with (httpx2.AsyncClient(timeout=60, headers=headers) as http,
                    Client(streamable_http_client(self.endpoint(l, "mcp"), http_client=http)) as client):
            result = await client.call_tool(l.tool, p.args)
        texts = [getattr(block, "text", None) for block in result.content]
        log(f"tools/call {l.tool} {short(p.args)} at {l.path}'s door: isError {result.is_error}")
        if result.is_error or len(texts) != 1 or not isinstance(texts[0], str):
            raise Failed(f"the door answered isError {result.is_error} with {len(texts)} content blocks")
        try:
            rows = json.loads(texts[0]).get("row_count")
        except (ValueError, AttributeError):
            raise Failed("the door's text is no JSON object") from None
        if rows != p.rows:
            raise Failed(f"the door's call returned {rows!r} rows, the borrowed call {p.rows}")
        after = began - timedelta(seconds=2)
        async with httpx2.AsyncClient(timeout=60) as http:
            found = await self.awaited(
                http, l, f"tool_call lines of {self.users['tool_caller'][0]} through {self.tool_caller}",
                lambda s: (s.get("event") == "tool_call" and s.get("client") == self.users["tool_caller"][1]
                           and instant(s["ts"]) >= after), user=self.users["tool_caller"][0])
            if len(found) != 1:
                raise Failed(f"one door call, {len(found)} tool_call lines through {self.tool_caller}")
            line = await self.line(http, found[0])
        tools = line.get("tools") or [{}]
        if "borrower" in line:
            raise Failed(f"the door call's line names borrower {line['borrower']!r}")
        if tools[0].get("rows_hash") != p.rows_hash:
            raise Failed(f"the door call's line has rows_hash {tools[0].get('rows_hash')!r}, the borrowed call's "
                         f"{p.rows_hash}")
        return (f"tools/call {l.tool} {json.dumps(p.args, ensure_ascii=False)} through {self.tool_caller}: {rows} "
                f"rows; line {found[0]['id']}, no borrower, rows_hash {p.rows_hash[:12]}…, the borrowed call's")

    # Step 4
    async def outsider_kept_out(self, b: Version, l: Version) -> str:
        again, lines = "", []
        async with httpx2.AsyncClient(timeout=60) as http:
            for n in range(1, OUTSIDER_ASKS + 1):
                asked, first = await self.lent(lambda: self.ask(b, "outsider", l.question, stream=True))
                again += first
                named = [e for e in asked.events if e.get("type") in ("tool_call", "tool_error")
                         and e.get("tool") in (l.borrowed, l.model_name)]
                if named:
                    raise Failed(f"ask {n}: the stream names {l.borrowed}: {short(named, 800)}")
                line = await self.exchange_line(http, b, "outsider", asked.began)
                if any(isinstance(t, dict) and t.get("name") == l.borrowed for t in line.get("tools") or []):
                    raise Failed(f"ask {n}: the outsider's exchange line holds a call of {l.borrowed}")
                if "unavailable" in line:
                    raise Failed(f"ask {n}: the outsider's exchange line has unavailable {short(line['unavailable'])}")
                lines.append(f"{line.get('trace_id', '')[:8]}… ({len(line.get('tools') or [])} calls of its own tools)")
            # A lent call would have left its line at l before b's exchange ended; a moment more for its hand-over
            await asyncio.sleep(5)
            at_lender = await self.lines(http, l, user=self.users["outsider"][0])
        if at_lender:
            raise Failed(f"{l.airlock} has {len(at_lender)} lines of {self.users['outsider'][0]} since {self.start}: "
                         f"{short(at_lender, 800)}")
        return (f"{self.users['outsider'][0]} asked {OUTSIDER_ASKS} times: no tool_call or tool_error of "
                f"{l.borrowed}; exchange lines {', '.join(lines)} without that call or unavailable; no line of the "
                f"outsider at {l.airlock}{again}")

    # Step 5
    async def door_lists_own(self, b: Version) -> str:
        async def listing() -> list[str]:
            async with httpx2.AsyncClient(timeout=60) as auth:
                headers = await self.bearer(auth, "tool_caller")
            async with (httpx2.AsyncClient(timeout=60, headers=headers) as http,
                        Client(streamable_http_client(self.endpoint(b, "mcp"), http_client=http)) as client):
                listed = await client.list_tools()
            return [tool.name for tool in listed.tools]

        # Listed while the lendings stand: a door that leaked a borrowed tool only while it is lent would list nothing
        # of it in the minutes after a resync dropped the lending, and pass for nothing
        names, again = await self.lent(listing)
        log(f"tools/list at {b.path}'s door: {names}")
        forms = {form for l in self.lenders for form in (l.borrowed, l.model_name)}
        borrowed = [n for n in names if n in forms or "/" in n or "__" in n]
        if borrowed:
            raise Failed(f"the door lists {borrowed}, borrowed tools")
        if names != b.own:
            raise Failed(f"the door lists {names}; the version's own tools, in its order, are {b.own}")
        return (f"tools/list through {self.tool_caller}, the lendings standing: {names}, its own tools; neither "
                f"{', '.join(sorted(forms))} nor any name of a borrowed tool's form{again}")

    # Step 6
    async def withdrawn(self, l: Version) -> str:
        await self.lendings.withdraw(l, self.borrowers)
        took = await self.lendings.wait_for(
            self.view, lambda view: self.unwithdrawn(view, l), every=2,
            failure=lambda left: f"after {REFRESH} s the lending Secrets still name the withdrawn lending: {left}")
        await asyncio.sleep(KUBELET)
        if self.unwithdrawn(await self.view(), l):
            raise Failed(f"the lending Secrets name {l.airlock}'s lending again: something wrote it meanwhile")
        found = []
        async with httpx2.AsyncClient(timeout=60) as http:
            for b in self.borrowers:
                asked = await self.ask(b, "person", l.question, stream=False)
                said = holds(asked, l, "not_lent")
                if not said:
                    raise Failed(f"{b.airlock}'s answer holds the tool errors {short(asked.answer.get('tool_errors'))}"
                                 f", without {{call_id: null, tool: {l.borrowed}, error: not_lent}}")
                trace = asked.answer.get("trace_id")
                summaries = await self.awaited(http, b, f"exchange lines of trace {trace}",
                                               lambda s: s.get("event") == "exchange", trace_id=trace)
                if len(summaries) != 1:
                    raise Failed(f"{len(summaries)} exchange lines of trace {trace}, not one")
                line = await self.line(http, summaries[0])
                unavailable = line.get("unavailable")
                if {"name": l.borrowed, "error": "not_lent"} not in (unavailable or []):
                    raise Failed(f"{b.airlock}'s line of trace {trace} has unavailable {short(unavailable)}, without "
                                 f"{l.borrowed} not_lent")
                found.append(f"{b.airlock}'s answer holds {said}, its line's unavailable {json.dumps(unavailable)}")
        return (f"both entries removed from {l.airlock}'s spec.lending and read back; the Secrets named it no more "
                f"after {took:.0f} s, then {KUBELET} s for the kubelet; {'; '.join(found)}")

    # Step 7
    async def lent_again(self, l: Version) -> str:
        return f"{l.airlock} lends {l.tool} to both again: {await self.write([l])}"

    async def ready_pods(self, v: Version) -> list[str]:
        pods = (await self.kube.json("get", "pods", "-l", v.selector, "-o", "json")).get("items") or []
        return [p["metadata"]["name"] for p in pods
                if (p.get("status") or {}).get("phase") == "Running" and not p["metadata"].get("deletionTimestamp")
                and all(c.get("ready") for c in (p.get("status") or {}).get("containerStatuses") or [{}])]

    async def ready_endpoints(self, v: Version) -> int:
        slices = (await self.kube.json("get", "endpointslices", "-l", f"kubernetes.io/service-name={v.airlock_pod}",
                                       "-o", "json")).get("items") or []
        return sum(1 for s in slices for e in s.get("endpoints") or []
                   if (e.get("conditions") or {}).get("ready") is not False)

    # Step 8
    async def unreachable(self, l: Version) -> str:
        pending, found, tries, again, deleted = list(self.borrowers), [], [], "", 0
        for n in range(1, ASKS + 1):
            again += await self.ensure_lent(self.lenders)
            before = await self.snapshot()
            # Its Ready pods deleted, then asked once its Service sends nothing to a pod: a new pod, Ready again
            # before a retry, is deleted too
            for pod in await self.ready_pods(l):
                await self.kube.run("delete", "pod", pod, "--wait=false")
                deleted += 1
            for _ in range(30):
                if not await self.ready_endpoints(l):
                    break
                await asyncio.sleep(1)
            else:
                raise Failed(f"30 s after the deletion, {l.airlock_pod} still has a ready endpoint")
            answers = await asyncio.gather(*(self.ask(b, "person", l.question, stream=False) for b in pending))
            if await self.snapshot() != before:
                log("a resync of the backend dropped a lending during the asks: asked again")
                tries.append(f"{n}: disturbed by a resync")
                continue
            left = []
            for b, asked in zip(pending, answers, strict=True):
                said = holds(asked, l, "lender_unreachable")
                if not said:
                    left.append(b)
                    tries.append(f"{n}: {b.airlock}'s tool errors {json.dumps(asked.answer.get('tool_errors'))}")
                else:
                    found.append(f"{b.airlock}'s answer holds {said} (try {n})")
            pending = left
            if not pending:
                break
        # The next steps need the lending airlock back
        started = time.monotonic()
        while not await self.ready_pods(l):
            if time.monotonic() - started > 300:
                raise Failed(f"no airlock pod of {l.path} Ready 300 s after the deletion")
            await asyncio.sleep(2)
        if pending:
            raise Failed(f"{', '.join(b.airlock for b in pending)}: no answer held {{call_id: null, tool: "
                         f"{l.borrowed}, error: lender_unreachable}} in {ASKS} tries: {' | '.join(tries)}")
        return (f"{deleted} airlock pod{'s' if deleted > 1 else ''} of {l.path} deleted, each borrower asked at once "
                f"once its Service had no ready endpoint: {'; '.join(found)}"
                + (f"; tries before: {' | '.join(tries)}" if tries else "")
                + f"; its new pod Ready {time.monotonic() - started:.0f} s after the answers{again}")

    async def lend(self) -> str:
        names = " and ".join(f"{b.space}/{b.airlock}" for b in self.borrowers)
        return (f"{' and '.join(l.airlock for l in self.lenders)} each lend their tool to {names}: "
                f"{await self.write(self.lenders)}")

    async def withdraw(self) -> str:
        removed = await self.lendings.remove(self.lenders, self.borrowers)
        took = await self.lendings.wait_for(
            self.view, lambda view: [s for l in self.lenders for s in self.unwithdrawn(view, l)], every=2,
            failure=lambda left: f"after {REFRESH} s the lending Secrets still name {left}")
        return (f"the entries for {' and '.join(b.airlock for b in self.borrowers)} removed from "
                f"{removed or 'no Airlock (none held one)'} and read back; the Secrets name no lending after "
                f"{took:.0f} s")

    # The pods' own reasons for a failure are in their logs, not in what they answered: a FAIL shows them, with the
    # lending Airlocks' blocks and problems, which say why a lending does not hold.
    def diagnose(self, versions: list[Version]) -> None:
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
                    print(scrub("".join(kubectl("logs", pod, "--all-containers", "--prefix", "--tail=60"))), end="")
            for each in self.lenders:
                airlock = "".join(kubectl("get", "airlocks.aisolate.dev", each.airlock, "-o", "json"))
                try:
                    held = json.loads(airlock)
                    airlock = json.dumps({"spec.lending": lending_of(held) or None,
                                          "status.problems": (held.get("status") or {}).get("problems")})
                except ValueError:
                    pass
                print(f"--- Airlock {each.airlock}")
                print(scrub(airlock.strip()))
        # A hung API server must not hang a FAIL's diagnosis: the first call it leaves unanswered is the last made
        except subprocess.TimeoutExpired:
            print("--- kubectl gave no answer in 120 s: the diagnosis ends here")


async def step(run: Run, title: str, work, versions: list[Version]) -> None:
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


def versions_of(option: str, values: list[str] | None) -> list[Version]:
    """--lender or --borrower, given twice: java=… and python=…, Java's first."""
    found = {}
    for value in values or []:
        match = RUNTIME_PATH.match(value)
        if not match:
            raise Precondition(f"--{option} {value}: expected java=<space>/<airlock>/<version> or python=…")
        if match.group(1) in found:
            raise Precondition(f"--{option} {match.group(1)}= given twice")
        found[match.group(1)] = Version(*match.groups())
    if set(found) != {"java", "python"}:
        raise Precondition(f"--{option} must be given twice, java=… and python=…")
    return [found["java"], found["python"]]


def by_airlock(option: str, values: list[str] | None, lenders: list[Version]) -> dict[str, str]:
    found = {}
    for value in values or []:
        match = PAIR.match(value)
        if not match or not match.group(2).strip():
            raise Precondition(f"--{option} {value!r}: expected <lending airlock>=<{option}>")
        found[match.group(1)] = match.group(2).strip()
    missing = [l.airlock for l in lenders if l.airlock not in found]
    extra = [a for a in found if a not in {l.airlock for l in lenders}]
    if missing or extra:
        raise Precondition(f"--{option} must name each lending airlock once: missing {missing}, unknown {extra}")
    return found


def the_version(documents: list[dict], v: Version) -> dict:
    found = [d for d in documents if (d.get("spec") or {}).get("airlock") == v.airlock
             and (d.get("spec") or {}).get("version") == v.name]
    if len(found) != 1:
        raise Precondition(f"{len(found)} AirlockVersions of airlock {v.airlock} with version {v.name}, not one")
    return found[0]


async def prepare(args: argparse.Namespace) -> Run:
    missing = [name for name in ("E2E_PERSON_USER", "E2E_PERSON_PASSWORD", "E2E_OUTSIDER_USER", "E2E_OUTSIDER_PASSWORD",
                                 "E2E_AUDITOR_USER", "E2E_AUDITOR_PASSWORD") if not os.environ.get(name)]
    if missing:
        raise Precondition(f"set {' '.join(missing)} (see the header)")
    if not shutil.which("kubectl"):
        raise Precondition("needs kubectl on the PATH")
    lenders, borrowers = versions_of("lender", args.lender), versions_of("borrower", args.borrower)
    if len({v.airlock for v in (*lenders, *borrowers)}) != 4:
        raise Precondition("--lender and --borrower must name four airlocks: one version an airlock, and none lends to "
                           "itself")
    tools, questions = by_airlock("tool", args.tool, lenders), by_airlock("question", args.question, lenders)
    for l in lenders:
        l.tool, l.question = tools[l.airlock], questions[l.airlock]
    # The passwords leave the environment, so that no kubectl this run starts inherits them.
    run = Run(args, os.environ["E2E_PERSON_USER"], os.environ.pop("E2E_PERSON_PASSWORD"),
              os.environ["E2E_OUTSIDER_USER"], os.environ.pop("E2E_OUTSIDER_PASSWORD"),
              os.environ.get("E2E_CLIENT_ID") or "aisolate-chat",
              os.environ.get("E2E_TOOL_CALLER_CLIENT_ID") or "agents", os.environ["E2E_AUDITOR_USER"],
              os.environ.pop("E2E_AUDITOR_PASSWORD"), os.environ.get("E2E_OPERATORS_CLIENT_ID") or "aisolate-ui",
              borrowers, lenders)
    if run.client == run.tool_caller:
        raise Precondition(f"the chat's client and the tool caller are one client, {run.client}: name another")
    # Each signs in once here, so that a wrong password or client stops the run before its first step.
    async with httpx2.AsyncClient(timeout=60) as http:
        for who in ("person", "tool_caller", "outsider", "auditor"):
            try:
                claims = claims_of(await run.token(http, who))
            except (Failed, httpx2.HTTPError) as refused:
                hint = (f" (is there a client {run.tool_caller} in the users' realm? the header says how to create it)"
                        if who == "tool_caller" else "")
                raise Precondition(f"{refused}{hint}") from None
            except (IndexError, ValueError):
                raise Precondition(f"the {who}'s token is no JWT: the run reads the line's user and client from "
                                   "it") from None
            run.users[who] = (claims.get("email") or claims.get("sub") or "", claims.get("azp") or "")
    if run.users["person"][0].lower() != run.users["tool_caller"][0].lower():
        raise Precondition(f"the person's tokens through {run.client} and {run.tool_caller} carry "
                           f"{run.users['person'][0]!r} and {run.users['tool_caller'][0]!r}: one person is needed")
    if run.users["person"][0].lower() == run.users["outsider"][0].lower():
        raise Precondition(f"the person and the outsider are one user, {run.users['person'][0]}: name another")
    try:
        await cluster(run)
    except Failed as failed:
        raise Precondition(str(failed)) from None
    return run


async def cluster(run: Run) -> None:
    """What the run reads of the cluster before its first step: the Airlock resource definition, the four versions and
    their Airlocks, the lendings, the pods."""
    args = run.args
    unread = await run.lendings.read_crd(patches=args.lend or args.withdraw)
    if unread:
        run.notes.append(unread)
    documents = (await run.kube.resource("airlockversions")).get("items") or []
    for v in (*run.lenders, *run.borrowers):
        spec = the_version(documents, v).get("spec") or {}
        airlock = await run.kube.resource("airlocks", v.airlock)
        access = (airlock.get("spec") or {}).get("access") or {}
        if (airlock.get("spec") or {}).get("space") != v.space:
            raise Precondition(f"Airlock {v.airlock} is in space {(airlock.get('spec') or {}).get('space')!r}, not "
                               f"{v.space}")
        language = (spec.get("jar") or {}).get("language")
        python = v.runtime == "python"
        if spec.get("gateway") is not None or not spec.get("jar") or python != (language == "python"):
            raise Precondition(f"{v.runtime}={v.path} is no chat version with {'Python' if python else 'Java'} code "
                               f"(its spec.jar.language is {language!r})")
        if spec.get("draft") is not None:
            raise Precondition(f"{v.path} is a draft, which answers its testers alone and lends nothing")
        if run.tool_caller not in (access.get("toolCallers") or []):
            raise Precondition(f"Airlock {v.airlock}'s access.toolCallers {access.get('toolCallers')} lacks "
                               f"{run.tool_caller}: the run calls each lending version's door and lists each borrowing "
                               "version's")
        listed = [t for t in spec.get("tools") or [] if isinstance(t, str)]
        v.own = [t for t in listed if "/" not in t]
        if v in run.lenders:
            if v.tool not in v.own:
                raise Precondition(f"{v.path} lists the tools {v.own}, without {v.tool}")
            continue
        absent = [l.borrowed for l in run.lenders if l.borrowed not in listed]
        if absent:
            raise Precondition(f"{v.path} lists the tools {listed}, without {absent}: a version borrows what it lists")
    for l in run.lenders:
        airlock = await run.kube.resource("airlocks", l.airlock)
        for b in run.borrowers:
            # A lending to a borrowing airlock that the run will change or remove: said before the first step and in
            # the last line, what it lent and from which version, so that it can be put back. Steps 6 and 7 withdraw
            # it and write it again as --lend writes it, whatever the options
            changed = not lends_exactly(airlock, l, b, l.tool)
            if entry_for(airlock, b) is not None and (changed or args.withdraw):
                run.replaced[(l.airlock, b.airlock)] = described_lending(airlock, b)
        if args.lend:
            lending_patch(airlock, l, run.borrowers, l.tool)  # refuses what --lend must not overwrite
        elif not all(lends(airlock, l, b, l.tool) for b in run.borrowers):
            advice = (f"; or {run.lendings.crd_advice('could not be read and may have no spec.lending')}"
                      if run.lendings.crd_lends is None else "")
            raise Precondition(f"Airlock {l.airlock} does not lend {l.tool} to both borrowing airlocks from {l.name} "
                               f"(its spec.lending: {lending_of(airlock) or None}): pass --lend{advice}")
    if not args.lend:
        left = run.unsettled(await run.view(), run.lenders)
        if left:
            raise Precondition(f"the lending Secrets do not agree on the lending of {left}: wait a minute for the "
                               "controller, or pass --lend")
    for v in (*run.lenders, *run.borrowers):
        if not await run.ready_pods(v):
            raise Precondition(f"no Running airlock pod of {v.path} (kubectl get pods -l {v.selector})")


async def main() -> None:
    parser = argparse.ArgumentParser(description="The borrowing side end to end, in its four pairings (see the header "
                                                 "for the people, the lendings and what a run leaves behind).")
    parser.add_argument("--api", required=True, help="the backend's URL: the audit endpoint")
    parser.add_argument("--airlocks", required=True, help="the release host: the chat endpoints and the doors")
    parser.add_argument("--operators-token-url", required=True, help="where the auditor signs in")
    parser.add_argument("--users-token-url", required=True, help="where the person and the outsider sign in")
    parser.add_argument("--lender", action="append", metavar="RUNTIME=SPACE/AIRLOCK/VERSION",
                        help="a lending version, java=… and python=…, both required")
    parser.add_argument("--borrower", action="append", metavar="RUNTIME=SPACE/AIRLOCK/VERSION",
                        help="a borrowing version, java=… and python=…, both required")
    parser.add_argument("--tool", action="append", metavar="AIRLOCK=TOOL",
                        help="per lending airlock, the tool it lends and the person's call reads")
    parser.add_argument("--question", action="append", metavar="AIRLOCK=TEXT",
                        help="per lending airlock, the question that leads the model to its tool")
    parser.add_argument("--lend", action="store_true", help="write the four lendings before the first step")
    parser.add_argument("--withdraw", action="store_true", help="remove the four lendings after the last step")
    parser.add_argument("--namespace", required=True, help="the install's namespace")
    parser.add_argument("--kube-context", default="", help="the kube context of kubectl (default: current)")
    args = parser.parse_args()
    args.api, args.airlocks = args.api.rstrip("/"), args.airlocks.rstrip("/")
    try:
        run = await prepare(args)
    except Precondition as unmet:
        print(f"{sys.argv[0]}: {scrub(str(unmet))}", file=sys.stderr)
        sys.exit(2)
    # The lines' ts are in milliseconds; a whole second, taken down, holds every line of this run and of no other.
    run.start = datetime.now(UTC).replace(microsecond=0).strftime("%Y-%m-%dT%H:%M:%SZ")
    began = time.monotonic()
    print(f"the borrowing side end to end on {args.airlocks}: {run.person} asks through {run.client} and calls the "
          f"doors through {run.tool_caller}, {run.outsider} is the outsider; the audit as {run.auditor} since "
          f"{run.start}")
    for note in run.notes:
        print(scrub(f"note: {note}"))
    for lent in run.replaced.values():
        if lent:
            print(f"note: before the run, {lent}; --lend or --withdraw changes or removes it")
    everyone = [*run.lenders, *run.borrowers]
    try:
        if args.lend:
            await step(run, f"lend: {' and '.join(l.path for l in run.lenders)} each lend their tool to "
                            f"{' and '.join(b.path for b in run.borrowers)}; the Secrets agree", run.lend, everyone)
        for b in run.borrowers:
            for l in run.lenders:
                at = f"{b.runtime} {b.airlock} borrowing from {l.runtime} {l.airlock}"
                await step(run, f"{at} 1. the person's streamed answer cites the rows of {l.borrowed}",
                           lambda b=b, l=l: run.grounded(b, l), [b, l])
                await step(run, f"{at} 2. the exchange line's call names lender {l.path} with rows_hash H; "
                                f"{l.airlock}'s tool_call line of the same trace names borrower {b.path}, with H",
                           lambda b=b, l=l: run.joined(b, l), [b, l])
                await step(run, f"{at} 3. the person calls {l.tool} at {l.airlock}'s door through {run.tool_caller} "
                                "with the call's arguments: rows_hash H", lambda b=b, l=l: run.door_rows(b, l), [l])
                await step(run, f"{at} 4. the outsider, asking three times, is never offered {l.borrowed}, and "
                                f"{l.airlock} has no line of theirs", lambda b=b, l=l: run.outsider_kept_out(b, l),
                           [b, l])
            await step(run, f"{b.runtime} {b.airlock} 5. its door's tools/list names no borrowed tool",
                       lambda b=b: run.door_lists_own(b), [b])
        for l in run.lenders:
            at = f"{l.runtime} {l.airlock}"
            await step(run, f"{at} 6. withdrawn from both borrowers: each answer holds {{call_id: null, tool: "
                            f"{l.borrowed}, error: not_lent}} and its line's unavailable names it",
                       lambda l=l: run.withdrawn(l), [l, *run.borrowers])
            await step(run, f"{at} 7. lent to both again", lambda l=l: run.lent_again(l), [l, *run.borrowers])
            await step(run, f"{at} 8. its airlock pod deleted: each borrower asked at once holds lender_unreachable "
                            f"for {l.borrowed}", lambda l=l: run.unreachable(l), [l, *run.borrowers])
        if args.withdraw:
            await step(run, f"withdraw: neither lender lends to {' or '.join(b.airlock for b in run.borrowers)}; the "
                            "Secrets name no lending", run.withdraw, everyone)
    except Stop:
        # A failed run leaves its lendings as it says: withdrawn when asked, else where --lend wrote them
        if args.withdraw:
            try:
                removed = await run.lendings.remove(run.lenders, run.borrowers)
                print(f"--withdraw after the FAIL: the entries for {' and '.join(b.airlock for b in run.borrowers)} "
                      f"removed from {removed or 'no Airlock (none held one)'}, not waited for")
            except (Failed, ValueError, OSError, subprocess.SubprocessError) as failure:
                print(scrub(f"--withdraw after the FAIL could not remove the lendings: {failure}"))
        elif args.lend:
            print(f"left behind: the lendings --lend wrote on the Airlocks of "
                  f"{' and '.join(l.airlock for l in run.lenders)}, until a run with --withdraw or the backend's next "
                  "resync")
        for lent in run.replaced.values():
            if lent:
                print(f"before the run, {lent}: the run may have changed or removed it, to be put back by hand")
        sys.exit(1)
    lendings = {(True, True): "the four lendings written for the run and withdrawn",
                (True, False): "the four lendings still on the Airlocks, until a run with --withdraw or the backend's "
                               "next resync",
                (False, True): "the four lendings withdrawn",
                (False, False): "the lendings as they were, but that each lending airlock lends again what step 6 "
                                "withdrew"}[(args.lend, args.withdraw)]
    before = "".join(f"; before the run, {lent}, to be put back by hand" for lent in run.replaced.values() if lent)
    print(f"PASS the borrowing side end to end, four pairings ({time.monotonic() - began:.0f}s, the lendings written "
          f"again {run.relent} times after a resync); left behind: per pairing the person's exchange lines at the "
          "borrowing airlock and the lent calls' tool_call lines at the lending one, one door call's tool_call line "
          "against the person's limit at that door for a minute, and the outsider's three exchange lines; per lending "
          "version the exchange lines of its withdrawal and of its stopped pod at each borrowing airlock, and its "
          "airlock pod replaced; one conversation per ask at each borrowing airlock that keeps conversations; the "
          f"person's and the outsider's audit keys when they had none; {lendings}{before}")


if __name__ == "__main__":
    # A line at a time into a pipe too, so that a run watched through tee shows its steps as they end
    sys.stdout.reconfigure(line_buffering=True)
    asyncio.run(main())
