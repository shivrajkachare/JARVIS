CREATE SCHEMA IF NOT EXISTS assistant;

CREATE TABLE assistant.conversation (
    conversation_id uuid PRIMARY KEY,
    owner_id uuid NOT NULL,
    source_scope_id uuid NOT NULL UNIQUE,
    status varchar(8) NOT NULL CHECK (status IN ('ACTIVE', 'ARCHIVED', 'DELETED')),
    revision bigint NOT NULL CHECK (revision BETWEEN 1 AND 9007199254740991),
    last_position bigint NOT NULL CHECK (last_position >= 0 AND last_position < revision),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL CHECK (updated_at >= created_at)
);

CREATE TABLE assistant.message (
    conversation_id uuid NOT NULL REFERENCES assistant.conversation (conversation_id),
    position bigint NOT NULL CHECK (position BETWEEN 1 AND 9007199254740991),
    message_id uuid NOT NULL UNIQUE,
    role varchar(9) NOT NULL CHECK (role IN ('USER', 'ASSISTANT')),
    content text NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 16384),
    created_at timestamptz NOT NULL,
    PRIMARY KEY (conversation_id, position)
);

CREATE TABLE assistant.request_replay (
    subject_id uuid NOT NULL,
    caller varchar(80) NOT NULL CHECK (caller COLLATE "C" ~ '^[a-z][a-z0-9._-]{0,79}$'),
    action varchar(16) NOT NULL CHECK (action IN ('CREATE', 'APPEND_USER', 'APPEND_ASSISTANT', 'ARCHIVE', 'DELETE')),
    target_id uuid NOT NULL,
    key_digest varchar(64) NOT NULL CHECK (key_digest COLLATE "C" ~ '^[a-f0-9]{64}$'),
    fingerprint varchar(64) NOT NULL CHECK (fingerprint COLLATE "C" ~ '^[a-f0-9]{64}$'),
    result_id uuid NOT NULL,
    position bigint NOT NULL CHECK (position BETWEEN 0 AND 9007199254740991),
    CHECK ((position > 0) = (action IN ('APPEND_USER', 'APPEND_ASSISTANT'))),
    PRIMARY KEY (subject_id, caller, action, target_id, key_digest)
);

CREATE INDEX message_replays_by_conversation ON assistant.request_replay (target_id)
    WHERE action IN ('APPEND_USER', 'APPEND_ASSISTANT');

-- This source prepares only the content-free deletion variant of the conversation event stream.
CREATE TABLE assistant.conversation_outbox (
    event_id uuid PRIMARY KEY,
    aggregate_id uuid NOT NULL REFERENCES assistant.conversation (conversation_id),
    source_revision bigint NOT NULL CHECK (source_revision BETWEEN 1 AND 9007199254740991),
    source_scope_id uuid NOT NULL,
    correlation_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL,
    published_at timestamptz,
    UNIQUE (aggregate_id, source_revision)
);

CREATE INDEX conversation_outbox_pending ON assistant.conversation_outbox (occurred_at, event_id)
    WHERE published_at IS NULL;
