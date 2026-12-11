#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.13"
# dependencies = []
# ///
# A connector on a cluster, as the controller renders it (docs/configuration.md, A connector pod) and holds it back
# (docs/release.md, What the controller checks), and as it serves a borrower (docs/connectors.md): the person's token
# exchanged at the identity provider, an outside tool server's read-only tools listed and called with the token that
# comes back, and nothing else reached. On an install without a backend: the one the chart's tests/e2e/run.sh leaves
# with --keep. The run deploys a fake outside tool server there (scripts/connector_tool_server.py), applies the
# identity provider's part at the chart's Keycloak (docs/install.md, A connector's identity provider) and, in a Space of
# its own (--space), writes an Airlock archive-e2e with one tool server, archive, at --tool-server-url, with the
# audience archive-api and no clientId (so the exchange's client is aisolate, the pod's own audience), lending version
# v1's search_minutes, read_minute and delete_minute to the airlock of --borrower, and the connector version
# archive-e2e-v1 (connector: {toolServer: archive}, the same three tools). One PASS or FAIL line a step:
#
#    1. The resource definitions hold spec.toolServers (airlocks.aisolate.dev) and spec.connector
#       (airlockversions.aisolate.dev): an older one makes the API server drop the field from every write, so the run
#       stops and names the command, kubectl apply --server-side --force-conflicts -f crds/.
#    2. The fake tool server deployed, each object with the run's label: a ConfigMap holding the script, a Deployment of
#       one pod on python:3.13-slim pinned by digest, restricted as the probe pod is, a Service connector-tool-server on
#       8080 and a NetworkPolicy that admits the airlock pods there, as the stub model's does; its pod ready.
#    3. The identity provider's four steps, through Keycloak's admin REST API on a port-forward to --keycloak-service,
#       in --realm, signed in as the admin with the keycloak Secret's admin-password: 1 and 2, the confidential client
#       aisolate, every flow off, Standard token exchange on, its secret made here; 3, nothing to do, and checked: the
#       person's token names aisolate in its aud; 4, the client archive-api and the client scope archive-api, whose
#       audience mapper adds archive-api, a default scope of aisolate alone. Then an exchange asked from here, as the
#       connector asks it, answers a token whose aud is archive-api alone, azp aisolate and sub the person's.
#    4. The Space, the Airlock and the version written, and not the Secret the tool server names.
#    5. Without it the version is Invalid with "AirlockVersion archive-e2e-v1: toolServers[archive].secretRef: no Secret
#       <name> with a clientSecret in the namespace", and nothing of it runs.
#    6. The Secret written, its clientSecret the client's secret of step 3: the controller looks again every 30 seconds,
#       so the version leaves Invalid within 90 seconds, and is Ready, its pod ready, within five minutes.
#    7. Its objects: its Service names the port lending, 8082, alone; no Ingress routes to it and it has no MCP server;
#       its one container's env holds AISOLATE_CONNECTOR_TOOL_SERVER, _URL, _AUDIENCE, _MAX_ANSWER_BYTES, _TOKEN_URI
#       (the users realm's token endpoint on Keycloak's Service, the chart's platform.identity.tokenUri, 0.2.32 or
#       later) and _CLIENT_SECRET by secretKeyRef to the Secret's clientSecret, no _CLIENT_ID (the tool server writes
#       none), the lending directory and the call limit, and no AISOLATE_LLM*, AISOLATE_DATASOURCE_*,
#       AISOLATE_TOOL_SERVER_URL or AISOLATE_CONVERSATIONS_URL; no other pod or Deployment names the Secret; its
#       NetworkPolicy admits the borrowing airlock's pods on 8082 and the scrapers on 9464, nothing else, and none of
#       its egress rules names port 8082 or 8081. An egress rule without ports is not looked at.
#    8. The borrower's borrowed.json, read from its lending Secret <space>-<airlock>-<version>-lending, names
#       archive-e2e with kind connector, version v1 and the connector's address.
#    9. From a probe pod that carries the borrower's airlock-pod labels, POST /lending/mcp to that address is 404, the
#       lending port's document and no header of the pod's, with the secret's last character changed and with no
#       AIsolate-Lending; with the right secret and no token it is 401: the request reached the entry.
#   10. From that probe, with the right secret and the person's token: tools/list lists search_minutes and read_minute,
#       not delete_minute, which the server does not mark read-only; tools/call search_minutes {"query": "budget"}
#       answers the fake's two records whose title holds the word, as rows of data_source archive. The fake's stdout has
#       a line for each request the connector made, every one with aud archive-api alone, azp aisolate and the person's
#       sub, MCP-Protocol-Version after initialize, and no AIsolate- header, tracestate or baggage; the connector's
#       stdout has the call's one tool_call line, outcome answered, with borrower and tool_server archive.
#   11. From a probe pod that carries the connector's airlock-pod labels, the fake's Service answers (401: the fake
#       refuses the person's own token, which names aisolate) and --model-host does not; from the borrower's probe,
#       the reverse: its model answers and the fake does not. Each closed path is open from the other probe, so a
#       "does not" is a NetworkPolicy the cluster enforces, not a host that is down. Both probes are then deleted.
#   12. The connector's log, every container of its pod, holds none of the person's tokens the run held, nor any of
#       their signatures alone, the client's secret, its Basic credentials (the form it travels in to the identity
#       provider: Base64 of the id and the secret, each form-encoded) or the lending's secret, nor any text of a JWT's
#       form; nor does the fake's hold a token or a signature.
#   13. The tool server's URL at --unmapped-url: Invalid with the host's sentence, its Deployment and Service gone
#       within a minute of the patch. 14. The URL restored: Ready again.
#   15. connector.toolServer at ledger: Invalid with "spec.connector.toolServer ledger is no tool server of this
#       airlock", its Deployment and Service gone within a minute. 16. Restored: Ready again.
#   17. Unless --keep, what the run wrote deleted, the fake and the realm's three objects with it, and the borrower's
#       borrowed.json without the entry.
# The first FAIL prints what the step did and found, every secret and token replaced, then the version's and the
# Airlock's status, the connector's pods, the controller's lines about the run's space and the last lines of the
# connector's and the fake's logs, and exits 1; unless --keep, what the run made is then deleted, not waited for.
#
# The borrower. By default the airlock run.sh applies, hr-space/hr-contracts, with its chat version v1 without code (the
# AirlockVersion hr-contracts-v1, naming the stub model and a prompt): a Ready chat version of another airlock than the
# run's, which the connector lends to and whose lending Secret the controller writes. Requests to the lending port
# come from where a borrower's would: a short-lived probe pod (the chart's helm test image, curlimages/curl, pinned by
# digest; non-root, seccomp RuntimeDefault, no privilege escalation, every capability dropped, as the namespace's
# restricted Pod Security asks) that carries the borrower's labels aisolate.dev/role: airlock, aisolate.dev/space,
# aisolate.dev/airlock and aisolate.dev/version, so that the borrower's own NetworkPolicy governs its egress and the
# connector's ingress rule admits it. Its readiness probe never passes, so the borrower's Service never sends it a
# request meant for the borrower. Step 11's second probe carries the connector's labels in the same way. Each is made
# when a step first needs it, deleted at the end of step 11, and dies by itself after ten minutes.
#
# The person. --person (default john, whose realm role employee the run's Space and Airlock list) signs in with the
# password grant of the chat's client, aisolate-chat, which the chart's users realm allows, at --users-token-url
# (default the users realm's token endpoint through the run's port-forward to Keycloak); the password is
# E2E_PERSON_PASSWORD, else the keycloak Secret's <person>-password, read through kubectl into this process. A token is
# asked anew for each step that sends one, since the realm's last five minutes.
#
# The tool server. The fake runs the script of this checkout from its ConfigMap, with the audience archive-api: it
# answers MCP 2025-06-18 with no session, lists search_minutes (records) and read_minute (prose), both marked
# read-only, and delete_minute, unmarked, refuses with 401 a token whose aud names aisolate or does not name
# archive-api, and writes one JSON line a request: the method, the tool, the header names, the token's aud, azp and
# sub, never the token. The install must map its host, as any tool server's (docs/install.md): the run checks the
# controller's settings before its first step and, when the host is not there, names the helm command below.
#
# The secrets. The client's secret is made here, at step 3: it reaches Keycloak in the admin REST API's request body,
# and the cluster at step 6 on kubectl create's standard input, never on a command line or in an annotation. The
# admin's and the person's passwords are read from the keycloak Secret through kubectl and sent to Keycloak in a request
# body alone; every token stays in this process. The lending's secret is read from the borrower's lending Secret
# through kubectl; it and the person's token reach a probe pod as curl's header file, on kubectl exec's standard input.
# None of them is printed: everything printed has them, every token the run held and each token's signature alone,
# the client's Basic credentials, and anything of a token's or a lending secret's form, replaced
# (scripts/lending_e2e.py, scrub), and borrowed.json is never printed. Every request this process sends, to the
# port-forward or to --users-token-url, goes direct, never through a proxy the shell names (http_proxy and its kin):
# the passwords, the secret and the tokens travel in them.
#
# Before the first step, the run deletes what an earlier run of it left (--keep, or a run that stopped), and says so:
# the objects carrying its label e2e.aisolate.dev/run: connector, and in --realm the clients aisolate and archive-api
# and the client scope archive-api whose description carries e2e.aisolate.dev/run=connector. An object of its names
# without that mark is not its own, and the run refuses to start: a realm whose client aisolate an admin made, an
# install's, is never touched, and the realm's objects are judged before anything is deleted.
#
# The cluster. The chart's tests/e2e/run.sh --keep (chart 0.2.32 or later, which sets platform.identity.tokenUri)
# builds it: the kind cluster aisolate-e2e, headless, with the chart's Keycloak and its demo users, the stub model and
# the borrower, from the images aisolate/controller:local, aisolate/airlock:local and aisolate/keycloak:local built from
# this checkout (the chart's README, End-to-end test). The chart's resource definitions are its release's, which may be
# older than this checkout's: apply these after it. Then map the fake's host, keeping run.sh's values:
#
#   (in the chart's repository) tests/e2e/run.sh --keep
#   kind get kubeconfig --name aisolate-e2e > /tmp/aisolate-e2e.kubeconfig
#   export KUBECONFIG=/tmp/aisolate-e2e.kubeconfig
#   kubectl apply --server-side --force-conflicts -f crds/
#   host='platform.egress.hosts.connector-tool-server\.aisolate-e2e\.svc'
#   helm upgrade aisolate <the chart's repository>/chart -n aisolate-e2e --reuse-values --wait \
#     --set-json "$host.namespaceSelector={\"kubernetes.io/metadata.name\":\"aisolate-e2e\"}" \
#     --set-json "$host.podSelector={\"app\":\"connector-tool-server\"}" --set "$host.port=8080"
#   uv run scripts/e2e-connector.py
#
#   --namespace <ns>             the install's namespace; default aisolate-e2e, run.sh's
#   --borrower <space>/<airlock>/<version>
#                                the borrowing version: a Ready chat version of another airlock; default
#                                hr-space/hr-contracts/v1, run.sh's airlock (see The borrower)
#   --space <name>               the run's own Space; default connector-e2e
#   --tool-server-url <url>      the fake's address, whose host the install maps (platform.egress.hosts); default
#                                http://connector-tool-server.<namespace>.svc:8080/mcp, its Service
#   --unmapped-url <url>         an address whose host the install neither maps nor proxies; default
#                                https://unmapped.connector-e2e.invalid/mcp
#   --model-host <host:port>     a model the borrower reaches and the connector must not; default
#                                llm-stub.<namespace>.svc:8080, run.sh's stub model
#   --keycloak-service <name>    the chart's Keycloak Service, port 8080, the run's port-forward; default keycloak
#   --realm <name>               the users realm, where the exchange's client is made; default acme, the chart's
#   --person <name>              a person of the realm with a role the run's Space lists (employee); default john
#   --users-token-url <url>      where the person signs in; default the realm's token endpoint on the port-forward
#   --max-answer-bytes <n>       the install's platform.connectors.maxAnswerBytes; default 262144, the chart's
#   --release <name>             the install's Helm release, whose controller's settings and lines the run reads;
#                                default aisolate
#   --kube-context <ctx>         kubectl's context; default the current one (KUBECONFIG)
#   --keep                       leave what the run wrote and made, to look around
#
# Preconditions: uv, kubectl with the rights to write Spaces, Airlocks, AirlockVersions, Secrets, ConfigMaps,
# Deployments, Services, NetworkPolicies and Pods in the namespace, to exec into its pods, to read their logs, to
# port-forward to the Keycloak Service and to read its Deployments, Ingresses, the keycloak Secret and the two resource
# definitions; an install without a backend (one with a backend does not check the Secret, and step 5 fails), with the
# chart's Keycloak serving the users and its demo users; the fake's host mapped; a node that can pull the probe's and
# the fake's images.
# Exit status: 0 when every step passes, 1 at the first FAIL, 2 for a usage or precondition error.
# Checked with uvx ruff@0.17.6 check scripts/e2e-connector.py scripts/connector_tool_server.py.
import argparse
import asyncio
import base64
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import time
import traceback
import urllib.error
import urllib.request
from collections import Counter
from dataclasses import dataclass, field
from datetime import UTC, datetime
from email.message import Message
from pathlib import Path
from urllib.parse import quote_plus, urlencode, urlsplit

