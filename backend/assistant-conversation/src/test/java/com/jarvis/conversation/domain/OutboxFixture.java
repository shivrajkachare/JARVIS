package com.jarvis.conversation.domain;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static com.jarvis.conversation.domain.ConversationOutboxRelay.*;

final class OutboxFixture implements Store {
    private static final class Row {
        Claim claim;
        Code code;
        Instant next = Instant.EPOCH;
        Instant until = Instant.EPOCH;
        boolean published;
        boolean quarantined;
        int attempts;
    }

    private final Supplier<List<ConversationInvalidation>> events;
    private final Map<UUID, Row> state = new HashMap<>();
    private Instant now = Instant.EPOCH;
    boolean failFinish;

    OutboxFixture(Supplier<List<ConversationInvalidation>> events) { this.events = events; }

    synchronized void advance(int seconds) { now = now.plusSeconds(seconds); }
    synchronized boolean published(UUID id) { return state.get(id).published; }
    synchronized Code code(UUID id) { return state.get(id).code; }

    @Override
    public synchronized Claim claim() {
        var committed = events.get();
        for (var event : committed) {
            var row = state.computeIfAbsent(event.eventId(), ignored -> new Row());
            if (row.published || row.quarantined || row.until.isAfter(now) || row.next.isAfter(now)) {
                continue;
            }
            if (committed.stream().anyMatch(earlier -> earlier.aggregateId().equals(event.aggregateId())
                    && earlier.sourceRevision() < event.sourceRevision() && !isPublished(earlier.eventId()))) {
                continue;
            }
            row.until = now.plusSeconds(LEASE_SECONDS);
            row.attempts = Math.min(row.attempts + 1, MAX_ATTEMPTS + 1);
            row.claim = new Claim(event, UUID.randomUUID(), row.attempts);
            return row.claim;
        }
        return null;
    }

    private boolean isPublished(UUID id) {
        var row = state.get(id);
        return row != null && row.published;
    }

    @Override
    public synchronized boolean finish(Claim claim, Code code, int delayMillis) {
        if (failFinish) {
            throw new Conversations.Failure(Conversations.Error.UNAVAILABLE);
        }
        var row = state.get(claim.event().eventId());
        if (!claim.equals(row.claim) || !row.until.isAfter(now)) {
            return false;
        }
        row.claim = null;
        row.until = now;
        row.code = code;
        row.next = now.plusMillis(delayMillis);
        row.published = code == Code.ACKNOWLEDGED;
        row.quarantined = !row.published && delayMillis == 0;
        return true;
    }
}
