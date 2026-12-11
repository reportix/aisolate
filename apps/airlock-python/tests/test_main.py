import dataclasses
import json
import os
import signal
import socket
import subprocess
import sys
import time
from pathlib import Path

import httpx2
import pytest
from aisolate import Stage
from aisolate_runtime import borrowed, config, lent
from aisolate_runtime.config import BorrowedTool
from conftest import read_case
from support import FakeLenders

from aisolate_airlock import __main__ as pod, lending
from aisolate_airlock.__main__ import door_limit, main, seconds, size, version_of
from aisolate_airlock.exchange import Airlock


@pytest.mark.parametrize(("text", "expected"), [("8m", 480), ("90s", 90), ("500ms", 0.5), ("1h", 3600),
                                                ("PT8M", 480), ("PT1M30S", 90), ("1500", 1.5)])
def test_given_spring_duration_when_read_then_seconds(text, expected):
    # Act
    read = seconds(text)

    # Assert
    assert read == expected


@pytest.mark.parametrize(("text", "expected"), [("64MB", 64 << 20), ("1KB", 1024), ("100", 100), ("2gb", 2 << 30)])
def test_given_spring_data_size_when_read_then_bytes(text, expected):
    # Act
    read = size(text)

    # Assert
    assert read == expected


def _served(testers: tuple[str, ...] | None = None, keeps_conversations: bool = False) -> config.Version:
    return config.Version(
        name="hr-v1", space="acme", airlock="hr", label="v1", description=None, prompt="Answer HR questions.",
        tools=("read_my_records",), handlers={Stage.CONTEXT_PREPARATOR: ("Docs",), Stage.CONVERSATION_MEMORY: (),
                                              Stage.ANSWER_VERIFIER: ("Check",)},
        llm="granite", llms=(config.Llm("granite", "ollama", "http://ollama:11434", "granite4.1:8b"),
                             config.Llm("nomic", "ollama", "http://ollama:11434", "nomic-embed-text")),
        data_sources=(config.DataSource("hr", "jdbc:postgresql://db/hr", "s"),),
        access=config.Access(("employee",), ("acme-chat",), ("knime",)),
        code=config.Code("sha256:" + "0" * 64, ("read_my_records",), "python"), testers=testers,
        keeps_conversations=keeps_conversations)


def test_given_served_version_when_mapped_then_the_airlock_definition_of_java():
    # Arrange
    configuration = config.Configuration("7b2280eab4b5", {"hr-v1": _served()})

    # Act
    airlock = version_of(configuration, "hr", "v1")

    # Assert
    assert (airlock.space, airlock.id, airlock.version, airlock.revision, airlock.model) == (
        "acme", "hr", "v1", "7b2280eab4b5", "ollama")
    assert (airlock.context_preparators, airlock.memories, airlock.verifiers) == (("Docs",), (), ("Check",))
    assert (airlock.data_sources, airlock.roles, airlock.callers, airlock.clients) == (
        ("hr",), ("employee",), ("acme-chat",), ("knime",))
    assert airlock.pin == {"airlock": "hr", "version": "v1", "revision": "7b2280eab4b5"}


@pytest.mark.parametrize("keeps", [True, False], ids=["keeps", "keeps-none"])
def test_given_an_airlock_that_keeps_conversations_or_none_when_mapped_then_the_airlock_says_so(keeps):
    # Arrange
    configuration = config.Configuration("7b2280eab4b5", {"hr-v1": _served(keeps_conversations=keeps)})

    # Act
    airlock = version_of(configuration, "hr", "v1")

    # Assert
    assert airlock.keeps_conversations is keeps


def test_given_an_airlock_built_without_the_setting_when_read_then_it_keeps_no_conversations():
    # Arrange / Act
    airlock = Airlock(space="acme", id="hr", version="v1", revision="7b2280eab4b5", model="ollama", roles=("employee",),
                      callers=("acme-chat",), tools=(), data_sources=(), system_prompt="Answer HR questions.",
                      testers=None)

    # Assert: off unless said
    assert airlock.keeps_conversations is False


@pytest.mark.parametrize("testers", [None, ("eric@example.com", "nora@example.com"), ()],
                         ids=["no draft", "a draft", "a draft nobody can ask"])
