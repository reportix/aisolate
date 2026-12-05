import decimal
import json
from pathlib import Path

import pytest
from aisolate_runtime import config


def conformance_dir() -> Path:
    for parent in Path(__file__).resolve().parents:
        if (parent / "conformance" / "cases").is_dir():
            return parent / "conformance" / "cases"
    raise RuntimeError("no conformance/cases above this test")


def read_case(*parts: str):
    text = conformance_dir().joinpath(*parts).read_text(encoding="utf-8")
    return json.loads(text, parse_float=decimal.Decimal)


@pytest.fixture
def borrowing(tmp_path):
    """The documents of ``documents/borrowed-tools.json``, loaded, where ``hr``'s ``v1`` lists a tool of its own code
    and one hr-contracts lends it, ``tools: [read_records, hr-contracts/read_headcount]``, and ``hr`` names
    ``agents`` among its tool callers."""
    cases = read_case("documents", "borrowed-tools.json")
    for name, text in cases["base"].items():
        if name == cases["version"]:
            text += ("  tools: [read_records, hr-contracts/read_headcount]\n"
                     "  jar:\n    digest: sha256:9f2c\n    tools: [read_records]\n")
        elif name == "Airlock-hr.yaml":
            text += "    toolCallers:\n    - agents\n"
        (tmp_path / name).write_text(text, encoding="utf-8")
    return config.load(tmp_path, None)


from opentelemetry import trace  # noqa: E402
from opentelemetry.sdk.trace import TracerProvider  # noqa: E402
from opentelemetry.sdk.trace.export import SimpleSpanProcessor  # noqa: E402
from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter  # noqa: E402

SPANS = InMemorySpanExporter()
_provider = TracerProvider()
_provider.add_span_processor(SimpleSpanProcessor(SPANS))
trace.set_tracer_provider(_provider)

# After the tracer provider is set: support imports the pod, whose tracer is taken at import
from support import INGEST_TOKEN, ConversationBackend  # noqa: E402


@pytest.fixture
def conversation_backend():
    """The backend's conversation calls, for the memory lab's pods (support.lab)."""
    stub = ConversationBackend(INGEST_TOKEN)
    yield stub
    stub.stop()


@pytest.fixture
def ingest_token_file(tmp_path):
    """The memory lab's ingest token, as the pod reads it from its file."""
    written = tmp_path / "ingest-token"
    written.write_text(INGEST_TOKEN + "\n", encoding="utf-8")
    return str(written)
