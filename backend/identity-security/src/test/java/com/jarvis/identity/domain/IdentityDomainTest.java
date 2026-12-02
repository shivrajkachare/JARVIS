package com.jarvis.identity.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class IdentityDomainTest {
    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final String ASSIGN = "fixture.assign";
    private static final String READ = "fixture.read";
    private static final String WRITE = "fixture.write";
    private static final AccessPolicy POLICY = new AccessPolicy(Set.of(ASSIGN, READ, WRITE), Map.of(
            "operator", Set.of(ASSIGN, READ),
            "reader", Set.of(READ),
            "writer", Set.of(WRITE)), ASSIGN);

    @Test
    void authorizedProvisioningCreatesPendingRoleFreeIdentity() {
        IdentityAccount account = pending(ALICE);
        assertEquals(ALICE, account.id());
        assertEquals(IdentityAccount.Status.PENDING, account.status());
        assertTrue(account.roleIds().isEmpty());
        assertFalse(POLICY.permits(account, READ));
    }

    @Test
    void rejectsMissingAuthorizationAndNonOpaqueIdentifiers() {
        assertThrows(IllegalStateException.class,
                () -> AccountProvisioning.prepare(ALICE, AccountProvisioning.Authority.UNVERIFIED));
        assertThrows(IllegalStateException.class, () -> AccountProvisioning.prepare(ALICE, null));
        assertThrows(IllegalArgumentException.class, () -> pending(null));
        assertThrows(IllegalArgumentException.class, () -> pending(new UUID(0, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> pending(UUID.fromString("00000000-0000-4000-0000-000000000001")));
    }

    @Test
    void lifecycleTransitionsPreserveIdAndClearRolesOnDisable() {
        IdentityAccount pending = pending(ALICE);
        IdentityAccount active = pending.transitionTo(IdentityAccount.Status.ACTIVE).withRole("reader");
        IdentityAccount disabled = active.transitionTo(IdentityAccount.Status.DISABLED);
        assertEquals(ALICE, disabled.id());
        assertEquals(IdentityAccount.Status.DISABLED, disabled.status());
        assertTrue(disabled.roleIds().isEmpty());
        assertEquals(Set.of("reader"), active.roleIds());
        assertEquals(IdentityAccount.Status.DISABLED,
                pending.transitionTo(IdentityAccount.Status.DISABLED).status());
        assertFalse(POLICY.permits(disabled, READ));
    }

    @Test
    void rejectsIllegalTransitionsAndAssignmentsOnInactiveAccounts() {
        IdentityAccount pending = pending(ALICE);
        IdentityAccount active = active(ALICE);
        IdentityAccount disabled = active.transitionTo(IdentityAccount.Status.DISABLED);
        assertThrows(IllegalStateException.class, () -> pending.transitionTo(null));
        assertThrows(IllegalStateException.class, () -> pending.transitionTo(IdentityAccount.Status.PENDING));
        assertThrows(IllegalStateException.class, () -> active.transitionTo(IdentityAccount.Status.PENDING));
        assertThrows(IllegalStateException.class, () -> disabled.transitionTo(IdentityAccount.Status.ACTIVE));
        assertThrows(IllegalStateException.class, () -> POLICY.assignRole(operator(), pending, "reader"));
        assertThrows(IllegalStateException.class, () -> POLICY.assignRole(operator(), disabled, "reader"));
        assertThrows(IllegalStateException.class, () -> POLICY.assignRole(
                operator().transitionTo(IdentityAccount.Status.DISABLED), active, "reader"));
    }

    @Test
    void explicitlyAuthorizedGrantIsImmutableAndCannotBeDuplicated() {
        IdentityAccount original = active(ALICE);
        IdentityAccount updated = POLICY.assignRole(operator(), original, "reader");
        assertTrue(POLICY.permits(updated, READ));
        assertFalse(POLICY.permits(updated, WRITE));
        assertFalse(POLICY.permits(updated, ASSIGN));
        assertFalse(POLICY.permits(original, READ));
        assertThrows(UnsupportedOperationException.class, () -> updated.roleIds().clear());
        assertThrows(IllegalStateException.class, () -> POLICY.assignRole(operator(), updated, "reader"));
    }

    @Test
    void deniesUnknownRolesPermissionsAndInvalidSnapshots() {
        IdentityAccount reader = active(ALICE).withRole("reader");
        assertFalse(POLICY.permits(null, READ));
        assertFalse(POLICY.permits(reader, null));
        assertFalse(POLICY.permits(reader, "fixture.unknown"));
        assertFalse(POLICY.permits(reader.withRole("unknown"), READ));
        assertThrows(IllegalStateException.class, () -> POLICY.assignRole(operator(), reader, "unknown"));
        assertThrows(IllegalStateException.class, () -> POLICY.assignRole(operator(), reader, null));
    }

    @Test
    void blocksPrivilegeEscalationAndAssignmentWithoutAuthority() {
        IdentityAccount actor = operator();
        IdentityAccount target = active(ALICE);
        assertThrows(IllegalStateException.class, () -> POLICY.assignRole(target, actor, "reader"));
        assertThrows(IllegalStateException.class, () -> POLICY.assignRole(actor, actor, "reader"));
        assertThrows(IllegalStateException.class, () -> POLICY.assignRole(actor, target, "writer"));
        assertThrows(IllegalStateException.class, () -> POLICY.assignRole(actor, target, "operator"));
    }

    @Test
    void rejectsInvalidCatalogAndDefensivelyCopiesGrants() {
        assertThrows(IllegalArgumentException.class,
                () -> new AccessPolicy(Set.of(ASSIGN), Map.of("reader", Set.of(READ)), ASSIGN));
        assertThrows(IllegalArgumentException.class, () -> new AccessPolicy(Set.of(READ), Map.of(), ASSIGN));
        assertThrows(IllegalArgumentException.class,
                () -> new AccessPolicy(Set.of(ASSIGN), Map.of("invalid role", Set.of()), ASSIGN));

        Set<String> mutableGrants = new HashSet<>(Set.of(READ));
        AccessPolicy policy = new AccessPolicy(Set.of(ASSIGN, READ, WRITE),
                Map.of("reader", mutableGrants), ASSIGN);
        mutableGrants.add(WRITE);
        assertFalse(policy.permits(active(ALICE).withRole("reader"), WRITE));
    }

    private static IdentityAccount pending(UUID id) {
        return AccountProvisioning.prepare(id, AccountProvisioning.Authority.VERIFIED_OPERATOR);
    }

    private static IdentityAccount active(UUID id) {
        return pending(id).transitionTo(IdentityAccount.Status.ACTIVE);
    }

    private static IdentityAccount operator() {
        return active(BOB).withRole("operator");
    }
}
