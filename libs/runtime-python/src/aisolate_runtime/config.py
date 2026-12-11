"""The mounted documents (Java: libs/config ``ConfigurationLoader``, ``Configuration``)."""

from __future__ import annotations

import hashlib
import re
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import yaml

from aisolate import Stage
from aisolate_runtime import bedrock
from aisolate_runtime.admission import lower_ascii

GROUP = "aisolate.dev"
API_VERSION = GROUP + "/v1"
PROVIDERS = ("ollama", "openai", "bedrock")
GLOBAL = "aisolate"
"""The one ``Global`` document's name."""
LLM_ID = re.compile(r"^[a-z0-9][a-z0-9_-]{0,40}$")
LLM_ID_RULE = "1 to 41 lowercase letters, digits, _ or -, starting with a letter or digit"
# Java's Names.DATA_SOURCE_ID, which its LLM_ID is: a tool server's id ends up in names and lines, as a data source's
DATA_SOURCE_ID, DATA_SOURCE_ID_RULE = LLM_ID, LLM_ID_RULE
# Java's ConnectorRules.ADDRESS, taken whole (fullmatch): https, or http checked apart; a host of letters, digits, dots
# and dashes, so no IPv6 literal, which no egress entry names; a port of one to five digits; a path of printable ASCII
# without a space.
ADDRESS = re.compile(r"(https?)://([A-Za-z0-9.-]+)(:[0-9]{1,5})?(/[!-~]*)?")
# Java's Names.SLUG and Names.VERSION_LABEL, each taken whole (fullmatch), as Java's matches() takes it.
SLUG = re.compile(r"[a-z]([a-z0-9-]{0,39}[a-z0-9])")
SLUG_RULE = "use 2 to 41 lowercase letters, digits or hyphens, starting with a letter and not ending with a hyphen"
VERSION_LABEL = re.compile(r"[a-z0-9]([a-z0-9-]{0,29}[a-z0-9])?")
VERSION_RULE = "1 to 31 lowercase letters, digits or dashes, not starting or ending with a dash"
_LLMS = [{"id": str, "provider": str, "url": str, "model": str, "secretRef": str}]
_DATA_SOURCES = [{"id": str, "url": str, "secretRef": str}]
_HANDLERS = {"handlers": [str]}
# Every key a document may carry (Java: its records under FAIL_ON_UNKNOWN_PROPERTIES).
_SCHEMAS: dict[str, dict[str, Any]] = {
    "Global": {"metadata": {"name": str}, "spec": {"llms": _LLMS, "dataSources": _DATA_SOURCES}},
    "Space": {"metadata": {"name": str}, "spec": {
        "displayName": str, "description": str, "access": {"roles": [str]}, "llms": _LLMS,
        "dataSources": _DATA_SOURCES}},
    "Airlock": {"metadata": {"name": str}, "spec": {
        "space": str, "displayName": str, "description": str, "access": {
            "roles": [str], "callers": [str], "clients": [str], "toolCallers": [str]},
        "llms": _LLMS, "dataSources": _DATA_SOURCES, "conversations": {"keep": bool, "retentionDays": int},
        "lending": {"version": str, "to": [{"space": str, "airlock": str, "tools": [str]}]},
        # No clientSecret: it is kept in the Secret secretRef names, never in a document
        "toolServers": [{"id": str, "url": str, "audience": str, "clientId": str, "secretRef": str}]}},
    # No dataSources: a data source needs a login, and a version holds no credential.
    "AirlockVersion": {"metadata": {"name": str}, "spec": {
        "airlock": str, "version": str, "description": str,
        "preLLM": {"contextPreparator": _HANDLERS, "conversationMemory": _HANDLERS},
        "llm": str, "prompt": str, "tools": [str],
        "postLLM": {"answerVerifier": _HANDLERS},
        "llms": _LLMS,
        "jar": {"digest": str, "tools": [str], "language": str},
        "draft": {"testers": [str]},
        "gateway": {"models": [str], "onBehalfOf": [str]},
        "connector": {"toolServer": str}}},
}
# Blank and a space as Java tells them (``String.isBlank``, the pattern ``\s``), which are not
# ``str.strip()`` and Python's ``\s``: a no-break space is neither to Java and both to Python, and a
# tester Java loads must load here.
_JAVA_WHITESPACE = ("\t\n\x0b\f\r\x1c\x1d\x1e\x1f \u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2008\u2009\u200a"
                    "\u2028\u2029\u205f\u3000")
_JAVA_SPACE = re.compile("[ \t\n\x0b\f\r]")


class ConfigurationError(Exception):
    """Every problem found, one per line; the pod does not start (Java: ``ConfigurationException``)."""

    def __init__(self, problems: list[str]) -> None:
        super().__init__("\n".join(problems))
        self.problems = problems


@dataclass(frozen=True, slots=True)
class Llm:
    """One LLM: no type, it chats or embeds as far as its model can."""

    id: str
    provider: str
    url: str
    model: str
    secret_ref: str | None = None
    """The Secret of its keys: an ``openai`` model's API key (optional), a ``bedrock`` model's access key (always);
    the documents never hold the keys."""


@dataclass(frozen=True, slots=True)
class DataSource:
    id: str
    url: str
    secret_ref: str | None


@dataclass(frozen=True, slots=True)
class Access:
    """Who may ask: the space's roles then the airlock's own (distinct, in order), the airlock's callers,
    and the airlock's machine clients (none when absent); and the airlock's tool callers, the clients that
    may call its tools (none when absent)."""

    roles: tuple[str, ...]
    callers: tuple[str, ...]
    clients: tuple[str, ...] = ()
    tool_callers: tuple[str, ...] = ()


