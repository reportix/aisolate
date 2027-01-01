# Conformance

The guard for running AIsolate in two languages: the Java runtimes (`apps/airlock`, `apps/tool-server`) and the
Python ones (`apps/airlock-python`, `apps/tool-server-python`) must behave identically wherever security or the
audit trail is concerned. The behaviour is written down once, as data, in `cases/`; each runtime has a thin runner
that feeds the same files to its own code. Neither image ships unless both runners pass in `./gradlew build`.

The expected values were produced by running the Java classes named below on the case inputs, so the Java runtime
is the reference. A case that fails for one runtime is a divergence to fix, never a case to edit for one side.

## Layout

| Directory | What it pins | Java code | Java runner | Python runner |
|---|---|---|---|---|
| `cases/admission/airlock.json` | Gate 2 and gate 5's admission: roles × callers × clients × claims, then a draft's testers; the door's, with the tool callers in the place of the callers; the lending entry's, with the lending in the place of every caller list | `Principal.admissionFailure`, `Principal.toolCallerAdmissionFailure`, `Principal.lendingAdmissionFailure` | `libs/identity` `AdmissionConformanceTest` | `libs/runtime-python/tests/test_admission.py` (the shared `Principal.admission_failure`, `Principal.tool_caller_admission_failure`, `Principal.lending_admission_failure`) and `apps/tool-server-python/tests/conformance/test_admission.py` |
| `cases/admission/token.json` | Gates 1 and 4: signature, issuer, audience, time | `libs/identity` `SecurityConfig` (Spring Boot resource-server defaults) | `apps/airlock` `TokenConformanceTest`, `apps/tool-server` `TokenConformanceTest`; the backend's check of a person's token: `apps/backend` `UserTokenConformanceTest` | `tests/conformance/test_token.py` in both Python apps |
| `cases/admission/tool-server.json` | Gate 5 before any query: the `_meta` pin, admission (the door's for a call marked as relayed from it), the tool list; the silent empty result and its metric | `GovernedQueryService.call`, `PolicySource`, `GovernedToolsConfig` | `apps/tool-server` `ToolServerAdmissionConformanceTest` | `apps/tool-server-python/tests/conformance/test_tool_admission.py` |
| `cases/rules/compensation.json`, `cases/rules/vitals.json` | Rule evaluation, the compiled statement, the result JSON and its rows | `RulesEvaluator`, `ToolArgs`, `SqlCompiler`, `GovernedQueryService.Bound`, `ObligationsHash`, `Result` | `apps/tool-server` `RulesConformanceTest` | `apps/tool-server-python/tests/conformance/test_rules.py` |
| `cases/rules/obligations-hash.json` | The fingerprint of the restrictions a governed query applied: its canonical text and its SHA-256 | `ObligationsHash` | `apps/tool-server` `ObligationsHashConformanceTest` | `apps/tool-server-python/tests/conformance/test_obligations_hash.py` |
| `cases/rules/rule-set-load.json` | Which rule-set files load, and the exact refusal | `RuleSet.parse`, `Rule`, `RowFilter` | `libs/config` `RuleSetConformanceTest` | `apps/tool-server-python/tests/conformance/test_rule_set_load.py` |
| `cases/sql-safety/compensation.json` | The model's arguments: shaping, validation, the exact statement and parameters, the exact tool errors | `sdk.Arguments`, `ToolArgs`, `SqlCompiler` | `apps/tool-server` `SqlSafetyConformanceTest` | `apps/tool-server-python/tests/conformance/test_sql_safety.py` |
| `cases/errors/data-source.json` | A tool call whose read fails: its error (`login_refused`, `unreachable`, `failed`) from the exception's causes, the model's sentence, `_meta` for the airlock | `ToolError`, `GovernedToolsConfig` | `apps/tool-server` `DataSourceErrorConformanceTest` | `apps/tool-server-python/tests/conformance/test_data_source_errors.py` |
| `cases/errors/failure-log.json` | A tool call that fails other than on its arguments, on a real Postgres or in the plugin's code, as the tool server pod logs and traces it: the tool, its data source, the error, the SQLSTATEs, each exception's type with its frames, never a message; the span's status and `error.type` | `GovernedToolsConfig`, `ToolError.sqlStates`, `FailureTrace`, `NotAResultException`, `TracingConfig` | `apps/tool-server` `ToolFailureLogConformanceTest` (beside `GovernedToolsConfig`, whose tools it calls) | `apps/tool-server-python/tests/conformance/test_failure_log.py` |
| `cases/audit/` | An airlock's audit line (`audit-event.schema.json` and its examples), of each kind (an exchange, a refusal at the chat or at the door, a call the door relayed, a connector's call and refusal): shape and order of a clear and of a sealed line, outcome, `rows_hash`, what the grounding keeps | `AuditEvent`, `ToolCallLine`, `ConnectorCallLine`, `AuditLog`, `AuditSeal`, `ExchangeAudit`, `Answers`, `RowsHash.of` | `apps/airlock` `AuditConformanceTest` | `apps/airlock-python/tests/conformance/test_audit.py`, which validates a connector's examples against the schema and its key order and writes none, as its pod serves no connector |
| `cases/audit/gateway-line.schema.json` | A gateway's two lines, `gateway_request` and `gateway_answer`: their fields and key order, the stored line's sealed part and the stdout copy's digest of it | `GatewayLine`, `AuditLog`, `AuditSeal.digested` | `apps/airlock` `GatewayLineConformanceTest`, which validates the lines the airlock writes, stored and printed, sealed and a development install's in clear | `apps/airlock-python/tests/conformance/test_sealing.py`, which validates the sealed lines of `sealing.json`'s gateway cases against it; the Python airlock writes no gateway line, as its pod refuses a gateway |
| `cases/audit/sealing.json` | An audit line's text sealed with the asker's key: the sealed line byte for byte from given randomness, each runtime's wrap of the line key, what does not open | `AuditSeal`, `SealingKey` | `apps/airlock` `SealingConformanceTest` (also checks that each case's tool entries, in `line` and in `expect.line`, hold the schema's keys in order, and validates each case's sealed line, `wrapped_keys.java` put back, against its event's schema as the Python runner does) | `apps/airlock-python/tests/conformance/test_sealing.py` (also validates each case's sealed line, `wrapped_keys.python` put back, against its event's schema: `audit-event.schema.json` for `exchange`, `refusal` and `tool_call`, `gateway-line.schema.json` for `gateway_request` and `gateway_answer`; and checks each case's tool entries as the Java runner does) |
| `cases/audit/keys.json` | The asker's audit key as a pod asks the backend for it: the request (method, path derived from the ingest URL, token, body), and which answers are a key and which are refused, with the refusal's message | `AuditKeys` | `apps/airlock` `AuditKeysTest` | `apps/airlock-python/tests/test_audit_keys.py` |
| `cases/audit/openai.json` | The line of a request in OpenAI's format: `format` and `caller_system_text` readable after `client`, written only when set, so a line of the chat endpoint keeps its bytes; neither sealed nor bound to a sealed part | `AuditEvent`, `RequestFormat`, `ExchangeAudit`, `AirlockAdmissionService`, `AuditLog`, `AuditSeal` | `apps/airlock` `AuditConformanceTest` | `apps/airlock-python/tests/conformance/test_audit.py` |
| `cases/audit/text-mode.json` | Whether a pod seals its audit lines' text, by its ingest and the install's `platform.audit.text` (`AISOLATE_AUDIT_TEXT`): the lines' `text`, whether the pod asks for the asker's key, where a known question is in clear among stdout, the buffer and the ingest; the start refused for any other value, with its sentence | `AuditText`, `AuditLog`, `ChatConfig`, `GatewayAdmission` | `apps/airlock` `AuditTextConformanceTest`; `GatewayAuditTextConformanceTest` runs every case on a gateway's pod | `apps/airlock-python/tests/conformance/test_audit_text.py`; no gateway case, as the Python pod refuses a gateway |
| `cases/grounding/` | The golden set | see Grounding below | `apps/airlock` `GoldenSetTest` | `apps/airlock-python/tests/conformance/test_grounding.py` |
| `cases/prompts/airlock.json` | The sentences the model and the browser read byte for byte: the platform preamble, the answer format (instruction, schema, in-format turn, retry), the nudges, `I don't know`, the three error sentences | `ChatExchange`, `AnswerFormat`, `ChatEvent.Error` | `apps/airlock` `PromptsConformanceTest` | the Python airlock reads its prompts from this file; `apps/airlock-python/tests/conformance/test_prompts.py` |
| `cases/delivery/fetch.json` | A pod's start: the code fetched from the backend, its sha256 checked; a mismatch or a refused fetch fails the start | `libs/plugins` `CodeFetch` | `libs/plugins` `CodeFetchConformanceTest` | `libs/runtime-python/tests/conformance/test_fetch.py` |
| `cases/llm/catalog.json` | The LLMs and data sources an airlock sees over the three levels, its main LLM, and the loader's refusals | `Configuration.llmsOf`, `mainLlmOf`, `dataSourcesOf`, `ConfigurationLoader` | `libs/config` `LlmCatalogConformanceTest` | `libs/runtime-python/tests/conformance/test_llm_catalog.py` |
| `cases/llm/errors.json` | The airlock pod's LLM catalog from env and its start check; `llm(id)`, `embed`, `chat`: the requests, and the plain errors for an unknown id, a model that cannot embed or chat, or refused credentials or access | `apps/airlock` env catalog reader, `Llm`, `LlmException` | `apps/airlock` `LlmErrorsConformanceTest` | `apps/airlock-python/tests/conformance/test_llm_errors.py` |
| `cases/llm/bedrock.json` | The Region, residency and admission rules | `BedrockModels` | `libs/config` `BedrockModelsConformanceTest` | `libs/runtime-python/tests/conformance/test_bedrock.py` (regions only: Python needs no residency); the AIsolate UI: `apps/frontend/src/lib/__tests__/bedrock.test.ts` (regions and residency) |
| `cases/llm/converse.json` | The Converse request a `bedrock` model is sent, path and whole body, and what is read of its answer: text, tool calls, tokens | `BedrockLlm`, `BedrockChat` (Spring AI's `BedrockProxyChatModel`) | `apps/airlock` `ConverseConformanceTest` | `apps/airlock-python/tests/conformance/test_converse.py` |
| `cases/conversations/setting.json` | Whether an airlock keeps conversations: its Airlock's `spec.conversations.keep`, off unless said, and the loader's refusals of `retentionDays` below 1 and of any other field | `AirlockDocument.keepsConversations`, `ConfigurationLoader` | `libs/config` `ConversationsSettingConformanceTest` | `libs/runtime-python/tests/conformance/test_conversations_setting.py` |
| `cases/conversations/request.json` | The chat request's `conversation`: the ids taken, the values refused before admission (400, no audit line, no model call) and the field the refusal names, and the audit line's `conversation`, `null` when none was named | `ChatController.ChatRequest`, `GlobalExceptionHandler`, `AirlockAdmissionService`, `ExchangeAudit` | `apps/airlock` `ConversationRequestConformanceTest` | `apps/airlock-python/tests/conformance/test_conversations.py` |
| `cases/conversations/pod.json` | Where a pod keeps a person's conversation (C6): none, its own memory, or the backend; the open and the append it sends the backend (C2, C4), what it reads of the open's answer and the answer document it sends within the open's limit (H2, H3), when it tries again, the conversation a handler is handed, the counters and the log lines (C7) | `ConversationsFactory`, `BackendConversations`, `InProcessConversations` | `apps/airlock` `ConversationsPodConformanceTest` | `apps/airlock-python/tests/conformance/test_conversations.py` |
| `cases/conversations/history.json` | A person's history on the version's pod (H4): its checks in their order and the status of each, the history request it sends the backend (H5), what it relays of the answer (H6), `no-store` on every answer, the log line of a 503; no handler, no audit line, no model | `ConversationHistoryController`, `AirlockAdmissionService.admitToHistory`, `BackendConversations.history`, `GlobalExceptionHandler` | `apps/airlock` `ConversationHistoryConformanceTest` | `apps/airlock-python/tests/conformance/test_conversations.py` |
| `cases/documents/borrowed-tools.json` | A version's tools of its own code and those other airlocks lend it (`<airlock>/<tool>` in `spec.tools`), as the loader reads them, and the loader's refusals of a name it cannot take | `ConfigurationLoader`, `BorrowedTool`, `AirlockVersionDocument.ownTools`, `AirlockVersionDocument.borrowedTools`, `Names.SLUG` | `libs/config` `BorrowedToolsConformanceTest` | `libs/runtime-python/tests/conformance/test_borrowed_tools.py` |
| `cases/documents/connector.json` | Whether an `AirlockVersion` is a connector, the tool server of its airlock it names and the tools it offers, and the loader's refusals of a connector it cannot take | `ConfigurationLoader`, `AirlockVersionDocument.Connector`, `ConnectorRules.connectorProblems` | `libs/config` `ConnectorConformanceTest` | `libs/runtime-python/tests/conformance/test_connector.py` |
| `cases/documents/draft.json` | Whether an `AirlockVersion` is a draft and who its testers are, and the loader's refusals of a draft it cannot take | `ConfigurationLoader`, `AirlockVersionDocument.Spec.draftTesters`, `Names.emailProblems` | `libs/config` `DraftConformanceTest` | `libs/runtime-python/tests/conformance/test_draft.py` |
| `cases/documents/gateway.json` | Whether an `AirlockVersion` is a gateway, the models it serves and the clients that may name the person, and the loader's refusals of a gateway it cannot take | `ConfigurationLoader`, `AirlockVersionDocument.Gateway`, `Names.LLM_ID_RULE`, `Names.clientProblems` | `libs/config` `GatewayConformanceTest` | `libs/runtime-python/tests/conformance/test_gateway.py` |
| `cases/documents/lending.json` | Which airlocks an airlock lends tools to, and which (`spec.lending`), as the loader reads the block, and the loader's refusals of a block it cannot take | `ConfigurationLoader`, `AirlockDocument.Lending`, `Names.SLUG_RULE`, `Names.VERSION_RULE`, `Names.problems` | `libs/config` `LendingConformanceTest` | `libs/runtime-python/tests/conformance/test_lending.py` |
| `cases/documents/tool-callers.json` | The OAuth clients that may call an airlock's tools (`spec.access.toolCallers`) as every pod reads them, and the loader's refusals of a list it cannot take | `ConfigurationLoader`, `Configuration.accessOf`, `Names.clientProblems` | `libs/config` `ToolCallersConformanceTest` | `libs/runtime-python/tests/conformance/test_tool_callers.py` |
| `cases/documents/tool-servers.json` | The outside tool servers an airlock defines (`spec.toolServers`), as the loader reads them, and the loader's refusals of an entry it cannot take, the address rule among them | `ConfigurationLoader`, `AirlockDocument.ToolServer`, `ConnectorRules.toolServerProblems`, `Names.DATA_SOURCE_ID_RULE` | `libs/config` `ToolServersConformanceTest` | `libs/runtime-python/tests/conformance/test_tool_servers.py` |
| `cases/door/door.json` | The door to a version's tools, as an MCP client meets it: the body it refuses before anything else, admission and its line, the methods it serves, the tool and the limit with their lines, the call it relays to the version's MCP server (the pin and the door's mark), what it answers and the `tool_call` line it writes, and a failed first listing | `DoorController`, `DoorRequest`, `DoorCalls`, `DoorLimit`, `DoorConfig`, `McpSyncToolClient.relay` | `apps/airlock` `DoorConformanceTest` | `apps/airlock-python/tests/conformance/test_door.py` |
| `cases/lending/lent-file.json` | What a chat version lends, as both of its pods read `lent.json`: the file the controller's or nothing, a secret's shape and hash, the one entry that holds it | `Lent.read`, `Lent.parse`, `Lent.holderOf`, `Lent.isSecret`, `Lent.sha256Hex` | `libs/config` `LentFileConformanceTest` | `libs/runtime-python/tests/conformance/test_lent_file.py` (the shared `lent.read`, `Lent.holder_of`) |
| `cases/lending/borrowed-file.json` | What a chat version's airlock borrows, as its pod reads `borrowed.json` at each exchange: the file the controller's or nothing, each lending version's kind, an airlock or a connector, each lending's address derived from its own fields, its secret, its tools | `Borrowed.read`, `Borrowed.parse`, `Borrowed.address`, `Borrowed.AIRLOCK`, `Borrowed.CONNECTOR`, `Lent.isSecret`, `Names.SLUG`, `Names.VERSION_LABEL` | `libs/config` `BorrowedFileConformanceTest` | `libs/runtime-python/tests/conformance/test_borrowed_file.py` (the shared `borrowed.read`) |
| `cases/lending/entry.json` | The lending entry, as a borrowing airlock's pod meets it: the 404 before the token, the stated version, the door's own body checks, the person by the lending form of gate 2, the tool and the limit with their lines, the call relayed with the borrower's mark, what it answers and the line it writes, a lending withdrawn or made anew between two requests, the trace a proven pod brings, the very requests a borrowing pod sends (`lending/borrowing.json`) | `LendingController`, `LendingGate`, `LendingPort`, `AirlockAdmissionService.admitLentCall`, `DoorCalls`, `DoorConfig.Doors.lent`, `McpSyncToolClient.relayLent` | `apps/airlock` `LendingEntryConformanceTest` | `apps/airlock-python/tests/conformance/test_lending_entry.py` |
| `cases/lending/borrowing.json` | What a version's airlock does with the tools other airlocks lend it, as a person asking its chat meets it: which borrowed tools the model is offered, under which name and description, each unavailable one told before the model with its word, the request each lending entry receives (address, headers, body), what each answer of a list and a call comes to, the three calls, the tester check first, nothing kept between exchanges, the door and the exchange's budget, the stream and the line's `tools` and `unavailable`, and a connector's rows, read by its lender's kind | `ChatExchange`, `BorrowedToolCallback`, `HttpLenders`, `OutsideRows`, `AgentLoopService`, `ExchangeAudit` | `apps/airlock` `BorrowingConformanceTest` | `apps/airlock-python/tests/conformance/test_borrowing.py` |
| `cases/lending/outside-rows.json` | A connector's result as the asking pod reads it: the one form a connector writes rows (design section 5.6), `more` its `truncated`, anything else unreadable | `OutsideRows.read` | `apps/airlock` `OutsideRowsConformanceTest` | `apps/airlock-python/tests/conformance/test_outside_rows.py` (`evidence.outside_rows`) |
| `cases/lending/outside-passages.json` | A connector's passages as the asking pod reads them: the one form a connector writes passages (design sections 5.6 and 6.1), each passage text whatever it looks like, `more` its `truncated`, anything else unreadable | `OutsidePassages.read` | `apps/airlock` `OutsidePassagesConformanceTest` | `apps/airlock-python/tests/conformance/test_outside_passages.py` (`evidence.outside_passages`) |
| `cases/openai/request.json` | OpenAI's chat completion request on a chat version: the question, the earlier questions the caller carries, the system text it ignores and the stream it asks for, or the first fault's refusal in OpenAI's error object; the order of the checks | `CompletionRequest.parse`, `CompletionRefusal`, `QuestionRule`, `OpenConversation.carried` | `apps/airlock` `CompletionRequestConformanceTest` | `apps/airlock-python/tests/conformance/test_openai.py` |
| `cases/openai/answer.json` | An airlock's answer in OpenAI's format, byte for byte: the completion and a stream's last chunk, each with the usage and the chat endpoint's answer document, and the stream's content chunk; the error object of each refusal after the body, with its status; the 401 of a request without a usable token; the model list | `Completions`, `CompletionRefusal`, `SecurityConfig.unauthorized` | `apps/airlock` `CompletionsConformanceTest`; the `unauthorized` case `libs/identity` `OpenAiUnauthorizedConformanceTest` | `apps/airlock-python/tests/conformance/test_openai.py`, every case, `unauthorized` with the pod's own 401 (`app.unauthorized`) |

The test names are the ones to create; the class and module names are the builders' choice as long as the table is
kept true.

## How a runner finds the cases

- **Java**: a JUnit 5 `@ParameterizedTest` with `@MethodSource` reading
  `Path.of(System.getProperty("aisolate.conformance.dir"), "<dir>", "<file>.json")`: the root `build.gradle.kts`
  passes that property to every module's tests and declares `conformance/cases` as a test input, so a changed case
  reruns them (see `GoldenSetTest`, `PromptsConformanceTest`). Jackson with `USE_BIG_DECIMAL_FOR_FLOATS`, so
  `78000.00` stays exact; one `Arguments` per element of `cases`, named by its `id`.
- **Python**: `pytest.mark.parametrize` over the same files, found by walking up from `Path(__file__).resolve()` to
  the directory holding `conformance/cases`, read with `json.loads(text, parse_float=decimal.Decimal)`, `ids=` the
  case ids. Test functions follow `test_given_<state>_when_<action>_then_<outcome>` with `# Arrange`, `# Act`,
  `# Assert`.
- Every file is one JSON object: `description`, the shared inputs, and `cases`, each with an `id` (unique in its
  file), sometimes a `description`, its inputs and `expect`.

## Comparing

- **Numbers** compare as decimals: `78000`, `78000.00` and Postgres' `78000.000000000000` are equal. Strings,
  booleans and `null` compare exactly.
- **SQL** compares byte for byte: `sql_hash` (the first 12 hex digits of its sha256) is on every audit line, so the
  two runtimes must build the very same text for the same query.
- **Parameters** compare element by element, in order, numbers as decimals.
- **Rows** of a read compare in order (`ORDER BY` the row key, the asker's own row first). Rows of an aggregate
  compare as a multiset: an aggregate has no `ORDER BY`, and adding one would change its `sql_hash`.
- **`hidden` and `masked`** are sets; the files list them sorted.
- **Tool errors** compare exactly: `expect.error` is the text of the MCP tool result (`isError: true`), always
  `Invalid arguments: <message>`.

## admission/airlock.json

Shared inputs: `space.roles`; `airlocks.<id>.{roles, callers, clients, toolCallers}` (`clients` and `toolCallers`
absent: none). A case: `airlock`, `claims` (the validated token's claims), optionally `testers` (the version asked is
a draft and these are its testers; absent: it is no draft), optionally `door` or `lending` (`true`: judged by the
door's admission or by the lending form; neither: by the chat's; never both), `expect.admitted`, and when refused
`expect.reason` (`role` | `client` | `tester`).

The runner computes the allowed roles as the space's roles followed by the airlock's own, without duplicates
(`Configuration.accessOf`), the callers and clients as the airlock's, the testers as the case's (absent: `null` /
`None`, never an empty list, which is a draft nobody can ask), and calls its admission over a principal built
from `claims` with roles claim `realm_access.roles`. The rules it pins: a token without a string `email` whose `azp`
is one of the clients is admitted, roles and callers not consulted (client ids exact, `*` no wildcard). Any other
token needs one of its roles listed and its `azp` among the callers; an e-mail is not needed. The roles claim is a
list (its non-string entries ignored) or one string, read at that path only; a role is matched exactly,
case-sensitively and untrimmed, `*` among the roles is no wildcard; the `azp` is matched exactly, `*` among the
callers admits any present `azp`; no listed role refuses as `role`, a missing or non-string `azp` as `client`; the
role is checked first. A draft's testers are checked last, only for a token the airlock admits, so a tester the
airlock does not admit is refused `role` or `client` as anyone else is: the token's `email` must be a non-empty string
(an empty e-mail is no tester, whatever the list holds) that equals an entry once the letters `A` to `Z` of both are
lower-cased (Java `Emails.lower`, Python `admission.lower_ascii`), else the refusal is `tester`. Nothing else is folded
and nothing is trimmed, and neither runtime may use its language's own lower-casing or case-blind comparison
(`toLowerCase`, `str.lower()`, `equalsIgnoreCase`): their tables differ (Java 25 lower-cases 27 capitals of Unicode 16.0
that Python 3.13 leaves alone) and they fold letters that only look like a plain one into it (the Kelvin sign into `k`,
a dotless `ı` into `i`). The cases added for this hold their letters outside ASCII as JSON escapes (`\u212a` for the
Kelvin sign), so that no editor normalises one into the plain letter it must not be taken for; the dotless `ı`, which no
normalisation changes, is written as it is.
So every draft refuses a machine client and a token without an e-mail, and a draft with no testers admits nobody.

A case marked `"door": true` is judged by the door's admission instead (`Principal.toolCallerAdmissionFailure`,
Python `Principal.tool_caller_admission_failure`): the admission of a call to the airlock's tools through its door,
and the tool server's of a call its airlock pod relays from there. The runner passes the airlock's `toolCallers` in
the place of its `callers`, the rest as above. A token without a string `email` whose `azp` is one of the clients is
admitted only when that `azp` is one of the tool callers as well, else the refusal is `client`, roles not consulted.
Any other token needs one of its roles listed (`role`, checked first) and its `azp` among the tool callers, else
`client`. The tool callers are matched exactly and case-sensitively, `*` among them no wildcard: an agent is named
before it may call. A draft's testers are then checked as at the chat, so a draft's door
answers its testers alone: a machine client that is a tool caller is refused `tester`, one that is not `client`. A
case without `door` never reads `toolCallers`: a tool caller is no caller of the chat
(`tool-callers-open-no-chat`).
The Python tool server's runner judges every case of the chat, of the door and of the lending (below) through its own
`GovernedQueries.call` over the `Policy` it builds for the version: a `door` case with `"door": true` beside the pin in
`_meta`, the mark its airlock pod adds to a call it relays from the door, and a `lending` case with `"borrower"` beside
the pin naming a borrowing airlock, the mark the lending version's airlock pod adds to a call it relays from its lending
entry, over a lent file that lends the tool to that airlock, so that the token alone decides. How the tool server reads
those marks is `admission/tool-server.json`'s. That runner refuses the file when it collects a case marked both `door`
and `lending`, as `libs/runtime-python`'s does, rather than judge it by whichever mark it reads first.

A case marked `"lending": true` is judged by the lending form instead (`Principal.lendingAdmissionFailure`, Python
`Principal.lending_admission_failure`): the admission at the lending entry of the version an airlock lends from, and the
tool server's of a call that version's airlock pod relays from there, marked as lent. The runner passes the roles and
the clients as above and the case's testers, and neither the airlock's `callers` nor its `toolCallers`: the lending,
proved by its secret, stands in the place of every caller list. A token without a string `email` whose `azp` is one of
the clients is admitted, roles not consulted, whether or not it is a tool caller as well
(`lending-machine-client-listed`, `lending-machine-client-that-is-no-tool-caller`); a caller or a tool caller is no
machine client, and nor is a client the airlock does not list (`lending-caller-is-no-machine-client`,
`lending-tool-caller-is-no-machine-client`, `lending-machine-client-not-listed`), `*` among the clients no wildcard. Any
other token, one without an e-mail among them (`lending-token-without-an-email-holding-a-role`, as `email-not-needed` in
the other two forms), needs one of its roles listed, else `role`; its `azp` is not looked at, so a client on no list, a
caller, a tool caller and a token without one are judged alike, and the refusal is never `client`: `libs/identity`
`PrincipalTest` runs every case of the file through the lending form to hold that. A draft's testers are then checked as
at the chat.

The airlock's chat and door answer a refusal 403 (`application/problem+json`, detail `forbidden`) after
writing one `refusal` audit event with that reason; the tool server answers it with the empty result of
`admission/tool-server.json`; the lending entry answers a list it refuses with no tool, and a call it refuses with an
empty result after one `refusal` audit event.

## admission/token.json

Shared inputs: `issuer`, `audience`, `base_claims`. A case: `signed_by` (`issuer_key`, `other_key`, `none`,
`hs256_public`, or `null` for no `Authorization` header), `claims` merged over `base_claims` (a `null` value removes
the claim; `iat`, `exp`, `nbf` are seconds relative to now), or `raw` (the bearer value as is), and `expect`
(`"valid"` or `401`). The runner serves a JWKS holding the issuer key (kid `conformance`, RS256) as the issuer's
discovery and points the app's decoder at it. What is pinned: RS256 from the issuer's JWKS only, `iss` exactly the
configured issuer, `aud` (string or list) containing `aisolate`, `exp` and `nbf` with 60 seconds of clock skew. A
401 carries `WWW-Authenticate: Bearer resource_metadata="<public url>/.well-known/oauth-protected-resource"` and the
body `{"status":401,"title":"Unauthorized"}`. The backend checks a person's token on the conversation's open with the
same rules (`UserTokens`); its runner points that check at the JWKS and calls it with the bearer value (`null` for
no token): `"valid"` is the claims' `sub`, `401` the refusal `user token refused`. The 401's header and body are the
pods' answer, which that check does not give.

## admission/tool-server.json

Shared inputs: `served_revision`, `space.roles`, `policies` (airlock, version, own roles, callers, clients,
`tool_callers` (absent: none), tools, and `testers` when the version is a draft; two policies of one airlock are two
versions of it and carry the same roles, callers, clients and tool callers), `published_tools` (tool → the data
source of the plugin publishing it), `lent` (the pod's `lent.json`, written as an object). A case: optionally `lent`,
in the place of the shared one, `claims`, `meta` (the `_meta` of the `tools/call`: the pin, and for a call relayed
from the door its mark `door`, for one relayed from a lending entry its mark `borrower`; `null` for none), `tool`,
and `expect`: `admitted: true` (the call goes on to the rules), or `admitted: false` with the exact tool result JSON
(`result`) and the labels of the one increment of `aisolate.tool.queries` (`metric`, plus `tool`). Pinned: the
policy is found only when `airlock`, `version` and
`revision` are all JSON strings and the revision is the served one; a refused call is the empty result
(`entity` `""`, `rule_version` `""` without a policy, the served one with it, `obligations_hash` `""`), never an
error; the metric's airlock and version are the served policy's, `none` without one, so a caller cannot invent a
label; nothing is looked up or queried for a refused call; a draft's policy refuses whoever its testers do not
list, the airlock's machine client included, in the same way. A call whose `meta.door` is the JSON value `true`, the
mark the version's airlock pod adds to a call it relays from the door to the airlock's tools, is admitted by the
door's admission (`Principal.toolCallerAdmissionFailure`, see admission/airlock.json), the policy's `tool_callers` in
the place of its `callers`: a client among the callers and not the tool callers is refused a marked call, and so is a
machine client among the clients and not the tool callers (`door-machine-client-not-a-tool-caller`, refused
`client`), and a tool caller that is no caller a call without the mark.
The mark is `true` alone (Java `GovernedToolsConfig.readDoor`, Python `is True`): the string `"true"`, the number `1`
and `false` are no mark, and the call is judged as any other. The mark changes nothing else: the pin, the tool list,
a draft's testers, the empty result and the metric, whose labels name no mark, are those of any call.

`lent` is what the version this server serves lends, as the reader of `lending/lent-file.json` reads it: one file for
every policy here, as in a cluster a pod serves one version. A case's own `lent` takes its place, and the runner hands
the reader the object's text (Java `Lent.parse`, Python `lent.parse`), so a `lent` that is not the controller's lends
nothing, its intact entry included (`lending-file-not-the-controllers` keeps workforce-cost's entry whole and first, and
leaves the hash out of the entry after it). A call whose `meta.borrower` names the borrowing airlock, the mark the
lending version's airlock pod adds to a call it relays from its lending entry, is admitted by the lending form
(`Principal.lendingAdmissionFailure`, see admission/airlock.json): the policy's roles, its clients and a draft's
testers, neither its `callers` nor its `tool_callers` read, so a person is admitted through a client on no list
(`lending-admitted`) and refused through it without the mark (`lending-without-the-mark-is-judged-by-callers`). A
machine client is one the policy's `clients` name, and no other: a token without an e-mail through a caller or a tool
caller holds no role and is refused (`lending-caller-is-no-machine-client`, `lending-tool-caller-is-no-machine-client`).
The tool must be among the policy's `tools` and among those `lent` lends the airlock the mark names, the file read at
that call: a tool lent and not listed by the version, listed and not lent, lent to another airlock, or a mark naming an
airlock nothing is lent to is refused, and so is any call when `lent` lends nothing. Each runner counts the reads of
`lent`: at most one, and none for a call that does not carry the lending's mark alone or whose pin finds no policy, so a
call without the mark costs no read. The mark is a JSON string that is not empty (Java
`GovernedToolsConfig.readBorrower`, Python `PolicySource.borrower`): `true`, a number, an object, `""` and `null` are no
mark, and the call is judged as any other, by its callers, so a call carrying one is refused through a client on no list
(`lending-mark-true`, `-number`, `-object`, `-empty-string`, `-null`) and admitted through a caller
(`lending-mark-that-is-no-mark-is-a-question` for `true`, `lending-mark-number-is-a-question`,
`lending-mark-object-is-a-question`, `lending-mark-empty-string-is-a-question`, `lending-mark-null-is-a-question`).
White space is a string that is not empty: `" "` is a mark naming an airlock nothing is lent to, so its call is refused
through a caller all the same, the lending form never falling back to the callers
(`lending-mark-white-space-is-a-mark`). A call with both marks is admitted by neither form
(`lending-and-door-marks-together`, through a client that is a tool caller): no airlock pod sends both. The lending
changes nothing else either: the pin, a draft's testers, the empty result and the metric, whose labels name no mark, are
those of any call, and an admitted lent call goes on to the rules as a question does.

## rules/compensation.json, rules/vitals.json

Shared inputs, `fixture`:

- `entity`: what a tool plugin declares, as the manifest carries it: `name`, `from`, `row_key`, `subject` (defaults
  to the row key), `subject_name`, `period`, and `columns` in declaration order, each `name`, `expression`, `type`
  (`number` | `text`), and optionally `unit`, `unit_column`, `decimals`.
- `identity_attribute`: the plugin's name for the identity join's value. The asker's own rows are marked `self`
  only when it equals the entity's `subject` (`SqlCompiler.ownKey`).
- `rule_version`: what the served policy reports (the policy's revision).
- `table`: the Postgres table behind the entity (`name`, `columns` name → SQL type, `rows`), for the runner to
  create and seed.

`rule_sets`: rule-set files by a local name, in the same JSON the projects ship under `rules/`.

A case: `rule_set`, `principal` (`sub`, `email`, `roles`, and `attributes`: what the identity join yielded; the
runner adds `sub` and `email` to the attributes, as the token does), `query` (`action` `read` | `aggregate`, and
`args`: the raw arguments of the standard tools, `filters`/`limit` for a read, `function`/`column`/`group_by`/
`filters` for an aggregate), and `expect`, one of:

- `{"error": "Invalid arguments: …"}`: a tool error.
- `{"obligations": null, "result": {…}}`: denied: the empty result, no SQL runs.
- `{"obligations": {…}, "sql": "…", "params": […], "sql_hash": "…", "result": {…}}`: `obligations` as
  `all_rows`, `rows` (`column`, `value`), `hidden`, `masked`, `min_group_size`, `matched_rules` (in rule-set order);
  `result` the tool result JSON before `data_source` (`entity`, `row_count`, `columns`, `rows`, `rule_version`,
  `rules`, `sql_hash`, `labels`, `obligations_hash`). `obligations_hash` is the fingerprint of `obligations` under
  the fixture's `rule_version` (`rules/obligations-hash.json`); a denied query's empty result carries `""`.

The order is the Java one and part of the contract: the SDK shapes the raw arguments inside the tool first (an
unknown `op` or `function` is an error even for a denied user), then the rules are evaluated (a denied user gets the
empty result even for a filter on a hidden column), then the arguments are checked against the columns the user may
see, then the statement is built. A runner without a database checks `error`, `obligations`, `sql`, `params` and
the result's `columns`, `rules`, `labels` and `obligations_hash`; with Postgres (Testcontainers, `postgres:17`) it
also runs `sql` with `params` on the seeded table and compares `rows`.

## rules/obligations-hash.json

A case: `rule_version`, `obligations` as the rules cases write them (`all_rows`, `rows` of `column` and `value`,
`hidden`, `masked`, `min_group_size`, `matched_rules`), and `expect`: `canonical`, the exact text hashed, and
`obligations_hash`. The runner builds the obligations from the case, a number with a fraction read as a decimal and
one without as a whole number, and checks both. Unlike the other files, the texts were written by hand from the rule
below and each hash taken of its text with `sha256sum`, so the file holds the Java code to the rule, not to itself.

The rule: `obligations_hash` is the lower-case hex SHA-256 of the UTF-8 bytes of the canonical text of
`{"all_rows", "hidden", "masked", "min_group_size", "rows", "rule_version"}`, keys in that (sorted) order, written
compact:

- `rows`: the bound predicates `{"column", "value"}` (keys in that order), each once, ordered by the UTF-8 bytes of
  their own canonical text; `[]` when `all_rows` is true, since a rule granting every row makes them moot;
- `hidden` and `masked`: sorted, by their UTF-8 bytes too; `min_group_size`: a whole number or `null`;
  `rule_version`: the policy's revision;
- a value: a string as a JSON string; a boolean; a whole number as its digits; a decimal as a JSON number in plain
  notation with its fraction's trailing zeros removed (`2.50` → `2.5`, `100.00` → `100`); any other type (a UUID, a
  date) as its text. The matched rules' names are not in it: the result's `rules` carries them;
- non-ASCII characters unescaped, control characters as `audit/rows-hash.json` writes them (`\u001F`).

Values no case can carry, since a case's number reads as a decimal or a whole number and JSON has no NaN, are
written as `ObligationsHash` writes them, and the Python runtime writes them the same way:

- a float (Java `Double` and `Float`, Python `float`): a JSON number, its shortest round-trip text in plain notation
  without its fraction's trailing zeros (`2.0` → `2`, `1e20` → `100000000000000000000`, `1e-7` → `0.0000001`, `-0.0`
  → `0`). That is Java's `Double.toString`, which, where the shortest text is one digit, takes the closest two
  instead: 2^-1074 is `4.9E-324`, where Python's `repr` says `5e-324`;
- NaN, infinity and minus infinity: the JSON strings `"NaN"`, `"Infinity"` and `"-Infinity"`, the Java text of a
  `Double` or a `Float` that is not finite; a Python `Decimal` NaN or infinity likewise, which a `BigDecimal` cannot
  be;
- bytes (Java `byte[]`, Python `bytes`, as a driver reads a `bytea` column): the JSON string of their lower-case hex,
  two digits a byte (`00ff10ab`), since Java's `toString` of an array is its identity, which changes from call to call,
  and Python's `str` is `b'...'`;
- any other type (a UUID, a date, a timestamp): the JSON string of its text, Java's `toString`, Python's `str`.

Not guaranteed the same text in both runtimes: a float32 value (a Java `Float`, as a driver reads a `real` column,
writes `0.1` where Python, which reads the column as a double, writes `0.10000000149011612`) and a timestamp (a Java
`Timestamp` writes `2024-01-31 10:00:00.0`, a `LocalDateTime` `2024-01-31T10:00`, Python's `datetime`
`2024-01-31 10:00:00`). A UUID and a date are written alike.

So two people whose calls applied the same restrictions get the same fingerprint, whatever the rules' order or names,
and two whose row filter bound different values do not: a filter binding the asker's own identity gives each person a
fingerprint of their own, which is intended. Pinned: a decimal's scale (`decimal-2-50`, `decimal-2-5` and
`decimal-2-500` share one hash), plain notation (`whole-decimal`), byte order (`astral-after-bmp`: U+FFFF before
U+1F600, where Java's `String.compareTo`, which orders UTF-16 units, puts U+1F600 first; Python's string order is
the byte order), a predicate two rules grant counted once (`repeated-predicate`), a boolean told from a whole number
(`boolean-value`: `true` and `1` are two texts, though Python's `True == 1` and a set of the two holds one), that the
rules' names are not hashed (`reordered`), that the order the obligations come in does not count
(`unsorted-columns-and-predicates`), and a lone surrogate, which a token's JSON may escape (`lone-surrogate`: the
canonical text holds it as it is, and the hash is taken of the text with `?` in its place, what both runtimes' UTF-8
encoders write for a character UTF-8 cannot hold, Java's `getBytes` as Python's `encode` with `errors="replace"`).
Python's `json.dumps` writes `\u001f` in lower case; the Python runtime must produce Java's text. A `\uXXXX` in the
file's JSON is the file's own escape (`astral-after-bmp` spells U+FFFF and U+1F600 so, as `\uFFFF` and
`\uD83D\uDE00`, and `lone-surrogate` U+D800 as `\uD800`) except in `control-character`'s `canonical`, which spells
`\\u001F`: there it is the text's.

The tool result carries the fingerprint after `labels` (`rules/compensation.json`). A denied query's empty result
carries `""`, and so does a result a tool built itself, unless it copies one from a governed query's result.

## rules/rule-set-load.json

A case: `json` (the file's text) and `expect`: `{"valid": true}`, `{"error": "<exact message>"}`, or
`{"error_prefix": "Invalid rules JSON: "}` where the rest is the parser's own wording (syntax, a duplicate key, an
unknown key inside a rule, an unknown enum value). Pinned: unknown keys and duplicate keys refuse the file; the
row-filter grammar is exactly `true`, `<column> == principal.<attribute>` or `<column> == '<literal>'` with
`[a-z_][a-z0-9_]*` names and `[a-z0-9_-]+` literals (lower case only), surrounding whitespace allowed.

## sql-safety/compensation.json

Shared inputs: `fixture` (a path under `cases/` whose `fixture.entity` is used) and `obligations` presets. A case:
`obligations` (a preset's name), optional `self_key`, `query` as in the rules cases, and `expect`: `error`, or
`sql`, `params`, `sql_hash`, `columns`, `labels`. No rules are evaluated and nothing runs: this is the argument
boundary alone. Pinned beside the statement text: every value is a parameter; `ilike` without `%` or `_` becomes
`%value%`; a value for a text column is its string form (`42` → `"42"`, `true` → `"true"`, lower case as Java
prints it); a numeric column's value must parse as a decimal; `limit` defaults to 100, is capped to 100, floored to
1 and truncated to an integer, a string is refused; at most 10 filters; `min` and `max` are refused under a minimum
group size.

## errors/data-source.json

`texts`: each error's sentence for the model. A case: `failure`, built as the runtime's driver raises it (`sqlstate`
a database error with that SQLSTATE, `network` one of `refused`, `unknown_host`, `no_route`, `timeout` as the
socket's own exception wrapped in a driver error without a SQLSTATE, `cause` what it wraps, nothing at all an
error of the plugin's own), and `error`. A class-28 SQLSTATE anywhere wins: a pool's timeout wraps the login it last
tried.

## errors/failure-log.json

Shared inputs, `fixture`: the `table` to seed, the plugin's `data_source`, its default `entity` and
`identity_attribute`, the `rule_set` governing the entity, the caller's `claims`, which the version the runner serves
admits, and the `tool` called. A case: `entity` and `identity_join` (the plugin's, the e-mail claim bound to its
`?`); or `returns`, an object the tool returns instead of a `Result`; or `raises`: the plugin's code fails holding
`message`, of `kind` `runtime` (the default: Java `IllegalStateException`, Python `RuntimeError`), `checked` (Java a
`java.lang.Exception` its handler does not declare, Python a plain `Exception`), `assertion` (`AssertionError` in
both) or `stack-overflow` (Java `StackOverflowError`, Python `RecursionError`), wrapping a database error with
`cause.sqlstate` and `cause.message` when given.

`expect`: the result's `error` and `text`, unchanged from `errors/data-source.json`; `log`, per runtime, the
failure's log record without its frame lines: `tool <name> on <data source> failed: <error>` (` on <data source>`
when the tool's plugin names one), then ` (SQLSTATE <a>, <b>)` when the failure is or wraps database errors with a
state of five digits or capital letters, then on the next lines each exception's type, the outermost first, each
cause's after `Caused by: `, each followed by its frames; `span`, per runtime, the `error.type` of the `governed query
<tool>` span, whose status is ERROR (Java the class's name, Python its `__name__`, as each runtime's spans write it);
`absent`, what must be nowhere in what the pod printed, nor in any span's attributes, events or status description
(the stored value, the bound e-mail, the statement, the plugin's sentence). No span has an `exception` event. The
runners log at INFO, as the pods do. The two runtimes raise their own types: Java's are the reference for the shape,
each runtime's names its own.

The SQLSTATEs come from a wider walk than the printed chain: every cause and, in Java, each `SQLException`'s
`getNextException`, in Python each exception's `__context__` even where `__cause__` replaced it, the walk the error
itself is classified by. So a state can show without its database error's type among the lines.

What each runtime's line catches: Java, every `Exception`, a checked one its handler does not declare included, and
every `Error` but a `VirtualMachineError` other than `StackOverflowError`. Such a JVM error (out of memory, an
internal error) is rethrown, and AIsolate writes no line for it: on the pod's stack, measured with a plugin throwing
each with a sentence through the MCP endpoint, Reactor logs it at WARN (`reactor.core.Exceptions`, `throwIfFatal
detected a jvm fatal exception`) and the servlet container at ERROR (Tomcat, `Servlet.service() … threw exception`),
both with its message and its trace, and the caller gets HTTP 500 with Spring Boot's error body, which holds no
message. `ToolFailureLogConformanceTest` pins the rethrow and the absent line for both, Java alone. Python, every
`Exception`, `AssertionError`, `RecursionError` and `MemoryError` among them, not a `BaseException` that is no
`Exception` (an exit, an interrupt, a cancellation). `IllegalArgumentException` (Python: `ValueError`) is the
arguments' refusal: answered to the model, not logged.

## audit/

- `audit-event.schema.json`: every field, its type, the allowed values, and per event and outcome which fields are null
  or empty. A line is of one of three kinds, told apart by `event`, each with an `if`/`then` of its own: `exchange`, one
  per question; `refusal`, one per request turned away, at the chat, at the door to the tools or at the lending entry,
  an airlock's or a connector's; `tool_call`, one per call the door or the lending entry relays to the version's tools,
  or a connector serves from its tool server. `text` says what the line holds of its text (`question`, `answer`,
  `grounding` and each tool call's `args`): `clear`, the text in place, or `sealed`, the text in `sealed` alone
  (`sealing.json`). A pod with an ingest writes sealed lines only; a pod without one (headless) has no backend to have a
  key from and writes clear ones. Every field of the line's kind is always present, but for `borrower`, `tool_server`,
  `format`, `caller_system_text` and `unavailable`, which no `required` names: a lending entry's lines alone have
  `borrower`, and a connector's alone `tool_server` beside it, below; an exchange's or a refusal's line has each of
  `format` and `caller_system_text` only when it is set (`openai.json`), and a line of the chat endpoint, of the door or
  of a gateway has neither; an exchange's line alone has `unavailable`, below, and only when it holds one. The keys go
  in the order of the schema's `properties`, restricted to those the line has: `borrower`, `format` and
  `caller_system_text` after `client`, `conversation` after them and `text` after `conversation`, else after `borrower`,
  else after `client`; `tool_server` right after `text`; `unavailable` after `tools`. An exchange's or a refusal's clear
  line has the properties without `sealed`, its sealed line the properties without `question`, `answer` and `grounding`,
  with `sealed` last, either without `borrower`, `tool_server`, `format`, `caller_system_text` and `unavailable` where
  they are not set.
- A `tool_call` line has no `format`, `caller_system_text`, `conversation`, `question`, `answer`, `reason`,
  `evidence`, `verifiers`, `figures`, `grounding` or `model`: clear, its keys are `ts, event, trace_id, space, airlock,
  version, revision, user, client, text, outcome, tools, duration_ms`; sealed, the same with `sealed` last. `tools`
  holds its one call, an exchange's entry, `rules` and `obligations_hash` included, so its arguments are sealed as
  `tools[0].args` and the line has no part of its own. `outcome` is `answered` when the tool server returned a result,
  an empty one included, or `error` when the call failed: the entry's `error` says how, and all but `name`,
  `data_source` and `error` are null, `args` included, as in an exchange.
- A refusal at the door has `conversation`, `question` and `answer` null (`question` is null nowhere else but at the
  lending entry, below), no `format` or `caller_system_text`, and `tools` `[]`, or the one call it refused
  (`tools/call`), its `name` and `args` alone, the rest null, so the arguments are sealed as a chat refusal's question
  is. Its `reason` is one of the chat's, or `tool` (a tool the version does not serve) or `limit` (a call past the
  calls a person may make in a minute), which refuse a call alone.
- A lending entry's lines name the airlock a lent call came from in `borrower`, right after `client`: an object of
  exactly `space`, `airlock` and `version`, in this order, `version` the label the borrowing pod stated, which the
  lending secret does not prove. A lent call's `tool_call` line is a door's with it: clear, its keys are `ts, event,
  trace_id, space, airlock, version, revision, user, client, borrower, text, outcome, tools, duration_ms`; sealed, the
  same with `sealed` last. A refused one is a refusal at the door with it, always with the one call it refused, its
  `reason` `role`, `tester`, `tool` or `limit`, never `client`: `ts, event, trace_id, space, airlock, version,
  revision, user, client, borrower, conversation, text, question, answer, outcome, reason, tools, evidence, verifiers,
  figures, grounding, model, duration_ms`, sealed as a refusal at the door is. A line with `borrower` has neither
  `format` nor `caller_system_text`, an exchange's has no `borrower`, and no other line has it, not even as `null`,
  so every other line keeps its bytes. It is readable on a sealed line as on a clear one, as `conversation` is: in no
  part, and named by no part's additional authenticated data.
- A connector's lines, which its own pod writes at its lending entry, are a lending entry's that name its tool server
  in `tool_server`, right after `text`, as a data source's id is written (1 to 41 lowercase letters, digits, `_` or `-`,
  starting with a letter or digit): `text` follows `borrower` on a call's line and `conversation` on a refusal's, as
  both runtimes' sealers place it, so no sealer changes. Its call's `tool_call` line, clear: `ts, event, trace_id,
  space, airlock, version, revision, user, client, borrower, text, tool_server, outcome, tools, duration_ms`; sealed,
  the same with `sealed` last. Its entry has every key always, `passages` after `rows`, and `truncated` and
  `description_hash` after `rows_hash`: `name, args, data_source, rows, passages, rule_version, rules, obligations_hash,
  sql_hash, rows_hash, truncated, description_hash, error`. `data_source` is the tool server's id, a failed call's too;
  `rows` or `passages` their number and the other `null`; `rule_version`, `rules`, `obligations_hash` and `sql_hash`
  `null`, since no rule of AIsolate's applied to an outside server's answer; `rows_hash` over what was returned to the
  borrower, its passages as `{"text": <passage>}` in order; `truncated` whether the answer was cut to the connector's
  bounds; `description_hash` the SHA-256 of the tool's name, description and input schema as the server listed them for
  this call, `null` when the call failed before the list. `args` holds what was sent to the server, a failed call's
  included, and is `null` when the call was never sent: AIsolate cannot know what an outside server ran, only what it
  was asked. A failed call has `rows`, `passages`, `rows_hash` and `truncated` `null` and its `error` one of
  `exchange_refused`, `exchange_unreachable` (both before the call was sent, so `args` `null` and no part),
  `server_unreachable`, `server_failed`, `server_error`, `unreadable` and `too_large`, which no other line has, and none
  of an airlock's (`login_refused`, `unreachable`, `failed`). Its refusal is a lent call's with `tool_server`, its
  `reason` `role`, `client` (a machine client's token, refused whatever its roles), `tool` or `limit`, never `tester`,
  since a connector is never a draft: `ts, event, trace_id, space, airlock, version, revision, user, client, borrower,
  conversation, text, tool_server, question, answer, outcome, reason, tools, evidence, verifiers, figures, grounding,
  model, duration_ms`, its entry any refused call's. `tool_server` is what lets the schema take `client` at a
  connector's entry and keep refusing it at an airlock's. A line with `tool_server` has `borrower` (`dependentRequired`)
  and is a `tool_call` or a `refusal`; no other line has it, not even as `null`, and no other entry has `truncated` or
  `description_hash`, nor `passages` but an exchange's entry of a call a connector lent that answered passages (below),
  so every other line keeps its bytes. It is readable on a sealed line as on a clear one, as `borrower` is: in no part,
  and named by no part's additional authenticated data. The Java airlock alone writes these lines: the Python pod serves
  no connector, so its runner validates the examples against the schema and its key order, as the gateway's lines are a
  runtime's alone.
- An exchange's line names the lending version of each borrowed call in that call's entry, `lender`, right after
  `name`: an object of exactly `space`, `airlock`, `version` and `kind`, in this order, as `borrowed.json` names the
  lending version, whether the call answered or failed (it was made); `kind` is `airlock` or `connector`, the
  controller's word on what the lending version is, which the pod takes from `borrowed.json` and never from what a
  lender answers. The entry's `name` is the documents' name, `<airlock>/<tool>`. An own tool's entry has no `lender`,
  not even as `null`, so its bytes stay. A connector's call there has its tool server's id as `data_source`, the
  result's, and `null` for `rule_version`, `rules`, `obligations_hash` and `sql_hash`, since no rule of AIsolate's
  applied to an outside server's answer: the schema's rule in `properties.tools.items` (an `if` on the `lender`'s
  `kind` `connector`) pins them, and binds the kind alone, as an airlock's call that failed has `null` there too; that
  `if` requires no key, so the keys a runner reads from the schema do not change. Its `rows` and `rows_hash` are any
  call's, and a failed one names no data source, as any failed borrowed call. A connector's call whose result was
  passages has `rows` `null` and `passages` their number, right after `rows`, and its `rows_hash` is the SHA-256 of
  `[{"text": <passage>}, …]` in order, the hash the connector's own `tool_call` line holds for the call, so the two
  lines join on it as on the trace id; no `truncated`, which is the connector's line's alone. No passage's text is on
  either line. `passages` is on that entry alone, never `null`, as `lender` is on a borrowed call's entry alone, so no
  other entry changes: the `else` of the schema's rule on `tool_server` takes it, an integer, only on an entry whose
  `lender`'s `kind` is `connector`, and a rule in `properties.tools.items` (an `if` on `passages` being an integer, on
  a connector's `tool_call` line too, where it says what its `oneOf` implies) pins `rows` `null`, `rows_hash` a hash
  and `error` `null` beside it. The line's `unavailable`, right after `tools`, lists the borrowed tools the exchange did
  not offer the model, in the order of the version's `spec.tools`: each an object of exactly `name` (the documents'
  name, one `/`) and `error` (`not_lent`, `lender_unreachable` or `failed`), in this order. None is a call: none is in
  `tools`, none counts among an exchange's three calls. It is there only when it holds one, never `[]` or `null`, so
  every other line keeps its bytes. A refusal's and a `tool_call`'s lines have neither, on the line or on a tool entry.
  A tool entry's `error` takes three more words on an exchange's line, which the borrowing pod alone writes, for a
  borrowed call: `not_lent`, `lender_unreachable` and `limit`. Both `lender` and `unavailable` are readable on a sealed
  line as on a clear one, as `borrower` is: in no part, and named by no part's additional authenticated data; a borrowed
  call's `args` are sealed as any call's.
- A tool entry's keys are its properties, without `args` on a sealed line, without `lender` on an own tool's call,
  without `truncated` and `description_hash` on any call but a connector's on its own line, and without `passages` on
  any but a connector's on its own line and, on an exchange's line, a call a connector lent that answered passages. A
  runner reads the keys a line must have from the schema: its `required`, and the `required` of every rule of `allOf`
  whose `if` the line meets (each such `if` pins fields by `const` or `enum`, and names any it needs present in
  `required`; a condition of another kind sits inside a rule's `then` or `else`, or in `properties.tools.items`, where
  no `required` is); a tool entry's likewise, from `properties.tools.items` and each such rule's `tools.items`, a
  connector's call's `passages`, `truncated` and `description_hash` among them. To a line's it adds each key that no
  `required` names, of the schema's own or of a rule whose `if` pins no `event` or the line's, `borrower`,
  `tool_server`, `format`, `caller_system_text` and `unavailable`, where the line has it, and to a tool entry's
  `lender`, and on an exchange's line `passages`, which a connector's `tool_call` line alone requires, where the entry
  has it, so their place is checked too. So that `borrower` stays such a key, `tool_server` requires it through
  `dependentRequired`, as `caller_system_text` requires `format`. A `lender`'s own keys are all four its schema
  requires, in the order of its `properties`: `space, airlock, version, kind`. A runner checks the order of the lines
  its runtime writes, clear and sealed, a `lender`'s keys among them, and of the examples, not only the schema. `ts` has
  no fraction when its millisecond is 0 (`2026-10-16T21:02:11Z`), as `java.time.Instant` prints it.
- A tool entry carries `rules` and `obligations_hash`, after `rule_version`, both copied from the tool result: `rules`
  the names of the rules that matched (`[]` when none did), `obligations_hash` the fingerprint of the restrictions the
  tool server applied (`rules/obligations-hash.json`; `""` for a denied call or a result the tool built itself). Both
  are `null` for a failed call, as the rest of its evidence is, and `obligations_hash` is `null` too when the tool
  server sent none (an older image). A call the door relayed carries them as a call the model made does; the call a
  refusal at the door turned away has `null` for both, as no tool server saw it. Both are readable on a clear and on a
  sealed line alike: neither is in a part of the seal or in its additional authenticated data. The chat's `evidence`
  event carries `rules` and never `obligations_hash`, which is the audit line's alone, as `rows_hash` is.
- `gateway-line.schema.json`: the two lines of one request to a gateway, each line's fields in `$defs` under its
  event: `gateway_request`, in the pod's buffer before the model is called, and `gateway_answer`, when the call ends.
  Their text is `request`, the body as received, and `answer`, the assistant's message as delivered: `clear` or
  `sealed` as on a chat line, a sealed one's `parts` that one part and `tools`, always `[]`. A gateway's pod writes
  them to the backend or not at all: a pod without an ingest drops them and counts the drop. It seals them, but in a
  development install, whose pod writes them in clear, the same line in the buffer and on stdout. Every field of the
  line's kind is always present, null when it has nothing (`status` when the caller left before any status was sent),
  and the keys go in the order of the event's `properties`, `text` after `client`, since a gateway's lines have no
  `conversation`: a clear line's keys are the properties without `sealed`, a sealed line's the properties without
  `request` or `answer`. The answer line's `ts` is at least one millisecond after its request line's, which shares its
  trace id and key, so a part's additional authenticated data differs between the two. A part is `part` (`n` and `c`)
  in the stored line, which the backend takes, and `digested_part` in the pod's stdout copy of that line, which is the
  stored line with each part's `n` and `c` replaced by `sha256`: the SHA-256 of the part's `c` as stored, the bytes of
  its base64 text, as 64 lower-case hex digits. A request the gateway turns away writes `audit-event.schema.json`'s
  `refusal` line instead.
- `exchange.json`, `refusal.json`, `refusal-tester.json` (a draft refusing a person its airlock admits),
  `refusal-door.json` (the door refusing a call to a tool the version does not serve: `reason` `tool`, `question` null,
  the call with its `args`), `error.json`, `tool-error.json` (a call whose data source refused the login),
  `tool-call.json` (a call the door relayed, which read one row), `tool-call-error.json` (a relayed call whose data
  source refused the login: `outcome` `error`, `args` null), `tool-call-lent.json` (a call `acme/hr-contracts/v2` lends
  to `planning/workforce-cost`, relayed by the lending entry, which read one row), `refusal-lent.json` (the same call by
  a person the lending airlock does not admit: `reason` `role`, the call with its `args`), `exchange-borrowed.json` (an
  exchange of `planning/workforce-cost/v1` with one call of its own and one borrowed, `hr-contracts/read_headcount` from
  `hr-acme/hr-contracts/v2`, which read four rows, and `budget/read_budget` unavailable, `not_lent`),
  `exchange-connector.json` (an exchange of the same version with one call, `archive/search_minutes`, lent by the
  connector `records/archive/v1`, its `lender`'s `kind` `connector`: `data_source` `archive`, three rows, the rule
  fields `null`, its `rows_hash` that of the archive's three minutes, `ev-1` of `grounding/connector-rows.json` without
  `amount_text`; one figure sourced from them, nothing unavailable), `exchange-connector-passages.json` (an exchange of
  the same version with one call lent by the connector `records/archive/v1` that answered two passages: `rows` `null`,
  `passages` 2, the rule fields `null`, its `rows_hash` that of the passages as `[{"text": …}]`, the connector's own
  line's for the call; one quote, `q1` of `ev-1`, passage 2, with no `title` or `section`, which a tool's passage has
  not, and no figure), `tool-call-connector.json` (a call the connector `records/archive/v1` served to
  `planning/workforce-cost/v1` from its tool server `archive`: three rows, `passages` `null`, not truncated, with its
  `description_hash`), `tool-call-connector-error.json` (a call of the same connector its server answered with an error:
  `server_error`, its `args` held, as the call was sent, and its `description_hash`), `refusal-connector.json` (a call
  to the same connector by a machine client's token: `reason` `client`, the call with its `args`), `openai.json` (in its
  own section below): one line each, valid against the schema and in wire order. They are clear lines, `"text":
  "clear"`, as a pod without an ingest writes them. `exchange.json`'s call, `openai.json`'s and `tool-call.json`'s have
  `rules` and the same fingerprint, the same restrictions applied whichever way the call came; `tool-error.json`'s and
  `tool-call-error.json`'s failed calls, the refused ones of `refusal-door.json` and `refusal-lent.json`, and
  `exchange-connector.json`'s and `exchange-connector-passages.json`'s, which a connector lent, have `null` for both.
- `outcome.json`: a case is `answer` (the concatenated chunks, or `null`) and `failure` (the error code the exchange
  failed with, or `null`); `expect` is `outcome`, `reason` and the `answer` the line carries.
- `rows-hash.json`: a case is `rows` (as the tool result carries them), `canonical` (the exact text hashed) and
  `rows_hash`. Note the escaping: Jackson writes control characters other than `\t \n \r \b \f` as `\u00XX` with
  upper-case hex, which Python's `json.dumps` does not; the Python runtime must produce Java's text.
- `grounding-strip.json`: the chat answer's grounding in, the audit line's `grounding` out.
- `sealing.json`: the line's text sealed with the asker's key, in its own section below.
- `keys.json`: the asker's key as a pod asks the backend for it, in its own section below.

The runner for the airlock builds each event through its own audit code (for the examples: the event's fields, on a pod
without an ingest, a line that names a `tool_server` as a connector's, its `tool_call` line by `ConnectorCallLine` with
its call by the builder of rows, of passages or of a failed call, and its refusal by the connector's refusal builder;
any other `tool_call` line as the door's line of a relayed call, its failed call by the builder of a failed call, its
`borrower` when it names one, a refusal that names a `borrower` by the lending entry's refusal builder, and any other
refusal whose `question` is null by the door's refusal builder; for outcomes: an exchange that ends with that answer or
failure) and compares the line it writes. It also records each example's event on a pod with an ingest, with
`sealing.json`'s `key`, and checks the sealed line's keys against the schema as above and its readable fields against
the example's, which they equal, and its tool entries against the example's without their `args`, a borrowed call's
`lender` among them. Each airlock's runner holds the schema to its rules on `borrower`: `exchange.json`,
`tool-call-lent.json` and `refusal-lent.json`, valid as they are, are refused once changed to an exchange naming a
borrower, a lent call's refusal for `client`, without its call or in OpenAI's format, or a `borrower` that is `null`,
has a key of its own, has no `version` or a `version` that is no label. It holds it to its rules on `lender` and
`unavailable` likewise: `refusal.json` and `tool-call.json` given `exchange-borrowed.json`'s `unavailable`,
`tool-call.json`'s and `refusal-door.json`'s call given its `lender`, and `exchange-borrowed.json` changed to a `lender`
that is `null`, has a key of its own (`secret`), has no `version` or a `version` that is no label, has no `kind` or a
`kind` that lends nothing (`gateway`), `exchange-connector.json`'s call given a `rule_version` (`v1.58ea46666797`),
`rules` (`[]`), a `sql_hash` (`""`) or an `obligations_hash` (`""`), an `unavailable` entry for `limit`, with a key of
its own (`call_id`), named as an own tool (`read_budget`) or with a second `/` (`budget/read/budget`), or an
`unavailable` that is `[]` or `null`, are each refused, while `exchange-connector.json` with its `lender`'s `kind`
`airlock` and the same `null` rule fields is valid (an airlock's call that failed has `null` there too, so the rule
binds the connector's kind alone). It holds it to its rules on `tool_server` likewise: `refusal-connector.json` without
its `tool_server` (a `client` refusal at the lending entry, refused as before) or for `tester`; `exchange.json` given a
`tool_server`; `tool-call-connector.json` without its `borrower`, with a `tool_server` that is no id (`Archive`), with a
`rule_version`, or answered with both `rows` and `passages`; `tool-call-lent.json`'s call given a connector's
`passages`, `truncated` and `description_hash`; `tool-call-error.json` made a lent call's (given `borrower`) that failed
with a connector's word (`server_error`); `exchange.json`'s own call and `exchange-borrowed.json`'s borrowed one failed
with `server_error`, as the asking airlock's line is its exchange line as always; and `tool-call-connector-error.json`
failed with an airlock's (`failed`), or with `exchange_refused` and its `args` held, are each refused. It holds it to
its rules on `passages` likewise: `exchange-connector-passages.json` with its `lender`'s `kind` `airlock`, with `rows`
`2` beside its `passages`, with `rows_hash` `null`, with `passages` `null`, or failed with `failed`;
`exchange-connector.json`'s call given `"passages": null`; and `exchange.json`'s own call given `"rows": null,
"passages": 1`, are each refused, while `exchange-connector-passages.json` as it is is valid. The Python
runner, whose airlock writes no connector line, validates the connector's three examples (`tool-call-connector.json`,
`tool-call-connector-error.json`, `refusal-connector.json`) against the schema and checks their keys and their tool
entries' as above, instead of writing them; `exchange-connector.json` and `exchange-connector-passages.json` are an
asking airlock's exchange lines, which each runner writes as it writes `exchange-borrowed.json`.

The airlock's runner for `gateway-line.schema.json` (`GatewayLineConformanceTest`) records a request line, asserted
and not, and an answer line for each outcome, on a pod with an ingest. It validates the line the buffer holds against
the schema, each of its parts against `part` and not `digested_part`, and the line printed on stdout against the
schema, each of its parts against `digested_part` and not `part`; for both, the keys are the event's properties
without its text, holding the keys the line requires, and `sealed` and `parts` follow the schema's order. On a
development install's pod (an ingest, `AISOLATE_AUDIT_TEXT=clear`, no key) it records the same lines and finds one clear
line, the same in the buffer and on stdout, valid against the schema, its keys the event's properties without
`sealed`, holding the keys a clear line requires. No Python runner writes a gateway line.

## audit/sealing.json

An audit line's text sealed inside the pod with the asker's public key (`AuditSeal.seal`), and what does not open
afterwards. The text is `question`, `answer`, `grounding`, `request` (on a gateway's request line) and each tool
call's `args`: the parts. Every other field stays readable.

Shared inputs: `key`, the asker's key pair, and `other_key`, another person's, each as `key_id`, `public_key` (base64
of the DER `SubjectPublicKeyInfo`) and `private_key` (base64 of the DER PKCS#8), RSA-3072; `line_key`, the 32 bytes
that seal every case's line; `wrapped_keys`, one wrap of `line_key` under `key` made by each runtime, by the runtime's
name. A case: `line`, the line before sealing, in wire order and without `text`; `nonces`, 12 bytes each, one per
part the line has; `expect.line`, the sealed line in wire order with `sealed.wrapped_key` left out. Every binary value
is standard base64 with padding.

The two key pairs and the line key are test vectors, made for this file: they protect nothing, and nothing outside the
conformance cases uses them (`keys.json` answers the public half of `key`). The private keys are committed because
proving that one runtime opens what the other sealed needs a private key both read; no pod holds a private key, and no
install has either pair.

The scheme:

- **The line key** is 32 random bytes, the AES-256-GCM key of one line. Each part is sealed under it with a random
  12-byte nonce of its own and a 128-bit tag, and written `{"n": "<nonce>", "c": "<ciphertext, then the tag>"}`.
- **A part's plain text** is its JSON value in canonical form, as UTF-8: the line writer's own JSON (compact,
  non-ASCII unescaped, control characters as in `rows-hash.json`) with the keys sorted at every depth. The question
  `hi` is the four bytes `"hi"`; the arguments `{"z": {"b": 1, "a": [true, null, 0.5]}, "a": "x|y"}` are
  `{"a":"x|y","z":{"a":[true,null,0.5],"b":1}}`. The keys are sorted by UTF-16 code unit, as Java compares a
  `String`, which is not code-point order for a key outside the Basic Multilingual Plane: the key `😀` (U+1F600, the
  code units D83D DE00) comes before the key U+FFFF, where code-point order puts it after.
- **A part's additional authenticated data** is
  `aisolate-audit-seal/v1|<space>|<airlock>|<version>|<ts>|<trace_id>|<key_id>|<part>` as UTF-8: the line's own
  values, `<ts>` exactly as the line writes it, a null `trace_id` as the empty string, `<key_id>` the key's, and
  `<part>` one of `question`, `answer`, `grounding`, `request` and `tools[<i>].args`, `<i>` counting from 0. So a part
  opens only on its own line and in its own place.
- **A character UTF-8 cannot encode**, an unpaired surrogate, is written as `?` in a part's plain text and in its
  additional authenticated data, the byte Java's `String.getBytes` writes for it: the question `hi` followed by a
  space and one is sealed as `"hi ?"`.
- **The line key is wrapped** with the person's public key: RSA-OAEP with SHA-256, MGF1 with SHA-256 and an empty
  label, which is AWS KMS's `RSAES_OAEP_SHA_256`. The JDK's `OAEPWithSHA-256AndMGF1Padding` uses MGF1 with SHA-1
  unless told otherwise: a key wrapped that way does not open here.
- **The sealed line** has `"text": "sealed"` after `conversation`, else after `borrower`, else after `client` (as a
  door's `tool_call` line and a gateway's lines are), no `question`, `answer`, `grounding` or `request`, no `args` in
  its tool entries, and `sealed` last: `v` (1), `key_id`, `wrapped_key`, `parts`. `parts` is `question`, `answer`,
  `grounding` and `request`, each only when the line has it (a null or absent field has no part: a `tool_call` line and
  a refusal at the door have none of the first three), then `tools`, always there: one entry per tool call in call
  order, `null` where the call's `args` is null, and `[]` on a line without `tools`, as a gateway's lines are. No
  readable field changes. `conversation` is a readable field like `client`, and no part's additional authenticated data
  names it, so the chat lines of this file carry it, `null`, and their parts are those they had before the field
  existed. So are a tool entry's `rules` and `obligations_hash`: each line of this file with tool entries carries them,
  in `line` and in `expect.line` alike, and every `n` and `c` is what it was before they existed. So is `borrower` on a
  lending entry's line: its parts open under the additional authenticated data of the same line without it. So are a
  borrowed call's `lender` and an exchange's `unavailable`: the parts of `exchange-borrowed` open on the same line
  without either. So are a connector's `tool_server`, right after `text`, and its call's `passages`, `truncated` and
  `description_hash`: no part's additional authenticated data names any of them.
- **The randomness** is asked in this order: the line key (32 bytes), then one nonce (12 bytes) per part the line
  has, in the order `question`, `answer`, `grounding`, `request`, `tools[0].args`, `tools[1].args`, …; a part the line
  does not have asks for none. The wrap takes its own randomness from the runtime's library, so it cannot be given.

A key is taken only when its id is `pk_` and 16 lower-case hex digits and its bytes are the DER
`SubjectPublicKeyInfo` of an RSA key of at least 3,072 bits with the public exponent 65537 (`SealingKey.of`); each
runtime's own tests hold that.
A bare PKCS#1 key and a key of type RSASSA-PSS are no such bytes: the JDK refuses both, and the Python airlock's
tests hold its `sealing_key` to that.

| Case | What it pins |
|---|---|
| `exchange` | The values of `exchange.json`: a question, an answer, a grounding whose keys are not sorted, one call with arguments |
| `refusal` | The values of `refusal.json`: a question alone and no call, so `parts` is `question` and `tools: []` |
| `error-without-answer` | The values of `error.json`: `answer` and `grounding` null, and a `ts` without a fraction, which the additional authenticated data holds as written |
| `failed-call-between-two` | Three calls, the second failed (`args` null, `error` `login_refused`), the third run with `{}`: `parts.tools` is a part, `null`, a part, and the third is bound as `tools[2].args` |
| `no-trace-id` | The values of `tool-error.json` with `trace_id` null, the empty string in the additional authenticated data; its one call failed, so `parts.tools` is `[null]` |
| `awkward-text` | The question `a\|b`, a newline, a tab, U+001F and `é 日本 😀 "\`; the arguments of the example above: nested, keys unsorted, a decimal |
| `tool-call` | The values of `tool-call.json`: a `tool_call` line, so `text` follows `client` and `parts` is `tools` alone, the call's arguments bound as `tools[0].args` |
| `refusal-door` | The values of `refusal-door.json`: `question` null, so no part of it, and the refused call's arguments a part, `tools[0].args` |
| `tool-call-lent` | The values of `tool-call-lent.json`: a `tool_call` line with `borrower`, so `text` follows `borrower`, which stays readable, and `parts` is `tools` alone, bound to the same line without `borrower` |
| `exchange-borrowed` | The values of `exchange-borrowed.json`: two calls, the second borrowed, so `parts.tools` is one part a call, the borrowed call's arguments bound as `tools[1].args`; its `lender` and the line's `unavailable` stay readable, bound by nothing |
| `connector-tool-call` | The values of `tool-call-connector.json`: a connector's `tool_call` line, so `text` follows `borrower` and `tool_server` follows `text`, both readable, and `parts` is `tools` alone, the call's arguments bound as `tools[0].args`; its entry's `passages`, `truncated` and `description_hash` stay readable, bound by nothing. The Java airlock alone writes such a line, but the sealers are the same, so both runners seal it |
| `gateway-request` | A gateway's request line (`gateway-line.schema.json`), its identity asserted by a machine client: `request` a chat completion request with a tool, keys unsorted, a decimal and U+1F4C5 in a user message, so `parts` is `request` and `tools: []` |
| `gateway-answer` | The answer line of the same request, its `ts` later than the request line's: `answer` an assistant message with text and one tool call, whose `arguments` is JSON in a string, so `parts` is `answer` and `tools: []` |

A runner, for each case:

1. seals `line` with `key`, giving its sealing code `line_key` and then the case's `nonces` as the randomness it asks
   for, takes `sealed.wrapped_key` out and compares the line with `expect.line` as text, key order included. Each
   `n` and `c` is so compared byte for byte, which pins the canonical text and the additional authenticated data;
2. opens the wrapped key of the line it just sealed with `key.private_key`: it is `line_key`;
3. for each entry of `wrapped_keys`, puts it into `expect.line` as `sealed.wrapped_key` and opens the line with
   `key.private_key`: the parts are those `line` has, each equal to its value as JSON. RSA-OAEP is randomised, so
   two wraps are never equal: each runtime opens the other's instead.

For `exchange-borrowed` it also opens `expect.line` with its own runtime's wrap once `unavailable` and every tool
entry's `lender` are taken away: the same parts, the borrowed call's `tools[1].args` among them.

The expected lines and `wrapped_keys.java` were produced by the Java airlock (`AuditSeal`), on 2026-12-03;
`wrapped_keys.python` by the Python airlock (`seal.py`), the same day. The `tool-call`, `refusal-door`,
`gateway-request` and `gateway-answer` cases were added on 2026-12-04, sealed by the Java airlock with the same
`line_key` and nonces of their own, so both wraps open them. The `tool-call-lent` case was added on 2026-12-05 in the
same way, the `exchange-borrowed` case on 2026-12-06, and the `connector-tool-call` case on 2026-12-11.

The tampers, each applied to `expect.line` of `exchange` with `wrapped_keys.java`, which opens before the change.
After it, opening the line with `key.private_key` fails. Flipped: the lowest bit of that byte inverted, under the
base64. Changed: the field's first character replaced by the next one, `acme` to `bcme`.

| Id | Change |
|---|---|
| `ciphertext-flipped`, `tag-flipped`, `nonce-flipped` | The first byte of `parts.question.c`, its last byte, the first byte of `parts.question.n` |
| `part-moved-within-the-line` | `parts.answer` put in place of `parts.question` |
| `sealed-moved-to-another-line` | The whole `sealed` put on the readable fields of `no-trace-id` |
| `space-changed`, `airlock-changed`, `version-changed`, `ts-changed`, `trace-id-changed` | That readable field changed |
| `key-id-changed` | `sealed.key_id` set to `other_key`'s |
| `wrapped-key-flipped` | The first byte of `sealed.wrapped_key` |
| `another-persons-key` | Nothing: the line is opened with `other_key.private_key` |

## audit/keys.json

The asker's audit key, which a pod with an ingest asks of the backend's `POST /v1/audit/keys` (`AuditKeys.keyOf`), and
what the pod makes of each answer.

Shared inputs: `ingest_path`, the path of the ingest's URL; `token_file`, the token file's content, trailing whitespace
included; `asker`, the space, airlock, version and subject asked for; `request`, what reaches the backend: `method`,
`path`, the `Authorization` and `Content-Type` headers and `body`, byte for byte. A case: `status` and `body`, what the
backend answers (`status` `null`: it closes the connection without an answer), optionally `asker`, merged over the
shared one, and `expect`: `key` (`key_id`, and `public_key` the DER as base64: what the pod seals with), or
`unavailable`, the refusal's exact message, or `unavailable_prefix`, its start where the rest is the failure's type,
each runtime's own; with `asked: false` the backend must not be asked at all.

The runner writes `token_file`, serves the backend on a local port of its own and gives the pod
`http://<host>:<port><ingest_path>`, from which the pod derives the key endpoint, the last path segment replaced by
`keys`. It asks for the asker's key, then checks that the server received exactly one request equal to `request`
(headers by name, case-insensitively), or none when `asked` is false, and the outcome. Pinned: the token file's content
sent stripped; the four names as compact JSON in the order space, airlock, version, subject; a key taken only from a
200 whose body is a JSON object with `algorithm` `RSA-OAEP-256`, a `key_id` and a `public_key` that `SealingKey.of`
takes, written in standard base64 with its padding: the backend always pads, so a key in the URL-safe alphabet, with a
line break or without its padding is outside the contract and refused, as another algorithm is; any other status, or a
200 that is no such key, is unavailable, its message the status or `200 with no usable key`; a name UTF-8 cannot encode,
an unpaired surrogate, is unavailable without asking, since the JDK writes it as `?` and the subject could then name
another person. The refusal quotes neither the answer nor the subject, and nothing is chained to it. The key cache, its
clock and a port nothing listens on are each runtime's own tests, in the same two runners.

## audit/openai.json

The line of an exchange that came in OpenAI's chat completion format, its caller having sent a `system` or
`developer` message: `exchange.json`'s, with `"format": "openai"` and `"caller_system_text": "ignored"` after `client`
and `conversation` `null`, since such a request carries its conversation and names none.

- `format` is `openai` on every line of a request in OpenAI's format to a chat version, its exchange's and its
  refusal's (`reason` `role`, `client` or `tester`), and absent on every line of the chat endpoint, of the door to the
  tools and of a gateway, `tool_call` lines included: not `null`, absent, so those lines, every other example and the
  lines of `sealing.json` keep their bytes.
- `caller_system_text` is `ignored` on such a line when the request held a `system` or `developer` message, which the
  exchange never reads, and absent otherwise, on a line of OpenAI's format too.
- Both are readable fields, like `client`, on a clear line and on a sealed one alike: no part holds them and no
  part's additional authenticated data names them (`sealing.json`), so a sealed line's `text` still follows
  `conversation`.

The runner builds the line from the example's event and compares it byte for byte, as for the other examples, and
records the same event sealed: both fields stay on it, in their place.

## audit/text-mode.json

Whether an install's airlock pods seal their audit lines' text: the chart's `platform.audit.text`, which the
controller renders into every airlock pod with an ingest as `AISOLATE_AUDIT_TEXT`, beside `AISOLATE_AUDIT_URL`,
`sealed` included. A pod without an ingest is told none.

Shared inputs: `question`, a known question, and `marker`, a token of it that no other text of the run holds. A case:
`ingest`, whether the pod has the backend's ingest (`false`: a headless pod), `text`, the variable's value (absent: no
variable, and the runner removes any the machine exports), and `expect`: either `start`, the exact sentence the pod's
start is refused with, or `text` (`sealed` or `clear`: what every copy of every line says), `key_asked` (whether the pod
asked the backend's key endpoint) and `question_in`, where the question is found in clear: a subset of `stdout`,
`buffer` and `ingest`, compared as a set. The runner looks for `marker` there, not the whole question, so any part of
the question in clear that holds the marker is found too.

The runner starts a pod of its own for each case, as the controller renders one, against a stub of the backend's ingest
port: with an ingest, the stub's ingest URL, a token file and a buffer directory; without one, no URL. A person the
airlock admits asks `question`. With an ingest the runner waits for the stub to take that line and for the buffer to
empty, makes the ingest answer 503 and asks again, so the second line waits on the pod's disk. `stdout` is everything
the pod printed, its own log included, and holds each of its trail lines; `buffer` is the files in the buffer
directory; `ingest` the lines the stub took.

Pinned: no variable or a blank one is `sealed`, so an absent setting never makes an install clear. Blank is Java's
`String.isBlank`: empty, or whitespace alone by `Character.isWhitespace`, which a no-break space is not. `sealed` and
`clear` are read exactly, a mode never trimmed into one; any other value (`CLEAR`, ` clear`, `plain`, a no-break space)
stops the start, before any question, with or without an ingest, with
`AISOLATE_AUDIT_TEXT must be sealed or clear, not "<value>"`, the one sentence the backend and the controller refuse it
with too (Java `AuditText.of`, Python `audit.text_mode`). With an ingest and `sealed` the pod is the sealing pod of
`sealing.json` and `keys.json`: it asks for the asker's key, and the question is nowhere in clear. With an ingest and
`clear`, a development install's, it asks for no key, and its clear line, `"text": "clear"` without `sealed`, goes to
stdout, its buffer and the backend alike. Without an ingest the lines are clear, on stdout alone, whatever the variable
says. A pod is never made with keys that do not go with its mode (`AuditLog`): keys exactly with an ingest and `sealed`.

A gateway follows the install's mode exactly as an airlock pod does. The Java airlock's second runner,
`GatewayAuditTextConformanceTest`, runs every case on a gateway's pod, against the same stub and a model server whose
answer holds `marker` too: a person the gateway admits asks the case's question as a chat completion, one it refuses
asks, and with the ingest away the first asks again. A case that refuses the start refuses a gateway's pod's start with
the same sentence. With an ingest, the two calls' request and answer lines and the refusal line (five on stdout, three
taken, two buffered) each say the case's `text`, a clear gateway line holds its `request` or `answer` in place and a
sealed one does not, the pod asks for the askers' keys exactly as `key_asked` says, and the marker is found exactly
where `question_in` says (that a development install's gateway asks for no key for a person a client names either is
`GatewayAdmissionTest`'s). Without an ingest a gateway differs, by design: it
needs the backend, so it answers 503 and writes no line whatever the variable says, reaching no model. It is Java's
alone, since the Python pod refuses a gateway; the shared file has no means for a case of one runtime, so the gateway
reads the same cases from a test of its own.

The backend's side, that a sealing install refuses a clear line 400 `text: sealed is required` while a development
install takes both kinds, a gateway's clear line holding its own text alone, is tested in the backend itself
(`AuditLineTest`, `AuditClearInstallIntegrationTest`): there is one backend, so it has no second runner.

## delivery/fetch.json

Shared inputs: `artifact` (the bytes the digest names, UTF-8) and `token` (the content of the token file). A case:
`status` and `served` (what the runner's HTTP server answers to `GET`), `expect.loaded`, and when refused
`expect.error`, a fragment of the refusal's message. The runner writes `token` to a file, starts a local server that
checks `Authorization: Bearer <token>`, and fetches with the digest of `artifact`. Pinned: a 200 whose bytes hash
to the digest is the loaded file; other bytes refuse naming the digest they have; a 4xx refuses at once (only a
connection failure or a 5xx is retried); a refusal leaves no file behind.

## llm/catalog.json

Shared inputs: `base`, documents by file name. A case's `files` are merged over `base` by file name (`null` removes
the file); the runner writes each document as its own file (JSON is YAML) and loads the directory. `expect` is
either the catalog of `Airlock hr`: `llms` (`{id, provider, url, model}`, sorted by id), `main` (the id of its
main LLM, `null` while it names none) and `data_sources` (`{id, url, secretRef}`, sorted by id); or `problems`: the
loader's exact lines, compared as a set. Pinned: the levels are the Global, the airlock's Space and the airlock; a
nearer id replaces the farther entry whole; no Global reads as an empty one; one Global, named `aisolate`; an LLM
entry needs a valid id (once per list), provider `ollama`, `openai` or `bedrock`, a url and a model, and may name its
key's Secret (`secretRef`); a `bedrock` entry must name its Secret, which holds its access keys, a version's too (the
backend's version form and deploy refuse a version's own Bedrock model; a hand-written AirlockVersion whose own one
names a Secret loads), and its URL's host must name its AWS Region (`llm/bedrock.json`'s `regions`), both checked after
the entry's other fields; `spec.llm` may be absent (the airlock runs nothing until `aisolate deploy` brings it) and
must resolve when present.
The URL rules (no credential, a host) stay Java's alone, as for data sources; the Region rule is both runtimes'.

## llm/errors.json

Shared input: `env`, the airlock pod's LLM env. A case's `env` is merged over it (`null` removes the variable) and
the runner reads the catalog as the pod does at its start: `expect.main` and `expect.llms` (in env order), or
`expect.start_error`, the exact message refusing the start. A call case reads the catalog from its env as written,
then points every model's URL at a stub model server, its scheme, host and port (its path kept: an `openai` entry's
`/v1` stays): read first, so a `bedrock` model keeps the Region its URL named, which signs its requests (Java through
`LlmCatalog.Entry.withUrl`, Python by setting the model's `url`). The stub answers `server.status` with
`server.body` and adds `server.headers` (optional) to the response's headers. The runner calls `llm(call.llm)` then
`embed` or `chat` with `call.input`, and checks `expect.request` (the path; each listed body key with that value;
each listed header, by lower-case name, with that value, `null` for absent; `header_patterns`, by lower-case name, a
regular expression the header matches in full; `null`: nothing sent), then one of `result`, `error` (an `LlmError` /
`LlmException` with exactly that message) or `failure` (raises, but no `LlmError` / `LlmException`). Whatever the
case, `ROW-SECRET-7731` is in neither the raised error, printed with its causes, nor the captured log. The 501 and 400
bodies are Ollama's own (0.40.6, 2026-10-19); the `gpt` entry is OpenAI-compatible (provider `openai`, its key
`sk-test-1234`); the `claude` entry is a Bedrock model (provider `bedrock`), with AWS's example access key
`AKIDEXAMPLE`. Pinned for it: the start refuses a blank `_ACCESS_KEY_ID`, then a blank `_SECRET_ACCESS_KEY`, then a
URL that names no Region, after the provider check; a chat is one Converse request, signed with Signature Version 4
for the Region of the URL as written (`header_patterns` on `authorization` and `x-amz-date`); embed is refused before
any request; a refusal is classified by its `x-amzn-ErrorType` code alone, its body holding `ROW-SECRET-7731` in place
of the conversation a refusal can quote: refused credentials (`UnrecognizedClientException`,
`InvalidSignatureException`) and refused access (`AccessDeniedException`) are the plain sentences, anything else
(`ValidationException`, `ThrottlingException`, `InternalServerException`) a failure.

## llm/bedrock.json

Three lists in place of `cases`, each entry named by its inputs. `regions`: `url` and `region`, the AWS Region the URL
names or `null`. `residency`: `model`, `url`, and what `BedrockModels.Residency.of(model)` gives: `kind` (the enum's
name in lower case: `model_id`, `geography`, `global`, `unknown`), `geography` (a geography profile's code, `null` for
the other kinds) and `notice`, the exact sentence the model's form and the deploy show, with the Region of `url`.
`cross_region`: `setting` (`platform.llms.bedrock.crossRegion`: `any`, `geography` or `none`), `model`, and `problem`,
the exact refusal, `null` when the setting admits the model. Pinned: the Region is the label after the host's first
`bedrock-runtime` or `bedrock-runtime-fips` label, the host lower-cased, when it matches `[a-z]{2}(-[a-z]+)+-[0-9]+`
in full, so the public, FIPS, VPC endpoint, GovCloud and China endpoints name theirs and the control plane
(`bedrock.<region>`) names none; only a URL written `scheme://host` names one, never `//host`, a `jdbc:` URL or a host
in brackets, closed or not (Python's `urlsplit` raising on one is no Region); an id that is blank, an ARN or without a
`.` is unknown, otherwise its first label decides: `global`, one of the geography codes, one of the model providers
(the lists `BedrockModels` holds, measured on 2026-12-02), anything else unknown; `any` admits every kind, `geography`
model ids and geography profiles, `none` model ids alone. A geography or provider AWS adds later is unknown until the
lists hold it, so a restricting setting refuses it rather than admitting it wrongly. The Python runtime reads
`regions` alone: it signs with the Region and needs no residency.

## llm/converse.json

Shared inputs: `entry` (`id`, `model`, `region`), the catalogue entry the runner serves on a stub Converse with keys of
its own (the signature is not compared), and `adapted_schema`. Two lists in place of `cases`:

- `requests`: neutral `messages` (`role` `system`, `user`, `assistant` or `tool`; an assistant's `tool_calls`, each
  `id`, `name` and `arguments` as an object; a `tool` message, `name` the tool, answers the previous assistant's calls
  in order), optional `tools` (`name`, `description`, `input_schema`: a JSON schema as a string), optional `schema`
  (`answer_format`: the output schema is `prompts/airlock.json`'s `ANSWER_FORMAT_SCHEMA`) and optional `model` in place
  of `entry.model`. Each runner converts them to its own types and sends them; the stub answers with text. The Java
  runner sends them through the chat client the agent loop builds: a run of `tool` messages is one
  `ToolResponseMessage`, as the tool-calling advisor builds it, and the tools are callbacks whose definitions alone are
  read. `expect` is the path as sent, percent-encoding kept, and the whole body, compared as JSON; every request is a
  `POST`. Java writes a tool's input schema and a call's arguments in an order of its own (key order is not compared).
- `answers`: `body`, a Converse answer the stub returns, and `expect`, what is read of it: `text`, `tool_calls` (`id`,
  `name`, `arguments` as an object), `input_tokens` and `output_tokens`.

The expected values were produced by the Java runtime: Spring AI's Converse module (2.1.0) wrapped in `BedrockChat`, on
2026-12-02. The body holds what Spring AI sends beside the conversation, and the Python runtime sends it too: an empty
`inferenceConfig`, `requestMetadata` `{"messageType": "USER"}`, and the system text as a `system` list. Pinned: the
system text is one `system` block; two user messages in a row stay two (Converse accepts them, so nothing is merged);
an assistant message with no text (blank counts as none) and no tool call is left out, since Converse refuses one
without content; an assistant message with tool calls and no text, or blank text, carries its `toolUse` blocks and no
text block; the results of one assistant's calls are one user message with one `toolResult` block each, in the order
of the calls, the result as a `text` block with no `status`; the tools are `toolConfig.tools[].toolSpec`, the input
schema parsed under `inputSchema.json`; no `temperature`; `outputConfig` on the format request alone, a `json_schema`
named `response_schema` holding `adapted_schema`, which is the answer format's schema with
`"additionalProperties": false` at the end of every object whose `type` is `object` (replacing, and moving to the end,
any value it had), written compact; the model is percent-encoded in the path, an ARN's `:` and `/` as `%3A` and `%2F`.
Read: the text blocks' text joined with nothing between them, kept beside a `toolUse` too (Amazon Nova writes its
reasoning as text beside the call); an answer without content read as the text `""`: Java's `getText()` is null there,
and the runner reads it as `ChatExchange` reads a missing draft (`draft == null ? "" : draft`); a `toolUse` read as a
call whatever the stop reason, `end_turn` too; a `reasoningContent` block dropped; the input tokens `inputTokens` with
`cacheReadInputTokens` and `cacheWriteInputTokens` added; the output tokens `outputTokens`.

## conversations/setting.json

Shared inputs: `base`, documents by file name. A case's `files` are merged over `base` by file name; the runner writes
each document as its own file (JSON is YAML) and loads the directory. `expect` is one of three: `keep`, whether the
Airlock of AirlockVersion `hr-v1` keeps conversations, as a pod knows it (`AirlockDocument.keepsConversations`,
Python's `Version.keeps_conversations`); `problems`, the loader's exact lines, compared as a set; or `problem_naming`,
a field's name: the load is refused and exactly one of its problems holds that name, whatever else is refused with it,
since each parser words an unknown field its own way. Pinned: off unless said, so only `keep: true` keeps, and an
Airlock without `spec.conversations`, with an empty one, with `keep: false` or with `retentionDays` alone keeps
nothing; `retentionDays` is at least 1, which loads, and anything below it is refused with the same line by both;
`spec.conversations` holds `keep` and `retentionDays` and no other field.
Which types a hand-written document may use for `keep` and `retentionDays` stay each parser's own, as the URL rules of
`llm/catalog.json` stay Java's. Jackson (3.3.0) coerces scalars: for `keep` it also takes a text (`"true"`, `"false"`)
or a whole number (`0` is false; `1` and `-1` are true), for `retentionDays` a text (`"30"`) or a fraction, cut to its
whole part (`1.5` is 1); the Python loader refuses each as no boolean or no integer. PyYAML (6.0.4) reads YAML 1.1:
for `keep` it also takes `yes` and `on` (true), `no` and `off` (false) and `~` (null, which keeps nothing), for
`retentionDays` `0x1E`, `1_000`, `1:30` and a number beyond an `int`; Jackson refuses each (`~` it reads as the text
`"~"`). Measured on 2026-12-03, over those values and the ones both
take (`true` and `false`, capitalised or in capitals too, and `null`): nothing is kept by default in either loader;
what one loader takes and the other does not, the other refuses, failing the load; no value of `keep` is taken by both
and read differently. One measured value of `retentionDays` is: `030`, a number with a leading zero, is 30 to Jackson
and, as an octal, 24 to PyYAML; the Python runtime holds no days, it checks them and keeps `keep` alone.
`ConfigurationLoaderTest` pins Jackson's side, `test_config.py` the Python loader's refusals. In a cluster the
resource definition types both fields (`boolean`, `integer`), and a pod reads the documents the controller writes from
the resource.

## conversations/request.json

A case: `body`, the chat request's body as text, posted as sent with a token the airlock admits, to an airlock
whose model answers; and `expect`, either `{"status": 400}`, with `detail` when the airlock's own check refused the
body, or `{"conversation": …}`. A 400 is refused before admission, as a blank message is: no audit line is written
and the model is never asked. Its `detail` is the error document's: it names the field at fault and never its value,
`message is blank or too long` or `conversation is not 8 to 64 letters, digits, - or _`, and the message's when both
are wrong (`both-bad`), so the answer does not depend on the order a validator reports them in. A body the JSON
parser refuses (`a-list`, `an-object`) is the framework's 400 and its case gives no `detail`. A difference no case
pins, then: Java's framework 400 carries no `detail`, where Python's 400 carries its own all the same,
`conversation is not 8 to 64 letters, digits, - or _` for a list or an object as `conversation`, and `message is
blank or too long` for a body its reader refuses, past one of the reader's limits below, holding bytes it does not
decode (below) or no JSON object. Otherwise the exchange
answers (200) and its one audit line carries `conversation`, the id the request named or `null` when it named none
(the key absent or `null`); the line holds the key either way. The Java runner posts each body twice, as a stream and
as JSON, since each is its own handler, and both answer the same. Pinned: the id is 8 to 64 characters, each
`A`-`Z`, `a`-`z`, `0`-`9`, `-` or `_`, matched against the whole value, so a newline at its end is refused (Python:
`re.fullmatch`, since `$` matches before a final newline); `default`, the id of a request that names none, is seven
characters and no client can send it; a list or an object is refused. The scalar cases are Jackson's (3.3.0)
reading, measured on 2026-12-03: it reads a JSON scalar into the String field as its source text, as it does for
`message`, and the text is then checked like any other. So `12345678`, `1234567E8` and `-12345678` name the
conversations `"12345678"`, `"1234567E8"` and `"-12345678"`, exactly as written, not the number they parse to (a
reader that turns `1234567E8` into a float sees `123456700000000.0`, a different text); `12345678.5` (a dot) and
`true` (four letters) reach the check and fail it, with the conversation's `detail`.

The reader's limits are Jackson 3.3.0's, its `StreamReadConstraints` defaults, which the Java airlock leaves as they
are, measured through it on 2026-12-03. A body past one is the framework's 400, no line (Java's carries no `detail`, so
the cases give none): a number of more than 1,000 digits wherever it is, an ignored key's too, its integer's, its
fraction's and its exponent's digits counted and never its sign, dot or `e` (`a-number-of-…`, `a-message-of-…`); nesting
past 500 levels of objects or lists, the request's own object counted (`nested-…`); a name of more than 50,000 bytes of
UTF-8, escapes decoded first, since Jackson reads a request as bytes (`a-name-of-…`); a name holding a lone surrogate,
which Jackson takes in a value and refuses in a name (`a-name-with-a-lone-surrogate`). Jackson checks a string's length
(100,000,000 UTF-16 units) only where it reads the string: an ignored key's value it skips unread, and neither runtime
checks it; `message` and `conversation` it reads, and past that length the Java airlock answers the framework's 400
without a `detail` where Python answers its own 400 with the field's detail. Neither writes a line, and no case pins it
(it would be a 100 MB body). Neither runtime bounds a request body's size (Tomcat's `maxPostSize` is for form posts;
Starlette reads the whole body), and Jackson limits neither a document's length nor its tokens. One more difference no
case pins, here and in the open's answer: Python's parser keeps a name given twice with its last value alone, so a value
under the first that is nested past the limit or holds a name past it is read by Python and refused by Jackson, which
reads every value.

A request body's encoding is read as Jackson detects it: UTF-8, UTF-16 or UTF-32, either byte order, with a
byte-order mark or without. In UTF-8, bytes that are no UTF-8 (a continuation byte alone, an overlong form, an
encoded surrogate, a byte that never starts a character, a sequence cut short) are refused wherever they stand, in an
ignored value too: the framework's 400, no line. Both were measured on the Java airlock on 2026-12-03; no case pins
them, and no Java test: Python's `test_chat.py` pins both against that measurement
(`test_given_a_body_in_a_unicode_encoding_java_detects_when_asked_then_answered`,
`test_given_bytes_that_are_no_utf8_anywhere_in_the_body_when_asked_then_400_and_no_line`). One more difference no
case pins: a UTF-16 body holding an unpaired surrogate is Python's 400, no line, where Jackson replaces the surrogate
with U+FFFD and the exchange is answered, with its line; a high surrogate is replaced together with the unit after
it, so one right before its string's closing quote leaves the string open, and Jackson refuses that body too
(measured on Jackson 3.3.0's reader on 2026-12-04).

A lone surrogate written as an escape (`a-lone-surrogate`, `a-lone-surrogate-inside`) is one UTF-16 unit and an
ordinary exchange with its line: that, and only that, the two cases pin. What each runtime then writes was measured
on the Java airlock on 2026-12-03 and is pinned by no Java test: the model is sent its escape (`\uD800`), as Jackson's
UTF-8 generator writes it; the audit line's question, and the conversation's append, carry a `?` in its place, as
Java encodes its text in UTF-8: sealed on a pod with an ingest, on stdout and in the buffer alike (a part's plain
text, `sealing.json`), and in clear on a headless pod's stdout; a pod's own memory keeps it as asked. In Python,
`test_chat.py` pins the clear line's and the append's `?`, `test_audit_sink.py` the `?` in the sealed question on
stdout and in the buffer and in a headless pod's clear line, and `test_clients.py` and `test_bedrock.py` the escape
sent to the model.

## conversations/pod.json

Shared inputs: `airlock` (`space`, `id`, `version`: the served version); `ingest_token`, the version's ingest token,
and `ingest_token_file`, the exact text the runner writes into the token file the pod is given
(`AISOLATE_AUDIT_TOKEN_FILE`): the token with a tab and a space before it, a space and `\r\n` after it. The pod reads
the file for every call and sends its content with every space, tab, CR and LF at its start and at its end removed,
those four characters exactly and nothing else, so `Bearer <ingest_token>`. `user_token` is the raw value of the
admitted person's token, `subject` its `sub`. `waits` are the runner's waits in milliseconds: `connect_ms`,
`open_ms`, `append_ms` and `pauses_ms`, one fewer than the append's attempts. A pod's own waits are 2 s to connect,
3 s for the open's one attempt, 3 s for each of the append's three, with pauses of 200 ms and 1 s; an attempt's wait
bounds it whole, connected, sent and answered, body and all.

A case is `keep` (whether the airlock keeps conversations), `backend` (whether the pod is given the URL,
`AISOLATE_CONVERSATIONS_URL`: the stub's `http://127.0.0.1:<port>/v1/conversations`), `requested` (the id the
request named, `null` for none), `open`, `record` and `append`, which the runner plays in this order: it opens the
conversation for an admitted exchange with `user_token` and `subject`, reads the view a handler would be handed,
then, unless `record` is `null`, records `{at, trace_id, question, answer}` in it as an answered exchange does (`at`
an instant, `trace_id` a string or `null`, `answer` the exchange's JSON answer document as text, the one a caller
asking for JSON receives, or `null` when there is none to keep), and reads the view of the same open again. The pod
never reads inside the document: the cases' documents are a plain answer's, or shorter where a case measures them.

The stub serves `POST /v1/conversations/open` and `POST /v1/conversations/exchanges` and keeps every request it
receives, in order: method, path, body, and every header with every value it was sent (names lower-case). It
answers each one and closes the connection.

- `open`: `{"status", "body"}`, the open's answer, with `headers` beside `Content-Type: application/json` when the
  case has them: a JSON string `body` is sent as its text (`"<html>"` sends `<html>`), any other value as its JSON;
  `"hangs"`: the stub keeps the request and never answers; `"unreachable"`: the runner stops the stub before the
  open, so nothing listens at the URL. Absent: the stub answers 500.
- `append`: one entry for each attempt the stub receives, in order: a status, which it answers with a body of its own
  that the pod does not read, or `"hangs"`; `"unreachable"`: the runner stops the stub after the open, so that the
  attempts reach nothing. Absent, or past its end: the stub answers 500.

`expect`:

- `open_request`: what the stub received for the open, `null` when it received none: `path`, `headers` and `body`.
  Each listed header, by lower-case name, was sent once, with exactly that value; whether listed or not, the open
  carries exactly one `Authorization` and exactly one `AIsolate-User-Token`, so a runner checks every value of a
  header, not its first. `body` is compared as JSON (a key absent is not a key with `null`).
- `view`: what a handler is handed, read right after the open and again after the record, the same both times: `id`
  (the requested id or `default`) and `questions`, in order, each `text` and `at`, the times compared as instants.
  The view is what the open answered: the exchange's own record is not in it.
- `append_requests`: each attempt the stub received for the append, in order: `path` and `body`, compared as JSON;
  each carries exactly one `Authorization`, `Bearer <ingest_token>`, exactly one `Content-Type`,
  `application/json`, and no `AIsolate-User-Token` at all, which the runner checks. Every character beyond ASCII
  in the strings of the expected `body` is in the text of the body the stub received as itself, and that text holds
  no `\uXXXX` escape of it (of either half of a pair, for a character beyond U+FFFF), in either case of hex digit,
  which the runner checks on that text, since comparing as JSON cannot tell. The stub received nothing but
  `open_request` and these.
- `metrics`: a list, each element `{"name", "labels"}`: `name` is `aisolate.conversation.opens` or
  `aisolate.conversation.appends` (Python: `aisolate_conversation_opens`, `aisolate_conversation_appends`), `labels`
  every label of the series, `airlock`, `version` and `result`. The runner asserts that the counter of that name
  with exactly those labels rose by exactly one, and that no other series of either name rose; an empty list: none
  rose.
- `log`: the lines the pod's conversation code logs, in order, each `level` (`WARN` is Python's `WARNING`) and
  `message`; a message ending in `<class>` ends in an exception's class name there, each runtime its own
  (`ConnectException`, `ConnectError`).
- `within_ms` (`open-hangs`, `open-ticket-of-inner-spaces`): the open returned within that many milliseconds.
- `append_attempts` (`append-unreachable`): the attempts made, which reach nothing: the record lasted at least the
  sum of the first `append_attempts - 1` pauses.

Whatever the case, the runner's captured output holds neither token, the ticket of the open's answer, the
requested id, the recorded question, the recorded answer nor any question of the open's answer; and every case
runs with a proxy the
process is configured with, which the pod never uses: the person's token goes to the configured URL and nowhere
else. The Java runner installs a default `ProxySelector` that records what it is asked and checks it was asked
nothing; a Python runner points the environment's proxy variables (`HTTP_PROXY`, `ALL_PROXY` and their lower case,
`NO_PROXY` unset) at an address that records what reaches it.

A question's `at` is usable when the whole string matches this grammar, ASCII digits only:

```
(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}T([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9](\.[0-9]{1,9})?(Z|[+-]((0[0-9]|1[0-7]):[0-5][0-9]|18:00))
```

and two conditions hold: its date exists (month 01 to 12, the day within its month, 29 February in a leap year
alone), and the instant it names, its time less its offset, lies within `0001-01-01T00:00:00Z` to
`9999-12-31T23:59:59.999999999Z`, both included. In words: a year of four digits from 0001 to 9999, an upper-case
`T`, the time with its seconds, 00 to 59, a fraction of one to nine digits or none, and an upper-case `Z` or an
offset `±HH:MM` of 18 hours at most. An `at` that fails any of the three makes the open's answer unusable, as any
other malformed entry does: an empty conversation, nothing appended, nothing thrown. The pattern and the two
conditions decide, and no parser's leniency does: a runtime checks them itself, whatever its parser would take. The
`open-question-time-…` cases pin readings a lax parser gets wrong, and the instants just outside each end; the
usable ones pin an offset, six fraction digits, and the instants just inside each end. A runtime
may keep a time to the microsecond: the backend writes milliseconds.

Pinned: an airlock that keeps none calls nothing and records nothing, the URL set or not; the open is one attempt,
`POST <url>/open` with `Authorization: Bearer <ingest token>`, `AIsolate-User-Token: <the person's token>` and
`Content-Type: application/json`, its body `{"space", "airlock", "version", "conversation"}`, `conversation` left out
when the request named none; the conversation is opened only by a 200 whose body is a JSON object holding a `ticket`
that is a non-blank string, `questions` that is a list, each element an object whose `text` is a string and whose `at`
is a string usable by the three rules above: the pattern, a date that exists, an instant within the years 0001 to
9999, and `max_answer_bytes` that is a JSON integer from 0 to 2147483647 (H2). A whole number in any other form does
not count: not a string holding one, not a boolean, which Python's `bool` would pass for an `int`, and not a number
written with a fraction or an exponent, `64.0` and `1e2` included, whatever its value
(`open-answer-limit-not-whole-…`); an answer without it is not C2's
either (`open-no-answer-limit`). A ticket is blank when it is empty once every space, tab, CR and LF at its start and
at its end is removed, those four characters exactly, as for the token file: a ticket of U+00A0 alone, which Python's
`str.strip()` removes, or of U+3000 alone, which Java's `String.isBlank()` calls blank, is a ticket. Telling takes
time in proportion to the ticket's length, whatever it holds: `open-ticket-of-inner-spaces` holds a run of 200,000
spaces between two letters, which a pattern for the trailing ones (`[ \t\r\n]+\z`) takes about a minute over. Keys the
answer holds that the pod does not know are ignored, and the answer's `conversation` is not read: the view's id is the
one asked for; the view holds the answer's last 20 questions in its order. Anything else is an empty conversation to
which nothing is appended, counted `refused` for a 401 and `unavailable` otherwise, and logged by the status (a 200
that is not C2's: `200`) or the exception's class; a redirect is not followed, since it would carry the person's token
to wherever it points. An append is `POST <url>/exchanges` with the ingest token and no person's token, its body
`{"ticket", "at", "trace_id", "question", "answer"}`: the open's ticket, `at` written as the audit line's `ts`
(`2026-12-03T10:18:00Z` when its millisecond is 0), `trace_id` as recorded, `null` included, the question, and the
answer as recorded, a JSON string holding the document, or `null` when the record has none or its UTF-8 is longer than
the open's `max_answer_bytes`, counted in bytes and not in characters (`answer-at-the-limit`, `answer-over-the-limit`,
`answer-limit-…`): the question is sent either way, and the backend checks the size again. The body holds every
character beyond ASCII as itself (`answer-beyond-ascii`, its question ASCII so that its answer alone holds any): the
backend reads at most 1 MiB and twice its own limit of
an append, since a JSON string at most doubles a compact document whose characters beyond ASCII are themselves, and an
escape would make a two-byte character six. A 200 or a 201 stores it; a 5xx, a network failure or a wait run out is
tried again, up to three attempts with the one body; anything else is not; given up, it is counted `failed` once and
logged by the last status or exception's class. `conversation_opened … questions=<n>` counts the questions of the
view.

The open's answer is read as `BackendConversations` reads it, decoded to text and then read by Jackson 3.3.0 within the
same limits as the request, measured through it on 2026-12-03, and an answer past one is unusable, counted and logged as
any other (`200`): a number of more than 1,000 digits under any key (`open-number-of-…`); nesting past 500 levels, the
answer's own object counted (`open-nested-…`); a name of more than 50,000 UTF-16 units, escapes decoded
(`open-name-of-…`: units here, where a request's names count UTF-8 bytes, since Jackson reads the answer as text) or
holding a lone surrogate (`open-name-with-a-lone-surrogate`); a string of more than 100,000,000 units; and a byte-order
mark at its start (`open-byte-order-mark`: Java keeps it in the decoded text and its reader refuses it). Within the
digits, a number is taken whatever its value: `open-number-with-a-huge-exponent` holds `1e9999999999999999999` under a
key the pod does not know, which Jackson takes and Python's `Decimal` refuses (`InvalidOperation`), so the Python
runtime keeps every number of the answer as its source text, as its reader of the request does. These cases
send the answer as a string, so that each runner's own reader can still read this file. What no case can say, since a
case's body is always sent as valid UTF-8: the answer is decoded as Java decodes it, a malformed sequence replaced by
U+FFFD and never refused, an encoded surrogate (`ED` then `A0` to `BF`) one sequence where Python's `replace` would take
each byte; the Python runtime follows Java there (measured alike on 200,529 byte strings). A string past 100,000,000
units is no case either, being 100 MB. One difference no case pins: Java decodes in the charset a `charset` parameter of
the answer's `Content-Type` names, Python always in UTF-8; the backend sends none.

`in_process`, for an airlock that keeps conversations in a pod without the URL: `steps`, run in order on one pod,
each one of three:

- `{"open": {"subject", "requested"}, "as"?, "expect_view"}`: the conversation opened for a person's token with that
  `sub` and `user_token` as its value, its view checked as `view` above; `as`, when present, names the open for a
  later `view` step.
- `{"view": "<name>", "expect_view"}`: the view of the open named so, read again now, after the steps since.
- `{"record": {"at", "trace_id", "question", "answer"}}`: recorded in the conversation the last open step opened.
  The answer is taken and not kept, a document or `null` alike: the pod's own memory recalls questions alone, and
  nothing in the pod reads an answer.

`expect_requests`: a count, the number of requests the stub, never given to the pod, received over the whole
script (`0`); `expect_metrics`: as `metrics` above, over the whole script (`[]`). Pinned:
each person's conversations are kept by their subject and the id, `default` for none named, apart from every named
one; a view is the conversation as it stood at its open, and a later record, in that conversation or through that
very open, does not change it (the `view` steps); the last 20 questions are kept; nothing is called, counted or
logged. A full memory (1,000 conversations) drops the one whose last record is oldest; the Java runtime's
`InProcessConversationsTest` and the Python runtime's `test_in_process_conversations.py` each pin that, that eight
records of one conversation at once are all kept, and that a view stays as it was opened.

## conversations/history.json

Shared inputs: `airlock`, the version the pod serves (`space`, `id`, `version`, and its airlock's `roles` and
`callers`; no machine clients); `persons`, the claims of two persons' tokens (`sub`, `email`, `azp`, and `roles` at
`realm_access.roles`): `admitted`, whom the airlock admits by a role, and `not-admitted`, who holds none of its roles;
`draft_testers`; `backend_marker`; `ingest_token`, the version's ingest token, which the runner writes into the token
file the pod is given (`AISOLATE_AUDIT_TOKEN_FILE`), as it is; and `waits`, the pod's waits in milliseconds,
`connect_ms` and `history_ms`, one attempt's whole wait, body and all. A pod's own are 2 s to connect and 10 s for a
history request (decision 15).

A case is `person`, `keep` (whether the airlock keeps conversations), `backend` (whether the pod is given the URL,
`AISOLATE_CONVERSATIONS_URL`: the stub's `http://127.0.0.1:<port>/v1/conversations`), `request`, `backend_answer` and
`expect`. `person` is the bearer the runner sends: `admitted` and `not-admitted`, a valid token with that person's
claims, as the runtime's token check admits it (the Java runner signs it with a key whose JWKS it serves as the
issuer's, as for `admission/token.json`); `not-a-tester`, the `admitted` person's token, the served version then being
a draft whose testers are `draft_testers`, which do not list that person; `invalid`, the bearer `not-a-token`; `none`,
no `Authorization` header. Every other case's version is no draft. `request` is `method`, `path` (what follows the
version: `/conversations` or `/conversations/<id>`) and `query` (the text after `?` as sent, `null` for none), with
`space` or `version` where the request names another than the served one; the runner sends it to
`/v1/spaces/<space>/airlocks/<airlock.id>/versions/<version><path>` with no body.

The stub serves the backend's history and keeps every request it receives: method, raw path, raw query, every header
with every value (names lower-case) and the body. `backend_answer` is `{"status", "body"}`, a JSON string `body` sent
as its text and any other value as its JSON, no body when absent (a 204's); `"hangs"`: the stub keeps the request and
never answers; `"unreachable"`: the runner stops the stub before the request. Absent: the stub answers 500. Each
refusal's body holds `backend_marker` in its `instance`, a path ending in an id no request names, as the backend's
own refusals hold the path they were asked at.

`expect`:

- `status`: the pod's status.
- `body`, for a 200 alone: the bytes of the pod's body, compared byte for byte with the UTF-8 of this text, which is
  the backend's body as it came, its spacing and its escapes included (`read`, `read-unicode`); the answer's
  `Content-Type` is `application/json`.
- `backend_request`: `null`, the stub received nothing; else the one request it received: `method`, `path` (raw),
  `query` (raw, its keys in that order) and `headers`, each listed header sent once with exactly that value,
  `<the person's token>` standing for the bearer the runner sent. The request has no body.
- `no_store`: `true` in every case: the answer carries `Cache-Control` with the directive `no-store`, refusals and the
  401 of the token check included. A runner checks it on every case, whatever the case says, since H4 asks it of
  every answer.
- `log`: the lines the pod's conversation code logs, in order, as in `pod.json` (`<class>` an exception's class).
- `within_ms` (`hangs`): the pod answered within that many milliseconds.

Whatever the case, the runner also checks that no handler was resolved or ran, that no audit line was written, that
the model was never asked, that the pod's answer does not hold `backend_marker`, and that its captured output holds
neither the person's token, nor the ingest token, nor `backend_marker`, nor the id the request's path named (but
`default`, a word any line may hold).

Pinned, in this order, the first that fails answering: a valid token (401, the token check's own answer); `limit`
absent or 1 to 100 written `[1-9][0-9]{0,2}`, then `cursor` absent or `[A-Za-z0-9_-]{1,200}` (400), each matched
against the whole value; the version is the one served, in that space (404); admission, the roles, callers and
clients and a draft's testers, as a question's (403); the airlock keeps conversations and the pod has the URL (404);
for a request naming one, the id is `default` or matches `[A-Za-z0-9_-]{8,64}` (404). A key given twice is refused,
neither value taken (`limit-twice`, `cursor-twice`), and so is a key with an empty value (`limit-empty`); a key the pod
does not read is ignored, `version` and `space` included, and so are `limit` and `cursor` on a delete, which takes
neither (`delete-with-a-limit`). Only then is the backend asked, once: `GET` or `DELETE`
`/v1/conversations/<space>/<airlock>[/<id>]` at the configured URL, the query built by the pod itself, `version` the
served one, then `limit` and `cursor` each when the person gave it, as given; `Authorization: Bearer <ingest token>`
and `AIsolate-User-Token: <the person's token>`. What it answers decides the pod's answer (H6): 200, the body as it
came; 204; 400, 400; 401, 401; 404 or 409, 404; anything else, nothing within the wait or nothing at all, 503 and one
WARN line, `conversation history not served for <space>/<airlock>: <the backend's status, or the exception's class>`.
No body of the backend's but a 200's reaches the person or a log line: the pod's other answers are problem documents of
its own, whose `detail` no case pins. A history request writes no audit line and asks for no audit key (decision 2),
and its 403 is logged by the route it matched, never the path, which holds the id.

## documents/borrowed-tools.json

Shared inputs: `base`, the documents by file name, each as its YAML text; `version`, the name of the
`AirlockVersion`'s file, whose text ends inside its `spec`, with no `tools` and no `jar`. A case: `block`, the text
appended to the version's, its indentation included (its `tools`, and its `jar` when it has code), and `expect`. The
runner appends the block, writes every file and loads the directory. `expect` is one of three: `own` and `borrowed`,
what the loader reads for `AirlockVersion hr-v1` (Java `ownTools()` and `borrowedTools()`, Python `own_tools` and
`borrowed_tools`), its own tools as written and its borrowed ones as `[airlock, tool]` pairs, each in its order;
`problems`, the loader's exact lines in any order, each as many times as it is told; or `refused: true`, where the
loader refuses the document and each language says so in its own words (`own-tool-the-code-lacks`: Java `spec.tools
read_all is not a tool of this version's code`, Python `spec.tools read_all not in the code`).

Pinned: a name in `spec.tools` that holds a `/` is a borrowed tool, `<airlock>/<tool>`, never a tool of the version's
own code. The code's rules read the own tools alone: `lists tools or handlers but has no jar` is told for a version
without code that lists an own tool or a handler, so a version without code may list borrowed tools, and a borrowed
tool the jar lacks is no problem. Both lists keep the order of `spec.tools`; a tool of one name from two airlocks is
two borrowed tools, and an own tool and a borrowed one of one name are two tools. `spec.tools` keeps the checks every
version's names get (blank, with a space, twice: `lists hr-contracts/read_headcount twice`,
`"hr-contracts/read headcount" has a space in it`); then a name that holds `/` and is not one `/` with an airlock id
under the slug rule before it, the whole id, and a tool after it that is not blank (Java's `String.isBlank`), is told
once as `spec.tools <name> is no borrowed tool: write it as <airlock>/<tool>`: nothing before the slash, nothing after
it, two slashes, an airlock id in another case, a slash alone. A name the space check tells is still a borrowed tool
when it parses, so it gets that one line; a name listed twice gets `lists <name> twice` and that one line, never one
per time it is listed (`malformed-name-twice`). Every line starts `<file>: AirlockVersion <name>: `. Whether the
lending airlock exists, lends that tool and lends it to this airlock is the controller's to tell: the loader never
refuses a borrowed tool for it. A gateway that lists a borrowed tool is refused as one that lists any tool
(gateway.json, `beside-a-borrowed-tool`).

What reads which list: the pods' tools are the own ones alone (`AirlockDefinition.from`, both `PolicySource`s, the
Python airlock's `version_of`), so no pod takes a borrowed name for a tool of its own, at its door or at its MCP
server; discovery (`DiscoveredAirlock`) lists `spec.tools` as written, a borrowed tool in its documents' form. Those
are pinned by each runtime's own tests, not by this file.

## documents/connector.json

Shared inputs: `base`, the documents by file name, each as its YAML text: the Airlock `archive` defines two tool
servers, `archive` and `ledger`; `version`, the name of the `AirlockVersion`'s file, whose text ends inside its `spec`
after `airlock` and `version`. A case: `fragment`, YAML as it stands in that document, its indentation included, and
`expect`. The runner appends the fragment to the version's text, writes every file and loads the directory. `expect`
is one of three: `connector` with `tools`, what the loader reads for `AirlockVersion archive-v1`, its block as
`{"toolServer"}` (`null` for a chat version) and its tools as written, in their order, compared as JSON; `problems`,
the loader's exact lines, compared as a set; or `refused: true`, where the loader refuses the document and each
language says so in its own parser's words (a `connector` or a `toolServer` of another shape, an unknown or repeated
key). `connector: ~` is refused in two ways: Java's reader takes the tilde for a text where the block stands, while the
Python loader, whose YAML 1.1 reads null, takes the key for a connector and refuses it with the rule's sentence
`spec.connector.toolServer is required`.

Pinned: the key makes the connector, as it makes a gateway: `connector` with nothing under it, `{}` or a blank
`toolServer` is a connector that names no tool server (`spec.connector.toolServer is required`), never a chat version,
while one of a no-break space, not blank to Java's `String.isBlank`, is looked up (`tool-server-a-no-break-space`), and
a tilde, null to a YAML 1.1 reader and a text to Java's, is refused either way (`connector-tilde`). The tool server is
one its airlock defines (`spec.connector.toolServer <id> is no tool server of this airlock`). A connector has no model,
no prompt, no stage, no code, is never a draft and is no gateway: beside its block, `llm` (written), `llms` (an entry),
`prompt` (written, even blank), `preLLM` or `postLLM` (a handler), `jar` (written), `draft` and `gateway` (the key, even
with nothing under it, which Java's reader takes for an empty block: `beside-a-draft-with-nothing-under-it`,
`beside-a-gateway-with-nothing-under-it`) are each told, in that order, as `spec.connector: a connector has no <field>`;
an empty list is no field, since the backend writes empty handler and model lists on every version. A version with both
blocks is judged as a connector alone: the gateway's own lines are not told (`beside-a-gateway`). A connector lists at
least one tool (`spec.tools: a connector lists at least one tool`), and every distinct name with a `/` is told once, in
list order, as `spec.tools: <name> is a borrowed tool: a connector borrows nothing`, whatever its form: the borrowed
tools' rule of form (`borrowed-tools.json`) does not run for a connector (`a-malformed-slash-name`). Still told for a
connector: the names every version's tools are held to (`spec.tools lists search_minutes twice`, `spec.tools "search
minutes" has a space in it`), each own model's lines, a draft's own lines (`draft: {}`, and `draft:` with nothing under
it, also give `spec.draft.testers is required`) and the version's identity. Not told: `spec.llm is required`,
`spec.prompt is required`, `lists tools or handlers but has no jar`, the code's other lines and the gateway's rule.
Every line starts `<file>: AirlockVersion <name>: `.

