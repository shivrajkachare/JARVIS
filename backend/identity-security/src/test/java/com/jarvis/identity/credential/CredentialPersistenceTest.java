package com.jarvis.identity.credential;

import static com.jarvis.identity.domain.IdentityAccount.Status.*;
import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;

import com.jarvis.identity.domain.AccountProvisioning.Authority;
import com.jarvis.identity.domain.IdentityAccount.Status;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

/** Synthetic JDBC rows and transaction simulation. PostgreSQL locking and durability require live tests. */
class CredentialPersistenceTest {
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OPERATOR = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID REQUEST = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final String PASSWORD = "synthetic fixture password";
    private static final Instant TIME = Instant.parse("2026-12-02T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(TIME, ZoneOffset.UTC);

    private final PasswordHashing hashing = new PasswordHashing(PasswordHashing.Settings.BASELINE);
    private final SimulatedJdbc db = new SimulatedJdbc();
    private final JdbcCredentialStore store = new JdbcCredentialStore(db, db, hashing, CLOCK);

    @Test
    void mapsCredentialAndAuditsSuccessfulCompletion() {
        seedActive();
        var result = store.lookup(ACCOUNT).orElseThrow();
        assertEquals(ACTIVE, result.status());
        assertEquals(0, result.revision());
        assertTrue(hashing.matches(PASSWORD.toCharArray(), result.verifier()));
        assertTrue(store.complete(ACCOUNT, 0, Optional.empty(), REQUEST));
        assertEquals("AUTHENTICATION_SUCCEEDED", db.audit);
        assertEquals(REQUEST, db.request);
        assertEquals(List.of("account-lock", "credential-lock", "audit"), db.events);
        assertEquals(0, db.revision);
    }

    @Test
    void rejectsARevisionChangedOrAccountDisabledAfterVerification() {
        seedActive();
        var verified = store.lookup(ACCOUNT).orElseThrow();
        db.revision++;
        assertFalse(store.complete(ACCOUNT, verified.revision(), Optional.empty(), REQUEST));
        assertNull(db.audit);
        db.account = DISABLED;
        assertFalse(store.complete(ACCOUNT, db.revision, Optional.empty(), REQUEST));
        assertEquals(List.of("account-lock"), db.events);
        assertNull(db.audit);
    }

    @Test
    void replacementAndRequiredAuditRollBackTogetherAndRejectStaleReuse() {
        seedActive();
        var stronger = new PasswordHashing(new PasswordHashing.Settings(20_480, 3, 1));
        var replacement = Optional.of(stronger.enroll(PASSWORD.toCharArray()));
        String original = db.verifier;
        db.failAudit = true;
        var failure = assertThrows(IllegalStateException.class, () -> store.complete(ACCOUNT, 0, replacement, REQUEST));
        assertNull(failure.getCause());
        assertEquals(original, db.verifier);
        assertEquals(0, db.revision);
        assertNull(db.writtenAt);
        db.failAudit = false;
        assertTrue(store.complete(ACCOUNT, 0, replacement, REQUEST));
        assertEquals(1, db.revision);
        assertEquals(TIME.atOffset(ZoneOffset.UTC), db.writtenAt);
        assertFalse(store.complete(ACCOUNT, 0, replacement, REQUEST));
        assertFalse(store.complete(ACCOUNT, 1, Optional.of(original), REQUEST));
    }

    @Test
    void concurrentReplacementOfOneRevisionHasOneWinnerInSimulation() throws Exception {
        seedActive();
        var stronger = new PasswordHashing(new PasswordHashing.Settings(20_480, 3, 1));
        var replacement = Optional.of(stronger.enroll(PASSWORD.toCharArray()));
        assertEquals(1, runTogether(() -> store.complete(ACCOUNT, 0, replacement, REQUEST)));
        assertEquals(1, db.revision);
        assertEquals(1, db.auditWrites);
    }

    @Test
    void freshOperatorAndAuditAreRequiredForAtomicAccountAndCredentialCreation() {
        char[] denied = PASSWORD.toCharArray();
        assertThrows(IllegalStateException.class, () -> store.provision(ACCOUNT, denied, Optional::empty, false, REQUEST));
        assertArrayEquals(new char[denied.length], denied);
        assertTrue(db.events.isEmpty());
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(IllegalStateException.class, () -> store.provision(ACCOUNT, PASSWORD.toCharArray(),
                () -> attempts.getAndIncrement() == 0 ? Optional.of(OPERATOR) : Optional.empty(), false, REQUEST));
        assertNull(db.account);
        db.failAudit = true;
        assertThrows(IllegalStateException.class, () -> provision(false));
        assertNull(db.account);
        assertNull(db.verifier);
        db.failAudit = false;
        var pending = provision(false);
        assertEquals(PENDING, pending.status());
        assertTrue(pending.roleIds().isEmpty());
        assertEquals("ACCOUNT_PROVISIONED", db.audit);
        assertThrows(IllegalStateException.class, () -> provision(false));
        assertEquals(1, db.auditWrites);
    }

    @Test
    void duplicateCredentialPreventsProvisioningCommit() {
        db.duplicateCredential = true;
        assertThrows(IllegalStateException.class, () -> provision(false));
        assertNull(db.account);
        assertNull(db.audit);
    }

    @Test
    void bootstrapMarkerRollsBackWithAuditAndAllowsOnlyOneSyntheticWinner() throws Exception {
        db.failAudit = true;
        assertThrows(IllegalStateException.class, () -> provision(true));
        assertFalse(db.bootstrapUsed);
        assertNull(db.account);
        db.failAudit = false;
        // Distinct application boundaries with a shared transaction simulation.
        assertEquals(1, runTogether(() -> {
            var other = new JdbcCredentialStore(db, db, hashing, CLOCK);
            try {
                other.provision(ACCOUNT, PASSWORD.toCharArray(), () -> Optional.of(OPERATOR), true, REQUEST);
                return true;
            } catch (IllegalStateException denied) {
                return false;
            }
        }));
        assertTrue(db.bootstrapUsed);
        assertEquals(1, db.auditWrites);
        db.account = null;
        assertThrows(IllegalStateException.class, () -> provision(true));
    }

    @Test
    void replacementPolicyRequiresSubjectBoundProofAndAtomicSessionInvalidation() {
        var account = ControlledAccounts.provision(ACCOUNT, Authority.VERIFIED_OPERATOR).transitionTo(ACTIVE);
        var available = ControlledAccounts.SessionInvalidation.ATOMICALLY_AVAILABLE;
        var unavailable = ControlledAccounts.SessionInvalidation.UNAVAILABLE;
        var verified = ControlledAccounts.RecoveryProof.VERIFIED_FOR_SUBJECT;
        assertThrows(IllegalStateException.class, () -> ControlledAccounts.recovery(
                account, Authority.VERIFIED_OPERATOR, verified, OPERATOR));
        var plan = ControlledAccounts.recovery(account, Authority.VERIFIED_OPERATOR, verified, ACCOUNT);
        assertThrows(IllegalStateException.class,
                () -> ControlledAccounts.authorizeReplacement(account, null, plan, unavailable));
        assertThrows(IllegalStateException.class,
                () -> ControlledAccounts.authorizeReplacement(account, OPERATOR, null, available));
        assertEquals(ACCOUNT, ControlledAccounts.authorizeReplacement(account, ACCOUNT, null, available));
    }

    private com.jarvis.identity.domain.IdentityAccount provision(boolean bootstrap) {
        return store.provision(ACCOUNT, PASSWORD.toCharArray(), () -> Optional.of(OPERATOR), bootstrap, REQUEST);
    }

    private void seedActive() {
        db.account = ACTIVE;
        db.verifier = hashing.enroll(PASSWORD.toCharArray());
    }

    private static int runTogether(java.util.concurrent.Callable<Boolean> operation) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> work = () -> {
                barrier.await(5, TimeUnit.SECONDS);
                return operation.call();
            };
            var first = executor.submit(work);
            var second = executor.submit(work);
            return (first.get(5, TimeUnit.SECONDS) ? 1 : 0) + (second.get(5, TimeUnit.SECONDS) ? 1 : 0);
        }
    }

    private static final class SimulatedJdbc extends JdbcTemplate implements TransactionOperations {
        private Status account;
        private long revision;
        private String verifier;
        private OffsetDateTime writtenAt;
        private boolean bootstrapUsed;
        private boolean failAudit;
        private boolean duplicateCredential;
        private String audit;
        private UUID request;
        private int auditWrites;
        private final List<String> events = new ArrayList<>();

        @Override
        public synchronized <T> T execute(TransactionCallback<T> callback) {
            var snapshot = new Snapshot(account, revision, verifier, writtenAt, bootstrapUsed, audit, request, auditWrites);
            events.clear();
            try {
                var status = new SimpleTransactionStatus();
                T result = callback.doInTransaction(status);
                if (status.isRollbackOnly()) {
                    restore(snapshot);
                }
                return result;
            } catch (RuntimeException failure) {
                restore(snapshot);
                throw failure;
            }
        }

        private record Snapshot(Status account, long revision, String verifier, OffsetDateTime writtenAt,
                                boolean bootstrapUsed, String audit, UUID request, int auditWrites) {}

        private void restore(Snapshot snapshot) {
            account = snapshot.account();
            revision = snapshot.revision();
            verifier = snapshot.verifier();
            writtenAt = snapshot.writtenAt();
            bootstrapUsed = snapshot.bootstrapUsed();
            audit = snapshot.audit();
            request = snapshot.request();
            auditWrites = snapshot.auditWrites();
        }

        @Override
        public void execute(String sql) {
            assertEquals("SELECT identity.lock_account_creation()", sql);
            events.add("creation-lock");
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> type) {
            assertEquals(List.of("creation-lock"), events);
            assertTrue(sql.contains("identity.account_bootstrap"));
            return type.cast(account == null && !bootstrapUsed);
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
            assertArrayEquals(new Object[] {ACCOUNT}, args);
            if (sql.contains("FOR UPDATE")) {
                if (sql.contains("SELECT account_status")) {
                    events.add("account-lock");
                } else {
                    assertEquals(List.of("account-lock"), events);
                    events.add("credential-lock");
                }
            }
            if (account == null || (sql.contains("password_credential") && verifier == null)) {
                return List.of();
            }
            try (var rows = RowSetProvider.newFactory().createCachedRowSet()) {
                var metadata = new RowSetMetaDataImpl();
                metadata.setColumnCount(3);
                metadata.setColumnName(1, "account_status");
                metadata.setColumnName(2, "credential_revision");
                metadata.setColumnName(3, "password_verifier");
                metadata.setColumnType(1, Types.VARCHAR);
                metadata.setColumnType(2, Types.BIGINT);
                metadata.setColumnType(3, Types.VARCHAR);
                rows.setMetaData(metadata);
                rows.moveToInsertRow();
                rows.updateString(1, account.name());
                rows.updateLong(2, revision);
                rows.updateString(3, verifier);
                rows.insertRow();
                rows.moveToCurrentRow();
                assertTrue(rows.next());
                return List.of(mapper.mapRow(rows, 0));
            } catch (SQLException failure) {
                throw new AssertionError(failure);
            }
        }

        @Override
        public int update(String sql, Object... args) {
            if (sql.startsWith("UPDATE identity.password_credential")) {
                assertEquals(revision, args[3]);
                verifier = (String) args[0];
                writtenAt = (OffsetDateTime) args[1];
                revision++;
            } else if (sql.startsWith("INSERT INTO identity.account (")) {
                assertEquals(List.of("creation-lock"), events);
                if (account != null) {
                    throw new DuplicateKeyException("synthetic duplicate account");
                }
                account = PENDING;
            } else if (sql.startsWith("INSERT INTO identity.password_credential")) {
                if (duplicateCredential || verifier != null) {
                    throw new DuplicateKeyException("synthetic duplicate credential");
                }
                verifier = (String) args[1];
                writtenAt = (OffsetDateTime) args[2];
            } else if (sql.startsWith("INSERT INTO identity.account_bootstrap")) {
                bootstrapUsed = true;
            } else {
                assertTrue(sql.startsWith("INSERT INTO identity.security_audit"));
                events.add("audit");
                if (failAudit) {
                    throw new DataIntegrityViolationException("synthetic audit failure");
                }
                audit = (String) args[4];
                request = (UUID) args[6];
                auditWrites++;
            }
            return 1;
        }
    }
}
