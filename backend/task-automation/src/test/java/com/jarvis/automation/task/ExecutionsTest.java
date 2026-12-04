package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static com.jarvis.automation.task.Executions.*;
import static org.junit.jupiter.api.Assertions.*;

class ExecutionsTest {
    private static final Instant START = Instant.parse("2026-12-02T10:00:00Z");
    private final UUID owner = UUID.randomUUID(), taskId = UUID.randomUUID(), worker = UUID.randomUUID();
    private Instant now = START;
    private final Fixture store = new Fixture();
    private final Clock clock = new Clock() {
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    };
    private final Executions service = new Executions(store,
            (task, actor, phase) -> phase == Phase.RECONCILE ? owner.equals(actor) : worker.equals(actor), clock);

    @Test void sameRunProducesOneOutboxRecordAndOneClaim() throws Exception {
        var run = UUID.randomUUID();
        var attempt = queue(run);
        assertEquals(attempt, queue(run));
        assertEquals(1, store.events.size());
        assertEquals(taskId, store.events.getFirst().envelope().get("aggregateId"));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> service.claim(attempt.id(), worker));
            var second = pool.submit(() -> service.claim(attempt.id(), worker));
            var result = first.get(2, TimeUnit.SECONDS);
            var duplicate = second.get(2, TimeUnit.SECONDS);
            assertNotEquals(result == null, duplicate == null);
            var receipt = result == null ? duplicate : result;
            assertEquals(attempt.id(), receipt.attempt());
            assertEquals(taskId, receipt.task());
            assertEquals(worker, receipt.worker());
        }
        assertEquals(List.of("QUEUED", "CLAIMED"), store.audit);
        assertEquals(owner, store.auditActors.get("QUEUED"));
        assertEquals(worker, store.auditActors.get("CLAIMED"));
        assertEquals("OWNER", store.auditTypes.get("QUEUED"));
        assertEquals("WORKER", store.auditTypes.get("CLAIMED"));
    }

    @Test void expiryRevocationAndStaleRevisionAllDenyClaims() {
        for (var state : List.of(Tasks.State.REVOKED, Tasks.State.EXPIRED, Tasks.State.APPROVED)) {
            store.current = Tasks.State.APPROVED;
            store.revision = 1;
            var attempt = queue(UUID.randomUUID());
            store.current = state;
            if (state == Tasks.State.APPROVED) store.revision = 2;
            assertNull(service.claim(attempt.id(), worker));
            assertEquals(State.REFUSED, store.attempts.get(attempt.id()).state());
        }
        store.revision = 1;
        var attempt = queue(UUID.randomUUID());
        now = attempt.expiresAt();
        assertNull(service.claim(attempt.id(), worker));
    }

    @Test void claimLeaseNeverOutlivesApprovedRevision() {
        store.revisionExpiry = START.plusSeconds(12);
        store.approvalExpiry = START.plusSeconds(60);
        var attempt = queue(UUID.randomUUID());
        assertEquals(store.revisionExpiry, attempt.expiresAt());
        assertNotNull(service.claim(attempt.id(), worker));
        now = store.revisionExpiry;
        assertEquals(null, service.claim(attempt.id(), worker));
    }

    @Test void outcomesRequireBindingAndRemainDeduplicatedAfterReconciliation() {
        var attempt = queue(UUID.randomUUID());
        assertNotNull(service.claim(attempt.id(), worker));
        var event = report(attempt, DesktopEvents.Outcome.UNCERTAIN, "EXTERNAL_EFFECT_UNCONFIRMED");
        assertEquals(Result.REJECTED, service.report(UUID.randomUUID(), taskId, event));
        assertEquals(Result.REJECTED, service.report(worker, UUID.randomUUID(), event));
        var wrongCause = new DesktopEvents.Report(event.eventId(), event.eventType(), 1, event.producer(), now,
                event.correlationId(), UUID.randomUUID(), taskId, attempt.id(), event.outcome(), event.code());
        assertEquals(Result.REJECTED, service.report(worker, taskId, wrongCause));
        assertEquals(Result.APPLIED, service.report(worker, taskId, event));
        assertThrows(Tasks.Failure.class, () -> queue(UUID.randomUUID()));
        assertThrows(Tasks.Failure.class, () -> service.reconcile(worker, attempt.id(), DesktopEvents.Outcome.SUCCEEDED));
        assertEquals(State.UNCERTAIN, store.attempts.get(attempt.id()).state());
        service.reconcile(owner, attempt.id(), DesktopEvents.Outcome.SUCCEEDED);
        assertEquals(Result.DUPLICATE, service.report(worker, taskId, event));
        assertEquals(State.SUCCEEDED, store.attempts.get(attempt.id()).state());
        assertEquals(owner, store.auditActors.get("RECONCILED"));
        assertEquals("OWNER", store.auditTypes.get("RECONCILED"));
        assertNull(service.claim(attempt.id(), worker));
    }

    @Test void inboxWireValidationAndClaimTimeout() {
        var attempt = queue(UUID.randomUUID());
        assertNotNull(service.claim(attempt.id(), worker));
        var receiver = new DesktopResultReceiver(service);
        var result = report(attempt, DesktopEvents.Outcome.SUCCEEDED, "COMPLETED");
        byte[] body = new JsonMapper().writeValueAsBytes(Map.of(
                "eventId", result.eventId(), "eventType", result.eventType(), "schemaVersion", 1,
                "producer", result.producer(), "aggregateId", taskId, "correlationId", result.correlationId(),
                "causationId", result.causationId(), "occurredAt", now.toString(), "payload",
                Map.of("attemptId", attempt.id(), "outcome", result.outcome(), "code", result.code())));
        assertEquals(Result.REJECTED, receiver.receive("other", worker, taskId, body));
        assertEquals(Result.REJECTED, receiver.receive(DesktopEvents.RESULTS, worker, taskId, new byte[]{1}));
        assertEquals(Result.APPLIED, receiver.receive(DesktopEvents.RESULTS, worker, taskId, body));
        assertEquals(Result.DUPLICATE, receiver.receive(DesktopEvents.RESULTS, worker, taskId, body));
        var expired = queue(UUID.randomUUID());
        assertNotNull(service.claim(expired.id(), worker));
        now = expired.expiresAt();
        service.expire(expired.id());
        assertEquals(State.UNCERTAIN, store.attempts.get(expired.id()).state());
        assertEquals("SERVICE", store.auditTypes.get("LEASE_EXPIRED"));
        assertNull(store.auditActors.get("LEASE_EXPIRED"));
        assertEquals(Result.REJECTED, service.report(worker, taskId,
                report(expired, DesktopEvents.Outcome.SUCCEEDED, "COMPLETED")));
    }

    @Test void queueAuditFailureRollsBackAttemptAndOutbox() {
        store.failAudit = true;
        assertThrows(Tasks.Failure.class, () -> queue(UUID.randomUUID()));
        assertTrue(store.attempts.isEmpty());
        assertTrue(store.events.isEmpty());
    }

    @Test void relayRetriesStablePayloadAndHoldsExhaustedDelivery() {
        var event = UUID.randomUUID();
        var sends = new ArrayList<String>();
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var relayStore = new ExecutionRelay.Store() {
            @Override public ExecutionRelay.Lease claim(Instant at) {
                return new ExecutionRelay.Lease(event, taskId, event.toString(), UUID.randomUUID(), attempts.incrementAndGet());
            }
            @Override public boolean finish(ExecutionRelay.Lease lease, Instant at, Instant retryAt, boolean acknowledged) {
                assertFalse(acknowledged);
                assertEquals(lease.attempt() < ExecutionRelay.MAX_ATTEMPTS, retryAt != null);
                return true;
            }
        };
        var relay = new ExecutionRelay(relayStore, (topic, key, json) -> {
            assertEquals(DesktopEvents.REQUESTS, topic);
            assertEquals(taskId.toString(), key);
            sends.add(json);
            return CompletableFuture.failedFuture(new IllegalStateException());
        }, clock, Duration.ofMillis(10));
        for (int i = 1; i < ExecutionRelay.MAX_ATTEMPTS; i++) assertEquals(ExecutionRelay.Result.RETRY, relay.poll());
        assertEquals(ExecutionRelay.Result.HELD, relay.poll());
        assertEquals(List.of(event.toString()), sends.stream().distinct().toList());
    }

    private Attempt queue(UUID run) { return service.queue(owner, taskId, 1, run, worker); }

    private DesktopEvents.Report report(Attempt attempt, DesktopEvents.Outcome outcome, String code) {
        return new DesktopEvents.Report("evt_" + UUID.randomUUID(), DesktopEvents.RESULT_TYPE, 1, "desktop-automation",
                now, attempt.run(), attempt.event(), taskId, attempt.id(), outcome, code);
    }

    private final class Fixture implements Store, Store.Work {
        private Map<UUID,Attempt> attempts = new HashMap<>();
        private List<DesktopEvents.Request> events = new ArrayList<>();
        private final List<String> audit = new ArrayList<>();
        private final Map<String,UUID> auditActors = new HashMap<>();
        private final Map<String,String> auditTypes = new HashMap<>();
        private final Map<String,Seen> results = new HashMap<>();
        private Tasks.State current = Tasks.State.APPROVED;
        private long revision = 1;
        private Instant revisionExpiry = START.plusSeconds(60);
        private Instant approvalExpiry = START.plusSeconds(60);
        private boolean failAudit;

        @Override public synchronized <T> T transact(Function<Work,T> operation) {
            var before = new HashMap<>(attempts);
            var beforeEvents = new ArrayList<>(events);
            var beforeAudit = new ArrayList<>(audit);
            var beforeActors = new HashMap<>(auditActors);
            var beforeTypes = new HashMap<>(auditTypes);
            var beforeResults = new HashMap<>(results);
            try { return operation.apply(this); }
            catch (RuntimeException failure) {
                attempts = before; events = beforeEvents; audit.clear(); audit.addAll(beforeAudit);
                auditActors.clear(); auditActors.putAll(beforeActors); results.clear(); results.putAll(beforeResults);
                auditTypes.clear(); auditTypes.putAll(beforeTypes);
                throw failure;
            }
        }
        @Override public Tasks.Task task(UUID subject, UUID task) {
            return new Tasks.Task(task, subject, new Tasks.Revision(revision, new Tasks.Action(
                    "desktop.proposal", task, "a".repeat(64)), revisionExpiry), current, approvalExpiry);
        }
        @Override public Attempt findRun(UUID subject, UUID task, UUID run) {
            return attempts.values().stream().filter(a -> a.run().equals(run)).findFirst().orElse(null);
        }
        @Override public Attempt lock(UUID id) { return attempts.get(id); }
        @Override public boolean active(UUID subject, UUID task) {
            return attempts.values().stream().anyMatch(a -> List.of(State.QUEUED, State.CLAIMED, State.UNCERTAIN).contains(a.state()));
        }
        @Override public void insert(Attempt a) { attempts.put(a.id(), a); }
        @Override public void update(Attempt a) { attempts.put(a.id(), a); }
        @Override public void outbox(DesktopEvents.Request event) { events.add(event); }
        @Override public void audit(Attempt a, Instant at, String event, String actorType, UUID actorId) {
            if (failAudit) throw Tasks.fail(Tasks.Error.UNAVAILABLE);
            audit.add(event);
            auditActors.put(event, actorId);
            auditTypes.put(event, actorType);
        }
        @Override public Inbox reserveResult(Seen seen, boolean eligible) {
            var prior = results.get(seen.report().eventId());
            if (prior != null) return prior.equals(seen) ? Inbox.DUPLICATE : Inbox.CONFLICT;
            if (!eligible) return Inbox.ABSENT;
            results.put(seen.report().eventId(), seen);
            return Inbox.NEW;
        }
    }
}
