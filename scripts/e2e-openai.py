#!/usr/bin/env python3
"""A chat version in OpenAI's format end to end, over a running install (docs/api.md, An airlock in OpenAI's format).

The run takes a chat version of an existing airlock that keeps conversations, and asks it as a system that speaks
OpenAI's chat completion API does: OpenAI's own Python client, given the version's OpenAI base URL and a person's token
as its key. Discovery lists the version to the asker, a user the airlock admits, as a chat version (kind chat, or none
from an AIsolate older than the gateways), and its OpenAI base is its endpoint with /chat replaced by /openai/v1. The
model list holds the airlock's id alone. A plain question with a system message is answered with content, the airlock's
evidence and the usage; it is asked again while the answer holds no evidence, three times in all, since a small model
does not always call a tool at once, and each attempt is printed. A streamed question gets one content chunk, a last
chunk with no choice, the usage and the answer document, then [DONE]. A conversation the request carries, an earlier
user and assistant message before the question, is answered. Then the refusals, each the error OpenAI's client
raises: tools (400), another model (404), the outsider, a user the airlock does not admit (403), and a forged token
(401). The asker's conversations in the airlock, read at the version's history endpoint before the first question and
after the refusals, are the same: nothing was stored. Last, as the auditor: the lines of the questions carry format
openai, the plain question's caller_system_text ignored and the others' none; the outsider's refusal line carries
format openai; the asker's lines are the run's exchanges alone, so the 400 and the 404, asked as the asker, left no
line (the forged token's 401 is not checked so: a line for it would name no one); each of the run's lines is sealed,
and no line's readable part holds the run's marker text, which every question carries. One PASS or FAIL line a step;
the first FAIL prints the step's output and exits 1.

The run creates nothing: no space, airlock or version. It leaves behind the audit lines of its exchanges (three to
five: the plain question's attempts, the stream and the conversation) and of the outsider's refusal, and each person's
audit key when they had none (made at their first sealed line). It stores no conversation, which step 7 checks. Its
last line says so.

Run it with uv, which brings OpenAI's client and httpx, the versions plan I measured for scripts/e2e-gateway.py:
openai 3.57.0 and httpx 0.28.1. The script's own calls use httpx; OpenAI's client 3.x brings its own HTTP client.

  uv run --no-project --with openai==3.57.0 --with httpx==0.28.1 scripts/e2e-openai.py \\
    --api https://api.aisolate.example.com --airlocks https://aisolate.example.com \\
    --operators-token-url https://id.example.com/realms/aisolate/protocol/openid-connect/token \\
    --users-token-url https://id.example.com/realms/acme/protocol/openid-connect/token \\
    --space hr-space --airlock hr-java --version v1

  --api <url>                  the backend: the audit endpoints
  --airlocks <url>             the release host: discovery, then the version's endpoints as discovery names them
  --operators-token-url <url>  the token endpoint of the operators' identity provider, where the auditor signs in
  --users-token-url <url>      the token endpoint of the users' identity provider, where the asker and the outsider
                               sign in (the same URL with one provider)
  --space <id>, --airlock <id>, --version <name>
                               the chat version asked, of an airlock that keeps conversations
                               (spec.conversations.keep: true): step 7 reads the asker's history there
  --question <text>            the question of steps 3 and 4, one the airlock's tools answer for the asker; default
                               "What is my notice period?" (the company-hr template's)
  --follow-up <text>           the question of step 5, after the earlier one; default "And how many vacation days do
                               I get?"
Every question ends with " Reference: <the run's marker>", the plain question's system message too.

The people, from the environment, each signing in by a direct grant (grant_type=password):
  E2E_ASKER_USER, E2E_ASKER_PASSWORD        the asker, at the users' provider: a role the space or the airlock lists,
                                            a token that carries an e-mail, and rows the airlock's tools read for
                                            them (the company-hr template's: an e-mail of its database, such as
                                            eric@example.com, with the role employee)
  E2E_OUTSIDER_USER, E2E_OUTSIDER_PASSWORD  the outsider, at the users' provider: a user with no role the space or the
                                            airlock lists, whose token carries an e-mail; refused for that, reason
                                            role, since they sign in through the asker's client
  E2E_AUDITOR_USER, E2E_AUDITOR_PASSWORD    the auditor (aisolate-auditor), at the operators' provider
  E2E_USERS_CLIENT_ID, E2E_OPERATORS_CLIENT_ID  clients that allow direct grants; default aisolate-chat and
                                            aisolate-ui. The airlock must admit the users' client as a caller
Passwords never reach a command line or a log line, nor does any token. On the compose stack (docker/compose.yaml),
E2E_USERS_CLIENT_ID=acme-chat: eric asks, jasmine, who holds no role, is the outsider, and auditor reads the lines.

Preconditions:
  - uv, and an install with the backend whose audit text is sealed (platform.audit.text: sealed, the default): a
    development install's clear lines hold the question in clear, and step 8 fails, saying the install does not seal.
  - The version running and listed to the asker, of an airlock that keeps conversations, with a model that calls
    tools: step 3 fails when three answers in a row hold no evidence.
  - The asker and the outsider ask nothing else of the version while the run lasts. Step 8 reads the version's lines
    from the second the pod says the first question arrived (the completion's created, so the pods' clock and not this
    machine's), finds the exchanges' lines by their trace ids (each completion's id is chatcmpl- and its trace id),
    and requires the asker's lines there to be those exchanges' alone and the outsider's to be one refusal.
  - Every request is asked once, but for the plain question's attempts and the pod's 503 "audit unavailable" (the
    person's audit key not to be had, the exchange not run and no line written), asked again 10 s later, three times
    in all; OpenAI's client retries nothing.
Exit status: 0 when every step passes, 1 at the first FAIL, 2 for a usage or precondition error.
Checked with uvx ruff@0.17.6 check scripts/e2e-openai.py.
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

try:
    import httpx
    import openai
except ImportError:  # --help works without them; a run says how to bring them
    httpx = None
    openai = None

KEY_ID = re.compile(r"pk_[0-9a-f]{16}")
TRACE_ID = re.compile(r"[0-9a-f]{32}")
# The chat endpoint's JSON answer, which a completion carries whole as aisolate: these twelve fields, in this order.
DOCUMENT = [
    "answer",
    "dont_know",
    "segments",
    "figures",
    "tables",
    "quotes",
    "provenance",
    "evidence",
    "tool_errors",
    "verification",
    "revision",
    "trace_id",
]
# How many times the plain question is asked while its answer holds no evidence.
ATTEMPTS = 3
# Seconds between the asks of a request the pod refused with 503 audit unavailable.
AUDIT_PAUSE = 10
# A tool of the caller's own, which a chat version refuses: an airlock runs its own tools.
TOOLS = [
    {
        "type": "function",
        "function": {
            "name": "find_rooms",
            "description": "Lists the rooms that are free in one wing of the building.",
            "parameters": {
                "type": "object",
                "properties": {"wing": {"type": "string", "description": "The wing, such as north"}},
                "required": ["wing"],
            },
        },
    }
]


class Fail(Exception):
    """A step that did not pass: the message says why."""


def precondition(message: str) -> None:
    print(f"{sys.argv[0]}: {message}", file=sys.stderr)
    sys.exit(2)


def options() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        prog="scripts/e2e-openai.py",
        description=__doc__,
        formatter_class=argparse.RawDescriptionHelpFormatter,
        usage="%(prog)s --api <url> --airlocks <url> --operators-token-url <url> --users-token-url <url> "
        "--space <id> --airlock <id> --version <name> [--question <text>] [--follow-up <text>]",
    )
    for name in ("api", "airlocks", "operators-token-url", "users-token-url"):
        parser.add_argument(f"--{name}", required=True, metavar="<url>")
    parser.add_argument("--space", required=True, metavar="<id>")
    parser.add_argument("--airlock", required=True, metavar="<id>")
    parser.add_argument("--version", required=True, metavar="<name>")
    parser.add_argument("--question", default="What is my notice period?", metavar="<text>")
    parser.add_argument("--follow-up", default="And how many vacation days do I get?", metavar="<text>")
    args = parser.parse_args()
    for name in ("api", "airlocks"):
        setattr(args, name, getattr(args, name).rstrip("/"))
    for name in ("question", "follow_up"):
        if not getattr(args, name).strip():
            parser.error(f"--{name.replace('_', '-')} is blank")
    return args


class Run:
    """What the steps share: the people, the run's marker, and what each step kept for the later ones."""

    def __init__(self, args: argparse.Namespace) -> None:
        self.args = args
        self.path = f"{args.space}/{args.airlock}/{args.version}"
        stamp = time.strftime("%y%m%d-%H%M%S", time.gmtime())
        # Every question carries it; no readable part of any line may hold it.
        self.marker = f"e2e-openai-marker-{stamp}-{secrets.token_hex(4)}"
        self.log_lines: list[str] = []
        self.detail = ""
        # From discovery: the version's OpenAI base URL and its history endpoint.
        self.base = ""
        self.history = ""
        # The asker's conversations before the first question, for step 7.
        self.before: list[dict] | None = None
        # Step 3's answer, the assistant message of step 5's conversation.
        self.first_answer = ""
        # Step 8's window: the second the pod says the first question arrived, as the audit list takes it.
        self.window = ""
        # One entry per exchange that answered: its step, its trace id, and whether it sent a system message.
        self.asked: list[tuple[int, str, bool]] = []
        self.read_env()

    def read_env(self) -> None:
        needed = [
            "E2E_ASKER_USER",
            "E2E_ASKER_PASSWORD",
            "E2E_OUTSIDER_USER",
            "E2E_OUTSIDER_PASSWORD",
            "E2E_AUDITOR_USER",
            "E2E_AUDITOR_PASSWORD",
        ]
        missing = [name for name in needed if not os.environ.get(name)]
        if missing:
            precondition(f"set {' '.join(missing)} (see the header)")
        self.people = {
            who: (os.environ[f"E2E_{who.upper()}_USER"], os.environ[f"E2E_{who.upper()}_PASSWORD"])
            for who in ("asker", "outsider", "auditor")
        }
        self.users_client = os.environ.get("E2E_USERS_CLIENT_ID") or "aisolate-chat"
        self.operators_client = os.environ.get("E2E_OPERATORS_CLIENT_ID") or "aisolate-ui"

    # The log of the step running, shown when it fails; a note reaches the terminal at once too.
    def log(self, text: str) -> None:
        self.log_lines.append(f"{clock()} {text}")

    def note(self, text: str) -> None:
        print(f"  {text}", flush=True)
        self.log(text)

    def fail(self, text: str) -> None:
        raise Fail(text)

    # token <asker|outsider|auditor>: a fresh access token. Tokens live minutes and an exchange may take several, so
    # each call takes one right before it; the scopes are those the AIsolate UI and the sample chat ask for.
    def token(self, who: str) -> str:
        user, password = self.people[who]
        users = who != "auditor"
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
        # A provider's error page may be no JSON: it is a refusal like any other, never a crash.
        try:
            token = answer.json().get("access_token")
        except (ValueError, AttributeError):
            token = None
        if not isinstance(token, str) or not token:
            self.fail(f"the {who} could not sign in at {url}: HTTP 200 without an access token")
        return token

    # call: one request to the API as a person, logged with its answer; quiet logs no body, for a person's history,
    # whose titles are their questions.
    def call(self, method: str, url: str, who: str, params: dict | None = None, quiet: bool = False):
        said = f"{method} {url}{'?' + str(httpx.QueryParams(params)) if params else ''} as the {who}"
        self.log(said)
        try:
            answer = httpx.request(
                method, url, headers={"Authorization": f"Bearer {self.token(who)}"}, params=params, timeout=120
            )
        except httpx.HTTPError as e:
            self.fail(f"{said}: {type(e).__name__}: {e}")
        body = f"{len(answer.content)} bytes" if quiet else shown_text(answer.text)
        self.log(f"-> {answer.status_code} {body}")
        return answer

    def expect(self, answer, status: int):
        if answer.status_code != status:
            self.fail(f"HTTP {answer.status_code}, expected {status}")
        try:
            return answer.json()
        except ValueError:
            self.fail(f"HTTP {status} with a body that is no JSON")

    # The version's client: OpenAI's own, as a caller sets it up, the base URL from discovery and a token as its key.
    # It retries nothing: a retried request would leave a line of its own. An exchange runs at most eight minutes
    # (AISOLATE_EXCHANGE_MAX_DURATION's default), so the client waits longer.
    def client(self, key: str):
        return openai.OpenAI(api_key=key, base_url=self.base, max_retries=0, timeout=600)

    def ask(self, what: str, call, who: str = "asker"):
        """One request the version must answer, asked again only after the pod's 503 audit unavailable."""
        for attempt in (1, 2, 3):
            start = time.monotonic()
            self.log(f"{what}, as the {who}")
            try:
                result = call(self.client(self.token(who)))
            except openai.APIStatusError as e:
                self.log(f"-> {e.status_code} in {time.monotonic() - start:.1f} s: {shown_text(e.response.text)}")
                if e.status_code == 503 and e.code == "audit_unavailable" and attempt < 3:
                    # The key directory makes so many keys a minute: asked again at once, it would refuse again.
                    self.note(
                        f"{what}: 503 audit unavailable, no line written: asked again in {AUDIT_PAUSE} s"
                    )
                    time.sleep(AUDIT_PAUSE)
                    continue
                self.fail(f"{what}: HTTP {e.status_code} {e.code}: {e.message}")
            except openai.APIError as e:
                self.fail(f"{what}: {type(e).__name__}: {e}")
            self.log(f"-> answered in {time.monotonic() - start:.1f} s")
            return result
        return None

    def refused(self, what: str, call, key: str, status: int, raised, body: dict):
        """
        One request the version must refuse: OpenAI's client raises the error of that status, its error object `body`.
        A 503 audit unavailable comes before the outsider's roles are judged, so it is asked again as ask() does.
        """
        for attempt in (1, 2, 3):
            self.log(what)
            try:
                call(self.client(key))
            except openai.APIStatusError as e:
                self.log(f"-> {e.status_code} {type(e).__name__}: {shown_text(e.response.text)}")
                if e.status_code == 503 and e.code == "audit_unavailable" and status != 503 and attempt < 3:
                    self.note(f"{what}: 503 audit unavailable, no line written: asked again in {AUDIT_PAUSE} s")
                    time.sleep(AUDIT_PAUSE)
                    continue
                if e.status_code != status or not isinstance(e, raised):
                    self.fail(f"{what}: HTTP {e.status_code} {type(e).__name__}, expected {status} {raised.__name__}")
                if e.body != body:
                    self.fail(f"{what}: the error object is {compact(e.body)}, not {compact(body)}")
                return e
            except openai.APIError as e:
                self.fail(f"{what}: {type(e).__name__}: {e}, expected {status} {raised.__name__}")
            self.fail(f"{what}: answered, expected {status} {raised.__name__}")
        return None

    def identify(self) -> None:
        """
        Who the lines name, from the tokens rather than the sign-in names, which need not be e-mails: a line names its
        user by the token's e-mail. Read once, before any step, so that a token without one stops the run before it
        asks anything.
        """
        self.emails = {who: claims_of(self.token(who)).get("email") or "" for who in ("asker", "outsider")}
        for who, email in self.emails.items():
            if not email:
                precondition(f"the {who}'s token carries no e-mail: the audit lines name their user by it")
        if self.emails["asker"].lower() == self.emails["outsider"].lower():
            precondition(f"the asker and the outsider are one person, {self.emails['asker']}")

    def question(self, text: str) -> str:
        return f"{text} Reference: {self.marker}"

    def completed(self, completion, what: str) -> dict:
        """
        A chat.completion as the airlock writes it: one choice, the answer as its content, the usage, and the chat
        endpoint's answer document as aisolate, whose answer is the content. Returns the document.
        """
        if len(completion.choices) != 1:
            self.fail(f"{what} holds {len(completion.choices)} choices, not one")
        choice = completion.choices[0]
        content = choice.message.content or ""
        if (choice.message.role, choice.finish_reason) != ("assistant", "stop"):
            self.fail(f"{what}'s choice is role {choice.message.role}, finish_reason {choice.finish_reason}")
        if not content.strip():
            self.fail(f"{what}'s content is blank")
        self.usage(completion.usage, what)
        document = self.document((completion.model_extra or {}).get("aisolate"), content, what)
        self.identity(completion, document, what, "chat.completion")
        return document

    def usage(self, usage, what: str) -> None:
        if usage is None:
            self.fail(f"{what} holds no usage: the airlock's model reported no token count")
        if usage.total_tokens != usage.prompt_tokens + usage.completion_tokens:
            self.fail(f"{what}'s usage is {usage.prompt_tokens} + {usage.completion_tokens} = {usage.total_tokens}")

    def document(self, document, content: str, what: str) -> dict:
        if not isinstance(document, dict) or list(document) != DOCUMENT:
            held = list(document) if isinstance(document, dict) else type(document).__name__
            self.fail(f"{what}'s aisolate holds {held}, not the chat endpoint's answer document {DOCUMENT}")
        if document["answer"] != content:
            self.fail(f"{what}'s content ({len(content)} characters) is not aisolate's answer")
        if not isinstance(document["evidence"], list):
            self.fail(f"{what}'s aisolate evidence is {type(document['evidence']).__name__}, not a list")
        if not isinstance(document["trace_id"], str) or not TRACE_ID.fullmatch(document["trace_id"]):
            self.fail(f"{what}'s answer names the trace {document['trace_id']!r}: the run finds its lines by it")
        return document

    def identity(self, completion, document: dict, what: str, kind: str) -> None:
        said = (completion.id, completion.object, completion.model)
        want = (f"chatcmpl-{document['trace_id']}", kind, self.args.airlock)
        if said != want:
            self.fail(f"{what} is id, object, model {said}, not {want}")

    def described(self, document: dict, usage) -> str:
        return (
            f"{len(document['answer'])} characters, evidence {len(document['evidence'])}, usage "
            f"{usage.prompt_tokens}+{usage.completion_tokens}, provenance {document['provenance'].get('status')}, "
            f"trace {document['trace_id']}"
        )