@dataclass(frozen=True, slots=True)
class Code:
    """``spec.jar``: the artifact's digest, its tools, its language (``java`` when absent)."""

    digest: str
    tools: tuple[str, ...]
    language: str


@dataclass(frozen=True, slots=True)
class Gateway:
    """``spec.gateway``: callers send it their own messages for the models it names. It runs on the Java airlock's
    image alone, so a Python pod reads it only to refuse it."""

    models: tuple[str, ...]
    """Ids from the catalogue its airlock sees, as written, in their order."""
    on_behalf_of: tuple[str, ...]
    """The machine clients that may name the person; none when absent."""


@dataclass(frozen=True, slots=True)
class ToolServer:
    """One entry of an Airlock's ``spec.toolServers``, as written (Java: ``AirlockDocument.ToolServer``): an outside
    MCP server its connectors take their tools from. The document holds no secret: ``secret_ref`` names the Secret that
    keeps the client's."""

    id: str
    url: str
    audience: str
    """The audience the server's tokens name."""
    client_id: str | None
    """The client of the exchange; None for AIsolate's own."""
    secret_ref: str | None
    """Not the loader's to require: the controller requires it for the tool server a connector names."""


@dataclass(frozen=True, slots=True)
class Connector:
    """``spec.connector``: the version offers the tools of one of its airlock's tool servers, to lend them (Java:
    ``AirlockVersionDocument.Connector``). It runs on the Java airlock's image alone, so a Python pod reads it only to
    refuse it."""

    tool_server: str
    """The id of one of its airlock's tool servers."""


@dataclass(frozen=True, slots=True)
class Borrower:
    """One airlock an airlock lends tools to (Java: ``AirlockDocument.Borrower``)."""

    space: str
    """Its space: an airlock id can be freed and taken by another team, so the space ties the lending to the team it
    was meant for."""
    airlock: str
    tools: tuple[str, ...]
    """The tools lent to it, by the names the lending version lists, as written, in their order."""


@dataclass(frozen=True, slots=True)
class Lending:
    """``spec.lending`` of an Airlock: the version whose tools are lent and an entry per borrowing airlock (Java:
    ``AirlockDocument.Lending``). Without an entry it lends nothing."""

    version: str | None
    to: tuple[Borrower, ...]


@dataclass(frozen=True, slots=True)
class BorrowedTool:
    """A tool another airlock lends a version, as the version's ``spec.tools`` names it: ``<airlock>/<tool>`` (Java:
    ``BorrowedTool``). The name is the lending airlock's: no pod takes it for a tool of its own."""

    airlock: str
    """The lending airlock's id."""
    tool: str
    """The tool's name in the lending version."""

    @property
    def name(self) -> str:
        """``<airlock>/<tool>``: as the documents, the events and the audit trail write it."""
        return f"{self.airlock}/{self.tool}"

    @property
    def model_name(self) -> str:
        """``<airlock>__<tool>``: as the model is offered it, a model's tool names taking no ``/``."""
        return f"{self.airlock}__{self.tool}"

    @staticmethod
    def is_borrowed(name: str | None) -> bool:
        """Whether the name is a borrowed one: it holds a ``/``. Such a name is never read as a tool of the version's
        own code, whatever its code publishes."""
        return isinstance(name, str) and "/" in name

    @staticmethod
    def parse(name: str | None) -> BorrowedTool | None:
        """The borrowed tool the name is; None unless it is one ``/`` with an airlock id before it (``SLUG``, the whole
        id) and a tool after it that is not blank as Java tells it."""
        if not BorrowedTool.is_borrowed(name):
            return None
        airlock, _, tool = name.partition("/")
        if "/" in tool or not SLUG.fullmatch(airlock) or _blank_as_java(tool):
            return None
        return BorrowedTool(airlock, tool)


@dataclass(frozen=True, slots=True)
class Version:
    """One served AirlockVersion with everything resolved."""

    name: str
    """``<airlock>-<version>``, the document's name."""
    space: str
    airlock: str
    label: str
    """``spec.version``, for example ``v1``: what ``_meta.version`` and the chat path carry."""
    description: str | None
    prompt: str
    """``spec.prompt``; ``""`` for a gateway or a connector, which have none."""
    tools: tuple[str, ...]
    """``spec.tools`` as written: the tools the model may call, its own and borrowed ones."""
    handlers: Mapping[Stage, tuple[str, ...]]
    """Handler names per stage, every stage present (empty when none)."""
    llm: str
    """``spec.llm``: the id of the LLM that answers, one of ``llms``; ``""`` for a gateway or a connector, which have no
    main LLM."""
    llms: tuple[Llm, ...]
    """Every LLM it sees: the Global's, its space's, its airlock's, its own; a nearer id replacing; by id."""
    data_sources: tuple[DataSource, ...]
    """Its airlock's: the Global's, its space's, the airlock's own, by id; a version defines none."""
    access: Access
    """Its airlock's."""
    code: Code | None
    keeps_conversations: bool
    """Its airlock's ``spec.conversations.keep``: false unless the document says true."""
    testers: tuple[str, ...] | None
    """``spec.draft.testers`` as written: of those its airlock admits, the only ones a draft answers; none
    for a draft nobody can ask. None for a version that is no draft, which is why it has no default."""
    gateway: Gateway | None = None
    """None for a chat version or a connector."""
    lending: Lending | None = None
    """Its airlock's ``spec.lending`` as written; None when the Airlock has none or the key has nothing under it."""
    connector: Connector | None = None
    """None for a chat version or a gateway."""
    tool_servers: tuple[ToolServer, ...] = ()
    """Its airlock's ``spec.toolServers`` as written, in their order; none when the Airlock has none."""

    @property
    def main_llm(self) -> Llm:
        return next(llm for llm in self.llms if llm.id == self.llm)

    @property
    def own_tools(self) -> tuple[str, ...]:
        """The tools of its own code: ``tools`` without the names that hold a ``/``, in order (Java: ``ownTools``).
        What a pod serves as its version's tools reads these alone, so a borrowed name never becomes a tool of the pod
        that lists it."""
        return _own_tools(self.tools)

    @property
    def borrowed_tools(self) -> tuple[BorrowedTool, ...]:
        """The tools other airlocks lend it, in order: the names of ``tools`` that :meth:`BorrowedTool.parse` takes
        (Java: ``borrowedTools``)."""
        return tuple(b for b in map(BorrowedTool.parse, self.tools) if b is not None)


