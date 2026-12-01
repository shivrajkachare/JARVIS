
package com.jarvis.kafka.consumer;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

@Service
public class KafkaConsumerService {

    private static final Logger log =
            LoggerFactory.getLogger(KafkaConsumerService.class);

    @KafkaListener(topics = "${jarvis.kafka.topic}")
    public void consume(ConsumerRecord<String, String> record) {

        log.info(
                "Message received | Topic: {} | Partition: {} | Offset: {} | Key: {} | Message: {}",
                record.topic(),
                record.partition(),
                record.offset(),
                record.key(),
                record.value()
        );
    }
}