def clock() -> str:
    """The time of a log line, in UTC."""
    return time.strftime("%H:%M:%S", time.gmtime())


def claims_of(token: str) -> dict:
    payload = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))


def shown(value):
    """A body for the log: every long string cut."""
    if isinstance(value, dict):
        return {k: shown(v) for k, v in value.items()}
    if isinstance(value, list):
        return [shown(v) for v in value]
    if isinstance(value, str) and len(value) > 160:
        return value[:160] + "…"
    return value


def compact(value) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def shown_text(text: str) -> str:
    """An answer's body for the log, as shown() shows it; at most 2000 characters of one that is no JSON."""
    try:
        return compact(shown(json.loads(text)))
    except ValueError:
        return text[:2000]


def conversations(run: Run) -> list[dict]:
    """The asker's conversations in the airlock, every page, as the version's history endpoint lists them."""
    found, cursor = [], None
    while True:
        params = {"limit": 100}
        if cursor:
            params["cursor"] = cursor
        answer = run.call("GET", run.history, "asker", params=params, quiet=True)
        if answer.status_code == 404:
            run.fail(
                "the history endpoint answers 404: the airlock keeps no conversations, or the install has no backend"
            )
        page = run.expect(answer, 200)
        listed = page.get("conversations") if isinstance(page, dict) else None
        if not isinstance(listed, list):
            run.fail("the history endpoint answers no list of conversations")
        found += listed
        run.log(f"   {len(listed)} conversations: {[(c.get('id'), c.get('exchanges')) for c in listed]}")
        cursor = page.get("next_cursor")
        if not cursor:
            return found