@dataclass(frozen=True, slots=True)
class Configuration:
    revision: str
    versions: Mapping[str, Version]
    """By document name, in file order."""

    def version(self, airlock: str, label: str) -> Version | None:
        """The version ``label`` of ``airlock``, None when not served."""
        return next((v for v in self.versions.values() if v.airlock == airlock and v.label == label), None)


def load(config_dir: str | Path | None, revision: str | None) -> Configuration:
    """Every ``*.yaml``/``*.yml`` directly in ``config_dir`` (name order), strict (unknown or duplicate
    keys refused), references checked, the revision computed over the raw file bytes (§2.2) and
    compared with ``revision`` when non-blank. ConfigurationError listing every problem; one
    ``AISOLATE_CONFIG_DIR is required: the directory of the release's documents`` for a blank dir."""
    if config_dir is None or not str(config_dir).strip():
        raise ConfigurationError(["AISOLATE_CONFIG_DIR is required: the directory of the release's documents"])
    files = {
        path.name: path.read_bytes()
        for path in sorted(Path(config_dir).iterdir())
        if path.suffix in (".yaml", ".yml") and path.is_file()
    }
    problems: list[str] = []
    documents: dict[str, dict[str, Any]] = {kind: {} for kind in _SCHEMAS}
    file_of: dict[str, str] = {}
    keyed: dict[str, bytes] = {}
    for file, raw in files.items():
        try:
            nodes = [n for n in yaml.load_all(raw, Loader=_StrictLoader) if isinstance(n, dict)]
        except yaml.YAMLError as unreadable:
            problems.append(f"{file}: {str(unreadable).splitlines()[0]}")
            continue
        ours = [n for n in nodes if not isinstance(n.get("apiVersion"), str) or n["apiVersion"].startswith(GROUP + "/")]
        if len(ours) > 1:
            # The revision is the hash of each document's own file, as the controller writes them.
            problems.append(f"{file}: one document per file")
            continue
        for node in ours:
            kind, name = str(node.get("kind", "")), (node.get("metadata") or {}).get("name") or ""
            where = f"{file}: {f'{kind} {name}'.strip()}"
            if node.get("apiVersion") != API_VERSION:
                problems.append(f"{where}: apiVersion {node.get('apiVersion')} is not {API_VERSION}")
            elif kind not in _SCHEMAS:
                problems.append(f"{where}: unknown kind {kind}")
            elif not isinstance(name, str) or not name.strip():
                problems.append(f"{where}: metadata.name is required")
            elif kind == "Global" and name != GLOBAL:
                problems.append(f"{where}: metadata.name must be {GLOBAL}")
            elif name in documents[kind]:
                problems.append(f"{where}: already defined in {file_of[f'{kind}/{name}']}")
            else:
                body = {k: v for k, v in node.items() if k not in ("apiVersion", "kind")}
                if kind == "AirlockVersion":
                    _numbers_as_written(_get(body, "spec"))
                found = _check(body, _SCHEMAS[kind], "")
                problems += [f"{where}: {p}" for p in found]
                if not found:
                    # Kept despite a bad entry, as Java's record: what refers to it gets no second problem.
                    problems += [f"{where}: {p}" for p in _llm_problems(_get(body, "spec", "llms"), "spec.llms")]
                    documents[kind][name] = body
                    file_of[f"{kind}/{name}"] = file
                    keyed[f"{kind}/{name}"] = raw
    if not any(documents.values()) and not problems:
        problems.append(f"no documents: expected .yaml files with apiVersion {API_VERSION}")
    versions = _resolve(documents, file_of, problems)
    if problems:
        raise ConfigurationError(problems)
    computed = revision_of_documents(keyed)
    if revision is not None and revision.strip() and revision != computed:
        raise ConfigurationError(
            [f"revision mismatch: AISOLATE_CONFIG_REVISION says {revision}, the documents hash to {computed}"]
        )
    return Configuration(computed, versions)


def revision_of_documents(keyed: Mapping[str, bytes]) -> str:
    """The revision over ``{"<kind>/<name>": file bytes}``; kinds sort as strings, as Java's
    ``Comparator.comparing(kind)`` does (Airlock < AirlockVersion < Global < Space)."""
    sha = hashlib.sha256()
    for key in sorted(keyed, key=lambda k: tuple(k.split("/", 1))):
        sha.update(key.encode() + b"\0" + keyed[key])
    return sha.hexdigest()[:12]


