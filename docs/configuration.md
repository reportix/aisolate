# Configuration

In a cluster the controller sets each pod's variables from the airlock's documents, the Secrets and the
installation settings the chart renders; nothing is typed per pod. The chart's values are in the
[chart README](https://github.com/reportix/aisolate-chart/blob/main/chart/README.md). The defaults below are
those of the compose stack a developer runs on a laptop.

Every app answers actuator (health for the kubelet, `/actuator/prometheus` for a scraper) on the management port
9464, `MANAGEMENT_SERVER_PORT`, which no Service exposes; the backend also answers `/readyz` on its API port
([Observability](observability.md#metrics)).

## Backend

| Variable | Default | Meaning |
|---|---|---|
| `AISOLATE_DB_URL`, `AISOLATE_DB_USERNAME`, `AISOLATE_DB_PASSWORD` | `jdbc:postgresql://localhost:5432/aisolate`, `aisolate`, required | The backend's database, owner role; Flyway runs here |
| `AISOLATE_ISSUER_URI` | `http://localhost:8180/realms/aisolate` | The operators' identity provider; the chart sets it from `platform.identity.operators.issuerUri`, else `platform.identity.issuerUri` |
| `AISOLATE_ROLES_CLAIM` | `realm_access.roles` | Dot path of the roles claim in the tokens; the chart sets the backend's from `platform.identity.operators.rolesClaim`, else `platform.identity.rolesClaim` |
| `AISOLATE_PUBLIC_URL` | `http://localhost:8080` | Builds endpoint links and the 401 challenge; in the cluster the release host |
| `AISOLATE_CORS_ALLOWED_ORIGINS` | `*` | Browser origins (the AIsolate UI's): a comma-separated list of origin patterns, unset meaning the default `*` |
| `AISOLATE_CLUSTER_NAMESPACE` | empty | The namespace the backend applies the resources to and creates the Secrets in. Empty: no cluster. |
| `AISOLATE_CLUSTER_RESYNC` | `PT5M` | How often the backend applies every space again, so a save the cluster did not take (an API server away) heals |
| `AISOLATE_AUDIT_INGEST_KEY` | empty | The install's key every airlock's audit ingest token is derived from, the chart's Secret `audit-ingest`, shared with the controller alone. Empty: the ingest takes no line and the key endpoint answers every request 403. With the chart's one Secret empty, the controller has no key either and renders no `AISOLATE_AUDIT_URL`: the pods write clear lines to stdout alone, as a headless install does, and the backend keeps no trail. With the backend's key empty while the pods have an ingest, both endpoints answer them 403: every request is refused with 503 `audit unavailable`, or, with `AISOLATE_AUDIT_FAIL_CLOSED` off, answered and its line dropped ([Audit](audit.md)) |
| `AISOLATE_CREDENTIALS_KEY` | empty | The key the backend seals model API keys and data source logins with in its `credentials` table: 32 or more characters, from which the AES-256 key is derived. The chart's Secret `credentials-key`, read by the backend pod alone. Required with `AISOLATE_CLUSTER_NAMESPACE`; an empty key then, or any key under 32 characters, stops the backend at start. Lose it and every stored credential reads as 409 `stored under another key` ([Security](security.md#credentials)) |
| `AISOLATE_AUDIT_KEY` | empty | The master key the backend wraps every person's keys under in its `person_keys` table ([Security](security.md#person-keys)): 32 random bytes, base64-encoded (`openssl rand -base64 32`). The chart's Secret `audit-key`, handed to the backend pod alone and apart from the credentials key, so the two can be held and backed up separately. Required with `AISOLATE_CLUSTER_NAMESPACE` and the `secret` provider; unused with `aws-kms`. With `secret`, an empty key in a cluster, or any value that is not 32 bytes in base64, stops the backend at start. Lose it and no person's key opens again |
| `AISOLATE_AUDIT_KEYS_AWS_KMS_ENDPOINT` | empty | With `aws-kms`, a KMS endpoint in place of the Region's, for a local emulator: an `http://` or `https://` URL. Empty: the Region's. Any other value stops the backend at start |
| `AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID` | empty | With `aws-kms`, the KMS key's ARN, `arn:aws:kms:<region>:<account>:key/<key id>`: a symmetric encryption key, not in a custom key store. Each person's key records it, and opens only under it. Required with `aws-kms`: empty, an alias or a bare key id stops the backend at start |
| `AISOLATE_AUDIT_KEYS_AWS_KMS_REGION` | empty | With `aws-kms`, the key's Region. Empty: the Region in its ARN; another one stops the backend at start |
| `AISOLATE_AUDIT_KEYS_NEW_PER_MINUTE` | `60` | The most attempts to make a new person key for one airlock in a minute, over all its versions, when the airlock's pods ask for the key of a person who has none (`POST /v1/audit/keys`, [API](api.md#post-v1auditkeys)); more is answered 429. A person who has a key is never refused. Counted in memory, so each backend replica counts its own. A whole number from 1 to 2147483647; a value below 1 stops the backend at start. The chart's `platform.audit.keys.newPerMinute` |
| `AISOLATE_AUDIT_KEYS_PROVIDER` | `secret` | The key service that wraps a person's keys. `secret`: the backend itself, under `AISOLATE_AUDIT_KEY`. `aws-kms`: the KMS key `AISOLATE_AUDIT_KEYS_AWS_KMS_KEY_ID` names, with AWS credentials from the AWS SDK's default chain (the `AWS_*` variables, web identity, EKS Pod Identity) ([The master key in AWS KMS](install.md#the-master-key-in-aws-kms)). Any other value stops the backend at start |
| `AISOLATE_CREDENTIALS_REVEAL_CLIENTS` | `aisolate-ui` | The OIDC clients (`azp`) whose tokens may reveal a credential, comma-separated; any other client, the CLI included, is 403 `not from the AIsolate UI` |
| `AISOLATE_CREDENTIALS_REVEAL_MAX_AGE` | `PT5M` | The oldest login, by the token's `auth_time`, that may reveal a credential; an older one is 403 `sign in again to reveal` |
| `AISOLATE_AUDIT_OPENINGS_APPROVALS` | `2` | The approvals a request to read a person's audit text needs ([Audit, Openings](audit.md#openings)): `2`, an approver other than its requester; `1`, none, the request is approved as it is made. Any other value stops the backend at start. The chart's `platform.audit.openings.approvals` |
| `AISOLATE_AUDIT_OPENINGS_MAX_DAYS` | `31` | The most days one request's period holds, its first and its last day both counted. A value below 1 stops the backend at start. The chart's `platform.audit.openings.maxDays` |
| `AISOLATE_AUDIT_OPENINGS_HOURS` | `8` | How long an approved opening stays open, from its approval. A value below 1 stops the backend at start. The chart's `platform.audit.openings.hours` |
| `AISOLATE_AUDIT_OPENINGS_LAPSE_DAYS` | `7` | The days a request waits for a decision before it lapses, from 1 to 36500 (a hundred years). A value outside that range stops the backend at start. The chart's `platform.audit.openings.lapseDays` |
| `AISOLATE_AUDIT_OPENINGS_INTERVAL` | `PT1M` | How often the backend records the lapses and the expiries (`aisolate.audit.openings.interval`). An opening serves nothing from its expiry on whenever the event is written; the chart does not render it |
| `AISOLATE_AUDIT_INGEST_PORT` | `8085` | The pods' port: the airlock pods hand their audit lines over on it, ask a person's audit key there, open and append a person's conversation there and ask for a person's history there, both pods fetch their airlock's code there; it answers `POST /v1/audit/events`, `POST /v1/audit/keys`, `POST /v1/conversations/open`, `POST /v1/conversations/exchanges`, `GET` and `DELETE /v1/conversations/{space}/{airlock}` and `/v1/conversations/{space}/{airlock}/{id}`, and `GET /v1/code/…` alone |
| `AISOLATE_GATEWAY_MAX_REQUEST_BYTES`, `AISOLATE_GATEWAY_MAX_ANSWER_BYTES` | `1048576`, `1048576` | The two limits of the gateways' pods, in bytes, as the chart's `platform.gateway.maxRequestBytes` and `maxAnswerBytes` give them to the controller. The backend reads them for one thing: the largest audit line its ingest takes, `max(1048576, 4 × ⌈(max(request, answer) + 16) / 3⌉ + 65536)` bytes, since a gateway's line holds a whole request or answer, sealed. Keep them equal to the controller's, or a gateway's line passes what the backend takes ([Audit, Gateway lines](audit.md#gateway-lines)) |
| `AISOLATE_MAX_ARTIFACT_SIZE` | empty | The largest artifact a deploy may bring (`500MB`, `2GB`); larger is refused before anything is stored. Empty: no limit (the chart's `platform.backend.maxArtifactSize`) |
| `AISOLATE_AUDIT_RETENTION_MONTHS` | `84` | Whole months of the audit trail kept before the current one; older ones are dropped, at start and every six hours (`AISOLATE_AUDIT_RETENTION_INTERVAL`, `PT6H`) |
| `AISOLATE_AUDIT_ENTITY` | empty | The organisation the audit export's XBRL report is of ([Audit](audit.md#export)): its LEI, or an identifier scheme and the identifier (`<scheme>:<id>`). Empty: the install itself, `<AISOLATE_PUBLIC_URL>:aisolate`. A value that is neither stops the backend at start |
| `AISOLATE_AUDIT_TEXT` | empty | Whether the install seals its audit text ([Audit, A development install](audit.md#a-development-install)): `sealed` (empty too) or `clear`, a development install's, whose pods write every line in clear and whose ingest takes a clear line, one that says `"text": "clear"` and holds no `sealed` (a sealed line it takes in either mode). Exactly one of the two words: any other value (`Clear`, `CLEAR`, ` clear`, `plain`) stops the backend at start with `AISOLATE_AUDIT_TEXT must be sealed or clear, not "<value>"`. With `clear` the backend logs one WARN at start, `GET /v1/audit/text` answers `clear` and the AIsolate UI shows its notice on every page. The chart's `platform.audit.text`, default `sealed` |
| `AISOLATE_METRICS_QUERY_URL` | empty | Prometheus's HTTP API in the cluster, for Monitoring's charts (`http://prometheus.monitoring.svc:9090`). Empty: no Metrics tab, `/v1/metrics` is 404 (the chart's `platform.metrics.queryUrl`) |
| `AISOLATE_USERS_ISSUER_URI` | `http://localhost:8180/realms/acme` | The users' identity provider, the one the airlock pods trust: the backend checks a person's token against it when a pod opens their conversation or asks for their history, and nowhere else (the append takes none); the API keeps the operators' (`AISOLATE_ISSUER_URI`). The token must name this issuer exactly, hold the audience `aisolate` and be signed RS256. The chart takes it from `platform.identity.issuerUri`, the same value the pods validate against, also when the operators have an issuer of their own; with the chart's Keycloak (`platform.keycloak.enabled`) and no `issuerUri`, the users realm of that Keycloak. The backend starts while the provider is away: its keys are fetched at the first token, within 2 s to connect and 3 s to read |
| `AISOLATE_USERS_JWK_SET_URI` | empty | Where the users' keys are fetched. Empty: discovered from the issuer. The chart takes it from `platform.identity.jwkSetUri`; empty there it stays empty, except with the chart's Keycloak and no `issuerUri`, where it is that realm's key endpoint on Keycloak's in-cluster Service |
| `AISOLATE_CONVERSATIONS_RETENTION_DAYS` | `30` | Days a conversation may be idle, since its last exchange, before it is removed, for an airlock whose `spec.conversations.retentionDays` names none ([Documents](documents.md#the-project-file)) |
| `AISOLATE_CONVERSATIONS_MAX_RETENTION_DAYS` | `90` | The most days any airlock's retention may be, and the install's own: an airlock's `retentionDays` has no bound where it is written, and this one applies when retention runs. Retention runs at the backend's start and every six hours, and removes every conversation of an airlock that keeps none as well |
| `AISOLATE_CONVERSATIONS_MAX_EXCHANGES` | `200` | The exchanges a conversation keeps: an append beyond them removes the oldest |
| `AISOLATE_CONVERSATIONS_MAX_PER_PERSON` | `500` | The conversations a person keeps in one airlock: a new one beyond them removes the one idle the longest |
| `AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES` | `262144` | The largest answer document kept, in bytes of UTF-8, from 1 to 16,777,216: a larger one is not kept, and its question is, and the exchange is not refused for it. The backend tells each pod at every open (`max_answer_bytes`) and checks the size again at the append. Another value stops the backend at start, naming this variable (the chart's `platform.conversations.maxAnswerBytes`) |
| `AISOLATE_TRACING_QUERY_URL` | empty | The trace store's query API in the cluster, for Monitoring's trace page: Jaeger's (`http://jaeger.monitoring.svc:16686`). Empty: no Monitoring, `/v1/traces` is 404 (the chart's `platform.tracing.queryUrl`) |
| `AISOLATE_BUILDER_MAX_DRAFTS` | `3` | The running drafts one builder may have in one space, those awaiting approval and any that is Invalid included; a build or a restart past it is refused (the chart's `platform.builder.maxDrafts`). At least 1, or the backend does not start |
| `AISOLATE_BUILDER_MAX_PUBLISHED` | `20` | The published built versions one airlock may have, an Invalid one included; an approval past it is refused (`platform.builder.maxPublished`). At least 1, or the backend does not start |
| `AISOLATE_BUILDER_IDLE_DAYS` | `7` | The days a draft may run without an exchange or a tool call before the backend stops it; a version awaiting approval is not stopped (`platform.builder.idleDays`). At least 1, or the backend does not start |
| `AISOLATE_BUILDER_MAX_PROMPT_CHARS` | `8000` | The longest prompt a builder may write, in characters (`platform.builder.maxPromptChars`). At least 1, or the backend does not start |
| `AISOLATE_LENDING_MAX_AIRLOCKS` | `8` | The most airlocks one version may borrow tools from, the controller's `lending.maxAirlocks` ([Controller](#controller)) read by the backend, which refuses a deploy, and a version saved in the AIsolate UI, past it (`spec.tools hr-contracts/read_headcount: this version borrows from more than 8 airlocks (platform.lending.maxAirlocks)`, [Documents](documents.md#a-deploys-refusals)). The chart sets both from `platform.lending.maxAirlocks`. At least 1, or the backend does not start (`aisolate.lending.max-airlocks: at least 1, not 0`). An older backend ignores it |
| `AISOLATE_BUILDER_IDLE_INTERVAL` | `PT1H` | How often the backend looks for idle drafts, at start and then at this interval, an ISO-8601 duration. The chart sets no value for it |

A value of any of the five `AISOLATE_CONVERSATIONS_` bounds below 1, and a `MAX_ANSWER_BYTES` above 16,777,216, stops the backend at start. A Python zip above 2 GiB is refused (the manifest reader takes no Zip64).

## Airlock pod

The identity variables above (`AISOLATE_ISSUER_URI`, `AISOLATE_ROLES_CLAIM`, `AISOLATE_PUBLIC_URL`,
`AISOLATE_CORS_ALLOWED_ORIGINS`) apply too, except that the pods' `AISOLATE_ISSUER_URI` and `AISOLATE_ROLES_CLAIM` are the application users' provider (`platform.identity`), not the backend's operators'; the controller sets them.

| Variable | Default | Meaning |
|---|---|---|
| `AISOLATE_CONFIG_DIR`, `AISOLATE_CONFIG_REVISION` | empty | The directory of the version's documents (the mount of its `<space>-<airlock>-<version>-config` ConfigMap: the `Global`, its `Space`, its `Airlock` without its `lending` block, and itself) and the revision the controller computed for them; an empty revision is the hash of the files as read |
| `AISOLATE_CONFIG_DISCOVERY_DIR` | empty | The `aisolate-discovery` mount, what discovery lists of every valid space, re-read when the kubelet swaps the files; set without `AISOLATE_CONFIG_DIR`, the pod is a discovery pod, which serves no airlock and answers every chat path 404; empty: discovery lists the pod's own documents |
| `AISOLATE_AIRLOCK` | empty | The one airlock this pod serves; every other id is 404 at the chat endpoint; a name the documents do not define refuses the start; empty serves every airlock (tests only) |
| `AISOLATE_VERSION` | empty | The one version of that airlock this pod serves, its name (`v1`); any other version is 404 at the chat endpoint; a version the documents do not define refuses the start; empty serves every version (tests only) |
| `AISOLATE_TOOL_SERVER_URL` | `http://localhost:8081/mcp` | This version's MCP server; the controller sets `http://<space>-<airlock>-<version>-mcp-server:8081/mcp` and leaves it out when the version runs no MCP server |
| `AISOLATE_CODE_URL`, `AISOLATE_CODE_DIGEST`, `AISOLATE_CODE_TOKEN_FILE` | empty | The version's code: the backend's `http://backend.<namespace>.svc:8085/v1/code/<space>/<airlock>/<version>/<digest>`, its `sha256:` digest (`jar.digest`) and the version's code token the controller mounted, `/var/run/aisolate/code/token` ([The code](#the-code)); all unset for a version without code |
| `AISOLATE_PLUGINS_DIR`, `AISOLATE_PLUGIN_DIGESTS` | empty | Local runs and tests only, without `AISOLATE_CODE_DIGEST`: a directory of code and the `sha256:` digests it must hold; nothing renders them in a cluster |
| `AISOLATE_DATASOURCE_<i>_ID`, `_URL`, `_USERNAME`, `_PASSWORD` | unset | Every data source the version resolves (its airlock's, its space's and the global ones), `<i>` from 0 in the order of the ids: id and URL as values, user and password from that source's Secret. A handler reaches one through `aisolate.dataSource(id)` |
| `AISOLATE_LLM` | required | The main LLM's id, the one that answers; always one of the `AISOLATE_LLM_<i>_ID` |
| `AISOLATE_LLM_<i>_ID`, `_PROVIDER`, `_URL`, `_MODEL` | required | Every LLM the airlock sees (its own, its space's and the global ones, the nearest of an id), `<i>` from 0 in the order of the ids, read until the first missing `_ID`. A blank one, an id twice or a provider other than `ollama`, `openai` or `bedrock` refuses the start, and so does a `bedrock` one without both its keys or whose URL names no AWS Region (its host holds `bedrock-runtime.<region>`, as in `https://bedrock-runtime.eu-central-1.amazonaws.com`); no default. Code reaches one through `aisolate.llm(id)` |
| `AISOLATE_LLM_<i>_API_KEY` | unset | An `openai` LLM's API key, from its Secret: the bearer of its requests, none without one |
| `AISOLATE_LLM_<i>_ACCESS_KEY_ID` | unset | A `bedrock` LLM's AWS access key id, from its Secret's `accessKeyId`; required for one. With the secret below and the Region its URL names, it signs every request (Signature Version 4) |
| `AISOLATE_LLM_<i>_SECRET_ACCESS_KEY` | unset | That access key's secret, from its Secret's `secretAccessKey`; required for a `bedrock` LLM |
| `AISOLATE_MODEL_READ_TIMEOUT` | `90s` | A stuck model becomes an `error` event |
| `AISOLATE_EXCHANGE_MAX_DURATION` | `8m` | The budget of one exchange, checked before each model round and after each tool call |
| `AISOLATE_TOOLS_CALLS_PER_MINUTE` | `30` | The calls one person (the token's `sub`) may make in any 60 seconds through this version's door to its tools, with their calls to it through its lending entry, one window for both: the install's figure, `platform.tools.callsPerMinute`, which the refusal names. Java binds it as `aisolate.tools.calls-per-minute`. At least 1, or the pod does not start. An empty value is the default in the Python pod and fails the Java pod's start. The controller sets it on the airlock pods of every chat version and every connector, and on no gateway's |
| `AISOLATE_TOOLS_PODS` | `1` | How many airlock pods of the version share that figure, the Deployment's replicas (`platform.airlock.replicas`): each pod admits `max(1, ⌊calls per minute ÷ pods⌋)` calls per person in any 60 seconds and keeps no state with its siblings, so together they never pass the figure. Java binds it as `aisolate.tools.pods`. At least 1, or the pod does not start; empty as above. Set by the controller on the same pods |
| `MANAGEMENT_OTLP_TRACING_ENDPOINT` | unset | The trace collector's OTLP/HTTP base URL; the pod appends `/v1/traces`. Unset or blank: no span leaves the pod ([Observability](observability.md#traces)) |
| `AISOLATE_AUDIT_URL`, `AISOLATE_AUDIT_TOKEN_FILE` | empty | The backend's audit ingest, `http://backend.<namespace>.svc:8085/v1/audit/events`, and the airlock's ingest token the controller mounted, `/var/run/aisolate/audit/token`, read for every send. A pod with a URL, on a sealing install, seals every line with the asker's key and asks the key endpoint beside the ingest for it (a development install's pod asks for none, `AISOLATE_AUDIT_TEXT`): the URL's last path segment replaced by `keys`, `http://backend.<namespace>.svc:8085/v1/audit/keys`, with the same token. Empty URL (headless): the lines go to stdout alone, in clear ([Audit](audit.md)) |
| `AISOLATE_AUDIT_TEXT` | empty | Whether a pod with an ingest seals its lines: `sealed` (empty too), or `clear`, which asks for no key and writes clear lines to stdout, its buffer and the backend. The controller renders it beside `AISOLATE_AUDIT_URL`, always, `sealed` included; a pod without an ingest is given none and writes clear lines whatever the install says. A gateway's pod reads it as an airlock pod does: with `clear` it asks for no key, the token's or a named person's, and writes its request, answer and refusal lines in clear. Any other value than the two words stops the pod at start with `AISOLATE_AUDIT_TEXT must be sealed or clear, not "<value>"`, in both runtimes ([Audit](audit.md#a-development-install)) |
| `AISOLATE_AUDIT_BUFFER_DIR` | `/var/lib/aisolate/audit` | The lines not yet handed over, one file each, on the pod's `emptyDir`; at most 64 MB (`aisolate.audit.buffer-max`) |
| `AISOLATE_AUDIT_FAIL_CLOSED` | `true` | With the buffer full, refuse new questions with 503 `audit unavailable` until it drains; with the asker's key not to be had, refuse that request alike; `false` answers on and drops the lines that do not fit or have no key, counted in `aisolate.audit.dropped` |
| `AISOLATE_AUDIT_STDOUT` | `true` | Print every audit line to stdout too, for a SIEM; always on without an ingest. With an ingest on a sealing install the line is the sealed one, and AIsolate's own code writes no text in the pod's log lines on the same stdout either, so the SIEM gets none from it there (on a development install the line itself holds the text); an airlock's handler code can still log what it sees, itself or in the message of an `LlmException` (Python: `LlmError`) it fails with, which the pod logs as written ([Security, Residual risks](security.md#residual-risks)) |
| `AISOLATE_CONVERSATIONS_URL` | empty | The backend's conversation endpoints, `http://backend.<namespace>.svc:8085/v1/conversations`, where an airlock that keeps conversations keeps them: the pod adds `/open` and `/exchanges` and calls both, and the history requests (`/<space>/<airlock>[/<id>]`), with the ingest token of `AISOLATE_AUDIT_TOKEN_FILE`, so a URL without that file refuses the start. The controller sets it from its `conversations.url` when the audit ingest is on too. Empty (headless): an airlock that keeps conversations keeps them in the pod's own memory, at most 1,000 conversations of 20 questions for each airlock the pod serves, the one idle longest dropped first; a restart empties it and replicas do not share it, and the airlock's history endpoints answer 404. The call to the backend goes to this URL alone: the pod's client follows no redirect and uses no proxy, and the Python pod's ignores `SSL_CERT_FILE` too, whatever the environment says |

## MCP server

| Variable | Default | Meaning |
|---|---|---|
| `AISOLATE_ISSUER_URI`, `AISOLATE_AUDIENCE` | as above, `aisolate` | Independent token validation |
| `AISOLATE_ROLES_CLAIM` | `realm_access.roles` | Where the rules read the user's roles |
| `AISOLATE_CONFIG_DIR`, `AISOLATE_CONFIG_REVISION` | required, empty | The same version's documents and revision as its airlock pod; the policy comes from there, parsed at start, and only that revision answers (any other is a silent deny) |
| `AISOLATE_CODE_URL`, `AISOLATE_CODE_DIGEST`, `AISOLATE_CODE_TOKEN_FILE` | empty | As for the airlock pod: the version's code, fetched at start and checked against its digest |
| `AISOLATE_PLUGINS_DIR`, `AISOLATE_PLUGIN_DIGESTS` | empty | As for the airlock pod: local runs and tests only |
| `AISOLATE_DATASOURCE_<i>_ID`, `_URL`, `_USERNAME`, `_PASSWORD` | none | Every data source the version resolves, the same entries as its airlock pod's; one connection pool per entry, the read-only role's user and password from that source's Secret |
| `MANAGEMENT_OTLP_TRACING_ENDPOINT` | unset | As for the airlock pod |

At start the MCP server loads every plugin on its classpath and in the airlock's fetched code, and the rule sets
at `aisolate/rules/<entity>.json`. It publishes the tools the airlock lists, over the entities they declare,
each on its plugin's data source. It refuses to start, where the [deploy](api.md#the-deploy-call) refused the
same code before it reached a pod:

- without a plugin, or with a rule set at another path;
- with a tool name, an entity or a rule set twice;
- with a plugin that declares entities and names no data source;
- with an entity whose row key is not one of its columns, or a rule whose `columns` or `row_filter` names a
  column its entity does not declare;
- with a plugin whose data source the airlock does not resolve.

## The pods of an airlock

What the controller renders for version `v` of airlock `a` of space `s`, the same shape for both languages: only the images differ
(`aisolate/airlock` and `aisolate/tool-server`, or `aisolate/airlock-python` and `aisolate/tool-server-python` for a
Python project's `jar.language`), and the egress proxy's variables. An airlock without a version gets no pod;
the MCP server exists only when the version has code and lists a tool of its own in `tools` (a borrowed tool,
`<airlock>/<tool>`, is not its own). What both runtimes do with these
inputs is pinned, case by case, in [`conformance/cases`](../conformance/README.md).

| | Airlock pod | MCP server |
|---|---|---|
| Container | `airlock` | `tools` |
| Ports | `http` 8080 (Service 8080), `lending` 8082 (a chat version's: Service 8082, on no Ingress, the lending entry, [Lending](#lending)), `management` 9464 | `http` 8081 (Service 8081), `management` 9464 |
| Replicas, strategy | `platform.airlock.replicas`, `Recreate` | 1, `Recreate` |
| Resources | `platform.airlock.resources` | `platform.toolServer.resources` |

- **Probes and metrics**, on 9464 only and without a token: readiness `GET /actuator/health/readiness` (after 10 s,
  every 5 s, 30 failures), liveness `GET /actuator/health/liveness` (after 60 s, every 10 s), answered 200
  `{"status":"UP"}` or 503 `{"status":"DOWN"}`, and `GET /actuator/prometheus`. A pod labelled
  `aisolate.dev/scraper: "true"`, in any namespace, may reach 9464; no Service exposes it.
- **Security context**: no privilege escalation, a read-only root filesystem, every capability dropped;
  `runAsNonRoot` (the images run as the numeric user `10001:10001`), seccomp `RuntimeDefault`, no service-account
  token; `platform.airlock.runtimeClassName` and the `platform.scheduling` node selector and tolerations when set.
  The only writable paths are emptyDirs: `/tmp` (2 GiB; 256 MiB on the discovery pods), which holds the fetched code,
  and the audit buffer.
- **Labels and annotations**: `aisolate.dev/role` (`airlock`, `tool-server`, `discovery`), `aisolate.dev/space`,
  `aisolate.dev/airlock`, `aisolate.dev/version` and `aisolate.dev/managed-by: controller` on every object; the pod template's
  annotation `aisolate.dev/revision: <revision>`, so a new revision rolls the pods and a sibling's change rolls none.
  The Ingress rule (path prefix `/v1/spaces/s/airlocks/a/versions/v/`) carries `nginx.ingress.kubernetes.io/proxy-read-timeout:
  "600"` and `nginx.ingress.kubernetes.io/proxy-buffering: "off"`: an exchange streams for minutes.

| Mount | Path | Pods |
|---|---|---|
| `config`, the ConfigMap `s-a-v-config`, read-only | `/etc/aisolate`, `AISOLATE_CONFIG_DIR` | both |
| `code-token`, the Secret `s-a-v-code`, read-only | `/var/run/aisolate/code/token`, `AISOLATE_CODE_TOKEN_FILE` | both, when the version has code and the install a backend |
| `tmp`, emptyDir | `/tmp` | both |
| `audit-token`, the Secret `s-a-v-audit`, read-only | `/var/run/aisolate/audit/token`, `AISOLATE_AUDIT_TOKEN_FILE` | the airlock pod, with the audit ingest |
| `audit-buffer`, emptyDir of 96 MiB | `/var/lib/aisolate/audit`, `AISOLATE_AUDIT_BUFFER_DIR` | the airlock pod, with the audit ingest |
| `lending`, the Secret `s-a-v-lending`, read-only | `/var/run/aisolate/lending`, `AISOLATE_LENDING_DIR` | both pods of a chat version, the MCP server with `lent.json` alone; a connector's pod, with a `borrowed.json` that lists nothing; a gateway's pod none ([Lending](#lending)) |

The controller derives both tokens from the install's ingest key (`AISOLATE_CONTROLLER_AUDIT_INGESTKEY`, the chart's
Secret `audit-ingest`),
so each admits one version's lines and conversations, or one version's code, and nothing else. A pod only reads the
file. The controller sets `AISOLATE_CONVERSATIONS_URL` on the airlock pod's `airlock` container alone, and only when
its `conversations.url` is set and the audit ingest is on: the pod calls the conversation endpoints with the audit
token, and refuses to start given the URL without `AISOLATE_AUDIT_TOKEN_FILE`. An
`openai` LLM's API key, a `bedrock` LLM's two keys and a data source's login reach the pods as variables from
their own Secrets, never as files: `AISOLATE_LLM_<i>_API_KEY` from the Secret's `apiKey`;
`AISOLATE_LLM_<i>_ACCESS_KEY_ID` and `_SECRET_ACCESS_KEY` from its `accessKeyId` and `secretAccessKey`;
`AISOLATE_DATASOURCE_<i>_USERNAME`, `_PASSWORD`. An LLM's keys reach the airlock pod alone.

### The code

No code object reaches the cluster: the backend keeps a version's artifact (a jar, or a Python project's zip) and
serves it on its cluster-internal port 8085, never on the API or the Ingress. A pod whose version has code, before it
serves anything:

1. sends `GET AISOLATE_CODE_URL` (`<backend>/v1/code/s/a/v/<digest>`) with the bearer read from
   `AISOLATE_CODE_TOKEN_FILE`. A connection failure, a 429 or a 5xx is retried;
   any other answer refuses at once;
2. streams the body under `/tmp` (a jar to `/tmp/aisolate/code/aisolate-code.jar`, a Python zip to
   `/tmp/aisolate/fetched/aisolate-code.zip`) and hashes it on the way; other bytes than `AISOLATE_CODE_DIGEST` refuse
   and leave no file;
3. loads it, the jar's classes or the zip's package ([The Python artifact](python-artifact.md#delivery-and-loading-the-pods)).

Any refusal fails the start, and readiness never says UP before the code is loaded; Kubernetes restarts the pod. A
digest without `AISOLATE_CODE_URL` refuses too.

### Start checks

Data source URLs are JDBC URLs (`jdbc:postgresql://host:port/db`); the login comes from the variables,
never from the URL. The documents must load whole, without an unknown key, a dangling reference or a revision
mismatch.
No partial configuration is ever served.

### Tokens

Both pods validate every request's bearer themselves: the signature against the issuer's JWKS (the algorithm the key
names; never `none` or an HMAC), `iss` exactly `AISOLATE_ISSUER_URI`, `aud` holding `aisolate`, `exp` and `nbf` with
60 s of skew, a non-blank `sub`. `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWKSETURI`, when the chart sets it, names
the JWKS in the cluster instead of the issuer's discovery document. The airlock answers a missing or invalid token
401 `{"status":401,"title":"Unauthorized"}` (`application/problem+json`) with `WWW-Authenticate: Bearer
resource_metadata="<AISOLATE_PUBLIC_URL>/.well-known/oauth-protected-resource"`; only `/actuator/health/**`,
`/actuator/prometheus` and `/.well-known/**` (the RFC 9728 document: `resource` the public URL,
`authorization_servers` the issuer, `scopes_supported` `aisolate`) answer without one. CORS on `/v1/**`,
`/.well-known/**` and `/readyz`: the configured origins, methods GET, POST, PUT, DELETE and OPTIONS, headers
`Authorization`, `Content-Type`, `Accept` and `If-Match`, `AIsolate-Cluster`, `AIsolate-Cluster-Reason` and
`Content-Disposition` exposed, no credentials, max-age 3600; a preflight needs no token. The MCP server answers `POST /mcp` on 8081 (MCP streamable
HTTP, stateless, JSON responses) to its own airlock pod alone; a request without a valid token is 401 with no body.

### Lending

Every chat version and every connector has one Secret, `s-a-v-lending`, owned by the version, which its pods (both of a
chat version's, a connector's one) mount at `/var/run/aisolate/lending` (`AISOLATE_LENDING_DIR`) as a volume, never with
`subPath`, which the kubelet does not refresh. The Secret, the volume, the variable and the airlock pod's port `lending`
are in the pod template from the version's first render, lending or not, so a lending changes the Secret's contents and
nothing of the template. The Secret holds two files, always both:

| File | Read by | Holds |
|---|---|---|
| `lent.json` | both pods | What this version lends: `{"to": [{"space", "airlock", "tools", "secretSha256"}]}`, one entry per borrowing airlock, by airlock id: its space, its id, the tools lent to it and the lowercase hex SHA-256 of the lending's secret. Empty unless the version is its airlock's lending version |
| `borrowed.json` | the airlock pod alone | What this version's airlock borrows: `{"from": [{"space", "airlock", "version", "kind", "url", "secret", "tools"}]}`, one entry per lending to the airlock, by lending airlock id: the lending airlock's space and id, the label of its lending version, its `kind` (`airlock` for a chat version, `connector` for a connector, the controller's word, written from the lending version's document), `url` (`http://<space>-<airlock>-<version>-airlock:8082/lending/mcp`, the lending version's airlock pod), the secret and `tools`, those this version lists and may borrow |

The MCP server (a connector has none) mounts `lent.json` alone, so it holds hashes and no secret. Every chat version of
a borrowing airlock holds the secret of every lending to its airlock, also when it lists none of that airlock's tools.

**The lending entry.** The airlock pod serves the lending port, 8082, whenever the controller names a lending directory,
which it does for every chat version and every connector, and for no gateway. The Java airlock's property is
`aisolate.lending.dir` (the variable `AISOLATE_LENDING_DIR` above; blank opens no lending port) and its port
`aisolate.lending.port`, 8082; the Python airlock reads the variable and serves the port as a third server of its own.
On it `POST /lending/mcp` is the lending entry, which a borrowing airlock's pod asks for the tools this version lends it
([Security, The lending entry's path](security.md#the-lending-entrys-path)): the lending airlock's pod serves it, and
the airlock pod of a borrowing airlock calls it ([The borrowing side](#the-borrowing-side)). A request that is not a
proven request to `/lending/mcp` is a 404, as is the lending path on the chat port; a chat version that is not its
airlock's lending version holds no hash and answers 404 to everything on its port ([What the 404
covers](security.md#the-lending-entrys-path)).

Both pods read `lent.json` at each request, and nothing is cached between two: the airlock pod for each request at the
entry, the MCP server for each call that carries the lending's mark (`_meta.borrower`), so a lending made, changed or
withdrawn holds at the next request after the kubelet has refreshed the file, with no restart. A file that is missing,
unreadable or not the controller's lends nothing. The MCP server reads it for no other call. The entry never reads the
lending airlock's `callers` or `toolCallers`: the lending stands in their place, and a machine client is admitted by
the airlock's own `access.clients` alone ([Security, The gates](security.md#the-gates)).

Each lending has a Secret of its own, `lending.<lender>.<borrower>` (airlock ids hold no dot, so the name reads one
way): Opaque, with the keys `secret`, 43 characters, the base64url form without padding of 32 random bytes, and
`lending`, the lending as JSON, which no reconciler reads back. Its labels are `aisolate.dev/managed-by: controller`,
`aisolate.dev/role: lending`, `aisolate.dev/airlock: <lender>` and `aisolate.dev/borrower: <borrower>`, and the
lending Airlock owns it, so the cluster deletes it with the Airlock. The lending Airlock's reconciler alone writes
and removes it: each pass removes the Secrets of lendings that no longer hold first, then writes the ones that
stand. A Secret is kept while its lending holds, and made anew when the lending is made anew (removed and added
again, its lending version stopped and started, the Secret deleted). A reconciler takes a Secret's value only from one
the lending Airlock owns: a Secret written by hand lends nothing. Who lends what to whom, from which version
and at which address comes from the Airlocks and versions; a lending Secret gives its `secret` alone, and the hash in
`lent.json` is that value's.

Making, changing or withdrawing a lending restarts no pod of either airlock and changes no Deployment, no ConfigMap and
no version's revision (the `status.revision` of the `Space` and of every `Airlock` in it, their release's, does
change). The kubelet refreshes a mounted Secret in place, so the files change within about 90 seconds, not at once.
What a lending leaves out is told in the `status.problems` of the lending Airlock and of the borrowing version
([Documents](documents.md#what-a-lending-leaves-out)). The lending airlock's pod serves what a lending lends at 8082
(above); the borrowing airlock's pod calls it ([The borrowing side](#the-borrowing-side)).

### The borrowing side

The airlock pod of a chat version that lists a borrowed tool in its `spec.tools`
([Documents, A borrowed tool](documents.md#a-borrowed-tool)) reads `borrowed.json` at each exchange, once, as the
exchange starts, and keeps nothing of it, of a list or of an answer for the next: a lending made, moved or withdrawn
holds at the next exchange, and the kubelet's refresh of the Secret (about 90 seconds) is the only delay. A version that
lists no borrowed tool never reads the file. The file is read whole or not at all: it is the controller's, or the pod
borrows nothing. Among what the reader checks, each entry's `url` must equal, exactly, the address its own `space`,
`airlock` and `version` give, `http://<space>-<airlock>-<version>-airlock:8082/lending/mcp`. A file that names any other
address lends nothing, so the person's token goes to the lending pod's address alone. A file in which an entry has no
`kind`, or holds another word than `airlock` or `connector`, lends nothing too: the reader takes it for none. An absent
or unreadable file lends nothing, and each tool the version borrows is then told to the person as `not_lent`. The
exchange lists each lending airlock once, all at once, for 3 seconds at most (or the exchange's time left, when that is
less), and each borrowed call waits 20 seconds at most (or the time left): the same limit as a call to the version's own
tool server. Neither is a setting; there is no retry. The pod sends the lending's secret in `AIsolate-Lending` to that
address and to no other, and writes it in no log line, span, exception message, metric or audit line. The chart renders
nothing more for this: the egress rule and the mount are the controller's ([Lending between
airlocks](security.md#lending-between-airlocks)). What the exchange does with the answers: [Security, A borrowed
call](security.md#a-borrowed-call).

### A gateway pod

A version with a `gateway` block ([Documents](documents.md#a-gateways-document)) runs on the Java airlock's image
(`aisolate/airlock`), as one pod and no MCP server, and the controller renders it from the same documents with these
differences. A Python pod refuses to start for a gateway: the endpoint is built once, in the Java airlock.

- **The models.** `AISOLATE_LLM_<i>_*` are the entries `gateway.models` names, in id order, and no other model's entry
  or
  credentials. There is no `AISOLATE_LLM`: a request names its model. The pod refuses to start when a model its block
  names is missing from its catalogue. Its NetworkPolicy reaches those models' hosts alone, and the release checks those
  models' hosts alone.
- **No lending.** A gateway pod has no lending port, Secret, mount or variable, and its NetworkPolicy no lending rule.
- **No data source, no conversation.** The pod gets no `AISOLATE_DATASOURCE_<i>_*` and no `AISOLATE_CONVERSATIONS_URL`:
  a gateway keeps no conversations, its callers send their whole history each time.
- **The settings** are the three values of the chart's `platform.gateway`, which the controller reads as
  `aisolate.controller.gateway.*` and every gateway pod receives alike, in the table below.

| Chart value | Default | Pod variable | Meaning |
|---|---|---|---|
| `platform.gateway.maxRequestBytes` | `1048576` | `AISOLATE_GATEWAY_MAX_REQUEST_BYTES` | The largest request body, in bytes: past it, 413 and no model reached, with a `refusal` line (`size`). The gateway's Ingress carries `nginx.ingress.kubernetes.io/proxy-body-size` of twice this, so a body up to it is refused by the pod, with its line, and one beyond it by the ingress, with no line |
| `platform.gateway.maxAnswerBytes` | `1048576` | `AISOLATE_GATEWAY_MAX_ANSWER_BYTES` | The largest answer, measured as `answer_bytes`: the `answer` part in the longer of its canonical form and the one with each decimal written in full ([Audit](audit.md#gateway-lines)). Past it the answer is cut, the line holds what was delivered and the outcome is `cut` |
| `platform.gateway.auditBufferBytes` | `268435456` | `AISOLATE_AUDIT_BUFFER_MAX` | The pod's buffer of unsent audit lines, in place of an airlock's 64 MB: a line can pass a megabyte. Full, the pod refuses with 503 `audit unavailable` when `platform.audit.failClosed` is on, while the calls it admitted still write their lines. Its `audit-buffer` emptyDir holds the buffer and, beyond it, the more of half the buffer and eight of the backend's largest lines (four calls' two lines each): `auditBufferBytes + max(auditBufferBytes / 2, 8 × max(1048576, 4 × ⌈(max(maxRequestBytes, maxAnswerBytes) + 16) / 3⌉ + 65536))`, a 384 MiB limit by default and about 12.2 MiB at the chart's 1 MiB floor. It counts toward the pod's ephemeral-storage limit, and past it the kubelet evicts the pod, its buffered lines with it |

Each setting is at least 1, or the controller does not start. A value the settings leave out takes its default, so an
install whose settings predate gateways keeps working. `AISOLATE_MODEL_READ_TIMEOUT` and
`AISOLATE_EXCHANGE_MAX_DURATION` apply to a gateway's call as to an exchange: a call that passes either is 504
`timeout`.

A gateway needs the backend: without the audit ingest the controller holds the version back as `Invalid`. The backend
takes the two limits as `AISOLATE_GATEWAY_MAX_REQUEST_BYTES` and `AISOLATE_GATEWAY_MAX_ANSWER_BYTES`
([Backend](#backend)); the chart sets both from `platform.gateway`.

### A connector pod

A version with a `connector` block ([Documents](documents.md#a-connectors-document)) runs on the Java airlock's image
(`aisolate/airlock`), as one pod and no MCP server, and the controller renders it from the same documents with these
differences. A Python pod refuses to start for a connector, as for a gateway: the Python airlock stops with
`AISOLATE_VERSION names a connector, which runs on the Java airlock's image`.

- **Its tool server.** The pod is given the one tool server its block names, and no model, no data source and no
  conversation: no `AISOLATE_LLM*`, no `AISOLATE_DATASOURCE_<i>_*` and no `AISOLATE_CONVERSATIONS_URL`. Its documents
  are served the `Airlock` with that one tool server and without its `lending` block
  ([Documents](documents.md#names-ids-and-revision)).
- **Seven variables,** in the table below. Not `AISOLATE_TOOL_SERVER_*`, which names the version's own MCP server. The
  controller renders them and the pod reads them. Besides them the pod has the person's call limit,
  `AISOLATE_TOOLS_CALLS_PER_MINUTE` and `AISOLATE_TOOLS_PODS`, as every pod that serves the lending entry has.
- **Lending, as any lending version, and nothing borrowed.** The pod has the lending files, with a `lent.json` that
  lists what the version lends when it is its airlock's lending version, and a `borrowed.json` that lists nothing: a
  connector borrows nothing, so its pod holds no lending's secret and reaches no lending pod.
- **The Service names the lending port, 8082, alone.** No person asks a connector, so no Ingress routes to it and its
  NetworkPolicy has no rule for the ingress controller. The pod's container still declares port 8080, where its process
  listens and which nothing reaches.
- **Its policy.** It admits the scrapers on the management port, as every pod does, and, when it is its airlock's
  lending version, the airlock pods of each airlock its airlock lends to, on the lending port. It reaches kube-dns, the
  tool server's host, the trace collector's, the backend's ingest port (when the install has one) and the identity
  provider, and nothing else: no model, no data source, no MCP server and no lending pod. It has the egress proxy's rule
  only when the tool server's host, the identity provider's (its issuer, its JWK set or its token endpoint) or the
  trace collector's is
  proxied: a rule for any other reason would give it every proxied domain, the model hosts among them ([Security,
  Residual risks](security.md#residual-risks)).
- **It serves the lending entry,** when it is its airlock's lending version, and answers 404 to every request on its
  lending port when it is not, as a chat version does. It exchanges the person's token at the identity provider
  (RFC 8693), lists and calls its tool server's read-only tools with the exchanged token, turns the answers into rows or
  passages and writes its own audit lines ([Connectors](connectors.md)).
- **It refuses to start** without `AISOLATE_CONNECTOR_TOOL_SERVER` (equal to the id its block names), `_URL`,
  `_AUDIENCE` or `_CLIENT_SECRET`, with `AISOLATE_CONNECTOR_MAX_ANSWER_BYTES` below 1, with `_AUDIENCE` one of the
  audiences the pod accepts (`spring.security.oauth2.resourceserver.jwt.audiences`: every exchanged token would name
  an audience an airlock takes, and every call would fail), or, when it accepts other than exactly one audience,
  without `_CLIENT_ID`. A pod that is no connector's refuses to start when it is given any of
  `_TOOL_SERVER`, `_URL`, `_AUDIENCE`, `_CLIENT_ID`, `_CLIENT_SECRET` or `_TOKEN_URI`, so that no chat or gateway pod
  makes a connector's entry and no pod but a connector's holds a tool server's secret. Each sentence names the
  variable and never a secret.
- **A Secret changed in place reaches the pod at its next restart,** since `secretKeyRef` is read when the pod starts.
  Naming another Secret in the tool server's `secretRef` restarts the pod at once.

The seven variables, each with what it holds:

| Variable | Meaning |
|---|---|
| `AISOLATE_CONNECTOR_TOOL_SERVER` | The tool server's id |
| `AISOLATE_CONNECTOR_URL` | Its `url` |
| `AISOLATE_CONNECTOR_AUDIENCE` | Its `audience` |
| `AISOLATE_CONNECTOR_CLIENT_ID` | Its `clientId`, set only when the document writes one. Without it the pod takes its own audience, `spring.security.oauth2.resourceserver.jwt.audiences` (`aisolate`), the audience every token for AIsolate carries; a pod that accepts other than exactly one audience and is given none does not start |
| `AISOLATE_CONNECTOR_CLIENT_SECRET` | The client's secret, by reference alone: a `secretKeyRef` to the Secret `secretRef` names, key `clientSecret`, not optional. No document, ConfigMap or other pod's environment holds it, and a pod without the Secret does not start |
| `AISOLATE_CONNECTOR_TOKEN_URI` | The identity provider's token endpoint, the chart's `platform.identity.tokenUri` ([Install](install.md#a-connectors-identity-provider)), set only when the install gives one. Empty, the pod reads the endpoint from the issuer's discovery document at its first exchange and keeps it for its life. A pod that is no connector's refuses to start given it |
| `AISOLATE_CONNECTOR_MAX_ANSWER_BYTES` | The largest answer the pod will take from the server, in bytes: the chart's `platform.connectors.maxAnswerBytes`, `262144` by default, at least 1, or the controller does not start |

A connector needs no backend. On an install without one, the controller holds the version back as `Invalid` while the
Secret its tool server names is absent or holds no `clientSecret`, and looks again every 30 seconds ([What the
controller checks](release.md#what-the-controller-checks)).

**With a backend nothing new is configured for a tool server or a connector.** The tool server's address, audience and
client are set on the airlock, in the AIsolate UI's Tool servers tab or through the API, never by a variable or a chart
value, and the client's secret is sealed under `AISOLATE_CREDENTIALS_KEY` and written into a Secret in
`AISOLATE_CLUSTER_NAMESPACE` like any other credential
([Documents](documents.md#an-airlocks-tool-servers-in-the-aisolate-ui-and-the-api)). The backend reads a connector's
state from its AirlockVersion with the Role it already has. A deploy writes no tool server.

### Network and egress

- **The door to the tools.** The two variables `AISOLATE_TOOLS_CALLS_PER_MINUTE` and `AISOLATE_TOOLS_PODS` are rendered
  on the airlock pods of every chat version and every connector, since each serves the lending entry, which shares the
  person's limit with the door, and making or withdrawing a lending restarts no pod; a gateway's pods get neither and
  are untouched. Those pods (`Recreate`) restart when `platform.tools.callsPerMinute` or the replica count changes. A
  version whose airlock names no `toolCallers` still serves no door (404): the door is decided by `toolCallers` in its
  documents, not by the variables. The door's endpoint is under the path the version's Ingress already routes to its
  airlock pod, and the MCP server's NetworkPolicy keeps its one ingress rule, from its own airlock pod, so the door
  changes no Ingress and no NetworkPolicy.
- **Lending.** A lending adds an ingress rule to the NetworkPolicy of the lending version's airlock
  pod, from the airlock pods of the borrowing airlock (every version of it, selected by its airlock's id), and an
  egress rule to that of each chat version of the borrowing airlock, to the lending version's airlock pod alone, not
  its MCP server and not another version, both on 8082 alone. A gateway of the borrowing airlock gets no egress rule,
  and a connector, which borrows nothing, gets none either. The MCP server's NetworkPolicy does not change, and no
  Ingress routes to 8082.
- With the proxy, the Java pods get
  `JDK_JAVA_OPTIONS` (`-Dhttps.proxyHost=egress -Dhttps.proxyPort=3128 -Dhttp.nonProxyHosts=…`); the Python pods get
  `HTTPS_PROXY=http://egress:3128` and the same exceptions as `NO_PROXY`. The exceptions are the admin's mapped hosts,
  the identity provider's issuer, JWKS and token hosts (unless proxied), `localhost`, `*.svc` and `*.cluster.local`.

## Controller

`POD_NAMESPACE` is the namespace it watches. `/etc/aisolate/settings.yaml`, rendered by the chart into a
ConfigMap, holds the installation's settings under `aisolate.controller.*`: the ingress host, class and
public URL; the airlock and tool server images, their pull policy and `allowTags` (off, an image without a
digest refuses to bind and the controller does not start); the application users' identity provider's issuer, JWKS
URI, token URI (`identity.tokenUri`, the chart's
`platform.identity.tokenUri`: given to a connector's pod alone, as `AISOLATE_CONNECTOR_TOKEN_URI`; empty, the pod
discovers it) and egress peer; the DNS and ingress peers; `egress.hosts`, the NetworkPolicy peer for each host the
LLMs and the
data sources of the global level, a space or airlock may name (a `cidr` of `/8` or longer or selectors, never both,
and a port; a wider block or a missing port refuses to bind and the controller does not start); the egress proxy, its host, port and the domains it lets
through; the airlock pods' replicas and the runtime class of every pod; CORS origins; `observability.otlpEndpoint`, where the pods send
their traces; `audit.url`, `audit.failClosed` and `audit.stdout`, where and how the airlock pods hand over their
audit lines (an empty URL without the AIsolate UI); `audit.text`, the chart's `platform.audit.text`, whether those pods
seal them: `sealed` (also when the key is absent or blank) or `clear`, rendered into every airlock pod that has an
ingest as `AISOLATE_AUDIT_TEXT`; any other value stops the controller at start; `code.url`, the backend's code endpoint the pods fetch an
airlock's code from (`http://backend.<namespace>.svc:8085/v1/code`, empty without the AIsolate UI);
`gateway.maxRequestBytes`, `gateway.maxAnswerBytes` and `gateway.auditBufferBytes`, the chart's `platform.gateway` ([A
gateway pod](#a-gateway-pod));
`connectors.maxAnswerBytes`, the chart's `platform.connectors.maxAnswerBytes` (default 262144, at least 1, or the
controller does not start): the largest answer a connector's pod will take from its tool server, rendered as
`AISOLATE_CONNECTOR_MAX_ANSWER_BYTES` ([A connector pod](#a-connector-pod));
`conversations.url`, the backend's conversation endpoints the airlock pods keep conversations at
(`http://backend.<namespace>.svc:8085/v1/conversations`, empty without the AIsolate UI; the pods are given none
either when the audit ingest is off, since the ingest token that authorises their calls comes with it);
`llms.bedrock.crossRegion`, the chart's `platform.llms.bedrock.crossRegion`, the Bedrock models a version may see,
whether defined on the `Global`, a space, an airlock or the version: `any` (the default, also when the key is
absent), `geography` (model ids and geography profiles, such as `eu.…`) or `none` (model ids alone). A version that
sees a Bedrock model the setting does not admit is `Invalid` and runs nothing, as for a host the admin did not map;
a global one is left out of every catalog, with the problem on the `Global`'s status ([What the controller
checks](release.md#what-the-controller-checks)). The value is read exactly: any other, a blank one, `GEOGRAPHY` or
`Geo-graphy` included, refuses to bind and the controller does not start. It judges `provider: bedrock` models
only.
`tools.callsPerMinute`, the chart's `platform.tools.callsPerMinute` (default 30): the calls one person may make in a
minute through one version's door to its tools, with their calls to that version through its lending entry, one window
for both. The airlock pods of a version share it, each admitting its share, `max(1, ⌊figure ÷ replicas⌋)`, so the
controller refuses to start when it is below 1 or below `platform.airlock.replicas` (`platform.tools.callsPerMinute is
at least platform.airlock.replicas, 3, not 2`): a version's pods together would pass the figure otherwise. The refusal
is install-wide, not per airlock: with the default of 30, more than 30 airlock replicas stops the controller whether or
not any airlock opens a door, and an install that needs more replicas raises the limit. The chart refuses it at render
too.
`lending.maxAirlocks`, the chart's `platform.lending.maxAirlocks` (default 8, at least 1): the most airlocks one
version borrows tools from; the backend reads the same value as `AISOLATE_LENDING_MAX_AIRLOCKS`
([Backend](#backend)). The tools of the airlocks past it, counted in the order the version's `spec.tools` first
names them, are left out and told in the version's `status.problems`, and the others stay; a value below 1 refuses to
bind and the controller does not start (`platform.lending.maxAirlocks is at least 1, not 0`); [Lending](#lending).
`AISOLATE_CONTROLLER_AUDIT_INGESTKEY`, from the chart's Secret `audit-ingest`, is the key each airlock's ingest
token Secret and code token Secret are derived from. Label keys and hosts with dots are written
bracketed (`"[kubernetes.io/metadata.name]"`, `"[acme-db.aisolate.svc]"`), or the map binding splits
them.

## Clients

The AIsolate UI and the sample chat take their addresses from the pod's environment when their server starts.
Nothing install-specific is in either image, so one image serves every install. Each image's server reads its
variables, checks them and serves them to the page at `GET /api/config`, same-origin and `no-store`. The values are
public addresses and a public client id: the browser would receive them either way.

| Image | Variable | Required | Default | Chart value |
|---|---|---|---|---|
| UI | `AISOLATE_UI_BACKEND_URL` (the backend's address) | yes | | none: `<scheme>://<platform.backend.host>` |
| UI | `AISOLATE_UI_OIDC_AUTHORITY` (the operators' provider: demo realm `aisolate`) | yes | | none: the issuer the backend trusts for operators |
| UI | `AISOLATE_UI_OIDC_CLIENT_ID` (the UI's client at that provider) | no | `aisolate-ui` | `platform.frontend.oidcClientId` |
| UI | `AISOLATE_UI_TRACE_URL` (a trace viewer, with `{trace_id}`, for an audit event's View trace) | no | none: no View trace link | `platform.frontend.traceUrl` |
| UI | `AISOLATE_UI_CHAT_URL` (the sample chat's address, where a built version's **Try it** opens: the chat reads `?airlock=` and `?version=` from it) | no | none: a built version's row offers Copy endpoint | `platform.frontend.chatUrl`, else `<scheme>://<platform.chat.host>` when `platform.chat.enabled` |
| UI | `AISOLATE_UI_DOCS_URL` (the Help menu's Documentation) | no | `https://aisolate.ai/docs` | `platform.frontend.docsUrl` |
| UI | `AISOLATE_UI_SOURCE_URL` (the Help menu's Source) | no | `https://github.com/reportix/aisolate` | `platform.frontend.sourceUrl` |
| UI | `AISOLATE_UI_ALLOW_HTTP` (admit `http:` addresses) | no | `false` | `"true"` when `platform.ingress.publicUrl` is `http://` |
| chat | `AISOLATE_CHAT_RELEASE_URL` (the release host, whose ingress serves the airlocks) | yes | | none: `platform.ingress.publicUrl` |
| chat | `AISOLATE_CHAT_AIRLOCK_ID` (an airlock to preselect) | no | none: the person picks one | `platform.chat.airlockId` |
| chat | `AISOLATE_CHAT_ALLOW_HTTP` (admit `http:` addresses) | no | `false` | `"true"` when `platform.ingress.publicUrl` is `http://` |

A blank variable counts as unset. The chat discovers the identity provider from the release host; it is not configured
([`apps/chat`](../apps/chat/README.md)); the UI's page is [`apps/frontend`](../apps/frontend/README.md). The chart renders the backend's address, the authority and the release
address from what it already serves or trusts (the hosts, and the issuer from `platform.identity.operators.issuerUri`,
else the shared provider's), so each has no value of its own; the chart's README lists every value. The Source link points at the fork's source when a fork sets
`AISOLATE_UI_SOURCE_URL` or changes its default in the code (AGPL-3.0 section 13).

The rules, for every address:

- It is a URL with a host, without a user or a password.
- Its scheme is `https:`. `http:` is accepted only when the image's `AISOLATE_UI_ALLOW_HTTP` or
  `AISOLATE_CHAT_ALLOW_HTTP` is `true`, as for the compose stack's `http://localhost` hosts. The chart sets the flags on
  an `http://` release alone, so on an `https://` release every address must be `https:`, the trace, chat, docs and
  source links included, and the chart refuses to render an `http://` one. The rule also keeps `javascript:` out of the
  Help menu's links.
- The addresses the code joins paths to (the backend, the authority, the chat, the source and the release) carry no
  query and no fragment, and lose a trailing `/`.
- The trace URL contains `{trace_id}` and is a valid URL with it replaced; parsed, it still holds the id (a `/..` after
  `{trace_id}` would drop it).
- The airlock id is an airlock's id: `a-z`, `0-9` and `-`, starting with a letter, 2 to 41 characters.
- A flag is `true` or `false`.

A missing required variable or a malformed one stops the pod at start. The log names the variable and the rule,
never the value: `AIsolate: AISOLATE_UI_BACKEND_URL is not set (it replaces the build argument NEXT_PUBLIC_AISOLATE_URL)`.
A value that is set is meant: an optional one that is malformed stops the pod too, and nothing is dropped in silence.
In local development the variables are in `.env.local` of its source directory ([`apps/frontend`](../apps/frontend/README.md),
[`apps/chat`](../apps/chat/README.md)).
