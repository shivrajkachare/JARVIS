CREATE TABLE task_automation.execution_attempt (
    attempt_id uuid PRIMARY KEY,
    owner_id uuid NOT NULL,
    task_id uuid NOT NULL,
    revision bigint NOT NULL,
    worker_id uuid NOT NULL,
    run_id uuid NOT NULL,
    request_event_id uuid NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    state varchar(12) NOT NULL CHECK (state IN ('QUEUED','CLAIMED','SUCCEEDED','FAILED','REFUSED','UNCERTAIN','EXPIRED')),
    result_code varchar(40),
    CHECK ((state IN ('QUEUED','CLAIMED')) = (result_code IS NULL)),
    UNIQUE (owner_id, task_id, run_id),
    FOREIGN KEY (owner_id, task_id, revision)
        REFERENCES task_automation.task_revision (owner_id, task_id, revision)
);
CREATE UNIQUE INDEX task_execution_active ON task_automation.execution_attempt (owner_id, task_id)
    WHERE state IN ('QUEUED','CLAIMED','UNCERTAIN');

CREATE TABLE task_automation.execution_audit (
    event_id uuid PRIMARY KEY,
    attempt_id uuid NOT NULL REFERENCES task_automation.execution_attempt,
    state varchar(12) NOT NULL,
    operation varchar(24) NOT NULL CHECK (operation IN
        ('QUEUED','CLAIMED','REFUSED','REPORTED','LEASE_EXPIRED','RECONCILED')),
    actor_type varchar(12) NOT NULL CHECK (actor_type IN ('OWNER','WORKER','SERVICE')),
    actor_id uuid,
    occurred_at timestamptz NOT NULL,
    CHECK ((actor_type = 'SERVICE') = (actor_id IS NULL))
);

CREATE TABLE task_automation.execution_result_inbox (
    event_id varchar(128) PRIMARY KEY CHECK (event_id ~ '^[a-zA-Z0-9_-]{1,128}$'),
    attempt_id uuid NOT NULL REFERENCES task_automation.execution_attempt,
    fingerprint varchar(64) NOT NULL CHECK (fingerprint ~ '^[0-9a-f]{64}$')
);

CREATE TABLE task_automation.execution_outbox (
    seq bigint GENERATED ALWAYS AS IDENTITY UNIQUE,
    event_id uuid PRIMARY KEY REFERENCES task_automation.execution_attempt (request_event_id),
    task_id uuid NOT NULL,
    envelope text NOT NULL CHECK (octet_length(envelope) BETWEEN 1 AND 4096),
    available_at timestamptz NOT NULL,
    attempts smallint NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 6),
    lease_until timestamptz,
    token uuid,
    published_at timestamptz,
    held boolean NOT NULL DEFAULT false,
    CHECK ((token IS NULL) = (lease_until IS NULL)),
    CHECK (published_at IS NULL OR (NOT held AND token IS NULL)),
    CHECK (NOT held OR token IS NULL)
);
CREATE INDEX task_execution_outbox_head ON task_automation.execution_outbox (task_id, seq)
    WHERE published_at IS NULL;
