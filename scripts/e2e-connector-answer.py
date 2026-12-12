#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.13"
# dependencies = ["httpx2==2.16.2"]
# ///
# A connector's answer end to end, on a running install with the backend (docs/connectors.md, the design's section 12):
# a connector and its fake tool server in one space (--connector, records/archive/v1), an asking airlock with Python
# code in another (--asker, planning/workforce-cost/v1, the company-planning template's) with a governed tool of its own
# (read_budget) and a chat lender's borrowed tool (--lender, hr/hr-contracts/v1, read_contract_terms). Every write goes
# through the backend's API as a developer makes it; the lines are read as the auditor. One PASS or FAIL line a step:
#
#   1. The fake and the identity provider. The fake tool server (scripts/connector_tool_server.py) deployed with no tool
#      unmarked, its start line saying so; the four steps of docs/install.md (A connector's identity provider) applied
#      in --realm through Keycloak's admin REST API (scripts/connector_e2e.py, Keycloak.four_steps): the confidential
#      client aisolate, Standard token exchange on, its secret made here; the person's token names aisolate; the client
#      and the client scope archive-api; then an exchange asked from here answers a token whose aud is archive-api
#      alone, azp aisolate and sub the person's.
#   2. The tool server and the connector, through the backend. The connector's airlock's PUT with its form as read and
#      the tool server archive (--tool-server-url, audience archive-api, no client_id, client_secret the client's of
#      step 1): the answer names a secret_ref of the form <space>-<airlock>-ts-archive-<6> and no secret; as the admin
#      (signed in through the AIsolate UI's client aisolate-ui as a browser does, so that the token carries the
#      sign-in's auth_time) the reveal answers {"values": {"clientSecret": …}} that is the secret typed, with
#      Cache-Control no-store; the credential's events, read in the backend's database, are stored then revealed. Three
#      refusals, each a 400 whose errors are its one sentence: the PUT with the row without an audience,
#      "toolServers[0].audience is required"; the version POST naming the tool server minutes,
#      "connector.toolServer minutes is no tool server of this airlock"; and, once v1 is saved, the airlock's PUT
#      without the tool server, "toolServers archive is used by the connector v1; take the version out first". The
#      connector v1
#      (connector: {tool_server: archive}, tools search_minutes and read_minute) saved: created, or saved again when an
#      earlier run made it (no API deletes a version); its answer has no endpoint and no model; its GET's cluster_status
#      reaches Ready within five minutes, then its pods are ready at the version's current revision.
#   3. Lending. The connector's airlock's PUT lends both tools from v1 to the asker: its record gains a lent row; the
#      asker's project deployed with the archive's tools (the deploy refuses a borrowed tool not lent, so it follows the
#      lending) is the save that writes, at the chat lender, one borrower_version naming the asker's version with
#      connectors [{space, airlock}] of the connector; the asker's version answer says both archive tools lent: true,
#      outside: true (and the chat lender's lent: true, outside: false); the chat lender's lending endpoint lists the
#      asker's version with those connectors. Then the asker's pods are waited for, and the lending Secrets until they
#      agree on both lendings, then the kubelet's time.
#   4. One answer. The person asks --question, streamed, at most three times for the model's own choices (a lending
#      failure ends the step at once: scripts/lending_e2e.py, lending_failures): the model calls read_budget,
#      archive/search_minutes and archive/read_minute, each with an evidence, and the done frame holds a sourced figure
#      of read_budget's evidence, whose evidence frame says outside: false, a sourced figure of search_minutes'
#      (outside: true) and a quoted quote of read_minute's passages (outside: true). The JSON document of the same
#      question (at most three asks, for the model's own choices: an evidence of a governed and of an outside tool)
#      names each evidence's outside, true for the archive's tools alone. The asker's exchange line names each archive
#      call's lender with kind connector, data_source archive, rows or passages and a rows_hash, no arguments in clear;
#      the connector's tool_call line of the trace for each holds the same rows_hash, with borrower the asker's version,
#      tool_server archive and a description_hash; the fake's request lines, since its start, hold only tokens whose
#      aud is archive-api alone, azp aisolate and sub the person's.
#   5. A withdrawal. The connector's airlock's PUT without the asker's entry: one withdrawn row, why removed. Once the
#      lending Secrets no longer name it and the kubelet had its time, an ask's exchange line has both archive tools in
#      unavailable, not_lent, and no connector line holds its trace; the version answer says both lent: false, outside:
#      false. Lent again, and the Secrets waited for until they agree, then the kubelet's time.
#   6. A lost mark. The fake restarted with UNMARKED=read_minute: an ask's exchange line has archive/read_minute in
#      unavailable, not_lent, and no other tool: search_minutes is offered (a borrowed tool the exchange could not
#      offer is listed there, docs/audit.md). Restored without UNMARKED.
#   7. A stopped server. The fake scaled to zero: an ask's exchange line has both archive tools in unavailable, failed,
#      and no connector line holds its trace. Restored to one pod.
#   8. Nothing printed. The run's own output, the connector's log (every container of its pods, the one before a
#      restart too) and the backend's hold none of the tokens the run held nor their signatures alone, the client's
#      secret, its Basic credentials, the lending's secret or any of the passwords, nor any text of a JWT's form.
#
# With --setup the run first readies the install, through the backend's API: the realm's objects and the fake an
# earlier run left are deleted (by their mark), the connector's airlock is created when absent (roles employee, no tool
# server) and its entry for the asker removed when present, and the asker's project deployed with its own and the chat
# lender's tools alone when its version lists more or is absent; then it waits until the asker's lending Secret names
# no lending of the connector's airlock, and asks the asker --short-question, its answer not judged, until one ask is
# answered without an error, three at most: a model server on a CPU may read the version's long prompt for longer than
# the airlock's model read timeout (90 s), and keeps what it read for the asks that share it, the steps' among them.
# Without --setup, the run checks that state, but for the model, and stops (exit 2) when it does not hold.
# With --clean-up it ends by removing the connector's entry for the asker (after a FAIL too), the fake and the realm's
# objects, and waits until the asker's lending Secret no longer names the connector.
#
# What stays: no API deletes an airlock or a version, so the connector's airlock, its tool server and the Secret of its
# client's secret, and the connector v1, stay, and a run after it saves v1 again and types a new secret, which makes a
# new Secret (a stored then revealed one each run); the asker's version listing the archive's tools, which --clean-up
# leaves not lent; the records' rows; the audit lines; the credentials' events; the person's audit key when they had
# none. Its last line says so.
#
#   uv run scripts/e2e-connector-answer.py --api http://api.aisolate.example.com \
#     --airlocks http://aisolate.example.com \
#     --operators-token-url http://keycloak.aisolate.example.com/realms/aisolate/protocol/openid-connect/token \
#     --users-token-url http://keycloak.aisolate.example.com/realms/acme/protocol/openid-connect/token \
#     --ui-url http://ui.aisolate.example.com/ --project projects/company-planning --namespace aisolate \
#     --setup --clean-up
#
#   --api <url>                  the backend
#   --airlocks <url>             the release host: the asker's chat endpoint
#   --operators-token-url <url>  the operators' realm's token endpoint (the developer, the auditor, the admin)
#   --users-token-url <url>      the users' realm's token endpoint (the person)
#   --ui-url <url>               the AIsolate UI's address, a redirect URI of its client aisolate-ui: the admin signs in
#                                there as a browser does for the reveal (the code is read from the redirect, which the
#                                run never follows)
#   --connector <space>/<airlock>/<version>
#                                the connector, whose airlock the run creates; default records/archive/v1
#   --asker <space>/<airlock>/<version>
#                                the asking version, with Python code; default planning/workforce-cost/v1
#   --lender <space>/<airlock>/<version>
#                                the asker's chat lender, lending it --lender-tool; default hr/hr-contracts/v1
#   --lender-tool <tool>         default read_contract_terms
#   --project <dir>              the asker's project (aisolate create -t=company-planning, then built): its
#                                aisolate.yaml with the Airlock document and the version's, its tools on one line,
#                                listing read_budget, <lender>/<lender tool> and <connector airlock>/search_minutes and
#                                /read_minute; its code at build/aisolate/<name>.zip
#   --question <text>            step 4's: one that needs read_budget, the minutes' search and one minute's words
#   --short-question <text>      steps 5 to 7's: one that names the archive's search
#   --tool-server-url <url>      the fake's address, whose host the install maps (platform.egress.hosts); default
#                                http://connector-tool-server.<namespace>.svc:8080/mcp
#   --keycloak-service <name>    the chart's Keycloak Service, port 8080, the run's port-forward; default keycloak
#   --realm <name>               the users realm, where the exchange's client is made; default acme
#   --release <name>             the install's Helm release, whose controller's settings the run reads; default aisolate
#   --namespace <ns>, --kube-context <ctx>
#   --setup, --clean-up          see above
#
# The people, from the environment, each signing in at its realm:
#   E2E_PERSON_USER, E2E_PERSON_PASSWORD       the person, by a direct grant at the users' realm through E2E_CLIENT_ID
#                                              (default aisolate-chat): a role the three airlocks (or their spaces)
#                                              admit, such as eric@example.com with the role employee, who reads the
#                                              budgets marked all-staff
#   E2E_DEVELOPER_USER, E2E_DEVELOPER_PASSWORD a developer of the three spaces, by a direct grant at the operators'
#   E2E_AUDITOR_USER, E2E_AUDITOR_PASSWORD     realm through E2E_OPERATORS_CLIENT_ID (default aisolate-ui); the auditor
#                                              reads the audit lines and the records
#   E2E_ADMIN_USER, E2E_ADMIN_PASSWORD         the admin (aisolate-admin), through aisolate-ui as a browser signs in
#                                              (--ui-url): the reveal
# The master realm's admin password is read from the keycloak Secret through kubectl, as scripts/e2e-connector.py
# reads it. The passwords stay in this process (each is taken out of the environment before kubectl runs). The
# client's secret reaches Keycloak in a request's body and the backend in the PUT's body alone; the lending's secret is
# read from the asker's lending Secret through kubectl; none, and no token, is on a command line or printed: whatever
# the run prints goes through scrub(), and step 8 checks that it held.
#
# Preconditions: uv (which brings Python 3.13 and the pinned httpx2), kubectl with the rights to read the namespace's
# pods, Secrets, AirlockVersions and Deployments, to write the fake's ConfigMap, Deployment, Service and NetworkPolicy,
# to exec into the backend's database (the credentials' events) and to port-forward to Keycloak; the backend with this
# branch's API; the chart with platform.identity.tokenUri (0.2.32 or later) and the fake's host mapped (the run checks
# the controller's settings and names the helm command, as scripts/e2e-connector.py does); the chat lender deployed and
# lending its tool to the asker; the asker's project built; a model that calls tools; the people above.
# Exit status: 0 when every step passes, 1 at the first FAIL, 2 for a usage or precondition error.
# Checked with uvx ruff@0.17.6 check scripts/.
import argparse
import asyncio
import base64
import io
import json
import os
import re
import shutil
import subprocess
import sys
import time
import uuid
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from pathlib import Path
from urllib.parse import urlsplit

