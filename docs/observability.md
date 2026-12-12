# Observability

AIsolate sends traces to the collector the organisation already runs and serves metrics to its scraper, in the
open formats only: OTLP for traces, the Prometheus text format for metrics. Any backend that reads them works;
AIsolate keeps no trace store, ships no collector and needs no dashboard tool. We recommend, all Apache-2.0: the
[OpenTelemetry Collector](https://opentelemetry.io/docs/collector/) in front of [Jaeger](https://www.jaegertracing.io)
for the traces, and [Prometheus](https://prometheus.io) for the metrics; the demo runs exactly that. The chart
carries an example dashboard for those who view their metrics in Grafana. The audit trail is in
[Security](security.md#audit-trail).

## Traces

The chart's one observability value, `platform.observability.otlpEndpoint`, turns them on. It is the
collector's OTLP/HTTP base URL, for example `http://otel-collector.monitoring.svc:4318`; the pods append `/v1/traces`.
Its host must be mapped in `platform.egress.hosts` or proxied: otherwise every space is `Invalid` with
`platform.observability.otlpEndpoint host <h> is not in platform.egress.hosts`. The controller renders it as
`MANAGEMENT_OTLP_TRACING_ENDPOINT` on every airlock pod and tool server, and each pod's NetworkPolicy reaches
that host. Without the value nothing leaves the pods: the spans still exist, so the audit line and the JSON
answer still carry a `trace_id`, but they go nowhere.

Every exchange is a trace: sampling is 1.0.

Each pod names a random instance of its own, `service.instance.id`, made once per process, in the resource of its
spans. So the trace store keeps each pod's spans in a process of their own, and the trace page can tell the pods apart.

### What one trace shows

An auditor's question to the `northbeck` airlock of the `auditor` template (21 spans):

```
http post /v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/chat
└── exchange audit/northbeck                    aisolate.outcome, aisolate.client, aisolate.figures.sourced,
    │                                           .computed, .unsourced and .mismatch (counts, never a value)
    ├── admission                               aisolate.admitted, aisolate.reason on a refusal
    ├── Read minutes and policies
    │   │                                       one span per context preparator and memory recall: aisolate.handler,
    │   │                                       aisolate.stage=pre_llm, aisolate.passages, aisolate.data_source
    │   └── embedding nomic-embed-text          aisolate.llm("gpt-embedding").embed in a handler: aisolate.llm, gen_ai.request.model,
    │       │                                   gen_ai.usage.input_tokens
    │       └── http post                       to the model provider
    ├── Remember the conversation               SessionMemory's recall
    ├── spring_ai chat_client                   Spring AI's spans, as Spring AI names them
    │   └── tool _calling
    │       ├── call
    │       │   └── chat granite4.1:8b          one per model call: aisolate.llm (the main LLM's id), gen_ai.request.model,
    │       │       │                           gen_ai.usage.input_tokens, gen_ai.usage.output_tokens
    │       │       └── http post               to the model provider
    │       ├── execute_tool related_party_payments
    │       │   └── tool related_party_payments aisolate.tool, aisolate.rows
    │       │       └── http post /mcp          the tool server, from here on
    │       │           └── governed query related_party_payments
    │       │               │                   aisolate.data_source, aisolate.entity, aisolate.rows, aisolate.outcome
    │       │               └── sql ledger
    │       └── call
    │           └── chat granite4.1:8b
    │               └── http post
    ├── spring_ai chat_client                   only when the answer was not in the answer format: the final
    │   └── …                                   turn, constrained to its schema ([Verification](verification.md))
    │                                           then one span per verifier (aisolate.verdict), none in this template,
    │                                           and per memory remember: aisolate.handler, aisolate.stage=post_llm
    └── Remember the conversation               SessionMemory's remember
```

A refusal is three spans: the HTTP span (403), `exchange` and `admission`, both with status ERROR.

A request at the door to an airlock's tools ([Call an airlock from your workflow](integrate.md#an-agents-own-tools))
has the same root, named `door <space>/<airlock>` in place of `exchange <space>/<airlock>`, and the same `admission`
under it; the HTTP span is `http post /v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/mcp`. A call that
is relayed adds one `tool <name>` span, with `aisolate.tool` and `aisolate.rows`, and the tool server's spans under it
as for a question. No model, handler or verifier runs, so there is none of their spans. The Monitoring trace tree
reads a root that starts with `door ` as kind `door`.

A request at the lending entry of the lending airlock's pod, `POST /lending/mcp` ([Security, The lending entry's
path](security.md#the-lending-entrys-path)), has a root span named `lending <space>/<airlock>` in place of `exchange
<space>/<airlock>`, tagged `aisolate.borrower` with the borrowing airlock's id, under the pod's HTTP span. A list and the
handshake have no `admission` span, since they judge no one for a line; a call has one, and, when it is relayed, one
`tool <name>` span with the tool server's spans under it as for a question. A request the 404 refuses has no `lending`
root. Its `traceparent` and `tracestate` are taken when the request proves a borrowing pod, so the lent call's spans
join the borrowing exchange's trace and its audit line's `trace_id` is that trace's; the airlock pod of a borrowing
airlock sends them ([A borrowing exchange](#a-borrowing-exchange)).

A memory's `remember` is optional: in Java a default that does nothing, in Python `@memory` needs `recall` alone
([Develop, Conversations](develop.md#conversations)). A memory without one still leaves the same span after the
answer, and the same `handler_ran stage=memory_remember` line, as one that has it; AIsolate records the exchange in
the conversation itself, under no span of its own.

- Every AIsolate span carries `aisolate.airlock`, `aisolate.version` and `aisolate.revision`; the airlock pod's
  also carry `aisolate.space`.
- `aisolate.outcome` on the `exchange` span is the audit line's: `answered`, `dont_know`, `refused` or `error`.
  On the tool server's span it is `rows`, `empty`, `denied` (no rule granted anything, the silent deny),
  `invalid` (arguments the tool refused) or `error`.
- A caller's own `traceparent`, `tracestate` and `baggage` are ignored at the airlock pod: every exchange starts
  its trace there, so a caller can neither choose the `trace_id` the audit line and the answer carry nor sample
  an exchange out of the trace store. The one exception is a proven borrowing pod at the lending entry, whose
  `traceparent` and `tracestate` are taken (its `baggage` and the B3 headers stay hidden): the holder of a lending's
  secret, on a pod the NetworkPolicy lets through, then chooses the `trace_id` of the line the lent call leaves
  ([Security, Residual risks](security.md#residual-risks)). Every other caller's trace headers are hidden, those of a
  request at the lending port that does not prove a borrower and those of a holder of a secret who asks any other path
  included.

### A borrowing exchange

An exchange of an airlock that borrows tools ([Security, A borrowed call](security.md#a-borrowed-call)) has two more
kinds of span. After `admission`, and before the context preparators, one `borrowed tools` span covers the lists of the
lending airlocks, which are sent all at once: each list carries that span's `traceparent` (and `tracestate`, when there
is one, never `baggage`), so each lending pod's spans of the list are under it. The version of an airlock that borrows
nothing, or whose `borrowed.json` lends none of its borrowed tools, has no such span. Then each borrowed call the model
makes is one `tool <airlock>/<tool>` span (`tool hr-contracts/read_headcount`), under Spring AI's `execute_tool`, as an
own tool's is, with `aisolate.tool` the same name, `aisolate.rows` (`aisolate.passages` instead when the result was a
connector's passages) and `aisolate.lender`, the lending airlock's id (`hr-contracts`); an own tool's span has no
`aisolate.lender`. The call sends that span's `traceparent`, so the lending pod's `lending` span, its `admission`, its
`tool` span and the tool server's spans under them, join the exchange's trace, and the `trace_id` of the borrowing
exchange's line and of the lending airlock's line for that call are one. The span holds no secret, no token, no argument
and no row: the lending's secret is in no span.

The trace page of such an exchange, in the AIsolate UI, reads the joined trace for the caller
([API, Traces](api.md#get-v1tracestrace_id)). The trace holds the spans of both airlocks' pods, in one space or two, and
no team is shown the other's: a span is shown to a caller who reads its space.

- **The audit lines.** The page reads at most 8 lines of the trace among the spaces the caller reads, and shows the
  exchange's line when it is among them, else the gateway request's, else the newest. A developer of the lending space
  alone, who reads no exchange line, is shown the lending airlock's newest lent call's.
- **A span's space** is its own `aisolate.space`; else the space of the tagged spans that first meet it from below
  within its own process, when that process names its instance, walking down only through untagged spans of the same
  process (an airlock pod's HTTP span, which is untagged, takes its `exchange`, `lending` or `door` span's); else, when
  its process names its instance, its parent's space (the tool server's spans, which carry no tag). A span whose tagged
  descendants of its own process disagree, and an untagged span with no process, or whose process names no instance,
  in a trace of more than one space, fail closed: they are shown only to a reader of every space in the trace.
- **What each team sees.** The caller is shown the spans of the spaces it reads and nothing of the others. A kept span
  whose parent was dropped is a root of the tree.
- **`gone`** means nothing is left to show for the caller or the store no longer holds the trace; the two look alike.
  The backend reads at most 2,000 spans of a trace and 8 MiB of the store's answer, and shows a tree of 200 levels at
  most: a trace over any of them is `gone`, never cut short, and each of the three leaves a warning in the backend's
  log naming the trace; the depth cap's reads `trace <id>: its spans nest deeper than the 200 levels the page shows:
  shown as gone`. Real exchanges have tens of spans, a few levels deep.

The rule rests on separate processes: each pod's instance id is random and leaves the pod only for the collector and
the trace store. It also rests on span ids, which are not known outside their pod ([Security, Residual
risks](security.md#residual-risks)). A joined trace recorded before 0.1.56 names no instance for its Java pods, so it
shows a reader of one space its tagged spans and what they place.

The Tracing tab names the two kinds of span lending adds: the lending airlock's root, `lending <space>/<airlock>`, as
kind `lending` ("Lending entry · <space>/<airlock>"), and the borrowing exchange's `borrowed tools` span, as kind
`borrowed` ("Borrowed tools"). A borrowed call is a `tool <airlock>/<tool>` step.

### A connector's calls

A connector's pod ([Connectors](connectors.md)) opens the same `lending <space>/<airlock>` root as any lending entry,
and under it three spans, each of which exists only when the request got that far. A request for a person the connector
does not admit, or one refused before the exchange, has none of them.

| Span | Observation | Tags |
|---|---|---|
| `token exchange` | `aisolate.trace.connector.exchange` | `aisolate.outcome`: `kept` (a token exchanged earlier for this person was still good), `exchanged`, or the word of the failure (`exchange_refused`, `exchange_unreachable`) |
| `tool server list` | `aisolate.trace.connector.list` | `aisolate.outcome`: `listed` or the failure's word; `aisolate.tools.listed` (what the server listed), `aisolate.tools.offered` (what the connector offers of them) and `aisolate.pages` |
| `tool <name>` | `aisolate.trace.tool` | `aisolate.tool`, `aisolate.tool_server` (the server's id), `aisolate.rows` or `aisolate.passages` (a count), `aisolate.outcome`: `answered` or the word of the failure |

Each request to the tool server carries the call's `traceparent` and nothing else of the trace: no `tracestate`, no
`baggage`. The spans hold counts, durations and words and never a token, an argument, a tool's description, a row or a
passage, so a trace says that a connector's call took the time it did and how it ended, not what was asked.

In the AIsolate UI, the trace page of an exchange shows a connector's call with its tool server, its passages and
whether the server's answer was cut. The tool server and the passages come from the call's span or, when the span lacks
them, its audit line; whether it was cut comes from the audit line alone ([In the AIsolate UI](#in-the-aisolate-ui)). The **Audit** page shows the same line with its tool description hash and, for a failed call,
the word of its error ([Audit](audit.md#reading-it)).

### What a request in OpenAI's format shows

A chat version also answers OpenAI's chat completions API
([Call an airlock from your workflow](integrate.md#openais-format)), and such a request is an exchange: the same trace
as above, rooted in `exchange <space>/<airlock>` with its `admission`, its model calls, tools and verifiers, and the
same metrics (`aisolate_exchanges_total`, `aisolate_refusals_total` with the reasons `role`, `client` and `tester`, the
token usage). Only its route is named, and each runtime names it in its own template. The HTTP span of the Java pod is
`http post /v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/chat/completions`, the model list's
`http get /v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/models`; the Python pod's are
`http post /v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/openai/v1/chat/completions` and
`http get /v1/spaces/{spaceId}/airlocks/{airlockId}/versions/{version}/openai/v1/models`.

The model list has an `exchange` span of its own in both runtimes, with no span under it: no admission span, no model
call, no tool and no audit line, so it counts in no exchange metric. The body's own faults (400) and a model that is
not the airlock's id (404) write no audit line, so no exchange or refusal counts either; the pod logs
`openai request refused: <code> (<status>)`, the code and the status alone, never the key or the value the caller
sent. A 403 on these paths is logged as at the chat endpoint, `403 <method> <route>: <space>/<airlock> does not admit
…`, the route in each runtime's template above. Its other log lines are an exchange's. A caller that leaves mid-stream
does not stop the exchange. Nothing a caller sent is in a span, a metric or a log line.

### What a gateway's request shows

A request to a gateway ([Concepts](concepts.md#gateways)) is a trace of its own, rooted in the observation
`aisolate.trace.gateway` instead of `exchange`:

```
http post /v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1/chat/completions
└── gateway acme/models                         aisolate.client (the token's azp), aisolate.airlock, .version, .revision
    ├── admission                               aisolate.admitted, aisolate.reason on a refusal
    └── chat granite4.1:8b                      one per request: aisolate.llm (the gateway's model id), gen_ai.request.model,
                                                gen_ai.usage.input_tokens, gen_ai.usage.output_tokens
```

A request the gateway refuses is the HTTP span, `gateway` and `admission`, with no model span; `GET …/models` is the
HTTP span, `gateway` and `admission`. The model span has no child: the call to the model's server is not instrumented.
It is made from counts alone: its prompt holds no message, its options the
catalogue's model name only, and its answer the server's token counts. A caller's own `traceparent` is ignored as for an
exchange. What never goes into a span holds here too, and for the request's body in particular: no prompt, answer, tool
argument or JSON key the caller chose, and no `AIsolate-On-Behalf-Of` subject or token. The audit lines, not the spans,
hold the person: a gateway call's two lines share its `trace_id`, and **Monitoring > Tracing** lists one row per call,
with the outcome `no_answer` while no answer line is stored within the period; the trace page shows the request line
and the answer line side by side, and an answer line stored alone as the answer, with **No request recorded**.

### What never goes into a span

No question, answer, prompt, completion, passage, row, figure's value, SQL statement, token (a connector's exchanged one
included), a tool server's client secret, lending secret, e-mail,
user, conversation id or role: the audit line names the user and the trace. The `exchange` span counts the answer's figures by
provenance, never what they are. Spring Security makes no spans here: its spans list the caller's roles, and
in a small team a role names one person. A span that failed has status ERROR and `error.type`, the exception's
class (in Python its name, without its module), and no message and no exception event: an exception's message may
quote any of these. A request's path can hold a conversation id (a person's history is read at
`…/versions/<v>/conversations/<id>`), so the airlock pod's server span never carries the path. The Java pod's carries
the route the request matched in `http.url`, `UNKNOWN` when none did; the span's name and its other tags were the route
already. The Python pod's carries the route in its name (`http get <route>`) and in `http.route`, and has no
`http.url`. The pod's 403 line, `403 <method> <route>: …`, names that route and never the path, for every request but
a gateway's: the chat endpoint's, the door's, a person's history requests and a chat version's OpenAI paths
([above](#what-a-request-in-openais-format-shows)). A gateway logs `gateway request refused: <reason>`.
The question and the answer are in the audit line
only, and there, on a sealing install with the backend, they are sealed with the asker's key ([Security, Sealed text](security.md#sealed-text)).
Nor does AIsolate's own code write them in the pods' log lines: an exchange that fails unexpectedly, and a tool
call that fails other than on its arguments, are logged by the type and the frames of each exception, without the
messages. An airlock's handler code sees them while the exchange runs and can log them itself, or put them in an
`LlmException` (Python: `LlmError`) it fails with, whose message the pod logs as written; a tool plugin's code can
log what it sees too ([Residual risks](security.md#residual-risks)).

### In the AIsolate UI

**Monitoring > Tracing** shows the traces without a trace viewer: the exchanges newest first, by space, airlock and
time, each with its outcome (a call through the door reads as the Audit page reads it, `Tool call: answered`),
duration, tokens, model calls and tool calls; the list does not search the text
(sealed on a sealing install). One opens its trace page, titled by the trace id with the user, the airlock and the time, the steps as a tree (admission, each context preparator with its embedding, each model
call, each tool call down to the tool server's governed query and its SQL, the verifiers, the memory), the
selected step's attributes, and the steps on a time axis. The admin sees every space's, a developer the spaces
they develop; the auditor reads the **Audit** pages instead.

The list is the audit trail's, so who sees which trace is the audit's rule, and what the page shows of the
exchange comes from the audit line, never from a span. For a sealed line the exchange step shows that its question
and its answer are sealed, with the outcome, the reason and the figures' counts, and a tool step shows no
arguments; for a line in clear (stored before sealing, or a development install's), the question, the answer and the tool call's arguments. A request at the
door, a call it relayed or one it refused, asked no question: what the audit line gives of it is its call, the tool
and its arguments, sealed or in clear as the line keeps them, with the outcome. The steps come from the trace store, which the
backend reads in the cluster; the browser never calls it. The chart's `platform.tracing.queryUrl` names its query
API, Jaeger's (`http://jaeger.monitoring.svc:16686`) or any store that answers Jaeger's `GET /api/traces/{id}`
alike, and `platform.tracing.egress` the NetworkPolicy peer the backend reaches it at, that host and port only.
Unset, the AIsolate UI has no Monitoring and the trace endpoints are 404.
The endpoints: [The trace endpoints](api.md#the-trace-endpoints).

**Monitoring > Metrics** draws the example dashboard's five panels without Grafana: exchanges and tokens per
minute by airlock, the p95 exchange duration, refusals by reason and tool calls by tool, over the last hour, day,
week or month, by space and airlock. The backend asks Prometheus in the cluster (`platform.metrics.queryUrl`, with
`platform.metrics.egress` its NetworkPolicy peer, that host and port only) the dashboard's queries and no other:
nothing the browser sends becomes PromQL but an id. A developer's are scoped to their spaces by the series'
`space` label, so it needs the scrape relabeling below; series without it reach the admin alone. Unset, there is
no Metrics tab. The endpoint: [The metrics endpoint](api.md#the-metrics-endpoint).

## Metrics

Every AIsolate pod (controller, backend, airlock pods, tool servers) serves actuator on a management port of its
own, 9464, which no Service and no Ingress exposes: `/actuator/prometheus` without a token, and the health
groups the kubelet probes. The pod's container port is named `management`. A scraper reaches it through one
NetworkPolicy rule on each of those pods: a pod labelled `aisolate.dev/scraper: "true"`, in any namespace, on
9464 alone. Label your Prometheus pods (or your agent's) with it; the API and chat ports stay closed to it, and
the databases, the AIsolate UI and the egress proxy have no such rule. The label is a pod's own: anyone who may
create a pod in the cluster may set it and read the series, which carry names and counts only. The backend's
policy admits any peer on its ports, 9464 included. The
backend also answers `/readyz` on its API port, which the AIsolate UI probes.

| Series | Labels | Counts |
|---|---|---|
| `aisolate_exchanges_total` | `airlock`, `version`, `outcome` | Requests to a version: `answered`, `dont_know`, `refused` or `error`, as the audit line says |
| `aisolate_refusals_total` | `airlock`, `version`, `reason` | Refusals: with a 403, `role`, `client` or `tester` (at the lending entry `role`, `tester` and, at a connector, `client` come with no 403, a call answered with an empty result); a gateway's also `on_behalf_of_unlisted`, `on_behalf_of_person`, `on_behalf_of_invalid`, `invalid`, `field`, `unsupported`, `model` and `size` ([Audit, Gateway lines](audit.md#gateway-lines)); at the door or the lending entry, a call refused after admission, `tool` (a tool the version does not list, at the entry one not lent to the borrowing airlock either) or `limit` (a person past their pod's share of `platform.tools.callsPerMinute`: with several replicas each pod refuses at `max(1, ⌊figure ÷ replicas⌋)`) |
| `aisolate_door_calls_total` | `airlock`, `version`, `tool`, `outcome` | Calls the door relayed to the version's tools, one per `tool_call` line, by the version's own tool names (a closed set) and `outcome` `answered` or `error`. Counted here alone: not in `aisolate_exchanges_total`, which counts a refusal at the door as any refusal |
| `aisolate_lending_calls_total` | `airlock`, `version`, `borrower`, `tool`, `outcome` | Calls the lending entry relayed to the version's tools, one per `tool_call` line that names a borrower, by the version's own tool names and the borrowing airlock's id, `outcome` `answered` or `error`. A connector's calls count here too, under the tool's name once its tool server's list offered it, and under `tool="none"` when the call failed before, at the exchange or at the list, so every label stays of a closed set. A connector's tool named `none` shares that label with the calls that failed before the list: their lines tell them apart. Counted here alone: not in `aisolate_door_calls_total` |
| `aisolate_connector_tools_left_out_total` | `airlock`, `version`, `tool`, `reason` | A connector's pod: a tool the version lists and the lending lends that the tool server's list did not give an offer, once per such tool at each list, `reason` `unlisted` (the server does not list it for this person), `unmarked` (it lists it without `readOnlyHint: true`) or `invalid` (a name, input schema or description outside the protocol's shape, or a name it lists more than once). A tool the server lists that the version does not is counted nowhere: its name is the server's text, no label of a closed set. The pod also warns once per tool and reason, in its log, naming the tool and the reason |
| `aisolate_lending_refusals_total` | `airlock`, `version`, `borrower`, `reason` | Calls the lending entry refused, one per `refusal` line that names a borrower, `reason` `role`, `tester`, `tool` or `limit`, and at a connector `client`; counted in `aisolate_exchanges_total` and `aisolate_refusals_total` as any refusal is. A request that leaves no line (a list, the handshake, a 404, a 401, a 400, a 413, a `-32601` or `-32603`, a 503) counts in neither lending series |
| `aisolate_tool_calls_total` | `airlock`, `version`, `tool` | Tool calls the model made, a borrowed one among them, by its documents' name (`hr-contracts/read_headcount`) |
| `aisolate_borrowing_calls_total` | `airlock`, `version`, `lender`, `tool`, `outcome` | The borrowed calls an exchange made, one per tool entry of the exchange's line that names a lender, by the lending airlock's id, the documents' name of the tool and `outcome` `answered` or the entry's error word (`failed`, `not_lent`, `lender_unreachable` or `limit`). Counted in `aisolate_tool_calls_total` as well, as any call is |
| `aisolate_borrowing_unavailable_total` | `airlock`, `version`, `lender`, `tool`, `reason` | The borrowed tools an exchange did not offer, one per entry of its line's `unavailable`, by the airlock its tool's name says lends it, the name and `reason` `not_lent`, `lender_unreachable` or `failed`. Counted nowhere else: such a tool is no call. Every label is of a closed set, the version's own `spec.tools` and these words |
| `aisolate_exchange_duration_seconds` | `airlock`, `version` | Exchanges from admission to the last event, a histogram (`_bucket`) |
| `aisolate_gateway_requests_total` | `airlock`, `version`, `model`, `outcome` | Gateway pods: the requests that reached a model, counted when their answer line is written: `answered`, `upstream_error`, `cut`, `aborted` or `timeout`, as the line says. `model` is the gateway's id of the model, a closed set; the series is counted whether or not the buffer kept the line |
| `gen_ai_client_token_usage_total` | `airlock`, `version`, `gen_ai_token_type`, Spring AI's model labels | Tokens the model calls used, a gateway's included, from the counts its model's server reported (none when it reported none): `input`, `output`, `total`. A Bedrock model's `gen_ai_system` is `bedrock_converse`, in both runtimes |
| `aisolate_tool_queries_total` | `airlock`, `version`, `tool`, `outcome` | Tool server calls: `rows`, `empty`, `denied`, `invalid` or `error`; `airlock` and `version` are `none` when the call named no version the tool server serves |
| `aisolate_conversation_opens_total` | `airlock`, `version`, `result` | Airlock pods: the opens of a conversation, for an airlock that keeps conversations at a backend: `opened`, `refused` (the backend answered 401) or `unavailable` (anything else) |
| `aisolate_conversation_appends_total` | `airlock`, `version`, `result` | Airlock pods: the appends of every exchange that was answered, "I don't know" included, to its conversation, once each whatever the attempts: `stored` or `failed` |
| `aisolate_conversations_unreadable_total` | none | Backend: each stored text that did not open, in recall (a question, skipped) and in history (a title, or the question or the answer of an exchange) |
| `aisolate_conversations_keys_replaced_total` | none | Backend: memory keys replaced because they did not open ([Security, Conversations](security.md#conversations)) |

A Bedrock model's `chat` span carries `gen_ai.system` `bedrock_converse`, Spring AI's name for the Converse API, in both
runtimes, so a dashboard reads them alike; the catalog's `provider` stays
`bedrock`. The span and the log line carry no response body.

A tool call that fails other than on its arguments leaves one ERROR record in the tool server pod's log, over
several lines, in both runtimes: `tool <name> on <data source> failed: <error>`, the data source the tool's plugin
reads and the error the airlock gets (`login_refused`, `unreachable` or `failed`), with `(SQLSTATE <code>, …)` for
the database errors the failure is or wraps, then the type and the frames of each exception, the outermost first
and each cause after `Caused by: `. A failure inside the governed query is also counted `error` above. In Java, a
call without the user's token in its security context fails before the governed query and is in the log alone, and
a result that cannot be written fails after it, once the call is counted with its outcome (`rows`, `empty` or
`denied`). The SQLSTATE says which error the database raised, the frames where the call failed. The messages are
left out: they can quote a value the database refused, the statement or whatever the tool plugin's code wrote; the
database's own log has the database's text. A JVM error in Java (out of memory, an internal error) is not the
call's failure: AIsolate writes no line for it, Reactor logs it at WARN and the servlet container at ERROR, both
with its message and its trace, and the airlock gets HTTP 500 without the message. In Python, an exit or a
cancellation is not caught either.

A gateway's refusal counts in `aisolate_refusals_total` and `aisolate_exchanges_total` (`refused`) as an airlock's
does, and its answered requests in `aisolate_gateway_requests_total` alone. The airlock pod counts from its audit
lines, so the metrics and the trail agree; the two conversation series are the
exception, counted where the pod calls the backend. Every label comes from a
closed set: the names the documents give, the tools a version lists, the outcomes and reasons above. Spring AI's
tool series (`spring_ai_tool_seconds`) name a tool the model invents `unknown`. No
e-mail, question or answer is ever a label. The trace's own observations (`aisolate.trace.*`) make no meters.

A conversation leaves no span of its own, and the pod logs seven lines about it. No line, series or span of a
conversation carries a question, a conversation id, a ticket or a token:

| Level | Line | When |
|---|---|---|
| INFO | `conversation_opened airlock=<space>/<airlock> questions=<n>` | A conversation was opened at the backend, with the count of questions recalled |
| WARN | `conversation not opened for <space>/<airlock>: <the status, or the exception's class>` | The open failed: the exchange went on with an empty conversation |
| WARN | `conversation exchange not stored for <space>/<airlock>: <the status, or the exception's class>` | An append was given up after its attempts |
| WARN | `conversation exchange not recorded for <space>/<airlock>: <the exception's class>` | The recording itself raised, which is a fault |
| WARN | `conversation answer not kept for <space>/<airlock>: <the exception's class>` | The answer document could not be written: the question is appended with no answer |
| WARN | `conversation history not served for <space>/<airlock>: <the backend's status, or the exception's class>` | A history request was answered 503: the backend gave no usable answer within the ten seconds, one attempt |
| ERROR | `exchange failed for <space>/<airlock>: <the exception's class>` | The conversation the pod opened broke its contract, a fault of AIsolate's own: the exchange ended with the error that any failure ends with, its audit line written where the exchange had begun |

The backend logs, at INFO, `conversation retention: removed <n> conversations and <m> exchanges` when a run removed
any, and `conversation retention: the reset removed <n> conversations and <m> exchanges` after `DELETE /v1/spaces`;
at WARN, `memory key <key id> did not open (<reason>): replaced` for each memory key it replaced, and `memory key
<key id> did not open (<reason>): left for its person's next question` for each history request that met one and
replaced nothing, each the key's id and never the person, `conversation of <space>/<airlock> not served: the users' identity provider is unavailable
(<the cause's class>)`, for the open and for a history request alike, and `conversation of <space>/<airlock> not served: the key service is unavailable (<the
exception's class>)`.

The chart's `examples/grafana-dashboard.json` is an optional Grafana 11 dashboard over Prometheus: exchanges per
minute and tokens by airlock, refusals by reason, tool calls by tool and the p95 exchange duration, each by space
and airlock, with a Space and an Airlock picker. The series name the airlock and its version, not the space: copy
the pod label `aisolate.dev/space` onto a `space` label when you scrape (Prometheus:
`source_labels: [__meta_kubernetes_pod_label_aisolate_dev_space]`, `target_label: space`). Without it the panels
still show every airlock, unsplit by space.
Import it and
pick the Prometheus data source; any other tool that queries Prometheus can draw the same series.