Not a case here: a scalar the two readers take differently, since a shared case cannot pin a reading the two do not
share. Java's reader takes any scalar where a string stands for text, a whole number as written (`-0` as `0`) and a
decimal as its value (`1.50` as `1.5`, `1e3` as `1000.0`), and only `null`, or nothing, for null; the Python loader's
YAML 1.1 takes numbers, booleans, `~`, `Null` and `NULL` for what they spell, and `1e3` for text. As the `toolServer`, a
whole number, a decimal or a boolean is text to Java, looked up among the tool servers, and refused by the Python loader
(`spec.connector.toolServer must be a string`); `1e3` is looked up in both, as `1000.0` and as `1e3`; `~`, `Null` and
`NULL` are looked up by Java and told as missing by the Python loader (`is required`). Beside the block, `~`, `Null` or
`NULL` as `llm` or `prompt` is a text to Java, so a field written, which it tells as any field beside a connector
(`spec.connector: a connector has no llm`); as `jar`, `llms`, `preLLM` or `postLLM` it is a text where a block stands,
which Java's reader refuses; as any of the six it is no field to the Python loader, which loads the connector. As
`draft`, `gateway` or `tools`, both refuse. None of this opens anything: a Python pod refuses every connector, so only
Java's reading serves one.

## documents/draft.json

