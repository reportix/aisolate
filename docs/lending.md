# Lending tools between airlocks

An airlock is one team's boundary: its tools, its data sources, its rules. A use case that needs two teams' data
does not fit in one. Lending lets the team that owns a tool lend it to another team's airlock, which builds the
combined use case from tools that stay with their owners. This page is for both teams: the one that lends and the
one that borrows. The files, the pods and the controller's part are in [Documents](documents.md#an-airlocks-lending),
[Security](security.md#lending-between-airlocks) and [Configuration](configuration.md#lending); this page says what
a team writes, what it sees and what happens when a lending changes.

## What lending is

- **Rows cross, not answers.** A borrowing airlock calls a lent tool and receives its rows, as an evidence of its own
  exchange. Its model writes the answer, and its grounding and verifiers check every figure. Nothing asks the lending
  airlock a question.
- **Each call runs at the lending airlock,** under its rules, for the person asking. Through a lent tool a person
  reads exactly the rows they read by asking the lending airlock. Combining never widens what a person sees, row by
  row; rows that are harmless apart reach one answer together, which nothing here judges ([Security, Residual
  risks](security.md#residual-risks)).
- **No lending onward.** A borrowed tool goes no further than the airlock that borrowed it: it is not offered at that
  airlock's door and no lending can name it.
- **Both sides admit the person.** A person needs a role at the borrowing airlock to ask, and a role at the lending
  airlock for each borrowed call. A person the lending airlock does not admit is offered none of its tools, and the
  borrowing airlock's model never learns why.
- **The lending team decides,** per borrowing airlock and per tool. Nothing is lent by default.
- **Java and Python airlocks lend and borrow alike,** in every pairing.
- **A connector lends as a chat version does.** The lending version may be a connector of the airlock, a version that
  offers the tools of an outside tool server ([Documents](documents.md#a-connectors-document)): it is named in
  `lending.version`, its tools are the ones it lists, and a borrower lists them as `<airlock>/<tool>` as any lent tool.
  The borrowing pod's `borrowed.json` names each lending version's `kind`, `airlock` for a chat version or `connector`
  for a connector, written by the controller from the lending version's document ([Configuration,
  Lending](configuration.md#lending)). A connector borrows nothing. **A connector's pod serves the lending entry,** and
  lends its tool server's read-only tools as the person asking: it exchanges their token at the identity provider for
  one meant for the server, lists the server's tools and calls them with it, and answers the borrowing pod rows, or
  passages, in the form any lent tool answers ([Connectors](connectors.md)). The borrowing pod reads a connector's
  result by the `kind` `borrowed.json` gives, never by what the result says of itself, and only in the one form a
  connector writes rows or passages; anything else is a failed call. It judges no claim of whom, when or in what unit
  on those rows, tells the model when a result was cut, and checks a quote of passages as a document's
  ([Connectors](connectors.md#what-the-borrowing-team-sees-now)).

## Lend a tool

The lending team writes a `lending` block on its airlock:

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
        tools: [read_contract_terms]
```

A developer of the airlock's space or the admin writes it. There are two places:

- **The airlock's form** in the AIsolate UI: on the airlock's Edit page, the **Lending** field asks for the version
  that lends and, for each borrowing airlock, its space, its id and the tools to tick among those the version lists.
  The form sends the stored block back on every save of the airlock, from every tab, so a save of another field never
  drops a lending. Taking every entry out sends no block, and the form says first: "Saving withdraws every tool this
  airlock lends."
- **A deploy.** The project's `Airlock` document may carry `lending` ([Documents](documents.md#an-airlocks-lending)).
  A file with the key replaces the stored block whole, and `lending: {to: []}` withdraws every entry. A file without
  the key keeps the stored block.

On the airlock's `PUT` the key is not optional: absent or `null`, it withdraws every entry
([API](api.md#endpoints)). Anything that writes an airlock sends the block it read, or the one it means.

### What saving refuses

The block's own rules are the loader's, in its words without the `spec.` prefix, from the one function the loader and
the backend share ([Documents](documents.md#an-airlocks-lending) has the list): `lending.version is required`,
`lending.to[0].tools hr-contracts/read is a borrowed tool: no tool is lent onward`, and the rest. What depends on the
versions is checked at the end of the save, after a deploy has saved its version too, so that one deploy may create a
version and lend it:

| Sentence | When |
|---|---|
| `lending.version <v> is no version of this airlock` | the airlock has no such version |
| `lending.version <v> is a gateway: a gateway runs no tool and cannot lend` | the version is a gateway |
| `lending.version <v> is a draft: a draft answers its testers alone and cannot lend` | the version is a draft, or awaits approval |
| `lending.to[<i>].tools <t> is not a tool of version <v>` | the version does not list the tool; a deploy prefixes `Airlock <id>: `, as in `Airlock hr-contracts: lending.to[0].tools read_payroll is not a tool of version v2` |

Only a block with at least one entry is held to the versions: a block with none is saved as it is. A stopped or Invalid
built version is a chat version and no draft, so it may be named: it lends nothing while it runs nothing.

A connector may be the lending version, as a chat version that is no draft may. The backend checks the tools lent
against the connector's `tools` as it does against a chat version's (`lending.to[<i>].tools <t> is not a tool of version
<v>`), and a save of the connector that drops a lent tool is refused as below. A connector counts among the airlocks a
version borrows from (`platform.lending.maxAirlocks`), by name, as any lending airlock does.

A save of the lending version that drops a lent tool is refused too, by the version's form and by a deploy:

`tools: <t> is lent by this airlock's lending (lending.to[<i>]); take it out of the lending first`

A tool is taken from a borrower only by taking it out of the lending. Saving the *opened* version of a built lending
version so that the built one turns Invalid is not refused: like stopping it, that makes the lending lend nothing
while it runs nothing, and the record says so (`withdrawn`, why `version`).

### What the borrowing team's code can do with the rows

A lending is trust. Once a lent tool is called, its rows reach the borrowing airlock's pod, its handlers and its
model, and nothing limits which models: naming the airlock is the consent, and the lending team is kept informed
([What each side sees](#what-each-side-sees)). The borrowing team's handlers can log the rows, as a handler of the
lending airlock's own can. The borrowing team's answers hold the lending team's figures, kept in its conversations,
sealed for the person, and whoever is granted an opening on the borrowing side reads them there.

### A new lending is served empty at first

A lending that is new answers empty for up to about 90 seconds. The lending airlock's pod relays the call at once,
but its MCP server has not read its copy of `lent.json`, so it admits nothing: the borrowing airlock gets `row_count`
0 and no error. Nothing tells the person that the tool read nothing. The window closes when the kubelet has synced the
mounted Secret into the lending pod, about 90 seconds after the save. Check a new lending after that.

## Borrow a tool

The borrowing team lists a borrowed tool in its version's `spec.tools`, beside its own, as `<airlock>/<tool>`:

```yaml
spec:
  tools: [read_budget, hr-contracts/read_contract_terms]
```

- A tool's own name has no `/`, so the form is unambiguous. The lending airlock's version is never named: the
  lending airlock's `lending.version` says which version's tool it is.
- A borrowing airlock declares nothing on its `Airlock`: the lending side holds the agreement.
- The model is offered the tool as `<airlock>__<tool>` (`hr-contracts__read_contract_terms`, two underscores). Events,
  evidence and the audit trail keep `<airlock>/<tool>`.
- A version borrows from at most `platform.lending.maxAirlocks` airlocks (8 by default).
- A gateway borrows nothing.
- A borrowed call is one of the three tool calls an exchange may make.
- A **draft** of a borrowing airlock calls borrowed tools for its testers alone: the tester check is the borrowing
  airlock's, made before any borrowed call.
- **Builders are offered borrowed tools.** Once a developer opens a borrowing version for building, a builder chooses
  among its tools, the borrowed ones included, each shown with the airlock that lends it and never with whether it is
  lent ([Build a version](build.md)).

### What a deploy refuses

A deploy of a borrowing version is refused (400, with the reasons) before the version is saved. Each sentence follows
`aisolate.yaml: AirlockVersion <name>: `:

| Sentence | When |
|---|---|
| `spec.tools hr-contracts/read_contract_terms is not lent to this airlock` | the tool is not lent: see below |
| `spec.tools hr-contracts/read_contract_terms: this version borrows from more than 8 airlocks (platform.lending.maxAirlocks)` | the tool's airlock is past the limit, counting airlocks in the order `spec.tools` first names them; the whole version is refused |
| `spec.tools <airlock>/<tool>: the model would see it as <airlock>__<tool>, longer than 64 characters` | the model's name for it is too long |
| `spec.tools <airlock>/<tool>: the model would see it as <airlock>__<tool>, which holds a character outside A-Z a-z 0-9 _ -` | the name holds a character the models do not take |
| `spec.tools hr-contracts/read_contract_terms: the model would see it as hr-contracts__read_contract_terms, the name of another tool of this version` | the version lists an own tool of that name |

The version's form in the AIsolate UI refuses the same, each sentence's `spec.tools ` read as `tools: `, as in
`tools: hr-contracts/read_contract_terms is not lent to this airlock`.

**The one sentence.** `spec.tools <airlock>/<tool> is not lent to this airlock` is the same bytes and the same status
whether the other airlock does not exist, has no such tool, lends it to someone else, lends it to an airlock of that id
in another space, or names a lending version that cannot lend (a draft, a stopped version). It is never worked out by
looking the other airlock up, because a lookup can answer 404 and a 404 tells. So the sentence tells a developer
nothing about another team's airlock. A deploy runs the check once more inside the version's save, and a lending
withdrawn between the two reads is answered in the form's words: the same sentence for every reason.

Building is unchanged: a built version's tools are a subset of its opened version's, which was checked when it was
saved, and the controller leaves out what is no longer lent.

## What each side sees

### The lending team

The airlock's page has a **Lending** section for the admin and the space's developers (the API also answers the
auditor), once the airlock has lent or been borrowed from. It shows numbers and names, never a question or an answer:

- **Who borrows which tools,** each borrowing airlock with its space, and whether it lends now. An entry that lends
  nothing now, because its lending version cannot lend or its airlock is not in that space, says so. Each borrowing
  version is shown with its models, the model that answers it as `{id, provider, model}`, resolved over the version,
  its airlock, its space and the global models, so an id redefined to name another model shows. Models a handler
  names at run time (`aisolate.llm("…")`) are not known to AIsolate, and so are not shown.
- **Calls and people per borrowing airlock, by day,** for the last 30 UTC days, today included, as numbers alone. A
  machine client's call counts as a person too, under its token's `sub`, which a line without an e-mail names as its
  user.
- **Before the version is moved:** for each other chat version that is no draft, which lent tools it lacks (all of
  them for a version that runs nothing) and which it lists with another input schema, and who borrows them. Input
  schemas are compared only when both versions' code carries them: code deployed before this release has none.
- **Which borrowers reach a connector.** Each borrowing version has a **Connectors** column: the lending airlocks that
  lend that version a tool it lists now from a connector, `records/archive, …`, or `none`. The entry's own lender is
  included when it is a connector, so that the column reads the same at every lender.
- **The record** of [lending events](#the-lending-record), newest first, with the rows a developer has not seen yet
  marked: every read of the record's newest page by a developer whose token carries an e-mail records its newest row as
  seen (of it and the row recorded before, the newer is kept), and a read of an older page records nothing. The admin,
  the auditor and a developer without an e-mail see no marks and mark nothing.

The two endpoints behind it, for the admin, the auditor and a developer of the space and for no one else, a builder
alone included: `GET /v1/spaces/{space}/airlocks/{airlock}/lending` and `GET …/lending/events`
([API](api.md#the-lending-endpoints)).

### The borrowing team

The version's **Tools** page has a **Borrowed tools** section: each borrowed tool, the airlock it comes from, whether it
is lent at this moment. A tool the airlock it comes from lends from a connector is marked: its **From** cell reads, for
instance, `archive (outside tool server)`. The mark says that a tool server outside AIsolate answers that tool and that
AIsolate's rules do not apply to its rows ([Connectors](connectors.md#what-aisolate-does-not-enforce)); it is worked out
from the lending side's rows alone, and a tool that is not lent carries none. Below it, a table **Tool errors in the
last day** has one row per lending airlock, in the order the version's tools first name them, with the errors of the
last 24 hours, each by a short label with its count (`lending airlock unreachable: 3, call limit reached: 1`; the labels
are the audit page's, [Audit](audit.md#reading-it)). A row says "none" when nothing failed, and "unknown" when the
backend could not read the errors. The count starts at the later of 24 hours ago and the version's creation, so a
version created again under a name shows none of the former one's errors. The same answer carries them: `borrowed` on
every version and `borrowed_errors` on the single version. `lent: false` is the same for every reason, as the deploy's
sentence is.

### The lending record

`lending_events` is an append-only table, as the record of building is: triggers refuse UPDATE, DELETE and TRUNCATE, and
a row joins the transaction of its step, so the record never names a step that did not happen. Every event names the
airlocks and versions as they were when it was written, and outlives them.

| Event | Written when | Holds |
|---|---|---|
| `lent` | an entry starts to lend: added to a block whose version can lend, or that version can lend again (built again, restarted, repaired) | the borrowing airlock, the tools, who, when |
| `tools_changed` | an entry that lends has other tools | before and after; a change of order writes none |
| `version_moved` | the block names another version | before and after |
| `withdrawn` | an entry stops lending | the borrowing airlock, the tools and `why`: `removed` (taken out of the block, or the block removed), `version` (the lending version can lend no more: it runs nothing, being stopped or Invalid) or `deleted` (the lending airlock is gone). The row's version is the last one the record held, so a `withdrawn` right after a `version_moved` names the new version |
| `borrower_version` | a running chat version of the borrowing airlock lists a tool the entry lends, or changes its models or the connectors it borrows from while it does | the borrowing version, its models, `[]` for a version with no model, and its `connectors`, `[{space, airlock}]`, `[]` for none |

`borrower_version` is how the lending team learns that its rows reach a new model, or begin to come from, or no longer
come from, an outside tool server: the row ends, in the AIsolate UI, `, and borrows from the connector records/archive`
(`the connectors records/archive and records/minutes` for two). The `connectors` are the same at every lender of that
borrower, and a change of them writes a new row as a change of model does. It is written whatever save caused it: the
version's own, its airlock's, its space's, the global models', a build, or the lending made anew. A version that stops
and runs again with the same model writes no row; one whose model changed while it was stopped writes one when it runs
again. The lending team is told the version and its models and never who saved it: the record answers `actor: null` on
these rows to a developer of the lending space, since the lending team is not told which person of the borrowing space
saved the borrowing version (the lending airlock's own audit lines name every person who asks through the borrowing
airlock). The admin and the auditor read every `actor` as stored, an auditor who also develops the space included, since
the auditor's role answers first; a developer reads `null` on `borrower_version` whatever their token carries.

How the record is written: a reconciliation compares what the rows say now with what the record last wrote and appends
the difference, just before each save of an airlock, a version, a space's or the global models, a build or a
publication step commits, as that save's actor, and every five minutes as `aisolate`. A change made by a path that did
not mark its transaction is recorded by the next marked commit anywhere, under that commit's actor, or by the schedule
as `aisolate`.

## Change and failure

### On the lending side

- **Moving the lending version** moves every borrower once the pods have read the change, within about 90 seconds. Until
  then a borrowed call is served by the version that lent before, or fails as a tool error. A lending that names a tool
  the new version lacks cannot be saved, so the section above shows first which borrowers the move would break.
- **A lending version that stops lending** because it runs nothing (Invalid, stopped, withdrawn) lends nothing, and the
  record writes `withdrawn`, why `version`. A published built version cannot be stopped by its builder; a restart makes
  a draft.
- **Taking a whole entry or the whole block out,** or deleting either airlock, deletes the lending's Secret and closes
  the network path: the controller writes the change at its next reconciliation, and the path closes when it does. A
  lending that is made again gets a new Secret.
- **Taking one tool out of an entry** closes nothing: the Secret exists once for each pair of lending and borrowing
  airlock, the egress rule once for each chat version of the borrower, and both stay. The tool is refused once the
  lending pod and its MCP server have read the refreshed `lent.json`, about 90 seconds after the save. Until then the
  borrowing airlock can still be offered the tool and served it, while the backend already shows it as not lent.
- **A tightened rule** reaches every borrower as it reaches the lending airlock's own askers: when the lending version
  is deployed again with it, or when `lending.version` moves to a version that carries it.
- **A withdrawn entry (or block, or airlock) reads `lender_unreachable` before `not_lent`.** For up to about 90 seconds
  after the withdrawal, the borrowing airlock's tool errors read `lender_unreachable` ("could not be reached through its
  airlock"), not `not_lent` ("is not available to this assistant right now"): the network path closes as the controller
  writes the change, and the borrowing pod's `borrowed.json` follows with the kubelet's sync of the mounted Secret. From
  then on the pod does not offer the tool at all and says `not_lent`.

Each window is the kubelet's sync of a mounted Secret, about 90 seconds. [The empty answer of a new
lending](#a-new-lending-is-served-empty-at-first) passes once the lending pod's copies are read. The withdrawal's
`lender_unreachable` passes once the borrowing pod reads its `borrowed.json`. A tool taken out of an entry is served
until the lending pod reads its copy. The backend's "lent now" is worked out from the stored rows, so it leads the pods
by that long.

### In the borrowing airlock

- **The version keeps running.** One lending airlock that withdrew or does not answer does not stop it.
- **A tool its version lists and the lending airlock no longer lends** is not offered to the model. The exchange says
  so to the person among its tool errors and on its audit line, before the model is asked, and the version's page
  shows `lent: false`.
- **A lending airlock that does not answer the list** within three seconds: its tools are tool errors of that
  exchange, in the same way (`lender_unreachable`).
- **A call that fails or times out** is a tool error by its fixed sentence. The borrowing pod does not retry.
- **A call over the person's limit** is a tool error that names the limit (`limit`): a person's lent calls count with
  their calls through the lending airlock's door, in `platform.tools.callsPerMinute`.

The bounds hold whatever the lending airlocks do: no chains and no loops (a call passes through one lending airlock,
never two), a borrowed call counts among the exchange's three, and the exchange's own time limit holds.

## The audit trail

One question leaves two records, joined by the trace id of the exchange ([Audit](audit.md#a-borrowed-call),
[Security](security.md#a-lent-call)):

- **The borrowing airlock** writes its exchange line as always. Each borrowed call on it names the lending airlock
  (`lender`: the space, the airlock, the version and its `kind`, `airlock` or `connector`), and `unavailable` lists the
  borrowed tools it could not offer. The question and the answer are sealed for the person.
- **The lending airlock** writes one `tool_call` line per borrowed call, as at the door, with `borrower` (the space, the
  airlock and the version). A refusal at the lending entry is a `refusal` line with its reason and `borrower`.
  A list leaves no line. A call whose arguments nest deeper than 497 levels, the deepest its line holds (a line nests
  at most 500 levels, three of them above the arguments), is refused when the entry reads it, as at the door: 400
  `-32602` `Invalid params`, nothing relayed and no line, so no lent call goes out without its record.
- **A connector's line** is the same line with `tool_server`, the outside server's id, and the hash of the tool as the
  server listed it ([Audit, A connector's lines](audit.md#a-connectors-lines)).
- **The version on the lending airlock's line is stated by the borrowing pod.** The secret proves the airlock, not the
  version. Nothing proves the version.
- **Openings are unchanged,** and each team opens its own line alone. The lending team may ask to read the arguments of
  calls into its tools; the borrowing team may ask to read its questions and answers; neither reads the other's.
- **Rows are recorded in no line.** Their hash is on both lines.
- **The Audit page** names the borrower on a lending airlock's line and the lender on a borrowing airlock's tool, and
  lists the tools an exchange could not offer with a word each.
- **The trace page** reads both lines and both teams' spans of a joined trace, and shows each team the spans of its own
  spaces and not the other's, with the exceptions of a fail-closed rule and a residual risk
  ([Observability](observability.md#a-borrowing-exchange),
  [Security, Residual risks](security.md#residual-risks)).

## Settings

| Setting | Default | Meaning |
|---|---|---|
| `spec.lending` on the `Airlock` | none | The version that lends, and to which airlocks which tools |
| `platform.lending.maxAirlocks` | 8 | The most airlocks one version borrows from, at least 1. The chart gives it to the controller and, as `AISOLATE_LENDING_MAX_AIRLOCKS`, to the backend, which refuses a deploy and a version saved in the AIsolate UI past it ([Configuration](configuration.md#backend)) |
| `platform.tools.callsPerMinute` | 30 | A person's calls into an airlock, the door's and the lending entry's together |

## An install without a backend

An install without the AIsolate UI has no backend and no deploy. The documents are applied by the organisation's
pipeline, the controller makes the checks of the version when it renders it, puts what it refuses in the version's
`status.problems` and leaves the tool out ([Documents](documents.md#what-a-version-may-not-borrow)). There are the
documents, the pods' lines on stdout and the metrics ([Observability](observability.md#metrics)), and no record, no
Lending section and no counts.

Only on such an install does the controller hold a connector back for want of the Secret its tool server names. A
connector held back so is the lending version all the same: each borrower keeps its entry and its egress rule toward a
pod that does not run, and its tools are told `lender_unreachable`, as a lender's that does not answer, until the
Secret exists ([Documents](documents.md#a-connectors-document)).
