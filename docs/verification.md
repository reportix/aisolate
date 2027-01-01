# Verification

How AIsolate's grounding shows where every figure of an answer comes from, and what that proves. The model never
types a value from the data: it places a reference, and AIsolate writes the value in from the evidence and checks
the reference. The checks are deterministic: no model is asked, and the same answer over the same evidence always
comes out the same. A project's own checks of the finished answer are its [verifiers](#verifiers).

## Grounded answers

The model's final answer is one JSON object in AIsolate's answer format, the same for every airlock:
text with placeholders, and for each placeholder what it refers to.

```json
{"text": "Your gross salary is {f1}. You have {f2} left this year; the notice period is {q1}.",
 "figures": [
   {"id": "f1", "cell": {"evidence": "ev-2", "row": "r1", "column": "gross_salary"},
    "about": {"subject": "self"}},
   {"id": "f2", "computed": {"op": "subtract", "of": [
      {"evidence": "ev-3", "row": "r5", "column": "entitlement_days"},
      {"evidence": "ev-3", "row": "r5", "column": "taken_days"}]},
    "about": {"subject": "self", "period": "2026"}}],
 "quotes": [{"id": "q1", "passage": {"evidence": "ev-1", "index": 2},
             "text": "six months to the end of a calendar quarter"}],
 "dont_know": false}
```

The user gets "Your gross salary is 235,000 EUR. You have 18 days left this year; the notice period is "six
months to the end of a calendar quarter"." with each figure's provenance beside it: the evidence, the entity, the column,
the row's key and its labels.

A placeholder refers to one of:

| Reference | What it is | AIsolate writes in |
|---|---|---|
| `cell` | One cell: `evidence`, `row`, `column` | The value, formatted by its type with its unit: `78000.00` as `78,000 EUR`; to the column's declared `decimals`, a group's average to two places (`119.25 mmHg`) |
| `computed` with `op` `add`, `subtract`, `multiply`, `divide`, `percent_change` (from the first cell to the second), `sum`, `average`, `min`, `max`, `count` and `of` | An operation over cells | The result, in exact decimals (to the cells' declared `decimals` in the text, else a division or an average to two places; ten in `value`), its unit derived from the cells' |
| `computed` with `op` `top_n` or `bottom_n`, `by` (`evidence`, `column`) and `rows` | The highest or lowest rows of one tool result, in rank order | The rows' names, in order |
| `computed` with `op` `max` or `min` and `by` | The highest or lowest value of a column of one tool result, and the row holding it (`rows` names it) | The value |
| `table` with `evidence`, `rows`, `columns` and an optional `rank` (`op` `top_n` or `bottom_n`, `by` a column) | Rows of one tool result | A markdown table of their cells |
| a quote (`quotes`) with `passage` (`evidence`, `index`) and `text` | Exact words of a passage, of a document or of a connector's tool result | The words, in quotation marks |

`about` is the model's own claim of what a figure is about: `subject` (whom, as the row names them, or `self` for the
asking user's own row; for a value computed over cells, also the group its rows share, such as the department each of
them names; for an aggregate's row, the group it is the value of), `period`, `concept` (the column, or the concept a
row names) and `unit`, each optional. It is checked against the row; a claim that disagrees is a mismatch.

## How the format is asked for

- Still not in the format: the model's text is shown as it wrote it, and every number in it, and every value of a
  fact column, is unsourced.
- An answer without a number, from no tool rows (a greeting, an answer from documents alone), needs no format and
  no extra turn: there is nothing to ground.

## The checks

Each figure gets one status:

| Status | When |
|---|---|
| `sourced` | A `cell` that resolves, and whose row agrees with every `about` claim |
| `computed` | An operation AIsolate evaluated over cells that resolve, a ranking the evidence confirms, a max or min |
| `unsourced` | Digits, or a value of a fact column, the model typed in the text, outside a placeholder, that the question does not hold |
| `mismatch` | A reference that does not resolve, or a claim the evidence contradicts |