class _StrictLoader(yaml.SafeLoader):
    """A key written twice is refused: it would otherwise load its last value, silently.

    So is a file that holds a next line, a line separator or a paragraph separator as itself, not as
    its escape. This reader's YAML 1.1 ends a line at each; Java's YAML 1.2, which wrote the file,
    reads a character. What follows one would be read here as lines of the document, so a draft's
    prompt could end its document before ``spec.draft`` and be served as a version that is no draft.
    The revision cannot tell: it is a hash of the file's bytes, not of what was read from them."""

    _LINE_BREAK_ONLY_HERE = re.compile("[\x85\u2028\u2029]")

    def check_printable(self, data: str) -> None:
        super().check_printable(data)
        if found := self._LINE_BREAK_ONLY_HERE.search(data):
            position = self.index + (len(self.buffer) - self.pointer) + found.start()
            raise yaml.reader.ReaderError(
                self.name, position, ord(found.group()), "unicode",
                "a line break to this reader, none to the controller that wrote the file")

    def construct_mapping(self, node: yaml.MappingNode, deep: bool = False) -> dict[Any, Any]:
        seen = set()
        for key_node, _ in node.value:
            key = self.construct_object(key_node, deep=deep)
            if key in seen:
                raise yaml.constructor.ConstructorError(None, None, f"duplicate key {key}", key_node.start_mark)
            seen.add(key)
        return super().construct_mapping(node, deep=deep)


class _WrittenInt(int):
    """A whole number that keeps its text, for the lists that read a number as Java's reader does
    (:func:`_numbers_as_written`)."""

    written: str


def _construct_int(loader: _StrictLoader, node: yaml.ScalarNode) -> _WrittenInt:
    number = _WrittenInt(loader.construct_yaml_int(node))
    number.written = node.value
    return number


_StrictLoader.add_constructor(yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG, _StrictLoader.construct_mapping)
_StrictLoader.add_constructor("tag:yaml.org,2002:int", _construct_int)
# No timestamps, as Java's YAML 1.2 reads: a version named 2026-10-26 is text, and Java writes it unquoted.
_StrictLoader.yaml_implicit_resolvers = {
    first: [r for r in resolvers if r[0] != "tag:yaml.org,2002:timestamp"]
    for first, resolvers in yaml.SafeLoader.yaml_implicit_resolvers.items()
}


def _check(value: Any, schema: Any, at: str) -> list[str]:
    if value is None:
        return []
    if schema is str:
        return [] if isinstance(value, str) else [f"{at} must be a string"]
    if schema is bool:
        return [] if isinstance(value, bool) else [f"{at} must be a boolean"]
    if schema is int:
        # Python counts a boolean among its ints: true would read as 1.
        return [] if isinstance(value, int) and not isinstance(value, bool) else [f"{at} must be an integer"]
    if isinstance(schema, list):
        if not isinstance(value, list):
            return [f"{at} must be a list"]
        return [p for i, item in enumerate(value) for p in _check(item, schema[0], f"{at}[{i}]")]
    if not isinstance(value, dict):
        return [f"{at} must be an object"]
    problems = [f"{at + '.' if at else ''}{key}: unknown field" for key in value if key not in schema]
    return problems + [p for key, sub in schema.items() for p in _check(value.get(key), sub, f"{at + '.' if at else ''}{key}")]


def _get(node: Any, *path: str) -> Any:
    for key in path:
        node = node.get(key) if isinstance(node, dict) else None
    return node


def _blank(value: Any) -> bool:
    return not isinstance(value, str) or not value.strip()


def _numbers_as_written(spec: Any) -> None:
    """A whole number among a gateway's models or clients is read as written, as Java's reader reads a scalar where a
    string stands: ``onBehalfOf: [7]`` is the client ``7``, ``[010]`` the client ``010``. A scalar this reader's
    YAML 1.1 takes for a boolean, a decimal or null (``yes``, ``1.50``, ``~``) stays refused, since Java's YAML 1.2
    reads it otherwise. Not every difference is caught: ``1e3`` is text here and ``1000.0`` to Java, and ``-0`` keeps
    its text here while Java reads ``0``. A Python pod refuses a gateway, so no admission reads these lists."""
    gateway = _get(spec, "gateway")
    for key in ("models", "onBehalfOf"):
        if isinstance(entries := _get(gateway, key), list):
            gateway[key] = [e.written if isinstance(e, _WrittenInt) else e for e in entries]


def _llm_problems(entries: list[dict[str, Any]] | None, at: str) -> list[str]:
    """Each entry whole and its id once in its list; a nearer level's same id replaces it, by design. A Bedrock
    one also names its Secret and a URL whose host names its Region: the pod could not call it otherwise."""
    problems: list[str] = []
    ids = set()
    for i, entry in enumerate(entries or ()):
        entry = entry or {}
        at_i, id = f"{at}[{i}]", entry.get("id")
        if _blank(id):
            problems.append(f"{at_i}.id is required")
        elif not LLM_ID.match(id):
            problems.append(f"{at_i}.id {id}: {LLM_ID_RULE}")
        elif id in ids:
            problems.append(f"{at_i}.id {id} is listed twice")
        ids.add(id)
        provider = entry.get("provider")
        if _blank(provider):
            problems.append(f"{at_i}.provider is required")
        elif provider not in PROVIDERS:
            problems.append(f"{at_i}.provider {provider} is not one of [{', '.join(PROVIDERS)}]")
        problems += [f"{at_i}.{key} is required" for key in ("url", "model") if _blank(entry.get(key))]
        if provider == "bedrock":
            if _blank(entry.get("secretRef")):
                problems.append(f"{at_i}.secretRef is required: a Bedrock model's access keys are in its Secret, "
                                "so it is defined on AIsolate, a space or an airlock")
            if not _blank(entry.get("url")) and bedrock.region(entry["url"]) is None:
                problems.append(f"{at_i}.url {bedrock.REGION_RULE}")
    return problems


