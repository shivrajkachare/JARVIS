import json
import sqlite3
import threading
from datetime import datetime, timedelta, timezone
from uuid import UUID, uuid4

import pytest

from desktop_automation.contracts import AuthorizedClaim, ExecutionRequest, ExecutionResult
from desktop_automation.journal import Journal, Reserve
from desktop_automation.worker import authorize_request, parse_request, safe_result


TOPIC = "jarvis.app.desktop.execution-requests.v1"
NOW = datetime(2026, 12, 2, 12, 0, tzinfo=timezone.utc)


def event():
    owner, task, worker, run, attempt, event_id = (uuid4() for _ in range(6))
    value = {
        "eventId": str(event_id), "eventType": "desktop.execution-requested", "schemaVersion": 1,
        "occurredAt": NOW.isoformat().replace("+00:00", "Z"), "producer": "task-automation",
        "correlationId": str(run), "causationId": str(run), "aggregateId": str(task),
        "payload": {"attemptId": str(attempt), "targetWorkerId": str(worker), "taskRevision": 3},
    }
    return value, task, worker, attempt


class TaskFixture:
    def __init__(self, claim=None, failure=None):
        self.response = claim
        self.failure = failure
        self.calls = 0

    def claim(self, attempt_id, worker_id, timeout_seconds, cancelled):
        self.calls += 1
        assert timeout_seconds <= 5
        if self.failure:
            raise self.failure
        return self.response


class FixtureJournalGuard:
    def __init__(self):
        self.checks = 0

    def verify(self, directory, database):
        self.checks += 1
        assert directory.is_dir() and not directory.is_symlink()
        assert not database.is_symlink()
        if database.exists():
            assert database.is_file()


