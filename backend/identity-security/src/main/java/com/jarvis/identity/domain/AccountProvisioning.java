package com.jarvis.identity.domain;

import java.util.UUID;

public final class AccountProvisioning {
    public enum Authority { VERIFIED_OPERATOR, UNVERIFIED }

    private AccountProvisioning() {
    }

    /**
     * Evaluates a trusted internal authorization result. Runtime verification and
     * unique, audited persistence are responsibilities of the future operator flow.
     */
    public static IdentityAccount prepare(UUID id, Authority authority) {
        if (authority != Authority.VERIFIED_OPERATOR) {
            throw new IllegalStateException("Controlled provisioning requires operator authorization");
        }
        return IdentityAccount.pending(id);
    }
}
