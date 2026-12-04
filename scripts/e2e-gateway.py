#!/usr/bin/env python3
"""The gateway's path end to end, over the API of a running install (docs/api.md).

The admin creates a space; a developer creates an airlock in it with one model of each provider a gateway
reaches (openai, ollama, bedrock) and a gateway, v1, that names the three, with the machine client reporting
allowed to name the person it asks for; discovery lists v1 to a user the airlock admits as kind gateway. For
each provider, OpenAI's own Python client, given the gateway's base URL and the user's token as its key, reads
the model list, asks a plain question, a streamed one and a tool round trip. Then reporting asks once for the
user by their subject, and one request passes maxRequestBytes (413). Last, as the auditor: every request has
its gateway_request and its gateway_answer under one trace id, the request line received first, both sealed
under the person's key and neither readable body holding the run's marker text, which every question carries;
the asserted request's lines name the subject as user and reporting as asserted_by; the 413 left one refusal
and no request line. One PASS or FAIL line a step; the first FAIL prints the step's output and exits 1.

The run creates nothing but its own space, and leaves it behind with its airlock, v1 and its pods running:
nothing in the product deletes one space or one version (DELETE /v1/spaces deletes every space, and the audit
with them). Its last line says so.

Run it with uv, which brings OpenAI's client and httpx, each the newest release at least two weeks old on
2026-12-04: openai 3.57.0 (released 2026-11-20) and httpx 0.28.1 (released 2024-12-06; 0.29.0, released
2026-11-26, was too new). The script's own calls use httpx; OpenAI's client 3.x brings its own HTTP client.

  uv run --no-project --with openai==3.57.0 --with httpx==0.28.1 scripts/e2e-gateway.py \\
    --api https://api.aisolate.example.com --airlocks https://aisolate.example.com \\
    --operators-token-url https://id.example.com/realms/aisolate/protocol/openid-connect/token \\
    --users-token-url https://id.example.com/realms/acme/protocol/openid-connect/token \\
    --openai-url https://api.openai.com/v1 --openai-model gpt-4.1-mini --openai-key-file ~/.openai-key \\
    --ollama-url http://ollama.example.com:11434 --ollama-model granite4.1:8b \\
    --bedrock-url https://bedrock-runtime.eu-central-1.amazonaws.com --bedrock-model eu.amazon.nova-micro-v1:0

  --api <url>                  the backend: the API the AIsolate UI calls
  --airlocks <url>             the release host: discovery and the versions' endpoints
  --operators-token-url <url>  the token endpoint of the operators' identity provider
  --users-token-url <url>      the token endpoint of the users' identity provider, whose people ask airlocks and
                               whose machine client reporting is (the same URL with one provider)
  --openai-url, --openai-model     an openai model: the catalogue's URL (OpenAI's API base with its version, or
                                   any server of OpenAI's API) and the model's name there
  --openai-key-file <file>         its API key, the file's one line; none without it
  --ollama-url, --ollama-model     an ollama model: Ollama's URL and the model's name there
  --bedrock-url, --bedrock-model   a bedrock model: the runtime endpoint of its Region and its model id; its access
                                   key from AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY (a catalogue's Bedrock model
                                   holds an access key alone, so AWS_SESSION_TOKEN is refused)
  --space <id>                 the space the run creates; default e2e-<yymmdd-hhmmss>, the time in UTC. Its airlock
                               is gw-<the same time>, since an airlock id is unique across the install
  --max-request-bytes <n>      the install's platform.gateway.maxRequestBytes; default 1048576

Each URL, model name and key reaches the install as the airlock's catalogue: the URLs must be reachable from its
pods, and the controller lets a gateway's pod reach those hosts alone.

The people, from the environment, each signing in by a direct grant (grant_type=password), the client by its
client credentials:
  E2E_ADMIN_USER, E2E_ADMIN_PASSWORD        the admin (aisolate-admin), at the operators' provider
  E2E_DEVELOPER_USER, E2E_DEVELOPER_PASSWORD  the developer, at the operators' provider, whose token carries an
                                            e-mail: the space lists its developers by e-mail, and a sign-in name
                                            need not be one
  E2E_AUDITOR_USER, E2E_AUDITOR_PASSWORD    the auditor (aisolate-auditor), at the operators' provider
  E2E_ASKER_USER, E2E_ASKER_PASSWORD        a user who asks airlocks, at the users' provider, whose token carries
                                            an e-mail and a sub
  E2E_ASKER_ROLE                            a role the asker's token carries: the run's airlock lists it, and so
                                            admits the asker
  E2E_REPORTING_SECRET                      the secret of the machine client reporting, at the users' provider:
                                            the chart's demo client reporting (platform.keycloak.demoUsers), whose
                                            secret is the install's Keycloak Secret's key reporting-secret (the
                                            Secret keycloak, or platform.keycloak.existingSecret's), or a client
                                            of the install's own identity provider, with client credentials, a
                                            token without an e-mail and the aisolate scope
  E2E_REPORTING_CLIENT_ID                   that client's id; default reporting, the chart's demo client
  E2E_OPERATORS_CLIENT_ID, E2E_USERS_CLIENT_ID  clients that allow direct grants; default aisolate-ui and
                                            aisolate-chat
Passwords, secrets and keys never reach a command line or a log line: the step logs show each form with its keys
replaced by (set), and no token.

Preconditions:
  - uv, and an install with the backend, sealed audit lines and the gateway's settings at their defaults, or
    --max-request-bytes as the install has it. Its Ingress must take a request that large to the pod: the 413
    must be the pod's, in OpenAI's error format.
  - Each model's host mapped in the install's platform.egress.hosts, or let through its egress proxy: otherwise
    the controller holds the gateway back as Invalid, runs no pod for it, and discovery never lists it. The API
    does not show a version's state in the cluster, so a step 4 that fails says which of the two it found: the
    asker's token without the airlock's role, or a version the controller must have held back
    (kubectl describe airlockversions names the host).
  - Models that call tools: each tool round trip fails, saying so, when its model calls no tool. Every request
    is asked once and never again, but for the pod's 503 "audit unavailable" (the person's audit key not to be
    had, and no line written), asked again 10 s later, three times in all; OpenAI's client retries nothing.
Exit status: 0 when every step passes, 1 at the first FAIL, 2 for a usage or precondition error.
"""

