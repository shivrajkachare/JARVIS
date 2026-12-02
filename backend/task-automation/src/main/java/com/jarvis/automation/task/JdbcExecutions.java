package com.jarvis.automation.task;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.Function;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.json.JsonMapper;
import static com.jarvis.automation.task.Executions.*;

final class JdbcExecutions implements Executions.Store, ExecutionRelay.Store {
    private static final JsonMapper JSON = new JsonMapper();
    private final JdbcOperations jdbc;
    private final TransactionOperations tx;
    private final JdbcTaskStore tasks;

    JdbcExecutions(JdbcOperations jdbc, TransactionOperations tx) {
        this.jdbc = java.util.Objects.requireNonNull(jdbc);
        this.tx = java.util.Objects.requireNonNull(tx);
        tasks = new JdbcTaskStore(jdbc, tx);
    }

    static JdbcExecutions using(DataSource source) {
        return new JdbcExecutions(new JdbcTemplate(source), JdbcTaskStore.transactions(source));
    }

    @Override public <T> T transact(Function<Work,T> operation) {
        return transaction(() -> operation.apply(new Tx()));
    }

    private <T> T transaction(Supplier<T> operation) {
        try {
            return tx.execute(status -> operation.get());
        } catch (DataAccessException | TransactionException unavailable) {
            throw Tasks.fail(Tasks.Error.UNAVAILABLE);
        }
    }

    @Override public ExecutionRelay.Lease claim(Instant at) {
        return transaction(() -> one(jdbc.query("""
                WITH ready AS (
                    SELECT o.event_id FROM task_automation.execution_outbox o
                    WHERE o.published_at IS NULL AND NOT o.held AND o.available_at <= ?
                      AND (o.lease_until IS NULL OR o.lease_until <= ?)
                      AND NOT EXISTS (
                        SELECT 1 FROM task_automation.execution_outbox prior
                        WHERE prior.task_id=o.task_id AND prior.seq<o.seq AND prior.published_at IS NULL
                      )
                    ORDER BY o.seq LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE task_automation.execution_outbox o
                SET token=?, lease_until=?, attempts=LEAST(o.attempts+1,6)
                FROM ready WHERE o.event_id=ready.event_id
                RETURNING o.event_id,o.task_id,o.envelope,o.token,o.attempts
                """, (row, n) -> new ExecutionRelay.Lease(row.getObject("event_id", UUID.class),
                row.getObject("task_id", UUID.class), row.getString("envelope"), row.getObject("token", UUID.class),
                row.getInt("attempts")), time(at), time(at), UUID.randomUUID(), time(at.plusSeconds(60)))));
    }

    @Override public boolean finish(ExecutionRelay.Lease lease, Instant at, Instant retry, boolean acknowledged) {
        return Boolean.TRUE.equals(transaction(() -> jdbc.update("""
                UPDATE task_automation.execution_outbox
                SET token=NULL,lease_until=NULL,published_at=?,available_at=COALESCE(?,available_at),held=?
                WHERE event_id=? AND token=? AND published_at IS NULL AND lease_until>?
                """, time(acknowledged ? at : null), time(retry), !acknowledged && retry == null, lease.event(),
                lease.token(), time(at)) == 1));
    }

    private final class Tx implements Work {
        @Override public Tasks.Task task(UUID owner, UUID id) { return tasks.lockInTransaction(owner, id); }

        @Override public Attempt findRun(UUID owner, UUID task, UUID run) {
            return one(jdbc.query("""
                    SELECT * FROM task_automation.execution_attempt
                    WHERE owner_id=? AND task_id=? AND run_id=?
                    """, JdbcExecutions::attempt, owner, task, run));
        }

        @Override public Attempt lock(UUID id) {
            return one(jdbc.query("SELECT * FROM task_automation.execution_attempt WHERE attempt_id=? FOR UPDATE",
                    JdbcExecutions::attempt, id));
        }

