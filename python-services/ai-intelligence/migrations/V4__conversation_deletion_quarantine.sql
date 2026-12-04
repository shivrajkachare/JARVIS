CREATE TABLE ai_intelligence.conversation_deletion_quarantine (
    broker_partition integer NOT NULL CHECK (broker_partition >= 0),
    broker_offset bigint NOT NULL CHECK (broker_offset >= 0),
    reason varchar(8) NOT NULL CHECK (reason IN ('INVALID', 'CONFLICT')),
    first_seen_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (broker_partition, broker_offset, reason)
);