from __future__ import annotations

import argparse
import base64
import collections
import json
import os
import re
import secrets
import sys
import time
import traceback
from pathlib import Path

try:
    import httpx
    import openai
except ImportError:  # --help works without them; a run says how to bring them
    httpx = None
    openai = None

PROVIDERS = ("openai", "ollama", "bedrock")
VERSION = "v1"
ON_BEHALF_OF = "AIsolate-On-Behalf-Of"
TOOL = "find_rooms"
TOOLS = [
    {
        "type": "function",
        "function": {
            "name": TOOL,
            "description": "Lists the rooms that are free in one wing of the building.",
            "parameters": {
                "type": "object",
                "properties": {"wing": {"type": "string", "description": "The wing, such as north"}},
                "required": ["wing"],
            },
        },
    }
]
TOOL_RESULT = "Kestrel"
# Room for a tool call: some models reason in words before it, which a smaller limit cuts mid-call.
MAX_TOKENS = 256
# Seconds between the asks of a request the pod refused with 503 audit unavailable.
AUDIT_PAUSE = 10
KEY_ID = re.compile(r"pk_[0-9a-f]{16}")
WRITE_ONLY = {"api_key", "access_key_id", "secret_access_key"}


class Fail(Exception):
    """A step that did not pass: the message says why."""


def precondition(message: str) -> None:
    print(f"{sys.argv[0]}: {message}", file=sys.stderr)
    sys.exit(2)


def options() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        prog="scripts/e2e-gateway.py",
        description=__doc__,
        formatter_class=argparse.RawDescriptionHelpFormatter,
        usage="%(prog)s --api <url> --airlocks <url> --operators-token-url <url> --users-token-url <url> "
        "--openai-url <url> --openai-model <name> [--openai-key-file <file>] --ollama-url <url> "
        "--ollama-model <name> --bedrock-url <url> --bedrock-model <id> [--space <id>] "
        "[--max-request-bytes <n>]",
    )
    stamp = time.strftime("%y%m%d-%H%M%S", time.gmtime())
    for name in ("api", "airlocks", "operators-token-url", "users-token-url"):
        parser.add_argument(f"--{name}", required=True, metavar="<url>")
    for provider in PROVIDERS:
        parser.add_argument(f"--{provider}-url", required=True, metavar="<url>")
        parser.add_argument(f"--{provider}-model", required=True, metavar="<id>" if provider == "bedrock" else "<name>")
    parser.add_argument("--openai-key-file", type=Path, metavar="<file>")
    parser.add_argument("--space", default=f"e2e-{stamp}", metavar="<id>")
    parser.add_argument("--max-request-bytes", type=int, default=1048576, metavar="<n>")
    args = parser.parse_args()
    args.stamp = stamp
    for name in ("api", "airlocks"):
        setattr(args, name, getattr(args, name).rstrip("/"))
    return args


