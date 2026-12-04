package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.http.ResponseEntity;
import static org.junit.jupiter.api.Assertions.*;

class TaskExecutionControllerTest {
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private final UUID owner = UUID.randomUUID(), worker = UUID.randomUUID(), taskId = UUID.randomUUID();
    private Instant now = NOW;
    private final Store store = new Store();
    private final Clock clock = new Clock() {
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    };
    private final Executions executions = new Executions(store,
            (task, actor, phase) -> worker.equals(actor) || phase == Executions.Phase.RECONCILE && owner.equals(actor), clock);
    private final TaskExecutionController controller = new TaskExecutionController(
            executions, TaskExecutionController.verifiedWorker(clock));

    @Test void trustedWorkerReceivesExactAttemptAndTaskBoundClaim() {
        var attempt = queue();
        var response = invoke(attempt, true, principal(worker, attempt.id(), NOW.plusSeconds(20)));
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("no-store", response.getHeaders().getFirst("Cache-Control"));
        var receipt = (Executions.Claim) response.getBody();
        assertNotNull(receipt);
        assertEquals(attempt.id(), receipt.attempt());
        assertEquals(taskId, receipt.task());
        assertEquals(worker, receipt.worker());
        assertEquals(1, receipt.revision().number());
        assertEquals("a".repeat(64), receipt.revision().action().parametersDigest());
    }

    @Test void missingWrongExpiredOrUntrustedCallerCannotClaim() {
        var attempt = queue();
        assertEquals(HttpStatus.UNAUTHORIZED, invoke(attempt, true, null).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED,
                invoke(attempt, false, principal(worker, attempt.id(), NOW.plusSeconds(20))).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, invoke(attempt, true,
                new TaskExecutionController.VerifiedWorker(worker, "task.read", attempt.id(), NOW.plusSeconds(20))).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, invoke(attempt, true,
                principal(UUID.randomUUID(), attempt.id(), NOW.plusSeconds(20))).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED,
                invoke(attempt, true, principal(worker, attempt.id(), NOW)).getStatusCode());
        assertEquals(Executions.State.QUEUED, store.attempts.get(attempt.id()).state());
    }

    @Test void currentRevocationDeniesClaimAndAuditNamesWorker() {
        var attempt = queue();
        store.state = Tasks.State.REVOKED;
        assertEquals(HttpStatus.FORBIDDEN,
                invoke(attempt, true, principal(worker, attempt.id(), NOW.plusSeconds(20))).getStatusCode());
        assertEquals(Executions.State.REFUSED, store.attempts.get(attempt.id()).state());
        assertEquals("WORKER", store.lastActorType);
        assertEquals(worker, store.lastActor);
    }

    private ResponseEntity<?> invoke(Executions.Attempt attempt, boolean secure, java.security.Principal principal) {
        var request = new MockHttpServletRequest();
        request.setSecure(secure);
        request.setUserPrincipal(principal);
        return controller.claim(request, attempt.id().toString());
    }

    private Executions.Attempt queue() {
        return executions.queue(owner, taskId, 1, UUID.randomUUID(), worker);
    }

    private static TaskExecutionController.VerifiedWorker principal(UUID worker, UUID attempt, Instant expires) {
        return new TaskExecutionController.VerifiedWorker(worker, TaskExecutionController.CLAIM_SCOPE, attempt, expires);
    }

    private final class Store implements Executions.Store, Executions.Store.Work {
        private final Map<UUID,Executions.Attempt> attempts = new HashMap<>();
        private Tasks.State state = Tasks.State.APPROVED;
        private String lastActorType;
        private UUID lastActor;
        @Override public synchronized <T> T transact(Function<Work,T> action) { return action.apply(this); }
        @Override public Tasks.Task task(UUID subject, UUID id) {
            return new Tasks.Task(id, owner, new Tasks.Revision(1,
                    new Tasks.Action("desktop.fixture.record", UUID.fromString("00000000-0000-0000-0000-000000000001"), "a".repeat(64)),
                    NOW.plusSeconds(60)), state, NOW.plusSeconds(60));
        }
        @Override public Executions.Attempt findRun(UUID owner, UUID task, UUID run) {
            return attempts.values().stream().filter(a -> a.run().equals(run)).findFirst().orElse(null);
        }
        @Override public Executions.Attempt lock(UUID id) { return attempts.get(id); }
        @Override public boolean active(UUID owner, UUID task) {
            return attempts.values().stream().anyMatch(a -> a.state() == Executions.State.QUEUED
                    || a.state() == Executions.State.CLAIMED || a.state() == Executions.State.UNCERTAIN);
        }
        @Override public void insert(Executions.Attempt attempt) { attempts.put(attempt.id(), attempt); }
        @Override public void update(Executions.Attempt attempt) { attempts.put(attempt.id(), attempt); }
        @Override public void outbox(DesktopEvents.Request event) {}
        @Override public void audit(Executions.Attempt attempt, Instant at, String operation, String actorType, UUID actorId) {
            lastActorType = actorType; lastActor = actorId;
        }
        @Override public Executions.Inbox reserveResult(Executions.Seen seen, boolean eligible) {
            return eligible ? Executions.Inbox.NEW : Executions.Inbox.ABSENT;
        }
    }
}
