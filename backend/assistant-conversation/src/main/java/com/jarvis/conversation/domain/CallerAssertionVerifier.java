package com.jarvis.conversation.domain;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.Collections;
import jakarta.servlet.http.HttpServletRequest;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/** Offline verifier for Identity's one-use, mTLS-bound BFF-to-Assistant assertion. */
final class CallerAssertionVerifier {
    static final String TYPE = "jarvis-delegation+jwt";
    private static final String BFF = "nextjs-bff";
    private static final String ASSISTANT = "assistant-conversation";

    /** Must be populated only by the directly owned, client-authenticated TLS connector. */
    record VerifiedPeer(String service, String thumbprint, Instant certificateExpiry) {
        VerifiedPeer {
            if (!BFF.equals(service) || thumbprint == null
                    || !thumbprint.matches("[A-Za-z0-9_-]{43}") || certificateExpiry == null) {
                throw new IllegalArgumentException("Invalid verified peer");
            }
        }
    }

    record Assertion(UUID id, UUID subject, UUID session, UUID resource, String operation,
                     String client, Instant expires) {}

    @FunctionalInterface
    interface ReplayAudit {
        /** Atomically records the assertion ID and required safe audit metadata; false means replay. */
        boolean consume(Assertion assertion, Instant usedAt);
    }

    @FunctionalInterface
    interface CurrentAuthorization {
        boolean permits(Assertion assertion);
    }

    @FunctionalInterface
    interface PeerSource {
        /** Adapter supplied only by a directly owned TLS connector with mandatory client verification. */
        VerifiedPeer verifiedClient(HttpServletRequest request);
    }

    /** HTTP ingress adapter. No user or peer identity is read from caller-controlled identity headers. */
    static final class Ingress implements ConversationController.VerifiedCaller {
        private final CallerAssertionVerifier verifier;
        private final PeerSource peers;

        Ingress(CallerAssertionVerifier verifier, PeerSource peers) {
            this.verifier = Objects.requireNonNull(verifier);
            this.peers = Objects.requireNonNull(peers);
        }

        @Override
        public Conversations.Actor resolve(HttpServletRequest request, String operation, UUID resource) {
            try {
                if (request == null || !request.isSecure()) {
                    return null;
                }
                var authorization = Collections.list(request.getHeaders("Authorization"));
                if (authorization.size() != 1 || !authorization.getFirst().matches("Bearer [A-Za-z0-9._-]{1,4096}")) {
                    return null;
                }
                var peer = peers.verifiedClient(request);
                return verifier.verify(authorization.getFirst().substring(7), peer, operation, resource);
            } catch (RuntimeException denied) {
                return null;
            }
        }
    }

    private final String issuer;
    private final Instant trustExpiry;
    private final Clock clock;
    private final ReplayAudit replayAudit;
    private final CurrentAuthorization currentAuthorization;
    private final Set<String> clients;
    private final Set<String> operations;
    private final Set<String> keyIds;
    private final NimbusJwtDecoder decoder;

