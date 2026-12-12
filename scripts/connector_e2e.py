# What a connector's end-to-end runs share: scripts/e2e-connector.py (a connector on an install without a backend) and
# scripts/e2e-connector-answer.py (a connector's answer end to end on an install with the backend), which import it
# from their own directory, as the lending runs import scripts/lending_e2e.py. Nothing here runs on its own.
#
# Keycloak: the identity provider's HTTP API from the run's process, through a port-forward to the chart's Keycloak:
# the master realm's admin REST API, where it applies the four steps of docs/install.md (A connector's identity
# provider) in the users realm (Keycloak.four_steps), and the users realm's token endpoint, where the run asks an
# exchange as the connector asks it. Every object the steps make carries the run's mark in its description, and an
# object of those names without it is an install's, which is never touched (foreign).
#
# The fake tool server: scripts/connector_tool_server.py, run from a ConfigMap on python:3.13-slim pinned by digest,
# its ConfigMap, Deployment, Service and NetworkPolicy labelled with the run's mark (fake_objects), deployed and waited
# for (deploy_fake), and its stdout read back, one JSON line a request (fake_log, fake_lines). UNMARKED, the tools it
# lists without the read-only mark, is an env of its Deployment, which a run sets and takes away.
#
# What an answer is judged by: the evidence frames by tool, the done frame's sourced figures and quoted quotes of some
# evidence, the JSON document's evidence and their outside, an exchange line's unavailable tools and the fake's request
# lines whose token is not one of its own (the answer's readers below).
#
# The standard library alone, so that scripts/test_connector_e2e.py runs under libs/sdk-python's environment (the
# pythonTest task). No token, secret or password is printed: whatever a run prints goes through lending_e2e.scrub, and
# every token and secret made or read here is added to lending_e2e.HIDDEN.
# Checked with uvx ruff@0.17.6 check scripts/.
import asyncio
import base64
import hashlib
import html
import json
import re
import secrets
import subprocess
import time
import urllib.error
import urllib.request
from collections.abc import Awaitable, Callable, Iterable
from dataclasses import dataclass
from email.message import Message
from pathlib import Path
from urllib.parse import parse_qs, quote_plus, urlencode, urlsplit, urlunsplit

from lending_e2e import HIDDEN, JWT, Failed, Kube, Precondition, claims_of, log, short

# The tool server's audience: the fake's, the realm's client and the client scope that puts it in a token
AUDIENCE = "archive-api"
# The exchange's client: the tool server names no clientId, so the pod's one accepted audience
CLIENT = "aisolate"
# The chart's users realm's chat client, which may sign a person in with a password
PERSON_CLIENT = "aisolate-chat"
# The master realm's admin the chart bootstraps, and the Secret of the chart's Keycloak passwords
ADMIN = "admin"
KEYCLOAK_SECRET = "keycloak"
# The label that marks a run's objects on the cluster, its value the run's name; the realm's carry it in their
# description as <label>=<run>
RUN_LABEL = "e2e.aisolate.dev/run"
# The fake tool server: the name of its ConfigMap, Deployment, Service and NetworkPolicy and of its pods' label, and
# its script
FAKE = "connector-tool-server"
FAKE_FILE = Path(__file__).resolve().parent / "connector_tool_server.py"
FAKE_IMAGE = "python:3.13-slim@sha256:168d3a5d10f2152f8e8d77b6843ac82c22a846cfefeef7afdf9aa630404e82a7"
FAKE_PORT = 8080
# How long the kubelet may take to pull the fake's image and start its pod
PULLED = 180
# A pod that cannot start, and will not without a change
STUCK = ("ErrImagePull", "ImagePullBackOff", "CreateContainerConfigError")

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


def mark_of(run: str) -> str:
    """What marks a run's objects in the realm, in their description: the cluster's label, written as one."""
    return f"{RUN_LABEL}={run}"


