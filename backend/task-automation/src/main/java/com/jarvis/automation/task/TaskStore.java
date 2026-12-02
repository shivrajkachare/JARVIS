package com.jarvis.automation.task;

import java.util.UUID;
import java.util.function.Function;
import static com.jarvis.automation.task.Tasks.*;

interface TaskStore {
    /** Returns the result only after task, revision, audit and idempotency changes commit together. */
    <T> T transact(Function<Work, T> operation);

    interface Work {
        Replay reserve(UUID owner, String keyDigest, String fingerprint);
        Task lock(UUID owner, UUID id);
        java.util.List<Task> list(UUID owner, UUID after, int limit);
        Revision revision(UUID owner, UUID id, long number);
        void insert(Task task);
        void update(Task task, boolean appendRevision);
        void audit(Audit entry);
        void complete(UUID owner, String keyDigest, Receipt receipt);
    }
}