class Run:
    """What the steps share: the people, the run's names, and what each step kept for the later ones."""

    def __init__(self, args: argparse.Namespace) -> None:
        self.args = args
        self.space = args.space
        self.airlock = f"gw-{args.stamp}"
        # Every question carries it; no readable part of any line may hold it.
        self.marker = f"e2e-gateway-marker-{args.stamp}-{secrets.token_hex(4)}"
        self.log_lines: list[str] = []
        self.detail = ""
        self.endpoint = ""
        # One entry per request that reached a model: what its request line must say.
        self.asked: list[tuple[str, bool, int, int, bool]] = []
        self.lines: list[dict] = []
        self.events: dict[int, dict] = {}
        self.read_env()
        self.read_keys()

    def read_env(self) -> None:
        needed = [
            "E2E_ADMIN_USER",
            "E2E_ADMIN_PASSWORD",
            "E2E_DEVELOPER_USER",
            "E2E_DEVELOPER_PASSWORD",
            "E2E_AUDITOR_USER",
            "E2E_AUDITOR_PASSWORD",
            "E2E_ASKER_USER",
            "E2E_ASKER_PASSWORD",
            "E2E_ASKER_ROLE",
            "E2E_REPORTING_SECRET",
        ]
        missing = [name for name in needed if not os.environ.get(name)]
        if missing:
            precondition(f"set {' '.join(missing)} (see the header)")
        self.people = {
            who: (os.environ[f"E2E_{who.upper()}_USER"], os.environ[f"E2E_{who.upper()}_PASSWORD"])
            for who in ("admin", "developer", "auditor", "asker")
        }
        self.role = os.environ["E2E_ASKER_ROLE"]
        self.reporting = os.environ.get("E2E_REPORTING_CLIENT_ID") or "reporting"
        self.reporting_secret = os.environ["E2E_REPORTING_SECRET"]
        self.operators_client = os.environ.get("E2E_OPERATORS_CLIENT_ID") or "aisolate-ui"
        self.users_client = os.environ.get("E2E_USERS_CLIENT_ID") or "aisolate-chat"

    def read_keys(self) -> None:
        self.openai_key = None
        if self.args.openai_key_file is not None:
            try:
                self.openai_key = self.args.openai_key_file.expanduser().read_text().strip()
            except OSError as e:
                precondition(f"--openai-key-file: {e.strerror}")
            if not self.openai_key:
                precondition("--openai-key-file is empty")
        if not os.environ.get("AWS_ACCESS_KEY_ID") or not os.environ.get("AWS_SECRET_ACCESS_KEY"):
            precondition("set AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY: the bedrock model's access key")
        if os.environ.get("AWS_SESSION_TOKEN"):
            precondition(
                "AWS_SESSION_TOKEN is set: a catalogue's Bedrock model holds an access key alone, which temporary"
                " keys are not"
            )
        self.aws = (os.environ["AWS_ACCESS_KEY_ID"], os.environ["AWS_SECRET_ACCESS_KEY"])

    # The log of the step running, shown when it fails; a note reaches the terminal at once too.
    def log(self, text: str) -> None:
        self.log_lines.append(f"{clock()} {text}")

    def note(self, text: str) -> None:
        print(f"  {text}", flush=True)
        self.log(text)

    def fail(self, text: str) -> None:
        raise Fail(text)

    # token <admin|developer|auditor|asker|reporting>: a fresh access token. Tokens live minutes and the run lasts
    # longer, so each call takes one right before it; the scopes are those the AIsolate UI and the sample chat ask
    # for.
    def token(self, who: str) -> str:
        if who == "reporting":
            url = self.args.users_token_url
            form = {
                "grant_type": "client_credentials",
                "client_id": self.reporting,
                "client_secret": self.reporting_secret,
            }
        else:
            user, password = self.people[who]
            users = who == "asker"
            url = self.args.users_token_url if users else self.args.operators_token_url
            form = {
                "grant_type": "password",
                "client_id": self.users_client if users else self.operators_client,
                "username": user,
                "password": password,
                "scope": "openid profile email aisolate" if users else "openid profile email",
            }
        try:
            answer = httpx.post(url, data=form, timeout=30)
        except httpx.HTTPError as e:
            self.fail(f"the {who} could not sign in at {url}: {type(e).__name__}: {e}")
        if answer.status_code != 200:
            self.fail(f"the {who} could not sign in at {url}: HTTP {answer.status_code}, {shown_text(answer.text)}")
        return answer.json()["access_token"]

    # call: one request to the API as a person, logged with its answer; the body's keys never reach the log.
    def call(self, method: str, url: str, who: str, form: dict | None = None, params: dict | None = None):
        said = f"{method} {url}{'?' + str(httpx.QueryParams(params)) if params else ''} as the {who}"
        self.log(said + (f": {compact(shown(form))}" if form is not None else ""))
        try:
            answer = httpx.request(
                method,
                url,
                headers={"Authorization": f"Bearer {self.token(who)}"},
                json=form,
                params=params,
                timeout=120,
            )
        except httpx.HTTPError as e:
            self.fail(f"{said}: {type(e).__name__}: {e}")
        self.log(f"-> {answer.status_code} {shown_text(answer.text)}")
        return answer

    def expect(self, answer, status: int) -> dict | list:
        if answer.status_code != status:
            self.fail(f"HTTP {answer.status_code}, expected {status}")
        return answer.json()

    def require_applied(self, answer) -> None:
        said = answer.headers.get("aisolate-cluster")
        reason = answer.headers.get("aisolate-cluster-reason")
        if said != "applied":
            because = f", AIsolate-Cluster-Reason: {reason}" if reason else ""
            self.fail(f"AIsolate-Cluster: {said or '(none)'}{because}")

    # The gateway's client: OpenAI's own, as a caller sets it up, the base URL discovery listed and a fresh token
    # as its key. It retries nothing: a retried request would leave lines of its own.
    def client(self, who: str = "asker", headers: dict | None = None):
        return openai.OpenAI(
            api_key=self.token(who),
            base_url=self.endpoint,
            max_retries=0,
            timeout=360,
            default_headers=headers,
        )

    def ask(self, what: str, call, who: str = "asker", headers: dict | None = None):
        """One request through the gateway, asked again only after the pod's 503 audit unavailable."""
        for attempt in (1, 2, 3):
            start = time.monotonic()
            self.log(f"{what}, as the {who}")
            try:
                result = call(self.client(who, headers))
            except openai.APIStatusError as e:
                self.log(f"-> {e.status_code} in {time.monotonic() - start:.1f} s: {shown_text(e.response.text)}")
                if e.status_code == 503 and e.code == "audit_unavailable" and attempt < 3:
                    # The key directory makes so many keys a minute: asked again at once, it would refuse again.
                    self.note(
                        f"attempt {attempt}: 503 audit unavailable, no line written: asked again in {AUDIT_PAUSE} s"
                    )
                    time.sleep(AUDIT_PAUSE)
                    continue
                self.fail(f"{what}: HTTP {e.status_code} {e.code}: {e.message}")
            except openai.APIError as e:
                self.fail(f"{what}: {type(e).__name__}: {e}")
            self.log(f"-> answered in {time.monotonic() - start:.1f} s")
            return result
        return None

    def limit(self, provider: str) -> dict:
        # OpenAI's newer models refuse max_tokens; a gateway refuses max_completion_tokens for an Ollama model,
        # which ignores it.
        return {"max_completion_tokens" if provider == "openai" else "max_tokens": MAX_TOKENS}

    def identify(self) -> None:
        """
        Who the run names, from the tokens rather than the sign-in names, which need not be e-mails: the developer's
        e-mail, which the space lists as its developer, and the asker's e-mail and subject, which their lines carry.
        Read once, before any step, so that a token without them stops the run before it creates anything.
        """
        self.developer_email, _ = identity(self.token("developer"))
        self.asker_email, self.subject = identity(self.token("asker"))
        if not self.developer_email:
            precondition("the developer's token carries no e-mail: the space lists its developers by e-mail")
        if not self.asker_email or not self.subject:
            precondition("the asker's token carries no e-mail or no sub")


