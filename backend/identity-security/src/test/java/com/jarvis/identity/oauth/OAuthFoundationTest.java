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
    void validExchangeIssuesScopedTokenAndRejectsReplay() {
        var flow = flow();
        var issued = issue(flow, REDIRECT, SCOPES, challenge, "S256", AUDIENCE);
        String code = issued.getAuthorizationCode().getTokenValue();
        assertTrue("s".repeat(43).equals(issued.getState()));
        assertEquals(OAuthClients.CODE_LIFETIME, Duration.between(issued.getAuthorizationCode().getIssuedAt(),
                issued.getAuthorizationCode().getExpiresAt()));
        var exchange = redeem(flow, code);
        assertNull(exchange.getRefreshToken());
        var verified = trust().verify(exchange.getAccessToken().getTokenValue(), CLIENT, SCOPES, SCOPES);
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
                UsernamePasswordAuthenticationToken.unauthenticated(SUBJECT.toString(), null), 3,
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

    private static org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken
            redeem(AuthorizationCodes flow, String code) {
        return flow.redeem(CLIENT, clientSecret, code, REDIRECT, VERIFIER);
    }

    private static org.springframework.security.oauth2.server.authorization.authentication
            .OAuth2AuthorizationCodeRequestAuthenticationToken issue(AuthorizationCodes flow, String redirect,
                    Set<String> scopes, String challenge, String method, String audience) {
        var principal = UsernamePasswordAuthenticationToken.authenticated(SUBJECT.toString(), null, List.of());
        return flow.issue(principal, 3, ISSUER + "/oauth2/authorize", CLIENT, redirect, "s".repeat(43),
                scopes, challenge, method, audience);
    }

    private static RegisteredClient registration(String id, String redirect, AuthorizationGrantType grant) {
        return RegisteredClient.withId(id).clientId(id).clientSecret(CLIENT.equals(id) ? clientVerifier : otherVerifier)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(grant).redirectUri(redirect).redirectUri(REDIRECT + "-second").scope(SCOPE)
                .clientSettings(ClientSettings.builder().requireProofKey(true).build())
                .tokenSettings(TokenSettings.builder().authorizationCodeTimeToLive(OAuthClients.CODE_LIFETIME)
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
                .claim("client_id", CLIENT).claim("scope", SCOPE);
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