import connector_e2e
import httpx2
from connector_e2e import (
    AUDIENCE,
    CLIENT,
    FAKE,
    KEYCLOAK_SECRET,
    RUN_LABEL,
    Keycloak,
    evidence_of,
    mark_of,
    outside_wrong,
    quoted_quotes,
    signature,
    sourced_figures,
    strays,
    unavailable_of,
)
from lending_e2e import (
    HIDDEN,
    JWT,
    KUBELET,
    REFRESH,
    Asked,
    Failed,
    Kube,
    Lendings,
    Precondition,
    Stop,
    Version,
    agree,
    claims_of,
    frames,
    instant,
    lending_failures,
    log,
    parted,
    scrub,
    short,
    step,
    told,
)

SCOPES_USERS = "openid profile email aisolate"
SCOPES_OPERATORS = "openid profile email"
PATH = re.compile(r"^([a-z0-9-]+)/([a-z0-9-]+)/([a-z0-9-]+)$")
HASH = re.compile(r"^[0-9a-f]{64}$")
RUN = "connector-answer"
MARK = mark_of(RUN)
MARKED = f"Made by a connector's answer end to end (scripts/e2e-connector-answer.py), {MARK}: deleted at its end."
TOOL_SERVER = "archive"
OTHER_TOOL_SERVER = "minutes"
SEARCH, READ = "search_minutes", "read_minute"
TOOLS = [SEARCH, READ]
OWN = "read_budget"
# Asks of step 4, for the model's own choices
ASKS = 3
# An exchange's own budget is 8 minutes by default (AISOLATE_EXCHANGE_MAX_DURATION): an answer is awaited longer
ANSWER_TIMEOUT = 600
DEPLOY_TIMEOUT = 300
# How long a version's pods may take to be Ready, and the controller to report a connector Ready
READY = 600
CONNECTOR_READY = 300
# How long the run waits, once an ask's exchange line is there, for a connector line of its trace that should not be
LATE = 5
# The asks --setup makes to warm the model server with the asker's prompt
WARM_ASKS = 3
# The answer the model writes is kept short, its quote one sentence: a model on a CPU writes a few words a second, and
# each request the airlock makes to it has the airlock's model read timeout (90 s)
QUESTION = ("With read_budget, read the travel budget of Engineering. With archive__search_minutes, search the board's "
            "minutes for the word budget, and with archive__read_minute read the minutes of the meeting held on "
            "2026-11-09. In one sentence: what is the travel budget of Engineering, how many decisions did the board "
            "take at that meeting, and quote the first sentence of its minutes.")
SHORT_QUESTION = ("With archive__search_minutes, search the board's minutes for the word budget: how many decisions "
                  "did the board take at the meeting that adopted the 2027 budget?")


class Unready(Exception):
    """What the run reads before its first step failed (an answer it could not read, a call that did not reach): a
    FAIL line, exit 2."""


class Output(io.TextIOBase):
    """The run's standard output, kept as it is written, so that step 8 reads what the run printed."""

    def __init__(self, stream):
        self.stream = stream
        self.parts: list[str] = []

    def write(self, text: str) -> int:
        self.parts.append(text)
        return self.stream.write(text)

    def flush(self) -> None:
        self.stream.flush()

    def text(self) -> str:
        return "".join(self.parts)


# The project's aisolate.yaml, edited as text (as scripts/e2e-lending.py edits it): a project the CLI made writes its
# version's tools on one line, under spec:, two spaces in.
@dataclass
class Project:
    directory: Path
    airlock_doc: str
    version_doc: str
    code: Path

    @property
    def documents(self) -> str:
        return f"{self.airlock_doc.rstrip()}\n---\n{self.version_doc.strip()}\n"

    def tools(self) -> list[str]:
        value = line_of(self.version_doc, "tools").group(1)
        if not (value.startswith("[") and value.endswith("]")):
            raise Precondition(f"the version's tools are {value!r}, not a list on one line")
        return [t.strip() for t in value[1:-1].split(",") if t.strip()]

    def with_tools(self, tools: list[str]) -> str:
        match = line_of(self.version_doc, "tools")
        version = self.version_doc[:match.start()] + f"  tools: [{', '.join(tools)}]" + self.version_doc[match.end():]
        return f"{self.airlock_doc.rstrip()}\n---\n{version.strip()}\n"


def line_of(doc: str, key: str) -> re.Match:
    found = list(re.finditer(rf"^  {key}:[ \t]*(.*?)[ \t]*(#.*)?$", doc, re.MULTILINE))
    if len(found) != 1:
        raise Precondition(f"the document has {len(found)} lines '  {key}:', not one")
    return found[0]


def project_of(directory: str, airlock: str) -> Project:
    root = Path(directory).expanduser().resolve()
    try:
        text = (root / "aisolate.yaml").read_text(encoding="utf-8")
    except OSError as unread:
        raise Precondition(f"--project {directory}: {unread}") from None
    found: dict[str, str] = {}
    for doc in re.split(r"^---[ \t]*$", text, flags=re.MULTILINE):
        kind = re.search(r"^kind:\s*(\w+)\s*$", doc, re.MULTILINE)
        if kind:
            found[kind.group(1)] = doc
    if set(found) != {"Airlock", "AirlockVersion"}:
        raise Precondition(f"--project {directory}: aisolate.yaml holds {sorted(found)}, not an Airlock and a version")
    named = re.search(r"^  name:\s*(\S+)", found["Airlock"], re.MULTILINE)
    if not named or named.group(1) != airlock:
        raise Precondition(f"--project {directory}: its Airlock is {named.group(1) if named else None!r}, not "
                           f"{airlock}")
    zips = sorted((root / "build" / "aisolate").glob("*.zip"))
    if len(zips) != 1:
        raise Precondition(f"--project {directory}: {len(zips)} built Python artifacts, not one: run aisolate build "
                           "there")
    return Project(root, found["Airlock"], found["AirlockVersion"], zips[0])


def is_entry(item, v: Version) -> bool:
    return isinstance(item, dict) and (item.get("space"), item.get("airlock")) == (v.space, v.airlock)