def foreign(found: Iterable[tuple[str, str, str, str]], mark: str) -> list[str]:
    """The realm's objects, (path, id, name, description), that do not carry the run's mark, each as a sentence names
    it: an install's, never to be touched."""
    return [f"{path[:-1].replace('-', ' ')} {name}" for path, _, name, description in found if mark not in description]


async def until(what: str, check: Callable[[], Awaitable], seconds: float, every: float = 2):
    """Calls ``check`` (awaited) every few seconds until it answers something other than None, up to ``seconds``; its
    answer and the seconds it took. At the deadline, Failed naming ``what`` and the last thing seen, which ``check``
    keeps in its ``seen`` attribute when it has one."""
    started = time.monotonic()
    while True:
        answer = await check()
        if answer is not None:
            return answer, time.monotonic() - started
        if time.monotonic() - started > seconds:
            seen = short(getattr(check, "seen", None), 900)
            raise Failed(f"{what}: not within {seconds:.0f} s; last seen {seen}")
        await asyncio.sleep(every)


async def feed(kube: Kube, stdin: str, *words: str) -> str:
    """kubectl with ``stdin`` on its standard input, where a secret may travel: the command is logged, never what it is
    fed."""
    command = kube.command(*words)
    log("$ " + " ".join(command) + " < (standard input)")
    try:
        done = await asyncio.to_thread(subprocess.run, command, input=stdin, check=False, capture_output=True,
                                       text=True, timeout=120)
    except subprocess.TimeoutExpired:
        raise Failed(f"kubectl {' '.join(words[:3])}… gave no answer in 120 s") from None
    if done.returncode != 0:
        raise Failed(f"kubectl {' '.join(words[:3])}… exited {done.returncode}: {short(done.stderr.strip(), 600)}")
    return done.stdout


# --- the fake tool server

def fake_objects(run: str, audience: str = AUDIENCE, unmarked: Iterable[str] = ()) -> list[dict]:
    """The fake tool server's objects, each labelled with the run: the script, its one pod as restricted as a probe
    (non-root, seccomp RuntimeDefault, no privilege escalation, every capability dropped, as the namespace's restricted
    Pod Security asks), its Service, and a policy that admits the airlock pods on its port alone, as the stub model's
    does, so that what keeps a pod from it is that pod's own policy. ``unmarked``: the tools it lists without the
    read-only mark (UNMARKED), none by default."""
    labels = {RUN_LABEL: run, "app": FAKE}
    meta = {"name": FAKE, "labels": labels}
    env = [{"name": "PORT", "value": str(FAKE_PORT)}, {"name": "AUDIENCE", "value": audience}]
    if unmarked := sorted(set(unmarked)):
        env.append({"name": "UNMARKED", "value": ",".join(unmarked)})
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
                    "env": env,
                    "ports": [{"name": "http", "containerPort": FAKE_PORT}],
                    "readinessProbe": {"tcpSocket": {"port": FAKE_PORT}, "periodSeconds": 2},
                    "resources": {"requests": {"cpu": "10m", "memory": "32Mi"}, "limits": {"memory": "128Mi"}},
                    "securityContext": {"allowPrivilegeEscalation": False, "readOnlyRootFilesystem": True,
                                        "capabilities": {"drop": ["ALL"]}},
                    "volumeMounts": [{"name": "script", "mountPath": "/srv", "readOnly": True}]}],
                "volumes": [{"name": "script", "configMap": {"name": FAKE}}]}}}},
        {"apiVersion": "v1", "kind": "Service", "metadata": meta, "spec": {
            "selector": {"app": FAKE}, "ports": [{"name": "http", "port": FAKE_PORT, "targetPort": FAKE_PORT}]}},
        {"apiVersion": "networking.k8s.io/v1", "kind": "NetworkPolicy", "metadata": meta, "spec": {
            "podSelector": {"matchLabels": {"app": FAKE}}, "policyTypes": ["Ingress"],
            "ingress": [{"from": [{"podSelector": {"matchLabels": {"aisolate.dev/role": "airlock"}}}],
                         "ports": [{"port": FAKE_PORT, "protocol": "TCP"}]}]}},
    ]


