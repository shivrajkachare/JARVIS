package com.jarvis.identity.credential;

import static com.jarvis.identity.credential.PasswordHashing.Settings.BASELINE;
import static com.jarvis.identity.domain.AccountProvisioning.Authority.*;
import static com.jarvis.identity.domain.IdentityAccount.Status.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

class CredentialPolicyTest {
    private static final String FIXTURE = "synthetic fixture password";
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID SOURCE = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private final PasswordHashing baseline = new PasswordHashing(BASELINE);

    @Test
    void saltsAreUniqueAndVerifierAcceptsOnlyTheMatchingPassword() {
        char[] input = FIXTURE.toCharArray();
        String first = baseline.enroll(input);
        assertArrayEquals(new char[input.length], input);
        String second = baseline.enroll(FIXTURE.toCharArray());
        assertTrue(first.startsWith("$argon2id$v=19$m=19456,t=2,p=1$"));
        assertNotEquals(first, second);
        assertTrue(baseline.matches(FIXTURE.toCharArray(), first));
        assertFalse(baseline.matches("bad".toCharArray(), first));
    }

    @Test
    void rejectsUnsafeParametersAndMalformedOrOversizedPasswords() {
        assertThrows(IllegalArgumentException.class, () -> new PasswordHashing.Settings(16_384, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> new PasswordHashing.Settings(19_456, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new PasswordHashing.Settings(19_456, 2, 2));
        assertThrows(IllegalArgumentException.class, () -> new PasswordHashing.Settings(65_537, 2, 1));
        char[] malformed = { 'a', Character.MIN_HIGH_SURROGATE };
        assertThrows(IllegalArgumentException.class, () -> baseline.enroll(malformed));
        assertArrayEquals(new char[2], malformed);
        assertThrows(IllegalArgumentException.class, () -> baseline.enroll(new char[257]));
        String verifier = baseline.enroll(FIXTURE.toCharArray());
        assertFalse(baseline.supports(verifier.replace("m=19456", "m=99999")));
        assertFalse(baseline.supports(verifier.replace("$v=19", "$v=16")));
        assertFalse(baseline.supports(verifier + "="));
    }

    @Test
    void rehashesOnlyAfterMatchAndNeverReducesAnExistingFactor() {
        var stronger = new PasswordHashing(new PasswordHashing.Settings(20_480, 3, 1));
        String original = baseline.enroll(FIXTURE.toCharArray());
        var store = new Store(id -> Optional.of(new PasswordAuthentication.Credential(ACTIVE, 7, original)));
        var auth = authentication(stronger, store);
        assertTrue(auth.verify(ACCOUNT, SOURCE, "different".toCharArray()).isEmpty());
        assertEquals(0, store.completed);
        assertEquals(Optional.of(ACCOUNT), auth.verify(ACCOUNT, SOURCE, FIXTURE.toCharArray()));
        assertEquals(7, store.revision);
        String updated = store.replacement.orElseThrow();
        assertTrue(stronger.matches(FIXTURE.toCharArray(), updated));
        assertFalse(stronger.shouldRehash(updated));
        assertFalse(baseline.shouldRehash(updated));
        assertFalse(new PasswordHashing(new PasswordHashing.Settings(21_504, 2, 1)).shouldRehash(updated));
    }

    @Test
    void unavailableDisabledStaleAndStoreFailureReturnTheSameResult() {
        String verifier = baseline.enroll(FIXTURE.toCharArray());
        var missing = new Store(id -> Optional.empty());
        var disabled = new Store(id -> Optional.of(new PasswordAuthentication.Credential(DISABLED, 7, verifier)));
        var corrupt = new Store(id -> Optional.of(new PasswordAuthentication.Credential(ACTIVE, 7, "invalid")));
        var outage = new Store(id -> { throw new IllegalStateException("synthetic store failure"); });
        var stale = new Store(id -> Optional.of(new PasswordAuthentication.Credential(ACTIVE, 7, verifier)));
        stale.allowCompletion = false;
        for (Store store : new Store[] {missing, disabled, corrupt, outage, stale}) {
            char[] input = FIXTURE.toCharArray();
            assertEquals(Optional.empty(), authentication(baseline, store).verify(ACCOUNT, SOURCE, input));
            assertArrayEquals(new char[input.length], input);
        }
        assertEquals(0, missing.completed + disabled.completed + corrupt.completed + outage.completed);
        assertEquals(1, stale.completed);
        assertTrue(stale.replacement.isEmpty());
        assertFalse(new PasswordAuthentication.Credential(ACTIVE, 7, verifier).toString().contains(verifier));
    }

    @Test
    void releasesItsPermitAfterCompletionFailure() {
        String verifier = baseline.enroll(FIXTURE.toCharArray());
        var store = new Store(id -> Optional.of(new PasswordAuthentication.Credential(ACTIVE, 7, verifier)));
        var auth = authentication(baseline, store);
        store.failCompletion = true;
        assertTrue(auth.verify(ACCOUNT, SOURCE, FIXTURE.toCharArray()).isEmpty());
        store.failCompletion = false;
        assertEquals(Optional.of(ACCOUNT), auth.verify(ACCOUNT, SOURCE, FIXTURE.toCharArray()));
    }

    @Test
    void limitsConcurrentWorkWithoutWaitingAndWipesRejectedInput() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var auth = authentication(baseline, new Store(id -> {
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Fixture timed out");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            return Optional.empty();
        }));
        var executor = Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(() -> auth.verify(ACCOUNT, SOURCE, FIXTURE.toCharArray()));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            char[] rejected = FIXTURE.toCharArray();
            assertTrue(auth.verify(ACCOUNT, SOURCE, rejected).isEmpty());
            assertArrayEquals(new char[rejected.length], rejected);
            release.countDown();
            assertTrue(first.get(5, TimeUnit.SECONDS).isEmpty());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void accountAndSourceWindowsExpireAndCapacityRemainsBounded() {
        var clock = new MutableClock();
        var throttle = new AttemptThrottle(clock, Duration.ofSeconds(10), 1, 2, 3);
        UUID other = UUID.randomUUID();
        UUID another = UUID.randomUUID();
        assertTrue(throttle.admit(ACCOUNT, SOURCE));
        assertFalse(throttle.admit(ACCOUNT, SOURCE));
        assertFalse(throttle.admit(other, SOURCE));
        assertTrue(throttle.admit(other, other));
        assertTrue(throttle.admit(another, another));
        assertFalse(throttle.admit(UUID.randomUUID(), UUID.randomUUID()));
        clock.now = clock.now.plusSeconds(10);
        assertTrue(throttle.admit(UUID.randomUUID(), UUID.randomUUID()));
        assertTrue(throttle.admit(ACCOUNT, SOURCE));
    }

    @Test
    void bootstrapAndRecoveryRequireTrustedCurrentState() {
        var empty = ControlledAccounts.BootstrapState.EMPTY_AND_UNUSED;
        var pending = ControlledAccounts.bootstrap(ACCOUNT, VERIFIED_OPERATOR, empty);
        assertEquals(PENDING, pending.status());
        assertTrue(pending.roleIds().isEmpty());
        assertThrows(IllegalStateException.class, () -> ControlledAccounts.provision(ACCOUNT, UNVERIFIED));
        assertThrows(IllegalStateException.class, () -> ControlledAccounts.bootstrap(ACCOUNT, UNVERIFIED, empty));
        assertThrows(IllegalStateException.class, () -> ControlledAccounts.bootstrap(ACCOUNT, VERIFIED_OPERATOR,
                ControlledAccounts.BootstrapState.UNAVAILABLE_OR_USED));
        var proof = ControlledAccounts.RecoveryProof.VERIFIED_FOR_SUBJECT;
        var active = pending.transitionTo(ACTIVE);
        assertTrue(ControlledAccounts.recovery(active, VERIFIED_OPERATOR, proof, ACCOUNT).revokeAllSessions());
        assertThrows(IllegalStateException.class, () -> ControlledAccounts.recovery(active, UNVERIFIED, proof, ACCOUNT));
        assertThrows(IllegalStateException.class, () -> ControlledAccounts.recovery(active, VERIFIED_OPERATOR, proof, SOURCE));
        assertThrows(IllegalStateException.class, () -> ControlledAccounts.recovery(
                active.transitionTo(DISABLED), VERIFIED_OPERATOR, proof, ACCOUNT));
    }

    private static PasswordAuthentication authentication(PasswordHashing hashing, Store store) {
        return new PasswordAuthentication(hashing, new AttemptThrottle(Clock.systemUTC(), Duration.ofMinutes(1),
                5, 10, 16), store, 1);
    }

    private static final class Store implements PasswordAuthentication.Credentials {
        private final Function<UUID, Optional<PasswordAuthentication.Credential>> lookup;
        private boolean allowCompletion = true;
        private boolean failCompletion;
        private int completed;
        private long revision;
        private Optional<String> replacement;

        Store(Function<UUID, Optional<PasswordAuthentication.Credential>> lookup) {
            this.lookup = lookup;
        }

        @Override
        public Optional<PasswordAuthentication.Credential> lookup(UUID account) {
            return lookup.apply(account);
        }

        @Override
        public boolean complete(UUID account, long expectedRevision, Optional<String> replacementVerifier, UUID requestId) {
            completed++;
            revision = expectedRevision;
            replacement = replacementVerifier;
            if (failCompletion) {
                throw new IllegalStateException("Synthetic completion failure");
            }
            return allowCompletion;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.EPOCH;
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }
}
