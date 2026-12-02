package com.jarvis.identity.oauth;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Identity-owned durable security records. The BFF holds no database credentials. */
final class JdbcBrowserSecurity implements BrowserLogin.FailureAudit {
    record Claim(String status, String payload) {}
    private final OAuthDatabase db;
    private final Clock clock;

    JdbcBrowserSecurity(OAuthDatabase db, Clock clock) {
        this.db = Objects.requireNonNull(db);
        this.clock = Objects.requireNonNull(clock);
    }

    Instant validExpiry(long millis, long seconds) {
        var expiry = Instant.ofEpochMilli(millis);
        var now = clock.instant();
        if (!expiry.isAfter(now) || expiry.isAfter(now.plusSeconds(seconds + 5))) throw new IllegalArgumentException();
        return expiry;
    }

    void saveFlow(String id, String state, String payload, Instant expires) {
        db.execute(() -> db.jdbc().update("""
                INSERT INTO identity.bff_login_flow (id, state_digest, payload, expires_at)
                VALUES (?, ?, ?, ?)
                """, id, state, payload, OAuthDatabase.timestamp(expires)));
    }

    String consumeFlow(String id, String state) {
        return db.execute(() -> db.jdbc().query("""
                DELETE FROM identity.bff_login_flow
                WHERE id = ? AND state_digest = ? AND expires_at > clock_timestamp()
                RETURNING payload
                """, (row, index) -> row.getString(1), id, state).stream().findFirst().orElse(null));
    }

    void saveSession(String id, String payload, Instant expires) {
        db.execute(() -> db.jdbc().update("""
                INSERT INTO identity.bff_browser_session (id, payload, expires_at)
                VALUES (?, ?, ?)
                """, id, payload, OAuthDatabase.timestamp(expires)));
    }

    Claim claim(String id, UUID owner) {
        return db.execute(() -> {
            var payloads = db.jdbc().query("""
                    UPDATE identity.bff_browser_session SET claimed_by = ?
                    WHERE id = ? AND claimed_by IS NULL AND expires_at > clock_timestamp()
                    RETURNING payload
                    """, (row, index) -> row.getString(1), owner, id);
            if (!payloads.isEmpty()) return new Claim("claimed", payloads.getFirst());
            boolean busy = !db.jdbc().query("""
                    SELECT 1 FROM identity.bff_browser_session
                    WHERE id = ? AND expires_at > clock_timestamp()
                    """, (row, index) -> true, id).isEmpty();
            return new Claim(busy ? "busy" : "missing", null);
        });
    }

    boolean finish(String id, UUID owner, String payload) {
        return db.execute(() -> payload == null
                ? db.jdbc().update("DELETE FROM identity.bff_browser_session WHERE id = ? AND claimed_by = ?", id, owner) == 1
                : db.jdbc().update("""
                        UPDATE identity.bff_browser_session SET payload = ?, claimed_by = NULL
                        WHERE id = ? AND claimed_by = ? AND expires_at > clock_timestamp()
                        """, payload, id, owner) == 1);
    }

    @Override
    public void append(UUID attempt, UUID source, Instant at) {
        db.execute(() -> db.jdbc().update("""
                INSERT INTO identity.browser_login_failure (attempt_id, source_id, attempted_at) VALUES (?, ?, ?)
                """, attempt, source, OAuthDatabase.timestamp(at)));
    }

    ServiceDelegation.Journal journal(java.util.function.BiPredicate<ServiceDelegation.Grant, Instant> replayAudit) {
        Objects.requireNonNull(replayAudit);
        return new ServiceDelegation.Journal() {
            @Override public void issued(ServiceDelegation.Grant grant) { appendIssuance(grant); }
            @Override public java.util.Optional<ServiceDelegation.Grant> lookupIssued(UUID id) { return lookup(id); }
            @Override public boolean useOnce(ServiceDelegation.Grant grant, Instant at) { return replayAudit.test(grant, at); }
        };
    }

    private java.util.Optional<ServiceDelegation.Grant> lookup(UUID id) {
        return db.execute(() -> db.jdbc().query("""
                SELECT subject_id, session_id, resource_id, actor, audience, operation, oauth_client, expires_at
                FROM identity.delegation_issuance_audit WHERE grant_id = ? AND expires_at > clock_timestamp()
                """, (row, index) -> new ServiceDelegation.Grant(id, row.getObject("subject_id", UUID.class),
                row.getObject("session_id", UUID.class), row.getObject("resource_id", UUID.class),
                new ServiceDelegation.Route(row.getString("actor"), row.getString("audience"), row.getString("operation")),
                row.getString("oauth_client"), row.getObject("expires_at", java.time.OffsetDateTime.class).toInstant()),
                id).stream().findFirst());
    }

    private void appendIssuance(ServiceDelegation.Grant grant) {
        db.execute(() -> db.jdbc().update("""
                INSERT INTO identity.delegation_issuance_audit
                    (grant_id, subject_id, session_id, resource_id, actor, audience, operation, oauth_client, expires_at, issued_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, grant.id(), grant.subject(), grant.session(), grant.resource(), grant.route().actor(),
                grant.route().audience(), grant.route().operation(), grant.client(),
                OAuthDatabase.timestamp(grant.expires()), OAuthDatabase.timestamp(clock.instant())));
    }
}
