# Amazon Bedrock as a model provider: design

- **Date:** 2026-12-02
- **Status:** approved on 2026-12-02; not yet built
- **Decisions taken with:** Federico Cavalieri

## 1. Problem

An airlock reaches its models through one of two providers: `ollama`, and `openai` for any server that speaks
OpenAI's API. An organisation whose models are on Amazon Bedrock cannot use AIsolate today.

Bedrock does offer an OpenAI-compatible endpoint, and the `openai` provider can call it. That path is not enough:

- It serves some model families only. On the date of this design it answered for an open-weight OpenAI model, and
  answered `The model doesn't exist or doesn't support this API` for Anthropic Claude and Amazon Nova. Those answer
  through Bedrock's own Converse API.
- The `openai` provider sends a bearer key. Bedrock has such keys, but AWS recommends the long-lived kind for
  exploration only, the short-lived kind lasts twelve hours at most, and the keys are offered in some Regions only.
- AIsolate's answer format is refused by Bedrock's structured-output rules as it stands (section 6).

The general way into Bedrock is a request signed with IAM credentials, which AIsolate has no place for.

## 2. Goals and non-goals

**Goals**

- Any Bedrock chat model answers in an airlock, in both runtimes, Java and Python, with tools and the answer format.
- IAM credentials are kept as carefully as an API key is today.
- An admin can see, and can restrict, how far a model's requests may travel between AWS Regions.
- The provider is proven against the real service before it is called supported.

**Non-goals**

- Embeddings through Bedrock. The provider is shaped so they can follow (section 8).
- Temporary credentials: a cluster's workload identity, or credentials the backend issues. The credentials are
  behind an interface that admits them later (section 5.3).
- Streaming the answer. No provider streams it today.
- Bedrock's other services: knowledge bases, guardrails, agents.

## 3. Decisions

| # | Decision | Chosen |
|---|---|---|
| 1 | Which models | Any chat model, through the Converse API |
| 2 | How the pod authenticates | Static IAM access keys, signed requests; behind an interface |
| 3 | Embeddings | Not now; the provider keeps a place for them |
| 4 | How it is built | Java on Spring AI's Bedrock Converse module; Python by hand, with its own signer |
| 5 | Proof | Opt-in tests against the real service, run locally, never in CI |
| 6 | Residency | A notice, and an install setting that restricts cross-Region profiles |

The names of settings, fields, variables and messages below are this design's own choices, open to review.

## 4. What the real service showed

Measured on 2026-12-02 with an ordinary AWS account, in two Regions. The design rests on these.

- **Converse answers a signed request** with the text, a stop reason and the token counts.
- **A tool call** comes back with the stop reason `tool_use` and a tool request block. One family (Amazon Nova) puts
  a block of its own reasoning, as plain text, beside the tool request.
- **Structured output differs by model.** One model (Nova Micro) refuses the option outright:
  `This model doesn't support the outputConfig field`. Another (Claude Haiku) accepts it only when every object of
  the schema sets `additionalProperties` to false, and then follows AIsolate's schema with its 13 optional
  properties.
- **Some Regions offer no model in-Region.** One Region listed 39 models, each through an inference profile only.
- **A request can leave the Region it was sent to.** A request sent to one Region's endpoint through an `eu.`
  profile was processed in another Region of the profile. AWS records the Region that processed a request in
  CloudTrail, as `additionalEventData.inferenceRegion`.
- **A Region that is not enabled for the account** answers `UnrecognizedClientException`, the same error as a wrong
  key.
- **A model the account lacks** answers `AccessDeniedException`, with valid credentials.

## 5. The model in the catalogue

### 5.1 The document

```yaml
llms:
  - id: claude
    provider: bedrock
    url: https://bedrock-runtime.eu-central-1.amazonaws.com
    model: eu.anthropic.claude-haiku-5-5
    secretRef: aisolate-llm-claude-x7k2qa
```

- `provider` is `bedrock`, a third value beside `ollama` and `openai`.
- `url` is the Bedrock runtime endpoint of one Region: the public one, or a private endpoint in the customer's
  network.
- `model` is a model id or an inference profile id, exactly as Bedrock names it.
- The Region that signs the request is read from the URL's host, the label after `bedrock-runtime` or
  `bedrock-runtime-fips`. A URL whose host names no Region is refused when the model is saved and at the pod's
  start. No field is added to the document.
- A version's own models take no credential, as today, so a Bedrock model is defined on the install, a space or an
  airlock.

### 5.2 Credentials

- A Bedrock model's Secret holds two keys, `accessKeyId` and `secretAccessKey`, where an `openai` model's holds
  `apiKey`. Both are required: a Bedrock model without them is refused when saved.
