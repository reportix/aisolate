# Contributing

## Before you start

Read `README.md`, then [docs/concepts.md](docs/concepts.md), [docs/architecture.md](docs/architecture.md) and
[docs/security.md](docs/security.md). A
change to behaviour updates the page in `docs/` that describes it, in the same pull request.

## Run it locally

The compose stack brings the customer database `acme` with its `hr`, `clients` and `finance` schemas, seed and roles,
AIsolate's own PostgreSQL, and Keycloak (login themes under `docker/keycloak/themes`) with two realms:
`aisolate` (`docker/keycloak/realm-aisolate.json`), AIsolate's own, where the operators sign in to the UI and the CLI
(`andrew` and `nora` admins, `auditor`, `approver` who decides requests to read a person's audit text,
`auditor-approver` with both of those roles, `jasmine` a developer, `guest` with no role), and `acme` (`docker/keycloak/realm-acme.json`), the
organisation's, whose application users ask the airlocks (`eric`, `leo`, `nora`, `ivy`, `jasmine`, `paul`). Its
confidential client `aisolate` (secret `aisolate-exchange-secret`) is the connectors' exchange client: with the switch
"Standard token exchange" on, it exchanges a person's token for one meant for the tool server `archive-api` alone. The
integration tests start the same images through Testcontainers.

```bash
docker compose -f docker/compose.yaml up -d
AISOLATE_DB_PASSWORD=aisolate ./gradlew :apps:backend:bootRun # :8080, runs the migrations
for d in apps/frontend apps/chat; do cp -n "$d/.env.example" "$d/.env.local"; done # once: each server stops at start without its variables
npm ci && npm run dev -w apps/frontend     # :3001
npm run dev -w apps/chat                   # :3000
```

Spaces, airlocks and versions can be defined there. Nothing answers without a cluster, and a data source that
brings credentials is refused: only a cluster keeps them, as Secrets. Keycloak imports a realm only when the
realm is absent; after a realm change run
`docker compose -f docker/compose.yaml up -d --force-recreate keycloak`.
`docker/postgres/acme/` runs only on a fresh volume: after a change there,
`docker compose -f docker/compose.yaml down -v` applies it (it wipes the spaces too). The backend's schema is one
baseline migration: a database an older build migrated fails Flyway's validation at start, so drop it the same way.

The airlock core and the MCP server by hand, the way the controller runs them, with the variables of
[docs/configuration.md](docs/configuration.md):

```bash
AISOLATE_CONFIG_DIR=<documents> AISOLATE_AIRLOCK=hr-contracts AISOLATE_VERSION=v1 ./gradlew :apps:airlock:bootRun
AISOLATE_CONFIG_DIR=<documents> ./gradlew :apps:tool-server:bootRun
./gradlew :apps:airlock:bootRun --args='validate <documents>'
```

