from dataclasses import dataclass, field
from enum import Enum, auto
from hashlib import sha256
from typing import Protocol
from uuid import UUID

from security_contracts.delegation import Grant

from .conversation_deletions import Conflict, Deletion


class State(Enum):
    RESERVED = auto()
    COMPLETED = auto()
    CONFLICT = auto()
    PENDING = auto()
    HELD = auto()
    INVALIDATED = auto()
    GRANT_REJECTED = auto()


@dataclass(frozen=True)
class Decision:
    state: State
    text: str | None = field(default=None, repr=False)


class Journal(Protocol):
    async def reserve(self, grant: Grant, message: str, correlation: str,
                      fingerprint: bytes, claim: str) -> Decision: ...

    async def complete(self, grant: Grant, message: str, claim: str, text: str) -> bool: ...

    async def begin_dispatch(self, grant: Grant, message: str, claim: str) -> bool: ...

    async def hold(self, claim: str) -> None: ...

    async def invalidated(self, conversation: str) -> bool: ...


class PostgresJournal:
    """Requires an async Psycopg-compatible connection context for the AI-owned database."""

    def __init__(self, connect):
        self._connect = connect

    async def reserve(self, grant: Grant, message: str, correlation: str,
                      fingerprint: bytes, claim: str) -> Decision:
        subject, conversation, message_id = map(UUID, (grant.subject, grant.resource, message))
        async with self._connect() as connection, connection.transaction():
            cursor = await connection.execute("""
                INSERT INTO ai_intelligence.generation_grant_audit
                    (grant_id, subject_id, session_id, client_id, caller, audience, operation,
                     conversation_id, message_id, correlation_id, expires_at)
                SELECT %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, to_timestamp(%s)
                WHERE clock_timestamp() < to_timestamp(%s)
                ON CONFLICT (grant_id) DO NOTHING
                """, (UUID(grant.token_id), subject, UUID(grant.session), grant.client, grant.actor, grant.audience,
                      grant.operation, conversation, message_id, UUID(correlation), grant.expires, grant.expires))
            if cursor.rowcount != 1:
                return Decision(State.GRANT_REJECTED)
            if not await self._lock_conversation(connection, conversation):
                return Decision(State.INVALIDATED)
            cursor = await connection.execute("""
                INSERT INTO ai_intelligence.generation_execution
                    (subject_id, conversation_id, message_id, fingerprint, claim_id)
                VALUES (%s, %s, %s, %s, %s)
                ON CONFLICT (subject_id, conversation_id, message_id) DO NOTHING
                """, (subject, conversation, message_id, fingerprint, UUID(claim)))
            if cursor.rowcount == 1:
                return Decision(State.RESERVED)
            cursor = await connection.execute("""
                SELECT fingerprint, completed_at, response_text,
                       held_at IS NOT NULL OR created_at <= clock_timestamp() - interval '30 seconds'
                FROM ai_intelligence.generation_execution
                WHERE subject_id = %s AND conversation_id = %s AND message_id = %s
                """, (subject, conversation, message_id))
            row = await cursor.fetchone()
            if not row or row[0] != fingerprint:
                return Decision(State.CONFLICT)
            if row[1] is not None:
                return Decision(State.COMPLETED, row[2])
            return Decision(State.HELD if row[3] else State.PENDING)

    async def complete(self, grant: Grant, message: str, claim: str, text: str) -> bool:
        async with self._connect() as connection, connection.transaction():
            if not await self._lock_conversation(connection, UUID(grant.resource)):
                return False
            cursor = await connection.execute("""
                UPDATE ai_intelligence.generation_execution
                SET completed_at = statement_timestamp(), response_text = %s
                WHERE subject_id = %s AND conversation_id = %s AND message_id = %s AND claim_id = %s
                  AND dispatched_at IS NOT NULL AND held_at IS NULL AND completed_at IS NULL
                  AND created_at > clock_timestamp() - interval '30 seconds'
                  AND clock_timestamp() < to_timestamp(%s)
                """, (text, UUID(grant.subject), UUID(grant.resource), UUID(message), UUID(claim), grant.expires))
            return cursor.rowcount == 1

    async def begin_dispatch(self, grant: Grant, message: str, claim: str) -> bool:
        async with self._connect() as connection, connection.transaction():
            if not await self._lock_conversation(connection, UUID(grant.resource)):
                return False
            cursor = await connection.execute("""
                UPDATE ai_intelligence.generation_execution
                SET dispatched_at = statement_timestamp()
                WHERE subject_id = %s AND conversation_id = %s AND message_id = %s AND claim_id = %s
                  AND dispatched_at IS NULL AND completed_at IS NULL AND held_at IS NULL
                  AND created_at > clock_timestamp() - interval '30 seconds'
                  AND clock_timestamp() < to_timestamp(%s)
                """, (UUID(grant.subject), UUID(grant.resource), UUID(message), UUID(claim), grant.expires))
            return cursor.rowcount == 1

    async def hold(self, claim: str) -> None:
        async with self._connect() as connection, connection.transaction():
            await connection.execute("""
                UPDATE ai_intelligence.generation_execution SET held_at = statement_timestamp()
                WHERE claim_id = %s AND completed_at IS NULL AND held_at IS NULL
                """, (UUID(claim),))

    async def invalidated(self, conversation: str) -> bool:
        async with self._connect() as connection, connection.transaction():
            cursor = await connection.execute("""
                SELECT 1 FROM ai_intelligence.generation_conversation
                WHERE conversation_id = %s AND invalidated_at IS NOT NULL
                """, (UUID(conversation),))
            return await cursor.fetchone() is not None

    async def invalidate(self, conversation: str) -> None:
        """Apply an already-validated deletion event. Safe to repeat before acknowledging delivery."""
        key = UUID(conversation)
        async with self._connect() as connection, connection.transaction():
            if not await self._lock_conversation(connection, key):
                return
            await self._invalidate_locked(connection, key)

    async def apply_deletion(self, event: Deletion, partition: int, offset: int) -> None:
        """Atomically record the event receipt, its audit and the terminal conversation barrier."""
        key, event_id = UUID(event.aggregateId), UUID(event.eventId)
        revision = event.payload.sourceRevision
        fingerprint = sha256(event.model_dump_json().encode("utf-8")).digest()
        async with self._connect() as connection, connection.transaction():
            cursor = await connection.execute("""
                INSERT INTO ai_intelligence.generation_deletion_audit
                    (event_id, conversation_id, source_revision, source_scope_id, correlation_id,
                     broker_partition, broker_offset, fingerprint)
                VALUES (%s, %s, %s, %s, %s, %s, %s, %s) ON CONFLICT DO NOTHING
                """, (event_id, key, revision, UUID(event.payload.sourceScopeId), UUID(event.correlationId),
                      partition, offset, fingerprint))
            if cursor.rowcount != 1:
                cursor = await connection.execute("""
                    SELECT fingerprint FROM ai_intelligence.generation_deletion_audit WHERE event_id = %s
                    """, (event_id,))
                if await cursor.fetchone() != (fingerprint,):
                    raise Conflict()
                return
            if await self._lock_conversation(connection, key):
                await self._invalidate_locked(connection, key)
            await connection.execute("""
                UPDATE ai_intelligence.generation_conversation SET deletion_revision = %s
                WHERE conversation_id = %s AND (deletion_revision IS NULL OR deletion_revision < %s)
                """, (revision, key, revision))

    @staticmethod
    async def _invalidate_locked(connection, key: UUID) -> None:
        await connection.execute("""
            UPDATE ai_intelligence.generation_conversation SET invalidated_at = statement_timestamp()
            WHERE conversation_id = %s
            """, (key,))
        await connection.execute("""
            DELETE FROM ai_intelligence.generation_execution WHERE conversation_id = %s
            """, (key,))

    async def quarantine_deletion(self, partition: int, offset: int, reason: str) -> None:
        async with self._connect() as connection, connection.transaction():
            await connection.execute("""
                INSERT INTO ai_intelligence.conversation_deletion_quarantine
                    (broker_partition, broker_offset, reason)
                VALUES (%s, %s, %s) ON CONFLICT DO NOTHING
                """, (partition, offset, reason))

    async def abandon(self, execution_id: str, operator_id: str, evidence_id: str) -> bool:
        """Operator-only reconciliation using a separate connection role. It never releases a claim for retry."""
        async with self._connect() as connection, connection.transaction():
            cursor = await connection.execute("""
                UPDATE ai_intelligence.generation_execution SET held_at = COALESCE(held_at, statement_timestamp())
                WHERE claim_id = %s AND completed_at IS NULL
                  AND created_at <= clock_timestamp() - interval '30 seconds'
                """, (UUID(execution_id),))
            if cursor.rowcount != 1:
                return False
            audit = await connection.execute("""
                INSERT INTO ai_intelligence.generation_resolution (execution_id, operator_id, evidence_id)
                VALUES (%s, %s, %s) ON CONFLICT (execution_id) DO NOTHING
                """, (UUID(execution_id), UUID(operator_id), UUID(evidence_id)))
            return audit.rowcount == 1

    @staticmethod
    async def _lock_conversation(connection, key: UUID) -> bool:
        # All canonical changes share this row lock, including the first delete for an unseen conversation.
        await connection.execute("""
            INSERT INTO ai_intelligence.generation_conversation (conversation_id)
            VALUES (%s) ON CONFLICT (conversation_id) DO NOTHING
            """, (key,))
        cursor = await connection.execute("""
            SELECT invalidated_at FROM ai_intelligence.generation_conversation
            WHERE conversation_id = %s FOR UPDATE
            """, (key,))
        row = await cursor.fetchone()
        return row is not None and row[0] is None