A reference resolves when the evidence exists in this exchange and is a tool result, the row handle is one of
its rows, and the column is one of its columns. A borrowed tool's result is a tool result: its evidence is grounded
as any, its `evidence` entry names the tool as `<airlock>/<tool>` in its `source`, and a verifier is handed it with
the lending airlock named ([Develop, Write handlers](develop.md#write-handlers)). A mismatch carries a `reason` a reader understands:

- **No such reference**: "there is no evidence ev-9 in this exchange".
- **Masked or hidden**: a hidden column never reaches the airlock, so it has no column to cite; a masked one
  arrives as `****` and is refused: "column iban of ev-2 is masked: it cannot be cited". Its figure shows `…`,
  never the stars.
- **Whom**: "the row is about Eric Lindholm, not Leo Brandt". `self` on a row not marked `self`: "the row is not the
  asking user's own". Beside the asking user's own row, a figure from another row must name whom it is about: "the row
  is not the asking user's own, and the figure does not say whom it is about". A group is the value of a column the
  entity declares as one ([the labels](#the-labels)), and nothing else is. A group's value (an aggregate) is about the
  group its row names in such a column, and about no one else: "the row is the avg of a group (60-79), not about
  Julian". A value computed over cells (not a `max` or `min`, which is about the row it picked) may instead name the
  group its rows share: a name that the rows it takes from one tool result all hold, word for word, in one declared
  column the user may see. A department's personnel cost over its contracts names the department each of them names,
  also when the department has one contract and the total one cell. Each row is checked: "the row is about Eric
  Lindholm, not Executive" when his contract's department is not Executive, whatever its other texts say; "the row is
  not about Executive" for a row whose subject is blank (a vacant post) in another department; "the rows name Executive
  in different columns" when the entity declares two and one row holds it in the one, another row in the other. Part of
  a text is not enough, and neither is a name a row of the same result is about. Two tool results may hold the name in
  two columns. Rows of a result that labels no subject, an aggregate's aside, are not judged by name, in a total as in a
  cell: a label the rows do not carry cannot disagree. Neither is a cell, a `max` or a `min` whose own row's subject is
  blank.
- **When**: "the row is about 2025, not 2026". ISO periods compare by prefix (`2026` holds `2026-03-14`,
  `2026-04` does not); a period in words compares by its years.
- **What**: "the figure is target_bonus, not gross_salary"; where each row is one concept's figure (a reported
  figure's `concept`, `label`, `period`, `value_eur`), the claim is compared with the row's text too.
- **Unit**: "the figure is in GBP, not EUR". The words beside a placeholder may not change it: "the text calls it
  EUR, the row says GBP" (`{f1} EUR` on a GBP amount, `${f1}` on a EUR one), "the text scales it: thousand"
  (`{f1} thousand`, `{f1}k`), "the text makes it a percentage", "the text puts a sign before it" (`-{f1}`,
  `minus {f1}`). The figure's own unit beside it is dropped, so it is not written twice.
- **Computations**: operands must be numbers in one unit ("add mixes EUR and GBP"); a division by zero is a
  mismatch. `percent_change` is in `%`; `divide` keeps the numerator's unit over a unitless count.
- **Rankings and tables**: the ranked rows must be exactly the top or bottom n of the evidence by that column,
  in order; rows tied at the cut may be either.
  A column whose rows are in different units cannot
  be ranked. A max or min names the row.
- **Quotes**: the words must be in the passage, whitespace aside: "these words are not in ev-1, passage 2". A
  quote that is not in the passage keeps its text, and its numbers and fact values are unsourced.

Typed digits: every token of the text holding a digit (`78,000`, `2026-09-01`, `INV-2026-0412`, `Q1`) is an
`unsourced` figure, `u1`, `u2`, ..., unless the question holds the same token, it is an evidence id (`ev-1`), or
it numbers a list item at the start of a line. Its `reason` names a cell holding the same value when one does
("typed in the text, not referenced; ev-4 r8 value holds the same value"): a hint for the reader, never a green.

Typed facts: a value of a fact column ([the labels](#the-labels)) of any tool result of the exchange, typed in the
text outside a placeholder, is an `unsourced` figure in the same sequence, shown as typed, unless the question holds
the same phrase.

The answer's `provenance` counts the figures, a table counting once: `status` is `has_mismatch` if any is a
mismatch, else `has_unsourced` if any is unsourced, else `all_sourced`, and `no_figures` when there is none.
Quotes are listed apart, `quoted` or `mismatch`, and do not count.

## The labels

A figure's labels come from the entity its tool read, which the plugin declares with the SDK.
- `withSubjectName(column)`: the column naming whom a row is about, for a reader. `withSubject(column)` stays
  what it was, the id a minimum group size counts and the `self` mark compares; an id is no name, so an entity
  that names none labels no subject.
- `withPeriod(column)`: which period a row is about (a year, a period, a date).
- `Column.withUnit("EUR")` (or `ng/L`, `mmHg`, `%`, `days`), or `withUnitFrom(column)` when each row names its
  own (a currency column, a lab result's unit).
- `Column.asFact()` (Python `fact=True`, or `with_fact()`) on a text column whose values are facts of the row, such as
  a drug, a dose, a frequency or a diagnosis: the model must cite one, and a value of it typed in the text is
  unsourced (Typed facts, above). A number column takes no mark, since every number typed is checked, and refuses it.
  No text column is scanned unless marked: a status or category word ("overdue", "payment") is ordinary prose.
- `Column.asGroup()` (Python `group=True`, or `with_group()`) on a text column whose value names a group the row
  belongs to, such as a department, an industry or an age band: a total over rows that share the value, and an
  aggregate by the column, may be about it (Whom, above). An entity may declare several. One that declares none has no
  group, so a total over its rows named after one is a mismatch. This holds where the result labels a subject
  (`withSubjectName`, a column the user may see): the rows of a result that labels none, an aggregate's aside, are not
  judged by name, declared groups or not. Never mark a person's column, such as a manager's: a total would pass under
  that name. A number column refuses the mark.
  A project built with an SDK before 0.1.75 declares no group and keeps running: its totals named after a department
  show as a mismatch until it takes this release's SDK, marks the column and is deployed again. A borrowed tool's rows
  carry the labels of the airlock that lends it, so that is the project to change.

The tool server sends them with every result as `labels`, only for the columns the user may see: a masked column labels
nothing, names no group, and a masked fact column is not scanned (its values arrive as stars). An aggregate's rows are
its groups: the grouping column keys them, `value` is in the aggregated column's fixed unit (a count in none),
`function` says it is about a group, `groups` holds the grouping column when the entity declares it as one, and no
column is a fact.

## Rows from an outside tool server

An airlock that borrows tools through a connector ([Connectors](connectors.md)) gets rows from an outside tool server.
AIsolate does not govern that server's answer, and the rows carry no labels: the result's `labels` are none, whatever
the server sent. A figure cites a cell and AIsolate writes the value in, as always. What is checked and what is not:

- **Not judged: whom, when and in what unit.** A claim of whom a figure is about (a name or `self`), of its period or
  of its unit is neither confirmed nor refused. The rows carry no labels that say them, so AIsolate has
  nothing to judge the claim against. The row's own `self` member is never read, and a row holding one never reaches
  grounding, since the pod refuses it first.
- **No outside row is the person's own.** `self` is a mark of an airlock's tool server, which knows who asked; an
  outside server's row cannot carry it. A record holding a member `self` or `row` makes the connector's whole result
  passages, which the pod reads as passages; and the pod refuses such a row in any result
  a connector returns.
- **Still checked, as for any rows:** the reference (the evidence, the row and the column exist), `concept` against
  the column's name, the words beside the figure (no scale, sign or percentage), a ranking, a table and a
  computation over the cells.
- **A unit word beside an outside figure is shown as written,** and the figure stays sourced: "78,000 JPY" over a
  cell nobody labelled passes, where the same word beside an airlock's row with another unit is a mismatch.
- **A computation cannot tell mixed units.** A sum over amounts in EUR and in USD is computed.
- **A value sent as text that looks like a number is text.** It is cited as written and refused in a computation.
- **A quote of a connector's rows is refused,** as a quote of any tool result is. A connector's passages are quotable,
  its rows are not ([Passages from an outside tool server](#passages-from-an-outside-tool-server)).
- **An airlock's rows are judged as always,** with their labels or without. Only a connector's rows are exempt, and a
  figure over both kinds judges the airlock's rows as before.

### What the chat says beside them

The chat does not leave the person to know this. The answer's evidence says `outside` for a connector's result
([API](api.md#sse-events)), and the chat ends the card of what comes from it with a note that says what was not checked.
`<id>` is the tool server's:

- **A figure** sourced from outside evidence: `The value is the outside tool server <id>'s: whom, when and unit were
  not checked.`
- **A computed figure, or a table:** `Its values are the outside tool server <id>'s: whom, when and unit were not
  checked.` when every operand is outside, and `Some of its values are the outside tool server <id>'s: …` when outside
  and governed operands mix.
- **A mismatch** over outside evidence: `Its source is the outside tool server <id>'s answer: whom, when and unit were
  not checked.`, `Part of its source is …` when mixed, and `Its sources are the outside tool servers a's and b's
  answers: …` for two servers.

A figure's marker is named `Source <n>, from an outside tool server` to a screen reader (`Sources 1 and 2, from an
outside tool server` when every source is outside; `Sources 1 and 2, one from an outside tool server` when outside and
governed sources mix, `…, some from an outside tool server` for more than two), and its source row says
`<n> rows · outside tool server <id>`. Outside evidence that does not name its tool server is still outside: the note
says `an outside tool server's` in place of `the outside tool server <id>'s`, and the source row
`<n> rows · outside tool server`. An outside row is never "Your …", since no outside row is the person's own. The
care line, "Every figure checked against its source", is unchanged: what was checked is true, and the note beside the
figure says what was not. A conversation read back keeps the note, since the answer document carries `outside`.

## Passages from an outside tool server

A connector's result may hold passages instead of rows: text the tool server found, such as the minutes of a meeting.
They are evidence under the call's evidence id, as rows are, and the model is shown them by index,
`{"evidence_id":"ev-2","passages":[{"index":1,"text":"…"}]}`, with `"more": true` right after `evidence_id` when the
connector cut them, so that it does not take a cut list for the whole. What is checked and what is not:

- **A quote is checked as a document's is.** It cites `passage` (`evidence` and `index`), and its words, spaces
  collapsed, must be in that one passage. A tool's passage has no title and no section, so the quote's `title` and
  `section` are absent from the answer.
- **A figure, a table or a computation cannot cite them.** A passage has no cell: such a claim is a mismatch, "ev-2
  holds passages, not rows: quote it".
- **Digits typed from a passage are unsourced,** as from a document. Digits inside a quote that holds are not.
- **The chat says whose the words are.** A quote of an outside passage reads `Quoted from the outside tool server <id>'s
  answer`, and its mismatch `These words aren't in the outside tool server <id>'s answer`. Its source row says
  `<n> passages · outside tool server <id>`.
- **Only a connector's passages are read,** by the `kind` `borrowed.json` gives, never by what the result says of
  itself. An airlock's result, or an own tool's, that holds passages is a failed call: the model is told "the tool
  server returned an unreadable result", and nothing of it is shown, kept or logged.

## What is proven, and what is not

Proven, for every figure marked `sourced` or `computed`:

- It comes from a cell of a tool result of this exchange, one the rules let the asking user read: a masked or
  hidden value can never be a figure, and an aggregate never bypasses a minimum group size, since AIsolate
  computes over cells the user already holds.
- It is written as that cell holds it, or as AIsolate computed it from such cells: no copied-wrong digit, no
  wrong scale, no wrong sign, no unit but the row's.
- Whom, which period, which concept and which unit the model said it is about agree with the row's labels; a value
  computed over cells may instead be about a group its rows share in a column the entity declares as one, the same
  column for the rows of one tool result, and an aggregate's row is about the group it names in such a column. Nothing
  proves that those rows are the whole group. A total is over the rows it cites; an aggregate's row is over the
  group's rows that the call's filters and the person's rules let in: the tool call shows the filters, and nothing in
  the answer says what the rules left out. For an outside row, the concept alone: whom, when and the unit are not
  judged ([Rows from an outside tool server](#rows-from-an-outside-tool-server)).
- A ranking is the ranking of the evidence it names, and the provenance shows the tool call and the arguments
  its schema declares and its query applied (not an undeclared `sort`, not a `limit` the rows did not reach), so
  a reader sees the query's scope. The audit line keeps the arguments as sent, sealed with the asker's key on a sealing install with the backend
  ([Security, Sealed text](security.md#sealed-text)).

For a quote of an outside passage marked `quoted`: its words are in what the tool server answered for the person;
nothing proves that the server's text is right.

Not proven:

- **The narrative.** Words around the figures ("increased", "the highest", "most of the team") are the model's,
  unverified, unless they are themselves a computed figure or a ranking. The text is shown as written.
- **Whether the evidence is the whole story.** A ranking holds within the rows the tool returned, and a tool
  returns at most 20 or 50; a filter the model chose narrows them. The call's arguments are in the provenance
  for that reason.
- **That a declared column is a group.** AIsolate takes the entity's word: a manager's column declared as a group lets a
  total over the reports' rows pass under the manager's name, unless the manager's own row is in the same result.
- **Which row the question meant**, when the figure claims nothing. The labels are shown so a reader sees it;
  only a claim (`about`) can be checked.
- **Numbers in words** ("seventy-eight thousand"), **words of a text column nobody marked as a fact**, and labels
  an entity does not declare: AIsolate checks the digits, the values of the fact columns and the labels it has.
- **What a quote means**: it is the passage's words, not a reading of them.
- **The arithmetic's choice**: AIsolate computes `subtract` exactly, but the model chose the operands and their
  order.

Unsourced figures never block an answer: they are flagged "Unsourced", the loud state, and red is only for a
mismatch.

## Verifiers

Grounding checks what a figure claims about itself and cannot know which row the question meant: with no claim, "the
last troponin" answered with the earlier reading is `sourced`, and so is Northwind's invoice for a question about
Fabrikam. Only the project knows what its questions expect, so an airlock's `AnswerVerifier` handlers judge that. They
run after the answer is grounded, on the grounded answer (each figure with its source's entity, column, row key,
subject, period and unit), the question and the evidence, and return PASS, WARN or FAIL with a sentence; their
verdicts are `verification` on the answer, apart from the figures. A verdict annotates and never blocks, and a PASS
says the rule found nothing wrong, not that the answer is right. To write one: [Write handlers](develop.md#write-handlers).

## Re-running a tool call

A tool call of an audit line can be run again, as it ran, to see whether the rows behind an answer are still
the rows it was given. What it takes:

- **Its arguments.** On a sealed line they are sealed with the asker's key, so re-running its call needs them read within an
  opening ([Audit, Openings](audit.md#openings)): an approved opening that covers the line, an auditor's or a
  developer's, serves each call's arguments in `opened.tools`, and the read goes on the record; a line stored before
  sealing, a headless pod's or a development install's holds them in clear.
- **The same revision.** The MCP server answers only for the revision it loaded. Re-run the call while the airlock
  still serves the line's `revision`, or deploy it again as it was: the revision is the hash of the global, the
  space's and the airlock's documents, so it comes back when all three are as they were.
- **The same user.** The rules are the user's: the call carries a token of the line's `user`, from a client the airlock
  admits. Anyone else's token yields that person's rows, and another hash. A `tool_call` line's `client` is a tool
  caller, which the MCP server admits only on a call marked as the door's: use a client in the airlock's `callers`, or
  add `"door": true` to `_meta` beside the pin, or the call is denied in silence (no rows, another hash, which would
  read as changed data). A line that has a `borrower` is a lent call's: its `client` may be in neither list, and the
  mark is `"borrower": "<the line's borrower.airlock>"`, a JSON string, in `_meta` beside the pin, in place of `door`
  and never with it. The MCP server then admits the call by the lending airlock's roles (its space's and its own) and
  its own machine clients, and only while the version's `lent.json` still lends that tool to that airlock: once the
  lending is withdrawn the call is denied in silence, which reads as changed data and is not.
- **The MCP server.** Its NetworkPolicy admits only its own airlock pod, so an operator of the namespace reaches it
  with a port-forward: `kubectl port-forward -n <namespace> svc/<space>-<airlock>-<version>-mcp-server 8081`.

Then call the line's tool with its arguments and the line's airlock, version and revision in `_meta`, as the airlock pod did, and hash the
rows the way the airlock does (`LINE` holds the audit line, `TOKEN` the user's token; the first tool call here):

```bash
jq -c '{jsonrpc: "2.0", id: 1, method: "tools/call",
        params: {name: .tools[0].name, arguments: .tools[0].args,
                 _meta: {airlock, revision}}}' <<<"$LINE" \
  | curl -s -X POST http://localhost:8081/mcp -H "Authorization: Bearer $TOKEN" \
      -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' -d @- \
  | grep -o '{.*' | jq -r '.result.content[0].text' > evidence.json
jq '{rule_version, rules, obligations_hash, sql_hash}' evidence.json
python3 rows_hash.py < evidence.json
```

`rows_hash.py`, the airlock's canonical form (`RowsHash.of`, which a test pins to this script's output):

```python
import decimal, hashlib, json, sys

def plain(n):
    d = decimal.Decimal(n).normalize()
    return format(d, "f") if d else "0"

rows = json.load(sys.stdin, parse_float=decimal.Decimal)["rows"]
canonical = [
    {k: plain(v) if isinstance(v, (int, decimal.Decimal)) and not isinstance(v, bool) else v
     for k, v in row.items()}
    for row in rows
]
text = json.dumps(canonical, separators=(",", ":"), sort_keys=True, ensure_ascii=False)
print(hashlib.sha256(text.encode()).hexdigest())
```

Compare with the line's tool call: the same `rule_version`, `sql_hash` and hash are the same rows under the same
rules; another `rule_version` or `sql_hash` means the rules or the statement differ, so it is not the same query;
the same rules and statement with another hash mean the data changed since. A `tools` entry without `args` is a
call that failed: there is nothing to re-run.

The line's tool call also says which rules the call matched (`rules`) and carries the fingerprint of the restrictions it
applied (`obligations_hash`), which the re-run's `obligations_hash` repeats when the restrictions are the same. Two lines
with the same fingerprint for a call read the data under the same restrictions (the same rule version, row filter with its
bound values, hidden and masked columns and minimum group size), whatever the rules' names; two people whose row filter binds
their own identity have different ones, which is intended. A call that failed has `null` for both, and a line from
before the fingerprint has neither field ([Security, Audit trail](security.md#audit-trail)).

## The golden set

`conformance/cases/grounding/` holds one set per template, read by both runtimes: the evidence its tools return
and answers in the format, each with one
injected error or none, with the status every figure must get. `GoldenSetTest` runs them, no model involved:

| Error | Injected as | Caught as |
|---|---|---|
| wrong subject | a row of another person, client or patient; another's row as the user's own | mismatch |
| wrong period | last year's row for this year's question, an earlier reading for the last | mismatch |
| wrong concept | another column, a column the result does not have, another concept's row | mismatch |
| wrong unit | another currency or unit beside the figure or claimed, a ranking across currencies | mismatch |
| wrong scope | a group's average as one person's, a row of another tool result | mismatch |
| typed computation | a sum, difference or growth rate typed in the text | unsourced |
| fabricated | a number typed from nowhere, a reference to evidence that does not exist | unsourced, mismatch |
| typed text fact | a drug or a frequency typed from a row instead of cited | unsourced |
| scale, sign | a scale word or sign beside the figure; a scaled or negated number typed | mismatch, unsourced |
| masked | a masked column cited | mismatch |
| tables, rankings | out of order, a row missing, a row of another tool result | mismatch |

```
./gradlew :apps:airlock:test --tests '*GoldenSetTest*'
```

`company-planning.json` and `group-subject.json` are the sets for a figure named after a group: a column the entity
declares, one per tool result, a department of one, a vacant post, an aggregate by department; refused, a manager's
name with the manager's own row in the result or not, a position, and a group's name over an entity that labels a
subject and declares no group; not judged, the rows of a result that labels no subject, an aggregate's aside, declared
group or not.

`connector-passages.json` is the set for a connector's passages (13 cases): a quote that holds, with other spaces, not
in its passage, across two or past the last, a figure, a table and a computation refused, digits typed from a
passage, and a document's passage and rows beside them.

`connector-rows.json` is the set for a connector's rows (24 cases): the claims not judged, `self` included, the checks
that stand, mixed currencies computed, a number sent as text, a quote refused, and an airlock's rows judged beside them.
