package com.jarvis.identity.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Internal storage port. Mutations require the caller's transaction. */
interface IdentityStore {
    enum Action { ACCOUNT_PROVISIONED, ACCOUNT_ACTIVATED, ACCOUNT_DISABLED, ROLE_ASSIGNED }
    enum ActorKind { OPERATOR, ACCOUNT }

    record Audit(UUID eventId, ActorKind actorKind, UUID actorId, UUID subjectId,
                 Action action, Instant occurredAt, UUID requestId, String roleCode) {}

    Optional<IdentityAccount> find(UUID id);

    void lockAccounts(UUID actor, UUID target);

    AccessPolicy loadPolicy(String assignmentPermission);

    void insertPending(UUID id);

    void changeStatus(IdentityAccount previous, IdentityAccount.Status next);

    void insertRole(UUID accountId, String roleCode);

    void appendSuccess(Audit audit);
}
