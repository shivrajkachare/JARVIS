import asyncio
import copy
import json
from contextlib import asynccontextmanager
from dataclasses import replace
from pathlib import Path
from types import SimpleNamespace
from uuid import UUID, uuid4

import pytest
from psycopg import OperationalError

from ai_intelligence.conversation_deletions import MAX_REVISION, TOPIC, DeletionConsumer, Record, Result
from ai_intelligence.generation_journal import PostgresJournal


def event(conversation=None, revision=7):
    return {
        "eventId": str(uuid4()), "eventType": "conversation.memory-source-invalidated", "schemaVersion": 1,
        "occurredAt": "2026-12-02T12:00:00.123456789Z", "producer": "assistant-conversation",
        "correlationId": str(uuid4()), "causationId": None, "aggregateId": conversation or str(uuid4()),
        "payload": {"sourceRevision": revision, "sourceScopeId": str(uuid4()), "reason": "DELETED"},
    }


def record(body, offset=12):
    return Record(TOPIC, 0, offset, body["aggregateId"].encode(), json.dumps(body).encode())


class BrokerFixture:
    def __init__(self):
        self.offsets = []
        self.active = True
        self.confirm = True
        self.before_commit = lambda: None

    def current(self):
        return self.active

    async def commit_if_current(self, offset):
        self.before_commit()
        if not self.active:
            return False
        assert offset.topic == TOPIC and offset.partition == 0
        self.offsets.append(offset.offset)
        return self.confirm


class PostgresFixture:
    """Models committed versus tentative changes across the journal's transaction boundary."""

    def __init__(self):
        self.receipts = {}
        self.barriers = {}
        self.executions = {}
        self.purges = 0
        self.fail_purge = False
        self.lose_commit = False
        self.active = False

    @asynccontextmanager
    async def connect(self):
        yield self

    @asynccontextmanager
    async def transaction(self):
        assert not self.active
        self.active = True
        previous = copy.deepcopy((self.receipts, self.barriers, self.executions, self.purges))
        try:
            yield
        except BaseException:
            self.receipts, self.barriers, self.executions, self.purges = previous
            raise
        finally:
            self.active = False
        if self.lose_commit:
            self.lose_commit = False
            raise OperationalError("private ambiguous outcome")

    async def execute(self, sql, params):
        assert self.active
        sql = " ".join(sql.split())
        count, row = 1, None
        if sql.startswith("INSERT INTO ai_intelligence.generation_deletion_audit"):
            event_id, conversation, revision = params[:3]
            if event_id in self.receipts or any(item[1:3] == (conversation, revision) for item in self.receipts.values()):
                count = 0
            else:
                self.receipts[event_id] = params
        elif sql.startswith("SELECT fingerprint FROM"):
            item = self.receipts.get(params[0])
            row = (item[-1],) if item else None
        elif sql.startswith("INSERT INTO ai_intelligence.generation_conversation"):
            self.barriers.setdefault(params[0], [None, None])
        elif sql.startswith("SELECT invalidated_at"):
            assert sql.endswith("FOR UPDATE")
            row = (self.barriers[params[0]][0],)
        elif "SET invalidated_at" in sql:
            self.barriers[params[0]][0] = True
        elif sql.startswith("DELETE FROM ai_intelligence.generation_execution"):
            if self.fail_purge:
                raise OperationalError("private SQL detail")
            self.executions.pop(params[0], None)
            self.purges += 1
        elif "SET deletion_revision" in sql:
            revision, conversation, _ = params
            assert "deletion_revision IS NULL OR deletion_revision < %s" in sql
            old = self.barriers[conversation][1]
            self.barriers[conversation][1] = max(old or 0, revision)
        else:
            pytest.fail("Unexpected statement, including stale execution completion")

        async def fetchone():
            return row

        return SimpleNamespace(rowcount=count, fetchone=fetchone)