def open_journal(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    return Journal(path, FixtureJournalGuard())


def make_claim(raw, task, worker, attempt, **changes):
    values = dict(attempt_id=attempt, task_id=task, worker_id=worker, revision=3,
                  expires_at=NOW + timedelta(seconds=20), action_expires_at=NOW + timedelta(seconds=60),
                  operation="desktop.fixture.record",
                  target=UUID(int=1), parameters_digest="a" * 64)
    values.update(changes)
    return AuthorizedClaim(**values)


def record_claim(journal, raw, task, worker, attempt):
    claim = make_claim(raw, task, worker, attempt)
    request = parse_request(TOPIC, str(task).encode(), json.dumps(raw).encode())
    journal.reserve(request)
    assert journal.record_claim(attempt, claim, NOW)
    return claim


def test_strict_contract_and_key_binding():
    raw, task, worker, attempt = event()
    body = json.dumps(raw).encode()
    parsed = parse_request(TOPIC, str(task).encode(), body)
    assert parsed.aggregate_id == task
    with pytest.raises(ValueError):
        parse_request(TOPIC, str(uuid4()).encode(), body)
    with pytest.raises(ValueError):
        parse_request(TOPIC, str(task).encode(), body[:-1] + b',"extra":1}')
    with pytest.raises(ValueError):
        parse_request(TOPIC, str(task).encode(), (json.dumps(raw)[:-1] + ',"eventId":"x"}').encode())
    raw["schemaVersion"] = 2
    with pytest.raises(ValueError):
        parse_request(TOPIC, str(task).encode(), json.dumps(raw).encode())


def test_one_use_journal_and_fresh_java_claim(tmp_path):
    raw, task_id, worker, attempt = event()
    body = json.dumps(raw).encode()
    journal = open_journal(tmp_path / "fixture" / "journal.sqlite")
    task = TaskFixture(make_claim(raw, task_id, worker, attempt))
    now = lambda: NOW
    result = authorize_request(TOPIC, str(task_id).encode(), body, worker, task, journal, now=now)
    assert result.state == "CLAIMED"
    assert journal.state(attempt) == "CLAIMED"
    assert authorize_request(TOPIC, str(task_id).encode(), body, worker, task, journal, now=now).state == "DUPLICATE"
    assert task.calls == 1
    with sqlite3.connect(tmp_path / "fixture" / "journal.sqlite") as db:
        assert db.execute("select count(*) from journal_audit").fetchone()[0] == 2
        assert db.execute("select count(*) from execution").fetchone()[0] == 1


@pytest.mark.parametrize("changes", [
    {"revision": 2}, {"worker_id": uuid4()}, {"task_id": uuid4()},
    {"expires_at": NOW}, {"operation": "desktop.shell.execute"},
    {"action_expires_at": NOW + timedelta(seconds=10)},
    {"target": uuid4()}, {"parameters_digest": "not-a-digest"},
])
def test_mismatched_or_expired_authority_fails_closed(tmp_path, changes):
    raw, task_id, worker, attempt = event()
    claim = make_claim(raw, task_id, worker, attempt, **changes)
    journal = open_journal(tmp_path / "journal.sqlite")
    result = authorize_request(TOPIC, str(task_id).encode(), json.dumps(raw).encode(), worker,
                              TaskFixture(claim), journal, now=lambda: NOW)
    assert result.state == "REFUSED"
    assert journal.state(attempt) == "REFUSED"


def test_wrong_worker_cancellation_and_claim_failures(tmp_path):
    raw, task_id, worker, attempt = event()
    journal = open_journal(tmp_path / "journal.sqlite")
    assert authorize_request(TOPIC, str(task_id).encode(), json.dumps(raw).encode(), uuid4(),
                             TaskFixture(), journal, now=lambda: NOW).code == "WRONG_WORKER"
    cancelled = threading.Event()
    cancelled.set()
    assert authorize_request(TOPIC, str(task_id).encode(), json.dumps(raw).encode(), worker,
                             TaskFixture(), journal, cancelled=cancelled, now=lambda: NOW).code == "CANCELLED"
    raw2, task2, worker2, attempt2 = event()
    uncertain = authorize_request(TOPIC, str(task2).encode(), json.dumps(raw2).encode(), worker2,
                                  TaskFixture(failure=TimeoutError()), journal, now=lambda: NOW)
    assert uncertain.state == "UNCERTAIN"
    assert journal.state(attempt2) == "UNCERTAIN"
    assert authorize_request(TOPIC, str(task2).encode(), json.dumps(raw2).encode(), worker2,
                             TaskFixture(), journal, now=lambda: NOW).state == "DUPLICATE"


def test_claim_expiry_after_backend_return_and_safe_result_codes(tmp_path):
    raw, task_id, worker, attempt = event()
    claim = make_claim(raw, task_id, worker, attempt)
    journal = open_journal(tmp_path / "journal.sqlite")
    result = authorize_request(TOPIC, str(task_id).encode(), json.dumps(raw).encode(), worker,
                              TaskFixture(claim), journal, now=lambda: NOW + timedelta(seconds=31))
    assert result.state == "REFUSED"
    assert safe_result("UNCERTAIN", "EXTERNAL_EFFECT_UNCONFIRMED").code == "EXTERNAL_EFFECT_UNCONFIRMED"
    with pytest.raises(ValueError):
        safe_result("SUCCEEDED", "C:\\Users\\private")


def test_journal_transitions_are_atomic_and_uncertainty_cannot_restart(tmp_path):
    raw, task_id, worker, attempt = event()
    body = json.dumps(raw).encode()
    journal = open_journal(tmp_path / "journal.sqlite")
    claim = record_claim(journal, raw, task_id, worker, attempt)
    with pytest.raises(ValueError):
        journal.transition(attempt, ("RECEIVED",), "STARTED", NOW.isoformat(), "UNAUTHORIZED")
    assert journal.begin_effect(attempt, claim, NOW)
    assert journal.transition(attempt, ("STARTED",), "UNCERTAIN", NOW.isoformat(), "EXTERNAL_EFFECT_UNCONFIRMED")
    with pytest.raises(ValueError):
        journal.transition(attempt, ("UNCERTAIN",), "STARTED", NOW.isoformat(), "REPLAY_BLOCKED")
    assert journal.state(attempt) == "UNCERTAIN"


def test_result_is_validated_persisted_and_reused_without_sensitive_details(tmp_path):
    raw, task_id, worker, attempt = event()
    journal = open_journal(tmp_path / "journal.sqlite")
    claim = record_claim(journal, raw, task_id, worker, attempt)
    assert journal.begin_effect(attempt, claim, NOW)
    first = journal.record_result(attempt, "UNCERTAIN", NOW.isoformat())
    second = journal.record_result(attempt, "UNCERTAIN", NOW.isoformat())
    assert first == second == journal.result_envelope(attempt)
    result = ExecutionResult.model_validate_json(first)
    assert result.payload.code == "EXTERNAL_EFFECT_UNCONFIRMED"
    assert "private" not in first.lower()
    with pytest.raises(ValueError):
        journal.record_result(attempt, "COMPLETED", NOW.isoformat())


def test_effect_fence_requires_exact_fresh_persisted_claim(tmp_path):
    raw, task_id, worker, attempt = event()
    journal = open_journal(tmp_path / "journal.sqlite")
    request = parse_request(TOPIC, str(task_id).encode("ascii"), json.dumps(raw).encode())
    assert journal.reserve(request) == Reserve.NEW
    foreign_claim = make_claim(raw, task_id, worker, uuid4())
    assert not journal.record_claim(attempt, foreign_claim, NOW)
    claim = make_claim(raw, task_id, worker, attempt)
    assert journal.record_claim(attempt, claim, NOW)
    assert not journal.begin_effect(attempt, foreign_claim, NOW)
    assert not journal.begin_effect(attempt, make_claim(raw, task_id, worker, attempt,
        expires_at=NOW + timedelta(seconds=19)), NOW)
    assert not journal.begin_effect(attempt, claim, claim.expires_at)
    assert journal.state(attempt) == "CLAIMED"


def test_result_contract_rejects_mismatched_safe_code():
    with pytest.raises(Exception):
        ExecutionResult.model_validate({
            "eventId": "evt_1", "eventType": "desktop.execution-reported", "schemaVersion": 1,
            "occurredAt": NOW.isoformat(), "producer": "desktop-automation",
            "correlationId": str(uuid4()), "causationId": str(uuid4()), "aggregateId": str(uuid4()),
            "payload": {"attemptId": str(uuid4()), "outcome": "UNCERTAIN", "code": "COMPLETED"},
        })


def test_journal_requires_acl_verifier_before_database_creation(tmp_path):
    path = tmp_path / "private" / "journal.sqlite"
    path.parent.mkdir()
    with pytest.raises(PermissionError):
        Journal(path, None)
    assert not path.exists()

    class RejectingGuard:
        def verify(self, directory, database):
            raise PermissionError("untrusted directory")

    with pytest.raises(PermissionError, match="untrusted directory"):
        Journal(path, RejectingGuard())
    assert not path.exists()


def test_journal_checks_guard_before_and_after_open(tmp_path):
    path = tmp_path / "journal.sqlite"
    guard = FixtureJournalGuard()
    store = Journal(path, guard)
    before = guard.checks
    assert store.state(uuid4()) is None
    assert guard.checks >= before + 1


def test_journal_v0_upgrade_preserves_uncertain_attempt(tmp_path):
    path = tmp_path / "legacy.sqlite"
    attempt = uuid4()
    with sqlite3.connect(path) as db:
        db.executescript("""
            CREATE TABLE execution (
                attempt_id TEXT PRIMARY KEY, event_id TEXT NOT NULL UNIQUE, task_id TEXT NOT NULL,
                revision INTEGER NOT NULL, worker_id TEXT NOT NULL, run_id TEXT NOT NULL,
                state TEXT NOT NULL, deadline TEXT, result_code TEXT, UNIQUE(task_id,run_id)
            );
            CREATE TABLE journal_audit (
                sequence INTEGER PRIMARY KEY, attempt_id TEXT NOT NULL, operation TEXT NOT NULL,
                occurred_at TEXT NOT NULL, detail_code TEXT NOT NULL DEFAULT ''
            );
        """)
        db.execute("insert into execution(attempt_id,event_id,task_id,revision,worker_id,run_id,state,result_code) values(?,?,?,?,?,?,?,?)",
                   (str(attempt), str(uuid4()), str(uuid4()), 1, str(uuid4()), str(uuid4()), "UNCERTAIN", "EXTERNAL_EFFECT_UNCONFIRMED"))
        db.execute("PRAGMA user_version=0")
    store = Journal(path, FixtureJournalGuard())
    assert store.state(attempt) == "UNCERTAIN"
    with sqlite3.connect(path) as db:
        assert db.execute("pragma user_version").fetchone()[0] == 1
        assert {row[1] for row in db.execute("pragma table_info(execution)")} >= {
            "result_event_id", "result_envelope", "result_published_at"
        }