    CallerAssertionVerifier(String issuer, Instant trustExpiry, List<RSAKey> keys, Set<String> clients,
                            Set<String> operations, Clock clock, CurrentAuthorization currentAuthorization, ReplayAudit replayAudit) {
        this.issuer = Objects.requireNonNull(issuer);
        this.trustExpiry = Objects.requireNonNull(trustExpiry);
        this.clock = Objects.requireNonNull(clock);
        this.replayAudit = Objects.requireNonNull(replayAudit);
        this.currentAuthorization = Objects.requireNonNull(currentAuthorization);
        this.clients = Set.copyOf(clients);
        this.operations = Set.copyOf(operations);
        if (!validIssuer(issuer) || !clock.instant().isBefore(trustExpiry)
                || this.clients.isEmpty() || this.operations.isEmpty()
                || this.clients.stream().anyMatch(v -> !v.matches("[a-z][a-z0-9._-]{0,79}"))
                || this.operations.stream().anyMatch(v -> !v.matches("[a-z][a-z0-9._-]{0,79}"))) {
            throw new IllegalArgumentException("Invalid caller assertion trust");
        }
        var ids = new java.util.HashSet<String>();
        if (keys.isEmpty() || keys.size() > 3 || keys.stream().anyMatch(key -> key.isPrivate() || key.size() < 2048
                || !KeyUse.SIGNATURE.equals(key.getKeyUse()) || !JWSAlgorithm.RS256.equals(key.getAlgorithm())
                || key.getKeyOperations() != null || key.getKeyID() == null
                || !key.getKeyID().matches("[a-z][a-z0-9._-]{0,79}") || !ids.add(key.getKeyID()))) {
            throw new IllegalArgumentException("Invalid caller assertion keys");
        }
        keyIds = Set.copyOf(ids);
        var jwks = new JWKSet(List.copyOf(keys));
        decoder = NimbusJwtDecoder.withJwkSource((selector, context) -> selector.select(jwks))
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .jwtProcessorCustomizer(processor -> processor.setJWSTypeVerifier(
                        new DefaultJOSEObjectTypeVerifier<>(new JOSEObjectType(TYPE))))
                .build();
        decoder.setJwtValidator(jwt -> OAuth2TokenValidatorResult.success());
    }

    Conversations.Actor verify(String compact, VerifiedPeer peer, String operation, UUID resource) {
        try {
            Instant now = clock.instant();
            if (peer == null || !now.isBefore(trustExpiry) || !operations.contains(operation)
                    || resource == null || resource.version() != 4 || resource.variant() != 2
                    || compact == null || compact.length() > 4096
                    || !compact.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")) {
                return null;
            }
            Jwt jwt = decoder.decode(compact);
            String kid = (String) jwt.getHeaders().get("kid");
            Object scope = jwt.getClaims().get("scope");
            Object client = jwt.getClaims().get("client_id");
            Instant issued = jwt.getIssuedAt();
            Instant expires = jwt.getExpiresAt();
            if (!jwt.getHeaders().keySet().equals(Set.of("alg", "typ", "kid"))
                    || !TYPE.equals(jwt.getHeaders().get("typ")) || !keyIds.contains(kid)
                    || !issuer.equals(jwt.getClaims().get("iss"))
                    || !List.of(ASSISTANT).equals(jwt.getAudience())
                    || !Map.of("sub", BFF).equals(jwt.getClaims().get("act"))
                    || !Map.of("x5t#S256", peer.thumbprint()).equals(jwt.getClaims().get("cnf"))
                    || !operation.equals(scope) || !resource.toString().equals(jwt.getClaimAsString("resource"))
                    || !(client instanceof String clientId) || !clients.contains(clientId)
                    || !isUuid4(jwt.getSubject()) || !isUuid4(jwt.getClaimAsString("sid"))
                    || !isUuid4(jwt.getId()) || issued == null || !issued.equals(jwt.getNotBefore())
                    || issued.isAfter(now) || expires == null || !expires.isAfter(now)
                    || expires.isAfter(issued.plusSeconds(60)) || expires.isAfter(trustExpiry)
                    || expires.isAfter(peer.certificateExpiry())) {
                return null;
            }
            var assertion = new Assertion(UUID.fromString(jwt.getId()), UUID.fromString(jwt.getSubject()),
                    UUID.fromString(jwt.getClaimAsString("sid")), resource, operation, clientId, expires);
            if (!currentAuthorization.permits(assertion)) return null;
            var usedAt = clock.instant();
            if (!usedAt.isBefore(assertion.expires()) || !replayAudit.consume(assertion, usedAt)
                    || !clock.instant().isBefore(assertion.expires())) {
                return null;
            }
            return new Conversations.Actor(assertion.subject(), BFF, assertion);
        } catch (RuntimeException denied) {
            return null;
        }
    }

    private static boolean isUuid4(String value) {
        try {
            UUID id = UUID.fromString(value);
            return id.version() == 4 && id.variant() == 2 && id.toString().equals(value);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean validIssuer(String value) {
        try {
            var uri = URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null
                    && uri.getRawQuery() == null && uri.getRawFragment() == null;
        } catch (RuntimeException invalid) {
            return false;
        }
    }
}