def _client_problems(clients: list[str | None] | None) -> list[str]:
    """Java's ``Names.clientProblems``: matched exactly, so none blank, with a space, twice or ``*``."""
    named = [c for c in clients or () if not _blank(c)]
    problems = ["must not contain a blank client id"] if len(named) < len(clients or ()) else []
    problems += [f'"{c}" has a space in it' for c in dict.fromkeys(named) if re.search(r"\s", c)]
    problems += [f"lists {c} twice" for c in dict.fromkeys(named) if named.count(c) > 1]
    return problems + (["* is no wildcard: list each client id"] if "*" in named else [])


def _name_problems(noun: str, names: tuple[str | None, ...]) -> list[str]:
    """Java's ``Names.problems``, for a version's tools and handlers: none blank or with a space, which would never
    match, and none twice, which would run a handler twice. Blank and a space as Java tells them."""
    named = [n for n in names if isinstance(n, str) and n.strip(_JAVA_WHITESPACE)]
    problems = [f"must not contain a blank {noun}"] if len(named) < len(names) else []
    problems += [f'"{n}" has a space in it' for n in dict.fromkeys(named) if _JAVA_SPACE.search(n)]
    return problems + [f"lists {n} twice" for n in dict.fromkeys(named) if named.count(n) > 1]


def _role_problems(roles: list[str | None] | None) -> list[str]:
    """Java's ``Names.roleProblems``: matched exactly, so none blank, with a space, twice or ``*``."""
    named = [r for r in roles or () if not _blank(r)]
    problems = ["must not contain a blank role"] if len(named) < len(roles or ()) else []
    problems += [f'"{r}" has a space in it' for r in dict.fromkeys(named) if re.search(r"\s", r)]
    problems += [f"lists {r} twice" for r in dict.fromkeys(named) if named.count(r) > 1]
    return problems + (["* is no role: list each role; only callers take * for any"] if "*" in named else [])


def _email_problems(emails: list[str | None]) -> list[str]:
    """Java's ``Names.emailProblems``, for a draft's testers: none blank, with a space or without ``@``,
    and none twice, two entries being one e-mail when :func:`lower_ascii` folds them into one, as
    admission tells one tester from another. A repeat and a space are named by the folded entry."""
    written = [e for e in emails if isinstance(e, str) and e.strip(_JAVA_WHITESPACE)]
    folded = [lower_ascii(e) for e in written]
    problems = ["must not contain a blank e-mail"] if len(written) < len(emails) else []
    problems += [f'"{e}" has a space in it' for e in dict.fromkeys(folded) if _JAVA_SPACE.search(e)]
    problems += [f"lists {e} twice" for e in dict.fromkeys(folded) if folded.count(e) > 1]
    return problems + [f"{e} is no e-mail" for e in dict.fromkeys(written) if "@" not in e]


def _testers(spec: dict[str, Any], where: str, problems: list[str]) -> tuple[str, ...] | None:
    """``spec.draft.testers``; None only when ``spec`` has no ``draft`` at all (Java: ``validateDraft``).
    The key makes the draft, whatever stands under it: with nothing under it, or under its list, it
    is a draft written without its testers and refused. Read as a version that is no draft, it would
    answer everyone its airlock admits."""
    if "draft" not in spec:
        return None
    testers = _get(spec, "draft", "testers")
    if testers is None:
        problems.append(f"{where}: spec.draft.testers is required")
        return ()
    problems += [f"{where}: spec.draft.testers {p}" for p in _email_problems(testers)]
    return tuple(testers)


def _gateway(spec: dict[str, Any], tools: tuple[str, ...], handlers: Mapping[Stage, tuple[str, ...]],
             catalogue: set[str] | None, nowhere: str, where: str, problems: list[str]) -> Gateway | None:
    """``spec.gateway``; None only when ``spec`` has no ``gateway`` at all (Java: ``validateGateway``). The key makes
    the gateway, as it makes a draft: with nothing under it, or under its models, it is a gateway without its models,
    refused, never read as a chat version. A version is a chat version or a gateway, so each field of a chat version
    beside the block is told: one written is a field even blank, as the resource's rule tells it, and an empty list is
    none, the backend writes one on every version. A gateway is never a draft: a tester is an e-mail, which an
    identity a client names does not have.

    ``catalogue``: the model ids its airlock sees, None when its space is unknown, which is told already;
    ``nowhere``: the end of the line for a model not among them."""
    if "gateway" not in spec:
        return None
    fields = {"llm": spec.get("llm") is not None, "prompt": spec.get("prompt") is not None, "tools": bool(tools),
              "preLLM": bool(handlers[Stage.CONTEXT_PREPARATOR] or handlers[Stage.CONVERSATION_MEMORY]),
              "postLLM": bool(handlers[Stage.ANSWER_VERIFIER]), "jar": spec.get("jar") is not None}
    problems += [f"{where}: spec.gateway with spec.{field}: a version is a chat version or a gateway"
                 for field, written in fields.items() if written]
    if "draft" in spec:
        problems.append(f"{where}: spec.gateway with spec.draft: a gateway is never a draft")
    models = _get(spec, "gateway", "models") or []
    if not models:
        problems.append(f"{where}: spec.gateway.models needs at least one model")
    seen: set[str] = set()
    repeated: dict[str, None] = {}
    for i, model in enumerate(models):
        if not isinstance(model, str):
            # A null entry, which Java's reader refuses and the schema check lets through
            problems.append(f"{where}: spec.gateway.models[{i}] must be a string")
        elif model in seen:
            repeated[model] = None  # told once, however many times, and never looked up again
        else:
            seen.add(model)
            # fullmatch: Java's matches() takes the whole id, where $ would also take one ending in a line break
            if not LLM_ID.fullmatch(model):
                problems.append(f"{where}: spec.gateway.models {model}: {LLM_ID_RULE}")
            elif catalogue is not None and model not in catalogue:
                problems.append(f"{where}: spec.gateway.models {model} {nowhere}")
    problems += [f"{where}: spec.gateway.models {model} is listed twice" for model in repeated]
    on_behalf_of = _get(spec, "gateway", "onBehalfOf") or []
    problems += [f"{where}: spec.gateway.onBehalfOf {p}" for p in _client_problems(on_behalf_of)]
    return Gateway(tuple(models), tuple(on_behalf_of))


