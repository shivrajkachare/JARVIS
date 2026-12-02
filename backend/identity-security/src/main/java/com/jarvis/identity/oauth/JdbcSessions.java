package com.jarvis.identity.oauth;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import static com.jarvis.identity.oauth.OAuthDatabase.requireOne;
import static com.jarvis.identity.oauth.OAuthDatabase.timestamp;

/** All methods use externally configured Identity JDBC. Nothing is registered with the application. */
final class JdbcSessions implements Sessions.Transactions {
    private final OAuthDatabase db;

    JdbcSessions(OAuthDatabase db) {
        this.db = java.util.Objects.requireNonNull(db);
    }

    static Sessions.Grant start(OAuthDatabase db, Sessions.Policy policy, OAuth2Authorization authorization,
                                RegisteredClient client, String audience, Instant now) {
        var id = UUID.randomUUID();
        var authorizationId = UUID.fromString(authorization.getId());
        var account = UUID.fromString(authorization.getPrincipalName());
        var absolute = now.plus(policy.absolute());
        var idle = now.plus(policy.idle());
        var scopes = authorization.getAuthorizedScopes();
        Instant authenticated = authorization.getAttribute(AuthorizationCodes.AUTHENTICATED);
        Long revision = authorization.getAttribute(AuthorizationCodes.REVISION);
        var session = new Sessions.State(id, authorizationId, account, revision, client.getId(), client.getClientId(),
                audience, scopes, authenticated, now, absolute, idle, null);
        requireOne(db.jdbc().update("""
                INSERT INTO identity.oauth_session (session_id, authorization_id, account_id, credential_revision,
                    registration_id, client_id, audience, scopes, authenticated_at, created_at, absolute_expiry, idle_expiry)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, authorizationId, account, revision, client.getId(), client.getClientId(), audience,
                String.join(" ", scopes.stream().sorted().toList()), timestamp(authenticated), timestamp(now),
                timestamp(absolute), timestamp(idle)));
        var renewal = Sessions.newRefresh(policy, now, idle);
        insertRefresh(db, id, renewal.token(), TokenDigests.lookup(renewal.value()), null);
        append(db, Sessions.Event.SESSION_CREATED, account, session, renewal.token().id(), now);
        return new Sessions.Grant(session, renewal.value());
    }

    @Override
    public <T> T refresh(byte[] digest, Function<Sessions.Work, T> operation) {
        return db.execute(() -> {
            var target = db.jdbc().query("""
                    SELECT s.account_id, s.session_id FROM identity.oauth_session s
                    JOIN identity.oauth_refresh r USING (session_id) WHERE r.token_digest = ?
                    """, (row, index) -> new Target(row.getObject(1, UUID.class), row.getObject(2, UUID.class)),
                    digest).stream().findFirst().orElse(null);
            var revisions = new HashMap<UUID, Long>();
            var work = new TransactionWork(revisions);
            if (target != null) {
                revisions.put(target.account(), db.lockRevision(target.account()));
                work.refreshSession = work.session(target.session());
                if (work.refreshSession != null) {
                    work.refresh = db.jdbc().query("""
                            SELECT token_id, issued_at, expires_at, consumed_at FROM identity.oauth_refresh
                            WHERE session_id = ? AND token_digest = ? FOR UPDATE
                            """, (row, index) -> new Sessions.Refresh(row.getObject("token_id", UUID.class),
                            instant(row, "issued_at"), instant(row, "expires_at"), instant(row, "consumed_at")),
                            target.session(), digest).stream().findFirst().orElse(null);
                }
            }
            return operation.apply(work);
        });
    }

    @Override
    public <T> T account(UUID subject, Function<Sessions.Work, T> operation) {
        return db.execute(() -> {
            var revisions = new HashMap<UUID, Long>();
            revisions.put(subject, db.lockRevision(subject));
            return operation.apply(new TransactionWork(revisions));
        });
    }

    @Override
    public <T> T administration(UUID actor, UUID subject, Function<Sessions.Work, T> operation) {
        return db.execute(() -> {
            var activeAccounts = db.jdbc().query("""
                    SELECT account_id, account_status FROM identity.account
                    WHERE account_id IN (?, ?) ORDER BY account_id FOR UPDATE
                    """, (row, index) -> new Account(row.getObject(1, UUID.class), "ACTIVE".equals(row.getString(2))),
                    actor, subject);
            var revisions = new HashMap<UUID, Long>();
            for (var account : activeAccounts) {
                revisions.put(account.id(), account.active() ? db.lockCredential(account.id()) : null);
            }
            return operation.apply(new TransactionWork(revisions));
        });
    }

    private record Target(UUID account, UUID session) {}
    private record Account(UUID id, boolean active) {}

    private final class TransactionWork implements Sessions.Work {
        private final Map<UUID, Long> revisions;
        private Sessions.State refreshSession;
        private Sessions.Refresh refresh;

        TransactionWork(Map<UUID, Long> revisions) {
            this.revisions = revisions;
        }

        @Override public Long revision(UUID subject) { return revisions.get(subject); }
        @Override public Sessions.State refreshSession() { return refreshSession; }
        @Override public Sessions.Refresh refresh() { return refresh; }

        @Override
        public Sessions.State session(UUID id) {
            // Account ownership is immutable. Only lock rows belonging to an account locked above.
            var account = db.jdbc().query("SELECT account_id FROM identity.oauth_session WHERE session_id = ?",
                    (row, index) -> row.getObject(1, UUID.class), id).stream().findFirst().orElse(null);
            if (!revisions.containsKey(account)) {
                return null;
            }
            return db.jdbc().query("""
                    SELECT * FROM identity.oauth_session WHERE session_id = ? AND account_id = ? FOR UPDATE
                    """, (row, index) -> new Sessions.State(id, row.getObject("authorization_id", UUID.class), account,
                    row.getLong("credential_revision"), row.getString("registration_id"), row.getString("client_id"),
                    row.getString("audience"), Set.of(row.getString("scopes").split(" ")),
                    instant(row, "authenticated_at"), instant(row, "created_at"), instant(row, "absolute_expiry"),
                    instant(row, "idle_expiry"), instant(row, "revoked_at")), id, account).stream().findFirst().orElse(null);
        }

        @Override
        public boolean permits(UUID subject, Set<String> permissions) {
            return revisions.get(subject) != null && db.permits(subject, permissions);
        }

        @Override
        public void consume(Sessions.Refresh token, Instant now) {
            requireOne(db.jdbc().update("""
                    UPDATE identity.oauth_refresh SET consumed_at = ?
                    WHERE token_id = ? AND session_id = ? AND consumed_at IS NULL
                        AND issued_at <= ? AND expires_at > ? AND expires_at > statement_timestamp()
                    """, timestamp(now), token.id(), refreshSession.id(), timestamp(now), timestamp(now)));
        }

        @Override
        public void successor(Sessions.State session, Sessions.Refresh token, byte[] digest, UUID predecessor,
                              Instant idleExpiry) {
            requireOne(db.jdbc().update("""
                    UPDATE identity.oauth_session SET idle_expiry = ?
                    WHERE session_id = ? AND revoked_at IS NULL AND idle_expiry > statement_timestamp()
                        AND absolute_expiry >= ?
                    """, timestamp(idleExpiry), session.id(), timestamp(idleExpiry)));
            insertRefresh(db, session.id(), token, digest, predecessor);
        }

        @Override
        public void revoke(Sessions.State session, Instant now) {
            requireOne(db.jdbc().update("""
                    UPDATE identity.oauth_session SET revoked_at = ? WHERE session_id = ? AND revoked_at IS NULL
                    """, timestamp(now), session.id()));
        }

        @Override
        public void audit(Sessions.Event event, UUID actor, Sessions.State session, UUID token, Instant now) {
            append(db, event, actor, session, token, now);
        }
    }

    private static void insertRefresh(OAuthDatabase db, UUID session, Sessions.Refresh token, byte[] digest, UUID parent) {
        requireOne(db.jdbc().update("""
                INSERT INTO identity.oauth_refresh (token_id, token_digest, session_id, predecessor_id, issued_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, token.id(), digest, session, parent, timestamp(token.issued()), timestamp(token.expires())));
    }

    private static void append(OAuthDatabase db, Sessions.Event event, UUID actor, Sessions.State session,
                               UUID token, Instant now) {
        requireOne(db.jdbc().update("""
                INSERT INTO identity.oauth_session_audit
                    (event_id, actor_id, account_id, session_id, token_id, action, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), actor, session.account(), session.id(), token, event.name(), timestamp(now)));
    }

    private static Instant instant(java.sql.ResultSet row, String column) throws java.sql.SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
