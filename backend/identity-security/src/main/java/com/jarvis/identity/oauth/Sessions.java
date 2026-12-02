package com.jarvis.identity.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

import org.springframework.security.crypto.keygen.Base64StringKeyGenerator;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.authentication.ClientSecretAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;

/** Framework JWT and client authentication, with Identity-owned refresh and session policy. */
final class Sessions {
    static final String REVOKE_PERMISSION = "identity.session.revoke";
    private static final Base64StringKeyGenerator SECRETS =
            new Base64StringKeyGenerator(java.util.Base64.getUrlEncoder().withoutPadding(), 32);

    record Policy(Duration absolute, Duration idle, Duration refresh) {
        Policy {
            if (idle.compareTo(Duration.ofMinutes(5)) < 0 || idle.compareTo(Duration.ofDays(1)) > 0
                    || absolute.compareTo(idle) < 0 || absolute.compareTo(Duration.ofDays(7)) > 0
                    || refresh.compareTo(Duration.ofMinutes(1)) < 0 || refresh.compareTo(idle) > 0) {
                throw new IllegalArgumentException("Unacceptable session lifetime");
            }
        }
    }

    record State(UUID id, UUID authorization, UUID account, long revision, String registration, String client,
                 String audience, Set<String> scopes, Instant authenticated, Instant created, Instant absoluteExpiry,
                 Instant idleExpiry, Instant revoked) {
        boolean active(Long currentRevision, Instant now) {
            return Objects.equals(currentRevision, revision) && revoked == null && !now.isBefore(created)
                    && now.isBefore(absoluteExpiry) && now.isBefore(idleExpiry);
        }
    }

    record Refresh(UUID id, Instant issued, Instant expires, Instant consumed) {}
    record Grant(State session, String refreshToken) {
        @Override public String toString() { return "Session grant [redacted]"; }
    }
    record Rotation(Jwt access, String refreshToken) {
        @Override public String toString() { return "Session rotation [redacted]"; }
    }

    enum Event { SESSION_CREATED, REFRESH_ROTATED, REFRESH_REUSED, SESSION_LOGOUT, SESSION_REVOKED, SESSION_EXPIRED }

    interface Transactions {
        <T> T refresh(byte[] digest, Function<Work, T> operation);
        <T> T account(UUID subject, Function<Work, T> operation);
        <T> T administration(UUID actor, UUID subject, Function<Work, T> operation);
    }

    interface Work {
        Long revision(UUID subject);
        State session(UUID id);
        State refreshSession();
        Refresh refresh();
        boolean permits(UUID subject, Set<String> permissions);
        void consume(Refresh token, Instant now);
        void successor(State session, Refresh token, byte[] digest, UUID predecessor, Instant idleExpiry);
        void revoke(State session, Instant now);
        void audit(Event event, UUID actor, State session, UUID token, Instant now);
    }

    private final Policy policy;
    private final OAuthClients clients;
    private final AccessTokens tokens;
    private final JwtEncoder encoder;
    private final String key;
    private final Clock clock;
    private final Transactions transactions;

    Sessions(Policy policy, OAuthClients clients, AccessTokens tokens, JwtEncoder encoder, String key,
             Clock clock, Transactions transactions) {
        this.policy = Objects.requireNonNull(policy);
        this.clients = Objects.requireNonNull(clients);
        this.tokens = Objects.requireNonNull(tokens);
        this.encoder = Objects.requireNonNull(encoder);
        tokens.requireSigningKey(key);
        this.key = key;
        this.clock = Objects.requireNonNull(clock);
        this.transactions = Objects.requireNonNull(transactions);
    }

