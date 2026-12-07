# The lendings an end-to-end run writes on an install, reads back and waits for, shared by scripts/e2e-lending-entry.py,
# scripts/e2e-borrowing.py and scripts/e2e-lending.py, which import it from their own directory (Python puts a script's
# directory first on its path). Nothing here runs on its own.
#
# A lending lives in spec.lending of the lending Airlock: {version, to: [{space, airlock, tools}]}, one entry per
# borrowing airlock, by its space and id. A run writes it with kubectl patch --type merge over the resourceVersion it
# read (CONFLICTS tries when anything wrote the Airlock in between, the controller's status above all), reads every
# patch back, since the API server takes a write that holds a field its resource definition lacks, drops the field and
# says so on kubectl's standard error alone, and keeps the entries the Airlock holds for other airlocks. It waits by
# reading again what it waits for, every few seconds, up to REFRESH seconds: the kubelet refreshes a pod's Secret files
# in its own time. On an install with the backend, the backend writes each Airlock whole at each resync
# (AISOLATE_CLUSTER_RESYNC, five minutes by default), which drops a lending written by hand: a wait that needs the
# lending to stand says so with Dropped. A run that writes its lendings through the backend instead
# (scripts/e2e-lending.py) waits on what the controller made of them: each version's lending Secret, read through
# kubectl (Lendings.files, which keeps a secret's SHA-256 alone), until they agree (agree, parted), then the kubelet's
# time (Lendings.settle).
#
# Every token the run holds goes into HIDDEN, and whatever a run prints goes through scrub(), which also replaces
# anything of a lending secret's form: no token and no secret is printed. LOG holds what a step did, printed only when
# it fails, and step() prints a step's one PASS or FAIL line.
#
# The asks. scripts/e2e-borrowing.py and scripts/e2e-lending.py ask a borrowing version's chat, streamed (frames reads
# the stream, told sums it up for the log, cited names the evidence the done frame draws on), several times if the
# model's choices need it. lending_failures judges an ask before any of those choices: a lending failure is none of the
# model's, and no ask again mends it, so it ends the step at once, never asked again. A lending failed when the ask has
# a tool_error of a borrowed tool (of a call, or told before the model was asked), a call of one with neither an
# evidence nor a tool_error, an error frame, or, in its exchange line, an entry of a borrowed tool with an error or a
# borrowed tool among its unavailable. Only the model's own choices are asked again: a tool it did not call, a call of
# its own tool that failed on the arguments it chose, rows it did not cite.
#
# The standard library alone, so that scripts/test_lending_e2e.py runs under libs/sdk-python's environment (the
# pythonTest task): each script brings its own packages in its inline metadata.
# Checked with uvx ruff@0.17.6 check scripts/.
import asyncio
import base64
import hashlib
import json
import re
import subprocess
import time
import traceback
from dataclasses import dataclass, field
from datetime import UTC, datetime
from pathlib import Path

# How long the kubelet may take to refresh a pod's Secret files, and then some
REFRESH = 120
# The kubelet resyncs each pod every 60 to 90 seconds (its sync period, jittered by half) and refreshes its Secret files
# then: whatever a lending Secret held this long ago, every pod mounting it reads now, a lending version's MCP server
# (which reads lent.json from a mount of its own) as well as its airlock pod
KUBELET = 90
# How many times a patch of an Airlock is tried when something wrote the Airlock since it was read
CONFLICTS = 5
# How many times Lendings.settle waits again when the lending Secrets changed while the pods read them
SETTLES = 3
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


class Dropped(Failed):
    """A lending the run waited on was dropped from its Airlock meanwhile: the backend's resync."""


# Every token the run holds: whatever is printed has them replaced
HIDDEN: set[str] = set()


def scrub(text: str) -> str:
    for value in HIDDEN:
        text = text.replace(value, "<token>")
    return SECRET_FORM.sub("<secret>", JWT.sub("<token>", text))


# Printed only when its step fails: a PASS stays one line, a FAIL shows how it got there
LOG: list[str] = []


def log(message: str) -> None:
    LOG.append(f"{datetime.now(UTC):%H:%M:%S} {message}")


def short(value, limit: int = 400) -> str:
    """The value as text, cut to the limit once its tokens and secrets are replaced: cut first, a part of one would
    survive the cut and no longer be recognised."""
    text = scrub(value if isinstance(value, str) else json.dumps(value, separators=(",", ":"), ensure_ascii=False))
    return text if len(text) <= limit else text[:limit] + "…"


