# Audit, the Rest Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Finish the audit text sealing design: the development install (`platform.audit.text: clear`) with its
permanent notice, openings requested by a space's developers for their own space, the inputs of a later "same data"
rule (`rules`, `obligations_hash`) from both MCP servers into the line, the conformance and end-to-end tests, and the
documentation the earlier plans left.

**Architecture:** One install-wide setting, read by the backend, the controller and both airlock pods through one
parser (`AuditText`, and its Python twin), decides whether a pod with an ingest seals; the backend takes a clear line
only in a `clear` install and tells the AIsolate UI, which shows a notice on every page. A developer's request is an
auditor's request narrowed to one of their spaces, and a developer reads the openings and the record of their own
requests alone. Both MCP servers fingerprint the obligations a governed query applied into the result they already
return; both airlocks copy the matched rules and the fingerprint into the readable part of each tool entry. A new
conformance case pins what each install writes where, and a script drives a running install through sealing, two
openings, reading, a close and an expiry.

**Tech Stack:** Java 25, Spring Boot, Spring Security, PostgreSQL 18 through Testcontainers, Keycloak through
Testcontainers; Python 3.13 with uv; Next.js and TypeScript with Vitest; Helm; bash with `curl`, `jq` and `kubectl`.

**Spec:** `docs/superpowers/specs/2026-12-02-audit-text-sealing-design.md`, sections 5.5, 8.1, 8.2, 8.5, 10, 13, 14
and 15. This is plan G of its section 17. It builds on plans A (`2026-12-02-person-keys.md`), B
(`2026-12-03-audit-sealing.md`) and C (`2026-12-04-audit-openings.md`), all merged, each with its "As built" section.

## Global Constraints

- **`platform.audit.text`** is `sealed` (the default) or `clear`. It is install-wide: no space, airlock or version
  can change it.
- **With `clear`**, lines carry their text with `"text": "clear"`, the audit readers see it as they did before
  sealing, the key directory and openings are unused, and the AIsolate UI shows a permanent notice that this install
  does not seal audit text.
- **Headless** has no backend, so no key directory: its stdout lines are always `clear`, and the documentation says so.
- **A sealing install never writes a clear line**, in the table, the buffer or stdout.
- **Roles (8.1):** a space's developer requests an opening for their own space only; the auditor for any space; the
  approver and the admin request nothing. "A developer's request must name one of their spaces." "A developer reads
  the events of their own requests."
- **5.5:** each tool entry of the line gains two readable fields: `rules`, the names of the rules that matched, and
  `obligations_hash`, SHA-256 over the canonical JSON of the rule version, the row filter with its bound values, the
  hidden columns, the masked columns and the minimum group size. Both MCP servers add the fingerprint to the evidence;
  both airlocks copy the two fields into the line. The fingerprint differs between two people whose row filter binds
  their own identity, which is intended.
- **13:** the conformance tests prove a sealing install never holds a known question in clear in the table, the buffer
  or stdout, and that a development install marks its lines. The end-to-end test: ask; the stored line holds no clear
  text; request; approve; read; let it expire; the text is no longer served.
- **Both runtimes behave identically** wherever security or the audit trail is concerned: every new behaviour of a
  pod or an MCP server is a case under `conformance/cases/`, run by both runners.
- **Repository conventions** (`CONTRIBUTING.md`): Java tests `given<State>_when<Action>_then<Outcome>` with
  `// Arrange`, `// Act`, `// Assert`, one `@ParameterizedTest` for the same logic over several inputs; Python tests
  `test_given_…_when_…_then_…` with the same comments; frontend tests named by a sentence, as the existing ones;
  comments say why; Conventional Commits, each signed off (`git commit -s`); the vocabulary (airlock, version, space,
  exchange, conversation, AIsolate UI; never application, app or turn). A security property gets a test that fails
  when it breaks. A change to behaviour updates its page in `docs/` in the same merge request, and the merge request
  bumps `version=` in `gradle.properties`.
- **No names.** Nothing written here, in code, tests, commits, branch names or merge requests names a customer, its
  people or a product AIsolate was compared with.
- **No text in a message.** No log line, exception message, refusal or record event carries a question, an answer, a
  tool argument, a grounding or a key.
- **The chart** lives in `aisolate/charts/aisolate` and changes in a merge request of its own.

## Decisions this plan takes

The design calls its names and parameters open to review. All are kept: `platform.audit.text` with `sealed` and
`clear`, `rules`, `obligations_hash` and SHA-256. Where the design leaves a choice, this plan decides as follows.

1. **One parser for the setting.** `AuditText.of(String)` in `libs/config` (the backend, the controller and the Java
   pod share it) and `audit.text_mode(str | None)` in the Python pod: null or blank is `sealed`; exactly `sealed` or
   `clear` is that mode; anything else (`Clear`, `CLEAR`, ` clear`, `plain`) is refused with
   `AISOLATE_AUDIT_TEXT must be sealed or clear, not "<value>"`, which stops the backend, the controller or the pod at
   start. The chart refuses the same values. An absent or mistyped setting can never make an install clear.
2. **How it travels.** The chart renders `AISOLATE_AUDIT_TEXT` into the backend (`aisolate.audit.text`) and
   `audit.text` into the controller's settings; the controller renders `AISOLATE_AUDIT_TEXT` into every airlock pod
   that has an ingest, beside `AISOLATE_AUDIT_URL`, always, `sealed` included. A pod without an ingest gets none.
3. **What `clear` changes in a pod.** A pod with an ingest and `clear` asks for no key and writes clear lines to
   stdout, its buffer and the backend. A pod without an ingest writes clear lines whatever the setting (plan B). A
   pod with an ingest and `sealed` is plan B's. `AuditLog` refuses to be built with keys that do not match: keys
   exactly when there is an ingest and the mode is `sealed`.
4. **What `clear` changes in the backend.** The ingest takes a clear line only in a `clear` install; it takes a
   sealed line in either mode, so lines a pod buffered or wrote before a switch are kept. In a sealing install a clear
   line is refused 400 `text: sealed is required`, as today. Nothing else is switched off: the key endpoint, openings
   and their record answer as in a sealing install, and stay unused because no clear line names a key; sealed lines
   stored before a switch stay readable through an opening. Confirmed by Federico Cavalieri at approval. A clear line must say
   `"text": "clear"` and hold no `sealed`; one without `text` is refused 400 `text: sealed or clear is required`.
   The backend logs one WARN at start in a `clear` install.
5. **How the AIsolate UI learns the mode.** `GET /v1/audit/text`, for anyone signed in to the operators' realm,
   answers `{"text": "sealed"}` or `{"text": "clear"}`. The AIsolate UI asks once per sign-in, as it asks
   `/v1/monitoring`; a failed ask shows nothing. The notice is a warning banner above every page of the shell, that
   cannot be dismissed: **"This install does not seal audit text. Every question, answer and tool argument is kept in
   clear, and the admin, the auditors and each space's developers read it. Use it for development only."** On a
   `clear` install Helm's notes say the same.
6. **Who requests.** The auditor, for any space (plan C), and a developer of a space, for that space, by the space's
   developer list. The admin's role answers for neither: an admin requests nothing, even for a space whose list names
   them, as the AIsolate UI shows the admin as `admin` in every space. Confirmed by Federico Cavalieri at approval. The request's
   `requester_role` is `auditor` when the caller holds the auditor role, else `developer`: an auditor who also
   develops a space requests as an auditor, with an auditor's scope.
7. **A developer's request.** Its checks, after the role: the key id's form (400, as plan C); `space` required (400
   `space: required: a developer requests for one of their spaces`) and one they develop (403
   `not a developer of this space`); then the key's newest line, looked for within the request's scope (the space,
   and its airlock when named), so a developer learns nothing of the person's lines elsewhere: none there is 404
   `no audit line carries this key`, as for an auditor; then the period and the reason (400). The `user` and `client`
   the request stores come from that line. Nothing is written for a refused request.