Shared inputs: `base`, the documents by file name, each as its YAML text; `version`, the name of the
`AirlockVersion`'s file, whose text ends inside its `spec`. A case: `draft`, the text of a draft block as it stands
in that document, its indentation included (`null`: the version has none), and `expect`. The runner appends the
block to the version's text, writes every file and loads the directory. `expect` is one of three: `testers`, what
the loader reads for `AirlockVersion hr-v1` (`null` for a version that is no draft, `[]` for a draft nobody can
ask, else the list as written, in its order, never folded); `problems`, the loader's exact lines, compared as a
set; or `refused: true`, where the loader refuses the document and each language says so in its own parser's words
(a `draft` or a `testers` of another shape, `draft: ~` (`draft-tilde`), an entry of another shape, a number, a list
or a null among the testers, an unknown or repeated key).

Pinned: the key makes the draft, whatever stands under it, because a draft read as a version that is no draft
would answer everyone its airlock admits. So `draft` with nothing under it, `null`, `{}`, or `testers` with nothing
under it is refused with `spec.draft.testers is required`, never read as no draft, and so is every other shape, a
key in another case and a `draft` outside the `spec` (refused, in the parser's words). `testers: []` is a draft
with an empty list, not `null`. An entry is refused when it is blank (`must not contain a blank e-mail`), has a
space (`"<entry>" has a space in it`), has no `@` (`<entry> is no e-mail`, so `*` is no wildcard) or is listed
twice (`lists <entry> twice`); every problem of a list is told. Blank is Java's `String.isBlank` and a space is
Java's `\s`, which are not Python's `str.strip()` and `\s`: a no-break space is neither to Java, an em space is
blank and no space. A repeat is told once the letters `A` to `Z` of both entries are lower-cased and nothing else,
as admission compares them (see admission/airlock.json), so two entries that differ in a capital outside `A` to
`Z`, or in the Kelvin sign for a `k`, are two testers and load as written. The letters outside ASCII are JSON
escapes.

Not a case here: a file that holds U+0085, U+2028 or U+2029 as itself. Java's YAML 1.2 reads the character; the
Python loader, whose YAML 1.1 would end a line there and read another document, refuses the file.

## documents/gateway.json

Shared inputs: `base`, the documents by file name, each as its YAML text; `version`, the name of the
`AirlockVersion`'s file, whose text ends inside its `spec` after `airlock` and `version`. A case: `fragment`, YAML as
it stands in that document, its indentation included, and `expect`. The runner appends the fragment to the version's
text, writes every file and loads the directory. `expect` is one of three: `gateway`, what the loader reads for
`AirlockVersion llm-gateway-v1`, `{"models", "onBehalfOf"}` compared as JSON (`null` for a chat version); `problems`,
the loader's exact lines in any order, each as many times as it is told (a model listed three times is one line);
or `refused: true`, where the loader refuses the document and each language says so in its own parser's words (a
`gateway`, a `models` or an `onBehalfOf` of another shape, a null entry, an unknown or repeated key).

