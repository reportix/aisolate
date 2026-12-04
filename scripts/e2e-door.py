#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.13"
# dependencies = ["mcp==2.3.0", "httpx2==2.16.2"]
# ///
# The door to an airlock's tools end to end, on a running install (docs/integrate.md, An agent's own tools): for a
# Java and a Python version, each of an airlock whose access.toolCallers names the client agents, a person the airlock
# admits signs in through agents; discovery gives the version a tools_endpoint; the official MCP client (mcp 2.3.0) in
# its default mode connects there and lists the version's tools; it calls one that reads the person's rows; the audit
# trail holds one tool_call line for that call, sealed for the person, with the rules that matched and the fingerprint
# of the restrictions the version's MCP server applied; the same person through a client the airlock
# admits to its chat alone is refused with 403 and one refusal line, reason client. Then helm test proves both
# versions' MCP servers unreachable from anything but their own airlock pods. One PASS or FAIL line a step; the first
# FAIL prints the step's output and, from the cluster, the version's pods and their logs, and exits 1.
#
# Steps 4 and 5 read the audit endpoint as the auditor, filtered by the version and by the run's start (the lines'
# ts), so a line of an earlier run never counts; each count is taken once the list has stopped growing, not at first
# sight. The start is this machine's clock and ts the pods': the window assumes the two agree within a few seconds,
# as on a kind cluster on this machine; against a remote cluster, check its nodes' clocks first. The lines are sealed,
# so the install must seal (platform.audit.text: sealed, the default): a development install's clear lines fail step 4.
# What the step compares stays readable (the event, the tool's name, its rows, its rules and fingerprint, the user, the
# client, the reason), and the arguments must be absent from the line's tool entry, kept only in sealed.parts as a part
# with a nonce and a ciphertext.
#
# The run creates nothing. It leaves behind, per version, one tool_call line and one refusal line in the audit trail,
# the person's audit key when they had none (made at their first sealed line), and one call counted against the
# person's limit at that version's door for a minute (platform.tools.callsPerMinute, 30 by default: the limit counts
# admitted calls alone, and step 5's is refused before it); helm test deletes its pod when it passes. Its last line
# says so.
#
#   uv run scripts/e2e-door.py --api https://api.aisolate.example.com --airlocks https://aisolate.example.com \
#     --operators-token-url https://id.example.com/realms/aisolate/protocol/openid-connect/token \
#     --users-token-url https://id.example.com/realms/acme/protocol/openid-connect/token \
#     --java hr-space/hr-java/v1 --python hr-space/hr-python/v1 --namespace aisolate
#
#   --api <url>                  the backend: the audit endpoint
#   --airlocks <url>             the release host: discovery and the versions' endpoints, their doors among them
#   --operators-token-url <url>  the token endpoint of the operators' identity provider, where the auditor signs in
#   --users-token-url <url>      the token endpoint of the users' identity provider, where the person signs in through
#                                each of the two clients (the same URL with one provider)
#   --java <space>/<airlock>/<version>, --python <space>/<airlock>/<version>
#                                the two versions, one with Java code and one with Python code, each of an airlock
#                                whose access.toolCallers names the tool caller, whose access.callers admit the caller
#                                ("*" does), and whose roles admit the person. access.clients plays no part: the door
#                                consults it only for a machine client's token, one without an e-mail
#   --tool <name>                the tool called, one each version lists that reads the person's own rows when called
#                                with --arguments; default fetch_salary (the company-hr template's)
#   --arguments <json>           its arguments, a JSON object; default {}: the asking person's own row
#   --namespace <ns>             the install's namespace, for helm test and for the pods shown at a failure
#   --release <name>             the install's Helm release; default aisolate. Its test.toolServers must name both
#                                versions' MCP server Services, <space>-<airlock>-<version>-mcp-server: the run checks
#                                it before the first step
#   --kube-context <ctx>         the kube context of helm and kubectl; default the current one (KUBECONFIG)
#
# The people and the clients, from the environment, each signing in by a direct grant (grant_type=password):
#   E2E_PERSON_USER, E2E_PERSON_PASSWORD     the person, at the users' provider: a role both airlocks list, and the
#                                            e-mail of a row the tool reads (the company-hr template's database: an
#                                            hr.contract_terms row), so that the call returns rows
#   E2E_TOOL_CALLER_CLIENT_ID                the client the person signs in through to use the tools; default agents
#   E2E_CALLER_CLIENT_ID                     a client the airlocks admit as a caller of their chat and that is no tool
#                                            caller; default aisolate-chat, the chart's Keycloak's
#   E2E_AUDITOR_USER, E2E_AUDITOR_PASSWORD   the auditor (aisolate-auditor), at the operators' provider
#   E2E_OPERATORS_CLIENT_ID                  the client the auditor signs in through; default aisolate-ui
# Both clients of the person, and the auditor's, must allow direct grants. The passwords stay in this process: no
# command line carries them, nor any token.
#
# Where they are. The compose stack (docker/compose.yaml): realm acme has agents, the pair is the defaults with
# E2E_CALLER_CLIENT_ID=acme-chat, and eric (employee, a row of its database) is the person. The chart's Keycloak with
# demoUsers: its users' realm has aisolate-chat but no agents, so the run stops at its first sign-in ("could not sign
# in through agents: HTTP 401"); create agents there (its admin console, or its admin API as the master realm's admin)
# as docker/keycloak/realm-acme.json defines it: a public client, direct access grants on, the standard flow off, and
# the aisolate client scope among its default scopes, which puts the audience aisolate in its tokens. Its demo cast
# (jane, john) matches no row of the company-hr template's database either: create a user whose e-mail is one, such
# as eric@example.com (Eric Lindholm), with the role employee.
#
# Preconditions: uv (which brings Python 3.13 and the two pinned packages), helm and kubectl, the versions running and
# listed, and a person, two clients and an auditor as above. A version's pod makes the person's audit key at their
# first door request when they have none: a 503 "audit unavailable" there is a step's FAIL, not retried.
# Exit status: 0 when every step passes, 1 at the first FAIL, 2 for a usage or precondition error.
# Checked with uvx ruff@0.17.6 check scripts/e2e-door.py.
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
from dataclasses import dataclass, field
from datetime import UTC, datetime

