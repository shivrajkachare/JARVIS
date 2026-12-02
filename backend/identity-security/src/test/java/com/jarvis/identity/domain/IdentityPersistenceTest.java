package com.jarvis.identity.domain;

import static com.jarvis.identity.domain.IdentityAccount.Status.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

/** In-memory transaction and conflict simulations. No JDBC or PostgreSQL behavior is inferred. */
class IdentityPersistenceTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID SUBJECT = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID REQUEST = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final String READ = "fixture.read";
    private static final String ASSIGN = "identity.role.assign";
    private static final String ACTIVATE = "identity.account.activate";
    private static final String DISABLE = "identity.account.disable";
    private static final Instant TIME = Instant.parse("2026-12-02T00:00:00Z");

    private final SimulatedStore store = new SimulatedStore();
    private final IdentityPersistence persistence = new IdentityPersistence(store, store,
            Clock.fixed(TIME, ZoneOffset.UTC));

    @Test
    void provisionsOnlyWithVerifiedOperatorAndRecordsCorrelatedAudit() {
        assertThrows(IllegalStateException.class, () -> persistence.provision(SUBJECT, Optional::empty, REQUEST));
        assertTrue(persistence.find(SUBJECT).isEmpty());
        assertNull(store.audit);

        var created = persistence.provision(SUBJECT, () -> Optional.of(ACTOR), REQUEST);
        assertEquals(PENDING, created.status());
        assertTrue(created.roleIds().isEmpty());
        assertEquals(IdentityStore.Action.ACCOUNT_PROVISIONED, store.audit.action());
        assertEquals(IdentityStore.ActorKind.OPERATOR, store.audit.actorKind());
        assertEquals(ACTOR, store.audit.actorId());
        assertEquals(SUBJECT, store.audit.subjectId());
        assertEquals(TIME, store.audit.occurredAt());
        assertEquals(REQUEST, store.audit.requestId());
        assertEquals(4, store.audit.eventId().version());

        var firstAudit = store.audit;
        assertThrows(DuplicateKeyException.class, () -> persistence.provision(SUBJECT, () -> Optional.of(ACTOR), REQUEST));
        assertSame(firstAudit, store.audit);
    }

    @Test
    void authorizesAgainstLockedCurrentStateAndAuditsLifecycle() {
        store.accounts.put(SUBJECT, IdentityAccount.pending(SUBJECT));
        assertEquals(ACTIVE, persistence.transition(ACTOR, SUBJECT, ACTIVE, null).status());
        assertEquals(IdentityStore.Action.ACCOUNT_ACTIVATED, store.audit.action());
        assertEquals(Set.of("reader"), persistence.assignRole(ACTOR, SUBJECT, "reader", REQUEST).roleIds());
        assertEquals("reader", store.audit.roleCode());
        assertEquals(IdentityStore.Action.ROLE_ASSIGNED, store.audit.action());
        var assigned = store.audit;
        assertThrows(IllegalStateException.class, () -> persistence.assignRole(ACTOR, SUBJECT, "reader", REQUEST));
        assertSame(assigned, store.audit);
        assertTrue(persistence.transition(ACTOR, SUBJECT, DISABLED, null).roleIds().isEmpty());
        assertEquals(IdentityStore.Action.ACCOUNT_DISABLED, store.audit.action());
        assertThrows(IllegalStateException.class, () -> persistence.transition(ACTOR, SUBJECT, ACTIVE, null));
    }

    @Test
    void rejectsRevokedActorEvenWhenTheCallerStillHasItsIdentifier() {
        store.accounts.put(SUBJECT, IdentityAccount.pending(SUBJECT).transitionTo(ACTIVE));
        store.accounts.compute(ACTOR, (id, account) -> account.transitionTo(DISABLED));
        assertThrows(IllegalStateException.class, () -> persistence.assignRole(ACTOR, SUBJECT, "reader", REQUEST));
        assertTrue(persistence.find(SUBJECT).orElseThrow().roleIds().isEmpty());
        assertNull(store.audit);
    }

    @Test
    void auditFailureEscapesAndSimulatedTransactionDiscardsMutation() {
        store.accounts.put(SUBJECT, IdentityAccount.pending(SUBJECT).transitionTo(ACTIVE));
        store.rejectAudit = true;
        assertThrows(DataAccessResourceFailureException.class,
                () -> persistence.assignRole(ACTOR, SUBJECT, "reader", REQUEST));
        assertTrue(persistence.find(SUBJECT).orElseThrow().roleIds().isEmpty());
        assertNull(store.audit);
    }

    @Test
    void rejectsInvalidInputBeforeOpeningTransaction() {
        assertThrows(IllegalArgumentException.class, () -> persistence.find(new UUID(0, 0)));
        assertThrows(IllegalArgumentException.class, () -> persistence.transition(ACTOR, SUBJECT, PENDING, null));
        assertThrows(IllegalArgumentException.class, () -> persistence.provision(null, Optional::empty, null));
        assertEquals(0, store.transactions);
    }

    private static final class SimulatedStore implements IdentityStore, TransactionOperations {
        private final Map<UUID, IdentityAccount> accounts = new HashMap<>(Map.of(
                ACTOR, IdentityAccount.restore(ACTOR, ACTIVE, Set.of("operator"))));
        private boolean inTransaction;
        private boolean locked;
        private boolean rejectAudit;
        private Audit audit;
        private int transactions;

        @Override
        public <T> T execute(TransactionCallback<T> callback) {
            ++transactions;
            var before = Map.copyOf(accounts);
            var priorAudit = audit;
            inTransaction = true;
            try {
                return callback.doInTransaction(new SimpleTransactionStatus());
            } catch (RuntimeException error) {
                accounts.clear();
                accounts.putAll(before);
                audit = priorAudit;
                throw error;
            } finally {
                locked = false;
                inTransaction = false;
            }
        }

        @Override
        public Optional<IdentityAccount> find(UUID id) {
            assertTrue(!inTransaction || locked);
            return Optional.ofNullable(accounts.get(id));
        }

        @Override
        public void lockAccounts(UUID actor, UUID target) {
            assertTrue(inTransaction);
            assertEquals(ACTOR, actor);
            assertEquals(SUBJECT, target);
            locked = true;
        }

        @Override
        public AccessPolicy loadPolicy(String assignmentPermission) {
            assertTrue(locked);
            return new AccessPolicy(Set.of(ASSIGN, ACTIVATE, DISABLE, READ),
                    Map.of("operator", Set.of(ASSIGN, ACTIVATE, DISABLE, READ), "reader", Set.of(READ)),
                    assignmentPermission);
        }

        @Override
        public void insertPending(UUID id) {
            assertTrue(inTransaction);
            if (accounts.putIfAbsent(id, IdentityAccount.pending(id)) != null) {
                throw new DuplicateKeyException("synthetic conflict");
            }
        }

        @Override
        public void changeStatus(IdentityAccount previous, IdentityAccount.Status next) {
            assertTrue(locked);
            accounts.put(previous.id(), previous.transitionTo(next));
        }

        @Override
        public void insertRole(UUID accountId, String roleCode) {
            assertTrue(locked);
            accounts.compute(accountId, (id, account) -> account.withRole(roleCode));
        }

        @Override
        public void appendSuccess(Audit event) {
            assertTrue(inTransaction);
            assertTrue(accounts.containsKey(event.subjectId()));
            if (rejectAudit) {
                throw new DataAccessResourceFailureException("synthetic audit failure");
            }
            audit = event;
        }
    }
}