async def fake_pods(kube: Kube) -> list[dict]:
    """The fake's pods that are not going away."""
    pods = (await kube.json("get", "pods", "-l", f"app={FAKE}", "-o", "json", quiet=True)).get("items") or []
    return [p for p in pods if not p["metadata"].get("deletionTimestamp")]


async def fake_ready(kube: Kube, replacing: str = "") -> tuple[str, float]:
    """Waits until one pod of the fake is ready, its Deployment rolled out whole, no other pod of it left but one going
    away, and that pod not ``replacing``, the one a restart replaces: its name and the seconds it took. Read its log by
    that name (fake_log): kubectl logs deployment/… may pick the pod that goes away."""
    async def ready():
        live = await fake_pods(kube)
        states = [s.get("state") or {} for p in live for s in (p.get("status") or {}).get("containerStatuses") or []]
        ready.seen = {"pods": [p["metadata"]["name"] for p in live], "states": states}
        waiting = [s["waiting"].get("reason") for s in states if s.get("waiting")]
        if any(reason in STUCK for reason in waiting):
            raise Failed(f"the fake's pod cannot start: {waiting}")
        done = [p["metadata"]["name"] for p in live
                if any(c.get("type") == "Ready" and c.get("status") == "True"
                       for c in (p.get("status") or {}).get("conditions") or [])]
        # One pod alone: a restart is over once the pod before it is going away, so that a request reaches the new one
        return done[0] if len(done) == 1 and len(live) == 1 and done[0] != replacing else None
    return await until("the fake's pod ready, alone", ready, PULLED)


async def deploy_fake(kube: Kube, run: str, unmarked: Iterable[str] = ()) -> tuple[str, float]:
    """The fake's objects created (kubectl create, from its standard input) and its pod ready: its name and the
    seconds it took."""
    await feed(kube, json.dumps({"apiVersion": "v1", "kind": "List", "items": fake_objects(run, unmarked=unmarked)}),
               "create", "-f", "-")
    return await fake_ready(kube)


async def fake_log(kube: Kube, pod: str = "") -> str:
    """The log of the fake's pod ``pod``, or of the one its Deployment names (any of its pods, during a restart)."""
    return await kube.run("logs", f"pod/{pod}" if pod else f"deployment/{FAKE}", "--tail=-1", quiet=True)


async def fake_lines(kube: Kube, pod: str = "") -> list[dict]:
    """The fake's request lines, one a request, in order; its start line, which names what it listens with, aside."""
    return [line for line in json_lines(await fake_log(kube, pod)) if "http" in line]


async def fake_start(kube: Kube, pod: str = "") -> dict:
    """The fake's start line: the port, the audience and the tools it lists unmarked."""
    return next((line for line in json_lines(await fake_log(kube, pod)) if "listening" in line), {})


# --- what a run's logs must not hold

async def pod_logs(kube: Kube, selector: str) -> tuple[list[str], str]:
    """Every container's log of each pod the label selector names, the one before a restart too: the pods' names and
    the text, kept in this process."""
    pods = (await kube.json("get", "pods", "-l", selector, "-o", "json", quiet=True)).get("items") or []
    texts = []
    for pod in pods:
        name = pod["metadata"]["name"]
        texts.append(await kube.run("logs", f"pod/{name}", "--all-containers", "--tail=-1", quiet=True))
        if any(s.get("restartCount") for s in (pod.get("status") or {}).get("containerStatuses") or []):
            texts.append(await kube.run("logs", f"pod/{name}", "--all-containers", "--previous", "--tail=-1",
                                        quiet=True))
    return [p["metadata"]["name"] for p in pods], "\n".join(texts)