from connector_tool_server import MINUTES
from connector_tool_server import TOOLS as SERVED
from lending_e2e import (
    HIDDEN,
    JWT,
    LOG,
    Failed,
    Kube,
    Precondition,
    Version,
    claims_of,
    frames,
    log,
    scrub,
    short,
)

PATH = re.compile(r"^([a-z0-9-]+)/([a-z0-9-]+)/([a-z0-9-]+)$")
SLUG = re.compile(r"^[a-z][a-z0-9-]{1,40}$")
AIRLOCK = "archive-e2e"
VERSION = "v1"
TOOL_SERVER = "archive"
OTHER_TOOL_SERVER = "ledger"
AUDIENCE = "archive-api"
# The tools the fake lists, all lent and all the version's; those it marks read-only, which alone are offered
TOOLS = [tool["name"] for tool in SERVED]
OFFERED = [tool["name"] for tool in SERVED if (tool.get("annotations") or {}).get("readOnlyHint") is True]
SEARCH = "search_minutes"
QUERY = {"query": "budget"}
# The rows the fake answers to QUERY: its records whose title holds the word
FOUND = [minute for minute in MINUTES if QUERY["query"] in minute["title"].casefold()]
# The exchange's client: the tool server names no clientId, so the pod's one accepted audience
CLIENT = "aisolate"
# The chart's users realm's chat client, which may sign a person in with a password
PERSON_CLIENT = "aisolate-chat"
# The master realm's admin the chart bootstraps, and the Secret of the chart's Keycloak passwords
ADMIN = "admin"
KEYCLOAK_SECRET = "keycloak"
# The fake tool server: its ConfigMap, Deployment, Service, NetworkPolicy and app label, and its script
FAKE = "connector-tool-server"
FAKE_FILE = Path(__file__).resolve().parent / "connector_tool_server.py"
FAKE_IMAGE = "python:3.13-slim@sha256:168d3a5d10f2152f8e8d77b6843ac82c22a846cfefeef7afdf9aa630404e82a7"
# What marks the run's objects, so that a later run deletes them and nothing else: a label on the cluster's, a word in
# the description of the realm's
RUN_LABEL = "e2e.aisolate.dev/run"
RUN = "connector"
MARK = f"{RUN_LABEL}={RUN}"
MARKED = f"Made by the connector's cluster check (scripts/e2e-connector.py), {MARK}: deleted at its end."
ROLE, SPACE, AIRLOCK_LABEL, VERSION_LABEL = ("aisolate.dev/role", "aisolate.dev/space", "aisolate.dev/airlock",
                                             "aisolate.dev/version")
LENDING_PORT = 8082
MANAGEMENT_PORT = 9464
# The chart's helm test image, its pin of 8.14.1 (test.image in the chart's values)
PROBE_IMAGE = "curlimages/curl:8.14.1@sha256:9a1ed35addb45476afa911696297f8e115993df459278ed036182dd2cd22b67b"
# The lending port's 404 document, byte for byte (conformance/cases/lending/entry.json, unknown-secret)
NOT_FOUND = '{"status":404,"title":"Not Found"}'
# What that 404 may carry: its type and the HTTP server's own framing (entry.json's only_headers)
FRAMING = {"content-type", "content-length", "date", "connection", "keep-alive", "transfer-encoding"}
LIST = '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
PROTOCOL = "2025-06-18"
ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
LENDING_SECRET = re.compile(r"^[A-Za-z0-9_-]{43}$")
# How long the controller may take: to see a version again after an Invalid pass (it looks again every 30 s), to tear
# down a version it holds back, to start a Java airlock pod, and the kubelet to pull the probe's image
SEEN_AGAIN = 90
GONE = 60
READY = 300
PULLED = 180
# How long a probe waits for a connection: a NetworkPolicy drops what it does not admit, so a path it closes times out
CONNECT = 5
# curl's exit statuses for a connection that could not be made: refused, and timed out
UNREACHED = {7: "refused", 28: "timed out"}


class Stop(Exception):
    """A step failed, and its FAIL line and output are printed."""


# The opener of every request this process sends: no proxy, whatever the environment names, since a proxy on
# 127.0.0.1's path would receive the passwords, the client's secret and the tokens
DIRECT = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def basic_credentials(client: str, secret: str) -> str:
    """client_secret_basic (RFC 6749 2.3.1): the id and the secret, each form-encoded, joined, then Base64. The form the
    client's secret travels in to the token endpoint, so the one a log would show."""
    return base64.b64encode(f"{quote_plus(client)}:{quote_plus(secret)}".encode()).decode()


def signature(token: str) -> str:
    """A JWT's signature, its third part: a log that cut a token's header and payload away would still hold it."""
    return token.rsplit(".", 1)[-1]


def audiences(claims: dict) -> list:
    aud = claims.get("aud")
    return [aud] if isinstance(aud, str) else aud if isinstance(aud, list) else []


def json_lines(text: str) -> list[dict]:
    """The lines of a log that are JSON objects: the audit lines of an airlock pod, the fake's request lines."""
    found = []
    for line in text.splitlines():
        try:
            value = json.loads(line)
        except ValueError:
            continue
        if isinstance(value, dict):
            found.append(value)
    return found


