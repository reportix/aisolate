# Connectors, Plan R: The Connector's Pod Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A connector's pod serves its lending entry: for a person both sides admit, it exchanges the person's token
at the identity provider for one meant for its tool server, asks the server for its list as that person at each
request, offers and calls only the tools the server marks read-only, turns each answer into rows or passages within
their bounds, and writes one sealed `tool_call` line per call, or a `refusal` line, naming `borrower` and
`tool_server`; no token, secret or header value reaches a log, a span, an exception's message or a line.

**Architecture:** The lending entry of plan N stays the one entry: its port, its 404 before the token, its secret, the
stated version, the body's bounds and the handshake are unchanged. `AirlockAdmissionService.lender()` now returns a
connector too, and `LendingController` hands a connector's list and call to a new `ConnectorEntry`, which runs checks
3 to 9 of the design's section 5.2 in their order over five parts, each behind its own type: the exchange
(`TokenExchange`, `Rfc8693Exchange`) and its store (`ExchangedTokens`); the request to the server (`ToolServer`,
`HttpToolServer`, MCP 2025-06-18 over the JDK's HTTP client, no redirect, the JVM's proxy); the read-only filter
(`OfferedTools`); the conversion (`ConnectorResults`); and the line (`ConnectorCallLine`, `AuditEvent.connectorRefusal`).
The controller gives a connector's pod the identity provider's token endpoint when the install names one.

**Tech Stack:** Java 25, Spring Boot (the Java airlock), Jackson 3, the JDK's `java.net.http` client, Micrometer
observations and OpenTelemetry, Testcontainers with Keycloak 26.8.2 (the image `docker/keycloak/Dockerfile` builds
from), the networknt JSON Schema validator for the audit schema, Python 3.13 and pytest for the Python conformance
runner, Helm for the chart, kind for the cluster check.

**Spec:** `docs/superpowers/specs/2026-12-10-connectors-design.md`: sections 3, 4.4, 5.2 to 5.6, 7 (the connector's
half), 9, 10, 11, 12 and row R of section 16. It builds on the lending entry of
`docs/superpowers/specs/2026-12-05-lending-tools-design.md` (sections 5.2, 5.3 and 6) as built by
`docs/superpowers/plans/2026-12-05-lending-side.md`, on `docs/lending.md`, and on plan Q,
`docs/superpowers/plans/2026-12-10-connectors-documents-controller.md` (merged in !74). Plans S, T and U build on this
one.

## Global Constraints

- **No customer names** anywhere in this repository or the chart's: code, comments, documents, test data, this plan,
  commit messages, branch names, merge request text. The progress hub's epic name is never copied into a file.
- **The repository's conventions** (`CONTRIBUTING.md`): Conventional Commits, every commit signed off (`git commit -s`),
  never "application", "app" or "turn" for an airlock, a version or an exchange; a change to behaviour updates its page
  in `docs/` in the same merge request; the merge request bumps `version=` in `gradle.properties`. Java tests
  `given<State>_when<Action>_then<Outcome>` with `// Arrange`, `// Act`, `// Assert`; Python
  `test_given_<state>_when_<action>_then_<outcome>` with `# Arrange`, `# Act`, `# Assert`. The same logic over several
  inputs is one parameterized test. Comments say why.
- **Two runtimes.** A connector's pod is the Java airlock's image alone, and the Python airlock refuses a connector at
  start (plan Q). What both runtimes share here is the audit trail's contract: the schema
  (`conformance/cases/audit/audit-event.schema.json`) and the sealing cases (`sealing.json`), which both runners check.
  No Python runtime code changes.
- **Names from the design, kept:** the MCP revision **2025-06-18**; the five form parameters of section 5.3; the
  `audience` parameter, always sent; the line's `tool_server` and `description_hash`; the error words
  `exchange_refused`, `exchange_unreachable`, `server_unreachable`, `server_failed`, `server_error`, `unreadable`,
  `too_large`; the refusal reasons `role`, `client`, `tool`, `limit`; `annotations.readOnlyHint` (exactly `true`); the
  limits: **1 s** for the exchange, **1.5 s** for a list, **15 s** for a call, **10** pages, a description of at most
  **4,000** characters, **100** records, **50** columns, keys of **1 to 64** characters, **20** passages and
  **32,000** characters in all; `platform.connectors.maxAnswerBytes`, default **262144**, given as
  `AISOLATE_CONNECTOR_MAX_ANSWER_BYTES`; `platform.tools.callsPerMinute`, unchanged.
- **Names plan Q gave and this plan reads:** `AISOLATE_CONNECTOR_TOOL_SERVER`, `_URL`, `_AUDIENCE`, `_CLIENT_ID`,
  `_CLIENT_SECRET`, `_MAX_ANSWER_BYTES`; `AirlockDefinition.connector()`; `Borrowed.CONNECTOR`.
- **Names this plan adds** (Decision 20): see that decision.
- **The tokens and the secret.** The person's token goes to the identity provider's token endpoint alone, as
  `subject_token`; the client secret goes there alone, in `Authorization: Basic`; the exchanged token goes to the tool
  server's address alone. None of them, no header value, no body of the identity provider's or the server's, reaches a
  log line, a span, an exception's message, an audit line or the borrower's answer. A record's `toString()` that holds
  one is overridden.
- **The order of the checks is the design's** (5.2): a person the connector does not admit causes no request at the
  identity provider or the server; for a call, the buffer and the person's key come before anything is sent.
- **Three tool calls per exchange stay three**, and nothing here touches the asking side.
- **Upgrades are not a concern.** AIsolate has one install, which can be reset.
- **Not in this plan:** how an asking airlock reads a connector's rows and passages (plans S and T; until then it reads
  a connector's rows as any rows and takes a result with passages as unreadable); the backend, the AIsolate UI and
  their documentation (plan U); the demo (its own design, in `deployments/hetzner`); the release notes, which are
  written when a release is cut (0.1.60 and 0.1.61 have none).
- **Working.** The branch `feat/connector-pod` off `origin/main`, in this checkout, never a git worktree. The suites run
  locally before a push. Merge requests merge one at a time with one live pipeline in the repository: look at the open
  merge requests and the running pipelines before pushing, and merge only when Federico Cavalieri asks (on this
  repository the merge API takes `auto_merge=true` only with `&sha=<head>`).
- **No new dependency.** The fake tool server verifies tokens with Spring Security's `NimbusJwtDecoder`, already on the
  airlock's classpath; the pod reads the exchanged token's payload with Jackson.
- **Models.** Implementers run on Opus 5.5, on Sonnet 5.5 for a task marked *mechanical*; every task's reviewer on
  Opus 5.5, never its implementer, given the design's sections the task names and the diff, not the implementer's
  account; nothing on Haiku. The final review of the whole branch runs on Fable 5.2 (Task 15). A refused or
  rate-limited model is waited for and retried, never substituted.

## Decisions this plan takes

The design calls its names, limits and parameters open to review, and marks some choices its own. **Every one is
kept.** Where the design leaves a reading to the plan, or the code gives a reason, the plan decides below. Four are
**to confirm at approval**.

1. **Where the entry plugs in.** `AirlockAdmissionService.lender()` returns the one served version when it is a chat
   version or a connector; a gateway, none, several and a draft are unchanged. `LendingController` keeps checks 1 and
   2 (the port's 404, the token, the method, the body's type and bound, the stated version), the handshake (answered
   from a door with no tool, asking nobody), notifications and `-32601`; it hands a connector's `tools/list` and
   `tools/call` to `ConnectorEntry`. Plan Q's Decision 5 ends here.
2. **The order of a call** (5.2): 3, the buffer (503) and the person's key (503); 4, the person (a silent empty result
   and a `refusal` line, reason `role` or `client`); 5, the exchange; 6, the server's list; 7, the tool (`-32602`
   `Unknown tool: <name>` and a `refusal` line, reason `tool`); 8, the person's limit (`-32000` and a `refusal` line,
   reason `limit`); 9, the call and the conversion. **A list:** 4, then 5 and 6, no buffer and no key, since a list
   leaves no line; a person not admitted is listed no tools and nothing is asked.
3. **"A token without a person, a machine client's."** The code has one definition of a machine client's token: no
   e-mail, and a calling client (`azp`) the airlock's `access.clients` lists (`Principal.isMachineClientOf`). Such a
   token is refused `client` at a connector, whatever its roles. Any other token is judged as a person, by its role
   (`role`), as at every gate; a connector is never a draft, so no tester is asked. Refusing every token without an
   e-mail would also refuse the people of an identity provider that puts no e-mail in its access tokens. **To confirm
   at approval.**
