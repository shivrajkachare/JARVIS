package com.jarvis.identity.credential;

import java.util.Objects;
import java.util.UUID;

import com.jarvis.identity.domain.AccountProvisioning;
import com.jarvis.identity.domain.AccountProvisioning.Authority;
import com.jarvis.identity.domain.IdentityAccount;

/** Decisions on trusted, freshly verified operator and persistence state. */
final class ControlledAccounts {
    enum BootstrapState { EMPTY_AND_UNUSED, UNAVAILABLE_OR_USED }
    enum RecoveryProof { VERIFIED_FOR_SUBJECT, UNVERIFIED }
    enum SessionInvalidation { ATOMICALLY_AVAILABLE, UNAVAILABLE }

    static final class RecoveryPlan {
        private final UUID accountId;

        private RecoveryPlan(UUID accountId) {
            this.accountId = accountId;
        }

        UUID accountId() {
            return accountId;
        }

        boolean revokeAllSessions() {
            return true;
        }
    }

    private ControlledAccounts() {}

    static IdentityAccount provision(UUID account, Authority authority) {
        return AccountProvisioning.prepare(account, authority);
    }

    /**
     * The future store must serialize the emptiness and one-time-marker checks with
     * account creation and audit. The resulting account is pending and role-free.
     */
    static IdentityAccount bootstrap(UUID account, Authority authority, BootstrapState state) {
        if (state != BootstrapState.EMPTY_AND_UNUSED) {
            throw new IllegalStateException("Controlled bootstrap is unavailable");
        }
        return provision(account, authority);
    }

    /**
     * Recovery requires proof bound to this subject and an independently verified operator.
     * The future executor must recheck state, replace credentials, revoke sessions and audit atomically.
     */
    static RecoveryPlan recovery(IdentityAccount subject, Authority authority, RecoveryProof proof,
                                 UUID verifiedSubject) {
        if (authority != Authority.VERIFIED_OPERATOR || proof != RecoveryProof.VERIFIED_FOR_SUBJECT
                || subject == null || subject.status() != IdentityAccount.Status.ACTIVE
                || !Objects.equals(subject.id(), verifiedSubject)) {
            throw new IllegalStateException("Controlled recovery is unavailable");
        }
        return new RecoveryPlan(subject.id());
    }

    /**
     * A password change requires fresh proof of the current password for this account.
     * An audited recovery may supply its separately verified plan instead.
     * Neither can execute until the trusted session store can revoke atomically.
     */
    static UUID authorizeReplacement(IdentityAccount account, UUID verifiedPasswordSubject,
                                     RecoveryPlan recovery, SessionInvalidation invalidation) {
        if (account == null || account.status() != IdentityAccount.Status.ACTIVE
                || invalidation != SessionInvalidation.ATOMICALLY_AVAILABLE
                || !(account.id().equals(verifiedPasswordSubject)
                || (recovery != null && account.id().equals(recovery.accountId())))) {
            throw new IllegalStateException("Credential replacement is unavailable");
        }
        return account.id();
    }
}