Pinned: a version is a chat version or a gateway. Beside a `gateway` block, `llm`, `prompt` (present, even blank),
`tools` (a borrowed one, `<airlock>/<tool>`, among them), a handler list under `preLLM` or `postLLM`, and `jar` are
each told as `spec.gateway with spec.<field>: a version is a chat version or a gateway`; an empty list is no field,
since the backend writes `tools: []` and empty handler lists on every version. A gateway is never a draft, and a draft
beside one still gets the draft's own lines (`draft: {}` also gives `spec.draft.testers is required`); so do the names
every version's tools and handlers are held to (`spec.tools "read records" has a space in it`). Its `models` are at
least one, ids under the rule of model ids, the whole id (one ending in a line break is against it), from the
catalogue its airlock sees (the global models, its space's, its airlock's and its own, as `llm/catalog.json` merges
them), each told once when listed twice, and kept as written, in their order. `onBehalfOf` is an airlock's machine
clients' rule: exact client ids, so `*` is refused, never read as any client; absent or with nothing under it, it is
the empty list. The key makes the gateway, as it makes a draft: `gateway` with nothing under it, `{}`, or `models`
with nothing under it is a gateway without its models, never a chat version.

A number among the `models` or the `onBehalfOf` clients is read as written, as Java's reader reads any scalar where a
string stands: `onBehalfOf: [7]` is the client `7` (`on-behalf-of-a-number`), `models: [7]` the id `7`, looked up
(`model-a-number`). The Python loader keeps a whole number's text, so `010`, `0x1F`, `1_000`, `+7` and `1:30` read
as written in both. Other scalars Java also reads as text, `true`, `yes`, `1.50` (Java: `1.5`) and `~`, which this
reader's YAML 1.1 reads as a boolean, a decimal or null, the Python loader refuses: a client list the two read
differently would let a client name the person in one runtime only. Not every such scalar is refused: `1e3` is text
to the Python loader and `1000.0` to Java's, and `-0` keeps its text in Python while Java reads `0`, so those two
still read differently. A Python pod refuses a gateway, so no admission reads these lists. No case pins those.

