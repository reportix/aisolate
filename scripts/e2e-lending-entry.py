#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.13"
# dependencies = ["httpx2==2.16.2"]
# ///
# The lending entry end to end, on a running install, from where a borrowing airlock's pod meets it
# (docs/configuration.md, Lending): for a Java and a Python version, each its airlock's lending version and each lending
# --tool to the airlock of --borrower, a small MCP client runs inside an airlock pod of --borrower, which has the
# network path to port 8082 of the lending pods and mounts borrowed.json with each lending's address and secret. There
# the client reads the lending's url and secret, connects to POST /lending/mcp with the three headers (AIsolate-Lending,
# the secret; AIsolate-Borrowing-Version, the borrowing version; Authorization, a person's token) and lists exactly the
# tools lent; it calls the tool, which reads the person's rows; the audit trail holds one tool_call line for that call,
# sealed for the person, that names the borrower; the same request with the secret's last character changed is the
# lending port's 404, with no header of the pod's and no line; an outsider, who holds no role at the lending airlock,
# lists no tools and is answered with an empty result and one refusal line, reason role; a tool the version lists and
# does not lend is refused with -32602 and one refusal line, reason tool. Then helm test proves both versions' MCP
# servers unreachable but from their own airlock pods, and their lending ports from a pod that borrows nothing. One PASS
# or FAIL line a step; the first FAIL prints the step's output and, from the cluster, the lending version's pods, their
# logs and its Airlock's lending and problems, and exits 1. No airlock pod calls a lent tool on its own yet: this run is
# what proves the path.
#
# Where the client runs. The lending port is closed by NetworkPolicy to all but the airlock pods of the airlocks lent
# to, so the client speaks from one: a Running airlock pod of --borrower (aisolate.dev/role=airlock and its space,
# airlock and version labels), in its container airlock, through kubectl exec -i. The command line runs the image's own
# interpreter, /usr/bin/python3 (the Python airlock's ENTRYPOINT), with a one-line program that reads the client's
# source and its job, one JSON line, from standard input: --borrower is therefore a chat version with Python code
# (spec.jar.language: python), since the Java airlock's image has no Python; the client uses the image's mcp and httpx2.
# A person's token travels in that line, never on a command line. borrowed.json is the controller's
# (Renderer.buildLendingSecret): a file of the version's Secret <space>-<airlock>-<version>-lending, mounted at
# /var/run/aisolate/lending (AISOLATE_LENDING_DIR), with one entry per lending to the borrowing airlock, by lending
# airlock id:
#     {"from": [{"space", "airlock", "version", "url", "secret", "tools"}]}
# version the lending version's label; url http://<space>-<airlock>-<version>-airlock:8082/lending/mcp, the lending
# version's airlock pod; secret 43 characters of the base64url alphabet; tools those of the lending airlock's that the
# borrowing version lists. The client finds the lending airlock's entry, sends the secret as read, with no space around
# it, and answers with every token and secret it held replaced; neither it nor this script prints borrowed.json, and
# a FAIL prints its output with any token, and anything of a secret's form, replaced.
#
# The lendings. They live in spec.lending of the lending Airlocks, a field the install's Airlock resource definition
# must have: the chart copies its CRDs from a release of this repository, installs them on the first install alone, and
# an older definition makes the API server drop the field from every write, with a warning on kubectl's standard error
# and nothing else. So the run first reads the definition (customresourcedefinitions airlocks.aisolate.dev) and, when it
# has no spec.lending, stops and says what to run: this repository's crds/airlocks.yaml applied as the chart's README
# updates CRDs, kubectl apply --server-side --force-conflicts -f crds/airlocks.yaml. A user who may not read the
# definition gets a note, and the read-back below. With --lend the script writes on each lending Airlock (kubectl patch
# --type merge, over the resourceVersion it read; when anything wrote the Airlock in between, the controller's status
# above all, it is read and patched again, five tries in all) spec.lending: version the lending version, and an entry
# {space, airlock, tools: [--tool]} for the borrowing airlock, by its space and id, beside those it holds for other
# airlocks; every patch is read back, and one the API server emptied fails at once. A lending to the borrowing airlock
# that stood before the run and that the run changes or removes is said, its version and tools, before the first step
# and in the last line, so that it can be put back. What the pods read is then compared with what the borrowing pod read
# before the write, never taken at first sight: a lending its borrowed.json named then (the one replaced, or one the
# backend's resync dropped and the kubelet had yet to take out) is first seen gone, and only then is the lending
# written, so the controller makes its secret anew. Then the run waits, up to two minutes, until borrowed.json names the
# lending from its version at its address, and up to two more until each lending pod knows that secret: its entry
# answers it with 401 when sent no token, the token being judged after the secret. The kubelet refreshes each pod's
# Secret files in its own time, about a minute. Without --lend both lendings must stand already, each lending --tool.
# --withdraw removes the borrowing airlock's entry from both Airlocks at the end, whatever wrote it (the whole block
# when no other entry remains), reads them back, and waits until borrowed.json names neither; a run that fails withdraws
# too, without the wait. On an install with the backend, the backend writes each Airlock whole at each resync
# (AISOLATE_CLUSTER_RESYNC, five minutes by default), which drops a lending written by hand: so each step that sends a
# request reads the lending Airlock first, and with --lend writes a dropped lending again and waits as above, which the
# step's line says; without --lend that step fails, naming the resync.
#
# Steps 3 to 6 read the audit endpoint as the auditor, filtered by the lending airlock and by the run's start (the
# lines' ts), so a line of an earlier run never counts; each count is taken once the list has stopped growing, not at
# first sight: up to 60 s for the line awaited, then 5 s for one too many, as the door's run waits. "No line" is counted
# too: step 4 counts the lending airlock's lines before its request and again after three times what step 3's line took
# to arrive, at least 10 s and at most 60 s, by when a line the 404 had written would be there; right after its 404 it
# sends the right secret with no token, which must still get 401 (and writes no line): a lending gone in between would
# give the changed secret its 404 as well. Steps 5 and 6 find the airlock's lines grown by exactly the one refusal, so
# the outsider's list left none. The start is this machine's clock and ts the pods': the window assumes the two agree
# within a few seconds, as on a kind cluster on this machine; against a remote cluster, check its nodes' clocks first.
# The lines are sealed, so the install must seal (platform.audit.text: sealed, the default): a development install's
# clear lines fail step 3. What the steps compare stays readable (the event, the tool's name, its rows, the user, the
# client, the borrower, the reason), and the arguments must be absent from the line's tool entry, kept only in
# sealed.parts as a part with a nonce and a ciphertext.
#
# The run makes no pod, label or policy of its own: kubectl exec runs the client in a pod that is there, and helm test
# deletes its pod when it passes. It leaves behind, per lending version, one tool_call line and two refusal lines
# (reasons role and tool) in the audit trail, and one call counted against the person's limit at that version's door
# for a minute (platform.tools.callsPerMinute, 30 by default: the refused calls take none); the person's and the
# outsider's audit keys when they had none (made at their first sealed line); and the lendings as --lend and --withdraw
# left them. Its last line says so.
#
#   uv run scripts/e2e-lending-entry.py --api https://api.aisolate.example.com \
#     --operators-token-url https://id.example.com/realms/aisolate/protocol/openid-connect/token \
#     --users-token-url https://id.example.com/realms/acme/protocol/openid-connect/token \
#     --borrower planning/workforce-cost/v1 --java hr-space/hr-java/v1 --python hr-space/hr-python/v1 \
#     --namespace aisolate --lend --withdraw
#
#   --api <url>                  the backend: the audit endpoint
#   --operators-token-url <url>  the token endpoint of the operators' identity provider, where the auditor signs in
#   --users-token-url <url>      the token endpoint of the users' identity provider, where the person and the outsider
#                                sign in
#   --borrower <space>/<airlock>/<version>
#                                the borrowing version, whose airlock pod runs the client: a chat version with Python
#                                code, of an airlock other than the two lending ones
#   --java <space>/<airlock>/<version>, --python <space>/<airlock>/<version>
#                                the two lending versions, one with Java code and one with Python code, of two airlocks
#                                whose roles admit the person; each must list --tool and one tool more, which is not
#                                lent (step 6)
#   --tool <name>                the tool lent and called, one each lending version lists that reads the person's own
#                                rows when called with --arguments; default fetch_salary (the company-hr template's,
#                                whose read_contract_terms is then step 6's tool)
#   --arguments <json>           its arguments, a JSON object; default {}: the asking person's own row
#   --lend, --withdraw           write the two lendings before the first step; remove them after the last (see above)
#   --namespace <ns>             the install's namespace: the resources, the pods, helm test
#   --release <name>             the install's Helm release; default aisolate. Its test.toolServers must name both
#                                lending versions' MCP server Services, <space>-<airlock>-<version>-mcp-server, and,
#                                when its chart has test.lendingServices, that value their airlock pod Services,
#                                <space>-<airlock>-<version>-airlock: the run checks it before the first step and says
#                                how to set them. helm test takes no values of its own, so they are the release's. A
#                                chart without test.lendingServices probes no lending port: the run says the lending
#                                port's half was not checked
#   --kube-context <ctx>         the kube context of helm and kubectl; default the current one (KUBECONFIG)
#
# The people and the clients, from the environment, each signing in by a direct grant (grant_type=password):
#   E2E_PERSON_USER, E2E_PERSON_PASSWORD     the person, at the users' provider: a role both lending airlocks (or their
#                                            spaces) list, and the e-mail of a row the tool reads (the company-hr
#                                            template's database: an hr.contract_terms row), so that the call returns
#                                            rows
#   E2E_OUTSIDER_USER, E2E_OUTSIDER_PASSWORD an outsider, at the users' provider: no role either lending airlock or its
#                                            space lists, and no machine client
#   E2E_CLIENT_ID                            the client the person and the outsider sign in through; default
#                                            aisolate-chat, the chart's Keycloak's. The entry consults neither callers
#                                            nor toolCallers: any client whose tokens carry the audience aisolate does
#   E2E_AUDITOR_USER, E2E_AUDITOR_PASSWORD   the auditor (aisolate-auditor), at the operators' provider
#   E2E_OPERATORS_CLIENT_ID                  the client the auditor signs in through; default aisolate-ui
# Both clients must allow direct grants. The passwords stay in this process: no command line carries them, nor any
# token, nor the lending's secret, which never leaves the borrowing pod.
#
# Where they are. The chart's Keycloak with demoUsers has aisolate-chat in its users' realm, but its demo cast (jane,
# john) matches no row of the company-hr template's database: create a user whose e-mail is one, such as
# eric@example.com (Eric Lindholm), with the role employee, and an outsider with no role, such as jasmine@example.com.
#
# Preconditions: uv (which brings Python 3.13 and the pinned httpx2), helm and kubectl with exec into the namespace's
# pods (and, for --lend and --withdraw, patch of its Airlocks), an Airlock resource definition with spec.lending (see
# The lendings), the three versions running, and a person, an outsider, a client and an auditor as above. A lending pod
# makes a person's audit key at their first sealed line when they have none: a 503 "audit unavailable" there is a
# step's FAIL, not retried.
# Exit status: 0 when every step passes, 1 at the first FAIL, 2 for a usage or precondition error.
# Checked with uvx ruff@0.17.6 check scripts/e2e-lending-entry.py.
import argparse
import asyncio
import base64
import inspect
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
from pathlib import Path

