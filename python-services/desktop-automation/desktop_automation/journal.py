"""Small durable, data-minimal local journal; rows never confer execution authority."""

import hashlib
import os
import sqlite3
from contextlib import closing
from datetime import datetime, timedelta
from enum import StrEnum
from pathlib import Path
from typing import Protocol
from uuid import UUID, uuid5

from .contracts import ActionContract, AuthorizedClaim, ExecutionRequest, ExecutionResult, Outcome, ResultPayload


class Reserve(StrEnum):
    NEW = "NEW"
    DUPLICATE = "DUPLICATE"
    CONFLICT = "CONFLICT"


class PrivateJournalGuard(Protocol):
    """Must verify runner ownership and ACLs for the directory and DB file."""

    def verify(self, directory: Path, database: Path) -> None: ...


def _reject_reparse(path: Path) -> None:
    current = path
    while True:
        if current.is_symlink():
            raise PermissionError("journal path contains a symlink")
        if current.exists():
            attrs = getattr(current.lstat(), "st_file_attributes", 0)
            if attrs & 0x400:  # FILE_ATTRIBUTE_REPARSE_POINT
                raise PermissionError("journal path contains a reparse point")
        if current.parent == current:
            break
        current = current.parent


class Journal:
    _ALLOWED_PREVIOUS = {
        "COMPLETED": {"STARTED"},
        "FAILED": {"STARTED"},
        "REFUSED": {"RECEIVED"},
        # Uncertainty is a terminal safety hold; setting it can never authorize/replay an effect.
        "UNCERTAIN": {"RECEIVED", "CLAIMED", "STARTED"},
    }

    def __init__(self, path: Path, guard: PrivateJournalGuard):
        if guard is None or not callable(getattr(guard, "verify", None)):
            raise PermissionError("a private journal ACL verifier is required")
        if not path.is_absolute() or not path.parent.is_dir():
            raise PermissionError("journal directory must be pre-created and absolute")
        _reject_reparse(path.parent)
        _reject_reparse(path)
        self._path = path
        self._guard = guard
        guard.verify(path.parent, path)
        if not os.path.lexists(path):
            fd = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
            os.close(fd)
        if not path.is_file():
            raise PermissionError("journal must be a regular file")
        _reject_reparse(path)
        guard.verify(path.parent, path)
        with closing(self._connect()) as db:
            version = db.execute("PRAGMA user_version").fetchone()[0]
            if version not in (0, 1):
                raise RuntimeError("unsupported journal version")
            db.execute("BEGIN IMMEDIATE")
            try:
                db.execute("""
                    CREATE TABLE IF NOT EXISTS execution (
                        attempt_id TEXT PRIMARY KEY,
                        event_id TEXT NOT NULL UNIQUE,
                        task_id TEXT NOT NULL,
                        revision INTEGER NOT NULL CHECK (revision > 0),
                        worker_id TEXT NOT NULL,
                        run_id TEXT NOT NULL,
                        state TEXT NOT NULL CHECK (state IN
                          ('RECEIVED','CLAIMED','STARTED','COMPLETED','FAILED','REFUSED','UNCERTAIN','RECONCILED')),
                        deadline TEXT,
                        action_expires_at TEXT,
                        claim_operation TEXT,
                        claim_target TEXT,
                        claim_digest TEXT,
                        result_code TEXT,
                        result_event_id TEXT UNIQUE,
                        result_envelope TEXT,
                        result_published_at TEXT,
                        UNIQUE(task_id, run_id)
                    )
                """)
                columns = {row[1] for row in db.execute("PRAGMA table_info(execution)")}
                if not {"attempt_id", "event_id", "task_id", "revision", "worker_id", "run_id", "state"} <= columns:
                    raise RuntimeError("unsupported journal schema")
                for name, sql_type in (
                    ("deadline", "TEXT"), ("action_expires_at", "TEXT"),
                    ("claim_operation", "TEXT"), ("claim_target", "TEXT"), ("claim_digest", "TEXT"),
                    ("result_code", "TEXT"), ("result_event_id", "TEXT"),
                    ("result_envelope", "TEXT"), ("result_published_at", "TEXT"),
                ):
                    if name not in columns:
                        if version != 0:
                            raise RuntimeError("journal schema version mismatch")
                        db.execute(f"ALTER TABLE execution ADD COLUMN {name} {sql_type}")
                db.execute("""
                    CREATE TABLE IF NOT EXISTS journal_audit (
                        sequence INTEGER PRIMARY KEY,
                        attempt_id TEXT NOT NULL REFERENCES execution(attempt_id),
                        operation TEXT NOT NULL,
                        occurred_at TEXT NOT NULL,
                        detail_code TEXT NOT NULL DEFAULT ''
                    )
                """)
                db.execute("""
                    CREATE TABLE IF NOT EXISTS rejected_delivery (
                        fingerprint TEXT PRIMARY KEY,
                        topic_digest TEXT NOT NULL,
                        key_digest TEXT NOT NULL,
                        reason_code TEXT NOT NULL CHECK (reason_code IN
                          ('MALFORMED_REQUEST','UNTRUSTED_TOPIC','WORKER_BINDING_REJECTED')),
                        occurred_at TEXT NOT NULL
                    )
                """)
                db.execute("PRAGMA user_version=1")
                db.commit()
            except Exception:
                db.rollback()
                raise

    def _connect(self):
        _reject_reparse(self._path.parent)
        _reject_reparse(self._path)
        self._guard.verify(self._path.parent, self._path)
        db = sqlite3.connect(self._path, timeout=2, isolation_level=None)
        db.execute("PRAGMA busy_timeout=2000")
        db.execute("PRAGMA synchronous=FULL")
        db.execute("PRAGMA foreign_keys=ON")
        return db

    def reserve(self, request: ExecutionRequest) -> Reserve:
        p = request.payload
        values = (str(p.attempt_id), str(request.event_id), str(request.aggregate_id),
                  p.task_revision, str(p.target_worker_id), str(request.correlation_id))
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT event_id,task_id,revision,worker_id,run_id FROM execution WHERE attempt_id=?",
                             (values[0],)).fetchone()
            if row:
                db.commit()
                return Reserve.DUPLICATE if row == values[1:] else Reserve.CONFLICT
            inserted = db.execute(
                "INSERT INTO execution(attempt_id,event_id,task_id,revision,worker_id,run_id,state) "
                "VALUES(?,?,?,?,?,?,'RECEIVED') ON CONFLICT DO NOTHING", values,
            ).rowcount
            if not inserted:
                db.rollback()
                return Reserve.CONFLICT
            db.execute("INSERT INTO journal_audit(attempt_id,operation,occurred_at) VALUES(?,?,?)",
                       (values[0], "RECEIVED", request.occurred_at.isoformat()))
            db.commit()
            return Reserve.NEW

    def transition(self, attempt: UUID, expected: tuple[str, ...], state: str,
                   at: str, code: str = "", deadline: str | None = None) -> bool:
        if state not in self._ALLOWED_PREVIOUS or not expected or not set(expected).issubset(self._ALLOWED_PREVIOUS[state]):
            raise ValueError("invalid journal state")
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            placeholders = ",".join("?" for _ in expected)
            changed = db.execute(
                f"UPDATE execution SET state=?,result_code=?,deadline=COALESCE(?,deadline) WHERE attempt_id=? AND state IN ({placeholders})",
                (state, code, deadline, str(attempt), *expected),
            ).rowcount
            if changed:
                db.execute("INSERT INTO journal_audit(attempt_id,operation,occurred_at,detail_code) VALUES(?,?,?,?)",
                           (str(attempt), state, at, code))
            db.commit()
            return changed == 1

    def record_claim(self, attempt: UUID, claim: AuthorizedClaim, at: datetime) -> bool:
        ActionContract(operation=claim.operation, target=claim.target,
                       parametersDigest=claim.parameters_digest)
        if (claim.attempt_id != attempt or at.tzinfo is None
                or claim.expires_at.tzinfo is None or claim.action_expires_at.tzinfo is None
                or not at < claim.expires_at <= at + timedelta(seconds=30)
                or not at < claim.action_expires_at or claim.expires_at > claim.action_expires_at):
            return False
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            changed = db.execute("""
                UPDATE execution SET state='CLAIMED',deadline=?,action_expires_at=?,claim_operation=?,claim_target=?,claim_digest=?
                WHERE attempt_id=? AND task_id=? AND worker_id=? AND revision=? AND state='RECEIVED'
            """, (claim.expires_at.isoformat(), claim.action_expires_at.isoformat(), claim.operation,
                  str(claim.target), claim.parameters_digest, str(attempt), str(claim.task_id),
                  str(claim.worker_id), claim.revision)).rowcount
            if changed:
                db.execute("INSERT INTO journal_audit(attempt_id,operation,occurred_at,detail_code) VALUES(?,?,?,?)",
                           (str(attempt), "CLAIMED", at.isoformat(), "FRESH_TASK_CLAIM"))
            db.commit()
            return changed == 1

    def begin_effect(self, attempt: UUID, claim: AuthorizedClaim, at: datetime) -> bool:
        """Fence the effect boundary to the exact fresh Java receipt persisted for this attempt."""
        ActionContract(operation=claim.operation, target=claim.target,
                       parametersDigest=claim.parameters_digest)
        if claim.attempt_id != attempt or at.tzinfo is None:
            return False
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT task_id,revision,worker_id,state,deadline,action_expires_at,claim_operation,claim_target,claim_digest FROM execution WHERE attempt_id=?",
                             (str(attempt),)).fetchone()
            if not row or row[3] != "CLAIMED":
                db.rollback()
                return False
            expected = (str(claim.task_id), claim.revision, str(claim.worker_id),
                        claim.expires_at.isoformat(), claim.action_expires_at.isoformat(),
                        claim.operation, str(claim.target), claim.parameters_digest)
            if row[:3] + row[4:] != expected or not at < claim.expires_at or not at < claim.action_expires_at:
                db.rollback()
                return False
            changed = db.execute("UPDATE execution SET state='STARTED' WHERE attempt_id=? AND state='CLAIMED' AND deadline=?",
                                 (str(attempt), claim.expires_at.isoformat())).rowcount
            if changed:
                db.execute("INSERT INTO journal_audit(attempt_id,operation,occurred_at,detail_code) VALUES(?,?,?,?)",
                           (str(attempt), "STARTED", at.isoformat(), "FRESH_CLAIM_EFFECT_FENCE"))
            db.commit()
            return changed == 1

    def state(self, attempt: UUID) -> str | None:
        with closing(self._connect()) as db:
            row = db.execute("SELECT state FROM execution WHERE attempt_id=?", (str(attempt),)).fetchone()
            return row[0] if row else None

    def record_result(self, attempt: UUID, state: str, at: str) -> str:
        codes = {"COMPLETED": ("SUCCEEDED", "COMPLETED"),
                 "FAILED": ("FAILED", "CONFIRMED_FAILURE"),
                 "REFUSED": ("REFUSED", "REFUSED"),
                 "UNCERTAIN": ("UNCERTAIN", "EXTERNAL_EFFECT_UNCONFIRMED")}
        if state not in codes:
            raise ValueError("invalid execution result")
        outcome_name, code = codes[state]
        instant = datetime.fromisoformat(at)
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT task_id,revision,worker_id,run_id,event_id,state,result_envelope FROM execution WHERE attempt_id=?",
                             (str(attempt),)).fetchone()
            if not row:
                db.rollback()
                raise KeyError("unknown execution")
            if row[6] is not None:
                if row[5] != state:
                    db.rollback()
                    raise ValueError("conflicting result for execution")
                db.commit()
                return row[6]
            if row[5] not in ({"CLAIMED", "STARTED"} if state == "REFUSED" else {"STARTED"}):
                db.rollback()
                raise ValueError("execution is not result eligible")
            event_id = str(uuid5(attempt, f"desktop-result-v1:{state}:{code}"))
            record = ExecutionResult(
                eventId=event_id, eventType="desktop.execution-reported", schemaVersion=1,
                occurredAt=instant, producer="desktop-automation", correlationId=UUID(row[3]),
                causationId=UUID(row[4]), aggregateId=UUID(row[0]),
                payload=ResultPayload(attemptId=attempt, outcome=Outcome(outcome_name), code=code),
            )
            envelope = record.model_dump_json(by_alias=True)
            changed = db.execute(
                "UPDATE execution SET state=?,result_code=?,result_event_id=?,result_envelope=? WHERE attempt_id=? AND state=? AND result_envelope IS NULL",
                (state, code, event_id, envelope, str(attempt), row[5]),
            ).rowcount
            if changed != 1:
                db.rollback()
                raise RuntimeError("execution result raced")
            db.execute("INSERT INTO journal_audit(attempt_id,operation,occurred_at,detail_code) VALUES(?,?,?,?)",
                       (str(attempt), state, at, code))
            db.commit()
            return envelope

    def result_envelope(self, attempt: UUID) -> str | None:
        with closing(self._connect()) as db:
            row = db.execute("SELECT result_envelope FROM execution WHERE attempt_id=?", (str(attempt),)).fetchone()
            return row[0] if row else None

    def pending_results(self) -> list[tuple[UUID, str]]:
        with closing(self._connect()) as db:
            rows = db.execute("SELECT attempt_id,result_envelope FROM execution WHERE result_envelope IS NOT NULL AND result_published_at IS NULL ORDER BY rowid").fetchall()
            return [(UUID(attempt), envelope) for attempt, envelope in rows]

    def mark_result_published(self, attempt: UUID, event_id: str, at: str) -> bool:
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("UPDATE execution SET result_published_at=? WHERE attempt_id=? AND result_event_id=? AND result_envelope IS NOT NULL AND result_published_at IS NULL",
                             (at, str(attempt), event_id)).rowcount
            if row:
                db.execute("INSERT INTO journal_audit(attempt_id,operation,occurred_at,detail_code) VALUES(?,?,?,?)",
                           (str(attempt), "RESULT_PUBLISHED", at, "BROKER_ACKNOWLEDGED"))
            db.commit()
            return row == 1

    def quarantine(self, topic: str, key: bytes, body: bytes, reason: str, at: str) -> bool:
        if reason not in {"MALFORMED_REQUEST", "UNTRUSTED_TOPIC", "WORKER_BINDING_REJECTED"}:
            raise ValueError("invalid quarantine reason")
        topic_bytes = topic.encode("utf-8", errors="replace")
        key_bytes = key if isinstance(key, bytes) else b""
        body_bytes = body if isinstance(body, bytes) else b""
        fingerprint = hashlib.sha256(len(topic_bytes).to_bytes(4, "big") + topic_bytes
                                     + len(key_bytes).to_bytes(8, "big") + key_bytes + body_bytes).hexdigest()
        with closing(self._connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("INSERT INTO rejected_delivery(fingerprint,topic_digest,key_digest,reason_code,occurred_at) VALUES(?,?,?,?,?) ON CONFLICT(fingerprint) DO NOTHING",
                       (fingerprint, hashlib.sha256(topic_bytes).hexdigest(), hashlib.sha256(key_bytes).hexdigest(), reason, at))
            db.commit()
        return True

    def recoverable(self) -> list[tuple[UUID, str]]:
        """Expose local rows for reconciliation only; never returns authority to resume an effect."""
        with closing(self._connect()) as db:
            rows = db.execute("SELECT attempt_id,state FROM execution WHERE state IN ('RECEIVED','CLAIMED','STARTED','UNCERTAIN') ORDER BY rowid").fetchall()
            return [(UUID(attempt), state) for attempt, state in rows]
