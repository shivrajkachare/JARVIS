package com.jarvis.conversation.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.ProducerFactory;
import tools.jackson.databind.json.JsonMapper;

import static com.jarvis.conversation.domain.ConversationOutboxRelay.*;
import static org.junit.jupiter.api.Assertions.*;

class ConversationOutboxRelayTest {
    private final ConversationInvalidation event = event(UUID.randomUUID(), 2);

    @Test
    void acknowledgedPublicationAndUncertainCommitRecoverWithIdenticalEvent() throws Exception {
        var fixture = new OutboxFixture(() -> List.of(event));
        var sent = new ArrayList<String>();
        var relay = relay(fixture, (topic, key, json) -> {
            assertEquals(ConversationInvalidation.TOPIC, topic);
            assertEquals(event.aggregateId().toString(), key);
            sent.add(json);
            return acknowledged(topic);
        });
        fixture.failFinish = true;
        assertEquals(Result.STORAGE_UNAVAILABLE, relay.poll());
        assertFalse(fixture.published(event.eventId()));
        assertEquals(Result.IDLE, relay.poll());
        fixture.advance(LEASE_SECONDS);
        fixture.failFinish = false;
        assertEquals(Result.PUBLISHED, relay.poll());
        assertEquals(Result.IDLE, relay.poll());
        assertEquals(List.of(sent.getFirst(), sent.getFirst()), sent);
        var value = new JsonMapper().readTree(sent.getFirst());
        assertEquals(event.eventId().toString(), value.path("eventId").asString());
        assertEquals(event.correlationId().toString(), value.path("correlationId").asString());
        assertEquals("conversation.memory-source-invalidated", value.path("eventType").asString());
        assertEquals(1, value.path("schemaVersion").asInt());
        assertEquals("DELETED", value.path("payload").path("reason").asString());
        assertEquals(3, value.path("payload").size());
        assertTrue(value.path("causationId").isNull());
    }

    @Test
    void expiredClaimCannotFinishAndQuarantinedHeadBlocksOnlyItsOwnAggregate() {
        var later = event(event.aggregateId(), 3);
        var independent = event(UUID.randomUUID(), 4);
        var fixture = new OutboxFixture(() -> List.of(event, later, independent));
        var stale = fixture.claim();
        assertEquals(independent, fixture.claim().event());
        assertNull(fixture.claim());
        fixture.advance(LEASE_SECONDS);
        var current = fixture.claim();
        assertEquals(event, current.event());
        assertNotEquals(stale.token(), current.token());
        assertFalse(fixture.finish(stale, Code.ACKNOWLEDGED, 0));
        assertTrue(fixture.finish(current, Code.BROKER_REJECTED, 0));
        assertEquals(independent, fixture.claim().event());
        assertNull(fixture.claim());
    }

    @Test
    void competingPollCannotSendTheClaimedEvent() throws Exception {
        var fixture = new OutboxFixture(() -> List.of(event));
        var entered = new CountDownLatch(1);
        var delivery = new CompletableFuture<Ack>();
        var first = new ConversationOutboxRelay(fixture, (topic, key, json) -> {
            entered.countDown();
            return delivery;
        }, Duration.ofSeconds(5));
        var second = relay(fixture, (topic, key, json) -> fail("Competing relay sent a claimed record"));
        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = executor.submit(first::poll);
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertEquals(Result.IDLE, second.poll());
            delivery.complete(new Ack(ConversationInvalidation.TOPIC, 0, 1));
            assertEquals(Result.PUBLISHED, result.get(3, TimeUnit.SECONDS));
        }
    }

    @Test
    void timesOutWithoutAcknowledgingAndExhaustsRetryBudget() {
        var fixture = new OutboxFixture(() -> List.of(event));
        var relay = relay(fixture, (topic, key, json) -> new CompletableFuture<>());
        for (int i = 1; i <= MAX_ATTEMPTS; i++) {
            assertEquals(i == MAX_ATTEMPTS ? Result.QUARANTINED : Result.RETRY_SCHEDULED, relay.poll());
            assertEquals(Code.OUTCOME_UNKNOWN, fixture.code(event.eventId()));
            assertEquals(Result.IDLE, relay.poll());
            fixture.advance(122);
        }
        assertEquals(Result.IDLE, relay.poll());
        assertFalse(fixture.published(event.eventId()));
    }

    @Test
    void permanentRejectionAndExhaustedCrashClaimsAreQuarantined() {
        var fixture = new OutboxFixture(() -> List.of(event));
        var reject = relay(fixture, (topic, key, json) ->
                CompletableFuture.failedFuture(new TopicAuthorizationException("private broker detail")));
        assertEquals(Result.QUARANTINED, reject.poll());
        assertEquals(Code.BROKER_REJECTED, fixture.code(event.eventId()));
        var crash = new OutboxFixture(() -> List.of(event));
        for (int i = 0; i < MAX_ATTEMPTS; i++) {
            assertNotNull(crash.claim());
            crash.advance(LEASE_SECONDS);
        }
        assertEquals(Result.QUARANTINED, relay(crash, (topic, key, json) -> fail("Retry budget exhausted")).poll());
        assertEquals(Code.ATTEMPTS_EXHAUSTED, crash.code(event.eventId()));
    }

    @Test
    void springKafkaAdapterUsesProducerMetadataAndRejectsUnconfiguredFactory() throws Exception {
        var mock = new MockProducer<>(true, null, new StringSerializer(), new StringSerializer());
        var factory = new ProducerFactory<String, String>() {
            @Override public MockProducer<String, String> createProducer() { return mock; }
            @Override public Map<String, Object> getConfigurationProperties() {
                return Map.of("acks", "all", "enable.idempotence", true, "security.protocol", "SSL",
                        "ssl.endpoint.identification.algorithm", "https", "max.block.ms", 2000,
                        "delivery.timeout.ms", 10_000);
            }
        };
        var producer = springProducer(factory);
        assertEquals(new Ack(ConversationInvalidation.TOPIC, 0, 0),
                producer.send(ConversationInvalidation.TOPIC, event.key(), "{}").get(1, TimeUnit.SECONDS));
        assertEquals(event.key(), mock.history().getFirst().key());
        assertThrows(IllegalArgumentException.class, () -> springProducer(mockFactoryWithoutSettings()));
    }

    private static ProducerFactory<String, String> mockFactoryWithoutSettings() {
        return () -> fail("Unconfigured factory requested a Kafka producer");
    }

    static CompletableFuture<Ack> acknowledged(String topic) {
        return CompletableFuture.completedFuture(new Ack(topic, 0, 1));
    }

    private static ConversationInvalidation event(UUID aggregate, long revision) {
        return new ConversationInvalidation(UUID.randomUUID(), aggregate, revision, UUID.randomUUID(),
                UUID.randomUUID(), Instant.EPOCH);
    }

    private static ConversationOutboxRelay relay(Store fixture, Producer producer) {
        return new ConversationOutboxRelay(fixture, producer, Duration.ofMillis(10));
    }
}