def none_held(texts: dict[str, str], held: dict[str, Iterable[str | None]]) -> dict[str, int]:
    """How many distinct values of each kind ``held`` names were looked for in ``texts`` (by where they were read) and
    not found, nor any text of a JWT's form; an empty value, one never set, is none. Refused (Failed) when a text holds
    one, naming where and what, never the value; and when a text is empty, which proves nothing: a log read from no
    pod, or one that wrote nothing."""
    empty = [where for where, text in texts.items() if not text.strip()]
    if empty:
        raise Failed(f"{' and '.join(empty)} {'is' if len(empty) == 1 else 'are'} empty, which proves nothing")
    looked = {what: {value for value in values if value} for what, values in held.items()}
    found = {}
    for where, text in texts.items():
        there = [what for what, values in looked.items() if any(value in text for value in values)]
        if JWT.search(text):
            there.append("text of a JWT's form")
        if there:
            found[where] = there
    if found:
        # Named, never shown
        raise Failed(f"{found}")
    return {what: len(values) for what, values in looked.items()}


# --- the identity provider

@dataclass
class FourSteps:
    """What the four steps made and checked: the client's secret and its Basic credentials, the person's token and the
    token an exchange answered for the tool server (all four among HIDDEN), and what each token names."""
    secret: str
    basic: str
    person: str
    exchanged: str

    @property
    def person_claims(self) -> dict:
        return claims_of(self.person)

    @property
    def exchanged_claims(self) -> dict:
        return claims_of(self.exchanged)