def test_given_served_version_when_mapped_then_the_airlock_carries_its_testers(testers):
    # Arrange
    configuration = config.Configuration("7b2280eab4b5", {"hr-v1": _served(testers)})

    # Act
    airlock = version_of(configuration, "hr", "v1")

    # Assert: none stays none, a version that is no draft, never a draft without testers
    assert airlock.testers == testers
    assert (airlock.testers is None) == (testers is None)


def test_given_airlock_when_made_without_testers_then_refused():
    # Arrange: a default would read a forgotten list as a version that is no draft, open to everyone its airlock admits
    [testers] = [field for field in dataclasses.fields(Airlock) if field.name == "testers"]

    # Act / Assert
    assert testers.default is dataclasses.MISSING and testers.default_factory is dataclasses.MISSING


@pytest.mark.parametrize(("airlock", "label"), [("sales", "v1"), ("hr", "v2")], ids=["airlock", "version"])
def test_given_unserved_version_when_mapped_then_refused_naming_it(airlock, label):
    # Arrange
    configuration = config.Configuration("7b2280eab4b5", {"hr-v1": _served()})

    # Act / Assert
    with pytest.raises(ValueError, match=f"^AISOLATE_AIRLOCK {airlock} with AISOLATE_VERSION {label} is no served version$"):
        version_of(configuration, airlock, label)


def test_given_a_gateway_version_when_the_pod_starts_then_it_exits_1(tmp_path: Path) -> None:
    # Arrange: the shared case's gateway as the version this pod serves, and none of the pod's other variables
    cases = read_case("documents", "gateway.json")
    [gateway] = [case for case in cases["cases"] if case["id"] == "two-models-and-a-client"]
    for name, text in cases["base"].items():
        (tmp_path / name).write_text(text + gateway["fragment"] if name == cases["version"] else text)
    env = {k: v for k, v in os.environ.items() if not k.startswith(("AISOLATE_", "MANAGEMENT_", "SPRING_"))}
    env |= {"AISOLATE_CONFIG_DIR": str(tmp_path), "AISOLATE_AIRLOCK": "llm-gateway", "AISOLATE_VERSION": "v1"}

    # Act
    ran = subprocess.run([sys.executable, "-m", "aisolate_airlock"], env=env, capture_output=True, text=True,
                         timeout=120)

    # Assert: refused by name, as any other start problem, never served as a chat version without a model
    assert ran.returncode == 1
    assert ("ERROR aisolate_airlock: the airlock cannot start: AISOLATE_VERSION names a gateway, which runs on the "
            "Java airlock's image") in ran.stdout


def test_given_a_connector_version_when_the_pod_starts_then_it_exits_1(tmp_path: Path) -> None:
    # Arrange: the shared case's connector as the version this pod serves, and none of the pod's other variables
    cases = read_case("documents", "connector.json")
    [connector] = [case for case in cases["cases"] if case["id"] == "connector-of-archive"]
    for name, text in cases["base"].items():
        (tmp_path / name).write_text(text + connector["fragment"] if name == cases["version"] else text)
    env = {k: v for k, v in os.environ.items() if not k.startswith(("AISOLATE_", "MANAGEMENT_", "SPRING_"))}
    env |= {"AISOLATE_CONFIG_DIR": str(tmp_path), "AISOLATE_AIRLOCK": "archive", "AISOLATE_VERSION": "v1"}

    # Act
    ran = subprocess.run([sys.executable, "-m", "aisolate_airlock"], env=env, capture_output=True, text=True,
                         timeout=120, check=False)

    # Assert: refused by name, as a gateway is, never served as a chat version without a model
    assert ran.returncode == 1
    assert ("ERROR aisolate_airlock: the airlock cannot start: AISOLATE_VERSION names a connector, which runs on the "
            "Java airlock's image") in ran.stdout


def test_given_a_version_that_borrows_when_mapped_then_its_tools_are_its_own_alone(
        borrowing: config.Configuration) -> None:
    # Arrange: hr's v1 lists a tool of its own code and one hr-contracts lends it (conftest)

    # Act
    airlock = version_of(borrowing, "hr", "v1")

    # Assert: the borrowed name is hr-contracts' tool, never one the pod takes for its own
    assert airlock.tools == ("read_records",)


