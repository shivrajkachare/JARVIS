"""Explicit local health probes. No application payloads, credentials, or service startup."""
from __future__ import annotations

import argparse
import http.client
import json
import time
import uuid
from datetime import datetime, timezone

HTTP_SERVICES = (
    ("identity-security", 8101),
    ("assistant-conversation", 8102),
    ("task-automation", 8103),
    ("ai-intelligence", 8201),
    ("voice-processing", 8202),
)
HEALTH_PATHS = ("/health/live", "/health/ready")
MAX_BODY = 1024


def _unique(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate field")
        result[key] = value
    return result


def _reject_constant(value):
    raise ValueError("invalid JSON constant")


def classify(path, status, content_type, body):
    if path not in HEALTH_PATHS:
        raise ValueError("unknown health route")
    if status in (401, 403):
        return "ACCESS_DENIED"
    if len(body) > MAX_BODY or content_type.split(";", 1)[0].strip().lower() != "application/json":
        return "UNEXPECTED_RESPONSE"
    try:
        payload = json.loads(body.decode("utf-8"), object_pairs_hook=_unique, parse_constant=_reject_constant)
    except (ValueError, UnicodeError, RecursionError):
        return "UNEXPECTED_RESPONSE"
    if not isinstance(payload, dict):
        return "UNEXPECTED_RESPONSE"
    if path == "/health/live" and status == 200 and payload.get("status") == "UP":
        return "UP"
    if path == "/health/ready":
        if status == 503 and payload.get("status") == "NOT_READY":
            return "NOT_READY"
        if status == 200 and payload.get("status") in ("READY", "UP"):
            return "READY"
    return "UNEXPECTED_RESPONSE"


def request(port, path):
    if port not in dict(HTTP_SERVICES).values() or path not in HEALTH_PATHS:
        raise ValueError("probe target not allowlisted")
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=0.5)
    try:
        connection.request("GET", path, headers={"Accept": "application/json", "Connection": "close"})
        with connection.getresponse() as response:
            return response.status, response.getheader("Content-Type", ""), response.read(MAX_BODY + 1)
    finally:
        connection.close()


def collect(transport=request, clock=time.monotonic):
    correlation = str(uuid.uuid4())
    records = []
    for service, port in HTTP_SERVICES:
        for path in HEALTH_PATHS:
            start = clock()
            request_id = str(uuid.uuid4())
            status = None
            try:
                status, media, body = transport(port, path)
                outcome = classify(path, status, media, body)
            except (OSError, http.client.HTTPException, ValueError, UnicodeError):
                outcome = "UNREACHABLE_OR_PROTOCOL_ERROR"
            record = {
                "timestamp": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
                "service": service,
                "route": path,
                "probeId": request_id,
                "snapshotId": correlation,
                "durationMs": max(0, round((clock() - start) * 1000)),
                "outcome": outcome,
            }
            if type(status) is int and 100 <= status <= 599:
                record["httpStatus"] = status
            records.append(record)
    counts = {}
    for record in records:
        outcome = record["outcome"]
        counts[outcome] = counts.get(outcome, 0) + 1
    return {"schemaVersion": 1, "scope": "local-http-probes-only", "probes": records,
            "counts": counts, "desktop": "NO_HTTP_LISTENER_BY_DESIGN"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--probe-http", action="store_true", help="explicitly query the five known local HTTP services")
    args = parser.parse_args()
    if not args.probe_http:
        parser.error("--probe-http is required; no requests sent")
    print(json.dumps(collect(), indent=2, ensure_ascii=True, allow_nan=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
