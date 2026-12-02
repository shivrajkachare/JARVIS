package com.jarvis.identity.oauth;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/** Explicit, local trust with no issuer discovery or key generation. */
final class AccessTokens {
    static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final Duration SKEW = Duration.ofSeconds(15);
    private static final String TYPE = "at+jwt";

    private final String issuer;
    private final String audience;
    private final Clock clock;
    private final NimbusJwtDecoder decoder;
    private final Set<String> keyIds;

    AccessTokens(String issuer, String audience, List<RSAKey> trust, Clock clock) {
        if (!OAuthClients.isHttpsUri(issuer) || URI.create(issuer).getRawQuery() != null
                || !OAuthClients.isIdentifier(audience)) {
            throw new IllegalArgumentException("Invalid token trust configuration");
        }
        this.issuer = issuer;
        this.audience = audience;
        this.clock = Objects.requireNonNull(clock);
        var keys = List.copyOf(trust);
        var ids = new HashSet<String>();
        if (keys.isEmpty() || keys.size() > 3 || keys.stream().anyMatch(key -> key.isPrivate()
                || key.size() < 2048 || !KeyUse.SIGNATURE.equals(key.getKeyUse())
                || !JWSAlgorithm.RS256.equals(key.getAlgorithm())
                || key.getKeyOperations() != null
                || !OAuthClients.isIdentifier(key.getKeyID()) || !ids.add(key.getKeyID()))) {
            throw new IllegalArgumentException("Invalid token verification keys");
        }
        keyIds = Set.copyOf(ids);
        var jwks = new JWKSet(List.copyOf(keys));
        decoder = NimbusJwtDecoder.withJwkSource((selector, context) -> selector.select(jwks))
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .jwtProcessorCustomizer(processor -> processor.setJWSTypeVerifier(
                        new DefaultJOSEObjectTypeVerifier<>(new JOSEObjectType(TYPE))))
                .build();
        // Apply the same injected clock and bounded skew to all access-token time claims.
        decoder.setJwtValidator(jwt -> OAuth2TokenValidatorResult.success());
    }

    String audience() {
        return audience;
    }

    String issuer() {
        return issuer;
    }

    void requireSigningKey(String keyId) {
        if (!OAuthClients.isIdentifier(keyId) || !keyIds.contains(keyId)) {
            throw new IllegalArgumentException("Missing trusted signing key");
        }
    }

    Jwt issue(JwtEncoder encoder, String keyId, UUID subject, String client, Set<String> scopes, UUID session,
              Instant sessionExpiry) {
        requireSigningKey(keyId);
        if (subject.version() != 4 || subject.variant() != 2
                || !OAuthClients.isIdentifier(client) || !OAuthClients.validScopes(scopes)
                || session == null || !isUuid(session.toString())) {
            throw new IllegalArgumentException("Invalid token issuance context");
        }
        var current = clock.instant();
        var now = current.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var expiry = Sessions.min(now.plus(LIFETIME), sessionExpiry.truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        if (!current.isBefore(expiry)) {
            throw new org.springframework.security.oauth2.jwt.JwtEncodingException("Session validity exhausted");
        }
        var claims = JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience))
                .subject(subject.toString()).issuedAt(now).notBefore(now).expiresAt(expiry)
                .id(UUID.randomUUID().toString()).claim("client_id", client).claim("sid", session.toString())
                .claim("scope", String.join(" ", scopes.stream().sorted().toList())).build();
        var header = JwsHeader.with(SignatureAlgorithm.RS256).type(TYPE).keyId(keyId).build();
        var signed = encoder.encode(JwtEncoderParameters.from(header, claims));
        var verified = verify(signed.getTokenValue(), client, scopes, scopes);
        if (!claims.getSubject().equals(verified.getSubject()) || !claims.getId().equals(verified.getId())
                || !session.toString().equals(verified.getClaimAsString("sid")) || !expiry.equals(verified.getExpiresAt())
                || !keyId.equals(verified.getHeaders().get("kid"))) {
            throw new org.springframework.security.oauth2.jwt.JwtEncodingException("Unexpected signed token");
        }
        return verified;
    }

    Jwt verify(String compact, String client, Set<String> allowedScopes, Set<String> requiredScopes) {
        if (!OAuthClients.isIdentifier(client) || !OAuthClients.validScopes(allowedScopes)
                || !allowedScopes.containsAll(requiredScopes)) {
            throw new IllegalArgumentException("Invalid token verification policy");
        }
        if (compact == null || compact.length() > 8192) {
            throw new org.springframework.security.oauth2.jwt.BadJwtException("Invalid access token");
        }
        Jwt jwt = decoder.decode(compact);
        if (!valid(jwt, client, allowedScopes, requiredScopes)) {
            throw new org.springframework.security.oauth2.jwt.BadJwtException("Invalid access token claims");
        }
        return jwt;
    }

    private boolean valid(Jwt jwt, String client, Set<String> allowed, Set<String> required) {
        var now = clock.instant();
        var iat = jwt.getIssuedAt();
        var exp = jwt.getExpiresAt();
        var nbf = jwt.getNotBefore();
        Object scope = jwt.getClaims().get("scope");
        if (!TYPE.equals(jwt.getHeaders().get("typ")) || !(jwt.getHeaders().get("kid") instanceof String kid)
                || !keyIds.contains(kid)
                || !issuer.equals(jwt.getClaims().get("iss")) || !List.of(audience).equals(jwt.getAudience())
                || !isUuid(jwt.getClaims().get("sub")) || !isUuid(jwt.getClaims().get("jti"))
                || !isUuid(jwt.getClaims().get("sid"))
                || !client.equals(jwt.getClaims().get("client_id")) || !(scope instanceof String value)
                || iat == null || exp == null || nbf == null || !exp.isAfter(iat)
                || nbf.isBefore(iat) || !exp.isAfter(nbf) || !exp.isAfter(now.minus(SKEW))
                || iat.isAfter(now.plus(SKEW)) || nbf.isAfter(now.plus(SKEW))
                || Duration.between(iat, exp).compareTo(LIFETIME) > 0) {
            return false;
        }
        var values = Arrays.asList(value.split(" ", -1));
        var scopes = new HashSet<>(values);
        return scopes.size() == values.size() && OAuthClients.validScopes(scopes)
                && allowed.containsAll(scopes) && scopes.containsAll(required);
    }

    static boolean isUuid(Object value) {
        return value instanceof String string
                && string.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    }
}
