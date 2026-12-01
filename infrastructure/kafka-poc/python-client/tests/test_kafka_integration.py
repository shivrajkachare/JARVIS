
import unittest
import uuid
import time

from config import KAFKA_TOPIC
from producer import KafkaProducerService
from consumer import KafkaConsumerService


class KafkaIntegrationTests(unittest.TestCase):

    def test_publish_and_consume_message(self):

        test_id = str(uuid.uuid4())
        key = f"python-integration-{test_id}"
        message = "Hello from JARVIS Python Integration"

        producer = KafkaProducerService()

        consumer = KafkaConsumerService(
            group_id=f"jarvis-integration-{test_id}"
        )

        try:
            # Publish message
            sent = producer.send_message(key, message)

            self.assertEqual(KAFKA_TOPIC, sent.topic())
            self.assertEqual(0, sent.partition())
            self.assertGreaterEqual(sent.offset(), 0)

            # Wait for the exact published message
            received = None
            deadline = time.monotonic() + 30

            while time.monotonic() < deadline:

                remaining = deadline - time.monotonic()

                record = consumer.receive_message(
                    timeout=max(0, min(1, remaining))
                )

                if record is None:
                    continue

                if record.key() == key.encode("utf-8"):
                    received = record
                    break

            # Verify message integrity
            self.assertIsNotNone(
                received,
                "Expected Kafka message not received"
            )

            self.assertEqual(
                key, received.key().decode("utf-8")
            )

            self.assertEqual(
                message, received.value().decode("utf-8")
            )

            self.assertEqual(sent.topic(), received.topic())
            self.assertEqual(sent.partition(), received.partition())
            self.assertEqual(sent.offset(), received.offset())

            # Commit and verify offset
            consumer.commit_message(received)

            committed = consumer.consumer.committed(
                [received_to_partition(received)],
                timeout=10
            )

            self.assertEqual(
                received.offset() + 1,
                committed[0].offset
            )

            print("\n===== PYTHON KAFKA TEST PASSED =====")
            print("Topic:", received.topic())
            print("Partition:", received.partition())
            print("Offset:", received.offset())
            print("Key:", received.key().decode("utf-8"))
            print("Message:", received.value().decode("utf-8"))
            print("Committed offset:", committed[0].offset)
            print("Python Kafka integration successful")

        finally:
            consumer.close()


def received_to_partition(record):

    from confluent_kafka import TopicPartition

    return TopicPartition(
        record.topic(),
        record.partition()
    )


if __name__ == "__main__":
    unittest.main()
