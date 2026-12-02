"""Unbound, serial Kafka handler for the approved content-free deletion event."""

import asyncio
import json
import logging
import random
from dataclasses import dataclass, field
from datetime import datetime
from enum import Enum, auto
from typing import Annotated, Literal, Protocol

from confluent_kafka import TopicPartition
from psycopg import OperationalError
from psycopg.errors import DeadlockDetected, SerializationFailure
from pydantic import BaseModel, ConfigDict, Field, field_validator

TOPIC = "jarvis.app.conversation.changes.v1"
GROUP = "jarvis.ai-intelligence.memory-projection.v1"
MAX_REVISION = 9_007_199_254_740_991
_LOG = logging.getLogger(__name__)
Identifier = Annotated[str, Field(pattern=r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")]


class _Strict(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid", frozen=True)


class _Payload(_Strict):
    sourceRevision: int = Field(ge=1, le=MAX_REVISION)
    sourceScopeId: Identifier
    reason: Literal["DELETED"]


class Deletion(_Strict):
    eventId: Identifier
    eventType: Literal["conversation.memory-source-invalidated"]
    schemaVersion: Literal[1]
    occurredAt: str = Field(pattern=r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?Z$")
    producer: Literal["assistant-conversation"]
    correlationId: Identifier
    causationId: None
    aggregateId: Identifier
    payload: _Payload

    @field_validator("schemaVersion", mode="before")
    @classmethod
    def strict_version(cls, value):
        if type(value) is not int:
            raise ValueError("Invalid schema version")
        return value

    @field_validator("occurredAt")
    @classmethod
    def valid_time(cls, value):
        datetime.fromisoformat(value)
        return value


class Conflict(Exception):
    """A known event or revision was reused with different semantics."""


class Store(Protocol):
    async def apply_deletion(self, event: Deletion, partition: int, offset: int) -> None:
        """Return only after the audit, receipt and any deletion effects commit."""


class Assignment(Protocol):
    def current(self) -> bool: ...

    async def commit_if_current(self, next_offset: TopicPartition) -> bool:
        """Fence revoked assignments and confirm the explicit broker commit. No automatic offsets."""


@dataclass(frozen=True)
class Record:
    topic: str
    partition: int
    offset: int
    key: bytes | None = field(repr=False)
    value: bytes | None = field(repr=False)

    @classmethod
    def from_message(cls, message):
        if message is None or message.error() is not None:
            raise ValueError("No Kafka record available")
        return cls(message.topic(), message.partition(), message.offset(), message.key(), message.value())


class Result(Enum):
    APPLIED = auto()
    INVALID = auto()
    CONFLICT = auto()
    STORE_UNAVAILABLE = auto()
    OFFSET_UNCONFIRMED = auto()
    ASSIGNMENT_LOST = auto()
    WRONG_POSITION = auto()
    BUSY = auto()


def _unique_fields(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Duplicate event field")
    return result


class DeletionConsumer:
    def __init__(self, store: Store, assignment: Assignment, partition: int, next_offset: int,
                 *, timeout: float = 3):
        if (type(partition) is not int or type(next_offset) is not int or not 0 <= partition < 2**31
                or not 0 <= next_offset < 2**63 - 1 or not 0 < timeout <= 5):
            raise ValueError("Invalid deletion consumer configuration")
        self._store, self._assignment = store, assignment
        self._partition, self._next_offset = partition, next_offset
        self._timeout, self._active = timeout, False

    async def process(self, record: Record) -> Result:
        if self._active:
            return Result.BUSY
        if (record.topic != TOPIC or type(record.partition) is not int or type(record.offset) is not int
                or record.partition != self._partition or record.offset != self._next_offset
                or record.offset >= 2**63 - 1):
            return Result.WRONG_POSITION
        self._active = True
        event = None
        durable = False
        try:
            async with asyncio.timeout(self._timeout):
                if not self._assignment.current():
                    return Result.ASSIGNMENT_LOST
                try:
                    event = self._decode(record)
                except (ValueError, RecursionError):
                    return self._warn(Result.INVALID, record, None)
                for attempt in range(3):
                    if not self._assignment.current():
                        return Result.ASSIGNMENT_LOST
                    try:
                        await self._store.apply_deletion(event, record.partition, record.offset)
                        durable = True
                        break
                    except Conflict:
                        return self._warn(Result.CONFLICT, record, event)
                    except (OperationalError, SerializationFailure, DeadlockDetected):
                        if attempt == 2:
                            return self._warn(Result.STORE_UNAVAILABLE, record, event)
                        await asyncio.sleep(0.05 * 2**attempt + random.uniform(0, 0.02))
                if not self._assignment.current():
                    return Result.ASSIGNMENT_LOST
                if await self._assignment.commit_if_current(TopicPartition(TOPIC, record.partition, record.offset + 1)) is not True:
                    return self._warn(Result.OFFSET_UNCONFIRMED, record, event)
                self._next_offset += 1
                return Result.APPLIED
        except Exception:
            # Driver and broker exceptions can contain private data. Keep the same offset for replay.
            status = Result.OFFSET_UNCONFIRMED if durable else Result.STORE_UNAVAILABLE
            return self._warn(status, record, event)
        finally:
            self._active = False

    @staticmethod
    def _decode(record: Record) -> Deletion:
        if (not isinstance(record.value, bytes) or not 0 < len(record.value) <= 16_384
                or not isinstance(record.key, bytes) or len(record.key) != 36):
            raise ValueError("Invalid conversation event")
        event = Deletion.model_validate(json.loads(record.value.decode("utf-8"), object_pairs_hook=_unique_fields))
        if record.key != event.aggregateId.encode("ascii"):
            raise ValueError("Invalid conversation key")
        return event

    @staticmethod
    def _warn(result, record, event):
        _LOG.warning("Conversation deletion %s partition=%d offset=%d event=%s correlation=%s",
                     result.name, record.partition, record.offset, event.eventId if event else None,
                     event.correlationId if event else None)
        return result