        @Override public boolean active(UUID owner, UUID task) {
            return !jdbc.query("""
                    SELECT 1 FROM task_automation.execution_attempt WHERE owner_id=? AND task_id=?
                      AND state IN ('QUEUED','CLAIMED','UNCERTAIN') LIMIT 1
                    """, (row, n) -> true, owner, task).isEmpty();
        }

        @Override public void insert(Attempt a) {
            expect(jdbc.update("""
                    INSERT INTO task_automation.execution_attempt
                      (attempt_id,owner_id,task_id,revision,worker_id,run_id,request_event_id,expires_at,state)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    """, a.id(), a.owner(), a.task(), a.revision(), a.worker(), a.run(), a.event(),
                    time(a.expiresAt()), a.state().name()));
        }

        @Override public void update(Attempt a) {
            expect(jdbc.update("UPDATE task_automation.execution_attempt SET state=?,result_code=? WHERE attempt_id=?",
                    a.state().name(), a.resultCode(), a.id()));
        }

        @Override public void outbox(DesktopEvents.Request event) {
            expect(jdbc.update("""
                    INSERT INTO task_automation.execution_outbox (event_id,task_id,envelope,available_at)
                    VALUES (?,?,?,?)
                    """, event.eventId(), event.task(), JSON.writeValueAsString(event.envelope()), time(event.occurredAt())));
        }

        @Override public void audit(Attempt a, Instant at, String operation, String actorType, UUID actorId) {
            expect(jdbc.update("""
                    INSERT INTO task_automation.execution_audit
                      (event_id,attempt_id,state,operation,actor_type,actor_id,occurred_at)
                    VALUES (?,?,?,?,?,?,?)
                    """, UUID.randomUUID(), a.id(), a.state().name(), operation, actorType, actorId, time(at)));
        }

        @Override public Inbox reserveResult(Seen seen, boolean eligible) {
            var r = seen.report();
            var fingerprint = Tasks.digest(String.join("|", "desktop-result-v1", seen.worker().toString(),
                    r.eventType(), r.producer(), r.occurredAt().toString(), r.correlationId().toString(),
                    r.causationId().toString(), r.aggregateId().toString(), r.attemptId().toString(),
                    r.outcome().name(), r.code()));
            int inserted = eligible ? jdbc.update("""
                    INSERT INTO task_automation.execution_result_inbox (event_id,attempt_id,fingerprint)
                    VALUES (?,?,?) ON CONFLICT (event_id) DO NOTHING
                    """, r.eventId(), r.attemptId(), fingerprint) : 0;
            if (inserted == 1) return Inbox.NEW;
            var existing = one(jdbc.query("SELECT fingerprint FROM task_automation.execution_result_inbox WHERE event_id=?",
                    (row, n) -> row.getString(1), r.eventId()));
            if (existing == null) {
                if (eligible) throw Tasks.fail(Tasks.Error.UNAVAILABLE);
                return Inbox.ABSENT;
            }
            return fingerprint.equals(existing) ? Inbox.DUPLICATE : Inbox.CONFLICT;
        }
    }

    private static Attempt attempt(ResultSet row, int n) throws SQLException {
        return new Attempt(row.getObject("attempt_id", UUID.class), row.getObject("owner_id", UUID.class),
                row.getObject("task_id", UUID.class), row.getLong("revision"), row.getObject("worker_id", UUID.class),
                row.getObject("run_id", UUID.class), row.getObject("request_event_id", UUID.class),
                row.getObject("expires_at", OffsetDateTime.class).toInstant(),
                State.valueOf(row.getString("state")), row.getString("result_code"));
    }

    private static OffsetDateTime time(Instant at) {
        return at == null ? null : at.atOffset(ZoneOffset.UTC);
    }

    private static void expect(int count) {
        if (count != 1) throw Tasks.fail(Tasks.Error.UNAVAILABLE);
    }

    private static <T> T one(List<T> list) {
        if (list.size() > 1) throw Tasks.fail(Tasks.Error.UNAVAILABLE);
        return list.isEmpty() ? null : list.getFirst();
    }
}
