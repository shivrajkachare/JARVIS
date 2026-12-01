
import time
import uuid

from producer import KafkaProducerService
from consumer import KafkaConsumerService

MESSAGE_COUNT = 100

run_id = str(uuid.uuid4())

producer = KafkaProducerService()
consumer = KafkaConsumerService(
    group_id=f"jarvis-benchmark-{run_id}"
)

expected = {}
received = set()

try:
    start = time.monotonic()

    # Publish 100 messages
    for i in range(MESSAGE_COUNT):

        key = f"benchmark-{run_id}-{i}"
        value = f"JARVIS benchmark message {i}"

        producer.send_message(key, value)
        expected[key] = value

    publish_time = time.monotonic() - start

    print("===== PUBLISHING COMPLETED =====")
    print("Published:", len(expected))
    print("Publishing time:", round(publish_time, 3))

    # Consume and verify messages
    deadline = time.monotonic() + 60
    last_record = None

    while len(received) < MESSAGE_COUNT:

        remaining = deadline - time.monotonic()

        if remaining <= 0:
            raise TimeoutError("Benchmark timed out")

        record = consumer.receive_message(
            timeout=min(1, remaining)
        )

        if record is None or record.key() is None:
            continue

        key = record.key().decode("utf-8")

        if key not in expected:
            continue

        value = record.value().decode("utf-8")

        assert value == expected[key]
        assert key not in received, "Duplicate message"

        received.add(key)
        last_record = record

    consumer.commit_message(last_record)

    total_time = time.monotonic() - start

    print("===== KAFKA WORKLOAD BENCHMARK PASSED =====")
    print("Published:", MESSAGE_COUNT)
    print("Received:", len(received))
    print("Missing:", MESSAGE_COUNT - len(received))
    print("Total seconds:", round(total_time, 3))
    print("Publishing messages/sec:",
          round(MESSAGE_COUNT / publish_time, 2))
    print("End-to-end messages/sec:",
          round(MESSAGE_COUNT / total_time, 2))

finally:
    consumer.close()
