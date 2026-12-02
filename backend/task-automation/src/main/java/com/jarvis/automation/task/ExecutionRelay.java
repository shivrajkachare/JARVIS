package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class ExecutionRelay {
    static final int MAX_ATTEMPTS = 5;
    enum Result { IDLE, PUBLISHED, RETRY, HELD, LOST, UNAVAILABLE }
    record Lease(UUID event, UUID task, String json, UUID token, int attempt) {}
    record Ack(String topic, int partition, long offset) {}

    interface Store {
        Lease claim(Instant at);
        boolean finish(Lease lease, Instant at, Instant retryAt, boolean acknowledged);
    }

    interface Producer {
        CompletableFuture<Ack> send(String topic, String key, String json);
    }

    private final Store store;
    private final Producer producer;
    private final Clock clock;
    private final Duration timeout;

    ExecutionRelay(Store store, Producer producer, Clock clock, Duration timeout) {
        this.store = Objects.requireNonNull(store);
        this.producer = Objects.requireNonNull(producer);
        this.clock = Objects.requireNonNull(clock);
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofSeconds(10)) > 0) {
            throw new IllegalArgumentException("Invalid broker acknowledgement deadline");
        }
        this.timeout = timeout;
    }

    static Producer springProducer(org.springframework.kafka.core.ProducerFactory<String,String> factory) {
        var config = factory.getConfigurationProperties();
        var protocol = String.valueOf(config.get("security.protocol"));
        if (!"all".equals(String.valueOf(config.get("acks")))
                || !"true".equals(String.valueOf(config.get("enable.idempotence")))
                || !"SSL".equals(protocol)
                || !"https".equals(String.valueOf(config.get("ssl.endpoint.identification.algorithm")))
                || !bounded(config.get("max.block.ms"), 2000) || !bounded(config.get("delivery.timeout.ms"), 10_000)) {
            throw new IllegalArgumentException("Unaccepted execution producer configuration");
        }
        var template = new org.springframework.kafka.core.KafkaTemplate<>(factory);
        template.setProducerListener(null);
        return (topic, key, json) -> template.send(topic, key, json).thenApply(result -> {
            var metadata = result.getRecordMetadata();
            return new Ack(metadata.topic(), metadata.partition(), metadata.offset());
        });
    }

    private static boolean bounded(Object value, int max) {
        try {
            int millis = Integer.parseInt(String.valueOf(value));
            return millis > 0 && millis <= max;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    Result poll() {
        var started = System.nanoTime();
        try {
            var lease = store.claim(clock.instant());
            if (lease == null) return Result.IDLE;
            if (System.nanoTime() - started > TimeUnit.SECONDS.toNanos(40)) return Result.LOST;
            boolean ok = lease.attempt() <= MAX_ATTEMPTS && publish(lease);
            var at = clock.instant();
            Instant retry = !ok && lease.attempt() < MAX_ATTEMPTS ? at.plusSeconds(1L << lease.attempt()) : null;
            if (!store.finish(lease, at, retry, ok)) return Result.LOST;
            return ok ? Result.PUBLISHED : retry == null ? Result.HELD : Result.RETRY;
        } catch (Tasks.Failure unavailable) {
            return Result.UNAVAILABLE;
        }
    }

    private boolean publish(Lease lease) {
        try {
            var future = producer.send(DesktopEvents.REQUESTS, lease.task().toString(), lease.json());
            var ack = future.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            return ack != null && DesktopEvents.REQUESTS.equals(ack.topic()) && ack.partition() >= 0 && ack.offset() >= 0;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw Tasks.fail(Tasks.Error.UNAVAILABLE);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException | RuntimeException failed) {
            return false;
        }
    }
}
