"""The models: Ollama's ``/api/chat`` (non-streaming, tools, ``format``) and ``/api/embed``, with the options
the Java airlock gives Spring AI's Ollama client, an OpenAI-compatible server's ``/chat/completions`` and
``/embeddings``, or Amazon Bedrock's Converse, signed by hand; one client per catalog entry. No retries: a model that
fails is an error event."""

from __future__ import annotations

import json
from collections.abc import Mapping
from dataclasses import dataclass, field
from datetime import UTC, datetime

import httpx2
from aisolate import LlmError
from aisolate_runtime import bedrock
from prometheus_client import Counter

from aisolate_airlock import converse, jsonw, sigv4, tracing

# Every body as Jackson's UTF-8 generator writes it (jsonw.utf8_body), as Spring AI sends the Java airlock's: a lone
# surrogate in what was asked is its escape, where httpx's own encoder would raise.
_JSON = {"Content-Type": "application/json"}

TOKENS = Counter("gen_ai_client_token_usage", "Measures number of input and output tokens used",
                 ["airlock", "version", "gen_ai_operation_name", "gen_ai_request_model", "gen_ai_system", "gen_ai_token_type"])


def _count(airlock: str, version: str, operation: str, model: str, system: str,
           counts: tuple[tuple[str, int | None], ...]) -> None:
    """Spring AI's ``ModelUsageMetricsGenerator``: one increment per token type the provider reported."""
    for kind, n in counts:
        if n is not None:
            TOKENS.labels(airlock=airlock, version=version, gen_ai_token_type=kind,
                          gen_ai_operation_name=operation, gen_ai_system=system, gen_ai_request_model=model).inc(n)


class ModelUnavailable(Exception):
    """The model server refused, timed out or could not be reached; decided by type, never message."""


@dataclass
class Reply:
    text: str
    tool_calls: list[dict] = field(default_factory=list)
    input_tokens: int | None = None
    output_tokens: int | None = None


PROVIDERS = ("ollama", "openai", "bedrock")


def _functions(tools: list[dict]) -> list[dict]:
    return [{"type": "function", "function": {"name": t["name"], "description": t["description"],
                                              "parameters": json.loads(t["input_schema"])}} for t in tools]


class _Model:
    """One model of the catalog: ``{id, provider, url, model}``, no type; it chats or embeds as far as its model can."""

    provider: str

    @property
    def system(self) -> str:
        """``gen_ai.system`` on its spans and token meter: its provider, unless Spring AI names it otherwise."""
        return self.provider

    def __init__(self, id: str, url: str, model: str, read_timeout: float = 90.0, transport=None,
                 sync_transport=None):
        self.id = id
        self.url = url.rstrip("/")
        self.model = model
        self.timeout = httpx2.Timeout(read_timeout, connect=5.0)
        self._transport = transport
        self._sync_transport = sync_transport

    def _span(self) -> dict:
        return {"gen_ai.operation.name": "chat", "gen_ai.system": self.system, "gen_ai.request.model": self.model,
                "aisolate.llm": self.id}

    def _cannot_chat(self) -> LlmError:
        return LlmError(f"{self.model} (model {self.id}) cannot chat: "
                        "name a chat model such as granite in aisolate.llm(...)")

    def _cannot_embed(self) -> LlmError:
        return LlmError(f"{self.model} (model {self.id}) cannot embed: "
                        "name an embedding model such as nomic in aisolate.llm(...)")


