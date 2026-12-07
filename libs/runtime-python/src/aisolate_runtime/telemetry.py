"""Spans, metrics and the management app on 9464 (docs/observability.md); a failure as a pod's spans and log show it."""

from __future__ import annotations

import os
import uuid
from collections.abc import Callable, Iterator, Sequence
from contextlib import contextmanager
from pathlib import Path

import httpx2
from opentelemetry import trace
from opentelemetry.context import Context
from opentelemetry.exporter.otlp.proto.common.trace_encoder import encode_spans
from opentelemetry.sdk.resources import Resource
from opentelemetry.sdk.trace import ReadableSpan, TracerProvider
from opentelemetry.sdk.trace.export import BatchSpanProcessor, SpanExporter, SpanExportResult
from opentelemetry.sdk.trace.sampling import ALWAYS_ON
from opentelemetry.trace import Span, SpanKind, Status, StatusCode, Tracer
from prometheus_client import CONTENT_TYPE_LATEST, REGISTRY, disable_created_metrics, generate_latest
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import JSONResponse, Response
from starlette.routing import Route

# Micrometer exports no *_created series; the dashboards read the same names from both runtimes.
disable_created_metrics()


def otlp_traces_url(endpoint: str | None) -> str | None:
    """``MANAGEMENT_OTLP_TRACING_ENDPOINT`` as the base URL: trailing ``/`` stripped, ``/v1/traces``
    appended unless already there; None when blank."""
    if endpoint is None or not endpoint.strip():
        return None
    base = endpoint.strip().rstrip("/")
    return base if base.endswith("/v1/traces") else base + "/v1/traces"


class OtlpHttpExporter(SpanExporter):
    """OTLP/HTTP protobuf over httpx2: the gRPC exporter would need port 4317, the HTTP one requests."""

    def __init__(self, url: str) -> None:
        self.url = url
        self.client = httpx2.Client(timeout=httpx2.Timeout(10.0, connect=5.0))

    def export(self, spans: Sequence[ReadableSpan]) -> SpanExportResult:
        try:
            response = self.client.post(
                self.url,
                content=encode_spans(spans).SerializeToString(),
                headers={"Content-Type": "application/x-protobuf"},
            )
        except Exception:
            return SpanExportResult.FAILURE
        return SpanExportResult.SUCCESS if response.status_code < 300 else SpanExportResult.FAILURE

    def shutdown(self) -> None:
        self.client.close()


def resource(service_name: str) -> Resource:
    """The pod's resource, naming a fresh random instance: the backend counts a process as one pod's only when it
    names ``service.instance.id``, and attributes given to ``create()`` are merged after the environment's, so
    ``OTEL_RESOURCE_ATTRIBUTES`` or the detector list cannot replace the id. Only a forked child's own detector
    replaces it, with another random uuid4."""
    return Resource.create({"service.name": service_name, "service.instance.id": str(uuid.uuid4())})


def setup(service_name: str) -> Tracer:
    """A tracer provider (sampling 1.0) exporting OTLP/HTTP protobuf in batches to the endpoint above
    with httpx2; without one, spans still get trace ids and go nowhere. Inbound trace headers are the
    caller's business: the apps start a new trace per request."""
    provider = TracerProvider(resource=resource(service_name), sampler=ALWAYS_ON)
    url = otlp_traces_url(os.environ.get("MANAGEMENT_OTLP_TRACING_ENDPOINT"))
    if url is not None:
        provider.add_span_processor(BatchSpanProcessor(OtlpHttpExporter(url)))
    trace.set_tracer_provider(provider)
    return trace.get_tracer(service_name)


def management_app(ready: Callable[[], bool]) -> Starlette:
    """``/actuator/health/liveness`` (always UP while serving), ``/actuator/health/readiness`` and
    ``/actuator/health`` (``ready()``): 200 ``{"status":"UP"}`` / 503 ``{"status":"DOWN"}``;
    ``/actuator/prometheus`` (the default registry, text format). Nothing else; no token."""

    def status(up: bool) -> Response:
        return JSONResponse({"status": "UP" if up else "DOWN"}, status_code=200 if up else 503)

    async def liveness(_: Request) -> Response:
        return status(True)

    async def readiness(_: Request) -> Response:
        return status(ready())

    async def prometheus(_: Request) -> Response:
        return Response(generate_latest(REGISTRY), media_type=CONTENT_TYPE_LATEST)

    return Starlette(routes=[
        Route("/actuator/health/liveness", liveness),
        Route("/actuator/health/readiness", readiness),
        Route("/actuator/health", readiness),
        Route("/actuator/prometheus", prometheus),
    ])


def without_messages(failure: BaseException) -> str:
    """A failure as a pod's log shows it (Java: ``AgentLoopService.withoutMessages`` in the airlock, ``FailureTrace``
    in the tool server): the type of the exception and of each cause, each with its frames, where it was raised first as
    the Java pods print them, and no message. A message can quote what the failing code was handling: the question or
    the answer in the airlock pod; a value the database refused, or whatever a plugin's code wrote, in the tool server
    pod. A pod's stdout is the SIEM's too, whether or not the pod seals."""
    lines: list[str] = []
    printed: set[int] = set()  # a chain that loops back on itself is printed once round
    current: BaseException | None = failure
    while current is not None and id(current) not in printed:
        printed.add(id(current))
        kind = type(current)
        named = kind.__qualname__ if kind.__module__ == "builtins" else f"{kind.__module__}.{kind.__qualname__}"
        lines.append(("Caused by: " if current is not failure else "") + named)
        frames = []
        tb = current.__traceback__
        while tb is not None:
            code = tb.tb_frame.f_code
            frames.append(f"\tat {tb.tb_frame.f_globals.get('__name__', '?')}.{code.co_qualname}"
                          f"({Path(code.co_filename).name}:{tb.tb_lineno})")
            tb = tb.tb_next
        lines.extend(reversed(frames))
        current = current.__cause__ or (None if current.__suppress_context__ else current.__context__)
    return "\n".join(lines)


def failed(span: Span, error: BaseException) -> None:
    """A failed span (Java: ``TracingConfig``): status ERROR and ``error.type``, never an exception's message or
    event, since a message may quote a row, a prompt, a token or a value the database refused, and a span leaves the
    pod."""
    span.set_status(Status(StatusCode.ERROR))
    span.set_attribute("error.type", type(error).__name__)


@contextmanager
def span(tracer: Tracer, name: str, context: Context | None = None,
         kind: SpanKind = SpanKind.INTERNAL) -> Iterator[Span]:
    """A span current while the block runs that records a failure by :func:`failed` alone: the SDK's own recording
    would add the message and the traceback."""
    with tracer.start_as_current_span(name, context=context, kind=kind, record_exception=False,
                                      set_status_on_exception=False) as current:
        try:
            yield current
        except BaseException as error:
            failed(current, error)
            raise
