# Amazon Bedrock

How a model on Amazon Bedrock is defined, what it needs from the AWS account and the network, where Bedrock
processes a request, how a refusal reads, and which model families the live tests proved.

## The provider

`provider: bedrock` calls a model through Bedrock's Converse API, with a request signed with IAM credentials. Both
airlock runtimes, Java and Python, do it, and one conformance suite pins what they send and what they say
([conformance](../conformance/README.md)).

```yaml
llms:
  - id: nova
    provider: bedrock
    url: https://bedrock-runtime.eu-central-1.amazonaws.com
    model: eu.amazon.nova-micro-v1:0
    secretRef: aisolate-llm-nova-x7k2qa
```

`model` is a model id or an inference profile id, exactly as Bedrock names it. The `secretRef` names the Secret
that holds the model's two keys (`accessKeyId` and `secretAccessKey`); the AIsolate UI sets it when an admin or a
developer types the keys on the model's form ([Credentials](security.md#credentials)). A Bedrock model is defined
on the install, a space or an airlock. A version cannot define its own: a version's model takes no credential, and
the deploy refuses one with the words `define it on its airlock`.

Bedrock also offers an OpenAI-compatible endpoint, and the `openai` provider can call it. Use that when you want
one of the few model families that endpoint serves and you accept its keys: AWS recommends the long-lived bearer
keys for exploration only, the short-lived ones last twelve hours at most, and they are offered in some Regions
only. On 2026-12-02 the endpoint answered for an open-weight OpenAI model and answered `The model doesn't exist or
doesn't support this API` for Anthropic Claude and Amazon Nova. Those answer through Converse, which is what
`provider: bedrock` calls. The OpenAI-compatible endpoint is not a supported path; the `openai` provider may be
pointed at it.