## documents/lending.json

Shared inputs: `base`, the documents by file name, each as its YAML text; `airlock`, the name of the `Airlock`'s
file, whose text ends after its `access` block, inside its `spec`. A case: `lending`, the text of the airlock's lending
block as it stands in that document, its indentation included (empty: the airlock has none), and `expect`. The runner
appends the block to the airlock's text, writes every file and loads the directory. `expect` is one of three: `to`,
the entries the loader reads for `Airlock hr` (Java the `lending()` of its spec, Python the `lending` of version
`hr/v1`), each `{space, airlock, tools}`, `[]` when it lends nothing, with `version` beside it when the case pins the
block's version; `problems`, the loader's exact lines, compared as a set; or `refused: true`, where the loader refuses
the document and each language says so in its own words (a block, a `to`, an entry or a `tools` of another shape, a
null tool, an unknown or repeated key, the block misspelt or outside the `spec`).

Pinned: absent, with nothing under it, `{}`, a `version` alone or an empty `to`, the airlock lends nothing and nothing
is refused, so every Airlock written before the block reads as one that lends nothing. Entries and their tools are kept
as written and in their order, never sorted. Once `to` has an entry, `version` is required (`spec.lending.version is
required`), and a `version` is always a version label (`spec.lending.version <v>: <the label rule>`), with no entry
too, where it is the block's one line (`malformed-version-and-no-entry`). An entry's `space` and `airlock` are
required and are slugs, the whole id (`spec.lending.to[<i>].space <s>: <the slug rule>`, the same for `airlock`); an
airlock cannot lend to itself (`spec.lending.to[<i>].airlock <a> is this airlock: an airlock cannot lend to itself`),
nor stand in two entries, whatever their spaces (`spec.lending.to lists <a> twice`, once per airlock, in list order),
so what it is lent never depends on which entry is read. Its `tools` are at least one (`needs at least one tool`),
held to the names every version's tools are held to (`Names.problems`, Python `_name_problems`: blank, with a space,
listed twice), none with a `/` anywhere (`<t> is a borrowed tool: no tool is lent onward`: a borrowed tool is never
lent again) and no `*` (`* is no wildcard: list each tool`), which would lend tools nobody named. Every line starts
`<file>: Airlock <name>: `, and every problem of the block is told. A pattern takes the whole value, as Java's
`matches()` and Python's `fullmatch` take it, so a version or a space with an underscore after it is refused
(`version-with-a-trailing-underscore`, `space-with-a-trailing-underscore`); blank is Java's `String.isBlank`, so a
space or an airlock id of a no-break space is refused by the slug sentence in both languages, never as missing
(`space-a-no-break-space`, `airlock-with-a-no-break-space`). The loader checks the block alone: a version that cannot
lend, a tool it lacks or a borrowing airlock not in the named space is the controller's to tell, and lends nothing or
less.

Not a case here: a scalar that is no string (a number, a boolean, a null) where a string stands, since a shared case
cannot pin a reading the two do not share. Java's reader reads it as text, a decimal as its value (`1.50` as `1.5`,
`1e3` as `1000.0`) and `~`, `Null` and `NULL` as the text they spell. The Python loader refuses a whole number, a
decimal or a boolean (`7`, `1.50`, `true`) as `must be a string`, and reads `~`, `Null` and `NULL` as null, which it
tells as missing (`spec.lending.version is required`, a blank tool name). Not every such scalar is refused: `1e3` is
text to the Python loader and `1000.0` to Java's, so a `version` of `1e3` loads in the Python loader alone and a tool of
`1e3` loads in both, read differently; a tool of `~` loads in Java alone. None of this opens anything: the pods are
served the Airlock without its lending block, so only the controller's reading, Java's, decides what is lent.

## documents/tool-callers.json

Shared inputs: `base`, the documents by file name, each as its YAML text; `airlock`, the name of the `Airlock`'s
file, whose text ends inside its `spec`. A case: `access`, the text of the airlock's access block as it stands in that
document, its indentation included, and `expect`. The runner appends the block to the airlock's text, writes every
file and loads the directory. `expect` is one of two: `tool_callers`, the list the loader gives for `Airlock hr`
(Java `Configuration.accessOf("hr").toolCallers()`, Python the `access` of version `hr/v1`), with `clients` beside it
when the case pins the machine clients too; or `error`, the loader's one problem, exactly.

Pinned: absent or empty, no client may call the tools, so every Airlock written before the field reads as one whose
door is closed; a list is kept as written and in its order, never sorted. Client ids are matched exactly against a
token's `azp`, so the list is refused as `clients` is (`Names.clientProblems`, Python `_client_problems`), under
`spec.access.toolCallers`: a blank id (`must not contain a blank client id`), one with a space (`"<id>" has a space in
it`), one listed twice (`lists <id> twice`), and `*` (`* is no wildcard: list each client id`), which would open the
tools to clients nobody named. A client among the machine clients and the tool callers at once is kept in both: each
list is read on its own. The field is left out of a rendered document when empty (`@JsonInclude(NON_EMPTY)`), so an
airlock without it renders, and hashes to a revision, as before: the controller's `RendererTest` holds that.

## documents/tool-servers.json

Shared inputs: `base`, the documents by file name, each as its YAML text; `airlock`, the name of the `Airlock`'s file,
whose text ends after its `access` block, inside its `spec`. The chat version `archive-v1` is there so that the Python
loader, which reads an Airlock through a version, reads it. A case: `toolServers`, the YAML appended to the airlock's
text, its indentation included (empty: the airlock has none), and `expect`. The runner appends it, writes every file
and loads the directory. `expect` is one of three: `toolServers`, the entries the loader reads for `Airlock archive`
(Java the `toolServers()` of its spec, Python the `tool_servers` of version `archive/v1`), each `{id, url, audience,
clientId, secretRef}` as read, `null` for a field left out, in their order, `[]` when it defines none; `problems`, the
loader's exact lines, compared as a set; or `refused: true`, where the loader refuses the document and each language
says so in its own parser's words (a list, an entry or a field of another shape, an unknown key, `clientSecret`
among them, a repeated key, the list outside the `spec`). An entry with nothing after its dash
(`entry-with-nothing-after-its-dash`) is a null, which Java's reader refuses; the Python loader, whose schema check lets
a null entry through, tells it in that check's words, `spec.toolServers[<i>] must be an object`.