import httpx2

SCOPES_USERS = "openid profile email aisolate"
SCOPES_OPERATORS = "openid profile email"
PATH = re.compile(r"^([a-z0-9-]+)/([a-z0-9-]+)/([a-z0-9-]+)$")
KEY_ID = re.compile(r"^pk_[0-9a-f]{16}$")
# The Python airlock's interpreter (apps/airlock-python/Dockerfile, its ENTRYPOINT): the image is distroless, no shell
POD_PYTHON = "/usr/bin/python3"
# The pod's command line: how to read the client and its job from standard input, and nothing secret
BOOTSTRAP = ("import asyncio, json, sys; sent = json.loads(sys.stdin.readline()); scope = {}; "
             "exec(compile(sent['source'], 'lending-client', 'exec'), scope); "
             "print(asyncio.run(scope['in_pod'](sent['job'])))")
# The lending port's 404 document, byte for byte (conformance/cases/lending/entry.json, unknown-secret)
NOT_FOUND = '{"status":404,"title":"Not Found"}'
# What that 404 may carry: its type and the HTTP server's own framing (entry.json's only_headers)
FRAMING = {"content-type", "content-length", "date", "connection", "keep-alive", "transfer-encoding"}
# The pod's own empty result for a person the lending airlock does not admit (entry.json, no-role-calls): its
# rule_version is the lending version's revision
SILENT = ('{{"entity":"","row_count":0,"columns":[],"rows":[],"rule_version":{},"rules":[],"sql_hash":"",'
          '"labels":null,"obligations_hash":"","data_source":null}}')
# How long the kubelet may take to refresh a pod's Secret files, and then some
REFRESH = 120
# How many times a patch of an Airlock is tried when something wrote the Airlock since it was read
CONFLICTS = 5
# The Airlock resource definition, as this repository's crds/airlocks.yaml names it, which holds spec.lending; the
# chart's copy is a release's, and an install keeps the one it was first installed with
CRD = "airlocks.aisolate.dev"
CRD_FILE = Path(__file__).resolve().parent.parent / "crds" / "airlocks.yaml"
JWT = re.compile(r"eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*")
# A lending's secret is 43 characters of the base64url alphabet; no name of the cluster's has a capital in it
SECRET_FORM = re.compile(r"(?<![A-Za-z0-9_-])(?=[a-z0-9_-]{0,42}[A-Z])[A-Za-z0-9_-]{43}(?![A-Za-z0-9_-])")


class Failed(Exception):
    """A step's assertion that did not hold: its sentence ends the run."""


class Precondition(Exception):
    """What the run needs before its first step: exit 2."""


class Stop(Exception):
    """A step failed, and its FAIL line and output are printed."""


# Every token the run holds: whatever is printed has them replaced
HIDDEN: set[str] = set()


def scrub(text: str) -> str:
    for value in HIDDEN:
        text = text.replace(value, "<token>")
    return SECRET_FORM.sub("<secret>", JWT.sub("<token>", text))


@dataclass
class Version:
    runtime: str
    space: str
    airlock: str
    name: str
    # Read from the cluster before the first step, or set by a step for those after it: each later step uses what the
    # cluster and the call gave, not a guess of them
    tools: list[str] = field(default_factory=list)
    lent: list[str] = field(default_factory=list)
    unlent: str = ""
    rows: int = -1
    called: float = 0.0
    arrival: float = 0.0

    @property
    def path(self) -> str:
        return f"{self.space}/{self.airlock}/{self.name}"

    @property
    def airlock_pod(self) -> str:
        """Its airlock pod's Service, where the lending port is."""
        return f"{self.space}-{self.airlock}-{self.name}-airlock"

    @property
    def mcp_server(self) -> str:
        return f"{self.space}-{self.airlock}-{self.name}-mcp-server"

    @property
    def url(self) -> str:
        return f"http://{self.airlock_pod}:8082/lending/mcp"

    @property
    def selector(self) -> str:
        return (f"aisolate.dev/role=airlock,aisolate.dev/space={self.space},aisolate.dev/airlock={self.airlock},"
                f"aisolate.dev/version={self.name}")


# Printed only when its step fails: a PASS stays one line, a FAIL shows how it got there
LOG: list[str] = []


def log(message: str) -> None:
    LOG.append(f"{datetime.now(UTC):%H:%M:%S} {message}")


def short(value, limit: int = 400) -> str:
    """The value as text, cut to the limit once its tokens and secrets are replaced: cut first, a part of one would
    survive the cut and no longer be recognised."""
    text = scrub(value if isinstance(value, str) else json.dumps(value, separators=(",", ":"), ensure_ascii=False))
    return text if len(text) <= limit else text[:limit] + "…"


def version_of(runtime: str, value: str) -> Version:
    match = PATH.match(value)
    if not match:
        raise Precondition(f"--{runtime} {value}: expected <space>/<airlock>/<version>")
    return Version(runtime, *match.groups())


def claims_of(token: str) -> dict:
    payload = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))


def call_body(tool: str, arguments: dict) -> str:
    return json.dumps({"jsonrpc": "2.0", "id": 3, "method": "tools/call",
                       "params": {"name": tool, "arguments": arguments}}, separators=(",", ":"))


def own_tools(document: dict) -> list[str]:
    """An AirlockVersion's own tools, in its order: a name with a / is one it borrows."""
    return [t for t in (document.get("spec") or {}).get("tools") or [] if isinstance(t, str) and "/" not in t]


def lending_of(airlock: dict) -> dict:
    lending = (airlock.get("spec") or {}).get("lending")
    return lending if isinstance(lending, dict) else {}


def entry_for(airlock: dict, borrower: Version) -> dict | None:
    """The lending Airlock's entry for the borrowing airlock, in its space; None when it has none."""
    return next((entry for entry in lending_of(airlock).get("to") or [] if is_borrower(entry, borrower)), None)


def lends_exactly(airlock: dict, lender: Version, borrower: Version, tool: str) -> bool:
    """The Airlock holds the very lending --lend writes: nothing to write."""
    entry = entry_for(airlock, borrower)
    return lending_of(airlock).get("version") == lender.name and entry is not None and entry.get("tools") == [tool]


def described_lending(airlock: dict, borrower: Version) -> str:
    """What a lending Airlock lends the borrowing airlock, its version and tools: all it says of a lending."""
    entry = entry_for(airlock, borrower) or {}
    return (f"Airlock {airlock['metadata']['name']} lent {', '.join(map(str, entry.get('tools') or [])) or 'no tool'} "
            f"to {borrower.space}/{borrower.airlock} from version {lending_of(airlock).get('version')}")


def crd_lends(crd: dict) -> bool:
    """Whether every served version of the Airlock resource definition keeps spec.lending: the API server drops a
    field its schema lacks, unless the schema keeps unknown fields."""
    served = [v for v in (crd.get("spec") or {}).get("versions") or [] if isinstance(v, dict) and v.get("served")]

    def keeps(version: dict) -> bool:
        spec = ((((version.get("schema") or {}).get("openAPIV3Schema") or {}).get("properties") or {}).get("spec")
                or {})
        return "lending" in (spec.get("properties") or {}) or spec.get("x-kubernetes-preserve-unknown-fields") is True

    return bool(served) and all(keeps(v) for v in served)


def lends(airlock: dict, lender: Version, borrower: Version, tool: str) -> bool:
    entry = entry_for(airlock, borrower)
    return (lending_of(airlock).get("version") == lender.name and entry is not None
            and tool in (entry.get("tools") or []))


