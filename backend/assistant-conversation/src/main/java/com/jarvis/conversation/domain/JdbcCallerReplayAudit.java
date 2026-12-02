package com.jarvis.conversation.domain;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

/** The unique claim row is also the append-only first-use audit record. */
final class JdbcCallerReplayAudit implements CallerAssertionVerifier.ReplayAudit {
    private final JdbcOperations jdbc;
    private final TransactionOperations transactions;

    JdbcCallerReplayAudit(JdbcOperations jdbc, TransactionOperations transactions) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.transactions = Objects.requireNonNull(transactions);
    }

    static JdbcCallerReplayAudit using(DataSource source) {
        return new JdbcCallerReplayAudit(new JdbcTemplate(source), JdbcConversationStore.transactions(source));
    }

    @Override
    public boolean consume(CallerAssertionVerifier.Assertion assertion, Instant usedAt) {
        if (!usedAt.isBefore(assertion.expires())) return false;
        return Boolean.TRUE.equals(transactions.execute(status -> jdbc.update("""
                INSERT INTO assistant.caller_assertion_audit
                    (grant_id, subject_id, session_id, resource_id, operation, oauth_client, expires_at, used_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (grant_id) DO NOTHING
                """, assertion.id(), assertion.subject(), assertion.session(), assertion.resource(),
                assertion.operation(), assertion.client(), utc(assertion.expires()), utc(usedAt)) == 1));
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }
}