- They are handled as an API key is. The admin types them once on the model's form; the backend seals them into its
  `credentials` table and writes the Secret; the controller hands them to the pod as
  `AISOLATE_LLM_<i>_ACCESS_KEY_ID` and `AISOLATE_LLM_<i>_SECRET_ACCESS_KEY`. A developer can replace them and never
  read them, and an admin reveals them under the existing rules.
- A pod that finds a Bedrock model without both values refuses to start, as it does for any wrong catalogue entry.
- The documentation gives an IAM policy that allows `bedrock:InvokeModel` on the named models and profiles and
  nothing else, and says that the keys are long-lived and need rotating.

### 5.3 The interface for later

Each airlock takes a model's credentials from a credentials source. The one implementation returns the static pair
from the pod's environment. A cluster's workload identity, or temporary credentials issued by the backend, would be
further implementations, with a session token and a refresh. In Java the source is the AWS SDK's own
`AwsCredentialsProvider`; in Python it is a small protocol with one method.

### 5.4 Egress

The endpoint's host is mapped in `platform.egress.hosts` or listed in `platform.egress.proxy.domains`, like any
model's host. A signed request passes through the egress proxy unchanged, because the proxy only tunnels the
encrypted connection. The controller already gives the Java pods the proxy as JVM options and the Python pods as
`HTTPS_PROXY`; the plan verifies that the AWS client honours the JVM options.

## 6. Requests and answers

### 6.1 The request

- One call to Converse per model round, not streamed.
- The platform preamble is the system text. The context message, the question and the earlier messages are Converse
  messages. The airlock's tools are tool specifications, and a tool's result goes back as a tool result block.
- No temperature and no retry by the client, as with `openai`: a retried call outlasts the exchange's budget. The
  read timeout is the pod's model read timeout.
- Reasoning blocks in an answer are dropped. Text beside a tool request stays in the conversation as the model's own
  message.
- The token counts feed the existing meters, and the model's span carries `aisolate.llm` and the provider.

### 6.2 The final turn

The agent loop constrains the final turn to the answer format's schema where the provider has structured output, and
asks for the format in words elsewhere. For Bedrock:

- The provider sends an adapted schema: the answer format's, with `additionalProperties: false` on every object.
- When Bedrock refuses the option for a model, the provider asks the same turn again without the schema, so the loop
  asks in words, and it remembers the refusal for that model until the pod restarts.
- The adapted schema is one conformance case, so both runtimes send the same bytes.

### 6.3 Errors

| Bedrock answers | AIsolate reports |
|---|---|
| The key or the signature is not recognised | `<model> (model <id>): the credentials were refused; set them again on the model in AIsolate` |
| Access denied, with valid credentials | `<model> (model <id>): access was denied; the credentials may not invoke it, or the account lacks the model` |
| An unknown model, or a request it rejects | The model is unavailable, as today; not retried |
| Throttled, timed out, or a server error | The model is unavailable, as today; counted as transient |

No message and no log line carries the service's response body, which can quote the conversation. The
documentation says that a Region not enabled for the account looks like refused credentials.

### 6.4 Java

A third `CatalogLlm`, beside `OllamaLlm` and `OpenAiLlm`, built on Spring AI's `BedrockProxyChatModel` (module
`spring-ai-bedrock-converse`, at the Spring AI version the repository pins).

- The module maps Spring AI's messages and tool calls to Converse and back, and its options carry the output
  schema, which the agent loop already sets through `StructuredOutputChatOptions`.
- AIsolate builds the AWS client itself and hands it to the module: the endpoint from the URL, the Region, the
  static credentials, the connect and read timeouts, no retries.
- A wrapper around the model, as `OpenAiLlm` has, adapts the schema, falls back when the option is refused, and
  turns the SDK's exceptions into the messages of section 6.3.
- The module brings the AWS SDK (Apache-2.0) into the Java airlock's image and lock file. The plan measures the
  growth and leaves out what the airlock does not use, where the module allows.

### 6.5 Python

A third class in the Python airlock's model module, beside `Ollama` and `OpenAi`, on the HTTP client it already
uses.

- Its own mapping between the loop's messages and Converse's, in both directions.
- Its own request signer (AWS Signature Version 4) with the standard library's hashing, about a hundred lines.
- The same adaptation, fallback and messages as Java.

## 7. Residency

AIsolate does not decide where Bedrock processes a request. The model id does:

| The model id | Requests are processed |
|---|---|
| A plain model id | In the Region of the endpoint |
| A profile id that starts with a geography, such as `eu.` | In one of that geography's Regions |
| A profile id that starts with `global.` | In any commercial Region |
| Anything else, such as the ARN of a profile the customer made | Unknown to AIsolate |