@dataclass
class Version:
    """A version by its space, airlock and name, and the runtime of its code, java or python."""
    runtime: str
    space: str
    airlock: str
    name: str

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
    def lending_secret(self) -> str:
        """The version's lending Secret (Renderer.lendingSecretName): borrowed.json and lent.json."""
        return f"{self.space}-{self.airlock}-{self.name}-lending"

    @property
    def selector(self) -> str:
        return (f"aisolate.dev/role=airlock,aisolate.dev/space={self.space},aisolate.dev/airlock={self.airlock},"
                f"aisolate.dev/version={self.name}")


def lending_of(airlock: dict) -> dict:
    lending = (airlock.get("spec") or {}).get("lending")
    return lending if isinstance(lending, dict) else {}


def is_borrower(entry, borrower: Version) -> bool:
    """An entry is the borrowing airlock's by its space and its id, as the controller reads it."""
    return isinstance(entry, dict) and (entry.get("space"), entry.get("airlock")) == (borrower.space, borrower.airlock)


def entry_for(airlock: dict, borrower: Version) -> dict | None:
    """The lending Airlock's entry for the borrowing airlock, in its space; None when it has none."""
    return next((entry for entry in lending_of(airlock).get("to") or [] if is_borrower(entry, borrower)), None)


def lends(airlock: dict, lender: Version, borrower: Version, tool: str) -> bool:
    entry = entry_for(airlock, borrower)
    return (lending_of(airlock).get("version") == lender.name and entry is not None
            and tool in (entry.get("tools") or []))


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


def lending_patch(airlock: dict, lender: Version, borrowers: list[Version], tool: str) -> dict:
    """The merge patch that lends the tool to each borrowing airlock from the lending version, the entries for other
    airlocks kept. Over the resourceVersion read: a change written since is a conflict, not lost."""
    lending = lending_of(airlock)
    others = [e for e in lending.get("to") or [] if not any(is_borrower(e, b) for b in borrowers)]
    for borrower in borrowers:
        namesake = [e.get("space") for e in others if isinstance(e, dict) and e.get("airlock") == borrower.airlock]
        if namesake:
            # One entry per airlock id, whatever its space: a second would make the loader refuse the whole block
            raise Precondition(f"Airlock {lender.airlock} lends to an airlock {borrower.airlock} of space "
                               f"{namesake[0]}, not {borrower.space}: --lend would write a second entry for that id, "
                               "which the loader refuses; remove that entry first")
    if others and lending.get("version") not in (None, lender.name):
        raise Precondition(f"Airlock {lender.airlock} lends from version {lending.get('version')} to "
                           f"{[e.get('airlock') for e in others if isinstance(e, dict)]}: --lend would lend those from "
                           f"{lender.name} instead; lend from {lender.name} yourself, or name its lending version")
    to = [*others, *({"space": b.space, "airlock": b.airlock, "tools": [tool]} for b in borrowers)]
    return {"metadata": {"resourceVersion": airlock["metadata"]["resourceVersion"]},
            "spec": {"lending": {"version": lender.name, "to": to}}}


def withdrawal_patch(airlock: dict, borrowers: list[Version]) -> dict | None:
    """The merge patch that removes the borrowing airlocks' entries, the whole block when no other remains; None when
    the Airlock has no such entry."""
    lending = lending_of(airlock)
    to = lending.get("to") or []
    rest = [e for e in to if not any(is_borrower(e, b) for b in borrowers)]
    if len(rest) == len(to):
        return None
    return {"metadata": {"resourceVersion": airlock["metadata"]["resourceVersion"]},
            "spec": {"lending": {"version": lending.get("version"), "to": rest} if rest else None}}


def lending_files(secret: dict) -> dict:
    """What a version's lending Secret says (its object as kubectl get secret -o json gives it; {} for none): by lending
    airlock, what borrowed.json names (space, version, url, tools and the SHA-256 of the secret, never the secret), and
    by borrowing airlock, what lent.json names (space, tools and the hash it holds). Raises Failed, naming the Secret
    and nothing of its content, when the two files cannot be read."""
    data = secret.get("data") or {}
    try:
        borrowed = json.loads(base64.b64decode(data.get("borrowed.json") or "e30="))
        lent = json.loads(base64.b64decode(data.get("lent.json") or "e30="))
    except (ValueError, TypeError):
        # Its content is never shown: it holds the secrets
        raise Failed(f"the lending Secret {(secret.get('metadata') or {}).get('name')} holds no readable borrowed.json "
                     "and lent.json") from None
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


