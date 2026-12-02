package com.jarvis.automation.task;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import com.jarvis.automation.task.Tasks.Error;
import static com.jarvis.automation.task.Tasks.*;

/** Construct explicitly with a Task-owned DataSource. */
final class JdbcTaskStore implements TaskStore {
    private final JdbcOperations jdbc;
    private final TransactionOperations transactions;

    JdbcTaskStore(JdbcOperations jdbc, TransactionOperations transactions) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.transactions = Objects.requireNonNull(transactions);
    }

    static JdbcTaskStore using(DataSource source) {
        return new JdbcTaskStore(new JdbcTemplate(source), transactions(source));
    }

    static TransactionOperations transactions(DataSource source) {
        var tx = new TransactionTemplate(new JdbcTransactionManager(source));
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setTimeout(5);
        return tx;
    }

    @Override
    public <T> T transact(Function<Work, T> operation) {
        try {
            return transactions.execute(status -> operation.apply(new Transaction()));
        } catch (DataAccessException | TransactionException failure) {
            throw fail(Error.UNAVAILABLE);
        }
    }

    Task lockInTransaction(UUID owner, UUID id) { return new Transaction().lock(owner, id); }

    private final class Transaction implements Work {
        @Override
        public Replay reserve(UUID owner, String keyDigest, String fingerprint) {
            var inserted = jdbc.update("""
                    INSERT INTO task_automation.task_command (owner_id, key_digest, fingerprint)
                    VALUES (?, ?, ?) ON CONFLICT (owner_id, key_digest) DO NOTHING
                    """, owner, keyDigest, fingerprint);
            if (inserted == 1) return null;
            var replay = one(jdbc.query("""
                    SELECT fingerprint, task_id, revision, result_state
                    FROM task_automation.task_command WHERE owner_id = ? AND key_digest = ?
                    """, (row, n) -> {
                var taskId = row.getObject("task_id", UUID.class);
                var state = row.getString("result_state");
                if (taskId == null || state == null) throw fail(Error.UNAVAILABLE);
                return new Replay(row.getString("fingerprint"), new Receipt(taskId,
                        row.getLong("revision"), State.valueOf(state)));
            }, owner, keyDigest));
            if (replay == null) throw fail(Error.UNAVAILABLE);
            return replay;
        }

        @Override
        public Task lock(UUID owner, UUID id) {
            var row = one(jdbc.query("""
                    SELECT current_revision, state, approval_expires_at FROM task_automation.task
                    WHERE owner_id = ? AND task_id = ? FOR UPDATE
                    """, (result, n) -> new Current(result.getLong("current_revision"),
                    State.valueOf(result.getString("state")), instant(result, "approval_expires_at")), owner, id));
            if (row == null) return null;
            var action = revision(owner, id, row.revision());
            if (action == null) throw fail(Error.UNAVAILABLE);
            return new Task(id, owner, action, row.state(), row.approvalExpiresAt());
        }

        @Override
        public List<Task> list(UUID owner, UUID after, int limit) {
            String where = after == null ? "" : " AND t.task_id > ?";
            Object[] args = after == null ? new Object[]{owner, limit} : new Object[]{owner, after, limit};
            return jdbc.query("""
                    SELECT t.task_id, t.state, t.approval_expires_at, r.revision, r.operation, r.target_id,
                           r.parameters_digest, r.expires_at
                    FROM task_automation.task t JOIN task_automation.task_revision r
                      ON (r.owner_id, r.task_id, r.revision) = (t.owner_id, t.task_id, t.current_revision)
                    WHERE t.owner_id = ?
                    """ + where + " ORDER BY t.task_id LIMIT ?", (row, n) -> new Task(
                    row.getObject("task_id", UUID.class), owner, readRevision(row),
                    State.valueOf(row.getString("state")), instant(row, "approval_expires_at")), args);
        }

        @Override
        public Revision revision(UUID owner, UUID id, long number) {
            return one(jdbc.query("""
                    SELECT revision, operation, target_id, parameters_digest, expires_at
                    FROM task_automation.task_revision WHERE owner_id = ? AND task_id = ? AND revision = ?
                    """, (row, n) -> readRevision(row), owner, id, number));
        }

        @Override
        public void insert(Task task) {
            required(jdbc.update("""
                    INSERT INTO task_automation.task (owner_id, task_id, current_revision, state)
                    VALUES (?, ?, ?, ?)
                    """, task.owner(), task.id(), task.revision().number(), task.state().name()));
            insertRevision(task);
        }

        @Override
        public void update(Task task, boolean appendRevision) {
            if (appendRevision) insertRevision(task);
            required(jdbc.update("""
                    UPDATE task_automation.task SET current_revision = ?, state = ?, approval_expires_at = ?
                    WHERE owner_id = ? AND task_id = ?
                    """, task.revision().number(), task.state().name(), timestamp(task.approvalExpiresAt()),
                    task.owner(), task.id()));
        }

        private void insertRevision(Task task) {
            var revision = task.revision();
            var action = revision.action();
            required(jdbc.update("""
                    INSERT INTO task_automation.task_revision
                      (owner_id, task_id, revision, operation, target_id, parameters_digest, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, task.owner(), task.id(), revision.number(), action.operation(), action.target(),
                    action.parametersDigest(), timestamp(revision.expiresAt())));
        }

        @Override
        public void audit(Audit entry) {
            required(jdbc.update("""
                    INSERT INTO task_automation.task_audit
                      (event_id, owner_id, task_id, revision, operation, result_state, occurred_at, approval_expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, entry.id(), entry.owner(), entry.taskId(), entry.revision(), entry.operation().name(),
                    entry.state().name(), timestamp(entry.at()), timestamp(entry.approvalExpiresAt())));
        }

        @Override
        public void complete(UUID owner, String keyDigest, Receipt receipt) {
            required(jdbc.update("""
                    UPDATE task_automation.task_command SET task_id = ?, revision = ?, result_state = ?
                    WHERE owner_id = ? AND key_digest = ? AND task_id IS NULL
                    """, receipt.taskId(), receipt.revision(), receipt.state().name(), owner, keyDigest));
        }
    }

    private record Current(long revision, State state, Instant approvalExpiresAt) {}

    private static Revision readRevision(ResultSet row) throws SQLException {
        return new Revision(row.getLong("revision"), new Action(row.getString("operation"),
                row.getObject("target_id", UUID.class), row.getString("parameters_digest")), instant(row, "expires_at"));
    }

    private static OffsetDateTime timestamp(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static <T> T one(List<T> rows) {
        if (rows.size() > 1) throw fail(Error.UNAVAILABLE);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static void required(int rows) {
        if (rows != 1) throw fail(Error.UNAVAILABLE);
    }
}
