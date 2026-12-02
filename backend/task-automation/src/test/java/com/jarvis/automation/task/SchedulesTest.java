package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import static com.jarvis.automation.task.Schedules.*;
import static org.junit.jupiter.api.Assertions.*;

class SchedulesTest {
    private static final Instant START = Instant.parse("2026-12-02T10:00:00Z");
    private final UUID owner = UUID.randomUUID();
    private final UUID taskId = UUID.randomUUID();
    private Instant now = START;
    private final Fixture store = new Fixture();
    private boolean authorized = true;
    private final Schedules schedules = new Schedules(store, new Authority() {
        @Override public boolean maySchedule(Tasks.Task task) { return authorized; }
        @Override public boolean mayDispatch(Tasks.Task task) { return authorized; }
    }, new Clock() {
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    });

    @Test
    void validatesZoneAndUsesDailyLocalAnchorAcrossDstAndMissedDays() {
        assertThrows(Tasks.Failure.class, () -> new Spec(START, "Invalid/Zone", Frequency.ONCE));
        var first = Instant.parse("2026-03-07T15:00:00Z");
        var spec = new Spec(first, "America/New_York", Frequency.DAILY);
        assertEquals(Instant.parse("2026-03-08T14:00:00Z"), spec.next(first, first.plusSeconds(5)));
        assertEquals(Instant.parse("2026-03-10T14:00:00Z"), spec.next(first, Instant.parse("2026-03-09T15:00:00Z")));
    }

    @Test
    void preventsDuplicateSchedulesAndConcurrentClaims() throws Exception {
        var spec = new Spec(START.plusSeconds(1), "UTC", Frequency.ONCE);
        assertEquals(schedules.create(owner, taskId, 1, spec), schedules.create(owner, taskId, 1, spec));
        assertThrows(Tasks.Failure.class, () -> schedules.create(owner, taskId, 1,
                new Spec(START.plusSeconds(2), "UTC", Frequency.ONCE)));
        now = spec.firstAt();
        try (var threads = Executors.newFixedThreadPool(2)) {
            var first = threads.submit(schedules::claimDue);
            var second = threads.submit(schedules::claimDue);
            assertNotEquals(first.get(2, TimeUnit.SECONDS) == null, second.get(2, TimeUnit.SECONDS) == null);
        }
    }

    @Test
    void expiredApprovalAndLostAuthorityBlockDispatch() {
        var claim = claim();
        store.approvalExpiry = now;
        assertFalse(schedules.beginDispatch(claim));
        assertEquals(State.SKIPPED, store.schedule.state());
        store.schedule = null;
        store.approvalExpiry = START.plusSeconds(300);
        now = START;
        claim = claim();
        authorized = false;
        assertFalse(schedules.beginDispatch(claim));
    }

    @Test
    void abandonedClaimsRetryAndAmbiguousDispatchIsHeld() {
        var first = claim();
        now = first.until();
        assertNull(schedules.claimDue());
        assertEquals(State.WAITING, store.schedule.state());
        now = store.schedule.due();
        var second = schedules.claimDue();
        assertEquals(first.occurrence(), second.occurrence());
        assertNotEquals(first.token(), second.token());
        assertThrows(Tasks.Failure.class, () -> schedules.beginDispatch(first));
        assertTrue(schedules.beginDispatch(second));
        now = second.until();
        assertNull(schedules.claimDue());
        assertEquals(State.HELD, store.schedule.state());
        assertNull(schedules.claimDue());
    }

    @Test
    void knownNonDeliveryGetsAtMostThreeAttempts() {
        var current = claim();
        for (int attempt = 1; attempt <= 3; attempt++) {
            assertEquals(attempt, store.schedule.attempts());
            assertTrue(schedules.beginDispatch(current));
            schedules.finish(current, Outcome.BEFORE_DELIVERY);
            now = store.schedule.due();
            current = schedules.claimDue();
        }
        assertNull(current);
        assertEquals(State.SKIPPED, store.schedule.state());
    }

    private Claim claim() {
        var due = now.plusSeconds(1);
        schedules.create(owner, taskId, 1, new Spec(due, "UTC", Frequency.ONCE));
        now = due;
        return schedules.claimDue();
    }

    private final class Fixture implements ScheduleStore, ScheduleStore.Work {
        private Schedule schedule;
        private Instant approvalExpiry = START.plusSeconds(300);
        @Override public synchronized <T> T transact(Function<Work, T> operation) {
            var previous = schedule;
            try { return operation.apply(this); }
            catch (RuntimeException failure) { schedule = previous; throw failure; }
        }
        @Override public Schedule reserve(Schedule proposed) {
            if (schedule != null) return schedule;
            schedule = proposed;
            return null;
        }
        @Override public Schedule due(Instant at) {
            if (schedule == null) return null;
            return switch (schedule.state()) {
                case WAITING -> at.isBefore(schedule.due()) ? null : schedule;
                case CLAIMED, DISPATCHING -> at.isBefore(schedule.leaseUntil()) ? null : schedule;
                default -> null;
            };
        }
        @Override public Schedule lock(UUID id) { return schedule.id().equals(id) ? schedule : null; }
        @Override public Tasks.Task task(UUID subject, UUID task) {
            return owner.equals(subject) && taskId.equals(task) ? new Tasks.Task(task, subject, new Tasks.Revision(1,
                    new Tasks.Action("test.proposal", task, "a".repeat(64)), START.plusSeconds(3600)),
                    Tasks.State.APPROVED, approvalExpiry) : null;
        }
        @Override public void update(Schedule changed) { schedule = changed; }
        @Override public void audit(Schedule schedule, String event, Instant at) {}
    }
}
