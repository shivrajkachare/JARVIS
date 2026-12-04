import asyncio
from contextlib import asynccontextmanager
from types import SimpleNamespace
from uuid import uuid4

import pytest

from ai_intelligence.generation_journal import PostgresJournal, State
from security_contracts.delegation import Grant


def test_postgres_grant_audit_and_reservation_use_one_transaction():
    async def run():
        ids = [str(uuid4()) for _ in range(7)]
        grant = Grant(*ids[:3], "next-bff", "assistant-conversation", "ai-intelligence",
                      "generation.create", ids[3], 2_000_000_000)
        fingerprint = b"f" * 32
        writes = []

        class Connection:
            active = False
            fail_execution = True
            grant_exists = False
            dispatched = False
            outcomes = []

            @asynccontextmanager
            async def transaction(self):
                assert not self.active
                self.active = True
                try:
                    yield
                except RuntimeError:
                    self.outcomes.append("rollback")
                    raise
                else:
                    self.outcomes.append("commit")
                finally:
                    self.active = False

            async def execute(self, sql, args):
                assert self.active
                writes.append(sql)
                if "generation_grant_audit" in sql:
                    assert "ON CONFLICT (grant_id) DO NOTHING" in sql
                    assert "clock_timestamp()" in sql
                    assert grant.session == str(args[2])
                    return SimpleNamespace(rowcount=0 if self.grant_exists else 1)
                if "generation_conversation" in sql:
                    async def fetchone():
                        assert "FOR UPDATE" in sql
                        return (None,)
                    return SimpleNamespace(rowcount=1, fetchone=fetchone)
                assert "generation_execution" in sql
                if self.fail_execution:
                    raise RuntimeError("fixture SQL failure")
                if "INSERT" in sql:
                    assert "ON CONFLICT (subject_id, conversation_id, message_id) DO NOTHING" in sql
                    assert args[-2] == fingerprint
                else:
                    assert "AND claim_id = %s" in sql and "AND completed_at IS NULL" in sql
                    assert "synthetic reply" not in sql
                    if "SET dispatched_at" in sql:
                        assert "AND dispatched_at IS NULL" in sql
                        if self.dispatched:
                            return SimpleNamespace(rowcount=0)
                        self.dispatched = True
                return SimpleNamespace(rowcount=1)

        conn = Connection()

        @asynccontextmanager
        async def connect():
            yield conn
            assert not conn.active

        journal = PostgresJournal(connect)
        with pytest.raises(RuntimeError, match="fixture SQL failure"):
            await journal.reserve(grant, *ids[4:6], fingerprint, ids[6])
        assert conn.outcomes == ["rollback"] and len(writes) == 4
        conn.fail_execution = False
        result = await journal.reserve(grant, *ids[4:6], fingerprint, ids[6])
        assert result.state is State.RESERVED
        assert conn.outcomes[-1] == "commit" and len(writes) == 8
        assert await journal.begin_dispatch(grant, ids[4], ids[6])
        assert not await journal.begin_dispatch(grant, ids[4], ids[6])
        assert await journal.complete(grant, ids[4], ids[6], "synthetic reply")
        conn.grant_exists = True
        assert (await journal.reserve(grant, *ids[4:6], fingerprint, ids[6])).state is State.GRANT_REJECTED
        assert len(writes) == 18

    asyncio.run(run())


def test_invalidation_and_operator_reconciliation_are_transactional():
    async def run():
        operations = []
        invalidated = False

        class Connection:
            active = False

            @asynccontextmanager
            async def transaction(self):
                self.active = True
                try:
                    yield
                finally:
                    self.active = False

            async def execute(self, sql, args):
                nonlocal invalidated
                assert self.active
                operation = " ".join(sql.split()).split()[0]
                operations.append(operation)
                if operation == "SELECT":
                    async def fetchone():
                        return (1 if invalidated else None,)
                    return SimpleNamespace(fetchone=fetchone)
                if "SET invalidated_at" in sql:
                    invalidated = True
                if "generation_resolution" in sql:
                    assert len(args) == 3
                    assert "ON CONFLICT (execution_id) DO NOTHING" in sql
                return SimpleNamespace(rowcount=1)

        @asynccontextmanager
        async def connect():
            yield Connection()

        journal = PostgresJournal(connect)
        assert await journal.abandon(str(uuid4()), str(uuid4()), str(uuid4()))
        assert operations == ["UPDATE", "INSERT"]
        conversation = str(uuid4())
        await journal.invalidate(conversation)
        assert operations[-4:] == ["INSERT", "SELECT", "UPDATE", "DELETE"]
        await journal.invalidate(conversation)
        assert operations[-2:] == ["INSERT", "SELECT"]

    asyncio.run(run())
