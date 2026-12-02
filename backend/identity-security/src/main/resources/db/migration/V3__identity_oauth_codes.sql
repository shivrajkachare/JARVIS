CREATE TABLE identity.oauth_code (
    authorization_id uuid PRIMARY KEY,
    code_digest bytea NOT NULL UNIQUE CHECK (octet_length(code_digest) = 32),
    account_id uuid NOT NULL REFERENCES identity.account (account_id),
    credential_revision bigint NOT NULL CHECK (credential_revision >= 0),
    registration_id varchar(80) NOT NULL,
    client_id varchar(80) NOT NULL,
    redirect_uri varchar(1024) NOT NULL CHECK (redirect_uri LIKE 'https://%'),
    pkce_challenge varchar(43) NOT NULL CHECK (pkce_challenge COLLATE "C" ~ '^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$'),
    pkce_method varchar(4) NOT NULL CHECK (pkce_method = 'S256'),
    scopes varchar(1295) NOT NULL CHECK (scopes COLLATE "C" ~ '^[a-z][a-z0-9._-]{0,79}( [a-z][a-z0-9._-]{0,79}){0,15}$'),
    audience varchar(80) NOT NULL,
    issued_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL CHECK (expires_at > issued_at AND expires_at <= issued_at + interval '60 seconds'),
    consumed_at timestamptz CHECK (consumed_at >= issued_at AND consumed_at < expires_at),
    revoked_at timestamptz CHECK (revoked_at >= issued_at),
    CHECK (registration_id COLLATE "C" ~ '^[a-z][a-z0-9._-]{0,79}$'),
    CHECK (client_id COLLATE "C" ~ '^[a-z][a-z0-9._-]{0,79}$'),
    CHECK (audience COLLATE "C" ~ '^[a-z][a-z0-9._-]{0,79}$')
);

CREATE INDEX oauth_code_by_account ON identity.oauth_code (account_id);
CREATE INDEX oauth_code_by_expiry ON identity.oauth_code (expires_at);

CREATE TABLE identity.oauth_audit (
    event_id uuid PRIMARY KEY,
    account_id uuid NOT NULL,
    client_id varchar(80) NOT NULL CHECK (client_id COLLATE "C" ~ '^[a-z][a-z0-9._-]{0,79}$'),
    entity_id uuid NOT NULL,
    action varchar(24) NOT NULL CHECK (action IN ('CODE_ISSUED', 'CODE_REDEEMED')),
    occurred_at timestamptz NOT NULL
);

CREATE INDEX oauth_audit_by_account_time ON identity.oauth_audit (account_id, occurred_at);
