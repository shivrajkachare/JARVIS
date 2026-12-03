package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Single-process offline Task ledger. The caller supplies the authenticated owner from Java ingress. */
final class JobOpportunities {
    enum Stage {
        DISCOVERED, SHORTLISTED, PREPARING, SUBMISSION_UNCERTAIN, APPLIED, INTERVIEW, CLOSED;

        boolean permits(Stage next) {
            return switch (this) {
                case DISCOVERED -> next == SHORTLISTED || next == CLOSED;
                case SHORTLISTED -> next == PREPARING || next == CLOSED;
                case PREPARING -> next == APPLIED || next == SUBMISSION_UNCERTAIN || next == CLOSED;
                case SUBMISSION_UNCERTAIN -> next == APPLIED || next == CLOSED;
                case APPLIED -> next == INTERVIEW || next == CLOSED;
                case INTERVIEW -> next == CLOSED;
                case CLOSED -> false;
            };
        }
    }
    enum Operation { INTAKE, LINK_SOURCE, READ, TRACK, PREPARE, REVIEW, SUMMARY, SCHEDULE }

    interface Authority { boolean permits(UUID owner, Operation operation, UUID target); }
    record Opportunity(UUID id, UUID owner, JobListingProvider.Listing listing, Stage stage,
                       long revision, UUID applicationId) {
        Opportunity advance(Stage next) {
            if (!stage.permits(next)) throw Tasks.fail(Tasks.Error.CONFLICT);
            return new Opportunity(id, owner, listing, next, revision + 1,
                    next == Stage.PREPARING ? UUID.randomUUID() : applicationId);
        }

        JobPreparation.Request request(UUID profile, JobPreparation.Kind kind, UUID recipient) {
            if (stage == Stage.CLOSED || stage == Stage.SUBMISSION_UNCERTAIN
                    || kind == JobPreparation.Kind.APPLICATION && (stage == Stage.APPLIED || stage == Stage.INTERVIEW)) {
                throw Tasks.fail(Tasks.Error.CONFLICT);
            }
            return new JobPreparation.Request(1, id, revision, profile, kind, recipient,
                    listing.employer(), listing.title(), listing.requiredSkills());
        }
    }
    record Audit(UUID owner, UUID opportunity, long revision, Operation operation, Stage stage, Instant at) {}
    record Summary(LocalDate day, ZoneId zone, Map<Stage, Long> arrivals) {}
    private record SourceKey(UUID owner, JobListingProvider.Source source, String sourceId) {}
    private record VacancyKey(UUID owner, String employer, String requisition) {}

    private final Map<SourceKey, UUID> sources = new HashMap<>();
    private final Map<VacancyKey, UUID> vacancies = new HashMap<>();
    private final Map<UUID, Opportunity> opportunities = new HashMap<>();
    private final List<Audit> history = new ArrayList<>();
    private final Authority authority;
    private final Clock clock;

    JobOpportunities(Authority authority, Clock clock) {
        this.authority = Objects.requireNonNull(authority);
        this.clock = Objects.requireNonNull(clock);
    }

    synchronized Opportunity intake(UUID owner, JobListingProvider provider) {
        check(owner, Operation.INTAKE, null);
        var listing = provider.intake();
        var source = new SourceKey(owner, listing.source(), listing.sourceId());
        var vacancy = new VacancyKey(owner, listing.employer().toLowerCase(Locale.ROOT), listing.requisition());
        UUID id = vacancies.get(vacancy);
        UUID previous = sources.get(source);
        if (previous != null && !previous.equals(id)) throw Tasks.fail(Tasks.Error.CONFLICT);
        if (id != null) {
            var existing = owned(owner, id, Operation.READ);
            if (!existing.listing().title().equalsIgnoreCase(listing.title())
                    || !existing.listing().requiredSkills().equals(listing.requiredSkills())
                    || !existing.listing().preferredSkills().equals(listing.preferredSkills())
                    || !Objects.equals(existing.listing().minimumMonths(), listing.minimumMonths())) {
                throw Tasks.fail(Tasks.Error.CONFLICT);
            }
            if (previous == null) {
                check(owner, Operation.LINK_SOURCE, id);
                audit(existing, Operation.LINK_SOURCE);
                sources.put(source, id);
            }
            return existing;
        }
        var created = new Opportunity(UUID.randomUUID(), owner, listing, Stage.DISCOVERED, 1, null);
        audit(created, Operation.INTAKE);
        vacancies.put(vacancy, created.id());
        sources.put(source, created.id());
        opportunities.put(created.id(), created);
        return created;
    }