import httpx2
from mcp.client import Client
from mcp.client.streamable_http import streamable_http_client

SCOPES_USERS = "openid profile email aisolate"
SCOPES_OPERATORS = "openid profile email"
PATH = re.compile(r"^([a-z0-9-]+)/([a-z0-9-]+)/([a-z0-9-]+)$")
KEY_ID = re.compile(r"^pk_[0-9a-f]{16}$")


class Failed(Exception):
    """A step's assertion that did not hold: its sentence ends the run."""


class Precondition(Exception):
    """What the run needs before its first step: exit 2."""


@dataclass
class Version:
    runtime: str
    space: str
    airlock: str
    name: str
    # Set by a step for those after it: each later step uses what discovery and the call gave, not a guess of them
    tools_endpoint: str = ""
    tools: list[str] = field(default_factory=list)
    rows: int = -1

    @property
    def path(self) -> str:
        return f"{self.space}/{self.airlock}/{self.name}"

    @property
    def mcp_server(self) -> str:
        return f"{self.space}-{self.airlock}-{self.name}-mcp-server"


# Printed only when its step fails: a PASS stays one line, a FAIL shows how it got there
LOG: list[str] = []


def log(message: str) -> None:
    LOG.append(f"{datetime.now(UTC):%H:%M:%S} {message}")


def short(value, limit: int = 400) -> str:
    text = value if isinstance(value, str) else json.dumps(value, separators=(",", ":"), ensure_ascii=False)
    return text if len(text) <= limit else text[:limit] + "…"


