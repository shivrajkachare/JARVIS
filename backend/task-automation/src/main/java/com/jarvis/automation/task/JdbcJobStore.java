package com.jarvis.automation.task;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;
import static com.jarvis.automation.task.DurableJobs.*;
import static com.jarvis.automation.task.JobOpportunities.*;

final class JdbcJobStore implements JobStore {
    private final JdbcOperations jdbc;
    private final TransactionOperations transactions;

    JdbcJobStore(JdbcOperations jdbc, TransactionOperations transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    static JdbcJobStore using(DataSource source) {
        return new JdbcJobStore(new JdbcTemplate(source), JdbcTaskStore.transactions(source));
    }

    @Override public <T> T transact(UUID owner, boolean writing, Function<Work,T> action) {
        try {
            return transactions.execute(status -> {
                // READ COMMITTED gives commands queued behind this lock a fresh snapshot after acquisition.
                if (writing) jdbc.query("SELECT pg_advisory_xact_lock(?)", (rs, i) -> true,
                        owner.getMostSignificantBits() ^ owner.getLeastSignificantBits());
                return action.apply(new Session(owner));
            });
        } catch (DataAccessException | TransactionException error) {
            throw Tasks.fail(Tasks.Error.UNAVAILABLE);
        }
    }

    private static final String REVISIONS = """
            SELECT r.*, l.listing FROM task_automation.job_revision r
            JOIN task_automation.job_listing l USING (owner_id,job_id)
            WHERE r.owner_id=?
            """;

    private final class Session implements Work {
        private final UUID owner;
        Session(UUID owner) { this.owner = owner; }

        public UUID vacancy(String employerKey, String requisition) {
            return first(jdbc.queryForList("SELECT job_id FROM task_automation.job_listing WHERE owner_id=? AND employer_key=? AND requisition=?",
                    UUID.class, owner, employerKey, requisition));
        }
        public UUID alias(JobListingProvider.Source source, String sourceId) {
            return first(jdbc.queryForList("SELECT job_id FROM task_automation.job_alias WHERE owner_id=? AND source=? AND source_id=?",
                    UUID.class, owner, source.name(), sourceId));
        }
        public void insertListing(Opportunity job, String employerKey) {
            required(jdbc.update("""
                    INSERT INTO task_automation.job_listing(owner_id,job_id,employer_key,requisition,listing)
                    VALUES (?,?,?,?,CAST(? AS jsonb))
                    """, owner, job.id(), employerKey, job.listing().requisition(), JSON.writeValueAsString(job.listing())));
        }
        public void link(UUID id, JobListingProvider.Listing posting) {
            required(jdbc.update("INSERT INTO task_automation.job_alias(owner_id,source,source_id,job_id) VALUES (?,?,?,?)",
                    owner, posting.source().name(), posting.sourceId(), id));
        }
        public Opportunity latest(UUID id) {
            return first(jdbc.query(REVISIONS + " AND r.job_id=? ORDER BY revision DESC LIMIT 1",
                    (rs, i) -> opportunity(rs), owner, id));
        }
        public List<Opportunity> list(UUID after, int limit) {
            return jdbc.query("""
                    SELECT r.*, l.listing FROM task_automation.job_listing l
                    JOIN LATERAL (SELECT * FROM task_automation.job_revision v WHERE v.owner_id=l.owner_id
                      AND v.job_id=l.job_id ORDER BY revision DESC LIMIT 1) r ON true
                    WHERE l.owner_id=? AND (CAST(? AS uuid) IS NULL OR l.job_id>?) ORDER BY l.job_id LIMIT ?
                    """, (rs, i) -> opportunity(rs), owner, after, after, limit);
        }
        public void reserveApplication(UUID id, UUID application) {
            required(jdbc.update("INSERT INTO task_automation.job_application(owner_id,job_id,application_id) VALUES (?,?,?)",
                    owner, id, application));
        }
        public void append(Entry entry) {
            var job = entry.job();
            required(jdbc.update("""
                    INSERT INTO task_automation.job_revision(owner_id,job_id,revision,stage,application_id,
                        activity,due_at,related_revision,confirmation_ref,occurred_at) VALUES (?,?,?,?,?,?,?,?,?,?)
                    """, owner, job.id(), job.revision(), job.stage().name(), job.applicationId(), entry.activity().name(),
                    timestamp(entry.dueAt()), entry.relatedRevision(), entry.confirmationRef(), timestamp(entry.at())));
        }
        public Entry entry(UUID id, long revision) {
            return first(jdbc.query(REVISIONS + " AND r.job_id=? AND revision=?", (rs, i) -> event(rs), owner, id, revision));
        }
        public boolean completed(UUID id, long dueRevision) {
            return !jdbc.queryForList("SELECT revision FROM task_automation.job_revision WHERE owner_id=? AND job_id=? AND related_revision=?",
                    Long.class, owner, id, dueRevision).isEmpty();
        }
        public List<Entry> history(UUID id, long after, int limit) {
            return jdbc.query(REVISIONS + " AND r.job_id=? AND revision>? ORDER BY revision LIMIT ?",
                    (rs, i) -> event(rs), owner, id, after, limit);
        }
        public List<Count> counts(Instant start, Instant end) {
            return jdbc.query("""
                    SELECT activity,stage,count(*) AS total FROM task_automation.job_revision
                    WHERE owner_id=? AND occurred_at>=? AND occurred_at<? GROUP BY activity,stage ORDER BY activity,stage
                    """, (rs, i) -> new Count(Activity.valueOf(rs.getString("activity")),
                    Stage.valueOf(rs.getString("stage")), rs.getLong("total")), owner, timestamp(start), timestamp(end));
        }
        public void bind(UUID id, long revision, String digest, JobMatching.Result result) {
            jdbc.update("""
                    INSERT INTO task_automation.job_draft(owner_id,job_id,revision,digest,prepared)
                    VALUES (?,?,?,?,CAST(? AS jsonb)) ON CONFLICT (owner_id,job_id,revision,digest) DO NOTHING
                    """, owner, id, revision, digest, JSON.writeValueAsString(result));
        }
        public JobMatching.Result draft(UUID id, long revision, String digest) {
            return first(jdbc.query("SELECT prepared FROM task_automation.job_draft WHERE owner_id=? AND job_id=? AND revision=? AND digest=?",
                    (rs, i) -> JSON.readValue(rs.getString(1), JobMatching.Result.class), owner, id, revision, digest));
        }
        public Saved replay(String hash) {
            return first(jdbc.query("SELECT fingerprint,job_id,revision,draft_digest FROM task_automation.job_command WHERE owner_id=? AND key_digest=?",
                    (rs, i) -> new Saved(rs.getString(1), new Receipt(rs.getObject(2, UUID.class), rs.getLong(3),
                    rs.getString(4))), owner, hash));
        }
        public void audit(String hash, String fingerprint, Operation operation, Receipt receipt, Instant at) {
            required(jdbc.update("""
                    INSERT INTO task_automation.job_command(owner_id,key_digest,fingerprint,operation,job_id,revision,draft_digest,occurred_at)
                    VALUES (?,?,?,?,?,?,?,?)
                    """, owner, hash, fingerprint, operation.name(), receipt.jobId(), receipt.revision(), receipt.draftDigest(), timestamp(at)));
        }
    }

    private static Opportunity opportunity(ResultSet rs) throws SQLException {
        return new Opportunity(rs.getObject("job_id", UUID.class), rs.getObject("owner_id", UUID.class),
                JSON.readValue(rs.getString("listing"), JobListingProvider.Listing.class),
                Stage.valueOf(rs.getString("stage")), rs.getLong("revision"), rs.getObject("application_id", UUID.class));
    }
    private static Entry event(ResultSet rs) throws SQLException {
        var due = rs.getObject("due_at", OffsetDateTime.class);
        return new Entry(opportunity(rs), Activity.valueOf(rs.getString("activity")), due == null ? null : due.toInstant(),
                rs.getObject("related_revision", Long.class), rs.getObject("confirmation_ref", UUID.class),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant());
    }
    private static OffsetDateTime timestamp(Instant at) { return at == null ? null : at.atOffset(ZoneOffset.UTC); }
    private static <T> T first(List<T> rows) { return rows.isEmpty() ? null : rows.getFirst(); }
    private static void required(int count) { if (count != 1) throw Tasks.fail(Tasks.Error.UNAVAILABLE); }
}
