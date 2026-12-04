package com.jarvis.conversation.domain;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.apache.kafka.common.config.types.Password;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;

/** Operator-composed only. The caller owns the factory and destroys it after stopping the relay. */
final class ConversationKafkaProducer {
    private ConversationKafkaProducer() {}

    static DefaultKafkaProducerFactory<String, String> create(
            String bootstrap, Path truststore, String trustPassword, Path keystore, String keyPassword) {
        return new DefaultKafkaProducerFactory<>(settings(bootstrap, truststore, trustPassword, keystore, keyPassword),
                new StringSerializer(), new StringSerializer());
    }

    private static Map<String, Object> settings(
            String bootstrap, Path truststore, String trustPassword, Path keystore, String keyPassword) {
        if (bootstrap == null || bootstrap.isBlank() || !provisioned(truststore) || !provisioned(keystore)
                || trustPassword == null || trustPassword.isEmpty() || keyPassword == null || keyPassword.isEmpty()) {
            throw new IllegalArgumentException("Kafka mTLS requires a broker and provisioned PKCS12 stores");
        }
        return Map.ofEntries(
                Map.entry("bootstrap.servers", bootstrap),
                Map.entry("client.id", "assistant-conversation"),
                Map.entry("security.protocol", "SSL"),
                Map.entry("ssl.endpoint.identification.algorithm", "https"),
                Map.entry("ssl.truststore.type", "PKCS12"),
                Map.entry("ssl.truststore.location", truststore.toString()),
                Map.entry("ssl.truststore.password", new Password(trustPassword)),
                Map.entry("ssl.keystore.type", "PKCS12"),
                Map.entry("ssl.keystore.location", keystore.toString()),
                Map.entry("ssl.keystore.password", new Password(keyPassword)),
                Map.entry("ssl.key.password", new Password(keyPassword)),
                Map.entry("acks", "all"),
                Map.entry("enable.idempotence", true),
                Map.entry("max.block.ms", 2000),
                Map.entry("request.timeout.ms", 3000),
                Map.entry("delivery.timeout.ms", 10_000),
                Map.entry("retry.backoff.ms", 250),
                Map.entry("retry.backoff.max.ms", 1000),
                Map.entry("buffer.memory", 1_048_576L),
                Map.entry("max.request.size", 32_768)
        );
    }

    private static boolean provisioned(Path path) {
        return path != null && path.isAbsolute() && Files.isRegularFile(path) && Files.isReadable(path);
    }
}
