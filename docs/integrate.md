# Call an airlock from your workflow

A workflow tool such as n8n or KNIME, or a script, asks an airlock the way a chat does: it signs in, posts one
question and reads the answer. Nothing else is installed on either side. This page is the contract the ready-made
integrations in the [`aisolate-integrations`](https://github.com/reportix/aisolate-integrations) repository rely
on: an n8n community node (also an AI Agent tool) and an n8n workflow, a KNIME workflow and a KNIME extension whose
AIsolate Connector, Airlock Selector and Airlock Prompter nodes list the airlocks a client may ask. Discovery lists
gateways too, as versions with `kind: gateway` and `models` in place of `tools`: an integration that asks airlocks
leaves those versions out, as the sample chat does, since a gateway has no chat path.

A system that speaks OpenAI's chat completions API asks a **gateway** instead, with OpenAI's own client: [Point an
OpenAI
client at a gateway](#point-an-openai-client-at-a-gateway). It can also ask a chat version in that format, and get the
airlock's own answer, grounded and checked: [OpenAI's format](#openais-format).

## The JSON answer

The chat endpoint streams server-sent events unless the caller asks for JSON. A tool that cannot read a stream
sends `Accept: application/json` and gets the whole exchange as one document, under the same token, the same
admission and the same rules:

```bash
curl -s -X POST "$AISOLATE/v1/spaces/acme/airlocks/hr/versions/v1/chat" \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Accept: application/json' \
  -H 'Content-Type: application/json' \
  -d '{"message": "What is my gross salary?"}'
```

| Field | Meaning |
|---|---|
| `segments`, `figures`, `tables`, `quotes` | The answer in pieces and where each figure, table and quote comes from: `status` `sourced`, `computed`, `unsourced` (a number or a fact value the model typed) or `mismatch`, with a `reason` ([API](api.md#the-chat-endpoint), [Verification](verification.md)) |
| `provenance` | `status`: `all_sourced`, `has_unsourced`, `has_mismatch` or `no_figures`, and the four counts. A workflow that must not act on an unchecked number branches on it |

The header must be exactly `Accept: application/json` (or `application/*`): an `Accept` that also lists `*/*` or
`text/event-stream`, as many HTTP clients send by default, gets the stream, so set it explicitly in the tool.

The request body is `{"message": …}`, at most 4,000 characters. A request that names no conversation is in the
conversation `default` of the token's `sub`, so every call made with tokens of one `sub` shares that conversation at
that airlock. A workflow that wants several conversations names each:
`{"message": …, "conversation": "<8 to 64 letters, digits, - or _>"}`, an id of its own
([API](api.md#the-chat-endpoint)); whether the airlock keeps conversations at all is its
`spec.conversations.keep`. A workflow that continues a conversation waits for the end of the previous call's answer
before it sends the next question: on a stream, the end of the stream, which comes after the `done` event; the JSON
answer is complete when it returns. An exchange that cannot finish is a problem document, not a partial answer: 503
when the model server is not available, or, with `platform.audit.failClosed` on (the default), `audit unavailable`
when the exchange's audit line cannot be kept or the asker's key cannot be had (the exchange does not run; with the
rule off it runs and its line is dropped), 500 otherwise. An exchange runs at
most `AISOLATE_EXCHANGE_MAX_DURATION` (eight minutes by default), so give the HTTP step a longer timeout than
that. The other statuses are the stream's: [Errors](api.md#errors).

## Read a person's conversations

A client that shows a person their earlier chats asks discovery first. Each airlock of `GET /v1/airlocks` carries
`conversations`, `true` when the airlock keeps them (its `spec.conversations.keep`), `false` otherwise, on an install
with a backend and on a headless one alike. For an airlock that does, the client names each conversation itself, with an
id of its own in the chat request ([API](api.md#the-chat-endpoint)), and reads the person's history at that airlock's
version, with the person's token:

```bash
curl -s -H "Authorization: Bearer $TOKEN" \
  "$AISOLATE/v1/spaces/acme/airlocks/hr/versions/v1/conversations?limit=20"
```

The list is the person's conversations in that airlock, newest first; `GET …/conversations/<id>` reads one's
exchanges, oldest first, each with its question and its answer document; `DELETE …/conversations/<id>` removes one and
`DELETE …/conversations` all of them. The person is the token's `sub`: a client sees no one else's, and a person the
airlock no longer admits reads and deletes nothing. Pages carry `next_cursor`, which the client sends back as `cursor`.
A headless install keeps no history for a client to read, and answers these endpoints 404, as it does an airlock that
keeps none; a client then keeps its chats itself. The endpoints, their documents and statuses are in
[API](api.md#the-persons-conversations).

## Sign in

The workflow signs in with the identity provider's password grant and sends the access token on the call. With
Keycloak, realm `acme` (the application users' realm), a confidential client `etl` and the user `nora@example.com`. The demo realm
(`docker/keycloak/realm-acme.json`) has no `etl` client: create it there as below, or use a client of your own:

```bash
TOKEN=$(curl -s -X POST "$KEYCLOAK/realms/acme/protocol/openid-connect/token" \
  -d grant_type=password \
  -d client_id=etl -d client_secret="$ETL_CLIENT_SECRET" \
  -d username=nora@example.com -d password="$NORA_PASSWORD" \
  -d 'scope=openid profile email' | jq -r .access_token)
```

Three things must hold for the call to be admitted:

- the client has direct access grants enabled and carries the `aisolate` scope, which puts `aisolate` in the
  token's audience;
- the token's roles hold one of the space's or the airlock's own `access.roles`;
- the token's `azp`, here `etl`, is in the airlock's `access.callers`, or the callers are `*`.

A workflow that signs in as itself, with the client-credentials grant, has no user and no e-mail. Its token is
admitted when its `azp` is exactly one of the airlock's `access.clients`; the callers are not consulted
([In production](#in-production)).

Otherwise the airlock answers 401 (no valid token) or 403 (user or client not admitted, or, for a draft, a person who is
not one of its testers), and the reason is in the
pod's log. Sign in once per run: an access token lives for minutes.

## The two templates

Both do the same four steps: take the parameters, sign in, ask, and lay the evidence out as a table.

| | n8n | KNIME |
|---|---|---|
| In the `aisolate-integrations` repository | `n8n/aisolate-ask.json` | `knime/aisolate-ask.knwf` |
| Form | A workflow file, imported in the editor or with `n8n import:workflow` | A workflow file for KNIME Analytics Platform 5.12, imported into a space |
| Parameters | One Set node, `Parameters` | Two Credentials Configuration nodes (client, user), the token endpoint in OAuth2 Authenticator, the URL and question in POST Request |
| Output | One item per evidence entry, each carrying the answer and its provenance | One row: the answer, its provenance and the evidence as a list |

The parameters are the host of AIsolate, the host of the application users' identity provider and its realm, the client id and
secret, the user and password, the space, the airlock and the question. The hosts default to a local
cluster and the client secret and password to `change-me`; replace every default for your installation.
The `aisolate-integrations` repository's README has the steps for each tool.

## What the workflow sees

The answer document goes one step further and carries no rows at all. The workflow gets the answer text, the
evidence **ids**, the name of the tool and of the entity each one came from, and **how many** rows it held;
never the rows, columns or passages themselves. A downstream node that logs, mails or stores the answer cannot
leak data the answer does not already state.

Use `dont_know` and `provenance` as the workflow's own gates: both templates carry the status (`provenance`) and its
four counts on every item, so a workflow routes an answer that is `has_unsourced` or `has_mismatch` to a person
instead of writing it on. `verification.verified` speaks for the airlock's own verifiers only, and is `false`
without any.

## In production

The templates sign in as a person to keep a demonstration short. A workflow that runs unattended should not:

- **A confidential client with the client-credentials grant alone.** Register a client for the workflow tool
  (`etl`), with a secret kept in the tool's credential store (n8n credentials, KNIME's Credentials Configuration
  or a secrets manager), never in the workflow file. Switch off every other grant, so no person signs in
  through it. The workflow then asks as itself: no service user, no e-mail.
- **Listed in the airlock's `access.clients`.** Add the client id to the Airlock's `access.clients` in the
  project file. Its token, which carries no e-mail, is admitted on that `azp` alone; the callers and roles are
  not consulted.
- **Its roles on the client.** Give the client, in the identity provider, only the roles whose data the
  workflow's questions need (in Keycloak, the client's service-account roles). What it may read is then bounded
  by those roles' rules, not by a person's.
- **Callers narrowed.** Replace `*` in the airlock's `access.callers` with the chat clients people ask from. The
  workflow's client needs no place there.
- **Audited as the client.** Its exchanges are on the audit trail with no `user` and its client id as `client`;
  the PDF export and the XBRL `User` fact show the client id.
- Keep the question text in the workflow, not in a column it receives from outside, so a source system cannot
  steer what the model is asked.

## Point an OpenAI client at a gateway

A gateway ([Concepts](concepts.md#gateways)) is a version that answers OpenAI's chat completions API for the models its
airlock offers, so a system that already speaks that API needs a base URL and a key, and nothing else installed:

- **The base URL** is the gateway's `endpoint` in discovery (`GET /v1/airlocks`, `kind: gateway`), or the base URL the
  AIsolate UI shows on the version: `<host>/v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1`. The
  client
  appends `/chat/completions` and `/models`.
- **The API key is the person's token**, signed in as on this page's [Sign in](#sign-in) (the same token as for a
  chat, the
  same admission: a role the space or the airlock lists, a caller the airlock admits). A token lives for minutes, so a
  long-running system renews the key, as it renews any bearer token.
- **The `model` is one of the gateway's models**, the ids discovery lists as `models` and `GET …/models` returns (`gpt`
  below). Any other is 404 `model_not_found`.

```python
from openai import OpenAI

client = OpenAI(
    base_url="https://aisolate.example.com/v1/spaces/acme/airlocks/models/versions/v1/openai/v1",
    api_key=token,            # the person's access token from the identity provider
)

answer = client.chat.completions.create(
    model="gpt",
    messages=[{"role": "user", "content": "Summarise the notice period in two sentences."}],
)
print(answer.choices[0].message.content)
```

`stream=True`, tools (the client's own: the gateway runs none, the model's call comes back to the client to run) and
`response_format` work as OpenAI defines them, within [what a gateway admits](api.md#the-gateway-endpoints); a field it
does not admit is 400, never dropped, and a field the model's provider cannot honour is 400 for that model.

**A system that asks for many people.** A product that asks with one identity of its own for every user cannot hand
each person's token to the gateway, and no fixed key is taken either. Register it as a machine client at the identity
provider, list it in the gateway's `spec.gateway.onBehalfOf` ([Documents](documents.md#a-gateways-document)), and have
it get its own short-lived token by the client-credentials grant, renew it before it expires (OpenAI's client sends the
key it was given, so a renewed token goes in a new client, or `client.with_options(api_key=…)`), and name the person on
every request in the header `AIsolate-On-Behalf-Of`, with the person's subject (`sub`) as the identity provider issues
it:

```python
client = OpenAI(
    base_url="https://aisolate.example.com/v1/spaces/acme/airlocks/models/versions/v1/openai/v1",
    api_key=client_credentials_token,                 # the machine client's own token: no e-mail
    default_headers={"AIsolate-On-Behalf-Of": person_sub},   # or extra_headers=… on one call
)
```

The audit lines then name that person as `user`, are sealed with that person's key (in clear on a development install)
and record the client as `asserted_by`. AIsolate has not seen that person's token, so the line is as good as the system that names the person
([Security, Gateways](security.md#gateways)). The header from a client that is not listed is 403; beside a person's own
token it is 400. A listed client that sends no header asks as itself, and needs a place in the airlock's
`access.clients` for it.

**Retries.** OpenAI's Python client retries by default (`max_retries` is 2) a 408, a 409, a 429 and any 5xx, the 503
included. That is safe against a gateway for the status it matters most
for: a 503 `audit unavailable` means the pod could not keep the request's audit line, so **it wrote no line and reached
no model**, and the retry is the first attempt as far as the trail and the model are concerned. Every other retried
status is a request that left lines: a 502 or a 504 is a `gateway_request` line and a `gateway_answer` line with the
outcome `upstream_error`, `timeout` or, for a 502 `answer_too_large`, `cut`, and a retry leaves a second pair. A
system that wants one pair of lines per call sets `max_retries=0` and decides itself which failures to repeat.

A request is at most `platform.gateway.maxRequestBytes` (1 MiB by default): a longer history is 413, and the
system sends less of it. The same token and key rules apply to `GET …/models`, which a client reads to list the
models: it writes no audit line when admitted, and a `refusal` line when refused at admission.

## OpenAI's format

A chat version answers OpenAI's chat completions API too, beside its chat endpoint. This is not a gateway: a gateway
relays the request to a provider's model, while a chat version runs the exchange as a question from its chat endpoint
runs, through admission, its tools, grounding and verifiers, and answers in OpenAI's format. A system that speaks that
format, an agent framework or a product with a "custom model" setting, asks an airlock with OpenAI's own client and
needs nothing installed.

- **The base URL** is the version's `endpoint` in discovery (`GET /v1/airlocks`, `kind: chat`) with `/chat` replaced by
  `/openai/v1`: `<host>/v1/spaces/{space}/airlocks/{airlock}/versions/{version}/openai/v1`. Discovery lists no other
  address for it. The client appends `/chat/completions` and `/models`. A gateway's `endpoint` is already its OpenAI
  base, and relays to a model: leave it to the [section above](#point-an-openai-client-at-a-gateway).
- **The API key is the person's token**, signed in as on this page's [Sign in](#sign-in): the same token and the same
  admission as for a chat (a role the space or the airlock lists, a caller and a client the airlock admits; a draft
  answers its testers alone).
- **The `model` is the airlock's id**, the one entry `GET …/models` lists. Any other is 404 `model_not_found`.

```python
from openai import OpenAI

client = OpenAI(
    base_url="https://aisolate.example.com/v1/spaces/acme/airlocks/hr/versions/v1/openai/v1",
    api_key=token,            # the person's access token from the identity provider
    max_retries=0,            # a retried 502 would be an exchange of its own (the errors, below)
)

answer = client.chat.completions.create(
    model="hr",               # the airlock's id
    messages=[{"role": "user", "content": "What is my gross salary?"}],
)
print(answer.choices[0].message.content)
print(answer.model_extra["aisolate"]["provenance"])   # the airlock's own answer document
```

**What is read.** The last message must be a `user` message with text content: it is the question, held to the chat
endpoint's rule (not blank, at most 4,000 characters, counted in UTF-16 units). The `user` messages before it are the
conversation's earlier questions, the last 20, oldest first; every one of them is held to the same rule, those before
the last 20 too. They are the conversation the caller carries: its id reads `default`, as for a chat request that names
none, and each earlier question has no time. They reach the airlock's conversation memory handlers
([Conversations](develop.md#conversations)), which decide what the model is told of them; an airlock with none answers
each question on its own. Earlier `assistant` and `tool` messages are not used: the airlock answers from its own tools
and its own earlier questions, not from an answer another system wrote. The text parts of a message, when `content` is
an array of `{"type": "text", "text": …}`, are joined with a line break.

**What is ignored.** `system` and `developer` messages are not read, whatever they say: the airlock's own prompt is
the only system text the model sees. The audit line records that the caller sent some
([Audit](audit.md#a-request-in-openais-format)). Also ignored, whatever their value, are `temperature`, `top_p`,
`max_tokens`, `max_completion_tokens`, `stop`, `seed`, `frequency_penalty` and `presence_penalty`: the airlock decides
its model's settings. `stream_options` is accepted (its only key is `include_usage`) and not read: the last chunk of a
stream always carries the usage. A field set to `null` counts as absent.

**What is refused**, as 400 and never dropped:

| Code | When | `param` |
|---|---|---|
| `unsupported` | `tools` or `tool_choice`, whatever their value (an airlock runs its own tools); `response_format` other than `{"type": "text"}`; `n` other than 1; a content part that is not `text` (an image, audio or a file) | the field's path |
| `field` | any other field, `user` among them: the person comes from the token | the field's path |
| `invalid` | a body that is not one JSON object in UTF-8 with each key once, a value of the wrong shape, a last message that is not a `user` message, a question that is blank or too long | the value's path, or null for the body |

**The answer.** A `chat.completion` with one choice: the answer's text as `message.content` (`role` `assistant`,
`finish_reason` `stop`), `usage` (the tokens the airlock's model used over the whole exchange: `prompt_tokens`,
`completion_tokens`, `total_tokens`; a count the provider did not report is 0, and `usage` is `null` when it reported
neither), and a member OpenAI's format does not
have, `aisolate`: the chat endpoint's JSON answer document ([The JSON answer](#the-json-answer)), whole, with its
figures, sources, quotes and provenance. A client that reads only `choices` gets the answer's text; one that wants the
grounding reads `aisolate`. The `id` is `chatcmpl-` and the exchange's trace id, `created` the second the request
arrived, and `model` the airlock's id.

**The stream.** `stream: true` answers 200 as soon as the request has passed admission, and then sends `data: <JSON>`
events: one chunk whose delta is `{"role": "assistant", "content": <the answer>}` with `finish_reason` `stop`, then a
last chunk with `"choices": []`, the `usage` and `aisolate`, then `data: [DONE]`. The answer comes whole in its one
chunk, once the airlock has grounded it: the stream is not the model's tokens. An exchange that fails after
the stream opened ends it with OpenAI's error object as its last event, and no `[DONE]`, so OpenAI's client raises an
error instead of returning an empty answer.

**The errors**, all in OpenAI's error format, `{"error": {"message", "type", "param", "code"}}`:

| Status | `type` / `code` | When |
|---|---|---|
| 400 | `invalid_request_error` / `invalid`, `field`, `unsupported` | The body, as above |
| 401 | `invalid_request_error` / `invalid_api_key` | No token, or an invalid one |
| 403 | `permission_error` / `forbidden` | Admission refused: a role, a caller, a client or a tester |
| 404 | `invalid_request_error` / `model_not_found`, or `not_found` | A model that is not the airlock's id; a path that names no version of the pod |
| 502 | `server_error` / `exchange_failed` | The exchange could not complete: the message is the sentence the chat endpoint tells |
| 503 | `server_error` / `audit_unavailable` | The audit trail could not take the exchange's line: nothing ran, so asking again is safe |

OpenAI's clients retry a 5xx by themselves, twice by default (`max_retries` in Python, `maxRetries` in Node and Java).
A 503 retried is harmless, since nothing ran; a 502 retried is an exchange of its own, its tools run again and its own
audit line written. Set the client's retries to 0 (`OpenAI(max_retries=0, …)`), or accept that each retry is an
exchange. A stream that fails once open is not retried: its status was 200.

A body past the ingress controller's limit, 1 MiB by default, never reaches the airlock: the ingress answers 413 with
a page of its own, not OpenAI's error object, and no line is written. A long conversation carried in `messages` is the
likely way to reach it ([API](api.md#an-airlock-in-openais-format)).

**Nothing is stored.** The airlock opens no conversation and appends nothing, even when it keeps conversations: the
caller carries its own, and the person's history does not show these exchanges: neither the airlock's history
endpoints nor the chat that reads them. The audit trail does:
an exchange in this format leaves the line any exchange leaves, and a refusal the line any refusal leaves.

## An agent's own tools

An agent that speaks MCP can use an airlock's tools itself, with no model of the airlock in between: it signs in,
lists the version's tools and calls them, and the airlock's MCP server answers under the same rules as for a question.
The model, the prompt and the handlers do not run. Each call is a call a person made through a client, so what comes
back is bounded by that person's roles.

The door is closed until the airlock opens it. Name the agent's OAuth client in the airlock's `access.toolCallers`
(the **Tool callers** list on the airlock's page in the AIsolate UI, or [`toolCallers`](documents.md#the-project-file)
in the project file): its `azp`, exactly, with no `*`. An airlock that names none has no door, and a request to it is
404. A version is its own door: it answers for its own tools, so every version of an airlock that names tool callers
has one, but a gateway, which runs no tool.

The endpoint is the version's, beside its chat:

```
POST /v1/spaces/acme/airlocks/hr/versions/v1/mcp
```

An agent does not have to build it: `GET /v1/airlocks` gives every version it may use a `tools_endpoint`, present
when the door admits the token for that version and left out otherwise ([API](api.md#the-door-to-an-airlocks-tools)). The door
speaks MCP's streamable HTTP, stateless, at the protocol versions `2024-11-05`, `2025-03-26`, `2025-06-18` and
`2025-11-25`: the official Python client (`mcp` 2.3.0) connects as it is, its default `auto` mode falling back to the
handshake when the door refuses its first probe.

```python
import asyncio
import httpx2
from mcp.client import Client
from mcp.client.streamable_http import streamable_http_client

URL = "https://aisolate.example.com/v1/spaces/acme/airlocks/hr/versions/v1/mcp"

async def main(token: str) -> None:
    async with httpx2.AsyncClient(headers={"Authorization": f"Bearer {token}"}) as http:
        async with Client(streamable_http_client(URL, http_client=http)) as client:
            listed = await client.list_tools()
            print([tool.name for tool in listed.tools])
            result = await client.call_tool("read_my_records", {"entity": "hr.compensation"})
            print(result.content[0].text, result.structured_content)

asyncio.run(main("<access token>"))
```

The token is an AIsolate access token (audience `aisolate`) issued to that client, got as in [Sign in](#sign-in) with the
client `agents`: for a person, a role the space or the airlock lists and an `azp` in `toolCallers` (the `callers`
are not consulted: the door has its own list). A machine client that asks as itself, with no e-mail, is admitted when
its `azp` is in `clients` and also in `toolCallers`. A draft's door answers its testers alone.

What comes back:

- `tools/list`: the version's tools, in its `tools` order, each with the name, description and input schema its MCP
  server lists. A tool the MCP server does not list is left out.
- `tools/call`: the MCP server's answer, byte for byte, as `content[0].text`, its parse as `structuredContent`,
  `isError` false. The rows are in it: unlike an answer to a question, a call hands the rows to the agent, at most
  100 a call, the tool's own cap. An error the tool reports comes back with `isError` true and its sentence; a tool
  server that cannot be reached or refuses the request, with the airlock's own sentence.

A person may make a limited number of calls in a minute: `platform.tools.callsPerMinute`, 30 by default, counted on the
token's `sub`, shared among the airlock's pods and with the person's calls to the version through its lending entry, in
the same window. A call past it gets the JSON-RPC error `-32000`, `Tool call limit reached: 30 calls per minute`, and
can be retried when the oldest of the minute's calls is a minute old.

The door refuses with an HTTP status or a JSON-RPC error, as [the API](api.md#the-door-to-an-airlocks-tools) lists:
401 for a token that is not valid, 403 for a person or a client the airlock does not admit, 404 for a version with no
door, `-32602` for a tool the version does not list. Admission refusals and calls past the limit or to an unlisted tool
leave one `refusal` line on the audit trail. A call whose arguments nest deeper than 497 levels of objects and lists
is 400 `-32602` `Invalid params`, relayed to no one and with no line: its `tool_call` line could not hold them.

Every call the door relays leaves one `tool_call` line, sealed for its asker as an exchange is (in clear, as an
exchange's, on a development install): the tool, its arguments, the data source, how many rows, the rules that
matched, the fingerprint of the restrictions they applied, the statement's hash and the hash of the rows
([Audit](audit.md#the-three-events), [Security](security.md#a-call-at-the-door)). The arguments are sealed, as an exchange's are; the rows are not kept, only their
hash.
