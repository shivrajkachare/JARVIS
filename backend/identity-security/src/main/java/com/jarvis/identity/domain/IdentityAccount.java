package com.jarvis.identity.domain;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Identity state without credentials, sessions or application-specific approvals. */
public final class IdentityAccount {
    public enum Status { PENDING, ACTIVE, DISABLED }

    private final UUID id;
    private final Status status;
    private final Set<String> roleIds;

    private IdentityAccount(UUID id, Status status, Set<String> roleIds) {
        this.id = requireId(id);
        this.status = Objects.requireNonNull(status);
        this.roleIds = Set.copyOf(roleIds);
    }

    static UUID requireId(UUID id) {
        if (id == null || id.version() != 4 || id.variant() != 2) {
            throw new IllegalArgumentException("A version 4 account identifier is required");
        }
        return id;
    }

    static IdentityAccount pending(UUID id) {
        return new IdentityAccount(id, Status.PENDING, Set.of());
    }

    /** Reconstitutes a snapshot from the trusted Identity store. */
    static IdentityAccount restore(UUID id, Status status, Set<String> roleIds) {
        if (status != Status.ACTIVE && !roleIds.isEmpty()) {
            throw new IllegalArgumentException("Inactive account cannot hold roles");
        }
        return new IdentityAccount(id, status, roleIds);
    }

    public UUID id() {
        return id;
    }

    public Status status() {
        return status;
    }

    public Set<String> roleIds() {
        return roleIds;
    }

    /** Applies an already authorized lifecycle transition to the domain snapshot. */
    public IdentityAccount transitionTo(Status next) {
        boolean permitted = switch (status) {
            case PENDING -> next == Status.ACTIVE || next == Status.DISABLED;
            case ACTIVE -> next == Status.DISABLED;
            case DISABLED -> false;
        };
        if (!permitted) {
            throw new IllegalStateException("Unsupported account status transition");
        }
        return new IdentityAccount(id, next, next == Status.DISABLED ? Set.of() : roleIds);
    }

    IdentityAccount withRole(String roleId) {
        Set<String> updated = new HashSet<>(roleIds);
        if (status != Status.ACTIVE || !updated.add(roleId)) {
            throw new IllegalStateException("Role assignment requires an active account and a new role");
        }
        return new IdentityAccount(id, status, updated);
    }
}
