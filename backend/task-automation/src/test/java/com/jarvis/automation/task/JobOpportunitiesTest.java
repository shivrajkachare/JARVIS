package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static com.jarvis.automation.task.JobListingProvider.Source.*;
import static com.jarvis.automation.task.JobOpportunities.Stage.*;
import static org.junit.jupiter.api.Assertions.*;

class JobOpportunitiesTest {
    final UUID owner = UUID.randomUUID();
    final Instant now = Instant.parse("2026-12-03T20:00:00Z");
    final Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    boolean allowed = true;
    final JobOpportunities jobs = new JobOpportunities((actor, operation, id) -> allowed, clock);
    final Tasks tasks = new Tasks(new TasksTest.Fixture(), (actor, operation, id, revision) -> allowed, clock);

    JobListingProvider manual(JobListingProvider.Source source, String id, String req) {
        return new JobListingProvider.Manual(new JobListingProvider.Listing(source, id, " Example  Labs ", req,
                "Platform Engineer", List.of("Python", "Java")));
    }

    JobOpportunities.Opportunity shortlisted() {
        var job = jobs.intake(owner, manual(MANUAL, "listing", "req1"));
        return jobs.track(owner, job.id(), 1, SHORTLISTED);
    }

    @Test void deduplicatesCrossPostsAndConflictsWithoutMergingDistinctVacanciesOrOwners() {
        var original = jobs.intake(owner, manual(LINKEDIN, "p1", "Req1"));
        var alias = manual(NAUKRI, "q1", "req1");
        assertEquals(original, jobs.intake(owner, alias));
        assertEquals(original, jobs.intake(owner, alias));
        assertThrows(Tasks.Failure.class, () -> jobs.intake(owner, manual(NAUKRI, "q1", "req2")));
        assertNotEquals(original.id(), jobs.intake(owner, manual(NAUKRI, "q2", "req2")).id());
        UUID other = UUID.randomUUID();
        assertNotEquals(original.id(), jobs.intake(other, alias).id());
        assertThrows(Tasks.Failure.class, () -> jobs.read(other, original.id()));
        assertEquals(Map.of(DISCOVERED, 2L), jobs.summary(owner, LocalDate.parse("2026-12-03"), ZoneOffset.UTC).arrivals());
    }

    @Test void disabledProvidersAndInvalidListingsNeverReachTheLedger() {
        for (var provider : JobListingProvider.External.values()) {
            assertThrows(UnsupportedOperationException.class, () -> jobs.intake(owner, provider));
        }
        assertThrows(IllegalArgumentException.class, () -> manual(MANUAL, "https://invalid.example", "req"));
        assertThrows(IllegalArgumentException.class, () -> new JobListingProvider.Listing(MANUAL, "id", "Firm",
                "req", "title", List.of("Java", " java ")));
        allowed = false;
        assertThrows(Tasks.Failure.class, this::shortlisted);
        assertThrows(Tasks.Failure.class, () -> jobs.summary(owner, LocalDate.now(clock), ZoneOffset.UTC));
    }

    @Test void concurrentReservationCreatesOneApplicationAndUncertainOutcomePreventsRestart() throws Exception {
        var job = shortlisted();
        Callable<Boolean> reserve = () -> {
            try {
                jobs.track(owner, job.id(), job.revision(), PREPARING);
                return true;
            } catch (Tasks.Failure stale) {
                assertEquals(Tasks.Error.STALE, stale.error);
                return false;
            }
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = pool.invokeAll(List.of(reserve, reserve));
            assertNotEquals(results.get(0).get(), results.get(1).get());
        }
        var application = jobs.read(owner, job.id()).applicationId();
        assertNotNull(application);
        jobs.track(owner, job.id(), 3, SUBMISSION_UNCERTAIN);
        assertThrows(Tasks.Failure.class, () -> jobs.track(owner, job.id(), 4, PREPARING));
        assertThrows(Tasks.Failure.class, () -> jobs.prepare(owner, job.id(), UUID.randomUUID(), JobPreparation.Kind.APPLICATION, null));
        jobs.track(owner, job.id(), 4, APPLIED);
        jobs.track(owner, job.id(), 5, INTERVIEW);
        assertEquals(application, jobs.track(owner, job.id(), 6, CLOSED).applicationId());
        assertThrows(Tasks.Failure.class, () -> jobs.track(owner, job.id(), 7, PREPARING));
        var zone = ZoneId.of("Asia/Kolkata");
        assertTrue(jobs.summary(owner, LocalDate.parse("2026-12-03"), zone).arrivals().isEmpty());
        assertEquals(7, jobs.summary(owner, LocalDate.parse("2026-12-04"), zone).arrivals().size());
    }

