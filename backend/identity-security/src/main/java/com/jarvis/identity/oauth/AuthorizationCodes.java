package com.jarvis.identity.oauth;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.ClientSecretAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;

/** In-process protocol boundary. The caller supplies trusted account authentication and handles browser CSRF. */
final class AuthorizationCodes {
    static final OAuth2TokenType CODE = new OAuth2TokenType("code");
    static final String REVISION = "jarvis.credential_revision";
    static final String AUTHENTICATED = "jarvis.authenticated_at";
    private static final AuthenticationTrustResolverImpl TRUST = new AuthenticationTrustResolverImpl();

    interface Transactions {
        /**
         * Commit issued code and audit together. For redemption, locate the subject via a protected
         * code digest, lock account then credential then code, and re-read all three under locks.
         * Keep locks through guarded consumption and audit commit. Return the result only after
         * commit. Exceptions abort the transaction. A lost commit acknowledgement is not success.
         */
        <T> T execute(UUID issuingSubject, String redeemingCode, Function<Work, T> operation);
    }

    interface Work {
        OAuth2AuthorizationService authorizations();

        /** Returns false for inactive, missing, stale or unauthorized account state. */
        boolean permits(UUID subject, long revision, String clientId, Set<String> scopes);

        void appendRequiredAudit(Event event, UUID subject, String client, UUID authorizationId);

        Sessions.Grant startSession(OAuth2Authorization authorization);
    }

    enum Event { CODE_ISSUED, CODE_REDEEMED }

    record Exchange(OAuth2AccessTokenAuthenticationToken tokens, String refreshToken) {
        @Override public String toString() { return "Authorization exchange [redacted]"; }
    }

    private final OAuthClients clients;
    private final Transactions transactions;
    private final AccessTokens tokens;
    private final JwtEncoder encoder;
    private final String signingKeyId;
    private final Clock clock;
    private final AuthorizationServerSettings settings;

    AuthorizationCodes(OAuthClients clients, Transactions transactions, AccessTokens tokens,
                       JwtEncoder encoder, String signingKeyId, Clock clock) {
        this.clients = Objects.requireNonNull(clients);
        this.transactions = Objects.requireNonNull(transactions);
        this.tokens = Objects.requireNonNull(tokens);
        this.encoder = Objects.requireNonNull(encoder);
        tokens.requireSigningKey(signingKeyId);
        this.signingKeyId = signingKeyId;
        this.clock = Objects.requireNonNull(clock);
        settings = AuthorizationServerSettings.builder().issuer(tokens.issuer()).build();
    }

    boolean accepts(IdentityHttp.Authorization request) {
        var client = clients.repository().findByClientId(request.client());
        return client != null && client.getRedirectUris().contains(request.redirect())
                && tokens.audience().equals(request.audience()) && client.getScopes().containsAll(request.scopes())
                && request.state().matches("[A-Za-z0-9_-]{32,256}") && "S256".equals(request.method())
                && request.challenge().matches("[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]");
    }

    OAuth2AuthorizationCodeRequestAuthenticationToken issue(Authentication principal, long revision, Instant authenticated,
            String authorizationUri, String clientId, String redirect, String state, Set<String> scopes,
            String challenge, String method, String audience) {
        if (!TRUST.isAuthenticated(principal) || TRUST.isRememberMe(principal)
                || authenticated == null || authenticated.isAfter(clock.instant())
                || revision < 0 || !OAuthClients.isIdentifier(clientId) || !tokens.audience().equals(audience)
                || !(settings.getIssuer().replaceFirst("/$", "") + settings.getAuthorizationEndpoint())
                        .equals(authorizationUri) || state == null
                || !state.matches("[A-Za-z0-9_-]{32,256}") || !"S256".equals(method)
                || challenge == null || !challenge.matches("[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]")) {
            throw invalid(OAuth2ErrorCodes.INVALID_REQUEST);
        }
        UUID subject;
        try {
            subject = UUID.fromString(principal.getName());
        } catch (IllegalArgumentException invalidSubject) {
            throw invalid(OAuth2ErrorCodes.ACCESS_DENIED);
        }
        if (subject.version() != 4 || subject.variant() != 2 || !subject.toString().equals(principal.getName())) {
            throw invalid(OAuth2ErrorCodes.ACCESS_DENIED);
        }
        var repository = clients.repository();
        var client = repository.findByClientId(clientId);
        var requested = Set.copyOf(scopes);
        if (client == null || redirect == null || !client.getRedirectUris().contains(redirect)
                || !OAuthClients.validScopes(requested) || !client.getScopes().containsAll(requested)) {
            throw invalid(OAuth2ErrorCodes.INVALID_REQUEST);
        }
        return transactions.execute(subject, null, work -> {
            if (!work.permits(subject, revision, clientId, requested)) {
                throw invalid(OAuth2ErrorCodes.ACCESS_DENIED);
            }
            var service = work.authorizations();
            var provider = new OAuth2AuthorizationCodeRequestAuthenticationProvider(repository, service,
                    new InMemoryOAuth2AuthorizationConsentService());
            // Persist an opaque principal reference only, even when the upstream login carries credentials.
            var safePrincipal = UsernamePasswordAuthenticationToken.authenticated(subject.toString(), null, Set.of());
            var request = new OAuth2AuthorizationCodeRequestAuthenticationToken(authorizationUri, clientId,
                    safePrincipal, redirect, state, requested, Map.of(
                            "code_challenge", challenge, "code_challenge_method", method));
            var result = (OAuth2AuthorizationCodeRequestAuthenticationToken)
                    withServerContext(() -> provider.authenticate(request));
            var issued = service.findByToken(result.getAuthorizationCode().getTokenValue(), CODE);
            service.save(OAuth2Authorization.from(issued).attribute(REVISION, revision)
                    .attribute(AUTHENTICATED, authenticated).build());
            work.appendRequiredAudit(Event.CODE_ISSUED, subject, clientId, UUID.fromString(issued.getId()));
            return result;
        });
    }