def clock() -> str:
    """The time of a log line, in UTC."""
    return time.strftime("%H:%M:%S", time.gmtime())


def claims_of(token: str) -> dict:
    payload = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))


def identity(token: str) -> tuple[str | None, str | None]:
    """The e-mail and the subject a token carries, None for one it does not."""
    claims = claims_of(token)
    return claims.get("email") or None, claims.get("sub") or None


def shown(value):
    """A form for the log: compact, its keys replaced, every long string cut."""
    if isinstance(value, dict):
        return {k: ("(set)" if k in WRITE_ONLY and v else shown(v)) for k, v in value.items()}
    if isinstance(value, list):
        return [shown(v) for v in value]
    if isinstance(value, str) and len(value) > 160:
        return value[:160] + "…"
    return value


def compact(value) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def shown_text(text: str) -> str:
    """An answer's body for the log, as shown() shows a form; at most 2000 characters of one that is no JSON."""
    try:
        return compact(shown(json.loads(text)))
    except ValueError:
        return text[:2000]


def step1(run: Run) -> None:
    developer = run.developer_email
    form = {
        "id": run.space,
        "name": run.space,
        "developers": [developer],
        "builders": [],
        "roles": [],
        "description": "The gateway's path end to end (scripts/e2e-gateway.py); left behind: no route deletes one"
        " space",
    }
    answer = run.call("POST", f"{run.args.api}/v1/spaces", "admin", form)
    run.expect(answer, 201)
    run.require_applied(answer)
    run.detail = f"the space applied, {developer} its developer"


def step2(run: Run) -> None:
    a = run.args
    llms = [
        {"id": "openai", "provider": "openai", "url": a.openai_url, "model": a.openai_model},
        {"id": "ollama", "provider": "ollama", "url": a.ollama_url, "model": a.ollama_model},
        {
            "id": "bedrock",
            "provider": "bedrock",
            "url": a.bedrock_url,
            "model": a.bedrock_model,
            "access_key_id": run.aws[0],
            "secret_access_key": run.aws[1],
        },
    ]
    if run.openai_key:
        llms[0]["api_key"] = run.openai_key
    form = {
        "id": run.airlock,
        "name": run.airlock,
        "description": "The gateway's path end to end (scripts/e2e-gateway.py)",
        "roles": [run.role],
        "callers": ["*"],
        "clients": [],
        "llms": llms,
    }
    answer = run.call("POST", f"{a.api}/v1/spaces/{run.space}/airlocks", "developer", form)
    created = run.expect(answer, 201)
    run.require_applied(answer)
    # The keys went into Secrets, which the answer names; it never gives a key back.
    keys = [run.aws[0], run.aws[1]] + ([run.openai_key] if run.openai_key else [])
    if any(key in answer.text for key in keys):
        run.fail("the answer gives a model's key back")
    refs = {llm["id"]: llm.get("secret_ref") or "" for llm in created.get("llms", [])}
    if sorted(refs) != sorted(PROVIDERS):
        run.fail(f"the airlock holds the models {sorted(refs)}, not {sorted(PROVIDERS)}")
    if not refs["bedrock"] or bool(refs["openai"]) != bool(run.openai_key):
        run.fail(f"the models' Secrets are {refs}")
    run.detail = (
        f"the airlock applied, admitting the role {run.role}; its models' keys in the Secrets "
        f"{', '.join(ref for ref in refs.values() if ref)}"
    )


