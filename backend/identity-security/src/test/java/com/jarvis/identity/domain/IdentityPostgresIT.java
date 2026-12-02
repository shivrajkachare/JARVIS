package com.jarvis.identity.domain;

import static com.jarvis.identity.domain.IdentityAccount.Status.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;

/** Explicit live test selection only. A verified disposable cluster is mandatory. */
@Timeout(45)
class IdentityPostgresIT {
    private static final String HOST = "127.0.0.1";
    private static final String DATABASE = "jarvis_identity_acceptance";
    private static final String URL = "jdbc:postgresql://" + HOST + ":15432/" + DATABASE;
    private static final String APP = "identity_accept_app";
    private static final String OBSERVER = "identity_accept_observer";
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID REVOKED_ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID REJECT_AUDIT = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static IdentityPersistence identity;
    private static JdbcTemplate observer;
    private static JdbcTemplate app;

    @BeforeAll
    static void requireIsolatedTarget() throws Exception {
        assertEquals("true", System.getProperty("jarvis.identity.acceptance"),
                "The isolated PostgreSQL suite requires explicit opt-in");
        Path root = Path.of("target", "identity-postgres-acceptance").toAbsolutePath();
        Path marker = root.resolve("run-id.txt");
        Path ca = root.resolve("ca.crt");
        assertTrue(Files.isRegularFile(marker) && Files.isRegularFile(ca),
                "The approved disposable cluster marker and CA are required");
        UUID runId = UUID.fromString(Files.readString(marker).strip());
        var runtime = new GuardedSource(APP, requiredEnv("JARVIS_IDENTITY_TEST_APP_PASSWORD"), runId, ca);
        var auditReader = new GuardedSource(OBSERVER, requiredEnv("JARVIS_IDENTITY_TEST_OBSERVER_PASSWORD"), runId, ca);
        identity = IdentityPersistence.jdbc(runtime, Clock.systemUTC());
        app = new JdbcTemplate(runtime);
        observer = new JdbcTemplate(auditReader);
    }

    @Test
    void jdbcLifecycleHasExactlyOneAuditPerAcceptedChange() {
        var subject = UUID.randomUUID();
        assertEquals(PENDING, provision(subject, UUID.randomUUID()).status());
        assertEquals(ACTIVE, identity.transition(ACTOR, subject, ACTIVE, UUID.randomUUID()).status());
        assertEquals(1, identity.assignRole(ACTOR, subject, "reader", UUID.randomUUID()).roleIds().size());
        assertEquals(DISABLED, identity.transition(ACTOR, subject, DISABLED, UUID.randomUUID()).status());
        assertTrue(identity.find(subject).orElseThrow().roleIds().isEmpty());
        assertEquals(4, auditCount(subject));
    }

    @Test
    void duplicateProvisionAndGrantHaveAUniqueWinner() throws Exception {
        var subject = UUID.randomUUID();
        assertEquals(1, race(() -> {
            try {
                provision(subject, UUID.randomUUID());
                return true;
            } catch (DuplicateKeyException conflict) {
                return false;
            }
        }, () -> {
            try {
                provision(subject, UUID.randomUUID());
                return true;
            } catch (DuplicateKeyException conflict) {
                return false;
            }
        }));
        identity.transition(ACTOR, subject, ACTIVE, UUID.randomUUID());
        Callable<Boolean> assign = () -> tryGrant(ACTOR, subject);
        assertEquals(1, race(assign, assign));
        assertEquals(3, auditCount(subject));
    }

    @Test
    void disablingTargetSerializesWithGrantAndDisabledActorLosesAuthority() throws Exception {
        var subject = activeSubject();
        int accepted = race(() -> tryGrant(ACTOR, subject), () -> {
            identity.transition(ACTOR, subject, DISABLED, UUID.randomUUID());
            return true;
        });
        assertEquals(DISABLED, identity.find(subject).orElseThrow().status());
        assertTrue(identity.find(subject).orElseThrow().roleIds().isEmpty());
        assertEquals(2 + accepted, auditCount(subject));

        identity.transition(ACTOR, REVOKED_ACTOR, DISABLED, UUID.randomUUID());
        var other = activeSubject();
        assertThrows(IllegalStateException.class, () ->
                identity.assignRole(REVOKED_ACTOR, other, "reader", UUID.randomUUID()));
        assertEquals(2, auditCount(other));
    }

    @Test
    void auditRejectionRollsBackProvisionActivationGrantAndDisable() {
        var subject = UUID.randomUUID();
        assertAuditFailure(() -> provision(subject, REJECT_AUDIT));
        assertTrue(identity.find(subject).isEmpty());
        assertEquals(0, auditCount(subject));

        provision(subject, UUID.randomUUID());
        assertAuditFailure(() -> identity.transition(ACTOR, subject, ACTIVE, REJECT_AUDIT));
        assertEquals(PENDING, identity.find(subject).orElseThrow().status());
        assertEquals(1, auditCount(subject));

        identity.transition(ACTOR, subject, ACTIVE, UUID.randomUUID());
        assertAuditFailure(() -> identity.assignRole(ACTOR, subject, "reader", REJECT_AUDIT));
        assertTrue(identity.find(subject).orElseThrow().roleIds().isEmpty());
        assertEquals(2, auditCount(subject));

        identity.assignRole(ACTOR, subject, "reader", UUID.randomUUID());
        assertAuditFailure(() -> identity.transition(ACTOR, subject, DISABLED, REJECT_AUDIT));
        assertEquals(ACTIVE, identity.find(subject).orElseThrow().status());
        assertTrue(identity.find(subject).orElseThrow().roleIds().contains("reader"));
        assertEquals(3, auditCount(subject));
    }

