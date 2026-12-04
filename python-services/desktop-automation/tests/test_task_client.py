import json
import threading
from datetime import datetime, timedelta, timezone
from uuid import UUID, uuid4

import pytest

from desktop_automation.task_client import TaskClaimAdapter


NOW = datetime(2026, 12, 2, 12, 0, tzinfo=timezone.utc)


def receipt(attempt, task, worker):
    return json.dumps({
        "attempt": str(attempt), "task": str(task), "worker": str(worker),
        "revision": {
            "number": 3,
            "action": {
                "operation": "desktop.fixture.record", "target": str(UUID(int=1)),
                "parametersDigest": "a" * 64,
            },
            "expiresAt": (NOW + timedelta(minutes=1)).isoformat().replace("+00:00", "Z"),
        },
        "expiresAt": (NOW + timedelta(seconds=20)).isoformat().replace("+00:00", "Z"),
    }).encode()


class Transport:
    service_identity = "task-automation"

    def __init__(self, worker, body):
        self.worker_id = worker
        self.body = body
        self.calls = []

    def post(self, path, *, timeout_seconds, cancelled):
        self.calls.append((path, timeout_seconds, cancelled))
        return self.body


def test_task_claim_adapter_uses_documented_route_and_tls_worker_binding():
    attempt, task, worker = uuid4(), uuid4(), uuid4()
    transport = Transport(worker, receipt(attempt, task, worker))
    claim = TaskClaimAdapter(transport).claim(attempt, worker, 2.0, threading.Event())
    assert claim.attempt_id == attempt
    assert claim.task_id == task
    assert claim.worker_id == worker
    assert claim.revision == 3
    assert claim.target == UUID(int=1)
    assert claim.action_expires_at == NOW + timedelta(minutes=1)
    assert transport.calls[0][0] == f"/api/v1/execution-attempts/{attempt}/claims"
    assert transport.calls[0][1] == 2.0


@pytest.mark.parametrize("bad", ["service", "worker", "attempt", "body"])
def test_task_claim_adapter_rejects_untrusted_or_malformed_receipts(bad):
    attempt, task, worker = uuid4(), uuid4(), uuid4()
    transport = Transport(worker, receipt(attempt, task, worker))
    if bad == "service":
        transport.service_identity = "untrusted-service"
    elif bad == "worker":
        transport.worker_id = uuid4()
    elif bad == "attempt":
        transport.body = receipt(uuid4(), task, worker)
    else:
        transport.body = b'{"attempt":"x","attempt":"y"}'
    if bad == "service":
        with pytest.raises(ValueError):
            TaskClaimAdapter(transport)
    else:
        with pytest.raises(Exception):
            TaskClaimAdapter(transport).claim(attempt, worker, 1.0, threading.Event())


def test_task_claim_adapter_bounds_deadline_and_honors_cancellation():
    attempt, task, worker = uuid4(), uuid4(), uuid4()
    transport = Transport(worker, receipt(attempt, task, worker))
    adapter = TaskClaimAdapter(transport)
    with pytest.raises(PermissionError):
        adapter.claim(attempt, worker, 6, threading.Event())
    cancel = threading.Event()
    cancel.set()
    with pytest.raises(PermissionError):
        adapter.claim(attempt, worker, 1, cancel)
    assert not transport.calls
