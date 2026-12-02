ALTER TABLE identity.oauth_code ADD COLUMN authenticated_at timestamptz;
UPDATE identity.oauth_code SET revoked_at = GREATEST(issued_at, statement_timestamp()) WHERE revoked_at IS NULL;
-- Pre-session grants must be reissued from a newly authenticated browser flow.
ALTER TABLE identity.oauth_code ADD CHECK (authenticated_at IS NOT NULL OR revoked_at IS NOT NULL);
ALTER TABLE identity.oauth_code ADD CHECK (authenticated_at IS NULL OR authenticated_at <= issued_at);

CREATE TABLE identity.oauth_session (
    session_id uuid PRIMARY KEY,
    authorization_id uuid NOT NULL UNIQUE REFERENCES identity.oauth_code (authorization_id),
    account_id uuid NOT NULL REFERENCES identity.account (account_id),
    credential_revision bigint NOT NULL CHECK (credential_revision >= 0),
    registration_id varchar(80) NOT NULL,
    client_id varchar(80) NOT NULL,
    audience varchar(80) NOT NULL,
    scopes varchar(1295) NOT NULL CHECK (scopes COLLATE "C" ~ '^[a-z][a-z0-9._-]{0,79}( [a-z][a-z0-9._-]{0,79}){0,15}$'),
    authenticated_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL CHECK (created_at >= authenticated_at),
    absolute_expiry timestamptz NOT NULL CHECK (absolute_expiry > created_at),
    idle_expiry timestamptz NOT NULL CHECK (idle_expiry > created_at AND idle_expiry <= absolute_expiry),
    revoked_at timestamptz CHECK (revoked_at >= created_at),
    CHECK (registration_id COLLATE "C" ~ '^[a-z][a-z0-9._-]{0,79}$'),
    CHECK (client_id COLLATE "C" ~ '^[a-z][a-z0-9._-]{0,79}$'),
    CHECK (audience COLLATE "C" ~ '^[a-z][a-z0-9._-]{0,79}$')
);

CREATE INDEX oauth_session_by_account ON identity.oauth_session (account_id, session_id);
CREATE INDEX oauth_session_by_expiry ON identity.oauth_session (idle_expiry);

CREATE TABLE identity.oauth_refresh (
    token_id uuid PRIMARY KEY,
    token_digest bytea NOT NULL UNIQUE CHECK (octet_length(token_digest) = 32),
    session_id uuid NOT NULL REFERENCES identity.oauth_session (session_id),
    predecessor_id uuid UNIQUE,
    issued_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at > issued_at),
    consumed_at timestamptz CHECK (consumed_at >= issued_at AND consumed_at < expires_at),
    UNIQUE (session_id, token_id),
    FOREIGN KEY (session_id, predecessor_id) REFERENCES identity.oauth_refresh (session_id, token_id),
    CHECK (predecessor_id IS DISTINCT FROM token_id)
);

CREATE UNIQUE INDEX oauth_refresh_one_root ON identity.oauth_refresh (session_id) WHERE predecessor_id IS NULL;
CREATE UNIQUE INDEX oauth_refresh_one_current ON identity.oauth_refresh (session_id) WHERE consumed_at IS NULL;
CREATE INDEX oauth_refresh_by_expiry ON identity.oauth_refresh (expires_at);

CREATE TABLE identity.oauth_session_audit (
    event_id uuid PRIMARY KEY,
    actor_id uuid,
    account_id uuid NOT NULL,
    session_id uuid NOT NULL,
    token_id uuid,
    action varchar(24) NOT NULL CHECK (action IN ('SESSION_CREATED', 'REFRESH_ROTATED', 'REFRESH_REUSED',
        'SESSION_LOGOUT', 'SESSION_REVOKED', 'SESSION_EXPIRED', 'ACCOUNT_DISABLED', 'CREDENTIAL_CHANGED')),
    occurred_at timestamptz NOT NULL,
    CHECK ((token_id IS NOT NULL) = (action IN ('SESSION_CREATED', 'REFRESH_ROTATED', 'REFRESH_REUSED'))),
    CHECK ((actor_id IS NULL) = (action IN ('ACCOUNT_DISABLED', 'CREDENTIAL_CHANGED')))
);

CREATE INDEX oauth_session_audit_by_session ON identity.oauth_session_audit (session_id, occurred_at);

-- Existing writers acquire account before credential. A failure here aborts the original mutation.
CREATE FUNCTION identity.revoke_sessions_after_account_change() RETURNS trigger
LANGUAGE plpgsql SECURITY INVOKER SET search_path = pg_catalog
AS $$
DECLARE
    audit_action text;
BEGIN
    IF TG_TABLE_NAME = 'account' THEN
        PERFORM 1 FROM identity.password_credential WHERE account_id = NEW.account_id FOR UPDATE;
        audit_action := 'ACCOUNT_DISABLED';
    ELSE
        IF NEW.credential_revision <= OLD.credential_revision THEN
            RAISE EXCEPTION 'Credential revision must advance' USING ERRCODE = '23514';
        END IF;
        audit_action := 'CREDENTIAL_CHANGED';
    END IF;

    -- A previously issued grant must not become redeemable after reactivation.
    UPDATE identity.oauth_code
    SET revoked_at = GREATEST(issued_at, statement_timestamp())
    WHERE account_id = NEW.account_id AND consumed_at IS NULL AND revoked_at IS NULL;

    WITH revoked AS (
        UPDATE identity.oauth_session
        SET revoked_at = GREATEST(created_at, statement_timestamp())
        WHERE account_id = NEW.account_id AND revoked_at IS NULL
        RETURNING account_id, session_id, revoked_at
    )
    INSERT INTO identity.oauth_session_audit (event_id, account_id, session_id, action, occurred_at)
    SELECT gen_random_uuid(), account_id, session_id, audit_action, revoked_at FROM revoked;
    RETURN NULL;
END;
$$;

CREATE TRIGGER revoke_sessions_on_account_disable AFTER UPDATE OF account_status ON identity.account
FOR EACH ROW WHEN (OLD.account_status = 'ACTIVE' AND NEW.account_status <> 'ACTIVE')
EXECUTE FUNCTION identity.revoke_sessions_after_account_change();

CREATE TRIGGER revoke_sessions_on_credential_change AFTER UPDATE OF password_verifier, credential_revision
ON identity.password_credential FOR EACH ROW
WHEN (OLD.password_verifier IS DISTINCT FROM NEW.password_verifier
      OR OLD.credential_revision IS DISTINCT FROM NEW.credential_revision)
EXECUTE FUNCTION identity.revoke_sessions_after_account_change();

REVOKE EXECUTE ON FUNCTION identity.revoke_sessions_after_account_change() FROM PUBLIC;
