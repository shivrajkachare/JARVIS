CREATE TABLE assistant.caller_assertion_audit (
    grant_id uuid PRIMARY KEY,
    subject_id uuid NOT NULL,
    session_id uuid NOT NULL,
    resource_id uuid NOT NULL,
    operation varchar(80) NOT NULL CHECK (operation ~ '^[a-z][a-z0-9._-]{0,79}$'),
    oauth_client varchar(80) NOT NULL CHECK (oauth_client ~ '^[a-z][a-z0-9._-]{0,79}$'),
    expires_at timestamptz NOT NULL,
    used_at timestamptz NOT NULL,
    CHECK (used_at < expires_at)
);
