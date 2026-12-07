# Separate processes on the trace page: design

- **Date:** 2026-12-07
- **Status:** designed on 2026-12-07; this document awaits review with its plan; not yet built
- **Related:** [Lending tools](2026-12-05-lending-tools-design.md), whose plan P gave the trace page its rule for a
  joined trace; [Observability, A borrowing exchange](../../observability.md#a-borrowing-exchange);
  [Security, The trace page of a joined trace](../../security.md#the-trace-page-of-a-joined-trace) and its residual
  risk

## 1. Problem

The trace page shows each caller the spans of the spaces it reads (`SpanSpaces`, in the backend). A span that carries
no `aisolate.space` is placed by the tagged spans of its own process that first meet it from below, else by its
parent. "Its own process" is the trace store's: Jaeger gives each span of a trace a process, and gives one process to
every span whose resource is the same.

- **The Python pods name their instance.** The OpenTelemetry Python SDK adds `service.instance.id`, a random UUID made
  once per process, to every resource, so each Python pod is a process of its own. The recorded traces
  `jaeger-trace.json` and `jaeger-trace-joined.json` show it.
- **The Java pods do not.** These are `apps/airlock`, which runs every Java version's airlock pod and every gateway pod,
  and `apps/tool-server`. Spring Boot builds their resource from `service.name` and the SDK's `telemetry.sdk.*` alone.
  So every Java airlock pod of a trace shares one process, a borrowing pod and its lending pod in another space
  included, and every Java tool server shares another.

The rule then rests on two things alone: a walk down stops at the first tagged span, and span ids are not known outside
their pod. Four places say so: `TraceTree.Span`'s javadoc, `SpanSpacesTest`, `docs/observability.md` and the residual
risk in `docs/security.md`.

Two things follow from that.

- **A latent misplacement.** No honest Java trace is misplaced today. The borrowing pod calls the lending entry with a
  plain `java.net.http.HttpClient`, which makes no span, so nothing untagged lies between the two pods. An observed
  client span there would be walked into the lending pod's spans and placed in the lending space.
- **A forger's way in.** Any pod can send spans to the collector, with any resource. One that copies the Java resource
  (a service name and an SDK version, both public) puts its spans into the process of every Java airlock pod of a trace
  whose id it holds. A span it tags with its own space, put under one of that pod's untagged spans, takes that span
  and the untagged ones above it into its space. It needs the span's id, which is the one thing the rule rests on.

## 2. Goals and non-goals

**Goals**

- Every pod that exports spans names an instance of its own, random and made once per process. The trace store then
  keeps each pod's spans in a process of their own.
- The trace page treats a process as one pod's only when that process names its instance. A process that names none
  places none of its untagged spans: they fail closed. That covers a pod started before this release, and a forger.
- The code's comments, the tests and the pages say what the rule rests on.

**Non-goals**

- What a span carries. No attribute is added to or removed from any span.
- Which traces a caller may open. That stays the audit's rule.
- Scoping the trace store itself. The organisation's Jaeger shows every span to whoever it lets in.

## 3. Decisions

| # | Decision | Chosen |
|---|---|---|
| 1 | What names a pod's process | `service.instance.id`: a random UUID, made once per process at its start (`UUID.randomUUID()` in Java, which draws on a `SecureRandom`; `uuid.uuid4()` in Python) |
| 2 | The pod's name instead | No. Other pods' code can learn a pod's name, through the Kubernetes API, the metrics' `pod` label or the logs. A random id leaves the pod only for the collector and the trace store |
| 3 | Where the Java pods set it | One `SdkTracerProviderBuilderCustomizer` bean in `libs/identity`'s `TracingConfig`, which both Java apps import. Boot applies it after the resource it builds, so neither `OTEL_RESOURCE_ATTRIBUTES` nor `management.opentelemetry.resource-attributes` can set it |
| 4 | The Python pods | `telemetry.setup` sets it itself, after the SDK's detectors, so the environment cannot set it and it no longer rests on the SDK's default detector |
| 5 | The backend's rule | The same three steps. A process counts only when it names its instance; a span whose process names none is treated as a span of no process is today, and fails closed |
| 6 | The whole process instead of the walk down | Considered and not taken (section 5.2) |
| 7 | Where the backend decides | `JaegerClient` reads each process's `service.instance.id` into `TraceTree.Span`, and `SpanSpaces` decides. The id never reaches the page |

## 4. The pods

### 4.1 Java

`TracingConfig` gains one bean, which makes the id once per application context. In a pod that is once per process.

```java
@Bean
SdkTracerProviderBuilderCustomizer instanceOfThisProcess() {
  Resource instance = Resource.create(Attributes.of(INSTANCE, UUID.randomUUID().toString()));
  return builder -> builder.addResource(instance);
}
```

`INSTANCE` is `AttributeKey.stringKey("service.instance.id")`. The incubating semantic-conventions module that names
it would be a new dependency for one string. Boot's `OpenTelemetryTracingAutoConfiguration` sets its resource on the
tracer provider's builder first, then applies the customizers in order. That resource holds `service.name` from
`spring.application.name`, `OTEL_RESOURCE_ATTRIBUTES` and the `management.opentelemetry.resource-attributes`
properties. `addResource` merges, and the resource added later wins a key both hold.

**Every Java app that exports spans** is covered by this one bean. Checked:

- `apps/airlock` and `apps/tool-server` import `TracingConfig`. They are the only modules that depend on Micrometer
  Tracing or an OTLP exporter.
- `libs/identity` holds `TracingConfig` itself, with the tracing modules as `compileOnly`.
- The backend reads traces and sends none. The controller and the CLI have no tracing dependency. The chat and the
  AIsolate UI have no OpenTelemetry package.

The OpenTelemetry SDK is already on `libs/identity`'s compile classpath, so the bean adds no dependency.

### 4.2 Python

`telemetry.setup` builds its resource as
`Resource.create({"service.name": service_name, "service.instance.id": str(uuid.uuid4())})`.

The SDK's `ServiceInstanceIdResourceDetector` already makes such an id. But the environment can replace it, through
`OTEL_RESOURCE_ATTRIBUTES` (the detector `otel`, merged last), or drop it, through
`OTEL_EXPERIMENTAL_RESOURCE_DETECTORS`. Attributes given to `create()` are merged after both. After a fork the SDK
replaces the id with a new random one: the detector is process-dependent. That keeps it random and per process.

The controller renders none of those variables today. This decision makes the property hold by AIsolate's code in both
runtimes, rather than by a default of one SDK version.

### 4.3 What pins it

- **`TracingConfigTest`** (in `apps/airlock`, where the existing test of `TracingConfig` lives). It starts Boot's
  OpenTelemetry auto-configuration with `TracingConfig` and an in-memory exporter, twice. Each start's exported span
  names a UUID, and the two differ. With `management.opentelemetry.resource-attributes.service.instance.id=fixed` set,
  the span still names a random UUID.
- **The real application contexts.** An airlock integration test and a tool server integration test that already
  export spans to an `InMemorySpanExporter` (for example `LendingEntryIntegrationTest` and
  `GovernedToolsIntegrationTest`). Every span of a request names the same instance, and it is a UUID.
- **Python**, in `libs/runtime-python/tests/test_runtime.py`: the provider `setup` installs names a UUID v4. With
  `OTEL_RESOURCE_ATTRIBUTES=service.instance.id=fixed` it still names one.

## 5. The backend's rule

### 5.1 What changes

A span's space is the first of:

1. its own `aisolate.space`;
2. else, **when its process names its instance**, the space of the tagged spans of that process that first meet it
   from below, walking down through its untagged children of that process, when they agree;
3. else, **when its process names its instance**, its parent's space, resolved from the roots down;
4. else none: it is shown only to a caller who reads every space present in the trace.

Only the words in bold are new. Today's rule reads "of a process" in their place, and sends a span the store gives no
process to step 4. A process that names no instance now counts as none. It may be one pod or several that the store
merged, and nothing in it says which.

The code:

- `TraceTree.Span` gains `instance`: its process's `service.instance.id` when that is a non-blank string, else null.
- `JaegerClient` reads it from `processes[<processID>].tags`. A forged process may give any value or type: one that is
  not a string, or is blank, names nothing.
- `SpanSpaces` takes a span's pod to be its process when its instance is set, and null otherwise. It reads the pod in
  the three places where it reads the process today: `own`'s check for a process, the start of a walk, and the
  same-process test of each step down.
- `TraceTree.Step` is unchanged. Neither the process nor the instance reaches the page.

### 5.2 Why the walk down stays

With every pod in a process of its own, a simpler rule suggests itself: an untagged span takes the space its process's
tagged spans agree on. It places honest spans as well as the walk does, and in one case better. It is weaker against a
forger.

- **The whole process.** A forger that learns a process's instance id can join that process. In an airlock pod's
  process its tag disagrees with the pod's own tags, so the pod's untagged spans fail closed. But a tool server's
  process tags nothing. There, the forger's one tagged span would take every span of the process into its space,
  without the id of any of them.
- **The walk down, with the instance gate.** The forger needs the process's instance id and the id of a span to put
  its tagged span under. Neither leaves the pod except to the collector and the trace store.

So the walk keeps both conditions. Its cost is the one case the whole process places better. A lending pod's HTTP span
can have no tagged span under it: a request the entry refuses before it opens its `lending` span (no stated version, a
malformed JSON-RPC body, a token Spring Security refuses), on a proven borrower's trace. Such a span is placed by its
parent, the borrowing pod's span. So the borrowing team sees the lending entry's answer to its own request (the route,
the status, the time) and the lending team does not see it. That is today's behaviour, and this part leaves it as it
is. The whole process would place that span in the lending space only when the same pod has a tagged span elsewhere in
the trace. With several replicas the list and the call can reach different pods.

### 5.3 Fail closed for a process without an instance

After this release no honest pod exports spans without an instance.

- **An upgrade restarts every Java pod.** The controller renders each version's airlock and tool server Deployments
  with the images the chart pins by digest (`ControllerProperties.Images`). This release's airlock and tool server
  images are new, so every such Deployment's pod template changes, and its pods restart once (`Recreate`). Gateway
  pods run the airlock image and restart too.
- **What stays without an instance:**
  - traces the store recorded before the upgrade, for as long as it keeps them;
  - on an install that runs images by tag (`allowTags`: a cluster that builds its own images) and keeps the tag, the
    pods until they next restart;
  - pods of an older release, should an install run one.
- **What a caller then sees.** A trace of one space is shown as before: a span nothing places goes to a reader of every
  space present, and a reader of that one space reads them all. Every trace of an airlock that borrows nothing is such
  a trace. In a joined trace, each reader of one space sees its tagged spans and what they place. The HTTP spans and
  Spring AI's untagged spans of a Java pod without an instance, and its Java tool server's spans, are shown only to a
  reader of both spaces.
- **Order of upgrade.** The backend and the pods may be upgraded in either order. A new backend with older Java pods
  fails closed as above. An older backend with new pods walks within separate processes.

## 6. What the rule rests on afterwards

- **Taking an untagged span of a pod into another space** needs two things. One is spans in that pod's process: its
  instance id, a random UUID that leaves the pod only for the collector and the trace store. The other is a tagged
  span under the span: its id. Code in a pod knows its own pod's instance and span ids, so it can misplace only its own
  pod's spans.
- **The trace store itself** shows every span, with those ids, to whoever the organisation lets read it. AIsolate scopes
  only its own trace page. That is not new, and the residual risk says it.
- **The trace id.** A holder of a lending's secret already chooses the trace id of the lending airlock's line. That is
  its own residual risk, unchanged.

The residual risk in `docs/security.md` changes accordingly: the rule now rests on separate processes, a process
counting only when it names its instance, and on span ids as well.

## 7. Testing

| Promise | Test |
|---|---|
| Every Java pod's spans name a random instance of its own, which no setting replaces | `TracingConfigTest`; one airlock and one tool server integration test |
| So do the Python pods' | `test_runtime.py` |
| A joined trace of Java pods in separate processes shows each team its own spans | `SpanSpacesTest`, the Java shape (the list under `borrowed tools`, the call under the tool span); `TraceIntegrationTest` with `jaeger-trace-joined-java.json` |
| A process that names no instance places none of its untagged spans | `SpanSpacesTest`, a row in the table of what nothing places; `TraceIntegrationTest` with `jaeger-trace-joined-java-before.json`, the same trace as pods before this release record it |
| A trace of one space is shown whole to its readers | `SpanSpacesTest`'s test of one space, with a process that names no instance |
| The instance id never reaches the page | `TraceIntegrationTest`: no step's attributes hold it; `JaegerClientTest` reads it, and reads a blank or non-string value as none |

Every existing test that builds a `TraceTree.Span` with a process gives that process an instance, so it keeps its
meaning.

`jaeger-trace-joined-java.json` is written to the Java pods' span names and resource:

- the `aisolate-airlock` and `tool-server` services;
- `telemetry.sdk.language` `java`, and the SDK version of the lock files;
- the borrowing pod's HTTP span and Spring AI's untagged `execute_tool` above the borrowed `tool` span;
- the lending pod's two `http post /lending/mcp` spans, one under `borrowed tools` for the list and one under the tool
  span for the call;
- the tool server's spans under the lending pod's `tool` span.

Its twin `jaeger-trace-joined-java-before.json` holds the same spans with no `service.instance.id`, as Jaeger answers
them: one process for both airlock pods, one for the tool server.

A check on a real trace, on a kind cluster with Jaeger, is optional. Real Jaeger answers already show its process
grouping: the Python fixtures are recorded traces with an instance per pod. The plan asks at approval.

## 8. Documentation to update

- The javadoc of `TraceTree.Span` and of `SpanSpaces`, and the comments of `SpanSpacesTest`.
- `docs/observability.md`:
  - **Traces**: each pod names its instance.
  - The trace page's rule (about :118-123).
  - The paragraph that says what it rests on (about :132-134).
- `docs/security.md`:
  - **The trace page of a joined trace** (about :1158-1167).
  - The residual risk (about :1186-1189).
- `docs/api.md`: the rule (about :1460-1464).
- The release notes `docs/releases/0.1.56.md`, with an Upgrading line that says what section 5.3 says.

## 9. Not in this design

- Placing a lending pod's HTTP span of a refused request in the lending space (section 5.2).
- Changing which attributes the store's processes carry beyond `service.instance.id`, such as `k8s.pod.name`. An
  organisation's collector may add them; the rule needs none of them.

## 10. Implementation plan

One plan: `docs/superpowers/plans/2026-12-07-trace-process-separation.md`.