Not supported: embeddings (asking a Bedrock model to embed answers `cannot embed`; an airlock that needs passages
embeds with another model of its catalog), streaming and sampling settings in an airlock's chat (a gateway streams and
passes them: [below](#a-bedrock-model-through-a-gateway)), workload identity,
temporary credentials issued by the backend, prompt caching, guardrails, knowledge bases and Bedrock's own agents.

## The URL and the Region

`url` is the runtime endpoint of one Region:

| Endpoint | URL |
|---|---|
| Public | `https://bedrock-runtime.eu-central-1.amazonaws.com` |
| FIPS | `https://bedrock-runtime-fips.us-east-1.amazonaws.com` |
| Private (a VPC interface endpoint) | `https://vpce-0123456789abcdef0-abcd1234.bedrock-runtime.eu-central-1.vpce.amazonaws.com` |

The Region that signs the request is read from the host: the label after `bedrock-runtime` or
`bedrock-runtime-fips`. A private endpoint's host keeps it, as above, so it works the same; a private DNS name of
your own that does not hold `bedrock-runtime.<region>` has no Region to read. A URL whose host names none is
refused when the model is saved, at the deploy, by the controller (the version is held back) and by the pod at its
start:

```
names no AWS Region: a Bedrock URL's host holds bedrock-runtime.<region>, as in https://bedrock-runtime.eu-central-1.amazonaws.com
```

No field is added to the document for the Region.

## The keys and the IAM policy

A Bedrock model has two keys, an AWS access key id and its secret. Both are required: a model without them is
refused when saved, and a pod that finds one without them refuses to start. They are write-only on the form and
handled as an API key is: sealed in the backend's database, written to one Secret, handed to the pod as
`AISOLATE_LLM_<i>_ACCESS_KEY_ID` and `AISOLATE_LLM_<i>_SECRET_ACCESS_KEY`
([Configuration](configuration.md)). A developer can replace them and never read them; an admin reveals them under
the rules of [Credentials](security.md#credentials).

**The keys are long-lived and need rotating.** They do not expire, and the developer's code in the airlock pod can
read its environment. Create an IAM user for AIsolate alone, give it the policy below and nothing else, and rotate
its access key on a schedule; the new pair is typed on the model's form and the old one deleted in IAM. On an edit,
leaving both key fields blank keeps the stored pair only while the model's provider and URL stay as saved, and the
form says so only then; a new provider or URL asks for the keys again.

The policy allows `bedrock:InvokeModel` and nothing else, on the inference profiles the models name and on the
foundation models behind them. A profile routes a request to several Regions, and Bedrock checks the permission on
the foundation model in the Region that processes it, so the foundation-model ARN carries a `*` for the Region. For a
global profile Bedrock checks the Region-less `arn:aws:bedrock:::foundation-model/<model>` with `aws:RequestedRegion`
set to `unspecified`; the `*` covers it, but an organisation whose service control policy denies Regions must allow
`unspecified`, or global profiles answer `AccessDeniedException` with valid keys.

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": "bedrock:InvokeModel",
      "Resource": [
        "arn:aws:bedrock:<region>:<account>:inference-profile/eu.amazon.nova-micro-v1:0",
        "arn:aws:bedrock:*::foundation-model/amazon.nova-micro-v1:0"
      ]
    }
  ]
}
```

`<region>` is the Region of the model's URL and `<account>` the AWS account id. A model id (`qwen.qwen3-32b-v1:0`)
needs only the foundation-model ARN, with the Region you call; add one pair of lines per model. For a geography
profile the `*` can be narrowed: list every destination Region `aws bedrock get-inference-profile` shows for the
profile, and keep the list current as AWS adds Regions. A global profile keeps the `*`, or adds the Region-less
`arn:aws:bedrock:::foundation-model/<model>` to the list: no list of Regions covers that ARN, and without it the
profile's requests are denied.

## The egress

The endpoint's host is a host like any model's: map it in `platform.egress.hosts` (a NetworkPolicy peer, a `cidr`
or selectors, and a port) or list it in `platform.egress.proxy.domains`. A signed request passes through the egress
proxy unchanged, because the proxy only tunnels the encrypted connection. With a private endpoint, map the
endpoint's own host.

The controller gives a Java pod the proxy as `-Dhttps.proxyHost`, `-Dhttps.proxyPort` and `-Dhttp.nonProxyHosts`,
and a Python pod as `HTTPS_PROXY` and `NO_PROXY`. The AWS SDK's Apache client reads `http.proxyHost` for its default
proxy, which the controller does not set, so the Java airlock asks the JDK's `ProxySelector` for the endpoint's
proxy, which applies exactly those options, and gives it to the client. A host in `http.nonProxyHosts` goes direct.
The Python airlock honours `HTTPS_PROXY` and `NO_PROXY`.

A version whose Bedrock host is neither mapped nor proxied is held back and runs nothing, as for any host.

## Where Bedrock processes a request

AIsolate does not decide where Bedrock processes a request. The model id does. AIsolate reads the id's first
dot-separated label:

| The model id | Requests are processed |
|---|---|
| A model id: its first label is a model provider Bedrock lists (`qwen.qwen3-32b-v1:0`) | In the Region of the endpoint |
| A geography profile: it starts with a geography code (`eu.amazon.nova-micro-v1:0`) | In one of that geography's Regions |
| A global profile: it starts with `global.` | In any commercial Region |
| Anything else: an ARN, a profile the account made, a provider or geography AWS adds later | Unknown to AIsolate: AWS decides |

The codes and providers AIsolate knows were measured on 2026-12-02:

- geography codes: `us`, `us-gov`, `eu`, `apac`, `au`, `jp`, `ca`;
- model providers: `ai21`, `amazon`, `anthropic`, `cohere`, `deepseek`, `google`, `luma`, `meta`, `minimax`,
  `mistral`, `moonshot`, `moonshotai`, `nvidia`, `openai`, `qwen`, `stability`, `twelvelabs`, `writer`, `xai`,
  `zai`.

An id outside the lists is unknown. A list that has fallen behind therefore refuses a model when the setting
restricts, and never admits one wrongly.

**The notice.** The model's form in the AIsolate UI, under the model as it is typed, and the deploy's output say
which of the four a model id is:

| Kind | Notice |
|---|---|
| model id | `<model> is a model id: requests are processed in the Region of its URL, <region>.` |
| geography profile | `<model> is a geography profile: requests are processed in one of the Regions of its geography, <code>.` |
| global profile | `<model> is a global profile: requests are processed in any commercial AWS Region.` |
| unknown | `<model> is no model id or profile AIsolate can place: AWS decides where requests are processed.` |

**The setting.** `platform.llms.bedrock.crossRegion` is `any` (the default), `geography` or `none`
([Configuration](configuration.md)):

| Value | Admits |
|---|---|
| `any` | every model id, geography profile, global profile and unknown id |
| `geography` | model ids and geography profiles |
| `none` | model ids only |

A version that sees a Bedrock model the setting does not admit is `Invalid` and runs nothing. A model defined on the
`Global` is left out of every catalog instead, with the problem on the `Global`'s status, and a version whose main LLM
it is is held back. The problem reads
`<model> is a global profile, which platform.llms.bedrock.crossRegion geography does not admit`
([What the controller checks](release.md#what-the-controller-checks)). The setting judges `provider: bedrock` models
only: an `openai` model pointed at Bedrock's OpenAI-compatible endpoint is not judged, as that path is not supported
([The provider](#the-provider)).

**The limit.** AIsolate reads the name and AWS does the routing. The setting prevents a mistake or a developer's
choice; it does not prove where a request was processed. The record of that is AWS's own, in CloudTrail, as
`additionalEventData.inferenceRegion` of a `Converse` event. CloudTrail records it for a request through an inference
profile only; a request on a model id has none, and was processed in the event's `awsRegion`:

```bash
aws cloudtrail lookup-events --region eu-central-1 \
  --lookup-attributes AttributeKey=EventName,AttributeValue=Converse \
  --max-results 50 --output json \
  | jq -r '.Events[] | .CloudTrailEvent | fromjson
           | [.eventTime, .awsRegion, .additionalEventData.inferenceRegion, .requestParameters.modelId] | @tsv'