Actuator answers on 9464 (`MANAGEMENT_SERVER_PORT`); the tool server's `bootRun` moves it to 9465, so both run
side by side. Both `bootRun` tasks set three data sources on the compose stack's `acme`, as
`AISOLATE_DATASOURCE_<i>_ID`, `_URL`, `_USERNAME` and `_PASSWORD`: `hr` as `aisolate_hr` (the `hr` schema), `clients` as
`aisolate_clients` (the `clients` schema) and `finance` as `aisolate_finance` (the `finance` schema), what the
templates read; on this stack each role's password is its name.
Both pods take `AISOLATE_PLUGINS_DIR` and `AISOLATE_PLUGIN_DIGESTS` for a version's code.
`<documents>` is a directory of the document kinds, for example the Space, Airlock and AirlockVersion of the
[example documents](docs/documents.md#example-documents), whose version is `hr-contracts/v1`. Ollama must serve
`granite4.1:8b` and `nomic-embed-text`.

## Repository layout

| Directory | What |
|---|---|
| `crds/` | The three CRDs, generated from the controller's resource classes by `./gradlew :apps:controller:syncCrds`; never edited by hand. The chart's pin script in `aisolate-chart` copies them. |
| `docker/` | The compose stack for the laptop. |
| `docs/` | The documentation, indexed in `README.md`. |

## Checks

```bash
./gradlew spotlessCheck test                                        # every module; Testcontainers needs Docker
npm run lint && npm run format && npm test && npm run build         # the web workspace, from the root
```

Tests run against real Keycloak and PostgreSQL containers and cover the flow end to end. `:apps:cli:test` first
compiles the templates' code and runs their tests against `libs/sdk` (`templateTest`). `./gradlew pythonTest`,
part of `check` and `build`, runs the Python modules' tests and the Python templates' with
[uv](https://docs.astral.sh/uv/), which must be on the PATH. A security property
gets a test that fails when it breaks; a fix without such a test is not finished. CI (`.gitlab-ci.yml`) runs
`check` (Spotless; lint, format, unit tests, build and `npm audit` of the web workspace), `test`
(`./gradlew test` with Docker-in-Docker; `./gradlew pythonTest` with uv) and a version gate (every merge request
bumps `version=` in `gradle.properties`) on every pipeline, `web-images` (the AIsolate UI's and the chat's images,
built and pushed nowhere, since publishing builds all nine before it pushes any) in a branch's pipeline that changes
what goes into them, and `package` (`cli-windows-installer`, the Windows
CLI's installer built from source on the Windows runner) on every tag, by hand on a branch
(`cli-windows-installer-manual`). Every merge to `main` publishes the images as `<version>-<sha10>` to the internal
registry through the fleet's release component, and the fleet's vulnerability scan runs on `main`; a tag `X.Y.Z`
publishes the public images and creates the tag's GitLab Release with the Windows installer attached
([Release](docs/release.md#how-aisolate-itself-is-released)).

`scripts/e2e-builders.sh` drives an install through the builders' path, over the backend's API (the one the AIsolate UI
calls) and with the CLI ([Build a version](docs/build.md)): a draft built from an opened version and asked by its
tester alone, its publication, and a salary rule its developer tightens reaching it. It needs an install and a model
that calls tools, so CI does not run it; its header names its options, the people it signs in as and the space it
leaves behind.

`scripts/e2e-audit.sh` drives an install through sealed audit text, over the backend's API and the version's endpoint
([Audit, Openings](docs/audit.md#openings)): a person's question is in clear neither in the backend's database nor in
the airlock pods' stdout, and its text is served within an opening alone, an auditor's and a developer's, each approved
by another person, and no longer once one is closed or expired. It needs an install that seals, with
`platform.audit.openings.hours: 1`, so a run lasts a little over an hour, and a model that answers, so CI does not run
it; its header names its options, the people it signs in as and what it leaves behind.

`scripts/e2e-door.py` (`uv run scripts/e2e-door.py`, the official MCP client `mcp` 2.3.0) drives the door to an
airlock's tools ([An agent's own tools](docs/integrate.md#an-agents-own-tools)) on an install, for a Java and a Python
version of airlocks that name the client `agents` in `access.toolCallers`: discovery gives each a `tools_endpoint`, the
client lists and calls a tool that reads the person's rows, the call leaves one sealed `tool_call` line with the rules
and the fingerprint its MCP server applied, the same person through a client that is no tool caller is refused with a
`refusal` line, and `helm test` finds both MCP servers unreachable but from their own airlock pods. It needs an
install with the chart that seals (`platform.audit.text: sealed`, the default), but no model, and CI does not run it;
its header names its options, the person, the clients and the auditor it signs in as, and the audit lines it leaves
behind. The chart's demo users realm has `aisolate-chat` but no `agents`: create `agents` there as
`docker/keycloak/realm-acme.json` defines it (a public client, direct access grants on, the `aisolate` client scope
among its defaults, so that its tokens' audience is `aisolate`), or the run stops at its first sign-in with a 401. Its
demo cast matches no row of the template's database either: the person must be a user whose e-mail is one, such as
`eric@example.com` with the role `employee`. On the compose stack, `agents` exists and the pair is the defaults with
`E2E_CALLER_CLIENT_ID=acme-chat`. Lint it with `uvx ruff@0.17.6 check scripts/e2e-door.py`.

`scripts/e2e-lending-entry.py` (`uv run scripts/e2e-lending-entry.py`) drives the lending entry
([Lending](docs/configuration.md#lending)) on an install from where a borrowing airlock's pod meets it, since the
lending port answers those pods alone: it sends a small MCP client on standard input to `kubectl exec -i` in an airlock
pod of a borrowing version with Python code, where the client reads each lending's address and secret from the pod's
`borrowed.json`. For a Java and a Python lending version, the client lists exactly the tools lent and calls one that
reads the person's rows, which leaves one sealed `tool_call` line naming the borrower; the same request with the
secret's last character changed is the lending port's 404, with no header of the pod's and no line, while the right
secret is still proven; an outsider lists no tools and is answered with an empty result and a `refusal` line, reason
`role`; a tool the version lists and does not lend is refused with a `refusal` line, reason `tool`; and `helm test`
finds both MCP servers unreachable but from their own airlock pods and, when the release's chart has
`test.lendingServices`, both lending ports from a pod that borrows nothing (on an older chart the run says that half
was not checked). `--lend` writes the two lendings on the lending `Airlock`s for the run, reading each back, and
`--withdraw` removes them at its end; a lending to the borrowing airlock that stood before the run and that it changes
or removes is named, so that it can be put back; on an install with the backend, whose resync drops a lending written
by hand within five minutes, the run writes a dropped lending again. It needs an install with the chart that seals and
`kubectl exec` into its namespace, but no model, and CI does not run it; its header names its options, the person, the
outsider and the auditor it signs in as, and what it leaves behind. The install's `Airlock` resource definition must
have `spec.lending`: the chart installs its CRDs on the first install alone, and one that predates the field drops it
from every write, which the run checks first and refuses; apply this repository's with `kubectl apply --server-side
--force-conflicts -f crds/airlocks.yaml`. The chart's demo users realm has `aisolate-chat`, the default client, but its
demo cast matches no row of the template's database: the person must be a user whose e-mail is one, such as
`eric@example.com` with the role `employee`, and the outsider a user with no role, such as `jasmine@example.com`. No
token, and no lending's secret, is on a command line or in its output. Lint it with
`uvx ruff@0.17.6 check scripts/e2e-lending-entry.py`.

`scripts/e2e-borrowing.py` (`uv run scripts/e2e-borrowing.py`, the official MCP client `mcp` 2.3.0) drives the
borrowing side ([Lending](docs/configuration.md#lending)) on an install in its four pairings, a Java and a Python
borrowing version each against a Java and a Python lending version: the person, with a role at all four airlocks, asks
the borrowing airlock a question that leads its model to the borrowed tool, and the streamed answer cites the rows of
`<lending airlock>/<tool>`; the borrowing airlock's exchange line names the call's `lender` and its `rows_hash`, and
the lending airlock's `tool_call` line of the same trace names the `borrower` and holds the same hash, which the
person's own call of the tool at the lending airlock's door, through `agents`, gets as well; an outsider with a role at
the borrowing airlocks alone is never offered the tool and leaves no line at the lending one; each borrowing version's
door lists no borrowed tool; a lending withdrawn is `not_lent` in each borrower's answer and in its line's
`unavailable`, and a lending airlock whose pod is down is `lender_unreachable`. `--lend` writes the four lendings and
`--withdraw` removes them at the end, as `scripts/e2e-lending-entry.py` does, with the writing, the read-back and the
waiting both share (`scripts/lending_e2e.py`); the run waits on the versions' lending Secrets, read through `kubectl`
and never printed, and on the kubelet's time to refresh the pods' files, and writes again a lending the backend's
resync drops, asking again what the drop disturbed: start it right after a resync. It needs an install with the chart
that seals, `kubectl` on its namespace, and a model that calls tools, so CI does not run it; its header names its
options, the person, the outsider, the clients and the auditor it signs in as, and what it leaves behind. It also needs
the four airlocks deployed and no lending the backend holds, yet a borrowing version's deploy is refused until its
borrowed tools are lent ([What a deploy refuses](docs/lending.md#what-a-deploy-refuses)): on a fresh install, lend
through the lenders' deploys, deploy the borrowers, then withdraw, deploying each lender again with its block
`lending: {to: []}`. The chart's demo users realm needs `agents`, a person whose e-mail is a row of the template's
database, such as `eric@example.com` with the role `employee`, and an outsider with a role the borrowing airlocks' space
lists and no lending airlock does. No token, and no lending's secret, is on a command line or in its output. Lint the
scripts with `uvx ruff@0.17.6 check scripts/`.

The three lending scripts (`scripts/e2e-borrowing.py`, `scripts/e2e-lending.py` and `scripts/e2e-lending-entry.py`)
import their shared helpers from `scripts/lending_e2e.py`, which is stdlib-only and tested by `./gradlew pythonTest`
(`scripts/test_lending_e2e.py`). In the steps whose streamed ask must call a borrowed tool (`e2e-lending.py`'s 4 and 7,
`e2e-borrowing.py`'s 1), a lending failure ends the step at once: in the stream, a `tool_error` of a borrowed tool, a
call of one with neither an evidence nor a `tool_error`, or any `error` frame, and in `e2e-lending.py` an entry of a
borrowed tool with an error, or one among the `unavailable`, on the exchange line. `e2e-borrowing.py` judges the stream
alone, where a borrowed tool is the pairing's own. The ask is made again, three asks at most, for the model's own
choices alone: a tool the step needs and the model did not call, rows the step needs cited and the answer did not cite,
and in `e2e-lending.py` a needed own tool whose every call gave a `tool_error`, whatever its word, and none an evidence.
The one exception is in `e2e-borrowing.py`: each of those asks is made again, up to three times in all, when the
lendings standing on the lending Airlocks, or the four lending Secrets, read differently after it than before it, and
before each a lending a resync dropped from its Airlock is written again with `--lend`, the step failing without it.

`scripts/e2e-lending.py` (`uv run scripts/e2e-lending.py`) drives lending through the backend ([Lending tools between
airlocks](docs/lending.md)) on an install with the backend: two lending airlocks in two spaces, a Java one that lends
through its airlock's `PUT` and a Python one that lends through a deploy of its project with a `lending` block, and one
borrowing airlock with Python code in a third space, the `company-planning` template's, every write made through the
backend's API as a developer makes it. Before any lending, the borrower's deploy is refused three times with the one
sentence `spec.tools <airlock>/<tool> is not lent to this airlock`, the same bytes for an airlock that does not exist, a
tool that is not lent and a lending not yet made; then each lending endpoint holds the entry and each record a `lent`
row and no `borrower_version`, the borrower borrowing nothing yet; the borrower's deploy with the borrowed tools is the
save that writes one `borrower_version` at each lender with its model, and one more is written each time its model
changes; the person's answer cites both lenders' rows and the borrower's own budget, the exchange line names each
`lender` with a `rows_hash` and each lender's `tool_call` line of the trace names the `borrower` with the same hash, and
a borrowed tool's error in the stream or on the exchange line fails the run at once (a question is asked again only for
the model's own choices, as the paragraph above says); the lending endpoints count the day's calls and people and list
the borrowing version with its model, and the version's answer says each borrowed tool `lent`; a move of the lending
version to one that lacks the tool is refused in the design's words, a move to one that has it is a `version_moved` and
the next lent call that version's; a withdrawn entry is `withdrawn`, `not_lent` in the answer and `unavailable` on its
line, `lent: false` on the version's answer and one more `not_lent` among its last day's errors; and each lending
airlock's record since the run began is exactly the sequence the run wrote. `--setup` first readies the install (a
lending version missing is deployed from its project, each lending block names its version and no entry for the
borrower, and the borrower's version is deployed with its own tools alone) and `--withdraw` removes at the end the entry
the run made. The run waits on the versions' lending Secrets and the kubelet's time as `scripts/e2e-borrowing.py` does,
with the reading and the waiting in `scripts/lending_e2e.py`; a lending the backend holds survives its resync, so the
run needs no start after one. It needs an install with the chart that seals and passes `platform.lending.maxAirlocks` to
the backend, `kubectl` on its namespace, the three projects built (`aisolate build`), and a model that calls tools, so
CI does not run it. The borrower's project needs two edits beyond the template: its version lists the second lender's
tool beside `hr-contracts/read_contract_terms` (the run's example lists `hr-staff/read_contract_terms`), and its
`Airlock` names among its `llms` a model `--other-llm` that names another model than the version's `llm`, which the run
deploys once and never asks. Its header names its options, the person, the developer and the auditor it signs in as, and
what it leaves behind. The person must be a user whose e-mail is a row of the `company-hr` template's database with a
role the three airlocks admit, such as `eric@example.com` with the role `employee`, who reads the budgets marked
`all-staff`; the borrower's data source `finance` is the template database's `finance` schema, opened as
`aisolate_finance`. No token, and no lending's secret, is on a command line or in its output.

`scripts/e2e-connector.py` (`uv run scripts/e2e-connector.py`) drives a connector ([A connector
pod](docs/configuration.md#a-connector-pod), [Connectors](docs/connectors.md)) on an install without a backend, such as
the one the chart's `tests/e2e/run.sh --keep` leaves on a kind cluster. It deploys a fake outside tool server there,
`scripts/connector_tool_server.py` (the standard library alone, run from a ConfigMap on `python:3.13-slim`), whose host
the install must map (the header gives the `helm upgrade --reuse-values` that does it), and applies the four steps of
[A connector's identity provider](docs/install.md#a-connectors-identity-provider) to the chart's Keycloak through its
admin REST API. In a space of its own it then writes an airlock with that tool server, lending its connector version's
three tools to the airlock of `--borrower`, and that connector version. Without the Secret its tool server names, the
version is `Invalid` in the sentence of [What the controller checks](docs/release.md#what-the-controller-checks); once
the Secret is written, the controller sees it within its 30 seconds and the version is `Ready`. Its Service names the
lending port alone, no Ingress routes to it and it has no MCP server; its env holds the connector's variables, the token
endpoint and the client's secret by `secretKeyRef` alone, and no model, data source, MCP server or conversations, and no
other workload names that Secret; its NetworkPolicy admits the borrowing airlock's pods on 8082 and the scrapers on
9464, nothing else. The borrower's `borrowed.json` names it with `kind: connector` and its address. From a short-lived
probe pod that carries the borrower's labels, its lending port answers 404 to a changed secret and to none, and 401 to
the right one without a token; with a person's token it lists the two tools the fake marks read-only and not the third,
and a call answers the fake's rows. The fake saw a token of its own for that person (`aud` its audience alone, `azp`
`aisolate`), and the connector's stdout has the call's `tool_call` line with `borrower` and `tool_server`. From a probe
with the connector's labels the fake answers and the stub model does not, and from the borrower's the reverse; the
connector's log holds no token and no secret. A tool server at an unmapped host, or a `connector.toolServer` its
airlock does not define, holds the version back as `Invalid` in the release's or the loader's sentence and takes its
Deployment and Service down within a minute; each restored, it is `Ready` again. Unless `--keep`, the run then deletes
what it wrote, the fake and the realm's objects, and waits until the borrower's `borrowed.json` drops the entry. It
needs `kubectl` on the namespace, `exec`, `logs` and `port-forward` included, and this repository's resource
definitions, which the run checks first (`kubectl apply --server-side --force-conflicts -f crds/`); an install with a
backend does not check the Secret, so the run's fifth step fails there, and CI does not run it. Its header names its
options, the borrower and the person it expects and what it deletes before its first step. The client's secret reaches
Keycloak in a request's body and the cluster on `kubectl create`'s standard input, and the lending's secret and the
person's token the probe pod on `kubectl exec`'s, never a command line, and none of them is printed. Lint it with
`uvx ruff@0.17.6 check scripts/e2e-connector.py scripts/connector_tool_server.py`.

`scripts/e2e-connector-answer.py` (`uv run scripts/e2e-connector-answer.py`) drives a connector's answer end to end
([Connectors](docs/connectors.md)) on an install with the backend: the connector `records/archive/v1` and the fake tool
server in one space, the `company-planning` template's Python airlock `planning/workforce-cost` in another, with its
governed `read_budget`, the chat lender `hr/hr-contracts`' `read_contract_terms` and the archive's two tools, every
write made through the backend's API as a developer makes it and the lines read as the auditor. The fake is deployed and
the four steps of [A connector's identity provider](docs/install.md#a-connectors-identity-provider) applied in the users
realm; the airlock's `PUT` with the tool server answers a `secret_ref` and no secret, the admin's reveal answers the
secret typed and the credential's events (read in the backend's database, which no endpoint reads) are `stored` then
`revealed`; the form's three refusals are each its one sentence; the connector `v1` saved reaches `cluster_status`
`Ready`. Then the connector lends both tools to the asker, whose deploy with them is the save that writes the chat
lender's `borrower_version` with `connectors`; the version answer says them `lent` and `outside`; one streamed answer
holds a sourced figure of `read_budget` (`outside: false`), one of `search_minutes` and a quoted quote of `read_minute`
(`outside: true`), the JSON document of the same question names the `outside` of an evidence of each of the three tools,
the exchange line's archive calls name their lender with `kind: connector` and join the connector's own `tool_call`
lines on `rows_hash`, and the fake saw only tokens of its own audience for the person. A withdrawal, a lost mark (the
fake restarted with `UNMARKED=read_minute`) and a stopped server (the fake at zero pods) each leave the exchange line
the `unavailable` words they must (`not_lent`, `not_lent` for the unmarked tool alone, `failed`), and no connector line
of their traces; last, the run's own output, the connector's log and the backend's, none of them empty, hold no token,
client secret, Basic credentials, lending secret or password. The admin signs in through the AIsolate UI's client as a
browser does (the authorization code flow with PKCE, through the realm's login page), since the reveal needs the
`auth_time` that a direct grant's token lacks. `--setup` readies the install, last asking the asker until the model has
read its prompt once, since a model on a CPU may take longer over it than the airlock's model read timeout (90 s); the
steps' asks share the first part of that prompt alone, the part before the tools the asker lists. `--clean-up` withdraws
the lending and deletes the fake and the realm's objects; no API deletes an airlock or a version, so the connector's
airlock, its tool server and `v1` stay, and the next run saves `v1` again and types a new secret. It needs an install
with the chart that seals and maps the fake's host, `kubectl` on its namespace (`exec` into the backend's database and
`port-forward` to Keycloak included), the asker's project built and a model that calls tools, so CI does not run it; its
header names its options, the four people it signs in as and what it leaves behind. The identity provider's steps, the
fake's deployment, the reading of its stdout and of the connector's log, and the check that no log holds a token or a
secret are `scripts/connector_e2e.py`'s, shared with `scripts/e2e-connector.py`, stdlib-only and tested by
`./gradlew pythonTest` (`scripts/test_connector_e2e.py`), as `scripts/lending_e2e.py` is. Lint the scripts with
`uvx ruff@0.17.6 check scripts/`.

The gateway has two opt-in proofs of its own, neither run in CI:

- `GatewayLiveTest` runs an in-process gateway pod against real models, with OpenAI's Java client and the sealed lines
  opened again. `AISOLATE_GATEWAY_LIVE` holds comma-separated `<provider>=<url>|<model>` (the URL as the catalogue holds
  it, a `bedrock` model's runtime endpoint); `AISOLATE_GATEWAY_LIVE_OPENAI_KEY` is an `openai` model's key; a `bedrock`
  model signs with the static keys of the profile `AWS_PROFILE` names (`default` without it), and a profile with
  temporary keys is refused. Without the variable the three tests skip, and a live Gradle run is never served from the
  build cache:

  ```bash
  AISOLATE_GATEWAY_LIVE='ollama=http://localhost:11434|granite4.1:8b,bedrock=https://bedrock-runtime.eu-central-1.amazonaws.com|eu.amazon.nova-micro-v1:0' \
    AWS_PROFILE=default ./gradlew :apps:airlock:test --tests '*GatewayLiveTest*' -i
  ```

  Each model runs a plain answer, a streamed one and a tool round trip, and prints `gateway-live <provider> <model>
  <case> passed` or `failed: …`; a failure line gives a status and a code or the check that did not hold, never the
  model's text.
- `scripts/e2e-gateway.py` drives a running install over its API with OpenAI's Python client: a space and an airlock
  with one model of each provider, a gateway, the model list, a plain, a streamed and a tool round trip for each
  provider, a request asked on behalf of a person by the machine client `reporting`, one request past `maxRequestBytes`,
  and, as the auditor, every line of the run (two lines a request, sealed under the key the asker's own 413 refusal
  names, no marker text in a readable part). It prints one `PASS` or `FAIL` line a step, leaves its space behind and
  says so in its last line; its header names the options and the people it signs in as (`E2E_ADMIN_*`,
  `E2E_DEVELOPER_*`, `E2E_AUDITOR_*`, `E2E_ASKER_*`, `E2E_REPORTING_SECRET`), and it runs with `uv run --no-project
  --with openai==3.57.0 --with httpx==0.28.1 scripts/e2e-gateway.py`.

A chat version's OpenAI paths have their own opt-in proof:

`scripts/e2e-openai.py` drives a chat version of an existing airlock in OpenAI's format
([OpenAI's format](docs/integrate.md#openais-format)) with OpenAI's Python client: the OpenAI base from discovery, the
model list, a plain question with a system message answered with evidence and usage (asked again while it holds no
evidence, three times in all), a streamed one (a content chunk, a last chunk with the usage and `aisolate`, then
`[DONE]`), a conversation carried in the request, the refusals (`tools` 400, another model 404, a person the airlock
does not admit 403, a forged token 401), the person's conversations unchanged at the version's history endpoint, and,
as the auditor, the run's lines: `format: openai` on each, `caller_system_text: ignored` on the plain question's alone,
the outsider's refusal, no other line of the asker's (so none for the 400 and the 404, which the asker sent), each
sealed and no marker text in a readable part. It needs an install that seals and an airlock that keeps conversations
and whose model calls tools, so CI does not run it; run it once against a Java version and once against a Python one.
It creates nothing and leaves behind the audit lines of its exchanges and of the outsider's refusal, which its last line
counts; its header names the options and the people it signs in as (`E2E_ASKER_*`, `E2E_OUTSIDER_*`,
`E2E_AUDITOR_*`), and it runs with `uv run --no-project --with openai==3.57.0 --with httpx==0.28.1
scripts/e2e-openai.py`. Lint it with `uvx ruff@0.17.6 check scripts/e2e-openai.py`.

## Conventions

- Tests are named `given<State>_when<Action>_then<Outcome>` and structured with `// Arrange`, `// Act`,
  `// Assert`. The same logic over several inputs is one `@ParameterizedTest`.
- Comments say why, not what.
- Commits follow Conventional Commits (`feat:`, `fix:`, `docs:`, `chore:`, `refactor:`), one concern
  each. A pull request names the guarantee it touches.
- Vocabulary: **airlock** (`hr-space/hr-contracts` in messages), **version** (what runs, with the name its developer chooses: `hr-space/hr-contracts/v1`; a project deploys one), **space**, **roles** (what admits: those a space lists may ask every airlock of it, those an airlock lists, that airlock alone), **developers** (the e-mails a space lists, who edit it in the AIsolate UI), **builders** (the e-mails a space lists, who build versions in the AIsolate UI from those a developer opened), **callers** (the OAuth clients an airlock admits), **data source** (a database the version's code reads, by
  id), **exchange** (one request and its answer), **gateway** (a version that answers OpenAI's chat completions for
  systems that are not airlocks, for the models its `gateway` block names), **conversation** (a person's exchanges
  with one airlock under one id, the client's own), **tool server** (an outside server of the Model Context Protocol
  an airlock defines, whose tools a connector offers), **connector** (a version that offers a tool server's read-only
  tools for other airlocks to borrow), **AIsolate UI**. Not application, app or turn.
- No new dependency for what a few lines do. Versions are pinned (`gradle.lockfile`,
  `package-lock.json`) and scanned in CI.

## Chart

The Helm chart is in [`aisolate-chart`](https://github.com/reportix/aisolate-chart), with its install steps,
every parameter, its conventions and its tests. It takes the CRDs from this repository's `crds/`: its pin
script copies them from the tag it pins, so a change to a resource class commits the output of
`./gradlew :apps:controller:syncCrds` with it.

## Where work happens

Issues and pull requests are on GitHub (https://github.com/reportix/aisolate). CI and merges run on Reportix's
GitLab: a maintainer imports a pull request there as a merge request, keeping the author and the sign-off, and the
result reaches GitHub's `main` through the mirror. So a merged pull request is closed with a link to its commit
rather than marked merged.

## License of contributions

AIsolate is licensed under the GNU Affero General Public License, version 3 only. Sign each commit off
(`git commit -s`), certifying the Developer Certificate of Origin (developercertificate.org). By contributing you
grant Reportix GmbH a perpetual, worldwide, non-exclusive, royalty-free licence to use, modify, sublicense and
distribute your contribution under the AGPL-3.0-only and under Reportix GmbH's commercial licence; you keep your
copyright. The commits of the initial history predate the sign-off; every commit from here on carries it.
