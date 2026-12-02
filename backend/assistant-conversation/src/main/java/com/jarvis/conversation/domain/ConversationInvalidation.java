package com.jarvis.conversation.domain;

import java.time.Instant;
import java.util.UUID;

/** The stored values reconstruct the same Kafka envelope after a relay retry. */
record ConversationInvalidation(UUID eventId, UUID aggregateId, long sourceRevision, UUID sourceScopeId,
                                UUID correlationId, Instant occurredAt) {
    static final String TOPIC = "jarvis.app.conversation.changes.v1";

    String key() {
        return aggregateId.toString();
    }

    Envelope envelope() {
        return new Envelope(eventId, "conversation.memory-source-invalidated", 1, occurredAt.toString(),
                "assistant-conversation", correlationId, null, aggregateId,
                new Payload(sourceRevision, sourceScopeId, "DELETED"));
    }

    record Payload(long sourceRevision, UUID sourceScopeId, String reason) {}

    record Envelope(UUID eventId, String eventType, int schemaVersion, String occurredAt, String producer,
                    UUID correlationId, UUID causationId, UUID aggregateId, Payload payload) {}
}