def agree(view: dict, lender: Version, borrower: Version, tool: str) -> bool:
    """Whether the lending Secrets, as ``view`` holds them by version path (Lendings.files), agree on the lending of the
    tool by the lending version to the borrowing one: the borrowing version's borrowed.json names the lending version at
    its address with the tool, and the lending version's lent.json names the borrowing airlock with the tool and the
    hash of that same secret."""
    taken = ((view.get(borrower.path) or {}).get("borrowed") or {}).get(lender.airlock) or {}
    given = ((view.get(lender.path) or {}).get("lent") or {}).get(borrower.airlock) or {}
    return ((taken.get("space"), taken.get("version"), taken.get("url")) == (lender.space, lender.name, lender.url)
            and tool in (taken.get("tools") or []) and given.get("space") == borrower.space
            and tool in (given.get("tools") or []) and given.get("hash") == taken.get("hash"))


def parted(view: dict, lender: Version, borrower: Version) -> bool:
    """Whether neither lending Secret names the other side: the borrowing version's borrowed.json has no lending of
    that airlock, and the lending version's lent.json no entry for the borrowing airlock."""
    return (lender.airlock not in ((view.get(borrower.path) or {}).get("borrowed") or {})
            and borrower.airlock not in ((view.get(lender.path) or {}).get("lent") or {}))


class Kube:
    """kubectl in the install's namespace and kube context, each command logged; what it writes on standard output is
    the caller's to show or keep to itself."""

    def __init__(self, namespace: str, context: str):
        self.namespace = namespace
        self.context = context

    def kube(self, flag: str) -> list[str]:
        return [flag, self.context] if self.context else []

    def command(self, *words: str) -> list[str]:
        return ["kubectl", *self.kube("--context"), "-n", self.namespace, *words]

    async def run(self, *words: str, quiet: bool = False) -> str:
        """``quiet``: the command is not logged, for a read the caller sums up in a line of its own."""
        command = self.command(*words)
        if not quiet:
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

    async def json(self, *words: str, quiet: bool = False) -> dict:
        text = await self.run(*words, quiet=quiet)
        try:
            return json.loads(text)
        except ValueError:
            raise Failed(f"kubectl {' '.join(words[:3])}… answered no JSON: {short(text, 300)}") from None

    async def resource(self, kind: str, name: str = "", quiet: bool = False) -> dict:
        return await self.json("get", f"{kind}.aisolate.dev", *([name] if name else []), "-o", "json", quiet=quiet)