def _blank_as_java(value: Any) -> bool:
    """Blank as Java's ``String.isBlank`` tells it, which a no-break space is not: an id Java refuses by its rule must
    be refused here by the same sentence, never as missing."""
    return not isinstance(value, str) or not value.strip(_JAVA_WHITESPACE)


def _tool_server_problems(entries: list[dict[str, Any] | None] | None) -> list[str]:
    """Java's ``ConnectorRules.toolServerProblems``, in its words, each after the loader's ``spec.``: each entry in order,
    id, url, audience, clientId. ``secretRef`` is not required here: the backend sets it in the airlock's form, and the
    controller requires it for the tool server a connector names. None of these sentences echoes an address, since one
    can carry a password."""
    problems: list[str] = []
    ids: set[str] = set()
    for i, entry in enumerate(entries or ()):
        at = f"toolServers[{i}]"
        if entry is None:
            # A dash with nothing after it, which Java's reader refuses and the schema check lets through
            problems.append(f"{at} must be an object")
            continue
        id, url, client_id = entry.get("id"), entry.get("url"), entry.get("clientId")
        if _blank_as_java(id):
            problems.append(f"{at}.id is required")
        elif not DATA_SOURCE_ID.fullmatch(id):
            problems.append(f"{at}.id {id}: {DATA_SOURCE_ID_RULE}")
        elif id in ids:
            problems.append(f"{at}.id {id} is listed twice")
        else:
            ids.add(id)
        if _blank_as_java(url):
            problems.append(f"{at}.url is required")
        elif any(c in url for c in "@?#"):
            problems.append(f"{at}.url must hold no user, no query and no fragment")
        elif not _address_allowed(url):
            problems.append(f"{at}.url must be https, or http for a service inside the cluster")
        if _blank_as_java(entry.get("audience")):
            problems.append(f"{at}.audience is required")
        if client_id is not None and (_blank_as_java(client_id) or _JAVA_SPACE.search(client_id)):
            problems.append(f"{at}.clientId must be a client id without spaces; leave it out for AIsolate's own")
    return problems


def _address_allowed(url: str) -> bool:
    """The address rule: the pattern whole, and with http a host inside the cluster."""
    address = ADDRESS.fullmatch(url)
    if address is None:
        return False
    if address[1] == "https":
        return True
    host = lower_ascii(address[2])
    return host.endswith((".svc", ".cluster.local"))


def _connector(spec: dict[str, Any], tools: tuple[str, ...], handlers: Mapping[Stage, tuple[str, ...]],
               tool_server_ids: set[str], where: str, problems: list[str]) -> Connector | None:
    """``spec.connector``; None only when ``spec`` has no ``connector`` at all (Java: ``ConnectorRules
    .connectorProblems``). The key makes the connector, as it makes a gateway: with nothing under it, a tilde included,
    it is a connector that names no tool server, refused, never read as a chat version. A connector has no model,
    prompt, stage or code, is never a draft and is no gateway, so each of those fields beside the block is told: one
    written is a field even blank, an empty list is none (the backend writes one on every version), and ``draft`` and
    ``gateway`` are told by their key, as Java's reader takes either with nothing under it for a block. Its tools are its
    tool server's, so every distinct name with ``/``, which would be borrowed, is told whatever its form.

    ``tool_server_ids``: its airlock's; the airlock is known here, the loop having stopped at one it is not."""
    if "connector" not in spec:
        return None
    tool_server = _get(spec, "connector", "toolServer")
    if _blank_as_java(tool_server):
        problems.append(f"{where}: spec.connector.toolServer is required")
    elif tool_server not in tool_server_ids:
        problems.append(f"{where}: spec.connector.toolServer {tool_server} is no tool server of this airlock")
    fields = {"llm": spec.get("llm") is not None, "llms": bool(spec.get("llms")),
              "prompt": spec.get("prompt") is not None,
              "preLLM": bool(handlers[Stage.CONTEXT_PREPARATOR] or handlers[Stage.CONVERSATION_MEMORY]),
              "postLLM": bool(handlers[Stage.ANSWER_VERIFIER]), "jar": spec.get("jar") is not None,
              "draft": "draft" in spec, "gateway": "gateway" in spec}
    problems += [f"{where}: spec.connector: a connector has no {field}" for field, written in fields.items() if written]
    if not tools:
        problems.append(f"{where}: spec.tools: a connector lists at least one tool")
    problems += [f"{where}: spec.tools: {t} is a borrowed tool: a connector borrows nothing"
                 for t in dict.fromkeys(t for t in tools if BorrowedTool.is_borrowed(t))]
    return Connector(tool_server)