@dataclass
class Run:
    args: argparse.Namespace
    person: str
    person_password: str
    tool_caller: str
    caller: str
    auditor: str
    auditor_password: str
    operators_client: str
    arguments: dict
    versions: list[Version]
    start: str = ""
    email: str = ""

    # Fresh for each use: a token lives minutes, and the run may last longer.
    async def token(self, http: httpx2.AsyncClient, who: str) -> str:
        if who == "auditor":
            url, client, user, password, scope = (self.args.operators_token_url, self.operators_client, self.auditor,
                                                  self.auditor_password, SCOPES_OPERATORS)
        else:
            url, client, user, password, scope = (self.args.users_token_url, who, self.person, self.person_password,
                                                  SCOPES_USERS)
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
        return token

    async def bearer(self, http: httpx2.AsyncClient, who: str) -> dict[str, str]:
        return {"Authorization": f"Bearer {await self.token(http, who)}"}

    async def listed(self, http: httpx2.AsyncClient, who: str, version: Version) -> dict | None:
        """The version as discovery lists it to the person through that client; None when it lists no such version.
        A read that failed is never an answer: it fails the step."""
        response = await http.get(f"{self.args.airlocks}/v1/airlocks", headers=await self.bearer(http, who))
        if response.status_code != 200 or not isinstance(response.json(), list):
            raise Failed(f"discovery answered HTTP {response.status_code}: {short(response.text, 300)}")
        for airlock in response.json():
            if airlock.get("space") == version.space and airlock.get("id") == version.airlock:
                log(f"GET /v1/airlocks through {who}: {short(airlock, 800)}")
                for listed in airlock.get("versions") or []:
                    if listed.get("version") == version.name:
                        return listed
        return None

    async def lines(self, http: httpx2.AsyncClient, version: Version, event: str) -> list[dict]:
        """The summaries of the version's lines of that event since the run's start, every page."""
        found, cursor = [], None
        while True:
            params = {"space": version.space, "airlock": version.airlock, "version": version.name,
                      "from": self.start, "limit": "200"}
            if cursor:
                params["cursor"] = cursor
            response = await http.get(f"{self.args.api}/v1/audit/events", params=params,
                                      headers=await self.bearer(http, "auditor"))
            page = response.json() if response.status_code == 200 else None
            if not isinstance(page, dict) or not isinstance(page.get("events"), list):
                raise Failed(f"the audit list answered HTTP {response.status_code}: {short(response.text, 300)}")
            found += [line for line in page["events"] if line.get("event") == event]
            cursor = page.get("next_cursor")
            if not cursor:
                return found

    async def settled(self, http: httpx2.AsyncClient, version: Version, event: str) -> list[dict]:
        """The version's lines of that event since the start, once there is one and the list has stopped growing: the
        pod hands its lines to the backend after it answers, so the first is waited for, and a second, which would be
        one too many, is given time to arrive."""
        found: list[dict] = []
        for _ in range(30):
            found = await self.lines(http, version, event)
            if found:
                break
            await asyncio.sleep(2)
        if not found:
            raise Failed(f"no {event} line of {version.path} since {self.start} after 60 s")
        await asyncio.sleep(5)
        found = await self.lines(http, version, event)
        log(f"{event} lines of {version.path} since {self.start}: {short(found, 1500)}")
        return found

    async def line(self, http: httpx2.AsyncClient, summary: dict) -> dict:
        response = await http.get(f"{self.args.api}/v1/audit/events/{summary['id']}",
                                  headers=await self.bearer(http, "auditor"))
        if response.status_code != 200:
            raise Failed(f"HTTP {response.status_code} for audit line {summary['id']}: {short(response.text, 300)}")
        log(f"audit line {summary['id']}: {short(response.json(), 1500)}")
        return response.json()["event"]

    def sealed_call(self, line: dict, summary: dict, tool: str) -> str:
        """The line is sealed for the person, and its one tool entry names the tool and holds no arguments, which
        only its sealed part keeps. Returns the key it is sealed with."""
        if line.get("text") != "sealed" or summary.get("text") != "sealed":
            raise Failed(f"the line's text is {line.get('text')!r} (its summary's {summary.get('text')!r}), not sealed")
        key = (line.get("sealed") or {}).get("key_id")
        if not KEY_ID.match(key or "") or key != summary.get("key_id"):
            raise Failed(f"the line is sealed with key {key!r}, its summary names {summary.get('key_id')!r}")
        tools = line.get("tools")
        if not isinstance(tools, list) or len(tools) != 1 or not isinstance(tools[0], dict):
            raise Failed(f"expected one tool entry, found {short(tools)}")
        if tools[0].get("name") != tool:
            raise Failed(f"the tool entry names {tools[0].get('name')!r}, not {tool}")
        if "args" in tools[0]:
            raise Failed(f"the tool entry holds its arguments in clear: {short(tools[0])}")
        # One part per tool entry is the seal's shape whatever the call was: only a part with a nonce and a
        # ciphertext holds arguments, where a null one means none were recorded.
        parts = (line.get("sealed") or {}).get("parts") or {}
        sealed = parts.get("tools")
        if (not isinstance(sealed, list) or len(sealed) != 1 or not isinstance(sealed[0], dict)
                or not all(isinstance(sealed[0].get(k), str) and sealed[0][k] for k in ("c", "n"))):
            raise Failed(f"sealed.parts.tools holds {short(sealed)}, not the one call's arguments sealed (c and n)")
        return key

    def same_person(self, summary: dict, client: str) -> None:
        if (summary.get("user") or "").lower() != self.email.lower() or summary.get("client") != client:
            raise Failed(f"the line names user {summary.get('user')!r} through {summary.get('client')!r}, not "
                         f"{self.email} through {client}")

    async def discovery(self, version: Version) -> str:
        wanted = (f"{self.args.airlocks}/v1/spaces/{version.space}/airlocks/{version.airlock}/versions/"
                  f"{version.name}/mcp")
        listed = None
        # The discovery pods read the airlocks from a mounted ConfigMap, which the kubelet refreshes within a minute.
        async with httpx2.AsyncClient(timeout=60) as http:
            for _ in range(60):
                listed = await self.listed(http, self.tool_caller, version)
                if listed and listed.get("tools_endpoint"):
                    break
                await asyncio.sleep(3)
        if not listed:
            raise Failed(f"after 180 s discovery lists no {version.path} to {self.person} through {self.tool_caller}")
        if listed.get("tools_endpoint") != wanted:
            raise Failed(f"discovery gives {version.name} the tools_endpoint {listed.get('tools_endpoint')!r}, not "
                         f"{wanted}")
        version.tools_endpoint, version.tools = wanted, list(listed.get("tools") or [])
        if self.args.tool not in version.tools:
            raise Failed(f"{version.path} lists the tools {version.tools}, without {self.args.tool}")
        return f"tools_endpoint {wanted}, tools {version.tools}, the chat's endpoint {listed.get('endpoint')}"

    async def lists(self, version: Version) -> str:
        seen: list[str] = []

        async def record(response: httpx2.Response) -> None:
            request = response.request
            # A body the client streamed is not kept to be read again: its method is then unknown, not a failure.
            try:
                method = json.loads(request.content).get("method") if request.content else None
            except (ValueError, httpx2.RequestNotRead):
                method = "?"
            seen.append(f"{request.method} {method or ''} {response.status_code}".replace("  ", " "))

        async with httpx2.AsyncClient(timeout=60) as auth:
            headers = await self.bearer(auth, self.tool_caller)
        # No mode given: the client's default, which probes the newer era first and falls back to the handshake.
        async with (httpx2.AsyncClient(timeout=60, headers=headers, event_hooks={"response": [record]}) as http,
                    Client(streamable_http_client(version.tools_endpoint, http_client=http)) as client):
            protocol, server = client.protocol_version, client.server_info
            listed = await client.list_tools()
        log(f"requests: {seen}; protocol {protocol}, server {server}")
        names = [tool.name for tool in listed.tools]
        log(f"tools/list: {short([(tool.name, tool.description, tool.input_schema) for tool in listed.tools], 3000)}")
        if (server.name, server.version) != (f"{version.space}/{version.airlock}", version.name):
            raise Failed(f"the door names itself {server.name}/{server.version}, not {version.space}/"
                         f"{version.airlock}/{version.name}")
        if names != version.tools:
            raise Failed(f"the door lists {names}, the version's tools in its order are {version.tools}")
        return f"protocol {protocol}, the requests {', '.join(seen)}; the tools {names}, the version's in its order"

    async def calls(self, version: Version) -> str:
        async with httpx2.AsyncClient(timeout=60) as auth:
            headers = await self.bearer(auth, self.tool_caller)
        async with (httpx2.AsyncClient(timeout=60, headers=headers) as http,
                    Client(streamable_http_client(version.tools_endpoint, http_client=http)) as client):
            result = await client.call_tool(self.args.tool, self.arguments)
        texts = [getattr(block, "text", None) for block in result.content]
        log(f"tools/call {self.args.tool} {short(self.arguments)}: isError {result.is_error}, "
            f"content {short(texts, 1500)}, structuredContent {short(result.structured_content, 1500)}")
        if result.is_error:
            raise Failed(f"the call answered isError true: {short(texts)}")
        if len(texts) != 1 or not isinstance(texts[0], str):
            raise Failed(f"expected one text content block, found {short(texts)}")
        try:
            parsed = json.loads(texts[0])
        except ValueError:
            raise Failed(f"the text is no JSON: {short(texts[0])}") from None
        if result.structured_content != parsed:
            raise Failed("structuredContent is not the text's parse")
        if result.meta is not None:
            raise Failed(f"the result carries _meta {short(result.meta)}, which the door never passes on")
        rows = parsed.get("row_count") if isinstance(parsed, dict) else None
        if not isinstance(rows, int) or isinstance(rows, bool) or rows <= 0:
            raise Failed(f"row_count is {rows!r}: the person's e-mail must be that of a row the tool reads")
        version.rows = rows
        return (f"{self.args.tool} {json.dumps(self.arguments)}: row_count {rows} from {parsed.get('entity')}, "
                f"structuredContent equal to the text ({len(texts[0])} characters)")

    async def tool_call_line(self, version: Version) -> str:
        async with httpx2.AsyncClient(timeout=60) as http:
            found = await self.settled(http, version, "tool_call")
            if len(found) != 1:
                raise Failed(f"one call, {len(found)} tool_call lines since {self.start}")
            summary = found[0]
            self.same_person(summary, self.tool_caller)
            if summary.get("outcome") != "answered":
                raise Failed(f"the line's outcome is {summary.get('outcome')!r}, not answered")
            line = await self.line(http, summary)
        if line.get("event") != "tool_call":
            raise Failed(f"audit line {summary['id']} is a {line.get('event')!r} line")
        key = self.sealed_call(line, summary, self.args.tool)
        entry = line["tools"][0]
        if entry.get("rows") != version.rows or entry.get("error") is not None:
            raise Failed(f"the line records {entry.get('rows')!r} rows and error {entry.get('error')!r}; the call "
                         f"returned {version.rows} rows")
        # A governed read always applies its rule version at least, so its fingerprint is never "" nor absent: either
        # would say the MCP server's result, or the pod's copy of it, lost what the call was held to
        fingerprint = entry.get("obligations_hash")
        if not isinstance(entry.get("rules"), list) or not (
                isinstance(fingerprint, str) and re.fullmatch(r"[0-9a-f]{64}", fingerprint)):
            raise Failed(f"the line records rules {entry.get('rules')!r} and obligations_hash {fingerprint!r}, not the "
                         "rules that matched and the fingerprint of the restrictions the MCP server applied")
        return (f"audit line {summary['id']}: tool_call {entry['name']}, rows {entry['rows']}, rules "
                f"{entry['rules']}, obligations_hash {fingerprint[:12]}…, outcome answered, {summary['user']} through "
                f"{summary['client']}, sealed with key {key}, no args in its tool entry")

    async def refused(self, version: Version) -> str:
        async with httpx2.AsyncClient(timeout=60) as http:
            # The client must be one the chat admits: the door refuses every client that is no tool caller with reason
            # client, so one the airlock admits nowhere would pass this step without telling the two lists apart. And
            # a token learns of a door only when it may open it: listed, the version has no tools_endpoint.
            listed = await self.listed(http, self.caller, version)
            if listed is None:
                raise Failed(f"discovery lists no {version.path} to {self.person} through {self.caller}: that client "
                             "is no caller of the airlock's chat (E2E_CALLER_CLIENT_ID, see the header)")
            if "tools_endpoint" in listed:
                raise Failed(f"discovery gives {self.caller} the tools_endpoint {listed['tools_endpoint']}")
            body = {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                    "params": {"name": self.args.tool, "arguments": self.arguments}}
            response = await http.post(version.tools_endpoint, json=body, headers={
                **await self.bearer(http, self.caller), "Accept": "application/json, text/event-stream"})
            log(f"POST {version.tools_endpoint} tools/call through {self.caller}: {response.status_code} "
                f"{short(response.text)}")
            detail = response.json().get("detail") if response.text.startswith("{") else None
            if response.status_code != 403 or detail != "forbidden":
                raise Failed(f"HTTP {response.status_code} {short(response.text, 200)}, expected 403 forbidden")
            found = await self.settled(http, version, "refusal")
            if len(found) != 1:
                raise Failed(f"one refused request, {len(found)} refusal lines since {self.start}")
            summary = found[0]
            self.same_person(summary, self.caller)
            if (summary.get("outcome"), summary.get("reason")) != ("refused", "client"):
                raise Failed(f"the line is {summary.get('outcome')!r}, reason {summary.get('reason')!r}, not refused "
                             "for its client")
            line = await self.line(http, summary)
        key = self.sealed_call(line, summary, self.args.tool)
        return (f"403 forbidden; to {self.caller}, a caller of the chat, discovery lists {version.name} without a "
                f"tools_endpoint; audit line {summary['id']}: "
                f"refusal, reason client, the call to {self.args.tool} named and its arguments sealed with key {key}")

    async def helm_test(self) -> str:
        command = ["helm", "test", self.args.release, "-n", self.args.namespace, "--logs", "--timeout", "5m",
                   *self.kube("--kube-context")]
        log("$ " + " ".join(command))
        done = await asyncio.to_thread(subprocess.run, command, check=False, capture_output=True, text=True)
        output = done.stdout + done.stderr
        log(output)
        if done.returncode != 0:
            raise Failed(f"helm test exited {done.returncode}")
        for version in self.versions:
            if f"ok: {version.mcp_server} unreachable" not in output:
                raise Failed(f"helm test did not find {version.mcp_server} unreachable (skipped, or not probed)")
        if "reachability checks passed" not in output:
            raise Failed("helm test did not say its reachability checks passed")
        return (f"{self.args.release}: {', '.join(v.mcp_server for v in self.versions)} unreachable from a pod that "
                "is not their airlock pod; the discovery pods too")

    def kube(self, flag: str) -> list[str]:
        return [flag, self.args.kube_context] if self.args.kube_context else []

    # The door's own reasons for a failure are in its pods' logs, not in what it answered: a FAIL shows them.
    def diagnose(self, version: Version | None) -> None:
        def kubectl(*words: str) -> str:
            done = subprocess.run(["kubectl", *self.kube("--context"), "-n", self.args.namespace, *words],
                                  check=False, capture_output=True, text=True)
            return done.stdout + done.stderr

        print(f"--- the cluster at the failure (namespace {self.args.namespace})")
        for each in [version] if version else self.versions:
            selector = f"aisolate.dev/space={each.space},aisolate.dev/airlock={each.airlock}"
            print(kubectl("get", "pods", "-l", selector, "-o", "wide"), end="")
            for pod in kubectl("get", "pods", "-l", selector, "-o", "name").split():
                print(f"--- logs {pod}")
                print(kubectl("logs", pod, "--all-containers", "--prefix", "--tail=60"), end="")


