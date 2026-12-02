package com.jarvis.conversation.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

class CallerAssertionVerifierTest {
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final UUID SUBJECT = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final UUID RESOURCE = UUID.randomUUID();
    private static final String ISSUER = "https://identity.jarvis.test";
    private static final String THUMBPRINT = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    @Test
    void acceptsOnlyPeerBoundScopedAudienceAndOneUseAssertion() throws Exception {
        var signer = new RSAKeyGenerator(2048).keyID("identity-a").keyUse(KeyUse.SIGNATURE)
                .algorithm(JWSAlgorithm.RS256).generate();
        var keys = new JWKSet(signer);
        var encoder = new NimbusJwtEncoder((selector, context) -> selector.select(keys));
        var used = ConcurrentHashMap.<UUID>newKeySet();
        var verifier = verifier(signer.toPublicJWK(), (assertion, at) -> used.add(assertion.id()));
        var peer = new CallerAssertionVerifier.VerifiedPeer("nextjs-bff", THUMBPRINT, NOW.plusSeconds(90));

        var valid = token(encoder, NOW, NOW.plusSeconds(45), "assistant-conversation", THUMBPRINT,
                "conversation.create", RESOURCE, SUBJECT, SESSION);
        var caller = verifier.verify(valid, peer, "conversation.create", RESOURCE);
        assertEquals(SUBJECT, caller.subject());
        assertEquals("nextjs-bff", caller.caller());
        assertNull(verifier.verify(valid, peer, "conversation.create", RESOURCE));

        assertNull(verifier.verify(token(encoder, NOW, NOW.plusSeconds(45), "other-service", THUMBPRINT,
                "conversation.create", RESOURCE, SUBJECT, SESSION), peer, "conversation.create", RESOURCE));
        assertNull(verifier.verify(token(encoder, NOW.minusSeconds(61), NOW.minusSeconds(1),
                "assistant-conversation", THUMBPRINT, "conversation.create", RESOURCE, SUBJECT, SESSION),
                peer, "conversation.create", RESOURCE));
        assertNull(verifier.verify(token(encoder, NOW, NOW.plusSeconds(45), "assistant-conversation",
                "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB", "conversation.create", RESOURCE, SUBJECT, SESSION),
                peer, "conversation.create", RESOURCE));
        assertNull(verifier.verify(valid, peer, "admin.execute", RESOURCE));
        assertNull(verifier.verify(valid, null, "conversation.create", RESOURCE));
        assertNull(verifier.verify(valid, peer, "conversation.create", UUID.randomUUID()));

        var ingressToken = token(encoder, NOW, NOW.plusSeconds(45), "assistant-conversation", THUMBPRINT,
                "conversation.create", RESOURCE, SUBJECT, SESSION);
        var ingress = new CallerAssertionVerifier.Ingress(verifier, request -> peer);
        var request = new MockHttpServletRequest("POST", "/api/v1/conversations");
        request.setSecure(true);
        request.addHeader("Authorization", "Bearer " + ingressToken);
        request.addHeader("X-User-Id", UUID.randomUUID());
        request.addHeader("X-Verified-Service", "task-automation");
        assertEquals(SUBJECT, ingress.resolve(request, "conversation.create", RESOURCE).subject());
        assertNull(ingress.resolve(request, "conversation.create", RESOURCE));
        var insecure = new MockHttpServletRequest("POST", "/api/v1/conversations");
        insecure.addHeader("Authorization", "Bearer " + ingressToken);
        assertNull(ingress.resolve(insecure, "conversation.create", RESOURCE));
        var noGrant = new MockHttpServletRequest("POST", "/api/v1/conversations");
        noGrant.setSecure(true);
        noGrant.addHeader("X-User-Id", SUBJECT);
        assertNull(ingress.resolve(noGrant, "conversation.create", RESOURCE));
    }

    @Test
    void missingTrustFailsClosed() throws Exception {
        var key = new RSAKeyGenerator(2048).keyID("identity-a").keyUse(KeyUse.SIGNATURE)
                .algorithm(JWSAlgorithm.RS256).generate();
        assertThrows(IllegalArgumentException.class, () -> new CallerAssertionVerifier(ISSUER,
                NOW.plusSeconds(60), List.of(), Set.of("next-bff"), Set.of("conversation.create"),
                Clock.fixed(NOW, ZoneOffset.UTC), (assertion, at) -> true));
        assertThrows(IllegalArgumentException.class, () -> verifier(key.toPublicJWK(), (assertion, at) -> true,
                NOW.minusSeconds(1)));
    }

    private static CallerAssertionVerifier verifier(RSAKey publicKey, CallerAssertionVerifier.ReplayAudit journal) {
        return verifier(publicKey, journal, NOW.plusSeconds(120));
    }

    private static CallerAssertionVerifier verifier(RSAKey publicKey, CallerAssertionVerifier.ReplayAudit journal,
                                                     Instant trustExpiry) {
        return new CallerAssertionVerifier(ISSUER, trustExpiry, List.of(publicKey), Set.of("next-bff"),
                Set.of("conversation.create"), Clock.fixed(NOW, ZoneOffset.UTC), journal);
    }

    private static String token(NimbusJwtEncoder encoder, Instant issued, Instant expires, String audience,
                                String thumbprint, String scope, UUID resource, UUID subject, UUID session) {
        var claims = JwtClaimsSet.builder().issuer(ISSUER).audience(List.of(audience)).id(UUID.randomUUID().toString())
                .subject(subject.toString()).issuedAt(issued).notBefore(issued).expiresAt(expires)
                .claim("sid", session.toString()).claim("act", Map.of("sub", "nextjs-bff"))
                .claim("scope", scope).claim("client_id", "next-bff").claim("resource", resource.toString())
                .claim("cnf", Map.of("x5t#S256", thumbprint)).build();
        return encoder.encode(JwtEncoderParameters.from(
                org.springframework.security.oauth2.jwt.JwsHeader.with(SignatureAlgorithm.RS256)
                        .type(CallerAssertionVerifier.TYPE).keyId("identity-a").build(), claims)).getTokenValue();
    }
}