    synchronized Opportunity read(UUID owner, UUID id) { return owned(owner, id, Operation.READ); }

    /** Owner records a manual outcome. Creating the one application and advancing the revision are atomic. */
    synchronized Opportunity track(UUID owner, UUID id, long revision, Stage next) {
        var current = owned(owner, id, Operation.TRACK);
        if (current.revision() != revision) throw Tasks.fail(Tasks.Error.STALE);
        var changed = current.advance(next);
        audit(changed, Operation.TRACK);
        opportunities.put(id, changed);
        return changed;
    }

    synchronized JobPreparation.Request prepare(UUID owner, UUID id, UUID profile, JobPreparation.Kind kind,
                                                UUID recipient) {
        var current = owned(owner, id, Operation.PREPARE);
        return current.request(profile, kind, recipient);
    }

    synchronized Tasks.Receipt requestReview(UUID owner, JobPreparation.Request request, JobPreparation.Draft draft,
                                             Tasks tasks, String key, Instant expiresAt) {
        check(owner, Operation.REVIEW, request.opportunityId());
        var current = prepare(owner, request.opportunityId(), request.profileId(), request.kind(), request.recipientId());
        if (!current.equals(request) || !request.equals(draft.request())) throw Tasks.fail(Tasks.Error.STALE);
        if (request.kind() == JobPreparation.Kind.APPLICATION
                && opportunities.get(request.opportunityId()).stage() != Stage.PREPARING) throw Tasks.fail(Tasks.Error.CONFLICT);
        return tasks.submit(owner, key, draft.review(expiresAt));
    }

    /** Counts first discoveries and transitions on the owner's calendar day, even after later transitions. */
    synchronized Summary summary(UUID owner, LocalDate day, ZoneId zone) {
        check(owner, Operation.SUMMARY, null);
        Objects.requireNonNull(day);
        Objects.requireNonNull(zone);
        var counts = new EnumMap<Stage, Long>(Stage.class);
        for (var event : history) {
            if (event.owner().equals(owner) && event.at().atZone(zone).toLocalDate().equals(day)
                    && (event.operation() == Operation.TRACK || event.operation() == Operation.INTAKE)) {
                counts.merge(event.stage(), 1L, Long::sum);
            }
        }
        return new Summary(day, zone, Map.copyOf(counts));
    }

    /** Retry with the same command key if schedule storage fails after the Task transaction commits. */
    Schedules.Schedule scheduleDailySummary(UUID owner, Tasks tasks, Schedules schedules, String key,
                                            Instant firstAt, String zone, Instant expiresAt) {
        check(owner, Operation.SCHEDULE, null);
        var spec = new Schedules.Spec(firstAt, zone, Schedules.Frequency.DAILY);
        if (expiresAt == null || !expiresAt.isAfter(spec.firstAt())) throw Tasks.fail(Tasks.Error.INVALID);
        var digest = Tasks.digest("jobs.daily-summary.v1|" + spec.firstAt() + "|" + spec.zone());
        var action = new Tasks.Action("jobs.daily-summary", owner, digest);
        var receipt = tasks.submit(owner, key, new Tasks.Create(action, expiresAt));
        return schedules.create(owner, receipt.taskId(), receipt.revision(), spec);
    }

    private Opportunity owned(UUID owner, UUID id, Operation operation) {
        check(owner, operation, id);
        var value = opportunities.get(id);
        if (value == null || !value.owner().equals(owner)) throw Tasks.fail(Tasks.Error.NOT_FOUND);
        return value;
    }

    private void check(UUID owner, Operation operation, UUID id) {
        if (owner == null || !authority.permits(owner, operation, id)) throw Tasks.fail(Tasks.Error.DENIED);
    }

    private void audit(Opportunity value, Operation operation) {
        var entry = new Audit(value.owner(), value.id(), value.revision(), operation, value.stage(), clock.instant());
        history.add(entry);
    }
}
