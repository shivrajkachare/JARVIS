
from confluent_kafka import Consumer, KafkaException
from config import CONSUMER_CONFIG, KAFKA_TOPIC


class KafkaConsumerService:

    def __init__(self, group_id=None):

        consumer_config = CONSUMER_CONFIG.copy()

        if group_id is not None:
            consumer_config["group.id"] = group_id

        self.consumer = Consumer(consumer_config)
        self.consumer.subscribe([KAFKA_TOPIC])

    def receive_message(self, timeout=10):

        record = self.consumer.poll(timeout)

        if record is None:
            return None

        if record.error():
            raise KafkaException(record.error())

        return record

    def commit_message(self, record):

        self.consumer.commit(
            message=record,
            asynchronous=False
        )

    def close(self):

        self.consumer.close()