Pinned: absent, with nothing under it or empty, the airlock defines no tool server, and an absent list is written back
without the key, so every Airlock written before the field keeps its revision. Entries are kept as written and in their
order, never sorted. Each entry is checked in the order `id`, `url`, `audience`, `clientId`, and every problem is told,
each naming its entry by its index (`spec.toolServers[<i>]`). An `id` is required, under the rule of data source ids,
the whole id (`spec.toolServers[<i>].id <id>: <the rule>`; one ending in a line break is against it and named as
written, `id-ending-in-a-line-break`), and defined once (`is listed twice`, on the later entry): the three are one
chain, the first that holds. A `url` is required; then one holding `@`, `?` or `#` is told as `spec.toolServers[<i>].url
must hold no user, no query and no fragment`; then it must match `^(https?)://([A-Za-z0-9.-]+)(:[0-9]{1,5})?(/[!-~]*)?$`
whole, as Java's `matches()` and Python's `fullmatch` take it, never a `$` that also matches before a final line break
(`url-ending-in-a-line-break`), and with `http` its host, lower-cased in ASCII, must end in `.svc` or `.cluster.local`,
else `spec.toolServers[<i>].url must be https, or http for a service inside the cluster`: the scheme is lower case, a
host named `svc` does not end in `.svc`, an IPv6 literal is refused (the egress map names hosts), the path is printable
ASCII without a space (a no-break space is none), a port has one to five digits. These three are a second chain. None
of these sentences echoes an address, since one can carry a password (`a-user-and-password`); a parser's refusal of a
scalar where an entry stands can quote the scalar, as for every record (Java's reader names `'archive'` in
`entry-a-string`). An `audience` is required. A `clientId` left out is AIsolate's own; written, it is neither blank nor
holds a space, a tab, a line feed, a vertical tab, a form feed or a carriage return (Java's `\s`), else
`spec.toolServers[<i>].clientId must be a client id without spaces; leave it out for AIsolate's own`. `secretRef` is not
the loader's to require: the backend sets it in the airlock's form, and the controller requires it for the tool server a
connector names. No document holds the secret itself (`the-secret-itself`). Blank is Java's `String.isBlank` and a space
Java's `\s`, and a no-break space is neither: an `id` or a `url` of one is told by its rule, never as missing
(`id-a-no-break-space`, `url-a-no-break-space`), and an `audience` or a `clientId` of one, or a `clientId` holding one,
loads as read (`audience-a-no-break-space`, `client-id-a-no-break-space`, `client-id-with-a-no-break-space`). Every line
starts `<file>: Airlock <name>: `.

Not a case here: a scalar the two readers take differently, since a shared case cannot pin a reading the two do not
share. Java's reader takes any scalar where a string stands for text, a whole number as written (`-0` as `0`) and a
decimal as its value (`1.50` as `1.5`, `1e3` as `1000.0`), and only `null`, or nothing, for null; the Python loader's
YAML 1.1 takes numbers, booleans, `~`, `Null` and `NULL` for what they spell, and `1e3` for text. The Python loader
refuses a whole number, a decimal or a boolean (`7`, `010`, `-0`, `1.50`, `true`, `yes`) as `must be a string`, where
Java reads its text and holds it to the field's rule, so most such values load in Java alone. An `id` of `1e3` loads in
the Python loader and is refused by Java's rule (`id 1000.0: ...`); an `audience`, a `clientId` or a `secretRef` of
`1e3` loads in both, read differently. `~`, `Null` and `NULL` are text to Java and null to the Python loader: an
`audience` of one loads in Java and is required in Python; a `clientId` or a `secretRef` of one loads in both, Java
reading the text and Python none; an `id` or a `url` of one is refused by both, in other words. Nor `toolServers: ~`:
Java's reader takes the tilde for a text and refuses it, while the Python loader reads null, which defines none, as
`lending: ~` already reads differently. None of this opens anything. The controller serves a chat version its Airlock
without `toolServers`, and a Python pod refuses every connector, so only Java's reading serves a tool server. And in the
controller's canonical YAML, which every pod is served, a text YAML 1.1 would take for a boolean or null is quoted, so
both read it alike, while one that looks like a number is written bare: the Python loader refuses a whole number or a
decimal (`7`, `1.5`) rather than reads it otherwise, and reads a bare `1e3` as the same text.

## door/door.json

Shared inputs: `token` (`issuer`, `audience`); `public_url`, the pod's public URL, which a 401's challenge names;
`version`, the version the pod serves (`space`, `airlock`, `version`,
`revision`, `roles`, the space's and the airlock's together, `callers`, `clients`, `toolCallers`, `tools`);
`tool_server`, the version's MCP server: `tools`, what it lists and in that order, each with `name`, `description` and
`inputSchema` (one of them, `read_all_records`, the version does not list, the version lists one, `count_records`,
that the server does not, and one, `read records`, has a name outside MCP's tool-name grammar), and `answers`, per tool
its answer to a `tools/call`: `text`, `isError` and `_meta` (`null`: none) make the MCP result, or `status` alone makes
the server answer the HTTP request with that status and no result; `limit` (`callsPerMinute`, `pods`), the pod's two
settings.

A case: `claims`, signed into the bearer (RS256 with a key the issuer's JWKS holds, `iss` the issuer, `aud` the audience,
`iat` now, `exp` five minutes on; roles at `realm_access.roles`); optionally `toolCallers`, `testers` or `tools`,
replacing the version's (`testers` makes it a draft), `answers`, laid over the server's tool by tool, and
`listing.status`, the HTTP status the server answers every `tools/list` with; and `requests`. The requests are posted
in order, within one second, so no window of the limit moves between them, to
`POST /v1/spaces/<space>/airlocks/<airlock>/versions/<version>/mcp` with `Content-Type: application/json`,
`Accept: application/json, text/event-stream` and the bearer. A request is its `body`,
a text sent as its UTF-8 bytes, or `body_base64`, the bytes themselves, which only `not-utf8` uses, since its bytes are
no text; `pad_to`, when given, the bytes padded with spaces to that many; `headers`, when given, sent besides, each
replacing the default of its name, a `null` leaving it out (the bearer's `Authorization` included); `method`, when
given, sent instead of `POST`, a `GET`, a `DELETE` or an `OPTIONS` without a body; and `expect`:

- `status`, always. A 202 has an empty body.
- `body`: the exact JSON-RPC response the door writes itself, compared in its key order: `jsonrpc`, `id`, `error`
  (`code`, `message`). Every 400 has `"id": null`, the protocol header's included.
- `detail`: a problem document's `detail`, `forbidden` (403) or `unknown airlock` (404). The rest of the document is
  each runtime's: Java writes `title` and `status`, Python `type` and `instance` besides, a difference no case pins.
- `problem`: the whole problem document, compared as a value, for what the door refuses before the body is read, the
  same document in both runtimes; `headers`: response headers, each with its value.
- `result`: an `initialize` result, compared as a value; `tools`: the names a `tools/list` answers, in order; `call`: a
  call's result, its one content's `text` byte for byte, `isError`, and `structured`, true when `structuredContent` is
  the text's parse, compared as a value, false when it is absent. A result has no `_meta`. An answer of the MCP
  server's (`result`, `tools`, `call`) carries the request's `id`.
- `relayed`: the one `tools/call` the MCP server received while the request ran, its `name`, `arguments` and `_meta`
  compared as values; absent when it received none.
- `line`: the one audit line the request left, clear (the pod has no ingest), as the pod prints it, in UTF-8, where
  an unpaired surrogate is `?`; without `ts`, `trace_id` and `duration_ms`, compared in wire order; absent when it left
  none.

Numbers compare as decimals throughout. Each runner also checks that no model was asked, and that each relayed call
carried the case's bearer, which the file cannot name. A case's values sit below the file's own levels, so a line 500
levels deep is 506 levels deep in the file: the Java runner reads the file past Jackson's 500, and the Python runner
compares values without recursion, which the interpreter's stack would not hold at that depth. The Java runner serves
every case from one pod whose clock it moves a day between cases, so no window of the limit carries over, except a case
with `listing` or `tools`: a version's first listing happens once per pod, and its door's tools are added from it, so
each such case gets a pod of its own. The Python runner gives every case a pod of its own, in-process: the ASGI callable
with its lifespan entered, the real token check over a JWKS it serves, and the real MCP client (`ToolServer`) over a
transport that plays the version's MCP server and records each call it receives.

What is pinned:

- **The token first** (`no-token-or-a-bad-one`): no `Authorization`, or a bearer that is no token, is `401` with the
  body `{"status":401,"title":"Unauthorized"}` and the chat's `WWW-Authenticate` challenge naming `public_url`, before
  the method (a `GET`, and a plain `OPTIONS`, which is no CORS preflight, included), the body's type or the body itself
  is looked at, and no line.
- **Before the body**, after the token: a `GET` or a `DELETE` is `405` with `Allow: POST`, the door being stateless,
  and a body that is not `application/json` `415` with `Accept: application/json`, each with the Java pod's problem
  document, whole, and no line (`not-a-post-of-json`). A body of 65,536 bytes is read, one of 65,537 is `413`, `the
  body is over 65536 bytes`, before it is parsed (`the-body-s-bound`).
- **The body first.** Before the version, the person or the buffer are looked at, so a person admission would refuse
  gets the body's error and no line (`not-a-request`, `invalid-ids`, `id-beyond-a-long`, `invalid-params`, `not-utf8`,
  `a-byte-order-mark`). Not JSON, an empty body, two messages, bytes that are no UTF-8 anywhere (read strictly, never
  replaced with U+FFFD, so a refused call's sealed arguments are those sent) and a leading byte-order mark: `-32700
  Parse error`. Not one request object (a batch, a scalar, no `"jsonrpc": "2.0"`, a `method` that is no string), or an
  `id` that is present and no string nor integer (`null`, `1.5`, `1.0`, `true`, an object), or an integer beyond a
  signed 64-bit one: `-32600 Invalid Request`; `9223372036854775807` and `-9223372036854775808` go on. A `tools/call`
  whose `params` is no object with a string `name` and an absent or object `arguments` (`null` included): `-32602
  Invalid params`; so is a `name` outside MCP's tool-name grammar, `[A-Za-z0-9_.-]{1,128}`, ASCII alone and matched
  against the whole name (Python `re.fullmatch`, never `\w`), so a caller's text that is no tool name never reaches a
  line in clear, while a name within it goes on, the longest included. The reader's limits are Jackson's
  (`reader-limits`): 501 levels of objects and lists, the outermost counted, or a number of 1,001 digits is `-32700`;
  500 levels holding a number of 1,000 digits are read. A `tools/call` whose `arguments` nest deeper than its
  `tool_call` line holds them is `-32602 Invalid params` too, sent by a tool caller the door admits, nothing relayed,
  no line and nothing taken of the limit (`arguments-deeper-than-the-line`): the line puts three levels above them
  (the line, its `tools`, the call's entry), one more than the request does, and Jackson writes 500 levels at most, so
  497 levels are the deepest, objects and lists alike, the arguments themselves the first. 498 objects, or 497 around a
  list, are refused; 497 objects are relayed, and their line holds them 500 levels deep
  (`the-deepest-arguments-the-line-holds`). An `MCP-Protocol-Version` header the door does not speak is
  refused before the body is parsed (`protocol-header-first`): `-32600 Unsupported protocol version: <value>`; one it
  speaks lets the request on.
- **Admission**, by `admission/airlock.json`'s door rules: an airlock that names no tool caller has no door (404, no
  line); a refused request, whatever its method, a handshake and a notification included, is 403 with one `refusal`
  line, `tools` `[]`, or for a call its `name` and `args` alone.
- **The methods**: `initialize`, `tools/list` and `tools/call`; any other is `200 -32601 Method not found: <method>`
  with no line, `notifications/initialized` sent with an id among them. A notification is 202 with no body; any but
  `notifications/initialized` is ignored. An `initialize` is read for the version it offers as text and nothing else:
  without `params`, with `params` that is no object, with a version that is no text or one the door does not speak,
  or with `capabilities` and `clientInfo` of other types, it is answered at the latest version, `2025-11-25`; offering
  one the door speaks, at that one; a `tools/list`'s `params` are not read either
  (`handshakes-read-for-their-version`). `tools/list` gives the version's tools in its order, each as its server
  lists it, a version's tool the server does not list left out, and so is one whose name is outside the grammar, which
  a call could not name (`version-tool-outside-the-grammar`): the door never lists a tool it would refuse to call.
- **The tool**, after the method: the door serves the version's tools that its server listed. Any other name, one the
  version does not list or one its server does not, is `200 -32602 Unknown tool: <name>` with one `refusal` line,
  reason `tool`, naming the call and its arguments, and nothing relayed (`unlisted-tool`,
  `version-tool-the-server-does-not-list`).
- **The limit**, after the tool, by the token's `sub`: the pod admits `max(1, ⌊callsPerMinute / pods⌋)` calls a person
  made in the 60 seconds before. Past it, `200 -32000 Tool call limit reached: <callsPerMinute> calls per minute`, the
  install's figure, never the pod's share, with one `refusal` line, reason `limit`. A refused call, by the limit or
  the tool, does not count; a list is never limited (`limit`). Where the window ends is not a case here, since a case's
  requests share one instant: a call made exactly 60 seconds before no longer counts, one 59.999 seconds before does
  (Java `DoorLimitTest`, Python `test_door_limit.py`).
- **The relay**: `_meta` is the version's pin, `airlock`, `version` and `revision`, with `"door": true`; `arguments`
  are those sent, `{}` when the call sent none (`no-arguments`); the bearer is the caller's. A call's own `_meta`, a
  string or an object naming another airlock and `"door": false`, is neither read nor relayed: the call is relayed,
  answered and recorded as any other (`a-call-s-own-meta`). An unpaired surrogate sent
  as its escape, which UTF-8 cannot hold, is relayed as `?`, the byte Java's `String.getBytes` writes, and the line
  holds the same `?`, printed and sealed alike (`a-lone-surrogate-in-the-arguments`): it says what the server ran.
- **The answer**: the server's text byte for byte as the one content, its parse as `structuredContent`, `isError:
  false`, and nothing of the result's `_meta`, which the server's answer to `read_records` carries for that reason.
  The server's error result: its text, `isError: true`, and nothing of its `_meta` (`failed-call`). The server
  answering the call with an HTTP error: the pod's fixed sentence, `the tool server could not be reached`, or `the tool
  server rejected the request` for a 401 (`tool-server-fails-a-call`, `tool-server-rejects-a-call`). A result that is
  no evidence: `the tool server's answer could not be read` (`unreadable-answer`). Nothing the server or the transport
  sent beyond the result reaches the caller.
- **The line**: one `tool_call` per relayed call, its entry from the evidence (`data_source`, `rows` its `row_count`,
  `rule_version`, `rules`, `[]` when it names none, `obligations_hash` as the result wrote it, `""` for the silent
  deny's and `null` from a server that writes none (`tool-server-without-fingerprint`), as for a call the model made,
  `sql_hash`, `rows_hash` of its rows as `audit/rows-hash.json` has it, never from the result's `_meta`, whose
  `data_source` the server's answer to `read_records` gives another value for that reason), `args` the arguments
  relayed; `outcome` `answered`, the server's silent deny included (`silent-deny`), or `error`, its `args` and all but
  `name`, `data_source` and `error` null: the error result's kind and data source from its `_meta`, `failed` for any
  other failure, with no data source. The server's answers carry `obligations_hash` after `labels`, as both MCP servers
  write it (`rules/obligations-hash.json`); the call's text reaches the caller with it, byte for byte.
- **A failed first listing** (`listing-fails`, `listing-rejected`): the handshake is answered as usual; a list and a
  call get `200 -32603` with the pod's fixed sentence, nothing relayed and no line; each later request lists again.

## lending/lent-file.json

Shared inputs: `secrets`, the two lendings' secrets by borrowing airlock (`workforce-cost`, `budget-view`); `file`,
the text the controller writes for those two lendings (`Renderer`, from `LendingView.Lent`): compact, sorted by
airlock, each `secretSha256` its secret's hash. The secrets are no credentials: each is the base64url, without
padding, of a plain English sentence (`lending conformance secret no. 1`, `… no. 2`), 43 characters as a secret the
controller makes is. A case: `secret`, the text a request sends (`null`: none); optionally `file`, the text in the
file's place (`null`: no file; absent: the shared `file`); and `expect.holder`, the `{space, airlock, tools}` of the
entry that holds the secret's hash, its tools in the file's order, or `null` for none. The runner writes the text as
`lent.json` into an empty directory, or nothing for `null`, reads the directory (Java `Lent.read`, Python `lent.read`)
and asks it for the secret's holder (`holderOf`, `holder_of`).

Pinned: the file is the controller's or it lends nothing. It is read only when it is one JSON object whose `to` is an
array of objects, each with `space` and `airlock` strings that are not empty (the empty string exactly, never blank: one
space is read, `airlock-blank`), `tools` an array of strings (`[]` lends no tool: `tools-empty`) and `secretSha256` 64
characters of `0-9a-f`, with no airlock in two entries and no hash in two entries. A member the reader does not know is
ignored, in an entry or beside `to` (`an-unknown-member`), so a newer controller's file still reads. Any other text
lends nothing whole, and so does a missing file: the empty text, a text cut short, YAML, a second value after the
object, the array alone, `to` an object or absent, an entry that is no object, an entry without a hash, with one in
capitals or of 63 or 65 characters, without tools, with `tools` a string or a tool that is a number, an empty airlock,
an absent space, a member written twice at any depth (`secretSha256` in an entry, `to` with the entries first or last, a
member of an object in a member the reader does not know), and, even in a member the reader does not know, a value that
is no JSON (`NaN`, `Infinity`, `-Infinity`) or a number of more than 1,000 digits, those of its integer, its fraction
and its exponent counted together and its sign, dot and `e` not (1,000 are read, with a minus sign, a fraction or an
exponent alike). The Java reader refuses each by Jackson's own grammar, its 1,000-digit limit and
`STRICT_DUPLICATE_DETECTION`; Python's `json.loads` reads a repeated member, `NaN`, `Infinity` and such a number unless
told not to, so the Python reader refuses them with hooks of its own. Both lend nothing from bytes that are not UTF-8
(`LentTest`, `test_lent.py`). Two differences are left, and no case holds them: the Java reader refuses, and the Python
reader reads, a text nested deeper than Jackson's 500 levels yet within the Python interpreter's own depth (past it the
Python reader lends nothing either), and a member name of more than 50,000 UTF-16 units. Only the writer of the
version's Secret can write such a file, and that writer can lend anything with a valid one. No entry of a file that is
not the controller's is believed, an intact one included.
So a case that breaks an entry breaks the last one and sends the secret of the first, which it leaves intact: a reader
that kept the entries before a broken one, or skipped the broken one, would answer it. The cases of one airlock or one
hash in two entries add a third entry for the same reason.

A secret is 43 characters of `A-Z a-z 0-9 - _` and nothing else, checked before anything is hashed: nothing is
trimmed (`a-leading-space`, `a-trailing-space`, `a-trailing-line-break`), no padding is taken, a `+` or a `/` of the
standard alphabet is no character of it, nor is a letter beyond ASCII (written `\u00e9` in the file), and 42 or 44
characters, the empty text, none, or an entry's hash sent as the secret are no secret. Against the shared file a near
form answers null whether or not its shape is checked, since no entry holds its hash, so three cases put that hash in
workforce-cost's entry and send the near form: `44-characters-whose-hash-an-entry-holds`,
`a-trailing-line-break-whose-hash-an-entry-holds`, and `a-letter-beyond-ascii-whose-ascii-bytes-an-entry-holds`,
whose entry holds the hash of the same text with `?` in the letter's place, as an encoder that replaces what ASCII
lacks (Java's `getBytes(US_ASCII)`) would hash it. Only a reader that checks the shape before it hashes answers them
null. A secret's hash is the SHA-256 of its 43 ASCII bytes, never of the bytes they decode to, compared with every
entry's hash in constant time (Java `MessageDigest.isEqual`, Python `hmac.compare_digest`), every entry visited whether
or not one matched; the one entry that holds it is the answer. Neither reader logs the text nor raises, and each reads
the file at each request, with no cache, so a lending made, changed or withdrawn holds at the next one (`LentTest`,
`test_lent.py`).

`LendingSecrets.isSecret` and `sha256Hex`, with which the controller tells a secret and hashes it, are `Lent`'s, and the
controller's `RendererTest` reads the file it renders for a lending with `Lent.parse`: the record the controller
writes from (`LendingView.Lent`) and the one the pods read (`Lent`) stay in step.

## lending/borrowed-file.json

Shared inputs: `secrets`, the two lendings' secrets by lending airlock (`hr-contracts`, `budget`); `file`, the text the
controller writes for those two lendings to one airlock (`Renderer`, from `LendingView.Borrowed`): compact, sorted by
airlock, `budget` of `finance` lent by its `v3` with `read_budget`, `hr-contracts` of `hr-acme` lent by its `v2` with
`read_headcount` and `read_salaries`, each of kind `airlock`, each `url` its address. The secrets are no credentials:
each is the base64url, without padding, of a plain English sentence (`borrowing conformance secret #01` for
`hr-contracts`, `… #02` for `budget`), 43 characters as a secret the controller makes is. A case: optionally `file`, the
text in the file's place (`null`: no file; absent: the shared `file`); `expect.lendings`, the
`{space, airlock, version, kind, url, tools}` of each entry read, in the file's order, its tools in the file's order, or
`[]` for nothing; and `expect.secrets`, each entry's secret by its airlock, compared apart (absent: none). The runner
writes the text as `borrowed.json` into an empty directory, or nothing for `null`, and reads the directory (Java
`Borrowed.read`, Python `borrowed.read`).

Pinned: the file is the controller's or it lends nothing. It is read only when it is one JSON object whose `from` is an
array of objects, each with `space` and `airlock` ids (`Names.SLUG`), `version` a version's label
(`Names.VERSION_LABEL`), `kind` the string `airlock` or `connector` exactly (`Borrowed.AIRLOCK`, `Borrowed.CONNECTOR`; a
connector's entry is read with its kind: `kind-connector`), `url` exactly the address its own `space`, `airlock` and
`version` give, `http://<space>-<airlock>-<version>-airlock:8082/lending/mcp` (`Borrowed.address`, which the controller
writes), `secret` 43 characters of `A-Z a-z 0-9 - _` (`Lent.isSecret`) and `tools` an array of strings that are not
empty (`[]` lends no tool: `tools-empty`), with no airlock in two entries. A member the reader does not know is ignored,
in an entry or beside `from` (`an-unknown-member`), so a newer controller's file still reads. Any other text lends
nothing whole, and so does a missing file: the empty text, a text cut short, YAML, the array alone, `from` an object or
absent (the entries under `to`, lent.json's member); a url of another host (the pod's name with a domain after it), with
`https`, of another port (the lending pod's chat port, 8080), of another path, with a trailing slash, or of another
version's pod; a version that is no label, a space or an airlock that is no id, an empty airlock; a `kind` left out of
every entry, as a file written before it, or of one entry beside a whole one, another word (`gateway`), in another case
(`Connector`), with a space after it (`connector `, which neither reader trims), a number, `null` or an array; a secret
of 42 characters, with padding, with a `+` of the standard alphabet, absent, or a number of 43 digits; `tools` a string
or absent, a tool that is empty or a number; one airlock in two entries; a member written twice, `NaN`, and a number of
more than 1,000 digits, the last two in a member the reader does not know.

`kind` is the controller's word on what the lender is, written from the lending version's document (`Renderer`, from
`LendingView.Borrowed`, which `Releases.lendingOf` gives `airlock` for every lending until a connector may lend): the
asking pod takes it from this file alone, never from what a lender answers, so it is required and read exactly, and a
file without it lends nothing whole.

The url check is what keeps the person's token to the lending pod: a file that names any other address lends nothing,
and the address has one definition, `Borrowed.address`, which the controller's `Renderer` calls. The id and label checks
keep that address the controller's, since a dot in a space would make it name another host: so a case that breaks a
space, an airlock or a version writes the url those broken fields give, and only the field's own check refuses it. The
text is read as `lent.json` is, by one strict reading in each language (Java `Lent`'s JSON reader, Python
`lent.strict_json`; `lending/lent-file.json` pins the rest of that reading, and the two differences it leaves hold here
too). No entry of a file that is not the controller's is believed, an intact one included: so a case that breaks an
entry breaks the last one, `hr-contracts`', and leaves `budget`'s intact, which a reader that kept the entries before a
broken one, or skipped the broken one, would read; `one-airlock-in-two-entries` adds a third entry, of `hr-contracts`'
`v1`, for the same reason. Neither reader logs the text nor raises, neither prints a secret (an entry's `toString` and
`repr` leave it out, and keep its kind), and each reads the file at each exchange, with no cache, so a lending made,
moved or withdrawn holds at the next one (`BorrowedTest`, `test_borrowed.py`). The controller's `RendererTest` reads the
file it renders for a borrowing with `Borrowed.parse`, so the record the controller writes from (`LendingView.Borrowed`)
and the one the pod reads (`Borrowed`) stay in step.

## lending/entry.json

The lending entry of a chat version's pod, `POST /lending/mcp` on its lending port, as a borrowing airlock's pod meets
it. Shared inputs: `token`, `public_url` and `limit`, `door/door.json`'s (two calls a minute on one pod);
`tool_server`, `door/door.json`'s with `read_headcount` and `read_salaries` besides, each listed and answered as
`hr-contracts` lists and answers it in `lending/borrowing.json`; `version`, the version the pod serves and lends from,
`hr-acme/hr-contracts/v2` (`roles` the space's and the airlock's together, `callers` `acme-chat`, `clients`
`reporter`, `toolCallers` `agents`, `tools` `read_records`, `aggregate_records`, `count_records`, `read_headcount`,
`read_salaries`); `secrets`, `lending/lent-file.json`'s two secrets by borrowing airlock; and
`lent`, the text of the pod's `lent.json`: `budget-view` of `finance` is lent `aggregate_records`, `workforce-cost` of
`planning` is lent `read_records`, `count_records`, which the MCP server does not list, and `read_all_records`, which
the version does not list, each entry the hash of its secret.

A case: `claims`, signed into the bearer as in `door/door.json`; `secret`, the `AIsolate-Lending` value (absent:
`workforce-cost`'s; `null`: no header); `borrowing_version`, the `AIsolate-Borrowing-Version` value (absent: `v1`;
`null`: no header); optionally `lent`, the text in the file's place (`null`: no file), `testers`, which make the
version a draft, `answers` and `listing.status`, as in `door/door.json`; and `requests`, posted in order within one
second. A request: `at`, where it goes: `entry` (the default) on the lending port, `door`, the version's door
(`/v1/spaces/hr-acme/airlocks/hr-contracts/versions/v2/mcp`) on the pod's own port, or `chat-port`, `/lending/mcp` on
the pod's own port; `path`, another path on the lending port; `lent`, the text written in the file's place before the
request is sent (`null`: the file removed), as the kubelet swaps a Secret's file under a running pod; `secret` and
`borrowing_version`, replacing the case's, or `secrets` and `borrowing_versions`, the header given once per item;
`headers`, `method`, `body` and `pad_to`, as in `door/door.json`. Every request carries `Content-Type:
application/json`, `Accept: application/json, text/event-stream`, the bearer, the secret and the stated version unless
told otherwise. A header's value is sent as HTTP/1.1 carries it: white space around it is no part of it (RFC 9110,
section 5.5), and the value `v1\r\n x` is a line break folded into one field (an obs-fold), which only a raw request
can send; a runner that is no HTTP server of its own hands the pod each value as its HTTP server would.

`expect` is `door/door.json`'s, with these besides: `body` is also the lending port's 404 document, compared in its key
order; `only_headers`, when true, says the answer carries no header but those `headers` names and the HTTP server's own
framing (`Content-Length`, `Date`, `Connection`, `Keep-Alive`, `Transfer-Encoding`): no challenge, no
`x-aisolate-revision`, nothing of the pod's; `listed`, when false, says the MCP server received no `tools/list` while
the request ran; `trace_id`, the line's `trace_id`; `trace_id_not`, a trace id the line's is not, which is then 32 hex
digits of the pod's own. The Java runner serves every case from one pod whose clock it moves a day between cases, as
`door/door.json`'s does, except a case with `listing` or a request expecting `listed`: the pod's MCP client keeps the
version's tool list once a listing succeeds, so each such case gets a pod of its own, which has not listed yet. Each
runner also checks that no model was asked and that each relayed call carried the case's bearer.

What is pinned, in the order the entry checks:

- **The secret, before the token** (`unknown-secret`, `unknown-secret-and-no-token`,
  `unknown-secret-and-a-bad-token`, `no-secret`, `the-secret-twice`, `the-hash-as-the-secret`,
  `a-path-beside-the-entry`, `the-lending-path-on-the-chat-port`, `no-lent-file`,
  `a-file-that-is-not-the-controllers`): a secret no entry holds the hash of, none, the header twice, an entry's hash
  sent as the secret, the right secret at another path of the lending port, or the entry's path on the pod's own port,
  is `404`, `Content-Type: application/problem+json`, the body `{"status":404,"title":"Not Found"}` and no header of
  the pod's, whatever the token, a `GET` included; nothing relayed and no line. So is any request while `lent.json` is
  missing or not the controller's. The secret with white space around it is the secret
  (`the-secret-with-white-space-around-it`): served.
- **The token** (`no-token`, `a-bad-token`): with the right secret, no token or a bearer that is no token is `401`
  with the chat's challenge naming `public_url`. Then the Spring chain's own (`not-a-post-of-json`): a `GET` or a
  `DELETE` is `405` with `Allow: POST`, a body that is not `application/json` `415` with `Accept: application/json`.
- **The stated version** (`no-borrowing-version`, `borrowing-version-no-label`): `AIsolate-Borrowing-Version` given
  once and a version's label, `[a-z0-9]([a-z0-9-]{0,29}[a-z0-9])?`, or `400` with the problem document `{"title":"Bad
  Request","status":400,"detail":"AIsolate-Borrowing-Version is required: a version's label"}`, for a list and a call,
  with no line. A capital, 32 characters, a folded line break and the header twice are refused; so is a request
  without it whose body is over the bound and no JSON: the version is judged before the body is read.
- **The door's own three** (`the-bodys-faults`), sent by a person the entry would refuse with a line: a body over
  65,536 bytes (`413`, `door/door.json`'s document), an `MCP-Protocol-Version` the entry does not speak, no JSON, no
  request object, a call naming a tool outside MCP's grammar, the borrowed form `hr-contracts/read_records` among
  them: each refused as at the door, before anything else, with no line. So is a call whose arguments nest deeper
  than its line holds them, 498 objects, sent by a person the entry serves (`arguments-deeper-than-the-line`): `400
  -32602`, nothing listed or relayed, no line.
- **The method** (`other-methods`): a notification is `202`, nothing asked; anything but `initialize`,
  `tools/list` and `tools/call` is `200 -32601`, no line. The handshake (`borrower-lists`) names the server
  `hr-acme/hr-contracts`, version `v2`.
- **The person, by the lending form of gate 2** (`admission/airlock.json`): a role the lending airlock's space or the
  airlock lists, or a machine client its own `clients` lists, and a draft's testers after those; `callers` and
  `toolCallers` are never consulted. A person through a client neither list names is served (`a-client-on-no-list`,
  and `borrower-calls`, through `workforce-chat`); a machine client among the clients is served, its `sub` the line's
  user (`machine-client-listed`); a machine client that is a tool caller (`machine-client-not-listed`) or a caller
  (`machine-client-a-caller`) and no client holds no role, and is refused. A list by a person refused gets
  `tools: []`, the MCP server not asked, no line (`no-role-lists`, `draft-not-a-tester`, and the two machine clients
  refused, whose clients a caller list names: neither list admits them to a list either). A call by a person refused
  is answered by the pod itself with the empty result, `isError: false`, the text
  `{"entity":"","row_count":0,"columns":[],"rows":[],"rule_version":"<revision>","rules":[],"sql_hash":"","labels":null,"obligations_hash":"","data_source":null}`
  and its parse as `structuredContent`, after one `refusal` line, reason `role` or `tester`, naming the tool and the
  arguments sent, with `borrower`; nothing relayed (`no-role-calls`, `machine-client-not-listed`,
  `machine-client-a-caller`, `draft-not-a-tester`). The person is judged before the tool: a tool nobody lends gets the
  same (`no-role-calls-a-tool-nobody-lists`).
- **The tool** (`tool-lent-to-another-airlock`, `tool-lent-and-not-listed-by-the-version`,
  `tool-lent-and-not-listed-by-the-server`): the entry serves the tools lent to the borrowing airlock that the version
  lists and its MCP server lists, in the lending's order (`borrower-lists`: `read_records` alone;
  `the-other-borrower-lists`: `aggregate_records` alone; `the-lendings-order`: lent `aggregate_records` then
  `read_records`, listed so, which is not the version's order, then the file rewritten to lend them the other way,
  listed so, which is not the MCP server's). A tool lent to another airlock, one the version does not
  list, one the server does not list: left out of the list, and a call is `200 -32602 Unknown tool: <name>`, one
  sentence for all three, with one `refusal` line, reason `tool`, nothing relayed.
- **The limit** (`limit`, `limit-shared-with-the-door`, `limit-shared-with-the-door-refused-at-the-door`,
  `limit-shared-between-borrowers`): the door's own, by the token's `sub`: a person's calls through the door and through
  every borrower fill one window. Past it, `200 -32000 Tool call limit reached: 2 calls per minute` with one `refusal`
  line, reason `limit`, the entry's with `borrower`, the door's without. The tool is judged first: a call the entry
  would never relay takes nothing of the window; a list is never limited.
- **The relay**: `_meta` is the version's pin and the borrower's mark, `{"airlock", "version", "revision",
  "borrower": "<the borrowing airlock>"}`, never `door`; the bearer is the caller's. A call's own `_meta`, the door's
  mark and another borrower's among it, is neither read nor relayed (`a-calls-own-meta`).
- **The answer and the line**, as at the door (`borrower-calls`, `silent-deny`, `failed-call`, `unreadable-answer`,
  `tool-server-fails-a-call`): one `tool_call` line per relayed call, its `client` the token's `azp`, its `user` the
  e-mail or the `sub` of a token without one, and `borrower`, `{space, airlock, version}`, the version the one stated,
  right after `client`. The MCP server's silent deny is relayed as any result and recorded with `rows` 0.
- **A failed listing** (`listing-fails`): the handshake is answered; a list and a call get `200 -32603` with the pod's
  fixed sentence, nothing relayed and no line.
- **No restart** (`withdrawn-between-requests`, `lent-anew-between-requests`): `lent.json` is read at each request; a
  lending withdrawn is the 404 at the next request, a lending made anew is served at the next.
- **The trace** (`a-proven-pods-trace`, `a-trace-at-the-door`): a lent call's `traceparent` is taken, so its line's
  `trace_id` is that trace's; the same header at the door is not, and the line's trace is the pod's own.
- **A borrowing pod's requests** (`a-borrowing-pods-request`): the `tools/list` and the `tools/call` that
  `lending/borrowing.json`'s `a-borrowed-call` pins a borrowing pod sending `hr-contracts`, byte for byte and with each
  of their headers (`MCP-Protocol-Version` besides the defaults, and a `traceparent` of fixed value in the place of the
  borrowing pod's own), under `lending/borrowed-file.json`'s secret of that lending, whose hash the case's `lent.json`
  holds for `workforce-cost`, lending it `read_headcount` and `read_salaries`. The person is the borrowing file's, who
  also holds `employee`, a role `hr-contracts`' space lists. The list is answered as any proven request's, both tools
  in the lending's order; the call is relayed, its text answered byte for byte, and its line written with the borrower,
  the borrowing pod's trace and the `rows_hash` the borrowing pod's line holds. So whichever runtime a borrowing pod
  runs, either runtime's lending entry takes what it sends, and the two lines hold one hash of one set of rows.

What no case here holds, and where it is held: a full audit buffer, and no audit key on a pod that fails closed,
refuse a call `503 audit unavailable` before anything is relayed, and leave a list answered (Java
`LendingEntryIntegrationTest`, `SealedLendingIntegrationTest`); a pod that serves no version, several or a gateway,
with a lending directory, answers the lending port's 404 at the entry whatever the secret (Java
`LendingEntryIntegrationTest`); no log line, span or audit line holds the secret or its hash (Java
`LendingEntryIntegrationTest`); a failure past the checks is a 500 whose log line names its type alone, a lent
call's failure logged as the lent call from its borrower (Java `LendingEntryIntegrationTest`); a served call counts
once in `aisolate.lending.calls` and a refusal once in `aisolate.lending.refusals`, and a list, a 404 and a 503 in
neither (Java `LendingEntryIntegrationTest`); a lent tool the MCP server does not list is logged once per pod, though
the entry's door is made per request (Java `DoorConfigTest`).

## lending/borrowing.json

What a version's airlock does with the tools other airlocks lend it, as a person asking its chat meets it: which
borrowed tools the model is offered and under which name, what each lending airlock receives, what the stream and the
answer say, and the audit line. Shared inputs: `token`, `door/door.json`'s; `version`, the version the pod serves,
`planning/workforce-cost/v1` at revision `3f1c0a9e2b7d` (`roles` `planner`, the space's and the airlock's together,
`callers` `acme-chat`, `toolCallers` `agents`, no testers, `tools` its own `estimate_cost`, then
`hr-contracts/read_headcount`, `hr-contracts/read_salaries` and `budget/read_budget`, which other airlocks lend it);
`tool_server`, its MCP server, which lists and answers `estimate_cost` as in `door/door.json`; `borrowed`, the text of
the pod's `borrowed.json`: the two lendings of `lending/borrowed-file.json`'s `file`, where `hr-contracts` of `hr-acme`
lends `read_headcount` and `read_salaries` by its `v2` and `budget` of `finance` lends `read_budget` by its `v3`, each
of kind `airlock`, plus a third: `archive` of `records`, kind `connector`, the connector of `search_minutes` by its
`v1`, which the shared version does not list, so no case lists or calls it but one whose `tools` names it (a case's own
`borrowed` text likewise); `lenders`, by lending airlock,
what its lending entry answers: `list`, its answer to every `tools/list`, and `calls`, by tool, its answer to that
tool's `tools/call` (each lists its tools with a description and an input schema, and answers each with its rows:
`hr.headcount` and `hr.compensation`, with labels, at `hr-contracts`' revision, `finance.budget`, and `archive`'s three
board minutes as its connector writes them, `ConnectorResults`' text of its tool server's result); `person`, the
claims of `pat@acme.example`, role `planner`, through `acme-chat`; `question`, what the person asks; and `event_keys`,
by event type, the keys a browser is sent in an event of that type, `ChatEvent`'s and nothing of the line's (no
`lender`, no data source of a failed call, no rows' hash), the evidence's `outside` among them.

A lending entry's answer is one of: `result`, the JSON-RPC result answering the request's id; `error` (`code`,
`message`), a JSON-RPC error; `status`, an HTTP answer of that status, of `content_type` with `body` when given, else
with no body; `silent`, no answer at all, the request held until the case ends. A tool its entry has no answer for is
answered the entry's `-32602 Unknown tool`. A call's answer may also hold `server_result`, the tool server's
`CallToolResult` a connector's answer comes from, which no stub sends: the Java runner converts it with
`ConnectorResults`, its numbers as written (`78000.00` stays `78000.00`), and finds the answer's text and structured
content equal to what that writes (`ConnectorEntry` answers a call with both), so each connector's answer in the file
is one a connector sends. The Python runner does not read it.

A case: `model`, the model's replies in order, each a `tool_call` (`name`, `arguments`) or an `answer` (its text), with
`after_ms`, when given, how long the model takes to give it; and optionally `question`; `claims`, replacing `person`;
`testers`, which make the version a draft; `tools`, replacing the version's; `borrowed`, the text in the file's place
(`null`: no file); `lenders`, laid over the file's by lending airlock, a `list` replacing its list and `calls` laid
over tool by tool; `call_timeout_ms`, the longest the runner lets a borrowed call take; `max_duration_ms`, the
exchange's budget (Java `aisolate.exchange.max-duration`, Python `AgentLoop`'s `max_duration`);
`tool_server_lists_after_ms`, how long the MCP server takes to answer a `tools/list`; `passage` (`source`, `title`,
`section`, `body`), one passage a context-preparation handler of the version adds; `exchanges`, how many times the
person asks (one when absent), with `borrowed_between`, the text written in the file's place between them; and `door`,
a body posted to the version's door (`/v1/spaces/planning/airlocks/workforce-cost/versions/v1/mcp`) instead of a
question to its chat.

`expect`, each member compared only when given:

- `status`: the chat's HTTP status, 200 when absent.
- `offered`: the names the model was offered in its first call of the exchange, in order; `described`, by name, what
  it was offered under it: `description`, and `inputSchema` compared as a value.
- `requests`: by lending airlock, every request its entry received, in order; an airlock the case does not name
  received none, and no request went anywhere else. A request: `method`, its JSON-RPC method; and when given `url`,
  the address it was sent to, absolute, as a proxy receives it; `body`, byte for byte; `headers`, each with its one
  value, and no other header but the HTTP client's own framing (`Host`, `Content-Length`, `User-Agent`, `Connection`,
  `Accept-Encoding`). In a value, `<token>` is the case's bearer and `<secret>` the lending's secret in `borrowed`; a
  `<traceparent>` is a W3C `traceparent`, `00-<32 hex digits>-<16>-<2>`, of the exchange's trace, the line's
  `trace_id`: the lists of one exchange send one value, the `borrowed tools` span's, and each call another.
- `events`: the stream's events in order, each by its `type` and the fields given, compared as values, in any key
  order. Whether a case gives `events` or not, every event of every exchange holds exactly the keys `event_keys` gives
  its type, so a key the browser must not see, a lender's among them, fails the case.
- `told`: one item per tool result the model was given, in order: a text, compared exactly; `{"starts_with": text}`;
  or `null`, not compared.
- `answer`: the `done` event's answer.
- `document`: the answer document of the same question asked once more, with `Accept: application/json`, after
  everything else is compared and the model given the case's replies again (nothing of the first exchange is kept, so
  the second is answered alike): every member compared as a value, in wire order, but `trace_id`, which it must hold.
- `line`: the fields given of the exchange's audit line, clear (the pod has no ingest), compared as values in wire
  order; when `unavailable` is not given the line holds none. `null`: the request left no line.
- `borrowed_reads`: how many times the pod read `borrowed.json` over the case's exchanges.
- `absent`: texts that no event of any exchange and no line holds; the Java runner also finds them in nothing the pod
  printed, which holds the line. An array of strings, each one JSON writes as it is (no quote, backslash or control
  character), since the events and the line are looked in as sent: a runner refuses the case otherwise.
- `asked_to_answer`: the model's last call offered no tool and ended with `prompts/airlock.json`'s `ANSWER_NOW`.
- `opened_within_ms`: the model was first asked within that many milliseconds of the question.
- `door_tools`: the names the door's `tools/list` answered, in order.
- `first`: for a case of two exchanges, the first's `offered`, `events` and `line`; the rest of `expect` is the
  second's, but `requests` and `borrowed_reads`, which are the whole case's.

Each runner also checks that the model was asked once per reply the case scripts, and never again. The Java runner
starts a pod of the case's own, as `audit/text-mode.json`'s does: the case's version (`CaseCatalog`), its MCP server
`door/door.json`'s runner's stub (`McpServerStub`), its lending directory a new one holding the case's
`borrowed.json`, its lending client the pod's own `HttpLenders`, whose HTTP client has `LendingEntryStub` as its
proxy, so each request leaves the client as it leaves a pod, its target the lending pod's address and its `Host` that
pod's, and the scripted model. `call_timeout_ms` is the runner's own (`CappedLenders`, which wraps the pod's client,
gives each call the smaller of what the exchange gives it and the cap, and counts the reads of `borrowed.json`), never
a setting of the pod. The Python runner gives every case a pod of its own in process, its ASGI callable with its
lifespan entered, and a `Lenders` over a transport that plays each lending entry by its address and records what it
receives.

What is pinned:

- **Which borrowed tools are offered** (`a-borrowed-call`): the own tools first, as the MCP server lists them, then
  each borrowed tool that `borrowed.json` lends and its airlock's list holds for the person, as `<airlock>__<tool>`, in
  `spec.tools` order, with the description and input schema the list gave; each lending airlock listed once, all at
  once. A tool a list holds twice is offered once, with the first's description (`a-tool-listed-twice`: a version
  cannot name one twice, the loader refuses it). A listed tool without a description, or with an empty one, is
  described by its documents' name (`a-listed-tool-without-a-description`), since no tool may be offered without one.
- **Gate 3, twice** (`a-tool-listed-that-is-not-borrowed`): a tool a list holds that the version does not list or
  `borrowed.json` does not name is offered under no name, and the model naming it runs nothing: its airlock receives
  no call, the line no entry.
- **What the file lends, tool by tool** (`lent-in-part`, `a-lending-of-no-tool`): a tool its airlock's entry does not
  name is `not_lent` whatever the list holds, and offered under no name; an airlock whose entry lends none of the
  version's tools is not listed, so neither the person's token nor the lending's secret goes to it.
- **The person a lending airlock does not admit** (`not-admitted-at-one-lender`, `not-admitted-anywhere`): a list
  holding no tool offers nothing and says nothing, no `tool_error` and no `unavailable`, since the pod cannot tell such
  a person from a lending that lends nothing.
- **What is unavailable, told before the model is asked**: a tool `borrowed.json` does not lend is `not_lent`, and its
  airlock is asked nothing (`not-in-the-borrowed-file`, `no-borrowed-file`); one a list does not hold while holding
  others, or of a list answered 404, `not_lent` (`withdrawn-from-the-list`, `lender-404-at-the-list`); one of a list
  with no answer within the 3 s the lists may take, `lender_unreachable`, the model asked all the same within 4 s
  (`lender-silent`); one of a list answered any other status, or with a body that is no JSON-RPC result holding
  `tools`, a JSON-RPC error among them, `failed` (`lender-500-at-the-list`, `list-not-json-rpc`,
  `list-json-rpc-error`). Each is one `tool_error`, `call_id` `null`, the
  tool by its documents' name, in `spec.tools` order, once the lists have ended and before the handlers run: so
  before a context-preparation handler's evidence (`the-tool-errors-come-before-the-handlers`) and before the first
  `tool_call`. Each is on the line in `unavailable`, `{name, error}`, and never among `tools`. An unavailable tool is
  no call and no failure: a greeting stays a greeting (`greeting-with-tools-unavailable`).
- **A borrowed call** (`a-borrowed-call`): each request goes to the address `borrowed.json` gives its lending, with
  `Authorization` the person's bearer, `AIsolate-Lending` the lending's secret, `AIsolate-Borrowing-Version` the
  version's label, `Content-Type: application/json`, `Accept: application/json, text/event-stream`,
  `MCP-Protocol-Version: 2025-06-18` and `traceparent`, and nothing else. A list's body is
  `{"jsonrpc":"2.0","id":<n>,"method":"tools/list","params":{}}`, a call's
  `{"jsonrpc":"2.0","id":<n>,"method":"tools/call","params":{"name":<the lending version's tool>,"arguments":<the
  model's>}}`, with no `_meta` and no `initialize` before it; `id` is the pod's client's counter, 1 at its first
  request, the lists numbered in the order of their airlocks' first tool in `spec.tools` (`hr-contracts`' 1,
  `budget`'s 2), then each call. The stream, the evidence and the line name the tool `hr-contracts/read_headcount`;
  the line's entry names its `lender`, `{space, airlock, version, kind}`, right after its name, and its rows by their
  `rows_hash`; the answer's figure is sourced from the borrowed evidence. An own tool's entry has no `lender`
  (`no-borrowed-file`). `lending/entry.json`'s `a-borrowing-pods-request` sends these very requests to the lending
  entry.
- **What a call comes to**: 404, or the entry's `-32602`, is `not_lent`, the model told `Error: the tool is no longer
  lent to this airlock` (`call-withdrawn`, `call-unknown-tool`); `-32000` with the limit's exact message, `limit`, the
  model told that message (`call-over-the-limit`); a `-32000` whose message is not exactly
  `Tool call limit reached: <1 to 6 digits> calls per minute`, more after it or 7 digits, is no limit
  (`call-limit-message-not-exact`, `call-limit-of-seven-digits`): with any other JSON-RPC error, any other status, or a
  body that is no JSON-RPC answer to the call, it is `failed`, the model told `Error: the lending airlock could not
  answer the call` and never the lending airlock's text (`call-other-error`, `call-500`, `call-not-json-rpc`); no
  answer in time, `lender_unreachable`, `Error: the lending
  airlock could not be reached` (`call-silent`); a result with `isError`, `failed` with no data source, the model told
  its text (`call-error-result`); a result whose text is no evidence, the text `null` among them, `failed`, `Error:
  the tool server returned an unreadable result` (`call-unreadable`, `call-null-result`). A failed call is received
  once and never sent again; its `tool_error` names its call, and its entry keeps its name, its `lender` and its
  error, every other field `null`. The empty result, the lending airlock's silent deny, is an evidence of 0 rows and
  the answer `I don't know` (`call-silent-deny`); when every call failed for a source the pod could not reach
  (`not_lent`, `lender_unreachable`), the answer is `I couldn't reach the data to answer this.`
  (`every-call-unreachable`, `call-withdrawn`). The answer document holds each failed call's `tool_errors` entry with
  its call's id (`call-withdrawn`), and each tool told unavailable with `call_id` `null`
  (`greeting-with-tools-unavailable`), as the stream told them.
- **Three calls stay three** (`three-calls-with-a-borrowed-one`): a borrowed call is one of them; a fourth is not run,
  and the model is asked to answer from the evidence. A repeated call is answered from the first, named as the model
  called it, `hr-contracts__read_headcount`, and its lending airlock receives it once (`repeated-borrowed-call`).
- **The tester check first** (`draft-tester`, `draft-anyone-else`): a draft's tester is answered as anyone is; anyone
  else gets the chat's 403 and one `refusal` line, reason `tester`, before the exchange starts: `borrowed.json` is not
  read and no lending airlock is asked.
- **Nothing kept between exchanges** (`nothing-kept-between-exchanges`): `borrowed.json` is read once an exchange and
  each lending airlock listed anew, so a lending withdrawn between two exchanges is `not_lent` at the second.
- **A borrowed tool goes no further** (`the-door-lists-no-borrowed-tool`, `a-version-that-borrows-nothing`): the door
  lists the own tools alone and asks no lending airlock; a version that borrows nothing does not read
  `borrowed.json`.
- **The exchange's budget** (`no-time-left-before-the-lists`, `no-time-left-and-no-borrowed-file`,
  `a-borrowed-call-after-the-deadline`): the time left is checked once as the borrowing starts, before `borrowed.json`
  is read; with none left, the exchange ends on its deadline (an `error` event, the line's `outcome` `error` and
  `reason` `deadline`) having read no file, told nothing unavailable and sent nothing, whether its tools would have
  needed lists or, `borrowed.json` lending none of them, not. A borrowed call the model asks for once the time is spent
  is neither told nor sent, so no entry on the line blames a lending airlock that was never asked.
- **A connector's rows** (`a-connectors-rows`, `a-connectors-cut-rows`, `the-same-claim-on-an-airlocks-rows`,
  `the-kind-is-the-files`, `a-connectors-row-with-self`, `a-connectors-result-with-labels`, `a-connectors-empty-result`,
  `a-connectors-failed-call`, `outside-is-false-for-the-rest`): a lender is a connector by its `kind` in
  `borrowed.json`, never by its result, so an airlock's result holding `truncated`, `outside` and `kind` is read and
  judged as any airlock's (`the-kind-is-the-files`). A connector is listed and called as any lending airlock is, at its
  address with its secret. Its result is read in the one form a connector writes rows (`lending/outside-rows.json`) or
  the one it writes passages (`lending/outside-passages.json`, below); anything else from it, a row holding `self` and
  labels among them, is `failed`, the model told `Error: the tool server returned an unreadable result` and nothing of
  it, which is in no event and no line, nor, in the Java runner, anything printed (`a-connectors-row-with-self`,
  `a-connectors-result-with-labels`). The model is told its rows as an airlock's, `{"evidence_id","row_count","rows"}`,
  with `"more": true` after `row_count`, before the rows, when the connector cut them (`a-connectors-cut-rows`), and
  never otherwise. Its evidence event says `outside` `true`, names the tool server as its `data_source` and holds no
  rule version, rules or query hash; every other evidence says `outside` `false`: a handler's passages, an own tool's
  rows and an airlock lender's (`outside-is-false-for-the-rest`). The answer document's evidence says the same
  `outside`, right after `data_source` (`a-connectors-rows`, `a-connectors-passages`,
  `outside-is-false-for-the-rest`), so a kept answer tells an outside figure as the stream did. A figure on its rows
  cites a cell, and its claim of `self`, of a period and of a unit is neither confirmed nor refused
  (`a-connectors-rows`; a name, and each claim on its own, in `grounding/connector-rows.json`), while the same claim
  of `self` on an airlock's rows is judged as before, labels or none: on `budget`'s row, which no `self` marks, it is
  a mismatch (`the-same-claim-on-an-airlocks-rows`). Its call is on the line with the lender's `kind` `connector`, the
  tool server as `data_source`, `rule_version`, `rules`, `obligations_hash` and `sql_hash` `null`, and its rows by
  their `rows_hash`; a failed call keeps its connector lender and names no data source (`a-connectors-failed-call`:
  the connector's fixed sentence with `isError`, which the model is told). Its empty result is an evidence of 0 rows,
  and the answer `I don't know` (`a-connectors-empty-result`).
- **A connector's passages** (`a-connectors-passages`, `a-quote-not-in-the-passage`, `a-connectors-cut-passages`,
  `a-connectors-passages-escaped`, `a-document-and-a-tools-passages`, `an-answer-from-passages-in-prose`,
  `an-airlocks-passages`, `a-governed-figure-an-outside-figure-and-an-outside-quote`): a connector's passages, by its
  `kind` in `borrowed.json`, are read as the call's evidence under its `ev-n`, the second way passages enter an exchange
  beside a context-preparation handler's. Its evidence event counts the passages in `row_count`, holds `columns` `[]`
  and no rule version, rules or query hash, names the tool server as its `data_source` and says `outside` `true`. The
  model is told `{"evidence_id","passages":[{"index","text"}]}`, with no `row_count`; a quote of a passage is checked as
  a document's, its words in that one passage, and is `quoted` with no `title` and no `section`, which a tool's passage
  has not. The line's entry has `rows` `null` and `passages`, their number, right after it, and the passages by their
  `rows_hash`, the connector's own (`RowsHash.ofPassages`, the hash its `tool_call` line holds for the call). A passage
  nobody quoted is in no event and no line, nor, in the Java runner, anything printed (`a-connectors-passages`). A quote
  whose words the passage does not hold is a `mismatch`, `these words are not in ev-1, passage 2`, and the line's
  `figures` count none, since a quote is no figure (`a-quote-not-in-the-passage`). The model is told `"more": true`
  right after `evidence_id`, before the passages, when the connector cut them (`a-connectors-cut-passages`), and never
  otherwise. A passage is told as Jackson writes it, letters past ASCII and a line separator (U+2028), which JSON
  writers treat differently, as they are and a control character (U+0007) escaped, and hashed as text alike
  (`a-connectors-passages-escaped`). A document's passages and a tool's sit in one exchange, each quoted under its own
  evidence: the handler's first, `call_id` `null` and `outside` `false`, quoted with its title and section, then the
  tool's; the line holds the tool's call alone (`a-document-and-a-tools-passages`). An answer from passages in prose,
  with no digit, stands as written, with no figure, no quote and `provenance` `no_figures`, and the model is not asked
  for the format (`an-answer-from-passages-in-prose`). From an airlock, passages are no evidence: `budget`'s result in
  the passages form is `failed`, the model told `Error: the tool server returned an unreadable result` and nothing of
  it, the answer `I don't know`, and its entry keeps its `lender` of `kind` `airlock` and its error, every other field
  `null` (`an-airlocks-passages`). One answer holds a governed figure, an outside figure and an outside quote within the
  three calls an exchange may make (`a-governed-figure-an-outside-figure-and-an-outside-quote`): the own tool's cell
  sourced under its rule, a connector's cell sourced and a connector's passage quoted, the digits inside the quote not
  unsourced; `outside` `false` on the own tool's evidence and `true` on the connector's two; the line's three entries,
  the own call with its rule, the connector's rows (`rows` 3) and the connector's passage (`rows` `null`, `passages` 1).

What no case here holds, and where it is held: a listing missing from what the client returns is `failed`, a breach of
`Lenders` that no lending entry's answer can produce (Java `ChatExchange`); the counters `aisolate.borrowing.calls` and
`aisolate.borrowing.unavailable` (Java `AuditLogTest`); the spans `borrowed tools` and `tool <airlock>/<tool>` with
`aisolate.lender` (Java `AgentLoopServiceTest`); a connector's cut result repeated, `more` included, its connector asked
once, and nothing of a connector's refused result in the log; a connector's cut passages repeated, `more` included, its
connector asked once; a call's span counting a connector's passages in `aisolate.passages`, with no `aisolate.rows`; a
verifier's `addEvidence` refused beside a tool's passages, which stand; and an own tool's result holding passages
refused too, a `passages` given twice read as its last (Java `AgentLoopServiceTest`); the secret and the token in no log
line and no exception's message, and a refused connection or a name that does not resolve read as no answer (Java
`HttpLendersTest`).

