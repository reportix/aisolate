# Builders: design

- **Date:** 2026-12-02
- **Status:** approved on 2026-12-02; not yet built
- **Decisions taken with:** Federico Cavalieri
- **Related:** [Outside agents](2026-12-02-outside-agents-design.md) and
  [Conversations](2026-12-02-conversations-design.md), which a built version takes part in like any version

## 1. Problem

Everything an airlock does is a developer's work. A version's prompt, its model and its choice of tools arrive with a
deploy, and the AIsolate UI shows them read-only. A person who knows the subject and not the code cannot make an
assistant of their own: they ask a developer, and wait.

Organisations want the people who know the work to shape the assistants, and they want it without giving those
people a way around the controls. The usual answer is a builder that lets anyone combine tools and data freely. That
is the piling-up of use cases on one layer that an airlock exists to prevent: the more a builder may combine, the
less anyone can say what an assistant can reach.

## 2. Goals and non-goals

**Goals**

- A person who is no developer makes a working assistant in the AIsolate UI, without code.
- Whatever they make reaches no data and no person that the airlock they started from does not already serve.
- A developer decides which versions may be built from, and a second person decides what goes live.
- A rule a developer tightens holds at once for everything built from that developer's code.
- Every step is on record.

**Non-goals**

- Combining tools of several airlocks, or of several developers' code, in one assistant.
- Choosing who may ask. A built version has its airlock's audience.
- Changing handlers, rules, data sources or credentials.
- Deploying code. A builder never uploads any.
- A chat inside the AIsolate UI.

## 3. Decisions

| # | Decision | Chosen |
|---|---|---|
| 1 | What a builder makes | A variant of one airlock: a new version of it |
| 2 | What a builder may change | The prompt, the model and the choice of tools; the handlers stay the developer's |
| 3 | Who lets a draft go live | A developer of the space, or the admin; never the builder of that draft |
| 4 | Where a built version's code comes from | The version it was built from, followed as that version changes |
| 5 | Who can ask a draft | People the airlock admits whom the builder named as testers |

The names of fields, states, settings and limits below are this design's own choices, open to review. A builder's
work stays a **version**: this design adds the role **builder** and no new word for what a builder makes.

## 4. People

| Who | May |
|---|---|
| Admin | Name a space's builders by e-mail, on the space's form, as the space's developers are named. Everything a developer may. |
| Developer of the space | Open a version for building, and close it. Approve or refuse a publication. Withdraw any built version. Build versions too. |
| Builder of the space | See the versions opened in the space. Build versions from them, name testers, ask for publication, stop, restart and withdraw their own. |

- Builders are a list on the space, kept in the backend's database beside its developers. Like a developer, a
  builder is the space's list, not the token's.
- A builder sees the building pages of their spaces and nothing else of the AIsolate UI: no credentials, no data
  sources, no deploys, no audit, no traces.
- A builder never approves a version they built. A developer may publish a version they built themselves: a developer
  may deploy any version.

## 5. Opening a version

A developer opens a deployed chat version of an airlock for building, with a switch on the version's page.

- An opened version offers its own prompt, its model, the tools it lists and its handlers. Tools its code publishes
  and it does not list are not offered.
- A version without code, a gateway version and a built version cannot be opened.
- Closing a version stops new builds from it. Versions already built from it keep running.

## 6. A built version

### 6.1 What it is

An ordinary `AirlockVersion` of the same airlock, with a name its builder chooses under the existing rules for
version names, and a description. It records the version it was built from, who built it, and its state.

- It starts as a copy of the opened version's prompt, model and choice of tools.
- Its builder changes the prompt (at most `platform.builder.maxPromptChars` characters), picks the model among the
  models the airlock sees, and ticks tools among those the opened version lists.
- Its handlers are the opened version's, always: the context preparators, the conversation memory and the
  verifiers.
- Its audience is its airlock's. Nothing in a built version names roles, callers or clients.

### 6.2 Its code follows the opened version

A built version has no code of its own. Its pods fetch the opened version's current artifact, and the backend serves
it to them for that digest.

- When a deploy changes the opened version, the backend re-checks every version built from it in the same
  transaction and renders them again, so their pods restart on the new code.
