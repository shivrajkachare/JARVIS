package com.jarvis.automation.task;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import com.jarvis.automation.task.JobOpportunities.Opportunity;

interface JobStore {
    /** Owner-bound transaction. Mutations serialize across all processes for this owner. */
    <T> T transact(UUID owner, boolean writing, Function<Work,T> action);

    interface Work {
        UUID vacancy(String employerKey, String requisition);
        UUID alias(JobListingProvider.Source source, String sourceId);
        void insertListing(Opportunity job, String employerKey);
        void link(UUID id, JobListingProvider.Listing posting);
        Opportunity latest(UUID id);
        List<Opportunity> list(UUID after, int limit);
        void reserveApplication(UUID id, UUID application);
        void append(DurableJobs.Entry entry);
        DurableJobs.Entry entry(UUID id, long revision);
        boolean completed(UUID id, long dueRevision);
        List<DurableJobs.Entry> history(UUID id, long after, int limit);
        List<DurableJobs.Count> counts(Instant start, Instant end);
        void bind(UUID id, long revision, String digest, JobMatching.Result result);
        JobMatching.Result draft(UUID id, long revision, String digest);
        DurableJobs.Saved replay(String keyDigest);
        void audit(String keyDigest, String fingerprint, JobOpportunities.Operation operation,
                   DurableJobs.Receipt receipt, Instant now);
    }
}
