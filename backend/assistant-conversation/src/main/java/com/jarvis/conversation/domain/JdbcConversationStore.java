package com.jarvis.conversation.domain;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.sql.ResultSet;
import java.sql.SQLException;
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

import com.jarvis.conversation.domain.Conversations.Conversation;
import com.jarvis.conversation.domain.Conversations.Message;
import com.jarvis.conversation.domain.Conversations.Replay;
import com.jarvis.conversation.domain.Conversations.Request;
import com.jarvis.conversation.domain.Conversations.Role;
import com.jarvis.conversation.domain.Conversations.Status;

/** Construct only with the Assistant-owned data source. Never registered as a runtime bean. */
final class JdbcConversationStore implements ConversationStore {
    private final JdbcOperations jdbc;
    private final TransactionOperations transactions;

    JdbcConversationStore(JdbcOperations jdbc, TransactionOperations transactions) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.transactions = Objects.requireNonNull(transactions);
    }

    static JdbcConversationStore using(DataSource source) {
        return new JdbcConversationStore(new JdbcTemplate(source), transactions(source));
    }

    static TransactionOperations transactions(DataSource source) {
        var tx = new TransactionTemplate(new JdbcTransactionManager(source));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setTimeout(5);
        return tx;
    }

    @Override
    public <T> T transact(Function<Work, T> operation) {
        try {
            return transactions.execute(status -> operation.apply(new JdbcWork()));
        } catch (DataAccessException | TransactionException failure) {
            // Driver diagnostics may include statement parameters and row details.
            throw unavailable();
        }
    }

    private final class JdbcWork implements Work {
        @Override
        public Conversation lockOwned(UUID owner, UUID id) {
            return only(jdbc.query("""
                    SELECT conversation_id, owner_id, source_scope_id, status, revision, last_position,
                           created_at, updated_at
                    FROM assistant.conversation
                    WHERE conversation_id = ? AND owner_id = ? FOR UPDATE
                    """, JdbcConversationStore::conversation, id, owner));
        }

        @Override
        public List<Conversation> listOwned(UUID owner, UUID after, int limit) {
            return jdbc.query("""
                    SELECT conversation_id, owner_id, source_scope_id, status, revision, last_position,
                           created_at, updated_at
                    FROM assistant.conversation
                    WHERE owner_id = ? AND status <> 'DELETED' AND conversation_id > ?
                    ORDER BY conversation_id LIMIT ?
                    """, JdbcConversationStore::conversation, owner, after == null ? new UUID(0, 0) : after, limit);
        }

        @Override
        public Replay reserve(Request request, Replay proposed) {
            int inserted = jdbc.update("""
                    INSERT INTO assistant.request_replay
                        (subject_id, caller, action, target_id, key_digest, fingerprint, result_id, position)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (subject_id, caller, action, target_id, key_digest) DO NOTHING
                    """, request.actor().subject(), request.actor().caller(), request.action().name(), request.target(),
                    request.keyDigest(), proposed.fingerprint(), proposed.result(), proposed.position());
            if (inserted == 1) {
                return null;
            }
            var replay = replay(request);
            if (inserted != 0 || replay == null) {
                throw unavailable();
            }
            return replay;
        }

        @Override
        public Replay replay(Request request) {
            return only(jdbc.query("""
                    SELECT fingerprint, result_id, position FROM assistant.request_replay
                    WHERE subject_id = ? AND caller = ? AND action = ? AND target_id = ? AND key_digest = ?
                    """, (row, index) -> new Replay(row.getString("fingerprint"), row.getObject("result_id", UUID.class),
                    row.getLong("position")), request.actor().subject(), request.actor().caller(),
                    request.action().name(), request.target(), request.keyDigest()));
        }

        @Override
        public void insert(Conversation conversation) {
            one(jdbc.update("""
                    INSERT INTO assistant.conversation
                        (conversation_id, owner_id, source_scope_id, status, revision, last_position, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, conversation.id(), conversation.owner(), conversation.sourceScope(), conversation.status().name(),
                    conversation.revision(), conversation.lastPosition(), conversation.createdAt().atOffset(ZoneOffset.UTC),
                    conversation.updatedAt().atOffset(ZoneOffset.UTC)));
        }

        @Override
        public void insert(Message message) {
            one(jdbc.update("""
                    INSERT INTO assistant.message (message_id, conversation_id, position, role, content, created_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, message.id(), message.conversation(), message.position(), message.role().name(), message.text(),
                    message.createdAt().atOffset(ZoneOffset.UTC)));
        }

        @Override
        public void update(Conversation conversation) {
            one(jdbc.update("""
                    UPDATE assistant.conversation SET status = ?, revision = ?, last_position = ?, updated_at = ?
                    WHERE conversation_id = ? AND owner_id = ? AND revision = ? AND status <> 'DELETED'
                    """, conversation.status().name(), conversation.revision(), conversation.lastPosition(),
                    conversation.updatedAt().atOffset(ZoneOffset.UTC), conversation.id(), conversation.owner(),
                    conversation.revision() - 1));
        }

        @Override
        public Message message(UUID conversation, long position) {
            return only(history(conversation, position - 1, position, 1));
        }

        @Override
        public List<Message> history(UUID conversation, long after, long through, int limit) {
            return jdbc.query("""
                    SELECT message_id, conversation_id, position, role, content, created_at
                    FROM assistant.message
                    WHERE conversation_id = ? AND position > ? AND position <= ?
                    ORDER BY position LIMIT ?
                    """, (row, index) -> new Message(row.getObject("message_id", UUID.class),
                    row.getObject("conversation_id", UUID.class), row.getLong("position"),
                    Role.valueOf(row.getString("role")), row.getString("content"),
                    row.getObject("created_at", OffsetDateTime.class).toInstant()), conversation, after, through, limit);
        }

        @Override
        public void purgeMessages(UUID conversation) {
            jdbc.update("DELETE FROM assistant.message WHERE conversation_id = ?", conversation);
        }

        @Override
        public void purgeMessageReplays(UUID conversation) {
            jdbc.update("""
                    DELETE FROM assistant.request_replay
                    WHERE target_id = ? AND action IN ('APPEND_USER', 'APPEND_ASSISTANT')
                    """, conversation);
        }

        @Override
        public void invalidate(ConversationInvalidation event) {
            one(jdbc.update("""
                    INSERT INTO assistant.conversation_outbox
                        (event_id, aggregate_id, source_revision, source_scope_id, correlation_id, occurred_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, event.eventId(), event.aggregateId(), event.sourceRevision(), event.sourceScopeId(),
                    event.correlationId(), event.occurredAt().atOffset(ZoneOffset.UTC)));
        }
    }

    private static Conversation conversation(ResultSet row, int index) throws SQLException {
        return new Conversation(row.getObject("conversation_id", UUID.class),
                row.getObject("owner_id", UUID.class), row.getObject("source_scope_id", UUID.class),
                Status.valueOf(row.getString("status")), row.getLong("revision"), row.getLong("last_position"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(),
                row.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    private static <T> T only(List<T> rows) {
        if (rows.size() > 1) {
            throw unavailable();
        }
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static void one(int rows) {
        if (rows != 1) {
            throw unavailable();
        }
    }

    private static Conversations.Failure unavailable() {
        return new Conversations.Failure(Conversations.Error.UNAVAILABLE);
    }
}
