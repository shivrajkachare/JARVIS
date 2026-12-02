package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import static org.junit.jupiter.api.Assertions.*;

class JdbcTaskStoreTest {
    private final List<String> calls = new ArrayList<>();
    private boolean failAudit;
    private final TransactionOperations transactions = new TransactionOperations() {
        @Override public <T> T execute(TransactionCallback<T> callback) {
            calls.add("begin");
            try {
                TransactionStatus status = new SimpleTransactionStatus();
                var result = callback.doInTransaction(status);
                calls.add("commit");
                return result;
            } catch (RuntimeException error) {
                calls.add("rollback");
                throw error;
            }
        }
    };
    private final JdbcTemplate jdbc = new JdbcTemplate() {
        @Override public int update(String sql, Object... values) {
            if (sql.contains("INSERT INTO task_automation.task_command")) {
                assertTrue(sql.contains("ON CONFLICT (owner_id, key_digest) DO NOTHING"));
                assertTrue(values[1].toString().matches("[0-9a-f]{64}"));
                calls.add("reserve");
            } else if (sql.contains("INSERT INTO task_automation.task_revision")) {
                calls.add("revision");
            } else if (sql.contains("INSERT INTO task_automation.task_audit")) {
                calls.add("audit");
                if (failAudit) throw new DataAccessResourceFailureException("private diagnostic");
            } else if (sql.contains("INSERT INTO task_automation.task (")) {
                calls.add("task");
            } else if (sql.contains("UPDATE task_automation.task_command")) {
                calls.add("receipt");
            } else {
                fail("Unexpected SQL");
            }
            return 1;
        }
    };

    @Test
    void commitsCommandTaskRevisionAndAuditTogether() {
        assertEquals(Tasks.State.PENDING, create().state());
        assertEquals(List.of("begin", "reserve", "task", "revision", "audit", "receipt", "commit"), calls);
    }

    @Test
    void auditWriteFailureAbortsAndRedactsDiagnostics() {
        failAudit = true;
        var error = assertThrows(Tasks.Failure.class, this::create);
        assertEquals(Tasks.Error.UNAVAILABLE, error.error);
        assertNull(error.getCause());
        assertEquals(List.of("begin", "reserve", "task", "revision", "audit", "rollback"), calls);
    }

    private Tasks.Receipt create() {
        var now = Instant.parse("2026-12-02T10:00:00Z");
        var tasks = new Tasks(new JdbcTaskStore(jdbc, transactions), (owner, operation, id, revision) -> true,
                Clock.fixed(now, ZoneOffset.UTC));
        return tasks.submit(UUID.randomUUID(), "synthetic-task-key", new Tasks.Create(
                new Tasks.Action("desktop.proposal", UUID.randomUUID(), "a".repeat(64)), now.plusSeconds(30)));
    }
}
