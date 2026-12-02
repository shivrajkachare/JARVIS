package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.DateTimeException;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static com.jarvis.automation.task.Tasks.fail;
import com.jarvis.automation.task.Tasks.Error;

/** Durable pre-dispatch state. This service never performs or publishes an external action. */
final class Schedules {
    private static final int MAX_ATTEMPTS = 3;
    private static final long LEASE_SECONDS = 30;
    private static final Set<String> ZONES = ZoneId.getAvailableZoneIds();

    enum Frequency { ONCE, DAILY }
    enum State { WAITING, CLAIMED, DISPATCHING, FINISHED, HELD, SKIPPED }
    enum Outcome { COMPLETED, BEFORE_DELIVERY, UNCERTAIN }

    record Spec(Instant firstAt, String zone, Frequency frequency) {
        Spec {
            if (firstAt == null || zone == null || frequency == null || !ZONES.contains(zone)) throw fail(Error.INVALID);
            firstAt = firstAt.truncatedTo(ChronoUnit.MICROS);
        }

        Instant next(Instant occurrence, Instant at) {
            if (frequency == Frequency.ONCE) return null;
            try {
                var timeZone = ZoneId.of(zone);
                LocalTime anchor = firstAt.atZone(timeZone).toLocalTime();
                var localDate = at.atZone(timeZone).toLocalDate();
                var occurrenceDate = occurrence.atZone(timeZone).toLocalDate();
                if (!localDate.isAfter(occurrenceDate)) localDate = occurrenceDate.plusDays(1);
                var next = localDate.atTime(anchor).atZone(timeZone).toInstant();
                return next.isAfter(at) ? next : localDate.plusDays(1).atTime(anchor).atZone(timeZone).toInstant();
            } catch (DateTimeException invalid) {
                throw fail(Error.INVALID);
            }
        }
    }

    record Schedule(UUID id, UUID owner, UUID task, long revision, Spec spec, Instant occurrence,
                    Instant due, State state, int attempts, UUID token, Instant leaseUntil) {
        Schedule change(State next, Instant nextOccurrence, Instant nextDue, int count, UUID claim, Instant expiry) {
            return new Schedule(id, owner, task, revision, spec, nextOccurrence, nextDue, next, count, claim, expiry);
        }
    }
    record Claim(UUID schedule, UUID token, Instant occurrence, Instant until) {}

    interface Authority {
        boolean maySchedule(Tasks.Task task);
        boolean mayDispatch(Tasks.Task task);
    }

    private final ScheduleStore store;
    private final Authority authority;
    private final Clock clock;

    Schedules(ScheduleStore store, Authority authority, Clock clock) {
        this.store = Objects.requireNonNull(store);
        this.authority = Objects.requireNonNull(authority);
        this.clock = Objects.requireNonNull(clock);
    }

    Schedule create(UUID owner, UUID taskId, long revision, Spec spec) {
        if (owner == null) throw fail(Error.DENIED);
        if (taskId == null || revision < 1 || spec == null) throw fail(Error.INVALID);
        var proposed = new Schedule(UUID.randomUUID(), owner, taskId, revision, spec, spec.firstAt(),
                spec.firstAt(), State.WAITING, 0, null, null);
        return store.transact(work -> {
            var task = work.task(owner, taskId);
            if (task == null || !owner.equals(task.owner())) throw fail(Error.NOT_FOUND);
            if (!permitted(() -> authority.maySchedule(task))) throw fail(Error.DENIED);
            if (task.revision().number() != revision) throw fail(Error.STALE);
            var saved = work.reserve(proposed);
            if (saved != null) {
                if (!saved.spec().equals(spec)) throw fail(Error.CONFLICT);
                return saved;
            }
            var at = now();
            var state = Tasks.effectiveState(task, at);
            if (state != Tasks.State.PENDING && state != Tasks.State.APPROVED) throw fail(Error.CONFLICT);
            if (!spec.firstAt().isAfter(at) || !spec.firstAt().isBefore(task.revision().expiresAt())) {
                throw fail(Error.INVALID);
            }
            work.audit(proposed, "CREATED", at);
            return proposed;
        });
    }