    Exchange redeem(String clientId, String clientSecret, String code,
                                                String redirect, String verifier) {
        if (!OAuthClients.isIdentifier(clientId) || clientSecret == null
                || !clientSecret.matches("[A-Za-z0-9_-]{32,72}") || code == null
                || !code.matches("[A-Za-z0-9_=-]{32,256}") || redirect == null
                || verifier == null || !verifier.matches("[A-Za-z0-9._~-]{43,128}")) {
            throw invalid(OAuth2ErrorCodes.INVALID_GRANT);
        }
        return transactions.execute(null, code, work -> {
            var service = work.authorizations();
            var saved = service.findByToken(code, CODE);
            var client = clients.repository().findByClientId(clientId);
            if (saved == null || client == null || !client.getId().equals(saved.getRegisteredClientId())
                    || !client.getRedirectUris().contains(redirect)) {
                throw invalid(OAuth2ErrorCodes.INVALID_GRANT);
            }
            var storedCode = saved.getToken(OAuth2AuthorizationCode.class);
            OAuth2AuthorizationRequest request = saved.getAttribute(OAuth2AuthorizationRequest.class.getName());
            Long revision = saved.getAttribute(REVISION);
            UUID subject = UUID.fromString(saved.getPrincipalName());
            var scopes = saved.getAuthorizedScopes();
            if (request == null || !redirect.equals(request.getRedirectUri())
                    || storedCode == null || storedCode.isInvalidated()
                    || !clock.instant().isBefore(storedCode.getToken().getExpiresAt())
                    || revision == null || !OAuthClients.validScopes(scopes) || !client.getScopes().containsAll(scopes)
                    || !work.permits(subject, revision, clientId, scopes)) {
                throw invalid(OAuth2ErrorCodes.INVALID_GRANT);
            }
            var provider = new ClientSecretAuthenticationProvider(clients.repository(), service);
            var proof = new OAuth2ClientAuthenticationToken(clientId, ClientAuthenticationMethod.CLIENT_SECRET_BASIC,
                    clientSecret, Map.of("grant_type", AuthorizationGrantType.AUTHORIZATION_CODE.getValue(),
                            "code", code, "code_verifier", verifier));
            provider.authenticate(proof);
            var verified = new OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, null);
            var grant = work.startSession(saved);
            var exchange = new OAuth2AuthorizationCodeAuthenticationProvider(service,
                    context -> OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())
                            ? tokens.issue(encoder, signingKeyId, subject, clientId, scopes, grant.session().id(),
                                    grant.session().idleExpiry())
                            : null);
            var result = (OAuth2AccessTokenAuthenticationToken) withServerContext(() -> exchange.authenticate(
                    new OAuth2AuthorizationCodeAuthenticationToken(code, verified, redirect, Map.of())));
            work.appendRequiredAudit(Event.CODE_REDEEMED, subject, clientId, UUID.fromString(saved.getId()));
            return new Exchange(result, grant.refreshToken());
        });
    }

    private <T> T withServerContext(Supplier<T> operation) {
        var previous = AuthorizationServerContextHolder.getContext();
        AuthorizationServerContextHolder.setContext(new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return settings.getIssuer();
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return settings;
            }
        });
        try {
            return operation.get();
        } finally {
            if (previous == null) {
                AuthorizationServerContextHolder.resetContext();
            } else {
                AuthorizationServerContextHolder.setContext(previous);
            }
        }
    }

    private static OAuth2AuthenticationException invalid(String code) {
        return new OAuth2AuthenticationException(code);
    }
}