async def step(run: Run, title: str, work, version: Version | None = None) -> None:
    """One PASS or FAIL line; the step's log only when it fails."""
    LOG.clear()
    started = time.monotonic()
    try:
        detail = await work()
    # Whatever stopped the step is its FAIL, shown with what it said: an assertion's sentence, else the trace.
    except Exception as failure:
        print(f"FAIL {title} ({time.monotonic() - started:.0f}s)")
        print("\n".join(LOG))
        if isinstance(failure, Failed):
            print(f"{datetime.now(UTC):%H:%M:%S} {failure}")
        else:
            traceback.print_exception(failure, file=sys.stdout)
        run.diagnose(version)
        raise SystemExit(1) from failure
    print(f"PASS {title}: {detail} ({time.monotonic() - started:.0f}s)", flush=True)


def version_of(runtime: str, value: str) -> Version:
    match = PATH.match(value)
    if not match:
        raise Precondition(f"--{runtime} {value}: expected <space>/<airlock>/<version>")
    return Version(runtime, *match.groups())


def email_of(token: str) -> str:
    payload = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4))).get("email") or ""


async def prepare(args: argparse.Namespace) -> Run:
    missing = [name for name in ("E2E_PERSON_USER", "E2E_PERSON_PASSWORD", "E2E_AUDITOR_USER", "E2E_AUDITOR_PASSWORD")
               if not os.environ.get(name)]
    if missing:
        raise Precondition(f"set {' '.join(missing)} (see the header)")
    for tool in ("helm", "kubectl"):
        if not shutil.which(tool):
            raise Precondition(f"needs {tool} on the PATH")
    try:
        arguments = json.loads(args.arguments)
    except ValueError:
        arguments = None
    if not isinstance(arguments, dict):
        raise Precondition(f"--arguments {args.arguments}: expected a JSON object")
    run = Run(args, os.environ["E2E_PERSON_USER"], os.environ.pop("E2E_PERSON_PASSWORD"),
              os.environ.get("E2E_TOOL_CALLER_CLIENT_ID") or "agents",
              os.environ.get("E2E_CALLER_CLIENT_ID") or "aisolate-chat", os.environ["E2E_AUDITOR_USER"],
              os.environ.pop("E2E_AUDITOR_PASSWORD"), os.environ.get("E2E_OPERATORS_CLIENT_ID") or "aisolate-ui",
              arguments, [version_of("java", args.java), version_of("python", args.python)])
    if run.versions[0].path == run.versions[1].path:
        raise Precondition("--java and --python name the same version")
    if run.tool_caller == run.caller:
        raise Precondition(f"the tool caller and the caller are one client, {run.caller}: name another")
    # Each signs in once here, so that a wrong password or client stops the run before its first step.
    async with httpx2.AsyncClient(timeout=60) as http:
        emails = []
        for who in (run.tool_caller, run.caller, "auditor"):
            try:
                token = await run.token(http, who)
            except (Failed, httpx2.HTTPError) as refused:
                # The chart's demo realm has no agents: say what to create rather than leave a bare 401.
                hint = (f" (is there a client {who} in the users' realm? the header says how to create it)"
                        if who == run.tool_caller else "")
                raise Precondition(f"{refused}{hint}") from None
            emails.append(email_of(token))
    if not emails[0] or emails[0].lower() != emails[1].lower():
        raise Precondition(f"the person's tokens through {run.tool_caller} and {run.caller} carry the e-mails "
                           f"{emails[0]!r} and {emails[1]!r}: one person with an e-mail is needed")
    run.email = emails[0]
    # helm test probes the Services the release's values name: without both, it would report them skipped and pass.
    done = await asyncio.to_thread(subprocess.run, ["helm", "get", "values", args.release, "-n", args.namespace, "-a",
                                                    "-o", "json", *run.kube("--kube-context")],
                                   check=False, capture_output=True, text=True)
    if done.returncode != 0:
        raise Precondition(f"helm get values {args.release} -n {args.namespace}: {done.stderr.strip()}")
    named = ((json.loads(done.stdout) or {}).get("test") or {}).get("toolServers") or []
    absent = [v.mcp_server for v in run.versions if v.mcp_server not in named]
    if absent:
        raise Precondition(f"the release's test.toolServers names {named}, not {absent}: helm upgrade {args.release} "
                           f"--reuse-values --set-json 'test.toolServers={json.dumps(named + absent)}' first")
    return run