class Ollama(_Model):
    provider = "ollama"

    def _chat_body(self, messages: list[dict]) -> dict:
        return {"model": self.model, "messages": messages, "stream": False,
                "options": {"temperature": 0.1}, "keep_alive": "-1m", "think": False}

    def _used(self, span, airlock: str, version: str, answer: dict) -> tuple[int | None, int | None]:
        input_tokens, output_tokens = answer.get("prompt_eval_count"), answer.get("eval_count")
        tracing.tag(span, "gen_ai.usage.input_tokens", input_tokens)
        tracing.tag(span, "gen_ai.usage.output_tokens", output_tokens)
        if input_tokens is not None or output_tokens is not None:
            i, o = input_tokens or 0, output_tokens or 0
            _count(airlock, version, "chat", self.model, self.system, (("input", i), ("output", o), ("total", i + o)))
        return input_tokens, output_tokens

    async def chat(self, messages: list[dict], tools: list[dict] | None = None, schema: str | None = None,
                   airlock: str = "none", version: str = "none") -> Reply:
        """The agent loop's turn; any failure is ModelUnavailable."""
        body = self._chat_body(messages)
        if tools:
            body["tools"] = _functions(tools)
        if schema:
            body["format"] = json.loads(schema)
        with tracing.span(f"chat {self.model}", self._span()) as span:
            try:
                async with httpx2.AsyncClient(timeout=self.timeout, transport=self._transport) as http:
                    with tracing.span("http post"):
                        response = await http.post(f"{self.url}/api/chat", content=jsonw.utf8_body(body), headers=_JSON)
                response.raise_for_status()
                answer = response.json()
                message = answer["message"]
            except (httpx2.HTTPError, ValueError, KeyError, TypeError) as e:
                raise ModelUnavailable(type(e).__name__) from None
            reply = Reply(message.get("content") or "", message.get("tool_calls") or [])
            reply.input_tokens, reply.output_tokens = self._used(span, airlock, version, answer)
            return reply

    def ask(self, prompt: str, airlock: str = "none", version: str = "none") -> str:
        """A handler's ``llm(id).chat``: synchronous, handlers run on worker threads."""
        with tracing.span(f"chat {self.model}", self._span()) as span:
            with httpx2.Client(timeout=self.timeout, transport=self._sync_transport) as http, tracing.span("http post"):
                response = http.post(f"{self.url}/api/chat", headers=_JSON,
                                     content=jsonw.utf8_body(self._chat_body([{"role": "user", "content": prompt}])))
            if response.status_code == 400 and "does not support chat" in response.text:
                raise self._cannot_chat()
            response.raise_for_status()
            answer = response.json()
            self._used(span, airlock, version, answer)
            return answer["message"]["content"]

    def embed(self, input: str | list[str], airlock: str = "none", version: str = "none"):
        """A vector for a text, one per text for a list; synchronous, handlers run on worker threads."""
        with tracing.span("embedding", {"gen_ai.request.model": self.model, "aisolate.llm": self.id}) as span:
            with httpx2.Client(timeout=self.timeout, transport=self._sync_transport) as http, tracing.span("http post"):
                response = http.post(f"{self.url}/api/embed", headers=_JSON,
                                     content=jsonw.utf8_body({"model": self.model, "input": input}))
            if response.status_code == 501:  # Ollama's answer for a model that cannot embed
                raise self._cannot_embed()
            response.raise_for_status()
            answer = response.json()
            tracing.tag(span, "gen_ai.usage.input_tokens", answer.get("prompt_eval_count"))
            # Spring AI's Ollama embedding reports DefaultUsage(prompt_eval_count or 0, 0).
            used = answer.get("prompt_eval_count") or 0
            _count(airlock, version, "embedding", self.model, self.system, (("input", used), ("output", 0), ("total", used)))
            vectors = [[float(x) for x in vector] for vector in answer["embeddings"]]
            return vectors[0] if isinstance(input, str) else vectors


def _arguments_text(arguments) -> str:
    return arguments if isinstance(arguments, str) else json.dumps({} if arguments is None else arguments)


def _openai_messages(messages: list[dict]) -> list[dict]:
    """The exchange's conversation, Ollama-shaped, as OpenAI's: each tool result answers its call by id, in the
    order the assistant asked them."""
    out: list[dict] = []
    pending: list[str] = []
    for m in messages:
        if m.get("tool_calls"):
            calls = [{"id": c.get("id") or f"call_{len(out)}_{i}", "type": "function",
                      "function": {"name": (c.get("function") or {}).get("name") or "",
                                   "arguments": _arguments_text((c.get("function") or {}).get("arguments"))}}
                     for i, c in enumerate(m["tool_calls"])]
            pending = [c["id"] for c in calls]
            out.append({"role": "assistant", "content": m.get("content") or "", "tool_calls": calls})
        elif m.get("role") == "tool":
            out.append({"role": "tool", "tool_call_id": pending.pop(0) if pending else "", "content": m["content"]})
        else:
            out.append({"role": m["role"], "content": m["content"]})
    return out


