# Concepts

AIsolate gives an organisation's own chat, agent or application a governed endpoint to a large language
model over the organisation's existing databases. That endpoint is an **airlock**. The model receives only the
data the person asking may see, returns nothing but text, and each airlock runs in its own sealed pod
pair that reaches nothing but its model, its data sources, its own MCP server and the identity provider. An airlock's
team may lend its tools to another team's airlock, for a use case that needs both teams' data: the rows cross, under
the lending airlock's rules ([Lending](lending.md)).

## Who decides what

| Layer | Decides | Written by | Held by |
|---|---|---|---|
| Identity | who may ask an airlock at all | the identity provider's admin (the accounts and their roles); the space's and the airlock's `access.roles`; the airlock's `access.callers` (OAuth clients), `access.clients` (machine clients) and `access.toolCallers` (the clients that may use its tools directly) | the airlock pod, and its tool server again |
| Rules | which rows and columns of an entity a user reads, and which aggregates | the developer, as rule sets in the version's code | the MCP server, compiled into parameterised SQL |
| Code | which tools, context preparators, memory handlers and verifiers exist | the developer, in the version's code and its `aisolate.yaml` | the version's two pods, which load only its code, pinned by digest |
| Lending | which other airlocks may use which of an airlock's tools | the airlock's `lending` block: a developer of its space or the admin | the controller (a Secret per lending, an ingress rule at the lending version's airlock pod and an egress rule at each chat version of the borrowing airlock) and the lending airlock's pod, which admits the person again |
| Network | what a pod can reach | the admin (`platform.egress.hosts`); the controller, from the documents and that map | one default-deny NetworkPolicy per pod |

Identity decides which airlocks a user sees, the rules decide which rows, the code decides which tools run. A
user's roles admit them to an airlock and select the rules; the airlock lists the roles it admits. An airlock that
names tool callers also decides who may reach its tools without a question: those clients, for a person with such a
role. An airlock that lends also decides which airlocks may use which of its tools: the person is admitted by the
borrowing airlock to ask and by the lending airlock for each borrowed call, and sees through the tool the rows its rules
give.

## Vocabulary

| Term | Meaning |
|---|---|
| Space | One team's or product's container: its developers (members who edit it, by e-mail), the roles that may ask every airlock of it, and the LLMs and data sources its airlocks share beside the global ones. The admin creates it and names its developers on its form; either list may be empty. |
| Airlock | A named assistant in a space; its id and its space's name its endpoint path. It lists who may ask its versions besides the space's roles: its own roles (maybe none), its callers and its machine clients; its tool callers (maybe none), who ask nothing but may call its versions' tools directly, through the door; and holds the LLMs and data sources its versions share. One `Airlock` resource naming its space (`spec.space`); it owns no pod. |
| Version | What runs: a name (`v1`, `pilot`) and a description; Pre-LLM (context preparators, conversation memory); LLM (the main LLM by id, prompt, tools); Post-LLM (answer verifiers); LLMs of its own, without a key; and the code. It has no access and no data sources of its own: its space's and its airlock's roles, and its airlock's callers and machine clients admit; its code reads its airlock's, its space's and the global data sources. One `AirlockVersion` resource naming its airlock (`spec.airlock`), `<airlock>-<version>`, each with its own endpoint and its own pod pair. Messages write it `<space>/<airlock>/<version>`: `hr-space/hr-contracts/v1`. |
| Lending | An airlock's `lending` block: the version whose tools are lent and, for each borrowing airlock with its space, the tools lent to it. The lending team writes it, nothing is lent by default, and a lending is never onward. See [Lending](lending.md). |
| Borrowed tool | A tool another airlock lends this one, listed in a version's `spec.tools` as `<airlock>/<tool>` and offered to the model as `<airlock>__<tool>`. Its rows are an evidence of the borrowing airlock's exchange, read under the lending airlock's rules for the person asking, or, from a connector, as its outside tool server answered the person, with none of AIsolate's rules. |
| Gateway | A version with a `gateway` block instead of a prompt and tools: it answers OpenAI's chat completions API for systems that are no airlock, for the models its block names, with the person's token as the API key. It runs no tool and no handler, keeps no conversation and tells the model nothing; a request that reaches a model leaves two sealed audit lines (in clear on a development install), one that is refused leaves a `refusal` line. Its endpoint is the version's base URL `…/versions/<version>/openai/v1`. See [Gateways](#gateways) and [Integrate](integrate.md#point-an-openai-client-at-a-gateway). |
| Tool server | An outside server of the Model Context Protocol, defined on an airlock in `spec.toolServers` with its address, the audience its tokens name and the Secret that holds AIsolate's client secret for it. It is not the version's own MCP server (the `aisolate/tool-server` pod that publishes a chat version's code's tools). See [Documents](documents.md#an-airlocks-tool-servers). |
| Outside tool | A borrowed tool whose lending version is a connector: an outside tool server answers it, as the person asking, and none of AIsolate's rules is applied to its rows. The AIsolate UI marks it **outside tool server**, and the chat says beside a figure from it that whom, when and unit were not checked ([Verification](verification.md#rows-from-an-outside-tool-server)). |
| Connector | The third kind of version, beside a chat version and a gateway: a version with a `connector` block that names one tool server of its airlock and lists the tools it offers from it. It has no model, prompt, stage or code, and no person asks it. It lends as any lending version does, its tools called as the person asking. See [Connectors](#connectors) and [Documents](documents.md#a-connectors-document). |
| Code | One version's tools, handlers and rule sets, built from one project and brought only by `aisolate deploy`, pinned by its digest. Every class of the project belongs to that version. The AIsolate UI shows the code's tools and handlers read-only. |
| Roles | The role names a space lists in `access.roles` and those an airlock lists in its own `access.roles`, either list maybe empty. A space's roles may ask every airlock of the space; an airlock's own roles may ask that airlock only. The token's roles claim must hold one of the two lists' roles, exactly; the identity provider decides who holds them. |
| Developers | The e-mails a space lists as its members: they edit the space and its airlocks in the AIsolate UI. A developer is no asker: to ask an airlock, they need one of its roles like anyone. |
| Builders | The e-mails a space lists as its builders: they build versions from those a developer opened, and see the Build page of the AIsolate UI and nothing else. A builder is no asker and no developer. |
| Callers | The OAuth clients an airlock admits in `access.callers`, by the token's `azp`; `*` admits any client registered at the identity provider. A space lists no callers. |
| Machine clients | The OAuth clients an airlock admits in `access.clients` without a user: a token with no `email` whose `azp` is exactly one of them is admitted, the callers not consulted; `*` is no wildcard. A workflow tool asks this way, as itself ([In production](integrate.md#in-production)). Its exchanges are audited with no user and its client id. A gateway can also let such a client name the person it asks for ([Gateways](#gateways)). A space lists none. |
| Tool callers | The OAuth clients an airlock names in `access.toolCallers`, by the token's `azp`, exactly (no wildcard), that may use its tools directly, through the door at `…/versions/{version}/mcp`, with no model in between ([An agent's own tools](integrate.md#an-agents-own-tools)). Absent or empty: no door, and the airlock keeps its rows inside. A client in the callers has no right to the tools by it; a person still needs a role the space or the airlock lists, and a machine client must be in the machine clients too. Through the door the rows leave AIsolate, so naming a client is the decision of an admin or a developer of the space, per airlock, in its form or by a deploy ([Security](security.md#rules-become-sql)). A space lists none. |
| Exchange | One request and its answer. An airlock also answers in OpenAI's format: a chat version runs the same exchange for a request in OpenAI's chat completions format, and answers in that format ([Integrate](integrate.md#openais-format)). |
| Conversation | A person's exchanges with one airlock under one id, the client's own (`conversation` in the chat request; `default` when it names none). Each person's conversations are theirs alone, and each airlock's own, whichever of its versions answers, a draft included: the same id at another airlock, or from another person, is another conversation. An airlock that keeps conversations (`spec.conversations.keep`; off unless it says so) gives its conversation memory handlers the person's last 20 questions of that conversation, oldest first, each with its time. Questions are recalled, never answers. On an install with a backend, a person reads and deletes their own conversations in an airlock that keeps them, from any client: the airlock's history endpoints list them, read one with its questions and answers, and delete one or all ([API](api.md#the-persons-conversations)); the answers are kept for the person and never recalled. AIsolate's backend keeps questions and answers, sealed per person ([Conversations](security.md#conversations)); a pod without a backend keeps the questions alone, in its own memory, and answers its history endpoints 404 ([Configuration](configuration.md#airlock-pod)). |
| Audit record | The one JSON line the airlock pod writes for every exchange, every refused request and every call made at the door to an airlock's tools (a gateway writes two for every request that reaches a model: [Gateways](#gateways)), kept by AIsolate's backend in an append-only, hash-chained table (and printed to stdout for a SIEM): who asked which airlock (a machine client by its client id), the outcome, the tools called with their row counts, the evidence ids, the verdicts, the model's tokens and the duration. The question, the answer and the tool arguments are sealed with the asker's key ([Sealed text](security.md#sealed-text)), and read only within an approved, recorded opening ([Audit, Openings](audit.md#openings)); a headless pod has no key and writes them in clear, and so does a development install's ([Audit, A development install](audit.md#a-development-install)), where the admin, the auditors and the space's developers read them without an opening. See [Audit](audit.md) and [Audit trail](security.md#audit-trail). |
| Stage | Where in an exchange a handler or a tool runs: Pre-LLM, LLM or Post-LLM. See [Stages](#stages). |
| LLM | A model a version may use, by id: `{id, provider, url, model}`, the provider `ollama`, `openai` (an OpenAI-compatible server, with an optional API key kept as a Secret) or `bedrock` (Amazon Bedrock, with an AWS access key kept as a Secret; [Amazon Bedrock](bedrock.md)). It has no type: the same entry chats or embeds as far as its model can. Defined globally by the admin, on the space, the airlock or the version ([Where LLMs and data sources are defined](#where-llms-and-data-sources-are-defined)). A version names its main LLM, the one that answers, by id (`llm: granite`); its code names any other (`aisolate.llm("nomic")`). |
| Data source | A database the version's code reads, by id: a URL and a Secret with the user and password of its role. A tool plugin names the one its entities live in; a handler asks for one by id. Defined globally by the admin, on the space or the airlock, never on a version: a login belongs to an owner that outlives one version. |
| Context preparator | A `ContextPreparator` handler of the version's code, listed by the version. It reads its data source and adds passages to the model's context before the model is asked. |
| Egress map | The admin's `platform.egress.hosts`: each host a URL of the global level, a space, an airlock or a version may name, with its NetworkPolicy peer. |
| Pod pair | Per version: the airlock pod `<space>-<airlock>-<version>-airlock` and its MCP server `<space>-<airlock>-<version>-mcp-server`. |
| Revision | Twelve hex digits of the SHA-256 of the documents one version serves. See [Names, ids and revision](documents.md#names-ids-and-revision). |
| Token | The signed JWT the identity provider issues at login. Every AIsolate process validates it itself. |
| Obligations | What the rules yield for one user: a row filter, hidden and masked columns, a minimum group size. |
| Fail closed | When a check cannot run, the answer is "no". |

## Where LLMs and data sources are defined

Four levels define LLMs, and a version sees all four: the admin's global ones, its space's, its airlock's and
its own. Data sources stop at the airlock: a version defines none. The code, the prompt, the tools and the main
LLM are the version's alone.

| Level | Document | Defined by | Also carries |
|---|---|---|---|
| global | `Global` (one per install, `aisolate`) | the admin, on the LLMs and Data sources pages | nothing else |
| space | `Space` | the admin | `access.roles`, who may ask every airlock of the space |
| airlock | `Airlock` | the admin, a developer of the space, the project's `Airlock` document | `space`, `access.roles` (who may ask it besides the space's roles; need not be on the space), `access.callers`, `access.clients`, `conversations` (whether it keeps each person's earlier questions, and for how many idle days), `description` |
| version | `AirlockVersion` | the project's `aisolate.yaml` | `airlock`, `version`, `description`, the three stages, `llm` (the main LLM's id), `prompt`, `tools`, `jar.digest`, `jar.tools`; `llms` without an API key, no `dataSources` |

- Each level lists `llms` (`{id, provider, url, model}`) and `dataSources` (`{id, url, secretRef}`), each id once.
- The same id at a nearer level replaces the farther one whole: version, then airlock, then space, then global.
  Other ids add up: a version's catalog is the union, sorted by id. LLM ids and data source ids are separate
  namespaces.
- Every space inherits every global entry, and any developer may read them: a global data source is open to every
  space's code.
- A `bedrock` model needs its two keys, which only a Secret holds, so it is defined globally, on a space or on an
  airlock, never on a version.
- What must hold is the result: the version's `llm` resolves, and every data source its code names does.

## Stages

An exchange runs in three stages, and what a version runs is defined in that order: the three stages; the
databases its code reads are its airlock's, its space's or the install's `dataSources`. The version's Overview
follows the same order. Who may ask is not part of it: the airlock's access says.

| Stage | Group | Runs | Code folder of the template |
|---|---|---|---|
| Pre-LLM | `preLLM` | the context preparators, which read their data source and add passages as evidence; the conversation memory | `pre_llm/` |
| LLM | `llm`, `prompt`, `tools` | the main LLM with its prompt, and the tools it may call, each over its plugin's data source; its answer comes in AIsolate's answer format, every figure a reference AIsolate writes in and checks ([Verification](verification.md)) | `tools/` |
| Post-LLM | `postLLM` | the answer verifiers, which annotate and never block | `post_llm/` |

The folders are a convention of the template; AIsolate reads a class's stage from the interface it implements.

## Borrowing

An airlock can use tools another airlock lends it. The lending airlock's team names who may borrow, and which tools, in
its `Airlock`; the borrowing version lists a borrowed tool in its `spec.tools` as `<airlock>/<tool>`. At each exchange
the borrowing airlock's pod lists the tools lent to the person who asks, offers each to its model as `<airlock>__<tool>`,
calls it at the lending airlock's pod with the person's own token, makes the rows an evidence of the exchange, and
records the lending airlock on its audit line. The lending airlock's own rules decide what the person sees: the rows are
the person's, never the borrowing airlock's. A borrowed tool it could not offer is told to the person, with its reason.
What it sends, what it keeps and what it risks: [Security, A borrowed call](security.md#a-borrowed-call). Writing the
tool: [Documents, A borrowed tool](documents.md#a-borrowed-tool). The whole of it, for the team that lends and the team
that borrows: [Lending](lending.md).

## Roles

| Role | Granted by | Does |
|---|---|---|
| Admin | realm role `aisolate-admin` | Everything, in every space. Defines the global LLMs and data sources. Creates a space, edits its name and description, its developers and roles, its LLMs and its data sources. Installs AIsolate and chooses `headless`. Keeps the egress map. Releases documents to a headless install, with the Secrets they name. Resets the install (`DELETE /spaces` removes every space with its airlocks). Erases a person's conversations without reading them (`DELETE /conversations`). Names a space's builders, by e-mail, on its form, as it names its developers. Reads the audit trail as the auditor does and the openings with their record, and has no reading power beyond the auditor's: the admin requests no opening, so reads no sealed text. |
| Developer | the space: a member of it, named by e-mail | In that space only: writes the project (tools, handlers, rule sets, the airlock's document), deploys it (`aisolate deploy`), creates and edits its airlocks (their roles, callers, LLMs and data sources, and whether they keep conversations), tries them in a chat. Sees the space's own LLMs and data sources and the global ones read-only, and the audit of their spaces. Requests an opening for their space, to read a person's audit text, and reads their own requests and their events, never another's ([Audit, Openings](audit.md#openings)). The admin types the e-mail; in another space a developer is refused with a 403 that names the space and says to ask its admin. Opens a version for building and closes it, approves or refuses a builder's request for publication, and withdraws any built version of the space. Lends the space's airlocks' tools to another team's airlock, and sees who borrows them and with which models, in the airlock's **Lending** section ([Lending](lending.md)). |
| Builder | the space: a member of its builders list, named by e-mail | In that space only: sees the versions a developer opened for building, builds versions from them, names testers, asks for publication, and stops, restarts and withdraws their own. Sees the Build page and nothing else of the AIsolate UI: no credentials, no data sources, no deploys, no audit, no traces. Never approves a version they built. A builder is no asker either ([Build a version](build.md)). |
| Asker | a role the organisation's identity provider gives them, which a space or an airlock lists | Asks, through the organisation's chat, the airlocks whose space or which itself lists one of their roles, as far as the rules their roles select allow. Sees no space in the AIsolate UI. |
| Auditor | realm role `aisolate-auditor` | Reads the audit trail in the AIsolate UI's **Audit** page and through the API, and exports its report. Requests an opening, for any space, to read one person's audit text for a period, and reads that text once an approver other than them approves the request (by default; with `platform.audit.openings.approvals: 1` each request is approved as it is made, and its record says so). See [Audit](audit.md) and [Openings](audit.md#openings). |
| Approver | realm role `aisolate-audit-approver` | Approves or denies the requests to read a person's audit text, never their own; reads the openings and their record, and no audit line. A person may hold this role and the auditor's. |

Roles add up: an airlock admits the roles of its space and its own, and the rules still decide which rows anyone
sees. The operators' realm holds three AIsolate roles, the admin's, the auditor's and the approver's; they open the UI and admit nobody to an
airlock. The organisation's own roles (`employee`, `ceo`, `founder`) are what a space or an airlock lists and what the
rules select on. The identity provider authenticates the people and holds their roles.

## Built versions

A developer opens a deployed version for building. A builder then makes a version of the same airlock from it, in
the AIsolate UI, without code: a **built version**, which is an ordinary version with a name its builder chooses
under the existing rules for version names. It records the version it was built from, who built it and its state:
a draft only its testers can ask, then, once a developer or the admin approves it, a version everyone its airlock
admits can ask.

What a builder decides is the prompt, the model and the choice of tools. A built version has no code of its own: its
handlers and its code are the opened version's, read from that version every time, so it runs the opened version's
current code and rules. When a developer deploys a tighter rule, what was built from that version gives the tighter
result at once. Its audience is its airlock's: nothing in a built version names a role, a caller or a client.
[Build a version](build.md) is the builder's page; [Develop](develop.md#let-builders-build-from-a-version) is the
developer's side.

## Gateways

An airlock answers a question in AIsolate's own answer format, over the data the person may see. A **gateway** is
another kind of version: a system that already speaks OpenAI's chat completions API (a script, an agent framework, a
product with a "custom model" setting) reaches the models of the catalogue through it, with OpenAI's own client, and
AIsolate records who asked which model. It is an `AirlockVersion` with a `gateway` block, listing the models it offers
by their catalogue ids ([Documents](documents.md#a-gateways-document)). Who may call it is its airlock's `access`, as
for any version, and the caller's token is its API key.

| | A chat version | A gateway |
|---|---|---|
| What the caller sends | one message | OpenAI's `messages`, with its own tools and tool results |
| What answers | the version's main LLM, its prompt and its tools | the model the request names, among the version's `gateway.models` |
| Who holds the conversation | AIsolate, when the airlock keeps conversations | the caller, which sends its whole history each time |
| Rules, grounding, verifiers | the rules in the MCP server, the answer format and the verifiers | none |
| Code and MCP server | the version's, when it has code | none |
| Audit | one line per exchange | two lines per request, `gateway_request` and `gateway_answer`, each with one sealed part (in clear on a development install, as every line there) |

A chat version also answers in OpenAI's format ([Integrate](integrate.md#openais-format)), and then two rows differ: the
caller sends OpenAI's `messages`, its earlier `user` messages included, and carries its own conversation, which nothing
stores. The rest, from the model to the audit line, is the chat version's.

A version is one or the other: a version with a `gateway` block and a prompt, tools, handlers or code is refused. A
gateway needs the backend, which keeps its audit lines whole: in a headless install it is `Invalid` and runs nothing.

**The person comes from the token.** The bearer is the person's token from the users' identity provider, and
admission is the airlock's: the person is the token's `sub`, and the lines are sealed with that person's key. A
machine client the gateway lists in `gateway.onBehalfOf` may instead name the person in the header
`AIsolate-On-Behalf-Of`, for a system that asks for many people under an identity of its own: it gets its own
short-lived token by the client-credentials grant, renews it, and names each person in the header. Its lines then name
that person and record the client in `asserted_by`. The audit trail says who asked, not who proved it: see [Security,
Gateways](security.md#gateways).

**What a gateway does not promise.** It is not an airlock.

- **No rules and no grounding.** The caller's tools, their results and its prompts are the caller's own. The gateway
  knows who asked which model and records all of it, and checks no figure and applies no rule.
- **It records, it does not judge.** Whatever a caller sends within the limits reaches the model.
- **An asserted identity is as good as the system asserting it.** A listed client that names a person has not shown
  that person's token; the line says `asserted_by`, and the trail is only as trustworthy as that client.

The residual risks are in [Security, Residual risks](security.md#residual-risks).

## Connectors

A **connector** is the third kind of version, beside a chat version and a gateway. A team that owns an outside server of
the Model Context Protocol defines it as a tool server on an airlock of its own and makes a connector version that lists
the tools it offers from that server ([Documents](documents.md#a-connectors-document)). Other airlocks borrow those
tools as they borrow any lent tool ([Lending](lending.md)).

| | A chat version | A gateway | A connector |
|---|---|---|---|
| Who asks it | people, through the chat endpoint, and the door | a system, through OpenAI's API | nobody: it has no chat endpoint, no door and no Ingress |
| What it holds | a model, a prompt, tools, code | a list of models | one tool server of its airlock, and the tools it lists |
| Lends | its tools | nothing | the tools it lists, as a lending version, read-only ones, as the person asking |
| Borrows | other airlocks' tools | nothing | nothing |
| Code and MCP server | the version's, when it has code | none | none |

A version is one of the three: a `connector` block beside a model, a prompt, handlers, code, a draft or a gateway is
refused. A connector needs no backend, but its tool server's client secret lives in a Secret that reaches its pod alone.

In the AIsolate UI it is the third kind on the new-version page, beside a chat version and a gateway, and an airlock's
**Tool servers** tab defines its tool servers: the team types the client's secret there once, and only an admin can read
it back. A connector's page shows its tool server, its tools and its state, and offers no chat: a connector cannot be
tried there. The borrowing side sees the mark **outside tool server** beside each tool it borrows from one
([Connectors](connectors.md#the-owning-team-in-the-aisolate-ui)).

**A connector's pod serves the lending entry.** For each call it exchanges the token of the person asking, at the
identity provider, for one meant for the tool server alone, lists and calls the server's read-only tools with it, turns
the answer into rows or passages and writes its own audit line ([Connectors](connectors.md)).

## Components

| Component | Runs as | Does |
|---|---|---|
| Customer's chat | The organisation's app; `apps/chat` is the sample | Signs the user in with PKCE, discovers the airlocks, posts questions with the user's token, renders the answer and its evidence. |
| Airlock pod | `aisolate/airlock`, one per version | The version's endpoint. Validates the token, admits the user who holds a role the space or the airlock lists and the client the airlock lists, or a machine client the airlock lists, runs the version's handlers and the agent loop, streams the answer. Serves its version only. A chat version's pod also serves the lending port, 8082, where a lending version's pod relays the tools it lends to a borrowing airlock's pod, and calls the lending airlocks of the borrowed tools it lists. |
| Gateway pod | `aisolate/airlock`, one per gateway version | The version's OpenAI base URL: validates the token, admits as an airlock does, is given only the models its block names (its NetworkPolicy names only their hosts), relays the answer as it arrives (a Bedrock answer is translated) and writes the audit lines. No MCP server, no data source, no conversation. |
| Connector pod | `aisolate/airlock`, one per connector version | The version's one tool server, whose client secret no pod is given but a connector's that names it. It reaches kube-dns, that server's host, the identity provider, the trace collector when one is set, the backend's ingest port when the install has one, and the egress proxy only when the host of its tool server, of the identity provider or of the collector is proxied, and nothing else. No model, data source, MCP server or conversation; no chat endpoint, no door and no Ingress. Its lending port, 8082, serves the lending entry ([Connectors](connectors.md)). |
| MCP server | `aisolate/tool-server`, one per version | Publishes the version's tools. Validates the token again, evaluates the rules, compiles them into one SELECT on the tool's data source, returns evidence. Reachable from its own airlock pod only. |
| Controller | `aisolate/controller`, one per install | Watches `Space`, `Airlock` and `AirlockVersion` and renders the pod pair, Services, routes, policies, the documents' ConfigMap and the token Secrets of every valid version. For each lending it makes the lending's Secret, an ingress rule at the lending version's airlock pod and an egress rule at each chat version of the borrowing airlock, and the lending files of each chat version and each connector. Reports status. |
| Backend | `aisolate/backend`, with the AIsolate UI only | The UI's API and the CLI's endpoint. Keeps spaces, airlocks, versions and their code in its own PostgreSQL, applies them to the cluster after every write, keeps credentials in Secrets. Refuses a lending or a borrowed tool that does not hold, and keeps the record of lending. |
| AIsolate UI | Next.js, with `headless=false` only | Where admins define the global LLMs and data sources, and developers and admins spaces with their developers and roles, LLMs and data sources, and airlocks with LLMs and data sources of their own and their versions, and see each version's code. |
| CLI and SDK | the `aisolate` binary; `libs/sdk` | `create`, `login`, `logout`, `build` and `deploy`. The SDK is what a project compiles against. |
| Chart | Helm, the chart in [`aisolate-chart`](https://github.com/reportix/aisolate-chart) | Installs the CRDs, the controller, the policies, the release Service and routes and the egress proxy; with `headless=false` the UI, the backend and its database. |
| Identity provider | The organisation's, or two: the operators' and the application users' | Authenticates the users, issues tokens for the audience `aisolate`, publishes JWKS. |
| Customer databases | The organisation's PostgreSQL | The data sources: the tables the MCP server reads for the tools, the documents the context preparators search. |
| Model | Ollama | Receives text, tool schemas and the rows the user may see. Never a token, a name or a role. |

Nobody types a server URL: the controller names each version's MCP server and hands its address to its
airlock pod. The MCP server is AIsolate's; the tools inside it are the developer's plugins,
written against the SDK.

## With or without the AIsolate UI

`headless` is the chart's one switch. Every install runs the same pods from the same controller; only who
applies the documents and creates the Secrets differs. With the AIsolate UI (`headless=false`), the backend
applies every save. Headless, an admin applies the documents through the organisation's own pipeline, and no UI
and no backend run.

| Thing | With the AIsolate UI | Headless |
|---|---|---|
| Spaces, airlocks, versions | the backend's PostgreSQL, applied as resources after every write | documents in the organisation's deployment repository, applied by its pipeline |
| Code | built by `aisolate deploy`, stored by the backend; each pod fetches it at start and checks its digest | none: a version with code needs the backend, so headless runs versions without code only |
| Credentials | the user and password become a Secret the backend creates, owned by the `Space` or `Airlock` that defines the data source | the admin creates the Secret the `secretRef` names |
