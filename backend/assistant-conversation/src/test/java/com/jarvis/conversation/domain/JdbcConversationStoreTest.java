package com.jarvis.conversation.domain;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import static org.junit.jupiter.api.Assertions.*;

class JdbcConversationStoreTest {
    @Test
    void creationReservesTheScopedDigestAndInsertsTheConversationInOneTransaction() {
        var writes = new ArrayList<String>();
        var subject = UUID.randomUUID();
        var key = "owner-create-retry-01";
        var jdbc = new JdbcTemplate() {
            @Override public int update(String sql, Object... args) {
                writes.add(sql);
                assertFalse(List.of(args).contains(key));
                if (sql.contains("request_replay")) {
                    assertTrue(sql.contains("ON CONFLICT (subject_id, caller, action, target_id, key_digest)"));
                    assertEquals(subject, args[0]);
                    assertEquals("assistant-bff", args[1]);
                    assertEquals("CREATE", args[2]);
                    assertEquals(subject, args[3]);
                    assertTrue(args[4].toString().matches("[a-f0-9]{64}"));
                } else {
                    assertEquals(subject, args[1]);
                }
                return 1;
            }
        };
        var transactions = new TransactionOperations() {
            @Override public <T> T execute(TransactionCallback<T> action) {
                assertTrue(writes.isEmpty());
                var value = action.doInTransaction(new SimpleTransactionStatus());
                assertEquals(2, writes.size());
                return value;
            }
        };
        var service = new Conversations(new JdbcConversationStore(jdbc, transactions),
                (actor, action, target) -> true, Clock.systemUTC());
        assertEquals(subject, service.create(new Conversations.Actor(subject, "assistant-bff"), key).owner());
        assertTrue(writes.getLast().contains("INSERT INTO assistant.conversation"));
    }

    @Test
    void driverAndUncertainCommitErrorsReturnOnlyStableCodes() {
        var jdbc = new JdbcTemplate() {
            @Override public int update(String sql, Object... args) {
                throw new DataIntegrityViolationException("synthetic private driver detail");
            }
        };
        var store = new JdbcConversationStore(jdbc, TransactionOperations.withoutTransaction());
        var service = new Conversations(store, (actor, action, target) -> true, Clock.systemUTC());
        var actor = new Conversations.Actor(UUID.randomUUID(), "assistant-bff");
        assertUnavailable(() -> service.create(actor, "owner-create-retry-02"));
        var lostCommit = new TransactionOperations() {
            @Override public <T> T execute(TransactionCallback<T> action) {
                action.doInTransaction(new SimpleTransactionStatus());
                throw new TransactionSystemException("synthetic private commit detail");
            }
        };
        var uncertainStore = new JdbcConversationStore(jdbc, lostCommit);
        assertUnavailable(() -> uncertainStore.transact(work -> "result before commit"));
    }

    private static void assertUnavailable(Runnable operation) {
        var failure = assertThrows(Conversations.Failure.class, operation::run);
        assertEquals(Conversations.Error.UNAVAILABLE, failure.code);
        assertEquals("UNAVAILABLE", failure.getMessage());
        assertNull(failure.getCause());
    }
}