@dataclass
class Run:
    args: argparse.Namespace
    # Kept out of the dataclass's repr, which a traceback may print
    passwords: dict = field(repr=False)
    users: dict
    connector: Version
    asker: Version
    lender: Version
    project: Project
    out: Output
    keycloak: Keycloak | None = None
    start: str = ""
    since: dict = field(default_factory=dict)
    # The person's e-mail and sub, and the developer's actor, from their tokens
    person: str = ""
    person_sub: str = ""
    actor: str = ""
    # Made or read by a step for the steps after it, and every token the run held: step 8 looks for each
    client_secret: str = field(default="", repr=False)
    client_basic: str = field(default="", repr=False)
    secret_ref: str = ""
    # The fake's pod now, whose log the steps read
    fake_pod: str = ""
    lending_secrets: list = field(default_factory=list, repr=False)
    tokens: list = field(default_factory=list, repr=False)
    kube: Kube = field(init=False)
    lendings: Lendings = field(init=False)

    def __post_init__(self) -> None:
        self.kube = Kube(self.args.namespace, self.args.kube_context)
        self.lendings = Lendings(self.kube)

    @property
    def search_tool(self) -> str:
        """The archive's tools as the asker names them, <airlock>/<tool>."""
        return f"{self.connector.airlock}/{SEARCH}"

    @property
    def read_tool(self) -> str:
        return f"{self.connector.airlock}/{READ}"

    @property
    def lent_tool(self) -> str:
        return f"{self.lender.airlock}/{self.args.lender_tool}"

    @property
    def own_tools(self) -> list[str]:
        """The asker's project's tools, but the connector's: what --setup leaves it listing."""
        return [t for t in self.project.tools() if not t.startswith(f"{self.connector.airlock}/")]

    # --- signing in and calling the backend

    async def token(self, http: httpx2.AsyncClient, who: str) -> str:
        """A fresh token of ``who``: a token lives minutes, and the run lasts longer. The admin signs in as a browser
        signs in to the AIsolate UI (connector_e2e.browser_sign_in), the others by a direct grant."""
        user, password = self.users[who], self.passwords[who]
        if who == "admin":
            token = await asyncio.to_thread(connector_e2e.browser_sign_in, self.args.operators_token_url,
                                            self.args.operators_client, self.args.ui_url, user, password)
            self.tokens.append(token)
            return token
        if who == "person":
            url, client, scope = self.args.users_token_url, self.args.client, SCOPES_USERS
        else:
            url, client, scope = self.args.operators_token_url, self.args.operators_client, SCOPES_OPERATORS
        response = await http.post(url, data={"grant_type": "password", "client_id": client, "username": user,
                                              "password": password, "scope": scope})
        try:
            token = response.json().get("access_token") if response.status_code == 200 else None
        except ValueError:
            token = None
        if not isinstance(token, str) or not token:
            raise Failed(f"{user} could not sign in through {client}: HTTP {response.status_code} "
                         f"{short(response.text, 200)}")
        HIDDEN.update((token, signature(token)))
        self.tokens.append(token)
        return token

    async def person_token(self) -> str:
        async with httpx2.AsyncClient(timeout=60) as http:
            token = await self.token(http, "person")
        sub = claims_of(token).get("sub") or ""
        if self.person_sub and sub != self.person_sub:
            raise Failed(f"the person's tokens name two subs, {self.person_sub} and {sub}")
        self.person_sub = sub
        return token

    async def call(self, method: str, path: str, who: str, timeout: float = 60, **kwargs) -> httpx2.Response:
        """One call of the backend's API as ``who``, logged with its status (never its body: a form may hold a
        secret)."""
        async with httpx2.AsyncClient(timeout=timeout) as http:
            headers = {"Authorization": f"Bearer {await self.token(http, who)}", **kwargs.pop("headers", {})}
            response = await http.request(method, f"{self.args.api}{path}", headers=headers, **kwargs)
        log(f"{method} {path} as the {who}: HTTP {response.status_code}")
        return response

    async def read(self, path: str, who: str = "developer", **params) -> dict | list:
        response = await self.call("GET", path, who, params=params)
        if response.status_code != 200:
            raise Failed(f"GET {path} as the {who} answered HTTP {response.status_code}: {short(response.text, 400)}")
        return response.json()

    @staticmethod
    def errors(response: httpx2.Response) -> list | None:
        """A 400's errors; None for any other answer."""
        if response.status_code != 400:
            return None
        try:
            return response.json().get("errors")
        except (ValueError, AttributeError):
            return None

    def refused(self, response: httpx2.Response, sentence: str, what: str) -> None:
        if self.errors(response) != [sentence]:
            raise Failed(f"{what} answered HTTP {response.status_code} {short(response.text, 800)}, not 400 with the "
                         f"errors [{sentence!r}]")

    def airlock_path(self, v: Version) -> str:
        return f"/v1/spaces/{v.space}/airlocks/{v.airlock}"

    def version_path(self, v: Version) -> str:
        return f"{self.airlock_path(v)}/versions/{v.name}"

    async def form_of(self, v: Version) -> dict:
        airlock = await self.read(self.airlock_path(v))
        form = dict(airlock.get("form") or {})
        if form.get("id") != v.airlock:
            raise Failed(f"GET {self.airlock_path(v)} has no form of airlock {v.airlock}: {short(airlock)}")
        return form

    async def put_airlock(self, v: Version, form: dict) -> httpx2.Response:
        """The airlock's PUT as its developer: the answer is logged, never the form, which may hold a typed secret."""
        response = await self.call("PUT", self.airlock_path(v), "developer", json=form)
        log(f"the PUT's answer: {short(response.text, 1500)}")
        return response

    async def put_lending(self, block: dict | None) -> httpx2.Response:
        """The connector's airlock's PUT with its form as read and the lending block replaced."""
        form = await self.form_of(self.connector)
        return await self.put_airlock(self.connector, {**form, "lending": block})

    async def block_of(self, v: Version) -> dict:
        return (await self.read(self.airlock_path(v))).get("lending") or {}

    def lending_without_asker(self, block: dict) -> dict | None:
        """The block without the asker's entry; None when it has none to remove."""
        rest = [e for e in block.get("to") or [] if not is_entry(e, self.asker)]
        if len(rest) == len(block.get("to") or []):
            return None
        return {"version": block.get("version") or self.connector.name, "to": rest}

    def lending_with_asker(self, block: dict) -> dict:
        rest = [e for e in block.get("to") or [] if not is_entry(e, self.asker)]
        return {"version": self.connector.name,
                "to": [*rest, {"space": self.asker.space, "airlock": self.asker.airlock, "tools": TOOLS}]}

    async def deploy(self, documents: str, what: str) -> dict:
        """The asker's project's code and these documents into its space, as the developer: the CLI's one call, which
        must be saved and applied to the cluster."""
        a, code = self.asker, self.project.code
        files = {"jar": (code.name, code.read_bytes(), "application/zip")}
        data = {"language": "python", "documents": documents, "variables": "{}"}
        response = await self.call("POST", f"/v1/spaces/{a.space}/deploy", "developer", timeout=DEPLOY_TIMEOUT,
                                   files=files, data=data)
        log(f"the deploy's answer: {short(response.text, 1500)}")
        if response.status_code != 200:
            raise Failed(f"the deploy of {what} answered HTTP {response.status_code}: {short(response.text, 800)}")
        answer = response.json()
        if not (answer.get("cluster") or {}).get("applied"):
            raise Failed(f"the deploy of {what} was saved but not applied to the cluster: "
                         f"{short(answer.get('cluster'))}")
        return answer

    async def events(self, v: Version, who: str = "auditor", after: int | None = None) -> list[dict]:
        """The airlock's lending record after the row ``after`` (the run's start when None), newest first."""
        after = self.since.get(v.airlock, 0) if after is None else after
        rows, before = [], None
        while True:
            page = await self.read(f"{self.airlock_path(v)}/lending/events", who,
                                   **({"before": str(before)} if before else {}))
            if not isinstance(page, list):
                raise Failed(f"the record answered no list: {short(page)}")
            fresh = [row for row in page if row.get("id", 0) > after]
            rows += fresh
            if len(fresh) < len(page) or not page:
                break
            before = page[-1]["id"]
        log(f"the record of {v.space}/{v.airlock} after row {after}: {short(rows, 3000)}")
        return rows

    async def newest_id(self, v: Version) -> int:
        page = await self.read(f"{self.airlock_path(v)}/lending/events", "auditor")
        return page[0]["id"] if page else 0

    async def version_answer(self, v: Version) -> dict:
        answer = await self.read(self.version_path(v))
        log(f"the version {v.path}: borrowed {short(answer.get('borrowed'))}, cluster_status "
            f"{short(answer.get('cluster_status'))}")
        return answer

    def borrowed_marks(self, answer: dict) -> dict:
        return {b.get("name"): (b.get("lent"), b.get("outside")) for b in answer.get("borrowed") or []
                if isinstance(b, dict)}

    # --- the audit

    async def lines(self, v: Version, **filters: str) -> list[dict]:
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

    async def awaited(self, v: Version, what: str, match, count: int = 1, **filters: str) -> list[dict]:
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
        """The asker's exchange line of one ask: the person's one at the version from the ask's start on, or the
        trace's. Sealed: the install must seal."""
        a = self.asker
        if trace:
            found = await self.awaited(a, f"exchange lines of trace {trace}", lambda s: s.get("event") == "exchange",
                                       trace_id=trace)
        else:
            after = since - timedelta(seconds=2)
            found = await self.awaited(
                a, f"exchange lines of {self.person} since {since:%H:%M:%S}",
                lambda s: s.get("event") == "exchange" and s.get("version") == a.name and instant(s["ts"]) >= after,
                user=self.person)
        if len(found) != 1:
            raise Failed(f"one ask, {len(found)} exchange lines at {a.path}: {short(found, 800)}")
        line = await self.line(found[0])
        if line.get("text") != "sealed":
            raise Failed(f"the line's text is {line.get('text')!r}, not sealed: the install must seal")
        return line

    async def no_connector_line(self, trace: str) -> None:
        """No line of the connector holds the trace, a few seconds after the asker's own line was there."""
        await asyncio.sleep(LATE)
        found = await self.lines(self.connector, trace_id=trace)
        if found:
            raise Failed(f"the connector's lines hold the trace {trace}: {short(found, 800)}")

    # --- asking

    async def ask(self, question: str, stream: bool) -> Asked:
        """One question to the asker's chat as the person, in a conversation of its own."""
        a = self.asker
        headers = {"Authorization": f"Bearer {await self.person_token()}"}
        body = {"message": question, "conversation": f"e2e-connector-{uuid.uuid4().hex}"}
        began = datetime.now(UTC)
        url = f"{self.args.airlocks}/v1/spaces/{a.space}/airlocks/{a.airlock}/versions/{a.name}/chat"
        async with httpx2.AsyncClient(timeout=ANSWER_TIMEOUT) as http:
            response = await http.post(url, json=body, headers={
                **headers, "Accept": "text/event-stream" if stream else "application/json"})
        log(f"{a.airlock} asked {question!r}: HTTP {response.status_code} after "
            f"{(datetime.now(UTC) - began).total_seconds():.0f} s")
        if response.status_code != 200:
            raise Failed(f"{a.airlock}'s chat answered HTTP {response.status_code} {short(response.text, 300)}")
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

    async def ask_line(self, question: str) -> tuple[Asked, dict]:
        """One JSON ask and its exchange line, found by the answer's trace."""
        asked = await self.ask(question, stream=False)
        trace = asked.answer.get("trace_id") or ""
        if not trace:
            raise Failed(f"the answer names no trace_id: {short(asked.answer, 600)}")
        return asked, await self.exchange_line(trace=trace)

    # --- the cluster

    async def ready(self, v: Version, roles: set[str]) -> float:
        """Waits until the controller has rendered the version as last written (its status's observedGeneration is its
        generation) and every pod of it with those roles carries that revision and is Running and Ready, no pod of an
        older one left. The seconds it took."""
        started = time.monotonic()
        selector = f"aisolate.dev/space={v.space},aisolate.dev/airlock={v.airlock},aisolate.dev/version={v.name}"
        while True:
            documents = (await self.kube.resource("airlockversions", quiet=True)).get("items") or []
            airlocks = {a["metadata"]["name"]: a for a in (await self.kube.resource("airlocks", quiet=True)).get(
                "items") or []}
            doc = next((d for d in documents if (d.get("spec") or {}).get("airlock") == v.airlock
                        and (d.get("spec") or {}).get("version") == v.name
                        and ((airlocks.get(v.airlock) or {}).get("spec") or {}).get("space") == v.space), {})
            status = doc.get("status") or {}
            revision = status.get("revision")
            rendered = bool(revision) and status.get("observedGeneration") == (doc.get("metadata") or {}).get(
                "generation")
            pods = (await self.kube.json("get", "pods", "-l", selector, "-o", "json", quiet=True)).get("items") or []
            held: dict = {}
            for pod in pods:
                state = pod.get("status") or {}
                ok = (state.get("phase") == "Running" and not pod["metadata"].get("deletionTimestamp")
                      and (pod["metadata"].get("annotations") or {}).get("aisolate.dev/revision") == revision
                      and all(c.get("ready") for c in state.get("containerStatuses") or [{"ready": False}]))
                held.setdefault((pod["metadata"].get("labels") or {}).get("aisolate.dev/role"), []).append(ok)
            if rendered and set(held) >= roles and all(all(oks) for oks in held.values()):
                return time.monotonic() - started
            if time.monotonic() - started > READY:
                raise Failed(f"the pods of {v.path} are not all Ready at revision {revision} after {READY} s "
                             f"(rendered: {rendered}): {short(held)}")
            await asyncio.sleep(3)

    async def view(self, versions: list[Version]) -> dict:
        return {v.path: await self.lendings.files(v) for v in versions}

    async def settle_lent(self) -> float:
        """Waits until the lending Secrets agree on the connector's lending of both tools to the asker and on the chat
        lender's, then the kubelet's time."""
        c, a, lender = self.connector, self.asker, self.lender

        def pending(view: dict) -> list[str]:
            left = [f"{c.path} {tool} to {a.airlock}" for tool in TOOLS if not agree(view, c, a, tool)]
            if not agree(view, lender, a, self.args.lender_tool):
                left.append(f"{lender.path} {self.args.lender_tool} to {a.airlock}")
            return left

        return await self.lendings.settle(
            lambda: self.view([a, c, lender]), pending,
            lambda left: f"after {REFRESH} s the lending Secrets do not agree: {left}; the Airlocks' problems say why")

    async def settle_parted(self) -> float:
        c, a = self.connector, self.asker
        return await self.lendings.settle(
            lambda: self.view([a, c]), lambda view: [] if parted(view, c, a) else [f"{c.path} and {a.airlock}"],
            lambda left: f"after {REFRESH} s the lending Secrets still name the lending of {left}")

    async def asker_parted(self) -> float:
        """Waits until the asker's lending Secret names no lending of the connector's airlock (the connector's version
        may not exist yet), then the kubelet's time."""
        c, a = self.connector, self.asker
        return await self.lendings.settle(
            lambda: self.view([a]), lambda view: [c.airlock] if c.airlock in view[a.path]["borrowed"] else [],
            lambda left: f"after {REFRESH} s the asker's lending Secret still names {left}")

    async def lending_secret(self) -> str:
        """The secret of the connector's lending to the asker, read from the asker's borrowed.json through kubectl,
        never printed: step 8 looks for it."""
        secret = await self.kube.json("get", "secret", self.asker.lending_secret, "-o", "json", quiet=True)
        try:
            document = json.loads(base64.b64decode(((secret.get("data") or {}).get("borrowed.json")) or "e30="))
        except (ValueError, TypeError):
            raise Failed(f"the Secret {self.asker.lending_secret} holds no readable borrowed.json") from None
        entry = next((e for e in document.get("from") or [] if is_entry(e, self.connector)), {})
        found = entry.get("secret")
        if not isinstance(found, str) or not found:
            raise Failed(f"the asker's borrowed.json names no lending of {self.connector.airlock}")
        HIDDEN.add(found)
        if found not in self.lending_secrets:
            self.lending_secrets.append(found)
        return found

    async def credential_events(self, secret_ref: str) -> list[str]:
        """The record of the credential, credential_events' actions in order, read in the backend's database: no
        endpoint reads it, and it never holds a value."""
        if not re.fullmatch(r"[a-z0-9-]{1,253}", secret_ref):
            raise Failed(f"the secret_ref {secret_ref!r} is no Secret's name")
        query = f"select action from credential_events where secret_ref = '{secret_ref}' order by id"
        text = await self.kube.run("exec", "deploy/db", "--", "sh", "-c",
                                   f'psql -U "$POSTGRES_USER" -d "${{POSTGRES_DB:-$POSTGRES_USER}}" -tAc "{query}"')
        return [line.strip() for line in text.splitlines() if line.strip()]

    async def connector_log(self) -> tuple[list[str], str]:
        """Every container's log of each pod of the connector, the one before a restart too."""
        c = self.connector
        selector = f"aisolate.dev/space={c.space},aisolate.dev/airlock={c.airlock}"
        pods = (await self.kube.json("get", "pods", "-l", selector, "-o", "json", quiet=True)).get("items") or []
        texts = []
        for pod in pods:
            name = pod["metadata"]["name"]
            texts.append(await self.kube.run("logs", f"pod/{name}", "--all-containers", "--tail=-1", quiet=True))
            if any(s.get("restartCount") for s in (pod.get("status") or {}).get("containerStatuses") or []):
                texts.append(await self.kube.run("logs", f"pod/{name}", "--all-containers", "--previous", "--tail=-1",
                                                 quiet=True))
        return [p["metadata"]["name"] for p in pods], "\n".join(texts)

    async def remove_fake(self) -> list[str]:
        """The fake's objects deleted, each checked to carry the run's label."""
        removed = []
        for kind in ("deployment", "service", "networkpolicy", "configmap"):
            text = await self.kube.run("get", kind, FAKE, "--ignore-not-found", "-o", "json", quiet=True)
            if not text.strip():
                continue
            if ((json.loads(text).get("metadata") or {}).get("labels") or {}).get(RUN_LABEL) != RUN:
                raise Precondition(f"{kind} {FAKE} is there and not this run's (no label {RUN_LABEL}: {RUN}): remove "
                                   "it yourself")
            await self.kube.run("delete", kind, FAKE, "--ignore-not-found", "--wait=true")
            removed.append(f"{kind} {FAKE}")
        return removed

    # --- setup and clean-up

    async def setup(self) -> str:
        c, a, done = self.connector, self.asker, []
        removed = [f"in realm {self.args.realm} the {what}" for what in await self.keycloak.remove()]
        removed += await self.remove_fake()
        if removed:
            done.append(f"removed what an earlier run left: {', '.join(removed)}")
        response = await self.call("GET", self.airlock_path(c), "developer")
        if response.status_code == 404:
            created = await self.call("POST", f"/v1/spaces/{c.space}/airlocks", "developer", json={
                "id": c.airlock, "name": "Archive", "roles": ["employee"], "callers": ["*"],
                "description": "The board's minutes, from the archive's own tool server, lent to other airlocks."})
            if created.status_code != 201:
                raise Failed(f"the create of {c.space}/{c.airlock} answered HTTP {created.status_code}: "
                             f"{short(created.text, 600)}")
            done.append(f"{c.space}/{c.airlock} created (roles employee, no tool server)")
        elif response.status_code == 200:
            rest = self.lending_without_asker(response.json().get("lending") or {})
            if rest is not None:
                answer = await self.put_lending(rest)
                if answer.status_code != 200:
                    raise Failed(f"the PUT that removes {c.airlock}'s entry answered HTTP {answer.status_code}: "
                                 f"{short(answer.text, 600)}")
                done.append(f"{c.airlock}'s entry for {a.airlock} removed")
        else:
            raise Failed(f"GET {self.airlock_path(c)} answered HTTP {response.status_code}")
        response = await self.call("GET", self.version_path(a), "developer")
        listed = (response.json().get("form") or {}).get("tools") if response.status_code == 200 else None
        if listed != self.own_tools:
            await self.deploy(self.project.with_tools(self.own_tools), f"{a.path} without the archive's tools")
            done.append(f"{a.path} deployed listing {', '.join(self.own_tools)} (it listed {listed})")
        await self.ready(a, {"airlock", "tool-server"})
        took = await self.asker_parted()
        warmed = await self.warm_model()
        return (f"{'; '.join(done) or 'nothing to do'}; {a.path}'s lending Secret names no {c.airlock}, {took:.0f} s; "
                f"{warmed}")

    async def warm_model(self) -> str:
        """The asker asked --short-question, its answer not judged, until one ask is answered without an error frame,
        WARM_ASKS at most: a model server on a CPU may read the version's prompt, its first part, for longer than the
        airlock's model read timeout (AISOLATE_MODEL_READ_TIMEOUT, 90 s), and keeps what it read for the asks that
        share it, the steps' among them. Before the run's start: its lines are none of the steps'."""
        said = []
        for n in range(1, WARM_ASKS + 1):
            began = time.monotonic()
            events = (await self.ask(self.args.short_question, stream=True)).events
            error = next((e.get("message") for e in events if e.get("type") == "error"), None)
            said.append(f"ask {n}: {'error ' + repr(error) if error else 'answered'} after "
                        f"{time.monotonic() - began:.0f} s")
            if error is None and any(e.get("type") == "done" for e in events):
                return f"the model warmed with the asker's prompt: {'; '.join(said)}"
        raise Failed(f"the asker's model answered none of {WARM_ASKS} asks: {'; '.join(said)}: a model server too slow "
                     "for the airlock's model read timeout")

    async def check_ready(self) -> None:
        """Without --setup: the state step 1 starts from, or Precondition."""
        c, a = self.connector, self.asker
        if await self.keycloak.owned(await self.keycloak.admin()):
            raise Precondition(f"the realm {self.args.realm} holds an earlier run's objects: pass --setup")
        if (await self.kube.run("get", "deployment", FAKE, "--ignore-not-found", "-o", "name", quiet=True)).strip():
            raise Precondition(f"the fake {FAKE} is there already: pass --setup")
        response = await self.call("GET", self.airlock_path(c), "developer")
        if response.status_code != 200 or self.lending_without_asker(response.json().get("lending") or {}):
            raise Precondition(f"{c.space}/{c.airlock} is absent or lends to {a.airlock}: pass --setup")
        response = await self.call("GET", self.version_path(a), "developer")
        if response.status_code != 200 or (response.json().get("form") or {}).get("tools") != self.own_tools:
            raise Precondition(f"{a.path} is absent or does not list {self.own_tools} alone: pass --setup")

    async def clean_up(self) -> str:
        c, a, done = self.connector, self.asker, []
        response = await self.call("GET", self.airlock_path(c), "developer")
        if response.status_code == 200:
            rest = self.lending_without_asker(response.json().get("lending") or {})
            if rest is not None:
                answer = await self.put_lending(rest)
                if answer.status_code != 200:
                    raise Failed(f"the PUT that removes {c.airlock}'s entry answered HTTP {answer.status_code}: "
                                 f"{short(answer.text, 600)}")
                done.append(f"{c.airlock}'s entry for {a.airlock} removed")
        done += await self.remove_fake()
        done += [f"in realm {self.args.realm} the {what}" for what in await self.keycloak.remove()]
        took = await self.lendings.wait_for(
            lambda: self.view([a]), lambda view: [c.airlock] if c.airlock in view[a.path]["borrowed"] else [],
            lambda left: f"after {REFRESH} s the asker's lending Secret still names {left}", every=2)
        return (f"{', '.join(done) or 'nothing to remove'}; {a.path}'s lending Secret names no {c.airlock} after "
                f"{took:.0f}s")

    # --- the steps

    async def identity(self) -> str:
        pod, took = await connector_e2e.deploy_fake(self.kube, RUN)
        self.fake_pod = pod
        start = await connector_e2e.fake_start(self.kube, pod)
        if start.get("unmarked") != [] or start.get("audience") != AUDIENCE:
            raise Failed(f"the fake's start line is {short(start)}: not audience {AUDIENCE} and no tool unmarked")
        steps = await self.keycloak.four_steps(self.person_token, self.users["person"])
        self.client_secret, self.client_basic = steps.secret, steps.basic
        self.tokens += [steps.person, steps.exchanged]
        said = connector_e2e.exchanged_said(steps.exchanged_claims)
        person = steps.person_claims
        return (f"the fake {FAKE} ({connector_e2e.FAKE_IMAGE.split('@')[0]}, labelled {MARK}) ready after {took:.0f}s "
                f"as {pod}, no tool unmarked; in realm {self.args.realm} the client {CLIENT} (confidential, every flow "
                f"off, standard token exchange on, its secret made here, not shown), the client and the client scope "
                f"{AUDIENCE} (a default scope of {CLIENT} alone), each marked; the person's token names aud "
                f"{connector_e2e.audiences(person)}; an exchange for {AUDIENCE} answers aud {said['aud']}, azp "
                f"{said['azp']}, sub the person's")

    async def tool_server(self) -> str:
        c = self.connector
        row = {"id": TOOL_SERVER, "url": self.args.tool_server_url, "audience": AUDIENCE, "client_id": None,
               "client_secret": self.client_secret}
        form = await self.form_of(c)
        # The first refusal: the row without its audience
        response = await self.put_airlock(c, {**form, "tool_servers": [{**row, "audience": None}]})
        self.refused(response, "toolServers[0].audience is required", "the PUT of a tool server without audience")
        # The tool server, its secret typed
        response = await self.put_airlock(c, {**form, "tool_servers": [row]})
        if response.status_code != 200:
            raise Failed(f"the PUT with the tool server answered HTTP {response.status_code}: "
                         f"{short(response.text, 800)}")
        if self.client_secret in response.text or self.client_basic in response.text:
            raise Failed("the PUT's answer holds the client's secret")
        servers = response.json().get("tool_servers") or []
        ref = (servers or [{}])[0].get("secret_ref") or ""
        wanted = {"id": TOOL_SERVER, "url": self.args.tool_server_url, "audience": AUDIENCE, "client_id": None,
                  "secret_ref": ref}
        if (len(servers) != 1 or {k: servers[0].get(k) for k in wanted} != wanted or "client_secret" in servers[0]
                or not re.fullmatch(rf"{c.space}-{c.airlock}-ts-{TOOL_SERVER}-[a-z0-9]{{6}}", ref)):
            raise Failed(f"the PUT's answer holds the tool servers {short(servers)}: not {TOOL_SERVER} with a "
                         f"secret_ref <space>-<airlock>-ts-{TOOL_SERVER}-<6> and no secret")
        self.secret_ref = ref
        # The reveal, as the admin signed in through the AIsolate UI's client
        response = await self.call("POST", f"/v1/credentials/{ref}/reveal", "admin")
        try:
            revealed = response.json() if response.status_code == 200 else None
        except ValueError:
            revealed = None
        if revealed != {"values": {"clientSecret": self.client_secret}}:
            # Never shown: the answer would hold the secret
            what = (f"HTTP {response.status_code} {short(response.text, 400)}" if response.status_code != 200 else
                    f"200 with the keys {sorted(((revealed or {}).get('values') or {}).keys())}, not the secret typed")
            raise Failed(f"the reveal of {ref} answered {what}")
        if "no-store" not in (response.headers.get("cache-control") or ""):
            raise Failed(f"the reveal answered Cache-Control {response.headers.get('cache-control')!r}, not no-store")
        actions = await self.credential_events(ref)
        if actions != ["stored", "revealed"]:
            raise Failed(f"the credential's events are {actions}, not stored then revealed")
        # The second refusal: a connector naming a tool server its airlock does not define
        version = {"version": c.name, "description": "The board's minutes, from the archive's own tool server.",
                   "tools": TOOLS, "connector": {"tool_server": TOOL_SERVER}}
        response = await self.call("POST", f"{self.airlock_path(c)}/versions", "developer",
                                   json={**version, "connector": {"tool_server": OTHER_TOOL_SERVER}})
        self.refused(response, f"connector.toolServer {OTHER_TOOL_SERVER} is no tool server of this airlock",
                     f"the POST of a connector naming {OTHER_TOOL_SERVER}")
        # The connector: created, or saved again (no API deletes a version an earlier run made)
        existing = await self.call("GET", self.version_path(c), "developer")
        if existing.status_code == 404:
            response = await self.call("POST", f"{self.airlock_path(c)}/versions", "developer", json=version)
            saved = "created" if response.status_code == 201 else ""
        else:
            response = await self.call("PUT", self.version_path(c), "developer", json=version)
            saved = "saved again (an earlier run created it)" if response.status_code == 200 else ""
        log(f"the connector's answer: {short(response.text, 1500)}")
        answer = response.json() if saved else {}
        form_saved = answer.get("form") or {}
        if (not saved or form_saved.get("connector") != {"tool_server": TOOL_SERVER} or form_saved.get("tools") != TOOLS
                or answer.get("endpoint") is not None or answer.get("main_llm") is not None):
            raise Failed(f"the connector's save answered HTTP {response.status_code} {short(response.text, 800)}: not "
                         f"saved with connector {TOOL_SERVER}, tools {TOOLS}, no endpoint and no model")
        # The third refusal: the airlock's save without the tool server its connector names
        form = await self.form_of(c)
        response = await self.put_airlock(c, {**form, "tool_servers": []})
        self.refused(response, f"toolServers {TOOL_SERVER} is used by the connector {c.name}; take the version out "
                               "first", f"the PUT without {TOOL_SERVER}")

        async def ready():
            status = (await self.version_answer(c)).get("cluster_status")
            ready.seen = status
            return status if (status or {}).get("phase") == "Ready" else None
        status, took = await connector_e2e.until(f"{c.path}'s cluster_status Ready", ready, CONNECTOR_READY, every=3)
        pods = await self.ready(c, {"airlock"})
        return (f"PUT: tool server {TOOL_SERVER} at {self.args.tool_server_url}, audience {AUDIENCE}, AIsolate's own "
                f"client, secret_ref {ref}, no secret in the answer; the admin's reveal (aisolate-ui, signed in as a "
                f"browser does) answers the secret typed, no-store; its events {', '.join(actions)}; refused in their "
                f"sentences: no audience, connector.toolServer {OTHER_TOOL_SERVER}, the PUT without {TOOL_SERVER}; "
                f"the connector {c.name} {saved}, no endpoint, no model; cluster_status {status} after {took:.0f}s, "
                f"its pod ready at its revision {pods:.0f}s later")

    async def lending(self) -> str:
        c, a, lender = self.connector, self.asker, self.lender
        before = {v.airlock: await self.newest_id(v) for v in (c, lender)}
        wanted = self.lending_with_asker(await self.block_of(c))
        response = await self.put_lending(wanted)
        if response.status_code != 200 or response.json().get("lending") != wanted:
            raise Failed(f"the PUT that lends answered HTTP {response.status_code}: {short(response.text, 800)}")
        lent = [r for r in await self.events(c, after=before[c.airlock]) if r.get("event") == "lent"]
        if (len(lent) != 1 or lent[0].get("tools") != TOOLS or lent[0].get("version") != c.name
                or lent[0].get("borrower") != {"space": a.space, "airlock": a.airlock}):
            raise Failed(f"{c.airlock}'s record holds the lent rows {short(lent)}: not one of {TOOLS} from {c.name} to "
                         f"{a.space}/{a.airlock}")
        answer = await self.deploy(self.project.documents, f"{a.path} with the archive's tools")
        connectors = [{"space": c.space, "airlock": c.airlock}]
        rows = [r for r in await self.events(lender, after=before[lender.airlock])
                if r.get("event") == "borrower_version"]
        if (len(rows) != 1 or rows[0].get("connectors") != connectors or rows[0].get("borrowing_version") != a.name
                or rows[0].get("borrower") != {"space": a.space, "airlock": a.airlock}):
            raise Failed(f"after the deploy {lender.airlock}'s record holds the borrower_version rows {short(rows)}: "
                         f"not one of {a.name} with connectors {connectors}")
        marks = self.borrowed_marks(await self.version_answer(a))
        wanted_marks = {self.lent_tool: (True, False), self.search_tool: (True, True), self.read_tool: (True, True)}
        if marks != wanted_marks:
            raise Failed(f"the asker's version answer says (lent, outside) {marks}, not {wanted_marks}")
        borrowing = [x for x in (await self.read(f"{self.airlock_path(lender)}/lending")).get("borrowers") or []
                     if is_entry(x, a)]
        versions = (borrowing or [{}])[0].get("versions") or []
        if (len(borrowing) != 1 or [(v.get("version"), v.get("connectors")) for v in versions]
                != [(a.name, connectors)]):
            raise Failed(f"{lender.airlock}'s lending endpoint lists {short(borrowing)}: not {a.name} with connectors "
                         f"{connectors}")
        pods = await self.ready(a, {"airlock", "tool-server"})
        took = await self.settle_lent()
        await self.lending_secret()
        return (f"PUT lends {', '.join(TOOLS)} from {c.name} to {a.space}/{a.airlock}: {c.airlock}'s lent row "
                f"{lent[0]['id']}; {a.path} deployed with them (revision "
                f"{(answer.get('version') or {}).get('revision')}), the save that wrote {lender.airlock}'s "
                f"borrower_version {rows[0]['id']} with connectors {c.space}/{c.airlock}; the version answer: "
                f"{self.search_tool} and {self.read_tool} lent, outside, "
                f"{self.lent_tool} lent, not outside; {lender.airlock}'s lending lists {a.name} with connectors "
                f"{c.space}/{c.airlock}; its pods Ready after {pods:.0f}s, the Secrets agree and the kubelet had "
                f"{KUBELET}s, {took:.0f}s")

    async def answer(self) -> str:
        c, a = self.connector, self.asker
        needed = [OWN, self.search_tool, self.read_tool]
        borrowed = {self.lent_tool, self.search_tool, self.read_tool}
        tries: list[str] = []
        for n in range(1, ASKS + 1):
            asked = await self.ask(self.args.question, stream=True)
            events, line = asked.events, None
            failures = lending_failures(events, None, borrowed)
            if not failures:
                line = await self.exchange_line(asked.began)
                failures = lending_failures(events, line, borrowed)
            if failures:
                raise Failed(f"ask {n}: a lending failed, which no ask again mends: {'; '.join(failures)}")
            calls = {e.get("id"): e for e in events if e.get("type") == "tool_call"}
            errors = {e.get("call_id") for e in events if e.get("type") == "tool_error"}
            done = next((e for e in events if e.get("type") == "done"), {})
            why = ""
            for tool in needed:
                made = [i for i, call in calls.items() if call.get("tool") == tool]
                if not made:
                    why = f"no call of {tool}"
                    break
                if not evidence_of(events, tool):
                    if not all(i in errors for i in made):
                        raise Failed(f"ask {n}: the calls of {tool} gave no evidence: {short(told(events), 1500)}")
                    why = f"its calls of {tool} failed on the arguments it chose"
                    break
            ids = {tool: [e.get("id") for e in evidence_of(events, tool)] for tool in needed}
            if not why:
                if not sourced_figures(done, ids[OWN]):
                    why = f"no sourced figure of {OWN}'s evidence"
                elif not sourced_figures(done, ids[self.search_tool]):
                    why = f"no sourced figure of {self.search_tool}'s evidence"
                elif not quoted_quotes(done, ids[self.read_tool]):
                    why = f"no quoted quote of {self.read_tool}'s passages"
            if not why:
                break
            called = ", ".join(str(x.get("tool")) for x in calls.values()) or "no tool"
            tries.append(f"ask {n}: the model called {called}; {why}")
            log(tries[-1])
        else:
            raise Failed(f"{ASKS} asks, and in none did the answer hold what the step needs: {' | '.join(tries)}")
        # Each evidence frame's outside is the lender's kind, no choice of the model's
        wrong = [f"{e.get('id')} of {e.get('tool')} outside {e.get('outside')!r}"
                 for tool in needed for e in evidence_of(events, tool) if e.get("outside") is not (tool != OWN)]
        if wrong:
            raise Failed(f"ask {n}: the evidence frames say {wrong}")
        figures = {tool: sourced_figures(done, ids[tool])[0] for tool in (OWN, self.search_tool)}
        quote = quoted_quotes(done, ids[self.read_tool])[0]
        # The exchange line's archive calls, and the connector's line of each
        trace = line.get("trace_id") or ""
        lender = {"space": c.space, "airlock": c.airlock, "version": c.name, "kind": "connector"}
        entries = [t for t in line.get("tools") or [] if isinstance(t, dict) and t.get("name") in (self.search_tool,
                                                                                                    self.read_tool)]
        bad = [t for t in entries if t.get("lender") != lender or t.get("data_source") != TOOL_SERVER
               or not HASH.match(t.get("rows_hash") or "") or "args" in t or t.get("error") is not None
               or not isinstance(t.get("rows" if t["name"] == self.search_tool else "passages"), int)]
        if {t.get("name") for t in entries} != {self.search_tool, self.read_tool} or bad:
            raise Failed(f"the exchange line of trace {trace} holds the archive's calls {short(entries, 1500)}: not "
                         f"each with lender {lender}, data_source {TOOL_SERVER}, rows or passages, a rows_hash and no "
                         "arguments in clear")
        summaries = await self.awaited(c, f"tool_call lines of trace {trace}", lambda s: s.get("event") == "tool_call",
                                       count=len(entries), trace_id=trace)
        borrower = {"space": a.space, "airlock": a.airlock, "version": a.name}
        joined = []
        for summary in summaries:
            held = await self.line(summary)
            tool = (held.get("tools") or [{}])[0]
            if (held.get("borrower") != borrower or held.get("tool_server") != TOOL_SERVER
                    or held.get("outcome") != "answered" or len(held.get("tools") or []) != 1
                    or not HASH.match(tool.get("description_hash") or "") or held.get("text") != "sealed"):
                raise Failed(f"the connector's line {summary['id']} holds borrower {held.get('borrower')}, tool_server "
                             f"{held.get('tool_server')!r}, outcome {held.get('outcome')!r}, tools "
                             f"{short(held.get('tools'), 800)}: not {borrower}, {TOOL_SERVER}, answered, one call with "
                             "a description_hash, sealed")
            joined.append((f"{c.airlock}/{tool.get('name')}", tool.get("rows_hash")))
        if sorted(joined) != sorted((t["name"], t["rows_hash"]) for t in entries):
            raise Failed(f"the connector's lines of trace {trace} hold {sorted(joined)}, the exchange line "
                         f"{sorted((t['name'], t['rows_hash']) for t in entries)}")
        requests = await connector_e2e.fake_lines(self.kube, self.fake_pod)
        stray = strays(requests, AUDIENCE, CLIENT, self.person_sub)
        if stray or not {r.get("tool") for r in requests if r.get("method") == "tools/call"} >= set(TOOLS):
            raise Failed(f"the fake's lines hold {len(stray)} requests that are not its own token for the person, or "
                         f"no call of each tool: {short(stray or requests, 2000)}")
        # The JSON document of the same question
        kinds, document_tries = {}, []
        for m in range(1, ASKS + 1):
            asked = await self.ask(self.args.question, stream=False)
            document = asked.answer
            failures = lending_failures([{"type": "tool_error", **e} for e in document.get("tool_errors") or []
                                         if isinstance(e, dict)], None, borrowed)
            if failures:
                raise Failed(f"the JSON ask {m}: a lending failed: {'; '.join(failures)}")
            evidence = [e for e in document.get("evidence") or [] if isinstance(e, dict)]
            kinds = {e.get("source"): e.get("outside") for e in evidence}
            if OWN in kinds and {self.search_tool, self.read_tool} & set(kinds):
                break
            document_tries.append(f"JSON ask {m}: evidence of {sorted(map(str, kinds)) or 'nothing'}")
            log(document_tries[-1])
        else:
            raise Failed(f"{ASKS} JSON asks, and none holds an evidence of {OWN} and of the archive: "
                         f"{' | '.join(document_tries)}")
        wrong = outside_wrong(evidence, [self.search_tool, self.read_tool])
        if wrong:
            raise Failed(f"the JSON document's evidence: {'; '.join(wrong)}")
        again = (f"; asked again for the model's choices: {' | '.join(tries + document_tries)}"
                 if tries + document_tries else "")
        return (f"ask {n}: {json.dumps(done.get('answer'), ensure_ascii=False)}: {figures[OWN]['id']} sourced from "
                f"{OWN}'s {figures[OWN]['source']['evidence']} (outside false), {figures[self.search_tool]['id']} "
                f"from {self.search_tool}'s {figures[self.search_tool]['source']['evidence']} (outside true), "
                f"{quote['id']} quoted from {self.read_tool}'s {quote['evidence']} (outside true); the JSON "
                f"document's evidence: {', '.join(f'{k} outside {str(v).lower()}' for k, v in kinds.items())}; the "
                f"exchange line of trace "
                f"{trace}: {', '.join(t['name'] for t in entries)} lent by {c.path}, kind connector, data_source "
                f"{TOOL_SERVER}; the connector's lines {', '.join(str(s['id']) for s in summaries)} hold the same "
                f"rows_hash, borrower {a.path}, tool_server {TOOL_SERVER}, a description_hash; the fake's "
                f"{len(requests)} requests each with aud [{AUDIENCE}] alone, azp {CLIENT}, the person's sub{again}")

    async def withdrawal(self) -> str:
        c, a = self.connector, self.asker
        before = await self.newest_id(c)
        rest = self.lending_without_asker(await self.block_of(c))
        if rest is None:
            raise Failed(f"{c.airlock}'s block holds no entry for {a.airlock} to withdraw")
        response = await self.put_lending(rest)
        if response.status_code != 200:
            raise Failed(f"the PUT without the entry answered HTTP {response.status_code}: {short(response.text, 800)}")
        withdrawn = [r for r in await self.events(c, after=before) if r.get("event") == "withdrawn"]
        if (len(withdrawn) != 1 or withdrawn[0].get("why") != "removed" or withdrawn[0].get("tools") != TOOLS
                or withdrawn[0].get("borrower") != {"space": a.space, "airlock": a.airlock}):
            raise Failed(f"{c.airlock}'s record holds the withdrawn rows {short(withdrawn)}: not one of {TOOLS}, why "
                         "removed")
        took = await self.settle_parted()
        _, line = await self.ask_line(self.args.short_question)
        unavailable = unavailable_of(line)
        if unavailable != {self.search_tool: "not_lent", self.read_tool: "not_lent"}:
            raise Failed(f"the exchange line's unavailable is {unavailable}, not both archive tools not_lent")
        trace = line.get("trace_id")
        await self.no_connector_line(trace)
        marks = self.borrowed_marks(await self.version_answer(a))
        if (marks.get(self.search_tool), marks.get(self.read_tool)) != ((False, False), (False, False)):
            raise Failed(f"the version answer says (lent, outside) {marks}, not both archive tools false, false")
        response = await self.put_lending(self.lending_with_asker(await self.block_of(c)))
        if response.status_code != 200:
            raise Failed(f"the PUT that lends again answered HTTP {response.status_code}: {short(response.text, 800)}")
        again = await self.settle_lent()
        await self.lending_secret()
        return (f"{c.airlock}'s PUT without the entry: withdrawn row {withdrawn[0]['id']}, why removed; the Secrets no "
                f"longer name it and the kubelet had {KUBELET}s, {took:.0f}s; the exchange line of trace {trace}: "
                f"unavailable {json.dumps(line.get('unavailable'))}, no connector line of it; the version answer: both "
                f"lent false, outside false; lent again, the Secrets agree, {again:.0f}s")

    async def lost_mark(self) -> str:
        await self.kube.run("set", "env", f"deployment/{FAKE}", f"UNMARKED={READ}")
        pod, took = await connector_e2e.fake_ready(self.kube, replacing=self.fake_pod)
        self.fake_pod = pod
        start = await connector_e2e.fake_start(self.kube, pod)
        if start.get("unmarked") != [READ]:
            raise Failed(f"the restarted fake's start line is {short(start)}, not {READ} unmarked")
        _, line = await self.ask_line(self.args.short_question)
        unavailable = unavailable_of(line)
        if unavailable != {self.read_tool: "not_lent"}:
            raise Failed(f"the exchange line's unavailable is {unavailable}, not {self.read_tool} not_lent alone")
        called = [t for t in line.get("tools") or [] if isinstance(t, dict) and t.get("name") == self.search_tool]
        if any(t.get("error") is not None for t in called):
            raise Failed(f"the exchange line's calls of {self.search_tool} hold errors: {short(called)}")
        restarted = pod
        await self.kube.run("set", "env", f"deployment/{FAKE}", "UNMARKED-")
        pod, _ = await connector_e2e.fake_ready(self.kube, replacing=restarted)
        self.fake_pod = pod
        start = await connector_e2e.fake_start(self.kube, pod)
        if start.get("unmarked") != []:
            raise Failed(f"the restored fake's start line is {short(start)}, not without UNMARKED")
        return (f"the fake restarted with UNMARKED={READ} ({restarted}, after {took:.0f}s): the exchange line of trace "
                f"{line.get('trace_id')} has unavailable {json.dumps(line.get('unavailable'))}, {self.search_tool} "
                f"offered ({len(called)} call{'s' if len(called) != 1 else ''} of it, none failed); restored without "
                f"it ({pod})")

    async def stopped(self) -> str:
        await self.kube.run("scale", f"deployment/{FAKE}", "--replicas=0")

        async def gone():
            pods = (await self.kube.json("get", "pods", "-l", f"app={FAKE}", "-o", "json", quiet=True)).get("items")
            gone.seen = [p["metadata"]["name"] for p in pods or []]
            return True if not gone.seen else None
        _, took = await connector_e2e.until("the fake's pods gone", gone, 120)
        _, line = await self.ask_line(self.args.short_question)
        unavailable = unavailable_of(line)
        if unavailable != {self.search_tool: "failed", self.read_tool: "failed"}:
            raise Failed(f"the exchange line's unavailable is {unavailable}, not both archive tools failed")
        trace = line.get("trace_id")
        await self.no_connector_line(trace)
        await self.kube.run("scale", f"deployment/{FAKE}", "--replicas=1")
        pod, back = await connector_e2e.fake_ready(self.kube)
        self.fake_pod = pod
        return (f"the fake at zero pods after {took:.0f}s: the exchange line of trace {trace} has unavailable "
                f"{json.dumps(line.get('unavailable'))}, no connector line of it; restored to one pod ({pod}, "
                f"{back:.0f}s)")

    async def nothing_printed(self) -> str:
        pods, connector = await self.connector_log()
        backend = await self.kube.run("logs", "deployment/backend", "--all-containers", "--tail=-1", quiet=True)
        held = {"one of the tokens the run held": list(self.tokens),
                "a token's signature alone": [signature(t) for t in self.tokens],
                "the client's secret": [self.client_secret], "the client's Basic credentials": [self.client_basic],
                "the lending's secret": list(self.lending_secrets),
                "a password": [p for p in self.passwords.values() if p]}
        found = {}
        for where, text in (("the run's output", self.out.text()), ("the connector's log", connector),
                            ("the backend's log", backend)):
            there = [what for what, values in held.items() if any(v and v in text for v in values)]
            if JWT.search(text):
                there.append("text of a JWT's form")
            if there:
                found[where] = there
        if found:
            # Named, never shown
            raise Failed(f"{found}")
        if not self.lending_secrets or not self.client_secret:
            raise Failed("the run held no lending's secret or no client's secret to look for")
        return (f"the run's {len(self.out.text().splitlines())} lines, the {len(connector.splitlines())} of "
                f"{', '.join(pods)} and the backend's {len(backend.splitlines())} hold none of the {len(self.tokens)} "
                f"tokens the run held nor their signatures, the client's secret, its Basic credentials, the "
                f"{len(self.lending_secrets)} lending secret{'s' if len(self.lending_secrets) != 1 else ''} or the "
                "passwords, nor any text of a JWT's form")

    # The pods' own reasons for a failure are in their logs, the backend's in its own: a FAIL shows them.
    def diagnose(self, versions: list[Version]) -> None:
        def kubectl(*words: str) -> str:
            done = subprocess.run(self.kube.command(*words), check=False, capture_output=True, text=True, timeout=120)
            return done.stdout + done.stderr

        print(f"--- the cluster at the failure (namespace {self.args.namespace})")
        try:
            for each in versions:
                selector = f"aisolate.dev/space={each.space},aisolate.dev/airlock={each.airlock}"
                print(scrub(kubectl("get", "pods", "-l", selector, "-o", "wide")), end="")
                for pod in kubectl("get", "pods", "-l", selector, "-o", "name").split():
                    print(f"--- logs {pod}")
                    print(scrub(kubectl("logs", pod, "--all-containers", "--prefix", "--tail=40")), end="")
                held = kubectl("get", "airlockversions.aisolate.dev", f"{each.airlock}-{each.name}", "-o", "json")
                try:
                    status = json.loads(held).get("status") or {}
                    held = json.dumps({k: status.get(k) for k in ("phase", "problems", "revision")})
                except ValueError:
                    pass
                print(f"--- AirlockVersion {each.airlock}-{each.name}: {scrub(held.strip())}")
            print(f"--- logs deployment/{FAKE}")
            print(scrub(kubectl("logs", f"deployment/{FAKE}", "--tail=20")), end="")
            print("--- logs deployment/backend")
            print(scrub(kubectl("logs", "deployment/backend", "--tail=60")), end="")
        except subprocess.TimeoutExpired:
            print("--- kubectl gave no answer in 120 s: the diagnosis ends here")


