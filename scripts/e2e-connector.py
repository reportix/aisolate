#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.13"
# dependencies = []
# ///
# A connector on a cluster, as the controller renders it (docs/configuration.md, A connector pod) and holds it back
# (docs/release.md, What the controller checks), on an install without a backend: the one the chart's tests/e2e/run.sh
# leaves with --keep. In a Space of its own (--space), the run writes an Airlock archive-e2e with one tool server,
# archive, at --tool-server-url, lending version v1's search_minutes to the airlock of --borrower, and the connector
# version archive-e2e-v1 (connector: {toolServer: archive}, tools: [search_minutes]). One PASS or FAIL line a step:
#
#    1. The resource definitions hold spec.toolServers (airlocks.aisolate.dev) and spec.connector
#       (airlockversions.aisolate.dev): an older one makes the API server drop the field from every write, so the run
#       stops and names the command, kubectl apply --server-side --force-conflicts -f crds/.
#    2. The Space, the Airlock and the version written, and not the Secret the tool server names.
#    3. Without it the version is Invalid with "AirlockVersion archive-e2e-v1: toolServers[archive].secretRef: no Secret
#       <name> with a clientSecret in the namespace", and nothing of it runs.
#    4. The Secret written, its clientSecret 32 random bytes in base64url: the controller looks again every 30 seconds,
#       so the version leaves Invalid within 90 seconds, and is Ready, its pod ready, within five minutes.
#    5. Its objects: its Service names the port lending, 8082, alone; no Ingress routes to it and it has no MCP server;
#       its one container's env holds AISOLATE_CONNECTOR_TOOL_SERVER, _URL, _AUDIENCE, _MAX_ANSWER_BYTES and
#       _CLIENT_SECRET by secretKeyRef to the Secret's clientSecret, no _CLIENT_ID (the tool server writes none), the
#       lending directory and the call limit, and no AISOLATE_LLM*, AISOLATE_DATASOURCE_*, AISOLATE_TOOL_SERVER_URL or
#       AISOLATE_CONVERSATIONS_URL; no other pod or Deployment names the Secret; its NetworkPolicy admits the borrowing
#       airlock's pods on 8082 and the scrapers on 9464, nothing else, and none of its egress rules names port 8082 or
#       8081. Nothing is lent to the connector's airlock in this run, and an egress rule without ports is not looked at.
#    6. The borrower's borrowed.json, read from its lending Secret <space>-<airlock>-<version>-lending, names
#       archive-e2e with kind connector, version v1 and the connector's address.
#    7. From a probe pod that carries the borrower's airlock-pod labels, POST /lending/mcp to that address is 404, the
#       lending port's document and no header of the pod's, with the secret's last character changed, with no
#       AIsolate-Lending, and with the right secret too: in this release a connector's pod lends nothing yet.
#    8. The tool server's URL at --unmapped-url: Invalid with the host's sentence, its Deployment and Service gone
#       within a minute of the patch. 9. The URL restored: Ready again.
#   10. connector.toolServer at ledger: Invalid with "spec.connector.toolServer ledger is no tool server of this
#       airlock", its Deployment and Service gone within a minute. 11. Restored: Ready again.
#   12. Unless --keep, what the run wrote deleted, and the borrower's borrowed.json without the entry.
# The first FAIL prints what the step did and found, every secret replaced, then the version's and the Airlock's status,
# the connector's pods and the controller's lines about the run's space, and exits 1; unless --keep, the run's documents
# and Secret are then deleted, not waited for.
#
# The borrower. By default the airlock run.sh applies, hr-space/hr-contracts, with its chat version v1 without code (the
# AirlockVersion hr-contracts-v1, naming the stub model and a prompt): a Ready chat version of another airlock than the
# run's, which the connector lends to and whose lending Secret the controller writes (The cluster says how to apply
# it while run.sh writes no version). Requests to the lending port come from where a borrower's would: a short-lived
# probe pod (the chart's helm test image, curlimages/curl, pinned by digest; non-root, seccomp RuntimeDefault, no
# privilege escalation, every capability dropped, as the namespace's restricted Pod Security asks) that carries the
# borrower's labels aisolate.dev/role: airlock, aisolate.dev/space, aisolate.dev/airlock and aisolate.dev/version, so
# that the borrower's own NetworkPolicy governs its egress and the connector's ingress rule admits it. Its readiness
# probe never passes, so the borrower's Service never sends it a request meant for the borrower. It is deleted after
# the step, and dies by itself after ten minutes.
#
# The secrets. The tool server's clientSecret is made here and reaches the cluster on kubectl create's standard input,
# never on a command line or in an annotation; the lending's secret is read from the borrower's lending Secret through
# kubectl, kept in this process, and reaches the probe pod as curl's header file, on kubectl exec's standard input.
# Neither is printed: everything printed has them, and anything of a lending secret's form, replaced
# (scripts/lending_e2e.py, scrub), and borrowed.json is never printed.
#
# Before the first step, the run deletes what an earlier run of it left (--keep, or a run that stopped), the objects
# carrying its label e2e.aisolate.dev/run: connector, and says so; an object of its names without that label is not its
# own, and the run refuses to start.
#
# The cluster. As of this writing, tests/e2e/run.sh --keep fails in three places on a machine with Helm 4 and no pull
# credentials for the internal registry; the recorded run got past each so:
#  - Helm 4 installs the chart's crds/ by server-side apply, which conflicts with run.sh's own kubectl apply of them
#    (prepare_namespace): run a copy of run.sh whose helm upgrade --install also has --skip-crds.
#  - The kind node cannot pull the chart's Keycloak image, pinned in the internal registry, without credentials: build
#    docker/keycloak from this checkout (docker build -t aisolate/keycloak:e2e docker/keycloak), load it into the kind
#    node as run.sh loads the controller's and the airlock's images (docker save, kind load image-archive), and give
#    the copy's helm upgrade --install --set platform.keycloak.image.registry= --set
#    platform.keycloak.image.repository=aisolate/keycloak --set platform.keycloak.image.tag=e2e --set
#    platform.keycloak.image.digest=.
#  - run.sh's deploy_airlock writes the Airlock hr-contracts with an llm and a prompt, which these resource definitions
#    refuse, and writes no AirlockVersion: apply that Airlock by hand without them, and beside it the AirlockVersion
#    hr-contracts-v1 (airlock: hr-contracts, version: v1, llm: stub, run.sh's prompt), then wait, as deploy_airlock
#    does, for the discovery Deployment, the version Ready and its pod ready.
#
#   (in the chart's repository) tests/e2e/run.sh --keep, or its copy, with the three above
#   kind get kubeconfig --name aisolate-e2e > /tmp/aisolate-e2e.kubeconfig
#   KUBECONFIG=/tmp/aisolate-e2e.kubeconfig kubectl apply --server-side --force-conflicts -f crds/
#   KUBECONFIG=/tmp/aisolate-e2e.kubeconfig uv run scripts/e2e-connector.py
#
#   --namespace <ns>             the install's namespace; default aisolate-e2e, run.sh's
#   --borrower <space>/<airlock>/<version>
#                                the borrowing version: a Ready chat version of another airlock; default
#                                hr-space/hr-contracts/v1, run.sh's airlock (see The borrower)
#   --space <name>               the run's own Space; default connector-e2e
#   --tool-server-url <url>      the tool server's address, whose host the install maps (platform.egress.hosts) or
#                                proxies; nothing calls it yet. Default http://llm-stub.<namespace>.svc:8080/mcp, the
#                                stub model's host, which run.sh maps
#   --unmapped-url <url>         an address whose host the install neither maps nor proxies; default
#                                https://unmapped.connector-e2e.invalid/mcp
#   --max-answer-bytes <n>       the install's platform.connectors.maxAnswerBytes; default 262144, the chart's
#   --release <name>             the install's Helm release, whose controller's lines a FAIL prints; default aisolate
#   --kube-context <ctx>         kubectl's context; default the current one (KUBECONFIG)
#   --keep                       leave what the run wrote, to look around
#
# Preconditions: uv, kubectl with the rights to write Spaces, Airlocks, AirlockVersions, Secrets and Pods in the
# namespace, to exec into its pods and to read its Deployments, Services, Ingresses, NetworkPolicies and the two
# resource definitions; an install without a backend (one with a backend does not check the Secret, and step 3 fails);
# a node that can pull the probe's image.
# Exit status: 0 when every step passes, 1 at the first FAIL, 2 for a usage or precondition error.
# Checked with uvx ruff@0.17.6 check scripts/e2e-connector.py.
import argparse
import asyncio
import base64
import json
import re
import secrets
import shutil
import subprocess
import sys
import time
import traceback
from dataclasses import dataclass, field
from datetime import UTC, datetime
from urllib.parse import urlsplit