8. **What a developer reads of openings.** Their own requests (`view=mine`), each of their own by id, and the events
   of their own (`GET /v1/audit/openings/events?opening=<their own id>`). Another's opening by id or by its events:
   403 `not your opening`; `view=waiting`, `view=all`, `/events` without `opening`, and `/verify`: 403 `forbidden`.
   They withdraw and close their own, as an auditor does. A new expression `Access.OWN_OPENINGS_READER` (the
   openings' readers, or a requester) guards `list`, `get` and `events`; `verify` keeps `OPENINGS_READER`.
9. **Reading within a developer's opening** needs no change: the audit endpoints already limit a developer to the
   spaces they develop as of the read (`auditedSpaces`, `requireAudited`), and an opening serves its scope alone. A
   developer taken off the space's list reads nothing within their opening, and no `read` event is written.
10. **The fingerprint.** `obligations_hash` is the lowercase hex SHA-256 of the UTF-8 bytes of the canonical text of
    `{"all_rows", "hidden", "masked", "min_group_size", "rows", "rule_version"}`, keys in that (sorted) order:
    - `rows`: the bound predicates `{"column", "value"}` (keys in that order), each once, ordered by the UTF-8 bytes
      of their canonical text; `[]` when `all_rows` is true, since a rule granting every row makes them moot;
    - `hidden` and `masked`: sorted; `min_group_size`: a whole number or `null`; `rule_version`: the policy's revision;
    - a value: a string as a JSON string; a boolean; a whole number as its digits; a decimal as a JSON number in plain
      notation with its fraction's trailing zeros removed (`2.50` → `2.5`, `100.00` → `100`); any other type (a UUID,
      a date) as its text. The matched rules' names are not in it: `rules` carries them;
    - written compact, non-ASCII unescaped, control characters as `rows-hash.json` writes them (`\u001F`).

    So two people whose calls applied the same restrictions get the same fingerprint, whatever the rules' order or
    names, and two whose row filter bound different values do not.
11. **Where the fingerprint lives.** The SDK's `Result` gains `obligationsHash` (Java: the last component; the 7- and
    8-argument constructors stay and give `""`. Python: `obligations_hash: str = ""`, the last field). The governed
    query sets it from the obligations it applied; `Result.empty` gives `""`. A tool that builds its own result carries
    `""` unless it copies one, as it can write its own `rules`. The tool result JSON writes `obligations_hash` after
    `labels`, before `data_source`.