    Claim claimDue() {
        return store.transact(work -> {
            var at = now();
            var schedule = work.due(at);
            if (schedule == null) return null;
            if (schedule.state() == State.DISPATCHING) {
                change(work, terminal(schedule, State.HELD), "DISPATCH_UNCERTAIN", at);
                return null;
            }
            if (schedule.state() == State.CLAIMED) {
                change(work, retry(schedule, at), "LEASE_EXPIRED", at);
                return null;
            }
            var lease = schedule.change(State.CLAIMED, schedule.occurrence(), schedule.due(),
                    schedule.attempts() + 1, UUID.randomUUID(), at.plusSeconds(LEASE_SECONDS));
            change(work, lease, "CLAIMED", at);
            return new Claim(lease.id(), lease.token(), lease.occurrence(), lease.leaseUntil());
        });
    }

    /** A future dispatcher must commit this transition before delivery. */
    boolean beginDispatch(Claim claim) {
        return store.transact(work -> {
            var schedule = held(work, claim, State.CLAIMED);
            var task = work.task(schedule.owner(), schedule.task());
            var at = now();
            boolean eligible = task != null && schedule.owner().equals(task.owner())
                    && task.revision().number() == schedule.revision()
                    && Tasks.effectiveState(task, at) == Tasks.State.APPROVED;
            boolean allowed = eligible && permitted(() -> authority.mayDispatch(task));
            at = now();
            if (!at.isBefore(schedule.leaseUntil())) throw fail(Error.STALE);
            if (!allowed || Tasks.effectiveState(task, at) != Tasks.State.APPROVED) {
                change(work, terminal(schedule, State.SKIPPED), "AUTHORITY_DENIED", at);
                return false;
            }
            change(work, schedule.change(State.DISPATCHING, schedule.occurrence(), schedule.due(),
                    schedule.attempts(), schedule.token(), schedule.leaseUntil()), "DISPATCH_STARTED", at);
            return true;
        });
    }

    void finish(Claim claim, Outcome outcome) {
        if (outcome == null) throw fail(Error.INVALID);
        store.transact(work -> {
            var schedule = held(work, claim, State.DISPATCHING);
            var at = now();
            if (!at.isBefore(schedule.leaseUntil())) throw fail(Error.STALE);
            var next = switch (outcome) {
                case BEFORE_DELIVERY -> retry(schedule, at);
                case UNCERTAIN -> terminal(schedule, State.HELD);
                case COMPLETED -> {
                    var occurrence = schedule.spec().next(schedule.occurrence(), at);
                    yield occurrence == null ? terminal(schedule, State.FINISHED)
                            : schedule.change(State.WAITING, occurrence, occurrence, 0, null, null);
                }
            };
            // Audit the completed occurrence before advancing a recurring cursor.
            work.audit(schedule, outcome.name(), at);
            work.update(next);
            return null;
        });
    }

    private static Schedule held(ScheduleStore.Work work, Claim claim, State state) {
        if (claim == null || claim.schedule() == null || claim.token() == null) throw fail(Error.INVALID);
        var schedule = work.lock(claim.schedule());
        if (schedule == null || schedule.state() != state || !claim.token().equals(schedule.token())
                || !schedule.occurrence().equals(claim.occurrence())) throw fail(Error.STALE);
        return schedule;
    }

    private static Schedule retry(Schedule schedule, Instant at) {
        if (schedule.attempts() >= MAX_ATTEMPTS) return terminal(schedule, State.SKIPPED);
        return schedule.change(State.WAITING, schedule.occurrence(), at.plusSeconds(5L * schedule.attempts()),
                schedule.attempts(), null, null);
    }

    private static Schedule terminal(Schedule schedule, State state) {
        return schedule.change(state, schedule.occurrence(), schedule.due(), schedule.attempts(), null, null);
    }

    private static void change(ScheduleStore.Work work, Schedule changed, String event, Instant at) {
        work.audit(changed, event, at);
        work.update(changed);
    }

    private static boolean permitted(java.util.function.BooleanSupplier check) {
        try {
            return check.getAsBoolean();
        } catch (RuntimeException unavailable) {
            throw fail(Error.UNAVAILABLE);
        }
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