class Lendings:
    """The writing of lendings on lending Airlocks, each patch read back, and the waits that follow."""

    def __init__(self, kube: Kube):
        self.kube = kube
        # Whether the install's Airlock resource definition keeps spec.lending; None when this user cannot read it
        self.crd_lends: bool | None = None

    def crd_advice(self, lead: str = "has no spec.lending") -> str:
        """What to run when the install's Airlock resource definition has no spec.lending, and why; ``lead`` says how
        sure the run is that it has none."""
        context = f" --context {self.kube.context}" if self.kube.context else ""
        return (f"the install's Airlock resource definition ({CRD}) {lead}: a chart whose CRDs predate the field "
                "installs one without it, which helm upgrade never updates, and the API server then drops spec.lending "
                "from every write, so no lending can be written or held. Apply this repository's, as the chart's "
                f"README says CRDs are updated, then run again: kubectl{context} apply --server-side --force-conflicts "
                f"-f {CRD_FILE}")

    async def read_crd(self, patches: bool) -> str:
        """Reads the Airlock resource definition: a note when it could not be read (each patch is then read back, when
        the run makes any), "" otherwise; raises Precondition when it has no spec.lending, before a patch kubectl would
        take and an API server would empty."""
        try:
            self.crd_lends = crd_lends(await self.kube.json("get", "customresourcedefinitions", CRD, "-o", "json"))
        except Failed as unread:
            return (f"the Airlock resource definition ({CRD}) could not be read, {unread}"
                    + ("; each patch is read back instead" if patches else ""))
        if self.crd_lends is False:
            raise Precondition(self.crd_advice())
        return ""

    async def patch(self, lender: Version, build, holds, wanted: str) -> dict | None:
        """One merge patch of a lending Airlock, which ``build`` makes from the Airlock as just read (None: nothing to
        write, and None is the answer), then the Airlock read back: the API server takes a write that holds a field
        its resource definition lacks, drops the field and says so on kubectl's standard error alone. The patch is
        over the resourceVersion read, and the controller writes the status of every Airlock of a space when a
        lending in it changes: a write between the read and the patch is a conflict, after which both are made
        again, CONFLICTS tries in all."""
        for left in reversed(range(CONFLICTS)):
            patch = build(await self.kube.resource("airlocks", lender.airlock))
            if patch is None:
                return None
            try:
                await self.kube.run("patch", "airlocks.aisolate.dev", lender.airlock, "--type", "merge", "-p",
                                    json.dumps(patch))
                break
            except Failed as failure:
                if "Error from server (Conflict)" not in str(failure) or not left:
                    raise
                log(f"Airlock {lender.airlock} was written between the read and the patch: read and patched again")
                await asyncio.sleep(1)
        airlock = await self.kube.resource("airlocks", lender.airlock)
        if not holds(airlock):
            cause = (self.crd_advice("most likely has no spec.lending, as kubectl's warning above may say")
                     if self.crd_lends is not True else "something else wrote the Airlock meanwhile")
            raise Failed(f"kubectl took the patch of Airlock {lender.airlock}, but read back its spec.lending is "
                         f"{lending_of(airlock) or None}, not {wanted}: {cause}")
        return airlock

    async def withdraw(self, lender: Version, borrowers: list[Version]) -> dict | None:
        """The borrowing airlocks' entries removed from the lending Airlock, and read back; None when it held none."""
        names = " and ".join(b.airlock for b in borrowers)
        return await self.patch(lender, lambda a: withdrawal_patch(a, borrowers),
                                lambda a: all(entry_for(a, b) is None for b in borrowers),
                                f"without an entry for {names}")

    async def lend(self, lender: Version, borrowers: list[Version], tool: str) -> dict | None:
        """The tool lent to each borrowing airlock from the lending version, and read back. A refusal of the patch
        (Precondition) is the step's Failed: the Airlock changed since the run checked it."""
        names = " and ".join(f"{b.space}/{b.airlock}" for b in borrowers)
        try:
            return await self.patch(lender, lambda a: lending_patch(a, lender, borrowers, tool),
                                    lambda a: all(lends_exactly(a, lender, b, tool) for b in borrowers),
                                    f"lending {tool} to {names} from {lender.name}")
        except Precondition as refused:
            raise Failed(str(refused)) from None

    async def remove(self, lenders: list[Version], borrowers: list[Version]) -> list[str]:
        """The entries for the borrowing airlocks removed from each lending Airlock that holds one, and read back; the
        Airlocks they were removed from. Every lender is attempted whatever befell the one before, so a withdrawal
        after a FAIL leaves none untried; then what failed is raised, naming each."""
        removed, failed = [], []
        for lender in lenders:
            try:
                if await self.withdraw(lender, borrowers) is not None:
                    removed.append(lender.airlock)
            except (Failed, ValueError, OSError, subprocess.SubprocessError) as failure:
                # A Failed is its own sentence; anything else is named by its type too, as its trace would have
                said = str(failure) if isinstance(failure, Failed) else f"{type(failure).__name__}: {failure}"
                failed.append(f"Airlock {lender.airlock}: {said}")
        if failed:
            names = " and ".join(b.airlock for b in borrowers)
            raise Failed(f"the entry for {names} removed from {removed or 'no Airlock'}; not from "
                         + "; nor from ".join(failed))
        return removed

    async def wait_for(self, read, pending, failure, standing=(), every: float = 5) -> float:
        """Reads what the run waits on (``read``, awaited) every ``every`` seconds, up to REFRESH seconds, until
        ``pending`` finds nothing left in it; ``failure`` says what was left at the deadline. ``standing``: (lender,
        borrower, tool) lendings each lending Airlock must still hold meanwhile, which the backend's resync may drop
        again (Dropped). The seconds it took."""
        started = time.monotonic()
        while True:
            left = pending(await read())
            if not left:
                return time.monotonic() - started
            for lender, borrower, tool in standing:
                if not lends(await self.kube.resource("airlocks", lender.airlock), lender, borrower, tool):
                    raise Dropped(f"Airlock {lender.airlock} lost the lending while the run waited for the pods to "
                                  "read it: the backend's resync (AISOLATE_CLUSTER_RESYNC) wrote it whole again; run "
                                  "again")
            if time.monotonic() - started > REFRESH:
                raise Failed(failure(left))
            await asyncio.sleep(every)

    async def files(self, v: Version) -> dict:
        """What the version's lending Secret says (lending_files), read through kubectl and not logged: the secrets
        themselves never leave this method, only their hashes. A version without the Secret says nothing."""
        try:
            text = await self.kube.run("get", "secret", v.lending_secret, "-o", "json", "--ignore-not-found",
                                       quiet=True)
        except Failed as failure:
            raise Failed(f"the lending Secret {v.lending_secret} could not be read: {failure}") from None
        if not text.strip():
            return lending_files({})
        try:
            return lending_files(json.loads(text))
        except ValueError:
            raise Failed(f"kubectl answered no JSON for the lending Secret {v.lending_secret}") from None

    async def settle(self, read, pending, failure) -> float:
        """Waits until ``pending`` finds nothing left in what ``read`` gives (wait_for, read every 2 s), reads it again
        and, when that reading too leaves nothing pending, waits the kubelet's KUBELET seconds and reads once more:
        whatever the pods' files held KUBELET seconds ago they read now, so the wait is over when that reading, which
        agreed, has not changed meanwhile. It begins again when it did, or when the reading after wait_for no longer
        agreed, SETTLES times at most: it never settles on Secrets that disagree. The seconds it took."""
        started = time.monotonic()
        for _ in range(SETTLES):
            await self.wait_for(read, pending, failure, every=2)
            before = await read()
            if pending(before):
                log("the lending Secrets changed as soon as they agreed: waited for again")
                continue
            await asyncio.sleep(KUBELET)
            if await read() == before:
                return time.monotonic() - started
            log("the lending Secrets changed while the pods read them: waited for again")
        raise Failed(f"the lending Secrets did not hold still over {SETTLES} waits of {KUBELET} s")


