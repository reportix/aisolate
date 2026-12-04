"""The spans of one exchange (``ExchangeTracing``): names and attributes as docs/observability.md.

A failed span gets status ERROR and ``error.type``, never an exception's message or event: a message may
quote a row, a prompt or a token.
"""

from contextlib import contextmanager

from aisolate_runtime import telemetry
from aisolate_runtime.telemetry import failed  # noqa: F401 - the exchange's span is failed from app.py
from opentelemetry import context, trace
from opentelemetry.trace.propagation.tracecontext import TraceContextTextMapPropagator

SPACE, AIRLOCK, VERSION, REVISION = "aisolate.space", "aisolate.airlock", "aisolate.version", "aisolate.revision"
PRE_LLM, POST_LLM = "pre_llm", "post_llm"

tracer = trace.get_tracer("aisolate.airlock")


def describe(airlock) -> dict:
    return {SPACE: airlock.space, AIRLOCK: airlock.id, VERSION: airlock.version, REVISION: airlock.revision}


def tag(span, key: str, value) -> None:
    """``ExchangeTracing.tag``: the value as its text, as Micrometer exports every tag; nothing for None."""
    if value is not None:
        span.set_attribute(key, str(value).lower() if isinstance(value, bool) else str(value))


@contextmanager
def span(name: str, attributes: dict | None = None, root: bool = False):
    """A span current while the block runs; ``root`` starts a trace of its own whatever is current."""
    parent = context.Context() if root else None
    with telemetry.span(tracer, name, context=parent) as current:
        for key, value in (attributes or {}).items():
            tag(current, key, value)
        yield current


def trace_id(span=None) -> str | None:
    """The current trace as 32 lower-case hex; None when nothing traces."""
    ctx = (span or trace.get_current_span()).get_span_context()
    return format(ctx.trace_id, "032x") if ctx.is_valid else None


def trace_headers() -> dict[str, str]:
    """``traceparent`` (and ``tracestate``) of the current span, for the tool server."""
    headers: dict[str, str] = {}
    TraceContextTextMapPropagator().inject(headers)
    return headers