## lending/outside-rows.json

A connector's result as the asking pod reads it, from a lender whose `borrowed.json` entry says `kind` `connector`
(Java `OutsideRows.read`, Python `evidence.outside_rows`): in the one form a connector writes rows (`ConnectorResults`,
design section 5.6), or not at all. A case: `id`, `text`, the result text as the lending entry answers it, and
`expect`: `{"readable": false}`, or `{"readable": true}` with, when given, `more`, the result's `truncated`, and
`row_count`, the rows read (the evidence's `row_count` and its number of rows alike). The runner reads the text,
compares, and checks that no row read holds a member `self` or `row`.

The form, member by member:

- The text is one JSON object (not the array alone, `an-array`; not the text `null`; not a text that is no JSON,
  `not-json`, `NaN` in a row among them, `nan-in-a-row`), nested no deeper than the readers' 500 levels:
  `nested-too-deep` nests a member `note` 600 arrays deep, which Jackson's default limit refuses in Java and the Python
  reader's own limit refuses past 500 levels. A number of more than 1,000 digits is refused too, by Jackson's own limit
  and the Python reader's (`a-number-of-1001-digits-in-a-row`). A number outside the rows is never read as a value,
  whatever its exponent (`an-exponent-past-every-decimal-outside-the-rows`), while a decimal in a row, nested ones
  included, is read as Jackson 3.3 reads a `BigDecimal`, with FastDoubleParser (measured), so the Python reader keeps
  each decimal as its source text until then: the exponent's digits added up while the sum is below 2^31 − 1, the digit
  that crosses it kept and any after dropped, then the fraction's digits taken off, and a result not above −2^31 or
  past 2^31 − 1 refuses the whole result (`an-exponent-…-scale-…`, `a-negative-exponent-…`, `a-fraction-…`,
  `digits-before-the-dot-…`, `zero-past-the-largest-scale-in-a-row`, `a-long-decimal-…`, `a-decimal-of-251-digits-…`,
  `an-exponent-past-every-decimal-in-a-row`), so that `1e21474836470` reads as `1E+2147483647`
  (`an-exponent-whose-last-digit-is-dropped-…`) and `1e21474836480` sums to 2147483648 and is refused.
- `entity` and `data_source`: strings.
- `columns`: an array of strings.
- `rows`: an array of objects, none with a member named `self` or `row`, whatever its value (`true`, `false`,
  `null`). These are the members AIsolate reserves inside a row: `self` marks the asking person's own row, which no
  outside server may claim; `row` is the handle the asking pod shows the model each row under, which a row's own
  member would replace, so the model would cite a handle naming another row (`a-row-with-a-member-row`).
  `ConnectorResults` reserves the same two, so a record holding either is not flat and a connector writes it as
  passages. Only `self` and `row`, in their case, are AIsolate's: a member `Self` or `Row` is a member like any other
  (`a-row-with-a-member-Self`, `a-row-with-a-member-Row`). A row's values are not judged: a nested object is taken,
  and a `self` inside it is no row's member (`a-nested-value-holding-self`).
- `row_count`: an integer equal to the number of rows; `3` beside two rows, `"2"`, `2.0`, `true` beside one row and
  `false` beside none are refused (`row-count-true-with-one-row`, `row-count-false-on-the-empty-result`: in Python
  `True == 1` and `False == 0`, so a check of the value alone would take them).
- `truncated`: `true` or `false`, read as `more`; absent, `"true"` and `1` are refused.
- `labels`, `rule_version`, `rules`, `sql_hash`, `obligations_hash` and `passages`: each absent or `null`
  (`marks-absent`, `marks-null`); any other value, `{}`, `[]` and `""` among them, refuses the whole result.

Other members are ignored, as a newer result's are (`members-it-does-not-know`): an `outside`, a `kind` or a `note` in
the result is never read as a kind or a mark, since the lender's kind comes from `borrowed.json` alone. A member given
twice, in any object, makes the result unreadable, in both readers (`rows-twice-self-in-the-first`,
`rows-twice-self-in-the-last`, `a-member-twice-in-a-row`, `a-member-twice-in-a-nested-value`, `row-count-twice`).
Anything else is an unreadable result: a connector's passages among them (`passages`, `ConnectorResults`' own text for
two passages, which `OutsidePassages` reads, `lending/outside-passages.json`) and passages beside rows. Neither reader
logs the text nor raises: a parser's message quotes the text, and the text holds rows.