def tap(stream, seen: bytearray) -> None:
    """
    Keeps the bytes OpenAI's client reads of a stream. Its iteration ends at [DONE] and at a stream that just stops
    alike, so only those bytes tell the two apart. Its Stream reads response.iter_bytes() at its first chunk; a client
    that read the body otherwise would leave nothing kept, and the step fails saying so rather than pass.
    """
    read = stream.response.iter_bytes

    def kept(*args, **kwargs):
        for piece in read(*args, **kwargs):
            seen.extend(piece)
            yield piece

    stream.response.iter_bytes = kept


def step1(run: Run) -> None:
    a = run.args
    answer = run.call("GET", f"{a.airlocks}/v1/airlocks", "asker")
    listed = run.expect(answer, 200)
    if not isinstance(listed, list):
        run.fail("discovery answers no list")
    found = [x for x in listed if isinstance(x, dict) and x.get("space") == a.space and x.get("id") == a.airlock]
    if not found:
        run.fail(f"discovery lists no airlock {a.space}/{a.airlock} to the asker")
    airlock = found[0]
    if airlock.get("conversations") is not True:
        run.fail(
            f"{a.airlock} keeps no conversations (conversations: {airlock.get('conversations')!r}): step 7 reads the "
            "asker's history, so the run needs an airlock with spec.conversations.keep"
        )
    versions = airlock.get("versions") or []
    version = next((v for v in versions if isinstance(v, dict) and v.get("version") == a.version), None)
    if version is None:
        run.fail(f"discovery lists {a.airlock} with the versions {[v.get('version') for v in versions]}, not {a.version}")
    if "kind" in version and version["kind"] != "chat":
        run.fail(f"discovery lists {a.version} as kind {version['kind']!r}, not chat")
    endpoint = version.get("endpoint") or ""
    path = f"/v1/spaces/{a.space}/airlocks/{a.airlock}/versions/{a.version}/chat"
    if not re.fullmatch(r"https?://[^/]+(/.*)?", endpoint) or not endpoint.endswith(path):
        run.fail(f"discovery lists {a.version}'s endpoint as {endpoint!r}, no URL of the path {path}")
    prefix = endpoint.removesuffix("/chat")
    run.base = f"{prefix}/openai/v1"
    run.history = f"{prefix}/conversations"
    kind = f"kind {version['kind']}" if "kind" in version else "no kind"
    run.detail = f"{kind}, endpoint {endpoint}; the airlock keeps conversations; the OpenAI base {run.base}"