class Keycloak:
    """Keycloak's HTTP API from this process, through a port-forward to its Service: the master realm's admin REST API
    for the realm's objects, and the users realm's token endpoint. A request's body and its answer are never logged:
    they hold passwords, secrets and tokens, and every token is added to what is replaced in whatever is printed."""

    def __init__(self, kube: Kube, service: str, realm: str, admin_password: str):
        self.kube = kube
        self.service = service
        self.realm = realm
        self.admin_password = admin_password
        self.base = ""
        self.forward: asyncio.subprocess.Process | None = None
        self.drains: list[asyncio.Task] = []

    async def start(self) -> None:
        command = self.kube.command("port-forward", f"service/{self.service}", "0:8080")
        log("$ " + " ".join(command))
        self.forward = await asyncio.create_subprocess_exec(*command, stdout=asyncio.subprocess.PIPE,
                                                            stderr=asyncio.subprocess.PIPE)
        said = []
        try:
            async with asyncio.timeout(30):
                while line := (await self.forward.stdout.readline()).decode():
                    said.append(line.strip())
                    match = re.match(r"Forwarding from 127\.0\.0\.1:(\d+) ", line)
                    if match:
                        self.base = f"http://127.0.0.1:{match.group(1)}"
                        break
        except TimeoutError:
            pass
        if not self.base:
            await self.stop()
            said.append((await self.forward.stderr.read()).decode(errors="replace").strip())
            raise Failed(f"kubectl port-forward service/{self.service} gave no local port: {short(said)}")

        # kubectl writes a line a connection: read, so that its pipe never fills
        async def drain(stream):
            while await stream.readline():
                pass
        self.drains = [asyncio.create_task(drain(self.forward.stdout)), asyncio.create_task(drain(self.forward.stderr))]

    async def stop(self) -> None:
        if self.forward and self.forward.returncode is None:
            self.forward.terminate()
            await self.forward.wait()
        for task in self.drains:
            task.cancel()

    @staticmethod
    def _send(method: str, url: str, data: bytes | None, headers: dict) -> tuple[int, Message, bytes]:
        request = urllib.request.Request(url, data=data, method=method, headers=headers)
        try:
            with DIRECT.open(request, timeout=30) as response:
                return response.status, response.headers, response.read()
        except urllib.error.HTTPError as answer:
            return answer.code, answer.headers, answer.read()
        except OSError as failure:
            raise Failed(f"{method} {urlsplit(url).path}: no answer, {type(failure).__name__}: {failure}") from None

    async def request(self, method: str, path: str, form: dict | None = None, body=None, token: str = "",
                      basic: tuple[str, str] | None = None) -> tuple[int, Message, bytes]:
        """``path`` on the port-forward, or a whole URL; a form or a JSON body, a bearer token or a client's id and
        secret (client_secret_basic: each form-encoded, then Base64)."""
        headers = {"Accept": "application/json"}
        data = None
        if form is not None:
            data = urlencode(form).encode()
            headers["Content-Type"] = "application/x-www-form-urlencoded"
        elif body is not None:
            data = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
        if token:
            headers["Authorization"] = f"Bearer {token}"
        if basic:
            headers["Authorization"] = "Basic " + basic_credentials(*basic)
        url = path if path.startswith(("http://", "https://")) else self.base + path
        status, answer_headers, answer = await asyncio.to_thread(self._send, method, url, data, headers)
        log(f"{method} {urlsplit(url).path} -> {status}")
        return status, answer_headers, answer

    @staticmethod
    def token_of(status: int, body: bytes, what: str) -> str:
        if status != 200:
            raise Failed(f"{what}: Keycloak answered {status}: {short(body.decode(errors='replace'), 300)}")
        try:
            token = json.loads(body).get("access_token")
        except (ValueError, AttributeError):
            token = None
        if not isinstance(token, str) or not token:
            raise Failed(f"{what}: Keycloak answered 200 with no access_token")
        HIDDEN.update(part for part in (token, signature(token)) if part)
        return token

    async def admin(self) -> str:
        """A token of the master realm's admin, asked anew each time: the master realm's last a minute."""
        status, _, body = await self.request("POST", "/realms/master/protocol/openid-connect/token", form={
            "grant_type": "password", "client_id": "admin-cli", "username": ADMIN, "password": self.admin_password})
        return self.token_of(status, body, "the admin's sign-in")

    async def admin_call(self, token: str, method: str, path: str, body=None) -> tuple[Message, bytes]:
        status, headers, answer = await self.request(method, f"/admin/realms/{self.realm}/{path}", body=body,
                                                     token=token)
        if status >= 300:
            raise Failed(f"{method} {path} in realm {self.realm}: Keycloak answered {status}: "
                         f"{short(answer.decode(errors='replace'), 300)}")
        return headers, answer

    async def create(self, token: str, path: str, body: dict) -> str:
        """The object made, by its id, which Keycloak names in the answer's Location."""
        headers, _ = await self.admin_call(token, "POST", path, body)
        location = (headers.get("Location") or "").rstrip("/")
        if not location:
            raise Failed(f"POST {path}: Keycloak answered no Location")
        return location.rsplit("/", 1)[-1]

    async def owned(self, token: str) -> list[tuple[str, str, str]]:
        """The realm's objects of the run's names, (path, id, name), clients first; Precondition for one without the
        run's mark."""
        found = []
        for client in (CLIENT, AUDIENCE):
            _, body = await self.admin_call(token, "GET", f"clients?clientId={client}")
            found += [("clients", c["id"], client, c.get("description") or "") for c in json.loads(body)
                      if c.get("clientId") == client]
        _, body = await self.admin_call(token, "GET", "client-scopes")
        found += [("client-scopes", s["id"], AUDIENCE, s.get("description") or "") for s in json.loads(body)
                  if s.get("name") == AUDIENCE]
        foreign = [f"{path[:-1].replace('-', ' ')} {name}" for path, _, name, description in found
                   if MARK not in description]
        if foreign:
            raise Precondition(f"the realm {self.realm} holds the {' and the '.join(foreign)}, not this run's (no "
                               f"{MARK} in the description): an install's own exchange client is never touched; "
                               "name another --realm, or remove them yourself")
        return [(path, ident, name) for path, ident, name, _ in found]

    async def remove(self) -> list[str]:
        token = await self.admin()
        removed = []
        for path, ident, name in await self.owned(token):
            await self.admin_call(token, "DELETE", f"{path}/{ident}")
            removed.append(f"{path[:-1].replace('-', ' ')} {name}")
        return removed

    async def person(self, url: str, person: str, password: str) -> str:
        status, _, body = await self.request("POST", url, form={
            "grant_type": "password", "client_id": PERSON_CLIENT, "username": person, "password": password,
            "scope": "openid"})
        return self.token_of(status, body, f"{person}'s sign-in")

    async def exchange(self, subject: str, secret: str) -> str:
        """The exchange the connector asks (Decision 5), asked from here."""
        status, _, body = await self.request("POST", f"/realms/{self.realm}/protocol/openid-connect/token", form={
            "grant_type": "urn:ietf:params:oauth:grant-type:token-exchange", "subject_token": subject,
            "subject_token_type": "urn:ietf:params:oauth:token-type:access_token",
            "requested_token_type": "urn:ietf:params:oauth:token-type:access_token", "audience": AUDIENCE},
            basic=(CLIENT, secret))
        return self.token_of(status, body, f"the exchange for {AUDIENCE}")


