"""The airlock pod: read what the controller rendered (docs/configuration.md, "Airlock pod"), load the version and its code,
serve 8080 and the management port 9464, and the lending port 8082 when the controller names a lending directory. Any
problem at start is one log line and exit 1."""

from __future__ import annotations

import logging
import os
import re
import sys

import prometheus_client

from aisolate import Stage
from aisolate_runtime import artifact, config, datasources, server, telemetry
from aisolate_runtime.identity import TokenVerifier

from aisolate_airlock import audit, lending
from aisolate_airlock.app import Settings, create_app
from aisolate_airlock.audit_keys import AuditKeys, keys_url_of
from aisolate_airlock.conversations import Conversations
from aisolate_airlock.door import DoorLimit
from aisolate_airlock.exchange import AgentLoop, Airlock, resolve_handlers
from aisolate_airlock.lenders import Lenders
from aisolate_airlock import llm
from aisolate_airlock.mcp_client import ToolServer

log = logging.getLogger("aisolate_airlock")

_DURATION = re.compile(r"^(\d+)(ms|s|m|h|d)?$")
_ISO = re.compile(r"^PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?$", re.IGNORECASE)
_SIZE = re.compile(r"^(\d+)(B|KB|MB|GB|TB)?$", re.IGNORECASE)


def seconds(text: str) -> float:
    """A Spring duration: ``8m``, ``90s``, ``500ms``, ISO ``PT8M``; a bare number is milliseconds."""
    text = text.strip()
    if match := _DURATION.match(text):
        return int(match[1]) * {"ms": 0.001, "s": 1, "m": 60, "h": 3600, "d": 86400, None: 0.001}[match[2]]
    if (match := _ISO.match(text)) and any(match.groups()):
        hours, minutes, secs = match.groups()
        return int(hours or 0) * 3600 + int(minutes or 0) * 60 + float(secs or 0)
    raise ValueError(f"not a duration: {text}")


def size(text: str) -> int:
    """A Spring data size: ``64MB`` is 64 MiB; a bare number is bytes."""
    match = _SIZE.match(text.strip())
    if not match:
        raise ValueError(f"not a data size: {text}")
    return int(match[1]) * 1024 ** ["B", "KB", "MB", "GB", "TB"].index((match[2] or "B").upper())


def version_of(configuration: config.Configuration, airlock_id: str, label: str) -> Airlock:
    """The one version this pod serves (``AirlockDefinition.from``)."""
    v = configuration.version(airlock_id, label)
    if v is None:
        raise ValueError(f"AISOLATE_AIRLOCK {airlock_id} with AISOLATE_VERSION {label} is no served version")
    if v.gateway is not None:
        # The gateway's endpoint is built once, in the Java airlock; mapped here it would be a chat version without a
        # model, and the start would fail without saying why
        raise ValueError("AISOLATE_VERSION names a gateway, which runs on the Java airlock's image")
    if v.connector is not None:
        # A connector's pod is the Java airlock's image alone, as a gateway's: mapped here it would be a chat version
        # without a model, and the start would fail without saying why
        raise ValueError("AISOLATE_VERSION names a connector, which runs on the Java airlock's image")
    # Its own tools alone: a borrowed name is the lending airlock's tool, never one this pod serves, which its
    # exchanges offer apart, once its lending airlock lists it
    return Airlock(space=v.space, id=v.airlock, version=v.label, revision=configuration.revision,
                   model=v.main_llm.provider, roles=tuple(v.access.roles), callers=tuple(v.access.callers),
                   tools=v.own_tools, borrowed=v.borrowed_tools, data_sources=tuple(d.id for d in v.data_sources),
                   system_prompt=v.prompt,
                   context_preparators=tuple(v.handlers[Stage.CONTEXT_PREPARATOR]),
                   memories=tuple(v.handlers[Stage.CONVERSATION_MEMORY]),
                   verifiers=tuple(v.handlers[Stage.ANSWER_VERIFIER]), description=v.description or "",
                   clients=tuple(v.access.clients), keeps_conversations=v.keeps_conversations, testers=v.testers,
                   tool_callers=tuple(v.access.tool_callers))


def door_limit(env=os.environ) -> DoorLimit:
    """The calls a person may make through the door and the lending entry together:
    ``AISOLATE_TOOLS_CALLS_PER_MINUTE``, the install's ``platform.tools.callsPerMinute`` (default 30), over
    ``AISOLATE_TOOLS_PODS``, the version's pods that share it (default 1), as the Java pod binds ``aisolate.tools.*``.
    ``ValueError`` for a value that is no whole number, or below one."""
    return DoorLimit(int(env.get("AISOLATE_TOOLS_CALLS_PER_MINUTE") or "30"),
                     int(env.get("AISOLATE_TOOLS_PODS") or "1"))