def step2(run: Run) -> None:
    airlock = run.args.airlock
    models = run.ask(f"GET {run.base}/models", lambda c: list(c.models.list()))
    said = [(m.id, m.owned_by) for m in models]
    if said != [(airlock, "aisolate")]:
        run.fail(f"the model list holds {said}, not [({airlock!r}, 'aisolate')]")
    # Read before any question: step 7 reads them again after the last request.
    run.before = conversations(run)
    run.detail = (
        f"the model list holds {airlock} alone, owned by aisolate; the asker has {len(run.before)} conversations "
        "in the airlock before any question"
    )


def step3(run: Run) -> None:
    airlock = run.args.airlock
    messages = [
        # Not read: the airlock's own prompt is the only system text its model sees. Its line says one came.
        {"role": "system", "content": run.question("Answer in French.")},
        {"role": "user", "content": run.question(run.args.question)},
    ]
    document = {}
    for attempt in range(1, ATTEMPTS + 1):
        completion = run.ask(
            f"POST {run.base}/chat/completions, a plain question with a system message, attempt {attempt}",
            lambda c: c.chat.completions.create(model=airlock, messages=messages),
        )
        if attempt == 1:
            # Step 8's window, on the pods' clock: created is the second this request arrived, taken down, and both
            # runtimes take it before admission and the exchange, whose line's ts comes later; every later request of
            # the run comes after this one's answer.
            run.window = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(completion.created))
        document = run.completed(completion, f"attempt {attempt}'s answer")
        run.asked.append((3, document["trace_id"], True))
        said = run.described(document, completion.usage)
        if document["evidence"]:
            run.note(f"attempt {attempt}: {said}")
            break
        # A small model does not always call a tool at once: the same question again, the check unchanged.
        again = "asked again" if attempt < ATTEMPTS else f"the last of {ATTEMPTS}"
        run.note(f"attempt {attempt}: {said}: no evidence, {again}")
    if not document["evidence"]:
        run.fail(
            f"{ATTEMPTS} answers without evidence: the airlock's model called no tool, or its tools read nothing for "
            "the asker (--question, see the header)"
        )
    run.first_answer = document["answer"]
    attempts = sum(1 for step, _, _ in run.asked if step == 3)
    run.detail = (
        f"answered at attempt {attempts} of {ATTEMPTS}, with evidence from "
        f"{sorted({e.get('source') for e in document['evidence']})}, revision {document['revision']}"
    )