# The asks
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
    """The evidence ids the answer's sourced or computed figures and tables are drawn from."""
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
    """An ask's stream in brief, for a log: each event's type and tool; an evidence frame holds no rows. A call and
    its evidence by their ids, so that the log pairs them, and the done frame's figures and tables as they are, either
    of which a step may find its rows cited in: a table's rows hold the answer's cells, each with its value."""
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
                        f"{json.dumps(event.get('figures'), ensure_ascii=False)}, tables "
                        f"{json.dumps(event.get('tables'), ensure_ascii=False)}")
        elif kind == "error":
            said.append(f"error: {event.get('message')}")
    return "; ".join(said)


@dataclass
class Asked:
    """One question asked: when, and the stream's events or the JSON answer."""
    began: datetime
    events: list = field(default_factory=list)
    answer: dict = field(default_factory=dict)


def lending_failures(events: list[dict], line: dict | None, borrowed: set[str]) -> list[str]:
    """Why the ask's lending failed, one sentence each; [] when nothing of a lending failed (Decision 14).
    Judged before any of the model's choices, whatever the order of the tools a step needs.

    ``events`` are the ask's stream, ``line`` its exchange line (None before it is read), ``borrowed`` the borrowed
    tools as the stream and the line name them, <lending airlock>/<tool>. A borrowed tool not offered to the model is
    told in the stream as a tool_error whose call_id is null, and on the line among its unavailable."""
    failures = []
    answered = {e.get("call_id") for e in events if e.get("type") in ("evidence", "tool_error")}
    lent_calls = []
    for event in events:
        kind, tool = event.get("type"), event.get("tool")
        if kind == "tool_error" and tool in borrowed:
            call_id = event.get("call_id")
            failures.append(f"the stream's tool_error {event.get('error')} of {tool} "
                            + (f"(call {call_id})" if call_id is not None else "(told before the model was asked)"))
        elif kind == "tool_call" and tool in borrowed:
            lent_calls.append(f"the call {event.get('id')} of {tool}")
            # Neither answered nor refused in words: it crashed on the way to the lender, which the model only called
            if event.get("id") not in answered:
                failures.append(f"the call {event.get('id')} of {tool} has neither an evidence nor a tool_error")
        elif kind == "error":
            # Worded for the tools judged: e2e-borrowing.py judges its pairing's alone, and another lender's call may
            # have come before the error
            failures.append(f"the stream ended in the error {event.get('message')!r}, "
                            + (f"after {', '.join(lent_calls)}" if lent_calls
                               else f"before any call of {' or '.join(sorted(borrowed))}"))
    for entry in (line or {}).get("tools") or []:
        if isinstance(entry, dict) and entry.get("name") in borrowed and entry.get("error") is not None:
            failures.append(f"the exchange line's entry of {entry['name']} holds the error {entry['error']}")
    for entry in (line or {}).get("unavailable") or []:
        if isinstance(entry, dict) and entry.get("name") in borrowed:
            failures.append(f"the exchange line names {entry['name']} unavailable: {entry.get('error')}")
    return failures


class Stop(Exception):
    """A step failed, and its FAIL line and output are printed."""


async def step(run, title: str, work, versions: list[Version]) -> None:
    """One PASS or FAIL line; the step's log only when it fails. ``run`` is the script's, whose diagnose(versions)
    prints what the cluster says of the versions at a FAIL."""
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