class OpenAi(_Model):
    """An OpenAI-compatible server (OpenAI, Gemini's OpenAI endpoint, Ollama's ``/v1``): ``url`` is its base URL
    with the version, ``/v1``; its API key, when it has one, the bearer of every request."""

    provider = "openai"

    def __init__(self, id: str, url: str, model: str, read_timeout: float = 90.0, transport=None,
                 sync_transport=None, api_key: str | None = None):
        super().__init__(id, url, model, read_timeout, transport, sync_transport)
        self._headers = {"Authorization": f"Bearer {api_key}"} if (api_key or "").strip() else {}

    def _body(self, messages: list[dict]) -> dict:
        # No temperature: GPT-5/o-series accept only the default (Azure 400s otherwise); grounding checks, not sampling, make answers reliable.
        return {"model": self.model, "messages": messages}

    def _key_refused(self, response) -> None:
        # The body may quote the key, masked or not: neither reaches the message.
        if response.status_code == 401:
            raise LlmError(f"{self.model} (model {self.id}): the API key was refused; "
                           "set it again on the model in AIsolate")

    def _used(self, span, airlock: str, version: str, answer: dict) -> tuple[int | None, int | None]:
        usage = answer.get("usage") or {}
        input_tokens, output_tokens = usage.get("prompt_tokens"), usage.get("completion_tokens")
        tracing.tag(span, "gen_ai.usage.input_tokens", input_tokens)
        tracing.tag(span, "gen_ai.usage.output_tokens", output_tokens)
        if input_tokens is not None or output_tokens is not None:
            i, o = input_tokens or 0, output_tokens or 0
            total = usage.get("total_tokens")
            _count(airlock, version, "chat", self.model, self.system,
                   (("input", i), ("output", o), ("total", i + o if total is None else total)))
        return input_tokens, output_tokens

    async def chat(self, messages: list[dict], tools: list[dict] | None = None, schema: str | None = None,
                   airlock: str = "none", version: str = "none") -> Reply:
        """The agent loop's turn; any failure is ModelUnavailable."""
        body = self._body(_openai_messages(messages))
        if tools:
            body["tools"] = _functions(tools)
        if schema:
            # Not strict: OpenAI's strict mode refuses a schema with optional properties, as the answer format's.
            body["response_format"] = {"type": "json_schema", "json_schema": {
                "name": "json_schema", "strict": False, "schema": json.loads(schema)}}
        with tracing.span(f"chat {self.model}", self._span()) as span:
            try:
                async with httpx2.AsyncClient(timeout=self.timeout, transport=self._transport,
                                              headers=self._headers) as http:
                    with tracing.span("http post"):
                        response = await http.post(f"{self.url}/chat/completions", content=jsonw.utf8_body(body),
                                                   headers=_JSON)
                response.raise_for_status()
                answer = response.json()
                message = answer["choices"][0]["message"]
                calls = [{"id": c["id"], "function": {"name": c["function"]["name"],
                                                      "arguments": c["function"].get("arguments")}}
                         for c in message.get("tool_calls") or ()]
            except (httpx2.HTTPError, ValueError, KeyError, TypeError, IndexError) as e:
                raise ModelUnavailable(type(e).__name__) from None
            reply = Reply(message.get("content") or "", calls)
            reply.input_tokens, reply.output_tokens = self._used(span, airlock, version, answer)
            return reply

    def ask(self, prompt: str, airlock: str = "none", version: str = "none") -> str:
        """A handler's ``llm(id).chat``: synchronous, handlers run on worker threads."""
        with tracing.span(f"chat {self.model}", self._span()) as span:
            with httpx2.Client(timeout=self.timeout, transport=self._sync_transport, headers=self._headers) as http, \
                    tracing.span("http post"):
                response = http.post(f"{self.url}/chat/completions", headers=_JSON,
                                     content=jsonw.utf8_body(self._body([{"role": "user", "content": prompt}])))
            if response.status_code == 400 and "does not support chat" in response.text:
                raise self._cannot_chat()
            self._key_refused(response)
            response.raise_for_status()
            answer = response.json()
            self._used(span, airlock, version, answer)
            return answer["choices"][0]["message"]["content"]

    def embed(self, input: str | list[str], airlock: str = "none", version: str = "none"):
        """A vector for a text, one per text for a list, in the order of their index; synchronous."""
        with tracing.span("embedding", {"gen_ai.request.model": self.model, "aisolate.llm": self.id}) as span:
            with httpx2.Client(timeout=self.timeout, transport=self._sync_transport, headers=self._headers) as http, \
                    tracing.span("http post"):
                response = http.post(f"{self.url}/embeddings", headers=_JSON,
                                     content=jsonw.utf8_body({"model": self.model, "input": input}))
            if response.status_code == 501:  # Ollama's /v1 passes on /api/embed's answer
                raise self._cannot_embed()
            self._key_refused(response)
            response.raise_for_status()
            answer = response.json()
            used = (answer.get("usage") or {}).get("prompt_tokens")
            tracing.tag(span, "gen_ai.usage.input_tokens", used)
            _count(airlock, version, "embedding", self.model, self.system,
                   (("input", used or 0), ("output", 0), ("total", used or 0)))
            vectors = [[float(x) for x in d["embedding"]] for d in sorted(answer["data"], key=lambda d: d["index"])]
            return vectors[0] if isinstance(input, str) else vectors