- **A notice.** The model's form in the AIsolate UI and the deploy's output say which of the four a model id is.
- **An install setting.** `platform.llms.bedrock.crossRegion` is `any` (the default), `geography` or `none`.
  `geography` admits plain ids and geography profiles; `none` admits plain ids only. An unknown id is admitted by
  `any` alone. An airlock whose catalogue holds a Bedrock model the setting does not admit is Invalid and runs
  nothing, like an airlock that names an unmapped host.
- **The limit.** AIsolate reads the name; AWS does the routing. The setting prevents a mistake or a developer's
  choice. The record of where a request was processed is AWS's own, and the documentation shows how to read
  `inferenceRegion` in CloudTrail.

## 8. Embeddings

Asking a Bedrock model to embed gives the existing `cannot embed` message. Bedrock embeds
through a different API, with a request shape per model family. Each runtime's provider keeps one method where a
mapper per family is added. An airlock that needs passages embeds with another model of its catalogue.

## 9. Testing

- **Against a local stub of Converse, in both runtimes:** the mapping, a tool round trip, the adapted final turn,
  the fallback, each error of section 6.3, and the timeout. CI runs these.
- **The Python signer:** AWS's published signature examples as vectors.
- **Conformance:** the provider list; a catalogue entry without its credentials refusing the start; the messages;
  the adapted schema; the Python request as data. The cases that use `bedrock` as the made-up unknown provider take
  another name.
- **Backend, AIsolate UI and controller:** the form's two fields and their validation, the Secret's keys, the pod's
  variables, the Region read from the URL, the notice, and the setting making an airlock Invalid.
- **Live tests.** Opt-in by an environment variable, run locally with the tester's own AWS profile, and never in
  CI. For each model family the account reaches: a plain answer, a tool round trip, the final turn, and one whole
  exchange of a template airlock. In two Regions the tester names, one of them a Region without in-Region models.
  They cost cents.
- **What was proven.** The documentation lists the model families and the kinds of Region the live tests passed
  for, with the date. Bedrock is called supported for those.

## 10. Settings

| Setting | Default | Meaning |
|---|---|---|
| `provider: bedrock` (a model) | | The model answers through Bedrock's Converse API |
| `platform.llms.bedrock.crossRegion` | `any` | `geography` or `none` restricts cross-Region profiles |
| `AISOLATE_LLM_<i>_ACCESS_KEY_ID`, `_SECRET_ACCESS_KEY` | from the Secret | A Bedrock model's credentials, in the pod |

The Helm chart lives in its own repository and needs the new value.

## 11. Documentation to update

`docs/concepts.md` (where models are defined), `docs/documents.md`, `docs/configuration.md`, `docs/install.md` (the
IAM policy, the egress, the residency setting), `docs/security.md` (credentials, model egress, the residual risks),
`docs/api.md` (the model form), `docs/develop.md`, `docs/observability.md`, a new page on Bedrock with what section 4
found, how to read `inferenceRegion` and what was proven, the vocabulary in `CONTRIBUTING.md` if a term is new, and
the release notes.

## 12. Residual risks

- **Long-lived keys.** The access keys do not expire. They sit in a Secret and in the pod's environment, as an API
  key does, and the developer's code in the pod can read the environment. Rotation is the operator's.
- **Residency is not AIsolate's to prove.** Section 7's limit.
- **Models differ.** A family the live tests did not reach may behave differently in tool calls or in the final
  turn. The fallback to words covers a refused schema; the documentation lists what was proven.
- **The provider's terms.** Prompts, passages and tool results leave the cluster for AWS, as they do for any model
  outside the network. Choosing a provider whose terms fit the data stays the operator's decision.

## 13. Not in this design

- Embeddings, streaming, temperature and other sampling settings.
- Workload identity and backend-issued temporary credentials.
- Prompt caching, guardrails, knowledge bases and Bedrock's own agents.
- The OpenAI-compatible endpoint as a supported path. The `openai` provider may still be pointed at it.

## 14. Implementation plan

One plan, **H. Bedrock provider**, which needs none of the plans of the audit text sealing and conversations
designs.

| Part | Contains |
|---|---|
| Catalogue and credentials | The provider name in the documents, the form's fields, the Secret's two keys, the pod's variables, the Region from the URL, the residency setting and notice |
| Java airlock | The provider on Spring AI's module, the client, the schema adaptation, the fallback, the errors |
| Python airlock | The Converse mapping, the signer, the same adaptation, fallback and errors |
| Around them | The conformance cases, the stub, the live tests, the documentation, the chart's new value |