- A built version the new code no longer fits (a tool it chose is gone, a handler changed its name) is Invalid and
  runs nothing. Its builder sees why on the Build page and repairs it by saving it again.
- This is a safety property, not a convenience. The rules ship in the code. A built version with a copy of its own
  would keep a rule loose after its developer tightened it.

### 6.3 States

| State | Meaning | Reached when |
|---|---|---|
| `draft` | It runs. Only its testers can ask it. | Built; refused; or restarted |
| `awaiting_approval` | Its builder asked for publication. It still behaves as a draft, and cannot be edited. | The builder asks |
| `published` | Everyone the airlock admits can ask it. It cannot be edited. | A developer or the admin approves |
| `stopped` | It runs nothing; its definition is kept. | A draft was idle, or its builder stopped it |
| `withdrawn` | It runs nothing, for good, and is kept for the record. | Its builder, a developer or the admin withdraws it |

- A draft is edited in place. Each save restarts its pods.
- A refusal carries the reviewer's note and returns the version to `draft`.
- To change a published version its builder builds a new draft from it. The draft copies its prompt, model and
  tools, follows the same opened version, and needs approval of its own.
- A stopped or withdrawn version leaves the cluster. The backend keeps its row and its record.

## 7. Drafts

### 7.1 Who can ask a draft

A tester passes two checks:

1. The airlock's admission, unchanged: a role the space or the airlock lists, and a client the airlock admits.
2. The token carries an `email`, and it is on the draft's tester list, compared without case. The builder is
   always on the list.

- Everyone else is refused as for an airlock they may not ask: 403, and one `refusal` line with the reason
  `tester`.
- A machine client cannot ask a draft.
- The check is part of admission, in the one place each language decides it. The airlock pod and the MCP server
  both apply it, as they both apply admission today.
- A draft's document carries its tester list, so its pods can enforce it. `GET /v1/airlocks` lists a draft to its
  testers alone.

### 7.2 Trying a draft

The AIsolate UI has no chat. "Try it" opens the sample chat on the draft, where the builder signs in as the person
they are. The rules give them what any version would give them. To see how the draft answers another role, the
builder names a tester who holds that role.

### 7.3 Idle drafts

A draft without an exchange for `platform.builder.idleDays` days is stopped. Its builder starts it again from the
Build page.

## 8. Publication

- The builder asks for publication, with a note for the reviewer.
- A developer of the space, or the admin, sees the request with what differs from the opened version: the two
  prompts side by side, the model, and the tools chosen. They also see the builder, the testers and how many test
  exchanges ran.
- They approve, or refuse with a note. The approver is never the version's builder, a developer's own version
  apart.
- On approval the tester list goes, the pods restart, and everyone the airlock admits can ask the version.
- A published built version is withdrawn by its builder, a developer or the admin.

## 9. The pages

**For a builder**

- **Build.** The opened versions of the builder's spaces, each with its airlock, its description and its tools.
  Below them the builder's own versions, with their states, the reviewer's notes, and why one is Invalid.
- **The editor.** Name, description, model, prompt, tools and testers. A model is shown by its id and name, never
  with a URL or a credential. A tool is shown with its description and the data source it reads.
- **Counts.** For each of the builder's versions: the exchanges, how many ended in "I don't know", and the
  verification results. No text, and nobody's questions.

**For a developer**

- The switch that opens a version for building.
- **Publication requests** of the space, with the differences, and approve or refuse.
- **Built versions** of an airlock, with their states and their builders, and withdraw.

## 10. The record

`version_events`, append-only as `credential_events` is: a role that may only INSERT and SELECT, and a trigger that
refuses UPDATE, DELETE and TRUNCATE. One row per step, with who and when:

`opened`, `closed`, `built`, `publication_asked`, `approved`, `refused` (with the note), `withdrawn`, `stopped`,
`restarted`, `invalid` (with the reason) and `repaired`.

The admin, the auditor and the space's developers read it. A builder reads the rows of their own versions. The audit
trail needs no change: every line already names the version that answered.

## 11. Limits

| Setting | Default | Meaning |
|---|---|---|
| `platform.builder.maxDrafts` | 3 | Running drafts per builder per space |
| `platform.builder.maxPublished` | 20 | Published built versions per airlock |
| `platform.builder.idleDays` | 7 | Days without an exchange before a draft is stopped |
| `platform.builder.maxPromptChars` | 8000 | The longest prompt a builder may write |

