package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import com.jarvis.automation.task.Tasks.Error;
import static com.jarvis.automation.task.Tasks.fail;

final class Executions {
    enum State { QUEUED, CLAIMED, SUCCEEDED, FAILED, REFUSED, UNCERTAIN, EXPIRED }
    enum Phase { QUEUE, CLAIM, RECONCILE }
    enum Result { APPLIED, DUPLICATE, REJECTED }
    enum Inbox { NEW, DUPLICATE, CONFLICT, ABSENT }
    record Attempt(UUID id, UUID owner, UUID task, long revision, UUID worker, UUID run, UUID event,
                   Instant expiresAt, State state, String resultCode) {
        Attempt state(State next, String code) {
            return new Attempt(id, owner, task, revision, worker, run, event, expiresAt, next, code);
        }
    }
    /** Informational receipt only. A duplicate claim never returns action data. */
    record Claim(UUID attempt, UUID task, UUID worker, Tasks.Revision revision, Instant expiresAt) {}
    record Seen(UUID worker, DesktopEvents.Report report) {}

    @FunctionalInterface
    interface Authority {
        boolean permits(Tasks.Task task, UUID worker, Phase phase);
    }

    interface Store {
        <T> T transact(Function<Work,T> operation);
        interface Work {
            Tasks.Task task(UUID owner, UUID task);
            Attempt findRun(UUID owner, UUID task, UUID run);
            Attempt lock(UUID id);
            boolean active(UUID owner, UUID task);
            void insert(Attempt attempt);
            void update(Attempt attempt);
            void outbox(DesktopEvents.Request event);
            void audit(Attempt attempt, Instant at, String operation, String actorType, UUID actorId);
            Inbox reserveResult(Seen seen, boolean eligible);
        }
    }

    private final Store store;
    private final Authority authority;
    private final Clock clock;

    Executions(Store store, Authority authority, Clock clock) {
        this.store = Objects.requireNonNull(store);
        this.authority = Objects.requireNonNull(authority);
        this.clock = Objects.requireNonNull(clock);
    }

    /** Only the trusted Java caller may supply the stable run and select a worker. */
    Attempt queue(UUID owner, UUID taskId, long revision, UUID run, UUID worker) {
        if (owner == null || taskId == null || run == null || worker == null || revision < 1 || revision > 9_007_199_254_740_991L) throw fail(Error.INVALID);
        return store.transact(work -> {
            var task = work.task(owner, taskId);
            if (task == null || !owner.equals(task.owner())) throw fail(Error.NOT_FOUND);
            if (task.revision().number() != revision) throw fail(Error.STALE);
            if (!permitted(task, worker, Phase.QUEUE)) throw fail(Error.DENIED);
            var at = now();
            var prior = work.findRun(owner, taskId, run);
            if (prior != null) {
                if (!worker.equals(prior.worker()) || revision != prior.revision()) throw fail(Error.CONFLICT);
                return prior;
            }
            if (Tasks.effectiveState(task, at) != Tasks.State.APPROVED) throw fail(Error.DENIED);
            if (work.active(owner, taskId)) throw fail(Error.CONFLICT);
            var expiry = at.plusSeconds(30);
            if (task.approvalExpiresAt().isBefore(expiry)) expiry = task.approvalExpiresAt();
            if (task.revision().expiresAt().isBefore(expiry)) expiry = task.revision().expiresAt();
            var queued = new Attempt(UUID.randomUUID(), owner, taskId, revision, worker, run, UUID.randomUUID(), expiry,
                    State.QUEUED, null);
            work.insert(queued);
            work.outbox(new DesktopEvents.Request(queued.event(), at, taskId, revision, queued.id(), worker, run));
            work.audit(queued, at, "QUEUED", "OWNER", owner);
            return queued;
        });
    }

