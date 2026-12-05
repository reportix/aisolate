import contextlib
import dataclasses
import json
import platform
from pathlib import Path
from collections.abc import AsyncIterator, Iterator
from typing import Any

import httpx2
import pytest
from conftest import seed
from support_server import CLAIMS, ISSUER, Running, jwks, token
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import JSONResponse, Response
from starlette.routing import Route

from aisolate import build
from aisolate_runtime import config, lent
from aisolate_runtime.artifact import ArtifactError
from aisolate_tool_server.__main__ import start
from aisolate_tool_server.governed import Policy, PolicySource
from mcp.client.session import ClientSession
from mcp.client.streamable_http import streamable_http_client

PLUGIN = '''
from aisolate import Column, ColumnType, Entity, ToolPlugin, arguments, tool


class StaffTools(ToolPlugin):
    name = "staff-tools"
    data_source = "staff"
    identity_join = "SELECT id FROM startup.staff WHERE lower(email) = lower(%s)"
    identity_attribute = "id"
    entities = (Entity("staff.people", "startup.staff s", "id",
                       Column("id", "s.id", ColumnType.NUMBER), Column("name", "s.name", ColumnType.TEXT),
                       subject_name="name"),)

    @tool("read_people", "Read people", arguments.schema({}, []))
    def read_people(self, query, args):
        return query.read("staff.people", arguments.filters(args.get("filters")), 20)

    @tool("read_records", "Read records", arguments.schema({}, []))
    def read_records(self, query, args):
        return query.read("staff.people", arguments.filters(args.get("filters")), 20)

    # Under the name of a tool another airlock lends: a version that borrows that tool never takes this one for it
    @tool("hr-contracts/read_headcount", "Read headcount", arguments.schema({}, []))
    def read_headcount(self, query, args):
        return query.read("staff.people", arguments.filters(args.get("filters")), 20)
'''
RULES = {"entity": "staff.people", "rules": [
    {"name": "own-row", "principals": {"role": "staff"}, "actions": ["read"], "effect": "allow", "row_filter": "id == principal.id"}]}
TABLE = {"name": "startup.staff", "columns": {"id": "integer", "name": "text", "email": "text"},
         "rows": [{"id": 1, "name": "Nora", "email": "nora@example.com"}, {"id": 2, "name": "Eric", "email": "eric@example.com"}]}
DOCUMENTS = {
    "Space-s.yaml": "---\napiVersion: aisolate.dev/v1\nkind: Space\nmetadata:\n  name: s\nspec:\n  access:\n    roles:\n    - staff\n  llms:\n  - id: granite\n    provider: ollama\n    url: http://ollama:11434\n    model: granite4.1:8b\n",
    "Airlock-a.yaml": "---\napiVersion: aisolate.dev/v1\nkind: Airlock\nmetadata:\n  name: a\nspec:\n  space: s\n  access:\n    callers:\n    - '*'\n",
    "AirlockVersion-a-v1.yaml": "---\napiVersion: aisolate.dev/v1\nkind: AirlockVersion\nmetadata:\n  name: a-v1\nspec:\n  airlock: a\n  version: v1\n  llm: granite\n  prompt: Answer.\n  tools:\n  - read_people\n  jar:\n    digest: DIGEST\n    language: python\n    tools:\n    - read_people\n",
}


