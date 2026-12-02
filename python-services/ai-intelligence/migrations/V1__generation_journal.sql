CREATE SCHEMA IF NOT EXISTS ai_intelligence;

CREATE TABLE ai_intelligence.generation_grant_audit (
    grant_id uuid PRIMARY KEY,
    subject_id uuid NOT NULL,
    session_id uuid NOT NULL,
    client_id varchar(80) NOT NULL,
    caller varchar(80) NOT NULL,
    audience varchar(80) NOT NULL,
    operation varchar(80) NOT NULL,
    conversation_id uuid NOT NULL,
    message_id uuid NOT NULL,
    correlation_id uuid NOT NULL,
    expires_at timestamptz NOT NULL,
    used_at timestamptz NOT NULL DEFAULT statement_timestamp()
);

CREATE TABLE ai_intelligence.generation_execution (
    subject_id uuid NOT NULL,
    conversation_id uuid NOT NULL,
    message_id uuid NOT NULL,
    fingerprint bytea NOT NULL CHECK (octet_length(fingerprint) = 32),
    claim_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    completed_at timestamptz,
    response_text text CHECK (octet_length(response_text) BETWEEN 1 AND 16384),
    CHECK ((completed_at IS NULL) = (response_text IS NULL)),
    PRIMARY KEY (subject_id, conversation_id, message_id)
);
