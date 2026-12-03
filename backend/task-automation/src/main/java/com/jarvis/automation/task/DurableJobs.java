package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import static com.jarvis.automation.task.JobOpportunities.*;
import static com.jarvis.automation.task.Tasks.fail;

/** Unbound Task service. Authenticated Java ingress supplies owner and injects current authority. */
final class DurableJobs {
    enum Activity { DISCOVERED, STAGE_CHANGED, RESPONSE_RECEIVED, INTERVIEW_SCHEDULED, FOLLOW_UP_DUE, FOLLOW_UP_COMPLETED }
    record Entry(Opportunity job, Activity activity, Instant dueAt, Long relatedRevision, UUID confirmationRef, Instant at) {}
    record Count(Activity activity, Stage stage, long total) {}
    record Receipt(UUID jobId, long revision, String draftDigest) {}
    record Saved(String fingerprint, Receipt receipt) {}
    record Move(long revision, Stage next, UUID confirmationRef) {}
    record Note(long revision, Activity activity, Instant dueAt, Long relatedRevision) {}
    private record Review(JobMatching.Request expected, JobMatching.Result result) {}
    static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final JobStore store;
    private final Authority authority;
    private final Clock clock;

    DurableJobs(JobStore store, Authority authority, Clock clock) {
        this.store = Objects.requireNonNull(store);
        this.authority = Objects.requireNonNull(authority);
        this.clock = Objects.requireNonNull(clock);
    }

    Receipt intake(UUID owner, String key, JobListingProvider provider) {
        var listing = provider.intake();
        return command(owner, key, Operation.INTAKE, null, listing, work -> {
            String employer = listing.employer().toLowerCase(Locale.ROOT);
            UUID id = work.vacancy(employer, listing.requisition());
            UUID alias = work.alias(listing.source(), listing.sourceId());
            if (alias != null && !alias.equals(id)) throw fail(Tasks.Error.CONFLICT);
            Opportunity job;
            if (id == null) {
                job = new Opportunity(UUID.randomUUID(), owner, listing, Stage.DISCOVERED, 1, null);
                work.insertListing(job, employer);
                work.append(new Entry(job, Activity.DISCOVERED, null, null, null, now()));
            } else {
                job = current(work, owner, id);
                var existing = job.listing();
                if (!existing.title().equalsIgnoreCase(listing.title()) || !existing.requiredSkills().equals(listing.requiredSkills())
                        || !existing.preferredSkills().equals(listing.preferredSkills())
                        || !Objects.equals(existing.minimumMonths(), listing.minimumMonths())) throw fail(Tasks.Error.CONFLICT);
                if (alias == null) check(owner, Operation.LINK_SOURCE, id);
            }
            if (alias == null) work.link(job.id(), listing);
            return new Receipt(job.id(), job.revision(), null);
        });
    }

    Receipt move(UUID owner, String key, UUID id, Move move) {
        return command(owner, key, Operation.TRACK, id, move, work -> {
            var prior = expected(work, owner, id, move.revision());
            if ((prior.stage() == Stage.SUBMISSION_UNCERTAIN) != (move.confirmationRef() != null)) throw fail(Tasks.Error.INVALID);
            var next = prior.advance(move.next());
            if (next.stage() == Stage.PREPARING) work.reserveApplication(id, next.applicationId());
            work.append(new Entry(next, Activity.STAGE_CHANGED, null, null, move.confirmationRef(), now()));
            return new Receipt(id, next.revision(), null);
        });
    }

