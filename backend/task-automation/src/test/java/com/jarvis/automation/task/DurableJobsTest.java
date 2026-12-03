package com.jarvis.automation.task;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.jarvis.automation.task.JobOpportunities.*;
import static com.jarvis.automation.task.DurableJobs.*;

class DurableJobsTest {
    final UUID owner = UUID.randomUUID();
    final Clock clock = Clock.fixed(Instant.parse("2026-12-03T19:00:00Z"), ZoneOffset.UTC);
    final Fixture store = new Fixture();
    boolean allowed = true;
    DurableJobs service() { return new DurableJobs(store, (actor, op, id) -> allowed, clock); }
    final DurableJobs jobs = service();
    final JobListingProvider.Manual manual = posting(JobListingProvider.Source.MANUAL, "manual-1");
    static JobListingProvider.Manual posting(JobListingProvider.Source source, String id) {
        return new JobListingProvider.Manual(new JobListingProvider.Listing(source, id, "Example Labs", "req",
                "Platform Engineer", List.of("java","python"), List.of("go","sql"), 24));
    }
    String key(int n) { return "job-test-command-" + n; }
    Receipt move(Receipt r, Stage stage, int n) {
        return jobs.move(owner, key(n), r.jobId(), new Move(r.revision(), stage, null));
    }
    Receipt start() { return move(jobs.intake(owner, key(1), manual), Stage.SHORTLISTED, 2); }

    @Test void lostAcknowledgementReplayAcrossServiceInstancesAndOwnerScopedAliases() {
        store.loseAck = true;
        assertThrows(Tasks.Failure.class, () -> jobs.intake(owner, key(1), manual));
        store.loseAck = false;
        var recovered = service().intake(owner, key(1), manual);
        var alias = posting(JobListingProvider.Source.NAUKRI, "p1");
        assertEquals(recovered, jobs.intake(owner, key(2), alias));
        assertThrows(Tasks.Failure.class, () -> jobs.intake(owner, key(1), alias));
        var other = UUID.randomUUID();
        assertNotEquals(recovered.jobId(), jobs.intake(other, key(1), manual).jobId());
        assertTrue(jobs.history(other, recovered.jobId(), 0, 10).isEmpty());
        assertThrows(Tasks.Failure.class, () -> jobs.move(other, key(4), recovered.jobId(), new Move(1, Stage.SHORTLISTED, null)));
        assertEquals(1, jobs.list(owner, null, 10).size());
        allowed = false;
        assertThrows(Tasks.Failure.class, () -> jobs.intake(owner, key(1), manual));
    }

