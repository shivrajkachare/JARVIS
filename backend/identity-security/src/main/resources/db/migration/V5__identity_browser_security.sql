CREATE TABLE identity.bff_login_flow (
    id varchar(64) PRIMARY KEY CHECK (id ~ '^[0-9a-f]{64}$'),
    state_digest varchar(64) NOT NULL CHECK (state_digest ~ '^[0-9a-f]{64}$'),
    payload text NOT NULL CHECK (octet_length(payload) BETWEEN 1 AND 65536),
    expires_at timestamptz NOT NULL
);

CREATE TABLE identity.bff_browser_session (
    id varchar(64) PRIMARY KEY CHECK (id ~ '^[0-9a-f]{64}$'),
    payload text NOT NULL CHECK (octet_length(payload) BETWEEN 1 AND 65536),
    expires_at timestamptz NOT NULL,
    claimed_by uuid
);

CREATE TABLE identity.browser_login_failure (
    attempt_id uuid PRIMARY KEY,
    source_id uuid NOT NULL,
    attempted_at timestamptz NOT NULL
);

CREATE TABLE identity.delegation_issuance_audit (
    grant_id uuid PRIMARY KEY,
    subject_id uuid NOT NULL,
    session_id uuid NOT NULL,
    resource_id uuid NOT NULL,
    actor varchar(80) NOT NULL,
    audience varchar(80) NOT NULL,
    operation varchar(80) NOT NULL,
    oauth_client varchar(80) NOT NULL,
    expires_at timestamptz NOT NULL,
    issued_at timestamptz NOT NULL CHECK (issued_at < expires_at)
);