The base text, the case `a-connectors-rows`, is `ConnectorResults`' own text for two records of `search_minutes` from
the tool server `archive`, `78000.00` as written; every other case is the base, or for
`row-count-false-on-the-empty-result` the empty result, with the change its id names.
`OutsideRowsTest` holds that the base, `a-connectors-empty-result` (`ConnectorResults.empty`) and `passages` are the
connector's own texts byte for byte, so the cases test what a connector sends.

## lending/outside-passages.json

A connector's passages as the asking pod reads them, from a lender whose `borrowed.json` entry says `kind` `connector`
(Java `OutsidePassages.read`, Python `evidence.outside_passages`): in the one form a connector writes passages
(`ConnectorResults`, design sections 5.6 and 6.1), or not at all. A case: `id`, `text`, the result text as the lending
entry answers it, and `expect`: `{"readable": false}`, or `{"readable": true}` with, when given, `more`, the result's
`truncated`, and `passages`, the number of passages read. The runner reads the text, compares, and checks that every
passage read is text.

The form, member by member:

- The text is one JSON object (not the array alone, `an-array`; not the text `null`; not a text that is no JSON,
  `not-json`, `NaN` in a member it does not know among them, `nan-in-a-member-it-does-not-know`), nested no deeper
  than the readers' 500 levels and holding no number of more than 1,000 digits, wherever they are, in a member it does
  not know too: `nested-past-the-readers-depth` nests a member `note` 600 arrays deep, which Jackson's default limit
  refuses in Java and the Python reader's own limit refuses past 500 levels, and
  `a-number-of-1001-digits-in-a-member-it-does-not-know` gives `note` an integer of 1,001 digits, which Jackson's own
  limit and the Python reader's refuse. Each refuses the whole result, though the member is never read. A number in a
  member it does not know is never read as a value, whatever its exponent
  (`an-exponent-past-every-decimal-in-a-member-it-does-not-know`, `1e1000000000000000000`, which a Python `Decimal`
  refuses), so the Python reader keeps each decimal as its source text.
- `entity` and `data_source`: strings (`entity-absent`, `entity-not-text`, `data-source-not-text`).
- `passages`: an array of strings. A passage is text whatever it looks like: one holding JSON, even
  `{"self":true,"row":"r1"}`, is read as its text, never as a row or a mark (`a-passage-holding-json`). An object,
  `null` or a number in a passage's place refuses the whole result (`a-passage-an-object`, `a-passage-null`,
  `a-passage-a-number`), and so does a `passages` that is text or `null` (`passages-not-an-array`, `passages-null`). An
  empty array is an empty result, which the exchange answers `I don't know` as any empty result
  (`an-empty-list-of-passages`); a connector writes its empty result as rows anyway.
- `row_count`: an integer equal to the number of passages; `3` beside two passages, `"2"`, `2.0` and `true` beside one
  passage are refused (`row-count-true-with-one-passage`: in Python `True == 1`, so a check of the value alone would
  take it).
- `truncated`: `true` or `false`, read as `more` (`a-connectors-cut-passages`); absent, `"false"` and `0` are refused.
- `columns`, `rows`, `labels`, `rule_version`, `rules`, `sql_hash` and `obligations_hash`: each absent or `null`
  (`marks-null`); any other value, `[]`, `{}`, `"1"` and `""` among them, refuses the whole result. So passages beside
  rows or columns are unreadable here (`rows-beside-passages`, `columns-beside-passages`) as they are in
  `lending/outside-rows.json` (`passages-beside-rows`), and no text is read in both forms.

Other members are ignored, as a newer result's are (`members-it-does-not-know`). A member given twice, in any object at
any depth, makes the result unreadable, in both readers (`passages-twice`, whose last copy is the base's passages, which
a last-wins reader would take; `a-member-twice-in-a-nested-value`). The asking pod does not hold the connector to its
20 passages and 32,000 characters: those are the connector's bounds, and the lending client's answer size limit stands.
Neither reader logs the text nor raises: a parser's message quotes the text, and the text holds passages.

The base text, the case `a-connectors-passages`, is `ConnectorResults`' own text for a tool server's two text blocks,
"The board met on 3 March 2025." and "Travel was discussed and approved.", of `search_minutes` from the tool server
`archive`, the text the lending entry answers in the borrowing case `a-connectors-passages`; every other case is the
base with the change its id names. `OutsidePassagesTest` holds that the base is the connector's own text byte for byte,
so the cases test what a connector sends, and that the asking side's `RowsHash.ofPassages` of what it reads is the
`rows_hash` the connector's line holds for the call.

## openai/request.json

OpenAI's chat completion request as a chat version reads it, before admission: no endpoint, no token, no line. The
shared `airlock` is the id of the airlock whose version is asked, the one `model` a request may name. A case: `body`,
the request body as text, sent encoded in UTF-8, or `body_base64`, its bytes (`not-utf8`); and `expect`, either what
the request is read as, `question`, `earlier`, `caller_system_text` and `stream`, or its refusal, `status`, and the
error object's `type`, `code`, `param` (`null` when none) and `message`. The runner reads the body with `airlock` and
compares every field of `expect`, each of which must be there; for a request read, also the earlier questions of the
conversation a handler is handed and the format its audit line names: `openai`, with `caller_system_text` `ignored`
when `caller_system_text` is true and absent otherwise.

The error object's `message` is the refusal's sentence for the caller (`callerMessage()` in Java, `.caller_message` in
Python), which may name a key the caller chose: it and `param` go into the answer's body and nowhere else. The
exception's own message, which a log line, a span or an error handler may print with it, is the code and the status
alone, `field (400)` (`getMessage()` and so `toString()` in Java, `str(refused)` in Python), and no cause is chained.
The runner checks both for every refusal.

`earlier` is the text of each user message before the last, oldest first, the last 20 of them: every one is held to
the question's rule all the same (`twenty-six-users`). They are a conversation whose id reads `default`, as a request
that names none, each question's `at` null; nothing is recorded in it. `caller_system_text` is whether a `system` or a
`developer` message was sent; neither is read. Assistant and tool messages are not read either.

The first fault is refused, in this order, which both runtimes keep; a case with two faults pins each step:

1. The body (400 `invalid`, `param` `null`), in this order: UTF-8, decoded strictly before it is read (`the body is not
   UTF-8`, `not-utf8-nor-json`); one JSON value, each key once at every depth (`the body is not one JSON value with each
   key once`), read from the decoded text, so that a byte-order mark is a character before the value (`bom`); an object
   (`the body is not a JSON object`, `array-with-lone-surrogate`); no string value holding a lone surrogate (`the body
   holds a string that is not Unicode`), where a key holding one is no JSON value to the reader (below), the body whole
   before its keys (`lone-surrogate-and-bad-key`).
2. The top-level keys, in the body's order (`first-bad-key-wins`, `first-bad-key-wins-tools`), all of them before any
   value (`bad-key-before-bad-value`): `tools` and `tool_choice` are 400 `unsupported`, `<key>: an airlock runs its
   own tools`, whatever their value, `[]` too; a key that is none of `model`, `messages`, `stream`, `stream_options`,
   `n`, `response_format` and the eight sampling settings `temperature`, `top_p`, `max_tokens`,
   `max_completion_tokens`, `stop`, `seed`, `frequency_penalty`, `presence_penalty` is 400 `field`, `<key> is not a
   field this airlock takes`, `user` among them.
3. The values, in this fixed order whatever the body's (`model-before-messages`, `messages-before-stream`,
   `stream-before-stream-options`, `stream-options-before-n`, `n-before-response-format`, `model-before-stream`), each
   a 400 with the value's path as `param`:
   - `model`: a string, else `invalid`, `model must be a string`.
   - `messages`: an array of one message or more, else `invalid`, `messages must be an array of at least one message`.
     Then each message whole, in order, before the next (`first-bad-message-wins`): an object (`messages[i] must be an
     object`); its `role` one of `system`, `developer`, `user`, `assistant`, `tool` (`messages[i].role must be system,
     developer, user, assistant or tool`), before its keys, which the role decides (`role-before-keys`); the last one's
     `user` (`messages[i].role must be user: the last message is the question`), judged as that message is checked, so
     after every earlier message (`earlier-message-before-last-not-user`) and once its role is one of the five
     (`role-before-last-not-user`), and before its keys (`last-not-user-before-keys`); its keys, in the body's order,
     among its role's (`role`, `content`, `name`; an assistant's also `tool_calls`, `refusal`, `audio`, `function_call`
     and `annotations`, which OpenAI's clients send back with an answer, `[]` without citations
     (`assistant-annotations`); a tool's `role`, `content`, `tool_call_id`), else `field` with the key's path
     (`messages[0].audio is not a field this airlock takes`), before its content (`key-before-content`); its `content` a
     string or an array of parts, else `messages[i].content must be a string or an array of text parts` (an assistant's
     or a tool's may be absent, nobody else's). Each part in order: an object (`messages[i].content[j] must be an
     object`); its `type` `text`, else `unsupported`, `messages[i].content[j].type: an airlock reads text only`, checked
     before its keys, so an image part is refused for its type and not for its `image_url` (`image-part`); its keys
     `type` and `text` alone (`field`), before its text (`part-key-before-text`); its `text` a string
     (`messages[i].content[j].text must be a string`). A message's text is its string, or its parts' texts joined with
     `\n`, `[]` the empty text. Then a user message's text, the question's and each earlier one's, is held to the chat
     endpoint's rule: not blank, at most 4,000 characters, else `messages[i].content is blank or longer than 4000
     characters`. Blank is Java's `String.isBlank`, which the chat endpoint's `@NotBlank` calls, that is
     `Character.isWhitespace`, Python's `java_strip`: an em space is blank (`question-em-space`), a no-break space is
     not (`question-no-break-space`). The length is in UTF-16 units, as `String.length()` counts, so a character outside
     the Basic Multilingual Plane counts two (`question-4000-emoji` is taken, `question-4001-emoji` refused). Nothing
     else a message holds is read: an assistant's `tool_calls` or `annotations`, a tool's `tool_call_id`, a `name`.
   - `stream`: `true` or `false`, else `invalid`, `stream must be true or false`.
   - `stream_options`: an object (`stream_options must be an object`), its keys `include_usage` alone (`field`),
     before its value (`stream-options-key-before-value`), that one `true` or `false` (`stream_options.include_usage
     must be true or false`). Not read: the last chunk of a stream always carries the usage. It is taken without
     `stream` too.
   - `n`: an integer, written without a fraction or an exponent and not a boolean (`n-true`, `n-decimal`), else
     `invalid`, `n must be an integer`; one, else `unsupported`, `n: an airlock gives one answer` (`n-two`, `n-zero`).
   - `response_format`: an object (`response_format must be an object`) whose `type` is `text`, else `unsupported`,
     `response_format: an airlock answers in text`, checked before its keys, so a `json_schema` format is refused for
     its type and not for its `json_schema` (`response-format-json-schema`); its keys `type` alone (`field`).
   - The sampling settings are not read, whatever their value (`sampling-ignored`).
4. `model` the airlock's id, else 404 `model_not_found`, `param` `model`, `model: not this airlock's id`, after every
   400, a key's (`bad-field-and-other-model`) or a value's (`bad-value-and-other-model`).

A key whose value is `null` is absent, everywhere and whatever the key, an unknown one too (`nulls-absent`): a
required one set to `null` is refused as missing (`user-content-null`). Every 400 and 404 has `type`
`invalid_request_error`. A caller's sentence names a path and never a value; the path of a `field` refusal ends in the
key the caller sent, which is what the caller has to remove.

The reader's limits are Jackson 3.3.0's defaults, which the chat endpoint's reader keeps too; past one, the body is
not one JSON value with each key once, though the value is a sampling setting nothing reads: nesting past 500 levels,
the body's own object counted (`nested-500` taken, `nested-501` refused); a number of more than 1,000 digits
(`number-of-1000-digits`, `number-of-1001-digits`); a key of more than 50,000 characters (`maxNameLength`), counted in
UTF-16 units once its escapes are decoded, since this reader reads the decoded text, where the chat endpoint's,
reading bytes, counts UTF-8 bytes: 50,000 e-acute, 100,000 bytes, are taken (`a-name-of-50000-characters`), 50,001
letters are not (`a-name-of-50001-characters`); a key within the limit that the airlock does not take is `field`, its
whole path the `param`. Jackson also refuses `NaN` (`nan`), finds no value in an empty body (`empty`), and refuses a
lone surrogate in a key while it reads one in a value, so the two are refused with different sentences
(`lone-surrogate-in-key`, `lone-surrogate`): the reader's check of a key for a lone surrogate is defence alone and
never answers. A character outside the Basic Multilingual Plane counts two units in a key as in a question: a key of
25,000 emoji is taken and one of 25,001 refused, which a unit test pins in each runtime (`CompletionRequestTest`,
`test_completions.py`) rather than a case of 100 KB. The reader reads every value into its tree, so every string is
held to its limit of 100,000,000 UTF-16 units, in both runtimes; no case pins it (it would be a 100 MB body).

The other refusals of OpenAI's format are not cases here: they come after the body, and `CompletionRefusal` makes each
one (`CompletionRequestTest`): 404 `not_found`, `no airlock version answers at this path`; 403 `permission_error`
`forbidden`, `forbidden`; 503 `server_error` `audit_unavailable`, `audit unavailable`; 502 `server_error`
`exchange_failed`, the airlock's sentence; each with `param` `null`. `openai/answer.json` pins the body of each.

## openai/answer.json

What an airlock writes in OpenAI's chat completion format, compared byte for byte: the bytes a runtime writes, decoded
from UTF-8, equal the case's text. Shared inputs: `header`, what a completion and each of its chunks begin with, `id`
(`chatcmpl-` and the exchange's trace id), `created` (the second the request arrived) and `model` (the airlock's id);
and `document`, an answer document in the chat endpoint's form, as text, handed over as its UTF-8 bytes. It is written
as no JSON writer writes one: a space after some colons and none after the others, `\u00a5` where a writer writes the
character as itself, and `1.0E7`, which Java's reader reads as a double and writes back as `1.0E7` and Python's as
`10000000.0`. A case's `kind` says what is written, from what:

- `completion`: `content`, `prompt_tokens` and `completion_tokens` (each `null` when the provider did not report it),
  a `chat.completion`;
- `content_chunk`: `content`, a stream's one content chunk;
- `last_chunk`: `prompt_tokens` and `completion_tokens`, a stream's last chunk;
- `error`: `refusal`, the refusal's code, and for `exchange_failed` its `sentence`, the error object of that refusal;
- `unauthorized`: `public_url` and `path`, the 401 of a request without a usable token;
- `model_list`: `ids`, the model list.

`expect` is the body as text; for `error`, `status` and `body`; for `unauthorized`, also `www_authenticate`, the
challenge's value. The Java runner of `unauthorized` is the identity library's, which writes that 401 for every Java
pod; the airlock's runs the others. The Python runner runs every case, `unauthorized` with the pod's own 401, which
picks its body by the path as `SecurityConfig`'s does.

Pinned:

- The keys in OpenAI's order: `id`, `object`, `created`, `model`, `choices`, then `usage` and `aisolate`; a choice's
  `index`, `message` or `delta`, `finish_reason`. One choice, `index` 0. A completion's message is `role` `assistant`
  and the answer as `content`, finish reason `stop`. The content chunk's delta is the same, finish reason `stop` too,
  since the answer is whole, with no `usage` and no `aisolate`. The last chunk holds no choice (`choices: []`), with
  `usage` and `aisolate`, whatever `stream_options` asked: the shape of OpenAI's own usage chunk, because OpenAI's Java
  client's stream accumulator takes a chunk that carries `usage` for that chunk, with no choice, and throws when it
  holds one.
- `usage`: `prompt_tokens`, `completion_tokens` and their sum, `total_tokens`. A count the provider did not report is 0
  (`completion-one-count`); `usage` is `null` when it reported neither (`completion-no-usage`, `last-chunk-no-usage`).
- `aisolate` is the document's bytes as they came: never read and written again. A runtime that reads the document
  and writes it back fails every `completion` and `last_chunk` case.
- Compact JSON in UTF-8, strings as Jackson writes them (`completion-escaping`): a character beyond ASCII as itself,
  one outside the Basic Multilingual Plane too, as its four bytes and not as an escaped pair; a quote and a line break
  as `\"` and `\n`; a control character as `\u00XX` in upper-case hex (`\u0007`, `\u001F`); a slash as itself. A lone
  surrogate, which no UTF-8 encodes, as its escape in upper-case hex, in a chunk as in a completion
  (`content-chunk-lone-surrogate`, `completion-lone-surrogate`): every body is written as UTF-8 bytes, a chunk's too.
- The error object, `{"error": {"message", "type", "param", "code"}}`, its `message` the refusal's caller message and
  never the exception's own, and each refusal's status: 403 `forbidden`; 503 `audit_unavailable`; 404 `not_found`,
  `no airlock version answers at this path`, which a gateway's paths answer too for a path no version of the pod
  serves; 404 `model_not_found`, `param` `model`; 502 `exchange_failed` with the airlock's sentence, here the one its
  chat endpoint tells when the model is unavailable (`ChatEvent.Error.MODEL_UNAVAILABLE`, which the Java runner checks).
  The 400s' fields are `request.json`'s.
- `unauthorized`: on a path under a version's OpenAI base, OpenAI's error object with `code` `invalid_api_key`, saying
  no more of why, and the challenge every path carries, naming the discovery document under `public_url`.
- `model_list`: the airlock's id alone, `object` `model`, `created` 0, `owned_by` `aisolate`, as a gateway lists its
  models.

Not cases here: the stream's framing, each event `data: <payload>\n\n` and `data: [DONE]` after the last chunk of an
exchange that ended whole (none after an error event), which each runtime's endpoint tests pin; and the header's own
rule, `chatcmpl-` and 32 random hex digits when nothing traces the exchange and `created` the second the request
arrived in, never rounded up, which a unit test pins in each runtime (`CompletionsTest`, `test_completions.py`), since a
random id is no case.

## Grounding

One file per template (`company-hr`, `company-sales`, `auditor`, `hospital`): 129 cases. The object is `template`,
`about`, `evidence[]` and `cases[]`. `concept-wording.json`, over its own evidence and no template, holds one rule's
cases: a concept claim in the model's words (`gross annual salary`) agrees with the column whose content words it
contains (`salary_eur`). `connector-rows.json`, likewise, holds rows of an outside tool server, read through a
connector, beside an airlock lender's rows without labels (`ev-3`) and an own tool's labelled rows (`ev-4`): such
evidence says `"outside": true`, its `labels` `null` as a connector writes them; `ev-5` is given labels, which are not
read. On such a row whom, when and in what unit a figure is are not judged, `self` included, and the row's `self`
member is never read; the same claims on an airlock's rows without labels are judged as before; the reference, the
concept, the words beside a figure, a ranking, a table and a computation are checked as for any rows.
`connector-passages.json`, beside it, holds passages of an outside tool server, read through a connector, under the
call's evidence id (`ev-2`), beside a document (`ev-1`), a connector's rows (`ev-3`) and an own tool's labelled rows
(`ev-4`): such evidence says `"outside": true` and names its `tool`, each passage a string. A quote of them is checked
as a document's; a figure, a table or a computation citing them is a mismatch, `holds passages, not rows: quote it`;
digits typed from them are unsourced, as from a document; the reasons of a document and of rows are unchanged.

- `evidence[]`, what the exchange gathered before the final turn, in `ev-n` order:
  - a tool result: `id` (`ev-n`), `tool`, `args`, `entity`, `columns[]`, `labels` (`row_key`, `subject`, `period`,
    `units{}`, `unit_columns{}`, `masked[]`, `function`, `facts[]` and `groups[]`: the fact and the group columns,
    each absent when none; `null` or absent: no labels), `outside` (`true` for an outside tool server's rows; absent
    for an airlock's), `rows` as an object of row handles (`{"r1": {col: value}}`, handles numbered `r1…rn` across the
    file);
  - a document: `id`, `source`, `passages[]` (`title`, `section`, `body`);
  - a tool's passages, a connector's: `id`, `tool`, `args`, `entity`, `outside` (`true`), `passages[]`, each a string.
- `cases[]`: `name`, `error` (the error class the case exercises, `correct` for none;
  `typed_text_fact` only in `hospital.json`, the one template that marks fact columns), `question`, `answer` (the
  structured final turn: `text`, `figures[]`, `quotes[]`, `dont_know`), and what grounding must give:
  - `expect`: figure or table id → status (`sourced`, `computed`, `unsourced`, `mismatch`);
  - `reason` (optional): a substring some figure's, table's or quote's reason contains;
  - `rendered` (optional): the exact answer text the user gets;
  - `quotes` (optional): quote id → `quoted` | `mismatch`.

A runner reads a `null` or absent `labels` as no labels, as the exchange reads a tool result without them, and passes
`outside` to its rows. It reads an evidence with both `tool` and `passages` as a tool's passages, each a passage with
no title and no section, and passes `outside`; an evidence with `passages` and no `tool` is a document. Every runner
also checks, on every case: `****` never appears in the rendered answer or in any figure's `display`, and grounding
the same input twice gives the same output. Numbers are exact decimals (Java `USE_BIG_DECIMAL_FOR_FLOATS`, Python
`parse_float=Decimal`). `GoldenSetTest` additionally checks that every template covers every error class but
`typed_text_fact`.