    @Test void requiredAuditRollbackThenCompetingServicesObtainOnlyOneReservation() throws Exception {
        var r = start();
        store.failAudit = true;
        assertThrows(Tasks.Failure.class, () -> move(r, Stage.PREPARING, 3));
        assertEquals(2, jobs.history(owner, r.jobId(), 0, 10).size());
        store.failAudit = false;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var latch = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 3; i <= 4; i++) {
                String key = key(i);
                results.add(pool.submit(() -> {
                    latch.await();
                    try { service().move(owner, key, r.jobId(), new Move(2, Stage.PREPARING, null)); return true; }
                    catch (Tasks.Failure error) { assertEquals(Tasks.Error.STALE, error.error); return false; }
                }));
            }
            latch.countDown();
            assertNotEquals(results.getFirst().get(5, TimeUnit.SECONDS), results.getLast().get(5, TimeUnit.SECONDS));
        }
        assertNotNull(jobs.list(owner, null, 1).getFirst().applicationId());
    }

    @Test void manualReconciliationResponsesInterviewsAndFollowUpHistory() {
        var held = move(move(start(), Stage.PREPARING, 3), Stage.SUBMISSION_UNCERTAIN, 4);
        assertThrows(Tasks.Failure.class, () -> move(held, Stage.APPLIED, 5));
        var ref = UUID.randomUUID();
        var confirmed = new Move(4, Stage.APPLIED, ref);
        var applied = jobs.move(owner, key(5), held.jobId(), confirmed);
        assertEquals(applied, service().move(owner, key(5), held.jobId(), confirmed));
        var id = held.jobId();
        Instant due = clock.instant().plusSeconds(86400);
        jobs.record(owner, key(6), id, new Note(5, Activity.RESPONSE_RECEIVED, null, null));
        jobs.record(owner, key(7), id, new Note(6, Activity.FOLLOW_UP_DUE, due, null));
        jobs.record(owner, key(8), id, new Note(7, Activity.INTERVIEW_SCHEDULED, due, null));
        jobs.record(owner, key(9), id, new Note(8, Activity.FOLLOW_UP_COMPLETED, null, 7L));
        assertThrows(Tasks.Failure.class, () -> jobs.record(owner, key(10), id, new Note(9, Activity.FOLLOW_UP_COMPLETED, null, 7L)));
        assertEquals(ref, jobs.history(owner, id, 4, 1).getFirst().confirmationRef());
        assertEquals(Stage.INTERVIEW, jobs.list(owner, null, 1).getFirst().stage());
        var zone = ZoneId.of("Asia/Kolkata");
        assertTrue(jobs.summary(owner, LocalDate.parse("2026-12-03"), zone).isEmpty());
        assertEquals(9, jobs.summary(owner, LocalDate.parse("2026-12-04"), zone).stream().mapToLong(Count::total).sum());
    }

    @Test void sharedPythonResultBindsExactContextSnapshotAndPendingReview() throws Exception {
        var r = move(start(), Stage.PREPARING, 3);
        JobMatching.Result sample;
        try (var file = getClass().getResourceAsStream("/jobs/preparation-v2.json")) {
            var tree = JSON.readTree(file);
            sample = JSON.treeToValue(tree, JobMatching.Result.class);
            assertEquals(tree, JSON.readTree(JSON.writeValueAsBytes(sample)));
        }
        var request = jobs.prepare(owner, r.jobId(), sample.request().context().profileId(), JobPreparation.Kind.APPLICATION, null);
        var result = new JobMatching.Result(request, sample.profileVersion(), sample.requiredEvidence(), sample.missingRequired(),
                sample.preferredEvidence(), sample.missingPreferred(), sample.verifiedMonths(), sample.experienceEvidence(),
                sample.experienceStatus(), sample.resumeSuggestions(), sample.body());
        assertThrows(Tasks.Failure.class, () -> jobs.bindResponse(owner, key(4), request, JSON.writeValueAsBytes(sample)));
        var receipt = jobs.bindResponse(owner, key(4), request, JSON.writeValueAsBytes(result));
        assertEquals(receipt, service().bindResponse(owner, key(4), request, JSON.writeValueAsBytes(result)));
        assertEquals(result, service().readDraft(owner, receipt));
        assertThrows(Tasks.Failure.class, () -> service().readDraft(UUID.randomUUID(), receipt));
        var tasks = new Tasks(new TasksTest.Fixture(), (actor, op, id, rev) -> true, clock);
        var review = jobs.requestReview(owner, receipt, tasks, key(5), clock.instant().plusSeconds(60));
        assertEquals(Tasks.State.PENDING, review.state());
        move(r, Stage.APPLIED, 6);
        assertThrows(Tasks.Failure.class, () -> jobs.requestReview(owner, receipt, tasks, key(7), clock.instant().plusSeconds(60)));
    }

    @Test void wireResponseRefusesCoercionExtraFieldsDuplicatesAndOversizedBodies() throws Exception {
        String fixture;
        try (var stream = getClass().getResourceAsStream("/jobs/preparation-v2.json")) {
            fixture = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        var expected = JSON.readValue(fixture, JobMatching.Result.class).request();
        for (String malformed : List.of(fixture.replace("\"revision\": 3", "\"revision\": \"3\""),
                fixture.replace("\"body\":", "\"send\": true, \"body\":"),
                fixture.replace("\"body\":", "\"body\": \"other\", \"body\":"),
                fixture.replace("\"recipientId\": null,", ""), fixture + " {}", " ".repeat(65537))) {
            var failure = assertThrows(Tasks.Failure.class, () -> jobs.bindResponse(owner, key(1), expected,
                    malformed.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            assertEquals(Tasks.Error.INVALID, failure.error);
        }
    }

    // Transactional substitute for the JDBC port. Reopening a service retains only committed owner state.
    static final class Fixture implements JobStore {
        final Map<UUID, State> committed = new HashMap<>();
        boolean loseAck, failAudit;
        public synchronized <T> T transact(UUID owner, boolean writing, Function<Work,T> action) {
            var state = new State(committed.get(owner));
            var result = action.apply(state);
            if (writing) {
                if (failAudit) throw Tasks.fail(Tasks.Error.UNAVAILABLE);
                committed.put(owner, state);
                if (loseAck) throw Tasks.fail(Tasks.Error.UNAVAILABLE);
            }
            return result;
        }
    }

    static final class State implements JobStore.Work {
        final List<Entry> entries = new ArrayList<>();
        final Map<List<String>, UUID> vacancies = new HashMap<>(), aliases = new HashMap<>();
        final Map<UUID, UUID> applications = new HashMap<>();
        final Map<String, Saved> commands = new HashMap<>();
        final Map<Receipt, JobMatching.Result> drafts = new HashMap<>();
        State(State prior) {
            if (prior == null) return;
            entries.addAll(prior.entries); vacancies.putAll(prior.vacancies); aliases.putAll(prior.aliases);
            applications.putAll(prior.applications); commands.putAll(prior.commands); drafts.putAll(prior.drafts);
        }
        public UUID vacancy(String employer, String req) { return vacancies.get(List.of(employer,req)); }
        public UUID alias(JobListingProvider.Source source, String id) { return aliases.get(List.of(source.name(),id)); }
        public void insertListing(Opportunity job, String employer) { assertNull(vacancies.put(List.of(employer,job.listing().requisition()), job.id())); }
        public void link(UUID id, JobListingProvider.Listing l) { assertNull(aliases.put(List.of(l.source().name(),l.sourceId()), id)); }
        public Opportunity latest(UUID id) { return entries.reversed().stream().map(Entry::job).filter(j -> j.id().equals(id)).findFirst().orElse(null); }
        public List<Opportunity> list(UUID after, int limit) { return vacancies.values().stream().map(this::latest).limit(limit).toList(); }
        public void reserveApplication(UUID id, UUID app) { assertNull(applications.put(id, app)); }
        public void append(Entry entry) { entries.add(entry); }
        public Entry entry(UUID id, long rev) { return entries.stream().filter(e -> e.job().id().equals(id) && e.job().revision()==rev).findFirst().orElse(null); }
        public boolean completed(UUID id, long rev) { return entries.stream().anyMatch(e -> e.job().id().equals(id) && Objects.equals(e.relatedRevision(),rev)); }
        public List<Entry> history(UUID id, long after, int limit) { return entries.stream().filter(e -> e.job().id().equals(id) && e.job().revision()>after).limit(limit).toList(); }
        public List<Count> counts(Instant start, Instant end) { return entries.stream().filter(e -> !e.at().isBefore(start) && e.at().isBefore(end))
                .map(e -> new Count(e.activity(),e.job().stage(),1)).toList(); }
        public void bind(UUID id, long rev, String digest, JobMatching.Result result) { drafts.putIfAbsent(new Receipt(id,rev,digest), result); }
        public JobMatching.Result draft(UUID id, long rev, String digest) { return drafts.get(new Receipt(id,rev,digest)); }
        public Saved replay(String hash) { return commands.get(hash); }
        public void audit(String hash, String fp, Operation op, Receipt receipt, Instant at) { assertNull(commands.put(hash, new Saved(fp,receipt))); }
    }
}
