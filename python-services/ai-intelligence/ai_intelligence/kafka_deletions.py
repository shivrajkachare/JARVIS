"""Explicit, unbound mTLS consumer for Assistant's conversation deletion stream."""

import asyncio
import logging
from pathlib import Path
from typing import Protocol

from confluent_kafka import Consumer, TopicPartition

from .conversation_deletions import GROUP, TOPIC, DeletionConsumer, Record, Result, Store

_LOG = logging.getLogger(__name__)


class DeletionStore(Store, Protocol):
    async def quarantine_deletion(self, partition: int, offset: int, reason: str) -> None: ...


def consumer_settings(bootstrap: str, ca: Path, certificate: Path, key: Path) -> dict:
    if not bootstrap.strip() or not all(path.is_absolute() and path.is_file() for path in (ca, certificate, key)):
        raise ValueError("Kafka mTLS requires a broker and provisioned TLS files")
    return {
        "bootstrap.servers": bootstrap,
        "client.id": "ai-intelligence",
        "group.id": GROUP,
        "security.protocol": "ssl",
        "ssl.ca.location": str(ca),
        "ssl.certificate.location": str(certificate),
        "ssl.key.location": str(key),
        "enable.ssl.certificate.verification": True,
        "ssl.endpoint.identification.algorithm": "https",
        "enable.auto.commit": False,
        "enable.auto.offset.store": False,
        "allow.auto.create.topics": False,
        "partition.assignment.strategy": "range",
        "auto.offset.reset": "error",
        "socket.timeout.ms": 3000,
        "reconnect.backoff.ms": 250,
        "reconnect.backoff.max.ms": 2000,
        "queued.min.messages": 1,
        "queued.max.messages.kbytes": 1024,
    }


class _Assignment:
    def __init__(self, consumer, partition: int, stop: asyncio.Event):
        self.consumer, self.partition, self.stop = consumer, partition, stop
        self.revoked = False

    def current(self) -> bool:
        return not self.revoked and not self.stop.is_set() and any(
            part.topic == TOPIC and part.partition == self.partition
            for part in self.consumer.assignment()
        )

    async def commit_if_current(self, next_offset: TopicPartition) -> bool:
        if not self.current():
            return False
        # A synchronous, explicit group commit lets the coordinator reject stale ownership.
        # No poll may deliver a later record while this record is in flight.
        response = self.consumer.commit(offsets=[next_offset], asynchronous=False)
        return self.current() and bool(response) and len(response) == 1 and (
            response[0].topic == next_offset.topic
            and response[0].partition == next_offset.partition
            and response[0].offset == next_offset.offset
            and response[0].error is None
        )


async def run_deletions(store: DeletionStore, stop: asyncio.Event, *, bootstrap: str,
                        ca: Path, certificate: Path, key: Path) -> Result | None:
    """Run on a dedicated worker loop. Return a hold reason or None on graceful stop."""
    if stop.is_set():
        return None
    consumer = Consumer(consumer_settings(bootstrap, ca, certificate, key))
    return await _consume(consumer, store, stop)


async def _consume(consumer, store: DeletionStore, stop: asyncio.Event) -> Result | None:
    assignment = None

    def revoke(_consumer, _partitions):
        if assignment is not None:
            assignment.revoked = True

    try:
        consumer.subscribe([TOPIC], on_revoke=revoke, on_lost=revoke)
        while not stop.is_set():
            message = consumer.poll(0.25)
            # Yield on idle polls so a stop callback can run on this event loop.
            await asyncio.sleep(0)
            if stop.is_set():
                return None
            if message is None:
                continue
            if message.error() is not None:
                _LOG.warning("Conversation Kafka poll failed")
                return Result.STORE_UNAVAILABLE
            record = Record.from_message(message)
            assignment = _Assignment(consumer, record.partition, stop)
            # Kafka may legitimately skip offsets. Use the record delivered by the assigned
            # consumer, and stop before polling again if its processing is unconfirmed.
            handler = DeletionConsumer(store, assignment, record.partition, record.offset)
            result = await handler.process(record)
            if result in (Result.INVALID, Result.CONFLICT):
                try:
                    async with asyncio.timeout(3):
                        await store.quarantine_deletion(record.partition, record.offset, result.name)
                except Exception:
                    _LOG.warning("Conversation Kafka quarantine unavailable partition=%d offset=%d",
                                 record.partition, record.offset)
                    return Result.STORE_UNAVAILABLE
            if result is not Result.APPLIED:
                return result
    finally:
        consumer.close()
    return None
