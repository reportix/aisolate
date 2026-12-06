"""One process serving its API port, the management port 9464 and any other port it is given."""

from __future__ import annotations

import asyncio
import contextlib
import signal
from collections.abc import Mapping

import uvicorn
from starlette.types import ASGIApp

MANAGEMENT_PORT = 9464


class _Quiet(uvicorn.Server):
    """Signals are handled once for every server, below."""

    @contextlib.contextmanager
    def capture_signals(self):  # type: ignore[override]
        yield


def run(app: ASGIApp, port: int, management: ASGIApp, others: Mapping[int, ASGIApp] | None = None) -> None:
    """Serve ``app`` on ``0.0.0.0:port``, ``management`` on 9464 and each of ``others`` on its port, in one event loop
    until SIGTERM. Only ``app`` has a lifespan. Each of ``others`` answers with no ``server`` header, so an answer it
    writes carries what it writes and the framing alone, as the lending port's 404 must."""

    async def serve() -> None:
        servers = [
            _Quiet(uvicorn.Config(app, host="0.0.0.0", port=port, access_log=False, log_config=None)),
            _Quiet(uvicorn.Config(management, host="0.0.0.0", port=MANAGEMENT_PORT, access_log=False,
                                  log_config=None, lifespan="off")),
            *(_Quiet(uvicorn.Config(other, host="0.0.0.0", port=other_port, access_log=False, log_config=None,
                                    lifespan="off", server_header=False))
              for other_port, other in (others or {}).items()),
        ]

        def stop() -> None:
            for server in servers:
                server.should_exit = True

        loop = asyncio.get_running_loop()
        for sig in (signal.SIGTERM, signal.SIGINT):
            loop.add_signal_handler(sig, stop)
        tasks = [asyncio.create_task(s.serve()) for s in servers]
        # When any stops (a bind failure included), stop the others: never half a pod.
        await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        stop()
        await asyncio.gather(*tasks, return_exceptions=True)

    asyncio.run(serve())
