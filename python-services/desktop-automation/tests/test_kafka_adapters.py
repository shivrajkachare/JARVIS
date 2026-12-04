import json
import sqlite3
import threading
from datetime import datetime, timedelta, timezone
from uuid import UUID, uuid4

import pytest

from desktop_automation.journal import Journal
from desktop_automation.contracts import AuthorizedClaim, ExecutionRequest
from desktop_automation.kafka_adapters import (
    RESULT_TOPIC, REQUEST_TOPIC, ConsumeState, PublishState, RequestRecord,
    consume_request, publish_next_result,
)

NOW = datetime(2026, 12, 2, 12, 0, tzinfo=timezone.utc)


class Guard:
    def verify(self, directory, database):
        assert directory.is_dir() and not directory.is_symlink()
        assert not database.is_symlink()


class ClaimClient:
    def __init__(self):
        self.calls = 0

    def claim(self, attempt_id, worker_id, timeout_seconds, cancelled):
        self.calls += 1
        return AuthorizedClaim(attempt_id, TASK, worker_id, 1,
                               NOW + timedelta(seconds=20), NOW + timedelta(seconds=30),
                               "desktop.fixture.record", UUID(int=1), "a" * 64)


class Committer:
    def __init__(self, fail_first=False):
        self.calls = []
        self.fail_first = fail_first

    def commit_next(self, record):
        self.calls.append(record)
        if self.fail_first and len(self.calls) == 1:
            raise TimeoutError("synthetic commit timeout")


class Producer:
    def __init__(self, fail_first=False):
        self.records = []
        self.fail_first = fail_first

    def publish(self, topic, key, value, *, timeout_seconds):
        assert timeout_seconds <= 5
        self.records.append((topic, key, value))
        if self.fail_first and len(self.records) == 1:
            raise TimeoutError("synthetic broker timeout")


OWNER, TASK, WORKER, RUN, ATTEMPT, EVENT = (uuid4() for _ in range(6))


def request_record():
    envelope = {
        "eventId": str(EVENT), "eventType": "desktop.execution-requested", "schemaVersion": 1,
        "occurredAt": NOW.isoformat().replace("+00:00", "Z"), "producer": "task-automation",
        "correlationId": str(RUN), "causationId": str(RUN), "aggregateId": str(TASK),
        "payload": {"attemptId": str(ATTEMPT), "targetWorkerId": str(WORKER), "taskRevision": 1},
    }
    return RequestRecord(REQUEST_TOPIC, str(TASK).encode(), json.dumps(envelope).encode())


def journal(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    return Journal(path, Guard())


def test_request_offset_waits_for_durable_journal_and_duplicate_recovery(tmp_path):
    store = journal(tmp_path / "journal.sqlite")
    record, client, committer = request_record(), ClaimClient(), Committer(fail_first=True)
    first = consume_request(record, WORKER, client, store, committer, now=lambda: NOW)
    assert first.state == ConsumeState.COMMIT_PENDING
    assert store.state(ATTEMPT) == "CLAIMED"
    second = consume_request(record, WORKER, client, store, committer, now=lambda: NOW)
    assert second.state == ConsumeState.ACCEPTED
    assert second.result_code == "DUPLICATE_DELIVERY"
    assert client.calls == 1
    assert len(committer.calls) == 2
    assert store.recoverable() == [(ATTEMPT, "CLAIMED")]


def test_invalid_and_wrong_worker_events_are_quarantined_before_offset_commit(tmp_path):
    store = journal(tmp_path / "journal.sqlite")
    committer, client = Committer(), ClaimClient()
    invalid = RequestRecord(REQUEST_TOPIC, b"personal-looking-key", b"not-json")
    result = consume_request(invalid, WORKER, client, store, committer, now=lambda: NOW)
    assert result.state == ConsumeState.QUARANTINED
    mismatch = request_record()
    result = consume_request(mismatch, uuid4(), client, store, committer, now=lambda: NOW)
    assert result.state == ConsumeState.QUARANTINED
    assert client.calls == 0
    assert len(committer.calls) == 2
    with sqlite3.connect(tmp_path / "journal.sqlite") as db:
        rows = db.execute("select topic_digest,key_digest,reason_code from rejected_delivery order by reason_code").fetchall()
        assert {row[2] for row in rows} == {"MALFORMED_REQUEST", "WORKER_BINDING_REJECTED"}
        assert all("personal" not in str(row).lower() for row in rows)


def test_quarantine_failure_never_commits_offset(tmp_path):
    class DenyJournal:
        def quarantine(self, *args):
            raise PermissionError("private journal unavailable")

    committer = Committer()
    with pytest.raises(PermissionError):
        consume_request(RequestRecord(REQUEST_TOPIC, b"", b"bad"), WORKER,
                        ClaimClient(), DenyJournal(), committer, now=lambda: NOW)
    assert not committer.calls


def test_reservation_audit_failure_rolls_back_without_committing_offset(tmp_path):
    path = tmp_path / "journal.sqlite"
    store = journal(path)
    with sqlite3.connect(path) as db:
        db.execute("""
            CREATE TRIGGER deny_audit BEFORE INSERT ON journal_audit
            BEGIN SELECT RAISE(ABORT, 'synthetic audit failure'); END
        """)

    client, committer = ClaimClient(), Committer()
    with pytest.raises(sqlite3.IntegrityError):
        consume_request(request_record(), WORKER, client, store, committer, now=lambda: NOW)
    assert store.state(ATTEMPT) is None
    assert client.calls == 0
    assert not committer.calls


def test_result_publication_retries_same_durable_envelope_until_ack(tmp_path):
    store = journal(tmp_path / "journal.sqlite")
    record = request_record()
    event = json.loads(record.value)
    from desktop_automation.contracts import ExecutionRequest
    request = ExecutionRequest.model_validate_json(record.value)
    store.reserve(request)
    claim = ClaimClient().claim(ATTEMPT, WORKER, 3, threading.Event())
    assert store.record_claim(ATTEMPT, claim, NOW)
    assert store.begin_effect(ATTEMPT, claim, NOW)
    envelope = store.record_result(ATTEMPT, "UNCERTAIN", NOW.isoformat())
    producer = Producer(fail_first=True)
    assert publish_next_result(store, producer, now=lambda: NOW) == PublishState.RETRY
    assert store.pending_results()[0][1] == envelope
    assert publish_next_result(store, producer, now=lambda: NOW) == PublishState.PUBLISHED
    assert producer.records[0] == producer.records[1]
    assert producer.records[0][0] == RESULT_TOPIC
    assert producer.records[0][1] == str(TASK).encode()
    assert not store.pending_results()
    assert publish_next_result(store, producer, now=lambda: NOW) == PublishState.IDLE


def test_broker_deadlines_are_bounded(tmp_path):
    store = journal(tmp_path / "journal.sqlite")
    with pytest.raises(ValueError):
        publish_next_result(store, Producer(), timeout_seconds=6)