class Keycloak:
    """Keycloak's HTTP API from this process, through a port-forward to its Service: the master realm's admin REST API
    for the realm's objects, and the users realm's token endpoint. A request's body and its answer are never logged:
    they hold passwords, secrets and tokens, and every token is added to what is replaced in whatever is printed.
    ``mark`` is what the run's objects carry in their description (mark_of), ``marked`` that whole description."""

    def __init__(self, kube: Kube, service: str, realm: str, admin_password: str, mark: str, marked: str):
        self.kube = kube
        self.service = service
        self.realm = realm
        self.admin_password = admin_password
        self.mark = mark
        self.marked = marked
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
        others = foreign(found, self.mark)
        if others:
            raise Precondition(f"the realm {self.realm} holds the {' and the '.join(others)}, not this run's (no "
                               f"{self.mark} in the description): an install's own exchange client is never touched; "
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

    async def four_steps(self, person_token: Callable[[], Awaitable[str]], who: str) -> FourSteps:
        """The four steps of docs/install.md (A connector's identity provider) in the realm, each object marked: 1 and
        2, the confidential client aisolate, every flow off, Standard token exchange on, its secret made here and
        written in the request's body alone; 3, nothing to do, and checked: the person's token (``person_token``, a
        token of ``who``) names aisolate in its aud; 4, the client archive-api and the client scope archive-api,
        whose audience mapper adds archive-api, a default scope of aisolate alone. Then an exchange asked from here,
        as the connector asks it, must answer a token whose aud is archive-api alone, azp aisolate and sub the
        person's."""
        token = await self.admin()
        secret = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode("ascii")
        # The secret as it travels to the token endpoint, which a log of the pod's requests would show
        basic = basic_credentials(CLIENT, secret)
        HIDDEN.update((secret, basic))
        flows_off = {"publicClient": False, "clientAuthenticatorType": "client-secret", "standardFlowEnabled": False,
                     "implicitFlowEnabled": False, "directAccessGrantsEnabled": False,
                     "serviceAccountsEnabled": False}
        exchange = await self.create(token, "clients", {
            "clientId": CLIENT, "description": self.marked, "enabled": True, "protocol": "openid-connect", **flows_off,
            "secret": secret, "attributes": {"standard.token.exchange.enabled": "true"}})
        await self.create(token, "clients", {"clientId": AUDIENCE, "description": self.marked, "enabled": True,
                                             "protocol": "openid-connect", **flows_off})
        scope = await self.create(token, "client-scopes", {
            "name": AUDIENCE, "description": self.marked, "protocol": "openid-connect",
            "attributes": {"include.in.token.scope": "false"}})
        await self.admin_call(token, "POST", f"client-scopes/{scope}/protocol-mappers/models", {
            "name": f"{AUDIENCE}-audience", "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper",
            "config": {"included.client.audience": AUDIENCE, "access.token.claim": "true",
                       "id.token.claim": "false"}})
        await self.admin_call(token, "PUT", f"clients/{exchange}/default-client-scopes/{scope}")
        person = await person_token()
        if CLIENT not in audiences(claims_of(person)):
            raise Failed(f"{who}'s token names {audiences(claims_of(person))} in its aud, not {CLIENT}: the realm "
                         "gives people's tokens no aisolate audience, so no exchange can take them")
        exchanged = await self.exchange(person, secret)
        steps = FourSteps(secret, basic, person, exchanged)
        said = exchanged_said(steps.exchanged_claims)
        if said != {"aud": [AUDIENCE], "azp": CLIENT, "sub": steps.person_claims.get("sub")}:
            raise Failed(f"the exchange answered a token with {said}, not aud [{AUDIENCE}] alone, azp {CLIENT} and the "
                         f"person's sub {steps.person_claims.get('sub')}")
        return steps


def exchanged_said(claims: dict) -> dict:
    """What an exchanged token says of itself that the steps check: its audiences, its client and its person."""
    return {"aud": audiences(claims), "azp": claims.get("azp"), "sub": claims.get("sub")}


# --- a sign-in as a browser makes it

def login_action(page: str) -> str:
    """The URL Keycloak's login page posts the username and the password to: its form kc-form-login's action, its
    entities read; "" when the page holds no such form."""
    form = re.search(r'<form\b[^>]*\bid="kc-form-login"[^>]*>', page)
    action = re.search(r'\baction="([^"]+)"', form.group(0)) if form else None
    return html.unescape(action.group(1)) if action else ""


def same_origin(url: str, origin: str) -> str:
    """``url`` on ``origin``'s scheme, host and port: Keycloak writes its pages' links on the host it was configured
    with, which this machine may reach on another port only."""
    target, base = urlsplit(url), urlsplit(origin)
    return urlunsplit((base.scheme, base.netloc, target.path, target.query, target.fragment))


def cookies_of(set_cookies: list[str]) -> str:
    """The Cookie header a browser sends back for these Set-Cookie headers: each name=value, the attributes left out.
    Keycloak marks its sign-in cookies Secure, which a browser still sends to a *.localhost host over http, a
    potentially trustworthy origin, and urllib's cookie jar does not."""
    return "; ".join(header.split(";", 1)[0].strip() for header in set_cookies if "=" in header.split(";", 1)[0])


class _Stay(urllib.request.HTTPRedirectHandler):
    """Follows no redirect: the sign-in reads each Location itself, the last one carrying the code to the client."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def browser_sign_in(token_url: str, client: str, redirect_uri: str, user: str, password: str) -> str:
    """An access token of ``user`` at ``client``, signed in as a browser signs in to it: the authorization code flow
    with PKCE (S256) through the realm's login page, the code exchanged at ``token_url``, so that the token carries the
    auth_time of this sign-in, which a direct grant's does not. Every request goes to ``token_url``'s origin and goes
    direct; the password travels in the login form's body alone, and the token is added to HIDDEN."""
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), _Stay())
    verifier = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode("ascii")
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode("ascii")).digest()).rstrip(b"=").decode()
    state = secrets.token_hex(8)
    authorize = token_url.rsplit("/", 1)[0] + "/auth?" + urlencode({
        "client_id": client, "response_type": "code", "redirect_uri": redirect_uri, "scope": "openid profile email",
        "state": state, "nonce": secrets.token_hex(8), "code_challenge": challenge, "code_challenge_method": "S256"})

    def send(url: str, data: dict | None = None, cookies: str = "") -> tuple[int, Message, str]:
        request = urllib.request.Request(url, data=urlencode(data).encode() if data is not None else None,
                                         method="POST" if data is not None else "GET",
                                         headers={"Cookie": cookies} if cookies else {})
        try:
            with opener.open(request, timeout=30) as response:
                return response.status, response.headers, response.read().decode(errors="replace")
        except urllib.error.HTTPError as answer:
            return answer.code, answer.headers, answer.read().decode(errors="replace")
        except OSError as failure:
            raise Failed(f"{urlsplit(url).path}: no answer, {type(failure).__name__}: {failure}") from None

    status, headers, page = send(authorize)
    action = login_action(page)
    log(f"GET {urlsplit(authorize).path} -> {status}")
    if status != 200 or not action:
        raise Failed(f"{user}'s sign-in through {client}: the login page answered {status} with no login form")
    status, headers, _ = send(same_origin(action, token_url), {"username": user, "password": password,
                                                               "credentialId": ""},
                              cookies=cookies_of(headers.get_all("Set-Cookie") or []))
    log(f"POST the login form -> {status}")
    location = headers.get("Location") or ""
    query = parse_qs(urlsplit(location).query)
    if status not in (302, 303) or not location.startswith(redirect_uri) or query.get("state") != [state]:
        raise Failed(f"{user}'s sign-in through {client}: the login form answered {status}, not a redirect to "
                     f"{redirect_uri} with the sign-in's state")
    code = (query.get("code") or [""])[0]
    status, _, body = send(token_url, {"grant_type": "authorization_code", "client_id": client, "code": code,
                                       "redirect_uri": redirect_uri, "code_verifier": verifier})
    log(f"POST {urlsplit(token_url).path} (the code) -> {status}")
    return Keycloak.token_of(status, body.encode(), f"{user}'s sign-in through {client}")


