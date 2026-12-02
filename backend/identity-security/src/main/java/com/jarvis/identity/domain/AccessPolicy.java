package com.jarvis.identity.domain;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Evaluates explicitly supplied role definitions against a trusted domain snapshot. */
public final class AccessPolicy {
    private final Set<String> permissions;
    private final Map<String, Set<String>> roles;
    private final String assignmentPermission;

    public AccessPolicy(Set<String> permissions, Map<String, Set<String>> roles, String assignmentPermission) {
        this.permissions = Set.copyOf(permissions);
        this.permissions.forEach(AccessPolicy::requireCode);
        requireCode(assignmentPermission);
        if (!this.permissions.contains(assignmentPermission)) {
            throw new IllegalArgumentException("Role assignment permission must be defined");
        }
        this.assignmentPermission = assignmentPermission;
        Map<String, Set<String>> definitions = new HashMap<>();
        roles.forEach((roleId, grants) -> {
            requireCode(roleId);
            Set<String> rolePermissions = Set.copyOf(grants);
            if (!this.permissions.containsAll(rolePermissions)) {
                throw new IllegalArgumentException("Role contains an undefined permission");
            }
            definitions.put(roleId, rolePermissions);
        });
        this.roles = Map.copyOf(definitions);
    }

    public boolean permits(IdentityAccount account, String permission) {
        return account != null && permission != null && permissions.contains(permission)
                && account.status() == IdentityAccount.Status.ACTIVE
                && roles.keySet().containsAll(account.roleIds())
                && account.roleIds().stream().anyMatch(role -> roles.get(role).contains(permission));
    }

    /** Only delegates ordinary permissions explicitly held by the authorized actor. */
    public IdentityAccount assignRole(IdentityAccount actor, IdentityAccount target, String roleId) {
        Set<String> grants = roleId == null ? null : roles.get(roleId);
        if (target == null || grants == null || !permits(actor, assignmentPermission)
                || actor.id().equals(target.id())
                || !roles.keySet().containsAll(target.roleIds())
                || grants.contains(assignmentPermission)
                || !grants.stream().allMatch(permission -> permits(actor, permission))) {
            throw new IllegalStateException("Role assignment is not permitted");
        }
        return target.withRole(roleId);
    }

    private static void requireCode(String code) {
        if (code == null || !code.matches("[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*") || code.length() > 80) {
            throw new IllegalArgumentException("A valid policy code is required");
        }
    }
}