@dataclass
class Run:
    args: argparse.Namespace
    kube: Kube
    borrower: Version
    connector: Version
    secret_name: str
    keycloak: Keycloak | None = None
    person_password: str = ""
    users_token_url: str = ""
    # Made or read by a step for the steps after it
    client_secret: str = ""
    client_basic: str = ""
    lending_secret: str = ""
    person_sub: str = ""
    person_email: str = ""
    tokens: list = field(default_factory=list)
    probes: dict = field(default_factory=dict)
    notes: list = field(default_factory=list)

    @property
    def version_name(self) -> str:
        return f"{AIRLOCK}-{VERSION}"

    @property
    def objects(self) -> str:
        """The connector's Deployment, Service and NetworkPolicy, one name (Renderer.airlockPodName)."""
        return self.connector.airlock_pod

    @property
    def selector(self) -> str:
        return f"{SPACE}={self.connector.space},{AIRLOCK_LABEL}={AIRLOCK}"

    @property
    def token_uri(self) -> str:
        """The chart's platform.identity.tokenUri with its own Keycloak: the users realm's endpoint on its Service."""
        return (f"http://{self.args.keycloak_service}.{self.args.namespace}.svc:8080/realms/{self.args.realm}/protocol/"
                "openid-connect/token")

    # --- reading the cluster

    async def version(self) -> dict:
        return await self.kube.resource("airlockversions", self.version_name, quiet=True)

    async def exists(self, kind: str, name: str) -> dict | None:
        text = await self.kube.run("get", kind, name, "--ignore-not-found", "-o", "json", quiet=True)
        return json.loads(text) if text.strip() else None

    async def ready_pods(self) -> list[str]:
        pods = (await self.kube.json("get", "pods", "-l", self.selector, "-o", "json", quiet=True)).get("items") or []
        return [p["metadata"]["name"] for p in pods
                if (p.get("status") or {}).get("phase") == "Running" and not p["metadata"].get("deletionTimestamp")
                and all(c.get("ready") for c in (p.get("status") or {}).get("containerStatuses") or [{}])]

    async def until(self, what: str, check, seconds: float, every: float = 2):
        """Calls ``check`` (awaited) every few seconds until it answers something other than None, up to ``seconds``;
        its answer and the seconds it took. At the deadline, Failed naming ``what`` and the last thing seen, which
        ``check`` keeps in its ``seen`` attribute when it has one."""
        started = time.monotonic()
        while True:
            answer = await check()
            if answer is not None:
                return answer, time.monotonic() - started
            if time.monotonic() - started > seconds:
                seen = short(getattr(check, "seen", None), 900)
                raise Failed(f"{what}: not within {seconds:.0f} s; last seen {seen}")
            await asyncio.sleep(every)

    def phase(self, wanted: str, sentence: str = "", ending: bool = False):
        """A check for ``until``: the version's status once its phase is ``wanted`` and, when given, one of its problems
        is ``sentence`` (or ends with it)."""
        async def check():
            status = (await self.version()).get("status") or {}
            problems = status.get("problems") or []
            check.seen = {"phase": status.get("phase"), "problems": problems}
            found = not sentence or any(p.endswith(sentence) if ending else p == sentence for p in problems)
            return status if status.get("phase") == wanted and found else None
        return check

    async def still_present(self) -> list[str]:
        """The connector's Deployment and Service still there."""
        return [f"{kind} {self.objects}" for kind in ("deployment", "service")
                if await self.exists(kind, self.objects) is not None]

    async def torn_down(self, started: float) -> float:
        """Waits until the connector's Deployment and Service are gone, within GONE seconds of ``started``."""
        async def check():
            check.seen = await self.still_present()
            return True if not check.seen else None
        await self.until("its Deployment and Service gone", check, max(1.0, GONE - (time.monotonic() - started)))
        return time.monotonic() - started

    async def ready(self) -> str:
        """Waits until the version is Ready and a pod of it ready; says when."""
        status, took = await self.until("the version Ready", self.phase("Ready"), READY)

        async def pod():
            pod.seen = await self.ready_pods()
            return pod.seen or None
        pods, _ = await self.until("a pod of the version ready", pod, 60)
        return f"Ready after {took:.0f}s, readyReplicas {status.get('readyReplicas')}, pod {pods[0]} ready"

    async def borrowed(self) -> list[dict]:
        """The entries of the borrower's borrowed.json, read through kubectl and decoded here: never printed, and every
        secret it holds added to what is replaced in whatever is."""
        secret = await self.kube.json("get", "secret", self.borrower.lending_secret, "-o", "json", quiet=True)
        try:
            document = json.loads(base64.b64decode(((secret.get("data") or {}).get("borrowed.json")) or "e30="))
        except (ValueError, TypeError):
            raise Failed(f"the Secret {self.borrower.lending_secret} holds no readable borrowed.json") from None
        entries = [e for e in (document.get("from") or [] if isinstance(document, dict) else []) if isinstance(e, dict)]
        HIDDEN.update(e["secret"] for e in entries if isinstance(e.get("secret"), str) and e["secret"])
        return entries

    def entry(self, entries: list[dict]) -> dict | None:
        return next((e for e in entries if (e.get("space"), e.get("airlock")) == (self.connector.space, AIRLOCK)), None)

    async def connector_log(self) -> tuple[list[str], str]:
        """Every container's log of each pod of the connector, the one before a restart too: its pods and the text,
        kept in this process. Not the run's probe, which carries the connector's labels."""
        pods = (await self.kube.json("get", "pods", "-l", f"{self.selector},!{RUN_LABEL}", "-o", "json",
                                     quiet=True)).get("items") or []
        texts = []
        for pod in pods:
            name = pod["metadata"]["name"]
            texts.append(await self.kube.run("logs", f"pod/{name}", "--all-containers", "--tail=-1", quiet=True))
            if any(s.get("restartCount") for s in (pod.get("status") or {}).get("containerStatuses") or []):
                texts.append(await self.kube.run("logs", f"pod/{name}", "--all-containers", "--previous", "--tail=-1",
                                                 quiet=True))
        return [p["metadata"]["name"] for p in pods], "\n".join(texts)

    async def fake_log(self) -> str:
        return await self.kube.run("logs", f"deployment/{FAKE}", "--tail=-1", quiet=True)

    async def fake_lines(self) -> list[dict]:
        """The fake's request lines, one a request, in order."""
        return [line for line in json_lines(await self.fake_log()) if "http" in line]

    # --- the person and the probes

    async def person_token(self) -> str:
        """A token of the person, asked anew: the person's sub and e-mail kept from it, the token among those the run
        held, which no log may hold."""
        token = await self.keycloak.person(self.users_token_url, self.args.person, self.person_password)
        claims = claims_of(token)
        if self.person_sub and claims.get("sub") != self.person_sub:
            raise Failed(f"the person's tokens name two subs, {self.person_sub} and {claims.get('sub')}")
        self.person_sub, self.person_email = claims.get("sub") or "", claims.get("email") or ""
        self.tokens.append(token)
        return token

    async def probe(self, whose: str) -> str:
        """A probe pod with the airlock-pod labels of the borrower or of the connector, made when first needed and
        running; it never becomes ready (see The borrower)."""
        if whose in self.probes:
            return self.probes[whose]
        v = self.borrower if whose == "borrower" else self.connector
        name = f"{self.connector.space}-{whose}-probe-{secrets.token_hex(3)}"
        labels = {ROLE: "airlock", SPACE: v.space, AIRLOCK_LABEL: v.airlock, VERSION_LABEL: v.name, RUN_LABEL: RUN}
        await self.feed(json.dumps({
            "apiVersion": "v1", "kind": "Pod", "metadata": {"name": name, "labels": labels},
            "spec": {
                "restartPolicy": "Never", "automountServiceAccountToken": False, "enableServiceLinks": False,
                "terminationGracePeriodSeconds": 1, "activeDeadlineSeconds": 600,
                "securityContext": {"runAsNonRoot": True, "runAsUser": 65532, "runAsGroup": 65532,
                                    "seccompProfile": {"type": "RuntimeDefault"}},
                "containers": [{
                    "name": "probe", "image": PROBE_IMAGE, "imagePullPolicy": "IfNotPresent",
                    "command": ["sleep", "600"],
                    # Never ready: with an airlock's labels, a ready pod would be one of its Service's endpoints
                    "readinessProbe": {"exec": {"command": ["false"]}, "periodSeconds": 600},
                    "resources": {"requests": {"cpu": "10m", "memory": "16Mi"}, "limits": {"memory": "64Mi"}},
                    "securityContext": {"allowPrivilegeEscalation": False, "readOnlyRootFilesystem": True,
                                        "capabilities": {"drop": ["ALL"]}}}]}}), "create", "-f", "-")
        self.probes[whose] = name

        async def running():
            pod = await self.kube.json("get", "pod", name, "-o", "json", quiet=True)
            states = [s.get("state") or {} for s in (pod.get("status") or {}).get("containerStatuses") or []]
            running.seen = {"phase": (pod.get("status") or {}).get("phase"), "states": states}
            waiting = [s["waiting"].get("reason") for s in states if s.get("waiting")]
            if any(r in ("ErrImagePull", "ImagePullBackOff", "CreateContainerConfigError") for r in waiting):
                raise Failed(f"the probe pod {name} cannot start: {waiting}")
            return True if states and all(s.get("running") for s in states) else None
        await self.until(f"the probe pod {name} running", running, PULLED)
        return name

    async def drop_probes(self) -> list[str]:
        dropped = list(self.probes.values())
        for name in dropped:
            await self.kube.run("delete", "pod", name, "--ignore-not-found", "--wait=false")
        self.probes.clear()
        return dropped

    async def curl(self, probe: str, stdin: str, *words: str) -> subprocess.CompletedProcess:
        """curl in the probe pod, its headers, a secret or a token among them, read from its standard input (-H @-), so
        that no command line holds them: the command is logged, never what it is fed."""
        command = self.kube.command("exec", "-i", probe, "-c", "probe", "--", "curl", "-sS", *words)
        log("$ " + " ".join(command) + " < (standard input)")
        try:
            return await asyncio.to_thread(subprocess.run, command, input=stdin, check=False, capture_output=True,
                                           text=True, timeout=120)
        except subprocess.TimeoutExpired:
            raise Failed(f"curl from {probe} gave no answer in 120 s") from None

    def headers(self, secret: str | None = None, token: str | None = None, protocol: bool = False) -> str:
        """The header file of a request from a probe: the lending's secret, the person's token, the borrower's
        version as a borrowing pod states it, and the protocol's version, as asked."""
        return ((f"AIsolate-Lending: {secret}\n" if secret else "")
                + (f"Authorization: Bearer {token}\n" if token else "")
                + f"AIsolate-Borrowing-Version: {self.borrower.name}\n"
                + (f"MCP-Protocol-Version: {PROTOCOL}\n" if protocol else ""))

    async def post(self, probe: str, headers: str, body: str) -> dict:
        """POST /lending/mcp from the probe pod: its status, body and the header names past the HTTP framing."""
        done = await self.curl(probe, headers, "--max-time", "30", "-D", "-", "-X", "POST", "-H", "@-", "-H",
                               "Content-Type: application/json", "-H", "Accept: application/json, text/event-stream",
                               "--data-binary", body, self.connector.url)
        if done.returncode != 0:
            raise Failed(f"curl from {probe} exited {done.returncode}: {short(done.stderr.strip(), 600)}")
        head, _, text = done.stdout.replace("\r\n", "\n").partition("\n\n")
        lines = head.split("\n")
        match = re.match(r"^HTTP/[0-9.]+ (\d{3})", lines[0])
        if not match:
            raise Failed(f"curl answered no HTTP response: {short(done.stdout)}")
        names = sorted({line.split(":", 1)[0].strip().lower() for line in lines[1:] if ":" in line})
        return {"status": int(match.group(1)), "body": text, "extra": [n for n in names if n not in FRAMING]}

    async def rpc(self, probe: str, message: dict, token: str) -> dict:
        """A JSON-RPC request to the connector's lending entry as the borrower sends it, with the right secret and the
        person's token: the response's result, which holds no secret."""
        what = f"{message['method']} from {probe}"
        answer = await self.post(probe, self.headers(self.lending_secret, token, protocol=True), json.dumps(message))
        if answer["status"] != 200:
            raise Failed(f"{what}: {answer['status']}, not 200: {short(answer['body'], 600)}")
        text = answer["body"].strip()
        try:
            response = frames(text)[-1] if text.startswith(("event:", "data:", "id:")) else json.loads(text)
        except (ValueError, IndexError):
            raise Failed(f"{what}: no JSON-RPC response: {short(text, 600)}") from None
        if not isinstance(response, dict) or not isinstance(response.get("result"), dict):
            raise Failed(f"{what}: no result: {short(response, 600)}")
        return response["result"]

    async def reach(self, probe: str, url: str, headers: str = "", body: str | None = None) -> str:
        """What a request from the probe to the URL comes to: its HTTP status, or the connection not made within
        CONNECT seconds (curl's 28) or refused (7)."""
        words = ["-o", "/dev/null", "-w", "%{http_code}", "--connect-timeout", str(CONNECT), "--max-time", "15"]
        if headers:
            words += ["-H", "@-"]
        if body is not None:
            words += ["-X", "POST", "-H", "Content-Type: application/json", "-H",
                      "Accept: application/json, text/event-stream", "--data-binary", body]
        done = await self.curl(probe, headers, *words, url)
        if done.returncode == 0 and re.fullmatch(r"\d{3}", done.stdout.strip()):
            return done.stdout.strip()
        if done.returncode in UNREACHED:
            return f"no answer ({UNREACHED[done.returncode]})"
        raise Failed(f"curl from {probe} to {url} exited {done.returncode}: {short(done.stderr.strip(), 300)}")

    # --- writing it

    async def feed(self, stdin: str, *words: str) -> str:
        """kubectl with ``stdin`` on its standard input, where a secret may travel: the command is logged, never what it
        is fed."""
        command = self.kube.command(*words)
        log("$ " + " ".join(command) + " < (standard input)")
        try:
            done = await asyncio.to_thread(subprocess.run, command, input=stdin, check=False, capture_output=True,
                                           text=True, timeout=120)
        except subprocess.TimeoutExpired:
            raise Failed(f"kubectl {' '.join(words[:3])}… gave no answer in 120 s") from None
        if done.returncode != 0:
            raise Failed(f"kubectl {' '.join(words[:3])}… exited {done.returncode}: {short(done.stderr.strip(), 600)}")
        return done.stdout

    def documents(self) -> list[dict]:
        labels = {RUN_LABEL: RUN}
        b, space = self.borrower, self.connector.space
        return [
            {"apiVersion": "aisolate.dev/v1", "kind": "Space", "metadata": {"name": space, "labels": labels},
             "spec": {"displayName": space, "description": "The connector check's space (scripts/e2e-connector.py).",
                      "access": {"roles": ["employee"]}}},
            {"apiVersion": "aisolate.dev/v1", "kind": "Airlock", "metadata": {"name": AIRLOCK, "labels": labels},
             "spec": {"space": space, "displayName": "Archive (connector check)",
                      "description": "An outside tool server's tools, lent to the borrowing airlock.",
                      "access": {"roles": ["employee"], "callers": ["*"]},
                      "toolServers": [{"id": TOOL_SERVER, "url": self.args.tool_server_url, "audience": AUDIENCE,
                                       "secretRef": self.secret_name}],
                      "lending": {"version": VERSION,
                                  "to": [{"space": b.space, "airlock": b.airlock, "tools": TOOLS}]}}},
            {"apiVersion": "aisolate.dev/v1", "kind": "AirlockVersion",
             "metadata": {"name": self.version_name, "labels": labels},
             "spec": {"airlock": AIRLOCK, "version": VERSION, "connector": {"toolServer": TOOL_SERVER},
                      "tools": TOOLS}},
        ]

    def fake(self) -> list[dict]:
        """The fake tool server's objects: the script, its one pod as restricted as the probe, its Service, and a
        policy that admits the airlock pods on 8080 alone, as the stub model's does, so that what keeps a pod from it
        is that pod's own policy."""
        labels = {RUN_LABEL: RUN, "app": FAKE}
        meta = {"name": FAKE, "labels": labels}
        return [
            {"apiVersion": "v1", "kind": "ConfigMap", "metadata": meta,
             "data": {FAKE_FILE.name: FAKE_FILE.read_text(encoding="utf-8")}},
            {"apiVersion": "apps/v1", "kind": "Deployment", "metadata": meta, "spec": {
                "replicas": 1, "selector": {"matchLabels": {"app": FAKE}},
                "template": {"metadata": {"labels": {"app": FAKE}}, "spec": {
                    "automountServiceAccountToken": False, "enableServiceLinks": False,
                    "terminationGracePeriodSeconds": 1,
                    "securityContext": {"runAsNonRoot": True, "runAsUser": 65532, "runAsGroup": 65532,
                                        "seccompProfile": {"type": "RuntimeDefault"}},
                    "containers": [{
                        "name": "server", "image": FAKE_IMAGE, "imagePullPolicy": "IfNotPresent",
                        "command": ["python3", "-I", "-B", "-u", f"/srv/{FAKE_FILE.name}"],
                        "env": [{"name": "PORT", "value": "8080"}, {"name": "AUDIENCE", "value": AUDIENCE}],
                        "ports": [{"name": "http", "containerPort": 8080}],
                        "readinessProbe": {"tcpSocket": {"port": 8080}, "periodSeconds": 2},
                        "resources": {"requests": {"cpu": "10m", "memory": "32Mi"}, "limits": {"memory": "128Mi"}},
                        "securityContext": {"allowPrivilegeEscalation": False, "readOnlyRootFilesystem": True,
                                            "capabilities": {"drop": ["ALL"]}},
                        "volumeMounts": [{"name": "script", "mountPath": "/srv", "readOnly": True}]}],
                    "volumes": [{"name": "script", "configMap": {"name": FAKE}}]}}}},
            {"apiVersion": "v1", "kind": "Service", "metadata": meta, "spec": {
                "selector": {"app": FAKE}, "ports": [{"name": "http", "port": 8080, "targetPort": 8080}]}},
            {"apiVersion": "networking.k8s.io/v1", "kind": "NetworkPolicy", "metadata": meta, "spec": {
                "podSelector": {"matchLabels": {"app": FAKE}}, "policyTypes": ["Ingress"],
                "ingress": [{"from": [{"podSelector": {"matchLabels": {ROLE: "airlock"}}}],
                             "ports": [{"port": 8080, "protocol": "TCP"}]}]}},
        ]

    async def remove(self, wait: bool) -> list[str]:
        """Deletes what the run writes on the cluster, its label checked, the connector before its tool server; the
        kinds deleted."""
        removed = []
        for kind, name in (("airlockversions.aisolate.dev", self.version_name), ("airlocks.aisolate.dev", AIRLOCK),
                           ("spaces.aisolate.dev", self.connector.space), ("secret", self.secret_name),
                           ("deployment", FAKE), ("service", FAKE), ("networkpolicy", FAKE), ("configmap", FAKE)):
            found = await self.exists(kind, name)
            if found is None:
                continue
            if ((found.get("metadata") or {}).get("labels") or {}).get(RUN_LABEL) != RUN:
                raise Precondition(f"{kind.split('.')[0]} {name} is there and not this run's (no label "
                                   f"{RUN_LABEL}: {RUN}): name another --space, or remove it yourself")
            await self.kube.run("delete", kind, name, "--ignore-not-found", f"--wait={str(wait).lower()}")
            removed.append(f"{kind.split('.')[0]} {name}")
        return removed

    # --- the steps

    async def crds(self) -> str:
        wanted = {"airlocks.aisolate.dev": "toolServers", "airlockversions.aisolate.dev": "connector"}
        lacking = []
        for crd, key in wanted.items():
            document = await self.kube.json("get", "customresourcedefinitions", crd, "-o", "json")
            served = [v for v in (document.get("spec") or {}).get("versions") or [] if v.get("served")]
            spec = [((v.get("schema") or {}).get("openAPIV3Schema") or {}).get("properties", {}).get("spec") or {}
                    for v in served]
            if not served or not all(key in (s.get("properties") or {}) for s in spec):
                lacking.append(f"{crd} has no spec.{key}")
        if lacking:
            context = f" --context {self.kube.context}" if self.kube.context else ""
            raise Failed(f"{'; '.join(lacking)}: the API server would drop it from every write. Apply this "
                         f"repository's resource definitions, then run again: kubectl{context} apply --server-side "
                         "--force-conflicts -f crds/")
        return "both served versions hold them"

    async def fake_deployed(self) -> str:
        await self.feed(json.dumps({"apiVersion": "v1", "kind": "List", "items": self.fake()}), "create", "-f", "-")

        async def ready():
            pods = (await self.kube.json("get", "pods", "-l", f"app={FAKE}", "-o", "json", quiet=True)).get("items")
            live = [p for p in pods or [] if not p["metadata"].get("deletionTimestamp")]
            states = [s.get("state") or {} for p in live
                      for s in (p.get("status") or {}).get("containerStatuses") or []]
            ready.seen = {"pods": [p["metadata"]["name"] for p in live], "states": states}
            waiting = [s["waiting"].get("reason") for s in states if s.get("waiting")]
            if any(r in ("ErrImagePull", "ImagePullBackOff", "CreateContainerConfigError") for r in waiting):
                raise Failed(f"the fake's pod cannot start: {waiting}")
            done = [p["metadata"]["name"] for p in live
                    if any(c.get("type") == "Ready" and c.get("status") == "True"
                           for c in (p.get("status") or {}).get("conditions") or [])]
            return done[0] if done else None
        pod, took = await self.until("the fake's pod ready", ready, PULLED)
        return (f"ConfigMap, Deployment ({FAKE_IMAGE}), Service {FAKE}:8080 and NetworkPolicy (the airlock pods on "
                f"8080), labelled {MARK}; its pod {pod} ready after {took:.0f}s")

    async def realm(self) -> str:
        kc, realm = self.keycloak, self.args.realm
        token = await kc.admin()
        self.client_secret = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode("ascii")
        # The secret as it travels to the token endpoint, which a log of the pod's requests would show
        self.client_basic = basic_credentials(CLIENT, self.client_secret)
        HIDDEN.update((self.client_secret, self.client_basic))
        flows_off = {"publicClient": False, "clientAuthenticatorType": "client-secret", "standardFlowEnabled": False,
                     "implicitFlowEnabled": False, "directAccessGrantsEnabled": False,
                     "serviceAccountsEnabled": False}
        # 1 and 2: the confidential client that may exchange, its secret written in the request's body alone
        exchange = await kc.create(token, "clients", {
            "clientId": CLIENT, "description": MARKED, "enabled": True, "protocol": "openid-connect", **flows_off,
            "secret": self.client_secret, "attributes": {"standard.token.exchange.enabled": "true"}})
        # 4: the tool server as a client of its own, and a scope that puts its audience in a token, a default scope of
        # the exchange's client alone
        await kc.create(token, "clients", {"clientId": AUDIENCE, "description": MARKED, "enabled": True,
                                           "protocol": "openid-connect", **flows_off})
        scope = await kc.create(token, "client-scopes", {
            "name": AUDIENCE, "description": MARKED, "protocol": "openid-connect",
            "attributes": {"include.in.token.scope": "false"}})
        await kc.admin_call(token, "POST", f"client-scopes/{scope}/protocol-mappers/models", {
            "name": f"{AUDIENCE}-audience", "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper",
            "config": {"included.client.audience": AUDIENCE, "access.token.claim": "true",
                       "id.token.claim": "false"}})
        await kc.admin_call(token, "PUT", f"clients/{exchange}/default-client-scopes/{scope}")
        # 3: nothing to do: people's tokens name aisolate already
        person = await self.person_token()
        if CLIENT not in audiences(claims_of(person)):
            raise Failed(f"{self.args.person}'s token names {audiences(claims_of(person))} in its aud, not {CLIENT}: "
                         "the realm gives people's tokens no aisolate audience, so no exchange can take them")
        exchanged = await kc.exchange(person, self.client_secret)
        self.tokens.append(exchanged)
        got = claims_of(exchanged)
        said = {"aud": audiences(got), "azp": got.get("azp"), "sub": got.get("sub")}
        if said != {"aud": [AUDIENCE], "azp": CLIENT, "sub": self.person_sub}:
            raise Failed(f"the exchange answered a token with {said}, not aud [{AUDIENCE}] alone, azp {CLIENT} and the "
                         f"person's sub {self.person_sub}")
        return (f"in realm {realm}: client {CLIENT} (confidential, every flow off, standard token exchange on, its "
                f"secret made here, not shown), client {AUDIENCE}, client scope {AUDIENCE} (audience mapper, a default "
                f"scope of {CLIENT} alone), each marked {MARK}; {self.args.person}'s token names aud "
                f"{audiences(claims_of(person))}, azp {claims_of(person).get('azp')}; an exchange for {AUDIENCE} from "
                f"here answers aud {said['aud']}, azp {said['azp']}, sub the person's ({self.person_sub})")

    async def write(self) -> str:
        await self.feed(json.dumps({"apiVersion": "v1", "kind": "List", "items": self.documents()}),
                        "create", "-f", "-")
        airlock = await self.kube.resource("airlocks", AIRLOCK, quiet=True)
        servers = (airlock.get("spec") or {}).get("toolServers")
        if servers != self.documents()[1]["spec"]["toolServers"]:
            raise Failed(f"the Airlock read back holds spec.toolServers {short(servers)}, not what was written")
        if await self.exists("secret", self.secret_name) is not None:
            raise Failed(f"the Secret {self.secret_name} is there already")
        return f"the tool server's Secret {self.secret_name} not written"

    async def invalid_without_secret(self) -> str:
        sentence = (f"AirlockVersion {self.version_name}: toolServers[{TOOL_SERVER}].secretRef: no Secret "
                    f"{self.secret_name} with a clientSecret in the namespace")
        status, took = await self.until("the version Invalid for its absent Secret", self.phase("Invalid", sentence),
                                        120)
        running = await self.still_present()
        if running:
            raise Failed(f"the version is Invalid and still has {running}")
        return f"Invalid after {took:.0f}s: {status.get('problems')}; no Deployment, no Service"

    async def secret_written(self) -> str:
        # create, not apply: apply keeps the whole object, the secret's value with it, in an annotation
        await self.feed(json.dumps({
            "apiVersion": "v1", "kind": "Secret", "type": "Opaque",
            "metadata": {"name": self.secret_name, "labels": {RUN_LABEL: RUN}},
            "data": {"clientSecret": base64.b64encode(self.client_secret.encode("ascii")).decode("ascii")}}),
            "create", "-f", "-")
        written = time.monotonic()

        async def left():
            status = (await self.version()).get("status") or {}
            left.seen = {"phase": status.get("phase"), "problems": status.get("problems")}
            return status if status.get("phase") != "Invalid" else None
        await self.until("the version out of Invalid once its Secret is there", left, SEEN_AGAIN)
        seen = time.monotonic() - written
        return f"Invalid left after {seen:.0f}s; {await self.ready()}"

    async def objects_rendered(self) -> str:
        c, b, name = self.connector, self.borrower, self.objects
        found = []
        service = await self.kube.json("get", "service", name, "-o", "json", quiet=True)
        ports = [(p.get("name"), p.get("port"), p.get("targetPort"), p.get("protocol"))
                 for p in (service.get("spec") or {}).get("ports") or []]
        if ports != [("lending", LENDING_PORT, LENDING_PORT, "TCP")]:
            found.append(f"its Service's ports are {ports}, not lending 8082 alone")
        ingresses = (await self.kube.json("get", "ingresses", "-o", "json", quiet=True)).get("items") or []
        routed = [i["metadata"]["name"] for i in ingresses
                  if ((i["metadata"].get("labels") or {}).get(AIRLOCK_LABEL) == AIRLOCK
                      or f'"name": "{name}"' in json.dumps(i.get("spec") or {}))]
        if routed:
            found.append(f"Ingresses route to it: {routed}")
        deployments = (await self.kube.json("get", "deployments", "-l", self.selector, "-o", "json",
                                            quiet=True)).get("items") or []
        services = (await self.kube.json("get", "services", "-l", self.selector, "-o", "json",
                                         quiet=True)).get("items") or []
        names = sorted({d["metadata"]["name"] for d in deployments} | {s["metadata"]["name"] for s in services})
        if names != [name]:
            found.append(f"its Deployments and Services are {names}, not {name} alone (no {c.mcp_server})")
        deployment = next((d for d in deployments if d["metadata"]["name"] == name), {})
        pod = ((deployment.get("spec") or {}).get("template") or {}).get("spec") or {}
        containers = pod.get("containers") or []
        if [k.get("name") for k in containers] != ["airlock"]:
            found.append(f"its pod's containers are {[k.get('name') for k in containers]}, not airlock alone")
        env = {e.get("name"): e for k in containers for e in k.get("env") or []}
        plain = {"AISOLATE_CONNECTOR_TOOL_SERVER": TOOL_SERVER, "AISOLATE_CONNECTOR_URL": self.args.tool_server_url,
                 "AISOLATE_CONNECTOR_AUDIENCE": AUDIENCE,
                 "AISOLATE_CONNECTOR_MAX_ANSWER_BYTES": str(self.args.max_answer_bytes),
                 "AISOLATE_CONNECTOR_TOKEN_URI": self.token_uri}
        for key, value in plain.items():
            if (env.get(key) or {}).get("value") != value:
                found.append(f"{key} is {short(env.get(key))}, not {value}")
        reference = env.get("AISOLATE_CONNECTOR_CLIENT_SECRET") or {}
        by_ref = ((reference.get("valueFrom") or {}).get("secretKeyRef")) or {}
        if ("value" in reference or (by_ref.get("name"), by_ref.get("key")) != (self.secret_name, "clientSecret")
                or by_ref.get("optional")):
            found.append(f"AISOLATE_CONNECTOR_CLIENT_SECRET is {short(reference)}, not a secretKeyRef to "
                         f"{self.secret_name} clientSecret, not optional")
        for key in ("AISOLATE_LENDING_DIR", "AISOLATE_TOOLS_CALLS_PER_MINUTE", "AISOLATE_TOOLS_PODS"):
            if key not in env:
                found.append(f"no {key}")
        forbidden = sorted(k for k in env if k.startswith(("AISOLATE_LLM", "AISOLATE_DATASOURCE_"))
                           or k in ("AISOLATE_TOOL_SERVER_URL", "AISOLATE_CONVERSATIONS_URL",
                                    "AISOLATE_CONNECTOR_CLIENT_ID"))
        if forbidden:
            found.append(f"its env names {forbidden}")
        if any(self.client_secret in json.dumps(k) for k in containers):
            found.append("its pod template holds the client's secret itself")
        # No other workload is given the Secret: not by env, envFrom or a volume
        others = []
        for kind in ("deployments", "statefulsets", "daemonsets", "jobs", "pods"):
            for item in (await self.kube.json("get", kind, "-o", "json", quiet=True)).get("items") or []:
                labels = (item["metadata"].get("labels") or {})
                if (labels.get(SPACE), labels.get(AIRLOCK_LABEL)) == (c.space, AIRLOCK):
                    continue
                spec = json.dumps(item.get("spec") or {})
                if any(f'"{key}": "{self.secret_name}"' in spec for key in ("name", "secretName")):
                    others.append(f"{kind[:-1]} {item['metadata']['name']}")
        if others:
            found.append(f"other workloads name the Secret {self.secret_name}: {others}")
        policy = await self.kube.json("get", "networkpolicy", name, "-o", "json", quiet=True)
        spec = policy.get("spec") or {}
        canonical = sorted(json.dumps(rule, sort_keys=True) for rule in spec.get("ingress") or [])
        wanted = sorted(json.dumps(rule, sort_keys=True) for rule in (
            {"from": [{"podSelector": {"matchLabels": {AIRLOCK_LABEL: b.airlock, ROLE: "airlock"}}}],
             "ports": [{"port": LENDING_PORT, "protocol": "TCP"}]},
            {"from": [{"namespaceSelector": {}, "podSelector": {"matchLabels": {"aisolate.dev/scraper": "true"}}}],
             "ports": [{"port": MANAGEMENT_PORT, "protocol": "TCP"}]}))
        if canonical != wanted:
            found.append(f"its NetworkPolicy's ingress is {canonical}, not {wanted}")
        reached = [rule for rule in spec.get("egress") or []
                   if any(p.get("port") in (LENDING_PORT, 8081) for p in rule.get("ports") or [])]
        if reached or sorted(spec.get("policyTypes") or []) != ["Egress", "Ingress"]:
            found.append(f"its NetworkPolicy's policyTypes are {spec.get('policyTypes')}, egress to a lending port or "
                         f"an MCP server: {reached}")
        if found:
            raise Failed("; ".join(found))
        return (f"Service {name} lending:8082 alone, no Ingress, no {c.mcp_server}; env: the connector's six, the "
                f"token endpoint {self.token_uri}, the secret by secretKeyRef, no client id, no model, data source, "
                f"MCP server or conversations; no other workload names {self.secret_name}; policy ingress {b.airlock} "
                f"on 8082 and scrapers on 9464 alone, no egress rule naming port 8082 or 8081 "
                f"({len(spec.get('egress') or [])} egress rules)")

    async def borrowed_entry(self) -> str:
        c = self.connector

        async def check():
            entry = self.entry(await self.borrowed())
            # All a log may say of an entry: its members but the secret
            check.seen = entry and {k: v for k, v in entry.items() if k != "secret"}
            return entry
        entry, took = await self.until(f"borrowed.json of {self.borrower.path} naming {c.space}/{AIRLOCK}", check, 120)
        said = {k: v for k, v in entry.items() if k != "secret"}
        wanted = {"space": c.space, "airlock": AIRLOCK, "version": VERSION, "kind": "connector", "url": c.url}
        wrong = {k: said.get(k) for k, v in wanted.items() if said.get(k) != v}
        if wrong:
            raise Failed(f"its entry holds {wrong}, not {({k: wanted[k] for k in wrong})} (the entry: {short(said)})")
        secret = entry.get("secret")
        if not isinstance(secret, str) or not LENDING_SECRET.match(secret):
            raise Failed("its entry's secret is not 43 characters of the base64url alphabet")
        self.lending_secret = secret
        return (f"after {took:.0f}s: kind connector, version {VERSION}, url {c.url}, tools {said.get('tools')}, a "
                "secret of its form (not shown)")

    async def lending_port(self) -> str:
        probe = await self.probe("borrower")
        last = self.lending_secret[-1]
        changed = self.lending_secret[:-1] + ALPHABET[(ALPHABET.find(last) + 1) % len(ALPHABET)]
        HIDDEN.add(changed)
        answers = {}
        for case, secret in (("the secret's last character changed", changed), ("no AIsolate-Lending", None)):
            answers[case] = await self.post(probe, self.headers(secret), LIST)
        wrong = {case: answer for case, answer in answers.items()
                 if (answer["status"], answer["body"]) != (404, NOT_FOUND) or answer["extra"]}
        if wrong:
            raise Failed(f"not the lending port's 404 ({NOT_FOUND}, its framing alone): {short(wrong, 1500)}")
        entered = await self.post(probe, self.headers(self.lending_secret), LIST)
        if entered["status"] != 401:
            raise Failed(f"the right secret without a token: {entered['status']}, not 401: {short(entered, 600)}")
        return (f"from {probe} ({self.borrower.path}'s labels): the changed secret 404, no AIsolate-Lending 404, each "
                f"{NOT_FOUND}, its framing alone; the right secret without a token 401 (headers past the framing: "
                f"{entered['extra']}): it reached the entry")

    async def listed_and_called(self) -> str:
        b = self.borrower
        probe = await self.probe("borrower")
        token = await self.person_token()
        listed = await self.rpc(probe, {"jsonrpc": "2.0", "id": 1, "method": "tools/list"}, token)
        names = [t.get("name") for t in listed.get("tools") or [] if isinstance(t, dict)]
        if sorted(names) != sorted(OFFERED):
            raise Failed(f"tools/list lists {names}, not {OFFERED} (lent {TOOLS}; the server marks {OFFERED})")
        result = await self.rpc(probe, {"jsonrpc": "2.0", "id": 2, "method": "tools/call",
                                        "params": {"name": SEARCH, "arguments": QUERY}}, token)
        structured = result.get("structuredContent")
        if not isinstance(structured, dict):
            text = next((c.get("text") for c in result.get("content") or [] if isinstance(c, dict)), None)
            try:
                structured = json.loads(text) if text else None
            except ValueError:
                structured = None
        columns = list(FOUND[0])
        if not isinstance(structured, dict) or result.get("isError"):
            raise Failed(f"tools/call {SEARCH} answered {short(result, 900)}, no result of rows")
        rows = [r if isinstance(r, dict) else dict(zip(columns, r, strict=False)) for r in structured.get("rows") or []]
        wanted = {"entity": SEARCH, "row_count": len(FOUND), "columns": columns, "truncated": False, "labels": None,
                  "data_source": TOOL_SERVER}
        wrong = {k: structured.get(k) for k, v in wanted.items() if structured.get(k) != v}
        if wrong or rows != FOUND:
            raise Failed(f"tools/call {SEARCH} {QUERY} answered {short(structured, 900)}: {wrong or 'other rows'}, "
                         f"not {wanted} and the rows {FOUND}")

        # The fake's lines: one a request it received, written before its answer
        async def fake_saw():
            fake_saw.seen = await self.fake_lines()
            return fake_saw.seen if any(seen.get("method") == "tools/call" for seen in fake_saw.seen) else None
        requests, _ = await self.until("the fake's line of the call", fake_saw, 15, every=1)
        strays = [line for line in requests if audiences(line) != [AUDIENCE] or line.get("azp") != CLIENT
                  or line.get("sub") != self.person_sub or line.get("status") not in (200, 202)]
        named = sorted({h for line in requests for h in line.get("headers") or []})
        leaked = [h for h in named if h.startswith("aisolate-") or h in ("tracestate", "baggage")]
        unversioned = [line.get("method") for line in requests if line.get("method") != "initialize"
                       and "mcp-protocol-version" not in (line.get("headers") or [])]
        methods = Counter(line.get("method") for line in requests)
        calls = [line.get("tool") for line in requests if line.get("method") == "tools/call"]
        if (strays or leaked or unversioned or calls != [SEARCH] or methods["tools/list"] != 2
                or not methods["initialize"] or methods["initialize"] != methods["notifications/initialized"]):
            raise Failed(f"the fake's lines: {short(requests, 2500)}; not aud [{AUDIENCE}], azp {CLIENT}, sub "
                         f"{self.person_sub}, 200 or 202: {len(strays)}; AIsolate-, tracestate or baggage headers: "
                         f"{leaked}; no MCP-Protocol-Version after initialize: {unversioned}; calls {calls}, not "
                         f"[{SEARCH}]; methods {dict(methods)}: two lists, a handshake for each initialize")

        # The connector's line of the call, on its stdout
        async def connector_wrote():
            pods, text = await self.connector_log()
            calls = [written for written in json_lines(text) if written.get("event") == "tool_call"]
            connector_wrote.seen = {"pods": pods, "tool_call lines": calls}
            return calls or None
        found, _ = await self.until("the connector's tool_call line", connector_wrote, 15, every=1)
        said = found[0] if len(found) == 1 else {}
        entry = (said.get("tools") or [{}])[0] if isinstance(said.get("tools"), list) else {}
        wanted_line = {"user": self.person_email, "client": PERSON_CLIENT,
                       "borrower": {"space": b.space, "airlock": b.airlock, "version": b.name}, "text": "clear",
                       "tool_server": TOOL_SERVER, "outcome": "answered"}
        wanted_entry = {"name": SEARCH, "args": QUERY, "data_source": TOOL_SERVER, "rows": len(FOUND),
                        "passages": None, "truncated": False, "error": None}
        wrong = ({k: said.get(k) for k, v in wanted_line.items() if said.get(k) != v}
                 | {f"tools[0].{k}": entry.get(k) for k, v in wanted_entry.items() if entry.get(k) != v})
        if len(found) != 1 or wrong:
            raise Failed(f"the connector's tool_call lines: {short(found, 2500)}; not one with {wanted_line} and an "
                         f"entry with {wanted_entry}: {wrong}")
        return (f"tools/list {names} (not delete_minute); tools/call {SEARCH} {json.dumps(QUERY)}: {len(FOUND)} rows "
                f"{[r['id'] for r in rows]}, columns {columns}, data_source {TOOL_SERVER}, truncated false. The fake "
                f"received {len(requests)} requests ({', '.join(f'{m} {n}' for m, n in methods.items())}), each with "
                f"aud [{AUDIENCE}], azp {CLIENT}, the person's sub; header names {named}. The connector's line: "
                f"tool_call, user {said.get('user')}, client {said.get('client')}, borrower "
                f"{b.space}/{b.airlock}/{b.name}, tool_server {TOOL_SERVER}, outcome answered, {SEARCH} rows "
                f"{entry.get('rows')}, rows_hash {str(entry.get('rows_hash'))[:16]}…, description_hash "
                f"{str(entry.get('description_hash'))[:16]}…, trace {said.get('trace_id')}")

    async def network(self) -> str:
        tool_server, model = self.args.tool_server_url, f"http://{self.args.model_host}/"
        connector = await self.probe("connector")
        borrower = await self.probe("borrower")
        token = await self.person_token()
        seen = {
            "connector to the fake": await self.reach(connector, tool_server, f"Authorization: Bearer {token}\n", LIST),
            "connector to the model": await self.reach(connector, model),
            "borrower to the model": await self.reach(borrower, model),
            "borrower to the fake": await self.reach(borrower, tool_server, f"Authorization: Bearer {token}\n", LIST),
        }
        answered = {k: v for k, v in seen.items() if not v.startswith("no answer")}
        if (seen["connector to the fake"] != "401" or set(answered) != {"connector to the fake",
                                                                       "borrower to the model"}):
            raise Failed(f"seen {seen}: wanted the connector's probe to get the fake's 401 (the person's own token) "
                         "and no answer from the model, the borrower's probe an answer from its model and none from "
                         "the fake")
        dropped = await self.drop_probes()
        return (f"from {connector} (the connector's labels): {tool_server} 401, the fake refusing the person's own "
                f"token; {model} {seen['connector to the model']}. From {borrower} (the borrower's): {model} "
                f"{seen['borrower to the model']}; {tool_server} {seen['borrower to the fake']}. Each closed path open "
                f"from the other probe; the probes {', '.join(dropped)} deleted")

    async def logs_clean(self) -> str:
        pods, text = await self.connector_log()
        fake = await self.fake_log()
        signatures = [signature(t) for t in self.tokens]
        held = {"one of the person's tokens": any(t in text for t in self.tokens),
                "a token's signature alone": any(s in text for s in signatures),
                "the client's secret": self.client_secret in text,
                "the client's Basic credentials": self.client_basic in text,
                "the lending's secret": self.lending_secret in text,
                "text of a JWT's form": JWT.search(text) is not None}
        found = [what for what, there in held.items() if there]
        in_fake = [what for what, there in {"one of the person's tokens": any(t in fake for t in self.tokens),
                                            "a token's signature alone": any(s in fake for s in signatures),
                                            "text of a JWT's form": JWT.search(fake) is not None}.items() if there]
        if found or in_fake:
            # Named, never shown
            raise Failed(f"the connector's log holds {found or 'none of them'}; the fake's {in_fake or 'none'}")
        return (f"{len(text.splitlines())} lines of {', '.join(pods)} hold none of the person's {len(self.tokens)} "
                f"tokens the run held nor their signatures alone, the client's secret, its Basic credentials, the "
                f"lending's secret, nor any text of a JWT's form; the fake's {len(fake.splitlines())} lines hold no "
                "token and no signature")

    async def patch_url(self, frm: str, to: str) -> None:
        await self.kube.run("patch", "airlocks.aisolate.dev", AIRLOCK, "--type", "json", "-p", json.dumps([
            {"op": "test", "path": "/spec/toolServers/0/id", "value": TOOL_SERVER},
            {"op": "test", "path": "/spec/toolServers/0/url", "value": frm},
            {"op": "replace", "path": "/spec/toolServers/0/url", "value": to}]))

    async def unmapped(self) -> str:
        host = urlsplit(self.args.unmapped_url).hostname
        sentence = (f"AirlockVersion {self.version_name}: toolServers[{TOOL_SERVER}].url: the host {host} is not "
                    "allowed: the admin maps it in platform.egress.hosts or proxies it in "
                    "platform.egress.proxy.domains")
        started = time.monotonic()
        await self.patch_url(self.args.tool_server_url, self.args.unmapped_url)
        _, took = await self.until("the version Invalid for its unmapped host", self.phase("Invalid", sentence), GONE)
        gone = await self.torn_down(started)
        return f"Invalid after {took:.0f}s with the host's sentence; Deployment and Service gone after {gone:.0f}s"

    async def url_restored(self) -> str:
        await self.patch_url(self.args.unmapped_url, self.args.tool_server_url)
        return await self.ready()

    async def other_tool_server(self) -> str:
        sentence = f"spec.connector.toolServer {OTHER_TOOL_SERVER} is no tool server of this airlock"
        started = time.monotonic()
        await self.kube.run("patch", "airlockversions.aisolate.dev", self.version_name, "--type", "merge", "-p",
                            json.dumps({"spec": {"connector": {"toolServer": OTHER_TOOL_SERVER}}}))
        status, took = await self.until(f"the version Invalid for the tool server {OTHER_TOOL_SERVER}",
                                        self.phase("Invalid", sentence, ending=True), GONE)
        gone = await self.torn_down(started)
        said = next(p for p in status.get("problems") or [] if p.endswith(sentence))
        return f"Invalid after {took:.0f}s: {said!r}; Deployment and Service gone after {gone:.0f}s"

    async def tool_server_restored(self) -> str:
        await self.kube.run("patch", "airlockversions.aisolate.dev", self.version_name, "--type", "merge", "-p",
                            json.dumps({"spec": {"connector": {"toolServer": TOOL_SERVER}}}))
        return await self.ready()

    async def cleaned(self) -> str:
        removed = await self.remove(wait=True)
        realm = await self.keycloak.remove()

        async def check():
            check.seen = {"entry": bool(self.entry(await self.borrowed())), "still": await self.still_present()}
            return True if check.seen == {"entry": False, "still": []} else None
        _, took = await self.until(f"borrowed.json of {self.borrower.path} without {AIRLOCK}, the connector's "
                                   "objects gone", check, 120)
        return (f"deleted {', '.join(removed)}; in realm {self.args.realm} the {', the '.join(realm)}; after "
                f"{took:.0f}s borrowed.json names no {AIRLOCK}, no Deployment left")

    # --- a FAIL

    async def diagnose(self) -> None:
        print("--- the cluster at the failure")
        try:
            for kind, name in (("airlockversions", self.version_name), ("airlocks", AIRLOCK)):
                found = await self.exists(f"{kind}.aisolate.dev", name)
                status = (found or {}).get("status") or {}
                print(scrub(f"{kind} {name}: " + ("absent" if found is None else json.dumps(
                    {k: status.get(k) for k in ("phase", "problems", "readyReplicas", "revision")}))))
            pods = await self.kube.run("get", "pods", "-l", self.selector, "-o", "wide", quiet=True)
            print(scrub(pods).rstrip() or "the connector's pods: none")
            logs = await self.kube.run("logs", f"deployment/{self.args.release}-controller", "--tail=400", quiet=True)
            mine = [line for line in logs.splitlines() if AIRLOCK in line or self.connector.space in line][-20:]
            print(f"the controller's last lines about {self.connector.space}:")
            print(scrub("\n".join(mine)) or "(none)")
        except Failed as failure:
            print(scrub(f"(could not read the cluster: {failure})"))
        for what, read in (("the connector's", self.connector_log), ("the fake's", self.fake_log)):
            try:
                text = await read()
                text = text[1] if isinstance(text, tuple) else text
                print(f"{what} last lines:")
                print(scrub("\n".join(text.splitlines()[-30:])) or "(none)")
            except Failed as failure:
                print(scrub(f"(could not read {what} log: {failure})"))


