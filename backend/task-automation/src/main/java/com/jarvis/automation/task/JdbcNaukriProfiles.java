package com.jarvis.automation.task;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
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
import static com.jarvis.automation.task.NaukriProfiles.*;

/** Profile history, review task, decision and required audit share the Task database transaction. */
final class JdbcNaukriProfiles implements Store {
    private final JdbcOperations jdbc;
    private final TransactionOperations transactions;

    JdbcNaukriProfiles(JdbcOperations jdbc, TransactionOperations transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    static NaukriProfiles using(DataSource source, Tasks.Authority taskAuthority,
            JobOpportunities.Authority authority, Reader reader, Planner planner, Clock clock) {
        var jdbc = new JdbcTemplate(source);
        var join = new TransactionTemplate(new JdbcTransactionManager(source));
        join.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        var tasks = new Tasks(new JdbcTaskStore(jdbc, join), taskAuthority, clock);
        return new NaukriProfiles(new JdbcNaukriProfiles(jdbc, JdbcTaskStore.transactions(source)),
                tasks, authority, reader, planner, clock);
    }

    @Override public <T> T transact(UUID owner, UUID profile, Function<Ledger,T> work) {
        try {
            return transactions.execute(status -> {
                jdbc.query("SELECT pg_advisory_xact_lock(?)", (rs, n) -> true,
                        owner.getMostSignificantBits() ^ owner.getLeastSignificantBits());
                return work.apply(new Session(owner, profile));
            });
        } catch (DataAccessException | TransactionException error) {
            throw Tasks.fail(Tasks.Error.UNAVAILABLE);
        }
    }

    private static final String SELECT = """
            SELECT p.proposal, p.evidence_version, p.preparation_day, p.task_id, c.completed_at
            FROM task_automation.profile_preparation p
            LEFT JOIN task_automation.profile_completion c USING (owner_id, profile_id, preparation_day, task_id)
            WHERE p.owner_id=? AND p.profile_id=?
            """;

    private final class Session implements Ledger {
        private final UUID owner, profile;
        Session(UUID owner, UUID profile) { this.owner = owner; this.profile = profile; }

        private Update row(ResultSet rs, int index) throws SQLException {
            Proposal proposal;
            try {
                proposal = DurableJobs.JSON.readValue(rs.getString("proposal"), Proposal.class);
            } catch (tools.jackson.core.JacksonException invalid) {
                throw Tasks.fail(Tasks.Error.UNAVAILABLE);
            }
            if (proposal == null || !profile.equals(proposal.profile())
                    || !rs.getObject("evidence_version", UUID.class).equals(proposal.version())
                    || !rs.getObject("preparation_day", LocalDate.class).equals(proposal.day())) {
                throw Tasks.fail(Tasks.Error.UNAVAILABLE);
            }
            var completed = rs.getObject("completed_at", OffsetDateTime.class);
            return new Update(proposal, rs.getObject("task_id", UUID.class), completed == null ? null : completed.toInstant());
        }
        public Update latest() {
            return jdbc.query(SELECT + " ORDER BY p.preparation_day DESC LIMIT 1", this::row, owner, profile)
                    .stream().findFirst().orElse(null);
        }
        public Text previousCompletion(UUID version) {
            return jdbc.query(SELECT + " AND p.evidence_version=? AND c.completed_at IS NOT NULL ORDER BY p.preparation_day DESC LIMIT 1",
                    this::row, owner, profile, version).stream().map(u -> u.proposal().proposed()).findFirst().orElse(null);
        }
        public List<Update> history() {
            return jdbc.query(SELECT + " ORDER BY p.preparation_day", this::row, owner, profile);
        }
        public void append(Update update) {
            var proposal = update.proposal();
            var n = jdbc.update("""
                    INSERT INTO task_automation.profile_preparation
                    (owner_id,profile_id,preparation_day,evidence_version,proposal,task_id)
                    VALUES (?,?,?,?,CAST(? AS jsonb),?)
                    """, owner, profile, proposal.day(), proposal.version(), DurableJobs.JSON.writeValueAsString(proposal), update.task());
            if (n != 1) throw Tasks.fail(Tasks.Error.UNAVAILABLE);
        }
        public void complete(Update update) {
            var n = jdbc.update("""
                    INSERT INTO task_automation.profile_completion(owner_id,profile_id,preparation_day,task_id,completed_at)
                    VALUES (?,?,?,?,?)
                    """, owner, profile, update.proposal().day(), update.task(), update.manuallyCompletedAt().atOffset(ZoneOffset.UTC));
            if (n != 1) throw Tasks.fail(Tasks.Error.UNAVAILABLE);
        }
    }
}
