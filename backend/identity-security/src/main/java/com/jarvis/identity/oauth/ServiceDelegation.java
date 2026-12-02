package com.jarvis.identity.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;

/** Unbound Identity issuance and Java receiver contract for one operation on one resource. */
final class ServiceDelegation {
    static final String TYPE = "jarvis-delegation+jwt";
    static final Duration LIFETIME = Duration.ofSeconds(60);
    private static final Map<String, Set<String>> DESTINATIONS = Map.of(
            "nextjs-bff", Set.of("assistant-conversation", "task-automation"),
            "assistant-conversation", Set.of("ai-intelligence", "voice-processing", "task-automation"));

    record Route(String actor, String audience, String operation) {
        Route {
            if (!OAuthClients.isIdentifier(actor) || !OAuthClients.isIdentifier(audience)
                    || !OAuthClients.isIdentifier(operation)
                    || !DESTINATIONS.getOrDefault(actor, Set.of()).contains(audience)) {
                throw new IllegalArgumentException("Invalid delegation route");
            }
        }
    }

    record Rule(Set<String> clients, String permission) {
        Rule {
            clients = Set.copyOf(clients);
            if (!OAuthClients.validScopes(clients) || !OAuthClients.isIdentifier(permission)) {
                throw new IllegalArgumentException("Invalid delegation rule");
            }
        }
    }

    record Grant(UUID id, UUID subject, UUID session, UUID resource, Route route, String client, Instant expires) {}

    // Production must persist issuance audit before returning and atomically consume a unique jti with use audit.
    interface Journal {
        void issued(Grant grant);
        boolean useOnce(Grant grant, Instant now);
    }

    private final VerifiedPeers peers;
    private final DelegationTrust trust;
    private final Map<Route, Rule> rules;
    private final Sessions sessions;
    private final Journal journal;
    private final Clock clock;

    ServiceDelegation(VerifiedPeers peers, DelegationTrust trust, Map<Route, Rule> rules,
                      Sessions sessions, Journal journal, Clock clock) {
        this.peers = Objects.requireNonNull(peers);
        this.trust = Objects.requireNonNull(trust);
        this.rules = Map.copyOf(rules);
        this.sessions = Objects.requireNonNull(sessions);
        this.journal = Objects.requireNonNull(journal);
        this.clock = Objects.requireNonNull(clock);
    }

    Optional<String> issue(HttpServletRequest request, Route route, UUID resource, String userToken, String client,
                           JwtEncoder encoder, String signingKey) {
        try {
            var peer = peers.client(request);
            if (resource == null || !AccessTokens.isUuid(resource.toString())) throw denied();
            var rule = rule(route, peer, client);
            return sessions.delegationSubject(userToken, client, rule.permission())
                    .map(identity -> {
                        var now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
                        var expiry = Sessions.min(now.plus(LIFETIME), Sessions.min(identity.expires(),
                                Sessions.min(peer.expires(), trust.expires()))).truncatedTo(ChronoUnit.SECONDS);
                        var id = UUID.randomUUID();
                        var claims = JwtClaimsSet.builder().issuer(trust.issuer()).audience(List.of(route.audience()))
                                .id(id.toString()).subject(identity.subject().toString()).issuedAt(now).notBefore(now)
                                .expiresAt(expiry).claim("sid", identity.session().toString())
                                .claim("act", Map.of("sub", peer.service())).claim("scope", route.operation())
                                .claim("client_id", client).claim("resource", resource.toString())
                                .claim("cnf", Map.of("x5t#S256", peer.thumbprint())).build();
                        var header = JwsHeader.with(SignatureAlgorithm.RS256).type(TYPE).keyId(signingKey).build();
                        var compact = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
                        var grant = trust.verify(compact, peer, route, resource, signingKey);
                        if (!id.equals(grant.id()) || !identity.subject().equals(grant.subject())
                                || !identity.session().equals(grant.session()) || !client.equals(grant.client())
                                || !expiry.equals(grant.expires())) {
                            throw denied();
                        }
                        journal.issued(grant);
                        return compact;
                    });
        } catch (RuntimeException failure) {
            return Optional.empty();
        }
    }

    boolean permitsIssuance(HttpServletRequest request, Route route, String userToken, String client) {
        var peer = peers.client(request);
        var configured = rule(route, peer, client);
        return sessions.delegationSubject(userToken, client, configured.permission()).isPresent();
    }

    // Only the destination's verified connector identity may query a grant it verified locally.
    boolean permitsReceive(HttpServletRequest request, Route route, String client, UUID subject, UUID session,
                           Instant expires) {
        var peer = peers.client(request);
        var configured = rules.get(route);
        var now = clock.instant();
        return route.audience().equals(peer.service()) && configured != null && configured.clients().contains(client)
                && now.isBefore(trust.expires()) && now.isBefore(expires) && !expires.isAfter(now.plus(LIFETIME))
                && sessions.permitsDelegation(subject, session, client, configured.permission(), expires);
    }

    boolean authorize(HttpServletRequest request, String compact, Route expectedRoute, UUID expectedResource,
                      Predicate<Grant> ownerPolicy) {
        try {
            var peer = peers.client(request);
            var grant = trust.verify(compact, peer, expectedRoute, expectedResource, null);
            var rule = rule(expectedRoute, peer, grant.client());
            if (!ownerPolicy.test(grant) || !sessions.permitsDelegation(grant.subject(), grant.session(),
                    grant.client(), rule.permission(), grant.expires())) {
                return false;
            }
            var now = clock.instant();
            return now.isBefore(grant.expires()) && journal.useOnce(grant, now);
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private Rule rule(Route route, VerifiedPeers.Peer peer, String client) {
        var rule = rules.get(route);
        if (rule == null || !route.actor().equals(peer.service()) || client == null || !rule.clients().contains(client)) {
            throw denied();
        }
        return rule;
    }

    static SecurityException denied() {
        return new SecurityException("Delegation denied");
    }
}
