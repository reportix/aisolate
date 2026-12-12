# A fake outside tool server for the connector's cluster check (scripts/e2e-connector.py), which runs it in the
# install's namespace from a ConfigMap, on python:3.13-slim: the standard library alone, nothing installed. It speaks
# the Model Context Protocol, revision 2025-06-18, over HTTP, as a server that gives no session: POST /mcp, one JSON-RPC
# message a request, a request answered with application/json, a notification with 202; GET and DELETE are 405.
#
# Its tools, as an organisation's minutes server might have them:
#   search_minutes  records, marked read-only: {"minutes": [flat records]} as structuredContent, and its JSON text
#   read_minute     prose, marked read-only: one text block
#   delete_minute   unmarked: no annotations, so a connector never offers it, and never calls it
# UNMARKED, comma-separated tool names, lists those without their annotations as well, so that a run can take the
# read-only mark away from a tool between two exchanges (scripts/e2e-connector-answer.py, a lost mark).
#
# Every request needs a bearer token, and the server reads the token's payload alone, never its signature: what it
# proves is what a connector sent, not that the identity provider signed it (the run reads the same claims from the
# identity provider's own answer). A token whose aud names aisolate, AIsolate's own audience, is refused 401, as is one
# whose aud does not name this server's (AUDIENCE, default archive-api), one that is no JWT, and none.
#
# For each request one JSON line on stdout, nothing else: the HTTP method and path, the JSON-RPC method, the tool a call
# names, the request's header names (never a value), the token's claims aud, azp and sub, and the status answered. Never
# the token, a header's value or the body.
#
# Run: python3 -I -B -u connector_tool_server.py (PORT, default 8080; AUDIENCE; UNMARKED). Checked with uvx ruff@0.17.6
# check.
import base64
import json
import os
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PROTOCOL = "2025-06-18"
PORT = int(os.environ.get("PORT", "8080"))
AUDIENCE = os.environ.get("AUDIENCE", "archive-api")
# The tools listed without their annotations, the read-only mark with them: none unless the run names some
UNMARKED = frozenset(name.strip() for name in os.environ.get("UNMARKED", "").split(",") if name.strip())
# AIsolate's own audience: a token meant for an airlock is never one for this server
AISOLATE = "aisolate"
# A request's body is a JSON-RPC message, small; anything larger is refused unread
MAX_BODY = 1 << 20

MINUTES = [
    {"id": "2026-09-14", "meeting": "board", "title": "Budget for 2027, first reading", "decisions": 2},
    {"id": "2026-10-12", "meeting": "board", "title": "Office lease renewal", "decisions": 1},
    {"id": "2026-11-09", "meeting": "board", "title": "Budget for 2027, adopted", "decisions": 3},
]
PROSE = {
    "2026-09-14": "The board read the 2027 budget for the first time. Two decisions: the draft goes to the committees, "
                  "and the travel line is cut by a tenth.",
    "2026-10-12": "The board renewed the office lease for five years, on the terms the landlord offered in August.",
    "2026-11-09": "The board adopted the 2027 budget. Three decisions: the budget itself, the hiring plan, and a "
                  "reserve of two months' costs.",
}
ID = {"type": "object", "properties": {"id": {"type": "string", "description": "The meeting's date, YYYY-MM-DD"}},
      "required": ["id"]}
TOOLS = [
    {"name": "search_minutes", "description": "The board's minutes whose title holds a word, one record per meeting.",
     "inputSchema": {"type": "object", "properties": {"query": {"type": "string", "description": "A word to look for"}},
                     "required": ["query"]},
     "annotations": {"readOnlyHint": True}},
    {"name": "read_minute", "description": "One meeting's minutes, as written.", "inputSchema": ID,
     "annotations": {"readOnlyHint": True}},
    {"name": "delete_minute", "description": "Deletes one meeting's minutes.", "inputSchema": ID},
]


def listed(unmarked: frozenset[str]) -> list[dict]:
    """The tools as tools/list gives them: each one named in ``unmarked`` without its annotations."""
    return [{k: v for k, v in tool.items() if k != "annotations"} if tool["name"] in unmarked else tool
            for tool in TOOLS]


def claims(authorization: str | None) -> dict | None:
    """The bearer token's payload, read and not verified; None when there is no token of a JWT's form."""
    if not authorization or not authorization.startswith("Bearer "):
        return None
    parts = authorization[len("Bearer "):].strip().split(".")
    if len(parts) != 3:
        return None
    try:
        payload = json.loads(base64.urlsafe_b64decode(parts[1] + "=" * (-len(parts[1]) % 4)))
    except ValueError:
        return None
    return payload if isinstance(payload, dict) else None


def audiences(payload: dict) -> list:
    aud = payload.get("aud")
    return [aud] if isinstance(aud, str) else aud if isinstance(aud, list) else []


def result(message_id, value: dict) -> dict:
    return {"jsonrpc": "2.0", "id": message_id, "result": value}


