ALTER TABLE ai_intelligence.generation_conversation
    ADD COLUMN deletion_revision bigint CHECK (deletion_revision BETWEEN 1 AND 9007199254740991),
    ADD CHECK (deletion_revision IS NULL OR invalidated_at IS NOT NULL);

CREATE TABLE ai_intelligence.generation_deletion_audit (
    event_id uuid PRIMARY KEY,
    conversation_id uuid NOT NULL,
    source_revision bigint NOT NULL CHECK (source_revision BETWEEN 1 AND 9007199254740991),
    source_scope_id uuid NOT NULL,
    correlation_id uuid NOT NULL,
    broker_partition integer NOT NULL CHECK (broker_partition >= 0),
    broker_offset bigint NOT NULL CHECK (broker_offset >= 0),
    fingerprint bytea NOT NULL CHECK (octet_length(fingerprint) = 32),
    processed_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE (conversation_id, source_revision)
);