class Bedrock(_Model):
    """A model on Amazon Bedrock, through its Converse API: ``url`` is the runtime endpoint, whose ``region`` signs each
    request with the model's ``credentials``; ``model`` a model id, an inference profile's id or its ARN. The request
    and the reading are Java's (``converse``); embed is refused."""

    provider = "bedrock"
    system = "bedrock_converse"

    def __init__(self, id: str, url: str, model: str, read_timeout: float = 90.0, transport=None,
                 sync_transport=None, *, region: str, credentials: sigv4.CredentialsSource):
        super().__init__(id, url, model, read_timeout, transport, sync_transport)
        self.region = region
        self._credentials = credentials
        # This model refused the output schema: some (Amazon Nova) refuse the option outright, and asking again with
        # it would only double every format request. Until the pod restarts.
        self._schema_refused = False

    def _credentials_refused(self) -> LlmError:
        # Never the keys, nor the service's answer, which may quote the conversation. A Region the account has not
        # enabled answers the same way.
        return LlmError(f"{self.model} (model {self.id}): the credentials were refused; "
                        "set them again on the model in AIsolate")

    def _access_denied(self) -> LlmError:
        # Valid credentials that may not invoke the model, or an account without it.
        return LlmError(f"{self.model} (model {self.id}): access was denied; "
                        "the credentials may not invoke it, or the account lacks the model")

    def _signed(self, body: dict) -> tuple[str, bytes, dict[str, str]]:
        """The URL, the bytes and the headers of one Converse request, signed now over exactly those bytes."""
        url = self.url + converse.path(self.model)
        content = jsonw.utf8_body(body)
        headers = {"Content-Type": "application/json"}
        return url, content, headers | sigv4.sign("POST", url, headers, content, self._credentials.credentials(),
                                                  self.region, "bedrock", datetime.now(UTC).strftime("%Y%m%dT%H%M%SZ"))

    def _refused(self, response: httpx2.Response, had_schema: bool) -> tuple[str, str]:
        """The class of a refusal (``converse.refusal``) and its kind, ``HTTP <status>`` and its AWS code: never the
        body."""
        code = converse.error_type(response.headers, response.content)
        refused = converse.refusal(response.status_code, code,
                                   converse.error_message(response.headers, response.content), had_schema)
        return refused, f"HTTP {response.status_code} {code}" if code else f"HTTP {response.status_code}"

    def _sentence(self, refused: str) -> LlmError | None:
        """The plain sentence of refused credentials or access, which holds no data; None for any other class."""
        if refused == "credentials":
            return self._credentials_refused()
        if refused == "access":
            return self._access_denied()
        return None

    async def _post(self, body: dict) -> httpx2.Response:
        url, content, headers = self._signed(body)
        try:
            async with httpx2.AsyncClient(timeout=self.timeout, transport=self._transport) as http:
                with tracing.span("http post"):
                    return await http.post(url, content=content, headers=headers)
        except httpx2.HTTPError as e:  # no answer at all: not connected, or the read timed out
            raise ModelUnavailable(type(e).__name__) from None

    def _used(self, span, airlock: str, version: str, answer: dict, input_tokens: int | None,
              output_tokens: int | None) -> None:
        tracing.tag(span, "gen_ai.usage.input_tokens", input_tokens)
        tracing.tag(span, "gen_ai.usage.output_tokens", output_tokens)
        if input_tokens is not None or output_tokens is not None:
            i, o = input_tokens or 0, output_tokens or 0
            total = (answer.get("usage") or {}).get("totalTokens")
            _count(airlock, version, "chat", self.model, self.system,
                   (("input", i), ("output", o), ("total", i + o if total is None else total)))

    async def chat(self, messages: list[dict], tools: list[dict] | None = None, schema: str | None = None,
                   airlock: str = "none", version: str = "none") -> Reply:
        """The agent loop's model call; any failure is ModelUnavailable, its message the plain sentence when the
        credentials or the access were refused, otherwise the failure's kind. A refused output schema is asked again
        once without it, and never sent again."""
        with tracing.span(f"chat {self.model}", self._span()) as span:
            while True:
                sent = None if self._schema_refused else schema
                response = await self._post(converse.request(messages, tools, sent))
                if response.is_success:
                    break
                refused, kind = self._refused(response, sent is not None)
                if refused != "schema":
                    sentence = self._sentence(refused)
                    raise ModelUnavailable(kind if sentence is None else str(sentence))
                # Now without the schema, which this model cannot refuse a second time: once
                self._schema_refused = True
            try:
                answer = response.json()
                text, calls, input_tokens, output_tokens = converse.answer(answer)
            except (ValueError, KeyError, TypeError, AttributeError) as e:
                raise ModelUnavailable(type(e).__name__) from None
            reply = Reply(text, calls, input_tokens, output_tokens)
            self._used(span, airlock, version, answer, input_tokens, output_tokens)
            return reply

    def ask(self, prompt: str, airlock: str = "none", version: str = "none") -> str:
        """A handler's ``llm(id).chat``: synchronous, handlers run on worker threads. Refused credentials or access
        are the plain LlmError; any other refusal httpx2's HTTPStatusError, which names no body."""
        with tracing.span(f"chat {self.model}", self._span()) as span:
            url, content, headers = self._signed(converse.request([{"role": "user", "content": prompt}], None, None))
            with httpx2.Client(timeout=self.timeout, transport=self._sync_transport) as http, tracing.span("http post"):
                response = http.post(url, content=content, headers=headers)
            if not response.is_success:
                sentence = self._sentence(self._refused(response, False)[0])
                if sentence is not None:
                    raise sentence
            response.raise_for_status()
            answer = response.json()
            text, _, input_tokens, output_tokens = converse.answer(answer)
            self._used(span, airlock, version, answer, input_tokens, output_tokens)
            return text

    def embed(self, input: str | list[str], airlock: str = "none", version: str = "none"):
        """Bedrock embeds through InvokeModel, with a request body per model family; a mapper per family goes here."""
        raise self._cannot_embed()


