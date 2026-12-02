package com.jarvis.identity.oauth;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/** Pinned local public keys and strict typed claims, with no discovery or header-directed lookups. */
final class DelegationTrust {
    private final String issuer;
    private final Instant expires;
    private final Clock clock;
    private final Set<String> keyIds;
    private final NimbusJwtDecoder decoder;

    DelegationTrust(String issuer, List<RSAKey> trust, Instant expires, Clock clock) {
        this.clock = Objects.requireNonNull(clock);
        this.expires = Objects.requireNonNull(expires);
        if (!OAuthClients.isHttpsUri(issuer) || URI.create(issuer).getRawQuery() != null
                || !clock.instant().isBefore(expires)) {
            throw new IllegalArgumentException("Invalid delegation trust configuration");
        }
        this.issuer = issuer;
        var keys = List.copyOf(trust);
        var ids = new HashSet<String>();
        if (keys.isEmpty() || keys.size() > 3 || keys.stream().anyMatch(key -> key.isPrivate() || key.size() < 2048
                || !KeyUse.SIGNATURE.equals(key.getKeyUse()) || !JWSAlgorithm.RS256.equals(key.getAlgorithm())
                || key.getKeyOperations() != null || !OAuthClients.isIdentifier(key.getKeyID())
                || !ids.add(key.getKeyID()))) {
            throw new IllegalArgumentException("Invalid delegation verification keys");
        }
        keyIds = Set.copyOf(ids);
        var jwks = new JWKSet(List.copyOf(keys));
        decoder = NimbusJwtDecoder.withJwkSource((selector, context) -> selector.select(jwks))
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .jwtProcessorCustomizer(processor -> processor.setJWSTypeVerifier(
                        new DefaultJOSEObjectTypeVerifier<>(new JOSEObjectType(ServiceDelegation.TYPE))))
                .build();
        decoder.setJwtValidator(jwt -> OAuth2TokenValidatorResult.success());
    }

    String issuer() { return issuer; }
    Instant expires() { return expires; }

    ServiceDelegation.Grant verify(String compact, VerifiedPeers.Peer peer, ServiceDelegation.Route route,
                                   UUID resource, String requiredKey) {
        if (compact == null || compact.length() > 4096 || !compact.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
                || resource == null || !AccessTokens.isUuid(resource.toString())) {
            throw ServiceDelegation.denied();
        }
        var jwt = decoder.decode(compact);
        var now = clock.instant();
        var issued = jwt.getIssuedAt();
        var expiry = jwt.getExpiresAt();
        Object kid = jwt.getHeaders().get("kid");
        Object client = jwt.getClaims().get("client_id");
        if (!jwt.getHeaders().keySet().equals(Set.of("alg", "typ", "kid"))
                || !ServiceDelegation.TYPE.equals(jwt.getHeaders().get("typ")) || !keyIds.contains(kid)
                || (requiredKey != null && !requiredKey.equals(kid))
                || !issuer.equals(jwt.getClaims().get("iss")) || !List.of(route.audience()).equals(jwt.getAudience())
                || !peer.service().equals(route.actor())
                || !Map.of("sub", peer.service()).equals(jwt.getClaims().get("act"))
                || !Map.of("x5t#S256", peer.thumbprint()).equals(jwt.getClaims().get("cnf"))
                || !route.operation().equals(jwt.getClaims().get("scope"))
                || !resource.toString().equals(jwt.getClaims().get("resource"))
                || !(client instanceof String clientId) || !OAuthClients.isIdentifier(clientId)
                || !AccessTokens.isUuid(jwt.getClaims().get("sub")) || !AccessTokens.isUuid(jwt.getClaims().get("sid"))
                || !AccessTokens.isUuid(jwt.getClaims().get("jti"))
                || issued == null || !issued.equals(jwt.getNotBefore()) || issued.isAfter(now)
                || expiry == null || !expiry.isAfter(now) || !expiry.isAfter(issued)
                || expiry.isAfter(issued.plus(ServiceDelegation.LIFETIME))
                || expiry.isAfter(expires) || expiry.isAfter(peer.expires())) {
            throw ServiceDelegation.denied();
        }
        return new ServiceDelegation.Grant(UUID.fromString(jwt.getId()), UUID.fromString(jwt.getSubject()),
                UUID.fromString(jwt.getClaimAsString("sid")), resource, route, clientId, expiry);
    }
}