def is_borrower(entry, borrower: Version) -> bool:
    """An entry is the borrowing airlock's by its space and its id, as the controller reads it."""
    return isinstance(entry, dict) and (entry.get("space"), entry.get("airlock")) == (borrower.space, borrower.airlock)


def lending_patch(airlock: dict, lender: Version, borrower: Version, tool: str) -> dict:
    """The merge patch that lends the tool to the borrowing airlock from the lending version, the entries for other
    airlocks kept. Over the resourceVersion read: a change written since is a conflict, not lost."""
    lending = lending_of(airlock)
    others = [e for e in lending.get("to") or [] if not is_borrower(e, borrower)]
    namesake = [e.get("space") for e in others if isinstance(e, dict) and e.get("airlock") == borrower.airlock]
    if namesake:
        # One entry per airlock id, whatever its space: a second would make the loader refuse the whole block
        raise Precondition(f"Airlock {lender.airlock} lends to an airlock {borrower.airlock} of space {namesake[0]}, "
                           f"not {borrower.space}: --lend would write a second entry for that id, which the loader "
                           "refuses; remove that entry first")
    if others and lending.get("version") not in (None, lender.name):
        raise Precondition(f"Airlock {lender.airlock} lends from version {lending.get('version')} to "
                           f"{[e.get('airlock') for e in others if isinstance(e, dict)]}: --lend would lend those from "
                           f"{lender.name} instead; lend from {lender.name} yourself, or name its lending version")
    to = [*others, {"space": borrower.space, "airlock": borrower.airlock, "tools": [tool]}]
    return {"metadata": {"resourceVersion": airlock["metadata"]["resourceVersion"]},
            "spec": {"lending": {"version": lender.name, "to": to}}}


def withdrawal_patch(airlock: dict, borrower: Version) -> dict | None:
    """The merge patch that removes the borrowing airlock's entry, the whole block when no other remains; None when the
    Airlock has no such entry."""
    lending = lending_of(airlock)
    to = lending.get("to") or []
    rest = [e for e in to if not is_borrower(e, borrower)]
    if len(rest) == len(to):
        return None
    return {"metadata": {"resourceVersion": airlock["metadata"]["resourceVersion"]},
            "spec": {"lending": {"version": lending.get("version"), "to": rest} if rest else None}}


def helm_values(values: dict, lenders: list[Version], release: str) -> bool:
    """Whether the release's chart probes lending ports; refused when the values helm test reads miss a version's
    Service, since helm test would report it skipped and pass."""
    test = (values or {}).get("test") or {}
    flags, wanted = [], {"toolServers": [v.mcp_server for v in lenders]}
    probes_lending = "lendingServices" in test
    if probes_lending:
        wanted["lendingServices"] = [v.airlock_pod for v in lenders]
    for key, services in wanted.items():
        named = test.get(key) or []
        absent = [s for s in services if s not in named]
        if absent:
            flags.append(f"--set-json 'test.{key}={json.dumps(named + absent)}'")
    if flags:
        raise Precondition(f"the release's test values do not name every lending version's Services: helm upgrade "
                           f"{release} <its chart> --reuse-values {' '.join(flags)} first")
    return probes_lending


async def in_pod(job: dict, transport=None) -> str:
    """The client inside the borrowing airlock's pod, sent there as source with its job: the standard library, mcp and
    httpx2 alone, those of the Python airlock's image, and no name of this file but its own. It reads the lending's url
    and secret from borrowed.json, sends what the job asks with the secret as read, and answers one JSON object in
    which every token and secret it held is replaced; borrowed.json itself is never printed. ``transport`` is a test's
    stand-in for the network."""
    import json
    import os
    import re
    import sys
    import traceback
    from importlib import metadata

    # The image's PYTHONPATH (apps/airlock-python/Dockerfile), should an exec not carry the image's environment
    site = "/app/.venv/lib/python3.13/site-packages"
    if os.path.isdir(site) and site not in sys.path:
        sys.path.insert(0, site)
    alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    path = os.path.join(os.environ.get("AISOLATE_LENDING_DIR") or "/var/run/aisolate/lending", "borrowed.json")
    hidden = [job["token"]] if job.get("token") else []
    sent_json = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"}

    def borrowed() -> list[dict]:
        with open(path, encoding="utf-8") as file:
            document = json.load(file)
        entries = document.get("from") if isinstance(document, dict) else None
        if not isinstance(entries, list):
            raise TypeError(f"{path} holds no list under from")
        entries = [entry for entry in entries if isinstance(entry, dict)]
        hidden.extend(e["secret"] for e in entries if isinstance(e.get("secret"), str) and e["secret"])
        return entries

    def described(entry: dict) -> dict:
        """All the answer may say of an entry: its members but the secret, and whether that has a secret's form."""
        secret = entry.get("secret")
        return {**{key: entry.get(key) for key in ("space", "airlock", "version", "url", "tools")},
                "secret_in_form": isinstance(secret, str) and re.fullmatch(r"[A-Za-z0-9_-]{43}", secret) is not None}

    def find(entries: list[dict], lender: dict) -> dict | None:
        return next((e for e in entries if (e.get("space"), e.get("airlock")) == (lender["space"], lender["airlock"])),
                    None)

    def headers(entry: dict, alter: bool = False) -> dict:
        secret = entry["secret"]
        if alter:
            # Another character of the alphabet in the last place: the secret's form kept, its hash another
            secret = secret[:-1] + alphabet[(alphabet.find(secret[-1:]) + 1) % len(alphabet)]
            hidden.append(secret)
        sent = {"AIsolate-Lending": secret, "AIsolate-Borrowing-Version": job["version"]}
        if job.get("token"):
            sent["Authorization"] = f"Bearer {job['token']}"
        return sent

    async def work() -> dict:
        import httpx2
        from mcp.client import Client
        from mcp.client.streamable_http import streamable_http_client

        entries = borrowed()
        if job["do"] == "probe":
            # The secret with no token: 401 once the lending pod's lent.json holds its hash, 404 before
            statuses = {}
            async with httpx2.AsyncClient(timeout=15, trust_env=False, transport=transport) as http:
                for lender in job["lenders"]:
                    entry = find(entries, lender)
                    if entry is None or not all(isinstance(entry.get(key), str) for key in ("url", "secret")):
                        continue
                    try:
                        response = await http.post(entry["url"], headers={**headers(entry), **sent_json},
                                                   content=b'{"jsonrpc":"2.0","id":1,"method":"tools/list"}')
                        statuses[f"{lender['space']}/{lender['airlock']}"] = response.status_code
                    except httpx2.HTTPError as failure:
                        statuses[f"{lender['space']}/{lender['airlock']}"] = f"{type(failure).__name__}: {failure}"
            return {"entries": [described(e) for e in entries], "statuses": statuses,
                    "packages": {name: metadata.version(name) for name in ("mcp", "httpx2")}}
        entry = find(entries, job["lender"])
        if entry is None:
            raise LookupError(f"{path} holds no lending of {job['lender']['space']}/{job['lender']['airlock']}; it "
                              f"names {[(e.get('space'), e.get('airlock')) for e in entries]}")
        if job["do"] == "post":
            async with httpx2.AsyncClient(timeout=60, trust_env=False, transport=transport) as http:
                response = await http.post(entry["url"], content=job["body"].encode("utf-8"),
                                           headers={**headers(entry, job.get("alter", False)), **sent_json})
            return {"lending": described(entry), "status": response.status_code,
                    "headers": [[name.lower(), value] for name, value in response.headers.multi_items()],
                    "body": response.content.decode("utf-8", "replace")}
        seen: list[str] = []

        async def record(response) -> None:
            request = response.request
            # A body the client streamed is not kept to be read again: its method is then unknown, not a failure.
            try:
                message = json.loads(request.content) if request.content else {}
                method = message.get("method") if isinstance(message, dict) else "?"
            except (ValueError, httpx2.RequestNotRead):
                method = "?"
            seen.append(f"{request.method} {method or ''} {response.status_code}".replace("  ", " "))

        # No mode given: the client's default, which probes the newer era first and falls back to the handshake.
        async with (httpx2.AsyncClient(timeout=60, trust_env=False, transport=transport, headers=headers(entry),
                                       event_hooks={"response": [record]}) as http,
                    Client(streamable_http_client(entry["url"], http_client=http)) as client):
            info = client.server_info
            answer = {"lending": described(entry), "protocol": client.protocol_version,
                      "server": [getattr(info, "name", None), getattr(info, "version", None)]}
            if job["do"] == "list":
                listed = await client.list_tools()
                return {**answer, "tools": [tool.name for tool in listed.tools], "requests": seen}
            result = await client.call_tool(job["tool"], job["arguments"])
        return {**answer, "requests": seen, "is_error": result.is_error,
                "texts": [getattr(block, "text", None) for block in result.content],
                "structured": result.structured_content, "meta": result.meta}

    def hide(text: str) -> str:
        for value in hidden:
            text = text.replace(value, "<hidden>")
        return text

    try:
        outcome = {"ok": True, **await work()}
    # Whatever stopped the job is its answer, with its trace: the script reads it as the step's FAIL, its secrets
    # replaced, where a trace the interpreter printed would hold them as they are. Replaced before the trace is cut:
    # a value the cut split would no longer be found.
    except Exception as failure:  # noqa: BLE001
        outcome = {"ok": False, "error": hide(f"{type(failure).__name__}: {failure}"),
                   "trace": hide(traceback.format_exc())[-4000:]}
    return hide(json.dumps(outcome, ensure_ascii=False, default=str))


