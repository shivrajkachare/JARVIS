
from confluent_kafka import Producer
from config import PRODUCER_CONFIG, KAFKA_TOPIC


class KafkaProducerService:

    def __init__(self):
        self.producer = Producer(PRODUCER_CONFIG)

    def send_message(self, key: str, message: str):

        results = []

        def delivery_report(error, record):
            results.append((error, record))

        self.producer.produce(
            topic=KAFKA_TOPIC,
            key=key.encode("utf-8"),
            value=message.encode("utf-8"),
            callback=delivery_report
        )

        pending = self.producer.flush(15)

        if pending != 0 or not results:
            raise TimeoutError("Kafka message delivery timed out")

        error, record = results[0]

        if error is not None:
            raise RuntimeError(f"Kafka delivery failed: {error}")

        return record