def error(message_id, code: int, message: str) -> dict:
    return {"jsonrpc": "2.0", "id": message_id, "error": {"code": code, "message": message}}


def called(message_id, params: dict) -> dict:
    name, arguments = params.get("name"), params.get("arguments") or {}
    if name == "search_minutes":
        word = str(arguments.get("query", "")).casefold()
        found = {"minutes": [m for m in MINUTES if word in m["title"].casefold()]}
        return result(message_id, {"content": [{"type": "text", "text": json.dumps(found)}],
                                   "structuredContent": found, "isError": False})
    if name == "read_minute":
        text = PROSE.get(str(arguments.get("id")))
        if text is None:
            return result(message_id, {"content": [{"type": "text", "text": "No such meeting."}], "isError": True})
        return result(message_id, {"content": [{"type": "text", "text": text}], "isError": False})
    if name == "delete_minute":
        # Unmarked, so never offered: a call here means a connector sent what it should have refused
        return result(message_id, {"content": [{"type": "text", "text": "Not deleted."}], "isError": True})
    return error(message_id, -32602, f"Unknown tool: {name}")


def answered(message: dict) -> dict | None:
    """The response to a request; None for a notification or a response, which are answered 202."""
    if "id" not in message or "method" not in message:
        return None
    method, message_id = message["method"], message["id"]
    if method == "initialize":
        return result(message_id, {"protocolVersion": PROTOCOL, "capabilities": {"tools": {}},
                                   "serverInfo": {"name": "connector-tool-server", "version": "1"}})
    if method == "ping":
        return result(message_id, {})
    if method == "tools/list":
        return result(message_id, {"tools": listed(UNMARKED)})
    if method == "tools/call":
        return called(message_id, message.get("params") or {})
    return error(message_id, -32601, "Method not found")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "connector-tool-server"
    sys_version = ""

    def log_message(self, format, *args):
        """Nothing on stderr: stdout's one line a request is the whole log."""

    def recorded(self, status: int, message: dict | None, payload: dict | None) -> None:
        params = (message or {}).get("params") if isinstance(message, dict) else None
        print(json.dumps({
            "http": self.command, "path": self.path,
            "method": message.get("method") if isinstance(message, dict) else None,
            "tool": params.get("name") if isinstance(params, dict) and message.get("method") == "tools/call" else None,
            "headers": sorted({name.lower() for name in self.headers}),
            "aud": (payload or {}).get("aud"), "azp": (payload or {}).get("azp"), "sub": (payload or {}).get("sub"),
            "status": status}, separators=(",", ":")), flush=True)

    def send(self, status: int, body: dict | None = None, headers: dict | None = None) -> None:
        data = json.dumps(body, separators=(",", ":")).encode() if body is not None else b""
        self.send_response(status)
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        if body is not None:
            self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def refuse(self, status: int, payload: dict | None = None, message: dict | None = None) -> None:
        self.recorded(status, message, payload)
        self.send(status, headers={"WWW-Authenticate": "Bearer"} if status == 401 else {"Allow": "POST"})

    def do_GET(self):
        self.refuse(405, claims(self.headers.get("Authorization")))

    def do_DELETE(self):
        self.refuse(405, claims(self.headers.get("Authorization")))

    def do_POST(self):
        payload = claims(self.headers.get("Authorization"))
        length = int(self.headers.get("Content-Length") or 0)
        if self.path != "/mcp" or length > MAX_BODY:
            self.close_connection = True
            self.recorded(404 if self.path != "/mcp" else 413, None, payload)
            self.send(404 if self.path != "/mcp" else 413)
            return
        try:
            message = json.loads(self.rfile.read(length) or b"null")
        except ValueError:
            message = None
        if payload is None or AISOLATE in audiences(payload) or AUDIENCE not in audiences(payload):
            self.refuse(401, payload, message)
            return
        accept = self.headers.get("Accept") or ""
        if "application/json" not in accept or "text/event-stream" not in accept:
            self.recorded(406, message, payload)
            self.send(406)
            return
        if (self.headers.get("Content-Type") or "").split(";")[0].strip() != "application/json":
            self.recorded(415, message, payload)
            self.send(415)
            return
        version = self.headers.get("MCP-Protocol-Version")
        if version is not None and version != PROTOCOL:
            self.recorded(400, message, payload)
            self.send(400, error(None, -32600, f"Unsupported protocol version: {version}"))
            return
        if not isinstance(message, dict):
            self.recorded(400, message, payload)
            self.send(400, error(None, -32700, "Parse error"))
            return
        response = answered(message)
        status = 202 if response is None else 200
        self.recorded(status, message, payload)
        self.send(status, response)


if __name__ == "__main__":
    print(json.dumps({"listening": PORT, "audience": AUDIENCE, "unmarked": sorted(UNMARKED)}), flush=True)
    sys.stdout.reconfigure(line_buffering=True)
    ThreadingHTTPServer(("", PORT), Handler).serve_forever()