```

`awsRegion` is the Region of the endpoint that received the request and `inferenceRegion` the Region that processed
it; `inferenceRegion` is empty for a request on a model id (processed in `awsRegion`). A request sent to one Region
through an `eu.` profile was measured processed in another Region of the profile.

## What the service showed

Measured on 2026-12-02 with an ordinary AWS account, in two Regions, and on 2026-12-03:

- Converse answers a signed request with the text, a stop reason and the token counts.
- A tool call comes back with the stop reason `tool_use` and a tool request block. Amazon Nova puts a block of its
  own reasoning, as plain text, beside the tool request.
- Structured output differs by model. Nova Micro refuses the option outright (`This model doesn't support the
  outputConfig field`). Claude Haiku accepts it only when every object of the schema sets `additionalProperties` to
  false, and then follows AIsolate's schema.
- Some Regions offer no model in-Region: one listed 39 models, each through an inference profile only.
- A request can leave the Region it was sent to ([above](#where-bedrock-processes-a-request)).
- A Region that is not enabled for the account answers `UnrecognizedClientException`, the same error as a wrong
  key. It looks like refused credentials.
- A model the account lacks answers `AccessDeniedException`, with valid credentials.
- Two user messages in a row are accepted (Nova Micro, Claude Haiku 4.5), and the exchange sends them: the context,
  then the question.
- An assistant message with no content is refused (`ValidationException: The content field in the Message object at
  messages.1 is empty…`). AIsolate leaves out an assistant message with no text and no tool call, which an empty
  model reply followed by the nudge towards the tools would otherwise produce.
- No model refused an empty `system` list, which a handler's chat sends.
- The AWS SDK's Apache client reads `http.proxyHost` for its default proxy, not `https.proxyHost`
  ([The egress](#the-egress)).

## Errors

Both runtimes classify a refusal by the AWS error code: the `x-amzn-ErrorType` header up to its first `:`,
otherwise the body's `__type` after its last `#`. No message and no log line carries the service's response body,
which can quote the conversation.

