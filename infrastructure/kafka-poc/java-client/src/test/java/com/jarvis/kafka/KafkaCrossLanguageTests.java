
package com.jarvis.kafka;

import com.jarvis.kafka.producer.KafkaProducerService;
import com.jarvis.kafka.consumer.KafkaConsumerService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.kafka.support.SendResult;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.argThat;

@SpringBootTest(properties = {
    "spring.kafka.listener.auto-startup=true",
    "spring.kafka.consumer.enable-auto-commit=false"
})
class KafkaCrossLanguageTests {

    @Autowired
    private KafkaProducerService producer;

    @MockitoSpyBean
    private KafkaConsumerService consumer;

    @Test
    void shouldCommunicateWithPython() throws Exception {

        String requestKey =
                "cross-language-" + UUID.randomUUID();

        String requestValue = "Request from JARVIS Java";

        String responseKey = requestKey + "-response";

        String responseValue = "Processed by JARVIS Python";

        // Locate the Python project
        Path pythonDirectory = Path.of(
                "..", "python-client"
        ).toAbsolutePath().normalize();

        Path pythonExecutable = pythonDirectory.resolve(
                ".venv/Scripts/python.exe"
        );

        Path pythonScript = pythonDirectory.resolve(
                "cross_language_handler.py"
        );

        assertTrue(Files.isRegularFile(pythonExecutable));
        assertTrue(Files.isRegularFile(pythonScript));

        // Publish a fresh Java request
        SendResult<String, String> request =
                producer.sendMessage(requestKey, requestValue)
                        .get(30, TimeUnit.SECONDS);

        assertEquals(
                "jarvis.poc.test",
                request.getRecordMetadata().topic()
        );

        assertEquals(0,
                request.getRecordMetadata().partition());

        long requestOffset =
                request.getRecordMetadata().offset();

        assertTrue(requestOffset >= 0);

        System.out.println("===== JAVA REQUEST PUBLISHED =====");
        System.out.println("Key: " + requestKey);
        System.out.println("Offset: " + requestOffset);

        // Prepare Python subprocess log file
    Path pythonLog = Path.of(
            "target", "surefire-reports",
            requestKey + ".log"
    ).toAbsolutePath().normalize();

    Files.createDirectories(pythonLog.getParent());

// Execute Python request handler
        Process process = new ProcessBuilder(
                pythonExecutable.toString(),
                pythonScript.toString(),
                requestKey,
                requestValue
        )
                .directory(pythonDirectory.toFile())
        .redirectErrorStream(true)
        .redirectOutput(pythonLog.toFile())
        .start();

        try {

            assertTrue(
                    process.waitFor(60, TimeUnit.SECONDS),
                    "Python handler timed out"
            );

            String pythonOutput = Files.readString(pythonLog);

        System.out.println("===== PYTHON HANDLER OUTPUT =====");
        System.out.println(pythonOutput);

        assertEquals(
                0,
                process.exitValue(),
                "Python handler failed:\n" + pythonOutput
);

            // Verify Python response received by Java
            verify(consumer, timeout(30000).atLeastOnce())
                    .consume(argThat(record ->
                            record != null
                            && responseKey.equals(record.key())
                            && responseValue.equals(record.value())
                            && "jarvis.poc.test".equals(record.topic())
                            && record.partition() == 0
                            && record.offset() > requestOffset
                    ));

            System.out.println(
                    "===== CROSS-LANGUAGE TEST PASSED ====="
            );

            System.out.println(
                    "Java -> Kafka -> Python -> Kafka -> Java"
            );

            System.out.println(
                    "Correlation ID: " + requestKey
            );

            System.out.println(
                    "Response: " + responseValue
            );

        } finally {

            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }
}