    Optional<Rotation> rotate(String client, String secret, String presented) {
        if (!OAuthClients.isIdentifier(client) || secret == null || !secret.matches("[A-Za-z0-9_-]{32,72}")
                || presented == null || !presented.matches("[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]")) {
            return Optional.empty();
        }
        var provider = new ClientSecretAuthenticationProvider(clients.repository(),
                new InMemoryOAuth2AuthorizationService());
        org.springframework.security.oauth2.server.authorization.client.RegisteredClient registration;
        try {
            var proof = new OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC,
                    secret, java.util.Map.of());
            var authenticated = (OAuth2ClientAuthenticationToken) provider.authenticate(proof);
            registration = authenticated.getRegisteredClient();
        } catch (OAuth2AuthenticationException denied) {
            return Optional.empty();
        }
        return transactions.refresh(TokenDigests.lookup(presented), work -> {
            var session = work.refreshSession();
            var original = work.refresh();
            var now = clock.instant();
            if (session == null || original == null || !session.client().equals(client)
                    || !session.registration().equals(registration.getId()) || !session.audience().equals(tokens.audience())
                    || !session.active(work.revision(session.account()), now)) {
                return Optional.empty();
            }
            if (original.consumed() != null) {
                work.revoke(session, now);
                work.audit(Event.REFRESH_REUSED, session.account(), session, original.id(), now);
                // The rejection is a normal transaction result so the revocation commits.
                return Optional.empty();
            }
            if (now.isBefore(original.issued()) || !now.isBefore(original.expires())
                    || !registration.getScopes().containsAll(session.scopes())
                    || !work.permits(session.account(), session.scopes())) {
                return Optional.empty();
            }
            var idle = min(now.plus(policy.idle()), session.absoluteExpiry());
            var renewal = newRefresh(policy, now, idle);
            var access = tokens.issue(encoder, key, session.account(), client, session.scopes(), session.id(), idle);
            work.consume(original, now);
            work.successor(session, renewal.token(), TokenDigests.lookup(renewal.value()), original.id(), idle);
            work.audit(Event.REFRESH_ROTATED, session.account(), session, renewal.token().id(), now);
            return Optional.of(new Rotation(access, renewal.value()));
        });
    }

    boolean authorizes(String compact, String client, Set<String> allowedScopes, String operation,
                       Predicate<UUID> ownerPolicy) {
        var claims = verified(compact, client, allowedScopes, Set.of(operation));
        if (claims == null) {
            return false;
        }
        try {
            return transactions.account(claims.account(), work -> current(work, claims, client)
                    && work.permits(claims.account(), Set.of(operation))) && ownerPolicy.test(claims.account());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    record Current(UUID subject, UUID session, Instant expires) {}

    Optional<Current> delegationSubject(String compact, String client, String permission) {
        var registration = clients.repository().findByClientId(client);
        var claims = registration == null ? null : verified(compact, client, registration.getScopes(), Set.of(permission));
        if (claims == null) {
            return Optional.empty();
        }
        return transactions.account(claims.account(), work -> {
            Instant now = clock.instant();
            var state = work.session(claims.session());
            if (!now.isBefore(claims.expires()) || !current(work, claims, client, state, now)
                    || !work.permits(claims.account(), Set.of(permission))) {
                return Optional.empty();
            }
            return Optional.of(new Current(claims.account(), claims.session(),
                    min(claims.expires(), min(state.idleExpiry(), state.absoluteExpiry()))));
        });
    }

    boolean permitsDelegation(UUID subject, UUID session, String client, String permission, Instant expires) {
        return permitsDelegation(subject, session, client, Set.of(permission), expires);
    }

    boolean permitsDelegation(UUID subject, UUID session, String client, Set<String> permissions, Instant expires) {
        var claims = new Claims(subject, session, permissions, expires);
        return transactions.account(subject, work -> {
            var now = clock.instant();
            return now.isBefore(expires) && current(work, claims, client, work.session(session), now)
                    && work.permits(subject, permissions);
        });
    }

    boolean logout(String compact, String client, Set<String> allowedScopes) {
        var claims = verified(compact, client, allowedScopes, Set.of());
        return claims != null && transactions.account(claims.account(), work -> {
            if (!current(work, claims, client)) {
                return false;
            }
            revoke(work, work.session(claims.session()), claims.account(), Event.SESSION_LOGOUT);
            return true;
        });
    }

    boolean administrativelyRevoke(String compact, String client, Set<String> allowedScopes,
                                   UUID subject, UUID targetSession) {
        var actor = verified(compact, client, allowedScopes, Set.of(REVOKE_PERMISSION));
        return actor != null && transactions.administration(actor.account(), subject, work -> {
            if (!current(work, actor, client) || !work.permits(actor.account(), Set.of(REVOKE_PERMISSION))) {
                return false;
            }
            var target = work.session(targetSession);
            if (target == null || !subject.equals(target.account()) || target.revoked() != null) {
                return false;
            }
            revoke(work, target, actor.account(), Event.SESSION_REVOKED);
            return true;
        });
    }

    boolean expire(UUID subject, UUID sessionId) {
        return transactions.account(subject, work -> {
            var session = work.session(sessionId);
            Instant now = clock.instant();
            if (session == null || !subject.equals(session.account()) || session.revoked() != null
                    || (now.isBefore(session.absoluteExpiry()) && now.isBefore(session.idleExpiry()))) {
                return false;
            }
            revoke(work, session, subject, Event.SESSION_EXPIRED);
            return true;
        });
    }

    private void revoke(Work work, State session, UUID actor, Event event) {
        var now = clock.instant();
        work.revoke(session, now);
        work.audit(event, actor, session, null, now);
    }

    private boolean current(Work work, Claims claims, String client) {
        return current(work, claims, client, work.session(claims.session()), clock.instant());
    }

    private boolean current(Work work, Claims claims, String client, State state, Instant now) {
        var registration = clients.repository().findByClientId(client);
        return state != null && registration != null && state.account().equals(claims.account())
                && state.client().equals(client) && state.registration().equals(registration.getId())
                && state.audience().equals(tokens.audience()) && state.scopes().containsAll(claims.scopes())
                && registration.getScopes().containsAll(claims.scopes())
                && state.active(work.revision(claims.account()), now);
    }

    private Claims verified(String compact, String client, Set<String> allowed, Set<String> required) {
        try {
            var token = tokens.verify(compact, client, allowed, required);
            return new Claims(UUID.fromString(token.getSubject()), UUID.fromString(token.getClaimAsString("sid")),
                    Set.of(token.getClaimAsString("scope").split(" ")), token.getExpiresAt());
        } catch (JwtException | IllegalArgumentException denied) {
            return null;
        }
    }

    private record Claims(UUID account, UUID session, Set<String> scopes, Instant expires) {}

    static Renewal newRefresh(Policy policy, Instant now, Instant idle) {
        return new Renewal(new Refresh(UUID.randomUUID(), now, min(now.plus(policy.refresh()), idle), null),
                SECRETS.generateKey());
    }

    record Renewal(Refresh token, String value) {
        @Override public String toString() { return "New refresh credential [redacted]"; }
    }

    static Instant min(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }
}