def _lending_problems(lending: dict[str, Any] | None, airlock: str) -> list[str]:
    """Java's ``validateLending``: the block alone, as written. What it names that does not hold now (a version that
    cannot lend, a tool it lacks, an airlock not in its space) is the controller's to tell, and lends nothing or less.
    An airlock stands in one entry, whatever the spaces, so what it is lent never depends on which entry is read."""
    if lending is None:
        return []
    version, to = lending.get("version"), lending.get("to") or []
    problems = []
    if _blank_as_java(version):
        if to:
            problems.append("spec.lending.version is required")
    elif not VERSION_LABEL.fullmatch(version):
        problems.append(f"spec.lending.version {version}: {VERSION_RULE}")
    seen: set[str] = set()
    repeated: dict[str, None] = {}
    for i, entry in enumerate(to):
        at = f"spec.lending.to[{i}]"
        space, borrower = _get(entry, "space"), _get(entry, "airlock")
        if _blank_as_java(space):
            problems.append(f"{at}.space is required")
        elif not SLUG.fullmatch(space):
            problems.append(f"{at}.space {space}: {SLUG_RULE}")
        if _blank_as_java(borrower):
            problems.append(f"{at}.airlock is required")
        else:
            if not SLUG.fullmatch(borrower):
                problems.append(f"{at}.airlock {borrower}: {SLUG_RULE}")
            elif borrower == airlock:
                problems.append(f"{at}.airlock {borrower} is this airlock: an airlock cannot lend to itself")
            if borrower in seen:
                repeated[borrower] = None  # told once, however many times
            seen.add(borrower)
        problems += _lent_tool_problems(_get(entry, "tools") or [], f"{at}.tools")
    return problems + [f"spec.lending.to lists {listed} twice" for listed in repeated]


def _lent_tool_problems(tools: list[str | None], at: str) -> list[str]:
    """At least one, held to the names every version's tools are held to; a tool with ``/`` is a borrowed one, never
    lent onward, and ``*`` is no wildcard, since it would lend tools nobody named."""
    if not tools:
        return [f"{at} needs at least one tool"]
    problems = [f"{at} {p}" for p in _name_problems("name", tuple(tools))]
    named = [t for t in tools if isinstance(t, str)]
    problems += [f"{at} {t} is a borrowed tool: no tool is lent onward" for t in dict.fromkeys(named) if "/" in t]
    return problems + ([f"{at} * is no wildcard: list each tool"] if "*" in named else [])


def _own_tools(tools: tuple[str, ...]) -> tuple[str, ...]:
    """A version's tools without the borrowed names, in order: the tools of its own code."""
    return tuple(t for t in tools if not BorrowedTool.is_borrowed(t))


def _borrowed_tool_problems(tools: tuple[str | None, ...]) -> list[str]:
    """Java's ``BorrowedTool.problems``: the names that hold ``/`` and are no borrowed tool, each once, in list order. A
    name with ``/`` is never the code's, so one :meth:`BorrowedTool.parse` refuses would name nothing at all."""
    refused = [t for t in tools if BorrowedTool.is_borrowed(t) and BorrowedTool.parse(t) is None]
    return [f"{t} is no borrowed tool: write it as <airlock>/<tool>" for t in dict.fromkeys(refused)]


def _lending(block: dict[str, Any] | None) -> Lending | None:
    """``spec.lending`` as written; None when absent or with nothing under it, as Java reads it."""
    if block is None:
        return None
    return Lending(block.get("version"), tuple(
        Borrower(_get(entry, "space"), _get(entry, "airlock"), tuple(_get(entry, "tools") or ()))
        for entry in block.get("to") or ()))


