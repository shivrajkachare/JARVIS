package com.jarvis.identity.domain;

import static com.jarvis.identity.domain.IdentityAccount.Status.*;
import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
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
    private static final UUID REJECT_AUDIT = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static IdentityPersistence identity;
    private static JdbcTemplate observer;
    private static JdbcTemplate app;
    private static GuardedSource runtime;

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
        runtime = new GuardedSource(APP, requiredEnv("JARVIS_IDENTITY_TEST_APP_PASSWORD"), runId, ca);
        var auditReader = new GuardedSource(OBSERVER, requiredEnv("JARVIS_IDENTITY_TEST_OBSERVER_PASSWORD"), runId, ca);
        identity = IdentityPersistence.jdbc(runtime, Clock.systemUTC());
        app = new JdbcTemplate(runtime);
        observer = new JdbcTemplate(auditReader);
    }

    @Test
    @EnabledIfSystemProperty(named = "jarvis.identity.acceptance.outage", matches = "true")
    @Timeout(8)
    void outageConnectionFailsWithinDeadline() {
        var unavailable = assertThrows(SQLException.class, () -> {
            try (var connection = runtime.getConnection()) {
                fail("The stopped disposable cluster accepted a connection");
            }
        });
        assertConnectionRefused(unavailable);
    }

    @BeforeEach
    void verifySelectedMode(TestInfo test) {
        boolean outage = "true".equals(System.getProperty("jarvis.identity.acceptance.outage"));
        assertEquals(outage,
                test.getTestMethod().orElseThrow().getName().equals("outageConnectionFailsWithinDeadline"),
                "The outage mode must select only the outage method");
    }

    static void assertConnectionRefused(SQLException unavailable) {
        assertEquals("08001", unavailable.getSQLState(), "Outage connection SQLSTATE");
        assertTrue(unavailable.getCause() instanceof ConnectException, "Expected TCP connection refusal");
    }

    @Test
    void connectionInterruptionRollsBackStateAndRequiredAudit() {
        reconcileCommit(false);
    }

    @Test
    void lostCommitAcknowledgementReconcilesWithoutRetry() {
        reconcileCommit(true);
    }

    private static void reconcileCommit(boolean commitFirst) {
        var subject = UUID.randomUUID();
        var request = UUID.randomUUID();
        var tag = "identity-v1-" + request;
        var attempts = new AtomicInteger();
        var commitAttempts = new AtomicInteger();
        var faultReached = new AtomicBoolean();
        var interruptedSource = new AbstractDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                attempts.incrementAndGet();
                var connection = runtime.getConnection();
                int backendPid;
                try (var statement = connection.prepareStatement(
                        "SELECT pg_backend_pid(), set_config('application_name', ?, false)")) {
                    statement.setString(1, tag);
                    try (var row = statement.executeQuery()) {
                        assertTrue(row.next());
                        backendPid = row.getInt(1);
                    }
                } catch (SQLException | RuntimeException | Error failure) {
                    try { connection.close(); } catch (SQLException close) { failure.addSuppressed(close); }
                    throw failure;
                }
                return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                        new Class<?>[] { Connection.class }, (proxy, method, args) -> {
                            if (method.getName().equals("commit")) {
                                commitAttempts.incrementAndGet();
                                if (commitFirst) {
                                    connection.commit();
                                    faultReached.set(true);
                                } else {
                                    assertEquals(1, app.queryForObject("""
                                            SELECT count(*) FROM pg_catalog.pg_stat_activity
                                            WHERE pid = ? AND datname = current_database()
                                              AND usename = current_user AND application_name = ?
                                              AND state = 'idle in transaction'
                                            """, Integer.class, backendPid, tag));
                                    connection.close();
                                    assertTrue(connection.isClosed(), "Pre-commit pgJDBC connection is closed");
                                    faultReached.set(true);
                                    connection.commit();
                                    fail("A physically closed connection accepted commit");
                                }
                                throw new SQLException("Synthetic lost transaction acknowledgement", "08007");
                            }
                            try {
                                return method.invoke(connection, args);
                            } catch (InvocationTargetException failure) {
                                throw failure.getCause();
                            }
                        });
            }

            @Override
            public Connection getConnection(String username, String password) throws SQLException {
                throw new SQLException("Credential override is disabled for isolated acceptance");
            }
        };
        var fixture = IdentityPersistence.jdbc(interruptedSource, Clock.systemUTC());
        var failure = assertThrows(DataAccessResourceFailureException.class,
                () -> fixture.provision(subject, () -> Optional.of(ACTOR), request));
        assertEquals(1, attempts.get(), "Commit-boundary operation connection attempts");
        assertEquals(1, commitAttempts.get(), "Commit-boundary operation commit attempts");
        assertTrue(faultReached.get(), "The selected commit-boundary fault was injected");
        var expectedSqlState = commitFirst ? "08007" : "08003";
        var actualSqlState = assertInstanceOf(SQLException.class, failure.getCause()).getSQLState();
        var status = identity.find(subject).map(IdentityAccount::status);
        int requestAudits = observer.queryForObject("""
                SELECT count(*) FROM identity.security_audit
                WHERE request_id = ? AND subject_id = ? AND action = 'ACCOUNT_PROVISIONED' AND outcome = 'SUCCESS'
                """, Integer.class, request, subject);
        int expectedCount = commitFirst ? 1 : 0;
        long allAudits = auditCount(subject);
        System.out.printf("IDENTITY_COMMIT_CHECK mode=%s expected_state=%s actual_state=%s expected_rows=%d account_present=%d request_audits=%d total_audits=%d%n",
                commitFirst ? "after" : "before", expectedSqlState, actualSqlState, expectedCount,
                status.isPresent() ? 1 : 0, requestAudits, allAudits);
        assertEquals(expectedSqlState, actualSqlState, "Commit-boundary SQLSTATE");
        assertEquals(commitFirst ? Optional.of(PENDING) : Optional.empty(), status);
        assertEquals(expectedCount, requestAudits);
        assertEquals(expectedCount, allAudits);
        System.out.printf("IDENTITY_RECONCILIATION request=%s outcome=%s%n",
                request, commitFirst ? "committed" : "rolled-back");
    }

    @Test
    void actorDisableSerializesWithGrantAndLaterGrantIsDenied() throws Exception {
        for (boolean grantFirst : new boolean[] {true, false}) {
            var unprivileged = activeSubject();
            var escalation = assertThrowsExactly(IllegalStateException.class,
                    () -> identity.assignRole(ACTOR, unprivileged, "operator", UUID.randomUUID()));
            assertEquals("Role assignment is not permitted", escalation.getMessage());
            assertEquals(2, auditCount(unprivileged));
            var actor = UUID.fromString(grantFirst ? "00000000-0000-4000-8000-000000000002"
                    : "00000000-0000-4000-8000-000000000003");
            assertEquals(ACTIVE, identity.find(actor).orElseThrow().status());
            assertTrue(identity.find(actor).orElseThrow().roleIds().contains("operator"));
            exerciseDisableOrdering(grantFirst, actor, activeSubject(), actor);
            var later = activeSubject();
            assertDeniedGrant(identity, actor, later, UUID.randomUUID(), "Role assignment is not permitted");
            assertEquals(2, auditCount(later));
            System.out.printf("IDENTITY_ACTOR_DISABLE_RACE winner=%s%n", grantFirst ? "grant" : "disable");
        }
    }

    private static void exerciseDisableOrdering(boolean grantFirst, UUID actor, UUID subject, UUID disabled)
            throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var holderPid = new AtomicInteger();
        var waiterPid = new AtomicInteger();
        var connected = new CountDownLatch(1);
        var grantRequest = UUID.randomUUID();
        var disableRequest = UUID.randomUUID();
        var first = IdentityPersistence.jdbc(orderedSource(holderPid, null, locked, release), Clock.systemUTC());
        var second = IdentityPersistence.jdbc(orderedSource(waiterPid, connected, null, null), Clock.systemUTC());
        var workers = Executors.newFixedThreadPool(2);
        try {
            var holder = workers.submit(() -> {
                if (grantFirst) first.assignRole(actor, subject, "reader", grantRequest);
                else first.transition(ACTOR, disabled, DISABLED, disableRequest);
            });
            assertTrue(locked.await(5, TimeUnit.SECONDS), "First operation reached commit holding row locks");
            var waiter = workers.submit(() -> {
                if (grantFirst) second.transition(ACTOR, disabled, DISABLED, disableRequest);
                else assertDeniedGrant(second, actor, subject, grantRequest, disabled.equals(actor)
                        ? "Role assignment is not permitted" : "Role assignment requires an active account and a new role");
            });
            assertTrue(connected.await(3, TimeUnit.SECONDS), "Second operation opened a verified session");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            boolean blocked;
            do {
                blocked = Boolean.TRUE.equals(app.queryForObject(
                        "SELECT ? = ANY(pg_catalog.pg_blocking_pids(?))", Boolean.class,
                        holderPid.get(), waiterPid.get()));
                if (!blocked && !waiter.isDone()) TimeUnit.MILLISECONDS.sleep(20);
            } while (!blocked && !waiter.isDone() && System.nanoTime() < deadline);
            assertTrue(blocked, "PostgreSQL observed the second operation waiting on the first");
            release.countDown();
            holder.get(8, TimeUnit.SECONDS);
            waiter.get(8, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS), "Race workers terminated");
        }
        assertEquals(DISABLED, identity.find(disabled).orElseThrow().status());
        assertTrue(identity.find(disabled).orElseThrow().roleIds().isEmpty());
        assertEquals(grantFirst && !disabled.equals(subject),
                identity.find(subject).orElseThrow().roleIds().contains("reader"));
        assertEquals(grantFirst ? 1 : 0, auditCount(subject, grantRequest));
        assertEquals(1, auditCount(disabled, disableRequest));
        assertEquals(2 + (grantFirst ? 1 : 0) + (disabled.equals(subject) ? 1 : 0), auditCount(subject));
    }

    private static AbstractDataSource orderedSource(AtomicInteger pid, CountDownLatch connected,
                                                     CountDownLatch locked, CountDownLatch release) {
        return new AbstractDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                var connection = runtime.getConnection();
                try (var statement = connection.createStatement();
                     var row = statement.executeQuery("SELECT pg_backend_pid()")) {
                    assertTrue(row.next());
                    pid.set(row.getInt(1));
                } catch (SQLException | RuntimeException | Error failure) {
                    try { connection.close(); } catch (SQLException close) { failure.addSuppressed(close); }
                    throw failure;
                }
                if (connected != null) connected.countDown();
                if (locked == null) return connection;
                return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                        new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                            if (method.getName().equals("commit")) {
                                locked.countDown();
                                try {
                                    if (!release.await(7, TimeUnit.SECONDS)) {
                                        throw new SQLException("Race release deadline exceeded");
                                    }
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                    throw new SQLException("Race fixture interrupted", interrupted);
                                }
                            }
                            try {
                                return method.invoke(connection, args);
                            } catch (InvocationTargetException failure) {
                                throw failure.getCause();
                            }
                        });
            }

            @Override
            public Connection getConnection(String username, String password) throws SQLException {
                throw new SQLException("Credential override is disabled for isolated acceptance");
            }
        };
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
        Callable<Boolean> create = () -> {
            try {
                provision(subject, UUID.randomUUID());
                return true;
            } catch (DuplicateKeyException conflict) {
                assertEquals("23505", assertInstanceOf(SQLException.class, conflict.getCause()).getSQLState());
                return false;
            }
        };
        assertEquals(1, race(create, create));
        assertEquals(PENDING, identity.find(subject).orElseThrow().status());
        assertEquals(1, auditCount(subject));
        identity.transition(ACTOR, subject, ACTIVE, UUID.randomUUID());
        Callable<Boolean> assign = () -> tryGrant(ACTOR, subject);
        assertEquals(1, race(assign, assign));
        assertEquals(ACTIVE, identity.find(subject).orElseThrow().status());
        assertEquals(Set.of("reader"), identity.find(subject).orElseThrow().roleIds());
        assertEquals(3, auditCount(subject));
    }

    @Test
    void disablingTargetSerializesWithGrantAndDisabledActorLosesAuthority() throws Exception {
        for (boolean grantFirst : new boolean[] {true, false}) {
            var subject = activeSubject();
            exerciseDisableOrdering(grantFirst, ACTOR, subject, subject);
        }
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
        assertTrue(hasSqlState(failure, expected), "Expected SQLSTATE " + expected);
    }

    private static boolean hasSqlState(Throwable failure, String expected) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && expected.equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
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
            assertEquals("Role assignment requires an active account and a new role", denied.getMessage());
            return false;
        }
    }

    private static void assertDeniedGrant(IdentityPersistence service, UUID actor, UUID subject, UUID request,
                                         String reason) {
        var denied = assertThrowsExactly(IllegalStateException.class,
                () -> service.assignRole(actor, subject, "reader", request));
        assertEquals(reason, denied.getMessage());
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
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS), "Race workers terminated");
        }
    }

    private static long auditCount(UUID subject, UUID request) {
        return observer.queryForObject(
                "SELECT count(*) FROM identity.security_audit WHERE subject_id = ? AND request_id = ?",
                Long.class, subject, request);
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
