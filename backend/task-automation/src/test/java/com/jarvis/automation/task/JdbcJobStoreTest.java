package com.jarvis.automation.task;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import static org.junit.jupiter.api.Assertions.*;

class JdbcJobStoreTest {
    final List<String> calls = new ArrayList<>();
    boolean failAudit;
    final UUID owner = UUID.randomUUID();
    final TransactionOperations tx = new TransactionOperations() {
        public <T> T execute(TransactionCallback<T> callback) {
            calls.add("begin");
            try {
                var result = callback.doInTransaction(new SimpleTransactionStatus());
                calls.add("commit");
                return result;
            } catch (RuntimeException error) { calls.add("rollback"); throw error; }
        }
    };

    final JdbcTemplate jdbc = new JdbcTemplate() {
        public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
            if (sql.contains("pg_advisory_xact_lock")) calls.add("owner lock");
            else {
                assertTrue(sql.contains("job_command") && sql.contains("owner_id=? AND key_digest=?"));
                assertEquals(owner, args[0]);
                calls.add("replay check");
            }
            return List.of();
        }
        public <T> List<T> queryForList(String sql, Class<T> type, Object... args) {
            assertEquals(owner, args[0]);
            assertTrue(sql.contains("WHERE owner_id=?"));
            calls.add(sql.contains("job_alias") ? "alias check" : "vacancy check");
            return List.of();
        }
        public int update(String sql, Object... args) {
            assertEquals(owner, args[0]);
            if (sql.contains("job_listing")) calls.add("listing");
            else if (sql.contains("job_revision")) calls.add("revision");
            else if (sql.contains("job_alias")) calls.add("alias");
            else if (sql.contains("job_command")) {
                calls.add("audit and receipt");
                if (failAudit) throw new DataAccessResourceFailureException("private database diagnostic");
            } else fail("Unexpected statement");
            return 1;
        }
    };

    void intake() {
        var jobs = new DurableJobs(new JdbcJobStore(jdbc, tx), (actor, op, target) -> true, Clock.systemUTC());
        jobs.intake(owner, "jdbc-intake-fixture", new JobListingProvider.Manual(new JobListingProvider.Listing(
                JobListingProvider.Source.MANUAL, "sample", "Example", "req", "Platform Engineer", List.of())));
    }

    @Test void ownerLockPrecedesReplayAndAllWritesShareTheTransaction() {
        intake();
        assertEquals(List.of("begin","owner lock","replay check","vacancy check","alias check","listing",
                "revision","alias","audit and receipt","commit"), calls);
    }
    @Test void missingAuditRollsBackAndRedactsDatabaseDiagnostics() {
        failAudit = true;
        var failure = assertThrows(Tasks.Failure.class, this::intake);
        assertEquals(Tasks.Error.UNAVAILABLE, failure.error);
        assertNull(failure.getCause());
        assertEquals("rollback", calls.getLast());
        assertFalse(calls.contains("commit"));
    }
}
