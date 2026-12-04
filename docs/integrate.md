# Call an airlock from your workflow

A workflow tool such as n8n or KNIME, or a script, asks an airlock the way a chat does: it signs in, posts one
question and reads the answer. Nothing else is installed on either side. This page is the contract the ready-made
integrations in the [`aisolate-integrations`](https://github.com/reportix/aisolate-integrations) repository rely
on: an n8n community node (also an AI Agent tool) and an n8n workflow, a KNIME workflow and a KNIME extension whose
AIsolate Connector, Airlock Selector and Airlock Prompter nodes list the airlocks a client may ask.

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

## An agent's own tools

An agent that speaks MCP can use an airlock's tools itself, with no model of the airlock in between: it signs in,
lists the version's tools and calls them, and the airlock's MCP server answers under the same rules as for a question.
The model, the prompt and the handlers do not run. Each call is a call a person made through a client, so what comes
back is bounded by that person's roles.

The door is closed until the airlock opens it. Name the agent's OAuth client in the airlock's `access.toolCallers`
(the **Tool callers** list on the airlock's page in the AIsolate UI, or [`toolCallers`](documents.md#the-project-file)
in the project file): its `azp`, exactly, with no `*`. An airlock that names none has no door, and a request to it is
404. A version is its own door: it answers for its own tools, so every version of an airlock that names tool callers
has one.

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

A person may make a limited number of calls in a minute: `platform.tools.callsPerMinute`, 30 by default, counted on
the token's `sub` and shared among the airlock's pods. A call past it gets the JSON-RPC error `-32000`, `Tool call
limit reached: 30 calls per minute`, and can be retried when the oldest of the minute's calls is a minute old.

The door refuses with an HTTP status or a JSON-RPC error, as [the API](api.md#the-door-to-an-airlocks-tools) lists:
401 for a token that is not valid, 403 for a person or a client the airlock does not admit, 404 for a version with no
door, `-32602` for a tool the version does not list. Admission refusals and calls past the limit or to an unlisted tool
leave one `refusal` line on the audit trail.

Every call the door relays leaves one `tool_call` line, sealed for its asker as an exchange is (in clear, as an
exchange's, on a development install): the tool, its arguments, the data source, how many rows, the rules that
matched, the fingerprint of the restrictions they applied, the statement's hash and the hash of the rows
([Audit](audit.md#the-three-events), [Security](security.md#a-call-at-the-door)). The arguments are sealed, as an exchange's are; the rows are not kept, only their
hash.