# --- the answer's readers

def evidence_of(events: list[dict], tool: str) -> list[dict]:
    """The evidence frames of the ask's calls of the tool, in order."""
    return [e for e in events if e.get("type") == "evidence" and e.get("tool") == tool]


def sourced_figures(done: dict, evidence: Iterable[str]) -> list[dict]:
    """The done frame's figures sourced from a cell of one of these evidence ids."""
    ids = set(evidence)
    return [f for f in done.get("figures") or [] if isinstance(f, dict) and f.get("status") == "sourced"
            and ((f.get("source") or {}).get("evidence")) in ids]


def quoted_quotes(done: dict, evidence: Iterable[str]) -> list[dict]:
    """The done frame's quotes that were found, word for word, in a passage of one of these evidence ids."""
    ids = set(evidence)
    return [q for q in done.get("quotes") or [] if isinstance(q, dict) and q.get("status") == "quoted"
            and q.get("evidence") in ids]


def outside_wrong(evidence: list[dict], outside_tools: Iterable[str]) -> list[str]:
    """The JSON document's evidence entries whose outside is not what their source says, one sentence each: true for a
    tool of ``outside_tools`` (a connector's, as the borrower names it), false for every other; a value that is no
    boolean, or none, is wrong."""
    outside = set(outside_tools)
    wrong = []
    for entry in evidence:
        wanted = entry.get("source") in outside
        if not isinstance(entry.get("outside"), bool) or entry["outside"] is not wanted:
            wrong.append(f"{entry.get('id')} of {entry.get('source')} says outside {entry.get('outside')!r}, not "
                         f"{str(wanted).lower()}")
    return wrong


def missing_sources(evidence: list[dict], sources: Iterable[str]) -> list[str]:
    """The sources, in the order given, of which the JSON document's evidence holds no entry: a document that lacks one
    leaves its outside unchecked."""
    held = {entry.get("source") for entry in evidence}
    return [source for source in sources if source not in held]


def unavailable_of(line: dict | None) -> dict[str, str]:
    """An exchange line's unavailable borrowed tools, by name, with the error of each."""
    return {e["name"]: e.get("error") for e in (line or {}).get("unavailable") or []
            if isinstance(e, dict) and isinstance(e.get("name"), str)}


def strays(requests: list[dict], audience: str, client: str, sub: str) -> list[dict]:
    """The fake's request lines whose token is not one of its own for the person: an aud other than ``audience``
    alone, another azp or sub, or a request it did not answer 200 or 202."""
    return [line for line in requests if audiences(line) != [audience] or line.get("azp") != client
            or line.get("sub") != sub or line.get("status") not in (200, 202)]
