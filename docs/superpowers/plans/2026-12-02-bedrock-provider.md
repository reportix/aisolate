# Bedrock Provider Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A third model provider, `bedrock`, answers in an airlock through Amazon Bedrock's Converse API in both runtimes, with tools and the answer format, its IAM access keys kept as an API key is, a residency notice and setting, and proof against a local stub and, opt-in, the real service.

**Architecture:** The rules every component shares (the Region read from the URL, the residency of a model id, the cross-Region setting) live once per language in `libs/config` and `libs/runtime-python`, pinned by one shared case file. The Java airlock wraps Spring AI's `BedrockProxyChatModel` in a `ChatModel` of its own (schema adaptation, fallback, errors) on an AWS client AIsolate builds itself; the Python airlock maps Converse and signs requests by hand on `httpx2`, and its request is pinned as data the Java runtime produced. The backend, the AIsolate UI and the controller carry two keys where an `openai` model carries one; the controller holds back an airlock whose Bedrock model the install's setting does not admit; the chart gets the setting in its own merge request.

**Tech Stack:** Java 25, Spring Boot 4.2.0, Spring AI 2.1.0 (`spring-ai-bedrock-converse`, which brings the AWS SDK for Java 2.55.14), Python 3.13 with `httpx2` 2.16.2 and the standard library, Next.js with vitest, Helm.

**Spec:** `docs/superpowers/specs/2026-12-02-bedrock-provider-design.md`

## Global Constraints