async def main() -> None:
    parser = argparse.ArgumentParser(description="The door to an airlock's tools end to end (see the header).")
    for option in ("--api", "--airlocks", "--operators-token-url", "--users-token-url", "--java", "--python",
                   "--namespace"):
        parser.add_argument(option, required=True)
    parser.add_argument("--tool", default="fetch_salary")
    parser.add_argument("--arguments", default="{}")
    parser.add_argument("--release", default="aisolate")
    parser.add_argument("--kube-context", default="")
    args = parser.parse_args()
    args.api, args.airlocks = args.api.rstrip("/"), args.airlocks.rstrip("/")
    try:
        run = await prepare(args)
    except Precondition as unmet:
        print(f"{sys.argv[0]}: {unmet}", file=sys.stderr)
        sys.exit(2)
    # The lines' ts are in milliseconds; a whole second, taken down, holds every line of this run and of no other.
    run.start = datetime.now(UTC).replace(microsecond=0).strftime("%Y-%m-%dT%H:%M:%SZ")
    began = time.monotonic()
    print(f"the door end to end on {args.airlocks}: {run.person} through {run.tool_caller}, refused through "
          f"{run.caller}; the audit as {run.auditor} since {run.start}")
    for v in run.versions:
        at = f"{v.runtime} {v.path}"
        await step(run, f"{at} 1. discovery through {run.tool_caller} gives the version a tools_endpoint",
                   lambda v=v: run.discovery(v), v)
        await step(run, f"{at} 2. the official client connects in its default mode and lists the version's tools",
                   lambda v=v: run.lists(v), v)
        await step(run, f"{at} 3. it calls {args.tool}: rows, structuredContent equal to the text",
                   lambda v=v: run.calls(v), v)
        await step(run, f"{at} 4. one tool_call line for the call, sealed, with the tool, its rows and fingerprint, "
                        "no args",
                   lambda v=v: run.tool_call_line(v), v)
        await step(run, f"{at} 5. the same person through {run.caller}: 403, one refusal line, reason client",
                   lambda v=v: run.refused(v), v)
    await step(run, "6. helm test: both MCP servers unreachable but from their own airlock pods", run.helm_test)
    print(f"PASS the door end to end ({time.monotonic() - began:.0f}s); left behind: per version one tool_call and one "
          "refusal line, and one call against the person's limit at its door for a minute")


if __name__ == "__main__":
    asyncio.run(main())
