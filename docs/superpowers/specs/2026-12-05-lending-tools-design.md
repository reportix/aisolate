# Lending tools between airlocks: design

- **Date:** 2026-12-05
- **Status:** designed section by section on 2026-12-05; this document awaits review; not yet built
- **Decisions taken with:** Federico Cavalieri
- **Related:** [Outside agents](2026-12-02-outside-agents-design.md), whose door to the tools this design builds on
  and which left "airlocks that call other airlocks" out; [Builders](2026-12-02-builder-design.md), whose built
  versions follow the tools of the version they were built from;
  [Audit text sealing](2026-12-02-audit-text-sealing-design.md), which seals the lines

## 1. Problem

An airlock is one boundary: its own tools, its own data sources, its own rules, in a pod pair of its own. That fits
a use case that belongs to one team. More and more use cases do not: one answer needs the headcount that the HR team
governs and the budget that the finance team governs.

AIsolate gives such a use case two ways today, and neither holds.

- **One wide airlock.** One team deploys every tool and holds every credential. It works, since an airlock reads
  several data sources and the rules decide per person. It also puts every department's credentials and rules in
  one team's hands, which is what the departments' own airlocks existed to avoid.
- **An agent outside.** An agent built elsewhere calls each airlock's tools through its door. The rules hold, and the
  rows leave AIsolate: the combined answer is made where nothing grounds it, checks it or seals its record.

What is missing is a way for a team to build a combined use case inside AIsolate, as an airlock, from tools that
stay with the teams that own the data.

## 2. Goals and non-goals

**Goals**

- An airlock can use tools of other airlocks. Each call runs in the airlock that owns the tool, under that
  airlock's rules, for the person asking.
- The team that owns a tool decides who borrows it, tool by tool, and can withdraw it.
- Combining never widens what a person sees: through a borrowed tool a person gets exactly the rows they get by
  asking the lending airlock.
- The lending team's record of who read its data is written by its own pod.
- The MCP server stays unreachable from outside its pod pair.
- A combined answer is grounded, verified, recorded and sealed as any answer.

**Non-goals**

- Asking another airlock a question and composing its answer. Rows cross, not answers.
- Lending onward. A borrowed tool goes no further than the airlock that borrowed it.
- Letting the lending team limit which models its rows reach.
- Lending between installs.
- Raising the three tool calls an exchange may make.

## 3. Decisions

| # | Decision | Chosen |
|---|---|---|
| 1 | Who owns what | Separate teams: each keeps its airlock, tools, rules and credentials; a third builds the combined airlock |
| 2 | What crosses | Rows, through tools. Not answers |
| 3 | How a team agrees to lend | Its airlock names the borrowing airlock and, for each, the tools |
| 4 | Which version's tools are lent | The lending airlock marks one of its versions; borrowers follow it |
| 5 | Limits on the borrower's models | None. Naming the airlock is the consent; the lending team is kept informed |
| 6 | The mechanism | Pod to pod: the borrowing airlock pod calls the lending version's airlock pod |

Three rules follow from them and hold throughout:

- **A person is admitted on both sides.** A role at the borrowing airlock to ask, and a role at the lending airlock
  for each borrowed call.
- **No lending onward.** A borrowed tool is not offered at the borrowing airlock's door and cannot be lent again.
- **Both runtimes.** The Java and the Python airlock lend and borrow alike, in every pairing.

The names of fields, events, settings and limits below are this design's own choices, open to review.

## 4. What a developer writes

### 4.1 Lending

A new block on the lending airlock, written by a deploy or in the airlock's form in the AIsolate UI:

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

- Absent or with an empty `to`, the airlock lends nothing, and nothing of this design exists for it.
- `version` is a chat version of this airlock that is not a draft. A gateway runs no tool and cannot lend.
- `to` names each borrowing airlock with its space. Airlock ids are unique across an install, but an id can be freed
  and taken by another team; the space ties the lending to the team it was meant for. An entry whose airlock is not
  in that space lends to nobody.
- `tools` lists the tools lent to that airlock, by the names the lending version lists. There is no wildcard.
- An airlock cannot lend to itself.
- A developer of the lending airlock's space or the admin writes the block, as they write `access.toolCallers`.
- Saving is refused when a tool is not one the lending version lists:
  `Airlock hr-contracts: lending.to[0].tools read_payroll is not a tool of version v2`.

### 4.2 Borrowing

