package com.jarvis.conversation.domain;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import javax.crypto.SecretKey;
import javax.net.ssl.SSLContext;
import javax.sql.DataSource;
import com.nimbusds.jose.jwk.RSAKey;

/** Explicit assembly for an accepted, direct mTLS runtime. The default profile never invokes it. */
final class AssistantWiring {
    private AssistantWiring() {}

    static ConversationController controller(DataSource ownedDatabase, Conversations.Authorization policy,
            Predicate<AiGeneration.Scope> disclosure, List<X509Certificate> bffAuthorities, Instant trustExpiry,
            String issuer, List<RSAKey> signingKeys, Set<String> clients, Set<String> operations,
            URI identityOrigin, URI aiOrigin, SSLContext identityTls, SSLContext aiTls, SecretKey cursorKey, Clock clock) {
        var conversations = new Conversations(JdbcConversationStore.using(ownedDatabase), policy, clock);
        var replay = JdbcCallerReplayAudit.using(ownedDatabase);
        var peer = new ServletBffPeer(bffAuthorities, trustExpiry, clock);
        var current = new IdentityGrantClient(identityOrigin, identityTls);
        var verifier = new CallerAssertionVerifier(issuer, trustExpiry, signingKeys, clients, operations, clock, current, replay);
        var authority = new IdentityGenerationAuthority(identityOrigin, identityTls, disclosure);
        var ai = AiHttpClient.mutualTls(aiOrigin, aiTls, Duration.ofSeconds(1));
        return new ConversationController(conversations, new CallerAssertionVerifier.Ingress(verifier, peer),
                new PageTokens(cursorKey), java.util.Optional.of(new AiGeneration(conversations, authority, ai, Duration.ofSeconds(9))));
    }
}
