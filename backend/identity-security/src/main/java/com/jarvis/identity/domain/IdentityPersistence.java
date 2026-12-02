package com.jarvis.identity.domain;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/** Internal application boundary for Identity database operations. No runtime bean wires it yet. */
public final class IdentityPersistence {
    private static final String ASSIGN = "identity.role.assign";
    private static final String ACTIVATE = "identity.account.activate";
    private static final String DISABLE = "identity.account.disable";

    private final IdentityStore store;
    private final TransactionOperations transaction;
    private final Clock clock;

    /**
     * Requires a separately configured Identity-only DataSource.
     * Each mutation owns its commit boundary and must be invoked outside other transactions.
     */
    public static IdentityPersistence jdbc(DataSource source, Clock clock) {
        Objects.requireNonNull(source);
        var transaction = new TransactionTemplate(new JdbcTransactionManager(source));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setTimeout(5);
        return new IdentityPersistence(new JdbcIdentityStore(new JdbcTemplate(source)), transaction, clock);
    }

    IdentityPersistence(IdentityStore store, TransactionOperations transaction, Clock clock) {
        this.store = Objects.requireNonNull(store);
        this.transaction = Objects.requireNonNull(transaction);
        this.clock = Objects.requireNonNull(clock);
    }

    /** Internal lookup. An API caller must independently establish scope before using it. */
    public Optional<IdentityAccount> find(UUID id) {
        return store.find(IdentityAccount.requireId(id));
    }

    /**
     * Uses a trusted, current operator verifier. Its result must derive from verified context.
     * The production verifier and one-time bootstrap workflow are outside this boundary.
     */
    public IdentityAccount provision(UUID subject, Supplier<Optional<UUID>> verifiedOperator, UUID requestId) {
        IdentityAccount.requireId(subject);
        Objects.requireNonNull(verifiedOperator);
        return transaction.execute(status -> {
            UUID actor = verifiedOperator.get().orElseThrow(IdentityPersistence::denied);
            IdentityAccount account = AccountProvisioning.prepare(subject, AccountProvisioning.Authority.VERIFIED_OPERATOR);
            store.insertPending(account.id());
            audit(IdentityStore.ActorKind.OPERATOR, actor, subject, IdentityStore.Action.ACCOUNT_PROVISIONED,
                    requestId, null);
            return account;
        });
    }

    /**
     * Actor ID must come from independently authenticated, current request context.
     * The supplied UUID identifies the actor whose current policy is evaluated here.
     */
    public IdentityAccount transition(UUID actor, UUID subject, IdentityAccount.Status next, UUID requestId) {
        IdentityAccount.requireId(actor);
        IdentityAccount.requireId(subject);
        if (next != IdentityAccount.Status.ACTIVE && next != IdentityAccount.Status.DISABLED) {
            throw new IllegalArgumentException("Unsupported lifecycle operation");
        }
        boolean activating = next == IdentityAccount.Status.ACTIVE;
        return transaction.execute(status -> {
            store.lockAccounts(actor, subject);
            var currentActor = requireAccount(actor);
            var policy = store.loadPolicy(ASSIGN);
            if (!policy.permits(currentActor, activating ? ACTIVATE : DISABLE)) {
                throw denied();
            }
            var target = requireAccount(subject);
            var updated = target.transitionTo(next);
            store.changeStatus(target, updated.status());
            audit(IdentityStore.ActorKind.ACCOUNT, actor, subject,
                    activating ? IdentityStore.Action.ACCOUNT_ACTIVATED : IdentityStore.Action.ACCOUNT_DISABLED,
                    requestId, null);
            return updated;
        });
    }

    /** Requires the same independently verified actor context as lifecycle changes. */
    public IdentityAccount assignRole(UUID actor, UUID subject, String roleCode, UUID requestId) {
        IdentityAccount.requireId(actor);
        IdentityAccount.requireId(subject);
        return transaction.execute(status -> {
            store.lockAccounts(actor, subject);
            var currentActor = requireAccount(actor);
            var target = requireAccount(subject);
            var updated = store.loadPolicy(ASSIGN).assignRole(currentActor, target, roleCode);
            store.insertRole(subject, roleCode);
            audit(IdentityStore.ActorKind.ACCOUNT, actor, subject, IdentityStore.Action.ROLE_ASSIGNED,
                    requestId, roleCode);
            return updated;
        });
    }

    private IdentityAccount requireAccount(UUID id) {
        return store.find(id).orElseThrow(IdentityPersistence::denied);
    }

    private void audit(IdentityStore.ActorKind kind, UUID actor, UUID subject, IdentityStore.Action action,
                       UUID requestId, String roleCode) {
        store.appendSuccess(new IdentityStore.Audit(UUID.randomUUID(), kind, actor, subject, action,
                clock.instant(), requestId, roleCode));
    }

    private static IllegalStateException denied() {
        return new IllegalStateException("Identity operation is not permitted");
    }
}
