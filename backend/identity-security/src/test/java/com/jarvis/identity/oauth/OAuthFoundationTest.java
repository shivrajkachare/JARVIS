package com.jarvis.identity.oauth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

import static org.junit.jupiter.api.Assertions.*;

class OAuthFoundationTest {
    private static final String ISSUER = "https://identity.example.invalid";
    private static final String REDIRECT = "https://web.example.invalid/auth/callback";
    private static final String CLIENT = "next-bff";
    private static final String AUDIENCE = "assistant";
    private static final String KEY = "signing-a";
    private static final String SCOPE = "conversation.read";
    private static final Set<String> SCOPES = Set.of(SCOPE);
    private static final String VERIFIER = "v".repeat(43);
    private static final UUID SUBJECT = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final Sessions.Policy SESSION_POLICY =
            new Sessions.Policy(Duration.ofDays(7), Duration.ofDays(1), Duration.ofHours(12));
    private static RSAKey signingKey;
    private static RSAKey otherKey;
    private static String challenge;
    private static String clientSecret;
    private static String clientVerifier;
    private static String otherSecret;
    private static String otherVerifier;

    private final TestClock clock = new TestClock();
    private final FixtureStore store = new FixtureStore();

    @BeforeAll
    static void fixtures() throws Exception {
        signingKey = key(KEY);
        otherKey = key("signing-b");
        challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
        clientSecret = UUID.randomUUID().toString();
        clientVerifier = "{bcrypt}" + new BCryptPasswordEncoder().encode(clientSecret);
        otherSecret = UUID.randomUUID().toString();
        otherVerifier = "{bcrypt}" + new BCryptPasswordEncoder().encode(otherSecret);
    }