Each built version runs its own pod pair, as every version does. The limits are how an admin bounds what builders
may start.

## 12. How it meets the other designs

- **Conversations** belong to the airlock, so a built version shares them like any version.
- **OpenAI's format** applies to a built version as to any chat version.
- **The door to the tools**, where the airlock names tool callers, serves through a built version the tools its
  builder chose.
- **A gateway version** cannot be opened for building.

## 13. Under the hood

- **The backend.** The space gains `builders`. The version's row gains `built_from`, `built_by`, `state` and
  `testers`. A new access check admits the admin, the space's developers and its builders to the building
  endpoints, and every other endpoint keeps the check it names today.
- **The API.** For builders: the opened versions of a space, build, save, ask, stop, restart, withdraw, and the
  counts. For developers: open and close, the requests, approve and refuse. The record, for its readers.
- **The document.** A draft's `AirlockVersion` gains `draft.testers`. A built version's code block is rendered from
  the opened version's current artifact.
- **Admission.** The one admission function of each language takes the tester list. Its four callers pass the
  version's.
- **The controller** renders a built version like any other. A stopped or withdrawn one has no document to render.

## 14. Residual risks

- **A misleading prompt.** A builder can write a prompt that makes a version look official, or answer badly. The
  approval is the control. The tools, the rules and the grounding hold whatever a prompt says.
- **A deploy can break built versions.** They become Invalid, and visible to their builders, never silently wrong.
- **People in a cluster document.** A draft's tester list names e-mails. Until now AIsolate's documents have named
  roles, never people.
- **The model choice.** A builder may pick any model the airlock sees, one outside the network included when the
  admin defined one. The admin's catalogue is the boundary.
- **Pods.** A space with many builders runs many pod pairs. The limits bound it.

## 15. Testing

- **The backend.** A builder reaches no endpoint but the building ones. Every state and its transitions. A builder
  cannot approve their own version, and a developer can publish theirs. The limits. A deploy of the opened version
  re-checks and re-renders what was built from it, and makes Invalid what no longer fits. The record, and that it
  refuses change.
- **Admission.** Conformance cases for drafts, run by all four runtimes: a tester; a person the airlock admits who
  is not a tester; a tester the airlock does not admit; a token without an e-mail; a machine client.
- **The controller.** A draft's document; a built version's code block; a stopped version leaving the cluster.
- **The AIsolate UI.** The editor, the review with its differences, the counts, and what each role sees.
- **End to end.** A developer opens a version. A builder builds a draft, asks it as a tester, and someone else is
  refused. The builder asks for publication; a developer approves; another person the airlock admits asks the
  version. Then the developer deploys a tighter rule, and the built version gives the tighter result.

## 16. Documentation to update

`docs/concepts.md` (the builder beside the other roles, what a built version is), `docs/develop.md` (opening a
version, reviewing), a new page for builders, `docs/api.md`, `docs/documents.md` (`draft.testers`),
`docs/security.md` (the gates' tester check, the residual risks), `docs/configuration.md`, `docs/install.md` (the
limits), `docs/compliance.md`, the vocabulary in `CONTRIBUTING.md` (**builder**), and the release notes.

## 17. Not in this design

- A library of tools shared across airlocks, and assistants assembled from several.
- Letting a builder choose who may ask.
- Letting a developer mark single tools or handlers as fixed or optional.
- Publication without approval, as a setting of a space.
- A chat, and a comparison of two versions' answers, inside the AIsolate UI.
- Telling people by e-mail that a request waits or was decided.

## 18. Implementation plan

One plan, **L. Builders**. It needs none of the plans of the other designs.

| Part | Contains |
|---|---|
| People and record | The builders' list, the access check, `version_events` |
| Building | Opening a version, a version built from it, its code following the opened version |
| Drafts | The tester check in the four runtimes, its conformance cases, discovery |
| Publication | The request, the approval, the states, withdrawal |
| The pages | Build, the editor, the review, the counts |
| Housekeeping | The limits, stopping idle drafts, the documentation, the chart's values |
