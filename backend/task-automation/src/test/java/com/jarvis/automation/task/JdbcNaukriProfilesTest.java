package com.jarvis.automation.task;

import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionOperations;
import static com.jarvis.automation.task.NaukriProfiles.*;
import static org.junit.jupiter.api.Assertions.*;

class JdbcNaukriProfilesTest {
    private final UUID owner = UUID.randomUUID(), profile = UUID.randomUUID(), task = UUID.randomUUID();
    private final LocalDate day = LocalDate.of(2026, 12, 4);
    private final Text text = new Text("Example", "Example summary");
    private final Proposal proposal = new Proposal(profile, UUID.randomUUID(), day, new Experience(30, 20), text, text);
    private final Instant completed = Instant.parse("2026-12-04T10:00:00.123456Z");
    private final List<String> statements = new ArrayList<>();
    private String json = DurableJobs.JSON.writeValueAsString(proposal);
    private LocalDate storedDay = day;
    private int affected = 1;

    private final JdbcTemplate jdbc = new JdbcTemplate() {
        @Override public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
            if (sql.contains("pg_advisory_xact_lock")) {
                assertArrayEquals(new Object[]{owner.getMostSignificantBits() ^ owner.getLeastSignificantBits()}, args);
                statements.add("lock");
                return List.of();
            }
            assertTrue(sql.contains("WHERE p.owner_id=? AND p.profile_id=?"));
            assertTrue(sql.contains("USING (owner_id, profile_id, preparation_day, task_id)"));
            assertEquals(owner, args[0]);
            assertEquals(profile, args[1]);
            if (args.length == 3) {
                assertTrue(sql.contains("p.evidence_version=? AND c.completed_at IS NOT NULL"));
                assertEquals(proposal.version(), args[2]);
            }
            var rs = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ResultSet.class},
                    (proxy, method, values) -> switch ((String) values[0]) {
                        case "proposal" -> json;
                        case "evidence_version" -> proposal.version();
                        case "preparation_day" -> storedDay;
                        case "task_id" -> task;
                        case "completed_at" -> completed.atOffset(ZoneOffset.UTC);
                        default -> throw new AssertionError("Unexpected column");
                    });
            try { return List.of(mapper.mapRow(rs, 0)); }
            catch (SQLException e) { throw new AssertionError(e); }
        }

        @Override public int update(String sql, Object... args) {
            if (sql.contains("INSERT INTO task_automation.profile_preparation")) {
                assertArrayEquals(new Object[]{owner, profile, day, proposal.version(), json, task}, args);
                statements.add("append");
            } else {
                assertTrue(sql.contains("INSERT INTO task_automation.profile_completion"));
                assertArrayEquals(new Object[]{owner, profile, day, task, completed.atOffset(ZoneOffset.UTC)}, args);
                statements.add("complete");
            }
            return affected;
        }
    };
    private final JdbcNaukriProfiles store = new JdbcNaukriProfiles(jdbc, TransactionOperations.withoutTransaction());

    @Test void bindsLedgerKeysAndRehydratesHistory() {
        var update = new Update(proposal, task, completed);
        store.transact(owner, profile, ledger -> {
            ledger.append(new Update(proposal, task, null));
            ledger.complete(update);
            assertEquals(update, ledger.latest());
            assertEquals(List.of(update), ledger.history());
            assertEquals(text, ledger.previousCompletion(proposal.version()));
            return null;
        });
        assertEquals(List.of("lock", "append", "complete"), statements);
    }

    @Test void rejectsInconsistentRowsAndMissingWrite() {
        storedDay = day.plusDays(1);
        assertUnavailable(() -> store.transact(owner, profile, Ledger::latest));
        storedDay = day;
        json = "private malformed content";
        assertUnavailable(() -> store.transact(owner, profile, Ledger::history));
        affected = 0;
        assertUnavailable(() -> store.transact(owner, profile, ledger -> {
            ledger.complete(new Update(proposal, task, completed));
            return null;
        }));
    }

    private static void assertUnavailable(Runnable work) {
        var failure = assertThrows(Tasks.Failure.class, work::run);
        assertEquals(Tasks.Error.UNAVAILABLE, failure.error);
        assertNull(failure.getCause());
    }
}
