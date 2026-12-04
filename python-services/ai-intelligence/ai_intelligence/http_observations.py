"""Bounded, process-local HTTP observations; never an authorization or audit source."""
import json
import logging
from datetime import datetime, timezone
from threading import Lock
from time import monotonic_ns
from uuid import uuid4

_ROUTES = ("/health/live", "/health/ready", "/api/v1/health")
_BUCKETS = ("health", "other")
_LIMIT = (1 << 63) - 1
_LOG = logging.getLogger(__name__ + ".completion")


def ingress_ids():
    # Public and not-yet-authenticated headers never establish workflow identity.
    return str(uuid4()), str(uuid4())


class HttpObservations:
    def __init__(self, service, version):
        self._service = service
        self._version = version
        self._lock = Lock()
        self._counts = {name: {"requests": 0, "clientErrors": 0, "serverErrors": 0,
                               "totalDurationMs": 0, "maxDurationMs": 0} for name in _BUCKETS}

    def snapshot(self):
        with self._lock:
            return {key: value.copy() for key, value in self._counts.items()}

    def complete(self, path, status, start_ns, request_id, correlation_id):
        # No raw paths, headers, queries, bodies, exception text or dynamic label values.
        bucket = "health" if path in _ROUTES else "other"
        elapsed = min(_LIMIT, max(0, (monotonic_ns() - start_ns) // 1_000_000))
        with self._lock:
            counts = self._counts[bucket]
            counts["requests"] = min(_LIMIT, counts["requests"] + 1)
            if 400 <= status < 500:
                counts["clientErrors"] = min(_LIMIT, counts["clientErrors"] + 1)
            if 500 <= status < 600:
                counts["serverErrors"] = min(_LIMIT, counts["serverErrors"] + 1)
            counts["totalDurationMs"] = min(_LIMIT, counts["totalDurationMs"] + elapsed)
            counts["maxDurationMs"] = max(counts["maxDurationMs"], elapsed)
        # The existing diagnostic logger owns error reporting. Emit only safe completion
        # metadata at DEBUG through the existing logging pipeline, disabled by default.
        if _LOG.isEnabledFor(logging.DEBUG):
            record = {"timestamp": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
                      "level": "DEBUG", "service": self._service, "serviceVersion": self._version,
                      "environment": "local", "logger": "http.observation",
                      "eventName": "http.request.completed", "message": "Request completed",
                      "requestId": request_id, "correlationId": correlation_id,
                      "durationMs": elapsed,
                      "outcome": "failed" if status >= 500 else "rejected" if status >= 400 else "success"}
            _LOG.debug("%s", json.dumps(record, ensure_ascii=True, separators=(",", ":")))
