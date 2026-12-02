package com.jarvis.identity.oauth;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicitly constructed, unbound Identity-owned JDBC boundary. */
record OAuthDatabase(JdbcOperations jdbc, TransactionOperations transactions) {
    static OAuthDatabase create(DataSource source) {
        var template = new TransactionTemplate(new JdbcTransactionManager(source));
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.setTimeout(5);
        return new OAuthDatabase(new JdbcTemplate(source), template);
    }

    <T> T execute(Supplier<T> operation) {
        try {
            return transactions.execute(status -> operation.get());
        } catch (DataAccessException | TransactionException failure) {
            // The driver may include bound values or server-side row details.
            throw new IllegalStateException("Identity transaction unavailable or outcome uncertain");
        }
    }

    Long lockRevision(UUID subject) {
        var accounts = jdbc.query("SELECT account_status FROM identity.account WHERE account_id = ? FOR UPDATE",
                (row, index) -> row.getString(1), subject);
        if (accounts.isEmpty() || !"ACTIVE".equals(accounts.getFirst())) {
            return null;
        }
        return lockCredential(subject);
    }

    Long lockCredential(UUID subject) {
        return jdbc.query("SELECT credential_revision FROM identity.password_credential WHERE account_id = ? FOR UPDATE",
                (row, index) -> row.getLong(1), subject).stream().findFirst().orElse(null);
    }

    boolean permits(UUID subject, Set<String> permissions) {
        return jdbc.queryForList("""
                SELECT DISTINCT rp.permission_code
                FROM identity.account_role ar JOIN identity.role_permission rp USING (role_code)
                WHERE ar.account_id = ?
                """, String.class, subject).containsAll(permissions);
    }

    void audit(String action, UUID subject, String client, UUID entity, Instant now) {
        requireOne(jdbc.update("""
                INSERT INTO identity.oauth_audit (event_id, account_id, client_id, entity_id, action, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), subject, client, entity, action, timestamp(now)));
    }

    static OffsetDateTime timestamp(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }

    static void requireOne(int count) {
        if (count != 1) {
            throw new IllegalStateException("Identity state write did not affect exactly one row");
        }
    }
}