def test_given_a_version_that_borrows_when_mapped_then_it_carries_the_tools_others_lend_it(
        borrowing: config.Configuration) -> None:
    # Arrange: hr's v1 lists a tool of its own code and one hr-contracts lends it (conftest)

    # Act
    airlock = version_of(borrowing, "hr", "v1")

    # Assert: what its exchanges offer once its lending airlock lists it, by the lending airlock and its tool
    assert airlock.borrowed == (BorrowedTool("hr-contracts", "read_headcount"),)


@pytest.mark.parametrize("tool_callers", [(), ("agents", "knime")], ids=["none", "two"])
def test_given_served_version_when_mapped_then_the_airlock_carries_its_tool_callers(tool_callers):
    # Arrange: knime is one of the airlock's machine clients too; each list is read on its own
    access = config.Access(("employee",), ("acme-chat",), ("knime",), tool_callers)
    configuration = config.Configuration("7b2280eab4b5", {"hr-v1": dataclasses.replace(_served(), access=access)})

    # Act
    airlock = version_of(configuration, "hr", "v1")

    # Assert
    assert (airlock.tool_callers, airlock.clients) == (tool_callers, ("knime",))


@pytest.mark.parametrize(("env", "named", "share"), [
    pytest.param({}, 30, 30, id="the defaults, as Java's"),
    pytest.param({"AISOLATE_TOOLS_CALLS_PER_MINUTE": "12", "AISOLATE_TOOLS_PODS": "4"}, 12, 3, id="rendered"),
    pytest.param({"AISOLATE_TOOLS_CALLS_PER_MINUTE": "", "AISOLATE_TOOLS_PODS": ""}, 30, 30, id="empty"),
])
def test_given_the_tools_settings_when_read_then_the_door_limits_each_person_to_the_pods_share(env, named, share):
    # Arrange: platform.tools.callsPerMinute, and the Deployment's replicas

    # Act
    limit = door_limit(env)

    # Assert: the refusal names the install's figure, each pod admits its share of it
    assert (limit.calls_per_minute, limit.share) == (named, share)


@pytest.mark.parametrize("env", [{"AISOLATE_TOOLS_CALLS_PER_MINUTE": "0"}, {"AISOLATE_TOOLS_PODS": "0"},
                                 {"AISOLATE_TOOLS_CALLS_PER_MINUTE": "thirty"}], ids=["no call", "no pod", "no number"])
def test_given_tools_settings_no_install_renders_when_read_then_the_start_is_refused(env):
    # Arrange, Act, Assert: main makes the error its one log line and exits 1
    with pytest.raises(ValueError):
        door_limit(env)


def _started(monkeypatch, documents: Path, **env: str) -> dict:
    """What the pod's start hands its servers, served by nothing: the API's port, the other servers by port, the
    options it serves them with, the door limit each ASGI callable was made with, and the agent the API answers with.
    ``documents`` holds hr's v1, a chat version (conftest's ``borrowing``)."""
    started: dict = {"limits": []}

    def run(api, port, management, others=None, **options):
        started.update(port=port, others=others, options=options)

    def create_app(airlock, agent, *args, limit=None, **kwargs):
        started["limits"].append(limit)
        started["agent"] = agent
        return real_create_app(airlock, agent, *args, limit=limit, **kwargs)

    def create_lending_app(airlock, tool_server, verifier, audit_log, settings, limit, directory):
        started["limits"].append(limit)
        return real_create_lending_app(airlock, tool_server, verifier, audit_log, settings, limit, directory)

    real_create_app, real_create_lending_app = pod.create_app, lending.create_lending_app
    monkeypatch.setattr(pod.server, "run", run)
    monkeypatch.setattr(pod, "create_app", create_app)
    monkeypatch.setattr(lending, "create_lending_app", create_lending_app)
    # The test run's own tracer provider and metric exposition stay as they are
    monkeypatch.setattr(pod.telemetry, "setup", lambda name: None)
    monkeypatch.setattr(pod.prometheus_client, "disable_created_metrics", lambda: None)
    # Read from the process's environment, as the Java pod reads Spring's
    monkeypatch.setenv("AISOLATE_ISSUER_URI", "http://idp/realms/acme")
    main({"AISOLATE_CONFIG_DIR": str(documents), "AISOLATE_AIRLOCK": "hr", "AISOLATE_VERSION": "v1",
          "AISOLATE_LLM": "granite", "AISOLATE_LLM_0_ID": "granite", "AISOLATE_LLM_0_PROVIDER": "ollama",
          "AISOLATE_LLM_0_URL": "http://ollama:11434", "AISOLATE_LLM_0_MODEL": "granite4.1:8b", **env})
    return started


