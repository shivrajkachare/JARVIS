package com.jarvis.conversation.domain;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.common.errors.AuthorizationException;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SerializationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.SendResult;
import tools.jackson.databind.json.JsonMapper;

/** One bounded poll. The default application has no relay bean, scheduler or producer. */
final class ConversationOutboxRelay {
    static final int MAX_ATTEMPTS = 5;
    static final int LEASE_SECONDS = 60;
    private static final Logger LOG = LoggerFactory.getLogger(ConversationOutboxRelay.class);
    private static final JsonMapper JSON = new JsonMapper();

    enum Code { ACKNOWLEDGED, OUTCOME_UNKNOWN, BROKER_REJECTED, INVALID_EVENT, ATTEMPTS_EXHAUSTED }
    enum Result { IDLE, PUBLISHED, RETRY_SCHEDULED, QUARANTINED, CLAIM_LOST, STORAGE_UNAVAILABLE }

    record Claim(ConversationInvalidation event, UUID token, int attempt) {}
    record Ack(String topic, int partition, long offset) {}

    interface Store {
        // Commit the claim before returning it. At most one unpublished head per aggregate is eligible.
        Claim claim();

        // Commit only if the lease still holds. A zero delay with a failure code quarantines the event.
        boolean finish(Claim claim, Code code, int delayMillis);
    }

    interface Producer {
        CompletableFuture<Ack> send(String topic, String key, String json);
    }

    private final Store store;
    private final Producer producer;
    private final Duration ackTimeout;

    ConversationOutboxRelay(Store store, Producer producer, Duration ackTimeout) {
        this.store = Objects.requireNonNull(store);
        this.producer = Objects.requireNonNull(producer);
        if (ackTimeout.isZero() || ackTimeout.isNegative() || ackTimeout.compareTo(Duration.ofSeconds(12)) > 0) {
            throw new IllegalArgumentException("Invalid outbox acknowledgement budget");
        }
        this.ackTimeout = ackTimeout;
    }

    // Requires an explicitly configured, accepted Kafka producer. No runtime caller wires this adapter today.
    static Producer springProducer(ProducerFactory<String, String> factory) {
        var settings = factory.getConfigurationProperties();
        var protocol = String.valueOf(settings.get("security.protocol"));
        if (!"all".equals(String.valueOf(settings.get("acks")))
                || !"true".equals(String.valueOf(settings.get("enable.idempotence")))
                || (!protocol.equals("SSL") && !protocol.equals("SASL_SSL"))
                || !"https".equals(String.valueOf(settings.get("ssl.endpoint.identification.algorithm")))
                || !boundedSetting(settings.get("max.block.ms"), 2000)
                || !boundedSetting(settings.get("delivery.timeout.ms"), 10_000)) {
            throw new IllegalArgumentException("Invalid outbox producer settings");
        }
        var kafka = new KafkaTemplate<>(factory);
        kafka.setProducerListener(null);
        return (topic, key, json) -> kafka.send(topic, key, json).thenApply(ConversationOutboxRelay::ack);
    }

    private static boolean boundedSetting(Object value, int ceiling) {
        try {
            long amount = Long.parseLong(String.valueOf(value));
            return amount > 0 && amount <= ceiling;
        } catch (NumberFormatException failure) {
            return false;
        }
    }

    private static Ack ack(SendResult<String, String> delivery) {
        var meta = delivery.getRecordMetadata();
        return new Ack(meta.topic(), meta.partition(), meta.offset());
    }

    Result poll() {
        Claim claim = null;
        Code code = null;
        long claimStarted = System.nanoTime();
        try {
            claim = store.claim();
            if (claim == null) {
                return Result.IDLE;
            }
            // Allow for the bounded producer call and acknowledgement wait before the durable lease expires.
            if (System.nanoTime() - claimStarted >= TimeUnit.SECONDS.toNanos(LEASE_SECONDS - 15L)) {
                return log(claim, Result.CLAIM_LOST, null);
            }
            code = claim.attempt() > MAX_ATTEMPTS ? Code.ATTEMPTS_EXHAUSTED : publish(claim.event());
            int delay = code == Code.OUTCOME_UNKNOWN && claim.attempt() < MAX_ATTEMPTS
                    ? backoff(claim.attempt()) : 0;
            if (!store.finish(claim, code, delay)) {
                return log(claim, Result.CLAIM_LOST, code);
            }
            return log(claim, code == Code.ACKNOWLEDGED ? Result.PUBLISHED
                    : delay > 0 ? Result.RETRY_SCHEDULED : Result.QUARANTINED, code);
        } catch (Conversations.Failure failure) {
            if (claim == null) {
                LOG.warn("Conversation outbox claim unavailable");
                return Result.STORAGE_UNAVAILABLE;
            }
            return log(claim, Result.STORAGE_UNAVAILABLE, code);
        }
    }

    private Code publish(ConversationInvalidation event) {
        String json;
        try {
            if (event.sourceRevision() < 1 || event.sourceRevision() > Conversations.MAX_REVISION) {
                return Code.INVALID_EVENT;
            }
            json = JSON.writeValueAsString(event.envelope());
        } catch (RuntimeException failure) {
            return Code.INVALID_EVENT;
        }
        try {
            var delivery = producer.send(ConversationInvalidation.TOPIC, event.key(), json);
            var ack = delivery.get(ackTimeout.toNanos(), TimeUnit.NANOSECONDS);
            return ack != null && ConversationInvalidation.TOPIC.equals(ack.topic())
                    && ack.partition() >= 0 && ack.offset() >= 0 ? Code.ACKNOWLEDGED : Code.OUTCOME_UNKNOWN;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            // Leave the durable lease in place. The caller should stop polling on interrupt.
            throw new Conversations.Failure(Conversations.Error.UNAVAILABLE);
        } catch (TimeoutException failure) {
            return Code.OUTCOME_UNKNOWN;
        } catch (ExecutionException | RuntimeException failure) {
            Throwable cause = failure;
            while ((cause instanceof ExecutionException || cause instanceof java.util.concurrent.CompletionException
                    || cause instanceof org.springframework.kafka.KafkaException) && cause.getCause() != null) {
                cause = cause.getCause();
            }
            return switch (cause) {
                case AuthorizationException ignored -> Code.BROKER_REJECTED;
                case InvalidTopicException ignored -> Code.BROKER_REJECTED;
                case RecordTooLargeException ignored -> Code.BROKER_REJECTED;
                case SerializationException ignored -> Code.BROKER_REJECTED;
                default -> Code.OUTCOME_UNKNOWN;
            };
        }
    }

    private static int backoff(int attempt) {
        // 15, 30, 60 or 120 seconds plus bounded jitter. Keep a timed-out send inside this window.
        return (15_000 << (attempt - 1)) + ThreadLocalRandom.current().nextInt(1001);
    }

    private static Result log(Claim claim, Result result, Code code) {
        var event = claim.event();
        if (result == Result.PUBLISHED) {
            LOG.debug("Conversation outbox {} eventId={} correlationId={} attempt={}", result,
                    event.eventId(), event.correlationId(), claim.attempt());
        } else {
            LOG.warn("Conversation outbox {} code={} eventId={} correlationId={} attempt={}", result, code,
                    event.eventId(), event.correlationId(), claim.attempt());
        }
        return result;
    }
}
