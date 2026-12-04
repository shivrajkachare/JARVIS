package com.jarvis.automation.task;

import java.time.LocalDate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NaukriProfilesTest {
    private final UUID owner = UUID.randomUUID(), profile = UUID.randomUUID();
    private UUID version = UUID.randomUUID();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-04T09:00:00Z"), ZoneOffset.UTC);
    private final Tasks tasks = new Tasks(new TasksTest.Fixture(), (actor, op, id, revision) -> owner.equals(actor), clock);
    private final NaukriProfiles.PreviewStore store = new NaukriProfiles.PreviewStore();

    private NaukriProfiles open(Clock at) {
        return new NaukriProfiles(store, tasks, (actor, op, id) -> owner.equals(actor) && profile.equals(id),
                (actor, id) -> new NaukriProfiles.Verified(actor, id, version, List.of(), List.of(), List.of(),
                        new NaukriProfiles.Text("Prior headline", "Prior summary")),
                (actor, id, day) -> DurableJobs.JSON.writeValueAsBytes(new NaukriProfiles.Plan(1, version, day, 0)), at);
    }

    @Test void reopensDailyReviewAndCarriesOnlyCompletedTextForward() {
        var reviews = open(clock);
        var first = reviews.prepare(owner, profile, ZoneOffset.UTC);
        var task = first.update().task();
        assertEquals(Tasks.State.PENDING, first.review());
        assertEquals(first, open(clock).prepare(owner, profile, ZoneOffset.UTC));
        assertEquals(Tasks.Error.CONFLICT, assertThrows(Tasks.Failure.class,
                () -> reviews.recordManualCompletion(owner, profile, task)).error);
        var approved = reviews.decide(owner, profile, task, "daily-profile-approve", Tasks.Decision.APPROVE,
                clock.instant().plusSeconds(60));
        assertEquals(Tasks.State.APPROVED, approved.review());
        var completed = reviews.recordManualCompletion(owner, profile, task);
        assertEquals(clock.instant(), completed.update().manuallyCompletedAt());
        assertEquals(completed, open(clock).recordManualCompletion(owner, profile, task));
        var tomorrow = open(Clock.offset(clock, java.time.Duration.ofDays(1)));
        var unchanged = tomorrow.prepare(owner, profile, ZoneOffset.UTC);
        assertEquals(completed.update().proposal().proposed(), unchanged.update().proposal().previous());
        assertNull(unchanged.update().task());
        assertEquals(List.of(completed, unchanged), tomorrow.history(owner, profile));
    }

    @Test void rejectsStaleEvidenceRejectedApprovalAndWrongOwner() {
        var reviews = open(clock);
        var update = reviews.prepare(owner, profile, ZoneOffset.UTC).update();
        assertEquals(Tasks.State.REJECTED, reviews.decide(owner, profile, update.task(), "daily-profile-reject",
                Tasks.Decision.REJECT, null).review());
        assertEquals(Tasks.Error.CONFLICT, assertThrows(Tasks.Failure.class,
                () -> reviews.recordManualCompletion(owner, profile, update.task())).error);
        version = UUID.randomUUID();
        assertEquals(Tasks.Error.STALE, assertThrows(Tasks.Failure.class,
                () -> reviews.prepare(owner, profile, ZoneOffset.UTC)).error);
        assertEquals(Tasks.Error.DENIED, assertThrows(Tasks.Failure.class,
                () -> reviews.history(UUID.randomUUID(), profile)).error);
    }

    private static NaukriProfiles.Employment job(String start, String end, boolean relevant) {
        return new NaukriProfiles.Employment("Sample employer", "Sample developer", LocalDate.parse(start),
                end == null ? null : LocalDate.parse(end), relevant, UUID.randomUUID());
    }

    @Test void countsOverlappingEmploymentOnceAndSeparatesRelevantExperience() {
        var jobs = List.of(job("2024-01-01", "2024-01-10", false), job("2024-01-05", "2024-01-15", true),
                job("2024-01-20", null, true), job("2025-01-01", null, true));
        assertEquals(new NaukriProfiles.Experience(17, 13), NaukriProfiles.experience(jobs, LocalDate.parse("2024-01-21")));
        assertEquals(new NaukriProfiles.Experience(18, 14), NaukriProfiles.experience(jobs, LocalDate.parse("2024-01-22")));
    }

    @Test void excludesFutureEmploymentAndRejectsInvalidDates() {
        assertEquals(new NaukriProfiles.Experience(0, 0), NaukriProfiles.experience(List.of(job("2025-01-01", null, true)), LocalDate.parse("2024-01-01")));
        assertThrows(Tasks.Failure.class, () -> job("2024-01-10", "2024-01-01", true));
    }
}