A borrowing version names a borrowed tool beside its own, as `<airlock>/<tool>`:

```yaml
apiVersion: aisolate.dev/v1
kind: AirlockVersion
spec:
  airlock: workforce-cost
  version: v1
  tools: [estimate_cost, hr-contracts/read_headcount, budget/read_budget]
```

- A tool's name has no `/`, so the form is unambiguous. The lending airlock's version is never named.
- A borrowing airlock declares nothing on its `Airlock`: the lending side holds the agreement.
- A version borrows from at most `platform.lending.maxAirlocks` airlocks (8).
- A gateway version borrows nothing.

### 4.3 What a deploy refuses

- A borrowed tool that is not lent to this airlock:
  `aisolate.yaml: AirlockVersion workforce-cost-v1: spec.tools hr-contracts/read_headcount is not lent to this
  airlock`. The sentence is the same whether the other airlock does not exist, has no such tool or lends it to
  someone else, so it tells a developer nothing about another team's airlock.
- A name the models cannot take. A borrowed tool is offered to the model as `<airlock>__<tool>` (section 5.4), and
  the deploy refuses one that is longer than 64 characters, holds a character outside `A-Z a-z 0-9 _ -`, or equals
  the name of another tool of the version.
- More lending airlocks than `platform.lending.maxAirlocks`.

An install without a backend has no deploy. There the controller makes the same checks when it renders the
version, puts what it refused in the version's `status.problems`, and leaves the tool out.

### 4.4 Built versions and drafts

- A built version follows the tools of the version it was built from. Once a developer opens a borrowing version
  for building, a builder chooses among its tools, the borrowed ones included, with no change to building.
- A draft of a borrowing airlock calls borrowed tools for its testers alone. The tester check is the borrowing
  airlock's, made before any borrowed call.

## 5. The path of a call

```
person → borrowing airlock pod → lending version's airlock pod → its MCP server → its data source
```

### 5.1 What the controller prepares

For each entry of a lending block whose borrowing airlock exists in the named space, the controller:

- creates one secret, 32 random bytes. The airlock pods of every version of the borrowing airlock read it, with the
  address of the lending version's airlock pod. The lending version's airlock pod reads its SHA-256, with the
  borrowing airlock and the tools lent to it;
- adds one rule to two NetworkPolicies: egress from the borrowing airlock's airlock pods to the lending version's
  airlock pod, and ingress there from those pods, on the lending port alone.

Removing an entry, moving `version`, stopping the lending version or deleting either airlock undoes or redoes both
in the same reconciliation. A secret is made anew whenever a lending is made anew.

Making, changing or withdrawing a lending restarts no pod of either airlock: one team's decision never interrupts
another team's airlock. The pods read what the controller wrote from files they already mount, so a change reaches
them within about a minute, not at once.

### 5.2 The lending entry

The lending version's airlock pod serves a second port, 8082, with one endpoint, `POST /lending/mcp`: the Model
Context Protocol over HTTP in its stateless form, answering the handshake, `tools/list` and `tools/call`, as the
door does.

- The ingress does not route to the port, and the pod's NetworkPolicy admits the borrowing airlocks' pods to it and
  nothing else. It is unreachable from outside the cluster.
- Every chat version's airlock pod serves the port. A version that is not its airlock's lending version holds no
  hash, so it answers 404 to everything there.
- A request carries the person's token in `Authorization`, the secret in `AIsolate-Lending`, and the borrowing
  version's name in `AIsolate-Borrowing-Version`.

### 5.3 The checks

In this order, for a list and for a call:

| # | Check | On failure |
|---|---|---|
| 1 | The secret is one the pod holds a hash of: this says which airlock borrows | 404, no line: as if nothing were there |
| 2 | The person's token, as gate 1 | 401 |
| 3 | The person, as gate 2 with the lending in the place of `callers` and `toolCallers`: a role the lending airlock's space or the airlock lists. A machine client is admitted when the lending airlock's own `access.clients` lists it | A list answers no tools; a call is refused with a `refusal` line, reason `role`, and the borrowing pod is given an empty result |
| 4 | For a call: the tool is lent to this airlock and the version lists it | An MCP error, and a `refusal` line, reason `tool` |
| 5 | For a call: the person's limit, `platform.tools.callsPerMinute`, counted with their calls through this airlock's door | An MCP error that names the limit, and a `refusal` line, reason `limit` |

