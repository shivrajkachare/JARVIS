ALTER TABLE assistant.conversation_outbox
    ADD COLUMN attempts smallint NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 6),
    ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    ADD COLUMN claim_token uuid,
    ADD COLUMN lease_until timestamptz,
    ADD COLUMN quarantined_at timestamptz,
    ADD COLUMN last_result varchar(20) CHECK (last_result IN (
        'ACKNOWLEDGED', 'OUTCOME_UNKNOWN', 'BROKER_REJECTED', 'INVALID_EVENT', 'ATTEMPTS_EXHAUSTED')),
    ADD CHECK ((claim_token IS NULL) = (lease_until IS NULL)),
    ADD CHECK (published_at IS NULL OR quarantined_at IS NULL),
    ADD CHECK ((published_at IS NULL AND quarantined_at IS NULL) OR claim_token IS NULL);

CREATE INDEX conversation_outbox_relay_ready
    ON assistant.conversation_outbox (next_attempt_at, occurred_at, event_id)
    WHERE published_at IS NULL AND quarantined_at IS NULL;

CREATE INDEX conversation_outbox_unpublished_revision
    ON assistant.conversation_outbox (aggregate_id, source_revision) WHERE published_at IS NULL;
