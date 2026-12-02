CREATE TABLE ai_intelligence.generation_conversation (
    conversation_id uuid PRIMARY KEY,
    invalidated_at timestamptz
);

ALTER TABLE ai_intelligence.generation_execution
    ADD COLUMN dispatched_at timestamptz,
    ADD COLUMN held_at timestamptz,
    ADD UNIQUE (claim_id),
    ADD CHECK (held_at IS NULL OR completed_at IS NULL);

-- V1 could have dispatched before recording a response. Preserve uncertainty across the upgrade.
UPDATE ai_intelligence.generation_execution
SET held_at = statement_timestamp() WHERE completed_at IS NULL;

CREATE INDEX generation_execution_by_conversation
    ON ai_intelligence.generation_execution (conversation_id);

CREATE TABLE ai_intelligence.generation_resolution (
    execution_id uuid PRIMARY KEY,
    operator_id uuid NOT NULL,
    evidence_id uuid NOT NULL,
    resolved_at timestamptz NOT NULL DEFAULT statement_timestamp()
);