The lending airlock's `callers` and `toolCallers` are not consulted. They say which clients people may use to reach
that airlock; here the borrowing airlock stands in their place, and the lending team agreed to it whichever client
a person used. The borrowing airlock checks its own `callers` as always.

Then, for a call, the pod gets the person's audit key, relays the call to its own MCP server with the person's
token, the airlock's revision and a mark that names the borrowing airlock, writes its audit line (section 6) and
returns the result. With a full audit buffer it refuses, as it refuses a question: a lent call is never served
without its record.

The MCP server validates the token again and admits again, as for every call. The plan makes both MCP servers
accept, for a call that carries the mark, the airlock's lending (that borrowing airlock, that tool) in the place of
its callers. The mark selects which list is consulted, never whether a role is needed, and the rules apply as for a
question. Nothing else of the MCP servers changes.

### 5.4 The tools the model sees

An airlock pod asks its MCP server for its tools at each exchange, with the person's token. It asks each lending
airlock the same way: one `tools/list` per exchange, in parallel, three seconds at most.

- A list returns the tools lent to this airlock: name, description and input schema, as the lending version's MCP
  server gives them.
- The model is offered each as `<airlock>__<tool>`, for example `hr-contracts__read_headcount`. Events, evidence
  and the audit trail keep the documents' form, `hr-contracts/read_headcount`.
- A person the lending airlock does not admit gets an empty list, so the model is not offered that airlock's tools
  in that exchange and spends none of its three calls on them. Nothing tells the person why, as a rule that gives
  nothing tells nothing.
- A lending airlock that does not answer, or a listed tool that is no longer lent, is a tool error of the exchange
  (section 8).
- Nothing is kept between exchanges: each one sees the lending as the pods hold it then.

### 5.5 What comes back

- The tool's result as the lending airlock's own loop receives it: `entity`, `row_count`, `columns`, `rows`,
  `labels`, `rule_version`, `rules`, `obligations_hash`, `sql_hash` and `data_source`.
- At most 100 rows per call, the tools' existing cap.
- Deny stays silent. A person the rules give nothing gets `row_count` 0.
- The borrowing pod makes it an evidence of its exchange and records the lending airlock and version with it. A
  figure of the answer cites a cell of that evidence, so grounding and the verifiers work as with a tool of the
  airlock's own. The SDKs' evidence gains the lending airlock's id, empty for a tool of the airlock's own.
- A borrowed call is one of the exchange's three tool calls.

## 6. The audit trail

One question leaves two records, joined by the trace id of the exchange: the lending entry takes the trace context
of a pod that proved itself by its secret.

| Where | Line | Readable | Sealed for the person |
|---|---|---|---|
| The borrowing airlock | The exchange, as today | Each borrowed call names the tool as `hr-contracts/read_headcount`, the lending airlock and version, its data source, the row count, the rule version, the matched rules, `obligations_hash`, the hashes of the SQL and the rows, the error if any | The question, the answer, the grounding and each call's arguments |
| The lending airlock | One `tool_call` per borrowed call, as at the door | The door's fields, and `borrower`: the space, the airlock and the stated version | The arguments |

- **Each pod writes its own.** The lending team's record of who read its rows, through which airlock, is written by
  the lending version's pod and stands in that airlock's own hash chain.
- **Refusals** at the lending entry are `refusal` lines of the lending airlock with their reason and `borrower`. On
  the borrowing airlock's line the call shows no rows or its error.
- **Openings are unchanged.** An opening is requested for a space or an airlock. The lending team may ask to read
  the arguments of calls into its tools; the borrowing team may ask to read its questions and answers; neither
  reads the other's.
- **The rows are not recorded,** as in every line. Their hash is on both lines.
- **The version on the lending airlock's line is stated by the borrowing pod.** The secret proves the airlock, not
  the version. The documentation says so.
- **A list leaves no line.** It returns descriptions, and no rows.

## 7. What each side sees

### 7.1 The lending team

A **Lending** section on the airlock's page in the AIsolate UI:

- who borrows which tools, and each borrowing version with its models;
- calls and people per borrowing airlock, by day, as numbers alone;
- before `version` is moved: which lent tools the new version lacks or lists with a different input schema, and who
  borrows them;
- the record of section 7.3.

### 7.2 The borrowing team

On the version's page: the borrowed tools, the airlock each comes from, whether each is lent at this moment, and the
tool errors of the last day by lending airlock.

### 7.3 The lending record

A new append-only table, `lending_events`, written as the record of building is.