def _bedrock(env: Mapping[str, str], prefix: str, args: tuple) -> Bedrock:
    """Its keys and its Region, checked: Bedrock signs every request with both."""
    for key in ("ACCESS_KEY_ID", "SECRET_ACCESS_KEY"):
        if not (env.get(prefix + key) or "").strip():
            raise ValueError(f"{prefix}{key} is blank")
    region = bedrock.region(env[prefix + "URL"])
    if region is None:
        raise ValueError(f"model {env[prefix + 'ID']}: the URL {bedrock.REGION_RULE}")
    return Bedrock(*args, region=region,
                   credentials=sigv4.StaticCredentials(env[prefix + "ACCESS_KEY_ID"], env[prefix + "SECRET_ACCESS_KEY"]))


def catalog(env: Mapping[str, str], read_timeout: float = 90.0, transport=None,
            sync_transport=None) -> tuple[str, dict[str, Ollama | OpenAi | Bedrock]]:
    """The main model's id and every model by id, from ``AISOLATE_LLM`` and ``AISOLATE_LLM_<i>_*`` (0 until the
    first missing ``_ID``; an ``openai`` model's ``_API_KEY`` optional, a ``bedrock`` model's ``_ACCESS_KEY_ID`` and
    ``_SECRET_ACCESS_KEY`` required, the Region its URL names signing its requests); ValueError, refusing the start,
    for what the pod cannot serve. No defaults."""
    llms: dict[str, Ollama | OpenAi | Bedrock] = {}
    i = 0
    while f"AISOLATE_LLM_{i}_ID" in env:
        prefix = f"AISOLATE_LLM_{i}_"
        for key in ("ID", "URL", "MODEL"):
            if not (env.get(prefix + key) or "").strip():
                raise ValueError(f"{prefix}{key} is blank")
        id, provider = env[prefix + "ID"], env.get(prefix + "PROVIDER") or ""
        if id in llms:
            raise ValueError(f"model {id} is defined twice")
        if provider not in PROVIDERS:
            raise ValueError(f"model {id}: provider {provider} is not one of [{', '.join(PROVIDERS)}]")
        args = (id, env[prefix + "URL"], env[prefix + "MODEL"], read_timeout, transport, sync_transport)
        if provider == "bedrock":
            llms[id] = _bedrock(env, prefix, args)
        elif provider == "openai":
            llms[id] = OpenAi(*args, api_key=env.get(prefix + "API_KEY"))
        else:
            llms[id] = Ollama(*args)
        i += 1
    main = env.get("AISOLATE_LLM") or ""
    if not main.strip():
        raise ValueError("AISOLATE_LLM is blank")
    if main not in llms:
        raise ValueError(f"AISOLATE_LLM {main} is none of the AISOLATE_LLM_<i>_ID")
    return main, llms