def step3(run: Run) -> None:
    form = {
        "version": VERSION,
        "description": "The models of the end-to-end path",
        "gateway": {"models": list(PROVIDERS), "on_behalf_of": [run.reporting]},
    }
    url = f"{run.args.api}/v1/spaces/{run.space}/airlocks/{run.airlock}/versions"
    answer = run.call("POST", url, "developer", form)
    created = run.expect(answer, 201)
    run.require_applied(answer)
    if created.get("form", {}).get("gateway") != form["gateway"]:
        run.fail(f"the version's gateway reads {created.get('form', {}).get('gateway')}, not {form['gateway']}")
    run.endpoint = created.get("endpoint") or ""
    if not run.endpoint.endswith(f"/airlocks/{run.airlock}/versions/{VERSION}/openai/v1"):
        run.fail(f"the version's endpoint is {run.endpoint!r}, no OpenAI base URL of {VERSION}")
    run.detail = f"the gateway applied, its OpenAI base URL {run.endpoint}"


def step4(run: Run) -> None:
    # The discovery pods read the airlocks from a mounted ConfigMap, which the kubelet refreshes within about a
    # minute.
    # A read that fails, at the token endpoint or at discovery, is no answer: it is read again until the deadline,
    # and the last failure is what the FAIL says.
    listed, last = None, "nothing yet"
    deadline = time.monotonic() + 180
    while True:
        answer = None
        try:
            answer = run.call("GET", f"{run.args.airlocks}/v1/airlocks", "asker")
            airlocks = answer.json() if answer.status_code == 200 else None
            if isinstance(airlocks, list):
                found = [x for x in airlocks if x.get("space") == run.space and x.get("id") == run.airlock]
                versions = found[0].get("versions", []) if found else []
                listed = next((v for v in versions if v.get("version") == VERSION), None)
                last = f"{run.airlock} listed with {versions}" if found else f"no {run.airlock} listed"
            else:
                last = f"HTTP {answer.status_code}, {shown_text(answer.text)[:200]}"
        except Fail as e:
            last = str(e)
        except ValueError:
            # The token endpoint's 200 that is no JSON fails before discovery is asked
            last = (
                "the token endpoint answered with a body that is no JSON"
                if answer is None
                else f"HTTP {answer.status_code} with a body that is no JSON: {answer.text[:200]}"
            )
        if listed or time.monotonic() >= deadline:
            break
        time.sleep(3)
    if not listed:
        run.fail(f"after 180 s discovery answers the asker: {last}; {unlisted_because(run)}")
    want = {"kind": "gateway", "endpoint": run.endpoint, "models": list(PROVIDERS)}
    got = {key: listed.get(key) for key in want}
    if got != want:
        run.fail(f"discovery lists {VERSION} as {got}, not {want}")
    # Its pod: the model list, asked with the asker's token, answers 200 with its revision, three times in a row.
    # The list writes no line. A 401 names no revision: Spring Security answers it before the pod's filter that
    # sets the header runs.
    streak, last, revision = 0, "", None
    for _ in range(100):
        probe = None
        try:
            probe = httpx.get(
                f"{run.endpoint}/models", headers={"Authorization": f"Bearer {run.token('asker')}"}, timeout=30
            )
            revision = probe.headers.get("x-aisolate-revision")
            last = f"{probe.status_code}, revision {revision or '(none)'}"
            streak = streak + 1 if probe.status_code == 200 and revision else 0
        except Fail as e:
            last, streak = str(e), 0
        except ValueError:
            last, streak = "the token endpoint answered with a body that is no JSON", 0
        except httpx.HTTPError as e:
            last, streak = f"{type(e).__name__}: {e}", 0
        if streak >= 3:
            break
        time.sleep(3)
    run.log(f"GET {run.endpoint}/models as the asker: {last}")
    if streak < 3:
        run.fail(f"after 300 s the gateway's model list answers the asker {last}")
    run.detail = (
        f"kind gateway at its base URL with the models {list(PROVIDERS)}; its pod answers at revision {revision}"
    )


def unlisted_because(run: Run) -> str:
    """
    Why discovery may not list the version, from what can be read: the asker's token and the version as the API
    has it. The API does not show the version's state in the cluster, so a token that carries the airlock's role
    points at the controller, which holds back a version whose model's host is neither mapped nor proxied.
    """
    try:
        carries = run.role in roles_of(claims_of(run.token("asker")))
    except (Fail, ValueError):
        return "the asker could not sign in again to read their token's roles"
    if not carries:
        return f"the asker's token does not carry the role {run.role}, which the airlock admits"
    url = f"{run.args.api}/v1/spaces/{run.space}/airlocks/{run.airlock}/versions/{VERSION}"
    try:
        version = run.call("GET", url, "developer")
        models = version.json().get("gateway_models") if version.status_code == 200 else None
    except (Fail, ValueError):
        models = None
    hosts = sorted({re.sub(r"^\w+://([^/:]+).*$", r"\1", m.get("url") or "") for m in models or []})
    return (
        f"the asker's token carries {run.role}, so the controller must have held {VERSION} back as Invalid: is each"
        f" model's host ({', '.join(hosts) or 'unread'}) in platform.egress.hosts or proxied? kubectl describe"
        " airlockversions says"
    )