| Event | Written when | Holds |
|---|---|---|
| `lent` | An entry is added | The borrowing airlock, the tools, who, when |
| `tools_changed` | An entry's tools change | Before and after |
| `version_moved` | `lending.version` changes | Before and after |
| `withdrawn` | An entry is removed, or the lending airlock or version is deleted or stopped | The borrowing airlock, why |
| `borrower_version` | A version of a borrowing airlock starts to borrow from this airlock, or changes its models while it does | The version and its model ids |

`borrower_version` is how the lending team learns that its rows reach a new model (decision 5). The Lending section
marks the rows a developer of the space has not yet seen.

### 7.4 The API and the metrics

- `GET /v1/spaces/{space}/airlocks/{airlock}/lending`: the block, the borrowing versions with their models, and the
  counts. `GET …/lending/events`: the record. For the admin, the auditor and a developer of the space.
- The airlock's `PUT` and the deploy take `lending`. The answers of `GET …/airlocks/{airlock}` carry it.
- Discovery is unchanged: a borrowed tool is in its version's `tools`, as named.
- Both airlocks count lent and borrowed calls by lending airlock, borrowing airlock, tool and outcome.

An install without a backend has the documents, the pods' lines on stdout and the metrics, and no record or page.

## 8. Change and failure

**On the lending side**

- **Moving the lending version** moves every borrower once the pods have read the change, within about a minute.
  Until then a borrowed call is served by the version that lent before, or fails as a tool error. A lending that
  names a tool the new version lacks cannot be saved, so a tool is taken from a borrower only by removing it from
  the lending.
- **Withdrawing a tool or an airlock** deletes the secret and closes the network path at the next reconciliation.
- **A tightened rule** reaches every borrower as it reaches the lending airlock's own askers: when the lending
  version is deployed again with it, or when `lending.version` moves to a version that carries it.

**In the borrowing airlock**

- **The version keeps running.** One lending airlock that withdrew or does not answer does not stop it.
- **A tool its version lists and the lending airlock no longer lends** is not offered to the model. Each exchange
  reports it among the answer's tool errors and on its audit line, before the model is asked, and the version's
  page and `status.problems` say it. The person learns that a source was unavailable.
- **A lending airlock that does not answer the list** within three seconds: its tools are tool errors of that
  exchange, in the same way.
- **A call that fails or times out** is a tool error by its fixed sentence. The borrowing pod does not retry.
- **A call over the person's limit** is a tool error that names the limit.

**Bounds**

- No chains and no loops: a call passes through one lending airlock, never two.
- A borrowed call counts among the exchange's three.
- The exchange's own time limit holds whatever the lending airlocks do.

## 9. What changes in what AIsolate promises

- **Rows reach another team's airlock.** Until now an airlock's rows went to its own model, or through its door to
  the clients it named. Now they also go to each airlock it lends to: into that airlock's pod, its handlers and its
  model. The lending team decides it per airlock and per tool, and nothing is lent by default.
- **The airlock pod's NetworkPolicy gains rules.** One per lending, between two airlock pods. The MCP server's
  policy is unchanged: its own airlock pod alone.
- **The gates.** Gate 2 and gate 5 each gain a third form, beside the question's and the door's, with the lending
  in the place of the callers. Gate 3 lists borrowed tools among those the version lists.
- **What a person sees is unchanged.** The same token, the same rules, the same rows as at the lending airlock.

## 10. Residual risks

- **The lending team's figures are in the borrowing airlock's answers.** They are kept in its conversations, sealed
  for the person, and whoever is granted an opening on the borrowing side reads them there.
- **The borrowing team's code handles lent rows.** Its handlers and its model see the rows of the person asking.
  That code can write them to its pod's log. A lending team trusts the borrowing team with what it lends, and the
  documentation says so where it describes the lending block.
- **Rows that are harmless apart may tell more together.** A person entitled to two departments' rows now receives
  them in one answer. Nothing here judges that.
- **Text in one team's rows can steer the model towards another team's tools.** The model reaches only what the
  asking person may see, in at most three calls.
- **The borrowing pod holds the person's token,** as every airlock pod does, and can present it wherever a tool is
  lent to it, for the tools lent to it.
- **Whoever reads the namespace's Secrets reads the lending secrets.** A call still needs a valid token of a person
  the lending airlock admits, and a pod the NetworkPolicy lets through.
