# Architecture

How AIsolate is built: the modules of this repository and what depends on what, the two
runtimes under one contract, what runs in the cluster, how an airlock's code travels from a developer's laptop to
its pods. The vocabulary is [Concepts](concepts.md); where each guarantee
is enforced is [Security](security.md); what is stored where is [What AIsolate stores](#what-aisolate-stores); why it is built this
way is [Design decisions](design-decisions.md).

## The modules of this repository

One Gradle build (`settings.gradle.kts`, Java 25), one npm workspace (`package.json`: `libs/ui`,
`apps/frontend` and `apps/chat`) and four Python modules, each with its own `pyproject.toml` and `uv.lock`. Every app depends on
libraries only, never on another app; every library depends only on other libraries.

| Module | Framework | Listens on | Does |
|---|---|---|---|
| `apps/airlock` | Spring Boot, Spring AI, the MCP Java SDK as client | 8080, management 9464, and 8082, the lending entry, on a chat version's or a connector's pod (a connector's serves it when it is its airlock's lending version) | One airlock's endpoint: token, admission, the handlers of its code, the agent loop, grounding, the audit line, the SSE stream. No database of its own. Also the `validate` command, the discovery pods and, built once here in the Java airlock, a gateway's endpoint: OpenAI's chat completions API over the catalogue's models, relayed to Ollama and OpenAI-compatible servers and translated for Bedrock ([Gateways](concepts.md#gateways)). |
| `apps/tool-server` | Spring Boot, the MCP Java SDK as server | 8081, management 9464 | The MCP server of one airlock: its tool plugins, the gates, the rules compiled into one SELECT per call on the plugin's data source. |
| `apps/controller` | Spring Boot, Java Operator SDK, fabric8 | 8082 | Watches `Global`, `Space` and `Airlock`, validates, renders the pod pair and everything around it, reports status. Generates the CRDs into `crds/` (`syncCrds`). |
| `apps/backend` | Spring Boot, JDBC, Flyway, fabric8 | 8080 for the API, 8085 for the ingest | The AIsolate UI's API and the CLI's deploy endpoint; owns the schema; applies every save to the cluster; keeps the audit trail, and serves the people's public keys and the code to the pods. Only with `headless=false`. |
| `apps/cli` | picocli, GraalVM native image | — | `aisolate create`, `login`, `logout`, `build`, `deploy`; the five templates in Java and in Python. |
| `apps/frontend` | Next.js, React, Tailwind | 3000 (3001 in development) | The AIsolate UI. Signs in with PKCE in the browser and calls the backend with the token. |
| `apps/chat` | Next.js, React, Tailwind | 3000 | The sample chat client of the airlock endpoint: sign-in with PKCE, discovery, the SSE stream, the answer with its provenance. |
| `apps/airlock-python` | Starlette, uvicorn, `mcp` as client | 8080, 9464, and 8082, the lending entry, on a chat version's pod | The airlock pod for a Python project: the same contract as `apps/airlock`. |
| `apps/tool-server-python` | Starlette, uvicorn, `mcp` as server, pg8000 | 8081, 9464 | The MCP server for a Python project: the same contract as `apps/tool-server`. |
| `libs/sdk`, `libs/sdk-python` | plain Java; plain Python | — | `ToolPlugin`, `Entity`, `Column`, `Tool`, `GovernedQuery`, `ContextPreparator`, `ConversationMemory`, `AnswerVerifier`, `AIsolateManager`; in Python the same as classes and decorators, plus `aisolate build`. |
| `libs/config` | Jackson, no Spring | — | The three document kinds, the loader and its validation, `llmsOf` and `dataSourcesOf` over the three levels, the rules grammar, URL checks, the revision. |
| `libs/identity` | Spring Security | — | The resource-server `SecurityConfig` (issuer, JWKS, audience, the roles claim, CORS, the RFC 9728 document) and `Principal`. |
| `libs/plugins` | plain Java | — | `CodeFetch`, `JarDigests`, `JarScan`, `CatalogCheck`: fetching the code by digest and finding the plugins and handlers in it. |
| `libs/runtime-python` | Starlette, PyJWT, pg8000, OpenTelemetry | — | What both Python pods share: the server shell, the documents, the token, admission, the artifact, the data source pool, telemetry. |
| `libs/audit-report` | plain Java | — | One exchange as an xBRL-XML instance of the AIsolate Audit taxonomy. |
| `libs/ui` | React, Tailwind | — | `@aisolate/ui`: tokens, primitives, the HTTP and OIDC helpers of the AIsolate UI, and what the UI and the chat share for their run-time settings: reading and checking them at the server's start (`runtime-config`) and the gate that fetches them before the page renders (`RuntimeConfigGate`). |

## Two runtimes, one contract

A project is Python or Java; its airlock runs on the matching images, `aisolate/airlock-python` and
`aisolate/tool-server-python` or `aisolate/airlock` and `aisolate/tool-server`. The controller renders one pod
shape for both and swaps only the image (`spec.jar.language`): the same environment variables, the same mounts,
the same ports, the same probes on 9464 ([The pods of an airlock](configuration.md#the-pods-of-an-airlock)). The Java
runtime is the reference.

The guard is the conformance suite, `conformance/cases/*.json`: admission, token checks, the tool server's gates,
rule evaluation and the compiled statement, SQL safety, grounding, the audit line, the LLM catalog, the code fetch,
the airlock's `conversations` setting, the conversation a chat request names, the calls a pod makes for it and the person's history endpoints,
written as data once and fed to each runtime by a thin runner of its own. Neither image ships unless both runners
pass; a case that fails for one runtime is a divergence to fix, never a case to edit for one side.
The one exception is a gateway's endpoint, built once in the Java airlock: the Python loader takes the `gateway` block
under
the same rules and the Python seal knows the `request` part (both pinned by shared cases), but a Python pod refuses to
start for a gateway. The same holds for a connector, which the Python loader takes under the same rules
(`conformance/cases/documents/connector.json`) and a Python pod refuses to start for.

## In the cluster

- **The controller** is one Deployment per install. It watches the four kinds with the Java Operator SDK, one
  reconciler each. For a valid `AirlockVersion` it renders the airlock pod and, when the version has code and lists a
  tool of its own, its MCP server; the documents' ConfigMap; the code token Secret, the audit token Secret and the
  lending Secret; the Services,
  the Ingress rule for the version's path (none for a connector) and one NetworkPolicy per pod.
- **A gateway's pod** is the one pod of a version with a `gateway` block, on the Java airlock's image: no MCP server, no
  code, no data source and no conversation. The controller gives it the catalogue entries its block names and no other
  model's credentials, a NetworkPolicy that reaches those models' hosts, an Ingress rule for the version's path (whose
  `openai/v1` paths the pod answers) with a body limit of twice `platform.gateway.maxRequestBytes`, and an audit
  buffer of
  `platform.gateway.auditBufferBytes`. It needs the backend: it seals each request and answer with the person's key and
  hands the two lines to the ingest ([A gateway pod](configuration.md#a-gateway-pod), [Audit, Gateway
  lines](audit.md#gateway-lines)).
- **A connector's pod** is the one pod of a version with a `connector` block, on the Java airlock's image: no MCP
  server, no code, no model, no data source and no conversation. The controller gives it its one tool server and,
  by reference to the Secret that holds it, that server's client secret; a Service on the lending port alone, no
  Ingress rule, and a NetworkPolicy that reaches kube-dns, that server's host, the identity provider, the trace
  collector, the backend's ingest port when the install has one, and the egress proxy only when the host of its tool
  server, of the identity provider or of the collector is proxied. It serves the lending entry: it exchanges the
  person's token at the identity provider, lists and calls its tool server's read-only tools with the exchanged token
  and writes its own audit lines ([Connectors](connectors.md), [A connector pod](configuration.md#a-connector-pod)).
- **The pod pair** runs under the restricted Pod Security Standard.
  The airlock pod reaches
  its own MCP server, the hosts of its LLMs and data sources, the identity provider, the backend's ingest port and
  the trace collector; the MCP server reaches its data sources, the identity provider, the ingest port and the
  collector; nothing else, in or out. A host on the proxy list is reached through the egress proxy, CONNECT only.
- **The backend and the UI** exist only with `headless=false`. The backend keeps what the UI defines in its own
  PostgreSQL and applies it to the cluster after every write; its ingest port serves four things to pods and nothing
  else: the audit ingest, a person's public key for an airlock pod to seal audit text with, a person's conversation
  (an open after admission, an append, the pod's second call after the audit line, and the history requests the pod makes for a person who reads or deletes their conversations, with the person's token beside the version's ingest token) and the code fetch. The UI
  runs in the browser against the backend's API.
- **Headless**, the organisation's pipeline applies the documents and creates the Secrets; the same controller
  renders the same pods.

What each object is named, what each pod gets in its environment and mounts, and what each policy opens:
[Names, ids and revision](documents.md#names-ids-and-revision), [The pods of an airlock](configuration.md#the-pods-of-an-airlock),
[Network policies](security.md#network-policies).

## How code travels

The
backend reads a Java jar's classes to list its tools and handlers (the one place a project's Java code runs
outside its pods, [Residual risks](security.md#residual-risks)); a Python zip it reads by its manifest and never
imports. A deploy creates the airlock or updates it in place, so the pods roll and the endpoint stays. Steps and
details: [The code](configuration.md#the-code), [The Python artifact](python-artifact.md).

## What AIsolate stores

No business data lives in any of these stores: the organisation's rows and passages stay in its databases, read at
the moment of an exchange and never kept. What the controller renders from the documents is in
[Release](release.md#what-the-controller-renders), the audit trail's line and table in [Audit](audit.md#storage).

### Three stores

| Store | Holds | Owned by | Exists |
|---|---|---|---|
| The documents | `Global`, `Space`, `Airlock`: what runs, who may ask, which LLMs and data sources, the code's digest | the cluster; written by the backend or the organisation's pipeline | always |
| The backend's PostgreSQL | what the AIsolate UI defines (spaces, airlocks, the global LLMs and data sources), each airlock's code bytes, the audit trail, the key directory (each person's wrapped keys) and the conversation tables (each person's questions and answers, sealed, and an admin's erasures; [Security](security.md#conversations)), the record of building (`version_events`) and the record of lending (`lending_events`, with `lending_seen`, the newest row each developer was shown; [Lending](lending.md#the-lending-record)) | the backend, which runs its Flyway migrations (the V1 baseline and the migrations after it) | with `headless=false` |
| Secrets | each data source's user and password, each `openai` LLM's API key and each `bedrock` LLM's two access keys; per version the code token, the audit token and the lending files, and per lending its secret | the document that defines the data source or LLM; the controller for the tokens, the lending files and the lending secrets (owned by the lending `Airlock`) | always |

The documents are the interface between the two halves: the backend writes them, the controller reads them, and
nothing a pod needs comes from anywhere else. A headless install writes them by hand and has no PostgreSQL.

## Read next

- [Design decisions](design-decisions.md): why it is built this way.
- [Lending tools between airlocks](lending.md): one team's airlock lends its tools to another's, and what each sees.
- [Configuration](configuration.md#the-pods-of-an-airlock): every environment variable, mount, port and check a pod must honour.
- [Contributing](../CONTRIBUTING.md): running it on a laptop, the layout, the conventions.