@pytest.mark.anyio
async def test_given_a_lending_directory_when_started_then_the_entry_is_served_on_8082(borrowing, tmp_path,
                                                                                      monkeypatch):
    # Arrange: the version lends to workforce-cost, whose secret is the case file's
    case = read_case("lending", "lent-file.json")
    directory = tmp_path / "lending"
    directory.mkdir()
    (directory / lent.FILE).write_text(case["file"], encoding="utf-8")
    secret = case["secrets"]["workforce-cost"]

    # Act
    started = _started(monkeypatch, tmp_path, AISOLATE_LENDING_DIR=str(directory))

    # Assert: a third server on 8082, the entry of that directory's lendings, answering as the entry: the challenge
    # to a proven request without a token, its 404 to an unknown secret; one limit for the door and the entry
    assert (started["port"], sorted(started["others"])) == (8080, [8082])
    async with httpx2.AsyncClient(transport=httpx2.ASGITransport(app=started["others"][8082]),
                                  base_url="http://airlock") as entry:
        proven = await entry.post("/lending/mcp", headers={"AIsolate-Lending": secret})
        unknown = await entry.post("/lending/mcp", headers={"AIsolate-Lending": secret[:-1] + "x"})
    assert proven.status_code == 401
    assert proven.headers["www-authenticate"] == (
        'Bearer resource_metadata="http://localhost:8080/.well-known/oauth-protected-resource"')
    assert (unknown.status_code, unknown.content) == (404, b'{"status":404,"title":"Not Found"}')
    [door, entry_limit] = started["limits"]
    assert door is entry_limit is not None
    assert started["options"] == {"server_header": False}


@pytest.mark.parametrize("directory", [None, "", "   "], ids=["unset", "empty", "blank"])
def test_given_no_lending_directory_when_started_then_no_server_but_the_two(borrowing, tmp_path, monkeypatch,
                                                                           directory):
    # Arrange
    env = {} if directory is None else {"AISOLATE_LENDING_DIR": directory}

    # Act
    started = _started(monkeypatch, tmp_path, **env)

    # Assert: the API and the management port, as before the lending entry; its exchanges borrow nothing
    assert started["port"] == 8080
    assert not started["others"]
    assert len(started["limits"]) == 1
    assert started["options"] == {"server_header": False}
    assert started["agent"].lenders.borrowed() == borrowed.NOTHING


def test_given_a_lending_directory_when_started_then_its_exchanges_borrow_what_its_borrowed_json_lends(
        borrowing, tmp_path, monkeypatch):
    # Arrange: the controller's lending directory, hr-contracts lending hr's v1 read_headcount
    directory = tmp_path / "lending"
    directory.mkdir()
    (directory / borrowed.FILE).write_text(borrowed_json(FakeLenders.HR_CONTRACTS), encoding="utf-8")

    # Act
    started = _started(monkeypatch, tmp_path, AISOLATE_LENDING_DIR=str(directory))

    # Assert: the file of that directory, read when an exchange asks for it
    assert started["agent"].lenders.borrowed() == borrowed.Borrowed((FakeLenders.HR_CONTRACTS,))


def borrowed_json(*lendings: borrowed.Entry) -> str:
    """borrowed.json as the controller writes it for these lendings."""
    return json.dumps({"from": [{"space": e.space, "airlock": e.airlock, "version": e.version, "kind": e.kind,
                                 "url": e.url, "secret": e.secret, "tools": list(e.tools)} for e in lendings]})


# The pod's own start in a process of its own, as its image runs it, its three ports moved to the free ones given:
# 8080 to argv[1], the lending port to argv[2], 9464 to argv[3]. Nothing else of the start changes.
_STARTED_POD = """
import sys
from aisolate_runtime import server
from aisolate_airlock import __main__ as pod

api_port, lending_port, management_port = (int(port) for port in sys.argv[1:4])
serve = server.run

def on_free_ports(api, port, management, others=None, **options):
    serve(api, api_port, management, {lending_port: entry for entry in (others or {}).values()}, **options)

server.MANAGEMENT_PORT = management_port
server.run = on_free_ports
pod.main()
"""


