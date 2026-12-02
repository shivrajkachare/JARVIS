package com.jarvis.automation.task;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/** Task authority boundary. Its inputs must originate from an authenticated Java ingress. */
final class Tasks {
    enum State { PENDING, APPROVED, REJECTED, REVOKED, EXPIRED, CANCELLED }
    enum Operation { LIST, READ, CREATE, REVISE, DECIDE, REVOKE, EXPIRE, CANCEL }
    enum Decision { APPROVE, REJECT }
    enum Error { INVALID, DENIED, NOT_FOUND, CONFLICT, STALE, UNAVAILABLE }

    static final class Failure extends RuntimeException {
        final Error error;
        Failure(Error error) {
            super(error.name());
            this.error = error;
        }
    }

    /** Digest binds canonical parameters supplied by an approved action-specific adapter in a later phase. */
    record Action(String operation, UUID target, String parametersDigest) {
        Action {
            if (operation == null || !operation.matches("[a-z][a-z0-9._-]{0,79}") || target == null
                    || parametersDigest == null || !parametersDigest.matches("[0-9a-f]{64}")) throw fail(Error.INVALID);
        }
    }

    record Revision(long number, Action action, Instant expiresAt) {}
    record Task(UUID id, UUID owner, Revision revision, State state, Instant approvalExpiresAt) {}
    /** Historical receipt for a command, without current approval authority. */
    record Receipt(UUID taskId, long revision, State state) {}
    record Replay(String fingerprint, Receipt receipt) {}
    record Audit(UUID id, UUID owner, UUID taskId, long revision, Operation operation, State state, Instant at,
                 Instant approvalExpiresAt) {}

    sealed interface Command permits Create, Revise, Decide, Transition {
        Operation operation();
        default UUID target() { return null; }
        default long expectedRevision() { return 0; }
    }
    record Create(Action action, Instant expiresAt) implements Command {
        public Operation operation() { return Operation.CREATE; }
    }
    record Revise(UUID target, long expectedRevision, Action action, Instant expiresAt) implements Command {
        public Operation operation() { return Operation.REVISE; }
    }
    record Decide(UUID target, long expectedRevision, Decision decision, Instant approvalExpiresAt) implements Command {
        public Operation operation() { return Operation.DECIDE; }
    }
    record Transition(UUID target, long expectedRevision, Operation operation) implements Command {
        Transition {
            if (operation != Operation.REVOKE && operation != Operation.EXPIRE && operation != Operation.CANCEL) {
                throw fail(Error.INVALID);
            }
        }
    }

    @FunctionalInterface
    interface Authority {
        /** Check current owner permission and operation-specific requirements, including approval authority. */
        boolean permits(UUID owner, Operation operation, UUID taskId, Revision revision);
    }

    private final TaskStore store;
    private final Authority authority;
    private final Clock clock;

    Tasks(TaskStore store, Authority authority, Clock clock) {
        this.store = Objects.requireNonNull(store);
        this.authority = Objects.requireNonNull(authority);
        this.clock = Objects.requireNonNull(clock);
    }

    java.util.List<Task> list(UUID owner, UUID after, int limit) {
        if (owner == null) throw fail(Error.DENIED);
        if (limit < 1 || limit > 100) throw fail(Error.INVALID);
        check(owner, Operation.LIST, null, null);
        return store.transact(work -> work.list(owner, after, limit).stream().map(task -> {
            if (!owner.equals(task.owner())) throw fail(Error.UNAVAILABLE);
            check(owner, Operation.READ, task.id(), task.revision());
            return view(task);
        }).toList());
    }

    Task read(UUID owner, UUID id) {
        if (owner == null) throw fail(Error.DENIED);
        if (id == null) throw fail(Error.INVALID);
        return store.transact(work -> {
            var task = owned(work, owner, id);
            check(owner, Operation.READ, id, task.revision());
            return view(task);
        });
    }

    Receipt submit(UUID owner, String key, Command command) {
        if (owner == null) throw fail(Error.DENIED);
        if (key == null || !key.matches("[A-Za-z0-9_-]{16,128}") || command == null
                || (!(command instanceof Create) && (command.target() == null || command.expectedRevision() < 1))) {
            throw fail(Error.INVALID);
        }
        var hash = digest(key);
        var fingerprint = fingerprint(command);
        return store.transact(work -> {
            // Claim the idempotency key before acquiring any task lock.
            var replay = work.reserve(owner, hash, fingerprint);
            if (replay != null) {
                if (!fingerprint.equals(replay.fingerprint())) throw fail(Error.CONFLICT);
                var task = owned(work, owner, replay.receipt().taskId());
                var revision = work.revision(owner, task.id(), replay.receipt().revision());
                if (revision == null) throw fail(Error.UNAVAILABLE);
                check(owner, command.operation(), command.target(), revision);
                return replay.receipt();
            }

            var previous = command instanceof Create ? null : owned(work, owner, command.target());
            if (previous != null) {
                check(owner, command.operation(), command.target(), previous.revision());
                if (previous.revision().number() != command.expectedRevision()) throw fail(Error.STALE);
            }
            var at = now();
            var changed = apply(owner, command, previous, at);
            if (previous == null || command instanceof Revise) {
                check(owner, command.operation(), command.target(), changed.revision());
                at = now();
                deadline(changed.revision().expiresAt(), at);
            }
            if (previous == null) {
                work.insert(changed);
            } else {
                work.update(changed, command instanceof Revise);
            }
            work.audit(new Audit(UUID.randomUUID(), owner, changed.id(), changed.revision().number(),
                    command.operation(), changed.state(), at, changed.approvalExpiresAt()));
            var result = new Receipt(changed.id(), changed.revision().number(), changed.state());
            work.complete(owner, hash, result);
            return result;
        });
    }

