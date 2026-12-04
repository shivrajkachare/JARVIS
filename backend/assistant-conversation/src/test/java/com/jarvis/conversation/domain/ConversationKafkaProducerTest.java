package com.jarvis.conversation.domain;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConversationKafkaProducerTest {
    @Test
    void composesTlsFactoryWithoutStartingAClient() {
        Path fixture = Path.of("pom.xml").toAbsolutePath();
        var factory = ConversationKafkaProducer.create("broker:9093", fixture, "fixture", fixture, "fixture");
        try {
            var settings = factory.getConfigurationProperties();
            assertEquals("SSL", settings.get("security.protocol"));
            assertEquals("https", settings.get("ssl.endpoint.identification.algorithm"));
            assertEquals("all", settings.get("acks"));
            assertEquals(true, settings.get("enable.idempotence"));
            ConversationOutboxRelay.springProducer(factory);
        } finally {
            factory.destroy();
        }
    }

    @Test
    void rejectsMissingTrustBeforeCreatingAClient() {
        Path fixture = Path.of("pom.xml").toAbsolutePath();
        assertThrows(IllegalArgumentException.class, () -> ConversationKafkaProducer.create(
                "broker:9093", Path.of("missing.p12"), "fixture", fixture, "fixture"));
    }
}