- **The lending team sees who uses the borrowing airlock,** for the calls that reach its tools: the person is
  readable on its lines, as on any line.
- **Three calls bound a combined answer.** An exchange that needs four sources cannot have them. Section 14.

## 11. Testing

Each promise has a test that fails when it breaks.

| Promise | Test |
|---|---|
| A person gets through a borrowed tool the rows they get at the lending airlock | The same person, both ways: equal row hashes; for a person with both roles, one role and neither |
| Only the airlock lent to can call | A pod without the secret, and another airlock's pod with its own: the network refuses, and past it the 404 |
| A borrowed tool goes no further | Absent from the borrowing airlock's door; a lending that names a borrowed tool cannot be saved |
| The MCP server is reachable from its own airlock pod alone | Checked from inside the cluster, as today |
| Neither team opens the other's sealed text | An opening on each side reads its own line and not the other |
| No lent call without its record | A full audit buffer on the lending side refuses the call |

- **Conformance cases** for the checks of section 5.3, the list, a call's result and both audit lines, in both
  airlocks; and for the lending form of gate 5 in both MCP servers.
- **The four pairings:** a Java and a Python borrowing airlock, each against a Java and a Python lending airlock.
- **The controller:** the secret, the two policy rules and the address, made and removed with the lending; a moved
  lending version; a borrowing airlock in another space than the one named.
- **The backend:** each refusal of section 4.3 with its sentence, the lending record, the two endpoints.
- **End to end, on a cluster:** two lending airlocks in two spaces, one borrowing airlock, a withdrawal and a moved
  lending version, checked against the lines each must leave.

## 12. Settings

| Setting | Default | Meaning |
|---|---|---|
| `spec.lending` (Airlock) | none | The version that lends, and to which airlocks which tools |
| `platform.lending.maxAirlocks` | 8 | The most airlocks one version borrows from |
| `platform.tools.callsPerMinute` | 30 | Unchanged; a person's lent calls into an airlock count with their calls through its door |

The Helm chart lives in its own repository and needs the new value, `spec.lending` in the `airlocks` resource
definition, and the lending port on the airlock pod's Service and NetworkPolicy.

## 13. Documentation to update

A new `docs/lending.md`; `docs/security.md` (the path of a lent call, the three gates, the network policies, what
leaves an airlock, the residual risks); `docs/documents.md` (the block, the borrowed name); `docs/api.md` (the
deploy's refusals, the two endpoints); `docs/audit.md` (`borrower`, the borrowed call on the exchange line);
`docs/develop.md` (borrowing in a project, the evidence's lending airlock, a borrowed tool's result in a project's
tests); `docs/build.md` (a builder's choice includes borrowed tools); `docs/concepts.md`; `docs/configuration.md`;
`docs/compliance.md`; `docs/observability.md`; the new template's README; and the release notes.

A third CLI template, in Python and in Java as the others, borrows from the `company-hr` template's airlock and
reads a budget of its own, so that the combined case can be shown. Its tests fake the borrowed tool's result
through the SDK's test support, which gains that.

## 14. Not in this design

- An exchange with more than three tool calls. A combined answer from more sources needs it, and it is a decision
  about the cost and the bounds of every exchange, not about lending.
- Asking another airlock for an answer instead of rows.
- A list of models on a lending, for a team whose rows may reach some models and not others. The lending is one
  entry per borrowing airlock, so the list can be added to it.
- Lending between installs, and lending a tool to an outside agent, which the door already does.
- A limit per borrowing airlock beside the limit per person.
- Keeping the lent tools' descriptions between exchanges.

## 15. Implementation plans

| Plan | Contains | Needs |
|---|---|---|
| M. The documents and the controller | Sections 4.1, 4.2 and 5.1: the block and the borrowed name in the documents and the loaders, the controller's secret, policies and address, its checks and `status.problems`, the chart's part | Nothing |
| N. The lending side | Sections 5.2, 5.3 and the lending airlock's half of 6, in both airlocks; the lending form of gate 5 in both MCP servers; their conformance cases | Plan M |
| O. The borrowing side | Sections 5.4, 5.5, the borrowing airlock's half of 6 and section 8, in both airlocks; the SDKs' evidence and test support; the four pairings | Plans M and N |
| P. The backend, the AIsolate UI and the rest | Sections 4.3, 4.4 and 7: the deploy's refusals, the lending record, the two endpoints, the Lending section and the version's page, the template, the documentation, the end-to-end run | Plans M, N and O |