async def step(run: Run, title: str, work) -> None:
    """One PASS or FAIL line; the step's log only when it fails."""
    LOG.clear()
    started = time.monotonic()
    try:
        detail = await work()
    # Whatever stopped the step is its FAIL, shown with what it said: an assertion's sentence, else the trace.
    except Exception as failure:
        print(f"FAIL {title} ({time.monotonic() - started:.0f}s)")
        if LOG:
            print(scrub("\n".join(LOG)))
        if isinstance(failure, Failed):
            print(scrub(f"{datetime.now(UTC):%H:%M:%S} {failure}"))
        else:
            print(scrub("".join(traceback.format_exception(failure))))
        await run.diagnose()
        raise Stop from failure
    print(scrub(f"PASS {title}: {detail} ({time.monotonic() - started:.0f}s)"), flush=True)


def mapping(args: argparse.Namespace, host: str) -> str:
    """The helm command that maps the fake's host, keeping the install's values."""
    key = "platform.egress.hosts." + host.replace(".", "\\.")
    return (f"helm upgrade {args.release} <the chart's repository>/chart -n {args.namespace} --reuse-values --wait "
            f"--set-json '{key}.namespaceSelector={{\"kubernetes.io/metadata.name\":\"{args.namespace}\"}}' "
            f"--set-json '{key}.podSelector={{\"app\":\"{FAKE}\"}}' --set '{key}.port=8080'")


