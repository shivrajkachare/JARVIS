package com.jarvis.identity.credential;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import javax.sql.DataSource;

import com.jarvis.identity.domain.AccountProvisioning.Authority;
import com.jarvis.identity.domain.IdentityAccount;
import com.jarvis.identity.domain.IdentityAccount.Status;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicitly constructed with an Identity-only source. No live application wiring. */
final class JdbcCredentialStore implements PasswordAuthentication.Credentials {
    private final JdbcOperations jdbc;
    private final TransactionOperations transaction;
    private final PasswordHashing hashing;
    private final Clock clock;
    private final Semaphore enrollment = new Semaphore(1);

    static JdbcCredentialStore create(DataSource source, PasswordHashing hashing, Clock clock) {
        var transactions = new TransactionTemplate(new JdbcTransactionManager(source));
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setTimeout(5);
        return new JdbcCredentialStore(new JdbcTemplate(source), transactions, hashing, clock);
    }

    JdbcCredentialStore(JdbcOperations jdbc, TransactionOperations transaction, PasswordHashing hashing, Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.transaction = Objects.requireNonNull(transaction);
        this.hashing = Objects.requireNonNull(hashing);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public Optional<PasswordAuthentication.Credential> lookup(UUID accountId) {
        return withoutDatabaseDetails(() -> jdbc.query("""
                SELECT a.account_status, c.credential_revision, c.password_verifier
                FROM identity.account a JOIN identity.password_credential c USING (account_id)
                WHERE a.account_id = ?
                """, (row, index) -> new PasswordAuthentication.Credential(
                Status.valueOf(row.getString("account_status")), row.getLong("credential_revision"),
                row.getString("password_verifier")), accountId).stream().findFirst());
    }

    @Override
    public boolean complete(UUID accountId, long revision, Optional<String> replacement, UUID requestId) {
        Objects.requireNonNull(accountId);
        Objects.requireNonNull(replacement);
        if (revision < 0) {
            return false;
        }
        return withoutDatabaseDetails(() -> transaction.execute(status -> {
            var accountStatus = jdbc.query("""
                    SELECT account_status FROM identity.account WHERE account_id = ? FOR UPDATE
                    """, (row, index) -> Status.valueOf(row.getString("account_status")), accountId)
                    .stream().findFirst().orElse(null);
            if (accountStatus != Status.ACTIVE) {
                return false;
            }
            var current = jdbc.query("""
                    SELECT credential_revision, password_verifier
                    FROM identity.password_credential WHERE account_id = ? FOR UPDATE
                    """, (row, index) -> new PasswordAuthentication.Credential(
                    accountStatus, row.getLong("credential_revision"), row.getString("password_verifier")), accountId)
                    .stream().findFirst().orElse(null);
            if (current == null || current.revision() != revision || !hashing.supports(current.verifier())) {
                return false;
            }
            OffsetDateTime now = now();
            if (replacement.isPresent()) {
                String verifier = replacement.orElseThrow();
                if (!PasswordHashing.isUpgrade(current.verifier(), verifier) || revision == Long.MAX_VALUE) {
                    return false;
                }
                if (jdbc.update("""
                        UPDATE identity.password_credential
                        SET password_verifier = ?, credential_revision = credential_revision + 1, updated_at = ?
                        WHERE account_id = ? AND credential_revision = ?
                        """, verifier, now, accountId, revision) != 1) {
                    status.setRollbackOnly();
                    return false;
                }
            }
            appendAudit(accountId, "ACCOUNT", accountId, "AUTHENTICATION_SUCCEEDED", requestId, now);
            return true;
        }));
    }

    /**
     * The verifier is an internal authority check, independent of request values. It must
     * return the same verified operator before hashing and again in the write transaction.
     * This method takes ownership of the password and is never wired to a public route.
     */
    IdentityAccount provision(UUID accountId, char[] password, Supplier<Optional<UUID>> verifyOperator,
                              boolean bootstrap, UUID requestId) {
        try {
            UUID operator = requireOperator(verifyOperator);
            var pending = ControlledAccounts.provision(accountId, Authority.VERIFIED_OPERATOR);
            if (!enrollment.tryAcquire()) {
                throw new IllegalStateException("Controlled provisioning is unavailable");
            }
            String verifier;
            try {
                verifier = hashing.enroll(password);
            } finally {
                enrollment.release();
            }
            return withoutDatabaseDetails(() -> transaction.execute(status -> {
                jdbc.execute("SELECT identity.lock_account_creation()");
                if (!operator.equals(requireOperator(verifyOperator))) {
                    throw new IllegalStateException("Controlled provisioning is unavailable");
                }
                if (bootstrap) {
                    boolean unused = Boolean.TRUE.equals(jdbc.queryForObject("""
                            SELECT NOT EXISTS (SELECT 1 FROM identity.account)
                               AND NOT EXISTS (SELECT 1 FROM identity.account_bootstrap)
                            """, Boolean.class));
                    ControlledAccounts.bootstrap(accountId, Authority.VERIFIED_OPERATOR, unused
                            ? ControlledAccounts.BootstrapState.EMPTY_AND_UNUSED
                            : ControlledAccounts.BootstrapState.UNAVAILABLE_OR_USED);
                }
                OffsetDateTime now = now();
                requireOne(jdbc.update("""
                        INSERT INTO identity.account (account_id, account_status) VALUES (?, 'PENDING')
                        """, accountId));
                requireOne(jdbc.update("""
                        INSERT INTO identity.password_credential (account_id, password_verifier, updated_at)
                        VALUES (?, ?, ?)
                        """, accountId, verifier, now));
                if (bootstrap) {
                    requireOne(jdbc.update("""
                            INSERT INTO identity.account_bootstrap (singleton, initial_account_id, consumed_at)
                            VALUES (true, ?, ?)
                            """, accountId, now));
                }
                appendAudit(operator, "OPERATOR", accountId, "ACCOUNT_PROVISIONED", requestId, now);
                return pending;
            }));
        } finally {
            PasswordHashing.clear(password);
        }
    }

    private void appendAudit(UUID actor, String kind, UUID account, String action, UUID request, OffsetDateTime time) {
        requireOne(jdbc.update("""
                INSERT INTO identity.security_audit (event_id, actor_id, actor_kind, subject_id, action, outcome,
                                                     occurred_at, request_id)
                VALUES (?, ?, ?, ?, ?, 'SUCCESS', ?, ?)
                """, UUID.randomUUID(), actor, kind, account, action, time, request));
    }

    private OffsetDateTime now() {
        return clock.instant().atOffset(ZoneOffset.UTC);
    }

    private static UUID requireOperator(Supplier<Optional<UUID>> verifier) {
        return Objects.requireNonNull(verifier).get()
                .orElseThrow(() -> new IllegalStateException("Controlled provisioning is unavailable"));
    }

    private static void requireOne(int count) {
        if (count != 1) {
            throw new IllegalStateException("Credential persistence write did not affect exactly one row");
        }
    }

    private static <T> T withoutDatabaseDetails(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (DataAccessException | TransactionException failure) {
            // PostgreSQL diagnostics can include verifier-bearing rows. Do not attach the SQL exception.
            throw new IllegalStateException("Credential persistence is unavailable");
        }
    }
}