def step4(run: Run) -> None:
    airlock = run.args.airlock
    question = run.question(run.args.question)
    seen = bytearray()

    def stream(c):
        response = c.chat.completions.create(
            model=airlock, messages=[{"role": "user", "content": question}], stream=True
        )
        tap(response, seen)
        return list(response)

    chunks = run.ask(f"POST {run.base}/chat/completions, streamed", stream)
    events = [e for e in bytes(seen).decode("utf-8").replace("\r\n", "\n").split("\n\n") if e.strip()]
    run.log(f"-> {len(chunks)} chunks; {len(events)} events, the last {events[-1][:40] if events else '(none)'!r}")
    if not seen:
        run.fail("the stream's bytes were not kept: OpenAI's client no longer reads them through iter_bytes()")
    if len(chunks) != 2:
        run.fail(f"the stream holds {len(chunks)} chunks, not a content chunk and a last chunk")
    content, last = chunks
    if len(content.choices) != 1:
        run.fail(f"the first chunk holds {len(content.choices)} choices, not one")
    delta, reason = content.choices[0].delta, content.choices[0].finish_reason
    text = delta.content or ""
    if (delta.role, reason) != ("assistant", "stop") or not text.strip():
        run.fail(f"the content chunk is role {delta.role}, finish_reason {reason}, {len(text.strip())} characters")
    if last.choices:
        run.fail(f"the last chunk holds {len(last.choices)} choices, not none")
    run.usage(last.usage, "the last chunk")
    document = run.document((last.model_extra or {}).get("aisolate"), text, "the last chunk")
    for chunk in chunks:
        run.identity(chunk, document, "a chunk", "chat.completion.chunk")
    # The exchange ran and left its line.
    run.asked.append((4, document["trace_id"], False))
    if len(events) != 3 or events[-1] != "data: [DONE]":
        run.fail(f"the stream is {len(events)} events, the last {events[-1][:200]!r}, not two chunks then [DONE]")
    run.detail = f"one content chunk, then a last chunk with no choice: {run.described(document, last.usage)}; [DONE]"


