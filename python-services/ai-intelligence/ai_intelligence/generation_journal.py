from dataclasses import dataclass, field
from enum import Enum, auto
from typing import Protocol
from uuid import UUID

from security_contracts.delegation import Grant


class State(Enum):
    RESERVED = auto()
    COMPLETED = auto()
    CONFLICT = auto()
    GRANT_REJECTED = auto()


@dataclass(frozen=True)
class Decision:
    state: State
    text: str | None = field(default=None, repr=False)


class Journal(Protocol):
    async def reserve(self, grant: Grant, message: str, correlation: str,
                      fingerprint: bytes, claim: str) -> Decision: ...

    async def complete(self, grant: Grant, message: str, claim: str, text: str) -> bool: ...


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
            cursor = await connection.execute("""
                INSERT INTO ai_intelligence.generation_execution
                    (subject_id, conversation_id, message_id, fingerprint, claim_id)
                VALUES (%s, %s, %s, %s, %s)
                ON CONFLICT (subject_id, conversation_id, message_id) DO NOTHING
                """, (subject, conversation, message_id, fingerprint, UUID(claim)))
            if cursor.rowcount == 1:
                return Decision(State.RESERVED)
            cursor = await connection.execute("""
                SELECT fingerprint, completed_at, response_text FROM ai_intelligence.generation_execution
                WHERE subject_id = %s AND conversation_id = %s AND message_id = %s
                """, (subject, conversation, message_id))
            row = await cursor.fetchone()
            if row and row[0] == fingerprint and row[1] is not None:
                return Decision(State.COMPLETED, row[2])
            return Decision(State.CONFLICT)

    async def complete(self, grant: Grant, message: str, claim: str, text: str) -> bool:
        async with self._connect() as connection, connection.transaction():
            cursor = await connection.execute("""
                UPDATE ai_intelligence.generation_execution
                SET completed_at = statement_timestamp(), response_text = %s
                WHERE subject_id = %s AND conversation_id = %s AND message_id = %s AND claim_id = %s
                  AND completed_at IS NULL AND clock_timestamp() < to_timestamp(%s)
                """, (text, UUID(grant.subject), UUID(grant.resource), UUID(message), UUID(claim), grant.expires))
            return cursor.rowcount == 1
