package com.jarvis.conversation;

import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HealthObservationsTest {
    @Test void healthContractUnchanged() {
        var controller = new HealthController();
        var live = controller.live();
        var ready = controller.ready();
        assertEquals(200, live.getStatusCode().value());
        assertEquals(503, ready.getStatusCode().value());
        assertEquals("UP", live.getBody().get("status"));
        assertEquals("NOT_READY", ready.getBody().get("status"));
        assertEquals("no-store", ready.getHeaders().getCacheControl());
        var id = UUID.fromString(live.getHeaders().getFirst("X-Request-Id"));
        var correlation = UUID.fromString(live.getHeaders().getFirst("X-Correlation-Id"));
        assertNotEquals(id, correlation);
        assertNotEquals(id.toString(), ready.getHeaders().getFirst("X-Request-Id"));
    }
    @Test void boundedCountersAndSampling() {
        var obs = new HealthObservations();
        var first = obs.record(HealthObservations.Check.LIVE, System.nanoTime());
        assertTrue(first.shouldLog());
        assertTrue(first.json().contains(first.requestId().toString()));
        assertTrue(first.json().contains(first.correlationId().toString()));
        assertFalse(obs.record(HealthObservations.Check.LIVE, System.nanoTime()).shouldLog());
        IntStream.range(0, 62).parallel().forEach(i -> obs.record(HealthObservations.Check.LIVE, System.nanoTime()));
        assertEquals(64, obs.snapshot().live());
        assertEquals(0, obs.snapshot().ready());
        var ready = obs.record(HealthObservations.Check.READY, System.nanoTime());
        assertTrue(ready.shouldLog());
        assertTrue(ready.json().contains("\"level\":\"WARN\""));
        assertEquals(1, obs.snapshot().ready());
        assertTrue(ready.durationMs() >= 0);
    }
}
