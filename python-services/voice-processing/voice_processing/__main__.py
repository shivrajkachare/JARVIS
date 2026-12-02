import logging
from socket import AF_INET, SOCK_STREAM, socket

import uvicorn

from .app import create_app
from .diagnostics import configure_logging, event
from .settings import load_settings


def main() -> int:
    configure_logging()
    try:
        settings = load_settings()
    except ValueError:
        event(logging.ERROR, "configuration.rejected", "Foundation configuration rejected")
        return 2

    with socket(AF_INET, SOCK_STREAM) as listener:
        try:
            listener.bind((settings.bind_address, settings.port))
        except OSError:
            event(logging.ERROR, "listener.rejected", "Loopback listener could not bind")
            return 1

        config = uvicorn.Config(
            create_app(), http="h11", ws="none", proxy_headers=False,
            workers=1, access_log=False, server_header=False, log_config=None,
            log_level="critical", limit_concurrency=16, backlog=32,
            timeout_keep_alive=2, timeout_graceful_shutdown=5, lifespan="on",
        )
        server = uvicorn.Server(config)
        try:
            server.run(sockets=[listener])
        except KeyboardInterrupt:
            pass
        return 0 if server.started else 1


if __name__ == "__main__":
    raise SystemExit(main())