def audit_trail(env, out=None) -> audit.AuditLog:
    """The pod's audit trail from what the controller rendered (``ChatConfig``), its sink not yet started. The install's
    text mode is read before the trail is made, with or without an ingest, so a value that is neither mode stops the
    start. The asker's keys, on the ingest's port with its token, exactly when the pod seals, an ingest and ``sealed``:
    a development install's pod never asks for one."""
    text = audit.text_mode(env.get("AISOLATE_AUDIT_TEXT"))
    fail_closed = (env.get("AISOLATE_AUDIT_FAIL_CLOSED") or "true").lower() == "true"
    sink = audit.AuditSink(env.get("AISOLATE_AUDIT_URL"), env.get("AISOLATE_AUDIT_TOKEN_FILE"),
                           env.get("AISOLATE_AUDIT_BUFFER_DIR") or "/var/lib/aisolate/audit",
                           size(env.get("AISOLATE_AUDIT_BUFFER_MAX") or "64MB"), fail_closed)
    keys = (AuditKeys(keys_url_of(sink.url), env.get("AISOLATE_AUDIT_TOKEN_FILE"))
            if sink.enabled and text == "sealed" else None)
    return audit.AuditLog(sink, (env.get("AISOLATE_AUDIT_STDOUT") or "true").lower() == "true", out=out, keys=keys,
                          fail_closed=fail_closed, text=text)


def main(env=os.environ) -> None:
    prometheus_client.disable_created_metrics()  # Micrometer's series have no _created twin
    logging.basicConfig(level=logging.INFO, stream=sys.stdout,
                        format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    try:
        configuration = config.load(env.get("AISOLATE_CONFIG_DIR"), env.get("AISOLATE_CONFIG_REVISION"))
        airlock = version_of(configuration, env.get("AISOLATE_AIRLOCK", ""), env.get("AISOLATE_VERSION", ""))
        handlers = []
        if located := artifact.locate(env):
            catalog, _, _ = artifact.load(*located)
            handlers = list(catalog.handlers)
        resolve_handlers(handlers, airlock)  # a listed handler the code lacks fails the start
        pools = datasources.Pools.from_env(env, handlers=True)  # writable for project code, as Java's
        verifier = TokenVerifier.from_env()
        conversations = Conversations(env.get("AISOLATE_CONVERSATIONS_URL"), env.get("AISOLATE_AUDIT_TOKEN_FILE"))
        telemetry.setup("aisolate-airlock")
        read_timeout = seconds(env.get("AISOLATE_MODEL_READ_TIMEOUT") or "90s")
        main_llm, llms = llm.catalog(env, read_timeout)
        limit = door_limit(env)
        audit_log = audit_trail(env)
        audit_log.sink.start()
    except Exception as failed:  # noqa: BLE001 - no partial configuration is ever served
        log.error("the airlock cannot start: %s", failed)
        sys.exit(1)
    # The controller names a lending directory for every chat version, which holds what it lends and what it borrows;
    # a pod started by hand has none, and borrows nothing
    directory = env.get("AISOLATE_LENDING_DIR") or ""
    agent = AgentLoop(llms[main_llm], ToolServer(env.get("AISOLATE_TOOL_SERVER_URL") or "http://localhost:8081/mcp"),
                      handlers, audit_log, seconds(env.get("AISOLATE_EXCHANGE_MAX_DURATION") or "8m"),
                      lenders=Lenders(directory))
    settings = Settings(env.get("AISOLATE_PUBLIC_URL") or "http://localhost:8080", env.get("AISOLATE_ISSUER_URI") or "",
                        env.get("AISOLATE_CORS_ALLOWED_ORIGINS") or "*")
    app = create_app(airlock, agent, verifier, audit_log, settings, pools=pools, llms=llms,
                     conversations=conversations, limit=limit)
    # The lending port and its entry, with the door's own limit, so a person's calls through both fill one window
    others = ({lending.LENDING_PORT: lending.create_lending_app(airlock, agent.tool_server, verifier, audit_log,
                                                                settings, limit, directory)}
              if directory.strip() else None)
    try:
        # No port of the airlock pod names its HTTP server: the lending port's 404, and the chat port's at the lending
        # path, carry no header of the pod's, and the Java pod sends no Server header on either port
        server.run(app, 8080, telemetry.management_app(lambda: True), others, server_header=False)
    finally:
        audit_log.sink.close()
        if audit_log.keys is not None:
            audit_log.keys.close()
        pools.close()


if __name__ == "__main__":
    main()
