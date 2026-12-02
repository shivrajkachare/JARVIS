package com.jarvis.identity.oauth;

import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/** Maps the narrow code grant, never serializes Spring authorization or bearer values. */
final class JdbcAuthorizationCodes implements AuthorizationCodes.Transactions {
    private final OAuthDatabase database;
    private final OAuthClients clients;
    private final AccessTokens tokens;
    private final Clock clock;
    private final Sessions.Policy sessions;

    JdbcAuthorizationCodes(OAuthDatabase database, OAuthClients clients, AccessTokens tokens, Clock clock,
                           Sessions.Policy sessions) {
        this.database = Objects.requireNonNull(database);
        this.clients = Objects.requireNonNull(clients);
        this.tokens = Objects.requireNonNull(tokens);
        this.clock = Objects.requireNonNull(clock);
        this.sessions = Objects.requireNonNull(sessions);
    }

    @Override
    public <T> T execute(UUID issuingSubject, String redeemingCode, Function<AuthorizationCodes.Work, T> operation) {
        if ((issuingSubject == null) == (redeemingCode == null)) {
            throw new IllegalArgumentException("Expected one code transaction target");
        }
        return database.execute(() -> {
            byte[] digest = redeemingCode == null ? null : TokenDigests.lookup(redeemingCode);
            UUID subject = issuingSubject != null ? issuingSubject : database.jdbc().query("""
                    SELECT account_id FROM identity.oauth_code WHERE code_digest = ?
                    """, (row, index) -> row.getObject(1, UUID.class), digest).stream().findFirst().orElse(null);
            Long revision = subject == null ? null : database.lockRevision(subject);
            var service = new InMemoryOAuth2AuthorizationService();
            if (digest != null && revision != null) {
                var authorization = load(subject, digest, redeemingCode);
                if (authorization != null) {
                    service.save(authorization);
                }
            }
            return operation.apply(new AuthorizationCodes.Work() {
                @Override
                public InMemoryOAuth2AuthorizationService authorizations() {
                    return service;
                }

                @Override
                public boolean permits(UUID account, long expected, String client, Set<String> scopes) {
                    return account.equals(subject) && Objects.equals(revision, expected)
                            && database.permits(account, scopes);
                }

                @Override
                public Sessions.Grant startSession(OAuth2Authorization authorization) {
                    if (digest == null || !subject.toString().equals(authorization.getPrincipalName())) {
                        throw new IllegalStateException("Invalid session creation context");
                    }
                    var client = clients.repository().findById(authorization.getRegisteredClientId());
                    return JdbcSessions.start(database, sessions, authorization, client, tokens.audience(), clock.instant());
                }

                @Override
                public void appendRequiredAudit(AuthorizationCodes.Event event, UUID account, String client, UUID id) {
                    Instant now = clock.instant();
                    var authorization = service.findById(id.toString());
                    if (authorization == null || !account.equals(subject) || revision == null
                            || !account.toString().equals(authorization.getPrincipalName())) {
                        throw new IllegalStateException("Invalid code transaction state");
                    }
                    if (event == AuthorizationCodes.Event.CODE_ISSUED && digest == null) {
                        insert(authorization, account, revision, client);
                    } else if (event == AuthorizationCodes.Event.CODE_REDEEMED && digest != null
                            && authorization.getToken(OAuth2AuthorizationCode.class).isInvalidated()) {
                        consume(id, digest, now);
                    } else {
                        throw new IllegalStateException("Invalid code transaction event");
                    }
                    database.audit(event.name(), account, client, id, now);
                }
            });
        });
    }

    private OAuth2Authorization load(UUID subject, byte[] digest, String presented) {
        return database.jdbc().query("""
                SELECT authorization_id, registration_id, client_id, credential_revision, redirect_uri,
                       pkce_challenge, pkce_method, scopes, audience, issued_at, expires_at, consumed_at, revoked_at,
                       authenticated_at
                FROM identity.oauth_code WHERE account_id = ? AND code_digest = ? FOR UPDATE
                """, (row, index) -> {
            RegisteredClient client = clients.repository().findById(row.getString("registration_id"));
            if (client == null || !client.getClientId().equals(row.getString("client_id"))
                    || !tokens.audience().equals(row.getString("audience"))
                    || row.getObject("authenticated_at") == null
                    || row.getObject("revoked_at") != null || row.getObject("consumed_at") != null) {
                return null;
            }
            Set<String> scopes = Set.of(row.getString("scopes").split(" "));
            var request = OAuth2AuthorizationRequest.authorizationCode()
                    .authorizationUri(tokens.issuer().replaceFirst("/$", "") + "/oauth2/authorize")
                    .clientId(client.getClientId()).redirectUri(row.getString("redirect_uri"))
                    .scopes(scopes).additionalParameters(Map.of("code_challenge", row.getString("pkce_challenge"),
                            "code_challenge_method", row.getString("pkce_method"))).build();
            var code = new OAuth2AuthorizationCode(presented, row.getObject("issued_at", OffsetDateTime.class).toInstant(),
                    row.getObject("expires_at", OffsetDateTime.class).toInstant());
            return OAuth2Authorization.withRegisteredClient(client)
                    .id(row.getObject("authorization_id", UUID.class).toString())
                    .principalName(subject.toString()).authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .authorizedScopes(scopes).attribute(OAuth2AuthorizationRequest.class.getName(), request)
                    .attribute(Principal.class.getName(),
                            UsernamePasswordAuthenticationToken.authenticated(subject.toString(), null, Set.of()))
                    .attribute(AuthorizationCodes.REVISION, row.getLong("credential_revision"))
                    .attribute(AuthorizationCodes.AUTHENTICATED, row.getObject("authenticated_at", OffsetDateTime.class).toInstant())
                    .token(code).build();
        }, subject, digest).stream().filter(Objects::nonNull).findFirst().orElse(null);
    }

    private void insert(OAuth2Authorization authorization, UUID subject, long revision, String client) {
        OAuth2AuthorizationRequest request = authorization.getAttribute(OAuth2AuthorizationRequest.class.getName());
        var code = authorization.getToken(OAuth2AuthorizationCode.class).getToken();
        OAuthDatabase.requireOne(database.jdbc().update("""
                INSERT INTO identity.oauth_code (authorization_id, code_digest, account_id, credential_revision,
                    registration_id, client_id, redirect_uri, pkce_challenge, pkce_method, scopes, audience,
                    issued_at, expires_at, authenticated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.fromString(authorization.getId()), TokenDigests.lookup(code.getTokenValue()), subject, revision,
                authorization.getRegisteredClientId(), client, request.getRedirectUri(),
                request.getAdditionalParameters().get("code_challenge"),
                request.getAdditionalParameters().get("code_challenge_method"),
                String.join(" ", authorization.getAuthorizedScopes().stream().sorted().toList()), tokens.audience(),
                OAuthDatabase.timestamp(code.getIssuedAt()), OAuthDatabase.timestamp(code.getExpiresAt()),
                OAuthDatabase.timestamp(authorization.getAttribute(AuthorizationCodes.AUTHENTICATED))));
    }

    private void consume(UUID id, byte[] digest, Instant now) {
        OAuthDatabase.requireOne(database.jdbc().update("""
                UPDATE identity.oauth_code SET consumed_at = ?
                WHERE authorization_id = ? AND code_digest = ? AND consumed_at IS NULL AND revoked_at IS NULL
                    AND issued_at <= ? AND expires_at > ? AND expires_at > statement_timestamp()
                """, OAuthDatabase.timestamp(now), id, digest, OAuthDatabase.timestamp(now), OAuthDatabase.timestamp(now)));
    }
}
