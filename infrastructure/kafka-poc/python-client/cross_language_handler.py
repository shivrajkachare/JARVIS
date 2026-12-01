
import sys
import time
import uuid

from config import KAFKA_TOPIC
from producer import KafkaProducerService
from consumer import KafkaConsumerService


def process_request(request_key, request_value):

    consumer = KafkaConsumerService(
        group_id=f"jarvis-cross-language-{uuid.uuid4()}"
    )

    try:
        deadline = time.monotonic() + 30

        while time.monotonic() < deadline:

            remaining = deadline - time.monotonic()

            record = consumer.receive_message(
                timeout=max(0, min(1, remaining))
            )

            if record is None:
                continue

            if record.key() != request_key.encode("utf-8"):
                continue

            if record.value() != request_value.encode("utf-8"):
                raise ValueError("Request message mismatch")

            if record.topic() != KAFKA_TOPIC:
                raise ValueError("Unexpected Kafka topic")

            print("===== JAVA REQUEST RECEIVED =====")
            print("Topic:", record.topic())
            print("Partition:", record.partition())
            print("Offset:", record.offset())
            print("Key:", record.key().decode("utf-8"))
            print("Message:", record.value().decode("utf-8"))

            producer = KafkaProducerService()

            response_key = request_key + "-response"
            response_value = "Processed by JARVIS Python"

            response = producer.send_message(
                response_key,
                response_value
            )

            consumer.commit_message(record)

            print("===== PYTHON RESPONSE PUBLISHED =====")
            print("Topic:", response.topic())
            print("Partition:", response.partition())
            print("Offset:", response.offset())
            print("Key:", response_key)
            print("Message:", response_value)

            return

        raise TimeoutError("Java request not received")

    finally:
        consumer.close()


if __name__ == "__main__":

    if len(sys.argv) != 3:
        raise SystemExit(
            "Usage: cross_language_handler.py <key> <message>"
        )

    process_request(sys.argv[1], sys.argv[2])