def roles_of(claims) -> set[str]:
    """Every string in a list among the token's claims: roles live under several claims, by identity provider."""
    found: set[str] = set()
    if isinstance(claims, dict):
        for value in claims.values():
            found |= roles_of(value)
    elif isinstance(claims, list):
        for value in claims:
            if isinstance(value, str):
                found.add(value)
            else:
                found |= roles_of(value)
    return found


def provider_step(provider: str):
    def step(run: Run) -> None:
        limit = run.limit(provider)

        # The model list: the gateway's models, in its order.
        models = run.ask(f"GET {run.endpoint}/models", lambda c: [m.id for m in c.models.list()])
        if models != list(PROVIDERS):
            run.fail(f"the model list is {models}, not {list(PROVIDERS)}")

        # A plain answer, the marker in the question.
        question = f"Repeat this reference exactly and say nothing else: {run.marker}"
        plain = run.ask(
            f"POST {run.endpoint}/chat/completions, {provider}, plain",
            lambda c: c.chat.completions.create(
                model=provider, messages=[{"role": "user", "content": question}], **limit
            ),
        )
        run.asked.append((provider, False, 1, 0, False))
        text = plain.choices[0].message.content or ""
        if not text.strip():
            run.fail(f"{provider}'s plain answer was blank (finish_reason {plain.choices[0].finish_reason})")

        # A streamed one: several pieces, as they come.
        streamed_question = f"Count from one to five in words. Reference: {run.marker}"

        def stream(c):
            pieces = []
            for chunk in c.chat.completions.create(
                model=provider, messages=[{"role": "user", "content": streamed_question}], stream=True, **limit
            ):
                pieces += [choice.delta.content for choice in chunk.choices if choice.delta.content]
            return pieces

        pieces = run.ask(f"POST {run.endpoint}/chat/completions, {provider}, streamed", stream)
        run.asked.append((provider, True, 1, 0, False))
        if not "".join(pieces).strip():
            run.fail(f"{provider}'s streamed answer was blank")
        if len(pieces) < 2:
            run.fail(f"{provider}'s answer came in {len(pieces)} piece, not as a stream of them")

        # A tool round trip: the model calls find_rooms, the client answers it, the model answers in words.
        tool_question = f"Which rooms are free in the north wing? Call the find_rooms tool to find out. ({run.marker})"
        user = {"role": "user", "content": tool_question}
        first = run.ask(
            f"POST {run.endpoint}/chat/completions, {provider}, with {TOOL}",
            lambda c: c.chat.completions.create(model=provider, messages=[user], tools=TOOLS, **limit),
        )
        run.asked.append((provider, False, 1, 1, False))
        called = first.choices[0].message
        calls = called.tool_calls or []
        if not calls:
            run.fail(
                f"{provider}'s model called no tool (finish_reason {first.choices[0].finish_reason}, "
                f"{len(called.content or '')} characters of text): the gateway needs models that call tools"
            )
        for call in calls:
            if call.function.name != TOOL or not isinstance(json_or_none(call.function.arguments), dict):
                run.fail(f"{provider}'s model called {call.function.name} with {call.function.arguments!r}")
        assistant = {
            "role": "assistant",
            "content": called.content,
            "tool_calls": [
                {
                    "id": c.id,
                    "type": "function",
                    "function": {"name": c.function.name, "arguments": c.function.arguments},
                }
                for c in calls
            ],
        }
        results = [
            {"role": "tool", "tool_call_id": c.id, "content": f"{TOOL_RESULT} (reference {run.marker})"} for c in calls
        ]
        second = run.ask(
            f"POST {run.endpoint}/chat/completions, {provider}, the tool's result",
            lambda c: c.chat.completions.create(
                model=provider, messages=[user, assistant, *results], tools=TOOLS, **limit
            ),
        )
        run.asked.append((provider, False, 2 + len(calls), 1, False))
        answered = second.choices[0].message
        if answered.tool_calls:
            run.fail(f"{provider}'s model called a tool again after the result")
        if TOOL_RESULT.lower() not in (answered.content or "").lower():
            run.fail(
                f"{provider}'s last answer does not name the tool's result ({len(answered.content or '')} characters)"
            )
        run.detail = (
            f"the model list {models}; a plain answer of {len(text)} characters; a stream of {len(pieces)} pieces; "
            f"{TOOL} called with {', '.join(c.function.arguments for c in calls)}, then an answer naming {TOOL_RESULT}"
        )

    return step


def step8(run: Run) -> None:
    subject = run.subject
    question = f"Say hello in one word. Reference: {run.marker}"
    answer = run.ask(
        f"POST {run.endpoint}/chat/completions, ollama, {ON_BEHALF_OF}: the asker's subject",
        lambda c: c.chat.completions.create(
            model="ollama", messages=[{"role": "user", "content": question}], **run.limit("ollama")
        ),
        who="reporting",
        headers={ON_BEHALF_OF: subject},
    )
    run.asked.append(("ollama", False, 1, 0, True))
    if not (answer.choices[0].message.content or "").strip():
        run.fail("the answer was blank")
    run.detail = f"200, an answer for the subject {subject}"