def decoded(data: dict, key: str) -> str:
    try:
        return base64.b64decode(data.get(key) or "").decode("utf-8")
    except (ValueError, TypeError):
        return ""


async def prepare(args: argparse.Namespace) -> Run:
    if not shutil.which("kubectl"):
        raise Precondition("needs kubectl on the PATH")
    if not SLUG.match(args.space):
        raise Precondition(f"--space {args.space}: a space's id is 2 to 41 lowercase letters, digits or -")
    kube = Kube(args.namespace, args.kube_context)
    keycloak = None
    try:
        match = PATH.match(args.borrower)
        if not match:
            raise Precondition(f"--borrower {args.borrower}: expected <space>/<airlock>/<version>")
        borrower = Version("borrower", *match.groups())
        if borrower.space == args.space or borrower.airlock == AIRLOCK:
            raise Precondition(f"--borrower {args.borrower} is the run's own space or airlock")
        run = Run(args, kube, borrower, Version("connector", args.space, AIRLOCK, VERSION),
                  f"{args.space}-{AIRLOCK}-ts-{TOOL_SERVER}")
        document = await run.exists("airlockversions.aisolate.dev", f"{borrower.airlock}-{borrower.name}")
        airlock = await run.exists("airlocks.aisolate.dev", borrower.airlock)
        spec = (document or {}).get("spec") or {}
        if document is None or ((airlock or {}).get("spec") or {}).get("space") != borrower.space:
            raise Precondition(f"no version {borrower.path} (AirlockVersion {borrower.airlock}-{borrower.name} of an "
                               f"Airlock in space {borrower.space})")
        if "gateway" in spec or "connector" in spec or spec.get("draft") is not None:
            raise Precondition(f"{borrower.path} is no chat version: a gateway, a connector or a draft borrows nothing")
        if ((document.get("status") or {}).get("phase")) != "Ready":
            raise Precondition(f"{borrower.path} is {(document.get('status') or {}).get('phase')}, not Ready")
        if await run.exists("secret", borrower.lending_secret) is None:
            raise Precondition(f"{borrower.path} has no lending Secret {borrower.lending_secret}")
        for url, option in ((args.tool_server_url, "--tool-server-url"), (args.unmapped_url, "--unmapped-url"),
                            (f"http://{args.model_host}/", "--model-host"),
                            (args.users_token_url or "http://port-forward/", "--users-token-url")):
            if not urlsplit(url).hostname:
                raise Precondition(f"{option} {url}: no host")
        # The fake's host, mapped: the controller's settings, which its pod template carries, name it
        host = urlsplit(args.tool_server_url).hostname
        controller = await run.exists("deployment", f"{args.release}-controller")
        if controller is None:
            raise Precondition(f"no Deployment {args.release}-controller: name the install's Helm release (--release)")
        settings = ((((controller.get("spec") or {}).get("template") or {}).get("metadata") or {}).get("annotations")
                    or {}).get("aisolate.dev/settings") or ""
        if f'"[{host}]":' not in settings:
            raise Precondition(f"the install maps no host {host} (platform.egress.hosts), so the controller holds the "
                               f"connector back. Map it, then run again: {mapping(args, host)}")
        # The chart's Keycloak: its passwords into this process, then the run's port-forward
        if await run.exists("service", args.keycloak_service) is None:
            raise Precondition(f"no Service {args.keycloak_service}: the run needs the chart's Keycloak "
                               "(--keycloak-service)")
        data = ((await run.exists("secret", KEYCLOAK_SECRET)) or {}).get("data") or {}
        admin_password = decoded(data, "admin-password")
        run.person_password = os.environ.get("E2E_PERSON_PASSWORD") or decoded(data, f"{args.person}-password")
        if not admin_password or not run.person_password:
            raise Precondition(f"the Secret {KEYCLOAK_SECRET} holds no admin-password"
                               + ("" if os.environ.get("E2E_PERSON_PASSWORD") else
                                  f" or no {args.person}-password (or set E2E_PERSON_PASSWORD)"))
        HIDDEN.update((admin_password, run.person_password))
        keycloak = Keycloak(kube, args.keycloak_service, args.realm, admin_password)
        await keycloak.start()
        run.keycloak = keycloak
        run.users_token_url = (args.users_token_url
                               or f"{keycloak.base}/realms/{args.realm}/protocol/openid-connect/token")
        # The realm's objects judged first: a realm that holds an install's own client stops the run before anything
        # of an earlier run is deleted
        await keycloak.owned(await keycloak.admin())
        removed = await run.remove(wait=True)
        removed += [f"in realm {args.realm} the {what}" for what in await keycloak.remove()]
        if removed:
            run.notes.append(f"removed what an earlier run left: {', '.join(removed)}")
        probes = await kube.run("get", "pods", "-l", f"{RUN_LABEL}={RUN}", "-o", "name", quiet=True)
        for pod in probes.split():
            await kube.run("delete", pod, "--ignore-not-found", "--wait=false")
            run.notes.append(f"removed an earlier run's probe {pod}")
        return run
    except (Failed, Precondition) as unmet:
        if keycloak:
            await keycloak.stop()
        raise Precondition(str(unmet)) from None


