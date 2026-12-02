package com.jarvis.conversation.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import static com.jarvis.conversation.domain.ConversationOutboxRelay.*;
import static org.junit.jupiter.api.Assertions.*;

class JdbcConversationOutboxTest {
    @Test
    void selectionLocksOnlyEligibleAggregateHeadAndFinalizationFencesExpiredClaims() {
        var inTransaction = new AtomicBoolean();
        var id = UUID.randomUUID();
        var token = UUID.randomUUID();
        var claim = new Claim(new ConversationInvalidation(id, UUID.randomUUID(), 5, UUID.randomUUID(),
                UUID.randomUUID(), Instant.EPOCH), token, 1);
        var jdbc = new JdbcTemplate() {
            @Override public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
                assertTrue(inTransaction.get());
                assertTrue(sql.contains("FOR UPDATE OF candidate SKIP LOCKED"));
                assertTrue(sql.contains("earlier.source_revision < candidate.source_revision"));
                assertTrue(sql.contains("earlier.published_at IS NULL"));
                assertTrue(sql.contains("candidate.quarantined_at IS NULL"));
                assertInstanceOf(UUID.class, args[0]);
                assertEquals(LEASE_SECONDS, args[1]);
                assertEquals(MAX_ATTEMPTS + 1, args[2]);
                return List.of();
            }
            @Override public int update(String sql, Object... args) {
                assertTrue(inTransaction.get());
                assertTrue(sql.contains("claim_token = ? AND lease_until > clock_timestamp()"));
                assertEquals(List.of("ACKNOWLEDGED", true, false, 0, id, token), List.of(args));
                return 0;
            }
        };
        var store = new JdbcConversationOutbox(jdbc, new TransactionOperations() {
            @Override public <T> T execute(TransactionCallback<T> action) {
                assertTrue(inTransaction.compareAndSet(false, true));
                try {
                    return action.doInTransaction(new SimpleTransactionStatus());
                } finally {
                    inTransaction.set(false);
                }
            }
        });
        assertNull(store.claim());
        assertFalse(inTransaction.get());
        assertFalse(store.finish(claim, Code.ACKNOWLEDGED, 0));
    }
}
