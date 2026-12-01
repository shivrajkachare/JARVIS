
import os

KAFKA_BOOTSTRAP_SERVERS = os.getenv(
    "KAFKA_BOOTSTRAP_SERVERS",
    "127.0.0.1:9092"
)

KAFKA_TOPIC = os.getenv(
    "KAFKA_TOPIC",
    "jarvis.poc.test"
)

KAFKA_GROUP_ID = os.getenv(
    "KAFKA_GROUP_ID",
    "jarvis-python-poc"
)

PRODUCER_CONFIG = {
    "bootstrap.servers": KAFKA_BOOTSTRAP_SERVERS,
    "acks": "all",
    "enable.idempotence": True,
    "message.timeout.ms": 10000
}

CONSUMER_CONFIG = {
    "bootstrap.servers": KAFKA_BOOTSTRAP_SERVERS,
    "group.id": KAFKA_GROUP_ID,
    "auto.offset.reset": "earliest",
    "enable.auto.commit": False
}
