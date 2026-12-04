package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import static com.jarvis.automation.task.JobOpportunities.Operation;
import static com.jarvis.automation.task.Tasks.fail;

/** Java-owned profile review. Storage and private evidence readers are supplied at assembly. */
final class NaukriProfiles {
    record Fact(String text, UUID evidence) {
        Fact { JobListingProvider.label(text); Objects.requireNonNull(evidence); }
    }
    record Employment(String company, String title, LocalDate start, LocalDate end,
                      boolean relevant, UUID evidence) {
        Employment {
            JobListingProvider.label(company);
            JobListingProvider.label(title);
            Objects.requireNonNull(start);
            Objects.requireNonNull(evidence);
            if (end != null && end.isBefore(start)) throw fail(Tasks.Error.INVALID);
        }
    }
    record Text(String headline, String summary) {
        Text { Objects.requireNonNull(headline); Objects.requireNonNull(summary); }
    }
    record Verified(UUID owner, UUID profile, UUID version, List<Employment> jobs,
                    List<Fact> skills, List<Fact> achievements, Text previous) {
        Verified {
            Objects.requireNonNull(owner); Objects.requireNonNull(profile); Objects.requireNonNull(version);
            jobs = List.copyOf(jobs); skills = List.copyOf(skills); achievements = List.copyOf(achievements);
            Objects.requireNonNull(previous);
        }
    }
    interface Reader { Verified read(UUID owner, UUID profile); }
    interface Planner { byte[] plan(UUID owner, UUID profile, LocalDate day); }
    record Plan(int schemaVersion, UUID profileVersion, LocalDate day, int variant) {}
    record Experience(long totalDays, long relevantDays) {}
    record Proposal(UUID profile, UUID version, LocalDate day, Experience experience, Text previous, Text proposed) {}
    record Update(Proposal proposal, UUID task, Instant manuallyCompletedAt) {}
    record View(Update update, Tasks.State review) {}
    private record Key(UUID owner, UUID profile) {}

    interface Ledger {
        Update latest();
        Text previousCompletion(UUID version);
        List<Update> history();
        void append(Update update);
        void complete(Update update);
    }
    interface Store {
        <T> T transact(UUID owner, UUID profile, Function<Ledger,T> work);
    }
    private final Store store;
    private final Tasks tasks;
    private final JobOpportunities.Authority authority;
    private final Reader reader;
    private final Planner planner;
    private final Clock clock;

    NaukriProfiles(Tasks tasks, JobOpportunities.Authority authority, Reader reader, Planner planner, Clock clock) {
        this(new PreviewStore(), tasks, authority, reader, planner, clock);
    }

    NaukriProfiles(Store store, Tasks tasks, JobOpportunities.Authority authority, Reader reader, Planner planner, Clock clock) {
        this.store = Objects.requireNonNull(store);
        this.tasks = Objects.requireNonNull(tasks);
        this.authority = Objects.requireNonNull(authority);
        this.reader = Objects.requireNonNull(reader);
        this.planner = Objects.requireNonNull(planner);
        this.clock = Objects.requireNonNull(clock);
    }

    static Experience experience(List<Employment> jobs, LocalDate day) {
        return new Experience(days(jobs, day, false), days(jobs, day, true));
    }

    private static long days(List<Employment> jobs, LocalDate day, boolean relevantOnly) {
        long total = 0, last = Long.MIN_VALUE;
        for (var job : jobs.stream().sorted(Comparator.comparing(Employment::start)).toList()) {
            if (relevantOnly && !job.relevant()) continue;
            long end = job.end() == null ? day.toEpochDay() : Math.min(job.end().toEpochDay(), day.toEpochDay());
            long start = Math.max(job.start().toEpochDay(), last + 1);
            if (end >= start) {
                total += end - start + 1;
                last = end;
            }
        }
        return total;
    }

    private static Text render(Verified verified, LocalDate day, Experience exp, int variant) {
        var roles = verified.jobs().stream().filter(job -> !job.start().isAfter(day)).map(job ->
                job.title() + " at " + job.company() + " (" + job.start() + " to " +
                        (job.end() == null || job.end().isAfter(day) ? "present" : job.end()) + ")").toList();
        String duration = exp.totalDays() + " days total, " + exp.relevantDays() + " days relevant";
        String headline = List.of("Experience | " + duration, "Work history | " + duration,
                "Employment | " + duration).get(variant);
        var sections = new ArrayList<String>();
        sections.add(List.of("Employment experience: ", "Recorded experience: ", "Work experience: ").get(variant) + duration + ".");
        if (!roles.isEmpty()) sections.add("Positions: " + String.join("; ", roles) + ".");
        if (!verified.skills().isEmpty()) sections.add("Skills: " + facts(verified.skills()) + ".");
        if (!verified.achievements().isEmpty()) sections.add("Achievements: " + facts(verified.achievements()));
        return new Text(headline, String.join(" ", sections));
    }

    private static String facts(List<Fact> facts) {
        return facts.stream().map(Fact::text).collect(Collectors.joining(", "));
    }

    View prepare(UUID owner, UUID profile, ZoneId zone) {
        check(owner, Operation.PREPARE, profile);
        return store.transact(owner, profile, ledger -> prepare(owner, profile, zone, ledger));
    }

