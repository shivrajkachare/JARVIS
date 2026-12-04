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
        default Optional<Grant> lookupIssued(UUID id) { return Optional.empty(); }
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
                    .map(identity -> sign(peer, route, resource, client, identity, encoder, signingKey));
        } catch (RuntimeException failure) {
            return Optional.empty();
        }
    }

    private String sign(VerifiedPeers.Peer peer, Route route, UUID resource, String client, Sessions.Current identity,
                        JwtEncoder encoder, String signingKey) {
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
    }

    private static final Route GENERATE = new Route("assistant-conversation", "ai-intelligence", "generation.create");
    private static final Route SUBMIT = new Route("nextjs-bff", "assistant-conversation", "message.create");

    private Grant generationSource(HttpServletRequest request, UUID id, UUID resource) {
        var peer = peers.client(request);
        if (!GENERATE.actor().equals(peer.service())) throw denied();
        var grant = journal.lookupIssued(id).orElseThrow(ServiceDelegation::denied);
        if (!SUBMIT.equals(grant.route()) || !resource.equals(grant.resource())) throw denied();
        var generation = rule(GENERATE, peer, grant.client());
        var source = rules.get(SUBMIT);
        var now = clock.instant();
        if (source == null || !source.clients().contains(grant.client()) || !now.isBefore(trust.expires())
                || !now.isBefore(grant.expires())
                || !sessions.permitsDelegation(grant.subject(), grant.session(), grant.client(),
                        Set.copyOf(List.of(source.permission(), generation.permission())), grant.expires())) {
            throw denied();
        }
        return grant;
    }

    boolean permitsGeneration(HttpServletRequest request, UUID source, UUID resource) {
        return generationSource(request, source, resource) != null;
    }

    String issueGeneration(HttpServletRequest request, UUID source, UUID resource, JwtEncoder encoder, String signingKey) {
        var grant = generationSource(request, source, resource);
        var identity = new Sessions.Current(grant.subject(), grant.session(), grant.expires());
        return sign(peers.client(request), GENERATE, resource, grant.client(), identity, encoder, signingKey);
    }

    /** Current decision for the exact issued AI grant, called only by the AI workload. */
    boolean permitsGenerationReceive(HttpServletRequest request, UUID id, UUID resource, UUID subject,
                                     UUID session, String client, Instant expires) {
        var peer = peers.client(request);
        if (!GENERATE.audience().equals(peer.service())) return false;
        var expected = new Grant(id, subject, session, resource, GENERATE, client, expires);
        return currentGenerationReceipt(journal.lookupIssued(id).orElse(null), expected,
                rules.get(SUBMIT), rules.get(GENERATE), Sessions.min(trust.expires(), peer.expires()), clock,
                (grant, permissions) -> sessions.permitsDelegation(grant.subject(), grant.session(),
                        grant.client(), permissions, grant.expires()));
    }

    // Exact stored grant binding plus both current permissions. The configured generation permission
    // does not replace the Assistant's separate source/disclosure policy.
    static boolean currentGenerationReceipt(Grant issued, Grant expected, Rule source, Rule generation,
            Instant trustDeadline, Clock clock, java.util.function.BiPredicate<Grant, Set<String>> current) {
        var now = clock.instant();
        if (issued == null || !issued.equals(expected) || !GENERATE.equals(issued.route())
                || source == null || generation == null || !source.clients().contains(issued.client())
                || !generation.clients().contains(issued.client()) || !now.isBefore(trustDeadline)
                || !now.isBefore(issued.expires()) || issued.expires().isAfter(now.plus(LIFETIME))) {
            return false;
        }
        var permissions = Set.copyOf(List.of(source.permission(), generation.permission()));
        if (!current.test(issued, permissions)) return false;
        now = clock.instant();
        return now.isBefore(trustDeadline) && now.isBefore(issued.expires());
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