@pytest.fixture(scope="module")
def deployed(tmp_path_factory: pytest.TempPathFactory) -> Iterator[dict[str, Any]]:
    root = tmp_path_factory.mktemp("startup")
    project = root / "project"
    (project / "src" / "startup_staff").mkdir(parents=True)
    (project / "src" / "startup_staff" / "__init__.py").write_text("")
    (project / "src" / "startup_staff" / "tools.py").write_text(PLUGIN)
    (project / "rules").mkdir()
    (project / "rules" / "staff.people.json").write_text(json.dumps(RULES))
    plugins = root / "plugins"
    # This machine's CPU, where the test starts it; the default is x86_64, the usual cluster's.
    artifact = build.build(project, out=plugins / "a.zip", arch=platform.machine())
    config_dir = root / "config"
    config_dir.mkdir()
    for name, text in DOCUMENTS.items():
        (config_dir / name).write_text(text.replace("DIGEST", build.digest(artifact)))
    (root / "code-token").write_text("code-token-of-a\n")

    def code(request: Request) -> Response:
        # The backend's code endpoint: this airlock's token only.
        if request.headers.get("authorization") != "Bearer code-token-of-a":
            return Response(status_code=403)
        return Response(artifact.read_bytes(), media_type="application/octet-stream")

    with Running(Starlette(routes=[Route("/v1/code/s/a/{digest}", code)])) as backend:
        yield {"root": root, "env": {
            "AISOLATE_CONFIG_DIR": str(config_dir), "AISOLATE_CODE_URL": f"{backend}/v1/code/s/a/{build.digest(artifact)}",
            "AISOLATE_CODE_DIGEST": build.digest(artifact).upper(), "AISOLATE_CODE_TOKEN_FILE": str(root / "code-token"),
            "AISOLATE_ISSUER_URI": ISSUER,
            "AISOLATE_DATASOURCE_0_ID": "staff", "AISOLATE_DATASOURCE_0_URL": "jdbc:postgresql://127.0.0.1:1/postgres",
        }}


def _start(deployed: dict[str, Any], env: dict[str, str], name: str) -> Any:
    return start(env, deployed["root"] / f"code-{name}", deployed["root"] / f"fetched-{name}")


@pytest.mark.parametrize(("digest", "token", "problem"), [
    ("sha256:" + "0" * 64, "code-token-of-a", "has digest sha256:.*, not AISOLATE_CODE_DIGEST sha256:0{64}"),
    (None, "code-token-of-b", "answered 403"),
], ids=["digest-mismatch", "other-airlocks-token"])
def test_given_fetched_code_refused_when_started_then_start_fails_naming_why(
        deployed: dict[str, Any], tmp_path: Path, digest: str | None, token: str, problem: str) -> None:
    # Arrange
    (tmp_path / "token").write_text(token)
    env = deployed["env"] | {"AISOLATE_CODE_TOKEN_FILE": str(tmp_path / "token")}
    if digest:
        env["AISOLATE_CODE_DIGEST"] = digest

    # Act / Assert
    with pytest.raises(ArtifactError, match=problem):
        start(env, tmp_path / "code", tmp_path / "fetched")


def test_given_plugin_data_source_missing_when_started_then_refused(deployed: dict[str, Any]) -> None:
    # Arrange
    env = {k: v for k, v in deployed["env"].items() if not k.startswith("AISOLATE_DATASOURCE_")}

    # Act / Assert
    with pytest.raises(RuntimeError, match="plugin staff-tools reads data source staff, which this airlock does not define"):
        _start(deployed, env, "nods")


@pytest.mark.anyio
async def test_given_deployed_airlock_when_user_asks_then_own_row_from_postgres(deployed: dict[str, Any], postgres: Any) -> None:
    # Arrange
    if postgres is None:
        pytest.skip("no docker for Postgres")
    seed(postgres, TABLE)
    host, port, user, password = postgres
    issuer = Starlette(routes=[Route("/certs", lambda _: JSONResponse(jwks()))])
    with Running(issuer) as idp:
        env = deployed["env"] | {
            "AISOLATE_DATASOURCE_0_URL": f"jdbc:postgresql://{host}:{port}/postgres",
            "AISOLATE_DATASOURCE_0_USERNAME": user, "AISOLATE_DATASOURCE_0_PASSWORD": password,
            "SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWKSETURI": f"{idp}/certs",
        }
        with Running(_start(deployed, env, "asked")) as url:
            async with httpx2.AsyncClient(headers={"Authorization": f"Bearer {token(CLAIMS)}"}) as http:
                async with streamable_http_client(f"{url}/mcp", http_client=http) as (read, write):
                    async with ClientSession(read, write) as session:
                        await session.initialize()

                        # Act
                        result = await session.call_tool(
                            "read_people", {}, meta={"airlock": "a", "version": "v1", "revision": _revision(env)})

    # Assert
    evidence = json.loads(result.content[0].text)
    assert evidence["rows"] == [{"self": True, "id": 1, "name": "Nora"}]
    assert evidence["data_source"] == "staff" and evidence["rules"] == ["own-row"]


def _revision(env: dict[str, str]) -> str:
    return config.load(env["AISOLATE_CONFIG_DIR"], None).revision