CLIENT = inspect.getsource(in_pod)


@dataclass
class Run:
    args: argparse.Namespace
    person: str
    person_password: str
    outsider: str
    outsider_password: str
    client: str
    auditor: str
    auditor_password: str
    operators_client: str
    arguments: dict
    borrower: Version
    lenders: list[Version]
    pod: str = ""
    start: str = ""
    # The line's user and client for each of the two, from their tokens: the e-mail, or the sub without one, and azp
    users: dict = field(default_factory=dict)
    packages: dict = field(default_factory=dict)
    probes_lending: bool = True
    # Whether the install's Airlock resource definition keeps spec.lending; None when this user cannot read it
    crd_lends: bool | None = None
    # Per lending airlock, the lending to the borrowing airlock that stood before the run and that it changes or removes
    replaced: dict = field(default_factory=dict)
    # Said before the first step
    notes: list = field(default_factory=list)

    # Fresh for each use: a token lives minutes, and the run may last longer.
    async def token(self, http: httpx2.AsyncClient, who: str) -> str:
        if who == "auditor":
            url, client, user, password, scope = (self.args.operators_token_url, self.operators_client, self.auditor,
                                                  self.auditor_password, SCOPES_OPERATORS)
        else:
            user, password = ((self.person, self.person_password) if who == "person"
                              else (self.outsider, self.outsider_password))
            url, client, scope = self.args.users_token_url, self.client, SCOPES_USERS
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

    def kube(self, flag: str) -> list[str]:
        return [flag, self.args.kube_context] if self.args.kube_context else []

    def kubectl_command(self, *words: str) -> list[str]:
        return ["kubectl", *self.kube("--context"), "-n", self.args.namespace, *words]

    def exec_command(self) -> list[str]:
        return self.kubectl_command("exec", "-i", self.pod, "-c", "airlock", "--", POD_PYTHON, "-c", BOOTSTRAP)

    async def kubectl(self, *words: str) -> str:
        command = self.kubectl_command(*words)
        log("$ " + " ".join(command))
        try:
            done = await asyncio.to_thread(subprocess.run, command, check=False, capture_output=True, text=True,
                                           timeout=120)
        except subprocess.TimeoutExpired:
            raise Failed(f"kubectl {' '.join(words[:3])}… gave no answer in 120 s") from None
        if done.returncode != 0:
            raise Failed(f"kubectl {' '.join(words[:3])}… exited {done.returncode}: {short(done.stderr.strip(), 600)}")
        # A warning comes on standard error with exit 0: an unknown field the API server dropped, for one
        if done.stderr.strip():
            log(f"kubectl {' '.join(words[:3])}… said: {short(done.stderr.strip(), 600)}")
        return done.stdout

    async def kube_json(self, *words: str) -> dict:
        text = await self.kubectl(*words)
        try:
            return json.loads(text)
        except ValueError:
            raise Failed(f"kubectl {' '.join(words[:3])}… answered no JSON: {short(text, 300)}") from None

    async def resource(self, kind: str, name: str = "") -> dict:
        return await self.kube_json("get", f"{kind}.aisolate.dev", *([name] if name else []), "-o", "json")

    def fate(self, changed: bool, done: bool) -> str:
        """What the run does, or did, to a lending to the borrowing airlock that stood before it: --lend replaces one
        that differs from its own, --withdraw removes it."""
        tool = self.args.tool
        what = ([("--lend replaced it with " if done else "--lend replaces it with ") + f"{tool} alone"] if changed
                else []) + ([("--withdraw removed it" if done else "--withdraw removes it at the end")]
                            if self.args.withdraw else [])
        return " and ".join(what)

    def crd_advice(self, lead: str = "has no spec.lending") -> str:
        """What to run when the install's Airlock resource definition has no spec.lending, and why; ``lead`` says how
        sure the run is that it has none."""
        context = f" --context {self.args.kube_context}" if self.args.kube_context else ""
        return (f"the install's Airlock resource definition ({CRD}) {lead}: a chart whose CRDs predate the field "
                "installs one without it, which helm upgrade never updates, and the API server then drops spec.lending "
                "from every write, so no lending can be written or held. Apply this repository's, as the chart's "
                f"README says CRDs are updated, then run again: kubectl{context} apply --server-side --force-conflicts "
                f"-f {CRD_FILE}")

    async def client_in_pod(self, job: dict) -> dict:
        """The client's answer to one job, run in the borrowing pod; the token, when the job has one, in the line
        written to its standard input."""
        command = self.exec_command()
        log(f"$ {' '.join(command[:-1])} '<the bootstrap>' < the client and the job "
            f"{short({k: v for k, v in job.items() if k != 'token'}, 600)}"
            + (", a token" if job.get("token") else ""))
        sent = json.dumps({"source": CLIENT, "job": job}) + "\n"
        try:
            done = await asyncio.to_thread(subprocess.run, command, input=sent, check=False, capture_output=True,
                                           text=True, timeout=180)
        except subprocess.TimeoutExpired:
            raise Failed(f"the client in {self.pod} gave no answer in 180 s") from None
        lines = done.stdout.strip().splitlines()
        try:
            outcome = json.loads(lines[-1]) if lines else None
        except ValueError:
            outcome = None
        if done.returncode != 0 or not isinstance(outcome, dict):
            raise Failed(f"the client in {self.pod} exited {done.returncode}: "
                         f"{short(scrub(done.stderr.strip() or done.stdout.strip()), 1500)}")
        if not outcome.get("ok"):
            log(f"the client's trace: {scrub(str(outcome.get('trace')))}")
            raise Failed(f"the client in {self.pod} failed: {scrub(str(outcome.get('error')))}")
        log(f"the client's answer: {short(scrub(json.dumps(outcome, ensure_ascii=False)), 3000)}")
        return outcome

    async def job(self, lender: Version, do: str, who: str = "", **more) -> dict:
        job = {"do": do, "lender": {"space": lender.space, "airlock": lender.airlock}, "version": self.borrower.name,
               **more}
        if who:
            async with httpx2.AsyncClient(timeout=60) as http:
                job["token"] = await self.token(http, who)
        return job

    async def probe(self, lenders: list[Version]) -> dict:
        return await self.client_in_pod({"do": "probe", "version": self.borrower.name,
                                         "lenders": [{"space": v.space, "airlock": v.airlock} for v in lenders]})

    async def lines(self, http: httpx2.AsyncClient, lender: Version) -> list[dict]:
        """The summaries of every line of the lending airlock since the run's start, every page."""
        found, cursor = [], None
        while True:
            params = {"space": lender.space, "airlock": lender.airlock, "from": self.start, "limit": "200"}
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

    async def settled(self, http: httpx2.AsyncClient, lender: Version, what: str, match) -> tuple[list, list]:
        """The lending airlock's lines that match, and all its lines, since the start, once one matches and the list has
        stopped growing: the pod hands its lines to the backend after it answers, so the first is waited for, and a
        second, which would be one too many, is given time to arrive."""
        found: list[dict] = []
        for _ in range(60):
            found = [line for line in await self.lines(http, lender) if match(line)]
            if found:
                break
            await asyncio.sleep(1)
        if not found:
            raise Failed(f"no {what} line of {lender.airlock} since {self.start} after 60 s")
        if not lender.arrival:
            lender.arrival = time.monotonic() - lender.called
        await asyncio.sleep(5)
        everything = await self.lines(http, lender)
        log(f"lines of {lender.airlock} since {self.start}: {short(everything, 2000)}")
        return [line for line in everything if match(line)], everything

    async def line(self, http: httpx2.AsyncClient, summary: dict) -> dict:
        response = await http.get(f"{self.args.api}/v1/audit/events/{summary['id']}",
                                  headers=await self.bearer(http, "auditor"))
        if response.status_code != 200:
            raise Failed(f"HTTP {response.status_code} for audit line {summary['id']}: {short(response.text, 300)}")
        log(f"audit line {summary['id']}: {short(response.json(), 1500)}")
        return response.json()["event"]

    def sealed_call(self, line: dict, summary: dict, tool: str) -> str:
        """The line is sealed for its person, and its one tool entry names the tool and holds no arguments, which only
        its sealed part keeps. Returns the key it is sealed with."""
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
        sealed = ((line.get("sealed") or {}).get("parts") or {}).get("tools")
        if (not isinstance(sealed, list) or len(sealed) != 1 or not isinstance(sealed[0], dict)
                or not all(isinstance(sealed[0].get(k), str) and sealed[0][k] for k in ("c", "n"))):
            raise Failed(f"sealed.parts.tools holds {short(sealed)}, not the one call's arguments sealed (c and n)")
        return key

    def names_the_borrower(self, line: dict) -> str:
        """borrower is the borrowing space, airlock and version. Its place on the line, right after client, is the
        pod's line's and the conformance vectors hold it: the backend keeps a line's JSON with sorted keys
        (docs/audit.md, Storage), so the line read here cannot show it."""
        b = self.borrower
        wanted = {"space": b.space, "airlock": b.airlock, "version": b.name}
        if line.get("borrower") != wanted:
            raise Failed(f"the line's borrower is {line.get('borrower')!r}, not {wanted}")
        return f"borrower {b.path}"

    def same_person(self, summary: dict, lender: Version, who: str) -> None:
        user, client = self.users[who]
        if (summary.get("user") or "").lower() != user.lower() or summary.get("client") != client:
            raise Failed(f"the line names user {summary.get('user')!r} through {summary.get('client')!r}, not {user} "
                         f"through {client}")
        if summary.get("version") != lender.name:
            raise Failed(f"the line is version {summary.get('version')!r}'s, not {lender.name}'s")

    # A lending written by hand lasts until the backend's next resync, on an install with the backend: each step that
    # sends a request first finds it standing, or writes it again with --lend.
    async def still_lent(self, lender: Version) -> str:
        airlock = await self.resource("airlocks", lender.airlock)
        if lends(airlock, lender, self.borrower, self.args.tool):
            return ""
        lost = (f"Airlock {lender.airlock} no longer lends {self.args.tool} to {self.borrower.space}/"
                f"{self.borrower.airlock} from {lender.name}: on an install with the backend, its resync writes each "
                "Airlock whole and drops a lending written by hand (AISOLATE_CLUSTER_RESYNC, five minutes by default)")
        if not self.args.lend:
            raise Failed(f"{lost}; rerun with --lend")
        log(f"{lost}: written again")
        return f" (lent again first, {await self.write_lendings([lender])})"

    async def patch(self, lender: Version, build, holds, wanted: str) -> dict | None:
        """One merge patch of a lending Airlock, which ``build`` makes from the Airlock as just read (None: nothing to
        write, and None is the answer), then the Airlock read back: the API server takes a write that holds a field
        its resource definition lacks, drops the field and says so on kubectl's standard error alone. The patch is
        over the resourceVersion read, and the controller writes the status of every Airlock of a space when a
        lending in it changes: a write between the read and the patch is a conflict, after which both are made
        again, CONFLICTS tries in all."""
        for left in reversed(range(CONFLICTS)):
            patch = build(await self.resource("airlocks", lender.airlock))
            if patch is None:
                return None
            try:
                await self.kubectl("patch", "airlocks.aisolate.dev", lender.airlock, "--type", "merge", "-p",
                                   json.dumps(patch))
                break
            except Failed as failure:
                if "Error from server (Conflict)" not in str(failure) or not left:
                    raise
                log(f"Airlock {lender.airlock} was written between the read and the patch: read and patched again")
                await asyncio.sleep(1)
        airlock = await self.resource("airlocks", lender.airlock)
        if not holds(airlock):
            cause = (self.crd_advice("most likely has no spec.lending, as kubectl's warning above may say")
                     if self.crd_lends is not True else "something else wrote the Airlock meanwhile")
            raise Failed(f"kubectl took the patch of Airlock {lender.airlock}, but read back its spec.lending is "
                         f"{lending_of(airlock) or None}, not {wanted}: {cause}")
        return airlock

    def named(self, probe: dict) -> dict:
        """The lendings the borrowing pod's borrowed.json names, by lending space and airlock."""
        return {(e.get("space"), e.get("airlock")): e for e in probe["entries"]}

    async def wait_for(self, lenders: list[Version], pending, failure, standing: bool = False) -> float:
        """Probes the borrowing pod every five seconds, up to REFRESH seconds, until ``pending`` finds nothing left in
        what it reads; ``failure`` says what was left at the deadline. ``standing``: each lending Airlock must still
        hold the lending meanwhile, which the backend's resync may drop again. The seconds it took."""
        started = time.monotonic()
        while True:
            left = pending(await self.probe(lenders))
            if not left:
                return time.monotonic() - started
            for v in lenders if standing else []:
                if not lends(await self.resource("airlocks", v.airlock), v, self.borrower, self.args.tool):
                    raise Failed(f"Airlock {v.airlock} lost the lending while the run waited for the pods to read it: "
                                 "the backend's resync (AISOLATE_CLUSTER_RESYNC) wrote it whole again; run again")
            if time.monotonic() - started > REFRESH:
                raise Failed(failure(left))
            await asyncio.sleep(5)

    async def write_lendings(self, lenders: list[Version]) -> str:
        """Lends --tool to the borrowing airlock from each lending version, then waits until both pods read that
        lending. What the pods read is compared with what the borrowing pod read before the first write, never taken
        at first sight: a lending its borrowed.json named then (the one the run replaces, or the one the backend's
        resync dropped while the kubelet had yet to refresh the file) is first seen gone, and only then is the lending
        written, so the controller makes its secret anew and the entry the wait finds next holds that secret, which
        the lending pod must then know. A lending the Airlock holds already as the run would write it is waited for
        as it stands. Says what it did, for the step's line."""
        b, tool = self.borrower, self.args.tool
        before = self.named(await self.probe(lenders))
        writing, done = [], []
        for lender in lenders:
            airlock = await self.resource("airlocks", lender.airlock)
            if lends_exactly(airlock, lender, b, tool):
                done.append(f"{lender.airlock} lent so already")
                continue
            writing.append(lender)
            if entry_for(airlock, b) is not None:
                if self.replaced.get(lender.airlock, ("", False))[1] is False:
                    self.replaced[lender.airlock] = (described_lending(airlock, b), True)
                await self.patch(lender, lambda a: withdrawal_patch(a, b), lambda a: entry_for(a, b) is None,
                                 f"without an entry for {b.airlock}")
        stale = [v for v in writing if (v.space, v.airlock) in before]
        if stale:
            took = await self.wait_for(
                stale, lambda probe: [v.path for v in stale if (v.space, v.airlock) in self.named(probe)],
                lambda left: f"after {REFRESH} s the borrowing pod's borrowed.json still names the lending of {left} "
                             "it named before the write")
            done.append(f"the lending of {', '.join(v.airlock for v in stale)} borrowed.json named before seen gone "
                        f"after {took:.0f} s")
        for lender in writing:
            try:
                await self.patch(lender, lambda a, v=lender: lending_patch(a, v, b, tool),
                                 lambda a, v=lender: lends_exactly(a, v, b, tool),
                                 f"lending {tool} to {b.space}/{b.airlock} from {lender.name}")
            except Precondition as refused:
                raise Failed(str(refused)) from None
            done.append(f"{lender.airlock} written and read back")

        def unnamed(probe: dict) -> list[str]:
            named = self.named(probe)
            return [v.path for v in lenders
                    if ((named.get((v.space, v.airlock)) or {}).get("version"),
                        (named.get((v.space, v.airlock)) or {}).get("url")) != (v.name, v.url)]

        def unknown(probe: dict) -> dict:
            return {v.path: probe["statuses"].get(f"{v.space}/{v.airlock}") for v in lenders
                    if probe["statuses"].get(f"{v.space}/{v.airlock}") != 401}

        named_after = await self.wait_for(
            lenders, unnamed, standing=True,
            failure=lambda left: f"after {REFRESH} s the borrowing pod's borrowed.json names no lending of {left} from "
                                 "its version at its address: the lending Airlock's problems below say why")
        known_after = await self.wait_for(
            lenders, unknown, standing=True,
            failure=lambda left: f"after {REFRESH} s more, the entry answers the secret borrowed.json holds, sent with "
                                 f"no token, with {left}, not 401: the lending pod's lent.json does not hold its hash")
        return (f"{'; '.join(done)}; borrowed.json named {'both lendings' if len(lenders) > 1 else 'the lending'} "
                f"after {named_after:.0f} s more, and each entry answered its secret with 401 when sent no token after "
                f"{known_after:.0f} s more")

    async def lend(self) -> str:
        return (f"the spec.lending of {' and of '.join(v.airlock for v in self.lenders)} each lends {self.args.tool} "
                f"to {self.borrower.space}/{self.borrower.airlock}: {await self.write_lendings(self.lenders)}")

    async def remove_lendings(self) -> list[str]:
        """The entry for the borrowing airlock removed from each lending Airlock that holds one, and read back; the
        Airlocks it was removed from. Every lender is attempted whatever befell the one before, so a withdrawal after a
        FAIL leaves none untried; then what failed is raised, naming each."""
        removed, failed = [], []
        for lender in self.lenders:
            try:
                if await self.patch(lender, lambda a: withdrawal_patch(a, self.borrower),
                                    lambda a: entry_for(a, self.borrower) is None,
                                    f"without an entry for {self.borrower.airlock}") is not None:
                    removed.append(lender.airlock)
            except (Failed, ValueError, OSError, subprocess.SubprocessError) as failure:
                # A Failed is its own sentence; anything else is named by its type too, as its trace would have
                said = str(failure) if isinstance(failure, Failed) else f"{type(failure).__name__}: {failure}"
                failed.append(f"Airlock {lender.airlock}: {said}")
        if failed:
            raise Failed(f"the entry for {self.borrower.airlock} removed from {removed or 'no Airlock'}; not from "
                         + "; nor from ".join(failed))
        return removed

    async def withdraw(self) -> str:
        removed = await self.remove_lendings()
        took = await self.wait_for(
            self.lenders,
            lambda probe: [v.path for v in self.lenders if (v.space, v.airlock) in self.named(probe)],
            lambda left: f"after {REFRESH} s the borrowing pod's borrowed.json still names the lending of {left}")
        return (f"the entry for {self.borrower.airlock} removed from {removed or 'neither Airlock (none held one)'} "
                f"and read back; borrowed.json names neither lending after {took:.0f} s")

    async def lists(self, lender: Version) -> str:
        again = await self.still_lent(lender)
        outcome = await self.client_in_pod(await self.job(lender, "list", "person"))
        lending = outcome["lending"]
        if lending.get("version") != lender.name or lending.get("url") != lender.url:
            raise Failed(f"borrowed.json gives the lending version {lending.get('version')!r} at "
                         f"{lending.get('url')!r}, not {lender.name} at {lender.url}")
        if not lending.get("secret_in_form"):
            raise Failed("the lending's secret in borrowed.json is not 43 characters of the base64url alphabet")
        if tuple(outcome["server"]) != (f"{lender.space}/{lender.airlock}", lender.name):
            raise Failed(f"the entry names itself {outcome['server']}, not {lender.space}/{lender.airlock} "
                         f"{lender.name}")
        if outcome["tools"] != lender.lent:
            # A person the lending airlock does not admit lists no tools, and is told nothing more
            hint = (f": {self.person} may hold no role the lending airlock or its space lists (E2E_PERSON_*, see the "
                    "header), and a person the entry does not admit lists no tools" if outcome["tools"] == [] else "")
            raise Failed(f"the entry lists {outcome['tools']}; the tools lent to {self.borrower.airlock} that the "
                         f"version lists, in the lending's order, are {lender.lent}{hint}")
        return (f"from {self.pod}: borrowed.json's url {lender.url} and a secret of 43 characters; protocol "
                f"{outcome['protocol']}, the requests {', '.join(outcome['requests'])}; the tools {outcome['tools']}, "
                f"those lent in the lending's order{again}")

    async def calls(self, lender: Version) -> str:
        again = await self.still_lent(lender)
        outcome = await self.client_in_pod(await self.job(lender, "call", "person", tool=self.args.tool,
                                                          arguments=self.arguments))
        lender.called = time.monotonic()
        texts = outcome["texts"]
        if outcome["is_error"]:
            raise Failed(f"the call answered isError true: {short(texts)}")
        if len(texts) != 1 or not isinstance(texts[0], str):
            raise Failed(f"expected one text content block, found {short(texts)}")
        try:
            parsed = json.loads(texts[0])
        except ValueError:
            raise Failed(f"the text is no JSON: {short(texts[0])}") from None
        if outcome["structured"] != parsed:
            raise Failed("structuredContent is not the text's parse")
        if outcome["meta"] is not None:
            raise Failed(f"the result carries _meta {short(outcome['meta'])}, which the entry never passes on")
        rows = parsed.get("row_count") if isinstance(parsed, dict) else None
        if not isinstance(rows, int) or isinstance(rows, bool) or rows <= 0:
            raise Failed(f"row_count is {rows!r}: the person's e-mail must be that of a row the tool reads")
        lender.rows = rows
        return (f"{self.args.tool} {json.dumps(self.arguments)}: row_count {rows} from {parsed.get('entity')}, "
                f"structuredContent equal to the text ({len(texts[0])} characters){again}")

    async def tool_call_line(self, lender: Version) -> str:
        async with httpx2.AsyncClient(timeout=60) as http:
            found, _ = await self.settled(http, lender, "tool_call", lambda line: line.get("event") == "tool_call")
            if len(found) != 1:
                raise Failed(f"one call, {len(found)} tool_call lines since {self.start}")
            summary = found[0]
            self.same_person(summary, lender, "person")
            if summary.get("outcome") != "answered":
                raise Failed(f"the line's outcome is {summary.get('outcome')!r}, not answered")
            line = await self.line(http, summary)
        if line.get("event") != "tool_call":
            raise Failed(f"audit line {summary['id']} is a {line.get('event')!r} line")
        key = self.sealed_call(line, summary, self.args.tool)
        entry = line["tools"][0]
        if entry.get("rows") != lender.rows or entry.get("error") is not None:
            raise Failed(f"the line records {entry.get('rows')!r} rows and error {entry.get('error')!r}; the call "
                         f"returned {lender.rows} rows")
        return (f"audit line {summary['id']}: tool_call {entry['name']}, rows {entry['rows']}, outcome answered, "
                f"{summary['user']} through {summary['client']}, {self.names_the_borrower(line)}, sealed with key "
                f"{key}, no args in its tool entry; it arrived {lender.arrival:.0f} s after the call")

    async def wrong_secret(self, lender: Version) -> str:
        again = await self.still_lent(lender)
        async with httpx2.AsyncClient(timeout=60) as http:
            before = len(await self.lines(http, lender))
        outcome = await self.client_in_pod(await self.job(lender, "post", "person", alter=True,
                                                          body=call_body(self.args.tool, self.arguments)))
        names = sorted({name for name, _ in outcome["headers"]})
        types = [value for name, value in outcome["headers"] if name == "content-type"]
        if outcome["status"] != 404:
            raise Failed(f"HTTP {outcome['status']} {short(outcome['body'], 200)}, expected 404")
        if types != ["application/problem+json"]:
            raise Failed(f"the 404's Content-Type is {types}, not application/problem+json")
        if outcome["body"] != NOT_FOUND:
            raise Failed(f"the 404's body is {outcome['body']!r}, not {NOT_FOUND} byte for byte")
        # The HTTP server's own framing and the type alone: a challenge or x-aisolate-revision would tell the pod's
        pods = [name for name in names if name not in FRAMING]
        if pods:
            raise Failed(f"the 404 carries {pods}, a header of the pod's: the headers {names}")
        # The control: the right secret, at once and with no token, is still proven (401, judged after the secret, and
        # no line). A lending gone in between would answer the changed secret's 404 as well, which then proves nothing.
        control = (await self.probe([lender]))["statuses"].get(f"{lender.space}/{lender.airlock}")
        if control != 401:
            raise Failed(f"the right secret, sent right after with no token, answered {control}, not 401: the lending "
                         "did not stand when the changed secret got its 404, which then proves nothing")
        # Long enough for a line to arrive: three times what step 3's took, at least the door's settling and then some
        wait = min(60.0, max(10.0, 3 * lender.arrival))
        await asyncio.sleep(wait)
        async with httpx2.AsyncClient(timeout=60) as http:
            after = len(await self.lines(http, lender))
        if after != before:
            raise Failed(f"the lending airlock's lines since {self.start} went from {before} to {after}")
        return (f"404, Content-Type application/problem+json, the body {NOT_FOUND}, the headers {names}: no challenge, "
                f"no x-aisolate-revision; the right secret right after, with no token: 401; the lines of "
                f"{lender.airlock} since the start, {before} before and still {after} {wait:.0f} s after{again}")

    async def outsider_refused(self, lender: Version) -> str:
        again = await self.still_lent(lender)
        async with httpx2.AsyncClient(timeout=60) as http:
            before = len(await self.lines(http, lender))
        listed = await self.client_in_pod(await self.job(lender, "list", "outsider"))
        if listed["tools"] != []:
            raise Failed(f"the entry lists {listed['tools']} to {self.outsider}, who must hold no role the lending "
                         "airlock or its space lists (E2E_OUTSIDER_*, see the header)")
        called = await self.client_in_pod(await self.job(lender, "call", "outsider", tool=self.args.tool,
                                                         arguments=self.arguments))
        texts = called["texts"]
        if called["is_error"] or len(texts) != 1 or not isinstance(texts[0], str):
            raise Failed(f"the call answered isError {called['is_error']} with {short(texts)}, not one text")
        try:
            parsed = json.loads(texts[0])
        except ValueError:
            raise Failed(f"the text is no JSON: {short(texts[0])}") from None
        revision = parsed.get("rule_version") if isinstance(parsed, dict) else None
        if not isinstance(revision, str) or texts[0] != SILENT.format(json.dumps(revision)):
            raise Failed(f"the text is {short(texts[0], 600)}, not the pod's own empty result")
        if called["structured"] != parsed:
            raise Failed("structuredContent is not the text's parse")
        async with httpx2.AsyncClient(timeout=60) as http:
            found, everything = await self.settled(
                http, lender, "refusal (role)",
                lambda line: (line.get("event"), line.get("reason")) == ("refusal", "role"))
            if len(found) != 1:
                raise Failed(f"one refused call, {len(found)} refusal lines, reason role, since {self.start}")
            if len(everything) != before + 1:
                raise Failed(f"the lending airlock's lines went from {before} to {len(everything)}: the outsider's "
                             "list leaves none, the call one")
            summary = found[0]
            self.same_person(summary, lender, "outsider")
            line = await self.line(http, summary)
        key = self.sealed_call(line, summary, self.args.tool)
        if revision != line.get("revision"):
            raise Failed(f"the empty result's rule_version is {revision!r}, the version's revision "
                         f"{line.get('revision')!r}")
        return (f"{self.outsider}: the list no tools, and no line; the call isError false, row_count 0, the pod's own "
                f"empty result byte for byte, its rule_version the version's revision {revision}; audit line "
                f"{summary['id']}: refusal, reason role, {summary['user']} through {summary['client']}, "
                f"{self.names_the_borrower(line)}, sealed with key {key}{again}")

    async def tool_refused(self, lender: Version) -> str:
        again = await self.still_lent(lender)
        async with httpx2.AsyncClient(timeout=60) as http:
            before = len(await self.lines(http, lender))
        outcome = await self.client_in_pod(await self.job(lender, "post", "person",
                                                          body=call_body(lender.unlent, self.arguments)))
        wanted = {"jsonrpc": "2.0", "id": 3, "error": {"code": -32602, "message": f"Unknown tool: {lender.unlent}"}}
        try:
            answered = json.loads(outcome["body"])
        except ValueError:
            answered = None
        if outcome["status"] != 200 or answered != wanted:
            raise Failed(f"HTTP {outcome['status']} {short(outcome['body'], 300)}, expected 200 {json.dumps(wanted)}")
        async with httpx2.AsyncClient(timeout=60) as http:
            found, everything = await self.settled(
                http, lender, "refusal (tool)",
                lambda line: (line.get("event"), line.get("reason")) == ("refusal", "tool"))
            if len(found) != 1:
                raise Failed(f"one refused call, {len(found)} refusal lines, reason tool, since {self.start}")
            if len(everything) != before + 1:
                raise Failed(f"the lending airlock's lines went from {before} to {len(everything)}, not by one")
            summary = found[0]
            self.same_person(summary, lender, "person")
            line = await self.line(http, summary)
        key = self.sealed_call(line, summary, lender.unlent)
        return (f"-32602 Unknown tool: {lender.unlent}; audit line {summary['id']}: refusal, reason tool, "
                f"{summary['user']} through {summary['client']}, {self.names_the_borrower(line)}, sealed with key "
                f"{key}{again}")

    async def helm_test(self) -> str:
        command = ["helm", "test", self.args.release, "-n", self.args.namespace, "--logs", "--timeout", "5m",
                   *self.kube("--kube-context")]
        log("$ " + " ".join(command))
        done = await asyncio.to_thread(subprocess.run, command, check=False, capture_output=True, text=True)
        output = done.stdout + done.stderr
        log(output)
        if done.returncode != 0:
            raise Failed(f"helm test exited {done.returncode}")
        for lender in self.lenders:
            if f"ok: {lender.mcp_server} unreachable" not in output:
                raise Failed(f"helm test did not find {lender.mcp_server} unreachable (skipped, or not probed)")
            if self.probes_lending and f"ok: lending port of {lender.airlock_pod} unreachable" not in output:
                raise Failed(f"helm test did not find the lending port of {lender.airlock_pod} unreachable (skipped, "
                             "or not probed)")
        if "reachability checks passed" not in output:
            raise Failed("helm test did not say its reachability checks passed")
        detail = (f"{self.args.release}: test.toolServers {', '.join(v.mcp_server for v in self.lenders)}, each "
                  "unreachable but from its own airlock pod")
        if not self.probes_lending:
            return (f"{detail}; the lending port's half was not checked: the chart on the install has no "
                    "test.lendingServices")
        return (f"{detail}; test.lendingServices {', '.join(v.airlock_pod for v in self.lenders)}, each lending port "
                f"unreachable from a pod that borrows nothing, and reached in step 1 from {self.pod}, a borrowing "
                "airlock's")

    # The entry's own reasons for a failure are in its pods' logs, not in what it answered: a FAIL shows them, with the
    # lending Airlock's block and problems, which say why a lending does not hold.
    def diagnose(self, lender: Version | None) -> None:
        def kubectl(*words: str) -> tuple[str, str]:
            # What kubectl wrote and what it said of itself, apart: its complaint is no pod's name. The other calls'
            # 120 s, which diagnose lets end it
            done = subprocess.run(self.kubectl_command(*words), check=False, capture_output=True, text=True,
                                  timeout=120)
            return done.stdout, done.stderr

        def shown(*words: str) -> str:
            return scrub("".join(kubectl(*words)))

        print(f"--- the cluster at the failure (namespace {self.args.namespace}; the client ran in {self.pod})")
        try:
            for each in [lender] if lender else self.lenders:
                selector = f"aisolate.dev/space={each.space},aisolate.dev/airlock={each.airlock}"
                print(shown("get", "pods", "-l", selector, "-o", "wide"), end="")
                pods, complaint = kubectl("get", "pods", "-l", selector, "-o", "name")
                print(scrub(complaint), end="")
                for pod in pods.split():
                    print(f"--- logs {pod}")
                    print(shown("logs", pod, "--all-containers", "--prefix", "--tail=60"), end="")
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


