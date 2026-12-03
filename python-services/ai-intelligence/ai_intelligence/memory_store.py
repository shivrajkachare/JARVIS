"""Unbound, reference-only PostgreSQL adapter. No authentication or content access."""
from uuid import UUID

from .memory_references import (
    MAX_RESULTS, MemoryReference, SourceReference, select_references,
)


class MemoryConflict(Exception):
    """A memory identifier was reused for a different reference."""


def _allowed(owner_id, source, allowed_sources):
    if type(source) is not SourceReference:
        raise ValueError("Invalid source reference")
    # Validate the entire authority input, even when there are no candidates.
    select_references(owner_id=owner_id, candidates=(), allowed_sources=allowed_sources,
                      deleted_conversations=frozenset())
    return source.owner_id == owner_id and source in allowed_sources


class PostgresMemoryReferences:
    """Use an AI-owned async connection with no preexisting transaction.

    The caller must provide current, independently authorized source scope.
    Returned references are candidates only; recheck source authority and
    deletion before use. No production wiring is provided by this module.
    """

    def __init__(self, connect):
        if not callable(connect):
            raise ValueError("Invalid connection factory")
        self._connect = connect

    async def put(self, *, owner_id: str, reference: MemoryReference,
                  allowed_sources: frozenset[SourceReference]) -> bool:
        if type(reference) is not MemoryReference:
            raise ValueError("Invalid memory reference")
        source = reference.source
        if not _allowed(owner_id, source, allowed_sources):
            return False
        key = UUID(source.conversation_id)
        values = (UUID(reference.memory_id), UUID(owner_id), key,
                  UUID(source.message_id), source.revision)
        async with self._connect() as connection, connection.transaction():
            # Same barrier and lock order as PostgresJournal._lock_conversation.
            await connection.execute("""
                INSERT INTO ai_intelligence.generation_conversation (conversation_id)
                VALUES (%s) ON CONFLICT (conversation_id) DO NOTHING
                """, (key,))
            cursor = await connection.execute("""
                SELECT invalidated_at FROM ai_intelligence.generation_conversation
                WHERE conversation_id = %s FOR UPDATE
                """, (key,))
            if await cursor.fetchone() != (None,):
                return False
            cursor = await connection.execute("""
                INSERT INTO ai_intelligence.memory_reference
                    (memory_id, owner_id, conversation_id, message_id, source_revision)
                VALUES (%s, %s, %s, %s, %s)
                ON CONFLICT (memory_id) DO NOTHING
                """, values)
            if cursor.rowcount == 1:
                return True
            cursor = await connection.execute("""
                SELECT 1 FROM ai_intelligence.memory_reference
                WHERE memory_id = %s AND owner_id = %s AND conversation_id = %s
                  AND message_id = %s AND source_revision = %s
                """, values)
            if await cursor.fetchone() != (1,):
                raise MemoryConflict("Conflicting memory identifier")
            return True

    async def list_for_source(self, *, owner_id: str, source: SourceReference,
                              allowed_sources: frozenset[SourceReference],
                              limit: int = 5) -> tuple[MemoryReference, ...]:
        if type(limit) is not int or not 1 <= limit <= MAX_RESULTS:
            raise ValueError("Invalid result limit")
        if not _allowed(owner_id, source, allowed_sources):
            return ()
        key = UUID(source.conversation_id)
        async with self._connect() as connection, connection.transaction():
            cursor = await connection.execute("""
                SELECT r.memory_id FROM ai_intelligence.memory_reference AS r
                JOIN ai_intelligence.generation_conversation AS c
                  ON c.conversation_id = r.conversation_id
                WHERE r.owner_id = %s AND r.conversation_id = %s
                  AND r.message_id = %s AND r.source_revision = %s
                  AND c.invalidated_at IS NULL
                ORDER BY r.memory_id LIMIT %s
                """, (UUID(owner_id), key, UUID(source.message_id), source.revision, limit))
            rows = await cursor.fetchall()
            return tuple(MemoryReference(str(row[0]), source) for row in rows)