    private static Task apply(UUID owner, Command command, Task previous, Instant at) {
        return switch (command) {
            case Create create -> new Task(UUID.randomUUID(), owner,
                    new Revision(1, action(create.action()), deadline(create.expiresAt(), at)), State.PENDING, null);
            case Revise revise -> {
                if (previous.state() == State.CANCELLED || previous.revision().number() == Long.MAX_VALUE) {
                    throw fail(Error.CONFLICT);
                }
                yield new Task(previous.id(), owner, new Revision(previous.revision().number() + 1,
                        action(revise.action()), deadline(revise.expiresAt(), at)), State.PENDING, null);
            }
            case Decide decide -> {
                if (effectiveState(previous, at) != State.PENDING) throw fail(Error.CONFLICT);
                if (decide.decision() == null) throw fail(Error.INVALID);
                if (decide.decision() == Decision.REJECT) {
                    if (decide.approvalExpiresAt() != null) throw fail(Error.INVALID);
                    yield transition(previous, State.REJECTED, null);
                }
                var expiry = deadline(decide.approvalExpiresAt(), at);
                if (expiry.isAfter(previous.revision().expiresAt())) throw fail(Error.INVALID);
                yield transition(previous, State.APPROVED, expiry);
            }
            case Transition change -> {
                var effective = effectiveState(previous, at);
                yield switch (change.operation()) {
                    case REVOKE -> {
                        if (effective != State.APPROVED) throw fail(Error.CONFLICT);
                        yield transition(previous, State.REVOKED, null);
                    }
                    case EXPIRE -> {
                        if (effective != State.EXPIRED || previous.state() == State.EXPIRED) throw fail(Error.CONFLICT);
                        yield transition(previous, State.EXPIRED, null);
                    }
                    case CANCEL -> {
                        if (effective == State.CANCELLED) throw fail(Error.CONFLICT);
                        yield transition(previous, State.CANCELLED, null);
                    }
                    default -> throw fail(Error.INVALID);
                };
            }
        };
    }

    private void check(UUID owner, Operation operation, UUID id, Revision revision) {
        boolean permitted;
        try {
            permitted = authority.permits(owner, operation, id, revision);
        } catch (RuntimeException unavailable) {
            throw fail(Error.UNAVAILABLE);
        }
        if (!permitted) throw fail(Error.DENIED);
    }

    private static Task owned(TaskStore.Work work, UUID owner, UUID id) {
        var task = work.lock(owner, id);
        if (task == null || !owner.equals(task.owner())) throw fail(Error.NOT_FOUND);
        return task;
    }

    private Task view(Task task) {
        var state = effectiveState(task, now());
        return state == task.state() ? task : transition(task, state, null);
    }

    static State effectiveState(Task task, Instant at) {
        return switch (task.state()) {
            case PENDING -> at.isBefore(task.revision().expiresAt()) ? State.PENDING : State.EXPIRED;
            case APPROVED -> task.approvalExpiresAt() != null && at.isBefore(task.approvalExpiresAt())
                    && at.isBefore(task.revision().expiresAt()) ? State.APPROVED : State.EXPIRED;
            default -> task.state();
        };
    }

    private static Task transition(Task task, State state, Instant expiry) {
        return new Task(task.id(), task.owner(), task.revision(), state, expiry);
    }

    private static Action action(Action action) {
        if (action == null) throw fail(Error.INVALID);
        return action;
    }

    private static Instant deadline(Instant expiry, Instant at) {
        if (expiry == null) throw fail(Error.INVALID);
        var normalized = expiry.truncatedTo(ChronoUnit.MICROS);
        if (!normalized.isAfter(at)) throw fail(Error.INVALID);
        return normalized;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    static Failure fail(Error error) {
        return new Failure(error);
    }

    private static String fingerprint(Command command) {
        String arguments = switch (command) {
            case Create create -> actionKey(create.action()) + "|" + create.expiresAt();
            case Revise revise -> actionKey(revise.action()) + "|" + revise.expiresAt();
            case Decide decide -> decide.decision() + "|" + decide.approvalExpiresAt();
            case Transition ignored -> "";
        };
        return digest("task-v1|" + command.operation() + "|" + command.target()
                + "|" + command.expectedRevision() + "|" + arguments);
    }

    private static String actionKey(Action value) {
        var action = action(value);
        return action.operation() + "|" + action.target() + "|" + action.parametersDigest();
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }
}