- Nothing written anywhere (code, comments, tests, test data, docs, this plan's later edits, commit messages, branch names, merge request text) names the organisation that prompted this work, its people, the product it was compared with, or that country's AWS Region. The repository is published on GitHub.
- `CONTRIBUTING.md`: Conventional Commits, one concern each, every commit signed off (`git commit -s`); Java tests `given<State>_when<Action>_then<Outcome>` with `// Arrange`, `// Act`, `// Assert`, the same logic over inputs one `@ParameterizedTest`; Python tests `test_given_…_when_…_then_…` with the same three comments. Vocabulary: never "application", "app" or "turn" in new text: write "the final model call" or "the format request" where the design says "final turn".
- A change to behaviour updates the page in `docs/` that describes it, in this merge request.
- One branch, `feat/bedrock-provider`, in this checkout (never a worktree); one merge request in `aisolate/aisolate`, which bumps `version=` in `gradle.properties`; the chart's change is its own merge request in `aisolate/charts/aisolate`. Merge only when Federico Cavalieri asks; before CI runs, look at the open merge requests (one live pipeline in the repository).
- Where security or the audit trail is concerned the two runtimes behave identically: a conformance case under `conformance/cases/`, both runners.
- Names, kept exactly as the design gives them (the code gave no reason to change one): provider `bedrock`; the Secret's keys `accessKeyId` and `secretAccessKey`; the pod's `AISOLATE_LLM_<i>_ACCESS_KEY_ID` and `AISOLATE_LLM_<i>_SECRET_ACCESS_KEY`; the install setting `platform.llms.bedrock.crossRegion`, `any` (default), `geography` or `none`. The form's fields are `access_key_id` and `secret_access_key`, write-only, snake case as `api_key` is. The controller binds the setting as `aisolate.controller.llms.bedrock.crossRegion`.
- Spring AI stays at the version `gradle/libs.versions.toml` pins (2.1.0); the module takes its version from the BOM. The AWS SDK comes in at the version the module brings. No new Python dependency, no new npm dependency; every new jar carries a permissive licence (`docs/design-decisions.md`, Permissive dependencies only).
- No temperature and no retry by the client; connect timeout 5 s, read timeout the pod's model read timeout (`AISOLATE_MODEL_READ_TIMEOUT`, default `90s`).
- No exception message, log line or span carries a Bedrock response body: it can quote the conversation.
- Implementers run on Opus 5.5, or on Sonnet 5.5 for the tasks marked *mechanical*; every reviewer runs on Opus 5.5; nothing runs on Haiku. A refused or rate-limited model is retried, never substituted.

## What the code settled that the design left open

The design's decisions stand. These are the places where the code, or a measurement made while writing this plan, decided something the design left to the plan.

1. **The egress proxy (design 5.4, "the plan verifies").** It does not work by default. The AWS SDK's Apache client reads `http.proxyHost` for its default proxy scheme (`software.amazon.awssdk.http.apache.ProxyConfiguration`, scheme `http`, 2.55.14), and the controller sets only `-Dhttps.proxyHost`, `-Dhttps.proxyPort` and `-Dhttp.nonProxyHosts` in `JDK_JAVA_OPTIONS`. So AIsolate's client asks the JDK's `ProxySelector.getDefault()` for the endpoint's proxy, which applies exactly those options, and sets it on the Apache client explicitly. A test proves the CONNECT goes through the proxy.
2. **The module's async client.** `BedrockProxyChatModel` requires a `BedrockRuntimeAsyncClient` even when nothing streams. AIsolate passes a stand-in that refuses every call. That lets the build leave out `netty-nio-client` and `sts`, which the airlock does not use. Task 2 measures the jar before and after. Plan I (the model gateway) streams Converse and will need the async client and `netty-nio-client` back.
3. **The system name on spans and meters.** Spring AI names Bedrock's system `bedrock_converse` (`gen_ai.system`, and the label of `gen_ai_client_token_usage`). The Python runtime uses the same name, so a dashboard reads both runtimes alike. The catalogue's provider stays `bedrock`.
4. **The conversation's shape.** Measured on 2026-12-02 with this machine's `default` profile in eu-central-1: Converse accepts two user messages in a row (Amazon Nova Micro, Anthropic Claude Haiku 4.5), and the exchange sends them (the context, then the question). It refuses an assistant message with no content (`ValidationException: The content field in the Message object at messages.1 is empty. Add a ContentBlock object to the content field and try again.`), and the exchange can send one after an empty model reply. So both runtimes leave out an assistant message with no text and no tool call, and merge nothing.
5. **Where a Bedrock entry is refused.** The design names two places: the model's save and the pod's start. The shared loader refuses the same two faults too: a Bedrock entry without `secretRef`, and a URL whose host names no Region. The loader runs inside the backend's deploy and the controller, so the controller marks the airlock Invalid instead of starting a pod that refuses to start. The backend's version form and the deploy also refuse a version's own Bedrock model, with words that say to define it on the airlock.
6. **Residency classes.**
   - A *model id* is one whose first dot-separated label is a model provider Bedrock lists.
   - A *geography profile* starts with a geography code.
   - A *global profile* starts with `global`.
   - Anything else is *unknown*: an ARN, a profile the account made, or a provider or geography AWS adds later.
   - Both lists were measured on 2026-12-02 (below). An id outside them is unknown, which `geography` and `none` refuse. A list that has fallen behind therefore refuses a model; it never admits one wrongly.
7. **The deploy's output.** The CLI carries no `libs/config`. The backend's deploy result gains `notices`, one line per Bedrock model the version sees, and the CLI prints each as an info line.
8. **The loop's log line.** When the main model's credentials or access are refused, the pod's `model endpoint … failed with …` line carries the plain sentence of design 6.3, which holds no data. Today it carries the exception's type alone. This is how the operator learns "the credentials were refused" for the model that answers.
9. **Error classes.** Both runtimes classify a refusal by the AWS error code: the `x-amzn-ErrorType` header up to its first `:`, otherwise the body's `__type` after its last `#`.

   | Class | Codes or statuses | What AIsolate reports |
   |---|---|---|
   | credentials | `UnrecognizedClientException`, `InvalidSignatureException`, `SignatureDoesNotMatch`, `IncompleteSignatureException`, `MissingAuthenticationTokenException`, `InvalidClientTokenId`, `ExpiredTokenException` | the credentials sentence |
   | access | `AccessDeniedException` | the access sentence |
   | schema | `ValidationException` whose message contains `outputConfig`, on a request that carried one | the fallback |
   | transient | status 408, 429 or ≥ 500; `ThrottlingException`, `ServiceQuotaExceededException`, `ModelNotReadyException`, `ModelTimeoutException`, `ModelErrorException`, `ServiceUnavailableException`, `InternalServerException`; no answer at all (connect, read or call timeout) | model unavailable |
   | permanent | anything else | model unavailable |
10. **The request's incidental fields.** Spring AI sends some fields Python would not think of, for example `requestMetadata` (`{"messageType": "USER"}`), an `inferenceConfig` without values, and a `system` list. The Python request sends what `converse.json` pins, and that file is produced by running the Java runtime.
11. **The release notes.** `docs/releases/<version>.md` is written before a tag (`docs/release.md`, The release notes), and this plan makes no tag. The merge request's description carries the paragraph to copy into the next release's notes.
12. **The live tests.** This machine (x570e) has a `default` AWS profile that reaches Bedrock, which the handoff did not expect. Task 11 runs here once Federico Cavalieri approves the spend (cents); otherwise on p16.

Measured lists (2026-12-02):

- **Geography codes:** `us`, `us-gov`, `eu`, `apac`, `au`, `jp`, `ca`. `apac`, `au`, `eu` and `us` were listed by `aws bedrock list-inference-profiles` in eu-central-1, us-east-1 and ap-southeast-2. `us-gov`, `jp` and `ca` are AWS's documented codes for Regions this account does not list.
- **Model providers:** `ai21`, `amazon`, `anthropic`, `cohere`, `deepseek`, `google`, `luma`, `meta`, `minimax`, `mistral`, `moonshot`, `moonshotai`, `nvidia`, `openai`, `qwen`, `stability`, `twelvelabs`, `writer`, `xai`, `zai`. Most were listed by `aws bedrock list-foundation-models` in eu-central-1 and us-east-1. `ai21` and `luma` are providers whose models Bedrock offers in Regions not listed here.

## Review Focus

1. **A model id with `:` or `/`.** Examples: `amazon.nova-micro-v1:0`, and the ARN of a profile. The path carries `%3A` and `%2F`, and the Python signer encodes the path again for its canonical request. One encoding too few or too many is a 403 that reads as refused credentials. Pinned by botocore's own signature for such a request (Task 4) and by the `arn-model-id` case (Tasks 3, 5).
2. **An empty model reply, then the nudge towards the tools.** This puts an assistant message with no content in the conversation, which Converse refuses; it must be left out. Pinned by the `empty-assistant-left-out` case (Tasks 3, 5).
3. **An install whose egress goes through the proxy.** The Java client must CONNECT through `https.proxyHost`, and a host in `http.nonProxyHosts` must go direct (Task 2). The Python client must honour `HTTPS_PROXY` (Task 5).
4. **A refusal whose body quotes the conversation.** No exception message and no log line may carry the body. Every error test's body holds the sentinel `ROW-SECRET-7731`, asserted absent from the message and the captured log (Tasks 2, 5, 6).
5. **A geography code or provider AWS adds later** (`sa.amazon.nova-micro-v1:0`, `newco.chat-v1`). It is unknown: `any` admits it; `geography` and `none` refuse it. Pinned in `bedrock.json` (Task 1) and in the controller (Task 9).

---

### Task 1: The Bedrock rules both configuration libraries share

**Files:**
- Create: `libs/config/src/main/java/com/reportix/aisolate/config/BedrockModels.java`
- Create: `conformance/cases/llm/bedrock.json`
- Create: `libs/config/src/test/java/com/reportix/aisolate/config/conformance/BedrockModelsConformanceTest.java`
- Create: `libs/runtime-python/src/aisolate_runtime/bedrock.py`
- Create: `libs/runtime-python/tests/conformance/test_bedrock.py`
- Modify: `conformance/README.md` (a layout row and a `## llm/bedrock.json` section)

**Interfaces:**
- Produces, Java, `public final class BedrockModels` (no instances):
  - `static final String REGION_RULE = "names no AWS Region: a Bedrock URL's host holds bedrock-runtime.<region>, as in https://bedrock-runtime.eu-central-1.amazonaws.com"`
  - `static String region(String url)`: the Region, or null.
  - `static final List<String> GEOGRAPHIES` and `static final List<String> MODEL_PROVIDERS`: the measured lists above, in that order.
  - `enum Kind { MODEL_ID, GEOGRAPHY, GLOBAL, UNKNOWN }`
  - `record Residency(Kind kind, String geography)` with `static Residency of(String modelId)` and `String notice(String modelId, String region)`.
  - `enum CrossRegion { ANY, GEOGRAPHY, NONE }` with `String value()` (`any`, `geography`, `none`), `static CrossRegion of(String value)` (`IllegalArgumentException` for any other value), `boolean admits(Kind kind)`, and `String problem(String modelId)` (null when it admits the model).
- Produces, Python, `aisolate_runtime.bedrock`: `REGION_RULE: str` (the same sentence) and `region(url: str) -> str | None`.

**Rules (both languages):**
- **Region.**
  - Take the URL's host, lower-cased: Java through `Urls.host`, Python through `urlsplit(url).hostname`.
  - Find the first label that is `bedrock-runtime` or `bedrock-runtime-fips`. The label after it is the Region when it matches `[a-z]{2}(-[a-z]+)+-[0-9]+` in full. Otherwise there is no Region.
- **Residency.**
  - A blank id, an id starting with `arn:`, and an id without a `.` are `UNKNOWN`.
  - Otherwise the first label decides: `global` → `GLOBAL`; one of `GEOGRAPHIES` → `GEOGRAPHY`, with that code; one of `MODEL_PROVIDERS` → `MODEL_ID`; anything else → `UNKNOWN`.
- **Admission.** `ANY` admits every kind; `GEOGRAPHY` admits `MODEL_ID` and `GEOGRAPHY`; `NONE` admits `MODEL_ID` alone.
- **Notices**, exact (`{id}`, `{region}` and `{geo}` are filled in):
  - `MODEL_ID`: `{id} is a model id: requests are processed in the Region of its URL, {region}.` Without a Region, the sentence ends at `URL.`
  - `GEOGRAPHY`: `{id} is a geography profile: requests are processed in one of the Regions of its geography, {geo}.`
  - `GLOBAL`: `{id} is a global profile: requests are processed in any commercial AWS Region.`
  - `UNKNOWN`: `{id} is no model id or profile AIsolate can place: AWS decides where requests are processed.`
- **Problem**, exact: `{id} is {a geography profile | a global profile | no model id or profile AIsolate can place}, which platform.llms.bedrock.crossRegion {value} does not admit`

**`bedrock.json`:** `{"description", "regions": [{"url", "region"}], "residency": [{"model", "url", "kind", "geography", "notice"}], "cross_region": [{"setting", "model", "problem"}]}`. `kind` is the enum's name in lower case. `geography` and `problem` are null where none applies.
- `regions`, at least:

  | URL | Region |
  |---|---|
  | `https://bedrock-runtime.eu-central-1.amazonaws.com` | `eu-central-1` |
  | `https://bedrock-runtime-fips.us-east-1.amazonaws.com` | `us-east-1` |
  | `https://vpce-0a1b2c3d-4e5f.bedrock-runtime.eu-west-1.vpce.amazonaws.com` | `eu-west-1` |
  | `https://bedrock-runtime.us-gov-west-1.amazonaws.com` | `us-gov-west-1` |
  | `https://bedrock-runtime.cn-north-1.amazonaws.com.cn` | `cn-north-1` |
  | `https://BEDROCK-RUNTIME.EU-CENTRAL-1.AMAZONAWS.COM:443/` | `eu-central-1` |
  | `https://bedrock.eu-central-1.amazonaws.com` (the control plane) | null |
  | `https://bedrock-runtime.amazonaws.com` | null |
  | `https://bedrock-runtime.example.com` | null |
  | `https://models.example.com` | null |
  | `http://127.0.0.1:8080` | null |
- `residency`: one case per geography code and per kind, including:
  - `eu.anthropic.claude-haiku-5-5` (geography `eu`)
  - `global.anthropic.claude-haiku-5-5`
  - `amazon.nova-micro-v1:0` with the first URL above (model id, notice naming `eu-central-1`)
  - `arn:aws:bedrock:eu-central-1:123456789012:inference-profile/eu.amazon.nova-micro-v1:0`
  - `sa.amazon.nova-micro-v1:0` and `newco.chat-v1` (both unknown)
  - `""` (unknown)
- `cross_region`: every setting against one id of each kind (12 cases).

- [ ] **Step 1: Write `bedrock.json` and both failing runners.** Java: `givenAUrl_whenItsRegionIsRead_thenTheCasesRegion`, `givenAModelId_whenPlaced_thenTheCasesKindGeographyAndNotice`, `givenASettingAndAModelId_whenAdmitted_thenTheCasesProblemOrNone`, each a `@ParameterizedTest` over the file, which is read through `aisolate.conformance.dir` as `LlmCatalogConformanceTest` reads its own. Python: `test_given_a_url_when_its_region_is_read_then_the_cases_region`, read with `tests/conftest.py`'s `case_file("llm/bedrock.json")`.
- [ ] **Step 2: Run them and see them fail.** `./gradlew :libs:config:test --tests '*BedrockModelsConformanceTest*'`, then `uv run --project libs/runtime-python --frozen pytest tests/conformance/test_bedrock.py`. Expected: compilation failure, then `ModuleNotFoundError`.
- [ ] **Step 3: Implement `BedrockModels` and `aisolate_runtime/bedrock.py` by the rules above.**
- [ ] **Step 4: Run both runners.** Expected: PASS.
- [ ] **Step 5: Add the README row and section.** The row is `cases/llm/bedrock.json` | the Region, residency and admission rules | `BedrockModels` | `libs/config` `BedrockModelsConformanceTest` | `libs/runtime-python/tests/conformance/test_bedrock.py` (regions only: Python needs no residency). Task 8 adds the AIsolate UI's reader to the row.
- [ ] **Step 6: Commit.** `feat(config): the Bedrock rules: the Region in the URL, residency, the cross-Region setting`

### Task 2: The Java provider on Spring AI's Converse module

**Files:**
- Modify: `apps/airlock/build.gradle.kts`, `apps/airlock/gradle.lockfile`
- Create: `apps/airlock/src/main/java/com/reportix/aisolate/airlock/infrastructure/config/BedrockClient.java`, `BedrockChat.java`, `BedrockLlm.java`
- Modify: `…/infrastructure/config/CatalogLlm.java` (permits `BedrockLlm`; two sentences), `LlmCatalog.java` (the entry's new components), `…/domain/chat/AgentLoopService.java` (the log line)
- Create: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/support/ConverseStub.java`
- Test: `…/infrastructure/config/BedrockLlmTest.java`, `BedrockClientTest.java`, and `…/domain/chat/AgentLoopServiceTest.java`

**Interfaces:**
- Produces:
  - `LlmCatalog.Entry(String id, String provider, String url, String model, @JsonIgnore String apiKey, @JsonIgnore String accessKeyId, @JsonIgnore String secretAccessKey, @JsonIgnore String region)`. The 4-argument and 5-argument constructors stay, and `toString` still leaves the keys out.
  - `static BedrockRuntimeClient BedrockClient.runtime(URI endpoint, Region region, AwsCredentialsProvider credentials, Duration readTimeout, ProxySelector proxies)`
  - `static final BedrockRuntimeAsyncClient BedrockClient.NO_ASYNC`: every call throws `UnsupportedOperationException("the airlock does not stream")`.
  - `BedrockLlm(LlmCatalog.Entry entry, AwsCredentialsProvider credentials, ObservationRegistry observations, Duration readTimeout)`: package-private; uses `ProxySelector.getDefault()`.
  - `final class BedrockChat implements ChatModel`, with `BedrockChat(ChatModel converse, LlmCatalog.Entry entry)` and `static String closedSchema(String schema)`.
  - `static LlmException CatalogLlm.credentialsRefused(LlmCatalog.Entry)`: `<model> (model <id>): the credentials were refused; set them again on the model in AIsolate`
  - `static LlmException CatalogLlm.accessDenied(LlmCatalog.Entry)`: `<model> (model <id>): access was denied; the credentials may not invoke it, or the account lacks the model`
  - `ConverseStub` (test support): a JDK `HttpServer` on 127.0.0.1 that answers a scripted queue of `Answer(int status, Map<String,String> headers, String body, Duration delay)` and records `Request(String method, String rawPath, Map<String,String> headers, String body)`.

**Behaviour:**
- `BedrockClient.runtime` builds the client as follows:
  - Apache HTTP client, connection timeout 5 s, socket timeout `readTimeout`.
  - The proxy is `proxies.select(endpoint)`. When it is an HTTP proxy, set `ProxyConfiguration.builder().endpoint(URI.create("http://" + host + ":" + port))`; otherwise set no proxy. Either way, with `useSystemPropertyValues(false)` and `useEnvironmentVariableValues(false)`.
  - `endpointOverride(endpoint)`, `region(region)`, `credentialsProvider(credentials)`.
  - `retryStrategy(AwsRetryStrategy.doNotRetry())`, and no API call timeout of its own: the exchange's budget is the loop's.
- `BedrockLlm` builds the chat model as follows:
  - `new BedrockProxyChatModel(client, BedrockClient.NO_ASYNC, BedrockChatOptions.builder().model(entry.model()).build(), observations, ToolCallingManager.builder().observationRegistry(observations).build())`, with `setObservationConvention(CatalogLlm.chatSpans(entry))`, wrapped in `BedrockChat`.
  - The endpoint is `entry.url()`. The Region is `Region.of(entry.region())`.
  - `embed` throws `CatalogLlm.cannotEmbed(entry)` before any request. That method is the one place where a per-family mapper goes later (design 8).
- `BedrockChat.call(Prompt)`:
  1. Leaves out every `AssistantMessage` with no text and no tool call.
  2. If the options are `StructuredOutputChatOptions` with an output schema, it sends `closedSchema(schema)` in its place, or no schema once this model has refused one.
  3. Calls the module. On an `AwsServiceException` it classifies by the table in "What the code settled" item 9:
     - schema: remember the refusal (an `AtomicBoolean` per instance, until the pod restarts) and send the same prompt again without the schema, once;
     - credentials: `credentialsRefused`;
     - access: `accessDenied`;
     - transient: `TransientAiException("HTTP <status> <code>")`;
     - permanent: `NonTransientAiException("HTTP <status> <code>")`.

     An `SdkClientException` becomes `TransientAiException(<its simple class name>)`. The service's message is read only to recognise the schema refusal, and never kept.
  4. Drops every `ReasoningPart` from each generation's `AssistantMessage`, keeping its text, its tool calls and the response's metadata.
- `closedSchema`: parse with Jackson; on every object node whose `type` is `object`, put `additionalProperties: false` at the end; write it back compactly.
- `AgentLoopService`: the `model endpoint {} failed with {}` line names the message of an `LlmException` found in the cause chain, otherwise the simple class name, as today.

- [ ] **Step 1: Measure the jar before.** Run `./gradlew :apps:airlock:bootJar` and note `stat -c %s apps/airlock/build/libs/airlock.jar`.
- [ ] **Step 2: Add the dependency.** Add `implementation("org.springframework.ai:spring-ai-bedrock-converse") { exclude(group = "software.amazon.awssdk", module = "netty-nio-client"); exclude(group = "software.amazon.awssdk", module = "sts") }` with a comment naming why. Refresh the lock with `./gradlew :apps:airlock:dependencies --write-locks`. List the added jars with `./gradlew :apps:airlock:dependencies --configuration productionRuntimeClasspath` and check each one's licence.
- [ ] **Step 3: Write `ConverseStub` and the failing tests.**

  `BedrockLlmTest`. Each test builds an `Entry` with `url` = the stub, region `eu-central-1`, keys `AKIDEXAMPLE` and `wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY`, and model `eu.anthropic.claude-haiku-5-5`.
  - `givenAQuestion_whenAsked_thenOneConverseRequestSignedForTheUrlsRegion`: path `/model/eu.anthropic.claude-haiku-5-5/converse`; `authorization` matches `AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/\d{8}/eu-central-1/bedrock/aws4_request, .*`; the answer's text is returned.
  - `givenATool_whenTheModelCallsIt_thenTheResultGoesBackAsAToolResultBlock`: through a `ChatClient` with Spring AI's tool-calling advisor; the stub answers `toolUse` (stop reason `tool_use`), then text. The second request carries `toolResult.toolUseId` equal to the first answer's id.
  - `givenTheAnswerFormat_whenAskedInFormat_thenTheSchemaClosedOnEveryObject`: `outputConfig.textFormat.structure.jsonSchema.schema` equals `closedSchema` of the schema sent, and every object in it has `"additionalProperties":false`.
  - `givenAModelRefusingOutputConfig_whenAskedInFormat_thenAskedAgainWithoutAndNeverAgain`: the stub answers 400 `ValidationException` `{"message":"This model doesn't support the outputConfig field"}`, then 200 twice. Requests 2 and 3 have no `outputConfig`, and the reply is request 2's text.
  - `givenBedrocksRefusal_whenAsked_thenItsSentenceOrItsKind`: parameterised over the item 9 table, at least one code per class. The body is `{"message":"ROW-SECRET-7731"}`, absent from the exception's message. Exactly one request is made: no retry.
  - `givenAModelSlowerThanTheReadTimeout_whenAsked_thenTransientWithinTheTimeout`: read timeout 300 ms, stub delay 2 s; it ends in under 1.5 s.
  - `givenReasoningBesideTheText_whenAnswered_thenOnlyTheTextRemains`: the answer's content is `[{"reasoningContent":{"reasoningText":{"text":"thinking"}}},{"text":"Hello."}]`.
  - `givenAnEmptyAssistantMessage_whenSent_thenItIsLeftOut`
  - `givenAnyModel_whenAskedToEmbed_thenCannotEmbedAndNothingSent`
  - `givenAChat_whenObserved_thenTheSpanNamesTheLlmAndTheMeterCountsTheTokens`: `aisolate.llm` = the entry's id; `gen_ai_client_token_usage` with `gen_ai_system="bedrock_converse"`. Reuse `support/Observations`.

  `BedrockClientTest`. It is `@ResourceLock(Resources.SYSTEM_PROPERTIES)` and restores the properties it sets.
  - `givenTheControllersProxyOptions_whenBedrockIsCalled_thenTheConnectGoesThroughTheProxy`: a local proxy stub that records the CONNECT line and closes. It sets `https.proxyHost=127.0.0.1`, `https.proxyPort=<stub>` and `http.nonProxyHosts=localhost|*.svc`, calls `https://bedrock-runtime.eu-central-1.amazonaws.com`, and expects `["bedrock-runtime.eu-central-1.amazonaws.com:443"]` and an `SdkClientException`.
  - `givenAHostInNonProxyHosts_whenCalled_thenNoConnectReachesTheProxy`: the endpoint is `https://models.svc`.
  - `givenTheModuleWithoutNettyOrSts_whenTheModelIsBuilt_thenItAnswers`: build a `BedrockLlm` and ask the stub once.

  `AgentLoopServiceTest`:
  - `givenTheMainModelsCredentialsRefused_whenAsked_thenModelUnavailableAndTheLogNamesTheSentenceNotTheBody`: the model throws `CatalogLlm.credentialsRefused`; use `OutputCaptureExtension`.
- [ ] **Step 4: Run them and see them fail.** `./gradlew :apps:airlock:test --tests '*Bedrock*' --tests '*AgentLoopServiceTest*'`. Expected: compilation failure.
- [ ] **Step 5: Implement the five files and the two modifications by the behaviour above.**
- [ ] **Step 6: Run them and see them pass.** Then run `./gradlew :apps:airlock:spotlessApply :apps:airlock:test`. Expected: the whole module passes.
- [ ] **Step 7: Measure the jar after.** Run `bootJar` again. The commit body carries the sizes before and after, and the added jars with their licences.
- [ ] **Step 8: Commit.** `feat(airlock): the Bedrock provider on Spring AI's Converse module`

### Task 3: The Converse request and answer as shared data, from the Java runtime

**After:** Task 2

**Files:**
- Create: `conformance/cases/llm/converse.json`
- Create: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/infrastructure/config/ConverseConformanceTest.java`
- Modify: `conformance/README.md`

**Interfaces:**
- Consumes: `BedrockLlm`, `BedrockChat.closedSchema`, `ConverseStub` (Task 2).
- Produces the file Task 5's Python runner reads:

```json
{"description": "…",
 "entry": {"id": "claude", "model": "eu.anthropic.claude-haiku-5-5", "region": "eu-central-1"},
 "adapted_schema": "<closedSchema of prompts/airlock.json's ANSWER_FORMAT_SCHEMA>",
 "requests": [{"id": "…", "model": "<optional, replaces entry.model>",
               "messages": [{"role": "system|user|assistant|tool", "content": "…",
                             "tool_calls": [{"id": "…", "name": "…", "arguments": {}}], "name": "<tool role: the tool>"}],
               "tools": [{"name": "…", "description": "…", "input_schema": "<a JSON schema as a string>"}],
               "schema": "answer_format",
               "expect": {"path": "<raw path>", "body": {"…": "the whole Converse body"}}}],
 "answers": [{"id": "…", "body": {"…": "a Converse response"},
              "expect": {"text": "…", "tool_calls": [{"id": "…", "name": "…", "arguments": {}}],
                         "input_tokens": 0, "output_tokens": 0}}]}
```

- Neutral messages, as each runner converts them to its own types:
  - A `tool` message answers the previous assistant's tool calls in order.
  - Consecutive `tool` messages become one Spring AI `ToolResponseMessage`, as the advisor builds it.
  - `tools` become tool callbacks whose definitions alone are read.
  - `schema: "answer_format"` sets the output schema to `ANSWER_FORMAT_SCHEMA` from `conformance/cases/prompts/airlock.json`.
- `requests`, by id:
  - `question`: system and user.
  - `context-then-question`: system, user, user.
  - `tool-round`: one call, beside the text `Let me look that up.`
  - `two-tool-calls`: two calls and two results.
  - `format-request`: with the schema, no tools.
  - `empty-assistant-left-out`: system, user, an assistant with `""`, user.
  - `arn-model-id`: model `arn:aws:bedrock:eu-central-1:123456789012:inference-profile/eu.amazon.nova-micro-v1:0`.
- `answers`, by id:
  - `text`
  - `tool-use-beside-text`: a text block of the model's own reasoning beside a `toolUse`, as Amazon Nova answers.
  - `reasoning-dropped`: a `reasoningContent` block and a text block.
  - `cache-tokens`: `cacheReadInputTokens` and `cacheWriteInputTokens` set. The input tokens are their sum with `inputTokens`.

- [ ] **Step 1: Write the runner, and the file with `expect` left out.**
  - `givenTheLoopsMessages_whenSentToBedrock_thenThePathAndTheBodyOfTheCase`: the raw path and the whole body, compared as JSON. When a case has no `expect`, the test fails and prints what was sent.
  - `givenConversesAnswer_whenRead_thenTheTextToolCallsAndTokensOfTheCase`
  - `givenTheAnswerFormat_whenClosed_thenTheCasesAdaptedSchema`
- [ ] **Step 2: Run it and read what Java sends.** `./gradlew :apps:airlock:test --tests '*ConverseConformanceTest*'`. Expected: FAIL, printing each body. Check every body against these rules before pinning it:
  - the system text is one `system` block;
  - two user messages in a row stay two;
  - the empty assistant message is absent;
  - one assistant's tool results are one user message with one `toolResult` block each;
  - no `temperature`;
  - `outputConfig` appears only in `format-request`, holding `adapted_schema`;
  - the ARN's `:` and `/` are `%3A` and `%2F` in the path.

  A body that breaks a rule is a bug in Task 2's wrapper: fix it there, never in the file.
- [ ] **Step 3: Pin the bodies and the answers' `expect`.**
- [ ] **Step 4: Run it and see it pass.**
- [ ] **Step 5: Add the README row and section.** The Java runner is `ConverseConformanceTest`; the Python runner is `apps/airlock-python/tests/conformance/test_converse.py`. Say that the expected values were produced by the Java runtime.
- [ ] **Step 6: Commit.** `test(conformance): the Converse request and answer both runtimes send and read`

### Task 4: The Python request signer

**Files:**
- Create: `apps/airlock-python/src/aisolate_airlock/sigv4.py`
- Test: `apps/airlock-python/tests/test_sigv4.py`

**Interfaces:**
- Produces:
  - `@dataclass(frozen=True, repr=False) class Credentials`, with fields `access_key_id: str`, `secret_access_key: str` and `session_token: str | None = None`. Its `__repr__` names the key id only.
  - `class CredentialsSource(Protocol)`, with one method `credentials(self) -> Credentials`. This is design 5.3's source.
  - `class StaticCredentials`, with `__init__(self, access_key_id: str, secret_access_key: str)` and `credentials(self) -> Credentials`. This is the one implementation: the pod's pair.
  - `sign(method: str, url: str, headers: Mapping[str, str], body: bytes, credentials: Credentials, region: str, service: str, amz_date: str) -> dict[str, str]` returns the headers to add: `X-Amz-Date`, `Authorization`, and `X-Amz-Security-Token` when there is a session token.
- Rules:
  - The signed headers are every given header, lower-cased and trimmed, plus `host` and `x-amz-date` (and the token's), sorted.
  - `host` is the URL's host, with its port unless that port is the scheme's default.
  - The canonical URI is `quote(<the URL's path as sent>, safe="/-_.~")`. The path is already percent-encoded, so it is encoded twice, as AWS requires for every service but S3.
  - The canonical query string holds each pair encoded with `quote(…, safe="-_.~")`, sorted by key, then by value.
  - The payload hash is SHA-256 of `body`, with `hashlib` and `hmac` alone.

- [ ] **Step 1: Write the failing tests.** All use `AKIDEXAMPLE`, `wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY` and `amz_date` `20150830T123600Z`.

  `test_given_an_aws_published_example_when_signed_then_its_authorization`: region `us-east-1`, service `service`; the expected signatures come from AWS's SigV4 test suite (botocore's `tests/unit/auth/aws4_testsuite`).

  | Case | Method, URL, headers, body | Signature |
  |---|---|---|
  | get-vanilla | `GET https://example.amazonaws.com/` | `5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31` |
  | post-vanilla | `POST https://example.amazonaws.com/` | `5da7c1a2acd57cee7505fc6676e4e544621c30862966e37dddb68e92efbe5d6b` |
  | get-vanilla-query-order-key-case | `GET https://example.amazonaws.com/?Param2=value2&Param1=value1` | `b97d918cfa904a5beff61c982a1b6f458b799221646efd99d3219ec94cdf2500` |
  | get-vanilla-utf8-query | `GET https://example.amazonaws.com/?ሴ=bar` | `2cdec8eed098649ff3a119c94853b13c643bcf08f8b0a1d91e12c9027818dd04` |
  | post-header-key-sort | `POST https://example.amazonaws.com/`, `My-Header1: value1` | `c5410059b04c1ee005303aed430f6e6645f61f4dc9e1461ec8f8916fdf18852c` |
  | post-x-www-form-urlencoded | `POST https://example.amazonaws.com/`, `Content-Type: application/x-www-form-urlencoded`, body `Param1=value1` | `ff11897932ad3f4e8b18135d722051e5ac45fc38421b1da7b9d196a0fe09473a` |

  Each expected `Authorization` is `AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, SignedHeaders=<host;x-amz-date, or the case's headers added, sorted>, Signature=<the signature>`.

  `test_given_a_converse_request_when_signed_then_botocores_authorization`: region `eu-central-1`, service `bedrock`, `POST`, header `Content-Type: application/json`, body `{"messages":[{"role":"user","content":[{"text":"Say hello."}]}]}`. The expected values were computed with botocore 1.40.0's `SigV4Auth` and confirmed by a separate stdlib computation. Both have `SignedHeaders=content-type;host;x-amz-date`.

  | URL | Signature |
  |---|---|
  | `https://bedrock-runtime.eu-central-1.amazonaws.com/model/eu.amazon.nova-micro-v1%3A0/converse` | `93ffe2bf9cde4ffe19f62ff682fb5d2a5e9f54441a2969cec182e1366428f1dc` |
  | `https://bedrock-runtime.eu-central-1.amazonaws.com/model/eu.anthropic.claude-haiku-5-5/converse` | `a7cc8ac2a2276d3ca996f6d62d5fac3fc5c77854d7da37dd53d63efab8ca53a7` |

  Further tests:
  - `test_given_a_session_token_when_signed_then_it_is_sent_and_signed`
  - `test_given_credentials_when_shown_then_the_secret_never_is`
- [ ] **Step 2: Run them and see them fail.** `uv run --project apps/airlock-python --frozen pytest tests/test_sigv4.py`. Expected: `ModuleNotFoundError`.
- [ ] **Step 3: Implement `sigv4.py` by the rules** (about a hundred lines).
- [ ] **Step 4: Run them and see them pass.**
- [ ] **Step 5: Commit.** `feat(airlock-python): an AWS Signature Version 4 signer on the standard library`

### Task 5: The Python provider

**After:** Task 3, Task 4

**Files:**
- Create: `apps/airlock-python/src/aisolate_airlock/converse.py`
- Modify: `apps/airlock-python/src/aisolate_airlock/llm.py`
- Test: `apps/airlock-python/tests/test_bedrock.py`, `apps/airlock-python/tests/conformance/test_converse.py`; modify `apps/airlock-python/tests/support.py` (a Converse stub over `httpx2.MockTransport`)

**Interfaces:**
- Consumes: `converse.json` (Task 3); `sigv4.sign`, `Credentials`, `CredentialsSource` (Task 4).
- Produces, in `converse.py`, which imports nothing from `llm.py`:
  - `closed_schema(schema: str) -> str`: the same bytes as Java's, `json.dumps(…, separators=(",", ":"))`.
  - `path(model: str) -> str`: `/model/{quote(model, safe="")}/converse`.
  - `request(messages: list[dict], tools: list[dict] | None, schema: str | None) -> dict`: the body `converse.json` pins.
    - Reads the loop's messages as `exchange.py` builds them: `{"role", "content"}`; an assistant message with `tool_calls` that this provider returned (`[{"id", "function": {"name", "arguments"}}]`); and `{"role": "tool", "content", "tool_name"}`, positional, as `_openai_messages` pairs them.
    - Consecutive tool messages become one user message.
    - An assistant message with no text and no tool call is left out.
  - `answer(body: dict) -> tuple[str, list[dict], int | None, int | None]`: the text blocks joined; the tool calls as `[{"id": toolUseId, "function": {"name", "arguments": <dict>}}]`; reasoning dropped; input tokens = `inputTokens` + `cacheReadInputTokens` + `cacheWriteInputTokens`; output tokens = `outputTokens`.
  - `error_type(headers, body: bytes) -> str | None` and `refusal(status: int, error_type: str | None, message: str | None, had_schema: bool) -> str`, one of `"credentials"`, `"access"`, `"schema"`, `"transient"` or `"permanent"`, by "What the code settled" item 9.
- Produces, in `llm.py`:
  - `_Model` gains a `system` property (its `provider`), used for `gen_ai.system` in `_span()` and in `_count`.
  - `class Bedrock(_Model)`, with `provider = "bedrock"`, `system = "bedrock_converse"`, and `__init__(self, id, url, model, read_timeout=90.0, transport=None, sync_transport=None, *, region: str, credentials: CredentialsSource)`.
  - `async chat(messages, tools=None, schema=None, airlock="none", version="none") -> Reply`
  - `ask(prompt, airlock="none", version="none") -> str`
  - `embed(input, airlock="none", version="none")`: raises `self._cannot_embed()` before any request (design 8's one place).
  - The sentences `_credentials_refused()` and `_access_denied()`: the Java sentences, as `LlmError`.
  - `catalog`'s return type names `Ollama | OpenAi | Bedrock`.
- Behaviour:
  - Each call signs, with `sigv4.sign` and the current UTC time, exactly the bytes it posts, to `self.url + converse.path(self.model)`.
  - With no `transport` passed, `httpx2` honours `HTTPS_PROXY` and `NO_PROXY`.
  - `chat` raises `ModelUnavailable` for every failure. For the credentials and access classes its message is the sentence; otherwise the exception's type name, or `HTTP <status> <code>`.
  - A schema refusal sets `self._schema_refused` and posts once more without `outputConfig`; once set, no schema is sent again.
  - `ask` raises `LlmError` with the sentence for the credentials and access classes. It raises `httpx2.HTTPStatusError` for any other refusal, which is not an `LlmError`.

- [ ] **Step 1: Write the failing tests.**

  `tests/conformance/test_converse.py`:
  - `test_given_the_loops_messages_when_sent_to_bedrock_then_the_path_and_the_body_of_the_case`: the raw path is `request.url.raw_path`.
  - `test_given_converses_answer_when_read_then_the_text_tool_calls_and_tokens_of_the_case`
  - `test_given_the_answer_format_when_closed_then_the_cases_adapted_schema`: uses `prompts.ANSWER_FORMAT_SCHEMA`.

  `tests/test_bedrock.py`, mirroring Task 2's Java tests:
  - `test_given_a_question_when_asked_then_one_converse_request_signed_for_the_urls_region`
  - `test_given_a_tool_round_when_asked_then_the_result_answers_its_call_by_id`
  - `test_given_the_answer_format_when_asked_in_format_then_the_schema_closed_on_every_object`
  - `test_given_a_model_refusing_output_config_when_asked_in_format_then_asked_again_without_and_never_again`
  - `test_given_bedrocks_refusal_when_asked_then_its_sentence_or_model_unavailable`: parameterised over the item 9 table, body `{"message":"ROW-SECRET-7731"}`, absent from `str(failed.value)` and from the captured log.
  - `test_given_a_model_slower_than_the_read_timeout_when_asked_then_model_unavailable`: a real `ThreadingHTTPServer` that delays, read timeout 0.3 s.
  - `test_given_reasoning_beside_the_text_when_answered_then_only_the_text_remains`
  - `test_given_the_controllers_proxy_env_when_bedrock_is_asked_then_the_connect_goes_through_egress`: as `test_proxy.py`; the CONNECT recorded is `bedrock-runtime.eu-central-1.amazonaws.com:443`.
  - `test_given_a_chat_when_traced_then_the_span_names_the_llm_and_the_system_bedrock_converse`: also the `TOKENS` label.
  - `test_given_bedrock_when_asked_to_embed_then_cannot_embed_and_nothing_sent`
  - `test_given_bedrock_and_a_stateless_mcp_server_when_asked_then_the_whole_exchange_over_the_wire`: as `test_wire.py`, with `airlock=dataclasses.replace(AIRLOCK, model="bedrock")`; the audit line's `provider` is `bedrock`.
- [ ] **Step 2: Run them and see them fail.** `uv run --project apps/airlock-python --frozen pytest tests/test_bedrock.py tests/conformance/test_converse.py`.
- [ ] **Step 3: Implement `converse.py`, then `Bedrock`.**
- [ ] **Step 4: Run the airlock's whole suite and see it pass.** `uv run --project apps/airlock-python --frozen pytest`.
- [ ] **Step 5: Commit.** `feat(airlock-python): the Bedrock provider with its own Converse mapping`

### Task 6: Bedrock in the catalogue: the documents, the loader and both pods

**After:** Task 1, Task 2, Task 4, Task 5

**Files:**
- Modify: `libs/config/…/AirlockVersionDocument.java` (`BEDROCK = "bedrock"`, `PROVIDERS = List.of(OLLAMA, OPENAI, BEDROCK)`), `ConfigurationLoader.java` (`validateLlms`), `Llm.java` (Javadoc: the Secret's keys by provider); `libs/runtime-python/src/aisolate_runtime/config.py` (`PROVIDERS`, `_llm_problems`)
- Modify: `apps/airlock/…/infrastructure/config/LlmCatalog.java` (`read`; `Entry withUrl(String url)`), `Llms.java` (`connect`), `apps/airlock/src/main/resources/application.properties` (the LLM comment)
- Modify: `apps/airlock-python/src/aisolate_airlock/llm.py` (`PROVIDERS`, `catalog`)
- Modify: `conformance/cases/llm/catalog.json`, `conformance/cases/llm/errors.json`, `conformance/README.md` (both sections)
- Modify the runners: `apps/airlock/…/LlmErrorsConformanceTest.java`, `apps/airlock-python/tests/conformance/test_llm_errors.py`, `apps/airlock-python/tests/test_clients.py` (`test_given_a_provider_when_the_catalog_is_read_then_its_client`)
- Modify the tests that assert the provider list (the nine hits of `grep -rn "ollama, openai\]"` and the made-up `bedrock`): `libs/config/…/ConfigurationLoaderTest.java:236`; `apps/controller/…/ReleaseTest.java:345` and `AirlockReconcilerTest.java:87`; `apps/backend/…/LlmFormDTOTest.java:71-72`, `VersionFormDTOTest.java:140-141`, and `AirlockIntegrationTest.java:528,1004,1034`. A made-up `bedrock` becomes `vllm` (an OpenAI-compatible server, never a provider of its own); the other made-up providers (`mistral`, `gpt`) stay; every list becomes `[ollama, openai, bedrock]`.
- Modify: `docs/configuration.md` (the Airlock pod table: the provider list, the two key variables, the start checks)

**Interfaces:**
- Consumes: `BedrockModels.region` and `REGION_RULE`, and `aisolate_runtime.bedrock.region` (Task 1); `BedrockLlm` (Task 2); `llm.Bedrock` and `sigv4.StaticCredentials` (Tasks 4, 5).
- The loader's problems, exact. Both are checked only for a `bedrock` entry, after its other checks:
  - `spec.llms[<i>].secretRef is required: a Bedrock model's access keys are in its Secret, so it is defined on AIsolate, a space or an airlock`
  - `spec.llms[<i>].url ` + `REGION_RULE`, when the URL is not blank.
- The pod's start errors, exact, after the provider check, in this order:
  - `AISOLATE_LLM_<i>_ACCESS_KEY_ID is blank`
  - `AISOLATE_LLM_<i>_SECRET_ACCESS_KEY is blank`
  - `model <id>: the URL ` + `REGION_RULE`
- `Llms.connect`: `bedrock` makes a `BedrockLlm` with `StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKeyId, secretAccessKey))`. Python's `catalog` makes a `Bedrock` with `StaticCredentials`.
- Both runners read the catalogue from the case's env as written, then point each model's URL at the stub (scheme, host and port; path kept). A Bedrock model keeps the Region its URL named. Java does this with `Entry.withUrl`; Python by setting `model.url`.
- New runner fields:
  - `server.headers`: response headers the stub adds.
  - `expect.request.header_patterns`: by lower-case name, a regular expression the header must match in full.

- [ ] **Step 1: Write the cases.**
  - `catalog.json`:
    - `entry-other-provider` takes `vllm`.
    - Add `bedrock-with-its-secret`: a Space's model `{"id": "claude", "provider": "bedrock", "url": "https://bedrock-runtime.eu-central-1.amazonaws.com", "model": "eu.anthropic.claude-haiku-5-5", "secretRef": "acme-llm-claude-a1b2c3"}`, listed.
    - Add `bedrock-without-its-secret` and `bedrock-url-without-region`, each with its problem.
    - Add `version-bedrock-without-a-secret`: a version's own Bedrock model is refused by the first rule.
  - `errors.json`:
    - The shared env gains `AISOLATE_LLM_3_*`: `claude`, `bedrock`, `https://bedrock-runtime.eu-central-1.amazonaws.com`, `eu.anthropic.claude-haiku-5-5`, `ACCESS_KEY_ID` `AKIDEXAMPLE`, `SECRET_ACCESS_KEY` `wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY`.
    - Update `start-ok`. In `start-reads-until-first-missing-id`, the unread entry moves to `AISOLATE_LLM_5_*`.
    - `start-other-provider` takes `vllm`: `model nomic: provider vllm is not one of [ollama, openai, bedrock]`.
    - Add the start cases `start-bedrock-without-access-key-id`, `start-bedrock-without-secret-access-key` and `start-bedrock-url-without-region`.
    - Add the call cases:

      | Case | Stub answer | Expected |
      |---|---|---|
      | `call-bedrock-chat` | 200, a Converse body | path `/model/eu.anthropic.claude-haiku-5-5/converse`; body `messages` = `[{"role":"user","content":[{"text":"Say hello."}]}]`; `header_patterns.authorization` = `AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/[0-9]{8}/eu-central-1/bedrock/aws4_request, SignedHeaders=[a-z0-9;-]*host[a-z0-9;-]*, Signature=[0-9a-f]{64}`; `header_patterns.x-amz-date` = `[0-9]{8}T[0-9]{6}Z`; result `Hello.` |
      | `call-bedrock-embed` | none | request null; the cannot-embed sentence |
      | `call-bedrock-credentials-refused` | 403 `UnrecognizedClientException` | the credentials sentence |
      | `call-bedrock-signature-refused` | 403 `InvalidSignatureException` | the credentials sentence |
      | `call-bedrock-access-denied` | 403 `AccessDeniedException` | the access sentence |
      | `call-bedrock-unknown-model` | 400 `ValidationException` | failure |
      | `call-bedrock-throttled` | 429 `ThrottlingException` | failure |
      | `call-bedrock-server-error` | 500 `InternalServerException` | failure |

      Each refusal sends its code in `x-amzn-ErrorType` as `<Code>:http://internal.amazon.com/coral/com.amazon.coral.service/`, with body `{"message": "ROW-SECRET-7731"}`.
- [ ] **Step 2: Run every affected suite and see the new cases fail.** `./gradlew :libs:config:test :apps:airlock:test`, then `uv run --project libs/runtime-python --frozen pytest` and `uv run --project apps/airlock-python --frozen pytest`.
- [ ] **Step 3: Implement.** The loader rules, `PROVIDERS` and the start checks in both languages; the runners' two fields and the URL substitution after reading; `Llms.connect` and `catalog`; then the sweep of the nine assertions.
- [ ] **Step 4: Run every Java and Python suite.** `./gradlew spotlessApply test pythonTest`. Expected: PASS everywhere, the backend and controller tests included.
- [ ] **Step 5: Update the README sections and `docs/configuration.md`.**
- [ ] **Step 6: Commit.** `feat: bedrock is a model provider in the documents and in both airlock pods`

### Task 7: The backend keeps a Bedrock model's two keys, and the deploy says where its requests go

**After:** Task 1, Task 6

**Files:**
- Modify: `apps/backend/src/main/java/com/reportix/aisolate/backend/domain/airlock/LlmFormDTO.java`, `VersionFormDTO.java`; `…/domain/deploy/DocumentForms.java`, `DeployService.java` and the deploy result record `DeployResultDTO`
- Modify: `apps/cli/src/main/java/com/reportix/aisolate/cli/DeployCommand.java`
- Test: `LlmFormDTOTest`, `VersionFormDTOTest`, `DocumentFormsTest`, `ClusterSyncIntegrationTest`, `CredentialRevealIntegrationTest`, the deploy service's test, `apps/cli/…/DeployCommandTest`
- Modify: `docs/api.md` (the `/llms` rows, the LLM paragraph at lines 81-91, the reveal answer, the deploy call's response and refusals), `docs/develop.md` (Deploy: the notice lines)

**Interfaces:**
- Consumes: `BedrockModels` (Task 1); `AirlockVersionDocument.BEDROCK` (Task 6).
- Produces:
  - `LlmFormDTO(String id, String provider, String url, String model, String secretRef, @WRITE_ONLY String apiKey, @WRITE_ONLY String accessKeyId, @WRITE_ONLY String secretAccessKey)`, whose JSON fields are `access_key_id` and `secret_access_key`.
  - `DeployResultDTO` gains `List<String> notices` (JSON `notices`).
- Rules:
  - The constructor keeps `secretRef` for `openai` and `bedrock`.
  - `bringsCredentials()`: for `bedrock`, either key typed; otherwise `apiKey` typed.
  - `secretData()`: for `bedrock`, `{accessKeyId, secretAccessKey}`, stripped; otherwise `{apiKey}`.
  - `credentialField()`: `access_key_id` for `bedrock`, otherwise `api_key`. So `required again with a new url` names it.
  - `kind` stays `llm`: no schema change, since one sealed row already holds the whole map.
- `LlmFormDTO.validate` messages, exact. Validation already runs after a stored Secret is kept:
  - `llms[<i>].url: ` + `REGION_RULE`: for `bedrock`, when the URL is set and has no other problem.
  - `llms[<i>].access_key_id: required` and `llms[<i>].secret_access_key: required`: for `bedrock` with neither key typed and no kept Secret.
  - `llms[<i>].secret_access_key: required with access_key_id` and `llms[<i>].access_key_id: required with secret_access_key`: for one key without the other.
  - `llms[<i>].api_key: a Bedrock model takes an access key, not an API key`
  - `llms[<i>].access_key_id: only a Bedrock model takes an access key`
- `VersionFormDTO.validate`, and `DocumentForms` for a deployed version's own `spec.llms`: `llms[<i>].provider: a version's model takes no credential, and a Bedrock model needs its access keys; define it on its airlock`
- Deploy notices: one per Bedrock model the deployed version sees (its catalogue), in id order: `model <id>: ` + `Residency.of(model).notice(model, BedrockModels.region(url))`. The CLI prints each one with `console.info` after the version's `code` line.

- [ ] **Step 1: Write the failing tests.**
  - `LlmFormDTOTest`: new `@CsvSource` rows in `givenRows_whenValidated_thenTheirProblemOrNone`, one per message above; and `givenABedrockRowWithItsKeys_whenStored_thenValidAndTheKeysLeaveNoTrace` (`secretData` is both keys; `toString` holds neither).
  - `VersionFormDTOTest` and `DocumentFormsTest`: the provider sentence.
  - `ClusterSyncIntegrationTest` (the Order sequence after 15): `givenSpaceBedrockModelWithItsKeys_whenSaved_thenItsSecretHoldsBothAndTheUrlChangeAsksForThemAgain`. The Secret is `cluster-lab-llm-claude-[a-z0-9]{6}`; it decodes `accessKeyId` and `secretAccessKey`; a new URL without keys is `llms[0].access_key_id: required again with a new url`.
  - `CredentialRevealIntegrationTest`: `givenABedrockModelsRow_whenRevealed_thenBothKeys`.
  - The deploy service's test: `givenAVersionSeeingABedrockModel_whenDeployed_thenANoticeSaysWhereItsRequestsGo`.
  - `DeployCommandTest`: `givenNoticesInTheResult_whenDeploy_thenEachIsAnInfoLineAfterTheCodeLine`.
- [ ] **Step 2: Run them and see them fail.** `./gradlew :apps:backend:test :apps:cli:test`.
- [ ] **Step 3: Implement by the rules.**
- [ ] **Step 4: Run them and see them pass.** Run the backend's whole suite too.
- [ ] **Step 5: Update `docs/api.md` and `docs/develop.md`.**
- [ ] **Step 6: Commit.** `feat(backend): a Bedrock model's access keys, sealed and in its Secret; the deploy names where its requests go`

### Task 8: The AIsolate UI's Bedrock model form *(mechanical: Sonnet 5.5)*

**After:** Task 1

**Files:**
- Create: `apps/frontend/src/lib/bedrock.ts`, `apps/frontend/src/lib/__tests__/bedrock.test.ts`
- Modify: `apps/frontend/src/components/LlmForm.tsx`, `LlmTable.tsx`, `apps/frontend/src/lib/types.ts`, `api.ts` (`llmBody`), `validate.ts` (`validateLlms`)
- Test: `apps/frontend/src/components/__tests__/LlmForm.test.ts`, `apps/frontend/src/lib/__tests__/api.test.ts`, `validate.test.ts`

**Interfaces:**
- Consumes: `conformance/cases/llm/bedrock.json` (Task 1). It is read in the test with `fileURLToPath(new URL("../../../../../conformance/cases/llm/bedrock.json", import.meta.url))`.
- Produces: `export const REGION_RULE` (Java's sentence), `export function bedrockRegion(url: string): string | null` and `export function residencyNotice(model: string, url: string): string`, by Task 1's rules and lists.
- The form:
  - `PROVIDERS` gains `bedrock: "Amazon Bedrock"`.
  - A `bedrock` model shows "Access key ID" (text, `autoComplete="off"`) and "Secret access key" (password, `autoComplete="new-password"`) where an `openai` one shows "API key".
  - Their help is "Leave both blank to keep them." when the model keeps a Secret, and "Stored encrypted; an admin can see them from View." otherwise.
  - Changing the provider clears the other provider's credential fields.
  - URL help: "The Bedrock runtime endpoint of one Region, for example https://bedrock-runtime.eu-central-1.amazonaws.com."
  - Model help: "A model id or an inference profile id as Bedrock names it, for example eu.anthropic.claude-haiku-5-5." The residency notice follows it once the model is typed.
  - Labels: `llms[<i>].access_key_id` → "Access key ID"; `llms[<i>].secret_access_key` → "Secret access key".
- `llmView` keys: for `bedrock`, `[{name: "accessKeyId", label: "Access key ID"}, {name: "secretAccessKey", label: "Secret access key"}]`; otherwise `apiKey`, as today.
- `LlmInput` gains `access_key_id?` and `secret_access_key?`.
- `llmBody`: for `bedrock` with either key typed, both keys, trimmed; otherwise `secret_ref` when kept; never `api_key`.
- `validateLlms`: Task 7's Bedrock messages, the same words.

- [ ] **Step 1: Write the failing tests.**
  - `bedrock.test.ts`: `givenACase_%s_whenItsRegionIsRead_thenTheCasesRegion` and `givenACase_%s_whenPlaced_thenTheCasesNotice` over the file.
  - `LlmForm.test.ts`:
    - update `givenAnyModel_whenShown_thenTheProvidersByTheirWordsWithTheirIdsAsValues` to the three providers;
    - `givenABedrockModel_whenShown_thenTwoKeyFieldsAndNoApiKey`;
    - `givenABedrockModelId_whenShown_thenItsResidencyNotice`;
    - `givenABedrockModelWithItsKeys_whenViewed_thenBothKeys`.
  - `api.test.ts`: `ABedrockCreateWithItsKeys` and `ABedrockEditKeepingItsKeys`.
  - `validate.test.ts`: one row per message.
- [ ] **Step 2: Run them and see them fail.** `npm test -w apps/frontend`.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the web workspace's checks.** `npm run lint && npm run format && npm test && npm run build`, from the root. Expected: PASS.
- [ ] **Step 5: Name the AIsolate UI's reader in `conformance/README.md`'s `cases/llm/bedrock.json` row** (`apps/frontend/src/lib/__tests__/bedrock.test.ts`).
- [ ] **Step 6: Commit.** `feat(frontend): the Bedrock model form: two keys, and where its requests go`

### Task 9: The controller: the keys in the pod, and the cross-Region setting

**After:** Task 1, Task 6

**Files:**
- Modify: `apps/controller/src/main/java/com/reportix/aisolate/controller/render/Renderer.java` (`buildLlmEnv`), `ControllerProperties.java`, `…/release/Release.java` (`of`, `check`, `ServedGlobal.of`, `lostMainLlm`) and the callers of `Release.of` and `ServedGlobal.of`
- Test: `RendererTest`, `ControllerPropertiesTest`, `ReleaseTest`, `AirlockVersionReconcilerTest`, `GlobalReconcilerTest`, `support/TestSettings.java`
- Modify: `docs/configuration.md` (Controller: the setting)

**Interfaces:**
- Consumes: `BedrockModels.CrossRegion` (Task 1); `AirlockVersionDocument.BEDROCK` (Task 6).
- Produces:
  - `ControllerProperties` gains `Llms llms`, with `record Llms(Bedrock bedrock)` and `record Bedrock(BedrockModels.CrossRegion crossRegion)`. The compact constructors default to `ANY`, so `settings.llms().bedrock().crossRegion()` is never null, and an unknown value fails the binding.
  - `Release.of(…, ControllerProperties.Egress egress, BedrockModels.CrossRegion crossRegion, String otlpEndpoint)`
  - `ServedGlobal.of(GlobalDocument global, ControllerProperties.Egress egress, BedrockModels.CrossRegion crossRegion)`
- Problems, exact. `<problem>` is `crossRegion.problem(model)`.
  - A Bedrock model a version sees (its own, its airlock's, its space's) that the setting does not admit: `AirlockVersion <name>: llms[<id>].model: <problem>`. The version is Invalid and runs nothing, as for an unmapped host.
  - A global one is left out of every catalogue, with `llms[<id>].model: <problem>` among the Global's problems.
  - A version whose main LLM was that global one: `AirlockVersion <name>: llm <id>: <problem>`.
  - A host problem keeps its words and comes first.
- `buildLlmEnv`: for a `bedrock` model with `secretRef`, `AISOLATE_LLM_<i>_ACCESS_KEY_ID` from `<secret>/accessKeyId` and `AISOLATE_LLM_<i>_SECRET_ACCESS_KEY` from `<secret>/secretAccessKey`, and no `_API_KEY`.

- [ ] **Step 1: Write the failing tests.**
  - `RendererTest`: `givenABedrockLlmWithItsKeysSecret_whenRendered_thenTheAirlockPodAloneReadsBothKeys`, after `givenAnLlmWithAnApiKeySecret_…`.
  - `ControllerPropertiesTest`: `givenSettingsYaml_whenBound_thenTheBedrockCrossRegionBindsAndDefaultsToAny`, and `givenAnUnknownCrossRegion_whenBound_thenTheBindingFails`.
  - `ReleaseTest`, a parameterised `givenACrossRegionSetting_whenAVersionSeesABedrockModel_thenServedOrInvalidNamingIt` over:

    | Setting | Model id | Served |
    |---|---|---|
    | `none` | `amazon.nova-micro-v1:0` | yes |
    | `none` | `eu.amazon.nova-micro-v1:0` | no |
    | `geography` | `eu.…` | yes |
    | `geography` | `global.…` | no |
    | `any` | `arn:aws:bedrock:…` | yes |
    | `geography` | `arn:aws:bedrock:…` | no |

  - `ReleaseTest`: `givenAGlobalBedrockModelTheSettingRefuses_whenLoaded_thenLeftOutAndOnlyAVersionAnsweringWithItInvalid`.
  - `AirlockVersionReconcilerTest`: `givenTheSettingRefusesItsModel_whenReconciled_thenInvalidAndNothingRuns`.
  - `GlobalReconcilerTest`: a new `@CsvSource` row.
- [ ] **Step 2: Run them and see them fail.** `./gradlew :apps:controller:test`.
- [ ] **Step 3: Implement.** Update `TestSettings.SETTINGS` and every call site.
- [ ] **Step 4: Run them and see them pass.** Then run `git diff --exit-code crds/` after `./gradlew :apps:controller:syncCrds`. Expected: no CRD change; the document fields are unchanged.
- [ ] **Step 5: Document the setting in `docs/configuration.md`.**
- [ ] **Step 6: Commit.** `feat(controller): a Bedrock model's keys reach its pod, and platform.llms.bedrock.crossRegion holds back what it does not admit`

### Task 10: The chart's setting, in its own merge request *(mechanical: Sonnet 5.5)*

**After:** Task 9

**Files** (in `/home/federico/reportix/aisolate/charts/aisolate`, whose local `main` is behind; `git fetch`, then branch `feat/bedrock-cross-region` off `origin/main`):
- Modify: `chart/values.yaml`
  - Add `platform.llms.bedrock.crossRegion: any`, documented by: `## @param platform.llms.bedrock.crossRegion Which Bedrock model ids an airlock may name: any (the default), geography (model ids and geography profiles such as eu.) or none (model ids only); an airlock naming another is Invalid`
  - Section header `## @section` as the file's other blocks.
- Modify: `chart/templates/platform/controller/_settings.tpl`: render `llms: bedrock: crossRegion:` under `aisolate.controller`. `fail` with `platform.llms.bedrock.crossRegion must be any, geography or none` for any other value.
- Modify: `tests/chart/verify-render-invariants.sh`. Through `settings()`, the default renders `any`; `--set platform.llms.bedrock.crossRegion=geography` renders `geography`; `--set …=eu` fails with that message.
- Regenerate with `tests/chart/regenerate.sh`: `chart/README.md`'s Parameters, `chart/values.schema.json` and the goldens under `tests/chart/expected-results/`.
- Modify: `chart/Chart.yaml`: bump `version` to the next patch above `origin/main`'s.

- [ ] **Step 1: Add the invariants and see them fail.** `./tests/chart/test.sh`.
- [ ] **Step 2: Add the value and the template.**
- [ ] **Step 3: Regenerate, and see the invariants pass.** Run `./tests/chart/test.sh` again, with `README_GENERATOR_BIN` set when the generator is installed. Say in the merge request if the docs check was skipped.
- [ ] **Step 4: Commit and open the merge request.** Commit `feat: platform.llms.bedrock.crossRegion, the Bedrock models an airlock may name`, push, and open the MR with `glab` from the chart's clone. Name its full URL in the outcome; merge only when asked. Spring ignores a setting it does not bind, so the chart may merge before or after the images that read it.

### Task 11: The live tests, opt-in, in both runtimes

**After:** Task 2, Task 5

**Files:**
- Create: `apps/airlock/src/test/java/com/reportix/aisolate/airlock/infrastructure/config/BedrockLiveTest.java`
- Create: `apps/airlock-python/tests/live/test_bedrock_live.py` (and `tests/live/__init__.py` if the layout needs one)

**Interfaces:**
- Consumes: `BedrockLlm`, `AgentLoopService`, `TestAirlocks.acmeHr` and `FakeToolClient` (Java); `llm.Bedrock` and the `test_wire.py` harness (Python).
- Opt-in: `AISOLATE_BEDROCK_LIVE` holds comma-separated `<region>=<model id>` pairs. `AWS_PROFILE` names the profile (default `default`).
  - Java reads the profile with `ProfileCredentialsProvider.create(profile)` and is `@EnabledIfEnvironmentVariable(named = "AISOLATE_BEDROCK_LIVE", matches = ".+")`.
  - Python's test parses `~/.aws/credentials` with `configparser` into `StaticCredentials`, and `pytest.skip`s without the variable.
- Four cases per pair, each printing `bedrock-live <java|python> <region> <model> <case> passed`:
  - `plain`: a handler's `chat("Say hello in one word.")` is not blank.
  - `tools`: the loop's model calls the one tool `read_my_records` once, and then answers with text.
  - `format`: the format request either answers JSON that has `text`, or the model refused the schema and was asked again in words. The line names which.
  - `exchange`: one whole exchange of the `company-hr` template's airlock (Java: `TestAirlocks.acmeHr` with a `FakeToolClient` tool `read_my_records` returning `FakeToolClient.evidence(1)`; Python: the `test_wire.py` harness with its in-process MCP server) ends in `done`, with no `error` event, and its audit line names the provider `bedrock`.

- [ ] **Step 1: Write both tests.** Check that `./gradlew :apps:airlock:test` and `./gradlew pythonTest` skip them without the variable.
- [ ] **Step 2: Ask Federico Cavalieri before spending anything.** Then pick the pairs:
  - Model families: list what the account reaches with `aws bedrock list-foundation-models` and `aws bedrock list-inference-profiles` (free). Take one model of each family the account can invoke: Amazon Nova, Anthropic Claude, OpenAI's open-weight model, and any other it reaches.
  - Regions: two. One offers models in-Region (eu-central-1 did on 2026-12-02). The other offers every model through inference profiles only: find it by counting `ON_DEMAND` models per Region.
  - Name the second Region in files only by its kind ("a Region whose models are all behind inference profiles"), never by its code.
- [ ] **Step 3: Run both runtimes.**
  - `AISOLATE_BEDROCK_LIVE='<pairs>' ./gradlew :apps:airlock:test --tests '*BedrockLiveTest*' -i`
  - `AISOLATE_BEDROCK_LIVE='<pairs>' uv run --project apps/airlock-python --frozen pytest tests/live -s`

  Keep the printed lines: they are what Task 12 records. A family that fails is recorded as failed, with its reason (as Converse answered it, without any quoted conversation), never retried into a pass.
- [ ] **Step 4: Commit the tests.** `test: opt-in live tests against Amazon Bedrock, both runtimes`. The results go into Task 12's page, not into the tests.

### Task 12: The documentation *(mechanical: Sonnet 5.5)*

**After:** Task 7, Task 8, Task 9, Task 11

**Files:**
- Create: `docs/bedrock.md`
- Modify: `README.md` (the docs index), `docs/concepts.md` (the LLM row at line 35, Where LLMs and data sources are defined), `docs/documents.md` (a Bedrock entry; the design's 5.1 example), `docs/install.md` (Model server: Bedrock, the IAM policy, the egress, the setting), `docs/security.md` (Credentials: two keys; Network policies: the model's egress through the proxy; Residual risks: the four of design 12), `docs/observability.md` (`bedrock_converse`; the spans and the meter)
- Check: `CONTRIBUTING.md`'s vocabulary needs no new term (Bedrock, Region and profile are AWS's words, not AIsolate's). Change it only if a page has to define one.

`docs/bedrock.md` holds:
1. What `provider: bedrock` is, and when to use the `openai` provider on Bedrock's OpenAI-compatible endpoint instead (design 1 and 13).
2. The URL and the Region it names, with the private-endpoint form.
3. The keys and the IAM policy. The policy allows `bedrock:InvokeModel` on the named profiles (`arn:aws:bedrock:<region>:<account>:inference-profile/<id>`) and on their models in every Region a profile routes to (`arn:aws:bedrock:*::foundation-model/<model>`), and nothing else. The keys are long-lived and need rotating.
4. The egress: map the host, or proxy it.
5. Residency: the four kinds, the notice, `platform.llms.bedrock.crossRegion`, the limit, and how to read `additionalEventData.inferenceRegion` in CloudTrail (`aws cloudtrail lookup-events --lookup-attributes AttributeKey=EventName,AttributeValue=Converse`).
6. What the service showed: design 4, plus this plan's two measurements (two user messages in a row are accepted; an empty assistant message is refused) and the proxy finding.
7. Errors: the table of design 6.3. A Region not enabled for the account looks like refused credentials.
8. The format request and its fallback to words.
9. **What was proven:** a table of runtime × model family × kind of Region with Task 11's results and their date. If Task 11 did not run, the sentence "The live tests have not run yet; Bedrock is not yet called supported for any model family."

- [ ] **Step 1: Write `docs/bedrock.md`, and update the pages.** Run `grep -rn -i "ollama\` or \`openai\|ollama or openai\|other than \`ollama\`" docs README.md apps/cli/src/main/templates*` and update every hit.
- [ ] **Step 2: Check the links.** Read every changed page once against the code it describes (messages, variables, settings, the deploy's lines).
- [ ] **Step 3: Commit.** `docs: Amazon Bedrock as a model provider, and what the live tests proved`

### Task 13: The version, the suites and the merge request

**After:** Task 10, Task 12

- [ ] **Step 1: Bump the version.** Bump `version=` in `gradle.properties` to the next patch above `origin/main`'s, after `git fetch`. Other plans merge too, so check it again just before pushing.
- [ ] **Step 2: Run every suite.**
  - `./gradlew spotlessCheck test pythonTest` (Docker up)
  - `npm run lint && npm run format && npm test && npm run build`

  Expected: all pass. Paste the summary lines into the merge request.
- [ ] **Step 3: Check the text.** `git log origin/main..HEAD` and `git diff origin/main --stat` hold no customer name and no forbidden word. Commit with `git commit -s` (`chore: bump the version to <v>`).
- [ ] **Step 4: Push and open the merge request.**
  - First look at the open merge requests (`glab mr list -R aisolate/aisolate`): one live pipeline in the repository.
  - Push `feat/bedrock-provider` (`git push -u origin feat/bedrock-provider`).
  - Open the merge request from this clone. Its description names the guarantee it touches (credentials, egress, the audit's provider), the jar growth, the measurements, the chart's merge request, the live results or their absence, and the paragraph for the next release's notes.
- [ ] **Step 5: Wait.** Wait for the pipeline, fix what fails, and wait for Federico Cavalieri to ask for the merge. Merge requests merge one at a time in ascending order.
- [ ] **Step 6: Close the handoff.** `cm progress` ticks each task. End with `cm handoff done --outcome "…"`, naming both merge requests' full URLs and whether the live tests ran.