def step5(run: Run) -> None:
    airlock = run.args.airlock
    messages = [
        {"role": "user", "content": run.question(run.args.question)},
        # Not used: the airlock answers from its own tools and the earlier questions, never from an answer.
        {"role": "assistant", "content": run.first_answer},
        {"role": "user", "content": run.question(run.args.follow_up)},
    ]
    completion = run.ask(
        f"POST {run.base}/chat/completions, an earlier user and assistant message, then the question",
        lambda c: c.chat.completions.create(model=airlock, messages=messages),
    )
    document = run.completed(completion, "the conversation's answer")
    run.asked.append((5, document["trace_id"], False))
    run.detail = f"answered: {run.described(document, completion.usage)}"


def step6(run: Run) -> None:
    airlock = run.args.airlock
    asked = [{"role": "user", "content": run.question(run.args.question)}]
    url = f"POST {run.base}/chat/completions"
    run.refused(
        f"{url} with tools, as the asker",
        lambda c: c.chat.completions.create(model=airlock, messages=asked, tools=TOOLS),
        run.token("asker"),
        400,
        openai.BadRequestError,
        {
            "message": "tools: an airlock runs its own tools",
            "type": "invalid_request_error",
            "param": "tools",
            "code": "unsupported",
        },
    )
    run.refused(
        f"{url} naming the model not-{airlock}, as the asker",
        lambda c: c.chat.completions.create(model=f"not-{airlock}", messages=asked),
        run.token("asker"),
        404,
        openai.NotFoundError,
        {
            "message": "model: not this airlock's id",
            "type": "invalid_request_error",
            "param": "model",
            "code": "model_not_found",
        },
    )
    run.refused(
        f"{url}, as the outsider",
        lambda c: c.chat.completions.create(model=airlock, messages=asked),
        run.token("outsider"),
        403,
        openai.PermissionDeniedError,
        {"message": "forbidden", "type": "permission_error", "param": None, "code": "forbidden"},
    )
    # The asker's claims under the outsider's signature: a token of the same issuer that no key verifies.
    asker, outsider = run.token("asker").split("."), run.token("outsider").split(".")
    forged = ".".join([asker[0], asker[1], outsider[2]])
    unauthorized = run.refused(
        f"{url} with the asker's claims under the outsider's signature",
        lambda c: c.chat.completions.create(model=airlock, messages=asked),
        forged,
        401,
        openai.AuthenticationError,
        {"message": "unauthorized", "type": "invalid_request_error", "param": None, "code": "invalid_api_key"},
    )
    challenge = unauthorized.response.headers.get("www-authenticate") or ""
    if not challenge.startswith('Bearer resource_metadata="'):
        run.fail(f"the 401's WWW-Authenticate is {challenge!r}, not the challenge naming the resource metadata")
    run.detail = (
        "400 unsupported (tools), 404 model_not_found, 403 forbidden, 401 invalid_api_key with its challenge, each "
        "raised by the client in OpenAI's error object"
    )