def _raw(port: int, request: bytes) -> tuple[int, dict[str, str], bytes]:
    """One request over a socket of its own, as written; the answer's status, its headers by lowercase name and its
    body."""
    with socket.create_connection(("127.0.0.1", port), timeout=10) as s:
        s.sendall(request)
        answer = b""
        while chunk := s.recv(65536):
            answer += chunk
    head, _, body = answer.partition(b"\r\n\r\n")
    status, *fields = head.decode("latin-1").split("\r\n")
    headers = {name.strip().lower(): value.strip() for name, _, value in (field.partition(":") for field in fields)}
    return int(status.split(" ")[1]), headers, body


def _free_ports(count: int) -> list[int]:
    """Ports nothing listens on, each a different one: every socket stays bound until all are, so the system cannot
    hand one port out twice."""
    sockets = [socket.socket() for _ in range(count)]
    try:
        for s in sockets:
            s.bind(("127.0.0.1", 0))
        return [s.getsockname()[1] for s in sockets]
    finally:
        for s in sockets:
            s.close()


def _until_listening(port: int, process: subprocess.Popen, seconds: float = 60.0) -> bool:
    """Whether something listens on the port within ``seconds``: False as soon as the process has exited, so a pod
    that dies at its start fails the test at once, not after a minute per port."""
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline and process.poll() is None:
        try:
            socket.create_connection(("127.0.0.1", port), timeout=1).close()
            return True
        except OSError:
            time.sleep(0.05)
    return False


def test_given_the_pod_started_when_the_lending_path_is_asked_on_either_port_then_framing_alone(borrowing, tmp_path):
    # Arrange: the pod as its image starts it, with a lending directory; its documents are hr's v1 (conftest)
    case = read_case("lending", "lent-file.json")
    directory = tmp_path / "lending"
    directory.mkdir()
    (directory / lent.FILE).write_text(case["file"], encoding="utf-8")
    env = {k: v for k, v in os.environ.items() if not k.startswith(("AISOLATE_", "MANAGEMENT_", "SPRING_"))}
    env |= {"AISOLATE_CONFIG_DIR": str(tmp_path), "AISOLATE_AIRLOCK": "hr", "AISOLATE_VERSION": "v1",
            "AISOLATE_LLM": "granite", "AISOLATE_LLM_0_ID": "granite", "AISOLATE_LLM_0_PROVIDER": "ollama",
            "AISOLATE_LLM_0_URL": "http://ollama:11434", "AISOLATE_LLM_0_MODEL": "granite4.1:8b",
            "AISOLATE_ISSUER_URI": "http://idp/realms/acme", "AISOLATE_LENDING_DIR": str(directory)}
    ports = _free_ports(3)
    api, lending_port, management = ports
    started = subprocess.Popen([sys.executable, "-c", _STARTED_POD, *map(str, ports)], env=env,
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT)

    def asked(secret: str) -> bytes:
        return (b"POST /lending/mcp HTTP/1.1\r\nHost: airlock\r\nConnection: close\r\n"
                b"Content-Type: application/json\r\nAIsolate-Lending: " + secret.encode() + b"\r\n"
                b"Content-Length: 0\r\n\r\n")

    try:
        if not (_until_listening(lending_port, started) and _until_listening(api, started)):
            started.kill()
            pytest.fail(f"the pod did not start; its output:\n{started.communicate()[0].decode(errors='replace')}")

        # Act: the lending path on the chat port with the right secret; the lending port with a secret no entry holds,
        # 'lending conformance secret no. 3'
        answers = [_raw(api, asked(case["secrets"]["workforce-cost"])),
                   _raw(lending_port, asked("bGVuZGluZyBjb25mb3JtYW5jZSBzZWNyZXQgbm8uIDM"))]
    finally:
        started.send_signal(signal.SIGTERM)
        try:
            started.wait(timeout=30)
        except subprocess.TimeoutExpired:
            # Never left running: killed, and the test fails on the SIGTERM it did not obey
            started.kill()
            started.wait()
            raise

    # Assert: the lending port's 404 on both, its type, its length and the server's framing alone, no server header
    for status, headers, body in answers:
        assert (status, body) == (404, b'{"status":404,"title":"Not Found"}')
        assert set(headers) == {"content-type", "content-length", "date", "connection"}
        assert headers["content-type"] == "application/problem+json"
