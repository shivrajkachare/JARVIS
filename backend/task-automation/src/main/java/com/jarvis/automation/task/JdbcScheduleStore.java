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
import static com.jarvis.automation.task.Schedules.*;
import static com.jarvis.automation.task.Tasks.fail;
import com.jarvis.automation.task.Tasks.Error;

final class JdbcScheduleStore implements ScheduleStore {
    private static final String TABLE = "task_automation.task_schedule";
    private final JdbcOperations jdbc;
    private final TransactionOperations transactions;
    private final JdbcTaskStore tasks;

    JdbcScheduleStore(JdbcOperations jdbc, TransactionOperations transactions) {
        this.jdbc = java.util.Objects.requireNonNull(jdbc);
        this.transactions = java.util.Objects.requireNonNull(transactions);
        this.tasks = new JdbcTaskStore(jdbc, transactions);
    }

    static JdbcScheduleStore using(DataSource dataSource) {
        return new JdbcScheduleStore(new JdbcTemplate(dataSource), JdbcTaskStore.transactions(dataSource));
    }

    @Override
    public <T> T transact(Function<Work, T> operation) {
        try {
            return transactions.execute(status -> operation.apply(new Tx()));
        } catch (DataAccessException | TransactionException unavailable) {
            throw fail(Error.UNAVAILABLE);
        }
    }

    private final class Tx implements Work {
        @Override public Schedule reserve(Schedule s) {
            int inserted = jdbc.update("""
                    INSERT INTO task_automation.task_schedule
                      (schedule_id, owner_id, task_id, revision, first_at, zone, frequency, occurrence_at, due_at, state)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'WAITING')
                    ON CONFLICT (owner_id, task_id, revision) DO NOTHING
                    """, s.id(), s.owner(), s.task(), s.revision(), timestamp(s.spec().firstAt()),
                    s.spec().zone(), s.spec().frequency().name(), timestamp(s.occurrence()), timestamp(s.due()));
            if (inserted == 1) return null;
            var previous = one(jdbc.query("SELECT * FROM " + TABLE + " WHERE owner_id = ? AND task_id = ? AND revision = ?",
                    JdbcScheduleStore::row, s.owner(), s.task(), s.revision()));
            if (previous == null) throw fail(Error.UNAVAILABLE);
            return previous;
        }

        @Override public Schedule due(Instant now) {
            return one(jdbc.query("""
                    SELECT * FROM task_automation.task_schedule
                    WHERE (state = 'WAITING' AND due_at <= ?)
                       OR (state IN ('CLAIMED', 'DISPATCHING') AND lease_until <= ?)
                    ORDER BY CASE WHEN state = 'WAITING' THEN due_at ELSE lease_until END, schedule_id
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, JdbcScheduleStore::row, timestamp(now), timestamp(now)));
        }

        @Override public Schedule lock(UUID id) {
            return one(jdbc.query("SELECT * FROM " + TABLE + " WHERE schedule_id = ? FOR UPDATE",
                    JdbcScheduleStore::row, id));
        }

        @Override public Tasks.Task task(UUID owner, UUID id) { return tasks.lockInTransaction(owner, id); }

        @Override public void update(Schedule s) {
            required(jdbc.update("""
                    UPDATE task_automation.task_schedule
                    SET occurrence_at = ?, due_at = ?, state = ?, attempts = ?, claim_token = ?, lease_until = ?
                    WHERE schedule_id = ?
                    """, timestamp(s.occurrence()), timestamp(s.due()), s.state().name(), s.attempts(),
                    s.token(), timestamp(s.leaseUntil()), s.id()));
        }

        @Override public void audit(Schedule s, String event, Instant now) {
            required(jdbc.update("""
                    INSERT INTO task_automation.schedule_audit
                      (event_id, schedule_id, occurrence_at, attempt, event_type, occurred_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID(), s.id(), timestamp(s.occurrence()), s.attempts(), event, timestamp(now)));
        }
    }

    private static Schedule row(ResultSet row, int index) throws SQLException {
        var spec = new Spec(time(row, "first_at"), row.getString("zone"), Frequency.valueOf(row.getString("frequency")));
        return new Schedule(row.getObject("schedule_id", UUID.class), row.getObject("owner_id", UUID.class),
                row.getObject("task_id", UUID.class), row.getLong("revision"), spec, time(row, "occurrence_at"),
                time(row, "due_at"), State.valueOf(row.getString("state")), row.getInt("attempts"),
                row.getObject("claim_token", UUID.class), time(row, "lease_until"));
    }

    private static Instant time(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime timestamp(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }

    private static <T> T one(List<T> rows) {
        if (rows.size() > 1) throw fail(Error.UNAVAILABLE);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static void required(int updates) {
        if (updates != 1) throw fail(Error.UNAVAILABLE);
    }
}