    @Test
    void runtimeCannotReadAuditOrWriteCatalogAndConstraintsRejectInvalidRows() {
        assertState("42501", () -> app.queryForObject("SELECT count(*) FROM identity.security_audit", Long.class));
        assertState("42501", () -> app.update("INSERT INTO identity.role_definition (role_code) VALUES (?)", "extra"));
        assertState("23514", () -> app.update(
                "INSERT INTO identity.account (account_id, account_status) VALUES (?, 'PENDING')", new UUID(0, 0)));
        var subject = UUID.randomUUID();
        provision(subject, UUID.randomUUID());
        assertState("23503", () -> app.update(
                "INSERT INTO identity.account_role (account_id, role_code) VALUES (?, ?)", subject, "reader"));
    }

    private static void assertAuditFailure(Runnable action) {
        assertState("P0001", action);
    }

    private static void assertState(String expected, Runnable action) {
        var failure = assertThrows(DataAccessException.class, action::run);
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && expected.equals(sql.getSQLState())) {
                return;
            }
        }
        fail("Expected SQLSTATE " + expected);
    }

    private static IdentityAccount provision(UUID subject, UUID request) {
        return identity.provision(subject, () -> Optional.of(ACTOR), request);
    }

    private static UUID activeSubject() {
        var subject = UUID.randomUUID();
        provision(subject, UUID.randomUUID());
        identity.transition(ACTOR, subject, ACTIVE, UUID.randomUUID());
        return subject;
    }

    private static boolean tryGrant(UUID actor, UUID subject) {
        try {
            identity.assignRole(actor, subject, "reader", UUID.randomUUID());
            return true;
        } catch (IllegalStateException denied) {
            return false;
        }
    }

    private static int race(Callable<Boolean> first, Callable<Boolean> second) throws Exception {
        var workers = Executors.newFixedThreadPool(2);
        var start = new CyclicBarrier(2);
        try {
            var a = workers.submit(() -> { start.await(5, TimeUnit.SECONDS); return first.call(); });
            var b = workers.submit(() -> { start.await(5, TimeUnit.SECONDS); return second.call(); });
            return (a.get(15, TimeUnit.SECONDS) ? 1 : 0) + (b.get(15, TimeUnit.SECONDS) ? 1 : 0);
        } finally {
            workers.shutdownNow();
        }
    }

    private static long auditCount(UUID subject) {
        return observer.queryForObject("SELECT count(*) FROM identity.security_audit WHERE subject_id = ?",
                Long.class, subject);
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        assertTrue(value != null && !value.isBlank(), "Missing isolated credential input " + name);
        return value;
    }

    private static final class GuardedSource extends AbstractDataSource {
        private final String role;
        private final UUID runId;
        private final Properties settings = new Properties();

        GuardedSource(String role, String password, UUID runId, Path ca) {
            this.role = role;
            this.runId = runId;
            settings.setProperty("user", role);
            settings.setProperty("password", password);
            settings.setProperty("sslmode", "verify-full");
            settings.setProperty("sslrootcert", ca.toString());
            settings.setProperty("sslcert", "");
            settings.setProperty("gssEncMode", "disable");
            settings.setProperty("requireAuth", "scram-sha-256");
            settings.setProperty("channelBinding", "require");
            settings.setProperty("connectTimeout", "3");
            settings.setProperty("socketTimeout", "8");
            settings.setProperty("ApplicationName", "jarvis-identity-acceptance");
        }

        @Override
        public Connection getConnection() throws SQLException {
            Connection connection = DriverManager.getConnection(URL, settings);
            boolean verified = false;
            try (var statement = connection.prepareStatement("""
                    SELECT current_database() = ?
                        AND current_user::text = ?
                        AND host(inet_server_addr()) = '127.0.0.1'
                        AND inet_server_port() = 15432
                        AND current_setting('jarvis.acceptance_id', true) = ?
                        AND EXISTS (SELECT 1 FROM pg_catalog.pg_stat_ssl WHERE pid = pg_backend_pid() AND ssl)
                    """)) {
                statement.setString(1, DATABASE);
                statement.setString(2, role);
                statement.setString(3, runId.toString());
                try (var result = statement.executeQuery()) {
                    if (!result.next() || !result.getBoolean(1)) {
                        throw new SQLException("The connection is not the verified disposable target");
                    }
                }
                verified = true;
                return connection;
            } finally {
                if (!verified) {
                    connection.close();
                }
            }
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            throw new SQLException("Credential override is disabled for isolated acceptance");
        }
    }
}