| Bedrock answers | AIsolate reports |
|---|---|
| The key or the signature is not recognised: `UnrecognizedClientException`, `InvalidSignatureException`, `SignatureDoesNotMatch`, `IncompleteSignatureException`, `MissingAuthenticationTokenException`, `InvalidClientTokenId`, `ExpiredTokenException` | `<model> (model <id>): the credentials were refused; set them again on the model in AIsolate` |
| `AccessDeniedException`, with valid credentials | `<model> (model <id>): access was denied; the credentials may not invoke it, or the account lacks the model` |
| A `ValidationException` that names `outputConfig`, on a request that carried a schema | The format request is asked again in words ([below](#the-format-request)) |
| Throttled, timed out, or a server error: status 408, 429 or 500 and over; `ThrottlingException`, `ServiceQuotaExceededException`, `ModelNotReadyException`, `ModelTimeoutException`, `ModelErrorException`, `ServiceUnavailableException`, `InternalServerException`; no answer at all | The model is unavailable, as for any model; counted as transient; not retried |
| Anything else: an unknown model, a request the model rejects | The model is unavailable; not retried |

A Region that is not enabled for the account answers `UnrecognizedClientException`, so it reads as the first row:
if the keys are right, enable the Region in the AWS account. The two sentences of the first rows are what the pod's
log line `model endpoint … failed with …` carries for the model that answers, so the operator learns the reason
without a response body.

## The format request

The agent loop constrains the final model call, the format request, to the answer format's schema where the
provider has structured output, and asks for the format in words elsewhere. For Bedrock:

- The provider sends the answer format's schema with `additionalProperties: false` on every object.
- When Bedrock refuses the option for a model (a `ValidationException` that names `outputConfig`), the provider asks
  the same call again without the schema, so the loop asks in words, and it remembers the refusal for that model
  until the pod restarts.
- Both runtimes send the same bytes: the adapted schema is one conformance case.

If a model answers the format request with text that is not the answer format, the loop asks once more in the
format and then shows the answer as written.

## A Bedrock model through a gateway

A [gateway](concepts.md#gateways) lists a Bedrock model among its `gateway.models` like any other, and a caller asks
it in
OpenAI's chat completions format. The gateway translates the request to Converse, or to ConverseStream for
`stream: true`, signs it with the model's two keys as any Bedrock call, and translates the answer back; the answer names
the gateway's model id, and its id is `chatcmpl-` and the request's trace id. The same airlock-pod client, URL, Region
and egress rules apply ([The URL and the Region](#the-url-and-the-region), [The egress](#the-egress)); ConverseStream
needs the AWS SDK's asynchronous Netty client, which the airlock image now carries (the jar is 348,241 bytes, 0.22 %,
larger), pinned to HTTP/1.1: left to the SDK's default negotiation, every TLS connection to Bedrock closed before its
request (measured live on 2026-12-04).

**The mapping.**

| OpenAI's request | Converse |
|---|---|
| `system` and `developer` messages | the system blocks, each text part a block of its own |
| `user` text | a user message, each text part a text block of its own |
| an `assistant` message | its text and one `toolUse` block per tool call, in order; `arguments` are parsed as a JSON object, and anything else is 400 `field`, refused with a `refusal` line before any request line |
| consecutive `tool` messages | one user message of `toolResult` blocks, each text part of a result a block of its own |
| `max_tokens` or `max_completion_tokens`, `temperature`, `top_p`, `stop` | `inferenceConfig` |
| `tools` | `toolSpec`s (a tool without `parameters` takes an empty object schema); no `toolConfig` for `tools: []` |
| `tool_choice` `auto`, `required`, a named function | `auto`, `any`, `tool` |
| `response_format` `json_schema` | `outputConfig`, with the schema as the format request sends it (`additionalProperties: false` on every object), its `name` and `description` kept |

| Converse's answer | OpenAI's |
|---|---|
| text blocks | joined into `content`; a text block beside a `toolUse` is kept, Amazon Nova's `<thinking>` text included; a `reasoningContent` block is dropped, as the chat path's Bedrock provider drops it |
| `toolUse` | `tool_calls`, `arguments` the input's compact JSON |
| `end_turn`, `stop_sequence` | `finish_reason` `stop` |
| `max_tokens`, `model_context_window_exceeded` | `length` |
| `tool_use` | `tool_calls` |
| `content_filtered`, `guardrail_intervened` | `content_filter` |
| any other stop reason | `stop` |
| the token counts | `prompt_tokens` adds the cache's read and written tokens, as the chat path counts input |

**What it refuses.** A request is refused for a Bedrock model, 400 `unsupported` with `param` naming the field and
before any
audit line but a `refusal`, when Converse cannot honour it: `seed`, `frequency_penalty` and `presence_penalty`;
`tool_choice` `none` (Converse can only forbid tools by offering none), and `required` or a named function without
`tools`; `response_format` `json_object` (it has no JSON mode without a schema); a tool with `strict: true`; `name` on a
message; `max_tokens` beside `max_completion_tokens`, or a limit past 2147483647 (Converse's `maxTokens` is 32 bits);
tool
calls or tool results in `messages` while `tools` is absent or empty (Converse refuses `toolUse` and `toolResult` blocks
without a `toolConfig`, and the gateway invents none: measured on 2026-12-04, `ValidationException`, "The toolConfig
field must be defined when using toolUse and toolResult content blocks"); a `system` or `developer` message after the
first other message (the system blocks come first); an assistant message with neither text nor tool calls (Converse
refuses empty content). Each text part the caller wrote is a block of its own, since Converse takes several in one
message and joined they would run together (`Hello` and `world` would reach the model as `Helloworld`); a blank one is
no block, in every role, and a tool result whose text is all blank keeps it as its one block.

**No fall back to words.** The chat path asks the format request again in words when a model refuses `outputConfig`
([The format request](#the-format-request)). A gateway does not: the caller wrote the request and the model's refusal is
the caller's to read, so a model that refuses structured output (Nova Micro, [What the service
showed](#what-the-service-showed))
gives the caller that error: 400, type `invalid_request_error`, the service's message, `code` null.

**Errors.** Read from the AWS error code as the chat path reads it, and relayed in OpenAI's error format:

| Bedrock answers | The caller gets |
|---|---|
| A credentials code (the first row of [Errors](#errors)), `AccessDeniedException`, or an HTTP 401 or 403 | 502 `credentials_refused`, with a plain message: never the credentials, and the model's is the account's to fix |
| `ValidationException` | 400 `invalid_request_error`, the service's message, `code` null |
| `ThrottlingException` | 429, the service's message, type `requests`, code `rate_limit_exceeded`, as OpenAI writes a 429 |
| Anything else, or no answer | 502 `upstream_error` naming the status; 504 `timeout` when the read timeout passes |

**Concurrency.** The pod keeps two connection pools for each Bedrock model, one for plain calls and one for streamed
ones, each at the AWS SDK's default of 50 connections. A 51st call to the same model at once waits up to the SDK's
acquire timeout, 10 seconds, for a connection to free; when none does it is 502 `upstream_error`, not 504 `timeout`,
since Bedrock never heard of the call. More at once takes more of the gateway's pods (`platform.airlock.replicas`).

The log and the audit line's readable part hold the status and the error code alone: the service's message goes back to
the caller and nowhere else. In a stream the service names its exceptions with a lower-case first letter
(`modelStreamErrorException`, HTTP 424), and a failure after the stream opened is its last chunk, an error chunk with no
`[DONE]`. A stream that ends without a `messageStop` event, since the SDK's client reads a dropped connection as the
stream's end, is an error chunk `upstream_error` and the line's outcome `upstream_error`: `[DONE]` follows a
`messageStop` only. The live run on 2026-12-04 saw both a stream and a tool round trip through
`eu.amazon.nova-micro-v1:0` in `eu-central-1`; a Bedrock model that answers 424 `ModelErrorException` is a 502 with
the outcome `upstream_error`.

## What was proven

Live tests call Bedrock with the tester's own AWS profile, each model family the account reaches, in both runtimes.
Each model runs four cases: a plain answer, a tool round trip, the format request, and one whole exchange of a
template's airlock. They are opt-in and never run in CI, and cost cents. Run on 2026-12-03, between 04:25 and 04:37
UTC, on one account.

| Model family | Model | Kind of model id | Kind of Region | Java | Python |
|---|---|---|---|---|---|
| Qwen | `qwen.qwen3-32b-v1:0` | model id | a Region that serves models in-Region (`eu-central-1`) | all four cases passed; format with the schema | all four cases passed; format with the schema |
| Amazon Nova | `eu.amazon.nova-micro-v1:0` | geography profile | the same | all four cases passed; the model refused the schema and the format request was asked again in words: the fallback, proven live | the same |
| Moonshot Kimi | `global.moonshotai.kimi-k3` | global profile | a Region whose models are all behind inference profiles | all four cases passed; format with the schema | all four cases passed; format with the schema |
| OpenAI gpt-oss | `openai.gpt-oss-20b-1:0` | model id | in-Region | plain, tools and the exchange passed; the format request failed | the same |
| Anthropic Claude | Haiku 4.5 | geography profile | both kinds | not proven | not proven |
| Meta Llama | 3.2 3B and 1B, `eu.` profiles | geography profile | in-Region | not proven | not proven |
| Z.ai GLM | 5.3, `global.zai.glm-5.3` | global profile | profiles only | not proven | not proven |

Bedrock is supported for Qwen, Amazon Nova and Moonshot Kimi: proven in both runtimes, for a model id in a Region
that serves models in-Region, a geography profile in the same Region, and a global profile in a Region whose models
are all behind inference profiles.

What did not pass, and why:

- **OpenAI gpt-oss: the format request.** Bedrock accepted the schema and the model returned malformed JSON, a
  stray `{"` before the object, with its reasoning in a separate block that AIsolate drops. The failure is the
  model's. In an airlock the loop asks again once and then shows the answer as written; the whole exchange passed in
  both runtimes.
- **Anthropic Claude: not proven.** The account had not submitted Anthropic's use case details, so Bedrock answered
  `ResourceNotFoundException: Model use case details have not been submitted for this account`. It will be run once
  they are. Until it runs, Claude is not called supported, though the format request's schema rule (every object
  closed) was measured against Haiku on 2026-12-02.
- **Meta Llama 3.2, 3B and 1B:** Bedrock answered that the model version has reached the end of its life.
- **Z.ai GLM 5.3:** `AccessDeniedException`, the model is not available for this account. Both runtimes reported
  the sentence `access was denied; the credentials may not invoke it, or the account lacks the model`, the first
  live check of it.

A model family not listed as proven may behave differently in tool calls or in the format request. The fallback to
words covers a refused schema.

### Run them yourself

From the repository root. `AISOLATE_BEDROCK_LIVE` holds comma-separated `<region>=<model id>` pairs; without it
both tests skip. `AWS_PROFILE` picks the profile (default `default`).

```bash
AISOLATE_BEDROCK_LIVE='eu-central-1=qwen.qwen3-32b-v1:0,eu-central-1=eu.amazon.nova-micro-v1:0' \
  ./gradlew :apps:airlock:test --tests '*BedrockLiveTest*' -i

AISOLATE_BEDROCK_LIVE='eu-central-1=qwen.qwen3-32b-v1:0,eu-central-1=eu.amazon.nova-micro-v1:0' \
  uv run --project apps/airlock-python --frozen pytest apps/airlock-python/tests/live -s
```

A live Gradle run is never served from the build cache. The Python test reads `~/.aws/credentials` only and static
keys only, and does not go through an egress proxy. Each case prints one line, `bedrock-live <runtime> <region>
<model> <case> passed` or `failed: …`; a failure line gives the reason, not the answer.
