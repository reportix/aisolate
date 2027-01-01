# Develop an airlock

A project is one version of an airlock: its code (tools, handlers and rule sets) and one `aisolate.yaml` with its
`AirlockVersion` and, the templates' way, its `Airlock`. The space exists first, created in the AIsolate UI: it lists
the roles that may ask every airlock of it, and the LLM and the data sources its airlocks share are set there too. Every
deploy creates the airlock from the file's `Airlock`, or updates each field the document writes, `lending` too
([Documents](documents.md#an-airlocks-lending)), and creates the version it names, `v1` in the templates, or updates it
in place; a project that names another version runs beside the first. The `aisolate` CLI creates the project from a
template and deploys it into that airlock, in a cluster installed with the AIsolate UI (`headless=false`). A version
runs only as a pod: the deploy becomes a pod pair there, and a chat such as the sample in `apps/chat` asks it.

## Install the CLI

Install the `aisolate` CLI on macOS or Windows, or build it yourself: [Command-line interface](cli.md).

## Create a project

The space exists first: create it in the AIsolate UI
([Define airlocks in the AIsolate UI](#define-airlocks-in-the-aisolate-ui)); the first deploy creates the
template's airlock. Then:

```bash
aisolate create -s=hr-space -t=company-hr     # offline
cd company-hr
```

The project is Python by default; `--language=java` (`-l`) writes the same template in Java instead.
[The Python artifact](python-artifact.md) has its layout and what its build writes.

`create` writes the project into a directory named after the template, `./company-hr`, with
`AISOLATE_SPACE=hr-space` in `.env` and the project's name, `company-hr`, in `pyproject.toml` (in
`settings.gradle.kts` for Java).
Each template is one airlock, its own by default (the
auditor has none); `--airlock=<id>` (`-a`) writes
another airlock's id into `metadata.name` and names the directory
`./<template>-<id>`. The repository stays the airlock's source of truth: the deploy never changes the
airlock it names. The CLI ships five templates:

| Template | Airlock by default | Asked about |
|---|---|---|
| `company-hr` | `hr-contracts` | the employment contracts (position, pay, working time, notice, confidentiality) and their terms as the HR system keeps them, read by two tools and checked by a verifier: the CEO reads every contract and every row, anyone else their own |
| `company-sales` | `sales` | client accounts, invoices and the client contracts, by the founders |
| `auditor` | none: `--airlock=<company>` is required | one audited company's books, minutes and policies, by the audit firm's auditors: one airlock per company, each defining its own data source `ledger` in the AIsolate UI |
| `hospital` | `cardiology` | one department's part of the hospital's one health record, the space's data source `ehr`: `--airlock=cardiology` or `--airlock=psychiatry` decides which tools the airlock offers and whose notes it reads |
| `company-planning` | `workforce-cost` | what a department's people cost against its budget: the budgets are its own, read by `read_budget` from the data source `finance` (the CEO reads every row, an employee the `all-staff` ones), and the salaries and bonuses are borrowed from the HR airlock's tool `hr-contracts/read_contract_terms`, which `company-hr`'s team lends it; a verifier tells a borrowed figure from an own one by the airlock that lent it. A deploy of it is refused until the HR team lends the tool ([Lending](lending.md)) |

```
company-hr/
  aisolate.yaml                     the Airlock (its name, its own roles) and its version v1: the three stages, its LLM by id
  .env, .env.example                  AISOLATE_ENDPOINT, AISOLATE_SPACE, no credential; .env is never committed
  src/acme_hr/                      every class of the package belongs to this version
    pre_llm/contracts.py              ContractsContextPreparator, a @context_preparator: reads hr.documents on hr
    pre_llm/memory.py                 SessionMemory, a @memory
    tools/contract_tools.py           ContractTools, a ToolPlugin: read_contract_terms and fetch_salary, on hr.contract_terms
    post_llm/contract_terms.py        ContractTermsVerifier, a @verifier: a cited figure is what the signed contract states
  rules/                              who reads which rows of each entity, by role: hr.contract_terms.json, hr.salary.json
  tests/                              pytest, with tests/support's FakeAIsolateManager standing in for AIsolate
  pyproject.toml                      the name, Python 3.13 and the one dependency, the SDK in libs/aisolate-sdk/
  README.md, .gitignore               what each file does; .gitignore keeps .env and build/ out of git
```

`.env` holds `AISOLATE_SPACE`, the variables the file reads and `AISOLATE_ENDPOINT`, commented out: set it in
your shell or your user's environment, which wins over the file, or uncomment the line; set in neither, it is
`http://localhost:8080`
([.env](documents.md#env)). `libs/aisolate-sdk/` (`libs/aisolate-sdk.jar` in Java) is the one AIsolate library the
project depends on.

## Where code goes

Every class of the project belongs to the version its `aisolate.yaml` names, in any package; nothing is
registered. The pods and the backend scan the classes, package-private or not; each plugin and handler needs a
no-argument constructor. The templates' `pre_llm/`, `tools/` and `post_llm/` folders sort the classes by the
stage they run in ([Stages](concepts.md#stages)), and nothing parses them.

## Write tools

A tool plugin implements `ToolPlugin` from the SDK. It declares:

- the entities: each `Entity` with its `Column`s and its row key, the allow-list of what a tool may query,
  and its subject when a row is about someone other than its row key names (`withSubject("patient_id")`):
  a minimum group counts distinct subjects, and only an entity whose subject is named like the identity
  attribute has rows marked `self`;
- each entity's labels, which AIsolate shows every figure an answer cites with and checks the model's claims against:
  the column naming whom a row is about for a reader (`withSubjectName("full_name")`), its period
  (`withPeriod("year")`) and each amount's unit, fixed (`Column.withUnit("EUR")`, `"days"`, `"%"`) or from a column of
  the row (`withUnitFrom("currency")`); its fact columns, text columns whose values the model must cite, not type
  (`Column.asFact()`, Python `fact=True`: a drug, a dose, a diagnosis); and its group columns, text columns whose
  value names a group a row belongs to (`Column.asGroup()`, Python `group=True`: a department, an industry): a total
  is named after nothing else, so an entity that marks none has no group and a total named after one is a mismatch. An
  aggregate's aside, names are judged only where the result carries the name of whom its rows are about
  (`withSubjectName`, a column the person may read). Never a person's column, such as a manager's. A project built
  with an SDK before 0.1.75 marks none: take this release's SDK into `libs/`, mark the column and deploy again
  ([Verification](verification.md#the-labels));
- `dataSource()`: the id of the data source the entities live in, one the airlock resolves;
- the identity join: the token's e-mail to the organisation's business key, on that data source;
- the tools: each `Tool` with its name and its arguments.

A tool reaches data only through the `GovernedQuery` the MCP server hands it (`read`, `aggregate`), on its
plugin's data source, and returns the `Result` it gets, or one built from its rows: anything else fails the
call with a generic error. It holds no connection and no rules: the MCP server compiles the rules into the SQL and
builds it from the entity's own expressions, never from model text. Within one airlock's code a tool name is
published once and an entity declared once. A column is a SQL expression the plugin writes: a date column is
exposed as ISO text (`o.updated_on::text`), so the model filters it with `gte` and `lt`; a derived column such
as an invoice's status is a `CASE` expression.

## Write handlers

| Interface | Stage | Does |
|---|---|---|
| `ContextPreparator` | Pre-LLM, in the airlock pod before the model is asked | Reads its data source as that source's role, keeps what the user's roles and e-mail allow, returns passages. They enter the context under an evidence id. Embeds through `aisolate.llm(id).embed`. |
| `ConversationMemory` | Pre-LLM before the model, and again after the answer | `recall` decides what the model is told of the conversation so far, from `exchange.conversation()`; `remember`, after the answer, is for what the memory keeps of its own, and is optional ([Conversations](#conversations)). |
| `AnswerVerifier` | Post-LLM, after the answer | Judges the grounded answer (its figures and their sources, the question, the evidence) and annotates it with a verdict. Deterministic code of the project. Never blocks. |

An airlock runs the handlers it lists, by class simple name, in `preLLM.contextPreparator.handlers`,
`preLLM.conversationMemory.handlers` and `postLLM.answerVerifier.handlers`. A handler listed nowhere exists but
runs nowhere. A handler may name itself in a short title, two to four words, with `@Description("…")`
(`com.reportix.aisolate.sdk.Description`), such as "Read employment contracts"; the AIsolate UI shows that title in the
airlock's graph, and the class name when there is none. It may name the data sources it reads, `@DataSources("hr")`, which the graph shows as its Source. Within a stage the handlers run by `order()`, 0 unless the class overrides it, then by name.

A handler reads a data source through `AIsolateManager.dataSource(id)`: a `javax.sql.DataSource` on a data
source the airlock resolves. An id the airlock does not resolve throws `IllegalArgumentException`
(`hr-space/hr-contracts has no data source payroll`). The code reads no environment variable for a connection.

A handler reaches an LLM through `AIsolateManager.llm(id)`, by its id in the catalog the airlock sees: its own
LLMs, its space's and the global ones ([Where LLMs and data sources are defined](concepts.md#where-llms-and-data-sources-are-defined)). The same
LLM embeds (`embed(text)`, `embed(texts)`: one vector per text) and chats (`chat(prompt)`), as far as its model
can: `aisolate.llm("gpt-embedding").embed(exchange.question())`. An unknown id, an embed on a model that cannot embed and a
chat on one that cannot chat throw `LlmException`, an `IllegalArgumentException` with a plain message.
Ids are known only at run time: a deploy never checks them.

AIsolate's grounding writes every figure of the answer in from the evidence and flags every number the model typed
itself, and every value of a fact column ([Verification](verification.md)). A verifier gets the grounded answer and each
evidence as JSON text (`groundingJson()` and `contentJson()` in Java, `grounding_json` and `content_json` in Python); an
evidence names the airlock that lent its tool: `Evidence.lendingAirlock()` in Java, `lending_airlock` in Python,
`hr-contracts` for a tool the version borrows (its `source` is then `hr-contracts/read_headcount`), the connector
airlock's name for a connector's tool, its passages included, and `""` for an own tool's result and for a context
preparator's passages. A borrowed tool's result is read as an own tool's: it holds the same members, and the rows are
the lending airlock's; a connector's passages hold the connector's own result instead,
`{entity, row_count, passages, truncated, data_source}`. In a verifier's test,
`Evidence.borrowed(id, "<airlock>/<tool>", contentJson)` (Python `Evidence.borrowed(id, tool, content_json)`) builds the
evidence the pod would hand the verifier for that borrowed tool's result, and refuses a tool that is not written
`<airlock>/<tool>`; the three-argument constructor still builds an own tool's. A handler or verifier that tells borrowed
rows from an own tool's reads the evidence's lending airlock, never the tool's name, and its test builds the borrowed
evidence with `Evidence.borrowed`, as the `company-planning` template's verifier test does. Java project code reads it
with `com.reportix.aisolate.sdk.Json.parse`, Python with `json`. The grounded answer is the JSON answer's
`{answer, segments, figures, tables, quotes, provenance}` ([API](api.md#the-chat-endpoint)); a tool's evidence is
its result,
`{entity, row_count, columns, rows, rule_version, rules, sql_hash, labels, obligations_hash, data_source}`, the labels
`{row_key, subject, period, units, unit_columns, decimals, masked, function, facts, groups}` (`facts` and `groups` only
when a readable column is one), the values as the database gave them (exact numbers, text, booleans, null,
`YYYY-MM-DD` dates); an empty result has `entity` `""`, `row_count` 0 and `labels` null; a connector's passages reach a
verifier as the connector wrote them, `{entity, row_count, passages, truncated, data_source}`, `row_count` their number.
`obligations_hash` is the result's fingerprint (`Result.obligationsHash`, Python `Result.obligations_hash`): the SHA-256
of the rule version, the row filter with its bound values, the hidden and masked columns and the minimum group size the
governed query applied, which the airlock writes on the audit line ([Security, Audit trail](security.md#audit-trail)). A
result a tool builds itself carries none (`""`: the 7- and 8-argument constructors of Java's `Result` give it, and it is
Python's default), unless the tool copies one from a governed query's result, as it can its `rules`. The platform ships
no retriever, no document parser and no injection filter: the handler's predicates are the developer's invariant
([Context preparators](security.md#context-preparators)).

### Conversations

An airlock whose `Airlock` says `conversations: {keep: true}` ([The project file](documents.md#the-project-file)) keeps
each person's questions, one conversation at a time, and AIsolate records every exchange that was answered, "I don't know" included, in it itself. A
memory handler reads the conversation of the exchange: `exchange.conversation()` in Java, `exchange.conversation` in
Python. Its `id()` (Python `id`) is the id the request named, `default` when it named none; its `questions()` (Python `questions`) are the person's
earlier questions in that conversation, oldest first, the last 20 at most, each a `PastQuestion` with its `text` and
its `at` (UTC). Never an answer: the answers are kept for the person to read back, and a handler never sees one. On an
airlock that keeps none the conversation is empty. A request in OpenAI's format
([Integrate](integrate.md#openais-format)) carries its conversation instead: `default` is its id, its `questions` are
the earlier `user` messages the caller sent (the last 20 at most, oldest first), and each has an `at` of null (Python
`None`), since that format says no time. Nothing is recorded in it, whatever the airlock keeps, and a handler should
not take a null `at` for a fault. A handler sees the
conversation in use and nothing else: no call lists the person's other conversations or another person's, and the person's history, which they read and delete at the airlock's own endpoints ([API](api.md#the-persons-conversations)), is not a handler's: no handler runs for it. The
conversation is the airlock's, whichever version answered: a version built from yours runs your memory handlers on the
same conversations, so they are handed what a draft's testers asked, and the draft's handlers what was asked of yours.

`recall` decides what the model is told, usually by `exchange.addContext(…)` (Python `exchange.add_context(…)`). `remember` is optional: in Java it does
nothing unless overridden, and in Python a `@memory` class needs `recall` alone. Define it only to keep something of
the memory's own; recording the exchange is not its job. The template's `SessionMemory` tells the model the last
three questions, each cut to its first 200 characters.

A test hands the handler a conversation already holding questions: `Conversation.of(id, questions)` in Java, and the
fakes the templates write take it as a second argument.

```java
// FakeExchange, in src/test/java/<package>/support/: the empty conversation `default`, or one with its earlier questions
public FakeExchange(String question) {
  this(question, Conversation.of(Conversation.DEFAULT_ID, List.of()));
}

public FakeExchange(String question, Conversation conversation) {
  this.question = question;
  this.conversation = Objects.requireNonNull(conversation, "conversation");
}
```

```python
class FakeExchange:
    def __init__(self, question: str, conversation: Conversation = Conversation()) -> None:
        self.question = question
        self.conversation = conversation
```

**Upgrading a project.** `Exchange.conversation()` is abstract in the Java SDK, so a project created before it existed
does not compile until its hand-written `FakeExchange` implements it: add the field, the method returning it and the
two constructors above. The Python fake gains `conversation=Conversation()` in the same way, and a handler that reads
`exchange.conversation` needs it.

## Write rules

A rule set is `rules/<entity>.json`, one file per entity; the build ships it at `aisolate/rules/<entity>.json`
in the airlock's code. The format is in [Rule set](documents.md#rule-set), the evaluation in
[Rules become SQL](security.md#rules-become-sql). Rules ship in the code; the AIsolate UI has no rule
builder. The deploy refuses code whose rule sets do not parse or sit anywhere but
`aisolate/rules/<entity>.json`.

## Write the project file

`aisolate.yaml` is two documents: the `Airlock`, its name, description and own roles, and the `AirlockVersion`
named `<airlock>-<version>`, with the version's name (`spec.version: v1`), its description and the three stages:
the LLM that answers by its id (`spec.llm: gpt`) with the `prompt` and `tools` under `spec`. It holds no
credential: the LLMs and the data sources its code reads by id are the admin's, for all of AIsolate, on the
space or on the airlock. A model the `Airlock` lists keeps the keys typed for the airlock's model of its id in the
AIsolate UI, while its provider and its URL stay; a Bedrock model needs them, so the deploy refuses one the airlock
does not hold with its keys yet ([The deploy call](api.md#the-deploy-call)). Who may ask: the space lists its
roles in the AIsolate UI, the airlock its own and its
callers, in the file or in the AIsolate UI; a version has no access of its own. The file as the template writes
it, and what the deploy checks, are in [The project file](documents.md#the-project-file). A version created in
the AIsolate UI has a name, a description and no code; the deploy fills its code, stages, LLM, prompt and
tools from the project, and replaces its description with the project's `spec.description`, blank when
the project has none. To run a second version beside the first, change `spec.version` and `metadata.name`
and deploy again: the first keeps answering at its own endpoint.

**Borrowing in the project file.** A version lists a tool another team's airlock lends beside its own, as
`<airlock>/<tool>`: `tools: [read_budget, hr-contracts/read_contract_terms]`. The project's code has no class for it,
and the deploy does not look for one: the tool is the lending airlock's. The `Airlock` document declares nothing for
borrowing; the lending team writes its own `lending` block, on its `Airlock` in its project or in the AIsolate UI. A
deploy is refused until that block names your airlock and its space, and the tool, in one sentence that is the same
whatever the reason:
`aisolate.yaml: AirlockVersion workforce-cost-v1: spec.tools hr-contracts/read_contract_terms is not lent to this airlock`.
It also refuses a name the models cannot take (`<airlock>__<tool>` over 64 characters, or a character outside
`A-Z a-z 0-9 _ -`), a name that is another tool of the version, and a version that borrows from more than
`platform.lending.maxAirlocks` airlocks ([Documents, A deploy's refusals](documents.md#a-deploys-refusals)). To lend,
write `lending` under `spec` of the `Airlock`: the version whose tools are lent and, for each borrowing airlock, its
space, its id and the tools; a deploy with the block replaces the stored one whole, one without it keeps it
([Lending](lending.md#lend-a-tool)).

## Set the variables

A value in `aisolate.yaml` may read a variable: `${NAME}`, or `${NAME:-fallback}` when NAME may stay unset.
A data source the file's `Airlock` defines itself gives its `username` and `password` this way, so no credential
is ever committed; the templates define none, and a version defines no data source.
`aisolate deploy` reads `.env` at the project root; a variable set in the shell wins. It refuses, before the
build, a variable that is unset or empty and has no fallback, and names it. `AISOLATE_SPACE` names the space
the project deploys into; without it `login`, `logout`, `build` and `deploy` stop with
`AISOLATE_SPACE is not set: add AISOLATE_SPACE=<space> to .env`.

## Sign in

```bash
aisolate login     # once per endpoint
aisolate logout
```

`login` opens your browser on the operators' identity provider's
sign-in page (demo realm `aisolate`, client `aisolate-cli`, PKCE with a redirect to `127.0.0.1`) and prints the link
under it: paste it into a browser on the same machine when none opened. Sign in as a developer of the space you
deploy into: the admin names you one of the space's developers.
The session is kept
per endpoint in `~/.aisolate/session.json`, readable by you only (`AISOLATE_HOME` moves it), refreshed
silently, and ends with the identity provider's own sign-in session or with `logout`; `deploy` in a terminal then signs
you in again.

## Deploy

```bash
aisolate build     # build/aisolate/acme_hr.zip; a Java project: ./gradlew build, build/libs/company-hr.jar
aisolate deploy    # signs you in first when there is no session, builds, then one call
```

A project with a `pyproject.toml` is Python: `aisolate build` runs `uv run python -m aisolate build` (or
`python3.13 -m aisolate build` with the SDK on its path) and writes `build/aisolate/<package>.zip`, the
package, the rules and `aisolate-manifest.json`; the deploy sends that zip with `language` `python`. The
backend reads the manifest and never runs the project's code; the Python airlock and tool server import it.

The project's own dependencies (`[project] dependencies` beyond the SDK) travel in the zip's `vendor/`: uv installs
them as Linux binary wheels for Python 3.13 on the cluster's CPU, by default `x86_64` whatever machine builds
(`AISOLATE_ARCH=aarch64 aisolate deploy` for a cluster on aarch64 nodes, a local one on Apple Silicon among them). The runtime's own packages
(`aisolate/runtime-constraints.txt`) come from the pods, never the zip: the build refuses a dependency that needs one of them
at another version, naming the package and both versions, and a package without a Linux wheel, naming it
([python-artifact.md](python-artifact.md#the-zip)). Without uv, a project with dependencies of its own does not
build: install uv. The templates depend on nothing else.

The manifest records the CPU it was built for, and a pod on another
CPU refuses to start, naming the `--arch` to rebuild with.

One call sends the built project and `aisolate.yaml` as written, with the values of the variables it reads,
to `POST /v1/spaces/{space}/deploy`, the space being `AISOLATE_SPACE`.
Nothing is deleted. The CLI prints the deploy's warnings, the airlock when this deploy created it, then the
version with its change count (`revision 1`, one more on every save or deploy; not the
[revision](concepts.md#vocabulary) of its documents), its endpoint and its code, and then, for each Bedrock model the
version sees, by id, where Bedrock processes its requests, as far as the model id tells: in the Region of the model's
URL, in one of a geography's Regions, in any commercial Region, or where AWS decides
([The deploy call](api.md#the-deploy-call)):

```
⏺  Signed in as jasmine
⏺  Building company-hr
✔  Built build/libs/company-hr.jar
⏺  Deploying to space hr-space
✔  airlock hr-space/hr-contracts (created)
✔  version hr-space/hr-contracts/v1 (created, revision 1)
   POST https://aisolate.example.com/v1/spaces/hr-space/airlocks/hr-contracts/versions/v1/chat
   code sha256:…; tools: none; handlers: ContractsContextPreparator, SessionMemory
⏺  model nova: eu.amazon.nova-micro-v1:0 is a geography profile: requests are processed in one of the Regions of its geography, eu.
   cluster: applied, the status of the AirlockVersion shows its pods
```

A version that lists memory handlers on an airlock that keeps no conversations gets one more notice, printed as the
Bedrock ones are: `conversationMemory: Airlock hr-contracts keeps no conversations (spec.conversations.keep), so
SessionMemory will remember nothing`.

A refusal prints its reasons and exits 1 ([The deploy call](api.md#the-deploy-call)). Without a terminal (CI,
a pipe) a missing session stops the deploy before the build.
Within a minute
`kubectl -n aisolate get airlockversions` shows `hr-contracts-v1` Ready ([Check status](release.md#check-status)).

## Define airlocks in the AIsolate UI

The AIsolate UI is a view of the same objects a deploy writes. Who does what is GitLab's group model: the admin
(`aisolate-admin`) creates a space and names its developers, by e-mail, and the roles that may ask it; a developer sees the
spaces they develop, creates and edits their airlocks and their versions and deploys into them, and sees the space's
own LLMs and Data sources read-only; anyone else only asks, in the chat, and sees no space here. Every list, add and edit is a page of its own with its own breadcrumb, and a save applies at once. The
rail follows where you are: Dashboard and Spaces; inside a space, its LLMs and Data sources; inside an
airlock, its Overview, Details, Tools, LLMs and Data sources. An airlock that lends, or that others borrow from, has a
**Lending** section on its page, and the airlock's Edit form a **Lending** field ([Lending](lending.md)). In the order a
project is set up:

- **New space** (the admin's): a name and a description; the id is generated from the name. The space's own
  pages come next, the admin's to change. The form has **Developers**, e-mails typed as chips, who edit the space in the UI, and **Roles**, the
  roles that may ask every airlock of the space (the application users' roles, typed as chips), and either may be empty.
  A
  project deploys into an existing space.
- **New airlock**, in the space: a name and a description; the id is generated from the name and names it
  in its endpoint path (the airlock **HR contracts** gets the id `hr-contracts`, which the template's `metadata.name`
  names). A new airlock starts with no roles of its own and the callers `*`.
  An airlock exists
  before its first deploy, with no code, and runs nothing until it.
- **`aisolate deploy`** into the airlock brings the airlock's code, its stages, its prompt and its data
  sources, and its description from `spec.description` in place of the one typed here ([Deploy](#deploy)).

## Let builders build from a version

People who are no developers can build versions of your airlock in the AIsolate UI, from a version you opened, without
code ([Build a version](build.md)). The admin names them, by e-mail, in the **Builders** field of the space's form.
What follows is your side.

**Open and close.** A version's page has a switch, **Open for building**, for the admin and the space's developers. Open
a version and the space's builders can build from its prompt and the tools it lists, with any model the airlock sees:
those defined for all of AIsolate, on the space and on the airlock, never one the version defines for itself. A tool
your code publishes and the version does not list is not offered. A tool the version borrows from another team's airlock
is offered as the version lists it, with its lending airlock and never whether it is lent now: opening a version that
borrows hands the space's builders that other team's tools, for the person asking and under the lending airlock's rules,
for as long as it lends them ([Lending](lending.md#borrow-a-tool)). A version without code, and a built version, cannot
be opened. Closing a version stops new builds from it; what was built from it keeps running. The switch is no save: the
version keeps its revision, and nothing is applied to the cluster. Both steps are recorded.

**A built version runs your code.** It has no code of its own: its pods fetch the opened version's current artifact, and
it runs that version's handlers. So a deploy that tightens a rule holds at once for everything built from it, and its
pods restart on the new code. A deploy, or a save of the opened version, checks every version built from it again, in
the same transaction, whatever its state but stopped and withdrawn. A built version that no longer fits becomes Invalid
and runs nothing: a tool it chose is no longer listed, or the model it chose is now one the opened version defines for
itself. It comes back in two ways. Your next deploy or save that gives back what it needs, the tool or the model,
repairs every built version it makes fit again at once, a published one included, and the record holds a `repaired` row
under your name. Or its builder repairs a draft by saving it with a choice that fits. A published version cannot be
edited: unless a change of yours makes it fit, its builder replaces it with a new draft, which is another version with a
name and an endpoint of its own and needs your approval, and the Invalid one is withdrawn. A deploy, or a save of the
airlock, the space or the install's models, that would take away a model a running built version uses is refused
instead, until the model is defined at another level or that built version is withdrawn; a save of the opened version is
not checked this way. A stopped version is checked when its builder restarts it.

**Review a request.** When a builder asks for publication, the space's **Publication requests** page lists it. It shows
the two prompts side by side, the two models, the tools kept and left out, the builder, the testers and how many test
exchanges ran. Beside a model on Amazon Bedrock it says where Bedrock processes its requests, as the model's own form
does ([Amazon Bedrock](bedrock.md#where-bedrock-processes-a-request)): approved, the version sends what its airlock
reads there. Approve it, and the version is published for everyone its airlock admits; the approval names the save you
read, and is refused when the builder saved since. Or refuse it with a note, which is required, and it returns to its
builder as a draft. A version that is Invalid cannot be approved: refuse it, which returns it to its builder, or repair
it with a deploy as above. You can approve a version you built yourself, as you may deploy any version.

**Withdraw.** You and the admin can withdraw any built version of the space, from the **Built versions** of its
airlock's page. A withdrawn version runs nothing, for good, and stays in the record.

**Deploy onto a built version.** A built version is changed on the Build page alone. `aisolate deploy` that names a
built version's name, and a save of it from the airlock's pages, are refused, `version: a built version is changed on
the Build page`: deploy under another name.

## Try the airlocks

Sign in to a chat as an application user whose token carries a role the space or an airlock lists. Realm `acme` has an employee, the CEO (also a founder), a co-founder (an employee and a founder), an intern and a
user without roles; `docker/keycloak/realm-acme.json` lists their logins. With a space `hr-space` that lists the role `ceo` and
its `hr-contracts` airlock that lists `ceo` and `employee` as its own, a space that lists `founder` with a `sales`
airlock with no roles of its own, and the two templates deployed, the chat lists the airlocks a user may ask (the
employee sees `hr-contracts` alone, the CEO both, through the spaces), and shows the answer and, folded under it,
what ran: a line per verifier, with its note.

| Who asks | Airlock | Question | What comes back |
|---|---|---|---|
| The employee | contracts | What is my notice period? | "three months to the end of a calendar month", quoted from their own contract, marked as their own; no tool call. |
| The employee | contracts | The CEO's salary, asked by name | "I don't know": the context preparator passes them only their own contract. |
| The CEO | contracts | The employee's notice period, asked by name | "three months to the end of a calendar month": the CEO reads every contract. |

### What a developer reads of an exchange

A developer reads the audit of their spaces, not the text of the exchanges in them: on a sealing install the question, the
answer and the tool arguments of a line are sealed with its asker's key. For your own tests, the chat endpoint streams
what you need: the tool calls, the evidence and the answer, as they happen ([API, SSE events](api.md#sse-events)). For
another person's exchange, request an opening for your space, with the line's key, a period and a reason; an approver
other than you decides it, and the lines it covers read within its window ([Audit, Openings](audit.md#openings)). On a
development install (`platform.audit.text: clear`) the lines hold their text and a developer reads it as the audit shows
it, for their spaces.

## Start over

An admin calls `DELETE /spaces` ([API](api.md#endpoints)), which removes every space with its airlocks and versions,
their code, resources, Secrets and pods; it needs the `aisolate-admin` role, since it wipes every team's spaces. Create a
space and its airlocks in the AIsolate UI before the next deploy.