def version_of(value: str, option: str) -> Version:
    match = PATH.match(value or "")
    if not match:
        raise Precondition(f"{option} {value}: expected <space>/<airlock>/<version>")
    return Version("python", *match.groups())


async def prepare(args: argparse.Namespace, out: Output) -> Run:
    people = ("person", "developer", "auditor", "admin")
    missing = [f"E2E_{who.upper()}_{what}" for who in people for what in ("USER", "PASSWORD")
               if not os.environ.get(f"E2E_{who.upper()}_{what}")]
    if missing:
        raise Precondition(f"set {' '.join(missing)} (see the header)")
    if not shutil.which("kubectl"):
        raise Precondition("needs kubectl on the PATH")
    connector, asker = version_of(args.connector, "--connector"), version_of(args.asker, "--asker")
    lender = version_of(args.lender, "--lender")
    if len({v.space for v in (connector, asker, lender)}) != 3 or len({v.airlock for v in (connector, asker,
                                                                                            lender)}) != 3:
        raise Precondition("--connector, --asker and --lender must name three airlocks in three spaces")
    project = project_of(args.project, asker.airlock)
    users = {who: os.environ[f"E2E_{who.upper()}_USER"] for who in people}
    # The passwords leave the environment, so that no kubectl this run starts inherits them.
    passwords = {who: os.environ.pop(f"E2E_{who.upper()}_PASSWORD") for who in people}
    HIDDEN.update(passwords.values())
    run = Run(args, passwords, users, connector, asker, lender, project, out)
    listed = project.tools()
    wanted = [OWN, run.lent_tool, run.search_tool, run.read_tool]
    if any(tool not in listed for tool in wanted):
        raise Precondition(f"the asker's project lists {listed}: it must list {wanted}")
    async with httpx2.AsyncClient(timeout=60) as http:
        for who in people:
            try:
                claims = claims_of(await run.token(http, who))
            except (Failed, httpx2.HTTPError) as refused:
                raise Precondition(str(refused)) from None
            if who == "person":
                run.person, run.person_sub = claims.get("email") or "", claims.get("sub") or ""
            elif who == "developer":
                run.actor = claims.get("email") or claims.get("preferred_username") or ""
            elif who == "admin" and not isinstance(claims.get("auth_time"), int):
                raise Precondition("the admin's sign-in through aisolate-ui carries no auth_time: the reveal would "
                                   "refuse it")
    kube = run.kube
    # The fake's host, mapped: the controller's settings, which its pod template carries, name it
    host = urlsplit(args.tool_server_url).hostname
    controller = json.loads(await kube.run("get", "deployment", f"{args.release}-controller", "--ignore-not-found",
                                           "-o", "json", quiet=True) or "{}")
    settings = ((((controller.get("spec") or {}).get("template") or {}).get("metadata") or {}).get("annotations")
                or {}).get("aisolate.dev/settings") or ""
    if f'"[{host}]":' not in settings:
        key = "platform.egress.hosts." + host.replace(".", "\\.")
        raise Precondition(f"the install maps no host {host} (platform.egress.hosts), so the controller holds the "
                           f"connector back. Map it, then run again: helm upgrade {args.release} <the chart> -n "
                           f"{args.namespace} --reuse-values --set-json '{key}.namespaceSelector="
                           f"{{\"kubernetes.io/metadata.name\":\"{args.namespace}\"}}' --set-json "
                           f"'{key}.podSelector={{\"app\":\"{FAKE}\"}}' --set '{key}.port=8080'")
    secret = json.loads(await kube.run("get", "secret", KEYCLOAK_SECRET, "--ignore-not-found", "-o", "json",
                                       quiet=True) or "{}")
    try:
        admin_password = base64.b64decode(((secret.get("data") or {}).get("admin-password")) or "").decode()
    except ValueError:
        admin_password = ""
    if not admin_password:
        raise Precondition(f"the Secret {KEYCLOAK_SECRET} holds no admin-password: the run needs the chart's Keycloak")
    HIDDEN.add(admin_password)
    run.passwords["keycloak admin"] = admin_password
    run.keycloak = Keycloak(kube, args.keycloak_service, args.realm, admin_password, MARK, MARKED)
    await run.keycloak.start()
    try:
        await run.keycloak.owned(await run.keycloak.admin())
        for v in (connector, asker, lender):
            space = await run.read(f"/v1/spaces/{v.space}")
            if run.actor.lower() not in [d.lower() for d in space.get("developers") or []]:
                raise Precondition(f"{users['developer']} ({run.actor}) is no developer of {v.space}")
        block = await run.block_of(lender)
        entry = next((e for e in block.get("to") or [] if is_entry(e, asker)), None)
        if block.get("version") != lender.name or args.lender_tool not in ((entry or {}).get("tools") or []):
            raise Precondition(f"{lender.space}/{lender.airlock} lends {short(block)}: not {args.lender_tool} from "
                               f"{lender.name} to {asker.space}/{asker.airlock}")
        if not args.setup:
            await run.check_ready()
    except Precondition:
        await run.keycloak.stop()
        raise
    except (Failed, httpx2.HTTPError, OSError, ValueError, KeyError, TypeError) as failure:
        await run.keycloak.stop()
        raise Unready(str(failure) if isinstance(failure, Failed) else f"{type(failure).__name__}: {failure}") from None
    return run


