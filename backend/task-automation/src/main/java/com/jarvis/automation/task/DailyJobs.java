package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import static com.jarvis.automation.task.JobOpportunities.Operation;

/** Explicit offline entry point. The injected private matcher ranks v2 applications without authorizing them. */
final class DailyJobs {
    enum Mode { ROLE, SKILL, COMBINED }
    record Preferences(Mode mode, boolean prioritizeSkills, Map<String, Map<String, Integer>> groups) {
        Preferences {
            Objects.requireNonNull(mode);
            // Null selects the Python Java Developer defaults. An empty map deliberately selects no roles.
            if (groups != null) {
                if (groups.size() > 40) throw Tasks.fail(Tasks.Error.INVALID);
                var copy = new HashMap<String, Map<String, Integer>>();
                groups.forEach((role, aliases) -> {
                    if (aliases.size() > 80) throw Tasks.fail(Tasks.Error.INVALID);
                    var normalized = new HashMap<String, Integer>();
                    aliases.forEach((alias, priority) -> {
                        if (priority == null || priority < 1 || priority > 3) throw Tasks.fail(Tasks.Error.INVALID);
                        normalized.put(JobListingProvider.label(alias), priority);
                    });
                    copy.put(JobListingProvider.label(role), Map.copyOf(normalized));
                });
                groups = Map.copyOf(copy);
            }
        }
        static Preferences defaults() { return new Preferences(Mode.ROLE, false, null); }
    }
    interface Matcher {
        List<JobMatching.Result> rank(UUID owner, List<JobMatching.Request> requests, Preferences preferences);
    }
    record Report(LocalDate day, List<JobMatching.Result> applications, NaukriProfiles.View profile,
                  List<DurableJobs.Receipt> pendingReferrals, List<DurableJobs.Entry> followUps,
                  List<DurableJobs.Count> activity) {}

    private final DurableJobs jobs;
    private final Tasks tasks;
    private final NaukriProfiles profiles;
    private final Matcher matcher;
    private final JobOpportunities.Authority authority;
    private final Clock clock;

    DailyJobs(DurableJobs jobs, Tasks tasks, NaukriProfiles profiles, Matcher matcher,
              JobOpportunities.Authority authority, Clock clock) {
        this.jobs = jobs; this.tasks = tasks; this.profiles = profiles;
        this.matcher = matcher; this.authority = authority; this.clock = clock;
    }

    Schedules.Schedule schedule(UUID owner, UUID profile, Preferences preferences, Schedules schedules,
                               String key, Instant firstAt, String zone, Instant expiresAt) {
        check(owner, Operation.SCHEDULE, profile);
        var spec = new Schedules.Spec(firstAt, zone, Schedules.Frequency.DAILY);
        if (!firstAt.isAfter(clock.instant()) || expiresAt == null || !expiresAt.isAfter(firstAt))
            throw Tasks.fail(Tasks.Error.INVALID);
        String digest = Tasks.digest("daily-jobs-v1|" + spec + "|" +
                DurableJobs.JSON.writeValueAsString(Objects.requireNonNull(preferences)));
        var action = new Tasks.Action("jobs.daily.prepare", profile, digest);
        var task = tasks.submit(owner, key, new Tasks.Create(action, expiresAt));
        return schedules.create(owner, task.taskId(), task.revision(), spec);
    }

    Report prepare(UUID owner, UUID profile, Preferences preferences, ZoneId zone, List<JobListingProvider.Manual> postings) {
        check(owner, Operation.PREPARE, profile);
        Objects.requireNonNull(preferences);
        var day = LocalDate.now(clock.withZone(zone));
        for (var posting : postings) {
            String key = Tasks.digest("daily-intake-v1|" + DurableJobs.JSON.writeValueAsString(posting.listing()));
            jobs.intake(owner, key, posting);
        }
        var requests = new LinkedHashMap<UUID, JobMatching.Request>();
        var active = new HashMap<UUID, Long>();
        var followUps = new ArrayList<DurableJobs.Entry>();
        UUID cursor = null;
        while (true) {
            var page = jobs.list(owner, cursor, 100);
            for (var job : page) {
                if (job.stage() == JobOpportunities.Stage.CLOSED) continue;
                active.put(job.id(), job.revision());
                switch (job.stage()) {
                    case DISCOVERED, SHORTLISTED, PREPARING -> requests.put(job.id(),
                            jobs.prepare(owner, job.id(), profile, JobPreparation.Kind.APPLICATION, null));
                    case APPLIED, INTERVIEW -> followUps.addAll(followUps(owner, job.id()));
                    default -> { }
                }
            }
            if (page.size() < 100) break;
            cursor = page.getLast().id();
        }
        var ranked = List.copyOf(matcher.rank(owner, List.copyOf(requests.values()), preferences));
        for (var result : ranked) {
            var id = result.request().context().opportunityId();
            if (!result.request().equals(requests.remove(id))) throw Tasks.fail(Tasks.Error.INVALID);
        }
        var referrals = pendingReferrals(owner, active);
        var activity = jobs.summary(owner, day, zone);
        return new Report(day, ranked, profiles.prepare(owner, profile, zone), referrals, List.copyOf(followUps), activity);
    }

    private List<DurableJobs.Entry> followUps(UUID owner, UUID id) {
        var pending = new LinkedHashMap<Long, DurableJobs.Entry>();
        long cursor = 0;
        while (true) {
            var page = jobs.history(owner, id, cursor, 100);
            for (var entry : page) {
                if (entry.activity() == DurableJobs.Activity.FOLLOW_UP_DUE) pending.put(entry.job().revision(), entry);
                if (entry.activity() == DurableJobs.Activity.FOLLOW_UP_COMPLETED) pending.remove(entry.relatedRevision());
            }
            if (page.size() < 100) return List.copyOf(pending.values());
            cursor = page.getLast().job().revision();
        }
    }

    private List<DurableJobs.Receipt> pendingReferrals(UUID owner, Map<UUID, Long> active) {
        var pending = new java.util.LinkedHashSet<DurableJobs.Receipt>();
        UUID cursor = null;
        while (true) {
            var page = tasks.list(owner, cursor, 100);
            for (var task : page) {
                var action = task.revision().action();
                var revision = active.get(action.target());
                if (task.state() == Tasks.State.PENDING && revision != null && action.operation().equals("jobs.draft.review")) {
                    var binding = new DurableJobs.Receipt(action.target(), revision, action.parametersDigest());
                    if (jobs.isCurrentReferral(owner, binding)) pending.add(binding);
                }
            }
            if (page.size() < 100) return List.copyOf(pending);
            cursor = page.getLast().id();
        }
    }

    private void check(UUID owner, Operation op, UUID profile) {
        if (owner == null || profile == null || !authority.permits(owner, op, profile)) throw Tasks.fail(Tasks.Error.DENIED);
    }
}
