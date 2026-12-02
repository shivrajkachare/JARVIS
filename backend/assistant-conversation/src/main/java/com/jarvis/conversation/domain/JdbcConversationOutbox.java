package com.jarvis.conversation.domain;

import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;

import static com.jarvis.conversation.domain.ConversationOutboxRelay.*;

/** Assistant-owned outbox access. Both operations are short independent transactions. */
final class JdbcConversationOutbox implements Store {
    private final JdbcOperations jdbc;
    private final TransactionOperations transactions;

    JdbcConversationOutbox(JdbcOperations jdbc, TransactionOperations transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    static JdbcConversationOutbox using(DataSource source) {
        return new JdbcConversationOutbox(new JdbcTemplate(source), JdbcConversationStore.transactions(source));
    }

    @Override
    public Claim claim() {
        var token = UUID.randomUUID();
        return transact(() -> jdbc.query("""
                WITH head AS (
                    SELECT candidate.event_id
                    FROM assistant.conversation_outbox candidate
                    WHERE candidate.published_at IS NULL AND candidate.quarantined_at IS NULL
                      AND candidate.next_attempt_at <= statement_timestamp()
                      AND (candidate.lease_until IS NULL OR candidate.lease_until <= statement_timestamp())
                      AND NOT EXISTS (
                          SELECT 1 FROM assistant.conversation_outbox earlier
                          WHERE earlier.aggregate_id = candidate.aggregate_id AND earlier.published_at IS NULL
                            AND earlier.source_revision < candidate.source_revision
                      )
                    ORDER BY candidate.next_attempt_at, candidate.occurred_at, candidate.event_id
                    LIMIT 1 FOR UPDATE OF candidate SKIP LOCKED
                )
                UPDATE assistant.conversation_outbox entry
                SET claim_token = ?, lease_until = statement_timestamp() + (? * interval '1 second'),
                    attempts = LEAST(entry.attempts + 1, ?)
                FROM head WHERE entry.event_id = head.event_id
                RETURNING entry.event_id, entry.aggregate_id, entry.source_revision, entry.source_scope_id,
                          entry.correlation_id, entry.occurred_at, entry.attempts
                """, (row, index) -> new Claim(new ConversationInvalidation(row.getObject("event_id", UUID.class),
                row.getObject("aggregate_id", UUID.class), row.getLong("source_revision"),
                row.getObject("source_scope_id", UUID.class), row.getObject("correlation_id", UUID.class),
                row.getObject("occurred_at", OffsetDateTime.class).toInstant()), token, row.getInt("attempts")),
                token, LEASE_SECONDS, MAX_ATTEMPTS + 1).stream().findFirst().orElse(null));
    }

    @Override
    public boolean finish(Claim claim, Code code, int delayMillis) {
        return transact(() -> jdbc.update("""
                UPDATE assistant.conversation_outbox
                SET claim_token = NULL, lease_until = NULL, last_result = ?,
                    published_at = CASE WHEN ? THEN statement_timestamp() END,
                    quarantined_at = CASE WHEN ? THEN statement_timestamp() END,
                    next_attempt_at = statement_timestamp() + (? * interval '1 millisecond')
                WHERE event_id = ? AND claim_token = ? AND lease_until > clock_timestamp()
                  AND published_at IS NULL AND quarantined_at IS NULL
                """, code.name(), code == Code.ACKNOWLEDGED, code != Code.ACKNOWLEDGED && delayMillis == 0,
                delayMillis, claim.event().eventId(), claim.token()) == 1);
    }

    private <T> T transact(Supplier<T> operation) {
        try {
            return transactions.execute(status -> operation.get());
        } catch (DataAccessException | TransactionException failure) {
            throw new Conversations.Failure(Conversations.Error.UNAVAILABLE);
        }
    }
}
