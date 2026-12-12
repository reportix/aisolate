# API

Every path sits under `/v1`. On the release host, `/airlocks` and each version's
`/spaces/{space}/airlocks/{airlock}/versions/{version}/chat` are what an application user's chat sees, served by the
airlock pods. On the backend's host, `/spaces` is the AIsolate UI's API, served by the backend, with the AIsolate UI
only. Every response from an airlock pod carries `x-aisolate-revision`, but for the lending port's 404 and the chat
port's 404 at `/lending/mcp`, which carry no header of the pod's ([Security, The lending entry's
path](security.md#the-lending-entrys-path)). A gateway version's pod serves OpenAI's chat completions API on two more
paths ([The gateway endpoints](#the-gateway-endpoints)), and a chat version's pod answers it on the same two paths ([An
airlock in OpenAI's format](#an-airlock-in-openais-format)).

## Connect a client

A chat, agent or application connects with nothing configured but AIsolate's URL:

1. Call AIsolate without a token. The 401 carries
   `WWW-Authenticate: Bearer resource_metadata="<host>/.well-known/oauth-protected-resource"` (RFC 9728). The
   release host's document is served by the discovery pods and names the application users' issuer, with or
   without the AIsolate UI, so a client can sign in before the first deploy. The backend host's document names the
   operators' issuer: it is what the CLI reads from `AISOLATE_ENDPOINT`.
2. The document names the identity provider (`authorization_servers`) and the scope to request (`aisolate`,
   which carries the audience).
3. Read the provider's metadata (RFC 8414), register the client (RFC 7591; confirm it before the next sign-in and
   register again if the provider forgot it, RFC 7592), and sign the user in with Authorization Code and PKCE.
   Keep the token in memory.
4. Send the token on every call. `GET /v1/airlocks` lists the airlocks this user may use, in every space, with
   the versions and endpoints it may post to, and, for an agent that speaks MCP, each version's `tools_endpoint`
   ([The door to an airlock's tools](#the-door-to-an-airlocks-tools)). A client names the version it talks to.

Nobody types a username or password into the client, and nobody configures the identity provider in it. An
airlock that admits any registered client lists `*` in `access.callers`; identity still comes from the token,
the token must hold a role the space or the airlock lists, and the roles also select the rules that
bound the data. A machine client that asks as itself has no e-mail: its token is admitted when its `azp` is one
of the airlock's `access.clients`.

A workflow tool that cannot read a stream asks for the whole exchange as one JSON document: [Call an airlock
from your workflow](integrate.md).

## Endpoints

| Method and path | Served by | Caller | Purpose |
|---|---|---|---|
| `POST /spaces/{space}/airlocks/{airlock}/versions/{version}/chat` | that version's airlock pod | a user holding a role its space or the airlock itself lists, from a caller the airlock lists; or a machine client the airlock lists | The version's endpoint, below. A draft answers its testers alone: any other caller the airlock admits is 403, the reason `tester` |
| `POST /spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/chat/completions` | that version's airlock pod | the same callers as the chat path, or, on a gateway, a machine client the gateway lists in `gateway.onBehalfOf` naming a person | OpenAI's chat completions: for a gateway version, its models ([The gateway endpoints](#the-gateway-endpoints)); for a chat version, a question to the airlock ([An airlock in OpenAI's format](#an-airlock-in-openais-format)). A path that names no version of the pod is 404 `not_found`, "no airlock version answers at this path" |
| `GET /spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/models` | that version's airlock pod | as above | The version's models in OpenAI's list format: a gateway's models, or a chat version's one entry, the airlock's id; an admitted read writes no audit line, one refused at admission writes its `refusal` line on a gateway and none on a chat version |
| `POST /spaces/{space}/airlocks/{airlock}/versions/{version}/mcp` | that version's airlock pod | a user holding a role its space or the airlock itself lists, from a client the airlock names in `access.toolCallers`; or a machine client the airlock lists in `access.clients` and `access.toolCallers` | The door to the version's tools, MCP over HTTP: the handshake, `tools/list` and `tools/call`, with no model. 404 when the airlock names no tool callers, and on a gateway, which runs no tool ([The door to an airlock's tools](#the-door-to-an-airlocks-tools)) |
| `GET /airlocks` | the discovery pods, through the release Service | any valid token | The airlocks of every space that admit this user (by a role of their space or their own) and this client, or this machine client, each with its space's id, its description, whether it keeps conversations and the versions it may post to, sorted by name, digit runs as numbers: `{id, space, name, description, conversations, versions: [{version, description, kind, endpoint, tools, tools_endpoint, models}]}`, `kind` `chat` or `gateway`, `tools` of a chat version, none without code, `tools_endpoint` the door's endpoint where the door admits this token for that version and left out otherwise; a gateway's `endpoint` is its OpenAI base URL, `…/versions/{version}/openai/v1`, and it lists `models` (the ids a request names, in the gateway's order) where a chat version lists `tools` and no `tools_endpoint`: a gateway runs no tool. Who an airlock admits is judged here and not listed. An airlock or a chat version is listed to a token its chat or its door admits, a gateway to a token its chat path would admit. `conversations` is `true` when the airlock's `spec.conversations.keep` is `true`, else `false`, on an install with a backend and on a headless one alike; a client reads it to know whether to ask for a person's history ([Call an airlock from your workflow](integrate.md#read-a-persons-conversations)). It speaks of the airlock's chat versions: a gateway keeps no conversations, and its history paths answer 404. An airlock without a version lists none. A connector is never listed, and neither is an airlock whose every version is a connector. A draft is listed to its testers alone, and an airlock whose every version is a draft the caller does not test is left out |
| `GET /.well-known/oauth-protected-resource` (no prefix) | the discovery pods and every airlock pod; the backend too (the operators' issuer) | anyone | RFC 9728 metadata naming the identity provider and the `aisolate` scope |
| `GET /spaces` | backend | any valid token | The spaces the caller may open: every space for the admin, those they develop for a developer, none for anyone else (200, `[]`) |
| `GET /build/spaces` | backend | any valid token | The spaces the caller builds in, `[{id, name, description, caller_role}]`, with `caller_role` `admin`, `developer` or `builder`: every space for the admin, those they develop, those that list them as a builder, none for anyone else (200, `[]`). A space with its name and description, and no more of it |
| `GET /llms`, `GET /llms/{id}` | backend | admin, developer of any space | The global LLMs, every space's unless a nearer level defines the same id: `[{id, provider, url, model, secret_ref, updated_at}]`, sorted by id, `secret_ref` naming the Secret of an OpenAI-compatible one's API key or of a Bedrock one's access key, null without; one, or 404 `no model named granite` |
| `POST /llms`, `PUT /llms/{id}`, `DELETE /llms/{id}` | backend | admin | Create `{id, provider, url, model, api_key, access_key_id, secret_access_key}` (409 `id: a model granite already exists`), `provider` `ollama`, `openai` or `bedrock`; an `openai` one's `api_key`, optional, or a `bedrock` one's `access_key_id` and `secret_access_key`, both required, write-only (an admin may reveal them), become the Secret `aisolate-llm-<id>-<6 chars>`; edit its `provider`, `url`, `model` and keys, the id fixed, the stored keys kept while the `provider` and the `url` stay; delete it (204, its Secret with it), 400 when a version would lose its main LLM |
| `GET /data-sources`, `GET /data-sources/{id}` | backend | admin, developer of any space | The global data sources: `[{id, url, secret_ref, updated_at}]`, sorted by id; one, or 404 |
| `POST /data-sources`, `PUT /data-sources/{id}`, `DELETE /data-sources/{id}` | backend | admin | Rows `{id, url, username, password}` as a space's data sources, the Secret `aisolate-ds-<id>-<6 chars>`; 409 `id: a data source hr already exists`; a delete is 400 when a version's code reads it and nothing nearer defines it |
| `POST /credentials/{secretRef}/reveal` | backend | admin, signed in within five minutes | A stored API key, Bedrock access key, data source login or tool server's client secret in clear, `{values: {apiKey}}`, `{values: {accessKeyId, secretAccessKey}}`, `{values: {username, password}}` or `{values: {clientSecret}}`, `Cache-Control: no-store`; every call is recorded ([below](#post-v1credentialssecretrefreveal)) |
| `GET /spaces/{space}` | backend | admin, developer of the space | The space with its `developers` (e-mails), its `builders` (e-mails) and `roles` (the roles that may ask every airlock of it), its own `llms` and `data_sources`, and `caller_role`, what the caller may do there: `admin` or `developer` |
| `POST /spaces`, `PUT /spaces/{space}` | backend | admin | Create a space, with no developer or builder yet if need be; edit its name, description, developers, builders, roles, LLMs and data sources ([The building routes](#the-building-routes)) |
| `DELETE /spaces` | backend | admin | Every space with its airlocks and versions and their code, the rows in one transaction (the answer counts `spaces`, `airlocks` and `versions`); then, with a cluster, their resources and Secrets; then every person's conversations with their exchanges, once the pods are gone (the answer counts `conversations`; the records of erasures, `conversation_events`, which hold persons' `sub`, survive: the table is append-only); last, Monitoring's stores: every audit line (the Tracing list and the Audit page) and the product's series in the metrics store, through Prometheus's admin API (`--web.enable-admin-api`; refused, the answer's `monitoring.problem` says so and the rest stands). The record of building stays, and gains a `withdrawn` row, noted `the spaces were reset`, for each built version not withdrawn already. No confirmation and no undo: the install's clean slate. |
| `DELETE /conversations?subject=&space=&airlock=` | backend | admin | A person's conversations erased without reading them, all of theirs or those of a space or an airlock; the answer counts what went ([below](#delete-v1conversations)) |
| `GET /spaces/{space}/airlocks/{airlock}/conversations/stats` | backend | admin, developer of the space | An airlock's conversations counted, numbers alone: `{retention_days, conversations, people, exchanges, oldest}` ([below](#get-v1spacesspaceidairlocksairlockidconversationsstats)) |
| `POST /spaces/{space}/deploy` | backend | admin, developer of the space | The CLI's one call, below |
| `GET /spaces/{space}/airlocks`, `GET /spaces/{space}/airlocks/{airlock}` | backend | admin, developer of the space | The airlocks, by name, digit runs as numbers; each with its `versions` count, roles, callers, `clients` (its machine clients), `tool_callers` (the clients that may use its tools through the door), `lending` (`{version, to: [{space, airlock, tools}]}`, `null` for an airlock with no block; a stored `{version, to: []}` comes back as written), `conversations`, own `llms` and `data_sources`, and `tool_servers` ([Tool servers and connectors](#tool-servers-and-connectors)) |
| `POST /spaces/{space}/airlocks`, `PUT /spaces/{space}/airlocks/{airlock}` | backend | admin, developer of the space | Create an airlock with its name, description, roles, callers, clients, tool callers, lending, LLMs, data sources, tool servers and whether it keeps conversations (the id is generated, or pinned with `id`); edit them. `lending` is held to the rules in [Documents](documents.md#an-airlocks-lending), each refusal a 400 with its sentence; an edit without `lending`, or with `null`, withdraws every entry, so a client sends the block it read back ([Lending](lending.md#lend-a-tool)) |
| `GET /spaces/{space}/airlocks/{airlock}/lending`, `GET …/lending/events` | backend | admin, auditor, developer of the space | An airlock's lending as its lending team reads it, and the record of it ([The lending endpoints](#the-lending-endpoints)) |
| `GET /spaces/{space}/airlocks/{airlock}/versions`, `GET …/versions/{version}` | backend | admin, developer of the space | The versions, by name, digit runs as numbers; one version with its endpoint, revision, form (`llm`, `prompt`, `context_preparators`, `memory_handlers`, `tools`, `verifiers`, `llms`), its `main_llm: {id, provider, url, model, from}` (`from` `version`, `airlock`, `space` or `global`; `null` when `llm` resolves to nothing) and code: `jar: {digest, size, tools, handlers, rules}`, `null` without code; each of the code's `tools` carries its `input_schema`, the JSON Schema of its arguments as the model sees it, `null` for code deployed before this release and for a plugin that gives none. Every version carries `borrowed`, `[{name, airlock, lent}]`: each borrowed tool its `tools` list (`hr-contracts/read_contract_terms`), the lending airlock's id and whether the tool is lent to this version's airlock now, `[]` for a version that borrows none; `lent` is `false` alike whether the other airlock does not exist, has no such tool, lends it to another airlock or names a version that cannot lend. Each entry also carries `outside`, `true` when the airlock the name names lends that tool to this version's airlock now from a connector and `false` otherwise (a tool that is not lent included), worked out from the lending side's rows alone ([Tool servers and connectors](#tool-servers-and-connectors)). The single version's answer also carries `borrowed_errors`, `[{airlock, errors: {<word>: <count>}}]`, the tool errors of the last 24 hours, and none from before the version was created, by lending airlock and error word (`not_lent`, `lender_unreachable`, `limit`, `failed`), read from its own exchange lines; it is `null` in a list of versions, and `null` when that read fails, which never makes an error of a save that took effect. A gateway's `form` holds `gateway: {models, on_behalf_of}` (`null` on a chat version) and none of the chat fields, its `main_llm` is `null`, and it carries `gateway_models`, each model as the controller resolves it (`{id, provider, url, model, from}`, in the gateway's order, the id alone when no level defines it); its `endpoint` is the OpenAI base URL. A version also carries `opened` (a developer opened it for building) and, when it was built in the AIsolate UI, `built_from`, `built_by`, `state` and `invalid_reason`, `null` on a developer's version |
| `POST /spaces/{space}/airlocks/{airlock}/versions`, `PUT …/versions/{version}` | backend | admin, developer of the space | Create a version under the name and the description the form gives; edit one in place, which bumps its revision, one more on every save or deploy: a counter, not the release [revision](concepts.md#vocabulary) in `x-aisolate-revision`, twelve hex digits of the SHA-256 of its documents. The name, a [version name](documents.md#names-ids-and-revision), is fixed. A version made here has no code, so it lists no tools of its own and no handlers until a deploy brings them; it may list a tool another airlock lends, written `<airlock>/<tool>`, which the form checks for its shape alone (`tools: hr-contracts/ is no borrowed tool: write it as <airlock>/<tool>`) and keeps as written; a save keeps the code the last deploy brought. A built version is changed on the Build page alone: a `PUT` of one, and a deploy that names one, are 400 `version: a built version is changed on the Build page`. A form with a `gateway` block creates a gateway: the chat fields stay empty (`llm: a gateway names no model that answers; it offers gateway.models`, and likewise `prompt`, `tools`, `context_preparators`, `memory_handlers` and `verifiers`), `gateway.models` names at least one model its airlock sees (`gateway.models: name at least one model of the catalogue`; `gateway.models: no model named gpt in this airlock's space or globally`), and a version that has code cannot take the block (`gateway: this version has code, and a gateway takes none; create the gateway as a version of its own`). A gateway cannot be opened for building (`opened: a gateway cannot be opened for building`). A form with a `connector` block creates a connector ([Tool servers and connectors](#tool-servers-and-connectors)) |
| `PUT /spaces/{space}/airlocks/{airlock}/versions/{version}/opened` | backend | admin, developer of the space | `{"opened": true}` opens the version for building, `false` closes it; the version as it is. No save: its revision and `updated_at` stay and nothing is applied to the cluster. 400 for a version without code or a built version, `opened: required, true or false` without the field |
| `GET /spaces/{space}/build/opened` | backend | admin, developer or builder of the space | The versions opened for building: `[{airlock_id, airlock_name, version, description, llm, prompt, tools: [{name, description, data_source, lender, outside}], models: [{id, model}], max_prompt_chars}]`, by airlock then version. `tools` are those the version lists, a borrowed tool among them with `lender`, its lending airlock's id (`null` for an own tool), and never whether it is lent, except that `outside` is `true` for a tool its lending airlock lends now from a connector and `false` otherwise, which tells a builder a tool is lent now and never that one is not; `models` those a built version may choose, never with a URL, a provider or a secret |
| `GET /spaces/{space}/build/versions?airlock=&state=` | backend | admin, developer or builder of the space | The versions built in the space: every one for the admin and a developer, a builder's own alone. `state`: `draft`, `awaiting_approval`, `published`, `stopped` or `withdrawn` |
| `POST /spaces/{space}/build/versions` | backend | admin, developer or builder of the space | Build a draft from an opened version: 201 with the version. The caller is its builder and first tester |
| `GET`, `PUT /spaces/{space}/build/versions/{airlock}/{version}` | backend | admin, developer or builder of the space | One built version; edit a draft in place, by its builder alone, with `If-Match` |
| `POST …/build/versions/{airlock}/{version}/ask`, `…/stop`, `…/restart` | backend | its builder | Ask for its publication, with `{"note": …}` or none; stop a draft or a request; restart a stopped version as a draft |
| `POST …/build/versions/{airlock}/{version}/withdraw` | backend | its builder, a developer of the space, the admin | Withdraw it, for good |
| `POST …/build/versions/{airlock}/{version}/approve`, `…/refuse` | backend | admin, developer of the space | Approve a request, with `If-Match`; refuse it, with `{"note": …}` |
| `GET …/build/versions/{airlock}/{version}/counts` | backend | admin, developer or builder of the space | `{exchanges, dont_know, verifications: {pass, warn, fail}}` |
| `GET /spaces/{space}/build/events?airlock=&version=&before=` | backend | admin, auditor, developer or builder of the space | The record of the space's versions' steps, newest first, 500 at most |
| `GET /audit/events`, `GET /audit/events/{id}`, `GET /audit/events/{id}/export`, `GET /audit/export`, `GET /audit/verify`, `GET /audit/data-error` | backend | admin, auditor; a developer for the spaces they develop | The audit trail: the exchanges, refusals and tool calls, newest first; one with all it recorded; all a search finds, or one event, as a PDF, JSON or XBRL file; whether an airlock's chain is intact; the data source a version could not read ([The audit endpoints](#the-audit-endpoints)) |
| `GET /monitoring` | backend | admin, developer of any space | Which of Monitoring's views the install has: `{tracing, metrics}`, each `true` when its store is configured; the AIsolate UI shows the rail item and a tab per view |
| `GET /metrics?space=&airlock=&version=&period=` | backend, with a metrics store configured (404 otherwise) | admin; a developer for the spaces they develop | Monitoring's charts ([The metrics endpoint](#the-metrics-endpoint)) |
| `GET /traces`, `GET /traces/{trace_id}` | backend, with a trace store configured (404 otherwise) | admin; a developer for the spaces they develop | Monitoring's traces: the exchanges, newest first; one exchange's audit line and its steps from the trace store ([The trace endpoints](#the-trace-endpoints)) |
| `POST /audit/openings`, `GET /audit/openings`, `GET /audit/openings/{id}`, `POST /audit/openings/{id}/approve`, `/deny`, `/withdraw`, `/close`, `GET /audit/openings/events`, `GET /audit/openings/verify` | backend | the auditor, and a developer for their own space, request, withdraw and close; the approver approves and denies; the admin, the auditor and the approver read every opening, a developer their own | The openings of a person's audit text, their decisions and their record ([The openings endpoints](#the-openings-endpoints)) |
| `GET /audit/text` | backend | anyone signed in to the operators' realm | Whether this install seals its audit text: `{"text": "sealed"}` or `{"text": "clear"}` ([`GET /v1/audit/text`](#get-v1audittext)) |
| `POST /audit/events` | backend, its ingest port 8085 only | an airlock pod, with its version's ingest token | One audit line in, sealed; a development install takes clear lines, and sealed ones too; appended to its airlock's chain ([The audit endpoints](#the-audit-endpoints)) |
| `POST /audit/keys` | backend, its ingest port 8085 only | an airlock pod, with its version's ingest token | A person's public key, for the pod to seal the text of their audit lines with ([`POST /v1/audit/keys`](#post-v1auditkeys)) |
| `GET /spaces/{space}/airlocks/{airlock}/versions/{version}/conversations`, `GET …/conversations/{id}`, `DELETE …/conversations/{id}`, `DELETE …/conversations` | the version's airlock pod, beside its chat endpoint | any valid token of a person the airlock admits | The person's own conversations in that airlock: the list, one conversation's exchanges, the delete of one and of all ([The person's conversations](#the-persons-conversations)) |
| `GET /code/{space}/{airlock}/{version}/{digest}` | backend, its ingest port 8085 only | the version's two pods, with its code token | The version's artifact at start ([The code fetch](#the-code-fetch)) |
| `POST /conversations/open`, `POST /conversations/exchanges` | backend, its ingest port 8085 only | an airlock pod, with its version's ingest token | A person's conversation opened, and an exchange appended to it: the pods' calls, no client's ([The conversation endpoints](#the-conversation-endpoints)) |
| `GET /conversations/{space}/{airlock}`, `GET …/{id}`, `DELETE …/{id}`, `DELETE /conversations/{space}/{airlock}` | backend, its ingest port 8085 only | an airlock pod, with its version's ingest token and the person's token | A person's history asked for, read and deleted on their behalf: the pods' calls, no client's ([The history requests](#the-history-requests)) |

A space's and an airlock's `name` is its label, optional: a blank or missing one, on create or on a `PUT`, is
stored as the id, so every list, header and discovery answer shows the id instead.

A caller who is neither the admin nor a developer of the space gets 403 with `detail` naming it.

Who may ask an airlock is the holders of its space's roles and of its own (see [Roles](concepts.md#vocabulary)); a developer asks like anyone, by a role. A create form that
sends no `roles` starts the airlock with no roles of its own, and one that sends no `callers` with `*`. An
airlock's own roles need not be the space's, and either list may be empty: an airlock nobody may ask is allowed.
A role is a non-blank name with no whitespace, listed once; `*` is 400.
A `PUT` that leaves out `roles` clears the airlock's own roles; `roles` may be empty, an empty `callers` is 400.
`clients`, the machine clients admitted on a token without an e-mail, may be empty and
are client ids matched exactly: a blank, repeated or spaced one, or `*`, is 400.
A `PUT` that leaves out `clients` clears them too; the AIsolate UI has no field for them and
sends them back unchanged on every save.
`tool_callers` are the OAuth clients, matched on the token's `azp` exactly, that may use the airlock's tools directly,
through [the door](#the-door-to-an-airlocks-tools); absent or empty, the airlock has no door. The same rules as
`clients` hold: a blank, repeated or spaced one, or `*`, is 400 (`tool_callers: * is no wildcard: list each client
id`). A `PUT` that leaves out `tool_callers` clears them, and so closes the door; the AIsolate UI edits them (the
**Tool callers** list of the airlock's page) and `aisolate deploy` writes them from `access.toolCallers`.
An airlock's form also holds `conversations`, `{"keep": true, "retention_days": 30}`: whether it keeps each person's
earlier questions ([Concepts](concepts.md#vocabulary)), off unless `keep` is `true`, and the days a conversation may
sit idle before it is removed, `null` for the install's. A form that leaves `conversations` out keeps none, so a
`PUT` that does stops it; `retention_days` below 1 is 400 `conversations.retention_days: at least 1`.
Removing a role from a space never touches its airlocks. A version has no access: it takes its airlock's. A version
is created with a name and a description alone; its `llm` and `prompt` come with `aisolate deploy`, and until both
are there it runs nothing. A version names the LLM that answers by id (`llm`), resolved, once set, at every create,
save and deploy.

An LLM (a model, in the UI) is `{id, provider, url, model}` and has no type: the same entry chats or embeds as far
as its model can. `provider` is `ollama`, `openai` (an OpenAI-compatible server, its `url` the API's base with
its version, `https://api.openai.com/v1`) or `bedrock` (Amazon Bedrock: its `url` the runtime endpoint of one Region,
`https://bedrock-runtime.eu-central-1.amazonaws.com`, whose host names the Region that signs every request, and its
`model` a model id or an inference profile id as Bedrock names it; a URL whose host names no Region is `llms[0].url:
names no AWS Region: a Bedrock URL's host holds bedrock-runtime.<region>, as in
https://bedrock-runtime.eu-central-1.amazonaws.com`).

An `openai` row of a space, an airlock or the install may carry an API key, and a `bedrock` row needs an access key:
`api_key`, `access_key_id` and `secret_access_key` are write-only, as a data source row's `password`: no response
carries them, and they become a Secret the row names in `secret_ref`, holding `apiKey`, or `accessKeyId` and
`secretAccessKey`, sealed beside it in the backend's database. Whoever may save the row may replace them; only an
admin reads them back. A `bedrock` row needs both keys, or neither and the Secret it keeps
(`llms[0].access_key_id: required` and `llms[0].secret_access_key: required`; `llms[0].secret_access_key: required
with access_key_id` or `llms[0].access_key_id: required with secret_access_key` for one without the other), and takes
no API key (`llms[0].api_key: a Bedrock model takes an access key, not an API key`); no other row takes an access key
(`llms[0].access_key_id: only a Bedrock model takes an access key`). A row keeps its keys while its `provider` and
its `url` stay, as a Secret of another provider holds other keys (`llms[0].api_key: required again with a new
provider` and `llms[0].api_key: required again with a new url` otherwise; `llms[0].access_key_id: …` for a Bedrock
one), an `ollama` row names none (`llms[0].api_key: an Ollama model takes no API key`), and a version's rows take none
(`llms[0].api_key: a version's model takes no API key`), so a version defines no Bedrock model: `llms[0].provider: a
version's model takes no credential, and a Bedrock model needs its access keys; define it on its airlock`.

The admin's global LLMs, a space's, an airlock's and a version's own (`llms`)
are one catalog by id, the nearest replacing the farther whole; data sources likewise, down to the airlock: a
version defines none. A space's, an airlock's or a version's GET returns its own rows only: the inherited ones
are `GET /llms`, `GET /data-sources`, the space's and the airlock's.

With a cluster, every create and save of a space, an airlock, a version, a global LLM or a global data source
(which applies the install's one `Global`) is applied to it before the answer,
which says in the header `AIsolate-Cluster` whether the cluster took it: `applied`, or `not applied` (the
backend log says why; the backend applies every space again every five minutes). Beside `not applied`, a write of a
space also answers `AIsolate-Cluster-Reason: definition-drops-draft` when the space's drafts were kept out of a cluster
whose `AirlockVersion` definition is older than the backend, whoever wrote; no retry mends that, only applying the
release's definitions ([Install](install.md#upgrade)). A `PUT` may send `If-Match`
with the `updated_at` its form was read at (a space, an airlock, a version): when another
save came between, it is refused with 409,
so a stale tab cannot give a removed user access back. Without the
header the last save wins.

A save of a space or an airlock, or a delete of a global LLM or data source, that would leave a version beneath it
without what it resolves today, its main LLM or a data source its code reads, is 400: the controller would hold
that version back and it would serve no one. The message names the versions and where to define it instead, for
example `llms: hr-contracts/v1 and sales/v1 would have no model granite; define it on their airlock or version first`.
Define an LLM nearer before
removing it farther out.

Every version's pods are named `<space>-<airlock>-<version>-mcp-server` and similar, at most 63 characters, as
Kubernetes allows: an airlock id or a version name that leaves no room is 400, naming the length (`version: it
would run as …, 64 characters; Kubernetes allows 63 (shorten the space, the airlock or the version name)`). An id
derived from the name is cut to leave room for a version of three characters.

The AIsolate UI's forms read and write the data sources as rows `{id, url, secret_ref, username,
password}`: `username` and `password` are write-only, no response carries them, and they become a Secret, `secret_ref` names it,
sealed beside it for an admin to reveal. With a
cluster, a row keeps only the `secret_ref` its id already had, and only while its `url` stays; a new URL needs
the password again (`data_sources[i].password: required again with a new url`). The code of a version reaches
it only through the deploy call.

### `POST /v1/credentials/{secretRef}/reveal`

An admin reads back a stored API key, Bedrock access key, data source login or tool server's client secret, named by
the `secret_ref` a row carries. No body.

```
POST /v1/credentials/aisolate-ds-hr-k3x9qa/reveal
Authorization: Bearer <an admin's token>
```

200 `{"values": {"username": "…", "password": "…"}}` (`{"values": {"apiKey": "…"}}` for an OpenAI-compatible model,
`{"values": {"accessKeyId": "…", "secretAccessKey": "…"}}` for a Bedrock one, `{"values": {"clientSecret": "…"}}` for a
tool server's), with `Cache-Control: no-store`. The token needs the realm role `aisolate-admin` and an `auth_time` no
older than five minutes (`AISOLATE_CREDENTIALS_REVEAL_MAX_AGE`, `PT5M`), and a token from a script's or the CLI's direct
grant has none: the AIsolate UI is the way. Refusals, checked in this order, each recorded in `credential_events` with a
`reason` that the problem document carries too:

| Status | `detail` | `reason` |
|---|---|---|
| 404 | `unknown credential`: no row of any level names the Secret | `unknown` |
| 403 | `not from the AIsolate UI`: the token's `azp` is not one of `AISOLATE_CREDENTIALS_REVEAL_CLIENTS` (default `aisolate-ui`), or absent | `wrong_client` |
| 403 | `the identity provider sends no auth_time claim` | `no_auth_time` |
| 403 | `sign in again to reveal`: the login is older than the window, or its `auth_time` is more than a minute ahead of the backend's clock | `stale_login` |
| 409 | `entered before encryption — enter it again`: the Secret has no sealed row | `no_ciphertext` |
| 409 | `stored under another key`: the row was sealed under a key this backend no longer holds | `key_changed` |
| 409 | `cannot be read`: the ciphertext does not open | `unreadable` |

A token without the admin role is 403 `forbidden` and is not recorded. A reveal that succeeds is recorded as
`revealed`. No value is in a log line or an event.

### `DELETE /v1/conversations`

An admin erases a person's conversations without reading them. On the API port; the ingest port answers it 404.

```
DELETE /v1/conversations?subject=<the person's sub>&space=hr-space&airlock=hr-contracts
Authorization: Bearer <an admin's token>
```

`subject` is required: the person's `sub` at the users' identity provider. `space` and `airlock` each narrow the
erasure, to that space or that airlock; both left out, it is every conversation the person has in every space. A
`subject` that is absent is the framework's own 400; one that is blank, longer than 1,024 bytes or not well-formed
text, and a `space` or an `airlock` that is no id a space or an airlock can have, are 400 with the parameter's name
as `detail`.
Nothing is erased or recorded then. 200 `{"conversations": 2, "exchanges": 4}`, how many conversations went and how
many exchanges with them; `0` and `0` when the person had none. A token without the admin role is 403.

Each call writes one row of the `conversation_events` table, also when it removed nothing, in the transaction of the
erasure: when it was done, the admin who did it, the `subject`, the `space` and the `airlock` (null for every), and
the two counts, never a text. The table is append-only, as `credential_events` is. The person's memory key stays,
so what they ask next is kept in conversations begun afresh. No audit line goes
([Audit](audit.md#conversations)).

### `GET /v1/spaces/{spaceId}/airlocks/{airlockId}/conversations/stats`

An airlock's conversations counted, for the AIsolate UI's page of the airlock. On the API port, for the admin and the
space's developers; 404 for an airlock not in that space.

```json
{"retention_days": 30, "conversations": 12, "people": 4, "exchanges": 230, "oldest": "2026-11-20T08:12:44.120Z"}
```

Numbers alone: nothing is opened, and no id or person is named. `oldest` is when the conversation idle the longest last
had an exchange, the one retention removes first, `null` when the airlock holds none. `retention_days` is the days in
force: the airlock's `retentionDays`, else the install's, never above the install's maximum. It is counted whatever the
airlock's `keep` says: an airlock that keeps none shows the days it is set to, which are not being applied, and its
conversations go wholesale at the next retention run, which removes every conversation of an airlock that keeps none.

### The building routes

The routes under `/spaces/{space}/build` and `GET /build/spaces` are the AIsolate UI's Build page, and all a builder who
is no developer reaches. Each route but four answers a caller who is none of the admin, a developer and a builder of the
space 403 `You are not a builder of space …: ask its admin to add you as Builder.` The four: `GET /build/spaces` refuses
nobody and answers `[]` to a caller who builds nowhere; `…/approve` and `…/refuse` are the developers' and the admin's,
so a builder who is no developer is 403 `You are not a developer of space …`; and `…/build/events` also admits the
auditor. A space's `builders` are e-mails, listed as its `developers` are, and an e-mail is compared once the letters A
to Z of both are lower-cased. `POST /spaces` without `builders` starts the space with none. `PUT /spaces/{space}`
without `builders` keeps the stored list, and `"builders": []` clears it.

A built version, the answer of the routes that read and change one:

```json
{"airlock_id": "hr-contracts", "version": "pilot", "description": "", "state": "draft",
 "built_from": "v1", "built_by": "nora@example.com", "testers": ["nora@example.com", "eric@example.com"],
 "llm": "gpt", "prompt": "…", "tools": ["read_contract_terms"], "invalid_reason": null,
 "publication_note": null, "review_note": null, "endpoint": "https://aisolate.example.com/v1/spaces/hr-space/airlocks/hr-contracts/versions/pilot/chat",
 "revision": 1, "created_at": "…", "updated_at": "…", "opened": {"airlock_id": "hr-contracts", "…": "…"}}
```

`opened` is the version it follows as it is now, in the shape of `GET …/build/opened`; `testers` is `null` once the
version is published. A build or a save takes `{airlock_id, from, version, description, llm, prompt, tools, testers}`:
`from` is the version it is built from: an opened version, or a published version the caller built, and then the new
draft's `built_from` is the opened version that one follows, not `from`. A save cannot change `airlock_id` or `version`,
and sends `from` as the version's `built_from`. The builder is always among the testers, whatever the form sends.
`prompt` holds at most `max_prompt_chars` characters, `description` at most 2,000, and `testers` at most 200 e-mails,
the builder's among them, each at most 254 characters, every length counted in code points. No `prompt`,
`description`, tool, tester or `note` holds U+0000, and neither `prompt`, `description` nor a tester holds U+0085,
U+2028 or U+2029. Each is a 400 naming its field, as `description: at most 2000 characters, not 2001`.

- **A version that is not the caller's to read** is the `404` of a version that does not exist: a version of another
  space, another builder's version and a developer's version alike. So the answer tells nobody which names others
  have taken. The admin and a developer of the space read every built version and change none they did not build,
  except that they withdraw any and approve or refuse a request.
- **A name that is taken** is 409. A caller who is neither a developer of the space nor the admin is told only that
  the name is taken, not what holds it.
- **A step from a state that does not allow it** is 409, `state: a <state> version cannot be <verb>`, and so is one
  that would pass a limit ([Build a version](build.md#limits)). A version that is Invalid cannot be asked for
  publication or approved: `state: an Invalid version cannot be approved`.
- **`POST …/approve` requires `If-Match`** with the `updated_at` the request was read at: 400 without it, and 409
  when the builder saved since. An approval names the save it approves. A save takes `If-Match` as the other forms
  do. A refusal's `note` is required (at most 2,000 characters), an asking's is optional.
- **The cluster.** Every write is applied to the cluster before it answers, and says in `AIsolate-Cluster` whether it
  was. Beside `AIsolate-Cluster: not applied`, it answers `AIsolate-Cluster-Reason: definition-drops-draft` when a
  draft was kept out of a cluster whose `AirlockVersion` definition is older than the backend
  ([Install](install.md#upgrade)), as every write of a space does, a developer's included.
- **`GET …/counts`** is for the version's builder, the admin and the space's developers; the counts cover what the
  audit still retains.
- **`GET …/build/events`** answers `[{id, at, actor, action, space, airlock, version, built_by, note}]`, newest
  first, 500 at most; `before`, the `id` of the oldest row read, asks for the page after it. `action` is `opened`,
  `closed`, `built`, `publication_asked`, `approved`, `refused`, `withdrawn`, `stopped`, `restarted`, `invalid` or
  `repaired`. The admin and the auditor read it for a space that no longer exists, the record outliving it; a
  builder who is neither a developer nor the admin reads the rows of their own versions alone, so never the opening
  or closing of a developer's version.

## Tool servers and connectors

An airlock's own tool servers and a connector version are written with the routes above; what each carries is here.

**An airlock's `tool_servers`.** `GET` and `PUT` of an airlock carry `tool_servers: [{id, url, audience, client_id,
secret_ref}]`. `client_id` is `null` for AIsolate's own client, and a blank one in the AIsolate UI's form is none.
`client_secret` is accepted on a row and never answered, stored in a definition, printed or logged
([Documents](documents.md#an-airlocks-tool-servers-in-the-aisolate-ui-and-the-api)). On a `PUT` the key is not optional:
absent or `null`, it means no tool server, as `data_sources` does, so a client sends the rows it read back. A new row
needs its secret (`tool_servers[0].client_secret: required`); a saved one keeps its Secret until a typed secret replaces
it; a new `client_id` asks for it again (`tool_servers[0].client_secret: required again with a new client_id`), a new
`url` or `audience` does not. Without a cluster a typed secret is 400 (`tool_servers[0].client_secret: no cluster is
configured to keep it in a Secret`), and a `secret_ref` the backend did not give this airlock is 400
(`tool_servers[0].secret_ref: not a Secret of this airlock`). The loader's sentences for a row come without `spec.`
(`toolServers[0].audience is required`). A save that drops or renames a tool server a connector names is 400, once for
each connector, with the form's other errors (`toolServers archive is used by the connector v1; take the version out
first`). The secret becomes a Secret owned by the Airlock resource, under the key `clientSecret`.

**A connector version.** A version's form carries `connector: {tool_server}`, the id of one of its airlock's tool
servers, and `tools`, one or more of that server's tools by its own names. A connector is made with
`POST …/versions` and changed with `PUT …/versions/{version}`, in the AIsolate UI or through the API, and never by a
deploy. A save refuses, in the loader's words without `spec.`: `connector.toolServer is required`,
`connector.toolServer minutes is no tool server of this airlock`, `connector: a connector has no llm` (and likewise
`llms`, `prompt`, `preLLM`, `postLLM`, `jar`, `draft`, `gateway`), `tools: a connector lists at least one tool` and
`tools: budget/read_budget is a borrowed tool: a connector borrows nothing`
([Documents](documents.md#a-connectors-document)). A connector cannot be opened for building
(`opened: a connector cannot be opened for building`). A connector may be its airlock's lending version, and the tools
lent are checked against its `tools` (`lending.to[0].tools read_payroll is not a tool of version v2`); a save of it that
drops a lent tool is refused (`tools: <t> is lent by this airlock's lending (lending.to[<i>]); take it out of the
lending first`).

**A connector's answer.** `endpoint`, `main_llm` and `gateway_models` are `null`, and `borrowed` is `[]`. The single
version's `GET` also carries `cluster_status: {phase, problems}`, the state the controller reported on the version:
`phase` is `Pending`, `Ready` or `Invalid`, and `problems` its sentences. It is carried by that `GET` alone, for a
connector alone: it is `null` on any other version, in a list, on the answer of a create and of an update, without a
cluster, when the one read (no retry; two seconds to connect and two for the answer) fails, and while the controller
has not yet reported on the version's current spec (its `observedGeneration` is below the spec's `generation`).

**The marks.** `borrowed[].outside` and the Build route's `tools[].outside` are `true` when the airlock a borrowed name
names lends that tool to this airlock now from a connector. The answer document's `evidence` carries `outside` too
([The chat endpoint](#the-chat-endpoint)).

**The reveal.** `POST /v1/credentials/{secretRef}/reveal` for a tool server's `secret_ref` answers
`{"values": {"clientSecret": "…"}}`, under the same rules ([below](#post-v1credentialssecretrefreveal)).

**The deploy.** A deploy writes no tool server and keeps the ones the airlock holds. `spec.toolServers` in a project's
`Airlock` is 400 (`aisolate.yaml: Airlock <name>: spec.toolServers: a deploy does not write an airlock's tool
servers`), and a project that names a stored connector is 400 before anything is saved (`AirlockVersion <name>:
version: <airlock>/<v> is a connector, which takes no code`).

## The lending endpoints

Two reads, under `/v1/spaces/{space}/airlocks/{airlock}/lending`, for the admin, the auditor and a developer of the
space, and refused (403) as the airlock's page refuses anyone else, a builder alone included. The block is written
with the airlock (`PUT …/airlocks/{airlock}`, [above](#endpoints)); these endpoints change no lending, but the events
endpoint marks what a developer has read. What each shows the lending team: [Lending](lending.md#what-each-side-sees).

### `GET /v1/spaces/{space}/airlocks/{airlock}/lending`

```json
{
  "lending": {"version": "v2", "to": [{"space": "planning", "airlock": "workforce-cost", "tools": ["read_contract_terms"]}]},
  "borrowers": [
    {"space": "planning", "airlock": "workforce-cost", "tools": ["read_contract_terms"], "lends": true,
     "versions": [{"version": "v1", "models": [{"id": "gpt", "provider": "openai", "model": "gpt-5.1"}],
                   "connectors": []}]}
  ],
  "calls": [{"space": "planning", "airlock": "workforce-cost", "day": "2026-12-06", "calls": 14, "people": 3}],
  "moves": [{"version": "v3", "lacks": [{"tool": "read_contract_terms", "borrowers": [{"space": "planning", "airlock": "workforce-cost"}]}], "changed": []}]
}
```

- `lending` is the block as saved, `null` for an airlock with no block (a stored `{version, to: []}` comes back as
  written).
- `borrowers` has one entry per entry of the block, in its order. `lends` is true only when the entry lends now and its
  airlock exists in that space; an entry that lends nothing has no `versions`. A borrowing `version` is a running chat
  version that lists a tool the entry lends, with `models`: the model that answers it as `{id, provider, model}`, `[]`
  when none resolves, and `connectors`, `[{space, airlock}]` sorted by space then airlock: the lending airlocks that
  lend that version a tool it lists now from a connector, this entry's own lender included when it is one, `[]` for
  none.
- `calls` are the lent calls to each borrowing airlock by UTC date, over the last 30 dates, today included: numbers
  alone, `people` the distinct people among them (a machine client's call, whose line names its token's `sub` as the
  user, counts as one person).
- `moves` has one entry per other chat version of the airlock that is no draft: the lent tools it `lacks` (all of them
  for a version that runs nothing) and those it lists with another input schema (`changed`), each with the borrowers
  for which `lends` is true. Input schemas are compared only when both versions' code carries them.

### `GET /v1/spaces/{space}/airlocks/{airlock}/lending/events`

The record of the lending, `lending_events`, newest first, 500 rows at most; `before`, the `id` of the oldest row read,
asks for the page after it.

```json
[{"id": 41, "at": "2026-12-06T09:14:02Z", "actor": "jasmine@example.com", "event": "lent", "space": "acme",
  "airlock": "hr-contracts", "version": "v2", "borrower": {"space": "planning", "airlock": "workforce-cost"},
  "tools": ["read_contract_terms"], "tools_before": null, "version_before": null, "borrowing_version": null,
  "models": null, "why": null, "unseen": true}]
```

`event` is `lent`, `tools_changed`, `version_moved`, `withdrawn` or `borrower_version`, each with the fields
[Lending](lending.md#the-lending-record) lists, the others `null` (a `borrower_version` row carries `connectors`, the
same `[{space, airlock}]` as above, `[]` for none, and `null` on the other events); `borrower` is `null` on
`version_moved`. `actor` is `aisolate` for the backend's own and for a change the schedule found, and `null` on a
`borrower_version` row for a developer of the lending space, whatever their token carries: the lending team is told the
version and its models, never who of the borrowing team saved it (the lending airlock's own audit lines do name every
person who asks). The admin and the auditor read every `actor` as stored, an auditor who also develops the space
included (the auditor's role answers first), and read the record of an airlock that is gone, which outlives it; a
developer reads it while the space exists.

`unseen` is, for a developer of the space whose token carries an e-mail, whether the row is newer than the newest one
they have been shown, and the first page marks its newest row seen (the greater of the stored mark and the new one). The
admin and the auditor, an auditor who also develops the space included, and a developer whose token carries no e-mail,
get `unseen: null` and mark nothing. Under `next dev` (React's strict mode) the AIsolate UI's first read may mark rows
seen before the page's second mount shows them; a production build is unaffected.

## The chat endpoint

```
POST /v1/spaces/acme/airlocks/hr/versions/v1/chat
Authorization: Bearer <token>
Accept: text/event-stream
Content-Type: application/json

{"message": "What is my gross salary?"}
```

- The message is at most 4,000 characters; a blank or longer one is 400.
- `conversation` is optional: the client's own id for the conversation this question belongs to, the whole value
  matching `[A-Za-z0-9_-]{8,64}`: letters, digits, `-` and `_`, 8 to 64 of them (a UUID fits). A request that names
  none, or names `null`, is in the person's conversation `default`, which no client can name. Any other value is
  400 `conversation is not 8 to 64 letters, digits, - or _`; a request wrong in both its message and its
  conversation is 400 `message is blank or too long`. A refused request writes no audit line and asks no model. A
  JSON number is read as its text, so `12345678` names the conversation `12345678`. What an airlock recalls of a
  conversation is [Concepts, Conversation](concepts.md#vocabulary): its last 20 questions, when its Airlock has
  `spec.conversations.keep`; a request may name a conversation whatever the airlock keeps, and its audit line
  carries the id.
- Both runtimes also answer 400, with no audit line, to a body their JSON reader refuses: a number of more than
  1,000 digits, nesting past 500 levels, a name past 50,000 bytes, bytes that are no UTF-8, a name holding a lone
  surrogate. [`conformance/README.md`](../conformance/README.md) lists them all, with the few
  differences between the runtimes that no case pins.
- The release's Ingress routes the path to that version's airlock pod. At a pod, any other airlock or version
  is 404.
- At most three tool calls per exchange. One exchange runs at most `AISOLATE_EXCHANGE_MAX_DURATION`.
- The answer is grounded ([Verification](verification.md)).
- `Accept: text/event-stream`, or no preference (`*/*`, none), is the stream below. A caller that cannot read
  server-sent events, such as a workflow tool or a script, sends `Accept: application/json` and gets the whole
  exchange as one document, with the same token, admission and rules. Send exactly `Accept: application/json`;
  a list that also contains `*/*` or `text/event-stream` gets the stream.

```json
{
  "answer": "Your gross salary is 78,000 EUR.",
  "dont_know": false,
  "segments": [{"text": "Your gross salary is "}, {"figure": "f1"}, {"text": "."}],
  "figures": [{"id": "f1", "display": "78,000 EUR", "value": "78000", "status": "sourced",
    "source": {"evidence": "ev-1", "entity": "hr.compensation", "column": "gross_salary", "row_key": "3",
               "subject": "Eric Lindholm", "unit": "EUR"}}],
  "tables": [],
  "quotes": [],
  "provenance": {"status": "all_sourced", "sourced": 1, "computed": 0, "unsourced": 0, "mismatch": 0},
  "evidence": [{"id": "ev-1", "source": "read_my_records", "name": "hr.compensation", "rows": 1, "data_source": "hr",
                "outside": false}],
  "tool_errors": [],
  "verification": {"verified": false, "verdicts": []},
  "revision": "a2cf258ece3d",
  "trace_id": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

- `answer` is the text the user gets, every figure written in. `dont_know` is true when it is empty or begins
  with "I don't know", leading emphasis or quote marks aside.
- `segments` is the same answer in pieces: `{"text": …}`, `{"figure": "f1"}` (one of `figures`) or `{"table":
  "t1"}` (one of `tables`), in order, so a client can show each figure with its badge. A quote is text, its words
  in quotation marks; `quotes` says where it comes from.
- `figures`, in the order the answer places them: `id` (`f…` as the model named it, `u…` for a number or a fact value it typed),
  `display` as written in, `value` exact and plain (`78000`, `15.1020408163`, a text cell's text; absent for a
  ranking and for an unsourced or mismatched figure), `status` `sourced`, `computed`, `unsourced` or `mismatch`,
  and `reason` for a mismatch, or for an unsourced number or fact value that it was typed and what cell holds the same value.
  - A sourced figure has `source`: `evidence`, `entity`, `column`, `row_key`, and the row's labels `subject`,
    `period` and `unit`, each absent when the entity declares none (`unit` also for a cell that is no number).
  - A computed one has `computed`: `op` and `of` (each operand a source with its `value` and `display`); for
    `top_n`/`bottom_n` `n`, `by` (`evidence`, `entity`, `column`) and `rows` (each a source with its `value` and
    `display`), its `display` the rows' names in rank order; for a `max` or `min` the `row` holding it, and `by`
    when it was taken over a column of one tool result; for a ranking, and a max or min over a column, the `call`
    (`tool`, `args`), which says the query's scope.
  - A mismatch keeps the `source` or `computed` its reference resolved to, and its `display`, when only a claim
    conflicts; one whose reference resolves nowhere is `display` `…` alone. The model's own claims of what a
    figure is about (`about`: `subject`, `period`, `concept`, `unit`, [Verification](verification.md#grounded-answers))
    are not returned: each is checked against the row, and a conflict is the `reason`.
- `tables`: `id`, `status` (`sourced` or `mismatch`), `display` (the markdown table `answer` holds), `evidence`,
  `entity` and `call` (`tool`, `args`; both absent when the evidence is no tool result), `columns`, `rows` (each
  cell `display`, `value`, `status` and `source`; a cell that resolves nowhere is `…`, `mismatch`, nothing more),
  `rank` (`op`, `by`) when the rows claim one, `reason` for a mismatch.
- `quotes`: `id`, `status` (`quoted` or `mismatch`), `evidence`, `index`, the passage's `title` and `section`
  (absent for a tool's passage, which has neither), `text`, `reason` for a mismatch.
- `provenance`: `status` `all_sourced`, `has_unsourced`, `has_mismatch` or `no_figures`, and the four counts;
  a table counts once. What each check proves: [Verification](verification.md).
- `evidence` lists provenance only, never rows or text: `source` is the tool (or the context preparator that
  added passages), `name` what it read (the entity; for a tool's passages the result's entity, the connector's tool
  name; the context preparator again for its passages), `rows` the rows or passages it holds, `data_source` the data
  source a tool read (`null` for a context preparator's passages; a tool's passages name the tool server's id), and
  `outside`, as the `evidence` frame says it ([SSE events](#sse-events)): `true` for the result of an outside tool
  server, `false` for everything else, so a conversation kept with this document still holds it when read again.
- `tool_errors` lists the tool calls that returned no evidence, as the `tool_error` frames below: `call_id`,
  `tool`, `error`; and, when the airlock borrows tools, each borrowed tool it did not offer the model, with a `call_id`
  of `null`, as the stream told them, before the calls'.
- `verification`: `verified` is true when at least one verifier ran and every verdict is `PASS`; without
  verifiers it is false and `verdicts` is empty. Each verdict is `name` (the verifier) and `verdict`, `PASS`,
  `WARN` or `FAIL`.
- `revision` is the release of the airlock that answered. `trace_id` is the exchange's trace, the one its
  audit line names ([Observability](observability.md#traces)); the airlock starts it, whatever `traceparent`
  the caller sent, and it is `null` only where nothing traces.
- Those twelve fields, in that order, are the whole document.

## SSE events

Each frame carries an `event:` line naming its type and a `data:` line with one JSON object. Tool calls and
evidence stream as they happen; the answer arrives as one `answer_chunk` once the exchange is finished.

```
event: tool_call
data: {"id":"call-1","tool":"read_my_records","args":{"entity":"hr.compensation"},"type":"tool_call"}

event: evidence
data: {"id":"ev-1","call_id":"call-1","tool":"read_my_records","entity":"hr.compensation","row_count":1,"columns":[...],"rule_version":"1.a2cf258ece3d","rules":["own-record"],"sql_hash":"...","data_source":"hr","outside":false,"type":"evidence"}

event: answer_chunk
data: {"content":"Your gross salary is 78,000 EUR.","type":"answer_chunk"}

event: verification
data: {"verdicts":[{"handler":"PayslipVerifier","status":"PASS","note":"matches the payslip"}],"type":"verification"}

event: done
data: {"evidence_ids":["ev-1"],"grounded":true,"answer":"Your gross salary is 78,000 EUR.","segments":[...],"figures":[...],"tables":[],"quotes":[],"provenance":{"status":"all_sourced","sourced":1,"computed":0,"unsourced":0,"mismatch":0},"type":"done"}
```

- `answer_chunk` carries the answer as the user gets it, every figure written in; `done` carries it again with
  `segments`, `figures`, `tables`, `quotes` and `provenance`, exactly as the JSON answer above, after
  `evidence_ids` (every evidence of the exchange, cited or not) and `grounded` (whether it gathered any).
- `verification` comes only when the airlock has verifiers.
- `done` is not the end of the stream. After it the pod writes the exchange's audit line, then, for an exchange
  that was answered or whose answer was "I don't know", appends it to the conversation, and only then ends the
  stream. A client that sends the next question of a conversation before the previous stream ended may not have
  the previous question recalled: wait for the end of the stream. The JSON answer returns after the same steps.

- Passages from a context preparator arrive as an `evidence` frame too, with the context preparator's id as
  `tool` and `entity`, `call_id` and `data_source` null, and the titles and sections as columns.
- A connector's passages arrive as an `evidence` frame as well: `row_count` their number, `columns` `[]`,
  `data_source` the tool server's id, `outside` `true`, and `rule_version`, `rules` and `sql_hash` `null`.
- `call_id` is numbered per exchange, so a tool called twice still pairs each result with its call.
- `outside` is on every `evidence` frame: `true` for the result of an outside tool server, which an airlock borrows
  through a connector ([Connectors](connectors.md)), `false` for everything else (an own tool's result, an airlock's
  lent tool, a context preparator's passages). It comes right after `data_source` and is set from the lender's `kind` in
  `borrowed.json`, not from `data_source`. A connector's result names its tool server's id as `data_source`, and the
  frame has `null` `rule_version`, `rules` and `sql_hash`. The answer document's `evidence` holds it too, right after
  `data_source`.
- The tool server's result carries an `obligations_hash` too, the fingerprint of the restrictions the call applied
  ([Security, Audit trail](security.md#audit-trail)); the `evidence` frame does not hold it. It is the audit line's alone, as `rows_hash` is.
- A tool call that returns no evidence is followed by a `tool_error` frame instead,
  `{"call_id":"call-1","tool":"read_my_records","error":"login_refused","type":"tool_error"}`: `error` is
  `login_refused` (its data source refused the login), `unreachable` (it could not be reached) or `failed`
  (anything else), never the tool server's words. When every tool call failed on its data source, the answer is
  "I couldn't reach the data to answer this." rather than "I don't know".
- An airlock borrows tools other airlocks lend it ([Concepts, Borrowing](concepts.md#borrowing)). The model sees one as
  `<airlock>__<tool>`, and every frame, the evidence's `source` and the answer document name it
  `<airlock>/<tool>` (`hr-contracts/read_headcount`); the browser is sent no other field for it, not the lending
  airlock's version, except that `outside` tells it the lender is a connector (the `evidence` frame names the lending
  airlock's data source, as it names any evidence's). A borrowed call's `tool_error` has `error` `failed`, `not_lent`
  (the tool is no longer lent to this airlock), `lender_unreachable` (the lending airlock could not be reached) or
  `limit` (the person is past their calls per minute at the lending airlock); `login_refused` and `unreachable` come
  from a tool server alone. A borrowed tool the airlock could not offer the model is told before the model is asked,
  once the lists of the lending airlocks have ended and before the first `tool_call`, as a `tool_error` with `call_id`
  `null` and `error` `not_lent`, `lender_unreachable` or `failed`, one per tool, in the order of the version's
  `spec.tools`: `{"call_id":null,"tool":"budget/read_budget","error":"lender_unreachable","type":"tool_error"}`. Such a
  tool is no call: it is none of the three, and a greeting stays a greeting. A person a lending airlock does not admit
  is offered none of its tools and told nothing of why, so no frame names them. When every call failed because the data
  could not be reached (`login_refused`, `unreachable`, `lender_unreachable` or `not_lent`), the answer is "I couldn't
  reach the data to answer this."; a `failed` or a `limit` leaves "I don't know". An exchange with no time left as it
  starts borrowing ends with the `error` frame below, having told nothing and sent nothing.
- `evidence` frames never contain rows or text.
- An `error` frame with a fixed message replaces `answer_chunk` and `done` when the exchange cannot finish:
  "The model is not available right now. Please try again in a moment." when the model server refuses, times
  out or cannot be reached; "The airlock's model endpoint is not available" when the airlock names a model provider
  this AIsolate has no client for; "The assistant could not complete the request" for the tool-call limit, the
  exchange deadline and anything unexpected. The cause stays in the pod's log.

## The gateway endpoints

A gateway ([Concepts](concepts.md#gateways)) answers OpenAI's chat completions API, so a caller points OpenAI's own
client
at its base URL and needs nothing else ([Integrate](integrate.md#point-an-openai-client-at-a-gateway)). Under the
version's path, which the release's Ingress already routes to its pod:

```
POST /v1/spaces/acme/airlocks/models/versions/v1/openai/v1/chat/completions
GET  /v1/spaces/acme/airlocks/models/versions/v1/openai/v1/models
```

The base URL is `<host>/v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1`: discovery gives it as the
version's `endpoint`, and the AIsolate UI shows it with a copy button. A chat
version answers the two paths too, as [an airlock](#an-airlock-in-openais-format), not as a gateway; the chat path on
a gateway is 404, and so is a path that names no version of the pod.

**Who is asking.** The bearer is the person's token from the users' identity provider, the same token and the same
admission as the chat path: the person is the token's `sub`, the airlock's `access` decides, and the person's key
seals the lines (a development install writes them in clear, with no key). A person's own token is one with an `email`
claim.

A machine client the gateway lists in `gateway.onBehalfOf` may name the person instead, in the header
`AIsolate-On-Behalf-Of`, with the subject as the identity provider issues it: 1 to 255 visible ASCII characters
(anything else, or the header sent twice, is 400 `on_behalf_of_invalid`). The lines then carry that subject as their
`user`, are sealed with that person's key (in clear on a development install) and record the client as `asserted_by`.
The rest:

| Caller | Header | Result |
|---|---|---|
| A client listed in `onBehalfOf` | present | Asks as the named person; its token needs no place in the airlock's `access.clients`, and carries no `email` |
| A client listed in `onBehalfOf` | absent | Asks as itself, when the airlock's `access.clients` admits it; refused `role` otherwise |
| Any other client | present | 403, reason `on_behalf_of_unlisted` |
| A person's own token (with an `email`) | present | 400, reason `on_behalf_of_person`: the header does not stack on a person's token |

A subject no token has shown gets a key within the key directory's limit on new keys
(`platform.audit.keys.newPerMinute`);
past it, with `platform.audit.failClosed` on, the request is 503 `audit_unavailable`.

**What a request may hold.** `model`, one of the gateway's `gateway.models` (any other is 404 `model_not_found`), and
`messages`, with the roles `system`, `developer`, `user`, `assistant` and `tool`; the rest is optional:

| Field | Holds |
|---|---|
| `messages[]` | `role` and `content` everywhere; `name` on `system`, `developer`, `user` and `assistant`; `tool_calls` (`[{"id", "type": "function", "function": {"name", "arguments"}}]`, each call's `index` as OpenAI's clients write it back) on `assistant`, whose `content` may be null beside tool calls; `refusal`, `audio` and `function_call` on `assistant`, `null` only, which OpenAI's client writes back from an answer; `annotations` on `assistant`, `null` or empty (`[]`), which OpenAI's Python client writes back from an answer (measured with 3.57.0); `tool_call_id` on `tool`. `content` is a string or an array of parts of type `text` |
| `tools`, `tool_choice` | The caller's own function tools, `{"type": "function", "function": {"name", "description", "parameters", "strict"}}`, and `none`, `auto`, `required` or `{"type": "function", "function": {"name"}}`. The gateway runs no tool: the model's call goes back to the caller, which runs it and sends the result as a `tool` message. `parameters` is the caller's JSON Schema, not checked |
| `stream`, `stream_options` | `stream: true` streams; `stream_options` is `{"include_usage"}`, only with `stream: true` |
| `temperature`, `top_p`, `max_tokens`, `max_completion_tokens`, `stop`, `seed`, `frequency_penalty`, `presence_penalty` | As OpenAI defines them; `stop` is a string or 1 to 4 strings |
| `response_format` | `{"type": "text"}`, `{"type": "json_object"}` or `{"type": "json_schema", "json_schema": {"name", "description", "schema", "strict"}}` |

Any other field is 400 `field`, never dropped, and so is a content part that is not `text` (an image, audio or a file),
and `user`, which a gateway refuses because the person comes from the token. A field set to `null` counts as absent for
the provider rules below. The body is parsed as one JSON object: a body that is no object, holds a key twice or is not
UTF-8 is 400 `invalid`, since a duplicate could be read one way here and another way by the model's server, and so is
one nested deeper than 128 levels, the body itself the first: its request line holds it a level deeper. So is one
holding a number longer than 1,000 characters once written in full, without its exponent (`1e-1200` and `1e9999` are
short as sent): 1,000 is the bound Jackson puts on a number's written length, and a reader of the trail that writes the
number in full, as the backend does with a line in clear, could not read it back. The model's
server is sent the parsed request, re-serialised, with `model` replaced by the catalogue's model name; the request
line seals the body as received.

**What a provider cannot honour** is refused for that model, never dropped: 400 `unsupported`, with `param` naming the
field.

| Provider | Refused |
|---|---|
| `openai` | Nothing: its server judges its own model |
| `ollama` | `max_completion_tokens` and `tool_choice` other than `auto` (Ollama's OpenAI layer ignores both), `name` on a message, `strict: true` on a tool, `response_format.json_schema.description`, a `tool` message whose content is parts, and role `developer` |
| `bedrock` | `seed`, `frequency_penalty` and `presence_penalty`; `tool_choice` `none`, and `required` or a named function without `tools`; `response_format` `json_object`; a tool with `strict: true`; `name` on a message; `max_tokens` beside `max_completion_tokens`, and a token limit past 2147483647; tool calls or tool results in `messages` while `tools` is absent or empty; a `system` or `developer` message after the first other message; an assistant message with neither text nor tool calls. A tool call whose `arguments` are no JSON object is 400 `field` ([Amazon Bedrock](bedrock.md#a-bedrock-model-through-a-gateway)) |

**The answer.** For `openai` and `ollama` the request is forwarded to the model's server (`<url>/chat/completions` for
`openai`, `<url>/v1/chat/completions` for `ollama`) with the catalogue's key as the bearer, and the answer is relayed as
it comes, byte for byte. A Bedrock model is translated to Converse or ConverseStream and back, and its answer names
the gateway's model id. The catalogue's credentials never reach the caller, and the caller's token never reaches the
model's server. Nothing is retried. Every response carries `x-aisolate-revision`.

**Streaming.** `stream: true` relays OpenAI's event format (`data: {…}` chunks) as the answer arrives, ending with
`data: [DONE]`. The gateway always asks the model's server for the token counts, and relays the usage chunk only when
the caller set `stream_options.include_usage`. A caller that disconnects cancels the model call: the answer line holds
what was delivered, with the outcome `aborted`. A stream that passes `platform.gateway.maxAnswerBytes` is cut before the
chunk that would pass it, ending with an error chunk and no `[DONE]`; a chunk from the model's server with wrongly
typed fields is an upstream error, in the same way.

**The model list.** `GET …/models` answers `{"object": "list", "data": [{"id", "object": "model", "created": 0,
"owned_by": "aisolate"}]}`, one entry per `gateway.models`, in that order. It checks the token and the admission: a
read that is
admitted writes no audit line, and one refused at admission (403, or 400 for the header) writes its `refusal` line.

**Limits.** A body past `platform.gateway.maxRequestBytes` (1,048,576) is 413 `request_too_large`, and so is one whose
canonical form, which its request line seals, passes it, as the pod writes it (its keys sorted, nothing between them,
`1e1` as `1E+1`) or with each number written in full, as the backend stores a line in clear (`1e-6` as `0.000001`,
`1e999` as a thousand characters): the longer of the two counts. No model is reached, no request line is longer than the backend takes, and no line in clear is stored longer
than its limit allows. The gateway's Ingress admits bodies up to twice that limit, so up to it the pod refuses with its refusal line;
beyond it the ingress answers 413 itself, with no line and no model reached. An answer past
`platform.gateway.maxAnswerBytes` (1,048,576), measured the same way, is cut, and the line holds what was delivered, with the outcome `cut`; the
model read timeout (`AISOLATE_MODEL_READ_TIMEOUT`) and the exchange's maximum duration
(`AISOLATE_EXCHANGE_MAX_DURATION`) apply as for a chat, and a call that passes either is 504 `timeout`. A plain answer
comes whole once the model is done, so it must arrive within the model read timeout (90 s by default): a long generation
needs `stream: true`, where the timeout counts the silence between two chunks.

**Errors**, all in OpenAI's error format, `{"error": {"message", "type", "param", "code"}}`, so an existing client shows
them. A refusal's message names a field's path, never a value from the body:

| Status | `type` / `code` | When |
|---|---|---|
| 400 | `invalid_request_error` / the reason: `invalid`, `field`, `unsupported`, `on_behalf_of_person`, `on_behalf_of_invalid` | The body or the header is refused; `param` is the field's path (`messages[2].content[0].type`) |
| 401 | `invalid_request_error` / `invalid_api_key` | No token, or an invalid one, on these paths and on the bare base URL; `WWW-Authenticate: Bearer resource_metadata=…` is kept |
| 403 | `permission_error` / `forbidden`, message `forbidden` | The person or the client is not admitted, or an unlisted client sent the header; the reason stays in the audit line |
| 404 | `invalid_request_error` / `model_not_found`, or `not_found` | A model the gateway does not offer; a path that names no version of this pod (`no airlock version answers at this path`) |
| 413 | `invalid_request_error` / `request_too_large` | The body, or its canonical form, is past the limit |
| 502 | `server_error` / `upstream_error`, `credentials_refused` or `answer_too_large` | The model's server is unreachable or fails, or answers in no way the gateway can relay; its catalogue credentials are refused (a 401 or 403 from it, with a plain message, never the credentials); a plain answer read past `maxAnswerBytes` + 65536 bytes, or holding a message past `maxAnswerBytes`, is `answer_too_large`, with the outcome `cut` and no `answer` part |
| 503 | `server_error` / `audit_unavailable`, message `audit unavailable` | The pod's audit buffer is full, the person's audit key cannot be had, or the request line was not kept, with `platform.audit.failClosed` on; **no line is written and no model is reached**, so asking again is safe |
| 504 | `server_error` / `timeout` | The model is too slow |

A 4xx rejection from the model's server goes back to the caller as it came, with its status and message, when its body
is
an OpenAI error object (a 429 included, so the caller can back off); a 4xx with any other body, and any 5xx, is 502
`upstream_error` naming the status alone. The log and the line's readable part keep the status only, since a rejection
can quote the conversation.

**The lines.** A request that reaches a model leaves a `gateway_request` line before the model is called and a
`gateway_answer` line when the call ends; one the gateway refuses (401 apart) leaves one `refusal` line and reaches
no model ([Audit, Gateway lines](audit.md#gateway-lines)).

## An airlock in OpenAI's format

A chat version answers OpenAI's chat completions API on the same two paths a gateway does, under the version's path:

```
POST /v1/spaces/acme/airlocks/hr/versions/v1/openai/v1/chat/completions
GET  /v1/spaces/acme/airlocks/hr/versions/v1/openai/v1/models
```

The base URL is `<host>/v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1`. Discovery does not change:
a chat version's `endpoint` is still its chat path, and its OpenAI base is that with `/chat` replaced by `/openai/v1`.
A gateway relays to a provider's model ([The gateway endpoints](#the-gateway-endpoints)); a chat version runs the
exchange of a question to the chat endpoint, through every gate, and answers in OpenAI's format
([Integrate](integrate.md#openais-format)). The bearer is the person's token, admitted as for the chat path: roles,
callers, clients, a draft's testers. `AIsolate-On-Behalf-Of` is not read on these paths: a listed machine client that
sends it is answered as itself.

**The order of the checks**, each ending the request where it fails: the token (401); a path that names no version of
the pod (404 `not_found`); the body, its top-level keys in the body's order first, then its values (400); `model` (404
`model_not_found`); then admission as for a question: the audit buffer (503), the person's audit key (503), then roles,
callers, clients and a draft's testers (403, one `refusal` line). A 400 or a 404 writes no line.

**What a request may hold.** The body is UTF-8, one JSON object, each key once at every depth, and no string holds a
lone surrogate. A field set to `null` counts as absent.

| Field | Holds |
|---|---|
| `model` | The airlock's id (404 `model_not_found` otherwise) |
| `messages` | One message or more, the roles `system`, `developer`, `user`, `assistant` and `tool`; the last one is `role` `user`, the question. A message's keys are `role`, `content` and `name`; an `assistant`'s also `tool_calls`, `refusal`, `audio`, `function_call` and `annotations`; a `tool`'s `role`, `content` and `tool_call_id`. `content` is a string, or an array of `{"type": "text", "text": …}` parts with no other key, joined with a line break; an `assistant`'s or a `tool`'s may be absent. Only `user` messages are read, and of `system` and `developer` only that one was sent |
| `stream`, `stream_options` | `stream: true` streams; `stream_options` is `{"include_usage"}` alone, not read, since the last chunk always carries the usage |
| `n` | 1 only |
| `response_format` | `{"type": "text"}` only |
| `temperature`, `top_p`, `max_tokens`, `max_completion_tokens`, `stop`, `seed`, `frequency_penalty`, `presence_penalty` | Ignored, whatever their value: the airlock decides its model's settings |

The question and every earlier `user` message are held to the chat endpoint's rule: not blank (as `@NotBlank` judges),
at most 4,000 UTF-16 units. The earlier `user` messages are the conversation's earlier questions, the last 20, oldest
first, carried in the request: the conversation's id reads `default` and no earlier question has a time. `assistant`
and `tool` messages are not used, and `system` and `developer` messages are ignored. Nothing is stored: the pod opens
no conversation at the backend and appends nothing.

**What is refused**, as 400, with `param` the path of the value (`messages[2].content[0].type`):

| Code | When |
|---|---|
| `invalid` | The body is no UTF-8, no JSON object or holds a key twice or a lone surrogate; a value of the wrong shape; the last message is no `user` message; the question or an earlier one is blank or longer than 4,000 characters |
| `field` | Any key the airlock does not take, `user` among them: `<path> is not a field this airlock takes` |
| `unsupported` | `tools` and `tool_choice` (`<key>: an airlock runs its own tools`); `response_format` of another type; `n` other than 1; a content part that is not `text` |

**The answer.** A `chat.completion`, in this order of keys:

```json
{"id":"chatcmpl-4bf92f3577b34da6a3ce929d0e0e4736","object":"chat.completion","created":1764950400,"model":"hr",
 "choices":[{"index":0,"message":{"role":"assistant","content":"Your gross salary is 78,000 EUR."},"finish_reason":"stop"}],
 "usage":{"prompt_tokens":1840,"completion_tokens":212,"total_tokens":2052},
 "aisolate":{"answer":"Your gross salary is 78,000 EUR.", …}}
```

`id` is `chatcmpl-` and the exchange's trace id (32 random hex digits when nothing traces it), `created` the second the
request arrived, `model` the airlock's id. `usage` sums the exchange's model calls: a count the provider did not report
is 0, and `usage` is `null` when it reported neither. `aisolate` is the chat endpoint's JSON answer document
([Integrate](integrate.md#the-json-answer)), whole, in the bytes that endpoint writes.

**Streaming.** `stream: true` answers 200 with its headers once admission has passed, and before the exchange runs, so
every refusal above is a real status. Each event is `data: <JSON>` and a blank line: one chunk
(`object` `chat.completion.chunk`) whose `choices[0].delta` is `{"role": "assistant", "content": <the answer>}` with
`finish_reason` `stop`; a last chunk with `"choices": []`, `usage` and `aisolate`, the shape of OpenAI's own usage
chunk; then `data: [DONE]`. An exchange that fails ends the stream with OpenAI's error object as its last event and no
`[DONE]`. A caller that leaves stops the writing, not the exchange, which runs to its audit line.

**The model list.** `GET …/models` answers `{"object": "list", "data": [{"id": "<the airlock's id>", "object": "model",
"created": 0, "owned_by": "aisolate"}]}`. Admitted as a request for a person's history is, it writes no line, asks for
no audit key and does not wait on the audit buffer; a person the airlock does not admit gets 403.

**Errors**, in OpenAI's error format, `{"error": {"message", "type", "param", "code"}}`:

| Status | `type` / `code` | When |
|---|---|---|
| 400 | `invalid_request_error` / `invalid`, `field`, `unsupported` | The body, as above |
| 401 | `invalid_request_error` / `invalid_api_key` | No token, or an invalid one; `WWW-Authenticate` is kept |
| 403 | `permission_error` / `forbidden`, message `forbidden` | Admission refused: a role, a caller, a client or a tester |
| 404 | `invalid_request_error` / `model_not_found` (`param` `model`), or `not_found` | A model that is not the airlock's id; a path that names no version of this pod |
| 502 | `server_error` / `exchange_failed` | The exchange could not complete; the message is the airlock's own sentence, the one the chat endpoint tells |
| 503 | `server_error` / `audit_unavailable`, message `audit unavailable` | The audit buffer is full or the person's key cannot be had: the exchange did not run |

A body past the ingress controller's own limit (ingress-nginx's `proxy-body-size`, 1 MiB by default) is refused by
the ingress with its own 413 page, not OpenAI's error object, and reaches no pod, so it writes no line. A chat
version's Ingress keeps that default, as its chat endpoint's does: only a gateway's raises it
([The gateway endpoints](#the-gateway-endpoints)). A long carried conversation is the likely way to reach it.

**The line.** The exchange's usual line, or its usual `refusal` line, with `format` `openai` and, when the body held a
`system` or `developer` message, `caller_system_text` `ignored` ([Audit](audit.md#a-request-in-openais-format)).

## The door to an airlock's tools

```
POST /v1/spaces/acme/airlocks/hr/versions/v1/mcp
Authorization: Bearer <token>
Content-Type: application/json

{"jsonrpc": "2.0", "id": 2, "method": "tools/call",
 "params": {"name": "read_my_records", "arguments": {"entity": "hr.compensation"}}}
```

An agent's own tools: MCP's streamable HTTP, stateless, in the airlock pod of the version, for the OAuth clients its
airlock names in `access.toolCallers` ([Call an airlock from your workflow](integrate.md#an-agents-own-tools)). The
protocol versions are `2024-11-05`, `2025-03-26`, `2025-06-18` and `2025-11-25`: a request whose `MCP-Protocol-Version`
header names another is 400, and `server/discover` of the 2026-07-28 era is `-32601` like any method the door does not
serve, so a client that probes the newer era first falls back to the handshake.

**Discovery.** `GET /v1/airlocks` gives each listed version a `tools_endpoint`,
`<public url>/v1/spaces/<space>/airlocks/<airlock>/versions/<version>/mcp`, when the door admits the asking token for
that version, and leaves it out otherwise: a token learns of a door only when it may open it. `endpoint`, the chat's,
stays on every listed chat version. An airlock is listed to a token its chat or its door admits. A gateway has no door:
it carries no `tools_endpoint`, its `endpoint` is its OpenAI base URL, and it is listed to a token its chat path would
admit alone.

**Methods.** `POST` only: `GET` and `DELETE` are 405 with `Allow: POST`. The body is `application/json` (415
otherwise), at most 65,536 bytes (413).

- `initialize` is answered with `serverInfo` `{"name": "<space>/<airlock>", "version": "<version>"}` and the
  capabilities `{"tools": {"listChanged": false}}`, at the protocol version the client offers when it is one of the
  four, else the latest. Nothing else of it is read: one without `params`, or whose `capabilities` or `clientInfo`
  are of another type, is answered alike.
- A notification, `notifications/initialized` or any other, is 202 with no body.
- `tools/list` gives the version's tools in its `tools` order, each with the name, description and input schema its
  MCP server lists. A tool of the version that the server does not list, or whose name is outside MCP's grammar
  (`[A-Za-z0-9_.-]{1,128}`), is left out and logged.
- `tools/call` gives the MCP server's answer as `content[0].text`, byte for byte, its parse as `structuredContent` and
  `isError` false. A tool error is `isError` true with the server's sentence; a tool server that cannot be reached
  or rejects the request, `isError` true with the pod's own sentence (`the tool server could not be reached`, `the
  tool server rejected the request`); an answer the pod cannot read as evidence, `isError` true,
  `the tool server's answer could not be read`. No `_meta` is passed on, and the MCP server's own argument errors
  reach the caller as it words them. Of a call the door reads `name` and `arguments` alone: a `_meta` the call sends,
  of any type, is neither read nor relayed, so the MCP server gets the version's pin and the door's mark and nothing
  else.
- Any other method is 200 with the JSON-RPC error `-32601`, `Method not found: <method>`.

**The limit.** A person (the token's `sub`) may make `platform.tools.callsPerMinute` calls in any 60 seconds, 30 by
default, through one version's door, a window it shares with the person's calls to that version through its lending
entry ([Security, The lending entry's path](security.md#the-lending-entrys-path)); its airlock pods share the figure,
each admitting `max(1, ⌊figure ÷ pods⌋)` ([Configuration](configuration.md#the-pods-of-an-airlock)). A call refused for
it is not counted.

**What the door answers**, in the order it checks:

| Status | Answer | Line |
|---|---|---|
| 401 | No token, a forged or expired one, one for another audience: the `WWW-Authenticate` header of the chat | none |
| 405, 415, 413 | The method, a body that is not `application/json`, one over 65,536 bytes: problem documents | none |
| 400 | A body that is not JSON: `-32700` `Parse error`. Not one request object with `"jsonrpc": "2.0"` and a string `method`, a batch included: `-32600` `Invalid Request`. A `tools/call` whose `params` is no object with a string `name` of MCP's grammar and an absent or object `arguments`, or whose `arguments` nest deeper than 497 levels: `-32602` `Invalid params`. An unsupported `MCP-Protocol-Version`: `-32600` `Unsupported protocol version: <value>`. The `id` is `null` | none |
| 503 | `audit unavailable`: the audit buffer is full | none |
| 404 | The version is not this pod's, or its airlock names no tool callers: a problem document | none |
| 503 | `audit unavailable`: the person's audit key cannot be had | none |
| 403 | `forbidden`, the chat's problem document: a person with no role the space or the airlock lists, a client that is not among the tool callers (or, for a machine client, not in both lists), or, of a draft, a person who is not one of its testers. The handshake is refused too: it is the first request | one `refusal` line, `role`, `client` or `tester` |
| 200 | `-32601` `Method not found: <method>` | none |
| 200 | `-32603`, the pod's sentence: the version's tools could not be listed because the MCP server rejected the listing, or could not be reached, which is what any other failure of the listing is told as | none |
| 200 | `-32602` `Unknown tool: <name>`: a name of MCP's grammar the version does not list | one `refusal` line, `tool` |
| 200 | `-32000` `Tool call limit reached: <figure> calls per minute`, the install's figure | one `refusal` line, `limit` |

A `tools/call` whose `name` is outside MCP's grammar is 400 `-32602` `Invalid params` before admission and leaves no
line; a name within it that the version does not list is the `Unknown tool` refusal, with its line. A call whose
`arguments` nest deeper than 497 levels of objects and lists, the arguments themselves the first, is 400 `-32602`
`Invalid params` before admission too, with no line and nothing relayed or counted: its `tool_call` line holds them
three levels below the line's own, and a line nests at most 500 levels, so the call would go out with no record.
Anything else that fails once a request is admitted is a bug: 500 with a problem document and no line, the failure
logged by its type alone, never its message. The errors the door writes itself are the same in both runtimes, down
to their words, and pinned by [`conformance/cases/door/door.json`](../conformance/README.md).

**Audit.** A call the door relays leaves one `tool_call` line, whether the tool answered or failed; a request it
refuses after admission begins (a 403, a call to an unlisted tool, a call past the limit) leaves one `refusal` line ([Security, Audit trail](security.md#audit-trail)).
Both are sealed or clear as the install's exchanges are, the call's entry carries its `rules` and `obligations_hash` as
an exchange's does, and an auditor, or a developer of the space, requests an opening of either as of any line
([The openings endpoints](#the-openings-endpoints)). The calls count
in `aisolate_door_calls_total` and the door request's span is named `door <space>/<airlock>`
([Observability](observability.md)).

**Where the runtimes differ**, at the edges that concern neither admission nor the audit trail:

- a plain `OPTIONS` on the door's path with a valid token (not a CORS preflight, which the Python pod's CORS
  middleware answers) is answered by Spring itself in the Java pod and falls to the Python pod's catch-all 404; without
  a token both pods answer 401;
- an empty `AISOLATE_TOOLS_CALLS_PER_MINUTE` or `AISOLATE_TOOLS_PODS` is the default in Python; in Java, Spring cannot
  bind an empty value to the integer, so the pod does not start;
- a tool without a description is listed with `""` by Python; the Java SDK's `Tool` leaves a missing description out;
- the 403, 404, 500 and 503 problem documents carry the extra `type` and `instance` keys in the Python pod, as the
  chat's already do.

## The audit endpoints

The audit trail lives in the backend's database ([Audit](audit.md)). Its readers: `aisolate-admin` and
`aisolate-auditor`, every space's; a developer the events of the spaces they develop, the list filtered to them and
another space's event or chain 403. Any other token is 403, the approver's included: that role reads no audit line.
The auditor also requests openings, to read a person's text, and a developer for their own space
([The openings endpoints](#the-openings-endpoints)).

### `GET /v1/audit/text`

Whether this install seals its audit text ([Audit, A development install](audit.md#a-development-install)): `{"text":
"sealed"}`, or `{"text": "clear"}` in a development install. Anyone signed in to the operators' realm may ask; it
says nothing of any line. The AIsolate UI asks once per sign-in and shows the notice of a development install above
every page; a failed ask shows nothing.

### `GET /v1/audit/events`

The audit lines, newest first (in the order the backend received them), a page at a time. A line's `event` is
`exchange`, `refusal` or, for a call relayed at the door to an airlock's tools or at its lending entry, `tool_call`: the
third event, stored, chained and filtered as the others, with no `figures`, tokens or model.

| Parameter | |
|---|---|
| `space`, `airlock`, `version` | only that space's, airlock's or version's lines |
| `user` | only that user's (the token's e-mail, case ignored) |
| `outcome` | `answered`, `dont_know`, `refused` or `error` (a `tool_call` line is `answered` or `error`); of a gateway's answer line also `upstream_error`, `cut`, `aborted` and `timeout` (`answered` too) |
| `trace_id` | only the line of that exchange's trace (the chat answer's `trace_id`) |
| `q` | only lines whose space, airlock, version, user, client or trace id holds it, case ignored (the Audit page's search). The text is not searched: on a sealing install it is sealed |
| `from`, `to` | when the exchange began (`ts`), both included: a date in UTC (`2026-10-01`) or an instant (`2026-10-01T08:00:00Z`) |
| `key_id` | only the lines sealed with that key (`pk_` and 16 hex digits), which are one person's |
| `cursor` | the `next_cursor` of the page before |
| `limit` | 1 to 200, default 50 |
| `opening` | the id of one of the caller's openings: the lines it covers gain `opened`, as [Reading within an opening](#reading-within-an-opening) says |

```json
{
  "events": [
    {"id": 1042, "received_at": "2026-10-16T20:58:44.120Z", "ts": "2026-10-16T20:58:38.434Z",
     "event": "exchange", "space": "acme", "airlock": "hr", "version": "v1", "revision": "7b2280eab4b5",
     "trace_id": "4bf92f3577b34da6a3ce929d0e0e4736", "user": "eric@example.com", "client": "acme-chat",
     "outcome": "answered", "reason": null, "text": "sealed", "key_id": "pk_00000000000000a1",
     "figures": {"sourced": 1, "computed": 0, "unsourced": 0, "mismatch": 0},
     "input_tokens": 1840, "output_tokens": 212, "duration_ms": 6114}
  ],
  "next_cursor": "1041"
}
```

Each entry is the line's summary: the fields of the [audit line](security.md#audit-trail) of the same names,
`input_tokens` and `output_tokens` its `model`'s (`null` when the provider reported none, and for a refusal),
`figures` `null` when nothing was answered. `text` is `sealed`, or `clear` for a line stored before sealing existed or in a development install,
and `key_id` is the key a sealed line is sealed with, `null` on a clear one. The summary has no question: the text is
in the event, sealed (in clear on a line in clear), unless the read names an opening that covers the line, whose summary
carries `opened` with its `status` and its `question` alone. A gateway's line is listed too (`event` `gateway_request`
or `gateway_answer`, [Audit](audit.md#gateway-lines)): its summary has `model_id`, the gateway's id of the model
(`null` on every other line), `outcome` and `duration_ms` `null` on a request line, and `input_tokens` and
`output_tokens` from the answer line's `model`. A gateway call is two entries with one `trace_id`, which the Audit page
shows as a pair. `next_cursor` is `null` on the last page; a cursor is opaque. A
parameter that is not one of the above values is 400, and so is a `limit` outside 1 to 200 (`limit: 1 to 200`) or an `opening` that is no number (`opening: an opening's id`).

### `GET /v1/audit/events/{id}`

One line with all it recorded, and its link in the chain:

```json
{
  "id": 1042,
  "received_at": "2026-10-16T20:58:44.120Z",
  "prev_hash": "9c1d…64 hex digits",
  "hash": "e3b0…64 hex digits",
  "event": {"ts": "2026-10-16T20:58:38.434Z", "event": "exchange", "trace_id": "4bf92f3577b34da6a3ce929d0e0e4736",
            "space": "acme", "airlock": "hr", "version": "v1", "revision": "7b2280eab4b5",
            "user": "eric@example.com", "client": "acme-chat", "conversation": null, "text": "sealed",
            "outcome": "answered", "reason": null,
            "tools": [{"name": "read_my_records", "data_source": "hr", "rows": 1,
                       "rule_version": "v1.7b2280eab4b5", "rules": ["own-record"],
                       "obligations_hash": "e5a7…64 hex digits", "sql_hash": "3f9a1c0d2b7e", "rows_hash": "5c1e…",
                       "error": null}],
            "evidence": ["ev-1"], "verifiers": [{"name": "FigureVerifier", "verdict": "PASS"}],
            "figures": {"sourced": 1, "computed": 0, "unsourced": 0, "mismatch": 0},
            "model": {"provider": "ollama", "name": "qwen3.6:27b-q4_K_M", "calls": 2,
                      "input_tokens": 1840, "output_tokens": 212},
            "duration_ms": 6114,
            "sealed": {"v": 1, "key_id": "pk_00000000000000a1", "wrapped_key": "OG4Zp9yBIE7+e3cSoQ9nCbPs…",
                       "parts": {"question": {"n": "35q+d3wU6T1viZyd",
                                              "c": "trWS83i98+e5YvMmavU2begBdCbMWoDprPg6YHRz9Q6byOLO9Y+o0hxJ"},
                                 "answer": {"n": "Xvq7DTDjxGBAM7Cv",
                                            "c": "qoS5Ni5TS0JiZC3HP9fG8uaeBf5rgnOsyfgiWNQT6H78akgE2whegaOU/eWgW0w7WvI="},
                                 "grounding": {"n": "bF+S9w4NfoDpCtj/", "c": "rL2B5u78VXY3oWvR4vJCQwCm…"},
                                 "tools": [{"n": "wQjSk/LpP0FBuL6M",
                                            "c": "XqFLbvy2iCaOCOGAeI4PHzlEj0KzKMgqw/RVUccd+jB9sITXJxae9NJNXdQ="}]}}}
}
```

`event` is the audit line as the airlock pod sent it, as stored (a `tool_call` line's `tools` holds its one call, with
`rules` after `rule_version`, and its `sealed.parts` holds `tools` alone), every field described in [Security, Audit
trail](security.md#audit-trail) (the line above is a sealed one, `wrapped_key` and the grounding's ciphertext shortened
with `…`). A sealed line has no `question`, `answer` or `grounding` and no `args` in its tools: they are
in `sealed.parts`, ciphertext that opens only within an opening (`?opening=<id>`, [below](#reading-within-an-opening)). A line stored before sealing existed has no `text` and holds
its parts in clear, as does a development install's, whose `text` is `clear`. The `grounding` of such a line holds the answer's `segments`, `figures`, `tables` and
`quotes` in the shapes of [the chat endpoint](#the-chat-endpoint), less what the cells held: no `value`,
`subject`, `period` or `unit` anywhere in it (the rows stay with the data; `display` is what the user was
told), so the answer can be shown with where each figure came from; it is `null` for a refusal, an error, or a line that predates it. A tool's entry carries `rules`, the names of the
rules that matched the call, and `obligations_hash`, the fingerprint of the restrictions it applied, readable on a sealed
line too ([Security, Audit trail](security.md#audit-trail)). `hash` is
`sha256(prev_hash || canonical event)` in hex, `prev_hash` the hash of the airlock's line before it (64 zeros
for the airlock's first). 404 `unknown audit event`. `?opening=<id>` names an opening of the caller's, and a line it
covers gains `opened` beside `event`, which stays as stored.

### Reading within an opening

`opening=<id>` is taken by `GET /v1/audit/events`, `GET /v1/audit/events/{id}`, `GET /v1/audit/export` and
`GET /v1/audit/events/{id}/export`. The opening must be the caller's, approved and not ended. A line it covers (the
key id it names, a `ts` within its period, its space and its airlock when it names them) gains `opened`; any other
line has no `opened` and stays sealed:

```json
{"id": 1042, "received_at": "2026-10-16T20:58:44.120Z", "prev_hash": "9c1d…", "hash": "e3b0…",
 "event": {"…": "the line as stored"},
 "opened": {"status": "opened", "question": "Which contracts of Alice end in March?",
            "answer": "Two: …", "grounding": {"segments": ["…"]},
            "tools": [{"id": 3}]}}
```

`opened` holds only the parts the line has: a part the line lacks is absent, never `null` (a `tool_call` line's, and a
refusal's at the door, is `status` and `tools` alone). `tools` has one entry per tool call, in the line's order, each
the call's arguments (`null` for a call without any). On a gateway's lines the parts are `request`, on a
`gateway_request` line, the body as the caller sent it, a JSON object, and `answer`, on a `gateway_answer` line, the
assistant message as delivered, text and tool calls, also a JSON object (an airlock's `answer` is a string);
`question` is absent and `tools` is `[]`. A covered line that does not open carries `{"status": "unreadable"}` alone,
never a part of its text. In the list, `opened` is `status` and `question` alone, and `status` alone for a line that
has no question: a `tool_call` line, a refusal at the door and a gateway's line; the read still records the gateway
lines it covers. `event` is the line as stored in every case, so its `hash` still verifies from what the reader
received. The refusals of a read, in the order the backend decides them:

| Status | When |
|---|---|
| 400 `opening: an opening's id` | `opening` is not a number |
| 403 `forbidden` | The caller's token carries no `sub`, or a blank one: no opening can be told to be theirs. Nothing is unwrapped and nothing recorded |
| 404 `unknown opening` | No such opening |
| 403 `not your opening` | The opening is another person's |
| 409 `the opening is <state>` | The opening is not approved as of now: `requested`, `denied`, `withdrawn`, `lapsed`, `closed` or `expired`; also when it is closed, or expires, while the read opens its lines: nothing is served, and an unwrap the read made is recorded alone |
| 503 `waiting for the key service` | The key service refused or did not answer: nothing is served and nothing recorded |
| 503 `the record cannot be written` | The read's events could not be written: nothing is served, the key is not kept, and nothing of the read is recorded, its unwrap included |

A caller whose role the endpoint refuses is told 403 whatever `opening` holds. Every read that serves a line within an opening goes on the
opening's record ([Audit, Openings](audit.md#openings)): an export is one read.

### `GET /v1/audit/export?format=&q=&from=&to=&space=&airlock=&key_id=&opening=`

Every line the list finds for `q`, `from`, `to`, `space`, `airlock` and `key_id` (the same parameters, the same access: a developer
gets their spaces' lines, another space's 403), every page of it, as one file to download
(`Content-Disposition: attachment`, named for the day in UTC). `format` is required:

| `format` | |
|---|---|
| `pdf` | `aisolate-audit-2026-10-19.pdf`: a plain report to read. A sealed line prints `Text sealed` where a line in clear (stored before sealing, or a development install's) prints its question and answer; within an opening its heading has an `Opening <id>` line, a line it covers prints its Question, its Answer and its Tools with their arguments, and a covered line that cannot be opened prints `Text cannot be opened` |
| `json` | `aisolate-audit-2026-10-19.json`: `{"events": [...]}`, newest first, each entry what `GET /v1/audit/events/{id}` gives: `id`, `received_at`, `prev_hash`, `hash` and `event`, the line as stored, sealed text and all, and `opened` beside it for a line the opening covers |
| `xbrl` | `aisolate-audit-2026-10-19.xbrl`: the AIsolate Audit report ([Audit](audit.md#export)), one XBRL 2.1 instance in XML (xBRL-XML), its entity `AISOLATE_AUDIT_ENTITY` ([Configuration](configuration.md)); a sealed line has no Question and no Answer fact, but a line the opening opened has both (the Answer when answered) |

A gateway's lines are in the `json` file as stored and left out of the `pdf` and the `xbrl` report, since their taxonomy
and layout are made for exchanges and refusals ([Compliance](compliance.md)); a gateway's `refusal` line is the existing
event, so it stays in all three; the `pdf` and the `xbrl` report leave a gateway's lines out before any line is read.
Another `format` is 400 `format: pdf, json or xbrl`. `opening` is as [above](#reading-within-an-opening); the export is
one read, recorded before any file is built.

The `json` file is built in memory, and within an opening it is that one read, every covered line's text opened and
its record written before a byte is sent, so it is not sent a page at a time but bounded: when the lines it would hold
are stored in more than 128 MiB, it is 400 `the export holds more than 128 MiB of lines: narrow its period, space or
airlock`, measured before any line is read. A gateway's line can pass a megabyte.

### `GET /v1/audit/events/{id}/export?format=&opening=`

One event alone, in the same three formats, named for it: `aisolate-audit-event-15.pdf`, `.json` or `.xbrl`; the AIsolate UI's
**Export as** on the event's page. The access of `GET /v1/audit/events/{id}`; 404 `unknown audit event`, 400 for
another `format`. It takes `opening`, and no `key_id`: the event is one. A gateway's line exports as `json` alone:
`pdf` or `xbrl` is 400 `export a gateway line as JSON`, and the AIsolate UI offers no other format for it.

### `GET /v1/audit/verify?space=&airlock=`

Re-walks one airlock's chain, the lines of all its versions, oldest to newest, and says whether it is intact:

```json
{"space": "acme", "airlock": "hr", "status": "ok", "events": 1042, "first_id": 1, "last_id": 1042,
 "head": "e3b0…64 hex digits", "broken": null}
```

`status` is `ok` or `broken`; an airlock without lines is `ok` with `events` 0 and the ids and `head` `null`.
`broken` names the first line that fails: `altered`, its content (the line or a column read from it) no longer
gives its `hash`; `removed`, its `prev_hash` is not the hash of the line before it: a line between them is
gone, or the one before was rewritten with a new hash. The walk starts at the oldest line kept: lines past the retention are dropped a month at a time and
their successor anchors the chain ([Audit, Retention](audit.md#retention)). Both parameters are required (400).

### `GET /v1/audit/data-error?space=&airlock=&version=`

Whether the version's newest exchange that called a tool could read its data sources, from its audit line:

```json
{"data_error": {"data_source": "hr", "error": "login_refused", "ts": "2026-10-18T10:43:02.117Z"}}
```

`error` is the category the airlock recorded on the failed call: `login_refused` (the database refused the
login) or `unreachable` (it could not be reached); any other failure, a call that read its data, or no tool
call yet is `{"data_error": null}`. It is about the airlock's own data sources: a call to a tool of its own. A call to
a borrowed tool read the lending airlock's data source, which no setting of this airlock's owner fixes, so an exchange
whose calls were all borrowed neither names a data error nor clears the one a previous exchange left. The next exchange that reads the data clears it. The AIsolate UI shows it
on the version's page. All three parameters are required (400).

### `POST /v1/audit/events`

How an airlock pod hands over its audit lines; nothing else calls it. Served on the backend's ingest port
(8085), which only a version's pods reach (the backend's NetworkPolicy admits them alone, and theirs reaches no
other port of the backend); the API port answers it 404, and the ingest port answers nothing else but the
[key endpoint](#post-v1auditkeys), the [code fetch](#the-code-fetch) and [the conversation
endpoints](#the-conversation-endpoints).

```
POST /v1/audit/events
Authorization: Bearer <the version's ingest token>
Content-Type: application/json

{"ts": "2026-10-16T20:58:38.434Z", "event": "exchange", "space": "acme", "airlock": "hr", "version": "v1",
 "text": "sealed", …, "sealed": {"v": 1, "key_id": "pk_00000000000000a1", "wrapped_key": "…", "parts": {…}}}
```

201 `{"id": 1042}`; an exact repeat of a line already stored (a retry whose answer was lost) is 200 with the stored
line's `id`. No token is 401. A token that is not the ingest token of the version the line names (its `space`, `airlock`
and `version`) is 403: one version's pod cannot write another's lines. A body that is no audit line (no `ts`, `event`,
`space`, `airlock`, `version` or `outcome`, or an unknown `event` or `outcome`) is 400, and so, in either install, is a
line that says `"text": "sealed"` and still carries a `question`, `answer`, `grounding` or `request` or an `args` in a
tool, or whose `sealed` is no seal (`v` not 1, a `key_id` that is not `pk_` and 16 hex digits, no `wrapped_key`, `parts`
that are no object, or `parts.tools` not as long as `tools`), or a gateway's line whose seal is not of its kind: a
`gateway_request` without `parts.request`, or either line with a part that is not its own (`question` or `grounding`,
`answer` on a request line, `request` on an answer line). A `gateway_answer` may hold no `answer` part: nothing was
delivered. An install that seals takes no other line: one whose `text` is not `sealed` is 400 `text: sealed is
required`. A development install (`platform.audit.text: clear`) takes a clear line too: a line that says `"text":
"clear"` and holds no `sealed` is stored as it is, one that holds a `sealed` is 400 `sealed: not on a clear line`, and
one without `text` is 400 `text: sealed or clear is required`. A gateway's clear line holds its own text alone: a
`gateway_request` without its `request`, or with it `null`, is 400 `request: required on a gateway_request`, and either
line holding another kind's text (`question` or `grounding`, `answer` on a request line, `request` on an answer line)
is 400 `<field>: none on a gateway_request` or `… gateway_answer`; an answer line's `answer` is `null` when nothing was
delivered. The 400 names the field, never a value. A name that holds
a slash is no version's, so it is 403 whatever the token. The token is no user's: this, the key endpoint, the code
fetch and the conversations' append take no person's token; the conversations' open and history requests take one
([Security, Audit trail](security.md#audit-trail)).

### `POST /v1/audit/keys`

How an airlock pod gets the public key of the person who asked, to seal the text of their audit lines
([Security, Sealed text](security.md#sealed-text)); nothing else calls it. Served on the ingest port (8085) beside
the ingest, with the same version's ingest token; the API port answers it 404. The pod asks at admission for the
token's `sub`, and the backend makes the person's key the first time anyone asks.

```
POST /v1/audit/keys
Authorization: Bearer <the version's ingest token>
Content-Type: application/json

{"space": "acme", "airlock": "hr", "version": "v1", "subject": "<the token's sub>"}
```

200 `{"key_id": "pk_00000000000000a1", "public_key": "MIIB…", "algorithm": "RSA-OAEP-256"}`: `public_key` is the key's
DER SubjectPublicKeyInfo in standard base64 with its padding, an RSA key of 3,072 bits with the public exponent 65537,
and `algorithm` how the pod wraps a line's key with it. A pod refuses any other algorithm and any other key, and a key
written otherwise (without its padding, in the URL-safe alphabet or broken into lines). A body sent without
`Content-Type: application/json` is 415 before any of these. The statuses, in the order the backend decides them:

| Status | When |
|---|---|
| 401 | No token |
| 400 | A body that is no request: larger than 4 KiB, not a JSON object, or a `space`, `airlock`, `version` or `subject` that is not a non-blank string |
| 403 | A token that is not the ingest token of the version the body names; a name that holds a slash is no version's |
| 400 | A `subject` no key can be for |
| 200 | The person has a key: it is answered whatever the limit and the key service say, and so is a key the present master key did not wrap, with a WARN in the backend's log naming the key ([Person keys](security.md#person-keys)) |
| 429 | The person has no key and the airlock made its new keys of the last minute: `platform.audit.keys.newPerMinute`, default 60, [Configuration](configuration.md) |
| 503 | The key service cannot make a key now |
| 200 | The person had no key and one was made |

The limit is per airlock, over all its versions, counts the attempts to make a key (a person who has one is never counted) and is kept in memory, so each
backend replica counts its own. A creation the key service refuses (503) counts against the minute, and pods that ask
at once for one new person each count one. Nothing in a refusal quotes the subject, the token or a key. A pod does
not ask for a name UTF-8 cannot encode (an unpaired surrogate), which written as `?` could name another person, and
treats it as it treats every answer but a usable 200: with `platform.audit.failClosed` on, the default, the request is refused with 503 `audit unavailable`, or with
it off the exchange is answered and its line dropped ([Audit](audit.md#how-a-line-reaches-the-backend)).

## The openings endpoints

An opening is a request to read one person's audit text for a period, its decision and the window in which it can be
read ([Audit, Openings](audit.md#openings)). The auditor (`aisolate-auditor`), for any space, and a developer of a space,
for that space, request, withdraw and close; a holder
of `aisolate-audit-approver` approves and denies; the admin, the auditor and the approver read the openings and their
record, and a developer who is none of them their own requests and the events of their own. The admin requests nothing, even for a
space whose list names them. A person who holds the auditor's role requests as an auditor (`requester_role` `auditor`), else as a developer
(`developer`). The developer's list is read as of each call: a developer taken off every space's list is 403 on every openings endpoint
and reads no line either. A caller the role refuses is 403, whatever they sent: each parameter and body is read after the role. Every answer gives an
opening's state as of now. A step that needs an opening's own requester (`withdraw`, `close`) is 403 `not your
opening` for another person, and `approve` and `deny` are 403 `an approver never decides their own request`.
An opening is its requester's by the operators' token's `sub`, and an approver is told from the requester by it: a
token that carries none, or a blank one, is 403 `forbidden` on a request, on each step, on `view=mine` and
`view=waiting`, and on a read within an opening ([above](#reading-within-an-opening)), before the opening is looked at
and before anything is written. Each section below says where that refusal falls among the others.

An opening is:

```json
{"id": 12, "key_id": "pk_00000000000000a1", "subject": "7d1c…", "user": "alice@example.com", "client": "acme-chat",
 "from": "2026-10-01", "to": "2026-10-07", "space": "acme", "airlock": "hr", "reason": "complaint 4411",
 "requester": "auditor@example.com", "requester_role": "auditor", "state": "approved",
 "requested_at": "2026-10-20T09:00:01.120Z", "decided_by": "approver@example.com",
 "decided_at": "2026-10-20T09:14:30.004Z", "note": null, "expires_at": "2026-10-20T17:14:30.004Z",
 "ended_at": null, "mine": true}
```

`subject` is the person's `sub` in the key directory (`null` without a row), `user` and `client` those of the newest
line under the key when the request was made, `space` and `airlock` `null` for no scope, `decided_by`, `decided_at` and `note`
`null` until decided (`decided_by` stays `null` for an approval that `approvals: 1` made at once), `expires_at` `null` until approved, `ended_at` set
when it ended, and `mine` whether the caller requested it.

### `POST /v1/audit/openings`

```
{"key_id": "pk_00000000000000a1", "from": "2026-10-01", "to": "2026-10-07", "space": "acme", "airlock": "hr",
 "reason": "complaint 4411"}
```

`space` and `airlock` are optional; an airlock only with its space. 201 with the opening, `requested`, or `approved` at once
when `platform.audit.openings.approvals` is 1. `key_id` is `pk_` and 16 hex digits and some audit line carries it. `from` and
`to` are dates (`yyyy-MM-dd`), UTC, both included; the period holds at most `platform.audit.openings.maxDays` days. `reason` is
required, at most 2,000 characters and without U+0000. The refusals, each in its order: 403 to a caller who is neither an auditor nor a developer of a space, and to an admin who is no auditor, even when a space lists them;
400 `invalid form` with an `errors` array naming each field (`body: a JSON object of key_id, from, to, space, airlock and reason`
for a body that is no object, `<field>: text, or null` for a field that is neither); 403 `forbidden` to a token without a `sub`;
400 `invalid form`, `key_id: pk_ and 16 hex digits, as a sealed line names the person's key`; for a developer, then 400 `invalid form`,
`space: required: a developer requests for one of their spaces` and 403 `not a developer of this space`; 404
`no audit line carries this key` (for a developer, looked for within the request's space, and its airlock when named, so it
tells them nothing of the person's lines elsewhere; the `user` and `client` the opening keeps come from that line); then 400 `invalid form` for the rest: `space: a space's id: …`, `airlock: only with its space`,
`airlock: an airlock's id: …`, `from: required, a date (2026-10-16)`, `to: not before from`,
`to: a period holds at most 31 days, from and to both counted, not 40`, `reason: required`, `reason: at most 2000 characters, not 2001`.

### `GET /v1/audit/openings?view=&state=&cursor=&limit=`

Openings newest first, a page at a time: `{"openings": […], "next_cursor": "11"}`, `next_cursor` `null` on the last page.

| Parameter | |
|---|---|
| `view` | `mine` (the caller's requests), `waiting` (the requests awaiting a decision that are not the caller's, which they could decide) or `all`, the default; a developer who is none of the openings' readers lists `mine` alone, and the other two are 403 `forbidden` to them |
| `state` | only the openings in that state as of now |
| `cursor` | the `next_cursor` of the page before |
| `limit` | 1 to 200, default 50 |

Another `view` is 400 `view: mine, waiting or all`; then `mine` and `waiting` are 403 `forbidden` to a token without a `sub`;
then another `state` is 400 `state:` followed by the seven; a `cursor` that is not a number
400 `cursor: not one this API gave`; a `limit` that is not a number from 1 to 200 400 `limit: 1 to 200`.

### `GET /v1/audit/openings/{id}`

One opening. 404 `unknown opening`; 403 `not your opening` to a developer for another's. An `id` that is no number is 400 `id: an opening's id`, or 403 to a caller who may not read openings.

### `POST /v1/audit/openings/{id}/approve`, `/deny`

`{"note": "…"}`: the note is optional on `approve` and required on `deny`, at most 2,000 characters and without U+0000 (400
`invalid form`, `note: required`). 200 with the opening, `approved` with `expires_at` `platform.audit.openings.hours` from now, or `denied`.
The statuses: 403 to a caller without the approver's role, then, in this order, 400 `id: an opening's id` and the note's 400 `invalid form`, 403 `forbidden` to a token without a `sub`, 404 `unknown opening`, 403 `an approver never
decides their own request`, 409 `the opening is <state>` for any opening but a request as of now (one whose time ran out is ended as
`lapsed` first).

### `POST /v1/audit/openings/{id}/withdraw`, `/close`

No body. `withdraw` takes back a request before a decision, `close` ends an approved opening early; 200 with the opening, `withdrawn` or
`closed`. The statuses: 403 to a caller who is neither an auditor nor a developer of a space, and to an admin who is no auditor, even when a space lists them, then 400 `id: an opening's id`, 403 `forbidden` to a token without a `sub`, 404 `unknown opening`, 403 `not your opening` for another person's,
409 `the opening is <state>` for a `withdraw` of anything but a request and a `close` of anything but an approved opening, as of now.

### `GET /v1/audit/openings/events?opening=&before=`

The record, newest first, 500 at most:

```json
{"events": [{"id": 31, "at": "2026-10-20T09:14:30.004211Z", "prev_hash": "5c1e…", "hash": "a07f…",
             "event": {"actor": "approver@example.com", "at": "2026-10-20T09:14:30.004211Z",
                       "event": "approved", "note": null, "opening": 12}}],
 "next_cursor": null}
```

`next_cursor` is `null` unless the page is full (500 events). `event` is the body in canonical form, keys sorted. `opening` limits it to one opening's events (404 `unknown opening`; 403 `not your opening` to a developer for another's, and for a developer `opening` is required: without it 403 `forbidden`), `before` is the `next_cursor` of the page before. `event` is the stored body, which
`hash` covers; the events and their fields are those of [Audit, Openings](audit.md#openings). A parameter that is no number is 400, `opening: an opening's id`
or `before: not one this API gave`.

### `GET /v1/audit/openings/verify`

For the openings' readers alone (403 `forbidden` to a developer). Walks the record's chain again, as `GET /v1/audit/verify` does an airlock's:

```json
{"status": "ok", "events": 31, "first_id": 1, "last_id": 31, "head": "a07f…64 hex digits", "broken": null}
```

`status` is `ok` or `broken`, and `broken` names the first event that fails: `altered` or `removed`.

## The conversation endpoints

How an airlock pod keeps a person's conversation at the backend. These calls are the pods' and no client's: a
client names a conversation in its chat request and reads its history at the airlock, and never calls them. Served on the backend's ingest port (8085)
alone, as [the audit endpoint](#post-v1auditevents) is; the API port answers them 404, and a request to the ingest
port that is none of its calls is 404. The open and the append are `POST`, with `Content-Type: application/json`, and answer
with `Cache-Control: no-store`. A body is read whatever its content type, and one over the limit is 400, as is one that is no JSON object (`not a JSON object`). The open's limit is 1 MiB
(`larger than 1 MiB`); the append's is 1 MiB and twice `maxAnswerBytes`, 1,572,864 bytes by default (`larger than <n> bytes`, `n` the limit). A history request has no body.

### `POST /v1/conversations/open`

```
POST /v1/conversations/open
Authorization: Bearer <the version's ingest token>
AIsolate-User-Token: <the person's token>
Content-Type: application/json

{"space": "hr-space", "airlock": "hr-contracts", "version": "v1", "conversation": "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10"}
```

`conversation` is left out when the request named none. 200:

```json
{"conversation": "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10",
 "questions": [{"text": "What is my notice period?", "at": "2026-12-03T10:15:30.123Z"}],
 "ticket": "<base64url>.<base64url>", "max_answer_bytes": 262144}
```

`conversation` is `default` when none was named. `questions` are the conversation's last 20, oldest first, each with
the instant its exchange began; recall is of questions, never of answers. A question stored under a memory key since replaced, or one that
does not open, is left out of them and counted. `ticket` is what the append comes back with: valid for 30 minutes,
it names the version, the person and the conversation, and the pod never reads it. `max_answer_bytes` is the largest answer document the backend keeps, `AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES` ([Configuration](configuration.md#backend)): the pod sends no answer above it. An open's answer without it, or with anything but a whole number from 0 to 2147483647, is not the contract's, and the pod goes on with an empty conversation and appends nothing, as it does when the open gives no ticket. The person's token is the only
one of its kind that any ingest call takes ([Security, Conversations](security.md#conversations)); it is
checked against the users' identity provider (RS256, audience `aisolate`). The first check to fail answers:

| Order | Check | Status, `detail` |
|---|---|---|
| 1 | A bearer token is there | 401 `an ingest token is required` |
| 2 | The body names a `space`, an `airlock` and a `version`, and a `conversation` that is null or matches the id's rule | 400, the field's name |
| 3 | The token is that version's ingest token | 403 `forbidden` |
| 4 | The airlock is in that space and keeps conversations, by the backend's own row; one that does not exist answers as one that keeps none | 409 `the airlock keeps no conversations` |
| 5 | The person's token | 401 `user token refused`; 503 `identity provider unavailable` when the users' keys cannot be fetched within 3 seconds |
| 6 | The person's memory key, made on their first conversation | 503 `key service unavailable` |

### `POST /v1/conversations/exchanges`

```
POST /v1/conversations/exchanges
Authorization: Bearer <the version's ingest token>
Content-Type: application/json

{"ticket": "<the open's ticket>", "at": "2026-12-03T10:15:30.123Z", "trace_id": "0af7651916cd43dd8448eb211c80319c",
 "question": "And last year?", "answer": "{\"answer\":\"Two months.\",\"dont_know\":false,…}"}
```

No person's token: the ticket says whose conversation it is. `at` is the instant the exchange began, the audit line's
`ts`; `trace_id` is the audit line's, JSON `null` or 32 lowercase hexadecimal characters. `answer` is the exchange's answer document as text, the JSON a caller asking for JSON receives, byte for byte as the pod wrote it, or `null` when the pod sent none: its UTF-8 is longer than the open's `max_answer_bytes`, or it could not be written. 201 `{"position": 2}`, the
exchange's place in its conversation (the first is 1), the first time; 200 with the same position for a ticket that
had stored it already, as a retry whose answer was lost. Keys the body holds that are not these are ignored. The
first check to fail answers, a body that is no JSON object being 400 after the first:

| Order | Check | Status, `detail` |
|---|---|---|
| 1 | A bearer token is there | 401 `an ingest token is required` |
| 2 | The ticket is well formed and at most 4,096 characters, signed by this install and not expired | 403 `ticket refused` |
| 3 | The token is the ticket's version's ingest token | 403 `forbidden` |
| 4 | `at` is an instant of a four-digit year; `question` is not blank and at most 16,384 bytes of UTF-8; `trace_id` is null or 32 lowercase hexadecimal characters; `answer` is absent, `null` or a string of well-formed text that is a JSON object | 400, the field's name |
| 5 | The airlock still keeps conversations | 409 `the airlock keeps no conversations` |
| 6 | The ticket has stored its exchange already | 200, its position; nothing more is done |
| 7 | The person's memory key | 503 `key service unavailable` |

The question and the answer are stored sealed under the person's memory key ([Security, Conversations](security.md#conversations)).
An answer longer than `AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES` bytes of UTF-8 is stored as none, with its question, and the append is not refused for it: the backend checks the size again, since the developer's code shares the pod. The append reads at most 1 MiB and twice that limit of body.
A conversation keeps its last 200 exchanges, and a person's 500 most recently used conversations in an airlock
([Configuration](configuration.md#backend)).

### The history requests

A person's history, asked for by their airlock's pod on their behalf, on the same port, with the version's ingest token as
`Authorization: Bearer` and the person's token as `AIsolate-User-Token`, and no body. The person is the token's `sub`:
the backend serves the rows of that `sub` in that airlock and no others. The requests carry `?version=<v>`, the version
the ingest token belongs to, then `limit` and `cursor` when given:

```
GET    /v1/conversations/{space}/{airlock}?version=v1[&limit=][&cursor=]
GET    /v1/conversations/{space}/{airlock}/{id}?version=v1[&limit=][&cursor=]
DELETE /v1/conversations/{space}/{airlock}/{id}?version=v1
DELETE /v1/conversations/{space}/{airlock}?version=v1
```

The first check to fail answers:

| Order | Check | Status, `detail` |
|---|---|---|
| 1 | A bearer token is there | 401 `an ingest token is required` |
| 2 | `version` is a name; `limit` is 1 to 100; `cursor` is one the backend gave; the path's `id` is `default` or a conversation id | 400, the parameter's name |
| 3 | The token is that version's ingest token | 403 `forbidden` |
| 4 | The airlock is in that space and keeps conversations | 409 `the airlock keeps no conversations` |
| 5 | The person's token | 401 `user token refused`; 503 `identity provider unavailable` |
| 6 | To read or delete one: the person has a conversation by that id in that airlock | 404 `no such conversation` |
| 7 | To list or read, when the page holds text to open: the person's memory key | 503 `key service unavailable` |

The list, newest first, 50 conversations a page unless `limit` says otherwise, 100 at most:

```json
{"conversations": [
   {"id": "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10", "title": "What is my notice period?",
    "created_at": "2026-12-03T10:15:31.002Z", "last_exchange_at": "2026-12-03T10:16:05.441Z", "exchanges": 2}],
 "next_cursor": null}
```

`title` is the first 80 characters of the oldest kept question, `null` when that question does not open. A conversation
that gets an exchange between two pages moves to the top: a page never repeats a conversation that did not move, and
never skips one that did not move. One conversation, oldest exchange first; `answer` is the stored document itself,
embedded:

```json
{"id": "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10",
 "exchanges": [
   {"position": 1, "at": "2026-12-03T10:15:30.123Z", "version": "v1", "trace_id": "0af7651916cd43dd8448eb211c80319c",
    "unreadable": false, "question": "What is my notice period?", "answer": {"answer": "Three months.", "dont_know": false}},
   {"position": 2, "at": "2026-12-03T10:16:02Z", "version": "v2", "trace_id": null,
    "unreadable": true, "question": null, "answer": null}],
 "next_cursor": null}
```

Every key is always there, `null` when it has nothing: an exchange is `unreadable` when its question or its answer
does not open (a memory key replaced since, for one, or one that no longer opens, which the person's next question replaces
and a history request never does), and then `question` and `answer` are `null`; `answer` is `null`
too when it was not kept. `next_cursor` is `null` on the last page, and opaque to a client. A delete of one answers 204,
or 404 when the person has none by that id; a delete of all answers 204, whether there were any or not, and writes no
`conversation_events` row, which records an admin's erasures alone. Every answer carries `Cache-Control: no-store`.

A history request writes no audit line, asks for no audit key and does not wait on the audit buffer: the audit line
records exchanges, and a person's reading of their own history is not one ([Security, Conversations](security.md#conversations)).

## The person's conversations

The airlock pod, not the backend, answers a person for their history, on the version's path beside its chat endpoint. `<v>` is
`/v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}`. A client calls them with the person's token, as it calls the chat
endpoint; the person is the token's `sub`, no parameter names another person, and a person the
airlock no longer admits reads and deletes nothing.

| Request | Does | Success |
|---|---|---|
| `GET <v>/conversations?limit=&cursor=` | The person's conversations in this airlock, newest first | 200, the list |
| `GET <v>/conversations/{id}?limit=&cursor=` | One conversation's exchanges, oldest first | 200, the read |
| `DELETE <v>/conversations/{id}` | Removes that conversation | 204 |
| `DELETE <v>/conversations` | Removes all of the person's conversations in this airlock | 204 |

`{id}` is `default` or a conversation id (`[A-Za-z0-9_-]{8,64}`). `limit` is a whole number from 1 to 100, 50 when left out; `cursor` is the `next_cursor` of the page before, which a client never builds. A read's page holds up to `limit` exchanges, each answer up to the install's `AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES` (262,144 bytes by default), so its answers alone can reach `limit` times that: 12.5 MiB for 50 exchanges at the default, 25 MiB for 100. A client that wants smaller pages asks a smaller `limit`. The documents are the backend's, in [The history requests](#the-history-requests), relayed byte for byte with `Content-Type: application/json`. The first check to fail answers:

| Order | Check | Status, `detail` |
|---|---|---|
| 1 | A valid token | 401 |
| 2 | `limit` and `cursor` are well formed | 400 `limit`, `cursor` |
| 3 | The version is this pod's, in that space, and no gateway: a gateway keeps no conversations | 404 |
| 4 | Admission: the roles, callers and clients, and a draft's testers, as a question is admitted | 403 |
| 5 | The pod's airlock keeps conversations, and the pod has the backend's URL: a headless install has none | 404 |
| 6 | For the two requests that name one: the id is `default` or a conversation id; any other is no conversation of the person's | 404 |
| 7 | The backend answers | below |

The pod relays the backend's 200 and 204. Its 400 is 400 `cursor`; its 401 is 401; its 404 and 409 are 404; anything else, no answer within ten seconds (two to connect) or none at all is 503, and the pod logs `conversation history not served for <space>/<airlock>: <the backend's status, or the exception's class>` ([Observability](observability.md#metrics)). The pod makes one attempt. Every answer, refusals included, carries `Cache-Control: no-store`, and the browser preflight for `DELETE` succeeds on both runtimes.

No handler runs and the model is not asked. A history request writes no audit line and asks for no audit key, so it does not wait on the audit buffer, and the person's own reading of their history is not an event the trail records. Admission is the question's, for the roles, callers, clients and testers; a draft's history is its airlock's, read through the draft's own path by its testers.

## The trace endpoints

What the AIsolate UI's **Monitoring > Tracing** reads ([Observability](observability.md#in-the-aisolate-ui)). Both
are 404 `no trace store is connected` unless the backend has `AISOLATE_TRACING_QUERY_URL`. Their readers:
`aisolate-admin`, every space's; a developer the traces of the spaces they develop. The auditor and anyone else
get 403: the audit pages are theirs.

### `GET /v1/traces`

Every line of the audit trail, newest first: the exchanges, the refusals and the `tool_call` lines of calls relayed at
the door or the lending entry, read as `GET /v1/audit/events` reads them, a page at a time. Parameters `space`,
`airlock`, `version`, `from`, `to`, `cursor` and `limit` as there; there is no `q` (the text is not searched: on a
sealing install it is sealed), and a request that sends one gets the unfiltered page. A developer naming another space's
`space` gets the 403 that names it.

```json
{
  "traces": [
    {"id": 1042, "ts": "2026-10-16T20:58:38.434Z", "event": "exchange", "space": "acme", "airlock": "hr",
     "version": "v1", "trace_id": "4bf92f3577b34da6a3ce929d0e0e4736", "user": "eric@example.com", "outcome": "answered",
     "reason": null, "model": "granite4.1:8b", "model_calls": 2, "tool_calls": 1,
     "input_tokens": 1840, "output_tokens": 212, "duration_ms": 6114}
  ],
  "next_cursor": "1041"
}
```

`id` is the audit line's; `model`, `model_calls` and `tool_calls` are its `model.name`, `model.calls` and the
number of its `tools` (`null` on a refusal).

A gateway call is one row, not two: its answer line stands for it, with `event` `gateway_answer`, the gateway's model
as `model`, and `status`, the HTTP status the caller got. When no answer line is stored (the pod stopped mid-call, or
the call has not ended) the row is its request line with `outcome` `no_answer`, and so it is when the answer line falls
after `to`, which the list does not take. Each row is read from its line without the sealed part.

### `GET /v1/traces/{trace_id}`

One exchange: its audit line, and its spans as the trace store holds them, as a tree of steps.

```json
{
  "trace_id": "4bf92f3577b34da6a3ce929d0e0e4736",
  "event_id": 1042,
  "event": {"ts": "2026-10-16T20:58:38.434Z", "event": "exchange", "text": "sealed", …, "sealed": {…}},
  "spans_status": "held",
  "steps": [
    {"id": "ca37c9288923845c", "name": "http post /v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/chat",
     "kind": "http", "service": "aisolate-airlock", "start_us": 0, "duration_us": 8565120,
     "error": false, "error_type": null, "attributes": {"http.response.status_code": 200, …},
     "children": [{"name": "exchange acme/hr/v1", "kind": "exchange", …, "children": […]}]}
  ]
}
```

For a gateway call `event` is the request line and `answer_event` (with `answer_event_id`) the answer line, `null` when
none is stored; the trace page shows them side by side. A call whose request line is not stored (with
`platform.audit.failClosed` off, a line the buffer did not keep) has its answer line as `event` and `answer_event`
`null`: the trace page shows that line as the answer, with **No request recorded**. `event` is the audit line as
`GET /v1/audit/events/{id}` gives it. For a line in clear (stored before sealing, or a development install's) the
question, the answer and the arguments come from it, never from a span ([What never goes into a
span](observability.md#what-never-goes-into-a-span)); a call's rows or passages, and a connector's tool server, come
from the call's span or, when the span lacks them, from the line, and whether a connector's answer was cut from the line
alone ([A connector's calls](observability.md#a-connectors-calls)). `spans_status` is `held`; `gone` when nothing is
left to show, because the store no longer holds the trace (Jaeger keeps traces for a while only) or holds no span of it
that the caller may be shown, the two looking alike; or `unavailable` when the store did not answer. A trace that holds
more than 2,000 spans, whose answer from the store passes 8 MiB, or whose tree of the spans the caller is shown is
deeper than 200 levels is answered `gone`, never cut short; an exchange has tens of spans, a few levels deep.

An exchange of an airlock that borrows tools joins the lending pod's spans to its trace, and the two airlocks may be in
two spaces. The page reads at most 8 audit lines of the trace among the spaces the caller reads, and shows the
exchange's line, else the gateway request's, else the newest, which for a developer of the lending space alone is its
newest lent call's. Each team is shown the spans of its own spaces and nothing of the others'. A span's space is its own
`aisolate.space`; else, when its process names its instance (`service.instance.id`), the space of the tagged spans of
that process that first meet it from below, walking down only through untagged spans of the same process; else, when
its process names its instance, its parent's. A span whose tagged descendants of its process disagree, and an untagged
span with no process, or whose process names no instance, in a trace of more than one space, are shown only to a reader
of every space in the trace. A kept span whose parent was dropped is a root
([Observability](observability.md#a-borrowing-exchange)). `steps` is `null` unless `held`.

A step is a span: `kind` one of `exchange`, `door`, `lending` (a lent call at the lending airlock's pod), `borrowed`
(the borrowing exchange's lists of its lending airlocks' tools), `admission`, `handler`, `verifier`, `embedding`,
`model`, `tool`, `mcp`, `query`, `sql`, `http` or `other`, read from its name and attributes
([Observability](observability.md#what-one-trace-shows)); `start_us` microseconds after the trace's first span,
`duration_us` its own; `error` when its status is ERROR, `error_type` the exception's class. `attributes` are the
span's, without the space, airlock and version every span repeats, the exporter's bookkeeping, a status description or
an exception attribute. Children are ordered by start; a span whose parent the trace lacks is a root. A trace id that no
line of the caller's spaces names, or that is not 32 hex digits, is 404 `unknown trace`.

## The metrics endpoint

`GET /v1/metrics?space=&airlock=&version=&period=` is what **Monitoring > Metrics** reads: the five panels of the chart's
example dashboard, from Prometheus in the cluster (`AISOLATE_METRICS_QUERY_URL`; 404 `no metrics store is
connected` without one). The backend runs its own fixed queries; nothing a caller sends becomes a query but a
space or an airlock id or a version name, each checked against its name rule first (400 `space: not an id`);
`version` narrows the series to one version of the airlock, the series themselves stay per space and airlock. Every query carries a
`space` matcher for a developer, their spaces alone (a developer naming another space gets the 403 that names it),
and none for the admin; the series need the `space` label the scraper copies from the pod
([Observability, Metrics](observability.md#metrics)). `period` is `10m`, `1h`, `24h` (the default), `7d` or `30d`; 502 `the
metrics store did not answer` when Prometheus fails.

```json
{
  "from": "2026-10-18T10:42:00Z", "to": "2026-10-19T10:42:00Z", "step_seconds": 720,
  "exchanges_per_minute": [{"space": "acme", "airlock": "hr", "points": [[1792399400, 0.5], [1792400120, 1.5]]}],
  "tokens_per_minute": [{"space": "acme", "airlock": "hr", "points": [[1792399400, 9210.4]]}],
  "p95_duration_seconds": [{"space": "acme", "airlock": "hr", "points": [[1792399400, 8.2]]}],
  "refusals": [{"space": "acme", "airlock": "hr", "name": "user", "count": 7}],
  "tool_calls": [{"space": "acme", "airlock": "hr", "name": "read_records", "count": 214}]
}
```

## The code fetch

`GET /v1/code/{space}/{airlock}/{version}/{digest}`, on the backend's ingest port 8085 alone (the API port answers
404, and no Ingress routes to it): how a version's two pods get its artifact at start
([The code](configuration.md#the-code)). `Authorization: Bearer <code token>`, the token the controller renders
into the version's Secret, so it
admits that version's code alone and no audit line. `{digest}` is the `sha256:<hex>` of `spec.jar.digest`.

- 200 `application/octet-stream` with `Content-Length`: the bytes, streamed from the database a chunk at a time;
  the pod checks their sha256 itself and refuses to start on a mismatch;
- 401 without a token, 403 for a token not this version's code token (another version's, the ingest token, a
  user's), 404 when the version holds other code than `{digest}` or none.

## Errors

Errors are RFC 9457 problem documents.

| Status | When |
|---|---|
| 400 | An invalid form, with field errors; a blank or too long message; a conversation id that breaks its rule; a deploy the backend refuses, with the reasons; a building form that breaks a rule, each field named; an approval without `If-Match`; a conversation call whose body or field is refused, naming the field; an erasure of conversations whose `subject`, `space` or `airlock` is refused, naming it |
| 401 | No token, a forged or expired one, or one for another audience, with `WWW-Authenticate: Bearer resource_metadata=…`, at the door to an airlock's tools too. On the ingest port's conversation calls: no ingest token, or a person's token the open or a history request refuses. At an airlock pod, the history endpoints answer a request without a valid token 401 as the chat endpoint does |
| 403 | `forbidden`; on the openings, `not your opening` and `an approver never decides their own request`, and `forbidden` to an operators' token without a `sub` ([The openings endpoints](#the-openings-endpoints)). At an airlock pod: a user neither its space nor its airlock lists, a calling client it does not admit (at the door, one its `toolCallers` do not name), or, of a draft, a person who is not one of its testers; the reason (`role`, `client` or `tester`) goes to the pod's log ([The gates](security.md#the-gates)). At the backend: a token without the UI roles; a building route for a caller who is no builder, developer or admin of the space (`You are not a builder of space …`); a reveal's refusals add a `reason` property (`wrong_client`, `no_auth_time`, `stale_login`) ([reveal](#post-v1credentialssecretrefreveal)). On the ingest port's conversation calls: an ingest token that is not the version's, or `ticket refused` |
| 404 | `unknown airlock`, `unknown version`, `unknown space`, `unknown credential`, `unknown opening`, `no audit line carries this key` (a request for an opening); at a pod, any path but its own, and the door of a version whose airlock names no tool callers |
| 409 | On the openings, a step or a read on an opening that does not allow it: `the opening is <state>`. An open, an append or a history request, at the backend's ingest port, for an airlock that keeps no conversations (the pod answers its person 404). On the building routes: a step the version's state does not allow (`state: a stopped version cannot be saved`), a limit reached, a name that is taken, an approval of a request its builder saved since. A reveal's three refusals (`no_ciphertext`, `key_changed`, `unreadable`) ([reveal](#post-v1credentialssecretrefreveal)). A create whose id is taken, then one whose cluster name, `<space>`, `<space>-<airlock>` or `<space>-<airlock>-<version>`, another one has (a deploy's too) |
| 503 | A read within an opening: `waiting for the key service` or `the record cannot be written` ([Reading within an opening](#reading-within-an-opening)) |
| 500, 503 | The conversation calls' 503, the history endpoints' included (an airlock pod answers 503 when the backend gave no usable answer): the users' identity provider or the key service cannot serve. The JSON form of a chat exchange that could not finish, as the [chat endpoint](#the-chat-endpoint) says: 503 when the model server cannot be reached or the airlock's model has no endpoint, 500 otherwise; the stream puts the same sentence in an `error` frame. With `platform.audit.failClosed` on, the default, a 503 `audit unavailable` comes before either, as a refusal to start: the exchange's audit line cannot be kept (the buffer is full), or the asker's key cannot be had; with it off the exchange runs and its line is dropped ([Audit](audit.md#how-a-line-reaches-the-backend)) |

## The deploy call

`POST /spaces/{space}/deploy`, multipart:

| Part | Content |
|---|---|
| `jar` | The project as `aisolate build` built it: a Java project's `build/libs/<project>.jar` (its classes and `aisolate/rules/`), or a Python project's `build/aisolate/<package>.zip` ([The Python artifact](python-artifact.md)) |
| `language` | `python` for a Python project's zip; `java`, or no part, for a jar |
| `documents` | The project's `aisolate.yaml` as written: one `AirlockVersion` and at most its `Airlock` |
| `variables` | JSON `{NAME: value}` of the variables the file reads |

The backend reads the code first and refuses (400) code it cannot use:

- `jar: required`, `jar: not a jar file`, and, only when the operator set a limit (`AISOLATE_MAX_ARTIFACT_SIZE`, the
  chart's `platform.backend.maxArtifactSize`; none by default), `jar: larger than 500 MiB, the most this install takes`;
- code the MCP server would refuse to start with, in [its words](configuration.md#mcp-server): `jar: tool
  read_records is published twice`, `jar: plugin hr-tools declares entities but names no data source`,
  `jar: rule set hr.compensation: rule own-record names column ibna no plugin declares`.

The upload is written to disk as it arrives and stored in 1 MiB chunks, never held whole in memory. A Python zip is
read, never extracted or imported: its `aisolate-manifest.json` against
[its schema](python-artifact.schema.json), its rule files, then the same checks as a jar's, each error starting
`artifact: `.

Then the file. It refuses (400):

- anything but one `AirlockVersion` and at most one `Airlock` (a `Space`, a second `Airlock`, another kind):
  `aisolate.yaml: a project is one AirlockVersion and at most its Airlock; the Space is defined in the AIsolate
  UI`;
- an `Airlock` of another airlock, `aisolate.yaml: Airlock <name>: metadata.name must be the AirlockVersion's
  spec.airlock, hr-contracts`, or with a space, `aisolate.yaml: Airlock hr-contracts: spec.space is
  AISOLATE_SPACE's to set; leave it out`; then, in the loader's words, an unknown field or a value it refuses,
  among them a Bedrock model the airlock does not already hold with its keys, which are typed in the AIsolate UI
  alone (`aisolate.yaml: Airlock hr-contracts: spec.llms[0].secretRef is required: a Bedrock model's access keys
  are in its Secret, so it is defined on AIsolate, a space or an airlock`);
- `aisolate.yaml: AirlockVersion <name>: spec.airlock is required`; then, in the loader's words, a
  `spec.version` that breaks the [version name](documents.md#names-ids-and-revision) rule and
  `aisolate.yaml: AirlockVersion <name>: metadata.name must be hr-contracts-v1`;
- a `lending` on the `Airlock` that breaks a rule of the block, in the loader's words
  (`aisolate.yaml: Airlock hr-contracts: spec.lending.version is required`), or, once the version is saved, in these:
  `Airlock hr-contracts: lending.to[0].tools read_payroll is not a tool of version v2`, `lending.version v3 is no
  version of this airlock`, `…is a gateway: a gateway runs no tool and cannot lend`, `…is a draft: a draft answers its
  testers alone and cannot lend`, and, for a version that drops a lent tool, `tools: <t> is lent by this airlock's
  lending (lending.to[<i>]); take it out of the lending first` ([Documents](documents.md#an-airlocks-lending)). The
  version and the airlock are saved together or not at all;
- a borrowed tool of the version that is not lent to its airlock, or whose name the models cannot take, or past
  `platform.lending.maxAirlocks`, each in its sentence after `aisolate.yaml: AirlockVersion <name>: `, the one about a
  tool that is not lent the same for every reason: `aisolate.yaml: AirlockVersion workforce-cost-v1: spec.tools
  hr-contracts/read_contract_terms is not lent to this airlock` ([Documents](documents.md#a-deploys-refusals));
- an `access` or a `dataSources` on the version: who may ask and what the code reads are the airlock's, set on
  its `Airlock` or in the AIsolate UI; an `api_key` on a version's model, and a Bedrock model of the version's own,
  whose keys only a Secret holds: `aisolate.yaml: AirlockVersion <name>: llms[0].provider: a version's model takes no
  credential, and a Bedrock model needs its access keys; define it on its airlock`;
- a variable without a value, a URL that carries a credential, an LLM provider other than `ollama`, `openai` or
  `bedrock`, a Bedrock URL whose host names no AWS Region;
- a tool of its own (no `/`) the file lists and the code lacks: `aisolate.yaml: AirlockVersion <name>: spec.tools
  export_payslips is not a tool of this version's code`;
- a version without `spec.llm` or `spec.prompt`, in the loader's words; an `llm` that the file, the airlock, the
  space and the global LLMs do not define (`llm: no model named granite in this airlock's space or globally`);
  a name past Kubernetes' 63 characters (`version: it would run as …`);
- then, 409, a name a version of another airlock carries in full, or whose cluster name another one has.

An airlock the space does not have, with no `Airlock` in the file, is 404, `Airlock hr-contracts is not in space
hr-space: add its Airlock document to aisolate.yaml, or create it in the AIsolate UI`; an airlock id another space
holds is 409, `An airlock with the id hr-contracts already exists in space other.`; an unknown space is 404. Otherwise,
in one transaction, the file's `Airlock` creates the airlock, or saves each field it writes over the stored one (a field
it leaves out keeps what the AIsolate UI set, and a file with `lending` replaces the block whole, `lending: {to: []}`
withdrawing every entry; nothing different, nothing saved; without the document the airlock stays as it is), and a new
`spec.version` creates the version and an existing one, created in the AIsolate UI or by an earlier deploy, is updated
in place with the new code, stages, prompt, main LLM and LLMs of the project and a new revision; its description becomes
the project's `spec.description`, blank when the project has none, whatever the AIsolate UI saved; each data source's
credentials become a Secret; a model the `Airlock` lists keeps the keys the AIsolate UI gave the airlock's model of its
id while its provider and its URL stay (`Airlock hr-contracts: llms[0].access_key_id: required again with a new url`
otherwise); the space is applied. Nothing is deleted: a project that names another version adds one beside the first.

The response carries `airlock: {id, name, created}`, `version: {version, created, revision, endpoint}`,
`jar: {digest, tools, handlers}`, `warnings`, `notices` and `cluster: {applied, problem}`. A warning names what the code
and the file leave unused. A notice says, for each Bedrock model the version sees (its airlock's, its space's and the
install's, by id), where Bedrock processes its requests, as far as its model id tells: `model nova:
eu.amazon.nova-micro-v1:0 is a geography profile: requests are processed in one of the Regions of its geography,
eu.`. A notice also says, when the version lists memory handlers and its airlock keeps no conversations, that they
will remember nothing: `conversationMemory: Airlock hr-contracts keeps no conversations (spec.conversations.keep), so
SessionMemory will remember nothing`, no error, since the handlers run and recall nothing. The list is empty
without either.