12. **The line.** A tool entry's keys become `name, args, data_source, rows, rule_version, rules, obligations_hash,
    sql_hash, rows_hash, error` (`args` on a clear line alone). `rules` is the evidence's list (`[]` when nothing
    matched); `obligations_hash` the evidence's text (`""` when nothing was applied). Both are `null` for a failed call,
    as the other evidence fields are, and `obligations_hash` is `null` too when a tool server did not send one. Both
    are readable on a sealed line: no part of the seal and no additional authenticated data changes. The browser's
    evidence event does not carry `obligations_hash`; it is the audit line's alone, as `rows_hash` is.
13. **What reads the two fields.** The backend stores them as readable fields (it already stores unknown readable
    fields). The AIsolate UI's event page shows each call's rules and fingerprint. The PDF and the XBRL report do not
    change: the design keeps the taxonomy.
14. **The conformance case for the setting** is `conformance/cases/audit/text-mode.json`: for each case, the ingest
    (present or not) and the variable's value (absent included), and what follows: the start refused with its
    sentence, or the line's `text`, whether the pod asked for a key, and where the case's known question may be found
    among `stdout`, `buffer` and `ingest`. Both runners run their pod against a stub backend. The table's side is the
    backend's own test (Task 5): there is one backend.
15. **The end-to-end script** is `scripts/e2e-audit.sh`, as `e2e-conversations.sh`: it drives an install over its
    API, one `PASS` or `FAIL` line a step. It lets an opening expire, so it needs an install rendered with
    `platform.audit.openings.hours: 1`, and a run lasts a little over an hour. **Which install it runs against is asked
    of Federico Cavalieri at approval**: this repository has no cluster of its own.
16. **Release notes.** `docs/release.md` writes a release's notes before its tag, and no tag is part of this plan.
    The merge request's description carries the design's whole section of the next release's notes (sealing,
    openings, AWS KMS, the development install, developers' requests, the fingerprint), so whoever cuts the release
    copies one block.
17. **Other lines in flight.** Plans E, I and K change the airlocks' exchange code, the audit line and its schema on
    their branches. Whichever merges second takes the other's fields. Plan K's `tool_call` line is that plan's.

## Review Focus

1. **A setting that is absent, blank or mistyped** (`Clear`, ` clear`, `none`) in the chart, the backend, the
   controller or a pod. Expected: absent and blank are `sealed`; anything else stops that component at start with
   decision 1's sentence, never a clear line. Tests in Tasks 5, 6, 7 and 11.
2. **An install switched between modes** while pods rendered before the switch still run or hold buffered lines.
   Expected: `sealed` → `clear`, the backend keeps taking their sealed lines; `clear` → `sealed`, their clear lines are
   refused 400 and counted as dropped by the pod, and the table holds none of their text. Tests in Task 5.
3. **A developer whose space list changes** after their request is approved. Expected: off the list, they read no line
   within it (403 on a single line, nothing listed) and no `read` event is written; withdrawing or closing still works
   while they develop any space. Tests in Task 8.
4. **Bound values of awkward kinds in the fingerprint:** a decimal identity written `2.50`, `2.5` and `2.500`; a value
   holding U+001F, a non-ASCII letter, and an astral character beside U+FFFF; one predicate given by two rules; the
   same predicates in another order; `all_rows` beside a predicate. Expected: one fingerprint wherever the restriction
   is the same, the two runtimes byte for byte, and another where the bound value differs. Vectors in Task 1, run by
   both runners (Tasks 1 and 2).
5. **A developer probing other spaces through a request:** a key id whose lines are all in another space; an airlock
   of another space; a space they develop alone without the person ever asking there. Expected: 404 or 403 as decision
   7 orders them, nothing recorded, and nothing of the other space's lines (`user`, `client`) in any answer. Tests in
   Task 8.

## File structure

| File | Responsibility |
|---|---|
| `libs/config/…/AuditText.java` | The setting's one Java parser |
| `apps/tool-server/…/domain/rules/ObligationsHash.java` | The fingerprint and its canonical text |
| `libs/sdk/…/Result.java`, `libs/sdk-python/src/aisolate/tools.py` | The result carries the fingerprint |
| `apps/tool-server/…/domain/GovernedQueryService.java`, `apps/tool-server-python/…/rules.py`, `governed.py` | Each MCP server computes and writes it |
| `apps/airlock/…/domain/chat/ToolEvidence.java`, `ChatEvent.java`, `ChatExchange.java`, `ExchangeAudit.java`, `audit/AuditEvent.java` | The Java pod copies `rules` and the fingerprint into the line |
| `apps/airlock-python/…/evidence.py`, `exchange.py`, `audit.py` | The same in Python, and the Python pod's mode |
| `apps/airlock/…/domain/chat/audit/AuditLog.java`, `infrastructure/config/AirlockProperties.java`, `ChatConfig.java` | The Java pod's mode |
| `apps/controller/…/render/ControllerProperties.java`, `Renderer.java` | The controller hands each pod the mode |
| `apps/backend/…/infrastructure/audit/AuditProperties.java`, `AuditTextWarning.java`, `domain/audit/AuditLine.java`, `AuditService.java`, `application/AuditController.java` | The backend takes clear lines in a clear install, and says which install it is |
| `apps/backend/…/infrastructure/security/Access.java`, `domain/opening/OpeningService.java`, `domain/audit/AuditRepository.java`, `application/OpeningController.java` | Developers' requests and what they read of openings |
| `apps/frontend/src/lib/auditText.ts`, `app/(app)/layout.tsx`, `components/AuditEvent.tsx`, `lib/audit.ts` | The notice; a call's rules and fingerprint |
| `apps/frontend/src/lib/roles.ts`, `lib/rail.ts`, `app/(app)/openings/…`, `components/OpeningForm.tsx` | A developer's requests in the AIsolate UI |
| `conformance/cases/audit/text-mode.json`, `conformance/cases/rules/obligations-hash.json` | What both runtimes must do |
| `scripts/e2e-audit.sh` | The end-to-end path |

`apps/backend/…` stands for `apps/backend/src/main/java/com/reportix/aisolate/backend`, `apps/airlock/…` for
`apps/airlock/src/main/java/com/reportix/aisolate/airlock`, `apps/tool-server/…` for
`apps/tool-server/src/main/java/com/reportix/aisolate/toolserver`, `apps/controller/…` for
`apps/controller/src/main/java/com/reportix/aisolate/controller`, `libs/config/…` for
`libs/config/src/main/java/com/reportix/aisolate/config`, `libs/sdk/…` for `libs/sdk/src/main/java/com/reportix/aisolate/sdk`,
`apps/airlock-python/…` for `apps/airlock-python/src/aisolate_airlock`, `apps/tool-server-python/…` for
`apps/tool-server-python/src/aisolate_tool_server`. Java tests sit under the same packages in `src/test/java`.

**Models when executed with subagents:** implementers on Opus 5.5, except Tasks 9, 11 and 12, which are mechanical
and run on Sonnet 5.5. Task 14 runs in this session. Every reviewer runs on Opus 5.5. A model refused or
rate-limited is waited for and asked again, never replaced.

---

### Task 1: The fingerprint in the Java MCP server, and its vectors

**Touches a guarantee:** the audit trail (what the line records of the restrictions a person's data was read under).

**Files:**
- Create: `apps/tool-server/…/domain/rules/ObligationsHash.java`, `conformance/cases/rules/obligations-hash.json`
- Modify: `libs/sdk/…/Result.java`, `apps/tool-server/…/domain/GovernedQueryService.java` (`Bound.run`)
- Modify: every case that spells a whole tool result (`conformance/cases/rules/compensation.json`, `vitals.json`,
  `conformance/cases/admission/tool-server.json`, and any other `grep -l '"sql_hash"' conformance/cases/{rules,admission,errors,sql-safety}` finds holding one), `conformance/README.md`
- Test: `apps/tool-server/src/test/java/…/conformance/ObligationsHashConformanceTest.java` (create);
  `RulesConformanceTest.java`, `ToolServerAdmissionConformanceTest.java` and any runner whose file changed (modify)

**Interfaces:**
- Produces:
  - `public static String ObligationsHash.canonical(String ruleVersion, Obligations obligations)`: decision 10's text.
  - `public static String ObligationsHash.of(String ruleVersion, Obligations obligations)`: its SHA-256, 64 lowercase
    hex digits.
  - `Result(String entity, int rowCount, List<String> columns, List<Map<String, Object>> rows, String ruleVersion,
    List<String> rules, String sqlHash, Labels labels, String obligationsHash)`; `Result.obligationsHash()`; the tool
    result JSON's `obligations_hash`, after `labels`.
  - `obligations-hash.json`: `description`, and `cases`, each `id`, `rule_version`, `obligations` as the rules cases
    write them (`all_rows`, `rows` of `{column, value}`, `hidden`, `masked`, `min_group_size`, `matched_rules`; a
    number with a fraction is read as a decimal, one without as a whole number), and `expect`: `canonical` and
    `obligations_hash`.

- [ ] **Step 1: Write `obligations-hash.json`.** The `canonical` texts are written by hand from decision 10, and each
  hash is `printf '%s' '<canonical>' | sha256sum`. The cases:

| `id` | Holds | Pins |
|---|---|---|
| `own-row` | `employee_id` = 2, `internal_notes` hidden, `iban` masked, rule version `0123456789ab` | `{"all_rows":false,"hidden":["internal_notes"],"masked":["iban"],"min_group_size":null,"rows":[{"column":"employee_id","value":2}],"rule_version":"0123456789ab"}` |
| `another-person` | as `own-row` with 3 | another hash |
| `decimal-2-50`, `decimal-2-5`, `decimal-2-500` | a decimal bound value | one canonical text, `2.5`, and one hash |
| `whole-decimal` | `100.00` | `100` |
| `non-ascii`, `control-character` | `Zoë`; `a` U+001F `b` | unescaped; `"a\u001Fb"` |
| `astral-after-bmp` | two predicates on one column, U+1F600 then U+FFFF | U+FFFF first (UTF-8 byte order) |
| `repeated-predicate` | one predicate from two rules | listed once; the hash of the case with it once |
| `reordered` | `own-row`'s predicates, hidden and masked columns in another order, other rule names | `own-row`'s hash |
| `all-rows` | `all_rows` with a predicate | `"rows":[]` |
| `group-size` | `min_group_size` 5 | `5` |
| `other-revision` | `own-row` at another rule version | another hash |

- [ ] **Step 2: Write `ObligationsHashConformanceTest.givenObligations_whenFingerprinted_thenTheCasesTextAndHash`**,
  a `@ParameterizedTest` over the cases, reading the file with decimals as `BigDecimal`: `canonical(...)` equals
  `expect.canonical`, `of(...)` equals `expect.obligations_hash`.
- [ ] **Step 3: Run it.** `./gradlew :apps:tool-server:test --tests '*ObligationsHashConformanceTest*'` → FAIL
  (`ObligationsHash` does not exist).
- [ ] **Step 4: Implement `ObligationsHash`**, and give `Result` its component (the javadoc says what it is, and that a
  result a tool built itself carries `""`). `Bound.run` passes `ObligationsHash.of(policy.ruleVersion(), obligations)`
  to the result it returns. Write the canonical text with a writer of its own (a `JsonMapper` with
  `WRITE_BIGDECIMAL_AS_PLAIN`), a `BigDecimal` value `stripTrailingZeros()`ed, a `Long`, `Integer`, `Short` or
  `BigInteger` as its digits.
- [ ] **Step 5: Run it** → PASS.
- [ ] **Step 6: The whole results.** In `RulesConformanceTest` the result it builds takes
  `ObligationsHash.of(ruleVersion, obligations)` (`""` for a denied case). Run the tool server's conformance runners:
  each result whose expectation lacks `obligations_hash` fails. Add the field to each expectation, after `labels`, the
  value the Java code gives (the Java runtime is the reference): `""` for every empty result.
- [ ] **Step 7: The README.** The rules section lists `obligations_hash` in the result; a section
  `rules/obligations-hash.json` says what the file pins, with decision 10 as its rule; the layout table gains its row
  (Java code `ObligationsHash`, runners `ObligationsHashConformanceTest` and
  `apps/tool-server-python/tests/conformance/test_obligations_hash.py`).
- [ ] **Step 8: Run.** `./gradlew :libs:sdk:test :apps:tool-server:test :apps:cli:test` → PASS (`:apps:cli:test`
  compiles the templates against the SDK).
- [ ] **Step 9: Commit.** `feat(tool-server): the obligations a call applied, fingerprinted into its result`

### Task 2: The fingerprint in the Python MCP server

**Touches a guarantee:** the audit trail, in the second runtime.

**After:** Task 1

**Files:**
- Modify: `libs/sdk-python/src/aisolate/tools.py` (`Result.obligations_hash`), `apps/tool-server-python/…/rules.py`,
  `governed.py` (`_Bound._run`, `result_json`)
- Test: `apps/tool-server-python/tests/conformance/test_obligations_hash.py` (create);
  `tests/conformance/test_rules.py`, `test_tool_admission.py` and any runner whose file Task 1 changed (modify)

**Interfaces:**
- Consumes: `conformance/cases/rules/obligations-hash.json` and the results Task 1 changed.
- Produces: `rules.canonical_obligations(rule_version: str, obligations: Obligations) -> str`,
  `rules.obligations_hash(rule_version: str, obligations: Obligations) -> str`; `Result.obligations_hash: str = ""`;
  `result_json` writes `obligations_hash` after `labels`.

- [ ] **Step 1: Write `test_obligations_hash.py`**: `test_given_obligations_when_fingerprinted_then_the_cases_text_and_hash`,
  parametrised over the file read with `parse_float=Decimal`.
- [ ] **Step 2: Run.** `cd apps/tool-server-python && uv run pytest tests/conformance` → FAIL (the new test, and every
  result Task 1 changed).
- [ ] **Step 3: Implement.** A `Decimal` is `normalize()`d and written with `format(value, "f")`; `bool` is checked
  before `int`. Order the predicates by `text.encode()` of each one's canonical text, never by `str` comparison, which
  is code-point order on the text and not byte order once escaped.
- [ ] **Step 4: Run** `uv run pytest` in `apps/tool-server-python` and `libs/sdk-python`, and `./gradlew pythonTest`
  → PASS.
- [ ] **Step 5: Commit.** `feat(tool-server-python): the obligations a call applied, fingerprinted as Java does`

### Task 3: The Java airlock writes `rules` and the fingerprint

**Touches a guarantee:** the audit trail (what stays readable on a sealed line).

**Files:**
- Modify: `apps/airlock/…/domain/chat/ToolEvidence.java`, `ChatEvent.java` (`Evidence`), `ChatExchange.java`
  (`callTool`), `ExchangeAudit.java`, `audit/AuditEvent.java` (`Tool`)
- Modify: `conformance/cases/audit/audit-event.schema.json`, `exchange.json`, `tool-error.json`, `sealing.json`,
  `conformance/README.md`
- Test: `apps/airlock/src/test/java/…/domain/chat/AuditConformanceTest.java`,
  `…/domain/chat/audit/SealingConformanceTest.java`, `…/domain/chat/audit/AuditLogTest.java`,
  `…/application/ChatStreamingIntegrationTest.java` (modify)

**Interfaces:**
- Produces: `AuditEvent.Tool(String name, Map<String, Object> args, String dataSource, Integer rows, String ruleVersion,
  List<String> rules, String obligationsHash, String sqlHash, String rowsHash, String error)`; the tool entry's wire
  order of decision 12; `ToolEvidence.obligationsHash()` (`@JsonProperty("obligations_hash")`);
  `ChatEvent.Evidence.obligationsHash()`, `@JsonIgnore`.

- [ ] **Step 1: The schema and the examples.** The schema's tool entry gains `rules` (`array` of strings or `null`)
  and `obligations_hash` (`string` matching `^([0-9a-f]{64})?$`, or `null`), both required, in decision 12's place;
  its description says what each is and that both are readable on a sealed line. `exchange.json`'s call gains
  `"rules": ["own-record"]` and a 64-digit fingerprint; `tool-error.json`'s failed call `null` for both. Each line of
  `sealing.json` gains the two fields in its tool entries, in `line` and in `expect.line` alike: they are readable, so
  every `n` and `c` stays as it is.
- [ ] **Step 2: Write the tests.**

| Test | Asserts |
|---|---|
| `AuditLogTest.givenAToolCallWithRulesAndAFingerprint_whenRecorded_thenBothAreOnTheEntryInWireOrder` | the entry's keys are decision 12's; `rules` and `obligations_hash` as given |
| `AuditLogTest.givenASealingLog_whenAToolCallIsRecorded_thenRulesAndTheFingerprintStayReadable` | the sealed line's entry holds both; `sealed.parts.tools[0]` opens (`SealOpener`) to the arguments alone |
| `AuditLogTest.givenAFailedCallBetweenTwoThatRan_whenRecorded_thenItsRulesAndFingerprintAreNullAndTheOthersKeepTheirs` | the middle entry `null` for both, the outer two theirs, `parts.tools` `[{…}, null, {…}]` |
| `ChatStreamingIntegrationTest.givenAToolResultWithAFingerprint_whenStreamed_thenTheEvidenceEventCarriesRulesAndNoFingerprint` | the SSE `evidence` event has `rules` and no `obligations_hash`; the audit line has both |
| `AuditConformanceTest` (existing) | the examples pass in wire order, clear and sealed |

- [ ] **Step 3: Run.** `./gradlew :apps:airlock:test --tests '*AuditLogTest*' --tests '*AuditConformanceTest*' --tests '*SealingConformanceTest*' --tests '*ChatStreamingIntegrationTest*'`
  → FAIL.
- [ ] **Step 4: Implement.** `ExchangeAudit` copies `found.rules()` and `found.obligationsHash()` into the entry; a
  `ToolError` leaves both `null`.
- [ ] **Step 5: Run** the same, then `./gradlew :apps:airlock:test` → PASS.
- [ ] **Step 6: The README** says, in its audit section, that a tool entry carries `rules` and `obligations_hash`,
  readable on both kinds of line.
- [ ] **Step 7: Commit.** `feat(airlock): the audit line records each call's rules and the fingerprint of its restrictions`