from lending_e2e import (
    HIDDEN,
    LOG,
    Failed,
    Kube,
    Precondition,
    Version,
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
TOOL = "search_minutes"
AUDIENCE = "archive-api"
# What marks the run's objects, so that a later run deletes them and nothing else
RUN_LABEL = "e2e.aisolate.dev/run"
RUN = "connector"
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
ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
LENDING_SECRET = re.compile(r"^[A-Za-z0-9_-]{43}$")
# How long the controller may take: to see a version again after an Invalid pass (it looks again every 30 s), to tear
# down a version it holds back, to start a Java airlock pod, and the kubelet to pull the probe's image
SEEN_AGAIN = 90
GONE = 60
READY = 300
PULLED = 180


class Stop(Exception):
    """A step failed, and its FAIL line and output are printed."""


@dataclass
class Run:
    args: argparse.Namespace
    kube: Kube
    borrower: Version
    connector: Version
    secret_name: str
    # Made or read by a step for the steps after it
    client_secret: str = ""
    lending_secret: str = ""
    probe: str = ""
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
                                  "to": [{"space": b.space, "airlock": b.airlock, "tools": [TOOL]}]}}},
            {"apiVersion": "aisolate.dev/v1", "kind": "AirlockVersion",
             "metadata": {"name": self.version_name, "labels": labels},
             "spec": {"airlock": AIRLOCK, "version": VERSION, "connector": {"toolServer": TOOL_SERVER},
                      "tools": [TOOL]}},
        ]

    async def remove(self, wait: bool) -> list[str]:
        """Deletes what the run writes, its label checked; the kinds deleted."""
        removed = []
        for kind, name in (("airlockversions.aisolate.dev", self.version_name), ("airlocks.aisolate.dev", AIRLOCK),
                           ("spaces.aisolate.dev", self.connector.space), ("secret", self.secret_name)):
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
        self.client_secret = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode("ascii")
        HIDDEN.add(self.client_secret)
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
                 "AISOLATE_CONNECTOR_MAX_ANSWER_BYTES": str(self.args.max_answer_bytes)}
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
        return (f"Service {name} lending:8082 alone, no Ingress, no {c.mcp_server}; env: the connector's five, the "
                "secret by secretKeyRef, no client id, no model, data source, MCP server or conversations; no other "
                f"workload names {self.secret_name}; policy ingress {b.airlock} on 8082 and scrapers on 9464 alone, "
                f"no egress rule naming port 8082 or 8081 ({len(spec.get('egress') or [])} egress rules)")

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

    async def probe_pod(self) -> str:
        b = self.borrower
        self.probe = f"{self.connector.space}-probe-{secrets.token_hex(3)}"
        labels = {ROLE: "airlock", SPACE: b.space, AIRLOCK_LABEL: b.airlock, VERSION_LABEL: b.name, RUN_LABEL: RUN}
        await self.feed(json.dumps({
            "apiVersion": "v1", "kind": "Pod", "metadata": {"name": self.probe, "labels": labels},
            "spec": {
                "restartPolicy": "Never", "automountServiceAccountToken": False, "enableServiceLinks": False,
                "terminationGracePeriodSeconds": 1, "activeDeadlineSeconds": 600,
                "securityContext": {"runAsNonRoot": True, "runAsUser": 65532, "runAsGroup": 65532,
                                    "seccompProfile": {"type": "RuntimeDefault"}},
                "containers": [{
                    "name": "probe", "image": PROBE_IMAGE, "imagePullPolicy": "IfNotPresent",
                    "command": ["sleep", "600"],
                    # Never ready: with the borrower's labels, a ready pod would be one of the borrower's endpoints
                    "readinessProbe": {"exec": {"command": ["false"]}, "periodSeconds": 600},
                    "resources": {"requests": {"cpu": "10m", "memory": "16Mi"}, "limits": {"memory": "64Mi"}},
                    "securityContext": {"allowPrivilegeEscalation": False, "readOnlyRootFilesystem": True,
                                        "capabilities": {"drop": ["ALL"]}}}]}}), "create", "-f", "-")

        async def running():
            pod = await self.kube.json("get", "pod", self.probe, "-o", "json", quiet=True)
            states = [s.get("state") or {} for s in (pod.get("status") or {}).get("containerStatuses") or []]
            running.seen = {"phase": (pod.get("status") or {}).get("phase"), "states": states}
            waiting = [s["waiting"].get("reason") for s in states if s.get("waiting")]
            if any(r in ("ErrImagePull", "ImagePullBackOff", "CreateContainerConfigError") for r in waiting):
                raise Failed(f"the probe pod {self.probe} cannot start: {waiting}")
            return True if states and all(s.get("running") for s in states) else None
        await self.until(f"the probe pod {self.probe} running", running, PULLED)
        try:
            answers = {}
            last = self.lending_secret[-1]
            changed = self.lending_secret[:-1] + ALPHABET[(ALPHABET.find(last) + 1) % len(ALPHABET)]
            HIDDEN.add(changed)
            for case, secret in (("the secret's last character changed", changed), ("no AIsolate-Lending", None),
                                 ("the right secret", self.lending_secret)):
                answers[case] = await self.post(secret)
            wrong = {case: answer for case, answer in answers.items()
                     if (answer["status"], answer["body"]) != (404, NOT_FOUND) or answer["extra"]}
            if wrong:
                raise Failed(f"not the lending port's 404 ({NOT_FOUND}, its framing alone): {short(wrong, 1500)}")
        finally:
            await self.kube.run("delete", "pod", self.probe, "--ignore-not-found", "--wait=false")
        return (f"from {self.probe} ({b.path}'s labels): the changed secret 404, no AIsolate-Lending 404, the right "
                f"secret 404, this release's: a connector's pod lends nothing yet; each {NOT_FOUND}, its framing "
                "alone; the probe pod deleted")

    async def post(self, secret: str | None) -> dict:
        """POST /lending/mcp from the probe pod: curl reads its headers, the secret among them, from its standard
        input (-H @-), so no command line holds it."""
        headers = ((f"AIsolate-Lending: {secret}\n" if secret else "")
                   + f"AIsolate-Borrowing-Version: {self.borrower.name}\n")
        out = await self.feed(headers, "exec", "-i", self.probe, "-c", "probe", "--", "curl", "-sS", "--max-time", "15",
                              "-D", "-", "-X", "POST", "-H", "@-", "-H", "Content-Type: application/json", "-H",
                              "Accept: application/json, text/event-stream", "--data-binary", LIST, self.connector.url)
        head, _, body = out.replace("\r\n", "\n").partition("\n\n")
        lines = head.split("\n")
        match = re.match(r"^HTTP/[0-9.]+ (\d{3})", lines[0])
        if not match:
            raise Failed(f"curl answered no HTTP response: {short(out)}")
        names = sorted({line.split(":", 1)[0].strip().lower() for line in lines[1:] if ":" in line})
        return {"status": int(match.group(1)), "body": body, "extra": [n for n in names if n not in FRAMING]}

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

        async def check():
            check.seen = {"entry": bool(self.entry(await self.borrowed())), "still": await self.still_present()}
            return True if check.seen == {"entry": False, "still": []} else None
        _, took = await self.until(f"borrowed.json of {self.borrower.path} without {AIRLOCK}, the connector's "
                                   "objects gone", check, 120)
        return f"deleted {', '.join(removed)}; after {took:.0f}s borrowed.json names no {AIRLOCK}, no Deployment left"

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


