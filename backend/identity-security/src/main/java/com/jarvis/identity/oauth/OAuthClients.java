package com.jarvis.identity.oauth;

import java.net.URI;
import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;

/** A static, operator-reviewed Next.js BFF client list. Native clients remain disabled. */
final class OAuthClients {
    static final Duration CODE_LIFETIME = Duration.ofMinutes(1);
    private final RegisteredClientRepository repository;

    OAuthClients(Collection<RegisteredClient> clients) {
        var ids = new HashSet<String>();
        var clientIds = new HashSet<String>();
        for (var client : clients) {
            if (!isIdentifier(client.getId()) || !ids.add(client.getId())
                    || !isIdentifier(client.getClientId()) || !clientIds.add(client.getClientId())
                    || !Set.of(AuthorizationGrantType.AUTHORIZATION_CODE, AuthorizationGrantType.REFRESH_TOKEN)
                            .equals(client.getAuthorizationGrantTypes())
                    || !Set.of(ClientAuthenticationMethod.CLIENT_SECRET_BASIC).equals(client.getClientAuthenticationMethods())
                    || client.getClientSecret() == null
                    || !client.getClientSecret().matches("\\{bcrypt}\\$2[aby]\\$10\\$[./A-Za-z0-9]{53}")
                    || client.getRedirectUris().isEmpty() || client.getRedirectUris().size() > 8
                    || !client.getRedirectUris().stream().allMatch(OAuthClients::isRedirect)
                    || !validScopes(client.getScopes())
                    || !client.getClientSettings().isRequireProofKey()
                    || client.getClientSettings().isRequireAuthorizationConsent()
                    || !CODE_LIFETIME.equals(client.getTokenSettings().getAuthorizationCodeTimeToLive())
                    || !AccessTokens.LIFETIME.equals(client.getTokenSettings().getAccessTokenTimeToLive())
                    || client.getTokenSettings().isReuseRefreshTokens()
                    || !OAuth2TokenFormat.SELF_CONTAINED.equals(client.getTokenSettings().getAccessTokenFormat())) {
                throw new IllegalArgumentException("Invalid OAuth client registration");
            }
        }
        var validated = new InMemoryRegisteredClientRepository(clients.stream().toList());
        repository = new RegisteredClientRepository() {
            @Override
            public void save(RegisteredClient client) {
                throw new UnsupportedOperationException("Client registration requires operator configuration");
            }

            @Override
            public RegisteredClient findById(String id) {
                return validated.findById(id);
            }

            @Override
            public RegisteredClient findByClientId(String clientId) {
                return validated.findByClientId(clientId);
            }
        };
    }

    RegisteredClientRepository repository() {
        return repository;
    }

    static boolean isIdentifier(String value) {
        return value != null && value.matches("[a-z][a-z0-9._-]{0,79}");
    }

    static boolean validScopes(Set<String> scopes) {
        return !scopes.isEmpty() && scopes.size() <= 16 && scopes.stream().allMatch(scope ->
                isIdentifier(scope) && !Set.of("openid", "offline_access", "profile", "email",
                        "phone", "address").contains(scope));
    }

    static boolean isHttpsUri(String value) {
        if (value == null || value.length() > 1024 || value.contains("*")) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null
                    && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                    && (uri.getPort() == -1 || uri.getPort() > 0 && uri.getPort() <= 65535);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean isRedirect(String value) {
        return isHttpsUri(value) && URI.create(value).getRawQuery() == null
                && URI.create(value).getRawPath().startsWith("/");
    }
}
