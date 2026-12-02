package com.jarvis.identity.oauth;

import java.net.URI;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;
import javax.sql.DataSource;
import jakarta.servlet.http.HttpServletRequest;
import com.jarvis.identity.credential.PasswordAuthentication;
import com.nimbusds.jose.jwk.RSAKey;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/** Explicit assembly for accepted connectors, callback registration and database grants. */
final class IdentityWiring {
    private IdentityWiring() {}
    record Controllers(IdentityHttp.Bindings oauth, BrowserStateHttp.Bindings browserState) {}

    static Controllers assemble(DataSource ownedDatabase, RegisteredClient registration, URI issuer, String audience,
            List<RSAKey> signingKeys, JwtEncoder encoder, String keyId, Sessions.Policy lifetime,
            List<X509Certificate> authorities, Map<String, String> identities, Instant trustExpiry,
            Map<ServiceDelegation.Route, ServiceDelegation.Rule> routes, Set<String> assistantOperations,
            Function<HttpServletRequest, UUID> trustedBrowserSource,
            BiPredicate<ServiceDelegation.Grant, Instant> receiverReplayAudit, Clock clock) {
        var database = OAuthDatabase.create(ownedDatabase);
        var records = new JdbcBrowserSecurity(database, clock);
        var clients = new OAuthClients(List.of(registration));
        var tokens = new AccessTokens(issuer.toString(), audience, signingKeys, clock);
        var codes = new AuthorizationCodes(clients,
                new JdbcAuthorizationCodes(database, clients, tokens, clock, lifetime), tokens, encoder, keyId, clock);
        var sessions = new Sessions(lifetime, clients, tokens, encoder, keyId, clock, new JdbcSessions(database));
        var peers = new VerifiedPeers(authorities, identities, trustExpiry, clock);
        var delegation = new ServiceDelegation(peers, new DelegationTrust(issuer.toString(), signingKeys, trustExpiry, clock),
                routes, sessions, records.journal(receiverReplayAudit), clock);
        var login = new BrowserLogin(issuer, PasswordAuthentication.using(ownedDatabase, clock),
                trustedBrowserSource, records, clock);
        return new Controllers(new IdentityHttp.Bindings(login, codes, sessions, delegation, peers, encoder, keyId,
                issuer.toString(), registration.getClientId(), registration.getScopes(), assistantOperations, clock),
                new BrowserStateHttp.Bindings(peers, records));
    }
}