### Task 4: The Python airlock writes them too

**Touches a guarantee:** the audit trail, in the second runtime.

**After:** Task 3

**Files:**
- Modify: `apps/airlock-python/…/evidence.py`, `exchange.py`, `audit.py`
- Test: `apps/airlock-python/tests/conformance/test_audit.py`, `tests/conformance/test_sealing.py`,
  `tests/test_audit_sink.py`, `tests/test_chat.py` (modify)

**Interfaces:**
- Consumes: Task 3's schema, examples and wire order.
- Produces: the same tool entry from the Python pod; the browser's evidence event without `obligations_hash`.

- [ ] **Step 1: Write the tests**, Task 3's three `AuditLogTest` cases and the streaming case, as
  `test_given_…` functions in `tests/test_audit_sink.py` (where the Python `AuditLog` is tested) and `tests/test_chat.py`.
- [ ] **Step 2: Run.** `cd apps/airlock-python && uv run pytest` → FAIL.
- [ ] **Step 3: Implement**, as Task 3.
- [ ] **Step 4: Run** `uv run pytest`, then `./gradlew :apps:airlock:test --tests '*ConformanceTest*'` → PASS.
- [ ] **Step 5: Commit.** `feat(airlock-python): the audit line records each call's rules and fingerprint, as Java does`

### Task 5: The backend: a development install, and which install this is

**Touches a guarantee:** what is stored in clear.

**Files:**
- Create: `libs/config/…/AuditText.java`, `apps/backend/…/infrastructure/audit/AuditTextWarning.java`
- Modify: `apps/backend/…/infrastructure/audit/AuditProperties.java` (`text`), `apps/backend/src/main/resources/application.properties`
  (`aisolate.audit.text=${AISOLATE_AUDIT_TEXT:}`), `domain/audit/AuditLine.java`, `AuditService.java` (`ingest`),
  `application/AuditController.java` (`GET /v1/audit/text`)
- Test: `libs/config/src/test/java/…/AuditTextTest.java` (create), `apps/backend/src/test/java/…/domain/audit/AuditLineTest.java`,
  `…/application/AuditIntegrationTest.java` (modify), `…/application/AuditClearInstallIntegrationTest.java` (create)

**Interfaces:**
- Produces:

```java
/** platform.audit.text: whether the pods of an install with a backend seal their lines' text. */
public enum AuditText {
  SEALED, CLEAR;

  /** Null or blank: SEALED. IllegalArgumentException with decision 1's sentence for any other value. */
  public static AuditText of(String value);

  /** sealed or clear, as the line's text and the setting write it. */
  public String json();
}
```

  - `AuditProperties(String ingestKey, int ingestPort, int retentionMonths, String entity, String text)`, `text`
    `@DefaultValue("")`, read through `AuditText.of` in the compact constructor (so a wrong value stops the start), and
    `AuditText textMode()`.
  - `static AuditLine AuditLine.parse(String json, AuditText install)`.
  - `GET /v1/audit/text`, `Access.SIGNED_IN` → `{"text": "sealed" | "clear"}` (`AuditController.TextDTO(String text)`).

