"""Offline-testable Kafka semantics; no consumer/producer is created or activated here."""

import threading
from dataclasses import dataclass
from datetime import datetime, timezone
from enum import StrEnum
from typing import Protocol
from uuid import UUID

from pydantic import ValidationError

from .contracts import ExecutionResult
from .journal import Journal
from .worker import TaskClaimClient, authorize_request, parse_request

REQUEST_TOPIC = "jarvis.app.desktop.execution-requests.v1"
RESULT_TOPIC = "jarvis.app.desktop.execution-results.v1"


@dataclass(frozen=True)
class RequestRecord:
    topic: str
    key: bytes
    value: bytes


class OffsetCommitter(Protocol):
    def commit_next(self, record: RequestRecord) -> None: ...


class ResultProducer(Protocol):
    def publish(self, topic: str, key: bytes, value: bytes, *, timeout_seconds: float) -> None: ...


class ConsumeState(StrEnum):
    ACCEPTED = "ACCEPTED"
    QUARANTINED = "QUARANTINED"
    COMMIT_PENDING = "COMMIT_PENDING"
    UNAVAILABLE = "UNAVAILABLE"


class PublishState(StrEnum):
    IDLE = "IDLE"
    PUBLISHED = "PUBLISHED"
    RETRY = "RETRY"


@dataclass(frozen=True)
class ConsumeResult:
    state: ConsumeState
    result_code: str


def consume_request(record: RequestRecord, verified_worker: UUID, task: TaskClaimClient,
                    journal: Journal, committer: OffsetCommitter, *,
                    timeout_seconds: float = 3.0, cancelled: threading.Event | None = None,
                    now=lambda: datetime.now(timezone.utc)) -> ConsumeResult:
    """Advance only after durable request reservation, refusal, or quarantine."""
    try:
        event = parse_request(record.topic, record.key, record.value)
    except (ValueError, UnicodeDecodeError, ValidationError):
        reason = "UNTRUSTED_TOPIC" if record.topic != REQUEST_TOPIC else "MALFORMED_REQUEST"
        journal.quarantine(record.topic, record.key, record.value, reason, now().isoformat())
        try:
            committer.commit_next(record)
        except Exception:
            return ConsumeResult(ConsumeState.COMMIT_PENDING, "QUARANTINED")
        return ConsumeResult(ConsumeState.QUARANTINED, reason)

    if event.payload.target_worker_id != verified_worker:
        journal.quarantine(record.topic, record.key, record.value, "WORKER_BINDING_REJECTED", now().isoformat())
        try:
            committer.commit_next(record)
        except Exception:
            return ConsumeResult(ConsumeState.COMMIT_PENDING, "WORKER_BINDING_REJECTED")
        return ConsumeResult(ConsumeState.QUARANTINED, "WORKER_BINDING_REJECTED")

    result = authorize_request(record.topic, record.key, record.value, verified_worker,
                               task, journal, timeout_seconds=timeout_seconds,
                               cancelled=cancelled, now=now)
    # The accepted receipt or duplicate is in the local journal. No action is performed here.
    try:
        committer.commit_next(record)
    except Exception:
        return ConsumeResult(ConsumeState.COMMIT_PENDING, result.code)
    return ConsumeResult(ConsumeState.ACCEPTED, result.code)


def publish_next_result(journal: Journal, producer: ResultProducer, *, timeout_seconds: float = 3.0,
                        now=lambda: datetime.now(timezone.utc)) -> PublishState:
    if not 0 < timeout_seconds <= 5:
        raise ValueError("invalid broker deadline")
    pending = journal.pending_results()
    if not pending:
        return PublishState.IDLE
    attempt, envelope = pending[0]
    try:
        event = ExecutionResult.model_validate_json(envelope)
        producer.publish(RESULT_TOPIC, str(event.aggregate_id).encode("ascii"),
                         envelope.encode("utf-8"), timeout_seconds=timeout_seconds)
        if not journal.mark_result_published(attempt, event.event_id, now().isoformat()):
            return PublishState.RETRY
        return PublishState.PUBLISHED
    except Exception:
        # Keep the same durable envelope/event ID. An ack/mark race can duplicate delivery,
        # which Task's result inbox deduplicates; it must never repeat a local effect.
        return PublishState.RETRY
