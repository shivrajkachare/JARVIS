
package com.jarvis.kafka;

import com.jarvis.kafka.producer.KafkaProducerService;
import com.jarvis.kafka.consumer.KafkaConsumerService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.kafka.support.SendResult;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.argThat;

@SpringBootTest(properties = {
    "spring.kafka.listener.auto-startup=true",
    "spring.kafka.consumer.enable-auto-commit=false"
})
class KafkaIntegrationTests {

    @Autowired
    private KafkaProducerService producer;

    @MockitoSpyBean
    private KafkaConsumerService consumer;

    @Test
    void shouldPublishAndConsumeMessage() throws Exception {

        String key = "java-test-" + UUID.randomUUID();
        String message = "Hello from JARVIS Java";

        // Publish and verify broker acknowledgment
        SendResult<String, String> result =
                producer.sendMessage(key, message)
                        .get(30, TimeUnit.SECONDS);

        assertNotNull(result);
        assertEquals("jarvis.poc.test",
                result.getRecordMetadata().topic());
        assertEquals(0,
                result.getRecordMetadata().partition());
        assertTrue(result.getRecordMetadata().offset() >= 0);

        long offset = result.getRecordMetadata().offset();

        // Verify actual consumer invocation
        verify(consumer, timeout(30000).atLeastOnce())
                .consume(argThat(record ->
                        record != null
                        && key.equals(record.key())
                        && message.equals(record.value())
                        && "jarvis.poc.test".equals(record.topic())
                        && record.partition() == 0
                        && record.offset() == offset
                ));

        System.out.println("===== JAVA KAFKA TEST PASSED =====");
        System.out.println("Topic: jarvis.poc.test");
        System.out.println("Key: " + key);
        System.out.println("Message: " + message);
        System.out.println("Partition: 0");
        System.out.println("Offset: " + offset);
        System.out.println("Java Kafka integration successful");
    }
}