def _resolve(documents: dict[str, dict[str, Any]], file_of: dict[str, str], problems: list[str]) -> dict[str, Version]:
    """The references the pods must not serve without, and every version resolved."""
    spaces, airlocks = documents["Space"], documents["Airlock"]
    global_spec = _get(documents["Global"].get(GLOBAL), "spec") or {}  # none reads as empty
    for name, space in spaces.items():
        problems += [f"{file_of[f'Space/{name}']}: Space {name}: spec.access.roles {p}"
                     for p in _role_problems(_get(space, "spec", "access", "roles"))]
    for name, airlock in airlocks.items():
        where = f"{file_of[f'Airlock/{name}']}: Airlock {name}"
        spec = airlock.get("spec") or {}
        space_id = spec.get("space")
        if not space_id:
            problems.append(f"{where}: spec.space is required")
        elif space_id not in spaces:
            problems.append(f"{where}: spec.space {space_id} is no Space")
        if not _get(spec, "access", "callers"):
            problems.append(f"{where}: spec.access.callers needs at least one caller")
        problems += [f"{where}: spec.access.roles {p}" for p in _role_problems(_get(spec, "access", "roles"))]
        problems += [f"{where}: spec.access.clients {p}" for p in _client_problems(_get(spec, "access", "clients"))]
        problems += [f"{where}: spec.access.toolCallers {p}"
                     for p in _client_problems(_get(spec, "access", "toolCallers"))]
        days = _get(spec, "conversations", "retentionDays")
        if days is not None and days < 1:
            problems.append(f"{where}: spec.conversations.retentionDays must be at least 1")
        problems += [f"{where}: {p}" for p in _lending_problems(spec.get("lending"), name)]
        problems += [f"{where}: spec.{p}" for p in _tool_server_problems(spec.get("toolServers"))]
    versions = {}
    for name, version in documents["AirlockVersion"].items():
        where = f"{file_of[f'AirlockVersion/{name}']}: AirlockVersion {name}"
        spec = version.get("spec") or {}
        airlock_id, label = spec.get("airlock"), spec.get("version")
        airlock = airlocks.get(airlock_id)
        if airlock is None:
            problems.append(f"{where}: spec.airlock is required" if _blank(airlock_id)
                            else f"{where}: spec.airlock {airlock_id} is no Airlock")
            continue
        if _blank(label) or name != f"{airlock_id}-{label}":
            problems.append(f"{where}: metadata.name must be {airlock_id}-{label}")
        airlock_spec = airlock.get("spec") or {}
        space_id = airlock_spec.get("space")
        space = spaces.get(space_id) or {}
        prompt, llm = spec.get("prompt"), spec.get("llm")
        # The key makes the connector, decided first: a version with a gateway block too is judged as a connector alone
        connector_key = "connector" in spec
        chat = not connector_key and "gateway" not in spec
        # A chat version names its prompt and its llm; a gateway and a connector neither (Java: validateVersion)
        if chat and _blank(prompt):
            problems.append(f"{where}: spec.prompt is required")
        testers = _testers(spec, where, problems)
        tools = tuple(spec.get("tools") or ())
        handlers = {
            Stage.CONTEXT_PREPARATOR: tuple(_get(spec, "preLLM", "contextPreparator", "handlers") or ()),
            Stage.CONVERSATION_MEMORY: tuple(_get(spec, "preLLM", "conversationMemory", "handlers") or ()),
            Stage.ANSWER_VERIFIER: tuple(_get(spec, "postLLM", "answerVerifier", "handlers") or ()),
        }
        # Every version's names, a gateway's too: a name with a space never matches, a handler listed twice runs twice
        for at, names in (("spec.preLLM.contextPreparator.handlers", handlers[Stage.CONTEXT_PREPARATOR]),
                          ("spec.preLLM.conversationMemory.handlers", handlers[Stage.CONVERSATION_MEMORY]),
                          ("spec.tools", tools),
                          ("spec.postLLM.answerVerifier.handlers", handlers[Stage.ANSWER_VERIFIER])):
            problems += [f"{where}: {at} {p}" for p in _name_problems("name", names)]
        # A connector borrows nothing: its own rule tells every name with a slash, whatever its form
        if not connector_key:
            problems += [f"{where}: spec.tools {p}" for p in _borrowed_tool_problems(tools)]
        levels = (global_spec, _get(space, "spec") or {}, airlock_spec, spec)
        llms = {e["id"]: Llm(e["id"], e.get("provider"), e.get("url"), e.get("model"), e.get("secretRef"))
                for level in levels for e in level.get("llms") or () if e and not _blank(e.get("id"))}
        nowhere = f"is no model of it, of Airlock {airlock_id}, of Space {space_id} or of AIsolate"
        tool_servers = tuple(ToolServer(e.get("id"), e.get("url"), e.get("audience"), e.get("clientId"),
                                        e.get("secretRef")) for e in airlock_spec.get("toolServers") or () if e)
        # A connector and a gateway run no code and have no main LLM: each one's own rule replaces the code's and the
        # main LLM's, and a connector's the gateway's
        connector = _connector(spec, tools, handlers, {s.id for s in tool_servers}, where, problems)
        gateway = None if connector_key else _gateway(
            spec, tools, handlers, set(llms) if space_id in spaces else None, nowhere, where, problems)
        code = None
        if chat:
            # Its own tools and its handlers are the code's; a borrowed tool is the lending airlock's, so a version
            # without code may list one (Java: validateCode)
            own = _own_tools(tools)
            jar = spec.get("jar")
            if jar is None:
                if own or any(handlers.values()):
                    problems.append(f"{where}: lists tools or handlers but has no jar")
            else:
                if not jar.get("digest"):
                    problems.append(f"{where}: spec.jar.digest is required")
                code = Code(jar.get("digest") or "", tuple(jar.get("tools") or ()), jar.get("language") or "java")
                missing = [t for t in own if t not in code.tools]
                if missing:
                    problems.append(f"{where}: spec.tools {', '.join(missing)} not in the code")
            if _blank(llm):
                problems.append(f"{where}: spec.llm is required")
            elif llm not in llms:
                problems.append(f"{where}: llm {llm} {nowhere}")
        data_sources = {ds.get("id") or "": DataSource(ds.get("id"), ds.get("url"), ds.get("secretRef"))
                        for level in levels[:3] for ds in level.get("dataSources") or () if ds}
        roles = list(_get(space, "spec", "access", "roles") or ()) + list(_get(airlock_spec, "access", "roles") or ())
        access = Access(tuple(dict.fromkeys(roles)), tuple(_get(airlock_spec, "access", "callers") or ()),
                        tuple(_get(airlock_spec, "access", "clients") or ()),
                        tuple(_get(airlock_spec, "access", "toolCallers") or ()))
        versions[name] = Version(
            name, space_id, airlock_id, label, spec.get("description"), prompt or "", tools, handlers, llm or "",
            tuple(llms[k] for k in sorted(llms)), tuple(data_sources[k] for k in sorted(data_sources)), access, code,
            # Off unless said: true alone keeps, never a value Python would merely take for true.
            _get(airlock_spec, "conversations", "keep") is True,
            testers, gateway, _lending(airlock_spec.get("lending")), connector, tool_servers,
        )
    return versions
