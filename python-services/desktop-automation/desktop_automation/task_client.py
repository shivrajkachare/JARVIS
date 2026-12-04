"""Adapter for the Task claim contract documented in docs/rest-api-conventions.md."""

import json
import threading
import time
from typing import Protocol
from uuid import UUID

from .contracts import AuthorizedClaim, TaskClaimResponse

MAX_RESPONSE_BYTES = 16 * 1024


class VerifiedTaskTransport(Protocol):
    """Supplied only by an accepted HTTPS/mTLS connector; identity comes from its TLS peer."""

    service_identity: str
    worker_id: UUID

    def post(self, path: str, *, timeout_seconds: float, cancelled: threading.Event) -> bytes: ...


def _reject_duplicate_pairs(items):
    output = {}
    for key, value in items:
        if key in output:
            raise ValueError("duplicate JSON member")
        output[key] = value
    return output


class TaskClaimAdapter:
    """Maps the existing Java claim receipt to the worker's strict internal contract.

    No concrete transport is wired in the shipped service. A production transport must
    verify Task's TLS identity and provide this worker identity from its client certificate.
    """

    def __init__(self, transport: VerifiedTaskTransport):
        if transport.service_identity != "task-automation" or not isinstance(transport.worker_id, UUID):
            raise ValueError("trusted Task transport is required")
        self._transport = transport

    def claim(self, attempt_id: UUID, worker_id: UUID, timeout_seconds: float,
              cancelled: threading.Event) -> AuthorizedClaim:
        if not 0 < timeout_seconds <= 5 or cancelled.is_set() or worker_id != self._transport.worker_id:
            raise PermissionError("claim unavailable")
        start = time.monotonic()
        path = f"/api/v1/execution-attempts/{attempt_id}/claims"
        body = self._transport.post(path, timeout_seconds=timeout_seconds, cancelled=cancelled)
        if (not isinstance(body, bytes) or not body or len(body) > MAX_RESPONSE_BYTES
                or time.monotonic() - start > timeout_seconds or cancelled.is_set()):
            raise TimeoutError("claim response unavailable")
        document = body.decode("utf-8", errors="strict")
        json.loads(document, object_pairs_hook=_reject_duplicate_pairs,
                   parse_constant=lambda _: (_ for _ in ()).throw(ValueError("invalid number")))
        receipt = TaskClaimResponse.model_validate_json(document)
        if receipt.attempt != attempt_id or receipt.worker != worker_id:
            raise PermissionError("claim binding rejected")
        action = receipt.revision.action
        return AuthorizedClaim(
            attempt_id=receipt.attempt,
            task_id=receipt.task,
            worker_id=receipt.worker,
            revision=receipt.revision.number,
            expires_at=receipt.expires_at,
            action_expires_at=receipt.revision.expires_at,
            operation=action.operation,
            target=action.target,
            parameters_digest=action.parameters_digest,
        )