async def main() -> None:
    parser = argparse.ArgumentParser(description="A connector on a cluster: its pod, its Service, its policy, its "
                                                 "Invalid states, and a list and a call through it to a fake tool "
                                                 "server, its token exchanged at the chart's Keycloak (see the "
                                                 "header).")
    parser.add_argument("--namespace", default="aisolate-e2e", help="the install's namespace (default: aisolate-e2e)")
    parser.add_argument("--borrower", default="hr-space/hr-contracts/v1", metavar="SPACE/AIRLOCK/VERSION",
                        help="the borrowing version (default: hr-space/hr-contracts/v1, run.sh's airlock)")
    parser.add_argument("--space", default="connector-e2e", help="the run's own Space (default: connector-e2e)")
    parser.add_argument("--tool-server-url", default="",
                        help="the fake's address, a mapped host (default: http://connector-tool-server.<namespace>"
                             ".svc:8080/mcp)")
    parser.add_argument("--unmapped-url", default="https://unmapped.connector-e2e.invalid/mcp",
                        help="an address whose host the install does not map")
    parser.add_argument("--model-host", default="", metavar="HOST:PORT",
                        help="a model the borrower reaches and the connector must not (default: llm-stub.<namespace>"
                             ".svc:8080)")
    parser.add_argument("--keycloak-service", default="keycloak", help="the chart's Keycloak Service (default: "
                                                                       "keycloak)")
    parser.add_argument("--realm", default="acme", help="the users realm (default: acme)")
    parser.add_argument("--person", default="john", help="a person with the role employee (default: john); the "
                                                         "password: E2E_PERSON_PASSWORD, else the keycloak Secret's")
    parser.add_argument("--users-token-url", default="",
                        help="where the person signs in (default: the realm's token endpoint on the port-forward)")
    parser.add_argument("--max-answer-bytes", type=int, default=262144,
                        help="the install's platform.connectors.maxAnswerBytes (default: 262144)")
    parser.add_argument("--release", default="aisolate", help="the install's Helm release (default: aisolate)")
    parser.add_argument("--kube-context", default="", help="kubectl's context (default: the current one)")
    parser.add_argument("--keep", action="store_true", help="leave what the run wrote and made")
    args = parser.parse_args()
    args.tool_server_url = args.tool_server_url or f"http://{FAKE}.{args.namespace}.svc:8080/mcp"
    args.model_host = args.model_host or f"llm-stub.{args.namespace}.svc:8080"
    try:
        run = await prepare(args)
    except Precondition as unmet:
        print(f"{sys.argv[0]}: {scrub(str(unmet))}", file=sys.stderr)
        sys.exit(2)
    try:
        await steps(run)
    finally:
        await run.keycloak.stop()


