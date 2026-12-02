package com.jarvis.identity.credential;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;

import com.jarvis.identity.domain.IdentityAccount.Status;

/** Unbound application boundary. No HTTP endpoint, Spring bean or session issuer. */
public final class PasswordAuthentication {
    interface Credentials {
        Optional<Credential> lookup(UUID accountId);

        /**
         * Atomically recheck active status and the expected credential revision, then apply
         * any replacement and required success audit. Return false for a conflict.
         */
        boolean complete(UUID accountId, long expectedRevision, Optional<String> replacementVerifier, UUID requestId);
    }

    record Credential(Status status, long revision, String verifier) {
        Credential {
            Objects.requireNonNull(status);
            if (revision < 0) {
                throw new IllegalArgumentException("Invalid credential revision");
            }
        }

        @Override
        public String toString() {
            return "Credential[redacted]";
        }
    }

    public record VerifiedLogin(UUID account, long revision) {}

    private final PasswordHashing hashing;
    private final AttemptThrottle throttle;
    private final Credentials credentials;
    private final Semaphore work;
    private final String dummyVerifier;

    PasswordAuthentication(PasswordHashing hashing, AttemptThrottle throttle, Credentials credentials, int concurrency) {
        if (concurrency < 1 || concurrency > 2) {
            throw new IllegalArgumentException("Unsupported verification concurrency");
        }
        this.hashing = Objects.requireNonNull(hashing);
        this.throttle = Objects.requireNonNull(throttle);
        this.credentials = Objects.requireNonNull(credentials);
        work = new Semaphore(concurrency);
        // The dummy is never accepted as a credential. It supplies work for absent or unusable records.
        dummyVerifier = hashing.enroll("synthetic unavailable account".toCharArray());
    }

    public static PasswordAuthentication using(javax.sql.DataSource ownedDatabase, java.time.Clock clock) {
        var hashing = new PasswordHashing(PasswordHashing.Settings.BASELINE);
        var throttle = new AttemptThrottle(clock, java.time.Duration.ofMinutes(1), 5, 15, 4096);
        return new PasswordAuthentication(hashing, throttle, JdbcCredentialStore.create(ownedDatabase, hashing, clock), 1);
    }

    /**
     * Takes ownership of the supplied password buffer. The account key must be canonical and
     * the source key must come from trusted ingress, independent of caller-chosen headers.
     */
    Optional<UUID> verify(UUID account, UUID source, char[] password) {
        return verify(account, source, password, null);
    }

    Optional<UUID> verify(UUID account, UUID source, char[] password, UUID requestId) {
        return verifyLogin(account, source, password, requestId).map(VerifiedLogin::account);
    }

    public Optional<VerifiedLogin> verifyLogin(UUID account, UUID source, char[] password, UUID requestId) {
        try {
            if (!PasswordHashing.validInput(password) || !throttle.admit(account, source) || !work.tryAcquire()) {
                return Optional.empty();
            }
            try {
                Credential record = credentials.lookup(account).orElse(null);
                boolean eligible = record != null && record.status() == Status.ACTIVE
                        && hashing.supports(record.verifier());
                if (!hashing.matches(password, eligible ? record.verifier() : dummyVerifier) || !eligible) {
                    return Optional.empty();
                }
                Optional<String> replacement = hashing.shouldRehash(record.verifier())
                        ? Optional.of(hashing.encode(password)) : Optional.empty();
                return credentials.complete(account, record.revision(), replacement, requestId)
                        ? Optional.of(new VerifiedLogin(account, replacement.isPresent()
                                ? Math.incrementExact(record.revision()) : record.revision())) : Optional.empty();
            } finally {
                work.release();
            }
        } catch (RuntimeException failure) {
            // The offline boundary has no logging or response mapper. Never expose store or verifier diagnostics.
            return Optional.empty();
        } finally {
            PasswordHashing.clear(password);
        }
    }
}