    @Test void previewBeforeShortlistingDoesNotReserveAnApplicationOrPermitApplicationReview() {
        var job = jobs.intake(owner, manual(MANUAL, "manual-01", "req1"));
        var request = jobs.prepare(owner, job.id(), UUID.randomUUID(), JobPreparation.Kind.APPLICATION, null);
        var preview = new JobPreparation.Draft(request, UUID.randomUUID(), Map.of(), request.requiredSkills(),
                "I am interested in this role.");
        var refused = assertThrows(Tasks.Failure.class, () -> jobs.requestReview(owner, request, preview, tasks,
                "preview-review-0001", now.plusSeconds(90)));
        assertEquals(Tasks.Error.CONFLICT, refused.error);
        assertEquals(job, jobs.read(owner, job.id()));
        assertNull(job.applicationId());
        assertTrue(tasks.list(owner, null, 1).isEmpty());
    }

    @Test void pythonContractRoundTripsAndReviewBindsCurrentRevisionBodyAndRecipient() throws Exception {
        var mapper = new JsonMapper();
        JobPreparation.Draft sample;
        try (var stream = getClass().getResourceAsStream("/jobs/preparation-v1.json")) {
            var tree = mapper.readTree(stream);
            sample = mapper.treeToValue(tree, JobPreparation.Draft.class);
            assertEquals(tree, mapper.readTree(mapper.writeValueAsBytes(sample)));
        }
        var job = shortlisted();
        jobs.track(owner, job.id(), 2, PREPARING);
        var request = jobs.prepare(owner, job.id(), sample.request().profileId(), JobPreparation.Kind.APPLICATION, null);
        var draft = new JobPreparation.Draft(request, sample.profileVersion(), sample.evidenceBySkill(),
                sample.missingSkills(), sample.body());
        var expiry = now.plusSeconds(600);
        var receipt = jobs.requestReview(owner, request, draft, tasks, "review-command-01", expiry);
        assertEquals(Tasks.State.PENDING, receipt.state());
        assertEquals(receipt, jobs.requestReview(owner, request, draft, tasks, "review-command-01", expiry));
        var edited = new JobPreparation.Draft(request, draft.profileVersion(), draft.evidenceBySkill(),
                draft.missingSkills(), "Edited review text");
        assertThrows(Tasks.Failure.class, () -> jobs.requestReview(owner, request, edited, tasks, "review-command-01", expiry));
        var network = jobs.prepare(owner, job.id(), request.profileId(), JobPreparation.Kind.REFERRAL_REQUEST, UUID.randomUUID());
        assertThrows(Tasks.Failure.class, () -> jobs.requestReview(owner, network, draft, tasks, "review-command-02", expiry));
        assertThrows(IllegalArgumentException.class, () -> new JobPreparation.Draft(request, draft.profileVersion(),
                draft.evidenceBySkill(), List.of(), "Missing coverage"));
        jobs.track(owner, job.id(), 3, APPLIED);
        assertThrows(Tasks.Failure.class, () -> jobs.requestReview(owner, request, draft, tasks, "review-command-03", expiry));
    }

    @Test void dailySummaryUsesExistingTaskAndScheduleAuthoritiesAndCannotDispatchPendingApproval() {
        class Store implements ScheduleStore, ScheduleStore.Work {
            Schedules.Schedule saved;
            public <T> T transact(Function<Work,T> operation) { return operation.apply(this); }
            public Schedules.Schedule reserve(Schedules.Schedule value) {
                var prior = saved;
                saved = prior == null ? value : prior;
                return prior;
            }
            public Tasks.Task task(UUID actor, UUID id) { return tasks.read(actor, id); }
            public Schedules.Schedule due(Instant at) { return saved.due().isAfter(at) ? null : saved; }
            public Schedules.Schedule lock(UUID id) { return saved; }
            public void update(Schedules.Schedule value) { saved = value; }
            public void audit(Schedules.Schedule value, String event, Instant at) {}
        }
        var store = new Store();
        var due = now.plusSeconds(60);
        var schedules = new Schedules(store, new Schedules.Authority() {
            public boolean maySchedule(Tasks.Task task) { return task.revision().action().operation().equals("jobs.daily-summary"); }
            public boolean mayDispatch(Tasks.Task task) { return true; }
        }, Clock.fixed(due.minusSeconds(1), ZoneOffset.UTC));
        String key = "daily-summary-001";
        var schedule = jobs.scheduleDailySummary(owner, tasks, schedules, key, due, "Asia/Kolkata", now.plusSeconds(300));
        assertEquals(schedule, jobs.scheduleDailySummary(owner, tasks, schedules, key, due, "Asia/Kolkata", now.plusSeconds(300)));
        assertEquals(Schedules.Frequency.DAILY, schedule.spec().frequency());
        assertEquals(Tasks.State.PENDING, tasks.read(owner, schedule.task()).state());
        var atDue = new Schedules(store, new Schedules.Authority() {
            public boolean maySchedule(Tasks.Task task) { return true; }
            public boolean mayDispatch(Tasks.Task task) { return true; }
        }, Clock.fixed(due, ZoneOffset.UTC));
        assertFalse(atDue.beginDispatch(atDue.claimDue()));
        assertEquals(Schedules.State.SKIPPED, store.saved.state());
    }
}