async def steps(run: Run) -> None:
    args = run.args
    began = time.monotonic()
    c, b = run.connector, run.borrower
    print(f"a connector on namespace {args.namespace}: {c.space}/{AIRLOCK}/{VERSION}, its tool server {TOOL_SERVER} at "
          f"{args.tool_server_url} (the fake, {AUDIENCE}) with the Secret {run.secret_name}, lending "
          f"{', '.join(TOOLS)} to {b.space}/{b.airlock}; the borrower {b.path}; the person {args.person} of realm "
          f"{args.realm}")
    for note in run.notes:
        print(scrub(f"note: {note}"))
    try:
        await step(run, "1. the resource definitions hold spec.toolServers and spec.connector", run.crds)
        await step(run, f"2. the fake tool server {FAKE} deployed", run.fake_deployed)
        await step(run, f"3. realm {args.realm}: the exchange's client {CLIENT}, the tool server {AUDIENCE} and its "
                        "audience scope, and an exchange that answers a token for it alone", run.realm)
        await step(run, f"4. Space {c.space}, Airlock {AIRLOCK} (tool server {TOOL_SERVER}, lending {VERSION}'s "
                        f"{', '.join(TOOLS)} to {b.space}/{b.airlock}) and AirlockVersion {run.version_name} written",
                   run.write)
        await step(run, "5. without its Secret: Invalid, the Secret's sentence, nothing of it running",
                   run.invalid_without_secret)
        await step(run, f"6. the Secret {run.secret_name} written (clientSecret, the client's secret of step 3, not "
                        f"shown): seen within {SEEN_AGAIN}s, Ready and its pod ready", run.secret_written)
        await step(run, "7. its Service, Ingress, MCP server, env and NetworkPolicy", run.objects_rendered)
        await step(run, f"8. borrowed.json of {b.path} names {AIRLOCK}, kind connector, at {c.url}",
                   run.borrowed_entry)
        await step(run, "9. POST /lending/mcp from a pod with the borrower's labels: 404 with the secret changed and "
                        "without one, 401 with the right one and no token", run.lending_port)
        await step(run, f"10. as {args.person}, through the connector: tools/list offers the marked tools alone, "
                        f"tools/call {SEARCH} answers rows; the fake saw its own token, the connector wrote its line",
                   run.listed_and_called)
        await step(run, "11. the connector's labels reach the fake and not the model; the borrower's the reverse",
                   run.network)
        await step(run, "12. the connector's log holds no token and no secret", run.logs_clean)
        await step(run, f"13. the tool server at {args.unmapped_url}: Invalid with the host's sentence, its Deployment "
                        f"and Service gone within {GONE}s", run.unmapped)
        await step(run, "14. the tool server's URL restored: Ready again", run.url_restored)
        await step(run, f"15. connector.toolServer {OTHER_TOOL_SERVER}: Invalid, no tool server of this airlock, its "
                        f"Deployment and Service gone within {GONE}s", run.other_tool_server)
        await step(run, f"16. connector.toolServer {TOOL_SERVER} restored: Ready again", run.tool_server_restored)
        if not args.keep:
            await step(run, f"17. what the run wrote deleted, the fake and the realm's objects with it; borrowed.json "
                            f"of {b.path} drops {AIRLOCK}", run.cleaned)
    except Stop:
        if args.keep:
            print(f"left behind (--keep): Space {c.space}, Airlock {AIRLOCK}, AirlockVersion {run.version_name}, the "
                  f"Secret {run.secret_name}, the fake {FAKE}, the probes and in realm {args.realm} the clients "
                  f"{CLIENT} and {AUDIENCE} and the client scope {AUDIENCE}, as the FAIL found them")
        else:
            try:
                removed = await run.drop_probes() + await run.remove(wait=False)
                removed += [f"in realm {args.realm} the {what}" for what in await run.keycloak.remove()]
                print(f"after the FAIL: deleted {', '.join(removed) or 'nothing'}, not waited for")
            except (Failed, Precondition) as failure:
                print(scrub(f"after the FAIL, could not delete what the run made: {failure}"))
        sys.exit(1)
    left = (f"Space {c.space}, Airlock {AIRLOCK}, AirlockVersion {run.version_name}, the Secret {run.secret_name}, the "
            f"fake {FAKE} and in realm {args.realm} the clients {CLIENT} and {AUDIENCE} and the client scope "
            f"{AUDIENCE} (--keep)" if args.keep else "nothing")
    print(f"PASS a connector on a cluster ({time.monotonic() - began:.0f}s); left behind: {left}")


if __name__ == "__main__":
    # A line at a time into a pipe too, so that a run watched through tee shows its steps as they end
    sys.stdout.reconfigure(line_buffering=True)
    asyncio.run(main())