    private View prepare(UUID owner, UUID profile, ZoneId zone, Ledger ledger) {
        check(owner, Operation.PREPARE, profile);
        var verified = verified(owner, profile);
        LocalDate day = LocalDate.now(clock.withZone(zone));
        var prior = ledger.latest();
        if (prior != null && !prior.proposal().day().isBefore(day)) {
            if (!prior.proposal().day().equals(day) || !prior.proposal().version().equals(verified.version())) {
                throw fail(Tasks.Error.STALE);
            }
            return view(owner, prior);
        }
        var completed = ledger.previousCompletion(verified.version());
        var previous = completed == null ? verified.previous() : completed;
        var bytes = planner.plan(owner, profile, day);
        Plan plan;
        try {
            if (bytes == null || bytes.length > 1024) throw fail(Tasks.Error.INVALID);
            var json = DurableJobs.JSON;
            var tree = json.readTree(bytes);
            plan = json.treeToValue(tree, Plan.class);
            if (!tree.equals(json.readTree(json.writeValueAsBytes(plan))) || plan.schemaVersion() != 1 ||
                    !verified.version().equals(plan.profileVersion()) || !day.equals(plan.day()) ||
                    plan.variant() < 0 || plan.variant() > 2) throw fail(Tasks.Error.INVALID);
        } catch (RuntimeException invalid) { throw fail(Tasks.Error.INVALID); }
        var exp = experience(verified.jobs(), day);
        var proposed = render(verified, day, exp, plan.variant());
        var proposal = new Proposal(profile, verified.version(), day, exp, previous, proposed);
        UUID task = null;
        if (!previous.equals(proposed)) {
            var key = Tasks.digest("naukri-daily-v1|" + profile + "|" + day);
            task = tasks.submit(owner, key, new Tasks.Create(action(proposal),
                    day.plusDays(1).atStartOfDay(zone).toInstant())).taskId();
        }
        var update = new Update(proposal, task, null);
        ledger.append(update);
        return view(owner, update);
    }

    private static Tasks.Action action(Proposal proposal) {
        return new Tasks.Action("jobs.profile.review", proposal.profile(),
                Tasks.digest(DurableJobs.JSON.writeValueAsString(proposal)));
    }

    View decide(UUID owner, UUID profile, UUID task, String key, Tasks.Decision decision, Instant expiry) {
        check(owner, Operation.REVIEW, profile);
        return store.transact(owner, profile, ledger -> {
            var current = current(owner, profile, task, Operation.REVIEW, ledger);
            view(owner, current);
            tasks.submit(owner, key, new Tasks.Decide(task, 1, decision, expiry));
            return view(owner, current);
        });
    }

    View recordManualCompletion(UUID owner, UUID profile, UUID task) {
        check(owner, Operation.TRACK, profile);
        return store.transact(owner, profile, ledger -> {
            var update = current(owner, profile, task, Operation.TRACK, ledger);
            var state = view(owner, update);
            if (update.manuallyCompletedAt() != null) return state;
            if (state.review() != Tasks.State.APPROVED) throw fail(Tasks.Error.CONFLICT);
            var completed = new Update(update.proposal(), task, clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
            ledger.complete(completed);
            return new View(completed, state.review());
        });
    }

    List<View> history(UUID owner, UUID profile) {
        check(owner, Operation.READ, profile);
        return store.transact(owner, profile, ledger -> ledger.history().stream().map(u -> view(owner, u)).toList());
    }

    private Update current(UUID owner, UUID profile, UUID task, Operation op, Ledger ledger) {
        check(owner, op, profile);
        var latest = ledger.latest();
        if (task == null || latest == null) throw fail(Tasks.Error.NOT_FOUND);
        if (!task.equals(latest.task()) || !verified(owner, profile).version().equals(latest.proposal().version()))
            throw fail(Tasks.Error.STALE);
        return latest;
    }

    private View view(UUID owner, Update update) {
        check(owner, Operation.READ, update.proposal().profile());
        if (update.task() == null) return new View(update, null);
        var task = tasks.read(owner, update.task());
        if (task.revision().number() != 1 || !task.revision().action().equals(action(update.proposal())))
            throw fail(Tasks.Error.STALE);
        return new View(update, task.state());
    }

    private Verified verified(UUID owner, UUID profile) {
        var result = reader.read(owner, profile);
        if (result == null || !owner.equals(result.owner()) || !profile.equals(result.profile())) throw fail(Tasks.Error.DENIED);
        return result;
    }
    private void check(UUID owner, Operation op, UUID profile) {
        if (owner == null || profile == null || !authority.permits(owner, op, profile)) throw fail(Tasks.Error.DENIED);
    }

    static final class PreviewStore implements Store {
        private final Map<Key,List<Update>> updates = new HashMap<>();
        public synchronized <T> T transact(UUID owner, UUID profile, Function<Ledger,T> work) {
            var key = new Key(owner, profile);
            var entries = new ArrayList<>(updates.getOrDefault(key, List.of()));
            var result = work.apply(new Ledger() {
                public Update latest() { return entries.isEmpty() ? null : entries.getLast(); }
                public Text previousCompletion(UUID version) {
                    return entries.reversed().stream().filter(u -> u.manuallyCompletedAt() != null
                            && u.proposal().version().equals(version)).map(u -> u.proposal().proposed()).findFirst().orElse(null);
                }
                public List<Update> history() { return List.copyOf(entries); }
                public void append(Update update) { entries.add(update); }
                public void complete(Update update) { entries.set(entries.size() - 1, update); }
            });
            if (!entries.isEmpty()) updates.put(key, entries);
            return result;
        }
    }
}
