# Compliance map

Where AIsolate's controls sit against the frameworks supervisors cite: OWASP's Top 10 for LLM applications,
the EU AI Act, DORA and the NIST AI RMF. Each row names the control, where it is enforced and what it leaves
open. A control *maps to* an item; nothing here is a certification, and the frameworks bind the organisation
that runs AIsolate, not the component. What a control leaves open is also in
[Residual risks](security.md#residual-risks).

## The controls

| | Control | Enforced in | Documented in |
|---|---|---|---|
| C1 | One token, validated at every hop, never exchanged, except in a connector's pod, which exchanges the person's token for one meant for its tool server alone ([What a connector changes](security.md#what-a-connector-changes)); admission by the space's and the airlock's user lists | gates 1, 2, 4 and 5 | [The gates](security.md#the-gates), [Identity](security.md#identity) |
| C2 | The model is never an enforcement point: it receives text and tool schemas, nothing about the user, and only the tools the airlock lists are callable, its own and the ones another airlock lends it by name, at most three calls per exchange, a borrowed call among them | gate 3 | [Design decisions](design-decisions.md#the-model-is-never-an-enforcement-point) |
| C3 | Rules compiled into one parameterised SELECT at the data boundary: row filters, hidden and masked columns, `min_group_size`; model text never enters the SQL | gate 5 | [Rules become SQL](security.md#rules-become-sql) |
| C4 | Deny is silent: an excluded row looks like a missing row, no answer reads "access denied" | gates 5 and 6 | [Deny is silent](security.md#deny-is-silent) |
| C5 | Figures are written in, never typed: every figure a reference to a cell, marked sourced, computed, unsourced or mismatch; "I don't know" when every evidence is empty | gates 6 and 7 | [Verification](verification.md) |
| C6 | One pod pair per airlock inside a default-deny namespace; images pinned by the release's tag, or by digest where set; the airlock's code fetched at start and checked against the digest its document names; read-only root filesystem, non-root, no capabilities, no ServiceAccount token | the controller, the chart, the CNI | [Pod isolation](security.md#pod-isolation), [Where an airlock's code comes from](security.md#where-an-airlocks-code-comes-from) |
| C7 | Egress by exact name only: a pod reaches its model, its data sources, the identity provider and the trace collector, and nothing else, except that a connector's pod reaches its one outside tool server's host ([What a connector changes](security.md#what-a-connector-changes)), and that a borrowing airlock's pod reaches the lending version's airlock pod on 8082 and no other port, a rule the lending team's `lending` block makes and its withdrawal removes; every other host goes through the egress proxy or not at all | the controller's NetworkPolicies, the egress proxy | [Network policies](security.md#network-policies) |
| C8 | One audit line per exchange, per refusal and per call at the door to an airlock's tools or relayed from its lending entry (a request in OpenAI's format to a chat version is an exchange or a refusal like any other, its line marked `format` `openai` and, when the caller's system text was ignored, `caller_system_text` `ignored`: [Audit](audit.md#a-request-in-openais-format)): who asked which airlock, the tools, row counts and hashes, the figures' counts by provenance, and the question, the answer, its grounding and the tool arguments, sealed with the asker's key on a sealing install with the backend (in clear on a development install, `platform.audit.text: clear`); stored append-only, chained per airlock, kept seven years by default, exported as XBRL against a published taxonomy; on a sealing install its sealed text is read only within an opening, which an approver other than the requester approves (by default; with `platform.audit.openings.approvals: 1` each request is approved as it is made, and its record says so), and every step of an opening, and every read within one that serves a line's text or answers that a line cannot be opened, is on the record of openings, append-only and hash-chained (a read that covers no line writes nothing) ([Audit, Openings](audit.md#openings)) | the airlock pod, the backend's database | [Audit](audit.md) |
| C9 | AIsolate's own code puts names and counts in traces and logs, never a question, answer, passage, row, SQL statement, token, e-mail or conversation id: an exchange that fails unexpectedly, and a tool call that fails other than on its arguments, are logged by the types and frames of their exceptions, never their messages, the tool call with its data source and the SQLSTATE of each database error in the failure; a JVM error in Java (out of memory, an internal error) is not the call's failure: AIsolate writes no line for it, and Reactor and the servlet container log it with its message and its trace. The tool server's spans record a failure by its type, as the airlock pod's do. During an exchange, two of its log lines can carry a message: a failed handler's and a failed verifier's, in the airlock pod, give the thrown exception's own message when it is of a type AIsolate raises for a wrong id or a refusing model, and the airlock's own code can raise those types with any text. Roles are in one log line alone, a 403's, which names the refused token's roles and client and the route the request matched, never its path | the pods | [What never goes into a span](observability.md#what-never-goes-into-a-span), [Residual risks](security.md#residual-risks) |
| C10 | Credentials sealed in the backend's database and written to Secrets the backend may create and delete but never read, a tool server's client secret among them (kind `ts`, typed once, never answered); only an admin signed in within five minutes reveals one, each reveal recorded; no password or secret sits in a document, a list response or a log line | the backend and its Role, the controller | [Credentials](security.md#credentials) |
| C11 | Context is the developer's code, pinned by digest: passages come from handlers the project ships, running as the user with the data source's role; the earlier questions of a conversation come from AIsolate's store, sealed per person, and the project's memory handlers decide what the model is told of them; answers are kept in the same store and never recalled | the airlock pod, the backend | [Context preparators](security.md#context-preparators), [Conversations](security.md#conversations) |
| C12 | Building is on record: who built a version, asked for its publication, approved it, refused it, stopped, restarted or withdrew it, and when it became Invalid or was repaired, in a table nobody can change; a draft answers its testers alone, and what a built version runs is its opened version's code | `version_events`, gates 2 and 5, the backend | [The record of building](#the-record-of-building), [Drafts](security.md#drafts) |
| C13 | A gateway gives a system that speaks OpenAI's API the catalogue's models and records every request: two lines for one that reaches a model (`gateway_request`, in the buffer before the model is called, then `gateway_answer`) and a `refusal` line for one it refuses, who asked which model, how it ended and what it cost readable, the request and the answer sealed with the person's key (in clear on a development install, as every line there); admission is the airlock's, the catalogue's credentials never reach the caller and its NetworkPolicy names only its models' hosts (a proxied host aside: the egress proxy lets the pod reach any host it allows). With `platform.audit.failClosed` on, no model is reached that the trail could not keep. It applies no rule and grounds nothing, and a person a listed client names is as good as that client | the gateway's pod, the backend's database | [Gateways](security.md#gateways), [Audit, Gateway lines](audit.md#gateway-lines) |
| C14 | A lending is on record: when an airlock started to lend a tool to another airlock, changed its tools, moved its version or withdrew it, and which models answer the borrowing versions whose rows it lends, in a table nobody can change; a lent call is on the lending airlock's own audit line, written by its pod, naming the borrowing airlock | `lending_events`, the lending airlock's pod, the backend | [The record of lending](#the-record-of-lending), [Lending](lending.md#the-lending-record) |

## The record of building

People who are no developers can build versions of an airlock ([Build a version](build.md)), and a second person lets
each go live. [The record of building](security.md#the-record-of-building) holds one row for each step, with who took
it and when. What an auditor needs of it:

- **It cannot be changed**, as the audit trail cannot: the table is append-only, and a row commits with the step it
  records.
- **Who reads it.** The admin, the auditor and the space's developers read every row of the space, the admin and the
  auditor also for a space that no longer exists; a builder reads the rows of their own versions. It is read through
  the API, `GET /v1/spaces/{space}/build/events` ([API](api.md#the-building-routes)), a space at a time: no page of
  the AIsolate UI shows it.
- **Where the ids of the spaces come from.** `GET /v1/spaces` and `GET /v1/build/spaces` answer an auditor who neither
  develops nor builds anywhere `[]`. Every audit line names its space, so the Audit page and `GET /v1/audit/events` give
  the ids of every space whose airlocks answered or refused a question while the trail retains it; the admin, who lists
  every space, gives the others.
- **The audit trail keeps its shape.** Every line already names the version that answered, a built version included, so
  its exchanges are as auditable as any version's; a draft's refusal is one more `refusal` line, with the reason
  `tester`, naming the conversation the request named as every line does. Whom a space names as builders is not a row of the record, as the space's developers are not.
- **Who a `repaired` row names.** Whoever made a built version fit again: its builder, saving it or restarting it, or a
  developer or the admin whose deploy or save of the opened version found it fitting again.
- **An `invalid` row** names why the version stopped fitting, by whoever's step found it; a later `invalid` row of the
  same version, with no `repaired` between, says it then stopped fitting for another reason.
- **A `withdrawn` row noted `the spaces were reset`** is the end of a built version that the admin's reset of every
  space (`DELETE /v1/spaces`) deleted, by that admin, written in the reset's transaction; a version withdrawn before
  the reset has no second one.
- **Counts are numbers alone.** A builder sees how many exchanges a version had and how its verifiers judged
  them, never what was asked, and the counts cover what the audit still retains.

## The record of lending

One team can lend its tools to another team's airlock ([Lending](lending.md)). [The record of
lending](security.md#the-record-of-lending) holds one row for each change, and what an auditor needs of it:

- **It cannot be changed**, as the record of building cannot: the table is append-only, and a row commits with the
  step it records.
- **Who reads it.** The admin, the auditor and the developers of the lending space read the lending airlock's rows,
  through its **Lending** section and `GET /v1/spaces/{space}/airlocks/{airlock}/lending/events`
  ([API](api.md#the-lending-endpoints)); the admin and the auditor also for an airlock that no longer exists. A
  developer of the lending space reads no person of the borrowing space on a `borrower_version` row.
- **What it answers.** Who lends which tool to which airlock, since when, from which version, and which models the
  rows reach. It does not answer who called: that is the lending airlock's audit lines, `tool_call` with `borrower`,
  and the borrowing airlock's exchange lines ([Audit](audit.md#a-borrowed-call)).
- **What it cannot know.** The models a handler of the borrowing airlock names at run time.
- **Connectors.** A connector may lend, and the record says so as it says of any lending version. A `borrower_version`
  row also holds the connectors a borrowing version borrows from now, `{space, airlock}` each, so the lending team
  learns that rows it lends reach an airlock that borrows from an outside tool server too. A connector's own calls are
  on its pod's `tool_call` and `refusal` lines, with the tool server, the count of rows or passages, whether the answer
  was cut and the hash of the tool as the server listed it ([Audit, A connector's lines](audit.md#a-connectors-lines)).

## What an outside tool is not checked for

For an outside tool, a connector's ([Connectors](connectors.md)), the server decides what a person may read: AIsolate
does not apply its rules (C3), validate the arguments against a catalogue or judge whom, when and in what unit a figure
speaks of (C5). The chat says so beside the figure ([Verification](verification.md#rows-from-an-outside-tool-server),
[Connectors](connectors.md#what-aisolate-does-not-enforce)).

## OWASP Top 10 for LLM applications (2025)

| Item | What holds | Left open |
|---|---|---|
| LLM01 Prompt injection | An instruction inside a passage or a row can steer the model, not the platform: a tool it calls returns what the rules let the asking user see (C3, C4); a tool the airlock does not list resolves to a stub that says it is unavailable (C2); only text leaves the airlock, to the browser and to the model's host (C7) | Wrong or misleading advice built on a poisoned passage: `AnswerVerifier` handlers annotate, they do not block. AIsolate does not detect or flag an injected passage. Text in one team's rows can steer the borrowing airlock's model towards another team's tools, which reach only what the asking person may read there, in at most three calls |
| LLM02 Sensitive information disclosure | Hidden and masked columns are not queryable and a masked value never becomes a figure (C3, C5); nothing about the user is in the prompt (C2); rows never reach the browser, and leave AIsolate only through the door of an airlock whose admin or developer named tool callers, to the calling agent, as far as the person's rules allow, at most 100 a call and at a limited pace, each call on the trail with the hash of its rows (C8); AIsolate's own code puts no content in spans and logs outside the two log lines C9 names, and the airlock's own code logs what it chooses (C9); the audit line holds provenance, never rows (C8) | The question and the answer are on the audit line, sealed with the asker's key on a sealing install with the backend and in clear on a headless install or a development one, which makes such a trail as sensitive as the conversations. AIsolate opens a sealed one only within an opening, which an approver other than the requester approves (by default; with `platform.audit.openings.approvals: 1` each request is approved as it is made, and its record says so) and whose steps and reads the record of openings keeps ([Audit, Openings](audit.md#openings)); whoever can unwrap a person's keys can open them ([Residual risks](security.md#residual-risks)). An airlock that keeps conversations stores each person's questions and the answers given, sealed per person, for the idle days its airlock sets, 30 by default, never more than the install's maximum, 90 by default (C11); the backend can open them, and the text is unsealed between the pod and the backend; a person reads and deletes their own history, never another person's, admitted as a question is, with no audit line and with operators seeing counts alone ([Conversations](security.md#conversations)). A context preparator's passages reach every user the airlock admits, as far as its own predicates allow (C11). A model outside the network sees the prompt by design. Through the door, the rows a person may see go to the calling agent and to whatever model it uses: an admin or a developer of the space decides it per airlock by naming the client, and a stolen token reads as that person until it expires. Through a lending, the rows a person may see at the lending airlock also go to the borrowing airlock's pod, its handlers and its model: the lending team names the airlock and the tools, nothing is lent by default, and the record of lending tells it which models answer. Nothing limits those models, and the borrowing team's code can log the rows ([Residual risks](security.md#residual-risks)) |
| LLM03 Supply chain | Images are deployed by the release's tag, or by digest where the installer sets one, the chart refusing a reference without a digest once `allowTags` is off; each airlock's code is hashed at start against the digest its document names (C6); every dependency carries a permissive licence ([Design decisions](design-decisions.md#permissive-dependencies-only)) | Images and artifacts are not signed; no software bill of materials ships with a release |
| LLM04 Data and model poisoning | AIsolate trains nothing and keeps no corpus of its own: passages come from the organisation's tables, read through the handler's role | Whoever writes the documents table writes the model's context: restricting that is the data owner's ([Context preparators](security.md#context-preparators)) |
| LLM05 Improper output handling | The answer is text; every figure in it is written in from a cell the user holds (C5); the browser receives the evidence event without the rows, the model's tool calls as events, and a provenance for every figure | The narrative around the figures is the model's, shown as written ([What is proven, and what is not](verification.md#what-is-proven-and-what-is-not)) |
| LLM06 Excessive agency | The model's reach is the airlock's tool list, three calls per exchange, each a read on a read-only role with a statement timeout and a row cap (C2, C3); the airlock pod has no write endpoint and reaches no host but the ones mapped for it (C7); a lent tool is one of the three calls and a read under the lending airlock's own rules and role | The airlock's own handlers hold a plain `DataSource` on the data sources the airlock resolves, outside the rules; the pod pair is the boundary, not the class loader |
| LLM07 System prompt leakage | The system message holds the platform preamble and the airlock's prompt, no credential, no identity, no rule (C2, C10); the rules are compiled in the MCP server and never shown to the model | A prompt the developer writes may say anything; AIsolate does not inspect it |
| LLM08 Vector and embedding weaknesses | Embeddings go through an LLM of the airlock's catalog, inside the network in the demo; the templates filter passages in the `WHERE` clause before `ORDER BY` and `LIMIT`, so a restricted passage is not revealed by its absence | The predicates are the handler author's invariant, not the platform's |
| LLM09 Misinformation | Every figure is sourced, computed, unsourced or mismatch, and a reader sees which (C5); an exchange with no evidence answers "I don't know" (C4); verifiers add domain checks | Numbers in words, words of a text column nobody marked as a fact, and the narrative are not checked; a flag never blocks an answer |
| LLM10 Unbounded consumption | A statement gives up after 12 seconds; reads are capped at 100 rows and by the plugin; three tool calls per exchange, and through the door, and the lending entry, a person's `platform.tools.callsPerMinute` (30 by default) per version, one window for both; pods run with limits under the restricted Pod Security Standard (C3, C6) | Model cost is the model host's to meter; the audit line records tokens and duration per exchange |

## EU AI Act (Regulation (EU) 2024/1689)

The obligations fall on the provider and the deployer of a high-risk AI system. AIsolate is a component; the
rows say which records and controls it gives them.

| Article | What holds | Left open |
|---|---|---|
| Art. 12 Record-keeping: automatic logging of events over the system's lifetime | One line per exchange, per refusal and per call at the door or the lending entry, written by the pod before the answer leaves, kept append-only and chained, the current month plus 84 months by default (C8); the stdout copy for a log pipeline, sealed like the stored line (clear, like it, on a development install); `GET /v1/audit/verify` names the first altered or removed line | A gateway's lines are in the record and in its JSON export, but not yet in the PDF and XBRL reports, which hold exchanges and refusals only; a gateway's refusals are in all three. Changes an administrator makes to an LLM, a data source, a user list or a rule set are not on the trail; a database superuser who rewrites the chain's tail leaves a chain that verifies unless the head is kept outside AIsolate ([What the trail proves, and what it does not](security.md#what-the-trail-proves-and-what-it-does-not)) |
| Art. 14 Human oversight: the people in charge can understand, monitor and override the output | Every figure carries its provenance and the evidence it names, with the tool call and its arguments; unsourced and mismatched figures are flagged in the answer the person reads; verifiers' verdicts are shown and recorded; the Audit page reads every exchange back (C5, C8) | AIsolate blocks nothing on a flag: what a person does with a flagged answer is the organisation's process. On a sealed line the Audit page shows the exchange without its question, answer and tool arguments unless an approved, recorded opening covers it ([Audit, Openings](audit.md#openings)) |
| Art. 15 Accuracy, robustness and cybersecurity | The isolation, identity and data-boundary controls (C1, C3, C6, C7); the golden set and the conformance suite that both runtimes must pass ([The golden set](verification.md#the-golden-set)) | No independent test of the isolation has been published; the residual risks name what a beaten pod still reaches |
| Art. 26(6) Deployers keep the automatically generated logs for at least six months | The default retention is seven years, set per install (`platform.audit.retentionMonths`); a dropped month is the only way a line leaves (C8) | A headless install has no backend: there the trail is the pods' stdout, kept by the log pipeline or not at all. Conversations have a retention of their own, idle days an airlock sets and the install caps, and an admin can erase a person's (`DELETE /v1/conversations`); neither removes an audit line ([Audit](audit.md#conversations)). A removed conversation can survive, sealed, in a database backup ([Install](install.md#install-the-chart)) |

## DORA (Regulation (EU) 2022/2554)

| Article | What holds | Left open |
|---|---|---|
| Art. 9 Protection and prevention | Network segmentation per airlock with default deny (C6, C7); least privilege: read-only data source roles, a backend that cannot read Secrets, no ServiceAccount token in a pod (C3, C10); identity validated at every hop (C1) | The three hops inside the cluster, chat to airlock pod, airlock pod to MCP server and the pods to the backend's ingest port (the audit lines, the asker's key, the code), are plain HTTP: TLS there is the organisation's service mesh or certificates. A lending adds a fourth, the borrowing airlock's pod to the lending airlock's, plain HTTP on 8082 inside one namespace |
| Art. 10 Detection | The audit line for every exchange, refusal and call at the door or the lending entry, with reason, tool errors and verdicts (C8); Prometheus metrics and OTLP traces that count without content (C9); the egress proxy logs every connection | No alerting of AIsolate's own: the SIEM and the metrics pipeline are the organisation's |
| Art. 12 Backup, restoration and recovery | The trail sits on one PersistentVolumeClaim that outlives the pod; a dropped month is the only deletion; the JSON export carries each line's hashes | Backing that database up, and keeping the chain's head outside AIsolate, is the operator's |
| Art. 28 ICT third-party risk | The model is the organisation's choice by id, inside or outside the network; a host the admin has not mapped is unreachable, and an airlock that names one does not start (C7); its API key stays in a Secret (C10) | A model outside the network sees the prompt, the passages and the tool results by design; the provider's terms are the organisation's to assess |

## NIST AI RMF 1.0

| Function | What holds | Left open |
|---|---|---|
| Govern | Two realm roles (`aisolate-admin`, `aisolate-auditor`) and per-space developers, with the roles an airlock admits named in its document; the three documents are the interface, so a space, an airlock and its rules live in a repository and change by review; a disclosure channel in `SECURITY.md` | The policies that decide who may ask what are the organisation's |
| Map | Each airlock names its roles, its callers, its tools, its data sources and its model by id; a rule set carries a `classification` | The classification is recorded, not enforced; a data-classification label on a data source does not exist |
| Measure | The verification labels per figure and their counts on every audit line; the golden set; the conformance suite both runtimes pass; metrics per space | No measure of the narrative's accuracy; no benchmark of the model itself, which is the organisation's |
| Manage | Deny is silent and fail-closed everywhere: an invalid airlock runs nothing, a pod that cannot keep its audit line answers no question, an unknown tool is a stub; the residual risks are listed with what is planned | The items marked planned in [Residual risks](security.md#residual-risks) |

## Read next

- [Security](security.md): one request end to end, the gates, the residual risks, and [what a gateway promises and
  does not](security.md#gateways).
- [Audit](audit.md): the trail, its storage, the taxonomy and the export.
- [Verification](verification.md): what is proven about a figure, and what is not.