    /** The worker ID comes from accepted workload authentication, never from event payloads. */
    Claim claim(UUID id, UUID verifiedWorker) {
        return store.transact(work -> {
            var attempt = known(work, id, verifiedWorker);
            if (attempt.state() != State.QUEUED) return null;
            var task = work.task(attempt.owner(), attempt.task());
            boolean fresh = task != null && attempt.owner().equals(task.owner()) && task.revision().number() == attempt.revision()
                    && permitted(task, verifiedWorker, Phase.CLAIM);
            var at = now();
            if (!at.isBefore(attempt.expiresAt()) || !fresh || Tasks.effectiveState(task, at) != Tasks.State.APPROVED) {
                change(work, attempt.state(State.REFUSED, "AUTHORITY_DENIED"), at, "REFUSED", "WORKER", verifiedWorker);
                return null;
            }
            change(work, attempt.state(State.CLAIMED, null), at, "CLAIMED", "WORKER", verifiedWorker);
            return new Claim(id, task.id(), verifiedWorker, task.revision(), attempt.expiresAt());
        });
    }

    Result report(UUID verifiedWorker, UUID partitionKey, DesktopEvents.Report report) {
        if (verifiedWorker == null || report == null || !report.valid() || !report.aggregateId().equals(partitionKey)) {
            return Result.REJECTED;
        }
        return store.transact(work -> {
            var attempt = work.lock(report.attemptId());
            if (attempt == null || !verifiedWorker.equals(attempt.worker())
                    || !attempt.task().equals(report.aggregateId()) || !attempt.event().equals(report.causationId())
                    || !attempt.run().equals(report.correlationId())) return Result.REJECTED;
            var next = State.valueOf(report.outcome().name());
            var eligible = attempt.state() == State.CLAIMED
                    || (attempt.state() == next && report.code().equals(attempt.resultCode()));
            var seen = new Seen(verifiedWorker, report);
            var inbox = work.reserveResult(seen, eligible);
            if (inbox == Inbox.DUPLICATE) return Result.DUPLICATE;
            if (inbox != Inbox.NEW) return Result.REJECTED;
            if (attempt.state() == next) return Result.DUPLICATE;
            change(work, attempt.state(next, report.code()), now(), "REPORTED", "WORKER", verifiedWorker);
            return Result.APPLIED;
        });
    }

    void expire(UUID id) {
        store.transact(work -> {
            var attempt = work.lock(id);
            if (attempt == null) throw fail(Error.NOT_FOUND);
            var at = now();
            if (at.isBefore(attempt.expiresAt())) return null;
            if (attempt.state() == State.CLAIMED) {
                change(work, attempt.state(State.UNCERTAIN, "EXTERNAL_EFFECT_UNCONFIRMED"), at, "LEASE_EXPIRED", "SERVICE", null);
            } else if (attempt.state() == State.QUEUED) {
                change(work, attempt.state(State.EXPIRED, "CLAIM_NOT_STARTED"), at, "LEASE_EXPIRED", "SERVICE", null);
            }
            return null;
        });
    }

    void reconcile(UUID owner, UUID id, DesktopEvents.Outcome confirmed) {
        if (owner == null || confirmed != DesktopEvents.Outcome.SUCCEEDED && confirmed != DesktopEvents.Outcome.FAILED) {
            throw fail(Error.INVALID);
        }
        store.transact(work -> {
            var attempt = work.lock(id);
            if (attempt == null || !owner.equals(attempt.owner())) throw fail(Error.NOT_FOUND);
            var task = work.task(owner, attempt.task());
            if (task == null || !permitted(task, owner, Phase.RECONCILE)) throw fail(Error.DENIED);
            if (attempt.state() != State.UNCERTAIN) throw fail(Error.CONFLICT);
            change(work, attempt.state(State.valueOf(confirmed.name()), "RECONCILED"), now(), "RECONCILED", "OWNER", owner);
            return null;
        });
    }

    private static Attempt known(Store.Work work, UUID id, UUID worker) {
        if (id == null || worker == null) throw fail(Error.DENIED);
        var attempt = work.lock(id);
        if (attempt == null || !worker.equals(attempt.worker())) throw fail(Error.NOT_FOUND);
        return attempt;
    }

    private boolean permitted(Tasks.Task task, UUID worker, Phase phase) {
        try {
            return authority.permits(task, worker, phase);
        } catch (RuntimeException failure) {
            throw fail(Error.UNAVAILABLE);
        }
    }

    private static void change(Store.Work work, Attempt attempt, Instant at, String operation, String actorType, UUID actorId) {
        work.update(attempt);
        work.audit(attempt, at, operation, actorType, actorId);
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