async def main() -> None:
    parser = argparse.ArgumentParser(description="A connector's answer end to end, on an install with the backend: "
                                                 "a governed figure, an outside figure and an outside quote, then a "
                                                 "withdrawal, a lost mark and a stopped server (see the header).")
    parser.add_argument("--api", required=True, help="the backend's URL")
    parser.add_argument("--airlocks", required=True, help="the release host: the asker's chat endpoint")
    parser.add_argument("--operators-token-url", required=True, help="the operators' realm's token endpoint")
    parser.add_argument("--users-token-url", required=True, help="the users' realm's token endpoint")
    parser.add_argument("--ui-url", required=True, help="the AIsolate UI's address, a redirect URI of aisolate-ui")
    parser.add_argument("--connector", default="records/archive/v1", metavar="SPACE/AIRLOCK/VERSION",
                        help="the connector (default: records/archive/v1)")
    parser.add_argument("--asker", default="planning/workforce-cost/v1", metavar="SPACE/AIRLOCK/VERSION",
                        help="the asking version, with Python code (default: planning/workforce-cost/v1)")
    parser.add_argument("--lender", default="hr/hr-contracts/v1", metavar="SPACE/AIRLOCK/VERSION",
                        help="the asker's chat lender (default: hr/hr-contracts/v1)")
    parser.add_argument("--lender-tool", default="read_contract_terms", help="the chat lender's lent tool")
    parser.add_argument("--project", required=True, help="the asker's project, built")
    parser.add_argument("--question", default=QUESTION, help="step 4's question")
    parser.add_argument("--short-question", default=SHORT_QUESTION, help="steps 5 to 7's question")
    parser.add_argument("--tool-server-url", default="", help="the fake's address, a mapped host (default: "
                                                              "http://connector-tool-server.<namespace>.svc:8080/mcp)")
    parser.add_argument("--keycloak-service", default="keycloak", help="the chart's Keycloak Service")
    parser.add_argument("--realm", default="acme", help="the users realm (default: acme)")
    parser.add_argument("--release", default="aisolate", help="the install's Helm release (default: aisolate)")
    parser.add_argument("--namespace", required=True, help="the install's namespace")
    parser.add_argument("--kube-context", default="", help="kubectl's context (default: the current one)")
    parser.add_argument("--setup", action="store_true", help="make the install ready for step 1 first")
    parser.add_argument("--clean-up", action="store_true", help="remove the lending, the fake and the realm's objects")
    args = parser.parse_args()
    args.api, args.airlocks = args.api.rstrip("/"), args.airlocks.rstrip("/")
    args.tool_server_url = args.tool_server_url or f"http://{FAKE}.{args.namespace}.svc:8080/mcp"
    args.client = os.environ.get("E2E_CLIENT_ID") or "aisolate-chat"
    args.operators_client = os.environ.get("E2E_OPERATORS_CLIENT_ID") or "aisolate-ui"
    out = Output(sys.stdout)
    sys.stdout = out
    try:
        run = await prepare(args, out)
    except Precondition as unmet:
        print(f"{sys.argv[0]}: {scrub(str(unmet))}", file=sys.stderr)
        sys.exit(2)
    except Unready as failure:
        print(scrub(f"FAIL before the first step: {failure}"))
        sys.exit(2)
    try:
        await steps(run)
    finally:
        await run.keycloak.stop()