def test_event_shape_and_durable_redelivery():
    async def run():
        db, broker = PostgresFixture(), BrokerFixture()
        journal = PostgresJournal(db.connect)
        worker = DeletionConsumer(journal, broker, 0, 12)
        body = event(revision=MAX_REVISION)
        schema = json.loads((Path(__file__).resolve().parents[3] / "backend/assistant-conversation/src/main/resources/"
                             "contracts/conversation-deletion-invalidation-v1.schema.json").read_text(encoding="utf-8"))
        parsed = DeletionConsumer._decode(record(body))
        assert set(parsed.model_dump()) == set(schema["required"])
        assert set(parsed.model_dump()["payload"]) == set(schema["properties"]["payload"]["required"])
        conversation = parsed.aggregateId
        key = UUID(conversation)
        db.executions[key] = "previous reply"
        db.lose_commit = True
        broker.before_commit = lambda: assert_deleted(db, key)
        assert await worker.process(record(body)) is Result.APPLIED
        assert await worker.process(record(body, 13)) is Result.APPLIED
        lower = event(conversation, 1)
        assert await worker.process(record(lower, 14)) is Result.APPLIED
        assert db.purges == 1 and len(db.receipts) == 2
        assert db.barriers[key][1] == MAX_REVISION and broker.offsets == [13, 14, 15]
        assert not await journal.complete(SimpleNamespace(resource=conversation), str(uuid4()), str(uuid4()), "late reply")
        assert await worker.process(record(body | {"correlationId": str(uuid4())}, 15)) is Result.CONFLICT
        assert await worker.process(record(event(conversation, MAX_REVISION), 15)) is Result.CONFLICT
        assert broker.offsets == [13, 14, 15]
    asyncio.run(run())


def assert_deleted(db, key):
    assert not db.active and len(db.receipts) >= 1
    assert db.barriers[key][0] and key not in db.executions


def test_store_failure_rolls_back_and_offset_failure_replays_without_repeating_purge(caplog):
    async def run():
        db, broker = PostgresFixture(), BrokerFixture()
        worker = DeletionConsumer(PostgresJournal(db.connect), broker, 0, 12)
        deletion = record(event())
        db.fail_purge = True
        assert await worker.process(deletion) is Result.STORE_UNAVAILABLE
        assert not db.barriers and not db.receipts and not broker.offsets
        db.fail_purge = False
        broker.confirm = False
        assert await worker.process(deletion) is Result.OFFSET_UNCONFIRMED
        assert db.purges == 1
        assert await worker.process(replace(deletion, offset=13)) is Result.WRONG_POSITION
        broker.confirm = True
        assert await worker.process(deletion) is Result.APPLIED
        assert db.purges == 1 and broker.offsets == [13, 13]
        assert "private SQL detail" not in caplog.text
    asyncio.run(run())


@pytest.mark.parametrize("mutate", [
    lambda r: replace(r, key=b"0" * 36),
    lambda r: replace(r, value=None),
    lambda r: replace(r, value=b"x" * 16_385),
    lambda r: replace(r, value=b"{\"private-input\":"),
    lambda r: replace(r, value=r.value.replace(b'"schemaVersion": 1', b'"schemaVersion": true')),
    lambda r: replace(r, value=r.value.replace(b'"sourceRevision": 7', b'"sourceRevision": 0')),
    lambda r: replace(r, value=r.value.replace(b'"sourceRevision": 7', b'"sourceRevision": 9007199254740992')),
    lambda r: replace(r, value=r.value.replace(b'"sourceRevision": 7', b'"sourceRevision": 7.0')),
    lambda r: replace(r, value=r.value.replace(b'"schemaVersion": 1', b'"schemaVersion": 1, "schemaVersion": 1')),
    lambda r: replace(r, value=r.value.replace(b'"reason": "DELETED"', b'"reason": "DELETED", "text": "private-input"')),
])
def test_invalid_records_hold_position_without_audit_or_raw_logging(mutate, caplog):
    async def run():
        db, broker = PostgresFixture(), BrokerFixture()
        worker = DeletionConsumer(PostgresJournal(db.connect), broker, 0, 12)
        good = record(event())
        assert await worker.process(mutate(good)) is Result.INVALID
        assert await worker.process(replace(good, offset=13)) is Result.WRONG_POSITION
        assert not db.receipts and not broker.offsets and "private-input" not in caplog.text
    asyncio.run(run())


def test_timeout_and_revocation_keep_the_unfinished_prefix():
    async def run():
        broker = BrokerFixture()
        entered = asyncio.Event()
        item = record(event())

        class Store:
            async def apply_deletion(self, *args):
                entered.set()
                await asyncio.Future()

        worker = DeletionConsumer(Store(), broker, 0, 12, timeout=0.05)
        pending = asyncio.create_task(worker.process(item))
        await asyncio.wait_for(entered.wait(), 0.2)
        assert await worker.process(item) is Result.BUSY
        assert await pending is Result.STORE_UNAVAILABLE
        assert not broker.offsets

        class Revoked:
            async def apply_deletion(self, *args):
                broker.active = False

        assert await DeletionConsumer(Revoked(), broker, 0, 12).process(item) is Result.ASSIGNMENT_LOST
        assert not broker.offsets
    asyncio.run(run())


def test_failed_kafka_poll_is_never_a_record():
    with pytest.raises(ValueError, match="No Kafka record available"):
        Record.from_message(SimpleNamespace(error=lambda: "private broker diagnostic"))