async def step(run: Run, title: str, work, version: Version | None = None) -> None:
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
        run.diagnose(version)
        raise Stop from failure
    print(scrub(f"PASS {title}: {detail} ({time.monotonic() - started:.0f}s)"), flush=True)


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
    for tool in ("helm", "kubectl"):
        if not shutil.which(tool):
            raise Precondition(f"needs {tool} on the PATH")
    try:
        arguments = json.loads(args.arguments)
    except ValueError:
        arguments = None
    if not isinstance(arguments, dict):
        raise Precondition(f"--arguments {args.arguments}: expected a JSON object")
    borrower = version_of("borrower", args.borrower)
    lenders = [version_of("java", args.java), version_of("python", args.python)]
    if len({borrower.airlock, *(v.airlock for v in lenders)}) != 3:
        raise Precondition("--borrower, --java and --python must name three airlocks: one lending version an airlock, "
                           "and none lends to itself")
    # The passwords leave the environment, so that no kubectl or helm this run starts inherits them.
    run = Run(args, os.environ["E2E_PERSON_USER"], os.environ.pop("E2E_PERSON_PASSWORD"),
              os.environ["E2E_OUTSIDER_USER"], os.environ.pop("E2E_OUTSIDER_PASSWORD"),
              os.environ.get("E2E_CLIENT_ID") or "aisolate-chat", os.environ["E2E_AUDITOR_USER"],
              os.environ.pop("E2E_AUDITOR_PASSWORD"), os.environ.get("E2E_OPERATORS_CLIENT_ID") or "aisolate-ui",
              arguments, borrower, lenders)
    # Each signs in once here, so that a wrong password or client stops the run before its first step.
    async with httpx2.AsyncClient(timeout=60) as http:
        for who in ("person", "outsider", "auditor"):
            try:
                claims = claims_of(await run.token(http, who))
            except (Failed, httpx2.HTTPError) as refused:
                raise Precondition(str(refused)) from None
            except (IndexError, ValueError):
                raise Precondition(f"the {who}'s token is no JWT: the run reads the line's user and client from "
                                   "it") from None
            run.users[who] = (claims.get("email") or claims.get("sub") or "", claims.get("azp") or "")
    if run.users["person"][0].lower() == run.users["outsider"][0].lower():
        raise Precondition(f"the person and the outsider are one user, {run.users['person'][0]}: name another")
    try:
        await cluster(run)
    except Failed as failed:
        raise Precondition(str(failed)) from None
    return run


