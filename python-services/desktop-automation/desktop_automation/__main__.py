import logging

from .diagnostics import configure_logging, event
from .settings import load_settings


def main() -> int:
    configure_logging()
    try:
        load_settings()
    except ValueError:
        event(logging.ERROR, "configuration.rejected", "Foundation configuration rejected")
        return 2

    event(logging.INFO, "worker.self_check", "Self-check passed. Protected execution unavailable")
    event(logging.INFO, "worker.stopped", "Self-check exited without starting work")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