4. **The token endpoint (the code's reason).** With the chart's Keycloak, the pods' issuer is Keycloak's public
   hostname and they reach Keycloak through its in-cluster Service (`jwkSetUri`); the connector's NetworkPolicy admits
   that Service, not the public hostname, and Keycloak's discovery document names its public token endpoint even
   when asked through the Service (`KC_HOSTNAME` is set and backchannel URLs are not dynamic). So the design's "reads
   it from the issuer's discovery document" cannot reach it there. The install gets **`platform.identity.tokenUri`**,
   beside `jwkSetUri`: empty, the connector discovers the endpoint from the issuer's discovery document, as the design
   says, at its first exchange, and keeps it for the pod's life once read; set, the controller gives it to a
   connector's pod alone as **`AISOLATE_CONNECTOR_TOKEN_URI`**. With the chart's Keycloak and no `issuerUri`, the chart
   defaults it to the users realm's endpoint on Keycloak's Service. Its host joins the identity provider's in the
   proxy's decisions (`reachesThroughProxy`, the direct list). A discovered endpoint is taken only when it is an
   absolute `https` URI, or uses the issuer's own scheme. **To confirm at approval.**
5. **The exchange's request.** `POST` to the token endpoint, `Content-Type: application/x-www-form-urlencoded`,
   `Accept: application/json`, the client authenticated by `client_secret_basic` (RFC 6749 2.3.1: the id and the
   secret each form-encoded, then Base64), and the five parameters of section 5.3 and no other. No `traceparent`, no
   header of AIsolate's. The client id is `AISOLATE_CONNECTOR_CLIENT_ID`, else the pod's one accepted audience
   (`spring.security.oauth2.resourceserver.jwt.audiences`, `aisolate`); a pod that accepts more than one and is given
   no client id refuses to start.
6. **What the exchange's answer comes to.** `exchange_refused`: the identity provider answered 400, 401 or 403; or it
   answered 200 with a token whose `aud` does not name the tool server's audience, or names one of the audiences the
   pod accepts. `exchange_unreachable`: no answer within one second (the connection included), no connection, any
   other status (a redirect is never followed), a 200 whose body is not JSON holding a string `access_token` that is a
   JWT whose payload holds an `aud` and a numeric `exp`, and a token endpoint that could not be discovered. The
   connector reads the payload's `aud` and `exp` and nothing else, without checking the signature: the token came
   from the identity provider's endpoint, over the pod's own connection, in answer to its own request. Neither is
   retried.
7. **The store.** In the pod's memory, keyed by the SHA-256 of the person's token (lower-case hex) and the tool
   server's id; held until 5 seconds before the earlier of the exchanged token's `exp` and the person's token's; at
   most **1,024** people, past which the entry that ends soonest goes; a failed exchange is not kept. The 5 seconds
   and the 1,024 are this plan's call: the design asks for a bound and for "never past the expiry".
8. **The pod's HTTP client** for the identity provider and the tool server, one client: HTTP/1.1, the JVM's default
   proxy selector when one is set (the controller points it at the egress proxy and lists the hosts that bypass it,
   as for a gateway), redirects never followed, a connect timeout of one second; every request's own deadline holds
   it to its limit. The person's or the exchanged token is never put in a URI.
9. **The handshake and the session.** One handshake per exchanged token: `initialize` with `protocolVersion`
   `2025-06-18`, `capabilities: {}` and `clientInfo {"name": "aisolate-connector", "version": "1"}`; a server that
   answers another version fails the request (`server_failed`); then `notifications/initialized`, which must be
   answered with a 2xx. Its outcome, the `Mcp-Session-Id` the server gave or none, is kept with the exchanged token
   and goes with it. A request that carried a session and is answered 404 drops the session and fails
   (`server_failed`), and is not sent again: the next request makes a new handshake. Every request after the
   handshake carries `MCP-Protocol-Version: 2025-06-18`. No `DELETE` is sent.
10. **The list's 1.5 seconds** cover the handshake when one is needed and every page. Pages are followed while the
    server gives a `nextCursor`, up to ten, and stop at a cursor already seen; the tools past them are not offered and
    the pod warns once.
11. **The answer, JSON or a stream.** A 200 of `application/json` is read whole, to `maxAnswerBytes`; one of
    `text/event-stream` is read event by event, its bytes counted to the same bound, until the response that carries
    the request's id: a request of the server's on the way (it has a `method` and an `id`) is answered with
    `{"jsonrpc":"2.0","id":<its id>,"error":{"code":-32601,"message":"Method not found"}}`, posted to the same
    address with the same headers and not waited for; a notification is ignored; a stream that ends first is
    `unreadable`. Any other type is `unreadable`.
12. **The words of the server's half.** `server_unreachable`: no connection, or no answer within the limit.
    `server_failed`: a status other than 200 (2xx for the notification), a handshake that fails; for the list stage,
    also any answer that is no list of the protocol, an error, too large. `server_error`: a call answered with a
    JSON-RPC error, or a result with `isError: true`. `unreadable`: a body that is no JSON, no JSON-RPC response of the
    request's id, a result that is no result of the protocol. `too_large`: past `maxAnswerBytes`.
13. **The fixed sentences** the borrower is told, the entry's three: `exchange_refused`, `exchange_unreachable` and
    `server_unreachable` as `the tool server could not be reached`; `server_failed` and `server_error` as `the tool
    server rejected the request`; `unreadable` and `too_large` as `the tool server's answer could not be read`. A list
    that fails answers `-32603` with the same sentence. The server's own text is never passed on.
14. **The silent refusal** of a person (`role`, `client`) answers the connector's empty result, the same bytes as a
    server's answer with nothing left: `{"entity":"<tool>","row_count":0,"columns":[],"rows":[],"truncated":false,
    "labels":null,"data_source":"<tool server id>"}`, so a borrower cannot tell the two apart.
15. **The conversion's readings** (5.6). Flatness, key length and the reserved key are judged over every record
    received, so one nested value anywhere makes the whole result passages; the columns are taken over the 100 kept.
    A key's length counts code points. `self` is the one key AIsolate reads inside a row (`Grounding`). Empty text
    blocks are dropped. A `structuredContent` that is not rows is one passage, its compact JSON text, followed by the
    text blocks except one that parses to the same JSON value (the protocol's serialised copy). The 32,000 characters
    count code points and never split one. The keys of a rows result: `entity, row_count, columns, rows, truncated,
    labels, data_source`; of a passages result: `entity, row_count, passages, truncated, data_source`. The server's
    `_meta` is never read.
16. **The lines.** `tool_server` sits right after `text`, on a connector's `tool_call` line and **also on its
    `refusal` lines**: the design names it on the call's line; on the refusal's it lets the schema allow `client` at a
    connector's entry and keep refusing it at an airlock's, as today. Right after `text`, because both runtimes'
    sealers place `text` after `conversation`, else `borrower`, else `client`, and bind `space`, `airlock`, `version`
    and `ts` alone: no sealer changes. A connector's tool entry has the keys `name, args, data_source, rows, passages,
    rule_version, rules, obligations_hash, sql_hash, rows_hash, truncated, description_hash, error`, every one always
    present: `data_source` the tool server's id (a failed call's too); `rows` or `passages` their number, the other
    null; `rule_version`, `rules`, `obligations_hash` and `sql_hash` null, since no rule of AIsolate's applied;
    `description_hash` null when the call failed before the list. `args` holds the arguments whenever the call was
    sent to the server, a failed one included, and is null when it failed before (the exchange, the list): an airlock's
    `args` means what its server ran, but AIsolate cannot know what an outside server ran, and what it promises for an
    outside tool is "who asked, through which airlock, and what was asked" (section 10). **To confirm at approval.**
17. **The two hashes.** `rows_hash` of rows is `RowsHash.of` the rows returned; of passages, `RowsHash.of` the list of
    `{"text": <passage>}` in order, so plan T's asking side can make the same one. `description_hash` is the SHA-256,
    lower-case hex, of the compact JSON of `{"description", "inputSchema", "name"}` as the server listed them, keys
    sorted at every depth, numbers as written, `description` null when absent.
18. **The metric and the warning.** `aisolate.connector.tools.left.out` (Prometheus
    `aisolate_connector_tools_left_out_total`), by `airlock`, `version`, `tool` and `reason` `unlisted`, `unmarked` or
    `invalid`, one per left-out tool per list; counted only for a tool the version lists and the lending lends, so
    every label is of a closed set. One warning per pod per tool and reason.
19. **The spans,** under the request's `lending <space>/<airlock>`: `token exchange`
    (`aisolate.trace.connector.exchange`, `aisolate.outcome` `kept`, `exchanged` or the word), `tool server list`
    (`aisolate.trace.connector.list`, `aisolate.outcome` `listed` or the word, `aisolate.tools.listed`,
    `aisolate.tools.offered`, `aisolate.pages`) and the call's `tool <name>` (`aisolate.tool_server`, `aisolate.rows`
    or `aisolate.passages`, `aisolate.outcome` `answered` or the word). A request to the server carries `traceparent`
    alone: no `tracestate`, no `baggage`.
20. **Names this plan adds:** `ConnectorEntry`, `ConnectorError`, `TokenExchange`, `Rfc8693Exchange`,
    `TokenEndpoint`, `ConnectorHttp`, `Grant`, `Session`, `ExchangedTokens`, `ToolServer`, `HttpToolServer`,
    `OfferedTools`, `DescriptionHash`, `ConnectorResults`, `ConnectorCallLine`, `AuditEvent.connectorRefusal`,
    `Principal.connectorAdmissionFailure`, `AirlockAdmissionService.admitsConnector` and `admitConnectorCall`,
    `ConnectorConfig`, `ConnectorProperties`; `infrastructure/http/` with `Watchdog`, `ServerSentEvents`, `CappedBody`
    moved out of the gateway; `platform.identity.tokenUri`, `AISOLATE_CONNECTOR_TOKEN_URI`; the metric and span names
    above; `docs/connectors.md`; the test realm's `aisolate`, `aisolate-closed`, `archive-api`, `ledger-api`, the client
    scope `archive-api` and the person `paul`; `scripts/connector_tool_server.py`.
21. **The start.** A pod whose one served version is a connector refuses to start without `AISOLATE_CONNECTOR_TOOL_SERVER`
    (equal to its block's `toolServer`), `_URL`, `_AUDIENCE` and `_CLIENT_SECRET`, or with `_MAX_ANSWER_BYTES` below 1,
    each sentence naming the variable and never a value. A pod whose one served version is no connector refuses to
    start when given `AISOLATE_CONNECTOR_CLIENT_SECRET`: no other pod holds the secret (design 5.1).
22. **The tests' Keycloak (the code's reason).** The shared fixture runs `quay.io/keycloak/keycloak:26.7.3`, while the
    product builds from 26.8.2. The design asks for the exchange against the image the product builds from, so the
    fixture reads the image from `docker/keycloak/Dockerfile`'s `FROM` line: every integration test moves to 26.8.2,
    and a bump of the Dockerfile reaches the tests with it. **To confirm at approval.**
23. **The cluster check** extends plan Q's `scripts/e2e-connector.py` rather than adding a script: a fake tool server
    of the standard library, `scripts/connector_tool_server.py`, runs in the namespace from a ConfigMap; the four
    identity-provider steps are applied to the chart's Keycloak through its admin REST API, the same steps
    `docs/install.md` gives as `kcadm.sh` commands. It runs on a kind cluster built on this machine, as plan Q's did.

## Questions at approval

1. Decisions 3, 4, 16 and 22.
2. **The chart's clone** (Task 13): `/home/federico/reportix/aisolate/charts/aisolate` was clean, on `main`, level with
   `origin/main`, when this plan was written. Task 13 starts only on a clean, idle clone; otherwise it stops and asks.
3. **The cluster** (Task 14): a new kind cluster on this machine, torn down after the run, not the demo.
4. **The execution method.**

## Review Focus

1. **A server that forgets its session.** A request that carries the session is answered 404. Expected: that request
   fails `server_failed`, the session is dropped, and the next request makes a new handshake and succeeds. Test:
   Task 5.
2. **A list whose cursor repeats, or that runs past ten pages.** Expected: the connector stops, never loops, offers
   what the pages it read held, and warns once. Test: Task 5.
3. **Two requests of one person at once, with no token kept yet.** Expected: both succeed, the store keeps one entry
   for the person and stays within its bound, and no entry outlives the person's own token. Test: Task 2.
4. **Arguments with exact decimals, a nested object and text outside ASCII.** Expected: the server reads the same JSON
   values the borrower sent, and the body holds no `_meta`. Tests: Task 5 and Task 10.
5. **An event stream with a request of the server's and a notification before the response, and one that ends without
   the response.** Expected: the first answers, the server's request answered `-32601`; the second is `unreadable`;
   neither waits past its limit. Test: Task 5.

## File structure

`A/` is `apps/airlock/src/main/java/com/reportix/aisolate/airlock/`, `AT/` its tests'
`apps/airlock/src/test/java/com/reportix/aisolate/airlock/`; `ID/` is
`libs/identity/src/main/java/com/reportix/aisolate/identity/`, `IDF/` its test fixtures'
`libs/identity/src/testFixtures/java/com/reportix/aisolate/identity/testing/`; `C/` is
`apps/controller/src/main/java/com/reportix/aisolate/controller/`, `CT/` its tests'; `PT/` is
`apps/airlock-python/tests/`; `AU/` is `conformance/cases/audit/`.

| Area | Files |
|---|---|
| The test realm and the identity provider's cases | `docker/keycloak/realm-acme.json`, `IDF/Keycloak.java`, `AT/infrastructure/connector/KeycloakExchangeTest.java` (new), `CONTRIBUTING.md` |
| The exchange and its store | `A/domain/connector/{ConnectorError,TokenExchange,Grant,Session,ExchangedTokens}.java`, `A/infrastructure/connector/{Rfc8693Exchange,TokenEndpoint,ConnectorHttp}.java` (new), `AT/support/TokenEndpointStub.java` (new) |
| The token endpoint in the controller | `C/render/ControllerProperties.java`, `C/render/Renderer.java` |
| The stream readers and the fake server | `A/infrastructure/http/{Watchdog,ServerSentEvents,CappedBody,TooLarge}.java` (moved), `A/infrastructure/gateway/*`, `AT/support/OutsideToolServer.java` (new) |
| The request to the server | `A/domain/connector/ToolServer.java`, `A/infrastructure/connector/HttpToolServer.java` (new) |
| The tools offered | `A/domain/connector/{OfferedTools,DescriptionHash}.java` (new) |
| The conversion | `A/domain/connector/ConnectorResults.java` (new) |
| The lines | `A/domain/chat/audit/{ConnectorCallLine (new),AuditEvent,AuditLog}.java`, `AU/audit-event.schema.json`, `AU/sealing.json`, `AU/{tool-call-connector,tool-call-connector-error,refusal-connector}.json` (new), `conformance/README.md`, `PT/conformance/test_audit.py` |
| Admission | `ID/Principal.java`, `A/domain/airlock/AirlockAdmissionService.java` |
| The entry | `A/domain/connector/ConnectorEntry.java`, `A/infrastructure/connector/{ConnectorConfig,ConnectorProperties}.java` (new), `A/application/LendingController.java`, `A/infrastructure/lending/LendingPort.java`, `A/domain/chat/ExchangeTracing.java`, `apps/airlock/src/test/resources/documents-connector/` |
| Pages | `docs/connectors.md` (new), `docs/{install,lending,audit,security,observability,configuration,concepts}.md`, `README.md` (the index) |
| Chart | `aisolate/charts/aisolate`: `chart/values.yaml`, `chart/templates/_helpers.tpl`, `chart/templates/platform/controller/_settings.tpl`, `tests/chart/verify-render-invariants.sh`, `chart/README.md`, `chart/values.schema.json`, `chart/Chart.yaml` |
| Cluster check | `scripts/e2e-connector.py`, `scripts/connector_tool_server.py` (new) |

## Before Task 1

- [ ] `git fetch`; the branch is `feat/connector-pod` off `origin/main`; when `origin/main` moved, rebase onto it.
- [ ] `cm progress show`, then `cm progress task start <n>` before each task and `cm progress task done <n>` once it is
  reviewed and committed.
- [ ] The three open merge requests of the repository are Renovate's (!37, !50, !58). When one merges first and touches
  a lock file this branch also touched, rebase and keep both.
- [ ] Commit by path (`git commit -s <paths…>`), so that a commit holds its task's files alone.

---

### Task 1: The exchange at the identity provider, every case of section 4.4 *(guarantee: the tokens: what the identity provider gives and refuses)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `docker/keycloak/realm-acme.json`, `IDF/Keycloak.java`, `CONTRIBUTING.md` (the acme realm's people and its
  exchange client, in "Run it locally")
- Create: `AT/infrastructure/connector/KeycloakExchangeTest.java`

**Interfaces:**
- Produces, in the test realm `acme`:
  - `aisolate`: a confidential client, `secret` `aisolate-exchange-secret`, every flow off (standard, implicit, direct
    access grants, service accounts), `attributes {"standard.token.exchange.enabled": "true"}`, its
    `defaultClientScopes` the realm's seven defaults (`web-origins`, `acr`, `profile`, `roles`, `basic`, `email`,
    `aisolate`, as a client made in Keycloak's console gets them: without `aisolate` the exchange with no `audience`
    names no AIsolate audience, and the design measured that it does) and `archive-api`;
  - `aisolate-closed`: the same without the attribute, `secret` `aisolate-closed-secret`;
  - `archive-api` and `ledger-api`: confidential clients with every flow off, which nobody signs in to (the tool
    servers);
  - the client scope `archive-api`: `include.in.token.scope` `false`, one `oidc-audience-mapper`
    `archive-api-audience` with `included.client.audience` `archive-api`, `access.token.claim` `true`,
    `id.token.claim` `false`; in the realm's `clientScopes`, never in `defaultDefaultClientScopes`;
  - the person `paul` (`paul@example.com`, password `password`, realm role `employee`), whose sessions one test ends.
- Produces, in `IDF/Keycloak.java`: `public static final String IMAGE`, read from the first `FROM` line of
  `docker/keycloak/Dockerfile` (`quay.io/keycloak/keycloak:26.8.2` today), which `KEYCLOAK` runs;
  `public static String usersTokenEndpoint()` (`usersIssuerUri() + "/protocol/openid-connect/token"`).

- [ ] **Step 1: Write the failing test.** `KeycloakExchangeTest`, raw HTTP to `Keycloak.usersTokenEndpoint()`, each
  exchange a form of the five parameters of section 5.3 with `client_secret_basic`; tokens from `Tokens.forUser`
  (`acme-chat`) unless a case says otherwise. Payloads are read by Base64-decoding the JWT's middle part; no test prints
  a token.
  - `givenAPersonsTokenFromThePublicChatClient_whenExchangedForTheToolServersAudience_thenATokenForThatPersonMeantForTheServerAlone`:
    200; `issued_token_type` `urn:ietf:params:oauth:token-type:access_token`; the payload's `sub` and `email` are
    eric's, `realm_access.roles` holds `employee`, `azp` is `aisolate`, `aud` is `archive-api` alone (a string, or an
    array of that one); its `exp` is not after the person's token's.
  - `givenTheSameRequestWithoutTheAudienceParameter_whenExchanged_thenTheTokenNamesAIsolateToo`: 200; `aud` holds
    `aisolate`. (Why the connector always sends `audience` and refuses such a token.)
  - `givenARequestTheIdentityProviderRefuses_whenExchanged_thenRefusedWithItsStatus`, parameterized, each with its
    status: a wrong secret, 401; `audience` `ledger-api` (one the client may not ask for), 400; `audience`
    `nowhere-api` (none), 400; a token from `other-app` (no `aisolate` in its audience), 403; a token from
    `expiring-app` two seconds after it was issued (expired), 400; `subject_token` `not-a-token`, 400; the public
    client `acme-chat` asking for itself, with no secret, 400.
  - `givenTheClientWithoutTheSwitch_whenItExchanges_thenRefused400`: the admin API (`admin`/`admin` on the master
    realm) sets `standard.token.exchange.enabled` to `false` on `aisolate`, the exchange is answered 400, and a
    `finally` sets it back to `true`.
  - `givenAPersonWhoseSessionsEnded_whenTheirTokenStillWithinItsLifetimeIsExchanged_thenRefused400`: paul's token; the
    admin API's `POST /admin/realms/acme/users/{id}/logout`; the token's `exp` is still ahead; the exchange is 400.
  - `givenAWarmIdentityProvider_whenAPersonsTokenIsExchanged_thenItAnswersWithinTheConnectorsSecond`: one exchange
    first, then the second answers 200 within one second.
  - `givenTheProductsDockerfile_whenTheFixtureStarts_thenItRunsTheImageTheDockerfileBuildsFrom`:
    `Keycloak.KEYCLOAK.getDockerImageName()` equals the Dockerfile's `FROM` image.
- [ ] **Step 2: Run it to see it fail.** `./gradlew :apps:airlock:test --tests '*KeycloakExchangeTest'` → FAIL: the
  realm has no client `aisolate` (`unauthorized_client`, 401) and `Keycloak.IMAGE` does not exist.
- [ ] **Step 3: Write the realm's additions and the fixture's image** as the Interfaces say. The realm keeps every
  existing entry as it is.
- [ ] **Step 4: Run it to see it pass,** then `./gradlew :apps:airlock:test :apps:backend:test :apps:tool-server:test`
  → PASS: the other suites take the realm and the newer image. A case whose status differs from the design's table is
  not fixed by changing the expectation: stop and report it, since the design was proven against these statuses.
- [ ] **Step 5: Commit** `test: the identity provider's exchange, every case the design measured, on the product's image`.

### Task 2: The connector's exchange and its store *(guarantee: the tokens and the secret: the audience is always sent, a token that names AIsolate is never kept, nothing is written anywhere)*

**After:** Task 1

**Implementer:** Opus 5.5.

**Files:**
- Create: `A/domain/connector/ConnectorError.java`, `A/domain/connector/TokenExchange.java`,
  `A/domain/connector/Grant.java`, `A/domain/connector/Session.java`, `A/domain/connector/ExchangedTokens.java`,
  `A/infrastructure/connector/Rfc8693Exchange.java`, `A/infrastructure/connector/TokenEndpoint.java`,
  `A/infrastructure/connector/ConnectorHttp.java`, `AT/support/TokenEndpointStub.java`
- Test: `AT/domain/connector/ExchangedTokensTest.java`, `AT/infrastructure/connector/Rfc8693ExchangeTest.java`,
  `AT/infrastructure/connector/Rfc8693ExchangeKeycloakTest.java`

**Interfaces:**
- Produces:

```java
public enum ConnectorError {
  EXCHANGE_REFUSED, EXCHANGE_UNREACHABLE, SERVER_UNREACHABLE, SERVER_FAILED, SERVER_ERROR, UNREADABLE, TOO_LARGE;
  public String json();      // the line's word: exchange_refused, …
  public String sentence();  // Decision 13
}

public interface TokenExchange {
  /** Never throws for anything the identity provider or the network does. */
  Outcome exchange(String subjectToken);
  sealed interface Outcome permits Exchanged, Failed {}
  /** toString() names expiresAt alone. */
  record Exchanged(String token, Instant expiresAt) implements Outcome {}
  /** EXCHANGE_REFUSED or EXCHANGE_UNREACHABLE. */
  record Failed(ConnectorError error) implements Outcome {}
}