def step9(run: Run) -> None:
    size = run.args.max_request_bytes
    content = (run.marker + " ") * (size // (len(run.marker) + 1) + 1)
    run.log(f"POST {run.endpoint}/chat/completions, ollama, a message of {len(content)} bytes, as the asker")
    try:
        run.client().chat.completions.create(
            model="ollama", messages=[{"role": "user", "content": content}], **run.limit("ollama")
        )
    except openai.APIStatusError as e:
        revision = e.response.headers.get("x-aisolate-revision")
        run.log(f"-> {e.status_code} revision {revision or '(none)'}: {shown_text(e.response.text)}")
        if e.status_code != 413:
            run.fail(f"HTTP {e.status_code} {e.code}, expected 413")
        if e.code != "request_too_large" or not revision:
            run.fail(
                f"a 413 with the code {e.code} from {'the pod' if revision else 'no airlock pod'}: the Ingress's own"
                " limit is below maxRequestBytes"
            )
        run.detail = f"413 request_too_large from the pod at revision {revision}, for a body past {size} bytes"
        return
    except openai.APIError as e:
        run.fail(f"{type(e).__name__}: {e}")
    run.fail("answered 200, expected 413")


def json_or_none(text: str):
    try:
        return json.loads(text)
    except (TypeError, ValueError):
        return None


def listed_lines(run: Run) -> list[dict]:
    """Every audit line of the run's space, as the auditor lists them, oldest first."""
    lines, cursor = [], None
    while True:
        params = {"space": run.space, "limit": 200}
        if cursor:
            params["cursor"] = cursor
        answer = run.call("GET", f"{run.args.api}/v1/audit/events", "auditor", params=params)
        page = run.expect(answer, 200)
        if run.marker in answer.text:
            run.fail("the audit list holds the run's marker text")
        lines += page["events"]
        cursor = page.get("next_cursor")
        if not cursor:
            return sorted(lines, key=lambda line: line["id"])


def step10(run: Run) -> None:
    want = len(run.asked)
    counts = collections.Counter()
    for _ in range(60):
        run.lines = listed_lines(run)
        counts = collections.Counter(line["event"] for line in run.lines)
        if counts["gateway_request"] >= want and counts["gateway_answer"] >= want and counts["refusal"] >= 1:
            break
        time.sleep(2)
    if counts["gateway_request"] != want or counts["gateway_answer"] != want:
        run.fail(f"{want} requests reached a model; the space's audit holds {dict(counts)} after 120 s")
    email = run.asker_email
    keys = {line["key_id"] for line in run.lines if line["event"].startswith("gateway_")}
    if len(keys) != 1 or not KEY_ID.fullmatch(next(iter(keys)) or ""):
        run.fail(f"the gateway lines are sealed under the keys {sorted(map(str, keys))}, not one person's")
    key = next(iter(keys))
    # Whose key: a refusal is sealed with its token's own key (Decision 4), and the 413 was the asker's, so the
    # lines are under the asker's key, the one reporting's lines for the asker's subject are sealed with too.
    refused = {line["key_id"] for line in run.lines if line["event"] == "refusal"}
    if refused != {key}:
        run.fail(f"the gateway lines are sealed under {key}, the asker's 413 refusal under {sorted(map(str, refused))}")
    traces: dict[str, list[dict]] = collections.defaultdict(list)
    for line in run.lines:
        if line["airlock"] != run.airlock:
            run.fail(f"line {line['id']} is of the airlock {line['airlock']}, not the run's {run.airlock}")
        answer = run.call("GET", f"{run.args.api}/v1/audit/events/{line['id']}", "auditor")
        run.events[line["id"]] = run.expect(answer, 200)["event"]
        if run.marker in answer.text:
            run.fail(f"line {line['id']}, {line['event']}, holds the run's marker text")
        if line["event"].startswith("gateway_"):
            traces[line["trace_id"]].append(line)
    seen = []
    for trace, pair in traces.items():
        events = sorted(line["event"] for line in pair)
        if events != ["gateway_answer", "gateway_request"]:
            run.fail(f"trace {trace} has the lines {events}, not one gateway_request and one gateway_answer")
        request, answer = sorted(pair, key=lambda line: line["event"] != "gateway_request")
        if not request["id"] < answer["id"]:
            run.fail(f"trace {trace}: its request line {request['id']} is not below its answer line {answer['id']}")
        asked, ended = run.events[request["id"]], run.events[answer["id"]]
        for line, event in ((request, asked), (answer, ended)):
            if line["text"] != "sealed" or event.get("sealed", {}).get("key_id") != key:
                run.fail(f"line {line['id']} is not sealed under the person's key {key}")
            if line.get("model_id") != event["model"]["id"]:
                run.fail(f"line {line['id']} lists the model {line.get('model_id')}, its body {event['model']['id']}")
            if event.get("asserted_by") is None and (event.get("user") or "").lower() != email.lower():
                run.fail(f"line {line['id']} names {event.get('user')}, not {email}")
        said = (ended["model"]["id"], ended.get("outcome"), ended.get("status"))
        if said != (asked["model"]["id"], "answered", 200):
            run.fail(f"trace {trace}: the answer line says model, outcome, status {said}")
        seen.append(
            (
                asked["model"]["id"],
                bool(asked["stream"]),
                asked["message_count"],
                asked["tool_count"],
                asked.get("asserted_by") is not None,
            )
        )
    if collections.Counter(seen) != collections.Counter(run.asked):
        run.fail(f"the request lines say {sorted(seen)}; the run asked {sorted(run.asked)}")
    run.detail = (
        f"{want} requests, {want} pairs of lines, each under one trace id, its request line first, all sealed under "
        f"the asker's key {key}, which their refusal names; no line holds the marker"
    )


def step11(run: Run) -> None:
    subject = run.subject
    asserted = [line for line in run.lines if run.events[line["id"]].get("asserted_by") is not None]
    if sorted(line["event"] for line in asserted) != ["gateway_answer", "gateway_request"]:
        run.fail(f"the asserted lines are {[(line['id'], line['event']) for line in asserted]}, not one pair")
    for line in asserted:
        event = run.events[line["id"]]
        named = (event.get("user"), event.get("client"), event.get("asserted_by"))
        if named != (subject, run.reporting, run.reporting):
            run.fail(f"line {line['id']} names user, client, asserted_by {named}, not {subject}, {run.reporting} twice")
    ids = ", ".join(str(line["id"]) for line in asserted)
    run.detail = f"lines {ids} name {subject} as user, {run.reporting} as client and asserted_by"


def step12(run: Run) -> None:
    refusals = [line for line in run.lines if line["event"] == "refusal"]
    if [line.get("reason") for line in refusals] != ["size"]:
        run.fail(f"the space's refusals are {[(line['id'], line.get('reason')) for line in refusals]}, not one of size")
    # Step 10 found a request line for each request that reached a model and no other.
    run.detail = (
        f"refusal {refusals[0]['id']}, reason size, holding no text; no request line beyond the {len(run.asked)} "
        "requests that reached a model"
    )


def main() -> None:
    args = options()
    if httpx is None or openai is None:
        precondition(
            "needs openai and httpx: uv run --no-project --with openai==3.57.0 --with httpx==0.28.1 "
            "scripts/e2e-gateway.py …"
        )
    run = Run(args)
    # Each person signs in once here, so that a wrong password or client stops the run before it creates anything.
    for who in ("admin", "developer", "auditor", "asker", "reporting"):
        try:
            run.token(who)
        except Fail as e:
            precondition(str(e))
    run.identify()

    def step(title: str, function) -> None:
        start = time.monotonic()
        run.log_lines, run.detail = [], ""
        try:
            function(run)
        # Any exception fails the step, which then shows its log; a SystemExit too, so that nothing a step calls
        # can leave without the FAIL line and the space's note.
        except (Exception, SystemExit) as e:  # noqa: BLE001
            print(f"FAIL {title} ({time.monotonic() - start:.0f}s)")
            print("\n".join(run.log_lines))
            if isinstance(e, Fail):
                print(f"{clock()} {e}")
            elif isinstance(e, SystemExit):
                print(f"{clock()} the step exited with status {e.code}")
            else:
                traceback.print_exc(file=sys.stdout)
            print(f"the space {run.space} stays: no route deletes one space or one version")
            sys.exit(1)
        said = f": {run.detail}" if run.detail else ""
        print(f"PASS {title}{said} ({time.monotonic() - start:.0f}s)", flush=True)

    print(
        f"gateway end to end on {args.api}: space {run.space}, airlock {run.airlock}, marker {run.marker}; "
        "the space stays when the run ends",
        flush=True,
    )
    step(f"1. the admin creates {run.space} with the developer", step1)
    step(f"2. the developer creates {run.airlock} with a model of each provider, {', '.join(PROVIDERS)}", step2)
    step(f"3. the developer creates the gateway {VERSION} naming the three, on behalf of {run.reporting}", step3)
    step(f"4. discovery lists {VERSION} to the asker as kind gateway; its pod answers", step4)
    for number, provider in enumerate(PROVIDERS, start=5):
        title = f"{number}. {provider}: the model list, a plain answer, a streamed one, a tool round trip"
        step(title, provider_step(provider))
    step(f"8. {run.reporting} asks for the asker by their subject", step8)
    step("9. a request past maxRequestBytes: 413", step9)
    step("10. the auditor: every request's two lines, one trace id, sealed under the person's key, no marker", step10)
    step(f"11. the asserted request's lines name the subject as user and {run.reporting} as asserted_by", step11)
    step("12. the 413 left one refusal and no request line", step12)
    total = time.monotonic() - START
    print(
        f"PASS gateway end to end ({total:.0f}s); the space {run.space} stays, with {run.airlock} and {VERSION}'s pods "
        "running: no route deletes one space or one version"
    )


START = time.monotonic()

if __name__ == "__main__":
    main()