@contextlib.asynccontextmanager
async def _session(deployed: dict[str, Any], env: dict[str, str], name: str) -> AsyncIterator[ClientSession]:
    """An MCP session with the server ``start`` builds from ``env``, the staff user's token its bearer."""
    issuer = Starlette(routes=[Route("/certs", lambda _: JSONResponse(jwks()))])
    with Running(issuer) as idp:
        env = env | {"SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWKSETURI": f"{idp}/certs"}
        with Running(_start(deployed, env, name)) as url:
            async with httpx2.AsyncClient(headers={"Authorization": f"Bearer {token(CLAIMS)}"}) as http:
                async with streamable_http_client(f"{url}/mcp", http_client=http) as (read, write):
                    async with ClientSession(read, write) as session:
                        await session.initialize()
                        yield session


def _lent_to(deployed: dict[str, Any]) -> dict[str, str]:
    """The ``_meta`` of a call a's airlock pod relays from its lending entry, lent to workforce-cost."""
    return {"airlock": "a", "version": "v1", "revision": _revision(deployed["env"]), "borrower": "workforce-cost"}


def _refused(revision: str) -> dict[str, Any]:
    """The answer to a call the server turns away: the empty result, never an error."""
    return {"entity": "", "row_count": 0, "columns": [], "rows": [], "rule_version": revision, "rules": [],
            "sql_hash": "", "labels": None, "obligations_hash": "", "data_source": "staff"}


@pytest.mark.anyio
async def test_given_a_lending_directory_when_the_server_starts_then_it_reads_the_file_at_each_marked_call(
        deployed: dict[str, Any], tmp_path: Path) -> None:
    # Arrange: the directory the controller mounts the version's lent.json into, without the file at the start. The
    # data source answers nothing, so an admitted call is one that reaches it, and a refused one the empty result.
    lent_to_workforce_cost = json.dumps({"to": [{
        "space": "planning", "airlock": "workforce-cost", "tools": ["read_people"],
        "secretSha256": "da966880baf30464701ba6875687dd774c46a35183c5179db034eca508f22830"}]})
    lent_to_budget_view = json.dumps({"to": [{
        "space": "finance", "airlock": "budget-view", "tools": ["read_people"],
        "secretSha256": "8c5eea4fac5973c35158bc015f536aa9fafd5fc80cba92799145b678464b73ba"}]})
    env = deployed["env"] | {"AISOLATE_LENDING_DIR": str(tmp_path)}
    marked = _lent_to(deployed)

    # Act: a marked call before the file, one once it lends read_people to workforce-cost, and one once that lending
    # is withdrawn, on the server started before all three
    async with _session(deployed, env, "lending") as session:
        before = await session.call_tool("read_people", {}, meta=marked)
        (tmp_path / lent.FILE).write_text(lent_to_workforce_cost)
        lent_call = await session.call_tool("read_people", {}, meta=marked)
        (tmp_path / lent.FILE).write_text(lent_to_budget_view)
        withdrawn = await session.call_tool("read_people", {}, meta=marked)

    # Assert: refused, admitted, refused: the file of AISOLATE_LENDING_DIR, read at each call
    assert not before.is_error and json.loads(before.content[0].text) == _refused(marked["revision"])
    assert lent_call.is_error and lent_call.meta == {"error": "unreachable", "data_source": "staff"}
    assert not withdrawn.is_error and json.loads(withdrawn.content[0].text) == _refused(marked["revision"])


@pytest.mark.anyio
async def test_given_no_lending_directory_when_the_server_starts_then_a_marked_call_is_denied(
        deployed: dict[str, Any]) -> None:
    # Arrange: AISOLATE_LENDING_DIR unset, as a local run. The staff user holds the space's role and a's callers admit
    # any client, so the call is refused by its mark alone, and one admitted would reach the data source.
    env = {key: value for key, value in deployed["env"].items() if key != "AISOLATE_LENDING_DIR"}
    marked = _lent_to(deployed)

    # Act
    async with _session(deployed, env, "no-lending") as session:
        result = await session.call_tool("read_people", {}, meta=marked)

    # Assert: no directory lends nothing: the silent empty result, never a tool error
    assert not result.is_error and json.loads(result.content[0].text) == _refused(marked["revision"])


