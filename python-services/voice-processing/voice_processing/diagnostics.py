import json
import logging
from datetime import UTC, datetime

from .settings import SERVICE, VERSION


logger = logging.getLogger(SERVICE)


def configure_logging() -> None:
    logging.basicConfig(level=logging.INFO, format="%(message)s")


def event(level: int, name: str, message: str, *, request_id: str | None = None) -> None:
    record = {
        "timestamp": datetime.now(UTC).isoformat(timespec="milliseconds").replace("+00:00", "Z"),
        "level": logging.getLevelName(level),
        "service": SERVICE,
        "serviceVersion": VERSION,
        "environment": "local-foundation",
        "logger": SERVICE,
        "eventName": name,
        "message": message,
    }
    if request_id is not None:
        record["requestId"] = request_id
    logger.log(level, json.dumps(record, separators=(",", ":")))