- [ ] **Step 1: Write the tests.**

| Test | Asserts |
|---|---|
| `AuditTextTest.givenAValue_whenRead_thenTheModeOrTheRefusal` | `null`, `""`, `"  "`, `sealed` → `SEALED`; `clear` → `CLEAR`; `Clear`, `CLEAR`, `" clear"`, `plain` → `IllegalArgumentException` with `AISOLATE_AUDIT_TEXT must be sealed or clear, not "<value>"` |
| `AuditLineTest.givenAnInstallAndALine_whenParsed_thenTakenOrRefused` | sealing install: sealed line taken (`text_mode` sealed), clear line 400 `text: sealed is required`; clear install: clear line taken (`text_mode` clear, its `question` in the body), sealed line taken (sealed), a clear line holding `sealed` 400 `sealed: not on a clear line`, a line without `text` 400 `text: sealed or clear is required` |
| `AuditIntegrationTest.givenASealingInstall_whenAClearLineIsIngested_then400AndNoRowHoldsItsQuestion` | the ingest answers 400; no row's body holds the line's marker (a query over `audit_events` as the test's own role) |
| `AuditIntegrationTest.givenASealingInstall_whenTheTextModeIsAsked_thenSealed` | `guest` reads `{"text":"sealed"}`; without a token 401 |
| `AuditClearInstallIntegrationTest.givenAClearInstall_whenAClearLineIsIngested_thenStoredClearAndReadWithItsText` | `aisolate.audit.text=clear`: 201; `GET /v1/audit/events/{id}` as `auditor` shows the question, `text_mode` clear; `/v1/audit/verify` ok |
| `AuditClearInstallIntegrationTest.givenAClearInstall_whenASealedLineIsIngested_thenStoredSealed` | a sealed line from before a switch is kept |
| `AuditClearInstallIntegrationTest.givenAClearInstall_whenTheTextModeIsAsked_thenClear` | `{"text":"clear"}` |
| `AuditClearInstallIntegrationTest.givenAClearInstall_whenTheBackendStarts_thenOneWarning` | the start's log holds the WARN once, and no question |

- [ ] **Step 2: Run.** `./gradlew :libs:config:test :apps:backend:test --tests '*AuditLineTest*' --tests '*AuditIntegrationTest*' --tests '*AuditClearInstallIntegrationTest*'`
  → FAIL.
- [ ] **Step 3: Implement.** `AuditTextWarning` logs, on `ApplicationReadyEvent` in a clear install:
  `this install does not seal audit text (AISOLATE_AUDIT_TEXT=clear): every question, answer and tool argument is stored in clear; for development only`.
- [ ] **Step 4: Run** the same, then `./gradlew :apps:backend:test` → PASS. `ArchitectureTest` passes: the new
  endpoint names `Access.SIGNED_IN`.
- [ ] **Step 5: Commit.** `feat(backend): a development install keeps its audit text in clear, and says so`

### Task 6: The Java pod and the controller: a development install

**Touches a guarantee:** what leaves in clear.

**After:** Task 5

**Files:**
- Modify: `apps/airlock/…/infrastructure/config/AirlockProperties.java` (`Audit.text`),
  `apps/airlock/src/main/resources/application.properties` (`aisolate.audit.text=${AISOLATE_AUDIT_TEXT:}`),
  `infrastructure/config/ChatConfig.java`, `domain/chat/audit/AuditLog.java`
- Modify: `apps/controller/…/render/ControllerProperties.java` (`Audit.text`), `Renderer.java` (`buildAuditEnv`),
  `apps/controller/src/test/java/…/support/TestSettings.java`, the expected render
  `apps/controller/src/test/resources/expected/release.yaml` (gains the variable)
- Create: `conformance/cases/audit/text-mode.json`; Modify: `conformance/README.md`
- Test: `apps/airlock/src/test/java/…/conformance/AuditTextConformanceTest.java` (create),
  `…/domain/chat/audit/AuditLogTest.java`, `apps/controller/src/test/java/…/render/RendererTest.java`,
  `ControllerPropertiesTest.java` (modify)

**Interfaces:**
- Consumes: `AuditText` (Task 5).
- Produces:
  - `AuditLog(JsonMapper jsonMapper, MeterRegistry meters, AuditSink sink, boolean stdout, AuditKeys keys,
    boolean failClosed, AuditText text)`; `public boolean seals()`: an ingest and `SEALED`. The stdout-only
    constructor stays. `IllegalArgumentException` when `keys.enabled() != seals()`.
  - `ControllerProperties.Audit(String url, String ingestKey, boolean failClosed, boolean stdout, String text)`, read
    through `AuditText.of`; each pod with an ingest gets `AISOLATE_AUDIT_TEXT` = `text().json()`.
  - `text-mode.json`: `description`, `question` (the known question, with a marker), `cases`, each `id`, `ingest`
    (bool), `text` (the variable's value; the key absent for no variable), `expect`: `{"start": "<sentence>"}`, or
    `{"text": "sealed"|"clear", "key_asked": bool, "question_in": [...]}`, `question_in` a subset of `stdout`,
    `buffer`, `ingest`.

- [ ] **Step 1: Write `text-mode.json`.**

| `id` | `ingest`, `text` | `expect` |
|---|---|---|
| `ingest-unset` | true, absent | sealed, key asked, the question nowhere |
| `ingest-blank` | true, `""` | as `ingest-unset` |
| `ingest-sealed` | true, `sealed` | as `ingest-unset` |
| `ingest-clear` | true, `clear` | clear, no key asked, `["stdout", "buffer", "ingest"]` |
| `headless-sealed`, `headless-clear` | false, `sealed` / `clear` | clear, no key asked, `["stdout"]` |
| `upper-case`, `padded`, `other` | true, `CLEAR` / `" clear"` / `plain` | the start refused with decision 1's sentence |

- [ ] **Step 2: Write the tests.**

| Test | Asserts |
|---|---|
| `AuditTextConformanceTest.givenAnInstallsMode_whenAPersonAsks_thenTheLineAndWhereTheQuestionIs` | per case, a pod as `SealedChatIntegrationTest` makes it (`AuditBackendStub`, a scripted model): a refused case's `AuditText.of` message; else the line's `text`, whether the stub was asked for a key, and the question's presence in stdout (`AuditCapture`), in the buffered file (asked with the stub away) and in the line the stub took, exactly as `question_in` says |
| `AuditLogTest.givenAnIngestAndClearText_whenRecorded_thenTheClearLineGoesEverywhereAndNoKeyIsAsked` | stdout and the buffer hold the clear line with the question; `sealingKey` is null without asking |
| `AuditLogTest.givenKeysThatDoNotMatchTheMode_whenTheLogIsMade_thenRefused` | parametrised: (ingest, `SEALED`, no keys), (ingest, `CLEAR`, keys), (no ingest, `CLEAR`, keys) → `IllegalArgumentException` |
| `RendererTest.givenEachMode_whenAnAirlockIsRendered_thenItsPodsAreToldIt` | `sealed` and `clear` reach `AISOLATE_AUDIT_TEXT` of both pod kinds' airlock container; without an ingest, no such variable |
| `ControllerPropertiesTest.givenAModeThatIsNone_whenRead_thenRefused` | `plain` → decision 1's sentence; null → `sealed` |

- [ ] **Step 3: Run.** `./gradlew :apps:airlock:test --tests '*AuditTextConformanceTest*' --tests '*AuditLogTest*' :apps:controller:test`
  → FAIL.
- [ ] **Step 4: Implement.** `ChatConfig` makes `AuditKeys` only for an ingest and `SEALED`, and hands `AuditLog` the
  mode; `record` writes the clear line where it does not seal. The pod's start reads `AuditText.of` once.
- [ ] **Step 5: Run** the same, then `./gradlew :apps:airlock:test :apps:controller:test` → PASS.
- [ ] **Step 6: The README.** The layout table's row for `cases/audit/text-mode.json` (Java code `AuditText`,
  `AuditLog`, `ChatConfig`; runners `AuditTextConformanceTest` and `apps/airlock-python/tests/conformance/test_audit_text.py`),
  and its section: the cases' shape, and that the backend's own refusal of clear lines is tested in the backend.
- [ ] **Step 7: Commit.** `feat(airlock): a development install's pods write clear lines, and nothing else does`

### Task 7: The Python pod: a development install

**Touches a guarantee:** what leaves in clear, in the second runtime.

**After:** Task 6

**Files:**
- Modify: `apps/airlock-python/…/audit.py` (`text_mode`, `AuditLog`), `__main__.py`
- Test: `apps/airlock-python/tests/conformance/test_audit_text.py` (create), `tests/test_audit_sink.py` (modify)

**Interfaces:**
- Consumes: `text-mode.json` (Task 6).
- Produces: `audit.text_mode(value: str | None) -> str` (`"sealed"` or `"clear"`; `ValueError` with decision 1's
  sentence); `AuditLog(sink, stdout=True, out=None, keys=None, fail_closed=True, text="sealed")`; `AuditLog.seals`:
  an ingest and `"sealed"`.

- [ ] **Step 1: Write the tests**: `test_given_an_installs_mode_when_a_person_asks_then_the_line_and_where_the_question_is`
  over `text-mode.json`, its pod made as `tests/test_sealed_chat.py` makes one; and Task 6's two `AuditLogTest` cases
  in `tests/test_audit_sink.py`.
- [ ] **Step 2: Run.** `cd apps/airlock-python && uv run pytest tests/conformance/test_audit_text.py tests/test_audit_sink.py` → FAIL.
- [ ] **Step 3: Implement.** `__main__.py` reads `AISOLATE_AUDIT_TEXT` through `text_mode` before it builds the sink,
  and builds `AuditKeys` only for an ingest and `"sealed"`.
- [ ] **Step 4: Run** `uv run pytest`, then `./gradlew :apps:airlock:test --tests '*AuditTextConformanceTest*'` → PASS.
- [ ] **Step 5: Commit.** `feat(airlock-python): a development install's pods write clear lines, as Java's do`

### Task 8: Developers request openings for their space

**Touches a guarantee:** authorization (who may ask to read a person's text, and what they learn by asking).

**Files:**
- Modify: `apps/backend/…/infrastructure/security/Access.java`, `domain/opening/OpeningService.java`,
  `domain/audit/AuditRepository.java`, `application/OpeningController.java`
- Test: `apps/backend/src/test/java/…/application/OpeningIntegrationTest.java`, `OpeningReadIntegrationTest.java`,
  `…/ArchitectureTest.java` (modify)

**Interfaces:**
- Produces:
  - `Access.openingRequester()`: `auditor()`, or a space's developer list names the caller and they are not the admin.
  - `public boolean Access.requestsFor(String spaceId)`: a developer of that space by its list, not the admin.
  - `Access.OWN_OPENINGS_READER = "@access.openingsReader() or @access.openingRequester()"`, on `list`, `get` and
    `events`; `verify` keeps `OPENINGS_READER`; `request`, `withdraw` and `close` keep `OPENING_REQUESTER`.
  - `Optional<Row> AuditRepository.newestUnderKey(String keyId, String space, String airlock)`: `space` and `airlock`
    null for any.
  - `OpeningService.request` records `requester_role` `auditor` or `developer` (decision 6) with decision 7's checks;
    `list`, `get` and `events` apply decision 8 for a caller who is no openings reader.

- [ ] **Step 1: Write the tests.** `jasmine` develops `openings-lab`; a second space `openings-other` holds lines of
  the same person's key; `andrew` (admin) is put on `openings-lab`'s list for his case.

| Test | Asserts |
|---|---|
| `givenADeveloper_whenRequestingForTheirSpace_thenCreatedAsDeveloper` | 201; `requester_role` `developer`; the `requested` event's `role` `developer`; `user` and `client` from the newest line in `openings-lab` |
| `givenADeveloper_whenRequestingWithoutASpaceOrForAnother_thenRefusedAndNothingRecorded` | no space: 400 decision 7's sentence; `openings-other`: 403 `not a developer of this space`; no row, no event |
| `givenADeveloper_whenTheKeysLinesAreInAnotherSpaceOnly_then404AndNothingOfThem` | 404 `no audit line carries this key`; the answer names no `user` or `client` |
| `givenADeveloperWhoAudits_whenRequestingForEverySpace_thenAsAuditor` | a person with `aisolate-auditor` on the list, no space: 201, `requester_role` `auditor` |
| `givenTheAdminOnASpacesList_whenRequesting_then403AndNothingRecorded` | `andrew`: 403 `forbidden` |
| `givenADeveloper_whenReadingOpenings_thenTheirOwnAlone` | `view=mine` lists theirs; `view=all` and `view=waiting` 403 `forbidden`; their own by id 200, another's 403 `not your opening`; `/events?opening=` theirs 200, another's 403 `not your opening`, without `opening` 403 `forbidden`; `/verify` 403 |
| `givenADevelopersRequest_whenTheyWithdrawOrClose_thenItEnds` | withdraw while requested, close once approved: 200 |
| `OpeningReadIntegrationTest.givenADevelopersApprovedOpening_whenTheyRead_thenTheLinesOfTheirSpaceOpen` | lines of `openings-lab` carry `opened`; the same key's line in `openings-other` is not listed and its single read is 403 |
| `OpeningReadIntegrationTest.givenADeveloperTakenOffTheSpace_whenReadingWithinTheirOpening_thenNothingIsServed` | the list holds no line of it; the single read 403; no `read` event |

  The existing `givenACallerWhoMayNotRequest_whenRequesting_then403AndNothingRecorded` loses `jasmine`;
  `givenRequests_whenListedByEachReader_thenWhatTheyMaySee` and
  `givenAnOpening_whenReadByIdOrItsEvents_thenTheReadersSeeItAndOthersDoNot` take decision 8 for her.
- [ ] **Step 2: Run.** `./gradlew :apps:backend:test --tests '*OpeningIntegrationTest*' --tests '*OpeningReadIntegrationTest*'` → FAIL.
- [ ] **Step 3: Implement.** The class comment of `Access` and the comments that said "plan G adds a space's
  developers" now say what is. `OpeningService.AUDITOR` gives way to the role the caller requests as.
- [ ] **Step 4: Run** the same, then `./gradlew :apps:backend:test` → PASS (`ArchitectureTest` takes the new
  expression).
- [ ] **Step 5: Commit.** `feat(backend): a space's developers request openings for their space, and follow their own`

### Task 9: The AIsolate UI: the notice, and a call's rules and fingerprint *(mechanical: Sonnet 5.5)*

**After:** Task 3, Task 5

**Files:**
- Create: `apps/frontend/src/lib/auditText.ts`
- Modify: `apps/frontend/src/lib/api.ts` (`audit.text`), `app/(app)/layout.tsx`, `lib/audit.ts` (a tool's `rules`,
  `obligations_hash`), `components/AuditEvent.tsx`
- Test: `apps/frontend/src/lib/__tests__/auditText.test.ts` (create), `components/__tests__/Audit.test.ts` (modify)

**Interfaces:**
- Consumes: `GET /v1/audit/text` (Task 5); the tool entry (Task 3).
- Produces: `useAuditText(): "sealed" | "clear" | null` (null until known or when the ask failed), asked once per
  sign-in as `useMonitoring` asks; `CLEAR_NOTICE`, decision 5's sentence.

- [ ] **Step 1: Write the tests**: "a clear install shows the notice on every page, and it cannot be closed"; "a
  sealing install, or one whose mode could not be read, shows none"; "an event lists each call's rules and its
  obligations hash, and none for a failed call".
- [ ] **Step 2: Run.** `npm test -w apps/frontend` → FAIL.
- [ ] **Step 3: Implement.** The notice is the shell's `Banner` of the warning kind above the page, outside every
  page's own frame; the event page's provenance list gains **Rules** (`<tool>: <rule>, <rule>`, `none` for `[]`) and
  **Obligations hashes** (`<tool>: <hash>`), after **Rows hashes**.
- [ ] **Step 4: Run** `npm run lint && npm run format && npm test && npm run build` → PASS.
- [ ] **Step 5: Commit.** `feat(frontend): a clear install says so on every page; an event shows each call's rules`

### Task 10: The AIsolate UI: a developer's requests

**After:** Task 8

**Files:**
- Modify: `apps/frontend/src/lib/roles.ts`, `lib/rail.ts`, `app/(app)/openings/page.tsx`,
  `app/(app)/openings/new/page.tsx`, `components/OpeningForm.tsx`, `components/AuditEvent.tsx` (`RequestOpening`)
- Test: `apps/frontend/src/lib/__tests__/roles.test.ts`, `rail.test.ts`, `components/__tests__/Openings.test.ts`,
  `Audit.test.ts` (modify)

**Interfaces:**
- Consumes: Task 8's endpoints and refusals.
- Produces: `mayRequestFor(roles: readonly string[], space: Space | null): boolean`: the auditor role, or
  `space?.caller_role === "developer"`.

- [ ] **Step 1: Write the tests**: "a developer sees Request opening on a sealed line of their space, and not the
  admin"; "a developer's rail has Openings, with My requests alone on its page"; "a developer's request form offers
  their line's space and airlock, never every space"; "an auditor's form still offers every space".
- [ ] **Step 2: Run.** `npm test -w apps/frontend` → FAIL.
- [ ] **Step 3: Implement.** The Openings row shows for a developer (`Viewer.developer`); the page's **My requests**
  shows for a requester or a developer, **History** and the record for the openings' readers alone; the new request's
  description gains "A developer asks for the lines of one of their spaces."
- [ ] **Step 4: Run** `npm run lint && npm run format && npm test && npm run build` → PASS.
- [ ] **Step 5: Commit.** `feat(frontend): a space's developers request openings for it and follow their own`

### Task 11: The chart, in its own merge request *(mechanical: Sonnet 5.5)*

**After:** Task 5, Task 6

Work in the chart's clone, `../charts/aisolate`, on a branch `feat/audit-text` off its `origin/main`. Read its
`CONTRIBUTING.md` first.

**Files (chart repository):**
- Modify: `chart/values.yaml` (`platform.audit.text: sealed`, its `## @param` line saying both values, that it is
  install-wide, that headless lines are clear whatever it says, and that anything else is refused),
  `chart/templates/platform/backend/deployment.yaml` (`AISOLATE_AUDIT_TEXT`; `fail` unless `sealed` or `clear`),
  `chart/templates/platform/controller/_settings.tpl` (`audit.text`), `chart/templates/NOTES.txt` (decision 5's
  sentence on a `clear` install), `chart/values.schema.json` and the README's parameters as the chart generates them
- Test: a values file with `text: clear` beside the existing ones under `tests/chart/values/`, its expected render,
  and the refusal of `plain` where the chart tests its other refusals; `tests/chart/regenerate.sh`

- [ ] **Step 1: Make the changes; regenerate the expected renders.**
- [ ] **Step 2: Run** `tests/chart/test.sh` and the parameter and invariant checks beside it → PASS.
- [ ] **Step 3: Commit.** `feat: platform.audit.text declares a development install that keeps audit text in clear`

### Task 12: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10

**Files:**
- Modify: `docs/audit.md`, `docs/security.md`, `docs/api.md`, `docs/concepts.md`, `docs/configuration.md`,
  `docs/install.md`, `docs/develop.md`, `docs/verification.md`, `taxonomy/audit/README.md`; the SDK's documentation
  comments where `Result` is described (`docs/python-artifact.md` if it lists the result's fields)

- [ ] **Step 1: Write each page from the code as built**, not from this plan.

| Page | What it says |
|---|---|
| `docs/audit.md` | A section **A development install**: `platform.audit.text: clear`, what its lines hold and who reads them, the notice, the key directory and openings unused, what a switch does to lines already written or buffered (decision 4), headless always clear. **Openings**: a developer requests for their own space alone and reads their own requests and their events. "Reading it": the developer's row. The line's tool entry: `rules` and `obligations_hash`. "requests nothing yet" goes |
| `docs/security.md` | The audit trail's field table gains `rules` and `obligations_hash`, and `text` says `clear` on a development install. The layers: a development install seals nothing. Residual risks: a development install keeps every question in clear for its readers; the fingerprint hashes values a reader may guess among few candidates (a bound identity value), so it tells no more than they could test; the version's code writes the result it returns, its rules and fingerprint included |
| `docs/api.md` | `GET /v1/audit/text`; the openings table's who-may for developers and decision 7's and 8's refusals; the tool entry's two fields; the MCP tool result's `obligations_hash` |
| `docs/concepts.md` | The roles' table: a developer requests openings for their spaces and reads their own requests |
| `docs/configuration.md` | `AISOLATE_AUDIT_TEXT` for the backend and the airlock pods, the controller's `audit.text`, decision 1's values |
| `docs/install.md` | `platform.audit.text`, never on an install that answers real people; the notice; how a change reaches the pods (check against the controller's code when it renders an airlock again) |
| `docs/develop.md` | A developer no longer reads the text of exchanges in their space; for their own tests the chat endpoint streams the tool calls, the evidence and the answer; for another person's exchange they request an opening for their space; `Result`'s fingerprint, and that a result a tool builds itself carries none |
| `docs/verification.md` | Two lines with the same fingerprint for a call read the data under the same restrictions; the rules each call matched |
| `taxonomy/audit/README.md` | The taxonomy does not change; a development install's report has the Question and Answer facts of every line |

- [ ] **Step 2: Check every sentence against the code.** `grep -rn -i "requests nothing yet\|plan G\|developer requests nothing" docs/ taxonomy/ apps/ libs/`
  finds nothing; every link resolves.
- [ ] **Step 3: Commit.** `docs: audit: the development install, developers' requests and the fingerprint`

### Task 13: The end-to-end script

**Touches a guarantee:** it proves on a running install that nothing is stored in clear and that text is served only
within a live opening.

**After:** Task 5, Task 8

**Files:**
- Create: `scripts/e2e-audit.sh`; Modify: `CONTRIBUTING.md` (one paragraph beside the other scripts')

- [ ] **Step 1: Write `scripts/e2e-audit.sh`** as `e2e-conversations.sh` is written: its header (a warning that it
  changes the install; what each step asserts; the install it needs: `headless: false`,
  `platform.audit.openings.hours: 1`, `approvals: 2`, a model that answers; that a run lasts a little over an hour),
  its options (`--api-host`, `--airlock-host`, `--connect-to`, `--context`, `--namespace`, `--space`, `--airlock`,
  `--version`, `--person`, `--auditor`, `--approver`, `--developer`, `--users-client`, `--operators-client`), the
  passwords from `E2E_PERSON_PASSWORD`, `E2E_AUDITOR_PASSWORD`, `E2E_APPROVER_PASSWORD`, `E2E_DEVELOPER_PASSWORD`, a
  marker made for the run in the question, one `PASS`/`FAIL` line a step, the first `FAIL` printing the step's output
  and exiting 1. The steps:
  1. `GET /v1/audit/text` is `sealed`.
  2. The person asks; their line (the version's newest whose `user` is theirs, after the ask began) is `sealed` with a
     `key_id` and no `question`; the database, copied and searched as `e2e-conversations.sh` step 6 does, and the
     version's airlock pods' stdout hold no marker.
  3. The auditor requests an opening of that key over today for the airlock; the approver approves it.
  4. Read within it, the line's `opened.question` holds the marker; its record holds `requested`, `approved`,
     `key_unwrapped`, `read`; `/v1/audit/openings/verify` is ok.
  5. The developer requests for the space; the approver approves; the developer reads the marker; their `view=mine`
     holds that request and `view=all` is 403.
  6. The auditor closes theirs; a read within it is 409 `the opening is closed` and its answer holds no marker.
  7. The developer's opening is waited for until its `expires_at` plus 90 seconds: it is `expired`, a read is 409
     `the opening is expired` without the marker, and its record holds `expired`.
- [ ] **Step 2: `shellcheck scripts/e2e-audit.sh`** → clean.
- [ ] **Step 3: Commit.** `test: the audit's end-to-end path: sealed, opened, closed, expired`

### Task 14: The version, the suites, the merge requests and the end-to-end path

**After:** Task 1, Task 2, Task 3, Task 4, Task 5, Task 6, Task 7, Task 8, Task 9, Task 10, Task 11, Task 12, Task 13

- [ ] **Step 1: Bring `origin/main` in.** `git fetch && git merge origin/main`; take the fields of any plan merged
  meanwhile (decision 17). Set `version=` in `gradle.properties` to the next patch above `origin/main`'s. Commit
  `chore: bump the version to <n>`.
- [ ] **Step 2: Run every suite.** `./gradlew spotlessCheck check` (Docker up, uv on the PATH) and
  `npm run lint && npm run format && npm test && npm run build` → PASS. Keep the summary lines for the merge request.
- [ ] **Step 3: Check the text.** `git log origin/main..HEAD` and `git diff origin/main` hold no customer name and no
  forbidden word; every commit is signed off.
- [ ] **Step 4: See it in the AIsolate UI.** The compose stack, the backend with `AISOLATE_AUDIT_TEXT=clear`, the
  frontend: the notice on the Dashboard, Audit and Openings pages; then `sealed`: none. `jasmine` on a sealed line of
  her space: **Request opening**, the form without every space, **My requests**. Screenshot each for the merge request.
- [ ] **Step 5: Open the two merge requests.** First look at the open ones and the running pipelines
  (`glab mr list -R aisolate/aisolate`): one live pipeline in the repository, merge requests merged one at a time in
  ascending order. Push `feat/audit-rest` and open its merge request from this clone; push the chart's branch and open
  its merge request from the chart's clone. Either order merges: every setting defaults to `sealed`. The description
  names the guarantees it touches (what is stored in clear, authorization, the audit trail's record), decisions 1, 4,
  6, 7, 8, 10 and 12, the chart's merge request by its full URL, and decision 16's block for the next release's notes.
- [ ] **Step 6: Run the end-to-end path** against the install agreed at approval, built from this branch and the
  chart's: `scripts/e2e-audit.sh …` → seven `PASS` lines. Paste them into the merge request.
- [ ] **Step 7: Wait** for the pipeline, fix what fails, and for Federico Cavalieri to ask for the merge.
- [ ] **Step 8: Close.** Add a section "As built" to this plan. `cm progress` ticks each task; link the plan to its
  merge request (`cm progress plan link --mr <url>`). End with `cm handoff done --outcome "…"`, naming both merge
  requests' full URLs and that the audit text sealing design is fully built and documented.

---

## Self-review

- **Coverage of the spec.** §5.5: Tasks 1 to 4, 9 (the UI), 12. §8.1, the developer's row: Tasks 8, 10. §8.2, a
  developer's request names one of their spaces: Task 8. §8.5, a developer reads the events of their own requests:
  Task 8. §10: Tasks 5, 6, 7 (the setting and its effect), 9 (the notice), 11 (the chart), 12 (headless, documented).
  §11, "a sealing install never writes a clear line": Tasks 5, 6, 7. §13: sealing, key service, key directory,
  openings and the record were plans A to C's; the developer's access, Task 8; conformance, Tasks 6 and 7
  (`text-mode.json`) and 5 (the table); the fingerprint's vectors, Tasks 1 and 2; end to end, Tasks 13 and 14. §14,
  `platform.audit.text`: Tasks 5, 6, 11. §15: Task 12 (the pages plans B and C left: `develop.md`, the development
  install in `audit.md`, `install.md` and `configuration.md`, the developers' rows), decision 16 (the release notes).
- **Types.** `AuditText` (Task 5) is consumed by Task 6, its sentence by Task 7; `ObligationsHash.of` (Task 1) by
  Task 2's vectors; `AuditEvent.Tool` (Task 3) by Task 4's wire order and Task 9's fields;
  `Access.OWN_OPENINGS_READER`, `requestsFor`, `newestUnderKey(keyId, space, airlock)` (Task 8) by Task 10's behaviour
  and Task 13's steps. Each is named once and used under that name.
- **Settled at approval (2026-12-04):** decisions 4 and 6 as written, and subagent-driven execution. Still open:
  the install of decision 15, asked when Task 14 reaches it.

## As built

What execution settled or changed against the tasks above. The merge request's description holds every ruling with
its cost, and every item left for later.

**Beyond the tasks, found by a review of this work or by the merge with main**

- **A byte value in the fingerprint is its lower-case hex**, in both runtimes: Java wrote a `byte[]` bound value as
  `[B@<identity hash>`, a new fingerprint on every call, and Python as `b'…'`. A float is written whatever rounding the
  thread's decimal context holds. The conformance README lists both among the values no JSON case carries, and both
  runtimes pin them; a shared `lone-surrogate` case pins the replacement `?` in both runners.
- **"A sealing install never writes a clear line" holds once every airlock pod runs with `sealed`.** Pods started
  while an install was `clear` write clear lines to their stdout and buffer until the controller renders them again,
  and the backend refuses those lines (Review Focus 2's window). `docs/audit.md`, `security.md` and `install.md` say so,
  and that clear lines already stored stay readable until the spaces are deleted.
- **Pages outside Task 12's table promised sealed text with a backend** (`compliance.md`, `observability.md`, older
  sentences of `security.md`, `configuration.md`, `api.md`, `verification.md`): each is qualified for a development
  install.
- **The chart refuses a bad `platform.audit.text` in the controller's settings**, which render headless too, so a
  headless install refuses it as well; render invariants pin `clear` end to end in place of a third golden.
- **The shared `Banner`** (`libs/ui`) gained a warning kind for the notice.
- **`scripts/e2e-audit.sh`** requires its stdout search to find the line before it trusts "no marker" (`--no-stdout`
  for an install with `platform.audit.stdout: false`), fails when a searched pod restarted, checks the line's hash
  before using it, and polls three minutes for the `expired` event, which the minute job writes.
- **A race in `ChatStreamingIntegrationTest`**: the test read the audit capture at the `done` frame, before the
  line's `finally` wrote it; it now drains the stream first.

**Decisions as they ended**

- Decision 6: as written. An auditor who develops a space and names it requests as an auditor (tested); the admin
  requests nothing, even when a space's list names them.
- Decision 8: a developer's own opening shows the person's `subject`, as an auditor's does. A developer taken off
  every space's list loses both `OWN_OPENINGS_READER` and `OPENING_REQUESTER`: they no longer read their requests'
  record nor close an approved opening, and read no line either.
- Decision 12, in the AIsolate UI: the event page's **Rules** row lists `<tool>: none` for `[]` and nothing for a failed
  call; **Obligations hashes** lists non-empty fingerprints only, as **Rows hashes** does.
- Decision 15: the end-to-end path ran on a disposable local kind cluster (Federico Cavalieri, 2026-12-04), built from
  this branch's images and the chart's branch, with the chart's Keycloak demo cast and a stub model, removed after the
  run. Its results are in the merge request.
- Decision 17: main's conversation history merged into this branch; it does not touch the audit line, so this branch's
  `rules`, `obligations_hash` and text mode stand as they were.