    @Test
    void delegationBindsPeerResourceAudienceAndCurrentSessionAndConsumesOnce() throws Exception {
        var fixture = new SessionFixture();
        var current = sessions(fixture);
        var encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey)));
        var access = current.rotate(CLIENT, clientSecret, fixture.credential).orElseThrow().access().getTokenValue();
        String actor = "assistant-conversation";
        var route = new ServiceDelegation.Route(actor, "ai-intelligence", "generate");
        var otherRoute = new ServiceDelegation.Route(actor, "voice-processing", "generate");
        var resource = UUID.randomUUID();
        var authority = certificate(null, null, signingKey, true);
        var leaf = certificate(authority, actor, otherKey, false);
        var request = tlsRequest(leaf);
        var forged = new org.springframework.mock.web.MockHttpServletRequest();
        forged.setSecure(true);
        forged.addHeader("X-Forwarded-Client-Cert", actor);
        forged.addHeader("X-Service-Identity", actor);
        var deadline = clock.now.plusSeconds(120);
        var peers = new VerifiedPeers(List.of(authority), java.util.Map.of("urn:jarvis:service:" + actor, actor),
                deadline, clock);
        var trust = new DelegationTrust(ISSUER, List.of(signingKey.toPublicJWK()), deadline, clock);
        var issued = new ArrayList<ServiceDelegation.Grant>();
        var used = java.util.concurrent.ConcurrentHashMap.<UUID>newKeySet();
        var failAudit = new java.util.concurrent.atomic.AtomicBoolean();
        var journal = new ServiceDelegation.Journal() {
            @Override public void issued(ServiceDelegation.Grant grant) {
                if (failAudit.get()) { throw new IllegalStateException(); }
                issued.add(grant);
            }
            @Override public boolean useOnce(ServiceDelegation.Grant grant, Instant now) {
                return !failAudit.get() && used.add(grant.id());
            }
        };
        var rule = new ServiceDelegation.Rule(Set.of(CLIENT), SCOPE);
        var delegation = new ServiceDelegation(peers, trust, java.util.Map.of(route, rule, otherRoute, rule),
                current, journal, clock);
        assertThrows(IllegalArgumentException.class, () -> new ServiceDelegation.Route("ai-intelligence",
                actor, "generate"));
        assertTrue(delegation.issue(forged, route, resource, access, CLIENT, encoder, KEY).isEmpty());
        assertTrue(delegation.issue(request, route, resource, null, CLIENT, encoder, KEY).isEmpty());
        assertTrue(delegation.issue(request, route, resource, access, "other-bff", encoder, KEY).isEmpty());
        failAudit.set(true);
        assertTrue(delegation.issue(request, route, resource, access, CLIENT, encoder, KEY).isEmpty());
        failAudit.set(false);
        var token = delegation.issue(request, route, resource, access, CLIENT, encoder, KEY).orElseThrow();
        assertEquals(SUBJECT, issued.getFirst().subject());
        assertEquals(SESSION, issued.getFirst().session());
        assertFalse(delegation.authorize(forged, token, route, resource, grant -> true));
        assertFalse(delegation.authorize(request, token, otherRoute, resource, grant -> true));
        assertFalse(delegation.authorize(request, token, route, UUID.randomUUID(), grant -> true));
        assertFalse(delegation.authorize(request, token, route, resource, grant -> false));
        assertFalse(delegation.authorize(request, access, route, resource, grant -> true));
        int signatureStart = token.lastIndexOf('.') + 1;
        String tampered = token.substring(0, signatureStart)
                + (token.charAt(signatureStart) == 'A' ? 'B' : 'A') + token.substring(signatureStart + 1);
        assertFalse(delegation.authorize(request, tampered, route, resource, grant -> true));
        var unknownKeyTrust = new DelegationTrust(ISSUER, List.of(otherKey.toPublicJWK()), deadline, clock);
        var unknownKeyReceiver = new ServiceDelegation(peers, unknownKeyTrust, java.util.Map.of(route, rule),
                current, journal, clock);
        assertFalse(unknownKeyReceiver.authorize(request, token, route, resource, grant -> true));
        var differentCertificate = certificate(authority, actor, otherKey, false);
        assertFalse(delegation.authorize(tlsRequest(differentCertificate), token, route, resource, grant -> true));
        failAudit.set(true);
        assertFalse(delegation.authorize(request, token, route, resource, grant -> true));
        failAudit.set(false);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> delegation.authorize(request, token, route, resource, grant -> true));
            var second = executor.submit(() -> delegation.authorize(request, token, route, resource, grant -> true));
            assertNotEquals(first.get(5, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(5, java.util.concurrent.TimeUnit.SECONDS));
        }
        var outstanding = delegation.issue(request, route, resource, access, CLIENT, encoder, KEY).orElseThrow();
        fixture.permissions = Set.of();
        assertFalse(delegation.authorize(request, outstanding, route, resource, grant -> true));
        fixture.permissions = SCOPES;
        assertTrue(current.logout(access, CLIENT, SCOPES));
        assertFalse(delegation.authorize(request, outstanding, route, resource, grant -> true));
        clock.now = issued.getLast().expires();
        assertThrows(SecurityException.class,
                () -> trust.verify(outstanding, peers.client(request), route, resource, null));
        clock.now = deadline;
        assertThrows(SecurityException.class, () -> peers.client(request));
    }

    @Test
    void peerTrustRejectsUnknownChainWrongIdentityAndExpiredCertificate() throws Exception {
        String actor = "assistant-conversation";
        var ca = certificate(null, null, signingKey, true);
        var otherCa = certificate(null, null, otherKey, true);
        var peers = new VerifiedPeers(List.of(ca), java.util.Map.of("urn:jarvis:service:" + actor, actor),
                clock.now.plusSeconds(600), clock);
        var leaf = certificate(ca, actor, otherKey, false);
        assertEquals(actor, peers.client(tlsRequest(leaf)).service());
        assertThrows(SecurityException.class, () -> peers.client(tlsRequest(ca)));
        assertThrows(SecurityException.class, () -> peers.client(tlsRequest(
                certificate(ca, "task-automation", otherKey, false))));
        assertThrows(SecurityException.class, () -> peers.client(tlsRequest(
                certificate(otherCa, actor, signingKey, false))));
        clock.now = leaf.getNotAfter().toInstant();
        assertThrows(SecurityException.class, () -> peers.client(tlsRequest(leaf)));
    }

    private org.springframework.mock.web.MockHttpServletRequest tlsRequest(java.security.cert.X509Certificate leaf) {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setSecure(true);
        request.setAttribute("jakarta.servlet.request.X509Certificate", new java.security.cert.X509Certificate[] {leaf});
        return request;
    }

    private java.security.cert.X509Certificate certificate(java.security.cert.X509Certificate ca, String service,
            RSAKey key, boolean authority) throws Exception {
        var signature = new org.bouncycastle.asn1.x509.AlgorithmIdentifier(
                org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers.sha256WithRSAEncryption,
                org.bouncycastle.asn1.DERNull.INSTANCE);
        var name = new org.bouncycastle.asn1.x500.X500Name("CN=offline-" + key.getKeyID());
        var tbs = new org.bouncycastle.asn1.x509.V3TBSCertificateGenerator();
        tbs.setSerialNumber(new org.bouncycastle.asn1.ASN1Integer(new java.math.BigInteger(
                UUID.randomUUID().toString().replace("-", ""), 16)));
        tbs.setSignature(signature);
        tbs.setIssuer(ca == null ? name : org.bouncycastle.asn1.x500.X500Name.getInstance(
                ca.getSubjectX500Principal().getEncoded()));
        tbs.setStartDate(new org.bouncycastle.asn1.x509.Time(java.util.Date.from(clock.now.minusSeconds(300))));
        tbs.setEndDate(new org.bouncycastle.asn1.x509.Time(java.util.Date.from(clock.now.plusSeconds(authority ? 900 : 300))));
        tbs.setSubject(name);
        tbs.setSubjectPublicKeyInfo(org.bouncycastle.asn1.x509.SubjectPublicKeyInfo.getInstance(
                key.toRSAPublicKey().getEncoded()));
        var extensions = new org.bouncycastle.asn1.x509.ExtensionsGenerator();
        extensions.addExtension(org.bouncycastle.asn1.x509.Extension.basicConstraints, true,
                new org.bouncycastle.asn1.x509.BasicConstraints(authority));
        extensions.addExtension(org.bouncycastle.asn1.x509.Extension.keyUsage, true,
                new org.bouncycastle.asn1.x509.KeyUsage(authority
                        ? org.bouncycastle.asn1.x509.KeyUsage.keyCertSign
                        : org.bouncycastle.asn1.x509.KeyUsage.digitalSignature));
        if (!authority) {
            extensions.addExtension(org.bouncycastle.asn1.x509.Extension.extendedKeyUsage, false,
                    new org.bouncycastle.asn1.x509.ExtendedKeyUsage(org.bouncycastle.asn1.x509.KeyPurposeId.id_kp_clientAuth));
            extensions.addExtension(org.bouncycastle.asn1.x509.Extension.subjectAlternativeName, false,
                    new org.bouncycastle.asn1.x509.GeneralNames(new org.bouncycastle.asn1.x509.GeneralName(
                            org.bouncycastle.asn1.x509.GeneralName.uniformResourceIdentifier,
                            "urn:jarvis:service:" + service)));
        }
        tbs.setExtensions(extensions.generate());
        var body = tbs.generateTBSCertificate();
        var signer = java.security.Signature.getInstance("SHA256withRSA");
        signer.initSign((ca == null ? key : (ca.getSubjectX500Principal().getName().equals("CN=offline-" + KEY)
                ? signingKey : otherKey)).toRSAPrivateKey());
        signer.update(body.getEncoded());
        var encoded = new org.bouncycastle.asn1.DERSequence(new org.bouncycastle.asn1.ASN1Encodable[] {
                body, signature, new org.bouncycastle.asn1.DERBitString(signer.sign())}).getEncoded();
        return (java.security.cert.X509Certificate) java.security.cert.CertificateFactory.getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(encoded));
    }

    @Test
    void clientPolicyAcceptsOnlyExplicitConfidentialCodeClients() {
        var good = registration(CLIENT, REDIRECT, AuthorizationGrantType.AUTHORIZATION_CODE);
        var repository = new OAuthClients(List.of(good)).repository();
        assertSame(good, repository.findByClientId(CLIENT));
        assertThrows(UnsupportedOperationException.class, () -> repository.save(good));
        for (String redirect : List.of("https://*.example.invalid/callback", "https://web.example.invalid/callback#x",
                "http://127.0.0.1/callback", "https://user@web.example.invalid/callback")) {
            assertThrows(IllegalArgumentException.class, () -> new OAuthClients(
                    List.of(registration(CLIENT, redirect, AuthorizationGrantType.AUTHORIZATION_CODE))));
        }
        assertThrows(IllegalArgumentException.class, () -> new OAuthClients(
                List.of(registration(CLIENT, REDIRECT, AuthorizationGrantType.CLIENT_CREDENTIALS))));
        assertThrows(IllegalArgumentException.class, () -> new OAuthClients(List.of(
                RegisteredClient.from(good).clientAuthenticationMethods(methods -> {
                    methods.clear();
                    methods.add(ClientAuthenticationMethod.NONE);
                }).build())));
        assertThrows(IllegalArgumentException.class, () -> new OAuthClients(List.of(good, good)));
    }

    @Test
    void bffHttpContractIssuesExchangesRefreshesAndChecksCurrentTrust() throws Exception {
        var sessionsFixture = new SessionFixture();
        var current = sessions(sessionsFixture);
        var encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey)));
        var authority = certificate(null, null, signingKey, true);
        var bff = certificate(authority, "nextjs-bff", otherKey, false);
        var assistant = certificate(authority, "assistant-conversation", otherKey, false);
        var deadline = clock.now.plusSeconds(120);
        var peers = new VerifiedPeers(List.of(authority), java.util.Map.of(
                "urn:jarvis:service:nextjs-bff", "nextjs-bff",
                "urn:jarvis:service:assistant-conversation", "assistant-conversation"), deadline, clock);
        var trust = new DelegationTrust(ISSUER, List.of(signingKey.toPublicJWK()), deadline, clock);
        var route = new ServiceDelegation.Route("nextjs-bff", "assistant-conversation", "conversation.list");
        var submit = new ServiceDelegation.Route("nextjs-bff", "assistant-conversation", "message.create");
        var generate = new ServiceDelegation.Route("assistant-conversation", "ai-intelligence", "generation.create");
        var issuedGrants = new ArrayList<ServiceDelegation.Grant>();
        var rule = new ServiceDelegation.Rule(Set.of(CLIENT), SCOPE);
        var delegation = new ServiceDelegation(peers, trust, java.util.Map.of(route, rule, submit, rule, generate, rule), current, new ServiceDelegation.Journal() {
                    @Override public void issued(ServiceDelegation.Grant grant) { issuedGrants.add(grant); }
                    @Override public boolean useOnce(ServiceDelegation.Grant grant, Instant at) { return false; }
                    @Override public java.util.Optional<ServiceDelegation.Grant> lookupIssued(UUID id) {
                        return issuedGrants.stream().filter(grant -> grant.id().equals(id)).findFirst();
                    }
                }, clock);
        var approved = new java.util.concurrent.atomic.AtomicBoolean();
        var controller = new IdentityHttp(new IdentityHttp.Bindings((request, authorization) ->
                approved.get() ? new IdentityHttp.ApprovedLogin(
                        new com.jarvis.identity.credential.PasswordAuthentication.VerifiedLogin(SUBJECT, 3),
                        clock.instant().minusSeconds(1)) : null, flow(), current, delegation, peers,
                encoder, KEY, ISSUER, CLIENT, SCOPES, Set.of("conversation.list", "message.create"), clock));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        var authorize = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/oauth2/authorize")
                .secure(true).param("response_type", "code").param("client_id", CLIENT)
                .param("redirect_uri", REDIRECT).param("state", "s".repeat(43)).param("scope", SCOPE)
                .param("code_challenge", challenge).param("code_challenge_method", "S256").param("audience", AUDIENCE);
        assertEquals(403, mvc.perform(authorize).andReturn().getResponse().getStatus());
        approved.set(true);
        var redirect = mvc.perform(authorize).andReturn().getResponse();
        assertEquals(303, redirect.getStatus());
        var location = org.springframework.web.util.UriComponentsBuilder.fromUriString(redirect.getHeader("Location"))
                .build().getQueryParams();
        assertEquals(ISSUER, location.getFirst("iss"));
        assertEquals("s".repeat(43), location.getFirst("state"));
        var credentials = "Basic " + java.util.Base64.getEncoder().encodeToString(
                (CLIENT + ":" + clientSecret).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        var exchange = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/oauth2/token")
                .secure(true).contentType("application/x-www-form-urlencoded").header("Authorization", credentials)
                .requestAttr("jakarta.servlet.request.X509Certificate", new java.security.cert.X509Certificate[] {bff})
                .param("grant_type", "authorization_code").param("code", location.getFirst("code"))
                .param("redirect_uri", REDIRECT).param("code_verifier", VERIFIER);
        var token = mvc.perform(exchange).andReturn().getResponse();
        assertEquals(200, token.getStatus(), token.getContentAsString());
        assertEquals("no-store", token.getHeader("Cache-Control"));
        assertEquals(400, mvc.perform(exchange).andReturn().getResponse().getStatus());

        var refresh = tlsRequest(bff);
        refresh.setContentType("application/x-www-form-urlencoded");
        refresh.addHeader("Authorization", credentials);
        refresh.setParameter("grant_type", "refresh_token");
        refresh.setParameter("refresh_token", sessionsFixture.credential);
        var rotated = controller.token(refresh);
        assertEquals(200, rotated.getStatusCode().value());
        var access = ((java.util.Map<?, ?>) rotated.getBody()).get("access_token");
        var call = tlsRequest(bff);
        call.addHeader("Authorization", "Bearer " + access);
        call.setParameter("operation", "conversation.list");
        assertEquals(204, controller.current(call).getStatusCode().value());
        var resource = UUID.randomUUID();
        call.setParameter("resource", resource.toString());
        assertEquals(200, controller.assertion(call).getStatusCode().value());
        var grant = issuedGrants.getFirst();
        var check = tlsRequest(assistant);
        check.setParameter("subject", grant.subject().toString());
        check.setParameter("session", grant.session().toString());
        check.setParameter("operation", "conversation.list");
        check.setParameter("client", CLIENT);
        check.setParameter("expires", Long.toString(grant.expires().getEpochSecond()));
        assertEquals(204, controller.assertionCurrent(check).getStatusCode().value());
        check.setAttribute("jakarta.servlet.request.X509Certificate", new java.security.cert.X509Certificate[] {bff});
        assertEquals(403, controller.assertionCurrent(check).getStatusCode().value());
        check.setAttribute("jakarta.servlet.request.X509Certificate", new java.security.cert.X509Certificate[] {assistant});
        var generation = tlsRequest(assistant);
        generation.setParameter("action", "issue");
        generation.setParameter("resource", resource.toString());
        generation.setParameter("grant", grant.id().toString());
        assertEquals(403, controller.generation(generation).getStatusCode().value());
        call.setParameter("operation", "message.create");
        assertEquals(200, controller.assertion(call).getStatusCode().value());
        generation.setParameter("grant", issuedGrants.getLast().id().toString());
        assertEquals(200, controller.generation(generation).getStatusCode().value());
        assertEquals(generate, issuedGrants.getLast().route());
        generation.setParameter("resource", UUID.randomUUID().toString());
        assertEquals(403, controller.generation(generation).getStatusCode().value());
        generation.setParameter("resource", resource.toString());
        generation.setParameter("action", "current");
        assertEquals(204, controller.generation(generation).getStatusCode().value());
        var logout = tlsRequest(bff);
        logout.addHeader("Authorization", "Bearer " + access);
        assertEquals(204, controller.logout(logout).getStatusCode().value());
        assertEquals(403, controller.generation(generation).getStatusCode().value());
        assertEquals(403, controller.assertionCurrent(check).getStatusCode().value());
        assertEquals(403, controller.assertion(call).getStatusCode().value());
    }

    @Test
    void validExchangeIssuesScopedTokenAndRejectsReplay() {
        var flow = flow();
        var issued = issue(flow, REDIRECT, SCOPES, challenge, "S256", AUDIENCE);
        String code = issued.getAuthorizationCode().getTokenValue();
        assertTrue("s".repeat(43).equals(issued.getState()));
        assertEquals(OAuthClients.CODE_LIFETIME, Duration.between(issued.getAuthorizationCode().getIssuedAt(),
                issued.getAuthorizationCode().getExpiresAt()));
        var exchange = redeem(flow, code);
        assertNull(exchange.tokens().getRefreshToken());
        assertFalse(exchange.toString().contains(exchange.refreshToken()));
        var verified = trust().verify(exchange.tokens().getAccessToken().getTokenValue(), CLIENT, SCOPES, SCOPES);
        assertEquals(SUBJECT.toString(), verified.getSubject());
        assertEquals(List.of(AuthorizationCodes.Event.CODE_ISSUED, AuthorizationCodes.Event.CODE_REDEEMED), store.audit);
        assertThrows(OAuth2AuthenticationException.class, () -> redeem(flow, code));
    }

    @Test
    void rejectsUnsafeAuthorizationRequestsBeforeIssuing() {
        var flow = flow();
        assertThrows(OAuth2AuthenticationException.class, () -> issue(flow, REDIRECT, SCOPES, null, "S256", AUDIENCE));
        assertThrows(OAuth2AuthenticationException.class, () -> issue(flow, REDIRECT, SCOPES, challenge, "plain", AUDIENCE));
        assertThrows(OAuth2AuthenticationException.class, () -> issue(flow, REDIRECT + "/", SCOPES, challenge, "S256", AUDIENCE));
        assertThrows(OAuth2AuthenticationException.class, () -> issue(flow, REDIRECT, Set.of("admin"), challenge, "S256", AUDIENCE));
        assertThrows(OAuth2AuthenticationException.class, () -> issue(flow, REDIRECT, SCOPES, challenge, "S256", "other"));
        assertThrows(OAuth2AuthenticationException.class, () -> flow.issue(
                UsernamePasswordAuthenticationToken.unauthenticated(SUBJECT.toString(), null), 3, clock.instant(),
                ISSUER + "/oauth2/authorize", CLIENT, REDIRECT, "s".repeat(43), SCOPES, challenge, "S256", AUDIENCE));
        assertTrue(store.audit.isEmpty());
    }

    @Test
    void rejectsWrongClientCallbackSecretOrVerifier() {
        var flow = flow();
        String code = code(flow);
        assertThrows(OAuth2AuthenticationException.class, () -> flow.redeem(CLIENT, clientSecret, code, REDIRECT, null));
        assertThrows(OAuth2AuthenticationException.class, () -> flow.redeem(CLIENT, clientSecret, code, REDIRECT, "x".repeat(43)));
        assertThrows(OAuth2AuthenticationException.class, () -> flow.redeem(CLIENT, "x".repeat(43), code, REDIRECT, VERIFIER));
        assertThrows(OAuth2AuthenticationException.class, () -> flow.redeem(CLIENT, clientSecret, code, REDIRECT + "/", VERIFIER));
        assertThrows(OAuth2AuthenticationException.class, () -> flow.redeem(CLIENT, clientSecret, code,
                REDIRECT + "-second", VERIFIER));
        assertThrows(OAuth2AuthenticationException.class, () -> flow.redeem("other-bff", otherSecret, code, REDIRECT, VERIFIER));
        assertEquals(1, store.audit.size());
        assertNotNull(redeem(flow, code));
    }

    @Test
    void rejectsExpiredDisabledStaleAndNoLongerApprovedGrants() {
        var flow = flow();
        String code = code(flow);
        store.active = false;
        assertThrows(OAuth2AuthenticationException.class, () -> redeem(flow, code));
        store.active = true;
        store.revision++;
        assertThrows(OAuth2AuthenticationException.class, () -> redeem(flow, code));
        store.revision--;
        store.approvedScopes = Set.of();
        assertThrows(OAuth2AuthenticationException.class, () -> redeem(flow, code));
        store.approvedScopes = SCOPES;
        clock.now = clock.now.plusSeconds(65);
        assertThrows(OAuth2AuthenticationException.class, () -> redeem(flow, code));
        assertEquals(1, store.audit.size());
    }

    @Test
    void simulatedRequiredAuditFailureWithholdsResultsAndRollsBackState() {
        var flow = flow();
        store.failAudit = true;
        assertThrows(IllegalStateException.class, () -> code(flow));
        assertTrue(store.authorizations.isEmpty());
        store.failAudit = false;
        String code = code(flow);
        store.failAudit = true;
        assertThrows(IllegalStateException.class, () -> redeem(flow, code));
        assertEquals(List.of(AuthorizationCodes.Event.CODE_ISSUED), store.audit);
        store.failAudit = false;
        assertNotNull(redeem(flow, code));
    }

    @Test
    void jdbcStoresOnlyDigestAndConsumesOnceWithRequiredAudit() {
        var clientPolicy = new OAuthClients(List.of(registration(CLIENT, REDIRECT, AuthorizationGrantType.AUTHORIZATION_CODE)));
        var sql = new CodeSql();
        var trust = trust();
        var flow = new AuthorizationCodes(clientPolicy,
                new JdbcAuthorizationCodes(new OAuthDatabase(sql, sql), clientPolicy, trust, clock, SESSION_POLICY),
                trust, new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey))), KEY, clock);
        String code = code(flow);
        assertTrue(java.util.Arrays.equals(TokenDigests.lookup(code), (byte[]) sql.insert[1]));
        assertFalse(java.util.Arrays.asList(sql.insert).contains(code));
        sql.failAudit = true;
        var failure = assertThrows(IllegalStateException.class, () -> redeem(flow, code));
        assertNull(failure.getCause());
        assertFalse(sql.consumed);
        assertNull(sql.sessionRow);
        assertNull(sql.refreshDigest);
        assertTrue(sql.refreshRows.isEmpty());
        assertTrue(sql.sessionAudit.isEmpty());
        sql.failAudit = false;
        sql.failSessionAudit = true;
        assertThrows(IllegalStateException.class, () -> redeem(flow, code));
        assertFalse(sql.consumed);
        assertNull(sql.sessionRow);
        assertTrue(sql.refreshRows.isEmpty());
        assertEquals(List.of("CODE_ISSUED"), sql.audit);
        sql.failSessionAudit = false;
        var result = redeem(flow, code);
        assertTrue(java.util.Arrays.equals(TokenDigests.lookup(result.refreshToken()), sql.refreshDigest));
        assertTrue(sql.consumed);
        assertThrows(OAuth2AuthenticationException.class, () -> redeem(flow, code));
        assertEquals(List.of("CODE_ISSUED", "CODE_REDEEMED"), sql.audit);
        var sessions = new Sessions(SESSION_POLICY, clientPolicy, trust,
                new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey))), KEY, clock,
                new JdbcSessions(new OAuthDatabase(sql, sql)));
        var rotated = sessions.rotate(CLIENT, clientSecret, result.refreshToken()).orElseThrow();
        assertTrue(java.util.Arrays.equals(TokenDigests.lookup(rotated.refreshToken()), sql.refreshDigest));
        assertTrue(sessions.rotate(CLIENT, clientSecret, result.refreshToken()).isEmpty());
        assertNotNull(sql.sessionRevoked);
        assertTrue(sessions.rotate(CLIENT, clientSecret, rotated.refreshToken()).isEmpty());
        assertEquals(List.of("SESSION_CREATED", "REFRESH_ROTATED", "REFRESH_REUSED"), sql.sessionAudit);
    }

    @Test
    void refreshRotationRejectsOtherClientsAndCommitsRevocationOnReuse() {
        var fixture = new SessionFixture();
        var sessions = sessions(fixture);
        String original = fixture.credential;
        assertTrue(sessions.rotate("other-bff", otherSecret, original).isEmpty());
        assertTrue(sessions.rotate(CLIENT, otherSecret, original).isEmpty());
        assertTrue(fixture.events.isEmpty());
        var rotated = sessions.rotate(CLIENT, clientSecret, original).orElseThrow();
        assertFalse(rotated.toString().contains(rotated.refreshToken()));
        assertTrue(!original.equals(rotated.refreshToken()));
        assertTrue(sessions.authorizes(rotated.access().getTokenValue(), CLIENT, SCOPES, SCOPE, SUBJECT::equals));
        assertTrue(sessions.rotate("other-bff", otherSecret, original).isEmpty());
        assertNull(fixture.state.revoked());
        assertTrue(sessions.rotate(CLIENT, clientSecret, original).isEmpty());
        assertNotNull(fixture.state.revoked());
        assertTrue(sessions.rotate(CLIENT, clientSecret, rotated.refreshToken()).isEmpty());
        assertFalse(sessions.authorizes(rotated.access().getTokenValue(), CLIENT, SCOPES, SCOPE, SUBJECT::equals));
        assertEquals(List.of(Sessions.Event.REFRESH_ROTATED, Sessions.Event.REFRESH_REUSED), fixture.events);
    }

    @Test
    void simulatedConcurrentRefreshHasOneSuccessAndRevokesFamily() throws Exception {
        var fixture = new SessionFixture();
        var sessions = sessions(fixture);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            java.util.concurrent.Callable<Boolean> request = () -> {
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                return sessions.rotate(CLIENT, clientSecret, fixture.credential).isPresent();
            };
            var first = executor.submit(request);
            var second = executor.submit(request);
            assertNotEquals(first.get(5, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(5, java.util.concurrent.TimeUnit.SECONDS));
        }
        assertNotNull(fixture.state.revoked());
        assertEquals(List.of(Sessions.Event.REFRESH_ROTATED, Sessions.Event.REFRESH_REUSED), fixture.events);
    }

    @Test
    void refreshAuditFailureRollsBackAndAmbiguousCommitIsNeverRetried() {
        var fixture = new SessionFixture();
        var sessions = sessions(fixture);
        fixture.failAudit = true;
        assertThrows(IllegalStateException.class, () -> sessions.rotate(CLIENT, clientSecret, fixture.credential));
        assertTrue(fixture.events.isEmpty());
        fixture.failAudit = false;
        fixture.loseCommit = true;
        assertThrows(IllegalStateException.class, () -> sessions.rotate(CLIENT, clientSecret, fixture.credential));
        assertEquals(2, fixture.attempts);
        assertEquals(List.of(Sessions.Event.REFRESH_ROTATED), fixture.events);
        fixture.loseCommit = false;
        fixture.failAudit = true;
        assertThrows(IllegalStateException.class, () -> sessions.rotate(CLIENT, clientSecret, fixture.credential));
        assertNull(fixture.state.revoked());
        fixture.failAudit = false;
        assertTrue(sessions.rotate(CLIENT, clientSecret, fixture.credential).isEmpty());
        assertNotNull(fixture.state.revoked());
    }

    @Test
    void expiryDisablementRevisionChangesAndPermissionRemovalDenyCurrentAccess() {
        var fixture = new SessionFixture();
        var sessions = sessions(fixture);
        var value = sessions.rotate(CLIENT, clientSecret, fixture.credential).orElseThrow();
        String access = value.access().getTokenValue();
        assertFalse(sessions.authorizes(access, CLIENT, SCOPES, SCOPE, subject -> false));
        fixture.permissions = Set.of();
        assertFalse(sessions.authorizes(access, CLIENT, SCOPES, SCOPE, subject -> true));
        assertTrue(sessions.rotate(CLIENT, clientSecret, value.refreshToken()).isEmpty());
        fixture.permissions = SCOPES;
        fixture.loseCommit = true;
        assertFalse(sessions.authorizes(access, CLIENT, SCOPES, SCOPE, subject -> true));
        fixture.loseCommit = false;
        fixture.revision = 4L;
        assertFalse(sessions.authorizes(access, CLIENT, SCOPES, SCOPE, subject -> true));
        assertTrue(sessions.rotate(CLIENT, clientSecret, value.refreshToken()).isEmpty());
        fixture.revision = null;
        assertFalse(sessions.authorizes(access, CLIENT, SCOPES, SCOPE, subject -> true));
        assertTrue(sessions.rotate(CLIENT, clientSecret, value.refreshToken()).isEmpty());
        fixture.revision = 3L;
        clock.now = clock.now.plus(SESSION_POLICY.refresh());
        assertTrue(sessions.rotate(CLIENT, clientSecret, value.refreshToken()).isEmpty());
        assertFalse(sessions.expire(SUBJECT, SESSION));
        clock.now = clock.now.plus(SESSION_POLICY.idle());
        assertTrue(sessions.expire(SUBJECT, SESSION));
        assertEquals(Sessions.Event.SESSION_EXPIRED, fixture.events.getLast());
    }

    @Test
    void logoutAndAdministrativeRevocationRequireCurrentBoundSessionAndPermission() {
        var fixture = new SessionFixture();
        fixture.useAdminScope();
        var sessions = sessions(fixture);
        var allowed = fixture.state.scopes();
        var value = sessions.rotate(CLIENT, clientSecret, fixture.credential).orElseThrow();
        String access = value.access().getTokenValue();
        fixture.permissions = SCOPES;
        assertFalse(sessions.administrativelyRevoke(access, CLIENT, allowed, SUBJECT, SESSION));
        fixture.permissions = allowed;
        assertFalse(sessions.administrativelyRevoke(access, CLIENT, allowed, UUID.randomUUID(), SESSION));
        assertTrue(sessions.administrativelyRevoke(access, CLIENT, allowed, SUBJECT, SESSION));
        assertFalse(sessions.logout(access, CLIENT, allowed));
        assertEquals(Sessions.Event.SESSION_REVOKED, fixture.events.getLast());

        var logoutFixture = new SessionFixture();
        var logout = sessions(logoutFixture);
        String active = logout.rotate(CLIENT, clientSecret, logoutFixture.credential).orElseThrow().access().getTokenValue();
        assertTrue(logout.logout(active, CLIENT, SCOPES));
        assertFalse(logout.authorizes(active, CLIENT, SCOPES, SCOPE, subject -> true));
        assertEquals(Sessions.Event.SESSION_LOGOUT, logoutFixture.events.getLast());
    }

    private Sessions sessions(SessionFixture fixture) {
        var clients = new OAuthClients(List.of(registration(CLIENT, REDIRECT, AuthorizationGrantType.AUTHORIZATION_CODE),
                registration("other-bff", REDIRECT, AuthorizationGrantType.AUTHORIZATION_CODE)));
        return new Sessions(SESSION_POLICY, clients, trust(),
                new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey))), KEY, clock, fixture);
    }

    private final class SessionFixture implements Sessions.Transactions {
        private Sessions.State state = new Sessions.State(SESSION, UUID.randomUUID(), SUBJECT, 3, CLIENT,
                CLIENT, AUDIENCE, SCOPES, clock.now, clock.now, clock.now.plus(SESSION_POLICY.absolute()),
                clock.now.plus(SESSION_POLICY.idle()), null);
        private final Sessions.Renewal root = Sessions.newRefresh(SESSION_POLICY, clock.now, state.idleExpiry());
        private final String credential = root.value();
        private final java.util.Map<String, Sessions.Refresh> refreshes = new java.util.HashMap<>(
                java.util.Map.of(digestKey(TokenDigests.lookup(credential)), root.token()));
        private final List<Sessions.Event> events = new ArrayList<>();
        private Long revision = 3L;
        private Set<String> permissions = SCOPES;
        private boolean failAudit;
        private boolean loseCommit;
        private int attempts;

        void useAdminScope() {
            permissions = Set.of(SCOPE, Sessions.REVOKE_PERMISSION);
            state = new Sessions.State(state.id(), state.authorization(), state.account(), state.revision(),
                    state.registration(), state.client(), state.audience(), permissions, state.authenticated(), state.created(),
                    state.absoluteExpiry(), state.idleExpiry(), state.revoked());
        }

        @Override
        public synchronized <T> T refresh(byte[] digest, Function<Sessions.Work, T> operation) {
            attempts++;
            return execute(digestKey(digest), operation);
        }

        @Override
        public synchronized <T> T account(UUID subject, Function<Sessions.Work, T> operation) {
            return execute(null, operation);
        }

        @Override
        public synchronized <T> T administration(UUID actor, UUID subject, Function<Sessions.Work, T> operation) {
            return execute(null, operation);
        }

        private <T> T execute(String digest, Function<Sessions.Work, T> operation) {
            var prior = state;
            var before = new java.util.HashMap<>(refreshes);
            int eventsBefore = events.size();
            T result;
            try {
                result = operation.apply(new Sessions.Work() {
                    @Override public Long revision(UUID subject) { return SUBJECT.equals(subject) ? revision : null; }
                    @Override public Sessions.State session(UUID id) { return SESSION.equals(id) ? state : null; }
                    @Override public Sessions.State refreshSession() { return refreshes.containsKey(digest) ? state : null; }
                    @Override public Sessions.Refresh refresh() { return refreshes.get(digest); }
                    @Override public boolean permits(UUID subject, Set<String> values) {
                        return SUBJECT.equals(subject) && permissions.containsAll(values);
                    }
                    @Override public void consume(Sessions.Refresh token, Instant now) {
                        assertEquals(token, refreshes.get(digest));
                        assertNull(token.consumed());
                        refreshes.put(digest, new Sessions.Refresh(token.id(), token.issued(), token.expires(), now));
                    }
                    @Override public void successor(Sessions.State session, Sessions.Refresh token, byte[] hash,
                                                    UUID predecessor, Instant idle) {
                        assertEquals(predecessor, refreshes.get(digest).id());
                        assertNotNull(refreshes.get(digest).consumed());
                        refreshes.put(digestKey(hash), token);
                        state = updated(idle, null);
                    }
                    @Override public void revoke(Sessions.State session, Instant now) {
                        state = updated(state.idleExpiry(), now);
                    }
                    @Override public void audit(Sessions.Event event, UUID actor, Sessions.State session, UUID token,
                                                Instant now) {
                        if (failAudit) {
                            throw new IllegalStateException("Synthetic audit failure");
                        }
                        events.add(event);
                    }
                });
            } catch (RuntimeException failure) {
                state = prior;
                refreshes.clear();
                refreshes.putAll(before);
                events.subList(eventsBefore, events.size()).clear();
                throw failure;
            }
            if (loseCommit) {
                throw new IllegalStateException("Synthetic lost commit acknowledgement");
            }
            return result;
        }

        private Sessions.State updated(Instant idle, Instant revoked) {
            return new Sessions.State(state.id(), state.authorization(), state.account(), state.revision(),
                    state.registration(), state.client(), state.audience(), state.scopes(), state.authenticated(),
                    state.created(), state.absoluteExpiry(), idle, revoked);
        }
    }

    private static String digestKey(byte[] value) {
        return java.util.HexFormat.of().formatHex(value);
    }

    private static final class CodeSql extends org.springframework.jdbc.core.JdbcTemplate
            implements org.springframework.transaction.support.TransactionOperations {
        Object[] insert;
        boolean consumed;
        boolean failAudit;
        boolean failSessionAudit;
        byte[] refreshDigest;
        Object[] sessionRow;
        java.time.OffsetDateTime sessionRevoked;
        final java.util.Map<String, Object[]> refreshRows = new java.util.HashMap<>();
        final java.util.Map<UUID, Object> refreshConsumed = new java.util.HashMap<>();
        final List<String> audit = new ArrayList<>();
        final List<String> sessionAudit = new ArrayList<>();
        final List<String> locks = new ArrayList<>();

        @Override
        public synchronized <T> T execute(org.springframework.transaction.support.TransactionCallback<T> action) {
            var previous = insert;
            boolean previousConsumption = consumed;
            var previousRefresh = refreshDigest;
            var previousSession = sessionRow == null ? null : sessionRow.clone();
            var previousRevocation = sessionRevoked;
            var previousRows = new java.util.HashMap<>(refreshRows);
            var previousConsumed = new java.util.HashMap<>(refreshConsumed);
            int previousCodeAudit = audit.size();
            int previousSessionAudit = sessionAudit.size();
            locks.clear();
            try {
                return action.doInTransaction(new org.springframework.transaction.support.SimpleTransactionStatus());
            } catch (RuntimeException failure) {
                insert = previous;
                consumed = previousConsumption;
                refreshDigest = previousRefresh;
                sessionRow = previousSession;
                sessionRevoked = previousRevocation;
                refreshRows.clear();
                refreshRows.putAll(previousRows);
                refreshConsumed.clear();
                refreshConsumed.putAll(previousConsumed);
                audit.subList(previousCodeAudit, audit.size()).clear();
                sessionAudit.subList(previousSessionAudit, sessionAudit.size()).clear();
                throw failure;
            }
        }

        @Override
        public <T> List<T> query(String sql, org.springframework.jdbc.core.RowMapper<T> mapper, Object... args) {
            if (sql.contains("JOIN identity.oauth_refresh")) {
                return refreshRows.containsKey(digestKey((byte[]) args[0]))
                        ? map(mapper, java.util.Map.of(1, SUBJECT, 2, sessionRow[0])) : List.of();
            }
            if (sql.contains("SELECT account_id FROM identity.oauth_session")) {
                return sessionRow[0].equals(args[0]) ? map(mapper, java.util.Map.of(1, SUBJECT)) : List.of();
            }
            if (sql.contains("identity.oauth_session WHERE")) {
                assertEquals(List.of("account", "credential"), locks);
                locks.add("session");
                var row = new java.util.HashMap<>(named(sessionRow, List.of("session_id", "authorization_id",
                        "account_id", "credential_revision", "registration_id", "client_id", "audience", "scopes",
                        "authenticated_at", "created_at", "absolute_expiry", "idle_expiry")));
                row.put("revoked_at", sessionRevoked);
                return map(mapper, row);
            }
            if (sql.contains("FROM identity.oauth_refresh")) {
                assertEquals(List.of("account", "credential", "session"), locks);
                locks.add("refresh");
                var token = refreshRows.get(digestKey((byte[]) args[1]));
                var row = new java.util.HashMap<>(named(token, List.of("token_id", "token_digest", "session_id",
                        "predecessor_id", "issued_at", "expires_at")));
                row.put("consumed_at", refreshConsumed.get(token[0]));
                return map(mapper, row);
            }
            if (sql.contains("SELECT account_id FROM identity.oauth_code")) {
                assertArrayEquals((byte[]) insert[1], (byte[]) args[0]);
                return map(mapper, java.util.Map.of(1, SUBJECT));
            }
            if (sql.contains("SELECT account_status")) {
                locks.add("account");
                return map(mapper, java.util.Map.of(1, "ACTIVE"));
            }
            if (sql.contains("SELECT credential_revision")) {
                assertEquals(List.of("account"), locks);
                locks.add("credential");
                return map(mapper, java.util.Map.of(1, 3L));
            }
            assertEquals(List.of("account", "credential"), locks);
            locks.add("code");
            var names = List.of("authorization_id", "code_digest", "account_id", "credential_revision",
                    "registration_id", "client_id", "redirect_uri", "pkce_challenge", "pkce_method", "scopes",
                    "audience", "issued_at", "expires_at", "authenticated_at");
            var row = named(insert, names);
            if (consumed) {
                row.put("consumed_at", insert[11]);
            }
            return map(mapper, row);
        }

        private java.util.Map<Object, Object> named(Object[] fields, List<String> names) {
            var row = new java.util.HashMap<Object, Object>();
            for (int index = 0; index < names.size(); index++) {
                row.put(names.get(index), fields[index]);
            }
            return row;
        }

        private <T> List<T> map(org.springframework.jdbc.core.RowMapper<T> mapper, java.util.Map<?, ?> values) {
            var row = (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {java.sql.ResultSet.class}, (proxy, method, args) -> values.get(args[0]));
            try {
                return java.util.Collections.singletonList(mapper.mapRow(row, 0));
            } catch (java.sql.SQLException failure) {
                throw new AssertionError(failure);
            }
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> type, Object... args) {
            return List.of(type.cast(SCOPE));
        }

        @Override
        public int update(String sql, Object... args) {
            if (sql.startsWith("INSERT INTO identity.oauth_code")) {
                assertEquals(List.of("account", "credential"), locks);
                insert = args;
            } else if (sql.startsWith("UPDATE identity.oauth_code")) {
                assertEquals(List.of("account", "credential", "code"), locks);
                assertTrue(sql.contains("consumed_at IS NULL") && sql.contains("expires_at > statement_timestamp()"));
                consumed = true;
            } else if (sql.startsWith("INSERT INTO identity.oauth_session (")) {
                assertEquals(List.of("account", "credential", "code"), locks);
                sessionRow = args;
            } else if (sql.startsWith("INSERT INTO identity.oauth_refresh")) {
                refreshDigest = (byte[]) args[1];
                refreshRows.put(digestKey(refreshDigest), args);
            } else if (sql.startsWith("UPDATE identity.oauth_refresh")) {
                assertEquals(List.of("account", "credential", "session", "refresh"), locks);
                assertNull(refreshConsumed.put((UUID) args[1], args[0]));
            } else if (sql.startsWith("UPDATE identity.oauth_session SET idle_expiry")) {
                sessionRow[11] = args[0];
            } else if (sql.startsWith("UPDATE identity.oauth_session SET revoked_at")) {
                sessionRevoked = (java.time.OffsetDateTime) args[0];
            } else if (sql.startsWith("INSERT INTO identity.oauth_session_audit")) {
                if (failSessionAudit) {
                    throw new org.springframework.dao.DataIntegrityViolationException("Synthetic session audit failure");
                }
                sessionAudit.add((String) args[5]);
            } else {
                assertTrue(sql.startsWith("INSERT INTO identity.oauth_audit"));
                if (failAudit) {
                    throw new org.springframework.dao.DataIntegrityViolationException("Simulated sensitive detail");
                }
                audit.add((String) args[4]);
            }
            return 1;
        }
    }

    @Test
    void validatesSignatureAlgorithmKeyTypeAndClaims() throws Exception {
        assertAccepted(signed(signingKey, KEY, JWSAlgorithm.RS256, "at+jwt", claims().build()));
        assertRejected(signed(otherKey, KEY, JWSAlgorithm.RS256, "at+jwt", claims().build()));
        assertRejected(signed(signingKey, "unknown", JWSAlgorithm.RS256, "at+jwt", claims().build()));
        assertRejected(signed(signingKey, null, JWSAlgorithm.RS256, "at+jwt", claims().build()));
        assertRejected(signed(signingKey, KEY, JWSAlgorithm.RS512, "at+jwt", claims().build()));
        assertRejected(signed(signingKey, KEY, JWSAlgorithm.RS256, "JWT", claims().build()));
        assertRejected(new PlainJWT(claims().build()).serialize());
        assertRejected(claims().issuer("https://other.example.invalid"));
        assertRejected(claims().audience("other"));
        assertRejected(claims().audience(List.of(AUDIENCE, "other")));
        assertRejected(claims().audience(List.of()));
        assertRejected(claims().subject("malformed"));
        assertRejected(claims().claim("sid", "malformed"));
        assertRejected(claims().claim("sid", null));
        assertRejected(claims().claim("scope", "conversation.read admin"));
        assertRejected(claims().claim("scope", List.of(SCOPE)));
        assertRejected(claims().claim("client_id", "other-bff"));
    }

    @Test
    void appliesBoundedValidityWindowAndRequiresExplicitTrust() throws Exception {
        assertAccepted(signed(signingKey, KEY, JWSAlgorithm.RS256, "at+jwt", claims(15).build()));
        assertRejected(claims(16));
        assertRejected(claims(-316));
        assertRejected(claims().expirationTime(java.util.Date.from(clock.now.plusSeconds(301))));
        assertThrows(IllegalArgumentException.class, () -> new AccessTokens(ISSUER, AUDIENCE, List.of(), clock));
        assertThrows(IllegalArgumentException.class, () -> new AccessTokens(ISSUER, AUDIENCE, List.of(signingKey), clock));
        assertThrows(IllegalArgumentException.class, () -> new AccessTokens(ISSUER, AUDIENCE,
                List.of(signingKey.toPublicJWK(), signingKey.toPublicJWK()), clock));
        assertThrows(IllegalArgumentException.class, () -> trust().requireSigningKey("unknown"));
        var encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey)));
        var deadline = clock.now.plusSeconds(59);
        assertEquals(deadline, trust().issue(encoder, KEY, SUBJECT, CLIENT, SCOPES, SESSION, deadline).getExpiresAt());
    }

    private AuthorizationCodes flow() {
        var clients = new OAuthClients(List.of(registration(CLIENT, REDIRECT, AuthorizationGrantType.AUTHORIZATION_CODE),
                registration("other-bff", REDIRECT, AuthorizationGrantType.AUTHORIZATION_CODE)));
        var encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey)));
        return new AuthorizationCodes(clients, store, trust(), encoder, KEY, clock);
    }

    private AccessTokens trust() {
        return new AccessTokens(ISSUER, AUDIENCE, List.of(signingKey.toPublicJWK()), clock);
    }

    private String code(AuthorizationCodes flow) {
        return issue(flow, REDIRECT, SCOPES, challenge, "S256", AUDIENCE).getAuthorizationCode().getTokenValue();
    }

    private static AuthorizationCodes.Exchange redeem(AuthorizationCodes flow, String code) {
        return flow.redeem(CLIENT, clientSecret, code, REDIRECT, VERIFIER);
    }

    private static org.springframework.security.oauth2.server.authorization.authentication
            .OAuth2AuthorizationCodeRequestAuthenticationToken issue(AuthorizationCodes flow, String redirect,
                    Set<String> scopes, String challenge, String method, String audience) {
        var principal = UsernamePasswordAuthenticationToken.authenticated(SUBJECT.toString(), null, List.of());
        return flow.issue(principal, 3, Instant.now().minusSeconds(5), ISSUER + "/oauth2/authorize", CLIENT, redirect, "s".repeat(43),
                scopes, challenge, method, audience);
    }

    private static RegisteredClient registration(String id, String redirect, AuthorizationGrantType grant) {
        return RegisteredClient.withId(id).clientId(id).clientSecret(CLIENT.equals(id) ? clientVerifier : otherVerifier)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(grant).authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri(redirect).redirectUri(REDIRECT + "-second")
                .scope(SCOPE).scope(Sessions.REVOKE_PERMISSION)
                .clientSettings(ClientSettings.builder().requireProofKey(true).build())
                .tokenSettings(TokenSettings.builder().reuseRefreshTokens(false)
                        .authorizationCodeTimeToLive(OAuthClients.CODE_LIFETIME)
                        .accessTokenTimeToLive(AccessTokens.LIFETIME).build()).build();
    }

    private JWTClaimsSet.Builder claims() {
        return claims(0);
    }

    private JWTClaimsSet.Builder claims(int offsetSeconds) {
        Instant issued = clock.now.plusSeconds(offsetSeconds);
        return new JWTClaimsSet.Builder().issuer(ISSUER).subject(SUBJECT.toString()).audience(AUDIENCE)
                .issueTime(java.util.Date.from(issued)).notBeforeTime(java.util.Date.from(issued))
                .expirationTime(java.util.Date.from(issued.plus(AccessTokens.LIFETIME))).jwtID(UUID.randomUUID().toString())
                .claim("client_id", CLIENT).claim("scope", SCOPE).claim("sid", SESSION.toString());
    }

    private void assertAccepted(String compact) {
        assertDoesNotThrow(() -> trust().verify(compact, CLIENT, SCOPES, SCOPES));
    }

    private void assertRejected(String compact) {
        assertThrows(JwtException.class, () -> trust().verify(compact, CLIENT, SCOPES, SCOPES));
    }

    private void assertRejected(JWTClaimsSet.Builder claims) throws Exception {
        assertRejected(signed(signingKey, KEY, JWSAlgorithm.RS256, "at+jwt", claims.build()));
    }

    private static String signed(RSAKey key, String kid, JWSAlgorithm algorithm, String type, JWTClaimsSet claims)
            throws Exception {
        var jwt = new SignedJWT(new JWSHeader.Builder(algorithm).keyID(kid).type(new JOSEObjectType(type)).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private static RSAKey key(String id) throws Exception {
        return new RSAKeyGenerator(2048).keyID(id).keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256).generate();
    }

    private static final class TestClock extends Clock {
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { throw new UnsupportedOperationException(); }
    }

    private static final class FixtureStore implements AuthorizationCodes.Transactions {
        List<OAuth2Authorization> authorizations = new ArrayList<>();
        final List<AuthorizationCodes.Event> audit = new ArrayList<>();
        long revision = 3;
        boolean active = true;
        boolean failAudit;
        Set<String> approvedScopes = SCOPES;

        @Override
        public <T> T execute(UUID issuingSubject, String redeemingCode, Function<AuthorizationCodes.Work, T> operation) {
            var staged = new InMemoryOAuth2AuthorizationService(authorizations);
            var updatedIds = new ArrayList<String>();
            var stagedAudit = new ArrayList<AuthorizationCodes.Event>();
            T result = operation.apply(new AuthorizationCodes.Work() {
                @Override public InMemoryOAuth2AuthorizationService authorizations() { return staged; }

                @Override
                public boolean permits(UUID subject, long expected, String client, Set<String> scopes) {
                    return active && SUBJECT.equals(subject) && revision == expected && approvedScopes.containsAll(scopes);
                }

                @Override
                public void appendRequiredAudit(AuthorizationCodes.Event event, UUID subject, String client, UUID id) {
                    if (failAudit) {
                        throw new IllegalStateException("Synthetic required audit failure");
                    }
                    stagedAudit.add(event);
                    updatedIds.add(id.toString());
                }

                @Override
                public Sessions.Grant startSession(OAuth2Authorization authorization) {
                    var now = Instant.now();
                    var state = new Sessions.State(SESSION, UUID.fromString(authorization.getId()), SUBJECT, 3,
                            CLIENT, CLIENT, AUDIENCE, SCOPES, now, now, now.plus(SESSION_POLICY.absolute()),
                            now.plus(SESSION_POLICY.idle()), null);
                    return new Sessions.Grant(state, Sessions.newRefresh(SESSION_POLICY, now, state.idleExpiry()).value());
                }
            });
            for (String id : updatedIds) {
                authorizations.removeIf(old -> old.getId().equals(id));
                authorizations.add(staged.findById(id));
            }
            audit.addAll(stagedAudit);
            return result;
        }
    }
}