    Receipt record(UUID owner, String key, UUID id, Note note) {
        return command(owner, key, Operation.TRACK, id, note, work -> {
            var prior = expected(work, owner, id, note.revision());
            if (prior.stage() != Stage.APPLIED && prior.stage() != Stage.INTERVIEW) throw fail(Tasks.Error.CONFLICT);
            var activity = Objects.requireNonNull(note.activity());
            if (activity == Activity.DISCOVERED || activity == Activity.STAGE_CHANGED) throw fail(Tasks.Error.INVALID);
            boolean appointment = activity == Activity.FOLLOW_UP_DUE || activity == Activity.INTERVIEW_SCHEDULED;
            if (appointment != (note.dueAt() != null) || (activity == Activity.FOLLOW_UP_COMPLETED) != (note.relatedRevision() != null)) {
                throw fail(Tasks.Error.INVALID);
            }
            var at = now();
            if (appointment && !note.dueAt().isAfter(at)) throw fail(Tasks.Error.INVALID);
            if (activity == Activity.FOLLOW_UP_COMPLETED) {
                var due = work.entry(id, note.relatedRevision());
                if (due == null || due.activity() != Activity.FOLLOW_UP_DUE || work.completed(id, note.relatedRevision())) {
                    throw fail(Tasks.Error.CONFLICT);
                }
            }
            var stage = activity == Activity.INTERVIEW_SCHEDULED ? Stage.INTERVIEW : prior.stage();
            var job = new Opportunity(id, owner, prior.listing(), stage, prior.revision() + 1, prior.applicationId());
            work.append(new Entry(job, activity, note.dueAt(), note.relatedRevision(), null, at));
            return new Receipt(id, job.revision(), null);
        });
    }

    JobMatching.Request prepare(UUID owner, UUID id, UUID profile, JobPreparation.Kind kind, UUID recipient) {
        check(owner, Operation.PREPARE, id);
        return store.transact(owner, false, w -> JobMatching.Request.from(current(w, owner, id), profile, kind, recipient));
    }

    Receipt bindResponse(UUID owner, String key, JobMatching.Request expected, byte[] body) {
        check(owner, Operation.REVIEW, expected.context().opportunityId());
        if (body == null || body.length == 0 || body.length > 65536) throw fail(Tasks.Error.INVALID);
        JobMatching.Result result;
        try {
            var tree = JSON.readTree(body);
            result = JSON.treeToValue(tree, JobMatching.Result.class);
            // Compare JSON trees to reject missing fields, scalar coercion and unknown properties.
            if (result == null || !tree.equals(JSON.readTree(JSON.writeValueAsBytes(result)))) throw fail(Tasks.Error.INVALID);
        } catch (RuntimeException malformed) {
            throw fail(Tasks.Error.INVALID);
        }
        return bind(owner, key, expected, result);
    }

    private Receipt bind(UUID owner, String key, JobMatching.Request expected, JobMatching.Result result) {
        var context = expected.context();
        UUID id = context.opportunityId();
        return command(owner, key, Operation.REVIEW, id, new Review(expected, result), work -> {
            var job = expected(work, owner, id, context.revision());
            var fresh = JobMatching.Request.from(job, context.profileId(), context.kind(), context.recipientId());
            if (!fresh.equals(expected) || !expected.equals(result.request())) throw fail(Tasks.Error.STALE);
            if (context.kind() == JobPreparation.Kind.APPLICATION && job.stage() != Stage.PREPARING) throw fail(Tasks.Error.CONFLICT);
            var digest = Tasks.digest(JSON.writeValueAsString(result));
            work.bind(id, job.revision(), digest, result);
            return new Receipt(id, job.revision(), digest);
        });
    }

    JobMatching.Result readDraft(UUID owner, Receipt binding) {
        check(owner, Operation.REVIEW, binding.jobId());
        check(owner, Operation.READ, binding.jobId());
        return store.transact(owner, false, work -> bound(work, binding));
    }

    boolean isCurrentReferral(UUID owner, Receipt binding) {
        check(owner, Operation.REVIEW, binding.jobId());
        return store.transact(owner, false, work -> {
            var job = current(work, owner, binding.jobId());
            if (job.revision() != binding.revision()) return false;
            var result = work.draft(job.id(), job.revision(), binding.draftDigest());
            return result != null && result.request().context().kind() == JobPreparation.Kind.REFERRAL_REQUEST
                    && Tasks.digest(JSON.writeValueAsString(result)).equals(binding.draftDigest());
        });
    }

