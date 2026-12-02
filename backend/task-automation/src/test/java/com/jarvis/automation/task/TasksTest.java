package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

import com.jarvis.automation.task.Tasks.Error;
import static com.jarvis.automation.task.Tasks.*;
import static org.junit.jupiter.api.Assertions.*;

class TasksTest {
    private static final Instant START = Instant.parse("2026-12-02T10:00:00Z");
    private static final UUID OWNER = UUID.randomUUID();
    private static final Action ACTION = new Action("desktop.proposal", UUID.randomUUID(), "a".repeat(64));
    private final Fixture store = new Fixture();
    private Instant now = START;
    private Operation denied;
    private boolean unavailable;
    private final Tasks tasks = new Tasks(store, (owner, operation, task, revision) -> {
        if (unavailable) throw new IllegalStateException("private diagnostic");
        return operation != denied;
    }, new Clock() {
        public Instant instant() { return now; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    });

    @Test
    void approvalBindsExactRevisionAndRevocationCannotBeReversedByReplay() {
        var created = create();
        var approve = new Decide(created.taskId(), 1, Decision.APPROVE, START.plusSeconds(30));
        var approval = tasks.submit(OWNER, key(2), approve);
        assertEquals(State.APPROVED, approval.state());
        assertEquals(State.REVOKED, tasks.submit(OWNER, key(3), new Transition(created.taskId(), 1, Operation.REVOKE)).state());
        assertEquals(approval, tasks.submit(OWNER, key(2), approve));
        assertEquals(State.REVOKED, tasks.read(OWNER, created.taskId()).state());
        var revised = tasks.submit(OWNER, key(4), new Revise(created.taskId(), 1,
                new Action("desktop.proposal", ACTION.target(), "b".repeat(64)), START.plusSeconds(60)));
        assertEquals(new Receipt(created.taskId(), 2, State.PENDING), revised);
        assertEquals(Error.STALE, assertThrows(Failure.class, () -> tasks.submit(OWNER, key(5), approve)).error);
        assertEquals(ACTION, store.revisions.get(new RevisionKey(OWNER, created.taskId(), 1)).action());
        assertEquals(List.of(Operation.CREATE, Operation.DECIDE, Operation.REVOKE, Operation.REVISE),
                store.audit.stream().map(Audit::operation).toList());
    }

    @Test
    void expiryIsExclusiveAndExplicitExpirationIsAudited() {
        var created = create();
        var expiry = START.plusSeconds(10);
        tasks.submit(OWNER, key(2), new Decide(created.taskId(), 1, Decision.APPROVE, expiry));
        now = expiry;
        assertEquals(State.EXPIRED, tasks.read(OWNER, created.taskId()).state());
        assertEquals(Error.CONFLICT, assertThrows(Failure.class, () ->
                tasks.submit(OWNER, key(3), new Transition(created.taskId(), 1, Operation.REVOKE))).error);
        assertEquals(State.EXPIRED, tasks.submit(OWNER, key(4), new Transition(created.taskId(), 1, Operation.EXPIRE)).state());
        assertEquals(Operation.EXPIRE, store.audit.getLast().operation());
    }

    @Test
    void scopesOwnersAndAuthorizationAndRejectsMismatchedReplay() {
        var created = create();
        assertEquals(Error.NOT_FOUND, assertThrows(Failure.class,
                () -> tasks.read(UUID.randomUUID(), created.taskId())).error);
        denied = Operation.DECIDE;
        assertEquals(Error.DENIED, assertThrows(Failure.class, () -> tasks.submit(OWNER, key(2),
                new Decide(created.taskId(), 1, Decision.APPROVE, START.plusSeconds(15)))).error);
        denied = null;
        unavailable = true;
        var failure = assertThrows(Failure.class, () -> tasks.read(OWNER, created.taskId()));
        assertEquals(Error.UNAVAILABLE, failure.error);
        assertEquals("UNAVAILABLE", failure.getMessage());
        unavailable = false;
        assertEquals(Error.CONFLICT, assertThrows(Failure.class,
                () -> tasks.submit(OWNER, key(1), new Create(ACTION, START.plusSeconds(61)))).error);
        assertEquals(State.PENDING, tasks.read(OWNER, created.taskId()).state());
        assertEquals(1, store.audit.size());
    }

    @Test
    void rejectionAndCancellationBlockApprovalAndFurtherRevisions() {
        var created = create();
        assertEquals(State.REJECTED, tasks.submit(OWNER, key(2),
                new Decide(created.taskId(), 1, Decision.REJECT, null)).state());
        assertEquals(Error.CONFLICT, assertThrows(Failure.class, () -> tasks.submit(OWNER, key(3),
                new Decide(created.taskId(), 1, Decision.APPROVE, START.plusSeconds(15)))).error);
        assertEquals(State.CANCELLED, tasks.submit(OWNER, key(4),
                new Transition(created.taskId(), 1, Operation.CANCEL)).state());
        assertEquals(Error.CONFLICT, assertThrows(Failure.class, () -> tasks.submit(OWNER, key(5),
                new Revise(created.taskId(), 1, ACTION, START.plusSeconds(90)))).error);
    }

    @Test
    void rollsBackStateAndIdempotencyOnAuditFailureAndReconcilesLostAcknowledgement() {
        store.failAudit = true;
        assertThrows(Failure.class, this::create);
        assertTrue(store.tasks.isEmpty());
        assertTrue(store.commands.isEmpty());
        assertTrue(store.revisions.isEmpty());
        store.failAudit = false;
        store.loseAck = true;
        assertThrows(Failure.class, this::create);
        store.loseAck = false;
        assertEquals(create(), create());
        assertEquals(1, store.audit.size());
    }

    @Test
    void concurrentIdenticalCommandsShareOneReceiptAndAudit() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(this::create);
            var second = pool.submit(this::create);
            assertEquals(first.get(2, TimeUnit.SECONDS), second.get(2, TimeUnit.SECONDS));
            assertEquals(1, store.audit.size());
        }
    }

    private Receipt create() {
        return tasks.submit(OWNER, key(1), new Create(ACTION, START.plusSeconds(60)));
    }

    private static String key(int suffix) { return "test-task-command-" + suffix; }

    private record Owned(UUID owner, UUID task) {}
    private record RevisionKey(UUID owner, UUID task, long revision) {}
    private record CommandKey(UUID owner, String digest) {}

    static final class Fixture implements TaskStore, TaskStore.Work {
        private Map<Owned, Task> tasks = new HashMap<>();
        private Map<RevisionKey, Revision> revisions = new HashMap<>();
        private Map<CommandKey, Replay> commands = new HashMap<>();
        private List<Audit> audit = new ArrayList<>();
        private boolean failAudit;
        private boolean loseAck;

        @Override public synchronized <T> T transact(Function<Work, T> operation) {
            var priorTasks = new HashMap<>(tasks);
            var priorRevisions = new HashMap<>(revisions);
            var priorCommands = new HashMap<>(commands);
            var priorAudit = new ArrayList<>(audit);
            T result;
            try {
                result = operation.apply(this);
            } catch (RuntimeException failure) {
                tasks = priorTasks;
                revisions = priorRevisions;
                commands = priorCommands;
                audit = priorAudit;
                throw failure;
            }
            if (loseAck) throw fail(Error.UNAVAILABLE);
            return result;
        }
        @Override public Replay reserve(UUID owner, String hash, String fingerprint) {
            return commands.putIfAbsent(new CommandKey(owner, hash), new Replay(fingerprint, null));
        }
        @Override public List<Task> list(UUID owner, UUID after, int limit) {
            return tasks.values().stream().filter(t -> t.owner().equals(owner))
                    .filter(t -> after == null || t.id().toString().compareTo(after.toString()) > 0)
                    .sorted(java.util.Comparator.comparing(t -> t.id().toString())).limit(limit).toList();
        }
        @Override public Task lock(UUID owner, UUID id) { return tasks.get(new Owned(owner, id)); }
        @Override public Revision revision(UUID owner, UUID id, long number) {
            return revisions.get(new RevisionKey(owner, id, number));
        }
        @Override public void insert(Task task) { update(task, true); }
        @Override public void update(Task task, boolean appendRevision) {
            tasks.put(new Owned(task.owner(), task.id()), task);
            if (appendRevision) {
                assertNull(revisions.putIfAbsent(new RevisionKey(task.owner(), task.id(), task.revision().number()),
                        task.revision()));
            }
        }
        @Override public void audit(Audit entry) {
            if (failAudit) throw fail(Error.UNAVAILABLE);
            audit.add(entry);
        }
        @Override public void complete(UUID owner, String hash, Receipt receipt) {
            var key = new CommandKey(owner, hash);
            commands.put(key, new Replay(commands.get(key).fingerprint(), receipt));
        }
    }
}