async def prepare(args: argparse.Namespace) -> Run:
    if not shutil.which("kubectl"):
        raise Precondition("needs kubectl on the PATH")
    if not SLUG.match(args.space):
        raise Precondition(f"--space {args.space}: a space's id is 2 to 41 lowercase letters, digits or -")
    kube = Kube(args.namespace, args.kube_context)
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
        for url, option in ((args.tool_server_url, "--tool-server-url"), (args.unmapped_url, "--unmapped-url")):
            if not urlsplit(url).hostname:
                raise Precondition(f"{option} {url}: no host")
        removed = await run.remove(wait=True)
        if removed:
            run.notes.append(f"removed what an earlier run left: {', '.join(removed)}")
        probes = await kube.run("get", "pods", "-l", f"{RUN_LABEL}={RUN}", "-o", "name", quiet=True)
        for pod in probes.split():
            await kube.run("delete", pod, "--ignore-not-found", "--wait=false")
            run.notes.append(f"removed an earlier run's probe {pod}")
        return run
    except Failed as failed:
        raise Precondition(str(failed)) from None


async def main() -> None:
    parser = argparse.ArgumentParser(description="A connector on a cluster: its pod, its Service, its policy and its "
                                                 "Invalid states (see the header).")
    parser.add_argument("--namespace", default="aisolate-e2e", help="the install's namespace (default: aisolate-e2e)")
    parser.add_argument("--borrower", default="hr-space/hr-contracts/v1", metavar="SPACE/AIRLOCK/VERSION",
                        help="the borrowing version (default: hr-space/hr-contracts/v1, run.sh's airlock)")
    parser.add_argument("--space", default="connector-e2e", help="the run's own Space (default: connector-e2e)")
    parser.add_argument("--tool-server-url", default="",
                        help="the tool server's address, a mapped host (default: the stub model's, run.sh's)")
    parser.add_argument("--unmapped-url", default="https://unmapped.connector-e2e.invalid/mcp",
                        help="an address whose host the install does not map")
    parser.add_argument("--max-answer-bytes", type=int, default=262144,
                        help="the install's platform.connectors.maxAnswerBytes (default: 262144)")
    parser.add_argument("--release", default="aisolate", help="the install's Helm release (default: aisolate)")
    parser.add_argument("--kube-context", default="", help="kubectl's context (default: the current one)")
    parser.add_argument("--keep", action="store_true", help="leave what the run wrote")
    args = parser.parse_args()
    args.tool_server_url = args.tool_server_url or f"http://llm-stub.{args.namespace}.svc:8080/mcp"
    try:
        run = await prepare(args)
    except Precondition as unmet:
        print(f"{sys.argv[0]}: {scrub(str(unmet))}", file=sys.stderr)
        sys.exit(2)
    began = time.monotonic()
    c, b = run.connector, run.borrower
    print(f"a connector on namespace {args.namespace}: {c.space}/{AIRLOCK}/{VERSION}, its tool server {TOOL_SERVER} at "
          f"{args.tool_server_url} with the Secret {run.secret_name}, lending {TOOL} to {b.space}/{b.airlock}; the "
          f"borrower {b.path}")
    for note in run.notes:
        print(scrub(f"note: {note}"))
    try:
        await step(run, "1. the resource definitions hold spec.toolServers and spec.connector", run.crds)
        await step(run, f"2. Space {c.space}, Airlock {AIRLOCK} (tool server {TOOL_SERVER}, lending {VERSION}'s {TOOL} "
                        f"to {b.space}/{b.airlock}) and AirlockVersion {run.version_name} written", run.write)
        await step(run, "3. without its Secret: Invalid, the Secret's sentence, nothing of it running",
                   run.invalid_without_secret)
        await step(run, f"4. the Secret {run.secret_name} written (clientSecret, 32 random bytes, not shown): seen "
                        f"within {SEEN_AGAIN}s, Ready and its pod ready", run.secret_written)
        await step(run, "5. its Service, Ingress, MCP server, env and NetworkPolicy", run.objects_rendered)
        await step(run, f"6. borrowed.json of {b.path} names {AIRLOCK}, kind connector, at {c.url}",
                   run.borrowed_entry)
        await step(run, "7. POST /lending/mcp from a pod with the borrower's labels: 404 with the secret changed, "
                        "without one, and with the right one", run.probe_pod)
        await step(run, f"8. the tool server at {args.unmapped_url}: Invalid with the host's sentence, its Deployment "
                        f"and Service gone within {GONE}s", run.unmapped)
        await step(run, "9. the tool server's URL restored: Ready again", run.url_restored)
        await step(run, f"10. connector.toolServer {OTHER_TOOL_SERVER}: Invalid, no tool server of this airlock, its "
                        f"Deployment and Service gone within {GONE}s", run.other_tool_server)
        await step(run, f"11. connector.toolServer {TOOL_SERVER} restored: Ready again", run.tool_server_restored)
        if not args.keep:
            await step(run, f"12. what the run wrote deleted; borrowed.json of {b.path} drops {AIRLOCK}", run.cleaned)
    except Stop:
        if args.keep:
            print(f"left behind (--keep): Space {c.space}, Airlock {AIRLOCK}, AirlockVersion {run.version_name}, the "
                  f"Secret {run.secret_name}, as the FAIL found them")
        else:
            try:
                removed = await run.remove(wait=False)
                print(f"after the FAIL: deleted {', '.join(removed) or 'nothing'}, not waited for")
            except (Failed, Precondition) as failure:
                print(scrub(f"after the FAIL, could not delete what the run wrote: {failure}"))
        sys.exit(1)
    left = (f"Space {c.space}, Airlock {AIRLOCK}, AirlockVersion {run.version_name} and the Secret {run.secret_name} "
            "(--keep)" if args.keep else "nothing")
    print(f"PASS a connector on a cluster ({time.monotonic() - began:.0f}s); left behind: {left}")


if __name__ == "__main__":
    # A line at a time into a pipe too, so that a run watched through tee shows its steps as they end
    sys.stdout.reconfigure(line_buffering=True)
    asyncio.run(main())
