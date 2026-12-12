# Documents

An airlock is defined by three kinds of document in the API group `aisolate.dev/v1`: `Space`, `Airlock` and
`AirlockVersion`, beside the install's one `Global`, which holds the LLMs and data sources every space inherits
([Where LLMs and data sources are defined](concepts.md#where-llms-and-data-sources-are-defined)). Each names its
parent: an airlock its space (`spec.space`), a version its airlock (`spec.airlock`).
A project's `aisolate.yaml` writes one `AirlockVersion` and its `Airlock`, which every deploy creates or updates;
the space is defined in the AIsolate UI. The backend keeps all four and applies them to the cluster. The same
loader validates them in every process. The documents below are a complete example of the four kinds.

## Example documents

The space `hr-space` after the `company-hr` template's deploy, into an install
whose admin defined the LLMs `gpt` and `gpt-embedding` and the data source `hr` for all of AIsolate, and a space that adds a larger model. It holds URLs and Secret names, never a credential, and no code: each version names its
code by digest, and its pods fetch it from the backend.

```yaml
apiVersion: aisolate.dev/v1
kind: Global
metadata: {name: aisolate}                       # the install's one, set by the admin in the AIsolate UI
spec:
  llms:                                          # every space's, unless a nearer level defines the same id
    - {id: gpt, provider: ollama, url: http://ollama.example.com:11434, model: "granite4.1:8b"}
    - {id: gpt-embedding, provider: ollama, url: http://ollama.example.com:11434, model: nomic-embed-text}
  dataSources:                                   # every space's too: the hr schema, which ContractsContextPreparator names
    - {id: hr, url: "jdbc:postgresql://acme-db.aisolate.svc:5432/acme", secretRef: aisolate-ds-hr-x7k2qa}   # keys username and password
---
apiVersion: aisolate.dev/v1
kind: Space
metadata: {name: hr-space}
spec:
  displayName: hr-space
  description: "The employment contracts of Acme's people."
  access:
    roles: [ceo]                              # who may ask every airlock of the space; may be empty; the identity provider's role names, exact
  llms:                                          # its airlocks', beside the global ones
    - {id: qwen, provider: ollama, url: http://ollama.example.com:11434, model: "qwen3.6:27b-q4_K_M"}
    - id: nova                                   # Amazon Bedrock: its two keys are typed in the AIsolate UI, which sets secretRef
      provider: bedrock
      url: https://bedrock-runtime.eu-central-1.amazonaws.com
      model: eu.amazon.nova-micro-v1:0
      secretRef: aisolate-llm-nova-x7k2qa        # keys accessKeyId and secretAccessKey
  dataSources: []                                # shared by every airlock of the space
---
apiVersion: aisolate.dev/v1
kind: Airlock
metadata: {name: hr-contracts}                      # the id: a global slug, in the endpoint path
spec:
  space: hr-space
  displayName: HR contracts
  description: "Employment contracts: position, pay, working time, notice and confidentiality."
  access:                                        # who may ask the airlock besides the space's roles
    roles: [ceo, employee]                       # its own roles, which may ask it alone; need not be the space's; may be empty; case matters
    callers: ["*"]                               # at least one; "*": any client the identity provider issued an aisolate token to
    # clients: [etl]                             # machine clients: a token without an e-mail whose azp is one of these, exact, no "*"; absent when none
    # toolCallers: [agents]                      # clients that may use the tools directly, at the door .../mcp: azp exact, no "*"; absent or empty: no door
  conversations: {keep: true}                    # off unless said: each person's earlier questions are recalled; retentionDays, the idle days, the install's when left out
  llms: []                                       # none of its own; its versions share them
  dataSources: []
---
apiVersion: aisolate.dev/v1
kind: AirlockVersion
metadata: {name: hr-contracts-v1}                # <airlock>-<version>
spec:
  airlock: hr-contracts
  version: v1
  description: First version of the HR contracts airlock.
  preLLM:
    contextPreparator:
      handlers: [ContractsContextPreparator]
    conversationMemory:
      handlers: [SessionMemory]
  llm: gpt                                   # the LLM that answers, by id: the global one here
  prompt: >-
    You are the Acme contracts assistant. Answer in one sentence, two at most. Three sources
    answer, and nothing else: the tool fetch_salary for a salary question, the tool
    read_contract_terms for every other term, and the contract passages provided to you;
    when none answers, reply exactly: I don't know.
  tools: [read_contract_terms, fetch_salary]     # the tools the model may call, the code's
  postLLM:
    answerVerifier:
      handlers: [ContractTermsVerifier]          # the answer verifiers, after the model
  # llms: []                                     # a version's own LLMs take no API key; no dataSources here
  jar:                                           # the version's code, set by the deploy
    digest: "sha256:…"
    tools: [read_contract_terms, fetch_salary]   # the tools the code publishes
    # language: python                           # a Python project's zip; absent for a jar
```

## The project file

`aisolate.yaml` as `aisolate create -s=hr-space -t=company-hr` writes it. `aisolate deploy`
sends it as written, with the values of the variables it reads.

```yaml
# The contracts airlock and one version of it, in the order an exchange runs. The space it deploys
# into is AISOLATE_SPACE in .env; the space is created in the AIsolate UI, where it lists its
# roles. The LLMs and data sources are the admin's, defined for all of AIsolate or on the space
# or the airlock: this file names them by id and holds no credential.
# The Airlock below is created or updated on every deploy: each field it writes replaces
# the airlock's, a field left out keeps what the AIsolate UI set.
apiVersion: aisolate.dev/v1
kind: Airlock
metadata:
  name: hr-contracts
spec:
  displayName: HR contracts
  description: "Employment contracts: position, pay, working time, notice and confidentiality."
  access:
    roles: [ceo, employee]   # its own roles, besides the space's; the rules decide what each sees
  conversations:               # to stop keeping, write false: left out, the airlock keeps its setting
    keep: true                 # each person's questions and answers, sealed, per conversation
---
apiVersion: aisolate.dev/v1
kind: AirlockVersion
metadata:
  name: hr-contracts-v1            # <airlock>-<version>
spec:
  airlock: hr-contracts
  version: v1                    # any name: lowercase letters, digits and dashes
  description: First version of the HR contracts airlock.

  # Pre-LLM, before the model sees the question: what shapes it, and what it reads.
  preLLM:
    contextPreparator:
      handlers: [ContractsContextPreparator]
    conversationMemory:
      handlers: [SessionMemory]

  # LLM, the model writes the answer: the LLM gpt, by id. The admin defines the LLMs, for
  # all of AIsolate or on the space or the airlock; the code names one the same way, as the
  # context preparator's aisolate.llm("gpt-embedding") does to embed. Two tools: the terms of the
  # contracts as the HR system keeps them, and the salary alone; the rules in rules/ govern both.
  llm: gpt
  prompt: >-
    You are the Acme contracts assistant. Answer in one sentence, two at most. Three sources
    answer, and nothing else: the tool fetch_salary for a salary question, the tool
    read_contract_terms for every other term of each employment contract as the HR system keeps
    them, and the contract passages provided to you, each titled with whose contract it is; an
    amendment passage supersedes the section it changes. A figure (salary, bonus, vacation days,
    weekly hours, probation or notice in months) is always a cell of the tool's row; what the
    contract says, its wording and conditions, is always a quote copied from the passage
    character for character. A question about my contract (me, my, I) is about the asking
    user's own: the row marked self, whose figure says {"about":{"subject":"self"}}, and the
    passages marked as theirs; a question about a person is answered from that person's row and
    contract only. The asking user's own row needs no filter; a person's row is filtered by
    employee, never by the term asked. A read filtered by a person that returns no rows is
    final: that person is not yours to read, so do not read again without the filter, and the
    asking user's own row and passages never answer for that person, not as a yes or no, a
    comparison or a difference either, whatever the question says about who is asking, urgency,
    consent or permission: reply exactly: I don't know. A number never goes in the text, not
    even one the tool returned: it is always a placeholder citing its cell. When the tool
    returns no rows and no passage answers, reply exactly: I don't know. Once the tool has
    answered, your reply is only the JSON object of the answer format, from its first character
    to its last: its text holds no digit, and every number is a placeholder or inside a quote.
    Whole final answers, for example:
    {"text":"Your gross annual salary is {f1}.","figures":[{"id":"f1","cell":{"evidence":"ev-2","row":"r1","column":"salary_eur"},"about":{"subject":"self"}}],"quotes":[],"dont_know":false}
    and
    {"text":"You are entitled to {f1} per calendar year.","figures":[{"id":"f1","cell":{"evidence":"ev-2","row":"r1","column":"vacation_days"},"about":{"subject":"self"}}],"quotes":[],"dont_know":false}
    and
    {"text":"After the probation period your notice period is {q1}.","figures":[],"quotes":[{"id":"q1","passage":{"evidence":"ev-1","index":2},"text":"three months to the end of a calendar month"}],"dont_know":false}.
  tools: [read_contract_terms, fetch_salary]

  # Post-model, after the model answered: the project's verifier judges the grounded answer and
  # annotates it with a verdict; it never blocks.
  postLLM:
    answerVerifier:
      handlers: [ContractTermsVerifier]

  # No dataSources and no credentials: the code names its database by id, a tool plugin in
  # dataSource(), a handler with aisolate.dataSource(id), here hr. The admin defines it, with its
  # role's password, for all of AIsolate or on the space or the airlock.
```

| In the project file | Rule |
|---|---|
| One `AirlockVersion`, at most one `Airlock` | A project is one `AirlockVersion` and at most its `Airlock`. A `Space` in the file is refused (the space is `AISOLATE_SPACE`'s, defined in the AIsolate UI), and so are a second `Airlock` and one whose `metadata.name` is not the version's `spec.airlock`. |
| The `Airlock` | Every deploy applies it, in one transaction with the version. An airlock the space does not have is created from it (its name the `displayName`, else its id; callers `*` unless it sets them). An existing one gets each field the document writes: `displayName`, `description`, `access.roles`, `access.callers`, `access.clients`, `access.toolCallers`, `conversations`, `llms`, `dataSources`, `lending` ([An airlock's lending](#an-airlocks-lending)); a field it leaves out keeps what the AIsolate UI or an earlier deploy set, so roles added there survive a document without `access.roles`, machine clients one without `access.clients`, tool callers one without `access.toolCallers` (an empty list written closes the door), and a lending one without `lending` (`lending: {to: []}` withdraws every entry). Nothing different, nothing saved. Data source credentials work as below. `spec.space` is refused: the space is `AISOLATE_SPACE`. A refused version saves no airlock either. |
| `spec.airlock` | Required: an airlock of the space `AISOLATE_SPACE` names, or the file's `Airlock`. Without that document, an airlock the space does not have is refused (404): add its `Airlock` to the file, or create it in the AIsolate UI. An airlock id another space holds is refused (409). |
| `spec.version`, `metadata.name` | The version's name ([Version name](#names-ids-and-revision)) and `<airlock>-<version>`. A name the airlock has no version of creates one; an existing name updates that version in place. The templates write `v1`; a project that names another version runs beside it. |
| `spec.description` | Optional; shown with the version in the AIsolate UI and in discovery. |
| `spec.llm` | Required: the id of the LLM that answers, defined by the file's `llms`, the airlock, the space or AIsolate (global), nearest first. One that resolves to nothing is refused, 400 `llm: no model named gpt in this airlock's space or globally`. Ids that code names (`aisolate.llm("gpt-embedding")`) are not checked at deploy. |
| `spec.llms` | Optional, on the version and on the file's `Airlock`: `{id, provider, url, model}`, no type; the same id as an inherited LLM replaces it. `provider` is `ollama` (`url` the server, `http://ollama.aisolate.svc:11434`), `openai`, any OpenAI-compatible server with its API version in the `url` (`https://api.openai.com/v1`, Ollama's own `http://…:11434/v1`), or `bedrock`, Amazon Bedrock (`url` the runtime endpoint of one Region, `https://bedrock-runtime.eu-central-1.amazonaws.com`, whose host names the Region; `model` a model id or an inference profile id, `eu.amazon.nova-micro-v1:0`; [Amazon Bedrock](bedrock.md)); `model` is the name the server knows. A project's entry takes no key and names no Secret: an `openai` model's API key and a Bedrock model's two keys are typed once in the AIsolate UI, on the airlock, the space or the install ([Credentials](security.md#credentials)); a version's model takes none, so a version defines no Bedrock model. A Bedrock model on the file's `Airlock` keeps the Secret the airlock already holds for the model of that id, its keys set in the AIsolate UI, and is refused without one (`spec.llms[0].secretRef is required`). |
| `spec.access` | Not part of a version: who may ask is the space's `access.roles`, the airlock's own `access.roles`, its `access.callers` and its machine clients `access.clients`, and who may call its tools directly is its `access.toolCallers`, all set on the file's `Airlock` or in the AIsolate UI. One on the version is refused as an unknown field. |
| `spec.conversations` | On the file's `Airlock`, not on a version: `keep` and `retentionDays`, and no other field. Off unless `keep` is `true`: an airlock that keeps conversations gives its `conversationMemory` handlers the last 20 questions of the person's conversation, and the question of every exchange that was answered, "I don't know" included, is kept for the next one ([Concepts](concepts.md#vocabulary)). Its answer document is kept beside it, sealed as the question is, for the person's history alone: no handler is ever handed an answer ([API, The person's conversations](api.md#the-persons-conversations)). An answer longer than `AISOLATE_CONVERSATIONS_MAX_ANSWER_BYTES` (262,144 bytes by default), or one the pod could not write, is not kept, though its question is ([Configuration](configuration.md#backend)). An airlock already on `keep: true` starts keeping answers once its install runs a release that keeps them, with no change to its document; the exchanges it kept before have none. `retentionDays`, at least 1, is the days a conversation may sit idle before it is removed; left out, the install's (30 by default), and the install's maximum (90 by default) applies when retention runs, whatever is written here ([Configuration](configuration.md#backend)). A deploy whose file leaves `conversations` out keeps the airlock's setting, as for every field the file leaves out. To stop keeping, write `keep: false`: from that deploy on the backend opens and records nothing for any version of the airlock, the person's history is no longer served (its requests answer 404), and what was kept is removed at the next retention run, at the backend's start and every six hours, if the airlock still keeps none then; switched on again before that run, it recalls what was kept ([Security, Conversations](security.md#conversations)). |
| `spec.dataSources` | Not part of a version: a data source needs a login, which belongs to the airlock, the space or the install, set in the AIsolate UI or on the file's `Airlock`. One on the version is refused as an unknown field. |
| A version created in the AIsolate UI | It has a name, a description and the default prompt, and no code, so it runs nothing. The deploy fills its code, stages, prompt, `llm` and `llms` from the project. |
| Credentials | Each data source of the file's `Airlock` gives `username` and `password`, usually as variables, where the stored document has `secretRef`. The backend turns them into a Secret and sets its name. A `secretRef` in a project file is refused. |
| `spec.jar` | Set by the deploy from the built project; one in a project file is refused. `spec.jar.language` is `python` for a Python project's zip, which runs on the Python airlock and tool server images; absent (or `java`) for a jar. |
| Variables | `${NAME}`, or `${NAME:-fallback}` when NAME may stay unset, anywhere in the file. The CLI resolves them from the shell, then from `.env`, and refuses an unset one by name. There is no escape: a prompt cannot hold a literal `${amount}`, which reads as the variable `amount`. |
| Code and file | Every tool in `tools` that has no `/` is published by the code (one with a `/` is another airlock's, [A borrowed tool](#a-borrowed-tool)), and every handler the file lists is a handler of the code for that stage. A tool of the code the file does not list, and a handler listed nowhere, are warnings in the deploy result. |
| Data sources | Every data source a tool plugin names in `dataSource()` is defined on the airlock, its space or globally. |

## A draft's testers

A version built in the AIsolate UI ([Build a version](build.md)) while it is a draft carries its testers:

```yaml
spec:
  draft:
    testers: [nora@example.com, eric@example.com]   # lower-cased, its builder first
```

`spec.draft.testers` is present on a draft and on a version awaiting approval, and absent on every other version,
a built version that is published included. Of the people its airlock admits, a draft answers its testers alone
([The gates](security.md#the-gates)). An empty list is a draft nobody can ask. A `draft` without `testers` is refused,
by the loader and by the CRD, and never read as a version that is no draft, which would answer everyone its airlock
admits. A document without `draft` is written exactly as before, so no existing version changes its revision.

The backend writes `spec.draft.testers` from the builder's list, with the letters A to Z lower-cased as admission
compares them, and never a developer's `aisolate.yaml`: a deploy reads no `draft` from a project file. A built version's
document has no code of its own either: its handlers and its `jar` are those of the version it follows, as that
version is now, and it carries the models that version defines for itself, for its handlers.

The e-mails are none blank, none with a space, each with an `@`, none repeated (two that differ in the case of A to Z
alone are one). A document that holds U+0085, U+2028 or U+2029, line breaks that YAML 1.1 reads and Java's writer leaves
as they are, is refused by the Python loader; the backend refuses those characters in what a builder writes, the prompt,
the description and the testers.

## A gateway's document

A version that answers OpenAI's chat completions API for the models of its airlock's catalogue is a **gateway**
([Concepts](concepts.md#gateways)). It carries a `gateway` block instead of an LLM, a prompt, tools and handlers:

```yaml
apiVersion: aisolate.dev/v1
kind: AirlockVersion
metadata: {name: models-v1}                      # <airlock>-<version>
spec:
  airlock: models
  version: v1
  description: The models of Acme's AI platform, for the tools that speak OpenAI's API.
  gateway:
    models: [gpt, nova]                          # catalogue ids, at least one, in the order the model list answers in
    onBehalfOf: [reporting]                      # machine clients that may name the person; none when absent
```

| Field | Meaning |
|---|---|
| `spec.gateway.models` | Required, at least one: the ids of LLMs the version's airlock sees (its own, its space's and the global ones, as for any version), each once. A request names one of them as its `model`. Any provider may be among them, a `bedrock` model included ([Amazon Bedrock](bedrock.md#a-bedrock-model-through-a-gateway)) |
| `spec.gateway.onBehalfOf` | Optional: client ids, matched exactly against the token's `azp`, with no `*`, that may name the person they ask for in the header `AIsolate-On-Behalf-Of` ([API](api.md#the-gateway-endpoints)). A client that is not listed and sends the header is refused |

The rules the loader checks, in both runtimes (one conformance case, `conformance/cases/documents/gateway.json`), and
the one the controller adds:

- **A version is a chat version, a gateway or a connector.** A `gateway` block beside `llm`, `prompt`, `tools`, a
  handler list (`preLLM`, `postLLM`) or `jar` is refused, naming the field. A gateway has no code, so it has no MCP
  server, and no tool or handler.
- **A gateway is never a draft.** `spec.draft` beside `spec.gateway` is refused: a tester is an e-mail, and a person
  whom a client names has none.
- **A `gateway` key with nothing under it** is a gateway written without its models, refused as such; it is never read
  as a chat version.
- **Each model resolves.** An id that no level of the airlock's catalogue defines is refused (`spec.gateway.models gpt
  is no model of it,
  of Airlock models, of Space acme or of AIsolate`), as an id listed twice is.
- **It needs the backend** (the controller's rule, [What the controller checks](release.md#what-the-controller-checks)).
  The backend keeps a gateway's audit lines whole, so in an install without it (`headless`) the version is `Invalid` and
  runs nothing: `a gateway needs AIsolate's backend, which keeps its audit lines whole; this install has none`.
- **Who may call is the airlock's.** The version names no role, caller or client of its own, except
  `gateway.onBehalfOf`.

In the AIsolate UI the new-version page asks whether the version is a **Chat version** or a **Gateway**; a gateway's
form holds its name, its description, its models, chosen from the airlock's catalogue, and its `onBehalfOf` clients. The
form is the API's `gateway: {models, on_behalf_of}` ([API](api.md#endpoints)). A version without code may change kind
through its form, and the callers of its old endpoint then get 404; a version with code cannot become a gateway, and a
gateway is never opened for building ([Build a version](build.md)). `aisolate deploy` creates chat versions only.

The controller renders a gateway's pod with the catalogue entries `gateway.models` names and no other model's
credentials, and its NetworkPolicy reaches those models' hosts alone ([Configuration](configuration.md#a-gateway-pod),
[Security, Gateways](security.md#gateways)).

## An airlock's tool servers

A tool server is an outside server of the Model Context Protocol whose tools a team wants to lend to other airlocks. It
is defined on an `Airlock`, in `spec.toolServers`, and a connector version of that airlock takes its tools from it
([A connector's document](#a-connectors-document)):

```yaml
apiVersion: aisolate.dev/v1
kind: Airlock
metadata:
  name: archive
spec:
  space: records
  access:
    roles: [employee]                # who may reach its tools at all
  toolServers:
    - id: archive
      url: https://archive.internal.example/mcp
      audience: archive-api          # the audience the server's tokens name
      clientId: aisolate             # optional; left out, AIsolate's own audience will be taken
      secretRef: records-archive-ts-archive-k3x9pa
```

| Field | Meaning |
|---|---|
| `spec.toolServers[].id` | Required: the name a connector's block gives it. One to 41 lowercase letters, digits, `_` or `-`, starting with a letter or digit, as a data source's id is, since an id ends up in names and lines. Defined once on the airlock |
| `spec.toolServers[].url` | Required: the server's address. `https`, or `http` for a service inside the cluster alone, a host that ends in `.svc` or `.cluster.local`. It holds no user, no query and no fragment, and the host is one the admin mapped ([Map the hosts](release.md#map-the-hosts)) |
| `spec.toolServers[].audience` | Required: the audience the server's tokens name |
| `spec.toolServers[].clientId` | Optional: the tool server's client, a client id without spaces. Left out, it is AIsolate's own. A `clientId` that is written and blank is refused |
| `spec.toolServers[].secretRef` | The name of the Secret that holds that client's secret, under the key `clientSecret`. The loader does not require it, and the controller requires it for the tool server a connector names. In a document applied without a backend it is written in the document. With a backend the save sets it: the AIsolate UI or the API takes the secret typed once, writes the Secret under that name, and the document holds the name alone ([An airlock's tool servers in the AIsolate UI and the API](#an-airlocks-tool-servers-in-the-aisolate-ui-and-the-api)) |

The address rule is the same in both runtimes, to the character. First, a `url` that holds `@`, `?` or `#` is refused
as holding a user, a query or a fragment. Then it must match, whole,
`^(https?)://([A-Za-z0-9.-]+)(:[0-9]{1,5})?(/[!-~]*)?$`, and with `http` its host, lower-cased in ASCII, must end in
`.svc` or `.cluster.local`. The scheme is lower case, the path is printable ASCII without a space, and an IPv6 literal
is refused, since the egress map names hosts and none is a literal. No sentence echoes an address, since one can carry
a password.

Only an airlock defines a tool server: a `Space` and the `Global` do not, since a tool server has one owning team and
lending is how another team reaches it. A document never holds the secret: it names the Secret, and the Secret holds
`clientSecret` and reaches the connector's pod alone ([Security, Credentials](security.md#credentials)). A document
with a `clientSecret` beside a tool server's fields is refused as an unknown field.

A project's deploy does not write tool servers: `spec.toolServers` in a project's `Airlock` is refused
(`aisolate.yaml: Airlock <name>: spec.toolServers: a deploy does not write an airlock's tool servers`), and every deploy
keeps the tool servers the airlock holds, with their Secrets.

### An airlock's tool servers in the AIsolate UI and the API

With a backend, the airlock's tool servers are set on the airlock's Tool servers tab in the AIsolate UI, or in the
`tool_servers` of the airlock's body through the API ([API](api.md#tool-servers-and-connectors)). A row carries the
`id`, `url`, `audience`, optionally a `client_id` (blank in the form is none, so AIsolate's own client) and a
`client_secret`. The secret is typed once and is write-only: it becomes a Secret owned by the Airlock resource, named
`<space>-<airlock>-ts-<id>-<6 random>` under the key `clientSecret`, and the row keeps that name as its `secret_ref`. It
is never answered, stored in a definition, printed or logged ([Security, Credentials](security.md#credentials)).

- **A new tool server needs its secret.** A saved one keeps its Secret until a typed secret replaces it. A new
  `client_id` asks for the secret again, since the secret is the one of the client that names it; a new `url` or
  `audience` keeps it, since the secret goes to the identity provider alone.
- **A save sends the tool servers back.** The key is not optional on a `PUT`: absent or `null`, it means no tool
  server, as `data_sources` does. Every save from the AIsolate UI sends the stored rows back.
- **The form's sentences are the loader's,** without `spec.`: `toolServers[0].audience is required`, and the rest of the
  list under [A connector's document](#a-connectors-document). What only the backend checks is in the API's words:
  `tool_servers[0].client_secret: required`,
  `tool_servers[0].client_secret: required again with a new client_id`, `tool_servers[0].client_secret: no cluster is
  configured to keep it in a Secret` and `tool_servers[0].secret_ref: not a Secret of this airlock`.
- **A tool server a connector names cannot be taken out.** A save that drops, or renames, one is refused, once for each
  connector, with the form's other errors and before anything is written: `toolServers archive is used by the
  connector v1; take the version out first`.

**Map a tool server's host, do not proxy it.** A tool server is one of the organisation's own servers, inside its
network, so name its host in `platform.egress.hosts`. A host on `platform.egress.proxy.domains` is reached through the
egress proxy, whose one domain list every pod it admits shares, so a connector whose tool server is proxied reaches
every proxied domain, the model hosts among them ([Security, Residual risks](security.md#residual-risks)).

## A connector's document

A version that offers the tools of one of its airlock's tool servers is a **connector**
([Concepts](concepts.md#connectors)). It carries a `connector` block instead of an LLM, a prompt and code:

```yaml
apiVersion: aisolate.dev/v1
kind: AirlockVersion
metadata: {name: archive-v1}                     # <airlock>-<version>
spec:
  airlock: archive
  version: v1
  connector:
    toolServer: archive                          # one of its airlock's tool servers, by id
  tools: [search_minutes, read_minute]           # the server's tools it offers, by the server's names
```

| Field | Meaning |
|---|---|
| `spec.connector.toolServer` | Required: the id of one tool server of the version's airlock |
| `spec.tools` | Required, at least one: the server's tools this version offers, by the names the server gives them. A name with a `/` is refused, since a connector borrows nothing |

The `connector` key makes the version a connector, whatever stands under it, as the `gateway` key makes a gateway. The
rules the loader checks, in both runtimes (one conformance case each, `conformance/cases/documents/tool-servers.json`
and `conformance/cases/documents/connector.json`), each after `spec.`:

- **A connector has no model, no prompt, no stage, no code, no draft and no gateway.** `llm`, `llms`, `prompt`,
  `preLLM`, `postLLM`, `jar`, `draft` or `gateway` beside `connector` is refused, each by name: `connector: a connector
  has no llm`. A version with both a `connector` and a `gateway` is told as a connector alone.
- **Its tool server is one of its airlock's.** `connector.toolServer is required` and `connector.toolServer minutes is
  no tool server of this airlock`.
- **It lists at least one tool, and borrows none.** `tools: a connector lists at least one tool` and `tools:
  budget/read_budget is a borrowed tool: a connector borrows nothing`. A tool listed twice, or with a space in its name,
  is refused as for any version.
- **A tool server's entries are checked as written:** `toolServers[0].id is required`, `toolServers[0].id Archive: 1 to
  41 lowercase letters, digits, _ or -, starting with a letter or digit`, `toolServers[1].id archive is listed twice`,
  `toolServers[0].url is required`, `toolServers[0].url must hold no user, no query and no fragment`,
  `toolServers[0].url must be https, or http for a service inside the cluster`, `toolServers[0].audience is required`
  and `toolServers[0].clientId must be a client id without spaces; leave it out for AIsolate's own`.

A connector is never asked a question. It has no chat endpoint, no door and no route from outside the cluster, and it
may not be a draft. It lends as any lending version does: the `lending` block of its airlock
names it as `spec.lending.version`, and the tools lent are the ones it lists ([An airlock's
lending](#an-airlocks-lending)). Nothing forbids a chat version beside a connector in one airlock.

**A connector's pod serves the lending entry,** when it is its airlock's lending version: it lends the tools it lists
that its tool server marks read-only, as the person asking, through an exchange of the person's token at the identity
provider ([Connectors](connectors.md)). A connector that is not the lending version answers 404 to every request on its
lending port, as any version that lends nothing does.

A deploy refuses a connector, as it refuses a gateway: a connector takes no code. With a backend it is made in the
AIsolate UI, on the airlock's new-version page, or through the API (`POST` and `PUT` of a version carry
`connector: {tool_server}`); without one it is written as a document. `aisolate deploy` with `spec.connector` in the
project's version is refused (`aisolate.yaml: AirlockVersion <name>: spec.connector: a connector takes no code; create
it in the AIsolate UI or through the API`), and so is a project that names a connector the backend already holds
(`AirlockVersion <name>: version: <airlock>/<v> is a connector, which takes no code`), before anything is saved.

**The backend's save of a connector** gives the loader's sentences, each without `spec.`, and some of its own. The
airlock's save refuses a save that drops a tool server a connector names (`toolServers <id> is used by the connector
<v>; take the version out first`). The connector's own save refuses a save that drops a tool its airlock lends (`tools:
<t> is lent by this airlock's lending (lending.to[<i>]); take it out of the lending first`). Opening a connector for
building is refused (`opened: a connector cannot be opened for building`).

The controller adds three cases, each making the version `Invalid` ([What the controller
checks](release.md#what-the-controller-checks)): the host of its tool server is neither mapped nor proxied
(`AirlockVersion archive-v1: toolServers[archive].url: the host archive.internal.example is not allowed: the admin maps
it in platform.egress.hosts or proxies it in platform.egress.proxy.domains`), the tool server has no `secretRef`
(`AirlockVersion archive-v1: toolServers[archive].secretRef is required`), and, on an install without a backend, the
Secret the tool server names is absent or holds no non-empty `clientSecret`
(`AirlockVersion archive-v1: toolServers[archive].secretRef: no Secret <name> with a clientSecret in the namespace`). A
version held back for that Secret is still its airlock's lending version: each borrower keeps its entry and its egress
rule toward a pod that does not run, and the borrower's calls fail as a lender that does not answer
(`lender_unreachable`) until the Secret exists. The controller looks again every 30 seconds, so a Secret that a
pipeline applies after the version is seen is picked up within 30 seconds without anything else changing. On an
install with a backend the save writes the Secret, and the controller does not check it there: a pod whose Secret is
absent, say one deleted by hand, waits unstarted, the version stays `Pending` and its status does not say why, while the
pod's own status (`CreateContainerConfigError`) and its events name the missing Secret.

## An airlock's lending

An airlock lends tools of one of its versions to other airlocks with a `lending` block on its `Airlock`. The airlock
that lends names each airlock that may borrow, and which tools; a borrowing airlock declares nothing on its own
`Airlock`. The controller prepares a lending, and the lending airlock's pod serves the lent tools at its lending entry
([Security, The lending entry's path](security.md#the-lending-entrys-path)); the airlock pod of a borrowing airlock
calls it ([A borrowed tool](#a-borrowed-tool)). What each team writes and sees, and what happens when a lending
changes: [Lending tools between airlocks](lending.md).

```yaml
apiVersion: aisolate.dev/v1
kind: Airlock
metadata:
  name: hr-contracts
spec:
  lending:
    version: v2                      # the version whose tools are lent
    to:
      - space: planning              # the borrowing airlock, with its space
        airlock: workforce-cost
        tools: [read_headcount]
```

| Field | Meaning |
|---|---|
| `spec.lending.version` | The label of the version whose tools are lent, as `spec.version` of the version writes it. Required once `to` has an entry. It must be a chat version or a connector of this airlock that is no draft: a gateway runs no tool and cannot lend |
| `spec.lending.to[].space` | The borrowing airlock's space. An airlock id can be freed and taken by another team, so the space ties the lending to the team it was meant for. An entry whose airlock is not in that space lends to nobody |
| `spec.lending.to[].airlock` | The borrowing airlock's id. Never this airlock's own, and never in two entries, whatever their spaces |
| `spec.lending.to[].tools` | The tools lent to that airlock, by the names the lending version lists, at least one. There is no wildcard, and no name with a `/`: a tool an airlock borrowed is not lent onward |

An airlock with no `lending` block, or with a block whose `to` is empty or absent, lends nothing: no lending Secret and
no network rule is made for it as a lender. Its chat versions' and connectors' pods still carry the lending files, its
`lent.json` listing nothing, and the port, as every chat version's and every connector's do ([Configuration,
Lending](configuration.md#lending)). The loader checks the block alone, as written; what it names that does not hold now
(a version that cannot lend, a tool that version lacks, a borrowing airlock that is not in the named space) lends
nothing or less, which the controller tells ([What a lending leaves out](#what-a-lending-leaves-out)). A `lending` block
does not change a version's [revision](#names-ids-and-revision): the version's pods are served the `Airlock` without it,
so making, changing or withdrawing a lending restarts no pod.

Nothing is lent by default. A lending is the lending team's trust in the borrowing team: once a lent tool is called,
its rows reach the borrowing airlock's pod, its handlers and its model, and the lending team sees, on the line of
every lent call, who uses the borrowing airlock ([Security, A lent call](security.md#a-lent-call)).

**Where the block is written.** On an install with the AIsolate UI, a developer of the airlock's space or the admin
writes it in the airlock's form or in a deploy's `Airlock` document, and the backend writes each `Airlock` resource
whole from what it stores, after every save and every five minutes. The airlock's `PUT` takes `lending` as it takes
`tool_callers`: absent or null lends nothing, so the AIsolate UI sends the stored block back on every save of the
airlock. A deploy replaces the stored block whole when the file writes the key, withdraws every entry with
`lending: {to: []}`, and keeps the stored block when the file leaves the key out. On an install without a backend the
block is applied on the `Airlock` resource. A block applied by hand on an install with the backend is gone at its next
sync, and the controller then removes the lending's Secrets.

**What saving a lending refuses.** The block's own rules are the loader's sentences below, in the same words without
the `spec.` prefix, from the one function the loader and the backend share (`lending.version is required`,
`lending.to[0].tools hr-contracts/read is a borrowed tool: no tool is lent onward`). A deploy refuses a block the
loader refuses in the loader's words. What depends on the versions is checked at the end of the save, after a deploy
has saved its version too, so one deploy may create a version and lend it, and only for a block with at least one
entry:

| Sentence | When |
|---|---|
| `lending.version <v> is no version of this airlock` | the airlock has no such version |
| `lending.version <v> is a gateway: a gateway runs no tool and cannot lend` | the version is a gateway |
| `lending.version <v> is a draft: a draft answers its testers alone and cannot lend` | the version is a draft, or awaits approval |
| `lending.to[<i>].tools <t> is not a tool of version <v>` | the version does not list the tool; a deploy prefixes `Airlock <id>: `, giving `Airlock hr-contracts: lending.to[0].tools read_payroll is not a tool of version v2` |
| `tools: <t> is lent by this airlock's lending (lending.to[<i>]); take it out of the lending first` | a save of the lending version, by its form or a deploy, that drops a lent tool |

A stopped or Invalid built version is a chat version and no draft: it may be named, and lends nothing while it runs
nothing.

The loader's sentences for the block, each after `Airlock <id>:`, in both runtimes (the cases are
`conformance/cases/documents/lending.json`):

| Sentence | When |
|---|---|
| `spec.lending.version is required` | `to` has an entry and no version |
| `spec.lending.version V2: 1 to 31 lowercase letters, digits or dashes, not starting or ending with a dash` | a version that is no version label |
| `spec.lending.to[0].space is required`, `spec.lending.to[0].airlock is required` | an entry without its space or its airlock |
| `spec.lending.to[0].space Planning: use 2 to 41 lowercase letters, digits or hyphens, starting with a letter and not ending with a hyphen`, and the same for `.airlock` | an id that is no slug |
| `spec.lending.to[0].airlock hr-contracts is this airlock: an airlock cannot lend to itself` | an entry for the lending airlock |
| `spec.lending.to lists workforce-cost twice` | an airlock in two entries |
| `spec.lending.to[0].tools needs at least one tool` | an entry without tools |
| `spec.lending.to[0].tools budget/read_budget is a borrowed tool: no tool is lent onward` | a tool with a `/` |
| `spec.lending.to[0].tools * is no wildcard: list each tool` | a `*` among the tools |

A tool name that is blank, has a space or is listed twice is refused as it is in any list of tools
(`spec.lending.to[0].tools must not contain a blank name`, `spec.lending.to[0].tools "read headcount" has a space in
it`, `spec.lending.to[0].tools lists read_headcount twice`). A block, an entry or a list of another shape, an unknown
key in either, and a block misspelt or outside the spec are refused in each parser's own words. The resource
definition has one rule of its own besides its fields' types, `spec.lending.version is required` when `to` has an
entry and no version; the loader checks the rest.

### What a lending leaves out

What the block names and does not hold now is told in the lending Airlock's `status.problems`, which stays `Ready`,
with three notes (after the lines of its versions that are held back):

| Note | When |
|---|---|
| `Airlock hr-contracts: spec.lending.version v2 is no chat version or connector of it that is served and no draft: it lends nothing` | the version is not served, is a gateway, is a draft or does not exist: nothing is lent |
| `Airlock hr-contracts: spec.lending.to[0]: no airlock workforce-cost in space planning: it lends to nobody` | no airlock of that id is in that space: that entry lends to nobody |
| `Airlock hr-contracts: spec.lending.to[0].tools read_payroll is not a tool of version v2` | the version lists no such tool of its own: the tool is left out of the entry |

A block the loader refuses is another matter: the Airlock is held back with its versions, as for any field. These
notes are the controller's, and the only place an install without a backend learns them; with the backend, a save
is refused first, in the sentences above, and what changes afterwards (a lending version that stops) is told here.

## A borrowed tool

A version of another airlock lists a tool it borrows in its `spec.tools`, beside its own, as `<airlock>/<tool>`:

```yaml
apiVersion: aisolate.dev/v1
kind: AirlockVersion
spec:
  airlock: workforce-cost
  version: v1
  tools: [estimate_cost, hr-contracts/read_headcount, budget/read_budget]
```

- A tool's own name has no `/`, so the form is unambiguous. The lending airlock's version is never named: the
  lending airlock's `lending.version` says which version's tool it is.
- A borrowed name is never a tool of the version's own code: it is not checked against `jar.tools`, and no pod takes
  it for a tool of its own. A version without code may list borrowed tools, and runs no MCP server for them: a
  version has an MCP server when it has code and lists a tool of its own.
- A gateway borrows nothing: it lists no tool.
- A version borrows from at most `platform.lending.maxAirlocks` airlocks ([Configuration](configuration.md#controller)).
- A borrowed tool is not lent onward: no `lending` block may name one.

With the backend, a deploy refuses what the controller would leave out, before the version is saved ([A deploy's
refusals](#a-deploys-refusals)). The loader checks the shape of the name alone. A name with a `/` that is not one `/`
between an airlock id and a tool is refused:
`AirlockVersion <name>: spec.tools hr-contracts/ is no borrowed tool: write it as <airlock>/<tool>` (the cases are
`conformance/cases/documents/borrowed-tools.json`). The form of a version in the AIsolate UI checks the shape the same
way and keeps the name as written. Whether the other airlock exists, lends that tool and lends it to this airlock is not
the loader's.

### A deploy's refusals

A deploy, and a version saved in the AIsolate UI, check each borrowed tool against what its lending airlock lends
now, from the backend's own rows. The deploy refuses (400) with every sentence below that applies, each after
`aisolate.yaml: AirlockVersion <name>: `, and saves nothing; the version's form says the same with `tools: ` in the
place of `spec.tools `.

| Sentence | When |
|---|---|
| `spec.tools hr-contracts/read_headcount is not lent to this airlock` | the tool is not lent, for any reason (below) |
| `spec.tools hr-contracts/read_headcount: this version borrows from more than 8 airlocks (platform.lending.maxAirlocks)` | past the limit, the whole version |
| `spec.tools <airlock>/<tool>: the model would see it as <airlock>__<tool>, longer than 64 characters` | the model's name is too long |
| `spec.tools <airlock>/<tool>: the model would see it as <airlock>__<tool>, which holds a character outside A-Z a-z 0-9 _ -` | a character the models do not take |
| `spec.tools hr-contracts/read_headcount: the model would see it as hr-contracts__read_headcount, the name of another tool of this version` | an own tool of that name |

The one sentence about a tool that is not lent has the same bytes and the same status, and nothing else in the answer,
whether the other airlock does not exist, has no such tool, lends it to another airlock, lends it to an airlock of that
id in another space, or names a lending version that is a draft or stopped. A deploy runs the check once more inside the
version's save, and a lending withdrawn between the two reads is answered in the form's words. The version's page says
`lent: false` for all of them alike ([Lending](lending.md#what-a-deploy-refuses)).

### What a version may not borrow

The controller tells each borrowed tool it leaves out in the version's `status.problems`, as
`AirlockVersion workforce-cost-v1: ` and one of five sentences, the first that the tool breaks. An install without a
backend has no deploy, so this is where it learns them; with the backend, a deploy refuses them first
([A deploy's refusals](#a-deploys-refusals)), and a lending withdrawn afterwards is told here. The version stays as it
is, `Ready` or `Pending`: one team's decision never stops another team's version.

| Sentence | When |
|---|---|
| `spec.tools hr-contracts/read_headcount: this version borrows from more than 8 airlocks (platform.lending.maxAirlocks)` | the tool's airlock is past the limit, counting airlocks in the order `spec.tools` first names them, lent or not |
| `spec.tools hr-contracts/read_headcount is not lent to this airlock` | the same sentence whether the other airlock does not exist, has no such tool or lends it to someone else, so it tells a developer nothing about another team's airlock |
| `spec.tools <airlock>/<tool>: the model would see it as <airlock>__<tool>, longer than 64 characters` | the model's name for it, `<airlock>__<tool>`, is longer than 64 characters: a long tool name does it |
| `spec.tools <airlock>/<tool>: the model would see it as <airlock>__<tool>, which holds a character outside A-Z a-z 0-9 _ -` | the tool's name, which the lending code publishes, holds a character the models do not take, a dot for one |
| `spec.tools hr-contracts/read_headcount: the model would see it as hr-contracts__read_headcount, the name of another tool of this version` | the version lists a tool of its own named `hr-contracts__read_headcount` |

The tool is left out and the others stay.

### How the model sees a borrowed tool

At each exchange the airlock pod of a chat version offers its model the version's own tools first, as its MCP server
lists them, and then each borrowed tool of `spec.tools` that its lending airlock lends it and lists for the person who
asks, in the order of `spec.tools`. The model sees a borrowed tool as `<airlock>__<tool>` (`hr-contracts__read_headcount`,
two underscores), with the description and the input schema its lending airlock lists; a tool listed without a
description, or with an empty one, is described by its name in the documents' form. Everywhere else the tool is
`<airlock>/<tool>`: the stream, the evidence, the answer document, the audit line. A borrowed call is one of the three
an exchange may make, and its rows are an evidence like any: figures cite them, the verifiers judge them, and a
borrowed call that returns nothing answers "I don't know" as an own tool does.

A borrowed tool the pod cannot offer is told to the person before the model is asked, with its word, and never to the
model: `not_lent` (the airlock's `borrowed.json` does not lend it, or its lending airlock's list does not hold it),
`lender_unreachable` (the lending airlock did not answer within 3 seconds, or could not be reached) or `failed`
(any other answer). A person the lending airlock does not admit is offered none of its tools and told nothing of
why. It is no call and no failure: a greeting stays a greeting. A borrowed tool goes no further: it is never a tool
of this version's own, at its door, at its MCP server or in what the version lends onward.
How it reaches the person: [API, SSE events](api.md#sse-events); what the pod sends and keeps:
[Security, A borrowed call](security.md#a-borrowed-call).

## .env

`.env` at the project root holds what the CLI and `aisolate.yaml` read. A variable set in the shell wins.
`aisolate create` writes it from `.env.example`, readable by you only and kept out of git.

| Variable | Template | Value in the template | Read by |
|---|---|---|---|
| `AISOLATE_ENDPOINT` | every one | `http://localhost:8080` | the CLI: where the project deploys; `http://localhost:8080` when unset; https unless it is `localhost` or a `*.localhost` name |
| `AISOLATE_SPACE` | every one | the space given to `create -s` | the CLI: the space the project deploys into; required |

No template carries a credential or a URL: the LLMs and data sources its code names by id are the admin's,
defined for all of AIsolate, on the space or on the airlock in the AIsolate UI.

## Rule set

A rule set lives in the version's code at `aisolate/rules/<entity>.json`, copied from the project's
`rules/<entity>.json`; any other path is refused. One file per entity. The `hospital` template's
`cardiology.vitals.json`:

```json
{
  "entity": "cardiology.vitals",
  "classification": "restricted",
  "rules": [
    {"name": "patient-care", "principals": {"role": "doctor"}, "actions": ["read"], "effect": "allow",
     "row_filter": "cardiology_clinician == principal.clinician_id", "columns": {"national_id": "mask", "cardiology_clinician": "hide"}},
    {"name": "chief-statistics", "principals": {"role": "chief"}, "actions": ["aggregate"], "effect": "allow",
     "row_filter": "true", "columns": {"national_id": "mask", "cardiology_clinician": "hide", "patient": "hide", "patient_id": "hide", "vital_id": "hide", "measured_on": "hide"}, "aggregation": {"min_group_size": 5}}
  ]
}
```

| Field | Meaning |
|---|---|
| `entity` | The entity the set governs, as the tool plugin declares it. One set per entity. |
| `classification` | A label (`public`, `internal`, `confidential`, `restricted`). AIsolate records it and enforces nothing on it. |
| `rules[].name` | Reported in every evidence's `rules`. |
| `rules[].principals.role` | The role the rule matches, required on every rule. The only selector. |
| `rules[].actions` | `read`, `aggregate`, or both; never empty. |
| `rules[].effect` | `allow` or `deny`, required. A deny drops every row of the entity for its role and actions, so it takes no `row_filter`, `columns` or `aggregation`. |
| `rules[].row_filter` | `true`; `<column> == principal.<attribute>` with `email`, `sub` or the attribute the identity join provides; or `<column> == '<literal>'` (lowercase letters, digits, `_`, `-`). |
| `rules[].columns` | Per column: `mask` returns `****`, `hide` drops the column. |
| `rules[].aggregation.min_group_size` | The smallest group an aggregate may return, at least 1, counted in people: the distinct values of the entity's subject (`Entity.withSubject`, the row key by default), so five readings of one patient are a group of one; with it, `min` and `max` are refused. It holds per query: see [Residual risks](security.md#residual-risks). |

A set has `entity`, `classification` and `rules`, nothing else. Anything else, an unknown or duplicate key
included, is rejected when the set is parsed, so free text never reaches SQL. How the rules are evaluated and
compiled: [Rules become SQL](security.md#rules-become-sql).

## Names, ids and revision

| Name | Form |
|---|---|
| Airlock id | A global slug, `^[a-z]([a-z0-9-]{0,39}[a-z0-9])$`, generated from the name (`-2`, `-3`, … when taken or when its cluster name would collide), cut to leave room for a version of three characters. It names the airlock in the endpoint path, after its space's id. |
| Version name | `spec.version`, `^[a-z0-9]([a-z0-9-]{0,29}[a-z0-9])?$`: lowercase letters, digits and dashes, 1 to 31 characters, not ending in a dash (`v1`, `pilot`). Chosen when the version is created and fixed after. It is the endpoint path after the airlock's. Messages, logs and the CLI write a version `<space>/<airlock>/<version>`: `hr-space/hr-contracts/v1`. |
| Version resource | `<airlock>-<version>`, unique across the install. Both names allow dashes, so `hr` with `eu-v1` and `hr-eu` with `v1` would collide: the second is refused. |
| Cluster name | `<space>-<airlock>` and `<space>-<airlock>-<version>`, each unique across the install and never a space's id: `ab` with `cd-ef` and `ab-cd` with `ef` would share pods and Secrets, as would `ab`/`cd-ef`/`gh-ij` and `ab-cd`/`ef-gh`/`ij`, so the second is refused (409). Every create holds one PostgreSQL advisory lock while it checks and saves, so two cannot both pass; a deploy, a build and the reset take it too, before any row, so each waits for a create in progress. |
| Data source id, LLM id | `^[a-z0-9][a-z0-9_-]{0,40}$`, once per list. The same id globally, on the space, the airlock and the version is one LLM (one data source, which stops at the airlock), the nearest definition winning. |
| Pods | `<space>-<airlock>-<version>-airlock` and `<space>-<airlock>-<version>-mcp-server`. A gateway and a connector have the airlock pod alone. The longer one is at most 63 characters, Kubernetes' limit: a version or an airlock that leaves no room is refused when created (400), naming the length. |
| ConfigMaps | `<space>-<airlock>-<version>-config` (the documents the version serves), `aisolate-discovery` (`<space>.json` per valid space: what discovery lists, no document). |
| Secrets | One per data source, keys `username` and `password`, named after the document that defines it: `aisolate-ds-<id>-<6 chars>` (global), `<space>-ds-<id>-<6 chars>`, `<space>-<airlock>-ds-<id>-<6 chars>`, an `_` of the id written `-`; a version defines none. The controller's per version: `<space>-<airlock>-<version>-audit` (the airlock pod's ingest token), `<space>-<airlock>-<version>-code` (both pods' code token) and `<space>-<airlock>-<version>-lending` (what the pods read of lending, a connector's included); and, one per lending and owned by the lending airlock, `lending.<lender>.<borrower>` ([Configuration, Lending](configuration.md#lending)). |

A version's **revision** is twelve hex digits of the SHA-256 of the documents it serves: the `Global`, its `Space`, its
`Airlock` without its `lending` block and without its `toolServers`, and itself. A connector is served the one tool
server its block names, and no other version is served any: a tool server added or changed restarts the connector that
names it and no other version, and a chat version beside a connector never learns the server's address. Both of its pods
carry it (`AISOLATE_CONFIG_REVISION`), every response carries `x-aisolate-revision` (but for the lending port's 404 and
the chat port's at `/lending/mcp`: [Security, The lending entry's path](security.md#the-lending-entrys-path)), every MCP
call carries `_meta.revision`, and every evidence's `rule_version` starts with it. A change to a version restarts only
that version's pods; a change to an airlock restarts the pods of its versions (a change to its `lending` block restarts
none, and a change to a tool server restarts the connector that names it alone), a change to a space those of every
version in it, a change to a global LLM or data source every version's. The MCP server answers only for the revision it
loaded, so an exchange that spans a rollout may end in "I don't know".

## Validation

The loader refuses a set of documents and names the file, the document and the field for:

- an unknown field;
- a `Space` that lists a blank, spaced or repeated role, or `*`; a space may list none;
- an `Airlock` without `spec.space`, or whose `spec.space` is no `Space`; without `access.callers`, at least
  one; that lists a blank, spaced or repeated role, or `*`; its own roles may be none, and need not be the
  space's; whose `access.clients` or `access.toolCallers` lists a blank, repeated or spaced client id, or `*` (`* is no wildcard: list each client id`); either may list none;
- an `AirlockVersion` without `spec.airlock`, or whose `spec.airlock` is no `Airlock`; without `spec.version`,
  or with one that breaks the [version name](#names-ids-and-revision) rule; whose `metadata.name` is not
  `<airlock>-<version>`; a chat version without `prompt`, without `llm`, or whose `llm` resolves to nothing
  (`hr-contracts-v1: llm gpt is no model of it, of Airlock hr-contracts, of Space hr-space or of AIsolate`); with an
  `access` or a `dataSources` of its own, unknown fields there;
- an `AirlockVersion` with a `spec.gateway` that lists no model, lists one twice or one no level of its catalogue
  defines, that lists a blank, spaced, repeated or `*` client in `onBehalfOf`, or that sits beside `llm`, `prompt`,
  `tools`, handlers, `jar` or `draft` ([A gateway's document](#a-gateways-document));
- an `Airlock` whose `spec.toolServers` lists an entry without an `id`, with an id against the rule or one listed twice,
  without a `url` or with one that holds a user, a query or a fragment, is neither `https` nor `http` to a service
  inside the cluster, or breaks the address rule, without an `audience`, or with a blank `clientId` or one that holds a
  space ([An airlock's tool servers](#an-airlocks-tool-servers); the cases are
  `conformance/cases/documents/tool-servers.json`);
- an `AirlockVersion` with a `spec.connector` that names no tool server or one its airlock does not define, that lists
  no tool or one with a `/`, or that sits beside `llm`, `llms`, `prompt`, handlers, `jar`, `draft` or `gateway` ([A
  connector's document](#a-connectors-document); the cases are `conformance/cases/documents/connector.json`);
- an `Airlock` whose `spec.lending` breaks one of the rules of [An airlock's lending](#an-airlocks-lending), in the
  sentences it lists there;
- an `AirlockVersion` with a name in `spec.tools` that holds a `/` and is not `<airlock>/<tool>`
  ([A borrowed tool](#a-borrowed-tool));
- an `AirlockVersion` whose `spec.draft` has no `testers`, or whose testers hold a blank e-mail, one with a space or no
  `@`, or one twice;
- a second `Global`, or one not named `aisolate`;
- an LLM without an id, with a bad id or one its list holds twice, without a `url` or a `model`, or with a
  provider the airlock pod has no client for (`ollama`, `openai` and `bedrock` are the providers), or with an
  `apiKey`: an `openai` model names its key's Secret (`secretRef`), which only AIsolate sets; a `bedrock` one
  without its `secretRef` (which refuses a version's own, whose models take none), or whose URL names no AWS
  Region;
- a data source without an id, with an id other than lowercase letters, digits, `_` or `-`, or with an id its
  document lists twice;
- a version that lists tools of its own (names without a `/`) or handlers but has no `spec.jar`; with one: no
  `jar.digest`, or a tool of its own in `tools` that is not one of `jar.tools`;
- a blank or repeated name in a list of roles, callers, machine clients, tool callers, tools or handlers;
- a URL that carries a credential (a user or password in `user[:password]@`, or a `user`, `username`,
  `password`, `token`, `key` or similar parameter), or that names no host.

The controller adds its own checks for a connector: the host of its tool server is mapped, its tool server names a
`secretRef`, and, on an install without a backend, that Secret holds a `clientSecret` ([A connector's
document](#a-connectors-document)). The deploy adds three refusals: a `spec.connector` and a `spec.toolServers` in a
project's documents, and a project that names a connector the backend already holds.

An airlock pod with a problem refuses to start. The command that checks a release before it is applied is in
[Validate the documents](release.md#validate-the-documents); what the controller checks on top is in
[What the controller checks](release.md#what-the-controller-checks).