def step7(run: Run) -> None:
    after = conversations(run)
    if after != run.before:
        before = {c.get("id"): c for c in run.before}
        now = {c.get("id"): c for c in after}
        changes = [f"{i} is new" for i in now if i not in before]
        changes += [f"{i} is gone" for i in before if i not in now]
        for i in now.keys() & before.keys():
            fields = sorted(k for k in now[i].keys() | before[i].keys() if now[i].get(k) != before[i].get(k))
            if fields:
                changes.append(f"{i} changed {fields}")
        if not changes:
            changes = ["the same conversations in another order"]
        run.fail(f"the asker's conversations changed since step 2: {'; '.join(sorted(changes))}")
    run.detail = (
        f"{len(after)} conversations, each with the exchanges and the last exchange it had before step 3: nothing "
        "stored"
    )


def listed_lines(run: Run) -> list[dict]:
    """Every audit line of the version since the window's start, as the auditor lists them, oldest first."""
    a = run.args
    lines, cursor = [], None
    while True:
        params = {"space": a.space, "airlock": a.airlock, "version": a.version, "from": run.window, "limit": 200}
        if cursor:
            params["cursor"] = cursor
        answer = run.call("GET", f"{a.api}/v1/audit/events", "auditor", params=params)
        page = run.expect(answer, 200)
        if run.marker in answer.text:
            run.fail("the audit list holds the run's marker text")
        if not isinstance(page, dict) or not isinstance(page.get("events"), list):
            run.fail("the audit list answers no events")
        lines += page["events"]
        cursor = page.get("next_cursor")
        if not cursor:
            return sorted(lines, key=lambda line: line["id"])


def step8(run: Run) -> None:
    traces = {trace for _, trace, _ in run.asked}
    asker, outsider = run.emails["asker"].lower(), run.emails["outsider"].lower()

    def whose(line: dict) -> str:
        return (line.get("user") or "").lower()

    def ours(lines: list[dict]) -> tuple[list[dict], list[dict]]:
        return (
            [line for line in lines if line.get("trace_id") in traces],
            [line for line in lines if line.get("event") == "refusal" and whose(line) == outsider],
        )

    # The pods hand their lines to the backend after they answer: the run's are waited for, then a surplus one, a
    # line the 400 or the 404 should not have written or a second refusal, is given time to arrive.
    deadline = time.monotonic() + 120
    while True:
        exchanges, refusals = ours(listed_lines(run))
        if {line["trace_id"] for line in exchanges} == traces and refusals:
            break
        if time.monotonic() >= deadline:
            run.fail(
                f"after 120 s the version's lines since {run.window} hold {len(exchanges)} of the run's "
                f"{len(traces)} exchanges and {len(refusals)} refusals of the outsider"
            )
        time.sleep(2)
    time.sleep(5)
    lines = listed_lines(run)
    exchanges, refusals = ours(lines)
    count = collections.Counter(line["trace_id"] for line in exchanges)
    if sorted(count) != sorted(traces) or set(count.values()) != {1}:
        run.fail(f"the run's {len(traces)} trace ids have the lines {dict(count)}, not one each")
    if [line["id"] for line in lines if whose(line) == asker] != [line["id"] for line in exchanges]:
        mine = [(line["id"], line.get("event"), line.get("trace_id")) for line in lines if whose(line) == asker]
        run.fail(f"the asker's lines since {run.window} are {mine}: the run's exchanges alone, and no line of a 400 "
                 "or a 404")
    if [line["id"] for line in lines if whose(line) == outsider] != [line["id"] for line in refusals[:1]]:
        theirs = [(line["id"], line.get("event")) for line in lines if whose(line) == outsider]
        run.fail(f"the outsider's lines since {run.window} are {theirs}, not one refusal")
    # The run's lines are sealed before anything else is read of them: a clear one holds its question in clear.
    for line in exchanges + refusals:
        if line.get("text") != "sealed":
            run.fail(
                f"line {line['id']} is {line.get('text')!r}, not sealed: the install does not seal its audit text "
                "(platform.audit.text), so its lines hold the questions in clear"
            )
    # Every line of the window is read whole, the run's and any other: none may hold the marker in a readable part.
    events = {}
    for line in lines:
        answer = run.call("GET", f"{run.args.api}/v1/audit/events/{line['id']}", "auditor")
        read = run.expect(answer, 200)
        if run.marker in answer.text:
            run.fail(f"line {line['id']}, {line.get('event')}, holds the run's marker text in a readable part")
        events[line["id"]] = read.get("event") if isinstance(read, dict) else None
    keys = {}
    for line in exchanges + refusals:
        event = events[line["id"]]
        if not isinstance(event, dict):
            run.fail(f"line {line['id']} reads as no event")
        key = (event.get("sealed") or {}).get("key_id")
        if event.get("text") != "sealed" or not KEY_ID.fullmatch(key or "") or key != line.get("key_id"):
            run.fail(f"line {line['id']} is text {event.get('text')!r}, sealed with {key!r}, its summary's key "
                     f"{line.get('key_id')!r}")
        clear = [k for k in ("question", "answer", "grounding") if k in event]
        if clear:
            run.fail(f"line {line['id']} holds {clear} beside its seal")
        if event.get("format") != "openai":
            run.fail(f"line {line['id']}, {event.get('event')}, has format {event.get('format')!r}, not openai")
        keys.setdefault(whose(line), set()).add(key)
    system = {trace: sent for _, trace, sent in run.asked}
    step = {trace: number for number, trace, _ in run.asked}
    for line in exchanges:
        event = events[line["id"]]
        trace = line["trace_id"]
        if event.get("event") != "exchange" or whose(line) != asker:
            run.fail(f"line {line['id']} of step {step[trace]} is a {event.get('event')!r} line of {line.get('user')}")
        if "conversation" not in event or event["conversation"] is not None:
            run.fail(f"line {line['id']} of step {step[trace]} names the conversation {event.get('conversation')!r}")
        if system[trace]:
            if event.get("caller_system_text") != "ignored":
                run.fail(f"line {line['id']} of step {step[trace]}, asked with a system message, has "
                         f"caller_system_text {event.get('caller_system_text')!r}, not ignored")
        elif "caller_system_text" in event:
            run.fail(f"line {line['id']} of step {step[trace]}, asked without a system message, has "
                     f"caller_system_text {event['caller_system_text']!r}")
    refusal = events[refusals[0]["id"]]
    if (refusal.get("outcome"), refusal.get("reason")) != ("refused", "role"):
        run.fail(f"the outsider's line {refusals[0]['id']} is outcome {refusal.get('outcome')!r}, reason "
                 f"{refusal.get('reason')!r}, not refused for want of a role")
    if "caller_system_text" in refusal:
        run.fail(f"the outsider's line, asked without a system message, has caller_system_text "
                 f"{refusal['caller_system_text']!r}")
    if len(keys.get(asker, ())) != 1 or keys.get(asker) == keys.get(outsider):
        run.fail(f"the asker's lines are sealed under {sorted(keys.get(asker, ()))}, the outsider's under "
                 f"{sorted(keys.get(outsider, ()))}: one key each, theirs")
    by_step = collections.defaultdict(list)
    for line in exchanges:
        by_step[step[line["trace_id"]]].append(str(line["id"]))
    steps = ", ".join(f"step {number}'s {'+'.join(ids)}" for number, ids in sorted(by_step.items()))
    run.detail = (
        f"the lines {steps} and the refusal {refusals[0]['id']}, all format openai and sealed; caller_system_text "
        f"ignored on step 3's alone; the refusal's reason role; no other line of the asker or the outsider; none of "
        f"the window's {len(lines)} lines holds the marker"
    )