@pytest.mark.parametrize(
    ("draft", "testers"),
    [("", None), ("  draft:\n    testers:\n    - eric@example.com\n", ("eric@example.com",)),
     ("  draft:\n    testers: []\n", ())],
    ids=["no draft", "a draft", "a draft nobody can ask"],
)
def test_given_documents_when_policies_read_then_a_draft_carries_its_testers(
        tmp_path: Path, draft: str, testers: tuple[str, ...] | None) -> None:
    # Arrange: the version's document as the controller writes it, spec.draft last
    for name, text in DOCUMENTS.items():
        (tmp_path / name).write_text(text + (draft if name.startswith("AirlockVersion-") else ""))
    configuration = config.load(tmp_path, None)

    # Act
    policy = PolicySource.of(configuration).find({"airlock": "a", "version": "v1", "revision": configuration.revision})

    # Assert: none is a version that is no draft, never a draft without testers
    assert policy.testers == testers
    assert (policy.testers is None) == (testers is None)


def test_given_a_version_that_borrows_when_the_server_starts_then_it_publishes_its_own_tools_alone(
        deployed: dict[str, Any], tmp_path: Path) -> None:
    # Arrange: the version lists a tool of its own code and one hr-contracts lends it; its code publishes a tool under
    # the borrowed name too, which is hr-contracts' tool, never this version's
    borrowing = ("---\napiVersion: aisolate.dev/v1\nkind: AirlockVersion\nmetadata:\n  name: a-v1\nspec:\n"
                 "  airlock: a\n  version: v1\n  llm: granite\n  prompt: Answer.\n"
                 "  tools:\n  - read_records\n  - hr-contracts/read_headcount\n"
                 "  jar:\n    digest: DIGEST\n    language: python\n"
                 "    tools:\n    - read_people\n    - read_records\n    - hr-contracts/read_headcount\n")
    for name, text in (DOCUMENTS | {"AirlockVersion-a-v1.yaml": borrowing}).items():
        (tmp_path / name).write_text(text.replace("DIGEST", deployed["env"]["AISOLATE_CODE_DIGEST"].lower()))
    issuer = Starlette(routes=[Route("/certs", lambda _: JSONResponse(jwks()))])
    with Running(issuer) as idp:
        env = deployed["env"] | {"AISOLATE_CONFIG_DIR": str(tmp_path),
                                 "SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWKSETURI": f"{idp}/certs"}
        with Running(_start(deployed, env, "borrowing")) as url:

            # Act
            response = httpx2.post(
                f"{url}/mcp", json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
                headers={"Authorization": f"Bearer {token(CLAIMS)}", "Accept": "application/json, text/event-stream"})

    # Assert: no lending onward; gate 3 reads the same list, so a call naming the borrowed tool is turned away
    assert [t["name"] for t in response.json()["result"]["tools"]] == ["read_records"]


def test_given_policy_when_made_without_testers_then_refused() -> None:
    # Arrange: a default would read a forgotten list as a version that is no draft, open to everyone its airlock admits
    [testers] = [field for field in dataclasses.fields(Policy) if field.name == "testers"]

    # Act / Assert
    assert testers.default is dataclasses.MISSING and testers.default_factory is dataclasses.MISSING


@pytest.mark.parametrize(
    ("host", "status"),
    [("s-a-v1-mcp-server:8081", 200), ("s-a-mcp-server:8081", 421), ("localhost:8081", 200),
     ("attacker.example:8081", 421), ("s-a-v1-mcp-server.attacker.example:8081", 421)],
)
def test_given_deployed_airlock_when_posted_with_host_then_only_its_service_and_localhost_answer(
        deployed: dict[str, Any], host: str, status: int) -> None:
    # Arrange
    issuer = Starlette(routes=[Route("/certs", lambda _: JSONResponse(jwks()))])
    with Running(issuer) as idp:
        env = deployed["env"] | {"SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWKSETURI": f"{idp}/certs"}
        with Running(_start(deployed, env, f"host-{status}-{host}")) as url:

            # Act
            response = httpx2.post(
                f"{url}/mcp", json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
                headers={"Host": host, "Authorization": f"Bearer {token(CLAIMS)}",
                         "Accept": "application/json, text/event-stream"})

    # Assert
    assert response.status_code == status