async def cluster(run: Run) -> None:
    """What the run reads of the cluster before its first step: the Airlock resource definition, the three versions,
    the lendings, the pods, the release's test values, and the client run once in the borrowing pod."""
    args, borrower, lenders = run.args, run.borrower, run.lenders
    # A definition without spec.lending drops the field from every write, so no lending is written or held: said here,
    # before a patch kubectl would take and an API server would empty. A user who may not read it gets the read-back.
    try:
        run.crd_lends = crd_lends(await run.kube_json("get", "customresourcedefinitions", CRD, "-o", "json"))
    except Failed as unread:
        # A run without --lend or --withdraw patches nothing, so it has no patch to read back
        patches = args.lend or args.withdraw
        run.notes.append(f"the Airlock resource definition ({CRD}) could not be read, {unread}"
                         + ("; each patch is read back instead" if patches else ""))
    if run.crd_lends is False:
        raise Precondition(run.crd_advice())
    versions = (await run.resource("airlockversions")).get("items") or []
    documents = {v.runtime: the_version(versions, v) for v in (borrower, *lenders)}
    for v in (borrower, *lenders):
        airlock = await run.resource("airlocks", v.airlock)
        if (airlock.get("spec") or {}).get("space") != v.space:
            raise Precondition(f"Airlock {v.airlock} is in space {(airlock.get('spec') or {}).get('space')!r}, "
                               f"not {v.space}")
        spec = documents[v.runtime].get("spec") or {}
        language = (spec.get("jar") or {}).get("language")
        python = v.runtime != "java"
        if spec.get("gateway") is not None or not spec.get("jar") or python != (language == "python"):
            why = ("the client runs on the Python airlock's image, which a version with Python code alone runs on"
                   if v is borrower else "a lending version lends the tools of its own code")
            raise Precondition(f"--{v.runtime} {v.path} is no chat version with {'Python' if python else 'Java'} code "
                               f"(its spec.jar.language is {language!r}): {why}")
        if v is borrower:
            continue
        if spec.get("draft") is not None:
            raise Precondition(f"{v.path} is a draft, which lends nothing")
        v.tools = own_tools(documents[v.runtime])
        if args.tool not in v.tools:
            raise Precondition(f"{v.path} lists the tools {v.tools}, without {args.tool}")
        # A lending to the borrowing airlock that the run will change or remove: said before the first step and in
        # the last line, what it lent and from which version, so that it can be put back
        changed = args.lend and not lends_exactly(airlock, v, borrower, args.tool)
        if entry_for(airlock, borrower) is not None and (changed or args.withdraw):
            run.replaced[v.airlock] = (described_lending(airlock, borrower), changed)
        if args.lend:
            lending_patch(airlock, v, borrower, args.tool)  # refuses what --lend must not overwrite
            lent = [args.tool]
        elif lends(airlock, v, borrower, args.tool):
            lent = list(entry_for(airlock, borrower).get("tools") or [])
        else:
            unread = (f"; or {run.crd_advice('could not be read and may have no spec.lending')}"
                      if run.crd_lends is None else "")
            raise Precondition(f"Airlock {v.airlock} does not lend {args.tool} to {borrower.space}/{borrower.airlock} "
                               f"from {v.name} (its spec.lending: {lending_of(airlock) or None}): pass --lend{unread}")
        # What the entry lists: the tools lent that the version lists, in the lending's order
        v.lent = [t for t in lent if t in v.tools]
        v.unlent = next((t for t in v.tools if t not in lent), "")
        if not v.unlent:
            raise Precondition(f"{v.path} lends {borrower.airlock} every tool it lists, {v.tools}: step 6 needs one it "
                               "lists and does not lend")

    # The pods: one of the borrowing version to run the client in, one of each lending version to answer it
    for v in (borrower, *lenders):
        pods = (await run.kube_json("get", "pods", "-l", v.selector, "-o", "json")).get("items") or []
        ready = [p["metadata"]["name"] for p in pods
                 if (p.get("status") or {}).get("phase") == "Running" and not p["metadata"].get("deletionTimestamp")
                 and all(c.get("ready") for c in (p.get("status") or {}).get("containerStatuses") or [{}])]
        if not ready:
            raise Precondition(f"no Running airlock pod of {v.path} (kubectl get pods -l {v.selector})")
        if v is borrower:
            run.pod = ready[0]

    # helm test probes the Services the release's values name: without them, it would report them skipped and pass.
    try:
        done = await asyncio.to_thread(subprocess.run, ["helm", "get", "values", args.release, "-n", args.namespace,
                                                        "-a", "-o", "json", *run.kube("--kube-context")],
                                       check=False, capture_output=True, text=True, timeout=120)
    except subprocess.TimeoutExpired:
        raise Precondition(f"helm get values {args.release} -n {args.namespace} gave no answer in 120 s") from None
    if done.returncode != 0:
        raise Precondition(f"helm get values {args.release} -n {args.namespace}: {short(done.stderr.strip(), 600)}")
    try:
        values = json.loads(done.stdout)
    except ValueError:
        # Its length alone: a release's computed values can hold credentials
        raise Precondition(f"helm get values {args.release} -n {args.namespace} answered no JSON "
                           f"({len(done.stdout)} characters, not shown)") from None
    run.probes_lending = helm_values(values if isinstance(values, dict) else {}, lenders, args.release)

    # The client, once, with no token: the pod runs it and reads borrowed.json
    try:
        probe = await run.probe(lenders)
    except Failed as failed:
        raise Precondition(f"{failed} (the client runs in an airlock pod of --borrower, with the Python airlock's "
                           f"image's {POD_PYTHON}, mcp and httpx2, and reads its borrowed.json)") from None
    run.packages = probe["packages"]
    if not args.lend:
        named = {(e.get("space"), e.get("airlock")): e for e in probe["entries"]}
        for v in lenders:
            if (named.get((v.space, v.airlock)) or {}).get("version") != v.name:
                raise Precondition(f"borrowed.json in {run.pod} names no lending of {v.path} (it names "
                                   f"{sorted(named)}): wait a minute for the kubelet, or pass --lend")
            status = probe["statuses"].get(f"{v.space}/{v.airlock}")
            if status != 401:
                raise Precondition(f"the entry of {v.path} answers the secret borrowed.json holds, sent with no token, "
                                   f"with {status}, not 401: its pod's lent.json may not hold the hash yet (wait a "
                                   "minute for the kubelet)")