def main() -> None:
    args = options()
    if httpx is None or openai is None:
        precondition(
            "needs openai and httpx: uv run --no-project --with openai==3.57.0 --with httpx==0.28.1 "
            "scripts/e2e-openai.py …"
        )
    run = Run(args)
    # Each person signs in once here, so that a wrong password or client stops the run before it asks anything.
    for who in ("asker", "outsider", "auditor"):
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
        # can leave without the FAIL line and what the run left behind.
        except (Exception, SystemExit) as e:  # noqa: BLE001
            print(f"FAIL {title} ({time.monotonic() - start:.0f}s)")
            print("\n".join(run.log_lines))
            if isinstance(e, Fail):
                print(f"{clock()} {e}")
            elif isinstance(e, SystemExit):
                print(f"{clock()} the step exited with status {e.code}")
            else:
                traceback.print_exc(file=sys.stdout)
            print("left behind: the audit lines of the requests asked so far; the run creates nothing")
            sys.exit(1)
        said = f": {run.detail}" if run.detail else ""
        print(f"PASS {title}{said} ({time.monotonic() - start:.0f}s)", flush=True)

    print(
        f"OpenAI's format end to end on {args.airlocks}: {run.path}, asked by {run.emails['asker']}, refused to "
        f"{run.emails['outsider']}; marker {run.marker}; nothing is created",
        flush=True,
    )
    step(f"1. discovery lists {run.path} to the asker as a chat version of an airlock that keeps conversations", step1)
    step(f"2. the model list holds {args.airlock} alone; the asker's conversations read before any question", step2)
    step("3. a plain question with a system message: content, evidence and usage", step3)
    step("4. a streamed question: a content chunk, a last chunk with usage and aisolate, then [DONE]", step4)
    step("5. a conversation in the request, an earlier user and assistant message, then the question: answered", step5)
    step("6. the refusals through the client: tools 400, another model 404, the outsider 403, a forged token 401", step6)
    step("7. nothing stored: the asker's conversations are those read before the first question", step7)
    step("8. the auditor: format openai on each line, caller_system_text on step 3's alone, sealed, no marker", step8)
    total = time.monotonic() - START
    print(
        f"PASS OpenAI's format end to end ({total:.0f}s); left behind: the audit lines of {len(run.asked)} exchanges "
        f"and one refusal in {run.path}, and no conversation"
    )


START = time.monotonic()

if __name__ == "__main__":
    main()