/** The handshake's outcome: the server's session id, or NONE when it gave none. */
public record Session(String id) { public static final Session NONE = new Session(null); }

/** A person's exchanged token for the tool server, with the handshake made with it; toString() names until alone. */
public final class Grant {
  public String token();
  public Instant until();
  public Session session();          // null: no handshake made with this token yet
  public void session(Session made);
  public void forgetSession();
}

public final class ExchangedTokens {
  public static final int CAPACITY = 1024;
  public static final Duration MARGIN = Duration.ofSeconds(5);
  public ExchangedTokens(TokenExchange exchange, String toolServer, int capacity, InstantSource clock);
  /** The person's grant, kept or exchanged now; error set when the exchange failed. */
  public Held held(String personToken, Instant personExpiry);
  public record Held(Grant grant, boolean kept, ConnectorError error) {}
}

public final class ConnectorHttp {
  /** HTTP/1.1, ProxySelector.getDefault() when set, Redirect.NEVER, connect timeout 1 s (Decision 8). */
  public static HttpClient client();
}

public final class TokenEndpoint {
  public static TokenEndpoint given(URI tokenUri);
  /** Reads token_endpoint from <issuer>/.well-known/openid-configuration once; asks again after a failure. */
  public static TokenEndpoint discovered(URI issuer, HttpClient http, JsonMapper json);
  /** Empty when it could not be had within the time left. */
  Optional<URI> uri(Duration within);
}

public final class Rfc8693Exchange implements TokenExchange {
  public static final Duration LIMIT = Duration.ofSeconds(1);
  public Rfc8693Exchange(HttpClient http, TokenEndpoint endpoint, String clientId, String clientSecret,
      String audience, Set<String> ownAudiences, Duration limit, JsonMapper json);
}
```

- Produces `AT/support/TokenEndpointStub`: a JDK `HttpServer` on `127.0.0.1`, which either forwards each request to
  `Keycloak.usersTokenEndpoint()` and returns its answer, or answers what a test sets (a status, a body, a delay, a
  redirect to another address); it counts requests and keeps, per request, the form's parameter names, its
  `audience`, and the header names. It never prints what it holds.

- [ ] **Step 1: Write the failing tests.**
  - `ExchangedTokensTest`, with a `TokenExchange` that counts and answers what each test sets, and a settable clock:
    - `givenAPersonsFirstRequest_whenHeld_thenExchangedAndKept` (one exchange, `kept` false), then
      `…whenHeldAgain_thenKeptWithoutAnotherExchange` (still one, `kept` true);
    - `givenTwoPeople_whenEachIsHeld_thenEachHasItsOwnGrant`, and two tokens that differ in their last character are
      two people;
    - `givenAnExchangedTokenThatOutlivesThePersonsToken_whenHeld_thenUntilIsFiveSecondsBeforeThePersonsExpiry`, and
      the converse (the exchanged one ends first);
    - `givenAGrantPastItsUntil_whenHeld_thenExchangedAnew`;
    - `givenAFailedExchange_whenHeldTwice_thenTwoExchangesAndNothingKept`, its `error` the exchange's word;
    - `givenAStoreOfThree_whenAFourthPersonIsHeld_thenTheEntryThatEndsSoonestGoes` (and the store holds three);
    - `givenTwoThreadsForOnePersonWithNothingKept_whenBothAreHeldAtOnce_thenBothHaveAGrantAndOneEntryIsKept`
      (Review Focus 3);
    - `givenTheStore_whenItsKeysAreRead_thenEachIsTheTokensSha256AndTheToolServerAndNoToken` (through a package-private
      `keys()`), and `toString()` of the store, a `Grant` and an `Exchanged` holds no token.
  - `Rfc8693ExchangeTest`, against `TokenEndpointStub` answering as each test sets, `LIMIT` replaced by 200 ms where a
    test waits:
    - `givenAnExchange_whenSent_thenThePostHoldsTheFiveParametersAndNoOther`: names exactly `grant_type`,
      `subject_token`, `subject_token_type`, `requested_token_type`, `audience`; values as section 5.3 and
      `audience` the configured one; `Authorization` is `Basic` of the form-encoded id and secret; no header whose
      name starts with `AIsolate-`, no `traceparent`, no `baggage`;
    - `givenA200WithATokenForTheAudience_whenExchanged_thenExchangedWithItsExp`;
    - `givenA200WhoseTokenNamesAnAudienceThePodAccepts_whenExchanged_thenExchangeRefused`, parameterized: `aud`
      `["archive-api","aisolate"]`, `"aisolate"`, `["aisolate"]`;
    - `givenA200WhoseTokenDoesNotNameTheToolServer_whenExchanged_thenExchangeRefused`;
    - `givenARefusal_whenExchanged_thenExchangeRefused`, parameterized 400, 401, 403;
    - `givenAnAnswerThatIsNoToken_whenExchanged_thenExchangeUnreachable`, parameterized: 500, 404, a 302 (and the
      address it names received nothing), a 200 that is no JSON, one without `access_token`, one whose token is no JWT,
      one whose payload has no numeric `exp`;
    - `givenAnIdentityProviderThatDoesNotAnswerInTime_whenExchanged_thenExchangeUnreachableWithinTheLimit` (returns
      within the limit and 200 ms), and `givenNoListener_whenExchanged_thenExchangeUnreachable`;
    - `givenAnIssuer_whenTheEndpointIsDiscovered_thenItsTokenEndpointIsUsedAndDiscoveryIsAskedOnce` (two exchanges, one
      discovery request), `givenADiscoveryThatFails_whenExchangedTwice_thenUnreachableThenAskedAgain`, and
      `givenADiscoveredEndpointOfAnotherScheme_whenExchanged_thenExchangeUnreachable` (an `http` endpoint for an
      `https` issuer);
    - `givenEveryCaseAbove_whenTheirLogIsRead_thenItHoldsNoTokenSecretOrBody`, with `OutputCaptureExtension`: neither
      the subject token, the exchanged token, the secret nor a body's marker appears, and each failure logged one line
      with its word.
  - `Rfc8693ExchangeKeycloakTest`, against the realm of Task 1 through `TokenEndpointStub` forwarding to Keycloak, the
    client `aisolate` with `aisolate-exchange-secret`, the audience `archive-api`, the pod's audiences `{aisolate}`:
    - `givenAPersonsToken_whenExchanged_thenATokenForThatPersonMeantForTheToolServer` (payload `sub` eric's, `azp`
      `aisolate`, `aud` `archive-api`, `expiresAt` not after eric's token's `exp`), and the stub saw `audience`
      `archive-api` on the request;
    - `givenWhatTheIdentityProviderRefuses_whenExchanged_thenExchangeRefused`, parameterized: a wrong secret, the
      audience `ledger-api`, a token of `other-app`, paul's token after his sessions ended;
    - `givenAToolServerWhoseAudienceIsAIsolatesOwn_whenExchanged_thenExchangeRefused`: the audience `aisolate`,
      whatever Keycloak answers, is never an `Exchanged`.
- [ ] **Step 2: Run them to see them fail.** `./gradlew :apps:airlock:test --tests '*ExchangedTokensTest' --tests
  '*Rfc8693Exchange*'` → compilation failure: the types do not exist.
- [ ] **Step 3: Implement** the types as the Interfaces and Decisions 5 to 8 say. The exchange is sent with
  `sendAsync`, waited for with `get(remaining)` and cancelled at the limit, as `HttpLenders` does; the form is encoded
  with `URLEncoder` in UTF-8; the payload is read by Base64URL-decoding the JWT's second part with Jackson; a
  failure is logged once at `warn` by its word alone (`the connector's exchange ended exchange_refused`), never with a
  cause, a status body or a URI's query. `ExchangedTokens` keeps a `ConcurrentHashMap` and evicts under a lock when
  past capacity.