async def main() -> None:
    parser = argparse.ArgumentParser(description="The lending entry end to end, from inside a cluster (see the "
                                                 "header for the people, the lendings and what a run leaves behind).")
    parser.add_argument("--api", required=True, help="the backend's URL: the audit endpoint")
    parser.add_argument("--operators-token-url", required=True, help="where the auditor signs in")
    parser.add_argument("--users-token-url", required=True, help="where the person and the outsider sign in")
    parser.add_argument("--borrower", required=True, metavar="SPACE/AIRLOCK/VERSION",
                        help="the borrowing version, with Python code: its airlock pod runs the client")
    parser.add_argument("--java", required=True, metavar="SPACE/AIRLOCK/VERSION",
                        help="the lending version with Java code")
    parser.add_argument("--python", required=True, metavar="SPACE/AIRLOCK/VERSION",
                        help="the lending version with Python code")
    parser.add_argument("--tool", default="fetch_salary", help="the tool lent and called (default: fetch_salary)")
    parser.add_argument("--arguments", default="{}", help="its arguments, a JSON object (default: {})")
    parser.add_argument("--lend", action="store_true", help="write the two lendings before the first step")
    parser.add_argument("--withdraw", action="store_true", help="remove the two lendings after the last step")
    parser.add_argument("--namespace", required=True, help="the install's namespace")
    parser.add_argument("--release", default="aisolate", help="the install's Helm release (default: aisolate)")
    parser.add_argument("--kube-context", default="", help="the kube context of helm and kubectl (default: current)")
    args = parser.parse_args()
    args.api = args.api.rstrip("/")
    try:
        run = await prepare(args)
    except Precondition as unmet:
        print(f"{sys.argv[0]}: {scrub(str(unmet))}", file=sys.stderr)
        sys.exit(2)
    # The lines' ts are in milliseconds; a whole second, taken down, holds every line of this run and of no other.
    run.start = datetime.now(UTC).replace(microsecond=0).strftime("%Y-%m-%dT%H:%M:%SZ")
    began = time.monotonic()
    b = run.borrower
    print(f"the lending entry end to end from {run.pod}, an airlock pod of {b.path} (mcp {run.packages.get('mcp')}, "
          f"httpx2 {run.packages.get('httpx2')}): {run.person} with a role at both lending airlocks and {run.outsider} "
          f"with none, through {run.client}; the audit as {run.auditor} since {run.start}")
    for note in run.notes:
        print(scrub(f"note: {note}"))
    for lent, changed in run.replaced.values():
        print(f"note: before the run, {lent}; {run.fate(changed, done=False)}")
    try:
        if args.lend:
            await step(run, f"lend: {' and '.join(v.path for v in run.lenders)} lend {args.tool} to {b.space}/"
                            f"{b.airlock}; borrowed.json names both, each entry knows its secret", run.lend)
        for v in run.lenders:
            at = f"{v.runtime} {v.path}"
            await step(run, f"{at} 1. the client reads the lending's url and secret from borrowed.json and lists "
                            "exactly the tools lent", lambda v=v: run.lists(v), v)
            await step(run, f"{at} 2. it calls {args.tool}: rows, structuredContent equal to the text",
                       lambda v=v: run.calls(v), v)
            await step(run, f"{at} 3. one tool_call line for the call, sealed, naming the borrower, no args",
                       lambda v=v: run.tool_call_line(v), v)
            await step(run, f"{at} 4. the secret's last character changed: 404, no header of the pod's, no line",
                       lambda v=v: run.wrong_secret(v), v)
            await step(run, f"{at} 5. the outsider: no tools, a call answered with row_count 0, one refusal line, "
                            "reason role", lambda v=v: run.outsider_refused(v), v)
            await step(run, f"{at} 6. {v.unlent}, listed and not lent: -32602, one refusal line, reason tool",
                       lambda v=v: run.tool_refused(v), v)
        ports = ("both lending ports but from a borrowing airlock's" if run.probes_lending
                 else "the lending ports not probed, the chart having no test.lendingServices")
        await step(run, f"7. helm test: both MCP servers unreachable but from their own airlock pods, {ports}",
                   run.helm_test)
        if args.withdraw:
            await step(run, f"withdraw: neither lends to {b.space}/{b.airlock}; borrowed.json names neither",
                       run.withdraw)
    except Stop:
        # A failed run leaves its lendings as it says: withdrawn when asked, else where --lend wrote them
        if args.withdraw:
            try:
                removed = await run.remove_lendings()
                print(f"--withdraw after the FAIL: the entry for {b.airlock} removed from "
                      f"{removed or 'neither Airlock (none held one)'}, not waited for")
            except (Failed, ValueError, OSError, subprocess.SubprocessError) as failure:
                print(scrub(f"--withdraw after the FAIL could not remove the lendings: {failure}"))
        elif args.lend:
            print(f"left behind: the lendings to {b.airlock} --lend wrote on the Airlocks of "
                  f"{' and '.join(v.airlock for v in run.lenders)}, until a run with --withdraw or the backend's next "
                  "resync")
        for lent, _ in run.replaced.values():
            print(f"before the run, {lent}: the run may have changed or removed it, to be put back by hand")
        sys.exit(1)
    lendings = {(True, True): "the two lendings written for the run and withdrawn",
                (True, False): "the two lendings still on the Airlocks, until a run with --withdraw or the backend's "
                               "next resync",
                (False, True): "the two lendings withdrawn",
                (False, False): "the lendings as they were"}[(args.lend, args.withdraw)]
    before = "".join(f"; before the run, {lent}, and {run.fate(changed, done=True)}, to be put back by hand"
                     for lent, changed in run.replaced.values())
    print(f"PASS the lending entry end to end ({time.monotonic() - began:.0f}s); left behind: per lending version one "
          "tool_call line and two refusal lines (reasons role and tool), and one call against the person's limit at "
          f"that version's door for a minute; the person's and the outsider's audit keys when they had none; "
          f"{lendings}{before}")


if __name__ == "__main__":
    # A line at a time into a pipe too, so that a run watched through tee shows its steps as they end
    sys.stdout.reconfigure(line_buffering=True)
    asyncio.run(main())
