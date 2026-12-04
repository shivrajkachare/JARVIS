import asyncio
from pathlib import Path
from types import SimpleNamespace

import pytest
from confluent_kafka import TopicPartition

from ai_intelligence.conversation_deletions import GROUP, TOPIC, Result
from ai_intelligence.kafka_deletions import _consume, consumer_settings
from test_conversation_deletions import event, record


def test_mtls_settings_require_provisioned_files():
    path = Path(__file__).resolve()
    with pytest.raises(ValueError):
        consumer_settings("broker:9093", path, path, Path("missing.key"))
    settings = consumer_settings("broker:9093", path, path, path)
    assert settings["security.protocol"] == "ssl"
    assert settings["enable.ssl.certificate.verification"]
    assert settings["ssl.endpoint.identification.algorithm"] == "https"
    assert settings["group.id"] == GROUP
    assert settings["auto.offset.reset"] == "error"
    assert not settings["enable.auto.commit"] and not settings["enable.auto.offset.store"]
    assert not settings["allow.auto.create.topics"]


@pytest.mark.parametrize("scenario, expected, commits", [
    ("replay", None, [13, 16]),
    ("invalid", Result.INVALID, []),
    ("lost", Result.ASSIGNMENT_LOST, []),
    ("unconfirmed", Result.OFFSET_UNCONFIRMED, [13]),
])
def test_worker_orders_durability_and_commit_and_closes(scenario, expected, commits):
    async def run():
        stop = asyncio.Event()
        body = event()
        first = record(body)
        second = record(body, offset=15)
        durable, quarantined, committed = set(), [], []
        polled = []

        class Store:
            async def apply_deletion(self, deletion, partition, offset):
                durable.add(deletion.eventId)
                if scenario == "lost":
                    consumer.lost(consumer, [TopicPartition(TOPIC, 0)])

            async def quarantine_deletion(self, partition, offset, reason):
                quarantined.append((partition, offset, reason))

        class Broker:
            closed = False

            def subscribe(self, topics, *, on_revoke, on_lost):
                assert topics == [TOPIC]
                self.lost = on_lost

            def poll(self, timeout):
                polled.append(timeout)
                if len(polled) == 3:
                    stop.set()
                    return None
                delivered = first if len(polled) == 1 else second
                return SimpleNamespace(error=lambda: None, topic=lambda: delivered.topic,
                                       partition=lambda: delivered.partition, offset=lambda: delivered.offset,
                                       key=lambda: delivered.key,
                                       value=lambda: b"invalid" if scenario == "invalid" else delivered.value)

            def assignment(self):
                return [TopicPartition(TOPIC, 0)]

            def commit(self, *, offsets: list, asynchronous: bool):
                assert not asynchronous and durable == {body["eventId"]}
                next_offset, = offsets
                committed.append(next_offset.offset)
                return [] if scenario == "unconfirmed" else offsets

            def close(self):
                self.closed = True

        consumer = Broker()
        assert await _consume(consumer, Store(), stop) is expected
        assert consumer.closed and committed == commits
        assert len(polled) == (3 if scenario == "replay" else 1)
        assert quarantined == ([(0, 12, "INVALID")] if scenario == "invalid" else [])

    asyncio.run(run())