- [ ] **Step 4: Run them to see them pass.** Same command → PASS.
- [ ] **Step 5: Commit** `feat: a connector exchanges a person's token for one meant for its tool server, and keeps it in memory`.

### Task 3: The token endpoint in the controller *(guarantee: the network paths: the identity provider the connector reaches)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `C/render/ControllerProperties.java`, `C/render/Renderer.java`
- Test: `CT/render/RendererTest.java`, `CT/render/ControllerPropertiesTest.java` (or the test that binds the settings
  today)

**Interfaces:**
- Produces: `ControllerProperties.Identity(String issuerUri, String jwkSetUri, String rolesClaim, Map<String, Object>
  egress, String tokenUri)`, the four-argument constructor kept with `tokenUri` null; bound from the settings' key
  `identity.tokenUri`. The connector's env gains `AISOLATE_CONNECTOR_TOKEN_URI` when `tokenUri` is not blank.

- [ ] **Step 1: Write the failing tests** in `RendererTest`:
  - `givenATokenUri_whenAConnectorIsRendered_thenItsPodIsGivenIt`;
  - `givenATokenUri_whenAChatVersionAndAGatewayAreRendered_thenNeitherPodIsGivenIt`;
  - `givenNoTokenUri_whenAConnectorIsRendered_thenItsPodHasNoTokenUriVariable`;
  - `givenATokenUriWhoseHostAloneIsProxied_whenAConnectorIsRendered_thenItsPolicyReachesTheEgressProxy`;
  - `givenAnUnproxiedTokenUriHost_whenTheProxyIsRendered_thenTheHostIsAmongTheJvmsNonProxyHosts`;
  and in the binding test, `givenTheSettingsTokenUri_whenBound_thenIdentityHoldsIt`.
- [ ] **Step 2: Run them to see them fail.** `./gradlew :apps:controller:test --tests '*RendererTest' --tests
  '*ControllerProperties*'` → FAIL.
- [ ] **Step 3: Implement.** `buildConnectorEnv` adds the variable after `AISOLATE_CONNECTOR_AUDIENCE`;
  `reachesThroughProxy` and `buildProxyEnv` read `tokenUri` beside `issuerUri` and `jwkSetUri`.
- [ ] **Step 4: Run** `./gradlew :apps:controller:test` → PASS, `expected/release.yaml` unchanged (it sets no
  `tokenUri`).
- [ ] **Step 5: Commit** `feat: the controller gives a connector's pod the identity provider's token endpoint`.

### Task 4: The fake tool server, and the gateway's stream readers shared

**After:** Task 1

**Implementer:** Opus 5.5 (the fake is the oracle of every later security test).

**Files:**
- Move: `A/infrastructure/gateway/Watchdog.java` → `A/infrastructure/http/Watchdog.java`; `OpenAiForward.Events` →
  `A/infrastructure/http/ServerSentEvents.java`; `OpenAiForward.Capped` → `A/infrastructure/http/CappedBody.java`; its
  `TooLarge` → `A/infrastructure/http/TooLarge.java`; each public, its behaviour unchanged
- Modify: `A/infrastructure/gateway/{OpenAiForward,BedrockRoute}.java` and the gateway's tests' imports
- Create: `AT/support/OutsideToolServer.java`
- Test: `AT/infrastructure/http/ServerSentEventsTest.java`, `AT/support/OutsideToolServerTest.java`