async def steps(run: Run) -> None:
    args, began = run.args, time.monotonic()
    c, a, lender = run.connector, run.asker, run.lender
    everyone = [c, a]
    print(f"a connector's answer end to end on {args.api}: {run.users['developer']} writes, {run.users['person']} asks "
          f"{a.path} through {args.client}, {run.users['auditor']} reads, {run.users['admin']} reveals; the connector "
          f"{c.path} at {args.tool_server_url}; the chat lender {lender.path}")
    try:
        if args.setup:
            await step(run, f"setup: {c.space}/{c.airlock} there, lending nothing to {a.airlock}; {a.path} listing "
                            f"{', '.join(run.own_tools)}; no fake and no realm objects of an earlier run", run.setup,
                       everyone)
        try:
            run.since = {v.airlock: await run.newest_id(v) for v in (c, lender)}
        except (Failed, httpx2.HTTPError, OSError, ValueError, KeyError, TypeError) as failure:
            print(scrub(f"FAIL before the first step: the records' newest rows could not be read: {failure}"))
            sys.exit(2)
        run.start = datetime.now(UTC).replace(microsecond=0).strftime("%Y-%m-%dT%H:%M:%SZ")
        print(f"the run's start: the audit from {run.start}")
        await step(run, f"1. the fake tool server deployed, no tool unmarked; the four steps in realm {args.realm}: an "
                        f"exchange answers a token for {AUDIENCE} alone", run.identity, everyone)
        await step(run, f"2. {c.space}/{c.airlock}'s tool server {TOOL_SERVER} through the backend: a secret_ref and "
                        "no secret, the admin's reveal, its events stored then revealed; three refusals in their "
                        f"sentences; the connector {c.name} saved, its cluster_status Ready", run.tool_server, everyone)
        await step(run, f"3. {c.airlock} lends {SEARCH} and {READ} to {a.space}/{a.airlock}: both lent and outside on "
                        f"the version answer; {lender.airlock}'s lending lists {a.name} with connectors "
                        f"[{c.space}/{c.airlock}], its record the borrower_version naming it", run.lending, everyone)
        await step(run, f"4. one answer: a sourced figure of {OWN} (outside false), one of {run.search_tool} "
                        f"(outside true) and a quoted quote of {run.read_tool}; the JSON document's outside; the "
                        "exchange line's lender kind connector and the connector's lines join on rows_hash; the fake "
                        "saw its own tokens",
                   run.answer, everyone)
        await step(run, "5. a withdrawal: withdrawn, removed; both archive tools unavailable not_lent, no connector "
                        "line; lent: false, outside: false; lent again", run.withdrawal, everyone)
        await step(run, f"6. a lost mark: the fake with UNMARKED={READ}: {run.read_tool} unavailable not_lent, "
                        f"{run.search_tool} offered; restored", run.lost_mark, everyone)
        await step(run, "7. a stopped server: the fake at zero pods: both archive tools unavailable failed, no "
                        "connector line; restored", run.stopped, everyone)
        await step(run, "8. nothing printed: the run's output, the connector's log and the backend's hold no token, "
                        "no client secret, no Basic credentials and no lending secret", run.nothing_printed, everyone)
        if args.clean_up:
            await step(run, f"clean-up: {c.airlock}'s entry for {a.airlock}, the fake and the realm's objects removed",
                       run.clean_up, everyone)
    except Stop:
        if args.clean_up:
            try:
                print(scrub(f"--clean-up after the FAIL: {await run.clean_up()}"))
            except (Failed, Precondition, ValueError, OSError, httpx2.HTTPError, subprocess.SubprocessError) as failure:
                print(scrub(f"--clean-up after the FAIL could not remove what the run made: {failure}"))
        sys.exit(1)
    print(f"PASS a connector's answer end to end ({time.monotonic() - began:.0f}s); left behind: {c.path} with its "
          f"tool server {TOOL_SERVER} and the Secret {run.secret_ref} (no API deletes an airlock or a version), "
          + (f"lending nothing to {a.airlock}; " if args.clean_up else f"lending to {a.airlock}; the fake {FAKE} and "
             f"in realm {args.realm} the clients {CLIENT} and {AUDIENCE} and the client scope {AUDIENCE}; ")
          + f"{a.path} listing the archive's tools; the records' rows, the audit lines and the credentials' events of "
          "the run; the person's audit key when they had none")


if __name__ == "__main__":
    # A line at a time into a pipe too, so that a run watched through tee shows its steps as they end
    sys.stdout.reconfigure(line_buffering=True)
    asyncio.run(main())
