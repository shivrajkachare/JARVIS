"""Offline request validation and authorization handoff; never performs desktop effects."""

import json
import threading
import time
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import Protocol
from uuid import UUID

from .contracts import ActionContract, AuthorizedClaim, ExecutionRequest
from .journal import Journal, Reserve

MAX_EVENT_BYTES = 16 * 1024


class TaskClaimClient(Protocol):
    """Adapter must call Java's existing claim operation with verified workload identity."""

    def claim(self, attempt_id: UUID, worker_id: UUID, timeout_seconds: float,
              cancelled: threading.Event) -> AuthorizedClaim: ...


@dataclass(frozen=True)
class Result:
    state: str
    code: str


def _pairs(items):
    result = {}
    for key, value in items:
        if key in result:
            raise ValueError("duplicate JSON member")
        result[key] = value
    return result


def parse_request(topic: str, key: bytes, body: bytes) -> ExecutionRequest:
    if topic != "jarvis.app.desktop.execution-requests.v1" or not isinstance(key, bytes):
        raise ValueError("invalid delivery")
    if not isinstance(body, bytes) or not body or len(body) > MAX_EVENT_BYTES:
        raise ValueError("invalid delivery")
    document = body.decode("utf-8", errors="strict")
    try:
        json.loads(document, object_pairs_hook=_pairs,
                   parse_constant=lambda _: (_ for _ in ()).throw(ValueError("invalid number")))
    except RecursionError:
        raise ValueError("request nesting exceeds parser limit") from None
    event = ExecutionRequest.model_validate_json(document)
    if str(event.aggregate_id).encode("ascii") != key:
        raise ValueError("aggregate key mismatch")
    if event.payload.attempt_id.int == 0 or event.payload.target_worker_id.int == 0:
        raise ValueError("invalid identity")
    return event


def authorize_request(topic: str, key: bytes, body: bytes, verified_worker: UUID,
                      task: TaskClaimClient, journal: Journal, *, timeout_seconds: float = 3.0,
                      cancelled: threading.Event | None = None,
                      now=lambda: datetime.now(timezone.utc)) -> Result:
    """Durably deduplicate, then obtain a fresh exact Java claim. No local permission is inferred."""
    if not 0 < timeout_seconds <= 5:
        raise ValueError("invalid claim deadline")
    cancel = cancelled or threading.Event()
    event = parse_request(topic, key, body)
    p = event.payload
    if p.target_worker_id != verified_worker:
        return Result("REFUSED", "WRONG_WORKER")
    reserved = journal.reserve(event)
    if reserved != Reserve.NEW:
        return Result("DUPLICATE" if reserved == Reserve.DUPLICATE else "REFUSED", "DUPLICATE_DELIVERY" if reserved == Reserve.DUPLICATE else "IDENTITY_CONFLICT")
    if cancel.is_set():
        journal.transition(p.attempt_id, ("RECEIVED",), "REFUSED", now().isoformat(), "CANCELLED")
        return Result("REFUSED", "CANCELLED")

    started = time.monotonic()
    try:
        claim = task.claim(p.attempt_id, verified_worker, timeout_seconds, cancel)
    except TimeoutError:
        journal.transition(p.attempt_id, ("RECEIVED",), "UNCERTAIN", now().isoformat(), "CLAIM_OUTCOME_UNCERTAIN")
        return Result("UNCERTAIN", "CLAIM_OUTCOME_UNCERTAIN")
    except Exception:
        journal.transition(p.attempt_id, ("RECEIVED",), "UNCERTAIN", now().isoformat(), "CLAIM_UNAVAILABLE")
        return Result("UNCERTAIN", "CLAIM_UNAVAILABLE")

    current = now()
    valid = False
    try:
        valid = isinstance(claim, AuthorizedClaim) and (
            not cancel.is_set()
            and time.monotonic() - started <= timeout_seconds
            and claim.attempt_id == p.attempt_id
            and claim.task_id == event.aggregate_id
            and claim.worker_id == verified_worker
            and claim.revision == p.task_revision
            and current < claim.expires_at <= current + timedelta(seconds=30)
            and current < claim.action_expires_at
            and claim.expires_at <= claim.action_expires_at
        )
    except (AttributeError, TypeError, ValueError):
        valid = False
    try:
        if not isinstance(claim, AuthorizedClaim):
            raise ValueError("invalid claim")
        ActionContract(operation=claim.operation, target=claim.target,
                       parametersDigest=claim.parameters_digest)
    except Exception:
        valid = False
    if not valid:
        journal.transition(p.attempt_id, ("RECEIVED",), "REFUSED", current.isoformat(), "CLAIM_INVALID_OR_EXPIRED")
        return Result("REFUSED", "CLAIM_INVALID_OR_EXPIRED")
    if not journal.record_claim(p.attempt_id, claim, current):
        return Result("UNCERTAIN", "JOURNAL_CONFLICT")
    return Result("CLAIMED", "FRESH_TASK_CLAIM")


def safe_result(state: str, code: str) -> Result:
    """Accept only fixed codes; callers must never pass exception text or action data."""
    allowed = {
        "SUCCEEDED": "COMPLETED", "FAILED": "CONFIRMED_FAILURE", "REFUSED": "REFUSED",
        "UNCERTAIN": "EXTERNAL_EFFECT_UNCONFIRMED",
    }
    if allowed.get(state) != code:
        raise ValueError("invalid result")
    return Result(state, code)