**Interfaces:**
- Produces `ServerSentEvents(InputStream in, long limit)`, `String next(Runnable sign) throws IOException` (null at the
  stream's end; `TooLarge` past the limit, counted over every line since the last event); `CappedBody(long limit)`
  (`HttpResponse.BodySubscriber<byte[]>`, null past the limit); `Watchdog` as it is.
- Produces `OutsideToolServer` (a JDK `HttpServer` on `127.0.0.1`, path `/mcp`, MCP 2025-06-18):

```java
public static OutsideToolServer start(TokenCheck check);
public URI url();
public record TokenCheck(...) {
  /** Verified against the realm's keys; aud must hold audience and not aisolate; azp must be client. */
  public static TokenCheck keycloak(String jwkSetUri, String issuer, String audience, String client);
  public static TokenCheck anyBearer();
}
/** One request as received: never printed. */
public record Received(String method, String tool, Map<String, List<String>> headers, JsonNode body,
    String subject, List<String> audience, String client, boolean refused) {}
public List<Received> received();
public List<String> acceptedTokens();   // for the measured test's search, never printed
public void reset();
public void sessions(boolean give); public void forgetSessions();
public void unmark(String tool); public void pageSize(int tools); public void repeatCursor(boolean repeat);
public void delay(Duration slow);       // slow_search's answer
public void listDelay(Duration slow);   // each initialize and each tools/list page
public void redirectTo(URI other);
public void listStatus(int status); public void protocolVersion(String answered);
```

  Its tools, each named for its case, in this order (`readOnlyHint` `true` unless the table says otherwise):

  | Tool | Answer |
  |---|---|
  | `search_minutes` | `structuredContent` `{"minutes": [3 flat records]}` and its JSON as one text block |
  | `list_minutes` | one text block: a JSON array of 3 flat records, one holding `78000.00` and one a missing key |
  | `minute_record` | one text block: one flat record |
  | `read_minute` | one text block of prose |
  | `minute_pages` | three text blocks |
  | `minute_scan` | an image block and a text block |
  | `scan_only` | an image block alone |
  | `nested_minutes` | a text block: records, one holding an object |
  | `own_minutes` | a text block: records with a key `self` |
  | `many_minutes` | a text block: 150 flat records |
  | `wide_minutes` | a text block: records with 51 keys |
  | `long_minute` | one text block of 40,000 characters |
  | `failing_search` | `isError: true`, its text holding the marker `SERVER-ERROR-TEXT` |
  | `broken_search` | a JSON-RPC error whose message holds `SERVER-ERROR-TEXT` and quotes the request's `Authorization` |
  | `slow_search` | answers after `delay` |
  | `huge_search` | a text block of 300,000 bytes |
  | `moved_search` | `302` to `redirectTo` |
  | `asking_search` | an event stream: a `sampling/createMessage` request, a notification, then the response |
  | `garbled_search` | `200`, `application/json`, a body that is no JSON |
  | `unmarked_search` | no `annotations` |
  | `writing_search` | `readOnlyHint: false` |
  | `verbose_search` | a description of 4,001 characters |
  | `not_lent_search` | listed and in the version's tools, lent to nobody |

  With `TokenCheck.keycloak`, a request whose token fails the check is answered 401 and recorded `refused`; it
  answers `initialize` with `2025-06-18` (or `protocolVersion`), an `Mcp-Session-Id` of 32 random hex characters when
  `sessions(true)`, and 404 to a request whose session it forgot; `notifications/initialized` with 202; a response to
  its own request with 202, recorded.

- [ ] **Step 1: Write the failing tests.** `ServerSentEventsTest` (moved from what `OpenAiForward`'s tests prove of
  `Events`, plus): `givenDataLinesSplitAcrossEvents_whenRead_thenEachEventsDataJoinedByLineBreaks`,
  `givenLinesEndedByCrLfCrAndLf_whenRead_thenEachEnds`, `givenACommentOnlyEvent_whenRead_thenSkipped`,
  `givenAnEventPastTheLimit_whenRead_thenTooLarge`. `OutsideToolServerTest`, with `TokenCheck.keycloak` on the realm of
  Task 1: `givenAPersonsAIsolateToken_whenSent_then401AndRecordedRefused`,
  `givenAnExchangedTokenForArchiveApi_whenSent_thenAnsweredAndItsSubjectRecorded` (exchanged with the raw form of
  Task 1), `givenATokenForLedgerApi_whenSent_then401`.
- [ ] **Step 2: Run them to see them fail.** `./gradlew :apps:airlock:test --tests '*ServerSentEventsTest' --tests
  '*OutsideToolServerTest'` → compilation failure.
- [ ] **Step 3: Move the readers and write the fake.**
- [ ] **Step 4: Run** `./gradlew :apps:airlock:test --tests '*ServerSentEventsTest' --tests '*OutsideToolServerTest'
  --tests '*Gateway*' --tests '*OpenAiForward*' --tests '*Bedrock*'` → PASS: the gateway is unchanged.
- [ ] **Step 5: Commit** `refactor: the gateway's stream readers move to infrastructure/http` (the move alone), then
  `test: a fake outside tool server with a tool for each case of the connectors' design`.

### Task 5: The request to the tool server *(guarantee: the tokens and the network: what goes to the server, where, and nothing else)*

**After:** Task 2, Task 4

**Implementer:** Opus 5.5.

**Files:**
- Create: `A/domain/connector/ToolServer.java`, `A/infrastructure/connector/HttpToolServer.java`
- Test: `AT/infrastructure/connector/HttpToolServerTest.java`

**Interfaces:**
- Consumes: `Grant`, `Session`, `ConnectorError`, `ConnectorHttp.client()` (Task 2); `ServerSentEvents`,
  `CappedBody`, `Watchdog`, `OutsideToolServer` (Task 4).
- Produces:

```java
public interface ToolServer {
  int MAX_PAGES = 10;
  /** The server's tools for this grant's person, every page up to ten, the handshake first when none was made. */
  Listing list(Grant grant);
  /** tools/call with the arguments as given and no _meta. */
  Called call(Grant grant, String tool, Map<String, Object> arguments);

  /** A tool as the server listed it, each part as it wrote it (null when absent). */
  record ListedTool(String name, JsonNode description, JsonNode inputSchema, JsonNode annotations) {}
  sealed interface Listing permits Listed, ListFailed {}
  /** cut: the server had more than ten pages, or repeated a cursor. */
  record Listed(List<ListedTool> tools, int pages, boolean cut) implements Listing {}
  /** SERVER_UNREACHABLE or SERVER_FAILED. */
  record ListFailed(ConnectorError error) implements Listing {}
  sealed interface Called permits Answered, CallFailed {}
  /** The JSON-RPC result, an object, for the conversion. */
  record Answered(JsonNode result) implements Called {}
  /** SERVER_UNREACHABLE, SERVER_FAILED, SERVER_ERROR (a JSON-RPC error), UNREADABLE or TOO_LARGE. */
  record CallFailed(ConnectorError error) implements Called {}
}

public final class HttpToolServer implements ToolServer {
  public record Limits(Duration list, Duration call) {
    public static final Limits FIXED = new Limits(Duration.ofMillis(1500), Duration.ofSeconds(15));
  }
  public HttpToolServer(HttpClient http, URI endpoint, long maxAnswerBytes, Limits limits, JsonMapper json);
}
```

- [ ] **Step 1: Write the failing tests** in `HttpToolServerTest`, against `OutsideToolServer` with
  `TokenCheck.anyBearer()`, `Limits(300 ms, 600 ms)` where a test waits, `maxAnswerBytes` 65,536 where a test needs a
  small one:
  - The handshake and the session:
    `givenAServerThatGivesASession_whenTwoRequestsGoWithOneGrant_thenOneHandshakeAndBothCarryTheSession`;
    `givenAServerThatGivesNone_whenTwoRequestsGo_thenOneHandshakeAndNoSessionHeader`;
    `givenAServerThatAnswersAnotherProtocolVersion_whenListed_thenServerFailed`;
    `givenAServerThatForgotTheSession_whenListed_thenServerFailedTheSessionDroppedAndTheNextRequestHandshakesAnew`
    (Review Focus 1: the failed request is not sent again).
  - What is sent: `givenAListAndACall_whenSent_thenEachRequestCarriesTheGrantsTokenAndTheProtocolsHeadersAlone`: every
    header name is one of `Authorization`, `Content-Type`, `Accept`, `MCP-Protocol-Version` (not on `initialize`),
    `Mcp-Session-Id`, `traceparent` and those the JDK adds (`Host`, `Content-Length`, `Connection`, `User-Agent`);
    `Authorization` is `Bearer ` and the grant's token; `Accept` is `application/json, text/event-stream`;
    `givenACurrentSpanWithTraceState_whenARequestIsSent_thenItCarriesTraceparentAlone` (no `tracestate`, no `baggage`);
    `givenACallWithExactDecimalsANestedObjectAndNonAsciiText_whenSent_thenTheServerReadsTheSameValuesAndNoMeta`
    (Review Focus 4: `params` is `{"name", "arguments"}` and nothing else, `1.50` arrives as `1.50`).
  - The answers: `givenAJsonAnswer_whenCalled_thenAnsweredWithItsResult` (`search_minutes`);
    `givenAnEventStreamAnswer_whenCalled_thenAnswered`;
    `givenAStreamWithARequestOfTheServersAndANotification_whenCalled_thenTheServersRequestIsAnswered32601AndTheCallAnswered`
    (Review Focus 5); `givenAStreamThatEndsWithoutTheResponse_whenCalled_thenUnreadableWithinTheLimit`;
    `givenAJsonRpcError_whenCalled_thenServerError` (`broken_search`);
    `givenABodyThatIsNoJson_whenCalled_thenUnreadable` (`garbled_search`);
    `givenAnAnswerPastTheBound_whenCalled_thenTooLargeAndNoMoreThanTheBoundRead` (`huge_search`);
    `givenARedirect_whenCalled_thenServerFailedAndTheOtherAddressReceivedNothing` (`moved_search` to a second fake);
    `givenAStatusOtherThan200_whenListed_thenServerFailed`, parameterized 401, 404 (no session), 500.
  - The limits: `givenASlowCall_whenCalled_thenServerUnreachableWithinTheCallLimit` (`slow_search`);
    `givenASlowHandshake_whenListed_thenServerUnreachableWithinTheListLimit` (`listDelay` past the limit);
    `givenRequestsThatEachTakeAThirdOfTheListLimit_whenTheHandshakeAndThreePagesGo_thenServerUnreachable`
    (`listDelay` a third of it, pages of ten over 25 tools: the one limit holds for the handshake and every page);
    `givenNoListener_whenListed_thenServerUnreachable`;
    `givenTheFixedLimits_whenRead_thenOneAndAHalfSecondsAndFifteen`.
  - The pages: `givenTwentyFiveToolsInPagesOfTen_whenListed_thenAllTwentyFiveFromThreePages`;
    `givenTwelvePagesOfOne_whenListed_thenTenPagesAndCut`; `givenACursorThatRepeats_whenListed_thenStopsAndCut`
    (Review Focus 2).
  - `givenEveryCaseAbove_whenTheirLogIsRead_thenItHoldsNoTokenNoSessionIdAndNoServerText` (`OutputCaptureExtension`:
    no grant token, no `Mcp-Session-Id` value, no `SERVER-ERROR-TEXT`).
- [ ] **Step 2: Run them to see them fail.** `./gradlew :apps:airlock:test --tests '*HttpToolServerTest'` →
  compilation failure.
- [ ] **Step 3: Implement** Decisions 9 to 12. Each request is built from a `LinkedHashMap` written by the mapper, ids
  from an `AtomicLong`; the headers are the grant's, the protocol's and `traceparent` read from the current span with
  `W3CTraceContextPropagator` (and its `tracestate` dropped); a JSON answer is read with `CappedBody`, a stream with
  `ServerSentEvents` under a `Watchdog` set to the deadline, closed once the response came; a header value the JDK
  refuses becomes `SERVER_FAILED` with no cause. Each failure is logged once at `warn` by its method and word alone
  (`the tool server's tools/call ended server_error`).
- [ ] **Step 4: Run them to see them pass.** Same command → PASS.
- [ ] **Step 5: Commit** `feat: a connector asks its tool server over MCP 2025-06-18, as the person, following no redirect`.

### Task 6: The tools offered: the read-only mark *(guarantee: authorization: only a tool the server marks read-only is offered or called)*

**After:** Task 5

**Implementer:** Opus 5.5.

**Files:**
- Create: `A/domain/connector/OfferedTools.java`, `A/domain/connector/DescriptionHash.java`
- Test: `AT/domain/connector/OfferedToolsTest.java`, `AT/domain/connector/DescriptionHashTest.java`

**Interfaces:**
- Consumes: `ToolServer.ListedTool` (Task 5).
- Produces:

```java
public final class OfferedTools {
  public static final int MAX_DESCRIPTION = 4000;
  public static final String LEFT_OUT = "aisolate.connector.tools.left.out";
  public OfferedTools(MeterRegistry meters);
  /** Lent ∩ the version's tools, in the lending's order, each listed by the server with the mark and valid. */
  public Offer offer(AirlockDefinition connector, List<String> lent, List<ToolServer.ListedTool> listed);
  public record Offer(List<Offered> tools) { public Optional<Offered> find(String name); }
  /** description "" when the server gave none. */
  public record Offered(String name, String description, JsonNode inputSchema, String descriptionHash) {}
}

public final class DescriptionHash {
  public static String of(String name, JsonNode description, JsonNode inputSchema);
}
```

- [ ] **Step 1: Write the failing tests.**
  - `OfferedToolsTest`:
    - `givenLentListedAndMarkedTools_whenOffered_thenInTheLendingsOrderWithTheServersDescriptionAndSchema`;
    - `givenAMarkThatIsNotTrue_whenOffered_thenLeftOutUnmarked`, parameterized: no `annotations`, no `readOnlyHint`,
      `false`, the text `"true"`, `1`;
    - `givenAToolThatIsNoToolOfTheProtocol_whenOffered_thenLeftOutInvalid`, parameterized: a name outside MCP's
      grammar (`DoorRequest.isToolName`), no `inputSchema`, an `inputSchema` whose `type` is not `object`, a
      description that is no text, a description of 4,001 characters;
    - `givenADescriptionOfExactlyFourThousandCharacters_whenOffered_thenOffered`, and one with no description is
      offered with `""`;
    - `givenALentToolTheServerDoesNotList_whenOffered_thenLeftOutUnlisted`;
    - `givenAToolTheServerListsThatIsNotLentOrNotTheVersions_whenOffered_thenNeitherOfferedNorCounted`;
    - `givenANameListedTwice_whenOffered_thenTheFirst`;
    - `givenLeftOutTools_whenOfferedTwice_thenCountedEachTimeAndWarnedOncePerToolAndReason` (the counter's tags
      `airlock`, `version`, `tool`, `reason`; `OutputCaptureExtension` holds one line per tool and reason).
  - `DescriptionHashTest`: `givenAListedTool_whenHashed_thenTheSha256OfItsCanonicalJson`: for `search_minutes`,
    `Searches the minutes.`, `{"type":"object","properties":{"query":{"type":"string"}}}`, the hash is the SHA-256 of
    `{"description":"Searches the minutes.","inputSchema":{"properties":{"query":{"type":"string"}},"type":"object"},"name":"search_minutes"}`,
    computed in the test with `MessageDigest`; `givenTheSameToolWithItsKeysReordered_whenHashed_thenTheSameHash`;
    `givenNoDescription_whenHashed_thenItIsNull`; `givenADecimalInTheSchema_whenHashed_thenWrittenAsListed` (`1.50`).
- [ ] **Step 2: Run them to see them fail.** `./gradlew :apps:airlock:test --tests '*OfferedToolsTest' --tests
  '*DescriptionHashTest'` → compilation failure.
- [ ] **Step 3: Implement** Decision 18, and `DescriptionHash` with a mapper that sorts map entries and writes
  `BigDecimal` as plain, reading the tool's parts exactly (decimals as `BigDecimal`).
- [ ] **Step 4: Run them to see them pass.** Same command → PASS.
- [ ] **Step 5: Commit** `feat: a connector offers only the tools its server marks read-only, and counts those it leaves out`.

### Task 7: What comes back: rows or passages *(guarantee: nothing from the server sets one of AIsolate's marks, and its error text goes nowhere)*

**After:** Task 2

**Implementer:** Opus 5.5.

**Files:**
- Create: `A/domain/connector/ConnectorResults.java`
- Test: `AT/domain/connector/ConnectorResultsTest.java`

**Interfaces:**
- Consumes: `ConnectorError` (Task 2); `RowsHash.of` (existing).
- Produces:

```java
public final class ConnectorResults {
  public static final int MAX_ROWS = 100, MAX_COLUMNS = 50, MAX_KEY = 64, MAX_PASSAGES = 20, MAX_CHARACTERS = 32_000;
  public static final Set<String> RESERVED = Set.of("self");
  public static Converted convert(String tool, String toolServer, JsonNode result);
  /** The empty result's text (Decision 14). */
  public static String empty(String tool, String toolServer);
  public sealed interface Converted permits Rows, Passages, Failed {}
  /** text: the result's JSON as the borrower gets it; structured: its parse. */
  public record Rows(String text, Map<String, Object> structured, int rows, String rowsHash, boolean truncated)
      implements Converted {}
  public record Passages(String text, Map<String, Object> structured, int passages, String rowsHash,
      boolean truncated) implements Converted {}
  /** SERVER_ERROR (isError) or UNREADABLE (no result of the protocol). */
  public record Failed(ConnectorError error) implements Converted {}
}
```

- [ ] **Step 1: Write the failing tests** in `ConnectorResultsTest`, the results written as JSON in the test, parsed
  with exact decimals:
  - Rows: `givenAnArrayOfFlatRecords_whenConverted_thenRowsInTheOrderTheKeysWereFirstSeen` (the whole text asserted:
    `{"entity":"list_minutes","row_count":3,"columns":[…],"rows":[…],"truncated":false,"labels":null,"data_source":"archive"}`,
    a missing key `null`, `78000.00` written `78000.00`, the text `"78000.00"` still a text, and no `rule_version`,
    `rules`, `sql_hash` or `obligations_hash` key); `givenOneFlatRecord_whenConverted_thenOneRow`;
    `givenAnObjectWithOneMemberHoldingRecords_whenConverted_thenItsRecordsAreTheRows`;
    `givenAnEmptyArray_whenConverted_thenRowsOfNone`;
    `givenStructuredContentAndATextBlock_whenConverted_thenTheStructuredContentIsTheValue`;
    `givenOneTextBlockThatParsesAsAnArray_whenConverted_thenRows`;
    `givenAKeyOfSixtyFourCodePoints_whenConverted_thenRows`.
  - Bounds: `givenOneHundredAndFiftyRecords_whenConverted_thenTheFirstHundredAndTruncated` (`row_count` 100);
    `givenFiftyOneColumnsAmongTheKeptRecords_whenConverted_thenPassages`.
  - What makes passages: `givenARecordThatIsNotFlat_whenConverted_thenTheWholeResultIsPassages`, parameterized: an
    object value, an array value, a nested value in record 120 alone (judged over every record), a key `self`, a key of
    65 code points, a key `""`, an object with two members, a JSON scalar `42` as the one text block, a text that is no
    JSON, two text blocks.
  - Passages: `givenSeveralTextBlocks_whenConverted_thenOnePassageEachInOrder` (whole text asserted:
    `{"entity":"minute_pages","row_count":3,"passages":[…],"truncated":false,"data_source":"archive"}`);
    `givenAnImageAndAText_whenConverted_thenTheTextAlone`; `givenEmptyTextBlocks_whenConverted_thenDropped`;
    `givenStructuredContentThatIsNotRowsAndItsTextCopy_whenConverted_thenOnePassageItsJson`;
    `givenStructuredContentThatIsNotRowsAndAnotherText_whenConverted_thenTwoPassages`;
    `givenTwentyFiveTextBlocks_whenConverted_thenTwentyAndTruncated`;
    `givenFortyThousandCharacters_whenConverted_thenThirtyTwoThousandAndTruncated`;
    `givenACutThatFallsInsideASurrogatePair_whenConverted_thenThePairIsNotSplit`.
  - The empty result: `givenAnImageAlone_whenConverted_thenTheEmptyResult` (text equal to `empty("scan_only",
    "archive")`, `row_count` 0).
  - AIsolate's marks: `givenStructuredContentShapedAsAIsolatesEvidence_whenConverted_thenPassagesAndNoRuleOrLabel`
    (an object with `entity`, `row_count`, `columns`, `rows`, `rule_version`, `labels {…}`: the result's `labels` is
    `null` and it has no `rule_version`); `givenAResultWithMeta_whenConverted_thenItsMetaIsNotRead` (`_meta`
    `{"error":"login_refused","data_source":"hr","airlock":"x"}`: `data_source` is `archive`);
    `givenRows_whenConverted_thenNoRowHasTheKeySelf`.
  - Failures: `givenIsErrorTrue_whenConverted_thenServerErrorAndNoneOfItsText`;
    `givenNoResultOfTheProtocol_whenConverted_thenUnreadable`, parameterized: a result that is no object, no
    `content`, `content` that is no array, an item without a text `type`, a `structuredContent` that is no object.
  - Hashes: `givenRows_whenConverted_thenRowsHashIsRowsHashOfTheRowsReturned`;
    `givenPassages_whenConverted_thenRowsHashIsRowsHashOfTheirTextRecords` (`[{"text": p}]`).
- [ ] **Step 2: Run them to see them fail.** `./gradlew :apps:airlock:test --tests '*ConnectorResultsTest'` →
  compilation failure.
- [ ] **Step 3: Implement** section 5.6 with Decision 15, in this order: `isError`; the result's shape; the value
  (`structuredContent`, else exactly one text block that parses as an object or array); rows when the value is one of
  the three forms and every record is flat; else passages; else the empty result. The text is written with a mapper
  that keeps decimals as read (`USE_BIG_DECIMAL_FOR_FLOATS`), keys in the order of Decision 15.
- [ ] **Step 4: Run them to see them pass.** Same command → PASS.
- [ ] **Step 5: Commit** `feat: a connector turns its server's answer into rows or passages, within their bounds`.

### Task 8: The connector's lines *(guarantee: the audit trail, and what leaves in clear)*

**After:** Task 2

**Implementer:** Opus 5.5.

**Files:**
- Create: `A/domain/chat/audit/ConnectorCallLine.java`, `AU/tool-call-connector.json`,
  `AU/tool-call-connector-error.json`, `AU/refusal-connector.json`
- Modify: `A/domain/chat/audit/AuditEvent.java` (and its six other constructor calls), `A/domain/chat/audit/AuditLog.java`,
  `AU/audit-event.schema.json`, `AU/sealing.json`, `conformance/README.md`, `PT/conformance/test_audit.py`
- Test: `AT/domain/chat/audit/ConnectorCallLineTest.java`, `AT/domain/chat/AuditConformanceTest.java`,
  `AT/domain/chat/audit/SealingConformanceTest.java` (runs the new case), `PT/conformance/test_sealing.py` (runs it)

**Interfaces:**
- Consumes: `ConnectorError` (Task 2); `Borrower`, `AuditSeal`, `RowsHash` (existing).
- Produces:

```java
/** A connector's call: event tool_call; keys ts, event, trace_id, space, airlock, version, revision, user, client,
 *  borrower, text, tool_server, outcome, tools, duration_ms (sealed last). */
public record ConnectorCallLine(Instant ts, String traceId, String space, String airlock, String version,
    String revision, String user, String client, Borrower borrower, String toolServer, AuditEvent.Outcome outcome,
    List<Tool> tools, long durationMs) {
  /** Every key always written (Decision 16). */
  public record Tool(String name, Map<String, Object> args, String dataSource, Integer rows, Integer passages,
      String ruleVersion, List<String> rules, String obligationsHash, String sqlHash, String rowsHash,
      Boolean truncated, String descriptionHash, String error) {
    public static Tool rows(String name, Map<String, Object> args, String toolServer, int rows, String rowsHash,
        boolean truncated, String descriptionHash);
    public static Tool passages(String name, Map<String, Object> args, String toolServer, int passages,
        String rowsHash, boolean truncated, String descriptionHash);
    /** rows, passages, rows_hash and truncated null; args null when the call was not sent (Decision 16);
     *  descriptionHash null before the list. */
    public static Tool failed(String name, Map<String, Object> args, String toolServer, String descriptionHash,
        ConnectorError error);
  }
  /** IllegalArgumentException: other than one call, no borrower or tool server, an outcome other than answered or error. */
}
```

  `AuditEvent` gains `@JsonInclude(NON_NULL) String toolServer` right after `conversation` (`AuditSeal` puts `text`
  after `conversation`, so `tool_server` follows `text`), null on every line but a connector's refusal, and:

```java
/** reason role, client, tool or limit, else IllegalArgumentException; borrower and toolServer required. */
public static AuditEvent connectorRefusal(Instant began, String traceId, String space, String airlock,
    String version, String revision, String user, String client, Borrower borrower, String toolServer, String tool,
    Map<String, Object> arguments, String reason, long durationMs);
```

  `AuditLog.record(ConnectorCallLine line, SealingKey key)`: written by the one writer, as a `tool_call` line is;
  counted in `aisolate.lending.calls` by `airlock`, `version`, `borrower`, `tool`, `outcome`. A connector's refusal is
  counted in `aisolate.refusals` and `aisolate.lending.refusals` as any lending refusal.
- Produces, in the schema: the property `tool_server` (`{"type": "string", "pattern": "^[a-z0-9]([a-z0-9-]*[a-z0-9])?$"}`
  as `Names.DATA_SOURCE_ID_RULE` allows, with its description) right after `text`; in `tools.items`, `passages`
  (`["integer","null"]`, minimum 0) right after `rows`, then `truncated` (`["boolean","null"]`) and `description_hash`
  (`["string","null"]`, 64 lower-case hex) right after `rows_hash`; `error` gains the seven words; and in `allOf`:
  1. `tool_server` requires `borrower`, and an `event` of `tool_call` or `refusal`;
  2. a `tool_call` with `tool_server`: each entry requires `passages`, `truncated` and `description_hash`, holds
     `rule_version`, `rules`, `obligations_hash` and `sql_hash` `null`; answered, `error` null and exactly one of
     `rows` and `passages` an integer; an error, `rows`, `passages`, `rows_hash` and `truncated` null, `error` one of
     the seven words, and `args` null for `exchange_refused` and `exchange_unreachable` (a call never sent);
  3. a line without `tool_server`: no entry has `passages`, `truncated` or `description_hash`; the existing rule for
     a `tool_call` error (`login_refused`, `unreachable`, `failed`) applies to it alone;
  4. a `refusal` with `borrower`: reason `role`, `tester`, `tool` or `limit` without `tool_server`; `role`, `client`,
     `tool` or `limit` with it.
  The schema's description says where `tool_server` is and what a connector's entry holds.

- [ ] **Step 1: Write the failing tests.**
  - `ConnectorCallLineTest`: `givenAConnectorsCall_whenWrittenClear_thenItsKeysInTheSchemasOrder` (the exact line
    for a rows call, through `AuditLog` without an ingest);
    `givenAFailedCall_whenWritten_thenItsWordAndItsArgsWhenSent`, parameterized over the seven words (`args` null for
    the two exchange words, held and sealed for the others); `givenALineWithoutABorrowerOrAToolServer_whenBuilt_thenRefused`;
    `givenAConnectorsRefusal_whenWrittenClear_thenToolServerFollowsText`;
    `givenAReasonOutsideTheConnectorsFour_whenARefusalIsBuilt_thenRefused` (`tester`);
    `givenAConnectorsCall_whenRecorded_thenCountedAsALendingCall`.
  - The three examples, each the exact line `AuditLog` writes clear: `tool-call-connector.json` (a rows call,
    `borrower` `planning/workforce-cost/v1`, `tool_server` `archive`, `rows` 3, `passages` null, `truncated` false,
    a `description_hash`); `tool-call-connector-error.json` (`server_error`, `description_hash` set);
    `refusal-connector.json` (reason `client`). `AuditConformanceTest` records each through `ConnectorCallLine` or
    `AuditEvent.connectorRefusal` (a line with `tool_server` is a connector's) and checks the clear and the sealed
    keys as it checks the others; its forbidden cases, and `test_audit.py`'s, gain: a `client` refusal at the lending
    entry without `tool_server` (kept), a connector's refusal for `tester`, `tool_server` on an exchange's line,
    `tool_server` without `borrower`, a connector's entry keys on a lent call's line, a connector's word on a lent
    call's line, `failed` on a connector's line, a connector's call with a `rule_version`, a connector's answered call
    with both `rows` and `passages`.
  - `test_audit.py`: `test_given_a_connector_example_line_when_validated_then_the_schema_takes_it_and_its_keys_are_in_order`,
    for the three examples (the Python airlock writes no connector line, so they are validated, not written).
  - `sealing.json`: a case `connector-tool-call`, the rows call's line sealed from the file's given randomness, its
    expected bytes made by the Java sealer; both runners seal it byte for byte and validate it against the schema.
- [ ] **Step 2: Run them to see them fail.** `./gradlew :apps:airlock:test --tests '*ConnectorCallLineTest' --tests
  '*AuditConformanceTest' --tests '*SealingConformanceTest'` and `./gradlew pythonTest` → FAIL.
- [ ] **Step 3: Implement** the line, the factory, the writer's overload, the schema, the examples, the case and
  `conformance/README.md` (each new file's row and section, and what the Python runner does with them).
- [ ] **Step 4: Run them to see them pass,** and `./gradlew :apps:airlock:test --tests '*Audit*' --tests '*Sealing*'
  --tests '*Lending*'` → PASS: no other line changed.
- [ ] **Step 5: Commit** `feat: a connector's tool_call and refusal lines, with tool_server and description_hash`.

### Task 9: Who the connector admits *(guarantee: admission: a person with a role, never a machine client)*

**Implementer:** Opus 5.5.

**Files:**
- Modify: `ID/Principal.java`, `A/domain/airlock/AirlockAdmissionService.java`
- Test: `libs/identity/src/test/java/com/reportix/aisolate/identity/PrincipalTest.java`,
  `AT/domain/airlock/AirlockAdmissionServiceTest.java`

**Interfaces:**
- Produces:

```java
/** A machine client (no e-mail, azp among allowedClients): CLIENT, whatever its roles. Any other token: ROLE
 *  unless one of its roles is listed. Never TESTER: a connector is no draft. */
public Optional<AdmissionFailure> connectorAdmissionFailure(Collection<String> allowedRoles,
    Collection<String> allowedClients);

/** Check 4 for a list: no buffer, no key, no line. */
public boolean admitsConnector(AirlockDefinition connector, Jwt userToken);
/** Checks 3 and 4 for a call: the buffer (AuditUnavailableException), the person's key (the same), then the
 *  person; refused "role" or "client", null when admitted. */
public LentAdmission admitConnectorCall(AirlockDefinition connector, Jwt userToken);
```

- [ ] **Step 1: Write the failing tests.**
  - `PrincipalTest.givenATokenAtAConnector_whenAdmitted_thenAsTheConnectorsFormSays`, parameterized: a person with a
    listed role, admitted; a person without, `ROLE`; a machine client (no e-mail, `azp` listed among the clients) with
    a listed role, `CLIENT`; the same without a role, `CLIENT`; a token without an e-mail from a client not listed,
    holding a listed role, admitted; the same without one, `ROLE`; a person with a listed role and no `azp`, admitted.
  - `AirlockAdmissionServiceTest`: `givenAFullBuffer_whenAConnectorCallIsAdmitted_thenAuditUnavailableAndNoKeyAsked`;
    `givenAKeyThatCannotBeHadFailingClosed_whenAConnectorCallIsAdmitted_thenAuditUnavailable`;
    `givenAPersonWithoutARole_whenAConnectorCallIsAdmitted_thenRefusedRoleWithTheKey`;
    `givenAMachineClient_whenAConnectorCallIsAdmitted_thenRefusedClient`;
    `givenAPersonWithARole_whenAConnectorCallIsAdmitted_thenAdmitted`; `givenAList_whenAdmitted_thenNoBufferAndNoKeyAsked`;
    and the admission span says `aisolate.admitted` `false` and `aisolate.reason` for each refusal.
- [ ] **Step 2: Run them to see them fail.** `./gradlew :libs:identity:test :apps:airlock:test --tests
  '*AirlockAdmissionServiceTest'` → compilation failure.
- [ ] **Step 3: Implement.** `admitConnectorCall` follows `admitLentCall` step for step, with
  `connectorAdmissionFailure(access().roles(), access().clients())` and the reasons `role` and `client`. `lender()` is
  not changed here (Task 10).
- [ ] **Step 4: Run them to see them pass.** Same command → PASS.
- [ ] **Step 5: Commit** `feat: a connector admits a person by role, and never a machine client`.

### Task 10: The connector's lending entry *(guarantee: admission and its order, no call without its record, the tokens)*

**After:** Task 2, Task 5, Task 6, Task 7, Task 8, Task 9

**Implementer:** Opus 5.5.

**Files:**
- Create: `A/domain/connector/ConnectorEntry.java`, `A/infrastructure/connector/ConnectorConfig.java`,
  `A/infrastructure/connector/ConnectorProperties.java`
- Modify: `A/application/LendingController.java`, `A/domain/airlock/AirlockAdmissionService.java` (`lender()`),
  `A/infrastructure/lending/LendingPort.java` (its comment), `A/domain/chat/ExchangeTracing.java`,
  `apps/airlock/src/test/resources/documents-connector/{airlocks,airlock-versions}.yaml`
- Test: `AT/domain/connector/ConnectorEntryTest.java`, `AT/infrastructure/connector/ConnectorConfigTest.java`,
  `AT/application/ConnectorEntryIntegrationTest.java`, `AT/application/ConnectorPodIntegrationTest.java` (revised)

**Interfaces:**
- Consumes: every type of Tasks 2, 5, 6, 7, 8 and 9; `DoorLimit`, `DoorRequest`, `DoorErrors`, `Lent.Entry`,
  `Borrower`, `DoorConfig.Door.answered` (existing).
- Produces:

```java
public final class ConnectorEntry {
  public ConnectorEntry(AirlockAdmissionService admission, ExchangedTokens tokens, ToolServer server,
      OfferedTools offered, DoorLimit limit, AuditLog auditLog, ExchangeTracing tracing,
      IdentityProperties identity, String toolServer);
  /** Checks 4 to 6, then the offered tools as {"tools":[{name, description, inputSchema}]}. */
  public Answer list(AirlockDefinition connector, Lent.Entry entry, Borrower borrower, Jwt jwt,
      DoorRequest request);
  /** Checks 3 to 9 (Decision 2). Throws AuditUnavailableException for check 3, as the airlock's entry does. */
  public Answer call(AirlockDefinition connector, Lent.Entry entry, Borrower borrower, Jwt jwt,
      DoorRequest request, Instant began);
  public sealed interface Answer {
    record Json(String body) implements Answer {}
    record Error(JSONRPCError error) implements Answer {}
  }
}

@ConfigurationProperties("aisolate.connector")
public record ConnectorProperties(String toolServer, String url, String audience, String clientId,
    String clientSecret, String tokenUri, @DefaultValue("262144") long maxAnswerBytes) {
  /** Without the secret. */
  @Override public String toString();
}

public class ConnectorConfig {
  /** Decision 21's problems, each naming a variable and never a value; empty when the pod may start. */
  static List<String> problems(List<AirlockDefinition> served, ConnectorProperties properties,
      List<String> audiences);
}
```

  `ExchangeTracing` gains `<T> T tokenExchange(Function<Observation, T> body)`, `<T> T serverList(Function<Observation,
  T> body)`, `static void outcome(Observation span, String word)`, `static void passages(Observation span, int n)`,
  `static void tools(Observation span, int listed, int offered, int pages)` (Decision 19). `AirlockAdmissionService.lender()`
  returns the one served version when it is a chat version or a connector. `LendingController.answer` sends a
  connector's `tools/list` and `tools/call` to `ConnectorEntry` (an `ObjectProvider`, present on a connector's pod
  alone) and maps `Json` to `DoorHttp.answered`, `Error` to `DoorHttp.jsonRpc(OK, id, error)`. The test documents: the
  airlock `archive` also lists `clients: [reporting]`; the version lists every tool of the fake; the lending to
  `planning/workforce-cost` lends every one but `not_lent_search`.

- [ ] **Step 1: Write the failing tests.**
  - `ConnectorEntryTest` (unit, every collaborator a fake that appends to one journal):
    - `givenACall_whenEverythingAdmits_thenTheChecksRunInTheDesignsOrder`: the journal is `buffer, key, person,
      exchange, list, limit, call` (the tool's check reads the list and asks nobody);
    - `givenAFullBuffer_whenCalled_thenAuditUnavailableAndTheJournalHoldsBufferAlone`;
    - `givenAPersonRefused_whenCalled_thenTheEmptyResultARefusalLineAndNoExchangeOrServer`, parameterized `role`,
      `client`: the answer's text equals `ConnectorResults.empty(tool, "archive")`;
    - `givenAPersonRefused_whenListed_thenNoToolsAndNothingAsked`;
    - `givenAFailedExchange_whenCalled_thenAFailedCallWithItsWordAndNoServerRequest`, parameterized
      `exchange_refused`, `exchange_unreachable`: `isError` true, the word's sentence, the line's `error` the word,
      `args` and `description_hash` null;
    - `givenAFailedList_whenCalledOrListed_thenServerUnreachableOrServerFailed`: a call is a failed call with the
      word and `args` null (it was never sent); a list is `-32603` with the word's sentence;
    - `givenAToolNotOffered_whenCalled_thenUnknownToolARefusalLineReasonToolAndNoCall`, parameterized: unmarked, not
      lent, not the version's, invalid, not listed: one sentence, `Unknown tool: <name>`;
    - `givenAPersonPastTheLimit_whenCalled_thenLimitReachedARefusalLineReasonLimitAndNoCall`;
    - `givenEachFailureOfTheCallOrTheConversion_whenCalled_thenAFailedCallWithItsWordAndTheListedToolsHash`,
      parameterized over `server_unreachable`, `server_failed`, `server_error`, `unreadable`, `too_large`: the answer
      holds the word's sentence and not the server's text, and the line holds the call's `args`;
    - `givenAnAnsweredCall_whenCalled_thenTheConvertedResultAndALineWithRowsOrPassages`.
  - `ConnectorConfigTest`: `givenAConnectorsPodWithEveryVariable_whenChecked_thenNoProblem`;
    `givenAConnectorsPodWithoutAVariable_whenChecked_thenTheProblemNamesIt`, parameterized over the four;
    `givenAToolServerOtherThanTheBlocks_whenChecked_thenBothIdsNamed`; `givenAMaxAnswerBytesBelowOne_whenChecked_thenRefused`;
    `givenNoClientIdAndTwoAudiences_whenChecked_thenTheClientIdIsRequired`;
    `givenAChatVersionsPodGivenTheSecret_whenChecked_thenRefused`; `givenTheProperties_whenPrinted_thenNoSecret`.
  - `ConnectorEntryIntegrationTest`: a `@SpringBootTest` pod as the controller renders a connector (as
    `ConnectorPodIntegrationTest`'s initializer, its lending directory written by `LentFixture`), with
    `AISOLATE_CONNECTOR_URL` the fake's (`TokenCheck.keycloak` for `archive-api` and `aisolate`), the token URI a
    `TokenEndpointStub` forwarding to Keycloak, the secret `aisolate-exchange-secret`, `AISOLATE_CONNECTOR_MAX_ANSWER_BYTES`
    65,536, an `InMemorySpanExporter`, `AuditCapture` and `OutputCaptureExtension`, as `LendingEntryIntegrationTest`
    has them. Requests carry `workforce-cost`'s secret and eric's token unless a test says otherwise:
    - `givenAPersonBothSidesAdmit_whenTheirBorrowerLists_thenTheLentMarkedToolsAsTheServerGaveThem`: in the lending's
      order, none of `unmarked_search`, `writing_search`, `verbose_search`, `not_lent_search`; and the fake's list
      request was accepted, its subject eric's, its client `aisolate`, its audience `archive-api`;
    - `givenAPersonBothSidesAdmit_whenTheirBorrowerCallsARowsTool_thenRowsAndASealedLineWithBorrowerAndToolServer`
      (`search_minutes`; the line's `borrower`, `tool_server` `archive`, `rows` 3, `rows_hash`, `description_hash`
      the listed tool's);
    - `givenAPersonBothSidesAdmit_whenTheirBorrowerCallsAText_thenPassages` (`read_minute`, `passages` 1);
    - `givenAnUnmarkedTool_whenCalled_thenUnknownToolAndTheServerReceivedNoCall`;
    - `givenAToolThatLosesItsMarkBetweenTwoRequests_whenListedThenCalled_thenItLeavesTheListAndIsRefused`;
    - `givenAPersonTheConnectorDoesNotAdmit_whenListedAndCalled_thenNoRequestAtTheIdentityProviderOrTheServer`
      (jasmine: no tools; the empty result and a `refusal` line, reason `role`; the stub and the fake received
      nothing); the same for `reporting`'s own token (reason `client`);
    - `givenAFullAuditBuffer_whenCalled_then503AndNoRequestAtTheIdentityProviderOrTheServer` (the buffer made full as
      `LendingEntryIntegrationTest` makes it);
    - `givenAPersonPastTheLimit_whenCalled_thenLimitReached` (31 calls of leo's);
    - `givenEachFailure_whenCalled_thenAFailedCallWithItsWordOnItsLine`, parameterized: `exchange_refused` (the stub
      answers 401), `exchange_unreachable` (the stub waits 2 s), `server_unreachable` (`listDelay` past 1.5 s, so the
      test does not wait 15 s for `slow_search`), `server_failed` (`listStatus(500)`), `server_error`
      (`failing_search`), `unreadable` (`garbled_search`), `too_large` (`huge_search`); each answer holds the word's
      sentence and not `SERVER-ERROR-TEXT`;
    - `givenTheHandshake_whenSentByTheBorrower_thenAnsweredWithNoRequestAtTheIdentityProviderOrTheServer`;
    - `givenThreeCallsOfOnePerson_whenMade_thenOneExchange` (the stub counted one);
    - `givenACallWithExactDecimalsANestedObjectAndNonAsciiText_whenMade_thenTheServerReadsTheSameValues` (Review
      Focus 4).
  - `ConnectorPodIntegrationTest`: its lending-port test now says that a request whose secret proves no borrower is
    the lending port's 404, and that a proven one reaches the entry (401 without a token, the handshake answered with
    one); its other tests stand.
- [ ] **Step 2: Run them to see them fail.** `./gradlew :apps:airlock:test --tests '*ConnectorEntry*' --tests
  '*ConnectorConfigTest' --tests '*ConnectorPodIntegrationTest'` → FAIL.
- [ ] **Step 3: Implement** Decisions 1, 2, 13, 14, 19 and 21. `ConnectorConfig` builds, when
  `aisolate.connector.tool-server` is set, one `ConnectorHttp.client()`, the `TokenEndpoint` (given, else discovered
  from `spring.security.oauth2.resourceserver.jwt.issuer-uri`), `Rfc8693Exchange` with `LIMIT`, `ExchangedTokens`
  with `CAPACITY`, `HttpToolServer` with `Limits.FIXED`, `OfferedTools`, `ConnectorEntry`; and, always, a check that
  throws `IllegalStateException` with `problems(...)` joined when it holds any. `ConnectorEntry` reads the person's
  token from the validated `Jwt` (`getTokenValue()`, `getExpiresAt()`) and logs nothing of the person.
- [ ] **Step 4: Run them to see them pass,** then `./gradlew :apps:airlock:test --tests '*Lending*' --tests
  '*Door*'` → PASS: an airlock's entry is unchanged.
- [ ] **Step 5: Commit** `feat: a connector's pod lends its tool server's tools at its lending entry`.

### Task 11: The promises of section 12, measured at the pod *(guarantee: the tokens and the secret go nowhere; a redirect moves no token)*

**After:** Task 10

**Implementer:** Opus 5.5.

**Files:**
- Create: `AT/application/ConnectorPromisesIntegrationTest.java` (the pod of Task 10's test, its initializer shared so
  Spring keeps one context)

**Interfaces:**
- Consumes: the pod, the fake and the stub of Task 10.

- [ ] **Step 1: Write the tests**, one per promise of section 12 the pod keeps:
  - `givenEveryToolOfTheFake_whenListedAndCalled_thenEveryRequestTheServerReceivedCarriedATokenOfItsOwnForThePerson`:
    the handshake, the notification, the list's pages, every call and the `-32601` answer: each accepted, subject
    eric's, client `aisolate`, audience `archive-api`, none refused, none carrying eric's token.
  - `givenHostileAndMalformedAnswers_whenEveryToolIsCalledAndEveryExchangeFails_thenNoTokenSecretOrHeaderValueInTheLogSpansOrLines`:
    every tool of the fake, sessions on, then the stub answering 401 with an `error_description` that quotes the
    subject token, then 2 s late: the captured output (the pod's log and its stdout lines), every finished span's name
    and attributes, and every audit line hold none of: eric's token, any token the fake accepted
    (`acceptedTokens()`), `aisolate-exchange-secret`, `workforce-cost`'s lending secret, any `Mcp-Session-Id` the fake
    gave, `SERVER-ERROR-TEXT`; and no answer the borrower got holds `SERVER-ERROR-TEXT`.
  - `givenARedirect_whenCalled_thenAFailedCallAndNoRequestAtTheSecondAddress` (`moved_search` to a second fake, which
    received nothing; the line's `error` `server_failed`).
  - The other rows of section 12 are held where they are built, and the test's class comment names each: a person not
    admitted and no call without its record (Task 10), the read-only mark (Tasks 6 and 10), the marks (Task 7), the
    network (Task 14).
- [ ] **Step 2: Run them.** `./gradlew :apps:airlock:test --tests '*ConnectorPromisesIntegrationTest'` → PASS. A
  failure is a finding against Tasks 2, 5 or 10: fix it there, with this test as its proof.
- [ ] **Step 3: Commit** `test: a connector's pod measured: no token, secret or header value in its log, spans or lines`.

### Task 12: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 3, Task 10

**Implementer:** Sonnet 5.5. **Reviewer:** Opus 5.5, with the design's sections 4.4, 5.2 to 5.6, 7, 9 to 11.

**Files:**
- Create: `docs/connectors.md`
- Modify: `docs/install.md`, `docs/lending.md`, `docs/audit.md`, `docs/security.md`, `docs/observability.md`,
  `docs/configuration.md`, `docs/concepts.md`, `README.md` (the documentation index)

- [ ] **Step 1: `docs/connectors.md`**, for the team that owns a tool server and the team that borrows from it, in the
  pages' style (short sections, tables, links): what a connector is; **the tool server** (MCP 2025-06-18 over HTTP; the
  mark on each tool, `annotations.readOnlyHint: true`, and what the connector does with a tool without it; what each
  request carries and does not, section 5.4 and Decision 11; a session kept with the person's token; no redirect, no
  retry, the time limits and `platform.connectors.maxAnswerBytes`; the arguments as the model wrote them, checked by
  the server alone); **the identity provider** (one paragraph and a link to `install.md`); **the airlock, its tool
  server and the connector version** (links to `documents.md`); **lending its tools** (as any lending, link to
  `lending.md`); **what comes back** (rows or passages, the rules and bounds of section 5.6 with Decision 15, what is
  dropped, the empty result); **what the borrowing team sees now** (rows read as any rows; a result with passages
  unreadable until a later release); **change and failure** (section 9's table, with the error words and the fixed
  sentences of Decision 13); **the audit trail** (link to `audit.md`); **what AIsolate does not enforce** (section 10's
  table and section 11's risks, briefly); **settings**.
- [ ] **Step 2: `docs/install.md`**, a section "A connector's identity provider": the four rows of section 4.4's first
  table, in Keycloak's console words and as `kcadm.sh` commands (create the confidential client with
  `attributes."standard.token.exchange.enabled"=true` and every flow off; read its secret; create the tool server's
  client; create the client scope with an `oidc-audience-mapper` `included.client.audience`; add it to the client's
  default scopes); that people's tokens must name the client, which `aisolate` already is; one client for every
  connector or one each; `platform.identity.tokenUri` (Decision 4); and the tool server's host mapped in
  `platform.egress.hosts` or proxied.
- [ ] **Step 3: The other pages.** `lending.md`: a connector lends now (replace "starts and lends nothing yet");
  `audit.md`: the connector's `tool_call` and `refusal` lines, `tool_server`, the entry's keys, the words, the two
  hashes (Decisions 16 and 17); `security.md`: the path of a call through a connector, the exchange and its rules
  (Decisions 5 to 7), what goes to the server and what never does, no redirect, the promises that change (section
  10); `observability.md`: the metric (Decision 18) and the spans (Decision 19); `configuration.md`: the connector
  pod's variables, now read, with `AISOLATE_CONNECTOR_TOKEN_URI`, the start's refusals (Decision 21), the controller's
  `identity.tokenUri`; `concepts.md`: the connector's entry in a sentence; `README.md`: the new page in the index.
- [ ] **Step 4: Check** every link resolves (`grep -o '](\([a-z-]*\.md\)[^)]*)' docs/connectors.md` and open each
  anchor), no line passes 120 columns, and no word of the vocabulary rule appears.
- [ ] **Step 5: Commit** `docs: the connector's pod, its exchange and its identity provider`.

### Task 13: The chart, in its own merge request *(mechanical: Sonnet 5.5)*

**After:** Task 3

**Implementer:** Sonnet 5.5. **Reviewer:** Opus 5.5.

**Files (in `/home/federico/reportix/aisolate/charts/aisolate`, a branch `feat/identity-token-uri` off its
`origin/main`):**
- Modify: `chart/values.yaml` (`platform.identity.tokenUri: ""` beside `jwkSetUri`, its `@param` line),
  `chart/templates/_helpers.tpl` (`aisolate.identity.tokenUri`: the value; else, with `platform.keycloak.enabled` and
  no `issuerUri`, `http://keycloak.<namespace>.svc:8080/realms/<users realm>/protocol/openid-connect/token`; else
  empty), `chart/templates/platform/controller/_settings.tpl` (`tokenUri` under `identity`),
  `tests/chart/verify-render-invariants.sh`, `chart/README.md` and `chart/values.schema.json` (regenerated as the chart's
  `CONTRIBUTING` says), `chart/Chart.yaml` (the version)

- [ ] **Step 1: Check the clone** is clean and idle (no open merge request of its own, no running pipeline); else stop
  and ask.
- [ ] **Step 2: Write the invariants first:** with the chart's Keycloak and no `issuerUri`, the controller's settings
  hold the in-cluster token endpoint; with an `issuerUri` and no `tokenUri`, none; with a `tokenUri`, that one. Run
  them → FAIL.
- [ ] **Step 3: Write the value, the helper and the setting,** as plan Q's chart change did for
  `platform.connectors.maxAnswerBytes` (commit `04d52e9`). Run the chart's tests → PASS.
- [ ] **Step 4: Commit** `feat: platform.identity.tokenUri, the token endpoint a connector exchanges at`.

### Task 14: The cluster check *(guarantee: the network paths, on a cluster: the connector reaches its tool server and the identity provider, and no model)*

**After:** Task 10, Task 13

**Implementer:** Opus 5.5.

**Files:**
- Modify: `scripts/e2e-connector.py` (its header, options, steps)
- Create: `scripts/connector_tool_server.py`

**Interfaces:**
- Produces `scripts/connector_tool_server.py`: the standard library alone, `http.server` on port 8080, MCP
  2025-06-18 with no session; tools `search_minutes` (records, marked), `read_minute` (prose, marked),
  `delete_minute` (unmarked); for each request one JSON line on stdout with the method, the tool, the header names,
  and the token's claims `aud`, `azp` and `sub` read from its payload, never the token itself; 401 to a token whose
  `aud` names `aisolate`.
- Produces in `e2e-connector.py`: options `--tool-server-url` (default `http://connector-tool-server.<namespace>.svc:8080/mcp`,
  which the install must map: the header says how, with `helm upgrade --reuse-values --set-json`), `--users-token-url`,
  `--person` (a person with the run's Space's role) and `E2E_PERSON_PASSWORD`, `--realm` (the users realm),
  `--keycloak-service`, `--model-host` (default `llm-stub.<namespace>.svc:8080`).

- [ ] **Step 1: Write the steps,** each a PASS or FAIL line:
  - before step 2: the fake deployed (a ConfigMap with the script, a Deployment on `python:3.13-slim` pinned by digest,
    restricted Pod Security as the probe is, a Service), labelled with the run's label; the realm's four steps applied
    through Keycloak's admin REST API on a port-forward, the admin password read from the chart's `keycloak` Secret,
    the client `aisolate`'s secret generated here and written both to Keycloak and to the tool server's Secret
    (`clientSecret`), never on a command line;
  - step 7 revised: the wrong secret and no secret are the lending port's 404; the right secret without a token is
    401 (it reached the entry);
  - new: from the borrower's probe, the person's token and the lending's secret, `tools/list` gives `search_minutes`
    and `read_minute` and not `delete_minute`; `tools/call search_minutes` gives rows; the fake's stdout has a line for
    each request whose `aud` is the tool server's audience alone, `azp` `aisolate` and `sub` the person's; the
    connector's stdout has the `tool_call` line with `borrower` and `tool_server`;
  - new: from a probe carrying the connector's labels, the fake's Service answers and `--model-host` does not (the
    connector's policy reaches no model);
  - new: the connector's log holds neither the person's token, the client secret nor the lending's secret;
  - at the end, unless `--keep`: the fake and the realm's objects the run created deleted.
- [ ] **Step 2: Run it** on a new kind cluster (the chart's `tests/e2e/run.sh --keep` with the workarounds plan Q's
  header records, the chart of Task 13 and this branch's images built and `kind load`ed), with the fake's host mapped;
  keep the PASS lines and the values that matter for the merge request; tear the cluster down after. A FAIL is fixed in
  the task it belongs to, then the run is made again.
- [ ] **Step 3: Lint** `uvx ruff@0.17.6 check scripts/e2e-connector.py scripts/connector_tool_server.py`.
- [ ] **Step 4: Commit** `test: the connector's cluster check reaches its tool server through an exchange, and no model`.

### Task 15: The version, the suites, the final review and the merge requests

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12, Task 13, Task 14

**Implementer:** the planning session itself, on Opus 5.5; the review on Fable 5.2.

**Files:**
- Modify: `gradle.properties` (`version=`)

- [ ] **Step 1: Version and checks.** Set `version=` to the number after `origin/main`'s at that moment (rebase and
  take the next when another merge request got there first). Run `./gradlew spotlessCheck test`, `./gradlew
  pythonTest`, `npm run lint && npm run format && npm test && npm run build` → all PASS. A failure of
  `OpenAiChatIntegrationTest`'s "caller leaves mid-stream" is compared with `main` (`--rerun`) before it is taken for
  this branch's.
- [ ] **Step 2: The final review,** by one subagent on **Fable 5.2** that has seen nothing of the building, given the
  design (naming its sections 4.4, 5.2 to 5.6, 7, 10, 11 and 12) and `git diff origin/main...feat/connector-pod`, and
  asked to check every marked task against the section it implements and section 12's promises one by one, and above
  all: the order of the checks; that a person the connector does not admit causes no request at the identity provider
  or the server; that `audience` is always sent and a token that names AIsolate is never sent on; that no token or
  secret reaches a log, a span, a line or an exception's message; that no redirect is followed; that nothing from the
  server sets one of AIsolate's marks. If Fable 5.2 is refused or rate-limited, wait and retry it, and say so; never
  another model.
- [ ] **Step 3: Fix what it finds,** each with a test, run Step 1's suites again, and have the same subagent check the
  fixes. Keep its findings and what became of each for the merge request.
- [ ] **Step 4: The merge requests.** Look at the repository's open merge requests and running pipelines first; push
  only when no other pipeline runs. Push `feat/connector-pod`, open its merge request naming the guarantees it touches
  (admission, the tokens and the secret, the network paths, the audit trail), the chart's merge request, Task 14's run
  and the review's findings; then the chart's. Merge only when Federico Cavalieri asks, this one first.
- [ ] **Step 5: Close.** When both are merged: `cm progress show`, then `cm handoff done H110 --outcome "…"` within
  500 characters, naming both merge requests' full URLs and, for plans S and T: `ConnectorResults`' two shapes,
  `rows_hash` of passages (Decision 17), the line's `tool_server`, and `platform.identity.tokenUri`.

---

## Self-review

- **Coverage of the design.** 4.4: Task 1 (every measured case, on the product's image), Task 2 (the audience always
  sent, a token naming AIsolate refused, against Keycloak and a stub), Task 12 (the install's steps), Task 14 (the
  steps applied on a cluster). 5.2: Task 9 (check 4's form), Task 10 (the order, each refusal and answer). 5.3: Task 2
  (the request, the store, nothing written, the one-second limit, no retry, one interface), Task 3 and Decision 4 (the
  endpoint). 5.4: Task 5 (headers, body, handshake and session, JSON or a stream, the server's requests, no redirect,
  no retry, the limits), Task 10 (arguments unchecked, the body's bound as at any entry). 5.5: Task 5 (pages), Task 6
  (the mark, the conditions, the metric and the warning), Task 8 (`description_hash`). 5.6: Task 7, Task 10 (the
  fixed sentence). 7, the connector's half: Task 8 (lines, words, hashes), Task 10 (spans, the lines written), Task
  11 (no token in them). 9: Task 10 (each failure's word), Task 6 and Task 10 (a lost mark), Task 2 (an ended session).
  10 and 11: Task 12. 12: Task 11's map of every row, Task 14 for the network. Row R of 16: all of the above.
- **The handoff's points.** `audience` always sent, AIsolate's token never sent on: Task 2. Every request carries the
  person, an unadmitted person causes no request: Tasks 5, 10, 11. Buffer and key before the exchange: Tasks 9, 10.
  Only marked tools, the list never kept: Tasks 5, 6, 10. Nothing sets AIsolate's marks, `self` makes passages: Task 7.
  The server's error text never reaches the model, nothing in a log: Tasks 5, 7, 10, 11. No redirect: Tasks 2, 5, 11.
- **Types.** `ConnectorError`, `TokenExchange`, `Grant`, `Session`, `ExchangedTokens` (Task 2); `ToolServer` and its
  records (Task 5); `OfferedTools.Offer`/`Offered`, `DescriptionHash` (Task 6); `ConnectorResults.Converted` (Task 7);
  `ConnectorCallLine.Tool` and `AuditEvent.connectorRefusal` (Task 8); `connectorAdmissionFailure`,
  `admitConnectorCall` (Task 9); `ConnectorEntry.Answer`, `ConnectorProperties` (Task 10): each named once, in the task
  that produces it, and used by those names after.
- **Review Focus.** 1, 2 and 5: Task 5. 3: Task 2. 4: Tasks 5 and 10.
- **Open at approval:** Decisions 3, 4, 16 and 22, the chart's clone, the cluster, the execution method.