    private static JobMatching.Result bound(JobStore.Work work, Receipt binding) {
        var draft = work.draft(binding.jobId(), binding.revision(), binding.draftDigest());
        if (draft == null || !Tasks.digest(JSON.writeValueAsString(draft)).equals(binding.draftDigest())) throw fail(Tasks.Error.CONFLICT);
        return draft;
    }

    /** A bound receipt can request a pending internal review only while its opportunity revision is current. */
    Tasks.Receipt requestReview(UUID owner, Receipt binding, Tasks tasks, String key, Instant expiresAt) {
        UUID id = binding.jobId();
        check(owner, Operation.REVIEW, id);
        return store.transact(owner, true, work -> {
            expected(work, owner, id, binding.revision());
            bound(work, binding);
            return tasks.submit(owner, key, new Tasks.Create(new Tasks.Action("jobs.draft.review", id, binding.draftDigest()), expiresAt));
        });
    }

    List<Opportunity> list(UUID owner, UUID after, int limit) {
        check(owner, Operation.READ, null);
        limit(limit);
        return store.transact(owner, false, w -> {
            var jobs = w.list(after, limit);
            jobs.forEach(job -> check(owner, Operation.READ, job.id()));
            return jobs;
        });
    }

    List<Entry> history(UUID owner, UUID id, long after, int limit) {
        check(owner, Operation.READ, id);
        limit(limit);
        if (after < 0) throw fail(Tasks.Error.INVALID);
        return store.transact(owner, false, w -> w.history(id, after, limit));
    }

    List<Count> summary(UUID owner, LocalDate day, ZoneId zone) {
        check(owner, Operation.SUMMARY, null);
        return store.transact(owner, false, w -> w.counts(day.atStartOfDay(zone).toInstant(),
                day.plusDays(1).atStartOfDay(zone).toInstant()));
    }

    private Receipt command(UUID owner, String key, Operation operation, UUID target, Object payload,
                            Function<JobStore.Work, Receipt> change) {
        check(owner, operation, target);
        if (key == null || !key.matches("[A-Za-z0-9_-]{16,128}") || payload == null) throw fail(Tasks.Error.INVALID);
        String hash = Tasks.digest(key);
        String fingerprint = Tasks.digest("jobs-v2|" + operation + "|" + target + "|" + JSON.writeValueAsString(payload));
        return store.transact(owner, true, work -> {
            check(owner, operation, target);
            var prior = work.replay(hash);
            if (prior != null) {
                if (!prior.fingerprint().equals(fingerprint)) throw fail(Tasks.Error.CONFLICT);
                check(owner, Operation.READ, prior.receipt().jobId());
                return prior.receipt();
            }
            var receipt = change.apply(work);
            check(owner, Operation.READ, receipt.jobId());
            work.audit(hash, fingerprint, operation, receipt, now());
            return receipt;
        });
    }

    private Opportunity expected(JobStore.Work work, UUID owner, UUID id, long revision) {
        var current = current(work, owner, id);
        if (current.revision() != revision) throw fail(Tasks.Error.STALE);
        return current;
    }

    private Opportunity current(JobStore.Work work, UUID owner, UUID id) {
        check(owner, Operation.READ, id);
        var job = work.latest(id);
        if (job == null || !owner.equals(job.owner())) throw fail(Tasks.Error.NOT_FOUND);
        return job;
    }

    private static void limit(int value) {
        if (value < 1 || value > 100) throw fail(Tasks.Error.INVALID);
    }

    private void check(UUID owner, Operation operation, UUID target) {
        if (owner == null || !authority.permits(owner, operation, target)) throw fail(Tasks.Error.DENIED);
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
