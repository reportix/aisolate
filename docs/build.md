# Build a version

A builder makes a version of an airlock without writing code. A developer has opened a version for building; you
start from its prompt, its model and its tools, change what you want, try the result with the testers you name,
and ask a developer to let it go live. This page is for you, in the AIsolate UI: what you can do, and what happens
next.

## Who is a builder

A builder is a person an admin has named on a space's form, in its **Builders** field, by e-mail, as the space's
developers are named. The e-mail is the one your sign-in carries; capital letters from A to Z make no difference.
The list belongs to the space, not to your sign-in: an admin who takes your e-mail off it ends your building there
at once. The versions you built keep their states, and a developer of the space still sees them and can withdraw
them.

A builder sees the **Build** page and what it opens, and nothing else of the AIsolate UI: no credentials, no data
sources, no deploys, no audit and no traces. You see a space's name and description, never its developers, its roles, a
model's address, or a data source's address or login. A developer or the admin can build too, and uses the same page.

## The Build page

For each space you build in, the page has two lists.

- **Opened versions** are the versions a developer opened for building, each with its airlock, its description and
  the tools it lists, a tool another team's airlock lends it among them, shown with that airlock. A tool its code
  publishes and the developer did not list is not offered.
- **Your versions** are the versions you built there, with their states, the reviewer's note when a request was
  refused, and, when a version runs nothing for a reason, **Why Invalid**.

A developer or the admin also finds the space's **Publication requests** there.

## Build from an opened version

Choose an opened version and start a new build. The editor begins with a copy of its prompt, its model and its
tools, and has these fields:

| Field | What it is |
|---|---|
| Name | The name of your version, as any version is named: lowercase letters, digits and dashes, 1 to 31 characters, not ending in a dash. It is fixed once you build, and a name that is taken is refused. |
| Description | Optional; at most 2,000 characters. |
| Model | One of the models offered, shown by id and name, never with an address or a credential. The offer is the models defined for all of AIsolate, on the space and on the airlock, each id once, without the models the opened version defines for itself. When the opened version answers with a model of its own, the editor starts with no model picked. |
| Prompt | At most as many characters as your admin allows, 8,000 unless changed; a longer prompt is refused, with the limit named. |
| Tools | Ticked among the tools the opened version lists, each shown with its description and the data source it reads, and a borrowed tool with the airlock that lends it (`lent by the airlock hr-contracts`), never with whether it is lent now ([Borrowed tools](#borrowed-tools)). |
| Testers | The people who may ask your draft, besides you, by e-mail. You are always the first. At most 200 testers, you among them, each e-mail at most 254 characters. |

A name, a description, a model, a prompt or a tester list that breaks a rule is refused, with the field named; the
lengths are counted in characters. A prompt, a description or a tester that holds one of three rare line-break
characters (the next-line, line-separator and paragraph-separator characters) is refused too, with the field named,
and so is any text you write (the prompt, the description, a tool, a tester, a note) that holds the null character.

### What you cannot change

You choose the prompt, the model and the tools, and nothing else. The handlers (the context preparators, the
conversation memory and the verifiers), the rules, the data sources and who may ask the airlock stay the opened
version's and the airlock's: nothing in a built version names a role, a caller or a data source. Whether the airlock
keeps conversations, and for how long, stays the airlock's too: a version you build keeps them exactly when the
airlock does.

A built version has no code of its own. It runs the opened version's current code and rules, every time. When a
developer tightens a rule, the version you built gives the tighter result at once: it restarts on the new code. So
whatever you build reaches no data and no person that the airlock does not already serve, and no tool that the opened
version does not list. A borrowed tool is one of those: it reaches the rows of the airlock that lends it, for the
person asking, under that airlock's rules, for as long as that airlock lends it.

### Borrowed tools

A tool the opened version borrows from another team's airlock is offered to you like any other, and a version you build
takes it as it takes any tool. The team that lends it decides who may borrow it and can withdraw it, and you do not see
whether it is lent now: a built version that lists a tool no longer lent keeps running, and the person asking is told
that the tool was not available. Your **draft** calls a borrowed tool for its testers alone, as it calls its own tools.
Whoever asks still needs a role at the lending airlock for the borrowed tool to answer: a person it does not admit is
offered none of its tools ([Lending](lending.md#borrow-a-tool)).

One thing about a borrowed tool the Build page does tell you, in the positive alone. A tool the airlock that lends it
lends now from a connector, an outside tool server, reads `lent by the airlock archive, an outside tool server`. It
means that an outside server answers that tool, as the person asking, and that AIsolate's rules do not apply to its
rows: the chat says beside a figure from it that whom, when and unit were not checked
([Verification](verification.md#rows-from-an-outside-tool-server)). A tool without that line may be lent by an airlock
or not lent at all, and the page never says that one is not.

## Testers and Try it

A new version is a **draft**. A draft answers its testers alone, and only those the airlock admits anyway: a tester
needs a role the space or the airlock lists and a client the airlock admits, like anyone who asks it. Everyone else is
refused as for an airlock they may not ask. A tester is found by e-mail, with the letters A to Z compared without
case; an account without an e-mail is no tester, and neither is a program asking as itself.

**Try it** opens the sample chat on your draft, where you sign in as the person you are. If your admin runs two identity
providers, one for the AIsolate UI and one for the people who ask airlocks, you need an account at the second with the
same e-mail and a role the airlock lists, or your own draft refuses you. The rules give you what any version would give
you. To see how the draft answers another role, name a tester who holds that role. When the AIsolate UI has no chat address (neither `platform.frontend.chatUrl` nor `platform.chat.enabled`,
[Configuration](configuration.md#clients)), the row offers **Copy endpoint** instead, and you ask the endpoint from any chat that signs
in. Once you have asked a question, a chat keeps the version it talks to: when your draft stops running, or you are no
longer one of its testers, the sample chat says so and answers nothing until you choose another version; before the
first question it moves to the airlock's newest version instead, and only the version shown beside the airlock's name
where you type says so, so look at it before you ask. Once it took a link, it takes the link out of the address, so a
reload does not open a new chat.

When the airlock keeps conversations, what a tester asks your draft is remembered as anything asked of the airlock is:
the question and its answer, the answer for the person's history and never recalled, under that person and the conversation their chat names, which in the sample chat is
always their `default` one. It belongs to the airlock, not to your draft: its other versions, a later one and the
published one included, recall it, and your draft recalls what the person asked them in that conversation. Stopping or
withdrawing the draft removes none of it: a conversation goes once it has sat idle for the airlock's retention days, or
when the admin erases it ([Concepts](concepts.md#vocabulary)). The person's history is the airlock's too: a tester reads and deletes it through the draft's own path, `…/versions/<draft>/conversations`, and sees the conversations asked of the airlock's other versions ([API](api.md#the-persons-conversations)).

**Counts** on a row show what the version's exchanges came to: how many exchanges it had, how many ended in "I don't
know", and how many verifications passed, warned and failed. They are numbers alone, never a question or an answer, and
they cover what the audit still retains. A question the version refused is no exchange.

## Ask for publication

When the draft is ready, **Ask for publication**, with a note for the reviewer if you wish (at most 2,000
characters). The version is now **awaiting approval**: it still answers its testers as a draft, and it cannot be
edited.

A developer of the space or the admin reads the request with what differs from the opened version: the two prompts
side by side, the model, the tools you kept and those you left out. They also see you, your testers and how many
test exchanges ran. They then do one of two things.

- **Approve.** The version is **published**: your testers go, the version restarts, and everyone the airlock admits can
  ask it. An approval names the save it approves; if you saved since the reviewer read the request, the approval is
  refused and they read it again.
- **Refuse**, with a note that says why. The version is your draft again, with the reviewer's note beside it, and
  you can change it and ask again.

Nobody approves a version they built, unless they are a developer of the space or the admin: a builder who is no
developer never reaches the approval. A request is not approved while its version is Invalid.

To change a published version, build a new draft from it: its prompt, model and tools are copied, and it follows the
same opened version. It needs an approval of its own. It can be built only by the person who built the published
version, and only while the opened version it follows is still open.

## States

| State | Meaning | Reached when |
|---|---|---|
| Draft | It runs. Only its testers can ask it. You edit it in place; each save restarts it. | You build it; a reviewer refuses it; you restart it |
| Awaiting approval | You asked for publication. It still behaves as a draft, and cannot be edited. | You ask |
| Published | Everyone the airlock admits can ask it. It cannot be edited. | A developer or the admin approves |
| Stopped | It runs nothing; its definition is kept. It cannot be edited. | You stop it, or it was idle |
| Withdrawn | It runs nothing, for good, and is kept for the record. | You, a developer or the admin withdraw it |

- You stop a draft or a version awaiting approval. A published version is withdrawn, not stopped.
- **Restart** brings a stopped version back as a draft.
- Any version but a withdrawn one can be withdrawn: by you, by a developer of the space or by the admin.
- A step from a state that does not allow it is refused, in words such as `a stopped version cannot be saved`.
- A stopped or withdrawn version leaves the cluster. AIsolate keeps its row and its record.

### Idle drafts

A draft is stopped when it has run for as many days as your admin allows (7 unless changed) without being used: an
exchange, or a call of one of its tools by a client its airlock names in `toolCallers`. The days count from the later of
when it last started running (when you built it, when a reviewer returned it to you, or when you restarted it) and its
newest use; a question or a call the draft refused is no use. Only a draft is stopped this way: a version awaiting
approval waits for its reviewer. The record names `aisolate` as who stopped it. Start it again with **Restart**.

## Invalid

A built version runs the opened version's current code, so a change to that version can leave it without something
it needs. A version is **Invalid** when a tool it chose is no longer offered, or the model it chose is no longer one
a built version may choose, for instance because it became the opened version's own. An Invalid version runs
nothing: it answers nobody, and it cannot be asked for publication, approved or tried. The row shows why, in **Why
Invalid**, and it keeps the state it was in.

Invalid is a reason beside the state, not a state of its own. A version that fits again is repaired in one of two ways.
A developer's later deploy or save of the opened version checks again everything built from it that is a draft, awaits
approval or is published, and repairs at once what fits again, for instance when the tool or the model is given back;
the record then holds a `repaired` row under the name of whoever saved or deployed. And a draft is repaired by you: open
it in the editor and save it again with a choice that fits.

A version awaiting approval cannot be edited: a reviewer refuses it, which returns it to you as a draft, or you stop it
and restart it as a draft. A published version cannot be edited either: it runs again only when a developer's change
makes it fit. Otherwise build a new draft from it, which is another version with a name and an endpoint of its own and
needs an approval, and withdraw the Invalid one; until it is withdrawn it counts against the limit on published
versions.

A deploy, or a save of the airlock, the space or the install's models, that would take away a model a running built
version uses is refused instead of making it Invalid, until the model is defined at another level or that version is
withdrawn. A save of the opened version is not checked this way.

A stopped version is not checked while it is stopped. When you restart one that no longer fits, it comes back as an
Invalid draft, for you to repair.

## Limits

Your admin sets the limits ([Install](install.md#builders)). A version that is Invalid counts against them like any
other.

| Limit | Default | What it bounds |
|---|---|---|
| Drafts | 3 | The drafts one builder runs in one space; a version awaiting approval counts, and so does an Invalid one. A build or a restart that would pass it is refused. |
| Published versions | 20 | The published built versions of one airlock, an Invalid one included. An approval that would pass it is refused. |
| Idle days | 7 | The days a draft may run without an exchange or a tool call. |
| Prompt length | 8000 | The longest prompt a builder may write. |

## The record

Every step is recorded: building, asking, approving, refusing, stopping, restarting, withdrawing, and a version becoming
Invalid or repaired, with who took it and when. The admin, the auditor and the space's developers read the whole record
of the space; you read the rows of your own versions. It is read through the API, `GET /v1/spaces/{space}/build/events`
([API](api.md#the-building-routes)): no page of the AIsolate UI shows it. The record cannot be changed
([Security](security.md#the-record-of-building)).
