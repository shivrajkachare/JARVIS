package com.jarvis.conversation;

import java.time.Instant;
import java.util.UUID;

/** Bounded, process-local measurements of health controller handling only. */
final class HealthObservations {
    enum Check { LIVE, READY }
    record Snapshot(long live, long ready, long liveDurationMs, long readyDurationMs) {}
    record Observation(UUID requestId, UUID correlationId, Check check, long durationMs, long count, Instant timestamp) {
        boolean shouldLog() { return count == 1 || count % 64 == 0; }
        String json() {
            return "{\"timestamp\":\"" + timestamp + "\",\"level\":\"" + (check == Check.LIVE ? "INFO" : "WARN")
                    + "\",\"service\":\"assistant-conversation\",\"serviceVersion\":\"0.0.1-SNAPSHOT\",\"environment\":\"local-foundation\""
                    + ",\"logger\":\"health\",\"eventName\":\"health.check.completed\",\"message\":\"Health check completed\""
                    + ",\"requestId\":\"" + requestId + "\",\"correlationId\":\"" + correlationId
                    + "\",\"durationMs\":" + durationMs + ",\"outcome\":\"" + (check == Check.LIVE ? "success" : "failed") + "\"}";
        }
    }
    private long live, ready, liveDurationMs, readyDurationMs;

    synchronized Observation record(Check check, long startedNanos) {
        long duration = Math.max(0, System.nanoTime() - startedNanos) / 1_000_000;
        long count;
        if (check == Check.LIVE) {
            live = add(live, 1);
            liveDurationMs = add(liveDurationMs, duration);
            count = live;
        } else if (check == Check.READY) {
            ready = add(ready, 1);
            readyDurationMs = add(readyDurationMs, duration);
            count = ready;
        } else throw new IllegalArgumentException("Unknown health check");
        return new Observation(UUID.randomUUID(), UUID.randomUUID(), check, duration, count, Instant.now());
    }

    synchronized Snapshot snapshot() { return new Snapshot(live, ready, liveDurationMs, readyDurationMs); }
    private static long add(long left, long right) { return Long.MAX_VALUE - left < right ? Long.MAX_VALUE : left + right; }
}
